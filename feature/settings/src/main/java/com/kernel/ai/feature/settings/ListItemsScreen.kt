package com.kernel.ai.feature.settings

import android.content.Intent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Velocity
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.automirrored.filled.FormatIndentIncrease
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.drop
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kernel.ai.core.datetime.DateTimeDisplaySettings
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.lists.EffectiveHierarchyGroup
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import android.provider.Settings
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex

// ── Date / timestamp helpers ─────────────────────────────────────────────────────────────────────

private fun epochToLocalDate(epochMs: Long): LocalDate =
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).toLocalDate()

private fun formatRelativeDate(epochMs: Long): String {
    val date = epochToLocalDate(epochMs)
    val today = LocalDate.now()
    return when {
        date == today -> "today"
        date == today.minusDays(1) -> "yesterday"
        else -> JandalDateTimeFormat.formatDate(date, DateTimeDisplaySettings.current())
    }
}

private fun formatTimestamp(item: ListItemEntity): String =
    if (item.updatedAt > item.createdAt) {
        "Updated ${formatRelativeDate(item.updatedAt)}"
    } else {
        "Added ${formatRelativeDate(item.createdAt)}"
    }

private fun formatDueDate(dueAt: Long): String {
    val date = epochToLocalDate(dueAt)
    val today = LocalDate.now()
    return when {
        date.isBefore(today) -> "Overdue"
        date == today -> "Due today"
        date == today.plusDays(1) -> "Due tomorrow"
        else -> "Due ${JandalDateTimeFormat.formatDate(date, DateTimeDisplaySettings.current())}"
    }
}

private fun isOverdue(dueAt: Long, checked: Boolean): Boolean =
    !checked && epochToLocalDate(dueAt).isBefore(LocalDate.now())

private fun formatDueChip(dueAt: Long): String =
    "Due ${JandalDateTimeFormat.formatDateWithWeekday(epochToLocalDate(dueAt), DateTimeDisplaySettings.current())}"

