package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConversationListFirstRowScrollTest {

    @Test
    fun `a moved first row scrolls to the top when the list was at the top`() {
        assertTrue(
            shouldScrollToTopForMovedFirstRow(
                previousFirstRowId = "chat-1",
                currentFirstRowId = "chat-5",
                wasAtTop = true,
                dragInProgress = false,
            ),
        )
    }

    @Test
    fun `a list the user had scrolled down is not moved`() {
        assertFalse(
            shouldScrollToTopForMovedFirstRow(
                previousFirstRowId = "chat-1",
                currentFirstRowId = "chat-5",
                wasAtTop = false,
                dragInProgress = false,
            ),
        )
    }

    @Test
    fun `an unchanged first row, a first load and a drag do not scroll`() {
        assertFalse(
            shouldScrollToTopForMovedFirstRow(
                previousFirstRowId = "chat-1",
                currentFirstRowId = "chat-1",
                wasAtTop = true,
                dragInProgress = false,
            ),
        )
        assertFalse(
            shouldScrollToTopForMovedFirstRow(
                previousFirstRowId = null,
                currentFirstRowId = "chat-1",
                wasAtTop = true,
                dragInProgress = false,
            ),
        )
        assertFalse(
            shouldScrollToTopForMovedFirstRow(
                previousFirstRowId = "chat-1",
                currentFirstRowId = "chat-5",
                wasAtTop = true,
                dragInProgress = true,
            ),
        )
    }
}
