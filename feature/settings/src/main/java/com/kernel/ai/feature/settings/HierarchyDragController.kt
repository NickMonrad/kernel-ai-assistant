package com.kernel.ai.feature.settings

import androidx.compose.foundation.gestures.scrollBy
import android.util.Log
import androidx.compose.foundation.lazy.LazyListState
import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.lists.EffectiveHierarchyGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

/**
 * Own drag controller for the list items screen (#2394). It replaces the reorderable library there.
 *
 * Rows never move while a drag runs, except at lift: a group drag collapses its children, so the
 * rows below it move up once. The layout is the static pre-drag projection, and the drop target is
 * a pure function of the finger's viewport Y over that layout. A frame loop re-resolves the target
 * every frame, so autoscroll and hover do not depend on pointer events. Release commits exactly the
 * placement the UI highlights.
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

/** Key of the drag-only "Move to top of list" zone, emitted above the first gap while a drag is live (H5). */
internal const val DROP_TOP_ZONE_KEY = "drop_top_zone"

/** The static layout a drag resolves its target against: a top-level row's middle half drops into it. */
internal data class DragLayout(
    val rows: List<DragLayoutRow>,
    val gaps: List<DragLayoutGap>,
)

/**
 * One active drag. The finger's viewport Y is not in here: the screen owns it as frame-loop state, so a
 * finger move never copies the session. The session changes only when the resolved target, the
 * disallowed flag or the autoscroll state changes.
 *
 * [hoverTarget] is the target under the finger. [placement] is the change the UI highlights and release
 * commits, and it is null for an unchanged order. [disallowed] marks a target the group cannot reach.
 * [scrolling] is set while the list autoscrolls: no target resolves, and release commits nothing.
 * [topZone] is whether the drag-only top zone is shown; the first drag frame decides it, and it stays off unless the list can scroll (H6, M17).
 * [previousTarget] is the target the hover left last, and [returnSinceMillis] is when the hover started back to
 * it. A switch to any other target applies at once; only a return to [previousTarget] waits for the dwell (M12).
 */
internal data class HierarchyDragSession(
    val sourceRowId: Long,
    val baseline: HierarchyDragBaseline,
    val groupDrag: Boolean,
    val grabOffsetPx: Float,
    val hoverTarget: HierarchyDropTarget?,
    val placement: PendingHierarchyPlacement?,
    val disallowed: Boolean,
    val scrolling: Boolean,
    val topZone: Boolean,
    val previousTarget: HierarchyDropTarget? = null,
    val returnSinceMillis: Long = -1L,
)

/** A visible entry's key and viewport bounds in pixels, as the lazy list reports them. */
internal data class VisibleBounds(val key: Any, val top: Float, val bottom: Float)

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
 * Builds the layout from the entries currently in the viewport. Only visible bounds are walked, so a
 * long list costs the same per frame as its screen. Off-screen gaps are absent from the layout.
 * [topZoneTarget] is what the drag-only top zone ([DROP_TOP_ZONE_KEY]) resolves to; null omits the zone.
 */
