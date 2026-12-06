package com.kernel.ai.feature.settings

import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.lists.EffectiveHierarchyGroup
import com.kernel.ai.core.memory.lists.EffectiveHierarchyProjection
import com.kernel.ai.core.memory.lists.ListLifecycle
import com.kernel.ai.core.memory.lists.OrderKey
import com.kernel.ai.core.memory.lists.VersionStamp

/**
 * Hierarchy editing is offered whenever the visible projection is complete enough to derive
 * placement from it: the full All-items view, no search, and not multi-select.
 *
 * The current item sort is deliberately not part of this. Handles and gestures stay available
 * under automatic sorts, and the first interaction materialises the visible order as the Manual
 * baseline before applying itself.
 */
internal fun isHierarchyEditingEnabled(
    itemFilter: ItemFilter,
    searchQuery: String,
    isMultiSelectMode: Boolean,
): Boolean = itemFilter == ItemFilter.ALL &&
    searchQuery.isBlank() &&
    !isMultiSelectMode

/** The row that owns [rowId]: itself when top-level, otherwise its effective parent. */
internal fun owningRowId(
    groups: List<EffectiveHierarchyGroup<ListItemEntity>>,
    rowId: Long,
): Long? = if (groups.any { it.parent.id == rowId }) {
    rowId
} else {
    groups.firstOrNull { group -> group.children.any { it.id == rowId } }?.parent?.id
}

/**
 * True when [rowId] can be made a sub-item: an effective top-level row with another group directly
 * above it in the visible projection.
 *
 * A row that already has children is eligible too. It moves as its whole group and is flattened
 * beneath the destination, so the two-level invariant is preserved instead of blocking the gesture.
 */
internal fun canMakeSubItemRow(
    rows: List<ListItemEntity>,
    groups: List<EffectiveHierarchyGroup<ListItemEntity>>,
    rowId: Long,
): Boolean {
    val index = rows.indexOfFirst { it.id == rowId }
    if (index <= 0) return false
    return owningRowId(groups, rowId) == rowId
}

/** True when [rowId] is an effective child and can therefore move to top level. */
internal fun canMoveToTopLevelRow(
    groups: List<EffectiveHierarchyGroup<ListItemEntity>>,
    rowId: Long,
): Boolean = groups.any { group -> group.children.any { it.id == rowId } }

/** Ids selected by a Select All action over the rows the user can currently see. */
internal fun visibleSelectableItemIds(
    activeRows: List<ListItemEntity>,
    completedRows: List<ListItemEntity>,
    completedExpanded: Boolean,
): List<Long> = activeRows.map(ListItemEntity::id) +
    if (completedExpanded) completedRows.map(ListItemEntity::id) else emptyList()

/**
 * Explicit drag destinations. Parent rows append as the last child; insertion indicators address
 * exact sibling gaps and never infer hierarchy from an invisible hover band.
 */
internal sealed interface HierarchyDropTarget {
    data class TopLevelInsertion(val beforeParentRowId: Long?) : HierarchyDropTarget
    data class ChildInsertion(val parentRowId: Long, val beforeChildRowId: Long?) : HierarchyDropTarget
    data class ParentRow(val parentRowId: Long) : HierarchyDropTarget
}

/** Complete, shared preview-and-commit result for one active hierarchy drag. */
internal data class PendingHierarchyPlacement(
    val draggedRowId: Long,
    val target: HierarchyDropTarget,
    /**
     * Effective destination parent to persist. Automatic materialisation uses [reparents] to
     * preserve suppressed requests.
     */
    val parentItemId: String?,
    val lowerOrderKey: String?,
    val upperOrderKey: String?,
    val reparents: Boolean,
    val changed: Boolean,
    /** Full effective hierarchy after placement, including children hidden by collapse. */
    val resultGroups: List<EffectiveHierarchyGroup<ListItemEntity>>,
)

/** Derives the authoritative two-level groups from the complete active item set. */
internal fun completeEffectiveGroups(
    items: Collection<ListItemEntity>,
): List<EffectiveHierarchyGroup<ListItemEntity>> = EffectiveHierarchyProjection.derive(
    items,
    itemId = ListItemEntity::itemId,
    parentItemId = ListItemEntity::parentItemId,
    orderKey = ListItemEntity::orderKey,
    placementStamp = { VersionStamp(it.placementLogicalClock, it.placementStampActorId) },
    active = { it.lifecycle == ListLifecycle.ACTIVE.name },
)

