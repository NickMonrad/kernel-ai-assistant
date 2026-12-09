package com.kernel.ai.feature.settings

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import com.kernel.ai.core.memory.entity.ListItemEntity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** TalkBack actions on the hierarchy drag handle: the depth moves a swipe would make (#2394). */
class HandleAccessibilityActionsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun handleExposesMakeSubItemAndMoveToTopLevelWhenBothAreAllowed() {
        composeTestRule.setContent {
            ListItemRow(
                item = item(),
                showDragHandle = true,
                onToggle = {},
                onEdit = {},
                onToggleFavourite = {},
                depthAccessibilityActions = depthAccessibilityActions(
                    canMakeSubItem = true,
                    canMoveToTopLevel = true,
                    onMakeSubItem = {},
                    onMoveToTopLevel = {},
                ),
            )
        }

        val actions = composeTestRule.onNodeWithContentDescription("Move item")
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Make sub-item", "Move to top level"), actions.map { it.label })
    }

    @Test
    fun handleExposesNoDepthActionsWhenNeitherIsAllowed() {
        composeTestRule.setContent {
            ListItemRow(
                item = item(),
                showDragHandle = true,
                onToggle = {},
                onEdit = {},
                onToggleFavourite = {},
                depthAccessibilityActions = depthAccessibilityActions(
                    canMakeSubItem = false,
                    canMoveToTopLevel = false,
                    onMakeSubItem = {},
                    onMoveToTopLevel = {},
                ),
            )
        }

        val config = composeTestRule.onNodeWithContentDescription("Move item").fetchSemanticsNode().config
        val actions = if (config.contains(SemanticsActions.CustomActions)) config[SemanticsActions.CustomActions] else emptyList()
        assertEquals(emptyList<String>(), actions.map { it.label })
    }

    private fun item() = ListItemEntity(
        id = 1L,
        listId = 1L,
        text = "Rice",
        itemId = "stable-1",
        parentItemId = null,
        checked = false,
        orderKey = "1",
    )
}
