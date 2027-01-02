package net.ryuya_dev.packageinstallercompat

import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.PendingOldHooks
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Proxy
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HookEntryLifecycleTest {
    @get:Rule val folder = TemporaryFolder()

    private val installers = listOf("com.google.android.packageinstaller", "com.android.packageinstaller")
    private val galaxyStore = "com.sec.android.app.samsungapps"
    private val playStore = "com.android.vending"

    private fun resolve(
        packageName: String,
        processName: String? = packageName,
        isFirstPackage: Boolean = true,
        isolated: Boolean = false,
        systemServerProcess: Boolean = false,
        playStoreAlreadyAttached: Boolean = false,
    ) = resolvePackageReadyTarget(
        systemServerProcess = systemServerProcess,
        packageName = packageName,
        processName = processName,
        isFirstPackage = isFirstPackage,
        isolated = isolated,
        playStoreAlreadyAttached = playStoreAlreadyAttached,
    )

    @Test
    fun rejectsIsolatedAndSystemProcessesForEveryHost() {
        for (host in installers + galaxyStore + playStore) {
            assertNull(host, resolve(host, isolated = true))
            assertNull(host, resolve(host, systemServerProcess = true))
            assertNull(host, resolve(host, "system"))
            assertNull(host, resolve(host, "system_server"))
        }
        assertNull(resolve("com.example.unrelated"))
    }

    @Test
    fun ownProcessRequiresAnExactNameOrColonSeparator() {
        for (host in listOf(galaxyStore, playStore)) {
            assertTrue(isOwnPackageProcess(host, host))
            assertTrue(isOwnPackageProcess(host, "$host:background"))
            assertFalse(isOwnPackageProcess(host, "$host.evil"))
            assertFalse(isOwnPackageProcess(host, "$host.evil:background"))
            assertFalse(isOwnPackageProcess(host, null))
        }
    }

    @Test
    fun playStoreAcceptsAnotherLoaderOnlyInItsOwnProcesses() {
        for (first in listOf(true, false)) {
            for (process in listOf(playStore, "$playStore:background")) {
                assertEquals(PackageReadyTarget.PLAY_STORE, resolve(playStore, process, first))
                assertNull(resolve(playStore, process, first, playStoreAlreadyAttached = true))
            }
            for (process in installers + listOf(galaxyStore, "$playStore.evil", null)) {
                assertNull(process, resolve(playStore, process, first))
            }
        }
    }

    @Test
    fun galaxyStoreRequiresItsOwnProcessAndFirstPackage() {
        for (process in listOf(galaxyStore, "$galaxyStore:background")) {
            assertEquals(PackageReadyTarget.GALAXY_STORE, resolve(galaxyStore, process))
            assertNull(resolve(galaxyStore, process, isFirstPackage = false))
        }
        for (process in installers + listOf(playStore, "$galaxyStore.evil", null)) {
            assertNull(process, resolve(galaxyStore, process))
        }
    }

    @Test
    fun bothInstallersRequireTheirOwnMainProcessAndFirstPackage() {
        for (installer in installers) {
            assertEquals(PackageReadyTarget.INSTALLER, resolve(installer))
            assertNull(resolve(installer, isFirstPackage = false))
            assertNull(resolve(installer, "$installer:sub"))
            assertNull(resolve(installer, installers.first { it != installer }))
            assertNull(resolve(installer, null))
        }
    }

    /** タスクを明示的に進め、各ハンドルの解除回数と完了通知の順序を記録する。 */
    private class Reload(failingIndex: Int? = null) {
        val errors = mutableListOf<Throwable>()
        val pending = PendingOldHooks { errors.add(it) }
        private val unhooks = MutableList(3) { 0 }
        private val handles = unhooks.indices.map { index ->
            hookHandle {
                unhooks[index]++
                if (index == failingIndex) error("解除失敗")
            }
        }
        private val finalizations = mutableListOf<List<Int>>()
        private val tasks = ArrayDeque<Runnable>()
        val executor = Executor { tasks.addLast(it) }

        fun start(register: (() -> Unit) -> RegistrationOutcome) {
            completeHotReload(
                pendingOldHooks = pending,
                oldHandles = handles,
                onFinalized = { finalizations.add(unhooks.toList()) },
                register = register,
            )
        }

        fun startAsync(task: () -> Unit) {
            start { complete ->
                val outcome = runAsyncRegistration(executor, complete, { throw it }, task = task)
                assertEquals(RegistrationOutcome.ASYNC_PENDING, outcome)
                outcome
            }
            assertPending()
        }

        fun runNext() = tasks.removeFirst().run()

        fun assertPending() {
            assertEquals(listOf(0, 0, 0), unhooks)
            assertTrue(finalizations.isEmpty())
        }

        fun assertFinalizedOnce() {
            assertEquals(listOf(1, 1, 1), unhooks)
            assertEquals(listOf(listOf(1, 1, 1)), finalizations)
            assertEquals(0, pending.unhookAll())
        }
    }

    @Test
    fun synchronousSuccessReleasesOldHooksAfterRegistration() {
        val reload = Reload()
        reload.start {
            reload.assertPending()
            RegistrationOutcome.COMPLETED
        }
        reload.assertFinalizedOnce()
    }

    @Test
    fun missingLoaderOrTargetAndNegativeCacheFinishWithoutNewHooks() {
        val reload = Reload()
        // ローダーなし、対象なし、負キャッシュはいずれも登録前にこの結果で戻る。
        reload.start { return@start RegistrationOutcome.COMPLETED }
        reload.assertFinalizedOnce()
    }

    @Test
    fun crashGuardBlockDoesNotWaitForAttachOrRetry() {
        val reload = Reload()
        var retried = false
        reload.start {
            reload.executor.execute { retried = true }
            RegistrationOutcome.COMPLETED
        }
        assertFalse(retried)
        reload.assertFinalizedOnce()
        reload.runNext()
        assertTrue(retried)
        reload.assertFinalizedOnce()
    }

    @Test
    fun synchronousExceptionIsRethrownAfterReleasingAllHooks() {
        val reload = Reload()
        val failure = IllegalStateException("登録失敗")
        val thrown = assertThrows(IllegalStateException::class.java) {
            reload.start { throw failure }
        }
        assertSame(failure, thrown)
        reload.assertFinalizedOnce()
    }

    @Test
    fun synchronousHookDoesNotWaitForSupplementaryInstallerScan() {
        val reload = Reload()
        reload.start {
            val outcome = runAsyncRegistration(reload.executor, onComplete = null, onSubmitFailure = { throw it }) {
                reload.assertFinalizedOnce()
            }
            assertEquals(RegistrationOutcome.ASYNC_PENDING, outcome)
            RegistrationOutcome.COMPLETED
        }
        reload.assertFinalizedOnce()
        reload.runNext()
        reload.assertFinalizedOnce()
    }

    @Test
    fun asyncSuccessReleasesOldHooksOnlyAfterTheTaskFinishes() {
        val reload = Reload()
        var installed = false
        reload.startAsync {
            installed = true
            reload.assertPending()
        }
        assertFalse(installed)
        reload.runNext()
        assertTrue(installed)
        reload.assertFinalizedOnce()
    }

    @Test
    fun missingSymbolOrStaleGenerationStillFinalizesOnEarlyReturn() {
        val reload = Reload()
        reload.startAsync { return@startAsync }
        reload.runNext()
        reload.assertFinalizedOnce()
    }

    @Test
    fun handledAsyncRegistrationFailureStillFinalizes() {
        val reload = Reload()
        reload.startAsync {
            val installed = runCatching { error("登録失敗") }.getOrDefault(false)
            assertFalse(installed)
            reload.assertPending()
        }
        reload.runNext()
        reload.assertFinalizedOnce()
    }

    @Test
    fun asyncExceptionIsIsolatedAndStillFinalizes() {
        val reload = Reload()
        reload.startAsync { error("解析失敗") }
        reload.runNext()
        reload.assertFinalizedOnce()
    }

    @Test
    fun realWorkerSurvivesTaskAndCompletionFailures() {
        val errors = mutableListOf<String>()
        val uncaught = mutableListOf<Throwable>()
        val threads = mutableListOf<Thread>()
        val executor = ThreadPoolExecutor(1, 1, 1L, TimeUnit.SECONDS, LinkedBlockingQueue()) { runnable ->
            Thread(runnable).apply { setUncaughtExceptionHandler { _, error -> uncaught.add(error) } }
        }
        try {
            val outcome = runAsyncRegistration(
                executor,
                onComplete = { error("完了") },
                onSubmitFailure = { errors.add("投入") },
                onExecutionFailure = { errors.add(it.message!!) },
                onCompletionFailure = { errors.add(it.message!!) },
            ) {
                threads.add(Thread.currentThread())
                throw UnsatisfiedLinkError("解析")
            }
            assertEquals(RegistrationOutcome.ASYNC_PENDING, outcome)
            executor.execute { threads.add(Thread.currentThread()) }
            executor.shutdown()
            assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS))
            assertTrue(uncaught.isEmpty())
            assertSame(threads[0], threads[1])
            assertEquals(listOf("解析", "完了"), errors)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun fatalVmFailuresRemainFatalAfterCompletion() {
        val executor = Executor { it.run() }
        var completed = false
        assertThrows(OutOfMemoryError::class.java) {
            runAsyncRegistration(executor, { completed = true }, {}) { throw OutOfMemoryError() }
        }
        assertTrue(completed)
    }

    private class ReloadHost(val entry: HookEntry) {
        val loader = checkNotNull(javaClass.classLoader)
        val workers = field("workers").get(entry) as RegistrationWorkers
        val gate = field("hotReloadGate").get(entry) as HotReloadGate
        var saved: Any? = null

        constructor() : this(HookEntry()) {
            field("registrationLoader").set(entry, loader)
        }

        private fun field(name: String) = HookEntry::class.java.getDeclaredField(name).apply { isAccessible = true }

        fun retire(): Boolean {
            saved = null
            val param = Proxy.newProxyInstance(loader, arrayOf(HotReloadingParam::class.java)) { _, method, args ->
                check(method.name == "setSavedInstanceState")
                saved = args[0]
                null
            } as HotReloadingParam
            return entry.onHotReloading(param)
        }
    }

    @Test
    fun blockedSystemServerSavesItsLoaderForTheNextHotReload() {
        val file = folder.newFile("system_server.properties")
        val blocked = CrashGuard.State(
            moduleVersion = BuildConfig.VERSION_CODE,
            hostSignature = CrashGuard.hostSignatureForSystemServer(),
            strikes = CrashGuard.MAX_STRIKES,
            disabled = true,
            lastPid = 3,
            lastProcessStartMs = 30L,
            lastAttemptAtMs = 3_000L,
            windowStartAtMs = 1_000L,
        )
        assertTrue(CrashGuard.writeState(file, blocked))
        // ローダーを事前に設定せず、実際の起動コールバックからブロック経路に入る。
        val host = ReloadHost(HookEntry(file) { 4 })
        try {
            host.entry.onSystemServerStarting { host.loader }
            assertEquals(blocked, CrashGuard.readState(file))
            assertTrue(host.retire())
            assertSame(host.loader, (host.saved as List<*>).first())
            assertTrue(host.workers.terminated)
        } finally {
            host.gate.tryRetire {}
        }
    }

    @Test
    fun staleCancellationCannotRemoveAReplacementHealthCheck() {
        val host = ReloadHost()
        val workers = host.workers
        val key = "healthy:system_server"
        val release = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val calls = mutableListOf<String>()
        try {
            // 単一の予約ワーカーを止めておき、差し替えと取り消しを先に完了させる。
            workers.schedule(0L) { release.await() }
            val old = checkNotNull(workers.scheduleCancellable(0L, key) { calls.add("old") })
            checkNotNull(workers.scheduleCancellable(0L, key) { calls.add("new") })
            old.cancel()
            val cancelled = checkNotNull(workers.scheduleCancellable(0L, "other") { calls.add("cancelled") })
            cancelled.cancel()
            workers.schedule(0L) { completed.countDown() }
            release.countDown()
            assertTrue(completed.await(3, TimeUnit.SECONDS))
            assertEquals(listOf("new"), calls)
            assertTrue(host.retire())
            assertNull(workers.scheduleCancellable(0L, key) { calls.add("retired") })
        } finally {
            release.countDown()
            host.retire()
        }
    }

    @Test
    fun hotReloadStopsBothWorkersAndRejectsAllFurtherSubmissions() {
        val host = ReloadHost()
        val workers = host.workers
        val started = CountDownLatch(2)
        val stop = CountDownLatch(1)
        val pending = CountDownLatch(1)
        val running: () -> Unit = {
            started.countDown()
            try { stop.await() } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        try {
            workers.schedule(0, task = running)
            workers.execute(running)
            assertTrue(started.await(3, TimeUnit.SECONDS))
            workers.schedule(60_000L) { pending.countDown() }
            workers.execute { pending.countDown() }
            assertTrue(host.retire())
            assertTrue(workers.terminated)
            assertSame(host.loader, (host.saved as List<*>).first())
            assertEquals(1L, pending.count)
            assertFalse(workers.schedule(0L) { pending.countDown() })
            assertThrows(RejectedExecutionException::class.java) { workers.execute {} }
        } finally {
            stop.countDown()
            host.retire()
        }
    }

    @Test
    fun timeoutRefusesReloadUntilUninterruptibleWorkerActuallyExits() {
        val host = ReloadHost()
        val gate = host.gate
        val workers = host.workers
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        var published = false
        workers.execute {
            started.countDown()
            while (release.count != 0L) {
                try { release.await() } catch (_: InterruptedException) { continue }
            }
            gate.runOrBypass({}, { published = true })
            finished.countDown()
        }
        try {
            assertTrue(started.await(3, TimeUnit.SECONDS))
            assertFalse(host.retire())
            assertFalse(gate.isFullyRetired)
            assertFalse(workers.schedule(0) { published = true })
        } finally {
            release.countDown()
        }
        assertTrue(finished.await(3, TimeUnit.SECONDS))
        assertTrue(host.retire())
        assertSame(host.loader, (host.saved as List<*>).first())
        assertTrue(workers.terminated)
        assertFalse(published)
    }

    @Test
    fun rejectedSubmissionReportsFailureAndReleasesSynchronously() {
        val reload = Reload()
        val rejection = RejectedExecutionException()
        val errors = mutableListOf<Throwable>()
        reload.start { complete ->
            val outcome = runAsyncRegistration(Executor { throw rejection }, complete, { errors.add(it) }) {
                error("投入を拒否したタスクが実行された")
            }
            assertEquals(RegistrationOutcome.COMPLETED, outcome)
            reload.assertPending()
            outcome
        }
        assertSame(rejection, errors.single())
        reload.assertFinalizedOnce()
    }

    @Test
    fun unhookFailureDoesNotPreventLaterReleasesOrFinalization() {
        val reload = Reload(failingIndex = 1)
        reload.start { RegistrationOutcome.COMPLETED }
        assertEquals("解除失敗", reload.errors.single().message)
        reload.assertFinalizedOnce()
    }

    @Test
    fun repeatedAsyncCompletionReleasesAndNotifiesOnlyOnce() {
        val reload = Reload()
        lateinit var complete: () -> Unit
        reload.start {
            complete = it
            RegistrationOutcome.ASYNC_PENDING
        }
        reload.assertPending()
        repeat(3) { complete() }
        reload.assertFinalizedOnce()
    }

    @Test
    fun completionBeforeRegistrationReturnsDoesNotDoubleFinalizeOnException() {
        val reload = Reload()
        val failure = IllegalStateException("完了通知後の例外")
        val thrown = assertThrows(IllegalStateException::class.java) {
            reload.start { complete ->
                complete()
                throw failure
            }
        }
        assertSame(failure, thrown)
        reload.assertFinalizedOnce()
    }

    @Test
    fun retirementReleasesPendingHooksAndBypassesRetiredCallbacks() {
        val reload = Reload()
        val gate = HotReloadGate()
        gate.track()
        gate.addRetireAction { reload.pending.unhookAll() }
        val chain = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(XposedInterface.Chain::class.java)) {
            _, method, _ ->
            check(method.name == "proceed")
            "original"
        } as XposedInterface.Chain
        reload.startAsync { return@startAsync }
        assertEquals("active", gate.invoke(chain) {
            assertFalse(gate.tryRetire { error("実行中に保存された") })
            "active"
        })
        assertThrows(IllegalStateException::class.java) { gate.tryRetire { error("保存失敗") } }
        reload.assertPending()
        assertTrue(gate.tryRetire {})
        assertEquals(0, reload.pending.unhookAll())
        assertEquals("original", gate.invoke(chain) { error("停止後に実行された") })
        reload.runNext()
        reload.assertFinalizedOnce()
    }

    @Test
    fun synchronousFailureRollsBackPartialRegistrationInReverseAndReleasesOldHooks() {
        val reload = Reload()
        val order = mutableListOf<Int>()
        reload.start {
            val transaction = HookTransaction()
            transaction.addHook(hookHandle { order.add(1) })
            transaction.addHook(hookHandle { order.add(2) })
            transaction.rollback()
            assertEquals(listOf(2, 1), order)
            reload.assertPending()
            RegistrationOutcome.COMPLETED
        }
        reload.assertFinalizedOnce()
    }

    @Test
    fun committedRegistrationIsNotRolledBack() {
        val transaction = HookTransaction()
        var released = false
        val handle = transaction.addHook(hookHandle { released = true })
        assertSame(handle, transaction.commit().single())
        transaction.rollback()
        assertFalse(released)
    }
}

private fun hookHandle(onUnhook: () -> Unit): XposedInterface.HookHandle {
    val type = XposedInterface.HookHandle::class.java
    return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
        check(method.name == "unhook")
        onUnhook()
        null
    } as XposedInterface.HookHandle
}
