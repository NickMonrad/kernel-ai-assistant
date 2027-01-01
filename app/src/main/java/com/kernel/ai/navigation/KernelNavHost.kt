package com.kernel.ai.navigation

import android.net.Uri
import androidx.compose.animation.EnterTransition
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Spacer
import com.kernel.ai.ExternalChatRequest
import com.kernel.ai.core.inference.InferenceGenerationService
import com.kernel.ai.core.memory.entity.FavouriteShortcutEntity
import com.kernel.ai.core.memory.entity.RecentShortcutEntity
import com.kernel.ai.core.memory.shortcut.FavouriteShortcutRepository
import com.kernel.ai.core.memory.shortcut.RecentShortcutTracker
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Note
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationDrawerItem
import com.kernel.ai.feature.settings.ClockSettingsScreen
import com.kernel.ai.feature.settings.DateTimeSettingsScreen
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.kernel.ai.feature.chat.ActionsScreen
import com.kernel.ai.feature.chat.ChatScreen
import com.kernel.ai.feature.chat.ConversationListScreen
import com.kernel.ai.feature.chat.GettingStartedScreen
import com.kernel.ai.feature.chat.setup.SetupWizardScreen
import com.kernel.ai.feature.convert.ConvertScreen
import com.kernel.ai.feature.convert.mapQueryParamToConvertTab
import com.kernel.ai.feature.settings.AppPermissionsScreen
import com.kernel.ai.feature.settings.AboutScreen
import com.kernel.ai.feature.settings.LegalPrivacyScreen
import com.kernel.ai.feature.settings.ModelsVoicesWakeWordScreen
import com.kernel.ai.feature.settings.DataPrivacySummaryScreen
import com.kernel.ai.feature.settings.OpenSourceLicensesScreen
import com.kernel.ai.feature.settings.ContactAliasesScreen
import com.kernel.ai.feature.settings.ImportantDatesScreen
import com.kernel.ai.feature.settings.ListItemsScreen
import com.kernel.ai.feature.settings.ChatPreferencesScreen
import com.kernel.ai.feature.settings.ListsScreen
import com.kernel.ai.feature.settings.NextcloudSettingsScreen
import com.kernel.ai.feature.settings.NextcloudSharingScreen
import com.kernel.ai.feature.settings.MealPlansScreen
import com.kernel.ai.feature.settings.MemoryScreen
import com.kernel.ai.feature.settings.ModelManagementScreen
import com.kernel.ai.feature.settings.ModelSettingsScreen
import com.kernel.ai.feature.settings.ScheduledAlarmsScreen
import com.kernel.ai.feature.settings.SettingsScreen
import com.kernel.ai.feature.settings.SidePanelScreen
import com.kernel.ai.feature.settings.UserProfileScreen
import com.kernel.ai.feature.settings.NotesScreen
import com.kernel.ai.feature.settings.NoteDetailScreen
import com.kernel.ai.feature.settings.VoiceScreen
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.launch
private const val ROUTE_LIST = "conversation_list"
private const val ROUTE_ACTIONS = "actions"
private const val ROUTE_ACTIONS_OPEN = "actions?openSheet=true"
private const val ROUTE_ACTIONS_VOICE = "actions?startVoice=true"
private const val ROUTE_CHAT = "chat"
internal const val ROUTE_SETTINGS = "settings"
internal const val ROUTE_SETUP_WIZARD = "setup_wizard"
internal const val ROUTE_USER_PROFILE = "settings/user_profile"
internal const val ROUTE_MEMORY = "settings/memory"
internal const val ROUTE_IMPORTANT_DATES = "settings/important_dates"
internal const val ROUTE_VOICE = "settings/voice"
/** Settings › Voice scrolled to the speech model's Terms row. Reached from a voice refusal's action (#2049). */
internal const val ROUTE_VOICE_TERMS = "settings/voice?scrollTo=true"
private const val ROUTE_MODEL_SETTINGS = "settings/model_settings"
private const val ROUTE_MODEL_MANAGEMENT = "settings/model_management?scrollTo={scrollTo}"
private const val ARG_SCROLL_TO = "scrollTo"
internal const val ROUTE_ABOUT = "settings/about"
internal const val ROUTE_GETTING_STARTED = "getting_started"
private const val ROUTE_LEGAL_PRIVACY = "settings/legal_privacy"
private const val ROUTE_MODELS_VOICES_WAKE_WORD = "settings/models_voices_wake_word"
private const val ROUTE_DATA_PRIVACY_SUMMARY = "settings/data_privacy_summary"
private const val ROUTE_OPEN_SOURCE_LICENSES = "settings/open_source_licenses"
internal const val ROUTE_APP_PERMISSIONS = "settings/app_permissions"
internal const val ROUTE_CHAT_PREFERENCES = "settings/chat_preferences"
internal const val ROUTE_CONTACT_ALIASES = "settings/contact_aliases"
private const val ROUTE_SCHEDULED_ALARMS = "settings/scheduled_alarms"
internal const val ROUTE_SIDE_PANEL = "settings/side_panel"
internal const val ROUTE_CLOCK_SETTINGS = "settings/clock_settings"
internal const val ROUTE_DATE_TIME_SETTINGS = "settings/date_time"
internal const val ROUTE_NEXTCLOUD_SETTINGS = "settings/nextcloud"
private const val ARG_PENDING_LIST_ID = "pendingListId"
private const val ARG_PENDING_LIST_NAME = "pendingListName"
private const val ARG_NEXTCLOUD_COLLECTION_ID = "collectionId"
/** Nextcloud lists, optionally carrying the list whose contextual setup started this visit. */
private const val ROUTE_NEXTCLOUD_LISTS =
    "$ROUTE_NEXTCLOUD_SETTINGS?$ARG_PENDING_LIST_ID={$ARG_PENDING_LIST_ID}&$ARG_PENDING_LIST_NAME={$ARG_PENDING_LIST_NAME}"
private const val ROUTE_NEXTCLOUD_SHARING =
    "$ROUTE_NEXTCLOUD_SETTINGS/sharing/{$ARG_NEXTCLOUD_COLLECTION_ID}"

/** Result key for the message a completed contextual Nextcloud setup leaves for its origin. */
internal const val KEY_LISTS_EXTERNAL_MESSAGE = "listsExternalMessage"
internal const val ROUTE_MEAL_PLANS = "meal_plans"
internal const val ROUTE_LISTS = "lists"
private const val ROUTE_LIST_ITEMS = "lists/{listId}"
private const val ROUTE_TOOLS = "tools"
internal const val ROUTE_TOOLS_LEARN = "tools/learn"
internal const val ROUTE_CONVERT = "convert"
internal const val ROUTE_NOTES = "settings/notes"
private const val ROUTE_NOTE_DETAIL = "settings/notes/{noteId}"
private const val ARG_NOTE_ID = "noteId"
private const val ARG_LIST_ID = "listId"
private const val ARG_CONVERSATION_ID = "conversationId"
private const val ARG_INITIAL_QUERY = "initialQuery"
private const val ARG_MINIMAL_CONTEXT = "minimalContext"
private const val ARG_SPEAK_RESPONSE = "speakResponse"
/** #2530: a new chat opened from the welcome card; its first reply is saved to the profile, not sent to Gemma. */
private const val ARG_INTRO_CHAT = "introChat"
private const val ARG_START_VOICE = "startVoice"
private val LISTS_WIDGET_DEEP_LINK = Regex("^lists/\\d+$")
private const val ARG_WIDGET_QUERY = "widgetQuery"
private const val ARG_WIDGET_VOICE = "widgetVoice"
private const val ARG_WIDGET_HOLD_SEQ = "widgetHoldSeq"
private const val ARG_DRAFT_QUERY = "draftQuery"
/** #1604: the draft came from another app, so the UI labels it as such. */
private const val ARG_DRAFT_EXTERNAL = "draftExternal"
private const val STATE_OPEN_SHEET_CONSUMED = "openSheetConsumed"
private const val STATE_START_VOICE_CONSUMED = "startVoiceConsumed"
private const val STATE_WIDGET_QUERY_CONSUMED = "widgetQueryConsumed"
private const val STATE_ROUTE_DRAFT_CONSUMED = "routeDraftConsumed"
private const val NEW_MEAL_PLAN_INITIAL_QUERY = "plan meals"

