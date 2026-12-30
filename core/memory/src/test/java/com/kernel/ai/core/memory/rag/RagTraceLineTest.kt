package com.kernel.ai.core.memory.rag

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class RagTraceLineTest {

    @Test
    fun `line carries every field in order`() {
        val line = RagTrace(
            status = "ok",
            core = 2,
            cultural = 1,
            distilled = 1,
            distilledOtherChats = 1,
            messages = 3,
            withinDistance = 7,
            rawMessageHits = 9,
            afterChatFilter = 5,
            budgetDropped = 2,
            injectedMessageIds = listOf("m1", "m2", "m3"),
        ).line()
        assertEquals(
            "rag_trace status=ok core=2 cultural=1 distilled=1 distilled_other_chats=1 messages=3 within_distance=7 " +
                "raw_message_hits=9 after_chat_filter=5 budget_dropped=2 injected_message_ids=m1,m2,m3",
            line,
        )
    }

    @Test
    fun `no injected messages is written as none, not an empty list`() {
        assertEquals(
            "rag_trace status=ok core=0 cultural=0 distilled=0 distilled_other_chats=0 messages=0 within_distance=0 " +
                "raw_message_hits=0 after_chat_filter=0 budget_dropped=0 injected_message_ids=none",
            RagTrace().line(),
        )
    }

    @Test
    fun `early returns carry their status and zero counts`() {
        assertEquals(
            "rag_trace status=index_not_ready core=0 cultural=0 distilled=0 distilled_other_chats=0 messages=0 " +
                "within_distance=0 raw_message_hits=0 after_chat_filter=0 budget_dropped=0 injected_message_ids=none",
            RagTrace(status = "index_not_ready").line(),
        )
        assertEquals(true, RagTrace(status = "no_query_vector").line().startsWith("rag_trace status=no_query_vector "))
    }

    @Test
    fun `line holds only counts and ids, never content`() {
        val line = RagTrace(core = 1, messages = 1, injectedMessageIds = listOf("id-1")).line()
        assertFalse(line.contains("User:"))
        assertFalse(line.contains("Assistant:"))
        assertFalse(line.contains("[Core"))
        assertFalse(line.contains("[Episodic"))
    }
}
