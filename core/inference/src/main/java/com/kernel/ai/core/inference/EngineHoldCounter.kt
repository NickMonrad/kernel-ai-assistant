package com.kernel.ai.core.inference

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * #2692: nesting count for a multi-call job's hold on the engine.
 *
 * While the count is above zero, [isHeld] is true and a memory-pressure release is refused. A release that was
 * refused for that reason is remembered, and the last [end] runs [onHoldEndedAfterSkip] once, so the release is
 * not lost when the job ends. A hold that nothing tried to release ends silently.
 *
 * An [end] with no matching [begin] is ignored, so a stray call cannot make the count negative.
 */
internal class EngineHoldCounter(
    private val onHoldEndedAfterSkip: () -> Unit,
    private val onHoldEnded: (deferredRelease: Boolean) -> Unit = {},
) {
    private val lock = Any()
    private var depth = 0
    private var releaseSkipped = false
    private val _isHeld = MutableStateFlow(false)
    val isHeld: StateFlow<Boolean> = _isHeld.asStateFlow()

    fun begin() = synchronized(lock) {
        depth++
        _isHeld.value = true
    }

    fun end() {
        val deferredRelease = synchronized(lock) {
            if (depth == 0) return // unpaired end: ignored
            depth--
            _isHeld.value = depth > 0
            if (depth > 0) return // not the last hold
            val skipped = releaseSkipped
            releaseSkipped = false
            skipped
        }
        // Outside the lock: the callbacks re-enter the engine, which may take its own locks.
        onHoldEnded(deferredRelease)
        if (deferredRelease) onHoldEndedAfterSkip()
    }

    /** Records that a release was refused because the engine is held. The next final [end] will retry it. */
    fun noteSkippedRelease() = synchronized(lock) {
        releaseSkipped = true
    }
}
