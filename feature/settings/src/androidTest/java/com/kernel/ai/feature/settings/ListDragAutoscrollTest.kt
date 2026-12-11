package com.kernel.ai.feature.settings

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The drag autoscroll of the list items screen (#2529), over a 40-row list with tall rows.
 * [autoscrollBy] is the scroll step of the drag loop.
 */
class ListDragAutoscrollTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun stepRefusedByAnInFlightScrollConsumesNothingAndDoesNotThrow() {
        val probe = AutoscrollProbe()
        composeTestRule.setContent { AutoscrollHarness(probe, startIndex = 30) }

        // A user-input scroll is in flight; the drag step runs inside it and is refused by MutatorMutex.
        composeTestRule.runOnIdle { probe.refusalRequested = true }
        composeTestRule.waitUntil(timeoutMillis = 5_000) { probe.refusal != null }

        val refusal = checkNotNull(probe.refusal)
        assertTrue("the refused step threw ${refusal.exceptionOrNull()}", refusal.isSuccess)
        assertEquals(0f, refusal.getOrThrow(), 0f)
    }

    @Test
    fun autoscrollReachesTheTopOfALongListWithTallRows() {
        val probe = AutoscrollProbe()
        composeTestRule.setContent { AutoscrollHarness(probe, startIndex = 36) }
        composeTestRule.runOnIdle { probe.running = true }

        composeTestRule.waitUntil(timeoutMillis = 20_000) {
            probe.requireState().firstVisibleItemIndex == 0
        }

        assertEquals(0, probe.requireState().firstVisibleItemIndex)
    }

    private class AutoscrollProbe {
        var state: LazyListState? = null
        var running by mutableStateOf(false)
        var frames by mutableIntStateOf(0)
        var refusalRequested by mutableStateOf(false)
        var refusal: Result<Float>? by mutableStateOf(null)

        fun requireState(): LazyListState = checkNotNull(state)
    }

    @Composable
    private fun AutoscrollHarness(probe: AutoscrollProbe, startIndex: Int) {
        val listState = rememberLazyListState(initialFirstVisibleItemIndex = startIndex)
        probe.state = listState
        LaunchedEffect(probe.running) {
            if (probe.running) {
                repeat(LOOP_STEPS) {
                    // As the drag loop does: one frame per step.
                    withFrameNanos { }
                    listState.autoscrollBy(-AUTOSCROLL_PX)
                    probe.frames++
                }
            }
        }
        LaunchedEffect(probe.refusalRequested) {
            if (probe.refusalRequested) {
                listState.scroll(MutatePriority.UserInput) {
                    scrollBy(-1f)
                    probe.refusal = runCatching { listState.autoscrollBy(-AUTOSCROLL_PX) }
                }
            }
        }
        LazyColumn(state = listState) {
            items((1..40).toList()) { row ->
                Box(modifier = Modifier.fillMaxWidth().height(if (row % 4 == 0) TALL_ROW else ROW)) {
                    Text(text = "Row $row")
                }
            }
        }
    }

    private companion object {
        const val AUTOSCROLL_PX = 20f
        const val LOOP_STEPS = 400
        val ROW = 72.dp
        val TALL_ROW = 120.dp
    }
}
