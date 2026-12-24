package com.kernel.ai.core.memory.usecase

import com.kernel.ai.core.memory.entity.MessageEntity

/** What a chat summary may be written from: what the user said, without the requests to Jandal in it (#2922). */
fun interface SummarySource {

    /** [said] is the user's words. [asked] is the request beside them, given only when [said] needs it to be clear who "she" is. */
    data class Statement(val said: String, val asked: String = "") {
        /** One line for the summariser. It explains itself, because a long chat is summarised in parts. */
        fun line(): String =
            if (asked.isEmpty()) "User: $said" else "User: $said (Not a fact, only shows who or what this is about: the user asked \"$asked\")"
    }

    /** The user's statements in [messages], a finished part of one chat, in order. A turn that only asked for something gives none. */
    fun statements(messages: List<MessageEntity>): List<Statement>
}
