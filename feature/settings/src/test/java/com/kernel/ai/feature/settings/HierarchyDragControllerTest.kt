package com.kernel.ai.feature.settings

import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.lists.EffectiveHierarchyGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Hover, autoscroll, release and label rules of the own drag controller (#2394). Layouts come from
 * the same [activeHierarchyEntries] the screen renders, stacked at the heights the screen measures:
 * 72 px rows, 6 px insertion gaps and a 48 px end-of-list zone.
 */
class HierarchyDragControllerTest {

    private val gapPx = 6f
    private val rowPx = 72f
    private val endPx = 48f

    /** Stacks [groups] as the list renders them, with the drag's static pre-drag layout. */
    private fun layoutOf(
        groups: List<EffectiveHierarchyGroup<ListItemEntity>>,
        collapsed: Set<String> = emptySet(),
    ): DragLayout {
        val visible = visibleHierarchyGroups(groups, collapsed, searchQuery = "")
        val entries = activeHierarchyEntries(visible, hierarchyEditingEnabled = true, activeParentRowTargetId = null)
        val bounds = HashMap<Any, Pair<Float, Float>>()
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
        return dragLayoutOf(entries) { bounds[it] }
    }

    private fun session(
        groups: List<EffectiveHierarchyGroup<ListItemEntity>>,
        sourceId: Long,
        fingerY: Float,
    ): HierarchyDragSession {
        val visible = visibleHierarchyGroups(groups, emptySet(), searchQuery = "")
        val baseline = HierarchyDragBaseline(visible, groups, emptySet())
        return startHierarchyDrag(sourceId, baseline, fingerY = fingerY, rowTop = 0f)
    }

    /** Three top-level leaf rows 1, 2, 3 with row 1 dragged. Row 2 spans y 84..156. */
    private fun threeLeaves(): List<EffectiveHierarchyGroup<ListItemEntity>> {
        val rows = (1L..3L).map { item(it) }
        return rows.map { EffectiveHierarchyGroup(it, emptyList()) }
    }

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

        assertEquals(listOf(2L, 3L, 4L), placement.resultGroups.single { it.parent.id == 1L }.children.map { it.id })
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

    @Test
    fun `a group dropped on the end gap it already occupies keeps the original order`() {
        val groups = pantryAndOrangeJuice()

        val placement = resolveDragPlacement(
            baselineOf(groups), 4L, HierarchyDropTarget.TopLevelInsertion(null), current = null, groupDrag = false,
        )!!

        assertFalse(placement.changed)
    }
}
