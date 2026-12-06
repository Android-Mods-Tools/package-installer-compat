package net.ryuya_dev.packageinstallercompat

import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import io.github.libxposed.service.XposedService
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType

/**
 * 機能別 DexKit 解析および永続キャッシュを管理するヘルパー。
 * - アプリプロセス向け機能（Galaxy Store / Play Store / PackageInstaller UI）は各アプリのキャッシュファイルへ永続化する。
 * - system_server 向け機能は SELinux 制約を守るためモジュールアプリプロセス上で services.jar を解析し、
 *   RemotePreferences 経由で system_server 側へ共有する。
 */
internal object DexFeatureCache {
    private const val TAG = "PackageInstallerCompat"
    const val SYSTEM_PREFS_GROUP = "dexkit_system_cache"
    const val SERVICES_JAR = "/system/framework/services.jar"
    private const val APP_CACHE_FILE = "packageinstallercompat_dexkit.properties"
    private const val KEY_SYSTEM_SIGNATURE = "system_signature"
    private const val STATE_READY = "ready"
    private const val STATE_MISSING = "missing"
    private const val MAX_APP_ENTRIES = 24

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

    @Volatile private var nativeLoaded = false

    internal data class CachedEntry(val ready: Boolean, val bindings: Map<String, String>)

    @Synchronized
    private fun ensureNativeLoaded() {
        if (nativeLoaded) return
        System.loadLibrary("dexkit")
        nativeLoaded = true
    }

    internal fun buildAppKey(
        feature: String,
        apkLength: Long,
        apkLastModified: Long,
        moduleVersion: Int = BuildConfig.VERSION_CODE,
    ): String = "$feature|$moduleVersion|$apkLength|$apkLastModified"

    internal fun buildSystemSignature(
        jarLength: Long,
        jarLastModified: Long,
        fingerprint: String = Build.FINGERPRINT ?: "",
        moduleVersion: Int = BuildConfig.VERSION_CODE,
    ): String = "$moduleVersion|$fingerprint|$jarLength|$jarLastModified"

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

    /** アプリプロセス向け機能を永続キャッシュ経由で取得し、未キャッシュ時のみ DexKit 解析を実行する。 */
    @Synchronized
    fun resolveAppFeature(
        feature: String,
        apkPath: String,
        dataDir: String?,
        scanner: (DexKitBridge) -> Map<String, String>?,
    ): Map<String, String>? {
        val apk = File(apkPath).takeIf { it.isFile && it.canRead() } ?: return null
        val key = buildAppKey(feature, apk.length(), apk.lastModified())
        val cacheFile = dataDir?.takeIf { it.isNotBlank() }?.let { File(File(it, "cache"), APP_CACHE_FILE) }

        if (cacheFile != null) {
            readAppDisk(cacheFile, key)?.let { entry ->
                return entry.bindings.takeIf { entry.ready }
            }
        }

        val found = runCatching {
            ensureNativeLoaded()
            DexKitBridge.create(apk.path).use { bridge ->
                bridge.setThreadNum(2)
                scanner(bridge)
            }
        }.onFailure { error ->
            Log.w(TAG, "DEXKIT_APP_SCAN_FAILED feature=$feature ${error.javaClass.simpleName}: ${error.message}")
        }.getOrNull()

        if (cacheFile != null) {
            val entry = if (found != null && found.isNotEmpty()) {
                CachedEntry(ready = true, bindings = found)
            } else {
                CachedEntry(ready = false, bindings = emptyMap())
            }
            writeAppDisk(cacheFile, key, entry)
        }
        return found?.takeIf { it.isNotEmpty() }
    }

    private fun readAppDisk(file: File, key: String): CachedEntry? = runCatching {
        if (!file.isFile || !file.canRead()) return@runCatching null
        val props = Properties()
        FileInputStream(file).use { props.load(it) }
        val raw = props.getProperty(key) ?: return@runCatching null
        decode(raw)
    }.getOrNull()

    private fun writeAppDisk(file: File, key: String, entry: CachedEntry) {
        runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val props = Properties()
            if (file.isFile && file.canRead()) {
                runCatching { FileInputStream(file).use { props.load(it) } }
            }
            val prefix = key.substringBefore('|') + "|"
            props.stringPropertyNames().filter { it != key && it.startsWith(prefix) }.forEach {
                props.remove(it)
            }
            if (props.size >= MAX_APP_ENTRIES) props.clear()
            props.setProperty(key, encode(entry.ready, entry.bindings))
            val temp = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(temp).use { props.store(it, "PackageInstallerCompat DexKit Cache") }
            if (!temp.renameTo(file)) temp.delete()
        }
    }

    /**
     * モジュールアプリプロセスから services.jar を機能別に DexKit 解析し、
     * RemotePreferences へ永続保存する（system_server 側で安全に参照するため）。
     */
    fun syncSystemServerFeatures(service: XposedService) {
        val jar = File(SERVICES_JAR).takeIf { it.isFile && it.canRead() } ?: return
        val signature = buildSystemSignature(jar.length(), jar.lastModified())
        val prefs = runCatching { service.getRemotePreferences(SYSTEM_PREFS_GROUP) }.getOrNull() ?: return
        if (prefs.getString(KEY_SYSTEM_SIGNATURE, null) == signature) return

        val results = runCatching {
            ensureNativeLoaded()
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
            Log.w(TAG, "DEXKIT_SYSTEM_SYNC_FAILED", error)
        }.getOrNull() ?: return

        val edit = prefs.edit().putString(KEY_SYSTEM_SIGNATURE, signature)
        for ((feature, bindings) in results) {
            if (!bindings.isNullOrEmpty()) {
                edit.putString("feature.$feature", encode(ready = true, bindings = bindings))
            } else {
                edit.remove("feature.$feature")
            }
        }
        edit.apply()
        val hitCount = results.values.count { !it.isNullOrEmpty() }
        Log.i(TAG, "DEXKIT_SYSTEM_SYNCED features=$hitCount/${results.size}")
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
        }.firstOrNull() ?: return null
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
                paramTypes("android.content.pm.PackageInfoLite", "long", "int")
            }
        }.firstOrNull() ?: return null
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
        }.firstOrNull { it.name == "preparePackage" || it.name == "preparePackageLI" } ?: return null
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
                paramCount = 7
            }
        }.firstOrNull() ?: return null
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
        val method = candidates.firstOrNull { it.name == "doesSignatureMatchForPermissions" }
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
        }.firstOrNull { candidate ->
            val cls = candidate.declaredClass ?: return@firstOrNull false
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
        }.firstOrNull { candidate ->
            val cls = candidate.declaredClass ?: return@firstOrNull false
            cls.fields.any { it.name == "mDialogData" && it.typeName.endsWith(".InstallFailed") }
        } ?: return null
        val failedType = method.declaredClass?.fields?.firstOrNull { it.name == "mDialogData" }?.typeName
            ?: return null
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
        }.firstOrNull { candidate ->
            candidate.declaredClass?.fields?.any { it.name == "mDialog" } == true
        } ?: return null
        return mapOf("activityClass" to method.declaredClassName)
    }
}