@Composable
private fun SubItemRow(
    child: ListItemEntity,
    enabled: Boolean,
    onToggle: () -> Unit,
    onOpen: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = child.checked,
            modifier = Modifier.semantics { contentDescription = child.text },
            onCheckedChange = { onToggle() },
            enabled = enabled,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onOpen)
                .padding(vertical = 4.dp),
        ) {
            Text(
                text = child.text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (child.checked) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurface,
                textDecoration = if (child.checked) TextDecoration.LineThrough else null,
            )
            child.dueAt?.let { dueAtMs ->
                val overdue = isOverdue(dueAtMs, child.checked)
                Text(
                    text = formatDueDate(dueAtMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (overdue) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ── Sort / filter label helpers ──────────────────────────────────────────────────────────────────

private fun ItemSort.label(): String = when (this) {
    ItemSort.MANUAL -> "Manual order"
    ItemSort.CREATED_NEWEST -> "Created (newest first)"
    ItemSort.CREATED_OLDEST -> "Created (oldest first)"
    ItemSort.UPDATED_NEWEST -> "Updated (newest first)"
    ItemSort.NAME_ASC -> "Name A→Z"
    ItemSort.NAME_DESC -> "Name Z→A"
    ItemSort.DUE_SOONEST -> "Due date (soonest first)"
    ItemSort.FAVOURITES_FIRST -> "Favourites first"
}

private fun ItemFilter.label(): String = when (this) {
    ItemFilter.ALL -> "All items"
    ItemFilter.FAVOURITES_ONLY -> "Favourites only"
    ItemFilter.ACTIVE_ONLY -> "Active only"
    ItemFilter.COMPLETED_ONLY -> "Completed only"
}

internal sealed interface AddedItemRevealDecision {
    object AwaitingProjection : AddedItemRevealDecision
    object HiddenBySearchOrFilter : AddedItemRevealDecision
    object AlreadyVisible : AddedItemRevealDecision
    data class ScrollToIndex(val index: Int) : AddedItemRevealDecision
}

internal fun decideAddedItemReveal(
    sourceItemExists: Boolean,
    displayedActiveIndex: Int,
    renderedActiveIndex: Int,
    itemIsVisible: Boolean,
    currentLayoutItemCount: Int,
    expectedLayoutItemCount: Int,
): AddedItemRevealDecision {
    if (!sourceItemExists) return AddedItemRevealDecision.AwaitingProjection
    if (displayedActiveIndex < 0) return AddedItemRevealDecision.HiddenBySearchOrFilter
    if (renderedActiveIndex != displayedActiveIndex || currentLayoutItemCount != expectedLayoutItemCount) {
        return AddedItemRevealDecision.AwaitingProjection
    }
    return if (itemIsVisible) {
        AddedItemRevealDecision.AlreadyVisible
    } else {
        AddedItemRevealDecision.ScrollToIndex(displayedActiveIndex)
    }
}

internal sealed interface ActiveHierarchyEntry {
    val key: Any

    data class Item(
        val row: ListItemEntity,
        val isChild: Boolean,
        val dropTarget: HierarchyDropTarget?,
    ) : ActiveHierarchyEntry {
        override val key: Any get() = row.id
    }

    data class Insertion(
        val target: HierarchyDropTarget,
        val isChild: Boolean,
    ) : ActiveHierarchyEntry {
        override val key: Any = target.stableKey()
    }
}

internal fun activeHierarchyEntries(
    groups: List<EffectiveHierarchyGroup<ListItemEntity>>,
    hierarchyEditingEnabled: Boolean,
    activeParentRowTargetId: Long?,
): List<ActiveHierarchyEntry> = buildList {
    groups.forEach { group ->
        if (hierarchyEditingEnabled) {
            add(
                ActiveHierarchyEntry.Insertion(
                    HierarchyDropTarget.TopLevelInsertion(group.parent.id),
                    isChild = false,
                ),
            )
        }
        add(
            ActiveHierarchyEntry.Item(
                row = group.parent,
                isChild = false,
                dropTarget = if (hierarchyEditingEnabled) {
                    HierarchyDropTarget.ParentRow(group.parent.id)
                } else null,
            ),
        )
        group.children.forEach { child ->
            if (hierarchyEditingEnabled) {
                add(
                    ActiveHierarchyEntry.Insertion(
                        HierarchyDropTarget.ChildInsertion(group.parent.id, child.id),
                        isChild = true,
                    ),
                )
            }
            add(
                ActiveHierarchyEntry.Item(
                    row = child,
                    isChild = true,
                    dropTarget = null,
                ),
            )
        }
        if (hierarchyEditingEnabled) {
            val finalChildTarget = if (activeParentRowTargetId == group.parent.id) {
                HierarchyDropTarget.ParentRow(group.parent.id)
            } else {
                HierarchyDropTarget.ChildInsertion(group.parent.id, beforeChildRowId = null)
            }
            add(ActiveHierarchyEntry.Insertion(finalChildTarget, isChild = true))
        }
    }
    if (hierarchyEditingEnabled && groups.isNotEmpty()) {
        add(
            ActiveHierarchyEntry.Insertion(
                HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = null),
                isChild = false,
            ),
        )
    }
}

// ── Screen ───────────────────────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ListItemsScreen(
    listId: Long,
    onBack: () -> Unit = {},
    onNavigateToVoiceActions: () -> Unit = {},
    onNavigateToNextcloudList: (Long?, String?) -> Unit = { _, _ -> },
    onNavigateToNextcloudSharing: (String) -> Unit = {},
    externalMessage: String? = null,
    onExternalMessageShown: () -> Unit = {},
    viewModel: ListsViewModel = hiltViewModel(),
) {
    val displayedHierarchy by viewModel.observeDisplayedHierarchy(listId).collectAsStateWithLifecycle()
    val listEntities by viewModel.listEntities.collectAsStateWithLifecycle()
    val searchQuery by viewModel.itemSearchQuery.collectAsStateWithLifecycle()
    val nextcloudBindings by viewModel.nextcloudBindings.collectAsStateWithLifecycle()
    val nextcloudAccountConfigured by viewModel.nextcloudAccountConfigured.collectAsStateWithLifecycle()

    // Restores this list's saved sort so reopening never falls back to the default.
    LaunchedEffect(listId) { viewModel.bindItemList(listId) }
    val itemSortReady = viewModel.itemSortReadyForListId == listId
    val collapsedPreferencesReady = viewModel.collapsedParentPreferencesReadyForListId == listId
    val hierarchyPreferencesReady = itemSortReady && collapsedPreferencesReady

    val displayName = listEntities.firstOrNull { it.id == listId }?.name ?: ""
    val collectionId = listEntities.firstOrNull { it.id == listId }?.collectionId
    val nextcloudBinding = collectionId?.let { nextcloudBindings[it] }
    val nextcloudState = nextcloudBinding?.state
    val nextcloudActions = NextcloudRowActions(
        state = nextcloudState,
        remoteWritable = nextcloudBinding?.remoteWritable ?: true,
        remoteAvailable = nextcloudBinding?.remoteAvailable ?: true,
        unsyncedChanges = nextcloudBinding?.unsyncedChanges == true,
        onSyncWithNextcloud = {
            if (nextcloudAccountConfigured) {
                viewModel.syncListWithNextcloud(listId)
            } else {
                onNavigateToNextcloudList(listId, displayName)
            }
        },
        onStopSync = { collectionId?.let(viewModel::stopListNextcloudSync) },
        onResumeSync = { collectionId?.let(viewModel::resumeListNextcloudSync) },
        onManageSharing = { collectionId?.let(onNavigateToNextcloudSharing) },
        onSaveLocalCopy = { collectionId?.let(viewModel::saveListAsLocalCopy) },
        onKeepLocalCopy = { collectionId?.let(viewModel::keepUnsyncedListAsLocalCopy) },
        onDiscardLocalChanges = { collectionId?.let(viewModel::discardUnsyncedListChanges) },
        // Opening the bound-list state must never look like a new contextual setup.
        onOpenNextcloud = { onNavigateToNextcloudList(null, null) },
    )
    val activeGroups = displayedHierarchy.activeGroups
    val completedGroups = displayedHierarchy.completedGroups
    val completeGroups = remember(displayedHierarchy.sourceItems) {
        completeEffectiveGroups(displayedHierarchy.sourceItems)
    }
    val completeActiveGroups = completeGroups.filterNot { it.parent.checked }
    val completeParentItemIds = completeGroups
        .filter { it.children.isNotEmpty() }
        .map { it.parent.itemId }
        .toSet()
    val collapsedParentItemIds = if (collapsedPreferencesReady) {
        viewModel.collapsedParentItemIds
    } else {
        emptySet()
    }
    val visibleActiveGroups = visibleHierarchyGroups(activeGroups, collapsedParentItemIds, searchQuery)
    val visibleCompletedGroups = visibleHierarchyGroups(completedGroups, collapsedParentItemIds, searchQuery)
    val sortedActive = visibleActiveGroups.flatMap { listOf(it.parent) + it.children }
    val sortedCompleted = completedGroups.flatMap { listOf(it.parent) + it.children }
    val visibleSortedCompleted = visibleCompletedGroups.flatMap { listOf(it.parent) + it.children }
    val allItems = activeGroups.flatMap { listOf(it.parent) + it.children } + sortedCompleted

    var showAddDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    val renameInitialValue = remember(showRenameDialog) { if (showRenameDialog) displayName else "" }
    var completedExpanded by rememberSaveable { mutableStateOf(viewModel.itemFilter == ItemFilter.COMPLETED_ONLY) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<ListItemEntity?>(null) }
    var subItemInSheet by remember { mutableStateOf<ListItemEntity?>(null) }
    var addSubItemParentId by remember(listId) { mutableStateOf<String?>(null) }
    var showItemBulkDeleteDialog by remember { mutableStateOf(false) }

    fun visibleChildRowIdsToHide(parentItemId: String? = null): Set<Long> {
        if (searchQuery.isNotBlank()) return emptySet()
        val renderedGroups = visibleActiveGroups +
            if (completedExpanded) visibleCompletedGroups else emptyList()
        return renderedGroups.asSequence()
            .filter { parentItemId == null || it.parent.itemId == parentItemId }
            .flatMap { it.children.asSequence() }
            .map { it.id }
            .toSet()
    }

    val selectedItemIds = viewModel.selectedItemIds
    val isItemMultiSelectMode = viewModel.isItemMultiSelectMode

    LaunchedEffect(collapsedParentItemIds, searchQuery, selectedItemIds, completeGroups) {
        if (searchQuery.isNotBlank()) return@LaunchedEffect
        val collapsedChildIds = completeGroups.asSequence()
            .filter { it.parent.itemId in collapsedParentItemIds }
            .flatMap { it.children.asSequence() }
            .map { it.id }
            .toSet()
        viewModel.deselectItems(selectedItemIds intersect collapsedChildIds)
    }
    // Content changes are unavailable whenever the provider refuses them: a read-only share, a
    // removed share, or local work already stranded by either (#1548). Local-only fields stay usable.
    val isRemoteReadOnly = nextcloudState != null &&
        (nextcloudBinding?.remoteWritable == false || nextcloudBinding?.remoteAvailable == false)
    val hasUnsyncedChanges = nextcloudBinding?.unsyncedChanges == true
    LaunchedEffect(isRemoteReadOnly, hasUnsyncedChanges) {
        if (isRemoteReadOnly || hasUnsyncedChanges) {
            viewModel.exitItemMultiSelect()
            editingItem = null
            subItemInSheet = null
            showAddDialog = false
            addSubItemParentId = null
            showRenameDialog = false
            showItemBulkDeleteDialog = false
        }
    }
    val hierarchyEditingEnabled = isHierarchyEditingEnabled(
        itemFilter = viewModel.itemFilter,
        searchQuery = searchQuery,
        isMultiSelectMode = isItemMultiSelectMode,
    ) && !isRemoteReadOnly

    var showSelectAllMenu by remember { mutableStateOf(false) }

    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val pendingCreatedItemIds = remember(listId) { mutableStateListOf<Long>() }

    LaunchedEffect(viewModel.nextcloudMessage, externalMessage) {
        val message = viewModel.nextcloudMessage ?: externalMessage
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            viewModel.clearNextcloudMessage()
            onExternalMessageShown()
        }
    }
    // ── Own hierarchy drag controller (#2394) ────────────────────────────────────────────────────
    var dragSession by remember(listId) { mutableStateOf<HierarchyDragSession?>(null) }
    var pendingPlacement by remember(listId) { mutableStateOf<PendingHierarchyPlacement?>(null) }
    var revealTopAfterDrop by remember(listId) { mutableStateOf(false) }
    var listRootTop by remember { mutableFloatStateOf(0f) }
    // Finger Y in list coordinates. A state holder, not drag state: moving the finger writes no session.
    val dragFingerY = remember(listId) { mutableFloatStateOf(0f) }
    // Top of the lifted row in list coordinates; tracked only while it is the dragged row (H4).
    val sourceRowTop = remember { mutableFloatStateOf(0f) }
    val itemDragInProgress = dragSession != null
    val dragSourceId = dragSession?.sourceRowId
    val groupDragSourceId = dragSession?.takeIf { it.groupDrag }?.sourceRowId
    val previewActiveGroups = hierarchyGroupsWithDragSourceCollapsed(
        groups = hierarchyGroupsForDragPreview(
            placement = pendingPlacement,
            visibleGroups = visibleActiveGroups,
            collapsedParentItemIds = collapsedParentItemIds,
            searchQuery = searchQuery,
        ),
        groupDragSourceId = groupDragSourceId,
    )
    val renderedActiveRows = previewActiveGroups.flatMap { listOf(it.parent) + it.children }
    // Rows stay on the pre-drag layout while a drag runs; the target shows as a line and a label.
    val displayedPlacement = dragSession?.placement ?: pendingPlacement
    val highlightedParentRowId = hierarchyDropTargetHighlightParentRowId(displayedPlacement)
    val activeParentRowTargetId =
        (pendingPlacement?.target as? HierarchyDropTarget.ParentRow)?.parentRowId
    val activeEntries = activeHierarchyEntries(
        previewActiveGroups,
        hierarchyEditingEnabled,
        activeParentRowTargetId,
    )
    // The drag-only "Move to top of list" zone resolves to the first top-level gap (H5).
    val topOfList = topOfListTarget(activeEntries)
    val currentTopOfList = rememberUpdatedState(topOfList)

    val lazyListState = rememberLazyListState()
    val currentDisplayedHierarchy = rememberUpdatedState(displayedHierarchy)
    val currentSortedActive = rememberUpdatedState(sortedActive)
    val currentSearchQuery = rememberUpdatedState(searchQuery)
    val currentActiveEntries = rememberUpdatedState(activeEntries)
    val currentVisibleActiveGroups = rememberUpdatedState(visibleActiveGroups)
    val currentCompleteActiveGroups = rememberUpdatedState(completeActiveGroups)
    val currentCollapsedParentItemIds = rememberUpdatedState(collapsedParentItemIds)
    val currentCompletedExpanded = rememberUpdatedState(completedExpanded)

    LaunchedEffect(pendingPlacement, itemDragInProgress) {
        val committedPreview = pendingPlacement ?: return@LaunchedEffect
        if (itemDragInProgress || !committedPreview.changed) return@LaunchedEffect
        withTimeoutOrNull(10_000) {
            snapshotFlow {
                val persistedGroups = completeEffectiveGroups(
                    currentDisplayedHierarchy.value.sourceItems,
                )
                !viewModel.isHierarchyTransitionPending &&
                    viewModel.itemSort == ItemSort.MANUAL &&
                    hierarchyPlacementSettled(persistedGroups, committedPreview.resultGroups)
            }.first { it }
        }
        if (revealTopAfterDrop) {
            revealTopAfterDrop = false
            lazyListState.requestScrollToItem(0)
        }
        if (pendingPlacement == committedPreview) pendingPlacement = null
    }

    LaunchedEffect(listId, pendingCreatedItemIds.firstOrNull()) {
        val itemId = pendingCreatedItemIds.firstOrNull() ?: return@LaunchedEffect
        val decision = snapshotFlow {
            val displayed = currentDisplayedHierarchy.value
            val activeItems = currentSortedActive.value
            val entries = currentActiveEntries.value
            val completedGroups = displayed.completedGroups
            val visibleCompletedGroups = visibleHierarchyGroups(
                completedGroups,
                currentCollapsedParentItemIds.value,
                currentSearchQuery.value,
            )
            val expectedItemCount =
                entries.size +
                    (if (completedGroups.isNotEmpty()) 1 else 0) +
                    (if (currentCompletedExpanded.value) visibleCompletedGroups.size else 0) +
                    1
            val activeIndex = activeItems.indexOfFirst { it.id == itemId }
            val renderedIndex = entries.indexOfFirst {
                it is ActiveHierarchyEntry.Item && it.row.id == itemId
            }
            decideAddedItemReveal(
                sourceItemExists = displayed.sourceItems.any { it.id == itemId },
                displayedActiveIndex = if (activeIndex < 0) -1 else renderedIndex,
                renderedActiveIndex = renderedIndex,
                itemIsVisible = lazyListState.layoutInfo.visibleItemsInfo.any { it.key == itemId },
                currentLayoutItemCount = lazyListState.layoutInfo.totalItemsCount,
                expectedLayoutItemCount = expectedItemCount,
            )
        }.first { it != AddedItemRevealDecision.AwaitingProjection }

        when (decision) {
            AddedItemRevealDecision.AwaitingProjection ->
                error("A pending list-item reveal cannot be handled")
            AddedItemRevealDecision.HiddenBySearchOrFilter ->
                snackbarHostState.showSnackbar("Added, but hidden by the current search or filter.")
            AddedItemRevealDecision.AlreadyVisible -> Unit
            is AddedItemRevealDecision.ScrollToIndex ->
                lazyListState.animateScrollToItem(decision.index)
        }
        pendingCreatedItemIds.removeAt(0)
    }

    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val currentEditingEnabled = rememberUpdatedState(hierarchyEditingEnabled)
    val currentEntriesByKey = rememberUpdatedState(activeEntries.associateBy { it.key })

    // Release commits the placement the UI highlighted, or drops it on cancel or when unchanged.
    val finishDrag: (Boolean) -> Unit = { cancelled ->
        val session = dragSession
        dragSession = null
        val placement = if (cancelled) null else session?.releasePlacement()
        pendingPlacement = placement
        // A drop at the top of the list lands above the viewport (M14): the settle effect scrolls to it.
        // A reorder above the first visible row would leave the list anchored on the moved row and the
        // rows above it scrolled out of view (#2842), so a list at the top stays at the top.
        revealTopAfterDrop = placement != null && placement.changed && !lazyListState.canScrollBackward
        if (placement != null) {
            viewModel.moveItemFromDrag(listId, placement) {
                if (pendingPlacement === placement) pendingPlacement = null
            }
        }
    }

    // Drives an active drag each frame (#2394): autoscroll near the viewport edges, then the target
    // under the finger, resolved against the live layout. Runs only while a drag is live.
    LaunchedEffect(dragSourceId) {
        if (dragSourceId == null) return@LaunchedEffect
        val edgePx = with(density) { 64.dp.toPx() }
        val maxAutoscrollPx = with(density) { 1200.dp.toPx() }
        val hysteresisPx = with(density) { 8.dp.toPx() }
        val topArming = TopEdgeArming(liftFingerY = dragFingerY.floatValue, hysteresisPx = hysteresisPx)
        var topZoneDecided = false
        var lastFrameMillis = -1L
        var lastPlacementTarget: HierarchyDropTarget? = null
        while (true) {
            val frameMillis = withFrameMillis { it }
            val elapsedMillis = if (lastFrameMillis < 0L) 0L else frameMillis - lastFrameMillis
            lastFrameMillis = frameMillis
            val current = dragSession ?: break
            if (dragMustEnd(currentEditingEnabled.value, currentEntriesByKey.value.containsKey(current.sourceRowId))) {
                finishDrag(true)
                break
            }
            if (!topZoneDecided) {
                topZoneDecided = true
                // This frame's layout already has the lift's group collapse and end zone, so the zone is
                // shown only when inserting it cannot move a row (H6, M17).
                if (lazyListState.canScrollForward || lazyListState.canScrollBackward) {
                    dragSession = current.copy(topZone = true)
                }
            }
            val viewport = lazyListState.layoutInfo
            val autoscrollPx = autoscrollDeltaPx(
                fingerY = topArming.fingerForAutoscroll(
                    dragFingerY.floatValue,
                    topEdgeY = viewport.viewportStartOffset + edgePx,
                ),
                viewportTop = viewport.viewportStartOffset.toFloat(),
                viewportBottom = viewport.viewportEndOffset.toFloat(),
                edgePx = edgePx,
                maxPxPerSecond = maxAutoscrollPx,
                frameMillis = elapsedMillis,
            )
            val consumedPx = if (autoscrollPx != 0f) lazyListState.autoscrollBy(autoscrollPx) else 0f
            // No suspension between this read and the write, so a finger move cannot be lost.
            val session = dragSession ?: break
            // A list still moving under the finger has no settled target: resolve once it stops.
            // A frame with no movement at a list end still resolves the end zone or top gap (M3).
            if (autoscrollPx != 0f && consumedPx != 0f) {
                dragSession = session.enterScroll()
                continue
            }
            val visible = lazyListState.layoutInfo.visibleItemsInfo.asSequence().map {
                VisibleBounds(it.key, it.offset.toFloat(), (it.offset + it.size).toFloat())
            }
            val layout = dragLayoutOf(
                visible,
                currentEntriesByKey.value,
                topZoneTarget = topZoneTarget(currentTopOfList.value, session.sourceRowId, session.topZone),
            )
            val next = session.resolveHover(
                layout,
                fingerY = dragFingerY.floatValue,
                hysteresisPx = hysteresisPx,
                frameMillis = frameMillis,
            )
            if (next !== session) {
                val target = next.placement?.target
                if (target != null) {
                    if (target != lastPlacementTarget) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    lastPlacementTarget = target
                }
                dragSession = next
            }
        }
    }

    LaunchedEffect(Unit) {
        snapshotFlow { viewModel.itemFilter }
            .drop(1) // skip initial emission; rememberSaveable owns first-run state
            .collect { filter ->
                if (filter == ItemFilter.COMPLETED_ONLY) completedExpanded = true
            }
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.clearItemSearchQuery()
            viewModel.exitItemMultiSelect()
        }
    }

    Scaffold(
        topBar = {
            if (isItemMultiSelectMode) {
                // ── Contextual multi-select bar ─────────────────────────────────────────────
                TopAppBar(
                    title = { Text("${selectedItemIds.size} selected") },
                    navigationIcon = {
                        IconButton(onClick = { viewModel.exitItemMultiSelect() }) {
                            Icon(Icons.Default.Close, contentDescription = "Exit selection")
                        }
                    },
                    actions = {
                        // Mark selected items complete
                        IconButton(onClick = { viewModel.markSelectedItemsComplete() }) {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = "Mark complete",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        // Unmark selected items (set unchecked)
                        IconButton(onClick = { viewModel.unmarkSelectedItemsComplete() }) {
                            Icon(
                                Icons.Default.RadioButtonUnchecked,
                                contentDescription = "Unmark complete",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        // Bulk-favourite / unfavourite selected items
                        val allSelectedFavourited = selectedItemIds.isNotEmpty() &&
                            selectedItemIds.all { id ->
                                allItems.firstOrNull { it.id == id }?.isFavourite == true
                            }
                        IconButton(
                            onClick = {
                                if (allSelectedFavourited) viewModel.unfavouriteSelectedItems()
                                else viewModel.favouriteSelectedItems()
                            },
                        ) {
                            Icon(
                                if (allSelectedFavourited) Icons.Default.StarBorder else Icons.Default.Star,
                                contentDescription = if (allSelectedFavourited) "Remove from favourites" else "Add to favourites",
                                tint = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                        // Delete selected items
                        IconButton(
                            onClick = { showItemBulkDeleteDialog = true },
                            enabled = selectedItemIds.isNotEmpty(),
                        ) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Delete selected",
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                        // Overflow: selected sharing and selection controls
                        Box {
                            IconButton(onClick = { showSelectAllMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More options")
                            }
                            DropdownMenu(
                                expanded = showSelectAllMenu,
                                onDismissRequest = { showSelectAllMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Share selected") },
                                    onClick = {
                                        showSelectAllMenu = false
                                        coroutineScope.launch {
                                            val text = viewModel.buildShareText(listId, selectedItemIds)
                                            val intent = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_TEXT, text)
                                                putExtra(Intent.EXTRA_TITLE, displayName.replaceFirstChar { it.uppercase() })
                                            }
                                            context.startActivity(Intent.createChooser(intent, "Share selected items"))
                                        }
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Select none") },
                                    onClick = {
                                        showSelectAllMenu = false
                                        viewModel.exitItemMultiSelect()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Select all") },
                                    onClick = {
                                        showSelectAllMenu = false
                                        viewModel.selectAllItems(
                                            visibleSelectableItemIds(
                                                activeRows = sortedActive,
                                                completedRows = visibleSortedCompleted,
                                                completedExpanded = completedExpanded,
                                            ),
                                        )
                                    },
                                )
                            }
                        }
                    },
                )
            } else {
                // ── Normal top app bar ───────────────────────────────────────────────────────
                TopAppBar(
                    title = {
                        Text(
                            text = displayName.replaceFirstChar { it.uppercase() },
                            modifier = Modifier.clickable(
                                enabled = !isRemoteReadOnly,
                                onClick = { showRenameDialog = true },
                            ),
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    actions = {
                        if (sortedCompleted.isNotEmpty()) {
                            TextButton(
                                onClick = { viewModel.clearChecked(listId) },
                                enabled = !isRemoteReadOnly,
                            ) {
                                Text("Clear done")
                            }
                        }
                        // Sort / filter menu
                        Box {
                            IconButton(onClick = { showSortMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "Sort and filter")
                            }
                            DropdownMenu(
                                expanded = showSortMenu,
                                onDismissRequest = { showSortMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Reorder & group") },
                                    enabled = !isRemoteReadOnly,
                                    onClick = {
                                        viewModel.enterManualHierarchyEditing()
                                        showSortMenu = false
                                    },
                                    trailingIcon = if (viewModel.itemSort == ItemSort.MANUAL) {
                                        { Icon(Icons.Default.Check, contentDescription = null) }
                                    } else null,
                                )
                                if (completeParentItemIds.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text("Expand all sub-items") },
                                        enabled = hierarchyPreferencesReady,
                                        onClick = {
                                            viewModel.expandAllSubItems(listId)
                                            showSortMenu = false
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Collapse all sub-items") },
                                        enabled = hierarchyPreferencesReady,
                                        onClick = {
                                            viewModel.collapseAllSubItems(
                                                listId,
                                                parentItemIds = completeParentItemIds,
                                                hiddenChildRowIds = visibleChildRowIdsToHide(),
                                            )
                                            showSortMenu = false
                                        },
                                    )
                                }
                                HorizontalDivider()
                                // ── Sort section ──────────────────────────────────────────
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            "Sort by",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    },
                                    onClick = {},
                                    enabled = false,
                                )
                                ItemSort.entries.forEach { sort ->
                                    DropdownMenuItem(
                                        text = { Text(sort.label()) },
                                        onClick = {
                                            viewModel.selectItemSort(sort)
                                            showSortMenu = false
                                        },
                                        trailingIcon = if (viewModel.itemSort == sort) {
                                            { Icon(Icons.Default.Check, contentDescription = null) }
                                        } else null,
                                    )
                                }
                                HorizontalDivider()
                                // ── Filter section ────────────────────────────────────────
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            "Filter",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    },
                                    onClick = {},
                                    enabled = false,
                                )
                                ItemFilter.entries.forEach { filter ->
                                    DropdownMenuItem(
                                        text = { Text(filter.label()) },
                                        onClick = {
                                            viewModel.itemFilter = filter
                                            showSortMenu = false
                                        },
                                        trailingIcon = if (viewModel.itemFilter == filter) {
                                            { Icon(Icons.Default.Check, contentDescription = null) }
                                        } else null,
                                    )
                                }
                                HorizontalDivider()
                                // ── Share / Copy section ──────────────────────────────────
                                DropdownMenuItem(
                                    text = { Text("Share as text") },
                                    onClick = {
                                        showSortMenu = false
                                        coroutineScope.launch {
                                            val text = viewModel.buildShareText(listId)
                                            val intent = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_TEXT, text)
                                                putExtra(Intent.EXTRA_TITLE, displayName.replaceFirstChar { it.uppercase() })
                                            }
                                            context.startActivity(Intent.createChooser(intent, "Share list"))
                                        }
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Copy to clipboard") },
                                    onClick = {
                                        showSortMenu = false
                                        coroutineScope.launch {
                                            val text = viewModel.buildShareText(listId)
                                            clipboardManager.setText(AnnotatedString(text))
                                            snackbarHostState.showSnackbar("List copied to clipboard")
                                        }
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Export Jandal file") },
                                    onClick = {
                                        showSortMenu = false
                                        showExportDialog = true
                                    },
                                    modifier = Modifier.testTag("list_detail_export"),
                                )
                                NextcloudOverflowItems(
                                    actions = nextcloudActions,
                                    onDismiss = { showSortMenu = false },
                                    testTagPrefix = "list_detail",
                                )
                            }
                        }
                    },
                )
            }
        },
        floatingActionButton = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SmallFloatingActionButton(
                    onClick = { if (!isRemoteReadOnly) onNavigateToVoiceActions() },
                    containerColor = if (isRemoteReadOnly) {
                        MaterialTheme.colorScheme.surfaceVariant
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    contentColor = if (isRemoteReadOnly) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    },
                ) {
                    Icon(Icons.Default.Mic, contentDescription = "Voice input")
                }
                FloatingActionButton(
                    onClick = {
                        if (!isRemoteReadOnly) {
                            addSubItemParentId = null
                            showAddDialog = true
                        }
                    },
                    containerColor = if (isRemoteReadOnly) {
                        MaterialTheme.colorScheme.surfaceVariant
                    } else {
                        MaterialTheme.colorScheme.primaryContainer
                    },
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add item")
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (nextcloudState != null &&
                (
                    nextcloudBinding?.remoteWritable == false ||
                        nextcloudBinding?.remoteAvailable == false ||
                        hasUnsyncedChanges
                    )
            ) {
                NextcloudAccessBanner(
                    unsyncedChanges = hasUnsyncedChanges,
                    available = nextcloudBinding?.remoteAvailable != false,
                    onKeepLocalCopy = nextcloudActions.onKeepLocalCopy,
                    onDiscardLocalChanges = nextcloudActions.onDiscardLocalChanges,
                    onSaveLocalCopy = nextcloudActions.onSaveLocalCopy,
                )
            }
            // Search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = viewModel::setItemSearchQuery,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text("Search items") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = viewModel::clearItemSearchQuery) {
                            Icon(Icons.Default.Close, contentDescription = "Clear")
                        }
                    }
                },
                singleLine = true,
            )

            if (!hierarchyPreferencesReady) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else if (allItems.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(modifier = Modifier.height(32.dp))
                    Text(
                        text = "No items yet.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Tap + to add an item, or ask Jandal.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .onGloballyPositioned { listRootTop = it.positionInRoot().y },
                        state = lazyListState,
                        // No user scroll while a drag is accepted: a still finger at the edge would otherwise
                        // start a user drag that refuses the autoscroll step (#2529). Autoscroll is programmatic.
                        userScrollEnabled = dragSession == null,
                        // Mic FAB (40dp) + 12dp gap + add FAB (56dp), 16dp FAB margin, 16dp clearance = 140dp;
                        // 144dp keeps the padding on the 8dp grid, so the end zone scrolls fully clear of both FABs.
                        contentPadding = PaddingValues(bottom = 144.dp),
                    ) {
                        val dragTopZone = topZoneTarget(
                            topOfList,
                            dragSession?.sourceRowId,
                            zoneShown = dragSession?.topZone == true,
                        )
                        if (dragTopZone != null) {
                            item(key = DROP_TOP_ZONE_KEY) {
                                TopOfListDropZone(isActive = displayedPlacement?.target == dragTopZone)
                            }
                        }
                        items(activeEntries, key = { it.key }) { entry ->
                            val isDragging = entry is ActiveHierarchyEntry.Item && entry.row.id == dragSourceId
                            DragRowPin(isDragging = isDragging)
                            Box(
                                modifier = Modifier
                                    .animateItem(
                                        placementSpec = tween(
                                            durationMillis = 250,
                                            easing = FastOutSlowInEasing,
                                        ),
                                    )
                                    .zIndex(if (isDragging) 1f else 0f),
                            ) {
                                when (entry) {
                                    is ActiveHierarchyEntry.Insertion -> {
                                        val target = entry.target
                                        if (itemDragInProgress && target is HierarchyDropTarget.TopLevelInsertion &&
                                            target.beforeParentRowId == null
                                        ) {
                                            EndOfListDropZone(isActive = displayedPlacement?.target == target)
                                        } else {
                                            HierarchyDropIndicator(target = target, isChild = entry.isChild)
                                        }
                                    }
                                    is ActiveHierarchyEntry.Item -> {
                                        val item = entry.row
                                        val isChild = entry.isChild
                                        val isDragHandlePressed = remember(entry.key) { mutableStateOf(false) }
                                        val rowColor by animateColorAsState(
                                            when {
                                                highlightedParentRowId == item.id ->
                                                    MaterialTheme.colorScheme.secondaryContainer
                                                isDragging -> MaterialTheme.colorScheme.surfaceVariant
                                                else -> MaterialTheme.colorScheme.surface
                                            },
                                            label = "item_drag_color",
                                        )
                                        val elevation by animateDpAsState(
                                            if (isDragging) 4.dp else 0.dp,
                                            label = "item_drag_elevation",
                                        )
                                        val rowIndex = renderedActiveRows.indexOfFirst { it.id == item.id }
                                        val precedingRow = renderedActiveRows.getOrNull(rowIndex - 1)
                                        val depthGesturesEnabled = hierarchyEditingEnabled && !itemDragInProgress
                                        Surface(
                                            // A translucent overlay keeps the highlighted destination
                                            // and insertion target visible under the moving row.
                                            modifier = Modifier
                                                .then(
                                                    if (isDragging) {
                                                        Modifier.onPlaced { sourceRowTop.floatValue = it.positionInRoot().y - listRootTop }
                                                    } else {
                                                        Modifier
                                                    },
                                                )
                                                .graphicsLayer {
                                                    alpha = if (isDragging) 0.9f else 1f
                                                    // The lifted row follows the finger; the list scrolls under it.
                                                    if (isDragging) {
                                                        val session = dragSession
                                                        if (session != null) {
                                                            translationY =
                                                                dragFingerY.floatValue - session.grabOffsetPx - sourceRowTop.floatValue
                                                        }
                                                    }
                                                },
                                            color = rowColor,
                                            shadowElevation = elevation,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .background(rowColor)
                                                    .then(if (isChild) Modifier.padding(start = 24.dp) else Modifier),
                                            ) {
                                                SwipeToChangeDepthRow(
                                                    handleGesturesEnabled = depthGesturesEnabled,
                                                    canMakeSubItem = depthGesturesEnabled &&
                                                        canMakeSubItemRow(renderedActiveRows, previewActiveGroups, item.id),
                                                    canMoveToTopLevel = depthGesturesEnabled &&
                                                        canMoveToTopLevelRow(previewActiveGroups, item.id),
                                                    onHandlePointerChanged = { isDragHandlePressed.value = it },
                                                    onMakeSubItem = {
                                                        precedingRow?.let {
                                                            viewModel.makeSubItem(
                                                                visibleRowIds = renderedActiveRows.map(ListItemEntity::id),
                                                                item = item,
                                                                precedingRow = it,
                                                            )
                                                        }
                                                    },
                                                    onMoveToTopLevel = {
                                                        viewModel.moveToTopLevel(
                                                            visibleRowIds = renderedActiveRows.map(ListItemEntity::id),
                                                            item = item,
                                                        )
                                                    },
                                                ) { handleGestureModifier ->
                                                    ListItemRow(
                                                        item = item,
                                                        isDragHandlePressed = isDragHandlePressed.value,
                                                        isMultiSelectMode = isItemMultiSelectMode,
                                                        isSelected = item.id in selectedItemIds,
                                                        interactionsEnabled = !isRemoteReadOnly,
                                                        showDragHandle = hierarchyEditingEnabled,
                                                        containerColor = rowColor,
                                                        showDisclosure = item.itemId in completeParentItemIds,
                                                        doneChildCount = displayedHierarchy.doneChildCounts[item.id] ?: 0,
                                                        isExpanded = item.itemId !in collapsedParentItemIds &&
                                                            item.id != groupDragSourceId,
                                                        onToggleExpanded = {
                                                            val collapse = item.itemId !in collapsedParentItemIds
                                                            viewModel.setParentCollapsed(
                                                                listId = listId,
                                                                parentItemId = item.itemId,
                                                                collapsed = collapse,
                                                                hiddenChildRowIds = if (collapse) {
                                                                    visibleChildRowIdsToHide(item.itemId)
                                                                } else {
                                                                    emptySet()
                                                                },
                                                            )
                                                        },
                                                        dragHandleModifier = if (hierarchyEditingEnabled) {
                                                            handleGestureModifier.hierarchyDragHandle(
                                                                rowKey = item.id,
                                                                onStart = { fingerRootY ->
                                                                    // One drag at a time: a second finger on another handle is refused.
                                                                    val rowTop = lazyListState.layoutInfo.visibleItemsInfo
                                                                        .firstOrNull { it.key == item.id }?.offset?.toFloat()
                                                                    if (dragSession != null || rowTop == null ||
                                                                        pendingPlacement != null ||
                                                                        viewModel.isHierarchyTransitionPending
                                                                    ) {
                                                                        false
                                                                    } else {
                                                                        val fingerY = fingerRootY - listRootTop
                                                                        dragFingerY.floatValue = fingerY
                                                                        dragSession = startHierarchyDrag(
                                                                            sourceRowId = item.id,
                                                                            baseline = HierarchyDragBaseline(
                                                                                visibleGroups = currentVisibleActiveGroups.value,
                                                                                completeGroups = currentCompleteActiveGroups.value,
                                                                                collapsedParentItemIds =
                                                                                    currentCollapsedParentItemIds.value,
                                                                            ),
                                                                            grabOffsetPx = fingerY - rowTop,
                                                                        )
                                                                        true
                                                                    }
                                                                },
                                                                onMove = { dragAmount -> dragFingerY.floatValue += dragAmount },
                                                                onEnd = { cancelled -> finishDrag(cancelled) },
                                                            )
                                                        } else Modifier,
                                                        depthAccessibilityActions = depthAccessibilityActions(
                                                            canMakeSubItem = depthGesturesEnabled &&
                                                                canMakeSubItemRow(renderedActiveRows, previewActiveGroups, item.id),
                                                            canMoveToTopLevel = depthGesturesEnabled &&
                                                                canMoveToTopLevelRow(previewActiveGroups, item.id),
                                                            onMakeSubItem = {
                                                                precedingRow?.let {
                                                                    viewModel.makeSubItem(
                                                                        visibleRowIds = renderedActiveRows.map(ListItemEntity::id),
                                                                        item = item,
                                                                        precedingRow = it,
                                                                    )
                                                                }
                                                            },
                                                            onMoveToTopLevel = {
                                                                viewModel.moveToTopLevel(
                                                                    visibleRowIds = renderedActiveRows.map(ListItemEntity::id),
                                                                    item = item,
                                                                )
                                                            },
                                                        ),
                                                        onToggle = { viewModel.toggleChecked(item) },
                                                        onEdit = { editingItem = item },
                                                        onToggleFavourite = { viewModel.toggleFavourite(item) },
                                                        onLongClick = { viewModel.enterItemMultiSelect(item.id) },
                                                        onSelectToggle = { viewModel.toggleItemSelection(item.id) },
                                                    )
                                                }
                                            }
                                        }
                                        HorizontalDivider(
                                            modifier = Modifier.padding(start = if (isChild) 88.dp else 64.dp),
                                        )
                                    }
                                }
                            }
                        }

                        // Completed section header
                        if (sortedCompleted.isNotEmpty()) {
                            item(key = "completed_header") {
                                ListItem(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { completedExpanded = !completedExpanded },
                                    headlineContent = {
                                        Text(
                                            "Completed (${sortedCompleted.size})",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                    trailingContent = {
                                        Icon(
                                            if (completedExpanded) Icons.Default.ExpandLess
                                            else Icons.Default.ExpandMore,
                                            contentDescription = if (completedExpanded) "Collapse" else "Expand",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                )
                                HorizontalDivider()
                            }
                        }

                        // Completed groups (collapsible); child rows retain their parent context.
                        if (completedExpanded) {
                            items(visibleCompletedGroups, key = { "done_group_${it.parent.id}" }) { group ->
                                ListItemRow(
                                    item = group.parent,
                                    isMultiSelectMode = isItemMultiSelectMode,
                                    isSelected = group.parent.id in selectedItemIds,
                                    interactionsEnabled = !isRemoteReadOnly,
                                    showDragHandle = false,
                                    showDisclosure = group.parent.itemId in completeParentItemIds,
                                    isExpanded = group.parent.itemId !in collapsedParentItemIds,
                                    onToggleExpanded = {
                                        val collapse =
                                            group.parent.itemId !in collapsedParentItemIds
                                        viewModel.setParentCollapsed(
                                            listId = listId,
                                            parentItemId = group.parent.itemId,
                                            collapsed = collapse,
                                            hiddenChildRowIds = if (collapse) {
                                                visibleChildRowIdsToHide(group.parent.itemId)
                                            } else {
                                                emptySet()
                                            },
                                        )
                                    },
                                    onToggle = { viewModel.toggleChecked(group.parent) },
                                    onEdit = { editingItem = group.parent },
                                    onToggleFavourite = { viewModel.toggleFavourite(group.parent) },
                                    onLongClick = { viewModel.enterItemMultiSelect(group.parent.id) },
                                    onSelectToggle = { viewModel.toggleItemSelection(group.parent.id) },
                                )
                                group.children.forEach { child ->
                                    // Same shape as the active list: the indent is painted with the
                                    // row colour so it cannot expose the background behind the row.
                                    Box(
                                        modifier = Modifier
                                            .background(ListItemDefaults.containerColor)
                                            .padding(start = 24.dp),
                                    ) {
                                        ListItemRow(
                                            item = child,
                                            isMultiSelectMode = isItemMultiSelectMode,
                                            isSelected = child.id in selectedItemIds,
                                            interactionsEnabled = !isRemoteReadOnly,
                                            showDragHandle = false,
                                            onToggle = { viewModel.toggleChecked(child) },
                                            onEdit = { editingItem = child },
                                            onToggleFavourite = { viewModel.toggleFavourite(child) },
                                            onLongClick = { viewModel.enterItemMultiSelect(child.id) },
                                            onSelectToggle = { viewModel.toggleItemSelection(child.id) },
                                        )
                                    }
                                }
                                HorizontalDivider(modifier = Modifier.padding(start = 56.dp))
                            }
                        }

                        item { Spacer(modifier = Modifier.height(88.dp)) } // FAB clearance
                    }
                    // Insertion line and label of the drag target (#2394 option B). Drawn over the list;
                    // it takes no pointer input, so touches still reach the rows beneath it.
                    val session = dragSession
                    HierarchyDropLineOverlay(
                        lazyListState = lazyListState,
                        fingerY = dragFingerY,
                        target = session?.placement?.target,
                        label = session?.placement?.target?.let { dropTargetLabel(it, session.baseline) },
                        hint = when {
                            session == null -> null
                            session.scrolling -> "Scrolling…"
                            session.disallowed -> "Can't drop here"
                            else -> null
                        },
                    )
                }
            }
        }
    }

    // ── Edit bottom sheet ────────────────────────────────────────────────────────────────────────
    editingItem?.let { editing ->
        // The live row, so the sheet shows current sub-items and checked state. Save persists only
        // text, due date, favourite, reminder and description; ticks are separate writes.
        val item = completeGroups.flatMap { listOf(it.parent) + it.children }
            .firstOrNull { it.id == editing.id } ?: editing
        val isSubItem = completeGroups.any { group -> group.children.any { it.id == item.id } }
        ItemDetailsSheet(
            item = item,
            title = "Edit item",
            primaryActionLabel = "Save",
            canAddSubItem = !isRemoteReadOnly && !isSubItem && !item.checked,
            onAddSubItem = {
                addSubItemParentId = item.itemId
                editingItem = null
                showAddDialog = true
            },
            subItems = completeGroups.firstOrNull { it.parent.id == item.id }?.children.orEmpty(),
            interactionsEnabled = !isRemoteReadOnly,
            onToggleSubItem = { viewModel.toggleChecked(it) },
            onOpenSubItem = { subItemInSheet = it },
            onSave = { updated ->
                viewModel.updateItem(updated)
                editingItem = null
                subItemInSheet = null
            },
            onDismiss = {
                editingItem = null
                subItemInSheet = null
            },
        )
        // Stacked over the parent sheet, so the parent's unsaved edits survive the detour.
        subItemInSheet?.let { child ->
            ItemDetailsSheet(
                item = completeGroups.flatMap { listOf(it.parent) + it.children }
                    .firstOrNull { it.id == child.id } ?: child,
                title = "Edit item",
                primaryActionLabel = "Save",
                canAddSubItem = false,
                onAddSubItem = {},
                interactionsEnabled = !isRemoteReadOnly,
                onSave = { updated ->
                    viewModel.updateItem(updated)
                    subItemInSheet = null
                },
                onDismiss = { subItemInSheet = null },
            )
        }
    }

    // ── Rename dialog ────────────────────────────────────────────────────────────────────────────
    if (showRenameDialog) {
        NameInputDialog(
            title = "Rename list",
            confirmLabel = "Save",
            initialValue = renameInitialValue,
            onConfirm = { newName ->
                viewModel.renameList(listId, newName)
                showRenameDialog = false
            },
            onDismiss = { showRenameDialog = false },
        )
    }

    // ── Add item details sheet ───────────────────────────────────────────────────────────────────
    if (showAddDialog) {
        val parentItemId = addSubItemParentId
        val newItemDraft = remember(listId) { ListItemEntity(listId = listId, text = "") }
        val quickEntryHintRetired by viewModel.quickEntryHintRetired.collectAsStateWithLifecycle()
        // Every add, including the batch's Enter-adds, goes through this one path.
        fun addDraft(created: ListItemEntity) {
            if (parentItemId == null) {
                viewModel.addItem(
                    listId = listId,
                    itemText = created.text,
                    description = created.description,
                    dueAt = created.dueAt,
                    isFavourite = created.isFavourite,
                    notificationTime = created.notificationTime,
                ) { createdItemId ->
                    pendingCreatedItemIds.add(createdItemId)
                }
            } else {
                viewModel.addSubItem(
                    listId = listId,
                    parentItemId = parentItemId,
                    itemText = created.text,
                    description = created.description,
                    dueAt = created.dueAt,
                    isFavourite = created.isFavourite,
                    notificationTime = created.notificationTime,
                ) { createdItemId ->
                    pendingCreatedItemIds.add(createdItemId)
                }
            }
        }
        ItemDetailsSheet(
            item = newItemDraft,
            title = if (parentItemId == null) "Add item" else "Add sub-item",
            primaryActionLabel = "Add",
            canAddSubItem = false,
            onAddSubItem = {},
            quickEntry = ItemQuickEntry(
                hintRetired = quickEntryHintRetired,
                onAddItems = { created, countsAsOccasion ->
                    created.forEach { addDraft(it) }
                    viewModel.recordQuickEntryAdd(countsAsOccasion)
                },
                onHintDismissed = viewModel::dismissQuickEntryHint,
            ),
            onSave = { created ->
                showAddDialog = false
                addSubItemParentId = null
                addDraft(created)
            },
            onDismiss = {
                showAddDialog = false
                addSubItemParentId = null
            },
        )
    }
    // ── Bulk delete dialog ───────────────────────────────────────────────────────────────────────
    if (showItemBulkDeleteDialog) {
        val count = selectedItemIds.size
        AlertDialog(
            onDismissRequest = { showItemBulkDeleteDialog = false },
            title = { Text("Delete $count item${if (count == 1) "" else "s"}?") },
            text = { Text("This will permanently delete the selected item${if (count == 1) "" else "s"}.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteSelectedItems()
                        showItemBulkDeleteDialog = false
                    },
                ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showItemBulkDeleteDialog = false }) { Text("Cancel") }
            },
        )
    }

    // ── Export shared list dialog (#1493) ────────────────────────────────────────────────────────
    if (showExportDialog) {
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = { Text("Export Jandal file?") },
            text = {
                Text(
                    "Jandal writes an encrypted package for this list that another Jandal app can " +
                        "import. The file carries its own key, so anyone you send it to can open and " +
                        "change the shared list.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showExportDialog = false
                        coroutineScope.launch {
                            runCatching { viewModel.exportPackageIntent(listId) }
                                .onSuccess {
                                    context.startActivity(Intent.createChooser(it, "Export Jandal file"))
                                }
                                .onFailure {
                                    snackbarHostState.showSnackbar("Could not export this list")
                                }
                        }
                    },
                ) { Text("Export") }
            },
            dismissButton = {
                TextButton(onClick = { showExportDialog = false }) { Text("Cancel") }
            },
        )
    }

}

