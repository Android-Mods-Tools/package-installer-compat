package net.ryuya_dev.packageinstallercompat

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties

/**
 * 起動時の連続失敗を検知してフックを自動停止するバージョン認識型クラッシュガード。
 * モジュールバージョン、OS ビルド、対象ホスト APK のいずれかが更新されると自動的に解除される。
 */
internal object CrashGuard {
    private const val TAG = "PackageInstallerCompat"
    private const val SYSTEM_SERVER_FILE = "/data/system/packageinstallercompat_crash_guard.properties"
    internal const val GUARD_DIR_NAME = "packageinstallercompat_guard"
    internal const val MAX_STRIKES = 3

    internal data class State(
        val moduleVersion: Int = 0,
        val hostSignature: String = "",
        val strikes: Int = 0,
        val disabled: Boolean = false,
        val resetEpoch: Long = 0L,
    )

    internal fun evaluateBegin(
        current: State,
        moduleVersion: Int,
        hostSignature: String,
        resetEpoch: Long = 0L,
    ): Pair<Boolean, State> {
        val versionChanged = current.moduleVersion != moduleVersion ||
            current.hostSignature != hostSignature
        val epochReset = resetEpoch > 0L && current.resetEpoch != resetEpoch
        val base = if (versionChanged || epochReset) {
            State(
                moduleVersion = moduleVersion,
                hostSignature = hostSignature,
                resetEpoch = resetEpoch,
            )
        } else {
            current
        }
        if (base.disabled || base.strikes >= MAX_STRIKES) {
            return false to base.copy(disabled = true)
        }
        val nextStrikes = base.strikes + 1
        return true to base.copy(
            moduleVersion = moduleVersion,
            hostSignature = hostSignature,
            strikes = nextStrikes,
            disabled = nextStrikes >= MAX_STRIKES,
            resetEpoch = if (resetEpoch > 0L) resetEpoch else base.resetEpoch,
        )
    }

    internal fun evaluateHealthy(
        moduleVersion: Int,
        hostSignature: String,
        resetEpoch: Long = 0L,
    ): State = State(
        moduleVersion = moduleVersion,
        hostSignature = hostSignature,
        strikes = 0,
        disabled = false,
        resetEpoch = resetEpoch,
    )

    /** system_server 用の永続状態ファイルを返す。 */
    fun systemServerFile(): File = File(SYSTEM_SERVER_FILE)

    /** プロセス名をファイル名として安全な文字列へ正規化する。 */
    internal fun sanitizeProcessName(processName: String?): String {
        val cleaned = processName?.trim()
            ?.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            ?.take(96)
        return if (cleaned.isNullOrBlank()) "main" else cleaned
    }

    /**
     * アプリホスト用の状態ファイルを DE ストレージの専用サブディレクトリ配下に生成する。
     * プロセス名別にファイルを分離し、Play Store などのマルチプロセス競合を防ぐ。
     */
    fun appFile(
        context: Context? = null,
        deviceProtectedDataDir: String? = null,
        dataDir: String? = null,
        processName: String? = null,
    ): File? {
        val baseFilesDir = resolveDeviceProtectedFilesDir(context, deviceProtectedDataDir, dataDir)
            ?: return null
        val guardDir = File(baseFilesDir, GUARD_DIR_NAME)
        val sanitizedProcess = sanitizeProcessName(processName)
        return File(guardDir, "crash_guard_$sanitizedProcess.properties")
    }

    /** DE ストレージの files ディレクトリを優先的に解決する（cache は使用しない）。 */
    internal fun resolveDeviceProtectedFilesDir(
        context: Context? = null,
        deviceProtectedDataDir: String? = null,
        dataDir: String? = null,
    ): File? {
        if (context != null) {
            val fromContext = runCatching {
                context.createDeviceProtectedStorageContext().filesDir
            }.getOrNull()
            if (fromContext != null) return fromContext
        }
        val deDir = deviceProtectedDataDir?.takeIf { it.isNotBlank() }
        if (deDir != null) return File(deDir, "files")
        val ceDir = dataDir?.takeIf { it.isNotBlank() }
        if (ceDir != null) return File(ceDir, "files")
        return null
    }

    /** system_server 用のホスト識別署名を生成する。 */
    fun hostSignatureForSystemServer(
        fingerprint: String = safeFingerprint(),
        sdkInt: Int = safeSdkInt(),
    ): String = "$fingerprint|$sdkInt"

    /** アプリホスト用のホスト識別署名を生成する。 */
    fun hostSignatureForApk(
        apkPath: String?,
        hostVersionCode: Long = 0L,
        splitSourceDirs: Array<String>? = null,
        fingerprint: String = safeFingerprint(),
        sdkInt: Int = safeSdkInt(),
    ): String {
        val file = apkPath?.let { File(it) }?.takeIf { it.isFile }
        val basePart = if (file != null) {
            "${file.path}|${file.length()}|${file.lastModified()}"
        } else {
            apkPath.orEmpty()
        }
        val splitPart = splitSourceDirs
            ?.filter { it.isNotBlank() }
            ?.sorted()
            ?.joinToString(",") { path ->
                val split = File(path)
                if (split.isFile) "$path:${split.length()}:${split.lastModified()}" else path
            }
            .orEmpty()
        return "$fingerprint|$sdkInt|$hostVersionCode|$basePart|$splitPart"
    }

