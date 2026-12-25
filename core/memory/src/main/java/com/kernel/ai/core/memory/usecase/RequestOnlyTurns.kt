package com.kernel.ai.core.memory.usecase

import com.kernel.ai.core.memory.entity.MessageEntity

/** Finds the user messages that only asked Jandal to do something, so that a chat summary does not read them as facts (#2922). */
fun interface RequestOnlyTurns {

    /** The ids of those messages. [messages] is a finished part of one chat, in order, with the replies. */
    fun find(messages: List<MessageEntity>): Set<String>
}
