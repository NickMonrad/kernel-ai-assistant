package com.kernel.ai.feature.chat

import android.Manifest
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.kernel.ai.core.inference.ContextWindowManager
import com.kernel.ai.core.inference.ThinkingChoice
import com.kernel.ai.core.inference.thinkingCapState
import com.kernel.ai.core.inference.ThinkingPlan
import com.kernel.ai.core.inference.chooseThinkingPlan
import com.kernel.ai.core.inference.ReplayBudgetMode
import com.kernel.ai.core.inference.exchangeReplayTokens
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.inference.diagnostics.GenerationOutcome
import com.kernel.ai.core.inference.diagnostics.GenerationStage
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.inference.BackgroundStartRefusedException
import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.inference.BORING_AI_SYSTEM_PROMPT
import com.kernel.ai.core.inference.BORING_MINIMAL_SYSTEM_PROMPT
import com.kernel.ai.core.inference.thermal.IdleThermalStatusSource
import com.kernel.ai.core.inference.thermal.ThermalGovernor
import com.kernel.ai.core.inference.thermal.ThermalTier
import com.kernel.ai.core.inference.ContextOverflowException
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.inference.HALF_JANDAL_SYSTEM_PROMPT
import com.kernel.ai.core.inference.IdentityTier
import com.kernel.ai.core.inference.Gemma4InitLock
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.InferenceException
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.LlmDispatcher
import com.kernel.ai.core.inference.MINIMAL_SYSTEM_PROMPT
import com.kernel.ai.core.inference.ModelCapabilities
import com.kernel.ai.core.inference.ModelConfig
import com.kernel.ai.core.inference.DEFAULT_MAX_TOKENS
import com.kernel.ai.core.inference.PersonaMode
import com.kernel.ai.core.inference.capabilities
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.DownloadSource
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.model.availability.GatedModelStatusRepository
import com.kernel.ai.core.model.availability.GatedModelStatus
import com.kernel.ai.core.model.availability.ConversationModelReadiness
import com.kernel.ai.core.inference.download.ModelDownloadManager
import com.kernel.ai.core.inference.hardware.HardwareTier
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.entity.ModelSettingsEntity
import com.kernel.ai.core.memory.repository.ConversationRepository
import com.kernel.ai.core.memory.turn.INTERRUPTED_TURN_NOTICE
import com.kernel.ai.core.memory.turn.LiveTurnRegistry
import com.kernel.ai.core.memory.turn.ProcessToken
import com.kernel.ai.core.memory.repository.ForgetState
import com.kernel.ai.core.memory.repository.ForgetUndo
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.ModelSettingsRepository
import com.kernel.ai.core.memory.repository.MealPlanSessionRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.usecase.EpisodicDistillationUseCase
import com.kernel.ai.core.memory.usecase.EpisodicSweepActivity
import com.kernel.ai.core.memory.usecase.summarySkippedForHeatLine
import com.kernel.ai.core.memory.prefs.ChatPreferences
import com.kernel.ai.core.skills.HelpReply
import com.kernel.ai.core.skills.AlarmChange
import com.kernel.ai.core.skills.AnaphoricListAddResolver
import com.kernel.ai.core.skills.AppLaunchIntents
import com.kernel.ai.core.skills.CalendarEventRequest
import com.kernel.ai.core.skills.ClockRequest
import com.kernel.ai.core.skills.ForgetUndoWords
import com.kernel.ai.core.skills.ForgetWording
import com.kernel.ai.core.skills.FramedTurnGate
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.LocalToolDiagnosticCapture
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.RemovalRuns
import com.kernel.ai.core.skills.StoredValueRecall
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillOutcomeEvents
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.skills.natives.UnknownIntentReplies
import com.kernel.ai.core.skills.natives.ForgetOutcome
import com.kernel.ai.core.skills.natives.ForgetMemoryMatcher
import com.kernel.ai.core.skills.natives.ForgetMemoryPending
import com.kernel.ai.core.skills.natives.ForgetMemoryReplies
import com.kernel.ai.core.inference.diagnostics.DebugVerboseLog
import com.kernel.ai.core.skills.OutsideContent
import com.kernel.ai.core.skills.StartedContact
import com.kernel.ai.core.skills.StartedContacts
import com.kernel.ai.core.skills.natives.StoredRequestTurns
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.natives.SAVE_NEEDS_NAME
import com.kernel.ai.core.skills.natives.SAVE_NOT_CLEAR
import com.kernel.ai.core.skills.natives.SAVE_NOT_SUPPORTED
import com.kernel.ai.core.skills.natives.SaveMemorySkill
import com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED
import com.kernel.ai.core.skills.natives.STATE_NOT_KEPT
import com.kernel.ai.core.skills.natives.UnaskedSecrets
import com.kernel.ai.core.skills.natives.SaveRequest
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.toSpokenSummary
import com.kernel.ai.core.skills.wikipediaVisibleResult
import com.kernel.ai.core.skills.natives.memorySearchReply
import com.kernel.ai.core.skills.natives.toVisibleMemorySearchResult
import com.kernel.ai.core.skills.natives.isPersonalMemoryRecallQuery
import com.kernel.ai.core.skills.natives.isCurrentConversationRecallQuery
import com.kernel.ai.core.skills.intent.IntentCandidate
import com.kernel.ai.core.skills.intent.PLACE_MISS_ENDED_REPLY
import com.kernel.ai.core.skills.intent.PendingPlaceDidYouMean
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanAnswer
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanReply
import com.kernel.ai.core.skills.intent.PlaceDidYouMeanSuggester
import com.kernel.ai.core.skills.intent.PlaceQuestionOffers
import com.kernel.ai.core.skills.intent.placeDidYouMeanQuestionWithin
import com.kernel.ai.core.skills.intent.shapedAfter
import com.kernel.ai.core.skills.intent.RecoveryResult
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SettingsAction
import com.kernel.ai.core.skills.SettingsDeepLink
import com.kernel.ai.core.skills.ToolPresentation
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.IntentRecoveryOrchestrator
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.intent.LockedActionPolicy
import com.kernel.ai.core.skills.intent.LockedActionReplies
import com.kernel.ai.core.skills.mealplan.MealPlannerActivity
import com.kernel.ai.core.skills.mealplan.MealPlannerActivityState
import com.kernel.ai.core.skills.mealplan.MealPlannerCoordinator
import com.kernel.ai.core.skills.mealplan.MealPlannerReply
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_ID
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_SLOT
import com.kernel.ai.core.skills.slot.ContactChoiceResolver
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SLOT_CANCELLED_REPLY
import com.kernel.ai.core.skills.slot.SLOT_LEFT_REPLY
import com.kernel.ai.core.skills.slot.SlotAnswers
import com.kernel.ai.core.skills.slot.SlotFillResult
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.skills.slot.isSlotCancelReply
import com.kernel.ai.core.skills.slot.isHerePlaceReply
import com.kernel.ai.core.skills.slot.isPlaceCancelReply
import com.kernel.ai.core.skills.slot.placeReplyRunsOtherCommand
import com.kernel.ai.core.skills.slot.mayBeOtherCommand
import com.kernel.ai.core.skills.slot.nextMissCount
import com.kernel.ai.core.skills.slot.withRetryApology
import com.kernel.ai.core.skills.mealplan.MealPlannerSuggestion
import com.kernel.ai.core.skills.mealplan.MealPlannerSuggestionComposeMode
import com.kernel.ai.core.permissions.DenialOutcome
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.permissions.APP_PERMISSIONS_DESTINATION
import com.kernel.ai.core.permissions.repairsInAppPermissions
import com.kernel.ai.core.permissions.requiredReply
import com.kernel.ai.core.permissions.PermissionDenialClassifier
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputEngine
import com.kernel.ai.core.voice.VoiceSpeakRequest
import com.kernel.ai.core.voice.speakRetryPrompt
import com.kernel.ai.core.voice.withFreeTextAnswer
import com.kernel.ai.core.voice.withVoiceRetryAttempt
import com.kernel.ai.core.voice.REASK_CAPTURE_DELAY_MS
import com.kernel.ai.core.voice.isRetryPromptEcho
import com.kernel.ai.core.voice.slotSkipsEchoGuard
import com.kernel.ai.core.voice.SpeechStopCoordinator
import com.kernel.ai.core.voice.SpeechStopReason
import com.kernel.ai.core.voice.stopFor
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.StartListeningCueContext
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.google.ai.edge.litertlm.ToolProvider
import com.kernel.ai.feature.chat.model.ChatMessage
import com.kernel.ai.feature.chat.model.ChatUiState
import com.kernel.ai.feature.chat.model.ChatUiState.ModelDownloadProgress
import com.kernel.ai.feature.chat.model.ToolCallInfo
import com.kernel.ai.feature.chat.model.toJsonString
import com.kernel.ai.feature.chat.model.toolCallInfoFromJson
import com.kernel.ai.core.voice.VoiceCaptureMode
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceInputEvent
import com.kernel.ai.core.voice.VoiceInputStartResult
import com.kernel.ai.core.voice.VoiceRecovery
import com.kernel.ai.core.voice.VoiceRefusal
import com.kernel.ai.core.voice.recoveryFor
import com.kernel.ai.core.voice.startListening
import com.kernel.ai.core.voice.stopListening
import com.kernel.ai.core.voice.cancelListening
import com.kernel.ai.core.voice.handOffBlocksRetry
import com.kernel.ai.core.voice.latestNoticeFor
import com.kernel.ai.core.voice.noticesFor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

private const val TAG = "KernelAI"
// Covers the 60s GPU attempt, CPU fallback, and cleanup; foreground and lock waits are excluded.
internal const val MODEL_INITIALIZATION_WATCHDOG_MS = 150_000L

/** Longest wait for a finishing chunk before the heat notice is spoken anyway (#2579). */
internal const val THERMAL_DRAIN_WAIT_MS = 15_000L

/** Shown when heat ends a reply (#2324). */
internal const val THERMAL_CRITICAL_NOTICE = "Your phone is too hot, so Jandal has paused. Try again when it cools down."
private const val SAFE_RUN_INTENT_TEST_PREFIX = "__orchtest:safe_run_intent:"
/** Router intents that save something the user said. When one fails, the user's message is the only copy (#2988). */
private val SAVE_INTENTS = setOf("save_memory", "save_important_date")

/** The question before the messages of a forget are deleted (#2939). Only this chat answers it; it is not a skill's intent. */
private const val DELETE_MESSAGES = "delete_forgotten_messages"
private const val DELETE_ASKED_AT = "asked_at"

/** #2939: the forget intents. Their replies are forget commands, and a confirm refreshes the chat's forget state. */
private val FORGET_INTENTS = setOf("forget_memory", "confirm_forget_memory", "undo_forget")
private const val LOAD_SKILL_ABORT_REPLAY_PROBE_COMMAND = "__orchtest:load_skill_abort_replay"
private const val LOAD_SKILL_NATIVE_CONTINUATION_PROBE_COMMAND = "__orchtest:load_skill_native_continuation"
private const val LOAD_SKILL_NATIVE_CONTINUATION_PROBE_USER_TEXT =
    "Run the load_skill native continuation probe."
private const val LOAD_SKILL_ABORT_REPLAY_PROBE_USER_TEXT = "Run the load_skill abort replay probe."
private const val LOAD_SKILL_ABORT_REPLAY_PROBE_FOLLOW_UP = "Explain why shadows form in one sentence."

/** Stop phrases that terminate the back-and-forth voice loop (#754). */
private val STOP_PHRASES = setOf("stop", "cancel", "done", "that's all", "thats all", "exit", "quit")
/** How long a voice reply waits for the Actions hand-off line to stop before it speaks anyway (#2290). */
private const val HANDOFF_ACK_WAIT_MS = 6_000L
/** #2682 round 7 (H1): the initial query this nav entry last submitted. A replay of the same text is skipped. */
private const val STATE_INITIAL_QUERY_USED = "initialQueryUsed"
/** #3389: nav argument: the initial query goes on in an existing chat, with its history. */
private const val STATE_CARRY_ON = "carryOn"
/** #3389: the chat's last message when it opened to go on. The same words after it are this query, already saved. */
private const val STATE_CARRY_ON_AFTER = "carryOnAfter"

/** The error a silent re-ask capture reports when the reopened mic heard only Jandal's own prompt (#2508). */
private const val ECHO_CAPTURE_MESSAGE = "No speech heard. Try again."

/** A chat turn this ViewModel is running: its conversation and the stop request its user may make (#2389). */
private class LiveTurn(val convId: String, val cancellationRequest: AtomicBoolean) {
    /**
     * #2988: false once the turn indexed something, or ended without a real answer. Otherwise chat left the whole exchange
     * out of the index, so the user's message is stored as left out too.
     */
    @Volatile var leavesUserMessageOut = true
}

/**
 * Runs [block] to completion even after the turn's viewModelScope is cancelled, so the in-flight marker is always ended
 * (#2389). Unconfined: the Room call suspends onto Room's own executor, so nothing blocks the caller's thread.
 */
@OptIn(DelicateCoroutinesApi::class)
private fun launchOutlivingTurn(block: suspend CoroutineScope.() -> Unit) {
    GlobalScope.launch(Dispatchers.Unconfined + NonCancellable, block = block)
}

internal fun shouldWaitForAppForegroundAfterEviction(currentState: Lifecycle.State): Boolean =
    currentState < Lifecycle.State.STARTED

/**
 * Runs the auto-title job on the main thread, so it reads and writes ViewModel state where that state lives. It is not
 * tied to the ViewModel's scope, so leaving the chat does not cancel it (#2499).
 */
@OptIn(DelicateCoroutinesApi::class)
private fun launchOutlivingTitle(block: suspend CoroutineScope.() -> Unit) {
    GlobalScope.launch(Dispatchers.Main.immediate + NonCancellable, block = block)
}

/** True only when a permission request returned results and all were granted. A cancelled request returns an empty map. */
internal fun calendarPermissionsGranted(results: Map<String, Boolean>): Boolean =
    results.isNotEmpty() && results.values.all { it }

/**
 * #3264: how long a chat must be on screen before a released model loads again. A command from the "Hey Jandal" pop-up opens
 * the app on this chat for under 0.1 s on the way to another screen.
 */
internal const val CHAT_RELOAD_SETTLE_MS = 500L

/**
 * Suspends until the process is eligible to start foreground services.
 *
 * Lifecycle callbacks are delivered on the main thread. Re-check after registering the observer
 * so a STARTED transition racing with registration cannot leave eager model initialization parked.
 */
internal suspend fun awaitAppForeground(lifecycle: Lifecycle = ProcessLifecycleOwner.get().lifecycle) {
    if (!shouldWaitForAppForegroundAfterEviction(lifecycle.currentState)) return

    withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { continuation ->
            val observer = object : LifecycleEventObserver {
                override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                    if (event == Lifecycle.Event.ON_START ||
                        !shouldWaitForAppForegroundAfterEviction(source.lifecycle.currentState)
                    ) {
                        source.lifecycle.removeObserver(this)
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                }
            }
            lifecycle.addObserver(observer)
            continuation.invokeOnCancellation { lifecycle.removeObserver(observer) }
            if (!shouldWaitForAppForegroundAfterEviction(lifecycle.currentState)) {
                lifecycle.removeObserver(observer)
                if (continuation.isActive) continuation.resume(Unit)
            }
        }
    }
}

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val inferenceEngine: InferenceEngine,
    private val downloadManager: ModelDownloadManager,
    private val conversationRepository: ConversationRepository,
    private val ragRepository: RagRepository,
    private val userProfileRepository: UserProfileRepository,
    private val memoryRepository: MemoryRepository,
    private val episodicDistillationUseCase: EpisodicDistillationUseCase,
    private val modelSettingsRepository: ModelSettingsRepository,
    private val mealPlanSessionRepository: MealPlanSessionRepository,
    private val mealPlannerCoordinator: MealPlannerCoordinator,
    private val skillRegistry: SkillRegistry,
    private val skillExecutor: SkillExecutor,
    private val quickIntentRouter: QuickIntentRouter,
    private val intentRecoveryOrchestrator: IntentRecoveryOrchestrator,
    private val intentContractRegistry: IntentContractRegistry,
    private val slotFillerManager: SlotFillerManager,
    private val placeDidYouMeanSuggester: PlaceDidYouMeanSuggester? = null,
    private val placeQuestionOffers: PlaceQuestionOffers? = null,
    private val savedNameCheck: com.kernel.ai.core.skills.natives.SavedNameCheck,
    /** #2581 — the memory a forget_memory question is waiting on; a yes to it routes to confirm_forget_memory. */
    private val forgetMemoryPending: ForgetMemoryPending? = null,
    private val slotValidationRegistry: SlotValidationRegistry,
    private val kernelAIToolSet: KernelAIToolSet,
    private val localToolDiagnosticCapture: LocalToolDiagnosticCapture = LocalToolDiagnosticCapture(kernelAIToolSet),
    private val toolProvider: ToolProvider,
    private val embeddingEngine: EmbeddingEngine,
    private val voiceInputController: VoiceInputController,
    private val voiceOutputController: VoiceOutputController,
    private val speechStopCoordinator: SpeechStopCoordinator,
    private val voiceOutputPreferences: VoiceOutputPreferences,
    private val jandalPersona: JandalPersona,
    private val nzTruthSeedingService: NzTruthSeedingService,
    private val verboseLoggingPreferenceUseCase: com.kernel.ai.core.memory.usecase.VerboseLoggingPreferenceUseCase,
    private val gatedModelStatusRepository: GatedModelStatusRepository,
    private val startListeningCuePlayer: StartListeningCuePlayer,
    private val chatPreferences: ChatPreferences,
    private val voiceInputPreferences: com.kernel.ai.core.voice.VoiceInputPreferences,
    private val kokoroBackgroundWarmUp: com.kernel.ai.core.voice.kokoro.KokoroBackgroundWarmUp,
    private val greetingMatchGate: com.kernel.ai.core.voice.GreetingMatchGate = com.kernel.ai.core.voice.GreetingMatchGate(),
    private val heardCallForHelpGate: com.kernel.ai.core.voice.HeardCallForHelpGate = com.kernel.ai.core.voice.HeardCallForHelpGate(),
    private val thermalGovernor: ThermalGovernor = ThermalGovernor(IdleThermalStatusSource),
    private val clockRepository: com.kernel.ai.core.memory.clock.ClockRepository? = null,
    /** #3389: notes each exchange, so that spoken words soon after it go on in its chat. Null only in tests. */
    private val carryOnChat: CarryOnChat? = null,
) : ViewModel() {
    /** The repository's forget-mark version when this screen last copied the marks (#2939). */
    private var seenForgetMarkVersion: Long = conversationRepository.forgetMarkVersion()

    /** How many forgets had run when the current turn began (#3050): a reply saved after another one is marked too. */
    @Volatile private var forgetCountAtTurnStart: Long = conversationRepository.forgetCount()
    private enum class SubmitMode { Text, Voice }

    init {
        // #2285: the te reo greeting matcher stays off while a slot or did-you-mean question is pending.
        greetingMatchGate.register(this) {
            conversationId?.let { slotFillerManager.pendingRequestFor(it) } != null || pendingPlaceDidYouMean != null
        }
        heardCallForHelpGate.register(this) { heard, sessionId -> sessionId == chatVoiceSessionId && cutCallForHelp(heard) != null }
        // #2324: at CRITICAL heat any generation ends at once. The engine is cancelled for every generation (title, profile and
        // sweep included). The chat side (reset, notice) runs only for this chat's live turn. combine also catches a generation
        // that starts while the tier is already CRITICAL.
        viewModelScope.launch {
            combine(thermalGovernor.tier, inferenceEngine.isGenerating) { tier, generating ->
                tier == ThermalTier.CRITICAL && generating
            }.distinctUntilChanged().filter { it }.collect {
                Log.w(TAG, "Thermal CRITICAL: ending generation")
                // #2579: the chunk now playing finishes and queued chunks are dropped. The stops below must not cut it.
                val draining = if (heatSpeechHandled) false else voiceOutputController.stopAfterCurrentChunk()
                heatSpeechHandled = true
                inferenceEngine.cancelGeneration()
                val convId = conversationId
                if (activeStreamingMsgId != null) {
                    // cancelGeneration() clears the voice turn, so note it first: the notice is spoken only for a voice turn (#2579).
                    val voiceTurn = pendingVoiceReply
                    thermalSpeechDrain = draining
                    try {
                        cancelGeneration()
                    } finally {
                        thermalSpeechDrain = false
                    }
                    // The notice goes into the chat as an assistant message, not the error slot (which shows the quip).
                    if (convId != null) launchThermalNotice(convId, voiceTurn, awaitPlayback = draining)
                }
            }
        }
    }

    /**
     * The explicit voice-interaction mode chosen by the user for the current session.
     *
     * - [OneShot]: user speaks once → transcript sends → reply may be spoken → loop ends.
     * - [BackAndForth]: after the spoken reply finishes, listening re-arms automatically
     *   until the user explicitly stops the loop or leaves the conversation.
     */
    enum class VoiceMode { OneShot, BackAndForth }

    sealed interface VoiceCaptureState {
        data object Idle : VoiceCaptureState
        data object Preparing : VoiceCaptureState
        data class Listening(val transcript: String = "") : VoiceCaptureState
        data class Processing(val transcript: String) : VoiceCaptureState
    }

    sealed interface VoicePlaybackState {
        data object Idle : VoicePlaybackState
        data class Speaking(val text: String) : VoicePlaybackState
    }

    data class MicrophoneState(
        val isPermanentlyDenied: Boolean = false,
    )

    /** One-shot UI actions emitted for permission requests and repair navigation. */
    sealed interface UiEvent {
        data object RequestWeatherLocationPermission : UiEvent
        data object RepairWeatherLocationPermission : UiEvent
        data class RequestCalendarPermission(val permissions: List<String>) : UiEvent

        /** A Kokoro reply fell back to the phone voice for lack of memory; the chat shows it once (#2522). */
        data object KokoroMemoryFallbackNotice : UiEvent
    }

    /** State for the contextual local-weather location permission dialog. */
    data class WeatherLocationState(
        val isPermanentlyDenied: Boolean = false,
    )

    private data class PendingWeatherLocationAction(
        val query: String,
        val intentName: String,
        val params: Map<String, String>,
        val submitMode: SubmitMode,
    )

    private data class PendingCalendarPermissionAction(
        val conversationId: String,
        val query: String,
        val intentName: String,
        val params: Map<String, String>,
        val submitMode: SubmitMode,
    )

    /** The voice mode the user chose before requesting mic permission (OneShot or BackAndForth). */
    private val _pendingChatMicMode = MutableStateFlow<VoiceMode?>(null)

    /** True while we are waiting for the user to return from mic settings after repair CTA. */
    private val _awaitingChatMicSettingsReturn = MutableStateFlow(false)

    val isSeeding: StateFlow<Boolean> = nzTruthSeedingService.isSeeding

    /** Passed via nav arg; null means "start a new conversation". */
    private val navConversationId: String? = savedStateHandle["conversationId"]
    /** #3389: this chat was opened for spoken words that go on in it. False when it may not be opened after all. */
    private var carryOn: Boolean = savedStateHandle[STATE_CARRY_ON] ?: false
    /** The turn number that [exchanges] gave the newest turn here. */
    private var exchangeTurn = 0L
    /** #3389: the last reply asked for a yes before an action, and what would run closed with its screen. Read by one turn. */
    private var carriedYesNo = false
    private val exchanges get() = carryOnChat?.exchanges
    /**
     * #2530 intro chat: the next reply is saved to the profile, never sent to Gemma. Written to the saved state when the
     * opening is appended, so it survives process death.
     */
    private var pendingIntro: Boolean = savedStateHandle.get<Boolean>("introPending") ?: false

    /** #3031, #3064: an emergency call is never an answer, so no open question may take it. */
    private fun dropQuestionsForEmergencyCall(convId: String) {
        slotFillerManager.dropPending(convId)
        pendingConfirmationIntent = null
        forgetMemoryPending?.clear()
    }

    /** #2584 — answers a "no" to a forget question with the fixed keep reply. Returns true when it did. */
    private suspend fun keepForgetMemoryOnNegation(convId: String, text: String): Boolean {
        val forgetQuestion = pendingConfirmationIntent ?: return false
        if (forgetQuestion.intentName != "confirm_forget_memory" || !ForgetMemoryReplies.isNegation(text)) return false
        pendingConfirmationIntent = null
        forgetMemoryPending?.clear()
        val memoryCount = forgetQuestion.params[ForgetMemoryPending.PARAM_MEMORY_COUNT]?.toIntOrNull() ?: 0
        val keepId = appendAssistantMessage(convId, ForgetMemoryReplies.keepReply(memoryCount), shouldIndex = false)
        // #2939: a "no" is a forget-flow turn too, so it and its reply are commands. The stated fact stays unmarked.
        val noId = forgetMemoryPending?.requestMessageId ?: forgetTurnUserMessageId(_messages.value)
        conversationRepository.markForgetCommand(listOfNotNull(noId, keepId))
        syncForgetStateInChat()
        return true
    }

    /**
     * #2960: "undo", "no, undo that" and the like straight after the reply to a forget, or to its undo, mean that forget.
     * After anything else they route as they always did.
     */
    private fun undoOfLastReply(text: String): QuickIntentRouter.RouteResult? {
        val reply = _messages.value.dropLast(1).lastOrNull()?.takeIf { it.role == ChatMessage.Role.ASSISTANT } ?: return null
        val isAfterForget = ForgetUndo.isReply(reply.id) || reply.toolCall?.skillName in setOf("confirm_forget_memory", "undo_forget")
        if (!isAfterForget || !ForgetUndoWords.countsAfterForget(text)) return null
        val params = if (ForgetUndoWords.isBare(text)) mapOf(ForgetMemoryPending.PARAM_REPLY_ID to reply.id) else emptyMap()
        return QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("undo_forget", params, source = "conversation"))
    }

    /** #3199: "make that 8 instead" moves the alarm when Jandal's last message said that one was set or moved. An open question comes first. */
    private fun changeOfLastAlarm(text: String): QuickIntentRouter.RouteResult? {
        val reply = _messages.value.dropLast(1).lastOrNull()?.takeIf { it.role == ChatMessage.Role.ASSISTANT } ?: return null
        val convId = conversationId
        if (pendingConfirmationIntent != null || (convId != null && slotFillerManager.hasPendingFor(convId))) return null
        val call = reply.toolCall?.takeIf { it.isSuccess }
        val isAboutAlarm = AlarmChange.saysAlarmIsSet(reply.content) || (call != null && AlarmChange.saysAlarmIsSet(call.resultText))
        if (!isAboutAlarm) return null
        val params = AlarmChange.readFollowUp(text, java.time.LocalDateTime.now()) ?: return null
        return QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent(AlarmChange.INTENT, params, source = "conversation"))
    }

    /** Jandal's messages about deleting the messages of the forget with the reply [forgetReplyId], the newest last (#2939). */
    private class DeleteReplies(val forgetReplyId: String, val ids: List<String>)

    private var deleteReplies: DeleteReplies? = null

    /**
     * #2939: "delete those messages" counts only when Jandal's last message is the reply to a forget, or one about deleting its
     * messages, and no other question is open. It asks, and only a yes as the next message in this chat deletes. Returns true
     * when it answered [text].
     */
    private suspend fun handleMessageDelete(convId: String, text: String, userMsgId: String): Boolean {
        val open = pendingConfirmationIntent
        val asked = open?.takeIf { it.intentName == DELETE_MESSAGES }?.params
        if (asked != null) pendingConfirmationIntent = null else if (open != null) return false
        // An emergency call is never an answer (#3031).
        if (asked != null && quickIntentRouter.isEmergencyCall(text)) return false
        if (slotFillerManager.hasPendingFor(convId) || LockedActionGate.isHeldIn(convId)) return false
        val before = _messages.value.dropLast(1)
        val lastId = before.lastOrNull()?.id
        val replyId = asked?.get(ForgetMemoryPending.PARAM_REPLY_ID)
            ?: (deleteReplies?.takeIf { it.ids.last() == lastId }?.forgetReplyId ?: lastId)?.takeIf { ForgetUndo.isReply(it) } ?: return false
        val isNo = asked != null && ForgetMemoryReplies.isNoToDelete(text)
        val isYes = asked != null && ForgetMemoryReplies.isYesToDelete(text)
        if (!isNo && !isYes && !(if (asked != null) ForgetMemoryReplies.isUnsureToDelete(text) else ForgetUndoWords.isDeleteMessages(text))) return false
        val now = forgetMemoryPending?.nowMs?.invoke() ?: return false
        suspend fun reply(content: String, spoken: String? = null) = replyAboutDelete(convId, userMsgId, replyId, content, spoken)
        if (isNo || LockedActionGate.isLockedNow()) {
            reply(if (isNo) ForgetMemoryReplies.DELETE_KEPT else LockedActionPolicy.UNLOCK_TO_DO)
        } else if (asked != null && isYes) {
            deleteAskedMessages(convId, userMsgId, asked, now)
        } else if (asked != null) {
            reply(ForgetMemoryReplies.DELETE_UNSURE)
            pendingConfirmationIntent = open
        } else {
            val hidden = memoryRepository.messagesToDelete(replyId).map { Triple(it.id, it.role == "assistant", it.content) }
            if (hidden.isEmpty()) return reply(ForgetMemoryReplies.NO_MESSAGES).let { true }
            // The request is always shown: it can say something else as well.
            val shown = hidden + listOfNotNull(forgetTalk(before, replyId, emptyList()).request).map { Triple(it.id, false, it.content) }
            val quoted = shown.map { it.second to it.third }
            reply(ForgetMemoryReplies.deleteQuestion(quoted, spoken = false), ForgetMemoryReplies.deleteQuestion(quoted, spoken = true))
            val ids = shown.joinToString(",") { it.first }
            val params = mapOf(ForgetMemoryPending.PARAM_REPLY_ID to replyId, ForgetMemoryPending.PARAM_IDS to ids, DELETE_ASKED_AT to now.toString())
            pendingConfirmationIntent = QuickIntentRouter.MatchedIntent(DELETE_MESSAGES, params, source = "conversation")
        }
        return true
    }

    /** The yes: deletes the messages that the question showed, and Jandal's replies about that forget. */
    private suspend fun deleteAskedMessages(convId: String, userMsgId: String, asked: Map<String, String>, now: Long) = withContext(NonCancellable) {
        val replyId = asked.getValue(ForgetMemoryPending.PARAM_REPLY_ID)
        val isLate = now - asked.getValue(DELETE_ASKED_AT).toLong() > ForgetMemoryPending.TIMEOUT_MS
        val talk = forgetTalk(_messages.value, replyId, deleteReplies?.ids.orEmpty()).replies
        val done = try {
            if (isLate) null else memoryRepository.deleteHiddenMessages(replyId, asked.getValue(ForgetMemoryPending.PARAM_IDS).split(","), talk)
        } catch (e: Exception) {
            Log.w("KernelAI", "Deleting forgotten messages failed: ${e.javaClass.simpleName}")
            replyAboutDelete(convId, userMsgId, replyId, ForgetMemoryReplies.DELETE_FAILED)
            return@withContext
        }
        if (done != null) {
            requestHistoryReplay("forgotten")
            if (convId in done.untitledChats) _conversationTitle.value = null
        }
        replyAboutDelete(convId, userMsgId, replyId, done?.let(ForgetMemoryReplies::messagesDeleted) ?: ForgetMemoryReplies.DELETE_TOO_LATE)
        if (done?.canUndo == true) deleteReplies?.let { ForgetUndo.repliedWith(it.ids.last()) }
    }

    /** A turn about deleting messages is a forget-flow turn: it is never indexed, replayed or summarised. */
    private suspend fun replyAboutDelete(convId: String, userMsgId: String, replyId: String, content: String, spoken: String? = null) {
        val savedId = appendAssistantMessage(convId, content, shouldIndex = false, spokenSummary = spoken) ?: return
        conversationRepository.markForgetCommand(listOf(userMsgId, savedId))
        syncForgetStateInChat()
        deleteReplies = DeleteReplies(replyId, deleteReplies?.takeIf { it.forgetReplyId == replyId }?.ids.orEmpty() + savedId)
    }

    /** The Delete button under the reply [messageId] to a forget (#2939). It asks first, like the words. */
    fun deleteForgottenMessages(messageId: String) = sendForButton(messageId, "Delete those messages")

    /** #3179: "forget the boat" with no route of its own asks what "forget my boat" asks, when a saved memory names it. */
    private suspend fun forgetSavedThing(text: String, route: QuickIntentRouter.RouteResult?): QuickIntentRouter.RouteResult? {
        if (route !is QuickIntentRouter.RouteResult.FallThrough || route.frame != null || route.handOff != null || LockedActionGate.isLockedNow()) return route
        val thing = ForgetWording.thing(text) ?: return route
        if (memoryRepository.getAllCoreMemories().none { it.category == "user" && ForgetMemoryMatcher.isAbout(thing, it.content) }) return route
        return QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("forget_memory", mapOf("query" to thing), source = "conversation"))
    }

    /** The reply that shows an Undo button, or null (#2960). */
    val undoableForgetReply: StateFlow<String?> = ForgetUndo.undoableReply

    /** The Undo button under the reply [messageId] to a forget (#2960). What the user has typed stays in the box. */
    fun undoForget(messageId: String) = sendForButton(messageId, "Undo")

    private fun sendForButton(messageId: String, words: String) {
        if (!ForgetUndo.tapped(messageId)) return
        val draft = _inputText.value
        replaceInputText(words)
        sendMessage()
        replaceInputText(draft)
    }

    /** Debug-only recovery test: "__orchtest:intent:input" forces that intent (non-sandboxed). Other input is unchanged. */
    private fun applyOrchTestOverride(text: String, route: QuickIntentRouter.RouteResult): Pair<QuickIntentRouter.RouteResult, String> {
        if (!BuildConfig.DEBUG || !text.startsWith("__orchtest:")) return route to text
        val clean = text.removePrefix("__orchtest:")
        val colon = clean.indexOf(':')
        val forcedIntent = if (colon > 0) clean.substring(0, colon) else "create_calendar_event"
        val realInput = if (colon > 0) clean.substring(colon + 1) else clean
        Log.d("KernelAI", "OrchTest: forced recovery for intent=$forcedIntent input=$realInput")
        return QuickIntentRouter.RouteResult.FallThrough(
            input = realInput,
            bestGuess = QuickIntentRouter.MatchedIntent(forcedIntent, emptyMap(), "debug_test_override"),
            bestConfidence = 0.65f,
        ) to realInput
    }

    /** Outcome of the confirmation fast path: the reply was given, or the turn continues to the model with this systemContext. */
    private sealed interface FastPath {
        object Handled : FastPath
        data class Continue(val systemContext: String?) : FastPath
    }

    /** The confirmation fast path (#621 and recovery): dispatches the held intent for a yes, or returns the context for the model. */
    private suspend fun runConfirmationFastPath(
        convId: String,
        text: String,
        pendingConfirmation: QuickIntentRouter.MatchedIntent,
        initialSystemContext: String?,
    ): FastPath {
        var systemContext = initialSystemContext
        // #2673: on a locked phone a confirmation runs only on a spoken yes. Any other reply drops the question.
        if (LockedActionGate.isLockedNow() && !LockedActionPolicy.isYes(text)) {
            pendingConfirmationIntent = null
            return FastPath.Continue(initialSystemContext)
        }
                pendingConfirmationIntent = null

                // P1 fix: recovery-origin confirmations carry pre-extracted params — execute
                // directly via run_intent instead of asking Gemma to re-extract.
                // #3141: so does an alarm, timer or reminder that waited for a yes.
                val isHeldClock = pendingConfirmation.source == KernelAIToolSet.HELD_CLOCK_SOURCE
                if ((isHeldClock || pendingConfirmation.source == "recovery") && pendingConfirmation.params.isNotEmpty()) {
                    val shownName = if (isHeldClock) pendingConfirmation.intentName else "Recovered: ${pendingConfirmation.intentName}"
                    val skill = skillRegistry.get("run_intent")
                    if (skill != null) {
                        val callParams = mapOf("intent_name" to pendingConfirmation.intentName) +
                            pendingConfirmation.params
                        if (!validateBeforeDispatch(pendingConfirmation.intentName, callParams, convId, recoveryOrigin = true)) {
                            Log.d("KernelAI", "RecoveryConfirmation: slot_validation_blocked intent=${pendingConfirmation.intentName}")
                            return FastPath.Handled
                        }
                        Log.d("KernelAI", "RecoveryConfirmation: dispatching ${pendingConfirmation.intentName}")
                        val skillResult = SkillOutcomeEvents.execute(skill, callParams, IntentRoute.CONFIRMATION)
                        when (skillResult) {
                            is SkillResult.SlotQuestion -> {
                                openSkillQuestion(convId, pendingConfirmation.intentName, callParams, skillResult.request)
                                return FastPath.Handled
                            }
                            is SkillResult.DirectReply -> {
                                appendAssistantMessageWithToolCall(
                                    convId = convId,
                                    content = skillResult.content,
                                    skillName = shownName,
                                    requestJson = "",
                                    isSuccess = true,
                                    presentation = skillResult.presentation,
                                    spokenSummary = spokenSummaryFrom(skillResult),
                                )
                                return FastPath.Handled
                            }
                            is SkillResult.Success -> {
                                appendAssistantMessageWithToolCall(
                                    convId = convId,
                                    content = skillResult.content,
                                    skillName = shownName,
                                    requestJson = "",
                                    isSuccess = true,
                                    presentation = skillResult.presentation,
                                    spokenSummary = spokenSummaryFrom(skillResult),
                                )
                                return FastPath.Handled
                            }
                            is SkillResult.Failure -> {
                                // #2673: a refused confirmation shows the gate's text and never reaches the model.
                                skillResult.lockGateHoldText()?.let { hold ->
                                    replyLockGateHold(convId, hold)
                                    return FastPath.Handled
                                }
                                showSettingsActionsFor(skillResult)
                                appendAssistantMessage(convId, skillResult.error, shouldIndex = false)
                                return FastPath.Handled
                            }
                            // #3149: the permission prompt, and the held call runs again after a grant.
                            is SkillResult.CapabilityRequired -> {
                                presentCapabilityRequired(
                                    convId = convId,
                                    query = text,
                                    intentName = pendingConfirmation.intentName,
                                    params = pendingConfirmation.params,
                                    submitMode = if (pendingVoiceReply) SubmitMode.Voice else SubmitMode.Text,
                                    result = skillResult,
                                )
                                return FastPath.Handled
                            }
                            else -> { /* fall through to E4B */ }
                        }
                    }
                }

                // Classifier-confirmed intents carry empty params (classifier never extracts them).
                // Zero-param FAST_PATH intents dispatch directly — safe. Parameterized intents
                // (calendar, SMS, email, alarm, etc.) would fail; inject systemContext so E4B
                // extracts the required parameters and calls run_intent.
                if (pendingConfirmation.intentName !in QuickIntentRouter.FAST_PATH_INTENTS) {
                    val priorUserMsg = _messages.value.dropLast(1).lastOrNull { it.role == ChatMessage.Role.USER }?.content ?: text
                    systemContext = "[System: The user confirmed they want to run " +
                        "'${pendingConfirmation.intentName}'. Their request was: " +
                        "\"$priorUserMsg\". Extract the required parameters and call " +
                        "run_intent.]"
                } else {
                    val skill = skillRegistry.get("run_intent")
                    if (skill != null) {
                        val callParams = mapOf("intent_name" to pendingConfirmation.intentName) +
                            pendingConfirmation.params + forgetChoiceParams(pendingConfirmation.intentName, text)
                        if (!validateBeforeDispatch(pendingConfirmation.intentName, callParams, convId)) {
                            Log.d("KernelAI", "ConfirmationFastPath: slot_validation_blocked intent=${pendingConfirmation.intentName}")
                            return FastPath.Handled
                        }
                        Log.d("KernelAI", "ConfirmationFastPath: dispatching ${pendingConfirmation.intentName}")
                        val skillResult = SkillOutcomeEvents.execute(skill, callParams, IntentRoute.CONFIRMATION)
                        if (pendingConfirmation.intentName == "confirm_forget_memory") rearmForgetQuestion()
                        when (skillResult) {
                            is SkillResult.SlotQuestion -> {
                                openSkillQuestion(convId, pendingConfirmation.intentName, callParams, skillResult.request)
                                return FastPath.Handled
                            }
                            is SkillResult.DirectReply -> {
                                appendAssistantMessageWithToolCall(
                                    convId = convId,
                                    content = skillResult.content,
                                    skillName = pendingConfirmation.intentName,
                                    requestJson = callParams.toString(),
                                    isSuccess = true,
                                    presentation = skillResult.presentation,
                                    spokenSummary = spokenSummaryFrom(skillResult),
                                )
                                return FastPath.Handled
                            }
                            is SkillResult.Success -> {
                                systemContext = "[System: ${pendingConfirmation.intentName} — ${skillResult.content}]"
                                routerRan = pendingConfirmation.intentName to skillResult.content
                                if (!inferenceEngine.isReady.value) {
                                    appendAssistantMessage(
                                        convId,
                                        skillResult.content,
                                        shouldIndex = false,
                                        spokenSummary = spokenSummaryFrom(skillResult),
                                    )
                                    return FastPath.Handled
                                }
                            }
                            is SkillResult.Failure -> {
                                // #2673: a refused confirmation shows the gate's text and never reaches the model.
                                skillResult.lockGateHoldText()?.let { hold ->
                                    replyLockGateHold(convId, hold)
                                    return FastPath.Handled
                                }
                                if (skillResult.skillName == "send_email" || !inferenceEngine.isReady.value) {
                                    showSettingsActionsFor(skillResult)
                                    appendAssistantMessage(
                                        convId,
                                        skillResult.error,
                                        shouldIndex = false,
                                        spokenSummary = skillResult.error,
                                    )
                                    return FastPath.Handled
                                }
                                systemContext = "[System: ${pendingConfirmation.intentName} failed — ${skillResult.textForModel}]"
                            }
                            else -> { /* fall through to E4B unchanged */ }
                        }
                    }
                }
                // Fall through to E4B for a natural conversational wrapper
        return FastPath.Continue(systemContext)
    }

    /** The chat whose question a held alarm, timer or reminder waits on (#3141). */
    private var heldClockChat: String? = null

    /** #3141: a held call lives for one message in one chat. Anything but a yes drops it, before any path that ends the turn early. */
    private fun dropHeldClockUnlessConfirmed(convId: String, text: String) {
        reopenClockQuestion(convId)
        var held = pendingConfirmationIntent?.takeIf { clockQuestionIsOpen() } ?: return
        // #3394: "tomorrow" or "no, today" answers the question as a yes does.
        heldClockAnswer(held, text)?.let { held = held.copy(params = it); pendingConfirmationIntent = held }
        val isAnswer = confirmsPendingIntent(held, text) || ((held.source == LATER_SOURCE || isCancelCountQuestion(held)) && ClockRequest.isNo(text))
        if (heldClockChat != convId || !isAnswer) pendingConfirmationIntent = null
    }

    /** #3394: the question of a held call is still open after the chat was left and opened again, while it is the last reply there. */
    private fun reopenClockQuestion(convId: String) {
        val waiting = kernelAIToolSet.takeWaitingClockCall(convId) ?: return
        val lastReply = _messages.value.lastOrNull { it.role == ChatMessage.Role.ASSISTANT }?.id
        if (pendingConfirmationIntent != null || heldClockChat != null || waiting.replyId == null || waiting.replyId != lastReply || ClockRequest.hasPassed(waiting.call.params)) return
        pendingConfirmationIntent = waiting.call
        heldClockChat = convId
    }

    /** #2703: the command that a yes to "Do you want me to start it now?" runs. It routes as if the user had said it now. */
    private fun takeLaterAction(text: String): String? {
        val held = pendingConfirmationIntent?.takeIf { it.source == LATER_SOURCE && confirmsPendingIntent(it, text) } ?: return null
        // On a locked phone only a clear yes counts (#2673); the confirmation path below drops the question.
        if (LockedActionGate.isLockedNow() && !LockedActionPolicy.isYes(text)) return null
        pendingConfirmationIntent = null
        return held.params[LATER_REQUEST]
    }

    /** #2703: asks whether to run a command now that was wanted later, or answers the no to that question. True ends the turn. */
    private suspend fun laterActionEndsTurn(convId: String, text: String, route: QuickIntentRouter.RouteResult?): Boolean {
        if (pendingConfirmationIntent?.source == LATER_SOURCE && ClockRequest.isNo(text)) {
            pendingConfirmationIntent = null
            appendAssistantMessage(convId, "Okay, I'll leave it.", shouldIndex = false)
            return true
        }
        if (isCancelCountQuestion(pendingConfirmationIntent) && ClockRequest.isNo(text)) {
            pendingConfirmationIntent = null
            appendAssistantMessage(convId, "Okay, I haven't cancelled any alarms.", shouldIndex = false)
            return true
        }
        // #3157: "cancel all my alarms" that is not plain gets the fixed reply, and the model is not asked.
        (route as? QuickIntentRouter.RouteResult.FallThrough)?.refusedCancel?.let { reply ->
            // The user moved on: an older question (a held confirmation or a forget-memory hold) must not take a later yes.
            pendingConfirmationIntent = null
            forgetMemoryPending?.clear()
            appendAssistantMessage(convId, reply, shouldIndex = false)
            return true
        }
        val later = (route as? QuickIntentRouter.RouteResult.FallThrough)?.later ?: return false
        // The reply is stored with what waits, so a dictated message is not read as something the user told Jandal (#2922).
        pendingConfirmationIntent = later.intent.copy(params = later.intent.params + (LATER_REQUEST to later.action), source = LATER_SOURCE)
        forgetMemoryPending?.clear()
        heldClockChat = convId
        val question = if (LockedActionGate.isLockedNow()) "${later.question} Unlock your phone to answer." else later.question
        appendAssistantMessage(convId, question, shouldIndex = false)
        return true
    }

    /**
     * What the app shows for a turn with a held call: the lock gate's text (#2673), or [modelReply] and then the question about an
     * alarm, timer or reminder that was not run (#3141). A sentence of the model that says one is set is left out.
     */
    private fun turnHoldText(modelReply: String = ""): String? = LockedActionGate.turnHoldText() ?: skillQuestionText(modelReply)
        ?: kernelAIToolSet.takeIf { it.clockStoppedInTurn() }?.let { tools ->
            val done = tools.actionSuccessTextInCurrentAttempt()
            val answer = when {
                !done.isNullOrBlank() -> done
                rawForSpeech(modelReply, shapeOnly = false) || (tools.questionIsWholeReply() && !callClaims.isNearDanger) -> calendarRefusalFallback().orEmpty()
                else -> calendarRefusalReply(modelReply) ?: withoutChangeClaims(modelReply).ifBlank { calendarRefusalFallback().orEmpty() }
            }
            // The lock-screen mic takes answers only for a held locked action (#2673).
            val question = tools.clockQuestion().let { if (tools.heldClockCall() != null && LockedActionGate.isLockedNow()) "$it Unlock your phone to answer." else it }
            withSaveReport("", listOf(answer, question).filter { it.isNotBlank() }.joinToString("\n\n").ifEmpty { "No worries. I haven't set anything new." })
        }

    /** [modelReply] without the sentences that say something was set, added or cancelled. */
    private fun withoutChangeClaims(modelReply: String): String = ClockRequest.withoutClaims(modelReply)
        .let { ClockRequest.withoutClaims(it, CalendarEventRequest::claimsCalendarChange) }
        .let { kernelAIToolSet.withoutRefusedCancel(it, otherDenial = UnexecutedDataChange.REMOVE.honestReply) }

    /** #3394: a skill's own question after a model call, with what ran before it. The model's words are left out: they can only guess the answer. Not near a danger: they can be the help. */
    private fun skillQuestionText(modelReply: String): String? = kernelAIToolSet.takeIf { it.skillAskedInTurn() }?.let { tools ->
        val notSet = if (tools.heldClockCall() != null) "I haven't set anything new." else null
        val done = tools.actionSuccessTextInCurrentAttempt()
        val help = if (callClaims.isNearDanger && done.isNullOrBlank() && !rawForSpeech(modelReply, shapeOnly = false)) withoutChangeClaims(modelReply) else null
        withSaveReport("", listOfNotNull(done, help, notSet, tools.skillQuestion()?.promptMessage).filter { it.isNotBlank() }.joinToString("\n\n"))
    }

    /** The turn ends in a question of the app about a call that did not run (#3141, #3394). */
    private fun endsInQuestion(): Boolean = kernelAIToolSet.clockStoppedInTurn() || kernelAIToolSet.skillAskedInTurn()

    /** Ends the turn with [turnHoldText], when there is one. A held alarm, timer or reminder then waits for the next message. */
    private suspend fun endHeldTurn(convId: String, streamedMsgId: String, modelReply: String = ""): Boolean {
        val hold = turnHoldText(modelReply) ?: return false
        if (LockedActionGate.turnHoldText() == null) {
            val asked = if (kernelAIToolSet.skillAskedInTurn()) kernelAIToolSet.skillQuestion() else null
            if (asked != null) {
                clearPendingStatesForSkillQuestion()
                slotFillerManager.startSlotFill(convId, asked)
            } else {
                pendingConfirmationIntent = kernelAIToolSet.heldClockCall()
                heldClockChat = convId
            }
            // The engine holds the model's own text, which can differ from what the user sees.
            requestHistoryReplay("clockHold")
        }
        replyHeldInsteadOfStream(convId, streamedMsgId, hold)
        pendingConfirmationIntent?.takeIf { it.source == KernelAIToolSet.HELD_CLOCK_SOURCE }?.let { call ->
            val replyId = _messages.value.lastOrNull { it.role == ChatMessage.Role.ASSISTANT }?.id
            kernelAIToolSet.waitForClockAnswer(KernelAIToolSet.WaitingClockCall(convId, replyId, call))
        }
        return true
    }

    /** The app's own question whether to run a command is open (#3141, #2703). */
    private fun clockQuestionIsOpen(): Boolean =
        pendingConfirmationIntent?.source.let { it == KernelAIToolSet.HELD_CLOCK_SOURCE || it == LATER_SOURCE }

    /** #3157: the held question whether to cancel all alarms after "both" with another count. */
    private fun isCancelCountQuestion(pending: QuickIntentRouter.MatchedIntent?): Boolean =
        pending != null && pending.source == KernelAIToolSet.HELD_CLOCK_SOURCE && pending.intentName == "cancel_alarm" &&
            pending.params == mapOf("all" to "true")

    /** #3394: the held alarm, reminder or event with the day that [text] answers, or null. */
    private fun heldClockAnswer(held: QuickIntentRouter.MatchedIntent, text: String): Map<String, String>? =
        if (held.source == KernelAIToolSet.HELD_CLOCK_SOURCE) ClockRequest.heldAnswer(held.params, text) else null

    /** A yes, or for a forget question a yes or a which-one choice, dispatches the held intent (#2584). */
    private fun confirmsPendingIntent(pending: QuickIntentRouter.MatchedIntent, text: String): Boolean =
        QuickIntentRouter.isAffirmation(text) ||
            (pending.source in setOf(KernelAIToolSet.HELD_CLOCK_SOURCE, LATER_SOURCE) && ClockRequest.isYes(text)) ||
            heldClockAnswer(pending, text) != null ||
            (isCancelCountQuestion(pending) && KernelAIToolSet.answersCancelCountQuestion(text)) ||
            (pending.intentName == "confirm_forget_memory" && (ForgetMemoryReplies.isYes(text) || ForgetMemoryReplies.choice(text) != null))

    /**
     * #2865: whether a promoted native partial may be submitted. A slot answer is free text and always may (owner
     * decision). Otherwise only the matcher for the confirm that is open applies, and only its narrow answer set: a
     * cut-off command opening with "please" or "okay" must never confirm an offer.
     */
    private fun acceptsPartialAnswer(text: String): Boolean {
        // Review r1 H4: a did-you-mean question takes only a yes or a no as a partial, as the confirms do.
        // Review r4 item 1: a did-you-mean partial counts only as a clear yes or no. Anything else is a missed reply.
        if (conversationId?.let { slotFillerManager.pendingRequestFor(it)?.missingSlot?.name } == CONTACT_CHOICE_SLOT) {
            return LockedActionPolicy.isYes(text) || LockedActionPolicy.isNo(text)
        }
        if (conversationId?.let { slotFillerManager.hasPendingFor(it) } == true) return true
        if (LockedActionGate.isHeldIn(conversationId)) {
            return LockedActionPolicy.isYes(text) || LockedActionPolicy.isNo(text)
        }
        if (pendingPlaceDidYouMean != null) {
            val bare = text.trim().trimEnd('.', '!', '?').lowercase()
            return bare !in PARTIAL_BARE_OPENERS && PlaceDidYouMeanReply.interpret(text) != PlaceDidYouMeanAnswer.Other
        }
        val pending = pendingConfirmationIntent ?: return false
        if (pending.intentName == "confirm_forget_memory") {
            return ForgetMemoryReplies.isYes(text) || ForgetMemoryReplies.isNegation(text) || ForgetMemoryReplies.choice(text) != null
        }
        // #2939: a cut-off "yes, but not the second one" must not delete messages for good.
        if (pending.intentName == DELETE_MESSAGES) return ForgetMemoryReplies.isNoToDelete(text)
        return LockedActionPolicy.isYes(text) || LockedActionPolicy.isNo(text)
    }

    /** #2584 — the which-one choice ("the first one", "all of them") carried to confirm_forget_memory. */
    private fun forgetChoiceParams(intentName: String, text: String): Map<String, String> =
        if (intentName == "confirm_forget_memory") {
            ForgetMemoryReplies.choice(text)?.let { mapOf(ForgetMemoryPending.PARAM_CHOICE to it) }.orEmpty()
        } else {
            emptyMap()
        }

    /** #2584 — a which-one question keeps its hold, so the next reply can still choose. */
    private fun rearmForgetQuestion() {
        pendingConfirmationIntent = forgetMemoryPending?.pendingParams()?.let { ids ->
            QuickIntentRouter.MatchedIntent(intentName = "confirm_forget_memory", params = ids, source = "conversation")
        }
    }

    private fun setIntroPending(pending: Boolean) {
        pendingIntro = pending
        savedStateHandle["introPending"] = pending
    }
    /**
    * One-shot flag for Actions-tab LLM fallthroughs. Those handoffs must start with a minimal
    * system prompt and skip RAG retrieval, even when the transcript no longer looks tool-like.
    */
    private var forceMinimalContextForNextMessage: Boolean = savedStateHandle["minimalContext"] ?: false
    /**
     * A fresh chat opened to run an initial query (voice command, Actions fallthrough). That
     * query's turn installs its own prompt, so the FULL prompt installs at chat open would only add
     * native conversation rebuilds before it (#1920). Cleared once the turn installs the prompt.
     */
    private var deferPromptInstallToFirstTurn: Boolean =
        (navConversationId == null || (carryOn && savedStateHandle.get<String>(STATE_INITIAL_QUERY_USED) == null)) &&
            !savedStateHandle.get<String>("initialQuery").isNullOrBlank()

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    /** The chat's messages as shown, for tests of the forget marks (#2939). */
    internal val messagesSnapshot: List<ChatMessage> get() = _messages.value
    // Saved with the replacement so a restored composer and the ViewModel agree after process
    // death; otherwise the field would show restored text while sendMessage sees "" (#1747).
    private val _inputText = MutableStateFlow(savedStateHandle["inputText"] ?: "")

    /** A ViewModel-originated draft: the composer applies exactly [text] when [revision] changes. */
    private data class InputTextReplacement(val revision: Long, val text: String)
    private val _inputTextReplacement = MutableStateFlow(
        InputTextReplacement(
            revision = savedStateHandle["inputTextReplacementRevision"] ?: 0L,
            text = savedStateHandle["inputTextReplacementText"] ?: "",
        ),
    )
    private val _error = MutableStateFlow<String?>(null)
    private val _voiceRefusal = MutableStateFlow<VoiceRefusal?>(null)
    private val _settingsActionState = MutableStateFlow<SettingsActionState?>(null)
    val settingsActionState: StateFlow<SettingsActionState?> = _settingsActionState.asStateFlow()

    /** Dismiss the settings-action chooser without opening anything. */
    fun dismissSettingsActionDialog() {
        _settingsActionState.value = null
    }

    /** Sets the recovery chooser from a failed typed lookup (#1859); null clears it. */
    private fun showSettingsActionsFor(result: SkillResult.Failure?) {
        _settingsActionState.value = result?.let(::settingsActionStateFor)
    }

    private val _modelInitializationError = MutableStateFlow<String?>(null)
    private var modelInitializationWatchdogSequence = 0L
    private var modelInitializationWatchdogJob: Job? = null
    private val _microphoneState = MutableStateFlow<MicrophoneState?>(null)
    private val _weatherLocationState = MutableStateFlow<WeatherLocationState?>(null)
    companion object {
        /** Stands in for a user message with no saved reply (interrupted, stopped before any text, or cancelled) when replaying history; deliberately not the user-facing notice. */
        internal const val UNANSWERED_TURN_PLACEHOLDER = "(no answer was given)"

        /** Set once the Kokoro memory notice is delivered, for the whole app process (#2522). Internal for tests. */
        internal val memoryNoticeShown = AtomicBoolean(false)
    }

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 1)
    private var pendingWeatherLocationAction: PendingWeatherLocationAction? = null
    private var pendingCalendarPermissionAction: PendingCalendarPermissionAction? = null
    private data class ModelTurnCalendarRequest(val capability: CapabilityKey, val voice: Boolean)
    private var modelTurnCalendarRequest: ModelTurnCalendarRequest? = null

    /** The question or card line of a joined turn that stopped while the model still answers (#2956). [speakAssistantReplyIfNeeded] says it last. */
    private var pendingStopSpeech = ""

    /** What the commands of a turn did, when the model answers the words after them (#3167). [speakAssistantReplyIfNeeded] says it first. */
    private var pendingLeadSpeech = ""

    /** Reads this turn's reply for calls and messages that never were (#3187). */
    private var callClaims = CallClaimCheck(emptyList()) { emptyList() }
    private var awaitingWeatherLocationSettingsReturn = false
    private val denialClassifier = PermissionDenialClassifier()
    val microphoneState: StateFlow<MicrophoneState?> = _microphoneState.asStateFlow()
    val weatherLocationState: StateFlow<WeatherLocationState?> = _weatherLocationState.asStateFlow()
    val events: SharedFlow<UiEvent> = _events.asSharedFlow()
    private val _conversationTitle = MutableStateFlow<String?>(null)
    private var conversationId: String? = null
        set(value) {
            field = value
            EpisodicSweepActivity.chatConversation(this, value)
        }

    init {
        // The sweep must not distil the chat that is open (#2499).
        EpisodicSweepActivity.chatOpened(this)
    }
    private val contextWindowManager = ContextWindowManager()
    private var activeContextWindowSize: Int = 4096
    private val fallbackNativeToolDeclarationTokenEstimate by lazy {
        FixedPromptTokenBudget.fallbackDeclarationTokens(KernelAIToolSet.nativeDeclarationText())
    }
    private var measuredToolDeclarationTokenEstimate: Int? = null

    /** Tracks the timestamp of the last episodic distillation for the current conversation. */
    private var lastDistilledAt: Long? = null

    /**
     * Intent stored when the BERT-tiny classifier returns [QuickIntentRouter.RouteResult.ClassifierMatch]
     * with [needsConfirmation=true]. The LLM is allowed to ask the user for confirmation; if the
     * user's next reply is a simple affirmation the intent is dispatched directly without another
     * LLM round-trip. Cleared on any non-affirmation input or on new conversation.
     *
     * See issue #621.
     */
    private var pendingConfirmationIntent: QuickIntentRouter.MatchedIntent? = null

    /**
     * The mutating-tool gate for the turn in progress: set only for a framed fall-through (ADR 0023, PR 2a). The legacy
     * text tool-call path reads it in [tryExecuteToolCall].
     */

    /**
     * #2079 experimental: the place-name question awaiting yes/no/silence. Set only when the
     * "Did you mean" setting is on. Never acted on without an explicit yes.
     */
    private var pendingPlaceDidYouMean: PendingPlaceDidYouMean? = null

    /**
     * Set true by [submitInitialQueryIfNeeded] to signal [sendMessage] that the upcoming
     * command is an independent invocation (ADB test, widget, side-key) and the LiteRT
     * conversation should be reset before processing, preventing stale KV-cache carryover.
     * Reset to false after the reset is applied.
     */
    private var needsConversationReset = false

    /**
     * Monotonic counter for per-command correlation IDs. Combined with a UUID prefix to
     * form a unique trace ID for each invocation through the route/dispatch lifecycle.
     */
    private var commandIdSequence = AtomicInteger(0)
    // Each send turn keeps its own cancellation signal so a replacement turn cannot clear it.
    @Volatile
    private var activeTurnCancellationRequest = AtomicBoolean(false)

    // Safe debug model-test output stays in memory and is never flushed to the current chat.
    private var activeStreamingPersistenceDisabled = false

    /** The app ran the memory search for the current turn, so its answer is not indexed (#3050). */
    private var activeReplyIsMemorySearchAnswer = false
    // A safe probe must not distil the active personal conversation when its screen closes.
    private var suppressCloseDistillationForSafeProbe = false
    private var activeStreamingMsgId: String? = null
    private var activeStreamingContent = StringBuilder()
    private var activeStreamingThinking = StringBuilder()
    private var assistantSpeechJob: Job? = null
    private var suppressVoiceOutputForCurrentResponse = false
    /** [RemovalRuns.count] when this chat was opened (#2920). */
    private val removalsAtOpen = RemovalRuns.count()

    /** Keeps a claim that the finished reply would not hold off the screen while the reply streams (#2920). */
    private var streamedClaims = StreamedClaimGuard()
    private val voicePresynthesis = VoicePresynthesis(voiceOutputController, viewModelScope) {
        thermalGovernor.tier.value >= ThermalTier.SEVERE
    }
    private var spokenResponsesEnabled = true
    private var autoSpeakEnabled = true
    /** The auto-speak preference once it has loaded; null until then (#2530 opening). */
    private var autoSpeakPreference: Boolean? = null
    private val _isSpeakingResponse = MutableStateFlow(false)

    /**
     * Why the next [sendMessage] must re-inject conversation history into the system prompt, restoring
     * context after a reset (cancel, session restore, external rebuild). Null when no replay is pending.
     * The first request since the last replay wins, so the logged cause is the root one (#1703).
     */
    private var historyReplayReason: String? = null
    /** Whether the prompt last installed in the engine carries personal context (profile, history). #2673. */
    private var enginePromptPersonal = true

    private val needsHistoryReplay: Boolean
        get() = historyReplayReason != null

    private fun requestHistoryReplay(reason: String) {
        historyReplayReason = historyReplayReason ?: reason
    }

    /**
     * #2875: the first message the native conversation holds, set by each history rebuild (the first replayed turn, or
     * the current turn when nothing was replayed). Messages from here on are in the live window, so the same-chat RAG
     * search leaves them out. Null means the native conversation has no history: every message of the chat is live.
     */
    private var liveWindowStartMessageId: String? = null

    /**
     * #2875 (B2): ids saved and indexed since the last rebuild. A saved reply can carry an id other than the one on screen,
     * so the window also lists these ids by value, not only by position in [_messages].
     */
    private val liveWindowSavedIds = mutableSetOf<String>()

    /** The RAG tokens the previous turn injected: the reset projection uses them, since this turn's RAG is not built yet (B3). */
    private var lastRagTokenCost = 0

    /** Starts a new live window at [messageId] (or at nothing, when the native conversation holds no history). */
    private fun startLiveWindow(messageId: String?) {
        liveWindowStartMessageId = messageId
        liveWindowSavedIds.clear()
    }

    /** The messages in the live window (#2875). If the window's first message is not in the chat, all messages count as live. */
    private fun liveWindowMessageIds(): Set<String> {
        val all = _messages.value
        val start = liveWindowStartMessageId
        val from = if (start == null) -1 else all.indexOfFirst { it.id == start }
        val live = if (from < 0) all else all.drop(from)
        return live.mapTo(HashSet()) { it.id } + liveWindowSavedIds
    }

    /** Indexes a saved message for RAG and records it as live (#2875, B2). */
    private suspend fun indexForRag(messageId: String, convId: String, text: String) {
        liveWindowSavedIds += messageId
        keepUserMessageIndexable(convId)
        ragRepository.indexMessage(messageId, convId, text)
    }

    /** The running turn of [convId] does not store its user message as left out of the index (#2988). */
    private fun keepUserMessageIndexable(convId: String) {
        liveTurns.values.filter { it.convId == convId }.forEach { it.leavesUserMessageOut = false }
    }

    /**
     * A turn that failed, or whose action did not run, saved nothing, so the user's own words stay indexable (#2988).
     * A forget request stays left out: it repeats what the user wants gone.
     */
    private fun keepFailedTurnIndexable(convId: String, userText: String) {
        if (!asksToForget(userText)) keepUserMessageIndexable(convId)
    }

    /** The current reply used a memory search, so it repeats what is stored and is never indexed (#3050). */
    private fun replyRepeatsMemorySearch(): Boolean =
        activeReplyIsMemorySearchAnswer || kernelAIToolSet.searchedMemoryInTurn()

    /**
     * Stores that chat leaves a saved message out of the index (#614), so a full rebuild leaves it out as well (#2988).
     * A write that fails must not fail the turn.
     */
    private suspend fun leaveOutOfIndex(messageId: String) {
        if (messageId.isBlank()) return
        try {
            conversationRepository.excludeFromIndex(listOf(messageId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("KernelAI", "index_exclusion_not_stored: ${e.javaClass.simpleName}")
        }
    }

    /** Leaves voice mode after a failed reply, so a failure does not leave voice capture running (N10, #2410). */
    private fun exitVoiceModeAfterFailure() {
        // A held question is being spoken on this failure path; stopping playback here would cut it off (review 1).
        if (LockedActionGate.turnHoldText() != null) return
        _voiceMode.value = null
        pendingVoiceReply = false
        _voiceCaptureState.value = VoiceCaptureState.Idle
        stopVoicePlayback()
    }

    /**
     * Engine conversation epoch seen at the last turn decision (#1703). An epoch change that this
     * VM did not cause (engine re-init after eviction, a foreign one-shot generation) means the
     * native conversation no longer holds the chat history, so the next turn must replay it.
     */
    private var conversationEpochSeen: Long? = null

    /** Conversation waiting for the exact safe follow-up to the DEBUG abort/replay probe. */
    private var pendingLoadSkillAbortProbeFollowUpConversationId: String? = null

    /** Estimated tokens consumed in the current LiteRT conversation, including fixed prompt tokens. */
    private var estimatedTokensUsed = 0

    /** Whole-context native token count after the last completed turn; null before the first turn and after a rebuild. */
    private var nativeContextTokens: Int? = null

    /** Native token growth of the last completed turn; projects the next turn's prompt. Null when unknown. */
    private var lastNativeTurnGrowth: Int? = null

    /** The engine's conversation epoch when [nativeContextTokens] was read. A later epoch means the count is of another conversation. */
    private var nativeContextEpoch: Long? = null

    /** [lastNativeTurnGrowth] when both counts are of the same native conversation, else null (#2880). */
    private var lastExchangeGrowth: Int? = null

    /** Clears the app and native context estimates when the native conversation is discarded or rebuilt (#2409). */
    private fun clearContextEstimates() {
        estimatedTokensUsed = 0
        nativeContextTokens = null
        lastNativeTurnGrowth = null
    }

    /** Complete (user, assistant) turn pairs accumulated since the last KV cache reset.
     *  Triggers a proactive reset when it reaches the dynamic turn limit derived from
     *  [activeContextWindowSize] to cap KV cache memory growth (#543). */
    private var turnsSinceReset = 0

    private val activeModelState = MutableStateFlow<KernelModel?>(null)
    /** The model currently loaded into the inference engine; used for the [Runtime] context block. */
    private var activeModel: KernelModel? = null

    /** Set synchronously when title generation is launched to prevent duplicate coroutines. */
    private var titleGenerationStarted = false

    /**
     * True when [_conversationTitle] holds a first-message placeholder rather than a
     * proper AI-generated title. Allows [generateTitle] to overwrite it after the 2nd exchange.
     */
    private var titleIsPlaceholder = false

    /** C2 (#487): per-turn flag — true once the hallucination retry has been attempted. */
    private var hallucinationRetryAttempted = false

    /** What the user is told in this turn about a fact they asked to keep and the model did not save (#3135). */
    private var askedSaveReport: String? = null

    /** True while Gemma-4 is being lazily initialised in response to a [sendMessage] call. */
    private val _isLoadingModel = MutableStateFlow(false)
    private val _isPreparingResponse = MutableStateFlow(false)
    private var activeTurnAcceptedAtNanos = 0L
    private var firstVisibleFeedbackLogged = false
    private var activeTurnCommandId = ""
    private var firstThinkingTextVisibleLogged = false
    private var firstAnswerTokenVisibleLogged = false

    private val _voiceCaptureState = MutableStateFlow<VoiceCaptureState>(VoiceCaptureState.Idle)
    val voiceCaptureState: StateFlow<VoiceCaptureState> = _voiceCaptureState.asStateFlow()

    /** #1850 first-use hint: true for the first [com.kernel.ai.core.voice.MicHintPolicy.MAX_HINT_USES] mic starts. */
    private val _micHintVisible = MutableStateFlow(false)
    val micHintVisible: StateFlow<Boolean> = _micHintVisible.asStateFlow()

    /** #1850: one signal per mic start, consumed by the screen to fire the start haptic. */
    private val _listeningHaptics = Channel<Unit>(Channel.CONFLATED)
    val listeningHaptics: Flow<Unit> = _listeningHaptics.receiveAsFlow()
    /** #1850: live capture level (0..1) driving the Listening ring. */
    val voiceInputLevel: StateFlow<Float> get() = voiceInputController.inputLevel

    private val _voicePlaybackState = MutableStateFlow<VoicePlaybackState>(VoicePlaybackState.Idle)
    val voicePlaybackState: StateFlow<VoicePlaybackState> = _voicePlaybackState.asStateFlow()

    private var pendingVoiceReply = false

    /**
     * True once this CRITICAL episode has finished its speech chunk, so the generation and speech paths do not both do it (#2579).
     * A quick CRITICAL->SEVERE->CRITICAL can be merged by the tier StateFlow, so the flag may carry over between episodes;
     * accepted as-is (the notice is still spoken once per handled episode).
     */
    private var heatSpeechHandled = false

    /** #3198: the speech that plays is the help reply. The end of an older answer must not touch it. */
    private var helpReplySpoken = false

    /**
     * #2673 (M4): the answer mic did not open, so nothing listens. When the held action's 45 s runs out unanswered, the
     * chat cancels it and says "Okay, I won't do that." An answer given before then clears the hold, so nothing is said.
     */
    private fun scheduleLockedAnswerLapse() {
        val convId = conversationId ?: return
        // #2682 round 7 (M-a): the timer belongs to the hold live now. A later hold or an answer replaces or cancels it.
        val holdId = LockedActionGate.currentHoldId()
        if (holdId == 0) return
        lapseJob?.cancel()
        lapseJob = viewModelScope.launch {
            delay(LockedActionGate.remainingHoldMs())
            if (LockedActionGate.cancelWaitingIn(convId, holdId)) {
                pendingVoiceReply = false
                endOpenQuestion(LockedActionReplies.CANCELLED)
            }
        }
    }

    /** The lapse timer of this chat's held question, cancelled when the hold is answered or replaced (#2682 round 7). */
    private var lapseJob: Job? = null

    /** #2837: the hold already re-asked after silence. One re-ask per hold, as the slot questions do. */
    private var reaskedHoldId = 0

    init {
        // #2673: the lock-screen answer mic heard nothing for this chat's held action, so it is cancelled: say so.
        viewModelScope.launch {
            LockedActionGate.unheardAnswers.collect { unheard ->
                if (unheard.conversationId == conversationId) {
                    pendingVoiceReply = false
                    // #2858: the overlay speaks the cancel line itself when it closes; the chat only shows it.
                    endOpenQuestion(LockedActionReplies.CANCELLED, speak = !unheard.overlaySpeaksCancel)
                }
            }
        }
    }

    init {
        // #2579: speech that plays after generation (Kokoro, Sherpa) is not covered by the generation collector. At CRITICAL it
        // finishes its chunk too. The tier flag resets when the heat falls, so each CRITICAL episode is handled once.
        viewModelScope.launch {
            thermalGovernor.tier.collect { tier ->
                if (tier != ThermalTier.CRITICAL) {
                    heatSpeechHandled = false
                    return@collect
                }
                if (heatSpeechHandled || thermalSpeechDrain || inferenceEngine.isGenerating.value || !_isSpeakingResponse.value) {
                    return@collect
                }
                finishSpeechAfterGeneration()
            }
        }
    }

    /**
     * Finishes the speech chunk in progress at CRITICAL heat when no generation is running (#2579). The notice then follows
     * the reply rule: a voice reply whose speech was awaited (speech on) is the only case that speaks it.
     */
    private fun finishSpeechAfterGeneration() {
        Log.w(TAG, "Thermal CRITICAL: finishing the speech chunk in progress")
        heatSpeechHandled = true
        val voiceTurn = awaitingVoicePlaybackCompletion && autoSpeakEnabled
        pendingVoiceReply = false
        if (voiceTurn) {
            // The notice's own speech owns completion and the single re-arm (#2579 round 3): the drained chunk's
            // SpeakingStopped must not re-open the mic while the notice waits to speak. The hold stays until that stop.
            awaitingVoicePlaybackCompletion = false
            reopenMicAfterSpeech = false
        }
        val draining = voiceOutputController.stopAfterCurrentChunk()
        val convId = conversationId ?: return
        launchThermalNotice(convId, voiceTurn, awaitPlayback = draining)
    }
    /**
    * Tracks automatic voice retries for the in-chat mic session (#790).
    * Capped at 1 (conservative — the chat UI already shows the error inline).
    * Reset on each fresh mic press via [startVoiceInput].
    */
    private var chatCommandVoiceRetryCount = 0
    private var awaitingVoicePlaybackCompletion = false
        set(value) {
            val speechEnded = field && !value
            field = value
            if (speechEnded) noteExchangeEnd()
        }

    /** #3389: the newest turn here is over, or its speech is. The time for a follow-up starts now, unless the reply still speaks. */
    private fun noteExchangeEnd() {
        val openYesNo = pendingConfirmationIntent != null || pendingPlaceDidYouMean != null ||
            forgetMemoryPending?.isAwaitingConfirmation() == true
        conversationId?.let { exchanges?.turnEnded(it, exchangeTurn, openYesNo, stillSpeaking = awaitingVoicePlaybackCompletion) }
    }

    /**
     * #3389: whether earlier messages of this chat may reach the model. On a locked phone with the setting off, only when all of
     * the chat was said on a locked phone.
     */
    private fun historyAllowed(convId: String, personalAllowed: Boolean): Boolean =
        personalAllowed || exchanges?.isAllLocked(convId) == true

    /** Full text of the reply once confirmed. A streamed reply's SpeakingStarted reports only its first sentence (#2265). */
    private var confirmedSpeechText: String? = null

    /** Voice hold of a reply still speaking after its turn ended; released when that speech ends or fails (#2000). */
    private var replySpeechHoldSeq = InferenceGenerationService.NO_HANDOFF
    /** Voice hold of the newest chat turn, for release paths outside the turn (cancel, init failure) (#2000). */
    private var activeTurnHandoffSeq = InferenceGenerationService.NO_HANDOFF

    /** #3299: the running turn answers a spoken request. False between turns, so a later reload is for the chat on screen. */
    private var spokenTurn = false
    /**
     * This ViewModel's turns still running, by user message id. Teardown ends them in [LiveTurnRegistry]; a turn the user
     * stopped also clears its marker there (#2389).
     */
    private val liveTurns = mutableMapOf<String, LiveTurn>()
    /** Voice hold a quick action passed in with its query; released once the turn holds the service (#2000). */
    private var pendingQuickActionHoldSeq = InferenceGenerationService.NO_HANDOFF
    /** Set when a spoken reply is a slot question: a one-shot mic reopens once it has played (#2083). */
    private var reopenMicAfterSpeech = false
    /** Set by [VoiceOutputEvent.SpeakingRefused]; read and cleared by the stop that ends that reply (#2372). */
    private var speechRefused = false
    /** Set by a stop while generating; the re-arm waits for generation to complete (SF2). */
    private var rearmBackAndForthAfterGeneration = false

    /** Capture session of the current chat voice input; its notes are shown (#1853, #1866). */
    private var chatVoiceSessionId: Long? = null
    private var chatVoiceAwaitingFinal = false
    private var chatVoiceNoticeJob: Job? = null
    private var chatVoiceAttemptId = 0L
    private var chatVoiceStartJob: Job? = null
    /** True while a silent-capture retry prompt is speaking (#2241). Other speech or typed text cancels it. */
    private var chatRetryPromptPending = false

    /** The re-ask just spoken, while its capture is open. A transcript that echoes it is silence (#2508). */
    private var reaskEchoPrompt: String? = null

    /** Runs each joined request's clauses once per turn id (ADR 0023 step 2). A retry gets nothing back. */
    private val clauseTurnRunner = ClauseTurnRunner()

    /**
     * True from the chat screen's ON_STOP until its next ON_RESUME (#1927). While set, no automatic
     * path may reopen the mic (back-and-forth re-arm). Mirrors ActionsViewModel.backgroundPaused (#1918).
     */
    private var backgroundPaused = false

    /** #3264: false from the chat screen's ON_STOP until its next ON_RESUME. */
    private val chatOnScreen = MutableStateFlow(true)

    /** True from the chat screen's first ON_RESUME: [chatOnScreen] starts as true before there is a screen. */
    private var screenResumed = false

    /** #2673: the reply now speaking is a held locked action's question; its end opens the lock-screen answer mic. */
    private var answerMicAfterSpeech = false

    /** Set by Home (#1927) until the chat resumes: a voice initial query queued before Home is sent as text. */
    private var stoppedByHome = false

    /** Set when a voice hand-off line from Actions may still be speaking (#2290). Chat's own turn resets leave it alone. */
    private var handoffAckMayBePlaying = false

    /** Completed when the hand-off line's SpeakingStopped arrives; the reply's first chunk waits on it (#2290). */
    private var handoffAckWait: CompletableDeferred<Unit>? = null

    /** Active voice interaction mode, or null when no voice session is running (#741). */
    private val _voiceMode = MutableStateFlow<VoiceMode?>(null)
    val voiceMode: StateFlow<VoiceMode?> = _voiceMode.asStateFlow()
    private val _mealPlannerActivity = MutableStateFlow<MealPlannerActivity?>(null)
    val mealPlannerActivity: StateFlow<MealPlannerActivity?> = _mealPlannerActivity.asStateFlow()


    /** The message ID currently being played back via the per-message speaker button (#785). */
    private val _speakingMessageId = MutableStateFlow<String?>(null)
    val speakingMessageId: StateFlow<String?> = _speakingMessageId.asStateFlow()

    /** Coroutine job for the active per-message TTS playback; null when idle. */
    private var speakMessageJob: Job? = null

    /** True once [initializeConversation] has completed and [conversationId] is set. */
    private val _conversationInitialized = MutableStateFlow(false)

    /**
     * Exposed for [ChatScreen]'s initialQuery auto-submit: fires as soon as the conversation
     * record exists, without waiting for the LLM to load. Slot-fill queries (NeedsSlot) never
     * need the model; [sendMessage] handles model loading internally for LLM-routed queries.
     */
    val isConversationReady: StateFlow<Boolean> = _conversationInitialized.asStateFlow()

    /** The chat of the route, or the new one that took its place (#3389). */
    private val observedChatId = MutableStateFlow(navConversationId.orEmpty())

    val isArchived: StateFlow<Boolean> = observedChatId.flatMapLatest { conversationRepository.observeConversationById(it) }
        .map { it?.archivedAt != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _showThinkingProcess = MutableStateFlow(true)

    /**
     * Snapshot of the currently active [ModelSettingsEntity] loaded into the inference engine.
     * Updated during engine init and after [applyModelSettingsAndStartNewChat]. Used by
     * [baseUiState] to populate temperature/top-p/top-k/thinking values reactively without
     * calling [ModelSettingsRepository.getSettings] inside the combine lambda.
     */
    private val _activeModelSettings = MutableStateFlow<ModelSettingsEntity?>(null)

    /** True while settings apply is in-flight. Used by the UI to show progress and gate sheet dismissal. */
    private val _isApplyingSettings = MutableStateFlow(false)
    private val _settingsApplyCompleted = MutableSharedFlow<Boolean>(extraBufferCapacity = 1)
    /** Combined visual customisation prefs, updated from ChatPreferences. */
    @Suppress("UNCHECKED_CAST")
    private val visualPrefs: StateFlow<VisualPrefs> = combine(
        chatPreferences.fontSize,
        chatPreferences.bubbleTheme,
        chatPreferences.userFontColor,
        chatPreferences.assistantFontColor,
        chatPreferences.wallpaperType,
        chatPreferences.wallpaperColor,
        chatPreferences.wallpaperImageUri,
    ) { values: kotlin.Array<Any?>
        ->
        VisualPrefs(
            fontSize = values[0] as Int,
            bubbleTheme = values[1] as String,
            userFontColor = values[2] as Long?,
            assistantFontColor = values[3] as Long?,
            wallpaperType = values[4] as String,
            wallpaperColor = values[5] as Long?,
            wallpaperImageUri = values[6] as String?,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, VisualPrefs())


    private data class VisualPrefs(
        val fontSize: Int = 1,
        val bubbleTheme: String = "system",
        val userFontColor: Long? = null,
        val assistantFontColor: Long? = null,
        val wallpaperType: String = "none",
        val wallpaperColor: Long? = null,
        val wallpaperImageUri: String? = null,
    )
    /** Maps bubble theme preset key to (userBubbleColor, assistantBubbleColor) ARGB longs. */
    private fun bubbleThemeColors(theme: String): Pair<Long?, Long?> =
        when (theme) {
            "ocean" -> Pair(0xFF1565C0, 0xFF0D47A1)
            "forest" -> Pair(0xFF2E7D32, 0xFF1B5E20)
            "sunset" -> Pair(0xFFE65100, 0xFFBF360C)
            "mono" -> Pair(0xFF424242, 0xFF212121)
            "lavender" -> Pair(0xFF7B1FA2, 0xFF4A148C)
            "jandal" -> Pair(0xFF4F7942, 0xFF2D5023)
            else -> null to null // system = use dynamic colour
        }


    private data class EngineCoreState(
        val isReady: Boolean,
        val isGenerating: Boolean,
        val isLoadingModel: Boolean,
        val conversationInitialized: Boolean,
        val activeBackend: BackendType?,
    )
    private data class EngineState(
        val isReady: Boolean,
        val isGenerating: Boolean,
        val isLoadingModel: Boolean,
        val conversationInitialized: Boolean,
        val activeBackend: BackendType?,
        val isPreparingResponse: Boolean,
    )
    private data class InputState(
        val messages: List<ChatMessage>,
        val inputText: String,
        val inputTextReplacement: InputTextReplacement,
        val error: String?,
        val errorRecovery: VoiceRecovery?,
        val conversationTitle: String?,
        val isSpeakingResponse: Boolean,
    )
    private val engineCoreState = combine(
        inferenceEngine.isReady,
        inferenceEngine.isGenerating,
        _isLoadingModel,
        _conversationInitialized,
        inferenceEngine.activeBackend,
    ) { isReady, isGenerating, isLoadingModel, conversationInitialized, activeBackend ->
        EngineCoreState(isReady, isGenerating, isLoadingModel, conversationInitialized, activeBackend)
    }

    private val engineState = combine(
        engineCoreState,
        _isPreparingResponse,
    ) { core, isPreparingResponse ->
        EngineState(
            core.isReady,
            core.isGenerating,
            core.isLoadingModel,
            core.conversationInitialized,
            core.activeBackend,
            isPreparingResponse,
        )
    }

    private val inputState = combine(
        combine(
            _messages,
            _inputText,
            _inputTextReplacement,
            combine(_error, _voiceRefusal) { error, refusal -> error to recoveryFor(error, refusal) },
            _conversationTitle,
        ) { messages, inputText, inputTextReplacement, (error, errorRecovery), title ->
            InputState(messages, inputText, inputTextReplacement, error, errorRecovery, title, false)
        },
        _isSpeakingResponse,
    ) { state, isSpeakingResponse ->
        state.copy(isSpeakingResponse = isSpeakingResponse)
    }

    private val gatedModels: List<KernelModel> = KernelModel.entries.filter { it.isGated && it.isRequired }

    /**
     * Combined gated statuses for all required gated models, used when deriving
     * blocking banners and availability states in Chat onboarding.
     */
    private val gatedStatuses: StateFlow<Map<KernelModel, GatedModelStatus>> =
        combine(
            gatedModels.map { model -> gatedModelStatusRepository.get(model) },
        ) { array: Array<GatedModelStatus> ->
            gatedModels.zip(array.asList()) { model, status -> model to status }
                .toMap()
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    /** #3264: this chat was on screen with a ready model once. A later reload then keeps it there instead of [ChatUiState.Loading]. */
    private var chatShown = false

    /** Base uiState without visual prefs (9-input combine). */
    private val baseUiState: StateFlow<ChatUiState> = combine(
        engineState,
        downloadManager.downloadStates,
        downloadManager.downloadSources,
        inputState,
        _showThinkingProcess,
        _activeModelSettings,
        isArchived,
        gatedStatuses,
        _modelInitializationError,
    ) { array ->
        @Suppress("UNCHECKED_CAST")
        val engine = array[0] as EngineState
        @Suppress("UNCHECKED_CAST")
        val downloadStates = array[1] as Map<KernelModel, DownloadState>
        @Suppress("UNCHECKED_CAST")
        val downloadSources = array[2] as Map<KernelModel, DownloadSource>
        @Suppress("UNCHECKED_CAST")
        val input = array[3] as InputState
        val showThinking = array[4] as Boolean
        val activeModelSettings = array[5] as ModelSettingsEntity?
        val archived = array[6] as Boolean
        @Suppress("UNCHECKED_CAST")
        val gatedStatusesMap = array[7] as Map<KernelModel, GatedModelStatus>
        val modelInitializationError = array[8] as String?
        val allDownloaded = downloadManager.areRequiredModelsDownloaded()
        val tier = downloadManager.deviceTier
        val displayModels: List<KernelModel> = if (tier == HardwareTier.FLAGSHIP) {
            KernelModel.entries.filter { it.isRequired && it != KernelModel.GEMMA_4_E2B } +
                KernelModel.GEMMA_4_E4B
        } else {
            KernelModel.entries.filter { it.isRequired }
        }

        when {
            !allDownloaded -> {
                val anyDownloading = displayModels.any { downloadStates[it] is DownloadState.Downloading }
                val progress = displayModels.map { model ->
                    ModelDownloadProgress(
                        model = model,
                        displayName = model.displayName,
                        sizeLabel = formatBytes(model.approxSizeBytes),
                        state = downloadStates[model] ?: DownloadState.NotDownloaded,
                    )
                }
                ChatUiState.ModelsNotReady(
                    isDownloading = anyDownloading,
                    modelProgress = progress,
                    downloadSources = downloadSources,
                    gatedStatuses = gatedStatusesMap,
                    conversationReadiness = ConversationModelReadiness.compute(
                        tier = tier,
                        downloadStates = downloadStates,
                    ),
                )
            }
            !archived && modelInitializationError != null &&
                (!engine.isReady || !engine.conversationInitialized) ->
                ChatUiState.ModelInitializationFailed(modelInitializationError)
            !engine.conversationInitialized -> ChatUiState.Loading
            !archived && !engine.isReady && !chatShown -> ChatUiState.Loading
            else -> ChatUiState.Ready(
                conversationId = conversationId ?: "",
                conversationTitle = input.conversationTitle,
                messages = input.messages,
                isGenerating = engine.isGenerating,
                isSpeakingResponse = input.isSpeakingResponse,
                inputText = input.inputText,
                inputTextReplacementRevision = input.inputTextReplacement.revision,
                inputTextReplacementText = input.inputTextReplacement.text,
                error = input.error,
                errorRecovery = input.errorRecovery,
                isLoadingModel = engine.isLoadingModel,
                isReloadingModel = !archived && !engine.isReady,
                isPreparingResponse = engine.isPreparingResponse,
                showThinkingProcess = showThinking,
                modelCapabilities = activeModel?.capabilities,
                temperature = activeModelSettings?.temperature ?: 0.7f,
                topP = activeModelSettings?.topP ?: 0.9f,
                topK = activeModelSettings?.topK ?: 64,
                activeBackend = engine.activeBackend,
                // ---- Visual customisation (#906) — filled from visualPrefs below ----
                fontSize = 1,
                bubbleTheme = "system",
                bubbleThemeUserColor = null,
                bubbleThemeAssistantColor = null,
                userFontColor = null,
                assistantFontColor = null,
                wallpaperType = "none",
                wallpaperColor = null,
                wallpaperImageUri = null,
            ).also { chatShown = true }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatUiState.Loading,
    )

    /** Merges base uiState with visual prefs so changes emit immediately. */
    val uiState: StateFlow<ChatUiState> = combine(
        baseUiState,
        visualPrefs,
    ) { base, vp ->
        if (base !is ChatUiState.Ready) return@combine base
        base.copy(
            fontSize = vp.fontSize,
            bubbleTheme = vp.bubbleTheme,
            bubbleThemeUserColor = bubbleThemeColors(vp.bubbleTheme).first,
            bubbleThemeAssistantColor = bubbleThemeColors(vp.bubbleTheme).second,
            userFontColor = vp.userFontColor,
            assistantFontColor = vp.assistantFontColor,
            wallpaperType = vp.wallpaperType,
            wallpaperColor = vp.wallpaperColor,
            wallpaperImageUri = vp.wallpaperImageUri,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ChatUiState.Loading,
    )

    init {
        // Load verbose logging preference from DataStore (safe in core:memory module)
        viewModelScope.launch {
            verboseLoggingPreferenceUseCase.loadAndApplyVerboseLoggingPreference()
        }
        viewModelScope.launch {
            voiceOutputPreferences.spokenResponsesEnabled.collect { enabled ->
                spokenResponsesEnabled = enabled
                if (!enabled) {
                    awaitingVoicePlaybackCompletion = false
                    pendingVoiceReply = false
                    _voiceMode.value = null
                    _voiceCaptureState.value = VoiceCaptureState.Idle
                    _voicePlaybackState.value = VoicePlaybackState.Idle
                    stopVoicePlayback()
                }
            }
        }
        viewModelScope.launch {
            // #2501: the Quick Actions toggle warms every engine, as before. Chat voice replies warm Inflect only,
            // because Kokoro's warm-up follows the Quick Actions toggle (KokoroBackgroundWarmUp). Re-runs on each
            // off-to-on change.
            combine(
                voiceOutputPreferences.spokenResponsesEnabled,
                voiceOutputPreferences.autoSpeak,
                voiceOutputPreferences.selectedEngine,
            ) { quickActionsSpoken, chatVoiceReplies, engine ->
                quickActionsSpoken || (chatVoiceReplies && engine == VoiceOutputEngine.InflectMicroExperimental)
            }
                .distinctUntilChanged()
                .collect { warmNeeded -> if (warmNeeded) voiceOutputController.warmUp() }
        }
        viewModelScope.launch {
            voiceOutputPreferences.autoSpeak.collect { enabled ->
                autoSpeakEnabled = enabled
                autoSpeakPreference = enabled
            }
        }
        viewModelScope.launch {
            voiceOutputPreferences.placeDidYouMeanEnabled.collect { enabled ->
                if (!enabled) pendingPlaceDidYouMean = null
            }
        }
        // #1850: warm the selected recognizer off the main thread as the chat opens. Holds no mic.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { voiceInputController.prewarm() }
        viewModelScope.launch {
            voiceInputController.events.collect { event ->
                when (event) {
                    // #2027: the pre-start event only moves the wake mic; readiness state stays with ListeningStarted.
                    is VoiceInputEvent.ListeningRequested -> Unit
                    is VoiceInputEvent.ListeningStarted -> {
                        if (!isChatMicEvent(event.mode) || !ownsCommandVoiceCapture(event.captureSessionId)) return@collect
                        startListeningCuePlayer.playCue(StartListeningCueContext.FOREGROUND)
                        _listeningHaptics.trySend(Unit)
                        val currentTranscript = (voiceCaptureState.value as? VoiceCaptureState.Listening)
                            ?.transcript
                            .orEmpty()
                        _voiceCaptureState.value = VoiceCaptureState.Listening(currentTranscript)
                    }
                    is VoiceInputEvent.SpeechDetected -> Unit
                    is VoiceInputEvent.SpeechEnded -> {
                        if (!isChatMicEvent(event.mode) || !ownsCommandVoiceCapture(event.captureSessionId)) return@collect
                        chatVoiceAwaitingFinal = true
                        (_voiceCaptureState.value as? VoiceCaptureState.Listening)?.let { listening ->
                            _voiceCaptureState.value = VoiceCaptureState.Processing(listening.transcript)
                        }
                    }
                    is VoiceInputEvent.PartialTranscript -> {
                        if (!isChatMicEvent(event.mode) || !ownsCommandVoiceCapture(event.captureSessionId)) return@collect
                        _voiceCaptureState.value = VoiceCaptureState.Listening(event.text)
                    }
                    is VoiceInputEvent.Transcript -> {
                        if (!isChatMicEvent(event.mode) || !ownsCommandVoiceCapture(event.captureSessionId)) return@collect
                        chatVoiceAwaitingFinal = false
                        val echoedPrompt = reaskEchoPrompt
                        reaskEchoPrompt = null
                        if (echoedPrompt != null && isRetryPromptEcho(event.text, echoedPrompt)) {
                            discardEchoedReask()
                            return@collect
                        }
                        if (event.fromPartial && !acceptsPartialAnswer(event.text)) {
                            // #2865: a cut-off partial that does not answer the open question is a silent miss, never a
                            // command. Resets mirror discardEchoedReask.
                            awaitingVoicePlaybackCompletion = false
                            pendingVoiceReply = false
                            voicePresynthesis.discard()
                            val handedOff = chatVoiceSessionId?.let { voiceInputController.latestNoticeFor(it) } != null
                            onSilentChatCapture(PARTIAL_NOT_ANSWER_MESSAGE, handedOff)
                            return@collect
                        }
                        submitVoiceTranscript(event.text)
                    }
                    is VoiceInputEvent.Error -> {
                        if (!isChatMicEvent(event.mode) || !ownsCommandVoiceCapture(event.captureSessionId)) return@collect
                        awaitingVoicePlaybackCompletion = false
                        pendingVoiceReply = false
                        voicePresynthesis.discard()
                        val echoedPrompt = reaskEchoPrompt
                        reaskEchoPrompt = null
                        val heard = event.heardText?.takeUnless { echoedPrompt != null && isRetryPromptEcho(it, echoedPrompt) }
                        if (heard != null && handleHeardText(heard)) return@collect
                        // #790: Retry before surfacing the error to the user. #1853: not after
                        // an asr4all hand-off; a retry would start the failing native recognizer again.
                        val handedOff = chatVoiceSessionId?.let { voiceInputController.latestNoticeFor(it) } != null
                        onSilentChatCapture(event.message, handedOff, retryBlocked = voiceInputController.handOffBlocksRetry(event))
                    }
                    is VoiceInputEvent.ListeningStopped -> {
                        if (!isChatMicEvent(event.mode) || !ownsCommandVoiceCapture(event.captureSessionId)) return@collect
                        // #2508: a capture that stops without a final transcript is judged here. A Processing capture
                        // still waits for its Transcript, which consumes the prompt.
                        val echoedPrompt = reaskEchoPrompt
                        if (_voiceCaptureState.value !is VoiceCaptureState.Processing) reaskEchoPrompt = null
                        when (val currentState = _voiceCaptureState.value) {
                            is VoiceCaptureState.Listening -> {
                                if (event.cancelled || currentState.transcript.isBlank()) {
                                    _voiceMode.value = null
                                    _voiceCaptureState.value = VoiceCaptureState.Idle
                                } else if (echoedPrompt != null && isRetryPromptEcho(currentState.transcript, echoedPrompt)) {
                                    discardEchoedReask()
                                } else {
                                    submitVoiceTranscript(currentState.transcript)
                                }
                            }
                            is VoiceCaptureState.Processing -> if (event.cancelled && chatVoiceAwaitingFinal) {
                                chatVoiceAwaitingFinal = false
                                _voiceMode.value = null
                                _voiceCaptureState.value = VoiceCaptureState.Idle
                            }
                            else -> if (event.cancelled) {
                                _voiceMode.value = null
                                _voiceCaptureState.value = VoiceCaptureState.Idle
                            }
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            voiceOutputController.events.collect { event ->
                when (event) {
                    // Once per process, counted only when someone is listening: an event with no screen subscribed
                    // must not spend the one notice (#2522).
                    VoiceOutputEvent.KokoroMemoryFallback -> if (
                        _events.subscriptionCount.value > 0 && memoryNoticeShown.compareAndSet(false, true)
                    ) {
                        _events.emit(UiEvent.KokoroMemoryFallbackNotice)
                    }
                    VoiceOutputEvent.SpeakingRefused -> speechRefused = true
                    is VoiceOutputEvent.SpeakingStarted -> {
                        // The dropped hold's stop is emitted before the next reply's start (SpeakingStopGate), so its
                        // flag is spent here; a later stop belongs to this reply.
                        voicePresynthesis.consumeStaleStop()
                        _isSpeakingResponse.value = true
                        if (
                            _voiceCaptureState.value !is VoiceCaptureState.Preparing &&
                            _voiceCaptureState.value !is VoiceCaptureState.Listening
                        ) {
                            _voiceCaptureState.value = VoiceCaptureState.Idle
                        }
                        _voicePlaybackState.value = VoicePlaybackState.Speaking(confirmedSpeechText ?: event.text)
                    }
                    VoiceOutputEvent.SpeakingStopped -> {
                        // Audio focus was refused for this session: nothing here reopens the mic (#2372).
                        val refused = speechRefused
                        speechRefused = false
                        if (voicePresynthesis.consumeStaleStop()) {
                            // A dropped streamed hold reports its stop late. A reply that is already speaking keeps its state.
                            if (!awaitingVoicePlaybackCompletion) {
                                confirmedSpeechText = null
                                _isSpeakingResponse.value = false
                                _voicePlaybackState.value = VoicePlaybackState.Idle
                            }
                            return@collect
                        }
                        if (handoffAckMayBePlaying) {
                            // The Actions hand-off line ended. This turn's reply has not spoken yet, so its hold and
                            // completion state stay for the reply's own stop (#2290).
                            handoffAckMayBePlaying = false
                            handoffAckWait?.complete(Unit)
                            _isSpeakingResponse.value = false
                            _voicePlaybackState.value = VoicePlaybackState.Idle
                            return@collect
                        }
                        handoffAckWait?.complete(Unit)
                        confirmedSpeechText = null
                        _isSpeakingResponse.value = false
                        _voicePlaybackState.value = VoicePlaybackState.Idle
                        // Clear per-message speaker icon when streaming playback ends.
                        // The speakMessageJob finishes as soon as chunks are queued (not when
                        // audio finishes), so we rely on this event to reset the icon.
                        if (_speakingMessageId.value != null) {
                            _speakingMessageId.value = null
                            speakMessageJob = null
                        }
                        val shouldHandleCompletion = awaitingVoicePlaybackCompletion
                        val reopenForSlotQuestion = reopenMicAfterSpeech
                        val answerMicForHold = answerMicAfterSpeech
                        awaitingVoicePlaybackCompletion = false
                        releaseReplySpeechHold()
                        reopenMicAfterSpeech = false
                        answerMicAfterSpeech = false
                        if (!shouldHandleCompletion) return@collect
                        _voiceCaptureState.value = VoiceCaptureState.Idle
                        when {
                            // The question may not have been heard (focus was refused): voice mode ends, the mic stays closed,
                            // and the text stays on screen. On a locked phone the held action's lapse still runs (#2372).
                            refused -> {
                                _voiceMode.value = null
                                if (answerMicForHold) scheduleLockedAnswerLapse()
                            }
                            // #2673: on a locked phone the chat's own mic cannot open, so the lock-screen overlay asks once.
                            answerMicForHold && LockedActionGate.isHeldIn(conversationId) && LockedActionGate.isLockedNow() -> {
                                _voiceMode.value = null
                                if (!LockedActionGate.requestAnswerMic()) scheduleLockedAnswerLapse()
                            }
                            _voiceMode.value == VoiceMode.BackAndForth -> rearmVoiceInput()
                            // One-shot slot question: reopen the mic once (#2083). Other one-shot answers end here.
                            reopenForSlotQuestion && _voiceMode.value == VoiceMode.OneShot && !backgroundPaused -> rearmVoiceInput()
                            else -> _voiceMode.value = null
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            // Volume key or media Stop (#1873). Only the screen whose reply is playing owns this stop
            // (SF2): a background chat or an Actions stop must not re-arm listening here.
            speechStopCoordinator.stopRequests.collect {
                handoffAckMayBePlaying = false
                val ownsPlayback = awaitingVoicePlaybackCompletion || voicePresynthesis.isReleased
                stopVoicePlayback(SpeechStopReason.USER) // clears awaitingVoicePlaybackCompletion
                if (!ownsPlayback || _voiceMode.value != VoiceMode.BackAndForth) return@collect
                if (inferenceEngine.isGenerating.value) {
                    rearmBackAndForthAfterGeneration = true
                    return@collect
                }
                _voiceCaptureState.value = VoiceCaptureState.Idle
                rearmVoiceInput()
            }
        }
        viewModelScope.launch {
            // A deferred re-arm (stop requested while generating) fires once generation completes.
            inferenceEngine.isGenerating.collect { generating ->
                if (generating || !rearmBackAndForthAfterGeneration) return@collect
                rearmBackAndForthAfterGeneration = false
                if (_voiceMode.value == VoiceMode.BackAndForth && !_isSpeakingResponse.value) {
                    _voiceCaptureState.value = VoiceCaptureState.Idle
                    rearmVoiceInput()
                }
            }
        }
        viewModelScope.launch { initializeConversation() }
        nzTruthSeedingService.seedIfNeeded()
        viewModelScope.launch {
            // Don't load the model for archived conversations — they are read-only and need no inference.
            // Read directly from the repository (not the StateFlow, which defaults to false) so we get
            // the real archived state before deciding.
            val archived = conversationRepository.observeConversationById(navConversationId ?: "")
                .map { it?.archivedAt != null }
                .firstOrNull() ?: false
            if (!archived) {
                // E4B first — GPU compilation needs every byte of headroom.
                initEngineWhenReady()
            }
        }
        viewModelScope.launch {
            // Re-initialize automatically when Android evicts the engine under memory pressure
            // (#609). We wait for the NEXT ON_START lifecycle event (not current state) because:
            // - TRIM_MEMORY_UI_HIDDEN fires while ProcessLifecycleOwner still reports STARTED
            //   (700ms debounce before ON_STOP dispatches), so withStarted{} returns immediately
            // - We need the user to have the app actually open, not just screen-on briefly
            // - waitForScreenInteractive() in initialize() is a safety net if screen goes off
            //   mid-init, but the real gate should be app-in-foreground
            inferenceEngine.evictionEvents.collect {
                // Don't re-init for archived conversations.
                if (isArchived.value) return@collect
                Log.i("ChatViewModel", "Engine evicted — waiting for app to open before re-init (#609)")
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine { cont ->
                        val lifecycle = ProcessLifecycleOwner.get().lifecycle
                        val currentState = lifecycle.currentState
                        if (!shouldWaitForAppForegroundAfterEviction(currentState)) {
                            if (cont.isActive) cont.resume(Unit)
                            return@suspendCancellableCoroutine
                        }
                        val observer = object : LifecycleEventObserver {
                            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                                if (event == Lifecycle.Event.ON_START) {
                                    lifecycle.removeObserver(this)
                                    if (cont.isActive) cont.resume(Unit)
                                }
                            }
                        }
                        lifecycle.addObserver(observer)
                        cont.invokeOnCancellation { lifecycle.removeObserver(observer) }
                    }
                }
                // #3264: the "Hey Jandal" pop-up also counts as the app being open. Only the chat itself, on screen, needs its
                // model back: a load behind a timer request blocks the GPU, and with it the screen and the answer, for 6 s.
                chatOnScreen.mapLatest { shown -> if (shown) delay(CHAT_RELOAD_SETTLE_MS); shown }.first { it }
                Log.i("ChatViewModel", "Chat opened by user — re-initializing engine after eviction")
                initEngineWhenReady()
            }
        }
        viewModelScope.launch {
            jandalPersona.personaMode.collect {
                if (inferenceEngine.isReady.value) {
                    installFullSystemPrompt()
                }
            }
        }
    }

    /** Installs [prompt] in the engine and records whether it carries personal context (profile or history). #2673. */
    private suspend fun installSystemPrompt(prompt: String, personal: Boolean) {
        inferenceEngine.updateSystemPrompt(prompt)
        enginePromptPersonal = personal
    }

    private suspend fun buildSystemPrompt(
        historyTurns: List<Pair<String, String>> = emptyList(),
        isFirstReply: Boolean = conversationMessages(dropLast = 0).none { it.role == ChatMessage.Role.ASSISTANT },
        identityTier: IdentityTier = IdentityTier.FULL,
        includeCurrentDateTime: Boolean = true,
        includeProfile: Boolean = LockedActionGate.personalReadsAllowed(),
    ): String {
        val profile = if (includeProfile) userProfileRepository.get() else ""
        val personaMode = jandalPersona.currentPersonaMode
        val dateTime = if (includeCurrentDateTime) {
            LocalDateTime.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy, HH:mm", Locale.ENGLISH))
        } else {
            ""
        }
        val isoDate = if (includeCurrentDateTime) {
            LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ENGLISH))
        } else {
            ""
        }
        return buildString {
            when (identityTier) {
                IdentityTier.FULL -> {
                    append(
                        when (personaMode) {
                            PersonaMode.FULL -> com.kernel.ai.core.inference.DEFAULT_SYSTEM_PROMPT
                            PersonaMode.HALF -> HALF_JANDAL_SYSTEM_PROMPT
                            PersonaMode.BORING -> BORING_AI_SYSTEM_PROMPT
                        }
                    )
                    // Session vocab is stable per conversation — safe to bake into system prompt.
                    // Greeting instruction is injected per-turn (in the user prompt context)
                    // so it can change from "Kia ora" on turn 1 to "no greeting" on turn 2+
                    // without needing an expensive system prompt reset that clears the KV cache.
                    jandalPersona.buildSessionVocab(personaMode)
                        .takeIf { it.isNotBlank() }
                        ?.let { append("\n\n$it") }
                }
                IdentityTier.MINIMAL -> {
                    append(
                        if (personaMode == PersonaMode.BORING) {
                            BORING_MINIMAL_SYSTEM_PROMPT
                        } else {
                            MINIMAL_SYSTEM_PROMPT
                        }
                    )
                }
            }
            if (includeCurrentDateTime) {
                append("\n\n[Current date and time]\n$dateTime (ISO: $isoDate)")
            }
            // Skip the profile for minimal (Actions) tier to save tokens.
            if (identityTier == IdentityTier.FULL && includeProfile) {
                // Prefer structured YAML injection (compact, ~200 tokens) over raw text (~750 tokens).
                val structured = userProfileRepository.getStructured()
                // Budget against the engine's allocated window, not the saved row (which may sit above this phone's cap).
                // Before the first init this is the saved row. The pre-init prompt is replaced after init or on the first turn's replay.
                val contextWindowSize = inferenceEngine.resolvedMaxTokens.value.takeIf { it > 0 } ?: activeContextWindowSize
                val maxProfileChars = modelSettingsRepository.getMaxUserProfileChars(contextWindowSize)
                if (structured != null && !structured.isEmpty()) {
                    append("\n\n[User Profile]\n${structured.toYaml().take(maxProfileChars)}")
                } else if (profile.isNotBlank()) {
                    // Fallback to raw text if no structured data yet
                    val injectedProfile = profile.take(maxProfileChars)
                    append("\n\n[User Profile]\n$injectedProfile")
                }
            }
            // Recent turns are replayed on every tier, so a tool turn's reset keeps its context (#2410).
            if (historyTurns.isNotEmpty()) {
                append("\n\n[Previous conversation context]\n")
                for ((user, assistant) in historyTurns) {
                    append("User: $user\nAssistant: $assistant\n")
                }
                append("[End of previous conversation context]")
            }
        }
    }

    private fun estimateSystemAndToolPromptTokens(systemPrompt: String): Int {
        return FixedPromptTokenBudget.estimateFixedPromptTokens(
            systemPromptTokens = contextWindowManager.estimateTokens(systemPrompt),
            measuredToolDeclarationTokens = measuredToolDeclarationTokenEstimate,
            fallbackToolDeclarationTokens = fallbackNativeToolDeclarationTokenEstimate,
        )
    }

    /**
     * Records the context size after a completed turn (#2409). A native count replaces the app estimate and
     * anchors the next reset projection; without one, the turn's estimate is added to the running estimate.
     */
    private fun recordTurnContextTokens(nativeTokens: Int?, estimatedTurnTokens: Int) {
        val previousNativeTokens = nativeContextTokens
        val appEstimateAfterTurn = estimatedTokensUsed + estimatedTurnTokens
        val epoch = inferenceEngine.conversationEpoch.value
        lastExchangeGrowth = if (nativeTokens != null && previousNativeTokens != null && epoch == nativeContextEpoch) {
            nativeTokens - previousNativeTokens
        } else {
            null
        }
        nativeContextEpoch = epoch
        if (nativeTokens != null) {
            lastNativeTurnGrowth = previousNativeTokens?.let { nativeTokens - it }
            nativeContextTokens = nativeTokens
            estimatedTokensUsed = nativeTokens
        } else {
            nativeContextTokens = null
            lastNativeTurnGrowth = null
            estimatedTokensUsed = appEstimateAfterTurn
        }
        logTurnContext(nativeTokens, appEstimateAfterTurn)
    }

    /**
     * Stores what a replay of the turn that just ended costs in native tokens (#2880). Call it after [recordTurnContextTokens],
     * only for a one-pass turn with no tool call whose saved reply is what the model wrote: the growth of any other turn also
     * holds text that is not in the exchange. [sentPrompt] ends with [userText]. Without a usable growth, nothing is stored and
     * the replay is costed from the text.
     */
    private fun storeExchangeTokens(replyId: String, sentPrompt: String, userText: String, reply: String, thinking: String?) {
        val tokens = exchangeReplayTokens(
            nativeGrowth = lastExchangeGrowth,
            user = userText,
            assistant = reply,
            notReplayed = sentPrompt.removeSuffix(userText) + thinking.orEmpty(),
        ) ?: return
        _messages.update { msgs -> msgs.map { if (it.id == replyId) it.copy(exchangeTokens = tokens) else it } }
        // Launched, so the turn body gains no suspension point. If the save is lost, the replay is costed from the text.
        viewModelScope.launch { conversationRepository.saveExchangeTokens(replyId, tokens) }
    }

    /**
     * The `turn_context` line (#2419). [extra] adds fields to it. The blank-response path logs through here too,
     * without changing the state that [recordTurnContextTokens] keeps.
     */
    private fun logTurnContext(nativeTokens: Int?, appEstimate: Int, extra: String = "") {
        Log.d(
            "KernelOOM",
            "turn_context native_tokens=${nativeTokens ?: "none"} app_estimate=$appEstimate " +
                "window=$activeContextWindowSize$extra",
        )
    }

    /**
     * The flow for one generation pass: a debug load_skill probe, a thinking-off send, or a normal send. The final retry runs on a thinking-off conversation and is
     * not cut by the thought budget, but the engine's send timeout still ends it if it never answers (#2591). A low-room pass only withholds the per-send flag and can
     * still be cut (#2419). A cut before any visible text ends the pass with an empty completion, so the blank-response path
     * shows the fallback: an action tool's confirmation, or a blank pass after a read tool's user-facing result (#2595). A cut
     * after visible text keeps the partial reply and sets its UI-only interruptedNotice (#2595).
     */
    private fun passGeneration(
        prompt: String,
        debugGenerationId: String?,
        abortProbe: Boolean,
        continuationProbe: Boolean,
        thinkingPlan: ThinkingPlan,
        finalRetry: Boolean,
        turnGate: FramedTurnGate?,
        memorySourceIds: List<String>,
    ): Flow<GenerationResult> {
        // #2324: the single point where a turn commits to the model. Slot fills and skill-only routes never reach it.
        if (thermalRefusesModelTurn()) return flowOf(GenerationResult.Error(THERMAL_CRITICAL_NOTICE))
        val source = when {
            abortProbe -> inferenceEngine.generateDebugLoadSkillAbortProbe(debugTraceId = debugGenerationId)
            continuationProbe -> inferenceEngine.generateDebugLoadSkillNativeContinuationProbe(debugTraceId = debugGenerationId)
            thinkingPlan.choice == ThinkingChoice.OFF -> inferenceEngine.generateWithoutThinking(
                prompt,
                debugTraceId = if (BuildConfig.DEBUG) debugGenerationId else null,
                finalRetry = finalRetry,
            )
            thinkingPlan.budgetTokens != null -> inferenceEngine.generateWithThinkingBudget(
                prompt,
                thinkingTokenBudget = checkNotNull(thinkingPlan.budgetTokens),
                debugTraceId = if (BuildConfig.DEBUG) debugGenerationId else null,
            )
            BuildConfig.DEBUG && debugGenerationId != null -> inferenceEngine.generateWithDebugTrace(prompt, debugGenerationId)
            else -> inferenceEngine.generate(prompt)
        }
        val turnConversationId = conversationId
        // #2668: the tool gate is armed for exactly this generation, under the toolset's lock, so an overlapping turn or
        // another chat ViewModel sharing the toolset cannot clear or replace it. Sends are not blocked. The lock also covers
        // each turn's post-processing after the generation ends (latency only).
        return flow {
            kernelAIToolSet.withFramedTurnGate(turnGate) {
                kernelAIToolSet.setTurnSourceMessages(memorySourceIds)
                // #2452: save_memory checks the model's text against what the user said in this chat.
                kernelAIToolSet.setTurnConversation(turnConversationId)
                emitAll(source)
            }
        }
    }

    /** What this turn's user message asked for, so which claims of a finished action in the reply are checked (#2864, #3040, #2920). */
    private class ClaimChecks(
        val message: String,
        val gate: FramedTurnGate?,
        /** A timer or an alarm from an earlier turn was there when this turn started. */
        val earlierClockRuns: Boolean,
        val dataChange: Boolean,
        val forget: ForgetWording.Asked,
        val removal: RemovalAsked,
        val removalsBefore: Long,
    ) {
        val savedMemory: String? get() = gate?.savedMemory
        val statesBirthday: Boolean = statesBirthday(message)
    }

    /** The checks of the model turn that runs or ran last, for [finalReplyText]. Null before its message is read. */
    private var turnClaims: ClaimChecks? = null

    private suspend fun startClaimChecks(
        text: String,
        previousReply: String?,
        dataChange: Boolean,
        forget: ForgetWording.Asked,
        gate: FramedTurnGate?,
        removalsBefore: Long,
    ): ClaimChecks {
        val removedEarlier = removalsBefore > removalsAtOpen ||
            removedBefore(_messages.value.asSequence().filter { it.role == ChatMessage.Role.ASSISTANT }.map { it.content })
        val earlierClockRuns = asksForClock(text) && clockRepository?.let { it.getAllTimers().isNotEmpty() || it.observeActiveAlarms().first().isNotEmpty() } == true
        val claims = ClaimChecks(text, gate, earlierClockRuns, dataChange, forget, removalAsked(text, previousReply, removedEarlier), removalsBefore)
        turnClaims = claims
        forgetMessage = text.takeIf { forget != ForgetWording.Asked.NO }
        // What the router removed in this turn is told to the model, so voice may start with it.
        val removalForVoice = if (RemovalRuns.count() > removalsBefore) RemovalAsked.NO else claims.removal
        voicePresynthesis.startTurn(dataChange, gate?.savedMemory, forget, removalForVoice, lead = pendingLeadSpeech, statesBirthday = claims.statesBirthday)
        val isRequest = claims.statesBirthday || dataChange || forget != ForgetWording.Asked.NO || claims.removal > RemovalAsked.ORDINARY
        streamedClaims = StreamedClaimGuard(holdsEverySentence = isRequest, isOff = !isRequest && claims.removal == RemovalAsked.NO) { text -> withoutFalseClaims(text, claims).let { withoutBirthdayClaim(it) ?: it } }
        return claims
    }

    /** [reply] as the user sees it: a claim of a change that no tool made in this turn is replaced by a true line. */
    private fun withoutFalseClaims(reply: String, claims: ClaimChecks): String {
        val text = oneDeedPerSentence(reply)
        return withoutFalseSentences(text, claims).let { if (it == text) reply else it }
    }

    private fun withoutFalseSentences(reply: String, claims: ClaimChecks): String = replyWithoutUnexecutedChange(
        reply,
        userAskedForDataChange = claims.dataChange,
        toolRanThisTurn = kernelAIToolSet.actionRanInTurn(),
        savedMemory = claims.savedMemory,
        forgetAsked = claims.forget,
        deletionMayHaveRun = kernelAIToolSet.deletionMayHaveRunInTurn(),
        saveReported = saveReported(),
        removalAsked = claims.removal,
        removalRan = RemovalRuns.count() > claims.removalsBefore,
    )

    /** The finished [reply] to [message]: no false claim of a removal, a save, a clock or a call, and one true line for what was not done. */
    private fun honestReply(reply: String, claims: ClaimChecks): String = aroundOwnLines(reply, claims) { callClaims.whole(honestWords(it, claims)) }

    /** The app's own lines of the reply that [aroundOwnLines] checks now. */
    private var linesAside: List<String> = emptyList()

    /** [check] on the model's words in [reply]. The app's own lines are set aside before it and put back once. */
    private fun aroundOwnLines(reply: String, claims: ClaimChecks?, check: (String) -> String): String {
        val reports = RefusedCallReply.emergencyLines() + listOfNotNull(askedSaveReport, kernelAIToolSet.saveReportInTurn(), kernelAIToolSet.saveConfirmationsInTurn()) + kernelAIToolSet.actionConfirmationsInTurn()
        val outer = linesAside
        linesAside = outer + OwnLines(reply, OwnLines.FIXED + reports).all
        val checked = try { OwnLines.around(reply, OwnLines.FIXED + reports, check) } finally { linesAside = outer }
        return if (checked == reply || claims == null) checked else withOneHonestLine(checked, somethingRan(claims))
    }

    /** The model's [words], without the app's own lines, as the user sees them. */
    private fun honestWords(words: String, claims: ClaimChecks): String {
        // Nobody spoke of a calendar: "I start a late shift on Mondays" gets no line about one (#3053).
        if (!isCalendarLineDue(words)) return withoutUnmadeChanges(words, claims)
        return calendarReply(words, claims)
    }

    /**
     * What the app says in place of sentences that went from the model's [words]: what the actions that worked said, when [left] does not say it,
     * and what else was not done. The checks judge the model's own words, so a claim in a sentence that went is denied too (#3162, #3178).
     */
    private fun linesFor(words: String, left: String, claims: ClaimChecks?, check: (String, ClaimChecks) -> String): List<String> {
        val done = kernelAIToolSet.actionConfirmationsInTurn()
        val denials = claims?.let { OwnLines(check(words, it), OwnLines.FIXED + done).all }.orEmpty().filter { it in OwnLines.FIXED } - FramedTurnGate.SAY_THE_REST_AGAIN
        return done.filter { it !in left } + denials
    }

    /** The reply when no event was added (#3178): [linesFor], then the app's line and offer. After a refused call none of the model's [words] stays. */
    private fun calendarReply(words: String, claims: ClaimChecks?): String {
        if (!kernelAIToolSet.calendarCreateRefusedThisTurn()) {
            val left = withoutCalendarClaims(words)
            val own = OwnLines(claims?.let { withoutUnmadeChanges(left, it) } ?: left, OwnLines.FIXED)
            val lines = if (left == words) emptyList() else linesFor(words, left, claims, ::withoutUnmadeChanges) - UnexecutedDataChange.ADD.honestReply
            return ((lines + own.all).distinct() + withCalendarRefusal(own.words)).joinToString("\n\n")
        }
        val others = OtherParts.besideEvent((claims ?: turnClaims)?.message.orEmpty(), hasCodeLine = kernelAIToolSet.codeRefusedInTurn())
        val lines = linesFor(words, left = "", claims, ::withoutUnmadeChanges) - UnexecutedDataChange.ADD.honestReply
        val said = linesAside.filter { line -> line in kernelAIToolSet.actionConfirmationsInTurn() || UnexecutedDataChange.entries.any { it.honestReply == line } }
        val handled = (lines + said).distinct().size + kernelAIToolSet.gateRefusalsInTurn().size + (if (kernelAIToolSet.clockStoppedInTurn()) 1 else 0)
        val again = FramedTurnGate.SAY_THE_REST_AGAIN.takeIf { !others.open(handled).isEmpty() }
        return (lines + withCalendarRefusal(again.orEmpty())).joinToString("\n\n")
    }

    /** [reply] without its claims about a refused code (#3162): the app's line on it and [linesFor] stand there instead. Null when it claims nothing. */
    private fun codeReply(reply: String, otherActionRan: Boolean, otherSaved: Boolean = false, told: Boolean = false, confirmations: String = ""): String? {
        val left = withoutCodeClaims(reply, otherActionRan, otherSaved, told) ?: return null
        val claims = turnClaims
        val lines = linesFor(reply, left, claims, ::honestWords) - UnexecutedDataChange.SAVE.honestReply
        val (offer, first) = lines.partition { it == CalendarEventRequest.OFFER_TO_ADD }
        val lost = reply.split(KEEPS_BOUNDARY).filter { it.trim() !in left }.joinToString("")
        val isLost = claims != null && OtherParts.besideCode(claims.message).open(first.size + (if (confirmations.isBlank()) 0 else 1)).areLost(lost, (first + left).joinToString(" "))
        val rest = if (isLost) listOf(FramedTurnGate.NOTHING_ELSE_DONE, left, FramedTurnGate.SAY_THE_REST_AGAIN) else listOf(left)
        val text = (listOf(confirmations, SECRET_NOT_SAVED) + first + rest + offer).filter { it.isNotBlank() }.joinToString("\n\n")
        return if (claims == null) text else withOneHonestLine(text, somethingRan(claims))
    }

    private fun somethingRan(claims: ClaimChecks): Boolean =
        kernelAIToolSet.actionRanInTurn() || RemovalRuns.count() > claims.removalsBefore || saveReported() || claims.savedMemory != null

    private fun withoutUnmadeChanges(reply: String, claims: ClaimChecks): String {
        val text = oneDeedPerSentence(reply)
        val checked = honestAboutClock(withoutFalseSentences(text, claims), claims)
        if (checked == text) return reply
        // The removal check can drop a sentence that also claims a clock, so the clock check judges the model's own words too.
        val lines = listOf(UnexecutedDataChange.SET, UnexecutedDataChange.NOTHING_DONE).map { it.honestReply }
        val isClockDenied = lines.any { it in checked } || honestAboutClock(text, claims) == text
        return withoutRepeatedDenial(withOneHonestLine(if (isClockDenied) checked else "${lines[0]}\n\n$checked", somethingRan(claims)))
    }

    /** After a refused call, "I haven't done anything else." (#3167) already says that nothing was removed or set. */
    private fun withoutRepeatedDenial(reply: String): String {
        if (FramedTurnGate.NOTHING_ELSE_DONE !in reply) return reply
        return listOf(UnexecutedDataChange.SET, UnexecutedDataChange.REMOVE, UnexecutedDataChange.NOTHING_DONE)
            .fold(reply) { text, change -> text.replace(change.honestReply, "") }.trim()
    }

    /** The true line when [reply] claims a removal and another change and neither was made, else null. */
    private fun neitherDone(reply: String, claims: ClaimChecks): String? =
        honestReply(reply, claims).takeIf { UnexecutedDataChange.NOTHING_DONE.honestReply in it }

    /** [reply] of a turn that ends with a question about a clock (#3141), with a true line for a removal that it only claims (#2920). */
    private fun withoutFalseRemoval(reply: String, claims: ClaimChecks): String =
        if (RemovalRuns.count() > claims.removalsBefore || !claimsRemoval(reply, claims.removal)) reply
        else withoutRepeatedDenial(listOf(withoutRemovalClaims(reply, claims.removal), UnexecutedDataChange.REMOVE.honestReply).filter { it.isNotBlank() }.joinToString("\n\n"))

    /** The part of a reply cut off by the user that may be kept (#2920): what the screen showed, or the true line for a claim it held back. */
    private fun withoutUncheckedClaim(streamed: String): String {
        val shown = streamedClaims.shown(streamed)
        return when {
            !streamedClaims.isBlocked -> shown
            // A claim about the code is taken out first, or it would take the rest of the answer with it. [finalReplyText] checks the other claims.
            kernelAIToolSet.codeRefusedInTurn() -> streamedClaims.finished(streamed)
            else -> streamedClaims.honest(streamed)
        }
    }

    /** A tool ran, or a save was refused (#2452): the streamed text may not be the reply, so voice must not speak it early. */
    private fun toolTouchedReply(): Boolean = kernelAIToolSet.wasToolCalled() || kernelAIToolSet.saveFailedInTurn()

    /** The line of a danger was spoken, and the calls that the model tried were all refused: the reply still starts with it (#3187). */
    private fun onlyRefusedInDanger(): Boolean = callClaims.opening.isNotEmpty() && kernelAIToolSet.gateRefusalsInTurn().isNotEmpty() &&
        !kernelAIToolSet.actionRanInTurn() && !kernelAIToolSet.saveFailedInTurn()

    /** Reads the user's last messages. A danger ends when the dialler was opened for it, and lasts for ten more messages at most (#3187). */
    private fun startCallClaims(text: String) {
        val dialled = _messages.value.indexOfLast { message -> message.started.any { it.isEmergency && !it.isJustNow() } }
        val asked = _messages.value.drop(dialled + 1).filter { it.role == ChatMessage.Role.USER }.map { it.content }
        callClaims = CallClaimCheck((if (asked.lastOrNull() == text) asked else asked + text).takeLast(11)) { startedContacts() }
    }

    /** The calls and messages that this chat started or left ready, in this turn or an earlier one, by the router or the model (#3187). */
    private fun startedContacts(): List<StartedContact> = _messages.value.flatMap { it.started } + StartedContacts.notStored()

    /** "Done! I've texted Sam": the model is asked once more, and may then really do it (#487). In a danger, and after that, only the claim goes. */
    private fun withoutFalseCalls(reply: String, isRetried: Boolean): String = callClaims.whole(reply).let { if (isRetried || callClaims.speaksOfHelp) it else reply }

    /** A pass of the model starts with an empty bubble, or in a danger with the app's line (#3187). */
    private fun restartBubble(id: String) = _messages.update { all -> all.map { if (it.id == id) it.copy(content = callClaims.opening, isStreaming = true) else it } }

    /** #3187: in a danger the user reads and hears that nobody was called before the model has said a word. */
    private fun openReply(id: String) {
        if (callClaims.opening.isEmpty()) return
        restartBubble(id)
        val eligible = pendingVoiceReply && autoSpeakEnabled && !suppressVoiceOutputForCurrentResponse
        if (!handoffAckMayBePlaying) voicePresynthesis.onStreamedText(callClaims.opening + callClaims.voiceEnd, eligible, toolCalled = false)
    }

    /** [reply] as the user sees it after a refused save (#2452). The same object when no save was refused or nothing changes. */
    private fun honestAboutSaves(reply: String): String = aroundOwnLines(reply, turnClaims, ::withoutUnmadeSaves)

    private fun withoutUnmadeSaves(reply: String): String {
        val saveFailed = kernelAIToolSet.saveFailedInTurn()
        if ((!saveFailed && !kernelAIToolSet.codeRefusedInTurn()) || reply.isBlank() || looksLikeUnambiguousToolCall(reply)) return reply
        val confirmations = kernelAIToolSet.saveConfirmationsInTurn()
        val checked = when {
            kernelAIToolSet.codeRefusedInTurn() -> codeReply(
                reply, otherActionRan = confirmations.isNotEmpty() || kernelAIToolSet.actionRanInTurn(),
                otherSaved = kernelAIToolSet.memorySavedInTurn(), told = kernelAIToolSet.codeToldInTurn(), confirmations = confirmations,
            )
            kernelAIToolSet.saveReportInTurn() == STATE_NOT_KEPT -> withoutStateClaims(reply)
            else -> null
        }
        return checked ?: if (saveFailed) replyAfterRefusedSave(reply, userAskedForSave(), forgetNotDone() ?: kernelAIToolSet.saveReportInTurn(), confirmations) else reply
    }

    /** The app said its line about the code in a message of its own in this turn, after a command that ran (#3167). */
    private var codeLineSaid = false

    /**
     * Every text that ends a model turn goes through here right before it is shown, stored and spoken: the reply, a tool's result, a failure,
     * a stop and a question of the app. A check that has to hold for all of them belongs here. It must not change its own result.
     *
     * The model's words lose their claims of what was not done, however the turn ends (#3167, #2920). The app's own texts
     * ([isModelText] false) and tool results are true as they are.
     *
     * #3187: the line about a call is first, and in a danger it is always there.
     */
    private fun finalReplyText(reply: String, isModelText: Boolean = true): String = callClaims.first(withRealTimer(withCodeLine(reply, isModelText)))

    /** #3347: after the app corrected a timer's length, shown and spoken text gives the real one. The engine still holds the model's, so the history is replayed. */
    private fun withRealTimer(reply: String): String =
        if (!kernelAIToolSet.timerCorrectedInTurn()) reply else kernelAIToolSet.withCorrectedTimer(reply).also { if (it != reply) requestHistoryReplay("timerLength") }

    /** The same while the reply streams: whole sentences, so no wrong length is seen while it is written. */
    private fun timerOnScreen(shown: String): String =
        if (!kernelAIToolSet.timerCorrectedInTurn()) shown else RefusedCallReply.wholeSentences(shown).let { if (it.isBlank()) "" else kernelAIToolSet.withCorrectedTimer(it) }

    /** #3162: the app's line stands before the reply to a message that tells an unasked code, so nothing depends on finding a false claim. */
    private fun withCodeLine(text: String, isModelText: Boolean): String {
        val reply = withoutLeakAtTheEnd(text)
        val checked = withNothingForgotten(withDroppedSave(if (isModelText) aroundOwnLines(reply, turnClaims, ::checkedModelText) else reply))
        // The model repeats the line from the chat, also when the code is kept.
        if (kernelAIToolSet.toldCodeKeptInTurn() && SECRET_NOT_SAVED in checked) return checked.replace(SECRET_NOT_SAVED, "").trim().ifEmpty { SAVE_STANDS_REPLY }
        if (!kernelAIToolSet.codeToldInTurn()) return checked
        // The report on what the user did ask to keep already says that nothing was saved.
        if (askedSaveReport?.let { it == ForgetMemoryReplies.JOINED || "isn't saved" in it } == true) return checked
        requestHistoryReplay("codeLine")
        val rest = checked.replace(SECRET_NOT_SAVED, "").trim()
        if (codeLineSaid) return if (rest.isEmpty() && checked.isNotBlank()) "${FramedTurnGate.NOTHING_ELSE_DONE} ${FramedTurnGate.SAY_THE_REST_AGAIN}" else rest
        return "$SECRET_NOT_SAVED\n\n$rest".trim()
    }

    /**
     * [reply] of a turn in which the user asked to keep a fact and no tool saved it or tried to (#3135): the fact is saved, or the user
     * is told that it is not. The model's own words about a save go. The same object when there is nothing to do.
     */
    private suspend fun withAskedSave(reply: String, message: String, convId: String, blankRetried: Boolean): String {
        if (LockedActionGate.turnHoldText() == null && kernelAIToolSet.actionWithoutSaveInTurn() && !looksLikeUnambiguousToolCall(reply)) {
            val nothingRan = kernelAIToolSet.nothingRanInReadOnlyTurn()
            if (nothingRan && !SaveMemorySkill.asksToKeep(message)) return reply
            // A pass before this one may have run less, so its report is not used again.
            val report = askedSaveReport?.takeIf { !nothingRan }
                ?: (skillRegistry.get("save_memory") as? SaveMemorySkill)?.notSavedBesideAction(message, kernelAIToolSet.actionRequestsInTurn(), nothingRan, kernelAIToolSet.anythingRanInTurn()) ?: return reply
            askedSaveReport = report
            // A blank reply gets the action's own confirmation later, with the report.
            if (reply.isBlank()) return reply
            // "I've added it to your list" is not true here either, so it does not stay beside the report.
            if (nothingRan) return withSaveOutcome(reply, report, saved = false)
            val shown = replyAfterUnsaved(reply, report, actionRan = true)
            return if (shown == report) listOfNotNull(report, kernelAIToolSet.actionSuccessTextInCurrentAttempt()?.takeIf { it.isNotBlank() }).joinToString("\n\n") else shown
        }
        askedSaveReport?.let { return withSaveOutcome(reply, it, saved = "isn't saved" !in it) }
        // These passes are followed by another one, in which the model may still save.
        val isRepeated = (reply.isBlank() && !blankRetried) || looksLikeRawToolCall(reply) || looksLikeUnambiguousToolCall(reply) ||
            (kernelAIToolSet.loadSkillCalledInCurrentAttempt() && !kernelAIToolSet.terminalToolCalledInCurrentAttempt())
        if (isRepeated || kernelAIToolSet.saveHandledInTurn() || LockedActionGate.turnHoldText() != null) return reply
        val skill = skillRegistry.get("save_memory") as? SaveMemorySkill ?: return reply
        val outcome = skill.saveAsked(message, convId) ?: return reply
        val isUnclear = (outcome as? SkillResult.Failure)?.error.let { it == SAVE_NOT_CLEAR || it == SAVE_NEEDS_NAME }
        if (isUnclear && looksLikeToolConfirmation(reply) && !hallucinationRetryAttempted) return reply
        // "What would you like me to remember?" is already honest.
        if (isUnclear && reply.trim().endsWith("?") && replyAfterUnsaved(reply, "") == reply) return reply
        val report = when (outcome) {
            is SkillResult.Success -> outcome.content
            is SkillResult.DirectReply -> outcome.content
            is SkillResult.Failure -> outcome.error
            else -> return reply
        }
        Log.i("KernelAI", "asked_save: ${outcome.javaClass.simpleName}")
        askedSaveReport = report
        kernelAIToolSet.noteKept("save_memory", emptyMap(), outcome)
        return withSaveOutcome(reply, report, saved = outcome is SkillResult.Success)
    }

    /** Puts the refusal the user asked about before a tool's own result, which replaces the model's text (#2452). */
    private fun withSaveReport(modelReply: String, shown: String): String {
        val asked = askedSaveReport
        if (shown == modelReply || (asked == null && (!kernelAIToolSet.saveFailedInTurn() || !userAskedForSave()))) return shown
        val report = asked ?: kernelAIToolSet.saveReportInTurn()
        return when {
            report.isBlank() || shown.contains(report) -> shown
            report.contains(shown) -> report
            else -> "$report\n\n$shown"
        }
    }

    /** [spoken] for a reply shown as [shown]: voice also says the refusal that [withSaveReport] put on the screen (#2452). */
    private fun spokenWithSaveReport(shown: String, spoken: String): String {
        val report = askedSaveReport ?: kernelAIToolSet.takeIf { it.saveFailedInTurn() }?.saveReportInTurn()?.takeIf { it.isNotBlank() } ?: return spoken
        val said = report.replace("✓ ", "")
        return when {
            report !in shown || spoken.contains(report) -> spoken
            shown == report || spoken.isBlank() -> said
            else -> "$said\n\n$spoken"
        }
    }

    /** What the user sees when the model wrote nothing and no tool has a result to show. After a refused save they asked for, that is the refusal. */
    private fun blankReplyText(): String =
        forgetNotDone().takeIf { kernelAIToolSet.saveFailedInTurn() } ?: kernelAIToolSet.takeIf { it.saveFailedInTurn() && userAskedForSave() }?.saveReportInTurn()?.takeIf { it.isNotBlank() }
            ?: "I lost my train of thought there — could you say that again?"

    /** The model tried to keep a request to forget as a memory (#3179). The user asked for no save, so the reply is about the forget. */
    private fun forgetNotDone(): String? =
        UnexecutedDataChange.FORGET_REQUEST.honestReply.takeIf { !userAskedForSave() && (turnClaims?.forget ?: ForgetWording.Asked.NO) != ForgetWording.Asked.NO }

    /** The model wrote a fact from the message as a save, only as text, in some pass of this turn (#3208). [withDroppedSave] says so when nothing ran. */
    private var saveDropped = false

    /** Nothing of the turn before is said in this one. A function, as sendMessage is at the JVM method-size limit. */
    private fun startTurnLines() {
        routerRan = null
        saveDropped = false
        forgetMessage = null
    }

    /** The intent that the router ran before this model turn, with its confirmation (#3208). A lookup is left out: its text is for the model. */
    private var routerRan: Pair<String, String>? = null

    /** [written] without the app's notes and, with [withCalls], without calls in text (#3208). Blank when only "Sure!" to something else than thanks is left. */
    private fun withoutLeaks(written: String, message: String, withCalls: Boolean): String {
        val left = withoutLeakedNotes(written).let { if (withCalls) withoutLeakedCalls(it) else it }
        val saves = leaksIn(written).filter { it.first == LEAKED_SAVE }.map { it.second }
        if (saves.any { UnaskedSecrets.isPlainFactFrom(it, message) } && !isOrdinaryQuestion(message)) saveDropped = true
        if (left == written) return written
        return if (onlyAcknowledges(left) && !onlyAcknowledges(message)) "" else left
    }

    /** The last look at [text] before it is shown or spoken: no leak is left. */
    private fun withoutLeakAtTheEnd(text: String): String {
        val left = withoutLeakedCalls(withoutLeakedNotes(text))
        if (left != text) requestHistoryReplay("leakedText")
        return if (left.isBlank() && text.isNotBlank()) routerRan?.second ?: if (callClaims.opening.isEmpty()) blankReplyText() else "" else left
    }

    /** [reply], then the line for a dropped save, because the words before it may be spoken already. A code has its own line, and a question about a held action waits for its own yes. */
    private fun withDroppedSave(reply: String): String {
        if (DROPPED_SAVE_LINE in reply || UnexecutedDataChange.SAVE.honestReply in reply) return reply
        val left = withoutBirthdayClaim(reply)
        return if (left == null && !(saveDropped && isUnsavedTurn())) reply else "${left ?: reply}\n\n$DROPPED_SAVE_LINE".trim()
    }

    /** The message of this model turn when it asks to forget something, for [withNothingForgotten]. */
    private var forgetMessage: String? = null

    /**
     * [reply] to a request to forget that did nothing (#3179), with the line that says so. Beside a fact of the user's own the line is about both,
     * as the user may think that it is kept. For the request alone it stands after a bare "Okay." or "Kia ora."; an answer in words stays as it is.
     */
    private fun withNothingForgotten(reply: String): String {
        val message = forgetMessage ?: return reply
        if (reply.isBlank() || callClaims.isNearDanger || turnClaims?.let(::nothingRan) != true || kernelAIToolSet.codeRefusedInTurn() ||
            LockedActionGate.turnHoldText() != null || clockQuestionIsOpen()
        ) return reply
        val forget = UnexecutedDataChange.FORGET_REQUEST.honestReply
        val both = UnexecutedDataChange.NOTHING_DONE.honestReply
        val statesFact = ForgetWording.statesFactBeside(message)
        if (statesFact && forget in reply) return reply.replace(forget, both)
        if (OwnLines.FIXED.any { it in reply } || (!statesFact && !onlyAcknowledges(reply) && !onlyGreets(reply))) return reply
        requestHistoryReplay("nothingForgotten")
        return "$reply\n\n${if (statesFact) both else forget}"
    }

    /** [reply] without "I'll make a note of that" when the user told a birthday and nothing was saved (#2844), or null when it has no such claim. */
    private fun withoutBirthdayClaim(reply: String): String? =
        if (turnClaims?.statesBirthday == true && claimsToNote(reply) && isUnsavedTurn()) replyAfterUnsaved(reply, "") else null

    /** Nothing ran or was saved in this turn, no other line speaks of it, and nobody is in danger. */
    private fun isUnsavedTurn(): Boolean =
        !callClaims.isNearDanger && turnClaims?.let(::nothingRan) == true && !kernelAIToolSet.saveFailedInTurn() && !kernelAIToolSet.codeRefusedInTurn() &&
            LockedActionGate.turnHoldText() == null && !clockQuestionIsOpen()

    private fun nothingRan(claims: ClaimChecks): Boolean = routerRan == null && !somethingRan(claims) && claims.gate?.ranIntents.isNullOrEmpty()

    /** [written] holds an action as text and none ran (#3208). The user may have asked for it in words that no check knows, but not with a plain question or thanks. */
    private fun leaksAction(written: String, message: String, claims: ClaimChecks): Boolean =
        leaksIn(written).any { it.first != LEAKED_SAVE } && !isOrdinaryQuestion(message) && !onlyAcknowledges(message) && nothingRan(claims)

    /** The reply when nothing usable came twice (#3208). The failure texts ask for the message again, so a dropped save needs no line beside them. In a danger the line about a call stands alone, and near one the reply is [nearDanger]. */
    private fun replyWithoutWords(message: String, claims: ClaimChecks, nearDanger: String = blankReplyText()): String = when {
        isCalendarLineDue() || kernelAIToolSet.calendarCreateRefusedThisTurn() -> calendarReply("", claims)
        !nothingRan(claims) || kernelAIToolSet.saveFailedInTurn() -> routerRan?.second ?: blankReplyText()
        callClaims.isNearDanger -> if (callClaims.opening.isEmpty()) nearDanger else ""
        looksLikeToolQuery(message) || dataChangeRequestedInAnySentence(message) || asksForClock(message) -> HONEST_ACTION_FAILURE.also { saveDropped = false }
        isOrdinaryQuestion(message) -> blankReplyText()
        kernelAIToolSet.codeToldInTurn() -> SECRET_NOT_SAVED
        else -> withDroppedSave("").ifEmpty { NOTHING_CHANGED_REPLY }
    }

    /** The reply when the second try leaked too: its good words, with a true line for an action, else that nothing was done. */
    private fun replyAfterRawCall(reply: String, isAction: Boolean, message: String, claims: ClaimChecks): String {
        val left = withoutLeaks(reply, message, withCalls = true)
        if (left.isBlank() || looksLikeRawToolCall(left) || looksLikeToolConfirmation(left)) return replyWithoutWords(message, claims, nearDanger = HONEST_ACTION_FAILURE)
        return honestReply(left, claims) + nothingChangedLine(isAction)
    }

    private fun nothingChangedLine(isAction: Boolean): String = if (isAction && !callClaims.isNearDanger) NOTHING_CHANGED_LINE else ""

    /** Both checks. The report on something the user did ask to keep replaces the model's words about any save, so it comes first. */
    private suspend fun honestAboutAllSaves(reply: String, message: String, convId: String, blankRetried: Boolean): String {
        if (kernelAIToolSet.saveFailedInTurn()) return withAskedSave(honestAboutSaves(reply), message, convId, blankRetried)
        val asked = withAskedSave(reply, message, convId, blankRetried)
        return if (askedSaveReport != null) asked else honestAboutSaves(asked)
    }

    private fun chatForSecrets() = _messages.value.filter { it.forgetState == null && it.content.isNotBlank() }
        .map { UnaskedSecrets.Said(byUser = it.role == ChatMessage.Role.USER, it.content) }

    /**
     * The codes that this turn may not claim to have kept. The router takes a told code out of the hand-off, but the model can still speak of
     * it. A yes to a reply that starts with the app's line can be about the rest of that reply, so nothing is saved, and the line comes again.
     */
    private fun codesToldFor(text: String, modelText: String): Set<String> {
        if (!saysYesToCodeLine(text)) return UnaskedSecrets.toldIn(if (codeLineSaid) text else modelText, chatForSecrets())
        val told = _messages.value.filter { it.role == ChatMessage.Role.USER }.dropLast(1).lastOrNull()?.content.orEmpty()
        return UnaskedSecrets.toldIn(told, listOf(UnaskedSecrets.Said(byUser = true, told))).ifEmpty { setOf(told) }
    }

    private fun saysYesToCodeLine(text: String): Boolean =
        UnaskedSecrets.isYes(text) && _messages.value.lastOrNull { it.role == ChatMessage.Role.ASSISTANT && !it.isStreaming }?.content.orEmpty().contains(SECRET_NOT_SAVED)

    /** #3162: a message with nothing but a code nobody asked to keep is answered here. The model claimed to have kept it, without a save. */
    private suspend fun answersUnaskedCode(convId: String, message: String): Boolean {
        // "Yes please" and "no thanks" right after that line. The model said "Okay, saved." and nothing was.
        val earlier = _messages.value.dropLast(1)
        when (earlier.lastOrNull()?.takeIf { it.role == ChatMessage.Role.ASSISTANT }?.let { UnaskedSecrets.wantsKept(message, it.content) }) {
            true -> if (!saveBefore(convId, "save that", earlier)) appendAssistantMessage(convId, SECRET_NOT_SAVED, shouldIndex = false)
            false -> appendAssistantMessage(convId, "Okay, I won't save it.", shouldIndex = false)
            null -> return answersOnlyCode(convId, message)
        }
        return true
    }

    private suspend fun answersOnlyCode(convId: String, message: String): Boolean {
        if (!UnaskedSecrets.namesOne(message) || !UnaskedSecrets.isAllOf(message, chatForSecrets())) return false
        appendAssistantMessage(convId, SECRET_NOT_SAVED, shouldIndex = false)
        // The native conversation has not seen this turn, and "save that" can come next.
        requestHistoryReplay("unaskedCode")
        return true
    }

    /** The user asked for a timer or an alarm in this message and none was set in the turn. */
    private fun clockAskedAndNotSet(message: String): Boolean = asksForClock(message) && !kernelAIToolSet.clockSetInTurn()

    /** [reply] without a false "your timer is running". The clock itself says whether one runs from an earlier turn. */
    private fun honestAboutClock(reply: String, claims: ClaimChecks): String {
        if (!clockAskedAndNotSet(claims.message)) return reply
        return replyWithoutFalseClock(reply, claims.earlierClockRuns) ?: reply
    }

    /**
     * [reply] after a refused call (#3167, #3183): the app's own line comes first, then the model's words without claims of something
     * done. Blank when nothing is left. The same text when no call was refused.
     */
    private fun replyBesideRefusal(reply: String, gate: FramedTurnGate?): String {
        val refused = kernelAIToolSet.gateRefusalsInTurn()
        // Refused because the clause already ran: what the model says about it is true (#2956).
        if (gate == null || refused.isEmpty() || (!gate.besideCommand && gate.ranIntents.containsAll(refused))) return reply
        if (reply.isBlank() || reply.endsWith(FramedTurnGate.SAY_THE_REST_AGAIN)) return reply
        if (gate.onlyForgets) return forgetRefusal()
        // A reply that was checked before has its line already.
        val said = RefusedCallReply.LINES.firstOrNull { it in reply }
        val words = said?.let { reply.replaceFirst(it, "").trim() } ?: reply
        val help = callClaims.also { it.whole(words) }.line.takeIf { callClaims.speaksOfHelp }.orEmpty()
        val own = RefusedCallReply.withoutClaims(RefusedCallReply.withoutFailedClaims(words, gate.failedIntents))
        val line = said ?: RefusedCallReply.line(refused, reply, startedContacts())
            // For anything but a call or a message, a turn that ran nothing keeps its usual words (#3183).
            .let { if (it == FramedTurnGate.NOTHING_ELSE_DONE && !gate.besideCommand && help.isEmpty()) FramedTurnGate.REFUSAL else it }
        // The line about help stands for a refused call, not for the entry that isn't there.
        val entry = CalendarEventRequest.NOT_ADDED.takeIf { help.isNotEmpty() && "create_calendar_event" in refused }.orEmpty()
        return if (own.isBlank() && help.isEmpty()) "" else callClaims.first(listOf(help, line, entry, own).filter { it.isNotEmpty() }.joinToString("\n\n"))
    }

    private fun checkedModelText(reply: String): String {
        val claims = turnClaims ?: return reply
        if (looksLikeUnambiguousToolCall(reply)) return reply
        // Only the app's own lines are left of it.
        if (reply.isBlank()) return if (kernelAIToolSet.calendarCreateRefusedThisTurn() && CalendarEventRequest.NOT_ADDED !in linesAside) calendarReply("", claims) else honestWords("", claims)
        return honestReply(replyBesideRefusal(reply, claims.gate).ifBlank { replyWithoutText(claims.gate) ?: reply }, claims)
    }

    /** The reply when the model has no words for the rest beside a command (#3167) or after a refused call (#3183), else null. */
    private fun replyWithoutText(gate: FramedTurnGate?): String? {
        val refused = kernelAIToolSet.gateRefusalsInTurn()
        return when {
            gate == null || (!gate.besideCommand && refused.isEmpty()) -> null
            gate.onlyForgets -> forgetRefusal()
            gate.besideCommand -> "${if (refused.isEmpty()) FramedTurnGate.NOTHING_ELSE_DONE else RefusedCallReply.line(refused, "", startedContacts())} ${FramedTurnGate.SAY_THE_REST_AGAIN}"
            gate.ranIntents.containsAll(refused) -> FramedTurnGate.ALREADY_DONE
            else -> if (callClaims.opening.isEmpty()) FramedTurnGate.REFUSAL else RefusedCallReply.line(refused, "", startedContacts())
        }
    }

    /** The reply to a message that only asks to forget, after the model tried something else (#3179). What it says about that is never shown. */
    private fun forgetRefusal(): String =
        if (kernelAIToolSet.actionRanInTurn()) (kernelAIToolSet.actionConfirmationsInTurn() + FramedTurnGate.NOTHING_ELSE_DONE).joinToString("\n\n")
        else UnexecutedDataChange.FORGET_REQUEST.honestReply

    /** [reply] without its claims that it kept how a password is, or null when it has none. The user asked for no save and hears of none (#3162). */
    private fun withoutStateClaims(reply: String): String? =
        codeReply(reply, otherActionRan = false)?.replace(SECRET_NOT_SAVED, "")?.trim()?.ifEmpty { STATE_NOT_KEPT }

    /** The reply after a text-form save_memory call was refused, or null for any other failure (#2452). The words around the call are the answer. */
    private fun refusedTextSaveReply(raw: String, failure: SkillResult.Failure): String? {
        if (failure.error != SAVE_NOT_SUPPORTED && failure.error != SECRET_NOT_SAVED && failure.error != STATE_NOT_KEPT) return null
        val answer = ToolCallExtractor.saveMemoryCall(raw)?.let { raw.removeRange(it.range).trim() }.orEmpty()
        val honest = if (failure.error == SECRET_NOT_SAVED) codeReply(answer, otherActionRan = false) else if (failure.error == STATE_NOT_KEPT) withoutStateClaims(answer) else null
        val report = forgetNotDone() ?: failure.error
        return honest ?: if (answer.isBlank()) report else replyAfterRefusedSave(answer, userAskedForSave(), report, "")
    }

    private fun saveReported(): Boolean =
        askedSaveReport != null || (kernelAIToolSet.saveFailedInTurn() && userAskedForSave() && kernelAIToolSet.saveReportInTurn().isNotBlank())

    private fun userAskedForSave(): Boolean {
        val messages = _messages.value
        val asked = messages.indexOfLast { it.role == ChatMessage.Role.USER }
        if (asked < 0) return false
        return SaveRequest.isAsked(messages[asked].content, messages.take(asked).lastOrNull { it.role == ChatMessage.Role.ASSISTANT }?.content)
    }

    /** "Save that" and nothing else is answered here, before the model (#3143). False when the model must read it. */
    private suspend fun answerSaveThat(convId: String, text: String): Boolean {
        val earlier = _messages.value.dropLast(1)
        if (!SaveRequest.isForTheApp(text, earlier.lastOrNull()?.takeIf { it.role == ChatMessage.Role.ASSISTANT }?.content)) return false
        return saveBefore(convId, text, earlier)
    }

    /** Saves what the user said in [earlier] and shows the result. False when the model must read it. */
    private suspend fun saveBefore(convId: String, text: String, earlier: List<ChatMessage>): Boolean {
        val skill = skillRegistry.get("save_memory") as? SaveMemorySkill ?: return false
        val statedIn = listOfNotNull(earlier.lastOrNull { it.role == ChatMessage.Role.USER }?.id)
        val result = skill.saveThat(text, convId, statedIn) ?: return false
        if (result is SkillResult.Failure) {
            result.lockGateHoldText()?.let { hold -> replyLockGateHold(convId, hold); return true }
            appendAssistantMessage(convId, result.error, shouldIndex = false, spokenSummary = result.error)
            return true
        }
        val reply = (result as? SkillResult.Success)?.content ?: (result as? SkillResult.DirectReply)?.content ?: return false
        appendAssistantMessageWithToolCall(
            convId = convId,
            content = reply,
            skillName = "save_memory",
            requestJson = org.json.JSONObject(mapOf("content" to text)).toString(),
            isSuccess = true,
            spokenSummary = spokenSummaryFrom(result),
        )
        return true
    }

    /** The turn's last executable native tool call, or null when none ran. */
    private fun terminalToolCallInfo(): ToolCallInfo? = kernelAIToolSet.terminalToolName()?.let { name ->
        ToolCallInfo(
            skillName = name,
            requestJson = kernelAIToolSet.terminalToolRequest() ?: "",
            resultText = kernelAIToolSet.terminalToolDetail() ?: "",
            isSuccess = kernelAIToolSet.terminalToolSucceeded(),
            presentation = kernelAIToolSet.terminalToolPresentation(),
            spokenSummary = kernelAIToolSet.terminalToolSpokenSummary()
                ?: kernelAIToolSet.terminalToolPresentation()?.toSpokenSummary(),
        )
    }

    /** [OutsideContent.runs] when the last reply was stored. A run after it belongs to the next reply. */
    private val outsideRunsStored = java.util.concurrent.atomic.AtomicLong(OutsideContent.runs())

    /** The call the router, a recovery or a slot answer ran in this turn, until a reply is stored. */
    private var ranCall: Pair<String, Map<String, String>>? = null

    /**
     * The text or email that a reply without a call card is about: one that ran, or one that waits for an answer. Stored with the
     * reply, so the chat summary knows which of the user's words are told to someone else (#2922). The chat does not show it.
     */
    private fun messageCallOf(convId: String): String? {
        val ran = ranCall
        ranCall = null
        val open = slotFillerManager.pendingRequestFor(convId)?.let { it.intentName to it.existingParams }
        val offered = pendingConfirmationIntent?.let { it.intentName to it.params }
        val held = if (LockedActionGate.isHeldIn(convId)) LockedActionGate.pendingCall(convId) else null
        val heldCall = held?.let { (LockedActionGate.intentNameOf(it) ?: it.skillName) to it.arguments }
        return listOfNotNull(ran, open, offered, heldCall).firstNotNullOfOrNull { (intent, params) -> StoredRequestTurns.messageCall(intent, params) }
    }

    /** Stores a reply. Every assistant row goes through here, so a reply that may hold outside content is always marked (#2452). */
    private suspend fun storeReply(
        convId: String,
        content: String,
        thinking: String? = null,
        toolCallJson: String? = null,
        messageId: String = UUID.randomUUID().toString(),
    ): String {
        // #3157: a tool name is never stored as a reply either.
        if (isRawToolName(content.trim())) return storeReply(convId, UnknownIntentReplies.GENERIC_REPLY, thinking, toolCallJson, messageId)
        val runs = OutsideContent.runs()
        val outside = outsideRunsStored.get() != runs
        val storedCall = toolCallJson ?: messageCallOf(convId)
        val started = StartedContacts.notStored()
        exchanges?.replySaved(convId, LockedActionGate.personalReadsAllowed())
        val savedId = conversationRepository.addMessage(
            convId, "assistant", content, thinking,
            toolCallJson = StartedContacts.marked(if (outside) OutsideContent.marked(storedCall) else storedCall, started),
            messageId = messageId,
        )
        // The reply is in the store: closing the chat while it is indexed must not store the streamed text once more.
        if (messageId == activeStreamingMsgId) activeStreamingContent = StringBuilder()
        // After the write: when it is cancelled or fails, the mark goes to the next reply. A lost mark is the unsafe side.
        outsideRunsStored.set(runs)
        // A reply that is not on screen (a chat being closed) has nothing to keep them on, and its row has them.
        if (started.isNotEmpty()) _messages.update { all -> all.map { if (it.id == messageId) it.copy(started = started) else it } }
        StartedContacts.stored(started)
        return savedId
    }

    /**
     * Loads Gemma-4 for a model turn if it is not ready. Returns false when the turn has already ended with a message:
     * the heat notice at CRITICAL (#2324), or a still-loading message when the model is absent.
     */
    private suspend fun ensureModelForTurn(convId: String, safeRunIntentTest: Boolean, wikipediaFallbackText: String?): Boolean {
        if (refuseModelTurnForHeat(convId)) return false
        if (inferenceEngine.isReady.value) return true
        initGemma4(safeModelTest = safeRunIntentTest)
        if (inferenceEngine.isReady.value) return true
        // Model still not ready (e.g. file absent) — tell the user and bail.
        appendAssistantMessage(
            convId,
            callClaims.first(wikipediaFallbackText ?: "Still loading the AI model, please try again in a moment."),
            shouldIndex = false,
            speak = !safeRunIntentTest,
            persist = !safeRunIntentTest,
        )
        return false
    }

    /** True while a CRITICAL turn is cancelled and its chunk still finishes: the stops then leave that chunk playing (#2579). */
    private var thermalSpeechDrain = false

    /** The heat notice waiting for a finishing chunk. A user stop, a mic tap or a new turn cancels it (#2579, M1). */
    private var thermalNoticeJob: Job? = null

    /** #2324: at CRITICAL heat, ends a model turn with the notice before any load. Returns true when refused. */
    private fun refuseModelTurnForHeat(convId: String): Boolean {
        if (!thermalRefusesModelTurn()) return false
        // Read before the reset: the notice is spoken only for a voice turn (#2579). The turn does not keep the flag.
        val voiceTurn = pendingVoiceReply
        pendingVoiceReply = false
        val draining = voiceOutputController.stopAfterCurrentChunk()
        launchThermalNotice(convId, voiceTurn, awaitPlayback = draining)
        return true
    }

    /** Runs [appendThermalNotice] as the one pending notice, replacing any earlier one. */
    private fun launchThermalNotice(convId: String, voiceTurn: Boolean, awaitPlayback: Boolean) {
        thermalNoticeJob?.cancel()
        thermalNoticeJob = viewModelScope.launch { appendThermalNotice(convId, voiceTurn, awaitPlayback) }
    }

    /** Cancels the pending heat notice, so it is never spoken over a user stop, a new capture or a new turn (#2579, M1). */
    private fun cancelThermalNotice() {
        thermalNoticeJob?.cancel()
        thermalNoticeJob = null
    }

    /**
     * Adds the CRITICAL heat notice to the chat (#2324). It is spoken only when a reply of this turn would be spoken:
     * speech on and the turn came from voice (#2579). [voiceTurn] is read before any reset of the turn state.
     * [awaitPlayback]: a chunk is still finishing, and a new reply would cut it, so the notice waits for it to end (bounded).
     * Runs as [thermalNoticeJob]: a cancel stops the wait and the speech. It sets [pendingVoiceReply] only when it speaks.
     */
    private suspend fun appendThermalNotice(convId: String, voiceTurn: Boolean, awaitPlayback: Boolean) {
        coroutineScope {
            // Subscribed before the append, so an end that lands during it is not missed.
            val drained = if (awaitPlayback) {
                async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeoutOrNull(THERMAL_DRAIN_WAIT_MS) {
                        voiceOutputController.events.first { it is VoiceOutputEvent.SpeakingStopped }
                    }
                }
            } else {
                null
            }
            appendAssistantMessage(convId, callClaims.first(THERMAL_CRITICAL_NOTICE), shouldIndex = false, speak = false)
            drained?.await()
        }
        if (!voiceTurn) return
        pendingVoiceReply = true
        speakAssistantReplyIfNeeded(callClaims.first(THERMAL_CRITICAL_NOTICE))
    }

    /** True at CRITICAL heat, where a turn must not load or run the model (#2324). Logs each refusal. */
    private fun thermalRefusesModelTurn(): Boolean {
        if (thermalGovernor.tier.value != ThermalTier.CRITICAL) return false
        Log.w(TAG, "Thermal CRITICAL: refusing a model turn")
        return true
    }

    /** Which reply a blank pass shows when the last tool needed access or failed for the user (#3120). The log names the case only. */
    private enum class BlankToolReplyCase(val logLabel: String) {
        ACCESS("the access reply"),
        FAILURE("the failure message"),
    }

    /**
     * The reply for a blank pass after a tool ran, when the terminal tool needed access or failed with a message for the user (#3120).
     * Access uses the router path's text. Calendar uses the model-route wording, and the blank path then opens Android's prompt
     * once (see [openCalendarPromptForBlankTurn]). Null when neither applies: the caller keeps the general line.
     */
    private fun blankReplyForLastTool(toolSet: KernelAIToolSet): Pair<BlankToolReplyCase, String>? {
        toolSet.terminalToolCapabilityRequiredInCurrentAttempt()?.let { key ->
            val text = when (key) {
                CapabilityKey.CalendarLookup, CapabilityKey.CalendarWrite -> calendarPermissionReply(key, retryOnGrant = false)
                else -> key.requiredReply()
            }
            return BlankToolReplyCase.ACCESS to text
        }
        return toolSet.terminalToolUserFailureInCurrentAttempt()?.let { BlankToolReplyCase.FAILURE to it }
    }

    /**
     * Opens Android's calendar prompt for a blank turn's calendar need. It adds no message: the reply is already shown (#3120).
     */
    private suspend fun openCalendarPromptForBlankTurn(capability: CapabilityKey) {
        val permissions = calendarPermissionsFor(capability) ?: return
        clearPendingCalendarPermission()
        _events.emit(UiEvent.RequestCalendarPermission(permissions))
    }

    /** The blank-response fallback line: after a retry, or with no retry because a tool already ran (#2419). */
    private fun logBlankFallback(
        afterToolWithoutRetry: Boolean,
        toolConfirmationShown: Boolean = false,
        lastToolCase: BlankToolReplyCase? = null,
    ) {
        Log.w(
            "KernelAI",
            when {
                afterToolWithoutRetry && lastToolCase != null ->
                    "blank_response_guard: 0 tokens after a tool ran — no retry, showing ${lastToolCase.logLabel}"
                afterToolWithoutRetry && toolConfirmationShown ->
                    "blank_response_guard: 0 tokens after a tool ran — no retry, showing the tool's confirmation"
                afterToolWithoutRetry -> "blank_response_guard: 0 tokens after a tool ran — no retry, showing fallback"
                else -> "blank_response_guard: retry also produced 0 tokens — showing fallback"
            },
        )
    }

    /** The `turn_context` line for a thinking-only (blank) turn: the thinking token estimate and no visible tokens (#2419). */
    private fun logBlankTurnContext(nativeTokens: Int?, promptTokens: Int, thinkingText: String, thinkingOff: Boolean) {
        val thinkingTokens = contextWindowManager.estimateTokens(thinkingText)
        logTurnContext(
            nativeTokens = nativeTokens,
            appEstimate = promptTokens + thinkingTokens,
            extra = " blank=true thinking_chars=${thinkingText.length} thinking_tokens_est=$thinkingTokens " +
                "visible_tokens_est=0 thinking_off=$thinkingOff",
        )
    }

    /**
     * The thinking plan for one pass (#2419, #2884). The plan comes from the window headroom and the blank-response retry only,
     * as on dev. The user's thinking setting is applied by the engine, so it is only used for the log reason here. A CAPPED
     * plan is applied as OFF unless [thinkingCapState] says the cap is on, which is the same decision the engine uses for the
     * conversation's delimiters. Logged per turn with the choice, applied choice, budget and headroom.
     */
    private fun thinkingPlanForPass(blankRetry: Boolean, fixedTokens: Int, promptTokens: Int): ThinkingPlan {
        // The native KV count already holds the fixed prompt and the whole history. Use the larger of it and the estimate,
        // so a long chat is judged on what is really in the window (#2419).
        val usedTokens = maxOf(fixedTokens, nativeContextTokens ?: 0)
        val headroom = ContextWindowManager.promptFitHeadroom(activeContextWindowSize, usedTokens, promptTokens)
        val decided = chooseThinkingPlan(headroomTokens = headroom, thinkingEnabled = true, blankRetry = blankRetry)
        val capOn = thinkingCapState(debugOverride = inferenceEngine.thinkingCapDebugOverride).capped
        val applied = if (decided.choice == ThinkingChoice.CAPPED && !capOn) ThinkingPlan(ThinkingChoice.OFF, null) else decided
        val userOff = !_showThinkingProcess.value
        Log.i(
            "KernelAI",
            "thinking_plan choice=${decided.choice} applied=${applied.choice} budget=${decided.budgetTokens ?: "none"} " +
                "headroom=$headroom window=$activeContextWindowSize fixed=$fixedTokens prompt=$promptTokens blank_retry=$blankRetry",
        )
        if (applied.choice == ThinkingChoice.OFF) {
            val reason = when {
                blankRetry -> "blankResponseRetry"
                userOff -> "userSetting"
                else -> "lowRoom"
            }
            Log.i("KernelAI", "thinking_off_for_pass reason=$reason window=$activeContextWindowSize fixed=$fixedTokens prompt=$promptTokens")
        }
        return applied
    }

    internal fun buildToolUsePrompt(): String {
        val skillNames = skillRegistry.buildNativeDeclarations()
        if (skillNames.isBlank()) return ""
        return toolUsePromptText(skillNames)
    }

    /**
     * Installs the FULL system prompt now or, while [deferPromptInstallToFirstTurn] is set, leaves
     * it to the next model turn: that turn replays, which installs the current prompt in one
     * rebuild (#1920).
     */
    private suspend fun installFullSystemPrompt() {
        if (deferPromptInstallToFirstTurn) {
            requestHistoryReplay("fullPromptInstall")
            Log.d(TAG, "CONV_REBUILD_TRIGGER reason=fullPromptInstall deferred=true")
            return
        }
        val personal = LockedActionGate.personalReadsAllowed()
        installSystemPrompt(buildSystemPrompt(includeProfile = personal), personal = personal)
        // The install rebuilds the native conversation without history. An empty chat has nothing to replay, so the
        // install is recorded; a chat with messages replays on its next turn (#1703, N5).
        if (_messages.value.isNotEmpty()) requestHistoryReplay("systemPromptInstall") else recordConversationEpoch()
    }

    private suspend fun resetInferenceForFreshConversation(): Boolean {
        // A brand-new chat route must not inherit the singleton inference session's KV cache
        // or a stripped-down temporary prompt from the previous conversation.
        clearContextEstimates()
        turnsSinceReset = 0
        historyReplayReason = null
        startLiveWindow(null)
        pendingConfirmationIntent = null
        forgetMemoryPending?.clear()
        return try {
            if (deferPromptInstallToFirstTurn) {
                installFullSystemPrompt()
            } else if (inferenceEngine.isReady.value) {
                val personal = LockedActionGate.personalReadsAllowed()
                installSystemPrompt(buildSystemPrompt(includeProfile = personal), personal = personal)
            } else {
                inferenceEngine.resetConversation()
            }
            recordConversationEpoch()
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            reportModelInitializationFailure("resetInferenceForFreshConversation", error)
            false
        }
    }

    private suspend fun resetInferenceConversation(operation: String): Boolean =
        try {
            inferenceEngine.resetConversation()
            recordConversationEpoch()
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            reportModelInitializationFailure(operation, error)
            false
        }

    /** Jandal's latest reply before the turn whose assistant message is [assistantMsgId] (#3053: read by the calendar gate). */
    /** #3053: the honest reply for a refused calendar create, beside a question about an alarm. Null when nobody speaks of an event. */
    private fun calendarRefusalReply(reply: String): String? =
        if (kernelAIToolSet.calendarCreateRefusedThisTurn() && isCalendarLineDue(reply)) calendarReply(reply, claims = null) else null

    /** The app says that no event was added: the user agreed to one, or a refused one is what this turn is about (#3053, #3178). */
    private fun isCalendarLineDue(modelReply: String = ""): Boolean = kernelAIToolSet.calendarAgreedNotMade() ||
        (kernelAIToolSet.calendarCreateRefusedThisTurn() && (kernelAIToolSet.calendarTopicThisTurn() || !isHarmlessAfterRefusal(modelReply))) ||
        (kernelAIToolSet.calendarOfferedNotMade() && (CalendarEventRequest.isTopicOf(modelReply) || CalendarEventRequest.claimsCalendarChange(modelReply)))

    /** #3053: the honest reply when a calendar create was refused and the model wrote nothing. Null otherwise. */
    private fun calendarRefusalFallback(): String? =
        if (isCalendarLineDue()) calendarReply("", claims = null) else null

    /** The same for a [reply] that claims something that was not done: only the sentences that claim it go. */
    private fun calendarRefusalFallback(reply: String, claims: ClaimChecks): String? {
        if (!isCalendarLineDue(reply)) return null
        if (looksLikeRawToolCall(reply) || looksLikeUnambiguousToolCall(reply)) return calendarReply("", claims)
        if (kernelAIToolSet.calendarCreateRefusedThisTurn()) return honestReply(reply, claims)
        return aroundOwnLines(honestReply(reply, claims), claims) { words ->
            words.split(KEEPS_BOUNDARY).filterNot { looksLikeToolConfirmation(it, claims.savedMemory, onlyDone = true) }.joinToString("").trim()
        }
    }

    /** The user turn before [text] (#3053: read by the calendar gate). The current message is skipped if it is already listed. */
    private fun previousUserMessageBefore(text: String): String? {
        val users = _messages.value.filter { it.role == ChatMessage.Role.USER }
        return (if (users.lastOrNull()?.content == text) users.dropLast(1).lastOrNull() else users.lastOrNull())?.content
    }

    private fun previousAssistantReplyBefore(assistantMsgId: String): String? =
        _messages.value.lastOrNull { it.role == ChatMessage.Role.ASSISTANT && it.id != assistantMsgId }?.content

    private fun recordConversationEpoch() {
        conversationEpochSeen = inferenceEngine.conversationEpoch.value
    }

    /**
     * Builds the gate for a framed fall-through and keeps its hand-off in the engine history (ADR 0023 PR 2a). The gate is
     * not armed here: [passGeneration] arms it for this turn's own generation (#2668). The hand-off is saved on the user
     * message, so a reopened chat replays it (#2668).
     */
    private suspend fun beginFramedTurn(
        text: String,
        framedFallThrough: QuickIntentRouter.RouteResult.FallThrough?,
        userMsgId: String,
        ranIntents: Set<String> = emptySet(),
        failedIntents: Set<String> = emptySet(),
        savedMemories: List<String> = emptyList(),
        takenBack: String? = null,
    ): FramedTurnGate? {
        val gate = framedFallThrough?.let {
            FramedTurnGate(
                intentContractRegistry,
                it.framedIntents,
                FramedTurnGate.handOffText(it),
                // A framed hand-off is read-only. An unframed hand-off after a joined request only refuses what ran.
                readOnly = it.frame != null,
                ranIntents = ranIntents,
                failedIntents = failedIntents,
                savedMemories = savedMemories,
                userName = if (savedMemories.isEmpty() && takenBack == null) null else runCatching { userProfileRepository.getName() }.getOrNull(),
                takenBack = takenBack,
                besideCommand = it.frame == QuickIntentRouter.FallThroughFrame.BesideCommand,
            )
        } ?: if (ForgetWording.onlyForgets(text)) FramedTurnGate(intentContractRegistry, onlyForgets = true) else null
        framedFallThrough?.let { fallThrough ->
            val handOff = FramedTurnGate.handOffText(fallThrough)
            conversationRepository.saveEngineContent(userMsgId, handOff)
            _messages.update { messages ->
                messages.map { if (it.id == userMsgId) it.copy(engineContent = handOff) else it }
            }
        }
        return gate
    }

    /**
     * #3389: false when the chat chosen for spoken words may not take them any more: it was deleted or archived, or the phone
     * was locked since. Asked once, before the words are sent, so a screen that is restored later stays in its chat.
     */
    private suspend fun mayStayIn(chatId: String): Boolean {
        if (!carryOn || savedStateHandle.get<String>(STATE_INITIAL_QUERY_USED) != null) return true
        if (carryOnChat?.mayOpen(chatId) == true) return true
        Log.i(TAG, "ChatViewModel: the chat to carry on in may not be opened; starting a new one")
        carryOn = false
        savedStateHandle[STATE_CARRY_ON] = false
        return false
    }

    /** The user messages that can be [STATE_INITIAL_QUERY_USED]'s query, already saved: in a chat that goes on, only those after it opened. */
    private fun userMessagesSinceOpened(): List<ChatMessage> {
        val all = _messages.value
        val before = if (carryOn) all.indexOfFirst { it.id == savedStateHandle.get<String>(STATE_CARRY_ON_AFTER) } + 1 else 0
        return all.drop(before).filter { it.role == ChatMessage.Role.USER }
    }

    private fun noteShown() {
        conversationId?.let { exchanges?.chatShown(it, shown = chatOnScreen.value && screenResumed) }
    }

    private suspend fun initializeConversation() {
        try {
            val existingId = navConversationId?.takeIf { mayStayIn(it) }
            val isFreshConversation = existingId == null
            val id = existingId ?: conversationRepository.createConversation()
            conversationId = id
            if (isFreshConversation && navConversationId != null) observedChatId.value = id
            noteShown()
            clearPendingCalendarPermission()
            // Persist resolved ID so process-death recreation restores the right conversation
            // instead of creating a fresh one on every cold start.
            savedStateHandle["conversationId"] = id

            if (isFreshConversation) {
                resetInferenceForFreshConversation()
            }

            // Load persisted title immediately so UI shows it on back-navigation.
            val conversation = conversationRepository.getConversation(id)
            val existingTitle = conversation?.title
            _conversationTitle.value = existingTitle

            // Track lastDistilledAt for episodic distillation on close.
            lastDistilledAt = conversation?.lastDistilledAt

            // A turn still in flight when the process died has no saved reply: say so once. It is not re-run (#2389).
            conversationRepository.recoverInterruptedTurn(id, ProcessToken.value)?.let {
                JandalEvents.record("chat", "turn_interrupted", "same_process" to it.sameProcess)
            }
            var persisted = conversationRepository.getMessagesOnce(id)
            if (persisted.isNotEmpty()) {
                val thinkingCount = persisted.count { !it.thinkingText.isNullOrBlank() }
                if (thinkingCount > 0) Log.d("KernelAI", "thinking_restore: $thinkingCount/${persisted.size} messages have thinkingText")
                _messages.value = persisted.map { entity ->
                    ChatMessage(
                        id = entity.id,
                        role = if (entity.role == "user") ChatMessage.Role.USER else ChatMessage.Role.ASSISTANT,
                        content = entity.content,
                        thinkingText = entity.thinkingText,
                        toolCall = entity.toolCallJson?.let(::toolCallInfoFromJson),
                        // ADR 0023: the engine keeps a framed message's hand-off, saved at send time (#2668).
                        engineContent = entity.engineContent,
                        forgetState = entity.forgetState,
                        exchangeTokens = entity.exchangeTokens,
                        started = StartedContacts.of(entity.toolCallJson),
                    )
                }
                // History is in Room but not in LiteRT's KV cache — replay on next send.
                requestHistoryReplay("restoredChat")
            }
            if (carryOn) {
                // The prompt install waits for the first turn, so that turn must rebuild, also in a chat with no messages yet.
                requestHistoryReplay("restoredChat")
                if (savedStateHandle.get<String>(STATE_CARRY_ON_AFTER) == null) {
                    savedStateHandle[STATE_CARRY_ON_AFTER] = persisted.lastOrNull()?.id.orEmpty()
                }
            }

            // Determine whether smart-title generation should still fire on this restored session.
            // A title that looks like a first-message placeholder (ends with '…', ≤43 chars) can
            // still be overwritten if the conversation is long enough for a smart title.
            if (existingTitle != null) {
                val looksLikePlaceholder = existingTitle.endsWith("…") && existingTitle.length <= 43
                if (looksLikePlaceholder) {
                    // Placeholder from a previous session — allow smart title to fire whenever
                    // messageCount >= 4 is reached. sendMessage() enforces that threshold.
                    titleIsPlaceholder = true
                    titleGenerationStarted = false
                    Log.d("KernelAI", "Restored session $id has placeholder title — smart title can still fire")
                } else {
                    titleGenerationStarted = true  // real title present — never overwrite
                }
            }
            // else: new conversation, both flags stay false (defaults)

            // #2530: a new intro chat opens with the deterministic opening, a local message persisted like other local
            // replies. It is spoken only when the auto-speak preference has loaded as true; before it loads, it stays silent.
            if (isFreshConversation && savedStateHandle.get<Boolean>("introChat") == true) {
                val speakOpening = autoSpeakPreference == true
                pendingVoiceReply = speakOpening
                setIntroPending(true)
                appendAssistantMessage(
                    id,
                    IntroChat.ON_SCREEN_OPENING,
                    shouldIndex = false,
                    spokenSummary = IntroChat.SPOKEN_OPENING,
                    speak = speakOpening,
                    persist = true,
                )
            }
            setMealPlannerActivity(null)
            mealPlannerCoordinator.activeSessionReply(id)?.let { plannerReply ->
                val latestAssistantContent = _messages.value.lastOrNull { it.role == ChatMessage.Role.ASSISTANT }?.content
                if (plannerReply.content.isNotBlank() && plannerReply.content != latestAssistantContent) {
                    appendTransientAssistantMessage(plannerReply.content)
                }
            }
            refreshMealPlannerActivity(id)
            syncMealPlanConversationTitleIfNeeded(id)
        } finally {
            // Always unblock the Loading guard — even on DB error the engine-ready
            // path should still transition to Ready rather than freezing the screen.
            _conversationInitialized.value = true
        }
    }

    /**
     * Hydrates the ViewModel-local active model/settings state for [model] from its
     * persisted settings.
     *
     * The assignments happen only after the settings read succeeds, so a settings-read
     * failure leaves the ViewModel without an active model: `currentModel`/capabilities
     * stay null and the in-chat settings sheet stays unavailable instead of presenting
     * fallback defaults as the real configuration (review #1460).
     *
     * @return the persisted settings snapshot that was hydrated.
     */
    private suspend fun hydrateActiveModelState(model: KernelModel): ModelSettingsEntity {
        val settings = modelSettingsRepository.getSettings(model.modelId)
        activeModel = model
        activeModelState.value = model
        activeContextWindowSize = settings.contextWindowSize
        _showThinkingProcess.value = settings.showThinkingProcess
        _activeModelSettings.value = settings
        return settings
    }

    /**
     * Resolves the [KernelModel] actually loaded in the warm singleton engine from
     * [InferenceEngine.loadedModelPath], or null when the loaded path matches no known
     * model. The already-ready path must hydrate from what the engine is actually
     * running, not from the current preference — preference changes take effect on
     * next launch (review #1460).
     */
    private fun loadedConversationModel(): KernelModel? {
        val loadedPath = inferenceEngine.loadedModelPath ?: return null
        return KernelModel.entries.firstOrNull {
            loadedPath == it.fileName || loadedPath.endsWith("/${it.fileName}")
        }
    }

    /**
     * Eagerly initialises the Gemma-4 [InferenceEngine] at startup.
     *
     * Waits for all required models to be on disk, then loads the preferred
     * conversation model with a visible loading screen ([ChatUiState.Loading]).
     *
     * Protected by [Gemma4InitLock.mutex], shared with [initGemma4] and note-title startup, so a
     * concurrent [sendMessage] call during the ~20s GPU init cannot race here, double-close the
     * embedding engine, or orphan the GPU engine allocation.
     */
    private suspend fun initEngineWhenReady() {
        downloadManager.downloadStates
            .filter { states -> downloadManager.areRequiredModelsDownloaded() }
            .first()

        // Waits outside Gemma4InitLock: a parked eager init must not block a reply's initGemma4 (#2264).
        // A voice handoff keeps the service promoted with the screen off, so init may run without foreground.
        if (!inferenceEngine.isReady.value && !InferenceGenerationService.isVoiceHandoffPending()) {
            Log.i(TAG, "Eager inference initialization waiting for app foreground")
            try {
                awaitAppForeground()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportModelInitializationFailure("initEngineWhenReady", e)
                return
            }
            Log.i(
                TAG,
                "Eager inference initialization permitted at lifecycle state=" +
                    ProcessLifecycleOwner.get().lifecycle.currentState,
            )
        }

        var watchdogAttempt: Long? = null
        try {
            Gemma4InitLock.mutex.withLock {
                _modelInitializationError.value = null
                try {
                    if (inferenceEngine.isReady.value) {
                        // The singleton engine is already warm — hydrate from the model it is
                        // actually running, never from the current preference (preference changes
                        // take effect on next launch). The engine must not be re-initialised (#1459).
                        loadedConversationModel()?.let { hydrateActiveModelState(it) }
                        // Mirror the cold path's post-initialize sync: the engine allocated a
                        // clamped KV-cache size that supersedes the persisted setting.
                        inferenceEngine.resolvedMaxTokens.value.takeIf { it > 0 }?.let {
                            activeContextWindowSize = it
                        }
                        installFullSystemPrompt()
                        return
                    }

                    watchdogAttempt = startModelInitializationWatchdog("initEngineWhenReady")

                    val preferred = downloadManager.preferredConversationModel()

                    val modelPath = downloadManager.getModelPath(preferred) ?: return
                    val settings = hydrateActiveModelState(preferred)
                    // Arctic Embed uses CPU only (no GPU conflict with Gemma-4).
                    // embeddingEngine.close() removed — it silently broke search_memory (#445)
                    inferenceEngine.initialize(ModelConfig(
                        modelPath = modelPath,
                        systemPrompt = buildSystemPrompt(),
                        maxTokens = settings.contextWindowSize,
                        temperature = settings.temperature,
                        topP = settings.topP,
                        topK = settings.topK,
                        thinkingEnabled = settings.showThinkingProcess,
                        speculativeDecodingEnabled = settings.speculativeDecodingEnabled,
                        toolProvider = toolProvider,
                        spokenRequest = eagerLoadIsForSpokenRequest(),
                    ))
                    // Sync to actual clamped KV-cache size (safeTokenCount / hardware-tier cap).
                    // settings.contextWindowSize may be power-of-2 (e.g. 4096→4000) and the
                    // resolved value is what LiteRT actually allocated — use it for reset thresholds.
                    inferenceEngine.resolvedMaxTokens.value.takeIf { it > 0 }?.let {
                        activeContextWindowSize = it
                    }
                    clearContextEstimates()
                    turnsSinceReset = 0
                    installFullSystemPrompt()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportModelInitializationFailure("initEngineWhenReady", e)
                }
            }
        } finally {
            watchdogAttempt?.let(::stopModelInitializationWatchdog)
        }
    }

    /**
     * #3299: the eager load of [initEngineWhenReady] runs for a spoken request, not for a user who opened the chat. That is
     * a spoken turn in this chat, a chat opened to run a spoken query that is not submitted yet, or a hold that is not this
     * chat's own turn: "Hey Jandal" brought the app to the front with this chat still on screen.
     */
    private fun eagerLoadIsForSpokenRequest(): Boolean = spokenTurn ||
        (savedStateHandle.get<Boolean>("speakResponse") == true && !savedStateHandle.get<String>("initialQuery").isNullOrBlank() &&
            savedStateHandle.get<String>(STATE_INITIAL_QUERY_USED) == null) ||
        (InferenceGenerationService.isVoiceHandoffPending() && !InferenceGenerationService.isVoiceHandoffLive(activeTurnHandoffSeq))

    /**
     * Lazily initialises the Gemma-4 [InferenceEngine] on the first [sendMessage] that
     * routes to the streaming path.
     *
     * Uses the process-wide [Gemma4InitLock.mutex], shared with note-title startup, to guarantee
     * idempotency: if called concurrently, the second caller waits for the first to finish,
     * then finds [InferenceEngine.isReady] already true, hydrates the ViewModel-local
     * model/settings state and returns without re-initialising the engine (#1459).
     *
     * Only waits for the preferred conversation model to be on disk via
     * [ModelDownloadManager.getModelPath] (file-existence check) — does NOT block on the
     * [ModelDownloadManager.downloadStates] flow so that manually ADB-pushed models are
     * recognised immediately.
     */
    private suspend fun initGemma4(safeModelTest: Boolean = false) {
        var watchdogAttempt: Long? = null
        try {
            Gemma4InitLock.mutex.withLock {
                _modelInitializationError.value = null
                try {
                    if (inferenceEngine.isReady.value) {
                        // Same already-ready hydration as [initEngineWhenReady] (#1459): hydrate
                        // from the model the singleton engine is actually running, never
                        // re-initialise it.
                        loadedConversationModel()?.let { hydrateActiveModelState(it) }
                        inferenceEngine.resolvedMaxTokens.value.takeIf { it > 0 }?.let {
                            activeContextWindowSize = it
                        }
                        installFullSystemPrompt()
                        return
                    }
                    watchdogAttempt = startModelInitializationWatchdog("initGemma4")

                    val preferred = downloadManager.preferredConversationModel()
                    val modelPath = downloadManager.getModelPath(preferred) ?: return
                    val settings = hydrateActiveModelState(preferred)
                    // Arctic Embed uses CPU only (no GPU conflict with Gemma-4).
                    // embeddingEngine.close() removed — it silently broke search_memory (#445)
                    Log.d(TAG, "initEngineWhenReady: modelId=${preferred.modelId} speculativeDecodingEnabled=${settings.speculativeDecodingEnabled}")
                    inferenceEngine.initialize(ModelConfig(
                        modelPath = modelPath,
                        systemPrompt = buildSystemPrompt(
                            includeCurrentDateTime = !safeModelTest,
                            includeProfile = !safeModelTest && LockedActionGate.personalReadsAllowed(),
                        ),
                        maxTokens = settings.contextWindowSize,
                        temperature = settings.temperature,
                        topP = settings.topP,
                        topK = settings.topK,
                        thinkingEnabled = settings.showThinkingProcess,
                        speculativeDecodingEnabled = settings.speculativeDecodingEnabled,
                        toolProvider = toolProvider,
                        spokenRequest = spokenTurn,
                    ))
                    // Sync to actual clamped KV-cache size (safeTokenCount / hardware-tier cap).
                    inferenceEngine.resolvedMaxTokens.value.takeIf { it > 0 }?.let {
                        activeContextWindowSize = it
                    }
                    clearContextEstimates()
                    turnsSinceReset = 0
                    // Rebuild system prompt now that activeBackend is resolved (backend field
                    // was null during initialize()).
                    val personal = LockedActionGate.personalReadsAllowed()
                    installSystemPrompt(
                        buildSystemPrompt(
                            includeCurrentDateTime = !safeModelTest,
                            includeProfile = !safeModelTest && personal,
                        ),
                        personal = !safeModelTest && personal,
                    )
                    // A chat with no completed reply has no history to replay, so the install is recorded. The pending user
                    // message does not count (#1703, F5).
                    if (_messages.value.none { it.role == ChatMessage.Role.ASSISTANT }) recordConversationEpoch()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportModelInitializationFailure("initGemma4", e)
                }
            }
        } finally {
            watchdogAttempt?.let(::stopModelInitializationWatchdog)
        }
    }

    private fun reportModelInitializationFailure(
        operation: String,
        error: Exception,
        endHandoff: Boolean = true,
        handoffSeq: Int = activeTurnHandoffSeq,
    ) {
        // A failed init produces no reply, so the voice handoff hold must not keep the service up until its cap (#2264).
        // The watchdog passes endHandoff = false: its init is still running and may yet reply.
        if (endHandoff) InferenceGenerationService.endVoiceHandoff(handoffSeq)
        Log.e(TAG, "$operation failed", error)
        val message = "Failed to load AI model: ${error.message ?: "Unknown error"}"
        if (inferenceEngine.isReady.value) {
            _error.value = message
        } else {
            _modelInitializationError.value = message
        }
    }

    private fun startModelInitializationWatchdog(operation: String): Long {
        val attempt = ++modelInitializationWatchdogSequence
        modelInitializationWatchdogJob?.cancel()
        modelInitializationWatchdogJob = viewModelScope.launch {
            delay(MODEL_INITIALIZATION_WATCHDOG_MS)
            if (attempt == modelInitializationWatchdogSequence && !inferenceEngine.isReady.value) {
                reportModelInitializationFailure(
                    operation,
                    IllegalStateException(
                        "Model initialization is taking too long. Retry, or restart the app if this continues.",
                    ),
                    endHandoff = false,
                )
            }
        }
        return attempt
    }

    private fun stopModelInitializationWatchdog(attempt: Long) {
        if (inferenceEngine.isReady.value) {
            modelInitializationWatchdogSequence++
            _modelInitializationError.value = null
            modelInitializationWatchdogJob?.cancel()
            modelInitializationWatchdogJob = null
        } else if (attempt == modelInitializationWatchdogSequence) {
            modelInitializationWatchdogJob?.cancel()
            modelInitializationWatchdogJob = null
        }
    }

    /**
     * Immediately appends a completed assistant message to the UI and persists it to Room.
     * Used by the QuickIntentRouter skill-dispatch path where there is no streaming.
     *
     * [shouldIndex] — set false for device action responses, slot-fill prompts, and error
     * messages that should not surface in future RAG retrievals.
     */
    private suspend fun appendAssistantMessage(
        convId: String,
        content: String,
        shouldIndex: Boolean = true,
        spokenSummary: String? = null,
        speak: Boolean = true,
        persist: Boolean = true,
    ): String? {
        // #3157: a tool name is never shown as a reply. The model sometimes writes one in place of a call.
        if (isRawToolName(content.trim())) {
            return appendAssistantMessage(convId, UnknownIntentReplies.GENERIC_REPLY, shouldIndex, spokenSummary, speak, persist)
        }
        val msgId = UUID.randomUUID().toString()
        val msg = ChatMessage(
            id = msgId,
            role = ChatMessage.Role.ASSISTANT,
            content = content,
        )
        _messages.update { it + msg }
        var savedId: String? = null
        if (persist) {
            savedId = storeReply(convId, content, messageId = msgId)
            if (shouldIndex) indexForRag(savedId, convId, content) else leaveOutOfIndex(savedId)
        }
        if (speak) {
            speakAssistantReplyIfNeeded(content, spokenSummary)
        }
        return savedId
    }

    /**
     * Handles the reply to the intro chat (#2530). The reply is saved to the profile through [UserProfileRepository],
     * not sent to Gemma. A skip word saves nothing. The intro is then cleared, so later turns are normal chat.
     */
    private fun handleIntroReply(convId: String, text: String, submitMode: SubmitMode) {
        setIntroPending(false)
        pendingVoiceReply = submitMode == SubmitMode.Voice
        val replyId = UUID.randomUUID().toString()
        // Both rows are saved under the ids on screen, so a later forget mark reaches the same message (#2939).
        val userUiId = UUID.randomUUID().toString()
        _messages.update {
            it + ChatMessage(id = userUiId, role = ChatMessage.Role.USER, content = text)
        }
        _messages.update {
            it + ChatMessage(id = replyId, role = ChatMessage.Role.ASSISTANT, content = IntroChat.SAVING_PLACEHOLDER)
        }
        viewModelScope.launch {
            var outcome: Pair<String, Boolean>? = null
            try {
                // Back during the extraction must not lose the save, so the work runs outside this scope's cancellation.
                outcome = withContext(NonCancellable) {
                    conversationRepository.addMessage(convId, "user", text, messageId = userUiId)
                    val result = if (IntroChat.isSkip(text)) {
                        IntroChat.SKIP_REPLY to false
                    } else {
                        // A code or password goes into the profile only when the user asks for it (#2981).
                        val toKeep = UnaskedSecrets.without(text, listOf(UnaskedSecrets.Said(byUser = true, text)))
                        val combined = IntroChat.combined(
                            existing = userProfileRepository.get(),
                            reply = toKeep,
                            maxLength = userProfileRepository.maxLength,
                        )
                        val ok = toKeep.isNotBlank() && saveIntroText(combined)
                        val message = when {
                            toKeep.isBlank() -> SECRET_NOT_SAVED
                            !ok -> IntroChat.SAVE_FAILED_REPLY
                            toKeep != text -> IntroChat.savedReply(userProfileRepository.getName()) + "\n\n" + SECRET_NOT_SAVED
                            else -> IntroChat.savedReply(userProfileRepository.getName())
                        }
                        message to ok
                    }
                    storeReply(convId, result.first, messageId = replyId)
                    leaveOutOfIndex(replyId)
                    result
                }
            } finally {
                // The placeholder never stays on screen: it becomes the reply, or goes if the save did not finish.
                val done = outcome
                _messages.update { list ->
                    list.mapNotNull { message ->
                        when {
                            message.id != replyId -> message
                            done == null -> null
                            else -> message.copy(content = done.first, profileAction = done.second)
                        }
                    }
                }
                _voiceCaptureState.value = VoiceCaptureState.Idle
                if (outcome == null) {
                    // Nothing was spoken, so the voice flags are cleared here. A finished reply clears them when it is spoken.
                    pendingVoiceReply = false
                    _voiceMode.value = null
                }
            }
            val (reply, saved) = outcome ?: return@launch
            speakAssistantReplyIfNeeded(reply, IntroChat.SAVED_SPOKEN.takeIf { saved && SECRET_NOT_SAVED !in reply })
        }
    }

    /**
     * Saves the intro text in two steps (#2530). The raw text with the regex parse is written first, so it is kept even
     * if the chat is left during extraction. The LLM extraction then upgrades the structured fields. Cancellation is
     * rethrown, never swallowed.
     */
    private suspend fun saveIntroText(text: String): Boolean =
        try {
            userProfileRepository.saveRaw(text)
            userProfileRepository.save(text)
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            false
        }

    /**
     * Adds UI-only assistant guidance that should be visible immediately but must not be
     * persisted to Room, indexed for RAG, or replayed into LiteRT history.
     */
    private fun appendTransientAssistantMessage(content: String) {
        val msg = ChatMessage(
            id = UUID.randomUUID().toString(),
            role = ChatMessage.Role.ASSISTANT,
            content = content,
        )
        _messages.update { it + msg }
    }

    /**
     * Runs one planner step for [text]. A Stop during the step (replacing a day, variety repair, a recipe) reaches here as a
     * CancellationException (#2504). The turn then ends with a reply and its working state is cleared, and this returns null.
     * Our own scope's cancel still propagates.
     */
    private suspend fun runMealPlannerTurn(
        convId: String,
        text: String,
        explicitMealPlannerStart: Boolean,
    ): MealPlannerReply? =
        try {
            if (explicitMealPlannerStart) {
                mealPlannerCoordinator.startOrResume(convId)
            } else {
                mealPlannerCoordinator.ingestUserMessage(
                    conversationId = convId,
                    text = text,
                    onPlannerMessage = { plannerMessage ->
                        appendAssistantMessage(convId, plannerMessage, shouldIndex = false, speak = false)
                    },
                    onPlannerActivityChanged = { activity ->
                        setMealPlannerActivity(activity)
                    },
                )
            }
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            Log.i("KernelAI", "Meal planner turn stopped by the user")
            refreshMealPlannerActivity(convId)
            _isPreparingResponse.value = false
            appendAssistantMessage(convId, PLANNER_STOPPED_REPLY, shouldIndex = false)
            null
        }

    private suspend fun refreshMealPlannerActivity(conversationId: String) {
        setMealPlannerActivity(mealPlannerCoordinator.activeSessionActivity(conversationId))
    }

    private fun setMealPlannerActivity(activity: MealPlannerActivity?) {
        _mealPlannerActivity.value = activity
        if (activity != null && _voiceCaptureState.value is VoiceCaptureState.Processing) {
            _voiceCaptureState.value = VoiceCaptureState.Idle
        }
    }

    /** Like [appendAssistantMessage] but also attaches a [ToolCallInfo] chip so the UI shows
     *  which skill produced the reply. Used by the DirectReply path (QuickIntentRouter skills
     *  that bypass the LLM). */
    private suspend fun appendAssistantMessageWithToolCall(
        convId: String,
        content: String,
        skillName: String,
        requestJson: String,
        isSuccess: Boolean,
        presentation: ToolPresentation? = null,
        spokenSummary: String? = null,
        speak: Boolean = true,
        persist: Boolean = true,
        indexed: Boolean = true,
    ) {
        // #3157: a tool name is never shown as a reply, whichever path it came by.
        if (isRawToolName(content.trim())) {
            return appendAssistantMessageWithToolCall(
                convId, UnknownIntentReplies.GENERIC_REPLY, skillName, requestJson, isSuccess, presentation, spokenSummary, speak, persist, indexed,
            )
        }
        val msgId = UUID.randomUUID().toString()
        val toolCall = ToolCallInfo(
            skillName = skillName,
            requestJson = requestJson,
            resultText = content,
            isSuccess = isSuccess,
            presentation = presentation,
            spokenSummary = spokenSummary,
        )
        val msg = ChatMessage(
            id = msgId,
            role = ChatMessage.Role.ASSISTANT,
            content = content,
            toolCall = toolCall,
        )
        _messages.update { it + msg }
        if (persist) {
            val savedId = storeReply(
                convId, content,
                toolCallJson = toolCall.toJsonString(),
                messageId = msgId,
            )
            if (skillName in FORGET_INTENTS) recordForgetTurn(skillName, savedId, isFailedUndo = content == ForgetMemoryReplies.UNDO_FAILED)
            if (indexed && shouldIndexToolCallResult(skillName)) indexForRag(savedId, convId, content) else leaveOutOfIndex(savedId)
        }
        if (speak) {
            speakAssistantReplyIfNeeded(content, spokenSummary)
        }
    }

    /**
     * #2939: marks the forget-flow turn that just ran, whatever its outcome: the whole request, also when it has a second
     * statement (#3006), the reply, and for a confirm the yes or choice turn. The message that
     * stated the fact is marked only when a forget runs, in the repository, so a "no" leaves the fact replayable.
     */
    private suspend fun recordForgetTurn(skillName: String, savedId: String?, isFailedUndo: Boolean = false) {
        val pending = forgetMemoryPending ?: return
        val turnId = pending.requestMessageId
        val ids = when (skillName) {
            in FORGET_INTENTS -> listOfNotNull(savedId, turnId)
            else -> emptyList()
        }
        conversationRepository.markForgetCommand(ids)
        val hasForgotten = skillName == "confirm_forget_memory" && pending.lastOutcome == ForgetOutcome.FORGOTTEN
        if (hasForgotten || (skillName == "undo_forget" && pending.lastOutcome == ForgetOutcome.UNDONE)) requestHistoryReplay("forgotten")
        syncForgetStateInChat()
        // #2960: "undo" and the button mean the forget of this reply, also when an undo failed and can be tried again.
        if (savedId != null && (hasForgotten || isFailedUndo)) ForgetUndo.repliedWith(savedId)
    }

    /**
     * True when any chat marked forget turns since this screen last copied them (#2939). A counter in the repository,
     * so an ordinary send reads no messages.
     */
    private fun forgetMarksChangedSinceSync(): Boolean {
        val version = conversationRepository.forgetMarkVersion()
        if (version == seenForgetMarkVersion) return false
        seenForgetMarkVersion = version
        return true
    }

    /**
     * #3050: a reply that was being written while a forget ran is marked as forgotten when it is saved, so it is not
     * indexed, replayed or searched. The history is rebuilt without it before the next turn.
     */
    private suspend fun markReplyIfForgotDuringTurn(savedId: String, forgetCountAtStart: Long = forgetCountAtTurnStart) {
        if (!conversationRepository.markIfForgotSince(savedId, forgetCountAtStart)) return
        leaveOutOfIndex(savedId)
        syncForgetStateInChat()
        requestHistoryReplay("forgotten")
    }

    /** #2939: copies the stored forget state onto the chat's messages. No history rebuild; see [recordForgetTurn]. */
    private suspend fun syncForgetStateInChat() {
        val convId = conversationId ?: return
        val stored = conversationRepository.getMessagesOnce(convId).associate { it.id to it.forgetState }
        _messages.update { list -> list.filterNot { ForgetState.isRemoved(it.id) }.map { if (stored[it.id] == it.forgetState) it else it.copy(forgetState = stored[it.id]) } }
    }

    /**
     * Re-executes a QIR call (weather or calendar) after its permission is granted. The user message was
     * already persisted by [sendMessage], so this path appends only the resulting assistant message.
     */
    private suspend fun retryWeatherLocationAction(
        convId: String,
        pending: PendingWeatherLocationAction,
    ) {
        val directSkill = skillRegistry.get(pending.intentName)
        val (skill, callParams) = if (directSkill != null) {
            directSkill to pending.params
        } else {
            skillRegistry.get("run_intent") to
                (mapOf("intent_name" to pending.intentName) + pending.params)
        }
        if (skill == null) {
            appendAssistantMessage(
                convId = convId,
                content = "I couldn't complete that request.",
                shouldIndex = false,
            )
            return
        }

        when (val result = SkillOutcomeEvents.execute(skill, callParams, IntentRoute.OTHER)) {
            is SkillResult.SlotQuestion -> {
                openSkillQuestion(convId, pending.intentName, callParams, result.request)
                return
            }
            is SkillResult.DirectReply -> appendAssistantMessageWithToolCall(
                convId = convId,
                content = result.content,
                skillName = pending.intentName,
                requestJson = callParams.toString(),
                isSuccess = true,
                presentation = result.presentation,
                spokenSummary = spokenSummaryFrom(result),
            )
            is SkillResult.Success -> appendAssistantMessage(
                convId = convId,
                content = result.content,
                shouldIndex = false,
                spokenSummary = spokenSummaryFrom(result),
            )
            is SkillResult.Failure -> appendAssistantMessage(
                convId = convId,
                content = result.error,
                shouldIndex = false,
                spokenSummary = result.error,
            )
            is SkillResult.CapabilityRequired -> presentCapabilityRequired(
                convId = convId,
                query = pending.query,
                intentName = pending.intentName,
                params = pending.params,
                submitMode = pending.submitMode,
                result = result,
            )
            else -> appendAssistantMessage(
                convId = convId,
                content = "I couldn't complete that request.",
                shouldIndex = false,
            )
        }
    }


    fun retryDownload(model: KernelModel) {
        downloadManager.startDownload(model, force = false)
    }

    fun retryModelInitialization() {
        _modelInitializationError.value = null
        viewModelScope.launch { initEngineWhenReady() }
    }

    fun onInputChanged(text: String) {
        _inputText.value = text
        savedStateHandle["inputText"] = text
        if (_error.value != null) _error.value = null
    }

    /** Applies a ViewModel-originated draft change; typing updates use [onInputChanged] instead. */
    fun replaceInputText(text: String) {
        onInputChanged(text)
        val next = InputTextReplacement(_inputTextReplacement.value.revision + 1L, text)
        _inputTextReplacement.value = next
        savedStateHandle["inputTextReplacementRevision"] = next.revision
        savedStateHandle["inputTextReplacementText"] = next.text
    }

    /** Prefills the composer from a planner smart reply chip; chips never auto-submit. */
    fun onSmartReplySelected(suggestion: MealPlannerSuggestion) {
        val replacement = when (suggestion.composeMode) {
            MealPlannerSuggestionComposeMode.REPLACE -> suggestion.command
            MealPlannerSuggestionComposeMode.APPEND_COMMA ->
                appendSmartReplyValue(_inputText.value, suggestion.command)
            MealPlannerSuggestionComposeMode.STRIP_NEGATION_IF_APPENDING ->
                appendSmartReplyValue(stripNegationPrefixes(_inputText.value), suggestion.command)
        }
        replaceInputText(replacement)
    }

    private fun appendSmartReplyValue(current: String, command: String): String {
        val trimmedCurrent = current.trim()
        if (trimmedCurrent.isBlank()) return command
        val normalizedCommand = command.trim().lowercase()
        val existingValues = trimmedCurrent.split(',').map { it.trim().lowercase() }.filter { it.isNotBlank() }
        if (normalizedCommand in existingValues) {
            return trimmedCurrent
        }
        return if (trimmedCurrent.endsWith(',')) {
            "$trimmedCurrent $command"
        } else {
            "$trimmedCurrent, $command"
        }
    }

    private fun stripNegationPrefixes(current: String): String {
        return current
            .replace(Regex("no dietary requirements\\s*,?\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("no protein preferences?\\s*,?\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("no cuisine preferences?\\s*,?\\s*", RegexOption.IGNORE_CASE), "")
            .trimEnd(',', ' ')
    }
    /** Starts a one-shot voice capture: user speaks once, reply may be spoken, then loop ends. */
    fun startVoiceInput() = startVoiceInput(VoiceMode.OneShot)

    /**
     * Starts back-and-forth conversational voice: after each spoken reply the microphone
     * re-arms automatically until the user explicitly stops or leaves the conversation.
     */
    fun startBackAndForthVoiceInput() = startVoiceInput(VoiceMode.BackAndForth)

    private fun ownsCommandVoiceCapture(captureSessionId: Long): Boolean =
        chatVoiceSessionId == captureSessionId &&
            (_voiceCaptureState.value == VoiceCaptureState.Preparing ||
                _voiceCaptureState.value is VoiceCaptureState.Listening ||
                _voiceCaptureState.value is VoiceCaptureState.Processing)

    /** Modes the chat mic can capture: a dictation, a command, or a free-text slot reply while a slot question is pending. */
    private fun isChatMicEvent(mode: VoiceCaptureMode): Boolean =
        mode == VoiceCaptureMode.Command || mode == VoiceCaptureMode.Dictation || mode == VoiceCaptureMode.SlotReply

    /** The mode for a chat mic press; see [chatCaptureModeFor]. */
    private fun chatCaptureMode(): VoiceCaptureMode = chatCaptureModeFor(
        pendingSlot = conversationId?.let { slotFillerManager.pendingRequestFor(it) }?.missingSlot?.name,
        placeDidYouMeanPending = pendingPlaceDidYouMean != null,
    )

    /** #2877: whether this mic press answers a question with the user's own words; see [isFreeTextAnswer]. */
    private fun chatCaptureFreeText(): Boolean =
        conversationId?.let { slotFillerManager.pendingRequestFor(it) }
            ?.let { isFreeTextAnswer(it.intentName, it.missingSlot.name) } == true

    /** #2865: whether this mic press answers a spoken yes/no confirm; see [chatCaptureShortAnswerFor]. */
    private fun chatCaptureShortAnswer(): Boolean = chatCaptureShortAnswerFor(
        pendingSlot = conversationId?.let { slotFillerManager.pendingRequestFor(it) }?.missingSlot?.name,
        placeDidYouMeanPending = pendingPlaceDidYouMean != null,
        confirmationPending = pendingConfirmationIntent != null,
        lockedHoldIn = LockedActionGate.isHeldIn(conversationId),
    )

    /**
     * #2079: the "Did you mean" question for a navigation or weather place that is a near miss of an NZ
     * place name, or null. Nothing is rewritten here; the suggested utterance is used only after a yes.
     */
    private suspend fun placeDidYouMeanQuestionFor(
        route: QuickIntentRouter.RouteResult,
        text: String,
    ): PendingPlaceDidYouMean? {
        // Read the stored flag now: its collector may not have emitted yet on a freshly created view model.
        if (voiceOutputPreferences.placeDidYouMeanEnabled.firstOrNull() != true) return null
        val suggester = placeDidYouMeanSuggester ?: return null
        return placeDidYouMeanQuestionWithin(suggester, route, text)
    }

    private fun beginChatVoiceAttempt(): Long {
        val attemptId = ++chatVoiceAttemptId
        chatVoiceStartJob?.cancel()
        chatVoiceStartJob = null
        chatVoiceNoticeJob?.cancel()
        chatVoiceNoticeJob = null
        chatVoiceSessionId = null
        chatVoiceAwaitingFinal = false
        return attemptId
    }

    private fun bindChatVoiceSession(captureSessionId: Long, attemptId: Long) {
        if (attemptId != chatVoiceAttemptId || _voiceCaptureState.value != VoiceCaptureState.Preparing) return
        chatVoiceNoticeJob?.cancel()
        chatVoiceSessionId = captureSessionId
        chatVoiceAwaitingFinal = false
        chatVoiceNoticeJob = viewModelScope.launch {
            voiceInputController.noticesFor(captureSessionId).collect {
                if (attemptId == chatVoiceAttemptId && chatVoiceSessionId == captureSessionId) _error.value = it
            }
        }
    }

    private fun finishCancelledChatVoiceStart(attemptId: Long, captureSessionId: Long?) {
        if (attemptId != chatVoiceAttemptId) return
        if (captureSessionId != null && chatVoiceSessionId != captureSessionId) return
        if (_voiceCaptureState.value !is VoiceCaptureState.Preparing &&
            !(_voiceCaptureState.value is VoiceCaptureState.Processing && chatVoiceAwaitingFinal)
        ) return
        chatVoiceStartJob = null
        chatVoiceSessionId = null
        chatVoiceNoticeJob?.cancel()
        chatVoiceNoticeJob = null
        chatVoiceAwaitingFinal = false
        _voiceMode.value = null
        _voiceCaptureState.value = VoiceCaptureState.Idle
    }

    private fun launchChatVoiceAttempt(
        attemptId: Long,
        reason: String,
        retry: Boolean = false,
        beforeStart: suspend () -> String? = { null },
    ) {
        chatVoiceStartJob = viewModelScope.launch {
            // A non-null refusal is the error to show: the attempt ends and the mic stays closed (#2241).
            val refusal = beforeStart()
            if (attemptId != chatVoiceAttemptId) return@launch
            if (refusal != null) {
                chatVoiceStartJob = null
                awaitingVoicePlaybackCompletion = false
                _voiceMode.value = null
                pendingVoiceReply = false
                _voiceCaptureState.value = VoiceCaptureState.Idle
                _error.value = refusal
                return@launch
            }
            if (BuildConfig.DEBUG) Log.d(TAG, "ChatVoiceCapture start reason=$reason attempt=$attemptId")
            // #2944: a retry (the request's second listen) never hands a stall to the offline model.
            when (
                val result = withVoiceRetryAttempt(retry) {
                    withFreeTextAnswer(chatCaptureFreeText()) {
                        voiceInputController.startListening(
                            mode = chatCaptureMode(),
                            onSessionAdmitted = { sessionId -> bindChatVoiceSession(sessionId, attemptId) },
                            shortAnswer = chatCaptureShortAnswer(),
                        )
                    }
                }
            ) {
                is VoiceInputStartResult.Started -> {
                    if (attemptId == chatVoiceAttemptId &&
                        _voiceCaptureState.value == VoiceCaptureState.Preparing
                    ) _voiceCaptureState.value = VoiceCaptureState.Listening()
                }
                is VoiceInputStartResult.Unavailable -> {
                    if (attemptId == chatVoiceAttemptId) {
                        chatVoiceStartJob = null
                        awaitingVoicePlaybackCompletion = false
                        _voiceMode.value = null
                        pendingVoiceReply = false
                        _voiceCaptureState.value = VoiceCaptureState.Idle
                        _error.value = if (result.recovery != null) result.message else withVoiceSettingsHint(result.message)
                        _voiceRefusal.value = result.recovery?.let { VoiceRefusal(result.message, it) }
                    }
                }
                is VoiceInputStartResult.Cancelled ->
                    finishCancelledChatVoiceStart(attemptId, result.captureSessionId)
            }
        }
    }

    /** #2070/#2241/#2413: speaks [retry], the re-prompt, then reopens the mic. A re-prompt that never plays surfaces [errorMessage]. */
    private fun retryChatVoice(retry: String, errorMessage: String, reason: String, echoGuard: Boolean = true) {
        val attemptId = beginChatVoiceAttempt()
        _voiceCaptureState.value = VoiceCaptureState.Preparing
        launchChatVoiceAttempt(attemptId, reason = reason, retry = true) {
            _error.value = null
            // #2070: speak the re-prompt, then reopen the mic. Off when spoken responses are off.
            // #2241: the mic reopens only after the re-prompt has started and stopped. A re-prompt
            // that never plays keeps the mic closed and surfaces the error.
            if (!spokenResponsesEnabled) return@launchChatVoiceAttempt null
            chatRetryPromptPending = true
            try {
                val spoken = voiceOutputController.speakRetryPrompt(retry)
                if (BuildConfig.DEBUG) Log.d(TAG, "ChatVoiceReask textLen=${retry.length} spoken=$spoken")
                if (!spoken) return@launchChatVoiceAttempt errorMessage
                // #2508: the mic reopens a short moment after playback stops, so the speaker's tail is not captured.
                if (echoGuard) reaskEchoPrompt = retry
                delay(REASK_CAPTURE_DELAY_MS)
                null
            } finally {
                chatRetryPromptPending = false
            }
        }
    }

    /** #2508: the reopened mic heard Jandal's own re-ask. It is silence: never sent to the model. */
    private fun discardEchoedReask() {
        if (BuildConfig.DEBUG) Log.d(TAG, "ChatVoiceEcho discarded as silence")
        awaitingVoicePlaybackCompletion = false
        pendingVoiceReply = false
        voicePresynthesis.discard()
        onSilentChatCapture(ECHO_CAPTURE_MESSAGE, handedOff = false)
    }

    private fun openSlotName(): String? = conversationId?.let { slotFillerManager.pendingRequestFor(it) }?.missingSlot?.name

    /** #3127: the call to run when the words of a failed capture are a call for help. The capture then goes no further (#2877). */
    private fun cutCallForHelp(heard: String): QuickIntentRouter.MatchedIntent? =
        quickIntentRouter.emergencyCallInCutWords(heard, answerTo = openSlotName())

    /**
     * #3127: the recogniser failed after it had recognised [heard]. The words go into the text box for the user to check and
     * send; they never run by themselves, because they may be cut off. The exception is an explicit call for help ("call 111"):
     * it opens the dialler, never a contact or a direct call. Returns false when a question is open or the box already holds a draft: the usual re-ask follows.
     */
    private fun handleHeardText(heard: String): Boolean {
        val openSlot = openSlotName()
        val cutCall = cutCallForHelp(heard)
        if (cutCall != null && emergencyCallEndsTurn(heard, SubmitMode.Voice, cutCall, showHelpReply = HelpReply.isFor(heard))) {
            chatVoiceAwaitingFinal = false
            return true
        }
        if (openSlot != null || _inputText.value.isNotBlank()) return false
        Log.d(TAG, "ChatViewModel: no match after a partial, text kept for the user (len=${heard.length})")
        _voiceMode.value = null
        _voiceCaptureState.value = VoiceCaptureState.Idle
        replaceInputText(heard)
        _error.value = HEARD_TEXT_NOTICE
        if (spokenResponsesEnabled) {
            viewModelScope.launch { voiceOutputController.speak(VoiceSpeakRequest(HEARD_TEXT_NOTICE)) }
        }
        return true
    }

    /**
     * A capture that heard nothing usable on the chat mic: the silent re-prompt of an open question (#2413), the command
     * re-prompt (#2070), or the error. [message] is the error shown when nothing re-prompts. [retryBlocked] is false after
     * a hand-off in which the offline model heard nothing (#2944); a held action still never re-asks after any hand-off.
     */
    private fun onSilentChatCapture(message: String, handedOff: Boolean, retryBlocked: Boolean = handedOff) {
        // #2837: silence on a held HIGH action's question re-asks once, as a slot question does, then cancels with the
        // cancel text. A hand-off capture never re-asks (it would restart the failing recognizer, #1853).
        // A hold that lapsed during the capture counts as held here: its second silence cancels too (no re-ask after it).
        val heldId = LockedActionGate.askedHoldId()
        val holdLive = LockedActionGate.isHeldIn(conversationId)
        // Only the capture that re-asked this hold can find it closed. Once said, reaskedHoldId is cleared, so the
        // cancel line is said once and later silent captures take the command retry.
        val closedAfterReask = heldId != 0 && reaskedHoldId == heldId &&
            LockedActionGate.closedHoldIdIn(conversationId) == heldId
        if (holdLive || closedAfterReask) {
            val question = LockedActionGate.heldQuestion()
            if (holdLive && !handedOff && question != null && reaskedHoldId != heldId &&
                LockedActionGate.remainingHoldMs() >= LockedActionGate.CHAT_REASK_MIN_HOLD_MS
            ) {
                reaskedHoldId = heldId
                retryChatVoice("Sorry, I didn't catch that. $question", message, reason = "lockedHoldReask")
                return
            }
            // Cancelling records the hold as closed, so a yes or no it hears next is answered without the model.
            LockedActionGate.cancelPending()
            reaskedHoldId = 0
            endOpenQuestion(LockedActionReplies.CANCELLED)
            return
        }
        // #2413: a silent miss on an open question counts against its cap, the one typed misses use.
        // Past the cap the question ends quietly. A command gets one silent re-prompt (#2070).
        val slotId = conversationId?.takeIf { slotFillerManager.hasPendingFor(it) }
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "ChatVoiceError handedOff=$handedOff slotPending=${slotId != null} placePending=${pendingPlaceDidYouMean != null}")
        }
        if ((slotId != null || pendingPlaceDidYouMean != null) && !retryBlocked) {
            // #2508: free-text message bodies are never echo-guarded; the user dictates them.
            val echoGuard = slotId == null || !slotSkipsEchoGuard(slotFillerManager.pendingRequestFor(slotId)?.missingSlot?.name.orEmpty())
            val reprompt = if (slotId != null) silentSlotMiss(slotId) else silentPlaceMiss()
            if (reprompt != null) {
                // #2416: one apology, even when the question already carries one from a non-answer.
                retryChatVoice(withRetryApology(reprompt), message, reason = "slotReask", echoGuard = echoGuard)
            } else {
                val reply = if (slotId != null) SLOT_LEFT_REPLY else PLACE_QUESTION_DROPPED_REPLY
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "ChatVoiceGiveUp kind=${if (slotId != null) "slot" else "place"} reply=\"$reply\"")
                }
                endOpenQuestion(reply)
            }
            return
        }
        if (chatCommandVoiceRetryCount < COMMAND_MAX_VOICE_RETRIES && !retryBlocked) {
            chatCommandVoiceRetryCount++
            Log.d(TAG, "ChatViewModel: voice error — silent retry $chatCommandVoiceRetryCount/$COMMAND_MAX_VOICE_RETRIES")
            retryChatVoice("Sorry, I didn't catch that. Please try again.", message, reason = "commandRetry")
        } else if (pendingPlaceDidYouMean != null) {
            // #2079: an error after a hand-off drops the question. Nothing is acted on without a yes.
            endOpenQuestion(PLACE_QUESTION_DROPPED_REPLY)
        } else {
            _voiceMode.value = null
            _voiceCaptureState.value = VoiceCaptureState.Idle
            _error.value = withVoiceSettingsHint(message)
        }
    }

    /** #2413: one silent miss on the open slot. The re-ask, or null once the cap has dropped the slot. */
    private fun silentSlotMiss(slotId: String): String? {
        val reask = slotFillerManager.onMissedReply(slotId) as? SlotFillResult.NeedsMore
        if (BuildConfig.DEBUG) Log.d(TAG, "ChatVoiceSilence kind=slot misses=${reask?.request?.misses ?: "dropped"}")
        return reask?.request?.promptMessage
    }

    /** #2413: one silent miss on the open place question. The re-ask, or null once the cap has dropped it. */
    private fun silentPlaceMiss(): String? {
        val question = pendingPlaceDidYouMean ?: return null
        val misses = nextMissCount(question.misses, SLOT_REPLY_MAX_VOICE_RETRIES)
        if (misses == null) {
            pendingPlaceDidYouMean = null
            return null
        }
        pendingPlaceDidYouMean = question.copy(misses = misses)
        return question.prompt
    }

    /** #2079/#2413: the question ends with nothing acted on. Says [reply] and adds it to the chat. */
    private fun endOpenQuestion(reply: String, speak: Boolean = true) {
        pendingPlaceDidYouMean = null
        _voiceMode.value = null
        _voiceCaptureState.value = VoiceCaptureState.Idle
        if (speak && spokenResponsesEnabled) {
            viewModelScope.launch { voiceOutputController.speak(VoiceSpeakRequest(reply)) }
        }
        conversationId?.let { id ->
            viewModelScope.launch { appendAssistantMessage(id, reply, shouldIndex = false, speak = false) }
        }
    }

    /** #2413: a cancel word ends the open place question with nothing acted on. True when it did. */
    private suspend fun endPlaceQuestionOnCancelWord(convId: String, text: String): Boolean {
        if (!isSlotCancelReply(text)) return false
        appendAssistantMessage(convId, SLOT_CANCELLED_REPLY, shouldIndex = false)
        return true
    }

    /** The line a slot reply says when it keeps the question open or ends it. */
    private fun slotReplyText(result: SlotFillResult): String = when (result) {
        is SlotFillResult.NeedsMore -> result.request.promptMessage
        is SlotFillResult.InvalidSlot -> result.request.promptMessage
        is SlotFillResult.Cancelled -> result.reply
        is SlotFillResult.Completed, is SlotFillResult.Abandoned -> error("no reply text for $result")
    }

    private fun startVoiceInput(mode: VoiceMode) {
        // A mic tap is a new capture: a heat notice still waiting for its chunk is dropped (#2579, M1).
        cancelThermalNotice()
        EpisodicSweepActivity.userActed()
        reaskEchoPrompt = null
        if (inferenceEngine.isGenerating.value || _isLoadingModel.value) return
        if (_voiceCaptureState.value != VoiceCaptureState.Idle) return
        // #1850: one hint use per user tap; retries and re-arms do not come through here.
        viewModelScope.launch {
            val uses = voiceInputPreferences.recordMicUseStarted()
            _micHintVisible.value = com.kernel.ai.core.voice.MicHintPolicy.shouldShowHint(uses)
        }
        chatCommandVoiceRetryCount = 0
        awaitingVoicePlaybackCompletion = false
        _voiceMode.value = mode
        val attemptId = beginChatVoiceAttempt()
        _voiceCaptureState.value = VoiceCaptureState.Preparing
        launchChatVoiceAttempt(attemptId, reason = "tap") {
            // Synthesis of the first chunk has no playback state yet; a mic tap must cancel it too.
            if (_voicePlaybackState.value != VoicePlaybackState.Idle || assistantSpeechJob?.isActive == true) {
                stopChatSpeech()
            }
            _error.value = null
            null
        }
    }

    /**
     * Re-arms voice listening after a spoken reply: a back-and-forth turn, or a one-shot slot question
     * that asked for its answer (#2083). Guards against starting if the mode was cleared in the interim.
     */
    private fun rearmVoiceInput() {
        if (_voiceMode.value == null) return
        if (_voiceCaptureState.value != VoiceCaptureState.Idle) return
        if (backgroundPaused) return
        // #2070: each back-and-forth turn gets its own silence retry.
        chatCommandVoiceRetryCount = 0
        val attemptId = beginChatVoiceAttempt()
        _voiceCaptureState.value = VoiceCaptureState.Preparing
        launchChatVoiceAttempt(attemptId, reason = "rearm") {
            _error.value = null
            null
        }
    }

    fun onMicrophonePermissionDenied(shouldShowRationale: Boolean = false, requestedAction: String? = null) {
        val outcome = denialClassifier.classify(
            Manifest.permission.RECORD_AUDIO,
            shouldShowRationale,
        )
        when (outcome) {
            DenialOutcome.RepairOnlyDenied -> {
                _pendingChatMicMode.value = when (requestedAction) {
                    "loop" -> VoiceMode.BackAndForth
                    else -> VoiceMode.OneShot
                }
                _microphoneState.value = MicrophoneState(isPermanentlyDenied = true)
                _error.value = null
            }
            DenialOutcome.RetryableDenied -> {
                _pendingChatMicMode.value = null
                _microphoneState.value = null
                _error.value = "Microphone permission is required for voice input."
            }
        }
    }


    fun onChatMicrophoneKeepTyping() {
        _microphoneState.value = null
        denialClassifier.clear(Manifest.permission.RECORD_AUDIO)
        _pendingChatMicMode.value = null
        _awaitingChatMicSettingsReturn.value = false
    }
    
    fun onChatMicrophoneOpenAppPermissions() {
        _awaitingChatMicSettingsReturn.value = true
        // Do NOT clear _pendingChatMicMode — it must survive the settings round-trip.
        // Do NOT clear _microphoneState — the dialog is dismissed by the screen,
        // and we'll need isPermanentlyDenied if resume shows still-denied.
    }
    
    fun dismissMicrophoneRepairDialog() {
        _microphoneState.value = null
        denialClassifier.clear(Manifest.permission.RECORD_AUDIO)
        _pendingChatMicMode.value = null
        _awaitingChatMicSettingsReturn.value = false
    }
    
    /**
     * Called by ChatScreen's lifecycle ON_RESUME after the user returns from mic settings.
     * If the permission was granted, restarts the original requested voice mode.
     * If still denied, re-shows the blocked repair dialog.
     */
    fun onChatMicRepairResumeCheck(hasPermission: Boolean) {
        if (!_awaitingChatMicSettingsReturn.value) return
        _awaitingChatMicSettingsReturn.value = false
        if (hasPermission) {
            val mode = _pendingChatMicMode.value
            _pendingChatMicMode.value = null
            _microphoneState.value = null
            denialClassifier.clear(Manifest.permission.RECORD_AUDIO)
            when (mode) {
                VoiceMode.BackAndForth -> startBackAndForthVoiceInput()
                else -> startVoiceInput()
            }
        } else {
            _microphoneState.value = MicrophoneState(isPermanentlyDenied = true)
            // Keep _pendingChatMicMode alive for another repair attempt.
        }
    }


    /** Requests ACCESS_COARSE_LOCATION through ChatScreen's runtime permission launcher. */
    fun onWeatherLocationRequestPermission() {
        _error.value = null
        viewModelScope.launch {
            _events.emit(UiEvent.RequestWeatherLocationPermission)
        }
    }

    /** Switches the pending local-weather request to the named-place fallback. */
    fun onWeatherLocationTypePlace() {
        val wasVoiceRequest = pendingWeatherLocationAction?.submitMode == SubmitMode.Voice
        awaitingWeatherLocationSettingsReturn = false
        pendingWeatherLocationAction = null
        _weatherLocationState.value = null
        denialClassifier.clear(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (wasVoiceRequest) {
            stopVoiceInput()
        } else {
            pendingVoiceReply = false
        }
        _error.value = "Type a place name in the chat input, like \"weather in Tokyo\"."
    }

    /** Dismisses the weather permission surface without executing the pending request. */
    fun dismissWeatherLocationDialog() {
        val wasVoiceRequest = pendingWeatherLocationAction?.submitMode == SubmitMode.Voice
        awaitingWeatherLocationSettingsReturn = false
        pendingWeatherLocationAction = null
        _weatherLocationState.value = null
        denialClassifier.clear(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (wasVoiceRequest) {
            stopVoiceInput()
        } else {
            pendingVoiceReply = false
        }
        _error.value = null
    }

    /** Re-runs the pending calendar request after the in-chat calendar permission prompt is granted. */
    fun onCalendarPermissionGranted() {
        val pending = pendingCalendarPermissionAction ?: return
        pendingCalendarPermissionAction = null
        // Only re-run for the conversation that asked; a switched or new conversation must not get the answer.
        if (pending.conversationId != conversationId) return
        pendingVoiceReply = pending.submitMode == SubmitMode.Voice
        viewModelScope.launch {
            val convId = conversationId ?: return@launch
            retryWeatherLocationAction(
                convId,
                PendingWeatherLocationAction(pending.query, pending.intentName, pending.params, pending.submitMode),
            )
        }
    }

    /** Drops the pending calendar request. Called on denial, App-info routing, and conversation switch. */
    fun onCalendarPermissionDenied() = clearPendingCalendarPermission()

    private fun clearPendingCalendarPermission() {
        pendingCalendarPermissionAction = null
    }

    /** Retries the original local-weather request after ACCESS_COARSE_LOCATION is granted. */
    fun onWeatherLocationPermissionGranted() {
        awaitingWeatherLocationSettingsReturn = false
        denialClassifier.clear(Manifest.permission.ACCESS_COARSE_LOCATION)
        val pending = pendingWeatherLocationAction ?: return
        pendingWeatherLocationAction = null
        _weatherLocationState.value = null
        pendingVoiceReply = pending.submitMode == SubmitMode.Voice
        viewModelScope.launch {
            val convId = conversationId ?: return@launch
            retryWeatherLocationAction(convId, pending)
        }
    }

    /** Keeps the contextual dialog on a retryable denial and promotes later denials to repair. */
    fun onWeatherLocationPermissionDenied(shouldShowRationale: Boolean = false) {
        val currentState = _weatherLocationState.value ?: return
        when (denialClassifier.classify(
            Manifest.permission.ACCESS_COARSE_LOCATION,
            shouldShowRationale,
        )) {
            DenialOutcome.RepairOnlyDenied ->
                _weatherLocationState.value = currentState.copy(isPermanentlyDenied = true)
            DenialOutcome.RetryableDenied ->
                _weatherLocationState.value = currentState
        }
    }

    /** Opens Android's app-permission settings for manual location repair. */
    fun onWeatherLocationOpenAppPermissions() {
        awaitingWeatherLocationSettingsReturn = true
        _weatherLocationState.value = null
        _error.value = null
        viewModelScope.launch {
            _events.emit(UiEvent.RepairWeatherLocationPermission)
        }
    }

    /**
     * Called from ChatScreen after returning from permission settings. A grant retries the
     * original request; a still-denied permission restores the blocked repair surface.
     */
    fun onChatWeatherLocationRepairResumeCheck(hasPermission: Boolean) {
        if (!awaitingWeatherLocationSettingsReturn) return
        awaitingWeatherLocationSettingsReturn = false
        if (hasPermission) {
            onWeatherLocationPermissionGranted()
        } else if (pendingWeatherLocationAction != null) {
            _weatherLocationState.value = WeatherLocationState(isPermanentlyDenied = true)
        }
    }


    private fun clearChatVoiceCapture(discard: Boolean) {
        chatVoiceAttemptId++
        chatVoiceStartJob?.cancel()
        chatVoiceStartJob = null
        chatVoiceNoticeJob?.cancel()
        chatVoiceNoticeJob = null
        val sessionId = chatVoiceSessionId
        chatVoiceSessionId = null
        chatVoiceAwaitingFinal = false
        if (sessionId != null) {
            if (discard) voiceInputController.cancelListening(sessionId)
            else voiceInputController.stopListening(sessionId)
        }
        _voiceCaptureState.value = VoiceCaptureState.Idle
    }

    fun stopVoiceInput() {
        clearChatVoiceCapture(discard = false)
        awaitingVoicePlaybackCompletion = false
        _voiceMode.value = null
        pendingVoiceReply = false
        voicePresynthesis.discard()
    }

    fun stopVoiceOutput() {
        _voiceMode.value = null
        stopVoicePlayback()
    }

    /**
     * Speaks [text] for the message identified by [messageId] using the per-message speaker
     * button (#785). Calling again with the same [messageId] toggles playback off. Starting a
     * new message automatically stops any in-progress speaker-button playback. The autoSpeak
     * preference does NOT gate this path — the button always works on explicit tap.
     */
    fun speakMessage(messageId: String, text: String) {
        if (_speakingMessageId.value == messageId) {
            // Same message → toggle off
            speakMessageJob?.cancel()
            speakMessageJob = null
            awaitingVoicePlaybackCompletion = false
            pendingVoiceReply = false
            stopChatSpeech()
            _speakingMessageId.value = null
            _isSpeakingResponse.value = false
            _voicePlaybackState.value = VoicePlaybackState.Idle
            return
        }
        cancelPendingChatRetryPrompt()
        // New message — stop any previous speaker-button playback and start fresh
        speakMessageJob?.cancel()
        // Prevent the SpeakingStopped handler from rearming the voice loop.
        awaitingVoicePlaybackCompletion = false
        pendingVoiceReply = false
        stopChatSpeech()
        _speakingMessageId.value = messageId
        val normalizedText = normalizeChatTextForSpeech(text)
        speakMessageJob = viewModelScope.launch {
            val maxSentences = voiceOutputPreferences.maxSpokenSentences.first()
            val textToSpeak = helpReplySpeech(text) ?: truncateForSpeech(normalizedText, maxSentences)
            val speakResult = try {
                // Use the streaming session path so sentence 1 starts playing while
                // sentence 2 is being synthesised — critical for long responses with
                // high-quality voices (e.g. LessacHigh) which synthesise slowly.
                speakInSentenceChunks(voiceOutputController, textToSpeak)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start per-message speech playback", e)
                VoiceOutputResult.Unavailable("Voice playback failed to start.")
            } finally {
                // speakingMessageId is cleared by SpeakingStopped event (when audio finishes)
                // or by stopSpeaking() (when cancelled). Do not clear here — the job ends as
                // soon as chunks are queued, long before audio playback completes.
            }
            if (speakResult is VoiceOutputResult.Unavailable && _speakingMessageId.value == messageId) {
                _speakingMessageId.value = null
                speakMessageJob = null
            }
        }
    }

    /**
     * Stops any in-progress per-message TTS playback triggered by the speaker button (#785).
     * Does not affect the voice loop or streaming response playback.
     */
    fun stopSpeaking() {
        speakMessageJob?.cancel()
        speakMessageJob = null
        stopChatSpeech(SpeechStopReason.USER)
    }

    private fun takeQuickActionHoldSeq(): Int {
        val seq = pendingQuickActionHoldSeq
        pendingQuickActionHoldSeq = InferenceGenerationService.NO_HANDOFF
        return seq
    }

    fun submitInitialQueryIfNeeded(
        initialQuery: String,
        speakResponse: Boolean = false,
        quickActionHoldSeq: Int = InferenceGenerationService.NO_HANDOFF,
    ) {
        val normalized = initialQuery.trim()
        if (normalized.isBlank()) {
            InferenceGenerationService.endVoiceHandoff(quickActionHoldSeq)
            return
        }
        // #2682 round 7 (H1): a nav entry's initial query runs once, on its first submit, for every route. A replay of the
        // same query (rotation, Settings and back, keyguard orientation) stops here, so it can never answer a later hold.
        if (savedStateHandle.get<String>(STATE_INITIAL_QUERY_USED) == normalized) {
            InferenceGenerationService.endVoiceHandoff(quickActionHoldSeq)
            return
        }
        savedStateHandle[STATE_INITIAL_QUERY_USED] = normalized
        val alreadyPresent = userMessagesSinceOpened().any { it.content.trim() == normalized }
        // #2673 (M1): a spoken answer to a live hold runs even when the chat already has the same words (an earlier "yes").
        if (alreadyPresent && !LockedActionGate.isHeldIn(conversationId)) {
            forceMinimalContextForNextMessage = false
            savedStateHandle["minimalContext"] = false
            Log.d("ChatViewModel", "Skipping duplicate initial query after restore: len=${normalized.length}")
            InferenceGenerationService.endVoiceHandoff(quickActionHoldSeq)
            return
        }
        // Cancel any in-flight generation — don't silently drop the new command
        if (inferenceEngine.isGenerating.value) {
            activeTurnCancellationRequest.set(true)
            inferenceEngine.cancelGeneration()
            Log.d("KernelAI", "ADB_INTENT_TRACE cancel_generation=true inputLen=${normalized.length}")
        }
        // Signal sendMessage to reset the LiteRT conversation before processing,
        // preventing stale KV-cache state from contaminating the new independent command (#1190)
        // #3389: words that go on in the chat are not independent: its history stays. What waited for a yes closed with its screen.
        needsConversationReset = !carryOn
        if (carryOn) {
            carriedYesNo = conversationId?.let { exchanges?.hasOpenYesNo(it) } == true
            forgetMemoryPending?.clear()
            // An old chat that is still on the screen: new words are not the answer to its question for a detail.
            conversationId?.let { if (exchanges?.isRecent(it) != true) slotFillerManager.dropPending(it) }
        }
        replaceInputText(normalized)
        pendingQuickActionHoldSeq = quickActionHoldSeq
        val voiceHandoff = speakResponse && !stoppedByHome
        // #2673: a locked action's question or answer comes from Actions without a spoken acknowledgement to wait for.
        val lockedHoldTurn = LockedActionGate.handoffWaitingFor(normalized) || LockedActionGate.isHeldIn(conversationId)
        handoffAckMayBePlaying = voiceHandoff && spokenResponsesEnabled && !lockedHoldTurn
        sendMessage(if (voiceHandoff) SubmitMode.Voice else SubmitMode.Text, spoken = speakResponse)
        // sendMessage releases the hold once it takes the turn's own; a query it did not accept releases it here.
        InferenceGenerationService.endVoiceHandoff(takeQuickActionHoldSeq())
    }

    fun renameConversation(newTitle: String) {
        val id = conversationId ?: return
        val trimmed = newTitle.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            titleIsPlaceholder = false  // signal before any suspension point
            conversationRepository.renameConversation(id, trimmed)
            _conversationTitle.value = trimmed
            titleIsPlaceholder = false  // user explicitly named this conversation
        }
    }

    private suspend fun syncMealPlanConversationTitleIfNeeded(conversationId: String) {
        if (titleGenerationStarted && !titleIsPlaceholder) return
        val snapshot = mealPlanSessionRepository.getActiveSession(conversationId) ?: return
        if (snapshot.planVersion <= 0 || snapshot.days.isEmpty()) return
        val canonicalTitle = snapshot.displayName
        if (_conversationTitle.value == canonicalTitle) {
            titleIsPlaceholder = false
            titleGenerationStarted = true
            return
        }
        if (_conversationTitle.value != null && !titleIsPlaceholder) return
        conversationRepository.renameConversation(conversationId, canonicalTitle)
        _conversationTitle.value = canonicalTitle
        titleIsPlaceholder = false
        titleGenerationStarted = true
        Log.d("KernelAI", "Synced meal-plan conversation title for $conversationId to $canonicalTitle")
    }

    fun sendMessage() {
        sendMessage(SubmitMode.Text)
    }

    /** #3126: the keyboard's Send key while an answer is generated. Only a call for help goes through; other text stays in the box. */
    fun sendCallForHelpWhileGenerating() {
        // The answer can end just before the tap: then this is an ordinary send.
        if (!inferenceEngine.isGenerating.value) return sendMessage()
        val text = _inputText.value.trim()
        callOrHelpReplyEndsTurn(text, SubmitMode.Text)
    }

    /** Send from the keyboard while the model loads again (#3264): only a call for help goes out, the draft stays for the rest. */
    fun sendCallForHelpWhileReloading() {
        // The load can end just before the tap: then this is an ordinary send.
        if (inferenceEngine.isReady.value) {
            sendMessage()
        } else {
            val text = _inputText.value.trim()
            callOrHelpReplyEndsTurn(text, SubmitMode.Text, modelReloading = true)
        }
    }

    /** A call for help first, then the help reply (#3198). Long text takes time to read, so it is read for that once. */
    private fun callOrHelpReplyEndsTurn(text: String, submitMode: SubmitMode, modelReloading: Boolean = false): Boolean {
        val openSlot = conversationId?.takeUnless { needsConversationReset }?.let(slotFillerManager::pendingRequestFor)?.missingSlot?.name
        val wantsHelpReply = HelpReply.isFor(text, answerTo = openSlot)
        return emergencyCallEndsTurn(text, submitMode, modelReloading = modelReloading, showHelpReply = wantsHelpReply) ||
            (wantsHelpReply && helpReplyEndsTurn(text, submitMode))
    }

    private fun helpReplyIsSpoken(): Boolean = helpReplySpoken && awaitingVoicePlaybackCompletion

    /**
     * #3198: a message about suicide or self-harm gets the fixed [HelpReply] at once, before every route but a call for help and without
     * the model, so also in the intro chat and while the model loads, answers or is missing. Nothing in the message runs or is indexed.
     * The microphone stays closed. The next message goes to the model as always, with this exchange in its history.
     */
    private fun helpReplyEndsTurn(text: String, submitMode: SubmitMode): Boolean {
        val convId = conversationId ?: return false
        stopVoicePlayback(leaveHandoffAck = true)
        suppressVoiceOutputForCurrentResponse = false
        _voiceMode.value = null
        replaceInputText("")
        dropQuestionsForEmergencyCall(convId)
        pendingPlaceDidYouMean = null
        if (LockedActionGate.isHeldIn(convId)) LockedActionGate.cancelPending()
        // A command handed over from Actions starts afresh. That reset is done by the replay, which must hold this exchange.
        needsConversationReset = false
        requestHistoryReplay("helpReply")
        val reply = HelpReply.text()
        val userId = UUID.randomUUID().toString()
        val firstMessage = _messages.value.isEmpty()
        _messages.update { it + ChatMessage(id = userId, role = ChatMessage.Role.USER, content = text) }
        // The service stays up until the reply is spoken, also when the screen goes off.
        val holdSeq = InferenceGenerationService.holdForAcceptedReply()
        viewModelScope.launch {
            try {
                // On screen and spoken first: saving must not delay it.
                val replyId = UUID.randomUUID().toString()
                _messages.update { it + ChatMessage(id = replyId, role = ChatMessage.Role.ASSISTANT, content = reply) }
                pendingVoiceReply = submitMode == SubmitMode.Voice
                // On a hot phone a reply is cut after its first sentence (#2651). The numbers come after it, so this one is spoken in full.
                if (thermalGovernor.tier.value == ThermalTier.CRITICAL) heatSpeechHandled = true
                speakAssistantReplyIfNeeded(reply, spokenOverride = helpReplySpeech(reply))
                helpReplySpoken = awaitingVoicePlaybackCompletion
                conversationRepository.addMessage(convId, "user", text, messageId = userId)
                storeReply(convId, reply, messageId = replyId)
                leaveOutOfIndex(userId)
                leaveOutOfIndex(replyId)
                if (firstMessage && _conversationTitle.value == null && !titleGenerationStarted) {
                    val placeholder = text.replace('\n', ' ').take(40) + "…"
                    conversationRepository.renameConversation(convId, placeholder)
                    _conversationTitle.value = placeholder
                    titleIsPlaceholder = true
                }
            } finally {
                if (awaitingVoicePlaybackCompletion) holdReplySpeech(holdSeq) else InferenceGenerationService.endVoiceHandoff(holdSeq)
            }
        }
        return true
    }

    /**
     * #3126: a call for help never waits for the profile, the model or a reset. In the intro chat, while the model loads or answers,
     * and for a command that comes with a reset, this opens the phone app through the make_call path and returns true. Every other
     * turn returns false and routes as before. A running answer goes on (without speech). The intro question stays open, and a due
     * reset is left for the next message. [cutCall] is a call in words that may be cut off (#3127): it always runs here, as it is.
     */
    private fun emergencyCallEndsTurn(
        text: String,
        submitMode: SubmitMode,
        cutCall: QuickIntentRouter.MatchedIntent? = null,
        modelReloading: Boolean = false,
        showHelpReply: Boolean = false,
    ): Boolean {
        val busy = modelReloading || inferenceEngine.isGenerating.value || _isLoadingModel.value || _isPreparingResponse.value
        // #3198: beside the call, a message about suicide or self-harm still shows the fixed reply, so it comes here too.
        // A call to a helpline does the same. It is run as if it were said alone, with the question of a locked phone (#2673).
        val helpline = if (showHelpReply && cutCall == null) HelpReply.helplineCall(text) else null
        if (cutCall == null && !busy && !pendingIntro && !needsConversationReset && !showHelpReply) return false
        val convId = conversationId ?: return false
        // A due reset drops the open question before routing, so the words are not an answer to it.
        val openSlot = if (needsConversationReset) null else slotFillerManager.pendingRequestFor(convId)?.missingSlot?.name
        val isEmergency = cutCall != null || quickIntentRouter.isEmergencyCall(text, answerTo = openSlot)
        if (!isEmergency && helpline == null) return false
        val routed = quickIntentRouter.route(if (isEmergency) text else helpline ?: text)
        val call = cutCall
            ?: ((routed as? QuickIntentRouter.RouteResult.Clauses)?.emergencyCall ?: routed as? QuickIntentRouter.RouteResult.RegexMatch)?.intent
            ?.takeIf { isEmergency || it.intentName == "make_call" }
            ?: return false
        // #3064: what the reply adds about the other parts of the words, which do not run.
        val note = (routed as? QuickIntentRouter.RouteResult.Clauses)?.emergencyNote.takeUnless { showHelpReply }
        fun noted(reply: String) = listOfNotNull(reply, note).joinToString(" ")

        stopVoicePlayback(leaveHandoffAck = true)
        suppressVoiceOutputForCurrentResponse = false
        if (busy || cutCall != null) _voiceMode.value = null
        // A cut call was never in the text box, so a draft there stays.
        if (cutCall == null) replaceInputText("") else _voiceCaptureState.value = VoiceCaptureState.Idle
        // As in a normal turn, a call for help ends an open question and a held action, so a later "yes" runs nothing old.
        dropQuestionsForEmergencyCall(convId)
        pendingPlaceDidYouMean = null
        if (LockedActionGate.isHeldIn(convId)) LockedActionGate.cancelPending()
        val firstMessage = _messages.value.isEmpty()
        _messages.update { it + ChatMessage(id = UUID.randomUUID().toString(), role = ChatMessage.Role.USER, content = text) }
        if (showHelpReply) requestHistoryReplay("helpReply")
        if (!isEmergency && !busy) LockedActionGate.beginTurn(convId)
        viewModelScope.launch {
            val skill = skillRegistry.get(call.intentName)
            val params = if (skill != null) call.params else mapOf("intent_name" to call.intentName) + call.params
            val result = (skill ?: skillRegistry.get("run_intent"))?.let { SkillOutcomeEvents.execute(it, params, IntentRoute.QUICK_REGEX) }
            val userMessageId = conversationRepository.addMessage(convId, "user", text)
            if (showHelpReply) leaveOutOfIndex(userMessageId)
            if (firstMessage && _conversationTitle.value == null && !titleGenerationStarted) {
                val placeholder = text.trim().replace('\n', ' ').take(40) + "…"
                conversationRepository.renameConversation(convId, placeholder)
                _conversationTitle.value = placeholder
                titleIsPlaceholder = true
            }
            // Set only when the reply is there: a running answer that ends before this must not take the voice flag.
            val voice = submitMode == SubmitMode.Voice
            when (result) {
                is SkillResult.DirectReply -> {
                    appendAssistantMessageWithToolCall(convId, noted(result.content), call.intentName, params.toString(), isSuccess = true, speak = false)
                    pendingVoiceReply = voice
                    speakAssistantReplyIfNeeded(noted(result.content), spokenSummaryFrom(result)?.let(::noted))
                }
                is SkillResult.CapabilityRequired -> {
                    pendingVoiceReply = voice
                    val noCall = showHelpReply && result.capabilityKey == CapabilityKey.HandsFreeCalling
                    presentCapabilityRequired(convId, text, call.intentName, call.params, submitMode, result, speak = !noCall)
                    if (noCall) {
                        // No call starts without the permission, so the help reply is spoken too, and in full on a hot phone (#2651).
                        if (thermalGovernor.tier.value == ThermalTier.CRITICAL) heatSpeechHandled = true
                        val spoken = "${result.capabilityKey.requiredReply()} ${helpReplySpeech(HelpReply.text())}"
                        speakAssistantReplyIfNeeded(spoken, spokenOverride = spoken)
                    }
                }
                else -> {
                    val reply = (result as? SkillResult.Success)?.content ?: (result as? SkillResult.Failure)?.error ?: "I couldn't complete that request."
                    appendAssistantMessage(convId, noted(reply), shouldIndex = false, speak = false)
                    pendingVoiceReply = voice
                    speakAssistantReplyIfNeeded(noted(reply), result?.let(::spokenSummaryFrom)?.let(::noted))
                }
            }
            // Shown, not spoken, when the call was made: the phone app is open and the call's own reply is heard.
            if (showHelpReply) appendAssistantMessage(convId, HelpReply.text(), shouldIndex = false, speak = false)
        }
        return true
    }

    fun logFirstVisibleResponseFeedback() {
        if (!BuildConfig.DEBUG || firstVisibleFeedbackLogged || !_isPreparingResponse.value) return
        firstVisibleFeedbackLogged = true
        val elapsedMs = (System.nanoTime() - activeTurnAcceptedAtNanos) / 1_000_000
        Log.d(TAG, "TTFT_STAGE commandId=$activeTurnCommandId stage=first_feedback_visible t_ms=$elapsedMs")
    }
    fun logFirstVisibleThinkingText() {
        if (!BuildConfig.DEBUG || firstThinkingTextVisibleLogged) return
        firstThinkingTextVisibleLogged = true
        val elapsedMs = (System.nanoTime() - activeTurnAcceptedAtNanos) / 1_000_000
        Log.d(TAG, "TTFT_STAGE commandId=$activeTurnCommandId stage=first_thinking_text_visible t_ms=$elapsedMs")
    }

    fun logFirstVisibleAnswerToken() {
        if (!BuildConfig.DEBUG || firstAnswerTokenVisibleLogged) return
        firstAnswerTokenVisibleLogged = true
        val elapsedMs = (System.nanoTime() - activeTurnAcceptedAtNanos) / 1_000_000
        Log.d(TAG, "TTFT_STAGE commandId=$activeTurnCommandId stage=first_answer_token_visible t_ms=$elapsedMs")
    }

    private fun cancelPendingChatRetryPrompt() {
        reaskEchoPrompt = null
        if (!chatRetryPromptPending) return
        clearChatVoiceCapture(discard = true)
        _voiceMode.value = null
    }

    /**
     * [normaliseVoiceForRouting] is set only for a fresh microphone transcript (#2762). Routing then uses the same
     * normalisation as Quick Actions, with the payload rule in [VoiceCommandNormalizer.routeVoiceTranscript]. Typed
     * input, and voice hand-offs whose text Quick Actions already normalised, route as before.
     * [spoken] is also true for a spoken request whose reply is no longer spoken because the user pressed Home (#3299).
     */
    private fun sendMessage(
        submitMode: SubmitMode,
        normaliseVoiceForRouting: Boolean = false,
        spoken: Boolean = submitMode == SubmitMode.Voice,
    ) {
        // A new turn drops a heat notice still waiting for its chunk (#2579, M1). A refused turn adds its own below.
        cancelThermalNotice()
        // #3347: the last turn's timer correction ends with that turn, before any reply of this one can use it.
        kernelAIToolSet.clearTimerCorrection()
        // A typed send or voice submit cancels a running episodic sweep at once (#2499).
        EpisodicSweepActivity.userActed()
        if (submitMode == SubmitMode.Text) cancelPendingChatRetryPrompt()
        val submittedText = _inputText.value.trim()
        val loadSkillAbortProbe = BuildConfig.DEBUG &&
            submittedText == LOAD_SKILL_ABORT_REPLAY_PROBE_COMMAND
        val loadSkillNativeContinuationProbe = BuildConfig.DEBUG &&
            submittedText == LOAD_SKILL_NATIVE_CONTINUATION_PROBE_COMMAND
        val safeRunIntentTest = BuildConfig.DEBUG &&
            (submittedText.startsWith(SAFE_RUN_INTENT_TEST_PREFIX) ||
                loadSkillAbortProbe ||
                loadSkillNativeContinuationProbe)
        val text = when {
            loadSkillAbortProbe -> LOAD_SKILL_ABORT_REPLAY_PROBE_USER_TEXT
            loadSkillNativeContinuationProbe -> LOAD_SKILL_NATIVE_CONTINUATION_PROBE_USER_TEXT
            safeRunIntentTest -> submittedText.removePrefix(SAFE_RUN_INTENT_TEST_PREFIX).trim()
            else -> submittedText
        }
        if (text.isBlank()) {
            if (submitMode == SubmitMode.Voice) {
                _voiceMode.value = null
                pendingVoiceReply = false
                _voiceCaptureState.value = VoiceCaptureState.Idle
            }
            return
        }

        if (!safeRunIntentTest && callOrHelpReplyEndsTurn(text, submitMode)) return

        // Voice mode: if generating or loading, reset voice state and return (preserves original behaviour)
        // #2673 (M2): a yes or no to a live hold needs no engine, so it is answered while the engine is busy.
        val holdAnswer = conversationId?.let { LockedActionGate.isHeldIn(it) } == true &&
            (LockedActionPolicy.isYes(text) || LockedActionPolicy.isNo(text))
        if (submitMode == SubmitMode.Voice && !holdAnswer && (inferenceEngine.isGenerating.value || _isLoadingModel.value)) {
            _voiceMode.value = null
            pendingVoiceReply = false
            return
        }
        stopVoicePlayback(leaveHandoffAck = true)
        suppressVoiceOutputForCurrentResponse = false
        replaceInputText("")
        val convId = conversationId ?: return
        // #2530: the intro chat's reply goes to the profile. It returns before any generation or routing.
        if (pendingIntro) {
            handleIntroReply(convId, text, submitMode)
            return
        }
        val isLoadSkillAbortProbeFollowUp = BuildConfig.DEBUG &&
            pendingLoadSkillAbortProbeFollowUpConversationId == convId &&
            submittedText == LOAD_SKILL_ABORT_REPLAY_PROBE_FOLLOW_UP
        if (pendingLoadSkillAbortProbeFollowUpConversationId != null) {
            pendingLoadSkillAbortProbeFollowUpConversationId = null
        }
        val turnCancellationRequest = AtomicBoolean(false)
        activeTurnCancellationRequest = turnCancellationRequest

        if (safeRunIntentTest || isLoadSkillAbortProbeFollowUp) {
            suppressCloseDistillationForSafeProbe = true
        }
        pendingVoiceReply = submitMode == SubmitMode.Voice
        spokenTurn = spoken
        modelTurnCalendarRequest = null
        pendingStopSpeech = ""
        pendingLeadSpeech = ""

        // Synchronous flag set — collapses the TOCTOU window before coroutine dispatch
        if (!inferenceEngine.isReady.value) {
            _isLoadingModel.value = true
        }

        val commandId = "${UUID.randomUUID().toString().take(8)}-${commandIdSequence.incrementAndGet()}"
        Log.d("KernelAI", "ADB_INTENT_TRACE commandId=$commandId input=${if (DebugVerboseLog.active()) text.take(120) else "redacted"} submitMode=$submitMode")
        // #1618: per-stage turn timing; ms since the message was accepted. Logcat only.
        val turnAcceptedAtNanos = System.nanoTime()
        activeTurnAcceptedAtNanos = turnAcceptedAtNanos
        firstVisibleFeedbackLogged = false
        firstThinkingTextVisibleLogged = false
        firstAnswerTokenVisibleLogged = false
        activeTurnCommandId = commandId
        // #2522: a Kokoro re-warm beside generation, never ahead of it. Silent: it emits no memory notice.
        viewModelScope.launch(Dispatchers.IO) { kokoroBackgroundWarmUp.warmForTurn() }
        fun logTurnStage(stage: String) {
            val elapsedMs = (System.nanoTime() - turnAcceptedAtNanos) / 1_000_000
            Log.d("KernelAI", "TTFT_STAGE commandId=$commandId stage=$stage t_ms=$elapsedMs")
        }
        logTurnStage("accepted")
        // Holds the service from the accepted request, typed or spoken, until this turn ends (#2000, #2293).
        val handoffSeq = InferenceGenerationService.holdForAcceptedReply()
        JandalEvents.record("chat", "turn_accepted", "held" to InferenceGenerationService.isVoiceHandoffLive(handoffSeq))
        activeTurnHandoffSeq = handoffSeq
        // The quick action's hold ends only now, after this turn holds the service (#2000).
        InferenceGenerationService.endVoiceHandoff(takeQuickActionHoldSeq())
        // The turn's user message id while it is in flight; cleared when the turn ends (#2389).
        var turnInFlightUserMsgId = ""
        // This turn's framed gate (ADR 0023 PR 2a). Captured by the launch, so the field it mirrors can be reset by a later send.
        var turnGate: FramedTurnGate? = null
        // #3053: a router hand-off that already asked for a calendar event. Local to this send, so it ends with the turn.
        var turnCalendarConfirmed = false
        // What the model is asked: the hand-off of a joined turn, not the parts that already ran (#2956).
        var modelText = text
        val removalsBefore = RemovalRuns.count()
        var changeTakenBack = false

        viewModelScope.launch {
            logTurnStage("coroutine_started")
            // Hoisted so the streaming section (outside the try/finally) can read them.
            var assistantMsgId = ""
            var accumulatedContent = StringBuilder()
            var accumulatedThinking = StringBuilder()
            var terminalToolStartOffset = -1  // accumulatedContent length when the terminal tool first ran this attempt
            var prompt = ""
            var effectiveRagTokenCost = 0
            var systemPromptForPrefill = ""
            var shouldMeasureToolDeclarations = false
            // Set by the Tier 2 intercept when a skill executes successfully; injected into
            // the E4B prompt so it can generate a natural conversational wrapper.
            var systemContext: String? = null
            // #2437: the fetched Wikipedia result, shown only if Gemma fails to load.
            var wikipediaFallbackText: String? = null
            var isToolQueryForTurn = false
            // #2673: a HIGH action held on a locked phone runs only on a spoken yes in this conversation. Anything
            // else cancels it. Answered before the independent-command reset below, so a failed reset cannot drop it (review 5).
            // #2673: a handed-over or held locked action is asked or answered before the reset, routing or generation.
            // Kept to one call here: sendMessage's coroutine is at the JVM method-size limit.
            // #2682 round 7 (M-b): a hold answer is taken before beginTurn, so it never resets an in-flight turn's gate state.
            startCallClaims(text)
            if (lockedHoldEndsTurn(convId, text, submitMode, handoffSeq)) return@launch
            LockedActionGate.beginTurn(convId)
            startTurnLines()
            dropHeldClockUnlessConfirmed(convId, text)
            // Tracks whether this turn had a conversation reset (independent command).
            // Used by the history replay section to exclude previous independent-command
            // messages from the system prompt, preventing stale tool-bias carryover (#1190).
            var wasConversationReset = false
            // Set by an independent-command reset: the live window then starts at this turn's message (#2875, B3).
            var liveWindowRestartsAtTurn = false
            // Reset LiteRT conversation for independent commands (ADB test, widget, side-key)
            // to prevent stale KV-cache carryover between invocations (#1190).
            // Also clear all ViewModel-level mutable state that could leak:
            // - pendingConfirmationIntent (#621 classifier confirmation)
            // - needsHistoryReplay (pending history replay from the prior turn)
            // - estimatedTokensUsed / turnsSinceReset (token tracking from prior command)
            if (needsConversationReset || safeRunIntentTest) {
                needsConversationReset = false
                wasConversationReset = true
                if (!safeRunIntentTest) {
                    forceMinimalContextForNextMessage = false
                    savedStateHandle["minimalContext"] = false
                    slotFillerManager.cancel()
                    pendingConfirmationIntent = null
                    forgetMemoryPending?.clear()
                }
                // A safe-run intent test replays history, and that rebuild is its reset (#1920).
                if (safeRunIntentTest) {
                    requestHistoryReplay("safeRunIntentTest")
                } else {
                    historyReplayReason = null
                }
                // The reset leaves the native conversation without history, so this turn's message starts the live window (B3).
                liveWindowRestartsAtTurn = true
                clearContextEstimates()
                turnsSinceReset = 0
                // A replay this turn rebuilds the conversation, so it is the reset. Otherwise a fresh
                // chat's deferred FULL prompt install is the reset: one rebuild either way (#1920).
                if (inferenceEngine.isReady.value && !needsHistoryReplay) {
                    val resetSucceeded = if (deferPromptInstallToFirstTurn) {
                        deferPromptInstallToFirstTurn = false
                        Log.i("KernelAI", "CONV_REBUILD_TRIGGER reason=independentCommandPromptInstall")
                        resetInferenceForFreshConversation()
                    } else {
                        Log.i("KernelAI", "CONV_REBUILD_TRIGGER reason=independentCommandReset")
                        resetInferenceConversation("resetConversationBeforeIndependentCommand")
                    }
                    if (!resetSucceeded) return@launch
                    Log.d("KernelAI", "ADB_INTENT_TRACE commandId=$commandId conversation_reset=true")
                }
            }
            // #2673: locked with the setting off, personal context (memory, RAG, profile, stored values) stays out.
            val personalAllowed = LockedActionGate.personalReadsAllowed()
            // A locked turn with the setting off must not reuse a prompt that carries the profile or history.
            if (personalAllowed != enginePromptPersonal) requestHistoryReplay("lockedContextGate")
            var isDeviceActionExchange = false
            // Actions-tab fallthroughs and safe debug probes temporarily use a MINIMAL prompt;
            // mark the next turn for replay so normal chat restores the full prompt safely.
            var afterTurnReplayReason: String? = if (safeRunIntentTest) "safeRunIntent" else null
            // Suppressed system-only tool leaks also require a replay so the next turn does not
            // inherit hidden retry/correction state that was never persisted to Room.
            // Hoisted so the Complete handler can index the user message after knowing whether
            // any device-action tools were called during LLM inference.
            var savedUserMsgId = ""
            // The user messages a memory the model saves in this turn may come from: this one and the one before it (#1828).
            var memorySourceIds = emptyList<String>()

            // Overflow-recovery rebuild, assigned inside the pre-inference block that owns the history locals (#2409).
            // Returns whether the blank-response retry fits beside the rebuilt conversation (#2404). Other rebuilds return true.
            var rebuildForOverflowRecovery: (suspend (Int) -> Boolean)? = null
            // Set when the failure is a context overflow: only then does the retry halve the replayed history (#1703, N7).
            var overflowRecoveryTrimsHistory = false
            var isLeakRetry = false // #3404: the next rebuild is for the retry after a leaked call.
            // Honest-failure persistence, shared by the pre-send window check and the generation paths (#2410).
            var gatedPromptTokens = 0
            var loadSkillAbortProbeFailurePersisted = false
            // #3135: a fact this turn did save is reported, so that the reply agrees with what is stored.
            suspend fun persistHonestActionFailure(thinking: String?, message: String = askedSaveReport ?: HONEST_ACTION_FAILURE, isModelText: Boolean = false) {
                // #2673: a held or refused turn ends with the gate's text, not the generic failure (see deliverLockGateHoldIfPending).
                if (deliverLockGateHoldIfPending(convId, assistantMsgId)) return
                keepFailedTurnIndexable(convId, text)
                val reply = finalReplyText(message, isModelText)
                _messages.update { msgs ->
                    msgs.map {
                        if (it.id == assistantMsgId) {
                            it.copy(content = reply, isStreaming = false)
                        } else it
                    }
                }
                if (!safeRunIntentTest || loadSkillAbortProbe) {
                    storeReply(convId, reply, thinking, messageId = assistantMsgId)
                    if (isModelText) markReplyIfForgotDuringTurn(assistantMsgId)
                    if (!isModelText || replyRepeatsMemorySearch()) leaveOutOfIndex(assistantMsgId)
                    if (loadSkillAbortProbe) {
                        loadSkillAbortProbeFailurePersisted = true
                    }
                }
                finalizeVoicePlaybackForResponse(reply.replaceFirst("✓ ", ""))
                activeStreamingMsgId = null
                activeStreamingPersistenceDisabled = false
                activeStreamingContent = StringBuilder()
            }
            try {
            _isPreparingResponse.value = true
            val userMsgId = UUID.randomUUID().toString()
            if (liveWindowRestartsAtTurn) startLiveWindow(userMsgId)
            // #2939: the forget matcher leaves this request out by id, and the forget marks apply to it.
            forgetMemoryPending?.requestMessageId = userMsgId
            // Marks made by another chat screen reach this chat's messages before its history is built (#2939).
            // Only while a forget is in flight: an ordinary send must not read the chat's messages again.
            if (forgetMarksChangedSinceSync()) {
                val before = _messages.value.associate { it.id to it.forgetState }
                syncForgetStateInChat()
                // The native conversation still holds a message that was forgotten from another screen (#3050), or lacks one that
                // an undo there brought back (#2960).
                if (_messages.value.size != before.size || _messages.value.any { it.id in before && (it.forgetState == null) != (before[it.id] == null) }) requestHistoryReplay("forgotten")
            }
            forgetCountAtTurnStart = conversationRepository.forgetCount()
            activeReplyIsMemorySearchAnswer = false
            ranCall = null
            val userMessage = ChatMessage(
                id = userMsgId,
                role = ChatMessage.Role.USER,
                content = text,
            )
            _messages.update { it + userMessage }
            // The user message and its in-flight marker are saved together: if the process dies before the turn ends,
            // the restored chat says so (#2389). The turn is tracked before the save, so a cancel during the save
            // still ends it.
            val marksTurn = !(safeRunIntentTest && !loadSkillAbortProbe)
            if (marksTurn) {
                turnInFlightUserMsgId = userMsgId
                liveTurns[userMsgId] = LiveTurn(convId, turnCancellationRequest)
                conversationRepository.addUserMessageMarkingPending(convId, userMsgId, text, ProcessToken.value)
                savedUserMsgId = userMsgId
                memorySourceIds = _messages.value.filter { it.role == ChatMessage.Role.USER }.takeLast(2).map { it.id }
            }
            // User indexing is deferred to the LLM Complete handler — skipped for non-indexable
            // device tools and safe debug probes.

            // After the very first user message, immediately set a placeholder title from the
            // first ~40 characters of the message so the conversation list never shows a blank
            // title. The smart-title generation (after the 2nd exchange) will overwrite this.
            if (!safeRunIntentTest && _messages.value.size == 1 && _conversationTitle.value == null && !titleGenerationStarted) {
                val placeholder = text.trim().replace('\n', ' ').take(40) + "…"
                conversationRepository.renameConversation(convId, placeholder)
                _conversationTitle.value = placeholder
                titleIsPlaceholder = true
                Log.d("KernelAI", "Set placeholder title for $convId: len=${placeholder.length}")
            }

            // MiniLM classifier loads async (up to 90s for phrase vectors). On cold boot,
            // the first message(s) will get FallThrough with null bestGuess — the orchestrator
            // gracefully handles this (returns NotActionable → E4B fallback). Classifier picks
            // up subsequent messages once phrase vectors finish building.

            // #2079: a reply to a pending "Did you mean" question routes as the suggested place (yes) or
            // the heard text (no). Any other reply drops the question and routes as typed.
            // #2093/#2233: a geocoder-miss offer is taken when the turn that ran the weather skill ends (below).
            // An offer still waiting here is from an earlier turn and is stale: discard it so a later reply cannot act on it.
            placeQuestionOffers?.take()
            val placeQuestion = pendingPlaceDidYouMean
            val placeAnswer = placeQuestion?.let { PlaceDidYouMeanReply.interpret(text) }
            pendingPlaceDidYouMean = null
            // #2413: a cancel word ends a place question with nothing acted on, as it does a slot question. A yes or no
            // ("no thanks") is still an answer to it (H1).
            if (placeAnswer == PlaceDidYouMeanAnswer.Other && endPlaceQuestionOnCancelWord(convId, text)) return@launch
            val routedText = takeLaterAction(text) ?: placeQuestion?.let { question ->
                when (placeAnswer) {
                    PlaceDidYouMeanAnswer.Yes -> question.suggestedText
                    PlaceDidYouMeanAnswer.No -> question.originalText
                    else -> text
                }
            } ?: text
            // Yes/No already answered the question: do not ask about the same place again this turn.
            val placeCheckSkipped = placeAnswer == PlaceDidYouMeanAnswer.Yes || placeAnswer == PlaceDidYouMeanAnswer.No
            // #2093: "no" to a geocoder-miss offer ends it. Re-routing the heard place would miss again and ask again.
            if (placeQuestion?.lookupMiss == true && placeAnswer == PlaceDidYouMeanAnswer.No) {
                appendAssistantMessage(convId, PLACE_MISS_ENDED_REPLY, shouldIndex = false)
                return@launch
            }
            // Keep the exact DEBUG recovery follow-up on ordinary model generation, not QIR actions.
            // A joined request (Clauses) runs below through the clause runner. The meal planner reads it as a route, so an
            // active plan takes a joined input the same as a single one (owner, 18 Dec 2026, PR #2725 review).
            if (!safeRunIntentTest && handleMessageDelete(convId, text, userMsgId)) return@launch
            val undoRoute = undoOfLastReply(text) ?: changeOfLastAlarm(text)
            val routerRoute = when {
                safeRunIntentTest || isLoadSkillAbortProbeFollowUp -> null
                undoRoute != null -> undoRoute
                normaliseVoiceForRouting -> VoiceCommandNormalizer.routeVoiceTranscript(quickIntentRouter, routedText)
                else -> quickIntentRouter.route(routedText)
            }.let { forgetSavedThing(routedText, it) }
            val joinedRoute = routerRoute as? QuickIntentRouter.RouteResult.Clauses
            val mealPlannerRoute = routerRoute ?: QuickIntentRouter.RouteResult.FallThrough(input = text)
            logTurnStage("route_done")
            // #3031: an emergency call is never an answer. It ends the open question here and is not given to the meal planner.
            val emergencyCall = routerRoute != null && quickIntentRouter.isEmergencyCall(
                routedText,
                answerTo = slotFillerManager.pendingRequestFor(convId)?.missingSlot?.name,
            )
            if (emergencyCall) dropQuestionsForEmergencyCall(convId)
            // Review r1 M1 / H3: a command the router recognises ends an open did-you-mean contact question, so the
            // command runs and a later yes cannot dial the bound contact. Only one "Did you mean" question is open.
            if (!safeRunIntentTest && ContactChoiceResolver.isCommandRoute(routerRoute) &&
                slotFillerManager.pendingRequestFor(convId)?.missingSlot?.name == CONTACT_CHOICE_SLOT
            ) {
                slotFillerManager.dropPendingFor(convId)
            }
            val explicitMealPlannerStart = when (mealPlannerRoute) {
                is QuickIntentRouter.RouteResult.RegexMatch ->
                    mealPlannerRoute.intent.intentName == "start_meal_planner"
                is QuickIntentRouter.RouteResult.ClassifierMatch ->
                    mealPlannerRoute.intent.intentName == "start_meal_planner" && !mealPlannerRoute.needsConfirmation
                else -> false
            }
            val hasActiveMealPlanSession = !safeRunIntentTest &&
                !isLoadSkillAbortProbeFollowUp &&
                mealPlanSessionRepository.hasActiveSessionForConversation(convId)
            // ADR 0023 PR 2a: a framed turn never starts or continues the planner, which writes meal-plan state.
            // A command for later (#2703) goes to an active planner, as every message does.
            val framedRoute = (mealPlannerRoute as? QuickIntentRouter.RouteResult.FallThrough)?.takeIf { it.later == null }?.frame != null
            if (!safeRunIntentTest &&
                !isLoadSkillAbortProbeFollowUp &&
                !framedRoute &&
                !emergencyCall &&
                (hasActiveMealPlanSession || explicitMealPlannerStart)
            ) {
                // #2876: the planner turn returns before the non-affirmation clear below, so an offer left from an
                // earlier turn would survive the session and run on a later yes. Clear it here, with the forget hold.
                pendingConfirmationIntent = null
                forgetMemoryPending?.clear()
                // #2324: the planner is a model turn, so CRITICAL heat refuses it even when the model is loaded.
                if (refuseModelTurnForHeat(convId)) return@launch
                if (!inferenceEngine.isReady.value) {
                    initGemma4()
                    if (!inferenceEngine.isReady.value) {
                        appendAssistantMessage(convId, "Still loading the AI model, please try again in a moment.", shouldIndex = false)
                        return@launch
                    }
                }
                requestHistoryReplay("mealPlanner")
                // Null when a Stop ended the planner step; the turn is already closed out (#2504).
                val plannerReply = runMealPlannerTurn(convId, text, explicitMealPlannerStart) ?: return@launch
                if (plannerReply.content.isNotBlank()) {
                    appendAssistantMessage(convId, plannerReply.content, shouldIndex = false)
                }
                refreshMealPlannerActivity(convId)
                syncMealPlanConversationTitleIfNeeded(convId)
                return@launch
            }


            // Tier 2: QuickIntentRouter — fast device action intercept (<30 ms, no model load).
            // On a match: execute the skill immediately, then inject [System: ...] context so
            // E4B generates a natural conversational wrapper around the action result.
            // On failure or UnknownSkill: fall through to E4B unchanged.

            // #2079 (experimental, off by default): a navigation or weather place that is a near miss of an
            // NZ place name is confirmed first. Only a yes acts on the suggested place.
            // Review r1 H3: while a slot question is open, its reply is the answer, so no place question is opened here.
            if (!safeRunIntentTest && !placeCheckSkipped && !slotFillerManager.hasPendingFor(convId)) {
                val question = placeDidYouMeanQuestionFor(mealPlannerRoute, routedText)
                if (question != null) {
                    pendingPlaceDidYouMean = question
                    // #2876: this turn returns before the non-affirmation clear below, so a classifier
                    // offer left from an earlier turn would survive into the yes that answers this question.
                    // Only one question is open.
                    pendingConfirmationIntent = null
                    forgetMemoryPending?.clear()
                    appendAssistantMessage(convId, question.prompt, shouldIndex = false)
                    return@launch
                }
            }

            // Slot-fill shortcut: if the previous QIR match was paused awaiting a required
            // param for this conversation, route the user's reply here before touching QIR or the LLM.
            suspend fun handleSlotFillReply(fillResult: SlotFillResult): Boolean {
                when (fillResult) {
                    is SlotFillResult.Completed -> {
                        // P0 gate: recovered slot-fill for medium/high risk intents requires confirmation
                        val recoveredRisk = if (slotFillerManager.isRecovery(convId)) {
                            intentContractRegistry.riskLevel(fillResult.intentName)
                        } else null
                        if (recoveredRisk != null && recoveredRisk != com.kernel.ai.core.skills.intent.IntentRiskLevel.LOW) {
                            pendingConfirmationIntent = QuickIntentRouter.MatchedIntent(
                                intentName = fillResult.intentName,
                                params = fillResult.params,
                                source = "recovery",
                            )
                            slotFillerManager.clearRecovery(convId)
                            val message = "All set. Shall I go ahead?"
                            appendAssistantMessage(convId, message, shouldIndex = false)
                            return true
                        }
                        // Low-risk or non-recovery → clear recovery tracking and execute directly
                        slotFillerManager.clearRecovery(convId)
                        val isRecoveryFill = recoveredRisk != null
                        // #2772: a voice slot reply to a list add gets the homophone fix. Typed replies never do.
                        val slotParams = VoiceCommandNormalizer.groceryListParams(
                            fillResult.intentName,
                            fillResult.params,
                            voice = normaliseVoiceForRouting,
                        )
                        val directSkill = skillRegistry.get(fillResult.intentName)
                        val (skill, callParams) = when {
                            directSkill != null -> directSkill to slotParams
                            else -> {
                                val runIntent = skillRegistry.get("run_intent")
                                runIntent to (mapOf("intent_name" to fillResult.intentName) + slotParams)
                            }
                        }
                        // #2965: a completed slot fill is validated before it runs, as every other dispatch is. A rejected value re-asks.
                        if (!validateBeforeDispatch(fillResult.intentName, callParams, convId, recoveryOrigin = isRecoveryFill)) return true
                        if (skill != null) {
                            ranCall = fillResult.intentName to callParams
                            val skillResult = SkillOutcomeEvents.execute(skill, callParams, IntentRoute.SLOT_FILL, sourceMessageIds = listOf(userMsgId))
                            when (skillResult) {
                                is SkillResult.SlotQuestion -> {
                                    openSkillQuestion(convId, fillResult.intentName, callParams, skillResult.request)
                                    return true
                                }
                                is SkillResult.DirectReply -> {
                                    appendAssistantMessageWithToolCall(
                                        convId = convId,
                                        content = skillResult.content,
                                        skillName = if (isRecoveryFill) "Recovered: ${fillResult.intentName}" else fillResult.intentName,
                                        requestJson = if (isRecoveryFill) "" else callParams.toString(),
                                        isSuccess = true,
                                        presentation = skillResult.presentation,
                                        spokenSummary = spokenSummaryFrom(skillResult),
                                    )
                                }
                                is SkillResult.Success -> appendAssistantMessage(
                                    convId,
                                    skillResult.content,
                                    shouldIndex = false,
                                    spokenSummary = spokenSummaryFrom(skillResult),
                                )
                                is SkillResult.Failure -> {
                                    showSettingsActionsFor(skillResult)
                                    appendAssistantMessage(convId, skillResult.error, shouldIndex = false)
                                }
                                // #3176: the results a command given in one go shows, with the same text and settings button.
                                is SkillResult.CapabilityRequired -> presentCapabilityRequired(
                                    convId = convId,
                                    query = text,
                                    intentName = fillResult.intentName,
                                    params = callParams,
                                    submitMode = submitMode,
                                    result = skillResult,
                                )
                                is SkillResult.UnknownSkill, is SkillResult.ParseError ->
                                    appendAssistantMessage(convId, "Something went wrong.", shouldIndex = false)
                            }
                        }
                        return true
                    }
                    is SlotFillResult.NeedsMore, is SlotFillResult.InvalidSlot, is SlotFillResult.Cancelled -> {
                        appendAssistantMessage(convId, slotReplyText(fillResult), shouldIndex = false)
                        return true
                    }
                    is SlotFillResult.Abandoned -> {
                        // #2413: the cap ended the question on a non-answer. The message is handled as a normal turn below.
                        return false
                    }
                }
            }
            // #2979: a destination or weather place question takes the reply's own value ("navigate to Taupo" is "Taupo"),
            // or is dropped for a reply that is another command ("set a timer for 5 minutes" runs as a timer). So is a time question (#3403).
            if (!safeRunIntentTest && !isSlotCancelReply(text) && !isPlaceCancelReply(text)) {
                slotFillerManager.pendingRequestFor(convId)?.takeIf { mayBeOtherCommand(text, it.missingSlot.name) }?.let { open ->
                    val route = quickIntentRouter.route(text)
                    if (placeReplyRunsOtherCommand(text, route, open.intentName, open.missingSlot.name, savedNameCheck)) {
                        Log.d("KernelAI", "SlotPlace: question dropped for another command intent=${open.intentName}")
                        slotFillerManager.dropPending(convId)
                    }
                }
            }
            // #2543 — a remember save_memory sentence drops an open "Which list?" question (see consumesReplyOrDropsQuestion).
            if (!safeRunIntentTest && slotFillerManager.consumesReplyOrDropsQuestion(convId, text)) {
                if (handleSlotFillReply(slotFillerManager.onUserReply(convId, text))) {
                    SlotAnswers.note(userMsgId)
                    return@launch
                }
            }

            // Confirmation shortcut (#621): if the user affirms a classifier match that
            // needed confirmation, dispatch zero-param intents directly. Parameterized
            // intents (no extracted params) inject systemContext for E4B extraction.
            // #2584 — a "no" to a forget question keeps the memories with a fixed reply; the model never sees it.
            if (!safeRunIntentTest && (keepForgetMemoryOnNegation(convId, text) || laterActionEndsTurn(convId, text, routerRoute))) return@launch
            val pendingConfirmation = if (safeRunIntentTest) null else pendingConfirmationIntent
            // #2673: on a locked phone a clear no to a held confirmation cancels it and ends the turn with the cancel text.
            if (pendingConfirmation != null && LockedActionGate.isLockedNow() && LockedActionPolicy.isNo(text)) {
                pendingConfirmationIntent = null
                appendAssistantMessage(convId, LockedActionReplies.CANCELLED, shouldIndex = false)
                return@launch
            }
            if (pendingConfirmation != null && confirmsPendingIntent(pendingConfirmation, text)) {
                isDeviceActionExchange = true
                // #3053: an accepted yes to the router's own calendar offer is the user asking for the event, this turn only.
                if (pendingConfirmation.intentName == "create_calendar_event") turnCalendarConfirmed = true
                when (val outcome = runConfirmationFastPath(convId, text, pendingConfirmation, systemContext)) {
                    FastPath.Handled -> return@launch
                    is FastPath.Continue -> systemContext = outcome.systemContext
                }
            } else if (pendingConfirmation != null) {
                // Non-affirmation — user moved on; clear the pending confirmation
                pendingConfirmationIntent = null
                forgetMemoryPending?.clear()
            }
            val weatherFollowUpLocation = if (safeRunIntentTest || joinedRoute != null) {
                null
            } else {
                WeatherConversationReferenceResolver.resolveLocation(
                    query = text,
                    messages = _messages.value.dropLast(1),
                )
            }
            // Existing debug recovery tests retain their explicit non-sandboxed override.
            val (routeAfterOverride, effectiveText) = if (safeRunIntentTest) {
                mealPlannerRoute to text
            } else {
                applyOrchTestOverride(text, mealPlannerRoute)
            }
            // ADR 0023 step 2 (D1): a joined request runs its clauses in order here, one card each. Only its hand-off, if
            // any, goes on to the model below. A stop (slot, hold, permission, app launch) ends the turn here.
            val joinedTurn = joinedRoute != null
            var routeResult = joinedRoute ?: routeAfterOverride
            var ranIntents: Set<String> = emptySet()
            var failedIntents: Set<String> = emptySet()
            var savedMemories: List<String> = emptyList()
            if (joinedRoute != null) {
                val continuation = runClauseTurn(convId, userMsgId, joinedRoute, submitMode, normaliseVoiceForRouting, text, routedText, turnCancellationRequest)
                    ?: return@launch
                routeResult = continuation.handOff
                ranIntents = continuation.ranIntents
                failedIntents = continuation.failedIntents
                savedMemories = continuation.savedMemories
                if (joinedRoute.handOff != null) modelText = continuation.handOff.handOff ?: text
                changeTakenBack = takenBackDataChange(joinedRoute, text)
            }
            // #3040: a forget joined to another command runs neither, and a fixed line says so. The model never sees it.
            val refusedJoin = (routeResult as? QuickIntentRouter.RouteResult.FallThrough)?.takeIf { !joinedTurn && !safeRunIntentTest }
            // Nothing of this turn ran in the router, so "I have set a timer" is checked wherever the timer was asked for.
            if (refusedJoin != null && dataChangeRequestedInAnySentence(text)) changeTakenBack = true
            if (refusedJoin != null && ForgetWording.isJoined(text, isRefused = refusedJoin.frame == QuickIntentRouter.FallThroughFrame.UnsafeClauses, quickIntentRouter::isDeviceCommand)) {
                val replyId = appendAssistantMessage(convId, ForgetMemoryReplies.JOINED, shouldIndex = false)
                conversationRepository.markForgetCommand(listOfNotNull(userMsgId, replyId))
                syncForgetStateInChat()
                return@launch
            }
            if (refusedJoin != null && answersUnaskedCode(convId, text)) return@launch
            // ADR 0023, PR 2a: a framed fall-through is a non-tool turn. Its mutating tools are refused (FramedTurnGate),
            // and the engine history keeps the hand-off text and note, not the full message.
            val framedFallThrough = (routeResult as? QuickIntentRouter.RouteResult.FallThrough)
                ?.takeIf { it.frame != null && !safeRunIntentTest }
            // A joined request's unframed hand-off is armed as well, read-only off, so the model cannot run a clause twice.
            val handOffTurn = (routeResult as? QuickIntentRouter.RouteResult.FallThrough)
                ?.takeIf { framedFallThrough != null || ranIntents.isNotEmpty() || failedIntents.isNotEmpty() || joinedRoute?.handOff != null || joinedRoute?.takenBack != null }
            codeLineSaid = joinedRoute?.skipped.orEmpty().contains(SECRET_NOT_SAVED)
            // The gate lives in this send's closure. It is armed only for this turn's generations (#2668).
            turnGate = beginFramedTurn(text, handOffTurn, userMsgId, ranIntents, failedIntents, savedMemories, joinedRoute?.takenBack)
            if (!safeRunIntentTest) {
                val previousUserMessage = _messages.value.dropLast(1)
                    .lastOrNull { it.role == ChatMessage.Role.USER }
                    ?.content
                if (framedFallThrough == null && !joinedTurn && dispatchAnaphoricListAdd(text, previousUserMessage, convId, submitMode)) {
                    return@launch
                }
            }
            val explicitWikipediaQuery = if (safeRunIntentTest || joinedTurn) null else extractExplicitWikipediaQuery(text)
            val matchedIntent = explicitWikipediaQuery?.let {
                QuickIntentRouter.MatchedIntent(
                    intentName = "query_wikipedia",
                    params = mapOf("query" to it),
                    source = "conversation",
                )
            } ?: weatherFollowUpLocation?.let {
                QuickIntentRouter.MatchedIntent(
                    intentName = "get_weather",
                    params = mapOf("location" to it),
                    source = "conversation",
                )
            } ?: when (routeResult) {
                is QuickIntentRouter.RouteResult.RegexMatch -> routeResult.intent
                is QuickIntentRouter.RouteResult.ClassifierMatch -> {
                    if (routeResult.needsConfirmation) {
                        // Store for fast-path dispatch if user affirms; let LLM ask the question.
                        pendingConfirmationIntent = routeResult.intent
                        Log.d("KernelAI", "ConfirmationFastPath: pending ${routeResult.intent.intentName} (conf=${routeResult.confidence})")
                        systemContext = "[System: The user may want to run the intent '${routeResult.intent.intentName}'. " +
                            "Offer to do it for them and wait for their confirmation.]"
                        null
                    } else {
                        pendingConfirmationIntent = null
                        forgetMemoryPending?.clear()
                        routeResult.intent
                    }
                }
                // A joined request was run above (runClauseTurn) and replaced by its hand-off, so no Clauses reaches here.
                is QuickIntentRouter.RouteResult.FallThrough, is QuickIntentRouter.RouteResult.Clauses -> null
                is QuickIntentRouter.RouteResult.NeedsSlot -> {
                    // Intent matched but a required param is missing — ask the user for it.
                    reaskEchoPrompt = null
                    slotFillerManager.startSlotFill(
                        convId,
                        PendingSlotRequest(
                            intentName = routeResult.intent.intentName,
                            existingParams = routeResult.intent.params,
                            missingSlot = routeResult.missingSlot,
                        ),
                    )
                    appendAssistantMessage(
                        convId,
                        slotFillerManager.pendingRequestFor(convId)?.promptMessage ?: "What would you like to say?",
                        shouldIndex = false,
                    )
                    return@launch
                }
            }

            // #2795: a RegexMatch quick route with a missing required slot asks for it through the same slot path
            // NeedsSlot uses, instead of executing with empty params. Opening the pending slot is what lets the reply
            // be captured and the mic reopen on voice; the handler's own re-ask is a safety net behind this gate.
            // ClassifierMatch is deliberately excluded: the classifier only names the intent and always carries empty
            // params, so gating it would ask for the first slot on every classifier hit instead of handing the full
            // sentence to the model (which extracts the params). Those keep main's behaviour, including the
            // create_calendar_event hand-off below.
            if (matchedIntent != null && routeResult is QuickIntentRouter.RouteResult.RegexMatch) {
                val missingSlot = intentContractRegistry.nextMissingSlot(matchedIntent.intentName, matchedIntent.params)
                if (missingSlot != null) {
                    reaskEchoPrompt = null
                    slotFillerManager.startSlotFill(
                        convId,
                        PendingSlotRequest(
                            intentName = matchedIntent.intentName,
                            existingParams = matchedIntent.params,
                            missingSlot = missingSlot,
                        ),
                    )
                    appendAssistantMessage(
                        convId,
                        slotFillerManager.pendingRequestFor(convId)?.promptMessage ?: "What would you like to say?",
                        shouldIndex = false,
                    )
                    return@launch
                }
            }

            // #968: a question for one saved value is answered before the model runs, so the stored text reaches
            // the user exactly as saved (the model restated digits from injected memory and corrupted them).
            // #968 saved-value route (#2673: gated while locked with the setting off).
            if (answerStoredValueTurn(
                    convId = convId,
                    text = text,
                    eligible = !safeRunIntentTest && !joinedTurn && matchedIntent == null &&
                        !looksLikeToolQuery(text) && !containsExplicitToolActionVerb(text),
                    personalAllowed = personalAllowed,
                )
            ) {
                return@launch
            }

            val isCurrentConversationRecall =
                !joinedTurn &&
                    !looksLikeToolQuery(text) &&
                    !containsExplicitToolActionVerb(text) &&
                    isCurrentConversationRecallQuery(text)
            if (isCurrentConversationRecall) {
                // The "answer from history, do not call tools" instruction is part of this turn
                // only; on CPU the KV cache would keep it, so rebuild from real messages after.
                afterTurnReplayReason = "currentConversationRecall"
            }
            val isPersonalMemoryRecall =
                !safeRunIntentTest &&
                    !joinedTurn &&
                    matchedIntent == null &&
                    !looksLikeToolQuery(text) &&
                    !containsExplicitToolActionVerb(text) &&
                    isPersonalMemoryRecallQuery(
                        text,
                        runCatching { userProfileRepository.getName() }.getOrNull(),
                    )
            activeReplyIsMemorySearchAnswer = isPersonalMemoryRecall
            if (isPersonalMemoryRecall) {
                pendingConfirmationIntent = null
                forgetMemoryPending?.clear()
                val searchMemory = skillRegistry.get("search_memory")
                if (searchMemory == null) {
                    appendAssistantMessage(
                        convId,
                        "I couldn't retrieve your saved memories just now.",
                        shouldIndex = false,
                    )
                    return@launch
                }
                when (val result = SkillOutcomeEvents.execute(searchMemory, mapOf("query" to text), IntentRoute.OTHER)) {
                    is SkillResult.DirectReply -> {
                        appendAssistantMessageWithToolCall(
                            convId = convId,
                            content = result.content,
                            skillName = searchMemory.name,
                            requestJson = mapOf("query" to text).toString(),
                            isSuccess = true,
                            presentation = result.presentation,
                            spokenSummary = spokenSummaryFrom(result),
                        )
                        return@launch
                    }
                    is SkillResult.Success -> {
                        systemContext = "[System: Memory search is already complete. Answer the user's " +
                            "personal-memory question using only the filtered evidence below. Do not " +
                            "call any tools or add outside facts. If it does not answer the question, " +
                            "say you do not have that information.]\n${result.content}"
                        // Replay this recall with a clean prompt, then restore full identity/history
                        // before the next normal turn without resetting the native engine.
                        requestHistoryReplay("personalMemoryRecall")
                        afterTurnReplayReason = "personalMemoryRecall"
                        clearContextEstimates()
                        turnsSinceReset = 0
                    }
                    is SkillResult.Failure -> {
                        appendAssistantMessage(convId, result.error, shouldIndex = false)
                        return@launch
                    }
                    else -> {
                        appendAssistantMessage(
                            convId,
                            "I couldn't retrieve your saved memories just now.",
                            shouldIndex = false,
                        )
                        return@launch
                    }
                }
            }
            // ── E2E marker: route decision ────────────────────────────────
            // Emitted after QIR route decision so the harness can verify whether
            // the request was classified by Tier 2 or fell through to Gemma-4.
            when (routeResult) {
                is QuickIntentRouter.RouteResult.FallThrough -> {
                    Log.d(
                        "KernelAI",
                        "ADB_ROUTE_DECISION commandId=$commandId result=fallthrough best_guess=${routeResult.bestGuess?.intentName ?: "null"} confidence=${routeResult.bestConfidence}",
                    )
                    Log.d(
                        "KernelAI",
                        "llm_tools_route: result=fallthrough best_guess=${routeResult.bestGuess?.intentName ?: "null"} confidence=${routeResult.bestConfidence}",
                    )
                }
                is QuickIntentRouter.RouteResult.ClassifierMatch,
                is QuickIntentRouter.RouteResult.RegexMatch -> {
                    Log.d(
                        "KernelAI",
                        "ADB_ROUTE_DECISION commandId=$commandId result=classified intent=${matchedIntent?.intentName ?: "null"}",
                    )
                    Log.d(
                        "KernelAI",
                        "llm_tools_route: result=classified intent=${matchedIntent?.intentName ?: "null"}",
                    )
                }
                is QuickIntentRouter.RouteResult.NeedsSlot -> {
                    Log.d("KernelAI", "ADB_ROUTE_DECISION commandId=$commandId result=needs_slot intent=${routeResult.intent.intentName}")
                }
                is QuickIntentRouter.RouteResult.Clauses -> Unit
            }
            // ── Intent Recovery Orchestrator ───────────────────────────────────
            // When FallThrough has a bestGuess above the soft threshold, try to
            // recover deterministically before falling back to Gemma.
            suspend fun runIntentRecoveryOrchestrator(): Boolean {
                if (
                    !isPersonalMemoryRecall &&
                    !isCurrentConversationRecall &&
                    matchedIntent == null &&
                    routeResult is QuickIntentRouter.RouteResult.FallThrough
                ) {
                    val bestGuess = routeResult.bestGuess
                    if (bestGuess != null && routeResult.bestConfidence >= IntentContractRegistry.SOFT_FALLBACK_THRESHOLD) {
                        val recovery = intentRecoveryOrchestrator.recover(
                            conversationId = convId,
                            input = effectiveText,
                            candidate = IntentCandidate(
                                intentName = bestGuess.intentName,
                                confidence = routeResult.bestConfidence,
                                source = bestGuess.source,
                            ),
                        )
                        when (recovery) {
                            is RecoveryResult.Execute -> {
                                isDeviceActionExchange = true
                                val directSkill = skillRegistry.get(recovery.intentName)
                                val (skill, callParams) = when {
                                    directSkill != null -> directSkill to recovery.params
                                    else -> {
                                        val runIntent = skillRegistry.get("run_intent")
                                        runIntent to (mapOf("intent_name" to recovery.intentName) + recovery.params)
                                    }
                                }
                                if (skill != null) {
                                    if (!validateBeforeDispatch(recovery.intentName, callParams, convId)) {
                                        Log.d("KernelAI", "RecoveryOrchestrator: slot_validation_blocked intent=${recovery.intentName}")
                                        return true
                                    }
                                    Log.d("KernelAI", "RecoveryOrchestrator.Execute: intent=${UnknownIntentReplies.loggableName(recovery.intentName)} paramKeys=${UnknownIntentReplies.loggableKeys(callParams.keys)}")
                                    if (DebugVerboseLog.active()) Log.d("KernelAI", "verbose_recovery_params: $callParams")
                                    ranCall = recovery.intentName to callParams
                                    val skillResult = SkillOutcomeEvents.execute(skill, callParams, IntentRoute.RECOVERY, sourceMessageIds = listOf(userMsgId))
                                    when (skillResult) {
                                        is SkillResult.SlotQuestion -> {
                                            openSkillQuestion(convId, recovery.intentName, callParams, skillResult.request)
                                            return true
                                        }
                                        is SkillResult.DirectReply -> {
                                            appendAssistantMessageWithToolCall(
                                                convId = convId,
                                                content = skillResult.content,
                                                skillName = "Recovered: ${recovery.intentName}",
                                                requestJson = "",
                                                isSuccess = true,
                                                presentation = skillResult.presentation,
                                                spokenSummary = spokenSummaryFrom(skillResult),
                                            )
                                            return true
                                        }
                                        is SkillResult.Success -> {
                                            appendAssistantMessageWithToolCall(
                                                convId = convId,
                                                content = skillResult.content,
                                                skillName = "Recovered: ${recovery.intentName}",
                                                requestJson = "",
                                                isSuccess = true,
                                                presentation = skillResult.presentation,
                                                spokenSummary = spokenSummaryFrom(skillResult),
                                            )
                                            return true
                                        }
                                        is SkillResult.Failure -> {
                                            showSettingsActionsFor(skillResult)
                                            appendAssistantMessage(
                                                convId,
                                                skillResult.error,
                                                shouldIndex = false,
                                                spokenSummary = skillResult.error,
                                            )
                                            return true
                                        }
                                        is SkillResult.CapabilityRequired -> {
                                            presentCapabilityRequired(
                                                convId = convId,
                                                query = text,
                                                intentName = recovery.intentName,
                                                params = recovery.params,
                                                submitMode = submitMode,
                                                result = skillResult,
                                            )
                                            Log.d(
                                                "KernelAI",
                                                "RecoveryOrchestrator.Execute: capability_required_no_llm intent=${UnknownIntentReplies.loggableName(recovery.intentName)}",
                                            )
                                            return true
                                        }
                                        else -> { /* fall through to E4B unchanged */ }
                                    }
                                }
                            }
                            is RecoveryResult.AskSlot -> {
                                Log.d("KernelAI", "RecoveryOrchestrator.AskSlot: intent=${recovery.intentName} missing=${recovery.missingSlot.name}")
                                slotFillerManager.markRecovery(convId)
                                reaskEchoPrompt = null
                                slotFillerManager.startSlotFill(convId, PendingSlotRequest(
                                    intentName = recovery.intentName,
                                    existingParams = recovery.existingParams,
                                    missingSlot = recovery.missingSlot,
                                    isRecovery = true,
                                ))
                                val prompt = recovery.missingSlot.buildPrompt(recovery.existingParams)
                                appendAssistantMessage(convId, prompt, shouldIndex = false)
                                return true
                            }
                            is RecoveryResult.AskConfirmation -> {
                                Log.d("KernelAI", "RecoveryOrchestrator.AskConfirmation: intent=${UnknownIntentReplies.loggableName(recovery.intentName)} paramKeys=${UnknownIntentReplies.loggableKeys(recovery.params.keys)}")
                                if (DebugVerboseLog.active()) Log.d("KernelAI", "verbose_confirm_params: ${recovery.params}")
                                pendingConfirmationIntent = QuickIntentRouter.MatchedIntent(
                                    intentName = recovery.intentName,
                                    params = recovery.params,
                                    source = "recovery",
                                )
                                appendAssistantMessage(convId, recovery.message, shouldIndex = false)
                                return true
                            }
                            is RecoveryResult.AskClarification -> {
                                Log.d("KernelAI", "RecoveryOrchestrator.AskClarification")
                                appendAssistantMessage(convId, recovery.message, shouldIndex = false)
                                return true
                            }
                            is RecoveryResult.NotActionable -> {
                                Log.d("KernelAI", "RecoveryOrchestrator.NotActionable")
                                /* fall through to Gemma */
                            }
                        }
                    }
                }
                return false
            }
            if (runIntentRecoveryOrchestrator()) return@launch
            // ── End Intent Recovery Orchestrator ───────────────────────────────
            suspend fun runMatchedIntentTurn(): Boolean {
                if (matchedIntent != null) {
                    // Calendar intent matched by classifier or regex but params not fully extractable —
                    // skip immediate execution. Only inject the structured hint when there is actionable
                    // date/time info (extractable or already in params). Pure capability queries
                    // ("do you know how to create calendar events") fall through naturally to E4B.
                    if (matchedIntent.intentName == "create_calendar_event" &&
                        matchedIntent.params["title"].isNullOrBlank()
                    ) {
                        val rawQuery = matchedIntent.params["raw_query"] ?: text
                        // Use extractCalendarHints on the raw query to detect actionable
                        // date/time info — classifier matches carry empty params, so we
                        // must inspect the query text itself, not matchedIntent.params.
                        // Note: gating on extractability means requests like "schedule
                        // something for next week" (where the regex doesn't match "next
                        // week") won't get the steer. That's intentional — the steer is
                        // a convenience for the model, not a necessity, and removing it
                        // for edge cases is the safer failure mode compared to injecting
                        // it into unrelated conversations.
                        val hints = QuickIntentRouter.extractCalendarHints(rawQuery)
                        val hasDateHint = hints["date"]?.isNotBlank() == true
                        val hasTimeHint = hints["time"]?.isNotBlank() == true
                        if (hasDateHint || hasTimeHint) {
                            // #3053: the router matched a calendar request, so the user did ask for the event.
                            turnCalendarConfirmed = true
                            systemContext = "[System: User wants to create a calendar event. " +
                                "Their request: \"$rawQuery\". " +
                                "Extract the event title, date, and time, then call " +
                                "runIntent(intentName=\"create_calendar_event\", parameters={...}). " +
                                "Pass the date in the 'date' field using a relative term (e.g. 'tomorrow', " +
                                "'next friday') or a plain date ('9 June'), and the clock time separately " +
                                "in the 'time' field as HH:MM. If you have YYYY-MM-DDTHH:MM, send " +
                                "date=YYYY-MM-DD and time=HH:MM. A bare hour with no am/pm is pm for 1 to 7, " +
                                "am for 8 to 11, and noon for 12. An explicit am or pm, morning, tonight or evening wins, " +
                                "so 'at 3' is 15:00.]"
                        }
                        // fall through to E4B — do NOT execute now
                    } else {
                    // Router intent names (e.g. "toggle_flashlight_on") are sub-intent values
                    // handled by the run_intent skill — they aren't top-level skill names.
                    // Resolve: direct skill match first, then fall back to run_intent.
                    isDeviceActionExchange = true
                    // #2772: a voice list add to a shopping or grocery list gets the homophone fix, as in Quick Actions.
                    val intentParams = VoiceCommandNormalizer.groceryListParams(
                        matchedIntent.intentName,
                        matchedIntent.params,
                        voice = normaliseVoiceForRouting,
                    )
                    val directSkill = skillRegistry.get(matchedIntent.intentName)
                    val (skill, callParams) = when {
                        directSkill != null -> directSkill to intentParams
                        else -> {
                            val runIntent = skillRegistry.get("run_intent")
                            runIntent to (mapOf("intent_name" to matchedIntent.intentName) + intentParams)
                        }
                    }
                    if (!validateBeforeDispatch(matchedIntent.intentName, callParams, convId)) {
                        Log.d("KernelAI", "ADB_ROUTE_DECISION commandId=$commandId result=slot_validation_blocked intent=${matchedIntent.intentName}")
                        Log.d("KernelAI", "llm_tools_route: result=slot_validation_blocked intent=${matchedIntent.intentName}")
                        return true
                    }
                    if (skill != null) {
                        Log.d("KernelAI", "NativeIntentHandler.handle: intent=${UnknownIntentReplies.loggableName(matchedIntent.intentName)} paramKeys=${UnknownIntentReplies.loggableKeys(callParams.keys)}")
                        if (DebugVerboseLog.active()) Log.d("KernelAI", "verbose_params: intent=${matchedIntent.intentName} params=$callParams")
                        ranCall = matchedIntent.intentName to callParams
                        val skillResult = SkillOutcomeEvents.execute(
                            skill,
                            callParams,
                            when (routeResult) {
                                is QuickIntentRouter.RouteResult.RegexMatch -> IntentRoute.QUICK_REGEX
                                is QuickIntentRouter.RouteResult.ClassifierMatch -> IntentRoute.QUICK_CLASSIFIER
                                else -> IntentRoute.OTHER
                            },
                            sourceMessageIds = listOf(userMsgId),
                        )
                        // #2233: the weather skill of this turn may have left a geocoder-miss offer. Its prompt is the
                        // DirectReply below, and the question waits for yes/no on the next turn.
                        placeQuestionOffers?.take()?.let { pendingPlaceDidYouMean = it.shapedAfter(routedText) }
                        // #2581 — a forget_memory question that found a memory waits for a yes. The yes is routed to
                        // confirm_forget_memory, which deletes that memory; the skill deletes nothing on its own.
                        if (matchedIntent.intentName == "forget_memory") rearmForgetQuestion()
                        when (skillResult) {
                            is com.kernel.ai.core.skills.SkillResult.SlotQuestion -> {
                                // #2789 — the skill paused to ask which candidate to act on: open a slot so the answer
                                // is resolved against the candidates instead of falling through to the model. The slot
                                // is registered before the reply is spoken, so a one-shot voice turn reopens the mic.
                                openSkillQuestion(convId, matchedIntent.intentName, callParams, skillResult.request)
                                Log.d("KernelAI", "ADB_TOOL_COMPLETE commandId=$commandId intent=${matchedIntent.intentName} result=slot_question")
                                return true
                            }
                            is com.kernel.ai.core.skills.SkillResult.DirectReply -> {
                                // Skill produced a complete, self-contained reply — show it verbatim
                                // and bypass the LLM entirely to avoid number/unit corruption.
                                Log.d("KernelAI", "DirectReply: len=${skillResult.content.length}")
                                if (DebugVerboseLog.active()) Log.d("KernelAI", "verbose_direct_reply: ${skillResult.content}")
                                // #3157: only this chat path takes a yes, so only here is the question shown and its cancel held.
                                skillResult.cancelCountOffer?.let {
                                    pendingConfirmationIntent = QuickIntentRouter.MatchedIntent("cancel_alarm", mapOf("all" to "true"), source = KernelAIToolSet.HELD_CLOCK_SOURCE)
                                    heldClockChat = convId
                                }
                                appendAssistantMessageWithToolCall(
                                    convId = convId,
                                    content = skillResult.cancelCountOffer?.chatReply ?: skillResult.content,
                                    skillName = matchedIntent.intentName,
                                    requestJson = callParams.toString(),
                                    isSuccess = true,
                                    presentation = skillResult.presentation,
                                    spokenSummary = spokenSummaryFrom(skillResult),
                                )
                                Log.d("KernelAI", "ADB_TOOL_COMPLETE commandId=$commandId intent=${matchedIntent.intentName} result=direct_reply")
                                return true
                            }
                            is com.kernel.ai.core.skills.SkillResult.Success -> {
                                if (matchedIntent.intentName == "save_memory" || matchedIntent.intentName == "create_calendar_event") {
                                    appendAssistantMessageWithToolCall(
                                        convId = convId,
                                        content = skillResult.content,
                                        skillName = matchedIntent.intentName,
                                        requestJson = callParams.toString(),
                                        isSuccess = true,
                                        presentation = skillResult.presentation,
                                        spokenSummary = spokenSummaryFrom(skillResult),
                                    )
                                    Log.d("KernelAI", "ADB_TOOL_COMPLETE commandId=$commandId intent=${matchedIntent.intentName} result=success")
                                    return true
                                }
                                // #1313: deterministic regex-matched native routes are terminal — display
                                // the result directly and skip E4B to prevent the model from overriding
                                // the correct intent with a converged/stale tool call (e.g. play_netflix
                                // after play_plex was already executed via run_intent).
                                if (routeResult is QuickIntentRouter.RouteResult.RegexMatch) {
                                    appendAssistantMessage(
                                        convId = convId,
                                        content = skillResult.content,
                                        shouldIndex = false,
                                        spokenSummary = spokenSummaryFrom(skillResult),
                                    )
                                    Log.d("KernelAI", "ADB_TOOL_COMPLETE commandId=$commandId intent=${matchedIntent.intentName} result=success_no_llm")
                                    return true
                                }
                                systemContext = "[System: ${matchedIntent.intentName} — ${skillResult.content}]"
                                if (matchedIntent.intentName !in FramedTurnGate.READ_ONLY_SKILLS) routerRan = matchedIntent.intentName to skillResult.content
                                // E4B not loaded yet: show action result directly and skip the wrapper.
                                // #2437: a Wikipedia turn waits for Gemma like any other turn (initGemma4 below); the
                                // fetched result is kept as the fallback if the model cannot load.
                                if (!inferenceEngine.isReady.value && matchedIntent.intentName == "query_wikipedia") {
                                    wikipediaFallbackText = com.kernel.ai.core.skills.wikipediaModelFallback(skillResult.content)
                                } else if (!inferenceEngine.isReady.value) {
                                    appendAssistantMessage(
                                        convId,
                                        skillResult.content,
                                        shouldIndex = false,
                                        spokenSummary = spokenSummaryFrom(skillResult),
                                    )
                                    Log.d("KernelAI", "ADB_TOOL_COMPLETE commandId=$commandId intent=${matchedIntent.intentName} result=success_no_llm")
                                    return true
                                }
                            }
                            is com.kernel.ai.core.skills.SkillResult.Failure -> {
                                if (matchedIntent.intentName in SAVE_INTENTS) keepFailedTurnIndexable(convId, text)
                                if (skillResult.fallThroughToModel) {
                                    // Preserve the original request for named-list model fallthrough.
                                    isDeviceActionExchange = false
                                    // #2431, #2436: a weather or date phrase the lookup could not resolve. The model answers it as asked.
                                    fallThroughHint(matchedIntent.intentName, callParams)?.let { hint ->
                                        systemContext = "[System: $hint]"
                                        Log.d("KernelAI", "ADB_ROUTE_DECISION commandId=$commandId result=skill_fallthrough intent=${matchedIntent.intentName}")
                                    }
                                } else {
                                    val missingListReply = missingListReplyFor(matchedIntent.intentName, callParams, skillResult.error)
                                    if (missingListReply != null) {
                                        appendAssistantMessage(
                                            convId,
                                            missingListReply,
                                            shouldIndex = false,
                                            spokenSummary = missingListReply,
                                        )
                                        Log.d("KernelAI", "ADB_TOOL_COMPLETE commandId=$commandId intent=get_list_items result=failure_no_llm")
                                        return true
                                    }
                                    // #1313: deterministic regex-matched native routes are terminal even on
                                    // failure. Email failures are also terminal because retrying through E4B
                                    // can invoke an unrelated tool instead of showing the email limitation.
                                    skillResult.lockGateHoldText()?.let { hold -> replyLockGateHold(convId, hold); return true }
                                    if (routeResult is QuickIntentRouter.RouteResult.RegexMatch ||
                                        skillResult.skillName == "send_email") {
                                        showSettingsActionsFor(skillResult)
                                        appendAssistantMessage(
                                            convId,
                                            skillResult.error,
                                            shouldIndex = false,
                                            spokenSummary = skillResult.error,
                                        )
                                        Log.d("KernelAI", "ADB_TOOL_COMPLETE commandId=$commandId intent=${matchedIntent.intentName} result=failure_no_llm")
                                        return true
                                    }
                                    if (!inferenceEngine.isReady.value) {
                                        showSettingsActionsFor(skillResult)
                                        appendAssistantMessage(
                                            convId,
                                            skillResult.error,
                                            shouldIndex = false,
                                            spokenSummary = skillResult.error,
                                        )
                                        return true
                                    }
                                    // Action failed — inject error context so E4B can explain naturally.
                                    systemContext = "[System: ${matchedIntent.intentName} failed — ${skillResult.textForModel}]"
                                }
                            }
                            is com.kernel.ai.core.skills.SkillResult.CapabilityRequired -> {
                                presentCapabilityRequired(
                                    convId = convId,
                                    query = text,
                                    intentName = matchedIntent.intentName,
                                    params = callParams,
                                    submitMode = submitMode,
                                    result = skillResult,
                                )
                                Log.d(
                                    "KernelAI",
                                    "ADB_TOOL_COMPLETE commandId=$commandId intent=${matchedIntent.intentName} result=${if (skillResult.capabilityKey == CapabilityKey.WeatherCurrentLocation) "capability_required_weather_permission" else "capability_required_no_llm"}",
                                )
                                return true
                            }
                            else -> { /* UnknownSkill/ParseError — fall through to E4B unchanged */ }
                        }
                    }
                    } // end else (non-calendar or calendar with params)
                }
                return false
            }
            if (runMatchedIntentTurn()) return@launch

            suspend fun runDirectBypassAndNzTurns(): Boolean {
                // A joined request's text names several things; the direct bypasses read one, so they do not run for it.
                if (joinedTurn) return false
                val directBypassHistory = if (safeRunIntentTest) {
                    emptyList()
                } else {
                    _messages.value.dropLast(1) // exclude just-added user message
                }
                val previousBypassUserMessage = directBypassHistory.lastOrNull { it.role == ChatMessage.Role.USER }
                val previousBypassUser = previousBypassUserMessage?.content
                val priorImportantDateIntent = if (safeRunIntentTest) {
                    null
                } else {
                    when (val priorRoute = previousBypassUser?.let { quickIntentRouter.routePayload(it, QuickIntentRouter.PayloadKind.PreviousTurn) }) {
                        is QuickIntentRouter.RouteResult.RegexMatch ->
                            priorRoute.intent.takeIf { it.intentName == "save_important_date" }
                        else -> null
                    }
                }
                val anaphoricIntent = when {
                    !isAnaphoricSaveRequest(text) || previousBypassUser == null -> null
                    priorImportantDateIntent != null -> priorImportantDateIntent
                    looksLikeImportantDateFact(previousBypassUser) -> null
                    looksLikePersonalFact(previousBypassUser) ->
                        QuickIntentRouter.MatchedIntent(
                            intentName = "save_memory",
                            params = mapOf("content" to previousBypassUser),
                        )
                    else -> null
                }
                if (anaphoricIntent != null) {
                    val directSkill = skillRegistry.get(anaphoricIntent.intentName)
                    val (skill, callParams) = when {
                        directSkill != null -> directSkill to anaphoricIntent.params
                        else -> {
                            val runIntent = skillRegistry.get("run_intent")
                            runIntent to (mapOf("intent_name" to anaphoricIntent.intentName) + anaphoricIntent.params)
                        }
                    }
                    if (skill != null) {
                        if (!validateBeforeDispatch(anaphoricIntent.intentName, callParams, convId)) {
                            Log.d("KernelAI", "AnaphoricIntent: slot_validation_blocked intent=${anaphoricIntent.intentName}")
                            return true
                        }
                        val skillResult = SkillOutcomeEvents.execute(
                            skill,
                            callParams,
                            IntentRoute.OTHER,
                            // "Remember that" states nothing: the message before it is the source (#1828).
                            sourceMessageIds = listOfNotNull(previousBypassUserMessage?.id),
                        )
                        when (skillResult) {
                            is SkillResult.SlotQuestion -> {
                                openSkillQuestion(convId, anaphoricIntent.intentName, callParams, skillResult.request)
                                return true
                            }
                            is SkillResult.DirectReply -> {
                                appendAssistantMessageWithToolCall(
                                    convId = convId,
                                    content = skillResult.content,
                                    skillName = anaphoricIntent.intentName,
                                    requestJson = callParams.toString(),
                                    isSuccess = true,
                                    presentation = skillResult.presentation,
                                    spokenSummary = spokenSummaryFrom(skillResult),
                                )
                                return true
                            }
                            is SkillResult.Success -> {
                                appendAssistantMessageWithToolCall(
                                    convId = convId,
                                    content = skillResult.content,
                                    skillName = anaphoricIntent.intentName,
                                    requestJson = callParams.toString(),
                                    isSuccess = true,
                                    presentation = skillResult.presentation,
                                    spokenSummary = spokenSummaryFrom(skillResult),
                                )
                                return true
                            }
                            is SkillResult.Failure -> {
                                skillResult.lockGateHoldText()?.let { hold -> replyLockGateHold(convId, hold); return true }
                                if (skillResult.skillName == "send_email" || !inferenceEngine.isReady.value) {
                                    showSettingsActionsFor(skillResult)
                                    appendAssistantMessage(convId, skillResult.error, shouldIndex = false, spokenSummary = skillResult.error)
                                    return true
                                }
                                systemContext = "[System: ${anaphoricIntent.intentName} failed — ${skillResult.textForModel}]"
                            }
                            else -> Unit
                        }
                    }
                }
                if (!safeRunIntentTest && !isLoadSkillAbortProbeFollowUp && answerSaveThat(convId, text)) return true
                // #1074 deterministic local NZ answer (before Gemma init, see answerDeterministicNzTurn).
                if (answerDeterministicNzTurn(
                        convId = convId,
                        text = text,
                        indexText = turnGate?.indexText ?: text,
                        savedUserMsgId = savedUserMsgId,
                        eligible = !safeRunIntentTest && !isLoadSkillAbortProbeFollowUp &&
                            !isPersonalMemoryRecall && explicitWikipediaQuery == null && matchedIntent == null,
                    )
                ) {
                    return true
                }
                return false
            }
            if (runDirectBypassAndNzTurns()) return@launch
            // Lazy-init Gemma-4 if not yet loaded (refused at CRITICAL heat, #2324).
            if (!ensureModelForTurn(convId, safeRunIntentTest, wikipediaFallbackText)) {
                keepFailedTurnIndexable(convId, text)
                return@launch
            }
            // _isLoadingModel is always cleared by the outer finally block below.

            Log.d("KernelAI", "ADB_MODEL_STATE commandId=$commandId status=generating route=llm_fallthrough")
            logTurnStage("model_ready")
            // 2. Gemma-4 streaming inference path.
            // Capture isFirstReply before adding the streaming placeholder — once the placeholder
            // is in _messages the ASSISTANT check would always return false.
            val isFirstReply = safeRunIntentTest ||
                conversationMessages(dropLast = 0).none { it.role == ChatMessage.Role.ASSISTANT }
            assistantMsgId = UUID.randomUUID().toString()
            val streamingPlaceholder = ChatMessage(
                id = assistantMsgId,
                role = ChatMessage.Role.ASSISTANT,
                content = "",
                isStreaming = true,
            )
            _messages.update { it + streamingPlaceholder }
            _isPreparingResponse.value = false

            accumulatedContent = StringBuilder()
            accumulatedThinking = StringBuilder()

            // Register active streaming state so cancel/onCleared can flush to Room.
            activeStreamingPersistenceDisabled = safeRunIntentTest || isLoadSkillAbortProbeFollowUp
            activeStreamingMsgId = assistantMsgId
            activeStreamingContent = accumulatedContent
            activeStreamingThinking = accumulatedThinking

            // Turn-count reset: cap KV cache growth to a dynamic limit derived from the active
            // context window size, preventing OOM after rapid short-message inferences (#543).
            val maxTurns = ContextWindowManager.maxTurnsForContext(activeContextWindowSize)
            val turnCountReset = turnsSinceReset >= maxTurns

            // Context stripping for tool-routable queries (#438, #481).
            // When the router had a best-guess intent (FallThrough with non-null bestGuess)
            // or the query matches known tool-trigger keywords, strip the Jandal personality
            // and RAG context to free ~1000 tokens for tool-call reasoning. Actions-tab
            // fallthroughs also force this path because the transcript may already be garbled.
            val priorMessages = if (safeRunIntentTest || isPersonalMemoryRecall || !historyAllowed(convId, personalAllowed)) {
                emptyList()
            } else {
                priorHistory(_messages.value, userMsgId) // the conversation before this turn: its cards and placeholder are not history
            }
            val previousAssistant = priorMessages.lastOrNull { it.role == ChatMessage.Role.ASSISTANT }?.content
            val previousUser = priorMessages.lastOrNull { it.role == ChatMessage.Role.USER }?.let { it.engineContent ?: it.content }
            val isToolFollowUp = !safeRunIntentTest &&
                looksLikeToolFollowUp(modelText, previousUser, previousAssistant)


            val forceMinimalContext = safeRunIntentTest || forceMinimalContextForNextMessage
            if (forceMinimalContextForNextMessage && !safeRunIntentTest) {
                forceMinimalContextForNextMessage = false
                savedStateHandle["minimalContext"] = false
            }
            // A framed turn is never a tool turn: looksLikeToolQuery is not consulted for it (ADR 0023, PR 2a).
            val isToolQuery = safeRunIntentTest ||
                (framedFallThrough == null && (forceMinimalContext ||
                    (!isCurrentConversationRecall &&
                        (isPersonalMemoryRecall ||
                            (routeResult is QuickIntentRouter.RouteResult.FallThrough && routeResult.bestGuess != null) ||
                            looksLikeToolQuery(modelText) ||
                            isToolFollowUp))))
            isToolQueryForTurn = isToolQuery
            val preferImmediateContext =
                !safeRunIntentTest && prefersImmediateConversationContext(turnGate?.handOffText ?: text) && priorMessages.isNotEmpty()
            val effectiveIdentityTier = if (isToolQuery) IdentityTier.MINIMAL else IdentityTier.FULL
            // #2875 (B3): the RAG block runs after any replay rebuild, so the replay sizing reserves the whole RAG budget
            // instead of the real RAG text, which does not exist yet. The reset projection keeps the previous turn's RAG cost.
            val ragReserveTokens = if (personalAllowed && !safeRunIntentTest && !isToolQuery) {
                ContextWindowManager.episodicBudget(activeContextWindowSize)
            } else {
                0
            }
            // Proactive reset (#2409): project the native context after this turn's prompt so the reset fires
            // before the prefill overflows. Turns without a native count fall back to the app estimate.
            val replayTriggerTokens = ContextWindowManager.resetTriggerTokens(activeContextWindowSize)
            // Tool turns send the tool-use rules and the load_skill envelope. Any tool turn may call load_skill (device
            // actions do, through the gateway; #1703, N1), so every tool turn reserves the envelope. The rules are
            // measured from the prompt that is built (#2410), not from a fixed constant. Tool turns use the pre-send
            // gate's estimator (estimateTokens), so the reset, the gate and the load_skill budget agree (#2410, H1).
            val includeToolUseRules = isToolQuery && !isPersonalMemoryRecall && !isCurrentConversationRecall
            val toolUsePrompt = if (includeToolUseRules) buildToolUsePrompt() else ""
            val toolPromptTokens = if (isToolQuery) {
                ContextWindowManager.toolTurnPromptTokens(
                    toolUseRulesTokens = contextWindowManager.estimateTokens(toolUsePrompt),
                    includeToolUseRules = includeToolUseRules,
                )
            } else {
                0
            }
            // The user prompt is built from optional sections. The pre-send check below rebuilds it with sections dropped (#2410).
            // #3055: the greeting says "use the user's name" only when a name is saved and personal reads are allowed.
            val nameKnownForTurn = JandalPersona.nameKnownForTurn(
                name = runCatching { userProfileRepository.getName() }.getOrNull(),
                personalReadsAllowed = LockedActionGate.personalReadsAllowed(),
            )
            fun composePrompt(
                ragText: String,
                anaphoraText: String,
                includeToolRules: Boolean,
                includeToolInstruction: Boolean,
            ): String = buildString {
                if (ragText.isNotBlank()) append("$ragText\n\n")
                if (anaphoraText.isNotBlank()) append("$anaphoraText\n\n")
                if (systemContext != null) append("$systemContext\n\n")
                if (isCurrentConversationRecall) {
                    append(
                        "[System: The user is asking about this conversation's history. Answer from " +
                            "the prior conversation messages; do not call any tools. If the history " +
                            "does not answer the question, say so.]\n\n",
                    )
                }
                if (includeToolRules) toolUsePrompt.takeIf { it.isNotBlank() }?.let { append("$it\n\n") }
                if (includeToolInstruction) toolTurnInstruction(isFirstReply)?.let { append("[System: $it]\n\n") }
                // Greeting instruction injected per-turn so turn 1 says "Kia ora" and
                // subsequent turns explicitly suppress greetings — without invalidating the KV cache.
                // Suppressed entirely for tool queries to keep the prompt focused.
                if (!isToolQuery) {
                    append("[System: ${jandalPersona.buildGreetingInstruction(isFirstReply, jandalPersona.currentPersonaMode, nameKnownForTurn)}]\n\n")
                }
                if (includeToolRules && toolUsePrompt.isNotBlank()) append(USER_MESSAGE_LABEL)
                append((turnGate?.handOffText ?: text))
            }
            // Anaphora handling (#491): tool queries with "save that", "look it up", etc. need
            // the previous turn to resolve what "that/it/this" refers to. Inject the last
            // user+assistant pair as a lightweight context block — still no RAG or personality.
            val anaphoraContext: String = if (safeRunIntentTest) {
                ""
            } else if ((isToolQuery && (looksLikeAnaphora(text) || isToolFollowUp)) || preferImmediateContext) {
                val lastPair = priorMessages.takeLast(2)
                if (lastPair.isEmpty()) "" else buildString {
                    append("[Context: previous exchange]\n")
                    for (msg in lastPair) {
                        val speaker = if (msg.role == ChatMessage.Role.USER) "User" else "Jandal"
                        append("$speaker: ${msg.engineContent ?: msg.content}\n")
                    }
                }.trimEnd()
            } else ""

            val nextTurnTokens = maxOf(
                lastNativeTurnGrowth ?: 0,
                if (isToolQuery) {
                    // The prompt the pre-send gate sends this turn, plus the load_skill envelope the turn reserves (#2410, F2).
                    contextWindowManager.estimateTokens(
                        composePrompt("", anaphoraContext, includeToolUseRules, includeToolUseRules),
                    ) + ContextWindowManager.COMPACT_RUN_INTENT_ENVELOPE_TOKENS
                } else {
                    contextWindowManager.conservativeTokenEstimate((turnGate?.handOffText ?: text)) + lastRagTokenCost
                },
            )
            // Plain turns reset when the projection passes the 0.75 trigger or would not fit with the reply reserve.
            // Tool turns reset when promptFitHeadroom is negative (#2410): the formula the pre-send gate and the
            // load_skill budget use, with the native count as the fixed prompt (N1, #1703).
            val fixedContextTokens = nativeContextTokens ?: estimatedTokensUsed
            val projectedContextTokens = fixedContextTokens + nextTurnTokens
            // With no history there is nothing to drop, so a reset cannot shrink the prompt (#1920).
            val proactiveReset = priorMessages.isNotEmpty() && if (isToolQuery) {
                ContextWindowManager.promptFitHeadroom(activeContextWindowSize, fixedContextTokens, nextTurnTokens) < 0
            } else {
                projectedContextTokens > replayTriggerTokens ||
                    projectedContextTokens + ContextWindowManager.RESPONSE_RESERVE > activeContextWindowSize
            }
            Log.d(
                "KernelOOM",
                "native_tokens=${nativeContextTokens ?: "none"} app_estimate=$estimatedTokensUsed " +
                    "next_turn_tokens=$nextTurnTokens projected=$projectedContextTokens " +
                    "threshold=$replayTriggerTokens proactive_reset=$proactiveReset",
            )

            // The current prompt is sent after any replayed history, so the replay budget leaves room for it (#2409).
            val currentPromptTokens = contextWindowManager.conservativeTokenEstimate((turnGate?.handOffText ?: text)) +
                contextWindowManager.conservativeTokenEstimate(anaphoraContext) +
                ragReserveTokens +
                toolPromptTokens

            if (safeRunIntentTest) {
                requestHistoryReplay("safeRunIntentTest")
            }

            // Rebuilds the native conversation with budgeted history. The mode picks the budget: RARE for rebuilds
            // not caused by the context filling up, TRIGGER for recurring ones, OVERFLOW_RECOVERY after an overflow
            // (#1703, #2409).
            suspend fun rebuildConversationWithHistory(
                mode: ReplayBudgetMode,
                replayReason: String,
                maxHistoryTokens: Int = Int.MAX_VALUE,
                reservedPromptTokens: Int = currentPromptTokens,
            ) {
                // Independent commands (conversation_reset) must NOT see previous independent
                // commands' history — the injected tool calls bias the model toward the
                // previously used tool (#1190).
                val allMessages = when {
                    wasConversationReset || isPersonalMemoryRecall || !historyAllowed(convId, personalAllowed) -> {
                        if (isPersonalMemoryRecall) {
                            Log.d("KernelAI", "ADB_INTENT_TRACE commandId=$commandId personal_memory_history_skipped=true")
                        } else {
                            Log.d("KernelAI", "ADB_INTENT_TRACE commandId=$commandId history_replay_skipped=true")
                        }
                        emptyList()
                    }
                    else -> priorHistory(_messages.value, userMsgId)
                }
                val rawTurns = replayTurns(allMessages)
                // Apply turn-count cap before token-budget selection so both limits are enforced.
                val turns = rawTurns.takeLast(maxTurns)
                if (turns.size < rawTurns.size) {
                    Log.d("KernelAI", "Context truncated (turn limit $maxTurns for ${activeContextWindowSize}t window): kept last ${turns.size} of ${rawTurns.size} turns")
                }
                val baseSystemPrompt = buildSystemPrompt(
                    isFirstReply = isFirstReply,
                    identityTier = effectiveIdentityTier,
                    includeCurrentDateTime = !safeRunIntentTest,
                    includeProfile = !safeRunIntentTest && personalAllowed,
                )
                val fixedPromptTokens = estimateSystemAndToolPromptTokens(baseSystemPrompt)
                val replayBudget = ContextWindowManager.turnReplayBudget(
                    contextWindowSize = activeContextWindowSize,
                    fixedPromptTokens = fixedPromptTokens,
                    currentPromptTokens = reservedPromptTokens,
                    mode = mode,
                )
                val selected = contextWindowManager.selectHistory(turns, minOf(replayBudget, maxHistoryTokens))
                // #2875: the live window starts at the first replayed turn's user message (the last `selected.size` user
                // messages), or at this turn's message when nothing is replayed.
                startLiveWindow(
                    allMessages
                        .filter { it.role == ChatMessage.Role.USER }
                        .takeLast(selected.size)
                        .firstOrNull()?.id ?: userMsgId,
                )
                Log.i("KernelAI", "history_replay_selection reason=$replayReason mode=$mode tier=$effectiveIdentityTier budget=$replayBudget kept=${selected.size} dropped=${rawTurns.size - selected.size} expected_tokens=${selected.sumOf { it.expectedTokens }} counted=${selected.count { it.nativeTokens != null }}")
                // Inject history into the system prompt so Gemma treats it as background context.
                val systemPromptWithHistory = buildSystemPrompt(
                    selected.map { it.user to it.assistant },
                    isFirstReply = isFirstReply,
                    identityTier = effectiveIdentityTier,
                    includeCurrentDateTime = !safeRunIntentTest,
                    includeProfile = !safeRunIntentTest && personalAllowed,
                )
                systemPromptForPrefill = systemPromptWithHistory
                shouldMeasureToolDeclarations = true
                logTurnStage("prompt_reset_start")
                Log.i("KernelAI", "CONV_REBUILD_TRIGGER reason=historyReplay replay_reason=$replayReason")
                deferPromptInstallToFirstTurn = false
                installSystemPrompt(systemPromptWithHistory, personal = personalAllowed)
                logTurnStage("prompt_reset_done")
                if (isLoadSkillAbortProbeFollowUp) {
                    val probeReplayed = systemPromptWithHistory.contains(LOAD_SKILL_ABORT_REPLAY_PROBE_USER_TEXT)
                    val failureReplayed = systemPromptWithHistory.contains(HONEST_ACTION_FAILURE)
                    Log.i(
                        TAG,
                        "debug_load_skill_abort_probe=history_replayed " +
                            "probe=$probeReplayed honest_failure=$failureReplayed",
                    )
                }
                // Re-baseline from the complete system prompt (including selected history), tool
                // declarations, and RAG context before the current user message is sent.
                estimatedTokensUsed = estimateSystemAndToolPromptTokens(systemPromptWithHistory) + effectiveRagTokenCost
                turnsSinceReset = 0
                nativeContextTokens = null
                lastNativeTurnGrowth = null
            }
            // The argument is the blank-response retry's prompt size, or -1 for an overflow rebuild (#2404).
            rebuildForOverflowRecovery = { retryPromptTokens ->
                val blankRetry = retryPromptTokens >= 0
                // The blank-response retry rebuilds with the RARE budget and turn history (#2404). Its reserve covers the retry
                // prompt, so history shrinks before the prompt would be cut.
                rebuildConversationWithHistory(
                    mode = when {
                        blankRetry -> ReplayBudgetMode.RARE
                        overflowRecoveryTrimsHistory -> ReplayBudgetMode.OVERFLOW_RECOVERY
                        else -> ReplayBudgetMode.TRIGGER
                    },
                    replayReason = if (isLeakRetry) "leakedCallRetry" else if (blankRetry) "blankResponseRetry" else "overflowRecovery",
                    reservedPromptTokens = maxOf(currentPromptTokens, retryPromptTokens),
                )
                isLeakRetry = false
                // The rebuild installed the MINIMAL persona on a tool turn: the next turn replays FULL (#1703, #2404). A leak stays known (#3404).
                if (effectiveIdentityTier == IdentityTier.MINIMAL) afterTurnReplayReason = afterTurnReplayReason ?: "minimalReplay"
                // The blank-response retry is sent only if it fits beside the rebuilt conversation (#2404). When it does not, the
                // history shrinks to zero once before the refusal: a zero-history retry may still fit. A refusal is persisted here,
                // so the turn body gains no suspension point.
                if (blankRetry &&
                    ContextWindowManager.promptFitHeadroom(activeContextWindowSize, estimatedTokensUsed, retryPromptTokens) < 0
                ) {
                    rebuildConversationWithHistory(
                        mode = ReplayBudgetMode.RARE,
                        replayReason = "blankResponseRetryShrink",
                        maxHistoryTokens = 0,
                        reservedPromptTokens = maxOf(currentPromptTokens, retryPromptTokens),
                    )
                    requestHistoryReplay("blankResponseRetryShrink")
                }
                if (blankRetry &&
                    ContextWindowManager.promptFitHeadroom(activeContextWindowSize, estimatedTokensUsed, retryPromptTokens) < 0
                ) {
                    logBlankRetryRefused(estimatedTokensUsed)
                    persistHonestActionFailure(null, CONTEXT_TOO_LARGE_REPLY)
                    exitVoiceModeAfterFailure()
                    false
                } else {
                    true
                }
            }
            val seenEpoch = conversationEpochSeen
            if (seenEpoch != null && !needsHistoryReplay && inferenceEngine.conversationEpoch.value != seenEpoch) {
                requestHistoryReplay("externalRebuild")
            }
            if (needsHistoryReplay || proactiveReset || turnCountReset) {
                val replayReason = historyReplayReason ?: if (proactiveReset) "proactiveReset" else "turnCountReset"
                historyReplayReason = null
                rebuildConversationWithHistory(
                    // A same-turn proactive or turn-count reset sizes the replay to the trigger, so the next turn does not
                    // reset again (#1703, F6). RARE would size it to the full window.
                    mode = when {
                        proactiveReset || turnCountReset -> ReplayBudgetMode.TRIGGER
                        replayReason in RARE_REPLAY_REASONS -> ReplayBudgetMode.RARE
                        else -> ReplayBudgetMode.TRIGGER
                    },
                    replayReason = replayReason,
                )
                if (effectiveIdentityTier == IdentityTier.MINIMAL) {
                    // This replay installed the MINIMAL persona on a tool turn; the next turn replays FULL (#1703).
                    afterTurnReplayReason = "minimalReplay"
                }
            } else {
                if (forceMinimalContext) {
                    val minimalSystemPrompt = buildSystemPrompt(
                        isFirstReply = isFirstReply,
                        identityTier = IdentityTier.MINIMAL,
                        includeCurrentDateTime = !safeRunIntentTest,
                        includeProfile = !safeRunIntentTest && personalAllowed,
                    )
                    systemPromptForPrefill = minimalSystemPrompt
                    shouldMeasureToolDeclarations = true
                    installSystemPrompt(minimalSystemPrompt, personal = personalAllowed)
                    estimatedTokensUsed = estimateSystemAndToolPromptTokens(minimalSystemPrompt)
                    afterTurnReplayReason = "forcedMinimal"
                } else if (estimatedTokensUsed == 0) {
                    // First turn after initialization/reset: include the already-installed fixed
                    // prompt in the baseline estimate instead of counting only message text.
                    systemPromptForPrefill = buildSystemPrompt(
                        includeCurrentDateTime = !safeRunIntentTest,
                        includeProfile = !safeRunIntentTest && personalAllowed,
                    )
                    shouldMeasureToolDeclarations = true
                    estimatedTokensUsed = estimateSystemAndToolPromptTokens(systemPromptForPrefill)
                }
            }

            // Recorded straight after the rebuild decision: a rebuild by another job during the RAG call below is then seen
            // on the next turn and replays (#2875, F3).
            recordConversationEpoch()

            // The RAG block runs here, after the replay decision, so its history section sees the live window the rebuild
            // just set (#2875, B3).
            var effectiveRagContext: String
            when {
                isToolQuery -> {
                    effectiveRagContext = ""
                    effectiveRagTokenCost = 0
                }
                preferImmediateContext -> {
                    // Short pronoun follow-ups normally skip RAG to stay anchored to the live
                    // conversation. But a cultural/geographic follow-up ("what are they called in
                    // New Zealand?") needs the NZ corpus, which the bare-pronoun query can't surface
                    // on its own. Resolve the anaphor from the previous user turn and pull ONLY the
                    // small cultural-context block so the prompt stays lean (#kumara recall).
                    if (hasCulturalContextCue((turnGate?.handOffText ?: text)) && !previousUser.isNullOrBlank()) {
                        val resolvedQuery = "${previousUser.take(120)} ${turnGate?.handOffText ?: text}"
                        effectiveRagContext = ragRepository.getCulturalContext(query = resolvedQuery)
                        effectiveRagTokenCost = contextWindowManager.estimateTokens(effectiveRagContext)
                    } else {
                        effectiveRagContext = ""
                        effectiveRagTokenCost = 0
                    }
                }
                else -> {
                    effectiveRagContext = if (!personalAllowed) "" else ragRepository.getRelevantContext(
                        query = (turnGate?.handOffText ?: text),
                        conversationId = convId,
                        maxTokens = ContextWindowManager.episodicBudget(activeContextWindowSize),
                        excludeMessageIds = liveWindowMessageIds(),
                    )
                    if (jandalPersona.currentPersonaMode != PersonaMode.BORING) {
                        val nzMentions = buildNzTermMentionBlock((turnGate?.handOffText ?: text), jandalPersona.nzTruths, effectiveRagContext)
                        if (nzMentions.isNotBlank()) {
                            effectiveRagContext = listOf(effectiveRagContext, nzMentions)
                                .filter { it.isNotBlank() }
                                .joinToString("\n")
                        }
                    }
                    effectiveRagTokenCost = contextWindowManager.estimateTokens(effectiveRagContext)
                }
            }

            estimatedTokensUsed += effectiveRagTokenCost
            lastRagTokenCost = effectiveRagTokenCost
            logTurnStage("rag_done")

            prompt = composePrompt(effectiveRagContext, anaphoraContext, includeToolUseRules, includeToolUseRules)
            // Pre-send window check (#2410). The fixed prompt, the prompt this turn sends and the reply reserve must fit the
            // window before generation starts. Shrink order: replayed history, RAG, anaphora, tool-use rules, then the short
            // tool instruction. A turn that still does not fit is refused with a specific reply. The user's text is never cut.
            // A separate function keeps this out of the turn body's JVM method (64 KB limit).
            suspend fun runPreSendWindowCheck(): Boolean {
                var sentAnaphora = anaphoraContext
                var sentToolRules = includeToolUseRules
                var sentToolInstruction = includeToolUseRules
                var historyShrunk = false
                val dropped = mutableListOf<String>()
                // The app estimate, the same estimator as estimatedTokensUsed and the load_skill budget (#2410).
                fun sentPromptTokens(): Int = contextWindowManager.estimateTokens(
                    composePrompt(
                        ragText = "",
                        anaphoraText = sentAnaphora,
                        includeToolRules = sentToolRules,
                        includeToolInstruction = sentToolInstruction,
                    ),
                )
                // The native continuation probe does not send its prompt, so the budget excludes it here too.
                fun fitsWindow(): Boolean = ContextWindowManager.promptFitHeadroom(
                    windowSize = activeContextWindowSize,
                    fixedPromptTokens = estimatedTokensUsed,
                    promptTokens = if (loadSkillNativeContinuationProbe) 0 else sentPromptTokens(),
                ) >= 0
                suspend fun fixedPromptWithoutHistory(): Int = estimateSystemAndToolPromptTokens(
                    buildSystemPrompt(
                        isFirstReply = isFirstReply,
                        identityTier = effectiveIdentityTier,
                        includeCurrentDateTime = !safeRunIntentTest,
                        includeProfile = !safeRunIntentTest && personalAllowed,
                    ),
                )
                if (!fitsWindow() && priorMessages.isNotEmpty()) {
                    // The smallest replay worth keeping is MIN_REPLAY_HISTORY_TOKENS. When the fixed prompt plus that floor
                    // cannot fit beside the prompt, a floor-sized rebuild cannot fit either: go straight to zero history (L3).
                    val floorFits = ContextWindowManager.promptFitHeadroom(
                        windowSize = activeContextWindowSize,
                        fixedPromptTokens = fixedPromptWithoutHistory() + ContextWindowManager.MIN_REPLAY_HISTORY_TOKENS,
                        promptTokens = sentPromptTokens(),
                    ) >= 0
                    if (floorFits) rebuildConversationWithHistory(ReplayBudgetMode.TRIGGER, "preSendShrink")
                    if (!floorFits || !fitsWindow()) {
                        rebuildConversationWithHistory(ReplayBudgetMode.TRIGGER, "preSendShrink", maxHistoryTokens = 0)
                    }
                    historyShrunk = true
                    recordConversationEpoch()
                    if (effectiveIdentityTier == IdentityTier.MINIMAL) afterTurnReplayReason = "minimalReplay"
                }
                if (!fitsWindow() && effectiveRagContext.isNotEmpty()) {
                    // The RAG block is counted in estimatedTokensUsed, so it leaves the fixed budget with the prompt.
                    estimatedTokensUsed = (estimatedTokensUsed - effectiveRagTokenCost).coerceAtLeast(0)
                    effectiveRagTokenCost = 0
                    effectiveRagContext = ""
                    dropped.add("rag")
                }
                if (!fitsWindow() && sentAnaphora.isNotEmpty()) {
                    sentAnaphora = ""
                    dropped.add("anaphora")
                }
                if (!fitsWindow() && sentToolRules) {
                    sentToolRules = false
                    dropped.add("tool_rules")
                }
                if (!fitsWindow() && sentToolInstruction) {
                    sentToolInstruction = false
                    dropped.add("tool_instruction")
                }
                if (historyShrunk || dropped.isNotEmpty()) {
                    Log.i(
                        "KernelAI",
                        "pre_send_shrink dropped=${dropped.joinToString("|").ifEmpty { "none" }} history_shrunk=$historyShrunk",
                    )
                }
                if (!fitsWindow()) {
                    // Refused. If the fixed instructions alone do not fit beside the reply reserve, the window is too small and the
                    // reply says so (M2). Otherwise the message itself is too long for the room the instructions leave.
                    val windowTooSmall = ContextWindowManager.promptFitHeadroom(
                        windowSize = activeContextWindowSize,
                        fixedPromptTokens = fixedPromptWithoutHistory(),
                        promptTokens = 0,
                    ) < 0
                    Log.w(
                        "KernelAI",
                        "pre_send_window_refused window=$activeContextWindowSize fixed=$estimatedTokensUsed " +
                            "prompt=${sentPromptTokens()} reason=${if (windowTooSmall) "window_too_small" else "text_too_long"}",
                    )
                    persistHonestActionFailure(
                        null,
                        if (windowTooSmall) CONTEXT_WINDOW_TOO_SMALL_REPLY else CONTEXT_TOO_LARGE_REPLY,
                    )
                    exitVoiceModeAfterFailure()
                    afterTurnReplayReason?.let { requestHistoryReplay(it) }
                    // The shrink rebuilt the chat with less history than it had. The next turn replays history again (M4).
                    if (historyShrunk) requestHistoryReplay("preSendRefused")
                    return false
                }
                prompt = composePrompt(effectiveRagContext, sentAnaphora, sentToolRules, sentToolInstruction)
                gatedPromptTokens = sentPromptTokens()
                return true
            }
            // Before the check, because a refused turn has a reply too (#3162).
            askedSaveReport = null
            turnClaims = null
            kernelAIToolSet.resetTurnState(
                userMessage = text,
                previousUserMessage = previousUserMessageBefore(text),
                previousAssistantReply = previousAssistantReplyBefore(assistantMsgId),
                calendarRequestConfirmed = turnCalendarConfirmed,
                codesToldUnasked = if (safeRunIntentTest) emptySet() else codesToldFor(text, modelText),
                codesUntilSave = saysYesToCodeLine(text),
                savedBefore = turnGate?.savedMemory,
            )
            if (!runPreSendWindowCheck()) return@launch

            } finally {
                // Reset the loading spinner on every exit path from the pre-inference block —
                // skill early-returns, model-not-ready bail-outs, and the normal fall-through.
                _isLoadingModel.value = false
            }
            var incompleteChainContinuationPending = false

            // Debug load_skill abort probe follow-up, run from the turn's finally. A separate function keeps the turn
            // body within the JVM method limit (#2410).
            fun finishLoadSkillAbortProbe(loadSkillResultAborted: Boolean) {
                if (!loadSkillAbortProbe || !loadSkillAbortProbeFailurePersisted) return
                Log.i(TAG, "debug_load_skill_abort_probe=honest_failure_persisted")
                val canInjectFollowUp = loadSkillResultAborted &&
                    needsHistoryReplay &&
                    conversationId == convId &&
                    inferenceEngine.isReady.value &&
                    _inputText.value.isBlank()
                if (canInjectFollowUp) {
                    pendingLoadSkillAbortProbeFollowUpConversationId = convId
                    replaceInputText(LOAD_SKILL_ABORT_REPLAY_PROBE_FOLLOW_UP)
                    Log.i(TAG, "debug_load_skill_abort_probe=follow_up_injected same_conversation=true")
                    sendMessage()
                } else {
                    pendingLoadSkillAbortProbeFollowUpConversationId = null
                    Log.w(
                        TAG,
                        "debug_load_skill_abort_probe=follow_up_not_injected " +
                            "aborted=$loadSkillResultAborted replay_pending=$needsHistoryReplay " +
                            "same_conversation=${conversationId == convId} " +
                            "engine_ready=${inferenceEngine.isReady.value} " +
                            "input_empty=${_inputText.value.isBlank()}",
                    )
                }
            }

            var safeModelTestScope: AutoCloseable? = null
            try {
                if (safeRunIntentTest || isLoadSkillAbortProbeFollowUp) {
                    safeModelTestScope = kernelAIToolSet.beginSafeModelTestSandbox()
                }
                // #2864: a data-change request, or a yes to an honest offer the assistant made last turn.
                val previousReply = _messages.value.lastOrNull { it.role == ChatMessage.Role.ASSISTANT && it.id != assistantMsgId }?.content
                val dataChangeTurn = userAskedForDataChange(modelText, previousReply) || changeTakenBack
                // #3040: the model cannot forget, so a request to forget that reaches it is never answered with "forgotten".
                val previousRequest = _messages.value.filter { it.role == ChatMessage.Role.USER }.dropLast(1).lastOrNull()?.content
                val forgetTurn = forgetAsked(text, previousReply, previousRequest)
                val claims = startClaimChecks(text, previousReply, dataChangeTurn, forgetTurn, turnGate, removalsBefore)
                hallucinationRetryAttempted = false
                var rawToolCallRetryAttempted = false
                var systemOnlyToolRetryAttempted = false
                var blankResponseRetryAttempted = false
                var incompleteChainRetryAttempted = false
                var preservedThinkingText: String? = null
                var currentPrompt = prompt
                var needsHallucinationRetry = false
                var overflowRecoveryAttempted = false
                var overflowRecoveryPending = false
                // Native tokens the conversation holds after the last pass, or null when no pass has run since the last rebuild
                // (#2410, M1). Retry passes are gated on this, not on the stale pre-send estimate.
                var conversationTokens: Int? = null
                // A retry is sent only if its full prompt fits beside the conversation as it now stands (#2410, M1).
                fun retryFitsWindow(retryPrompt: String): Boolean = ContextWindowManager.promptFitHeadroom(
                    windowSize = activeContextWindowSize,
                    fixedPromptTokens = conversationTokens ?: estimatedTokensUsed,
                    promptTokens = contextWindowManager.estimateTokens(retryPrompt),
                ) >= 0
                suspend fun handleIncompleteToolChain(
                    fullContent: String,
                    thinking: String?,
                    toolSequenceAlreadyLogged: Boolean,
                ) {
                    if (!toolSequenceAlreadyLogged) kernelAIToolSet.logToolSequence()
                    localToolDiagnosticCapture.recordGenerationAttempt(fullContent, accumulatedThinking)
                    if (!incompleteChainRetryAttempted && retryFitsWindow(INCOMPLETE_CHAIN_CORRECTION + "\n\n" + prompt)) {
                        incompleteChainRetryAttempted = true
                        incompleteChainContinuationPending = true
                        Log.w("KernelAI", "incomplete_tool_chain_retry_attempted")
                        needsHallucinationRetry = true
                        currentPrompt = INCOMPLETE_CHAIN_CORRECTION + "\n\n" + prompt
                        accumulatedContent = StringBuilder()
                        terminalToolStartOffset = -1
                        accumulatedThinking = StringBuilder()
                        activeStreamingContent = accumulatedContent
                        activeStreamingThinking = accumulatedThinking
                        if (thinking != null) preservedThinkingText = thinking
                        restartBubble(assistantMsgId)
                    } else {
                        if (!incompleteChainRetryAttempted) Log.w("KernelAI", "incomplete_tool_chain_retry_skipped_window")
                        Log.w("KernelAI", "incomplete_tool_chain_retry_failed")
                        persistHonestActionFailure(thinking)
                        needsHallucinationRetry = false
                    }
                }

            openReply(assistantMsgId)
            var debugGenerationAttempt = 0
            var generationPasses = 0
            do {
                if (++generationPasses > 1) {
                    if (callClaims.opening.isEmpty()) voicePresynthesis.retry()
                    streamedClaims.restart()
                }
                val debugGenerationId = if (BuildConfig.DEBUG) {
                    "$commandId-g${++debugGenerationAttempt}"
                } else {
                    null
                }
                needsHallucinationRetry = false
                if (overflowRecoveryPending) {
                    overflowRecoveryPending = false
                    conversationTokens = null
                    // A blank-response retry rebuild is the one that follows a blank pass or a leaked call (#3404), not an overflow (see overflowRecoveryTrimsHistory).
                    val blankRetry = (blankResponseRetryAttempted || rawToolCallRetryAttempted) && !overflowRecoveryTrimsHistory
                    val retryFits = rebuildForOverflowRecovery?.invoke(
                        if (blankRetry) contextWindowManager.estimateTokens(currentPrompt) else -1,
                    ) ?: true
                    recordConversationEpoch()
                    // A Stop tapped while the rebuild ran ends the turn without the retry (#2409). A refused blank retry ends it too.
                    if (turnCancellationRequest.get() || !retryFits) break
                }
                kernelAIToolSet.resetAttemptState()
                var generationResultReceived = false
                var generationErrored = false
                // The native conversation before this pass: the last pass's end, or the app estimate after a rebuild (#2410, M1).
                val passFixedTokens = conversationTokens ?: estimatedTokensUsed
                // The first pass sends the gated prompt. Later passes send the full retry prompt, which carries a correction prefix.
                val passPromptTokens = if (generationPasses == 1) {
                    gatedPromptTokens
                } else {
                    contextWindowManager.estimateTokens(currentPrompt)
                }
                // Tokens the conversation holds after this pass: the engine's count, else the estimate of what the pass added.
                fun conversationAfterPass(nativeCount: Int?, fullText: String, thinkingText: String?): Int =
                    nativeCount ?: (
                        passFixedTokens + passPromptTokens +
                            contextWindowManager.estimateTokens(fullText) +
                            contextWindowManager.estimateTokens(thinkingText.orEmpty())
                        )
                // The load_skill result budget is the same headroom the pre-send check uses (#2410).
                val loadSkillToolResultTokenBudget = if (loadSkillAbortProbe) {
                    0
                } else {
                    ContextWindowManager.promptFitHeadroom(
                        windowSize = activeContextWindowSize,
                        fixedPromptTokens = passFixedTokens,
                        promptTokens = if (loadSkillNativeContinuationProbe) 0 else passPromptTokens,
                    ).coerceAtLeast(0)
                }
                if (BuildConfig.DEBUG) {
                    logGenerationContextBudget(
                        debugGenerationId.orEmpty(), debugGenerationAttempt, passFixedTokens, passPromptTokens, loadSkillToolResultTokenBudget,
                    )
                }
                kernelAIToolSet.setLoadSkillToolResultTokenBudget(
                    loadSkillToolResultTokenBudget,
                    abortContinuation = inferenceEngine::abortGenerationBeforeToolContinuation,
                )

                if (isLoadSkillAbortProbeFollowUp) {
                    Log.i(TAG, "debug_load_skill_abort_probe=follow_up_generation sandbox=active")
                }

            logTurnStage("generate_called")
            JandalEvents.record("generation", "stage", "stage" to GenerationStage.START)
            var firstTokenLogged = false
            var firstThinkingTextLogged = false
            // Thinking has no output cap and shares the window with the visible reply (#2419). Any retry pass in this turn (the
            // blank-response retry or the overflow-recovery replay) must produce text, so it runs with thinking off. A pass with
            // less room is capped to a budget that fits it, and off only below the minimum budget (#2884).
            val thinkingPlanForPass = thinkingPlanForPass(
                blankRetry = blankResponseRetryAttempted || overflowRecoveryAttempted,
                fixedTokens = passFixedTokens,
                promptTokens = passPromptTokens,
            )
            val thinkingOffForPass = thinkingPlanForPass.choice == ThinkingChoice.OFF
            // Built outside this coroutine body, which is at the JVM method-size limit.
            val generation = passGeneration(
                prompt = currentPrompt,
                debugGenerationId = debugGenerationId,
                abortProbe = loadSkillAbortProbe,
                continuationProbe = loadSkillNativeContinuationProbe,
                thinkingPlan = thinkingPlanForPass,
                finalRetry = blankResponseRetryAttempted || overflowRecoveryAttempted,
                turnGate = turnGate,
                memorySourceIds = memorySourceIds,
            )
            // END is recorded however the flow ends: normal, error or cancel (#2389).
            // A completion at the window before any token means the prefill overflowed: retry (#1703, M3). After a streamed
            // token the reply already reached the user, so the Complete branch keeps it with a notice (#1703, N9).
            generation.map { result ->
                val completedTokens = (result as? GenerationResult.Complete)?.contextTokenCount
                if (completedTokens != null && completedTokens >= activeContextWindowSize && !firstTokenLogged) {
                    throw ContextOverflowException(
                        "Completed at $completedTokens tokens on a $activeContextWindowSize-token window",
                    )
                }
                result
            }.onCompletion { cause ->
                val outcome = when {
                    cause is CancellationException -> GenerationOutcome.CANCELLED
                    cause != null || generationErrored -> GenerationOutcome.ERROR
                    turnCancellationRequest.get() -> GenerationOutcome.CANCELLED
                    else -> GenerationOutcome.COMPLETE
                }
                JandalEvents.record("generation", "stage", "stage" to GenerationStage.END, "outcome" to outcome)
            }.catch { cause ->
                // One retry on a rebuilt shorter history after a prefill overflow, or after a GPU failure before any
                // output (#2409, #1703 M4). Nothing streamed and no tool ran, so the retry cannot duplicate output.
                // A background start the OS refused never ran the model, so there is nothing to retry (#1703, N7).
                val retryable = cause !is BackgroundStartRefusedException &&
                    (cause is ContextOverflowException || (cause is InferenceException && inferenceEngine.activeBackend.value == BackendType.GPU))
                if (!retryable || overflowRecoveryAttempted || firstTokenLogged || kernelAIToolSet.wasToolCalled()) {
                    throw cause
                }
                overflowRecoveryAttempted = true
                overflowRecoveryTrimsHistory = cause is ContextOverflowException
                overflowRecoveryPending = true
                // Thinking streamed by the failed attempt is not part of the retry's reply (#1703, N8).
                accumulatedThinking = StringBuilder()
                activeStreamingThinking = accumulatedThinking
                _messages.update { msgs ->
                    msgs.map { msg -> if (msg.id == assistantMsgId) msg.copy(thinkingText = null) else msg }
                }
                Log.w("KernelAI", "generation_retry_scheduled")
            }.collect { result ->
                    when (result) {
                        is GenerationResult.Token -> {
                            if (!firstTokenLogged) {
                                logTurnStage("first_token")
                                JandalEvents.record("generation", "stage", "stage" to GenerationStage.FIRST_TOKEN)
                            }
                            if (terminalToolStartOffset < 0 && kernelAIToolSet.terminalToolCalledInCurrentAttempt()) {
                                terminalToolStartOffset = accumulatedContent.length
                            }
                            accumulatedContent.append(result.text)
                            // #3187: a claim of a call is not shown or spoken.
                            val streamed = accumulatedContent.toString()
                            val checkedStream = callClaims.onScreen(streamedClaims.shown(withoutStreamedLeaks(streamed)))
                            if (!handoffAckMayBePlaying) voicePresynthesis.onStreamedText(
                                text = checkedStream + callClaims.voiceEnd,
                                eligible = pendingVoiceReply && autoSpeakEnabled && !suppressVoiceOutputForCurrentResponse && !isToolQueryForTurn && !clockAskedAndNotSet(text) && !kernelAIToolSet.timerLengthPendingInTurn() && !kernelAIToolSet.codeRefusedInTurn() &&
                                    // The calendar line can come before the first sentence, which would then be heard twice (#3178).
                                    !kernelAIToolSet.calendarOfferedNotMade(),
                                toolCalled = toolTouchedReply() && !onlyRefusedInDanger(),
                            )
                            // #2583: a streamed raw call keeps the bubble in its working state. The shape-only check runs on
                            // every turn (#2609); the full check only on tool turns. After a terminal tool call only the
                            // shape is checked, so a source line does not blank the reply (#2589).
                            val streamedAfterTool = if (terminalToolStartOffset in 0..streamed.length) {
                                streamed.substring(terminalToolStartOffset)
                            } else {
                                null
                            }
                            val rawStreamed = if (streamedAfterTool != null) {
                                if (isToolQueryForTurn) {
                                    looksLikeToolCallShape(streamedAfterTool)
                                } else {
                                    looksLikeUnambiguousToolCall(streamedAfterTool)
                                }
                            } else if (isToolQueryForTurn) {
                                looksLikeRawToolCall(streamed)
                            } else {
                                looksLikeUnambiguousToolCall(streamed) || looksLikeUnfinishedCallLine(streamed)
                            }
                            // #3178: text after a hint for the model is shown only once a tool succeeds, so no false claim flashes.
                            val showStreamed = when {
                                rawStreamed || kernelAIToolSet.terminalToolIsModelHint() || endsInQuestion() -> ""
                                // #3178: the app's text or the question for permission takes the place of these words.
                                kernelAIToolSet.calendarCreateRefusedThisTurn() || kernelAIToolSet.terminalToolCapabilityRequiredInCurrentAttempt() != null -> ""
                                // #3167: no claim is seen while it is written.
                                turnGate?.besideCommand == true || (turnGate != null && kernelAIToolSet.gateRefusalsInTurn().isNotEmpty()) -> RefusedCallReply.wholeSentences(withoutStreamedLeaks(streamed)).let { shown ->
                                    replyBesideRefusal(shown, turnGate).takeIf { it != shown } ?: RefusedCallReply.withoutClaims(shown)
                                }
                                else -> checkedStream
                            }
                            // #3162: after a refused code the reply may claim a save. What is shown already stays, and the rest comes when it is checked.
                            val holdsBack = showStreamed.isNotEmpty() && kernelAIToolSet.codeRefusedInTurn()
                            _messages.update { msgs ->
                                msgs.map { msg ->
                                    if (msg.id == assistantMsgId && !holdsBack) {
                                        msg.copy(content = callClaims.first(timerOnScreen(showStreamed)))
                                    } else msg
                                }
                            }
                            if (!firstTokenLogged) {
                                firstTokenLogged = true
                                logTurnStage("first_ui_update")
                            }
                        }

                        is GenerationResult.Thinking -> {
                            if (!firstThinkingTextLogged && result.text.isNotBlank()) {
                                logTurnStage("first_thinking_text")
                                firstThinkingTextLogged = true
                            }
                            accumulatedThinking.append(result.text)
                            _messages.update { msgs ->
                                msgs.map { msg ->
                                    if (msg.id == assistantMsgId) {
                                        msg.copy(thinkingText = accumulatedThinking.toString())
                                    } else msg
                                }
                            }
                        }

                      is GenerationResult.Complete -> {
                            generationResultReceived = true
                            val shouldCalibrateToolDeclarations = shouldMeasureToolDeclarations
                            if (shouldCalibrateToolDeclarations) shouldMeasureToolDeclarations = false
                            // A reply that reached the window after streaming keeps its text and is flagged for the UI only; the next turn rebuilds (N9, F7).
                            val cutAtWindow = result.contextTokenCount?.let { it >= activeContextWindowSize } == true
                            if (cutAtWindow) requestHistoryReplay("completionAtWindow")
                            // A pass cut after visible text keeps its partial reply. The retry note is a UI-only flag on the
                            // message, so it is never saved, indexed, replayed or spoken (#2595, review M1).
                            val cutAfterText = result.interruptedAfterText
                            if (cutAfterText) Log.w("KernelAI", "pass_idle_after_text: partial reply kept with a retry note")
                            val written = accumulatedContent.toString()
                            // A call in text on a tool turn, or on its own line, gets its retry first.
                            val withoutLeak = withoutLeaks(written, text, withCalls = !isToolQueryForTurn && !looksLikeUnambiguousToolCall(written))
                            // The engine's history still holds the leak, and the model would copy it (#3208).
                            if (withoutLeak != written) {
                                afterTurnReplayReason = "leakedText"
                                if (terminalToolStartOffset in 0..written.length) {
                                    terminalToolStartOffset = withoutLeakedNotes(written.substring(0, terminalToolStartOffset)).length.coerceAtMost(withoutLeak.length)
                                }
                            }
                            val streamedReply = withoutRepeatedSave(withoutLeak, turnGate).let {
                                // A call in text form that is still in the reply is handled in tryExecuteToolCall.
                                if (looksLikeUnambiguousToolCall(it)) it else replyBesideRefusal(it, turnGate)
                            }
                            // #2452: after a refused save, the reply loses the model's claims of a save and keeps its answer.
                            // #3135: a fact the user asked to keep is saved here when the model did not call the tool.
                            val fullContent = if (safeRunIntentTest || isLoadSkillAbortProbeFollowUp) {
                                honestAboutSaves(streamedReply)
                            } else {
                                // A turn with a held clock call ends here, so a blank reply is its last one (#3141).
                                honestAboutAllSaves(streamedReply, turnGate?.handOffText ?: text, convId, blankResponseRetryAttempted || endsInQuestion())
                            }
                            // The engine's history still holds a claim that was taken out (#3167).
                            if (kernelAIToolSet.gateRefusalsInTurn().isNotEmpty() && streamedReply != withoutLeak) afterTurnReplayReason = "unexecutedClaimReplaced"
                            if (fullContent !== streamedReply) {
                                terminalToolStartOffset = 0
                                afterTurnReplayReason = "refusedSaveClaimReplaced"
                            }
                            if ((toolTouchedReply() && !onlyRefusedInDanger()) || askedSaveReport != null) voicePresynthesis.discard()
                            val thinking = accumulatedThinking.toString().takeIf { it.isNotBlank() }
                                ?: preservedThinkingText
                            conversationTokens = conversationAfterPass(result.contextTokenCount, fullContent, thinking)
                            kernelAIToolSet.logToolSequence()
                            // #2673: a held or refused call ends the turn with the gate's own text. Calibration, voice discard
                            // and token accounting above still run first (review L2).
                            if (endHeldTurn(convId, assistantMsgId, withoutFalseRemoval(callClaims.whole(fullContent), claims))) return@collect
                            Log.d("KernelAI", "thinking_save: thinkingLen=${thinking?.length ?: 0}, contentLen=${fullContent.length}")
                            if (!kernelAIToolSet.terminalToolCalledInCurrentAttempt() &&
                                (kernelAIToolSet.loadSkillResultAbortedInCurrentAttempt() ||
                                    (kernelAIToolSet.loadSkillCalledInCurrentAttempt() &&
                                        kernelAIToolSet.loadSkillFailedInCurrentAttempt()))
                            ) {
                                localToolDiagnosticCapture.recordGenerationAttempt(fullContent, accumulatedThinking)
                                Log.w(
                                    "KernelAI",
                                    if (kernelAIToolSet.loadSkillResultAbortedInCurrentAttempt()) {
                                        "load_skill_tool_result_context_abort"
                                    } else {
                                        "load_skill_failed"
                                    },
                                )
                                persistHonestActionFailure(thinking)
                                return@collect
                            }
                            // In normal turns, a successful skill load must be followed by an
                            // executable tool. The DEBUG continuation probe validates transport only.
                            if (!loadSkillNativeContinuationProbe &&
                                kernelAIToolSet.loadSkillSucceededInCurrentAttempt() &&
                                !kernelAIToolSet.terminalToolCalledInCurrentAttempt()
                            ) {
                                handleIncompleteToolChain(fullContent, thinking, toolSequenceAlreadyLogged = true)
                                return@collect
                            }

                            // After the incomplete-chain retry was attempted and the result still
                            // has no terminal tool, fail honestly — skip all other retry guards.
                            if (incompleteChainRetryAttempted &&
                                !kernelAIToolSet.terminalToolCalledInCurrentAttempt() &&
                                !kernelAIToolSet.saveFailedInTurn()
                            ) {
                                localToolDiagnosticCapture.recordGenerationAttempt(fullContent, accumulatedThinking)
                                Log.w("KernelAI", "incomplete_tool_chain_retry_failed")
                                persistHonestActionFailure(thinking)
                                needsHallucinationRetry = false
                                return@collect
                            }

                            // Guard: LiteRT occasionally produces 0 tokens (TTFT=-1ms) when the model
                            // generates an immediate EOS — often triggered by an unusual RAG injection
                            // creating a token pattern where EOS is most likely. LiteRT then
                            // self-heals by resetting the session (#841).
                            // Retry once without RAG context (stripped prompt) before showing fallback.
                            // A DirectReply already supplies the visible answer (its card text); the model's
                            // text after the tool response is not shown. Do not mistake an empty follow-up for an immediate EOS.
                            val completedDirectReplyHasContent =
                                kernelAIToolSet.terminalToolCalledInCurrentAttempt() &&
                                    kernelAIToolSet.terminalToolSucceededInCurrentAttempt() &&
                                    kernelAIToolSet.terminalToolWasDirectReply() &&
                                    !kernelAIToolSet.terminalToolResult().isNullOrBlank()
                            if (fullContent.isBlank() && !completedDirectReplyHasContent) {
                                // A thinking-only turn still ends with a native count. Log it here: the path returns before
                                // recordTurnContextTokens (#2419). The estimates split thinking from the visible reply.
                                logBlankTurnContext(result.contextTokenCount, passPromptTokens, accumulatedThinking.toString(), thinkingOffForPass)
                                localToolDiagnosticCapture.recordGenerationAttempt(fullContent, accumulatedThinking)
                                val blankRetryPrompt = buildString {
                                    if (systemContext != null) append("$systemContext\n\n")
                                    if (kernelAIToolSet.calendarCreateRefusedThisTurn()) append("$CALENDAR_REFUSAL_RETRY_CORRECTION\n\n")
                                    if (kernelAIToolSet.gateRefusalsInTurn().isNotEmpty()) append("$GATE_REFUSAL_RETRY_CORRECTION\n\n")
                                    append((turnGate?.handOffText ?: text))
                                }
                                // The retry runs on a conversation rebuilt with turn history (#2404), so it keeps the earlier turns.
                                // Its prompt is the system context plus the text, and the rebuild gate checks it against the
                                // rebuilt size before the retry is sent.
                                // A tool already ran in this turn: a retry could run it again, so show the fallback (#2419).
                                if (!blankResponseRetryAttempted &&
                                    (!kernelAIToolSet.wasToolCalled() ||
                                        // #3053, #3167: after a refused call, a retry runs only when no action ran this turn (never repeat it).
                                        ((kernelAIToolSet.calendarCreateRefusedThisTurn() ||
                                            kernelAIToolSet.gateRefusalsInTurn().isNotEmpty()) &&
                                            !kernelAIToolSet.actionRanInTurn()))
                                ) {
                                    blankResponseRetryAttempted = true
                                    // Preserve thinking from first attempt — the retry runs without RAG
                                    // and may produce no thinking tokens, which would overwrite a valid
                                    // chain-of-thought with an empty string.
                                    if (thinking != null) preservedThinkingText = thinking
                                    Log.w("KernelAI", "blank_response_guard: 0 tokens — retrying without RAG context")
                                    currentPrompt = blankRetryPrompt
                                    accumulatedContent = StringBuilder()
                                    terminalToolStartOffset = -1
                                    accumulatedThinking = StringBuilder()
                                    activeStreamingContent = accumulatedContent
                                    activeStreamingThinking = accumulatedThinking
                                    restartBubble(assistantMsgId)
                                    needsHallucinationRetry = true
                                    // The next pass rebuilds the conversation with turn history, then gates the retry on the rebuilt
                                    // size (#2404). Only this blank arms the rebuild, not a later retry on the same turn.
                                    overflowRecoveryPending = true
                                } else {
                                    // An action tool succeeded: its own confirmation is a clearer reply than the generic fallback (#2473).
                                    // Read-only tools never reach here, so their instructions are never shown.
                                    val actionConfirmation = kernelAIToolSet.actionSuccessTextInCurrentAttempt()?.takeIf { it.isNotBlank() }
                                    // The terminal tool's access need or failure message (#3120). Shown after any earlier success (#2473).
                                    val lastToolReply = blankReplyForLastTool(kernelAIToolSet)
                                    // A read tool's visible result (#2595): shown instead of the fallback when the pass is cut after it ran.
                                    val readResult = if (actionConfirmation == null && lastToolReply == null) {
                                        kernelAIToolSet.readToolVisibleResultInTurn()?.takeIf { it.text.isNotBlank() }
                                    } else {
                                        null
                                    }
                                    val toolConfirmation = listOfNotNull(actionConfirmation, lastToolReply?.second)
                                        .joinToString("\n").takeIf { it.isNotEmpty() } ?: readResult?.text
                                    logBlankFallback(
                                        afterToolWithoutRetry = !blankResponseRetryAttempted,
                                        toolConfirmationShown = toolConfirmation != null,
                                        lastToolCase = lastToolReply?.first,
                                    )
                                    // #3053: a refused calendar create with no reply gets the honest "nothing was added" text.
                                    val fallback = finalReplyText(withSaveReport("", toolConfirmation ?: calendarRefusalFallback()
                                        ?: replyWithoutText(turnGate) ?: if (afterTurnReplayReason == "leakedText") replyWithoutWords(text, claims) else blankReplyText()), isModelText = false)
                                    // Voice hears the tool's spoken summary, never the visible "✓ Saved: …" text; silence when it has none.
                                    // A read result is spoken without its source URL (#2595).
                                    val spokenFallback = when {
                                        actionConfirmation != null -> listOfNotNull(
                                            kernelAIToolSet.actionSuccessSpokenTextInCurrentAttempt()?.takeIf { it.isNotBlank() },
                                            lastToolReply?.second,
                                        ).joinToString(" ")
                                        lastToolReply != null -> lastToolReply.second
                                        readResult != null -> readResult.spokenText
                                        else -> fallback
                                    }
                                    _messages.update { msgs ->
                                        msgs.map {
                                            if (it.id == assistantMsgId) it.copy(content = fallback, isStreaming = false) else it
                                        }
                                    }
                                    if (!safeRunIntentTest) {
                                        val savedId = storeReply(
                                            convId, fallback, thinking,
                                            toolCallJson = if (toolConfirmation != null) terminalToolCallInfo()?.toVisibleToolCallInfo()?.toJsonString() else null,
                                            messageId = assistantMsgId,
                                        )
                                        markReplyIfForgotDuringTurn(savedId)
                                        leaveOutOfIndex(savedId)
                                    }
                                    // Index the user message so this exchange isn't silently orphaned
                                    // from semantic search — only the fallback assistant text is skipped.
                                    if (savedUserMsgId.isNotBlank() && !isLoadSkillAbortProbeFollowUp) {
                                        indexForRag(savedUserMsgId, convId, (turnGate?.indexText ?: text))
                                    }
                                    finalizeVoicePlaybackForResponse(spokenWithSaveReport(fallback, spokenFallback))
                                    // The blank path returns before the model-turn calendar request, so open the prompt here (#3120).
                                    if (lastToolReply?.first == BlankToolReplyCase.ACCESS) {
                                        kernelAIToolSet.terminalToolCapabilityRequiredInCurrentAttempt()?.let { openCalendarPromptForBlankTurn(it) }
                                    }
                                    // Clear streaming tracking — mirrors the normal Complete path.
                                    activeStreamingMsgId = null
                                    activeStreamingPersistenceDisabled = false
                                    activeStreamingContent = StringBuilder()
                                }
                                return@collect
                            }

                            // With native SDK tool calling, tool execution happens
                            // transparently during generate() — the SDK calls our @Tool
                            // methods and feeds results back to the model. Check if any
                            // tool was invoked this turn for UI metadata.
                            val nativeToolCall = terminalToolCallInfo()
                            if (incompleteChainRetryAttempted &&
                                kernelAIToolSet.terminalToolCalledInCurrentAttempt()
                            ) {
                                Log.d("KernelAI", "incomplete_tool_chain_retry_succeeded")
                            }
                            // E2E marker: native SDK tool call
                            if (nativeToolCall != null) {
                                Log.d(
                                    "KernelAI",
                                    "llm_tools_native_tool: tool=${UnknownIntentReplies.loggableName(nativeToolCall.skillName)} requestLen=${nativeToolCall.requestJson.length}" + (if (DebugVerboseLog.active()) " request=${nativeToolCall.requestJson}" else ""),
                                )
                            kernelAIToolSet.lastToolCapabilityRequired()?.let {
                                modelTurnCalendarRequest = ModelTurnCalendarRequest(it, pendingVoiceReply)
                            }
                            // E2E marker: native SDK skill result
                            val nativeResultMode = when {
                                !nativeToolCall.isSuccess -> "failure"
                                kernelAIToolSet.terminalToolWasDirectReply() -> "direct_reply"
                                else -> "success"
                            }
                            Log.d(
                                "KernelAI",
                                "llm_tools_skill_result: tool=${UnknownIntentReplies.loggableName(nativeToolCall.skillName)} mode=$nativeResultMode success=${nativeToolCall.isSuccess}",
                            )
                            }
                            // E2E marker: legacy fallback tool call
                            val toolCallResult = if (nativeToolCall == null) {
                                Log.d(
                                    "KernelAI",
                                    "llm_tools_legacy_tool: tool=${UnknownIntentReplies.loggableName(Regex("call:(\\w+)\\{").find(fullContent)?.groupValues?.get(1) ?: "unknown")} len=${fullContent.length}" + (if (DebugVerboseLog.active()) " raw=${fullContent.replace('\n', ' ')}" else ""),
                                )
                                // E2E marker: legacy assistant reply size (content is not logged)
                                Log.d("KernelAI", "llm_tools_assistant_reply: len=${fullContent.length}")
                                tryExecuteBareCall(written, fullContent, cutAtWindow || cutAfterText, prompt, turnCancellationRequest, turnGate, memorySourceIds)
                            } else null
                            // A legacy text-form call that the gate held or refused, run just above (review L2).
                            if (endHeldTurn(convId, assistantMsgId, withoutFalseRemoval(callClaims.whole(fullContent), claims))) return@collect
                            // #1859: a native lookup failure with recovery actions opens the same chooser as Quick Actions.
                            if (nativeToolCall != null) {
                                showSettingsActionsFor(kernelAIToolSet.terminalToolSettingsFailure())
                            }
                            if (nativeToolCall != null || toolCallResult != null) {
                                val rawToolCall = nativeToolCall ?: toolCallResult!!.first
                                val nativeToolWasDirectReply =
                                    nativeToolCall != null && kernelAIToolSet.terminalToolWasDirectReply()
                                val isSystemOnlyTool = rawToolCall.isSuccess && isSystemOnlyToolCall(rawToolCall.skillName)
                                val leakedSystemToolContent = isSystemOnlyTool && looksLikeRawToolCall(fullContent)
                                if (leakedSystemToolContent) {
                                    localToolDiagnosticCapture.recordGenerationAttempt(fullContent, accumulatedThinking)
                                    afterTurnReplayReason = "systemToolLeak"
                                    val budgetOk = retryFitsWindow(SYSTEM_ONLY_TOOL_RETRY_CORRECTION + "\n\n" + prompt)
                                    if (!systemOnlyToolRetryAttempted && budgetOk) {
                                        systemOnlyToolRetryAttempted = true
                                        Log.w("KernelAI", "system_only_tool_retry_attempted")
                                        needsHallucinationRetry = true
                                        currentPrompt = SYSTEM_ONLY_TOOL_RETRY_CORRECTION + "\n\n" + prompt
                                        accumulatedContent = StringBuilder()
                                        terminalToolStartOffset = -1
                                        accumulatedThinking = StringBuilder()
                                        activeStreamingContent = accumulatedContent
                                        activeStreamingThinking = accumulatedThinking
                                        restartBubble(assistantMsgId)
                                        return@collect
                                    }
                                    Log.w("KernelAI", "system_only_tool_leak_suppressed")
                                }
                                val toolCall = rawToolCall.toVisibleToolCallInfo()
                                if (systemOnlyToolRetryAttempted && !leakedSystemToolContent) {
                                    Log.d("KernelAI", "system_only_tool_retry_succeeded")
                                }
                                // #2589: a native reply is checked for a call shape only after the terminal tool ran.
                                // Source lines and prose that mention Wikipedia are not raw calls.
                                val postToolRaw = if (terminalToolStartOffset in 0..fullContent.length) {
                                    fullContent.substring(terminalToolStartOffset)
                                } else {
                                    fullContent
                                }
                                val resultContent = withSaveReport(fullContent, when {
                                    leakedSystemToolContent ->
                                        fallbackSystemOnlyToolReply(text)
                                    nativeToolWasDirectReply ->
                                        rawToolCall.resultText
                                    nativeToolCall != null &&
                                        !isSystemOnlyTool &&
                                        rawToolCall.presentation != null &&
                                        rawToolCall.isSuccess ->
                                        rawToolCall.resultText
                                    kernelAIToolSet.terminalToolFailed() &&
                                        kernelAIToolSet.terminalToolName() != null ->
                                        kernelAIToolSet.terminalToolResult()?.takeIf { it.isNotBlank() } ?: HONEST_ACTION_FAILURE
                                    // #2583: a raw call after a native tool is never shown; the visible tool result stands in.
                                    nativeToolCall != null && looksLikeToolCallShape(postToolRaw) ->
                                        toolCall.resultText.takeIf { rawToolCall.isSuccess && it.isNotBlank() }
                                            ?: HONEST_ACTION_FAILURE
                                    // #3053: after a refused create, a blank reply is replaced by the honest fallback.
                                    nativeToolCall != null && kernelAIToolSet.calendarCreateRefusedThisTurn() && fullContent.isBlank() ->
                                        calendarReply("", claims)
                                    // #2864: the model's own text is shown here, so a data-change claim with no action run is replaced.
                                    nativeToolCall != null -> honestReply(fullContent, claims)
                                    isSystemOnlyTool -> fallbackSystemOnlyToolReply(text)
                                    else -> toolCallResult!!.second
                                })
                                // A swapped result is not indexed, and the history is rebuilt so the model sees the honest reply (#2864).
                                val resultClaimReplaced = UnexecutedDataChange.values().any { it.honestReply in resultContent } ||
                                    withoutSaveDenials(fullContent, turnGate?.savedMemory).let { it != fullContent && it == resultContent } ||
                                    (callClaims.hasLine && callClaims.line in resultContent)
                                if (resultClaimReplaced) afterTurnReplayReason = "unexecutedClaimReplaced"

                                // E2E marker: assistant reply text (collapse newlines to avoid logcat splits)
                                Log.d("KernelAI", "llm_tools_assistant_reply: len=${resultContent.length}")
                                if (DebugVerboseLog.active()) Log.d("KernelAI", "verbose_reply: ${resultContent.replace('\n', ' ')}")

                                // Update streaming message with result text
                                _messages.update { msgs ->
                                    msgs.map { msg ->
                                        if (msg.id == assistantMsgId) msg.copy(
                                            content = finalReplyText(resultContent, isModelText = false),
                                            isStreaming = false,
                                            toolCall = toolCall,
                                            contextLimitNotice = cutAtWindow,
                                            interruptedNotice = cutAfterText,
                                        ) else msg
                                    }
                                }

                                // Model-answer path only: the native reply is the model's text after the terminal
                                // tool call, which is what the bubble shows. The spoken summary is the fallback when
                                // that text is blank. Every other path speaks what the bubble shows, as main did.
                                val spokenToolReply = if (nativeToolCall != null && resultContent == fullContent) {
                                    val postToolText = if (terminalToolStartOffset in 0..fullContent.length) {
                                        fullContent.substring(terminalToolStartOffset)
                                    } else {
                                        ""
                                    }
                                    postToolText.trim().ifBlank { toolCall.spokenSummary.orEmpty() }
                                } else {
                                    toolSpokenOverrideFor(resultContent, toolCall.resultText, toolCall.spokenSummary)
                                        ?.let { spokenWithSaveReport(resultContent, it) } ?: resultContent
                                }
                                finalizeVoicePlaybackForResponse(
                                    withModelCalendarReply(spokenToolReply, shapeOnly = nativeToolCall != null),
                                    shapeOnly = nativeToolCall != null,
                                )
                                // Persist only normal turns; safe model probes retain an ephemeral UI chip.
                                val savedId = if (safeRunIntentTest) {
                                    null
                                } else {
                                    storeReply(
                                        convId, finalReplyText(resultContent, isModelText = false),
                                        thinking = thinking,
                                        toolCallJson = toolCall.toJsonString(),
                                        messageId = assistantMsgId,
                                    )
                                }
                                if (savedId != null) {
                                    markReplyIfForgotDuringTurn(savedId)
                                    // E2E marker: message persisted with tool call
                                    Log.d(
                                        "KernelAI",
                                        "llm_tools_message_toolcall_saved: id=$savedId tool=${toolCall.skillName}",
                                    )
                                }
                                // E2E marker: chip attached to the visible in-memory message.
                                Log.d(
                                    "KernelAI",
                                    "tool_chip_visible: tool=${toolCall.skillName}",
                                )
                                // Only index knowledge results (e.g. Wikipedia) — not device
                                // actions, weather, or system info which are ephemeral (#614).
                                // An answer that used a memory search repeats what it found, whatever tool ran last (#3050).
                                val isIndexable = shouldIndexToolCallResult(toolCall.skillName) &&
                                    !activeReplyIsMemorySearchAnswer && !kernelAIToolSet.searchedMemoryInTurn()
                                if (savedId != null && !resultClaimReplaced && isIndexable) {
                                    indexForRag(savedId, convId, resultContent)
                                } else {
                                    // #3278: a save may keep only a part of what was said, and a refused or failed run_intent keeps nothing, so
                                    // the user's own words are indexed. The reply is not.
                                    val indexesUserMessage = !isDeviceActionExchange && (nativeToolCall != null || toolCall.skillName == "save_memory") &&
                                        kernelAIToolSet.nothingButSavesRanInTurn() && forgetTurn == ForgetWording.Asked.NO && !isLoadSkillAbortProbeFollowUp
                                    // Device actions and safe probes are ephemeral/non-indexable.
                                    isDeviceActionExchange = true
                                    if (savedId != null) leaveOutOfIndex(savedId)
                                    if (indexesUserMessage && savedId != null && savedUserMsgId.isNotBlank()) {
                                        indexForRag(savedUserMsgId, convId, (turnGate?.indexText ?: text))
                                    }
                                    if (resultClaimReplaced || !toolCall.isSuccess) keepFailedTurnIndexable(convId, text)
                                }
                                recordTurnContextTokens(
                                    nativeTokens = result.contextTokenCount,
                                    estimatedTurnTokens = contextWindowManager.conservativeTokenEstimate((turnGate?.handOffText ?: text)) +
                                        contextWindowManager.conservativeTokenEstimate(resultContent) +
                                        contextWindowManager.conservativeTokenEstimate(thinking ?: ""),
                                )
                                turnsSinceReset++
                                // Do NOT set needsHistoryReplay here — KV cache remains valid after
                                // native tool calls and forcing a replay drops prior turns from the
                                // tight history budget, causing context amnesia (#446).
                            } else {
                                // #3040: "Done! I've forgotten it." gets the honest forget line below; a retry could not forget it either.
                                val claimsForgotten = !kernelAIToolSet.deletionMayHaveRunInTurn() &&
                                    unexecutedDataChange(fullContent, userAskedForDataChange = false, forgetAsked = forgetTurn) != null
                                // Its text is already checked when the turn has a save report, which may quote the user (#3135).
                                // After a refused call the claims are gone already, part by part (#3167).
                                val isHallucination = askedSaveReport == null && !claimsForgotten && kernelAIToolSet.gateRefusalsInTurn().isEmpty() && looksLikeToolConfirmation(RefusedCallReply.withoutTrueClaims(withoutFalseCalls(fullContent, hallucinationRetryAttempted), turnGate?.ranIntents.orEmpty()), turnGate?.savedMemory)
                                // #2609: every turn is checked; a non-tool turn only for the unambiguous call shapes.
                                val isLeakedAction = leaksAction(written, text, claims)
                                val isRawToolCall = isLeakedAction || if (isToolQueryForTurn) {
                                    looksLikeRawToolCall(fullContent)
                                } else {
                                    looksLikeUnambiguousToolCall(fullContent)
                                }
                                if (isRawToolCall) afterTurnReplayReason = "leakedText"
                                if (isHallucination || isRawToolCall) {
                                    localToolDiagnosticCapture.recordGenerationAttempt(fullContent, accumulatedThinking)
                                }

                                // C2 (#487): Single automatic retry before falling to C1 failure.
                                // If the model hallucinated a tool confirmation and we haven't
                                // retried yet, prepend a correction and re-run inference — unless the retry does not fit
                                // beside the native conversation (#2410, M1).
                                if ((isHallucination && !hallucinationRetryAttempted) ||
                                    (isRawToolCall && !rawToolCallRetryAttempted)
                                ) {
                                    if (isHallucination) {
                                        hallucinationRetryAttempted = true
                                    } else {
                                        rawToolCallRetryAttempted = true
                                    }
                                    // #2609: a non-tool turn is not asked to call a tool; it is asked for plain text.
                                    val retryCorrection = when {
                                        isHallucination && kernelAIToolSet.calendarCreateRefusedThisTurn() -> CALENDAR_REFUSAL_RETRY_CORRECTION
                                        isHallucination -> HALLUCINATION_RETRY_CORRECTION
                                        isToolQueryForTurn -> RAW_TOOL_CALL_RETRY_CORRECTION
                                        else -> RAW_TOOL_CALL_PLAIN_TEXT_RETRY_CORRECTION
                                    }
                                    val budgetOk = retryFitsWindow(retryCorrection + "\n\n" + prompt)
                                    if (budgetOk) {
                                        Log.w(
                                            "KernelAI",
                                            if (isHallucination) "hallucination_retry_attempted" else "raw_tool_call_retry_attempted",
                                        )
                                        needsHallucinationRetry = true
                                        // #3404: the engine still holds the leaked call, and the model copies it. The retry starts from the
                                        // rebuilt chat, as a blank reply's does, unless a tool result would be lost with it.
                                        isLeakRetry = !isHallucination && !kernelAIToolSet.wasToolCalled()
                                        if (isLeakRetry) overflowRecoveryPending = true
                                        currentPrompt = retryCorrection + "\n\n" + prompt
                                        // Reset streaming state for the retry pass
                                        accumulatedContent = StringBuilder()
                                        terminalToolStartOffset = -1
                                        accumulatedThinking = StringBuilder()
                                        activeStreamingContent = accumulatedContent
                                        activeStreamingThinking = accumulatedThinking
                                        restartBubble(assistantMsgId)
                                        return@collect
                                    }
                                    // The retry does not fit beside the native conversation: fall through to the C1 failure.
                                }

                                if (shouldCalibrateToolDeclarations) {
                                    val turnInvolvedToolCallOrContinuation =
                                        currentPrompt !== prompt ||
                                            needsHallucinationRetry ||
                                            isHallucination ||
                                            isRawToolCall ||
                                            toolTouchedReply() ||
                                            kernelAIToolSet.loadSkillCalledInCurrentAttempt() ||
                                            kernelAIToolSet.terminalToolCalledInCurrentAttempt()
                                    val measuredToolTokens =
                                        FixedPromptTokenBudget.calibratedToolDeclarationTokens(
                                            result = result,
                                            systemPromptTokens = contextWindowManager.estimateTokens(systemPromptForPrefill),
                                            requestPromptTokens = contextWindowManager.estimateTokens(currentPrompt),
                                            turnInvolvedToolCallOrContinuation = turnInvolvedToolCallOrContinuation,
                                        )
                                    if (measuredToolTokens != null) {
                                        val previousFixedPromptTokens =
                                            estimateSystemAndToolPromptTokens(systemPromptForPrefill)
                                        measuredToolDeclarationTokenEstimate = measuredToolTokens
                                        estimatedTokensUsed +=
                                            estimateSystemAndToolPromptTokens(systemPromptForPrefill) -
                                                previousFixedPromptTokens
                                    }
                                }
                                // Normal text or C1 hallucination failure
                                val displayContent = if (isHallucination || isRawToolCall) {
                                    if (currentPrompt !== prompt) {
                                        Log.w(
                                            "KernelAI",
                                            if (isHallucination) "hallucination_retry_failed" else "raw_tool_call_retry_failed",
                                        )
                                    }
                                    Log.w(
                                        "KernelAI",
                                        if (isHallucination) {
                                            "Hallucination guard triggered — model confirmed action without tool call"
                                        } else {
                                            "Raw tool-call guard triggered — model leaked tool syntax instead of executing it"
                                        },
                                    )
                                    // #3053: after a refused calendar create, the honest "nothing was added" text replaces the generic failure.
                                    // A save that was refused too stays in the reply (#3133).
                                    calendarRefusalFallback(fullContent, claims)?.let { withSaveReport(fullContent, it) }
                                        ?: (if (isHallucination) neitherDone(fullContent, claims) else null)
                                        ?: if (isHallucination) HONEST_ACTION_FAILURE else replyAfterRawCall(fullContent, isLeakedAction, text, claims)
                                } else {
                                    when {
                                        currentPrompt !== prompt && rawToolCallRetryAttempted -> {
                                            Log.d("KernelAI", "raw_tool_call_retry_succeeded")
                                            // A clean answer to the retry stands alone (#3208).
                                            saveDropped = false
                                        }
                                        currentPrompt !== prompt && hallucinationRetryAttempted ->
                                            Log.d("KernelAI", "hallucination_retry_succeeded")
                                    }
                                    // #3053: after a refused calendar create the report on a refused save stays too.
                                    honestReply(fullContent, claims).let { if (kernelAIToolSet.calendarCreateRefusedThisTurn() || isCalendarLineDue(fullContent)) withSaveReport(fullContent, it) else it }
                                }
                                _messages.update { msgs ->
                                    msgs.map { if (it.id == assistantMsgId) it.copy(content = finalReplyText(displayContent), isStreaming = false, contextLimitNotice = cutAtWindow, interruptedNotice = cutAfterText) else it }
                                }
                                // Speak before persisting: displayContent is final here, so speech does not wait on the database write.
                                finalizeVoicePlaybackForResponse(
                                    withModelCalendarReply(askedSaveReport?.let { displayContent.replaceFirst("✓ ", "") } ?: displayContent, shapeOnly = true),
                                    shapeOnly = true,
                                )
                                // #2864: a replaced reply is not indexed, and the model's history is rebuilt so it sees the honest reply.
                                val claimReplaced = !isHallucination && !isRawToolCall && displayContent != fullContent
                                if (claimReplaced) {
                                    Log.w("KernelAI", "unexecuted_data_change_claim_replaced")
                                    afterTurnReplayReason = "unexecutedClaimReplaced"
                                }
                                val savedAssistantMsgId = if (safeRunIntentTest) {
                                    null
                                } else {
                                    storeReply(convId, finalReplyText(displayContent), thinking, messageId = assistantMsgId)
                                }
                                if (savedAssistantMsgId != null) markReplyIfForgotDuringTurn(savedAssistantMsgId)
                                // Don't index hallucination error messages — they're noise (#614).
                                // Don't index LLM wrappers around device actions — stale device state
                                // ("The light's on!") poisons future RAG retrievals (#614).
                                // Also index the user message here (deferred from sendMessage entry)
                                // so we can skip it too if a device tool was called during inference.
                                if (savedAssistantMsgId != null &&
                                    !claimReplaced &&
                                    !isHallucination &&
                                    !isRawToolCall &&
                                    !isDeviceActionExchange &&
                                    kernelAIToolSet.gateRefusalsInTurn().isEmpty() &&
                                    !isLoadSkillAbortProbeFollowUp
                                ) {
                                    if (savedUserMsgId.isNotBlank()) {
                                        indexForRag(savedUserMsgId, convId, (turnGate?.indexText ?: text))
                                    }
                                    // The app ran the memory search itself: the answer repeats what is stored, so indexing it
                                    // would keep a copy that outlives a forget (#3050).
                                    if (!activeReplyIsMemorySearchAnswer) {
                                        indexForRag(savedAssistantMsgId, convId, displayContent)
                                    } else {
                                        leaveOutOfIndex(savedAssistantMsgId)
                                    }
                                } else if (savedAssistantMsgId != null) {
                                    leaveOutOfIndex(savedAssistantMsgId)
                                    if (claimReplaced || isHallucination || isRawToolCall || kernelAIToolSet.gateRefusalsInTurn().isNotEmpty()) keepFailedTurnIndexable(convId, text)
                                }
                                recordTurnContextTokens(
                                    nativeTokens = result.contextTokenCount,
                                    estimatedTurnTokens = contextWindowManager.conservativeTokenEstimate((turnGate?.handOffText ?: text)) +
                                        contextWindowManager.conservativeTokenEstimate(displayContent) +
                                        contextWindowManager.conservativeTokenEstimate(thinking ?: ""),
                                )
                                // A replaced reply (displayContent differs), a retry, a tool call or a refused save: the growth is not this exchange's.
                                if (savedAssistantMsgId != null && displayContent == fullContent && currentPrompt === prompt && !toolTouchedReply()) {
                                    storeExchangeTokens(assistantMsgId, prompt, turnGate?.handOffText ?: text, displayContent, thinking)
                                }
                                turnsSinceReset++
                            }

                            // Saved after the model turn it follows. Its spoken line is part of that turn's speech.
                            modelTurnCalendarRequest?.let { request ->
                                modelTurnCalendarRequest = null
                                requestCalendarPermissionIfNeeded(
                                    convId = convId,
                                    capability = request.capability,
                                    retryOnGrant = false,
                                )
                            }
                            // Clear streaming tracking now that the message is fully persisted.
                            activeStreamingMsgId = null
                            activeStreamingPersistenceDisabled = false
                            activeStreamingContent = StringBuilder()

                            // Auto-title after the 2nd complete exchange (≥4 messages),
                            // but only if the conversation is still untitled (or holds a
                            // first-message placeholder). Uses >= to avoid missing the trigger
                            // if the count jumps past 4.
                            val messageCount = _messages.value.size
                            if (!safeRunIntentTest &&
                                !isLoadSkillAbortProbeFollowUp &&
                                messageCount >= 4 &&
                                (_conversationTitle.value == null || titleIsPlaceholder) &&
                                !titleGenerationStarted
                            ) {
                                titleGenerationStarted = true
                                // Outlives the VM: leaving the chat right after the reply must still title it (#2499).
                                // No pre-delay: generateOnce() waits on generationMutex with retries, so it
                                // claims the engine once this turn releases it.
                                launchOutlivingTitle {
                                    // Silent failure by design: a title that fails must not crash from a scope nobody observes.
                                    runCatching { generateTitle() }
                                        .onFailure { Log.w("KernelAI", "Auto-title job failed: ${it.message}") }
                                }
                            }
                        }

                        is GenerationResult.Error -> {
                            generationResultReceived = true
                            generationErrored = true
                            keepFailedTurnIndexable(convId, text)
                            val voiceTurn = pendingVoiceReply
                            _voiceMode.value = null
                            pendingVoiceReply = false
                            _voiceCaptureState.value = VoiceCaptureState.Idle
                            // #2324: a heat refusal shows the notice in the bubble, not the generic error.
                            val heatRefusal = result.message == THERMAL_CRITICAL_NOTICE
                            // Only the heat notice is spoken, so only it still says the open question (#2956).
                            if (!heatRefusal) {
                                pendingStopSpeech = ""
                                pendingLeadSpeech = ""
                            }
                            // A heat-ended reply whose chunk still finishes keeps it; its pending notice is spoken after it (#2579).
                            // Nor does it cut off the help reply that came while this answer was written (#3198).
                            if (!(heatRefusal && thermalNoticeJob?.isActive == true) && !helpReplyIsSpoken()) stopVoicePlayback()
                            _messages.update { msgs ->
                                msgs.map { msg ->
                                    if (msg.id == assistantMsgId) {
                                        msg.copy(
                                            content = finalReplyText(if (heatRefusal) THERMAL_CRITICAL_NOTICE else "Sorry, I ran into an error.", isModelText = false),
                                            isStreaming = false,
                                        )
                                    } else msg
                                }
                            }
                            _error.value = if (heatRefusal) null else result.message
                            // #2579: the notice is spoken on the same terms as any reply, unless a pending notice already speaks it.
                            if (heatRefusal && thermalNoticeJob?.isActive != true) {
                                pendingVoiceReply = voiceTurn
                                speakAssistantReplyIfNeeded(finalReplyText(THERMAL_CRITICAL_NOTICE, isModelText = false))
                            }
                            activeStreamingMsgId = null
                            activeStreamingPersistenceDisabled = false
                            activeStreamingContent = StringBuilder()
                        }
                    }
                }
                if (overflowRecoveryPending && !turnCancellationRequest.get()) {
                    needsHallucinationRetry = true
                    continue
                }
                if (isLoadSkillAbortProbeFollowUp) {
                    Log.i(TAG, "debug_load_skill_abort_probe=follow_up_flow_settled")
                }
                if (!generationResultReceived && !turnCancellationRequest.get()) {
                    val fullContent = honestAboutSaves(accumulatedContent.toString())
                    val thinking = accumulatedThinking.toString().takeIf { it.isNotBlank() }
                        ?: preservedThinkingText
                    conversationTokens = conversationAfterPass(null, fullContent, thinking)
                    when {
                        kernelAIToolSet.loadSkillResultAbortedInCurrentAttempt() &&
                            !kernelAIToolSet.terminalToolCalledInCurrentAttempt() -> {
                            kernelAIToolSet.logToolSequence()
                            localToolDiagnosticCapture.recordGenerationAttempt(fullContent, accumulatedThinking)
                            Log.w("KernelAI", "load_skill_tool_result_context_abort")
                            persistHonestActionFailure(thinking)
                            needsHallucinationRetry = false
                        }
                        !loadSkillNativeContinuationProbe &&
                            kernelAIToolSet.loadSkillSucceededInCurrentAttempt() &&
                            !kernelAIToolSet.terminalToolCalledInCurrentAttempt() -> {
                            handleIncompleteToolChain(fullContent, thinking, toolSequenceAlreadyLogged = false)
                        }

                        incompleteChainRetryAttempted &&
                            !kernelAIToolSet.terminalToolCalledInCurrentAttempt() -> {
                            kernelAIToolSet.logToolSequence()
                            localToolDiagnosticCapture.recordGenerationAttempt(fullContent, accumulatedThinking)
                            Log.w("KernelAI", "incomplete_tool_chain_retry_failed")
                            persistHonestActionFailure(thinking)
                            needsHallucinationRetry = false
                        }

                        // #2833: the flow closed with no Complete and no user Stop, and no branch above ended the turn. Partial text is
                        // kept as the reply. Only an empty bubble gets the generation-failed copy, so the turn is never left blank.
                        else -> {
                            // A chat closed mid-turn keeps the reopen notice instead (#2389), so only a live chat gets a bubble.
                            if (viewModelScope.isActive) {
                                Log.w("KernelAI", "generation_closed_without_complete: turn ended visibly")
                                // The Complete path's tool checks run here too: raw tool JSON or a false confirmation is never saved.
                                val isLeakedAction = leaksAction(fullContent, text, claims)
                                val left = withoutLeaks(fullContent, text, withCalls = true)
                                val unsafe = looksLikeToolConfirmation(left, turnGate?.savedMemory) ||
                                    withoutFalseClaims(left, claims).let { it != left && it != withoutSaveDenials(left, turnGate?.savedMemory) } ||
                                    honestAboutClock(left, claims) != left ||
                                    if (isToolQueryForTurn) {
                                        looksLikeRawToolCall(left)
                                    } else {
                                        looksLikeUnambiguousToolCall(left)
                                    }
                                val partialReply = withoutSaveDenials(left, turnGate?.savedMemory).takeIf { it.isNotBlank() && !unsafe }?.plus(nothingChangedLine(isLeakedAction))
                                persistHonestActionFailure(
                                    thinking,
                                    message = partialReply ?: "Sorry, I ran into an error.",
                                    isModelText = partialReply != null,
                                )
                            }
                            needsHallucinationRetry = false
                        }
                    }
                }
            } while (needsHallucinationRetry)

            } catch (e: BackgroundStartRefusedException) {
                // The OS refused the reply's background start, so the model never ran. Say so rather than fail generically,
                // and speak it on a voice turn (#2000, #2293).
                Log.w("KernelAI", "Reply could not start in the background", e)
                persistHonestActionFailure(thinking = null, message = BACKGROUND_START_REFUSED_REPLY)
            } catch (e: Exception) {
                if (!inferenceEngine.isReady.value && e !is CancellationException) {
                    reportModelInitializationFailure("sendMessage", e, handoffSeq = handoffSeq)
                }

                Log.e("KernelAI", "Inference exception in sendMessage — generation failed", e)
                requestHistoryReplay("generationException")
                // LiteRT can fail while continuing after load_skill, before Complete schedules a
                // separate incomplete-chain retry; an aborted tool result also terminates here.
                if (!turnCancellationRequest.get() &&
                    (loadSkillAbortProbe ||
                        kernelAIToolSet.loadSkillResultAbortedInCurrentAttempt() ||
                        incompleteChainContinuationPending ||
                        kernelAIToolSet.loadSkillSucceededInCurrentAttempt()) &&
                    // A no-action terminal result (an unknown-intent hint, #2424, or a refused open_app Settings, #2463)
                    // executed nothing, so it counts as no terminal call. The persisted reply below is the generic
                    // persistHonestActionFailure text, not the model's own words, so the user never hears
                    // "the action ran" for a turn where nothing ran.
                    (kernelAIToolSet.terminalToolName() == null || kernelAIToolSet.terminalToolIsNoAction())
                ) {
                    localToolDiagnosticCapture.recordGenerationAttempt(
                        accumulatedContent.toString(),
                        accumulatedThinking,
                    )
                    kernelAIToolSet.logToolSequence()
                    Log.w(
                        "KernelAI",
                        if (kernelAIToolSet.loadSkillResultAbortedInCurrentAttempt()) {
                            "load_skill_tool_result_context_abort"
                        } else {
                            "load_skill_continuation_failed"
                        },
                    )
                    if (loadSkillAbortProbe &&
                        !kernelAIToolSet.loadSkillResultAbortedInCurrentAttempt()
                    ) {
                        Log.w(TAG, "debug_load_skill_abort_probe=abort_not_triggered")
                    }
                    persistHonestActionFailure(
                        accumulatedThinking.toString().takeIf { it.isNotBlank() },
                    )
                } else if (e is ContextOverflowException && !turnCancellationRequest.get()) {
                    // A native overflow is not a user cancel: tell the user what happened and persist it (#2409).
                    persistHonestActionFailure(
                        accumulatedThinking.toString().takeIf { it.isNotBlank() },
                        if (kernelAIToolSet.actionRanInTurn()) TOOL_RAN_REPLY_UNFINISHED else CONTEXT_OVERFLOW_REPLY,
                    )
                } else if (e !is CancellationException && !turnCancellationRequest.get()) {
                    // A failure the user did not cause is not a cancel: say what happened and persist it (#1703, review M4).
                    // After a tool ran, "try again" would invite a duplicate action, so say the action ran (review L2).
                    persistHonestActionFailure(
                        accumulatedThinking.toString().takeIf { it.isNotBlank() },
                        if (kernelAIToolSet.actionRanInTurn()) TOOL_RAN_REPLY_UNFINISHED else GENERATION_FAILED_REPLY,
                    )
                    // The generic failure path exits voice mode too: a failed reply must not leave voice capture running (N10).
                    exitVoiceModeAfterFailure()
                } else {
                    showCancelledReply(convId, assistantMsgId)
                }
            } finally {
                _isPreparingResponse.value = false
                kernelAIToolSet.setLoadSkillToolResultTokenBudget(null, null)
                safeModelTestScope?.close()
                afterTurnReplayReason?.let { requestHistoryReplay(it) }
                val loadSkillResultAborted = kernelAIToolSet.loadSkillResultAbortedInCurrentAttempt()
                if (loadSkillResultAborted) {
                    // The inference engine discards the poisoned native conversation and waits
                    // for it to settle before releasing the generation mutex. Replay the saved
                    // chat history on the next turn without cancelling this honest failure.
                    requestHistoryReplay("loadSkillAbort")
                    clearContextEstimates()
                    turnsSinceReset = 0
                }
                finishLoadSkillAbortProbe(loadSkillResultAborted)
            }
        }.invokeOnCompletion { cause ->
            if (activeTurnHandoffSeq == handoffSeq) {
                spokenTurn = false
                noteExchangeEnd()
            }
            if (turnInFlightUserMsgId.isNotEmpty()) {
                val endedTurn = liveTurns.remove(turnInFlightUserMsgId)
                // A stopped or failed turn made no choice about the user's message, so only a finished turn stores one (#2988).
                // A stopped forget request is still left out: it repeats what the user wants gone.
                val leaveOut = if (turnCancellationRequest.get()) {
                    asksToForget(text)
                } else {
                    cause == null && endedTurn?.leavesUserMessageOut == true
                }
                // Closing the chat cancels a reply without saving it, so its marker stays and the notice shows on reopen.
                // A user Stop is not a cut-off turn, so its marker clears even when the chat has already closed (#2389).
                if (viewModelScope.isActive || turnCancellationRequest.get()) {
                    launchOutlivingTurn {
                        conversationRepository.clearPendingReply(convId, turnInFlightUserMsgId)
                        LiveTurnRegistry.turnEnded(turnInFlightUserMsgId)
                        if (leaveOut) leaveOutOfIndex(turnInFlightUserMsgId)
                    }
                } else {
                    LiveTurnRegistry.turnEnded(turnInFlightUserMsgId)
                }
            }
            // A voice reply still speaking keeps the turn's hold until its speech ends; other turns end it here (#2000).
            if (submitMode == SubmitMode.Voice && awaitingVoicePlaybackCompletion) {
                holdReplySpeech(handoffSeq)
            } else {
                InferenceGenerationService.endVoiceHandoff(handoffSeq)
            }
        }
    }

    /** What a turn that ends early keeps of its reply: what the screen may have shown. Text after a hint was never shown (#3178), nor an unfinished sentence beside a command (#3167). */
    private fun unfinishedReplyToStore(): String = when {
        kernelAIToolSet.terminalToolIsModelHint() -> ""
        turnClaims?.gate?.besideCommand == true -> RefusedCallReply.wholeSentences(withoutStreamedLeaks(withoutCallInProgress(activeStreamingContent.toString()))).trimEnd()
        // #3404: a call as text is never kept, also when the chat closes while it is written.
        else -> withoutUncheckedClaim(withoutStreamedLeaks(withoutCallInProgress(activeStreamingContent.toString())))
    }

    /** What is kept of a reply that was stopped, or empty when nothing was written yet. */
    private fun partialReplyText(): String = honestAboutSaves(unfinishedReplyToStore()).let { text ->
        // Stopped before the first word: the line of a danger was on screen (#3187).
        if (text.isBlank()) callClaims.opening.takeIf { _messages.value.any { it.isStreaming } }.orEmpty() else finalReplyText(text)
    }

    fun cancelGeneration() {
        setIntroPending(false)
        pendingStopSpeech = ""
        pendingLeadSpeech = ""
        awaitingVoicePlaybackCompletion = false
        _voiceMode.value = null
        pendingVoiceReply = false
        _voiceCaptureState.value = VoiceCaptureState.Idle
        stopVoicePlayback()
        activeTurnCancellationRequest.set(true)
        // Release the voice handoff before the engine stops, or its onReplyEnd would defer the stop (#2264 finding 5).
        InferenceGenerationService.endVoiceHandoff(activeTurnHandoffSeq)
        inferenceEngine.cancelGeneration()
        val partialContent = partialReplyText()
        val partialThinking = activeStreamingThinking.toString().takeIf { it.isNotBlank() }
        val convId = conversationId

        // The streaming message keeps its on-screen id when it is saved (#2939).
        val partialId = _messages.value.lastOrNull { it.isStreaming }?.id ?: UUID.randomUUID().toString()
        // Update UI: mark streaming message as complete with whatever was streamed.
        _messages.update { msgs ->
            msgs.map { msg ->
                // A false claim was never shown, so what is shown stays when nothing of the reply is left.
                val replaces = kernelAIToolSet.codeRefusedInTurn() || streamedClaims.isBlocked ||
                    activeStreamingContent.toString().let { withoutCallInProgress(it) != it } || (partialContent.isNotBlank() && partialContent != activeStreamingContent.toString())
                if (!msg.isStreaming) msg else if (replaces) msg.copy(content = partialContent, isStreaming = false) else msg.copy(isStreaming = false)
            }
        }

        // Persist partial content to Room if we have anything streamed.
        if (partialContent.isNotBlank() && convId != null && !activeStreamingPersistenceDisabled) {
            val forgetCount = forgetCountAtTurnStart
            val shouldIndex = !activeReplyIsMemorySearchAnswer && !kernelAIToolSet.searchedMemoryInTurn()
            viewModelScope.launch {
                val savedId = storeReply(convId, partialContent, partialThinking, messageId = partialId)
                markReplyIfForgotDuringTurn(savedId, forgetCount)
                if (shouldIndex) indexForRag(savedId, convId, partialContent) else leaveOutOfIndex(savedId)
            }
        }

        // Clear streaming tracking.
        activeStreamingMsgId = null
        activeStreamingPersistenceDisabled = false
        activeStreamingContent = StringBuilder()

        // Reset LiteRT conversation — cancelProcess() leaves it in a partial state.
        // Mark needsHistoryReplay so the next message re-injects prior context.
        requestHistoryReplay("userStop")
        clearContextEstimates()
        turnsSinceReset = 0
        viewModelScope.launch {
            resetInferenceConversation("cancelGeneration")
        }
    }

    /**
     * Chat screen ON_STOP (#1927). Lifecycle rule, shared with the Actions screen (#1918) and relied
     * on by #1942 (calendar readout), keep it stable:
     * - Home, app switch or navigation ([screenOff] = false): stop speech cleanly (per-message
     *   read-aloud and streamed voice reply) and close the mic.
     * - Screen off ([screenOff] = true): speech keeps playing to the end; the mic closes and the
     *   back-and-forth loop does not re-arm while [backgroundPaused] is set.
     * [backgroundPaused] clears on [onScreenResumed]; only a user tap, which needs a resumed screen,
     * opens the mic.
     */
    fun onScreenStopped(screenOff: Boolean) {
        backgroundPaused = true
        chatOnScreen.value = false
        noteShown()
        if (screenOff) {
            // Screen off: a reply still generating is spoken when it completes, and speech keeps playing.
            // Only the mic closes; pendingVoiceReply and awaitingVoicePlaybackCompletion stay set (#1927).
            _voiceMode.value = null
            clearChatVoiceCapture(discard = true)
            return
        }
        stoppedByHome = true
        // Home: full voice-input cleanup (mic, loop, pending reply, hand-off notice) plus playback stop.
        // stopVoicePlayback() makes the single voiceOutputController.stop() call (via stopChatSpeech).
        clearChatVoiceCapture(discard = true)
        _voiceMode.value = null
        speakMessageJob?.cancel()
        speakMessageJob = null
        Log.d(TAG, "ChatViewModel: lifecycle stop screenOff=$screenOff")
        stopVoicePlayback(SpeechStopReason.BACKGROUND)
    }

    /** Chat screen ON_RESUME (#1927): automatic mic paths may run again. */
    fun onScreenResumed() {
        backgroundPaused = false
        chatOnScreen.value = true
        screenResumed = true
        noteShown()
        stoppedByHome = false
    }

    /** Stops chat speech; [reason] is logged on the reply's `speak_end` (#1942), null when there is no clear cause. */
    fun stopVoicePlayback(reason: SpeechStopReason? = null, leaveHandoffAck: Boolean = false) {
        Log.d(TAG, "ChatViewModel: stopVoicePlayback reason=$reason leaveHandoffAck=$leaveHandoffAck")
        if (!leaveHandoffAck) handoffAckMayBePlaying = false
        awaitingVoicePlaybackCompletion = false
        releaseReplySpeechHold()
        reopenMicAfterSpeech = false
        pendingVoiceReply = false
        helpReplySpoken = false
        suppressVoiceOutputForCurrentResponse = true
        stopChatSpeech(reason, leaveHandoffAck)
        // L2: while a chunk finishes at heat, the speaking indicator and its Stop control stay up (#2579).
        if (thermalSpeechDrain) return
        _isSpeakingResponse.value = false
        _voicePlaybackState.value = VoicePlaybackState.Idle
        confirmedSpeechText = null
        _speakingMessageId.value = null
    }

    /** Keeps a voice reply's hold until its speech ends (see [releaseReplySpeechHold]) (#2000). */
    private fun holdReplySpeech(seq: Int) {
        releaseReplySpeechHold()
        replySpeechHoldSeq = seq
    }

    /** Releases the hold kept for a reply's speech. Called when that speech ends, fails, or stops. */
    private fun releaseReplySpeechHold() {
        InferenceGenerationService.endVoiceHandoff(replySpeechHoldSeq)
        replySpeechHoldSeq = InferenceGenerationService.NO_HANDOFF
    }

    /** Stops speech output and cancels an in-flight chunked reply so no later chunk is queued. */
    private fun stopChatSpeech(reason: SpeechStopReason? = null, leaveHandoffAck: Boolean = false) {
        assistantSpeechJob?.cancel()
        assistantSpeechJob = null
        cancelThermalNotice()
        // At CRITICAL heat a released reply whose chunk is playing keeps it: the drop must not cancel that session (#2579, H1).
        if (thermalSpeechDrain) voicePresynthesis.discardKeepingPlayback() else voicePresynthesis.discard()
        // Chat's own turn start must not silence a hand-off line Actions is still speaking (#2290).
        if (leaveHandoffAck && handoffAckMayBePlaying) return
        // At CRITICAL heat the chunk in progress finishes instead of stopping at once (#2579).
        if (thermalSpeechDrain) return
        if (reason != null) voiceOutputController.stopFor(reason) else voiceOutputController.stop()
    }

    fun getConversationAsText(): String {
        val messages = _messages.value
        return messages.joinToString("\n") { msg ->
            val prefix = if (msg.role == ChatMessage.Role.USER) "You" else "Jandal"
            "$prefix: ${msg.content}"
        }
    }

    /** Conversation copy toggles (#1024). */
    val copyToolCalls: StateFlow<Boolean> = chatPreferences.copyToolCalls
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val copyThinking: StateFlow<Boolean> = chatPreferences.copyThinking
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /**
     * Builds the clipboard transcript for "Copy conversation", optionally embedding thinking blocks
     * and tool-call payloads (#1024). The returned text is already clipboard-ready — callers must NOT
     * additionally run [stripMarkdownForClipboard] over it, since that would mangle the raw
     * thinking/tool content.
     */
    fun getConversationForClipboard(
        includeThinking: Boolean,
        includeToolCalls: Boolean,
    ): String = formatConversationForClipboard(
        messages = _messages.value,
        includeThinking = includeThinking,
        includeToolCalls = includeToolCalls,
    )

    fun startNewConversation() {
        stopVoicePlayback()
        viewModelScope.launch {
            awaitingVoicePlaybackCompletion = false
            _voiceMode.value = null
            pendingVoiceReply = false
            clearChatVoiceCapture(discard = true)
            voiceOutputController.stop()
            _voiceCaptureState.value = VoiceCaptureState.Idle
            _voicePlaybackState.value = VoicePlaybackState.Idle
            // No conversation is created here: the chat route that the header "+" navigates to
            // creates the one new conversation in initializeConversation(). Creating one here too
            // doubled every tap (#2548).
            clearPendingCalendarPermission()
            _messages.value = emptyList()
            _conversationTitle.value = null
            titleGenerationStarted = false
            titleIsPlaceholder = false
            if (!resetInferenceForFreshConversation()) return@launch
        }
    }

    /**
     * Generates a short AI title for the current conversation using the first two user messages
     * as context. Only called after the 2nd complete exchange when the conversation is untitled.
     *
     * Runs in its own coroutine — never blocks the chat UI. Silent failure: if generation
     * fails or the engine is busy, the title stays null and the user can rename manually.
     */
    private suspend fun generateTitle() {
        val id = conversationId ?: return

        // Double-check the title is still null or a placeholder (may have been set manually
        // in the meantime — a manual rename should never be overwritten).
        if (conversationRepository.getConversation(id)?.title != null && !titleIsPlaceholder) {
            Log.d("KernelAI", "Title already set for $id — skipping generation")
            return
        }

        // #2939: a forgotten or forget-command message is not title input.
        val userMessages = _messages.value
            .filter { it.role == ChatMessage.Role.USER && it.forgetState == null }
            .take(2)
            .joinToString(" / ") { it.content.take(100) }

        if (userMessages.isBlank()) {
            Log.w("KernelAI", "No user messages to generate title from")
            return
        }

        // Embed the directive in the prompt itself — we're using the existing conversation
        // so a separate systemPrompt has no effect here.
        val titlePrompt = "Reply with ONLY a short conversation title, 4-6 words, no quotes, " +
            "no markdown, no preamble, no alternatives. Just the title on one line.\n\n" +
            "Conversation: $userMessages"

        Log.d("KernelAI", "Generating title for $id (promptLen=${titlePrompt.length})")

        // Mark the KV cache dirty BEFORE sending the title prompt. generateOnce() writes the
        // prompt + response into the live LiteRT session. Setting the flag early ensures any
        // concurrent sendMessage() that slips past the isGenerating guard will still trigger
        // a history replay and flush the title artefacts before the next generation (#172).
        requestHistoryReplay("titleGeneration")
        try {
            // generateOnce() runs on its own tool-less conversation (#2550), so the chat session is swapped out
            // and back; requestHistoryReplay above restores the chat history. It acquires generationMutex, so
            // it waits if the engine is busy.
            val raw = inferenceEngine.generateOnce(titlePrompt, systemPrompt = null, thinkingEnabled = false)
            Log.d("KernelAI", "Raw title output: len=${raw.length}")
            val title = raw
                .trim()
                // Take only the first line — ignore "Or, ..." alternatives
                .lines().first().trim()
                // Strip leading preamble like "How about:", "Here's a title:", "Title:"
                .replace(Regex("^(?:How about|Here(?:'s| is) (?:a |your )?title|Title)[:\\s]*", RegexOption.IGNORE_CASE), "")
                // Strip markdown bold/italic markers
                .replace(Regex("[*_]+"), "")
                // Strip surrounding quotes
                .trim('"', '\'', '\u201C', '\u201D')
                // Strip trailing punctuation
                .trimEnd('.', '?', '!')
                .trim()
                .take(60)
            if (title.isNotBlank()) {
                // Re-check: user may have renamed the conversation while inference was running
                if (!titleIsPlaceholder) {
                    Log.d("KernelAI", "Title overwritten by user during generation — skipping smart title for $id")
                    return
                }
                conversationRepository.renameConversation(id, title)
                _conversationTitle.value = title
                titleIsPlaceholder = false
                Log.i("KernelAI", "Auto-titled conversation $id: len=${title.length}")
            } else {
                Log.w("KernelAI", "Title generation produced blank result from raw: len=${raw.length}")
            }
        } catch (e: CancellationException) {
            // A Stop on the title one-shot reaches here as a cancel (#2504). Rethrow only when this coroutine itself
            // was cancelled, so the scope's cancel still propagates.
            if (!currentCoroutineContext().isActive) throw e
            Log.w("KernelAI", "Auto-title generation stopped: ${e.message}")
        } catch (e: Exception) {
            Log.w("KernelAI", "Auto-title generation failed: ${e.message}", e)
            // needsHistoryReplay is already true (set before the call) — KV cache may be
            // partially dirty from the prompt write, so the flag correctly stays set.
            // Silent failure — title stays null, user can rename manually.
        }
    }

    /**
     * Attempts to parse [raw] as a skill function call JSON and execute it.
     * Returns a pair of (ToolCallInfo, humanReadableResult) if successful, null otherwise.
     * Returns null for ParseError/UnknownSkill so Gemma-4 output is treated as plain text.
     * Limits to 1 tool call per Gemma-4 response to prevent loops.
     */
    /** #3141: true when the text tool call [json] is an alarm, timer or reminder that must not run now. */
    private fun clockTextCallStopped(json: String): Boolean {
        val arguments = runCatching { org.json.JSONObject(json) }.getOrNull()?.optJSONObject("arguments") ?: return false
        val intentName = KernelAIToolSet.resolveRunIntentName(arguments.optString("intent_name").trim())
        val given = arguments.keys().asSequence().filter { !arguments.isNull(it) }.associateWith { arguments.optString(it) }
        return kernelAIToolSet.clockCallStopped(intentName, given)
    }

    /**
     * #3347: a text run_intent call for set_timer runs for the length of the user's message, as the tool call does ([KernelAIToolSet.timerArgsFromMessage]).
     * Returns the call as it runs.
     */
    private fun textCallWithTimerLength(json: String): String {
        val root = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return json
        val arguments = root.optJSONObject("arguments") ?: return json
        val intentName = KernelAIToolSet.resolveRunIntentName(arguments.optString("intent_name").trim())
        val given = arguments.keys().asSequence().filter { !arguments.isNull(it) }.associateWith { arguments.optString(it) }
        val corrected = kernelAIToolSet.timerArgsFromMessage(intentName, given) ?: return json
        for (key in KernelAIToolSet.TIMER_LENGTH_KEYS) arguments.remove(key)
        corrected["duration_seconds"]?.let { arguments.put("duration_seconds", it) }
        return root.toString()
    }

    /** #3326: a text call that sets or cancels an alarm moves it when the message asks for that ([KernelAIToolSet.alarmChangeFromMessage]). */
    private fun textCallMovingAlarm(json: String): String {
        val root = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return json
        val arguments = root.optJSONObject("arguments") ?: return json
        val intentName = KernelAIToolSet.resolveRunIntentName(arguments.optString("intent_name").trim())
        val given = arguments.keys().asSequence().filter { !arguments.isNull(it) }.associateWith { arguments.optString(it) }
        val moved = kernelAIToolSet.alarmChangeFromMessage(intentName, given) ?: return json
        return root.put("arguments", org.json.JSONObject(moved)).toString()
    }

    /**
     * #3404: a reply that is nothing but one complete lookup, written without its opening marker, runs as a text tool call does, with the same
     * checks. Everything else goes to [tryExecuteToolCall] as it is. A lookup without an answer for the user is left to the retry.
     */
    private suspend fun tryExecuteBareCall(
        written: String,
        reply: String,
        isCut: Boolean,
        prompt: String,
        turn: AtomicBoolean,
        framedTurnGate: FramedTurnGate?,
        memorySourceIds: List<String>,
    ): Pair<ToolCallInfo, String>? {
        if (BuildConfig.DEBUG) leakedCallShape(written)?.let { Log.d("KernelAI", it) }
        val call = bareToolCall(written)?.takeIf { !isCut && reply.trim() == written.trim() && !callClaims.isNearDanger }
            ?: return tryExecuteToolCall(reply, framedTurnGate, memorySourceIds)
        val said = _messages.value.filterNot { it.isStreaming }.flatMap { listOfNotNull(it.content, it.engineContent, it.toolCall?.resultText) }
        if (isCopiedCall(call, written, said, given = listOf(prompt))) return null
        val arguments = kernelAIToolSet.lookupArgumentsFromText(call.name, call.arguments) ?: return null
        val json = org.json.JSONObject().put("name", call.name).put("arguments", org.json.JSONObject(arguments)).toString()
        // The chat can close or the user can stop during the lookup: the call is not the reply.
        if (turn === activeTurnCancellationRequest) activeStreamingContent = StringBuilder()
        val ran = tryExecuteToolCall(json, framedTurnGate, memorySourceIds)
        if (BuildConfig.DEBUG) Log.d("KernelAI", "leaked_call_run: tool=${call.name} success=${ran?.first?.isSuccess == true}")
        // Ends the turn as any other stop does, without a result and without a retry.
        if (turn.get()) throw CancellationException("Stopped during a lookup")
        val shown = if (call.name == "query_wikipedia") {
            // The result is written for the model. The user sees the article's summary, as when a reply is cut after a lookup (#2595).
            ran?.first?.takeIf { it.isSuccess }?.let { info ->
                wikipediaVisibleResult(info.resultText)?.let { info.copy(resultText = it.text, spokenSummary = it.spokenText) to it.text }
            }
        } else {
            ran
        } ?: if (turn === activeTurnCancellationRequest) {
            return null
        } else {
            // The user wrote again during the lookup. A retry would run after that message's turn, so this one ends here.
            blankReplyText().let { ToolCallInfo(skillName = call.name, requestJson = json, resultText = it, isSuccess = false) to it }
        }
        // The engine's history still holds the call as text, and the model would copy it.
        requestHistoryReplay("leakedText")
        return shown
    }

    private suspend fun tryExecuteToolCall(raw: String, framedTurnGate: FramedTurnGate?, memorySourceIds: List<String>): Pair<ToolCallInfo, String>? {
        // E4B often wraps the JSON tool call in prose. Extract the first valid
        // {"name": ..., "arguments": ...} block from anywhere in the response.
        val original = ToolCallExtractor.extractNativeToolCall(raw)
            ?: ToolCallExtractor.extractToolCallJson(raw) ?: return null
        if (kernelAIToolSet.isTextCallNotAskedFor(original)) return null
        // #3347: the same timer check as the tool call, before the clock gate, so the gate and the skill see the message's length.
        val extracted = textCallMovingAlarm(textCallWithTimerLength(original))
        // #3053: the text tool call goes through the same calendar gate as the tool call. A refusal never reaches the skill.
        // A message that only asks to forget is gated first, as for a tool call: no question about an alarm or an event (#3179).
        val isForgetRefused = framedTurnGate?.onlyForgets == true && ToolCallExtractor.intentName(extracted)?.let { framedTurnGate.refusalForIntent(KernelAIToolSet.resolveRunIntentName(it)) } != null
        val calendarIntent = try {
            org.json.JSONObject(extracted).optJSONObject("arguments")?.optString("intent_name").orEmpty()
        } catch (e: Exception) { "" }
        if (!isForgetRefused && kernelAIToolSet.calendarCreateRefused(calendarIntent.trim().lowercase().replace('-', '_').replace(' ', '_'))) {
            kernelAIToolSet.markCalendarCreateRefused()
            Log.i("KernelAI", "calendar_create_refused: text tool call, the user did not ask for an event")
            val skillName = try {
                org.json.JSONObject(extracted).optString("name", "run_intent")
            } catch (e: Exception) { "run_intent" }
            val fallback = calendarReply(ToolCallExtractor.withoutCall(raw), claims = null)
            return Pair(
                ToolCallInfo(skillName = skillName, requestJson = extracted, resultText = fallback, isSuccess = false),
                fallback,
            )
        }
        if (!isForgetRefused && clockTextCallStopped(extracted)) return null
        val result = skillExecutor.execute(extracted, framedTurnGate, memorySourceIds, conversationId)
        kernelAIToolSet.noteKept(extracted, result)
        // This save was carried out, or its refusal is told.
        if ("save_memory" in extracted) saveDropped = false
        (result as? SkillResult.CapabilityRequired)?.capabilityKey?.let {
            modelTurnCalendarRequest = ModelTurnCalendarRequest(it, pendingVoiceReply)
        }
        // E2E marker: skill execution result
        Log.d(
            "KernelAI",
            "llm_tools_skill_result: tool=${UnknownIntentReplies.loggableName(Regex("\"name\"\\s*:\\s*\"([^\"]*)\"").find(extracted)?.groupValues?.get(1) ?: "unknown")} argsLen=${extracted.length} mode=${when(result) { is SkillResult.Success -> "success"; is SkillResult.DirectReply -> "direct_reply"; else -> "failure" }} success=${result !is SkillResult.Failure}",
        )
        if (DebugVerboseLog.active()) Log.d("KernelAI", "verbose_skill_args: $extracted")
        return when (result) {
            is SkillResult.Success -> {
                val skillName = try {
                    org.json.JSONObject(extracted).optString("name", "unknown")
                } catch (e: Exception) { "unknown" }
                val toolCall = ToolCallInfo(
                    skillName = skillName,
                    requestJson = extracted,
                    resultText = result.content,
                    isSuccess = true,
                    presentation = result.presentation,
                    spokenSummary = spokenSummaryFrom(result),
                )
                Pair(toolCall, if (skillName == "search_memory") memorySearchReply(result.content) else result.content)
            }
            is SkillResult.DirectReply -> {
                val skillName = try {
                    org.json.JSONObject(extracted).optString("name", "unknown")
                } catch (e: Exception) { "unknown" }
                val toolCall = ToolCallInfo(
                    skillName = skillName,
                    requestJson = extracted,
                    resultText = result.content,
                    isSuccess = true,
                    presentation = result.presentation,
                    spokenSummary = spokenSummaryFrom(result),
                )
                Pair(toolCall, result.content)
            }
            is SkillResult.SlotQuestion -> {
                // #3394: endHeldTurn asks it and opens its slot.
                kernelAIToolSet.noteSkillQuestion("run_intent", emptyMap(), result.request)
                null
            }
            is SkillResult.Failure -> {
                val toolCall = ToolCallInfo(
                    skillName = result.skillName,
                    requestJson = extracted,
                    resultText = failureChipText(result),
                    isSuccess = false,
                )
                showSettingsActionsFor(result)
                // #3167: the words around a call that the framed gate refused are the answer.
                val besideRefusal = result.takeIf { framedTurnGate != null && it.error in FramedTurnGate.REFUSALS }?.let {
                    kernelAIToolSet.markGateRefusal(ToolCallExtractor.intentName(extracted) ?: result.skillName)
                    replyBesideRefusal(ToolCallExtractor.withoutCall(raw), framedTurnGate)
                        .ifBlank { replyWithoutText(framedTurnGate) }
                }
                Pair(toolCall, besideRefusal ?: refusedTextSaveReply(raw, result) ?: failureChatReply(result))
            }
            is SkillResult.CapabilityRequired -> null
            is SkillResult.ParseError, is SkillResult.UnknownSkill -> null
        }
    }

    /**
     * Confirms the final reply and speaks it once the turn is complete (#1892). A streamed hold (#2265) may already be
     * speaking the reply's first sentences: [speakAssistantReplyIfNeeded] takes that hold, or speaks the whole reply from
     * the start when the streamed text does not match.
     */
    private fun finalizeVoicePlaybackForResponse(spokenText: String, shapeOnly: Boolean = false) {
        if (!autoSpeakEnabled || suppressVoiceOutputForCurrentResponse) {
            stopVoicePlayback(leaveHandoffAck = true)
            return
        }
        if (!pendingVoiceReply) return
        // Raw tool-call text is never spoken. An empty reply takes the blank path, which resets voice state
        // and lets back-and-forth end cleanly. A native reply is checked for call shapes only (#2589).
        speakAssistantReplyIfNeeded(finalReplyText(if (rawForSpeech(spokenText, shapeOnly)) "" else spokenText, isModelText = false))
    }

    private fun handleVoiceOutputResult(result: VoiceOutputResult) {
        if (result is VoiceOutputResult.Unavailable) {
            _error.value = result.message
            stopVoicePlayback()
            _voiceCaptureState.value = VoiceCaptureState.Idle
            _voiceMode.value = null
        }
    }



    /** Debug-only budget log for one generation pass. A method, not a block in sendMessage, keeps that coroutine under the JVM limit. */
    private fun logGenerationContextBudget(
        generationId: String,
        attempt: Int,
        fixedTokens: Int,
        promptTokens: Int,
        toolResultBudget: Int,
    ) {
        Log.d(
            "KernelAI",
            "generation_context_budget generation_id=$generationId " +
                "attempt=$attempt source=app_estimate " +
                "resolved_token_cap=${inferenceEngine.resolvedMaxTokens.value} " +
                "app_context_window=$activeContextWindowSize " +
                "estimated_prior_fixed_tokens=$fixedTokens " +
                "current_prompt_excluding_rag_tokens=$promptTokens " +
                "response_reserve_tokens=${ContextWindowManager.RESPONSE_RESERVE} " +
                "max_tool_result_tokens=$toolResultBudget",
        )
    }

    /** A blank-response retry whose rebuilt conversation still cannot hold it (#2404). */
    private fun logBlankRetryRefused(fixedTokens: Int) {
        Log.w("KernelAI", "blank_response_retry_refused window=$activeContextWindowSize fixed=$fixedTokens")
    }

    /** Conversation messages before the newest [dropLast]. The interrupted-reply notice is not conversation content (#2389). */
    private fun conversationMessages(dropLast: Int): List<ChatMessage> =
        _messages.value.dropLast(dropLast).filterNot {
            it.role == ChatMessage.Role.ASSISTANT && it.content == INTERRUPTED_TURN_NOTICE
        }

    override fun onCleared() {
        super.onCleared()
        Log.d(TAG, "ChatViewModel: onCleared speaking=${_isSpeakingResponse.value}")
        EpisodicSweepActivity.chatClosed(this)
        conversationId?.let { exchanges?.chatShown(it, shown = false) }
        greetingMatchGate.unregister(this)
        heardCallForHelpGate.unregister(this)
        voicePresynthesis.discard()
        awaitingVoicePlaybackCompletion = false
        _voiceMode.value = null
        pendingVoiceReply = false
        clearChatVoiceCapture(discard = true)
        voiceOutputController.stop()
        stopVoicePlayback()
        // Flush any in-progress streamed content to Room before the ViewModel is destroyed.
        // runBlocking is acceptable here — called once on ViewModel teardown,
        // Room insert is fast (<10ms), main thread briefly blocked on nav back.
        // viewModelScope is already cancelled at this point so withContext(NonCancellable)
        // inside a viewModelScope.launch does not work reliably.
        val content = partialReplyText()
        val thinking = activeStreamingThinking.toString().takeIf { it.isNotBlank() }
        val convId = conversationId
        // #3394: a stored greeting would keep away the notice that the turn was cut off. After an action the notice must not ask for it again.
        val leavesNotice = saysNothingYet(content) && turnClaims?.let(::nothingRan) != false
        if (content.isNotBlank() && !leavesNotice && convId != null && !activeStreamingPersistenceDisabled) {
            runBlocking {
                val savedId = storeReply(convId, content, thinking, messageId = activeStreamingMsgId ?: UUID.randomUUID().toString())
                val forgotten = conversationRepository.markIfForgotSince(savedId, forgetCountAtTurnStart)
                if (forgotten || replyRepeatsMemorySearch()) leaveOutOfIndex(savedId)
            }
        }
        // Teardown cancels this VM's turn, and a cancelled turn can no longer save a reply. It is not running for the
        // restore check, even if its coroutine has not stopped yet (#2389).
        liveTurns.forEach { (userMsgId, turn) ->
            if (turn.cancellationRequest.get()) {
                launchOutlivingTurn {
                    conversationRepository.clearPendingReply(turn.convId, userMsgId)
                    LiveTurnRegistry.turnEnded(userMsgId)
                }
            } else {
                LiveTurnRegistry.turnEnded(userMsgId)
            }
        }
        liveTurns.clear()
        // Fire-and-forget episodic distillation on conversation close.
        // #2324: not at SEVERE heat or above. The idle sweep catches up later. A skip is logged (#3069).
        if (convId != null && !suppressCloseDistillationForSafeProbe && thermalGovernor.tier.value >= ThermalTier.SEVERE) {
            Log.i(TAG, summarySkippedForHeatLine(convId, thermalGovernor.tier.value.name))
        }
        if (convId != null && !suppressCloseDistillationForSafeProbe && thermalGovernor.tier.value < ThermalTier.SEVERE) {
            val lastDistilled = lastDistilledAt
            val hasMealPlannerHistory = runBlocking {
                mealPlanSessionRepository.hasAnySessionForConversation(convId)
            }
            if (!hasMealPlannerHistory) {
                CoroutineScope(Dispatchers.IO).launch {
                    runCatching {
                        episodicDistillationUseCase.distil(convId, lastDistilled)
                    }.onFailure { Log.w("KernelAI", "Episodic distillation failed: ${it.message}") }
                }
            }
        }
        // InferenceEngine is a process-scoped singleton. Do not shut it down just because this
        // screen is closing — that can interrupt active meal-plan generation while the user
        // navigates elsewhere in the app (for example to Lists).
    }

    private fun submitVoiceTranscript(rawTranscript: String) {
        EpisodicSweepActivity.userActed()
        val transcript = rawTranscript.trim()
        if (transcript.isBlank()) {
            // Nothing useful captured — stop the loop conservatively regardless of mode.
            awaitingVoicePlaybackCompletion = false
            _voiceMode.value = null
            pendingVoiceReply = false
            _voiceCaptureState.value = VoiceCaptureState.Idle
            return
        }
        // #754: Intercept stop phrases when back-and-forth loop is active.
        if (_voiceMode.value == VoiceMode.BackAndForth && isStopCommand(transcript)) {
            Log.d(TAG, "Stop command intercepted in back-and-forth loop: len=${transcript.length}")
            stopVoiceInput()
            return
        }
        _voiceCaptureState.value = VoiceCaptureState.Processing(transcript)
        replaceInputText(transcript)
        sendMessage(SubmitMode.Voice, normaliseVoiceForRouting = true)
    }

    private fun isStopCommand(transcript: String): Boolean =
        transcript.trim().lowercase() in STOP_PHRASES

    /**
     * Waits until the Actions hand-off line stops, so the reply's first chunk does not flush it (#2290). Capped at
     * [HANDOFF_ACK_WAIT_MS]: a lost stop event must not hang the reply. A user stop cancels this reply's job instead.
     */
    private suspend fun awaitHandoffAckStop() {
        val gate = CompletableDeferred<Unit>()
        handoffAckWait = gate
        try {
            if (withTimeoutOrNull(HANDOFF_ACK_WAIT_MS) { gate.await() } == null) handoffAckMayBePlaying = false
        } finally {
            if (handoffAckWait === gate) handoffAckWait = null
        }
    }

    /** Speaks the assistant reply if this was a voice-originated turn, one sentence chunk at a time. */
    private fun speakAssistantReplyIfNeeded(content: String, spokenOverride: String? = null) {
        val shouldSpeak = pendingVoiceReply
        if (!shouldSpeak && helpReplyIsSpoken()) return
        helpReplySpoken = false
        pendingVoiceReply = false
        // A question left open is said after a failure or a fallback reply too (#2956). A silent reply drops it.
        val stopLine = pendingStopSpeech.also { pendingStopSpeech = "" }
        val leadLine = pendingLeadSpeech.also { pendingLeadSpeech = "" }
        _voiceCaptureState.value = VoiceCaptureState.Idle
        if (!shouldSpeak || !autoSpeakEnabled) {
            voicePresynthesis.discard()
            awaitingVoicePlaybackCompletion = false
            _voiceMode.value = null
            return
        }

        // The chunker normalises the whole text once before splitting it; the blank check uses the same
        // normalised form, so a reply that normalises to nothing is never sent to the chunker.
        val spokenText = listOf(leadLine, spokenOverride?.trim()?.takeIf { it.isNotBlank() } ?: content.trim(), stopLine)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        if (normalizeChatTextForSpeech(spokenText).isBlank()) {
            voicePresynthesis.discard()
            awaitingVoicePlaybackCompletion = false
            _voiceMode.value = null
            return
        }

        // #2651: speech that starts at CRITICAL heat speaks only the first chunk, then the notice, as the
        // mid-reply rule does (#2579). The notice's own speech is excluded, so it never re-triggers. A pending
        // slot or did-you-mean question is spoken in full first: cutting it would reopen the mic for a question
        // the user never heard. The hand-off ack's stop would end the notice's drain wait and cut sentence 1,
        // so the start rule waits for the ack (#2290).
        val criticalAtStart = !heatSpeechHandled &&
            !spokenText.endsWith(THERMAL_CRITICAL_NOTICE) &&
            !handoffAckMayBePlaying &&
            thermalGovernor.tier.value == ThermalTier.CRITICAL
        val slotQuestionPending = conversationId?.let { slotFillerManager.pendingRequestFor(it) } != null ||
            pendingPlaceDidYouMean != null || clockQuestionIsOpen()
        val heatCut = criticalAtStart && !slotQuestionPending
        val textToSpeak = if (heatCut) firstSpeechChunk(spokenText) else spokenText

        awaitingVoicePlaybackCompletion = true
        // A spoken slot question reopens a one-shot mic once it has played (#2083).
        reopenMicAfterSpeech = _voiceMode.value == VoiceMode.OneShot &&
            (
                conversationId?.let { slotFillerManager.pendingRequestFor(it) } != null ||
                    pendingPlaceDidYouMean != null ||
                    LockedActionGate.isHeldIn(conversationId) || (clockQuestionIsOpen() && !LockedActionGate.isLockedNow())
            )
        // #2673: a held locked action's question, spoken on a locked phone, opens the lock-screen mic once for the answer.
        answerMicAfterSpeech = LockedActionGate.isHeldIn(conversationId)
        assistantSpeechJob?.cancel()
        assistantSpeechJob = viewModelScope.launch {
            if (handoffAckMayBePlaying) awaitHandoffAckStop()
            val result = try {
                val presynthesised = voicePresynthesis.take()
                val streamed = presynthesised?.streamedChunks.orEmpty()
                // #2651: the heat cut speaks the first chunk, but when the stream already queued more than one
                // chunk, speak the streamed chunks as the cut so the held session is used and chunk 1 is not restarted.
                val spoken = if (heatCut && streamed.size > 1) streamed.joinToString(" ") else textToSpeak
                // A streamed reply's SpeakingStarted reports only its first sentence: the subtitle shows the whole reply.
                confirmedSpeechText = presynthesised?.let { spoken }
                if (presynthesised != null && _voicePlaybackState.value is VoicePlaybackState.Speaking) {
                    _voicePlaybackState.value = VoicePlaybackState.Speaking(spoken)
                }
                speakInSentenceChunks(
                    voiceOutputController,
                    spoken,
                    presynthesised,
                    dropHeld = voicePresynthesis::cancelTaken,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start chat voice reply", e)
                VoiceOutputResult.Unavailable("Voice playback failed to start.")
            }
            if (result is VoiceOutputResult.Unavailable) {
                awaitingVoicePlaybackCompletion = false
                releaseReplySpeechHold()
                _voiceMode.value = null
                _error.value = withVoiceSettingsHint(result.message)
                _isSpeakingResponse.value = false
                _voicePlaybackState.value = VoicePlaybackState.Idle
                confirmedSpeechText = null
            }
        }
        if (criticalAtStart) {
            heatSpeechHandled = true
            val convId = conversationId ?: return
            // The notice's own speech owns completion and the single re-arm, as the mid-reply path does (#2579).
            awaitingVoicePlaybackCompletion = false
            reopenMicAfterSpeech = false
            launchThermalNotice(convId, voiceTurn = true, awaitPlayback = true)
        }
    }

    /**
     * Routes a CapabilityRequired result to its permission flow, or appends a plain reply when no
     * permission UI exists. Calendar results set the retryable pending action and show the prompt reply.
     */
    private suspend fun presentCapabilityRequired(
        convId: String,
        query: String,
        intentName: String,
        params: Map<String, String>,
        submitMode: SubmitMode,
        result: com.kernel.ai.core.skills.SkillResult.CapabilityRequired,
        spokenPrefix: List<String> = emptyList(),
        speak: Boolean = true,
    ) {
        when (result.capabilityKey) {
            CapabilityKey.WeatherCurrentLocation -> {
                pendingWeatherLocationAction = PendingWeatherLocationAction(
                    query = query,
                    intentName = intentName,
                    params = params,
                    submitMode = submitMode,
                )
                _weatherLocationState.value = WeatherLocationState()
                _error.value = null
                // The location question is not spoken; the parts before it are, as one line.
                if (speak && spokenPrefix.isNotEmpty()) speakClauseLine(clauseSpeechLine(spokenPrefix))
            }
            CapabilityKey.CalendarLookup, CapabilityKey.CalendarWrite -> {
                pendingCalendarPermissionAction = PendingCalendarPermissionAction(
                    conversationId = convId,
                    query = query,
                    intentName = intentName,
                    params = params,
                    submitMode = submitMode,
                )
                requestCalendarPermissionIfNeeded(
                    convId = convId,
                    capability = result.capabilityKey,
                    retryOnGrant = true,
                    spokenPrefix = spokenPrefix,
                    speak = speak,
                )
            }
            else -> {
                val message = result.capabilityKey.requiredReply()
                appendAssistantMessage(
                    convId = convId,
                    content = message,
                    shouldIndex = false,
                    spokenSummary = spokenWith(spokenPrefix, message),
                    speak = speak,
                )
                if (result.capabilityKey.repairsInAppPermissions) {
                    _settingsActionState.value = SettingsActionState(
                        message = message,
                        actions = listOf(
                            SettingsAction(
                                label = "Open App Permissions",
                                deepLink = SettingsDeepLink(destination = APP_PERMISSIONS_DESTINATION),
                            ),
                        ),
                    )
                }
            }
        }
    }

    /**
     * Calendar permission flow for a CapabilityRequired result. The reply is saved to the conversation.
     * Quick, recovery and pending routes ([retryOnGrant] = true) are spoken through [appendAssistantMessage],
     * which also resets the voice state. Model routes are spoken with the turn's own reply instead
     * (see [withModelCalendarReply]), so they are saved silently here.
     */
    private fun calendarPermissionsFor(capability: CapabilityKey): List<String>? = when (capability) {
        CapabilityKey.CalendarWrite -> listOf(
            android.Manifest.permission.READ_CALENDAR,
            android.Manifest.permission.WRITE_CALENDAR,
        )
        CapabilityKey.CalendarLookup -> listOf(android.Manifest.permission.READ_CALENDAR)
        else -> null
    }

    private suspend fun requestCalendarPermissionIfNeeded(
        convId: String,
        capability: CapabilityKey,
        retryOnGrant: Boolean,
        spokenPrefix: List<String> = emptyList(),
        speak: Boolean = true,
    ) {
        val permissions = calendarPermissionsFor(capability) ?: return
        val text = calendarPermissionReply(capability, retryOnGrant)
        if (retryOnGrant) {
            appendAssistantMessage(convId = convId, content = text, shouldIndex = false, spokenSummary = spokenWith(spokenPrefix, text), speak = speak)
        } else {
            // A model route does not wait for a retry, so a request left pending must not re-run on a later grant.
            clearPendingCalendarPermission()
            appendAssistantMessage(convId = convId, content = text, shouldIndex = false, speak = false)
        }
        _events.emit(UiEvent.RequestCalendarPermission(permissions))
    }

    /**
     * Adds the calendar permission line to a voice model turn's spoken reply, so the turn is one speech.
     * Uses the request's captured voice flag: [pendingVoiceReply] is consumed by the speech that follows.
     */
    private fun withModelCalendarReply(spoken: String, shapeOnly: Boolean = false): String {
        val calendarLine = modelTurnCalendarRequest
            ?.takeIf { it.voice && (it.capability == CapabilityKey.CalendarLookup || it.capability == CapabilityKey.CalendarWrite) }
            ?.let { calendarPermissionReply(it.capability, retryOnGrant = false) }
            ?: return spoken
        val turnText = if (rawForSpeech(spoken, shapeOnly)) "" else spoken
        return listOf(turnText, calendarLine)
            .filter { it.isNotBlank() }
            .joinToString(" ")
    }

    private fun calendarPermissionReply(capability: CapabilityKey, retryOnGrant: Boolean): String {
        val (need, outcome) = when (capability) {
            CapabilityKey.CalendarWrite ->
                "I need Calendar read and write access to add events." to "add the event"
            else -> "I need calendar access to read your events." to "answer"
        }
        return if (retryOnGrant) {
            "$need Allow it when prompted and I'll $outcome. If Android doesn't ask, turn on Calendar in App info, then ask again."
        } else {
            "$need Allow it when prompted, or turn on Calendar in App info if Android won't ask. Then ask again."
        }
    }

    /**
     * The #968 saved-value route: a question for one saved value is answered before the model runs, so the stored text
     * reaches the user exactly as saved. True when it answered the turn. Locked with the setting off, it only says
     * "Unlock your phone to hear that." (#2673).
     */
    private suspend fun answerStoredValueTurn(
        convId: String,
        text: String,
        eligible: Boolean,
        personalAllowed: Boolean,
    ): Boolean {
        val storedValueAnswer = if (eligible) {
            val coreMemories = runCatching { ragRepository.getAllUserCoreMemories(limit = Int.MAX_VALUE) }.getOrElse { emptyList() }
            StoredValueRecall.answer(
                stripPronounceLeads(text),
                coreMemories.map { it.content },
                userName = runCatching { userProfileRepository.getName() }.getOrNull(),
            )
        } else {
            null
        } ?: return false
        pendingConfirmationIntent = null
        if (!personalAllowed) {
            replyLockGateHold(convId, LockedActionPolicy.UNLOCK_TO_HEAR)
            return true
        }
        Log.i("KernelAI", "StoredValueRoute: fired")
        appendAssistantMessage(
            convId,
            "You saved: \u201C$storedValueAnswer\u201D",
            shouldIndex = false,
        )
        return true
    }

    /**
     * #1074: a known NZ/Māori term is answered locally, before Gemma loads, when no explicit Wikipedia request or
     * stronger app action exists. True when it answered the turn.
     */
    private suspend fun answerDeterministicNzTurn(
        convId: String,
        text: String,
        indexText: String,
        savedUserMsgId: String,
        eligible: Boolean,
    ): Boolean {
        if (!eligible) return false
        val localReply = deterministicNzReply(text, jandalPersona.nzTruths) ?: return false
        Log.d(TAG, "Deterministic NZ answer served locally")
        Log.d("KernelAI", "llm_tools_assistant_reply: len=${localReply.length}")
        if (DebugVerboseLog.active()) Log.d("KernelAI", "verbose_reply: ${localReply.take(1000).replace('\n', ' ')}")
        // Index user message — normally deferred to LLM Complete handler
        if (savedUserMsgId.isNotBlank()) {
            indexForRag(savedUserMsgId, convId, indexText)
        }
        appendAssistantMessage(convId, localReply)
        return true
    }

    /** Ends the turn with the lock screen's own reply, shown and spoken (#2673). */
    /** A held turn shows the gate's text in place of the streamed model reply, and clears the streaming state (#2673). */
    private suspend fun replyHeldInsteadOfStream(convId: String, streamedMsgId: String, hold: String) {
        _messages.update { msgs -> msgs.filterNot { it.id == streamedMsgId } }
        activeStreamingMsgId = null
        activeStreamingPersistenceDisabled = false
        activeStreamingContent = StringBuilder()
        replyLockGateHold(convId, hold, finalReplyText(hold, isModelText = false))
    }

    /** The gate text last shown this turn, so a turn that ends through a catch or finally does not show it twice (#2673). */
    private var lockHoldDelivered: String? = null

    private suspend fun replyLockGateHold(convId: String, hold: String, shown: String = hold) {
        lockHoldDelivered = hold
        appendAssistantMessage(convId, shown, shouldIndex = false, spokenSummary = shown)
    }

    /**
     * A stopped reply: voice mode exits and the streamed bubble reads as cancelled (moved out of the send coroutine). A held
     * turn that is stopped still shows the gate's text, delivered even though the coroutine is cancelling (#2673).
     */
    private suspend fun showCancelledReply(convId: String, assistantMsgId: String) {
        // Delivered before the voice state clears: speech is decided by pendingVoiceReply (review 1).
        if (withContext(NonCancellable) { deliverLockGateHoldIfPending(convId, assistantMsgId) }) return
        _voiceMode.value = null
        pendingVoiceReply = false
        _voiceCaptureState.value = VoiceCaptureState.Idle
        stopVoicePlayback()
        _messages.update { msgs ->
            msgs.map { msg ->
                if (msg.id == assistantMsgId) {
                    msg.copy(content = finalReplyText("Sorry, generation was cancelled.", isModelText = false), isStreaming = false)
                } else msg
            }
        }
        activeStreamingMsgId = null
        activeStreamingPersistenceDisabled = false
        activeStreamingContent = StringBuilder()
    }

    /**
     * #2673: a turn that ends in an error, a refused background start or a stop still shows and speaks the gate's text when
     * the gate held or refused something this turn. Returns true when it did, so the caller skips its generic failure text.
     */
    private suspend fun deliverLockGateHoldIfPending(convId: String, streamedMsgId: String): Boolean {
        val hold = turnHoldText() ?: return false
        // A user Stop cancels the held action and shows no gate text (review 2).
        if (activeTurnCancellationRequest.get()) {
            LockedActionGate.cancelPending()
            return false
        }
        // A clock question is shown with the model's answer before it, so its text differs (#3141).
        val isShown = if (endsInQuestion()) lockHoldDelivered != null else hold == lockHoldDelivered
        if (!isShown) endHeldTurn(convId, streamedMsgId)
        return true
    }

    /**
     * #2673, before the reset, routing or generation. A voice quick action's locked HIGH call held for this chat is adopted
     * by the turn with the quick action's own text, which asks its question aloud. A held action is answered: yes runs it,
     * no ends the turn with the cancel text, any other reply cancels it and carries on (returns false).
     * A turn that ends here shows and saves the user's words, then releases the turn's service hold as the main path's
     * finally does: kept to the speech when a voice reply is playing.
     */
    private suspend fun lockedHoldEndsTurn(convId: String, text: String, submitMode: SubmitMode, handoffSeq: Int): Boolean {
        lockHoldDelivered = null
        // #3389: each turn is noted before anything of it is saved or read. It is done here because the turn body is at its size limit.
        exchanges?.let { exchangeTurn = it.turnStarted(convId, isNewChat = _messages.value.isEmpty(), LockedActionGate.personalReadsAllowed()) }
        val question = LockedActionGate.adoptHandoff(convId, text)
        val held = question == null && LockedActionGate.isHeldIn(convId)
        val answer = LockedActionPolicy.isYes(text) || LockedActionPolicy.isNo(text)
        // #2837: a yes or no after the hold was cancelled or lapsed (in any way) is answered here, never by the model.
        // Any other message ends that window, so a later yes reaches the model as an ordinary message.
        // #3389: the same for the question of an action that closed with its screen, before the words that go on in the chat.
        val lapsedAnswer = if (carriedYesNo) bareYesNo(text) else null
        carriedYesNo = false
        val closed = question == null && !held && ((answer && LockedActionGate.closedHoldIdIn(convId) != 0) || lapsedAnswer != null)
        if (question == null && !held && !closed) {
            LockedActionGate.clearClosedHold(convId)
            return false
        }
        if (closed) LockedActionGate.clearClosedHold(convId)
        lapseJob?.cancel()
        lapseJob = null
        if (held && !answer) {
            // Not an answer: the hold is dropped and the turn carries on as a normal message, with no closed window left.
            LockedActionGate.cancelPending()
            LockedActionGate.clearClosedHold(convId)
            return false
        }
        val firstMessage = _messages.value.isEmpty()
        val userUiId = UUID.randomUUID().toString()
        _messages.update { it + ChatMessage(id = userUiId, role = ChatMessage.Role.USER, content = text) }
        conversationRepository.addMessage(convId, "user", text, messageId = userUiId)
        leaveOutOfIndex(userUiId)
        if (firstMessage && _conversationTitle.value == null && !titleGenerationStarted) {
            val placeholder = text.trim().replace('\n', ' ').take(40) + "…"
            conversationRepository.renameConversation(convId, placeholder)
            _conversationTitle.value = placeholder
            titleIsPlaceholder = true
        }
        when {
            question != null -> replyLockGateHold(convId, question)
            held -> answerHeldLockedAction(convId, text)
            else -> appendAssistantMessage(
                convId,
                if (LockedActionPolicy.isNo(text) || lapsedAnswer == false) LockedActionReplies.CANCELLED else LockedActionReplies.LAPSED,
                shouldIndex = false,
            )
        }
        if (submitMode == SubmitMode.Voice && awaitingVoicePlaybackCompletion) {
            holdReplySpeech(handoffSeq)
        } else {
            InferenceGenerationService.endVoiceHandoff(handoffSeq)
        }
        return true
    }

    /**
     * #2673: answers a held HIGH action with a yes (runs it and replies) or a clear no (cancels it with the cancel text).
     * Returns true when the turn ends here; [lockedHoldEndsTurn] calls it only for a yes or a no.
     */
    private suspend fun answerHeldLockedAction(convId: String, text: String): Boolean {
        val confirmed = LockedActionGate.takeConfirmed(text, convId, LockedActionGate.askedHoldId())
        if (confirmed == null) {
            // Clears the hold even when the phone has since woken, so a stale hold cannot answer a later turn (#2673).
            LockedActionGate.cancelPending()
            appendAssistantMessage(convId, LockedActionReplies.CANCELLED, shouldIndex = false)
            return LockedActionPolicy.isNo(text)
        }
        val heldSkill = skillRegistry.get(confirmed.skillName)
        val first = if (heldSkill == null) {
            SkillResult.Failure(confirmed.skillName, LockedActionReplies.FAILED)
        } else {
            SkillOutcomeEvents.execute(heldSkill, confirmed)
        }
        // #2980: the yes ran a call whose contact is close, so the skill asks "Did you mean ...?". On a locked phone the
        // bound call goes back through the gate instead: a fresh turn (its one-action flag reset first), then the gate asks
        // "Call Mary Smith? Say yes to call." with its own hold. A second yes dials the bound contact by id.
        val held = if (first is SkillResult.SlotQuestion && first.request.missingSlot.name == CONTACT_CHOICE_SLOT && heldSkill != null) {
            // The held call's own arguments (run_intent keeps its intent_name there) plus the question's bound params (review r1 H1).
            val rerunArgs = confirmed.arguments + first.request.existingParams
            // Review r2 H2: the lock state is read once, here. Locked: the bound call is held again for its own yes,
            // with that value pinned, so the gate cannot decide differently a moment later. Unlocked: the normal
            // did-you-mean question opens, and only its yes calls. Either way the bound call needs a yes that names Mary.
            val lockedAtRerun = LockedActionGate.isLockedNow()
            // #3054: a question with several names has no bound contact for the gate to hold. It opens as the slot question, and
            // the contact its answer picks goes through the gate, which asks "Call Mum Jane? Say yes to call.".
            if (lockedAtRerun && CONTACT_CHOICE_ID in first.request.existingParams) {
                LockedActionGate.beginTurn(convId)
                LockedActionGate.check(
                    SkillCall(skillName = confirmed.skillName, arguments = rerunArgs, route = IntentRoute.OTHER),
                    lockedNowOverride = true,
                ) ?: SkillOutcomeEvents.execute(heldSkill, rerunArgs, IntentRoute.OTHER)
            } else {
                // The chat shows these params as the request, so they are what was asked, without the contacts' ids and numbers.
                openSkillQuestion(convId, first.request.intentName, confirmed.arguments, first.request)
                return true
            }
        } else {
            first
        }
        val reply = when (held) {
            is SkillResult.DirectReply -> held.content
            is SkillResult.Success -> held.content
            is SkillResult.Failure -> held.error
            else -> LockedActionReplies.FAILED
        }
        val savedId = appendAssistantMessage(convId, reply, shouldIndex = false, spokenSummary = spokenSummaryFrom(held))
        confirmed.arguments["intent_name"]?.takeIf { it in FORGET_INTENTS }?.let { recordForgetTurn(it, savedId, reply == ForgetMemoryReplies.UNDO_FAILED) }
        return true
    }

    /** The hand-off of a joined request, and what its clauses already did. The model may not repeat or retry them. */
    private class ClauseContinuation(
        val handOff: QuickIntentRouter.RouteResult.FallThrough,
        val ranIntents: Set<String>,
        val failedIntents: Set<String>,
        /** The memories the clauses really stored (#2956). */
        val savedMemories: List<String>,
    )

    /**
     * Runs a joined request's clauses in order and shows one card per action (ADR 0023 step 2). A stop (slot, hold,
     * permission or app launch) asks its question and names the clauses not run. Returns the model's hand-off, or null when
     * the turn ends here. The one spoken line is given only when the turn ends here; a model hand-off speaks its own reply.
     *
     * Stop: [stopRequest] is this turn's Stop flag. A Stop that arrives while a clause is running lets that clause finish,
     * because a skill call is not interrupted part-way; the clauses after it do not run, and are named as not run.
     */
    private suspend fun runClauseTurn(
        convId: String,
        turnId: String,
        clauses: QuickIntentRouter.RouteResult.Clauses,
        submitMode: SubmitMode,
        normaliseVoiceForRouting: Boolean,
        text: String,
        routed: String,
        stopRequest: AtomicBoolean,
    ): ClauseContinuation? {
        val hints = mutableListOf<String>()
        val report = clauseTurnRunner.run(
            turnId,
            clauses,
            chatClauseExecutor(convId, turnId, routed, hints, normaliseVoiceForRouting, SavedInPlace.take(text)),
            isCancelled = { stopRequest.get() },
        ) ?: return null
        Log.d(
            "KernelAI",
            "ADB_ROUTE_DECISION commandId=$turnId result=clauses n=${clauses.clauses.size} intents=${report.ranIntents.joinToString(",")}",
        )
        val spoken = mutableListOf<String>()
        // What the model is told about a failed part, so its reply can say so. Parts that ran are not repeated to it, except a
        // memory save, which the model would otherwise make again (#2956).
        val notes = mutableListOf<String>()
        clauses.takenBack?.let { notes += "The user took back a request to remember \"${it.take(SAVED_MEMORY_NOTE_CHARS)}\". It was not saved. Do not save it." }
        val handOff = report.handOff
        val stopSpeech = mutableListOf<String>()
        return withContext(NonCancellable) {
            for (outcome in report.ran) {
                when (outcome) {
                    is ClauseOutcome.Done -> {
                        appendAssistantMessageWithToolCall(
                            convId = convId,
                            content = outcome.reply,
                            skillName = outcome.intentName,
                            requestJson = outcome.requestJson,
                            isSuccess = true,
                            presentation = outcome.presentation,
                            spokenSummary = outcome.spoken,
                            speak = false,
                        )
                        spoken += (outcome.spoken ?: outcome.reply)
                        if (handOff != null) outcome.savedMemory?.let { notes += savedMemoryNote(it, handOff.handOff.orEmpty()) }
                    }
                    is ClauseOutcome.LeftApp -> {
                        // The draft or call is open in its own app, so its card says what was opened and nothing more.
                        appendAssistantMessageWithToolCall(
                            convId = convId,
                            content = outcome.reply,
                            skillName = outcome.intentName,
                            requestJson = outcome.requestJson,
                            isSuccess = true,
                            speak = false,
                        )
                        spoken += outcome.reply
                    }
                    is ClauseOutcome.Answered -> {
                        appendAssistantMessage(convId, outcome.text, shouldIndex = false, spokenSummary = outcome.text, speak = false)
                        spoken += outcome.text
                        if (outcome.intentName == FramedTurnGate.SAVE_MEMORY_SKILL) {
                            notes += "Nothing was saved. The user was asked: \"${outcome.text}\". Answer only what follows."
                        }
                    }
                    is ClauseOutcome.Failed -> {
                        if (outcome.intentName in SAVE_INTENTS) keepUserMessageIndexable(convId)
                        appendAssistantMessage(convId, outcome.message, shouldIndex = false, spokenSummary = outcome.message, speak = false)
                        // A refusal shown here is not shown again if the turn later ends through a catch or finally (#2673).
                        if (outcome.lockRefused) lockHoldDelivered = outcome.message
                        spoken += outcome.message
                        notes += "A part failed: ${outcome.message}"
                    }
                    else -> Unit
                }
            }
            // A negated part the router dropped ("don't cancel the alarm") never runs. The reply and the spoken line say so, after
            // the parts that ran (owner, 18 Dec 2026, PR #2730 review).
            clauses.skipped.forEach { part ->
                val line = QuickIntentRouter.wontLine(part)
                appendAssistantMessage(convId, line, shouldIndex = false, speak = false)
                spoken += line
            }
            // The clauses not run are named in the reply, before any question or hold, and go into the spoken line too.
            report.notRun.takeIf { it.isNotEmpty() }?.let {
                val notDone = "I haven't done the rest yet: ${it.joinToString(", ")}. Ask me again after this."
                appendAssistantMessage(convId, notDone, shouldIndex = false, speak = false)
                spoken += notDone
            }
            when (val stop = report.stop) {
                is ClauseOutcome.AskSlot -> {
                    val prompt = slotFillerManager.pendingRequestFor(convId)?.promptMessage ?: "What would you like to say?"
                    appendAssistantMessage(
                        convId,
                        prompt,
                        shouldIndex = false,
                        spokenSummary = clauseSpeechLine(spoken + prompt),
                        speak = handOff == null,
                    )
                    if (handOff == null) return@withContext null
                    stopSpeech += prompt
                }
                is ClauseOutcome.Held -> {
                    lockHoldDelivered = stop.text
                    appendAssistantMessage(convId, stop.text, shouldIndex = false, spokenSummary = stop.text, speak = false)
                    speakClauseLine(clauseSpeechLine(spoken + stop.text))
                    return@withContext null
                }
                is ClauseOutcome.NeedsCapability -> {
                    // The parts before the card and the card's own reply are one spoken line (as the Held path does).
                    presentCapabilityRequired(
                        convId = convId,
                        query = text,
                        intentName = stop.intentName,
                        params = stop.params,
                        submitMode = submitMode,
                        result = stop.result,
                        spokenPrefix = spoken.toList(),
                        speak = handOff == null,
                    )
                    if (handOff == null) return@withContext null
                    capabilitySpeech(stop.result.capabilityKey)?.let { stopSpeech += it }
                }
                is ClauseOutcome.LeftApp, is ClauseOutcome.Done, is ClauseOutcome.Failed, is ClauseOutcome.Answered,
                ClauseOutcome.HandOff, null,
                -> Unit
            }
            if (handOff == null) {
                speakClauseLine(clauseSpeechLine(spoken))
                null
            } else {
                val besideCommand = handOff.frame == QuickIntentRouter.FallThroughFrame.BesideCommand
                if (besideCommand) {
                    // The lines say all of it themselves, so the model does not repeat a failure.
                    notes.clear()
                    notes += besideCommandNote(spoken)
                }
                pendingLeadSpeech = if (activeTurnCancellationRequest.get()) "" else clauseSpeechLine(if (besideCommand) spoken else linesBesideAnswer(report, clauses, spoken))
                val note = (notes + hints).joinToString(" ").takeIf { it.isNotBlank() }
                // The question or card is on screen now. In voice it is spoken after the model's reply, as one speech, so the mic
                // that reopens for a question never opens over the reply (#2956).
                val saved = report.ran.mapNotNull { (it as? ClauseOutcome.Done)?.savedMemory }
                // The save, or that there was none, is only shown, so voice says it too: after the answer, which may be about a fall (#2956).
                val kept = when {
                    besideCommand -> null
                    saved.isNotEmpty() -> SAVED_SPEECH
                    clauses.takenBack != null -> clauses.skipped.firstOrNull()?.let(QuickIntentRouter::wontLine)
                    else -> null
                }
                pendingStopSpeech = if (activeTurnCancellationRequest.get()) "" else clauseSpeechLine(listOfNotNull(kept) + stopSpeech)
                conversationRepository.markAnswerStillToCome(convId, turnId, ProcessToken.value)
                ClauseContinuation(handOff.copy(handOffNote = note), report.ranIntents, report.failedIntents, saved)
            }
        }
    }

    /** #3384: voice says what ran before the model's answer. Not a failure, which the model tells, nor a save, which [pendingStopSpeech] has. */
    private fun linesBesideAnswer(report: ClauseReport, clauses: QuickIntentRouter.RouteResult.Clauses, spoken: List<String>): List<String> {
        if (clauses.takenBack != null) return emptyList()
        val saidLater = report.ran.mapNotNull {
            when (it) {
                is ClauseOutcome.Failed -> it.message
                is ClauseOutcome.Answered -> it.text
                is ClauseOutcome.Done -> (it.spoken ?: it.reply).takeIf { _ -> it.savedMemory != null }
                else -> null
            }
        }
        return spoken - saidLater.toSet()
    }

    /** What the model is told about a memory this turn stored: the fact, without the words it is asked to answer (#2956). */
    private fun savedMemoryNote(memory: String, asked: String): String {
        val fact = memory.substringBefore(asked.trimEnd('.', '!', '?', ' ')).trim().ifBlank { memory }
        return "Already saved to memory, and the user has seen it: \"${fact.take(SAVED_MEMORY_NOTE_CHARS)}\". " +
            "Do not save it again and do not mention saving it. Answer only what follows."
    }

    /**
     * What the model is told about the words after a command that ran (#3167): often someone else in the room. [shown] are the lines
     * the user has seen.
     */
    private fun besideCommandNote(shown: List<String>): String {
        val seen = clauseSpeechLine(shown).take(SAVED_MEMORY_NOTE_CHARS).takeIf { it.isNotBlank() }
            ?.let { "The user's command is dealt with, and the user has seen this: \"$it\" Do not mention it. " }.orEmpty()
        return seen + "The words that follow were heard after the command and may be someone else talking. If they ask something, answer it " +
            "briefly. If someone may be hurt or in danger, help. If they make no sense, say only a few friendly words: do not explain, " +
            "and do not ask the user to repeat anything. You cannot do anything else in this reply, so never say that you did."
    }

    /** The spoken line of a permission card shown beside a model reply (#2956). The location question is never spoken. */
    private fun capabilitySpeech(capability: CapabilityKey): String? = when (capability) {
        CapabilityKey.WeatherCurrentLocation -> null
        CapabilityKey.CalendarLookup, CapabilityKey.CalendarWrite -> calendarPermissionReply(capability, retryOnGrant = true)
        else -> capability.requiredReply()
    }

    /**
     * [reply] without a text-form save_memory call for what this turn already stored, or the user took back (#2956). The words around the call
     * are the answer. With no words left, the blank-reply retry asks the model again.
     */
    private fun withoutRepeatedSave(reply: String, gate: FramedTurnGate?): String {
        if (gate == null) return reply
        val call = ToolCallExtractor.saveMemoryCall(reply) ?: return reply
        return if (gate.quietSaveAnswer(call.content) != null) reply.removeRange(call.range).trim() else reply
    }

    private fun speakClauseLine(line: String) {
        speakAssistantReplyIfNeeded(line, spokenOverride = line)
    }

    /**
     * The executor for one joined request's clauses. Each clause takes the steps the single path takes for it: slot
     * validation, then the skill through [SkillOutcomeEvents] (so the lock gate applies). [hints] collects what the model is
     * told about a clause that falls through to it.
     */
    private fun chatClauseExecutor(
        convId: String,
        userMsgId: String,
        routed: String,
        hints: MutableList<String>,
        voice: Boolean,
        savedInPlace: Map<QuickIntentRouter.MatchedIntent, String>,
    ): ClauseExecutor = ClauseExecutor { result ->
        when (result) {
            is QuickIntentRouter.RouteResult.NeedsSlot -> askClauseSlot(
                convId,
                PendingSlotRequest(
                    intentName = result.intent.intentName,
                    existingParams = result.intent.params,
                    missingSlot = result.missingSlot,
                ),
            )
            is QuickIntentRouter.RouteResult.RegexMatch -> savedInPlace[result.intent]
                ?.let { reply -> clauseDone(result.intent.intentName, reply, SkillResult.Success(reply), result.intent.params) }
                ?: executeRegexClause(convId, userMsgId, result.intent, routed, hints, voice)
            else -> ClauseOutcome.HandOff
        }
    }

    private fun askClauseSlot(convId: String, request: PendingSlotRequest): ClauseOutcome {
        reaskEchoPrompt = null
        clearPendingStatesForSkillQuestion()
        slotFillerManager.startSlotFill(convId, request)
        return ClauseOutcome.AskSlot(request)
    }

    /** Opening a skill's question replaces the other open questions: a yes no longer means the older one (#2980). */
    private fun clearPendingStatesForSkillQuestion() {
        pendingConfirmationIntent = null
        forgetMemoryPending?.clear()
        pendingPlaceDidYouMean = null
    }

    /**
     * A skill's SlotQuestion, from any chat dispatch (#2980): the question waits in a slot for the reply, and its prompt
     * is the assistant's message. Used by every dispatch site, so each one opens a question the same way.
     */
    private suspend fun openSkillQuestion(
        convId: String,
        skillName: String,
        callParams: Map<String, String>,
        request: PendingSlotRequest,
    ) {
        clearPendingStatesForSkillQuestion()
        slotFillerManager.startSlotFill(convId, request)
        appendAssistantMessageWithToolCall(
            convId = convId,
            content = request.promptMessage,
            skillName = skillName,
            requestJson = callParams.toString(),
            isSuccess = true,
            spokenSummary = request.promptMessage,
            // A question is not a result, so it is not indexed for recall (review r1 M4).
            indexed = false,
        )
    }

    private suspend fun executeRegexClause(
        convId: String,
        userMsgId: String,
        intent: QuickIntentRouter.MatchedIntent,
        routed: String,
        hints: MutableList<String>,
        voice: Boolean,
    ): ClauseOutcome {
        // A planner start and a forget question are model turns in the single path too. A forget question also arms the
        // confirm state (rearmForgetQuestion), which only the single path sets, so a joined request hands it to the model.
        if (intent.intentName == "start_meal_planner" || intent.intentName == "forget_memory") return ClauseOutcome.HandOff
        // The single path does not run a calendar event with no title: it steers the model. A joined request hands it off.
        if (intent.intentName == "create_calendar_event" && intent.params["title"].isNullOrBlank()) return ClauseOutcome.HandOff
        // #2772: a voice joined clause that adds to a shopping or grocery list gets the homophone fix, as the single path does.
        val intentParams = VoiceCommandNormalizer.groceryListParams(intent.intentName, intent.params, voice = voice)
        val directSkill = skillRegistry.get(intent.intentName)
        val (skill, callParams) = when {
            directSkill != null -> directSkill to intentParams
            else -> skillRegistry.get("run_intent") to (mapOf("intent_name" to intent.intentName) + intentParams)
        }
        // The check validateBeforeDispatch makes, without its bubble: the failure message becomes this clause's bubble.
        slotValidationRegistry.validateParams(intent.intentName, callParams)?.let {
            // #2965: a validator's rejected value opens its contract question, and the run stops there as for a slot ask.
            quickIntentRouter.pendingSlotFor(intent.intentName, callParams - "intent_name")?.let { request ->
                return askClauseSlot(convId, request)
            }
            return ClauseOutcome.Failed(
                intent.intentName,
                it.errorMessage ?: "Sorry, I didn't understand that value. Please try again.",
            )
        }
        if (skill == null) return ClauseOutcome.HandOff
        val skillResult = SkillOutcomeEvents.execute(skill, callParams, IntentRoute.QUICK_REGEX, sourceMessageIds = listOf(userMsgId))
        // A part that ran stores its call with its card.
        if (skillResult !is SkillResult.Success && skillResult !is SkillResult.DirectReply) ranCall = intent.intentName to callParams
        placeQuestionOffers?.take()?.let { pendingPlaceDidYouMean = it.shapedAfter(routed) }
        return when (skillResult) {
            is SkillResult.DirectReply ->
                // #2956: a memory save answers directly only to ask a question ("What's the recipe?"). Nothing was stored.
                if (intent.intentName == FramedTurnGate.SAVE_MEMORY_SKILL) {
                    ClauseOutcome.Answered(intent.intentName, skillResult.content)
                } else {
                    clauseDone(intent.intentName, skillResult.content, skillResult, callParams)
                }
            is SkillResult.Success -> clauseDone(intent.intentName, skillResult.content, skillResult, callParams)
            is SkillResult.Failure -> failedClause(intent.intentName, skillResult, callParams, hints)
            is SkillResult.CapabilityRequired -> ClauseOutcome.NeedsCapability(skillResult, intent.intentName, callParams)
            // #2789 — a clause that found several candidates opens a slot, as the single path does.
            is SkillResult.SlotQuestion -> askClauseSlot(convId, skillResult.request)
            else -> ClauseOutcome.HandOff
        }
    }

    /** A failed skill, read as the single path reads it. A refused part fails; a held part stops the run; a fall-through hands off. */
    private fun failedClause(
        intentName: String,
        failure: SkillResult.Failure,
        params: Map<String, String>,
        hints: MutableList<String>,
    ): ClauseOutcome {
        // The lock refused this part with the opt-in off: it fails with its usual unlock line, and the other parts still run.
        if (failure.technicalDetail == LockedActionGate.REFUSED_DETAIL) {
            return ClauseOutcome.Failed(intentName, failure.error, lockRefused = true)
        }
        // A held part (opt-in on, asked) stops the run until the user answers.
        failure.lockGateHoldText()?.let { return ClauseOutcome.Held(it) }
        if (failure.fallThroughToModel) {
            fallThroughHint(intentName, params)?.let { hints += it }
            return ClauseOutcome.HandOff
        }
        missingListReplyFor(intentName, params, failure.error)?.let { return ClauseOutcome.Answered(intentName, it) }
        showSettingsActionsFor(failure)
        return ClauseOutcome.Failed(intentName, failure.error)
    }

    /** A clause that ran: an app-opening clause (a draft, a call, another app or a panel) stops the run after it. */
    private fun clauseDone(
        intentName: String,
        reply: String,
        result: SkillResult,
        callParams: Map<String, String>,
    ): ClauseOutcome =
        if (intentName in AppLaunchIntents.LEAVES_APP) {
            ClauseOutcome.LeftApp(intentName, reply, requestJson = callParams.toString())
        } else {
            ClauseOutcome.Done(
                intentName = intentName,
                reply = reply,
                spoken = spokenSummaryFrom(result),
                requestJson = callParams.toString(),
                presentation = (result as? SkillResult.DirectReply)?.presentation ?: (result as? SkillResult.Success)?.presentation,
                savedMemory = callParams["content"]?.takeIf { intentName == FramedTurnGate.SAVE_MEMORY_SKILL && result is SkillResult.Success },
            )
        }

    private fun spokenSummaryFrom(result: SkillResult): String? = when (result) {
        is SkillResult.DirectReply -> result.spokenSummary ?: result.presentation?.toSpokenSummary()
        is SkillResult.Success -> result.spokenSummary ?: result.presentation?.toSpokenSummary()
        else -> null
    }

    private fun withVoiceSettingsHint(message: String): String {
        if (message.contains("Settings -> Voice")) return message
        return "$message Check Settings -> Voice if this keeps happening."
    }

    /**
     * Returns true if [query] looks like a tool-routable request that doesn't benefit from
     * the full Jandal personality or episodic RAG context (#438, #481).
     *
     * Used to switch to [IdentityTier.MINIMAL] and skip RAG injection for device-action
     * and tool-calling queries, freeing ~1000 tokens for tool-call reasoning.
     */
    private fun looksLikeToolQuery(query: String): Boolean = com.kernel.ai.feature.chat.looksLikeToolQuery(query)

    private fun looksLikeAnaphora(text: String): Boolean = com.kernel.ai.feature.chat.looksLikeAnaphora(text)

    private fun looksLikeImportantDateFact(text: String): Boolean =
        com.kernel.ai.feature.chat.looksLikeImportantDateFact(text)
    private fun looksLikeToolFollowUp(
        text: String,
        previousUser: String?,
        previousAssistant: String?,
    ): Boolean = com.kernel.ai.feature.chat.looksLikeToolFollowUp(text, previousUser, previousAssistant)

    private fun looksLikeToolConfirmation(response: String, savedMemory: String?): Boolean =
        com.kernel.ai.feature.chat.looksLikeToolConfirmation(response, savedMemory)

    private fun looksLikeRawToolCall(response: String): Boolean =
        com.kernel.ai.feature.chat.looksLikeRawToolCall(response)

    /** Speech gate: the shape-only check on a native reply (#2589), otherwise the full raw-call check. */
    private fun rawForSpeech(text: String, shapeOnly: Boolean): Boolean =
        if (shapeOnly) looksLikeToolCallShape(text) else looksLikeRawToolCall(text)
    /** Current active model, exposed for in-chat settings controls. */
    val currentModel: StateFlow<KernelModel?> =
        activeModelState.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Snapshot of the currently active model settings, used by the settings overlay. */
    val activeModelSettings: StateFlow<ModelSettingsEntity?> = _activeModelSettings.asStateFlow()

    /** Returns hardware-aware defaults without persisting them, for the in-chat settings draft. */
    fun defaultModelSettings(modelId: String): ModelSettingsEntity =
        modelSettingsRepository.defaultSettings(modelId)

    /** True while [applyModelSettingsAndStartNewChat] is in-flight. */
    val isApplyingSettings: StateFlow<Boolean> = _isApplyingSettings.asStateFlow()

    /**
     * Emits `true` on successful settings apply, `false` on failure.
     * Consumed by the UI to dismiss the settings sheet on success.
     */
    val settingsApplyCompleted: SharedFlow<Boolean> = _settingsApplyCompleted.asSharedFlow()

    /**
     * Apply conversation-scoped model settings and start a fresh chat session
     * without restarting the app.
     *
     * The engine stays warm — only the conversation is recreated with the new
     * [ModelConfig] derived from [draft]. The following settings are applied:
     * temperature, top-p, top-k, thinking mode.
     *
     * Engine-level settings (model path, backend, max tokens, speculative decoding)
     * are **not** changed — those require a full [initEngineWhenReady] cycle.
     *
     * On success the settings sheet should be dismissed; on failure [ChatUiState.error]
     * is set with a descriptive message.
     */
    fun applyModelSettingsAndStartNewChat(draft: ModelSettingsEntity) {
        viewModelScope.launch {
            _isApplyingSettings.value = true
            try {
                val model = activeModel ?: run {
                    _error.value = "Cannot apply settings: no active model"
                    _settingsApplyCompleted.emit(false)
                    return@launch
                }
                val modelPath = downloadManager.getModelPath(model) ?: run {
                    _error.value = "Cannot apply settings: model file not found"
                    _settingsApplyCompleted.emit(false)
                    return@launch
                }

                // 1. Cancel active generation
                activeTurnCancellationRequest.set(true)
                inferenceEngine.cancelGeneration()

                // 2. Stop/clear voice input/output state
                stopVoicePlayback()
                _voiceMode.value = null
                pendingVoiceReply = false
                clearChatVoiceCapture(discard = true)
                voiceOutputController.stop()
                _voiceCaptureState.value = VoiceCaptureState.Idle
                _voicePlaybackState.value = VoicePlaybackState.Idle

                // 3. Capture the pre-apply active settings for engine-scoped field carry-over
                //    (contextWindowSize/maxTokens, speculativeDecodingEnabled) BEFORE
                //    overwriting _activeModelSettings with the draft (#961).
                val preApplyActiveSettings = _activeModelSettings.value

                // 4. Build fresh ModelConfig from active model + draft settings
                //    Only conversation-scoped fields are changed (temperature, top-p,
                //    top-k, thinking). Engine-level fields (backend, maxTokens,
                //    speculativeDecoding) carry over from the active model's current
                //    config — draft values must NOT be used for those (#961).
                val newConfig = ModelConfig(
                    modelPath = modelPath,
                    systemPrompt = buildSystemPrompt(),
                    maxTokens = preApplyActiveSettings?.contextWindowSize ?: DEFAULT_MAX_TOKENS,
                    temperature = draft.temperature,
                    topP = draft.topP,
                    topK = draft.topK,
                    thinkingEnabled = draft.showThinkingProcess,
                    speculativeDecodingEnabled = preApplyActiveSettings?.speculativeDecodingEnabled ?: true,
                    toolProvider = toolProvider,
                )

                // 5. Reconfigure the engine conversation with new settings FIRST,
                //    before persisting. This way, if reconfigure throws, nothing has
                //    been persisted or mutated — the apply is atomic (#961, #1253 review).
                inferenceEngine.reconfigureConversation(newConfig)

                // 6. Persist draft settings and update reactive state.
                //    Only reached when reconfigureConversation succeeded — so the
                //    persisted settings and engine state are consistent.
                modelSettingsRepository.saveSettings(draft)
                _activeModelSettings.value = draft
                _showThinkingProcess.value = draft.showThinkingProcess

                // 6. Start a fresh conversation record
                val id = conversationRepository.createConversation()
                conversationId = id

                // 7. Clear all transient chat state for the new conversation
                _messages.value = emptyList()
                replaceInputText("")
                _error.value = null
                _conversationTitle.value = null
                titleGenerationStarted = false
                titleIsPlaceholder = false

                // 8. Reset token/context counters and replay flags
                clearContextEstimates()
                turnsSinceReset = 0
                historyReplayReason = null
                // The conversation is recreated, so no history is in it: the live window starts empty (#2875, F4).
                startLiveWindow(null)
                pendingConfirmationIntent = null
                forgetMemoryPending?.clear()

                // 9. Rebuild system prompt now that backend + settings are resolved
                val personal = LockedActionGate.personalReadsAllowed()
                installSystemPrompt(buildSystemPrompt(includeProfile = personal), personal = personal)
                // The chat is empty after the reset above, so nothing replays and the install is recorded (#1703, F5).
                recordConversationEpoch()

                Log.i(TAG, "Settings applied and new conversation started for ${model.modelId}")
                _settingsApplyCompleted.emit(true)
            } catch (e: CancellationException) {
                _settingsApplyCompleted.emit(false)
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "applyModelSettingsAndStartNewChat failed", e)
                _error.value = "Failed to apply settings: ${e.message}"
                _settingsApplyCompleted.emit(false)
            } finally {
                _isApplyingSettings.value = false
            }
        }
    }

    /** Persist thinking mode for the current model and update active settings snapshot. */
    fun setThinkingEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val model = activeModel ?: return@launch
            val settings = modelSettingsRepository.getSettings(model.modelId)
            modelSettingsRepository.saveSettings(settings.copy(showThinkingProcess = enabled))
            _activeModelSettings.value = _activeModelSettings.value?.copy(showThinkingProcess = enabled)
            if (inferenceEngine.isReady.value) {
                _showThinkingProcess.value = enabled
            }
        }
    }

    /** Persist temperature for the current model and update active settings snapshot. */
    fun setTemperature(temp: Float) {
        viewModelScope.launch {
            val model = activeModel ?: return@launch
            val settings = modelSettingsRepository.getSettings(model.modelId)
            modelSettingsRepository.saveSettings(settings.copy(temperature = temp))
            _activeModelSettings.value = _activeModelSettings.value?.copy(temperature = temp)
        }
    }

    /** Persist top-P for the current model and update active settings snapshot. */
    fun setTopP(topP: Float) {
        viewModelScope.launch {
            val model = activeModel ?: return@launch
            val settings = modelSettingsRepository.getSettings(model.modelId)
            modelSettingsRepository.saveSettings(settings.copy(topP = topP))
            _activeModelSettings.value = _activeModelSettings.value?.copy(topP = topP)
        }
    }

    /** Persist top-K for the current model and update active settings snapshot. */
    fun setTopK(topK: Int) {
        viewModelScope.launch {
            val model = activeModel ?: return@launch
            val settings = modelSettingsRepository.getSettings(model.modelId)
            modelSettingsRepository.saveSettings(settings.copy(topK = topK))
            _activeModelSettings.value = _activeModelSettings.value?.copy(topK = topK)
        }
    }

    /** Reset current model settings to hardware-aware defaults and update snapshot. */
    fun resetModelSettings() {
        viewModelScope.launch {
            val model = activeModel ?: return@launch
            val defaults = modelSettingsRepository.resetToDefaults(model.modelId)
            _activeModelSettings.value = defaults
        }
    }

    /**
     * Returns true when [text] is an explicit anaphoric save-memory request such as
     * "remember that", "can you remember this", "save that" with no factual content
     * following the pronoun — the referent must be resolved from the previous user turn.
     */
    private fun isAnaphoricSaveRequest(text: String): Boolean = com.kernel.ai.feature.chat.isAnaphoricSaveRequest(text)

    /**
     * Returns true when [text] looks like a short concrete personal fact that a user would
     * reasonably want stored in memory — e.g. "I don't like aubergines", "My dog is called Biscuit".
     */
    private fun looksLikePersonalFact(text: String): Boolean = com.kernel.ai.feature.chat.looksLikePersonalFact(text)

    private suspend fun dispatchAnaphoricListAdd(
        userMessage: String,
        previousUserMessage: String?,
        convId: String,
        submitMode: SubmitMode,
    ): Boolean {
        return when (
            val resolution = AnaphoricListAddResolver.resolve(userMessage, previousUserMessage)
        ) {
            null -> false
            is AnaphoricListAddResolver.Result.Ask -> {
                Log.d("KernelAI", "AnaphoricListAdd: clarification_required")
                appendAssistantMessage(convId, resolution.question, shouldIndex = false)
                true
            }
            is AnaphoricListAddResolver.Result.Add -> {
                val intentName = if (resolution.items.size == 1) "add_to_list" else "bulk_add_to_list"
                val intentParams = if (resolution.items.size == 1) {
                    mapOf(
                        "intent_name" to intentName,
                        "item" to resolution.items.single(),
                        "list_name" to resolution.listName,
                    )
                } else {
                    mapOf(
                        "intent_name" to intentName,
                        "items" to org.json.JSONArray(resolution.items).toString(),
                        "list_name" to resolution.listName,
                    )
                }
                if (!validateBeforeDispatch(intentName, intentParams, convId)) return true

                val runIntent = skillRegistry.get("run_intent")
                if (runIntent == null) {
                    appendAssistantMessage(
                        convId,
                        "I couldn't add that to your list just now.",
                        shouldIndex = false,
                    )
                    return true
                }

                Log.d("KernelAI", "AnaphoricListAdd: resolved item_count=${resolution.items.size}")
                when (val result = SkillOutcomeEvents.execute(runIntent, intentParams, IntentRoute.OTHER)) {
                    is SkillResult.SlotQuestion -> {
                        openSkillQuestion(convId, intentName, intentParams, result.request)
                        return true
                    }
                    is SkillResult.DirectReply -> appendAssistantMessageWithToolCall(
                        convId = convId,
                        content = result.content,
                        skillName = intentName,
                        requestJson = intentParams.toString(),
                        isSuccess = true,
                        presentation = result.presentation,
                        spokenSummary = spokenSummaryFrom(result),
                    )
                    is SkillResult.Success -> appendAssistantMessageWithToolCall(
                        convId = convId,
                        content = result.content,
                        skillName = intentName,
                        requestJson = intentParams.toString(),
                        isSuccess = true,
                        presentation = result.presentation,
                        spokenSummary = spokenSummaryFrom(result),
                    )
                    is SkillResult.Failure -> appendAssistantMessage(
                        convId,
                        result.error,
                        shouldIndex = false,
                    )
                    is SkillResult.CapabilityRequired -> presentCapabilityRequired(
                        convId = convId,
                        query = userMessage,
                        intentName = intentName,
                        params = intentParams,
                        submitMode = submitMode,
                        result = result,
                    )
                    else -> appendAssistantMessage(
                        convId,
                        "I couldn't add that to your list just now.",
                        shouldIndex = false,
                    )
                }
                true
            }
        }
    }

    /**
     * Validates intent params against [SlotValidationRegistry] before dispatch.
     *
     * Checks every param value against registered validators for the intent.
     * On first failure, appends a user-facing clarification message and returns
     * false to prevent dispatch. When every param passes (or has no registered
     * validator), returns true so execution proceeds normally.
     *
     * This is the shared guard for ALL dispatch paths — direct intent matches,
     * recovery-origin dispatches, and anaphoric references.
     *
     * #2965: the validator's question opens its slot, so the next message answers it instead of going to the model.
     */
    private suspend fun validateBeforeDispatch(
        intentName: String,
        params: Map<String, String>,
        convId: String,
        recoveryOrigin: Boolean = false,
    ): Boolean {
        val effectiveIntent = if (intentName == "run_intent") {
            params["intent_name"] ?: intentName
        } else {
            intentName
        }

        val invalidResult = slotValidationRegistry.validateParams(effectiveIntent, params)
        if (invalidResult != null) {
            val message = invalidResult.errorMessage
                ?: "Sorry, I didn't understand that value. Please try again."
            Log.d("KernelAI", "SlotValidation: blocked $effectiveIntent — $message")
            openValidatorSlot(convId, effectiveIntent, params, recoveryOrigin)
            appendAssistantMessage(convId, message, shouldIndex = false)
            return false
        }
        return true
    }

    /**
     * #2965: opens the slot question for a value a validator rejected, with the intent's other params kept. Only the
     * contract decides the question ([QuickIntentRouter.pendingSlotFor]); a slot with no contract opens nothing, as
     * before. A recovery-origin dispatch keeps its recovery flag, so a high-risk completion still asks first.
     */
    private fun openValidatorSlot(
        convId: String,
        intentName: String,
        params: Map<String, String>,
        recoveryOrigin: Boolean,
    ) {
        // #2979: the retry cap ended a question on this reply. The reply is still handled as a turn, but its refusal does not reopen it.
        if (slotFillerManager.takeCapEnded(convId)) return
        val request = quickIntentRouter.pendingSlotFor(intentName, params - "intent_name") ?: return
        Log.d("KernelAI", "SlotValidation: $intentName opens ${request.missingSlot.name} question")
        reaskEchoPrompt = null
        if (recoveryOrigin) slotFillerManager.markRecovery(convId)
        slotFillerManager.startSlotFill(convId, request.copy(isRecovery = recoveryOrigin))
    }
}

/** #2703: a command that waits for a yes to "Do you want me to start it now?". */
private const val LATER_SOURCE = "later_action"

/** #3157: a snake_case tool or intent name such as "cancel_alarm", which is never a reply to show. */
private val RAW_TOOL_NAME = Regex("[a-z]+(?:_[a-z0-9]+)+")

/** A reply that is only the app's own tool or intent name (#2583), not any snake_case word such as "user_name". */
private fun isRawToolName(text: String): Boolean =
    RAW_TOOL_NAME.matches(text) && (text in com.kernel.ai.core.skills.RawToolCallNames.all || text in com.kernel.ai.core.skills.RawToolCallNames.intents)
private const val LATER_REQUEST = "request"

/** Replay reasons for rebuilds not caused by the context filling up. They use the RARE budget (#1703). */
private val RARE_REPLAY_REASONS = setOf(
    "restoredChat", "externalRebuild", "systemPromptInstall", "fullPromptInstall", "userStop",
    "blankResponseRetry", "loadSkillAbort", "mealPlanner", "titleGeneration",
)

/** #3053: the retry after a refused calendar create asks for a plain answer, never a tool call. */
private const val CALENDAR_REFUSAL_RETRY_CORRECTION =
    "[System: The user did not ask for a calendar event, so nothing was added. Answer the user's message in plain words. " +
        "Do not call a tool, and do not say that anything was added or changed.]"

/** #3167: the retry after a call that the framed gate refused and no text. */
private const val GATE_REFUSAL_RETRY_CORRECTION =
    "[System: You cannot do anything on the phone in this reply. Answer the user's message in plain words. " +
        "If someone may be hurt or in danger, say what to do now. Do not call a tool, and do not say that anything was done.]"

/** What voice says for a memory card in a turn that the model also answers (#2956). */
private const val SAVED_SPEECH = "I've saved that."

/** #2956: how much of a stored memory the model's hand-off note quotes. */
private const val SAVED_MEMORY_NOTE_CHARS = 300

/** C2 correction prepended to the prompt when a hallucination retry is attempted (#487). */
private const val HALLUCINATION_RETRY_CORRECTION =
    "[System: Your previous response was blocked. It appeared to describe performing an action " +
        "without actually calling the required tool function. You MUST call the appropriate tool — " +
        "do not narrate results. If the tool is unavailable, say so honestly.]"

private const val RAW_TOOL_CALL_RETRY_CORRECTION =
    "[System: Your previous response was blocked. It emitted raw tool-call syntax into chat " +
        "instead of executing the tool. Do NOT print <|tool_call> tokens, JSON tool calls, " +
        "call:name{...}, or bare name(...) function text. Silently call the appropriate native tool " +
        "function and then answer with " +
        "the final user-facing result only.]"

/** #3208: true whether or not the user asked for something. */
private const val NOTHING_CHANGED_REPLY = "Sorry, that didn't work, and nothing was changed. Could you say it again?"
private const val NOTHING_CHANGED_LINE = "\n\nNothing was changed on your phone."
private const val LEAKED_SAVE = "savememory"

/** #2609: retry correction for a non-tool turn, which asks for a plain-text answer rather than a tool call. */
private const val RAW_TOOL_CALL_PLAIN_TEXT_RETRY_CORRECTION =
    "[System: Your previous response was blocked. It contained tool-call syntax. Do not print tool-call " +
        "syntax. Answer in plain text, and put code identifiers in backticks.]"

private const val SYSTEM_ONLY_TOOL_RETRY_CORRECTION =
    "[System: You already loaded internal tool instructions. Do NOT quote, summarise, or paste " +
        "those instructions into chat. Use them silently and answer the user's original request " +
        "in natural language only.]"

/**
 * Correction for an incomplete tool chain: load_skill was called but no executable
 * tool followed. The model needs to use the loaded instructions and call the
 * appropriate native tool, not merely describe or confirm the action.
 */
private const val INCOMPLETE_CHAIN_CORRECTION =
    "[System: You successfully loaded the required internal tool instructions, but you " +
        "have not executed the user's requested action. Use those instructions now and call " +
        "the appropriate executable native tool. Do not merely describe or confirm the action. " +
        "After the tool returns, provide only the final user-facing result.]"

/**
 * Wording used when no executable tool was invoked or a tool result is blank.
 * Matches the wording used in persistHonestActionFailure().
 */
private const val HONEST_ACTION_FAILURE =
    "I wasn't able to complete that action — please try again, or try phrasing it differently."

/** Wording when a native context overflow ends a reply that no tool ran in (#2409). */
private const val CONTEXT_OVERFLOW_REPLY =
    "That chat got too long for me to finish. Please try again, or start a new chat."

/** Wording when a turn cannot fit the context window even after its history and optional sections are dropped (#2410). */
private const val CONTEXT_TOO_LARGE_REPLY =
    "That message is too long for this chat's context window, even with the history removed. Shorten it, or start a new chat."

/** Wording when the window cannot hold the assistant's instructions, even with no history and only this message (#2410, M2). */
private const val CONTEXT_WINDOW_TOO_SMALL_REPLY =
    "This chat's context window is too small for the assistant's instructions. Increase the context window in Settings, then try again."

/** Wording when a native context overflow ends a reply after a tool already ran (#2409). */
private const val TOOL_RAN_REPLY_UNFINISHED = "The action ran, but I couldn't finish the reply."

/** Wording when generation fails for a reason the user did not cause, before any output (#1703, review M4). */
private const val GENERATION_FAILED_REPLY = "I couldn't finish that reply. Please try again."
private const val PLANNER_STOPPED_REPLY = "Stopped."

/** Wording when the OS refuses the reply's background start: no model output exists (#2000, #2293). */
private const val BACKGROUND_START_REFUSED_REPLY =
    "I couldn't finish that in the background. Ask me again with Jandal open."

/**
 * Returns true if a tool call result should be indexed in episodic RAG memory.
 *
 * Device actions, weather, and system info are ephemeral — indexing them causes the
 * model to surface stale device state as facts in future turns (#614). Knowledge
 * results (e.g. Wikipedia via run_js) are worth recalling.
 */
private fun shouldIndexToolCallResult(skillName: String): Boolean {
    // Recovered intents are device actions (transient) — never indexable.
    if (skillName.startsWith("Recovered: ")) return false
    return when (skillName) {
        "forget_memory", "confirm_forget_memory", "undo_forget",  // #2939: forget replies quote the fact they act on
        "run_intent",       // device actions — transient state, not facts
        "get_weather",      // ephemeral — must always call live
        "get_system_info",  // ephemeral — time/date always stale
        "load_skill",       // meta-tool — no content value
        "save_memory",      // memory system handles indexing separately
        "search_memory",    // read-only, no new content
        -> false
        else -> true        // run_js (wikipedia etc.) — knowledge worth recalling
    }
}


private fun isSystemOnlyToolCall(skillName: String): Boolean = skillName == "load_skill"

private fun ToolCallInfo.toVisibleToolCallInfo(): ToolCallInfo {
    if (skillName == "query_wikipedia") {
        return copy(resultText = com.kernel.ai.core.skills.toVisibleWikipediaEvidenceResult(resultText))
    }
    if (skillName == "search_memory") return copy(resultText = toVisibleMemorySearchResult(resultText))
    if (!isSystemOnlyToolCall(skillName)) return this
    val loadedSkillName = runCatching {
        org.json.JSONObject(requestJson).optString("skill_name").takeIf { it.isNotBlank() }
    }.getOrNull()
    val displayName = loadedSkillName?.replace('_', ' ')
    val summary = if (displayName != null) {
        "Loaded internal instructions for $displayName."
    } else {
        "Loaded internal instructions."
    }
    val title = if (displayName != null) {
        "Loaded $displayName instructions"
    } else {
        "Loaded skill instructions"
    }
    return copy(
        resultText = summary,
        presentation = ToolPresentation.Status(
            icon = "🧠",
            title = title,
            subtitle = "Internal step used to answer this question.",
        ),
        spokenSummary = null,
    )
}

private fun fallbackSystemOnlyToolReply(userText: String): String =
    if (userText.trim().endsWith("?")) {
        "Yes — I can help with that. Tell me what you'd like to do."
    } else {
        "I can help with that. Tell me what you'd like to do."
    }

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_073_741_824L -> "%.1f GB".format(bytes / 1_073_741_824.0)
    bytes >= 1_048_576L -> "%.0f MB".format(bytes / 1_048_576.0)
    else -> "$bytes B"
}

/**
 * Slots whose reply a timer mishear can change: a time or a duration (#2167). Their replies stay Command so the
 * timer rules run. Any other pending slot is free text (a message body, a note, a list item), so it is SlotReply and
 * the timer rules never rewrite it.
 */
internal val TIMER_REPLY_SLOTS: Set<String> = setOf("time", "time_of_day", "duration", "duration_seconds")

/**
 * #2877: slots whose reply is saved or sent as the user's own words: reminder, note, memory and list-item text, a message, an
 * email subject or body, a title or a label. Names to look up (a contact, a list, an app, a place) and times are not here.
 */
private val FREE_TEXT_SLOTS: Set<String> = setOf("item", "content", "message", "body", "subject", "title", "label")

/**
 * #2877: whether the reply to [slotName] of [intentName] is the user's own words, so a cut-off reply would be saved or sent
 * cut off. Removing an important date names a saved one, so its label is a short answer.
 */
internal fun isFreeTextAnswer(intentName: String, slotName: String?): Boolean =
    slotName in FREE_TEXT_SLOTS && intentName != "remove_important_date"

/**
 * The capture mode for a chat mic press (#2167). A pending timer or duration slot is Command, a free-text slot is
 * SlotReply, a pending "did you mean" yes/no is Command, and any other press is a Dictation.
 */
internal fun chatCaptureModeFor(pendingSlot: String?, placeDidYouMeanPending: Boolean): VoiceCaptureMode = when {
    pendingSlot != null && pendingSlot in TIMER_REPLY_SLOTS -> VoiceCaptureMode.Command
    pendingSlot != null -> VoiceCaptureMode.SlotReply
    placeDidYouMeanPending -> VoiceCaptureMode.Command
    else -> VoiceCaptureMode.Dictation
}

/**
 * #2865: whether a chat mic press answers a spoken yes/no confirm, so a partial may stand in for it on native STT.
 * Covers a "did you mean", a pending confirmation intent (forget-memory, recovery, classifier offer) and a held
 * locked action's answer. A pending slot always wins: a slot answer is free text, never a yes/no confirm.
 */
/** #2865: the error a promoted partial reports when it does not answer the open yes/no confirm. */
internal const val PARTIAL_NOT_ANSWER_MESSAGE = "Android speech recognition stopped before returning a result."

/** #3127: said and shown when the words heard before the recogniser failed are put in the text box. */
internal const val HEARD_TEXT_NOTICE = "I may have missed part of that. Check it, then send it."

/** #2865: openers a cut-off command starts with. Alone they are never an answer to a place question. */
private val PARTIAL_BARE_OPENERS = setOf("please", "ok", "okay", "sure")

internal fun chatCaptureShortAnswerFor(
    pendingSlot: String?,
    placeDidYouMeanPending: Boolean,
    confirmationPending: Boolean,
    lockedHoldIn: Boolean,
): Boolean = pendingSlot == null && (placeDidYouMeanPending || confirmationPending || lockedHoldIn)

/** The gate's own text when [this] is a call the lock screen held or refused (#2673), else null. */
internal fun SkillResult.lockGateHoldText(): String? =
    (this as? SkillResult.Failure)
        ?.takeIf { it.technicalDetail == LockedActionGate.REFUSED_DETAIL || it.technicalDetail == "locked_voice_yes" }
        ?.error

/** [line] spoken alone, or joined after the parts before it (as one line). */
internal fun spokenWith(prefix: List<String>, line: String): String =
    if (prefix.isEmpty()) line else clauseSpeechLine(prefix + line)

/**
 * The one spoken line for a joined request: its parts in order, blanks dropped, and a full stop added to a part that does not
 * end a sentence (ADR 0023 step 2).
 */
internal fun clauseSpeechLine(parts: List<String>): String =
    parts.map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString(" ") { if (it.last() in ".!?") it else "$it." }

/**
 * The conversation before this turn, for the model's history and replay. [userMsgId] is the current user message; its
 * clause cards and placeholder come after it and are not history. Falls back to dropping the last two when it is not found.
 */
internal fun priorHistory(messages: List<ChatMessage>, userMsgId: String): List<ChatMessage> {
    val index = messages.indexOfFirst { it.id == userMsgId }
    val before = if (index < 0) messages.dropLast(2) else messages.take(index)
    return dropForgottenExchanges(before.filterNot { it.role == ChatMessage.Role.ASSISTANT && it.content == INTERRUPTED_TURN_NOTICE })
}

/** #2939: the user message of the turn a forget flow handled: the last user message in the chat. */
internal fun forgetTurnUserMessageId(messages: List<ChatMessage>): String? =
    messages.lastOrNull { it.role == ChatMessage.Role.USER }?.id

/** The talk of one forget (#2939): its [request], and Jandal's [replies] from its question on. */
internal class ForgetTalk(val request: ChatMessage?, val replies: List<String>)

/**
 * #2939: the talk of the forget with the reply [replyId] in this chat. After that reply only [deleteReplies] belong to it. No
 * message of the user but the request is part of it, so nothing that they said goes without being shown.
 */
internal fun forgetTalk(messages: List<ChatMessage>, replyId: String, deleteReplies: List<String>): ForgetTalk {
    val end = messages.indexOfFirst { it.id == replyId }
    if (end < 0) return ForgetTalk(null, emptyList())
    val question = (end downTo 0).takeWhile { messages[it].forgetState == ForgetState.COMMAND }.firstOrNull { messages[it].toolCall?.skillName == "forget_memory" }
    val request = question?.let { messages.getOrNull(it - 1) }?.takeIf { it.role == ChatMessage.Role.USER && it.forgetState == ForgetState.COMMAND }
    val own = messages.subList(question ?: end, end + 1) + messages.drop(end + 1).filter { it.id in deleteReplies }
    return ForgetTalk(request, own.filter { it.role == ChatMessage.Role.ASSISTANT }.map { it.id })
}

/**
 * #2939: an exchange (a user message and the replies after it) is dropped from the replay when any of its messages is
 * forgotten or a forget command. Whole exchanges go, so the replayed roles still alternate and no reply repeats the fact.
 */
internal fun dropForgottenExchanges(turns: List<ChatMessage>): List<ChatMessage> {
    val kept = mutableListOf<ChatMessage>()
    var exchange = mutableListOf<ChatMessage>()
    fun flush() {
        if (exchange.none { it.forgetState != null }) kept += exchange
        exchange = mutableListOf()
    }
    for (message in turns) {
        if (message.role == ChatMessage.Role.USER && exchange.isNotEmpty()) flush()
        exchange += message
    }
    flush()
    return kept
}

/** The hint the model gets when a weather or date phrase could not be resolved (ADR 0023; #2431, #2436). Null for other intents. */
internal fun fallThroughHint(intentName: String, params: Map<String, String>): String? = when (intentName) {
    "get_weather" -> {
        val place = params["location"].orEmpty()
        "The weather service found no place called \"$place\". If $place looks like a real place, say you couldn't find it for " +
            "weather and suggest checking the spelling; never state current conditions or a forecast. If it is fictional or " +
            "not a place, answer the question as asked. Do not call get_weather for it."
    }
    "get_date_diff" -> {
        val target = params["target_date"].orEmpty()
        "\"$target\" is not a date the date tool can resolve. Answer the question as asked; do not call get_date_diff for it."
    }
    else -> null
}

/** The plain reply when a list does not exist yet, instead of a failure (#2581-era list reads). Null for other results. */
internal fun missingListReplyFor(intentName: String, params: Map<String, String>, error: String): String? {
    if (intentName != "get_list_items" || !error.startsWith("I couldn't find a list called")) return null
    val requestedListName = (params["list_name_for_creation"] ?: params["list_name"]?.removeSuffix(" list"))
        ?.trim()
        ?.takeIf { it.isNotBlank() }
    val displayName = when (requestedListName?.lowercase()) {
        "todo", "to do", "to-do" -> "to-do"
        else -> requestedListName
    }
    return displayName?.let { "You don't have a $it list yet." }
}
