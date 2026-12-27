package com.kernel.ai.feature.chat

import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.State
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.MutableState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.ListItem
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.activity.compose.rememberLauncherForActivityResult
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.voice.kokoro.KOKORO_MEMORY_FALLBACK_MESSAGE
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import android.Manifest
import android.content.pm.PackageManager
import android.content.Context
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kernel.ai.core.permissions.RuntimePermissionRepair
import com.kernel.ai.core.skills.SettingsDeepLink
import com.kernel.ai.core.permissions.recordPermissionResult
import com.kernel.ai.core.permissions.PermissionRequestStore
import com.kernel.ai.core.permissions.PermissionRoute
import com.kernel.ai.core.permissions.decidePermissionRoute
import com.kernel.ai.core.ui.permissions.PermissionDialogAction
import com.kernel.ai.core.ui.permissions.PermissionOverlayDialog
import com.kernel.ai.core.permissions.VoicePermissionEntryPoint
import com.kernel.ai.core.permissions.VoicePermissionPromptFactory
import com.kernel.ai.core.permissions.VoicePermissionPromptState
import com.kernel.ai.core.ui.permissions.VoicePermissionPrompt
import com.kernel.ai.feature.chat.R
import com.kernel.ai.core.inference.download.DownloadState
import com.kernel.ai.core.inference.download.DownloadSource
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.model.availability.ConversationModelReadiness
import com.kernel.ai.core.model.availability.ModelCardCompact
import com.kernel.ai.core.model.availability.ModelAvailabilityState
import com.kernel.ai.core.model.availability.ActionReason
import com.kernel.ai.core.model.availability.toAvailability
import com.kernel.ai.core.model.availability.GatedModelStatus
import com.kernel.ai.core.model.availability.UnavailableReason
import com.kernel.ai.core.skills.mealplan.MealPlannerActivity
import com.kernel.ai.core.skills.mealplan.MealPlannerActivityState
import com.kernel.ai.core.skills.mealplan.MealPlannerSuggestion
import com.kernel.ai.core.skills.natives.ForgetMemoryReplies
import com.kernel.ai.feature.chat.ChatViewModel.MicrophoneState
import com.kernel.ai.feature.chat.model.ChatMessage
import com.kernel.ai.feature.chat.model.ChatUiState
import com.kernel.ai.feature.chat.model.ChatUiState.ModelDownloadProgress
import com.kernel.ai.feature.chat.model.ToolCallInfo
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import kotlin.math.roundToInt
import kotlin.ranges.ClosedFloatingPointRange
import androidx.compose.runtime.mutableFloatStateOf
import com.kernel.ai.core.inference.ModelCapabilities
import com.kernel.ai.core.inference.BackendType
import com.kernel.ai.core.memory.entity.ModelSettingsEntity
import com.kernel.ai.core.ui.rememberDownloadNotificationGate
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.verticalScroll
import com.kernel.ai.core.ui.PauaLoadingRing
import com.kernel.ai.core.ui.PauaDotsIndicator
import com.kernel.ai.core.ui.PauaLoadingIndicator
import com.kernel.ai.core.ui.PauaShimmerBar
import com.kernel.ai.core.ui.terms.TermsOfUseLinkWithSheet
import com.kernel.ai.core.ui.theme.PauaDeep
import com.kernel.ai.core.ui.theme.PauaPurple
import com.kernel.ai.core.ui.theme.PauaTeal
import com.kernel.ai.core.ui.voice.VoiceErrorAction

internal fun shouldKeepChatScreenAwake(
    uiState: ChatUiState,
    voiceCaptureState: ChatViewModel.VoiceCaptureState,
    voicePlaybackState: ChatViewModel.VoicePlaybackState,
    voiceMode: ChatViewModel.VoiceMode?,
    plannerActivity: MealPlannerActivity? = null,
): Boolean = when (uiState) {
    ChatUiState.Loading -> true
    is ChatUiState.ModelInitializationFailed -> false
    is ChatUiState.ModelsNotReady -> false
    is ChatUiState.Ready ->
        uiState.isLoadingModel ||
            uiState.isReloadingModel ||
            uiState.isGenerating ||
            plannerActivity?.state == MealPlannerActivityState.WORKING ||
            voiceMode == ChatViewModel.VoiceMode.BackAndForth ||
            voiceCaptureState != ChatViewModel.VoiceCaptureState.Idle ||
            voicePlaybackState != ChatViewModel.VoicePlaybackState.Idle
}

internal fun shouldShowInlineGenerationIndicator(state: ChatUiState.Ready): Boolean =
    (state.isPreparingResponse || state.isGenerating) &&
        !state.isLoadingModel &&
        state.messages.lastOrNull()?.role == ChatMessage.Role.USER &&
        state.messages.none { it.role == ChatMessage.Role.ASSISTANT && it.isStreaming }

internal fun shouldAutoScrollToLatest(
    messageCount: Int,
    lastVisibleItemIndex: Int,
    latestAssistantIsStreaming: Boolean,
    latestAssistantWasStreaming: Boolean,
): Boolean = messageCount > 0 &&
    (latestAssistantIsStreaming ||
        latestAssistantWasStreaming ||
        lastVisibleItemIndex >= messageCount - 2)

