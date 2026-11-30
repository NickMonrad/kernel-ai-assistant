package com.kernel.ai.alarm

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ClockAlertRingingScreenTest {

    @Test
    fun `elapsed label counts whole seconds since the alert fired`() {
        assertEquals("0:07 elapsed", formatRingingElapsed(triggerAtMillis = 1_000L, nowMillis = 8_000L))
    }

    @Test
    fun `elapsed label rolls seconds into minutes and never goes negative`() {
        assertEquals("2:05 elapsed", formatRingingElapsed(triggerAtMillis = 0L, nowMillis = 125_999L))
        assertEquals("62:01 elapsed", formatRingingElapsed(triggerAtMillis = 0L, nowMillis = 3_721_000L))
        assertEquals("0:00 elapsed", formatRingingElapsed(triggerAtMillis = 10_000L, nowMillis = 9_000L))
    }
}
