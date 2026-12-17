package com.kernel.ai.core.inference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2692: nesting, unpaired ends, and the deferred release that runs when the last hold ends. */
class EngineHoldCounterTest {
    private var callbacks = 0
    private val counter = EngineHoldCounter(onHoldEndedAfterSkip = { callbacks++ })

    @Test
    fun `holds nest and the engine is held until the last end`() {
        counter.begin()
        counter.begin()
        assertTrue(counter.isHeld.value)

        counter.end()
        assertTrue(counter.isHeld.value)

        counter.end()
        assertFalse(counter.isHeld.value)
    }

    @Test
    fun `an unpaired end is ignored and does not make the count negative`() {
        counter.end()
        assertFalse(counter.isHeld.value)

        counter.begin()
        assertTrue(counter.isHeld.value)
        counter.end()
        assertFalse(counter.isHeld.value)
        assertEquals(0, callbacks)
    }

    @Test
    fun `a skipped release runs the callback once when the last hold ends`() {
        counter.begin()
        counter.noteSkippedRelease()
        counter.begin()
        counter.end()
        assertEquals(0, callbacks) // not the last hold yet

        counter.end()
        assertEquals(1, callbacks)

        counter.begin()
        counter.end()
        assertEquals(1, callbacks) // the skip was consumed, so no second run
    }

    @Test
    fun `a hold that refused nothing ends without the callback`() {
        counter.begin()
        counter.end()
        assertEquals(0, callbacks)
    }
}