/**
 * Hides only child rows of saved collapsed groups. A nonblank search projection already contains
 * matching children, so retaining those groups here reveals search results without changing prefs.
 */
internal fun visibleHierarchyGroups(
    groups: List<EffectiveHierarchyGroup<ListItemEntity>>,
    collapsedParentItemIds: Set<String>,
    searchQuery: String,
    previewedChildRowId: Long? = null,
): List<EffectiveHierarchyGroup<ListItemEntity>> = groups.map { group ->
    if (searchQuery.isBlank() && group.parent.itemId in collapsedParentItemIds) {
        group.copy(children = group.children.filter { it.id == previewedChildRowId })
    } else {
        group
    }
}

/**
 * Builds the visible projection for a pending placement. Keep its dragged child visible even when
 * the destination parent is collapsed, so the active row remains present during the drag.
 */
internal fun hierarchyGroupsForDragPreview(
    placement: PendingHierarchyPlacement?,
    visibleGroups: List<EffectiveHierarchyGroup<ListItemEntity>>,
    collapsedParentItemIds: Set<String>,
    searchQuery: String,
): List<EffectiveHierarchyGroup<ListItemEntity>> = visibleHierarchyGroups(
    groups = placement?.resultGroups?.map { group ->
        // Ticked sub-items trail the visible children in the drop model; they never render in the preview.
        group.copy(children = group.children.filterNot { it.checked })
    } ?: visibleGroups,
    collapsedParentItemIds = collapsedParentItemIds,
    searchQuery = searchQuery,
    previewedChildRowId = placement?.draggedRowId,
)

/**
 * Renders a dragged group with children collapsed for the whole drag, so its first swap travels the
 * same distance as a collapsed group. The saved collapse state is untouched: after the drop the group
 * shows its own expanded or collapsed state again.
 */
internal fun hierarchyGroupsWithDragSourceCollapsed(
    groups: List<EffectiveHierarchyGroup<ListItemEntity>>,
    groupDragSourceId: Long?,
): List<EffectiveHierarchyGroup<ListItemEntity>> {
    if (groupDragSourceId == null) return groups
    return groups.map { group ->
        if (group.parent.id == groupDragSourceId) group.copy(children = emptyList()) else group
    }
}

/** Parent row to highlight as the active drop's destination, if it is a child placement. */
internal fun hierarchyDropTargetHighlightParentRowId(
    placement: PendingHierarchyPlacement?,
): Long? = placement?.let { pending ->
    when (val target = pending.target) {
        is HierarchyDropTarget.ParentRow -> target.parentRowId
        is HierarchyDropTarget.ChildInsertion ->
            target.parentRowId.takeIf { pending.reparents }
        is HierarchyDropTarget.TopLevelInsertion -> null
    }
}

/** Index after the last visible (unticked) child; ticked sub-items trail it and stay hidden. */
private fun List<ListItemEntity>.visibleEndIndex(): Int = indexOfLast { !it.checked } + 1

/** Smallest sibling order key strictly above [lower], or null when no sibling sits above it. */
private fun nextOrderKeyAfter(lower: String?, siblings: List<ListItemEntity>): String? = siblings
    .map(ListItemEntity::orderKey)
    .filter { lower == null || OrderKey.compare(it, lower) > 0 }
    .minWithOrNull(Comparator { left, right -> OrderKey.compare(left, right) })

/**
 * True when every open parent has the same unticked children, in the same order, in the persisted
 * data and in the committed drop. Ticked children are excluded: the drop lists them after the open
 * ones, but they keep their stored position, so comparing them would never settle.
 */
internal fun hierarchyPlacementSettled(
    persisted: List<EffectiveHierarchyGroup<ListItemEntity>>,
    committed: List<EffectiveHierarchyGroup<ListItemEntity>>,
): Boolean = openChildShape(persisted) == openChildShape(committed)