/** Attachment type for the in-chat attachment picker (#962). */
private enum class AttachmentType { Image, Audio, File }
@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("StateFlowValueCalledInComposition")
fun ChatScreen(
    conversationId: String? = null,
    initialQuery: String? = null,
    speakInitialResponse: Boolean = false,
    /** #2000: the voice hold of the quick action that handed this query over; the turn releases it once it holds the service. */
    initialQueryHoldSeq: Int = InferenceGenerationService.NO_HANDOFF,
    /** #1604: text from another app, placed in the composer for review; it is never auto-sent. */
    externalDraft: String? = null,
    onExternalDraftConsumed: () -> Unit = {},
    onBack: () -> Unit = {},
    /** #1859: opens an in-app Settings destination for a failed lookup's recovery action. Never dials. */
    onOpenSettingsDeepLink: (SettingsDeepLink) -> Unit = {},
    onNewConversation: () -> Unit = {},
    onNavigateToList: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onOpenVoiceSettings: () -> Unit = {},
    onOpenUserProfile: () -> Unit = {},
    onNavigateToModelManagement: () -> Unit = {},
    viewModel: ChatViewModel = hiltViewModel(),
) {
    LockedActionOfferHost()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val voiceCaptureState by viewModel.voiceCaptureState.collectAsStateWithLifecycle()
    val voicePlaybackState by viewModel.voicePlaybackState.collectAsStateWithLifecycle()
    val voiceMode by viewModel.voiceMode.collectAsStateWithLifecycle()
    val microphoneState by viewModel.microphoneState.collectAsStateWithLifecycle()
    val micHintVisible by viewModel.micHintVisible.collectAsStateWithLifecycle()
    val voiceInputLevel = viewModel.voiceInputLevel.collectAsStateWithLifecycle()
    // #1850: short haptic when the mic goes live, emitted once per start by the view model.
    val chatView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.LaunchedEffect(viewModel) {
        viewModel.listeningHaptics.collect {
            chatView.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
        }
    }
    val weatherLocationState by viewModel.weatherLocationState.collectAsStateWithLifecycle()
    val settingsActionState by viewModel.settingsActionState.collectAsStateWithLifecycle()
    val mealPlannerActivity by viewModel.mealPlannerActivity.collectAsStateWithLifecycle()
    val clipboardManager = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    // The Kokoro speed-check result from setup, shown once in the snackbar (#2173).
    val kokoroCheckNotice: KokoroCheckNoticeViewModel = hiltViewModel()
    val kokoroCheckResult by kokoroCheckNotice.result.collectAsStateWithLifecycle()
    LaunchedEffect(kokoroCheckResult) {
        kokoroCheckResult?.let { result ->
            kokoroCheckNotice.consume()
            snackbarHostState.showSnackbar(result.message())
        }
    }
    // The Inflect speed-check result from setup, shown once in the same snackbar (#2494).
    val inflectCheckNotice: InflectCheckNoticeViewModel = hiltViewModel()
    val inflectCheckResult by inflectCheckNotice.result.collectAsStateWithLifecycle()
    LaunchedEffect(inflectCheckResult) {
        inflectCheckResult?.let { result ->
            inflectCheckNotice.consume()
            snackbarHostState.showSnackbar(result.message())
        }
    }
    val scope = rememberCoroutineScope()
    val view = androidx.compose.ui.platform.LocalView.current
    val keepScreenAwake = shouldKeepChatScreenAwake(
        uiState = uiState,
        voiceCaptureState = voiceCaptureState,
        voicePlaybackState = voicePlaybackState,
        voiceMode = voiceMode,
        plannerActivity = mealPlannerActivity,
    )

    DisposableEffect(view, keepScreenAwake) {
        val previousKeepScreenOn = view.keepScreenOn
        view.keepScreenOn = keepScreenAwake || previousKeepScreenOn
        onDispose {
            view.keepScreenOn = previousKeepScreenOn
        }
    }

    // Auto-send the initial query from Actions tab (runs once per navigation).
    // We only wait for conversation initialisation, NOT for the LLM to be ready.
    // NeedsSlot queries never invoke the model, and sendMessage() triggers model
    // loading internally for FallThrough/LLM queries — so this is safe either way.
    LaunchedEffect(initialQuery) {
        if (!initialQuery.isNullOrBlank()) {
            val ready = withTimeoutOrNull(30_000L) {
                viewModel.isConversationReady.first { it }
            }
            if (ready != null) {
                viewModel.submitInitialQueryIfNeeded(
                    initialQuery,
                    speakResponse = speakInitialResponse,
                    quickActionHoldSeq = initialQueryHoldSeq,
                )
            } else {
                InferenceGenerationService.endVoiceHandoff(initialQueryHoldSeq)
            }
        }
    }

    // #1927: Home stops chat speech; screen-off keeps it speaking. Top-level so it also applies while
    // the chat is Loading (before the model is ready), not only in ChatUiState.Ready.
    val context = LocalContext.current
    val stopLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(stopLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> viewModel.onScreenResumed()
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    // Rotation stops the activity with the screen on; it is not Home (MainActivity
                    // handles no configChanges), so speech must not stop.
                    val rotating = (context as? android.app.Activity)?.isChangingConfigurations == true
                    if (!rotating) {
                        val screenOff = context.isScreenOffOrLocked()
                        // #2858: the lifecycle stop caller, with the screen and keyguard state, for device logs.
                        val keyguardLocked = (context.getSystemService(android.content.Context.KEYGUARD_SERVICE)
                            as? android.app.KeyguardManager)?.isKeyguardLocked
                        android.util.Log.d("KernelAI", "ChatScreen ON_STOP screenOff=$screenOff keyguardLocked=$keyguardLocked")
                        viewModel.onScreenStopped(screenOff = screenOff)
                    }
                }
                else -> Unit
            }
        }
        stopLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { stopLifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // #1604: externally supplied text only fills the composer; the user must tap Send.
    // The notice above the composer stays until the text is sent, cleared or discarded.
    var showExternalDraftNotice by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(externalDraft) {
        if (!externalDraft.isNullOrBlank()) {
            withTimeoutOrNull(30_000L) { viewModel.isConversationReady.first { it } }
            viewModel.replaceInputText(externalDraft)
            showExternalDraftNotice = true
            onExternalDraftConsumed()
        }
    }
    LaunchedEffect(showExternalDraftNotice) {
        if (showExternalDraftNotice) {
            // Skip a stale emission from before the draft reached the composer.
            viewModel.uiState.first { it is ChatUiState.Ready && it.inputText.isNotBlank() }
            viewModel.uiState.first { it is ChatUiState.Ready && it.inputText.isBlank() }
            showExternalDraftNotice = false
        }
    }
    var showModelSettings by remember { mutableStateOf(false) }
    val startModelDownload = rememberDownloadNotificationGate { id ->
        id?.let { viewModel.retryDownload(KernelModel.valueOf(it)) }
    }

    when (val state = uiState) {
        is ChatUiState.Loading -> LoadingContent()
        is ChatUiState.ModelInitializationFailed -> ModelInitializationFailedContent(
            message = state.message,
            onRetry = viewModel::retryModelInitialization,
        )
        is ChatUiState.ModelsNotReady -> OnboardingContent(
            isDownloading = state.isDownloading,
            modelProgress = state.modelProgress,
            onRetry = { model -> startModelDownload(model.name) },
            onDownloadModel = { model -> startModelDownload(model.name) },
            onNavigateToModelManagement = onNavigateToModelManagement,
            downloadSources = state.downloadSources,
            gatedStatuses = state.gatedStatuses,
            conversationReadiness = state.conversationReadiness,
        )
        is ChatUiState.Ready -> {
            val context = LocalContext.current
            fun openRuntimePermissionRepair(permission: String) {
                runCatching {
                    context.startActivity(RuntimePermissionRepair.intentFor(context, permission))
                }
            }

            val isSeeding by viewModel.isSeeding.collectAsState()
            val speakingMessageId by viewModel.speakingMessageId.collectAsStateWithLifecycle()
            val isArchived by viewModel.isArchived.collectAsStateWithLifecycle()
            val undoableForgetReply by viewModel.undoableForgetReply.collectAsStateWithLifecycle()
            val copyToolCalls by viewModel.copyToolCalls.collectAsStateWithLifecycle()
            val currentModel by viewModel.currentModel.collectAsStateWithLifecycle()
            var showVoicePermissionPrompt by remember { mutableStateOf(false) }
            val copyThinking by viewModel.copyThinking.collectAsStateWithLifecycle()
            // Track which voice action is pending while we await the permission result.
            var pendingVoiceAction by rememberSaveable { mutableStateOf<String?>(null) }
            val weatherLocationPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { granted ->
                context.recordPermissionResult(
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    granted,
                    shouldShowRationale = !granted && ActivityCompat.shouldShowRequestPermissionRationale(
                        context as android.app.Activity,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    ),
                )
                if (granted) {
                    viewModel.onWeatherLocationPermissionGranted()
                } else {
                    viewModel.onWeatherLocationPermissionDenied(
                        shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                            context as android.app.Activity,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        ),
                    )
                }
            }

            var pendingCalendarLaunchedAt by rememberSaveable { mutableStateOf(0L) }
            val calendarPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestMultiplePermissions(),
            ) { results ->
                val activity = context as android.app.Activity
                // A silent denial returns with no dialog shown, so it is detected by launch-to-result timing.
                val elapsed = android.os.SystemClock.elapsedRealtime() - pendingCalendarLaunchedAt
                results.forEach { (permission, granted) ->
                    val shouldShowRationale = !granted &&
                        ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
                    val silent = !granted && !shouldShowRationale &&
                        com.kernel.ai.core.permissions.isSilentDenial(elapsed)
                    context.recordPermissionResult(
                        permission,
                        granted,
                        shouldShowRationale = shouldShowRationale,
                        silentlyDenied = silent,
                    )
                    // Silently denied: the system will not prompt again, so send the user to App info.
                    if (silent) openRuntimePermissionRepair(permission)
                }
                if (calendarPermissionsGranted(results)) viewModel.onCalendarPermissionGranted() else viewModel.onCalendarPermissionDenied()
            }
            fun requestCalendarPermissions(permissions: List<String>) {
                val store = PermissionRequestStore.from(context)
                val activity = context as android.app.Activity
                val routes = permissions.associateWith { permission ->
                    decidePermissionRoute(
                        isGranted = ContextCompat.checkSelfPermission(context, permission) ==
                            PackageManager.PERMISSION_GRANTED,
                        isSpecialAccess = false,
                        wasDeniedBefore = store.wasDenied(permission),
                        shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(activity, permission),
                    )
                }
                // Permanently denied: the system will not show the prompt, so send the user to App info.
                val permanentlyDenied = routes.entries.firstOrNull { it.value == PermissionRoute.AppInfo }?.key
                if (permanentlyDenied != null) {
                    viewModel.onCalendarPermissionDenied()
                    openRuntimePermissionRepair(permanentlyDenied)
                    return
                }
                val toRequest = routes.filterValues { it != PermissionRoute.Granted }.keys
                if (toRequest.isNotEmpty()) {
                    pendingCalendarLaunchedAt = android.os.SystemClock.elapsedRealtime()
                    calendarPermissionLauncher.launch(toRequest.toTypedArray())
                } else {
                    // Every permission is already granted (e.g. granted in Settings): resume directly.
                    viewModel.onCalendarPermissionGranted()
                }
            }

            LaunchedEffect(Unit) {
                viewModel.events.collect { event ->
                    when (event) {
                        ChatViewModel.UiEvent.RequestWeatherLocationPermission -> {
                            weatherLocationPermissionLauncher.launch(
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                            )
                        }
                        ChatViewModel.UiEvent.RepairWeatherLocationPermission ->
                            openRuntimePermissionRepair(Manifest.permission.ACCESS_COARSE_LOCATION)
                        is ChatViewModel.UiEvent.RequestCalendarPermission -> requestCalendarPermissions(event.permissions)
                        // Launched, so the snackbar does not hold up permission events collected in this loop (#2522).
                        ChatViewModel.UiEvent.KokoroMemoryFallbackNotice -> launch {
                            snackbarHostState.showSnackbar(KOKORO_MEMORY_FALLBACK_MESSAGE)
                        }
                    }
                }
            }

            val micPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { granted ->
                context.recordPermissionResult(
                    Manifest.permission.RECORD_AUDIO,
                    granted,
                    shouldShowRationale = !granted && ActivityCompat.shouldShowRequestPermissionRationale(
                        context as android.app.Activity,
                        Manifest.permission.RECORD_AUDIO,
                    ),
                )
                val action = pendingVoiceAction
                Log.d("ChatScreen", "Microphone permission result granted=$granted action=$action")
                JandalEvents.record("permission", "record_audio", "granted" to granted)
                if (granted) {
                    pendingVoiceAction = null
                    when (action) {
                        "ptt" -> viewModel.startVoiceInput()
                        "loop" -> viewModel.startBackAndForthVoiceInput()
                    }
                } else {
                    val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                        context as android.app.Activity,
                        Manifest.permission.RECORD_AUDIO,
                    )
                    // Let ViewModel classify denial using internal counter
                    pendingVoiceAction = null
                    viewModel.onMicrophonePermissionDenied(
                        shouldShowRationale = shouldShowRationale,
                        requestedAction = action,
                    )
                }
            }

            fun requestVoiceCapture(action: String) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    when (action) {
                        "ptt" -> viewModel.startVoiceInput()
                        "loop" -> viewModel.startBackAndForthVoiceInput()
                    }
                } else {
                    pendingVoiceAction = action
                    showVoicePermissionPrompt = true
                }
            }
            
            // Lifecycle: ON_RESUME re-checks mic/location repair grants. Home/screen-off handling (#1927)
            // lives in the top-level observer in ChatScreen so it also runs while Loading.
            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                            val micGranted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO,
                            ) == PackageManager.PERMISSION_GRANTED
                            viewModel.onChatMicRepairResumeCheck(micGranted)
                            val locationGranted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                            ) == PackageManager.PERMISSION_GRANTED
                            viewModel.onChatWeatherLocationRepairResumeCheck(locationGranted)
                        }
                        else -> Unit
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            val onStartVoiceInput = remember(micPermissionLauncher) {
                { requestVoiceCapture("ptt") }
            }
            val onStartBackAndForthVoiceInput = remember(micPermissionLauncher) {
                { requestVoiceCapture("loop") }
            }

            ChatContent(
                activeModelName = currentModel?.displayName ?: "unknown",
                state = state,
                isSeeding = isSeeding,
                isArchived = isArchived,
                onInputChanged = viewModel::onInputChanged,
                onSend = viewModel::sendMessage,
                onSendWhileGenerating = viewModel::sendCallForHelpWhileGenerating,
                onSendWhileReloading = viewModel::sendCallForHelpWhileReloading,
                onCancel = viewModel::cancelGeneration,
                onResponseFeedbackVisible = viewModel::logFirstVisibleResponseFeedback,
                onFirstThinkingTextVisible = viewModel::logFirstVisibleThinkingText,
                onFirstAnswerTokenVisible = viewModel::logFirstVisibleAnswerToken,
                onStopVoicePlayback = { viewModel.stopVoicePlayback(com.kernel.ai.core.voice.SpeechStopReason.USER) },
                onBack = onBack,
                onNewConversation = {
                    viewModel.startNewConversation()
                    onNewConversation()
                },
                onRenameConversation = viewModel::renameConversation,
                voiceCaptureState = voiceCaptureState,
                voiceInputLevel = voiceInputLevel,
                micHintVisible = micHintVisible,
                voicePlaybackState = voicePlaybackState,
                voiceMode = voiceMode,
                mealPlannerActivity = mealPlannerActivity,
                onPlannerSmartReplySelected = viewModel::onSmartReplySelected,
                onStartVoiceInput = onStartVoiceInput,
                onStartBackAndForthVoiceInput = onStartBackAndForthVoiceInput,
                onStopVoiceInput = viewModel::stopVoiceInput,
                onStopVoiceOutput = viewModel::stopVoiceOutput,
                speakingMessageId = speakingMessageId,
                onSpeakMessage = viewModel::speakMessage,
                snackbarHostState = snackbarHostState,
                showExternalDraftNotice = showExternalDraftNotice,
                onDiscardExternalDraft = {
                    viewModel.replaceInputText("")
                    showExternalDraftNotice = false
                },
                onCopyMessage = { content ->
                    clipboardManager.setText(AnnotatedString(stripMarkdownForClipboard(content)))
                    scope.launch { snackbarHostState.showSnackbar("Message copied") }
                },
                onCopyAll = {
                    scope.launch {
                        val text = withContext(Dispatchers.Default) {
                            viewModel.getConversationForClipboard(
                                includeThinking = copyThinking,
                                includeToolCalls = copyToolCalls,
                            )
                        }
                        clipboardManager.setText(AnnotatedString(text))
                        snackbarHostState.showSnackbar("Conversation copied")
                    }
                },
                onNavigateToSettings = onNavigateToSettings,
                onOpenVoiceSettings = onOpenVoiceSettings,
                onOpenUserProfile = onOpenUserProfile,
                undoableForgetReply = undoableForgetReply,
                onUndoForget = viewModel::undoForget,
                onDeleteForgotten = viewModel::deleteForgottenMessages,
                showModelSettings = showModelSettings,
                onShowModelSettingsChange = { showModelSettings = it },
            )

            // Contextual voice permission prompt (shared with ActionsScreen, widget, settings).
            if (showVoicePermissionPrompt) {
                val promptConfig = VoicePermissionPromptFactory.create(
                    VoicePermissionEntryPoint.CHAT_VOICE,
                    VoicePermissionPromptState.Missing,
                )
                VoicePermissionPrompt(
                    config = promptConfig,
                    onGrant = {
                        showVoicePermissionPrompt = false
                        pendingVoiceAction?.let { action ->
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onRetry = {
                        showVoicePermissionPrompt = false
                        pendingVoiceAction?.let { action ->
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onOpenSettings = {
                        showVoicePermissionPrompt = false
                        viewModel.onChatMicrophoneOpenAppPermissions()
                        openRuntimePermissionRepair(Manifest.permission.RECORD_AUDIO)
                    },
                    onCancel = {
                        showVoicePermissionPrompt = false
                        viewModel.onMicrophonePermissionDenied(
                            shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                                context as android.app.Activity,
                                Manifest.permission.RECORD_AUDIO,
                            ),
                            requestedAction = pendingVoiceAction,
                        )
                    },
                )
            }

            microphoneState?.let { state: MicrophoneState ->
                if (state.isPermanentlyDenied) {
                    PermissionOverlayDialog(
                        title = "Microphone permission is blocked",
                        body = "Android will not show the Microphone permission prompt. Open system settings to allow " +
                            "voice input, or keep typing.",
                        actions = listOf(
                            PermissionDialogAction(
                                label = "Open Microphone permission settings",
                                testTag = "chat_mic_open_settings",
                                onClick = {
                                    viewModel.onChatMicrophoneOpenAppPermissions()
                                    openRuntimePermissionRepair(Manifest.permission.RECORD_AUDIO)
                                },
                                isPrimary = true,
                            ),
                            PermissionDialogAction(
                                label = "Keep typing",
                                testTag = "chat_mic_keep_typing",
                                onClick = { viewModel.onChatMicrophoneKeepTyping() },
                            ),
                            PermissionDialogAction(
                                label = "Not now",
                                testTag = "chat_mic_not_now",
                                onClick = { viewModel.dismissMicrophoneRepairDialog() },
                            ),
                        ),
                        dialogTestTag = "chat_microphone_permission_dialog",
                        onDismissRequest = { viewModel.dismissMicrophoneRepairDialog() },
                    )
                }
            }
            // In-app recovery actions for a failed lookup (#1859). Nothing is called or sent from here.
            settingsActionState?.let { state ->
                SettingsActionChooserDialog(
                    state = state,
                    onSelect = { link ->
                        viewModel.dismissSettingsActionDialog()
                        onOpenSettingsDeepLink(link)
                    },
                    onDismiss = viewModel::dismissSettingsActionDialog,
                )
            }
            weatherLocationState?.let { weatherState ->
                PermissionOverlayDialog(
                    title = if (weatherState.isPermanentlyDenied) {
                        "Location permission is blocked"
                    } else {
                        "Use your location for local weather?"
                    },
                    body = if (weatherState.isPermanentlyDenied) {
                        "Android will not show the Location permission prompt. Open system settings to allow local weather, " +
                            "or ask for weather in a named place instead."
                    } else {
                        "Jandal can use approximate location to answer weather questions for where you are now. " +
                            "You can also type a place instead."
                    },
                    actions = if (weatherState.isPermanentlyDenied) {
                        listOf(
                            PermissionDialogAction(
                                label = "Open Location permission settings",
                                testTag = "permission_dialog_open_app_permissions",
                                onClick = {
                                    viewModel.onWeatherLocationOpenAppPermissions()
                                },
                                isPrimary = true,
                            ),
                            PermissionDialogAction(
                                label = "Use a named location",
                                testTag = "permission_dialog_location_type_place",
                                onClick = { viewModel.onWeatherLocationTypePlace() },
                            ),
                            PermissionDialogAction(
                                label = "Not now",
                                testTag = "permission_dialog_location_not_now",
                                onClick = { viewModel.dismissWeatherLocationDialog() },
                            ),
                        )
                    } else {
                        listOf(
                            PermissionDialogAction(
                                label = "Use my location",
                                testTag = "permission_dialog_location_use_my_location",
                                onClick = { viewModel.onWeatherLocationRequestPermission() },
                                isPrimary = true,
                            ),
                            PermissionDialogAction(
                                label = "Use a named location",
                                testTag = "permission_dialog_location_type_place",
                                onClick = { viewModel.onWeatherLocationTypePlace() },
                            ),
                            PermissionDialogAction(
                                label = "Not now",
                                testTag = "permission_dialog_location_not_now",
                                onClick = { viewModel.dismissWeatherLocationDialog() },
                            ),
                        )
                    },
                    dialogTestTag = "permission_dialog_location",
                    onDismissRequest = { viewModel.dismissWeatherLocationDialog() },
                )
            }

            // Model settings overlay — always shown on icon tap, not guarded by
            // modelCapabilities/currentModel null-check (#961).
            if (showModelSettings) {
                val currentModel by viewModel.currentModel.collectAsStateWithLifecycle()
                val capabilities = state.modelCapabilities
                val modelReady = currentModel != null && capabilities != null

                // Draft state: loaded when sheet opens, discarded on cancel
                var temp by remember { mutableFloatStateOf(state.temperature) }
                var topP by remember { mutableFloatStateOf(state.topP) }
                var topK by remember { mutableIntStateOf(state.topK) }
                var showThinking by remember { mutableStateOf(state.showThinkingProcess) }
                var isApplying by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    viewModel.isApplyingSettings.collect { isApplying = it }
                }

                // Close the settings sheet on successful apply, keep open on failure (#961)
                val applyCompleted = viewModel.settingsApplyCompleted
                LaunchedEffect(Unit) {
                    applyCompleted.collect { success ->
                        if (success) showModelSettings = false
                    }
                }

                ModalBottomSheet(
                    onDismissRequest = { showModelSettings = false },
                    dragHandle = { ModelSettingsDragHandle() },
                ) {
                    if (!modelReady) {
                        // Model/settings not available — show explanatory text
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(40.dp),
                            )
                            Spacer(Modifier.height(12.dp))
                            Text(text = "Model settings", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "Model settings are available once the chat model is ready.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        ModelSettingsSheet(
                            model = currentModel!!,
                            capabilities = capabilities!!,
                            activeBackend = state.activeBackend,
                            temperature = temp,
                            onTemperatureChange = { temp = it },
                            topP = topP,
                            onTopPChange = { topP = it },
                            topK = topK,
                            onTopKChange = { topK = it },
                            showThinking = showThinking,
                            onShowThinkingChange = { showThinking = it },
                            isApplying = isApplying,
                            onApply = {
                                val active = viewModel.activeModelSettings.value
                                val draft = ModelSettingsEntity(
                                    modelId = currentModel!!.modelId,
                                    contextWindowSize = active?.contextWindowSize ?: 4096,
                                    temperature = temp,
                                    topP = topP,
                                    topK = topK,
                                    showThinkingProcess = showThinking,
                                    speculativeDecodingEnabled = active?.speculativeDecodingEnabled ?: true,
                                )
                                viewModel.applyModelSettingsAndStartNewChat(draft)
                            },
                            onCancel = { showModelSettings = false },
                            onReset = {
                                // Update local draft only — do NOT persist until Apply is tapped (#961)
                                temp = 1.0f
                                topP = 0.95f
                                topK = 64
                                showThinking = viewModel.defaultModelSettings(currentModel!!.modelId).showThinkingProcess
                            },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatContent(
    state: ChatUiState.Ready,
    isSeeding: Boolean,
    isArchived: Boolean = false,
    onInputChanged: (String) -> Unit,
    onSend: () -> Unit,
    onSendWhileGenerating: () -> Unit,
    onSendWhileReloading: () -> Unit,
    onCancel: () -> Unit,
    onStopVoicePlayback: () -> Unit,
    onBack: () -> Unit,
    onNewConversation: () -> Unit,
    onRenameConversation: (String) -> Unit,
    voiceCaptureState: ChatViewModel.VoiceCaptureState,
    voicePlaybackState: ChatViewModel.VoicePlaybackState,
    voiceMode: ChatViewModel.VoiceMode?,
    voiceInputLevel: State<Float>,
    micHintVisible: Boolean,
    mealPlannerActivity: MealPlannerActivity?,
    onPlannerSmartReplySelected: (MealPlannerSuggestion) -> Unit,
    onStartVoiceInput: () -> Unit,
    onStartBackAndForthVoiceInput: () -> Unit,
    onStopVoiceInput: () -> Unit,
    onStopVoiceOutput: () -> Unit,
    speakingMessageId: String?,
    onSpeakMessage: (String, String) -> Unit,
    snackbarHostState: SnackbarHostState,
    showExternalDraftNotice: Boolean,
    onDiscardExternalDraft: () -> Unit,
    onCopyMessage: (String) -> Unit,
    onNavigateToSettings: () -> Unit,
    onOpenVoiceSettings: () -> Unit,
    onOpenUserProfile: () -> Unit,
    undoableForgetReply: String?,
    onUndoForget: (String) -> Unit,
    onDeleteForgotten: (String) -> Unit,
    onCopyAll: () -> Unit,
    showModelSettings: Boolean,
    activeModelName: String,
    onShowModelSettingsChange: (Boolean) -> Unit,
    onResponseFeedbackVisible: () -> Unit,
    onFirstThinkingTextVisible: () -> Unit,
    onFirstAnswerTokenVisible: () -> Unit,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var showRenameDialog by rememberSaveable { mutableStateOf(false) }
    var showAttachmentPicker by remember { mutableStateOf(false) }
    var latestAssistantWasStreaming by remember { mutableStateOf(false) }
    // LoopListeningCueEffect removed — cue playback is handled by StartListeningCuePlayer
    // in ChatViewModel on VoiceInputEvent.ListeningStarted.

    // Follow a new assistant response through completion, but leave idle history browsing
    // alone. The streaming transition is keyed separately because message count stays fixed.
    val latestAssistantIsStreaming =
        state.messages.lastOrNull()?.let { it.role == ChatMessage.Role.ASSISTANT && it.isStreaming } == true
    LaunchedEffect(state.messages.size, latestAssistantIsStreaming) {
        val shouldScroll = shouldAutoScrollToLatest(
            messageCount = state.messages.size,
            lastVisibleItemIndex = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0,
            latestAssistantIsStreaming = latestAssistantIsStreaming,
            latestAssistantWasStreaming = latestAssistantWasStreaming,
        )
        latestAssistantWasStreaming = latestAssistantIsStreaming
        if (shouldScroll) {
            listState.scrollToItem(state.messages.lastIndex, scrollOffset = Int.MAX_VALUE)
        }
    }

    // Show scroll-to-bottom button whenever there is content below the visible area.
    val showScrollToBottom by remember { derivedStateOf { listState.canScrollForward } }
    // ---- Visual customisation (#906) wallpaper background ----
    val context = LocalContext.current
    val wallpaperPainter = remember(state.wallpaperType, state.wallpaperImageUri) {
        if (state.wallpaperType != "image") return@remember null
        val uriStr = state.wallpaperImageUri ?: return@remember null
        try {
            val bitmap = wallpaperBitmap(context, uriStr)
            bitmap?.let { BitmapPainter(it.asImageBitmap()) }
        } catch (_: Exception) {
            null
        }
    }
    val wallpaperBackground = when (state.wallpaperType) {
        "color" -> state.wallpaperColor?.let { Color(it) }
        else -> null
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = state.conversationTitle ?: "Jandal",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.clickable { showRenameDialog = true },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                // #911: voice-only stop — uses Close icon, not the Stop icon
                // reserved for inference cancel in the TextField trailingIcon.
                actions = {
                    AnimatedVisibility(visible = state.isSpeakingResponse) {
                        IconButton(onClick = onStopVoicePlayback) {
                            Icon(Icons.Default.Close, contentDescription = "Stop voice playback")
                        }
                    }
                    IconButton(onClick = onCopyAll) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy conversation")
                    }
                    IconButton(onClick = onNewConversation) {
                        Icon(Icons.Default.Add, contentDescription = "New conversation")
                    }
                    IconButton(onClick = { onShowModelSettingsChange(true) }) {
                        Icon(Icons.Default.Tune, contentDescription = "Model settings")
                    }
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "Chat settings")
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(modifier = Modifier
            .fillMaxSize()
            .then(if (wallpaperBackground != null) Modifier.background(wallpaperBackground) else Modifier)) {
            // Wallpaper image behind content
            wallpaperPainter?.let { painter ->
                Image(
                    painter = painter,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding()
                    // InputBar handles nav bar padding when visible; add it here for archived (read-only) view.
                    .then(if (isArchived) Modifier.navigationBarsPadding() else Modifier)
        ) {
            if (isArchived) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "Archived · Read-only",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            if (state.messages.isEmpty()) {
                EmptyConversationHint(modifier = Modifier.weight(1f))
            } else {
                Box(modifier = Modifier.weight(1f)) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(state.messages, key = { it.id }) { message ->
                            MessageBubble(
                                onOpenUserProfile = onOpenUserProfile,
                                onUndoForget = { onUndoForget(message.id) }.takeIf { message.id == undoableForgetReply && message.id == state.messages.last().id },
                                onDeleteForgotten = { onDeleteForgotten(message.id) }.takeIf {
                                    message.id == undoableForgetReply && message.id == state.messages.last().id && ForgetMemoryReplies.offersDelete(message.content)
                                },
                                message = message,
                                onCopy = { content -> onCopyMessage(content) },
                                onReport = { content ->
                                    val versionName = runCatching {
                                        context.packageManager.getPackageInfo(context.packageName, 0).versionName
                                    }.getOrNull() ?: "unknown"
                                    val intent = buildReportResponseIntent(content, versionName, activeModelName)
                                    try {
                                        context.startActivity(intent)
                                    } catch (_: android.content.ActivityNotFoundException) {
                                        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("AI response", content))
                                        android.widget.Toast.makeText(context, "No email app found. Response copied.", android.widget.Toast.LENGTH_LONG).show()
                                    }
                                },
                                showThinkingProcess = state.showThinkingProcess,
                                isSpeaking = speakingMessageId == message.id,
                                onSpeak = { onSpeakMessage(message.id, message.toolCall?.spokenSummary ?: message.content) },
                                fontSize = state.fontSize,
                                userFontColor = state.userFontColor,
                                assistantFontColor = state.assistantFontColor,
                                bubbleThemeUserColor = state.bubbleThemeUserColor,
                                onFirstThinkingTextVisible = onFirstThinkingTextVisible,
                                onFirstAnswerTokenVisible = onFirstAnswerTokenVisible,
                                bubbleThemeAssistantColor = state.bubbleThemeAssistantColor,
                            )
                        }
                        if (state.isLoadingModel && !state.isReloadingModel) {
                            item(key = "model-loading-indicator") {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        PauaLoadingRing(size = 18.dp, strokeWidth = 2.dp)
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "Loading model… keeping this screen awake.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    PauaShimmerBar(
                                        width = 120.dp,
                                        height = 3.dp,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            }
                        } else if (shouldShowInlineGenerationIndicator(state)) {
                            item(key = "direct-generation-indicator") {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp)
                                        .onGloballyPositioned { onResponseFeedbackVisible() },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        PauaLoadingRing(size = 18.dp, strokeWidth = 2.dp)
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "Working on your reply… keeping this screen awake.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    PauaShimmerBar(
                                        width = 120.dp,
                                        height = 3.dp,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                    // Scroll-to-bottom button — fades in/out when content exists below the viewport.
                    val scrollBtnAlpha by animateFloatAsState(
                        targetValue = if (showScrollToBottom) 1f else 0f,
                        label = "scrollBtnAlpha",
                    )
                    if (scrollBtnAlpha > 0f) {
                        Surface(
                            onClick = {
                                scope.launch {
                                    listState.animateScrollToItem(state.messages.lastIndex, scrollOffset = Int.MAX_VALUE)
                                }
                            },
                            shape = androidx.compose.foundation.shape.CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            tonalElevation = 4.dp,
                            shadowElevation = 4.dp,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 12.dp, bottom = 8.dp)
                                .graphicsLayer { alpha = scrollBtnAlpha },
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = stringResource(R.string.cd_scroll_to_bottom),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(visible = state.error != null) {
                state.error?.let { err ->
                    val errorQuip = remember(err) { LoadingMessages.randomError() }
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        Text(
                            text = err,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (state.errorRecovery != null) {
                            VoiceErrorAction(onClick = onOpenVoiceSettings)
                        }
                        Text(
                            text = errorQuip,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall.copy(fontStyle = FontStyle.Italic),
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = isSeeding,
                enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(initialAlpha = 0.7f),
                exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(targetAlpha = 0.7f),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PauaLoadingRing(size = 14.dp, strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Updating knowledge base…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (state.isReloadingModel) {
                ModelReloadingNotice()
            }
            if (!isArchived && showExternalDraftNotice) {
                ExternalDraftNotice(onDiscard = onDiscardExternalDraft)
            }
            if (!isArchived) {
                InputBar(
                    text = state.inputText,
                    textRevision = state.inputTextReplacementRevision,
                    replacementText = state.inputTextReplacementText,
                    isGenerating = state.isGenerating,
                    isReloadingModel = state.isReloadingModel,
                    voiceCaptureState = voiceCaptureState,
                    voiceInputLevel = voiceInputLevel,
                    micHintVisible = micHintVisible,
                    voicePlaybackState = voicePlaybackState,
                    voiceMode = voiceMode,
                    mealPlannerActivity = mealPlannerActivity,
                    onTextChanged = onInputChanged,
                    onSmartReplySelected = onPlannerSmartReplySelected,
                    onSend = onSend,
                    onSendWhileGenerating = onSendWhileGenerating,
                    onSendWhileReloading = onSendWhileReloading,
                    onCancel = onCancel,
                    onStartVoiceInput = onStartVoiceInput,
                    onStartBackAndForthVoiceInput = onStartBackAndForthVoiceInput,
                    onStopVoiceInput = onStopVoiceInput,
                    onStopVoiceOutput = onStopVoiceOutput,
                    modifier = Modifier.navigationBarsPadding(),
                    modelCapabilities = state.modelCapabilities,
                    showAttachmentPicker = showAttachmentPicker,
                    onShowAttachmentPickerChange = { showAttachmentPicker = it },
                    fontSize = state.fontSize,
                    bubbleThemeUserColor = state.bubbleThemeUserColor,
                )
            }
        }
        }
    }

    // Rename dialog triggered by tapping the title in the top bar.
    if (showRenameDialog) {
        var renameText by rememberSaveable(state.conversationTitle) { mutableStateOf(state.conversationTitle ?: "") }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename conversation") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    placeholder = { Text("Enter a title…") },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = renameText.trim()
                        if (trimmed.isNotBlank()) onRenameConversation(trimmed)
                        showRenameDialog = false
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageBubble(
    message: ChatMessage,
    onCopy: (String) -> Unit,
    onReport: (String) -> Unit,
    showThinkingProcess: Boolean = true,
    isSpeaking: Boolean = false,
    onSpeak: () -> Unit = {},
    fontSize: Int = 1,
    userFontColor: Long? = null,
    assistantFontColor: Long? = null,
    bubbleThemeUserColor: Long? = null,
    bubbleThemeAssistantColor: Long? = null,
    onFirstThinkingTextVisible: () -> Unit = {},
    onFirstAnswerTokenVisible: () -> Unit = {},
    onOpenUserProfile: () -> Unit = {},
    onUndoForget: (() -> Unit)? = null,
    onDeleteForgotten: (() -> Unit)? = null,
) {
    // ---- Visual customisation (#906) ----
    val fontSizeStyle = when (fontSize) {
        0 -> MaterialTheme.typography.bodySmall
        2 -> MaterialTheme.typography.bodyLarge
        else -> MaterialTheme.typography.bodyMedium
    }
    val userTextColor = userFontColor?.let { Color(it) }
    val assistantTextColor = assistantFontColor?.let { Color(it) }
    val isUser = message.role == ChatMessage.Role.USER
    val bubbleColor = if (isUser) {
        bubbleThemeUserColor?.let { Color(it) }
            ?: MaterialTheme.colorScheme.primaryContainer
    } else {
        bubbleThemeAssistantColor?.let { Color(it) }
            ?: MaterialTheme.colorScheme.surfaceVariant
    }
    val richPresentation = message.toolCall?.presentation
    val surfacedFallbackLinks = if (!isUser && richPresentation == null && message.toolCall != null) {
        collectAdditionalUrls(
            visibleText = message.content,
            message.toolCall.resultText,
            message.toolCall.requestJson,
        )
    } else {
        emptyList()
    }
    val suppressAssistantBubble = !isUser && richPresentation != null && message.toolCall?.isSuccess == true
    var showMenu by remember { mutableStateOf(false) }

    // Both user and assistant messages use combinedClickable for long-press → context menu.
    // For assistant messages, MarkdownContent also passes onLongPress through to its
    // inner text composables so that long-press fires even on text with URL annotations.
    val bubbleModifier = Modifier
        .combinedClickable(onClick = {}, onLongClick = { showMenu = true })
        .semantics {
            customActions = listOf(
                CustomAccessibilityAction(label = "Copy message") { showMenu = true; true }
            )
        }

    // The thinking text is hidden by default, even while it streams (#3256). Only the
    // chip shows; the user's tap opens or closes the text, and the TTFT log below needs
    // the arrival of thinking text, which no longer changes the layout.
    val hasStreamingThinking = !isUser && message.isStreaming && !message.thinkingText.isNullOrBlank()
    LaunchedEffect(hasStreamingThinking) {
        if (hasStreamingThinking) onFirstThinkingTextVisible()
    }

    Column(
        modifier = Modifier.fillMaxWidth().onGloballyPositioned {
            if (!isUser && message.isStreaming && message.content.isNotBlank()) onFirstAnswerTokenVisible()
        },
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        // Thinking bubble — closed by default, including while streaming. `expanded` is only the
        // user's choice: a tap on the chip opens or closes the text, and it stays as they left it.
        if (showThinkingProcess && (!message.thinkingText.isNullOrBlank() || message.isStreaming)) {
            var expanded by rememberSaveable(key = "thinking_userExpanded") { mutableStateOf(false) }
            Column(modifier = Modifier.padding(bottom = 4.dp).testTag("think_bubble")) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    AssistChip(
                        onClick = { expanded = !expanded },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Bolt,
                                contentDescription = if (message.isStreaming) "Thinking" else "Thought",
                                modifier = Modifier.size(AssistChipDefaults.IconSize),
                                tint = if (message.isStreaming) PauaPurple else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        label = {
                            if (message.isStreaming) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = "Thinking…",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontStyle = FontStyle.Italic,
                                        ),
                                    )
                                    PauaDotsIndicator(dotSize = 8.dp)
                                }
                            } else {
                                Text(
                                    text = "Thinking",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        },
                        trailingIcon = {
                            Icon(
                                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (expanded) "Collapse thinking" else "Expand thinking",
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = if (message.isStreaming)
                                PauaPurple.copy(alpha = 0.12f)
                            else
                                MaterialTheme.colorScheme.surfaceVariant,
                            labelColor = if (message.isStreaming)
                                PauaPurple
                            else
                                MaterialTheme.colorScheme.onSurfaceVariant,
                            leadingIconContentColor = if (message.isStreaming)
                                PauaPurple
                            else
                                MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                        modifier = Modifier.testTag("thinking_chip"),
                    )
                    if (!message.isStreaming) {
                        IconButton(
                            onClick = { onCopy(message.thinkingText!!) },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "Copy thinking",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (!message.thinkingText.isNullOrBlank()) {
                    AnimatedVisibility(visible = expanded) {
                        Surface(
                            color = if (message.isStreaming)
                                PauaPurple.copy(alpha = 0.08f)
                            else
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .widthIn(max = 320.dp),
                        ) {
                            Text(
                                text = message.thinkingText!!,
                                style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(8.dp).testTag("think_bubble_content"),
                            )
                        }
                    }
                }
            }
        }

        if (!isUser && richPresentation != null) {
            ToolPresentationContent(
                presentation = richPresentation,
                modifier = Modifier
                    .padding(bottom = 4.dp)
                    .widthIn(max = 320.dp),
                onSpeak = onSpeak,
                isSpeaking = isSpeaking,
            )
        }

        // Tool call chip (shown above message bubble for assistant messages)
        if (!isUser && message.toolCall != null) {
            ToolCallChip(
                toolCall = message.toolCall,
                modifier = Modifier
                    .padding(bottom = 4.dp)
                    .widthIn(max = 300.dp),
            )
        }

        if (!suppressAssistantBubble) {
            Box(modifier = bubbleModifier) {
                Surface(
                    color = bubbleColor,
                    shape = RoundedCornerShape(
                        topStart = if (isUser) 18.dp else 4.dp,
                        topEnd = if (isUser) 4.dp else 18.dp,
                        bottomStart = 18.dp,
                        bottomEnd = 18.dp,
                    ),
                    modifier = Modifier
                        .widthIn(max = 300.dp),
                ) {
                    if (isUser) {
                        // User messages: plain text, no link/code parsing needed.
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = message.content,
                                style = fontSizeStyle.let { if (userTextColor != null) it.copy(color = userTextColor) else it },
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    } else {
                        // Assistant messages: render full Markdown with inline + block support.
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            val contentColor = LocalContentColor.current
                            MarkdownContent(
                                text = message.content,
                                style = fontSizeStyle.let { style ->
                                    val baseColor = if (assistantTextColor != null) assistantTextColor else LocalContentColor.current
                                    style.copy(color = baseColor)
                                },
                                onLongPress = { showMenu = true },
                            )
                            if (surfacedFallbackLinks.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                ToolLinkList(urls = surfacedFallbackLinks)
                            }
                            if (message.contextLimitNotice) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "This reply reached the context limit and may be cut short.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (message.interruptedNotice) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Reply cut short: the model stopped responding. Send your message again to retry.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (message.profileAction) {
                                TextButton(
                                    onClick = onOpenUserProfile,
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("intro_view_profile"),
                                ) {
                                    Text("View profile")
                                }
                            }
                            if (onUndoForget != null) {
                                TextButton(onClick = onUndoForget, modifier = Modifier.heightIn(min = 48.dp).testTag("undo_forget")) {
                                    Text("Undo")
                                }
                            }
                            if (onDeleteForgotten != null) {
                                TextButton(onClick = onDeleteForgotten, modifier = Modifier.heightIn(min = 48.dp).testTag("delete_forgotten")) {
                                    Text("Delete from chat")
                                }
                            }
                            if (message.isStreaming) {
                                val generatingMessage = remember { LoadingMessages.randomGenerating() }
                                Row(
                                    modifier = Modifier.padding(top = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    PauaDotsIndicator(dotSize = 8.dp)
                                    Text(
                                        text = generatingMessage,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontStyle = FontStyle.Italic,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            // Per-message TTS speaker button (#785) — only for completed messages
                            if (!message.isStreaming && message.content.isNotBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    IconButton(
                                        onClick = onSpeak,
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (isSpeaking) {
                                                Icons.AutoMirrored.Filled.VolumeUp
                                            } else {
                                                Icons.AutoMirrored.Outlined.VolumeUp
                                            },
                                            contentDescription = if (isSpeaking) "Stop speaking" else "Speak message",
                                            modifier = Modifier.size(16.dp),
                                            tint = LocalContentColor.current.copy(
                                                alpha = if (isSpeaking) 1f else 0.6f,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Copy message") },
                        onClick = {
                            showMenu = false
                            onCopy(message.content)
                        },
                        leadingIcon = {
                            Icon(Icons.Default.ContentCopy, contentDescription = null)
                        },
                    )
                    if (!isUser && !message.isStreaming && message.content.isNotBlank()) {
                        DropdownMenuItem(
                            text = { Text("Report response") },
                            onClick = {
                                showMenu = false
                                onReport(message.content)
                            },
                            leadingIcon = {
                                Icon(Icons.Default.Flag, contentDescription = null)
                            },
                        )
                    }
                }
            }
        }
    }
}

/** #1604: marks composer text that another app supplied; nothing runs until the user sends it. */
@Composable
private fun ExternalDraftNotice(onDiscard: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("chat_external_draft_notice"),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = EXTERNAL_DRAFT_HINT,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDiscard) { Text("Discard") }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────

/**
 * The composer owns its text and selection; the ViewModel's text only replaces it when a new
 * [replacementRevision] arrives (send-clear, smart-reply chips, voice, external drafts).
 *
 * The replacement's own [replacementText] is applied, not the latest [text]: a keystroke that
 * lands between the ViewModel replacement and this effect would otherwise make the two
 * disagree. After applying, and after a restore, the field's text is pushed back through
 * [onTextChanged] so the ViewModel (which `sendMessage` reads) always matches what is shown.
 */
@Composable
internal fun rememberChatComposerDraft(
    text: String,
    replacementRevision: Long,
    replacementText: String = text,
    onTextChanged: (String) -> Unit = {},
): MutableState<TextFieldValue> {
    val draftValue = rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(text, selection = TextRange(text.length)))
    }
    var appliedRevision by rememberSaveable { mutableLongStateOf(replacementRevision) }
    val latestOnTextChanged by rememberUpdatedState(onTextChanged)
    LaunchedEffect(Unit) {
        // Restored after rotation or process death: make the ViewModel match the field.
        if (draftValue.value.text != text) latestOnTextChanged(draftValue.value.text)
    }
    LaunchedEffect(replacementRevision) {
        if (replacementRevision != appliedRevision) {
            if (draftValue.value.text != replacementText) {
                draftValue.value = TextFieldValue(replacementText, selection = TextRange(replacementText.length))
            }
            appliedRevision = replacementRevision
            if (text != replacementText) latestOnTextChanged(replacementText)
        }
    }
    return draftValue
}

/** #3264: a disabled control says why to TalkBack while the model loads again. */
private fun Modifier.waitsForModel(reloading: Boolean): Modifier =
    if (reloading) semantics { stateDescription = "Waiting for the model to load" } else this

/** #3264: the small loading line above the composer while a chat that is already open gets its model back. */
@Composable
internal fun ModelReloadingNotice() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .testTag("chat_model_reloading"),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PauaLoadingRing(size = 14.dp, strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            text = "Loading the model. You can read and type while you wait.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun InputBar(
    text: String,
    textRevision: Long,
    replacementText: String,
    isGenerating: Boolean,
    isReloadingModel: Boolean,
    voiceCaptureState: ChatViewModel.VoiceCaptureState,
    voicePlaybackState: ChatViewModel.VoicePlaybackState,
    voiceMode: ChatViewModel.VoiceMode?,
    voiceInputLevel: State<Float>,
    micHintVisible: Boolean,
    mealPlannerActivity: MealPlannerActivity?,
    onTextChanged: (String) -> Unit,
    onSmartReplySelected: (MealPlannerSuggestion) -> Unit,
    onSend: () -> Unit,
    onSendWhileGenerating: () -> Unit,
    onSendWhileReloading: () -> Unit,
    onCancel: () -> Unit,
    onStartVoiceInput: () -> Unit,
    onStartBackAndForthVoiceInput: () -> Unit,
    onStopVoiceInput: () -> Unit,
    onStopVoiceOutput: () -> Unit,
    modifier: Modifier = Modifier,
    modelCapabilities: com.kernel.ai.core.inference.ModelCapabilities? = null,
    showAttachmentPicker: Boolean,
    onShowAttachmentPickerChange: (Boolean) -> Unit,
    fontSize: Int = 1,
    bubbleThemeUserColor: Long? = null,
) {
    val context = LocalContext.current
    var pendingAttachmentUri by remember { mutableStateOf<Uri?>(null) }
    var pendingAttachmentType by remember { mutableStateOf<AttachmentType?>(null) }

    fun sendPendingAttachment() {
        val uri = pendingAttachmentUri ?: return
        val type = pendingAttachmentType ?: return
        val displayName = uri.getFileName(context) ?: "attachment"
        val prefix = when (type) {
            AttachmentType.Image -> "📷 [Image: $displayName] "
            AttachmentType.Audio -> "🎵 [Audio: $displayName] "
            AttachmentType.File -> "📎 [File: $displayName] "
            else -> "📎 [File: $displayName] "
        }
        onTextChanged(prefix + text.trimStart())
        pendingAttachmentUri = null
        pendingAttachmentType = null
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
        onResult = { uri ->
            if (uri != null) {
                pendingAttachmentUri = uri
                pendingAttachmentType = AttachmentType.Image
                sendPendingAttachment()
            }
            onShowAttachmentPickerChange(false)
        },
    )
    val audioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
        onResult = { uri ->
            if (uri != null) {
                pendingAttachmentUri = uri
                pendingAttachmentType = AttachmentType.Audio
                sendPendingAttachment()
            }
            onShowAttachmentPickerChange(false)
        },
    )
    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
        onResult = { uri ->
            if (uri != null) {
                pendingAttachmentUri = uri
                pendingAttachmentType = AttachmentType.File
                sendPendingAttachment()
            }
            onShowAttachmentPickerChange(false)
        },
    )
    val status = remember(voiceCaptureState, voicePlaybackState, voiceMode, mealPlannerActivity, micHintVisible) {
        when (voiceCaptureState) {
            ChatViewModel.VoiceCaptureState.Idle -> when (voicePlaybackState) {
                ChatViewModel.VoicePlaybackState.Idle -> mealPlannerActivity?.let { activity ->
                    InputBarStatusUiModel(
                        title = activity.title,
                        subtitle = activity.subtitle,
                        icon = if (activity.state == MealPlannerActivityState.WORKING) {
                            Icons.Outlined.Bolt
                        } else {
                            Icons.Outlined.CheckCircle
                        },
                        tone = if (activity.state == MealPlannerActivityState.WORKING) {
                            InputBarStatusTone.WORKING
                        } else {
                            InputBarStatusTone.WAITING
                        },
                    )
                }
                is ChatViewModel.VoicePlaybackState.Speaking -> InputBarStatusUiModel(
                    title = "Speaking reply",
                    subtitle = if (voiceMode == ChatViewModel.VoiceMode.BackAndForth) {
                        "Listening again when done…"
                    } else {
                        voicePlaybackState.text
                    },
                    icon = Icons.Outlined.CheckCircle,
                    tone = InputBarStatusTone.VOICE,
                )
            }
            ChatViewModel.VoiceCaptureState.Preparing -> InputBarStatusUiModel(
                title = "Getting ready…",
                subtitle = if (voiceMode == ChatViewModel.VoiceMode.BackAndForth) {
                    "Back-and-forth mode"
                } else {
                    "One-shot push-to-talk"
                },
                icon = Icons.Default.Mic,
                tone = InputBarStatusTone.VOICE,
            )
            is ChatViewModel.VoiceCaptureState.Listening -> InputBarStatusUiModel(
                title = "Listening, speak now",
                subtitle = voiceCaptureState.transcript.ifBlank {
                    if (micHintVisible) {
                        "Your words are being captured."
                    } else if (voiceMode == ChatViewModel.VoiceMode.BackAndForth) {
                        "Back-and-forth mode"
                    } else {
                        "One-shot push-to-talk"
                    }
                },
                icon = Icons.Default.Mic,
                tone = InputBarStatusTone.VOICE,
                pulse = true,
            )
            is ChatViewModel.VoiceCaptureState.Processing -> InputBarStatusUiModel(
                title = "Processing voice input",
                subtitle = voiceCaptureState.transcript,
                icon = Icons.Outlined.Bolt,
                tone = InputBarStatusTone.VOICE,
            )
        }
    }
    val containerColor = when (status?.tone) {
        InputBarStatusTone.WAITING -> MaterialTheme.colorScheme.tertiaryContainer
        InputBarStatusTone.WORKING,
        InputBarStatusTone.VOICE,
        null,
        -> MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = when (status?.tone) {
        InputBarStatusTone.WAITING -> MaterialTheme.colorScheme.onTertiaryContainer
        InputBarStatusTone.WORKING,
        InputBarStatusTone.VOICE,
        null,
        -> MaterialTheme.colorScheme.onSecondaryContainer
    }
    val plannerSuggestions = if (
        !isGenerating &&
            voiceCaptureState == ChatViewModel.VoiceCaptureState.Idle &&
            voicePlaybackState == ChatViewModel.VoicePlaybackState.Idle
    ) {
        mealPlannerActivity?.suggestions.orEmpty()
    } else {
        emptyList()
    }


    Surface(
        tonalElevation = 4.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            AnimatedVisibility(
                visible = status != null,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                status?.let { currentStatus ->
                    Surface(
                        color = containerColor,
                        tonalElevation = 1.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("chat_voice_status"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(24.dp)) {
                                if (currentStatus.pulse) {
                                    // #1850: ring scales with the live input level while Listening.
                                    Box(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .graphicsLayer {
                                                scaleX = 1f + voiceInputLevel.value.coerceIn(0f, 1f)
                                                scaleY = scaleX
                                            }
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), CircleShape),
                                    )
                                }
                                Icon(
                                    imageVector = currentStatus.icon,
                                    contentDescription = null,
                                    tint = contentColor,
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = currentStatus.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = contentColor,
                                )
                                Text(
                                    text = currentStatus.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = contentColor.copy(alpha = 0.9f),
                                )
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = plannerSuggestions.isNotEmpty(),
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                PlannerSmartReplyChips(
                    suggestions = plannerSuggestions,
                    onSuggestionSelected = onSmartReplySelected,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }

            val inputBarColor = bubbleThemeUserColor
                ?.let { Color(it) }
                ?: MaterialTheme.colorScheme.surfaceBright

            Surface(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(20.dp),
                color = inputBarColor,
                border = BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                ),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    var draftValue by rememberChatComposerDraft(text, textRevision, replacementText, onTextChanged)
                    val draftText = draftValue.text
                    val sendEnabled = draftText.isNotBlank() && !isReloadingModel
                    val showControlRow =
                        draftText.isBlank() ||
                            voiceCaptureState != ChatViewModel.VoiceCaptureState.Idle ||
                            voicePlaybackState != ChatViewModel.VoicePlaybackState.Idle
                    // Secondary row: attachment, voice controls
                    // Keep the draft local so whole-screen recomposition can't move the cursor.
                    // The control row still hides immediately when the draft becomes non-blank.
                    if (showControlRow) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            // Left side: attachment + PTT/Loop
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                // Attachment button — disabled until model supports it
                                val attachmentSupported = modelCapabilities?.supportsAttachments == true
                                Surface(
                                    onClick = { if (attachmentSupported) onShowAttachmentPickerChange(true) },
                                    enabled = attachmentSupported,
                                    shape = RoundedCornerShape(18.dp),
                                    color = if (attachmentSupported) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                    },
                                    modifier = Modifier.testTag("chat_attachment"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = "Attach",
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        tint = if (attachmentSupported) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                        },
                                    )
                                }

                                // PTT / Loop — visible only when idle and no text
                                AnimatedVisibility(
                                    visible = !isGenerating &&
                                        draftText.isBlank() &&
                                        voiceCaptureState == ChatViewModel.VoiceCaptureState.Idle &&
                                        voicePlaybackState == ChatViewModel.VoicePlaybackState.Idle,
                                    enter = fadeIn(),
                                    exit = fadeOut(),
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Surface(
                                            onClick = onStartVoiceInput,
                                            enabled = !isReloadingModel,
                                            shape = RoundedCornerShape(18.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            tonalElevation = 1.dp,
                                            modifier = Modifier
                                                .testTag("chat_voice_start")
                                                .waitsForModel(isReloadingModel)
                                                .graphicsLayer { alpha = if (isReloadingModel) 0.38f else 1f },
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Icon(
                                                    Icons.Default.Mic,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp),
                                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                )
                                                Text(
                                                    text = "PTT",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                )
                                            }
                                        }

                                        OutlinedButton(
                                            onClick = onStartBackAndForthVoiceInput,
                                            enabled = !isReloadingModel,
                                            modifier = Modifier
                                                .testTag("chat_voice_start_loop")
                                                .waitsForModel(isReloadingModel),
                                        ) {
                                            Icon(
                                                Icons.Default.Repeat,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Text(
                                                text = "Loop",
                                                modifier = Modifier.padding(start = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }

                            // Right side: voice-only stop buttons (#911).
                            // Close icon = safe/reversible. Inference cancel uses
                            // a distinct Stop icon + errorContainer background in TextField trailingIcon.
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                AnimatedVisibility(
                                    visible = !isGenerating && voiceCaptureState != ChatViewModel.VoiceCaptureState.Idle,
                                    enter = fadeIn(),
                                    exit = fadeOut(),
                                ) {
                                    IconButton(
                                        onClick = onStopVoiceInput,
                                        modifier = Modifier.testTag("chat_voice_stop_input"),
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "Stop voice input")
                                    }
                                }

                                AnimatedVisibility(
                                    visible = !isGenerating &&
                                        voiceCaptureState == ChatViewModel.VoiceCaptureState.Idle &&
                                        voicePlaybackState != ChatViewModel.VoicePlaybackState.Idle,
                                    enter = fadeIn(),
                                    exit = fadeOut(),
                                ) {
                                    IconButton(
                                        onClick = onStopVoiceOutput,
                                        modifier = Modifier.testTag("chat_voice_stop_output"),
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "Stop spoken reply")
                                    }
                                }
                            }
                    }
                    }
                    // Primary row: full-width text field with send/cancel trailing icon
                    TextField(
                        value = draftValue,
                        onValueChange = { newValue ->
                            draftValue = newValue
                            onTextChanged(newValue.text)
                        },
                        placeholder = { Text("Message Jandal…") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 5,
                        shape = RoundedCornerShape(12.dp),
                        textStyle = when (fontSize) {
                            0 -> MaterialTheme.typography.bodySmall
                            2 -> MaterialTheme.typography.bodyLarge
                            else -> MaterialTheme.typography.bodyMedium
                        },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                        ),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Send,
                        ),
                    // Design contract (#911): the trailing icon is ONLY for
                    // inference/generation cancel — destructive action.
                    // Voice/TTS stop uses separate Close-icon surfaces elsewhere.
                    // Visual distinction: Stop icon + errorContainer background
                    // vs the plain Close-icon IconButtons used for voice stops.
                    keyboardActions = KeyboardActions(
                        onSend = {
                            when {
                                draftText.isBlank() -> Unit
                                isReloadingModel -> onSendWhileReloading()
                                isGenerating -> onSendWhileGenerating()
                                else -> onSend()
                            }
                        },
                    ),
                    trailingIcon = {
                        if (isGenerating) {
                            Surface(
                                onClick = onCancel,
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier
                                    .testTag("chat_cancel_generation")
                                    .padding(end = 10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Stop,
                                    contentDescription = "Cancel response",
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                            } else {
                                IconButton(
                                    modifier = Modifier
                                        .padding(end = 10.dp)
                                        .testTag("chat_send")
                                        .waitsForModel(isReloadingModel),
                                    onClick = onSend,
                                    enabled = sendEnabled,
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Send,
                                        contentDescription = "Send",
                                        tint = if (sendEnabled) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                        },
                                    )
                                }
                            }
                        },
                    )
                }
            }
        }
    }
    if (showAttachmentPicker) {
        AttachmentPickerBottomSheet(
            onDismiss = { onShowAttachmentPickerChange(false) },
            onImageSelected = { imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
            onAudioSelected = { audioPicker.launch("audio/*") },
            onFileSelected = { filePicker.launch("*/*") },
        )
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AttachmentPickerBottomSheet(
    onDismiss: () -> Unit,
    onImageSelected: () -> Unit,
    onAudioSelected: () -> Unit,
    onFileSelected: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        dragHandle = { ModelSettingsDragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                text = "Attach",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            AttachmentPickerOption(
                icon = Icons.Default.Image,
                label = "Photo or video",
                onClick = onImageSelected,
            )
            AttachmentPickerOption(
                icon = Icons.Default.Mic,
                label = "Audio",
                onClick = onAudioSelected,
            )
            AttachmentPickerOption(
                icon = Icons.Default.AttachFile,
                label = "File",
                onClick = onFileSelected,
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun AttachmentPickerOption(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(16.dp))
            Text(label, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
internal fun PlannerSmartReplyChips(
    suggestions: List<MealPlannerSuggestion>,
    onSuggestionSelected: (MealPlannerSuggestion) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .testTag("planner_smart_reply_row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        suggestions.forEachIndexed { index, suggestion ->
            AssistChip(
                onClick = { onSuggestionSelected(suggestion) },
                label = { Text(suggestion.label) },
                modifier = Modifier.testTag("planner_smart_reply_chip_$index"),
            )
        }
    }
}

private data class InputBarStatusUiModel(
    val title: String,
    val subtitle: String,
    val pulse: Boolean = false,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val tone: InputBarStatusTone,
)

private enum class InputBarStatusTone {
    VOICE,
    WORKING,
    WAITING,
}

@Composable
private fun EmptyConversationHint(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "\uD83E\uDE74",
                style = MaterialTheme.typography.displayMedium,
            )
            Text(
                text = "Kia ora. What can I do for ya?",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
private fun LoadingContent() {
    val theme = remember { LoadingMessages.randomTheme() }
    val steps = listOf(theme.first, theme.second, theme.third)
    // Icons cycle through the three loading phases: model init → warmup → ready
    val stepIcons = listOf(
        Icons.Outlined.Memory,
        Icons.Outlined.Bolt,
        Icons.Outlined.CheckCircle,
    )
    var step by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        repeat(steps.size - 1) { i ->
            delay(2_500L)
            step = i + 1
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 32.dp),
        ) {
            PauaLoadingRing(size = 64.dp, strokeWidth = 5.dp)
            AnimatedContent(
                targetState = step,
                transitionSpec = {
                    (fadeIn(animationSpec = tween(400)) +
                        slideInVertically(animationSpec = tween(400)) { it / 2 }) togetherWith
                        (fadeOut(animationSpec = tween(200)) +
                            slideOutVertically(animationSpec = tween(200)) { -it / 2 })
                },
                modifier = Modifier.padding(top = 16.dp),
                label = "loadingStep",
            ) { currentStep ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = stepIcons[currentStep],
                        contentDescription = null,
                        modifier = Modifier
                            .padding(bottom = 8.dp)
                            .size(32.dp),
                        tint = PauaTeal,
                    )
                    Text(
                        text = steps[currentStep],
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
            Text(
                text = "${step + 1} / ${steps.size}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            Text(
                text = "Still loading the on-device model. This can take a while after sleep or switching apps, so keep this screen open.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 16.dp),
            )
            PauaShimmerBar(
                width = 220.dp,
                height = 4.dp,
                modifier = Modifier.padding(top = 24.dp),
            )
        }
        }
    }
}

@Composable
internal fun ModelInitializationFailedContent(
    message: String,
    onRetry: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 32.dp, vertical = 24.dp),
        ) {
            Text(
                text = "Couldn't start the on-device model",
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Text(
                text = message,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp),
            )
            Button(
                onClick = onRetry,
                modifier = Modifier.padding(top = 16.dp),
            ) {
                Text("Retry model loading")
            }
        }
    }
}

@Composable
internal fun OnboardingContent(
    isDownloading: Boolean,
    modelProgress: List<ChatUiState.ModelDownloadProgress>,
    onRetry: (KernelModel) -> Unit,
    onDownloadModel: (KernelModel) -> Unit,
    onNavigateToModelManagement: () -> Unit,
    downloadSources: Map<KernelModel, DownloadSource> = emptyMap(),
    gatedStatuses: Map<KernelModel, GatedModelStatus> = emptyMap(),
    conversationReadiness: ConversationModelReadiness? = null,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 32.dp, vertical = 24.dp),
        ) {
            Text(text = "🩴", style = MaterialTheme.typography.displayLarge)
            Text(
                text = "Kia ora, welcome to Jandal",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(top = 16.dp),
            )

            // ── Explanatory copy ─────────────────────────────────────────────
            when (conversationReadiness) {
                is ConversationModelReadiness.ActionRequired -> {
                    Text(
                        text = "Action Required",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    Text(
                        text = "Chat needs a conversation model before you can start talking to Jandal.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                is ConversationModelReadiness.Preparing -> {
                    Text(
                        text = "Preparing conversation model",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    Text(
                        text = "Downloading ${conversationReadiness.downloadingModel.displayName}… " +
                            "Chat will be available once it finishes.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    ConversationDownloadProgress(
                        progress = conversationReadiness.progress,
                    )
                }
                is ConversationModelReadiness.FallbackActive -> {
                    Text(
                        text = "Chat is available with ${KernelModel.GEMMA_4_E2B.displayName}.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    Text(
                        text = "Download ${conversationReadiness.recommendedModel.displayName} for best performance on this device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                is ConversationModelReadiness.FallbackPreparing -> {
                    Text(
                    text = "Chat is available with ${conversationReadiness.fallbackModel.displayName}.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    Text(
                    text = "${conversationReadiness.downloadingModel.displayName} is downloading " +
                            "for the best experience on this device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    ConversationDownloadProgress(
                        progress = conversationReadiness.progress,
                    )
                }
                null, is ConversationModelReadiness.Ready -> {
                    Text(
                        text = if (isDownloading) {
                            "Downloading AI models… please stay connected to Wi-Fi."
                        } else {
                            "On-device AI models are required and will download automatically."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }

            val conversationModels = setOf(
                KernelModel.GEMMA_4_E4B,
                KernelModel.GEMMA_4_E2B,
            )
            val otherModels = modelProgress.filter { it.model !in conversationModels }
            val conversationBlocking = modelProgress.filter { it.model in conversationModels }

            // ── Conversation-model actions (when blocking Chat) ─────────────
            if (conversationReadiness is ConversationModelReadiness.ActionRequired) {
                // Show a clear recovery card instead of a blank model row
                ConversationModelRecoveryCard(
                    recommendedModel = conversationReadiness.recommendedModel,
                    fallbackModel = conversationReadiness.fallbackModel,
                    onDownload = onDownloadModel,
                    modifier = Modifier.padding(top = 20.dp),
                )
            } else if (conversationReadiness is ConversationModelReadiness.FallbackActive) {
                // E-2B is ready; recommend E-4B
                ConversationModelRecommendationCard(
                    recommendedModel = conversationReadiness.recommendedModel,
                    onDownload = onDownloadModel,
                    modifier = Modifier.padding(top = 20.dp),
                )
            }

            val blockingBanner = deriveBlockingBanner(
                otherModels = otherModels,
                downloadSources = downloadSources,
                gatedStatuses = gatedStatuses,
            )
            if (blockingBanner != null) {
                BlockingBanner(
                    data = blockingBanner,
                    onRetry = onRetry,
                    onNavigateToModelManagement = onNavigateToModelManagement,
                    modifier = Modifier.padding(top = 20.dp),
                )
            }

            // ── Other model rows (Arctic Embed, vocabulary, etc.) ──────────
            if (otherModels.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .padding(top = 20.dp)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    otherModels.forEach { item ->
                        val source = downloadSources[item.model]
                        ModelCardCompact(
                            title = item.displayName,
                            description = item.sizeLabel,
                            state = item.state.toAvailability(
                                model = item.model,
                                source = source ?: DownloadSource.USER_INITIATED,
                                gated = gatedStatuses[item.model] ?: GatedModelStatus.NONE,
                            ),
                            showLock = item.model.isGated,
                        )
                        TermsOfUseLinkWithSheet()
                    }
                }
            }

            // ── Conversation model compact rows when not blocking ───────────
            // Show E2B/E4B as compact cards only when readiness is Ready
            if (conversationReadiness is ConversationModelReadiness.Ready &&
                conversationBlocking.isNotEmpty()
            ) {
                Column(
                    modifier = Modifier
                        .padding(top = 20.dp)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    conversationBlocking.forEach { item ->
                        val source = downloadSources[item.model]
                        ModelCardCompact(
                            title = item.displayName,
                            description = item.sizeLabel,
                            state = item.state.toAvailability(
                                model = item.model,
                                source = source ?: DownloadSource.USER_INITIATED,
                                gated = gatedStatuses[item.model] ?: GatedModelStatus.NONE,
                            ),
                            showLock = item.model.isGated,
                        )
                        TermsOfUseLinkWithSheet()
                    }
                }
            }

            // ── Manage models (always visible) ──────────────────────────────
            TextButton(
                onClick = onNavigateToModelManagement,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Text("Manage models")
            }
        }
    }
}

@Composable
internal fun ConversationDownloadProgress(
    progress: Float?,
) {
    Spacer(modifier = Modifier.height(8.dp))
    val percent = progress?.takeIf { it > 0f }?.let { (it * 100).roundToInt() }
    val progressModifier = Modifier
        .fillMaxWidth()
        .semantics {
            contentDescription = "Download progress"
            if (percent != null) stateDescription = "$percent percent"
        }
    if (progress != null && progress > 0f) {
        LinearProgressIndicator(
            progress = progress,
            modifier = progressModifier,
        )
    } else {
        LinearProgressIndicator(
            modifier = progressModifier,
        )
    }
}

@Composable
private fun ConversationModelRecoveryCard(
    recommendedModel: KernelModel,
    fallbackModel: KernelModel,
    onDownload: (KernelModel) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f),
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Conversation model required",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Recommended: ${recommendedModel.displayName} " +
                    "(${formatBytesShort(recommendedModel.approxSizeBytes)}) — " +
                    "best performance on this device.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { onDownload(recommendedModel) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Download ${recommendedModel.displayName}")
            }
            TermsOfUseLinkWithSheet(modifier = Modifier.padding(top = 8.dp))
            if (fallbackModel != recommendedModel) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "or use the smaller fallback:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { onDownload(fallbackModel) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Download ${fallbackModel.displayName} " +
                        "(${formatBytesShort(fallbackModel.approxSizeBytes)})")
                }
            }
        }
    }
}

@Composable
private fun ConversationModelRecommendationCard(
    recommendedModel: KernelModel,
    onDownload: (KernelModel) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.3f),
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Upgrade recommended",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.secondary,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Download ${recommendedModel.displayName} " +
                    "(${formatBytesShort(recommendedModel.approxSizeBytes)}) " +
                    "for the best experience on this device.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { onDownload(recommendedModel) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Download ${recommendedModel.displayName}")
            }
            TermsOfUseLinkWithSheet(modifier = Modifier.padding(top = 8.dp))
        }
    }
}

/** Compact byte formatting for inline use. */
internal fun formatBytesShort(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1_000_000_000f)
    bytes >= 1_000_000L -> "%.0f MB".format(bytes / 1_000_000f)
    else -> "$bytes B"
}

// ── Required-model blocking action helpers ──────────────────────────────

/** Opaque action kind for the top-level blocking banner. */
private sealed class BlockingAction {
    data class Retry(val model: KernelModel) : BlockingAction()
    data object OpenModelManagement : BlockingAction()
}

/** Derived data for rendering a top-level blocker banner. */
private data class BlockingBannerData(
    val title: String,
    val message: String,
    val primaryActionLabel: String,
    val primaryAction: BlockingAction,
)

/**
 * Scans [otherModels] (non-conversation models) and returns the first blocking
 * banner, or null if no required model has an actionable blocker.
 *
 * Priority order (deterministic by iteration):
 * 1. License required (gated model needs license review)
 * 2. Download failed (error state)
 * 3. Access denied / approval pending / insufficient storage
 */
private fun deriveBlockingBanner(
    otherModels: List<ChatUiState.ModelDownloadProgress>,
    downloadSources: Map<KernelModel, DownloadSource>,
    gatedStatuses: Map<KernelModel, GatedModelStatus> = emptyMap(),
): BlockingBannerData? {
    for (item in otherModels) {
        val source = downloadSources[item.model] ?: DownloadSource.USER_INITIATED
        val gated = gatedStatuses[item.model] ?: GatedModelStatus.NONE
        val availability = item.state.toAvailability(
            model = item.model,
            source = source,
            gated = gated,
        )
        when (availability) {
            is ModelAvailabilityState.ActionRequired -> when (val reason = availability.reason) {
                is ActionReason.LicenseRequired -> return BlockingBannerData(
                    title = "License required",
                    message = "${item.model.displayName} needs a license to download. " +
                        "Review it in Model Management to continue.",
                    primaryActionLabel = "Review license in Model Management",
                    primaryAction = BlockingAction.OpenModelManagement,
                )
                is ActionReason.DownloadFailed -> return BlockingBannerData(
                    title = "Download failed",
                    message = "Failed to download ${item.model.displayName}.\n${reason.message}",
                    primaryActionLabel = "Retry download",
                    primaryAction = BlockingAction.Retry(item.model),
                )
                is ActionReason.ApprovalPending -> return BlockingBannerData(
                    title = "Approval pending",
                    message = "Access request is pending for ${item.model.displayName}.",
                    primaryActionLabel = "Check status in Model Management",
                    primaryAction = BlockingAction.OpenModelManagement,
                )
                is ActionReason.AccessApprovalRequired -> return BlockingBannerData(
                    title = "Additional access required",
                    message = "${item.model.displayName} requires access approval from " +
                        "${reason.providerName}.",
                    primaryActionLabel = "Check in Model Management",
                    primaryAction = BlockingAction.OpenModelManagement,
                )
                is ActionReason.InsufficientStorage -> return BlockingBannerData(
                    title = "Insufficient storage",
                    message = "Free up storage space to download ${item.model.displayName}.",
                    primaryActionLabel = "Manage storage",
                    primaryAction = BlockingAction.OpenModelManagement,
                )
            }
            is ModelAvailabilityState.Unavailable -> when (val reason = availability.reason) {
                is UnavailableReason.AccessDenied -> return BlockingBannerData(
                    title = "Access denied",
                    message = "Access to ${item.model.displayName} has been denied. " +
                        "Check your access in Model Management.",
                    primaryActionLabel = "Check in Model Management",
                    primaryAction = BlockingAction.OpenModelManagement,
                )
                else -> { /* Other unavailable reasons unrelated to gating */ }
            }
            else -> { /* Not a blocker — proceed to next model */ }
        }
    }
    return null
}

@Composable
private fun BlockingBanner(
    data: BlockingBannerData,
    onRetry: (KernelModel) -> Unit,
    onNavigateToModelManagement: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (data.primaryAction) {
        is BlockingAction.Retry -> {
            Card(
                modifier = modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f),
                ),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = data.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = data.message,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { onRetry(data.primaryAction.model) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(data.primaryActionLabel)
                    }
                }
            }
        }
        is BlockingAction.OpenModelManagement -> {
            Card(
                modifier = modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f),
                ),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = data.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = data.message,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onNavigateToModelManagement,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(data.primaryActionLabel)
                    }
                }
            }
        }
    }
}



