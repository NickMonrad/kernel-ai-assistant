package com.kernel.ai.feature.settings

import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.lists.EffectiveHierarchyGroup
import kotlin.math.abs

/**
 * Own drag controller for the list items screen (#2394). It replaces the reorderable library there.
 *
 * Rows never move while a drag runs. The layout is the static pre-drag projection, and the drop
 * target is a pure function of the finger's viewport Y over that layout. A frame loop re-resolves the
 * target every frame, so autoscroll and hover do not depend on pointer events. Release commits
 * exactly the placement the UI highlights.
 */

/** Frozen at drag start. Layout and placement are resolved against this, never a preview. */
internal data class HierarchyDragBaseline(
    val visibleGroups: List<EffectiveHierarchyGroup<ListItemEntity>>,
    val completeGroups: List<EffectiveHierarchyGroup<ListItemEntity>>,
    val collapsedParentItemIds: Set<String>,
)

/** A drop-relevant row in viewport pixels. Top-level rows own a middle band that drops into them. */
internal data class DragLayoutRow(
    val rowId: Long,
    val top: Float,
    val bottom: Float,
    val isTopLevel: Boolean,
)

/** An insertion gap, or the end-of-list zone, in viewport pixels. */
internal data class DragLayoutGap(
    val target: HierarchyDropTarget,
    val top: Float,
    val bottom: Float,
)

/** The static layout a drag resolves its target against. */
internal data class DragLayout(
    val rows: List<DragLayoutRow>,
    val gaps: List<DragLayoutGap>,
)

/**
 * One active drag. [fingerY] and [rowTop] are viewport pixels. [hoverTarget] is the resolved target
 * under the finger, and [placement] is the result the UI highlights and release commits. A group drag
 * keeps its last placement over disallowed targets so the highlight does not flicker.
 */
internal data class HierarchyDragSession(
    val sourceRowId: Long,
    val baseline: HierarchyDragBaseline,
    val groupDrag: Boolean,
    val grabOffsetPx: Float,
    val fingerY: Float,
    val hoverTarget: HierarchyDropTarget?,
    val placement: PendingHierarchyPlacement?,
)

/** Stable list key of an insertion gap. Parent-row drops show their line in the final child gap. */
internal fun HierarchyDropTarget.stableKey(): String = when (this) {
    is HierarchyDropTarget.TopLevelInsertion ->
        "drop_top_${beforeParentRowId ?: "end"}"
    is HierarchyDropTarget.ChildInsertion ->
        "drop_child_${parentRowId}_${beforeChildRowId ?: "end"}"
    is HierarchyDropTarget.ParentRow -> "drop_parent_$parentRowId"
}

/** Key of the gap whose line marks this target. A parent-row drop lands after its last child. */
internal fun HierarchyDropTarget.lineKey(): String = when (this) {
    is HierarchyDropTarget.ParentRow ->
        HierarchyDropTarget.ChildInsertion(parentRowId, beforeChildRowId = null).stableKey()
    else -> stableKey()
}

/**
 * Builds the static layout from the rendered entries and their viewport bounds. Entries without
 * bounds (off-screen) are skipped; the frame loop only needs the rows and gaps under the finger.
 */
internal fun dragLayoutOf(
    entries: List<ActiveHierarchyEntry>,
    boundsOf: (Any) -> Pair<Float, Float>?,
): DragLayout {
    val rows = ArrayList<DragLayoutRow>(entries.size)
    val gaps = ArrayList<DragLayoutGap>(entries.size)
    entries.forEach { entry ->
        val (top, bottom) = boundsOf(entry.key) ?: return@forEach
        when (entry) {
            is ActiveHierarchyEntry.Item -> rows += DragLayoutRow(
                rowId = entry.row.id,
                top = top,
                bottom = bottom,
                isTopLevel = !entry.isChild,
            )
            is ActiveHierarchyEntry.Insertion -> gaps += DragLayoutGap(entry.target, top, bottom)
        }
    }
    return DragLayout(rows, gaps)
}

/** The middle band of a top-level row that drops into it: the middle half, with [padPx] added each side. */
private fun parentBand(row: DragLayoutRow, padPx: Float): ClosedFloatingPointRange<Float> {
    val quarter = (row.bottom - row.top) / 4f
    return (row.top + quarter - padPx)..(row.bottom - quarter + padPx)
}

private fun gapCenter(gap: DragLayoutGap): Float = (gap.top + gap.bottom) / 2f

/**
 * The drop target under [fingerY] over a static [layout].
 *
 * A top-level row's middle half drops into it (ParentRow), except the source row itself. Everywhere
 * else the nearest insertion gap wins. Within a row that puts the upper half on the gap above it and
 * the lower half on the gap below, and a child row splits at its midpoint.
 *
 * Hysteresis: [current] is kept while the finger stays within [hysteresisPx] of its band, so a
 * finger jittering on a boundary does not flicker the target.
 */
internal fun hoverTargetAt(
    layout: DragLayout,
    fingerY: Float,
    sourceRowId: Long,
    current: HierarchyDropTarget?,
    hysteresisPx: Float,
): HierarchyDropTarget? {
    if (current is HierarchyDropTarget.ParentRow) {
        val row = layout.rows.firstOrNull { it.isTopLevel && it.rowId == current.parentRowId }
        if (row != null && fingerY in parentBand(row, hysteresisPx)) return current
    }
    layout.rows.firstOrNull { row ->
        row.isTopLevel && row.rowId != sourceRowId && fingerY in parentBand(row, 0f)
    }?.let { return HierarchyDropTarget.ParentRow(it.rowId) }

    val nearest = layout.gaps.minByOrNull { abs(gapCenter(it) - fingerY) } ?: return null
    if (current != null) {
        val currentGap = layout.gaps.firstOrNull { it.target == current }
        if (currentGap != null &&
            abs(gapCenter(currentGap) - fingerY) <= abs(gapCenter(nearest) - fingerY) + hysteresisPx
        ) {
            return current
        }
    }
    return nearest.target
}

