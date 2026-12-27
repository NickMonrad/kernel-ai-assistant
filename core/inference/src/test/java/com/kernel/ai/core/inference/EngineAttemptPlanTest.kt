package com.kernel.ai.core.inference

import com.google.ai.edge.litertlm.ActivationDataType
import com.kernel.ai.core.inference.diagnostics.EngineInitReason
import com.kernel.ai.core.inference.hardware.HardwareTier
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2137: GPU engine init order. FLOAT32 needs [FLOAT32_EXTRA_AVAIL_MEM_BYTES] on top of the 2 GB
 * floor; a failed FLOAT32 init retries GPU with the default precision before CPU.
 */
class EngineAttemptPlanTest {

    private val gib = 1024L * 1024 * 1024
    private val enoughForFloat32 = MIN_AVAIL_MEM_FOR_GPU_BYTES + FLOAT32_EXTRA_AVAIL_MEM_BYTES + gib
    private val enoughForDefaultOnly = MIN_AVAIL_MEM_FOR_GPU_BYTES + gib / 2
    private val belowGpuFloor = MIN_AVAIL_MEM_FOR_GPU_BYTES - 1

    @Test
    fun `enough memory plans FLOAT32 GPU first, then default GPU, then CPU`() {
        val attempts = planEngineAttempts(BackendType.GPU, enoughForFloat32, ActivationDataType.FLOAT32)

        assertEquals(
            listOf(
                BackendType.GPU to ActivationDataType.FLOAT32,
                BackendType.GPU to null,
                BackendType.CPU to null,
            ),
            attempts.map { it.backend to it.activation },
        )
        assertEquals("float32", attempts.first().reason)
    }

    @Test
    fun `memory short for FLOAT32 but enough for default plans default GPU, never FLOAT32`() {
        val attempts = planEngineAttempts(BackendType.AUTO, enoughForDefaultOnly, ActivationDataType.FLOAT32)

        assertEquals(
            listOf(BackendType.GPU to null, BackendType.CPU to null),
            attempts.map { it.backend to it.activation },
        )
        assertEquals("float32 memory short", attempts.first().reason)
    }

    @Test
    fun `memory below the absolute GPU floor plans CPU only`() {
        val attempts = planEngineAttempts(BackendType.NPU, belowGpuFloor, ActivationDataType.FLOAT32)

        assertEquals(listOf(BackendType.CPU), attempts.map { it.backend })
    }

    @Test
    fun `device without FLOAT32 GPU precision plans default GPU then CPU`() {
        val attempts = planEngineAttempts(BackendType.GPU, enoughForFloat32, gpuPreferred = null)

        assertEquals(
            listOf(BackendType.GPU to null, BackendType.CPU to null),
            attempts.map { it.backend to it.activation },
        )
    }

    @Test
    fun `NPU request tries NPU before the GPU plan`() {
        val attempts = planEngineAttempts(BackendType.NPU, enoughForFloat32, ActivationDataType.FLOAT32)

        assertEquals(
            listOf(BackendType.NPU, BackendType.GPU, BackendType.GPU, BackendType.CPU),
            attempts.map { it.backend },
        )
    }

    @Test
    fun `CPU request plans CPU only`() {
        val attempts = planEngineAttempts(BackendType.CPU, belowGpuFloor, gpuPreferred = null)

        assertEquals(listOf(BackendType.CPU), attempts.map { it.backend })
    }

    @Test
    fun `FLOAT32 init failure retries default GPU and never reaches CPU when GPU succeeds`() = runBlocking {
        val attempts = planEngineAttempts(BackendType.GPU, enoughForFloat32, ActivationDataType.FLOAT32)
        val calls = mutableListOf<Pair<BackendType, ActivationDataType?>>()

        val (attempt, value) = runEngineAttempts(attempts) { candidate ->
            calls += candidate.backend to candidate.activation
            if (candidate.activation == ActivationDataType.FLOAT32) error("FLOAT32 init failed")
            "engine-${candidate.backend}"
        }

        assertEquals(BackendType.GPU, attempt.backend)
        assertEquals(null, attempt.activation)
        assertEquals("engine-GPU", value)
        assertEquals(
            listOf(BackendType.GPU to ActivationDataType.FLOAT32, BackendType.GPU to null),
            calls,
        )
    }

    @Test
    fun `FLOAT32 and default GPU both failing falls back to CPU`() = runBlocking {
        val attempts = planEngineAttempts(BackendType.GPU, enoughForFloat32, ActivationDataType.FLOAT32)

        val (attempt, value) = runEngineAttempts(attempts) { candidate ->
            if (candidate.backend == BackendType.GPU) error("GPU init failed")
            "engine-CPU"
        }

        assertEquals(BackendType.CPU, attempt.backend)
        assertEquals("engine-CPU", value)
    }