/**
 * Explains why local content changes are unavailable for a bound Nextcloud list and offers the
 * explicit resolutions #1548 requires.
 *
 * Unsynced work that provider access stranded can be preserved as a local copy or discarded;
 * a read-only or removed share can be copied out proactively so the user keeps editing locally.
 */
@Composable
internal fun NextcloudAccessBanner(
    unsyncedChanges: Boolean,
    available: Boolean,
    onKeepLocalCopy: () -> Unit,
    onDiscardLocalChanges: () -> Unit,
    onSaveLocalCopy: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("nextcloud_list_access_banner"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = when {
                unsyncedChanges && !available ->
                    "Nextcloud access to this list was removed. Your local changes are not synced."
                unsyncedChanges ->
                    "This list became read-only in Nextcloud. Your local changes are not synced."
                !available -> "Nextcloud access to this list was removed."
                else -> "This Nextcloud list is read-only. Changes are unavailable."
            },
            color = MaterialTheme.colorScheme.onErrorContainer,
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (unsyncedChanges) {
                Button(
                    onClick = onKeepLocalCopy,
                    modifier = Modifier.testTag("nextcloud_list_keep_local_copy"),
                ) { Text("Keep as local copy") }
                OutlinedButton(
                    onClick = onDiscardLocalChanges,
                    modifier = Modifier.testTag("nextcloud_list_discard_local_changes"),
                ) { Text("Discard local changes") }
            } else {
                Button(
                    onClick = onSaveLocalCopy,
                    modifier = Modifier.testTag("nextcloud_list_save_local_copy"),
                ) { Text("Save as local copy") }
            }
        }
    }
}