/**
 * Autoscroll step for one frame in pixels: positive scrolls forward (content moves up), negative
 * back. Speed is proportional to the finger's depth into the top or bottom [edgePx] zone of the
 * viewport, and zero in the middle.
 */
internal fun autoscrollDeltaPx(
    fingerY: Float,
    viewportTop: Float,
    viewportBottom: Float,
    edgePx: Float,
    maxPxPerSecond: Float,
    frameMillis: Long,
): Float {
    val topDepth = (viewportTop + edgePx - fingerY).coerceIn(0f, edgePx)
    val bottomDepth = (fingerY - (viewportBottom - edgePx)).coerceIn(0f, edgePx)
    val perSecond = maxPxPerSecond * (bottomDepth - topDepth) / edgePx
    return perSecond * frameMillis / 1000f
}

/**
 * Resolves [target] against the frozen baseline. A disallowed target keeps [current] for a group drag,
 * so its highlight does not flicker; a single-row drag clears it. A target that leaves the order
 * unchanged clears it too.
 */
internal fun resolveDragPlacement(
    baseline: HierarchyDragBaseline,
    sourceRowId: Long,
    target: HierarchyDropTarget?,
    current: PendingHierarchyPlacement?,
    groupDrag: Boolean,
): PendingHierarchyPlacement? {
    if (target == null) return if (groupDrag) current else null
    return when (
        val result = hierarchyPlacementResult(
            completeGroups = baseline.completeGroups,
            visibleGroups = baseline.visibleGroups,
            collapsedParentItemIds = baseline.collapsedParentItemIds,
            draggedRowId = sourceRowId,
            target = target,
        )
    ) {
        is HierarchyPlacementResult.Placed -> result.placement
        HierarchyPlacementResult.Original -> null
        HierarchyPlacementResult.Disallowed -> if (groupDrag) current else null
    }
}

/** Starts a drag on [sourceRowId] with the finger at [fingerY] over a row whose top is [rowTop]. */
internal fun startHierarchyDrag(
    sourceRowId: Long,
    baseline: HierarchyDragBaseline,
    fingerY: Float,
    rowTop: Float,
): HierarchyDragSession = HierarchyDragSession(
    sourceRowId = sourceRowId,
    baseline = baseline,
    groupDrag = baseline.completeGroups.any { it.parent.id == sourceRowId && it.children.isNotEmpty() },
    grabOffsetPx = fingerY - rowTop,
    fingerY = fingerY,
    hoverTarget = null,
    placement = null,
)

/** Re-resolves the target under the finger. Returns [this] unchanged while the target is the same. */
internal fun HierarchyDragSession.resolveHover(
    layout: DragLayout,
    hysteresisPx: Float,
): HierarchyDragSession {
    val target = hoverTargetAt(layout, fingerY, sourceRowId, hoverTarget, hysteresisPx)
    if (target == hoverTarget) return this
    return copy(
        hoverTarget = target,
        placement = resolveDragPlacement(baseline, sourceRowId, target, placement, groupDrag),
    )
}

/** The placement release commits: exactly the highlighted one, and only when it changes the list. */
internal fun HierarchyDragSession.releasePlacement(): PendingHierarchyPlacement? =
    placement?.takeIf { it.draggedRowId == sourceRowId && it.changed }

/**
 * Chip text for the insertion line during a drag (#2394): where the row lands, in words. Names come
 * from the frozen baseline so the label never reflects a preview.
 */
internal fun dropTargetLabel(target: HierarchyDropTarget, baseline: HierarchyDragBaseline): String {
    fun textOf(id: Long): String =
        baseline.completeGroups.asSequence()
            .flatMap { group -> sequenceOf(group.parent) + group.children.asSequence() }
            .firstOrNull { it.id == id }?.text ?: "item"
    val visibleGroup = { parentId: Long -> baseline.visibleGroups.firstOrNull { it.parent.id == parentId } }
    return when (target) {
        is HierarchyDropTarget.TopLevelInsertion -> when (val before = target.beforeParentRowId) {
            null -> "Move to end of list"
            baseline.visibleGroups.firstOrNull()?.parent?.id -> "Top of list"
            else -> "Above ${textOf(before)}"
        }
        is HierarchyDropTarget.ChildInsertion -> {
            val parentName = textOf(target.parentRowId)
            val before = target.beforeChildRowId
            when {
                before == null -> visibleGroup(target.parentRowId)?.children?.lastOrNull()
                    ?.let { "Into $parentName, after ${it.text}" } ?: "Into $parentName"
                before == visibleGroup(target.parentRowId)?.children?.firstOrNull()?.id ->
                    "Into $parentName, first"
                else -> "Into $parentName, before ${textOf(before)}"
            }
        }
        is HierarchyDropTarget.ParentRow -> dropTargetLabel(
            HierarchyDropTarget.ChildInsertion(target.parentRowId, beforeChildRowId = null),
            baseline,
        )
    }
}
