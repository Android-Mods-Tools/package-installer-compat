package dev.ryuya.packageinstallercompat

internal object Settings {
    const val GROUP = "install_compatibility"
    const val ALLOW_LOW_TARGET_SDK = "allow_low_target_sdk"
    const val SIGNATURE_PACKAGE = "signature_package"
    const val SIGNATURE_SHA256 = "signature_sha256"
    const val SIGNATURE_ENABLED = "signature_enabled"
    const val EXPLAIN_INSTALL_ERRORS = "explain_install_errors"
    const val DOWNGRADE_PACKAGE = "downgrade_package"
    const val DOWNGRADE_VERSION = "downgrade_version"
    const val DOWNGRADE_ENABLED = "downgrade_enabled"
    const val SKIP_VERIFICATION = "skip_verification"
}
