package net.ryuya_dev.packageinstallercompat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LicenseCatalogTest {
    @Test
    fun bundledLibrariesHaveIndividualNoticesAndCompleteLicenseTexts() {
        val entries = parseLicenses("App") { File("build/generated/licenseAssets", it).readText() }
        assertEquals(File("../LICENSE").readText(), entries.first().body)
        val libraries = entries.drop(1).associateBy { it.title }
        assertEquals(
            setOf("AndroidX", "Material Components for Android", "Kotlin", "libxposed Service",
                "DexKit", "xposed-runtime-kit", "FlatBuffers"),
            libraries.keys,
        )
        val dependencies = File("build.gradle").readText()
        libraries.values.forEach { item ->
            assertTrue(item.notice.contains("https://"))
            if (item.version.isNotBlank() && item.title != "FlatBuffers") {
                assertTrue(dependencies.contains("${item.id}:${item.version}"))
            }
            if (item.license.contains("Apache-2.0")) {
                assertTrue(item.body.contains(File("../LICENSES/Apache-2.0.txt").readText()))
            }
        }
        val dexKit = libraries.getValue("DexKit")
        assertEquals("2.3.1", dexKit.version)
        assertEquals("Apache-2.0 / LGPL-3.0", dexKit.license)
        assertTrue(dexKit.notice.contains("LuckyPray"))
        assertTrue(dexKit.body.contains(File("../LICENSES/DexKit-Core-LGPL-3.0.txt").readText()))
        assertTrue(dexKit.body.contains(File("../LICENSES/GPL-3.0.txt").readText()))
        val kit = libraries.getValue("xposed-runtime-kit")
        assertEquals("0.2.2", kit.version)
        assertEquals("MIT", kit.license)
        assertEquals(File("../LICENSES/xposed-runtime-kit-MIT.txt").readText(), kit.body)
        assertTrue(kit.notice.contains("ryuya0124"))
        val flatBuffers = libraries.getValue("FlatBuffers")
        assertEquals("23.5.26", flatBuffers.version)
        assertEquals("Apache-2.0", flatBuffers.license)
        assertTrue(flatBuffers.notice.contains("Google"))
        assertTrue(!flatBuffers.notice.contains("LuckyPray"))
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
