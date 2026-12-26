package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NewConversationIdsTest {

    @Test
    fun `the first emission adds nothing, so opening the list does not scroll`() {
        assertEquals(emptySet<String>(), newConversationIds(previous = null, current = setOf("a", "b")))
    }

    @Test
    fun `an empty first emission adds nothing, so a restored scroll position is kept`() {
        assertEquals(emptySet<String>(), newConversationIds(previous = emptySet(), current = setOf("a", "b")))
    }

    @Test
    fun `a conversation created while the list was away is reported as new`() {
        assertEquals(setOf("new"), newConversationIds(previous = setOf("a", "b"), current = setOf("new", "a", "b")))
    }

    @Test
    fun `removals and unchanged lists add nothing`() {
        assertEquals(emptySet<String>(), newConversationIds(previous = setOf("a", "b"), current = setOf("a")))
        assertEquals(emptySet<String>(), newConversationIds(previous = setOf("a"), current = setOf("a")))
    }
}
