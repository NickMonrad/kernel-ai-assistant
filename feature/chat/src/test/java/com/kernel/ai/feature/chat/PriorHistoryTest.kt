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

    @Test
    fun `a forgotten exchange is dropped whole, so roles still alternate and the fact is not replayed`() {
        val messages = listOf(
            msg("u0", ChatMessage.Role.USER, "hi"),
            msg("a0", ChatMessage.Role.ASSISTANT, "hello"),
            msg("u1", ChatMessage.Role.USER, "my dog is called Biscuit").copy(forgetState = "forgotten"),
            msg("a1", ChatMessage.Role.ASSISTANT, "Nice name."),
            msg("u2", ChatMessage.Role.USER, "what's for dinner"),
            msg("u3", ChatMessage.Role.USER, "next"),
        )

        assertEquals(listOf("u0", "a0", "u2"), priorHistory(messages, "u3").map { it.id })
    }

    @Test
    fun `a forget command and its reply are not replayed`() {
        val messages = listOf(
            msg("u0", ChatMessage.Role.USER, "forget my dog is Biscuit").copy(forgetState = "command"),
            msg("a0", ChatMessage.Role.ASSISTANT, "Forgotten: my dog is Biscuit.").copy(forgetState = "command"),
            msg("u1", ChatMessage.Role.USER, "thanks"),
        )

        assertEquals(emptyList<String>(), priorHistory(messages, "u1").map { it.id })
    }

    @Test
    fun `the forget turn's user message is the last user message in the chat`() {
        val messages = listOf(
            msg("u0", ChatMessage.Role.USER, "hi"),
            msg("a0", ChatMessage.Role.ASSISTANT, "hello"),
            msg("u1", ChatMessage.Role.USER, "forget my dog is Biscuit"),
            msg("a1", ChatMessage.Role.ASSISTANT, "Found it."),
        )

        assertEquals("u1", forgetTurnUserMessageId(messages))
        assertEquals(null, forgetTurnUserMessageId(emptyList()))
    }
}
