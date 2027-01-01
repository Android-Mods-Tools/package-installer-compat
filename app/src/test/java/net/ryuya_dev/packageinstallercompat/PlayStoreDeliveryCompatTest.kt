package net.ryuya_dev.packageinstallercompat

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayStoreDeliveryCompatTest {
    private class FakeDeliveryRequest

    private class FakeDeliveryUriBuilder {
        @Suppress("unused")
        fun instanceMethod(doc: String, req: FakeDeliveryRequest): Uri? = null

        companion object {
            @JvmStatic
            fun validBuilder(doc: String, req: FakeDeliveryRequest): Uri? = null

            @JvmStatic
            fun wrongReturn(doc: String, req: FakeDeliveryRequest): String = doc

            @JvmStatic
            fun wrongParam1(doc: String, second: String): Uri? = null

            @JvmStatic
            fun primitiveParam1(doc: String, versionCode: Int): Uri? = null
        }
    }

    @Test
    fun trackerRecordsMismatchAndSanitizesOnlyMatchingCertHash() {
        val tracker = PlayCertMismatchTracker()
        tracker.recordMismatch("com.example.cam", listOf("galaxyCertHash"))

        assertTrue(tracker.shouldSanitizeDelivery("com.example.cam", "galaxyCertHash"))
        assertFalse(tracker.shouldSanitizeDelivery("com.example.other", "galaxyCertHash"))
        // 証明書が正規 Play 署名へ切り替わっていれば補正せず古い記録を自動掃除する
        assertFalse(tracker.shouldSanitizeDelivery("com.example.cam", "playOfficialHash"))
        assertEquals(0, tracker.size())
    }

    @Test
    fun trackerIgnoresNullOrEmptyCertMatchAndClearsOnGenuineMatch() {
        val tracker = PlayCertMismatchTracker()
        tracker.recordMismatch("com.example.cam", listOf("galaxyCertHash"))

        // Play ストアの ambo.a(null) は比較せず true を返すため、不一致記録を消してはいけない
        tracker.recordMatch("com.example.cam", null)
        tracker.recordMatch("com.example.cam", emptyList())
        assertTrue(tracker.shouldSanitizeDelivery("com.example.cam", "galaxyCertHash"))

        // 非空の証明書配列で正規一致したときのみ削除される
        tracker.recordMatch("com.example.cam", listOf("playOfficialHash"))
        assertFalse(tracker.shouldSanitizeDelivery("com.example.cam", "galaxyCertHash"))
        assertEquals(0, tracker.size())
    }

    @Test
    fun trackerEvictsWhenMaxEntriesReached() {
        val tracker = PlayCertMismatchTracker(maxEntries = 3)
        tracker.recordMismatch("pkg.1", listOf("h1"))
        tracker.recordMismatch("pkg.2", listOf("h2"))
        tracker.recordMismatch("pkg.3", listOf("h3"))
        tracker.recordMismatch("pkg.4", listOf("h4"))

        assertEquals(3, tracker.size())
        assertTrue(tracker.shouldSanitizeDelivery("pkg.4", "h4"))
    }

    @Test
    fun trackerSnapshotAndRestorePreservesEntriesAcrossHotReload() {
        val original = PlayCertMismatchTracker()
        original.recordMismatch("com.example.cam", listOf("h1", "h2"))
        val snapshot = original.snapshot()

        val restored = PlayCertMismatchTracker()
        restored.restore(snapshot)

        assertTrue(restored.shouldSanitizeDelivery("com.example.cam", "h1"))
        assertTrue(restored.shouldSanitizeDelivery("com.example.cam", "h2"))
    }

    @Test
    fun extractCertHashesHandlesNullAndBlanks() {
        assertNull(extractCertHashes(null))
        assertNull(extractCertHashes("not-an-array"))
        assertEquals(listOf("abc", "def"), extractCertHashes(arrayOf("abc", "", "  ", null, "def")))
    }

    @Test
    fun filterPlayDeliveryQueryParamsStripsOnlyMismatchParamsAndPreservesRepeatedKeys() {
        val entries = listOf(
            "doc" to "com.blackmagicdesign.android.blackmagiccam",
            "ot" to "1",
            "vc" to "26121004",
            "bvc" to "26121003",
            "pf" to "4",
            "pf" to "3",
            "da" to "123",
            "bda" to "122",
            "bf" to "0",
            "fdcf" to "1",
            "fdcf" to "2",
            "dmcf" to "1",
            "shh" to "selfUpdateHash",
            "ch" to "sE3kDwwjvGbt8b17aVQInPZqiZ8",
            "dtok" to "token123",
            "mn" to "modA",
            "mn" to "modB",
        )
        assertTrue(hasPlayDeliveryStripParam(entries.map { it.first }))

        val filtered = filterPlayDeliveryQueryParams(entries)
        assertEquals(
            listOf(
                "doc" to "com.blackmagicdesign.android.blackmagiccam",
                "ot" to "1",
                "vc" to "26121004",
                "da" to "123",
                "fdcf" to "1",
                "fdcf" to "2",
                "dmcf" to "1",
                "shh" to "selfUpdateHash",
                "dtok" to "token123",
                "mn" to "modA",
                "mn" to "modB",
            ),
            filtered,
        )
        assertFalse(hasPlayDeliveryStripParam(filtered.map { it.first }))
    }

    @Test
    fun validatePlayDeliveryUriMethodChecksStaticSignatureStrictly() {
        val valid = FakeDeliveryUriBuilder::class.java.getDeclaredMethod(
            "validBuilder",
            String::class.java,
            FakeDeliveryRequest::class.java,
        )
        val instance = FakeDeliveryUriBuilder::class.java.getDeclaredMethod(
            "instanceMethod",
            String::class.java,
            FakeDeliveryRequest::class.java,
        )
        val wrongReturn = FakeDeliveryUriBuilder::class.java.getDeclaredMethod(
            "wrongReturn",
            String::class.java,
            FakeDeliveryRequest::class.java,
        )
        val wrongParam1 = FakeDeliveryUriBuilder::class.java.getDeclaredMethod(
            "wrongParam1",
            String::class.java,
            String::class.java,
        )
        val primitiveParam1 = FakeDeliveryUriBuilder::class.java.getDeclaredMethod(
            "primitiveParam1",
            String::class.java,
            Int::class.javaPrimitiveType,
        )

        assertTrue(validatePlayDeliveryUriMethod(valid))
        assertFalse(validatePlayDeliveryUriMethod(instance))
        assertFalse(validatePlayDeliveryUriMethod(wrongReturn))
        assertFalse(validatePlayDeliveryUriMethod(wrongParam1))
        assertFalse(validatePlayDeliveryUriMethod(primitiveParam1))
    }
}
