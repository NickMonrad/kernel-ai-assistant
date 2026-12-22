package com.kernel.ai.feature.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kernel.ai.core.datetime.DateTimeDisplaySettings
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.memory.entity.ConversationEntity
import com.kernel.ai.core.ui.rememberDownloadNotificationGate
import java.time.Instant
import java.time.ZoneId
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ConversationListScreen(
    onOpenConversation: (String) -> Unit,
    onNewConversation: () -> Unit,
    onOpenSetupWizard: () -> Unit = {},
    onNavigateToActions: () -> Unit = {},
    onNavigateToVoiceActions: () -> Unit = {},
    onOpenDrawer: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onOpenExamplePrompt: (String) -> Unit = {},
    onNavigateToGettingStarted: () -> Unit = {},
    /** Opens a new chat in intro mode from the welcome card (#2530). */
    onIntroduceYourself: () -> Unit = onNewConversation,
    viewModel: ConversationListViewModel = hiltViewModel(),
) {
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val pinnedConversations by viewModel.pinnedConversations.collectAsStateWithLifecycle()
    val unpinnedConversations by viewModel.unpinnedConversations.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val isInSelectionMode by viewModel.isInSelectionMode.collectAsStateWithLifecycle()
    val selectedConversationIds by viewModel.selectedConversationIds.collectAsStateWithLifecycle()
    val showBulkDeleteConfirmation by viewModel.showBulkDeleteConfirmation.collectAsStateWithLifecycle()
    val showArchived by viewModel.showArchived.collectAsStateWithLifecycle()
    val chatsWelcomeDismissed by viewModel.chatsWelcomeDismissed.collectAsStateWithLifecycle()
    val tabHintsDismissed by viewModel.tabHintsDismissed.collectAsStateWithLifecycle()
    val assistantReadiness by viewModel.assistantReadiness.collectAsStateWithLifecycle()
    val aboutYouViewModel: AboutYouViewModel = hiltViewModel()
    val aboutYouPrompt by aboutYouViewModel.prompt.collectAsStateWithLifecycle()
    val downloadStates by viewModel.downloadStates.collectAsStateWithLifecycle()
    val waitingForWifi by viewModel.waitingForWifi.collectAsStateWithLifecycle()
    val setupWizardPending by viewModel.setupWizardPending.collectAsStateWithLifecycle()
    val termsPromptPending by viewModel.termsPromptPending.collectAsStateWithLifecycle()
    // Set once the wizard has been opened this session (#1855). Pending while it is set means it was left unfinished.
    var setupWizardOpened by rememberSaveable { mutableStateOf(false) }
    val welcomeState = chatsEmptyState(
        chatsWelcomeDismissed,
        assistantReadiness,
        downloadStates,
        waitingForWifi,
        setupWizardPending,
        setupWizardExited = setupWizardOpened,
    )
    val startAssistantDownload = rememberDownloadNotificationGate { id ->
        id?.let { viewModel.downloadAssistantModel(KernelModel.valueOf(it)) }
    }
    // Show the setup wizard once per app session on first run (#1855). Skipping or finishing it clears pending.
    LaunchedEffect(setupWizardPending) {
        if (setupWizardPending == true && !setupWizardOpened) {
            setupWizardOpened = true
            onOpenSetupWizard()
        }
    }

    var pendingDelete by remember { mutableStateOf<ConversationEntity?>(null) }
    var pendingArchive by remember { mutableStateOf<ConversationEntity?>(null) }
    var pendingRenameId by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingRename = pendingRenameId?.let { id -> conversations.find { it.id == id } }
    var contextMenuTarget by remember { mutableStateOf<ConversationEntity?>(null) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    val conversationCount by viewModel.conversationCount.collectAsStateWithLifecycle()
    val debugShowWelcome by ChatsDebugOverrides.showWelcome.collectAsStateWithLifecycle()
    val debugSimulateDownload by ChatsDebugOverrides.simulateDownload.collectAsStateWithLifecycle()

    // ── Drag-and-drop local state (optimistic UI) ──────────────────────────
    var localPinned by remember { mutableStateOf(pinnedConversations) }
    var localUnpinned by remember { mutableStateOf(unpinnedConversations) }
    var dragInProgress by remember { mutableStateOf(false) }
    LaunchedEffect(pinnedConversations) { if (!dragInProgress) localPinned = pinnedConversations }
    LaunchedEffect(unpinnedConversations) { if (!dragInProgress) localUnpinned = unpinnedConversations }

    val lazyListState = rememberLazyListState()

    // #2886: the lazy list keeps its scroll anchor across navigation, so a conversation inserted above the first
    // visible row lands out of view. When a conversation is added to the active list, show the top of the list.
    // Leaving search or the archived view changes the visible set and can scroll to the top on return; accepted.
    // Relies on the flows staying subscribed for WhileSubscribed(5_000) across short visits (see ConversationListViewModel).
    val activeConversationIds: Set<String>? = remember(pinnedConversations, unpinnedConversations, showArchived, searchQuery) {
        if (showArchived || searchQuery.isNotBlank()) null
        else (pinnedConversations + unpinnedConversations).mapTo(mutableSetOf()) { it.id }
    }
    var knownActiveIds by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(activeConversationIds) {
        val current = activeConversationIds ?: return@LaunchedEffect
        val added = newConversationIds(knownActiveIds, current)
        knownActiveIds = current
        if (added.isNotEmpty() && !dragInProgress) lazyListState.animateScrollToItem(0)
    }
    // #2891: a continued older chat sorts to the top. Only a list the user had at the very top is moved there.
    ScrollToTopWhenFirstRowMoves(
        rowIds = if (activeConversationIds == null) null else (pinnedConversations + unpinnedConversations).map { it.id },
        lazyListState = lazyListState,
        dragInProgress = dragInProgress,
    )
    val reorderState = rememberReorderableLazyListState(lazyListState) { from, to ->
        val fromKey = from.key as? String ?: return@rememberReorderableLazyListState
        val toKey = to.key as? String ?: return@rememberReorderableLazyListState
        val fromInPinned = localPinned.any { it.id == fromKey }
        val toInPinned = localPinned.any { it.id == toKey }
        if (fromInPinned != toInPinned) return@rememberReorderableLazyListState
        if (fromInPinned) {
            val fi = localPinned.indexOfFirst { it.id == fromKey }
            val ti = localPinned.indexOfFirst { it.id == toKey }
            localPinned = localPinned.toMutableList().apply { add(ti, removeAt(fi)) }
        } else {
            val fi = localUnpinned.indexOfFirst { it.id == fromKey }
            val ti = localUnpinned.indexOfFirst { it.id == toKey }
            localUnpinned = localUnpinned.toMutableList().apply { add(ti, removeAt(fi)) }
        }
    }

    // Exit selection mode on system back instead of popping the screen
    BackHandler(enabled = isInSelectionMode) {
        viewModel.clearSelection()
    }

    Scaffold(
        topBar = {
            if (isInSelectionMode) {
                // ── Contextual multi-select TopAppBar ──────────────────────
                TopAppBar(
                    title = { Text("${selectedConversationIds.size} selected") },
                    navigationIcon = {
                        IconButton(onClick = viewModel::clearSelection) {
                            Icon(Icons.Default.Close, contentDescription = "Exit selection")
                        }
                    },
                    actions = {
                        TextButton(onClick = { viewModel.selectAll(conversations.map { it.id }) }) {
                            Text("Select All")
                        }
                        if (showArchived) {
                            IconButton(onClick = viewModel::restoreSelected) {
                                Icon(Icons.Default.Unarchive, contentDescription = "Restore selected")
                            }
                        } else {
                            IconButton(onClick = viewModel::archiveSelected) {
                                Icon(Icons.Default.Archive, contentDescription = "Archive selected")
                            }
                        }
                        IconButton(onClick = viewModel::requestBulkDelete) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Delete selected",
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    },
                )
            } else {
                // ── Normal TopAppBar ────────────────────────────────────────
                TopAppBar(
                    title = {
                        if (showArchived) Text("Archived") else Text("Jandal")
                    },
                    navigationIcon = {
                        IconButton(onClick = onOpenDrawer) {
                            Icon(Icons.Default.Menu, contentDescription = "Menu")
                        }
                    },
                    actions = {
                        Box {
                            IconButton(onClick = { showOverflowMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More options")
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Getting started") },
                                    leadingIcon = { Icon(Icons.Default.Info, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        onNavigateToGettingStarted()
                                    },
                                )
                                if (BuildConfig.DEBUG) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(if (debugShowWelcome) "Debug: hide forced welcome" else "Debug: show first-run welcome")
                                        },
                                        onClick = {
                                            showOverflowMenu = false
                                            ChatsDebugOverrides.toggleWelcome()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(if (debugSimulateDownload) "Debug: stop simulated download" else "Debug: simulate download")
                                        },
                                        onClick = {
                                            showOverflowMenu = false
                                            ChatsDebugOverrides.toggleDownload()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            if (showArchived) "Show active conversations"
                                            else "Show archived conversations",
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            if (showArchived) Icons.Default.Unarchive else Icons.Default.Archive,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        viewModel.toggleShowArchived()
                                    },
                                )
                            }
                        }
                        IconButton(onClick = onNavigateToSettings, modifier = Modifier.testTag("top_bar_settings_button")) {
                            Icon(Icons.Default.Settings, contentDescription = "Settings")
                        }
                    },
                )
            }
        },
        floatingActionButton = {
            if (showChatsFab(welcomeState, isInSelectionMode, showArchived)) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (welcomeState == ChatsEmptyState.Plain) {
                        SmallFloatingActionButton(
                            onClick = onNavigateToVoiceActions,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Icon(Icons.Default.Mic, contentDescription = "Voice action")
                        }
                        SmallFloatingActionButton(
                            onClick = onNavigateToActions,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Icon(Icons.Default.Bolt, contentDescription = "Quick action")
                        }
                    }
                    FloatingActionButton(
                        onClick = onNewConversation,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "New conversation")
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding()),
        ) {
            // Search bar — hidden in selection mode
            if (!isInSelectionMode) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { viewModel.onSearchQueryChanged(it) },
                    placeholder = { Text(if (showArchived) "Search archived" else "Search conversations") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotBlank()) {
                            IconButton(onClick = { viewModel.clearSearch() }) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            chatsDownloadBanner(assistantReadiness, welcomeState, isInSelectionMode, showArchived, waitingForWifi)?.let { banner ->
                ChatsDownloadBanner(
                    banner = banner,
                    onClick = onNavigateToGettingStarted,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (termsPromptPending == true) {
                TermsPromptBanner(
                    onAccept = viewModel::onTermsPromptAccepted,
                    onDismiss = viewModel::onTermsPromptDismissed,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (showTryAskingChips(conversationCount, welcomeState, showArchived, isInSelectionMode, searchQuery)) {
                TryAskingChips(
                    prompts = welcomeExamplePromptsFor(welcomeDownloadFor(assistantReadiness, downloadStates)),
                    onPrompt = onOpenExamplePrompt,
                )
            }

            if (conversations.isEmpty() || welcomeState is ChatsEmptyState.Welcome) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (searchQuery.isNotBlank()) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("🔍", style = MaterialTheme.typography.displayMedium)
                            Text(
                                text = "No conversations match \"$searchQuery\"",
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    } else if (showArchived) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("📦", style = MaterialTheme.typography.displayMedium)
                            Text(
                                text = "No archived conversations",
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    } else if (welcomeState is ChatsEmptyState.Welcome) {
                        ChatsWelcome(
                            download = welcomeState.download,
                            showTabHints = tabHintsDismissed == false,
                            onStartChatting = onNewConversation,
                            onExamplePrompt = onOpenExamplePrompt,
                            onDownloadModel = { model -> startAssistantDownload(model.name) },
                            onUseMobileData = viewModel::useMobileData,
                            onDismissTabHints = viewModel::dismissTabHints,
                            onHideWelcome = viewModel::hideWelcome,
                            aboutYou = aboutYouPrompt,
                            onIntroduceYourself = onIntroduceYourself,
                            onDismissAboutYou = aboutYouViewModel::dismiss,
                            modifier = Modifier.padding(bottom = innerPadding.calculateBottomPadding()),
                        )
                    } else if (welcomeState == ChatsEmptyState.SetupWizardResume) {
                        SetupWizardResumeCard(onFinishSetup = onOpenSetupWizard)
                    } else if (welcomeState == ChatsEmptyState.Plain) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("🧵", style = MaterialTheme.typography.displayMedium)
                            Text(
                                text = "No conversations yet",
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            Text(
                                text = "Tap + to start chatting",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = lazyListState,
                    contentPadding = PaddingValues(bottom = innerPadding.calculateBottomPadding()),
                ) {
                    // ── Pinned section (active view only) ───────────────────
                    if (!showArchived && localPinned.isNotEmpty()) {
                        stickyHeader(key = "header_pinned") {
                            ConversationSectionHeader(label = "Pinned")
                        }
                        items(localPinned, key = { it.id }) { conversation ->
                            ReorderableItem(reorderState, key = conversation.id) { isDragging ->
                                val elevation by animateDpAsState(
                                    if (isDragging) 6.dp else 0.dp,
                                    label = "drag_elevation_pinned",
                                )
                                Surface(shadowElevation = elevation) {
                                    SwipeableConversationRow(
                                        conversation = conversation,
                                        isInSelectionMode = isInSelectionMode,
                                        isSelected = conversation.id in selectedConversationIds,
                                        showArchived = false,
                                        dragHandleModifier = if (!isInSelectionMode) {
                                            Modifier.draggableHandle(
                                                onDragStarted = { dragInProgress = true },
                                                onDragStopped = {
                                                    dragInProgress = false
                                                    viewModel.onConversationsReordered(
                                                        localPinned.map { it.id },
                                                        localUnpinned.map { it.id },
                                                    )
                                                },
                                            )
                                        } else Modifier,
                                        onOpen = {
                                            if (isInSelectionMode) viewModel.toggleSelection(conversation.id)
                                            else onOpenConversation(conversation.id)
                                        },
                                        onLongClick = {
                                            if (!isInSelectionMode) viewModel.enterSelectionMode(conversation.id)
                                        },
                                        onToggleSelect = { viewModel.toggleSelection(conversation.id) },
                                        onArchiveRequest = { pendingArchive = conversation },
                                        onRestore = { viewModel.restoreConversation(conversation.id) },
                                        onDeleteRequest = { pendingDelete = conversation },
                                        onTogglePin = { viewModel.togglePin(conversation.id) },
                                        onMoreClick = { contextMenuTarget = conversation },
                                        menuExpanded = !isInSelectionMode && contextMenuTarget?.id == conversation.id,
                                        onMenuDismiss = { contextMenuTarget = null },
                                        menuContent = {
                                            ConversationContextMenuItems(
                                                showArchived = false,
                                                onRename = {
                                                    pendingRenameId = conversation.id
                                                    contextMenuTarget = null
                                                },
                                                onArchiveRequest = {
                                                    pendingArchive = conversation
                                                    contextMenuTarget = null
                                                },
                                                onRestore = {},
                                                onDelete = {
                                                    pendingDelete = conversation
                                                    contextMenuTarget = null
                                                },
                                                onTogglePin = {
                                                    viewModel.togglePin(conversation.id)
                                                    contextMenuTarget = null
                                                },
                                                isPinned = conversation.pinned,
                                            )
                                        },
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }

                    // ── Unpinned section (active view only) ─────────────────
                    if (!showArchived) {
                        if (localPinned.isNotEmpty() && localUnpinned.isNotEmpty()) {
                            stickyHeader(key = "header_other") {
                                ConversationSectionHeader(label = "Other")
                            }
                        }
                        items(localUnpinned, key = { it.id }) { conversation ->
                            ReorderableItem(reorderState, key = conversation.id) { isDragging ->
                                val elevation by animateDpAsState(
                                    if (isDragging) 6.dp else 0.dp,
                                    label = "drag_elevation_unpinned",
                                )
                                Surface(shadowElevation = elevation) {
                                    SwipeableConversationRow(
                                        conversation = conversation,
                                        isInSelectionMode = isInSelectionMode,
                                        isSelected = conversation.id in selectedConversationIds,
                                        showArchived = false,
                                        dragHandleModifier = if (!isInSelectionMode) {
                                            Modifier.draggableHandle(
                                                onDragStarted = { dragInProgress = true },
                                                onDragStopped = {
                                                    dragInProgress = false
                                                    viewModel.onConversationsReordered(
                                                        localPinned.map { it.id },
                                                        localUnpinned.map { it.id },
                                                    )
                                                },
                                            )
                                        } else Modifier,
                                        onOpen = {
                                            if (isInSelectionMode) viewModel.toggleSelection(conversation.id)
                                            else onOpenConversation(conversation.id)
                                        },
                                        onLongClick = {
                                            if (!isInSelectionMode) viewModel.enterSelectionMode(conversation.id)
                                        },
                                        onToggleSelect = { viewModel.toggleSelection(conversation.id) },
                                        onArchiveRequest = { pendingArchive = conversation },
                                        onRestore = { viewModel.restoreConversation(conversation.id) },
                                        onDeleteRequest = { pendingDelete = conversation },
                                        onTogglePin = { viewModel.togglePin(conversation.id) },
                                        onMoreClick = { contextMenuTarget = conversation },
                                        menuExpanded = !isInSelectionMode && contextMenuTarget?.id == conversation.id,
                                        onMenuDismiss = { contextMenuTarget = null },
                                        menuContent = {
                                            ConversationContextMenuItems(
                                                showArchived = false,
                                                onRename = {
                                                    pendingRenameId = conversation.id
                                                    contextMenuTarget = null
                                                },
                                                onArchiveRequest = {
                                                    pendingArchive = conversation
                                                    contextMenuTarget = null
                                                },
                                                onRestore = {},
                                                onDelete = {
                                                    pendingDelete = conversation
                                                    contextMenuTarget = null
                                                },
                                                onTogglePin = {
                                                    viewModel.togglePin(conversation.id)
                                                    contextMenuTarget = null
                                                },
                                                isPinned = conversation.pinned,
                                            )
                                        },
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }

                    // ── Archived section ──────────────────────────────────────
                    if (showArchived) {
                        items(conversations, key = { it.id }) { conversation ->
                            ConversationListItem(
                                conversation = conversation,
                                isInSelectionMode = isInSelectionMode,
                                isSelected = conversation.id in selectedConversationIds,
                                showArchived = true,
                                onOpen = {
                                    if (isInSelectionMode) viewModel.toggleSelection(conversation.id)
                                    else onOpenConversation(conversation.id)
                                },
                                onLongClick = {
                                    if (!isInSelectionMode) viewModel.enterSelectionMode(conversation.id)
                                },
                                onMoreClick = { contextMenuTarget = conversation },
                                menuExpanded = !isInSelectionMode && contextMenuTarget?.id == conversation.id,
                                onMenuDismiss = { contextMenuTarget = null },
                                menuContent = {
                                    ConversationContextMenuItems(
                                        showArchived = true,
                                        onRename = {},
                                        onArchiveRequest = {},
                                        onRestore = {
                                            viewModel.restoreConversation(conversation.id)
                                            contextMenuTarget = null
                                        },
                                        onDelete = {
                                            pendingDelete = conversation
                                            contextMenuTarget = null
                                        },
                                    )
                                },
                            )
                            HorizontalDivider()
                        }
                    }

                    item { Spacer(modifier = Modifier.height(FabStackClearance)) }
                }
            }
        } // end Column
    }

    // Archive confirmation dialog
    pendingArchive?.let { conversation ->
        AlertDialog(
            onDismissRequest = { pendingArchive = null },
            title = { Text("Archive conversation?") },
            text = {
                Text("\"${conversation.title ?: "New conversation"}\" will be moved to archive.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.archiveConversation(conversation.id)
                        pendingArchive = null
                    }
                ) { Text("Archive") }
            },
            dismissButton = {
                TextButton(onClick = { pendingArchive = null }) { Text("Cancel") }
            },
        )
    }

    // Delete confirmation dialog
    pendingDelete?.let { conversation ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete conversation?") },
            text = {
                Text("\"${conversation.title ?: "New conversation"}\" and its episodic memories will be permanently deleted. Core memories are kept.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteConversation(conversation)
                        pendingDelete = null
                    }
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            },
        )
    }

    // Rename dialog
    pendingRename?.let { conversation ->
        var renameText by rememberSaveable(conversation.id) {
            mutableStateOf(conversation.title ?: "")
        }
        AlertDialog(
            onDismissRequest = { pendingRenameId = null },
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
                        if (trimmed.isNotBlank()) {
                            viewModel.renameConversation(conversation.id, trimmed)
                        }
                        pendingRenameId = null
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRenameId = null }) { Text("Cancel") }
            },
        )
    }

    // Bulk delete confirmation dialog
    if (showBulkDeleteConfirmation) {
        val count = selectedConversationIds.size
        AlertDialog(
            onDismissRequest = viewModel::dismissBulkDeleteConfirmation,
            title = { Text("Delete $count ${if (count == 1) "conversation" else "conversations"}?") },
            text = { Text("These conversations and their episodic memories will be permanently deleted. Core memories are kept. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = viewModel::deleteSelected) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissBulkDeleteConfirmation) { Text("Cancel") }
            },
        )
    }
}

// ── Shared context menu items ────────────────────────────────────────────────────────────────────

@Composable
private fun ConversationContextMenuItems(
    showArchived: Boolean,
    onRename: () -> Unit,
    onArchiveRequest: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
    onTogglePin: (() -> Unit)? = null,
    isPinned: Boolean = false,
) {
    if (showArchived) {
        DropdownMenuItem(text = { Text("Restore") }, onClick = onRestore)
    } else {
        DropdownMenuItem(text = { Text("Rename") }, onClick = onRename)
        if (onTogglePin != null) {
            DropdownMenuItem(
                text = { Text(if (isPinned) "Unpin" else "Pin") },
                onClick = onTogglePin,
            )
        }
        DropdownMenuItem(text = { Text("Archive") }, onClick = onArchiveRequest)
    }
    DropdownMenuItem(
        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
        onClick = onDelete,
    )
}

// ── SwipeableConversationRow ─────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun SwipeableConversationRow(
    conversation: ConversationEntity,
    isInSelectionMode: Boolean,
    isSelected: Boolean,
    showArchived: Boolean,
    dragHandleModifier: Modifier = Modifier,
    onOpen: () -> Unit,
    onLongClick: () -> Unit,
    onToggleSelect: () -> Unit,
    onArchiveRequest: () -> Unit,
    onRestore: () -> Unit,
    onDeleteRequest: () -> Unit,
    onTogglePin: () -> Unit,
    onMoreClick: () -> Unit,
    menuExpanded: Boolean = false,
    onMenuDismiss: () -> Unit = {},
    menuContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    var pendingSwipeDelete by remember { mutableStateOf(false) }
    var pendingSwipeArchive by remember { mutableStateOf(false) }

    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.EndToStart -> {
                    if (showArchived) onRestore() else { pendingSwipeArchive = true }
                    false
                }
                SwipeToDismissBoxValue.StartToEnd -> {
                    pendingSwipeDelete = true
                    false
                }
                SwipeToDismissBoxValue.Settled -> false
            }
        },
    )

    LaunchedEffect(pendingSwipeDelete) {
        if (pendingSwipeDelete) {
            pendingSwipeDelete = false
            onDeleteRequest()
        }
    }

    LaunchedEffect(pendingSwipeArchive) {
        if (pendingSwipeArchive) {
            pendingSwipeArchive = false
            onArchiveRequest()
        }
    }

    if (isInSelectionMode) {
        ConversationListItem(
            conversation = conversation,
            isInSelectionMode = true,
            isSelected = isSelected,
            showArchived = showArchived,
            onOpen = onOpen,
            onLongClick = onLongClick,
        )
    } else {
        SwipeToDismissBox(
            state = dismissState,
            backgroundContent = {
                val direction = dismissState.dismissDirection
                val isStartToEnd = direction == SwipeToDismissBoxValue.StartToEnd
                val isEndToStart = direction == SwipeToDismissBoxValue.EndToStart

                val backgroundColor by animateColorAsState(
                    targetValue = when {
                        isStartToEnd -> MaterialTheme.colorScheme.errorContainer
                        isEndToStart -> if (showArchived) MaterialTheme.colorScheme.secondaryContainer
                                        else Color(0xFF2E7D32)
                        else -> Color.Transparent
                    },
                    label = "swipe_bg",
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(backgroundColor)
                        .padding(horizontal = 20.dp),
                    contentAlignment = if (isStartToEnd) Alignment.CenterStart else Alignment.CenterEnd,
                ) {
                    when {
                        isStartToEnd -> Icon(
                            Icons.Default.Delete,
                            contentDescription = "Delete",
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        isEndToStart && showArchived -> Icon(
                            Icons.Default.Unarchive,
                            contentDescription = "Restore",
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        isEndToStart -> Icon(
                            Icons.Default.Archive,
                            contentDescription = "Archive",
                            tint = Color.White,
                        )
                    }
                }
            },
            enableDismissFromStartToEnd = true,
            enableDismissFromEndToStart = true,
            content = {
                ConversationListItem(
                    conversation = conversation,
                    isInSelectionMode = false,
                    isSelected = false,
                    showArchived = showArchived,
                    dragHandleModifier = dragHandleModifier,
                    onOpen = onOpen,
                    onLongClick = onLongClick,
                    onTogglePin = onTogglePin,
                    onMoreClick = onMoreClick,
                    menuExpanded = menuExpanded,
                    onMenuDismiss = onMenuDismiss,
                    menuContent = menuContent,
                )
            },
        )
    }
}

// ── ConversationListItem ─────────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationListItem(
    conversation: ConversationEntity,
    isInSelectionMode: Boolean,
    isSelected: Boolean,
    showArchived: Boolean,
    dragHandleModifier: Modifier = Modifier,
    onOpen: () -> Unit,
    onLongClick: () -> Unit,
    onTogglePin: (() -> Unit)? = null,
    onMoreClick: (() -> Unit)? = null,
    menuExpanded: Boolean = false,
    onMenuDismiss: () -> Unit = {},
    menuContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    ListItem(
        headlineContent = {
            Text(
                text = conversation.title ?: "New conversation",
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = if (showArchived) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSurface,
            )
        },
        supportingContent = {
            Text(
                text = if (showArchived && conversation.archivedAt != null)
                    "Archived ${formatTimestamp(conversation.archivedAt ?: conversation.updatedAt)}"
                else
                    formatTimestamp(conversation.updatedAt),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        leadingContent = if (isInSelectionMode) {
            {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = null,
                )
            }
        } else {
            null
        },
        trailingContent = if (!isInSelectionMode) {
            {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!showArchived && conversation.pinned && onTogglePin != null) {
                        IconButton(onClick = onTogglePin) {
                            Icon(
                                imageVector = Icons.Default.PushPin,
                                contentDescription = "Unpin",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    if (!showArchived) {
                        Icon(
                            Icons.Default.DragHandle,
                            contentDescription = "Drag to reorder",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = dragHandleModifier
                                .pointerInput(Unit) {
                                    detectTapGestures(onLongPress = { /* absorb — prevent combinedClickable from firing */ })
                                }
                                .minimumInteractiveComponentSize(),
                        )
                    }
                    if (onMoreClick != null) {
                        Box {
                            IconButton(onClick = onMoreClick) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = "More options",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (menuContent != null) {
                                DropdownMenu(
                                    expanded = menuExpanded,
                                    onDismissRequest = onMenuDismiss,
                                    content = menuContent,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            null
        },
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onOpen,
                onLongClick = onLongClick,
            ),
    )
}

/** Sticky section header — surface background so it occludes scrolled-under rows. */
@Composable
private fun ConversationSectionHeader(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

private fun formatTimestamp(millis: Long): String = JandalDateTimeFormat.formatWeekdayDateAtTime(
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDateTime(),
    DateTimeDisplaySettings.current(),
)

/**
 * Ids in [current] that were not in [previous]. A null or empty [previous] adds nothing: it is the list's first
 * emission (the flows start empty), so opening the list, or returning after process death with its scroll position
 * restored, never scrolls. Removals add nothing (#2886).
 */
internal fun newConversationIds(previous: Set<String>?, current: Set<String>): Set<String> =
    if (previous.isNullOrEmpty()) emptySet() else current - previous

/**
 * Whether the first row changed while the list sat at its very top, so the continued chat should show at the top on
 * return (#2891). [wasAtTop] is read before the change is laid out. A list the user had scrolled down is never moved,
 * and a drag is never interrupted.
 */
internal fun shouldScrollToTopForMovedFirstRow(
    previousFirstRowId: String?,
    currentFirstRowId: String,
    wasAtTop: Boolean,
    dragInProgress: Boolean,
): Boolean =
    previousFirstRowId != null && previousFirstRowId != currentFirstRowId && wasAtTop && !dragInProgress

/**
 * Keeps a list the user had at its very top at the top when a continued chat moves to the first row (#2891). The lazy
 * list keeps its first visible item by key, so the old first row slides down and the moved row lands above the screen.
 * The top position is read in the composition that sees the change, before that list is measured.
 */
@Composable
internal fun ScrollToTopWhenFirstRowMoves(
    rowIds: List<String>?,
    lazyListState: LazyListState,
    dragInProgress: Boolean,
) {
    val firstRowId = rowIds?.firstOrNull()
    // Saved so the id survives a trip to a chat. A return is handled without it too; the saved id only covers a row
    // that changed while the screen was away.
    var knownFirstRowId by rememberSaveable { mutableStateOf<String?>(null) }
    val atTopState by remember(lazyListState) {
        derivedStateOf { lazyListState.firstVisibleItemIndex == 0 && lazyListState.firstVisibleItemScrollOffset == 0 }
    }
    // Copied to a plain value so the effect uses the top position of the composition that saw the change.
    val wasAtTop = atTopState
    LaunchedEffect(firstRowId) {
        val current = firstRowId ?: return@LaunchedEffect
        val previous = knownFirstRowId
        knownFirstRowId = current
        if (shouldScrollToTopForMovedFirstRow(previous, current, wasAtTop, dragInProgress)) {
            lazyListState.animateScrollToItem(0)
        }
    }
}
