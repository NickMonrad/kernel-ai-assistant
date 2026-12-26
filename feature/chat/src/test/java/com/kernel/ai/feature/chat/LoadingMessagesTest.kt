package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #3250: a waiting message gives Jandal no gender. The Star Trek error line is about the ship. */
class LoadingMessagesTest {
    @Test
    fun `no waiting message says he or she`() {
        val waiting = LoadingMessages.generating + LoadingMessages.themes.flatMap { it.toList() }
        val gendered = Regex("""\b(?:he|she|him|her|his|hers)\b""", RegexOption.IGNORE_CASE)

        assertEquals(emptyList<String>(), waiting.filter { gendered.containsMatchIn(it) })
    }
}
