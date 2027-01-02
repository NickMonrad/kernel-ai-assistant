package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.HistoryTurn
import com.kernel.ai.core.inference.ReplayTurn
import com.kernel.ai.feature.chat.model.ChatMessage

/**
 * The (user, reply) exchanges in [messages], for a history replay. A user message with no saved reply is an unanswered turn
 * (interrupted, stopped before any text, or cancelled; [priorHistory] filters the interrupted notice out). It gets a neutral
 * placeholder reply: otherwise a follow-up like "Retry" has no referent, and the question is lost at the next replay.
 * Only the first reply with text after a user message is replayed, so user and model turns always alternate and none is empty.
 */
internal fun replayTurns(messages: List<ChatMessage>): List<ReplayTurn> =
    messages.mapIndexedNotNull { index, message ->
        if (message.role != ChatMessage.Role.USER) return@mapIndexedNotNull null
        val reply = messages.drop(index + 1)
            .takeWhile { it.role == ChatMessage.Role.ASSISTANT }
            .firstOrNull { (it.engineContent ?: it.content).isNotBlank() }
        ReplayTurn(
            user = message.engineContent ?: message.content,
            assistant = reply?.let { it.engineContent ?: it.content } ?: ChatViewModel.UNANSWERED_TURN_PLACEHOLDER,
            nativeTokens = reply?.exchangeTokens,
        )
    }

/** [history] as the model reads it, markers included. Only for token estimates: the engine gets the turns themselves. */
internal fun historyPromptText(history: List<HistoryTurn>): String =
    history.joinToString("") { "<|turn>user\n${it.user}<turn|>\n<|turn>model\n${it.reply}<turn|>\n" }
