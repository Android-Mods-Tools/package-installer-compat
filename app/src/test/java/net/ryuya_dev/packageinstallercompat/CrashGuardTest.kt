package net.ryuya_dev.packageinstallercompat

import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
import android.app.ApplicationExitInfo
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashGuardTest {
    @get:Rule val folder = TemporaryFolder()
    private val file by lazy { File(folder.root, "guard.properties") }

    private fun begin(pid: Int, time: Long = pid * 1000L, epoch: Long = 0L) =
        CrashGuard.beginAttemptDetailed(file, "host", 33, epoch, nowMs = time, pid = pid)

    private fun reconcile(
        attempt: CrashGuard.AttemptResult,
        pid: Int,
        reason: Int?,
        importance: Int = 0,
        timestamp: Long = attempt.previousAttemptAtMs + 500L,
        nowMs: Long = pid * 1000L,
    ) = CrashGuard.reconcilePreviousExit(
        file, "host", 33, currentPid = pid,
        previousPid = attempt.previousPid,
        previousHadPendingStrike = attempt.previousHadPendingStrike,
        exitRecord = reason?.let { CrashGuard.ExitRecord(attempt.previousPid, it, timestamp, importance) },
        nowMs = nowMs,
        attemptAllowed = attempt.allowed,
    )

    @Test
    fun tenShortLivedProcessesNeverBlockForEachBenignReason() {
        val reasons = listOf(
            ApplicationExitInfo.REASON_OTHER,
            ApplicationExitInfo.REASON_FREEZER,
            ApplicationExitInfo.REASON_EXIT_SELF,
            ApplicationExitInfo.REASON_USER_REQUESTED,
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_USER_STOPPED,
            ApplicationExitInfo.REASON_DEPENDENCY_DIED,
            ApplicationExitInfo.REASON_PERMISSION_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_UPDATED,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            ApplicationExitInfo.REASON_ANR,
        )
        for (reason in reasons) {
            val importance = if (reason == ApplicationExitInfo.REASON_ANR) IMPORTANCE_VISIBLE + 1 else 0
            assertTrue(CrashGuard.isBenignExit(reason, importance))
            assertFalse(CrashGuard.isCrashExit(reason, importance))
            assertTrue(begin(1, epoch = reason.toLong()).allowed)
            for (pid in 2..11) {
                val attempt = begin(pid)
                assertTrue(attempt.allowed)
                assertEquals(pid - 1, attempt.previousPid)
                assertTrue(attempt.previousHadPendingStrike)
                val result = reconcile(attempt, pid, reason, importance)
                assertFalse(result.blocked)
                assertEquals(1, result.state.strikes)
                assertEquals(result.state, CrashGuard.readState(file))
            }
        }
    }

    @Test
    fun crashAndMissingHistoryBlockFourthAttemptWithoutDoubleCounting() {
        val reasons = listOf(
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
            null,
        )
        for ((index, reason) in reasons.withIndex()) {
            assertTrue(begin(1, epoch = index + 1L).allowed)
            for (pid in 2..4) {
                val attempt = begin(pid)
                assertEquals(pid <= 3, attempt.allowed)
                val result = reconcile(attempt, pid, reason, IMPORTANCE_VISIBLE)
                assertEquals(minOf(pid, 3), result.state.strikes)
                assertEquals(pid >= 3, result.state.disabled)
                assertEquals(pid >= 4, result.blocked)
                assertEquals(!attempt.allowed, attempt.blocked)
                assertFalse(result.unblocked)
            }
        }
    }

    @Test
    fun benignThirdExitRestoresBlockedAttemptOnce() {
        begin(1)
        reconcile(begin(2), 2, ApplicationExitInfo.REASON_CRASH)
        val third = reconcile(begin(3), 3, ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertTrue(third.state.disabled)
        val fourth = begin(4)
        assertFalse(fourth.allowed)
        assertEquals(third.state, fourth.state)
        val restored = reconcile(fourth, 4, ApplicationExitInfo.REASON_OTHER)
        assertTrue(restored.unblocked)
        assertFalse(restored.blocked)
        assertEquals(2, restored.state.strikes)
        assertFalse(reconcile(fourth, 4, ApplicationExitInfo.REASON_OTHER).changed)
        val retry = begin(4)
        assertTrue(retry.allowed)
        assertEquals(3, retry.state.strikes)
        assertEquals(4, retry.state.lastPid)
    }

    @Test
    fun benignSecondExitClearsProvisionalBlockAndKeepsCurrentAttempt() {
        begin(1)
        begin(2)
        val third = begin(3)
        assertTrue(third.allowed)
        assertTrue(third.state.disabled)
        val result = reconcile(third, 3, ApplicationExitInfo.REASON_FREEZER)
        assertFalse(result.blocked)
        assertEquals(2, result.state.strikes)
        assertEquals(3, result.state.lastPid)
        assertEquals(result.state, begin(3).state)
    }

    @Test
    fun strikeWindowExpiresTenMinutesAfterTheFirstAttempt() {
        val first = begin(1, time = 1_000L)
        assertEquals(1_000L, first.state.windowStartAtMs)
        val second = begin(2, time = 400_000L)
        assertEquals(2, second.state.strikes)
        assertEquals(400_000L, second.state.lastAttemptAtMs)
        assertEquals(1_000L, CrashGuard.readState(file).windowStartAtMs)

        val third = begin(3, time = 602_000L)
        assertTrue(third.allowed)
        assertFalse(third.previousHadPendingStrike)
        assertEquals(1, third.state.strikes)
        assertEquals(602_000L, third.state.windowStartAtMs)
        assertEquals(third.state, CrashGuard.readState(file))
    }

    @Test
    fun expiredOrReversedClockClearsOnlyPendingStrikes() {
        assertEquals(600_000L, CrashGuard.STRIKE_WINDOW_MS)
        val first = begin(1, epoch = 42)
        assertEquals(first.state, begin(1, time = 800_000).state)
        val boundary = begin(2, time = 601_000)
        assertTrue(boundary.previousHadPendingStrike)
        assertEquals(2, boundary.state.strikes)
        reconcile(boundary, 2, ApplicationExitInfo.REASON_CRASH)
        val expired = begin(3, time = 1_201_001)
        assertFalse(expired.previousHadPendingStrike)
        assertEquals(1, expired.state.strikes)
        assertEquals(42L, expired.state.resetEpoch)
        assertEquals(1500L, expired.state.lastExitTimestamp)
        val reversed = begin(4, time = 1_201_000)
        assertFalse(reversed.previousHadPendingStrike)
        assertEquals(1, reversed.state.strikes)
        begin(5, time = 1_202_000)
        val third = begin(6, time = 1_203_000)
        val blocked = begin(7, time = 2_000_000)
        assertFalse(blocked.allowed)
        assertEquals(third.state, blocked.state)
        val reset = begin(8, time = 2_001_000, epoch = 43)
        assertTrue(reset.allowed)
        assertFalse(reset.previousHadPendingStrike)
        assertEquals(0, reset.previousPid)
    }

    @Test
    fun healthyPreservesHistoryAndActualCrashIsCountedOnlyOnceWithinWindow() {
        for (reason in listOf(
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
        )) {
            begin(1, epoch = reason.toLong())
            val second = reconcile(begin(2), 2, ApplicationExitInfo.REASON_OTHER)
            CrashGuard.markHealthy(file, "host", 33)
            assertEquals(second.state.copy(strikes = 0, windowStartAtMs = 0L), CrashGuard.readState(file))
            val third = begin(3)
            assertFalse(third.previousHadPendingStrike)
            val result = reconcile(third, 3, reason, nowMs = 602_500)
            assertEquals(2, result.state.strikes)
            assertEquals(2500L, result.state.lastExitTimestamp)
            assertFalse(reconcile(third, 3, reason).changed)
            assertFalse(reconcile(third, 3, reason, timestamp = 2200).changed)
        }
    }

    @Test
    fun healthyExitAndOutOfWindowCrashesOnlyAdvanceTimestamp() {
        for ((index, now) in listOf(100L, 601_501L, 2000L).withIndex()) {
            begin(1, epoch = index + 1L)
            CrashGuard.markHealthy(file, "host", 33)
            val reason = if (index == 2) ApplicationExitInfo.REASON_OTHER else ApplicationExitInfo.REASON_CRASH
            val result = reconcile(begin(2), 2, reason, nowMs = now)
            assertEquals(1, result.state.strikes)
            assertEquals(1500L, result.state.lastExitTimestamp)
        }
    }

    @Test
    fun unknownReasonsDoNotCancelStrikesAndMissingAnrImportanceIsStrict() {
        for (importance in listOf(null, -1, 0, 100, IMPORTANCE_VISIBLE)) {
            assertTrue(CrashGuard.isCrashExit(ApplicationExitInfo.REASON_ANR, importance))
            assertFalse(CrashGuard.isBenignExit(ApplicationExitInfo.REASON_ANR, importance))
        }
        for (reason in listOf(
            ApplicationExitInfo.REASON_UNKNOWN,
            ApplicationExitInfo.REASON_SIGNALED,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
            null,
        )) {
            assertFalse(CrashGuard.isBenignExit(reason))
            assertFalse(CrashGuard.isCrashExit(reason))
            begin(1, epoch = (reason ?: 100) + 1L)
            val attempt = begin(2)
            val result = reconcile(attempt, 2, reason)
            assertEquals(attempt.state.strikes, result.state.strikes)
            assertEquals(if (reason == null) 0L else 1500L, result.state.lastExitTimestamp)
        }
    }

    @Test
    fun resetPrecedesHistoryAndUnrelatedPidIsIgnored() {
        val blocked = CrashGuard.State(33, "host", 3, true, 10, 3, 3000, 2500)
        fun evaluate(version: Int = 33, host: String = "host", epoch: Long = 10L) =
            CrashGuard.evaluateReconcileExit(
                blocked, version, host, epoch, currentPid = 4, previousPid = 3, attemptAllowed = false,
                previousHadPendingStrike = true,
                exitRecord = CrashGuard.ExitRecord(2, ApplicationExitInfo.REASON_OTHER, 3500),
            )
        assertFalse(evaluate().changed)
        assertEquals(blocked, evaluate().state)
        for (result in listOf(evaluate(34), evaluate(host = "updated"), evaluate(epoch = 11))) {
            assertTrue(result.unblocked)
            assertFalse(result.blocked)
            assertEquals(0, result.state.strikes)
            assertEquals(2500L, result.state.lastExitTimestamp)
        }
    }

    @Test
    fun legacyPropertiesDefaultToEmptyHistoryAndUpgradeOnWrite() {
        file.writeText("moduleVersion=33\nhostSignature=host\nstrikes=1\ndisabled=false\nresetEpoch=7\n")
        assertEquals(CrashGuard.State(33, "host", 1, false, 7), CrashGuard.readState(file))
        val next = begin(5)
        assertEquals(0, next.previousPid)
        assertEquals(0L, next.previousAttemptAtMs)
        assertEquals(
            CrashGuard.State(33, "host", 2, false, 7, 5, 5000, windowStartAtMs = 5000),
            CrashGuard.readState(file),
        )
    }

    @Test
    fun legacyWindowStartsAtLastAttemptAndSurvivesTheNextWrite() {
        file.writeText("moduleVersion=33\nhostSignature=host\nstrikes=1\nlastAttemptAtMs=1000\n")
        assertEquals(1_000L, CrashGuard.readState(file).windowStartAtMs)
        assertEquals(2, begin(2, time = 400_000L).state.strikes)
        assertEquals(1_000L, CrashGuard.readState(file).windowStartAtMs)
        assertEquals(1, begin(3, time = 602_000L).state.strikes)
    }

    @Test
    fun persistenceIsRequiredForBothStartingAndReportingHealth() {
        val parentFile = folder.newFile("not-a-directory")
        for (bad in listOf(null, File(parentFile, "state"), folder.newFolder("state-directory"))) {
            val attempt = CrashGuard.beginAttemptDetailed(bad, "host", 33, pid = 7)
            assertFalse(attempt.persisted)
            assertFalse(attempt.allowed)
            assertTrue(attempt.blocked)
            assertFalse(CrashGuard.markHealthy(bad, "host", 33))
        }
        // ロックと読み込みの後、保存先にディレクトリを返して置換だけを失敗させる。
        val directory = folder.newFolder("rename-fails")
        val failingDestination = object : File(folder.root, "write-fails") {
            override fun getAbsoluteFile(): File = directory
        }
        val attempt = CrashGuard.beginAttemptDetailed(failingDestination, "host", 33, pid = 7)
        assertFalse(attempt.persisted)
        assertFalse(attempt.allowed)
        assertFalse(CrashGuard.writeState(directory, CrashGuard.State()))
        assertTrue(folder.root.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
        assertTrue(begin(1, epoch = 5).persisted)
        assertFalse(CrashGuard.markHealthy(file, "host", 33, resetEpoch = 4))
        assertFalse(CrashGuard.markHealthy(file, "host", 32))
        assertEquals(1, CrashGuard.readCurrentStrikes(file))
        assertTrue(CrashGuard.markHealthy(file, "host", 33, resetEpoch = 5))
        assertEquals(0, CrashGuard.readCurrentStrikes(file))
    }

    @Test
    fun reusedPidRequiresStartTimeAndAnAttemptInThisProcess() {
        fun attempt(start: Long) = CrashGuard.beginAttemptDetailed(
            file, "host", 33, pid = 123, nowMs = 1000L + start, processStartMs = start,
        )
        // 再起動前のファイルに同じ PID と経過時間があっても、今回の試行を計上する。
        assertTrue(CrashGuard.writeState(file, CrashGuard.State(
            moduleVersion = 33, hostSignature = "host", strikes = 1, lastPid = 123,
            lastAttemptAtMs = 990L, lastProcessStartMs = 10L,
        )))
        assertEquals(2, attempt(10).state.strikes)
        assertTrue(attempt(10).sameProcess)
        val third = attempt(20)
        assertFalse(third.sameProcess)
        assertEquals(3, third.state.strikes)
        assertTrue(third.state.disabled)
        assertFalse(third.blocked)
        assertFalse(attempt(20).blocked)
        assertTrue(attempt(30).blocked)
    }

    @Test
    fun hotReloadReusesAnAllowedProcessWithoutALocalAttemptEvenOnTheThirdStrike() {
        for (strikes in listOf(1, CrashGuard.MAX_STRIKES)) {
            // 別のクラスローダーには保存済みの状態だけが引き継がれる。
            val saved = CrashGuard.State(
                33, "host", strikes, disabled = strikes == CrashGuard.MAX_STRIKES, lastPid = 123,
                lastAttemptAtMs = 2_000L, lastProcessStartMs = 10L, windowStartAtMs = 1_000L,
            )
            val guard = folder.newFile("allowed-$strikes")
            assertTrue(CrashGuard.writeState(guard, saved))
            val reload = CrashGuard.beginAttemptDetailed(
                guard, "host", 33, nowMs = 3_000L, pid = 123, processStartMs = 10L, isHotReload = true,
            )
            assertTrue(reload.allowed)
            assertTrue(reload.sameProcess)
            assertEquals(saved, reload.state)
            assertEquals(saved, CrashGuard.readState(guard))

            // 直前の許可と PID・開始時刻が同じでも、更新後は新しい世代の初回試行になる。
            val upgraded = CrashGuard.beginAttemptDetailed(
                guard, "host", 34, nowMs = 4_000L, pid = 123, processStartMs = 10L, isHotReload = true,
            )
            assertTrue(upgraded.allowed)
            assertFalse(upgraded.sameProcess)
            assertEquals(1, upgraded.state.strikes)
            assertEquals(4_000L, upgraded.state.windowStartAtMs)
        }
    }

    @Test
    fun hotReloadWithoutKnownStartTimeCannotReuseAPersistedAttempt() {
        val saved = CrashGuard.State(33, "host", 1, lastPid = 123, lastAttemptAtMs = 1_000L)
        assertTrue(CrashGuard.writeState(file, saved))
        val reload = CrashGuard.beginAttemptDetailed(
            file, "host", 33, nowMs = 2_000L, pid = 123, processStartMs = 0L, isHotReload = true,
        )
        assertFalse(reload.sameProcess)
        assertEquals(2, reload.state.strikes)
    }

    @Test
    fun blockedProcessStaysBlockedOnHotReloadUntilTheGenerationChanges() {
        fun attempt(
            pid: Int, version: Int = 33, host: String = "host", epoch: Long = 7L, hotReload: Boolean = false,
        ) = CrashGuard.beginAttemptDetailed(
            file, host, version, epoch, nowMs = pid * 1_000L, pid = pid,
            processStartMs = pid * 10L, isHotReload = hotReload,
        )
        attempt(1)
        attempt(2)
        val third = attempt(3)
        assertTrue(third.allowed)
        assertTrue(third.state.disabled)
        for (hotReload in listOf(false, true)) {
            val blocked = attempt(4, hotReload = hotReload)
            assertTrue(blocked.persisted)
            assertTrue(blocked.blocked)
            assertFalse(blocked.sameProcess)
            assertEquals(3, blocked.state.lastPid)
            assertEquals(30L, blocked.state.lastProcessStartMs)
            assertEquals(third.state, CrashGuard.readState(file))
        }

        // 同じプロセスで各世代の変更を独立に検証する。
        for ((version, host, epoch) in listOf(
            Triple(34, "host", 7L), Triple(33, "updated", 7L), Triple(33, "host", 8L),
        )) {
            assertTrue(CrashGuard.writeState(file, third.state))
            val reset = attempt(4, version, host, epoch, hotReload = true)
            assertTrue(reset.allowed)
            assertFalse(reset.sameProcess)
            assertEquals(0, reset.previousPid)
            assertEquals(1, reset.state.strikes)
            assertEquals(4_000L, reset.state.windowStartAtMs)
            assertEquals(4, reset.state.lastPid)
            assertEquals(40L, reset.state.lastProcessStartMs)
        }
    }

    @Test
    fun missingRemoteEpochUsesThePersistedEpochForTheBlockedReport() {
        begin(1, epoch = 100L)
        begin(2)
        begin(3)
        val blocked = CrashGuard.beginAttemptDetailed(file, "host", 33, resetEpoch = null, pid = 4)
        assertTrue(blocked.blocked)
        val host = GuardStatusStore.HOST_SYSTEM_SERVER
        val entry = GuardStatusStore.Entry(host, host, blocked.blocked, 3, 33, blocked.state.resetEpoch, 2000L)
        assertEquals(listOf(host), GuardStatusStore.filterActiveBlockedHosts(listOf(entry), 33, 100L))
    }
}