@Composable
private fun ToolCallChip(toolCall: ToolCallInfo, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val toolLinks = remember(toolCall.requestJson, toolCall.resultText) {
        collectAdditionalUrls(
            visibleText = toolCall.resultText,
            toolCall.requestJson,
        )
    }
    val clipboardManager = LocalClipboardManager.current
    val hasRichPresentation = toolCall.presentation != null

    Column(modifier = modifier.fillMaxWidth()) {
        // Collapsed state: Material 3 AssistChip with proper icons (#952)
        AssistChip(
            onClick = { expanded = !expanded },
            leadingIcon = {
                Icon(
                    imageVector = if (toolCall.isSuccess) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                    contentDescription = if (toolCall.isSuccess) "Tool succeeded" else "Tool failed",
                    modifier = Modifier.size(AssistChipDefaults.IconSize),
                    tint = if (toolCall.isSuccess) Color(0xFF4CAF50) else Color(0xFFF44336),
                )
            },
            label = { Text(toolCall.skillName, style = MaterialTheme.typography.labelMedium) },
            trailingIcon = {
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    modifier = Modifier.size(16.dp),
                )
            },
            modifier = Modifier.testTag("tool_chip"),
        )

        // Expanded: rich presentation or raw text fallback
        AnimatedVisibility(visible = expanded) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceVariant,
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    if (hasRichPresentation) {
                        ToolPresentationContent(
                            presentation = toolCall.presentation!!,
                            compact = true,
                        )
                    } else {
                        Text(
                            text = "Request: ${toolCall.requestJson}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Result: ${toolCall.resultText}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (toolLinks.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        ToolLinkList(urls = toolLinks)
                    }

                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        AssistChip(
                            onClick = {
                                val text = "[Tool: ${toolCall.skillName}]\n" +
                                    "Request: ${toolCall.requestJson}\n" +
                                    "Result: ${toolCall.resultText}"
                                clipboardManager.setText(AnnotatedString(text))
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            label = { Text("Copy") },
                        )
                    }
                }
            }
        }
    }
}

