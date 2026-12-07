package net.ryuya_dev.packageinstallercompat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CrashGuard および DexFeatureCache の永続化・バージョンリセット動作を検証する単体テスト。 */
class CrashGuardAndDexFeatureCacheTest {
    @Test
    fun crashGuardBlocksAfterThreeStrikesAndResetsOnVersionOrHostChange() {
        var state = CrashGuard.State()
        repeat(CrashGuard.MAX_STRIKES) {
            val (allowed, next) = CrashGuard.evaluateBegin(state, moduleVersion = 27, hostSignature = "fp1|100|1")
            assertTrue(allowed)
            state = next
        }
        val (blocked, blockedState) = CrashGuard.evaluateBegin(state, moduleVersion = 27, hostSignature = "fp1|100|1")
        assertFalse(blocked)
        assertTrue(blockedState.disabled)

        val (afterModuleBump, upgraded) = CrashGuard.evaluateBegin(
            blockedState,
            moduleVersion = 28,
            hostSignature = "fp1|100|1",
        )
        assertTrue(afterModuleBump)
        assertEquals(1, upgraded.strikes)
        assertFalse(upgraded.disabled)

        val (afterHostUpdate, hostUpdated) = CrashGuard.evaluateBegin(
            blockedState,
            moduleVersion = 27,
            hostSignature = "fp1|200|2",
        )
        assertTrue(afterHostUpdate)
        assertEquals(1, hostUpdated.strikes)

        val (afterEpochReset, epochReset) = CrashGuard.evaluateBegin(
            blockedState,
            moduleVersion = 27,
            hostSignature = "fp1|100|1",
            resetEpoch = 1796650000000L,
        )
        assertTrue(afterEpochReset)
        assertEquals(1, epochReset.strikes)
        assertEquals(1796650000000L, epochReset.resetEpoch)
        assertFalse(epochReset.disabled)
    }

    @Test
    fun dexFeatureCacheEncodesAndValidatesSystemFeatureSignature() {
        val encoded = DexFeatureCache.encode(
            ready = true,
            bindings = mapOf(
                "class" to "com.android.server.pm.InstallPackageHelper",
                "method" to "preparePackage",
            ),
        )
        val decoded = DexFeatureCache.decode(encoded)
        assertNotNull(decoded)
        assertTrue(decoded!!.ready)
        assertEquals("preparePackage", decoded.bindings["method"])

        val expectedSig = DexFeatureCache.buildSystemSignature(
            jarLength = 50000L,
            jarLastModified = 123456L,
            fingerprint = "fp1",
            moduleVersion = 27,
        )
        val hit = DexFeatureCache.readSystemFeatureFromValues(expectedSig, expectedSig, encoded)
        assertEquals("preparePackage", hit["method"])

        val miss = DexFeatureCache.readSystemFeatureFromValues("stale", expectedSig, encoded)
        assertTrue(miss.isEmpty())
    }
}
