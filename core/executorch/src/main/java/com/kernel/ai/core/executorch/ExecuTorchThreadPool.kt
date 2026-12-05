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
 * `LlmModule` construction resets the pool to (performant cores - 1) regardless of the
 * caller. A future LLM wrapper in this module (#1755) must load through [load] with that
 * count, so it fails fast instead of corrupting open models.
 */
internal object ExecuTorchThreadPool {
    private val loadLock = ReentrantLock()
    private val openModels = AtomicInteger()

    /** Pool size set by the most recent load attempt; 0 before any load. */
    @Volatile
    var threads: Int = 0
        private set

    /**
     * Runs [block], a native load that resets the pool to [threads], and counts the result as
     * an open model until [released].
     *
     * @throws IllegalStateException if other models are open with a different thread count, or
     *   the lock was not free within [LOAD_LOCK_WAIT_MS].
     */
    fun <T> load(threads: Int, block: () -> T): T = load(threads, LOAD_LOCK_WAIT_MS, block)

    internal fun <T> load(threads: Int, lockWaitMs: Long, block: () -> T): T {
        acquire(threads, lockWaitMs)
        try {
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
            loadLock.unlock()
        }
    }

    private fun acquire(threads: Int, lockWaitMs: Long) {
        val acquired = try {
            loadLock.tryLock(lockWaitMs, TimeUnit.MILLISECONDS)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("Interrupted while waiting to load $threads-thread ExecuTorch model", interrupted)
        }
        if (!acquired) {
            throw IllegalStateException(
                "ExecuTorch load with $threads threads waited ${lockWaitMs} ms for another native load that has not " +
                    "returned; not loading. The stuck load keeps the thread pool lock until it returns.",
            )
        }
    }

    /** Records that a model returned by [load] has released its native resources. */
    fun released() {
        openModels.decrementAndGet()
    }
}

/** Longest a load waits for a stuck native load to return. Matches `NATIVE_LOAD_BUDGET_MS` (`:core:inference`). */
internal const val LOAD_LOCK_WAIT_MS = 60_000L