private fun openChildShape(groups: List<EffectiveHierarchyGroup<ListItemEntity>>) = groups
    .filterNot { it.parent.checked }
    .map { group -> group.parent.id to group.children.filterNot { it.checked }.map(ListItemEntity::id) }

/** Outcome of resolving one drop target against the drag baseline. */
internal sealed interface HierarchyPlacementResult {
    data class Placed(val placement: PendingHierarchyPlacement) : HierarchyPlacementResult

    /**
     * The drag is back at its starting position: a single row at its origin, or a group whose order
     * is unchanged. Its preview clears and no indicator shows.
     */
    data object Original : HierarchyPlacementResult

    /** The target cannot take the row. A group drag keeps its current preview for this. */
    data object Disallowed : HierarchyPlacementResult
}

/**
 * Resolves [target] for [draggedRowId] against the drag baseline.
 *
 * A row with children moves as its whole group, so it only takes top-level gaps. A parent row maps
 * to the gap before that group when it sits above the source in [previewGroups] (the current
 * preview order, or the baseline when there is none), and after it when below. For such a group,
 * the source's own rows and every child gap are [HierarchyPlacementResult.Disallowed], except the
 * gaps of the origin anchor (the parent directly above the source's original slot), which return
 * [HierarchyPlacementResult.Original]. Deciding direction from the preview is what lets dragging
 * back restore the earlier order.
 */
