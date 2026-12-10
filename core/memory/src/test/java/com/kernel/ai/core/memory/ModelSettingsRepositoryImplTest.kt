package com.kernel.ai.core.memory

import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.hardware.HardwareProfile
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.memory.dao.ModelSettingsDao
import com.kernel.ai.core.memory.entity.ModelSettingsEntity
import com.kernel.ai.core.memory.repository.ModelSettingsRepositoryImpl
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ModelSettingsRepositoryImplTest {
    private val dao = mockk<ModelSettingsDao>()
    private val hardwareProfileDetector = mockk<HardwareProfileDetector>()
    private val flagshipProfile = HardwareProfile(
        tier = HardwareTier.FLAGSHIP,
        totalRamBytes = 12L * 1024 * 1024 * 1024,
        socManufacturer = "Qualcomm",
        socModel = "SM8550",
        recommendedBackend = BackendType.GPU,
    )
    private val midRangeProfile = flagshipProfile.copy(
        tier = HardwareTier.MID_RANGE,
        totalRamBytes = 8L * 1024 * 1024 * 1024,
    )

    private lateinit var repository: ModelSettingsRepositoryImpl

    @BeforeEach
    fun setUp() {
        every { hardwareProfileDetector.profile } returns flagshipProfile
        repository = ModelSettingsRepositoryImpl(dao, hardwareProfileDetector)
    }

    @Test
    fun `ModelSettingsEntity enables speculative decoding by default`() {
        val settings = ModelSettingsEntity(
            modelId = "gemma_4_e4b",
            contextWindowSize = 8192,
            temperature = 1.0f,
            topP = 0.95f,
        )

        assertTrue(settings.speculativeDecodingEnabled)
    }

    @Test
    fun `getSettings keeps thinking enabled by default on flagship`() = runTest {
        coEvery { dao.getSettings("gemma_4_e4b") } returns null

        val settings = repository.getSettings("gemma_4_e4b")

        assertTrue(settings.speculativeDecodingEnabled)
        assertTrue(settings.showThinkingProcess)
        assertEquals(7_000, settings.contextWindowSize)
        coVerify(exactly = 0) { dao.upsertSettings(any()) }
    }

    @Test
    fun `getSettings disables thinking by default on mid range`() = runTest {
        every { hardwareProfileDetector.profile } returns midRangeProfile
        coEvery { dao.getSettings("gemma_4_e2b") } returns null

        val settings = repository.getSettings("gemma_4_e2b")

        assertFalse(settings.showThinkingProcess)
        assertEquals(7_000, settings.contextWindowSize)
        coVerify(exactly = 0) { dao.upsertSettings(any()) }
    }

    @Test
    fun `defaultSettings returns tier-aware thinking defaults without touching saved settings`() {
        val lowPowerProfile = midRangeProfile.copy(tier = HardwareTier.LOW_POWER)
        for ((profile, expectedThinking) in listOf(lowPowerProfile to false, midRangeProfile to false, flagshipProfile to true)) {
            every { hardwareProfileDetector.profile } returns profile

            val defaults = repository.defaultSettings("gemma_4")

            assertEquals(expectedThinking, defaults.showThinkingProcess)
        }

        coVerify(exactly = 0) { dao.getSettings(any()) }
        coVerify(exactly = 0) { dao.upsertSettings(any()) }
    }

    @Test
    fun `default context window is the tier cap, per model on FLAGSHIP`() {
        every { hardwareProfileDetector.profile } returns flagshipProfile
        assertEquals(7_000, repository.defaultSettings("gemma_4_e4b").contextWindowSize)
        assertEquals(8_000, repository.defaultSettings("gemma_4_e2b").contextWindowSize)
        every { hardwareProfileDetector.profile } returns midRangeProfile
        assertEquals(7_000, repository.defaultSettings("gemma_4_e2b").contextWindowSize)
        every { hardwareProfileDetector.profile } returns midRangeProfile.copy(tier = HardwareTier.LOW_POWER)
        assertEquals(4_000, repository.defaultSettings("gemma_4_e2b").contextWindowSize)
    }

    @Test
    fun `resetToDefaults on FLAGSHIP writes the per-model cap`() = runTest {
        every { hardwareProfileDetector.profile } returns flagshipProfile
        coEvery { dao.upsertSettings(any()) } just Runs
        assertEquals(7_000, repository.resetToDefaults("gemma_4_e4b").contextWindowSize)
        assertEquals(8_000, repository.resetToDefaults("gemma_4_e2b").contextWindowSize)
        coVerify { dao.upsertSettings(match { it.modelId == "gemma_4_e4b" && it.contextWindowSize == 7_000 }) }
        coVerify { dao.upsertSettings(match { it.modelId == "gemma_4_e2b" && it.contextWindowSize == 8_000 }) }
    }

    @Test
    fun `getSettings preserves saved thinking choice regardless of hardware tier`() = runTest {
        for (profile in listOf(midRangeProfile, flagshipProfile)) {
            every { hardwareProfileDetector.profile } returns profile
            for (thinkingEnabled in listOf(false, true)) {
                val modelId = "${profile.tier}_$thinkingEnabled"
                val saved = ModelSettingsEntity(
                    modelId = modelId,
                    contextWindowSize = 4096,
                    temperature = 1.0f,
                    topP = 0.95f,
                    showThinkingProcess = thinkingEnabled,
                )
                coEvery { dao.getSettings(modelId) } returns saved

                assertEquals(saved, repository.getSettings(modelId))
            }
        }
        coVerify(exactly = 0) { dao.upsertSettings(any()) }
    }

    @Test
    fun `getSettings resets a stored 1000 window to the LOW_POWER default (#2426)`() = runTest {
        every { hardwareProfileDetector.profile } returns midRangeProfile.copy(tier = HardwareTier.LOW_POWER)
        val saved = ModelSettingsEntity(modelId = "gemma_4_e2b", contextWindowSize = 1_000, temperature = 1.0f, topP = 0.95f)
        coEvery { dao.getSettings("gemma_4_e2b") } returns saved
        coEvery { dao.upsertSettings(any()) } just Runs

        val settings = repository.getSettings("gemma_4_e2b")

        assertEquals(4_000, settings.contextWindowSize)
        assertEquals(saved.copy(contextWindowSize = 4_000), settings)
        coVerify(exactly = 1) { dao.upsertSettings(settings) }
    }

    @Test
    fun `getSettings keeps a stored 1000 window off LOW_POWER and a stored 4000 window on LOW_POWER (#2426)`() = runTest {
        every { hardwareProfileDetector.profile } returns midRangeProfile
        val midSaved = ModelSettingsEntity(modelId = "mid", contextWindowSize = 1_000, temperature = 1.0f, topP = 0.95f)
        coEvery { dao.getSettings("mid") } returns midSaved
        assertEquals(midSaved, repository.getSettings("mid"))

        every { hardwareProfileDetector.profile } returns midRangeProfile.copy(tier = HardwareTier.LOW_POWER)
        val lowSaved = midSaved.copy(modelId = "low", contextWindowSize = 4_000)
        coEvery { dao.getSettings("low") } returns lowSaved
        assertEquals(lowSaved, repository.getSettings("low"))
        coVerify(exactly = 0) { dao.upsertSettings(any()) }
    }

    @Test
    fun `resetToDefaults persists speculative decoding as enabled`() = runTest {
        val persisted = slot<ModelSettingsEntity>()
        coEvery { dao.upsertSettings(capture(persisted)) } just Runs

        val settings = repository.resetToDefaults("gemma_4_e4b")

        assertTrue(settings.speculativeDecodingEnabled)
        assertEquals(settings, persisted.captured)
        coVerify(exactly = 1) { dao.upsertSettings(settings) }
    }
}
