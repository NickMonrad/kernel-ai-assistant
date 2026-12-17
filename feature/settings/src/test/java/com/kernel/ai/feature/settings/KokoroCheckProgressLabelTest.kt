package com.kernel.ai.feature.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KokoroCheckProgressLabelTest {
    @Test
    fun `run zero is shown as getting ready, not as a timed run`() {
        assertEquals("Getting ready", kokoroCheckProgressLabel(run = 0, runs = 3))
        assertEquals(0f, kokoroCheckProgressFraction(run = 0, runs = 3))
    }

    @Test
    fun `timed runs are numbered from one up to the total`() {
        assertEquals("Run 1 of 3", kokoroCheckProgressLabel(run = 1, runs = 3))
        assertEquals("Run 3 of 3", kokoroCheckProgressLabel(run = 3, runs = 3))
        assertEquals(1f / 3f, kokoroCheckProgressFraction(run = 1, runs = 3), 0.0001f)
    }

    @Test
    fun `a re-measure pass is never shown past the total`() {
        assertEquals("Run 3 of 3", kokoroCheckProgressLabel(run = 4, runs = 3))
        assertEquals(1f, kokoroCheckProgressFraction(run = 4, runs = 3))
    }
}
