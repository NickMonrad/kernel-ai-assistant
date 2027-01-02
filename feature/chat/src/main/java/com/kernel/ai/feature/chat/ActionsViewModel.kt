package com.kernel.ai.feature.chat

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.memory.entity.QuickActionEntity
import com.kernel.ai.core.skills.HelpReply
import com.kernel.ai.core.skills.FramedTurnGate
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.natives.UnknownIntentReplies
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillOutcomeEvents
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.inference.diagnostics.RepromptSkipReason
import com.kernel.ai.core.inference.diagnostics.SttFailure
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.permissions.DenialOutcome
import com.kernel.ai.core.permissions.PermissionDenialClassifier
import com.kernel.ai.core.permissions.requiredReply
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SettingsDeepLink
import com.kernel.ai.core.skills.ToolPresentationJson
import com.kernel.ai.core.skills.toSpokenSummary
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.CANCEL_CLOCK_SLOT
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_SLOT
import com.kernel.ai.core.skills.slot.CancelClockQuestion
import com.kernel.ai.core.skills.slot.CancelClockStep
import com.kernel.ai.core.skills.slot.ContactChoiceResolver
import com.kernel.ai.core.skills.slot.ContactChoiceStep
import com.kernel.ai.core.skills.slot.quietIfLocked
import com.kernel.ai.core.skills.slot.ReminderSlotReply
import com.kernel.ai.core.skills.slot.SLOT_CANCELLED_REPLY
import com.kernel.ai.core.skills.slot.isCancelLedAlarmReply
import com.kernel.ai.core.skills.slot.refusesAlarmTimeReply
import com.kernel.ai.core.skills.slot.SLOT_LEFT_REPLY
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.skills.slot.apologisedTimeOfDayQuestion
import com.kernel.ai.core.skills.slot.bareAlarmTimeSchedule
import com.kernel.ai.core.skills.slot.completedSlotParams
import com.kernel.ai.core.skills.slot.isPlaceCancelReply
import com.kernel.ai.core.skills.slot.isHerePlaceReply
import com.kernel.ai.core.skills.slot.isPlaceSlot
import com.kernel.ai.core.skills.slot.isSlotCancelReply
import com.kernel.ai.core.skills.slot.placeReplyRunsOtherCommand
import com.kernel.ai.core.skills.slot.placeReplyRunsOtherCommandWithoutLookup
import com.kernel.ai.core.skills.slot.startsWithCallVerb
import com.kernel.ai.core.skills.slot.mayBeOtherCommand
import com.kernel.ai.core.skills.slot.nextMissCount
import java.time.LocalDateTime
import com.kernel.ai.core.skills.slot.normalizeSlotReply
import com.kernel.ai.core.skills.slot.retryApologyPrefix
import com.kernel.ai.core.skills.slot.scheduleSlotReply
import com.kernel.ai.core.skills.slot.withRetryApology
import com.kernel.ai.core.skills.slot.withWrittenClock
import com.kernel.ai.core.skills.slot.WHICH_ALARM_GIVEUP_REPLY
import com.kernel.ai.core.skills.slot.WHICH_ALARM_SLOT
import com.kernel.ai.core.skills.slot.WhichAlarm
import com.kernel.ai.core.skills.slot.WhichAlarmStep
import com.kernel.ai.core.skills.slot.alarmTimeReask
import com.kernel.ai.core.skills.slot.isAlarmQuestion
import com.kernel.ai.core.voice.SpeechCardText
import com.kernel.ai.core.voice.StartListeningCueContext
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.CAPTURE_DEADLINE_CATEGORY
import com.kernel.ai.core.voice.ASR4ALL_START_NOTICE
import com.kernel.ai.core.voice.ASR4ALL_STALL_NOTICE
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.intent.LockedActionPolicy
import com.kernel.ai.core.skills.intent.PLACE_MISS_ENDED_REPLY
import com.kernel.ai.core.skills.intent.PendingPlaceDidYouMean
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanAnswer
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanReply
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanSuggester
import com.kernel.ai.core.skills.intent.placeDidYouMeanQuestionWithin
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.skills.intent.shapedAfter
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceRecovery
import com.kernel.ai.core.voice.VoiceRefusal
import com.kernel.ai.core.voice.recoveryFor
import com.kernel.ai.core.voice.startListening
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import com.kernel.ai.core.voice.speakRetryPrompt
import com.kernel.ai.core.voice.withFreeTextAnswer
import com.kernel.ai.core.voice.withVoiceRetryAttempt
import com.kernel.ai.core.voice.REASK_CAPTURE_DELAY_MS
import com.kernel.ai.core.voice.isRetryPromptEcho
import com.kernel.ai.core.voice.slotSkipsEchoGuard
import com.kernel.ai.core.voice.handOffBlocksRetry
import com.kernel.ai.core.voice.noticesFor
import com.kernel.ai.core.voice.stopListening
import com.kernel.ai.core.voice.cancelListening
import com.kernel.ai.core.voice.SpeechStopCoordinator
import com.kernel.ai.core.voice.SpeechStopReason
import com.kernel.ai.core.voice.stopFor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import javax.inject.Inject

private const val TAG = "KernelAI"
private const val SLOT_REPLY_REARM_DELAY_MS = 350L
private const val VOICE_REPLY_TTS_DELAY_MS = 150L
private const val SLOT_PROMPT_START_TIMEOUT_MS = 10_000L
private const val SLOT_PROMPT_PLAYBACK_SAFETY_MS = 15_000L
private const val VOICE_COMMAND_DUPLICATE_WINDOW_MS = 2_000L
/** UI-side bound on one command-style capture (#2078). Above the controller's 30 s wall limit plus its 3 s join bound. */
private const val CAPTURE_UI_DEADLINE_MS = 40_000L
/** Spoken and shown after a silent or unrecognised command capture (#790). */
private const val COMMAND_RETRY_PROMPT = "Sorry, I didn't catch that. Please try again."

/** Answered in chat: a forget asks for a yes there, and an undo belongs to it (#2581, #2960). */
private val FORGET_CHAT_INTENTS = setOf("forget_memory", "undo_forget")

/** The error a re-ask capture reports when the reopened mic heard only Jandal's own prompt (#2508). */
private const val ECHO_CAPTURE_MESSAGE = "No speech heard. Try again."
/** Spoken for a voice hand-off to chat when Speak replies to voice questions is off; the answer then stays in chat (#2290). */
private const val HANDOFF_ACK_AUTO_SPEAK_OFF = "Sending to Jandal. The answer will be in chat."
/** Spoken for a voice meal-planner hand-off when Speak replies to voice questions is off; the planner continues in chat. */
private const val HANDOFF_MEAL_PLANNER_AUTO_SPEAK_OFF = "Opening Jandal for meal planning. It will continue in chat."

/** How long a cancelled reply's text identifies its late start (#2240). Late starts arrive within seconds. */
private const val CANCELLED_SPEECH_TTL_MS = 10_000L
/** Shortest identifying run of speech text; a reply shorter than this is matched whole (#2240). */
private const val CANCELLED_MATCH_MIN_CHARS = 10

/** Input modality for an action. Carried through slot-fill state for voice-readiness (#350/#588). */
enum class InputMode { Text, Voice }

/**
 * Manages the Actions tab: fast intent routing via [QuickIntentRouter] (Tier 2),
 * skill execution, action-history persistence, and local slot-fill state.
 *
 * Routing is synchronous (<30 ms) — no model loading required at app start.
 * Skill execution runs on the viewModelScope coroutine.
 *
 * Slot-fill state is managed locally here (not via SlotFillerManager, which is
 * ChatViewModel's concern). When QIR returns NeedsSlot, [_pendingSlot] is primed
 * and [ActionsScreen] shows a ModalBottomSheet. On reply, the merged params either
 * continue slot-fill for the next missing value or execute the intent. See #589/#601.
 */