/**
 * TalkBack equivalents of the horizontal depth swipes (#2394). They share the swipe's permission checks
 * and actions, so an assistive user reaches the same two moves a swipe makes.
 */
internal fun depthAccessibilityActions(
    canMakeSubItem: Boolean,
    canMoveToTopLevel: Boolean,
    onMakeSubItem: () -> Unit,
    onMoveToTopLevel: () -> Unit,
): List<CustomAccessibilityAction> = buildList {
    if (canMakeSubItem) add(CustomAccessibilityAction("Make sub-item") { onMakeSubItem(); true })
    if (canMoveToTopLevel) add(CustomAccessibilityAction("Move to top level") { onMoveToTopLevel(); true })
}

/**
 * The reveal behind a hierarchy depth gesture. It names the depth change and uses the neutral
 * secondary hierarchy treatment, so it cannot be mistaken for the archive/dismiss gesture.
 */
@Composable
internal fun HierarchySwipeReveal(indenting: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 20.dp)
            .testTag(if (indenting) "hierarchy_make_sub_item_reveal" else "hierarchy_move_to_top_level_reveal"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (indenting) Arrangement.Start else Arrangement.End,
    ) {
        Icon(
            imageVector = if (indenting) Icons.AutoMirrored.Filled.FormatIndentIncrease
            else Icons.AutoMirrored.Filled.FormatIndentDecrease,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = if (indenting) "Make sub-item" else "Move to top level",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

/** Horizontal distance a move-handle gesture must cover before it commits to a depth change. */
private val HANDLE_DEPTH_COMMIT_DISTANCE = 48.dp

/**
 * Owns every horizontal depth gesture for one row, whichever surface started it.
 *
 * The row body uses the Material [SwipeToDismissBox]; the leading move handle drives the same reveal
 * through [rememberDepthHandleGesture], so a gesture only ever has one owner and the feedback words
 * are identical.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SwipeToChangeDepthRow(
    handleGesturesEnabled: Boolean,
    canMakeSubItem: Boolean,
    canMoveToTopLevel: Boolean,
    onHandlePointerChanged: (Boolean) -> Unit,
    onMakeSubItem: () -> Unit,
    onMoveToTopLevel: () -> Unit,
    content: @Composable (handleGestureModifier: Modifier) -> Unit,
) {
    // The dismiss state is remembered for the row's lifetime, so the callbacks it captures would
    // otherwise stay frozen at first composition and a row could never change direction again.
    val makeSubItemAction by rememberUpdatedState(onMakeSubItem)
    val moveToTopLevelAction by rememberUpdatedState(onMoveToTopLevel)
    val makeSubItemEnabled by rememberUpdatedState(canMakeSubItem)
    val moveToTopLevelEnabled by rememberUpdatedState(canMoveToTopLevel)
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> if (makeSubItemEnabled) makeSubItemAction()
                SwipeToDismissBoxValue.EndToStart -> if (moveToTopLevelEnabled) moveToTopLevelAction()
                else -> Unit
            }
            false
        },
        // A hierarchy gesture is a nudge, not a full-width dismissal swipe.
        positionalThreshold = { distance -> distance * DEPTH_GESTURE_COMMIT_FRACTION },
    )

    // Live horizontal offset of a move-handle gesture, so the handle shows the same reveal while
    // the finger is still down instead of acting invisibly.
    var handleDragX by remember { mutableFloatStateOf(0f) }
    // A handle sits near the leading edge, so a fraction-of-row threshold is unreachable leftward.
    // The commit distance is a fixed nudge instead; the axis lock already stops accidental intent.
    val commitDistancePx = with(LocalDensity.current) { HANDLE_DEPTH_COMMIT_DISTANCE.toPx() }

    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = canMakeSubItem,
        enableDismissFromEndToStart = canMoveToTopLevel,
        backgroundContent = {
            HierarchySwipeReveal(
                indenting = handleDragX > 0f ||
                    state.dismissDirection == SwipeToDismissBoxValue.StartToEnd,
            )
        },
        content = {
            Box(
                modifier = Modifier.offset { IntOffset(handleDragX.roundToInt(), 0) },
            ) {
                val handleGesture = rememberDepthHandleGesture(
                    enabled = handleGesturesEnabled,
                    canMakeSubItem = canMakeSubItem,
                    canMoveToTopLevel = canMoveToTopLevel,
                    onHandlePointerChanged = onHandlePointerChanged,
                    onDelta = { delta -> handleDragX += delta },
                    onCommit = { permitted ->
                        handleDragX = 0f
                        when {
                            permitted > 0f && isDepthCommitReached(permitted, commitDistancePx) &&
                                makeSubItemEnabled -> makeSubItemAction()
                            permitted < 0f && isDepthCommitReached(permitted, commitDistancePx) &&
                                moveToTopLevelEnabled -> moveToTopLevelAction()
                        }
                    },
                )
                content(handleGesture)
            }
        },
    )
}

/** Keeps the lifted drag source composed while it is scrolled out of the visible window (#2394). */
@Composable
private fun DragRowPin(isDragging: Boolean) {
    val pinnableContainer = LocalPinnableContainer.current
    DisposableEffect(isDragging) {
        val handle = if (isDragging) pinnableContainer?.pin() else null
        onDispose { handle?.release() }
    }
}

/**
 * Vertical drag of a hierarchy row's handle (#2394). The start point is read in root coordinates
 * before the row lifts. Later moves add the pointer's deltas, so the lifted row's own transform
 * cannot feed back into the finger position.
 */
@Composable
internal fun Modifier.hierarchyDragHandle(
    rowKey: Long,
    onStart: (fingerRootY: Float) -> Boolean,
    onMove: (dragAmount: Float) -> Unit,
    onEnd: (cancelled: Boolean) -> Unit,
): Modifier {
    val currentOnStart by rememberUpdatedState(onStart)
    val currentOnMove by rememberUpdatedState(onMove)
    val currentOnEnd by rememberUpdatedState(onEnd)
    // Root coordinates of the handle, kept without state: only the drag start reads them.
    val handleRoot = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return this
        .onGloballyPositioned { handleRoot[0] = it }
        .pointerInput(rowKey) {
            var accepted = false
            var overSlopPending = false
            try {
                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        accepted = currentOnStart(handleRoot[0]?.localToRoot(offset)?.y ?: 0f)
                        overSlopPending = true
                    },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        if (accepted) {
                            // The first delta is the touch-slop overshoot the start point already includes.
                            if (overSlopPending) overSlopPending = false else currentOnMove(dragAmount)
                        }
                    },
                    onDragEnd = { if (accepted) { accepted = false; currentOnEnd(false) } },
                    onDragCancel = { if (accepted) { accepted = false; currentOnEnd(true) } },
                )
            } finally {
                // A gesture removed mid-drag (row gone, editing off) still ends its own drag.
                if (accepted) currentOnEnd(true)
            }
        }
}

