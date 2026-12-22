package com.kernel.ai.core.skills.slot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2965 — a whole-reply courtesy word is not a name, so "No" never dials a contact whose name contains it. Closing
 * punctuation is not part of a name: "My wife." is "My wife". Names are made up.
 */
class NameSlotValidatorCourtesyTest {
    private val validator = NameSlotValidator(maxWords = 6, question = "Who would you like to call?")

    @Test
    fun `a whole-reply courtesy word asks again`() {
        for (word in listOf("No", "no.", "ok", "Okay", "um", "uh", "it", "yes", "sorry")) {
            val result = validator.validate("make_call", "contact", word)
            assertFalse(result.isValid, "'$word' must not be a name")
            assertEquals("Sorry, I didn't catch that. Who would you like to call?", result.errorMessage)
        }
    }

    @Test
    fun `a name that contains a courtesy word is still a name`() {
        for (name in listOf("Norman", "Brooke", "Smith", "Mum")) {
            assertTrue(validator.validate("make_call", "contact", name).isValid, name)
        }
    }

    @Test
    fun `closing punctuation is stripped from a name`() {
        val full = validator.validate("make_call", "contact", "My wife.")
        assertTrue(full.isValid)
        assertEquals("My wife", full.correctedValue)

        val question = validator.validate("make_call", "contact", "Mum?")
        assertEquals("Mum", question.correctedValue)
    }
}
