package com.kernel.ai.feature.settings

import androidx.lifecycle.ViewModel
import android.content.Context
import android.util.Log
import androidx.lifecycle.viewModelScope
import com.kernel.ai.core.voice.AndroidNativeRecognitionSupport
import com.kernel.ai.core.voice.AndroidNativeRecognitionAvailability
import com.kernel.ai.core.voice.isLocaleReadyForWarning
import com.kernel.ai.core.voice.VoiceCapabilities
import com.kernel.ai.core.voice.readVoiceCapabilities
import com.kernel.ai.core.inference.hardware.HardwareProfileDetector
import com.kernel.ai.core.voice.kokoro.KokoroAutoCheck
import com.kernel.ai.core.voice.kokoro.KokoroVoice
import com.kernel.ai.core.voice.kokoro.KokoroVoiceOutputController
import com.kernel.ai.core.voice.kokoro.KokoroSetup
import com.kernel.ai.core.voice.kokoro.KokoroSpeedCheckCache
import com.kernel.ai.core.memory.usecase.ChatModelLoadResult
import com.kernel.ai.core.memory.usecase.ChatModelLoader
import com.kernel.ai.core.voice.VoiceOutputCopy
import com.kernel.ai.core.voice.kokoro.KokoroSpeedResult
import com.kernel.ai.core.voice.kokoro.KOKORO_SELECT_MAX_MEDIAN_RTF
import com.kernel.ai.core.voice.kokoro.KOKORO_SPEED_TEST_RUNS
import com.kernel.ai.core.voice.kokoro.KOKORO_WEDGED_MESSAGE
import java.util.Locale
import com.kernel.ai.core.voice.InflectMicroModelSpec
import com.kernel.ai.core.voice.engineAfterInflectCheck
import com.kernel.ai.core.voice.inflectCheckPasses
import com.kernel.ai.core.voice.INFLECT_CHECK_TIMED_OUT_MESSAGE
import com.kernel.ai.core.voice.INFLECT_CHECK_TIMEOUT_MS
import com.kernel.ai.core.voice.isInflectCheckTimeout
import com.kernel.ai.core.voice.isInflectMemoryRefusal
import com.kernel.ai.core.voice.inflectLowMemoryMessage
import com.kernel.ai.core.voice.inflectSpeedCheckKey
import com.kernel.ai.core.voice.inflectTooSlowMessage
import com.kernel.ai.core.voice.INFLECT_NO_CHAT_MODEL_MESSAGE
import com.kernel.ai.core.voice.INFLECT_SELECT_MAX_MEDIAN_RTF
import com.kernel.ai.core.voice.wakeVerifierKernelModels
import com.kernel.ai.core.voice.InflectMicroSetup
import com.kernel.ai.core.voice.InflectMicroAutoCheck
import com.kernel.ai.core.voice.voiceSpeedCheckLock
import com.kernel.ai.core.voice.SherpaPiperVoice
import com.kernel.ai.core.voice.PiperVoiceSetup
import com.kernel.ai.core.voice.SherpaOnnxVoiceOutputController
import com.kernel.ai.core.voice.AndroidTextToSpeechController
import com.kernel.ai.core.voice.InflectMicroVoiceOutputController
import com.kernel.ai.core.voice.SherpaVoicePackDownloadManager
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import com.kernel.ai.core.voice.SherpaSttModelSpec
import com.kernel.ai.core.voice.Asr4AllInstall
import com.kernel.ai.core.voice.asr4all.Asr4AllSize
import com.kernel.ai.core.voice.Asr4allSwitchState
import com.kernel.ai.core.voice.Asr4allSizeSwitcher
import com.kernel.ai.core.voice.kernelModels
import com.kernel.ai.core.voice.VoiceInputEngine
import com.kernel.ai.core.voice.VoiceInputPreferences
import com.kernel.ai.core.voice.VoiceOutputEngine
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoicePackDownloadState
import com.kernel.ai.core.voice.WakeWordDetector
import com.kernel.ai.core.voice.WAKE_WORD_DEFAULT_THRESHOLD
import com.kernel.ai.core.voice.WakeWordPreferences
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.inference.download.localFile
import com.kernel.ai.core.inference.terms.TERMS_NOT_ACCEPTED_MESSAGE
import com.kernel.ai.core.inference.terms.TermsAcceptancePreferences
import com.kernel.ai.core.inference.terms.TermsAcceptanceSource
import com.kernel.ai.core.model.availability.ModelRoleCopy
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import com.kernel.ai.core.model.availability.ActionReason
import com.kernel.ai.core.model.availability.ModelAvailabilityState
import com.kernel.ai.core.model.availability.toAvailability
import com.kernel.ai.core.permissions.MicrophoneReadiness
import javax.inject.Inject

data class SherpaSttDownloadIssue(
    val message: String,
    val licenceRequired: Boolean,
    val licenceUrl: String?,
)

data class SherpaSttDownloadState(
    val isDownloaded: Boolean = false,
    val isDownloading: Boolean = false,
    val progress: Float = 0f,
    val issue: SherpaSttDownloadIssue? = null,
    /** Queued on Wi-Fi only while the phone is on mobile data, and nothing is transferring (#2074). */
    val waitingForWifi: Boolean = false,
)

data class SherpaVoiceRowUiState(
    val voice: SherpaPiperVoice,
    val downloadState: VoicePackDownloadState = VoicePackDownloadState.NotDownloaded,
)


data class VoiceUiState(
    val spokenResponsesEnabled: Boolean = true,
    val selectedInputEngine: VoiceInputEngine = VoiceInputEngine.Auto,
    val availableInputEngines: List<VoiceInputEngine> = VoiceInputEngine.entries,
    val asr4allSize: Asr4AllSize = Asr4AllInstall.defaultSize,
    val asr4allSizes: List<Asr4AllSize> = listOf(Asr4AllInstall.defaultSize),
    /** The size being downloaded before it replaces [asr4allSize]; null when no switch is pending. */
    val asr4allPendingSize: Asr4AllSize? = null,
    /** The message of the last failed size switch. Shown under the asr4all card whatever the card's state. */
    val asr4allSwitchFailure: String? = null,
    /**
     * Whether the Terms of Use are accepted for the current version, gating the asr4all download (#1998). Null
     * until the saved acceptance is read, so the Terms row is not drawn from a stale value (#2049).
     */
    val termsAccepted: Boolean? = null,
    val selectedOutputEngine: VoiceOutputEngine = VoiceOutputEngine.AndroidTts,
    val availableOutputEngines: List<VoiceOutputEngine> = VoiceOutputEngine.entries,
    val selectedSherpaVoice: SherpaPiperVoice = SherpaPiperVoice.JennyDioco,
    /** Why the last sample did not speak; null when it spoke or was never played. */
    val voiceSampleError: String? = null,
    /** The card whose sample is playing. Only one plays at a time; null when none is (#2174). */
    val activeVoiceSample: VoiceSampleCard? = null,
    /** The Piper voice the playing sample speaks with; a Piper sample does not change the saved voice (#2173). */
    val activeSampleVoice: SherpaPiperVoice? = null,
    val sherpaSpeed: Float = 0.85f,
    /** Speech speed for Kokoro and Inflect Micro (#2509). Separate from [sherpaSpeed]; the speed check card is [kokoroSpeed]. */
    val kokoroSpeechSpeed: Float = VoiceOutputPreferences.KOKORO_DEFAULT_SPEED,
    val sherpaPitch: Float = 1.0f,
    val sherpaGain: Float = 1.5f,
    val autoSpeak: Boolean = true,
    val placeDidYouMeanEnabled: Boolean = false,
    val maxSpokenSentences: Int = 0,
    val sherpaVoices: List<SherpaVoiceRowUiState>,
    val autoStartAlertVoiceCommandsEnabled: Boolean = true,
    val allowOnlineSpeechFallback: Boolean = false,
    val androidNativeAvailabilityMessage: String? = null,
    /** Android native recognizer language name, e.g. "English (Australia)"; the card's third line (#1937). */
    val androidNativeLanguageName: String? = null,
    val androidNativeCapabilities: VoiceCapabilities? = null,
    val androidNativeLocaleReady: Boolean = true,
    val hasDownloadedSherpaVoice: Boolean = false,
    val isSelectedSherpaVoiceDownloaded: Boolean = false,
    /** Active speaker ID for multi-speaker voices (VCTK). Stored as sid 0–108. */
    val activeSpeakerId: Int = 0,
    // ── Kokoro ────────────────────────────────────────────────────────────────
    val kokoroStates: Map<KernelModel, DownloadState> = emptyMap(),
    val kokoroWaitingForWifi: Boolean = false,
    val selectedKokoroVoice: KokoroVoice = KokoroVoice.DEFAULT,
    val kokoroSpeed: KokoroSpeedUiState = KokoroSpeedUiState.Idle,
    /** Set when the Kokoro sample could not play after a pass; cleared on the next check. */
    val kokoroSampleError: String? = null,
    // ── Inflect Micro speed check (#2494) ────────────────────────────────────
    /** Inflect is selected only after this check passes; a failure keeps the previous engine. */
    val inflectSpeed: KokoroSpeedUiState = KokoroSpeedUiState.Idle,
    // ── Hey Jandal / Default Assistant ───────────────────────────────────────
    /** True when Jandal is the system's Default Digital Assistant (RoleManager.ROLE_ASSISTANT). */
    val isDefaultAssistant: Boolean = false,
    /** True when "Listen for Hey Jandal" is enabled in preferences. */
    val heyJandalEnabled: Boolean = false,
    /** Bytes the Whisper wake verifier still needs to download; 0 when on disk (#1931). */
    val heyJandalDownloadBytes: Long = 0L,
    /** True when the hey_jandal_int8.tflite model file is present on device. */
    val isWakeWordModelAvailable: Boolean = false,
    /** Wake word confidence threshold in [0, 1]. Reflects [WakeWordPreferences.confidenceThreshold]. */
    val wakeWordThreshold: Float = WAKE_WORD_DEFAULT_THRESHOLD,
    // ── Inflect Micro model pair ─────────────────────────────────────────────
    val inflectMicroStates: Map<KernelModel, DownloadState> = emptyMap(),
    val inflectMicroAvailability: ModelAvailabilityState =
        ModelAvailabilityState.NotDisplayed,
    /** True only when both Inflect graphs and the selected Sherpa eSpeak pack exist. */
    val isInflectMicroReady: Boolean = false,
    // ── Sherpa-ONNX STT model download states (per family) ──────────────────
    /** Per-family download state for each Sherpa STT engine. */
    val sherpaSttStates: Map<VoiceInputEngine, SherpaSttDownloadState> = emptyMap(),
    // ── Model availability states (for ModelCardCompact) ────────────────────
    /** Per-voice availability state for Sherpa Piper voices. */
    val sherpaVoiceAvailability: Map<SherpaPiperVoice, ModelAvailabilityState> = emptyMap(),
)
internal fun resolveAndroidNativeAvailabilityMessage(
    availability: AndroidNativeRecognitionAvailability,
): String? = availability.blockingReason

