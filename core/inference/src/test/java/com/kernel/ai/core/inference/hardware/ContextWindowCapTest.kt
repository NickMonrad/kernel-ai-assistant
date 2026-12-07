package com.kernel.ai.core.inference.hardware

import android.util.Log
import com.kernel.ai.core.inference.BackendType
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Tier caps and the context size the engine hands to LiteRT (#2403). */
class ContextWindowCapTest {

    @BeforeEach
    fun setUp() {
        // safeTokenCount logs when it nudges a power-of-2 count.
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>()) } returns 0
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    @Test
    fun `FLAGSHIP cap is the named constant and stays above MID_RANGE`() {
        assertEquals(FLAGSHIP_MAX_TOKENS, recommendedMaxTokensFor(HardwareTier.FLAGSHIP))
        assertTrue(recommendedMaxTokensFor(HardwareTier.FLAGSHIP) > recommendedMaxTokensFor(HardwareTier.MID_RANGE))
    }

    @Test
    fun `MID_RANGE and LOW_POWER caps are unchanged`() {
        assertEquals(7_000, recommendedMaxTokensFor(HardwareTier.MID_RANGE))
        assertEquals(1_000, recommendedMaxTokensFor(HardwareTier.LOW_POWER))
    }

    @Test
    fun `AUTO caps a 32000 request to the tier cap on every tier`() {
        assertEquals(FLAGSHIP_MAX_TOKENS, effectiveContextTokens(32_000, recommendedMaxTokensFor(HardwareTier.FLAGSHIP), BackendType.AUTO))
        assertEquals(7_000, effectiveContextTokens(32_000, recommendedMaxTokensFor(HardwareTier.MID_RANGE), BackendType.AUTO))
        assertEquals(1_000, effectiveContextTokens(32_000, recommendedMaxTokensFor(HardwareTier.LOW_POWER), BackendType.AUTO))
    }

    @Test
    fun `AUTO keeps a request below the tier cap`() {
        assertEquals(4_000, effectiveContextTokens(4_000, recommendedMaxTokensFor(HardwareTier.FLAGSHIP), BackendType.AUTO))
        assertEquals(4_000, effectiveContextTokens(4_000, recommendedMaxTokensFor(HardwareTier.MID_RANGE), BackendType.AUTO))
    }

    @Test
    fun `explicit backend is not capped to the tier`() {
        assertEquals(32_000, effectiveContextTokens(32_000, 7_000, BackendType.GPU))
        assertEquals(32_000, effectiveContextTokens(32_000, 1_000, BackendType.CPU))
    }

    @Test
    fun `power-of-2 counts are nudged after capping on both paths`() {
        assertEquals(8_000, effectiveContextTokens(8_192, FLAGSHIP_MAX_TOKENS, BackendType.AUTO))
        assertEquals(4_000, effectiveContextTokens(4_096, 16_000, BackendType.GPU))
        // AUTO caps 16384 to 8192 first, then the 8192 nudge applies.
        assertEquals(8_000, effectiveContextTokens(16_384, 8_192, BackendType.AUTO))
    }

    @Test
    fun `every tier cap is already GPU-safe so settings and LiteRT agree on the cap itself`() {
        HardwareTier.entries.forEach { tier ->
            val cap = recommendedMaxTokensFor(tier)
            assertEquals(cap, safeTokenCount(cap), "tier $tier cap $cap is a power of 2")
        }
    }
}
