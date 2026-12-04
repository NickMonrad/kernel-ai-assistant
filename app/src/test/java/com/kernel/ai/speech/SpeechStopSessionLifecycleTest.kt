package com.kernel.ai.speech

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SpeechStopSessionLifecycleTest {

    private var opens = 0
    private var rearms = 0
    private var closes = 0
    private val lifecycle = SpeechStopSessionLifecycle(
        open = { opens++ },
        rearm = { rearms++ },
        close = { closes++ },
    )

    @Test
    fun `a speech start opens the session and a stop closes it once`() {
        lifecycle.onSpeechState(speaking = true, startCount = 1)
        lifecycle.onSpeechState(speaking = false, startCount = 1)

        assertEquals(1, opens)
        assertEquals(0, rearms)
        assertEquals(1, closes)
    }

    @Test
    fun `a later speech start while speech is open re-arms the hold instead of reopening`() {
        lifecycle.onSpeechState(speaking = true, startCount = 1)
        lifecycle.onSpeechState(speaking = true, startCount = 2)

        assertEquals(1, opens)
        assertEquals(1, rearms)
        assertEquals(0, closes)
    }

    @Test
    fun `a repeated state without a new start does not re-arm`() {
        lifecycle.onSpeechState(speaking = true, startCount = 1)
        lifecycle.onSpeechState(speaking = true, startCount = 1)

        assertEquals(1, opens)
        assertEquals(0, rearms)
    }

    @Test
    fun `a stop without a prior start does not close anything`() {
        lifecycle.onSpeechState(speaking = false, startCount = 0)

        assertEquals(0, opens)
        assertEquals(0, closes)
    }

    @Test
    fun `a new utterance after a stop opens a fresh session`() {
        lifecycle.onSpeechState(speaking = true, startCount = 1)
        lifecycle.onSpeechState(speaking = false, startCount = 1)
        lifecycle.onSpeechState(speaking = true, startCount = 2)

        assertEquals(2, opens)
        assertEquals(1, closes)
    }
}