/**
 * The insertion line and the chip of a drag (#2394). Both follow the live layout, so they scroll with
 * the list. A change of line glides over 80 ms from where the line was, and reduced motion snaps. A
 * hint chip (scrolling, can't drop) sits at the finger. Nothing here takes pointer input.
 */
@Composable
private fun HierarchyDropLineOverlay(
    lazyListState: LazyListState,
    fingerY: MutableFloatState,
    target: HierarchyDropTarget?,
    label: String?,
    hint: String?,
) {
    val lineKey = target?.lineKey()
    val lineAnchor = remember(lazyListState, target) {
        derivedStateOf { target?.let { lineAnchorOf(lazyListState, it) } }
    }
    val chipAnchor = remember(lazyListState, target) {
        derivedStateOf { target?.let { chipAnchorOf(lazyListState, it) } }
    }
    val hasLine by remember(lineAnchor) { derivedStateOf { lineAnchor.value != null } }
    // Last laid-out line anchor. A change of line glides from it; a line that was absent snaps.
    val lastLineAnchor = remember { FloatArray(1) { Float.NaN } }
    val reduceMotion = rememberReduceMotion()
    val glideFrom = remember(lineKey) { lastLineAnchor[0] }
    // Starts at the old line's offset during composition, so the new line is never drawn at its destination for a frame (L15).
    val glide = remember(lineKey) {
        Animatable(if (glideFrom.isNaN() || reduceMotion) 0f else glideFrom - (lineAnchor.value ?: glideFrom))
    }
    LaunchedEffect(lineKey) {
        if (lineAnchor.value == null) {
            lastLineAnchor[0] = Float.NaN
        } else if (glide.value != 0f) {
            glide.animateTo(0f, tween(durationMillis = 80))
        }
    }
    val chipHeight = 32.dp
    val fabClearance = 144.dp
    val indent = if (target is HierarchyDropTarget.ChildInsertion || target is HierarchyDropTarget.ParentRow) {
        72.dp
    } else {
        16.dp
    }
    Box(modifier = Modifier.fillMaxSize()) {
        if (hasLine) {
            Box(
                modifier = Modifier
                    .offset {
                        val y = lineAnchor.value ?: 0f
                        lastLineAnchor[0] = y
                        IntOffset(0, (y + glide.value - 1.5.dp.toPx()).roundToInt())
                    }
                    .padding(start = indent, end = 16.dp)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
        val chipText = label ?: hint
        if (chipText != null) {
            Box(
                modifier = Modifier
                    .offset {
                        val info = lazyListState.layoutInfo
                        val anchorY = chipAnchor.value ?: fingerY.floatValue
                        IntOffset(
                            indent.toPx().roundToInt(),
                            dropChipTop(
                                anchorY = anchorY,
                                viewportTop = info.viewportStartOffset.toFloat(),
                                viewportBottom = info.viewportEndOffset.toFloat() - fabClearance.toPx(),
                                chipHeightPx = chipHeight.toPx(),
                            ).roundToInt(),
                        )
                    }
                    .widthIn(max = 280.dp)
                    .heightIn(min = chipHeight)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.primary)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = chipText,
                    color = MaterialTheme.colorScheme.onPrimary,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Viewport Y of the insertion line for [target]; null while its own gap is off-screen. */
private fun lineAnchorOf(lazyListState: LazyListState, target: HierarchyDropTarget): Float? =
    dropLineY(target, gapCenterOf = { key -> visibleGapCenter(lazyListState, key) })

/** Viewport Y of the chip anchor for [target]: its gap, else the parent row's bottom edge. */
private fun chipAnchorOf(lazyListState: LazyListState, target: HierarchyDropTarget): Float? =
    dropChipY(
        target = target,
        gapCenterOf = { key -> visibleGapCenter(lazyListState, key) },
        rowBottomOf = { id ->
            lazyListState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.let { (it.offset + it.size).toFloat() }
        },
    )

private fun visibleGapCenter(lazyListState: LazyListState, key: String): Float? =
    lazyListState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.let { (it.offset + it.size / 2).toFloat() }

@Composable
private fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}

/**
 * Classifies a move-handle gesture by its dominant axis and takes ownership of it when the axis is
 * horizontal.
 *
 * Touch slop decides the intent, and it is locked for the rest of the gesture. A vertical intent
 * consumes nothing, so the drag handle underneath still receives the same events and starts the
 * row drag.
 *
 * The modifier itself never changes once composed. Enabling and disabling, and the callbacks, are
 * read through [rememberUpdatedState] so a drag that is already in flight cannot have its handle
 * removed from the modifier chain — that would cancel the reorder mid-gesture.
 */
@Composable
private fun rememberDepthHandleGesture(
    enabled: Boolean,
    canMakeSubItem: Boolean,
    canMoveToTopLevel: Boolean,
    onDelta: (Float) -> Unit,
    onCommit: (Float) -> Unit,
    onHandlePointerChanged: (Boolean) -> Unit,
): Modifier {
    val currentEnabled by rememberUpdatedState(enabled)
    val currentCanMakeSubItem by rememberUpdatedState(canMakeSubItem)
    val currentCanMoveToTopLevel by rememberUpdatedState(canMoveToTopLevel)
    val currentOnDelta by rememberUpdatedState(onDelta)
    val currentOnCommit by rememberUpdatedState(onCommit)
    val currentOnHandlePointerChanged by rememberUpdatedState(onHandlePointerChanged)
    return remember {
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                currentOnHandlePointerChanged(true)
                try {
                    var totalX = 0f
                    var totalY = 0f
                    // Cumulative displacement this row is permitted to show, so a reversal retracts.
                    var depthX = 0f
                    var axis = MoveAxis.Undecided
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || !change.pressed) break
                        val delta = change.position - change.previousPosition
                        totalX += delta.x
                        totalY += delta.y
                        if (axis == MoveAxis.Undecided) {
                            if (!currentEnabled) break
                            axis = moveAxisFor(totalX, totalY, viewConfiguration.touchSlop)
                        }
                        when (axis) {
                            MoveAxis.Horizontal -> {
                                val permitted = permittedDepthDisplacement(
                                    totalX,
                                    currentCanMakeSubItem,
                                    currentCanMoveToTopLevel,
                                )
                                if (permitted != depthX) {
                                    currentOnDelta(permitted - depthX)
                                    depthX = permitted
                                }
                                change.consume()
                            }
                            MoveAxis.Vertical -> {
                                break
                            }
                            MoveAxis.Undecided -> Unit
                        }
                    }
                    if (axis == MoveAxis.Horizontal && depthX != 0f) currentOnCommit(depthX)
                } finally {
                    currentOnHandlePointerChanged(false)
                }
            }
        }
    }
}