internal fun hierarchyPlacementResult(
    completeGroups: List<EffectiveHierarchyGroup<ListItemEntity>>,
    visibleGroups: List<EffectiveHierarchyGroup<ListItemEntity>>,
    collapsedParentItemIds: Set<String>,
    draggedRowId: Long,
    target: HierarchyDropTarget,
    previewGroups: List<EffectiveHierarchyGroup<ListItemEntity>>? = null,
): HierarchyPlacementResult {
    if (completeGroups.isEmpty() || visibleGroups.isEmpty()) return HierarchyPlacementResult.Disallowed
    val completeByParent = completeGroups.associateBy { it.parent.id }
    if (visibleGroups.map { it.parent.id }.toSet() != completeByParent.keys) {
        return HierarchyPlacementResult.Disallowed
    }
    val visibleIds = visibleGroups.flatMap { listOf(it.parent.id) + it.children.map(ListItemEntity::id) }
    if (draggedRowId !in visibleIds) return HierarchyPlacementResult.Disallowed
    val baseline = visibleGroups.map { visible ->
        val complete = completeByParent[visible.parent.id] ?: return HierarchyPlacementResult.Disallowed
        val children = if (visible.parent.itemId in collapsedParentItemIds) {
            complete.children
        } else {
            // Ticked sub-items are hidden from the active list but trail the visible children,
            // so a drop at the end of the group lands before them.
            visible.children + complete.children.filter { child -> visible.children.none { it.id == child.id } }
        }
        if (children.any { child -> complete.children.none { it.id == child.id } }) {
            return HierarchyPlacementResult.Disallowed
        }
        complete.copy(parent = visible.parent, children = children)
    }

    val sourceGroupIndex = baseline.indexOfFirst { it.parent.id == draggedRowId }
    val sourceChildGroupIndex = if (sourceGroupIndex < 0) {
        baseline.indexOfFirst { group -> group.children.any { it.id == draggedRowId } }
    } else {
        -1
    }
    val sourceItem = when {
        sourceGroupIndex >= 0 -> baseline[sourceGroupIndex].parent
        sourceChildGroupIndex >= 0 ->
            baseline[sourceChildGroupIndex].children.first { it.id == draggedRowId }
        else -> return HierarchyPlacementResult.Disallowed
    }
    val sourceGroup = baseline.getOrNull(sourceGroupIndex)
    val sourceHasChildren = sourceGroup?.children?.isNotEmpty() == true
    val currentParentItemId = baseline.getOrNull(sourceChildGroupIndex)?.parent?.itemId
    // The row directly above the source's original slot. Its gaps are where a group drag returns
    // to its origin, so they resolve to Original rather than holding a preview that has moved away.
    val originAnchorParentId = baseline.getOrNull(sourceGroupIndex - 1)?.parent?.id

    fun groupsWithoutSource(): MutableList<EffectiveHierarchyGroup<ListItemEntity>> {
        val result = baseline.toMutableList()
        if (sourceGroupIndex >= 0) {
            result.removeAt(sourceGroupIndex)
        } else {
            val source = result[sourceChildGroupIndex]
            result[sourceChildGroupIndex] = source.copy(
                children = source.children.filterNot { it.id == draggedRowId },
            )
        }
        return result
    }

    fun placement(
        placementTarget: HierarchyDropTarget,
        result: List<EffectiveHierarchyGroup<ListItemEntity>>,
        parent: String?,
        lower: String?,
        upper: String?,
    ): PendingHierarchyPlacement {
        val reparents = currentParentItemId != parent
        val unchanged = baseline.size == result.size && baseline.zip(result).all { (before, after) ->
            before.parent.id == after.parent.id &&
                before.children.map(ListItemEntity::id) == after.children.map(ListItemEntity::id)
        }
        return PendingHierarchyPlacement(
            draggedRowId = draggedRowId,
            target = placementTarget,
            parentItemId = parent,
            lowerOrderKey = lower,
            upperOrderKey = upper,
            reparents = reparents,
            changed = !unchanged,
            resultGroups = result,
        )
    }

    fun topLevelPlacement(topLevel: HierarchyDropTarget.TopLevelInsertion): HierarchyPlacementResult {
        val beforeParentRowId = topLevel.beforeParentRowId
        if (beforeParentRowId == draggedRowId) {
            return if (sourceHasChildren) HierarchyPlacementResult.Disallowed else HierarchyPlacementResult.Original
        }
        val result = groupsWithoutSource()
        val insertAt = beforeParentRowId?.let { parentId ->
            result.indexOfFirst { it.parent.id == parentId }.takeIf { it >= 0 }
                ?: return HierarchyPlacementResult.Disallowed
        } ?: result.size
        val movedGroup = sourceGroup ?: EffectiveHierarchyGroup(sourceItem, emptyList())
        result.add(insertAt, movedGroup)
        // A group drag placing itself from the origin anchor's gap into the order it already previews is
        // the active gap stalling it at the origin. Clear the preview so the stored order shows.
        // Guards a one-frame-stale enabled set: after a swap the enabled entries can lag a frame, so a
        // hit on the origin anchor may still arrive here. Otherwise the UI cannot reach this rule.
        if (sourceHasChildren && previewGroups != null && originAnchorParentId != null &&
            beforeParentRowId == originAnchorParentId &&
            result.map { it.parent.id } == previewGroups.map { it.parent.id }
        ) {
            return HierarchyPlacementResult.Original
        }
        // A group whose parent order is unchanged is back at its origin: clear the preview.
        if (sourceHasChildren && result.map { it.parent.id } == baseline.map { it.parent.id }) {
            return HierarchyPlacementResult.Original
        }
        val lower = result.getOrNull(insertAt - 1)?.parent?.orderKey
        val upper = result.getOrNull(insertAt + 1)?.parent?.orderKey
        return HierarchyPlacementResult.Placed(
            placement(topLevel, result, parent = null, lower = lower, upper = upper),
        )
    }

    return when (target) {
        is HierarchyDropTarget.TopLevelInsertion -> topLevelPlacement(target)

        is HierarchyDropTarget.ChildInsertion,
        is HierarchyDropTarget.ParentRow -> {
            val parentRowId = when (target) {
                is HierarchyDropTarget.ChildInsertion -> target.parentRowId
                is HierarchyDropTarget.ParentRow -> target.parentRowId
                else -> error("Unreachable drop target")
            }
            if (sourceHasChildren) {
                // Same one-frame-stale guard as the origin rule above: a child gap of the origin anchor
                // can stay enabled for a frame after the drag starts. Otherwise unreachable during a drag.
                if (target is HierarchyDropTarget.ChildInsertion && parentRowId == originAnchorParentId) {
                    return HierarchyPlacementResult.Original
                }
                if (target is HierarchyDropTarget.ChildInsertion || parentRowId == draggedRowId) {
                    return HierarchyPlacementResult.Disallowed
                }
                val order = previewGroups ?: baseline
                val sourceIndex = order.indexOfFirst { it.parent.id == draggedRowId }
                val parentIndex = order.indexOfFirst { it.parent.id == parentRowId }
                if (sourceIndex < 0 || parentIndex < 0) return HierarchyPlacementResult.Disallowed
                val beforeParentRowId = if (parentIndex < sourceIndex) {
                    parentRowId
                } else {
                    order.getOrNull(parentIndex + 1)?.parent?.id
                }
                return topLevelPlacement(HierarchyDropTarget.TopLevelInsertion(beforeParentRowId))
            }
            if (parentRowId == draggedRowId) return HierarchyPlacementResult.Original
            val destination = baseline.firstOrNull { it.parent.id == parentRowId }
                ?: return HierarchyPlacementResult.Disallowed
            val result = groupsWithoutSource()
            val destinationIndex = result.indexOfFirst { it.parent.id == parentRowId }
            if (destinationIndex < 0) return HierarchyPlacementResult.Disallowed
            val children = result[destinationIndex].children.toMutableList()
            val insertAt = when (target) {
                is HierarchyDropTarget.ParentRow -> children.visibleEndIndex()
                is HierarchyDropTarget.ChildInsertion -> target.beforeChildRowId?.let { childId ->
                    if (childId == draggedRowId) return HierarchyPlacementResult.Original
                    children.indexOfFirst { it.id == childId }.takeIf { it >= 0 }
                        ?: return HierarchyPlacementResult.Disallowed
                } ?: children.visibleEndIndex()
                else -> error("Unreachable drop target")
            }
            val lower = children.getOrNull(insertAt - 1)?.orderKey
            val upper = nextOrderKeyAfter(lower, children)
            children.add(insertAt, sourceItem)
            result[destinationIndex] = result[destinationIndex].copy(children = children)
            HierarchyPlacementResult.Placed(
                placement(target, result, parent = destination.parent.itemId, lower = lower, upper = upper),
            )
        }
    }
}