private val BOTTOM_NAV_ROUTES = setOf(ROUTE_LIST, ROUTE_ACTIONS, ROUTE_TOOLS)

private const val ARG_QUERY_HOLD_SEQ = "queryHoldSeq"
/** #3389: the query goes on in the existing chat, with its history. */
private const val ARG_CARRY_ON = "carryOn"

internal fun buildChatRoute(
    initialQuery: String? = null,
    minimalContext: Boolean = false,
    speakResponse: Boolean = false,
    externalDraft: String? = null,
    queryHoldSeq: Int = InferenceGenerationService.NO_HANDOFF,
    introChat: Boolean = false,
): String {
    val encodedQuery = initialQuery?.trim()?.takeIf { it.isNotEmpty() }?.let(::encodeRouteQueryValue)
    val encodedDraft = externalDraft?.takeIf { it.isNotBlank() }?.let(::encodeRouteQueryValue)
    val params = buildList {
        encodedQuery?.let { add("$ARG_INITIAL_QUERY=$it") }
        if (minimalContext) add("$ARG_MINIMAL_CONTEXT=true")
        if (speakResponse) add("$ARG_SPEAK_RESPONSE=true")
        if (introChat) add("$ARG_INTRO_CHAT=true")
        encodedDraft?.let { add("$ARG_DRAFT_QUERY=$it") }
        if (queryHoldSeq != InferenceGenerationService.NO_HANDOFF) add("$ARG_QUERY_HOLD_SEQ=$queryHoldSeq")
    }
    return if (params.isEmpty()) ROUTE_CHAT else "$ROUTE_CHAT?${params.joinToString("&")}"
}

/** The `chat/{id}` destination's pattern, with the optional query a held locked action's answer carries (#2673). */
private val EXISTING_CHAT_ROUTE_PATTERN =
    "$ROUTE_CHAT/{$ARG_CONVERSATION_ID}?$ARG_INITIAL_QUERY={$ARG_INITIAL_QUERY}&$ARG_SPEAK_RESPONSE={$ARG_SPEAK_RESPONSE}" +
        "&$ARG_QUERY_HOLD_SEQ={$ARG_QUERY_HOLD_SEQ}&$ARG_CARRY_ON={$ARG_CARRY_ON}"

/**
 * #2673: an existing conversation with a query to send in it, e.g. the spoken answer to a held locked action. Opening a
 * conversation without a query stays the plain `chat/{id}`.
 */
internal fun buildExistingChatRoute(
    conversationId: String,
    initialQuery: String,
    speakResponse: Boolean,
    queryHoldSeq: Int = InferenceGenerationService.NO_HANDOFF,
    carryOn: Boolean = false,
): String {
    val params = buildList {
        add("$ARG_INITIAL_QUERY=${encodeRouteQueryValue(initialQuery.trim())}")
        if (speakResponse) add("$ARG_SPEAK_RESPONSE=true")
        if (queryHoldSeq != InferenceGenerationService.NO_HANDOFF) add("$ARG_QUERY_HOLD_SEQ=$queryHoldSeq")
        if (carryOn) add("$ARG_CARRY_ON=true")
    }
    return "$ROUTE_CHAT/${encodeRouteQueryValue(conversationId)}?${params.joinToString("&")}"
}

internal fun buildNewMealPlanChatRoute(): String =
    buildChatRoute(
        initialQuery = NEW_MEAL_PLAN_INITIAL_QUERY,
        minimalContext = true,
    )

internal fun buildModelManagementRoute(scrollTo: Boolean = false): String =
    "settings/model_management?scrollTo=$scrollTo"

internal fun buildSidePanelTabRoute(tab: String): String =
    "$ROUTE_SIDE_PANEL?tab=$tab"

/** Clock → Stopwatch tab; the destination of the ongoing stopwatch notification body (#1553). */
internal val ROUTE_CLOCK_STOPWATCH: String = buildSidePanelTabRoute("stopwatch")

/**
 * Routes [com.kernel.ai.MainActivity] may navigate to from its `navigation_route` extra: the Lists
 * shortcut/widget deep links and the stopwatch notification. Anything else is ignored.
 */
internal fun isAllowedExternalNavigationRoute(route: String): Boolean =
    route == ROUTE_LISTS || route.matches(LISTS_WIDGET_DEEP_LINK) || route == ROUTE_CLOCK_STOPWATCH ||
        route == ROUTE_VOICE_TERMS

/**
 * #1952: widget/ADB voice handoff from a chat back stack into Actions. The default crossfade let the
 * outgoing chat composer show through Actions' first frames, so this one navigation enters without a
 * transition: Actions has an opaque surface and replaces chat immediately. Any other route pair keeps
 * the NavHost default (`null`).
 */
internal fun isChatToWidgetActionsHandoff(fromRoute: String?, widgetQuery: String?): Boolean {
    val fromBase = fromRoute?.substringBefore('?')
    val fromChat = fromBase == ROUTE_CHAT || fromBase?.startsWith("$ROUTE_CHAT/") == true
    return fromChat && !widgetQuery.isNullOrBlank()
}

internal fun buildConvertTabRoute(tab: String): String =
    "$ROUTE_CONVERT?tab=$tab"

internal fun buildActionsDraftRoute(draftQuery: String, fromExternalApp: Boolean = false): String =
    "$ROUTE_ACTIONS?openSheet=true&$ARG_DRAFT_QUERY=${encodeRouteQueryValue(draftQuery)}" +
        if (fromExternalApp) "&$ARG_DRAFT_EXTERNAL=true" else ""

internal fun routeDraftForDelivery(draft: String?, consumed: Boolean): String? =
    draft?.takeUnless { consumed || it.isBlank() }

internal fun encodeRouteQueryValue(value: String): String =
    URLEncoder.encode(value, StandardCharsets.UTF_8)
        .replace("+", "%20")

/**
 * Determine whether a drawer shortcut should render as selected given the current
 * navigation destination.
 *
 * When the shortcut's route includes a `tab=` query parameter (sub-feature routes
 * like `convert?tab=currency` or `settings/side_panel?tab=stopwatch`), both the
 * base route and the tab must match. Top-level shortcuts with no tab parameter
 * use base-route matching only.
 */
internal fun isDrawerShortcutSelected(
    currentBaseRoute: String?,
    currentTab: String?,
    itemRoute: String,
): Boolean {
    val itemBase = itemRoute.substringBefore('?')
    val itemTab = itemRoute
        .substringAfter("tab=", "")
        .takeIf { it.isNotBlank() }
    return when {
        itemTab != null -> currentBaseRoute == itemBase && currentTab == itemTab
        else -> currentBaseRoute == itemBase && currentTab == null
    }
}

/** True when a shortcut click should perform navigation instead of being treated as a no-op. */
internal fun shouldNavigateForShortcut(
    currentBaseRoute: String?,
    currentTab: String?,
    targetRoute: String,
): Boolean {
    val targetBase = targetRoute.substringBefore('?')
    val targetQuery = targetRoute.substringAfter("?", missingDelimiterValue = "")
    val targetTab = targetQuery
        .split("&")
        .mapNotNull { pair ->
            val key = pair.substringBefore("=")
            val value = pair.substringAfter("=", missingDelimiterValue = "")
            value.takeIf { key == "tab" && it.isNotBlank() }
        }
        .firstOrNull()

    return when {
        currentBaseRoute != targetBase -> true
        targetQuery.isNotBlank() && targetTab == null -> true
        else -> currentTab != targetTab
    }
}

/**
 * Route for the Nextcloud lists screen, carrying the list whose contextual setup started the visit.
 * Plain `settings/nextcloud` still matches, because both arguments have defaults.
 */
private fun nextcloudListsRoute(listId: Long?, name: String?): String =
    "$ROUTE_NEXTCLOUD_SETTINGS?$ARG_PENDING_LIST_ID=${listId ?: -1L}" +
        "&$ARG_PENDING_LIST_NAME=${Uri.encode(name.orEmpty())}"

