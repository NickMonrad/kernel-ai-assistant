package com.kernel.ai.feature.settings

import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.lists.EffectiveHierarchyGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * Hover, autoscroll, release and label rules of the own drag controller (#2394), with the cases of the
 * plan's test table. A [ListModel] stacks the same [activeHierarchyEntries] the screen renders at the
 * heights the screen measures: 72 px rows, 6 px insertion gaps, a 48 px end-of-list zone and 144 px of
 * padding below it. Autoscroll and the frame loop replay the controller at 16 ms frames.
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

        fun maxScroll(): Float = (contentPx - viewportPx).coerceAtLeast(0f)

        /** Entries that intersect the viewport at [scroll], in viewport pixels. */
        fun layoutAt(scroll: Float, viewport: Float = viewportPx): DragLayout = dragLayoutOf(entries) { key ->
            val (top, bottom) = bounds[key] ?: return@dragLayoutOf null
            (top - scroll to bottom - scroll).takeIf { it.second > 0f && it.first < viewport }
        }

        /** Every entry at scroll 0 with an unbounded viewport: the whole list, for geometry checks. */
        fun fullLayout(): DragLayout = layoutAt(0f, Float.MAX_VALUE)

        /**
         * Runs [frames] of a drag from [startScroll]. Each frame the finger is at [fingerAt], the list
         * autoscrolls by the controller's own step, and the target re-resolves over the visible layout.
         */
        fun drag(sourceId: Long, startScroll: Float, frames: Int, fingerAt: (Int) -> Float): DragRun {
            var scroll = startScroll
            var session = startHierarchyDrag(sourceId, baseline, fingerY = fingerAt(0), rowTop = 0f)
            repeat(frames) { frame ->
                val finger = fingerAt(frame)
                session = session.copy(fingerY = finger)
                val step = autoscrollDeltaPx(finger, 0f, viewportPx, edgePx, maxPxPerSecond, frameMs)
                scroll = (scroll + step).coerceIn(0f, maxScroll())
                session = session.resolveHover(layoutAt(scroll), hysteresisPx)
            }
            return DragRun(session, scroll)
        }
    }

    private class DragRun(val session: HierarchyDragSession, val scroll: Float)

    /** Stacks [groups] as the list renders them, with the drag's static pre-drag layout. */
    private fun layoutOf(
        groups: List<EffectiveHierarchyGroup<ListItemEntity>>,
        collapsed: Set<String> = emptySet(),
    ): DragLayout = ListModel(groups, collapsed).fullLayout()

    private fun session(
        groups: List<EffectiveHierarchyGroup<ListItemEntity>>,
        sourceId: Long,
        fingerY: Float,
    ): HierarchyDragSession = startHierarchyDrag(sourceId, baselineOf(groups), fingerY = fingerY, rowTop = 0f)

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

    private fun baselineOf(groups: List<EffectiveHierarchyGroup<ListItemEntity>>) = HierarchyDragBaseline(
        visibleGroups = groups,
        completeGroups = groups,
        collapsedParentItemIds = emptySet(),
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
        val layout = layoutOf(threeLeaves())

        // Row 2 spans 84..156; its middle half is 102..138.
        assertEquals(
            HierarchyDropTarget.ParentRow(2L),
            hoverTargetAt(layout, fingerY = 120f, sourceRowId = 1L, current = null, hysteresisPx = 8f),
        )
    }

    @Test
    fun `finger in the upper quarter of a top-level row lands in the gap above it`() {
        val layout = layoutOf(threeLeaves())

        assertEquals(
            HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = 2L),
            hoverTargetAt(layout, fingerY = 90f, sourceRowId = 1L, current = null, hysteresisPx = 8f),
        )
    }

    @Test
    fun `the source row's own middle half never drops into itself`() {
        val layout = layoutOf(threeLeaves())

        // Row 1 spans 6..78; its middle half is 24..60, which must not resolve to ParentRow(1).
        val target = hoverTargetAt(layout, fingerY = 40f, sourceRowId = 1L, current = null, hysteresisPx = 8f)

        assertEquals(HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = 1L), target)
        assertNull(resolveDragPlacement(baselineOf(threeLeaves()), 1L, target, null, groupDrag = false))
    }

    @Test
    fun `a parent target holds until the finger leaves its band by the hysteresis`() {
        val layout = layoutOf(threeLeaves())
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
        val groups = pantryAndOrangeJuice()
        val baseline = baselineOf(groups)
        val target = HierarchyDropTarget.ParentRow(1L)
        val placement = resolveDragPlacement(baseline, 4L, target, current = null, groupDrag = false)!!

        assertEquals(listOf(2L, 3L, 4L), childrenOf(placement, 1L))
        assertEquals(HierarchyDropTarget.ChildInsertion(1L, beforeChildRowId = null).lineKey(), target.lineKey())
        assertEquals("Into Pantry, after Pasta", dropTargetLabel(target, baseline))
    }

    @Test
    fun `release commits exactly the target under the finger for a single-row drag`() {
        val groups = threeLeaves()
        val layout = layoutOf(groups)
        var drag = session(groups, sourceId = 1L, fingerY = 0f)
        // Walk the finger down the whole list and back up; the placement must track the target.
        val path = (0..300 step 3).map { it.toFloat() } + (300 downTo 0 step 3).map { it.toFloat() }
        path.forEach { y ->
            drag = drag.copy(fingerY = y).resolveHover(layout, hysteresisPx = 8f)
            drag.placement?.let { placement -> assertEquals(drag.hoverTarget, placement.target) }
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
    fun `a group dropped on the end gap it already occupies keeps the original order`() {
        val groups = pantryAndOrangeJuice()

        val placement = resolveDragPlacement(
            baselineOf(groups), 4L, HierarchyDropTarget.TopLevelInsertion(null), current = null, groupDrag = false,
        )!!

        assertFalse(placement.changed)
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
    fun `holding still on every 1dp of the list for 120 frames never changes the hover target`() {
        val model = ListModel(mixedList())
        val layout = model.fullLayout()

        for (y in 0..(model.contentPx - paddingPx).toInt()) {
            var session = startHierarchyDrag(8L, model.baseline, fingerY = y.toFloat(), rowTop = 0f)
            val first = session.resolveHover(layout, hysteresisPx).hoverTarget
            repeat(120) {
                session = session.resolveHover(layout, hysteresisPx)
                assertEquals(first, session.hoverTarget, "changed at y=$y")
            }
        }
    }

    @Test
    fun `a 3dp jiggle on every 1dp of the list for 120 frames changes the hover target at most once`() {
        val model = ListModel(mixedList())
        val layout = model.fullLayout()

        for (y in 0..(model.contentPx - paddingPx).toInt()) {
            var session = startHierarchyDrag(8L, model.baseline, fingerY = y.toFloat(), rowTop = 0f)
            session = session.resolveHover(layout, hysteresisPx)
            var changes = 0
            repeat(120) { frame ->
                val jiggle = if (frame % 2 == 0) 3f else -3f
                val before = session.hoverTarget
                session = session.copy(fingerY = y + jiggle).resolveHover(layout, hysteresisPx)
                if (session.hoverTarget != before) changes++
            }
            // A band entered by the jiggle changes once and then holds; alternation would change every frame.
            assertTrue(changes <= 1, "alternated $changes times at y=$y")
        }
    }

    @Test
    fun `the hover target changes on the first frame the finger enters a band, including the source's neighbours`() {
        // Source 2 sits between rows 1 and 3, so both of its neighbours are checked.
        val model = ListModel(threeLeaves())
        val layout = model.fullLayout()

        for (row in layout.rows.filter { it.isTopLevel && it.rowId != 2L }) {
            val bandTop = row.top + (row.bottom - row.top) / 4f
            var session = startHierarchyDrag(2L, model.baseline, fingerY = bandTop - 40f, rowTop = 0f)
            session = session.resolveHover(layout, hysteresisPx)
            assertFalse(session.hoverTarget is HierarchyDropTarget.ParentRow)

            session = session.copy(fingerY = bandTop + 0.5f).resolveHover(layout, hysteresisPx)
            assertEquals(HierarchyDropTarget.ParentRow(row.rowId), session.hoverTarget)
        }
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

        val run = model.drag(sourceId = 60L, startScroll = model.maxScroll(), frames = 400) { 4f }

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
        var session = startHierarchyDrag(1L, model.baseline, fingerY = (pantry.top + pantry.bottom) / 2f, rowTop = 0f)
        session = session.resolveHover(layout, hysteresisPx)

        assertEquals(HierarchyDropTarget.ParentRow(100L), session.hoverTarget)
        assertEquals(listOf(101L, 102L, 1L), childrenOf(session.releasePlacement()!!, 100L))
    }

    @Test
    fun `an unparented row dropped into the upper half of a child row lands before that child`() {
        val model = ListModel(pantryAndOrangeJuice())
        val rice = model.fullLayout().rows.single { it.rowId == 2L }
        var session = startHierarchyDrag(4L, model.baseline, fingerY = rice.top + 10f, rowTop = 0f)

        session = session.resolveHover(model.fullLayout(), hysteresisPx)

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
            var session = startHierarchyDrag(sourceId, model.baseline, fingerY = finger, rowTop = 0f)
            repeat(200) {
                if (random.nextInt(4) != 0) {
                    finger = (finger + random.nextFloat() * 240f - 120f).coerceIn(0f, model.contentPx - paddingPx)
                }
                session = session.copy(fingerY = finger).resolveHover(layout, hysteresisPx)
                session.placement?.let { placement ->
                    assertEquals(allIds, placement.resultGroups.flatMap { g -> listOf(g.parent.id) + g.children.map { c -> c.id } }.sorted())
                    // A group never nests: no child of any group is itself a parent with children.
                    placement.resultGroups.forEach { group ->
                        group.children.forEach { child ->
                            assertTrue(placement.resultGroups.none { it.parent.id == child.id && it.children.isNotEmpty() })
                        }
                    }
                }
            }
            // Release commits exactly the placement the UI highlights (chip, line and highlight read session.placement).
            assertEquals(session.placement?.takeIf { it.changed }, session.releasePlacement())
        }
    }

    @Test
    fun `a collapsed group above a neighbour keeps its children when the neighbour drops above it`() {
        val model = ListModel(pantryAndOrangeJuice(), collapsed = setOf("stable-1"))
        val pantry = model.fullLayout().rows.single { it.rowId == 1L }
        val session = startHierarchyDrag(4L, model.baseline, fingerY = pantry.top + 10f, rowTop = 0f)
            .resolveHover(model.fullLayout(), hysteresisPx)

        assertEquals(HierarchyDropTarget.TopLevelInsertion(1L), session.hoverTarget)
        val placement = session.releasePlacement()!!
        assertEquals(listOf(4L, 1L), orderOf(placement))
        assertEquals(listOf(2L, 3L), childrenOf(placement, 1L))
    }

    @Test
    fun `a collapsed group dropped on the end keeps its children and moves as a whole`() {
        val model = ListModel(pantryAndOrangeJuice(), collapsed = setOf("stable-1"))

        val placement = resolveDragPlacement(
            model.baseline, 1L, HierarchyDropTarget.TopLevelInsertion(null), current = null, groupDrag = true,
        )!!

        assertEquals(listOf(4L, 1L), orderOf(placement))
        assertEquals(listOf(2L, 3L), childrenOf(placement, 1L))
    }

    @Test
    fun `a group over a child gap shows not-allowed and release leaves the order unchanged`() {
        val model = ListModel(mixedList())
        val layout = model.fullLayout()
        // Zed's last child (7) ends at a child gap; Pantry is a group and may not nest there.
        val zedChild = layout.rows.single { it.rowId == 7L }
        var session = startHierarchyDrag(1L, model.baseline, fingerY = zedChild.bottom + 2f, rowTop = 0f)
        session = session.resolveHover(layout, hysteresisPx)

        assertEquals(HierarchyDropTarget.ChildInsertion(6L, beforeChildRowId = null), session.hoverTarget)
        assertNull(session.placement)
        assertNull(session.releasePlacement())
    }
}
