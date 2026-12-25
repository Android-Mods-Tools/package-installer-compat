package net.ryuya_dev.packageinstallercompat

/** 公開ステータスだけでは区別できないインストール失敗の詳細コードを分類する。 */
internal enum class InstallErrorReason(val title: Int, val detail: Int) {
    SIGNATURE(R.string.error_signature_title, R.string.error_signature_detail),
    APK_SIGNATURE(R.string.error_apk_signature_title, R.string.error_apk_signature_detail),
    DOWNGRADE(R.string.error_downgrade_title, R.string.error_downgrade_detail),
    PERMISSION_DOWNGRADE(R.string.error_permission_downgrade_title, R.string.error_permission_downgrade_detail),
    SANDBOX_DOWNGRADE(R.string.error_sandbox_downgrade_title, R.string.error_sandbox_downgrade_detail),
    OLD_TARGET(R.string.error_old_target_title, R.string.error_old_target_detail),
    NEWER_ANDROID_REQUIRED(R.string.error_newer_android_title, R.string.error_newer_android_detail),
    TOO_NEW_ANDROID(R.string.error_too_new_android_title, R.string.error_too_new_android_detail),
    ALREADY_EXISTS(R.string.error_exists_title, R.string.error_exists_detail),
    SHARED_USER(R.string.error_shared_user_title, R.string.error_shared_user_detail),
    NO_SHARED_USER(R.string.error_no_shared_user_title, R.string.error_no_shared_user_detail),
    NO_SPACE(R.string.error_storage_title, R.string.error_storage_detail),
    CONTAINER(R.string.error_container_title, R.string.error_container_detail),
    ABI(R.string.error_abi_title, R.string.error_abi_detail),
    MISSING_SPLIT(R.string.error_split_title, R.string.error_split_detail),
    MISSING_LIBRARY(R.string.error_library_title, R.string.error_library_detail),
    PROVIDER_CONFLICT(R.string.error_provider_title, R.string.error_provider_detail),
    RESTRICTED(R.string.error_restricted_title, R.string.error_restricted_detail),
    INVALID_URI(R.string.error_invalid_uri_title, R.string.error_invalid_uri_detail),
    INVALID_APK(R.string.error_invalid_title, R.string.error_invalid_detail),
    REPLACE_FAILED(R.string.error_replace_title, R.string.error_replace_detail),
    DEX_OPTIMIZATION(R.string.error_dex_title, R.string.error_dex_detail),
    TEST_ONLY(R.string.error_test_only_title, R.string.error_test_only_detail),
    MISSING_FEATURE(R.string.error_feature_title, R.string.error_feature_detail),
    INSTALL_LOCATION(R.string.error_location_title, R.string.error_location_detail),
    MEDIA_UNAVAILABLE(R.string.error_media_title, R.string.error_media_detail),
    VERIFICATION_TIMEOUT(R.string.error_verify_timeout_title, R.string.error_verify_timeout_detail),
    VERIFICATION_FAILED(R.string.error_verify_title, R.string.error_verify_detail),
    PACKAGE_CHANGED(R.string.error_package_changed_title, R.string.error_package_changed_detail),
    UID_CHANGED(R.string.error_uid_changed_title, R.string.error_uid_changed_detail),
    BAD_MANIFEST(R.string.error_manifest_title, R.string.error_manifest_detail),
    PARSE_FAILED(R.string.error_parse_title, R.string.error_parse_detail),
    BAD_PACKAGE_NAME(R.string.error_package_name_title, R.string.error_package_name_detail),
    INTERNAL(R.string.error_internal_title, R.string.error_internal_detail),
    DUPLICATE_PERMISSION(R.string.error_permission_title, R.string.error_permission_detail),
    NO_NATIVE_LIBRARIES(R.string.error_native_libraries_title, R.string.error_native_libraries_detail),
    ABORTED(R.string.error_aborted_title, R.string.error_aborted_detail),
    SESSION_INVALID(R.string.error_session_title, R.string.error_session_detail),
    BAD_DEX_METADATA(R.string.error_dex_metadata_title, R.string.error_dex_metadata_detail),
    STAGED_SESSION(R.string.error_staged_title, R.string.error_staged_detail),
    MULTIPACKAGE(R.string.error_multipackage_title, R.string.error_multipackage_detail),
    WRONG_INSTALLED_VERSION(R.string.error_expected_version_title, R.string.error_expected_version_detail),
    PROCESS_UNDEFINED(R.string.error_process_title, R.string.error_process_detail),
    CORE_ONLY(R.string.error_core_only_title, R.string.error_core_only_detail),
    COMPRESSED_RESOURCES(R.string.error_resources_title, R.string.error_resources_detail),
    SKIPPED(R.string.error_skipped_title, R.string.error_skipped_detail),
    BAD_PERMISSION_GROUP(R.string.error_permission_group_title, R.string.error_permission_group_detail),
    ACTIVATION(R.string.error_activation_title, R.string.error_activation_detail),
    PRE_APPROVAL(R.string.error_preapproval_title, R.string.error_preapproval_detail),
    LIBRARY_CERTIFICATE(R.string.error_library_certificate_title, R.string.error_library_certificate_detail),
    MULTI_ARCH(R.string.error_multi_arch_title, R.string.error_multi_arch_detail),
    SAMSUNG_DATE(R.string.error_samsung_date_title, R.string.error_samsung_date_detail),
    SAMSUNG_BUILD(R.string.error_samsung_build_title, R.string.error_samsung_build_detail),
    SAMSUNG_CERTIFICATION(R.string.error_samsung_certification_title, R.string.error_samsung_certification_detail),
    SAMSUNG_ASKS_TOKEN(R.string.error_samsung_asks_token_title, R.string.error_samsung_asks_token_detail),
    SAMSUNG_ASKS_AUTH(R.string.error_samsung_asks_auth_title, R.string.error_samsung_asks_auth_detail),
    SAMSUNG_ADP(R.string.error_samsung_adp_title, R.string.error_samsung_adp_detail),
    SAMSUNG_CROSS_DOWN(R.string.error_samsung_cross_down_title, R.string.error_samsung_cross_down_detail),
    SAMSUNG_PARASOL(R.string.error_samsung_parasol_title, R.string.error_samsung_parasol_detail),
    UNKNOWN(R.string.error_unknown_title, R.string.error_unknown_detail);

