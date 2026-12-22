package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConversationListRefreshRulesTest {

    // #2852: the known set is kept across process death, so a restart still sees chats made since.

    @Test
    fun `an empty emission keeps the known set, so a restart compares against the last real list`() {
        assertEquals(setOf("a", "b"), knownActiveIdsAfter(previous = setOf("a", "b"), current = emptySet()))
    }

    @Test
    fun `a non-empty emission replaces the known set`() {
        assertEquals(setOf("a", "new"), knownActiveIdsAfter(previous = setOf("a"), current = setOf("a", "new")))
    }

    @Test
    fun `the first emission with nothing known becomes the known set`() {
        assertEquals(setOf("a"), knownActiveIdsAfter(previous = null, current = setOf("a")))
        assertNull(knownActiveIdsAfter(previous = null, current = emptySet()))
    }

    @Test
    fun `a chat made while the process was dead is new after restart`() {
        // Saved known set from before the process died, then the list emits with a chat that was not in it.
        val saved = setOf("a", "b")
        val afterRestart = setOf("new", "a", "b")
        assertEquals(setOf("new"), newConversationIds(previous = saved, current = afterRestart))
    }

    // #2891: a continued older chat moves to the top; a user at the top must see it there.

    @Test
    fun `a moved first row scrolls to the top when the user was at the top`() {
        assertTrue(
            shouldScrollToTopForMovedFirstRow(
                previousFirstRowId = "chat-1",
                currentFirstRowId = "chat-5",
                firstVisibleIndex = 0,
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
                firstVisibleIndex = 3,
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
                firstVisibleIndex = 0,
                dragInProgress = false,
            ),
        )
        assertFalse(
            shouldScrollToTopForMovedFirstRow(
                previousFirstRowId = null,
                currentFirstRowId = "chat-1",
                firstVisibleIndex = 0,
                dragInProgress = false,
            ),
        )
        assertFalse(
            shouldScrollToTopForMovedFirstRow(
                previousFirstRowId = "chat-1",
                currentFirstRowId = "chat-5",
                firstVisibleIndex = 0,
                dragInProgress = true,
            ),
        )
    }
}