/**
 * Preview after one hover of a drag. A group drag keeps its current preview for any target it cannot
 * take, including a missing target and its own rows, so the reorder library's re-hit-test cannot
 * flip the list back and forth. A single-row drag clears its preview on those targets, as before.
 */
internal fun nextHierarchyDragPreview(
    current: PendingHierarchyPlacement?,
    completeGroups: List<EffectiveHierarchyGroup<ListItemEntity>>,
    visibleGroups: List<EffectiveHierarchyGroup<ListItemEntity>>,
    collapsedParentItemIds: Set<String>,
    draggedRowId: Long,
    target: HierarchyDropTarget?,
): PendingHierarchyPlacement? {
    val isGroupDrag = completeGroups.any { it.parent.id == draggedRowId && it.children.isNotEmpty() }
    val keepCurrent = if (isGroupDrag) current else null
    if (target == null) return keepCurrent
    return when (
        val result = hierarchyPlacementResult(
            completeGroups = completeGroups,
            visibleGroups = visibleGroups,
            collapsedParentItemIds = collapsedParentItemIds,
            draggedRowId = draggedRowId,
            target = target,
            previewGroups = current?.resultGroups,
        )
    ) {
        is HierarchyPlacementResult.Placed -> result.placement
        HierarchyPlacementResult.Original -> null
        HierarchyPlacementResult.Disallowed -> keepCurrent
    }
}

/**
 * Whether an active-list entry stays a drop target while a drag runs.
 *
 * The reorder library hit-tests only enabled items, in list order. During a group drag, the gaps
 * that cannot move the group (its own top gap, the top gap below it, and every child-level gap)
 * would catch the dragged row before the next parent row, so a one-row move would snap back. The
 * group's own row and the parent rows stay enabled, so every move is still reached through one of
 * them.
 *
 * During a single top-level row drag, the last top-level row's trailing child gap and its parent row
 * are disabled only while the dragged row is itself the last preview row, because they are then the
 * dragged row's own gaps. Above the last parent they stay targets, so a row released on them becomes
 * that parent's last sub-item. A row released below them reaches the end-of-list target.
 *
 * @param groupDragSourceId the dragged row when it is a group with children, otherwise null.
 * @param insertionTarget the target of an insertion entry, or null for an item entry.
 * @param isChildRow true for a child row entry.
 * @param singleRowDragSourceId the dragged row when it is a top-level row without children, otherwise null.
 * @param rowDropTarget the drop target of an item entry (its parent row), or null for an insertion entry.
 */
