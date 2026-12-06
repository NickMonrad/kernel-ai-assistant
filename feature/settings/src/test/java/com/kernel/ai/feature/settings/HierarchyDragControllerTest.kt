package com.kernel.ai.feature.settings

import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.lists.EffectiveHierarchyGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.random.Random

/**
 * Hover, autoscroll, release and label rules of the own drag controller (#2394), with the cases of the
 * plan's test table. A [ListModel] stacks the same [activeHierarchyEntries] the screen renders at the
 * heights the screen measures: 72 px rows, 6 px insertion gaps, a 48 px end-of-list zone and 144 px of
 * padding below it. [ListModel.drag] replays the screen's frame loop: autoscroll, then a scroll that
 * moved the list defers the target, otherwise the target re-resolves over the visible layout.
 */
class HierarchyDragControllerTest {

    private val gapPx = 6f
    private val rowPx = 72f
    private val endPx = 48f
    private val paddingPx = 144f
    private val viewportPx = 800f
    private val hysteresisPx = 8f
    private val edgePx = 64f
    private val maxPxPerSecond = 1200f
    private val frameMs = 16L

    /** A list as the screen stacks it: absolute bounds of each entry, then the end padding. */
    private inner class ListModel(
        val groups: List<EffectiveHierarchyGroup<ListItemEntity>>,
        val collapsed: Set<String> = emptySet(),
    ) {
        val visible = visibleHierarchyGroups(groups, collapsed, searchQuery = "")
        val entries = activeHierarchyEntries(visible, hierarchyEditingEnabled = true, activeParentRowTargetId = null)
        val entriesByKey: Map<Any, ActiveHierarchyEntry> = entries.associateBy { it.key }
        val baseline = HierarchyDragBaseline(visible, groups, collapsed)
        private val bounds = HashMap<Any, Pair<Float, Float>>()
        val contentPx: Float

        init {
            var top = 0f
            entries.forEach { entry ->
                val height = when (entry) {
                    is ActiveHierarchyEntry.Item -> rowPx
                    is ActiveHierarchyEntry.Insertion ->
                        if (entry.target == HierarchyDropTarget.TopLevelInsertion(null)) endPx else gapPx
                }
                bounds[entry.key] = top to top + height
                top += height
            }
            contentPx = top + paddingPx
        }

        /** Whether the list can scroll at lift: only then does the drag-only top zone exist (H6). */
        val topZone = contentPx > viewportPx

        fun maxScroll(): Float = (contentPx + endPx - viewportPx).coerceAtLeast(0f)

        /**
         * Entries that intersect the viewport at [scroll], in viewport pixels. A list that can scroll shows the
         * drag-only top zone above its first row, so every row is [endPx] lower (H5); a list that cannot scroll has
         * no zone and no offset (H6).
         */
        fun layoutAt(scroll: Float, viewport: Float = viewportPx, sourceRowId: Long? = null): DragLayout {
            val lead = if (topZone) endPx else 0f
            val visible = sequence {
                if (topZone) {
                    val zoneTop = -scroll
                    if (zoneTop + endPx > 0f && zoneTop < viewport) {
                        yield(VisibleBounds(DROP_TOP_ZONE_KEY, zoneTop, zoneTop + endPx))
                    }
                }
                entries.forEach { entry ->
                    val (top, bottom) = bounds[entry.key] ?: return@forEach
                    val viewTop = top + lead - scroll
                    val viewBottom = bottom + lead - scroll
                    if (viewBottom > 0f && viewTop < viewport) yield(VisibleBounds(entry.key, viewTop, viewBottom))
                }
            }
            val zoneTarget = topZoneTarget(topOfListTarget(entries), sourceRowId, zoneShown = topZone)
            return dragLayoutOf(visible, entriesByKey, topZoneTarget = zoneTarget)
        }

        /** Every entry at scroll 0 with an unbounded viewport: the whole list, for geometry checks. */
        fun fullLayout(sourceRowId: Long? = null): DragLayout = layoutAt(0f, Float.MAX_VALUE, sourceRowId)

        /** The placement the drag from [sourceId] highlights when the finger rests on [target]. */
        fun placementFor(sourceId: Long, target: HierarchyDropTarget): PendingHierarchyPlacement? {
            val layout = fullLayout(sourceId)
            val fingerY = layout.centreOf(target)
            return startHierarchyDrag(sourceId, baseline, grabOffsetPx = 0f, topZone = topZone)
                .resolveHover(layout, fingerY, hysteresisPx, 0L).placement
        }

        /**
         * Runs [frames] of a drag from [startScroll]. Each frame the finger is at [fingerAt]; the list autoscrolls by
         * the controller's step, with the top edge armed as the screen arms it (M16). A frame that moved the list
         * enters scrolling, otherwise the target re-resolves over the visible layout.
         */
        fun drag(sourceId: Long, startScroll: Float, frames: Int, fingerAt: (Int) -> Float): DragRun {
            var scroll = startScroll
            var session = startHierarchyDrag(sourceId, baseline, grabOffsetPx = 0f, topZone = topZone)
            val arming = TopEdgeArming(liftFingerY = fingerAt(0), hysteresisPx = hysteresisPx)
            repeat(frames) { frame ->
                val finger = fingerAt(frame)
                val step = autoscrollDeltaPx(
                    arming.fingerForAutoscroll(finger, topEdgeY = edgePx),
                    viewportTop = 0f,
                    viewportBottom = viewportPx,
                    edgePx = edgePx,
                    maxPxPerSecond = maxPxPerSecond,
                    frameMillis = frameMs,
                )
                val next = (scroll + step).coerceIn(0f, maxScroll())
                val consumed = next - scroll
                scroll = next
                session = if (abs(consumed) >= 0.5f) {
                    session.enterScroll()
                } else {
                    val layout = layoutAt(scroll, sourceRowId = sourceId)
                    session.resolveHover(layout, finger, hysteresisPx, frame * frameMs)
                }
            }
            return DragRun(session, scroll)
        }
    }

