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
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModelSettingsViewModelDraftTest {

    private val testDispatcher = StandardTestDispatcher()
    private val downloadStates = MutableStateFlow<Map<KernelModel, DownloadState>>(emptyMap())
    private val downloadSources = MutableStateFlow<Map<KernelModel, DownloadSource>>(emptyMap())
    private val downloadManager: ModelDownloadManager = mockk()
    private val repository: ModelSettingsRepository = mockk()
    private val hardwareProfileDetector: HardwareProfileDetector = mockk {
        every { profile } returns HardwareProfile(
            tier = HardwareTier.FLAGSHIP,
            totalRamBytes = 12L * 1024 * 1024 * 1024,
            socManufacturer = "",
            socModel = "",
            recommendedBackend = BackendType.GPU,
            recommendedMaxTokens = recommendedMaxTokensFor(HardwareTier.FLAGSHIP),
        )
    }

    private val e2b = entity(ModelSettingsViewModel.MODEL_ID_E2B, contextWindowSize = 8000)
    private val e4b = entity(ModelSettingsViewModel.MODEL_ID_E4B, contextWindowSize = 8000)

    private lateinit var viewModel: ModelSettingsViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        every { downloadManager.downloadStates } returns downloadStates
        every { downloadManager.downloadSources } returns downloadSources
        coEvery { repository.getSettings(ModelSettingsViewModel.MODEL_ID_E2B) } returns e2b
        coEvery { repository.getSettings(ModelSettingsViewModel.MODEL_ID_E4B) } returns e4b
        coEvery { repository.saveSettings(any()) } returns Unit
        viewModel = ModelSettingsViewModel(downloadManager, repository, hardwareProfileDetector)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `freshly loaded settings have no unsaved changes`() = runTest(testDispatcher) {
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
    }

    @Test
    fun `a draft change enables unsaved changes`() = runTest(testDispatcher) {
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.updateE4bSettings(e4b.copy(contextWindowSize = 4000))

        assertTrue(viewModel.uiState.value.hasUnsavedChanges)
    }

    @Test
    fun `draft back at the persisted value clears unsaved changes`() = runTest(testDispatcher) {
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.updateE4bSettings(e4b.copy(contextWindowSize = 4000))

        viewModel.updateE4bSettings(e4b)

        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
    }

    @Test
    fun `cancel reverts the draft and clears unsaved changes`() = runTest(testDispatcher) {
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.updateE4bSettings(e4b.copy(contextWindowSize = 4000))

        viewModel.cancelChanges()

        assertEquals(e4b, viewModel.uiState.value.e4bSettings)
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
    }

    @Test
    fun `save persists the typed draft and clears unsaved changes`() = runTest(testDispatcher) {
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.updateE4bSettings(e4b.copy(contextWindowSize = 4000))
        var saved = false

        viewModel.saveSettings { saved = true }
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(saved)
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
        coVerify { repository.saveSettings(e4b.copy(contextWindowSize = 4000)) }
    }

    @Test
    fun `reset to defaults replaces the typed draft and persists the defaults`() = runTest(testDispatcher) {
        testDispatcher.scheduler.advanceUntilIdle()
        val defaults = e4b.copy(contextWindowSize = 7000)
        coEvery { repository.resetToDefaults(ModelSettingsViewModel.MODEL_ID_E4B) } returns defaults
        viewModel.updateE4bSettings(e4b.copy(contextWindowSize = 4000))

        viewModel.resetE4bToDefaults()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(defaults, viewModel.uiState.value.e4bSettings)
        assertFalse(viewModel.uiState.value.hasUnsavedChanges)
    }

    private fun entity(modelId: String, contextWindowSize: Int) = ModelSettingsEntity(
        modelId = modelId,
        contextWindowSize = contextWindowSize,
        temperature = 1.0f,
        topP = 0.95f,
        topK = 64,
    )
}