// ─────────────────── In-chat model settings sheet ───────────────────

@Composable
private fun ModelSettingsDragHandle() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(32.dp)
                .height(4.dp)
                .background(MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(2.dp)),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelSettingsSheet(
    model: KernelModel,
    capabilities: ModelCapabilities,
    activeBackend: BackendType?,
    temperature: Float,
    onTemperatureChange: (Float) -> Unit,
    topP: Float,
    onTopPChange: (Float) -> Unit,
    topK: Int,
    onTopKChange: (Int) -> Unit,
    showThinking: Boolean,
    onShowThinkingChange: (Boolean) -> Unit,
    isApplying: Boolean = false,
    onApply: () -> Unit,
    onCancel: () -> Unit,
    onReset: () -> Unit,
)
{
    Column(
        modifier = Modifier
            .fillMaxHeight(0.7f)
            .padding(horizontal = 16.dp, vertical = 16.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        // Header
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.Tune,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = model.displayName,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 8.dp),
            )
        }

        Spacer(Modifier.height(8.dp))

        // Backend info label
        val backendLabel = when (activeBackend) {
            BackendType.NPU -> "NPU (hardware sampler — temperature/top-p/top-k use fixed values)"
            BackendType.GPU -> "GPU"
            BackendType.CPU -> "CPU"
            else -> ""
        }
        if (backendLabel.isNotBlank()) {
            Text(
                text = backendLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
        }

        // Sampler controls — hidden when NPU (hardware sampler, SamplerConfig ignored)
        if (activeBackend != BackendType.NPU) {
            // Temperature
            _SliderRow(
                label = "Temperature",
                valueLabel = "%.1f".format(temperature),
                value = temperature,
                valueRange = 0.1f..2.0f,
                steps = 18,
                onValueChangeFinished = { newVal ->
                    val snapped = (newVal * 10).roundToInt() / 10f
                    onTemperatureChange(snapped)
                },
            )

            // Top-P
            _SliderRow(
                label = "Top-P",
                valueLabel = "%.2f".format(topP),
                value = topP,
                valueRange = 0.0f..1.0f,
                steps = 19,
                onValueChangeFinished = { newVal ->
                    val snapped = (newVal * 20).roundToInt() / 20f
                    onTopPChange(snapped)
                },
            )

            // Top-K
            _SliderRow(
                label = "Top-K",
                valueLabel = "$topK",
                value = topK.toFloat(),
                valueRange = 1f..100f,
                steps = 98,
                onValueChangeFinished = { newVal ->
                    onTopKChange(newVal.roundToInt())
                },
            )
        } else {
            Text(
                text = "Sampler controls (temperature, top-p, top-k) are not available with " +
                    "the NPU backend, which uses a fixed hardware sampler.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Thinking toggle — only when the model supports it
        if (capabilities.supportsThinking) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Thinking mode",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "Enable chain-of-thought reasoning. Disabling saves tokens and speeds up responses.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = showThinking,
                    onCheckedChange = onShowThinkingChange,
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Reset button
        OutlinedButton(
            onClick = onReset,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Reset to defaults")
        }

        Spacer(Modifier.height(16.dp))

        // Apply / Cancel buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.weight(1f),
            ) {
                Text("Cancel")
            }
            Button(
                onClick = onApply,
                modifier = Modifier.weight(1f),
                enabled = !isApplying,
            ) {
                Text(if (isApplying) "Applying…" else "Apply")
            }
        }

        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun _SliderRow(
    label: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChangeFinished: (Float) -> Unit,
) {
    var temp by remember { mutableFloatStateOf(value) }
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Slider(
            value = temp,
            onValueChange = { temp = it },
            onValueChangeFinished = {
                onValueChangeFinished(temp)
            },
            valueRange = valueRange,
            steps = steps,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
    }
}

@Suppress("SameParameterValue")
private fun Uri.getFileName(context: android.content.Context): String? {
    var name: String? = null
    context.contentResolver.query(this, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && cursor.moveToFirst()) {
            name = cursor.getString(idx)
        }
    }
    return name
}

/**
 * Decode a wallpaper bitmap from either an app-private file path or an external content URI.
 *
 * - Absolute file paths (starting with "/") are decoded directly via [BitmapFactory.decodeFile].
 * - Content URIs and other references are decoded via [ContentResolver.openInputStream].
 *
 * Returns null if the image cannot be read or decoded.
 */
private fun wallpaperBitmap(
    context: android.content.Context,
    uriStr: String,
): android.graphics.Bitmap? {
    return try {
        if (uriStr.startsWith("/")) {
            android.graphics.BitmapFactory.decodeFile(
                uriStr,
                android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 },
            )
        } else {
            val uri = android.net.Uri.parse(uriStr)
            context.contentResolver.openInputStream(uri)?.use { stream ->
                android.graphics.BitmapFactory.decodeStream(
                    stream,
                    null,
                    android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 },
                )
            }
        }
    } catch (_: java.lang.Exception) {
        null
    }
}
