package net.ryuya_dev.packageinstallercompat

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

/**
 * フック対象ホストプロセスからクラッシュ保護のブロック/正常状態を受け取る ContentProvider。
 * 呼び出し元 UID と対象ホストの一致を厳格に検証し、任意アプリからの不正書込を防ぐ。
 */
class GuardStatusProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (method != METHOD_REPORT || extras == null) {
            throw IllegalArgumentException("Unsupported operation")
        }
        val host = arg?.takeIf { it in GuardStatusStore.ALLOWED_HOSTS }
            ?: throw IllegalArgumentException("Unsupported host")
        val appContext = requireNotNull(context)
        val callingUid = Binder.getCallingUid()
        val callerPackages = runCatching {
            appContext.packageManager.getPackagesForUid(callingUid)?.toSet()
        }.getOrNull().orEmpty()
        if (!isCallerAuthorized(callingUid, callerPackages, host)) {
            throw SecurityException("Unauthorized caller for host=$host")
        }
        val status = extras.getString(KEY_STATUS)
        if (status != GuardStatusStore.STATUS_BLOCKED && status != GuardStatusStore.STATUS_HEALTHY) {
            throw IllegalArgumentException("Invalid guard status")
        }
        val processName = extras.getString(KEY_PROCESS_NAME)?.take(MAX_PROCESS_NAME_LENGTH).orEmpty()
        val strikes = extras.getInt(KEY_STRIKES, 0).coerceIn(0, MAX_STRIKES_VALUE)
        val moduleVersion = extras.getInt(KEY_MODULE_VERSION, 0)
        val resetEpoch = extras.getLong(KEY_RESET_EPOCH, 0L).coerceAtLeast(0L)
        if (moduleVersion <= 0) {
            throw IllegalArgumentException("Invalid module version")
        }
        val saved = GuardStatusStore.recordStatus(
            context = appContext,
            host = host,
            processName = processName,
            blocked = status == GuardStatusStore.STATUS_BLOCKED,
            strikes = strikes,
            moduleVersion = moduleVersion,
            resetEpoch = resetEpoch,
        )
        if (saved) (appContext.applicationContext as? CompatApplication)?.onGuardStatusChanged()
        return Bundle().apply { putBoolean(KEY_SAVED, saved) }
    }

    override fun query(
        uri: Uri,
        projection: Array<String?>?,
        selection: String?,
        selectionArgs: Array<String?>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String?>?): Int =
        throw UnsupportedOperationException()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String?>?,
    ): Int = throw UnsupportedOperationException()

    companion object {
        const val AUTHORITY = "net.ryuya_dev.packageinstallercompat.guard_status"
        val URI: Uri by lazy { Uri.parse("content://$AUTHORITY") }
        const val METHOD_REPORT = "report_guard_status"
        const val KEY_STATUS = "status"
        const val KEY_PROCESS_NAME = "process_name"
        const val KEY_STRIKES = "strikes"
        const val KEY_MODULE_VERSION = "module_version"
        const val KEY_RESET_EPOCH = "reset_epoch"
        const val KEY_SAVED = "saved"

        private const val MAX_PROCESS_NAME_LENGTH = 128
        private const val MAX_STRIKES_VALUE = 100

        /** 呼び出し元 UID およびパッケージ群が指定ホストの状態報告権限を持つか判定する。 */
        internal fun isCallerAuthorized(
            callingUid: Int,
            callerPackages: Set<String>,
            host: String,
        ): Boolean {
            if (host == GuardStatusStore.HOST_SYSTEM_SERVER) {
                return callingUid == Process.SYSTEM_UID
            }
            if (host in GuardStatusStore.ALLOWED_APP_HOSTS) {
                return host in callerPackages
            }
            return false
        }
    }
}
