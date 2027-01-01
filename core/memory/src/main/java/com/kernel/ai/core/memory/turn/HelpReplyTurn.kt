package com.kernel.ai.core.memory.turn

import com.kernel.ai.core.memory.entity.MessageEntity

/** #3198: how every fixed reply to a message about suicide or self-harm starts. The same in every country. */
const val HELP_REPLY_START = "I'm really sorry you're feeling this way. Please talk to someone now."

/**
 * #3198: drops each fixed help reply and the user's message right before it, so that no chat summary is ever written about them.
 * The chat itself keeps both.
 */
fun withoutHelpExchanges(messages: List<MessageEntity>): List<MessageEntity> {
    fun isHelpReply(at: Int) = messages.getOrNull(at)?.let { it.role == "assistant" && it.content.startsWith(HELP_REPLY_START) } == true
    return messages.filterIndexed { at, message -> !isHelpReply(at) && !(message.role == "user" && isHelpReply(at + 1)) }
}
