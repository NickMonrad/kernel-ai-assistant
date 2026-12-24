package com.kernel.ai.core.memory.usecase

import com.kernel.ai.core.memory.entity.MessageEntity

/** Takes out of a chat summary what must not be kept without being asked: codes, PINs and passwords (#2981). */
fun interface SummaryFilter {
    /** The [sentences] to keep, each whole or shortened, for a summary of [messages]. */
    fun keep(sentences: List<String>, messages: List<MessageEntity>): List<String>
}
