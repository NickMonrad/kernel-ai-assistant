package com.kernel.ai.feature.chat

import com.kernel.ai.core.memory.turn.INTERRUPTED_TURN_NOTICE
import com.kernel.ai.feature.chat.model.ChatMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PriorHistoryTest {

    private fun msg(id: String, role: ChatMessage.Role, content: String) = ChatMessage(id = id, role = role, content = content)

    @Test
    fun `a joined turn's history is everything before its user message, not its own cards or placeholder`() {
        val messages = listOf(
            msg("u0", ChatMessage.Role.USER, "hi"),
            msg("a0", ChatMessage.Role.ASSISTANT, "hello"),
            msg("u1", ChatMessage.Role.USER, "set a timer and turn on the torch"),
            msg("c1", ChatMessage.Role.ASSISTANT, "Timer set."),
            msg("c2", ChatMessage.Role.ASSISTANT, "Torch is on."),
            msg("p1", ChatMessage.Role.ASSISTANT, ""),
        )

        assertEquals(listOf("u0", "a0"), priorHistory(messages, "u1").map { it.id })
    }

    @Test
    fun `an interrupted-turn notice is not history`() {
        val messages = listOf(
            msg("u0", ChatMessage.Role.USER, "hi"),
            msg("a0", ChatMessage.Role.ASSISTANT, INTERRUPTED_TURN_NOTICE),
            msg("u1", ChatMessage.Role.USER, "next"),
        )

        assertEquals(listOf("u0"), priorHistory(messages, "u1").map { it.id })
    }
}