/**
 * Maps a [VoicePackDownloadState] to the UI-layer [ModelAvailabilityState].
 * Used by [ModelCardCompact] in the voice screen.
 */
internal fun VoicePackDownloadState.toModelAvailability(): ModelAvailabilityState = when (this) {
    is VoicePackDownloadState.Downloaded -> ModelAvailabilityState.Ready
    is VoicePackDownloadState.Downloading -> ModelAvailabilityState.Preparing(
        progress = progress,
        isAutoQueued = false,
    )
    is VoicePackDownloadState.Error -> ModelAvailabilityState.ActionRequired(
        ActionReason.DownloadFailed(message)
    )
    is VoicePackDownloadState.NotDownloaded -> ModelAvailabilityState.NotDisplayed
}

/**
 * Aggregates the Inflect graph states and the shared Cori frontend pack into the Inflect row's state.
 *
 * While Piper is the selected output, the Piper row owns Cori: Inflect shows only its own graphs and never
 * offers to cancel Cori. While Piper is not selected, Inflect owns the shared Cori pack only once it has
 * started its own graphs, hit a graph error, or has all graphs downloaded and Cori is downloading. Only then
 * is the row's Cancel shown with, and stops, that Cori download (#1868). Inflect is ready only when its graphs
 * and the selected Cori pack are both downloaded. Downloading takes precedence over an error.
 */
internal fun aggregateInflectMicroAvailability(
    requiredModels: List<KernelModel>,
    states: Map<KernelModel, DownloadState>,
    frontendState: VoicePackDownloadState,
    frontendApproxDownloadBytes: Long,
    piperSelected: Boolean,
): ModelAvailabilityState {
    val resolvedStates = requiredModels.map { model ->
        model to (states[model] ?: DownloadState.NotDownloaded)
    }
    val allGraphsDownloaded = resolvedStates.isNotEmpty() &&
        resolvedStates.all { (_, state) -> state is DownloadState.Downloaded }
    if (allGraphsDownloaded && frontendState is VoicePackDownloadState.Downloaded) {
        return ModelAvailabilityState.Ready
    }

    val graphDownloading = resolvedStates.any { (_, state) -> state is DownloadState.Downloading }
    val graphError = resolvedStates.firstOrNull { (_, state) -> state is DownloadState.Error }
    val frontendDownloading = frontendState is VoicePackDownloadState.Downloading
    val inflectOwnsFrontend = !piperSelected && (
        graphDownloading || graphError != null || (allGraphsDownloaded && frontendDownloading)
    )
    val frontend = if (inflectOwnsFrontend) frontendState else VoicePackDownloadState.NotDownloaded
    // Cori bytes count toward Inflect's progress only while Inflect owns the pack; a pack Piper owns is not
    // Inflect's work, and a downloaded pack Inflect owns is already done.
    val frontendBytes = if (inflectOwnsFrontend) frontendApproxDownloadBytes else 0L

    if (graphDownloading || (inflectOwnsFrontend && frontendDownloading)) {
        val totalBytes = resolvedStates.sumOf { (model, _) -> model.approxSizeBytes } + frontendBytes
        val downloadedBytes = resolvedStates.sumOf { (model, state) ->
            when (state) {
                is DownloadState.Downloaded -> model.approxSizeBytes
                is DownloadState.Downloading -> (model.approxSizeBytes * state.progress).toLong()
                else -> 0L
            }
        } + when (frontend) {
            is VoicePackDownloadState.Downloaded -> frontendBytes
            is VoicePackDownloadState.Downloading -> (frontendBytes * frontend.progress).toLong()
            else -> 0L
        }
        return ModelAvailabilityState.Preparing(
            progress = if (totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
            } else {
                0f
            },
            isAutoQueued = false,
        )
    }

    if (graphError != null) {
        val (model, state) = graphError
        return (state as DownloadState.Error).toAvailability(model)
    }
    val frontendError = frontend as? VoicePackDownloadState.Error
    if (frontendError != null) {
        return ModelAvailabilityState.ActionRequired(
            ActionReason.DownloadFailed(frontendError.message),
        )
    }

    return ModelAvailabilityState.NotDisplayed
}

/**
 * Maps a [SherpaSttDownloadState] to the UI-layer [ModelAvailabilityState].
 *
 * An idle, not-yet-downloaded model is downloadable, not unbundled: it maps to
 * [ModelAvailabilityState.NotDisplayed] (no badge; the Download action is shown). Mapping it to
 * `NotBundled` told users the model could not be obtained while the card offered a Download button.
 */
internal fun SherpaSttDownloadState.toModelAvailability(): ModelAvailabilityState = when {
    isDownloaded -> ModelAvailabilityState.Ready
    isDownloading -> ModelAvailabilityState.Preparing(progress = progress, isAutoQueued = false)
    issue?.licenceRequired == true -> ModelAvailabilityState.ActionRequired(ActionReason.LicenseRequired)
    issue != null -> ModelAvailabilityState.ActionRequired(ActionReason.DownloadFailed(issue.message))
    else -> ModelAvailabilityState.NotDisplayed
}

/** The one status label for a speech model: the card badge and its row both read it (#2075). */
internal fun SherpaSttDownloadState.statusLabel(): String = when {
    isDownloaded -> "Downloaded"
    waitingForWifi -> ModelRoleCopy.WAITING_FOR_WIFI
    isDownloading -> ModelRoleCopy.VOICE_DOWNLOADING
    else -> ModelRoleCopy.VOICE_NOT_DOWNLOADED
}

/**
 * Download state of one speech model family from its required files. A queued file reports
 * [DownloadState.Downloading], so [waitingForWifi] needs queued files and no transferring file; otherwise the row
 * would show progress that is not moving (#2074).
 */
