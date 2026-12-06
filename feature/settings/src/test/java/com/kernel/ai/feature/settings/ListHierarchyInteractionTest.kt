package com.kernel.ai.feature.settings

import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.lists.EffectiveHierarchyGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Hierarchy gestures are split in two: swipe changes depth, drag only changes order.
 * These cover the projection and eligibility rules that decide both.
 */
class ListHierarchyInteractionTest {

    @Test
    fun `hierarchy editing stays available under any sort while the projection is complete`() {
        // Sort is deliberately not part of the rule: handles and gestures stay discoverable under
        // Created/Updated/Name/Due/Favourites, and the first interaction materialises the visible
        // order as the Manual baseline.
        assertTrue(isHierarchyEditingEnabled(ItemFilter.ALL, "", false))
    }

    @Test
    fun `hierarchy editing is disabled when the visible projection is incomplete or ambiguous`() {
        assertFalse(isHierarchyEditingEnabled(ItemFilter.ALL, "milk", false))
        assertFalse(isHierarchyEditingEnabled(ItemFilter.FAVOURITES_ONLY, "", false))
        assertFalse(isHierarchyEditingEnabled(ItemFilter.ACTIVE_ONLY, "", false))
        assertFalse(isHierarchyEditingEnabled(ItemFilter.COMPLETED_ONLY, "", false))
        assertFalse(isHierarchyEditingEnabled(ItemFilter.ALL, "", true))
    }

    @Test
    fun `top-level insertion moves a row to the exact root gap`() {
        val first = item(1)
        val second = item(2)
        val dragged = item(3)
        val groups = listOf(first, second, dragged).map { EffectiveHierarchyGroup(it, emptyList()) }

        val placement = (hierarchyPlacementResult(
            completeGroups = groups,
            visibleGroups = groups,
            collapsedParentItemIds = emptySet(),
            draggedRowId = dragged.id,
            target = HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = second.id),
        ) as? HierarchyPlacementResult.Placed)?.placement