    private class DragRun(val session: HierarchyDragSession, val scroll: Float)

    /** Centre of the row or gap that [target] resolves from; of the lower gap when the top zone shares its target. */
    private fun DragLayout.centreOf(target: HierarchyDropTarget): Float = when (target) {
        is HierarchyDropTarget.ParentRow -> rows.single { it.rowId == target.parentRowId }.let { (it.top + it.bottom) / 2f }
        else -> gaps.filter { it.target == target }.maxBy { it.top }.let { (it.top + it.bottom) / 2f }
    }

    private fun baselineOf(groups: List<EffectiveHierarchyGroup<ListItemEntity>>) = HierarchyDragBaseline(
        visibleGroups = groups,
        completeGroups = groups,
        collapsedParentItemIds = emptySet(),
    )

    /** Top-level leaf rows 1..n. */
    private fun leaves(n: Int): List<EffectiveHierarchyGroup<ListItemEntity>> =
        (1L..n.toLong()).map { EffectiveHierarchyGroup(item(it), emptyList()) }

    /** Three top-level leaf rows 1, 2, 3 with row 1 dragged. Row 2 spans y 84..156. */
    private fun threeLeaves(): List<EffectiveHierarchyGroup<ListItemEntity>> = leaves(3)

    /** Pantry (1) with children Rice (2) and Pasta (3), and Orange juice (4) below it. */
    private fun pantryAndOrangeJuice(): List<EffectiveHierarchyGroup<ListItemEntity>> {
        val pantry = item(1)
        val rice = item(2, parentItemId = pantry.itemId)
        val pasta = item(3, parentItemId = pantry.itemId)
        val orangeJuice = item(4)
        return listOf(
            EffectiveHierarchyGroup(pantry, listOf(rice, pasta)),
            EffectiveHierarchyGroup(orangeJuice, emptyList()),
        )
    }

    /** Pantry (1: 2, 3), leaf 4, leaf 5, Zed (6: 7), leaf 8: every kind of row the controller sees. */
    private fun mixedList(): List<EffectiveHierarchyGroup<ListItemEntity>> = listOf(
        EffectiveHierarchyGroup(item(1), listOf(item(2, "stable-1"), item(3, "stable-1"))),
        EffectiveHierarchyGroup(item(4), emptyList()),
        EffectiveHierarchyGroup(item(5), emptyList()),
        EffectiveHierarchyGroup(item(6), listOf(item(7, "stable-6"))),
        EffectiveHierarchyGroup(item(8), emptyList()),
    )

    private fun item(id: Long, parentItemId: String? = null) = ListItemEntity(
        id = id,
        listId = 1L,
        text = if (parentItemId == null && id == 1L) "Pantry" else if (id == 4L) "Orange juice" else "item-$id",
        itemId = "stable-$id",
        parentItemId = parentItemId,
        checked = false,
        orderKey = id.toString(),
    ).let { entity ->
        when (id) {
            2L -> entity.copy(text = "Rice")
            3L -> entity.copy(text = "Pasta")
            else -> entity
        }
    }

    private fun orderOf(placement: PendingHierarchyPlacement): List<Long> =
        placement.resultGroups.map { it.parent.id }

    private fun childrenOf(placement: PendingHierarchyPlacement, parentId: Long): List<Long> =
        placement.resultGroups.single { it.parent.id == parentId }.children.map { it.id }

    @Test
    fun `finger in the middle half of a top-level row drops into that row`() {
        val layout = ListModel(threeLeaves()).fullLayout()

        // Row 2 spans 84..156 on a list that cannot scroll, so it has no top zone (H6); its middle half is 102..138.
        assertEquals(
            HierarchyDropTarget.ParentRow(2L),
            hoverTargetAt(layout, fingerY = 120f, sourceRowId = 1L, current = null, hysteresisPx = 8f),
        )
    }