@HiltViewModel
class ActionsViewModel @Inject constructor(
    private val quickIntentRouter: QuickIntentRouter,
    private val slotValidationRegistry: SlotValidationRegistry,
    private val skillRegistry: SkillRegistry,
    private val quickActionDao: QuickActionDao,
    private val voiceInputController: VoiceInputController,
    private val voiceOutputController: VoiceOutputController,
    private val speechStopCoordinator: SpeechStopCoordinator,
    private val voiceOutputPreferences: VoiceOutputPreferences,
    private val startListeningCuePlayer: StartListeningCuePlayer,
    private val voiceInputPreferences: com.kernel.ai.core.voice.VoiceInputPreferences,
    private val placeDidYouMeanSuggester: PlaceDidYouMeanSuggester? = null,
    private val placeQuestionOffers: PlaceQuestionOffers? = null,
    private val savedNameCheck: com.kernel.ai.core.skills.natives.SavedNameCheck,
    private val kokoroBackgroundWarmUp: com.kernel.ai.core.voice.kokoro.KokoroBackgroundWarmUp,
    private val greetingMatchGate: com.kernel.ai.core.voice.GreetingMatchGate = com.kernel.ai.core.voice.GreetingMatchGate(),
    private val heardCallForHelpGate: com.kernel.ai.core.voice.HeardCallForHelpGate = com.kernel.ai.core.voice.HeardCallForHelpGate(),
) : ViewModel() {

    init {
        // #2285: the te reo greeting matcher stays off while a slot or did-you-mean question is pending.
        greetingMatchGate.register(this) { _pendingSlot.value != null || pendingPlaceQuestion != null }
        heardCallForHelpGate.register(this) { heard, sessionId -> sessionId == actionsVoiceSessionId && cutCallForHelp(heard) != null }
    }

    // ── Action history ──────────────────────────────────────────────────────

    val actions: StateFlow<List<QuickActionEntity>> = quickActionDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // ── Loading / execution state ───────────────────────────────────────────

    sealed interface UiState {
        object Idle : UiState
        object Executing : UiState
    }

    sealed interface VoiceCaptureState {
        object Idle : VoiceCaptureState
        data class Preparing(val mode: VoiceCaptureMode) : VoiceCaptureState
        data class Listening(val mode: VoiceCaptureMode, val transcript: String = "") : VoiceCaptureState
        data class Processing(val mode: VoiceCaptureMode, val transcript: String) : VoiceCaptureState
    }

    sealed interface VoicePlaybackState {
        object Idle : VoicePlaybackState
        data class Speaking(val text: String) : VoicePlaybackState
    }

    /** One-shot navigation/UI events consumed by the screen. */
    sealed interface UiEvent {
        /** Query couldn't be handled by quick actions — navigate to chat for LLM processing. */
        data class NavigateToChat(
            val query: String,
            val speakResponse: Boolean,
            /** The quick action's voice hold, which the chat turn releases once it takes its own (#2000). */
            val holdSeq: Int = InferenceGenerationService.NO_HANDOFF,
            /** #2673: continue in this existing conversation (the one a locked action waits in); null opens a new chat. */
            val conversationId: String? = null,
        ) : UiEvent
        /** #3127: open the Quick Action sheet with the words heard before the recogniser failed. Nothing runs until Send. */
        data class EditHeardCommand(val text: String) : UiEvent
        /** Request CALL_PHONE permission via system dialog. */
        object RequestPhonePermission : UiEvent
        /** Request RECORD_AUDIO permission via system dialog. */
        object RequestMicrophonePermission : UiEvent
        /** Launch dialer with the resolved tel: URI (no CALL_PHONE needed). */
        data class LaunchDialer(val phoneNumber: String, val contact: String) : UiEvent
        /** Navigate to internal Settings → App Permissions for manual repair. */
        object NavigateToAppPermissions : UiEvent
        /** Navigate to app settings to repair CALL_PHONE permission. */
        object RepairPhonePermission : UiEvent
        /** Navigate to app settings to repair location permission. */
        object RepairLocationPermission : UiEvent
        /** Navigate to app settings to repair contacts permission. */
        object RepairContactsPermission : UiEvent
        /** Navigate to app settings to repair calendar permission. */
        object RepairCalendarPermission : UiEvent
        /** Navigate to app settings to repair microphone permission. */
        object RepairMicrophonePermission : UiEvent
        /** Open an in-app destination for a failed lookup's recovery action (#1859). Never dials. */
        data class OpenSettingsDeepLink(val link: SettingsDeepLink) : UiEvent
        /** Open Android DND special-access settings for notification policy grant. */
        object OpenDndSettings : UiEvent
        /** Open Android write-settings special-access panel for the user to grant. */
        object OpenWriteSettings : UiEvent
        /** Request ACCESS_COARSE_LOCATION permission via system dialog. */
        object RequestWeatherLocationPermission : UiEvent
        /** Request READ_CONTACTS permission via system dialog. */
        object RequestReadContactsPermission : UiEvent
        /** Request READ_CALENDAR permission via system dialog. */
        object RequestReadCalendarPermission : UiEvent
    }

    private data class PendingPhonePermissionAction(
        val query: String,
        val intentName: String,
        val params: Map<String, String>,
        val inputMode: InputMode,
        val phoneNumber: String? = null,
        val contact: String? = null,
        val capabilityKey: CapabilityKey = CapabilityKey.HandsFreeCalling,
    )

    private data class PendingDndAction(
        val query: String,
        val intentName: String,
        val params: Map<String, String>,
        val inputMode: InputMode,
        val enabled: Boolean,
    )

    private data class PendingWriteSettingsAction(
        val query: String,
        val intentName: String,
        val params: Map<String, String>,
        val inputMode: InputMode,
    )

    private data class PendingWeatherLocationAction(
        val query: String,
        val intentName: String,
        val params: Map<String, String>,
        val inputMode: InputMode,
    )

    private data class PendingContactPermissionAction(
        val query: String,
        val intentName: String,
        val params: Map<String, String>,
        val inputMode: InputMode,
        val contact: String,
    )

    private data class PendingCalendarLookupAction(
        val query: String,
        val intentName: String,
        val params: Map<String, String>,
        val inputMode: InputMode,
    )

    private data class ExecutedAction(
        val entity: QuickActionEntity,
        val spokenSummary: String?,
        val fallThroughToModel: Boolean = false,
        /** #2673: a HIGH call on a locked phone, held for the chat this voice quick action hands over to. */
        val lockedHandoff: Boolean = false,
        /** The skill did what was asked, so chat need not do it again (#2990). */
        val isDone: Boolean = false,
        /** #2980: the question a close contact match asks. It opens in the sheet; no history row is written for it. */
        val slotQuestion: PendingSlotRequest? = null,
        val needsPhonePermission: Boolean = false,
    )

    /**
     * Local slot-fill state. Holds the pending [PendingSlotRequest] plus the original
     * user query (for history logging) and the [InputMode] (for voice-readiness).
     */
    data class PendingSlotState(
        val request: PendingSlotRequest,
        val originalQuery: String,
        val inputMode: InputMode,
        // Identifies the question for the draft. A new question gets a new id; a silent voice re-ask keeps it (L5).
        val questionId: Long,
        // New for every prime, even when the prompt repeats. The sheet keys its field and submit state on it (#2413).
        val primeId: Long,
    )

    /** State for the contextual hands-free calling permission dialog. */
    data class HandsFreeCallingState(
        val phoneNumber: String,
        val contact: String,
        val isPermanentlyDenied: Boolean = false,
    )

    /** State for the contextual DND special-access surface. */
    data class DndState(
        val intentName: String,
        val enabled: Boolean,
        /** True when the user returned from settings without granting access. */
        val isAccessBlocked: Boolean = false,
    )

    /** State for the contextual write-settings special-access surface. */
    data class WriteSettingsState(
        val intentName: String,
        /** True when the user returned from settings without granting access. */
        val isAccessBlocked: Boolean = false,
    )

    /** State for the contextual weather-location permission dialog. */
    data class WeatherLocationState(
        /** True when the user has permanently denied the permission. */
        val isPermanentlyDenied: Boolean = false,
        /** True when a saved profile/home location is available. */
        val hasSavedLocation: Boolean = false,
    )

    /** State for the contextual contact-permission dialog. */
    data class ContactPermissionState(
        val actionName: String,
        /** True when the user has permanently denied the permission. */
        val isPermanentlyDenied: Boolean = false,
        /** Whether the action is a phone call (needs number), SMS (needs number), email (needs address), or calendar attendee. */
        val actionType: ContactActionType = ContactActionType.CALL,
    )

    enum class ContactActionType { CALL, SMS, EMAIL, CALENDAR_ATTENDEE }

    /** State for the contextual calendar-lookup permission dialog. */
    data class CalendarPermissionState(
        /** True when the user has permanently denied the permission. */
        val isPermanentlyDenied: Boolean = false,
    )

    /** State for the contextual microphone permission dialog. */
    data class MicrophoneState(
        val isPermanentlyDenied: Boolean = false,
    )

    private data class PendingMicrophoneAction(
        val mode: VoiceCaptureMode,
        val query: String? = null,
        val intentName: String? = null,
        val params: Map<String, String>? = null,
        val inputMode: InputMode? = null,
    )

    private val _uiState = MutableStateFlow<UiState>(UiState.Idle)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 1)
    val events = _events.asSharedFlow()

    /** #1850: one signal per mic start, consumed by the screen to fire the start haptic. */
    private val _listeningHaptics = Channel<Unit>(Channel.CONFLATED)
    val listeningHaptics: Flow<Unit> = _listeningHaptics.receiveAsFlow()
    /** #1850: live capture level (0..1) driving the Listening ring. */
    val voiceInputLevel: StateFlow<Float> get() = voiceInputController.inputLevel

    /** Non-null while waiting for the user to supply a missing slot value. */
    private val _pendingSlot = MutableStateFlow<PendingSlotState?>(null)
    val pendingSlot: StateFlow<PendingSlotState?> = _pendingSlot.asStateFlow()

    /**
     * Source of [PendingSlotState.questionId] and [PendingSlotState.primeId]. Seeded from the wall clock, not 0: a draft
     * restored after process death carries a questionId from the old process, and this process must not reissue it.
     */
    private var slotPrimeSeq = System.currentTimeMillis()

    /** Last error message to show in the UI. Cleared on next action. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    private val _voiceRefusal = MutableStateFlow<VoiceRefusal?>(null)

    /** The fix for the current [error] when it is a voice refusal with an action (#2049). */
    val errorRecovery: StateFlow<VoiceRecovery?> = combine(_error, _voiceRefusal) { error, refusal ->
        recoveryFor(error, refusal)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Non-null while the hands-free calling contextual dialog should be shown. */
    private val _handsFreeCallingState = MutableStateFlow<HandsFreeCallingState?>(null)
    val handsFreeCallingState: StateFlow<HandsFreeCallingState?> = _handsFreeCallingState.asStateFlow()

    /** Non-null while the DND special-access contextual surface should be shown. */
    private val _dndState = MutableStateFlow<DndState?>(null)
    val dndState: StateFlow<DndState?> = _dndState.asStateFlow()
    /** Non-null while the write-settings special-access contextual surface should be shown. */
    private val _writeSettingsState = MutableStateFlow<WriteSettingsState?>(null)
    val writeSettingsState: StateFlow<WriteSettingsState?> = _writeSettingsState.asStateFlow()
    private val _settingsActionState = MutableStateFlow<SettingsActionState?>(null)
    val settingsActionState: StateFlow<SettingsActionState?> = _settingsActionState.asStateFlow()

    /** Non-null while the contextual weather-location permission dialog should be shown. */
    private val _weatherLocationState = MutableStateFlow<WeatherLocationState?>(null)
    val weatherLocationState: StateFlow<WeatherLocationState?> = _weatherLocationState.asStateFlow()

    /** Non-null while the contextual contact-permission dialog should be shown. */
    private val _contactPermissionState = MutableStateFlow<ContactPermissionState?>(null)
    val contactPermissionState: StateFlow<ContactPermissionState?> = _contactPermissionState.asStateFlow()

    /** Non-null while the contextual calendar-lookup permission dialog should be shown. */
    private val _calendarPermissionState = MutableStateFlow<CalendarPermissionState?>(null)
    val calendarPermissionState: StateFlow<CalendarPermissionState?> = _calendarPermissionState.asStateFlow()

    /** Non-null while the contextual microphone permission dialog should be shown. */
    private val _microphoneState = MutableStateFlow<MicrophoneState?>(null)
    val microphoneState: StateFlow<MicrophoneState?> = _microphoneState.asStateFlow()

    private val _voiceCaptureState = MutableStateFlow<VoiceCaptureState>(VoiceCaptureState.Idle)
    val voiceCaptureState: StateFlow<VoiceCaptureState> = _voiceCaptureState.asStateFlow()

    /** #1850 first-use hint, same policy as the chat input bar. */
    private val _micHintVisible = MutableStateFlow(false)
    val micHintVisible: StateFlow<Boolean> = _micHintVisible.asStateFlow()

    private val _voicePlaybackState = MutableStateFlow<VoicePlaybackState>(VoicePlaybackState.Idle)
    val voicePlaybackState: StateFlow<VoicePlaybackState> = _voicePlaybackState.asStateFlow()

    private val _speakingActionId = MutableStateFlow<String?>(null)

    /** Id of the quick-action card whose reply is being read aloud (#1026), or null. */
    val speakingActionId: StateFlow<String?> = _speakingActionId.asStateFlow()
    private var speakActionJob: Job? = null

    /** Set once speech for the card in [_speakingActionId] has started; gates its SpeakingStopped reset. */
    private var actionSpeechAudible = false

    /** Set when a card starts while another card was playing: that card's stop may still arrive late. */
    private var actionStaleStopPending = false
    private val _slotReplyAutoRearmArmed = MutableStateFlow(false)
    val slotReplyAutoRearmArmed: StateFlow<Boolean> = _slotReplyAutoRearmArmed.asStateFlow()
    private val _slotPromptPlaybackStarted = MutableStateFlow(false)
    val slotPromptPlaybackStarted: StateFlow<Boolean> = _slotPromptPlaybackStarted.asStateFlow()
    private var expectedSlotPromptSpeech: String? = null
    /** The slot question's own speech job. A rephrased start counts as the question heard only while it runs (#2078). */
    private var slotQuestionSpeechJob: Job? = null
    private var shouldAutoStartVoiceSlotReply = false
    private var pendingVoiceSlotReplyRestartJob: Job? = null
    private var pendingVoiceSpeechJob: Job? = null
    /** Hold of a voice local answer while its speech plays; released when that speech stops, fails, or is cancelled (#2000). */
    private var answerSpeechHoldSeq = InferenceGenerationService.NO_HANDOFF
    private var pendingVoiceRetryJob: Job? = null

    /** The re-ask just spoken, while its capture is open. A transcript that echoes it is silence (#2508). */
    private var reaskEchoPrompt: String? = null
    private var captureDeadlineJob: Job? = null
    private var chunkedVoiceSpeechJob: Job? = null
    /**
     * Set by [cancelPendingVoiceSpeech]; cleared when the next reply starts speaking. It only gates the UI: a start
     * after a cancel is not shown. Whether it is stopped depends on [cancelledSpeechText] (#2240).
     */
    private var voiceSpeechCancelled = false
    /** Text of the reply queued but not yet reported as started; its matching SpeakingStarted clears it (#2240). */
    private var pendingSpeechText: String? = null
    /** Identity of a reply cancelled before its start: only a matching late start is stopped. Flushed or expired (#2240). */
    private var cancelledSpeechText: String? = null
    private var cancelledSpeechExpiryJob: Job? = null

    /**
     * True from the Actions screen's ON_STOP (screen off or Home) until its next ON_RESUME (#1918).
     * While set, no automatic path may open the mic: the command retry after a voice error, the
     * slot-reply re-arm after SpeakingStopped, and the slot sheet's safety net all check it through
     * [startVoiceCapture]. Speech may keep playing. Only a user tap, which needs a resumed screen,
     * opens the mic.
     */
    private var backgroundPaused = false

    /** Slot-question playback watchdog (#2082); see [onSlotPromptWatchdog]. */
    private var slotPromptWatchdogJob: Job? = null
    private var slotPromptWatchdogRespeaks = 0

    private var pendingWriteSettingsAction: PendingWriteSettingsAction? = null
    private var pendingPhonePermissionAction: PendingPhonePermissionAction? = null
    private var pendingContactPermissionAction: PendingContactPermissionAction? = null
    private var pendingCalendarLookupAction: PendingCalendarLookupAction? = null
    private var pendingMicrophoneAction: PendingMicrophoneAction? = null
    private var pendingDndAction: PendingDndAction? = null
    private var pendingWeatherLocationAction: PendingWeatherLocationAction? = null
    /**
     * Set when the user taps "Open DND access settings" and cleared on resume check completion.
     * Prevents lifecycle ON_RESUME from skipping the initial rationale dialog.
     */
    private var awaitingDndSettingsReturn = false
    /**
     * Set when the user taps "Open settings access" (write-settings) and cleared on resume check completion.
     * Prevents lifecycle ON_RESUME from skipping the initial rationale dialog.
     */
    private var awaitingWriteSettingsReturn = false
    private var awaitingPhoneSettingsReturn = false
    private var awaitingLocationSettingsReturn = false
    private var awaitingContactsSettingsReturn = false
    private var awaitingCalendarSettingsReturn = false
    private var awaitingMicrophoneSettingsReturn = false
    private val denialClassifier = PermissionDenialClassifier()
    /** Snapshot of pendingPhonePermissionAction set by onHandsFreeCallingRequestPermission.
     *  Used by onPhonePermissionDenied to reconstruct dialog state after dismiss clears
     *  the original pending action (true cancel). NOT nulled by dismiss — only by
     *  callback outcomes (grant, denial, open-app-permissions) and on-handler re-entry. */
    private var handsFreeCallingRequestState: PendingPhonePermissionAction? = null
    private var recentVoiceCommand: String? = null
    private var recentVoiceCommandAtMs: Long = 0L
    private var spokenResponsesEnabled = true

    /** Set by a voice hand-off to chat: its ON_STOP keeps the hand-off line speaking (#2290). */
    private var handoffSpeechSurvivesNavigation = false

    /** #2079 experimental: place question awaiting yes/no/silence (voice only). Never acted on without a yes. */
    private var pendingPlaceQuestion: PendingPlaceDidYouMean? = null
    /** Capture session this screen started; errors and notes are shown only for it (#1853). */
    private var actionsVoiceSessionId: Long? = null
    private var actionsVoiceAwaitingFinal = false
    private var actionsVoiceNoticeJob: Job? = null
    private var actionsVoiceAttemptId = 0L
    private var actionsVoiceStartJob: Job? = null

    /**
     * Tracks automatic voice retries for an idle command capture session.
     * Capped at [COMMAND_MAX_VOICE_RETRIES] to keep idle retry conservative.
     */
    private var commandVoiceRetryCount = 0

    init {
        // #1850: warm the selected recognizer off the main thread as Actions opens. Holds no mic.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { voiceInputController.prewarm() }
        viewModelScope.launch {
            voiceOutputPreferences.spokenResponsesEnabled.collect { enabled ->
                spokenResponsesEnabled = enabled
                if (enabled) {
                    voiceOutputController.warmUp()
                } else {
                    setSlotReplyAutoRearmArmed(false, "spokenResponsesDisabled")
                    cancelPendingVoiceSlotReplyRestart()
                    cancelPendingVoiceSpeech()
                    stopAllVoiceOutput()
                }
            }
        }
        viewModelScope.launch {
            voiceOutputPreferences.placeDidYouMeanEnabled.collect { enabled ->
                if (!enabled) pendingPlaceQuestion = null
            }
        }
        viewModelScope.launch {
            voiceInputController.events.collect { event ->
                val screenMode = screenCaptureMode(event.mode)
                when (event) {
                    // #2027: the pre-start event only moves the wake mic; readiness state stays with ListeningStarted.
                    is VoiceInputEvent.ListeningRequested -> Unit
                    is VoiceInputEvent.ListeningStarted -> {
                        if (!ownsVoiceCapture(screenMode, event.captureSessionId)) return@collect
                        // The slot mic is open: the never-started fallback no longer applies.
                        if (screenMode == VoiceCaptureMode.SlotReply) cancelSlotPromptWatchdog()
                        armCaptureDeadline(event.captureSessionId)
                        val currentTranscript = (voiceCaptureState.value as? VoiceCaptureState.Listening)
                            ?.takeIf { it.mode == screenMode }
                            ?.transcript
                            .orEmpty()
                        _voiceCaptureState.value = VoiceCaptureState.Listening(screenMode, currentTranscript)
                        startListeningCuePlayer.playCue(StartListeningCueContext.FOREGROUND)
                        _listeningHaptics.trySend(Unit)
                    }
                    is VoiceInputEvent.SpeechDetected -> Unit
                    is VoiceInputEvent.SpeechEnded -> {
                        if (!ownsVoiceCapture(screenMode, event.captureSessionId)) return@collect
                        actionsVoiceAwaitingFinal = true
                        (_voiceCaptureState.value as? VoiceCaptureState.Listening)?.let { listening ->
                            _voiceCaptureState.value = VoiceCaptureState.Processing(screenMode, listening.transcript)
                        }
                    }
                    is VoiceInputEvent.PartialTranscript -> {
                        if (!ownsVoiceCapture(screenMode, event.captureSessionId)) return@collect
                        _voiceCaptureState.value = VoiceCaptureState.Listening(screenMode, event.text)
                    }
                    is VoiceInputEvent.Transcript -> {
                        if (!ownsVoiceCapture(screenMode, event.captureSessionId)) return@collect
                        actionsVoiceAwaitingFinal = false
                        // Review r4 item 1: a did-you-mean partial counts only as a clear yes or no. Anything else is a
                        // silent miss, counted against the cap like the other slot silences, never a command or a name.
                        // So does one to "Shall I cancel it?" (#3421).
                        val openSlot = _pendingSlot.value?.request?.missingSlot?.name
                        if (event.fromPartial && screenMode == VoiceCaptureMode.SlotReply &&
                            ((openSlot == CONTACT_CHOICE_SLOT && !LockedActionPolicy.isYes(event.text) && !LockedActionPolicy.isNo(event.text)) ||
                                (openSlot == CANCEL_CLOCK_SLOT && !CancelClockQuestion.isClear(event.text)))
                        ) {
                            cancelCaptureDeadline()
                            onVoiceCaptureSilence(
                                mode = screenMode,
                                message = "Sorry, I didn't catch that.",
                                handedOff = false,
                                retryable = true,
                                deadline = false,
                            )
                            return@collect
                        }
                        val echoedPrompt = reaskEchoPrompt
                        reaskEchoPrompt = null
                        if (echoedPrompt != null && isEchoOf(echoedPrompt, event.text)) {
                            // #2508: the reopened mic heard the re-ask just spoken. It is silence, never a reply to send.
                            Log.d(TAG, "ActionsViewModel: re-ask echo discarded as silence")
                            _voiceCaptureState.value = VoiceCaptureState.Idle
                            cancelCaptureDeadline()
                            onVoiceCaptureSilence(
                                mode = screenMode,
                                message = ECHO_CAPTURE_MESSAGE,
                                handedOff = false,
                                retryable = true,
                                deadline = false,
                            )
                            return@collect
                        }
                        val normalizedTranscript = normalizeVoiceCommand(event.text)
                        _voiceCaptureState.value = VoiceCaptureState.Processing(screenMode, normalizedTranscript)
                        when (screenMode) {
                            VoiceCaptureMode.Command -> executeAction(normalizedTranscript, InputMode.Voice)
                            VoiceCaptureMode.SlotReply -> {
                                // A spoken cancel word ends the question through onSlotReply, as a typed one does (M1).
                                onSlotReply(normalizedTranscript, InputMode.Voice)
                            }
                            // Dictation has no chat surface and nothing starts it; its transcripts are not consumed here.
                            VoiceCaptureMode.AlertCommand, VoiceCaptureMode.Dictation -> Unit
                        }
                    }
                    is VoiceInputEvent.Error -> {
                        if (!ownsVoiceCapture(screenMode, event.captureSessionId)) {
                            // Other surfaces' captures (wake, chat, widget) are not ours. Show only the
                            // session this screen started; stopping clears the binding.
                            if (event.captureSessionId != 0L && event.captureSessionId == actionsVoiceSessionId) {
                                _error.value = event.message
                            }
                            return@collect
                        }
                        cancelCaptureDeadline()
                        val echoedPrompt = reaskEchoPrompt
                        reaskEchoPrompt = null
                        val heard = event.heardText?.takeUnless { echoedPrompt != null && isEchoOf(echoedPrompt, it) }
                        if (heard != null && handleHeardText(screenMode, heard)) return@collect
                        // #790: Auto-retry with reprompt on voice errors during slot-fill or idle command.
                        // #1853: a capture that already handed off to asr4all is not retried; a retry
                        // would start the failing Android native recognizer again.
                        val handedOff = voiceInputController.handOffBlocksRetry(event)
                        // A deadline-ended capture is not re-prompted: a timeout is not silence (#2078).
                        val retryable = !handedOff && event.category != CAPTURE_DEADLINE_CATEGORY
                        onVoiceCaptureSilence(
                            mode = screenMode,
                            message = event.message,
                            handedOff = handedOff,
                            retryable = retryable,
                            deadline = event.category == CAPTURE_DEADLINE_CATEGORY,
                        )
                    }
                    is VoiceInputEvent.ListeningStopped -> {
                        if (!ownsVoiceCapture(screenMode, event.captureSessionId)) return@collect
                        cancelCaptureDeadline()
                        // #2508: a Processing capture still waits for its Transcript, which consumes the re-ask prompt.
                        if (_voiceCaptureState.value !is VoiceCaptureState.Processing) reaskEchoPrompt = null
                        val currentState = _voiceCaptureState.value
                        when (currentState) {
                            is VoiceCaptureState.Listening -> {
                                _voiceCaptureState.value = if (event.cancelled || currentState.transcript.isBlank()) {
                                    VoiceCaptureState.Idle
                                } else {
                                    VoiceCaptureState.Processing(
                                        mode = currentState.mode,
                                        transcript = currentState.transcript,
                                    )
                                }
                            }
                            is VoiceCaptureState.Processing -> if (event.cancelled && actionsVoiceAwaitingFinal) {
                                actionsVoiceAwaitingFinal = false
                                _voiceCaptureState.value = VoiceCaptureState.Idle
                            }
                            else -> if (event.cancelled) _voiceCaptureState.value = VoiceCaptureState.Idle
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            // Volume key or media Stop (#1873) while a quick-action card is speaking (#1026).
            speechStopCoordinator.stopRequests.collect {
                // Also drop a pending command retry, whose job opens the mic once its prompt ends.
                cancelPendingVoiceSpeech()
                stopAllVoiceOutput(SpeechStopReason.USER)
                _voicePlaybackState.value = VoicePlaybackState.Idle
            }
        }
        viewModelScope.launch {
            voiceOutputController.events.collect { event ->
                when (event) {
                    // The memory-fallback notice is shown by the chat screen only (#2522).
                    VoiceOutputEvent.KokoroMemoryFallback -> Unit
                    is VoiceOutputEvent.SpeakingStarted -> {
                        // Recorded before the cancel check below: card speech must not be lost to it.
                        if (_speakingActionId.value != null) {
                            actionSpeechAudible = true
                            actionStaleStopPending = false
                        }
                        val slotQuestionStart = isSlotQuestionStart(event.text)
                        if (voiceSpeechCancelled) {
                            // Speech the user abandoned can still report a start; no SpeakingStopped
                            // follows it on Inflect, so accepting it would leave the card on Speaking.
                            Log.d(TAG, "ActionsViewModel: ignoring SpeakingStarted after cancelled speech")
                            // The cancel flag belongs to earlier speech: the slot question still playing
                            // must count, or its SpeakingStopped never re-arms the mic (#2082).
                            // The first start after a cancel spends the cancelled reply's identity, matching or not:
                            // a foreign start flushes it, so a stale identity cannot stop later speech (#2240).
                            val lateStart = !slotQuestionStart && isCancelledStart(event.text)
                            clearCancelledSpeech()
                            if (slotQuestionStart) {
                                onSlotPromptPlaybackStarted()
                            } else if (lateStart) {
                                // The cancelled reply's own speech reached the engine after the cancel: stop it (#2240).
                                Log.d(TAG, "ActionsViewModel: stopping the cancelled reply's late speech")
                                voiceOutputController.stop()
                            }
                            return@collect
                        }
                        pendingSpeechText?.let { if (isSpeechStartOf(event.text, it)) pendingSpeechText = null }
                        // Re-arm job only. A start whose text is the question counts as heard. A rephrased start counts
                        // only while the question's speech job runs: any other start belongs to a stale reply (#2078).
                        pendingVoiceSlotReplyRestartJob?.cancel()
                        pendingVoiceSlotReplyRestartJob = null
                        if (_speakingActionId.value == null) {
                            _voicePlaybackState.value = VoicePlaybackState.Speaking(event.text)
                        }
                        if (slotQuestionStart) {
                            onSlotPromptPlaybackStarted()
                        }
                    }
                    // Refused focus: the stop that follows has no start, and the slot mic only auto-starts after an audible
                    // start, so the mic stays closed without further state (#2372, #2078).
                    VoiceOutputEvent.SpeakingRefused -> Unit
                    VoiceOutputEvent.SpeakingStopped -> {
                        endAnswerSpeechHold()
                        _voicePlaybackState.value = VoicePlaybackState.Idle
                        // Card speech shows only the card's icon, not the banner (#1026 review S4).
                        // While a stale stop from the previous card may still arrive, only an audible start clears the card.
                        if (
                            _speakingActionId.value != null &&
                            (actionSpeechAudible || (!actionStaleStopPending && speakActionJob?.isActive != true))
                        ) {
                            clearActionSpeechState()
                        }
                        if (
                            shouldAutoStartVoiceSlotReply &&
                            awaitingVoiceReply() &&
                            _voiceCaptureState.value == VoiceCaptureState.Idle &&
                            _slotPromptPlaybackStarted.value
                        ) {
                            cancelPendingVoiceSlotReplyRestart()
                            setSlotReplyAutoRearmArmed(false, "voiceOutputSpeakingStopped")
                            clearExpectedSlotPromptSpeech()
                            scheduleSlotReplyRearm()
                        } else if (
                            shouldAutoStartVoiceSlotReply &&
                            awaitingVoiceReply() &&
                            _voiceCaptureState.value == VoiceCaptureState.Idle
                        ) {
                            Log.d(TAG, "ActionsViewModel: ignoring stale SpeakingStopped before slot prompt playback starts")
                        }
                    }
                }
            }
        }
    }

    // ── Public API ──────────────────────────────────────────────────────────

    fun startVoiceCommand() {
        // #790: Reset command retry budget on fresh user-initiated press.
        commandVoiceRetryCount = 0
        startVoiceCapture(VoiceCaptureMode.Command, userInitiated = true)
    }

    fun startVoiceSlotReply() {
        openSlotReplyMic(userInitiated = true)
    }

    /**
     * Slot sheet safety net (#1918): opens the slot-reply mic only while the re-arm is still live and
     * the screen is not background-paused. The sheet's composed armed flag stops updating once the
     * screen stops, so the live state is checked here rather than in the composable.
     */
    fun startAutoVoiceSlotReply() {
        if (!shouldAutoStartVoiceSlotReply) {
            Log.d(TAG, "ActionsViewModel: slot voice fallback skipped, auto re-arm disarmed")
            return
        }
        openSlotReplyMic(userInitiated = false)
    }

    private fun openSlotReplyMic(userInitiated: Boolean) {
        if (_pendingSlot.value == null && pendingPlaceQuestion == null) return
        if (!userInitiated && backgroundPaused) {
            Log.d(TAG, "ActionsViewModel: automatic slot-reply mic skipped, screen background-paused")
            return
        }
        Log.d(TAG, "ActionsViewModel: startVoiceSlotReply pendingSlot=true userInitiated=$userInitiated")
        setSlotReplyAutoRearmArmed(false, "startVoiceSlotReply")
        clearExpectedSlotPromptSpeech()
        startVoiceCapture(VoiceCaptureMode.SlotReply, userInitiated = userInitiated)
    }

    private fun clearActionsVoiceCapture(discard: Boolean) {
        actionsVoiceAttemptId++
        cancelCaptureDeadline()
        actionsVoiceStartJob?.cancel()
        actionsVoiceStartJob = null
        val sessionId = actionsVoiceSessionId
        unbindActionsVoiceSession()
        actionsVoiceAwaitingFinal = false
        if (sessionId != null) {
            if (discard) voiceInputController.cancelListening(sessionId)
            else voiceInputController.stopListening(sessionId)
        }
        _voiceCaptureState.value = VoiceCaptureState.Idle
    }

    fun stopVoiceCapture() {
        clearActionsVoiceCapture(discard = false)
    }

    /** Shows this screen's capture notes (#1853 asr4all hand-off, #1866) until unbound. */
    private fun bindActionsVoiceSession(
        captureSessionId: Long,
        mode: VoiceCaptureMode,
        attemptId: Long,
    ) {
        if (attemptId != actionsVoiceAttemptId || _voiceCaptureState.value != VoiceCaptureState.Preparing(mode)) return
        actionsVoiceNoticeJob?.cancel()
        actionsVoiceSessionId = captureSessionId
        actionsVoiceAwaitingFinal = false
        actionsVoiceNoticeJob = viewModelScope.launch {
            voiceInputController.noticesFor(captureSessionId).collect {
                if (attemptId == actionsVoiceAttemptId && actionsVoiceSessionId == captureSessionId) {
                    _error.value = it
                    // A hand-off to the offline model starts a new capture: its 40 s limit runs from the hand-off.
                    if (it == ASR4ALL_START_NOTICE || it == ASR4ALL_STALL_NOTICE) armCaptureDeadline(captureSessionId)
                }
            }
        }
    }

    private fun unbindActionsVoiceSession() {
        actionsVoiceNoticeJob?.cancel()
        actionsVoiceNoticeJob = null
        actionsVoiceSessionId = null
    }

    private fun finishCancelledVoiceStart(
        mode: VoiceCaptureMode,
        attemptId: Long,
        captureSessionId: Long?,
    ) {
        if (attemptId != actionsVoiceAttemptId) return
        if (captureSessionId != null && actionsVoiceSessionId != captureSessionId) return
        val state = _voiceCaptureState.value
        if (state != VoiceCaptureState.Preparing(mode) &&
            !(state is VoiceCaptureState.Processing && state.mode == mode && actionsVoiceAwaitingFinal)
        ) return
        actionsVoiceStartJob = null
        unbindActionsVoiceSession()
        actionsVoiceAwaitingFinal = false
        _voiceCaptureState.value = VoiceCaptureState.Idle
    }

    fun stopVoiceOutput(reason: String = "manual") {
        Log.d(TAG, "ActionsViewModel: stopVoiceOutput reason=$reason")
        setSlotReplyAutoRearmArmed(false, "stopVoiceOutput:$reason")
        clearExpectedSlotPromptSpeech()
        cancelPendingVoiceSlotReplyRestart()
        cancelPendingVoiceSpeech()
        stopAllVoiceOutput(SpeechStopReason.USER)
        _voicePlaybackState.value = VoicePlaybackState.Idle
    }

    // ── Quick-action card speaker (#1026) ───────────────────────────────────

    /**
     * Reads a card's reply aloud, or stops it when that card is already speaking. Mirrors chat's
     * per-message speaker (#785) and reuses sentence-chunked playback (#1842). Only one card plays
     * at a time; tapping another card stops the previous one.
     */
    fun toggleSpeakAction(actionId: String, text: String) {
        val previouslySpeaking = _speakingActionId.value
        val wasSpeakingThisCard = previouslySpeaking == actionId
        cancelPendingVoiceSpeech()
        stopAllVoiceOutput(SpeechStopReason.USER)
        _voicePlaybackState.value = VoicePlaybackState.Idle
        setSlotReplyAutoRearmArmed(false, "speakAction")
        if (wasSpeakingThisCard) return
        // The card is a new reply: its SpeakingStarted must count, as in speakForVoice (#1026).
        voiceSpeechCancelled = false
        clearCancelledSpeech()
        // The previous card's stop may still report SpeakingStopped after this card starts.
        actionStaleStopPending = previouslySpeaking != null
        _speakingActionId.value = actionId
        speakActionJob = viewModelScope.launch {
            val maxSentences = voiceOutputPreferences.maxSpokenSentences.first()
            val spoken = helpReplySpeech(text) ?: truncateForSpeech(normalizeChatTextForSpeech(text), maxSentences)
            if (spoken.isBlank()) {
                clearActionSpeechState()
                return@launch
            }
            pendingSpeechText = spoken
            val result = try {
                speakInSentenceChunks(voiceOutputController, spoken)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "ActionsViewModel: card speech failed to start", e)
                VoiceOutputResult.Unavailable("Voice playback failed to start.")
            }
            if (result is VoiceOutputResult.Unavailable && _speakingActionId.value == actionId) {
                _error.value = result.message
                clearActionSpeechState()
            }
        }
    }

    /** Stops playback if [actionId] is the card speaking, e.g. when it leaves the screen or is deleted. */
    fun releaseActionSpeech(actionId: String) {
        if (_speakingActionId.value == actionId) stopAllVoiceOutput()
    }

    /** Resets card speech state and cancels its job; does not touch audio. */
    private fun stopActionSpeech() {
        val wasActive = _speakingActionId.value != null || speakActionJob != null
        speakActionJob?.cancel()
        clearActionSpeechState()
        if (wasActive) _voicePlaybackState.value = VoicePlaybackState.Idle
    }

    /**
     * Stops every Actions voice output path, including a playing quick-action card (#1026). [reason] is
     * logged on the reply's `speak_end` (#1942); null when the stop has no user-visible cause.
     */
    private fun stopAllVoiceOutput(reason: SpeechStopReason? = null) {
        stopActionSpeech()
        if (reason != null) voiceOutputController.stopFor(reason) else voiceOutputController.stop()
        endAnswerSpeechHold()
    }

    /** Ends the voice local answer's hold, if one is held (#2000). */
    private fun endAnswerSpeechHold() {
        val seq = answerSpeechHoldSeq
        if (seq == InferenceGenerationService.NO_HANDOFF) return
        answerSpeechHoldSeq = InferenceGenerationService.NO_HANDOFF
        InferenceGenerationService.endVoiceHandoff(seq)
    }

    /** Takes the voice local answer's hold until its speech stops or fails (#2000). */
    private fun holdAnswerSpeech(seq: Int) {
        endAnswerSpeechHold()
        answerSpeechHoldSeq = seq
    }

    private fun clearActionSpeechState() {
        speakActionJob = null
        actionSpeechAudible = false
        actionStaleStopPending = false
        _speakingActionId.value = null
    }

    /**
     * Actions screen ON_STOP (#1918): screen off ([screenOff] = true) or Home/navigation. Sets the
     * background-paused state so no automatic path can open the mic until [onScreenResumed], then
     * pauses transient voice UI; screen off keeps speech playing.
     */
    fun onScreenStopped(screenOff: Boolean) {
        backgroundPaused = true
        val handoffNavigation = handoffSpeechSurvivesNavigation
        handoffSpeechSurvivesNavigation = false
        pauseTransientVoiceUi(
            reason = "lifecycleOnStop",
            keepSpeech = screenOff || handoffNavigation,
            stopReason = SpeechStopReason.BACKGROUND,
        )
    }

    /** Actions screen ON_RESUME: automatic mic paths (retry, re-arm, safety net) may run again. */
    fun onScreenResumed() {
        if (backgroundPaused) Log.d(TAG, "ActionsViewModel: screen resumed, background pause cleared")
        backgroundPaused = false
        handoffSpeechSurvivesNavigation = false
        // An engine can stop without reporting it (#2290): an idle screen must not keep showing Speaking.
        if (chunkedVoiceSpeechJob == null && _speakingActionId.value == null) _voicePlaybackState.value = VoicePlaybackState.Idle
    }

    /** Navigation to chat for a quick-action hand-off. A voice hand-off keeps its acknowledgement speaking (#2290). */
    fun onNavigatingToChat(event: UiEvent.NavigateToChat) {
        pauseTransientVoiceUi(reason = "navigateToChat", keepSpeech = event.speakResponse)
    }

    /**
     * Pauses transient voice UI when the Actions screen stops.
     *
     * [keepSpeech] = true (screen turned off, #1918): stops the mic and the slot-reply re-arm for
     * privacy, but leaves spoken output running so the reply finishes in the background. It also
     * skips cancelPendingVoiceSpeech(), so a pending command retry still speaks its prompt; its
     * mic start is blocked by [backgroundPaused]. A slot question still playing has its re-arm
     * disarmed too (#2082): when it finishes, the mic does not reopen while backgrounded, and the
     * next slot question after [onScreenResumed] arms as usual.
     * [keepSpeech] = false (e.g. Home/navigation): stops listening and all speech, resets to idle.
     */
    fun pauseTransientVoiceUi(
        reason: String = "unspecified",
        keepSpeech: Boolean = false,
        stopReason: SpeechStopReason? = null,
    ) {
        Log.d(
            TAG,
            "ActionsViewModel: pauseTransientVoiceUi reason=$reason keepSpeech=$keepSpeech " +
                "pendingSlot=${_pendingSlot.value != null} " +
                "voiceCaptureState=${_voiceCaptureState.value} voicePlaybackState=${_voicePlaybackState.value}",
        )
        setSlotReplyAutoRearmArmed(false, "pauseTransientVoiceUi:$reason")
        cancelPendingVoiceSlotReplyRestart()
        clearActionsVoiceCapture(discard = true)
        if (keepSpeech) return
        clearExpectedSlotPromptSpeech()
        cancelPendingVoiceSpeech()
        stopActionSpeech()
        stopAllVoiceOutput(stopReason)
        _voicePlaybackState.value = VoicePlaybackState.Idle
    }


    fun onPhonePermissionGranted() {
        awaitingPhoneSettingsReturn = false
        denialClassifier.clear(Manifest.permission.CALL_PHONE)
        handsFreeCallingRequestState = null
        val pending = pendingPhonePermissionAction ?: return
        pendingPhonePermissionAction = null
        _handsFreeCallingState.value = null
        viewModelScope.launch {
            _uiState.value = UiState.Executing
            try {
                setSlotReplyAutoRearmArmed(false, "onPhonePermissionGranted")
                clearExpectedSlotPromptSpeech()
                stopAllVoiceOutput(SpeechStopReason.NEW_REPLY)
                val result = executeIntent(
                    query = pending.query,
                    intentName = pending.intentName,
                    params = pending.params,
                    inputMode = pending.inputMode,
                )
                if (openSlotQuestionIfAsked(result, pending.query, pending.inputMode) != null) return@launch
                quickActionDao.insert(result.entity)
                speakForVoice(
                    pending.inputMode,
                    result.entity.resultText,
                    spokenOverride = result.spokenSummary,
                    userValues = pending.params.values,
                )
            } catch (e: Exception) {
                Log.e(TAG, "ActionsViewModel: onPhonePermissionGranted failed — ${e.message}", e)
                _error.value = UnknownIntentReplies.GENERIC_REPLY
            } finally {
                _voiceCaptureState.value = VoiceCaptureState.Idle
                _uiState.value = UiState.Idle
            }
        }
    }

    fun onPhonePermissionDenied(shouldShowRationale: Boolean = false) {
        // Reconstruct state from requestState snapshot (set by onHandsFreeCallingRequestPermission)
        // or from pending action. requestState survives dismissHandsFreeCallingDialog so the
        // callback can transition the dialog to repair/retry even after a true cancel.
        val currentState = _handsFreeCallingState.value
            ?: handsFreeCallingRequestState?.let { req ->
                HandsFreeCallingState(
                    phoneNumber = req.phoneNumber ?: "",
                    contact = req.contact ?: "",
                    isPermanentlyDenied = false,
                )
            }
            ?: run {
                pendingPhonePermissionAction = null
                handsFreeCallingRequestState = null
                return
            }
        handsFreeCallingRequestState = null
        val outcome = denialClassifier.classify(
            Manifest.permission.CALL_PHONE,
            shouldShowRationale,
        )
        when (outcome) {
            DenialOutcome.RepairOnlyDenied -> {
                _handsFreeCallingState.value = currentState.copy(isPermanentlyDenied = true)
                // pendingPhonePermissionAction kept alive for repair navigation
            }
            DenialOutcome.RetryableDenied -> {
                _handsFreeCallingState.value = currentState
                // pendingPhonePermissionAction kept alive for retry
            }
        }
    }


    /** Launch ACTION_DIAL for the dialer fallback (no CALL_PHONE required). */
    fun onHandsFreeCallingDialerFallback() {
        awaitingPhoneSettingsReturn = false
        val state = _handsFreeCallingState.value ?: return
        _handsFreeCallingState.value = null
        pendingPhonePermissionAction = null
        denialClassifier.clear(Manifest.permission.CALL_PHONE)
        val phoneNumber = state.phoneNumber
        if (phoneNumber.isNotBlank()) {
            viewModelScope.launch {
                _events.emit(UiEvent.LaunchDialer(phoneNumber, state.contact))
                val entity = QuickActionEntity(
                    userQuery = "call ${state.contact}",
                    skillName = "make_call",
                    resultText = "Opened the dialer for ${state.contact}. Tap call to continue.",
                    isSuccess = true,
                )
                quickActionDao.insert(entity)
            }
        }
    }

    /** Request CALL_PHONE permission (emits event to screen launcher).
     *  Snapshots pendingPhonePermissionAction so onPhonePermissionDenied can
     *  reconstruct dialog state after dismissHandsFreeCallingDialog clears it
     *  (true cancel for Not now / outside tap). Non-null requestState survives
     *  dismiss so the callback can still transition the dialog to repair or retry. */
    fun onHandsFreeCallingRequestPermission() {
        handsFreeCallingRequestState = pendingPhonePermissionAction
        viewModelScope.launch {
            _events.emit(UiEvent.RequestPhonePermission)
        }
    }
    /** Navigate to App Permissions for manual repair. */
    fun onHandsFreeCallingOpenAppPermissions() {
        awaitingPhoneSettingsReturn = true
        _handsFreeCallingState.value = null
        _error.value = null
        viewModelScope.launch {
            _events.emit(UiEvent.RepairPhonePermission)
        }
    }

    /** Dismiss the hands-free calling dialog without any action.
     *  TRUE CANCEL: clears visible state, pending action, and request snapshot
     *  so no stale callback can reconstruct or retry. */
    fun dismissHandsFreeCallingDialog() {
        awaitingPhoneSettingsReturn = false
        _handsFreeCallingState.value = null
        pendingPhonePermissionAction = null
        handsFreeCallingRequestState = null
        denialClassifier.clear(Manifest.permission.CALL_PHONE)
        _error.value = null
    }

    // ── Weather Location ────────────────────────────────────────────────────────

    /** Request ACCESS_COARSE_LOCATION permission for weather. */
    fun onWeatherLocationRequestPermission() {
        viewModelScope.launch {
            _events.emit(UiEvent.RequestWeatherLocationPermission)
        }
    }
    /** User chooses to type a place instead of using location. Shows guidance prompt. */
    /** User chooses to type a place name or say a place name instead of using location. */
    fun onWeatherLocationTypePlace() {
        awaitingLocationSettingsReturn = false
        val pending = pendingWeatherLocationAction
        _weatherLocationState.value = null
        pendingWeatherLocationAction = null
        denialClassifier.clear(Manifest.permission.ACCESS_COARSE_LOCATION)
        val isVoice = pending?.inputMode == InputMode.Voice
        _error.value = if (isVoice) {
            "Say or type a place name, like \"weather in Tokyo\"."
        } else {
            "Type a place name in the quick command bar, like \"weather in Tokyo\"."
        }
    }


    /** User chooses to use their saved profile/home location — not yet available. */
    /** User chooses to use their saved profile/home location — not yet available. */
    fun onWeatherLocationUseSavedLocation() {
        awaitingLocationSettingsReturn = false
        val pending = pendingWeatherLocationAction
        _weatherLocationState.value = null
        pendingWeatherLocationAction = null
        denialClassifier.clear(Manifest.permission.ACCESS_COARSE_LOCATION)
        val isVoice = pending?.inputMode == InputMode.Voice
        _error.value = if (isVoice) {
            "No saved location found. Say or type a place name, like \"weather in Tokyo\"."
        } else {
            "No saved location found. Type a place name in the quick command bar."
        }
    }


    /** Dismiss the weather location dialog without any action. */
    fun dismissWeatherLocationDialog() {
        awaitingLocationSettingsReturn = false
        _weatherLocationState.value = null
        pendingWeatherLocationAction = null
        denialClassifier.clear(Manifest.permission.ACCESS_COARSE_LOCATION)
        _error.value = null
    }
    /** Called when the user grants ACCESS_COARSE_LOCATION. Retries the original weather action. */
    fun onWeatherLocationPermissionGranted() {
        awaitingLocationSettingsReturn = false
        denialClassifier.clear(Manifest.permission.ACCESS_COARSE_LOCATION)
        val pending = pendingWeatherLocationAction ?: return
        pendingWeatherLocationAction = null
        _weatherLocationState.value = null
        viewModelScope.launch {
            _uiState.value = UiState.Executing
            try {
                setSlotReplyAutoRearmArmed(false, "onWeatherLocationPermissionGranted")
                clearExpectedSlotPromptSpeech()
                stopAllVoiceOutput(SpeechStopReason.NEW_REPLY)
                val result = executeIntent(
                    query = pending.query,
                    intentName = pending.intentName,
                    params = pending.params,
                    inputMode = pending.inputMode,
                )
                if (openSlotQuestionIfAsked(result, pending.query, pending.inputMode) != null) return@launch
                quickActionDao.insert(result.entity)
                speakForVoice(
                    pending.inputMode,
                    result.entity.resultText,
                    spokenOverride = result.spokenSummary,
                    userValues = pending.params.values,
                )
            } catch (e: Exception) {
                Log.e(TAG, "ActionsViewModel: onWeatherLocationPermissionGranted failed — ${e.message}", e)
                _error.value = UnknownIntentReplies.GENERIC_REPLY
            } finally {
                _voiceCaptureState.value = VoiceCaptureState.Idle
                _uiState.value = UiState.Idle
            }
        }
    }

    /** Called when the user denies ACCESS_COARSE_LOCATION. */
    fun onWeatherLocationPermissionDenied(shouldShowRationale: Boolean = false) {
        val currentState = _weatherLocationState.value ?: return
        val outcome = denialClassifier.classify(
            Manifest.permission.ACCESS_COARSE_LOCATION,
            shouldShowRationale,
        )
        when (outcome) {
            DenialOutcome.RepairOnlyDenied -> {
                _weatherLocationState.value = currentState.copy(isPermanentlyDenied = true)
            }
            DenialOutcome.RetryableDenied -> {
                _weatherLocationState.value = currentState
            }
        }
    }


    /** Navigate to App Permissions for manual repair. */
    fun onWeatherLocationOpenAppPermissions() {
        awaitingLocationSettingsReturn = true
        _weatherLocationState.value = null
        _error.value = null
        viewModelScope.launch {
            _events.emit(UiEvent.RepairLocationPermission)
        }
    }

    // ── Contact Permission ──────────────────────────────────────────────────────

    /** Request READ_CONTACTS permission. */
    fun onContactRequestPermission() {
        viewModelScope.launch {
            _events.emit(UiEvent.RequestReadContactsPermission)
        }
    }

    /** User chooses to enter phone number or email manually. Shows guidance prompt. */
    /** User chooses to enter phone number or email manually. Shows guidance prompt. */
    fun onContactEnterManually() {
        awaitingContactsSettingsReturn = false
        val pending = pendingContactPermissionAction
        pendingContactPermissionAction = null
        denialClassifier.clear(Manifest.permission.READ_CONTACTS)
        _contactPermissionState.value = null
        val origin = pending?.inputMode
        val isVoice = origin == InputMode.Voice
        _error.value = when (pending?.intentName) {
            "make_call", "send_sms" -> if (isVoice) {
                "Say or type the phone number you want to use."
            } else {
                "Type a phone number in the quick command bar."
            }
            "send_email" -> if (isVoice) {
                "Say or type the email address you want to use."
            } else {
                "Type an email address in the quick command bar."
            }
            else -> if (isVoice) {
                "Say or type the contact details you want to use."
            } else {
                "Enter the contact details in the quick command bar."
            }
        }
    }


    /** Dismiss the contact permission dialog without any action. */
    fun dismissContactPermissionDialog() {
        awaitingContactsSettingsReturn = false
        _contactPermissionState.value = null
        pendingContactPermissionAction = null
        denialClassifier.clear(Manifest.permission.READ_CONTACTS)
        _error.value = null
    }

    /** Called when the user grants READ_CONTACTS. Retries the original action. */
    fun onContactPermissionGranted() {
        awaitingContactsSettingsReturn = false
        denialClassifier.clear(Manifest.permission.READ_CONTACTS)
        val pending = pendingContactPermissionAction ?: return
        pendingContactPermissionAction = null
        _contactPermissionState.value = null
        viewModelScope.launch {
            _uiState.value = UiState.Executing
            try {
                setSlotReplyAutoRearmArmed(false, "onContactPermissionGranted")
                clearExpectedSlotPromptSpeech()
                stopAllVoiceOutput(SpeechStopReason.NEW_REPLY)
                val result = executeIntent(
                    query = pending.query,
                    intentName = pending.intentName,
                    params = pending.params,
                    inputMode = pending.inputMode,
                )
                if (openSlotQuestionIfAsked(result, pending.query, pending.inputMode) != null) return@launch
                quickActionDao.insert(result.entity)
                speakForVoice(
                    pending.inputMode,
                    result.entity.resultText,
                    spokenOverride = result.spokenSummary,
                    userValues = pending.params.values,
                )
            } catch (e: Exception) {
                Log.e(TAG, "ActionsViewModel: onContactPermissionGranted failed — ${e.message}", e)
                _error.value = UnknownIntentReplies.GENERIC_REPLY
            } finally {
                _voiceCaptureState.value = VoiceCaptureState.Idle
                _uiState.value = UiState.Idle
            }
        }
    }

    /** Called when the user denies READ_CONTACTS. */
    fun onContactPermissionDenied(shouldShowRationale: Boolean = false) {
        val currentState = _contactPermissionState.value ?: return
        val outcome = denialClassifier.classify(
            Manifest.permission.READ_CONTACTS,
            shouldShowRationale,
        )
        when (outcome) {
            DenialOutcome.RepairOnlyDenied -> {
                _contactPermissionState.value = currentState.copy(isPermanentlyDenied = true)
                // pendingContactPermissionAction kept alive for repair navigation
            }
            DenialOutcome.RetryableDenied -> {
                _contactPermissionState.value = currentState
                // pendingContactPermissionAction kept alive for retry
            }
        }
    }


    /** Navigate to App Permissions for manual repair. */
    fun onContactOpenAppPermissions() {
        awaitingContactsSettingsReturn = true
        _contactPermissionState.value = null
        _error.value = null
        viewModelScope.launch {
            _events.emit(UiEvent.RepairContactsPermission)
        }
    }

    // ── Calendar Permission ─────────────────────────────────────────────────────

    /** Request READ_CALENDAR permission. */
    fun onCalendarRequestPermission() {
        viewModelScope.launch {
            _events.emit(UiEvent.RequestReadCalendarPermission)
        }
    }

    /** User chooses to add important dates manually. Shows guidance prompt. */
    fun onCalendarAddManually() {
        awaitingCalendarSettingsReturn = false
        pendingCalendarLookupAction = null
        denialClassifier.clear(Manifest.permission.READ_CALENDAR)
        _calendarPermissionState.value = null
        _error.value = "Add important dates in Settings → Important Dates."
    }

    /** Dismiss the calendar permission dialog without any action. */
    fun dismissCalendarPermissionDialog() {
        awaitingCalendarSettingsReturn = false
        _calendarPermissionState.value = null
        pendingCalendarLookupAction = null
        denialClassifier.clear(Manifest.permission.READ_CALENDAR)
        _error.value = null
    }

    /** Called when the user grants READ_CALENDAR. Retries the original date lookup. */
    fun onCalendarPermissionGranted() {
        awaitingCalendarSettingsReturn = false
        denialClassifier.clear(Manifest.permission.READ_CALENDAR)
        val pending = pendingCalendarLookupAction ?: return
        pendingCalendarLookupAction = null
        _calendarPermissionState.value = null
        viewModelScope.launch {
            _uiState.value = UiState.Executing
            try {
                setSlotReplyAutoRearmArmed(false, "onCalendarPermissionGranted")
                clearExpectedSlotPromptSpeech()
                stopAllVoiceOutput(SpeechStopReason.NEW_REPLY)
                val result = executeIntent(
                    query = pending.query,
                    intentName = pending.intentName,
                    params = pending.params,
                    inputMode = pending.inputMode,
                )
                if (openSlotQuestionIfAsked(result, pending.query, pending.inputMode) != null) return@launch
                quickActionDao.insert(result.entity)
                speakForVoice(
                    pending.inputMode,
                    result.entity.resultText,
                    spokenOverride = result.spokenSummary,
                    userValues = pending.params.values,
                )
            } catch (e: Exception) {
                Log.e(TAG, "ActionsViewModel: onCalendarPermissionGranted failed — ${e.message}", e)
                _error.value = UnknownIntentReplies.GENERIC_REPLY
            } finally {
                _voiceCaptureState.value = VoiceCaptureState.Idle
                _uiState.value = UiState.Idle
            }
        }
    }

    /** Called when the user denies READ_CALENDAR. */
    fun onCalendarPermissionDenied(shouldShowRationale: Boolean = false) {
        val currentState = _calendarPermissionState.value ?: return
        val outcome = denialClassifier.classify(
            Manifest.permission.READ_CALENDAR,
            shouldShowRationale,
        )
        when (outcome) {
            DenialOutcome.RepairOnlyDenied -> {
                _calendarPermissionState.value = currentState.copy(isPermanentlyDenied = true)
                // pendingCalendarLookupAction kept alive for repair navigation
            }
            DenialOutcome.RetryableDenied -> {
                _calendarPermissionState.value = currentState
                // pendingCalendarLookupAction kept alive for retry
            }
        }
    }


    /** Navigate to App Permissions for manual repair. */
    fun onCalendarOpenAppPermissions() {
        awaitingCalendarSettingsReturn = true
        _calendarPermissionState.value = null
        _error.value = null
        viewModelScope.launch {
            _events.emit(UiEvent.RepairCalendarPermission)
        }
    }

    // ── Microphone permission ──────────────────────────────────────────────────

    /** Request RECORD_AUDIO permission. */
    fun onMicrophoneRequestPermission() {
        viewModelScope.launch {
            _events.emit(UiEvent.RequestMicrophonePermission)
        }
    }

    /** User chooses to keep typing instead of using voice. */
    /** User chooses to type or speak their request instead of using continuous voice. */
    fun onMicrophoneKeepTyping() {
        awaitingMicrophoneSettingsReturn = false
        val pending = pendingMicrophoneAction
        _microphoneState.value = null
        pendingMicrophoneAction = null
        denialClassifier.clear(Manifest.permission.RECORD_AUDIO)
        val isVoice = pending?.inputMode == InputMode.Voice
        _error.value = if (isVoice) {
            "Say or type your request."
        } else {
            "Type your request in the quick command bar."
        }
    }


    /** Called from the screen when the user taps the voice button but RECORD_AUDIO is not granted.
     *  Stores the requested [mode] as a pending action and shows the microphone permission dialog. */
    fun onVoiceCaptureRequiresPermission(mode: VoiceCaptureMode) {
        pendingMicrophoneAction = PendingMicrophoneAction(mode = mode)
        _microphoneState.value = MicrophoneState()
    }

    /** Dismiss the microphone dialog without any action. */
    fun dismissMicrophoneDialog() {
        awaitingMicrophoneSettingsReturn = false
        _microphoneState.value = null
        pendingMicrophoneAction = null
        denialClassifier.clear(Manifest.permission.RECORD_AUDIO)
        _error.value = null
    }

    /** Called when the user grants RECORD_AUDIO. Resumes the original voice mode. */
    fun onMicrophonePermissionGranted() {
        awaitingMicrophoneSettingsReturn = false
        denialClassifier.clear(Manifest.permission.RECORD_AUDIO)
        val pending = pendingMicrophoneAction ?: return
        pendingMicrophoneAction = null
        _microphoneState.value = null
        when (pending.mode) {
            VoiceCaptureMode.Command -> startVoiceCommand()
            VoiceCaptureMode.SlotReply -> startVoiceSlotReply()
            VoiceCaptureMode.AlertCommand -> Unit
            // Actions never starts Dictation: the chat composer owns that mode.
            VoiceCaptureMode.Dictation -> Unit
        }
    }

    /** Called when the user denies RECORD_AUDIO. */
    fun onMicrophonePermissionDenied(shouldShowRationale: Boolean = false) {
        val currentState = _microphoneState.value
        val outcome = if (currentState != null) {
            denialClassifier.classify(
                Manifest.permission.RECORD_AUDIO,
                shouldShowRationale,
            )
        } else {
            null
        }
        when (outcome) {
            DenialOutcome.RepairOnlyDenied -> {
                _microphoneState.value = currentState?.copy(isPermanentlyDenied = true)
                    ?: MicrophoneState(isPermanentlyDenied = true)
                // Keep pending action alive for repair navigation
            }
            else -> {
                _microphoneState.value = currentState ?: MicrophoneState()
                // Keep pending action alive for retry
            }
        }
    }


    /** Open system settings for microphone permission repair. */
    fun onMicrophoneOpenAppPermissions() {
        awaitingMicrophoneSettingsReturn = true
        _microphoneState.value = null
        _error.value = null
        viewModelScope.launch {
            _events.emit(UiEvent.RepairMicrophonePermission)
        }
    }

    fun onPhoneRepairResumeCheck(hasPermission: Boolean) {
        val pending = pendingPhonePermissionAction ?: return
        if (!awaitingPhoneSettingsReturn) return
        awaitingPhoneSettingsReturn = false
        if (hasPermission) {
        denialClassifier.clear(Manifest.permission.CALL_PHONE)
            onPhonePermissionGranted()
        } else {
            _handsFreeCallingState.value = HandsFreeCallingState(
                phoneNumber = pending.phoneNumber ?: "",
                contact = pending.contact ?: "",
                isPermanentlyDenied = true,
            )
        }
    }

    fun onLocationRepairResumeCheck(hasPermission: Boolean) {
        pendingWeatherLocationAction ?: return
        if (!awaitingLocationSettingsReturn) return
        awaitingLocationSettingsReturn = false
        if (hasPermission) {
        denialClassifier.clear(Manifest.permission.ACCESS_COARSE_LOCATION)
            onWeatherLocationPermissionGranted()
        } else {
            _weatherLocationState.value = WeatherLocationState(
                isPermanentlyDenied = true,
                hasSavedLocation = _weatherLocationState.value?.hasSavedLocation ?: false,
            )
        }
    }

    fun onContactsRepairResumeCheck(hasPermission: Boolean) {
        val pending = pendingContactPermissionAction ?: return
        if (!awaitingContactsSettingsReturn) return
        awaitingContactsSettingsReturn = false
        if (hasPermission) {
        denialClassifier.clear(Manifest.permission.READ_CONTACTS)
            onContactPermissionGranted()
        } else {
            _contactPermissionState.value = ContactPermissionState(
                actionName = pending.contact,
                isPermanentlyDenied = true,
            )
        }
    }

    fun onCalendarRepairResumeCheck(hasPermission: Boolean) {
        pendingCalendarLookupAction ?: return
        if (!awaitingCalendarSettingsReturn) return
        awaitingCalendarSettingsReturn = false
        if (hasPermission) {
        denialClassifier.clear(Manifest.permission.READ_CALENDAR)
            onCalendarPermissionGranted()
        } else {
            _calendarPermissionState.value = CalendarPermissionState(isPermanentlyDenied = true)
        }
    }

    fun onMicrophoneRepairResumeCheck(hasPermission: Boolean) {
        pendingMicrophoneAction ?: return
        if (!awaitingMicrophoneSettingsReturn) return
        awaitingMicrophoneSettingsReturn = false
        if (hasPermission) {
        denialClassifier.clear(Manifest.permission.RECORD_AUDIO)
            onMicrophonePermissionGranted()
        } else {
            _microphoneState.value = MicrophoneState(isPermanentlyDenied = true)
        }
    }

    // ── DND special-access ─────────────────────────────────────────────────────

    /** Open Android DND access settings for the user to grant notification policy access. */
    fun onDndOpenSettings() {
        awaitingDndSettingsReturn = true
        _dndState.value = null
        viewModelScope.launch {
            _events.emit(UiEvent.OpenDndSettings)
        }
    }

    /** Dismiss the DND special-access surface without any action. */
    fun dismissDndDialog() {
        awaitingDndSettingsReturn = false
        _dndState.value = null
        pendingDndAction = null
        _error.value = null
    }
    /**
     * Called when the app resumes after the user returns from DND access settings.
     * Re-checks access and either retries the original DND action or shows a blocked result.
     *
     * Returns early when [awaitingDndSettingsReturn] is false, meaning the user has not
     * yet tapped "Open DND access settings" — prevents lifecycle ON_RESUME from skipping
     * the initial rationale dialog.
     *
     * [pendingDndAction] is consumed only in the grant path (retry succeeded or failed).
     * In the blocked path, [pendingDndAction] is kept alive so the user can open settings
     * again from the blocked/repair dialog and retry on a subsequent grant.
     */
    fun onDndResumeCheck(hasAccess: Boolean) {
        val pending = pendingDndAction ?: return
        if (!awaitingDndSettingsReturn) return
        awaitingDndSettingsReturn = false
        if (hasAccess) {
            // Clear pending before retry — will be re-set if retry returns CapabilityRequired.
            pendingDndAction = null
            viewModelScope.launch {
                _uiState.value = UiState.Executing
                try {
                    setSlotReplyAutoRearmArmed(false, "onDndResumeCheck")
                    clearExpectedSlotPromptSpeech()
                    stopAllVoiceOutput(SpeechStopReason.NEW_REPLY)
                    val result = executeIntent(
                        query = pending.query,
                        intentName = pending.intentName,
                        params = pending.params,
                        inputMode = pending.inputMode,
                    )
                    if (openSlotQuestionIfAsked(result, pending.query, pending.inputMode) != null) return@launch
                    quickActionDao.insert(result.entity)
                    speakForVoice(
                        pending.inputMode,
                        result.entity.resultText,
                        spokenOverride = result.spokenSummary,
                        userValues = pending.params.values,
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "ActionsViewModel: onDndResumeCheck failed — ${e.message}", e)
                    _error.value = UnknownIntentReplies.GENERIC_REPLY
                } finally {
                    _voiceCaptureState.value = VoiceCaptureState.Idle
                    _uiState.value = UiState.Idle
                }
            }
        } else {
            // Show blocked/repair state — access still not granted.
            // Keep pendingDndAction alive for future settings-round trips
            // so the original command can be retried when access is eventually granted.
            _dndState.value = DndState(
                intentName = pending.intentName,
                enabled = pending.enabled,
                isAccessBlocked = true,
            )
        }
    }

    // ── Write-settings special-access ──────────────────────────────────────────

    /** Open Android write-settings panel for the user to grant modify-system-settings access. */
    fun onWriteSettingsOpenSettings() {
        awaitingWriteSettingsReturn = true
        _writeSettingsState.value = null
        viewModelScope.launch {
            _events.emit(UiEvent.OpenWriteSettings)
        }
    }

    /** Dismiss the write-settings special-access surface without any action. */
    fun dismissWriteSettingsDialog() {
        awaitingWriteSettingsReturn = false
        _writeSettingsState.value = null
        pendingWriteSettingsAction = null
        _error.value = null
    }

    /** Dismiss the settings-action chooser without opening anything. */
    fun dismissSettingsActionDialog() {
        _settingsActionState.value = null
    }

    /** The user chose a recovery action: hand its in-app destination to the screen. */
    fun onSettingsActionSelected(link: SettingsDeepLink) {
        _settingsActionState.value = null
        viewModelScope.launch { _events.emit(UiEvent.OpenSettingsDeepLink(link)) }
    }

    /**
     * Called when the app resumes after the user returns from write-settings panel.
     * Re-checks access and either retries the original brightness action or shows a blocked result.
     *
     * Returns early when [awaitingWriteSettingsReturn] is false, meaning the user has not
     * yet tapped "Open settings access" — prevents lifecycle ON_RESUME from skipping
     * the initial rationale dialog.
     *
     * [pendingWriteSettingsAction] is consumed only in the grant path (retry succeeded or failed).
     * In the blocked path, [pendingWriteSettingsAction] is kept alive so the user can open settings
     * again from the blocked/repair dialog and retry on a subsequent grant.
     */
    fun onWriteSettingsResumeCheck(hasAccess: Boolean) {
        val pending = pendingWriteSettingsAction ?: return
        if (!awaitingWriteSettingsReturn) return
        awaitingWriteSettingsReturn = false
        if (hasAccess) {
            // Clear pending before retry — will be re-set if retry returns CapabilityRequired.
            pendingWriteSettingsAction = null
            viewModelScope.launch {
                _uiState.value = UiState.Executing
                try {
                    setSlotReplyAutoRearmArmed(false, "onWriteSettingsResumeCheck")
                    clearExpectedSlotPromptSpeech()
                    stopAllVoiceOutput(SpeechStopReason.NEW_REPLY)
                    val result = executeIntent(
                        query = pending.query,
                        intentName = pending.intentName,
                        params = pending.params,
                        inputMode = pending.inputMode,
                    )
                    if (openSlotQuestionIfAsked(result, pending.query, pending.inputMode) != null) return@launch
                    quickActionDao.insert(result.entity)
                    speakForVoice(
                        pending.inputMode,
                        result.entity.resultText,
                        spokenOverride = result.spokenSummary,
                        userValues = pending.params.values,
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "ActionsViewModel: onWriteSettingsResumeCheck failed — ${e.message}", e)
                    _error.value = UnknownIntentReplies.GENERIC_REPLY
                } finally {
                    _voiceCaptureState.value = VoiceCaptureState.Idle
                    _uiState.value = UiState.Idle
                }
            }
        } else {
            // Show blocked/repair state — access still not granted.
            // Keep pendingWriteSettingsAction alive for future settings-round trips
            // so the original command can be retried when access is eventually granted.
            _writeSettingsState.value = WriteSettingsState(
                intentName = pending.intentName,
                isAccessBlocked = true,
            )
        }
    }

    /**
     * Executes a quick-action command via the [QuickIntentRouter] Tier 2 fast intent layer.
     *
     * Routing is synchronous (<30 ms) — no model loading required. If the router matches
     * a known intent, the corresponding skill executes and the result is persisted to history.
     * If a required slot is missing, [pendingSlot] is primed and execution pauses until
     * [onSlotReply] is called. Unrecognised queries fall through to Chat.
     *
     * @param inputMode Carried into [PendingSlotState] for voice-readiness; no-op until #350.
     * @param holdSeq Voice quick action hold, released when the request ends unless a chat turn or a spoken local answer takes it over (#2000); [InferenceGenerationService.NO_HANDOFF] for none.
     */
    fun executeAction(
        query: String,
        inputMode: InputMode = InputMode.Text,
        holdSeq: Int = InferenceGenerationService.NO_HANDOFF,
    ) = executeActionInternal(query, inputMode, replayOfPlaceQuestion = false, passedHoldSeq = holdSeq)

    /** [replayOfPlaceQuestion] routes the text of a yes/no answer: no duplicate check, no second place question. */
    private fun executeActionInternal(
        query: String,
        inputMode: InputMode,
        replayOfPlaceQuestion: Boolean,
        passedHoldSeq: Int = InferenceGenerationService.NO_HANDOFF,
        cutCall: QuickIntentRouter.MatchedIntent? = null,
        /** [HelpReply.isFor] of [query], when the caller has it: it is read once, as long text takes time. */
        wantsHelpReply: Boolean = HelpReply.isFor(query),
    ) {
        // A voice command with no hold from its caller takes one now, while the screen is on. The service then runs its
        // reply after the screen turns off (#2264). Every exit below releases it, or passes it on to the speech.
        val holdSeq = if (passedHoldSeq == InferenceGenerationService.NO_HANDOFF && inputMode == InputMode.Voice) {
            InferenceGenerationService.holdForAcceptedReply()
        } else {
            passedHoldSeq
        }
        val isEmergency = wantsHelpReply && (cutCall != null || quickIntentRouter.isEmergencyCall(query))
        // #3198: beside an emergency call, or a call to a helpline, the call runs first and the help reply is shown below it.
        val helpline = if (wantsHelpReply && !isEmergency) HelpReply.helplineCall(query) else null
        if (wantsHelpReply && !isEmergency && helpline == null) return helpReplyEndsCommand(query, inputMode, holdSeq)
        // #3064: normalising can turn a call for help into another command ("call 111 and add milk to the shopping list" into a list item).
        val normalizedQuery =
            if (helpline != null) helpline else if (inputMode == InputMode.Voice && !quickIntentRouter.isEmergencyCall(query)) normalizeVoiceCommand(query) else query.trim()
        if (normalizedQuery.isBlank()) {
            InferenceGenerationService.endVoiceHandoff(holdSeq)
            return
        }
        // #2522: this turn's reply may be spoken by Kokoro. The re-warm runs beside the command and emits no notice.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { kokoroBackgroundWarmUp.warmForTurn() }
        // #2230: a typed reply answers a pending place question. Voice replies arrive through onSlotReply.
        if (helpline != null) pendingPlaceQuestion = null
        pendingPlaceQuestion?.let { question ->
            if (!replayOfPlaceQuestion && inputMode == InputMode.Text) {
                handlePlaceReply(normalizedQuery, question, InputMode.Text)
                InferenceGenerationService.endVoiceHandoff(holdSeq)
                return
            }
        }
        if (!replayOfPlaceQuestion && inputMode == InputMode.Voice && shouldSuppressDuplicateVoiceCommand(normalizedQuery)) {
            Log.w(TAG, "ActionsViewModel: suppressing duplicate rapid voice command (len=${normalizedQuery.length})")
            _voiceCaptureState.value = VoiceCaptureState.Idle
            InferenceGenerationService.endVoiceHandoff(holdSeq)
            return
        }
        // #2673: while a locked action waits for its spoken answer, the next voice command is that answer. It goes to the
        // conversation that asked, so a yes there runs it and a no cancels it (the hold is scoped to that conversation).
        if (!replayOfPlaceQuestion && inputMode == InputMode.Voice) {
            LockedActionGate.liveHoldConversation()?.let { holdConversation ->
                if (LockedActionPolicy.isYes(normalizedQuery) || LockedActionPolicy.isNo(normalizedQuery)) {
                    Log.d(TAG, "ActionsViewModel: answer to a held locked action → its conversation")
                    viewModelScope.launch {
                        emitLockedNavigation(
                            UiEvent.NavigateToChat(normalizedQuery, speakResponse = true, holdSeq = holdSeq, conversationId = holdConversation),
                        )
                    }
                    return
                }
                // #2673 (M3): any other command is not an answer. The hold is cancelled silently, logged, and the command runs here.
                LockedActionGate.cancelPending()
                Log.d(TAG, "ActionsViewModel: cancelled a held locked action; (len=${normalizedQuery.length}) is not a yes or no")
            }
        }
        cancelPendingVoiceSpeech()
        // #3031: from the wake word or the widget an emergency call can come while a question is open.
        if (_pendingSlot.value != null && (cutCall != null || helpline != null || quickIntentRouter.isEmergencyCall(normalizedQuery))) dropQuestionForEmergencyCall()
        if (_pendingSlot.value != null) {
            // A slot-fill is already in progress — ignore until the user replies or cancels.
            // Voice (#350) may want to cancel-and-proceed here instead.
            Log.w(TAG, "ActionsViewModel: executeAction called while slot-fill pending — ignoring (len=${normalizedQuery.length})")
            InferenceGenerationService.endVoiceHandoff(holdSeq)
            return
        }
        // A new command supersedes a pending place question; a yes/no reply to that question never reaches here.
        if (!replayOfPlaceQuestion) pendingPlaceQuestion = null
        _error.value = null

        viewModelScope.launch {
            var holdPassedOn = false
            try {
                setSlotReplyAutoRearmArmed(false, "executeAction")
                clearExpectedSlotPromptSpeech()
                stopAllVoiceOutput(SpeechStopReason.NEW_REPLY)
                _uiState.value = UiState.Executing

                // #3056: an emergency call in a joined request runs here, and the other parts do not. A hand-off to chat can get
                // lost while no screen collects it (locked phone, screen off). The reply names the other parts (#3064).
                val routed = quickIntentRouter.route(normalizedQuery)
                val emergencyNote = (routed as? QuickIntentRouter.RouteResult.Clauses)?.emergencyNote.takeUnless { wantsHelpReply }
                // #3127: a call for help in words that may be cut off runs only as [cutCall], which just opens the dialler.
                val routeResult = cutCall?.let { QuickIntentRouter.RouteResult.RegexMatch(it) }
                    ?: (routed as? QuickIntentRouter.RouteResult.Clauses)?.emergencyCall ?: routed
                // A chat hand-off passes the hold to the chat turn, which releases it only after taking its own hold on
                // acceptance (#2000, #2264). A spoken local answer passes it to its speech (#2000). Every other route
                // releases it when it finishes (see finally).
                holdPassedOn = routeResult.handsOffToChat()
                if (!replayOfPlaceQuestion && inputMode == InputMode.Voice) {
                    val question = placeDidYouMeanQuestionFor(routeResult, normalizedQuery)
                    if (question != null) {
                        // No chat turn starts, so a hand-off hold ends here.
                        holdPassedOn = askPlaceQuestion(question, holdSeq)
                        return@launch
                    }
                }
                when (routeResult) {
                    // A joined request (Clauses) is not produced until a2.2; it hands off to chat like a fall-through.
                    is QuickIntentRouter.RouteResult.FallThrough, is QuickIntentRouter.RouteResult.Clauses -> {
                        // #3157: a request to cancel all that is not plain is answered here, with nothing run.
                        val reply = (routeResult as? QuickIntentRouter.RouteResult.Clauses)?.replyOnly
                            ?: (routeResult as? QuickIntentRouter.RouteResult.FallThrough)?.refusedCancel
                        val saves = savesBesideHandOff(routeResult)
                        if (saves != null) {
                            holdPassedOn = saveThenHandOffToChat(normalizedQuery, saves, inputMode, holdSeq)
                        } else if (reply != null) {
                            // #3007: the command was taken back. Nothing runs and no chat opens.
                            quickActionDao.insert(QuickActionEntity(userQuery = normalizedQuery, resultText = reply, isSuccess = true))
                            holdPassedOn = speakForVoice(inputMode, reply, holdSeq = holdSeq)
                        } else {
                            Log.d(TAG, "ActionsViewModel: FallThrough for (len=${normalizedQuery.length}) → navigating to chat")
                            handoffToChatForModel(normalizedQuery, inputMode, holdSeq)
                        }
                    }
                    is QuickIntentRouter.RouteResult.NeedsSlot -> {
                        // Pause execution — show slot prompt in a ModalBottomSheet.
                        // Do NOT use SlotFillerManager; state lives locally here.
                        Log.d(TAG, "ActionsViewModel: NeedsSlot for (len=${normalizedQuery.length}) → showing slot sheet")
                        holdPassedOn = primePendingSlot(
                            intentName = routeResult.intent.intentName,
                            existingParams = routeResult.intent.params,
                            missingSlot = routeResult.missingSlot,
                            originalQuery = normalizedQuery,
                            inputMode = inputMode,
                            holdSeq = holdSeq,
                        )
                    }
                    is QuickIntentRouter.RouteResult.RegexMatch -> {
                        if (routeResult.intent.intentName == "start_meal_planner") {
                            handoffMealPlannerToChat(normalizedQuery, inputMode, holdSeq)
                        } else if (routeResult.intent.intentName in FORGET_CHAT_INTENTS) {
                            handoffForgetMemoryToChat(normalizedQuery, routeResult.intent.intentName, inputMode, holdSeq)
                        } else {
                            holdPassedOn = primeInPlaceSlotIfNeeded(normalizedQuery, routeResult.intent, inputMode, holdSeq)
                                ?: executeRoutedIntent(
                                    normalizedQuery, routeResult.intent, inputMode, IntentRoute.QUICK_REGEX, holdSeq, emergencyNote,
                                    spokenIfNoCall = if (wantsHelpReply) helpReplySpeech(HelpReply.text()) else null,
                                )
                        }
                    }
                    is QuickIntentRouter.RouteResult.ClassifierMatch -> {
                        if (routeResult.needsConfirmation) {
                            // Classifier matches that need confirmation go to chat, which asks first (#2279 review).
                            handoffToChatForModel(normalizedQuery, inputMode, holdSeq)
                        } else if (routeResult.intent.intentName == "start_meal_planner") {
                            handoffMealPlannerToChat(normalizedQuery, inputMode, holdSeq)
                        } else {
                            holdPassedOn = primeInPlaceSlotIfNeeded(normalizedQuery, routeResult.intent, inputMode, holdSeq)
                                ?: executeRoutedIntent(
                                    normalizedQuery, routeResult.intent, inputMode, IntentRoute.QUICK_CLASSIFIER, holdSeq,
                                )
                        }
                    }
                }
            } catch (e: Exception) {
                // No hold is passed on after a failure, so the finally below releases it.
                holdPassedOn = false
                Log.e(TAG, "ActionsViewModel: executeAction failed — ${e.message}", e)
                _error.value = UnknownIntentReplies.GENERIC_REPLY
                val entity = QuickActionEntity(
                    userQuery = normalizedQuery,
                    resultText = UnknownIntentReplies.GENERIC_REPLY,
                    isSuccess = false,
                )
                quickActionDao.insert(entity)
                holdPassedOn = speakForVoice(inputMode, entity.resultText, holdSeq = holdSeq)
            } finally {
                if (!holdPassedOn) InferenceGenerationService.endVoiceHandoff(holdSeq)
                _voiceCaptureState.value = VoiceCaptureState.Idle
                _uiState.value = UiState.Idle
                stillOnNote = null
            }
            if (wantsHelpReply) quickActionDao.insert(QuickActionEntity(userQuery = query.trim(), resultText = HelpReply.text(), isSuccess = true))
        }
    }

    /**
     * #3198: a message about suicide or self-harm gets the fixed [HelpReply] here, before every route but a call for help and without the
     * model. It does not go over to chat: that gets lost on a locked phone. Every open question ends, and no microphone opens again.
     */
    private fun helpReplyEndsCommand(query: String, inputMode: InputMode, holdSeq: Int) {
        val text = query.trim()
        if (inputMode == InputMode.Voice && shouldSuppressDuplicateVoiceCommand(text)) {
            _voiceCaptureState.value = VoiceCaptureState.Idle
            InferenceGenerationService.endVoiceHandoff(holdSeq)
            return
        }
        cancelPendingVoiceSpeech()
        if (_pendingSlot.value != null) dropQuestionForEmergencyCall()
        pendingPlaceQuestion = null
        if (LockedActionGate.liveHoldConversation() != null) LockedActionGate.cancelPending()
        _error.value = null
        viewModelScope.launch {
            var holdPassedOn = false
            try {
                setSlotReplyAutoRearmArmed(false, "helpReply")
                clearExpectedSlotPromptSpeech()
                stopAllVoiceOutput(SpeechStopReason.NEW_REPLY)
                val reply = HelpReply.text()
                // The whole text: the usual spoken summary stops after 180 characters.
                holdPassedOn = speakForVoice(inputMode, reply, spokenOverride = helpReplySpeech(reply), holdSeq = holdSeq)
                quickActionDao.insert(QuickActionEntity(userQuery = text, resultText = reply, isSuccess = true))
            } finally {
                if (!holdPassedOn) InferenceGenerationService.endVoiceHandoff(holdSeq)
                _voiceCaptureState.value = VoiceCaptureState.Idle
            }
        }
    }

    /**
     * Called when the user submits a reply to a slot-fill prompt.
     *
     * Merges the reply into the accumulated params, then either prompts for the next
     * missing required slot or executes the intent once the slot contract is complete.
     */
    fun onSlotReply(text: String, replyMode: InputMode = InputMode.Text) {
        cancelPendingVoiceSpeech()
        reaskEchoPrompt = null
        // #3198: a message about suicide or self-harm is not an answer to a question, except words dictated for somebody else.
        if (HelpReply.isFor(text, answerTo = _pendingSlot.value?.request?.missingSlot?.name)) {
            return executeActionInternal(text, replyMode, replayOfPlaceQuestion = false, wantsHelpReply = true)
        }
        pendingPlaceQuestion?.let { question ->
            handlePlaceReply(text, question, InputMode.Voice)
            return
        }
        val pending = _pendingSlot.value ?: return
        // #2551 — a "remember ..." save_memory sentence drops an open "Which list?" question and runs as a new command,
        // the same rule ChatViewModel applies through SlotFillerManager.consumesReplyOrDropsQuestion.
        if (pending.request.missingSlot.name == "list_name" && QuickIntentRouter.isRememberSaveClause(text)) {
            Log.d(TAG, "ADB_SLOT_STATE action=dropListQuestion intent=${pending.request.intentName} reason=rememberSaveClause")
            setSlotReplyAutoRearmArmed(false, "onSlotReplyDropListQuestion")
            clearExpectedSlotPromptSpeech()
            _pendingSlot.value = null
            executeActionInternal(text, replyMode, replayOfPlaceQuestion = false)
            return
        }
        // #3031: an emergency call is never an answer. It drops the question and runs as a new command.
        if (quickIntentRouter.isEmergencyCall(text, answerTo = pending.request.missingSlot.name)) {
            dropQuestionForEmergencyCall()
            executeActionInternal(text, replyMode, replayOfPlaceQuestion = false)
            return
        }
        // #2979: a destination or weather place question takes the reply's own value ("navigate to Taupo" is "Taupo"), a
        // cancel phrase ends it, and a reply that is another command drops it and runs as that command, as in chat. So does a time question (#3403).
        if (mayBeOtherCommand(text, pending.request.missingSlot.name) && !isSlotCancelReply(text) && !isPlaceCancelReply(text)) {
            if (startsWithCallVerb(text)) {
                // A call, text or email may name a saved contact: the lookup runs on a coroutine, then the reply carries on.
                viewModelScope.launch {
                    val runs = placeReplyRunsOtherCommand(
                        text, quickIntentRouter.route(text), pending.request.intentName, pending.request.missingSlot.name, savedNameCheck,
                    )
                    if (_pendingSlot.value !== pending) return@launch
                    if (runs) dropPlaceQuestionForCommand(text, replyMode) else answerSlotReply(text, replyMode, pending)
                }
                return
            }
            if (placeReplyRunsOtherCommandWithoutLookup(
                    text, quickIntentRouter.route(text), pending.request.intentName, pending.request.missingSlot.name,
                )
            ) {
                dropPlaceQuestionForCommand(text, replyMode)
                return
            }
        }
        answerSlotReply(text, replyMode, pending)
    }

    /** #2979: a reply that is another command drops the place question and runs as that command. */
    private fun dropPlaceQuestionForCommand(text: String, replyMode: InputMode) {
        Log.d(TAG, "ADB_SLOT_STATE action=dropPlaceQuestion")
        setSlotReplyAutoRearmArmed(false, "onSlotReplyDropPlace")
        clearExpectedSlotPromptSpeech()
        _pendingSlot.value = null
        executeActionInternal(text, replyMode, replayOfPlaceQuestion = false)
    }

    /** #2508, #3421: an answer that repeats words of "Shall I cancel it?" is no echo. The mic opens after the question has been spoken. */
    private fun isEchoOf(prompt: String, heard: String): Boolean =
        isRetryPromptEcho(heard, prompt) && _pendingSlot.value?.request?.let { CancelClockQuestion.isAnswer(it, heard) } != true

    /** #3421: what was asked about is still on. Said before the reply to the words that ended the question, and dropped with that command. */
    private var stillOnNote: String? = null

    /** #3421: "Shall I cancel it?", read by the same step as chat. */
    private fun answerCancelClock(text: String, replyMode: InputMode, pending: PendingSlotState) {
        setSlotReplyAutoRearmArmed(false, "onSlotReply")
        clearExpectedSlotPromptSpeech()
        when (val step = CancelClockQuestion.step(pending.request, text) { CancelClockQuestion.isCommand(quickIntentRouter.route(it)) }) {
            is CancelClockStep.Chosen -> completeSlotFill(pending, step.params)
            is CancelClockStep.Reask -> primePendingSlot(
                intentName = step.request.intentName,
                existingParams = step.request.existingParams,
                missingSlot = step.request.missingSlot,
                originalQuery = pending.originalQuery,
                inputMode = pending.inputMode,
                delayVoicePrompt = pending.inputMode == InputMode.Voice,
                misses = step.request.misses,
            )
            is CancelClockStep.End -> endOpenQuestion(text, step.reply, if (replyMode == InputMode.Voice) InputMode.Voice else pending.inputMode)
            CancelClockStep.NotAnAnswer -> {
                _pendingSlot.value = null
                stillOnNote = CancelClockQuestion.stillOn(pending.request, text)?.also { note ->
                    viewModelScope.launch { quickActionDao.insert(QuickActionEntity(userQuery = text, resultText = note, isSuccess = true)) }
                }
                executeActionInternal(text, pending.inputMode, replayOfPlaceQuestion = false)
            }
        }
    }

    /** The reply answers the open question: the value, the cap, the cancel. */
    private fun answerSlotReply(said: String, replyMode: InputMode, pending: PendingSlotState) {
        // #3421: before the cancel words, whose "OK, cancelled." would read as if the alarm was cancelled.
        if (pending.request.missingSlot.name == CANCEL_CLOCK_SLOT) return answerCancelClock(said, replyMode, pending)
        val text = withWrittenClock(said, pending.request.intentName, pending.request.missingSlot.name)
        val isPlace = isPlaceSlot(pending.request.missingSlot.name)
        val reminderReply = scheduleSlotReply(
            pending.request.intentName,
            pending.request.missingSlot.name,
            text,
            pending.request.existingParams,
        ) ?: bareAlarmTimeSchedule(pending.request.intentName, pending.request.missingSlot.name, text, existingParams = pending.request.existingParams)
            ?.let { ReminderSlotReply(value = null, schedule = it) }
        // H1: a cancel word ends the question only when the slot's own parsing reads nothing as an answer ("no thanks"
        // answers the tonight yes/no question). A spoken cancel is confirmed aloud, as the sheet's mode allows.
        if (reminderReply?.schedule.isNullOrEmpty() && (isSlotCancelReply(text, pending.request.intentName, pending.request.missingSlot.name) || (isPlace && isPlaceCancelReply(text)))) {
            val cancelMode = if (replyMode == InputMode.Voice) InputMode.Voice else pending.inputMode
            endOpenQuestion(text, SLOT_CANCELLED_REPLY, cancelMode)
            return
        }
        // #3003 review: a reply to the alarm time question that is not a whole clock phrase is never stored. A cancel-led reply
        // cancels; anything else asks the time again, as SlotFillerManager does.
        if (refusesAlarmTimeReply(pending.request.intentName, pending.request.missingSlot.name, text, java.time.LocalDateTime.now())) {
            if (isCancelLedAlarmReply(text)) {
                val cancelMode = if (replyMode == InputMode.Voice) InputMode.Voice else pending.inputMode
                endOpenQuestion(text, SLOT_CANCELLED_REPLY, cancelMode)
                return
            }
            val reask = pending.request.withMiss(
                SlotSpec(
                    name = pending.request.missingSlot.name,
                    promptTemplate = alarmTimeReask(pending.request.intentName),
                ),
            )
            if (reask == null) {
                _pendingSlot.value = null
                executeActionInternal(text, pending.inputMode, replayOfPlaceQuestion = false)
                return
            }
            primePendingSlot(
                intentName = pending.request.intentName,
                existingParams = pending.request.existingParams,
                missingSlot = reask.missingSlot,
                originalQuery = pending.originalQuery,
                inputMode = pending.inputMode,
                delayVoicePrompt = pending.inputMode == InputMode.Voice,
                misses = reask.misses,
            )
            return
        }
        Log.d(TAG, "ADB_SLOT_STATE action=reply intent=${pending.request.intentName} slot=${pending.request.missingSlot.name} replyLen=${text.length}")
        setSlotReplyAutoRearmArmed(false, "onSlotReply")
        clearExpectedSlotPromptSpeech()
        // #2980 — "Did you mean Mary Smith?": read by the same step as chat (ContactChoiceResolver.step).
        if (pending.request.missingSlot.name == CONTACT_CHOICE_SLOT) {
            handleContactChoiceReply(pending, text)
            return
        }
        if (pending.request.missingSlot.name == WHICH_ALARM_SLOT) {
            when (val step = WhichAlarm.step(pending.request, text)) {
                is WhichAlarmStep.Chosen -> completeSlotFill(pending, step.params)
                is WhichAlarmStep.Reask -> primePendingSlot(
                    intentName = step.request.intentName,
                    existingParams = step.request.existingParams,
                    missingSlot = step.request.missingSlot,
                    originalQuery = pending.originalQuery,
                    inputMode = pending.inputMode,
                    delayVoicePrompt = pending.inputMode == InputMode.Voice,
                    misses = step.request.misses,
                )
                WhichAlarmStep.GiveUp -> endOpenQuestion(text, WHICH_ALARM_GIVEUP_REPLY, if (replyMode == InputMode.Voice) InputMode.Voice else pending.inputMode)
                WhichAlarmStep.NotAnAnswer -> {
                    _pendingSlot.value = null
                    executeActionInternal(text, pending.inputMode, replayOfPlaceQuestion = false)
                }
            }
            return
        }
        // #2413: a reply to the am/pm question that is not an answer counts against the slot's cap. Past the cap the
        // reply is handled as a normal turn, and nothing is stored.
        if (reminderReply?.unanswered == true) {
            val reask = pending.request.withMiss(
                apologisedTimeOfDayQuestion(pending.request.missingSlot, pending.request.existingParams),
            )
            if (reask == null) {
                _pendingSlot.value = null
                executeActionInternal(text, pending.inputMode, replayOfPlaceQuestion = false)
                return
            }
            primePendingSlot(
                intentName = pending.request.intentName,
                existingParams = pending.request.existingParams,
                missingSlot = reask.missingSlot,
                originalQuery = pending.originalQuery,
                inputMode = pending.inputMode,
                delayVoicePrompt = pending.inputMode == InputMode.Voice,
                misses = reask.misses,
            )
            return
        }
        val reminderSchedule = reminderReply?.schedule.orEmpty()
        if (reminderReply != null &&
            reminderReply.value == null &&
            pending.request.missingSlot.name !in reminderSchedule
        ) {
            val mergedParams = pending.request.existingParams + reminderSchedule
            val nextMissingSlot = quickIntentRouter.nextMissingSlot(
                intentName = pending.request.intentName,
                params = mergedParams,
            )
            if (nextMissingSlot != null) {
                primePendingSlot(
                    intentName = pending.request.intentName,
                    existingParams = mergedParams,
                    missingSlot = nextMissingSlot,
                    originalQuery = pending.originalQuery,
                    inputMode = pending.inputMode,
                    delayVoicePrompt = pending.inputMode == InputMode.Voice,
                )
                return
            }
            completeSlotFill(pending, mergedParams)
            return
        }
        // #2979: "here" for a weather place is the phone's own place: the weather runs with no place.
        if (pending.request.missingSlot.name == "location" && isHerePlaceReply(text)) {
            completeSlotFill(pending, pending.request.existingParams)
            return
        }
        val normalizedText = reminderSchedule[pending.request.missingSlot.name]
            ?: if (pending.inputMode == InputMode.Voice) {
                normalizeVoiceSlotReply(reminderReply?.value ?: text, pending.request.missingSlot.name)
            } else {
                normalizeSlotReply(reminderReply?.value ?: text, pending.request.missingSlot.name)
            }
        if (normalizedText.isBlank() && !isPlace) {
            cancelSlotFill()
            return
        }

        // #2413: a value the slot's validator rejects is an invalid value. It counts against the same cap as silence, and
        // past the cap the reply is handled as a normal turn.
        val invalid = slotValidationRegistry.validate(
            pending.request.intentName,
            pending.request.missingSlot.name,
            normalizedText,
        )
        if (!invalid.isValid) {
            val reask = pending.request.withMiss(
                SlotSpec(
                    name = pending.request.missingSlot.name,
                    promptTemplate = invalid.errorMessage ?: "Please try again.",
                ),
            )
            if (reask == null) {
                // #2979: the cap ended a place question on a refused value. The question is left (as the chat path does), so
                // the same refusal does not reopen it.
                if (isPlace) {
                    endOpenQuestion(text, SLOT_LEFT_REPLY, pending.inputMode)
                    return
                }
                _pendingSlot.value = null
                executeActionInternal(text, pending.inputMode, replayOfPlaceQuestion = false)
                return
            }
            primePendingSlot(
                intentName = pending.request.intentName,
                existingParams = pending.request.existingParams,
                missingSlot = reask.missingSlot,
                originalQuery = pending.originalQuery,
                inputMode = pending.inputMode,
                delayVoicePrompt = pending.inputMode == InputMode.Voice,
                misses = reask.misses,
            )
            return
        }

        val mergedParams = pending.request.existingParams +
            reminderSchedule +
            mapOf(pending.request.missingSlot.name to normalizedText)
        val nextMissingSlot = quickIntentRouter.nextMissingSlot(
            intentName = pending.request.intentName,
            params = mergedParams,
        )
        if (nextMissingSlot != null) {
            primePendingSlot(
                intentName = pending.request.intentName,
                existingParams = mergedParams,
                missingSlot = nextMissingSlot,
                originalQuery = pending.originalQuery,
                inputMode = pending.inputMode,
                delayVoicePrompt = pending.inputMode == InputMode.Voice,
            )
            return
        }
        completeSlotFill(pending, mergedParams)
    }

    private fun dropQuestionForEmergencyCall() {
        Log.d(TAG, "ADB_SLOT_STATE action=dropQuestion intent=${_pendingSlot.value?.request?.intentName} reason=emergencyCall")
        setSlotReplyAutoRearmArmed(false, "emergencyCall")
        clearExpectedSlotPromptSpeech()
        _pendingSlot.value = null
    }

    /** A reply to the did-you-mean question (#2980). Each step maps to the sheet's own prime, complete or end. */
    private fun handleContactChoiceReply(pending: PendingSlotState, text: String) {
        val request = pending.request
        val voice = pending.inputMode == InputMode.Voice
        // Review r2 rule 3: a command the router recognises ends the question and runs, as in chat (shared rule).
        if (ContactChoiceResolver.isCommandRoute(quickIntentRouter.route(text))) {
            _pendingSlot.value = null
            executeActionInternal(text, pending.inputMode, replayOfPlaceQuestion = false)
            return
        }
        when (val step = ContactChoiceResolver.step(request, text, slotValidationRegistry, LocalDateTime.now())) {
            is ContactChoiceStep.Reask -> primePendingSlot(
                intentName = request.intentName,
                existingParams = step.params,
                missingSlot = request.missingSlot,
                originalQuery = pending.originalQuery,
                inputMode = pending.inputMode,
                delayVoicePrompt = voice,
                misses = request.misses,
            )
            is ContactChoiceStep.Dial -> completeSlotFill(pending, step.params)
            // The new name runs again from the start: a close match for it asks the question again.
            is ContactChoiceStep.NewContact -> completeSlotFill(pending, step.params)
            is ContactChoiceStep.Invalid -> {
                val reask = request.copy(existingParams = step.base)
                    .withMiss(SlotSpec(name = "contact", promptTemplate = step.message))
                if (reask == null) {
                    _pendingSlot.value = null
                    executeActionInternal(text, pending.inputMode, replayOfPlaceQuestion = false)
                } else {
                    primePendingSlot(
                        intentName = request.intentName,
                        existingParams = step.base,
                        missingSlot = reask.missingSlot,
                        originalQuery = pending.originalQuery,
                        inputMode = pending.inputMode,
                        delayVoicePrompt = voice,
                        misses = reask.misses,
                    )
                }
            }
            ContactChoiceStep.End -> endOpenQuestion(text, SLOT_CANCELLED_REPLY, pending.inputMode)
            // Another action's words (review r2 rule 3): the question ends and the reply runs as a new command.
            ContactChoiceStep.NewCommand -> {
                _pendingSlot.value = null
                executeActionInternal(text, pending.inputMode, replayOfPlaceQuestion = false)
            }
            ContactChoiceStep.Miss -> {
                val reask = request.withMiss()
                if (reask == null) {
                    endOpenQuestion(text, SLOT_CANCELLED_REPLY, pending.inputMode)
                } else {
                    primePendingSlot(
                        intentName = request.intentName,
                        existingParams = request.existingParams,
                        missingSlot = reask.missingSlot,
                        originalQuery = pending.originalQuery,
                        inputMode = pending.inputMode,
                        delayVoicePrompt = voice,
                        misses = reask.misses,
                    )
                }
            }
        }
    }

    /** Runs the completed reminder or intent with its merged params (#2132 tonight maps to today). */
    private fun completeSlotFill(pending: PendingSlotState, mergedParams: Map<String, String>) {
        Log.d(TAG, "ADB_SLOT_STATE action=complete intent=${pending.request.intentName} finalSlots=${mergedParams.keys}")
        _pendingSlot.value = null
        // The answer to a follow-up question is spoken with the screen possibly off, so it takes its own hold (#2264).
        val holdSeq = if (pending.inputMode == InputMode.Voice) {
            InferenceGenerationService.holdForAcceptedReply()
        } else {
            InferenceGenerationService.NO_HANDOFF
        }
        viewModelScope.launch {
            var holdPassedOn = false
            _uiState.value = UiState.Executing
            try {
                stopAllVoiceOutput(SpeechStopReason.NEW_REPLY)
                val result = executeIntent(
                    query = pending.originalQuery,
                    intentName = pending.request.intentName,
                    params = completedSlotParams(mergedParams),
                    inputMode = pending.inputMode,
                    route = IntentRoute.SLOT_FILL,
                )
                // #2673: slots first; the locked question comes last, in chat, and reads back the whole action.
                if (result.lockedHandoff) {
                    handoffLockedQuestionToChat(pending.originalQuery, result.entity, holdSeq)
                    holdPassedOn = true
                    return@launch
                }
                openSlotQuestionIfAsked(result, pending.originalQuery, pending.inputMode, holdSeq)?.let { passedOn ->
                    holdPassedOn = passedOn
                    return@launch
                }
                quickActionDao.insert(result.entity)
                holdPassedOn = speakForVoice(
                    pending.inputMode,
                    result.entity.resultText,
                    delayMs = if (pending.inputMode == InputMode.Voice) VOICE_REPLY_TTS_DELAY_MS else 0L,
                    spokenOverride = result.spokenSummary,
                    userValues = mergedParams.values,
                    holdSeq = holdSeq,
                )
            } catch (e: Exception) {
                Log.e(TAG, "ActionsViewModel: onSlotReply failed — ${e.message}", e)
                _error.value = UnknownIntentReplies.GENERIC_REPLY
                val entity = QuickActionEntity(
                    userQuery = pending.originalQuery,
                    resultText = UnknownIntentReplies.GENERIC_REPLY,
                    isSuccess = false,
                )
                quickActionDao.insert(entity)
                holdPassedOn = speakForVoice(
                    pending.inputMode,
                    entity.resultText,
                    delayMs = if (pending.inputMode == InputMode.Voice) VOICE_REPLY_TTS_DELAY_MS else 0L,
                    holdSeq = holdSeq,
                )
            } finally {
                if (!holdPassedOn) InferenceGenerationService.endVoiceHandoff(holdSeq)
                _voiceCaptureState.value = VoiceCaptureState.Idle
                _uiState.value = UiState.Idle
            }
        }
    }
    /** Silently dismiss the slot-fill sheet, logging the cancel reason. */
    fun cancelSlotFill() {
        val pending = _pendingSlot.value
        Log.d(TAG, "ADB_SLOT_STATE action=cancel intent=${pending?.request?.intentName} reason=cancelSlotFill")
        setSlotReplyAutoRearmArmed(false, "cancelSlotFill")
        clearExpectedSlotPromptSpeech()
        cancelPendingVoiceSlotReplyRestart()
        cancelPendingVoiceSpeech()
        _pendingSlot.value = null
        pendingPlaceQuestion = null
        clearActionsVoiceCapture(discard = true)
        stopAllVoiceOutput(SpeechStopReason.USER)
    }

    /** #2079: the place question for a navigate_to or get_weather near miss, or null. Off unless the setting is on. */
    private suspend fun placeDidYouMeanQuestionFor(
        route: QuickIntentRouter.RouteResult,
        text: String,
    ): PendingPlaceDidYouMean? {
        // Read the stored flags now: the collectors that fill the cached flags may not have emitted yet when a
        // command runs right after this screen opens (widget or ADB quick action).
        val enabled = voiceOutputPreferences.placeDidYouMeanEnabled.firstOrNull() == true
        val spoken = voiceOutputPreferences.spokenResponsesEnabled.firstOrNull() ?: true
        if (!enabled || !spoken) return null
        val suggester = placeDidYouMeanSuggester ?: return null
        return placeDidYouMeanQuestionWithin(suggester, route, text)
    }

    /** Speaks the question and reopens the slot-reply mic for yes/no. Voice only; the caller checks. */
    private fun askPlaceQuestion(question: PendingPlaceDidYouMean, holdSeq: Int = InferenceGenerationService.NO_HANDOFF): Boolean {
        pendingPlaceQuestion = question
        _uiState.value = UiState.Idle
        _voiceCaptureState.value = VoiceCaptureState.Idle
        setSlotReplyAutoRearmArmed(true, "placeQuestion")
        expectedSlotPromptSpeech = question.prompt
        _slotPromptPlaybackStarted.value = false
        return speakForVoice(InputMode.Voice, question.prompt, spokenOverride = question.prompt, holdSeq = holdSeq)
    }

    /**
     * #2230: asks a geocoder-miss offer from the weather skill. Voice speaks it with the #2079 yes/no and silence
     * rules. Typed input shows the question as a card, and a typed yes or no answers it.
     */
    private suspend fun offerPlaceMiss(
        query: String,
        question: PendingPlaceDidYouMean,
        inputMode: InputMode,
        holdSeq: Int = InferenceGenerationService.NO_HANDOFF,
    ): Boolean {
        val spoken = voiceOutputPreferences.spokenResponsesEnabled.firstOrNull() ?: true
        if (inputMode == InputMode.Voice && spoken) {
            return askPlaceQuestion(question, holdSeq)
        }
        pendingPlaceQuestion = question
        quickActionDao.insert(QuickActionEntity(userQuery = query, resultText = question.prompt, isSuccess = true))
        return false
    }

    /** True while a voice reply is expected for a slot or a place question; gates the mic re-arm. */
    private fun awaitingVoiceReply(): Boolean =
        _pendingSlot.value?.inputMode == InputMode.Voice || pendingPlaceQuestion != null

    /**
     * Yes runs the suggested utterance and no runs the heard text, both once; anything else is a new command.
     * For a geocoder-miss offer, no ends the offer instead: the heard place would miss again and ask again (#2230).
     */
    private fun handlePlaceReply(text: String, question: PendingPlaceDidYouMean, inputMode: InputMode) {
        pendingPlaceQuestion = null
        setSlotReplyAutoRearmArmed(false, "placeReply")
        clearExpectedSlotPromptSpeech()
        val answer = PlaceDidYouMeanReply.interpret(text)
        // H1: a cancel word ends the question only when the reply is neither yes nor no ("no thanks" is a no).
        if (answer == PlaceDidYouMeanAnswer.Other && isSlotCancelReply(text)) {
            endOpenQuestion(text, SLOT_CANCELLED_REPLY, inputMode)
            return
        }
        when (answer) {
            PlaceDidYouMeanAnswer.Yes ->
                executeActionInternal(question.suggestedText, inputMode, replayOfPlaceQuestion = true)
            PlaceDidYouMeanAnswer.No ->
                if (question.lookupMiss) endPlaceMissOffer(text, inputMode)
                else executeActionInternal(question.originalText, inputMode, replayOfPlaceQuestion = true)
            PlaceDidYouMeanAnswer.Other ->
                executeActionInternal(text, inputMode, replayOfPlaceQuestion = false)
        }
    }

    /** #2230: "no" to a geocoder-miss offer. Says or shows the polite end; nothing runs. */
    private fun endPlaceMissOffer(reply: String, inputMode: InputMode) {
        viewModelScope.launch {
            quickActionDao.insert(QuickActionEntity(userQuery = reply, resultText = PLACE_MISS_ENDED_REPLY, isSuccess = true))
        }
        speakForVoice(inputMode, PLACE_MISS_ENDED_REPLY)
    }

    /** #2413: ends the open slot or place question with [reply] in the history and spoken. Nothing is acted on. */
    private fun endOpenQuestion(userQuery: String, reply: String, inputMode: InputMode) {
        cancelSlotFill()
        viewModelScope.launch {
            quickActionDao.insert(QuickActionEntity(userQuery = userQuery, resultText = reply, isSuccess = true))
        }
        speakForVoice(inputMode, reply)
    }

    /** #2413: a missed reply to a place question counts against its cap. Past the cap the question is dropped unacted. */
    private fun onPlaceQuestionVoiceError(noRetry: Boolean) {
        val question = pendingPlaceQuestion ?: return
        _voiceCaptureState.value = VoiceCaptureState.Idle
        val misses = if (noRetry) null else nextMissCount(question.misses, SLOT_REPLY_MAX_VOICE_RETRIES)
        if (misses != null) {
            pendingPlaceQuestion = question.copy(misses = misses)
            Log.d(TAG, "ActionsViewModel: place question reply missed, re-ask $misses/$SLOT_REPLY_MAX_VOICE_RETRIES")
            val retry = "Sorry, I didn't catch that. ${question.prompt}"
            setSlotReplyAutoRearmArmed(true, "placeQuestionRetry")
            expectedSlotPromptSpeech = retry
            _slotPromptPlaybackStarted.value = false
            // #2508: the reopened mic's echo of this place re-ask is silence.
            reaskEchoPrompt = retry
            speakForVoice(InputMode.Voice, retry, spokenOverride = retry)
            return
        }
        pendingPlaceQuestion = null
        setSlotReplyAutoRearmArmed(false, "placeQuestionDropped")
        clearExpectedSlotPromptSpeech()
        speakForVoice(InputMode.Voice, PLACE_QUESTION_DROPPED_REPLY, spokenOverride = PLACE_QUESTION_DROPPED_REPLY)
    }

    private fun primePendingSlot(
        intentName: String,
        existingParams: Map<String, String>,
        missingSlot: com.kernel.ai.core.skills.slot.SlotSpec,
        originalQuery: String,
        inputMode: InputMode,
        delayVoicePrompt: Boolean = false,
        misses: Int = 0,
        holdSeq: Int = InferenceGenerationService.NO_HANDOFF,
    ): Boolean {
        Log.d(
            TAG,
            "ActionsViewModel: primePendingSlot intent=$intentName inputMode=$inputMode " +
                "missing=${missingSlot.name} delayVoicePrompt=$delayVoicePrompt",
        )
        Log.d(
            TAG,
            "ADB_SLOT_STATE action=create intent=$intentName missingSlot=${missingSlot.name}" +
                " existingSlots=${existingParams.keys}",
        )
        reaskEchoPrompt = null
        val questionId = ++slotPrimeSeq
        _pendingSlot.value = PendingSlotState(
            request = PendingSlotRequest(
                intentName = intentName,
                existingParams = existingParams,
                missingSlot = missingSlot,
                misses = misses,
            ).quietIfLocked(),
            originalQuery = originalQuery,
            inputMode = inputMode,
            questionId = questionId,
            primeId = questionId,
        )
        setSlotReplyAutoRearmArmed(
            inputMode == InputMode.Voice && spokenResponsesEnabled,
            "primePendingSlot",
        )
        val spokenSlotPrompt = _pendingSlot.value?.request?.let { buildSpokenSlotPrompt(it) }.orEmpty()
        expectedSlotPromptSpeech = if (inputMode == InputMode.Voice && spokenResponsesEnabled) {
            // Flip pronouns on user slot values only — keep template framing literal (see #1012 RCA).
            spokenSlotPrompt
        } else {
            null
        }
        slotPromptWatchdogRespeaks = 0
        if (inputMode == InputMode.Voice) {
            _voiceCaptureState.value = VoiceCaptureState.Idle
        }
        Log.d(
            TAG,
            "ActionsViewModel: slot prompt for slot=${_pendingSlot.value?.request?.missingSlot?.name} " +
                "autoRearm=$shouldAutoStartVoiceSlotReply spokenResponsesEnabled=$spokenResponsesEnabled",
        )
        return speakForVoice(
            inputMode,
            _pendingSlot.value?.request?.promptMessage.orEmpty(),
            delayMs = if (delayVoicePrompt) VOICE_REPLY_TTS_DELAY_MS else 0L,
            spokenOverride = spokenSlotPrompt,
            holdSeq = holdSeq,
        )
    }


    fun deleteAction(id: String) {
        viewModelScope.launch { quickActionDao.deleteById(id) }
    }

    fun clearHistory() {
        viewModelScope.launch { quickActionDao.deleteAll() }
    }

    fun clearError() {
        _error.value = null
    }

    override fun onCleared() {
        super.onCleared()
        greetingMatchGate.unregister(this)
        heardCallForHelpGate.unregister(this)
        endAnswerSpeechHold()
        // QuickIntentRouter is a @Singleton — no cleanup needed here.
        // startListeningCuePlayer is also a @Singleton that intentionally outlives this ViewModel
        // (it is process-scoped). Its release() hook exists for audio-system recovery scenarios
        // and is NOT called here — doing so would break the shared singleton for other callers.
    }

    // ── Private helpers ─────────────────────────────────────────────────────

    /**
     * Resolves [intentName] to a skill and executes it with [params].
     * Router intent names (e.g. "toggle_flashlight_on") are sub-intent values passed as the
     * intent_name param to run_intent — they are not skill names themselves.
     */
    private suspend fun executeIntent(
        query: String,
        intentName: String,
        params: Map<String, String>,
        inputMode: InputMode,
        route: IntentRoute = IntentRoute.ACTION_UI,
    ): ExecutedAction {
        // #2772: a voice list add to a shopping or grocery list gets the homophone fix (flower to flour, salary to celery).
        val listParams = VoiceCommandNormalizer.groceryListParams(intentName, params, voice = inputMode == InputMode.Voice)
        val directSkill = skillRegistry.get(intentName)
        val (skill, callParams) = when {
            directSkill != null -> directSkill to listParams
            else -> skillRegistry.get("run_intent") to (mapOf("intent_name" to intentName) + listParams)
        }
        return if (skill != null) {
            // #2673: a voice quick action hands a locked HIGH call to chat, which speaks the question and takes the answer.
            val skillResult = SkillOutcomeEvents.execute(
                skill,
                callParams,
                route,
                outsideChat = true,
                voiceHandoffQuery = query.takeIf { inputMode == InputMode.Voice },
            )
            if (shouldRequestPhonePermission(skillResult)) {
                // Clear stale weather/contact/calendar states
                pendingWeatherLocationAction = null
                _weatherLocationState.value = null
                pendingContactPermissionAction = null
                _contactPermissionState.value = null
                pendingCalendarLookupAction = null
                _calendarPermissionState.value = null
                val capResult = skillResult as SkillResult.CapabilityRequired
                val phoneNumber = capResult.contextParams["phoneNumber"]
                val contact = capResult.contextParams["contact"]
                pendingPhonePermissionAction = PendingPhonePermissionAction(
                    query = query,
                    intentName = intentName,
                    params = listParams,
                    inputMode = inputMode,
                    phoneNumber = phoneNumber,
                    contact = contact,
                    capabilityKey = capResult.capabilityKey,
                )
                _handsFreeCallingState.value = HandsFreeCallingState(
                    phoneNumber = phoneNumber ?: "",
                    contact = contact ?: "",
                )
            }
            if (shouldRequestDndAccess(skillResult)) {
                // Clear stale weather/contact/calendar states
                pendingWeatherLocationAction = null
                _weatherLocationState.value = null
                pendingContactPermissionAction = null
                _contactPermissionState.value = null
                pendingCalendarLookupAction = null
                _calendarPermissionState.value = null
                awaitingDndSettingsReturn = false
                awaitingWriteSettingsReturn = false
                val capResult = skillResult as SkillResult.CapabilityRequired
                val enabled = capResult.contextParams["enabled"]?.toBoolean() ?: true
                pendingDndAction = PendingDndAction(
                    query = query,
                    intentName = intentName,
                    params = listParams,
                    inputMode = inputMode,
                    enabled = enabled,
                )
                _dndState.value = DndState(
                    intentName = intentName,
                    enabled = enabled,
                )
            }
            if (shouldRequestWriteSettingsAccess(skillResult)) {
                // Clear stale weather/contact/calendar states
                pendingWeatherLocationAction = null
                _weatherLocationState.value = null
                pendingContactPermissionAction = null
                _contactPermissionState.value = null
                pendingCalendarLookupAction = null
                _calendarPermissionState.value = null
                awaitingDndSettingsReturn = false
                awaitingWriteSettingsReturn = false
                val capResult = skillResult as SkillResult.CapabilityRequired
                pendingWriteSettingsAction = PendingWriteSettingsAction(
                    query = query,
                    intentName = intentName,
                    params = listParams,
                    inputMode = inputMode,
                )
                _writeSettingsState.value = WriteSettingsState(
                    intentName = intentName,
                )
            }

            if (shouldRequestWeatherLocationAccess(skillResult)) {
                // Clear stale contact/calendar states
                pendingContactPermissionAction = null
                _contactPermissionState.value = null
                pendingCalendarLookupAction = null
                _calendarPermissionState.value = null
                pendingWeatherLocationAction = PendingWeatherLocationAction(
                    query = query,
                    intentName = intentName,
                    params = listParams,
                    inputMode = inputMode,
                )
                _weatherLocationState.value = WeatherLocationState()
            }

            if (shouldRequestContactPermission(skillResult)) {
                // Clear stale weather/calendar states
                pendingWeatherLocationAction = null
                _weatherLocationState.value = null
                pendingCalendarLookupAction = null
                _calendarPermissionState.value = null
                val capResult = skillResult as SkillResult.CapabilityRequired
                val contact = capResult.contextParams["contact"] ?: ""
                pendingContactPermissionAction = PendingContactPermissionAction(
                    query = query,
                    intentName = intentName,
                    params = listParams,
                    inputMode = inputMode,
                    contact = contact,
                )
                _contactPermissionState.value = ContactPermissionState(
                    actionName = intentName,
                )
            }

            if (shouldRequestCalendarPermission(skillResult)) {
                // Clear stale weather/contact states
                pendingWeatherLocationAction = null
                _weatherLocationState.value = null
                pendingContactPermissionAction = null
                _contactPermissionState.value = null
                pendingCalendarLookupAction = PendingCalendarLookupAction(
                    query = query,
                    intentName = intentName,
                    params = listParams,
                    inputMode = inputMode,
                )
                _calendarPermissionState.value = CalendarPermissionState()
            }

            if (shouldRequestMicrophoneAccess(skillResult)) {
                // Clear stale weather/contact/calendar states
                pendingWeatherLocationAction = null
                _weatherLocationState.value = null
                pendingContactPermissionAction = null
                _contactPermissionState.value = null
                pendingCalendarLookupAction = null
                _calendarPermissionState.value = null
                pendingMicrophoneAction = PendingMicrophoneAction(
                    mode = VoiceCaptureMode.Command,
                    query = query,
                    intentName = intentName,
                    params = listParams,
                    inputMode = inputMode,
                )
                _microphoneState.value = MicrophoneState()
            }

            val spokenSummary = spokenSummaryFrom(skillResult, listParams.values)
            if (skillResult is SkillResult.Failure && skillResult.actions.isNotEmpty()) {
                _settingsActionState.value = SettingsActionState(skillResult.error, skillResult.actions)
            }

            ExecutedAction(
                entity = buildEntityFromSkillResult(query, intentName, skillResult)
                    .copy(spokenSummary = spokenSummary.takeUnless { skillResult is SkillResult.Failure }),
                spokenSummary = spokenSummary,
                fallThroughToModel = (skillResult as? SkillResult.Failure)?.fallThroughToModel == true,
                lockedHandoff = (skillResult as? SkillResult.Failure)?.technicalDetail == LockedActionGate.HANDOFF_DETAIL,
                // A memory save answers directly only to ask a question (#2956).
                isDone = skillResult is SkillResult.Success || skillResult is SkillResult.DirectReply && intentName != FramedTurnGate.SAVE_MEMORY_SKILL,
                slotQuestion = (skillResult as? SkillResult.SlotQuestion)?.request,
                needsPhonePermission = shouldRequestPhonePermission(skillResult),
            )
        } else {
            Log.w(TAG, "ActionsViewModel: intent '$intentName' has no registered skill")
            ExecutedAction(
                entity = QuickActionEntity(
                    userQuery = query,
                    skillName = intentName,
                    resultText = "Action recognised but not yet implemented.",
                    isSuccess = false,
                ),
                spokenSummary = null,
            )
        }
    }

    /**
     * A SlotQuestion result opens its question in the sheet, as the place question does (#2980). No history row is
     * written until the question has an answer. Null when it opened none. Otherwise the caller writes nothing, and the
     * value is whether [holdSeq] passed on to the question's speech (#2372).
     */
    private fun openSlotQuestionIfAsked(
        result: ExecutedAction,
        query: String,
        inputMode: InputMode,
        holdSeq: Int = InferenceGenerationService.NO_HANDOFF,
    ): Boolean? {
        // Only the did-you-mean contact question and the questions about an alarm (#3326) open here; other questions keep their existing path (review r1 M3).
        val request = result.slotQuestion?.takeIf { it.missingSlot.name == CONTACT_CHOICE_SLOT || isAlarmQuestion(it) } ?: return null
        pendingPlaceQuestion = null
        return primePendingSlot(
            intentName = request.intentName,
            existingParams = request.existingParams,
            missingSlot = request.missingSlot,
            originalQuery = query,
            inputMode = inputMode,
            holdSeq = holdSeq,
        )
    }

    /**
     * An in-place match with a deterministic missing or invalid slot opens the slot sheet instead of
     * running, so the SlotReply mic opens after the question (#2082). Null when no slot was needed. Otherwise
     * whether the hold passed on to the slot question's speech (#2264).
     */
    private fun primeInPlaceSlotIfNeeded(
        query: String,
        intent: QuickIntentRouter.MatchedIntent,
        inputMode: InputMode,
        holdSeq: Int,
    ): Boolean? {
        val pending = quickIntentRouter.pendingSlotFor(intent.intentName, intent.params) ?: return null
        Log.d(TAG, "ActionsViewModel: in-place ${intent.intentName} needs slot ${pending.missingSlot.name} → slot sheet")
        return primePendingSlot(
            intentName = pending.intentName,
            existingParams = pending.existingParams,
            missingSlot = pending.missingSlot,
            originalQuery = query,
            inputMode = inputMode,
            holdSeq = holdSeq,
        )
    }

    private suspend fun executeRoutedIntent(
        query: String,
        intent: QuickIntentRouter.MatchedIntent,
        inputMode: InputMode,
        route: IntentRoute,
        holdSeq: Int,
        note: String? = null,
        /** Spoken after the result when the call can't start without the phone permission (#3198). */
        spokenIfNoCall: String? = null,
    ): Boolean {
        // #2230: an offer left by another surface (chat) is not this command's question; drop it before running.
        placeQuestionOffers?.take()
        val result = executeIntent(query, intent.intentName, intent.params, inputMode, route)
        if (result.fallThroughToModel) {
            handoffToChatForModel(query, inputMode, holdSeq)
            return true
        }
        if (result.lockedHandoff) {
            handoffLockedQuestionToChat(query, result.entity, holdSeq)
            return true
        }
        // #2230: a geocoder miss offers the closest place in place of the miss result.
        placeQuestionOffers?.take()?.let { offer ->
            return offerPlaceMiss(query, offer.shapedAfter(query), inputMode, holdSeq)
        }
        openSlotQuestionIfAsked(result, query, inputMode, holdSeq)?.let { return it }
        val resultText = listOfNotNull(result.entity.resultText, note).joinToString(" ")
        quickActionDao.insert(result.entity.copy(resultText = resultText))
        val spokenBelow = spokenIfNoCall.takeIf { result.needsPhonePermission }
        return speakForVoice(
            inputMode,
            resultText,
            spokenOverride = if (spokenBelow != null) "$resultText $spokenBelow" else result.spokenSummary?.let { spoken -> listOfNotNull(spoken, note).joinToString(" ") },
            userValues = intent.params.values,
            holdSeq = holdSeq,
        )
    }

    /** Routes that start a chat turn: that turn inherits the quick action's hold (#2000). */
    private fun QuickIntentRouter.RouteResult.handsOffToChat(): Boolean = when (this) {
        is QuickIntentRouter.RouteResult.FallThrough -> true
        is QuickIntentRouter.RouteResult.Clauses -> replyOnly == null
        is QuickIntentRouter.RouteResult.NeedsSlot -> false
        is QuickIntentRouter.RouteResult.RegexMatch -> intent.intentName == "start_meal_planner" || intent.intentName in FORGET_CHAT_INTENTS
        is QuickIntentRouter.RouteResult.ClassifierMatch -> needsConfirmation || intent.intentName == "start_meal_planner"
    }

    /** The saves of "Note that X. I've fallen." and "Remember X. I've fallen.", when there is nothing else for the app to run. */
    private fun savesBesideHandOff(route: QuickIntentRouter.RouteResult): List<QuickIntentRouter.MatchedIntent>? {
        val clauses = (route as? QuickIntentRouter.RouteResult.Clauses)?.takeIf { it.handOff != null && it.takenBack == null }?.clauses.orEmpty()
        val saves = clauses.mapNotNull { (it.result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.takeIf { intent -> intent.intentName in NOTE_INTENTS } }
        return saves.takeIf { it.isNotEmpty() && it.size == clauses.size }
    }

    /**
     * #2990: a hand-off is lost while no screen collects it (locked phone, screen off), and the note was lost with it. So it is saved
     * here first, and chat answers the rest. With no screen, the reply of every save is given here, also a failure or a question.
     * Returns true when the chat or the spoken reply took the hold.
     */
    private suspend fun saveThenHandOffToChat(
        query: String,
        saves: List<QuickIntentRouter.MatchedIntent>,
        inputMode: InputMode,
        holdSeq: Int,
    ): Boolean {
        val results = mutableListOf<ExecutedAction>()
        val done = linkedMapOf<QuickIntentRouter.MatchedIntent, String>()
        for (save in saves) {
            val result = executeIntent(query, save.intentName, save.params, inputMode, IntentRoute.QUICK_REGEX)
            results += result
            // Chat tries the others again and shows their question or failure.
            if (!result.isDone) continue
            quickActionDao.insert(result.entity)
            done[save] = result.entity.resultText
        }
        SavedInPlace.put(query, done)
        speakHandoffAcknowledgement(inputMode, HANDOFF_TO_MODEL, HANDOFF_ACK_AUTO_SPEAK_OFF)
        val handOff = UiEvent.NavigateToChat(query, speakResponse = inputMode == InputMode.Voice, holdSeq = holdSeq)
        if (emitLockedNavigation(handOff, endsHold = false)) return true
        SavedInPlace.take(query)
        results.filterNot { it.isDone }.forEach { quickActionDao.insert(it.entity) }
        val spoken = results.joinToString(" ") { it.spokenSummary ?: toSpokenSummary(it.entity.resultText) }
        return speakForVoice(inputMode, spoken, spokenOverride = spoken, holdSeq = holdSeq)
    }

    private suspend fun handoffToChatForModel(query: String, inputMode: InputMode, holdSeq: Int) {
        val entity = QuickActionEntity(
            userQuery = query,
            skillName = "llm_fallthrough",
            resultText = HANDOFF_TO_MODEL,
            isSuccess = true,
        )
        quickActionDao.insert(entity)
        stillOnNote?.let { StillOnNote.put(query, it) }
        stillOnNote = null
        speakHandoffAcknowledgement(inputMode, entity.resultText, HANDOFF_ACK_AUTO_SPEAK_OFF)
        _events.emit(UiEvent.NavigateToChat(query, speakResponse = inputMode == InputMode.Voice, holdSeq = holdSeq))
    }

    /**
     * #2673: a voice quick action's HIGH call on a locked phone. The gate holds it for the chat this opens; that chat asks
     * the question aloud, opens the mic once for the answer, and keeps the hold if the phone is unlocked (same conversation).
     */
    private suspend fun handoffLockedQuestionToChat(query: String, entity: QuickActionEntity, holdSeq: Int) {
        quickActionDao.insert(entity)
        emitLockedNavigation(UiEvent.NavigateToChat(query, speakResponse = true, holdSeq = holdSeq))
    }

    /**
     * #2673: a quick action sent to a stopped screen (screen off) can run before [ActionsScreen] starts collecting
     * [events], and the shared flow drops an event nobody collects (S21, 17 Dec: the answer was lost). Wait for the
     * collector; if none comes, release the voice hold and return false. With [endsHold] false the caller still holds it.
     */
    private suspend fun emitLockedNavigation(event: UiEvent.NavigateToChat, endsHold: Boolean = true): Boolean {
        val collected = withTimeoutOrNull(LOCKED_NAVIGATION_COLLECTOR_WAIT_MS) { _events.subscriptionCount.first { it > 0 } }
        if (collected == null) {
            // #2673 (L3): nothing collected the hand-off, so its hold is cancelled rather than left unadopted and silent.
            LockedActionGate.cancelPending()
            Log.w(TAG, "ActionsViewModel: no screen collected the hand-off; cancelled its locked action")
            if (endsHold) InferenceGenerationService.endVoiceHandoff(event.holdSeq)
            return false
        }
        _events.emit(event)
        return true
    }

    private suspend fun handoffMealPlannerToChat(query: String, inputMode: InputMode, holdSeq: Int) {
        val entity = QuickActionEntity(
            userQuery = query,
            skillName = "meal_planner_handoff",
            resultText = "Opening Jandal for meal planning…",
            isSuccess = true,
        )
        quickActionDao.insert(entity)
        speakHandoffAcknowledgement(inputMode, entity.resultText, HANDOFF_MEAL_PLANNER_AUTO_SPEAK_OFF)
        _events.emit(UiEvent.NavigateToChat(query, speakResponse = inputMode == InputMode.Voice, holdSeq = holdSeq))
    }

    /**
     * #2581 — a forget request is answered in chat, so the yes that deletes the memory reaches the turn that asked. The history
     * does not keep the request: it names what must be forgotten (#2960).
     */
    private suspend fun handoffForgetMemoryToChat(query: String, intentName: String, inputMode: InputMode, holdSeq: Int) {
        val isUndo = intentName == "undo_forget"
        val entity = QuickActionEntity(
            userQuery = if (isUndo) "Undo a forget" else "Forget a memory",
            skillName = "${intentName}_handoff",
            resultText = if (isUndo) "Opening Jandal to bring that back…" else "Opening Jandal to find that memory…",
            isSuccess = true,
        )
        quickActionDao.insert(entity)
        speakHandoffAcknowledgement(inputMode, entity.resultText, entity.resultText.removeSuffix("…") + ". It will continue in chat.")
        _events.emit(UiEvent.NavigateToChat(query, speakResponse = inputMode == InputMode.Voice, holdSeq = holdSeq))
    }

    /**
     * Speaks a hand-off line. The reply it hands off is read aloud only while Speak replies to voice questions is on,
     * so with it off the line says where the answer will be instead (#2290).
     */
    private suspend fun speakHandoffAcknowledgement(inputMode: InputMode, resultText: String, autoSpeakOffLine: String) {
        val autoSpeakOff = inputMode == InputMode.Voice && voiceOutputPreferences.autoSpeak.firstOrNull() == false
        // The on-screen line ends in an ellipsis, which TTS reads as a doubled full stop; the spoken line ends in a full stop.
        speakForVoice(
            inputMode,
            resultText,
            spokenOverride = if (autoSpeakOff) autoSpeakOffLine else resultText.removeSuffix("…") + ".",
        )
        // Set after the launch, because speakForVoice cancels pending speech. Kept only when a line is queued (#2290).
        handoffSpeechSurvivesNavigation = inputMode == InputMode.Voice && spokenResponsesEnabled
    }

    private fun spokenSummaryFrom(result: SkillResult, userValues: Collection<String> = emptyList()): String? = when (result) {
        is SkillResult.DirectReply -> result.spokenSummary ?: result.presentation?.toSpokenSummary()
        is SkillResult.Success -> result.spokenSummary ?: result.presentation?.toSpokenSummary()
        is SkillResult.Failure -> if (result.actions.isNotEmpty()) spokenRecoveryText(result.error, userValues) else null
        else -> null
    }

    private fun buildEntityFromSkillResult(
        query: String,
        skillName: String,
        result: SkillResult,
    ): QuickActionEntity = when (result) {
        is SkillResult.DirectReply -> QuickActionEntity(
            userQuery = query,
            skillName = skillName,
            resultText = result.content,
            isSuccess = true,
            presentationJson = result.presentation?.let(ToolPresentationJson::toJsonString),
        )
        // #2789 — Quick Actions runs one shot and registers no slot, so the which-one question is shown as the result.
        is SkillResult.SlotQuestion -> QuickActionEntity(
            userQuery = query,
            skillName = skillName,
            resultText = result.request.promptMessage,
            isSuccess = true,
        )
        is SkillResult.Success -> QuickActionEntity(
            userQuery = query,
            skillName = skillName,
            resultText = result.content,
            isSuccess = true,
            presentationJson = result.presentation?.let(ToolPresentationJson::toJsonString),
        )
        is SkillResult.Failure -> QuickActionEntity(
            userQuery = query,
            skillName = skillName,
            resultText = failureCardText(result),
            isSuccess = false,
        )
        is SkillResult.CapabilityRequired -> {
            val resultText = when (result.capabilityKey) {
                CapabilityKey.DoNotDisturbControl -> when (result.skillName) {
                    "toggle_dnd_on" -> "I need Do Not Disturb access before I can turn DND on."
                    "toggle_dnd_off" -> "I need Do Not Disturb access before I can turn DND off."
                    else -> "I need Do Not Disturb access before I can change DND."
                }
                CapabilityKey.WeatherCurrentLocation -> "Let me check if I can use your location for local weather."
                CapabilityKey.ContactLookup -> "I need contact access to find ${result.contextParams["contact"] ?: ""}."
                CapabilityKey.CalendarLookup -> if (result.skillName == "read_calendar_events") {
                    "I need calendar access to read your events."
                } else {
                    "I need calendar access to find important dates and birthdays."
                }
                else -> result.capabilityKey.requiredReply()
            }
            QuickActionEntity(
                userQuery = query,
                skillName = skillName,
                resultText = resultText,
                isSuccess = false,
            )
        }
        is SkillResult.UnknownSkill -> QuickActionEntity(
            userQuery = query,
            skillName = skillName,
            resultText = "Unknown skill: $skillName",
            isSuccess = false,
        )
        is SkillResult.ParseError -> QuickActionEntity(
            userQuery = query,
            skillName = skillName,
            resultText = "Parse error: ${result.reason}",
            isSuccess = false,
        )
    }

    private fun shouldRequestPhonePermission(result: SkillResult): Boolean {
        return result is SkillResult.CapabilityRequired &&
            result.capabilityKey == CapabilityKey.HandsFreeCalling
    }

    private fun shouldRequestDndAccess(result: SkillResult): Boolean {
        return result is SkillResult.CapabilityRequired &&
            result.capabilityKey == CapabilityKey.DoNotDisturbControl
    }

    private fun shouldRequestWriteSettingsAccess(result: SkillResult): Boolean {
        return result is SkillResult.CapabilityRequired &&
            result.capabilityKey == CapabilityKey.ModifySystemSettings
    }

    private fun shouldRequestWeatherLocationAccess(result: SkillResult): Boolean {
        return result is SkillResult.CapabilityRequired &&
            result.capabilityKey == CapabilityKey.WeatherCurrentLocation
    }

    private fun shouldRequestContactPermission(result: SkillResult): Boolean {
        return result is SkillResult.CapabilityRequired &&
            result.capabilityKey == CapabilityKey.ContactLookup
    }

    private fun shouldRequestCalendarPermission(result: SkillResult): Boolean {
        return result is SkillResult.CapabilityRequired &&
            result.capabilityKey == CapabilityKey.CalendarLookup
    }

    private fun shouldRequestMicrophoneAccess(result: SkillResult): Boolean {
        return result is SkillResult.CapabilityRequired &&
            result.capabilityKey == CapabilityKey.VoiceInput
    }

    private fun ownsVoiceCapture(mode: VoiceCaptureMode, captureSessionId: Long): Boolean =
        actionsVoiceSessionId == captureSessionId &&
            when (val state = _voiceCaptureState.value) {
                is VoiceCaptureState.Preparing -> state.mode == mode
                is VoiceCaptureState.Listening -> state.mode == mode
                is VoiceCaptureState.Processing -> state.mode == mode
                VoiceCaptureState.Idle -> false
            }


    /** #3127: the call to run when the words of a failed capture are a call for help. The capture then goes no further (#2877). */
    private fun cutCallForHelp(heard: String): QuickIntentRouter.MatchedIntent? =
        quickIntentRouter.emergencyCallInCutWords(heard, answerTo = _pendingSlot.value?.request?.missingSlot?.name)

    /**
     * #3127: the recogniser failed after it had recognised [heard]. A command goes into the Quick Action sheet for the user
     * to check and send; it never runs by itself, because the words may be cut off. The exception is an explicit call for help
     * ("call 111"): it opens the dialler, never a contact or a direct call. Returns false for the answer to a question, which is asked again as before.
     */
    private fun handleHeardText(mode: VoiceCaptureMode, heard: String): Boolean {
        cutCallForHelp(heard)?.let { call ->
            _voiceCaptureState.value = VoiceCaptureState.Processing(mode, heard)
            executeActionInternal(heard, InputMode.Voice, replayOfPlaceQuestion = false, cutCall = call)
            return true
        }
        if (mode != VoiceCaptureMode.Command) return false
        Log.d(TAG, "ActionsViewModel: no match after a partial, text kept for the user (len=${heard.length})")
        _voiceCaptureState.value = VoiceCaptureState.Idle
        _events.tryEmit(UiEvent.EditHeardCommand(heard))
        speakForVoice(InputMode.Voice, HEARD_TEXT_NOTICE)
        return true
    }

    /**
     * A capture that ended without a usable answer: the slot or place re-ask, the command re-prompt, or the error.
     * [message] is the error shown when nothing re-prompts. The reopened mic's echo of a re-ask lands here too (#2508).
     */
    private fun onVoiceCaptureSilence(
        mode: VoiceCaptureMode,
        message: String,
        handedOff: Boolean,
        retryable: Boolean,
        deadline: Boolean,
    ) {
        when (mode) {
            VoiceCaptureMode.SlotReply -> {
                if (pendingPlaceQuestion != null) {
                    onPlaceQuestionVoiceError(noRetry = !retryable)
                    return
                }
                val pending = _pendingSlot.value
                if (pending != null && retryable) {
                    // #2413: a silent miss counts against the slot's cap, shared with its typed misses,
                    // whichever input opened the sheet.
                    val reask = pending.request.withMiss()?.let(CancelClockQuestion::quietIfLocked)
                    if (reask == null) {
                        Log.d(TAG, "ActionsViewModel: slot-reply silence past the cap, question left")
                        endOpenQuestion(pending.originalQuery, SLOT_LEFT_REPLY, InputMode.Voice)
                        return
                    }
                    Log.d(
                        TAG,
                        "ActionsViewModel: slot-reply voice error — re-ask ${reask.misses}/$SLOT_REPLY_MAX_VOICE_RETRIES",
                    )
                    _voiceCaptureState.value = VoiceCaptureState.Idle
                    _pendingSlot.value = pending.copy(request = reask, primeId = ++slotPrimeSeq)
                    // #2416: one apology, even when the question already carries one from a non-answer.
                    val retryPrompt = withRetryApology(reask.promptMessage)
                    // Re-arm so the existing SpeakingStopped handler restarts the mic. Only a sheet opened by
                    // voice has a mic to restart; a sheet opened by typing must not leave the flag set.
                    setSlotReplyAutoRearmArmed(
                        pending.inputMode == InputMode.Voice && spokenResponsesEnabled,
                        "slotReplyVoiceRetry",
                    )
                    // Flip pronouns on user slot values only — keep the "Sorry, I didn't
                    // catch that." lead-in and template framing literal (see #1012 RCA).
                    val spokenRetry = buildSpokenSlotPrompt(
                        reask,
                        prefix = retryApologyPrefix(reask.promptMessage),
                    )
                    expectedSlotPromptSpeech = spokenRetry
                    _slotPromptPlaybackStarted.value = false
                    // #2508: the reopened mic's echo of this re-ask is silence.
                    // #2508: free-text message bodies are never echo-guarded.
                    reaskEchoPrompt = spokenRetry.takeUnless { slotSkipsEchoGuard(reask.missingSlot.name) }
                    speakForVoice(InputMode.Voice, retryPrompt, spokenOverride = spokenRetry)
                } else {
                    // Not retryable (handed off or a deadline), or no slot active: keep the slot visible.
                    Log.d(
                        TAG,
                        "ActionsViewModel: slot-reply voice error — no retry (handedOff=$handedOff), " +
                            "waiting for manual input",
                    )
                    _voiceCaptureState.value = VoiceCaptureState.Idle
                    if (handedOff || deadline) _error.value = message
                    setSlotReplyAutoRearmArmed(false, "slotReplyVoiceRetryExhausted")
                }
            }
            VoiceCaptureMode.Command -> {
                if (commandVoiceRetryCount < COMMAND_MAX_VOICE_RETRIES && retryable) {
                    commandVoiceRetryCount++
                    Log.d(
                        TAG,
                        "ActionsViewModel: command voice error — retry " +
                            "$commandVoiceRetryCount/$COMMAND_MAX_VOICE_RETRIES",
                    )
                    _voiceCaptureState.value = VoiceCaptureState.Idle
                    // The mic reopens only after the re-prompt has played (#2241): speak() may return as
                    // soon as the engine queues it. A prompt that never starts, or spoken responses off,
                    // leaves the mic closed and the error visible (#2078, #2241).
                    // The prompt is a new reply: a cancelled earlier reply must not hide its SpeechStarted.
                    voiceSpeechCancelled = false
                    clearCancelledSpeech()
                    pendingVoiceSpeechJob = viewModelScope.launch {
                        val played = if (spokenResponsesEnabled) {
                            pendingSpeechText = COMMAND_RETRY_PROMPT
                            voiceOutputController.speakRetryPrompt(COMMAND_RETRY_PROMPT)
                        } else {
                            false
                        }
                        // The retry is no longer pending once it reopens the mic; clear it first so
                        // the mic's own speech cancel does not journal a skipped re-prompt.
                        pendingVoiceRetryJob = null
                        if (played) {
                            // #2508: the reopened mic waits a moment after the re-prompt; its echo is silence.
                            reaskEchoPrompt = COMMAND_RETRY_PROMPT
                            delay(REASK_CAPTURE_DELAY_MS)
                            startVoiceCapture(VoiceCaptureMode.Command, userInitiated = false)
                        } else {
                            if (spokenResponsesEnabled) {
                                JandalEvents.record(
                                    "voice",
                                    "reprompt_skip",
                                    "reason" to RepromptSkipReason.NOT_SPOKEN,
                                )
                            }
                            _error.value = message
                        }
                    }.also { pendingVoiceRetryJob = it }
                } else {
                    _voiceCaptureState.value = VoiceCaptureState.Idle
                    _error.value = message
                }
            }
            VoiceCaptureMode.AlertCommand, VoiceCaptureMode.Dictation -> {
                _voiceCaptureState.value = VoiceCaptureState.Idle
                _error.value = message
            }
        }
    }

    /**
     * The controller mode for a slot-reply capture (#2585). A pending time or duration slot is captured as Command, so
     * the timer mishear rules run as they do in chat ([chatCaptureModeFor]). Any other slot, or a place question, is
     * SlotReply.
     */
    private fun slotReplyControllerMode(): VoiceCaptureMode =
        _pendingSlot.value?.request?.missingSlot?.name
            ?.let { chatCaptureModeFor(pendingSlot = it, placeDidYouMeanPending = false) }
            ?: VoiceCaptureMode.SlotReply

    /**
     * The screen's mode for a controller event (#2585). A Command event while a slot reply is open is that reply, so it
     * goes to the slot and not to a new command. Every other event keeps its mode.
     */
    private fun screenCaptureMode(eventMode: VoiceCaptureMode): VoiceCaptureMode {
        if (eventMode != VoiceCaptureMode.Command) return eventMode
        val screenMode = when (val state = _voiceCaptureState.value) {
            is VoiceCaptureState.Preparing -> state.mode
            is VoiceCaptureState.Listening -> state.mode
            is VoiceCaptureState.Processing -> state.mode
            VoiceCaptureState.Idle -> return eventMode
        }
        return if (screenMode == VoiceCaptureMode.SlotReply) VoiceCaptureMode.SlotReply else eventMode
    }

    /**
     * Opens the mic for [mode]. [userInitiated] = false marks an automatic start (command retry,
     * slot-reply re-arm, slot sheet safety net), which is refused while [backgroundPaused] (#1918).
     */
    private fun startVoiceCapture(
        mode: VoiceCaptureMode,
        userInitiated: Boolean,
        interruptPlayback: Boolean = true,
    ) {
        if (!userInitiated && backgroundPaused) {
            Log.d(TAG, "ActionsViewModel: automatic startVoiceCapture mode=$mode skipped, screen background-paused")
            JandalEvents.record("voice", "reprompt_skip", "reason" to RepromptSkipReason.BACKGROUND_PAUSED)
            return
        }
        Log.d(
            TAG,
            "ActionsViewModel: startVoiceCapture mode=$mode userInitiated=$userInitiated " +
                "interruptPlayback=$interruptPlayback pendingSlot=${_pendingSlot.value != null}",
        )
        cancelPendingVoiceSlotReplyRestart()
        cancelPendingVoiceSpeech()
        if (userInitiated) {
            reaskEchoPrompt = null
        } else if (mode == VoiceCaptureMode.SlotReply && reaskEchoPrompt == null) {
            // #3421: "Shall I cancel it?" ends in a yes, so its echo is guarded in the first capture too, not only after a re-ask.
            reaskEchoPrompt = _pendingSlot.value?.request?.takeIf { it.missingSlot.name == CANCEL_CLOCK_SLOT }?.promptMessage
        }
        _error.value = null
        if (interruptPlayback) {
            stopAllVoiceOutput(SpeechStopReason.USER)
        }
        // #1850: one hint use per user tap. Automatic starts (command retry, slot re-arm, safety
        // net) reuse the tap's capture flow and must not count as a new use.
        if (userInitiated) {
            viewModelScope.launch {
                val uses = voiceInputPreferences.recordMicUseStarted()
                _micHintVisible.value = com.kernel.ai.core.voice.MicHintPolicy.shouldShowHint(uses)
            }
        }
        val attemptId = ++actionsVoiceAttemptId
        actionsVoiceStartJob?.cancel()
        actionsVoiceStartJob = null
        unbindActionsVoiceSession()
        actionsVoiceAwaitingFinal = false
        _voiceCaptureState.value = VoiceCaptureState.Preparing(mode)
        val controllerMode = if (mode == VoiceCaptureMode.SlotReply) slotReplyControllerMode() else mode
        // #2944: a re-listen is the request's retry, so a stall in it ends with the error and never hands off. Command
        // retries are counted before the restart; a slot or place re-ask follows a miss (misses > 0).
        val isRetry = when (mode) {
            VoiceCaptureMode.Command -> commandVoiceRetryCount > 0
            VoiceCaptureMode.SlotReply ->
                (_pendingSlot.value?.request?.misses ?: 0) > 0 || (pendingPlaceQuestion?.misses ?: 0) > 0
            else -> false
        }
        // #2877: the answer is the user's own words, so a partial that was still growing never stands in for it.
        val isFreeText = mode == VoiceCaptureMode.SlotReply &&
            _pendingSlot.value?.request?.let { isFreeTextAnswer(it.intentName, it.missingSlot.name) } == true
        actionsVoiceStartJob = viewModelScope.launch {
            when (
                val result = withVoiceRetryAttempt(isRetry) {
                    withFreeTextAnswer(isFreeText) {
                        voiceInputController.startListening(controllerMode) { sessionId ->
                            bindActionsVoiceSession(sessionId, mode, attemptId)
                        }
                    }
                }
            ) {
                is VoiceInputStartResult.Started -> {
                    if (attemptId == actionsVoiceAttemptId) {
                        actionsVoiceStartJob = null
                        Log.d(TAG, "ActionsViewModel: voiceInputController.startListening started mode=$mode")
                        if (_voiceCaptureState.value == VoiceCaptureState.Preparing(mode)) {
                            _voiceCaptureState.value = VoiceCaptureState.Listening(mode)
                        }
                    }
                }
                is VoiceInputStartResult.Unavailable -> {
                    if (attemptId == actionsVoiceAttemptId) {
                        actionsVoiceStartJob = null
                        Log.w(TAG, "ActionsViewModel: voiceInputController.startListening unavailable mode=$mode message=${result.message}")
                        unbindActionsVoiceSession()
                        actionsVoiceAwaitingFinal = false
                        _voiceCaptureState.value = VoiceCaptureState.Idle
                        _error.value = result.message
                        _voiceRefusal.value = result.recovery?.let { VoiceRefusal(result.message, it) }
                    }
                }
                is VoiceInputStartResult.Cancelled ->
                    finishCancelledVoiceStart(mode, attemptId, result.captureSessionId)
            }
        }
    }

    private fun speakForVoice(
        inputMode: InputMode,
        text: String,
        delayMs: Long = 0L,
        spokenOverride: String? = null,
        userValues: Collection<String> = emptyList(),
        holdSeq: Int = InferenceGenerationService.NO_HANDOFF,
    ): Boolean {
        if (inputMode != InputMode.Voice) return false
        if (!spokenResponsesEnabled) return false
        val reply = spokenOverride?.takeIf { it.isNotBlank() }
            ?: normaliseUserValuesForTts(toSpokenSummary(text), userValues)
        if (reply.isBlank()) return false
        // #3421: that the alarm is still on is said before the reply to the words that ended the question.
        val note = stillOnNote
        stillOnNote = null
        val summary = if (note == null) reply else "$note $reply"
        if (note != null && expectedSlotPromptSpeech == reply) expectedSlotPromptSpeech = summary
        cancelPendingVoiceSlotReplyRestart()
        if (_speakingActionId.value != null) stopAllVoiceOutput(SpeechStopReason.NEW_REPLY)
        cancelPendingVoiceSpeech()
        // A new reply supersedes the cancellation, so its SpeakingStarted events count again.
        voiceSpeechCancelled = false
        clearCancelledSpeech()
        // A slot prompt must be spoken as one utterance: the slot-reply mic re-arm only trusts a
        // SpeakingStarted whose text equals expectedSlotPromptSpeech, and Android TTS streaming
        // reports the first (re-normalised) chunk instead. Slot prompts are one short question,
        // so chunking would gain nothing.
        val isSlotPrompt = summary == expectedSlotPromptSpeech
        if (isSlotPrompt && shouldAutoStartVoiceSlotReply) armSlotPromptWatchdog(SLOT_PROMPT_START_TIMEOUT_MS)
        // A spoken local answer keeps the quick action's hold until its speech stops or fails (#2000). It is taken here,
        // before the launch, so the service is still held when the speech starts.
        if (holdSeq != InferenceGenerationService.NO_HANDOFF) holdAnswerSpeech(holdSeq)
        pendingVoiceSpeechJob = viewModelScope.launch {
            if (delayMs > 0) delay(delayMs)
            if (!spokenResponsesEnabled) {
                endAnswerSpeechHold()
                return@launch
            }
            pendingSpeechText = summary
            // Other replies go sentence by sentence, so long ones (e.g. weather) start sooner.
            val speechJob = currentCoroutineContext()[Job]
            val result = try {
                if (isSlotPrompt) slotQuestionSpeechJob = speechJob else chunkedVoiceSpeechJob = speechJob
                if (isSlotPrompt) {
                    voiceOutputController.speak(VoiceSpeakRequest(text = summary))
                } else {
                    speakInSentenceChunks(voiceOutputController, summary)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "ActionsViewModel: chunked speech failed to start", e)
                VoiceOutputResult.Unavailable("Voice playback failed to start.")
            } finally {
                // Identity check: a cancelled reply's finally must not clear the flag that
                // now belongs to the reply that replaced it.
                if (chunkedVoiceSpeechJob === speechJob) chunkedVoiceSpeechJob = null
            }
            when (result) {
                is VoiceOutputResult.Spoken -> Unit
                is VoiceOutputResult.Unavailable -> {
                    _error.value = result.message
                    handoffSpeechSurvivesNavigation = false
                    endAnswerSpeechHold()
                }
            }
        }
        return holdSeq != InferenceGenerationService.NO_HANDOFF
    }

    private fun cancelPendingVoiceSlotReplyRestart() {
        pendingVoiceSlotReplyRestartJob?.cancel()
        pendingVoiceSlotReplyRestartJob = null
        cancelSlotPromptWatchdog()
    }

    private fun scheduleSlotReplyRearm() {
        cancelPendingVoiceSlotReplyRestart()
        pendingVoiceSlotReplyRestartJob = viewModelScope.launch {
            delay(SLOT_REPLY_REARM_DELAY_MS)
            if (
                !awaitingVoiceReply() ||
                _voiceCaptureState.value != VoiceCaptureState.Idle
            ) return@launch
            if (backgroundPaused) return@launch
            startVoiceCapture(
                mode = VoiceCaptureMode.SlotReply,
                userInitiated = false,
                interruptPlayback = false,
            )
        }
    }

    private fun armSlotPromptWatchdog(timeoutMs: Long) {
        slotPromptWatchdogJob?.cancel()
        slotPromptWatchdogJob = viewModelScope.launch {
            delay(timeoutMs)
            onSlotPromptWatchdog()
        }
    }

    private fun cancelSlotPromptWatchdog() {
        slotPromptWatchdogJob?.cancel()
        slotPromptWatchdogJob = null
    }

    /** Ends a capture that never sends a terminal event (#2078). The controller's own bounds fire first. */
    private fun armCaptureDeadline(sessionId: Long) {
        captureDeadlineJob?.cancel()
        captureDeadlineJob = viewModelScope.launch {
            delay(CAPTURE_UI_DEADLINE_MS)
            onCaptureDeadline(sessionId)
        }
    }

    private fun cancelCaptureDeadline() {
        captureDeadlineJob?.cancel()
        captureDeadlineJob = null
    }

    private fun onCaptureDeadline(sessionId: Long) {
        captureDeadlineJob = null
        if (actionsVoiceSessionId != sessionId) return
        if (_voiceCaptureState.value !is VoiceCaptureState.Listening &&
            _voiceCaptureState.value !is VoiceCaptureState.Processing
        ) {
            return
        }
        Log.w(TAG, "ActionsViewModel: capture $sessionId has no terminal event; ending it at the UI deadline")
        JandalEvents.record("voice", "stt_error", "category" to SttFailure.CAPTURE_TIMEOUT)
        clearActionsVoiceCapture(discard = true)
        _error.value = "Voice input took too long. Try again."
    }

    /** True when a SpeakingStarted text is the pending slot question, raw or as the engine speaks it (#2082). */
    private fun isSlotPromptStart(text: String): Boolean {
        val expected = expectedSlotPromptSpeech ?: return false
        return text == expected || text == SpeechCardText.speakable(expected)
    }

    /** True when a SpeakingStarted text is a slot question: the exact prompt, or a rephrase while its speech job runs. */
    private fun isSlotQuestionStart(text: String): Boolean =
        isSlotPromptStart(text) || (expectedSlotPromptSpeech != null && slotQuestionSpeechJob?.isActive == true)

    /** Punctuation-insensitive form of speech text: engines add or drop terminal punctuation on a first chunk (#2240). */
    private fun speechKey(text: String): String = normalizeChatTextForSpeech(text).trim().trimEnd('.', '!', '?', ',', ' ')

    /**
     * True when [text] is speech of [reply] as the engine reports it: a leading part of the reply, at least
     * [CANCELLED_MATCH_MIN_CHARS] long (the whole reply when it is shorter). A short foreign start never matches (#2240).
     */
    private fun isSpeechStartOf(text: String, reply: String): Boolean {
        val key = speechKey(text)
        if (key.isEmpty()) return false
        return listOf(reply, SpeechCardText.speakable(reply)).any { replyForm ->
            val replyKey = speechKey(replyForm)
            key.length >= minOf(CANCELLED_MATCH_MIN_CHARS, replyKey.length) && replyKey.startsWith(key)
        }
    }

    /** True when a SpeakingStarted text is the cancelled reply's own late speech (#2240). */
    private fun isCancelledStart(text: String): Boolean {
        val reply = cancelledSpeechText ?: return false
        return isSpeechStartOf(text, reply)
    }

    /** Makes [text] the cancelled reply's identity for [CANCELLED_SPEECH_TTL_MS]; a later cancel replaces it. */
    private fun setCancelledSpeech(text: String) {
        cancelledSpeechText = text
        cancelledSpeechExpiryJob?.cancel()
        cancelledSpeechExpiryJob = viewModelScope.launch {
            delay(CANCELLED_SPEECH_TTL_MS)
            cancelledSpeechText = null
            cancelledSpeechExpiryJob = null
        }
    }

    private fun clearCancelledSpeech() {
        cancelledSpeechExpiryJob?.cancel()
        cancelledSpeechExpiryJob = null
        cancelledSpeechText = null
    }

    private fun onSlotPromptPlaybackStarted() {
        _slotPromptPlaybackStarted.value = true
        Log.d(TAG, "ActionsViewModel: slot prompt playback started")
        armSlotPromptWatchdog(SLOT_PROMPT_PLAYBACK_SAFETY_MS)
    }

    /**
     * Slot-question playback watchdog (#2082), owned here rather than by the sheet's composition. Playback that never
     * starts is re-asked once, then the mic stays closed: it must not open on a question the user did not hear (#2078).
     * Playback that started but never stopped opens the mic through the existing fallback.
     */
    private fun onSlotPromptWatchdog() {
        slotPromptWatchdogJob = null
        if (_pendingSlot.value?.inputMode != InputMode.Voice || !shouldAutoStartVoiceSlotReply) return
        if (_voiceCaptureState.value != VoiceCaptureState.Idle || backgroundPaused) return
        val question = expectedSlotPromptSpeech ?: return
        if (!_slotPromptPlaybackStarted.value) {
            if (slotPromptWatchdogRespeaks < 1) {
                slotPromptWatchdogRespeaks++
                Log.w(TAG, "ActionsViewModel: slot question never started; re-asking once")
                speakForVoice(InputMode.Voice, question, spokenOverride = question)
                return
            }
            Log.w(TAG, "ActionsViewModel: slot question never started after a re-ask; mic stays closed")
            JandalEvents.record("voice", "reprompt_skip", "reason" to RepromptSkipReason.NOT_SPOKEN)
            setSlotReplyAutoRearmArmed(false, "slotQuestionNeverStarted")
            clearExpectedSlotPromptSpeech()
            return
        }
        Log.w(TAG, "ActionsViewModel: slot question playback stalled; opening slot mic")
        startAutoVoiceSlotReply()
    }

    private fun setSlotReplyAutoRearmArmed(armed: Boolean, reason: String) {
        Log.d(TAG, "ActionsViewModel: setSlotReplyAutoRearmArmed armed=$armed reason=$reason")
        shouldAutoStartVoiceSlotReply = armed
        _slotReplyAutoRearmArmed.value = armed
    }

    private fun clearExpectedSlotPromptSpeech() {
        expectedSlotPromptSpeech = null
        _slotPromptPlaybackStarted.value = false
        slotPromptWatchdogRespeaks = 0
        cancelSlotPromptWatchdog()
    }

    private fun cancelPendingVoiceSpeech() {
        // Only a retry still waiting to reopen the mic is a skipped re-prompt. A finished reply is not.
        if (pendingVoiceRetryJob?.isActive == true) {
            JandalEvents.record("voice", "reprompt_skip", "reason" to RepromptSkipReason.PENDING_CANCELLED)
        }
        pendingVoiceRetryJob = null
        pendingVoiceSpeechJob?.cancel()
        pendingVoiceSpeechJob = null
        handoffSpeechSurvivesNavigation = false
        endAnswerSpeechHold()
        voiceSpeechCancelled = true
        // A cancel with no reply pending keeps the identity of the earlier cancelled reply. Only a reply whose start was
        // not yet reported has an identity: a started reply is stopped by stop() and needs no late-start match (#2240).
        pendingSpeechText?.let { setCancelledSpeech(it) }
        pendingSpeechText = null
        if (chunkedVoiceSpeechJob != null) {
            chunkedVoiceSpeechJob = null
            // The user moved on mid-reply, so sentence chunks would keep speaking over the new
            // interaction while still queuing (Inflect: while playing). stop() halts them; Inflect
            // emits no SpeakingStopped after stop(), so the playback state is reset here as well.
            stopAllVoiceOutput()
            _voicePlaybackState.value = VoicePlaybackState.Idle
        }
    }

    private fun shouldSuppressDuplicateVoiceCommand(query: String, nowMs: Long = System.nanoTime() / 1_000_000L): Boolean {
        val isDuplicate =
            recentVoiceCommand == query &&
                nowMs - recentVoiceCommandAtMs < VOICE_COMMAND_DUPLICATE_WINDOW_MS
        recentVoiceCommand = query
        recentVoiceCommandAtMs = nowMs
        return isDuplicate
    }

    /**
     * Builds the spoken form of a slot-fill prompt. The pronoun flip (first→second person) is
     * applied ONLY to the interpolated user-supplied slot values (e.g. item="call my mum" →
     * "call your mum"), never to the assistant-authored template framing. Applying the blanket
     * [normalisePronounsForTts] to the whole prompt corrupted the framing's own pronouns
     * (e.g. "should I remind you" → "should you remind you"). An optional [prefix] (such as the
     * "Sorry, I didn't catch that." retry lead-in) is kept literal for the same reason.
     */
    private fun buildSpokenSlotPrompt(request: PendingSlotRequest, prefix: String = ""): String {
        val interpolated = request.existingParams.entries.fold(request.missingSlot.promptTemplate) { acc, (key, value) ->
            acc.replace("{$key}", normalisePronounsForTts(value))
        }
        return toSpokenSummary((prefix + interpolated).trim())
    }

    /**
     * Applies [normalisePronounsForTts] only to known user-supplied values embedded in
     * assistant-authored result text, keeping the surrounding framing literal (#1454).
     * Mirrors [buildSpokenSlotPrompt]: user-originated phrases such as "my wife" are echoed
     * naturally as "your wife", while Jandal-authored first-person text ("I couldn't find
     * that location…") is spoken verbatim.
     */
    private fun normaliseUserValuesForTts(text: String, userValues: Collection<String>): String =
        userValues.fold(text) { acc, value ->
            if (value.isBlank()) acc else acc.replace(value, normalisePronounsForTts(value))
        }

    /**
     * Speech for a recovery failure that offers in-app actions. The in-app path is spoken as words
     * ("Settings, People and Contacts"), not as a symbol, and user-supplied values get the same
     * first→second person flip as slot prompts.
     */
    private fun spokenRecoveryText(text: String, userValues: Collection<String>): String =
        normaliseUserValuesForTts(text, userValues)
            .replace(" → ", ", ")
            .replace(" & ", " and ")

    private fun toSpokenSummary(text: String): String {
        val normalized = text.lineSequence()
            .map(String::trim)
            .filter(String::isNotBlank)
            .joinToString(" ")
        val lowered = normalized.lowercase()
        return when {
            lowered.startsWith("action failed:") -> "That action failed. Check the action history for details."
            lowered.startsWith("unknown skill:") -> "That action isn't available yet."
            lowered.startsWith("parse error:") -> "I couldn't understand that action."
            else -> normalized.take(180)
        }
    }

    private fun normalizeVoiceCommand(text: String): String =
        VoiceCommandNormalizer.normalize(text) { Log.d(TAG, "ActionsViewModel: $it") }

    private fun normalizeVoiceSlotReply(text: String, slotName: String): String {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return trimmed
        // "Nine eleven" is 911 here, not 20.
        if (slotName == "contact" && quickIntentRouter.isEmergencyCall("call $trimmed")) return trimmed
        val normalized = if (looksLikeNumericSlot(slotName) || VoiceCommandNormalizer.looksLikeStandaloneNumberPhrase(trimmed)) {
            VoiceCommandNormalizer.normalizeSpokenNumbers(trimmed)
        } else {
            trimmed
        }
        return normalizeSlotReply(normalized, slotName)
    }

    private fun looksLikeNumericSlot(slotName: String): Boolean {
        val normalized = slotName.lowercase()
        return listOf(
            "time", "hour", "minute", "second", "day", "days", "week", "month", "year",
            "duration", "count", "number", "qty", "quantity", "amount", "percent",
            "percentage", "level", "volume", "brightness",
        ).any { normalized.contains(it) }
    }

    private companion object {
        const val HANDOFF_TO_MODEL = "Sending to Jandal for processing…"

        /** #2990: the saves that run here before the rest of the words go to chat. */
        val NOTE_INTENTS = setOf("save_memory", "create_note", "save_important_date", "add_to_list")

        /** #2673: how long a hand-off waits for the Actions screen to collect it (well inside the 45 s hold). */
        const val LOCKED_NAVIGATION_COLLECTOR_WAIT_MS = 10_000L
    }
}

/**
 * Quick Actions card text for a failed skill. A set [SkillResult.Failure.technicalDetail] means
 * [SkillResult.Failure.error] is already a complete reply, so no "Action failed:" prefix is added.
 */
internal fun failureCardText(result: SkillResult.Failure): String = when {
    // Recovery failures name the contact in `error`; history keeps a name-free line, never the diagnostic.
    result.actions.isNotEmpty() -> "Tap below to sort it."
    result.technicalDetail != null || result.error == UnknownIntentReplies.GENERIC_REPLY -> result.error
    else -> "Action failed: ${result.error}"
}