    /**
     * 起動試行を記録し、フック実行を許可するかどうかを返す。
     * ファイルロックでマルチスレッド・マルチプロセス競合を防ぐ。
     */
    @Synchronized
    fun beginAttempt(
        file: File?,
        hostSignature: String,
        moduleVersion: Int = BuildConfig.VERSION_CODE,
        resetEpoch: Long = 0L,
    ): Boolean {
        if (file == null) return true
        return withFileLock(file) {
            val current = readState(file)
            val (allowed, next) = evaluateBegin(current, moduleVersion, hostSignature, resetEpoch)
            if (!allowed) {
                logWarn(
                    "CRASH_GUARD_BLOCKED file=${file.name} module=$moduleVersion strikes=${current.strikes}",
                )
                return@withFileLock false
            }
            writeState(file, next)
            true
        }
    }

    /** 起動後の安定稼働を確認した段階でストライク数をリセットする。 */
    @Synchronized
    fun markHealthy(
        file: File?,
        hostSignature: String,
        moduleVersion: Int = BuildConfig.VERSION_CODE,
        resetEpoch: Long = 0L,
    ) {
        if (file == null) return
        withFileLock(file) {
            val effectiveEpoch = if (resetEpoch > 0L) resetEpoch else readState(file).resetEpoch
            writeState(file, evaluateHealthy(moduleVersion, hostSignature, effectiveEpoch))
        }
    }

    /** 現在の保存状態からストライク数を読み取る。 */
    @Synchronized
    fun readCurrentStrikes(file: File?): Int {
        if (file == null) return 0
        return readState(file).strikes
    }

    internal fun readState(file: File): State {
        if (!file.isFile) return State()
        return runCatching {
            val props = Properties()
            FileInputStream(file).use { props.load(it) }
            State(
                moduleVersion = props.getProperty("moduleVersion", "0").toIntOrNull() ?: 0,
                hostSignature = props.getProperty("hostSignature", ""),
                strikes = props.getProperty("strikes", "0").toIntOrNull() ?: 0,
                disabled = props.getProperty("disabled", "false").toBoolean(),
                resetEpoch = props.getProperty("resetEpoch", "0").toLongOrNull() ?: 0L,
            )
        }.onFailure { error ->
            logWarn("CRASH_GUARD_READ_FAILED file=${file.absolutePath}", error)
        }.getOrDefault(State())
    }

    /**
     * 一時ファイルへの書込・fd.sync()・原子リネームでクラッシュ耐性を確保して保存する。
     * I/O または SELinux 例外は黙殺せず警告ログへ記録する。
     */
    internal fun writeState(file: File, state: State): Boolean {
        return runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
                logWarn("CRASH_GUARD_MKDIR_FAILED dir=${parent.absolutePath}")
                return@runCatching false
            }
            val props = Properties().apply {
                setProperty("moduleVersion", state.moduleVersion.toString())
                setProperty("hostSignature", state.hostSignature)
                setProperty("strikes", state.strikes.toString())
                setProperty("disabled", state.disabled.toString())
                setProperty("resetEpoch", state.resetEpoch.toString())
            }
            val temp = File(
                file.parentFile,
                "${file.name}.${System.nanoTime()}.tmp",
            )
            FileOutputStream(temp).use { fos ->
                props.store(fos, "PackageInstallerCompat CrashGuard")
                fos.flush()
                fos.fd.sync()
            }
            if (!temp.renameTo(file)) {
                logWarn("CRASH_GUARD_RENAME_FAILED from=${temp.absolutePath} to=${file.absolutePath}")
                temp.delete()
                return@runCatching false
            }
            true
        }.onFailure { error ->
            logWarn("CRASH_GUARD_WRITE_FAILED file=${file.absolutePath}", error)
        }.getOrDefault(false)
    }

    private fun <T> withFileLock(file: File, block: () -> T): T {
        val parent = file.parentFile
        if (parent != null && !parent.exists()) {
            runCatching { parent.mkdirs() }
        }
        val lockFile = File(parent, "${file.name}.lock")
        val lockStream = runCatching { FileOutputStream(lockFile) }
            .onFailure { error ->
                logWarn("CRASH_GUARD_LOCK_OPEN_FAILED file=${lockFile.absolutePath}", error)
            }
            .getOrNull()
        if (lockStream == null) return block()
        return lockStream.use { stream ->
            val lock = runCatching { stream.channel.lock() }
                .onFailure { error ->
                    logWarn("CRASH_GUARD_LOCK_FAILED file=${lockFile.absolutePath}", error)
                }
                .getOrNull()
            try {
                block()
            } finally {
                runCatching { lock?.release() }
            }
        }
    }

    private fun safeFingerprint(): String = runCatching { Build.FINGERPRINT }.getOrNull().orEmpty()

    private fun safeSdkInt(): Int = runCatching { Build.VERSION.SDK_INT }.getOrDefault(0)

    private fun logWarn(message: String, error: Throwable? = null) {
        runCatching {
            if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
        }
    }
}
