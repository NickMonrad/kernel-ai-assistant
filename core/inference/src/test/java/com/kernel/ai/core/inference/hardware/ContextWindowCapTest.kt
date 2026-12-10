package com.kernel.ai.core.inference.hardware

import android.util.Log
import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.download.KernelModel
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Tier × model caps, and the context size the engine hands to LiteRT (#2403). */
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

    private val e4b = KernelModel.GEMMA_4_E4B
    private val e2b = KernelModel.GEMMA_4_E2B

    /** Every tier × conversation model, with its cap. FLAGSHIP is measured per model (S23U, #2392). */
    private val caps = listOf(
        Triple(HardwareTier.FLAGSHIP, e4b, 7_000),
        Triple(HardwareTier.FLAGSHIP, e2b, 8_000),
        Triple(HardwareTier.MID_RANGE, e4b, 7_000),
        Triple(HardwareTier.MID_RANGE, e2b, 7_000),
        Triple(HardwareTier.LOW_POWER, e4b, 4_000),
        Triple(HardwareTier.LOW_POWER, e2b, 4_000),
    )

    @Test
    fun `every tier and model has its expected cap`() {
        for ((tier, model, cap) in caps) {
            assertEquals(cap, recommendedMaxTokensFor(tier, model), "$tier $model")
        }
    }

    @Test
    fun `LOW_POWER cap is 4000 for every model, including none (#2426)`() {
        for (model in listOf(e4b, e2b, null, KernelModel.ARCTIC_EMBED_M_V1_5)) {
            assertEquals(4_000, recommendedMaxTokensFor(HardwareTier.LOW_POWER, model), "LOW_POWER $model")
        }
    }

    @Test
    fun `FLAGSHIP cap for a model with no measurement is the lower E-4B cap`() {
        assertEquals(7_000, recommendedMaxTokensFor(HardwareTier.FLAGSHIP, null))
        assertEquals(7_000, recommendedMaxTokensFor(HardwareTier.FLAGSHIP, KernelModel.ARCTIC_EMBED_M_V1_5))
    }

    @Test
    fun `AUTO caps a 32000 request to the cap of every tier and model`() {
        for ((tier, model, cap) in caps) {
            assertEquals(cap, effectiveContextTokens(32_000, recommendedMaxTokensFor(tier, model), BackendType.AUTO), "$tier $model")
        }
    }

    @Test
    fun `AUTO keeps a request below the cap of every tier and model`() {
        for ((tier, model, cap) in caps) {
            assertEquals(cap - 500, effectiveContextTokens(cap - 500, recommendedMaxTokensFor(tier, model), BackendType.AUTO), "$tier $model")
        }
    }

    @Test
    fun `explicit backend is not capped to the cap of any tier and model`() {
        for ((_, _, cap) in caps) {
            assertEquals(32_000, effectiveContextTokens(32_000, cap, BackendType.GPU))
            assertEquals(32_000, effectiveContextTokens(32_000, cap, BackendType.CPU))
        }
    }

    @Test
    fun `power-of-2 counts are nudged after capping on both paths`() {
        // Explicit backend: the request itself is a power of 2.
        assertEquals(8_000, effectiveContextTokens(8_192, 7_000, BackendType.GPU))
        // AUTO: the cap is a power of 2, so the capped value is nudged.
        assertEquals(4_000, effectiveContextTokens(32_000, 4_096, BackendType.AUTO))
        // AUTO: a power-of-2 request above the cap is capped first; the capped value is not a power of 2.
        assertEquals(7_000, effectiveContextTokens(8_192, 7_000, BackendType.AUTO))
        assertEquals(8_000, effectiveContextTokens(16_384, 8_000, BackendType.AUTO))
    }

    @Test
    fun `every tier and model cap is GPU-safe so settings and LiteRT agree on the cap itself`() {
        for ((tier, model, _) in caps) {
            val cap = recommendedMaxTokensFor(tier, model)
            assertEquals(cap, safeTokenCount(cap), "$tier $model cap $cap is a power of 2")
        }
    }
}