internal fun dragLayoutOf(
    visible: Sequence<VisibleBounds>,
    entriesByKey: Map<Any, ActiveHierarchyEntry>,
    topZoneTarget: HierarchyDropTarget? = null,
): DragLayout {
    val rows = ArrayList<DragLayoutRow>()
    val gaps = ArrayList<DragLayoutGap>()
    visible.forEach { bounds ->
        if (bounds.key == DROP_TOP_ZONE_KEY) {
            topZoneTarget?.let { gaps += DragLayoutGap(it, bounds.top, bounds.bottom) }
            return@forEach
        }
        when (val entry = entriesByKey[bounds.key]) {
            is ActiveHierarchyEntry.Item -> rows += DragLayoutRow(
                rowId = entry.row.id,
                top = bounds.top,
                bottom = bounds.bottom,
                isTopLevel = !entry.isChild,
            )
            is ActiveHierarchyEntry.Insertion -> gaps += DragLayoutGap(entry.target, bounds.top, bounds.bottom)
            null -> Unit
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
 * Hysteresis: [current] is kept while the finger stays within its hold of the nearest gap, so a
 * finger jittering on a boundary does not flicker the target. The hold is capped at half the spacing
 * to the nearest gap ([hysteresisPx] or less): two gaps closer than the hysteresis would otherwise
 * never hand over, and a downward drag could never show "Above" the lower one (H3).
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
        if (currentGap != null) {
            val hold = minOf(hysteresisPx, abs(gapCenter(currentGap) - gapCenter(nearest)) / 2f)
            if (abs(gapCenter(currentGap) - fingerY) <= abs(gapCenter(nearest) - fingerY) + hold) return current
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
 * Scrolls the list by [deltaPx] for one autoscroll frame and returns the pixels it consumed (#2529).
 * Another scroll of the list can interrupt this one, and Compose then throws CancellationException from
 * the scroll call. That must not end the drag loop, which would leave "Scrolling…" on screen with the list
 * frozen. The interrupted frame consumes nothing, so the drag resolves its target and clears the hint.
 * Only cancellation of the drag itself propagates.
 */
internal suspend fun LazyListState.autoscrollBy(deltaPx: Float): Float {
    var consumed = 0f
    try {
        scroll { consumed = scrollBy(deltaPx) }
    } catch (interrupted: CancellationException) {
        coroutineContext.ensureActive()
        Log.d("KernelAI", "drag autoscroll step interrupted: ${interrupted.message}")
        consumed = 0f
    }
    return consumed
}

/** The placement [target] yields against the frozen baseline, for this drag's source row. */
private fun HierarchyDragSession.resultOf(target: HierarchyDropTarget): HierarchyPlacementResult =
    hierarchyPlacementResult(
        completeGroups = baseline.completeGroups,
        visibleGroups = baseline.visibleGroups,
        collapsedParentItemIds = baseline.collapsedParentItemIds,
        draggedRowId = sourceRowId,
        target = target,
    )

/** Starts a drag on [sourceRowId]; [grabOffsetPx] is the finger's offset inside the row at touch-down. */
internal fun startHierarchyDrag(
    sourceRowId: Long,
    baseline: HierarchyDragBaseline,
    grabOffsetPx: Float,
    topZone: Boolean = false,
): HierarchyDragSession = HierarchyDragSession(
    sourceRowId = sourceRowId,
    baseline = baseline,
    groupDrag = baseline.completeGroups.any { it.parent.id == sourceRowId && it.children.isNotEmpty() },
    grabOffsetPx = grabOffsetPx,
    hoverTarget = null,
    placement = null,
    disallowed = false,
    scrolling = false,
    topZone = topZone,
)

/**
 * The target the drag-only top zone resolves to. Null when the zone is not shown (H6) or when the target is the
 * source's own gap, where a drop changes nothing (L26).
 */
internal fun topZoneTarget(
    topOfList: HierarchyDropTarget?,
    sourceRowId: Long?,
    zoneShown: Boolean,
): HierarchyDropTarget? = topOfList?.takeIf {
    zoneShown && (it as? HierarchyDropTarget.TopLevelInsertion)?.beforeParentRowId != sourceRowId
}

/**
 * Gates the top edge of the autoscroll: the top edge stays unarmed until the finger leaves it or moves up by
 * [hysteresisPx] from its lift point, so a row lifted at the top of the list does not scroll on its own (M16).
 */
internal class TopEdgeArming(private val liftFingerY: Float, private val hysteresisPx: Float) {
    private var armed = false

    /** The finger Y the autoscroll reads this frame; unarmed, the finger counts as at the top edge's limit. */
    fun fingerForAutoscroll(fingerY: Float, topEdgeY: Float): Float {
        if (!armed && (fingerY >= topEdgeY || fingerY <= liftFingerY - hysteresisPx)) armed = true
        return if (armed) fingerY else maxOf(fingerY, topEdgeY)
    }
}

/** A return to the target just left must stay the nearest for this long before the hover switches back (M12). */
internal const val HIERARCHY_HOVER_DWELL_MILLIS = 100L

/**
 * Re-resolves the target under [fingerY] at [frameMillis]. A switch to a new target applies on the frame it
 * arrives, so a brisk drag highlights the target under the finger at once (M12). Only a return to
 * [previousTarget], the target just left, waits [HIERARCHY_HOVER_DWELL_MILLIS]: a finger jittering across a
 * gap boundary changes the target at most once, then holds. A slow sway at a junction, with each side held for
 * 100 ms or more, still alternates (L19). Returns [this] unchanged while nothing changes and the list is not
 * scrolling. A disallowed target highlights no line and sets [HierarchyDragSession.disallowed].
 */
internal fun HierarchyDragSession.resolveHover(
    layout: DragLayout,
    fingerY: Float,
    hysteresisPx: Float,
    frameMillis: Long,
): HierarchyDragSession {
    val candidate = hoverTargetAt(layout, fingerY, sourceRowId, hoverTarget, hysteresisPx)
    val returning = hoverTarget != null && candidate != null && candidate != hoverTarget && candidate == previousTarget
    val since = when {
        !returning -> -1L
        returnSinceMillis >= 0L -> returnSinceMillis
        else -> frameMillis
    }
    val switches = candidate != hoverTarget && (!returning || frameMillis - since >= HIERARCHY_HOVER_DWELL_MILLIS)
    if (!switches) {
        return if (!scrolling && since == returnSinceMillis) this else copy(scrolling = false, returnSinceMillis = since)
    }
    val result = candidate?.let { resultOf(it) }
    return copy(
        hoverTarget = candidate,
        previousTarget = hoverTarget,
        returnSinceMillis = -1L,
        placement = (result as? HierarchyPlacementResult.Placed)?.placement?.takeIf { it.changed },
        disallowed = result == HierarchyPlacementResult.Disallowed,
        scrolling = false,
    )
}

/** Marks the drag as autoscrolling: no target is resolved, nothing is highlighted, release commits nothing. */
internal fun HierarchyDragSession.enterScroll(): HierarchyDragSession =
    if (scrolling) this else copy(
        hoverTarget = null,
        placement = null,
        disallowed = false,
        scrolling = true,
        previousTarget = null,
        returnSinceMillis = -1L,
    )

/** The placement release commits: exactly the highlighted one, and only when it changes the list. */
internal fun HierarchyDragSession.releasePlacement(): PendingHierarchyPlacement? =
    placement?.takeIf { it.draggedRowId == sourceRowId && it.changed }

/** A drag ends when editing is switched off or its source row left the list. */
internal fun dragMustEnd(editingEnabled: Boolean, sourceListed: Boolean): Boolean =
    !editingEnabled || !sourceListed

/**
 * Viewport Y of the insertion line for [target]: the centre of its own gap. Null while that gap is
 * off-screen (for example a parent's final child gap below the fold). The line never falls back.
 */
internal fun dropLineY(target: HierarchyDropTarget, gapCenterOf: (String) -> Float?): Float? =
    gapCenterOf(target.lineKey())

/**
 * Viewport Y of the chip anchor for [target]: the gap, else the parent row's bottom edge for a
 * parent-row drop whose gap is off-screen. Null only when neither is visible.
 */
internal fun dropChipY(
    target: HierarchyDropTarget,
    gapCenterOf: (String) -> Float?,
    rowBottomOf: (Long) -> Float?,
): Float? = dropLineY(target, gapCenterOf)
    ?: (target as? HierarchyDropTarget.ParentRow)?.let { rowBottomOf(it.parentRowId) }

/** Top of a [chipHeightPx] chip centred on [anchorY], kept inside the viewport. */
internal fun dropChipTop(
    anchorY: Float,
    viewportTop: Float,
    viewportBottom: Float,
    chipHeightPx: Float,
): Float = (anchorY - chipHeightPx / 2f)
    .coerceIn(viewportTop, (viewportBottom - chipHeightPx).coerceAtLeast(viewportTop))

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
