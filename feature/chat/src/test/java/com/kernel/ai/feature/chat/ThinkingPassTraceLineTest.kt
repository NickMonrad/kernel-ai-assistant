package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThinkingPassTraceLineTest {
    @Test
    fun `trace line reports the native count and the headroom behind a lowRoom decision (#2487)`() {
        // Values from the S21 run: window 7000, fixed estimate 2400, native 3593 after the previous turn, prompt 1679.
        val line = thinkingPassTraceLine(
            reason = "lowRoom",
            thinkingOff = true,
            window = 7000,
            fixed = 2400,
            prompt = 1679,
            native = 3593,
            used = 3593,
        )

        assertTrue(line.contains("reason=lowRoom"), line)
        assertTrue(line.contains("thinking_off=true"), line)
        assertTrue(line.contains("native=3593"), line)
        assertTrue(line.contains("used=3593"), line)
        // 7000 - 3593 - 1679 - 1024 (reserve) = 704, below the 2048 minimum.
        assertTrue(line.contains("headroom=704"), line)
        assertTrue(line.contains("min_headroom=2048"), line)
    }

    @Test
    fun `trace line shows no native count before the first turn completes (#2487)`() {
        val line = thinkingPassTraceLine(
            reason = "room",
            thinkingOff = false,
            window = 7000,
            fixed = 1000,
            prompt = 500,
            native = null,
            used = 1000,
        )

        assertEquals(true, line.contains("native=none"), line)
        assertEquals(true, line.contains("thinking_off=false"), line)
        // 7000 - 1000 - 500 - 1024 = 4476.
        assertTrue(line.contains("headroom=4476"), line)
    }

    @Test
    fun `debug override forces thinking on or off and leaves the rule alone when unset (#2487)`() {
        assertEquals(true, thinkingOffWithDebugOverride(decided = true, forced = false))
        assertEquals(false, thinkingOffWithDebugOverride(decided = true, forced = true))
        assertEquals(true, thinkingOffWithDebugOverride(decided = false, forced = false))
        assertEquals(true, thinkingOffWithDebugOverride(decided = true, forced = null))
        assertEquals(false, thinkingOffWithDebugOverride(decided = false, forced = null))
    }
}
