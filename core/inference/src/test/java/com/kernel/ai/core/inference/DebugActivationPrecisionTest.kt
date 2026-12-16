package com.kernel.ai.core.inference

import com.google.ai.edge.litertlm.ActivationDataType
import com.kernel.ai.core.inference.diagnostics.EngineInitReason
import com.kernel.ai.core.inference.hardware.HardwareTier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * #968: debug-only GPU activation precision override. Release builds ignore the file; Auto keeps
 * [activationDataType] unchanged; the override is labelled `debug_override` in the attempt plan.
 *
 * Auto's FLOAT32 headroom check is the tier gate [float32MinAvailMemBytes] (3.2 GiB on MID_RANGE,
 * 3.6 GiB otherwise). A forced FP32 override skips that gate; the 2 GiB absolute floor still applies.
 */
class DebugActivationPrecisionTest {

    @TempDir
    lateinit var dir: File

    private val gib = 1024L * 1024 * 1024
    private val enoughForFloat32 = MIN_AVAIL_MEM_FOR_GPU_BYTES + FLOAT32_EXTRA_AVAIL_MEM_BYTES + gib

    private fun write(text: String): File = File(dir, DEBUG_ACTIVATION_PRECISION_FILE).also { it.writeText(text) }

    @Test
    fun `debuggable build honours each named precision`() {
        assertEquals(DebugActivationPrecision.FP32, debugActivationPrecision(true, write("FP32\n")))
        assertEquals(DebugActivationPrecision.FP16, debugActivationPrecision(true, write("  FP16 ")))
        assertEquals(DebugActivationPrecision.AUTO, debugActivationPrecision(true, write("AUTO")))
    }

    @Test
    fun `release build ignores the file`() {
        assertNull(debugActivationPrecision(false, write("FP32")))
    }

    @Test
    fun `missing, blank, lowercase or unknown names return null`() {
        assertNull(debugActivationPrecision(true, File(dir, "absent")))
        assertNull(debugActivationPrecision(true, write("")))
        assertNull(debugActivationPrecision(true, write("fp32")))
        assertNull(debugActivationPrecision(true, write("FP8")))
    }

    @Test
    fun `Auto and no override keep the device's activation choice`() {
        val s23uDefault = BackendType.GPU.activationDataType("qualcomm", HardwareTier.FLAGSHIP, 11_309_736L * 1024)
        val s21Default = BackendType.GPU.activationDataType("samsung", HardwareTier.MID_RANGE, 7L * gib)
        // LOW_POWER is not eligible on any SoC, so it keeps the LiteRT default.
        val lowPowerDefault = BackendType.GPU.activationDataType("samsung", HardwareTier.LOW_POWER, 4L * gib)
        assertEquals(ActivationDataType.FLOAT32, resolveGpuActivation(null, s23uDefault))
        assertEquals(ActivationDataType.FLOAT32, resolveGpuActivation(DebugActivationPrecision.AUTO, s23uDefault))
        assertEquals(ActivationDataType.FLOAT32, s21Default)
        assertEquals(ActivationDataType.FLOAT32, resolveGpuActivation(null, s21Default))
        assertEquals(ActivationDataType.FLOAT32, resolveGpuActivation(DebugActivationPrecision.AUTO, s21Default))
        assertNull(lowPowerDefault)
        assertNull(resolveGpuActivation(null, lowPowerDefault))
    }

    @Test
    fun `FP32 override applies to any GPU, FP16 forces default precision`() {
        assertEquals(ActivationDataType.FLOAT32, resolveGpuActivation(DebugActivationPrecision.FP32, null))
        assertNull(resolveGpuActivation(DebugActivationPrecision.FP16, ActivationDataType.FLOAT32))
    }