// ── Item row ─────────────────────────────────────────────────────────────────────────────────────


@Composable
internal fun HierarchyDisclosureButton(
    expanded: Boolean,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick) {
        Icon(
            imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            contentDescription = if (expanded) "Collapse sub-items" else "Expand sub-items",
        )
    }
}

@Composable
internal fun HierarchyDropIndicator(
    target: HierarchyDropTarget,
    isChild: Boolean,
) {
    // Fixed 6dp gap: the insertion line and its label are drawn by HierarchyDropLineOverlay, so the
    // rows never change height during a drag (#2394).
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .padding(start = if (isChild) 72.dp else 16.dp, end = 16.dp)
            .testTag(target.stableKey()),
    )
}

@Composable
internal fun EndOfListDropZone(isActive: Boolean) {
    DropZoneBox(
        isActive = isActive,
        label = "Move to end of list",
        tag = HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = null).stableKey(),
    )
}

/** The drag-only zone above the first gap (H5): drops at the top of the list. */
@Composable
internal fun TopOfListDropZone(isActive: Boolean) {
    DropZoneBox(isActive = isActive, label = "Move to top of list", tag = DROP_TOP_ZONE_KEY)
}

/** The first top-level gap, which the top zone resolves to while the list starts with one. */
internal fun topOfListTarget(entries: List<ActiveHierarchyEntry>): HierarchyDropTarget? =
    (entries.firstOrNull() as? ActiveHierarchyEntry.Insertion)?.takeIf { !it.isChild }?.target