internal fun isActiveEntryEnabledForDrag(
    groupDragSourceId: Long?,
    previewGroups: List<EffectiveHierarchyGroup<ListItemEntity>>,
    isChildRow: Boolean,
    insertionTarget: HierarchyDropTarget?,
    singleRowDragSourceId: Long? = null,
    rowDropTarget: HierarchyDropTarget? = null,
): Boolean {
    if (groupDragSourceId == null) {
        if (singleRowDragSourceId == null) return true
        // A single row nested under group G: the top-level gap directly above G would un-nest it, and
        // hovering G's row would nest it again, so the two alternate. Keep that gap disabled.
        val nestedUnder = previewGroups.firstOrNull { group ->
            group.children.any { it.id == singleRowDragSourceId }
        }?.parent?.id
        if (nestedUnder != null &&
            (insertionTarget as? HierarchyDropTarget.TopLevelInsertion)?.beforeParentRowId == nestedUnder
        ) {
            return false
        }
        val lastParentId = previewGroups.lastOrNull()?.parent?.id ?: return true
        if (lastParentId != singleRowDragSourceId) return true
        val isLastTrailingGap = when (val target = insertionTarget ?: rowDropTarget) {
            is HierarchyDropTarget.ChildInsertion ->
                target.parentRowId == lastParentId && target.beforeChildRowId == null
            is HierarchyDropTarget.ParentRow -> target.parentRowId == lastParentId
            is HierarchyDropTarget.TopLevelInsertion, null -> false
        }
        return !isLastTrailingGap
    }
    val sourceIndex = previewGroups.indexOfFirst { it.parent.id == groupDragSourceId }
    if (sourceIndex < 0) return true
    val target = insertionTarget ?: return !isChildRow
    return when (target) {
        is HierarchyDropTarget.TopLevelInsertion ->
            target.beforeParentRowId != groupDragSourceId &&
                target.beforeParentRowId != previewGroups.getOrNull(sourceIndex + 1)?.parent?.id
        is HierarchyDropTarget.ChildInsertion,
        is HierarchyDropTarget.ParentRow -> false
    }
}

/** Locked intent of a move-handle gesture once touch slop has been crossed. */
internal enum class MoveAxis { Undecided, Vertical, Horizontal }

/**
 * Classifies a move-handle gesture by its dominant axis.
 *
 * Returns [MoveAxis.Undecided] until the gesture passes [touchSlop], so the intent is only locked
 * once the user has actually moved, and never switches afterwards for that gesture.
 */
internal fun moveAxisFor(totalX: Float, totalY: Float, touchSlop: Float): MoveAxis = when {
    maxOf(kotlin.math.abs(totalX), kotlin.math.abs(totalY)) < touchSlop -> MoveAxis.Undecided
    kotlin.math.abs(totalX) > kotlin.math.abs(totalY) -> MoveAxis.Horizontal
    else -> MoveAxis.Vertical
}

/** Horizontal distance a handle gesture must cover before it commits to a depth change. */
internal const val DEPTH_GESTURE_COMMIT_FRACTION = 0.25f

/**
 * The cumulative horizontal displacement a move-handle gesture is allowed to show.
 *
 * Feedback must never advertise an action the row cannot perform: the first effective top-level row
 * has no group above it, and a row that is not an effective child cannot move to top level. The
 * returned value is the *cumulative* permitted displacement rather than a sum of filtered deltas,
 * so reversing an eligible gesture retracts the feedback towards the origin even though the
 * opposite direction is ineligible.
 */
internal fun permittedDepthDisplacement(
    totalX: Float,
    canMakeSubItem: Boolean,
    canMoveToTopLevel: Boolean,
): Float = when {
    totalX > 0f && canMakeSubItem -> totalX
    totalX < 0f && canMoveToTopLevel -> totalX
    else -> 0f
}

/** True when a permitted cumulative displacement is far enough to commit its depth change. */
internal fun isDepthCommitReached(permittedDepthX: Float, commitDistancePx: Float): Boolean =
    kotlin.math.abs(permittedDepthX) >= commitDistancePx
