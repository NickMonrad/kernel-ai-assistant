package com.kernel.ai.core.executorch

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
 * A load that cannot take the lock within [LOAD_LOCK_WAIT_MS] of the current holder's start
 * fails with [ExecuTorchLoadBusyException] before reaching native code. The stuck holder keeps
 * the lock until its native call returns, so every later load fails at once.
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
            holderSinceNanos = NOT_HELD
            loadLock.unlock()
        }
    }

    /**
     * Takes [loadLock]. The wait ends [lockWaitMs] after the current holder started, not after this
     * call began, so a waiter arriving behind a holder that is already past its wait fails at once.
     */
    private fun acquire(threads: Int, lockWaitMs: Long, nanoClock: () -> Long) {
        if (loadLock.tryLock()) return
        val since = holderSinceNanos
        val remainingMs = if (since == NOT_HELD) lockWaitMs else lockWaitMs - (nanoClock() - since) / 1_000_000L
        val acquired = try {
            remainingMs > 0 && loadLock.tryLock(remainingMs, TimeUnit.MILLISECONDS)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw interrupted
        }
        if (!acquired) {
            throw ExecuTorchLoadBusyException(
                "ExecuTorch load with $threads threads could not take the load lock: another native load has " +
                    "held it past its ${lockWaitMs} ms wait, so nothing was loaded. The stuck load keeps the " +
                    "lock until it returns.",
            )
        }
    }

    /** Records that a model returned by [load] has released its native resources. */
    fun released() {
        openModels.decrementAndGet()
    }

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
 * Longest a load waits for another native load to return, counted from that load's start. It is below
 * Kokoro's 60 s load watchdog, so a busy lock is reported as busy and not as a wedged engine, and below
 * the 30 s command wall limit, so a push-to-talk start fails before its capture budget. Healthy
 * two-program Kokoro loads take 2.6–6.6 s on the S23U.
 */
internal const val LOAD_LOCK_WAIT_MS = 20_000L
