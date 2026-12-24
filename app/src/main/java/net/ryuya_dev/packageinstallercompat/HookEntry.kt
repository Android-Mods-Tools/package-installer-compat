package net.ryuya_dev.packageinstallercompat

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.util.Pair as AndroidPair
import android.view.View
import android.widget.TextView
import dev.ryuya.xposedkit.AutoDeoptSession
import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.InlineDeoptimizer
import dev.ryuya.xposedkit.PendingOldHooks
import dev.ryuya.xposedkit.ProcessGuards
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import java.io.File
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.luckypray.dexkit.DexKitBridge

private val INSTALLER_PACKAGES = setOf("com.google.android.packageinstaller", "com.android.packageinstaller")
private const val GALAXY_STORE_PACKAGE = "com.sec.android.app.samsungapps"
private const val PLAY_STORE_PACKAGE = "com.android.vending"

internal enum class PackageReadyTarget { INSTALLER, GALAXY_STORE, PLAY_STORE }

internal fun isOwnPackageProcess(packageName: String, processName: String?): Boolean =
    processName == packageName || (processName != null && processName.startsWith("$packageName:"))

/** 他のアプリからのコード読み込みでホスト情報を書き換えないよう、記録前に対象を絞る。 */
internal fun resolvePackageReadyTarget(
    systemServerProcess: Boolean,
    packageName: String,
    processName: String?,
    isFirstPackage: Boolean,
    isolated: Boolean = ProcessGuards.isIsolatedProcess(),
    playStoreAlreadyAttached: Boolean = false,
): PackageReadyTarget? {
    if (systemServerProcess || isolated || ProcessGuards.isSystemProcess(processName)) return null
    return when (packageName) {
        in INSTALLER_PACKAGES -> PackageReadyTarget.INSTALLER.takeIf {
            ProcessGuards.isEligibleAppProcess(
                packageName = packageName,
                processName = processName,
                isFirstPackage = isFirstPackage,
                requireMainProcess = true,
                isolated = isolated,
            )
        }
        GALAXY_STORE_PACKAGE -> PackageReadyTarget.GALAXY_STORE.takeIf {
            ProcessGuards.isEligibleAppProcess(
                packageName = packageName,
                processName = processName,
                isFirstPackage = isFirstPackage,
                requireMainProcess = false,
                isolated = isolated,
            ) && isOwnPackageProcess(GALAXY_STORE_PACKAGE, processName)
        }
        // Play ストア自身が別のクラスローダーで再度読み込む場合も対象とする。
        PLAY_STORE_PACKAGE -> PackageReadyTarget.PLAY_STORE.takeIf {
            !playStoreAlreadyAttached && isOwnPackageProcess(PLAY_STORE_PACKAGE, processName)
        }
        else -> null
    }
}

/** 登録の成否にかかわらず、非同期処理の完了を待つ必要があるかを表す。 */
internal enum class RegistrationOutcome { COMPLETED, ASYNC_PENDING }

internal fun completeHotReload(
    pendingOldHooks: PendingOldHooks,
    oldHandles: Collection<XposedInterface.HookHandle>,
    onFinalized: () -> Unit,
    register: (onAsyncComplete: () -> Unit) -> RegistrationOutcome,
) {
    pendingOldHooks.track(oldHandles)
    val finalized = AtomicBoolean(false)
    val finalizeReload: () -> Unit = {
        pendingOldHooks.unhookAll()
        if (finalized.compareAndSet(false, true)) onFinalized()
    }
    var asyncPending = false
    try {
        asyncPending = register(finalizeReload) == RegistrationOutcome.ASYNC_PENDING
    } finally {
        if (!asyncPending) finalizeReload()
    }
}

internal fun runAsyncRegistration(
    executor: Executor,
    onComplete: (() -> Unit)?,
    onSubmitFailure: (Throwable) -> Unit,
    task: () -> Unit,
): RegistrationOutcome {
    val submitted = runCatching {
        executor.execute {
            try {
                task()
            } finally {
                onComplete?.invoke()
            }
        }
    }.onFailure(onSubmitFailure).isSuccess
    return if (submitted) RegistrationOutcome.ASYNC_PENDING else RegistrationOutcome.COMPLETED
}

class HookEntry : XposedModule() {
    private var hostLoader: ClassLoader? = null
    private var installerLoader: ClassLoader? = null
    private var galaxyStoreLoader: ClassLoader? = null
    private var playStoreLoader: ClassLoader? = null
    private var hostApkPath: String? = null
    private var hostDeDataDir: String? = null
    private var hostDataDir: String? = null
    private var hostPackageName: String? = null
    private var hostVersionCode: Long = 0L
    private var hostSplitSourceDirs: List<String> = emptyList()
    private val samsungInstallCodes by lazy {
        mapOf(
            -3000 to "INSTALL_FAILED_REJECTED_BY_DATE",
            -3001 to "INSTALL_FAILED_REJECTED_BY_BUILDTYPE",
            -3002 to "INSTALL_FAILED_MISSING_CERTIFICATION",
            -3003 to "INSTALL_FAILED_MISSING_ASKSTOKEN",
            -3004 to "INSTALL_FAILED_AUTH_ASKSTOKEN",
            -3005 to "INSTALL_FAILED_ADP_VERSION_LOCKED",
            -3006 to "INSTALL_FAILED_BLOCKED_CROSS_DOWN",
            -3007 to "INSTALL_FAILED_REJECTED_BY_PARASOL",
        ).filter { (code, name) ->
            runCatching { PackageManager::class.java.getField(name).getInt(null) == code }
                .getOrDefault(false)
        }.keys
    }
    private val preparingSignaturePackage = ThreadLocal<String>()
    private val preparingLowTargetRequest = ThreadLocal<Any>()
    @Volatile private var systemServerProcess = false
    @Volatile private var preferences: SharedPreferences? = null
    @Volatile private var systemDexPrefs: SharedPreferences? = null
    @Volatile private var remoteFlags = RemoteFlags.MISSING
    @Volatile private var remoteFlagsReadAt = 0L

