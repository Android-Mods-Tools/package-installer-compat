package net.ryuya_dev.packageinstallercompat

import android.os.ParcelFileDescriptor
import io.github.libxposed.service.XposedService

/** A one-byte snapshot avoids Vector 2.2's stale system_server preference subscription. */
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

    fun write(service: XposedService, flags: Int) {
        ParcelFileDescriptor.AutoCloseOutputStream(service.openRemoteFile(FILE)).use { output ->
            output.write(MARKER or flags)
        }
    }

    fun read(open: (String) -> ParcelFileDescriptor): Int =
        ParcelFileDescriptor.AutoCloseInputStream(open(FILE)).use { input ->
            val value = input.read()
            if (value and 0xE0 == MARKER) value and 0x1F else MISSING
        }
}
