package net.ryuya_dev.packageinstallercompat

import android.os.ParcelFileDescriptor
import io.github.libxposed.service.XposedService
import java.util.concurrent.atomic.AtomicBoolean

/** 設定変更通知が届かない環境でも、共有ファイルの 1 バイトで設定を同期する。 */
internal object RemoteFlags {
    const val FILE = "install-compat-flags"
    const val MISSING = -1
    private const val MARKER = 0xA0
    const val LOW_TARGET = 1
    const val EXPLAIN_ERRORS = 1 shl 1
    const val SIGNATURE = 1 shl 2
    const val DOWNGRADE = 1 shl 3
    const val SKIP_VERIFICATION = 1 shl 4

    fun from(connection: Connection): Int =
        (if (connection.allowLowTargetSdk) LOW_TARGET else 0) or
            (if (connection.explainInstallErrors) EXPLAIN_ERRORS else 0) or
            (if (connection.globalSignatureEnabled) SIGNATURE else 0) or
            (if (connection.globalDowngradeEnabled) DOWNGRADE else 0) or
            (if (connection.globalVerificationSkipEnabled) SKIP_VERIFICATION else 0)

    fun write(service: XposedService, flags: Int): Boolean = catchNonFatal {
        ParcelFileDescriptor.AutoCloseOutputStream(service.openRemoteFile(FILE)).use { output ->
            output.write(MARKER or flags)
            output.flush()
        }
        read(service::openRemoteFile) == flags
    }.getOrDefault(false)

    fun read(open: (String) -> ParcelFileDescriptor): Int =
        ParcelFileDescriptor.AutoCloseInputStream(open(FILE)).use { input ->
            val value = input.read()
            if (value and 0xE0 == MARKER) value and 0x1F else MISSING
        }
}

/** フック側はメモリだけを参照する。期限切れ時の再取得は一世代につき同時に一件だけ許可する。 */
internal class RemoteFlagCache(
    private val now: () -> Long,
    private val submit: (() -> Unit) -> Boolean,
    private val read: () -> Int,
    private val retired: () -> Boolean,
) {
    private data class Snapshot(val flags: Int, val readAt: Long)
    private val refreshing = AtomicBoolean(false)
    @Volatile private var snapshot: Snapshot? = null

    fun enabled(bit: Int): Boolean {
        if (retired()) return false
        val cached = snapshot
        if (cached == null || now() - cached.readAt >= 250L) {
            refreshIfNeeded()
            // 初回や鮮度を確認できない間は Android 標準の判定を維持する。
            return false
        }
        return cached.flags != RemoteFlags.MISSING && cached.flags and bit != 0
    }

    fun refreshIfNeeded() {
        if (retired() || !refreshing.compareAndSet(false, true)) return
        val current = snapshot
        if (current != null && now() - current.readAt < 250L) {
            refreshing.set(false)
            return
        }
        val accepted = catchNonFatal {
            submit {
                try {
                    if (!retired()) {
                        val flags = catchNonFatal(read).getOrDefault(RemoteFlags.MISSING)
                        if (!retired()) snapshot = Snapshot(flags, now())
                    }
                } finally {
                    refreshing.set(false)
                }
            }
        }.getOrDefault(false)
        if (!accepted) refreshing.set(false)
    }
}
