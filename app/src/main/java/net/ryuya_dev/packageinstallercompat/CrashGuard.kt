package net.ryuya_dev.packageinstallercompat

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import dev.ryuya.xposedkit.CrashGuardPolicy
import dev.ryuya.xposedkit.CrashGuardState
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
    internal const val MAX_STRIKES = CrashGuardPolicy.DEFAULT_MAX_STRIKES
    internal const val STRIKE_WINDOW_MS = CrashGuardPolicy.DEFAULT_STRIKE_WINDOW_MS

    internal data class State(
        val moduleVersion: Int = 0,
        val hostSignature: String = "",
        val strikes: Int = 0,
        val disabled: Boolean = false,
        val resetEpoch: Long = 0L,
        val lastPid: Int = 0,
        val lastAttemptAtMs: Long = 0L,
        val lastExitTimestamp: Long = 0L,
    )

    internal data class ExitRecord(
        val pid: Int,
        val reason: Int,
        val timestamp: Long,
        val importance: Int = 0,
    )

    internal data class AttemptResult(
        val allowed: Boolean,
        val state: State,
        val previousPid: Int,
        val previousAttemptAtMs: Long,
        val previousHadPendingStrike: Boolean,
    )

    internal data class ReconcileResult(
        val state: State,
        val changed: Boolean,
        val unblocked: Boolean,
        val blocked: Boolean,
    )

    internal fun isBenignExit(reason: Int?, importance: Int? = null): Boolean = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF,
        ApplicationExitInfo.REASON_LOW_MEMORY,
        ApplicationExitInfo.REASON_USER_REQUESTED,
        ApplicationExitInfo.REASON_USER_STOPPED,
        ApplicationExitInfo.REASON_DEPENDENCY_DIED,
        ApplicationExitInfo.REASON_PERMISSION_CHANGE,
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
        ApplicationExitInfo.REASON_PACKAGE_UPDATED,
        ApplicationExitInfo.REASON_OTHER,
        ApplicationExitInfo.REASON_FREEZER,
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> true
        ApplicationExitInfo.REASON_ANR -> importance != null && importance > IMPORTANCE_VISIBLE
        else -> false
    }

    internal fun isCrashExit(reason: Int?, importance: Int? = null): Boolean = when (reason) {
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> true
        ApplicationExitInfo.REASON_ANR -> importance == null || importance <= IMPORTANCE_VISIBLE
        else -> false
    }

    private fun State.requiresReset(version: Int, signature: String, epoch: Long): Boolean =
        moduleVersion != version || hostSignature != signature || (epoch > 0L && resetEpoch != epoch)

    internal fun evaluateBegin(
        current: State,
        moduleVersion: Int,
        hostSignature: String,
        resetEpoch: Long = 0L,
        nowMs: Long = 0L,
        pid: Int = 0,
        windowMs: Long = STRIKE_WINDOW_MS,
    ): Pair<Boolean, State> {
        val result = evaluateAttempt(current, moduleVersion, hostSignature, resetEpoch, nowMs, pid, windowMs)
        return result.allowed to result.state
    }

    private fun evaluateAttempt(
        current: State,
        moduleVersion: Int,
        hostSignature: String,
        resetEpoch: Long,
        nowMs: Long,
        pid: Int,
        windowMs: Long,
    ): AttemptResult {
        // 毎回、直前の試行を窓の起点とする。どちらかの時刻が未記録なら経過時間をゼロとみなす。
        val hasTimes = nowMs > 0L && current.lastAttemptAtMs > 0L
        val (allowed, next) = CrashGuardPolicy.evaluateBegin(
            current = CrashGuardState(
                moduleVersion = current.moduleVersion,
                scopeSignature = current.hostSignature,
                strikes = current.strikes,
                disabled = current.disabled,
                resetEpoch = current.resetEpoch,
                lastAttemptAtMs = current.lastAttemptAtMs,
                windowStartAtMs = current.lastAttemptAtMs,
            ),
            moduleVersion = moduleVersion,
            scopeSignature = hostSignature,
            resetEpoch = resetEpoch,
            nowMs = if (hasTimes) nowMs else current.lastAttemptAtMs,
            strikeWindowMs = if (hasTimes) windowMs else 0L,
        )

        // リセット時は終了履歴と同一 PID 判定も新しい世代から始める。
        val base = if (current.requiresReset(moduleVersion, hostSignature, resetEpoch)) State() else current
        fun attempt(state: State, pending: Boolean = base.strikes > 0) =
            AttemptResult(allowed, state, base.lastPid, base.lastAttemptAtMs, pending)

        // 停止中は前回の終了履歴を照合できるように、最終試行を上書きしない。
        if (!allowed) return attempt(next.withHistory(base))
        if (pid > 0 && base.lastPid == pid) return attempt(base)

        // 今回分を除いてもストライクが残る場合だけ、前回分を照合対象にする。
        return attempt(next.withHistory(base, pid, nowMs), pending = next.strikes > 1)
    }

    private fun CrashGuardState.withHistory(history: State, pid: Int = 0, nowMs: Long = 0L) = State(
        moduleVersion = moduleVersion,
        hostSignature = scopeSignature,
        strikes = strikes,
        disabled = disabled,
        resetEpoch = resetEpoch,
        lastPid = if (pid > 0) pid else history.lastPid,
        lastAttemptAtMs = if (nowMs > 0L) nowMs else history.lastAttemptAtMs,
        lastExitTimestamp = history.lastExitTimestamp,
    )

    internal fun evaluateHealthy(
        moduleVersion: Int,
        hostSignature: String,
        resetEpoch: Long = 0L,
        current: State = State(),
    ): State = CrashGuardPolicy.evaluateHealthy(moduleVersion, hostSignature, resetEpoch).withHistory(current)

    internal fun evaluateReconcileExit(
        current: State,
        moduleVersion: Int,
        hostSignature: String,
        resetEpoch: Long = 0L,
        currentPid: Int,
        previousPid: Int,
        previousHadPendingStrike: Boolean,
        exitRecord: ExitRecord?,
        nowMs: Long = 0L,
        windowMs: Long = STRIKE_WINDOW_MS,
    ): ReconcileResult {
        fun result(next: State) = ReconcileResult(
            state = next,
            changed = next != current,
            unblocked = current.disabled && !next.disabled,
            blocked = next.disabled,
        )
        if (current.requiresReset(moduleVersion, hostSignature, resetEpoch)) {
            val reset = State(
                moduleVersion = moduleVersion,
                hostSignature = hostSignature,
                resetEpoch = resetEpoch,
                lastExitTimestamp = current.lastExitTimestamp,
            )
            return result(reset)
        }
        if (exitRecord == null || exitRecord.timestamp <= current.lastExitTimestamp) return result(current)
        if (previousPid > 0 && exitRecord.pid != previousPid) return result(current)

        val recorded = current.copy(lastExitTimestamp = exitRecord.timestamp)
        val nextStrikes = when {
            isBenignExit(exitRecord.reason, exitRecord.importance) -> when {
                // 今回の起動が拒否された場合は前回分だけを取り消す。
                current.disabled && current.lastPid != currentPid &&
                    (previousPid <= 0 || current.lastPid == previousPid) ->
                    (current.strikes - 1).coerceAtLeast(0)
                // 今回分は安定稼働が確認されるまで残す。
                current.lastPid == currentPid && previousHadPendingStrike ->
                    (current.strikes - 1).coerceAtLeast(1)
                else -> return result(recorded)
            }
            // 安定稼働確認後に発生した実クラッシュも時間窓内なら一度だけ加算する。
            isCrashExit(exitRecord.reason, exitRecord.importance) &&
                !previousHadPendingStrike && !current.disabled &&
                (nowMs <= 0L || (nowMs >= exitRecord.timestamp && nowMs - exitRecord.timestamp <= windowMs)) ->
                current.strikes + 1
            else -> return result(recorded)
        }
        return result(recorded.copy(strikes = nextStrikes, disabled = nextStrikes >= MAX_STRIKES))
    }

    fun findPreviousExit(context: Context?, previousPid: Int, processName: String? = null): ExitRecord? {
        if (context == null || previousPid <= 0 || previousPid == Process.myPid()) return null
        return runCatching {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return null
            val exits = manager.getHistoricalProcessExitReasons(context.packageName, previousPid, 8)
                .filter { it.pid == previousPid }
            val exit = exits.firstOrNull { processName == null || it.processName == processName }
                ?: exits.firstOrNull() ?: return null
            ExitRecord(exit.pid, exit.reason, exit.timestamp, exit.importance)
        }.getOrNull()
    }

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
        nowMs: Long = System.currentTimeMillis(),
        pid: Int = 0,
    ): Boolean = beginAttemptDetailed(file, hostSignature, moduleVersion, resetEpoch, nowMs, pid).allowed

    @Synchronized
    fun beginAttemptDetailed(
        file: File?,
        hostSignature: String,
        moduleVersion: Int = BuildConfig.VERSION_CODE,
        resetEpoch: Long = 0L,
        nowMs: Long = System.currentTimeMillis(),
        pid: Int = 0,
        windowMs: Long = STRIKE_WINDOW_MS,
    ): AttemptResult {
        fun evaluate(current: State) =
            evaluateAttempt(current, moduleVersion, hostSignature, resetEpoch, nowMs, pid, windowMs)

        if (file == null) return evaluate(State())
        return withFileLock(file) {
            val current = readState(file)
            val result = evaluate(current)
            if (!result.allowed) {
                logWarn(
                    "CRASH_GUARD_BLOCKED file=${file.name} module=$moduleVersion strikes=${current.strikes}",
                )
            }
            if (result.state != current) writeState(file, result.state)
            result
        }
    }

    @Synchronized
    fun reconcilePreviousExit(
        file: File?,
        hostSignature: String,
        moduleVersion: Int = BuildConfig.VERSION_CODE,
        resetEpoch: Long = 0L,
        currentPid: Int,
        previousPid: Int,
        previousHadPendingStrike: Boolean,
        exitRecord: ExitRecord?,
        nowMs: Long = System.currentTimeMillis(),
        windowMs: Long = STRIKE_WINDOW_MS,
    ): ReconcileResult {
        if (file == null) return ReconcileResult(State(), changed = false, unblocked = false, blocked = false)
        return withFileLock(file) {
            val result = evaluateReconcileExit(
                readState(file), moduleVersion, hostSignature, resetEpoch,
                currentPid, previousPid, previousHadPendingStrike, exitRecord, nowMs, windowMs,
            )
            if (result.changed) writeState(file, result.state)
            result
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
            val current = readState(file)
            val effectiveEpoch = if (resetEpoch > 0L) resetEpoch else current.resetEpoch
            writeState(file, evaluateHealthy(moduleVersion, hostSignature, effectiveEpoch, current))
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
                lastPid = props.getProperty("lastPid", "0").toIntOrNull() ?: 0,
                lastAttemptAtMs = props.getProperty("lastAttemptAtMs", "0").toLongOrNull() ?: 0L,
                lastExitTimestamp = props.getProperty("lastExitTimestamp", "0").toLongOrNull() ?: 0L,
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
                setProperty("lastPid", state.lastPid.toString())
                setProperty("lastAttemptAtMs", state.lastAttemptAtMs.toString())
                setProperty("lastExitTimestamp", state.lastExitTimestamp.toString())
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
