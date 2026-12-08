package net.ryuya_dev.packageinstallercompat

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Process
import android.util.Log
import io.github.libxposed.service.XposedService
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType

/**
 * 機能別 DexKit 解析および永続キャッシュを管理するヘルパー。
 * - アプリプロセス向け機能（Galaxy Store / Play Store / PackageInstaller UI）は各アプリの
 *   DE ストレージ専用ディレクトリへプロセス別に永続化する。
 * - system_server 向け機能は SELinux 制約を守るためモジュールアプリプロセス上で services.jar を解析し、
 *   RemotePreferences 経由で system_server 側へ共有する。
 */
internal object DexFeatureCache {
    private const val TAG = "PackageInstallerCompat"
    const val SYSTEM_PREFS_GROUP = "dexkit_system_cache"
    const val SERVICES_JAR = "/system/framework/services.jar"
    private const val KEY_SYSTEM_SIGNATURE = "system_signature"
    private const val STATE_READY = "ready"
    private const val STATE_MISSING = "missing"
    private const val MAX_APP_ENTRIES = 24
    internal const val APP_CACHE_SCHEMA_VERSION = 2
    internal const val SYSTEM_CACHE_SCHEMA_VERSION = 2

    // アプリプロセス向け機能キー
    const val FEATURE_GALAXY_STORE = "galaxy_store_precheck"
    const val FEATURE_PLAY_STORE = "play_store_cert_match"
    const val FEATURE_INSTALLER_MODERN = "installer_modern_error_ui"
    const val FEATURE_INSTALLER_DIALOG = "installer_dialog_error_ui"
    const val FEATURE_INSTALLER_LEGACY = "installer_legacy_error_ui"

    // system_server 向け機能キー
    const val FEATURE_PM_VERIFICATION = "pm_selected_verification"
    const val FEATURE_PM_DOWNGRADE = "pm_downgrade"
    const val FEATURE_PM_LOW_TARGET = "pm_low_target_sdk"
    const val FEATURE_PM_SIGNATURE = "pm_signature_update"
    const val FEATURE_PM_OWNED_PERMISSION = "pm_owned_permission_update"

    @Volatile private var moduleInfo: ApplicationInfo? = null
    @Volatile private var nativeLoaded = false
    private val memoryCache = ConcurrentHashMap<String, CachedEntry>()

    internal data class CachedEntry(val ready: Boolean, val bindings: Map<String, String>)

    /** アプリプロセス向け解析に必要な対象 APK・ストレージ情報。 */
    internal data class AppTargetInfo(
        val apkPath: String,
        val deviceProtectedDataDir: String? = null,
        val dataDir: String? = null,
        val processName: String? = null,
        val hostVersionCode: Long = 0L,
        val splitSourceDirs: List<String> = emptyList(),
    )

    /** ネイティブライブラリ 3 段ロードの解決先。 */
    internal sealed class NativeLoadTarget {
        data class AbsolutePath(val path: String) : NativeLoadTarget()
        data class LibraryName(val name: String) : NativeLoadTarget()
    }

    /** モジュール APK 情報を登録し、ホストプロセス内から libdexkit.so を安全にロード可能にする。 */
    fun configureModule(info: ApplicationInfo) {
        moduleInfo = info
    }

    private fun resolveActiveModuleInfo(context: Context?): ApplicationInfo? {
        val cached = moduleInfo
        if (cached != null) {
            val nativeOk = cached.nativeLibraryDir?.let { File(it, "libdexkit.so").isFile } == true
            val apkOk = cached.sourceDir?.let { File(it).isFile } == true
            if (nativeOk || apkOk) return cached
        }
        val refreshed = runCatching {
            context?.packageManager?.getApplicationInfo(BuildConfig.APPLICATION_ID, 0)
        }.getOrNull()
        if (refreshed != null) {
            moduleInfo = refreshed
            return refreshed
        }
        return cached
    }

