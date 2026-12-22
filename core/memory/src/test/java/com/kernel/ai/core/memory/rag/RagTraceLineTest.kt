package com.kernel.ai.core.memory.rag

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RagTraceLineTest {

    @Test
    fun `line carries the injected counts, raw hits and the after-filter count`() {
        val line = ragTraceLine(
            core = 2,
            distilled = 1,
            messages = 3,
            rawMessageHits = 9,
            afterChatFilter = 5,
            injectedMessageIds = listOf("m1", "m2", "m3"),
        )
        assertEquals(
            "rag_trace core=2 distilled=1 messages=3 raw_message_hits=9 after_chat_filter=5 injected_message_ids=m1,m2,m3",
            line,
        )
    }

    @Test
    fun `no injected messages is written as none, not an empty list`() {
        assertEquals(
            "rag_trace core=0 distilled=0 messages=0 raw_message_hits=0 after_chat_filter=0 injected_message_ids=none",
            ragTraceLine(0, 0, 0, 0, 0, emptyList()),
        )
    }

    @Test
    fun `raw hits, after-filter hits and injected messages are separate counts`() {
        // Raw hits can exceed the after-filter count (other chats), and the injected count can be below both (topK cut).
        val line = ragTraceLine(
            core = 0,
            distilled = 0,
            messages = 1,
            rawMessageHits = 4,
            afterChatFilter = 3,
            injectedMessageIds = listOf("x"),
        )
        assertTrue(line.contains(" messages=1 "))
        assertTrue(line.contains(" raw_message_hits=4 "))
        assertTrue(line.contains(" after_chat_filter=3 "))
    }

    @Test
    fun `line holds only counts and ids, never content`() {
        val line = ragTraceLine(1, 1, 1, 1, 1, listOf("id-1"))
        assertFalse(line.contains("User:"))
        assertFalse(line.contains("Assistant:"))
        assertFalse(line.contains("[Core"))
        assertFalse(line.contains("[Episodic"))
    }
}
