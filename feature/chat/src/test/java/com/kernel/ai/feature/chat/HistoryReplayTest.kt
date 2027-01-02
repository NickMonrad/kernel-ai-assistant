package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.ReplayTurn
import com.kernel.ai.feature.chat.model.ChatMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HistoryReplayTest {

    private fun user(text: String) = ChatMessage(id = text, role = ChatMessage.Role.USER, content = text)

    private fun reply(text: String, tokens: Int? = null) =
        ChatMessage(id = text, role = ChatMessage.Role.ASSISTANT, content = text, exchangeTokens = tokens)

    @Test
    fun `each user message pairs with its first reply and that reply's stored count`() {
        assertEquals(
            listOf(ReplayTurn("q1", "a1", 40), ReplayTurn("q2", "card", null), ReplayTurn("q3", "a3", null)),
            replayTurns(
                listOf(reply("intro", 9), user("q1"), reply("a1", 40), user("q2"), reply("card"), reply("a2", 70), user("q3"), reply("a3")),
            ),
        )
    }

    @Test
    fun `an unanswered message gets the placeholder and never the next exchange's count`() {
        val placeholder = ChatViewModel.UNANSWERED_TURN_PLACEHOLDER
        assertEquals(
            listOf(ReplayTurn("q1", placeholder), ReplayTurn("q2", "a2", 50), ReplayTurn("q3", placeholder)),
            replayTurns(listOf(user("q1"), user("q2"), reply("a2", 50), user("q3"))),
        )
    }

    @Test
    fun `a blank reply is skipped, and a message with only blank replies counts as unanswered (#3419)`() {
        fun blank(id: String) = reply(" ").copy(id = id, exchangeTokens = 9)
        assertEquals(
            listOf(ReplayTurn("q1", ChatViewModel.UNANSWERED_TURN_PLACEHOLDER), ReplayTurn("q2", "a2", 50)),
            replayTurns(listOf(user("q1"), blank("b1"), user("q2"), blank("b2"), reply("a2", 50))),
        )
    }

    @Test
    fun `a framed message is replayed as its hand-off text`() {
        val framed = user("full text").copy(engineContent = "hand-off")
        assertEquals(listOf(ReplayTurn("hand-off", "a", 12)), replayTurns(listOf(framed, reply("a", 12))))
    }
}
