package net.ryuya_dev.packageinstallercompat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LicenseCatalogTest {

    @Test
    fun separatesDependenciesAndPreservesOriginalNotice() {
        val entries = parseLicenses("App") { File("build/generated/licenseAssets", it).readText() }
        assertEquals(File("../LICENSE").readText(), entries.first().body)
        assertEquals(
            listOf("AndroidX", "Material Components for Android", "Kotlin", "libxposed Service"),
            entries.drop(1).map { it.title },
        )
        entries.drop(1).forEach {
            assertEquals(File("../NOTICE.md").readText(), it.notice)
            assertEquals(File("../LICENSES/Apache-2.0.txt").readText(), it.body)
        }
    }

    @Test
    fun searchIncludesNameIdentifierAndLicense() {
        val item = LicenseEntry("org.example:service", "Client", "Apache-2.0", "text")
        assertTrue(item.matches(" client "))
        assertTrue(item.matches("EXAMPLE"))
        assertTrue(item.matches("apache"))
        assertTrue(!item.matches("text"))
    }
}