    @Test
    fun `every attempt failing rethrows the last failure`() {
        val attempts = planEngineAttempts(BackendType.GPU, enoughForFloat32, ActivationDataType.FLOAT32)
        val cpuFailure = IllegalStateException("cpu failed")

        val thrown = assertThrows(IllegalStateException::class.java) {
            runBlocking {
                runEngineAttempts(attempts) { candidate ->
                    if (candidate.backend == BackendType.CPU) throw cpuFailure
                    error("gpu failed")
                }
            }
        }

        assertSame(cpuFailure, thrown)
    }

    @Test
    fun `each planned attempt reason maps to its fixed init reason`() {
        assertEquals(
            EngineInitReason.NORMAL,
            planEngineAttempts(BackendType.CPU, enoughForFloat32, null).single().initReason(ramGated = false),
        )
        assertEquals(
            listOf(EngineInitReason.NORMAL, EngineInitReason.RETRY_AFTER_FLOAT32_FAILURE),
            planGpuAttempts(enoughForFloat32, ActivationDataType.FLOAT32).map { it.initReason(ramGated = false) },
        )
        assertEquals(
            EngineInitReason.MEMORY_SHORT,
            planGpuAttempts(enoughForDefaultOnly, ActivationDataType.FLOAT32).single().initReason(ramGated = false),
        )
        assertEquals(
            EngineInitReason.CPU_FALLBACK,
            planEngineAttempts(BackendType.GPU, belowGpuFloor, ActivationDataType.FLOAT32)
                .single().initReason(ramGated = false),
        )
    }

    @Test
    fun `default precision under the RAM gate logs RAM_GATE, and an ungated default logs NORMAL`() {
        val gpuDefault = planGpuAttempts(enoughForFloat32, null).single()
        assertEquals(EngineInitReason.RAM_GATE, gpuDefault.initReason(ramGated = true))
        assertEquals(EngineInitReason.NORMAL, gpuDefault.initReason(ramGated = false))
    }

    private val midGate = MID_RANGE_FLOAT32_MIN_AVAIL_MEM_BYTES
    private val mib = 1024L * 1024

    @Test
    fun `S23U MemTotal plans FLOAT32 GPU first, a 7_2 GiB MID_RANGE S21 plans FLOAT32 GPU at its gate`() {
        val midRam = (7.2 * 1024 * 1024 * 1024).toLong()
        val s23uAttempts = planEngineAttempts(
            BackendType.GPU,
            enoughForFloat32,
            BackendType.GPU.activationDataType("qualcomm", HardwareTier.FLAGSHIP, 11_309_736L * 1024),
        )
        val midAttempts = planEngineAttempts(
            BackendType.GPU,
            midGate,
            BackendType.GPU.activationDataType("Samsung", HardwareTier.MID_RANGE, midRam),
            midGate,
        )

        assertEquals(
            listOf(BackendType.GPU to ActivationDataType.FLOAT32, BackendType.GPU to null, BackendType.CPU to null),
            s23uAttempts.map { it.backend to it.activation },
        )
        assertEquals(
            listOf(BackendType.GPU to ActivationDataType.FLOAT32, BackendType.GPU to null, BackendType.CPU to null),
            midAttempts.map { it.backend to it.activation },
        )
    }

    @Test
    fun `MID_RANGE gate is 3_2 GiB of total availMem, not 3_2 GiB on top of the 2 GB floor`() {
        assertEquals((3.2 * gib).toLong(), MID_RANGE_FLOAT32_MIN_AVAIL_MEM_BYTES)
        assertEquals(MID_RANGE_FLOAT32_MIN_AVAIL_MEM_BYTES, float32MinAvailMemBytes(HardwareTier.MID_RANGE))
    }

    @Test
    fun `FLAGSHIP and LOW_POWER keep the 3_6 GiB FLOAT32 gate unchanged`() {
        assertEquals(MIN_AVAIL_MEM_FOR_GPU_BYTES + FLOAT32_EXTRA_AVAIL_MEM_BYTES, float32MinAvailMemBytes(HardwareTier.FLAGSHIP))
        assertEquals(MIN_AVAIL_MEM_FOR_GPU_BYTES + FLOAT32_EXTRA_AVAIL_MEM_BYTES, float32MinAvailMemBytes(HardwareTier.LOW_POWER))
    }

    @Test
    fun `MID_RANGE gate passes at exactly 3_2 GiB and fails one byte below, FLOAT32 first`() {
        val atGate = planGpuAttempts(midGate, ActivationDataType.FLOAT32, midGate)
        assertEquals(
            listOf(BackendType.GPU to ActivationDataType.FLOAT32, BackendType.GPU to null),
            atGate.map { it.backend to it.activation },
        )
        assertEquals(listOf("float32", "default precision after float32 failure"), atGate.map { it.reason })

        val justBelow = planGpuAttempts(midGate - 1, ActivationDataType.FLOAT32, midGate)
        assertEquals(listOf(BackendType.GPU to null), justBelow.map { it.backend to it.activation })
        assertEquals(listOf("float32 memory short"), justBelow.map { it.reason })
    }