    companion object {
        fun fromLegacyCode(code: Int?, samsungCodePresent: Boolean = false): InstallErrorReason = when (code) {
            -7 -> SIGNATURE
            -118, -103, -104 -> APK_SIGNATURE
            -25 -> DOWNGRADE
            -26 -> PERMISSION_DOWNGRADE
            -27 -> SANDBOX_DOWNGRADE
            -29 -> OLD_TARGET
            -12 -> NEWER_ANDROID_REQUIRED
            -14 -> TOO_NEW_ANDROID
            -1, -5 -> ALREADY_EXISTS
            -6 -> NO_SHARED_USER
            -8 -> SHARED_USER
            -4 -> NO_SPACE
            -16, -113 -> ABI
            -28 -> MISSING_SPLIT
            -9 -> MISSING_LIBRARY
            -13 -> PROVIDER_CONFLICT
            -111 -> RESTRICTED
            -2, -100 -> INVALID_APK
            -3 -> INVALID_URI
            -10 -> REPLACE_FAILED
            -11 -> DEX_OPTIMIZATION
            -15 -> TEST_ONLY
            -17 -> MISSING_FEATURE
            -18 -> CONTAINER
            -19 -> INSTALL_LOCATION
            -20 -> MEDIA_UNAVAILABLE
            -21 -> VERIFICATION_TIMEOUT
            -22 -> VERIFICATION_FAILED
            -23 -> PACKAGE_CHANGED
            -24 -> UID_CHANGED
            -101, -108, -109 -> BAD_MANIFEST
            -102, -105 -> PARSE_FAILED
            -106 -> BAD_PACKAGE_NAME
            -107 -> NO_SHARED_USER
            -110 -> INTERNAL
            -112, -126 -> DUPLICATE_PERMISSION
            -114 -> NO_NATIVE_LIBRARIES
            -115 -> ABORTED
            -116 -> SESSION_INVALID
            -117 -> BAD_DEX_METADATA
            -119 -> STAGED_SESSION
            -120 -> MULTIPACKAGE
            -121 -> WRONG_INSTALLED_VERSION
            -122 -> PROCESS_UNDEFINED
            -123 -> CORE_ONLY
            -124 -> COMPRESSED_RESOURCES
            -125 -> SKIPPED
            -127 -> BAD_PERMISSION_GROUP
            -128 -> ACTIVATION
            -129 -> PRE_APPROVAL
            -130 -> LIBRARY_CERTIFICATE
            -131 -> MULTI_ARCH
            -3000 -> if (samsungCodePresent) SAMSUNG_DATE else UNKNOWN
            -3001 -> if (samsungCodePresent) SAMSUNG_BUILD else UNKNOWN
            -3002 -> if (samsungCodePresent) SAMSUNG_CERTIFICATION else UNKNOWN
            -3003 -> if (samsungCodePresent) SAMSUNG_ASKS_TOKEN else UNKNOWN
            -3004 -> if (samsungCodePresent) SAMSUNG_ASKS_AUTH else UNKNOWN
            -3005 -> if (samsungCodePresent) SAMSUNG_ADP else UNKNOWN
            -3006 -> if (samsungCodePresent) SAMSUNG_CROSS_DOWN else UNKNOWN
            -3007 -> if (samsungCodePresent) SAMSUNG_PARASOL else UNKNOWN
            else -> UNKNOWN
        }
    }
}
