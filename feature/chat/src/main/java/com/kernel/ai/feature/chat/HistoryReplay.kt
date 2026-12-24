package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.ReplayTurn
import com.kernel.ai.feature.chat.model.ChatMessage

/**
 * The (user, reply) exchanges in [messages], for a history replay. A user message with no saved reply is an unanswered turn
 * (interrupted, stopped before any text, or cancelled; [priorHistory] filters the interrupted notice out). It gets a neutral
 * placeholder reply: otherwise a follow-up like "Retry" has no referent, and the question is lost at the next replay.
 * Only the first reply after a user message is replayed.
 */
internal fun replayTurns(messages: List<ChatMessage>): List<ReplayTurn> =
    messages.mapIndexedNotNull { index, message ->
        if (message.role != ChatMessage.Role.USER) return@mapIndexedNotNull null
        val reply = messages.getOrNull(index + 1)?.takeIf { it.role == ChatMessage.Role.ASSISTANT }
        ReplayTurn(
            user = message.engineContent ?: message.content,
            assistant = reply?.let { it.engineContent ?: it.content } ?: ChatViewModel.UNANSWERED_TURN_PLACEHOLDER,
            nativeTokens = reply?.exchangeTokens,
        )
    }
