package net.ryuya_dev.packageinstallercompat

import android.content.Context
import android.content.SharedPreferences

/**
 * 各ホストプロセスから報告されたクラッシュ保護の状態を DE ストレージへ永続化し、
 * UI から現在ブロック発動中のホスト一覧を参照できるようにするストア。
 */
internal object GuardStatusStore {
    const val HOST_SYSTEM_SERVER = "system_server"
    const val HOST_INSTALLER_GOOGLE = "com.google.android.packageinstaller"
    const val HOST_INSTALLER_AOSP = "com.android.packageinstaller"
    const val HOST_GALAXY_STORE = "com.sec.android.app.samsungapps"
    const val HOST_PLAY_STORE = "com.android.vending"

    const val STATUS_BLOCKED = "blocked"
    const val STATUS_HEALTHY = "healthy"

    private const val PREFS_NAME = "crash_guard_status"
    private const val RESET_EPOCH = "reset_epoch"
    private const val ENTRY_PREFIX = "entry."
    private const val MAX_STORED_ENTRIES = 32

    val ALLOWED_APP_HOSTS: Set<String> = setOf(
        HOST_INSTALLER_GOOGLE,
        HOST_INSTALLER_AOSP,
        HOST_GALAXY_STORE,
        HOST_PLAY_STORE,
    )

    val ALLOWED_HOSTS: Set<String> = ALLOWED_APP_HOSTS + HOST_SYSTEM_SERVER

    /** ホスト・プロセス単位のクラッシュ保護状態レコード。 */
    internal data class Entry(
        val host: String,
        val processName: String,
        val blocked: Boolean,
        val strikes: Int,
        val moduleVersion: Int,
        val resetEpoch: Long,
        val updatedAt: Long,
    )

    internal fun encodeEntry(entry: Entry): String = listOf(
        entry.host,
        entry.processName,
        if (entry.blocked) STATUS_BLOCKED else STATUS_HEALTHY,
        entry.strikes.toString(),
        entry.moduleVersion.toString(),
        entry.resetEpoch.toString(),
        entry.updatedAt.toString(),
    ).joinToString("|")

    internal fun decodeEntry(raw: String): Entry? {
        val parts = raw.split('|')
        if (parts.size != 7) return null
        val host = parts[0].takeIf { it in ALLOWED_HOSTS } ?: return null
        val processName = parts[1].ifBlank { host }
        val status = parts[2]
        if (status != STATUS_BLOCKED && status != STATUS_HEALTHY) return null
        val strikes = parts[3].toIntOrNull() ?: return null
        val moduleVersion = parts[4].toIntOrNull() ?: return null
        val resetEpoch = parts[5].toLongOrNull() ?: return null
        val updatedAt = parts[6].toLongOrNull() ?: return null
        return Entry(
            host = host,
            processName = processName,
            blocked = status == STATUS_BLOCKED,
            strikes = strikes,
            moduleVersion = moduleVersion,
            resetEpoch = resetEpoch,
            updatedAt = updatedAt,
        )
    }

    /** 現在のモジュールバージョンとリセットエポックに照らして有効なブロック中ホスト一覧を抽出する。 */
    internal fun filterActiveBlockedHosts(
        entries: Collection<Entry>,
        currentModuleVersion: Int,
        currentResetEpoch: Long,
    ): List<String> = entries
        .asSequence()
        .filter { entry ->
            entry.blocked &&
                entry.moduleVersion == currentModuleVersion &&
                (currentResetEpoch <= 0L || entry.resetEpoch >= currentResetEpoch)
        }
        .map { it.host }
        .distinct()
        .sorted()
        .toList()

    private fun preferences(context: Context): SharedPreferences =
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** ホストから報告されたブロック/正常状態を同期書込 (commit) で永続化する。 */
    @Synchronized
    fun recordStatus(
        context: Context,
        host: String,
        processName: String,
        blocked: Boolean,
        strikes: Int,
        moduleVersion: Int,
        resetEpoch: Long,
        updatedAt: Long = System.currentTimeMillis(),
    ): Boolean {
        if (host !in ALLOWED_HOSTS || moduleVersion <= 0) return false
        val safeProcess = CrashGuard.sanitizeProcessName(processName.ifBlank { host })
        val key = "$ENTRY_PREFIX$host.$safeProcess"
        val prefs = preferences(context)
        if (resetEpoch < prefs.getLong(RESET_EPOCH, 0L)) return false
        val previous = prefs.getString(key, null)?.let(::decodeEntry)
        if (previous != null && (previous.moduleVersion > moduleVersion ||
                previous.moduleVersion == moduleVersion && previous.resetEpoch > resetEpoch)) return false
        val edit = prefs.edit()
        if (prefs.all.size >= MAX_STORED_ENTRIES && !prefs.contains(key)) {
            prefs.all.keys.filter { it.startsWith(ENTRY_PREFIX) }.forEach { edit.remove(it) }
        }
        val entry = Entry(
            host = host,
            processName = safeProcess,
            blocked = blocked,
            strikes = strikes.coerceIn(0, 100),
            moduleVersion = moduleVersion,
            resetEpoch = resetEpoch.coerceAtLeast(0L),
            updatedAt = updatedAt,
        )
        return edit.putString(key, encodeEntry(entry)).commit()
    }

    /** 現在ブロック発動中のホスト一覧を返す。 */
    @Synchronized
    fun activeBlockedHosts(
        context: Context,
        currentModuleVersion: Int = BuildConfig.VERSION_CODE,
        currentResetEpoch: Long = 0L,
    ): List<String> {
        val prefs = preferences(context)
        val entries = prefs.all.values
            .mapNotNull { value -> (value as? String)?.let(::decodeEntry) }
        return filterActiveBlockedHosts(entries, currentModuleVersion, maxOf(currentResetEpoch, prefs.getLong(RESET_EPOCH, 0L)))
    }

    /** リモート設定を読めない再接続中も、解除済みの古い報告を再表示しない。 */
    @Synchronized
    fun recordReset(context: Context, epoch: Long): Boolean {
        val prefs = preferences(context)
        if (epoch <= prefs.getLong(RESET_EPOCH, 0L)) return true
        val edit = prefs.edit().putLong(RESET_EPOCH, epoch)
        for ((key, value) in prefs.all) {
            if (key.startsWith(ENTRY_PREFIX) && value is String && (decodeEntry(value)?.resetEpoch ?: 0L) < epoch) {
                edit.remove(key)
            }
        }
        return edit.commit()
    }
}
