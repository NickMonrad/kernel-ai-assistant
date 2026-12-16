package com.kernel.ai.core.inference

import com.google.ai.edge.litertlm.ActivationDataType
import com.kernel.ai.core.inference.hardware.HardwareTier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * #1765, #2392, #968: GPU on a Qualcomm FLAGSHIP SoC with at least [FLOAT32_MIN_TOTAL_RAM_BYTES], and
 * GPU on any MID_RANGE tier, requests FLOAT32 activations. Everything else (LOW_POWER, other FLAGSHIP
 * GPUs, FLAGSHIP below 10 GiB or with an unknown manufacturer, CPU, NPU, AUTO) keeps the LiteRT default.
 */
class BackendActivationDataTypeTest {

    private fun gib(value: Double): Long = (value * 1024 * 1024 * 1024).toLong()

    private val s23uMemTotalBytes = 11_309_736L * 1024

    @Test
    fun `GPU on Qualcomm FLAGSHIP with 16 GB (Honor class) requests FLOAT32 activations`() {
        assertEquals(
            ActivationDataType.FLOAT32,
            BackendType.GPU.activationDataType("qualcomm", HardwareTier.FLAGSHIP, gib(16.0)),
        )
    }

    @Test
    fun `GPU on Qualcomm FLAGSHIP with S23U MemTotal of 10_8 GiB requests FLOAT32 activations`() {
        assertEquals(
            ActivationDataType.FLOAT32,
            BackendType.GPU.activationDataType("qualcomm", HardwareTier.FLAGSHIP, s23uMemTotalBytes),
        )
    }

    @Test
    fun `GPU on QTI FLAGSHIP with 16 GB requests FLOAT32 activations`() {
        assertEquals(
            ActivationDataType.FLOAT32,
            BackendType.GPU.activationDataType("QTI", HardwareTier.FLAGSHIP, gib(16.0)),
        )
    }

    @Test
    fun `GPU on Qualcomm FLAGSHIP at exactly 10 GiB requests FLOAT32 activations`() {
        assertEquals(
            ActivationDataType.FLOAT32,
            BackendType.GPU.activationDataType("qualcomm", HardwareTier.FLAGSHIP, FLOAT32_MIN_TOTAL_RAM_BYTES),
        )
    }

    @Test
    fun `FLAGSHIP FLOAT32 RAM gate passes at the tier floor and fails one byte below`() {
        // Tier is pinned to FLAGSHIP: a RAM value one byte below 10 GiB is MID_RANGE, which is FLOAT32 anyway (#968).
        listOf<Pair<Long, ActivationDataType?>>(
            FLOAT32_MIN_TOTAL_RAM_BYTES to ActivationDataType.FLOAT32,
            FLOAT32_MIN_TOTAL_RAM_BYTES - 1 to null,
        ).forEach { (ram, want) ->
            assertEquals(want, BackendType.GPU.activationDataType("qualcomm", HardwareTier.FLAGSHIP, ram))
        }
    }

    @Test
    fun `RAM one byte below the FLAGSHIP floor is MID_RANGE and requests FLOAT32 (#968)`() {
        val ram = FLOAT32_MIN_TOTAL_RAM_BYTES - 1
        assertEquals(HardwareTier.MID_RANGE, HardwareTier.fromRamBytes(ram))
        assertEquals(ActivationDataType.FLOAT32, BackendType.GPU.activationDataType("qualcomm", HardwareTier.fromRamBytes(ram), ram))
    }

    @Test
    fun `GPU on Qualcomm MID_RANGE with 7_2 GiB (S21 class) requests FLOAT32 activations (#968)`() {
        assertEquals(
            ActivationDataType.FLOAT32,
            BackendType.GPU.activationDataType("qualcomm", HardwareTier.MID_RANGE, gib(7.2)),
        )
    }

    @Test
    fun `tier by manufacturer matrix for GPU, CPU, NPU and AUTO (#968, #1765, #2392)`() {
        val manufacturers = listOf("qualcomm", "QTI", "Samsung", "MediaTek", "unknown", "")
        val rams = listOf(gib(16.0), gib(7.2), gib(4.0))
        val tiers = listOf(HardwareTier.FLAGSHIP, HardwareTier.MID_RANGE, HardwareTier.LOW_POWER)

        for (manufacturer in manufacturers) {
            for (tier in tiers) {
                for (ram in rams) {
                    val gpu = BackendType.GPU.activationDataType(manufacturer, tier, ram)
                    val expected = when (tier) {
                        // MID_RANGE: FLOAT32 on any SoC manufacturer (#968), no total-RAM check.
                        HardwareTier.MID_RANGE -> ActivationDataType.FLOAT32
                        // FLAGSHIP: unchanged. Qualcomm/QTI at or above 10 GiB only.
                        HardwareTier.FLAGSHIP ->
                            if (manufacturer.lowercase() in setOf("qualcomm", "qti") && ram >= FLOAT32_MIN_TOTAL_RAM_BYTES) {
                                ActivationDataType.FLOAT32
                            } else {
                                null
                            }
                        // LOW_POWER (the entry tier) keeps the LiteRT default.
                        HardwareTier.LOW_POWER -> null
                    }
                    assertEquals(expected, gpu, "GPU manufacturer=$manufacturer tier=$tier ram=$ram")
                    for (other in listOf(BackendType.CPU, BackendType.NPU, BackendType.AUTO)) {
                        assertNull(
                            other.activationDataType(manufacturer, tier, ram),
                            "$other manufacturer=$manufacturer tier=$tier ram=$ram",
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `MID_RANGE FLOAT32 is for the GPU only, not CPU or NPU, on Qualcomm`() {
        assertNull(BackendType.CPU.activationDataType("qualcomm", HardwareTier.MID_RANGE, gib(7.2)))
        assertNull(BackendType.NPU.activationDataType("qualcomm", HardwareTier.MID_RANGE, gib(7.2)))
    }

    @Test
    fun `GPU on Samsung Exynos FLAGSHIP with 16 GB keeps the LiteRT default`() {
        assertNull(BackendType.GPU.activationDataType("Samsung", HardwareTier.FLAGSHIP, gib(16.0)))
    }

    @Test
    fun `GPU with unknown SoC manufacturer keeps the LiteRT default`() {
        assertNull(BackendType.GPU.activationDataType("unknown", HardwareTier.FLAGSHIP, gib(16.0)))
        assertNull(BackendType.GPU.activationDataType("", HardwareTier.FLAGSHIP, gib(16.0)))
    }

    @Test
    fun `CPU keeps the LiteRT default even on 16 GB Qualcomm FLAGSHIP`() {
        assertNull(BackendType.CPU.activationDataType("QTI", HardwareTier.FLAGSHIP, gib(16.0)))
    }

    @Test
    fun `NPU keeps the LiteRT default even on 16 GB Qualcomm FLAGSHIP`() {
        assertNull(BackendType.NPU.activationDataType("QTI", HardwareTier.FLAGSHIP, gib(16.0)))
    }

    @Test
    fun `AUTO keeps the LiteRT default even on 16 GB Qualcomm FLAGSHIP`() {
        assertNull(BackendType.AUTO.activationDataType("QTI", HardwareTier.FLAGSHIP, gib(16.0)))
    }
}
