package com.kernel.ai.feature.settings

import android.content.Context
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.voice.WakeWordDetector
import com.kernel.ai.core.voice.Asr4AllInstall
import com.kernel.ai.core.voice.asr4all.Asr4AllSize
import com.kernel.ai.core.voice.WakeWordPreferences
import com.kernel.ai.core.voice.WAKE_WORD_DEFAULT_THRESHOLD
import com.kernel.ai.core.voice.AndroidNativeRecognitionAvailability
import com.kernel.ai.core.voice.AndroidNativeRecognitionLocaleStatus
import com.kernel.ai.core.voice.AndroidNativeRecognitionSupport
import com.kernel.ai.core.voice.InflectMicroAutoCheck
import com.kernel.ai.core.voice.InflectMicroModelSpec
import com.kernel.ai.core.voice.inflectLowMemoryMessage
import com.kernel.ai.core.voice.INFLECT_CHECK_TIMED_OUT_MESSAGE
import com.kernel.ai.core.voice.INFLECT_CHECK_TIMEOUT_MS
import com.kernel.ai.core.voice.kokoro.KokoroVoice
import com.kernel.ai.core.voice.kokoro.KokoroSpeedResult
import com.kernel.ai.core.voice.kokoro.KokoroAutoCheck
import com.kernel.ai.core.voice.kokoro.KokoroSetup
import com.kernel.ai.core.voice.kokoro.KokoroSpeedCheckCache
import com.kernel.ai.core.voice.kokoro.KokoroVoiceOutputController
import com.kernel.ai.core.voice.kokoro.KOKORO_LOW_MEMORY_MESSAGE
import com.kernel.ai.core.voice.VoiceOutputCopy
import com.kernel.ai.core.memory.usecase.ChatModelLoadResult
import com.kernel.ai.core.memory.usecase.ChatModelLoader
import com.kernel.ai.core.voice.PiperVoiceSetup
import com.kernel.ai.core.voice.Asr4allSizeSwitcher
import com.kernel.ai.core.voice.Asr4allSwitchFailure
import com.kernel.ai.core.voice.Asr4allSwitchState
import com.kernel.ai.core.voice.SherpaOnnxVoiceOutputController
import com.kernel.ai.core.voice.AndroidTextToSpeechController
import com.kernel.ai.core.voice.InflectMicroVoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.SherpaPiperVoice
import com.kernel.ai.core.voice.SherpaVoicePackDownloadManager
import com.kernel.ai.core.voice.VoiceInputEngine
import com.kernel.ai.core.voice.VoiceDefaultsProvisioner
import com.kernel.ai.core.voice.wakeVerifierKernelModels
import com.kernel.ai.core.voice.VoiceInputPreferences
import com.kernel.ai.core.voice.VoiceOutputEngine
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoicePackDownloadState
import com.kernel.ai.core.permissions.MicrophoneReadiness
import com.kernel.ai.core.model.availability.ActionReason
import com.kernel.ai.core.model.availability.ModelAvailabilityState
import io.mockk.Runs
import com.kernel.ai.core.inference.download.localFile
import com.kernel.ai.core.inference.terms.TERMS_NOT_ACCEPTED_MESSAGE
import com.kernel.ai.core.inference.terms.TERMS_VERSION
import com.kernel.ai.core.inference.terms.TermsAcceptancePreferences
import com.kernel.ai.core.inference.terms.TermsAcceptanceRecord
 import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import com.kernel.ai.core.voice.inflectSpeedCheckKey
