package net.ryuya_dev.packageinstallercompat

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Process
import android.util.Log
import io.github.libxposed.service.XposedService
import java.io.File
import java.lang.reflect.Modifier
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
    const val FEATURE_PLAY_STORE_DELIVERY = "play_store_delivery_uri"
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
    private val reportedFailures = ConcurrentHashMap.newKeySet<String>()

    internal data class CachedEntry(val ready: Boolean, val bindings: Map<String, String>)

    /** アプリプロセス向け解析に必要な対象 APK・ストレージ情報。 */
    internal data class AppTargetInfo(
        val apkPath: String,
        val deviceProtectedDataDir: String? = null,
        val dataDir: String? = null,
        val processName: String? = null,
        val hostVersionCode: Long = 0L,
        val splitSourceDirs: List<String> = emptyList(),
    ) {
        val snapshot by lazy {
            ApkSnapshot(apkPath, hostVersionCode, splitSourceDirs, safeFingerprint(), safeSdkInt())
        }
    }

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
        val refreshed = catchNonFatal {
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
                val storedEntry = catchNonFatal {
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

    private fun appKey(feature: String, schema: Int, version: Int, signature: String): String =
        "$feature|$schema|$version|$signature"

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
        val splits = ApkSnapshot.splitSignature(splitSourceDirs)
        val signature = "$fingerprint|$sdkInt|$hostVersionCode|$apkPath|$apkLength|$apkLastModified|$splits"
        return appKey(feature, schemaVersion, moduleVersion, signature)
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

    internal sealed interface ScanResult {
        data class Found(val bindings: Map<String, String>) : ScanResult
        data object Missing : ScanResult
        data object Failed : ScanResult
    }

    internal fun allMissing(features: Set<String>, results: Map<String, ScanResult>): Boolean =
        features.isNotEmpty() && features == results.keys && results.values.all { it == ScanResult.Missing }

    private fun CachedEntry.result(): ScanResult = if (ready) ScanResult.Found(bindings) else ScanResult.Missing

    internal fun scanFeature(feature: String, scan: () -> Map<String, String>?): ScanResult =
        catchNonFatal {
            val bindings = scan()
            if (bindings.isNullOrEmpty()) ScanResult.Missing else ScanResult.Found(bindings)
        }.onFailure { logWarn("DEXKIT_APP_SCAN_FAILED feature=$feature", it) }.getOrDefault(ScanResult.Failed)

    /** 同期照会と非同期解析で同じスナップショットを使い、最初のメモリミス時だけファイルを開く。 */
    internal class AppCache(
        private val file: File?,
        private val load: (File) -> Properties = ::loadProperties,
    ) {
        private val properties by lazy { file?.let(load) ?: Properties() }

        fun read(key: String): CachedEntry? = memoryCache[key] ?:
            properties.getProperty(key)?.let(::decode)?.also { memoryCache[key] = it }

        fun store(results: Map<String, ScanResult>) {
            val updates = results.mapNotNull { (key, result) ->
                val entry = when (result) {
                    is ScanResult.Found -> CachedEntry(true, result.bindings)
                    ScanResult.Missing -> CachedEntry(false, emptyMap())
                    ScanResult.Failed -> return@mapNotNull null
                }
                memoryCache[key] = entry
                key to entry
            }
            if (file == null || updates.isEmpty()) return
            catchNonFatal {
                file.withStateLock {
                    val data = properties
                    for ((key, entry) in updates) {
                        val prefix = key.substringBefore('|') + "|"
                        data.stringPropertyNames().filter { it.startsWith(prefix) }.forEach { data.remove(it) }
                        while (data.size >= MAX_APP_ENTRIES) data.remove(data.keys.first())
                        data.setProperty(key, encode(entry.ready, entry.bindings))
                    }
                    file.storeAtomically(data)
                }
            }.onFailure { logWarn("DEXKIT_CACHE_WRITE_FAILED file=${file.name}", it) }
        }
    }

    internal class Registration(val target: AppTargetInfo, context: Context?) {
        val cache = AppCache(appCacheFile(context, target.deviceProtectedDataDir, target.dataDir, target.processName))

        fun key(feature: String) =
            appKey(feature, APP_CACHE_SCHEMA_VERSION, BuildConfig.VERSION_CODE, target.snapshot.signature)

        fun read(feature: String): CachedEntry? = cache.read(key(feature))
    }

    /** 初期化や close に失敗したバッチは、途中で取得した結果を含めて無効にする。 */
    internal fun scanBatch(
        features: Set<String>,
        scan: () -> Map<String, ScanResult>,
    ): Map<String, ScanResult> = catchNonFatal(scan)
        .onFailure { logWarn("DEXKIT_BRIDGE_FAILED features=$features", it) }
        .getOrElse { features.associateWith { ScanResult.Failed } }

    /** DexKit の終了処理を終えてから、稼働中の世代でのみ解析結果を保存する。 */
    @Synchronized
    fun resolveAppFeaturesBatch(
        features: Map<String, (DexKitBridge) -> Map<String, String>?>,
        registration: Registration,
        context: Context?,
        publish: (() -> Unit) -> Unit,
    ): Map<String, ScanResult> {
        val target = registration.target
        if (!target.snapshot.readable) return features.mapValues { ScanResult.Failed }
        val resolved = LinkedHashMap<String, ScanResult>()
        for (feature in features.keys) {
            registration.read(feature)?.let { resolved[feature] = it.result() }
        }
        val missed = features.filterKeys { it !in resolved }
        if (missed.isEmpty()) return resolved
        val scanned = scanBatch(missed.keys) {
            ensureNativeLoaded(context)
            DexKitBridge.create(target.apkPath).use { bridge ->
                bridge.setThreadNum(2)
                missed.mapValues { (feature, scanner) ->
                    if (Thread.currentThread().isInterrupted) ScanResult.Failed
                    else scanFeature(feature) { scanner(bridge) }
                }
            }
        }
        publish { registration.cache.store(scanned.mapKeys { registration.key(it.key) }) }
        return resolved + scanned
    }

    internal fun resolveAppFeatureWithRunner(
        feature: String,
        key: String,
        cacheFile: File?,
        scanRunner: () -> Map<String, String>?,
    ): Map<String, String>? {
        val cache = AppCache(cacheFile)
        val result = cache.read(key)?.result() ?: scanFeature(feature, scanRunner).also {
            cache.store(mapOf(key to it))
        }
        return (result as? ScanResult.Found)?.bindings
    }

    internal fun clearMemoryCacheForTest() = memoryCache.clear()

    private fun loadProperties(file: File): Properties = catchNonFatal {
        Properties().apply { if (file.isFile) file.inputStream().use { load(it) } }
    }.onFailure { logWarn("DEXKIT_CACHE_READ_FAILED file=${file.name}", it) }.getOrElse { Properties() }

    internal fun readAppDisk(file: File, key: String): CachedEntry? =
        loadProperties(file).getProperty(key)?.let(::decode)

    /**
     * モジュールアプリプロセスから services.jar を機能別に DexKit 解析し、
     * RemotePreferences へ同期書込 (commit) で永続保存する（system_server 側で安全に参照するため）。
     */
    fun syncSystemServerFeatures(service: XposedService, context: Context?, isCurrent: () -> Boolean) {
        val jar = File(SERVICES_JAR).takeIf { it.isFile && it.canRead() } ?: return
        val signature = buildSystemSignature(jar.length(), jar.lastModified())
        val prefs = runCatching { service.getRemotePreferences(SYSTEM_PREFS_GROUP) }.getOrNull() ?: return
        if (prefs.getString(KEY_SYSTEM_SIGNATURE, null) == signature) return

        val results = catchNonFatal {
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

        if (!isCurrent()) return
        val committed = writeSystemFeaturesToPrefs(prefs, signature, results)
        val hitCount = results.values.count { !it.isNullOrEmpty() }
        if (committed) {
            if (BuildConfig.DEBUG) catchNonFatal { Log.i(TAG, "DEXKIT_SYSTEM_SYNCED features=$hitCount/${results.size}") }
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

    /** Play Store の配信 URL (`/fdfe/delivery`) 構築メソッドを DexKit で探索する。 */
    fun scanPlayStoreDeliveryUri(bridge: DexKitBridge): Map<String, String>? {
        val symbol = bridge.findMethod {
            matcher {
                returnType = "android.net.Uri"
                paramCount = 2
                usingStrings(listOf("doc", "ot", "bvc", "ch", "dtok"), StringMatchType.Equals)
            }
        }.singleOrNull {
            Modifier.isStatic(it.modifiers) &&
                it.paramTypeNames.size == 2 &&
                it.paramTypeNames[0] == "java.lang.String" &&
                it.paramTypeNames[1] != "java.lang.String"
        } ?: return null
        return mapOf(
            "class" to symbol.declaredClassName,
            "method" to symbol.name,
            "param1" to symbol.paramTypeNames[1],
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
        // 同じ種類の障害が続いても、リリース版では世代ごとに最初の一件だけ記録する。
        if (!BuildConfig.DEBUG && !reportedFailures.add(message.substringBefore(' '))) return
        catchNonFatal {
            if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
        }
    }
}