    /** 遅延 markHealthy および状態通知を扱うバックグラウンドスケジューラ。 */
    private val scheduler = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "PicCompat-Guard").apply { isDaemon = true }
    }.apply {
        setKeepAliveTime(30, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
        removeOnCancelPolicy = true
    }

    /** キャッシュミス時の DexKit 解析をメインスレッド外で実行する直列ワーカー。 */
    private val dexWorker = ThreadPoolExecutor(
        1,
        1,
        20,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
    ) { task ->
        Thread(task, "PicCompat-Dex").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    private val healthyTasks = ConcurrentHashMap<String, ScheduledFuture<*>>()
    private val deoptSessions = ConcurrentHashMap<String, AutoDeoptSession>()
    private val attachHookRegistered = AtomicBoolean(false)
    private val reloadGeneration = AtomicInteger(0)
    private val hotReloadGate = HotReloadGate { Log.w(TAG, "HotReloadGate retire action failed", it) }
    private val pendingOldHooks = PendingOldHooks { Log.w(TAG, "Failed to unhook old hook handle", it) }

    init {
        hotReloadGate.track()
        hotReloadGate.addRetireAction {
            cancelScheduledTasks()
            pendingOldHooks.unhookAll()
        }
    }

    private fun configureProcess(param: ModuleLoadedParam) {
        systemServerProcess = param.isSystemServer
        if (!systemServerProcess) DexFeatureCache.configureModule(moduleApplicationInfo)
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) = configureProcess(param)

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        register(param.classLoader)
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (systemServerProcess || ProcessGuards.isIsolatedProcess()) return
        val processName = runCatching { Application.getProcessName() }.getOrNull()
            ?: if (param.isFirstPackage) param.packageName else return
        val packageName = param.packageName
        val readyTarget = resolvePackageReadyTarget(
            systemServerProcess = systemServerProcess,
            packageName = packageName,
            processName = processName,
            isFirstPackage = param.isFirstPackage,
            isolated = false,
            playStoreAlreadyAttached = packageName == PLAY_STORE_PACKAGE && playStoreLoader === param.classLoader,
        ) ?: return
        val target = captureHostTarget(packageName, param.applicationInfo, processName)
        when (readyTarget) {
            PackageReadyTarget.INSTALLER -> registerInstallerUi(param.classLoader, packageName, target)
            PackageReadyTarget.GALAXY_STORE -> runCatching { registerGalaxyStore(param.classLoader, target) }
                .onFailure { Log.w(TAG, "Galaxy Store signature precheck unsupported", it) }
            PackageReadyTarget.PLAY_STORE -> runCatching { registerPlayStore(param.classLoader, target) }
                .onFailure { Log.w(TAG, "Play Store certificate match unsupported", it) }
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val loader = hostLoader ?: installerLoader ?: galaxyStoreLoader ?: playStoreLoader ?: return false
        return hotReloadGate.tryRetire {
            param.setSavedInstanceState(
                arrayListOf<Any?>(
                    loader,
                    hostApkPath,
                    hostDataDir,
                    hostDeDataDir,
                    hostPackageName,
                    hostVersionCode,
                    ArrayList(hostSplitSourceDirs),
                ),
            )
        }
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        completeHotReload(
            pendingOldHooks = pendingOldHooks,
            oldHandles = param.oldHookHandles,
            onFinalized = {
                Log.i(
                    TAG,
                    "ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}",
                )
            },
        ) { onAsyncComplete ->
            configureProcess(param)
            val saved = param.savedInstanceState
            val savedList = saved as? List<*>
            val loader = when (saved) {
                is ClassLoader -> saved
                is List<*> -> saved.getOrNull(0) as? ClassLoader
                else -> null
            } ?: return@completeHotReload RegistrationOutcome.COMPLETED
            if (param.isSystemServer) {
                register(loader)
                return@completeHotReload RegistrationOutcome.COMPLETED
            }

            val savedApk = savedList?.getOrNull(1) as? String ?: currentApk(loader)
                ?: return@completeHotReload RegistrationOutcome.COMPLETED
            val savedDataDir = savedList?.getOrNull(2) as? String ?: currentDataDir()
            val savedDeDataDir = savedList?.getOrNull(3) as? String ?: currentDeviceProtectedDataDir()
            val savedPkg = savedList?.getOrNull(4) as? String ?: param.processName.substringBefore(':')
            val savedVersionCode = (savedList?.getOrNull(5) as? Long)
                ?: resolveHostVersionCode(savedPkg)
            val savedSplits = (savedList?.getOrNull(6) as? List<*>)
                ?.mapNotNull { it as? String }
                ?: currentSplitSourceDirs()
            hostApkPath = savedApk
            hostDataDir = savedDataDir
            hostDeDataDir = savedDeDataDir
            hostPackageName = savedPkg
            hostVersionCode = savedVersionCode
            hostSplitSourceDirs = savedSplits

            val target = DexFeatureCache.AppTargetInfo(
                apkPath = savedApk,
                deviceProtectedDataDir = savedDeDataDir,
                dataDir = savedDataDir,
                processName = param.processName,
                hostVersionCode = savedVersionCode,
                splitSourceDirs = savedSplits,
            )
            when {
                param.processName in INSTALLER_PACKAGES ->
                    registerInstallerUi(loader, param.processName, target, onAsyncComplete)
                isOwnPackageProcess(GALAXY_STORE_PACKAGE, param.processName) -> runCatching {
                    registerGalaxyStore(loader, target, onAsyncComplete)
                }.getOrElse {
                    Log.w(TAG, "Galaxy Store signature precheck unsupported after hot reload", it)
                    RegistrationOutcome.COMPLETED
                }
                isOwnPackageProcess(PLAY_STORE_PACKAGE, param.processName) -> runCatching {
                    registerPlayStore(loader, target, onAsyncComplete)
                }.getOrElse {
                    Log.w(TAG, "Play Store certificate match unsupported after hot reload", it)
                    RegistrationOutcome.COMPLETED
                }
                else -> RegistrationOutcome.COMPLETED
            }
        }
    }

    private fun captureHostTarget(
        packageName: String,
        appInfo: ApplicationInfo,
        processName: String,
    ): DexFeatureCache.AppTargetInfo {
        val apkPath = appInfo.sourceDir
        val deDir = appInfo.deviceProtectedDataDir
        val ceDir = appInfo.dataDir
        val splits = appInfo.splitSourceDirs?.filter { it.isNotBlank() }.orEmpty()
        val versionCode = resolveHostVersionCode(packageName)
        hostPackageName = packageName
        hostApkPath = apkPath
        hostDeDataDir = deDir
        hostDataDir = ceDir
        hostVersionCode = versionCode
        hostSplitSourceDirs = splits
        return DexFeatureCache.AppTargetInfo(
            apkPath = apkPath,
            deviceProtectedDataDir = deDir,
            dataDir = ceDir,
            processName = processName,
            hostVersionCode = versionCode,
            splitSourceDirs = splits,
        )
    }

    /** 遅延 markHealthy タスクをキャンセルし、世代を進めて旧ホットリロードの非同期処理を無効化する。 */
    private fun cancelScheduledTasks() {
        synchronized(deoptSessions) {
            reloadGeneration.incrementAndGet()
            deoptSessions.values.forEach { it.retire() }
            deoptSessions.clear()
        }
        val keys = healthyTasks.keys.toList()
        for (key in keys) {
            healthyTasks.remove(key)?.cancel(false)
        }
    }

    /**
     * 起動後・フック登録後の一定時間経過を待ってから markHealthy を実行する。
     * 登録直後の同期呼び出しを避けることで、稼働前半のクラッシュによるブートループ保護を機能させる。
     */
    private fun scheduleHealthy(
        scopeKey: String,
        delayMs: Long,
        guardFile: File?,
        guardSignature: String,
        resetEpoch: Long,
        host: String,
        processName: String,
    ) {
        if (guardFile == null) return
        val expectedGen = reloadGeneration.get()
        healthyTasks.remove(scopeKey)?.cancel(false)
        val future = scheduler.schedule({
            if (reloadGeneration.get() != expectedGen) return@schedule
            CrashGuard.markHealthy(guardFile, guardSignature, resetEpoch = resetEpoch)
            reportGuardStatus(
                host = host,
                processName = processName,
                blocked = false,
                strikes = 0,
                resetEpoch = resetEpoch,
            )
        }, delayMs, TimeUnit.MILLISECONDS)
        healthyTasks[scopeKey] = future
    }

    /** ホストプロセスのクラッシュ保護状態（ブロック発動中 / 正常）をバックグラウンドでモジュール UI へ通知する。 */
    private fun reportGuardStatusAsync(
        host: String,
        processName: String,
        blocked: Boolean,
        strikes: Int,
        resetEpoch: Long,
        delayMs: Long = 0L,
        reportContext: Context? = null,
    ) {
        val expectedGen = reloadGeneration.get()
        scheduler.schedule({
            if (reloadGeneration.get() != expectedGen) return@schedule
            reportGuardStatus(host, processName, blocked, strikes, resetEpoch, reportContext)
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun reportGuardStatus(
        host: String,
        processName: String,
        blocked: Boolean,
        strikes: Int,
        resetEpoch: Long,
        reportContext: Context? = null,
    ) {
        val context = reportContext ?: currentContext() ?: return
        runCatching {
            val client = context.contentResolver.acquireUnstableContentProviderClient(GuardStatusProvider.URI)
                ?: return@runCatching
            try {
                val extras = Bundle().apply {
                    putString(
                        GuardStatusProvider.KEY_STATUS,
                        if (blocked) GuardStatusStore.STATUS_BLOCKED else GuardStatusStore.STATUS_HEALTHY,
                    )
                    putString(GuardStatusProvider.KEY_PROCESS_NAME, processName)
                    putInt(GuardStatusProvider.KEY_STRIKES, strikes)
                    putInt(GuardStatusProvider.KEY_MODULE_VERSION, BuildConfig.VERSION_CODE)
                    putLong(GuardStatusProvider.KEY_RESET_EPOCH, resetEpoch)
                }
                client.call(GuardStatusProvider.METHOD_REPORT, host, extras)
            } finally {
                client.close()
            }
        }.onFailure { error ->
            Log.w(TAG, "GUARD_STATUS_REPORT_FAILED host=$host ${error.javaClass.simpleName}: ${error.message}")
        }
    }

    private fun remoteFlag(bit: Int): Boolean? {
        if (Process.myUid() != Process.SYSTEM_UID) return null
        val now = SystemClock.elapsedRealtime()
        if (now - remoteFlagsReadAt >= 250L || remoteFlagsReadAt == 0L) {
            synchronized(this) {
                if (now - remoteFlagsReadAt >= 250L || remoteFlagsReadAt == 0L) {
                    remoteFlags = runCatching { RemoteFlags.read(::openRemoteFile) }
                        .getOrDefault(RemoteFlags.MISSING)
                    remoteFlagsReadAt = now
                }
            }
        }
        return remoteFlags.takeIf { it != RemoteFlags.MISSING }?.let { it and bit != 0 }
    }

    private fun preference(key: String, default: Boolean, bit: Int): Boolean =
        remoteFlag(bit) ?: runCatching {
            val settings = preferences ?: getRemotePreferences(Settings.GROUP).also { preferences = it }
            settings.getBoolean(key, default)
        }.getOrDefault(default)

    private fun allowsLowTargetSdk(): Boolean =
        preference(Settings.ALLOW_LOW_TARGET_SDK, false, RemoteFlags.LOW_TARGET)

    private fun allowsSignatureUpdate(): Boolean =
        preference(Settings.GLOBAL_SIGNATURE_ENABLED, false, RemoteFlags.SIGNATURE)

    private fun explainsInstallErrors(): Boolean =
        preference(Settings.EXPLAIN_INSTALL_ERRORS, true, RemoteFlags.EXPLAIN_ERRORS)

    private fun allowsDowngrade(): Boolean =
        preference(Settings.GLOBAL_DOWNGRADE_ENABLED, false, RemoteFlags.DOWNGRADE)

    private fun skipsVerification(): Boolean =
        preference(Settings.GLOBAL_VERIFICATION_SKIP_ENABLED, false, RemoteFlags.SKIP_VERIFICATION)

    /** GUI から保存されたクラッシュ保護解除エポックを取得する。 */
    private fun guardResetEpoch(): Long = runCatching {
        val settings = preferences ?: getRemotePreferences(Settings.GROUP).also { preferences = it }
        settings.getLong(Settings.GUARD_RESET_EPOCH, 0L)
    }.getOrDefault(0L)

    private data class AppGuard(
        val context: Context?,
        val processName: String,
        val file: File?,
        val signature: String,
        val resetEpoch: Long,
        val onAsyncComplete: (() -> Unit)?,
    )

    /** 起動時に許可された場合は従来どおり登録し、拒否された場合だけ照合後に一度再試行する。 */
    private fun registerGuardedApp(
        host: String,
        target: DexFeatureCache.AppTargetInfo,
        onAsyncComplete: (() -> Unit)?,
        register: (AppGuard) -> RegistrationOutcome,
    ): RegistrationOutcome {
        val processName = target.processName ?: host
        // 起動直後のシステム用コンテキストではホストの保存先や終了履歴を取得できない。
        val application = currentApplication()
        val file = CrashGuard.appFile(
            context = application,
            deviceProtectedDataDir = target.deviceProtectedDataDir,
            dataDir = target.dataDir,
            processName = processName,
        )
        val signature = CrashGuard.hostSignatureForApk(
            apkPath = target.apkPath,
            hostVersionCode = target.hostVersionCode,
            splitSourceDirs = target.splitSourceDirs.toTypedArray(),
        )
        val epoch = guardResetEpoch()
        val guard = AppGuard(application, processName, file, signature, epoch, onAsyncComplete)
        val pid = Process.myPid()
        fun begin() = CrashGuard.beginAttemptDetailed(
            file, signature, resetEpoch = epoch, nowMs = System.currentTimeMillis(), pid = pid,
        )

        val attempt = begin()
        if (attempt.allowed && (attempt.previousPid <= 0 || attempt.previousPid == pid)) {
            return register(guard)
        }

        fun reconcile(context: Context?): Boolean {
            // PID が再利用されていても前回の起動より古い履歴は採用しない。
            val exit = CrashGuard.findPreviousExit(context, attempt.previousPid, processName)
                ?.takeIf { it.timestamp >= attempt.previousAttemptAtMs }
            val result = CrashGuard.reconcilePreviousExit(
                file, signature, resetEpoch = epoch, currentPid = pid,
                previousPid = attempt.previousPid,
                previousHadPendingStrike = attempt.previousHadPendingStrike,
                exitRecord = exit,
            )
            if (result.blocked || result.unblocked) {
                reportGuardStatusAsync(
                    host, processName, result.blocked, result.state.strikes, epoch, reportContext = context,
                )
            }
            // 許可済みの試行は三回目でも登録する。再試行では終了履歴を再照合しない。
            if (attempt.allowed) return true
            if (!result.unblocked) return false
            val retry = begin()
            if (!retry.allowed) {
                reportGuardStatusAsync(host, processName, true, retry.state.strikes, epoch, reportContext = context)
            }
            return retry.allowed
        }

        if (application != null) {
            return if (reconcile(application)) register(guard) else RegistrationOutcome.COMPLETED
        }
        val generation = reloadGeneration.get()
        scheduleExitReconcile { context ->
            if (generation != reloadGeneration.get()) return@scheduleExitReconcile
            val allowed = reconcile(context)
            if (!allowed || attempt.allowed) return@scheduleExitReconcile
            // ブロック時点で旧フックの解除を確定するため、再試行はその完了通知を引き継がない。
            register(guard.copy(context = context, onAsyncComplete = null))
        }
        return if (attempt.allowed) register(guard) else RegistrationOutcome.COMPLETED
    }

    /** 最初の attach 完了後に一度だけ処理し、登録処理が参照するクラスローダーを解放する。 */
    private fun scheduleExitReconcile(action: (Context?) -> Unit) {
        if (!attachHookRegistered.compareAndSet(false, true)) return
        val pending = AtomicReference<((Context?) -> Unit)?>(action)
        runCatching {
            val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
            hook(attach).setId("crash-guard-application-attach")
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    hotReloadGate.invoke(chain) {
                        val result = chain.proceed()
                        pending.getAndSet(null)?.invoke(chain.getArg(0) as? Context)
                        result
                    }
                }
        }.onFailure {
            Log.w(TAG, "CRASH_GUARD_ATTACH_FAILED", it)
            pending.getAndSet(null)?.invoke(currentApplication())
            return
        }
        // 初回確認とフック登録の間に起動が完了していた場合も一度だけ照合する。
        currentApplication()?.let { pending.getAndSet(null)?.invoke(it) }
    }

    private fun registerGalaxyStore(
        loader: ClassLoader,
        target: DexFeatureCache.AppTargetInfo,
        onAsyncComplete: (() -> Unit)? = null,
    ): RegistrationOutcome = registerGuardedApp(GALAXY_STORE_PACKAGE, target, onAsyncComplete) { guard ->
        val (context, processName, guardFile, guardSig, resetEpoch) = guard
        val cached = DexFeatureCache.readCachedAppFeature(
            feature = DexFeatureCache.FEATURE_GALAXY_STORE,
            target = target,
            context = context,
        )
        if (cached != null) {
            if (!cached.ready) {
                Log.w(TAG, "Galaxy Store signature precheck symbol not found (cached)")
                CrashGuard.markHealthy(guardFile, guardSig, resetEpoch = resetEpoch)
                reportGuardStatusAsync(GALAXY_STORE_PACKAGE, processName, blocked = false, strikes = 0, resetEpoch = resetEpoch)
                return@registerGuardedApp RegistrationOutcome.COMPLETED
            }
            val installed = installGalaxyStoreHook(loader, cached.bindings, context)
            if (installed) {
                galaxyStoreLoader = loader
                scheduleHealthy(
                    scopeKey = "galaxy_store",
                    delayMs = APP_HEALTHY_DELAY_MS,
                    guardFile = guardFile,
                    guardSignature = guardSig,
                    resetEpoch = resetEpoch,
                    host = GALAXY_STORE_PACKAGE,
                    processName = processName,
                )
            }
            return@registerGuardedApp RegistrationOutcome.COMPLETED
        }

        // キャッシュミス時はメインスレッドをブロックせずバックグラウンドで DexKit 解析を実行する
        val expectedGen = reloadGeneration.get()
        runAsyncRegistration(
            executor = dexWorker,
            onComplete = guard.onAsyncComplete,
            onSubmitFailure = { Log.w(TAG, "Failed to submit Galaxy Store DexKit scan", it) },
        ) {
            if (reloadGeneration.get() != expectedGen) return@runAsyncRegistration
            val bindings = DexFeatureCache.resolveAppFeature(
                feature = DexFeatureCache.FEATURE_GALAXY_STORE,
                target = target,
                context = currentContext(),
                scanner = DexFeatureCache::scanGalaxyStorePrecheck,
            )
            if (reloadGeneration.get() != expectedGen) return@runAsyncRegistration
            if (bindings != null) {
                val installed = runCatching { installGalaxyStoreHook(loader, bindings, context) }
                    .onFailure { Log.w(TAG, "Galaxy Store signature precheck hook failed", it) }
                    .getOrDefault(false)
                if (installed) {
                    galaxyStoreLoader = loader
                    scheduleHealthy(
                        scopeKey = "galaxy_store",
                        delayMs = APP_HEALTHY_DELAY_MS,
                        guardFile = guardFile,
                        guardSignature = guardSig,
                        resetEpoch = resetEpoch,
                        host = GALAXY_STORE_PACKAGE,
                        processName = processName,
                    )
                }
            } else {
                // 正常にスキャン完了して対象シンボルが存在しない場合のみストライクを解消する
                val postCache = DexFeatureCache.readCachedAppFeature(
                    DexFeatureCache.FEATURE_GALAXY_STORE,
                    target,
                    currentContext(),
                )
                if (postCache != null && !postCache.ready) {
                    Log.w(TAG, "Galaxy Store signature precheck symbol not found")
                    CrashGuard.markHealthy(guardFile, guardSig, resetEpoch = resetEpoch)
                    reportGuardStatus(GALAXY_STORE_PACKAGE, processName, blocked = false, strikes = 0, resetEpoch = resetEpoch)
                }
            }
        }
    }

    private fun installGalaxyStoreHook(
        loader: ClassLoader,
        bindings: Map<String, String>,
        context: Context? = null,
    ): Boolean {
        val candidate = resolveStorePrecheckFromBindings(loader, bindings) ?: return false
        val getGuid = candidate.parameterTypes[0].getMethod("getGUID")
        val callback = candidate.parameterTypes[1].methods.single {
            it.returnType == Void.TYPE &&
                it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType))
        }
        hook(candidate).setId("global-galaxy-store-signature-precheck")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                hotReloadGate.invoke(chain) {
                    if (!allowsSignatureUpdate()) return@invoke chain.proceed()
                    val requested = runCatching { getGuid.invoke(chain.getArg(0)) as? String }
                        .getOrNull()?.takeIf { it.isNotBlank() } ?: return@invoke chain.proceed()
                    val delivered = runCatching { callback.invoke(chain.getArg(1), true) }.isSuccess
                    if (!delivered) return@invoke chain.proceed()
                    Log.i(TAG, "GALAXY_STORE_SIGNATURE_PRECHECK_ALLOWED package=$requested")
                    null
                }
            }
        installAppDeopt("galaxy_store", loader, listOf(candidate), context)
        Log.i(TAG, "GALAXY_STORE_SIGNATURE_PRECHECK_READY ${candidate.declaringClass.name}.${candidate.name}")
        return true
    }

    private fun registerPlayStore(
        loader: ClassLoader,
        target: DexFeatureCache.AppTargetInfo,
        onAsyncComplete: (() -> Unit)? = null,
    ): RegistrationOutcome = registerGuardedApp(PLAY_STORE_PACKAGE, target, onAsyncComplete) { guard ->
        val (context, processName, guardFile, guardSig, resetEpoch) = guard
        val cached = DexFeatureCache.readCachedAppFeature(
            feature = DexFeatureCache.FEATURE_PLAY_STORE,
            target = target,
            context = context,
        )
        if (cached != null) {
            if (!cached.ready) {
                Log.w(TAG, "Play Store certificate match symbol not found (cached)")
                CrashGuard.markHealthy(guardFile, guardSig, resetEpoch = resetEpoch)
                reportGuardStatusAsync(PLAY_STORE_PACKAGE, processName, blocked = false, strikes = 0, resetEpoch = resetEpoch)
                return@registerGuardedApp RegistrationOutcome.COMPLETED
            }
            val installed = installPlayStoreHook(loader, cached.bindings, context)
            if (installed) {
                playStoreLoader = loader
                scheduleHealthy(
                    scopeKey = "play_store",
                    delayMs = APP_HEALTHY_DELAY_MS,
                    guardFile = guardFile,
                    guardSignature = guardSig,
                    resetEpoch = resetEpoch,
                    host = PLAY_STORE_PACKAGE,
                    processName = processName,
                )
            }
            return@registerGuardedApp RegistrationOutcome.COMPLETED
        }

        // キャッシュミス時はバックグラウンドスレッドで DexKit 解析を実行しメインスレッドの ANR を防ぐ
        val expectedGen = reloadGeneration.get()
        runAsyncRegistration(
            executor = dexWorker,
            onComplete = guard.onAsyncComplete,
            onSubmitFailure = { Log.w(TAG, "Failed to submit Play Store DexKit scan", it) },
        ) {
            if (reloadGeneration.get() != expectedGen) return@runAsyncRegistration
            val bindings = DexFeatureCache.resolveAppFeature(
                feature = DexFeatureCache.FEATURE_PLAY_STORE,
                target = target,
                context = currentContext(),
                scanner = DexFeatureCache::scanPlayStoreCertMatch,
            )
            if (reloadGeneration.get() != expectedGen) return@runAsyncRegistration
            if (bindings != null) {
                val installed = runCatching { installPlayStoreHook(loader, bindings, context) }
                    .onFailure { Log.w(TAG, "Play Store certificate match hook failed", it) }
                    .getOrDefault(false)
                if (installed) {
                    playStoreLoader = loader
                    scheduleHealthy(
                        scopeKey = "play_store",
                        delayMs = APP_HEALTHY_DELAY_MS,
                        guardFile = guardFile,
                        guardSignature = guardSig,
                        resetEpoch = resetEpoch,
                        host = PLAY_STORE_PACKAGE,
                        processName = processName,
                    )
                }
            } else {
                val postCache = DexFeatureCache.readCachedAppFeature(
                    DexFeatureCache.FEATURE_PLAY_STORE,
                    target,
                    currentContext(),
                )
                if (postCache != null && !postCache.ready) {
                    Log.w(TAG, "Play Store certificate match symbol not found")
                    CrashGuard.markHealthy(guardFile, guardSig, resetEpoch = resetEpoch)
                    reportGuardStatus(PLAY_STORE_PACKAGE, processName, blocked = false, strikes = 0, resetEpoch = resetEpoch)
                }
            }
        }
    }

    private fun installPlayStoreHook(
        loader: ClassLoader,
        bindings: Map<String, String>,
        context: Context? = null,
    ): Boolean {
        val (candidate, packageName) = resolvePlayCertificateMatchFromBindings(loader, bindings)
            ?: return false
        packageName.isAccessible = true
        hook(candidate).setId("global-play-store-certificate-match")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                hotReloadGate.invoke(chain) {
                    val result = chain.proceed()
                    if (result != false) return@invoke result
                    val requested = if (allowsSignatureUpdate()) runCatching {
                        packageName.get(chain.thisObject) as? String
                    }.getOrNull()?.takeIf { it.isNotBlank() } else null
                    if (requested != null) {
                        Log.i(TAG, "PLAY_STORE_CERTIFICATE_MATCH_ALLOWED package=$requested")
                        true
                    } else result
                }
            }
        installAppDeopt("play_store", loader, listOf(candidate), context)
        Log.i(TAG, "PLAY_STORE_CERTIFICATE_MATCH_READY ${candidate.declaringClass.name}.${candidate.name}")
        return true
    }

    private fun validatePlayCertificateMatch(
        method: java.lang.reflect.Method, packageName: java.lang.reflect.Field,
    ): Boolean {
        val owner = method.declaringClass
        return method.returnType == Boolean::class.javaPrimitiveType &&
            method.parameterTypes.contentEquals(arrayOf(Array<String>::class.java)) &&
            !Modifier.isStatic(method.modifiers) && packageName.type == String::class.java &&
            packageName.declaringClass.isAssignableFrom(owner) &&
            owner.declaredFields.count { it.type == Array<String>::class.java } == 1
    }

    private fun resolvePlayCertificateMatchFromBindings(
        loader: ClassLoader,
        bindings: Map<String, String>,
    ): Pair<java.lang.reflect.Method, java.lang.reflect.Field>? {
        val cls = bindings["class"] ?: return null
        val methodName = bindings["method"] ?: return null
        val fieldClass = bindings["fieldClass"] ?: return null
        val fieldName = bindings["fieldName"] ?: return null
        return runCatching {
            val method = loader.loadClass(cls).getDeclaredMethod(methodName, Array<String>::class.java)
            val field = loader.loadClass(fieldClass).getDeclaredField(fieldName)
            (method to field).takeIf { validatePlayCertificateMatch(it.first, it.second) }
        }.getOrNull()
    }

    private fun validateStorePrecheck(method: java.lang.reflect.Method): Boolean {
        if (method.returnType != Void.TYPE || method.parameterTypes.size != 2 ||
            Modifier.isStatic(method.modifiers)) return false
        val detail = method.parameterTypes[0]
        val callback = method.parameterTypes[1]
        return runCatching { detail.getMethod("getGUID").returnType == String::class.java }
            .getOrDefault(false) &&
            runCatching { detail.getMethod("getContentType").returnType == String::class.java }
                .getOrDefault(false) &&
            callback.methods.count {
                it.returnType == Void.TYPE &&
                    it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType))
            } == 1
    }

    private fun resolveStorePrecheckFromBindings(
        loader: ClassLoader,
        bindings: Map<String, String>,
    ): java.lang.reflect.Method? {
        val cls = bindings["class"] ?: return null
        val methodName = bindings["method"] ?: return null
        val param0 = bindings["param0"] ?: return null
        val param1 = bindings["param1"] ?: return null
        return runCatching {
            loader.loadClass(cls)
                .getDeclaredMethod(methodName, loader.loadClass(param0), loader.loadClass(param1))
                .takeIf { validateStorePrecheck(it) }
        }.getOrNull()
    }

    private fun currentApplication(): Application? = runCatching {
        Class.forName("android.app.ActivityThread")
            .getDeclaredMethod("currentApplication").invoke(null) as? Application
    }.getOrNull()

    /** アプリ内で宣言クラスの最適化を解除し、起動後に呼び出し元を非同期で解析する。 */
    private fun installAppDeopt(
        feature: String,
        loader: ClassLoader,
        methods: Collection<Method>,
        context: Context?,
    ) {
        if (methods.isEmpty()) return
        val expectedGen = reloadGeneration.get()
        val session = AutoDeoptSession(
            module = this,
            loader = loader,
            moduleInfo = runCatching { moduleApplicationInfo }.getOrNull(),
            moduleVersion = BuildConfig.VERSION_CODE,
            feature = feature,
            logTag = TAG,
        )
        session.recordAll(methods)
        session.deoptimizeClassesSync(*methods.map { it.declaringClass }.distinct().toTypedArray())
        synchronized(deoptSessions) {
            if (reloadGeneration.get() != expectedGen) {
                session.retire()
                return
            }
            deoptSessions.put(feature, session)?.retire()
        }

        val appContext = context ?: currentApplication()
        if (appContext != null) {
            session.scheduleCallGraph(appContext)
            return
        }

        // 起動直後はアプリの生成を待つ。待機中も同じスケジューラで保護状態を通知できるようにする。
        fun waitForApplication(remaining: Int) {
            if (reloadGeneration.get() != expectedGen || deoptSessions[feature] !== session) return
            scheduler.schedule({
                if (reloadGeneration.get() != expectedGen || deoptSessions[feature] !== session) return@schedule
                val app = currentApplication()
                if (app != null) {
                    session.scheduleCallGraph(app)
                } else if (remaining > 1) {
                    waitForApplication(remaining - 1)
                }
            }, 250L, TimeUnit.MILLISECONDS)
        }
        scheduler.execute { waitForApplication(20) }
    }

    private fun currentContext(): Context? {
        currentApplication()?.let { return it }
        return runCatching {
            val threadClass = Class.forName("android.app.ActivityThread")
            val currentThread = threadClass.getDeclaredMethod("currentActivityThread").invoke(null)
                ?: return@runCatching null
            threadClass.getDeclaredMethod("getSystemContext").invoke(currentThread) as? Context
        }.getOrNull()
    }

    private fun resolveHostVersionCode(packageName: String?): Long {
        if (packageName.isNullOrBlank()) return 0L
        return runCatching {
            @Suppress("DEPRECATION")
            currentContext()?.packageManager?.getPackageInfo(packageName, 0)?.longVersionCode ?: 0L
        }.getOrDefault(0L)
    }

    private fun currentApk(loader: ClassLoader): String? = runCatching {
        currentApplication()?.applicationInfo?.sourceDir
    }.getOrNull() ?: Regex("zip file \"([^\"]+/base\\.apk)\"")
        .find(loader.toString())?.groupValues?.get(1)

    private fun currentDataDir(): String? = runCatching {
        currentApplication()?.applicationInfo?.dataDir
    }.getOrNull()

    private fun currentDeviceProtectedDataDir(): String? = runCatching {
        currentApplication()?.applicationInfo?.deviceProtectedDataDir
    }.getOrNull()

    private fun currentSplitSourceDirs(): List<String> = runCatching {
        currentApplication()?.applicationInfo?.splitSourceDirs?.filter { it.isNotBlank() }.orEmpty()
    }.getOrDefault(emptyList())

    private fun registerInstallerUi(
        loader: ClassLoader,
        hostPackage: String,
        target: DexFeatureCache.AppTargetInfo,
        onAsyncComplete: (() -> Unit)? = null,
    ): RegistrationOutcome = registerGuardedApp(hostPackage, target, onAsyncComplete) { guard ->
        val (context, processName, guardFile, guardSig, resetEpoch) = guard
        val missedScanners = LinkedHashMap<String, (DexKitBridge) -> Map<String, String>?>()

        val modern = runCatching {
            val direct = runCatching {
                loader.loadClass("com.android.packageinstaller.v2.ui.fragments.InstallationFragment")
            }.getOrNull()
            if (direct != null) {
                installModernErrorUiHook(loader, direct)
            } else {
                val cached = DexFeatureCache.readCachedAppFeature(
                    DexFeatureCache.FEATURE_INSTALLER_MODERN,
                    target,
                    context,
                )
                when {
                    cached == null -> {
                        missedScanners[DexFeatureCache.FEATURE_INSTALLER_MODERN] =
                            DexFeatureCache::scanInstallerModernUi
                        null
                    }
                    cached.ready -> {
                        val clsName = cached.bindings["fragmentClass"] ?: return@runCatching null
                        installModernErrorUiHook(loader, loader.loadClass(clsName))
                    }
                    else -> null
                }
            }
        }.getOrElse {
            Log.w(TAG, "Modern installer error layout unsupported", it)
            null
        }

        val dialog = runCatching {
            val direct = runCatching {
                loader.loadClass("com.android.packageinstaller.v2.ui.fragments.InstallFailedFragment") to
                    loader.loadClass("com.android.packageinstaller.v2.model.InstallFailed")
            }.getOrNull()
            if (direct != null) {
                installDialogErrorUiHook(direct.first, direct.second)
            } else {
                val cached = DexFeatureCache.readCachedAppFeature(
                    DexFeatureCache.FEATURE_INSTALLER_DIALOG,
                    target,
                    context,
                )
                when {
                    cached == null -> {
                        missedScanners[DexFeatureCache.FEATURE_INSTALLER_DIALOG] =
                            DexFeatureCache::scanInstallerDialogUi
                        null
                    }
                    cached.ready -> {
                        val fragClass = loader.loadClass(cached.bindings["fragmentClass"] ?: return@runCatching null)
                        val failedClass = loader.loadClass(cached.bindings["failedClass"] ?: return@runCatching null)
                        installDialogErrorUiHook(fragClass, failedClass)
                    }
                    else -> null
                }
            }
        }.getOrElse {
            Log.w(TAG, "Dialog installer error layout unsupported", it)
            null
        }

        val legacy = runCatching {
            val direct = runCatching {
                loader.loadClass("com.android.packageinstaller.InstallFailed")
            }.getOrNull()
            if (direct != null) {
                installLegacyErrorUiHook(direct)
            } else {
                val cached = DexFeatureCache.readCachedAppFeature(
                    DexFeatureCache.FEATURE_INSTALLER_LEGACY,
                    target,
                    context,
                )
                when {
                    cached == null -> {
                        missedScanners[DexFeatureCache.FEATURE_INSTALLER_LEGACY] =
                            DexFeatureCache::scanInstallerLegacyUi
                        null
                    }
                    cached.ready -> {
                        val activityClass = loader.loadClass(cached.bindings["activityClass"] ?: return@runCatching null)
                        installLegacyErrorUiHook(activityClass)
                    }
                    else -> null
                }
            }
        }.getOrElse {
            Log.w(TAG, "Legacy installer error layout unsupported", it)
            null
        }

        val syncMethods = listOfNotNull(modern, dialog, legacy)
        val syncReady = syncMethods.isNotEmpty()
        if (syncReady) {
            installAppDeopt("installer_ui", loader, syncMethods, context)
            installerLoader = loader
            scheduleHealthy(
                scopeKey = "installer",
                delayMs = APP_HEALTHY_DELAY_MS,
                guardFile = guardFile,
                guardSignature = guardSig,
                resetEpoch = resetEpoch,
                host = hostPackage,
                processName = processName,
            )
        }

        if (missedScanners.isNotEmpty()) {
            // キャッシュミス分は 1 つの DexKitBridge でまとめてバックグラウンド探索する
            val expectedGen = reloadGeneration.get()
            val outcome = runAsyncRegistration(
                executor = dexWorker,
                onComplete = if (syncReady) null else guard.onAsyncComplete,
                onSubmitFailure = { Log.w(TAG, "Failed to submit installer UI DexKit scan", it) },
            ) {
                if (reloadGeneration.get() != expectedGen) return@runAsyncRegistration
                val batch = DexFeatureCache.resolveAppFeaturesBatch(
                    features = missedScanners,
                    target = target,
                    context = currentContext(),
                )
                if (reloadGeneration.get() != expectedGen) return@runAsyncRegistration
                val asyncMethods = mutableListOf<Method>()
                batch[DexFeatureCache.FEATURE_INSTALLER_MODERN]?.get("fragmentClass")?.let { clsName ->
                    runCatching {
                        installModernErrorUiHook(loader, loader.loadClass(clsName))
                    }.onSuccess { asyncMethods.add(it) }.onFailure {
                        Log.w(TAG, "Modern installer error layout unsupported (async)", it)
                    }
                }
                batch[DexFeatureCache.FEATURE_INSTALLER_DIALOG]?.let { bindings ->
                    val fragName = bindings["fragmentClass"]
                    val failedName = bindings["failedClass"]
                    if (fragName != null && failedName != null) {
                        runCatching {
                            installDialogErrorUiHook(loader.loadClass(fragName), loader.loadClass(failedName))
                        }.onSuccess { asyncMethods.add(it) }.onFailure {
                            Log.w(TAG, "Dialog installer error layout unsupported (async)", it)
                        }
                    }
                }
                batch[DexFeatureCache.FEATURE_INSTALLER_LEGACY]?.get("activityClass")?.let { clsName ->
                    runCatching {
                        installLegacyErrorUiHook(loader.loadClass(clsName))
                    }.onSuccess { asyncMethods.add(it) }.onFailure {
                        Log.w(TAG, "Legacy installer error layout unsupported (async)", it)
                    }
                }
                if (reloadGeneration.get() != expectedGen) return@runAsyncRegistration
                if (asyncMethods.isNotEmpty()) {
                    // 同じ機能のセッションを置き換えるので、同期登録済みのメソッドも含める。
                    installAppDeopt("installer_ui", loader, syncMethods + asyncMethods, context)
                    if (reloadGeneration.get() != expectedGen) return@runAsyncRegistration
                    installerLoader = loader
                    scheduleHealthy(
                        scopeKey = "installer",
                        delayMs = APP_HEALTHY_DELAY_MS,
                        guardFile = guardFile,
                        guardSignature = guardSig,
                        resetEpoch = resetEpoch,
                        host = hostPackage,
                        processName = processName,
                    )
                } else if (!syncReady && batch.size == missedScanners.size) {
                    // 全スキャンが正常完了しフック不要と判明した場合のみストライクを解消する
                    CrashGuard.markHealthy(guardFile, guardSig, resetEpoch = resetEpoch)
                    reportGuardStatus(hostPackage, processName, blocked = false, strikes = 0, resetEpoch = resetEpoch)
                }
            }
            // 同期登録済みなら追加の探索を待たずに旧フックを解除する。
            if (!syncReady) return@registerGuardedApp outcome
        } else if (!syncReady) {
            CrashGuard.markHealthy(guardFile, guardSig, resetEpoch = resetEpoch)
            reportGuardStatusAsync(hostPackage, processName, blocked = false, strikes = 0, resetEpoch = resetEpoch)
        }
        RegistrationOutcome.COMPLETED
    }

    private fun installModernErrorUiHook(loader: ClassLoader, fragment: Class<*>): Method {
        val stage = loader.loadClass("com.android.packageinstaller.v2.model.InstallStage")
        val failed = loader.loadClass("com.android.packageinstaller.v2.model.InstallFailed")
        check(stage.isAssignableFrom(failed))
        val update = fragment.getDeclaredMethod("updateUI")
        check(update.returnType == Void.TYPE)
        val current = fragment.getDeclaredMethod("getCurrentInstallStage")
        check(stage.isAssignableFrom(current.returnType))
        val isAdded = fragment.getMethod("isAdded")
        check(isAdded.returnType == Boolean::class.javaPrimitiveType)
        val legacyCode = failed.getDeclaredField("legacyCode").apply { isAccessible = true }
        val statusMessage = failed.getDeclaredField("message").apply { isAccessible = true }
        check(legacyCode.type == Int::class.javaPrimitiveType && statusMessage.type == String::class.java)
        val dialog = fragment.getDeclaredField("mDialog").apply { isAccessible = true }
        val messageView = fragment.getDeclaredField("mCustomMessageTextView").apply { isAccessible = true }
        check(Dialog::class.java.isAssignableFrom(dialog.type))
        check(TextView::class.java.isAssignableFrom(messageView.type))

        hook(update).setId("explain-modern-install-error")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                hotReloadGate.invoke(chain) {
                    val result = chain.proceed()
                    if (explainsInstallErrors()) runCatching {
                        val instance = chain.thisObject ?: return@runCatching
                        if (isAdded.invoke(instance) != true) return@runCatching
                        val failure = current.invoke(instance)?.takeIf { failed.isInstance(it) }
                            ?: return@runCatching
                        val view = messageView.get(instance) as? TextView ?: return@runCatching
                        val popup = dialog.get(instance) as? Dialog ?: return@runCatching
                        val reason = explain(view.context, legacyCode.getInt(failure),
                            statusMessage.get(failure) as? String) ?: return@runCatching
                        popup.setTitle(reason.first)
                        view.text = reason.second
                        view.visibility = View.VISIBLE
                    }.onFailure { Log.w(TAG, "Could not display install failure reason", it) }
                    result
                }
            }
        Log.i(TAG, "INSTALL_ERROR_UI_READY modern")
        return update
    }

    private fun installDialogErrorUiHook(fragment: Class<*>, failed: Class<*>): Method {
        val create = fragment.getDeclaredMethod("onCreateDialog", Bundle::class.java)
        check(Dialog::class.java.isAssignableFrom(create.returnType))
        val data = fragment.getDeclaredField("mDialogData").apply { isAccessible = true }
        check(data.type == failed)
        val legacyCode = failed.getDeclaredField("legacyCode").apply { isAccessible = true }
        val statusMessage = failed.getDeclaredField("message").apply { isAccessible = true }
        check(legacyCode.type == Int::class.javaPrimitiveType && statusMessage.type == String::class.java)

        hook(create).setId("explain-dialog-install-error")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                hotReloadGate.invoke(chain) {
                    val result = chain.proceed()
                    if (explainsInstallErrors()) runCatching {
                        val popup = result as? Dialog ?: return@runCatching
                        val failure = data.get(chain.thisObject) ?: return@runCatching
                        val reason = explain(popup.context, legacyCode.getInt(failure),
                            statusMessage.get(failure) as? String) ?: return@runCatching
                        popup.setOnShowListener {
                            runCatching { showDetailedError(popup, reason) }
                                .onFailure { Log.w(TAG, "Could not display install failure reason", it) }
                        }
                    }.onFailure { Log.w(TAG, "Could not prepare install failure reason", it) }
                    result
                }
            }
        Log.i(TAG, "INSTALL_ERROR_UI_READY dialog")
        return create
    }

    private fun installLegacyErrorUiHook(activityClass: Class<*>): Method {
        check(Activity::class.java.isAssignableFrom(activityClass))
        val create = activityClass.getDeclaredMethod("onCreate", Bundle::class.java)
        check(create.returnType == Void.TYPE)
        val dialog = activityClass.getDeclaredField("mDialog").apply { isAccessible = true }
        check(Dialog::class.java.isAssignableFrom(dialog.type))

        hook(create).setId("explain-legacy-install-error")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                hotReloadGate.invoke(chain) {
                    val result = chain.proceed()
                    if (explainsInstallErrors()) runCatching {
                        val activity = chain.thisObject as? Activity ?: return@runCatching
                        val popup = dialog.get(activity) as? Dialog ?: return@runCatching
                        val code = activity.intent.getIntExtra("android.content.pm.extra.LEGACY_STATUS", -110)
                        val raw = activity.intent.getStringExtra("android.content.pm.extra.STATUS_MESSAGE")
                        val reason = explain(activity, code, raw) ?: return@runCatching
                        showDetailedError(popup, reason)
                    }.onFailure { Log.w(TAG, "Could not display legacy install failure reason", it) }
                    result
                }
            }
        Log.i(TAG, "INSTALL_ERROR_UI_READY legacy")
        return create
    }

    private fun showDetailedError(popup: Dialog, reason: Pair<String, String>) {
        val context = popup.context
        val ids = listOf("install_failed", "install_failed_blocked",
            "install_failed_conflict", "install_failed_incompatible", "install_failed_invalid_apk")
        val views = ids.mapNotNull { name ->
            context.resources.getIdentifier(name, "id", context.packageName)
                .takeIf { it != 0 }?.let { popup.findViewById<TextView>(it) }
        }
        val text = views.firstOrNull() ?: return
        views.forEach { it.visibility = View.GONE }
        popup.setTitle(reason.first)
        text.text = reason.second
        text.visibility = View.VISIBLE
    }

    private fun explain(context: Context, code: Int, raw: String?): Pair<String, String>? {
        if (code >= 0) return null
        val module = context.createPackageContext(BuildConfig.APPLICATION_ID, Context.CONTEXT_IGNORE_SECURITY)
        val reason = InstallErrorReason.fromLegacyCode(code, code in samsungInstallCodes)
        val title = module.getString(reason.title)
        val detail = module.getString(reason.detail)
        val system = raw?.replace(Regex("\\s+"), " ")?.trim()?.take(180)
        val body = buildString {
            append(detail)
            append("\n\n")
            append(module.getString(R.string.error_code, code))
            if (!system.isNullOrEmpty()) {
                append("\n")
                append(module.getString(R.string.error_system_detail, system))
            }
        }
        return title to body
    }

    private fun systemDexFeature(feature: String): Map<String, String> {
        val prefs = systemDexPrefs
            ?: runCatching { getRemotePreferences(DexFeatureCache.SYSTEM_PREFS_GROUP) }.getOrNull()
                ?.also { systemDexPrefs = it }
        return DexFeatureCache.readSystemFeature(prefs, feature)
    }

    @SuppressLint("BlockedPrivateApi", "SoonBlockedPrivateApi")
    private fun register(loader: ClassLoader): Boolean {
        val guardFile = CrashGuard.systemServerFile()
        val guardSig = CrashGuard.hostSignatureForSystemServer()
        val resetEpoch = guardResetEpoch()
        val allowed = CrashGuard.beginAttempt(
            guardFile, guardSig, resetEpoch = resetEpoch,
            nowMs = System.currentTimeMillis(), pid = Process.myPid(),
        )
        if (!allowed) {
            reportGuardStatusAsync(
                host = GuardStatusStore.HOST_SYSTEM_SERVER,
                processName = GuardStatusStore.HOST_SYSTEM_SERVER,
                blocked = true,
                strikes = CrashGuard.readCurrentStrikes(guardFile),
                resetEpoch = resetEpoch,
                delayMs = SYSTEM_SERVER_BLOCKED_REPORT_DELAY_MS,
            )
            return false
        }
        val deoptAttempted = HashSet<Executable>()
        val lowTargetReady = runCatching { registerLowTargetSdk(loader, deoptAttempted) }.getOrElse {
            Log.w(TAG, "Low target SDK layout unsupported", it)
            false
        }
        val signatureReady = runCatching { registerSignatureUpdate(loader, deoptAttempted) }.getOrElse {
            Log.w(TAG, "Signature update layout unsupported", it)
            false
        }
        if (signatureReady) runCatching { registerOwnedPermissionUpdate(loader, deoptAttempted) }.onFailure {
            Log.w(TAG, "Own-permission update layout unsupported", it)
        }
        val downgradeReady = runCatching { registerDowngrade(loader, deoptAttempted) }.getOrElse {
            Log.w(TAG, "Downgrade check layout unsupported", it)
            false
        }
        val verifierReady = runCatching { registerSelectedVerificationBypass(loader, deoptAttempted) }.getOrElse {
            Log.w(TAG, "Verification layout unsupported", it)
            false
        }
        val ready = lowTargetReady || signatureReady || downgradeReady || verifierReady
        if (ready) {
            hostLoader = loader
            // system_server はブート後半の安定稼働を待ってから markHealthy を遅延実行する
            scheduleHealthy(
                scopeKey = "system_server",
                delayMs = SYSTEM_SERVER_HEALTHY_DELAY_MS,
                guardFile = guardFile,
                guardSignature = guardSig,
                resetEpoch = resetEpoch,
                host = GuardStatusStore.HOST_SYSTEM_SERVER,
                processName = GuardStatusStore.HOST_SYSTEM_SERVER,
            )
        }
        return ready
    }

    /** system_server ではネイティブ解析を行わず、リフレクションで列挙したメンバーだけを対象にする。 */
    private fun deoptimizeSystemClasses(deoptAttempted: MutableSet<Executable>, vararg classes: Class<*>) {
        InlineDeoptimizer.deoptimizeClasses(
            this,
            *classes,
            attempted = deoptAttempted,
            onError = { member, error -> Log.w(TAG, "deoptimize failed: $member", error) },
        )
    }

    private fun registerSelectedVerificationBypass(
        loader: ClassLoader,
        deoptAttempted: MutableSet<Executable>,
    ): Boolean {
        val cached = systemDexFeature(DexFeatureCache.FEATURE_PM_VERIFICATION)
        val session = loader.loadClass(cached["class"] ?: "com.android.server.pm.VerifyingSession")
        val handle = session.getDeclaredMethod(cached["method"] ?: "handleStartVerify")
        check(handle.returnType == Void.TYPE)
        val flags = session.getDeclaredField("mInstallFlags").apply { isAccessible = true }
        check(flags.type == Int::class.javaPrimitiveType)
        val lite = session.getDeclaredField("mPackageLite").apply { isAccessible = true }
        check(lite.type.name == "android.content.pm.parsing.PackageLite")
        val name = lite.type.getDeclaredMethod("getPackageName")
        check(name.returnType == String::class.java)
        hook(handle).setId("selected-verification-bypass")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                hotReloadGate.invoke(chain) {
                    val instance = chain.thisObject ?: return@invoke chain.proceed()
                    val incoming = runCatching { name.invoke(lite.get(instance)) as? String }.getOrNull()
                    if (incoming == null || !skipsVerification()) return@invoke chain.proceed()
                    val previous = flags.getInt(instance)
                    if (previous and INSTALL_APEX != 0) return@invoke chain.proceed()
                    val applied = runCatching {
                        flags.setInt(instance, previous or INSTALL_DISABLE_VERIFICATION)
                        flags.getInt(instance) and INSTALL_DISABLE_VERIFICATION != 0
                    }.getOrDefault(false)
                    if (!applied) {
                        runCatching { flags.setInt(instance, previous) }
                        return@invoke chain.proceed()
                    }
                    try {
                        Log.i(TAG, "INSTALL_VERIFICATION_SKIPPED package=$incoming")
                        chain.proceed()
                    } finally {
                        flags.setInt(instance, previous)
                    }
                }
            }
        deoptimizeSystemClasses(deoptAttempted, session)
        Log.i(TAG, "INSTALL_VERIFICATION_BYPASS_READY")
        return true
    }

    private fun registerDowngrade(loader: ClassLoader, deoptAttempted: MutableSet<Executable>): Boolean {
        val cached = systemDexFeature(DexFeatureCache.FEATURE_PM_DOWNGRADE)
        val service = loader.loadClass(cached["class"] ?: "com.android.server.pm.PackageManagerService")
        val packageInfo = loader.loadClass("android.content.pm.PackageInfoLite")
        val verify = service.getDeclaredMethod(
            cached["method"] ?: "verifyReplacingVersionCode",
            packageInfo,
            Long::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        check(verify.returnType == AndroidPair::class.java)
        val packageName = packageInfo.getField("packageName")
        check(packageName.type == String::class.java)
        val settings = service.getDeclaredField("mSettings").apply { isAccessible = true }
        check(settings.type.name == "com.android.server.pm.Settings")
        val packageSetting = loader.loadClass("com.android.server.pm.PackageSetting")
        val lookup = settings.type.getDeclaredMethod("getPackageLPr", String::class.java)
        check(lookup.returnType == packageSetting)
        val isSystem = packageSetting.getDeclaredMethod("isSystem")
        val isApex = packageSetting.getDeclaredMethod("isApex")
        val hasSharedUser = packageSetting.getDeclaredMethod("hasSharedUser")
        check(listOf(isSystem, isApex, hasSharedUser).all {
            it.returnType == Boolean::class.javaPrimitiveType && it.parameterCount == 0
        })

        hook(verify).setId("global-version-downgrade")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                hotReloadGate.invoke(chain) {
                    val result = chain.proceed()
                    val pair = result as? AndroidPair<*, *> ?: return@invoke result
                    if (pair.first != VERSION_DOWNGRADE) return@invoke result
                    if (!allowsDowngrade()) return@invoke result
                    val incoming = runCatching { packageName.get(chain.getArg(0)) as? String }.getOrNull()
                        ?.takeIf { it.isNotBlank() } ?: return@invoke result
                    val flags = chain.getArg(2) as? Int ?: return@invoke result
                    if (flags and INSTALL_APEX != 0 ||
                        (pair.second as? String)?.contains("corrupt", ignoreCase = true) == true) {
                        return@invoke result
                    }
                    val eligible = runCatching {
                        val existing = lookup.invoke(settings.get(chain.thisObject), incoming)
                            ?: return@runCatching false
                        isSystem.invoke(existing) == false && isApex.invoke(existing) == false &&
                            hasSharedUser.invoke(existing) == false
                    }.getOrDefault(false)
                    if (!eligible) return@invoke result
                    Log.i(TAG, "VERSION_DOWNGRADE_ALLOWED package=$incoming")
                    AndroidPair.create(1, null)
                }
            }
        deoptimizeSystemClasses(deoptAttempted, service)
        Log.i(TAG, "VERSION_DOWNGRADE_HOOK_READY")
        return true
    }

    private fun registerLowTargetSdk(loader: ClassLoader, deoptAttempted: MutableSet<Executable>): Boolean {
        val cached = systemDexFeature(DexFeatureCache.FEATURE_PM_LOW_TARGET)
        val request = loader.loadClass("com.android.server.pm.InstallRequest")
        val helper = loader.loadClass(cached["class"] ?: "com.android.server.pm.InstallPackageHelper")
        val prepareNames = listOfNotNull(cached["method"], "preparePackage", "preparePackageLI").distinct()
        val prepare = prepareNames.firstNotNullOfOrNull { name ->
            runCatching { helper.getDeclaredMethod(name, request) }.getOrNull()
        } ?: error("Unrecognized package preparation method")
        check(prepare.returnType == Void.TYPE)
        val args = request.getDeclaredField("mInstallArgs").apply { isAccessible = true }
        check(args.type.name == "com.android.server.pm.InstallArgs")
        val flags = args.type.getDeclaredField("mInstallFlags").apply { isAccessible = true }
        check(flags.type == Int::class.javaPrimitiveType)
        val lowTargetMask = PackageManager::class.java
            .getDeclaredField("INSTALL_BYPASS_LOW_TARGET_SDK_BLOCK")
            .apply { isAccessible = true }.getInt(null)
        val mutableFlags = !Modifier.isFinal(flags.modifiers)
        val scopedFlag = if (mutableFlags) TemporaryInstallFlag(args, flags, lowTargetMask) else null

        val transaction = HookTransaction { Log.w(TAG, "Failed to roll back low target SDK hook", it) }
        try {
            if (!mutableFlags) {
                val getFlags = request.getDeclaredMethod("getInstallFlags")
                check(getFlags.returnType == Int::class.javaPrimitiveType && getFlags.parameterCount == 0)
                val getFlagsHook = hook(getFlags).setId("legacy-sdk-request-flags")
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        hotReloadGate.invoke(chain) {
                            val original = chain.proceed()
                            if (chain.thisObject === preparingLowTargetRequest.get() &&
                                allowsLowTargetSdk() && original is Int) {
                                original or lowTargetMask
                            } else original
                        }
                    }
                transaction.addHook(getFlagsHook)
            }

            val prepareHook = hook(prepare).setId("legacy-sdk-package-prepare")
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    hotReloadGate.invoke(chain) {
                        if (!allowsLowTargetSdk()) return@invoke chain.proceed()
                        val requestObject = chain.getArg(0) ?: return@invoke chain.proceed()
                        val previous = preparingLowTargetRequest.get()
                        val change = scopedFlag?.let { runCatching { it.addTo(requestObject) }.getOrNull() }
                        if (!mutableFlags) preparingLowTargetRequest.set(requestObject)
                        try {
                            chain.proceed()
                        } finally {
                            if (!mutableFlags) {
                                if (previous == null) preparingLowTargetRequest.remove()
                                else preparingLowTargetRequest.set(previous)
                            }
                            if (change != null) runCatching { change.close() }.onFailure {
                                Log.w(TAG, "Could not restore the scoped install flag", it)
                            }
                        }
                    }
                }
            transaction.addHook(prepareHook)
            deoptimizeSystemClasses(deoptAttempted, helper, request)
            Log.i(TAG, "INSTALL_COMPAT_HOOK_READY ${prepare.name} ${if (mutableFlags) "mutable" else "getter"}")
            transaction.commit()
        } catch (error: Throwable) {
            transaction.rollback()
            throw error
        }
        return true
    }

    private fun registerSignatureUpdate(
        loader: ClassLoader,
        deoptAttempted: MutableSet<Executable>,
    ): Boolean {
        val cached = systemDexFeature(DexFeatureCache.FEATURE_PM_SIGNATURE)
        val request = loader.loadClass("com.android.server.pm.InstallRequest")
        val helper = loader.loadClass(cached["prepareClass"] ?: "com.android.server.pm.InstallPackageHelper")
        val prepareNames = listOfNotNull(cached["prepareMethod"], "preparePackage", "preparePackageLI").distinct()
        val prepare = prepareNames.firstNotNullOfOrNull { name ->
            runCatching { helper.getDeclaredMethod(name, request) }.getOrNull()
        } ?: error("Unrecognized package preparation method")
        check(prepare.returnType == Void.TYPE)
        val packageLiteField = request.getDeclaredField("mPackageLite").apply { isAccessible = true }
        check(packageLiteField.type.name == "android.content.pm.parsing.PackageLite")
        val getPackageName = packageLiteField.type.getDeclaredMethod("getPackageName")
        check(getPackageName.returnType == String::class.java)

        val packageSetting = loader.loadClass("com.android.server.pm.PackageSetting")
        val sharedUser = loader.loadClass("com.android.server.pm.SharedUserSetting")
        val signingDetails = loader.loadClass("android.content.pm.SigningDetails")
        val verifier = loader.loadClass(cached["verifierClass"] ?: "com.android.server.pm.PackageManagerServiceUtils")
            .getDeclaredMethod(
                cached["verifierMethod"] ?: "verifySignatures",
                packageSetting,
                sharedUser,
                packageSetting,
                signingDetails,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            )
        check(verifier.returnType == Boolean::class.javaPrimitiveType)
        val packageNameField = packageSetting.getDeclaredField("mName").apply { isAccessible = true }
        check(packageNameField.type == String::class.java)
        val capability = signingDetails.getDeclaredMethod("checkCapability", signingDetails,
            Int::class.javaPrimitiveType)
        check(capability.returnType == Boolean::class.javaPrimitiveType)

        val transaction = HookTransaction { Log.w(TAG, "Failed to roll back signature update hook", it) }
        try {
            val capabilityHook = hook(capability).setId("global-signature-capability")
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    hotReloadGate.invoke(chain) {
                        if (preparingSignaturePackage.get() == null || chain.getArg(1) != 1) {
                            return@invoke chain.proceed()
                        }
                        val result = chain.proceed()
                        if (result == false) true else result
                    }
                }
            transaction.addHook(capabilityHook)

            val prepareHook = hook(prepare).setId("global-signature-package-prepare")
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    hotReloadGate.invoke(chain) {
                        if (!allowsSignatureUpdate()) return@invoke chain.proceed()
                        val packageLite = packageLiteField.get(chain.getArg(0))
                        val candidate = packageLite?.let { getPackageName.invoke(it) as? String }
                            ?.takeIf { it.isNotBlank() } ?: return@invoke chain.proceed()
                        val prior = preparingSignaturePackage.get()
                        preparingSignaturePackage.set(candidate)
                        try {
                            chain.proceed()
                        } finally {
                            if (prior == null) preparingSignaturePackage.remove()
                            else preparingSignaturePackage.set(prior)
                        }
                    }
                }
            transaction.addHook(prepareHook)

            val verifierHook = hook(verifier).setId("global-signature-update")
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    hotReloadGate.invoke(chain) {
                        val eligible = allowsSignatureUpdate() && chain.getArg(0) != null &&
                            chain.getArg(1) == null && chain.getArg(2) == null
                        if (!eligible) return@invoke chain.proceed()
                        val requested = packageNameField.get(chain.getArg(0)) as? String
                        if (requested.isNullOrBlank()) return@invoke chain.proceed()
                        try {
                            chain.proceed()
                        } catch (failure: Throwable) {
                            val cause = if (failure is java.lang.reflect.InvocationTargetException) failure.targetException else failure
                            val error = runCatching {
                                cause.javaClass.getDeclaredField("error").apply { isAccessible = true }.getInt(cause)
                            }.getOrNull()
                            if (error != UPDATE_INCOMPATIBLE) throw failure
                            Log.w(TAG, "Allowing signature update for $requested")
                            false
                        }
                    }
                }
            transaction.addHook(verifierHook)

            deoptimizeSystemClasses(deoptAttempted, helper, verifier.declaringClass, signingDetails)
            Log.i(TAG, "SIGNATURE_UPDATE_HOOK_READY")
            transaction.commit()
        } catch (error: Throwable) {
            transaction.rollback()
            throw error
        }
        return true
    }

    private fun registerOwnedPermissionUpdate(
        loader: ClassLoader,
        deoptAttempted: MutableSet<Executable>,
    ): Boolean {
        val cached = systemDexFeature(DexFeatureCache.FEATURE_PM_OWNED_PERMISSION)
        val helper = loader.loadClass(cached["class"] ?: "com.android.server.pm.InstallPackageHelper")
        val parsed = loader.loadClass("com.android.internal.pm.parsing.pkg.ParsedPackage")
        val methodNames = listOfNotNull(cached["method"], "doesSignatureMatchForPermissions").distinct()
        val permissionCheck = methodNames.firstNotNullOfOrNull { name ->
            runCatching {
                helper.getDeclaredMethod(name, String::class.java, parsed, Int::class.javaPrimitiveType)
            }.getOrNull()
        } ?: helper.declaredMethods.singleOrNull { method ->
            method.returnType == Boolean::class.javaPrimitiveType &&
                method.parameterTypes.contentEquals(arrayOf(String::class.java, parsed,
                    Int::class.javaPrimitiveType))
        } ?: error("Permission signature check not found")
        check(permissionCheck.returnType == Boolean::class.javaPrimitiveType)
        val getName = parsed.getMethod("getPackageName")
        val getSharedUserId = parsed.getMethod("getSharedUserId")
        check(getName.returnType == String::class.java &&
            getSharedUserId.returnType == String::class.java)

        val service = loader.loadClass("com.android.server.pm.PackageManagerService")
        val pm = helper.getDeclaredField("mPm").apply { isAccessible = true }
        check(pm.type == service)
        val settings = service.getDeclaredField("mSettings").apply { isAccessible = true }
        check(settings.type.name == "com.android.server.pm.Settings")
        val packageSetting = loader.loadClass("com.android.server.pm.PackageSetting")
        val lookup = settings.type.getDeclaredMethod("getPackageLPr", String::class.java)
        check(lookup.returnType == packageSetting)
        val isSystem = packageSetting.getDeclaredMethod("isSystem")
        val isApex = packageSetting.getDeclaredMethod("isApex")
        val hasSharedUser = packageSetting.getDeclaredMethod("hasSharedUser")
        check(listOf(isSystem, isApex, hasSharedUser).all {
            it.returnType == Boolean::class.javaPrimitiveType && it.parameterCount == 0
        })

        hook(permissionCheck).setId("global-own-permission-signature")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                hotReloadGate.invoke(chain) {
                    val result = chain.proceed()
                    if (result != false || !allowsSignatureUpdate()) return@invoke result
                    val owner = chain.getArg(0) as? String ?: return@invoke result
                    val incomingPackage = chain.getArg(1) ?: return@invoke result
                    val incoming = runCatching { getName.invoke(incomingPackage) as? String }.getOrNull()
                        ?: return@invoke result
                    if (owner != incoming || incoming != preparingSignaturePackage.get()) {
                        return@invoke result
                    }
                    val eligible = runCatching {
                        val sharedUserId = getSharedUserId.invoke(incomingPackage) as? String
                        if (!sharedUserId.isNullOrBlank()) return@runCatching false
                        val existing = lookup.invoke(settings.get(pm.get(chain.thisObject)), owner)
                            ?: return@runCatching false
                        isSystem.invoke(existing) == false && isApex.invoke(existing) == false &&
                            hasSharedUser.invoke(existing) == false
                    }.getOrDefault(false)
                    if (!eligible) return@invoke result
                    Log.i(TAG, "OWN_PERMISSION_SIGNATURE_ALLOWED package=$incoming")
                    true
                }
            }
        deoptimizeSystemClasses(deoptAttempted, helper)
        Log.i(TAG, "OWN_PERMISSION_SIGNATURE_HOOK_READY ${permissionCheck.name}")
        return true
    }

    private companion object {
        const val TAG = "PackageInstallerCompat"
        const val UPDATE_INCOMPATIBLE = -7
        const val VERSION_DOWNGRADE = -25
        const val INSTALL_APEX = 0x20000
        const val INSTALL_DISABLE_VERIFICATION = 0x80000
        const val SYSTEM_SERVER_HEALTHY_DELAY_MS = 60_000L
        const val APP_HEALTHY_DELAY_MS = 20_000L
        const val SYSTEM_SERVER_BLOCKED_REPORT_DELAY_MS = 30_000L
    }
}