import com.kernel.ai.core.voice.voiceSpeedCheckLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import android.content.pm.ApplicationInfo

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val androidNativeRecognitionSupport: AndroidNativeRecognitionSupport = mockk()
    private val voiceInputPreferences: VoiceInputPreferences = mockk()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val sherpaVoicePackDownloadManager: SherpaVoicePackDownloadManager = mockk()
    private val wakeWordPreferences: WakeWordPreferences = mockk(relaxed = true)
    private val wakeWordDetector: WakeWordDetector = mockk()
    private val modelDownloadManager: ModelDownloadManager = mockk()
    private val hardwareProfileDetector: HardwareProfileDetector = mockk(relaxed = true)
    private val context: Context = mockk(relaxed = true)
    private val heyJandalEnabled = MutableStateFlow(false)
    private val wakeWordThreshold = MutableStateFlow(WAKE_WORD_DEFAULT_THRESHOLD)
    private val selectedInputEngine = MutableStateFlow(VoiceInputEngine.Auto)
    private val autoStartAlertVoiceCommandsEnabled = MutableStateFlow(true)
    private val allowOnlineSpeechFallback = MutableStateFlow(false)
    private val asr4allSize = MutableStateFlow(Asr4AllSize.M)
    private val spokenResponsesEnabled = MutableStateFlow(true)
    private val selectedOutputEngine = MutableStateFlow(VoiceOutputEngine.AndroidTts)
    private val selectedSherpaVoice = MutableStateFlow(SherpaPiperVoice.JennyDioco)
    private val sherpaSpeed = MutableStateFlow(0.85f)
    private val voicePitch = MutableStateFlow(1.0f)
    private val voiceGain = MutableStateFlow(1.5f)
    private val autoSpeak = MutableStateFlow(true)
    private val maxSpokenSentences = MutableStateFlow(0)
    private val activeSpeakerId = MutableStateFlow(0)
    private val selectedKokoroVoice = MutableStateFlow(KokoroVoice.EMMA)
    private val sherpaDownloadStates: MutableStateFlow<Map<SherpaPiperVoice, VoicePackDownloadState>> =
        MutableStateFlow(
            SherpaPiperVoice.entries.associateWith {
                VoicePackDownloadState.NotDownloaded
            },
        )
    private val modelDownloadStates: MutableStateFlow<Map<KernelModel, DownloadState>> =
        MutableStateFlow(
            KernelModel.entries.associateWith { DownloadState.NotDownloaded as DownloadState },
        )
    private lateinit var viewModel: VoiceViewModel
    private val sherpaVoiceOutputController: SherpaOnnxVoiceOutputController = mockk(relaxed = true)
    private val piperVoiceSetup: PiperVoiceSetup = mockk(relaxed = true)
    private val asr4allSwitchState = MutableStateFlow(Asr4allSwitchState())
    private val termsRecord = MutableStateFlow(TermsAcceptanceRecord())
    private val termsAcceptancePreferences: TermsAcceptancePreferences = mockk(relaxed = true)
    private val kokoroVoiceOutputController: KokoroVoiceOutputController = mockk(relaxed = true) {
        every { wedged } returns MutableStateFlow(false)
    }
    private val chatModelLoader: ChatModelLoader = mockk<ChatModelLoader> {
        coEvery { ensureLoaded() } returns ChatModelLoadResult.Loaded
    }
    private val inflectMicroVoiceOutputController: InflectMicroVoiceOutputController = mockk(relaxed = true) {
        coEvery { measureSpeed(any(), any()) } returns KokoroSpeedResult.Measured(
            audioSeconds = 10.0,
            synthesisSeconds = 2.0,
            firstChunkSeconds = 0.1,
            peakMemoryMb = 900L,
        )
    }
    private val androidTextToSpeechController: AndroidTextToSpeechController = mockk(relaxed = true)
    private val kokoroSpeedCheckCache: KokoroSpeedCheckCache = mockk(relaxed = true)
    private val kokoroAutoCheck: KokoroAutoCheck = mockk(relaxed = true) {
        every { progress } returns MutableStateFlow(null)
    }
    private val inflectMicroAutoCheck: InflectMicroAutoCheck = mockk(relaxed = true) {
        every { progress } returns MutableStateFlow(null)
    }
    private val asr4allSizeSwitcher: Asr4allSizeSwitcher = mockk(relaxed = true) {
        every { state } returns asr4allSwitchState
    }
    @org.junit.jupiter.api.io.TempDir
    lateinit var tempDir: java.nio.file.Path

    @Test
    fun `play sample speaks through Sherpa only for a downloaded voice`() = runTest {
        sherpaDownloadStates.value = mapOf(
            SherpaPiperVoice.JennyDioco to VoicePackDownloadState.Downloaded("/voices/jenny"),
        )
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.togglePiperSample(SherpaPiperVoice.JennyDioco)
        testDispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 1) { sherpaVoiceOutputController.speak(any()) }

        viewModel.togglePiperSample(SherpaPiperVoice.NorthernEnglishMale)
        testDispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 1) { sherpaVoiceOutputController.speak(any()) }
    }

    @Test
    fun `a Piper sample speaks that voice without changing the saved one`() = runTest {
        sherpaDownloadStates.value = mapOf(
            SherpaPiperVoice.JennyDioco to VoicePackDownloadState.Downloaded("/voices/jenny"),
        )
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.togglePiperSample(SherpaPiperVoice.JennyDioco)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) {
            sherpaVoiceOutputController.speak(match { it.sherpaVoice == SherpaPiperVoice.JennyDioco })
        }
        coVerify(exactly = 0) { voiceOutputPreferences.setSelectedSherpaVoice(any()) }
    }

    @Test
    fun `failed Play sample shows a retry message instead of the engine error`() = runTest {
        sherpaDownloadStates.value = mapOf(
            SherpaPiperVoice.JennyDioco to VoicePackDownloadState.Downloaded("/voices/jenny"),
        )
        coEvery { sherpaVoiceOutputController.speak(any()) } returns
            VoiceOutputResult.Unavailable("Sherpa generate failed: test")
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.togglePiperSample(SherpaPiperVoice.JennyDioco)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(SAMPLE_FAILED_MESSAGE, viewModel.uiState.value.voiceSampleError)
    }

    @Test
    fun `a cached Kokoro pass selects Kokoro with no measurement and no chat model load`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroSpeedCheckCache.hasValidPass() } returns true
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.checkKokoroSpeed()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputEngine.KokoroExperimental, viewModel.uiState.value.selectedOutputEngine)
        coVerify(exactly = 0) { kokoroVoiceOutputController.measureSpeed(any()) }
        coVerify(exactly = 0) { chatModelLoader.ensureLoaded() }
    }

    @Test
    fun `check again measures even when a pass is cached`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroSpeedCheckCache.hasValidPass() } returns true
        coEvery { kokoroVoiceOutputController.measureSpeed(any()) } returns fastKokoro()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.checkKokoroSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { kokoroVoiceOutputController.measureSpeed(any()) }
    }

    @Test
    fun `a passed check records the pass`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroVoiceOutputController.measureSpeed(any()) } returns fastKokoro()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.checkKokoroSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { kokoroSpeedCheckCache.recordPass() }
        coVerify(exactly = 0) { kokoroSpeedCheckCache.recordNotPassed() }
    }

    @Test
    fun `a failed check clears the cached pass`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroVoiceOutputController.measureSpeed(any()) } returns slowKokoro()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.checkKokoroSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { kokoroSpeedCheckCache.recordNotPassed() }
        coVerify(exactly = 0) { kokoroSpeedCheckCache.recordPass() }
    }

    @Test
    fun `starting a sample stops the one already playing`() = runTest {
        sherpaDownloadStates.value = mapOf(
            SherpaPiperVoice.JennyDioco to VoicePackDownloadState.Downloaded("/voices/jenny"),
        )
        coEvery { sherpaVoiceOutputController.speak(any()) } coAnswers { awaitCancellation() }
        coEvery { androidTextToSpeechController.speak(any()) } coAnswers { awaitCancellation() }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.togglePiperSample(SherpaPiperVoice.JennyDioco)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(VoiceSampleCard.PIPER, viewModel.uiState.value.activeVoiceSample)

        viewModel.toggleVoiceSample(VoiceSampleCard.PHONE)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceSampleCard.PHONE, viewModel.uiState.value.activeVoiceSample)
        coVerify(exactly = 1) { sherpaVoiceOutputController.stop() }
        coVerify(exactly = 1) { androidTextToSpeechController.speak(any()) }
    }

    @Test
    fun `tapping the playing sample again stops it`() = runTest {
        coEvery { androidTextToSpeechController.speak(any()) } coAnswers { awaitCancellation() }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleVoiceSample(VoiceSampleCard.PHONE)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.toggleVoiceSample(VoiceSampleCard.PHONE)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(null, viewModel.uiState.value.activeVoiceSample)
        coVerify(exactly = 1) { androidTextToSpeechController.stop() }
    }

    @Test
    fun `a stuck Inflect check completes its waiters at the bound and its late result is not applied (#2840)`() = runTest {
        inflectReadyForCheck()
        val gate = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(gate)
        val outcome = inflectSettingsCheck.join(VoiceOutputEngine.AndroidTts)
        testDispatcher.scheduler.advanceTimeBy(INFLECT_CHECK_TIMEOUT_MS + 1)
        testDispatcher.scheduler.runCurrent()

        assertTrue(outcome.isCompleted)
        assertTrue((outcome.getCompleted() as KokoroSpeedResult.Unavailable).timedOut)
        assertEquals(InflectSettingsCheckStatus.TimedOut, inflectSettingsCheck.status.value)

        // The stuck load finishes late: it must not measure, and a retry must not wait on it.
        gate.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 0) { inflectMicroVoiceOutputController.measureSpeed(any(), any()) }
        assertTrue((outcome.getCompleted() as KokoroSpeedResult.Unavailable).timedOut)
    }

    @Test
    fun `a retry after the bound keeps Checking when the abandoned check finishes late (#2840)`() = runTest {
        inflectReadyForCheck()
        val stuck = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(stuck)
        inflectSettingsCheck.join(VoiceOutputEngine.AndroidTts)
        testDispatcher.scheduler.advanceTimeBy(INFLECT_CHECK_TIMEOUT_MS + 1)
        testDispatcher.scheduler.runCurrent()
        assertEquals(InflectSettingsCheckStatus.TimedOut, inflectSettingsCheck.status.value)

        // The retry starts while the abandoned run still holds the check lock; its measurement is held open.
        val measuring = CompletableDeferred<KokoroSpeedResult>()
        coEvery { inflectMicroVoiceOutputController.measureSpeed(any(), any()) } coAnswers { measuring.await() }
        val retry = inflectSettingsCheck.join(VoiceOutputEngine.AndroidTts)

        // The stuck load finishes now. The abandoned run returns without measuring, and its finish must not reset the retry.
        stuck.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.runCurrent()
        assertTrue(inflectSettingsCheck.status.value is InflectSettingsCheckStatus.Running)
        assertFalse(retry.isCompleted)

        measuring.complete(fastKokoro())
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(retry.isCompleted)
    }

    /** One app-wide check per test: a reopened screen shares it, as the app's singleton does (#2840). */
    private val inflectSettingsCheck: InflectSettingsCheck by lazy {
        InflectSettingsCheck(voiceOutputPreferences, chatModelLoader, inflectMicroVoiceOutputController, piperVoiceSetup, context)
    }

    private fun newViewModel() = VoiceViewModel(
        androidNativeRecognitionSupport,
        voiceInputPreferences,
        voiceOutputPreferences,
        sherpaVoicePackDownloadManager,
        wakeWordPreferences,
        wakeWordDetector,
        modelDownloadManager,
        hardwareProfileDetector,
        context,
        sherpaVoiceOutputController,
        piperVoiceSetup,
        asr4allSizeSwitcher,
        termsAcceptancePreferences,
        kokoroVoiceOutputController,
        chatModelLoader,
        inflectMicroVoiceOutputController,
        androidTextToSpeechController,
        kokoroSpeedCheckCache,
        kokoroAutoCheck,
        inflectMicroAutoCheck,
        inflectSettingsCheck,
    )

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        coEvery { androidNativeRecognitionSupport.getAvailability() } returns
            AndroidNativeRecognitionAvailability(
                isRecognitionAvailable = true,
                isOnDeviceRecognitionAvailable = true,
                languageTag = "en-NZ",
                languageDisplayName = "English (New Zealand)",
                localeStatus = AndroidNativeRecognitionLocaleStatus.Ready,
            )
        every { voiceInputPreferences.selectedEngine } returns selectedInputEngine
        every { voiceInputPreferences.autoStartAlertVoiceCommandsEnabled } returns autoStartAlertVoiceCommandsEnabled
        every { voiceInputPreferences.allowOnlineSpeechFallback } returns allowOnlineSpeechFallback
        every { voiceInputPreferences.asr4allSize } returns asr4allSize
        coEvery { voiceInputPreferences.setAsr4allSize(any()) } just Runs
        coEvery { voiceInputPreferences.setSelectedEngine(any()) } just Runs
        coEvery { voiceInputPreferences.setAutoStartAlertVoiceCommandsEnabled(any()) } just Runs
        every { voiceOutputPreferences.spokenResponsesEnabled } returns spokenResponsesEnabled
        every { voiceOutputPreferences.placeDidYouMeanEnabled } returns MutableStateFlow(false)
        coEvery { voiceOutputPreferences.setPlaceDidYouMeanEnabled(any()) } just Runs
        every { voiceOutputPreferences.selectedEngine } returns selectedOutputEngine
        every { voiceOutputPreferences.selectedSherpaVoice } returns selectedSherpaVoice
        every { voiceOutputPreferences.sherpaSpeed } returns sherpaSpeed
        every { voiceOutputPreferences.kokoroSpeechSpeed } returns MutableStateFlow(1f)
        every { voiceOutputPreferences.voicePitch } returns voicePitch
        every { voiceOutputPreferences.voiceGain } returns voiceGain
        every { voiceOutputPreferences.autoSpeak } returns autoSpeak
        every { voiceOutputPreferences.maxSpokenSentences } returns maxSpokenSentences
        every { voiceOutputPreferences.activeSpeakerId } returns activeSpeakerId
        every { voiceOutputPreferences.selectedKokoroVoice } returns selectedKokoroVoice
        coEvery { voiceOutputPreferences.setSpokenResponsesEnabled(any()) } just Runs
        coEvery { voiceOutputPreferences.setSelectedEngine(any()) } coAnswers { selectedOutputEngine.value = firstArg() }
        coEvery { voiceOutputPreferences.setPendingKokoroCheck(any()) } just Runs
        // Inflect (#2494): no stored pass, so choosing Inflect runs the check, which passes in these tests.
        every { voiceOutputPreferences.inflectSpeedPass } returns MutableStateFlow(null)
        coEvery { voiceOutputPreferences.setPendingInflectCheck(any()) } just Runs
        coEvery { voiceOutputPreferences.setInflectSpeedPass(any()) } just Runs
        coEvery { voiceOutputPreferences.setSelectedSherpaVoice(any()) } just Runs
        coEvery { voiceOutputPreferences.setSherpaSpeed(any()) } just Runs
        coEvery { voiceOutputPreferences.setVoicePitch(any()) } just Runs
        coEvery { voiceOutputPreferences.setVoiceGain(any()) } just Runs
        coEvery { voiceOutputPreferences.setAutoSpeak(any()) } just Runs
        coEvery { voiceOutputPreferences.setMaxSpokenSentences(any()) } just Runs
        coEvery { voiceOutputPreferences.setActiveSpeakerId(any()) } just Runs
        coEvery { voiceOutputPreferences.setSelectedKokoroVoice(any()) } just Runs
        every { wakeWordPreferences.heyJandalEnabled } returns heyJandalEnabled
        every { wakeWordPreferences.confidenceThreshold } returns wakeWordThreshold
        coEvery { wakeWordPreferences.setConfidenceThreshold(any()) } coAnswers {
            delay(1)
            wakeWordThreshold.value = firstArg()
        }
        every { sherpaVoicePackDownloadManager.downloadStates } returns sherpaDownloadStates
        every { wakeWordDetector.isAvailable } returns false
        every { modelDownloadManager.downloadStates } returns modelDownloadStates
        every { modelDownloadManager.waitingForWifi } returns MutableStateFlow(emptySet())
        every { termsAcceptancePreferences.record } returns termsRecord
        every { hardwareProfileDetector.profile.tier } returns HardwareTier.FLAGSHIP
        every { modelDownloadManager.startDownload(any()) } just Runs
        every { modelDownloadManager.cancelDownload(any()) } just Runs
        every { sherpaVoicePackDownloadManager.startDownload(any()) } just Runs
        every { sherpaVoicePackDownloadManager.cancelDownload(any()) } just Runs
        every { sherpaVoicePackDownloadManager.deleteVoice(any()) } just Runs
        every { context.applicationInfo } returns ApplicationInfo().apply {
            flags = ApplicationInfo.FLAG_DEBUGGABLE
        }
        viewModel = newViewModel()
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `alert voice auto start defaults to enabled when preference flow emits true`() = runTest {
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.autoStartAlertVoiceCommandsEnabled)
    }

    @Test
    fun `spoken responses default to enabled when preference flow emits true`() = runTest {
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.spokenResponsesEnabled)
    }

    @Test
    fun `voice input engine defaults to auto when preference flow emits auto`() = runTest {
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(VoiceInputEngine.Auto, viewModel.uiState.value.selectedInputEngine)
    }

    @Test
    fun `online speech fallback is off by default and follows the preference`() = runTest {
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(false, viewModel.uiState.value.allowOnlineSpeechFallback)

        allowOnlineSpeechFallback.value = true
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(true, viewModel.uiState.value.allowOnlineSpeechFallback)
    }

    @Test
    fun `Hey Jandal size with Android native and nothing downloaded is the verifier`() = runTest {
        selectedInputEngine.value = VoiceInputEngine.AndroidNative
        testDispatcher.scheduler.advanceUntilIdle()

        val expected = wakeVerifierKernelModels().sumOf { it.approxSizeBytes }
        assertEquals(expected, viewModel.uiState.value.heyJandalDownloadBytes)
    }

    @Test
    fun `Hey Jandal size drops files as they finish downloading`() = runTest {
        testDispatcher.scheduler.advanceUntilIdle()

        modelDownloadStates.value = KernelModel.entries.associateWith {
            DownloadState.Downloaded("/models/${it.fileName}") as DownloadState
        }
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0L, viewModel.uiState.value.heyJandalDownloadBytes)
    }

    @Test
    fun `android native language name is exposed from recognizer support`() = runTest {
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            "English (New Zealand)",
            viewModel.uiState.value.androidNativeLanguageName,
        )
    }

    @Test
    fun `android native availability message is exposed when on-device recognizer is unavailable`() = runTest {
        coEvery { androidNativeRecognitionSupport.getAvailability() } returns
            AndroidNativeRecognitionAvailability(
                isRecognitionAvailable = true,
                isOnDeviceRecognitionAvailable = false,
                languageTag = "en-US",
                languageDisplayName = "English (United States)",
                localeStatus = AndroidNativeRecognitionLocaleStatus.Unknown,
            )

        viewModel = VoiceViewModel(
            androidNativeRecognitionSupport,
            voiceInputPreferences,
            voiceOutputPreferences,
            sherpaVoicePackDownloadManager,
            wakeWordPreferences,
            wakeWordDetector,
            modelDownloadManager,
            hardwareProfileDetector,
            context,
            sherpaVoiceOutputController,
            piperVoiceSetup,
            asr4allSizeSwitcher,
            termsAcceptancePreferences,
            kokoroVoiceOutputController,
            chatModelLoader,
            inflectMicroVoiceOutputController,
            androidTextToSpeechController,
            kokoroSpeedCheckCache,
            kokoroAutoCheck,
            inflectMicroAutoCheck,
            inflectSettingsCheck,
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            "On-device Android speech recognition is unavailable for the current setup. Install the required language pack, or use Automatic for guaranteed local voice input.",
            viewModel.uiState.value.androidNativeAvailabilityMessage,
        )
    }

    @Test
    fun `android native availability message is exposed when locale is unsupported`() = runTest {
        coEvery { androidNativeRecognitionSupport.getAvailability() } returns
            AndroidNativeRecognitionAvailability(
                isRecognitionAvailable = true,
                isOnDeviceRecognitionAvailable = true,
                languageTag = "en-NZ",
                languageDisplayName = "English (New Zealand)",
                localeStatus = AndroidNativeRecognitionLocaleStatus.NotSupported,
            )

        viewModel = VoiceViewModel(
            androidNativeRecognitionSupport,
            voiceInputPreferences,
            voiceOutputPreferences,
            sherpaVoicePackDownloadManager,
            wakeWordPreferences,
            wakeWordDetector,
            modelDownloadManager,
            hardwareProfileDetector,
            context,
            sherpaVoiceOutputController,
            piperVoiceSetup,
            asr4allSizeSwitcher,
            termsAcceptancePreferences,
            kokoroVoiceOutputController,
            chatModelLoader,
            inflectMicroVoiceOutputController,
            androidTextToSpeechController,
            kokoroSpeedCheckCache,
            kokoroAutoCheck,
            inflectMicroAutoCheck,
            inflectSettingsCheck,
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            "English (New Zealand) is not supported by Android native speech recognition on this device.",
            viewModel.uiState.value.androidNativeAvailabilityMessage,
        )
    }

    @Test
    fun `android native availability message stays empty when locale support cannot be verified`() = runTest {
        coEvery { androidNativeRecognitionSupport.getAvailability() } returns
            AndroidNativeRecognitionAvailability(
                isRecognitionAvailable = true,
                isOnDeviceRecognitionAvailable = true,
                languageTag = "en-NZ",
                languageDisplayName = "English (New Zealand)",
                localeStatus = AndroidNativeRecognitionLocaleStatus.Unknown,
            )

        viewModel = VoiceViewModel(
            androidNativeRecognitionSupport,
            voiceInputPreferences,
            voiceOutputPreferences,
            sherpaVoicePackDownloadManager,
            wakeWordPreferences,
            wakeWordDetector,
            modelDownloadManager,
            hardwareProfileDetector,
            context,
            sherpaVoiceOutputController,
            piperVoiceSetup,
            asr4allSizeSwitcher,
            termsAcceptancePreferences,
            kokoroVoiceOutputController,
            chatModelLoader,
            inflectMicroVoiceOutputController,
            androidTextToSpeechController,
            kokoroSpeedCheckCache,
            kokoroAutoCheck,
            inflectMicroAutoCheck,
            inflectSettingsCheck,
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(null, viewModel.uiState.value.androidNativeAvailabilityMessage)
    }

    @Test
    fun `resolveAndroidNativeAvailabilityMessage returns platform warning`() {
        val availability = AndroidNativeRecognitionAvailability(
            isRecognitionAvailable = true,
            isOnDeviceRecognitionAvailable = false,
            languageTag = "en-US",
            languageDisplayName = "English (United States)",
            localeStatus = AndroidNativeRecognitionLocaleStatus.Unknown,
        )

        assertEquals(
            "On-device Android speech recognition is unavailable for the current setup. Install the required language pack, or use Automatic for guaranteed local voice input.",
            resolveAndroidNativeAvailabilityMessage(availability),
        )
    }

    @Test
    fun `setVoiceInputEngine updates ui state immediately`() = runTest {
        viewModel.setVoiceInputEngine(VoiceInputEngine.AndroidNative)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceInputEngine.AndroidNative, viewModel.uiState.value.selectedInputEngine)
        coVerify { voiceInputPreferences.setSelectedEngine(VoiceInputEngine.AndroidNative) }
    }

    @Test
    fun `setAutoStartAlertVoiceCommandsEnabled updates ui state immediately`() = runTest {
        viewModel.setAutoStartAlertVoiceCommandsEnabled(false)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(false, viewModel.uiState.value.autoStartAlertVoiceCommandsEnabled)
        coVerify { voiceInputPreferences.setAutoStartAlertVoiceCommandsEnabled(false) }
    }

    @Test
    fun `setSpokenResponsesEnabled updates ui state immediately`() = runTest {
        viewModel.setSpokenResponsesEnabled(false)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(false, viewModel.uiState.value.spokenResponsesEnabled)
        coVerify { voiceOutputPreferences.setSpokenResponsesEnabled(false) }
    }

    @Test
    fun `voice output engine defaults to Android TTS when preference flow emits Android TTS`() =
        runTest {
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(
                VoiceOutputEngine.AndroidTts,
                viewModel.uiState.value.selectedOutputEngine,
            )
        }

    @Test
    fun `selected Sherpa voice defaults to Jenny when preference flow emits Jenny`() = runTest {
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(SherpaPiperVoice.JennyDioco, viewModel.uiState.value.selectedSherpaVoice)
    }

    @Test
    fun `Sherpa voice download states are exposed for each voice row`() = runTest {
        sherpaDownloadStates.value = mapOf(
            SherpaPiperVoice.JennyDioco to VoicePackDownloadState.Downloaded("/voices/jenny"),
            SherpaPiperVoice.SouthernEnglishFemale to VoicePackDownloadState.Downloading(progress = 0.5f),
        )

        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            VoicePackDownloadState.Downloaded("/voices/jenny"),
            viewModel.uiState.value.sherpaVoices.first { it.voice == SherpaPiperVoice.JennyDioco }.downloadState,
        )
        assertEquals(
            VoicePackDownloadState.Downloading(progress = 0.5f),
            viewModel.uiState.value.sherpaVoices.first { it.voice == SherpaPiperVoice.SouthernEnglishFemale }.downloadState,
        )
        assertEquals(
            VoicePackDownloadState.NotDownloaded,
            viewModel.uiState.value.sherpaVoices.first { it.voice == SherpaPiperVoice.NorthernEnglishMale }.downloadState,
        )
    }
    @Test
    fun `release builds filter non-release Sherpa voices from ui state`() = runTest {
        val releaseContext: Context = mockk(relaxed = true)
        every { releaseContext.applicationInfo } returns ApplicationInfo().apply { flags = 0 }
        val releaseViewModel = VoiceViewModel(
            androidNativeRecognitionSupport,
            voiceInputPreferences,
            voiceOutputPreferences,
            sherpaVoicePackDownloadManager,
            wakeWordPreferences,
            wakeWordDetector,
            modelDownloadManager,
            hardwareProfileDetector,
            releaseContext,
            sherpaVoiceOutputController,
            piperVoiceSetup,
            asr4allSizeSwitcher,
            termsAcceptancePreferences,
            kokoroVoiceOutputController,
            chatModelLoader,
            inflectMicroVoiceOutputController,
            androidTextToSpeechController,
            kokoroSpeedCheckCache,
            kokoroAutoCheck,
            inflectMicroAutoCheck,
            inflectSettingsCheck,
        )

        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            listOf(SherpaPiperVoice.JennyDioco, SherpaPiperVoice.CoriHigh, SherpaPiperVoice.NorthernEnglishMale),
            releaseViewModel.uiState.value.sherpaVoices.map { it.voice },
        )
    }
    @Test
    fun `release builds expose Android TTS, Sherpa and Kokoro while debug builds keep Inflect`() = runTest {
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(
            viewModel.uiState.value.availableOutputEngines.contains(
                VoiceOutputEngine.InflectMicroExperimental,
            ),
        )

        val releaseContext: Context = mockk(relaxed = true)
        every { releaseContext.applicationInfo } returns ApplicationInfo().apply { flags = 0 }
        val releaseViewModel = VoiceViewModel(
            androidNativeRecognitionSupport,
            voiceInputPreferences,
            voiceOutputPreferences,
            sherpaVoicePackDownloadManager,
            wakeWordPreferences,
            wakeWordDetector,
            modelDownloadManager,
            hardwareProfileDetector,
            releaseContext,
            sherpaVoiceOutputController,
            piperVoiceSetup,
            asr4allSizeSwitcher,
            termsAcceptancePreferences,
            kokoroVoiceOutputController,
            chatModelLoader,
            inflectMicroVoiceOutputController,
            androidTextToSpeechController,
            kokoroSpeedCheckCache,
            kokoroAutoCheck,
            inflectMicroAutoCheck,
            inflectSettingsCheck,
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            listOf(VoiceOutputEngine.AndroidTts, VoiceOutputEngine.SherpaExperimental, VoiceOutputEngine.KokoroExperimental),
            releaseViewModel.uiState.value.availableOutputEngines,
        )
    }

    private fun kokoroDownloaded() = KokoroSetup.kernelModels().associateWith { DownloadState.Downloaded("/models/kokoro") }

    private fun slowKokoroAsInflect() = KokoroSpeedResult.Measured(
        audioSeconds = 10.0,
        synthesisSeconds = 10.0,
        firstChunkSeconds = 0.1,
        peakMemoryMb = 900L,
    )

    private fun fastKokoro() = KokoroSpeedResult.Measured(audioSeconds = 4.0, synthesisSeconds = 2.0, firstChunkSeconds = 0.8, peakMemoryMb = 1_300L)

    private fun slowKokoro() = KokoroSpeedResult.Measured(
        audioSeconds = 4.0,
        synthesisSeconds = 4.4,
        firstChunkSeconds = 1.2,
        peakMemoryMb = 1_300L,
        memoryDetails = "MemAvailable=1200 MiB availMem=1300 MiB threshold=1280 MiB lowMemory=false",
    )

    @Test
    fun `kokoro check that passes loads the chat model, selects kokoro and plays the sample`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroVoiceOutputController.measureSpeed(any()) } returns fastKokoro()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.setVoiceOutputEngine(VoiceOutputEngine.KokoroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { chatModelLoader.ensureLoaded() }
        assertEquals(VoiceOutputEngine.KokoroExperimental, viewModel.uiState.value.selectedOutputEngine)
        assertEquals(KokoroSpeedUiState.Idle, viewModel.uiState.value.kokoroSpeed)
        coVerify(exactly = 1) { kokoroVoiceOutputController.speak(any()) }
        verify(exactly = 0) { kokoroVoiceOutputController.unloadEngine(any()) }
    }

    @Test
    fun `kokoro sample speaks the voice just picked`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.setKokoroVoice(KokoroVoice.DANIEL)
        viewModel.toggleVoiceSample(VoiceSampleCard.KOKORO)
        testDispatcher.scheduler.advanceUntilIdle()
        coVerify { kokoroVoiceOutputController.speak(match { it.kokoroVoice == KokoroVoice.DANIEL }) }
    }

    @Test
    fun `a Kokoro sample releases the engine it loaded when Kokoro is not selected`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        selectedOutputEngine.value = VoiceOutputEngine.AndroidTts
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleVoiceSample(VoiceSampleCard.KOKORO)
        testDispatcher.scheduler.advanceUntilIdle()

        verify(exactly = 1) { kokoroVoiceOutputController.unloadEngine("sample") }
    }

    @Test
    fun `a Kokoro sample keeps the engine when Kokoro is the selected engine`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        selectedOutputEngine.value = VoiceOutputEngine.KokoroExperimental
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleVoiceSample(VoiceSampleCard.KOKORO)
        testDispatcher.scheduler.advanceUntilIdle()

        verify(exactly = 0) { kokoroVoiceOutputController.unloadEngine("sample") }
    }

    @Test
    fun `a blocked Kokoro sample still releases the engine when another card replaces it`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        selectedOutputEngine.value = VoiceOutputEngine.AndroidTts
        coEvery { kokoroVoiceOutputController.speak(any()) } coAnswers { awaitCancellation() }
        coEvery { androidTextToSpeechController.speak(any()) } coAnswers { awaitCancellation() }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleVoiceSample(VoiceSampleCard.KOKORO)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.toggleVoiceSample(VoiceSampleCard.PHONE)
        testDispatcher.scheduler.advanceUntilIdle()

        verify(exactly = 1) { kokoroVoiceOutputController.unloadEngine("sample") }
    }

    @Test
    fun `a check that is too slow keeps the engine and names it on the card`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroVoiceOutputController.measureSpeed(any()) } returns slowKokoro()
        testDispatcher.scheduler.advanceUntilIdle()
        val previous = viewModel.uiState.value.selectedOutputEngine

        viewModel.setVoiceOutputEngine(VoiceOutputEngine.KokoroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(previous, viewModel.uiState.value.selectedOutputEngine)
        assertEquals(
            KokoroSpeedUiState.Failed(
                stayingOn = com.kernel.ai.core.voice.VoiceOutputCopy.title(previous),
                details = "MemAvailable=1200 MiB availMem=1300 MiB threshold=1280 MiB lowMemory=false\nSpeed: 1.10x real time; needs 0.75 or less.",
            ),
            viewModel.uiState.value.kokoroSpeed,
        )
        verify(exactly = 1) { kokoroVoiceOutputController.unloadEngine(any()) }
    }

    @Test
    fun `a memory-short check shows the memory figures and keeps the current voice`() = runTest {
        val details = "MemAvailable=900 MiB availMem=950 MiB threshold=1280 MiB lowMemory=false"
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroVoiceOutputController.measureSpeed(any()) } returns KokoroSpeedResult.Unavailable(
            message = "This phone doesn't have enough free memory for Kokoro right now.",
            details = details,
            memoryShort = true,
        )
        testDispatcher.scheduler.advanceUntilIdle()
        val previous = viewModel.uiState.value.selectedOutputEngine

        viewModel.setVoiceOutputEngine(VoiceOutputEngine.KokoroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(previous, viewModel.uiState.value.selectedOutputEngine)
        assertEquals(
            KokoroSpeedUiState.Failed(
                stayingOn = com.kernel.ai.core.voice.VoiceOutputCopy.title(previous),
                memoryShort = true,
                details = details,
            ),
            viewModel.uiState.value.kokoroSpeed,
        )
    }

    @Test
    fun `a memory-short check records no speed verdict, so the cached pass is left alone`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroVoiceOutputController.measureSpeed(any()) } returns KokoroSpeedResult.Unavailable(
            message = KOKORO_LOW_MEMORY_MESSAGE,
            details = "MemAvailable=1266 MiB threshold=1280 MiB",
            memoryShort = true,
        )
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.setVoiceOutputEngine(VoiceOutputEngine.KokoroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { kokoroSpeedCheckCache.recordNotPassed() }
        coVerify(exactly = 0) { kokoroSpeedCheckCache.recordPass() }
    }

    @Test
    fun `a Kokoro sample refused for memory with the AI model loaded says so`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroVoiceOutputController.speak(any()) } returns VoiceOutputResult.Unavailable(KOKORO_LOW_MEMORY_MESSAGE)
        every { kokoroVoiceOutputController.isAiModelLoaded() } returns true
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleVoiceSample(VoiceSampleCard.KOKORO)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputCopy.KOKORO_SAMPLE_MEMORY_MESSAGE, viewModel.uiState.value.voiceSampleError)
    }

    @Test
    fun `a Kokoro sample refused for memory with no AI model loaded drops the model clause`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroVoiceOutputController.speak(any()) } returns VoiceOutputResult.Unavailable(KOKORO_LOW_MEMORY_MESSAGE)
        every { kokoroVoiceOutputController.isAiModelLoaded() } returns false
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleVoiceSample(VoiceSampleCard.KOKORO)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputCopy.KOKORO_SAMPLE_MEMORY_IDLE_MESSAGE, viewModel.uiState.value.voiceSampleError)
    }

    @Test
    fun `a non-memory Kokoro card sample failure keeps the existing retry line`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroVoiceOutputController.speak(any()) } returns
            VoiceOutputResult.Unavailable("Kokoro engine is not initialized.")
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleVoiceSample(VoiceSampleCard.KOKORO)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(SAMPLE_FAILED_MESSAGE, viewModel.uiState.value.voiceSampleError)
    }

    @Test
    fun `a non-memory Kokoro sample after a passing check keeps the generic Kokoro line`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroVoiceOutputController.measureSpeed(any()) } returns fastKokoro()
        coEvery { kokoroVoiceOutputController.speak(any()) } returns
            VoiceOutputResult.Unavailable("Kokoro engine is not initialized.")
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.setVoiceOutputEngine(VoiceOutputEngine.KokoroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputCopy.KOKORO_SAMPLE_FAILED_MESSAGE, viewModel.uiState.value.kokoroSampleError)
    }

    @Test
    fun `a Kokoro sample after a passing check refused for memory says why`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroVoiceOutputController.measureSpeed(any()) } returns fastKokoro()
        coEvery { kokoroVoiceOutputController.speak(any()) } returns VoiceOutputResult.Unavailable(KOKORO_LOW_MEMORY_MESSAGE)
        every { kokoroVoiceOutputController.isAiModelLoaded() } returns true
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.setVoiceOutputEngine(VoiceOutputEngine.KokoroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputCopy.KOKORO_SAMPLE_MEMORY_MESSAGE, viewModel.uiState.value.kokoroSampleError)
    }

    @Test
    fun `without a chat model the check cannot run and measures nothing`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { chatModelLoader.ensureLoaded() } returns ChatModelLoadResult.NoModelDownloaded
        testDispatcher.scheduler.advanceUntilIdle()
        val previous = viewModel.uiState.value.selectedOutputEngine

        viewModel.setVoiceOutputEngine(VoiceOutputEngine.KokoroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(previous, viewModel.uiState.value.selectedOutputEngine)
        assertEquals(KokoroSpeedUiState.CannotRun(KOKORO_NO_CHAT_MODEL_MESSAGE), viewModel.uiState.value.kokoroSpeed)
        coVerify(exactly = 0) { kokoroVoiceOutputController.measureSpeed(any()) }
    }

    @Test
    fun `a tap on kokoro without the pack only waits for the download and never measures`() = runTest {
        modelDownloadStates.value = KokoroSetup.kernelModels().associateWith { DownloadState.NotDownloaded }
        testDispatcher.scheduler.advanceUntilIdle()
        val previous = viewModel.uiState.value.selectedOutputEngine

        viewModel.setVoiceOutputEngine(VoiceOutputEngine.KokoroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(previous, viewModel.uiState.value.selectedOutputEngine)
        coVerify(exactly = 0) { kokoroVoiceOutputController.measureSpeed(any()) }
        coVerify(exactly = 0) { voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.KokoroExperimental) }
    }

    @Test
    fun `a finished download runs the check once, and a screen open with the pack present does not`() = runTest {
        modelDownloadStates.value = KokoroSetup.kernelModels().associateWith { DownloadState.NotDownloaded }
        coEvery { kokoroVoiceOutputController.measureSpeed(any()) } returns fastKokoro()
        testDispatcher.scheduler.advanceUntilIdle()

        modelDownloadStates.value = KokoroSetup.kernelModels().associateWith { DownloadState.Downloading(progress = 0.5f) }
        testDispatcher.scheduler.advanceUntilIdle()
        modelDownloadStates.value = kokoroDownloaded()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { kokoroVoiceOutputController.measureSpeed(any()) }
        assertEquals(VoiceOutputEngine.KokoroExperimental, viewModel.uiState.value.selectedOutputEngine)
    }

    @Test
    fun `opening the screen with the pack already downloaded does not run the check`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { kokoroVoiceOutputController.measureSpeed(any()) }
        coVerify(exactly = 0) { chatModelLoader.ensureLoaded() }
        assertEquals(KokoroSpeedUiState.Idle, viewModel.uiState.value.kokoroSpeed)
    }

    @Test
    fun `a tap on kokoro with the pack downloaded starts the check`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroVoiceOutputController.measureSpeed(any()) } returns fastKokoro()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.setVoiceOutputEngine(VoiceOutputEngine.KokoroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { kokoroVoiceOutputController.measureSpeed(any()) }
    }

    @Test
    fun `check again after a failed check runs the check again`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroVoiceOutputController.measureSpeed(any()) } returns slowKokoro()
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.setVoiceOutputEngine(VoiceOutputEngine.KokoroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.checkKokoroSpeed()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 2) { kokoroVoiceOutputController.measureSpeed(any()) }
    }

    @Test
    fun `leaving the screen mid-check still unloads kokoro`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        coEvery { kokoroVoiceOutputController.measureSpeed(any()) } throws
            kotlinx.coroutines.CancellationException("left settings")
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.checkKokoroSpeed()
        testDispatcher.scheduler.advanceUntilIdle()

        verify(exactly = 1) { kokoroVoiceOutputController.unloadEngine(any()) }
    }

    @Test
    fun `a pick of another engine during the check wins over a kokoro pass`() = runTest {
        modelDownloadStates.value = kokoroDownloaded()
        testDispatcher.scheduler.advanceUntilIdle()
        val previous = viewModel.uiState.value.selectedOutputEngine
        val other = viewModel.uiState.value.availableOutputEngines.first {
            it != previous && it != VoiceOutputEngine.KokoroExperimental
        }
        coEvery { kokoroVoiceOutputController.measureSpeed(any()) } coAnswers {
            viewModel.setVoiceOutputEngine(other)
            fastKokoro()
        }

        viewModel.setVoiceOutputEngine(VoiceOutputEngine.KokoroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(other, viewModel.uiState.value.selectedOutputEngine)
        assertEquals(KokoroSpeedUiState.Idle, viewModel.uiState.value.kokoroSpeed)
        verify(exactly = 1) { kokoroVoiceOutputController.unloadEngine(any()) }
    }

    @Test
    fun `release builds offer asr4all and start its model downloads`() = runTest {
        val releaseContext: Context = mockk(relaxed = true)
        every { releaseContext.applicationInfo } returns ApplicationInfo().apply { flags = 0 }
        val releaseViewModel = VoiceViewModel(
            androidNativeRecognitionSupport,
            voiceInputPreferences,
            voiceOutputPreferences,
            sherpaVoicePackDownloadManager,
            wakeWordPreferences,
            wakeWordDetector,
            modelDownloadManager,
            hardwareProfileDetector,
            releaseContext,
            sherpaVoiceOutputController,
            piperVoiceSetup,
            asr4allSizeSwitcher,
            termsAcceptancePreferences,
            kokoroVoiceOutputController,
            chatModelLoader,
            inflectMicroVoiceOutputController,
            androidTextToSpeechController,
            kokoroSpeedCheckCache,
            kokoroAutoCheck,
            inflectMicroAutoCheck,
            inflectSettingsCheck,
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(VoiceInputEngine.Asr4all in releaseViewModel.uiState.value.availableInputEngines)

        releaseViewModel.downloadSherpaStt(VoiceInputEngine.Asr4all)

        Asr4AllInstall.models(Asr4AllSize.M).forEach { model ->
            verify { modelDownloadManager.startDownload(model) }
        }
    }

    @Test
    fun `both Inflect graphs missing map to one downloadable logical model`() = runTest {
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            ModelAvailabilityState.NotDisplayed,
            viewModel.uiState.value.inflectMicroAvailability,
        )
    }

    @Test
    fun `either Inflect graph downloading maps to Preparing`() = runTest {
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            put(KernelModel.INFLECT_MICRO_DURATION, DownloadState.Downloading(progress = 0.4f))
            put(KernelModel.INFLECT_MICRO_DECODE, DownloadState.Error("stale partial file"))
        }
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(
            viewModel.uiState.value.inflectMicroAvailability
                is ModelAvailabilityState.Preparing,
        )
    }

    @Test
    fun `either Inflect graph error maps to retryable logical model`() = runTest {
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            put(KernelModel.INFLECT_MICRO_DURATION, DownloadState.Error("network timeout"))
            put(KernelModel.INFLECT_MICRO_DECODE, DownloadState.Downloaded("/models/decode.onnx"))
        }
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            ModelAvailabilityState.ActionRequired(
                ActionReason.DownloadFailed("network timeout"),
            ),
            viewModel.uiState.value.inflectMicroAvailability,
        )
    }

    @Test
    fun `Inflect is ready once both graphs and the selected Cori frontend are downloaded`() = runTest {
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            put(KernelModel.INFLECT_MICRO_DURATION, DownloadState.Downloaded("/models/duration.onnx"))
            put(KernelModel.INFLECT_MICRO_DECODE, DownloadState.Downloaded("/models/decode.onnx"))
        }
        sherpaDownloadStates.value = sherpaDownloadStates.value.toMutableMap().apply {
            put(SherpaPiperVoice.JennyDioco, VoicePackDownloadState.Downloaded("/voices/jenny"))
        }
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isInflectMicroReady)
    }

    @Test
    fun `partial Inflect graph availability never maps to ready`() = runTest {
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            put(
                KernelModel.INFLECT_MICRO_DURATION,
                DownloadState.Downloaded("/models/duration.onnx"),
            )
            put(KernelModel.INFLECT_MICRO_DECODE, DownloadState.NotDownloaded)
        }
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            ModelAvailabilityState.NotDisplayed,
            viewModel.uiState.value.inflectMicroAvailability,
        )
        assertFalse(viewModel.uiState.value.isInflectMicroReady)
    }

    @Test
    fun `setVoiceOutputEngine updates ui state immediately`() = runTest {
        viewModel.setVoiceOutputEngine(VoiceOutputEngine.SherpaExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            VoiceOutputEngine.SherpaExperimental,
            viewModel.uiState.value.selectedOutputEngine,
        )
        coVerify { voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.SherpaExperimental) }
    }

    @Test
    fun `tapping Inflect before prerequisites selects nothing and starts no downloads`() = runTest {
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.setVoiceOutputEngine(VoiceOutputEngine.InflectMicroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        assertNotEquals(
            VoiceOutputEngine.InflectMicroExperimental,
            viewModel.uiState.value.selectedOutputEngine,
        )
        assertFalse(viewModel.uiState.value.isInflectMicroReady)
        coVerify(exactly = 0) { voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.InflectMicroExperimental) }
        io.mockk.verify(exactly = 0) {
            modelDownloadManager.startDownload(any())
            sherpaVoicePackDownloadManager.startDownload(any())
        }
    }

    @Test
    fun `selecting Inflect while its bundle downloads does not select it (#2494)`() = runTest {
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            put(KernelModel.INFLECT_MICRO_DURATION, DownloadState.Downloading(progress = 0.4f))
            put(KernelModel.INFLECT_MICRO_DECODE, DownloadState.Error("stale partial file"))
        }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.setVoiceOutputEngine(VoiceOutputEngine.InflectMicroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        assertNotEquals(
            VoiceOutputEngine.InflectMicroExperimental,
            viewModel.uiState.value.selectedOutputEngine,
        )
        assertTrue(viewModel.uiState.value.inflectMicroAvailability is ModelAvailabilityState.Preparing)
    }

    @Test
    fun `selecting Inflect after a failed bundle keeps retryable state reachable`() = runTest {
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            put(KernelModel.INFLECT_MICRO_DURATION, DownloadState.Error("network timeout"))
            put(KernelModel.INFLECT_MICRO_DECODE, DownloadState.Downloaded("/models/decode.onnx"))
        }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.setVoiceOutputEngine(VoiceOutputEngine.InflectMicroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        assertNotEquals(
            VoiceOutputEngine.InflectMicroExperimental,
            viewModel.uiState.value.selectedOutputEngine,
        )
        assertEquals(
            ModelAvailabilityState.ActionRequired(ActionReason.DownloadFailed("network timeout")),
            viewModel.uiState.value.inflectMicroAvailability,
        )
    }

    @Test
    fun `Inflect logical download retries missing frontend when graphs are ready`() = runTest {
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            InflectMicroModelSpec.requiredModels.forEach { required ->
                put(
                    KernelModel.entries.first { it.fileName == required.fileName },
                    DownloadState.Downloaded("/models/${required.fileName}"),
                )
            }
        }
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            ModelAvailabilityState.NotDisplayed,
            viewModel.uiState.value.inflectMicroAvailability,
        )
        assertFalse(viewModel.uiState.value.isInflectMicroReady)
        viewModel.setVoiceOutputEngine(VoiceOutputEngine.InflectMicroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        assertNotEquals(
            VoiceOutputEngine.InflectMicroExperimental,
            viewModel.uiState.value.selectedOutputEngine,
        )
        io.mockk.verify(exactly = 0) {
            modelDownloadManager.startDownload(any())
            sherpaVoicePackDownloadManager.startDownload(any())
        }

        viewModel.downloadInflectMicro()

        io.mockk.verify(exactly = 0) {
            modelDownloadManager.startDownload(any())
        }
        io.mockk.verify(exactly = 1) {
            sherpaVoicePackDownloadManager.startDownload(SherpaPiperVoice.JennyDioco)
        }
    }

    @Test
    fun `setVoiceOutputEngine accepts Inflect when all required assets are ready`() = runTest {
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            InflectMicroModelSpec.requiredModels.forEach { required ->
                put(
                    KernelModel.entries.first { it.fileName == required.fileName },
                    DownloadState.Downloaded("/models/${required.fileName}"),
                )
            }
        }
        sherpaDownloadStates.value = sherpaDownloadStates.value.toMutableMap().apply {
            put(SherpaPiperVoice.JennyDioco, VoicePackDownloadState.Downloaded("/voices/jenny"))
        }
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isInflectMicroReady)
        assertEquals(ModelAvailabilityState.Ready, viewModel.uiState.value.inflectMicroAvailability)
        viewModel.setVoiceOutputEngine(VoiceOutputEngine.InflectMicroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            VoiceOutputEngine.InflectMicroExperimental,
            viewModel.uiState.value.selectedOutputEngine,
        )
        coVerify {
            voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.InflectMicroExperimental)
        }
    }

    @Test
    fun `changing selected Sherpa voice recomputes Inflect readiness`() = runTest {
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            InflectMicroModelSpec.requiredModels.forEach { required ->
                put(
                    KernelModel.entries.first { it.fileName == required.fileName },
                    DownloadState.Downloaded("/models/${required.fileName}"),
                )
            }
        }
        sherpaDownloadStates.value = mapOf(
            SherpaPiperVoice.SemaineMedium to VoicePackDownloadState.Downloaded("/voices/semaine"),
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(SherpaPiperVoice.JennyDioco, viewModel.uiState.value.selectedSherpaVoice)
        assertEquals(false, viewModel.uiState.value.isInflectMicroReady)

        selectedSherpaVoice.value = SherpaPiperVoice.SemaineMedium
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isSelectedSherpaVoiceDownloaded)
        assertTrue(viewModel.uiState.value.isInflectMicroReady)
    }

    @Test
    fun `keeps Inflect selected when a required graph becomes unavailable`() = runTest {
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            InflectMicroModelSpec.requiredModels.forEach { required ->
                put(
                    KernelModel.entries.first { it.fileName == required.fileName },
                    DownloadState.Downloaded("/models/${required.fileName}"),
                )
            }
        }
        sherpaDownloadStates.value = sherpaDownloadStates.value.toMutableMap().apply {
            put(SherpaPiperVoice.JennyDioco, VoicePackDownloadState.Downloaded("/voices/jenny"))
        }
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.setVoiceOutputEngine(VoiceOutputEngine.InflectMicroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(VoiceOutputEngine.InflectMicroExperimental, viewModel.uiState.value.selectedOutputEngine)

        val durationModel = KernelModel.entries.first {
            it.fileName == InflectMicroModelSpec.requiredModels.first().fileName
        }
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            put(durationModel, DownloadState.NotDownloaded)
        }
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputEngine.InflectMicroExperimental, viewModel.uiState.value.selectedOutputEngine)
        assertFalse(viewModel.uiState.value.isInflectMicroReady)
        coVerify(exactly = 0) {
            voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.AndroidTts)
        }
    }

    @Test
    fun `keeps Inflect selected when the selected Sherpa voice becomes unavailable`() = runTest {
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            InflectMicroModelSpec.requiredModels.forEach { required ->
                put(
                    KernelModel.entries.first { it.fileName == required.fileName },
                    DownloadState.Downloaded("/models/${required.fileName}"),
                )
            }
        }
        sherpaDownloadStates.value = sherpaDownloadStates.value.toMutableMap().apply {
            put(SherpaPiperVoice.JennyDioco, VoicePackDownloadState.Downloaded("/voices/jenny"))
        }
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.setVoiceOutputEngine(VoiceOutputEngine.InflectMicroExperimental)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(VoiceOutputEngine.InflectMicroExperimental, viewModel.uiState.value.selectedOutputEngine)

        sherpaDownloadStates.value = sherpaDownloadStates.value.toMutableMap().apply {
            put(SherpaPiperVoice.JennyDioco, VoicePackDownloadState.NotDownloaded)
        }
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputEngine.InflectMicroExperimental, viewModel.uiState.value.selectedOutputEngine)
        assertFalse(viewModel.uiState.value.isInflectMicroReady)
        coVerify(exactly = 0) {
            voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.AndroidTts)
        }
    }
    @Test
    fun `setSherpaVoice updates ui state immediately`() = runTest {
        sherpaDownloadStates.value = mapOf(
            SherpaPiperVoice.NorthernEnglishMale to VoicePackDownloadState.Downloaded("/voices/northern"),
        )
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.setSherpaVoice(SherpaPiperVoice.NorthernEnglishMale)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            SherpaPiperVoice.NorthernEnglishMale,
            viewModel.uiState.value.selectedSherpaVoice,
        )
        coVerify { voiceOutputPreferences.setSelectedSherpaVoice(SherpaPiperVoice.NorthernEnglishMale) }
    }

    @Test
    fun `setSherpaVoice ignores undownloaded voices`() = runTest {
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.setSherpaVoice(SherpaPiperVoice.NorthernEnglishMale)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(SherpaPiperVoice.JennyDioco, viewModel.uiState.value.selectedSherpaVoice)
        coVerify(exactly = 0) {
            voiceOutputPreferences.setSelectedSherpaVoice(SherpaPiperVoice.NorthernEnglishMale)
        }
    }
    @Test
    fun `release builds ignore setSherpaVoice for hidden voices`() = runTest {
        val releaseContext: Context = mockk(relaxed = true)
        every { releaseContext.applicationInfo } returns ApplicationInfo().apply { flags = 0 }
        sherpaDownloadStates.value = mapOf(
            SherpaPiperVoice.SemaineMedium to VoicePackDownloadState.Downloaded("/voices/semaine"),
        )
        val releaseViewModel = VoiceViewModel(
            androidNativeRecognitionSupport,
            voiceInputPreferences,
            voiceOutputPreferences,
            sherpaVoicePackDownloadManager,
            wakeWordPreferences,
            wakeWordDetector,
            modelDownloadManager,
            hardwareProfileDetector,
            releaseContext,
            sherpaVoiceOutputController,
            piperVoiceSetup,
            asr4allSizeSwitcher,
            termsAcceptancePreferences,
            kokoroVoiceOutputController,
            chatModelLoader,
            inflectMicroVoiceOutputController,
            androidTextToSpeechController,
            kokoroSpeedCheckCache,
            kokoroAutoCheck,
            inflectMicroAutoCheck,
            inflectSettingsCheck,
        )
        testDispatcher.scheduler.advanceUntilIdle()

        releaseViewModel.setSherpaVoice(SherpaPiperVoice.SemaineMedium)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            SherpaPiperVoice.JennyDioco,
            releaseViewModel.uiState.value.selectedSherpaVoice,
        )
        coVerify(exactly = 0) {
            voiceOutputPreferences.setSelectedSherpaVoice(SherpaPiperVoice.SemaineMedium)
        }
    }

    @Test
    fun `Sherpa download flags reflect available and selected voices`() = runTest {
        sherpaDownloadStates.value = mapOf(
            SherpaPiperVoice.JennyDioco to VoicePackDownloadState.Downloaded("/voices/jenny"),
            SherpaPiperVoice.AlanMedium to VoicePackDownloadState.Downloaded("/voices/alan"),
        )
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value.hasDownloadedSherpaVoice)
        assertTrue(viewModel.uiState.value.isSelectedSherpaVoiceDownloaded)
    }

    @Test
    fun `downloadSherpaVoice delegates to the voice pack download manager`() = runTest {
        viewModel.downloadSherpaVoice(SherpaPiperVoice.JennyDioco)

        io.mockk.verify { sherpaVoicePackDownloadManager.startDownload(SherpaPiperVoice.JennyDioco) }
    }
    @Test
    fun `release builds ignore downloadSherpaVoice for hidden voices`() = runTest {
        val releaseContext: Context = mockk(relaxed = true)
        every { releaseContext.applicationInfo } returns ApplicationInfo().apply { flags = 0 }
        val releaseViewModel = VoiceViewModel(
            androidNativeRecognitionSupport,
            voiceInputPreferences,
            voiceOutputPreferences,
            sherpaVoicePackDownloadManager,
            wakeWordPreferences,
            wakeWordDetector,
            modelDownloadManager,
            hardwareProfileDetector,
            releaseContext,
            sherpaVoiceOutputController,
            piperVoiceSetup,
            asr4allSizeSwitcher,
            termsAcceptancePreferences,
            kokoroVoiceOutputController,
            chatModelLoader,
            inflectMicroVoiceOutputController,
            androidTextToSpeechController,
            kokoroSpeedCheckCache,
            kokoroAutoCheck,
            inflectMicroAutoCheck,
            inflectSettingsCheck,
        )
        testDispatcher.scheduler.advanceUntilIdle()

        releaseViewModel.downloadSherpaVoice(SherpaPiperVoice.SemaineMedium)

        io.mockk.verify(exactly = 0) {
            sherpaVoicePackDownloadManager.startDownload(SherpaPiperVoice.SemaineMedium)
        }
    }

    @Test
    fun `cancelSherpaVoiceDownload delegates to the voice pack download manager`() = runTest {
        viewModel.cancelSherpaVoiceDownload(SherpaPiperVoice.SouthernEnglishFemale)

        io.mockk.verify {
            sherpaVoicePackDownloadManager.cancelDownload(SherpaPiperVoice.SouthernEnglishFemale)
        }
    }

    @Test
    fun `deleteSherpaVoice delegates to the voice pack download manager`() = runTest {
        viewModel.deleteSherpaVoice(SherpaPiperVoice.NorthernEnglishMale)

        io.mockk.verify { sherpaVoicePackDownloadManager.deleteVoice(SherpaPiperVoice.NorthernEnglishMale) }
    }

    @Test
    fun `downloadInflectMicro starts each missing graph and frontend exactly once`() = runTest {
        viewModel.downloadInflectMicro()

        io.mockk.verify(exactly = 1) {
            modelDownloadManager.startDownload(KernelModel.INFLECT_MICRO_DURATION)
            modelDownloadManager.startDownload(KernelModel.INFLECT_MICRO_DECODE)
            sherpaVoicePackDownloadManager.startDownload(SherpaPiperVoice.JennyDioco)
        }
    }

    @Test
    fun `downloadInflectMicro skips downloaded frontend and starts missing graphs`() = runTest {
        sherpaDownloadStates.value = sherpaDownloadStates.value.toMutableMap().apply {
            put(SherpaPiperVoice.JennyDioco, VoicePackDownloadState.Downloaded("/voices/jenny"))
        }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.downloadInflectMicro()

        io.mockk.verify(exactly = 1) {
            modelDownloadManager.startDownload(KernelModel.INFLECT_MICRO_DURATION)
            modelDownloadManager.startDownload(KernelModel.INFLECT_MICRO_DECODE)
        }
        io.mockk.verify(exactly = 0) {
            sherpaVoicePackDownloadManager.startDownload(any())
        }
    }

    @Test
    fun `cancelInflectMicroDownload stops a running Cori pack shown on the Inflect row when Piper is not selected`() = runTest {
        io.mockk.every { sherpaVoicePackDownloadManager.cancelDownload(any()) } just Runs
        sherpaDownloadStates.value = sherpaDownloadStates.value.toMutableMap().apply {
            put(SherpaPiperVoice.JennyDioco, VoicePackDownloadState.Downloading(progress = 0.2f))
        }
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            put(KernelModel.INFLECT_MICRO_DURATION, DownloadState.Downloading(progress = 0.4f))
        }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.cancelInflectMicroDownload()

        io.mockk.verify(exactly = 1) {
            modelDownloadManager.cancelDownload(KernelModel.INFLECT_MICRO_DURATION)
            sherpaVoicePackDownloadManager.cancelDownload(SherpaPiperVoice.JennyDioco)
        }
    }

    @Test
    fun `cancelInflectMicroDownload still stops Cori after the view model is recreated`() = runTest {
        io.mockk.every { sherpaVoicePackDownloadManager.cancelDownload(any()) } just Runs
        sherpaDownloadStates.value = sherpaDownloadStates.value.toMutableMap().apply {
            put(SherpaPiperVoice.JennyDioco, VoicePackDownloadState.Downloading(progress = 0.2f))
        }
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            put(KernelModel.INFLECT_MICRO_DURATION, DownloadState.Downloading(progress = 0.4f))
        }
        val recreated = newViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        recreated.cancelInflectMicroDownload()

        io.mockk.verify(exactly = 1) { sherpaVoicePackDownloadManager.cancelDownload(SherpaPiperVoice.JennyDioco) }
    }

    @Test
    fun `cancelInflectMicroDownload leaves the Cori pack running when Piper is the selected engine`() = runTest {
        io.mockk.every { sherpaVoicePackDownloadManager.cancelDownload(any()) } just Runs
        selectedOutputEngine.value = VoiceOutputEngine.SherpaExperimental
        sherpaDownloadStates.value = sherpaDownloadStates.value.toMutableMap().apply {
            put(SherpaPiperVoice.JennyDioco, VoicePackDownloadState.Downloading(progress = 0.2f))
        }
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            put(KernelModel.INFLECT_MICRO_DURATION, DownloadState.Downloading(progress = 0.4f))
        }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.cancelInflectMicroDownload()

        io.mockk.verify(exactly = 0) { sherpaVoicePackDownloadManager.cancelDownload(any()) }
    }

    @Test
    fun `setWakeWordThreshold persists selected value`() = runTest {
        viewModel.setWakeWordThreshold(0.75f)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0.75f, viewModel.uiState.value.wakeWordThreshold, 0.0001f)
        coVerify(exactly = 1) { wakeWordPreferences.setConfidenceThreshold(0.75f) }
    }

    @Test
    fun `threshold persistence completes after view model cancellation`() = runTest {

        viewModel.setWakeWordThreshold(0.85f)
        viewModel.viewModelScope.cancel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0.85f, wakeWordThreshold.value, 0.0001f)
    }

    @Test
    fun `persisted threshold is observed by a fresh voice consumer`() = runTest {
        viewModel.setWakeWordThreshold(0.85f)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0.85f, wakeWordThreshold.value, 0.0001f)
        val recreatedViewModel = newViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0.85f, recreatedViewModel.uiState.value.wakeWordThreshold, 0.0001f)
    }

    @Test
    fun `missing persisted threshold keeps 75 percent default`() = runTest {
        wakeWordThreshold.value = WAKE_WORD_DEFAULT_THRESHOLD
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(WAKE_WORD_DEFAULT_THRESHOLD, viewModel.uiState.value.wakeWordThreshold, 0.0001f)
    }

    @Test
    fun `initially unfocused slider field does not commit its default`() {
        assertFalse(shouldCommitTextOnFocusLost(wasFocused = false, isFocused = false))
        assertTrue(shouldCommitTextOnFocusLost(wasFocused = true, isFocused = false))
    }

    @Test
    fun `setHeyJandalEnabled true updates state and persists`() = runTest {
        viewModel.setHeyJandalEnabled(true)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(true, viewModel.uiState.value.heyJandalEnabled)
        coVerify { wakeWordPreferences.setHeyJandalEnabled(true) }
    }

    @Test
    fun `setHeyJandalEnabled false updates state and persists`() = runTest {
        viewModel.setHeyJandalEnabled(false)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(false, viewModel.uiState.value.heyJandalEnabled)
        coVerify { wakeWordPreferences.setHeyJandalEnabled(false) }
    }

    // ── Hey Jandal mic readiness enforcement ─────────────────────────────

    @Test
    fun `enforce with Granted leaves enabled Hey Jandal alone`() = runTest {
        viewModel.setHeyJandalEnabled(true)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(true, viewModel.uiState.value.heyJandalEnabled)

        viewModel.enforceHeyJandalMicReadiness(MicrophoneReadiness.Granted)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(true, viewModel.uiState.value.heyJandalEnabled)
    }

    @Test
    fun `enforce with NotGranted disables Hey Jandal`() = runTest {
        viewModel.setHeyJandalEnabled(true)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(true, viewModel.uiState.value.heyJandalEnabled)

        viewModel.enforceHeyJandalMicReadiness(MicrophoneReadiness.NotGranted)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(false, viewModel.uiState.value.heyJandalEnabled)
    }

    @Test
    fun `enforce with Unknown disables Hey Jandal`() = runTest {
        viewModel.setHeyJandalEnabled(true)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.enforceHeyJandalMicReadiness(MicrophoneReadiness.Unknown)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(false, viewModel.uiState.value.heyJandalEnabled)
    }

    @Test
    fun `enforce does nothing when Hey Jandal is already disabled`() = runTest {
        viewModel.enforceHeyJandalMicReadiness(MicrophoneReadiness.NotGranted)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(false, viewModel.uiState.value.heyJandalEnabled)
    }
    @Test
    fun `refreshAssistantStatus updates isDefaultAssistant to true when role granted`() {
        viewModel.refreshAssistantStatus(isRoleHeld = true)

        assertTrue(viewModel.uiState.value.isDefaultAssistant)
    }

    @Test
    fun `refreshAssistantStatus updates isDefaultAssistant to false when role denied`() {
        viewModel.refreshAssistantStatus(isRoleHeld = false)

        assertTrue(!viewModel.uiState.value.isDefaultAssistant)
    }

    @Test
    fun `refreshAssistantStatus is independent of microphone permission state`() {
        // Set mic permission to denied
        viewModel.enforceHeyJandalMicReadiness(MicrophoneReadiness.NotGranted)
        testDispatcher.scheduler.advanceUntilIdle()

        // Grant assistant role — should not be affected by mic permission state
        viewModel.refreshAssistantStatus(isRoleHeld = true)

        assertTrue(viewModel.uiState.value.isDefaultAssistant)
    }

    @Test
    fun `setAsr4allSize hands the choice to the switcher`() = runTest {
        viewModel.setAsr4allSize(Asr4AllSize.L)
        verify(exactly = 1) { asr4allSizeSwitcher.select(Asr4AllSize.L) }
    }

    @Test
    fun `the asr4all card shows the size being downloaded, not the installed one`() = runTest {
        modelDownloadStates.value = modelDownloadStates.value +
            Asr4AllInstall.models(Asr4AllSize.M).associateWith { DownloadState.Downloaded("/models/${it.fileName}") }
        viewModel.uiState.first { it.sherpaSttStates[VoiceInputEngine.Asr4all]?.isDownloaded == true }

        asr4allSwitchState.value = Asr4allSwitchState(pendingSize = Asr4AllSize.L)
        viewModel.uiState.first { it.asr4allPendingSize == Asr4AllSize.L }
        assertTrue(
            viewModel.uiState.value.sherpaSttStates[VoiceInputEngine.Asr4all]?.isDownloaded == false,
            "the card shows the size being downloaded, not the installed one",
        )
    }

    @Test
    fun `a failed size switch shows its message while the installed size stays ready`() = runTest {
        modelDownloadStates.value = modelDownloadStates.value +
            Asr4AllInstall.models(Asr4AllSize.M).associateWith { DownloadState.Downloaded("/models/${it.fileName}") }
        viewModel.uiState.first { it.sherpaSttStates[VoiceInputEngine.Asr4all]?.isDownloaded == true }

        asr4allSwitchState.value = Asr4allSwitchState(
            failure = Asr4allSwitchFailure(Asr4AllSize.L, "Could not switch to L."),
        )
        viewModel.uiState.first { it.asr4allSwitchFailure != null }

        assertEquals("Could not switch to L.", viewModel.uiState.value.asr4allSwitchFailure)
        assertTrue(viewModel.uiState.value.sherpaSttStates[VoiceInputEngine.Asr4all]?.isDownloaded == true)
    }

    @Test
    fun `cancelling an asr4all download cancels the switcher`() = runTest {
        viewModel.cancelSherpaSttDownload(VoiceInputEngine.Asr4all)
        verify(exactly = 1) { asr4allSizeSwitcher.cancel() }
    }

    @Test
    fun `deleting asr4all converges the selection to Auto once the switcher deletes`() = runTest {
        coEvery { asr4allSizeSwitcher.deleteActive() } returns true
        viewModel.setVoiceInputEngine(VoiceInputEngine.Asr4all)
        viewModel.deleteSherpaStt(VoiceInputEngine.Asr4all)
        viewModel.uiState.first { it.selectedInputEngine == VoiceInputEngine.Auto }
        testDispatcher.scheduler.advanceUntilIdle() // the Auto preference write is launched on Main after the state flip
        coVerify(exactly = 1) { voiceInputPreferences.setSelectedEngine(VoiceInputEngine.Auto) }
    }

    @Test
    fun `a stale Terms refusal is hidden once Terms are accepted, even if it arrives first`() = runTest {
        asr4allSwitchState.value = Asr4allSwitchState(
            failure = Asr4allSwitchFailure(Asr4AllSize.L, TERMS_NOT_ACCEPTED_MESSAGE),
        )
        viewModel.uiState.first { it.asr4allSwitchFailure == TERMS_NOT_ACCEPTED_MESSAGE }

        termsRecord.value = TermsAcceptanceRecord(acceptedVersion = TERMS_VERSION)
        viewModel.uiState.first { it.termsAccepted == true && it.asr4allSwitchFailure == null }
    }

    @Test
    fun `a Terms refusal stays visible while Terms are not accepted`() = runTest {
        asr4allSwitchState.value = Asr4allSwitchState(
            failure = Asr4allSwitchFailure(Asr4AllSize.L, TERMS_NOT_ACCEPTED_MESSAGE),
        )
        viewModel.uiState.first { it.asr4allSwitchFailure == TERMS_NOT_ACCEPTED_MESSAGE }
        assertEquals(false, viewModel.uiState.value.termsAccepted)
    }

    @Test
    fun `Check again measures Inflect even when a pass is stored (#2494)`() = runTest {
        every { voiceOutputPreferences.inflectSpeedPass } returns MutableStateFlow("stored-pass")
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            InflectMicroModelSpec.requiredModels.forEach { required ->
                put(
                    KernelModel.entries.first { it.fileName == required.fileName },
                    DownloadState.Downloaded("/models/${required.fileName}"),
                )
            }
        }
        sherpaDownloadStates.value = sherpaDownloadStates.value.toMutableMap().apply {
            put(SherpaPiperVoice.JennyDioco, VoicePackDownloadState.Downloaded("/voices/jenny"))
        }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { inflectMicroVoiceOutputController.measureSpeed(any(), any()) }
    }

    @Test
    fun `a check tapped while the Inflect download runs says it waits for the download (#2494)`() = runTest {
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            put(KernelModel.INFLECT_MICRO_DURATION, DownloadState.Downloading(progress = 0.4f))
        }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            KokoroSpeedUiState.CannotRun(INFLECT_STILL_DOWNLOADING_MESSAGE),
            viewModel.uiState.value.inflectSpeed,
        )
        coVerify(exactly = 0) { inflectMicroVoiceOutputController.measureSpeed(any(), any()) }
    }

    /** Inflect's graphs and the chat model's Sherpa voice on disk, so a Settings Inflect check can run (#2594). */
    private fun inflectReadyForCheck() {
        modelDownloadStates.value = modelDownloadStates.value.toMutableMap().apply {
            InflectMicroModelSpec.requiredModels.forEach { required ->
                put(
                    KernelModel.entries.first { it.fileName == required.fileName },
                    DownloadState.Downloaded("/models/${required.fileName}"),
                )
            }
        }
        sherpaDownloadStates.value = sherpaDownloadStates.value.toMutableMap().apply {
            put(SherpaPiperVoice.JennyDioco, VoicePackDownloadState.Downloaded("/voices/jenny"))
        }
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `a memory-short Inflect check leaves the stored Inflect pass unchanged (#2594)`() = runTest {
        inflectReadyForCheck()
        coEvery { inflectMicroVoiceOutputController.measureSpeed(any(), any()) } returns KokoroSpeedResult.Unavailable(
            message = inflectLowMemoryMessage(),
            details = "MemAvailable=1000 MiB threshold=1280 MiB",
            memoryShort = true,
        )

        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { inflectMicroVoiceOutputController.measureSpeed(any(), any()) }
        coVerify(exactly = 0) { voiceOutputPreferences.setInflectSpeedPass(any()) }
    }

    @Test
    fun `a real Inflect pass in Settings stores the pass (#2594)`() = runTest {
        inflectReadyForCheck()

        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { voiceOutputPreferences.setInflectSpeedPass(match { it != null }) }
    }

    @Test
    fun `a non-memory Inflect failure in Settings clears the stored pass (#2594)`() = runTest {
        inflectReadyForCheck()
        coEvery { inflectMicroVoiceOutputController.measureSpeed(any(), any()) } returns KokoroSpeedResult.Unavailable("Inflect runner is not initialized.")

        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { voiceOutputPreferences.setInflectSpeedPass(null) }
    }

    @Test
    fun `a real Inflect fail in Settings clears the stored pass (#2594)`() = runTest {
        inflectReadyForCheck()
        coEvery { inflectMicroVoiceOutputController.measureSpeed(any(), any()) } returns KokoroSpeedResult.Measured(
            audioSeconds = 10.0,
            synthesisSeconds = 10.0,
            firstChunkSeconds = 0.1,
            peakMemoryMb = 900L,
        )

        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { voiceOutputPreferences.setInflectSpeedPass(null) }
    }

    /** A chat model load that cannot be cancelled and finishes only when [gate] is completed (a native init). */
    private fun uncancellableLoad(gate: CompletableDeferred<ChatModelLoadResult>) {
        coEvery { chatModelLoader.ensureLoaded() } coAnswers {
            withContext(NonCancellable) { gate.await() }
        }
    }

    @Test
    fun `a screen reopened during a stuck check shows the retry at the bound, and a tap does not start a second load (#2840)`() = runTest {
        inflectReadyForCheck()
        val gate = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(gate)
        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceTimeBy(INFLECT_CHECK_TIMEOUT_MS + 1)
        testDispatcher.scheduler.runCurrent()
        viewModel.viewModelScope.cancel()

        // The user comes back while the native load is still stuck: the new screen must not say "Getting ready".
        viewModel = newViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(
            KokoroSpeedUiState.CannotRun(INFLECT_CHECK_TIMED_OUT_MESSAGE, null),
            viewModel.uiState.value.inflectSpeed,
        )

        // Check again on the reopened screen joins the stuck check: no second load, and it ends at its own bound.
        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceTimeBy(INFLECT_CHECK_TIMEOUT_MS + 1)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(
            KokoroSpeedUiState.CannotRun(INFLECT_CHECK_TIMED_OUT_MESSAGE, null),
            viewModel.uiState.value.inflectSpeed,
        )
        coVerify(exactly = 1) { chatModelLoader.ensureLoaded() }

        // Release the stuck load so the shared lock is free for later tests.
        gate.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `a pass that finishes after the screen was left is stored, selects Inflect and keeps its runner (#2868)`() = runTest {
        inflectReadyForCheck()
        val gate = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(gate)
        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.runCurrent()
        viewModel.viewModelScope.cancel()

        gate.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { voiceOutputPreferences.setInflectSpeedPass(match { it != null }) }
        assertEquals(VoiceOutputEngine.InflectMicroExperimental, selectedOutputEngine.value)
        coVerify(exactly = 0) { inflectMicroVoiceOutputController.unloadEngine() }
    }

    @Test
    fun `a fail that finishes after the screen was left shows on a reopened card (#2868)`() = runTest {
        inflectReadyForCheck()
        coEvery { inflectMicroVoiceOutputController.measureSpeed(any(), any()) } returns slowKokoroAsInflect()
        val gate = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(gate)
        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.runCurrent()
        viewModel.viewModelScope.cancel()

        gate.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel = newViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { voiceOutputPreferences.setInflectSpeedPass(null) }
        assertTrue(viewModel.uiState.value.inflectSpeed is KokoroSpeedUiState.Failed)
        assertEquals(VoiceOutputEngine.AndroidTts, viewModel.uiState.value.selectedOutputEngine)
    }

    @Test
    fun `an abandoned pass does not select Inflect over a voice picked after leaving (#2868)`() = runTest {
        inflectReadyForCheck()
        val gate = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(gate)
        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.runCurrent()
        viewModel.viewModelScope.cancel()

        // The user picks another voice while the check is still running.
        selectedOutputEngine.value = VoiceOutputEngine.KokoroExperimental
        gate.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputEngine.KokoroExperimental, selectedOutputEngine.value)
        coVerify(exactly = 0) { voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.InflectMicroExperimental) }
    }

    @Test
    fun `a memory refusal from an abandoned check shows on a reopened card (#2868)`() = runTest {
        inflectReadyForCheck()
        coEvery { inflectMicroVoiceOutputController.measureSpeed(any(), any()) } returns
            KokoroSpeedResult.Unavailable("Not enough memory to check Inflect Micro.", memoryShort = true)
        val gate = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(gate)
        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.runCurrent()
        viewModel.viewModelScope.cancel()

        gate.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel = newViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        val speed = viewModel.uiState.value.inflectSpeed
        assertTrue(speed is KokoroSpeedUiState.Failed && speed.memoryShort)
        coVerify(exactly = 0) { voiceOutputPreferences.setInflectSpeedPass(match { it != null }) }
    }

    @Test
    fun `a settled abandoned result is shown once and gone on the next visit (#2868)`() = runTest {
        inflectReadyForCheck()
        coEvery { inflectMicroVoiceOutputController.measureSpeed(any(), any()) } returns slowKokoroAsInflect()
        val gate = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(gate)
        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.runCurrent()
        viewModel.viewModelScope.cancel()

        gate.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel = newViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.inflectSpeed is KokoroSpeedUiState.Failed)

        viewModel = newViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(viewModel.uiState.value.inflectSpeed is KokoroSpeedUiState.Failed)
    }

    @Test
    fun `an abandoned fail shows on a reopened card for a Piper user (#2868)`() = runTest {
        selectedOutputEngine.value = VoiceOutputEngine.SherpaExperimental
        inflectReadyForCheck()
        coEvery { inflectMicroVoiceOutputController.measureSpeed(any(), any()) } returns slowKokoroAsInflect()
        val gate = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(gate)
        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.runCurrent()
        viewModel.viewModelScope.cancel()

        gate.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel = newViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value.inflectSpeed is KokoroSpeedUiState.Failed)
        assertEquals(VoiceOutputEngine.SherpaExperimental, viewModel.uiState.value.selectedOutputEngine)
    }

    @Test
    fun `a newer settled result survives acknowledging an older one (#2868)`() = runTest {
        inflectReadyForCheck()
        coEvery { inflectMicroVoiceOutputController.measureSpeed(any(), any()) } returns slowKokoroAsInflect()
        val gate1 = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(gate1)
        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.runCurrent()
        viewModel.viewModelScope.cancel()
        gate1.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.advanceUntilIdle()
        val first = inflectSettingsCheck.status.value as InflectSettingsCheckStatus.Settled

        // A second abandoned check settles before the first is acknowledged.
        val gate2 = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(gate2)
        val work = inflectSettingsCheck.join(VoiceOutputEngine.AndroidTts)
        testDispatcher.scheduler.advanceUntilIdle()
        gate2.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.advanceUntilIdle()
        inflectSettingsCheck.leave(work, VoiceOutputEngine.AndroidTts, applied = false)
        testDispatcher.scheduler.advanceUntilIdle()

        val second = inflectSettingsCheck.status.value as InflectSettingsCheckStatus.Settled
        assertTrue(first !== second)
        inflectSettingsCheck.acknowledgeSettled(first)
        assertTrue(inflectSettingsCheck.status.value === second)
    }

    @Test
    fun `a late pass after the bound is ignored, and a reopened card keeps the retry (#2840)`() = runTest {
        inflectReadyForCheck()
        val gate = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(gate)
        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceTimeBy(INFLECT_CHECK_TIMEOUT_MS + 1)
        testDispatcher.scheduler.runCurrent()
        viewModel.viewModelScope.cancel()
        viewModel = newViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.inflectSpeed is KokoroSpeedUiState.CannotRun)

        // The stuck load finishes after the bound: its pass is ignored, so Inflect is not selected and the retry stays.
        gate.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputEngine.AndroidTts, viewModel.uiState.value.selectedOutputEngine)
        assertTrue(viewModel.uiState.value.inflectSpeed is KokoroSpeedUiState.CannotRun)
        coVerify(exactly = 0) { inflectMicroVoiceOutputController.measureSpeed(any(), any()) }
    }

    @Test
    fun `a first-time Inflect pass selects Inflect and leaves its runner loaded (#2840)`() = runTest {
        inflectReadyForCheck()

        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputEngine.InflectMicroExperimental, viewModel.uiState.value.selectedOutputEngine)
        coVerify(exactly = 0) { inflectMicroVoiceOutputController.unloadEngine() }
    }

    @Test
    fun `a check whose screen was left does not unload a runner selected meanwhile (#2840)`() = runTest {
        inflectReadyForCheck()
        val gate = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(gate)
        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.runCurrent()

        viewModel.viewModelScope.cancel()
        selectedOutputEngine.value = VoiceOutputEngine.InflectMicroExperimental
        gate.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { inflectMicroVoiceOutputController.unloadEngine() }
    }

    @Test
    fun `a failed Inflect check frees its runner once the result is applied (#2840)`() = runTest {
        inflectReadyForCheck()
        coEvery { inflectMicroVoiceOutputController.measureSpeed(any(), any()) } returns slowKokoroAsInflect()

        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputEngine.AndroidTts, viewModel.uiState.value.selectedOutputEngine)
        coVerify(exactly = 1) { inflectMicroVoiceOutputController.unloadEngine() }
    }

    @Test
    fun `a stuck Inflect load ends in a retry at the bound, and Check again waits on it instead of overlapping (#2840)`() = runTest {
        inflectReadyForCheck()
        val gate = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(gate)

        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceTimeBy(INFLECT_CHECK_TIMEOUT_MS - 1)
        assertTrue(viewModel.uiState.value.inflectSpeed is KokoroSpeedUiState.Checking)
        testDispatcher.scheduler.advanceTimeBy(2)
        testDispatcher.scheduler.runCurrent()

        assertEquals(
            KokoroSpeedUiState.CannotRun(INFLECT_CHECK_TIMED_OUT_MESSAGE, null),
            viewModel.uiState.value.inflectSpeed,
        )
        coVerify(exactly = 0) { inflectMicroVoiceOutputController.measureSpeed(any(), any()) }
        assertEquals(VoiceOutputEngine.AndroidTts, viewModel.uiState.value.selectedOutputEngine)

        // Check again during the stall: it waits on the same load, so the load is not started a second time.
        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.inflectSpeed is KokoroSpeedUiState.CannotRun)
        coVerify(exactly = 1) { chatModelLoader.ensureLoaded() }

        // The load frees: the next Check again finds the model ready and selects Inflect.
        gate.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.advanceUntilIdle()
        // The stuck check's late result is ignored after the bound (#2840): nothing is stored before the final tap.
        coVerify(exactly = 0) { voiceOutputPreferences.setInflectSpeedPass(match { it != null }) }
        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputEngine.InflectMicroExperimental, viewModel.uiState.value.selectedOutputEngine)
    }

    @Test
    fun `an Inflect check queued behind another owner of the check lock ends in a retry (#2840)`() = runTest {
        inflectReadyForCheck()
        voiceSpeedCheckLock.lock("other-owner")
        try {
            viewModel.checkInflectSpeedAgain()
            testDispatcher.scheduler.advanceTimeBy(INFLECT_CHECK_TIMEOUT_MS + 1)
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(
                KokoroSpeedUiState.CannotRun(INFLECT_CHECK_TIMED_OUT_MESSAGE, null),
                viewModel.uiState.value.inflectSpeed,
            )
            coVerify(exactly = 0) { inflectMicroVoiceOutputController.measureSpeed(any(), any()) }
        } finally {
            voiceSpeedCheckLock.unlock("other-owner")
        }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(VoiceOutputEngine.InflectMicroExperimental, viewModel.uiState.value.selectedOutputEngine)
    }

    @Test
    fun `a stored Inflect pass survives a timed-out check (#2840)`() = runTest {
        inflectReadyForCheck()
        every { voiceOutputPreferences.inflectSpeedPass } returns MutableStateFlow(inflectSpeedCheckKey(context))
        val gate = CompletableDeferred<ChatModelLoadResult>()
        uncancellableLoad(gate)

        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceTimeBy(INFLECT_CHECK_TIMEOUT_MS + 1)
        testDispatcher.scheduler.runCurrent()

        assertTrue(viewModel.uiState.value.inflectSpeed is KokoroSpeedUiState.CannotRun)
        coVerify(exactly = 0) { voiceOutputPreferences.setInflectSpeedPass(any()) }
        // The in-flight load holds the shared check lock; release it so later tests are not blocked by it.
        gate.complete(ChatModelLoadResult.Loaded)
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `an Inflect check that finishes inside the bound still measures and selects Inflect (#2840)`() = runTest {
        inflectReadyForCheck()
        coEvery { chatModelLoader.ensureLoaded() } coAnswers {
            delay(INFLECT_CHECK_TIMEOUT_MS / 2)
            ChatModelLoadResult.Loaded
        }

        viewModel.checkInflectSpeedAgain()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { inflectMicroVoiceOutputController.measureSpeed(any(), any()) }
        coVerify(exactly = 1) { voiceOutputPreferences.setInflectSpeedPass(match { it != null }) }
        assertEquals(VoiceOutputEngine.InflectMicroExperimental, viewModel.uiState.value.selectedOutputEngine)
    }
}
