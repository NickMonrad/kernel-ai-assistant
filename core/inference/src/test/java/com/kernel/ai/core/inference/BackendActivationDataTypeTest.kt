package com.kernel.ai.core.inference

import com.google.ai.edge.litertlm.ActivationDataType
import com.kernel.ai.core.inference.hardware.HardwareTier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * #1765, #2392: only GPU on a Qualcomm FLAGSHIP SoC with at least [FLOAT32_MIN_TOTAL_RAM_BYTES]
 * requests FLOAT32 activations. Everything else (other GPUs, MID_RANGE Qualcomm, unknown
 * manufacturer, phones below 10 GiB, CPU, NPU, AUTO) keeps the LiteRT default.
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
    fun `FLOAT32 gate passes at the tier floor and fails one byte below, tier derived from RAM`() {
        listOf<Pair<Long, ActivationDataType?>>(
            FLOAT32_MIN_TOTAL_RAM_BYTES to ActivationDataType.FLOAT32,
            FLOAT32_MIN_TOTAL_RAM_BYTES - 1 to null,
        ).forEach { (ram, want) ->
            assertEquals(want, BackendType.GPU.activationDataType("qualcomm", HardwareTier.fromRamBytes(ram), ram))
        }
    }

    @Test
    fun `GPU on Qualcomm MID_RANGE with 7_2 GiB (S21 class) keeps the LiteRT default`() {
        assertNull(BackendType.GPU.activationDataType("QTI", HardwareTier.MID_RANGE, gib(7.2)))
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