internal fun sherpaSttDownloadState(
    requiredModels: List<KernelModel>,
    states: Map<KernelModel, DownloadState>,
    waitingForWifi: Set<KernelModel>,
): SherpaSttDownloadState {
    val allDownloaded = requiredModels.all { states[it] is DownloadState.Downloaded }
    val anyDownloading = requiredModels.any { states[it] is DownloadState.Downloading }
    val transferring = requiredModels.any { states[it] is DownloadState.Downloading && it !in waitingForWifi }
    val totalBytes = requiredModels.sumOf { it.approxSizeBytes }.toFloat()
    val weightedProgress = if (totalBytes > 0f) {
        requiredModels.map { model ->
            val weight = model.approxSizeBytes.toFloat()
            when (val s = states[model]) {
                is DownloadState.Downloaded -> weight
                is DownloadState.Downloading -> s.progress * weight
                else -> 0f
            }
        }.sum() / totalBytes
    } else 0f
    val issue = requiredModels
        .mapNotNull { model ->
            val errorState = states[model] as? DownloadState.Error ?: return@mapNotNull null
            SherpaSttDownloadIssue(
                message = errorState.message,
                licenceRequired = errorState.licenceRequired,
                licenceUrl = if (errorState.licenceRequired) model.licenceUrl else null,
            )
        }
        .sortedByDescending { it.licenceRequired }
        .firstOrNull()
    return SherpaSttDownloadState(
        isDownloaded = allDownloaded,
        isDownloading = anyDownloading && !allDownloaded,
        progress = weightedProgress,
        issue = issue,
        waitingForWifi = !allDownloaded && !transferring && requiredModels.any { it in waitingForWifi },
    )
}

/** The voice cards that can play a sample in Settings › Voice (#2174). */
enum class VoiceSampleCard { PIPER, INFLECT, KOKORO, PHONE }

private data class SttSnapshot(
    val states: Map<KernelModel, DownloadState>,
    val waiting: Set<KernelModel>,
    val asr4allSize: Asr4AllSize,
    val switchState: Asr4allSwitchState,
    val termsAccepted: Boolean,
)

