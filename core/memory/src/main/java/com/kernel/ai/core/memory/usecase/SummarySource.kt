package com.kernel.ai.core.memory.usecase

import com.kernel.ai.core.memory.entity.MessageEntity

/** What a chat summary may be written from: the user's own statements, without requests to Jandal (#2922). */
fun interface SummarySource {
    /** The user's texts in [messages], a finished part of one chat, in order. A turn that only asked for something gives none. */
    fun statements(messages: List<MessageEntity>): List<String>
}
