package com.kernel.ai.core.memory.profile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #3009: a sentence leaves the profile, and every other character stays. */
class ProfileTextTest {
    private fun without(text: String, vararg sentences: String) = ProfileText.without(text, sentences.toList())

    @Test
    fun `the rest is exactly as it was written`() {
        assertEquals("One.  Three,  odd   spaces.", without("One.  Two. Three,  odd   spaces.", "Two."))
        assertEquals("One.", without("One. Two.", "Two."))
        assertEquals("Two!", without("One. Two!", "One."))
        assertEquals("One\nThree\n", without("One\nTwo\nThree\n", "Two"))
        assertEquals("One", without("One\nTwo", "Two"))
        assertEquals("Two", without("One\nTwo", "One"))
        assertEquals("Pets:\n- a cat\n\nEnd", without("Pets:\n- a dog\n- a cat\n\nEnd", "a dog"))
        assertEquals("", without("One.", "One."))
        assertEquals("One\r\nThree", without("One\r\nTwo\r\nThree", "Two"))
        assertEquals("Mid.", without("Two. Mid. Two.", "Two."))
        assertEquals("One. Two.", without("One. Two.", "Four."))
    }

    @Test
    fun `sentences keep short forms and numbers whole`() {
        assertEquals(
            listOf("I see Dr. Patel.", "I wake at 7.30!", "J. Smith is my boss"),
            ProfileText.sentences("I see Dr. Patel. I wake at 7.30! J. Smith is my boss").map { it.text },
        )
        assertEquals(listOf("tea", "cake"), ProfileText.sentences("1. tea\n2) cake").map { it.text })
    }

    @Test
    fun `a sentence knows the label and the quote it stands in`() {
        assertEquals(listOf(null, "Work", null), ProfileText.sentences("Work:\nI code\n\nI sing").map { it.label })
        assertEquals(listOf(null, "Ana says"), ProfileText.sentences("Ana says: hi. I sing").map { it.label })
        assertEquals(listOf(false, true, true), ProfileText.sentences("He said \"Hi. I sing. Bye.\"").map { it.isEnclosed })
    }
}
