package com.kernel.ai.core.voice

/**
 * Pairs each reply's SpeakingStarted with at most one SpeakingStopped (#1873 SF1), and delivers both in the order they
 * were decided (#2326).
 *
 * Native synthesis cannot be cancelled, so a reply's unwind can run after the next reply has
 * already emitted SpeakingStarted. Only the token of the reply that last emitted SpeakingStarted
 * may claim the stop; a stale unwind claims nothing and emits nothing.
 *
 * A decision and its event are queued under [lock], so a SpeakingStopped is never delivered after the next reply's
 * SpeakingStarted, even when the unwind that claims it stalls between the claim and the emit. Delivery holds no lock:
 * one thread drains the queue at a time, and a call made during delivery (a collector calling back into the engine)
 * only queues its event for that drainer (#2323).
 */
internal class SpeakingStopGate(private val deliver: (VoiceOutputEvent) -> Unit) {
    private val lock = Any()
    private var startedToken: Long = NO_TOKEN
    /** Decided events not yet delivered, in decision order. Guarded by [lock]. */
    private val pending = ArrayDeque<VoiceOutputEvent>()
    /** True while one thread delivers [pending]. Guarded by [lock]. */
    private var draining = false

    /** Marks [token] as the reply that last started, and queues its [started] event. */
    fun markStarted(token: Long, started: VoiceOutputEvent.SpeakingStarted) {
        synchronized(lock) {
            startedToken = token
            pending += started
        }
        drain()
    }

    /** True exactly once, and only for the token that last started. A successful claim queues its SpeakingStopped. */
    fun claimStopped(token: Long): Boolean {
        synchronized(lock) {
            if (startedToken != token) return false
            startedToken = NO_TOKEN
            pending += VoiceOutputEvent.SpeakingStopped
        }
        drain()
        return true
    }

    /**
     * Ends a reply that was refused audio focus before any audio: queues SpeakingStopped with no SpeakingStarted before
     * it, so listeners see the reply end and no speech card shows (#2372). The caller checks the reply is still current.
     */
    fun endRefused() {
        synchronized(lock) {
            startedToken = NO_TOKEN
            pending += VoiceOutputEvent.SpeakingRefused
            pending += VoiceOutputEvent.SpeakingStopped
        }
        drain()
    }

    private fun drain() {
        synchronized(lock) {
            if (draining) return
            draining = true
        }
        try {
            while (true) {
                val next = synchronized(lock) {
                    pending.removeFirstOrNull() ?: run {
                        draining = false
                        return
                    }
                }
                deliver(next)
            }
        } catch (t: Throwable) {
            synchronized(lock) { draining = false }
            throw t
        }
    }

    private companion object {
        const val NO_TOKEN = Long.MIN_VALUE
    }
}
