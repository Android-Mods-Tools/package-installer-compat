package net.ryuya_dev.packageinstallercompat

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.util.Pair as AndroidPair
import android.view.View
import android.widget.TextView
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.lang.reflect.Modifier

class HookEntry : XposedModule() {
    private var hostLoader: ClassLoader? = null
    private var installerLoader: ClassLoader? = null
    private var galaxyStoreLoader: ClassLoader? = null
    private var playStoreLoader: ClassLoader? = null
    private var hostApkPath: String? = null
    private var hostDataDir: String? = null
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
    @Volatile private var preferences: SharedPreferences? = null
    @Volatile private var systemDexPrefs: SharedPreferences? = null
    @Volatile private var remoteFlags = RemoteFlags.MISSING
    @Volatile private var remoteFlagsReadAt = 0L

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        register(param.classLoader)
    }

    override fun onPackageReady(param: PackageReadyParam) {
        val apkPath = param.applicationInfo.sourceDir
        val dataDir = param.applicationInfo.dataDir
        if (param.isFirstPackage && param.packageName in INSTALLER_PACKAGES &&
            Application.getProcessName() == param.packageName) {
            hostApkPath = apkPath
            hostDataDir = dataDir
            registerInstallerUi(param.classLoader, apkPath, dataDir)
        } else if (param.isFirstPackage && param.packageName == GALAXY_STORE_PACKAGE) {
            hostApkPath = apkPath
            hostDataDir = dataDir
            runCatching { registerGalaxyStore(param.classLoader, apkPath, dataDir) }
                .onFailure { Log.w(TAG, "Galaxy Store signature precheck unsupported", it) }
        } else if (param.packageName == PLAY_STORE_PACKAGE &&
            playStoreLoader !== param.classLoader) {
            hostApkPath = apkPath
            hostDataDir = dataDir
            runCatching { registerPlayStore(param.classLoader, apkPath, dataDir) }
                .onFailure { Log.w(TAG, "Play Store certificate match unsupported", it) }
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val loader = hostLoader ?: installerLoader ?: galaxyStoreLoader ?: playStoreLoader ?: return false
        param.setSavedInstanceState(arrayListOf<Any?>(loader, hostApkPath, hostDataDir))
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        val saved = param.savedInstanceState
        val loader = when (saved) {
            is ClassLoader -> saved
            is List<*> -> saved.getOrNull(0) as? ClassLoader
            else -> null
        } ?: return
        val savedApk = (saved as? List<*>)?.getOrNull(1) as? String ?: currentApk(loader)
        val savedDataDir = (saved as? List<*>)?.getOrNull(2) as? String ?: currentDataDir()
        hostApkPath = savedApk
        hostDataDir = savedDataDir
        val ready = if (param.isSystemServer) register(loader)
            else if (param.processName in INSTALLER_PACKAGES) registerInstallerUi(loader, savedApk, savedDataDir)
            else if (param.processName.startsWith(GALAXY_STORE_PACKAGE)) runCatching {
                registerGalaxyStore(loader, savedApk, savedDataDir)
            }.getOrElse {
                Log.w(TAG, "Galaxy Store signature precheck unsupported after hot reload", it)
                false
            }
            else if (param.processName.startsWith(PLAY_STORE_PACKAGE)) runCatching {
                registerPlayStore(loader, savedApk, savedDataDir)
            }.getOrElse {
                Log.w(TAG, "Play Store certificate match unsupported after hot reload", it)
                false
            }
            else false
        if (ready) {
            param.oldHookHandles.forEach { it.unhook() }
            Log.i(TAG, "ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${Process.myPid()}")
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

    private fun registerGalaxyStore(loader: ClassLoader, apkPath: String?, dataDir: String?): Boolean {
        val guardFile = CrashGuard.appFile(dataDir)
        val guardSig = CrashGuard.hostSignatureForApk(apkPath)
        val resetEpoch = guardResetEpoch()
        if (!CrashGuard.beginAttempt(guardFile, guardSig, resetEpoch = resetEpoch)) return false
        val candidate = discoverStorePrecheck(loader, apkPath, dataDir)
            ?: run {
                Log.w(TAG, "Galaxy Store signature precheck symbol not found")
                CrashGuard.markHealthy(guardFile, guardSig, resetEpoch = resetEpoch)
                return false
            }
        val getGuid = candidate.parameterTypes[0].getMethod("getGUID")
        val callback = candidate.parameterTypes[1].methods.single {
            it.returnType == Void.TYPE &&
                it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType))
        }
        hook(candidate).setId("global-galaxy-store-signature-precheck")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                if (!allowsSignatureUpdate()) return@intercept chain.proceed()
                val requested = runCatching { getGuid.invoke(chain.getArg(0)) as? String }
                    .getOrNull()?.takeIf { it.isNotBlank() } ?: return@intercept chain.proceed()
                val delivered = runCatching { callback.invoke(chain.getArg(1), true) }.isSuccess
                if (!delivered) return@intercept chain.proceed()
                Log.i(TAG, "GALAXY_STORE_SIGNATURE_PRECHECK_ALLOWED package=$requested")
                null
            }
        galaxyStoreLoader = loader
        CrashGuard.markHealthy(guardFile, guardSig, resetEpoch = resetEpoch)
        Log.i(TAG, "GALAXY_STORE_SIGNATURE_PRECHECK_READY ${candidate.declaringClass.name}.${candidate.name}")
        return true
    }

    private fun registerPlayStore(loader: ClassLoader, apkPath: String?, dataDir: String?): Boolean {
        val guardFile = CrashGuard.appFile(dataDir)
        val guardSig = CrashGuard.hostSignatureForApk(apkPath)
        val resetEpoch = guardResetEpoch()
        if (!CrashGuard.beginAttempt(guardFile, guardSig, resetEpoch = resetEpoch)) return false
        val (candidate, packageName) = discoverPlayCertificateMatch(loader, apkPath, dataDir)
            ?: run {
                Log.w(TAG, "Play Store certificate match symbol not found")
                CrashGuard.markHealthy(guardFile, guardSig, resetEpoch = resetEpoch)
                return false
            }
        packageName.isAccessible = true
        hook(candidate).setId("global-play-store-certificate-match")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val result = chain.proceed()
                if (result != false) return@intercept result
                val requested = if (allowsSignatureUpdate()) runCatching {
                    packageName.get(chain.thisObject) as? String
                }.getOrNull()?.takeIf { it.isNotBlank() } else null
                if (requested != null) {
                    Log.i(TAG, "PLAY_STORE_CERTIFICATE_MATCH_ALLOWED package=$requested")
                    true
                } else result
            }
        playStoreLoader = loader
        CrashGuard.markHealthy(guardFile, guardSig, resetEpoch = resetEpoch)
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

    private fun discoverPlayCertificateMatch(
        loader: ClassLoader,
        apkPath: String?,
        dataDir: String?,
    ): Pair<java.lang.reflect.Method, java.lang.reflect.Field>? {
        val apk = apkPath ?: currentApk(loader) ?: return null
        val bindings = DexFeatureCache.resolveAppFeature(
            feature = DexFeatureCache.FEATURE_PLAY_STORE,
            apkPath = apk,
            dataDir = dataDir,
            scanner = DexFeatureCache::scanPlayStoreCertMatch,
        ) ?: return null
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

    private fun discoverStorePrecheck(
        loader: ClassLoader,
        apkPath: String?,
        dataDir: String?,
    ): java.lang.reflect.Method? {
        val apk = apkPath ?: currentApk(loader) ?: return null
        val bindings = DexFeatureCache.resolveAppFeature(
            feature = DexFeatureCache.FEATURE_GALAXY_STORE,
            apkPath = apk,
            dataDir = dataDir,
            scanner = DexFeatureCache::scanGalaxyStorePrecheck,
        ) ?: return null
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

    private fun currentApk(loader: ClassLoader): String? = runCatching {
            val current = Class.forName("android.app.ActivityThread")
                .getDeclaredMethod("currentApplication").invoke(null) as? Application
            current?.applicationInfo?.sourceDir
        }.getOrNull() ?: Regex("zip file \"([^\"]+/base\\.apk)\"")
            .find(loader.toString())?.groupValues?.get(1)

    private fun currentDataDir(): String? = runCatching {
        val current = Class.forName("android.app.ActivityThread")
            .getDeclaredMethod("currentApplication").invoke(null) as? Application
        current?.applicationInfo?.dataDir
    }.getOrNull()

    private fun registerInstallerUi(loader: ClassLoader, apkPath: String?, dataDir: String?): Boolean {
        val guardFile = CrashGuard.appFile(dataDir)
        val guardSig = CrashGuard.hostSignatureForApk(apkPath)
        val resetEpoch = guardResetEpoch()
        if (!CrashGuard.beginAttempt(guardFile, guardSig, resetEpoch = resetEpoch)) return false
        val modern = runCatching { registerModernErrorUi(loader, apkPath, dataDir) }.getOrElse {
            Log.w(TAG, "Modern installer error layout unsupported", it)
            false
        }
        val dialog = runCatching { registerDialogErrorUi(loader, apkPath, dataDir) }.getOrElse {
            Log.w(TAG, "Dialog installer error layout unsupported", it)
            false
        }
        val legacy = runCatching { registerLegacyErrorUi(loader, apkPath, dataDir) }.getOrElse {
            Log.w(TAG, "Legacy installer error layout unsupported", it)
            false
        }
        if (modern || dialog || legacy) installerLoader = loader
        CrashGuard.markHealthy(guardFile, guardSig, resetEpoch = resetEpoch)
        return modern || dialog || legacy
    }

    private fun registerModernErrorUi(loader: ClassLoader, apkPath: String?, dataDir: String?): Boolean {
        val fragment = runCatching {
            loader.loadClass("com.android.packageinstaller.v2.ui.fragments.InstallationFragment")
        }.getOrNull() ?: run {
            val apk = apkPath ?: currentApk(loader) ?: return false
            val bindings = DexFeatureCache.resolveAppFeature(
                feature = DexFeatureCache.FEATURE_INSTALLER_MODERN,
                apkPath = apk,
                dataDir = dataDir,
                scanner = DexFeatureCache::scanInstallerModernUi,
            ) ?: return false
            loader.loadClass(bindings["fragmentClass"] ?: return false)
        }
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
        Log.i(TAG, "INSTALL_ERROR_UI_READY modern")
        return true
    }

    private fun registerDialogErrorUi(loader: ClassLoader, apkPath: String?, dataDir: String?): Boolean {
        val cached = runCatching {
            loader.loadClass("com.android.packageinstaller.v2.ui.fragments.InstallFailedFragment") to
                loader.loadClass("com.android.packageinstaller.v2.model.InstallFailed")
        }.getOrNull() ?: run {
            val apk = apkPath ?: currentApk(loader) ?: return false
            val bindings = DexFeatureCache.resolveAppFeature(
                feature = DexFeatureCache.FEATURE_INSTALLER_DIALOG,
                apkPath = apk,
                dataDir = dataDir,
                scanner = DexFeatureCache::scanInstallerDialogUi,
            ) ?: return false
            val fragClass = loader.loadClass(bindings["fragmentClass"] ?: return false)
            val failedClass = loader.loadClass(bindings["failedClass"] ?: return false)
            fragClass to failedClass
        }
        val (fragment, failed) = cached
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
        Log.i(TAG, "INSTALL_ERROR_UI_READY dialog")
        return true
    }

    private fun registerLegacyErrorUi(loader: ClassLoader, apkPath: String?, dataDir: String?): Boolean {
        val activityClass = runCatching {
            loader.loadClass("com.android.packageinstaller.InstallFailed")
        }.getOrNull() ?: run {
            val apk = apkPath ?: currentApk(loader) ?: return false
            val bindings = DexFeatureCache.resolveAppFeature(
                feature = DexFeatureCache.FEATURE_INSTALLER_LEGACY,
                apkPath = apk,
                dataDir = dataDir,
                scanner = DexFeatureCache::scanInstallerLegacyUi,
            ) ?: return false
            loader.loadClass(bindings["activityClass"] ?: return false)
        }
        check(Activity::class.java.isAssignableFrom(activityClass))
        val create = activityClass.getDeclaredMethod("onCreate", Bundle::class.java)
        check(create.returnType == Void.TYPE)
        val dialog = activityClass.getDeclaredField("mDialog").apply { isAccessible = true }
        check(Dialog::class.java.isAssignableFrom(dialog.type))

        hook(create).setId("explain-legacy-install-error")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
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
        Log.i(TAG, "INSTALL_ERROR_UI_READY legacy")
        return true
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
        val guardSig = Build.FINGERPRINT ?: ""
        val resetEpoch = guardResetEpoch()
        if (!CrashGuard.beginAttempt(guardFile, guardSig, resetEpoch = resetEpoch)) return false
        val lowTargetReady = runCatching { registerLowTargetSdk(loader) }.getOrElse {
            Log.w(TAG, "Low target SDK layout unsupported", it)
            false
        }
        val signatureReady = runCatching { registerSignatureUpdate(loader) }.getOrElse {
            Log.w(TAG, "Signature update layout unsupported", it)
            false
        }
        if (signatureReady) runCatching { registerOwnedPermissionUpdate(loader) }.onFailure {
            Log.w(TAG, "Own-permission update layout unsupported", it)
        }
        val downgradeReady = runCatching { registerDowngrade(loader) }.getOrElse {
            Log.w(TAG, "Downgrade check layout unsupported", it)
            false
        }
        val verifierReady = runCatching { registerSelectedVerificationBypass(loader) }.getOrElse {
            Log.w(TAG, "Verification layout unsupported", it)
            false
        }
        val ready = lowTargetReady || signatureReady || downgradeReady || verifierReady
        if (ready) {
            hostLoader = loader
            CrashGuard.markHealthy(guardFile, guardSig, resetEpoch = resetEpoch)
        }
        return ready
    }

    private fun registerSelectedVerificationBypass(loader: ClassLoader): Boolean {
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
                val instance = chain.thisObject ?: return@intercept chain.proceed()
                val incoming = runCatching { name.invoke(lite.get(instance)) as? String }.getOrNull()
                if (incoming == null || !skipsVerification()) return@intercept chain.proceed()
                val previous = flags.getInt(instance)
                if (previous and INSTALL_APEX != 0) return@intercept chain.proceed()
                val applied = runCatching {
                    flags.setInt(instance, previous or INSTALL_DISABLE_VERIFICATION)
                    flags.getInt(instance) and INSTALL_DISABLE_VERIFICATION != 0
                }.getOrDefault(false)
                if (!applied) {
                    runCatching { flags.setInt(instance, previous) }
                    return@intercept chain.proceed()
                }
                try {
                    Log.i(TAG, "INSTALL_VERIFICATION_SKIPPED package=$incoming")
                    chain.proceed()
                } finally {
                    flags.setInt(instance, previous)
                }
            }
        Log.i(TAG, "INSTALL_VERIFICATION_BYPASS_READY")
        return true
    }

    private fun registerDowngrade(loader: ClassLoader): Boolean {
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
                val result = chain.proceed()
                val pair = result as? AndroidPair<*, *> ?: return@intercept result
                if (pair.first != VERSION_DOWNGRADE) return@intercept result
                if (!allowsDowngrade()) return@intercept result
                val incoming = runCatching { packageName.get(chain.getArg(0)) as? String }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: return@intercept result
                val flags = chain.getArg(2) as? Int ?: return@intercept result
                if (flags and INSTALL_APEX != 0 ||
                    (pair.second as? String)?.contains("corrupt", ignoreCase = true) == true) {
                    return@intercept result
                }
                val eligible = runCatching {
                    val existing = lookup.invoke(settings.get(chain.thisObject), incoming)
                        ?: return@runCatching false
                    isSystem.invoke(existing) == false && isApex.invoke(existing) == false &&
                        hasSharedUser.invoke(existing) == false
                }.getOrDefault(false)
                if (!eligible) return@intercept result
                Log.i(TAG, "VERSION_DOWNGRADE_ALLOWED package=$incoming")
                AndroidPair.create(1, null)
            }
        Log.i(TAG, "VERSION_DOWNGRADE_HOOK_READY")
        return true
    }

    private fun registerLowTargetSdk(loader: ClassLoader): Boolean {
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

        if (!mutableFlags) {
            val getFlags = request.getDeclaredMethod("getInstallFlags")
            check(getFlags.returnType == Int::class.javaPrimitiveType && getFlags.parameterCount == 0)
            hook(getFlags).setId("legacy-sdk-request-flags")
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val original = chain.proceed()
                    if (chain.thisObject === preparingLowTargetRequest.get() &&
                        allowsLowTargetSdk() && original is Int) {
                        original or lowTargetMask
                    } else original
                }
        }

        hook(prepare).setId("legacy-sdk-package-prepare")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                if (!allowsLowTargetSdk()) return@intercept chain.proceed()
                val requestObject = chain.getArg(0) ?: return@intercept chain.proceed()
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
        Log.i(TAG, "INSTALL_COMPAT_HOOK_READY ${prepare.name} ${if (mutableFlags) "mutable" else "getter"}")
        return true
    }

    private fun registerSignatureUpdate(loader: ClassLoader): Boolean {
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

        hook(capability).setId("global-signature-capability")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                if (preparingSignaturePackage.get() == null || chain.getArg(1) != 1) {
                    return@intercept chain.proceed()
                }
                val result = chain.proceed()
                if (result == false) true else result
            }

        hook(prepare).setId("global-signature-package-prepare")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                if (!allowsSignatureUpdate()) return@intercept chain.proceed()
                val packageLite = packageLiteField.get(chain.getArg(0))
                val candidate = packageLite?.let { getPackageName.invoke(it) as? String }
                    ?.takeIf { it.isNotBlank() } ?: return@intercept chain.proceed()
                val prior = preparingSignaturePackage.get()
                preparingSignaturePackage.set(candidate)
                try {
                    chain.proceed()
                } finally {
                    if (prior == null) preparingSignaturePackage.remove()
                    else preparingSignaturePackage.set(prior)
                }
            }

        hook(verifier).setId("global-signature-update")
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val eligible = allowsSignatureUpdate() && chain.getArg(0) != null &&
                    chain.getArg(1) == null && chain.getArg(2) == null
                if (!eligible) return@intercept chain.proceed()
                val requested = packageNameField.get(chain.getArg(0)) as? String
                if (requested.isNullOrBlank()) return@intercept chain.proceed()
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

        Log.i(TAG, "SIGNATURE_UPDATE_HOOK_READY")
        return true
    }

    private fun registerOwnedPermissionUpdate(loader: ClassLoader): Boolean {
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
                val result = chain.proceed()
                if (result != false || !allowsSignatureUpdate()) return@intercept result
                val owner = chain.getArg(0) as? String ?: return@intercept result
                val incomingPackage = chain.getArg(1) ?: return@intercept result
                val incoming = runCatching { getName.invoke(incomingPackage) as? String }.getOrNull()
                    ?: return@intercept result
                if (owner != incoming || incoming != preparingSignaturePackage.get()) {
                    return@intercept result
                }
                val eligible = runCatching {
                    val sharedUserId = getSharedUserId.invoke(incomingPackage) as? String
                    if (!sharedUserId.isNullOrBlank()) return@runCatching false
                    val existing = lookup.invoke(settings.get(pm.get(chain.thisObject)), owner)
                        ?: return@runCatching false
                    isSystem.invoke(existing) == false && isApex.invoke(existing) == false &&
                        hasSharedUser.invoke(existing) == false
                }.getOrDefault(false)
                if (!eligible) return@intercept result
                Log.i(TAG, "OWN_PERMISSION_SIGNATURE_ALLOWED package=$incoming")
                true
            }
        Log.i(TAG, "OWN_PERMISSION_SIGNATURE_HOOK_READY ${permissionCheck.name}")
        return true
    }

    private companion object {
        const val TAG = "PackageInstallerCompat"
        const val UPDATE_INCOMPATIBLE = -7
        const val VERSION_DOWNGRADE = -25
        const val INSTALL_APEX = 0x20000
        const val INSTALL_DISABLE_VERIFICATION = 0x80000
        const val INSTALLER_PACKAGE = "com.google.android.packageinstaller"
        const val AOSP_INSTALLER_PACKAGE = "com.android.packageinstaller"
        val INSTALLER_PACKAGES = setOf(INSTALLER_PACKAGE, AOSP_INSTALLER_PACKAGE)
        const val GALAXY_STORE_PACKAGE = "com.sec.android.app.samsungapps"
        const val PLAY_STORE_PACKAGE = "com.android.vending"
    }
}
