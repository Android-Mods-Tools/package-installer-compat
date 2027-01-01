package net.ryuya_dev.packageinstallercompat

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSyncTest {
    private val previous = Connection(phase = ConnectionPhase.CONNECTED)
    private val key = Settings.EXPLAIN_INSTALL_ERRORS

    @Test
    fun completedSavePreservesNewerGuardReportAndUnrelatedValues() {
        val hosts = listOf(GuardStatusStore.HOST_SYSTEM_SERVER)
        val latest = previous.copy(saving = true, guardResetEpoch = 45, blockedGuardHosts = hosts)
        assertEquals(latest.copy(saving = false, explainInstallErrors = false),
            latest.finishSave(key, false, SaveResult.SAVED))
        assertEquals(latest.copy(saving = false, saveFailed = true),
            latest.finishSave(key, false, SaveResult.ROLLED_BACK))
    }

    @Test
    fun onlyFullyConnectedSettingsAreEditable() {
        for (phase in ConnectionPhase.entries) {
            assertEquals(phase == ConnectionPhase.CONNECTED, previous.copy(phase = phase).canEdit)
            assertFalse(previous.copy(phase = phase, saving = true).canEdit)
        }
    }

    @Test
    fun failedCommitIsRevertedEvenWhenItAlreadyChangedMemory() {
        val memory = mutableListOf<Boolean>()
        val result = saveMirroredSetting(
            previous, key, false,
            commit = {
                memory.add(it)
                memory.size == 2
            },
            publish = { error("保存失敗時には共有ファイルを更新しない") },
        )
        assertEquals(listOf(false, true), memory)
        assertEquals(SaveResult.ROLLED_BACK, result)
    }

    @Test
    fun bothRollbackResultsAreRequiredForFurtherEdits() {
        for (preferencesRestored in listOf(false, true)) {
            for (fileRestored in listOf(false, true)) {
                val commits = mutableListOf<Boolean>()
                val published = mutableListOf<Int>()
                val result = saveMirroredSetting(
                    previous, key, false,
                    commit = {
                        commits.add(it)
                        commits.size == 1 || preferencesRestored
                    },
                    publish = {
                        published.add(it)
                        if (published.size == 1) throw IOException()
                        fileRestored
                    },
                )
                assertEquals(listOf(false, true), commits)
                assertEquals(listOf(0, RemoteFlags.from(previous)), published)
                val current = previous.finishSave(key, false, result)
                if (preferencesRestored && fileRestored) {
                    assertTrue(current.canEdit)
                    assertTrue(current.saveFailed)
                } else {
                    assertFalse(current.canEdit)
                    assertEquals(ConnectionPhase.SYNC_FAILED, current.phase)
                    assertEquals(0, RemoteFlags.from(current))
                }
            }
        }
    }

    @Test
    fun asynchronousFlagReadsCoalesceExpireAndStopAtRetirement() {
        var time = 0L
        var reads = 0
        var retired = false
        val queue = ArrayDeque<() -> Unit>()
        val cache = RemoteFlagCache(
            now = { time },
            submit = {
                queue.addLast(it)
                true
            },
            read = {
                reads++
                if (reads == 2) throw IOException()
                RemoteFlags.EXPLAIN_ERRORS
            },
            retired = { retired },
        )
        repeat(10) { assertFalse(cache.enabled(RemoteFlags.EXPLAIN_ERRORS)) }
        assertEquals(0, reads)
        assertEquals(1, queue.size)
        queue.removeFirst().invoke()
        time = 249L
        assertTrue(cache.enabled(RemoteFlags.EXPLAIN_ERRORS))
        assertTrue(queue.isEmpty())
        time = 250L
        repeat(10) { assertFalse(cache.enabled(RemoteFlags.EXPLAIN_ERRORS)) }
        assertEquals(1, queue.size)
        queue.removeFirst().invoke()
        assertFalse(cache.enabled(RemoteFlags.EXPLAIN_ERRORS))
        time = 500L
        cache.refreshIfNeeded()
        retired = true
        queue.removeFirst().invoke()
        assertEquals(2, reads)
        assertFalse(cache.enabled(RemoteFlags.EXPLAIN_ERRORS))
        assertTrue(queue.isEmpty())
    }

    @Test
    fun remoteFlagsSupportsPlayStoreSignatureAndLegacyOneByteFormat() {
        val full = Connection(
            phase = ConnectionPhase.CONNECTED,
            allowLowTargetSdk = true,
            explainInstallErrors = true,
            globalSignatureEnabled = true,
            playStoreSignatureUpdateEnabled = true,
            globalDowngradeEnabled = true,
            globalVerificationSkipEnabled = true,
        )
        val bits = RemoteFlags.from(full)
        assertTrue(bits and RemoteFlags.PLAY_STORE_SIGNATURE != 0)
        assertEquals(bits, RemoteFlags.decode(RemoteFlags.encode(bits)))

        // 旧版の 1 バイト形式 (0xA0..0xBF) も互換読み取りでき、未対応ビットはオフになる
        val legacyByte = (0xA0 or RemoteFlags.SIGNATURE or RemoteFlags.EXPLAIN_ERRORS).toByte()
        val legacyDecoded = RemoteFlags.decode(byteArrayOf(legacyByte))
        assertTrue(legacyDecoded and RemoteFlags.SIGNATURE != 0)
        assertTrue(legacyDecoded and RemoteFlags.EXPLAIN_ERRORS != 0)
        assertEquals(0, legacyDecoded and RemoteFlags.PLAY_STORE_SIGNATURE)

        // 途中切断や不正マーカーは安全に MISSING を返す
        assertEquals(RemoteFlags.MISSING, RemoteFlags.decode(byteArrayOf(0xC0.toByte())))
        assertEquals(RemoteFlags.MISSING, RemoteFlags.decode(byteArrayOf(0x00)))
        assertEquals(RemoteFlags.MISSING, RemoteFlags.decode(byteArrayOf()))
    }

    @Test
    fun connectionTracksPlayStoreSignatureSettingAndResetsOnSyncFailure() {
        val updated = previous.withSetting(Settings.PLAY_STORE_SIGNATURE_UPDATE, true)
        assertTrue(updated.setting(Settings.PLAY_STORE_SIGNATURE_UPDATE))
        assertTrue(RemoteFlags.from(updated) and RemoteFlags.PLAY_STORE_SIGNATURE != 0)

        val failed = updated.syncFailed()
        assertFalse(failed.playStoreSignatureUpdateEnabled)
        assertEquals(0, RemoteFlags.from(failed))
    }
}