    /**
     * libdexkit.so のロード先を 3 段階で解決する:
     * 1. nativeLibraryDir/libdexkit.so（展開済みファイル）
     * 2. sourceDir!/lib/$abi/libdexkit.so（APK 内非圧縮 STORED エントリ）
     * 3. System.loadLibrary("dexkit") へのフォールバック
     */
    internal fun resolveNativeLibraryTarget(
        nativeLibraryDir: String?,
        sourceDir: String?,
        supportedAbis: Array<String>,
    ): NativeLoadTarget {
        if (!nativeLibraryDir.isNullOrBlank()) {
            val extracted = File(nativeLibraryDir, "libdexkit.so")
            if (extracted.isFile) {
                return NativeLoadTarget.AbsolutePath(extracted.absolutePath)
            }
        }
        if (!sourceDir.isNullOrBlank()) {
            val apk = File(sourceDir)
            if (apk.isFile) {
                val storedEntry = runCatching {
                    ZipFile(apk).use { zip ->
                        supportedAbis.map { "lib/$it/libdexkit.so" }.firstOrNull { entryName ->
                            zip.getEntry(entryName)?.method == ZipEntry.STORED
                        }
                    }
                }.onFailure { error ->
                    logWarn("DEXKIT_ZIP_INSPECT_FAILED apk=$sourceDir", error)
                }.getOrNull()
                if (storedEntry != null) {
                    return NativeLoadTarget.AbsolutePath("$sourceDir!/$storedEntry")
                }
            }
        }
        return NativeLoadTarget.LibraryName("dexkit")
    }

    @Synchronized
    private fun ensureNativeLoaded(context: Context? = null) {
        if (nativeLoaded) return
        val info = resolveActiveModuleInfo(context)
        val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
        val target = resolveNativeLibraryTarget(
            nativeLibraryDir = info?.nativeLibraryDir,
            sourceDir = info?.sourceDir,
            supportedAbis = abis,
        )
        when (target) {
            is NativeLoadTarget.AbsolutePath -> System.load(target.path)
            is NativeLoadTarget.LibraryName -> System.loadLibrary(target.name)
        }
        nativeLoaded = true
    }

    /** アプリプロセス向けキャッシュファイルを DE ストレージの専用ディレクトリ配下・プロセス別に解決する。 */
    internal fun appCacheFile(
        context: Context? = null,
        deviceProtectedDataDir: String? = null,
        dataDir: String? = null,
        processName: String? = null,
    ): File? {
        val baseFilesDir = CrashGuard.resolveDeviceProtectedFilesDir(
            context = context,
            deviceProtectedDataDir = deviceProtectedDataDir,
            dataDir = dataDir,
        ) ?: return null
        val dir = File(baseFilesDir, CrashGuard.GUARD_DIR_NAME)
        val sanitized = CrashGuard.sanitizeProcessName(processName)
        return File(dir, "dexkit_$sanitized.properties")
    }

    /** 分割 APK パス群からサイズ・更新時刻を含む正規化シグネチャを構築する。 */
    internal fun buildSplitSignature(splitSourceDirs: List<String>): String =
        splitSourceDirs
            .filter { it.isNotBlank() }
            .sorted()
            .joinToString(",") { path ->
                val split = File(path)
                if (split.isFile) "$path:${split.length()}:${split.lastModified()}" else path
            }

    /** アプリ側キャッシュキーを構築する（OS・SDK・スキーマ・ホスト版・APK・split APK を網羅）。 */
    internal fun buildAppKey(
        feature: String,
        apkPath: String,
        apkLength: Long,
        apkLastModified: Long,
        hostVersionCode: Long = 0L,
        splitSourceDirs: List<String> = emptyList(),
        fingerprint: String = safeFingerprint(),
        sdkInt: Int = safeSdkInt(),
        schemaVersion: Int = APP_CACHE_SCHEMA_VERSION,
        moduleVersion: Int = BuildConfig.VERSION_CODE,
    ): String {
        val splitSig = buildSplitSignature(splitSourceDirs)
        return "$feature|$schemaVersion|$moduleVersion|$fingerprint|$sdkInt|$hostVersionCode|$apkPath|$apkLength|$apkLastModified|$splitSig"
    }

    /** system_server 向けキャッシュのバージョン署名を構築する。 */
    internal fun buildSystemSignature(
        jarLength: Long,
        jarLastModified: Long,
        fingerprint: String = safeFingerprint(),
        sdkInt: Int = safeSdkInt(),
        schemaVersion: Int = SYSTEM_CACHE_SCHEMA_VERSION,
        moduleVersion: Int = BuildConfig.VERSION_CODE,
    ): String = "$schemaVersion|$moduleVersion|$fingerprint|$sdkInt|$jarLength|$jarLastModified"

    internal fun encode(ready: Boolean, bindings: Map<String, String>): String = buildString {
        append(if (ready) STATE_READY else STATE_MISSING)
        for ((k, v) in bindings) append('\n').append(k).append('=').append(v)
    }

