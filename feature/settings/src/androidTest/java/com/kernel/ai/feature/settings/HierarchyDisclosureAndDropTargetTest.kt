package com.kernel.ai.feature.settings

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.kernel.ai.core.memory.entity.ListItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HierarchyDisclosureAndDropTargetTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun collapsedParentDisclosureExposesExpandActionAndTogglesItsAccessibleState() {
        val expanded = mutableStateOf(false)
        composeTestRule.setContent {
            MaterialTheme {
                HierarchyDisclosureButton(
                    expanded = expanded.value,
                    onClick = { expanded.value = !expanded.value },
                )
            }
        }

        composeTestRule.onNodeWithContentDescription("Expand sub-items").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithContentDescription("Collapse sub-items").assertIsDisplayed()
        assertEquals(true, expanded.value)
    }

    @Test
    fun inactiveInsertionTargetKeepsHitboxWithoutPaintingAnIdleSeparator() {
        val target = HierarchyDropTarget.TopLevelInsertion(beforeParentRowId = 42L)
        composeTestRule.setContent {
            MaterialTheme {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .background(Color.Magenta)
                        .testTag("indicator_canvas"),
                ) {
                    HierarchyDropIndicator(target = target, isChild = false)
                }
            }
        }

        val indicator = composeTestRule.onNodeWithTag("drop_top_42")
        indicator.assertIsDisplayed().assertHeightIsEqualTo(6.dp)
        val pixels = composeTestRule.onNodeWithTag("indicator_canvas").captureToImage().toPixelMap()
        assertTrue(
            "An inactive insertion target must retain its touch height without drawing a line",
            (0 until pixels.height).all { y ->
                (0 until pixels.width).all { x -> pixels[x, y] == Color.Magenta }
            },
        )
    }

    @Test
    fun longPressOnDragHandleStartsReorderWithoutTakingRowMultiSelectLongPress() {
        val dragStarts = mutableStateOf(0)
        val rowLongClicks = mutableStateOf(0)
        val item = ListItemEntity(id = 1L, listId = 1L, text = "Disposable row")

        composeTestRule.setContent {
            val listState = rememberLazyListState()
            MaterialTheme {
                LazyColumn(state = listState) {
                    items(listOf(item), key = { it.id }) { row ->
                        val handlePressed = remember(row.id) { mutableStateOf(false) }
                        SwipeToChangeDepthRow(
                            handleGesturesEnabled = true,
                            canMakeSubItem = true,
                            canMoveToTopLevel = false,
                            onHandlePointerChanged = { handlePressed.value = it },
                            onMakeSubItem = {},
                            onMoveToTopLevel = {},
                        ) { handleGestureModifier ->
                            ListItemRow(
                                item = row,
                                dragHandleModifier = handleGestureModifier.hierarchyDragHandle(
                                    rowKey = row.id,
                                    onStart = {
                                        dragStarts.value += 1
                                        true
                                    },
                                    onMove = {},
                                    onEnd = {},
                                ),
                                showDragHandle = true,
                                isDragHandlePressed = handlePressed.value,
                                onToggle = {},
                                onEdit = {},
                                onToggleFavourite = {},
                                onLongClick = { rowLongClicks.value += 1 },
                            )
                        }
                    }
                }
            }
        }

        composeTestRule
            .onNodeWithContentDescription("Move item", useUnmergedTree = true)
            .performTouchInput {
                down(center)
                advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100L)
                moveTo(center + Offset(0f, 80f))
                advanceEventTime(100L)
                up()
            }

        assertEquals(1, dragStarts.value)
        assertEquals(0, rowLongClicks.value)
        composeTestRule
            .onNodeWithText("Disposable row", useUnmergedTree = true)
            .performTouchInput {
                down(center)
                advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100L)
                up()
            }
        assertEquals(1, rowLongClicks.value)
    }

    /**
     * Lifts the first row of a [rowCount]-row list the way the screen does: the top zone is decided once, on the first
     * frame after the lift, from the layout (H6, M17). The first row must keep its bounds at lift.
     */
    private fun assertLiftKeepsFirstRowInPlace(rowCount: Int) {
        val dragging = mutableStateOf(false)
        val topZone = mutableStateOf(false)
        val listState = LazyListState()
        composeTestRule.setContent {
            LaunchedEffect(dragging.value) {
                if (dragging.value) {
                    withFrameMillis {}
                    topZone.value = listState.canScrollForward || listState.canScrollBackward
                }
            }
            MaterialTheme {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.height(400.dp),
                    contentPadding = PaddingValues(bottom = 144.dp),
                ) {
                    if (topZone.value) {
                        item(key = DROP_TOP_ZONE_KEY) {
                            Box(modifier = Modifier.fillMaxWidth().height(48.dp))
                        }
                    }
                    items((1..rowCount).toList(), key = { it }) { id ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(72.dp)
                                .testTag("row_$id"),
                        )
                    }
                }
            }
        }
        val before = composeTestRule.onNodeWithTag("row_1").fetchSemanticsNode().boundsInRoot
        dragging.value = true
        composeTestRule.waitForIdle()
        val after = composeTestRule.onNodeWithTag("row_1").fetchSemanticsNode().boundsInRoot

        assertEquals("The top zone must not move the first row at lift", before, after)
    }

    @Test
    fun liftingTheFirstRowOfAListThatCannotScrollKeepsItInPlace() = assertLiftKeepsFirstRowInPlace(rowCount = 3)

    @Test
    fun liftingTheFirstRowOfAScrollableListKeepsItInPlace() = assertLiftKeepsFirstRowInPlace(rowCount = 8)

    /**
     * S5 (M17): R1, R2, a parent P3 with 12 children, R4 and R5 at the start. Lifting P3 collapses its children, which
     * leaves a list that cannot scroll, so no top zone is shown and R1 must stay at 16, 100 and 300 ms after lift.
     */
    @Test
    fun liftingAGroupThatCollapsesToAShortListKeepsTheRowsAboveInPlace() {
        val dragging = mutableStateOf(false)
        val expanded = mutableStateOf(true)
        val topZone = mutableStateOf(false)
        val listState = LazyListState()
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            LaunchedEffect(dragging.value) {
                if (dragging.value) {
                    expanded.value = false
                    withFrameMillis {}
                    topZone.value = listState.canScrollForward || listState.canScrollBackward
                }
            }
            MaterialTheme {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.height(800.dp),
                    contentPadding = PaddingValues(bottom = 144.dp),
                ) {
                    if (topZone.value) {
                        item(key = DROP_TOP_ZONE_KEY) {
                            Box(modifier = Modifier.fillMaxWidth().height(48.dp))
                        }
                    }
                    val rows = buildList {
                        addAll(listOf(1L, 2L, 3L))
                        if (expanded.value) addAll((101L..112L).toList())
                        addAll(listOf(4L, 5L))
                    }
                    items(rows, key = { it }) { id ->
                        Box(
                            modifier = Modifier
                                .animateItem(placementSpec = tween(250))
                                .fillMaxWidth()
                                .height(72.dp)
                                .testTag("row_$id"),
                        )
                    }
                    item { Spacer(Modifier.height(88.dp)) }
                }
            }
        }
        val before = composeTestRule.onNodeWithTag("row_1").fetchSemanticsNode().boundsInRoot
        dragging.value = true
        var elapsedMillis = 0L
        for (atMillis in listOf(16L, 100L, 300L)) {
            composeTestRule.mainClock.advanceTimeBy(atMillis - elapsedMillis)
            elapsedMillis = atMillis
            composeTestRule.waitForIdle()
            val after = composeTestRule.onNodeWithTag("row_1").fetchSemanticsNode().boundsInRoot
            assertEquals("R1 must not move at $atMillis ms after lift", before, after)
        }
    }
}