@HiltViewModel
class VoiceViewModel @Inject constructor(
    private val androidNativeRecognitionSupport: AndroidNativeRecognitionSupport,
    private val voiceInputPreferences: VoiceInputPreferences,
    private val voiceOutputPreferences: VoiceOutputPreferences,
    private val sherpaVoicePackDownloadManager: SherpaVoicePackDownloadManager,
    private val wakeWordPreferences: WakeWordPreferences,
    private val wakeWordDetector: WakeWordDetector,
    private val modelDownloadManager: ModelDownloadManager,
    private val hardwareProfileDetector: HardwareProfileDetector,
    @ApplicationContext private val context: Context,
    private val sherpaVoiceOutputController: SherpaOnnxVoiceOutputController,
    private val piperVoiceSetup: PiperVoiceSetup,
    private val asr4allSizeSwitcher: Asr4allSizeSwitcher,
    private val termsAcceptancePreferences: TermsAcceptancePreferences,
    private val kokoroVoiceOutputController: KokoroVoiceOutputController,
    private val chatModelLoader: ChatModelLoader,
    private val inflectMicroVoiceOutputController: InflectMicroVoiceOutputController,
    private val androidTextToSpeechController: AndroidTextToSpeechController,
    private val kokoroSpeedCheckCache: KokoroSpeedCheckCache,
    private val kokoroAutoCheck: KokoroAutoCheck,
    private val inflectMicroAutoCheck: InflectMicroAutoCheck,
    private val inflectSettingsCheck: InflectSettingsCheck,
) : ViewModel() {
    /** Set once a Kokoro download is seen in progress, so only a finished download (not opening the screen) runs the check. */
    private var kokoroDownloadSeen = false
    /** Set while the Kokoro check the setup pick started is shown here, so its end clears the checking card (#2173). */
    private var autoKokoroCheckShown = false
    /** Same for the Inflect setup check (#2494). */
    private var autoInflectCheckShown = false
    private var inflectDownloadSeen = false
    private var sampleJob: Job? = null
    /** Bumped per Kokoro sample only: a cancelled Kokoro sample must not unload the engine a newer Kokoro sample is using (#2522). */
    private var kokoroSampleGeneration = 0L
    private val isReleaseBuild: Boolean =
        (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0
    private val inflectReleaseEligible: Boolean =
        InflectMicroModelSpec.isReleaseEligible()
    private val visibleSherpaVoices: List<SherpaPiperVoice> =
        SherpaPiperVoice.entriesForBuild(isReleaseBuild)
    private val inflectModels: List<KernelModel> = InflectMicroSetup.kernelModels()

    private val _uiState = MutableStateFlow(
        VoiceUiState(
            availableInputEngines = VoiceInputEngine.entriesForBuild(isReleaseBuild),
            availableOutputEngines = VoiceOutputEngine.entriesForBuild(
                isRelease = isReleaseBuild,
                inflectEligible = inflectReleaseEligible,
            ),
            sherpaVoices = visibleSherpaVoices.map { voice ->
                SherpaVoiceRowUiState(voice = voice)
            },
        ),
    )
    val uiState: StateFlow<VoiceUiState> = _uiState.asStateFlow()


    init {
        viewModelScope.launch {
            // A native call outlived its budget (#2257): show it on the Kokoro card instead of a silent fallback.
            kokoroVoiceOutputController.wedged.collect { wedged ->
                if (wedged) _uiState.update { it.copy(kokoroSpeed = KokoroSpeedUiState.CannotRun(KOKORO_WEDGED_MESSAGE)) }
            }
        }
        viewModelScope.launch {
            termsAcceptancePreferences.record.collect { record ->
                _uiState.update { it.copy(termsAccepted = record.isAccepted()) }
            }
        }
        viewModelScope.launch {
            // A check the setup pick started shows here too, so Delete and the samples wait for it (#2173).
            kokoroAutoCheck.progress.collect { progress ->
                if (progress == null && !autoKokoroCheckShown) return@collect
                autoKokoroCheckShown = progress != null
                _uiState.update {
                    it.copy(
                        kokoroSpeed = progress?.let { p -> KokoroSpeedUiState.Checking(p.run, p.runs) } ?: KokoroSpeedUiState.Idle,
                    )
                }
            }
        }
        viewModelScope.launch {
            // The setup Inflect check shows on the Inflect card while it runs (#2494).
            inflectMicroAutoCheck.progress.collect { progress ->
                if (progress == null && !autoInflectCheckShown) return@collect
                autoInflectCheckShown = progress != null
                _uiState.update {
                    it.copy(
                        inflectSpeed = progress?.let { p -> KokoroSpeedUiState.Checking(p.run, p.runs) } ?: KokoroSpeedUiState.Idle,
                    )
                }
            }
        }
        viewModelScope.launch {
            // The Settings Inflect check, possibly started by an earlier screen (#2840): a reopened card shows it running,
            // and a check past its bound shows the retry, whichever screen started it.
            inflectSettingsCheck.status.collect { status ->
                if (status is InflectSettingsCheckStatus.Settled) {
                    // Compared with the saved engine, not this screen's default: the preference may not have loaded yet (#2868).
                    // Shown and acknowledged only when it matches; otherwise it stays for a visit where it does.
                    val savedEngine = voiceOutputPreferences.selectedEngine.first()
                    if (status.engineAfter != savedEngine) return@collect
                    _uiState.update { it.copy(inflectSpeed = settledInflectSpeed(status.result, savedEngine)) }
                    inflectSettingsCheck.acknowledgeSettled(status)
                    return@collect
                }
                _uiState.update { state ->
                    when (status) {
                        is InflectSettingsCheckStatus.Running ->
                            if (state.inflectSpeed is KokoroSpeedUiState.CannotRun) state
                            else state.copy(inflectSpeed = KokoroSpeedUiState.Checking(status.run, status.runs))
                        InflectSettingsCheckStatus.TimedOut ->
                            state.copy(inflectSpeed = KokoroSpeedUiState.CannotRun(INFLECT_CHECK_TIMED_OUT_MESSAGE))
                        // Handled above, against the saved engine.
                        is InflectSettingsCheckStatus.Settled -> state
                        InflectSettingsCheckStatus.Idle ->
                            if (state.inflectSpeed is KokoroSpeedUiState.Checking && !autoInflectCheckShown) state.copy(inflectSpeed = KokoroSpeedUiState.Idle)
                            else state
                    }
                }
            }
        }
        viewModelScope.launch {
            val availability = androidNativeRecognitionSupport.getAvailability()
            val nativeWarning = resolveAndroidNativeAvailabilityMessage(availability)
            _uiState.update {
                it.copy(
                    androidNativeAvailabilityMessage = nativeWarning,
                    androidNativeLanguageName = availability.languageDisplayName,
                    // Unknown means the language check could not run, not that the pack is missing (#2086).
                    androidNativeLocaleReady = availability.localeStatus.isLocaleReadyForWarning(),
                    androidNativeCapabilities = runCatching { readVoiceCapabilities(context) }.getOrNull(),
                )
            }
        }
        viewModelScope.launch {
            voiceInputPreferences.selectedEngine.collect { engine ->
                _uiState.update {
                    it.copy(
                        selectedInputEngine = engine,
                        heyJandalDownloadBytes = heyJandalDownloadBytes(modelDownloadManager.downloadStates.value),
                    )
                }
            }
        }
        viewModelScope.launch {
            voiceOutputPreferences.spokenResponsesEnabled.collect { enabled ->
                _uiState.update { it.copy(spokenResponsesEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            voiceOutputPreferences.selectedEngine.collect { engine ->
                val effectiveEngine = engine.takeIf {
                    it in VoiceOutputEngine.entriesForBuild(
                        isRelease = isReleaseBuild,
                        inflectEligible = inflectReleaseEligible,
                    )
                } ?: VoiceOutputEngine.AndroidTts
                _uiState.update { it.copy(selectedOutputEngine = effectiveEngine).withInflectAvailability() }
                if (effectiveEngine != engine) {
                    voiceOutputPreferences.setSelectedEngine(effectiveEngine)
                }
            }
        }
        viewModelScope.launch {
            voiceOutputPreferences.selectedSherpaVoice.collect { voice ->
                _uiState.update { state ->
                    val selectedVoiceState =
                        sherpaVoicePackDownloadManager.downloadStates.value[voice]
                            ?: VoicePackDownloadState.NotDownloaded
                    val inflectAvailability = aggregateInflectMicroAvailability(
                        requiredModels = inflectModels,
                        states = state.inflectMicroStates,
                        frontendState = selectedVoiceState,
                        frontendApproxDownloadBytes = voice.approxDownloadBytes,
                        piperSelected = state.selectedOutputEngine == VoiceOutputEngine.SherpaExperimental,
                    )
                    state.copy(
                        selectedSherpaVoice = voice,
                        isSelectedSherpaVoiceDownloaded =
                            selectedVoiceState is VoicePackDownloadState.Downloaded,
                        inflectMicroAvailability = inflectAvailability,
                        isInflectMicroReady = inflectAvailability is ModelAvailabilityState.Ready,
                    )
                }
            }
        }
        viewModelScope.launch {
            voiceOutputPreferences.sherpaSpeed.collect { speed ->
                _uiState.update { it.copy(sherpaSpeed = speed) }
            }
        }
        viewModelScope.launch {
            voiceOutputPreferences.kokoroSpeechSpeed.collect { speed ->
                _uiState.update { it.copy(kokoroSpeechSpeed = speed) }
            }
        }
        viewModelScope.launch {
            voiceOutputPreferences.voicePitch.collect { pitch ->
                _uiState.update { it.copy(sherpaPitch = pitch) }
            }
        }
        viewModelScope.launch {
            voiceOutputPreferences.voiceGain.collect { gain ->
                _uiState.update { it.copy(sherpaGain = gain) }
            }
        }
        viewModelScope.launch {
            voiceOutputPreferences.autoSpeak.collect { enabled ->
                _uiState.update { it.copy(autoSpeak = enabled) }
            }
        }
        viewModelScope.launch {
            voiceOutputPreferences.placeDidYouMeanEnabled.collect { enabled ->
                _uiState.update { it.copy(placeDidYouMeanEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            voiceOutputPreferences.maxSpokenSentences.collect { count ->
                _uiState.update { it.copy(maxSpokenSentences = count) }
            }
        }
        viewModelScope.launch {
            sherpaVoicePackDownloadManager.downloadStates.collect { states ->
                _uiState.update {
                    val sherpaRows = visibleSherpaVoices.map { voice ->
                        SherpaVoiceRowUiState(
                            voice = voice,
                            downloadState = states[voice] ?: VoicePackDownloadState.NotDownloaded,
                        )
                    }
                    val selectedVoiceState =
                        states[it.selectedSherpaVoice] ?: VoicePackDownloadState.NotDownloaded
                    val inflectAvailability = aggregateInflectMicroAvailability(
                        requiredModels = inflectModels,
                        states = it.inflectMicroStates,
                        frontendState = selectedVoiceState,
                        frontendApproxDownloadBytes = it.selectedSherpaVoice.approxDownloadBytes,
                        piperSelected = it.selectedOutputEngine == VoiceOutputEngine.SherpaExperimental,
                    )
                    it.copy(
                        sherpaVoices = sherpaRows,
                        hasDownloadedSherpaVoice = sherpaRows.any { row ->
                            row.downloadState is VoicePackDownloadState.Downloaded
                        },
                        isSelectedSherpaVoiceDownloaded =
                            selectedVoiceState is VoicePackDownloadState.Downloaded,
                        inflectMicroAvailability = inflectAvailability,
                        isInflectMicroReady = inflectAvailability is ModelAvailabilityState.Ready,
                        sherpaVoiceAvailability = visibleSherpaVoices.associateWith { voice ->
                            (states[voice] ?: VoicePackDownloadState.NotDownloaded)
                                .toModelAvailability()
                        },
                    )
                }
            }
        }
        viewModelScope.launch {
            voiceOutputPreferences.activeSpeakerId.collect { sid ->
                _uiState.update { it.copy(activeSpeakerId = sid) }
            }
        }
        viewModelScope.launch {
            voiceOutputPreferences.selectedKokoroVoice.collect { voice ->
                _uiState.update { it.copy(selectedKokoroVoice = voice) }
            }
        }
        viewModelScope.launch {
            voiceInputPreferences.allowOnlineSpeechFallback.collect { allowed ->
                _uiState.update { it.copy(allowOnlineSpeechFallback = allowed) }
            }
        }
        viewModelScope.launch {
            voiceInputPreferences.autoStartAlertVoiceCommandsEnabled.collect { enabled ->
                _uiState.update { it.copy(autoStartAlertVoiceCommandsEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            voiceInputPreferences.asr4allSize.collect { stored ->
                val tier = hardwareProfileDetector.profile.tier
                _uiState.update {
                    it.copy(
                        asr4allSize = Asr4AllInstall.effectiveSize(stored, tier),
                        asr4allSizes = Asr4AllInstall.selectableSizes(tier),
                    )
                }
            }
        }
        viewModelScope.launch {
            wakeWordPreferences.heyJandalEnabled.collect { enabled ->
                _uiState.update { it.copy(heyJandalEnabled = enabled) }
                if (enabled) {
                    wakeVerifierKernelModels().forEach(modelDownloadManager::startDownload)
                }
            }
        }
        viewModelScope.launch {
            wakeWordPreferences.confidenceThreshold.collect { threshold ->
                _uiState.update { it.copy(wakeWordThreshold = threshold) }
            }
        }
        _uiState.update { it.copy(isWakeWordModelAvailable = wakeWordDetector.isAvailable) }
        viewModelScope.launch {
            combine(
                modelDownloadManager.downloadStates,
                modelDownloadManager.waitingForWifi,
                voiceInputPreferences.asr4allSize,
                asr4allSizeSwitcher.state,
                termsAcceptancePreferences.record,
            ) { states, waiting, stored, switchState, record ->
                SttSnapshot(
                    states = states,
                    waiting = waiting,
                    asr4allSize = Asr4AllInstall.effectiveSize(stored, hardwareProfileDetector.profile.tier),
                    switchState = switchState,
                    // Same combine as the failure it hides, so no emission order leaves a stale message (#2080).
                    termsAccepted = record.isAccepted(),
                )
            }.collect { (states, waiting, asr4allSize, switchState, termsAccepted) ->
                val pendingSize = switchState.pendingSize
                val perFamilyStates = (SherpaSttModelSpec.ALL.mapValues { (_, spec) ->
                    sherpaSttDownloadState(
                        spec.requiredFileNames.mapNotNull { fileName -> KernelModel.entries.firstOrNull { it.fileName == fileName } },
                        states,
                        waiting,
                    )
                }) + (VoiceInputEngine.Asr4all to sherpaSttDownloadState(Asr4AllInstall.models(pendingSize ?: asr4allSize), states, waiting))
                val inflectStates = inflectModels.associateWith { model -> states[model] ?: DownloadState.NotDownloaded }
                val kokoroModels = KokoroSetup.kernelModels()
                val kokoroStates = kokoroModels.associateWith { model -> states[model] ?: DownloadState.NotDownloaded }
                val kokoroWaitingForWifi = kokoroModels.any { it in waiting } &&
                    kokoroModels.none { model -> model !in waiting && states[model] is DownloadState.Downloading }
                _uiState.update {
                    val selectedVoiceState =
                        sherpaVoicePackDownloadManager.downloadStates.value[it.selectedSherpaVoice]
                            ?: VoicePackDownloadState.NotDownloaded
                    val inflectAvailability = aggregateInflectMicroAvailability(
                        requiredModels = inflectModels,
                        states = inflectStates,
                        frontendState = selectedVoiceState,
                        frontendApproxDownloadBytes = it.selectedSherpaVoice.approxDownloadBytes,
                        piperSelected = it.selectedOutputEngine == VoiceOutputEngine.SherpaExperimental,
                    )
                    it.copy(
                        heyJandalDownloadBytes = heyJandalDownloadBytes(states),
                        inflectMicroStates = inflectStates,
                        inflectMicroAvailability = inflectAvailability,
                        isInflectMicroReady = inflectAvailability is ModelAvailabilityState.Ready,
                        kokoroStates = kokoroStates,
                        kokoroWaitingForWifi = kokoroWaitingForWifi,
                        asr4allPendingSize = pendingSize,
                        asr4allSwitchFailure = switchState.failure?.message.takeUnless { m ->
                            m == TERMS_NOT_ACCEPTED_MESSAGE && termsAccepted
                        },
                        sherpaSttStates = perFamilyStates,
                    )
                }
                val kokoroReady = kokoroStates.values.all { it is DownloadState.Downloaded }
                if (kokoroStates.values.any { it is DownloadState.Downloading }) kokoroDownloadSeen = true
                if (kokoroReady && kokoroDownloadSeen) {
                    kokoroDownloadSeen = false
                    checkKokoroSpeed()
                }
                // Inflect's check runs once its graphs and Cori pack are on disk (#2494), as Kokoro's does above.
                if (inflectStates.values.any { it is DownloadState.Downloading }) inflectDownloadSeen = true
                if (_uiState.value.isInflectMicroReady && inflectDownloadSeen) {
                    inflectDownloadSeen = false
                    checkInflectSpeed(force = false)
                }
            }
        }
    }



    private fun heyJandalDownloadBytes(states: Map<KernelModel, DownloadState>): Long =
        wakeVerifierKernelModels()
            .filterNot { states[it] is DownloadState.Downloaded }
            .sumOf { it.approxSizeBytes }

    fun setVoiceInputEngine(engine: VoiceInputEngine) {
        val effective = engine.takeIf { it in _uiState.value.availableInputEngines }
            ?: VoiceInputEngine.AndroidNative
        _uiState.update { it.copy(selectedInputEngine = effective) }
        viewModelScope.launch {
            voiceInputPreferences.setSelectedEngine(effective)
        }
    }

    private fun modelsFor(engine: VoiceInputEngine): List<KernelModel> =
        if (engine == VoiceInputEngine.Asr4all) Asr4AllInstall.models(asr4allSizeSwitcher.state.value.pendingSize ?: _uiState.value.asr4allSize)
        else SherpaSttModelSpec.forEngine(engine)?.kernelModels().orEmpty()

    fun downloadSherpaStt(engine: VoiceInputEngine) {
        if (isReleaseBuild && engine.isSherpaFamily) return
        modelsFor(engine).forEach { modelDownloadManager.startDownload(it) }
    }

    /** "Use mobile data" for one speech model, for this download only (#2074). Mirrors [downloadSherpaStt]. */
    fun useMobileDataForSherpaStt(engine: VoiceInputEngine) {
        if (isReleaseBuild && engine.isSherpaFamily) return
        modelsFor(engine).forEach { modelDownloadManager.startDownload(it, restartRunning = true, allowMobileData = true) }
    }

    fun downloadInflectMicro() {
        InflectMicroSetup.queue(
            modelDownloadManager = modelDownloadManager,
            voicePackDownloadManager = sherpaVoicePackDownloadManager,
            frontendVoice = _uiState.value.selectedSherpaVoice,
        )
    }

    /**
     * Cancels Inflect's graph downloads. While Piper is not selected, also cancels a running Cori download,
     * which the Inflect row shows as its own progress. State-derived, so it works after the ViewModel is recreated (#1868).
     */
    fun cancelInflectMicroDownload() {
        val currentStates = modelDownloadManager.downloadStates.value
        inflectModels
            .filter { currentStates[it] is DownloadState.Downloading }
            .forEach { modelDownloadManager.cancelDownload(it) }
        if (_uiState.value.selectedOutputEngine == VoiceOutputEngine.SherpaExperimental) return
        val voice = _uiState.value.selectedSherpaVoice
        if (sherpaVoicePackDownloadManager.downloadStates.value[voice] is VoicePackDownloadState.Downloading) {
            sherpaVoicePackDownloadManager.cancelDownload(voice)
        }
    }

    /** Recomputes the Inflect row from the current engine, selected voice and download states. */
    private fun VoiceUiState.withInflectAvailability(): VoiceUiState {
        val frontend = sherpaVoicePackDownloadManager.downloadStates.value[selectedSherpaVoice]
            ?: VoicePackDownloadState.NotDownloaded
        val availability = aggregateInflectMicroAvailability(
            requiredModels = inflectModels,
            states = inflectMicroStates,
            frontendState = frontend,
            frontendApproxDownloadBytes = selectedSherpaVoice.approxDownloadBytes,
            piperSelected = selectedOutputEngine == VoiceOutputEngine.SherpaExperimental,
        )
        return copy(
            inflectMicroAvailability = availability,
            isInflectMicroReady = availability is ModelAvailabilityState.Ready,
        )
    }

    fun deleteInflectMicro() {
        // Inflect owns only graph files; the Sherpa pack is shared with Sherpa Piper and stays installed.
        viewModelScope.launch(Dispatchers.IO) {
            inflectModels.forEach { model ->
                if (modelDownloadManager.downloadStates.value[model] is DownloadState.Downloading) {
                    modelDownloadManager.cancelDownload(model)
                }
                val file = model.localFile(context)
                file.delete()
                val tmp = java.io.File(file.absolutePath + ".tmp")
                if (tmp.exists()) tmp.delete()
                modelDownloadManager.pruneCompletedWork(model)
                modelDownloadManager.refreshState(model)
            }
        }
    }


    fun cancelSherpaSttDownload(engine: VoiceInputEngine) {
        if (engine == VoiceInputEngine.Asr4all) asr4allSizeSwitcher.cancel()
        val currentStates = modelDownloadManager.downloadStates.value
        modelsFor(engine)
            .filter { currentStates[it] is DownloadState.Downloading }
            .forEach { modelDownloadManager.cancelDownload(it) }
    }

    fun deleteSherpaStt(engine: VoiceInputEngine) {
        viewModelScope.launch(Dispatchers.IO) {
            if (engine == VoiceInputEngine.Asr4all) {
                // The switcher deletes the active size under an engine release. False means the capture
                // could not be released: nothing was deleted, so the engine stays selected.
                if (!asr4allSizeSwitcher.deleteActive()) return@launch
            } else {
                deleteModelFiles(modelsFor(engine))
            }
            if (_uiState.value.selectedInputEngine == engine) {
                withContext(Dispatchers.Main) {
                    setVoiceInputEngine(VoiceInputEngine.Auto)
                }
            }
        }
    }

    private fun deleteModelFiles(models: List<KernelModel>) {
        models.forEach { model ->
            val file = model.localFile(context)
            file.delete()
            val tmp = java.io.File(file.absolutePath + ".tmp")
            if (tmp.exists()) tmp.delete()
            modelDownloadManager.refreshState(model)
        }
    }


    fun setSpokenResponsesEnabled(enabled: Boolean) {
        _uiState.update { it.copy(spokenResponsesEnabled = enabled) }
        viewModelScope.launch {
            voiceOutputPreferences.setSpokenResponsesEnabled(enabled)
        }
    }

    fun setVoiceOutputEngine(engine: VoiceOutputEngine) {
        if (engine !in VoiceOutputEngine.entriesForBuild(
                isRelease = isReleaseBuild,
                inflectEligible = inflectReleaseEligible,
            )
        ) return
        val previous = _uiState.value.selectedOutputEngine
        if (engine == VoiceOutputEngine.KokoroExperimental && engine != previous) {
            // Kokoro is chosen only through the speed check, never straight from a tap (#2117). Without the pack, the tap
            // only starts the download; with the pack on disk, the tap runs the check.
            checkKokoroSpeed()
            return
        }
        if (engine == VoiceOutputEngine.InflectMicroExperimental) {
            // Inflect is chosen only through its speed and memory check too (#2494). A tap on the selected card measures
            // again, as Kokoro's "Check again" does.
            checkInflectSpeed(force = engine == previous)
            return
        }
        _uiState.update { it.copy(selectedOutputEngine = engine).withInflectAvailability() }
        viewModelScope.launch {
            voiceOutputPreferences.setSelectedEngine(engine)
            // A plain choice here replaces a setup Kokoro pick still waiting for its check (#2173).
            voiceOutputPreferences.setPendingKokoroCheck(false)
            voiceOutputPreferences.setPendingInflectCheck(false)
            // Re-tapping the selected engine must not re-run the Piper start logic.
            if (engine != previous) piperVoiceSetup.onEngineChosen(engine)
        }
    }
    /** Lets the Kokoro pack download over mobile data; other downloads keep the global network choice. */
    fun useMobileDataForKokoro() {
        val states = modelDownloadManager.downloadStates.value
        KokoroSetup.kernelModels()
            .filter { states[it] !is DownloadState.Downloaded }
            .forEach { modelDownloadManager.startDownload(it, restartRunning = true, allowMobileData = true) }
    }


    /**
     * Kokoro card check (#2170): loads what the check needs, including the chat model, measures, then selects Kokoro and
     * plays a sample, or says why it could not. Runs when a download finishes or a downloaded pack is picked. A pass
     * already taken on this build, pack and threshold selects Kokoro straight away with no measurement (#2174).
     */
    fun checkKokoroSpeed() = runKokoroCheck(force = false)

    /** Check again (#2174): measures even when a pass is cached. */
    fun checkKokoroSpeedAgain() = runKokoroCheck(force = true)

    private fun runKokoroCheck(force: Boolean) {
        if (_uiState.value.kokoroSpeed is KokoroSpeedUiState.Checking || !kokoroPackReady()) return
        val previous = _uiState.value.selectedOutputEngine
        _uiState.update { it.copy(kokoroSpeed = KokoroSpeedUiState.Checking(), kokoroSampleError = null) }
        viewModelScope.launch {
            // A Settings check takes over a setup pick still waiting for its automatic check (#2173).
            voiceOutputPreferences.setPendingKokoroCheck(false)
            if (!force && kokoroSpeedCheckCache.hasValidPass()) {
                _uiState.update { it.copy(kokoroSpeed = KokoroSpeedUiState.Idle) }
                // Only select when the user has not picked another engine while the cache was read.
                if (_uiState.value.selectedOutputEngine == previous) selectKokoroEngine()
                return@launch
            }
            try {
                val result = voiceSpeedCheckLock.withLock { when (val loadResult = chatModelLoader.ensureLoaded()) {
                    ChatModelLoadResult.Loaded -> kokoroVoiceOutputController.measureSpeed { run, runs ->
                        _uiState.update { it.copy(kokoroSpeed = KokoroSpeedUiState.Checking(run, runs)) }
                    }
                    ChatModelLoadResult.NoModelDownloaded -> KokoroSpeedResult.Unavailable(KOKORO_NO_CHAT_MODEL_MESSAGE)
                    is ChatModelLoadResult.Failed -> {
                        Log.w(KOKORO_CHECK_LOG_TAG, "Kokoro check: chat model failed to load", loadResult.cause)
                        KokoroSpeedResult.Unavailable(KOKORO_CHECK_UNAVAILABLE_MESSAGE)
                    }
                } }
                applyKokoroCheckResult(result, previous)
            } finally {
                // Also runs when leaving Settings cancels the check, so a loaded engine is not kept in memory.
                releaseKokoroUnlessSelected()
            }
        }
    }

    private fun kokoroPackReady(): Boolean {
        val states = _uiState.value.kokoroStates.values
        return states.isNotEmpty() && states.all { it is DownloadState.Downloaded }
    }

    /** Why a Kokoro sample did not play: the memory refusal names the cause (#2586), anything else keeps the generic line. */
    private fun kokoroSampleFailure(message: String): String =
        VoiceOutputCopy.kokoroSampleFailure(message, aiModelLoaded = kokoroVoiceOutputController.isAiModelLoaded())

    private suspend fun applyKokoroCheckResult(result: KokoroSpeedResult, previous: VoiceOutputEngine) {
        // The measurement is a fact even if the user changed the engine meanwhile, so it is cached either way (#2174).
        // A memory refusal is no speed verdict (#2586): it leaves the cached pass as it was.
        when {
            result is KokoroSpeedResult.Measured && result.allowsKokoro -> kokoroSpeedCheckCache.recordPass()
            result is KokoroSpeedResult.Unavailable && result.memoryShort -> Unit
            else -> kokoroSpeedCheckCache.recordNotPassed()
        }
        val current = _uiState.value.selectedOutputEngine
        when {
            result is KokoroSpeedResult.Unavailable && result.memoryShort ->
                _uiState.update {
                    it.copy(kokoroSpeed = KokoroSpeedUiState.Failed(stayingOn = VoiceOutputCopy.title(current), memoryShort = true, details = result.details))
                }
            result is KokoroSpeedResult.Unavailable ->
                _uiState.update { it.copy(kokoroSpeed = KokoroSpeedUiState.CannotRun(result.message, result.details)) }
            // The user picked another engine during the check; their choice stands, so a pass is not applied.
            current != previous -> _uiState.update { it.copy(kokoroSpeed = KokoroSpeedUiState.Idle) }
            result is KokoroSpeedResult.Measured && result.allowsKokoro -> {
                selectKokoroEngine()
                val sample = kokoroVoiceOutputController.speak(VoiceSpeakRequest(text = VoiceOutputCopy.SAMPLE_TEXT))
                _uiState.update {
                    it.copy(kokoroSampleError = (sample as? VoiceOutputResult.Unavailable)?.let { kokoroSampleFailure(it.message) })
                }
            }
            else -> _uiState.update {
                it.copy(
                    kokoroSpeed = KokoroSpeedUiState.Failed(
                        stayingOn = VoiceOutputCopy.title(current),
                        details = (result as? KokoroSpeedResult.Measured)?.let { speedCheckDetails(it, KOKORO_SELECT_MAX_MEDIAN_RTF) },
                    ),
                )
            }
        }
    }

    /**
     * Inflect card check (#2494): the same speed and memory gate as Kokoro, on Inflect's own runner. A pass selects
     * Inflect; a failure or refusal keeps the engine selected before the tap. A pass already stored on this build is
     * used without measuring, as Kokoro's is (#2174).
     */
    private fun checkInflectSpeed(force: Boolean) {
        if (_uiState.value.inflectSpeed is KokoroSpeedUiState.Checking) return
        val availability = _uiState.value.inflectMicroAvailability
        if (availability !is ModelAvailabilityState.Ready) {
            // Feedback for a tap before the graphs are on disk; the check runs when the download finishes (#2494).
            val reason = if (availability is ModelAvailabilityState.Preparing) INFLECT_STILL_DOWNLOADING_MESSAGE else INFLECT_NOT_DOWNLOADED_MESSAGE
            _uiState.update { it.copy(inflectSpeed = KokoroSpeedUiState.CannotRun(reason)) }
            return
        }
        val previous = _uiState.value.selectedOutputEngine
        viewModelScope.launch {
            // A Settings check takes over a setup pick still waiting for its background check (#2494).
            voiceOutputPreferences.setPendingInflectCheck(false)
            if (!force && voiceOutputPreferences.inflectSpeedPass.first() == inflectSpeedCheckKey(context)) {
                _uiState.update { it.copy(inflectSpeed = KokoroSpeedUiState.Idle) }
                // Only select when the user has not picked another engine while the cache was read.
                if (_uiState.value.selectedOutputEngine == previous) selectInflectEngine()
                return@launch
            }
            _uiState.update { it.copy(inflectSpeed = KokoroSpeedUiState.Checking()) }
            val work = inflectSettingsCheck.join(previous)
            var appliedResult = false
            try {
                // The result is applied before this caller leaves, so a first-time pass selects Inflect before any unload (#2840).
                val result = withTimeoutOrNull(INFLECT_CHECK_TIMEOUT_MS) { work.await() }?.also { appliedResult = true } ?: run {
                    Log.w(
                        KOKORO_CHECK_LOG_TAG,
                        "Inflect check did not finish within ${INFLECT_CHECK_TIMEOUT_MS}ms; stage=${inflectSettingsCheck.stage.value}",
                    )
                    KokoroSpeedResult.Unavailable(INFLECT_CHECK_TIMED_OUT_MESSAGE, timedOut = true)
                }
                applyInflectCheckResult(result, previous)
            } finally {
                inflectSettingsCheck.leave(work, previous, applied = appliedResult)
            }
        }
    }

    /** "Check again" on the Inflect card: measures even when a pass is stored (#2494), as Kokoro's does (#2174). */
    fun checkInflectSpeedAgain() = checkInflectSpeed(force = true)

    private suspend fun applyInflectCheckResult(result: KokoroSpeedResult, previous: VoiceOutputEngine) {
        // The measurement is a fact even if the user changed the engine meanwhile, so the pass is stored either way.
        // A memory refusal (#2594) or a timeout (#2840) is no speed verdict: the stored pass is left as it is.
        if (!isInflectMemoryRefusal(result) && !isInflectCheckTimeout(result)) {
            voiceOutputPreferences.setInflectSpeedPass(if (inflectCheckPasses(result)) inflectSpeedCheckKey(context) else null)
        }
        val current = _uiState.value.selectedOutputEngine
        when {
            result is KokoroSpeedResult.Unavailable && result.memoryShort ->
                _uiState.update {
                    it.copy(inflectSpeed = KokoroSpeedUiState.Failed(stayingOn = VoiceOutputCopy.title(current), memoryShort = true, details = result.details))
                }
            result is KokoroSpeedResult.Unavailable ->
                _uiState.update { it.copy(inflectSpeed = KokoroSpeedUiState.CannotRun(result.message, result.details)) }
            // The user picked another engine during the check; their choice stands, so a pass is not applied.
            current != previous -> _uiState.update { it.copy(inflectSpeed = KokoroSpeedUiState.Idle) }
            engineAfterInflectCheck(result, previous) == VoiceOutputEngine.InflectMicroExperimental -> selectInflectEngine()
            else -> _uiState.update {
                it.copy(
                    inflectSpeed = KokoroSpeedUiState.Failed(
                        stayingOn = VoiceOutputCopy.title(current),
                        details = (result as? KokoroSpeedResult.Measured)?.let { speedCheckDetails(it, INFLECT_SELECT_MAX_MEDIAN_RTF) },
                    ),
                )
            }
        }
    }

    /** Selects Inflect after a pass, from the check or a stored pass (#2494). */
    private suspend fun selectInflectEngine() {
        _uiState.update {
            it.copy(selectedOutputEngine = VoiceOutputEngine.InflectMicroExperimental, inflectSpeed = KokoroSpeedUiState.Idle)
                .withInflectAvailability()
        }
        voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.InflectMicroExperimental)
        piperVoiceSetup.onEngineChosen(VoiceOutputEngine.InflectMicroExperimental)
    }

    /** Selects Kokoro after a pass, from the check or the cache. */
    private suspend fun selectKokoroEngine() {
        _uiState.update {
            it.copy(selectedOutputEngine = VoiceOutputEngine.KokoroExperimental, kokoroSpeed = KokoroSpeedUiState.Idle)
                .withInflectAvailability()
        }
        voiceOutputPreferences.setSelectedEngine(VoiceOutputEngine.KokoroExperimental)
        piperVoiceSetup.onEngineChosen(VoiceOutputEngine.KokoroExperimental)
    }

    /** Frees the engine a speed test or gate loaded, unless Kokoro is the selected engine. Safe during cancellation. */
    private fun releaseKokoroUnlessSelected() {
        if (_uiState.value.selectedOutputEngine != VoiceOutputEngine.KokoroExperimental) {
            kokoroVoiceOutputController.unloadEngine("settings-release-kokoro-not-selected")
        }
    }

    /** What a reopened card shows for a check that finished with no screen waiting (#2868). A pass shows the selected engine. */
    private fun settledInflectSpeed(result: KokoroSpeedResult, current: VoiceOutputEngine): KokoroSpeedUiState = when {
        inflectCheckPasses(result) -> KokoroSpeedUiState.Idle
        result is KokoroSpeedResult.Unavailable && result.memoryShort ->
            KokoroSpeedUiState.Failed(stayingOn = VoiceOutputCopy.title(current), memoryShort = true, details = result.details)
        result is KokoroSpeedResult.Unavailable -> KokoroSpeedUiState.CannotRun(result.message, result.details)
        result is KokoroSpeedResult.Measured -> KokoroSpeedUiState.Failed(
            stayingOn = VoiceOutputCopy.title(current),
            details = speedCheckDetails(result, INFLECT_SELECT_MAX_MEDIAN_RTF),
        )
        else -> KokoroSpeedUiState.Idle
    }

    /** The numbers behind a speed fail: the memory the check read, and the median real-time factor it measured. */
    private fun speedCheckDetails(result: KokoroSpeedResult.Measured, maxRtf: Double): String = listOfNotNull(
        result.memoryDetails,
        "Speed: ${"%.2f".format(Locale.ROOT, result.realTimeFactor)}x real time; needs ${"%.2f".format(Locale.ROOT, maxRtf)} or less.",
    ).joinToString("\n")

    /** Lets this voice pack download over mobile data. Other downloads keep the global network choice (#1868). */
    fun useMobileDataForVoice(voice: SherpaPiperVoice) {
        sherpaVoicePackDownloadManager.startDownload(voice, restartRunning = true, allowMobileData = true)
    }

    /**
     * Hear a sample on a downloaded voice card (#2174). It plays through that card's own engine, not the selected one.
     * One sample plays at a time: a tap on another card switches to it, and a tap on the playing card stops it.
     */
    fun toggleVoiceSample(card: VoiceSampleCard) {
        val wasPlaying = _uiState.value.activeVoiceSample
        stopVoiceSample()
        if (wasPlaying == card || !isCardReady(card)) return
        startSample(card)
    }

    /**
     * A downloaded Piper row's sample (#2174). It plays through that row's voice without changing the saved one (#2173):
     * a sample previews a voice, so tapping one does not select it.
     */
    fun togglePiperSample(voice: SherpaPiperVoice) {
        val wasPlaying = _uiState.value.activeVoiceSample == VoiceSampleCard.PIPER && _uiState.value.activeSampleVoice == voice
        stopVoiceSample()
        val downloaded = _uiState.value.sherpaVoices.firstOrNull { it.voice == voice }?.downloadState is
            VoicePackDownloadState.Downloaded
        if (wasPlaying || !downloaded || samplesBlocked()) return
        startSample(VoiceSampleCard.PIPER, sherpaVoice = voice)
    }

    private fun startSample(card: VoiceSampleCard, sherpaVoice: SherpaPiperVoice? = null) {
        _uiState.update { it.copy(activeVoiceSample = card, activeSampleVoice = sherpaVoice, voiceSampleError = null) }
        // Bumped before launch so the order does not depend on the dispatcher; only Kokoro samples bump it.
        val kokoroGeneration = if (card == VoiceSampleCard.KOKORO) ++kokoroSampleGeneration else 0L
        sampleJob = viewModelScope.launch {
            val result = when (card) {
                VoiceSampleCard.PIPER -> sherpaVoiceOutputController.speak(
                    VoiceSpeakRequest(text = VoiceOutputCopy.SAMPLE_TEXT, sherpaVoice = sherpaVoice),
                )
                VoiceSampleCard.INFLECT -> inflectMicroVoiceOutputController.speak(VoiceSpeakRequest(text = VoiceOutputCopy.SAMPLE_TEXT))
                VoiceSampleCard.KOKORO -> try {
                    kokoroVoiceOutputController.speak(
                        VoiceSpeakRequest(text = VoiceOutputCopy.SAMPLE_TEXT, kokoroVoice = _uiState.value.selectedKokoroVoice),
                    )
                } finally {
                    releaseKokoroAfterSample(kokoroGeneration)
                }
                VoiceSampleCard.PHONE -> androidTextToSpeechController.speak(VoiceSpeakRequest(text = VoiceOutputCopy.SAMPLE_TEXT))
            }
            // A cancelled sample ends silently: its tap already cleared the state, and a newer sample must not be cleared.
            if (!isActive) return@launch
            _uiState.update {
                if (it.activeVoiceSample != card) {
                    it
                } else {
                    it.copy(
                        activeVoiceSample = null,
                        activeSampleVoice = null,
                        voiceSampleError = (result as? VoiceOutputResult.Unavailable)?.let {
                            if (card == VoiceSampleCard.KOKORO && VoiceOutputCopy.isKokoroMemoryRefusal(it.message)) {
                                kokoroSampleFailure(it.message.orEmpty())
                            } else {
                                SAMPLE_FAILED_MESSAGE
                            }
                        },
                    )
                }
            }
        }
    }

    /**
     * Frees the Kokoro engine a sample loaded, once the sample ends or is cancelled, when Kokoro is not the selected
     * engine (#2522). Runs under NonCancellable so a cancelled sample still releases it.
     */
    private suspend fun releaseKokoroAfterSample(generation: Long) = withContext(NonCancellable) {
        if (generation != kokoroSampleGeneration) return@withContext // a newer Kokoro sample is active and will release it
        if (voiceOutputPreferences.selectedEngine.first() != VoiceOutputEngine.KokoroExperimental) {
            kokoroVoiceOutputController.unloadEngine("sample")
        }
    }

    /** Stops the sample that is playing, if any (#2174). */
    fun stopVoiceSample() {
        val playing = _uiState.value.activeVoiceSample ?: return
        sampleJob?.cancel()
        sampleJob = null
        when (playing) {
            VoiceSampleCard.PIPER -> sherpaVoiceOutputController.stop()
            VoiceSampleCard.INFLECT -> inflectMicroVoiceOutputController.stop()
            VoiceSampleCard.KOKORO -> kokoroVoiceOutputController.stop()
            VoiceSampleCard.PHONE -> androidTextToSpeechController.stop()
        }
        _uiState.update { it.copy(activeVoiceSample = null, activeSampleVoice = null) }
    }

    override fun onCleared() {
        stopVoiceSample()
        super.onCleared()
    }

    private fun isCardReady(card: VoiceSampleCard): Boolean = !samplesBlocked() && when (card) {
        VoiceSampleCard.PIPER -> _uiState.value.hasDownloadedSherpaVoice
        VoiceSampleCard.INFLECT -> _uiState.value.isInflectMicroReady
        VoiceSampleCard.KOKORO -> kokoroPackReady()
        VoiceSampleCard.PHONE -> true
    }

    /** Samples wait while a Kokoro check runs: the check times the phone, and a sample would play over it (#2173). */
    private fun samplesBlocked(): Boolean = _uiState.value.kokoroSpeed is KokoroSpeedUiState.Checking

    fun setSherpaVoice(voice: SherpaPiperVoice) {
        if (isReleaseBuild && !voice.releaseVisible) {
            return
        }
        val row = _uiState.value.sherpaVoices.firstOrNull { it.voice == voice }
        if (row?.downloadState !is VoicePackDownloadState.Downloaded) {
            return
        }
        _uiState.update { it.copy(selectedSherpaVoice = voice) }
        viewModelScope.launch {
            voiceOutputPreferences.setSelectedSherpaVoice(voice)
        }
    }

    fun downloadSherpaVoice(voice: SherpaPiperVoice) {
        if (isReleaseBuild && !voice.releaseVisible) {
            return
        }
        sherpaVoicePackDownloadManager.startDownload(voice)
    }

    fun cancelSherpaVoiceDownload(voice: SherpaPiperVoice) {
        sherpaVoicePackDownloadManager.cancelDownload(voice)
    }

    fun deleteSherpaVoice(voice: SherpaPiperVoice) {
        sherpaVoicePackDownloadManager.deleteVoice(voice)
    }

    fun setSherpaSpeed(speed: Float) {
        _uiState.update { it.copy(sherpaSpeed = speed) }
        viewModelScope.launch {
            voiceOutputPreferences.setSherpaSpeed(speed)
        }
    }

    /** Kokoro and Inflect Micro speech speed (#2509). The preference clamps it; the slider only offers 0.7..1.4. */
    fun setKokoroSpeechSpeed(speed: Float) {
        _uiState.update { it.copy(kokoroSpeechSpeed = speed) }
        viewModelScope.launch {
            voiceOutputPreferences.setKokoroSpeechSpeed(speed)
        }
    }

    fun setSherpaPitch(pitch: Float) {
        _uiState.update { it.copy(sherpaPitch = pitch) }
        viewModelScope.launch {
            voiceOutputPreferences.setVoicePitch(pitch)
        }
    }

    fun setSherpaGain(gain: Float) {
        _uiState.update { it.copy(sherpaGain = gain) }
        viewModelScope.launch {
            voiceOutputPreferences.setVoiceGain(gain)
        }
    }

    fun setAutoSpeak(enabled: Boolean) {
        _uiState.update { it.copy(autoSpeak = enabled) }
        viewModelScope.launch {
            voiceOutputPreferences.setAutoSpeak(enabled)
        }
    }

    fun setPlaceDidYouMeanEnabled(enabled: Boolean) {
        _uiState.update { it.copy(placeDidYouMeanEnabled = enabled) }
        viewModelScope.launch {
            voiceOutputPreferences.setPlaceDidYouMeanEnabled(enabled)
        }
    }

    fun setMaxSpokenSentences(count: Int) {
        _uiState.update { it.copy(maxSpokenSentences = count) }
        viewModelScope.launch {
            voiceOutputPreferences.setMaxSpokenSentences(count)
        }
    }

    fun setActiveSpeakerId(sid: Int) {
        _uiState.update { it.copy(activeSpeakerId = sid) }
        viewModelScope.launch {
            voiceOutputPreferences.setActiveSpeakerId(sid)
        }
    }

    fun setAllowOnlineSpeechFallback(allowed: Boolean) {
        _uiState.update { it.copy(allowOnlineSpeechFallback = allowed) }
        viewModelScope.launch {
            voiceInputPreferences.setAllowOnlineSpeechFallback(allowed)
        }
    }

    /**
     * Chooses the asr4all size. [Asr4allSizeSwitcher] downloads it while the active size stays selected,
     * and stores it once every file is present.
     */
    fun setAsr4allSize(size: Asr4AllSize) = asr4allSizeSwitcher.select(size)

    /** Ticks or unticks the Terms of Use on the asr4all speech card. Stored at once (#1998). */
    fun onTermsAcceptedChanged(accepted: Boolean) {
        viewModelScope.launch { termsAcceptancePreferences.setAccepted(accepted, source = TermsAcceptanceSource.VOICE_SETTINGS) }
    }

    fun setAutoStartAlertVoiceCommandsEnabled(enabled: Boolean) {
        _uiState.update { it.copy(autoStartAlertVoiceCommandsEnabled = enabled) }
        viewModelScope.launch {
            voiceInputPreferences.setAutoStartAlertVoiceCommandsEnabled(enabled)
        }
    }

    fun setKokoroVoice(voice: KokoroVoice) {
        _uiState.update { it.copy(selectedKokoroVoice = voice) }
        viewModelScope.launch { voiceOutputPreferences.setSelectedKokoroVoice(voice) }
    }

    fun downloadKokoroPack() = KokoroSetup.queue(modelDownloadManager)

    fun cancelKokoroPackDownload() {
        val states = modelDownloadManager.downloadStates.value
        KokoroSetup.kernelModels().filter { states[it] is DownloadState.Downloading }
            .forEach(modelDownloadManager::cancelDownload)
    }

    fun deleteKokoroPack() = viewModelScope.launch(Dispatchers.IO) {
        kokoroVoiceOutputController.unloadEngine("delete-kokoro-pack")
        deleteModelFiles(KokoroSetup.kernelModels())
    }
    // ── Hey Jandal ────────────────────────────────────────────────────────────

    fun setHeyJandalEnabled(enabled: Boolean) {
        _uiState.update { it.copy(heyJandalEnabled = enabled) }
        viewModelScope.launch {
            wakeWordPreferences.setHeyJandalEnabled(enabled)
            if (enabled) {
                wakeVerifierKernelModels().forEach(modelDownloadManager::startDownload)
            }
        }
    }

    /**
     * Enforce Hey Jandal microphone grant state.
     * If Hey Jandal is currently enabled and [readiness] is not [MicrophoneReadiness.Granted],
     * disable it. Call from VoiceScreen's ON_RESUME handler and after grant callbacks.
     */
    fun enforceHeyJandalMicReadiness(readiness: MicrophoneReadiness): Boolean {
        if (!_uiState.value.heyJandalEnabled) return false
        when (readiness) {
            MicrophoneReadiness.Granted -> return false
            else -> {
                setHeyJandalEnabled(false)
                return true
            }
        }
    }

    fun setWakeWordThreshold(threshold: Float) {
        _uiState.update { it.copy(wakeWordThreshold = threshold) }
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                wakeWordPreferences.setConfidenceThreshold(threshold)
            }
        }
    }

    /**
     * Called from VoiceScreen on every resume to keep the assistant-role badge in sync.
     */
    fun refreshAssistantStatus(isRoleHeld: Boolean) {
        _uiState.update { it.copy(isDefaultAssistant = isRoleHeld) }
    }
}

internal const val SAMPLE_FAILED_MESSAGE =
    "Couldn't play the sample. Delete the voice and download it again, then retry."

/** Kokoro card check state (#2170). A pass selects Kokoro and returns to Idle. */
sealed interface KokoroSpeedUiState {
    data object Idle : KokoroSpeedUiState
    data class Checking(val run: Int = 0, val runs: Int = KOKORO_SPEED_TEST_RUNS) : KokoroSpeedUiState
    /** Too slow, or not enough free memory ([memoryShort]); [stayingOn] is the title of the engine that stays selected. */
    data class Failed(val stayingOn: String, val memoryShort: Boolean = false, val details: String? = null) : KokoroSpeedUiState
    /** The check could not run; [reason] is one plain sentence, [details] the numbers behind it. */
    data class CannotRun(val reason: String, val details: String? = null) : KokoroSpeedUiState
}

internal const val INFLECT_STILL_DOWNLOADING_MESSAGE = "Inflect Micro is still downloading. The check runs when the download finishes."
internal const val INFLECT_NOT_DOWNLOADED_MESSAGE = "Download Inflect Micro first; the check runs when the download finishes."
internal const val KOKORO_NO_CHAT_MODEL_MESSAGE = "Kokoro can't be checked until a chat model is downloaded."
internal const val KOKORO_CHECK_UNAVAILABLE_MESSAGE = "Couldn't prepare the check on this phone."
private const val KOKORO_CHECK_LOG_TAG = "KernelAI"