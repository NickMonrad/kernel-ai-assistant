package com.kernel.ai.core.executorch

import android.util.Log
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

/**
 * Guards ExecuTorch's process-wide XNNPACK thread pool.
 *
 * ExecuTorch 1.5.1 has one thread pool per process. Every `Module` load calls
 * `threadpool->_unsafe_reset_threadpool(numThreads)`, which destroys the old `pthreadpool` and
 * creates a new one whenever the count changes (`extension/threadpool/threadpool.cpp`). The
 * XNNPACK delegate stores the raw `pthreadpool` pointer when a method is initialised
 * (`backends/xnnpack/runtime/XNNCompiler.cpp`), so changing the count while another model is
 * open leaves that model with a dangling pool: a native use-after-free on its next run.
 *
 * Invariant enforced here: while any model is open, every load must use the same thread
 * count. A conflicting load fails before reaching native code. Loads are serialised so the
 * check and the reset are atomic.
 *
 * A load waits up to [LOAD_LOCK_WAIT_MS] from each holder's start. It fails with [ExecuTorchLoadBusyException]
 * if the same holder is still running past that, before reaching native code. A stuck holder keeps the lock
 * until its native call returns, so every later load fails once its window is spent.
 *
 * `LlmModule` construction resets the pool to (performant cores - 1) regardless of the
 * caller. A future LLM wrapper in this module (#1755) must load through [load] with that
 * count, so it fails fast instead of corrupting open models.
 */
internal object ExecuTorchThreadPool {
    private val loadLock = ReentrantLock()
    private val openModels = AtomicInteger()

    /** When the current holder took [loadLock], in the clock's nanoseconds; [NOT_HELD] when free. */
    @Volatile
    private var holderSinceNanos = NOT_HELD

    /** Pool size set by the most recent load attempt; 0 before any load. */
    @Volatile
    var threads: Int = 0
        private set

    /**
     * Runs [block], a native load that resets the pool to [threads], and counts the result as
     * an open model until [released].
     *
     * @throws IllegalStateException if other models are open with a different thread count.
     * @throws ExecuTorchLoadBusyException if another native load has held the lock past [LOAD_LOCK_WAIT_MS].
     */
    fun <T> load(threads: Int, block: () -> T): T = load(threads, LOAD_LOCK_WAIT_MS, System::nanoTime, block)

    internal fun <T> load(threads: Int, lockWaitMs: Long, nanoClock: () -> Long, block: () -> T): T {
        acquire(threads, lockWaitMs, nanoClock)
        try {
            holderSinceNanos = nanoClock()
            val open = openModels.get()
            check(open == 0 || threads == this.threads) {
                "ExecuTorch's process-wide thread pool has ${this.threads} threads and $open model(s) " +
                    "open; loading with $threads threads would free the pool their XNNPACK " +
                    "delegates use. Load with ${this.threads} threads or close the open models first."
            }
            this.threads = threads
            val result = block()
            openModels.incrementAndGet()
            return result
        } finally {
            val heldMs = (nanoClock() - holderSinceNanos) / 1_000_000L
            Log.i(TAG, "ExecuTorch load with $threads threads held the load lock for $heldMs ms")
            holderSinceNanos = NOT_HELD
            loadLock.unlock()
        }
    }

    /**
     * Takes [loadLock]. Each holder gets its own [lockWaitMs] window, counted from that holder's start. When a
     * window is spent and the lock now belongs to a different holder, the wait restarts against that holder, so
     * a healthy load that takes over is not refused. The same holder past its window fails the waiter at once.
     */
    private fun acquire(threads: Int, lockWaitMs: Long, nanoClock: () -> Long) {
        if (loadLock.tryLock()) return
        var since = holderSinceNanos
        while (true) {
            val remainingMs = if (since == NOT_HELD) lockWaitMs else lockWaitMs - (nanoClock() - since) / 1_000_000L
            if (remainingMs > 0L && lockTimed(remainingMs)) return
            val holderNow = holderSinceNanos
            if (holderNow == since) {
                throw ExecuTorchLoadBusyException(
                    "ExecuTorch load with $threads threads could not take the load lock: another native load has " +
                        "held it past its ${lockWaitMs} ms wait, so nothing was loaded. The stuck load keeps the " +
                        "lock until it returns.",
                )
            }
            since = holderNow
            if (loadLock.tryLock()) return
        }
    }

    private fun lockTimed(ms: Long): Boolean = try {
        loadLock.tryLock(ms, TimeUnit.MILLISECONDS)
    } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        throw interrupted
    }

    /** Records that a model returned by [load] has released its native resources. */
    fun released() {
        openModels.decrementAndGet()
    }

    /**
     * True when the current holder has held [loadLock] for at least [LOAD_LOCK_WAIT_MS]. A load started now
     * would fail at once.
     */
    fun busyPastWait(nanoClock: () -> Long = System::nanoTime): Boolean {
        val since = holderSinceNanos
        return since != NOT_HELD && (nanoClock() - since) / 1_000_000L >= LOAD_LOCK_WAIT_MS
    }

    private const val TAG = "ExecuTorchLoad"
    private const val NOT_HELD = Long.MIN_VALUE
}

/**
 * A load could not take the thread-pool lock within its wait because another native load still holds
 * it. No native code ran for this load, and no model is left half-open.
 */
class ExecuTorchLoadBusyException(message: String) : IllegalStateException(message)

/** True when this throwable or one of its causes is an [ExecuTorchLoadBusyException]. */
fun Throwable.causedByExecuTorchLoadBusy(): Boolean = generateSequence(this) { it.cause }.any { it is ExecuTorchLoadBusyException }

/**
 * True when a native load has held the pool lock for at least [LOAD_LOCK_WAIT_MS]: a load started now would
 * fail at once. asr4all's start reads it to refuse a tap before the mic opens (#2327).
 */
fun executorchLoadLockBusyPastWait(): Boolean = ExecuTorchThreadPool.busyPastWait()

/**
 * Longest a load waits for another native load to return, counted from that load's start. It is below
 * Kokoro's 60 s load watchdog, so a busy lock is reported as busy and not as a wedged engine, and below
 * the 30 s command wall limit, so a push-to-talk start fails before its capture budget. Healthy
 * two-program Kokoro loads take 2.6–6.6 s on the S23U.
 */
internal const val LOAD_LOCK_WAIT_MS = 20_000L