        assertEquals(listOf(1L, 3L, 2L), placement?.resultGroups?.map { it.parent.id })
        assertNull(placement?.parentItemId)
        assertEquals(first.orderKey, placement?.lowerOrderKey)
        assertEquals(second.orderKey, placement?.upperOrderKey)
    }

    @Test
    fun `dropping on a collapsed parent appends after its complete hidden child sequence`() {
        val parent = item(1)
        val first = item(2, parentItemId = parent.itemId)
        val second = item(3, parentItemId = parent.itemId)
        val dragged = item(4)
        val complete = listOf(
            EffectiveHierarchyGroup(parent, listOf(first, second)),
            EffectiveHierarchyGroup(dragged, emptyList()),
        )
        val collapsed = setOf(parent.itemId)
        val visible = visibleHierarchyGroups(complete, collapsed, "")

        val placement = (hierarchyPlacementResult(
            completeGroups = complete,
            visibleGroups = visible,
            collapsedParentItemIds = collapsed,
            draggedRowId = dragged.id,
            target = HierarchyDropTarget.ParentRow(parent.id),
        ) as? HierarchyPlacementResult.Placed)?.placement

        assertEquals(listOf(2L, 3L, 4L), placement?.resultGroups?.first()?.children?.map { it.id })
        assertEquals(parent.itemId, placement?.parentItemId)
        assertEquals(second.orderKey, placement?.lowerOrderKey)
        assertNull(placement?.upperOrderKey)
        assertTrue(placement?.reparents == true)

        val dragPreview = placement?.resultGroups?.let {
            visibleHierarchyGroups(
                it,
                collapsed,
                searchQuery = "",
                previewedChildRowId = dragged.id,
            )
        }
        val committedProjection = placement?.resultGroups?.let {
            visibleHierarchyGroups(it, collapsed, searchQuery = "")
        }
        assertEquals(listOf(dragged.id), dragPreview?.firstOrNull()?.children?.map { it.id })
        assertEquals(emptyList<Long>(), committedProjection?.firstOrNull()?.children?.map { it.id })
        assertEquals(setOf(parent.itemId), collapsed)
    }

    @Test
    fun `child insertion preview keeps the dragged row visible in a collapsed destination`() {
        val parent = item(1)
        val hiddenChild = item(2, parentItemId = parent.itemId)
        val dragged = item(3)
        val complete = listOf(
            EffectiveHierarchyGroup(parent, listOf(hiddenChild)),
            EffectiveHierarchyGroup(dragged, emptyList()),
        )
        val collapsed = setOf(parent.itemId)
        val visible = visibleHierarchyGroups(complete, collapsed, "")

        val placement = (hierarchyPlacementResult(
            completeGroups = complete,
            visibleGroups = visible,
            collapsedParentItemIds = collapsed,
            draggedRowId = dragged.id,
            target = HierarchyDropTarget.ChildInsertion(parent.id, beforeChildRowId = null),
        ) as? HierarchyPlacementResult.Placed)?.placement

        val preview = hierarchyGroupsForDragPreview(
            placement = placement,
            visibleGroups = visible,
            collapsedParentItemIds = collapsed,
            searchQuery = "",
        )

        assertEquals(listOf(dragged.id), preview.single().children.map { it.id })
    }

    @Test
    fun `reparenting an existing child onto a lower collapsed parent appends it last`() {
        val sourceParent = item(1)
        val dragged = item(2, parentItemId = sourceParent.itemId)
        val destinationParent = item(3)
        val existingChild = item(4, parentItemId = destinationParent.itemId)
        val complete = listOf(
            EffectiveHierarchyGroup(sourceParent, listOf(dragged)),
            EffectiveHierarchyGroup(destinationParent, listOf(existingChild)),
        )
        val collapsed = setOf(destinationParent.itemId)
        val visible = visibleHierarchyGroups(complete, collapsed, searchQuery = "")

        val placement = (hierarchyPlacementResult(
            completeGroups = complete,
            visibleGroups = visible,
            collapsedParentItemIds = collapsed,
            draggedRowId = dragged.id,
            target = HierarchyDropTarget.ParentRow(destinationParent.id),
        ) as? HierarchyPlacementResult.Placed)?.placement

        assertEquals(listOf(1L, 3L), placement?.resultGroups?.map { it.parent.id })
        assertEquals(
            listOf(existingChild.id, dragged.id),
            placement?.resultGroups?.last()?.children?.map { it.id },
        )
        assertEquals(destinationParent.itemId, placement?.parentItemId)
        assertEquals(existingChild.orderKey, placement?.lowerOrderKey)
        assertNull(placement?.upperOrderKey)
        assertTrue(placement?.reparents == true)
    }

    @Test
    fun `child insertion indicator inserts before the exact expanded sibling`() {
        val parent = item(1)
        val first = item(2, parentItemId = parent.itemId)
        val second = item(3, parentItemId = parent.itemId)
        val dragged = item(4)
        val groups = listOf(
            EffectiveHierarchyGroup(parent, listOf(first, second)),
            EffectiveHierarchyGroup(dragged, emptyList()),
        )

        val placement = (hierarchyPlacementResult(
            completeGroups = groups,
            visibleGroups = groups,
            collapsedParentItemIds = emptySet(),
            draggedRowId = dragged.id,
            target = HierarchyDropTarget.ChildInsertion(parent.id, second.id),
        ) as? HierarchyPlacementResult.Placed)?.placement

        assertEquals(listOf(2L, 4L, 3L), placement?.resultGroups?.first()?.children?.map { it.id })
        assertEquals(parent.itemId, placement?.parentItemId)
        assertEquals(first.orderKey, placement?.lowerOrderKey)
        assertEquals(second.orderKey, placement?.upperOrderKey)
    }

    @Test
    fun `prospective parent highlight covers parent-row and reparenting child-insertion targets`() {
        val sourceParent = item(1)
        val dragged = item(2, parentItemId = sourceParent.itemId)
        val destination = item(3)
        val groups = listOf(
            EffectiveHierarchyGroup(sourceParent, listOf(dragged)),
            EffectiveHierarchyGroup(destination, emptyList()),
        )
        val crossGroupInsertion = (hierarchyPlacementResult(
            completeGroups = groups,
            visibleGroups = groups,
            collapsedParentItemIds = emptySet(),
            draggedRowId = dragged.id,
            target = HierarchyDropTarget.ChildInsertion(destination.id, beforeChildRowId = null),
        ) as? HierarchyPlacementResult.Placed)?.placement

        assertTrue(crossGroupInsertion?.reparents == true)
        assertEquals(destination.id, hierarchyDropTargetHighlightParentRowId(crossGroupInsertion))

        val sameParent = listOf(EffectiveHierarchyGroup(sourceParent, listOf(dragged)))
        val parentRowTarget = (hierarchyPlacementResult(
            completeGroups = sameParent,
            visibleGroups = sameParent,
            collapsedParentItemIds = emptySet(),
            draggedRowId = dragged.id,
            target = HierarchyDropTarget.ParentRow(sourceParent.id),
        ) as? HierarchyPlacementResult.Placed)?.placement
        val sameParentInsertion = (hierarchyPlacementResult(
            completeGroups = sameParent,
            visibleGroups = sameParent,
            collapsedParentItemIds = emptySet(),
            draggedRowId = dragged.id,
            target = HierarchyDropTarget.ChildInsertion(sourceParent.id, beforeChildRowId = null),
        ) as? HierarchyPlacementResult.Placed)?.placement

        assertFalse(parentRowTarget?.reparents == true)
        assertEquals(sourceParent.id, hierarchyDropTargetHighlightParentRowId(parentRowTarget))
        assertNull(hierarchyDropTargetHighlightParentRowId(sameParentInsertion))
    }

    @Test
    fun `moving a child within its parent preserves ownership and exact sibling order`() {
        val parent = item(1)
        val first = item(2, parentItemId = parent.itemId)
        val second = item(3, parentItemId = parent.itemId)
        val dragged = item(4, parentItemId = parent.itemId)
        val groups = listOf(EffectiveHierarchyGroup(parent, listOf(first, second, dragged)))

        val placement = (hierarchyPlacementResult(
            completeGroups = groups,
            visibleGroups = groups,
            collapsedParentItemIds = emptySet(),
            draggedRowId = dragged.id,
            target = HierarchyDropTarget.ChildInsertion(parent.id, first.id),
        ) as? HierarchyPlacementResult.Placed)?.placement

        assertEquals(listOf(4L, 2L, 3L), placement?.resultGroups?.single()?.children?.map { it.id })
        assertEquals(parent.itemId, placement?.parentItemId)
        assertFalse(placement?.reparents == true)
    }

    @Test
    fun `a parent group dropped on another parent row moves whole and is never flattened into it`() {
        val parent = item(1)
        val child = item(2, parentItemId = parent.itemId)
        val other = item(3)
        val groups = listOf(
            EffectiveHierarchyGroup(parent, listOf(child)),
            EffectiveHierarchyGroup(other, emptyList()),
        )

        val placement = (hierarchyPlacementResult(
            completeGroups = groups,
            visibleGroups = groups,
            collapsedParentItemIds = emptySet(),
            draggedRowId = parent.id,
            target = HierarchyDropTarget.ParentRow(other.id),
        ) as? HierarchyPlacementResult.Placed)?.placement

        assertEquals(listOf(3L, 1L), placement?.resultGroups?.map { it.parent.id })
        assertEquals(listOf(2L), placement?.resultGroups?.last()?.children?.map { it.id })
        assertNull(placement?.parentItemId)
        assertEquals(HierarchyDropTarget.TopLevelInsertion(null), placement?.target)
    }

    @Test
    fun `collapsed children stay in automatic-sort materialisation while root rows reorder`() {
        val parent = item(1)
        val first = item(2, parentItemId = parent.itemId)
        val second = item(3, parentItemId = parent.itemId)
        val dragged = item(4)
        val complete = listOf(
            EffectiveHierarchyGroup(parent, listOf(first, second)),
            EffectiveHierarchyGroup(dragged, emptyList()),
        )
        val collapsed = setOf(parent.itemId)

        val placement = (hierarchyPlacementResult(
            completeGroups = complete,
            visibleGroups = visibleHierarchyGroups(complete, collapsed, ""),
            collapsedParentItemIds = collapsed,
            draggedRowId = dragged.id,
            target = HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = parent.id),
        ) as? HierarchyPlacementResult.Placed)?.placement

        assertEquals(listOf(4L, 1L), placement?.resultGroups?.map { it.parent.id })
        assertEquals(listOf(2L, 3L), placement?.resultGroups?.last()?.children?.map { it.id })
    }

    @Test
    fun `search reveals matching child rows without changing saved collapse IDs`() {
        val parent = item(1)
        val matchingChild = item(2, parentItemId = parent.itemId)
        val collapsed = setOf(parent.itemId)
        val searchProjection = listOf(EffectiveHierarchyGroup(parent, listOf(matchingChild)))

        val visible = visibleHierarchyGroups(searchProjection, collapsed, "matching")

        assertEquals(listOf(matchingChild.id), visible.single().children.map { it.id })
        assertTrue(parent.itemId in collapsed)
    }

    @Test
    fun `make sub-item is offered to a top-level row with a group above it`() {
        val frozen = item(1)
        val iceCream = item(2, parentItemId = frozen.itemId)
        val peas = item(3)
        val groups = listOf(
            EffectiveHierarchyGroup(frozen, listOf(iceCream)),
            EffectiveHierarchyGroup(peas, emptyList()),
        )
        val rows = listOf(frozen, iceCream, peas)

        assertTrue(canMakeSubItemRow(rows, groups, peas.id))
        assertFalse(canMakeSubItemRow(rows, groups, frozen.id), "first group has nothing above it")
        assertFalse(canMakeSubItemRow(rows, groups, iceCream.id), "a child moves to top level instead")
    }

    @Test
    fun `a parent with children can be made a sub-item and is flattened instead`() {
        val frozen = item(1)
        val iceCream = item(2, parentItemId = frozen.itemId)
        val other = item(3)
        val groups = listOf(
            EffectiveHierarchyGroup(frozen, listOf(iceCream)),
            EffectiveHierarchyGroup(other, emptyList()),
        )

        assertFalse(
            canMakeSubItemRow(listOf(frozen, iceCream, other), groups, frozen.id),
            "the first group has nothing above it",
        )
        assertTrue(
            canMakeSubItemRow(listOf(other, frozen, iceCream), groups, frozen.id),
            "a group below another group moves right as a whole and is flattened",
        )
    }

    @Test
    fun `move to top level is offered only to effective children`() {
        val frozen = item(1)
        val iceCream = item(2, parentItemId = frozen.itemId)
        val bakery = item(3)
        val groups = listOf(
            EffectiveHierarchyGroup(frozen, listOf(iceCream)),
            EffectiveHierarchyGroup(bakery, emptyList()),
        )

        assertTrue(canMoveToTopLevelRow(groups, iceCream.id))
        assertFalse(canMoveToTopLevelRow(groups, frozen.id))
        assertFalse(canMoveToTopLevelRow(groups, bakery.id))
    }

    @Test
    fun `an ineligible depth direction never drives handle feedback`() {
        // The first effective top-level row: no group above it, and not a child.
        assertEquals(0f, permittedDepthDisplacement(200f, canMakeSubItem = false, canMoveToTopLevel = false))
        assertEquals(0f, permittedDepthDisplacement(-200f, canMakeSubItem = false, canMoveToTopLevel = false))

        // A later top-level row that is not an effective child cannot move to top level, but its
        // rightward make-sub-item is unaffected.
        assertEquals(0f, permittedDepthDisplacement(-200f, canMakeSubItem = true, canMoveToTopLevel = false))
        assertEquals(200f, permittedDepthDisplacement(200f, canMakeSubItem = true, canMoveToTopLevel = false))
    }

    @Test
    fun `an eligible depth direction still drives handle feedback`() {
        // A later top-level row with a group above it can become a child.
        assertEquals(80f, permittedDepthDisplacement(80f, canMakeSubItem = true, canMoveToTopLevel = false))
        // An effective child can move to top level, and that never enables the rightward side.
        assertEquals(-80f, permittedDepthDisplacement(-80f, canMakeSubItem = false, canMoveToTopLevel = true))
        assertEquals(0f, permittedDepthDisplacement(80f, canMakeSubItem = false, canMoveToTopLevel = true))
    }

    @Test
    fun `reversing an eligible rightward gesture retracts the feedback towards zero`() {
        // Rightwards with a group above: the row may move right.
        assertEquals(200f, permittedDepthDisplacement(200f, canMakeSubItem = true, canMoveToTopLevel = false))
        // Reversing towards the origin keeps the smaller cumulative displacement, so the reveal
        // retracts instead of staying where the outward movement left it.
        assertEquals(40f, permittedDepthDisplacement(40f, canMakeSubItem = true, canMoveToTopLevel = false))
        assertFalse(isDepthCommitReached(40f, commitDistancePx = 120f))
        // Past the origin nothing is revealed, because leftwards is ineligible for this row.
        assertEquals(0f, permittedDepthDisplacement(-60f, canMakeSubItem = true, canMoveToTopLevel = false))
        assertFalse(isDepthCommitReached(0f, commitDistancePx = 120f))
        // Only a displacement that is still past the commit distance commits.
        assertTrue(isDepthCommitReached(200f, commitDistancePx = 120f))
    }

    @Test
    fun `reversing an eligible leftward gesture retracts the feedback towards zero`() {
        // An effective child may move left.
        assertEquals(-200f, permittedDepthDisplacement(-200f, canMakeSubItem = false, canMoveToTopLevel = true))
        assertEquals(-40f, permittedDepthDisplacement(-40f, canMakeSubItem = false, canMoveToTopLevel = true))
        assertFalse(isDepthCommitReached(-40f, commitDistancePx = 120f))
        // Reversing past the origin reveals nothing, because rightwards is ineligible here.
        assertEquals(0f, permittedDepthDisplacement(60f, canMakeSubItem = false, canMoveToTopLevel = true))
        assertFalse(isDepthCommitReached(0f, commitDistancePx = 120f))
        assertTrue(isDepthCommitReached(-200f, commitDistancePx = 120f))
    }

    @Test
    fun `no horizontal movement carries no depth direction`() {
        assertEquals(0f, permittedDepthDisplacement(0f, canMakeSubItem = true, canMoveToTopLevel = true))
        assertFalse(isDepthCommitReached(0f, commitDistancePx = 48f))
    }

    @Test
    fun `vertical handle movement is classified the same whatever the depth eligibility`() {
        val slop = 24f

        // Axis locking is independent of eligibility, so a row that can perform neither depth
        // action still reorders vertically from the same handle.
        assertEquals(MoveAxis.Vertical, moveAxisFor(4f, slop, slop))
        assertEquals(MoveAxis.Horizontal, moveAxisFor(slop, 4f, slop))
        assertEquals(0f, permittedDepthDisplacement(slop, canMakeSubItem = false, canMoveToTopLevel = false))
    }

    @Test
    fun `a move-handle gesture locks to the dominant axis once touch slop is crossed`() {
        val slop = 24f

        assertEquals(MoveAxis.Undecided, moveAxisFor(0f, 0f, slop))
        assertEquals(MoveAxis.Undecided, moveAxisFor(slop - 1f, slop - 1f, slop))

        assertEquals(MoveAxis.Vertical, moveAxisFor(4f, slop, slop))
        assertEquals(MoveAxis.Vertical, moveAxisFor(-4f, -slop * 2f, slop))
        assertEquals(MoveAxis.Horizontal, moveAxisFor(slop, 4f, slop))
        assertEquals(MoveAxis.Horizontal, moveAxisFor(-slop * 2f, 6f, slop))

        // The axis is read from the whole gesture, so it cannot flip once it has been locked.
        assertEquals(MoveAxis.Horizontal, moveAxisFor(slop * 3f, -slop * 2f, slop))
    }

    @Test
    fun `select all follows the projected completed section visibility`() {
        val active = listOf(item(1), item(2))
        val completed = listOf(item(3, checked = true))

        assertEquals(listOf(1L, 2L), visibleSelectableItemIds(active, completed, completedExpanded = false))
        assertEquals(listOf(1L, 2L, 3L), visibleSelectableItemIds(active, completed, completedExpanded = true))
    }

    @Test
    fun `select all excludes children hidden only by a collapsed parent`() {
        val parent = item(1)
        val child = item(2, parentItemId = parent.itemId)
        val standalone = item(3)
        val completeGroups = listOf(
            EffectiveHierarchyGroup(parent, listOf(child)),
            EffectiveHierarchyGroup(standalone, emptyList()),
        )
        val collapsedRows = visibleHierarchyGroups(
            completeGroups,
            collapsedParentItemIds = setOf(parent.itemId),
            searchQuery = "",
        ).flatMap { listOf(it.parent) + it.children }

        assertEquals(
            listOf(parent.id, standalone.id),
            visibleSelectableItemIds(collapsedRows, emptyList(), completedExpanded = false),
        )
        assertEquals(listOf(child.id), completeGroups.first().children.map { it.id })
    }

    @Test
    fun `dropping at the end of a group keeps the dragged child ahead of its ticked sub-items`() {
        val parent = item(1)
        val salt = item(2, parentItemId = parent.itemId)
        val sumac = item(3, parentItemId = parent.itemId, checked = true)
        val dragged = item(4)
        val complete = listOf(
            EffectiveHierarchyGroup(parent, listOf(salt, sumac)),
            EffectiveHierarchyGroup(dragged, emptyList()),
        )
        // The projection hides the ticked sub-item from the active list, so the drag sees only Salt.
        val visible = complete.map { group -> group.copy(children = group.children.filterNot { it.checked }) }

        val placement = (hierarchyPlacementResult(
            completeGroups = complete,
            visibleGroups = visible,
            collapsedParentItemIds = emptySet(),
            draggedRowId = dragged.id,
            target = HierarchyDropTarget.ParentRow(parent.id),
        ) as? HierarchyPlacementResult.Placed)?.placement

        assertEquals(salt.orderKey, placement?.lowerOrderKey)
        assertEquals(sumac.orderKey, placement?.upperOrderKey)
        assertEquals(listOf(2L, 4L, 3L), placement?.resultGroups?.first()?.children?.map { it.id })
        assertEquals(
            listOf(2L, 4L),
            hierarchyGroupsForDragPreview(placement, visible, emptySet(), searchQuery = "")
                .first().children.map { it.id },
        )
    }

    @Test
    fun `settle check ignores a ticked sub-item stored between open siblings`() {
        val parent = item(1)
        val open = item(2, parentItemId = parent.itemId)
        val ticked = item(3, parentItemId = parent.itemId, checked = true)
        val later = item(4, parentItemId = parent.itemId)
        val persisted = listOf(EffectiveHierarchyGroup(parent, listOf(open, ticked, later)))
        // The drop lists the open children first and the ticked child after them.
        val committed = listOf(EffectiveHierarchyGroup(parent, listOf(open, later, ticked)))

        assertTrue(hierarchyPlacementSettled(persisted, committed))
    }

    @Test
    fun `settle check fails when open sub-items are not in the committed order`() {
        val parent = item(1)
        val open = item(2, parentItemId = parent.itemId)
        val ticked = item(3, parentItemId = parent.itemId, checked = true)
        val later = item(4, parentItemId = parent.itemId)
        val persisted = listOf(EffectiveHierarchyGroup(parent, listOf(open, ticked, later)))
        val committed = listOf(EffectiveHierarchyGroup(parent, listOf(later, open, ticked)))

        assertFalse(hierarchyPlacementSettled(persisted, committed))
    }

    @Test
    fun `collapsed parent drags below the next collapsed parent and keeps its children collapsed`() {
        val first = item(1)
        val firstChild = item(2, parentItemId = first.itemId)
        val second = item(3)
        val secondChild = item(4, parentItemId = second.itemId)
        val third = item(5)
        val complete = listOf(
            EffectiveHierarchyGroup(first, listOf(firstChild)),
            EffectiveHierarchyGroup(second, listOf(secondChild)),
            EffectiveHierarchyGroup(third, emptyList()),
        )
        val collapsed = setOf(first.itemId, second.itemId)
        val visible = visibleHierarchyGroups(complete, collapsed, "")

        val placement = (hierarchyPlacementResult(
            completeGroups = complete,
            visibleGroups = visible,
            collapsedParentItemIds = collapsed,
            draggedRowId = first.id,
            target = HierarchyDropTarget.ParentRow(second.id),
        ) as? HierarchyPlacementResult.Placed)?.placement

        assertEquals(listOf(3L, 1L, 5L), placement?.resultGroups?.map { it.parent.id })
        assertEquals(listOf(2L), placement?.resultGroups?.get(1)?.children?.map { it.id })
        assertEquals(HierarchyDropTarget.TopLevelInsertion(third.id), placement?.target)
        assertNull(placement?.parentItemId)
        assertEquals(second.orderKey, placement?.lowerOrderKey)
        assertEquals(third.orderKey, placement?.upperOrderKey)
        assertTrue(placement?.changed == true)
        val preview = visibleHierarchyGroups(placement!!.resultGroups, collapsed, searchQuery = "")
        assertEquals(listOf(3L, 1L, 5L), preview.map { it.parent.id })
        assertEquals(emptyList<Long>(), preview[1].children.map { it.id })
    }

    @Test
    fun `collapsed parent drags above the previous collapsed parent as a whole group`() {
        val first = item(1)
        val firstChild = item(2, parentItemId = first.itemId)
        val second = item(3)
        val secondChild = item(4, parentItemId = second.itemId)
        val third = item(5)
        val thirdChild = item(6, parentItemId = third.itemId)
        val complete = listOf(
            EffectiveHierarchyGroup(first, listOf(firstChild)),
            EffectiveHierarchyGroup(second, listOf(secondChild)),
            EffectiveHierarchyGroup(third, listOf(thirdChild)),
        )
        val collapsed = setOf(first.itemId, second.itemId, third.itemId)
        val visible = visibleHierarchyGroups(complete, collapsed, "")

        val placement = (hierarchyPlacementResult(
            completeGroups = complete,
            visibleGroups = visible,
            collapsedParentItemIds = collapsed,
            draggedRowId = third.id,
            target = HierarchyDropTarget.ParentRow(second.id),
        ) as? HierarchyPlacementResult.Placed)?.placement

        assertEquals(listOf(1L, 5L, 3L), placement?.resultGroups?.map { it.parent.id })
        assertEquals(listOf(6L), placement?.resultGroups?.get(1)?.children?.map { it.id })
        assertEquals(HierarchyDropTarget.TopLevelInsertion(second.id), placement?.target)
        assertNull(placement?.parentItemId)
        assertEquals(first.orderKey, placement?.lowerOrderKey)
        assertEquals(second.orderKey, placement?.upperOrderKey)
        assertTrue(placement?.changed == true)
    }

    @Test
    fun `expanded parent with children drags below a neighbouring parent as a whole group`() {
        val first = item(1)
        val firstChild = item(2, parentItemId = first.itemId)
        val second = item(3)
        val third = item(4)
        val complete = listOf(
            EffectiveHierarchyGroup(first, listOf(firstChild)),
            EffectiveHierarchyGroup(second, emptyList()),
            EffectiveHierarchyGroup(third, emptyList()),
        )
        val visible = visibleHierarchyGroups(complete, emptySet(), "")

        val placement = (hierarchyPlacementResult(
            completeGroups = complete,
            visibleGroups = visible,
            collapsedParentItemIds = emptySet(),
            draggedRowId = first.id,
            target = HierarchyDropTarget.ParentRow(second.id),
        ) as? HierarchyPlacementResult.Placed)?.placement

        assertEquals(listOf(3L, 1L, 4L), placement?.resultGroups?.map { it.parent.id })
        assertEquals(listOf(2L), placement?.resultGroups?.get(1)?.children?.map { it.id })
        assertNull(placement?.parentItemId)
        assertTrue(placement?.reparents == false)
    }

    @Test
    fun `group drag onto its own rows is disallowed so the preview is kept`() {
        val parent = item(1)
        val child = item(2, parentItemId = parent.itemId)
        val other = item(3)
        val complete = listOf(
            EffectiveHierarchyGroup(parent, listOf(child)),
            EffectiveHierarchyGroup(other, emptyList()),
        )
        val visible = visibleHierarchyGroups(complete, emptySet(), "")

        assertEquals(
            HierarchyPlacementResult.Disallowed,
            hierarchyPlacementResult(
                complete, visible, emptySet(), parent.id,
                HierarchyDropTarget.ParentRow(parent.id),
            ),
        )
        assertEquals(
            HierarchyPlacementResult.Disallowed,
            hierarchyPlacementResult(
                complete, visible, emptySet(), parent.id,
                HierarchyDropTarget.ChildInsertion(parent.id, beforeChildRowId = child.id),
            ),
        )
        assertEquals(
            HierarchyPlacementResult.Disallowed,
            hierarchyPlacementResult(
                complete, visible, emptySet(), parent.id,
                HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = parent.id),
            ),
        )
    }

    @Test
    fun `a target that cannot take the row is disallowed rather than the original position`() {
        val parent = item(1)
        val child = item(2, parentItemId = parent.itemId)
        val other = item(3)
        val complete = listOf(
            EffectiveHierarchyGroup(parent, listOf(child)),
            EffectiveHierarchyGroup(other, emptyList()),
        )
        val visible = visibleHierarchyGroups(complete, emptySet(), "")

        assertEquals(
            HierarchyPlacementResult.Disallowed,
            hierarchyPlacementResult(
                complete, visible, emptySet(), other.id,
                HierarchyDropTarget.ChildInsertion(parent.id, beforeChildRowId = 999L),
            ),
        )
    }

    @Test
    fun `a swapped group keeps its preview when the finger then hovers its own rows`() {
        val drag = collapsedThreeGroupDrag(draggedRow = 1L)

        drag.hover(HierarchyDropTarget.ParentRow(3L))
        assertEquals(listOf(3L, 1L, 5L), drag.order)
        drag.hover(HierarchyDropTarget.ParentRow(1L))
        drag.hover(HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = 1L))
        drag.hover(HierarchyDropTarget.ChildInsertion(1L, beforeChildRowId = null))

        assertTrue(drag.preview != null)
        assertEquals(listOf(3L, 1L, 5L), drag.order)
    }

    @Test
    fun `dragging down past two groups and back to the start restores the original order`() {
        val drag = collapsedThreeGroupDrag(draggedRow = 1L)

        drag.hover(HierarchyDropTarget.ParentRow(3L))
        assertEquals(listOf(3L, 1L, 5L), drag.order)
        drag.hover(HierarchyDropTarget.ParentRow(5L))
        assertEquals(listOf(3L, 5L, 1L), drag.order)
        drag.hover(HierarchyDropTarget.ParentRow(3L))

        assertEquals(listOf(1L, 3L, 5L), drag.order)
        assertFalse(drag.preview?.changed == true)
    }

    @Test
    fun `dragging up then back to the origin gap clears the preview`() {
        val drag = collapsedThreeGroupDrag(draggedRow = 5L)

        drag.hover(HierarchyDropTarget.ParentRow(3L))
        drag.hover(HierarchyDropTarget.ParentRow(1L))
        assertEquals(listOf(5L, 1L, 3L), drag.order)
        drag.hover(HierarchyDropTarget.ParentRow(1L))
        assertEquals(listOf(1L, 5L, 3L), drag.order)
        drag.hover(HierarchyDropTarget.ChildInsertion(3L, beforeChildRowId = null))

        assertNull(drag.preview)
        assertEquals(listOf(1L, 3L, 5L), drag.order)
    }

    @Test
    fun `dragging down then back to the origin gap clears the preview`() {
        val drag = collapsedThreeGroupDrag(draggedRow = 3L)

        drag.hover(HierarchyDropTarget.ParentRow(5L))
        assertEquals(listOf(1L, 5L, 3L), drag.order)
        drag.hover(HierarchyDropTarget.ChildInsertion(1L, beforeChildRowId = null))

        assertNull(drag.preview)
        assertEquals(listOf(1L, 3L, 5L), drag.order)
    }

    @Test
    fun `jiggling at the origin after returning keeps the preview cleared`() {
        val drag = collapsedThreeGroupDrag(draggedRow = 3L)

        drag.hover(HierarchyDropTarget.ParentRow(5L))
        drag.hover(HierarchyDropTarget.ChildInsertion(1L, beforeChildRowId = null))
        repeat(3) {
            drag.hover(HierarchyDropTarget.ChildInsertion(1L, beforeChildRowId = null))
            drag.hover(HierarchyDropTarget.ParentRow(3L))
        }

        assertNull(drag.preview)
        assertEquals(listOf(1L, 3L, 5L), drag.order)
    }

    @Test
    fun `returning onto the origin gap while a swapped preview shows clears it`() {
        val drag = collapsedThreeGroupDrag(draggedRow = 5L)

        drag.hover(HierarchyDropTarget.ParentRow(3L))
        assertEquals(listOf(1L, 5L, 3L), drag.order)
        drag.hover(HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = 3L))

        assertNull(drag.preview)
        assertEquals(listOf(1L, 3L, 5L), drag.order)
    }

    @Test
    fun `dragging up does not swap until the finger reaches the group above's row`() {
        val drag = collapsedThreeGroupDrag(draggedRow = 5L)

        drag.hover(HierarchyDropTarget.ChildInsertion(3L, beforeChildRowId = null))
        drag.hover(HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = 5L))
        drag.hover(HierarchyDropTarget.ChildInsertion(5L, beforeChildRowId = null))
        assertNull(drag.preview)

        drag.hover(HierarchyDropTarget.ParentRow(3L))
        assertEquals(listOf(1L, 5L, 3L), drag.order)
    }

    @Test
    fun `expanded parent over a neighbour's child rows keeps its preview`() {
        val drag = expandedDragOverChildRows()

        drag.hover(HierarchyDropTarget.ParentRow(3L))
        assertEquals(listOf(3L, 1L, 6L), drag.order)
        drag.hover(null)
        drag.hover(HierarchyDropTarget.ChildInsertion(3L, beforeChildRowId = 4L))
        drag.hover(HierarchyDropTarget.ChildInsertion(3L, beforeChildRowId = null))

        assertTrue(drag.preview != null)
        assertEquals(listOf(3L, 1L, 6L), drag.order)
    }

    @Test
    fun `single row dropped on a parent row becomes its last sub-item`() {
        val parent = item(1)
        val firstChild = item(2, parentItemId = parent.itemId)
        val dragged = item(3)
        val groups = listOf(
            EffectiveHierarchyGroup(parent, listOf(firstChild)),
            EffectiveHierarchyGroup(dragged, emptyList()),
        )
        val drag = Drag(groups, draggedRowId = dragged.id)

        drag.hover(null)
        drag.hover(HierarchyDropTarget.ParentRow(parent.id))

        assertEquals(listOf(2L, 3L), drag.preview?.resultGroups?.single()?.children?.map { it.id })
        assertEquals(parent.itemId, drag.preview?.parentItemId)
    }

    @Test
    fun `single row dropped on the last parent's row or its trailing gap becomes that parent's last sub-item`() {
        val first = item(1)
        val firstChild = item(2, parentItemId = first.itemId)
        val dragged = item(3)
        val last = item(4)
        val lastChild = item(5, parentItemId = last.itemId)
        val groups = listOf(
            EffectiveHierarchyGroup(first, listOf(firstChild)),
            EffectiveHierarchyGroup(dragged, emptyList()),
            EffectiveHierarchyGroup(last, listOf(lastChild)),
        )
        val onRow = Drag(groups, draggedRowId = dragged.id)
        onRow.hover(HierarchyDropTarget.ParentRow(last.id))
        val onTrailingGap = Drag(groups, draggedRowId = dragged.id)
        onTrailingGap.hover(HierarchyDropTarget.ChildInsertion(last.id, beforeChildRowId = null))

        listOf(onRow, onTrailingGap).forEach { drag ->
            assertEquals(listOf(5L, 3L), drag.preview?.resultGroups?.last()?.children?.map { it.id })
            assertEquals(last.itemId, drag.preview?.parentItemId)
        }
    }

    @Test
    fun `single row disallowed target clears its preview`() {
        val parent = item(1)
        val child = item(2, parentItemId = parent.itemId)
        val dragged = item(3)
        val groups = listOf(
            EffectiveHierarchyGroup(parent, listOf(child)),
            EffectiveHierarchyGroup(dragged, emptyList()),
        )
        val drag = Drag(groups, draggedRowId = dragged.id)

        drag.hover(HierarchyDropTarget.ParentRow(parent.id))
        assertTrue(drag.preview != null)
        drag.hover(HierarchyDropTarget.ChildInsertion(parent.id, beforeChildRowId = 999L))

        assertNull(drag.preview)
    }

    @Test
    fun `an expanded parent with children drags above a neighbouring parent as a whole group`() {
        val first = item(1)
        val second = item(2)
        val secondChild = item(3, parentItemId = second.itemId)
        val third = item(4)
        val complete = listOf(
            EffectiveHierarchyGroup(first, emptyList()),
            EffectiveHierarchyGroup(second, listOf(secondChild)),
            EffectiveHierarchyGroup(third, emptyList()),
        )

        val placement = (hierarchyPlacementResult(
            completeGroups = complete,
            visibleGroups = complete,
            collapsedParentItemIds = emptySet(),
            draggedRowId = second.id,
            target = HierarchyDropTarget.ParentRow(first.id),
        ) as? HierarchyPlacementResult.Placed)?.placement

        assertEquals(listOf(2L, 1L, 4L), placement?.resultGroups?.map { it.parent.id })
        assertEquals(listOf(3L), placement?.resultGroups?.get(0)?.children?.map { it.id })
        assertNull(placement?.parentItemId)
        assertTrue(placement?.changed == true)
    }

    @Test
    fun `a collapsed group keeps its preview over a non-anchor parent's child gap`() {
        val drag = collapsedThreeGroupDrag(draggedRow = 5L)

        drag.hover(HierarchyDropTarget.ParentRow(1L))
        assertEquals(listOf(5L, 1L, 3L), drag.order)
        drag.hover(HierarchyDropTarget.ChildInsertion(1L, beforeChildRowId = null))

        assertTrue(drag.preview != null)
        assertEquals(listOf(5L, 1L, 3L), drag.order)
    }

    @Test
    fun `a group dropped on a top gap that leaves the baseline order keeps its original placement`() {
        val first = item(1)
        val firstChild = item(2, parentItemId = first.itemId)
        val second = item(3)
        val third = item(4)
        val complete = listOf(
            EffectiveHierarchyGroup(first, listOf(firstChild)),
            EffectiveHierarchyGroup(second, emptyList()),
            EffectiveHierarchyGroup(third, emptyList()),
        )

        val result = hierarchyPlacementResult(
            completeGroups = complete,
            visibleGroups = complete,
            collapsedParentItemIds = emptySet(),
            draggedRowId = first.id,
            target = HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = second.id),
        )

        assertEquals(HierarchyPlacementResult.Original, result)
    }

    @Test
    fun `a group drag disables only the gaps that cannot move it, and keeps its parent rows`() {
        val first = item(1)
        val firstChild = item(2, parentItemId = first.itemId)
        val second = item(3)
        val secondChild = item(4, parentItemId = second.itemId)
        val third = item(5)
        val groups = listOf(
            EffectiveHierarchyGroup(first, listOf(firstChild)),
            EffectiveHierarchyGroup(second, listOf(secondChild)),
            EffectiveHierarchyGroup(third, emptyList()),
        )
        fun enabled(insertionTarget: HierarchyDropTarget?, isChildRow: Boolean = false) =
            isActiveEntryEnabledForDrag(
                groupDragSourceId = first.id,
                previewGroups = groups,
                isChildRow = isChildRow,
                insertionTarget = insertionTarget,
            )

        assertTrue(enabled(insertionTarget = null))
        assertFalse(enabled(insertionTarget = null, isChildRow = true))
        assertFalse(enabled(HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = first.id)))
        assertFalse(enabled(HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = second.id)))
        assertTrue(enabled(HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = third.id)))
        assertFalse(enabled(HierarchyDropTarget.ChildInsertion(first.id, beforeChildRowId = null)))
        assertFalse(enabled(HierarchyDropTarget.ParentRow(second.id)))
    }

    @Test
    fun `the end gap is disabled only when the dragged group is the last one`() {
        val first = item(1)
        val second = item(2)
        val secondChild = item(3, parentItemId = second.itemId)
        val groups = listOf(
            EffectiveHierarchyGroup(first, emptyList()),
            EffectiveHierarchyGroup(second, listOf(secondChild)),
        )
        val endGap = HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = null)

        assertFalse(
            isActiveEntryEnabledForDrag(second.id, groups, isChildRow = false, insertionTarget = endGap),
        )
        assertTrue(
            isActiveEntryEnabledForDrag(first.id, groups, isChildRow = false, insertionTarget = endGap),
        )
    }

    @Test
    fun `a single-row drag disables no entries`() {
        val first = item(1)
        val groups = listOf(EffectiveHierarchyGroup(first, emptyList()))

        assertTrue(
            isActiveEntryEnabledForDrag(
                groupDragSourceId = null,
                previewGroups = groups,
                isChildRow = true,
                insertionTarget = HierarchyDropTarget.ChildInsertion(first.id, beforeChildRowId = null),
            ),
        )
    }

    @Test
    fun `a moved preview disables the gap below the dragged group and keeps the gap above it`() {
        val first = item(1)
        val second = item(2)
        val third = item(3)
        val movedGroups = listOf(
            EffectiveHierarchyGroup(second, emptyList()),
            EffectiveHierarchyGroup(first, emptyList()),
            EffectiveHierarchyGroup(third, emptyList()),
        )

        fun enabled(target: HierarchyDropTarget) = isActiveEntryEnabledForDrag(
            groupDragSourceId = first.id,
            previewGroups = movedGroups,
            isChildRow = false,
            insertionTarget = target,
        )

        assertFalse(enabled(HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = third.id)))
        assertTrue(enabled(HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = second.id)))
    }

    @Test
    fun `a single-row drag keeps the last top-level row's trailing gaps and its own parent row as targets`() {
        val first = item(1)
        val firstChild = item(2, parentItemId = first.itemId)
        val second = item(3)
        val third = item(4)
        val groups = listOf(
            EffectiveHierarchyGroup(first, listOf(firstChild)),
            EffectiveHierarchyGroup(second, emptyList()),
            EffectiveHierarchyGroup(third, emptyList()),
        )
        fun enabled(target: HierarchyDropTarget?, singleRowId: Long? = second.id) =
            isActiveEntryEnabledForDrag(
                groupDragSourceId = null,
                previewGroups = groups,
                isChildRow = false,
                insertionTarget = target,
                singleRowDragSourceId = singleRowId,
            )

        assertTrue(enabled(HierarchyDropTarget.ChildInsertion(third.id, beforeChildRowId = null)))
        assertTrue(enabled(HierarchyDropTarget.ParentRow(third.id)))
        assertTrue(enabled(HierarchyDropTarget.ChildInsertion(first.id, beforeChildRowId = null)))
        assertTrue(enabled(HierarchyDropTarget.ParentRow(first.id)))
        assertTrue(enabled(null))
        assertTrue(enabled(HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = null)))
        assertTrue(enabled(HierarchyDropTarget.ChildInsertion(third.id, beforeChildRowId = null), singleRowId = null))
        // Item entries carry their parent row as rowDropTarget; the last row's own row stays a target too.
        fun itemEnabled(rowDropTarget: HierarchyDropTarget) =
            isActiveEntryEnabledForDrag(
                groupDragSourceId = null,
                previewGroups = groups,
                isChildRow = false,
                insertionTarget = null,
                singleRowDragSourceId = second.id,
                rowDropTarget = rowDropTarget,
            )
        assertTrue(itemEnabled(HierarchyDropTarget.ParentRow(third.id)))
        assertTrue(itemEnabled(HierarchyDropTarget.ParentRow(first.id)))
    }

    @Test
    fun `single-row end guard follows the moved preview not the baseline order`() {
        val first = item(1)
        val second = item(2)
        val third = item(3)
        // Preview after the dragged row (second) has moved past third: second is now the last row.
        val movedPreview = listOf(
            EffectiveHierarchyGroup(first, emptyList()),
            EffectiveHierarchyGroup(third, emptyList()),
            EffectiveHierarchyGroup(second, emptyList()),
        )
        fun itemEnabled(rowId: Long) =
            isActiveEntryEnabledForDrag(
                groupDragSourceId = null,
                previewGroups = movedPreview,
                isChildRow = false,
                insertionTarget = null,
                singleRowDragSourceId = second.id,
                rowDropTarget = HierarchyDropTarget.ParentRow(rowId),
            )

        assertFalse(itemEnabled(second.id))
        assertTrue(itemEnabled(third.id))
    }

    @Test
    fun `a single row dropped on the end-of-list target moves to the end`() {
        val first = item(1)
        val firstChild = item(2, parentItemId = first.itemId)
        val second = item(3)
        val third = item(4)
        val complete = listOf(
            EffectiveHierarchyGroup(first, listOf(firstChild)),
            EffectiveHierarchyGroup(second, emptyList()),
            EffectiveHierarchyGroup(third, emptyList()),
        )

        val result = hierarchyPlacementResult(
            completeGroups = complete,
            visibleGroups = complete,
            collapsedParentItemIds = emptySet(),
            draggedRowId = second.id,
            target = HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = null),
        )

        assertEquals(
            HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = null),
            (result as HierarchyPlacementResult.Placed).placement.target,
        )
    }

    @Test
    fun `a group dropped on the end-of-list target moves to the end`() {
        val first = item(1)
        val firstChild = item(2, parentItemId = first.itemId)
        val second = item(3)
        val complete = listOf(
            EffectiveHierarchyGroup(first, listOf(firstChild)),
            EffectiveHierarchyGroup(second, emptyList()),
        )

        val result = hierarchyPlacementResult(
            completeGroups = complete,
            visibleGroups = complete,
            collapsedParentItemIds = emptySet(),
            draggedRowId = first.id,
            target = HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = null),
        )

        assertEquals(
            HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = null),
            (result as HierarchyPlacementResult.Placed).placement.target,
        )
    }

    @Test
    fun `an expanded group drag previews its own group collapsed, as a collapsed group does`() {
        val first = item(1)
        val firstChild = item(2, parentItemId = first.itemId)
        val second = item(3)
        val groups = listOf(
            EffectiveHierarchyGroup(first, listOf(firstChild)),
            EffectiveHierarchyGroup(second, emptyList()),
        )

        val expandedDragPreview = hierarchyGroupsWithDragSourceCollapsed(
            groups = hierarchyGroupsForDragPreview(
                placement = null,
                visibleGroups = groups,
                collapsedParentItemIds = emptySet(),
                searchQuery = "",
            ),
            groupDragSourceId = first.id,
        )
        val collapsedDragPreview = hierarchyGroupsForDragPreview(
            placement = null,
            visibleGroups = groups,
            collapsedParentItemIds = setOf(first.itemId),
            searchQuery = "",
        )

        assertEquals(collapsedDragPreview, expandedDragPreview)
        assertTrue(expandedDragPreview.first().children.isEmpty())
    }

    @Test
    fun `an expanded group keeps its expanded state after the drop`() {
        val first = item(1)
        val firstChild = item(2, parentItemId = first.itemId)
        val second = item(3)
        val groups = listOf(
            EffectiveHierarchyGroup(first, listOf(firstChild)),
            EffectiveHierarchyGroup(second, emptyList()),
        )

        val afterDrop = hierarchyGroupsWithDragSourceCollapsed(
            groups = hierarchyGroupsForDragPreview(
                placement = null,
                visibleGroups = groups,
                collapsedParentItemIds = emptySet(),
                searchQuery = "",
            ),
            groupDragSourceId = null,
        )

        assertEquals(listOf(firstChild.id), afterDrop.first().children.map { it.id })
    }

    /** Three collapsed groups: 1 (child 2), 3 (child 4), 5 (child 6). */
    private fun collapsedThreeGroupDrag(draggedRow: Long): Drag {
        val first = item(1)
        val firstChild = item(2, parentItemId = first.itemId)
        val second = item(3)
        val secondChild = item(4, parentItemId = second.itemId)
        val third = item(5)
        val thirdChild = item(6, parentItemId = third.itemId)
        val groups = listOf(
            EffectiveHierarchyGroup(first, listOf(firstChild)),
            EffectiveHierarchyGroup(second, listOf(secondChild)),
            EffectiveHierarchyGroup(third, listOf(thirdChild)),
        )
        return Drag(groups, draggedRowId = draggedRow, collapsed = groups.map { it.parent.itemId }.toSet())
    }

    /** Expanded groups 1 (child 2), 3 (children 4, 5) and 6, dragging 1. */
    private fun expandedDragOverChildRows(): Drag {
        val first = item(1)
        val firstChild = item(2, parentItemId = first.itemId)
        val second = item(3)
        val secondChildA = item(4, parentItemId = second.itemId)
        val secondChildB = item(5, parentItemId = second.itemId)
        val third = item(6)
        val groups = listOf(
            EffectiveHierarchyGroup(first, listOf(firstChild)),
            EffectiveHierarchyGroup(second, listOf(secondChildA, secondChildB)),
            EffectiveHierarchyGroup(third, emptyList()),
        )
        return Drag(groups, draggedRowId = first.id)
    }

    @Test
    fun `single row dragged up past the first group can drop above it`() {
        val first = item(1)
        val firstChild = item(2, parentItemId = first.itemId)
        val middle = item(3)
        val dragged = item(4)
        val groups = listOf(
            EffectiveHierarchyGroup(first, listOf(firstChild)),
            EffectiveHierarchyGroup(middle, emptyList()),
            EffectiveHierarchyGroup(dragged, emptyList()),
        )
        val drag = Drag(groups, draggedRowId = dragged.id)
        hoverWalk(
            drag,
            groups,
            dragged.id,
            listOf(
                HierarchyDropTarget.ChildInsertion(middle.id, beforeChildRowId = null),
                HierarchyDropTarget.ParentRow(middle.id),
                HierarchyDropTarget.ChildInsertion(first.id, beforeChildRowId = null),
                HierarchyDropTarget.ParentRow(first.id),
                HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = first.id),
            ),
        )

        assertEquals(listOf(4L, 1L, 3L), drag.order)
        assertNull(drag.preview?.parentItemId)
    }

    @Test
    fun `single row dragged up past a first row with no children can drop above it`() {
        val first = item(1)
        val middle = item(3)
        val dragged = item(4)
        val groups = listOf(
            EffectiveHierarchyGroup(first, emptyList()),
            EffectiveHierarchyGroup(middle, emptyList()),
            EffectiveHierarchyGroup(dragged, emptyList()),
        )
        val drag = Drag(groups, draggedRowId = dragged.id)
        hoverWalk(
            drag,
            groups,
            dragged.id,
            listOf(
                HierarchyDropTarget.ChildInsertion(middle.id, beforeChildRowId = null),
                HierarchyDropTarget.ParentRow(middle.id),
                HierarchyDropTarget.ChildInsertion(first.id, beforeChildRowId = null),
                HierarchyDropTarget.ParentRow(first.id),
                HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = first.id),
            ),
        )

        assertEquals(listOf(4L, 1L, 3L), drag.order)
        assertNull(drag.preview?.parentItemId)
    }

    @Test
    fun `single row dragged up onto a middle group then above it stays top-level before that group`() {
        val first = item(1)
        val middle = item(2)
        val middleChild = item(3, parentItemId = middle.itemId)
        val dragged = item(4)
        val groups = listOf(
            EffectiveHierarchyGroup(first, emptyList()),
            EffectiveHierarchyGroup(middle, listOf(middleChild)),
            EffectiveHierarchyGroup(dragged, emptyList()),
        )
        val drag = Drag(groups, draggedRowId = dragged.id)
        hoverWalk(
            drag,
            groups,
            dragged.id,
            listOf(
                HierarchyDropTarget.ParentRow(middle.id),
                HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = middle.id),
            ),
        )

        assertEquals(listOf(1L, 4L, 2L), drag.order)
        assertNull(drag.preview?.parentItemId)
        assertEquals(listOf(3L), drag.preview?.resultGroups?.single { it.parent.id == middle.id }?.children?.map { it.id })
    }

    /** Hovers each target in order, asserting the library would deliver it (its entry is enabled). */
    private fun hoverWalk(
        drag: Drag,
        groups: List<EffectiveHierarchyGroup<ListItemEntity>>,
        draggedId: Long,
        walk: List<HierarchyDropTarget>,
    ) {
        walk.forEach { target ->
            val previewGroups = drag.preview?.resultGroups ?: groups
            assertTrue(
                isActiveEntryEnabledForDrag(
                    groupDragSourceId = null,
                    previewGroups = previewGroups,
                    isChildRow = false,
                    insertionTarget = target,
                    singleRowDragSourceId = draggedId,
                ),
                "target $target must be enabled for the single-row drag",
            )
            drag.hover(target)
        }
    }

    /** Replays hovers as the reorder callback does, carrying the preview from one hover to the next. */
    private class Drag(
        groups: List<EffectiveHierarchyGroup<ListItemEntity>>,
        private val draggedRowId: Long,
        private val collapsed: Set<String> = emptySet(),
    ) {
        private val completeGroups = groups
        private val visibleGroups = visibleHierarchyGroups(groups, collapsed, searchQuery = "")
        var preview: PendingHierarchyPlacement? = null
            private set

        fun hover(target: HierarchyDropTarget?) {
            preview = nextHierarchyDragPreview(
                current = preview,
                completeGroups = completeGroups,
                visibleGroups = visibleGroups,
                collapsedParentItemIds = collapsed,
                draggedRowId = draggedRowId,
                target = target,
            )
        }

        val order: List<Long>
            get() = (preview?.resultGroups ?: visibleGroups).map { it.parent.id }
    }

    private fun item(id: Long, parentItemId: String? = null, checked: Boolean = false) =
        ListItemEntity(
            id = id,
            listId = 1L,
            text = "item-$id",
            itemId = "stable-$id",
            parentItemId = parentItemId,
            checked = checked,
            orderKey = id.toString(),
        )
}
