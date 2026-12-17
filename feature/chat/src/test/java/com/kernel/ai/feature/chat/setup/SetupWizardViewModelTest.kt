package com.kernel.ai.feature.chat.setup

import androidx.lifecycle.SavedStateHandle
import com.kernel.ai.core.inference.download.DownloadNetworkChoice
import com.kernel.ai.core.inference.download.DownloadSource
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.inference.prefs.DownloadNetworkPreferences
import com.kernel.ai.core.inference.setup.SetupStep
import com.kernel.ai.core.inference.setup.SetupWizardPreferences
import com.kernel.ai.core.inference.setup.SetupWizardProgress
import com.kernel.ai.core.voice.Asr4AllInstall
import com.kernel.ai.core.voice.asr4all.Asr4AllSize
import com.kernel.ai.core.voice.kokoro.KokoroSetup
import com.kernel.ai.core.voice.kokoro.KokoroSpeedCheckCache
import com.kernel.ai.core.voice.kokoro.KokoroVoice
import com.kernel.ai.core.voice.kokoro.KokoroVoiceOutputController
import com.kernel.ai.core.inference.terms.TERMS_VERSION
import com.kernel.ai.core.inference.terms.TermsAcceptancePreferences
import com.kernel.ai.core.inference.terms.TermsAcceptanceSource
import com.kernel.ai.core.inference.terms.TermsAcceptanceRecord
import com.kernel.ai.core.voice.InflectMicroSetup
import com.kernel.ai.core.voice.PiperVoiceSetup
import com.kernel.ai.core.voice.SherpaPiperVoice
import com.kernel.ai.core.voice.SherpaVoicePackDownloadManager
import com.kernel.ai.core.voice.VoiceDefaultsProvisioner
import com.kernel.ai.core.voice.wakeVerifierKernelModels
import com.kernel.ai.core.voice.VoiceInputEngine
import com.kernel.ai.core.voice.VoiceInputPreferences
import com.kernel.ai.core.voice.VoiceOutputCopy
import com.kernel.ai.core.voice.VoiceOutputEngine
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoicePackDownloadState
import com.kernel.ai.core.voice.VoiceSpeakRequest
import com.kernel.ai.core.voice.WakeWordPreferences
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class SetupWizardViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val downloadManager: ModelDownloadManager = mockk(relaxed = true)
    private val downloadNetworkPreferences: DownloadNetworkPreferences = mockk(relaxed = true)
    private val setupWizardPreferences: SetupWizardPreferences = mockk(relaxed = true)
    private val voicePackDownloadManager: SherpaVoicePackDownloadManager = mockk(relaxed = true)
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk(relaxed = true)
    private val voiceInputPreferences: VoiceInputPreferences = mockk(relaxed = true)
    private val setupVoiceDevice: SetupVoiceDevice = mockk(relaxed = true)
    private val voiceDefaultsProvisioner: VoiceDefaultsProvisioner = mockk(relaxed = true)
    private val wakeWordPreferences: WakeWordPreferences = mockk(relaxed = true)
    private val platformReader: MakeYoursPlatformReader = mockk(relaxed = true)
    private val termsAcceptancePreferences: TermsAcceptancePreferences = mockk(relaxed = true)
    private val kokoroSpeedCheckCache: KokoroSpeedCheckCache = mockk(relaxed = true)
    private val kokoroVoiceOutputController: KokoroVoiceOutputController = mockk(relaxed = true)

    @BeforeEach
    fun setUp() {
        every { voiceOutputPreferences.selectedKokoroVoice } returns flowOf(KokoroVoice.EMMA)
        every { voiceOutputPreferences.selectedEngine } returns flowOf(VoiceOutputEngine.AndroidTts)
        coEvery { kokoroSpeedCheckCache.hasValidPass() } returns false
        every { voiceOutputPreferences.selectedSherpaVoice } returns flowOf(SherpaPiperVoice.CoriHigh)
        every { voicePackDownloadManager.downloadStates } returns kotlinx.coroutines.flow.MutableStateFlow(emptyMap())
        Dispatchers.setMain(dispatcher)
        every { setupWizardPreferences.progress } returns flowOf(SetupWizardProgress(decided = true, completed = false))
        every { voicePackDownloadManager.downloadStates } returns MutableStateFlow(emptyMap())
        every { downloadNetworkPreferences.choice } returns flowOf(null)
        coEvery { downloadManager.plannedFirstRunModels() } returns emptyList()
        // Fresh install: nothing stored for speech input or output.
        coEvery { voiceInputPreferences.hasStoredEngine() } returns false
        coEvery { voiceOutputPreferences.hasStoredEngine() } returns false
        every { wakeWordPreferences.heyJandalEnabled } returns flowOf(false)
        every { voiceInputPreferences.selectedEngine } returns flowOf(VoiceInputEngine.Auto)
        every { voiceInputPreferences.allowOnlineSpeechFallback } returns flowOf(false)
        every { voiceInputPreferences.asr4allSize } returns flowOf(Asr4AllSize.M)
        every { downloadManager.downloadStates } returns MutableStateFlow(emptyMap())
        every { setupVoiceDevice.inflectEligible() } returns false
        // Most of this suite exercises the full debug speech stack. Release-only gating has focused tests below.
        every { setupVoiceDevice.isReleaseBuild() } returns false
        coEvery { platformReader.read() } returns MakeYoursPlatform(
            hasMicrophone = true,
            micGranted = true,
            wakeModelAvailable = true,
            assistantRoleAvailable = true,
            assistantRoleHeld = true,
        )
        every { termsAcceptancePreferences.record } returns flowOf(TermsAcceptanceRecord(acceptedVersion = TERMS_VERSION))
        device(nativeReady = true, hasTts = true, tier = HardwareTier.FLAGSHIP)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun device(nativeReady: Boolean, hasTts: Boolean, tier: HardwareTier) {
        coEvery { setupVoiceDevice.androidNativeInputReady() } returns nativeReady
        every { setupVoiceDevice.hasSystemTtsEngine() } returns hasTts
        every { setupVoiceDevice.hardwareTier() } returns tier
    }

    /** Stores a speech input choice as an earlier run would have. */
    private fun storedInput(engine: VoiceInputEngine) {
        coEvery { voiceInputPreferences.hasStoredEngine() } returns true
        every { voiceInputPreferences.selectedEngine } returns flowOf(engine)
    }

    /** Stores a speech output choice as an earlier run would have. */
    private fun storedOutput(engine: VoiceOutputEngine) {
        coEvery { voiceOutputPreferences.hasStoredEngine() } returns true
        every { voiceOutputPreferences.selectedEngine } returns flowOf(engine)
    }

    private fun viewModel(handle: SavedStateHandle = SavedStateHandle()): SetupWizardViewModel =
        SetupWizardViewModel(
            downloadManager = downloadManager,
            downloadNetworkPreferences = downloadNetworkPreferences,
            setupWizardPreferences = setupWizardPreferences,
            voicePackDownloadManager = voicePackDownloadManager,
            voiceOutputPreferences = voiceOutputPreferences,
            voiceInputPreferences = voiceInputPreferences,
            piperVoiceSetup = PiperVoiceSetup(voiceOutputPreferences, voicePackDownloadManager),
            setupVoiceDevice = setupVoiceDevice,
            voiceDefaultsProvisioner = voiceDefaultsProvisioner,
            wakeWordPreferences = wakeWordPreferences,
            platformReader = platformReader,
            termsAcceptancePreferences = termsAcceptancePreferences,
            kokoroSpeedCheckCache = kokoroSpeedCheckCache,
            kokoroVoiceOutputController = kokoroVoiceOutputController,
            savedStateHandle = handle,
        )

    /** Loads the wizard and moves it from the first step to the speech step. */
    private fun SetupWizardViewModel.atSpeechStep() {
        dispatcher.scheduler.advanceUntilIdle()
        onContinue {}
        dispatcher.scheduler.advanceUntilIdle()
    }

    /** Loads the wizard and moves it to the download step. */
    private fun SetupWizardViewModel.atDownloadStep() {
        atSpeechStep()
        onContinue {}
        dispatcher.scheduler.advanceUntilIdle()
    }

    // ── Skip ─────────────────────────────────────────────────────────────────────

    @Test
    fun `skipping with no saved choice saves Wi-Fi only so models still download`() {
        var done = false

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        vm.onSkip { done = true }
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { downloadNetworkPreferences.setChoice(DownloadNetworkChoice.WIFI_ONLY) }
        coVerify(exactly = 1) { setupWizardPreferences.markCompleted() }
        assertTrue(done)
    }

    @Test
    fun `skipping keeps an explicit earlier download choice`() {
        every { downloadNetworkPreferences.choice } returns flowOf(DownloadNetworkChoice.MOBILE_DATA_ALLOWED)

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        vm.onSkip {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { downloadNetworkPreferences.setChoice(any()) }
        coVerify(exactly = 1) { setupWizardPreferences.markCompleted() }
    }

    @Test
    fun `skipping a re-run writes no speech or network choice and starts no voice`() {
        every { downloadNetworkPreferences.choice } returns flowOf(DownloadNetworkChoice.WIFI_ONLY)
        storedInput(VoiceInputEngine.SherpaParaformer)
        storedOutput(VoiceOutputEngine.AndroidTts)
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        vm.onSkip {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { voiceInputPreferences.setSelectedEngine(any()) }
        coVerify(exactly = 0) { voiceOutputPreferences.setSelectedEngine(any()) }
        coVerify(exactly = 0) { downloadNetworkPreferences.setChoice(any()) }
        verify(exactly = 0) { voicePackDownloadManager.startDownload(any(), any(), any(), any()) }
        coVerify(exactly = 1) { setupWizardPreferences.markCompleted() }
    }

    @Test
    fun `skipping after choosing Cori saves it and starts no download`() {
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onOutputSelected(VoiceOutputEngine.SherpaExperimental)

        vm.onSkip {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.SherpaExperimental) }
        verify(exactly = 0) { voicePackDownloadManager.startDownload(any(), any(), any(), any()) }
    }

    @Test
    fun `skipping queues no speech input model, even for Automatic`() {
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onInputSelected(VoiceInputEngine.Auto)

        vm.onSkip {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { voiceDefaultsProvisioner.queueSpeechInput(any()) }
    }

    @Test
    fun `skipping saves the speech choices made so far`() {
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onInputSelected(VoiceInputEngine.AndroidNative)
        vm.onOutputSelected(VoiceOutputEngine.AndroidTts)

        vm.onSkip {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { voiceInputPreferences.setSelectedEngine(VoiceInputEngine.AndroidNative) }
        coVerify(exactly = 1) { voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.AndroidTts) }
    }

    // ── Process death and re-run ─────────────────────────────────────────────────

    @Test
    fun `a selection not yet saved survives process death through SavedStateHandle`() {
        val handle = SavedStateHandle()
        val before = viewModel(handle)
        dispatcher.scheduler.advanceUntilIdle()
        before.onChoiceSelected(DownloadNetworkChoice.MOBILE_DATA_ALLOWED)
        before.onInputSelected(VoiceInputEngine.AndroidNative)

        val restored = viewModel(handle)
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(DownloadNetworkChoice.MOBILE_DATA_ALLOWED, restored.uiState.value.choice)
        assertFalse(restored.uiState.value.choiceRecorded)
        assertEquals(VoiceInputEngine.AndroidNative, restored.uiState.value.inputEngine)
    }

    @Test
    fun `an output selected but not saved is restored after process death`() {
        storedOutput(VoiceOutputEngine.SherpaExperimental)
        val handle = SavedStateHandle()
        val before = viewModel(handle)
        dispatcher.scheduler.advanceUntilIdle()
        before.onOutputSelected(VoiceOutputEngine.AndroidTts)

        val restored = viewModel(handle)
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputEngine.AndroidTts, restored.uiState.value.outputEngine)
        assertEquals(emptyList<SherpaPiperVoice>(), restored.uiState.value.plannedVoices)
    }

    @Test
    fun `a saved choice is shown as recorded and preselected`() {
        every { downloadNetworkPreferences.choice } returns flowOf(DownloadNetworkChoice.MOBILE_DATA_ALLOWED)

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(DownloadNetworkChoice.MOBILE_DATA_ALLOWED, vm.uiState.value.choice)
        assertTrue(vm.uiState.value.choiceRecorded)
    }

    @Test
    fun `a voice pack already on disk is not in the planned voices`() {
        every { downloadNetworkPreferences.choice } returns flowOf(DownloadNetworkChoice.WIFI_ONLY)
        every { voicePackDownloadManager.downloadStates } returns MutableStateFlow(
            mapOf(SherpaPiperVoice.CoriHigh to VoicePackDownloadState.Downloaded("/cori")),
        )

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(emptyList<SherpaPiperVoice>(), vm.uiState.value.plannedVoices)
    }

    // ── Stored choices are kept unless the user changes them (#1868 review B1) ───

    @Test
    fun `a stored Android voice on a flagship phone stays and Finish writes nothing`() {
        storedOutput(VoiceOutputEngine.AndroidTts)
        val vm = viewModel()
        vm.atDownloadStep()
        assertEquals(VoiceOutputEngine.AndroidTts, vm.uiState.value.outputEngine)

        vm.onContinue {}
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { voiceOutputPreferences.setSelectedEngine(any()) }
        verify(exactly = 0) { voicePackDownloadManager.startDownload(any(), any(), any(), any()) }
    }

    @Test
    fun `a stored Android voice on a mid-range phone stays, not replaced by Cori`() {
        storedOutput(VoiceOutputEngine.AndroidTts)
        device(nativeReady = true, hasTts = true, tier = HardwareTier.MID_RANGE)

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputEngine.AndroidTts, vm.uiState.value.outputEngine)
        assertEquals(emptyList<SherpaPiperVoice>(), vm.uiState.value.plannedVoices)
    }

    @Test
    fun `a low-power phone keeps Android TTS as its default output`() {
        storedOutput(VoiceOutputEngine.AndroidTts)
        device(nativeReady = true, hasTts = true, tier = HardwareTier.LOW_POWER)

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputEngine.AndroidTts, vm.uiState.value.outputEngine)
        assertEquals(emptyList<SherpaPiperVoice>(), vm.uiState.value.plannedVoices)
    }

    @Test
    fun `a stored Sherpa input that is not offered stays, shows nothing selected, and Finish keeps it`() {
        storedInput(VoiceInputEngine.SherpaParaformer)
        val vm = viewModel()
        vm.atDownloadStep()

        assertNull(vm.uiState.value.inputEngine)

        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { voiceInputPreferences.setSelectedEngine(any()) }
    }

    @Test
    fun `a stored output that is no longer offered stays unwritten and highlights nothing`() {
        storedOutput(VoiceOutputEngine.AndroidTts)
        device(nativeReady = true, hasTts = false, tier = HardwareTier.FLAGSHIP)

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertNull(vm.uiState.value.outputEngine)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 0) { voiceOutputPreferences.setSelectedEngine(any()) }
    }

    @Test
    fun `choosing Cori on a re-run saves it and starts the download after consent`() {
        storedOutput(VoiceOutputEngine.AndroidTts)
        every { downloadNetworkPreferences.choice } returns flowOf(DownloadNetworkChoice.WIFI_ONLY)
        val vm = viewModel()
        vm.atDownloadStep()
        vm.onOutputSelected(VoiceOutputEngine.SherpaExperimental)

        vm.onContinue {}
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerifyOrder {
            voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.SherpaExperimental)
            voicePackDownloadManager.startDownload(SherpaPiperVoice.CoriHigh)
        }
    }

    // ── Speech options by device capability (#1855 part 2) ──────────────────────

    @Test
    fun `release offers Automatic and asr4all input, never Sherpa STT, with Piper, Kokoro and Android TTS output`() {
        every { setupVoiceDevice.isReleaseBuild() } returns true

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf(VoiceInputEngine.Auto, VoiceInputEngine.Asr4all, VoiceInputEngine.AndroidNative), vm.uiState.value.inputOptions)
        assertEquals(VoiceInputEngine.Auto, vm.uiState.value.inputEngine)
        assertTrue(VoiceOutputEngine.SherpaExperimental in vm.uiState.value.outputOptions)
        assertTrue(VoiceOutputEngine.AndroidTts in vm.uiState.value.outputOptions)
        assertTrue(VoiceOutputEngine.KokoroExperimental in vm.uiState.value.outputOptions)
        assertEquals(listOf(SherpaPiperVoice.CoriHigh), vm.uiState.value.plannedVoices)
        assertEquals(verifierBytes, vm.uiState.value.heyJandalExtraBytes)
        val coriBytes = SherpaPiperVoice.CoriHigh.approxDownloadBytes
        val inflectBytes = InflectMicroSetup.kernelModels().sumOf { it.approxSizeBytes } + coriBytes
        assertEquals(coriBytes, vm.uiState.value.outputSizes[VoiceOutputEngine.SherpaExperimental])
        assertEquals(inflectBytes, vm.uiState.value.outputSizes[VoiceOutputEngine.InflectMicroExperimental])

        vm.atDownloadStep()
        vm.onContinue {}
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { voiceDefaultsProvisioner.queueSpeechInput(VoiceInputEngine.Auto) }
        verify(exactly = 0) { downloadManager.startDownload(any(), any(), any(), any()) }
    }

    @Test
    fun `debug on a phone without platform speech offers Automatic and local voices`() {
        device(nativeReady = false, hasTts = false, tier = HardwareTier.FLAGSHIP)

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf(VoiceInputEngine.Auto, VoiceInputEngine.Asr4all), vm.uiState.value.inputOptions)
        assertEquals(
            listOf(VoiceOutputEngine.SherpaExperimental, VoiceOutputEngine.InflectMicroExperimental, VoiceOutputEngine.KokoroExperimental),
            vm.uiState.value.outputOptions,
        )
        assertTrue(vm.uiState.value.inputReason != null)
    }

    @Test
    fun `a phone where Android's listener is ready offers both inputs and no reason`() {
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf(VoiceInputEngine.Auto, VoiceInputEngine.Asr4all, VoiceInputEngine.AndroidNative), vm.uiState.value.inputOptions)
        assertEquals(null, vm.uiState.value.inputReason)
        assertEquals(
            listOf(
                VoiceOutputEngine.SherpaExperimental,
                VoiceOutputEngine.InflectMicroExperimental,
                VoiceOutputEngine.KokoroExperimental,
                VoiceOutputEngine.AndroidTts,
            ),
            vm.uiState.value.outputOptions,
        )
    }

    // ── Defaults ─────────────────────────────────────────────────────────────────

    @Test
    fun `defaults are Automatic input and the tier output on a fresh install`() {
        device(nativeReady = true, hasTts = true, tier = HardwareTier.MID_RANGE)

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceInputEngine.Auto, vm.uiState.value.inputEngine)
        assertEquals(VoiceOutputEngine.SherpaExperimental, vm.uiState.value.outputEngine)
    }

    @Test
    fun `a fresh install writes the defaults on Finish`() {
        val vm = viewModel()
        vm.atDownloadStep()

        vm.onContinue {}
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { voiceInputPreferences.setSelectedEngine(VoiceInputEngine.Auto) }
        coVerify(exactly = 1) { voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.SherpaExperimental) }
    }

    @Test
    fun `a stored choice Automatic-only device no longer offers stays off the list`() {
        storedInput(VoiceInputEngine.AndroidNative)
        device(nativeReady = false, hasTts = true, tier = HardwareTier.FLAGSHIP)

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf(VoiceInputEngine.Auto, VoiceInputEngine.Asr4all), vm.uiState.value.inputOptions)
        assertNull(vm.uiState.value.inputEngine)
    }

    @Test
    fun `choosing Android TTS removes Cori from the planned voices`() {
        val vm = viewModel()
        vm.atDownloadStep()
        assertEquals(listOf(SherpaPiperVoice.CoriHigh), vm.uiState.value.plannedVoices)

        vm.onOutputSelected(VoiceOutputEngine.AndroidTts)

        assertEquals(emptyList<SherpaPiperVoice>(), vm.uiState.value.plannedVoices)
    }

    // ── Current engines, asr4all state and Kokoro pick (#2173) ───────────────────

    @Test
    fun `a stored input setup does not list gets its own Current card and no listed input is selected`() {
        device(nativeReady = false, hasTts = true, tier = HardwareTier.FLAGSHIP)
        storedInput(VoiceInputEngine.AndroidNative)

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceInputEngine.AndroidNative, vm.uiState.value.extraInputEngine)
        assertNull(vm.uiState.value.inputEngine)
    }

    @Test
    fun `a stored output setup does not list gets its own Current card`() {
        every { setupVoiceDevice.isReleaseBuild() } returns true
        storedOutput(VoiceOutputEngine.InflectMicroExperimental)

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputEngine.InflectMicroExperimental, vm.uiState.value.extraOutputEngine)
        assertNull(vm.uiState.value.outputEngine)
    }

    @Test
    fun `a stored output setup lists has no Current card`() {
        storedOutput(VoiceOutputEngine.SherpaExperimental)

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertNull(vm.uiState.value.extraOutputEngine)
        assertEquals(VoiceOutputEngine.SherpaExperimental, vm.uiState.value.outputEngine)
    }

    @Test
    fun `the asr4all card shows its size and Not downloaded when no file is on disk`() {
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(Asr4AllSize.M, vm.uiState.value.asr4allSize)
        assertEquals(Asr4AllInstall.models(Asr4AllSize.M).sumOf { it.approxSizeBytes }, vm.uiState.value.asr4allBytes)
        assertFalse(vm.uiState.value.asr4allDownloaded)
    }

    @Test
    fun `the asr4all card shows Downloaded when every file of its size is on disk`() {
        every { downloadManager.downloadStates } returns MutableStateFlow(
            Asr4AllInstall.models(Asr4AllSize.M).associateWith { DownloadState.Downloaded("/models/asr4all") },
        )

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.asr4allDownloaded)
    }

    @Test
    fun `picking Kokoro keeps the stored voice, sets the pending check and queues the pack`() {
        storedOutput(VoiceOutputEngine.AndroidTts)
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onOutputSelected(VoiceOutputEngine.KokoroExperimental)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        vm.finishFromDownloadStep()

        coVerify(exactly = 1) { voiceOutputPreferences.setPendingKokoroCheck(true) }
        coVerify(exactly = 0) { voiceOutputPreferences.setSelectedEngine(any()) }
        verify(atLeast = 1) { downloadManager.startDownload(any(), any(), any(), any()) }
    }

    @Test
    fun `picking Kokoro on a fresh install saves the tier default until the check passes`() {
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onOutputSelected(VoiceOutputEngine.KokoroExperimental)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        vm.finishFromDownloadStep()

        coVerify(exactly = 1) { voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.SherpaExperimental) }
        coVerify(exactly = 0) { voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.KokoroExperimental) }
        coVerify(exactly = 1) { voiceOutputPreferences.setPendingKokoroCheck(true) }
    }

    @Test
    fun `choosing Cori after Kokoro clears the pending check`() {
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onOutputSelected(VoiceOutputEngine.KokoroExperimental)
        vm.onOutputSelected(VoiceOutputEngine.SherpaExperimental)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        vm.finishFromDownloadStep()

        coVerify(exactly = 1) { voiceOutputPreferences.setPendingKokoroCheck(false) }
        coVerify(exactly = 0) { voiceOutputPreferences.setPendingKokoroCheck(true) }
    }

    // ── Online speech switch and Inflect Micro (#1936) ───────────────────────────

    /** Loads, moves to the last step and taps Finish. */
    private fun SetupWizardViewModel.finishFromDownloadStep() {
        onContinue {}
        onContinue {}
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `the online switch starts at the stored value`() {
        every { voiceInputPreferences.allowOnlineSpeechFallback } returns flowOf(true)

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.allowOnlineSpeech)
    }

    @Test
    fun `an untouched online switch is not written on Finish or Skip`() {
        val finishing = viewModel()
        finishing.atDownloadStep()
        finishing.finishFromDownloadStep()
        viewModel().also { dispatcher.scheduler.advanceUntilIdle() }.onSkip {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { voiceInputPreferences.setAllowOnlineSpeechFallback(any()) }
    }

    @Test
    fun `a touched online switch is written on Finish`() {
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onOnlineSpeechChanged(true)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        vm.finishFromDownloadStep()

        coVerify(exactly = 1) { voiceInputPreferences.setAllowOnlineSpeechFallback(true) }
    }

    @Test
    fun `a touched online switch is written on Skip`() {
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onOnlineSpeechChanged(true)

        vm.onSkip {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { voiceInputPreferences.setAllowOnlineSpeechFallback(true) }
    }

    @Test
    fun `Back never writes the online switch`() {
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onOnlineSpeechChanged(true)

        vm.onBack {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { voiceInputPreferences.setAllowOnlineSpeechFallback(any()) }
    }

    @Test
    fun `debug builds offer Inflect Micro and Kokoro on any phone`() {
        every { setupVoiceDevice.isReleaseBuild() } returns false

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            listOf(VoiceOutputEngine.SherpaExperimental, VoiceOutputEngine.InflectMicroExperimental, VoiceOutputEngine.KokoroExperimental, VoiceOutputEngine.AndroidTts),
            vm.uiState.value.outputOptions,
        )
    }

    @Test
    fun `choosing Inflect plans its graph files and the Cori pack it needs`() {
        every { setupVoiceDevice.inflectEligible() } returns true
        val vm = viewModel()
        vm.atSpeechStep()

        vm.onOutputSelected(VoiceOutputEngine.InflectMicroExperimental)

        assertEquals(
            Asr4AllInstall.models(Asr4AllSize.M) + InflectMicroSetup.kernelModels(),
            vm.uiState.value.plannedModels,
        )
        assertEquals(listOf(SherpaPiperVoice.CoriHigh), vm.uiState.value.plannedVoices)
    }

    @Test
    fun `Inflect chosen is queued with the Cori pack on Finish, after the network choice`() {
        every { setupVoiceDevice.inflectEligible() } returns true
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onOutputSelected(VoiceOutputEngine.InflectMicroExperimental)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        vm.finishFromDownloadStep()

        // The pick leaves a pending background check; the engine is selected only when the check passes (#2494).
        coVerify { voiceOutputPreferences.setPendingInflectCheck(true) }
        coVerifyOrder {
            downloadNetworkPreferences.setChoice(DownloadNetworkChoice.WIFI_ONLY)
            downloadManager.startDownload(KernelModel.INFLECT_MICRO_DURATION, any(), any(), any())
            downloadManager.startDownload(KernelModel.INFLECT_MICRO_DECODE, any(), any(), any())
            voicePackDownloadManager.startDownload(SherpaPiperVoice.CoriHigh, any(), any(), any())
        }
    }

    @Test
    fun `Inflect chosen is queued with the Cori pack on Skip, after the network choice`() {
        every { setupVoiceDevice.inflectEligible() } returns true
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onOutputSelected(VoiceOutputEngine.InflectMicroExperimental)

        vm.onSkip {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerifyOrder {
            downloadNetworkPreferences.setChoice(DownloadNetworkChoice.WIFI_ONLY)
            downloadManager.startDownload(KernelModel.INFLECT_MICRO_DURATION, any(), any(), any())
            downloadManager.startDownload(KernelModel.INFLECT_MICRO_DECODE, any(), any(), any())
            voicePackDownloadManager.startDownload(SherpaPiperVoice.CoriHigh, any(), any(), any())
        }
    }

    @Test
    fun `a re-run welcome total is what the current choices still need, not the defaults`() {
        every { setupWizardPreferences.progress } returns flowOf(SetupWizardProgress(decided = true, completed = true))
        storedOutput(VoiceOutputEngine.AndroidTts)
        coEvery { downloadManager.plannedFirstRunModels() } returns listOf(KernelModel.GEMMA_4_E4B)

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.isRerun)
        assertEquals(KernelModel.GEMMA_4_E4B.approxSizeBytes + asr4allBytes, vm.uiState.value.welcomeTotalBytes)
    }

    // ── Hey Jandal download size (#1931) ─────────────────────────────────────────

    private val verifierBytes = wakeVerifierKernelModels().sumOf { it.approxSizeBytes }
    private val asr4allBytes = Asr4AllInstall.models(Asr4AllSize.M).sumOf { it.approxSizeBytes }

    @Test
    fun `Hey Jandal with Android's own listener and nothing downloaded adds the verifier`() {
        val vm = viewModel()
        vm.atSpeechStep()

        vm.onInputSelected(VoiceInputEngine.AndroidNative)

        assertEquals(verifierBytes, vm.uiState.value.heyJandalExtraBytes)
    }

    @Test
    fun `Hey Jandal with Automatic counts only the verifier when asr4all is already in the step 3 plan`() {
        coEvery { downloadManager.plannedFirstRunModels() } returns emptyList()

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(Asr4AllInstall.models(Asr4AllSize.M), vm.uiState.value.plannedModels)
        assertEquals(verifierBytes, vm.uiState.value.heyJandalExtraBytes)
    }

    @Test
    fun `Hey Jandal adds nothing when every file is already downloaded`() {
        every { downloadManager.downloadStates } returns MutableStateFlow(
            KernelModel.entries.associateWith { DownloadState.Downloaded("/models/${it.fileName}") as DownloadState },
        )
        val vm = viewModel()
        vm.atSpeechStep()

        vm.onInputSelected(VoiceInputEngine.AndroidNative)

        assertEquals(0L, vm.uiState.value.heyJandalExtraBytes)
    }

    @Test
    fun `a first-run welcome total uses the default plan, including Cori`() {
        coEvery { downloadManager.plannedFirstRunModels() } returns listOf(KernelModel.GEMMA_4_E4B)

        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.uiState.value.isRerun)
        assertEquals(
            KernelModel.GEMMA_4_E4B.approxSizeBytes + SherpaPiperVoice.CoriHigh.approxDownloadBytes + asr4allBytes,
            vm.uiState.value.welcomeTotalBytes,
        )
    }

    // ── asr4all files follow the speech input (#1855 part 2 review S1) ──────────

    @Test
    fun `the plan counts the stored asr4all size only where the tier offers it`() {
        every { voiceInputPreferences.asr4allSize } returns flowOf(Asr4AllSize.L)
        val flagship = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(Asr4AllInstall.models(Asr4AllSize.L), flagship.uiState.value.plannedModels)

        device(nativeReady = true, hasTts = true, tier = HardwareTier.LOW_POWER)
        val lowPower = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(Asr4AllInstall.models(Asr4AllSize.M), lowPower.uiState.value.plannedModels)
    }

    @Test
    fun `asr4all files are planned for Automatic and dropped for Android's listener`() {
        val asr4all = Asr4AllInstall.models(Asr4AllSize.M)
        val other = KernelModel.entries.first { it !in asr4all }
        coEvery { downloadManager.plannedFirstRunModels() } returns listOf(other)
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf(other) + asr4all, vm.uiState.value.plannedModels)

        vm.onInputSelected(VoiceInputEngine.AndroidNative)

        assertEquals(listOf(other), vm.uiState.value.plannedModels)
    }

    @Test
    fun `asr4all is counted once when the first-run plan is the auto-queue set`() {
        coEvery { downloadManager.plannedFirstRunModels() } returns listOf(KernelModel.GEMMA_4_E4B)
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            Asr4AllInstall.models(Asr4AllSize.M),
            vm.uiState.value.plannedModels.filter { it.fileName.startsWith("asr4all/") },
        )
    }

    // ── Storage and consent ──────────────────────────────────────────────────────

    @Test
    fun `Back from the speech step stores no speech or network choice`() {
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onInputSelected(VoiceInputEngine.AndroidNative)
        vm.onOutputSelected(VoiceOutputEngine.AndroidTts)

        vm.onBack {}
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(SetupStep.HOW_IT_WORKS, vm.uiState.value.step)
        coVerify(exactly = 0) { voiceInputPreferences.setSelectedEngine(any()) }
        coVerify(exactly = 0) { voiceOutputPreferences.setSelectedEngine(any()) }
        coVerify(exactly = 0) { downloadNetworkPreferences.setChoice(any()) }
    }

    @Test
    fun `nothing downloads before the download step is finished`() {
        val vm = viewModel()
        vm.atDownloadStep()
        vm.onChoiceSelected(DownloadNetworkChoice.MOBILE_DATA_ALLOWED)
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(SetupStep.DOWNLOAD, vm.uiState.value.step)
        coVerify(exactly = 0) { downloadNetworkPreferences.setChoice(any()) }
        verify(exactly = 0) { voicePackDownloadManager.startDownload(any(), any(), any(), any()) }
    }

    @Test
    fun `Finish saves speech choices before the network choice, then starts Cori`() {
        val vm = viewModel()
        vm.atDownloadStep()
        vm.onChoiceSelected(DownloadNetworkChoice.MOBILE_DATA_ALLOWED)

        vm.onContinue {}
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerifyOrder {
            voiceInputPreferences.setSelectedEngine(VoiceInputEngine.Auto)
            voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.SherpaExperimental)
            downloadNetworkPreferences.setChoice(DownloadNetworkChoice.MOBILE_DATA_ALLOWED)
            voicePackDownloadManager.startDownload(SherpaPiperVoice.CoriHigh)
        }
        coVerify(exactly = 1) { setupWizardPreferences.markCompleted() }
    }

    @Test
    fun `Finish with Automatic queues asr4all after the network choice is saved`() {
        val vm = viewModel()
        vm.atDownloadStep()
        vm.onChoiceSelected(DownloadNetworkChoice.MOBILE_DATA_ALLOWED)

        vm.onContinue {}
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerifyOrder {
            downloadNetworkPreferences.setChoice(DownloadNetworkChoice.MOBILE_DATA_ALLOWED)
            voiceDefaultsProvisioner.queueSpeechInput(VoiceInputEngine.Auto)
        }
    }

    @Test
    fun `Finish with a stored Automatic queues asr4all again so deleted files come back`() {
        storedInput(VoiceInputEngine.Auto)
        val vm = viewModel()
        vm.atDownloadStep()

        vm.onContinue {}
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { voiceDefaultsProvisioner.queueSpeechInput(VoiceInputEngine.Auto) }
    }

    @Test
    fun `Finish with asr4all queues its files`() {
        val vm = viewModel()
        vm.atDownloadStep()
        vm.onInputSelected(VoiceInputEngine.Asr4all)

        vm.onContinue {}
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { voiceDefaultsProvisioner.queueSpeechInput(VoiceInputEngine.Asr4all) }
    }

    @Test
    fun `Finish with Android TTS saves it and starts no voice download`() {
        val vm = viewModel()
        vm.atDownloadStep()
        vm.onOutputSelected(VoiceOutputEngine.AndroidTts)

        vm.onContinue {}
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.AndroidTts) }
        verify(exactly = 0) { voicePackDownloadManager.startDownload(any(), any(), any(), any()) }
    }

    // ── Make Jandal yours (#1855 part 3) ────────────────────────────────────

    /** Loads the wizard and moves it to the Make Jandal yours step. */
    private fun SetupWizardViewModel.atMakeYoursStep() {
        atDownloadStep()
        onContinue {}
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `skip on the make Jandal yours step writes no Hey Jandal choice`() {
        val vm = viewModel()
        vm.atMakeYoursStep()
        vm.onWakeWordChoiceChanged(true)
        vm.onSkip {}
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 0) { wakeWordPreferences.setHeyJandalEnabled(any()) }
    }

    @Test
    fun `finish applies a changed Hey Jandal choice when it can run`() {
        val vm = viewModel()
        vm.atMakeYoursStep()
        vm.onWakeWordChoiceChanged(true)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 1) { wakeWordPreferences.setHeyJandalEnabled(true) }
    }

    @Test
    fun `finish turns Hey Jandal on without the default assistant, which does not block it`() {
        coEvery { platformReader.read() } returns MakeYoursPlatform(
            hasMicrophone = true,
            micGranted = true,
            wakeModelAvailable = true,
            assistantRoleAvailable = true,
            assistantRoleHeld = false,
        )
        val vm = viewModel()
        vm.atMakeYoursStep()
        vm.onWakeWordChoiceChanged(true)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 1) { wakeWordPreferences.setHeyJandalEnabled(true) }
    }

    @Test
    fun `finish does not write a blocked Hey Jandal On and keeps the stored value`() {
        coEvery { platformReader.read() } returns MakeYoursPlatform(
            hasMicrophone = true,
            micGranted = false,
            wakeModelAvailable = true,
        )
        val vm = viewModel()
        vm.atMakeYoursStep()
        vm.onWakeWordChoiceChanged(true)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 0) { wakeWordPreferences.setHeyJandalEnabled(any()) }
    }

    @Test
    fun `finish with Hey Jandal on queues its Whisper wake verifier after the network choice is saved`() {
        val vm = viewModel()
        vm.atMakeYoursStep()
        vm.onWakeWordChoiceChanged(true)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()
        coVerifyOrder {
            downloadNetworkPreferences.setChoice(any())
            downloadManager.startDownload(any(), source = DownloadSource.AUTO_QUEUED)
        }
        coVerify(exactly = 1) { wakeWordPreferences.setHeyJandalEnabled(true) }
        wakeVerifierKernelModels().forEach { model ->
            verify { downloadManager.startDownload(model, source = DownloadSource.AUTO_QUEUED) }
        }
    }

    @Test
    fun `finish keeps a stored Hey Jandal On when a new On is blocked`() {
        every { wakeWordPreferences.heyJandalEnabled } returns flowOf(true)
        coEvery { platformReader.read() } returns MakeYoursPlatform(
            hasMicrophone = true,
            micGranted = false,
            wakeModelAvailable = true,
        )
        val vm = viewModel()
        vm.atMakeYoursStep()
        vm.onWakeWordChoiceChanged(true)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 0) { wakeWordPreferences.setHeyJandalEnabled(any()) }
    }

    @Test
    fun `re-run shows stored Hey Jandal and finishing without a change writes nothing`() {
        every { setupWizardPreferences.progress } returns flowOf(
            SetupWizardProgress(decided = true, completed = true),
        )
        every { wakeWordPreferences.heyJandalEnabled } returns flowOf(true)
        val vm = viewModel()
        vm.atMakeYoursStep()
        assertTrue(vm.uiState.value.wakeWordStored)
        assertTrue(vm.uiState.value.wakeWordChoice)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 0) { wakeWordPreferences.setHeyJandalEnabled(any()) }
    }

    @Test
    fun `refreshing the phone state reads it and writes nothing`() {
        val vm = viewModel()
        vm.atMakeYoursStep()
        coEvery { platformReader.read() } returns MakeYoursPlatform(notificationsGranted = true)
        vm.refreshPlatform()
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.platform.notificationsGranted)
        coVerify(exactly = 0) { wakeWordPreferences.setHeyJandalEnabled(any()) }
    }

    @Test
    fun `notification prompt already asked in this run survives process death`() {
        val handle = SavedStateHandle()
        val first = viewModel(handle)
        first.atMakeYoursStep()
        first.onNotificationsRequested()
        assertTrue(first.uiState.value.notificationsAsked)

        val restored = viewModel(handle)
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(restored.uiState.value.notificationsAsked)
    }

    @Test
    fun `without accepted terms the wizard resumes at Welcome and Continue does nothing`() {
        every { termsAcceptancePreferences.record } returns flowOf(TermsAcceptanceRecord())
        every { setupWizardPreferences.progress } returns flowOf(
            SetupWizardProgress(decided = true, completed = false, step = SetupStep.DOWNLOAD),
        )
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.uiState.value.termsAccepted)
        assertEquals(SetupStep.HOW_IT_WORKS, vm.uiState.value.step)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(SetupStep.HOW_IT_WORKS, vm.uiState.value.step)
    }

    @Test
    fun `skipping without accepted terms does nothing`() {
        every { termsAcceptancePreferences.record } returns flowOf(TermsAcceptanceRecord())
        var done = false
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        vm.onSkip { done = true }
        dispatcher.scheduler.advanceUntilIdle()
        assertFalse(done)
        coVerify(exactly = 0) { setupWizardPreferences.markCompleted() }
        coVerify(exactly = 0) { downloadNetworkPreferences.setChoice(DownloadNetworkChoice.WIFI_ONLY) }
    }

    @Test
    fun `ticking the terms stores the acceptance for the current version`() {
        every { termsAcceptancePreferences.record } returns flowOf(TermsAcceptanceRecord())
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        vm.onTermsAcceptedChanged(true)
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.termsAccepted)
        coVerify(exactly = 1) { termsAcceptancePreferences.setAccepted(true, TermsAcceptanceSource.SETUP_WIZARD, any()) }
    }

    // ── Kokoro card on the speech step (#2191) ───────────────────────────────────

    /** Marks every Kokoro file on disk, as a finished pack download leaves it. */
    private fun kokoroPackOnDisk(files: List<KernelModel> = KokoroSetup.kernelModels()) {
        every { downloadManager.downloadStates } returns MutableStateFlow(
            files.associateWith { DownloadState.Downloaded("/models/kokoro") },
        )
    }

    @Test
    fun `the Kokoro voice starts at the stored voice`() {
        every { voiceOutputPreferences.selectedKokoroVoice } returns flowOf(KokoroVoice.DANIEL)
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(KokoroVoice.DANIEL, vm.uiState.value.kokoroVoice)
    }

    @Test
    fun `picking a Kokoro voice is saved only at Finish`() {
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onOutputSelected(VoiceOutputEngine.KokoroExperimental)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()
        vm.onKokoroVoiceSelected(KokoroVoice.HEART)
        assertEquals(KokoroVoice.HEART, vm.uiState.value.kokoroVoice)
        coVerify(exactly = 0) { voiceOutputPreferences.setSelectedKokoroVoice(any()) }

        vm.finishFromDownloadStep()

        coVerify(exactly = 1) { voiceOutputPreferences.setSelectedKokoroVoice(KokoroVoice.HEART) }
    }

    @Test
    fun `skipping saves the picked Kokoro voice too, because Skip queues the pack`() {
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onOutputSelected(VoiceOutputEngine.KokoroExperimental)
        vm.onKokoroVoiceSelected(KokoroVoice.DANIEL)
        vm.onSkip {}
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 1) { voiceOutputPreferences.setSelectedKokoroVoice(KokoroVoice.DANIEL) }
    }

    @Test
    fun `a voice picked for Kokoro is not saved when another output is chosen before Finish`() {
        val vm = viewModel()
        vm.atSpeechStep()
        vm.onOutputSelected(VoiceOutputEngine.KokoroExperimental)
        vm.onKokoroVoiceSelected(KokoroVoice.HEART)
        vm.onOutputSelected(VoiceOutputEngine.AndroidTts)
        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()
        vm.finishFromDownloadStep()
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 0) { voiceOutputPreferences.setSelectedKokoroVoice(any()) }
    }

    @Test
    fun `the Kokoro sample speaks the picked voice before it is saved`() {
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        vm.onKokoroVoiceSelected(KokoroVoice.HEART)
        vm.toggleKokoroSample()
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 1) {
            kokoroVoiceOutputController.speak(
                match<VoiceSpeakRequest> { it.kokoroVoice == KokoroVoice.HEART && it.text == VoiceOutputCopy.SAMPLE_TEXT },
            )
        }
    }

    @Test
    fun `a Kokoro sample refused for memory names the memory cause, not the generic failure`() {
        coEvery { kokoroVoiceOutputController.speak(any()) } returns
            VoiceOutputResult.Unavailable("This phone doesn't have enough free memory for Kokoro right now.")
        every { kokoroVoiceOutputController.isAiModelLoaded() } returns true
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        vm.toggleKokoroSample()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(VoiceOutputCopy.KOKORO_SAMPLE_MEMORY_MESSAGE, vm.uiState.value.kokoroSampleError)
    }

    @Test
    fun `a non-memory Kokoro sample failure keeps the generic line in the wizard`() {
        coEvery { kokoroVoiceOutputController.speak(any()) } returns
            VoiceOutputResult.Unavailable("Kokoro engine is not initialized.")
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        vm.toggleKokoroSample()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(VoiceOutputCopy.KOKORO_SAMPLE_FAILED_MESSAGE, vm.uiState.value.kokoroSampleError)
    }

    @Test
    fun `a Kokoro sample releases the engine it loaded when Kokoro is not the selected engine`() {
        storedOutput(VoiceOutputEngine.AndroidTts)
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        vm.toggleKokoroSample()
        dispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { kokoroVoiceOutputController.unloadEngine("sample") }
    }

    @Test
    fun `a Kokoro sample keeps the engine when Kokoro is the selected engine`() {
        storedOutput(VoiceOutputEngine.KokoroExperimental)
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        vm.toggleKokoroSample()
        dispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 0) { kokoroVoiceOutputController.unloadEngine(any()) }
    }

    @Test
    fun `a stopped Kokoro sample does not unload the engine a newer sample is using`() {
        storedOutput(VoiceOutputEngine.AndroidTts)
        var calls = 0
        coEvery { kokoroVoiceOutputController.speak(any()) } coAnswers {
            calls++
            if (calls == 1) CompletableDeferred<Unit>().await()
            VoiceOutputResult.Spoken
        }
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        vm.toggleKokoroSample()
        dispatcher.scheduler.advanceUntilIdle()
        vm.toggleKokoroSample() // stops the first sample
        vm.toggleKokoroSample() // starts a second sample
        dispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { kokoroVoiceOutputController.unloadEngine("sample") }
    }

    @Test
    fun `leaving the speech step stops a playing Kokoro sample`() {
        val sampling = CompletableDeferred<Unit>()
        coEvery { kokoroVoiceOutputController.speak(any()) } coAnswers {
            sampling.await()
            VoiceOutputResult.Spoken
        }
        val vm = viewModel()
        vm.atSpeechStep()
        vm.toggleKokoroSample()
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.kokoroSamplePlaying)

        vm.onContinue {}
        dispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.uiState.value.kokoroSamplePlaying)
        verify(exactly = 1) { kokoroVoiceOutputController.stop() }
    }

    @Test
    fun `the Kokoro card is ready only when every Kokoro file is on disk`() {
        kokoroPackOnDisk()
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.kokoroReady)
    }

    @Test
    fun `a missing Kokoro file keeps the card not ready`() {
        kokoroPackOnDisk(KokoroSetup.kernelModels().drop(1))
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.uiState.value.kokoroReady)
    }

    @Test
    fun `a cached Kokoro speed pass is reported to the card`() {
        coEvery { kokoroSpeedCheckCache.hasValidPass() } returns true
        val vm = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.kokoroCheckPassed)
    }
}