private fun nextcloudSharingRoute(collectionId: String): String =
    "$ROUTE_NEXTCLOUD_SETTINGS/sharing/${Uri.encode(collectionId)}"

internal fun shouldRestorePrimaryRouteState(currentRoute: String?, targetRoute: String): Boolean =
    targetRoute != ROUTE_LIST && currentRoute?.contains('?') != true

internal fun NavHostController.navigateToPrimaryRoute(route: String) {
    val currentRoute = currentBackStackEntry?.destination?.route
    val currentBaseRoute = currentRoute?.substringBefore('?')
    if (currentBaseRoute == route) return

    // Chats is the graph's start destination. Restoring a saved tab stack while
    // navigating there can leave the outgoing tab on top instead of selecting Chats.
    val restoreTabState = shouldRestorePrimaryRouteState(currentRoute, route)
    navigate(route) {
        popUpTo(graph.findStartDestination().id) {
            saveState = restoreTabState
        }
        launchSingleTop = true
        restoreState = restoreTabState
    }
}

private fun NavHostController.navigateToToolsDestination(route: String): Boolean {
    val entry = currentBackStackEntry
    val currentRoute = entry?.destination?.route
    val currentBase = currentRoute?.substringBefore('?')
    val currentTab = entry?.arguments?.getString("tab")?.takeIf { it.isNotBlank() }

    if (!shouldNavigateForShortcut(currentBase, currentTab, route)) return false

    navigate(route) {
        launchSingleTop = true
    }
    return true
}

/**
 * Navigate to a drawer/menu destination safely.
 *
 * Unlike bottom-nav routes, drawer destinations:
 * - Should NOT use [restoreState] — no stale transient state to restore.
 * - Should NOT use [saveState] — drawer screens are not tabs.
 * - Always pop to the Chats list to keep the back stack shallow and predictable.
 *
 * Handles query-parameterised routes (e.g. "settings/side_panel?tab=stopwatch")
 * by comparing the full route when parameters are present — allows tab-switching
 * within the same base destination.
 */
private fun NavHostController.navigateToDrawerDestination(route: String): Boolean {
    val entry = currentBackStackEntry
    val currentRoute = entry?.destination?.route
    val currentBase = currentRoute?.substringBefore('?')
    val currentTab = entry?.arguments?.getString("tab")?.takeIf { it.isNotBlank() }

    if (!shouldNavigateForShortcut(currentBase, currentTab, route)) return false

    navigate(route) {
        popUpTo(ROUTE_LIST) {
            saveState = false
        }
        launchSingleTop = true
        restoreState = false
    }
    return true
}

/**
 * Pop the back stack, or navigate to the Chats list if the stack is empty.
 *
 * Prevents the app from exiting unexpectedly when the back stack has been
 * exhausted (e.g. Settings opened from the drawer is the only entry).
 */
private fun NavHostController.popBackOrNavigateHome() {
    if (!popBackStack()) {
        navigate(ROUTE_LIST) {
            popUpTo(graph.findStartDestination().id) {
                inclusive = false
                saveState = false
            }
            launchSingleTop = true
            restoreState = false
        }
    }
}

@Composable
internal fun PrimaryBottomBar(
    currentBaseRoute: String?,
    onNavigateToRoute: (String) -> Unit,
) {
    val navItemColors = NavigationBarItemDefaults.colors(
        selectedTextColor = MaterialTheme.colorScheme.primary,
    )
    NavigationBar {
        NavigationBarItem(
            selected = currentBaseRoute == ROUTE_LIST,
            onClick = { onNavigateToRoute(ROUTE_LIST) },
            icon = { Icon(Icons.Default.ChatBubble, contentDescription = null) },
            label = { Text("Chats") },
            modifier = Modifier.testTag("bottom_nav_chats"),
            colors = navItemColors,
        )
        NavigationBarItem(
            selected = currentBaseRoute == ROUTE_ACTIONS,
            onClick = { onNavigateToRoute(ROUTE_ACTIONS) },
            icon = { Icon(Icons.Default.Bolt, contentDescription = null) },
            label = { Text("Actions") },
            modifier = Modifier.testTag("bottom_nav_actions"),
            colors = navItemColors,
        )
        NavigationBarItem(
            selected = currentBaseRoute == ROUTE_TOOLS,
            onClick = { onNavigateToRoute(ROUTE_TOOLS) },
            icon = { Icon(Icons.Default.Build, contentDescription = null) },
            label = { Text("Tools") },
            modifier = Modifier.testTag("bottom_nav_tools"),
            colors = navItemColors,
        )
    }
}

/**
 * #1952: covers a chat destination with an opaque background while a widget/ADB quick action is queued
 * but not yet navigated to Actions, so the outgoing chat composer cannot show during the handoff.
 */
@Composable
private fun ChatHandoffCover(pending: Boolean, content: @Composable () -> Unit) {
    Box {
        content()
        if (pending) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        }
    }
}

