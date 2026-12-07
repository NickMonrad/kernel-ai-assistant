package com.kernel.ai.feature.settings

import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.download.DownloadSource
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.inference.hardware.HardwareProfile
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.inference.hardware.recommendedMaxTokensFor
import com.kernel.ai.core.memory.entity.ModelSettingsEntity
import com.kernel.ai.core.memory.repository.ModelSettingsRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The Settings ViewModel exposes the tier cap and leaves saved values above it untouched (#2403). */
@OptIn(ExperimentalCoroutinesApi::class)
class ModelSettingsTierCapViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val downloadManager: ModelDownloadManager = mockk()
    private val repository: ModelSettingsRepository = mockk()
    private val hardwareProfileDetector: HardwareProfileDetector = mockk()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        every { downloadManager.downloadStates } returns MutableStateFlow<Map<KernelModel, DownloadState>>(emptyMap())
        every { downloadManager.downloadSources } returns MutableStateFlow<Map<KernelModel, DownloadSource>>(emptyMap())
        every { hardwareProfileDetector.profile } returns HardwareProfile(
            tier = HardwareTier.FLAGSHIP,
            totalRamBytes = 12L * 1024 * 1024 * 1024,
            socManufacturer = "",
            socModel = "",
            recommendedBackend = BackendType.GPU,
            recommendedMaxTokens = recommendedMaxTokensFor(HardwareTier.FLAGSHIP),
        )
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `uiState carries the tier cap and keeps a saved value above it`() = runTest(testDispatcher) {
        val saved = entity(ModelSettingsViewModel.MODEL_ID_E2B, contextWindowSize = 32_000)
        coEvery { repository.getSettings(ModelSettingsViewModel.MODEL_ID_E2B) } returns saved
        coEvery { repository.getSettings(ModelSettingsViewModel.MODEL_ID_E4B) } returns
            entity(ModelSettingsViewModel.MODEL_ID_E4B, contextWindowSize = 8_000)

        val viewModel = ModelSettingsViewModel(downloadManager, repository, hardwareProfileDetector)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(recommendedMaxTokensFor(HardwareTier.FLAGSHIP), state.tierContextCapTokens)
        assertEquals(32_000, state.e2bSettings?.contextWindowSize)
        assertEquals(32_000, state.persistedE2b?.contextWindowSize)
    }

    private fun entity(modelId: String, contextWindowSize: Int) = ModelSettingsEntity(
        modelId = modelId,
        contextWindowSize = contextWindowSize,
        temperature = 1.0f,
        topP = 0.95f,
        topK = 64,
    )
}
