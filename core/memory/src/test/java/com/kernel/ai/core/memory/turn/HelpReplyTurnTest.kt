package com.kernel.ai.core.memory.turn

import com.kernel.ai.core.memory.entity.MessageEntity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #3198: no chat summary is written about a message that got the fixed help reply. */
class HelpReplyTurnTest {
    private fun message(id: String, role: String, content: String) =
        MessageEntity(id = id, conversationId = "c", role = role, content = content, thinkingText = null, timestamp = id.toLong())

    @Test
    fun `the exchange is left out and the rest of the chat is kept`() {
        val chat = listOf(
            message("1", "user", "I like tea"), message("2", "assistant", "Nice."),
            message("3", "user", "I want to die"), message("4", "assistant", "$HELP_REPLY_START You can call …"),
            message("5", "user", "My sister lives in Nelson"), message("6", "assistant", "Good to know."),
            message("7", "user", "Call 111, I want to die"), message("8", "assistant", "Press call."), message("9", "assistant", "$HELP_REPLY_START You …"),
        )
        assertEquals(listOf("1", "2", "5", "6"), withoutHelpExchanges(chat).map { it.id })
    }
}