    @Test
    fun `finger in the upper quarter of a top-level row lands in the gap above it`() {
        val layout = ListModel(threeLeaves()).fullLayout()

        assertEquals(
            HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = 2L),
            hoverTargetAt(layout, fingerY = 90f, sourceRowId = 1L, current = null, hysteresisPx = 8f),
        )
    }

    @Test
    fun `on a list that cannot scroll the first row keeps its place and its band centre drops into it`() {
        val model = ListModel(threeLeaves())
        val layout = model.layoutAt(0f)
        val row = layout.rows.single { it.rowId == 1L }
        assertEquals(6f, row.top, "no top zone is shown, so row 1 is not pushed down")

        assertEquals(
            HierarchyDropTarget.ParentRow(1L),
            hoverTargetAt(layout, (row.top + row.bottom) / 2f, sourceRowId = 3L, current = null, hysteresisPx = 8f),
        )
        val firstGap = layout.gaps.single { it.target == HierarchyDropTarget.TopLevelInsertion(1L) }
        assertEquals(
            HierarchyDropTarget.TopLevelInsertion(1L),
            hoverTargetAt(layout, (firstGap.top + firstGap.bottom) / 2f, sourceRowId = 3L, current = null, hysteresisPx = 8f),
        )
    }

    @Test
    fun `a row lifted on a list that cannot scroll never moves the list, and a hold over the first row drops into it`() {
        val run = ListModel(threeLeaves()).drag(sourceId = 3L, startScroll = 0f, frames = 60) { 42f }

        assertEquals(0f, run.scroll)
        assertEquals(HierarchyDropTarget.ParentRow(1L), run.session.hoverTarget)
    }

    @Test
    fun `lifting the first row of a scrolled list does not autoscroll until the finger moves up, then reveals Top of list`() {
        val model = ListModel(leaves(60))
        // At scroll 48 the top zone sits above the viewport; row 1's band centre is at 42.
        val rowCentre = 42f

        val held = model.drag(sourceId = 60L, startScroll = endPx, frames = 60) { rowCentre }
        assertEquals(endPx, held.scroll, "a finger held at the row does not autoscroll")

        val revealed = model.drag(sourceId = 60L, startScroll = endPx, frames = 120) { frame ->
            if (frame < 60) rowCentre else rowCentre - hysteresisPx
        }
        assertEquals(0f, revealed.scroll, "moving 8 dp up arms the top edge and scrolls the zone into view")
        assertEquals(HierarchyDropTarget.TopLevelInsertion(1L), revealed.session.hoverTarget)
    }

    @Test
    fun `the top zone is absent on a list that cannot scroll at lift, and needs scroll room beyond a group's collapse`() {
        assertFalse(topZoneAllowed(canScrollBackward = false, scrollForwardRoomPx = 0f, collapsedPx = 0f))
        assertFalse(topZoneAllowed(canScrollBackward = false, scrollForwardRoomPx = 100f, collapsedPx = 150f))
        assertTrue(topZoneAllowed(canScrollBackward = false, scrollForwardRoomPx = 200f, collapsedPx = 150f))
        assertTrue(topZoneAllowed(canScrollBackward = true, scrollForwardRoomPx = 0f, collapsedPx = 150f))
    }

    @Test
    fun `the first row's own gap is no top zone target, so the zone releases nothing for the first row`() {
        val model = ListModel(leaves(60))

        assertNull(topZoneTarget(topOfListTarget(model.entries), sourceRowId = 1L, zoneShown = true))
        assertEquals(
            HierarchyDropTarget.TopLevelInsertion(1L),
            topZoneTarget(topOfListTarget(model.entries), sourceRowId = 60L, zoneShown = true),
        )
        assertNull(topZoneTarget(topOfListTarget(model.entries), sourceRowId = 60L, zoneShown = false))
    }

    @Test
    fun `the source row's own middle half never drops into itself and its own gap releases nothing`() {
        val model = ListModel(threeLeaves())
        val layout = model.fullLayout()

        // Row 1 spans 6..78; its middle half is 24..60, which must not resolve to ParentRow(1).
        val session = startHierarchyDrag(1L, model.baseline, grabOffsetPx = 0f)
            .resolveHover(layout, fingerY = 40f, hysteresisPx = hysteresisPx, frameMillis = 0L)

        assertEquals(HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = 1L), session.hoverTarget)
        assertNull(session.releasePlacement())
    }

    @Test
    fun `a parent target holds until the finger leaves its band by the hysteresis`() {
        val layout = ListModel(threeLeaves()).fullLayout()
        val row = layout.rows.single { it.rowId == 2L }
        val bandStart = row.top + (row.bottom - row.top) / 4f
        val held = hoverTargetAt(layout, fingerY = bandStart + 1f, sourceRowId = 1L, current = null, hysteresisPx = 8f)
        assertEquals(HierarchyDropTarget.ParentRow(2L), held)

        // 8 px of hysteresis keeps the band down to bandStart - 8, and no further.
        assertEquals(held, hoverTargetAt(layout, bandStart - 8f, 1L, held, 8f))
        assertEquals(
            HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = 2L),
            hoverTargetAt(layout, bandStart - 9f, 1L, held, 8f),
        )
    }

    @Test
    fun `autoscroll is zero in the middle and full speed at the edges`() {
        assertEquals(0f, autoscrollDeltaPx(500f, 0f, 1000f, 64f, 1200f, 1000L))
        assertEquals(1200f, autoscrollDeltaPx(1000f, 0f, 1000f, 64f, 1200f, 1000L))
        assertEquals(-1200f, autoscrollDeltaPx(0f, 0f, 1000f, 64f, 1200f, 1000L))
        // 10 px into the 64 px zone: 1200 * 54 / 64 px/s over one 16 ms frame.
        assertEquals(16.2f, autoscrollDeltaPx(990f, 0f, 1000f, 64f, 1200f, 16L), 0.01f)
    }

    @Test
    fun `dropping on a parent row appends after its last child and shows the line in that gap`() {
        val model = ListModel(pantryAndOrangeJuice())
        val target = HierarchyDropTarget.ParentRow(1L)
        val placement = model.placementFor(4L, target)!!

        assertEquals(listOf(2L, 3L, 4L), childrenOf(placement, 1L))
        assertEquals(HierarchyDropTarget.ChildInsertion(1L, beforeChildRowId = null).lineKey(), target.lineKey())
        assertEquals("Into Pantry, after Pasta", dropTargetLabel(target, model.baseline))
    }

    @Test
    fun `release commits exactly the target under the finger for a single-row drag`() {
        val model = ListModel(threeLeaves())
        val layout = model.fullLayout()
        var drag = startHierarchyDrag(1L, model.baseline, grabOffsetPx = 0f)
        // Walk the finger down the whole list and back up; the placement must track the target.
        val path = (0..300 step 3).map { it.toFloat() } + (300 downTo 0 step 3).map { it.toFloat() }
        path.forEachIndexed { step, y ->
            drag = drag.resolveHover(layout, fingerY = y, hysteresisPx = 8f, frameMillis = step * frameMs)
            drag.placement?.let { placement -> assertEquals(drag.hoverTarget, placement.target) }
        }
        // Let the final target dwell past 100 ms before release, as a held finger would.
        repeat(8) { i ->
            drag = drag.resolveHover(layout, fingerY = 0f, hysteresisPx = 8f, frameMillis = (path.size + i) * frameMs)
        }
        assertNull(drag.releasePlacement())
    }

    @Test
    fun `labels name where the row lands`() {
        val groups = pantryAndOrangeJuice()
        val baseline = baselineOf(groups)

        assertEquals("Move to end of list", dropTargetLabel(HierarchyDropTarget.TopLevelInsertion(null), baseline))
        assertEquals("Top of list", dropTargetLabel(HierarchyDropTarget.TopLevelInsertion(1L), baseline))
        assertEquals("Above Orange juice", dropTargetLabel(HierarchyDropTarget.TopLevelInsertion(4L), baseline))
        assertEquals("Into Pantry, first", dropTargetLabel(HierarchyDropTarget.ChildInsertion(1L, 2L), baseline))
        assertEquals("Into Pantry, before Pasta", dropTargetLabel(HierarchyDropTarget.ChildInsertion(1L, 3L), baseline))
        assertEquals("Into Pantry, after Pasta", dropTargetLabel(HierarchyDropTarget.ParentRow(1L), baseline))
    }

    @Test
    fun `a group dropped on the end gap it already occupies is not a placement`() {
        val model = ListModel(pantryAndOrangeJuice())

        assertNull(model.placementFor(4L, HierarchyDropTarget.TopLevelInsertion(null)))
    }

    @Test
    fun `a group over the top gap it already occupies is not a drop and releases nothing`() {
        val model = ListModel(pantryAndOrangeJuice())
        val layout = model.fullLayout()

        val session = startHierarchyDrag(1L, model.baseline, grabOffsetPx = 0f)
            .resolveHover(layout, fingerY = layout.centreOf(HierarchyDropTarget.TopLevelInsertion(1L)), hysteresisPx = hysteresisPx, frameMillis = 0L)

        assertEquals(HierarchyDropTarget.TopLevelInsertion(1L), session.hoverTarget)
        assertFalse(session.disallowed)
        assertNull(session.releasePlacement())
    }

    @Test
    fun `finger on the middle of the parent row below highlights ParentRow on the next frame and release appends last`() {
        // Solo (1) above ParL (2, children 3 and 4). Solo is dragged onto ParL's middle.
        val groups = listOf(
            EffectiveHierarchyGroup(item(1), emptyList()),
            EffectiveHierarchyGroup(item(2), listOf(item(3, "stable-2"), item(4, "stable-2"))),
        )
        val model = ListModel(groups)
        val parent = model.fullLayout().rows.single { it.rowId == 2L }
        val middle = (parent.top + parent.bottom) / 2f

        val run = model.drag(sourceId = 1L, startScroll = 0f, frames = 1) { middle }

        assertEquals(HierarchyDropTarget.ParentRow(2L), run.session.hoverTarget)
        assertEquals(listOf(3L, 4L, 1L), childrenOf(run.session.releasePlacement()!!, 2L))
    }

    @Test
    fun `a parent whose final child gap is below the fold takes the drop, its chip anchors to the parent bottom, and its line stays off-screen`() {
        // Solo (1), then ParL (2) with children 3..14: the final child gap lies below the 800 px viewport.
        val children = (3L..14L).map { item(it, "stable-2") }
        val model = ListModel(
            listOf(EffectiveHierarchyGroup(item(1), emptyList()), EffectiveHierarchyGroup(item(2), children)),
        )
        val layout = model.layoutAt(0f)
        val parent = layout.rows.single { it.rowId == 2L }
        val lineKey = HierarchyDropTarget.ParentRow(2L).lineKey()
        assertTrue(layout.gaps.none { it.target.stableKey() == lineKey })

        val session = startHierarchyDrag(1L, model.baseline, grabOffsetPx = 0f)
            .resolveHover(layout, fingerY = (parent.top + parent.bottom) / 2f, hysteresisPx = hysteresisPx, frameMillis = 0L)

        assertEquals(HierarchyDropTarget.ParentRow(2L), session.hoverTarget)
        assertEquals((3L..14L).toList() + 1L, childrenOf(session.releasePlacement()!!, 2L))
        val chipAnchor = dropChipY(
            target = HierarchyDropTarget.ParentRow(2L),
            gapCenterOf = { key -> layout.gaps.firstOrNull { it.target.stableKey() == key }?.let { (it.top + it.bottom) / 2f } },
            rowBottomOf = { id -> layout.rows.firstOrNull { it.rowId == id }?.bottom },
        )
        assertEquals(parent.bottom, chipAnchor)
        // The line never falls back to the parent bottom (M8): its own gap is off-screen, so there is no line.
        val lineAnchor = dropLineY(
            target = HierarchyDropTarget.ParentRow(2L),
            gapCenterOf = { key -> layout.gaps.firstOrNull { it.target.stableKey() == key }?.let { (it.top + it.bottom) / 2f } },
        )
        assertNull(lineAnchor)
    }

    @Test
    fun `dragMustEnd ends the drag when editing is off or the source row has left the list`() {
        assertTrue(dragMustEnd(editingEnabled = false, sourceListed = true))
        assertTrue(dragMustEnd(editingEnabled = true, sourceListed = false))
        assertFalse(dragMustEnd(editingEnabled = true, sourceListed = true))
    }

    @Test
    fun `holding still on every 1dp of the list for 120 frames never changes the hover target`() {
        val model = ListModel(mixedList())
        val layout = model.fullLayout()

        for (y in 0..(model.contentPx - paddingPx).toInt()) {
            var session = startHierarchyDrag(8L, model.baseline, grabOffsetPx = 0f)
            val first = session.resolveHover(layout, y.toFloat(), hysteresisPx, frameMillis = 0L).hoverTarget
            repeat(120) { frame ->
                session = session.resolveHover(layout, y.toFloat(), hysteresisPx, frameMillis = (frame + 1) * frameMs)
                assertEquals(first, session.hoverTarget, "changed at y=$y")
            }
        }
    }

    @Test
    fun `a 3dp jiggle on every 1dp of the list for 120 frames changes the hover target at most once`() {
        val model = ListModel(mixedList())
        val layout = model.fullLayout()

        for (y in 0..(model.contentPx - paddingPx).toInt()) {
            var session = startHierarchyDrag(8L, model.baseline, grabOffsetPx = 0f)
                .resolveHover(layout, y.toFloat(), hysteresisPx, frameMillis = 0L)
            var changes = 0
            repeat(120) { frame ->
                val jiggle = if (frame % 2 == 0) 3f else -3f
                val before = session.hoverTarget
                session = session.resolveHover(layout, y + jiggle, hysteresisPx, frameMillis = (frame + 1) * frameMs)
                if (session.hoverTarget != before) changes++
            }
            // The first excursion may switch at once (M12). The next frame returns to the target just left, and
            // the frame after restores the hover, so every return's dwell restarts and the hover never flips back.
            assertTrue(changes <= 1, "changed $changes times at y=$y")
        }
    }

    @Test
    fun `a 1dp sweep down and up over a mixed list visits every top-level and group-final gap the finger reaches`() {
        val model = ListModel(mixedList())
        val layout = model.fullLayout()
        val ys = 0..(model.contentPx - paddingPx).toInt()
        fun isFinalGap(target: HierarchyDropTarget?): Boolean = when (target) {
            is HierarchyDropTarget.TopLevelInsertion -> true
            is HierarchyDropTarget.ChildInsertion -> target.beforeChildRowId == null
            else -> false
        }
        // Gaps the finger reaches with no hysteresis: the set a sweep must not skip (H3).
        val reachable = ys.mapNotNull { y ->
            startHierarchyDrag(8L, model.baseline, grabOffsetPx = 0f)
                .resolveHover(layout, y.toFloat(), hysteresisPx = 0f, frameMillis = 0L).hoverTarget
        }.filter(::isFinalGap).toSet()
        assertTrue(reachable.size >= 4, "expected several gaps, got $reachable")

        fun sweep(order: Iterable<Int>): Set<HierarchyDropTarget> {
            val visited = HashSet<HierarchyDropTarget>()
            var session = startHierarchyDrag(8L, model.baseline, grabOffsetPx = 0f)
            for ((frame, y) in order.withIndex()) {
                session = session.resolveHover(layout, y.toFloat(), hysteresisPx, frameMillis = frame * frameMs)
                session.hoverTarget?.let { visited += it }
            }
            return visited
        }
        assertEquals(emptySet<HierarchyDropTarget>(), reachable - sweep(ys), "downward sweep skipped gaps")
        assertEquals(emptySet<HierarchyDropTarget>(), reachable - sweep(ys.reversed()), "upward sweep skipped gaps")
    }

    @Test
    fun `a top-level row's band switches the hover on the first frame it is entered, including the source's neighbours`() {
        // Source 2 sits between rows 1 and 3, so both of its neighbours are checked.
        val model = ListModel(threeLeaves())
        val layout = model.fullLayout()

        for (row in layout.rows.filter { it.isTopLevel && it.rowId != 2L }) {
            val bandTop = row.top + (row.bottom - row.top) / 4f
            var session = startHierarchyDrag(2L, model.baseline, grabOffsetPx = 0f)
                .resolveHover(layout, fingerY = bandTop - 40f, hysteresisPx = hysteresisPx, frameMillis = 0L)
            assertFalse(session.hoverTarget is HierarchyDropTarget.ParentRow)

            // Entering the band switches on the frame it is entered: a new target is not held back.
            session = session.resolveHover(layout, fingerY = bandTop + 0.5f, hysteresisPx = hysteresisPx, frameMillis = 16L)
            assertEquals(HierarchyDropTarget.ParentRow(row.rowId), session.hoverTarget)
        }
    }

    /** Sweeps the finger down [model] at [stepPx] per frame, then rests it at [stopY] for one frame. */
    private fun sweepThenStop(model: ListModel, stopY: Float, stepPx: Float, hysteresis: Float): HierarchyDragSession {
        val layout = model.fullLayout()
        var session = startHierarchyDrag(8L, model.baseline, grabOffsetPx = 0f)
        var frame = 0L
        var y = 0f
        while (y < stopY) {
            session = session.resolveHover(layout, y, hysteresis, frame * frameMs)
            y += stepPx
            frame++
        }
        return session.resolveHover(layout, stopY, hysteresis, frame * frameMs)
    }

    @Test
    fun `a 20dp per frame sweep that stops highlights the target under the finger on the stop frame`() {
        val model = ListModel(mixedList())
        val stopY = model.contentPx / 2f
        val expected = startHierarchyDrag(8L, model.baseline, grabOffsetPx = 0f)
            .resolveHover(model.fullLayout(), stopY, hysteresisPx = 0f, frameMillis = 0L).hoverTarget

        assertEquals(expected, sweepThenStop(model, stopY, stepPx = 20f, hysteresis = 0f).hoverTarget)
    }

    @Test
    fun `release on the frame a brisk sweep stops commits the target under the finger`() {
        val model = ListModel(mixedList())
        val stopY = model.contentPx / 2f
        val expected = startHierarchyDrag(8L, model.baseline, grabOffsetPx = 0f)
            .resolveHover(model.fullLayout(), stopY, hysteresisPx = 0f, frameMillis = 0L).releasePlacement()

        assertEquals(expected?.target, sweepThenStop(model, stopY, stepPx = 20f, hysteresis = 0f).releasePlacement()?.target)
    }

    @Test
    fun `a return to the target just left waits the dwell, and leaving again restarts it`() {
        val model = ListModel(threeLeaves())
        val layout = model.fullLayout()
        val row = layout.rows.single { it.rowId == 2L }
        val bandTop = row.top + (row.bottom - row.top) / 4f
        val gapAbove = layout.centreOf(HierarchyDropTarget.TopLevelInsertion(2L))
        var session = startHierarchyDrag(1L, model.baseline, grabOffsetPx = 0f)
            .resolveHover(layout, gapAbove, hysteresisPx, frameMillis = 0L)
        assertEquals(HierarchyDropTarget.TopLevelInsertion(2L), session.hoverTarget)

        // Entering the band switches at once. Leaving it for the gap is a return, which waits the dwell.
        session = session.resolveHover(layout, bandTop + 1f, hysteresisPx, 16L)
        assertEquals(HierarchyDropTarget.ParentRow(2L), session.hoverTarget)
        session = session.resolveHover(layout, gapAbove, hysteresisPx, 32L)
        assertEquals(HierarchyDropTarget.ParentRow(2L), session.hoverTarget)
        // Back in the band at 48 ms clears the return. Leaving again at 64 ms starts a fresh dwell.
        session = session.resolveHover(layout, bandTop + 1f, hysteresisPx, 48L)
        session = session.resolveHover(layout, gapAbove, hysteresisPx, 64L)
        session = session.resolveHover(layout, gapAbove, hysteresisPx, 163L)
        assertEquals(HierarchyDropTarget.ParentRow(2L), session.hoverTarget, "99 ms into the return")
        session = session.resolveHover(layout, gapAbove, hysteresisPx, 164L)
        assertEquals(HierarchyDropTarget.TopLevelInsertion(2L), session.hoverTarget)
    }

    @Test
    fun `a finger at the centre of the first row's band drops into that row, with the top zone present`() {
        val model = ListModel(leaves(60))
        val layout = model.layoutAt(0f)
        val row = layout.rows.first { it.rowId == 1L }

        val session = startHierarchyDrag(60L, model.baseline, grabOffsetPx = 0f)
            .resolveHover(layout, fingerY = (row.top + row.bottom) / 2f, hysteresisPx = hysteresisPx, frameMillis = 0L)

        assertEquals(HierarchyDropTarget.ParentRow(1L), session.hoverTarget)
    }

    @Test
    fun `a hold at 8 dp from the top of the list drops at the top of the list`() {
        val model = ListModel(leaves(60))
        val layout = model.layoutAt(0f)

        val session = startHierarchyDrag(60L, model.baseline, grabOffsetPx = 0f)
            .resolveHover(layout, fingerY = 8f, hysteresisPx = hysteresisPx, frameMillis = 0L)

        assertEquals(HierarchyDropTarget.TopLevelInsertion(1L), session.hoverTarget)
    }

    @Test
    fun `a group drag over a non-final child gap of its origin anchor is disallowed, and the final gap is its origin`() {
        val model = ListModel(
            listOf(
                EffectiveHierarchyGroup(item(1), listOf(item(2, "stable-1"), item(3, "stable-1"))),
                EffectiveHierarchyGroup(item(6), listOf(item(7, "stable-6"))),
                EffectiveHierarchyGroup(item(4), emptyList()),
            ),
        )
        val layout = model.fullLayout()
        val session = startHierarchyDrag(6L, model.baseline, grabOffsetPx = 0f)

        // Pantry is the row above the group's slot, so its child gaps are the group's origin anchor.
        val middle = layout.centreOf(HierarchyDropTarget.ChildInsertion(1L, beforeChildRowId = 3L))
        val refused = session.resolveHover(layout, middle, hysteresisPx = 0f, frameMillis = 0L)
        assertTrue(refused.disallowed)
        assertNull(refused.placement)

        val final = layout.centreOf(HierarchyDropTarget.ChildInsertion(1L, beforeChildRowId = null))
        val origin = session.resolveHover(layout, final, hysteresisPx = 0f, frameMillis = 0L)
        assertFalse(origin.disallowed)
        assertNull(origin.placement)
    }

    @Test
    fun `bottom edge autoscrolls a 60-row list to the end with the finger still, then the end zone takes the drop`() {
        val model = ListModel(leaves(60))

        val run = model.drag(sourceId = 1L, startScroll = 0f, frames = 400) { 780f }

        assertEquals(model.maxScroll(), run.scroll)
        assertEquals(HierarchyDropTarget.TopLevelInsertion(null), run.session.hoverTarget)
        assertEquals((2L..60L).toList() + 1L, orderOf(run.session.releasePlacement()!!))
    }

    @Test
    fun `top edge autoscrolls to the start and the first top gap takes the drop`() {
        val model = ListModel(leaves(60))

        // Lifted mid-list, then moved to the top edge: the edge arms on the move (M16).
        val run = model.drag(sourceId = 60L, startScroll = model.maxScroll(), frames = 400) { frame ->
            if (frame == 0) 400f else 4f
        }

        assertEquals(0f, run.scroll)
        assertEquals(HierarchyDropTarget.TopLevelInsertion(1L), run.session.hoverTarget)
        assertEquals(listOf(60L) + (1L..59L), orderOf(run.session.releasePlacement()!!))
    }

    @Test
    fun `unparented first row reaches an expanded parent below the fold with nothing collapsed and becomes its last sub-item`() {
        // 40 leaves, then Pantry (100) with children 101 and 102 below the fold. Source 1 is off-screen there.
        val groups = leaves(40) + EffectiveHierarchyGroup(
            item(100),
            listOf(item(101, "stable-100"), item(102, "stable-100")),
        )
        val model = ListModel(groups)
        assertTrue(model.layoutAt(0f).rows.none { it.rowId == 100L })

        val layout = model.layoutAt(model.maxScroll())
        val pantry = layout.rows.single { it.rowId == 100L }
        val session = startHierarchyDrag(1L, model.baseline, grabOffsetPx = 0f)
            .resolveHover(layout, fingerY = (pantry.top + pantry.bottom) / 2f, hysteresisPx = hysteresisPx, frameMillis = 0L)

        assertEquals(HierarchyDropTarget.ParentRow(100L), session.hoverTarget)
        assertEquals(listOf(101L, 102L, 1L), childrenOf(session.releasePlacement()!!, 100L))
    }

    @Test
    fun `an unparented row dropped into the upper half of a child row lands before that child`() {
        val model = ListModel(pantryAndOrangeJuice())
        val layout = model.fullLayout()
        val rice = layout.rows.single { it.rowId == 2L }

        val session = startHierarchyDrag(4L, model.baseline, grabOffsetPx = 0f)
            .resolveHover(layout, fingerY = rice.top + 10f, hysteresisPx = hysteresisPx, frameMillis = 0L)

        assertEquals(HierarchyDropTarget.ChildInsertion(1L, beforeChildRowId = 2L), session.hoverTarget)
        assertEquals(listOf(4L, 2L, 3L), childrenOf(session.releasePlacement()!!, 1L))
    }

    @Test
    fun `release commits exactly the highlighted placement for 1000 random finger paths`() {
        val groups = mixedList()
        val model = ListModel(groups)
        val layout = model.fullLayout()
        val random = Random(2394)
        val sourceIds = listOf(1L, 2L, 4L, 5L, 6L, 7L, 8L)
        val allIds = groups.flatMap { listOf(it.parent.id) + it.children.map { c -> c.id } }.sorted()

        repeat(1000) {
            val sourceId = sourceIds.random(random)
            var finger = random.nextFloat() * model.contentPx
            var session = startHierarchyDrag(sourceId, model.baseline, grabOffsetPx = 0f)
            repeat(200) { step ->
                if (random.nextInt(4) != 0) {
                    finger = (finger + random.nextFloat() * 240f - 120f).coerceIn(0f, model.contentPx - paddingPx)
                }
                session = session.resolveHover(layout, finger, hysteresisPx, frameMillis = step * frameMs)
                session.placement?.let { placement ->
                    assertEquals(
                        allIds,
                        placement.resultGroups.flatMap { g -> listOf(g.parent.id) + g.children.map { c -> c.id } }.sorted(),
                    )
                    // A group never nests: no child of any group is itself a parent with children.
                    placement.resultGroups.forEach { group ->
                        group.children.forEach { child ->
                            assertTrue(placement.resultGroups.none { it.parent.id == child.id && it.children.isNotEmpty() })
                        }
                    }
                }
            }
            // Release commits exactly the placement the UI highlights (chip, line and highlight read session.placement).
            assertEquals(session.placement, session.releasePlacement())
        }
    }

    @Test
    fun `a collapsed group above a neighbour keeps its children when the neighbour drops above it`() {
        val model = ListModel(pantryAndOrangeJuice(), collapsed = setOf("stable-1"))
        val pantry = model.fullLayout().rows.single { it.rowId == 1L }
        val session = startHierarchyDrag(4L, model.baseline, grabOffsetPx = 0f)
            .resolveHover(model.fullLayout(), fingerY = pantry.top + 10f, hysteresisPx = hysteresisPx, frameMillis = 0L)

        assertEquals(HierarchyDropTarget.TopLevelInsertion(1L), session.hoverTarget)
        val placement = session.releasePlacement()!!
        assertEquals(listOf(4L, 1L), orderOf(placement))
        assertEquals(listOf(2L, 3L), childrenOf(placement, 1L))
    }

    @Test
    fun `a collapsed group dropped on the end keeps its children and moves as a whole`() {
        val model = ListModel(pantryAndOrangeJuice(), collapsed = setOf("stable-1"))

        val placement = model.placementFor(1L, HierarchyDropTarget.TopLevelInsertion(null))!!

        assertEquals(listOf(4L, 1L), orderOf(placement))
        assertEquals(listOf(2L, 3L), childrenOf(placement, 1L))
    }

    @Test
    fun `a group over a child gap is disallowed and release commits nothing`() {
        val model = ListModel(mixedList())
        val layout = model.fullLayout()
        // Zed's last child (7) ends at a child gap; Pantry is a group and may not nest there.
        val zedChild = layout.rows.single { it.rowId == 7L }
        val session = startHierarchyDrag(1L, model.baseline, grabOffsetPx = 0f)
            .resolveHover(layout, fingerY = zedChild.bottom + 2f, hysteresisPx = hysteresisPx, frameMillis = 0L)

        assertEquals(HierarchyDropTarget.ChildInsertion(6L, beforeChildRowId = null), session.hoverTarget)
        assertTrue(session.disallowed)
        assertNull(session.placement)
        assertNull(session.releasePlacement())
    }
}
