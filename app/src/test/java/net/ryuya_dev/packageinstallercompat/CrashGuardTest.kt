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
                assertEquals(pid >= 3, result.blocked)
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
            assertEquals(second.state.copy(strikes = 0), CrashGuard.readState(file))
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
                blocked, version, host, epoch, currentPid = 4, previousPid = 3,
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
        assertEquals(CrashGuard.State(33, "host", 2, false, 7, 5, 5000), CrashGuard.readState(file))
    }
}