    internal fun decode(raw: String): CachedEntry? {
        val lines = raw.split('\n')
        val state = lines.firstOrNull()?.takeIf { it == STATE_READY || it == STATE_MISSING } ?: return null
        val bindings = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val sep = line.indexOf('=')
            if (sep <= 0) continue
            bindings[line.substring(0, sep)] = line.substring(sep + 1)
        }
        return CachedEntry(ready = state == STATE_READY, bindings = bindings)
    }

    /**
     * キャッシュからのみ高速にアプリ機能バインディングを読み取る（DexKit 解析は一切実行しない）。
     * メインスレッドのブロックを回避するため、起動時チェックに利用する。
     */
    fun readCachedAppFeature(
        feature: String,
        target: AppTargetInfo,
        context: Context? = null,
    ): CachedEntry? {
        val apk = File(target.apkPath).takeIf { it.isFile && it.canRead() } ?: return null
        val key = buildAppKey(
            feature = feature,
            apkPath = apk.path,
            apkLength = apk.length(),
            apkLastModified = apk.lastModified(),
            hostVersionCode = target.hostVersionCode,
            splitSourceDirs = target.splitSourceDirs,
        )
        memoryCache[key]?.let { return it }
        val cacheFile = appCacheFile(
            context = context,
            deviceProtectedDataDir = target.deviceProtectedDataDir,
            dataDir = target.dataDir,
            processName = target.processName,
        ) ?: return null
        return readAppDisk(cacheFile, key)?.also { memoryCache[key] = it }
    }

    /**
     * 単一のアプリプロセス向け機能を解決しキャッシュする（バックグラウンドスレッドからの呼び出し前提）。
     * 一時例外時は STATE_MISSING を永続化せず次回再試行を許可する。
     */
    @Synchronized
    fun resolveAppFeature(
        feature: String,
        target: AppTargetInfo,
        context: Context? = null,
        scanner: (DexKitBridge) -> Map<String, String>?,
    ): Map<String, String>? {
        val apk = File(target.apkPath).takeIf { it.isFile && it.canRead() } ?: return null
        val key = buildAppKey(
            feature = feature,
            apkPath = apk.path,
            apkLength = apk.length(),
            apkLastModified = apk.lastModified(),
            hostVersionCode = target.hostVersionCode,
            splitSourceDirs = target.splitSourceDirs,
        )
        val cacheFile = appCacheFile(
            context = context,
            deviceProtectedDataDir = target.deviceProtectedDataDir,
            dataDir = target.dataDir,
            processName = target.processName,
        )
        return resolveAppFeatureWithRunner(
            feature = feature,
            key = key,
            cacheFile = cacheFile,
            scanRunner = {
                ensureNativeLoaded(context)
                DexKitBridge.create(apk.path).use { bridge ->
                    bridge.setThreadNum(2)
                    scanner(bridge)
                }
            },
        )
    }

    /**
     * 複数機能のキャッシュミス分を 1 つの DexKitBridge でまとめて解析する（バックグラウンド実行用）。
     * 一時例外が発生した機能には STATE_MISSING を書込まず、正常完了して未検出だった場合のみ負キャッシュする。
     */
    @Synchronized
    fun resolveAppFeaturesBatch(
        features: Map<String, (DexKitBridge) -> Map<String, String>?>,
        target: AppTargetInfo,
        context: Context? = null,
    ): Map<String, Map<String, String>?> {
        val apk = File(target.apkPath).takeIf { it.isFile && it.canRead() } ?: return emptyMap()
        val cacheFile = appCacheFile(
            context = context,
            deviceProtectedDataDir = target.deviceProtectedDataDir,
            dataDir = target.dataDir,
            processName = target.processName,
        )
        val resolved = LinkedHashMap<String, Map<String, String>?>()
        val missed = LinkedHashMap<String, Pair<String, (DexKitBridge) -> Map<String, String>?>>()

        for ((feature, scanner) in features) {
            val key = buildAppKey(
                feature = feature,
                apkPath = apk.path,
                apkLength = apk.length(),
                apkLastModified = apk.lastModified(),
                hostVersionCode = target.hostVersionCode,
                splitSourceDirs = target.splitSourceDirs,
            )
            val cached = memoryCache[key] ?: cacheFile?.let { readAppDisk(it, key) }?.also {
                memoryCache[key] = it
            }
            if (cached != null) {
                resolved[feature] = cached.bindings.takeIf { cached.ready }
            } else {
                missed[feature] = key to scanner
            }
        }

        if (missed.isEmpty()) return resolved

        val opened = runCatching {
            ensureNativeLoaded(context)
            DexKitBridge.create(apk.path)
        }.onFailure { error ->
            logWarn(
                "DEXKIT_BRIDGE_OPEN_FAILED features=${missed.keys} ${error.javaClass.simpleName}: ${error.message}",
                error,
            )
        }.getOrNull() ?: return resolved

        opened.use { bridge ->
            bridge.setThreadNum(2)
            for ((feature, pair) in missed) {
                val (key, scanner) = pair
                val outcome = runCatching { scanner(bridge) }
                if (outcome.isFailure) {
                    val error = outcome.exceptionOrNull()
                    logWarn(
                        "DEXKIT_APP_SCAN_FAILED feature=$feature ${error?.javaClass?.simpleName}: ${error?.message}",
                        error,
                    )
                    resolved[feature] = null
                    continue
                }
                val found = outcome.getOrNull()
                val entry = if (!found.isNullOrEmpty()) {
                    CachedEntry(ready = true, bindings = found)
                } else {
                    CachedEntry(ready = false, bindings = emptyMap())
                }
                memoryCache[key] = entry
                if (cacheFile != null) {
                    writeAppDisk(cacheFile, key, entry)
                }
                resolved[feature] = found?.takeIf { it.isNotEmpty() }
            }
        }
        return resolved
    }

    /**
     * キャッシュ照会・スキャン実行・永続化のコア処理。
     * scanRunner が例外を送出した場合は STATE_MISSING を永続化せず null を返し、次回再試行できるようにする。
     */
    internal fun resolveAppFeatureWithRunner(
        feature: String,
        key: String,
        cacheFile: File?,
        scanRunner: () -> Map<String, String>?,
    ): Map<String, String>? {
        memoryCache[key]?.let { entry ->
            return entry.bindings.takeIf { entry.ready }
        }
        if (cacheFile != null) {
            readAppDisk(cacheFile, key)?.let { entry ->
                memoryCache[key] = entry
                return entry.bindings.takeIf { entry.ready }
            }
        }

        val outcome = runCatching { scanRunner() }
        if (outcome.isFailure) {
            val error = outcome.exceptionOrNull()
            logWarn(
                "DEXKIT_APP_SCAN_FAILED feature=$feature ${error?.javaClass?.simpleName}: ${error?.message}",
                error,
            )
            // 一時例外（UnsatisfiedLinkError / I/O / OOM 等）では負キャッシュを永続化しない
            return null
        }

        val found = outcome.getOrNull()
        val entry = if (!found.isNullOrEmpty()) {
            CachedEntry(ready = true, bindings = found)
        } else {
            CachedEntry(ready = false, bindings = emptyMap())
        }
        memoryCache[key] = entry
        if (cacheFile != null) {
            writeAppDisk(cacheFile, key, entry)
        }
        return found?.takeIf { it.isNotEmpty() }
    }

    /** テスト用のインメモリキャッシュ消去ヘルパー。 */
    internal fun clearMemoryCacheForTest() {
        memoryCache.clear()
    }

    internal fun readAppDisk(file: File, key: String): CachedEntry? {
        if (!file.isFile) return null
        return runCatching {
            val props = Properties()
            FileInputStream(file).use { props.load(it) }
            val raw = props.getProperty(key) ?: return@runCatching null
            decode(raw)
        }.onFailure { error ->
            logWarn("DEXKIT_CACHE_READ_FAILED file=${file.absolutePath}", error)
        }.getOrNull()
    }

    internal fun writeAppDisk(file: File, key: String, entry: CachedEntry): Boolean {
        return withFileLock(file) {
            runCatching {
                val parent = file.parentFile
                if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
                    logWarn("DEXKIT_CACHE_MKDIR_FAILED dir=${parent.absolutePath}")
                    return@runCatching false
                }
                val props = Properties()
                if (file.isFile && file.canRead()) {
                    runCatching { FileInputStream(file).use { props.load(it) } }
                        .onFailure { error ->
                            logWarn("DEXKIT_CACHE_RELOAD_FAILED file=${file.absolutePath}", error)
                        }
                }
                val prefix = key.substringBefore('|') + "|"
                props.stringPropertyNames().filter { it != key && it.startsWith(prefix) }.forEach {
                    props.remove(it)
                }
                if (props.size >= MAX_APP_ENTRIES) props.clear()
                props.setProperty(key, encode(entry.ready, entry.bindings))
                val temp = File(
                    file.parentFile,
                    "${file.name}.${System.nanoTime()}.tmp",
                )
                FileOutputStream(temp).use { fos ->
                    props.store(fos, "PackageInstallerCompat DexKit Cache")
                    fos.flush()
                    fos.fd.sync()
                }
                if (!temp.renameTo(file)) {
                    logWarn("DEXKIT_CACHE_RENAME_FAILED from=${temp.absolutePath} to=${file.absolutePath}")
                    temp.delete()
                    return@runCatching false
                }
                true
            }.onFailure { error ->
                logWarn("DEXKIT_CACHE_WRITE_FAILED file=${file.absolutePath}", error)
            }.getOrDefault(false)
        }
    }

    private fun <T> withFileLock(file: File, block: () -> T): T {
        val parent = file.parentFile
        if (parent != null && !parent.exists()) {
            runCatching { parent.mkdirs() }
        }
        val lockFile = File(parent, "${file.name}.lock")
        val lockStream = runCatching { FileOutputStream(lockFile) }
            .onFailure { error ->
                logWarn("DEXKIT_CACHE_LOCK_OPEN_FAILED file=${lockFile.absolutePath}", error)
            }
            .getOrNull()
        if (lockStream == null) return block()
        return lockStream.use { stream ->
            val lock = runCatching { stream.channel.lock() }
                .onFailure { error ->
                    logWarn("DEXKIT_CACHE_LOCK_FAILED file=${lockFile.absolutePath}", error)
                }
                .getOrNull()
            try {
                block()
            } finally {
                runCatching { lock?.release() }
            }
        }
    }

    /**
     * モジュールアプリプロセスから services.jar を機能別に DexKit 解析し、
     * RemotePreferences へ同期書込 (commit) で永続保存する（system_server 側で安全に参照するため）。
     */
    fun syncSystemServerFeatures(service: XposedService, context: Context? = null) {
        val jar = File(SERVICES_JAR).takeIf { it.isFile && it.canRead() } ?: return
        val signature = buildSystemSignature(jar.length(), jar.lastModified())
        val prefs = runCatching { service.getRemotePreferences(SYSTEM_PREFS_GROUP) }.getOrNull() ?: return
        if (prefs.getString(KEY_SYSTEM_SIGNATURE, null) == signature) return

        val results = runCatching {
            ensureNativeLoaded(context)
            DexKitBridge.create(jar.path).use { bridge ->
                bridge.setThreadNum(2)
                mapOf(
                    FEATURE_PM_VERIFICATION to scanVerificationFeature(bridge),
                    FEATURE_PM_DOWNGRADE to scanDowngradeFeature(bridge),
                    FEATURE_PM_LOW_TARGET to scanPreparePackageFeature(bridge),
                    FEATURE_PM_SIGNATURE to scanSignatureFeature(bridge),
                    FEATURE_PM_OWNED_PERMISSION to scanOwnedPermissionFeature(bridge),
                )
            }
        }.onFailure { error ->
            logWarn("DEXKIT_SYSTEM_SYNC_FAILED", error)
        }.getOrNull() ?: return

        val committed = writeSystemFeaturesToPrefs(prefs, signature, results)
        val hitCount = results.values.count { !it.isNullOrEmpty() }
        if (committed) {
            runCatching { Log.i(TAG, "DEXKIT_SYSTEM_SYNCED features=$hitCount/${results.size}") }
        } else {
            logWarn("DEXKIT_SYSTEM_SYNC_COMMIT_FAILED features=$hitCount/${results.size}")
        }
    }

    /** system_server 向け解析結果を RemotePreferences へ commit() で保存する。 */
    internal fun writeSystemFeaturesToPrefs(
        prefs: SharedPreferences,
        signature: String,
        results: Map<String, Map<String, String>?>,
    ): Boolean {
        val edit = prefs.edit().putString(KEY_SYSTEM_SIGNATURE, signature)
        for ((feature, bindings) in results) {
            if (!bindings.isNullOrEmpty()) {
                edit.putString("feature.$feature", encode(ready = true, bindings = bindings))
            } else {
                edit.remove("feature.$feature")
            }
        }
        return edit.commit()
    }

    /** system_server 側で RemotePreferences から機能別解決結果を読み出す。 */
    fun readSystemFeature(prefs: SharedPreferences?, feature: String): Map<String, String> {
        if (prefs == null) return emptyMap()
        val jar = File(SERVICES_JAR).takeIf { it.isFile && it.canRead() } ?: return emptyMap()
        val expectedSignature = buildSystemSignature(jar.length(), jar.lastModified())
        return readSystemFeatureFromValues(
            storedSignature = runCatching { prefs.getString(KEY_SYSTEM_SIGNATURE, null) }.getOrNull(),
            expectedSignature = expectedSignature,
            encodedFeature = runCatching { prefs.getString("feature.$feature", null) }.getOrNull(),
        )
    }

    internal fun readSystemFeatureFromValues(
        storedSignature: String?,
        expectedSignature: String,
        encodedFeature: String?,
    ): Map<String, String> {
        if (storedSignature != expectedSignature || encodedFeature.isNullOrEmpty()) return emptyMap()
        val decoded = decode(encodedFeature) ?: return emptyMap()
        return if (decoded.ready) decoded.bindings else emptyMap()
    }

    private fun scanVerificationFeature(bridge: DexKitBridge): Map<String, String>? {
        val method = bridge.findMethod {
            searchPackages("com.android.server.pm")
            matcher {
                declaredClass("com.android.server.pm.VerifyingSession")
                name = "handleStartVerify"
                returnType = "void"
                paramCount = 0
            }
        }.singleOrNull() ?: return null
        return mapOf(
            "class" to method.declaredClassName,
            "method" to method.name,
        )
    }

    private fun scanDowngradeFeature(bridge: DexKitBridge): Map<String, String>? {
        val method = bridge.findMethod {
            searchPackages("com.android.server.pm")
            matcher {
                declaredClass("com.android.server.pm.PackageManagerService")
                name = "verifyReplacingVersionCode"
                returnType = "android.util.Pair"
                paramTypes("android.content.pm.PackageInfoLite", "long", "int")
            }
        }.singleOrNull() ?: return null
        return mapOf(
            "class" to method.declaredClassName,
            "method" to method.name,
        )
    }

    private fun scanPreparePackageFeature(bridge: DexKitBridge): Map<String, String>? {
        val method = bridge.findMethod {
            searchPackages("com.android.server.pm")
            matcher {
                declaredClass("com.android.server.pm.InstallPackageHelper")
                returnType = "void"
                paramTypes("com.android.server.pm.InstallRequest")
            }
        }.singleOrNull { it.name == "preparePackage" || it.name == "preparePackageLI" } ?: return null
        return mapOf(
            "class" to method.declaredClassName,
            "method" to method.name,
        )
    }

    private fun scanSignatureFeature(bridge: DexKitBridge): Map<String, String>? {
        val prepare = scanPreparePackageFeature(bridge) ?: return null
        val verifier = bridge.findMethod {
            searchPackages("com.android.server.pm")
            matcher {
                declaredClass("com.android.server.pm.PackageManagerServiceUtils")
                name = "verifySignatures"
                returnType = "boolean"
                paramTypes(
                    "com.android.server.pm.PackageSetting",
                    "com.android.server.pm.SharedUserSetting",
                    "com.android.server.pm.PackageSetting",
                    "android.content.pm.SigningDetails",
                    "boolean",
                    "boolean",
                    "boolean",
                )
            }
        }.singleOrNull() ?: return null
        return mapOf(
            "prepareClass" to prepare.getValue("class"),
            "prepareMethod" to prepare.getValue("method"),
            "verifierClass" to verifier.declaredClassName,
            "verifierMethod" to verifier.name,
        )
    }

    private fun scanOwnedPermissionFeature(bridge: DexKitBridge): Map<String, String>? {
        val candidates = bridge.findMethod {
            searchPackages("com.android.server.pm")
            matcher {
                declaredClass("com.android.server.pm.InstallPackageHelper")
                returnType = "boolean"
                paramTypes(
                    "java.lang.String",
                    "com.android.internal.pm.parsing.pkg.ParsedPackage",
                    "int",
                )
            }
        }
        val method = candidates.singleOrNull { it.name == "doesSignatureMatchForPermissions" }
            ?: candidates.singleOrNull()
            ?: return null
        return mapOf(
            "class" to method.declaredClassName,
            "method" to method.name,
        )
    }

    /** Galaxy Store 署名事前チェックメソッドを DexKit で探索する。 */
    fun scanGalaxyStorePrecheck(bridge: DexKitBridge): Map<String, String>? {
        val symbol = bridge.findClass {
            matcher { usingStrings(listOf("No signature from server")) }
        }.flatMap { it.methods }.singleOrNull {
            "No signature from server" in it.usingStrings &&
                it.returnTypeName == "void" && it.paramTypeNames.size == 2
        } ?: return null
        return mapOf(
            "class" to symbol.declaredClassName,
            "method" to symbol.name,
            "param0" to symbol.paramTypeNames[0],
            "param1" to symbol.paramTypeNames[1],
        )
    }

    /** Play Store 証明書一致メソッドとパッケージ名フィールドを DexKit で探索する。 */
    fun scanPlayStoreCertMatch(bridge: DexKitBridge): Map<String, String>? {
        val symbol = bridge.findClass {
            matcher { usingStrings(listOf("com.chrome.canary:"), StringMatchType.Contains) }
        }.flatMap { it.methods }.singleOrNull {
            it.returnTypeName == "boolean" &&
                it.paramTypeNames == listOf("java.lang.String[]") &&
                it.declaredClass?.fields?.count { field -> field.typeName == "java.lang.String[]" } == 1
        } ?: return null
        val packageField = symbol.usingFields.map { it.field }.distinctBy { it.descriptor }
            .singleOrNull {
                it.typeName == "java.lang.String" &&
                    it.declaredClassName != symbol.declaredClassName
            } ?: return null
        return mapOf(
            "class" to symbol.declaredClassName,
            "method" to symbol.name,
            "fieldClass" to packageField.declaredClassName,
            "fieldName" to packageField.name,
        )
    }

    /** PackageInstaller v2 モダンエラー画面のターゲットを DexKit で探索する。 */
    fun scanInstallerModernUi(bridge: DexKitBridge): Map<String, String>? {
        val method = bridge.findMethod {
            searchPackages("com.android.packageinstaller")
            matcher {
                name = "updateUI"
                returnType = "void"
                paramCount = 0
            }
        }.singleOrNull { candidate ->
            val cls = candidate.declaredClass ?: return@singleOrNull false
            cls.fields.any { it.name == "mCustomMessageTextView" } &&
                cls.methods.any { it.name == "getCurrentInstallStage" }
        } ?: return null
        return mapOf(
            "fragmentClass" to method.declaredClassName,
            "updateMethod" to method.name,
        )
    }

    /** PackageInstaller v2 ダイアログエラー画面のターゲットを DexKit で探索する。 */
    fun scanInstallerDialogUi(bridge: DexKitBridge): Map<String, String>? {
        val method = bridge.findMethod {
            searchPackages("com.android.packageinstaller")
            matcher {
                name = "onCreateDialog"
                paramTypes("android.os.Bundle")
            }
        }.singleOrNull { candidate ->
            val cls = candidate.declaredClass ?: return@singleOrNull false
            cls.fields.any { it.name == "mDialogData" && it.typeName.endsWith(".InstallFailed") }
        } ?: return null
        val failedType = method.declaredClass?.fields?.singleOrNull {
            it.name == "mDialogData" && it.typeName.endsWith(".InstallFailed")
        }?.typeName ?: return null
        return mapOf(
            "fragmentClass" to method.declaredClassName,
            "failedClass" to failedType,
        )
    }

    /** レガシー PackageInstaller エラー画面のターゲットを DexKit で探索する。 */
    fun scanInstallerLegacyUi(bridge: DexKitBridge): Map<String, String>? {
        val method = bridge.findMethod {
            searchPackages("com.android.packageinstaller")
            matcher {
                name = "onCreate"
                returnType = "void"
                paramTypes("android.os.Bundle")
                usingStrings(listOf("android.content.pm.extra.LEGACY_STATUS"), StringMatchType.Equals)
            }
        }.singleOrNull { candidate ->
            candidate.declaredClass?.fields?.any { it.name == "mDialog" } == true
        } ?: return null
        return mapOf("activityClass" to method.declaredClassName)
    }

    private fun safeFingerprint(): String = runCatching { Build.FINGERPRINT }.getOrNull().orEmpty()

    private fun safeSdkInt(): Int = runCatching { Build.VERSION.SDK_INT }.getOrDefault(0)

    private fun logWarn(message: String, error: Throwable? = null) {
        runCatching {
            if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
        }
    }
}
