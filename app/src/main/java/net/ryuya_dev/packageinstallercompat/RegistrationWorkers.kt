package net.ryuya_dev.packageinstallercompat

import dev.ryuya.xposedkit.CancelHandle
import dev.ryuya.xposedkit.HotReloadGate
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** 一世代の予約処理と解析処理を所有する。退避を始めた世代は再利用しない。 */
internal class RegistrationWorkers(private val gate: HotReloadGate) : Executor {
    private val scheduler = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "PicCompat-Guard").apply { isDaemon = true }
    }.apply {
        removeOnCancelPolicy = true
        setKeepAliveTime(30, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    }
    private val dexWorker = ThreadPoolExecutor(
        1, 1, 20, TimeUnit.SECONDS, LinkedBlockingQueue(),
    ) { task -> Thread(task, "PicCompat-Dex").apply { isDaemon = true } }
        .apply { allowCoreThreadTimeOut(true) }

    private val scheduled = mutableMapOf<Any, ScheduledFuture<*>>()
    val terminated get() = scheduler.isTerminated && dexWorker.isTerminated

    init {
        gate.addRetireAction { requestStop() }
        gate.addRequiredRetireAction { awaitStopped() }
    }

    override fun execute(command: Runnable) = synchronized(scheduled) {
        if (gate.isRetired) throw RejectedExecutionException()
        dexWorker.execute(command)
    }

    /** 同名の予約は置き換え、個別の状態通知はそれぞれ追跡する。 */
    fun schedule(delayMs: Long, key: Any = Any(), task: () -> Unit): Boolean =
        scheduleCancellable(delayMs, key, task) != null

    /** 取り消しが遅れても、同じキーで後から予約した処理は残す。 */
    fun scheduleCancellable(delayMs: Long, key: Any, task: () -> Unit): CancelHandle? = synchronized(scheduled) {
        if (gate.isRetired) return null
        scheduled.remove(key)?.cancel(false)
        lateinit var future: ScheduledFuture<*>
        future = scheduler.schedule({
            val current = synchronized(scheduled) { scheduled.remove(key, future) }
            if (current && !gate.isRetired) task()
        }, delayMs, TimeUnit.MILLISECONDS)
        scheduled[key] = future
        CancelHandle {
            synchronized(scheduled) {
                if (scheduled.remove(key, future)) future.cancel(false)
            }
        }
    }

    private fun requestStop() {
        synchronized(scheduled) {
            scheduled.values.forEach { it.cancel(true) }
            scheduled.clear()
        }
        scheduler.shutdownNow()
        dexWorker.shutdownNow()
    }

    /** 実行中のタスクが終了処理で同じロックを必要とするため、待機中はロックを持たない。 */
    private fun awaitStopped(): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1L)
        return try {
            for (pool in listOf(scheduler, dexWorker)) {
                if (!pool.awaitTermination((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)) {
                    return false
                }
            }
            terminated
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }
}
