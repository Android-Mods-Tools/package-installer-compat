package net.ryuya_dev.packageinstallercompat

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
    private const val APP_FILE_NAME = "packageinstallercompat_crash_guard.properties"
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

    fun systemServerFile(): File = File(SYSTEM_SERVER_FILE)

    fun appFile(dataDir: String?): File? = dataDir?.takeIf { it.isNotBlank() }?.let {
        File(File(it, "cache"), APP_FILE_NAME)
    }

    fun hostSignatureForApk(apkPath: String?): String {
        val fp = Build.FINGERPRINT ?: ""
        val file = apkPath?.let { File(it) }?.takeIf { it.isFile }
        return if (file != null) "$fp|${file.length()}|${file.lastModified()}" else fp
    }

    @Synchronized
    fun beginAttempt(
        file: File?,
        hostSignature: String,
        moduleVersion: Int = BuildConfig.VERSION_CODE,
        resetEpoch: Long = 0L,
    ): Boolean {
        if (file == null) return true
        val current = readState(file)
        val (allowed, next) = evaluateBegin(current, moduleVersion, hostSignature, resetEpoch)
        if (!allowed) {
            Log.w(TAG, "CRASH_GUARD_BLOCKED file=${file.name} module=$moduleVersion strikes=${current.strikes}")
            return false
        }
        writeState(file, next)
        return true
    }

    @Synchronized
    fun markHealthy(
        file: File?,
        hostSignature: String,
        moduleVersion: Int = BuildConfig.VERSION_CODE,
        resetEpoch: Long = 0L,
    ) {
        if (file == null) return
        val effectiveEpoch = if (resetEpoch > 0L) resetEpoch else readState(file).resetEpoch
        writeState(file, evaluateHealthy(moduleVersion, hostSignature, effectiveEpoch))
    }

    internal fun readState(file: File): State = runCatching {
        if (!file.isFile || !file.canRead()) return@runCatching State()
        val props = Properties()
        FileInputStream(file).use { props.load(it) }
        State(
            moduleVersion = props.getProperty("moduleVersion", "0").toIntOrNull() ?: 0,
            hostSignature = props.getProperty("hostSignature", ""),
            strikes = props.getProperty("strikes", "0").toIntOrNull() ?: 0,
            disabled = props.getProperty("disabled", "false").toBoolean(),
            resetEpoch = props.getProperty("resetEpoch", "0").toLongOrNull() ?: 0L,
        )
    }.getOrDefault(State())

    internal fun writeState(file: File, state: State) {
        runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val props = Properties().apply {
                setProperty("moduleVersion", state.moduleVersion.toString())
                setProperty("hostSignature", state.hostSignature)
                setProperty("strikes", state.strikes.toString())
                setProperty("disabled", state.disabled.toString())
                setProperty("resetEpoch", state.resetEpoch.toString())
            }
            val temp = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(temp).use { props.store(it, "PackageInstallerCompat CrashGuard") }
            if (!temp.renameTo(file)) temp.delete()
        }
    }
}