    @Test
    fun `FP32 override plans FLOAT32 first labelled debug_override, then default GPU, then CPU`() {
        val attempts = planEngineAttempts(
            BackendType.GPU,
            enoughForFloat32,
            resolveGpuActivation(DebugActivationPrecision.FP32, null),
            debugOverride = true,
        )

        assertEquals(
            listOf(BackendType.GPU to ActivationDataType.FLOAT32, BackendType.GPU to null, BackendType.CPU to null),
            attempts.map { it.backend to it.activation },
        )
        assertEquals("debug_override", attempts.first().reason)
        assertEquals("default precision after float32 failure", attempts[1].reason)
        assertEquals(
            listOf(EngineInitReason.NORMAL, EngineInitReason.RETRY_AFTER_FLOAT32_FAILURE, EngineInitReason.CPU_FALLBACK),
            attempts.map { it.initReason(ramGated = false) },
        )
    }

    @Test
    fun `FP32 override skips the headroom check but keeps the absolute GPU floor`() {
        val justAboveFloor = MIN_AVAIL_MEM_FOR_GPU_BYTES + gib / 4
        val forced = planEngineAttempts(
            BackendType.GPU,
            justAboveFloor,
            resolveGpuActivation(DebugActivationPrecision.FP32, null),
            debugOverride = true,
        )
        assertEquals(ActivationDataType.FLOAT32, forced.first().activation)
        assertEquals("debug_override", forced.first().reason)

        val belowFloor = planEngineAttempts(
            BackendType.GPU,
            MIN_AVAIL_MEM_FOR_GPU_BYTES - 1,
            resolveGpuActivation(DebugActivationPrecision.FP32, null),
            debugOverride = true,
        )
        assertEquals(listOf(BackendType.CPU), belowFloor.map { it.backend })

        // Auto still refuses FLOAT32 below the headroom line.
        assertEquals(
            "float32 memory short",
            planEngineAttempts(BackendType.GPU, justAboveFloor, ActivationDataType.FLOAT32).first().reason,
        )
    }

    @Test
    fun `FP32 override on MID_RANGE plans FLOAT32 below the 3_2 GiB tier gate, Auto does not`() {
        val midRangeGate = float32MinAvailMemBytes(HardwareTier.MID_RANGE)
        assertEquals(MID_RANGE_FLOAT32_MIN_AVAIL_MEM_BYTES, midRangeGate)
        val belowGate = 2 * gib + gib / 2 // 2.5 GiB: above the 2 GiB floor, below the 3.2 GiB MID_RANGE gate
        assertTrue(belowGate >= MIN_AVAIL_MEM_FOR_GPU_BYTES && belowGate < midRangeGate)

        val forced = planEngineAttempts(
            BackendType.GPU,
            belowGate,
            resolveGpuActivation(DebugActivationPrecision.FP32, null),
            float32MinAvailMem = midRangeGate,
            debugOverride = true,
        )
        assertEquals(ActivationDataType.FLOAT32, forced.first().activation)
        assertEquals("debug_override", forced.first().reason)

        // Auto (no override) on the same device and memory keeps the memory-short fallback.
        val auto = planEngineAttempts(
            BackendType.GPU,
            belowGate,
            ActivationDataType.FLOAT32,
            float32MinAvailMem = midRangeGate,
        )
        assertEquals("float32 memory short", auto.first().reason)
        assertNull(auto.first().activation)
    }

    @Test
    fun `FP16 override plans default GPU labelled debug_override`() {
        val attempts = planEngineAttempts(
            BackendType.GPU,
            enoughForFloat32,
            resolveGpuActivation(DebugActivationPrecision.FP16, ActivationDataType.FLOAT32),
            debugOverride = true,
        )

        assertEquals(listOf(BackendType.GPU to null, BackendType.CPU to null), attempts.map { it.backend to it.activation })
        assertEquals("debug_override", attempts.first().reason)
        assertEquals(EngineInitReason.NORMAL, attempts.first().initReason(ramGated = true))
    }

    @Test
    fun `without an override the attempt reasons are unchanged`() {
        val attempts = planEngineAttempts(BackendType.GPU, enoughForFloat32, ActivationDataType.FLOAT32)
        assertEquals("float32", attempts.first().reason)
        assertEquals("default precision", planEngineAttempts(BackendType.GPU, enoughForFloat32, null).first().reason)
    }
}