@Composable
fun KernelNavHost(
    /** #2959: a chat question from outside the app; each delivery has its own serial. */
    chatRequest: ExternalChatRequest? = null,
    initialQuickActionQuery: String? = null,
    initialQuickActionIsVoice: Boolean = false,
    initialQuickActionHoldSeq: Int = InferenceGenerationService.NO_HANDOFF,
    /** Monotonic counter incremented by MainActivity on every delivery — ensures the
     *  [LaunchedEffect] re-fires even when the query text is identical to the prior one. */
    quickActionSerial: Int = 0,
    initialSlotReply: String? = null,
    favouriteShortcutRepository: FavouriteShortcutRepository? = null,
    recentShortcutTracker: RecentShortcutTracker? = null,
    initialNavigationRoute: String? = null,
    /** Monotonic counter incremented by MainActivity on every delivery — ensures the
     *  [LaunchedEffect] re-fires even when the route is identical to the prior one. */
    navigationRouteSerial: Int = 0,
    /** #1604: text from an untrusted app; pre-filled for review, never submitted automatically. */
    externalChatDraft: String? = null,
    externalQuickActionDraft: String? = null,
    externalSlotReplyDraft: String? = null,
    externalDraftSerial: Int = 0,
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val currentBaseRoute = currentRoute?.substringBefore('?')
    val currentTab = navBackStackEntry?.arguments?.getString("tab")?.takeIf { it.isNotBlank() }

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()

    // #1952: the quick action is applied by the LaunchedEffect below, one composition after the
    // intent updates state. Until it has navigated, the chat destinations are covered (see ChatHandoffCover).
    var handledQuickActionSerial by remember { mutableIntStateOf(0) }
    val quickActionHandoffPending = !initialQuickActionQuery.isNullOrBlank() &&
        quickActionSerial != handledQuickActionSerial

    // ADB test harness and widget/intent: navigate to chat from any screen when chat_input is delivered.
    // Keyed on the request, not the text, so the same question sent twice opens two chats (#2959).
    LaunchedEffect(chatRequest) {
        val request = chatRequest ?: return@LaunchedEffect
        if (request.query.isNotBlank()) {
            navController.navigate(buildChatRoute(initialQuery = request.query)) {
                popUpTo(ROUTE_LIST)
            }
        }
    }

    // Widget/ADB: navigate to Actions tab with the query baked into the route URL so it
    // lands stably in backStackEntry.arguments (not a mutableStateOf that can null-out
    // before ActionsScreen's LaunchedEffect fires).
    LaunchedEffect(initialQuickActionQuery, initialQuickActionIsVoice, quickActionSerial) {
        if (!initialQuickActionQuery.isNullOrBlank()) {
            val encoded = encodeRouteQueryValue(initialQuickActionQuery)
            navController.navigate(
                "$ROUTE_ACTIONS?$ARG_WIDGET_QUERY=$encoded&$ARG_WIDGET_VOICE=$initialQuickActionIsVoice&$ARG_WIDGET_HOLD_SEQ=$initialQuickActionHoldSeq"
            ) {
                popUpTo(ROUTE_LIST)
            }
        }
        handledQuickActionSerial = quickActionSerial
    }
    // #1604: untrusted external text opens the existing input pre-filled; the user must send it.
    LaunchedEffect(externalChatDraft, externalQuickActionDraft, externalSlotReplyDraft, externalDraftSerial) {
        when {
            !externalChatDraft.isNullOrBlank() ->
                navController.navigate(buildChatRoute(externalDraft = externalChatDraft)) {
                    popUpTo(ROUTE_LIST)
                }
            !externalQuickActionDraft.isNullOrBlank() ->
                navController.navigate(buildActionsDraftRoute(externalQuickActionDraft, fromExternalApp = true)) {
                    popUpTo(ROUTE_LIST)
                }
            // A slot reply draft is shown by the Actions screen if a slot is pending there.
            !externalSlotReplyDraft.isNullOrBlank() && currentBaseRoute != ROUTE_ACTIONS ->
                navController.navigate(ROUTE_ACTIONS) {
                    popUpTo(ROUTE_LIST)
                    launchSingleTop = true
                }
        }
    }
    // Launcher shortcut / Lists widget / stopwatch notification: deep-link to an allowlisted
    // route. Reuses the same external-entry seam as the ADB chat/quick-action hooks — no new
    // routing concept.
    LaunchedEffect(initialNavigationRoute, navigationRouteSerial) {
        val route = initialNavigationRoute
        // External/garbage routes must never reach navController.navigate (which would throw
        // on an unknown route).
        if (route != null && isAllowedExternalNavigationRoute(route)) {
            navController.navigate(route) {
                popUpTo(ROUTE_LIST)
                launchSingleTop = true
            }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        // Only allow swipe-to-open on main bottom-nav screens
        gesturesEnabled = currentBaseRoute in BOTTOM_NAV_ROUTES,
        drawerContent = {
            ModalDrawerSheet {
                DrawerContent(
                    navController = navController,
                    drawerState = drawerState,
                    currentBaseRoute = currentBaseRoute,
                    currentTab = currentTab,
                    favouriteShortcutRepository = favouriteShortcutRepository,
                    recentShortcutTracker = recentShortcutTracker,
                )
            }
        },
    ) {
        Scaffold(
            bottomBar = {
                if (currentBaseRoute in BOTTOM_NAV_ROUTES) {
                    PrimaryBottomBar(
                        currentBaseRoute = currentBaseRoute,
                        onNavigateToRoute = { route ->
                            navController.navigateToPrimaryRoute(route)
                        },
                    )
                }
            },
        ) { innerPadding ->
            NavHost(
                navController = navController,
                startDestination = ROUTE_LIST,
            ) {
                composable(ROUTE_LIST) {
                    Box(modifier = Modifier.padding(innerPadding)) {
                        ConversationListScreen(
                            onIntroduceYourself = {
                                navController.navigate(buildChatRoute(introChat = true))
                            },
                            onOpenSetupWizard = {
                                navController.navigate(ROUTE_SETUP_WIZARD) { launchSingleTop = true }
                            },
                            onOpenConversation = { id ->
                                navController.navigate("$ROUTE_CHAT/$id")
                            },
                            onNewConversation = {
                                navController.navigate(ROUTE_CHAT)
                            },
                            onNavigateToVoiceActions = {
                                navController.navigate(ROUTE_ACTIONS_VOICE) {
                                    popUpTo(ROUTE_LIST) { saveState = true }
                                    launchSingleTop = true
                                }
                            },
                            onNavigateToActions = {
                                navController.navigate(ROUTE_ACTIONS_OPEN) {
                                    popUpTo(ROUTE_LIST) { saveState = true }
                                    launchSingleTop = true
                                }
                            },
                            onOpenExamplePrompt = { prompt ->
                                navController.navigate(buildActionsDraftRoute(prompt)) {
                                    launchSingleTop = true
                                }
                            },
                            onOpenDrawer = {
                                coroutineScope.launch { drawerState.open() }
                            },
                            onNavigateToSettings = {
                                navController.navigate(ROUTE_SETTINGS) { launchSingleTop = true }
                            },
                            onNavigateToGettingStarted = {
                                navController.navigate(ROUTE_GETTING_STARTED) { launchSingleTop = true }
                            },
                        )
                    }
                }

                composable(
                    route = "$ROUTE_ACTIONS?openSheet={openSheet}&$ARG_START_VOICE={$ARG_START_VOICE}&$ARG_WIDGET_QUERY={$ARG_WIDGET_QUERY}&$ARG_WIDGET_VOICE={$ARG_WIDGET_VOICE}&$ARG_WIDGET_HOLD_SEQ={$ARG_WIDGET_HOLD_SEQ}&$ARG_DRAFT_QUERY={$ARG_DRAFT_QUERY}&$ARG_DRAFT_EXTERNAL={$ARG_DRAFT_EXTERNAL}",
                    enterTransition = {
                        val widgetQuery = targetState.arguments?.getString(ARG_WIDGET_QUERY)
                        if (isChatToWidgetActionsHandoff(initialState.destination.route, widgetQuery)) {
                            EnterTransition.None
                        } else {
                            null
                        }
                    },
                    popEnterTransition = { null },
                    arguments = listOf(
                        navArgument("openSheet") {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                        navArgument(ARG_START_VOICE) {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                        navArgument(ARG_WIDGET_QUERY) {
                            type = NavType.StringType
                            defaultValue = ""
                            nullable = false
                        },
                        navArgument(ARG_WIDGET_VOICE) {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                        navArgument(ARG_WIDGET_HOLD_SEQ) {
                            type = NavType.IntType
                            defaultValue = InferenceGenerationService.NO_HANDOFF
                        },
                        navArgument(ARG_DRAFT_QUERY) {
                            type = NavType.StringType
                            defaultValue = ""
                            nullable = false
                        },
                        navArgument(ARG_DRAFT_EXTERNAL) {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                    ),
                ) { backStackEntry ->
                    val openSheet = (backStackEntry.arguments?.getBoolean("openSheet") ?: false) &&
                        (backStackEntry.savedStateHandle.get<Boolean>(STATE_OPEN_SHEET_CONSUMED) != true)
                    val startVoice = (backStackEntry.arguments?.getBoolean(ARG_START_VOICE) ?: false) &&
                        (backStackEntry.savedStateHandle.get<Boolean>(STATE_START_VOICE_CONSUMED) != true)
                    // widgetQuery: baked into the route URL so it's stable in backStackEntry.arguments.
                    // savedStateHandle guards against re-execution if the composable is recomposed.
                    val widgetQuery = backStackEntry.arguments?.getString(ARG_WIDGET_QUERY)
                        ?.takeIf { it.isNotBlank() }
                        ?.takeIf { backStackEntry.savedStateHandle.get<Boolean>(STATE_WIDGET_QUERY_CONSUMED) != true }
                    val widgetVoice = if (widgetQuery != null) {
                        backStackEntry.arguments?.getBoolean(ARG_WIDGET_VOICE) ?: false
                    } else false
                    val widgetHoldSeq = if (widgetQuery != null) {
                        backStackEntry.arguments?.getInt(ARG_WIDGET_HOLD_SEQ) ?: InferenceGenerationService.NO_HANDOFF
                    } else InferenceGenerationService.NO_HANDOFF
                    // draftQuery: baked into the route URL for Tools example prompt prefill.
                    // ActionsScreen tracks last-seen draft to prevent re-fire on recomposition.
                    val draftQuery = routeDraftForDelivery(
                        backStackEntry.arguments?.getString(ARG_DRAFT_QUERY),
                        backStackEntry.savedStateHandle.get<Boolean>(STATE_ROUTE_DRAFT_CONSUMED) == true,
                    )
                    val draftFromExternalApp = backStackEntry.arguments?.getBoolean(ARG_DRAFT_EXTERNAL) ?: false
                    Box(modifier = Modifier.padding(innerPadding)) {
                        ActionsScreen(
                            onOpenVoiceSettings = { navController.navigate(ROUTE_VOICE_TERMS) },
                            autoOpenSheet = openSheet,
                            autoStartVoiceCommand = startVoice,
                            initialQuery = widgetQuery,
                            onOpenSettingsDeepLink = { link ->
                                settingsDeepLinkRoute(link)?.let { route ->
                                    navController.navigate(route) { launchSingleTop = true }
                                }
                            },
                            initialQueryIsVoice = widgetVoice,
                            initialQueryHoldSeq = widgetHoldSeq,
                            adbSlotReply = initialSlotReply,
                            draftQuery = draftQuery,
                            draftFromExternalApp = draftFromExternalApp,
                            externalSlotReplyDraft = externalSlotReplyDraft,
                            externalSlotReplyDraftSerial = externalDraftSerial,
                            onDraftQueryConsumed = {
                                backStackEntry.savedStateHandle[STATE_ROUTE_DRAFT_CONSUMED] = true
                            },
                            onAutoOpenSheetConsumed = {
                                backStackEntry.savedStateHandle[STATE_OPEN_SHEET_CONSUMED] = true
                                backStackEntry.arguments?.putBoolean("openSheet", false)
                            },
                            onAutoStartVoiceConsumed = {
                                backStackEntry.savedStateHandle[STATE_START_VOICE_CONSUMED] = true
                                backStackEntry.arguments?.putBoolean(ARG_START_VOICE, false)
                            },
                            onInitialQueryConsumed = {
                                backStackEntry.savedStateHandle[STATE_WIDGET_QUERY_CONSUMED] = true
                                backStackEntry.arguments?.putString(ARG_WIDGET_QUERY, "")
                            },
                            onNavigateToChat = { handOff ->
                                val conversationId = handOff.conversationId
                                navController.navigate(
                                    if (conversationId != null) {
                                        // #2673: the answer to a held locked action goes to the conversation that asked.
                                        // #3389: a follow-up goes on in the last chat.
                                        buildExistingChatRoute(
                                            conversationId, handOff.query, handOff.speakResponse, handOff.holdSeq, handOff.carryOn,
                                        )
                                    } else {
                                        buildChatRoute(
                                            initialQuery = handOff.query,
                                            minimalContext = true,
                                            speakResponse = handOff.speakResponse,
                                            queryHoldSeq = handOff.holdSeq,
                                        )
                                    },
                                )
                            },
                            onNewConversation = {
                                navController.navigate(ROUTE_CHAT)
                            },
                            onOpenDrawer = {
                                coroutineScope.launch { drawerState.open() }
                            },
                            onNavigateToSettings = {
                                navController.navigate(ROUTE_SETTINGS) { launchSingleTop = true }
                            },
                            onNavigateToAppPermissions = {
                                navController.navigate(ROUTE_APP_PERMISSIONS) { launchSingleTop = true }
                            },
                        )
                    }
                }

                composable(
                    route = "$ROUTE_CHAT?$ARG_INITIAL_QUERY={$ARG_INITIAL_QUERY}&$ARG_MINIMAL_CONTEXT={$ARG_MINIMAL_CONTEXT}&$ARG_SPEAK_RESPONSE={$ARG_SPEAK_RESPONSE}&$ARG_INTRO_CHAT={$ARG_INTRO_CHAT}&$ARG_DRAFT_QUERY={$ARG_DRAFT_QUERY}&$ARG_QUERY_HOLD_SEQ={$ARG_QUERY_HOLD_SEQ}",
                    arguments = listOf(
                        navArgument(ARG_INITIAL_QUERY) {
                            type = NavType.StringType
                            defaultValue = ""
                            nullable = false
                        },
                        navArgument(ARG_MINIMAL_CONTEXT) {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                        navArgument(ARG_SPEAK_RESPONSE) {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                        navArgument(ARG_INTRO_CHAT) {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                        navArgument(ARG_QUERY_HOLD_SEQ) {
                            type = NavType.IntType
                            defaultValue = InferenceGenerationService.NO_HANDOFF
                        },
                        navArgument(ARG_DRAFT_QUERY) {
                            type = NavType.StringType
                            defaultValue = ""
                            nullable = false
                        },
                    ),
                ) { backStackEntry ->
                    val initialQuery = backStackEntry.arguments?.getString(ARG_INITIAL_QUERY)
                        ?.takeIf { it.isNotBlank() }
                    val speakResponse = backStackEntry.arguments?.getBoolean(ARG_SPEAK_RESPONSE) ?: false
                    // #1604: text from another app, pre-filled into the composer; never auto-sent.
                    val externalDraft = routeDraftForDelivery(
                        backStackEntry.arguments?.getString(ARG_DRAFT_QUERY),
                        backStackEntry.savedStateHandle.get<Boolean>(STATE_ROUTE_DRAFT_CONSUMED) == true,
                    )
                    ChatHandoffCover(quickActionHandoffPending) {
                        ChatScreen(
                            conversationId = null,
                            onOpenUserProfile = {
                                // Pops back to an existing profile entry instead of stacking a second one (#2530).
                                navController.navigate(ROUTE_USER_PROFILE) {
                                    popUpTo(ROUTE_USER_PROFILE) { inclusive = false }
                                    launchSingleTop = true
                                }
                            },
                            onOpenVoiceSettings = { navController.navigate(ROUTE_VOICE_TERMS) },
                            initialQuery = initialQuery,
                            speakInitialResponse = speakResponse,
                            initialQueryHoldSeq = backStackEntry.arguments?.getInt(ARG_QUERY_HOLD_SEQ)
                                ?: InferenceGenerationService.NO_HANDOFF,
                            externalDraft = externalDraft,
                            onExternalDraftConsumed = {
                                backStackEntry.savedStateHandle[STATE_ROUTE_DRAFT_CONSUMED] = true
                            },
                            onBack = { navController.popBackOrNavigateHome() },
                            onNewConversation = {
                                navController.navigate(ROUTE_CHAT) {
                                    popUpTo(ROUTE_CHAT) { inclusive = true }
                                }
                            },
                            onNavigateToList = {
                                navController.navigate(ROUTE_LIST) {
                                    popUpTo(ROUTE_LIST) { inclusive = true }
                                }
                            },
                            onNavigateToSettings = {
                                navController.navigate(ROUTE_SETTINGS)
                            },
                            onOpenSettingsDeepLink = { link ->
                                settingsDeepLinkRoute(link)?.let { route ->
                                    navController.navigate(route) { launchSingleTop = true }
                                }
                            },
                            onNavigateToModelManagement = {
                                navController.navigate(ROUTE_MODEL_MANAGEMENT)
                            },
                        )
                    }
                }

                composable(
                    route = EXISTING_CHAT_ROUTE_PATTERN,
                    arguments = listOf(
                        navArgument(ARG_CONVERSATION_ID) { type = NavType.StringType },
                        // #2673: a query sent in this conversation on open (the answer to a held locked action).
                        navArgument(ARG_INITIAL_QUERY) {
                            type = NavType.StringType
                            defaultValue = ""
                            nullable = false
                        },
                        navArgument(ARG_SPEAK_RESPONSE) {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                        navArgument(ARG_QUERY_HOLD_SEQ) {
                            type = NavType.IntType
                            defaultValue = InferenceGenerationService.NO_HANDOFF
                        },
                        navArgument(ARG_CARRY_ON) {
                            type = NavType.BoolType
                            defaultValue = false
                        },
                    ),
                ) { backStackEntry ->
                    val conversationId = backStackEntry.arguments?.getString(ARG_CONVERSATION_ID)
                    ChatHandoffCover(quickActionHandoffPending) {
                        ChatScreen(
                            conversationId = conversationId,
                            initialQuery = backStackEntry.arguments?.getString(ARG_INITIAL_QUERY)?.takeIf { it.isNotBlank() },
                            speakInitialResponse = backStackEntry.arguments?.getBoolean(ARG_SPEAK_RESPONSE) ?: false,
                            initialQueryHoldSeq = backStackEntry.arguments?.getInt(ARG_QUERY_HOLD_SEQ)
                                ?: InferenceGenerationService.NO_HANDOFF,
                            onOpenVoiceSettings = { navController.navigate(ROUTE_VOICE_TERMS) },
                            onBack = { navController.popBackOrNavigateHome() },
                            onNewConversation = {
                                // Drop the old chat's entry so Back never lands on its cleared view (#2548).
                                navController.navigate(ROUTE_CHAT) {
                                    popUpTo(EXISTING_CHAT_ROUTE_PATTERN) { inclusive = true }
                                }
                            },
                            onNavigateToList = { navController.popBackOrNavigateHome() },
                            onNavigateToSettings = {
                                navController.navigate(ROUTE_SETTINGS)
                            },
                            onOpenSettingsDeepLink = { link ->
                                settingsDeepLinkRoute(link)?.let { route ->
                                    navController.navigate(route) { launchSingleTop = true }
                                }
                            },
                            onNavigateToModelManagement = {
                                navController.navigate(ROUTE_MODEL_MANAGEMENT)
                            },
                        )
                    }
                }

                composable(ROUTE_SETUP_WIZARD) {
                    SetupWizardScreen(
                        onExit = { navController.popBackOrNavigateHome() },
                        onDone = { navController.popBackOrNavigateHome() },
                    )
                }

                composable(ROUTE_SETTINGS) {
                    SettingsScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        onNavigateToUserProfile = {
                            navController.navigate(ROUTE_USER_PROFILE)
                        },
                        onNavigateToMemory = {
                            navController.navigate(ROUTE_MEMORY)
                        },
                        onNavigateToVoice = {
                            navController.navigate(ROUTE_VOICE)
                        },
                        onNavigateToModelSettings = {
                            navController.navigate(ROUTE_MODEL_SETTINGS)
                        },
                        onNavigateToModelManagement = { preferred ->
                            val route = "settings/model_management?scrollTo=$preferred"
                            navController.navigate(route)
                        },
                        onNavigateToChatPreferences = {
                            navController.navigate(ROUTE_CHAT_PREFERENCES)
                        },
                        onNavigateToSetupWizard = {
                            navController.navigate(ROUTE_SETUP_WIZARD) { launchSingleTop = true }
                        },
                        onNavigateToAbout = {
                            navController.navigate(ROUTE_ABOUT)
                        },
                        onNavigateToAppPermissions = {
                            navController.navigate(ROUTE_APP_PERMISSIONS)
                        },
                        onNavigateToNextcloud = {
                            // Always carry the route's optional arguments explicitly.
                            navController.navigate(nextcloudListsRoute(null, null))
                        },
                        onNavigateToClockSettings = {
                            navController.navigate(ROUTE_CLOCK_SETTINGS) {
                                launchSingleTop = true
                            }
                        },
                        onNavigateToDateTimeSettings = {
                            navController.navigate(ROUTE_DATE_TIME_SETTINGS) {
                                launchSingleTop = true
                            }
                        },
                    )
                }
                composable(
                    route = ROUTE_NEXTCLOUD_LISTS,
                    arguments = listOf(
                        navArgument(ARG_PENDING_LIST_ID) {
                            type = NavType.LongType
                            defaultValue = -1L
                        },
                        navArgument(ARG_PENDING_LIST_NAME) {
                            type = NavType.StringType
                            defaultValue = ""
                        },
                    ),
                ) { backStackEntry ->
                    val pendingListId = backStackEntry.arguments?.getLong(ARG_PENDING_LIST_ID)
                        ?.takeIf { it > 0L }
                    val pendingListName = backStackEntry.arguments?.getString(ARG_PENDING_LIST_NAME)
                        ?.takeIf { it.isNotBlank() }
                    NextcloudSettingsScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        pendingListId = pendingListId,
                        pendingListName = pendingListName,
                        onSetupCompleted = {
                            // Hand the originating list screen the concise result, then return to it.
                            navController.previousBackStackEntry?.savedStateHandle
                                ?.set(KEY_LISTS_EXTERNAL_MESSAGE, "List synced with Nextcloud")
                            navController.popBackStack()
                        },
                    )
                }

                composable(
                    route = ROUTE_NEXTCLOUD_SHARING,
                    arguments = listOf(navArgument(ARG_NEXTCLOUD_COLLECTION_ID) {
                        type = NavType.StringType
                    }),
                ) { backStackEntry ->
                    val collectionId = backStackEntry.arguments
                        ?.getString(ARG_NEXTCLOUD_COLLECTION_ID)
                        ?.takeIf { it.isNotBlank() }
                        ?: return@composable
                    NextcloudSharingScreen(
                        collectionId = collectionId,
                        onBack = { navController.popBackOrNavigateHome() },
                    )
                }

                composable(ROUTE_USER_PROFILE) {
                    UserProfileScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        onIntroduceAgain = { navController.navigate(buildChatRoute(introChat = true)) },
                    )
                }

                composable(ROUTE_CHAT_PREFERENCES) {
                    ChatPreferencesScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                    )
                }

                composable(ROUTE_MEMORY) {
                    MemoryScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                    )
                }

                composable(ROUTE_MEAL_PLANS) {
                    MealPlansScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        onStartNewMealPlan = {
                            navController.navigate(buildNewMealPlanChatRoute())
                        },
                    )
                }
                composable(ROUTE_NOTES) {
                    NotesScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        onEditNote = { noteId ->
                            navController.navigate("$ROUTE_NOTES/$noteId")
                        },
                        onNavigateToVoiceActions = {
                            navController.navigate(ROUTE_ACTIONS_VOICE) {
                                popUpTo(ROUTE_LIST) { saveState = true }
                                launchSingleTop = true
                            }
                        },
                    )
                }
                composable(
                    ROUTE_NOTE_DETAIL,
                    arguments = listOf(navArgument(ARG_NOTE_ID) { type = NavType.LongType }),
                ) { backStackEntry ->
                    val noteId = backStackEntry.arguments?.getLong(ARG_NOTE_ID) ?: return@composable
                    NoteDetailScreen(
                        noteId = noteId,
                        onBack = { navController.popBackOrNavigateHome() },
                    )
                }

                composable(
                    route = IMPORTANT_DATES_ROUTE_PATTERN,
                    arguments = IMPORTANT_DATES_NAV_ARGS,
                ) { backStackEntry ->
                    ImportantDatesScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        onNavigateToVoiceActions = {
                            navController.navigate(ROUTE_ACTIONS_VOICE) {
                                popUpTo(ROUTE_LIST) { saveState = true }
                                launchSingleTop = true
                            }
                        },
                        deepLink = importantDatesDeepLinkFrom(backStackEntry.arguments),
                    )
                }

                composable(
                    "$ROUTE_VOICE?scrollTo={$ARG_SCROLL_TO}",
                    arguments = listOf(navArgument(ARG_SCROLL_TO) {
                        type = NavType.BoolType
                        defaultValue = false
                    }),
                ) { backStackEntry ->
                    VoiceScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        scrollToTerms = backStackEntry.arguments?.getBoolean(ARG_SCROLL_TO) ?: false,
                    )
                }

                composable(ROUTE_MODEL_SETTINGS) {
                    ModelSettingsScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                    )
                }

                composable(
                    ROUTE_MODEL_MANAGEMENT,
                    arguments = listOf(navArgument(ARG_SCROLL_TO) {
                        type = NavType.BoolType
                        defaultValue = false
                    }),
                ) { backStackEntry ->
                    val scrollTo = backStackEntry.arguments?.getBoolean(ARG_SCROLL_TO) ?: false
                    ModelManagementScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        onOpenVoiceSettings = { navController.navigate(ROUTE_VOICE) },
                        scrollToConversationModel = scrollTo,
                    )
                }

                composable(ROUTE_ABOUT) {
                    AboutScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        onNavigateToSetupWizard = {
                            navController.navigate(ROUTE_SETUP_WIZARD) { launchSingleTop = true }
                        },
                        onNavigateToLegalPrivacy = {
                            navController.navigate(ROUTE_LEGAL_PRIVACY)
                        },
                        onNavigateToGettingStarted = {
                            navController.navigate(ROUTE_GETTING_STARTED) { launchSingleTop = true }
                        },
                        versionName = com.kernel.ai.BuildConfig.VERSION_NAME,
                        versionCode = com.kernel.ai.BuildConfig.VERSION_CODE,
                        buildType = com.kernel.ai.BuildConfig.BUILD_TYPE,
                        gitSha = com.kernel.ai.BuildConfig.GIT_SHA,
                        buildTimestamp = com.kernel.ai.BuildConfig.BUILD_TIMESTAMP,
                    )
                }

                composable(ROUTE_GETTING_STARTED) {
                    GettingStartedScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        onStartChatting = {
                            navController.navigate(ROUTE_CHAT) {
                                popUpTo(ROUTE_GETTING_STARTED) { inclusive = true }
                                launchSingleTop = true
                            }
                        },
                        onExamplePrompt = { prompt ->
                            navController.navigate(buildActionsDraftRoute(prompt)) { launchSingleTop = true }
                        },
                    )
                }

                composable(ROUTE_LEGAL_PRIVACY) {
                    LegalPrivacyScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        onOpenSourceLicenses = { navController.navigate(ROUTE_OPEN_SOURCE_LICENSES) },
                        onOpenModelsVoicesWakeWord = { navController.navigate(ROUTE_MODELS_VOICES_WAKE_WORD) },
                        onOpenDataPrivacySummary = { navController.navigate(ROUTE_DATA_PRIVACY_SUMMARY) },
                    )
                }

                composable(ROUTE_OPEN_SOURCE_LICENSES) {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    OpenSourceLicensesScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        loadAboutLibrariesJson = {
                            context.resources.openRawResource(com.kernel.ai.R.raw.aboutlibraries)
                                .bufferedReader().use { it.readText() }
                        },
                    )
                }

                composable(ROUTE_MODELS_VOICES_WAKE_WORD) {
                    ModelsVoicesWakeWordScreen(onBack = { navController.popBackOrNavigateHome() })
                }

                composable(ROUTE_DATA_PRIVACY_SUMMARY) {
                    DataPrivacySummaryScreen(onBack = { navController.popBackOrNavigateHome() })
                }

                composable(ROUTE_APP_PERMISSIONS) {
                    AppPermissionsScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                    )
                }

                composable(
                    route = CONTACT_ALIAS_ROUTE_PATTERN,
                    arguments = CONTACT_ALIAS_NAV_ARGS,
                ) { backStackEntry ->
                    // Copied once into the screen's saveable state (ContactAliasPrefillSaver), so it is used once.
                    ContactAliasesScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        prefill = contactAliasPrefillFrom(backStackEntry.arguments),
                    )
                }

                composable(ROUTE_SCHEDULED_ALARMS) {
                    // Redirected to the unified Clock screen (#574 / #742)
                    SidePanelScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        onNavigateToVoiceActions = {
                            navController.navigate(ROUTE_ACTIONS_VOICE) {
                                popUpTo(ROUTE_LIST) { saveState = true }
                                launchSingleTop = true
                            }
                        },
                    )
                }

                composable(
                    route = "$ROUTE_SIDE_PANEL?tab={tab}",
                    arguments = listOf(
                        navArgument("tab") { type = NavType.StringType; defaultValue = "" },
                    ),
                ) { backStackEntry ->
                    val tabParam = backStackEntry.arguments?.getString("tab") ?: ""
                    val initialTab = tabParam.ifBlank { null }
                    SidePanelScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        onNavigateToClockSettings = {
                            navController.navigate(ROUTE_CLOCK_SETTINGS) {
                                launchSingleTop = true
                            }
                        },
                        onNavigateToVoiceActions = {
                            navController.navigate(ROUTE_ACTIONS_VOICE) {
                                popUpTo(ROUTE_LIST) { saveState = true }
                                launchSingleTop = true
                            }
                        },
                        initialTab = initialTab,
                    )
                }

                composable(ROUTE_CLOCK_SETTINGS) {
                    ClockSettingsScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                    )
                }

                composable(ROUTE_DATE_TIME_SETTINGS) {
                    DateTimeSettingsScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                    )
                }

                composable(ROUTE_LISTS) { backStackEntry ->
                    val externalMessage by backStackEntry.savedStateHandle
                        .getStateFlow<String?>(KEY_LISTS_EXTERNAL_MESSAGE, null)
                        .collectAsState()
                    ListsScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        onOpenList = { listId ->
                            navController.navigate("lists/$listId")
                        },
                        onNavigateToVoiceActions = {
                            navController.navigate(ROUTE_ACTIONS_VOICE) {
                                popUpTo(ROUTE_LIST) { saveState = true }
                                launchSingleTop = true
                            }
                        },
                        onNavigateToNextcloud = {
                            navController.navigate(nextcloudListsRoute(null, null)) {
                                launchSingleTop = true
                            }
                        },
                        onNavigateToNextcloudList = { listId, name ->
                            navController.navigate(nextcloudListsRoute(listId, name))
                        },
                        onNavigateToNextcloudSharing = { collectionId ->
                            navController.navigate(nextcloudSharingRoute(collectionId))
                        },
                        externalMessage = externalMessage,
                        onExternalMessageShown = {
                            backStackEntry.savedStateHandle.remove<String>(KEY_LISTS_EXTERNAL_MESSAGE)
                        },
                    )
                }

                composable(
                    route = ROUTE_LIST_ITEMS,
                    arguments = listOf(navArgument(ARG_LIST_ID) { type = NavType.LongType }),
                ) { backStackEntry ->
                    val listId = backStackEntry.arguments?.getLong(ARG_LIST_ID)
                        ?: return@composable
                    val externalMessage by backStackEntry.savedStateHandle
                        .getStateFlow<String?>(KEY_LISTS_EXTERNAL_MESSAGE, null)
                        .collectAsState()
                    Box(
                        modifier = Modifier
                            .padding(innerPadding)
                            .consumeWindowInsets(innerPadding),
                    ) {
                        ListItemsScreen(
                            listId = listId,
                            onBack = { navController.popBackOrNavigateHome() },
                            onNavigateToVoiceActions = {
                                navController.navigate(ROUTE_ACTIONS_VOICE) {
                                    popUpTo(ROUTE_LIST) { saveState = true }
                                    launchSingleTop = true
                                }
                            },
                            onNavigateToNextcloudList = { pendingId, name ->
                                navController.navigate(nextcloudListsRoute(pendingId, name))
                            },
                            onNavigateToNextcloudSharing = { collectionId ->
                                navController.navigate(nextcloudSharingRoute(collectionId))
                            },
                            externalMessage = externalMessage,
                            onExternalMessageShown = {
                                backStackEntry.savedStateHandle.remove<String>(KEY_LISTS_EXTERNAL_MESSAGE)
                            },
                        )
                    }
                }

                composable(
                    route = "$ROUTE_CONVERT?tab={tab}",
                    arguments = listOf(
                        navArgument("tab") { type = NavType.StringType; defaultValue = "" },
                    ),
                ) { backStackEntry ->
                    val tabParam = backStackEntry.arguments?.getString("tab") ?: ""
                    val initialTab = mapQueryParamToConvertTab(tabParam)
                    ConvertScreen(
                        onBack = { navController.popBackOrNavigateHome() },
                        onNavigateToVoiceActions = {
                            navController.navigate(ROUTE_ACTIONS_VOICE) {
                                popUpTo(ROUTE_LIST) { saveState = true }
                                launchSingleTop = true
                            }
                        },
                        initialTab = initialTab,
                    )
                }
                composable(ROUTE_TOOLS) {
                    val scope = rememberCoroutineScope()
                    val favEntities by favouriteShortcutRepository?.observeAll()
                        ?.collectAsState(initial = emptyList()) ?: remember { mutableStateOf(emptyList()) }
                    val toolsFavouriteIds = favEntities.map { it.id }.toSet()
                    Box(modifier = Modifier.padding(innerPadding)) {
                        ToolsHubScreen(
                            onOpenDrawer = {
                                coroutineScope.launch { drawerState.open() }
                            },
                            onNavigateToRoute = { route ->
                                val didNavigate = navController.navigateToToolsDestination(route)
                                val shortcut = ShortcutRegistry.byRoute(route)
                                    ?.takeIf { didNavigate }
                                    ?.takeIf { shouldRecordRecentShortcut(it, toolsFavouriteIds) }
                                if (shortcut != null) {
                                    scope.launch {
                                        recentShortcutTracker?.record(shortcut.id)
                                    }
                                }
                            },
                            onNavigateToSettings = {
                                navController.navigate(ROUTE_SETTINGS) { launchSingleTop = true }
                            },
                            onOpenPrompt = { prompt ->
                                navController.navigate(buildActionsDraftRoute(prompt)) {
                                    launchSingleTop = true
                                }
                            },
                            favouriteIds = toolsFavouriteIds,
                            onToggleFavourite = { shortcutId ->
                                scope.launch {
                                    favouriteShortcutRepository?.toggle(shortcutId)
                                }
                            },
                        )
                    }
                }

                composable(ROUTE_TOOLS_LEARN) {
                    Box(modifier = Modifier.padding(innerPadding)) {
                        ToolsLearnScreen(
                            onBack = { navController.popBackOrNavigateHome() },
                            onOpenPrompt = { prompt ->
                                navController.navigate(buildActionsDraftRoute(prompt)) {
                                    launchSingleTop = true
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Dynamic drawer content that shows favourites, recents, defaults, and settings.
 *
 * Uses [buildDrawerSections] to produce a sectioned layout with labelled headers
 * for Favourites, Recently Used, More Shortcuts, and Settings.
 */
@Composable
internal fun DrawerContent(
    navController: NavHostController,
    drawerState: androidx.compose.material3.DrawerState,
    currentBaseRoute: String?,
    currentTab: String?,
    favouriteShortcutRepository: FavouriteShortcutRepository?,
    recentShortcutTracker: RecentShortcutTracker?,
) {
    val scope = rememberCoroutineScope()

    // Collect favourites and recents if the repositories are provided
    val favouriteIds by when (favouriteShortcutRepository) {
        null -> remember { mutableStateOf(emptyList<FavouriteShortcutEntity>()) }
        else -> favouriteShortcutRepository.observeAll().collectAsState(initial = emptyList())
    }
    val recentIds by when (recentShortcutTracker) {
        null -> remember { mutableStateOf(emptyList<RecentShortcutEntity>()) }
        else -> recentShortcutTracker.observeAll().collectAsState(initial = emptyList())
    }

    val drawerFavouriteIds = favouriteIds.map { it.id }.toSet()

    // Compute the sectioned display model
    val sections by remember(drawerFavouriteIds, recentIds) {
        derivedStateOf {
            buildDrawerSections(
                favouriteIds = drawerFavouriteIds.toList(),
                recentIds = recentIds.map { it.id },
            )
        }
    }

    Column(
        modifier = Modifier
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(bottom = 16.dp)
            .testTag("drawer_content_scroll"),
    ) {
        // Header
        Text(
            text = "Jandal",
            style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 28.dp, vertical = 16.dp),
        )
        HorizontalDivider()
        Spacer(modifier = Modifier.padding(4.dp))

        sections.forEach { section ->
            // Skip empty sections without helper content (e.g. empty Recently Used)
            if (section.items.isEmpty() && section.emptyMessage == null) return@forEach
            // Section header (null for Settings section)
            if (section.header != null) {
                Text(
                    text = section.header,
                    style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(horizontal = 28.dp, vertical = 8.dp)
                        .testTag("drawer_section_${section.header.lowercase().replace(' ', '_')}"),
                )
            }

            if (section.items.isEmpty() && section.emptyMessage != null) {
                // Empty state helper row
                Text(
                    text = section.emptyMessage,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(horizontal = 28.dp, vertical = 8.dp)
                        .testTag("drawer_favourites_empty"),
                )
            }

            if (section.header == null && section.items.any { it.isSettings }) {
                // Divider before Settings
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            }

            section.items.forEach { item ->
                NavigationDrawerItem(
                    label = { Text(item.label) },
                    icon = { Icon(item.icon, contentDescription = null) },
                    selected = isDrawerShortcutSelected(currentBaseRoute, currentTab, item.route),
                    onClick = {
                        scope.launch {
                            drawerState.close()
                            // Record recent (defence-in-depth: honour canRecordRecent)
                            val didNavigate = navController.navigateToDrawerDestination(item.route)
                            val shouldRecordRecent = didNavigate &&
                                recentShortcutTracker != null &&
                                shouldRecordRecentShortcut(item, drawerFavouriteIds)
                            if (shouldRecordRecent) {
                                recentShortcutTracker.record(item.id)
                            }
                        }
                    },
                    modifier = Modifier
                        .padding(NavigationDrawerItemDefaults.ItemPadding)
                        .testTag("drawer_item_${item.id}"),
                )
            }
        }
    }
}

/** True when opening [shortcut] should mutate Recently Used storage. */
internal fun shouldRecordRecentShortcut(
    shortcut: ShortcutDef,
    favouriteIds: Set<String>,
): Boolean = shortcut.canRecordRecent && !shortcut.isSettings && shortcut.id !in favouriteIds

/**
 * Build the ordered list of drawer shortcut items.
 *
 * Order: favourites → recents (no duplicates with favourites) → defaults (fill remaining) → settings (pinned).
 */
internal fun buildDrawerItems(
    favouriteIds: List<String>,
    recentIds: List<String>,
): List<ShortcutDef> {
    val result = mutableListOf<ShortcutDef>()
    val addedIds = mutableSetOf<String>()

    // 1. Favourite shortcuts (in order)
    for (id in favouriteIds) {
        val def = ShortcutRegistry.byId(id)
        if (def != null && def.isSettings.not()) {
            result.add(def)
            addedIds.add(id)
        }
    }

    // 2. Recently used shortcuts (deduped against favourites)
    for (id in recentIds) {
        if (id in addedIds || id == ShortcutRegistry.settings.id) continue
        val def = ShortcutRegistry.byId(id)
        if (def != null) {
            result.add(def)
            addedIds.add(id)
        }
    }

    // 3. Default shortcuts (fill gaps, deduped against already-added)
    for (def in ShortcutRegistry.drawerDefaults) {
        if (def.id in addedIds) continue
        result.add(def)
        addedIds.add(def.id)
    }

    // 4. Settings pinned at the bottom with a divider
    result.add(ShortcutRegistry.settings)

    return result
}

/**
 * A section in the quick-access drawer.
 *
 * @param header Label shown as section header, or null for unlabeled sections (e.g. Settings).
 * @param items Shortcuts in this section.
 * @param emptyMessage Shown when [items] is empty and this is the Favourites section.
 */
internal data class DrawerSection(
    val header: String?,
    val items: List<ShortcutDef>,
    val emptyMessage: String? = null,
)

/**
 * Build the sectioned drawer shortcut model.
 *
 * Sections:
 * 1. Favourites — only favourite shortcuts
 * 2. Recently Used — non-favourite recents
 * 3. More Shortcuts — defaults not already shown in favourites or recents
 * 4. Settings — always pinned last with a divider
 *
 * Each section header has a stable [testTag] for UI test assertions.
 */
internal fun buildDrawerSections(
    favouriteIds: List<String>,
    recentIds: List<String>,
): List<DrawerSection> {
    val favouriteSet = favouriteIds.toSet()

    // 1. Favourites
    val favouriteDefs = favouriteIds.mapNotNull { ShortcutRegistry.byId(it) }
        .filter { !it.isSettings }

    // 2. Recents (non-favourite)
    val recentDefs = recentIds
        .filter { it !in favouriteSet }
        .mapNotNull { ShortcutRegistry.byId(it) }
        .filter { !it.isSettings }

    // 3. More Shortcuts — from defaults, deduped against visible favourites + recents
    val alreadyShown = (favouriteDefs + recentDefs).map { it.id }.toSet()
    val moreDefs = ShortcutRegistry.drawerDefaults
        .filter { it.id !in alreadyShown }

    val sections = mutableListOf<DrawerSection>()

    sections.add(
        DrawerSection(
            header = "Favourites",
            items = favouriteDefs,
            emptyMessage = if (favouriteDefs.isEmpty()) "Star tools from Tools to add them here." else null,
        )
    )

    sections.add(
        DrawerSection(
            header = "Recently Used",
            items = recentDefs,
        )
    )

    sections.add(
        DrawerSection(
            header = "More Shortcuts",
            items = moreDefs,
        )
    )

    // 4. Settings (pinned last)
    sections.add(
        DrawerSection(
            header = null,
            items = listOf(ShortcutRegistry.settings),
        )
    )

    return sections
}