    @Test
    fun `the three measured S21 init readings pass the MID_RANGE gate, FLOAT32 first`() {
        // ActivityManager availMem at engine init, three cold launches on the S21 (#968).
        listOf(3395L, 3970L, 4142L).forEach { readingMib ->
            val attempts = planGpuAttempts(readingMib * mib, ActivationDataType.FLOAT32, midGate)
            assertEquals(ActivationDataType.FLOAT32, attempts.first().activation, "reading $readingMib MiB")
        }
    }

    @Test
    fun `MID_RANGE gate fails well below 3_2 GiB, default precision on the GPU`() {
        val twoPointFiveGib = (2.5 * gib).toLong()
        assertNull(
            planGpuAttempts(twoPointFiveGib, ActivationDataType.FLOAT32, midGate).first().activation,
        )
    }

    @Test
    fun `MID_RANGE gate below 3_2 GiB runs the GPU at default precision, never on the CPU`() {
        val attempts = planEngineAttempts(
            BackendType.GPU,
            midGate - 1,
            ActivationDataType.FLOAT32,
            midGate,
        )
        assertEquals(
            listOf(BackendType.GPU to null, BackendType.CPU to null),
            attempts.map { it.backend to it.activation },
        )
        assertEquals(listOf("float32 memory short", "cpu fallback"), attempts.map { it.reason })
    }

    @Test
    fun `MID_RANGE gate uses the MID_RANGE value, while FLAGSHIP at the same memory keeps default precision`() {
        // 3.4 GiB clears the MID_RANGE gate (3.2) but not the FLAGSHIP gate (3.6).
        val threePointFourGib = (3.4 * gib).toLong()
        assertEquals(
            ActivationDataType.FLOAT32,
            planEngineAttempts(BackendType.GPU, threePointFourGib, ActivationDataType.FLOAT32, midGate).first().activation,
        )
        assertNull(
            planEngineAttempts(BackendType.GPU, threePointFourGib, ActivationDataType.FLOAT32).first().activation,
        )
    }

    // -------------------------------------------------------------------------
    // #2665 kill guard: the previous FLOAT32 init never reached READY.
    // -------------------------------------------------------------------------

    @Test
    fun `kill guard marker set plans default GPU with the new reason, never FLOAT32`() {
        val attempts = planGpuAttempts(enoughForFloat32, ActivationDataType.FLOAT32, float32PreviousInitDied = true)

        assertEquals(listOf(BackendType.GPU to null), attempts.map { it.backend to it.activation })
        assertEquals(listOf("float32 previous init died"), attempts.map { it.reason })
        assertEquals(
            EngineInitReason.FLOAT32_PREVIOUS_INIT_DIED,
            attempts.single().initReason(ramGated = false),
        )
    }

    @Test
    fun `kill guard marker set keeps the CPU fallback after the guarded default precision`() {
        val attempts = planEngineAttempts(
            BackendType.GPU,
            enoughForFloat32,
            ActivationDataType.FLOAT32,
            float32PreviousInitDied = true,
        )

        assertEquals(
            listOf(BackendType.GPU to null, BackendType.CPU to null),
            attempts.map { it.backend to it.activation },
        )
        assertEquals(listOf("float32 previous init died", "cpu fallback"), attempts.map { it.reason })
    }

    @Test
    fun `kill guard marker clear plans FLOAT32 as before`() {
        val attempts = planGpuAttempts(enoughForFloat32, ActivationDataType.FLOAT32, float32PreviousInitDied = false)

        assertEquals(
            listOf(BackendType.GPU to ActivationDataType.FLOAT32, BackendType.GPU to null),
            attempts.map { it.backend to it.activation },
        )
        assertEquals(listOf("float32", "default precision after float32 failure"), attempts.map { it.reason })
    }

    @Test
    fun `a memory-short launch does not count as a guarded clean launch`() {
        // L-a: below the FLOAT32 gate the launch would be memory-short anyway, so the memory-short
        // reason wins and the guarded launch does not count toward the clean-launch retry.
        val attempts = planGpuAttempts(enoughForDefaultOnly, ActivationDataType.FLOAT32, float32PreviousInitDied = true)

        assertEquals(listOf("float32 memory short"), attempts.map { it.reason })
    }