@Composable
private fun DropZoneBox(isActive: Boolean, label: String, tag: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .padding(horizontal = 16.dp)
            .background(
                color = if (isActive) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                shape = RoundedCornerShape(8.dp),
            )
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (isActive) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ListItemRow(
    item: ListItemEntity,
    dragHandleModifier: Modifier = Modifier,
    isMultiSelectMode: Boolean = false,
    isSelected: Boolean = false,
    interactionsEnabled: Boolean = true,
    showDragHandle: Boolean = false,
    isDragHandlePressed: Boolean = false,
    /** Colour the row paints itself with; callers pass the animated drag/highlight colour. */
    containerColor: Color = ListItemDefaults.containerColor,
    showDisclosure: Boolean = false,
    /** Ticked sub-items hidden under this unticked parent; surfaced as a "N done" note. */
    doneChildCount: Int = 0,
    isExpanded: Boolean = true,
    onToggleExpanded: () -> Unit = {},
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onToggleFavourite: () -> Unit,
    onLongClick: () -> Unit = {},
    onSelectToggle: () -> Unit = {},
    depthAccessibilityActions: List<CustomAccessibilityAction> = emptyList(),
) {
    val descriptionUrls = remember(item.description) { findListItemUrls(item.description) }

    // An explicit Row rather than M3 ListItem: the ListItem slots add fixed 16.dp start, leading
    // and trailing padding on top of the mandatory 48.dp handle, checkbox and star targets, and
    // that reservation was squeezing the item text. Spacing here is one 8.dp step, all three
    // targets are untouched, and the text column takes every remaining pixel.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // The row paints itself, edge to edge, exactly as M3 ListItem did before this row was
            // laid out explicitly. Without it the always-composed SwipeToDismissBox background
            // (the "Make sub-item" / "Move to top level" reveal) shows through every idle row, and
            // a child indent applied outside the row would expose a strip of it too.
            .background(containerColor)
            .combinedClickable(
                enabled = interactionsEnabled,
                onClick = {
                    if (isMultiSelectMode) onSelectToggle() else onEdit()
                },
                // The handle's reorder recognizer owns its press; multi-select long-press remains on row content.
                onLongClick = if (isDragHandlePressed) {
                    null
                } else {
                    {
                        if (!isMultiSelectMode) onLongClick()
                    }
                },
            )
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showDragHandle) {
            // The handle owns its whole gesture surface, and it carries vertical reorder plus both
            // horizontal depth gestures, so it keeps a 48.dp target around the 24.dp icon.
            Box(
                modifier = dragHandleModifier.size(48.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    // A four-way icon, because the handle owns vertical reorder and the
                    // horizontal make-sub-item / move-to-top-level gestures.
                    Icons.Default.OpenWith,
                    contentDescription = "Move item",
                    modifier = Modifier.semantics { customActions = depthAccessibilityActions },
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // The checkbox keeps its full 48.dp target: the tick stays a comfortable tap away from
        // the handle and from the text.
        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            if (isMultiSelectMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { if (interactionsEnabled) onSelectToggle() },
                    enabled = interactionsEnabled,
                )
            } else {
                Checkbox(
                    checked = item.checked,
                    onCheckedChange = { if (interactionsEnabled) onToggle() },
                    enabled = interactionsEnabled,
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 8.dp),
        ) {
            ListItemText(
                text = item.text,
                style = if (item.checked) {
                    MaterialTheme.typography.bodyLarge.copy(
                        textDecoration = TextDecoration.LineThrough,
                    )
                } else {
                    MaterialTheme.typography.bodyLarge
                },
                color = if (item.checked) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurface,
                activateLinks = interactionsEnabled && !isMultiSelectMode,
                onClick = {
                    if (interactionsEnabled) {
                        if (isMultiSelectMode) onSelectToggle() else onEdit()
                    }
                },
                onLongClick = {
                    if (interactionsEnabled && !isMultiSelectMode) onLongClick()
                },
            )
            if (item.description.isNotEmpty()) {
                ListItemText(
                    text = item.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    activateLinks = interactionsEnabled && !isMultiSelectMode,
                    maxLines = 3,
                    onClick = {
                        if (interactionsEnabled) {
                            if (isMultiSelectMode) onSelectToggle() else onEdit()
                        }
                    },
                    onLongClick = {
                        if (interactionsEnabled && !isMultiSelectMode) onLongClick()
                    },
                )
                DescriptionUrlActions(
                    urls = descriptionUrls,
                    activateLinks = interactionsEnabled && !isMultiSelectMode,
                    compactMultipleLinksLabel = true,
                    onInactiveClick = { if (interactionsEnabled) onSelectToggle() },
                )
            }
            if (doneChildCount > 0 && !isMultiSelectMode) {
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clickable(
                            enabled = interactionsEnabled,
                            onClickLabel = "Show done sub-items",
                            onClick = onEdit,
                        ),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = "$doneChildCount done",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            val dueAtMs = item.dueAt
            if (dueAtMs != null) {
                val overdue = isOverdue(dueAtMs, item.checked)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.Event,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 2.dp),
                        tint = if (overdue) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = formatDueDate(dueAtMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (overdue) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    if (item.notificationTime != null) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            Icons.Default.Notifications,
                            contentDescription = "Notification set",
                            modifier = Modifier.padding(end = 2.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            Text(
                text = formatTimestamp(item),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        if (showDisclosure) {
            HierarchyDisclosureButton(
                expanded = isExpanded,
                onClick = onToggleExpanded,
            )
        }
        // The star is the entire trailing column, so the text keeps every remaining pixel and the
        // star never moves with the text length. Deletion stays in the long-press multi-select
        // toolbar. The 8.dp gap keeps the text about 20.dp clear of the star glyph while the star
        // itself keeps its full 48.dp target.
        if (isMultiSelectMode) {
            if (item.isFavourite) {
                Spacer(modifier = Modifier.width(8.dp))
                IconButton(onClick = {}, enabled = interactionsEnabled) {
                    Icon(
                        Icons.Default.Star,
                        contentDescription = "Favourited",
                        tint = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        } else {
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(onClick = onToggleFavourite, enabled = interactionsEnabled) {
                Icon(
                    imageVector = if (item.isFavourite) Icons.Default.Star
                    else Icons.Default.StarBorder,
                    contentDescription = if (item.isFavourite) "Unfavourite" else "Favourite",
                    tint = if (item.isFavourite) MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ── Shared item details bottom sheet ────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ItemDetailsSheet(
    item: ListItemEntity,
    title: String = "Edit item",
    primaryActionLabel: String = "Save",
    canAddSubItem: Boolean,
    onAddSubItem: () -> Unit,
    /** Complete child set of [item], unticked and ticked alike; empty for sub-items. */
    subItems: List<ListItemEntity> = emptyList(),
    interactionsEnabled: Boolean = true,
    onToggleSubItem: (ListItemEntity) -> Unit = {},
    onOpenSubItem: (ListItemEntity) -> Unit = {},
    /** Add-flow behaviour (single-line name, Enter-to-add, batch). Null for Edit, which is unchanged. */
    quickEntry: ItemQuickEntry? = null,
    onSave: (ListItemEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var text by remember(item.id) { mutableStateOf(item.text) }
    val descriptionState = remember(item.id) { TextFieldState(item.description) }
    val description by remember(descriptionState) { derivedStateOf { descriptionState.text.toString() } }
    // Cursor follow (#2932): the field no longer scrolls itself, so keep the caret above the keyboard.
    val descriptionBringIntoView = remember { BringIntoViewRequester() }
    var descriptionLayout by remember { mutableStateOf<(() -> TextLayoutResult?)?>(null) }
    var dueAt by remember(item.id) { mutableStateOf(item.dueAt) }
    var isFavourite by remember(item.id) { mutableStateOf(item.isFavourite) }
    var notificationTime by remember(item.id) { mutableStateOf(item.notificationTime) }
    var notifyEnabled by remember(item.id) { mutableStateOf(item.notificationTime != null) }
    var descriptionFocused by remember { mutableStateOf(false) }
    var doneExpanded by remember(item.id) { mutableStateOf(true) }
    val descriptionUrls = remember(description) { findListItemUrls(description) }
    val bodyScrollState = rememberScrollState()
    val openSubItems = subItems.filterNot { it.checked }
    val doneSubItems = subItems.filter { it.checked }
    val showSubItems = canAddSubItem || subItems.isNotEmpty()

    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    // Quick entry (add flow only): the name is single-line, Enter adds and keeps the sheet open.
    val quick = quickEntry
    var addedCount by remember(item.id) { mutableStateOf(0) }
    var hintDismissedHere by remember(item.id) { mutableStateOf(false) }
    var enterAddCounted by remember(item.id) { mutableStateOf(false) }
    var restoreNameFocus by remember { mutableStateOf(false) }
    var pastedCandidates by remember { mutableStateOf<List<String>?>(null) }
    val nameFocusRequester = remember { FocusRequester() }
    val hintVisible = quick != null && addedCount == 0 && text.isNotEmpty() &&
        !quick.hintRetired && !hintDismissedHere
    fun draft(): ListItemEntity = item.copy(
        text = text,
        description = descriptionState.text.toString(),
        dueAt = dueAt,
        isFavourite = isFavourite,
        notificationTime = if (notifyEnabled) notificationTime else null,
    )

    fun resetForNextItem(added: Int) {
        text = ""
        descriptionState.setTextAndPlaceCursorAtEnd("")
        dueAt = null
        notificationTime = null
        notifyEnabled = false
        isFavourite = false
        addedCount += added
        nameFocusRequester.requestFocus()
    }

    /** Keeps a pasted list as one name in the box; focus returns to it once the dialog closes. */
    fun keepPastedAsOne(candidates: List<String>) {
        text = candidates.joinToString(", ")
        pastedCandidates = null
        restoreNameFocus = true
    }

    /** Adds the typed item and keeps the sheet open. The sheet's first Enter-add counts toward hint retirement. */
    fun addAndNext(enterAdd: Boolean) {
        val entry = quick ?: return
        if (text.isBlank()) return
        val countsAsOccasion = enterAdd && !enterAddCounted
        if (countsAsOccasion) enterAddCounted = true
        entry.onAddItems(listOf(draft()), countsAsOccasion)
        resetForNextItem(added = 1)
    }

    /** Done, swipe and back in quick mode: add any leftover name, then close. */
    fun finishQuick() {
        if (text.isNotBlank()) onSave(draft()) else onDismiss()
    }

    ModalBottomSheet(
        onDismissRequest = { if (quick != null) finishQuick() else onDismiss() },
        sheetState = sheetState,
    ) {
        // The paste dialog takes focus; hand it back to the name box once the dialog has closed and the sheet
        // window is focused again, then raise the keyboard. Focus alone does not raise it: the box still
        // counts as focused, and a show request made while the dialog window holds input is lost.
        // Read inside the sheet content so the composition locals belong to the sheet's own window.
        val focusManager = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(pastedCandidates, windowFocused) {
            if (pastedCandidates == null && restoreNameFocus && windowFocused) {
                restoreNameFocus = false
                // Clear focus first: after the dialog the box still counts as focused, so a plain
                // requestFocus() is a no-op and the IME is not re-bound. Clearing, then requesting, starts a session.
                focusManager.clearFocus()
                nameFocusRequester.requestFocus()
                keyboard?.show()
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 24.dp),
        ) {
            // Header: title on the left, favourite star on the right. Applied on Save.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = { isFavourite = !isFavourite },
                    modifier = Modifier.testTag("list_item_details_favourite"),
                ) {
                    Icon(
                        imageVector = if (isFavourite) Icons.Default.Star else Icons.Default.StarBorder,
                        contentDescription = if (isFavourite) "Remove from favourites" else "Add to favourites",
                        tint = if (isFavourite) MaterialTheme.colorScheme.tertiary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Everything above the footer scrolls; Cancel and Save stay pinned below it.
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    // Leftover swipes at the body's ends stop here, so they cannot drag or dismiss the sheet (#2932).
                    .nestedScroll(ConsumeBodyOverscroll(bodyScrollState))
                    .verticalScroll(bodyScrollState),
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { newText ->
                        if (quick == null) {
                            text = newText
                        } else {
                            val lines = pastedNameLines(newText)
                            if (lines != null) {
                                pastedCandidates = lines
                            } else {
                                text = collapseNameLineBreaks(newText)
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(nameFocusRequester)
                        .testTag("list_item_details_title"),
                    label = { Text("Item") },
                    minLines = 1,
                    maxLines = if (quick == null) 6 else 1,
                    singleLine = quick != null,
                    keyboardOptions = if (quick == null) KeyboardOptions.Default
                    else KeyboardOptions.Default.copy(imeAction = ImeAction.Done),
                    keyboardActions = if (quick == null) KeyboardActions.Default
                    else KeyboardActions(onDone = { addAndNext(enterAdd = true) }),
                )
                if (quick != null) {
                    // One polite live region for the hint and the counter, so TalkBack announces the
                    // hint giving way to the first count.
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("list_item_details_quick_live"),
                    ) {
                        if (addedCount == 0) {
                            if (hintVisible) {
                                Spacer(modifier = Modifier.height(8.dp))
                                QuickEntryHintStrip(
                                    onDismiss = {
                                        hintDismissedHere = true
                                        quick.onHintDismissed()
                                    },
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.height(8.dp))
                            QuickEntryCounter(added = addedCount, descriptionFocused = descriptionFocused)
                        }
                    }
                }

                // Due date chip directly under the item field.
                Spacer(modifier = Modifier.height(8.dp))
                val dueAtMs = dueAt
                if (dueAtMs == null) {
                    AssistChip(
                        onClick = { showDatePicker = true },
                        label = { Text("Set due date") },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Event,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                    )
                } else {
                    val overdue = isOverdue(dueAtMs, item.checked)
                    val tint = if (overdue) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Row(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clickable { showDatePicker = true }
                                    .padding(start = 12.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Default.Event,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = tint,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = formatDueChip(dueAtMs),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = tint,
                                )
                            }
                            IconButton(onClick = {
                                dueAt = null
                                notificationTime = null
                                notifyEnabled = false
                            }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear due date")
                            }
                        }
                    }
                }

                // Notify me row (only when a due date is set)
                if (dueAt != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (notifyEnabled) Modifier.clickable { showTimePicker = true }
                                else Modifier
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (notifyEnabled) Icons.Default.Notifications
                            else Icons.Default.NotificationsNone,
                            contentDescription = null,
                            tint = if (notifyEnabled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Notify me",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (notifyEnabled && notificationTime != null) {
                                val notifTime = java.time.Instant.ofEpochMilli(notificationTime!!)
                                    .atZone(java.time.ZoneId.systemDefault())
                                    .toLocalTime()
                                Text(
                                    text = JandalDateTimeFormat.formatTime(notifTime, DateTimeDisplaySettings.current()),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Switch(
                            checked = notifyEnabled,
                            onCheckedChange = { enabled ->
                                notifyEnabled = enabled
                                if (enabled) {
                                    // Default: due-date day at 09:00 local
                                    val base = dueAt ?: System.currentTimeMillis()
                                    val localDate = Instant.ofEpochMilli(base)
                                        .atZone(ZoneId.systemDefault())
                                        .toLocalDate()
                                    notificationTime = localDate
                                        .atTime(9, 0)
                                        .atZone(ZoneId.systemDefault())
                                        .toInstant()
                                        .toEpochMilli()
                                    showTimePicker = true
                                } else {
                                    notificationTime = null
                                }
                            },
                        )
                    }
                }

                // Description collapses to one line until focused or filled.
                Spacer(modifier = Modifier.height(12.dp))
                val descriptionExpanded = descriptionFocused || description.isNotEmpty()
                // No inner scroll: a capped field would hand leftover swipes to the sheet (#2932).
                // The enclosing column scrolls the whole text instead.
                OutlinedTextField(
                    state = descriptionState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .bringIntoViewRequester(descriptionBringIntoView)
                        .onFocusChanged { descriptionFocused = it.isFocused }
                        .testTag("list_item_details_description"),
                    placeholder = { Text("Add a description") },
                    lineLimits = TextFieldLineLimits.MultiLine(
                        minHeightInLines = if (descriptionExpanded) 3 else 1,
                        maxHeightInLines = Int.MAX_VALUE,
                    ),
                    onTextLayout = { getLayout -> descriptionLayout = getLayout },
                )
                LaunchedEffect(descriptionState.selection, description, descriptionFocused) {
                    if (!descriptionFocused) return@LaunchedEffect
                    val layout = descriptionLayout?.invoke() ?: return@LaunchedEffect
                    val caret = descriptionState.selection.end.coerceIn(0, description.length)
                    descriptionBringIntoView.bringIntoView(layout.getCursorRect(caret))
                }
                DescriptionUrlActions(
                    urls = descriptionUrls,
                    activateLinks = true,
                )

                if (showSubItems) {
                    Spacer(modifier = Modifier.height(16.dp))
                    if (subItems.isNotEmpty()) {
                        Text(
                            text = "Sub-items · ${openSubItems.size} left",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        openSubItems.forEach { child ->
                            SubItemRow(
                                child = child,
                                enabled = interactionsEnabled,
                                onToggle = { onToggleSubItem(child) },
                                onOpen = { onOpenSubItem(child) },
                            )
                        }
                    }
                    if (canAddSubItem) {
                        TextButton(onClick = onAddSubItem) {
                            Icon(Icons.Default.Add, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Add sub-item")
                        }
                    }
                    if (doneSubItems.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable { doneExpanded = !doneExpanded },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Done · ${doneSubItems.size}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = if (doneExpanded) Icons.Default.ExpandLess
                                else Icons.Default.ExpandMore,
                                contentDescription = if (doneExpanded) "Collapse done sub-items"
                                else "Expand done sub-items",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (doneExpanded) {
                            doneSubItems.forEach { child ->
                                SubItemRow(
                                    child = child,
                                    enabled = interactionsEnabled,
                                    onToggle = { onToggleSubItem(child) },
                                    onOpen = { onOpenSubItem(child) },
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Save / Cancel stay pinned under the scrolling middle.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (quick != null && addedCount > 0) {
                    TextButton(
                        onClick = { finishQuick() },
                        modifier = Modifier.testTag("list_item_details_done"),
                    ) { Text("Done") }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        modifier = Modifier.testTag("list_item_details_add_next"),
                        onClick = { addAndNext(enterAdd = false) },
                        enabled = text.isNotBlank(),
                    ) { Text("Add & next") }
                } else {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("list_item_details_cancel"),
                    ) { Text("Cancel") }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        modifier = Modifier.testTag("list_item_details_save"),
                        onClick = { onSave(draft()) },
                        enabled = text.isNotBlank(),
                    ) { Text(primaryActionLabel) }
                }
            }

            // Navigation bar clearance
            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    // Pasted list in the name box: keep it as one item, or add each line as its own item.
    pastedCandidates?.let { candidates ->
        val canSplit = canSplitPaste(candidates)
        AlertDialog(
            onDismissRequest = { keepPastedAsOne(candidates) },
            title = { Text("Add as ${candidates.size} separate items?") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 240.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    candidates.take(QUICK_ENTRY_MAX_SPLIT_LINES).forEach {
                        Text(it, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (candidates.size > QUICK_ENTRY_MAX_SPLIT_LINES) {
                        Text(
                            "and ${candidates.size - QUICK_ENTRY_MAX_SPLIT_LINES} more",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if (!canSplit) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "Split works up to $QUICK_ENTRY_MAX_SPLIT_LINES lines. Keep as one, or trim the list.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { keepPastedAsOne(candidates) },
                    modifier = Modifier.testTag("list_item_details_paste_keep"),
                ) { Text("Keep as one") }
            },
            confirmButton = {
                Button(
                    onClick = {
                        // Each line keeps the star and due date only; description and reminder stay behind.
                        quick?.onAddItems(
                            candidates.map { entry ->
                                draft().copy(text = entry, description = "", notificationTime = null)
                            },
                            false,
                        )
                        pastedCandidates = null
                        resetForNextItem(added = candidates.size)
                        restoreNameFocus = true
                    },
                    enabled = canSplit,
                    modifier = Modifier.testTag("list_item_details_paste_split"),
                ) { Text("Split") }
            },
        )
    }

    // Date picker rendered as a separate dialog that floats over the bottom sheet
    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = dueAt?.let { localMs ->
                Instant.ofEpochMilli(localMs)
                    .atZone(ZoneId.systemDefault())
                    .toLocalDate()
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli()
            } ?: System.currentTimeMillis(),
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        dueAt = datePickerState.selectedDateMillis?.let { utcMs ->
                            Instant.ofEpochMilli(utcMs)
                                .atZone(ZoneOffset.UTC)
                                .toLocalDate()
                                .atStartOfDay(ZoneId.systemDefault())
                                .toInstant()
                                .toEpochMilli()
                        }
                        showDatePicker = false
                    },
                ) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text("Cancel") }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }

    // Time picker for notification time
    if (showTimePicker) {
        val initialTime = notificationTime?.let { epochMs ->
            Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).toLocalTime()
        } ?: LocalTime.of(9, 0)
        val timePickerState = rememberTimePickerState(
            initialHour = initialTime.hour,
            initialMinute = initialTime.minute,
            is24Hour = DateTimeDisplaySettings.current().twentyFourHour,
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            title = { Text("Set notification time") },
            text = {
                TimePicker(state = timePickerState)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val base = dueAt ?: System.currentTimeMillis()
                        val localDate = Instant.ofEpochMilli(base)
                            .atZone(ZoneId.systemDefault())
                            .toLocalDate()
                        notificationTime = localDate
                            .atTime(timePickerState.hour, timePickerState.minute)
                            .atZone(ZoneId.systemDefault())
                            .toInstant()
                            .toEpochMilli()
                        showTimePicker = false
                    },
                ) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = {
                    // If toggling on for the first time and dismissed, revert the switch
                    if (notificationTime == null) notifyEnabled = false
                    showTimePicker = false
                }) { Text("Cancel") }
            },
        )
    }
}

/** Tinted hint under the item box: explains Enter-to-add. The × retires it for good. */
@Composable
private fun QuickEntryHintStrip(onDismiss: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("list_item_details_quick_hint"),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardReturn,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = QUICK_ENTRY_HINT_TEXT,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("list_item_details_quick_hint_dismiss"),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss hint",
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}

/** Running count of items added in this sheet session. Spoken as words, never as the ↵ symbol. */
@Composable
private fun QuickEntryCounter(added: Int, descriptionFocused: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Default.CheckCircle,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = quickEntryCounterText(added, descriptionFocused),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .testTag("list_item_details_quick_counter")
                .semantics {
                    contentDescription = quickEntryCounterSpokenText(added, descriptionFocused)
                    // The counter changes as a property of this node, so TalkBack needs the live region here too.
                    liveRegion = LiveRegionMode.Polite
                }
        )
    }
}

/**
 * Keeps leftover swipes at a scrolled body's ends from reaching the ModalBottomSheet, whose drag would close it and lose
 * unsaved edits (#2932). A body that fits (no scroll range) consumes nothing, so dragging it still closes the sheet.
 */
private class ConsumeBodyOverscroll(private val scrollState: ScrollState) : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && scrollState.maxValue > 0) available else Offset.Zero

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        if (scrollState.maxValue > 0) available else Velocity.Zero
}
