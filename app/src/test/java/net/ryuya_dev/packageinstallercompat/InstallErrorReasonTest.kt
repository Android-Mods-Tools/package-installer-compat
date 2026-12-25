package net.ryuya_dev.packageinstallercompat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class InstallErrorReasonTest {
    @Test fun importantFailuresStayDistinct() {
        assertEquals(InstallErrorReason.SIGNATURE, InstallErrorReason.fromLegacyCode(-7))
        assertEquals(InstallErrorReason.DOWNGRADE, InstallErrorReason.fromLegacyCode(-25))
        assertEquals(InstallErrorReason.OLD_TARGET, InstallErrorReason.fromLegacyCode(-29))
        assertEquals(InstallErrorReason.ALREADY_EXISTS, InstallErrorReason.fromLegacyCode(-1))
        assertEquals(InstallErrorReason.NEWER_ANDROID_REQUIRED, InstallErrorReason.fromLegacyCode(-12))
    }

    @Test fun missingCodeIsNotAnInternalErrorAndInvalidUriIsNotAnInvalidApk() {
        assertEquals(InstallErrorReason.UNKNOWN, InstallErrorReason.fromLegacyCode(null))
        assertEquals(InstallErrorReason.INTERNAL, InstallErrorReason.fromLegacyCode(-110))
        assertEquals(InstallErrorReason.INVALID_URI, InstallErrorReason.fromLegacyCode(-3))
        assertEquals(InstallErrorReason.INVALID_APK, InstallErrorReason.fromLegacyCode(-2))
        assertEquals(R.string.error_downgrade_detail, InstallErrorReason.fromLegacyCode(-25).detail)
        for ((locale, revision) in mapOf("values" to "revision", "values-ja" to "リビジョン")) {
            val xml = java.io.File("src/main/res/$locale/strings.xml").readLines()
            assertEquals(true, xml.single { "error_downgrade_detail" in it }.contains(revision))
        }
    }

    @Test fun allDeviceInstallAndParseCodesHaveAnExplanation() {
        for (code in (-29..-1) + (-131..-100)) {
            assertNotEquals("Code $code", InstallErrorReason.UNKNOWN,
                InstallErrorReason.fromLegacyCode(code))
        }
        for (code in -3007..-3000) {
            assertNotEquals("Samsung code $code", InstallErrorReason.UNKNOWN,
                InstallErrorReason.fromLegacyCode(code, samsungCodePresent = true))
            assertEquals("Other firmware code $code", InstallErrorReason.UNKNOWN,
                InstallErrorReason.fromLegacyCode(code))
        }
    }

    @Test fun futureVendorCodeDoesNotClaimTheWrongCause() {
        assertEquals(InstallErrorReason.UNKNOWN, InstallErrorReason.fromLegacyCode(-132))
    }
}
