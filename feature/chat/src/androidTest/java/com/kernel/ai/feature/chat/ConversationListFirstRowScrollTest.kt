package com.kernel.ai.feature.chat

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * #2891 wiring: a continued chat moves to the first row. The list keeps its first visible item by key, so the moved row
 * only shows when the list scrolls to the top. The rule itself is covered by ConversationListFirstRowScrollTest (JVM).
 */
class ConversationListFirstRowScrollTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val order = mutableStateOf(List(20) { "chat-$it" })
    private lateinit var listState: LazyListState
    private lateinit var scope: CoroutineScope

    private fun setList() {
        composeTestRule.setContent {
            MaterialTheme {
                listState = rememberLazyListState()
                scope = rememberCoroutineScope()
                val rows = order.value
                ScrollToTopWhenFirstRowMoves(rowIds = rows, lazyListState = listState, dragInProgress = false)
                LazyColumn(state = listState) {
                    items(rows, key = { it }) { row ->
                        Text(text = row, modifier = Modifier.height(100.dp))
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    /** Moves [chat] to the top, as a continued older chat does when it sorts to the top of the list. */
    private fun continueChat(chat: String) {
        order.value = listOf(chat) + order.value.filterNot { it == chat }
        composeTestRule.waitForIdle()
    }

    @Test
    fun aListAtTheTopStaysAtTheTopWhenAContinuedChatMovesToTheFirstRow() {
        setList()

        continueChat("chat-4")

        composeTestRule.waitUntil(timeoutMillis = 5_000) { listState.firstVisibleItemIndex == 0 }
        assertEquals(0, listState.firstVisibleItemScrollOffset)
    }

    @Test
    fun aListScrolledDownIsNotMovedWhenAContinuedChatMovesToTheFirstRow() {
        setList()
        composeTestRule.runOnIdle { scope.launch { listState.scrollToItem(5) } }
        composeTestRule.waitForIdle()

        continueChat("chat-4")

        // chat-5 was the first visible row and still sits at index 5, so the list did not move.
        assertEquals(5, listState.firstVisibleItemIndex)
    }
}
