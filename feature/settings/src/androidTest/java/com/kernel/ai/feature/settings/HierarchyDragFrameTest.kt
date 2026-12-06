package com.kernel.ai.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.lists.EffectiveHierarchyGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Per-frame hover of the own drag controller (#2394). The harness stacks three top-level rows with the
 * same 72 dp rows and 6 dp gaps as the screen, drives the real [hierarchyDragHandle] gesture, and re-resolves
 * the hover target on every frame the test clock advances. The clock is manual, so each frame is explicit.
 */
class HierarchyDragFrameTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun hoverFlipsWithinTwoFramesOfBandCrossingAndHoldsWithoutInput() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent { DragFrameHarness() }
        composeTestRule.mainClock.advanceTimeByFrame()

        val density = composeTestRule.density
        val gapPx = with(density) { GAP.toPx() }
        val rowPx = with(density) { ROW.toPx() }
        val stepPx = with(density) { STEP.toPx() }
        // Row 2 spans 2g+r .. 2g+2r; its upper quarter is the gap band, its middle half is the ParentRow band.
        val row2Top = 2 * gapPx + rowPx
        val parentBandTop = row2Top + rowPx / 4f

        val handle = composeTestRule.onNodeWithTag("handle_1")
        handle.performTouchInput { down(center) }
        composeTestRule.mainClock.advanceTimeByFrame()

        var frames = 0
        var crossingMillis = -1L
        var changeMillis = -1L
        while (changeMillis < 0 && frames < 60) {
            handle.performTouchInput { moveBy(Offset(0f, stepPx)) }
            composeTestRule.mainClock.advanceTimeByFrame()
            frames++
            if (crossingMillis < 0 && fingerY() >= parentBandTop) crossingMillis = composeTestRule.mainClock.currentTime
            if (hoverText() == "drop_parent_2") changeMillis = composeTestRule.mainClock.currentTime
        }

        assertTrue("finger never crossed the ParentRow band", crossingMillis >= 0)
        assertTrue("hover never reached ParentRow(2)", changeMillis >= 0)
        // The hover waits out the dwell (HIERARCHY_HOVER_DWELL_MILLIS) before it switches; the switch lands within two frames of it.
        val dwellMillis = changeMillis - crossingMillis
        assertTrue(
            "hover switched $dwellMillis ms after the band crossing, expected the ${HIERARCHY_HOVER_DWELL_MILLIS} ms dwell",
            dwellMillis in HIERARCHY_HOVER_DWELL_MILLIS..(HIERARCHY_HOVER_DWELL_MILLIS + 2 * 16L),
        )

        val held = hoverText()
        val heldFinger = fingerY()
        repeat(120) {
            composeTestRule.mainClock.advanceTimeByFrame()
            assertEquals("hover changed while holding still at frame $it", held, hoverText())
        }
        assertEquals(heldFinger, fingerY(), 0.001f)

        handle.performTouchInput { up() }
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.onNodeWithTag("released").assertTextEquals("drop_parent_2")
    }

    @Test
    fun removingTheHandleMidDragEndsTheDragOnce() {
        composeTestRule.mainClock.autoAdvance = false
        val ends = mutableListOf<Boolean>()
        var showHandle by mutableStateOf(true)
        composeTestRule.setContent {
            Box(modifier = Modifier.fillMaxSize()) {
                if (showHandle) {
                    Box(
                        Modifier
                            .size(48.dp, ROW)
                            .testTag("removable")
                            .hierarchyDragHandle(
                                rowKey = 1L,
                                onStart = { true },
                                onMove = {},
                                onEnd = { ends += it },
                            ),
                    )
                }
            }
        }
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.onNodeWithTag("removable").performTouchInput { down(center) }
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.onNodeWithTag("removable").performTouchInput { moveBy(Offset(0f, 200f)) }
        composeTestRule.mainClock.advanceTimeByFrame()

        // The row leaves composition while its drag runs: the drag must end once, as a cancel.
        showHandle = false
        composeTestRule.mainClock.advanceTimeByFrame()

        assertEquals(listOf(true), ends)
    }

    private fun hoverText(): String =
        composeTestRule.onNodeWithTag("hover_target").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("") { it.text }

    private fun fingerY(): Float =
        composeTestRule.onNodeWithTag("finger_y").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("") { it.text }
            .removePrefix("finger ").toFloat()

    @Composable
    private fun DragFrameHarness() {
        val density = LocalDensity.current
        val baseline = remember {
            val groups = (1L..3L).map { EffectiveHierarchyGroup(entity(it), emptyList()) }
            HierarchyDragBaseline(visibleGroups = groups, completeGroups = groups, collapsedParentItemIds = emptySet())
        }
        val layout = remember(density) {
            with(density) {
                val g = GAP.toPx()
                val r = ROW.toPx()
                DragLayout(
                    rows = (1L..3L).map { id ->
                        val top = g + (id - 1) * (g + r)
                        DragLayoutRow(rowId = id, top = top, bottom = top + r, isTopLevel = true)
                    },
                    gaps = listOf(
                        DragLayoutGap(HierarchyDropTarget.TopLevelInsertion(1L), 0f, g),
                        DragLayoutGap(HierarchyDropTarget.TopLevelInsertion(2L), g + r, 2 * g + r),
                        DragLayoutGap(HierarchyDropTarget.TopLevelInsertion(3L), 2 * g + 2 * r, 3 * g + 2 * r),
                        DragLayoutGap(HierarchyDropTarget.TopLevelInsertion(null), 3 * g + 3 * r, 3 * g + 3 * r + END.toPx()),
                    ),
                )
            }
        }
        var session by remember { mutableStateOf<HierarchyDragSession?>(null) }
        var released by remember { mutableStateOf("none") }
        val fingerState = remember { mutableFloatStateOf(0f) }

        LaunchedEffect(layout) {
            while (true) {
                withFrameMillis { frameMillis ->
                    session = session?.resolveHover(layout, fingerY = fingerState.floatValue, hysteresisPx = 8f, frameMillis = frameMillis)
                }
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(Modifier.height(GAP).fillMaxWidth())
                HarnessRow(
                    id = 1L,
                    onStart = { y ->
                        fingerState.floatValue = y
                        session = startHierarchyDrag(1L, baseline, grabOffsetPx = 0f)
                        true
                    },
                    onMove = { delta -> fingerState.floatValue += delta },
                    onEnd = { cancelled ->
                        released = if (cancelled) "cancelled" else session?.hoverTarget?.stableKey() ?: "none"
                        session = null
                    },
                )
                Box(Modifier.height(GAP).fillMaxWidth())
                HarnessRow(id = 2L, onStart = { false }, onMove = {}, onEnd = {})
                Box(Modifier.height(GAP).fillMaxWidth())
                HarnessRow(id = 3L, onStart = { false }, onMove = {}, onEnd = {})
                Box(Modifier.height(END).fillMaxWidth())
            }
            Column(modifier = Modifier.align(Alignment.TopEnd)) {
                Text(text = session?.hoverTarget?.stableKey() ?: "none", modifier = Modifier.testTag("hover_target"))
                Text(text = "finger ${fingerState.floatValue}", modifier = Modifier.testTag("finger_y"))
                Text(text = released, modifier = Modifier.testTag("released"))
            }
        }
    }

    @Composable
    private fun HarnessRow(
        id: Long,
        onStart: (Float) -> Boolean,
        onMove: (Float) -> Unit,
        onEnd: (Boolean) -> Unit,
    ) {
        Box(Modifier.height(ROW).fillMaxWidth()) {
            Box(
                Modifier
                    .size(48.dp, ROW)
                    .testTag("handle_$id")
                    .hierarchyDragHandle(rowKey = id, onStart = onStart, onMove = onMove, onEnd = onEnd),
            )
        }
    }

    private fun entity(id: Long) = ListItemEntity(
        id = id,
        listId = 1L,
        text = "item-$id",
        itemId = "stable-$id",
        parentItemId = null,
        checked = false,
        orderKey = id.toString(),
    )

    private companion object {
        val ROW: Dp = 72.dp
        val GAP: Dp = 6.dp
        val END: Dp = 48.dp
        val STEP: Dp = 4.dp
    }
}