    @Test
    fun `only a reload on a locked MID_RANGE phone below 10 GiB is a locked reload`() {
        val s21 = 7_550_726_144L
        val tenGib = FLOAT32_MIN_TOTAL_RAM_BYTES
        fun rule(tier: HardwareTier, ram: Long, released: Boolean, locked: Boolean) =
            reducedPrecisionReason(tier, ram, released, spokenRequest = false, heyJandalOn = false) { locked } == "locked reload"

        assertTrue(rule(HardwareTier.MID_RANGE, s21, released = true, locked = true))
        assertTrue(rule(HardwareTier.MID_RANGE, tenGib - 1, released = true, locked = true))
        assertFalse(rule(HardwareTier.MID_RANGE, tenGib, released = true, locked = true))
        assertFalse(rule(HardwareTier.MID_RANGE, s21, released = false, locked = true), "a cold start stays exact")
        assertFalse(rule(HardwareTier.MID_RANGE, s21, released = true, locked = false))
        assertFalse(rule(HardwareTier.FLAGSHIP, 11_309_736L * 1024, released = true, locked = true))
        assertFalse(rule(HardwareTier.LOW_POWER, 4L * 1024 * 1024 * 1024, released = true, locked = true))
    }

    @Test
    fun `a load for a spoken request is at default precision on 8 GB phones only, locked or not`() {
        val s21 = 7_550_726_144L
        fun reason(tier: HardwareTier, ram: Long, released: Boolean = true, locked: Boolean = false, spoken: Boolean = true, heyJandal: Boolean = false) =
            reducedPrecisionReason(tier, ram, released, spoken, heyJandal) { locked }

        assertEquals("spoken request", reason(HardwareTier.MID_RANGE, s21))
        assertEquals("spoken request", reason(HardwareTier.MID_RANGE, s21, released = false), "the first load of a process too")
        assertEquals("spoken request", reason(HardwareTier.MID_RANGE, s21, released = false, locked = true))
        assertEquals("locked reload", reason(HardwareTier.MID_RANGE, s21, locked = true))
        assertEquals(null, reason(HardwareTier.MID_RANGE, s21, spoken = false))
        assertEquals(null, reason(HardwareTier.MID_RANGE, FLOAT32_MIN_TOTAL_RAM_BYTES))
        assertEquals(null, reason(HardwareTier.FLAGSHIP, 11_309_736L * 1024, locked = true))
        assertEquals(null, reason(HardwareTier.LOW_POWER, 4L * 1024 * 1024 * 1024))
        assertEquals("hey jandal on", reason(HardwareTier.MID_RANGE, s21, spoken = false, heyJandal = true))
        assertEquals("hey jandal on", reason(HardwareTier.MID_RANGE, s21, released = false, locked = true, spoken = false, heyJandal = true))
        assertEquals("spoken request", reason(HardwareTier.MID_RANGE, s21, heyJandal = true), "the more specific reason stays in the log")
        assertEquals("locked reload", reason(HardwareTier.MID_RANGE, s21, locked = true, heyJandal = true))
        assertEquals(null, reason(HardwareTier.MID_RANGE, FLOAT32_MIN_TOTAL_RAM_BYTES, heyJandal = true))
        assertEquals(null, reason(HardwareTier.FLAGSHIP, 11_309_736L * 1024, heyJandal = true))
        assertEquals(EngineInitReason.HEY_JANDAL_ON, EngineAttempt(BackendType.GPU, null, "hey jandal on").initReason(ramGated = false))
        assertEquals(EngineInitReason.SPOKEN_REQUEST, EngineAttempt(BackendType.GPU, null, "spoken request").initReason(ramGated = false))
    }

    @Test
    fun `a locked reload plans default GPU with its own reason, before the kill guard, then CPU`() {
        val attempts = planEngineAttempts(
            BackendType.GPU, midGate, ActivationDataType.FLOAT32, midGate,
            float32PreviousInitDied = true, reducedPrecisionReason = "locked reload",
        )
        assertEquals(listOf(BackendType.GPU to null, BackendType.CPU to null), attempts.map { it.backend to it.activation })
        assertEquals("locked reload", attempts.first().reason)
        assertEquals(EngineInitReason.LOCKED_RELOAD, attempts.first().initReason(ramGated = false))
        // A forced precision is a developer choice, as with the kill guard.
        val forced = planGpuAttempts(midGate, ActivationDataType.FLOAT32, midGate, debugOverride = true, reducedPrecisionReason = "locked reload")
        assertEquals(ActivationDataType.FLOAT32, forced.first().activation)
    }

    @Test
    fun `debug override wins over the kill guard`() {
        val attempts = planGpuAttempts(
            enoughForFloat32,
            ActivationDataType.FLOAT32,
            debugOverride = true,
            float32PreviousInitDied = true,
        )

        assertEquals(
            listOf(BackendType.GPU to ActivationDataType.FLOAT32, BackendType.GPU to null),
            attempts.map { it.backend to it.activation },
        )
        assertEquals(listOf("debug_override", "default precision after float32 failure"), attempts.map { it.reason })
    }
}
