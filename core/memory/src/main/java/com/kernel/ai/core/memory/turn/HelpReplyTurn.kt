package com.kernel.ai.core.memory.turn

import com.kernel.ai.core.memory.entity.MessageEntity

/** #3198: how every fixed reply to a message about suicide or self-harm starts. The same in every country. */
const val HELP_REPLY_START = "I'm really sorry you're feeling this way. Please talk to someone now."

/**
 * #3198: drops each fixed help reply and everything back to the user's message that got it (also the reply of an emergency call
 * between them), so that no chat summary is ever written about them.
 * The chat itself keeps both.
 */
fun withoutHelpExchanges(messages: List<MessageEntity>): List<MessageEntity> {
    val kept = mutableListOf<MessageEntity>()
    for (message in messages) {
        if (message.role == "assistant" && message.content.startsWith(HELP_REPLY_START)) {
            val asked = kept.indexOfLast { it.role == "user" }
            if (asked >= 0) kept.subList(asked, kept.size).clear()
        } else {
            kept += message
        }
    }
    return kept
}
