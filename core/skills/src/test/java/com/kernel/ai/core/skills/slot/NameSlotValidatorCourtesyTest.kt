package com.kernel.ai.core.skills.slot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2965 — a whole-reply courtesy or filler word is not a name, so "No" never dials a contact whose name contains it.
 * A closing full stop or question mark is stripped from a contact only. Names are made up.
 */
class NameSlotValidatorCourtesyTest {
    private val contact = NameSlotValidator(maxWords = 6, question = "Who would you like to call?", stripClosingPunctuation = true)
    private val list = NameSlotValidator(maxWords = 6, question = "Which list?")

    @Test
    fun `a whole-reply courtesy or filler word asks again`() {
        val words = listOf(
            "No", "no.", "ok", "Okay", "um", "uh", "it", "yes", "sorry",
            "oh", "er", "hi", "her", "the", "and", "what", "you",
        )
        for (word in words) {
            val result = contact.validate("make_call", "contact", word)
            assertFalse(result.isValid, "'$word' must not be a name")
            assertEquals("Sorry, I didn't catch that. Who would you like to call?", result.errorMessage)
        }
    }

    @Test
    fun `a name that contains a courtesy word is still a name`() {
        for (name in listOf("Norman", "Brooke", "Smith", "Mum", "Hiroshi", "Theo")) {
            assertTrue(contact.validate("make_call", "contact", name).isValid, name)
        }
    }

    @Test
    fun `a closing full stop or question mark is stripped from a contact`() {
        val full = contact.validate("make_call", "contact", "My wife.")
        assertTrue(full.isValid)
        assertEquals("My wife", full.correctedValue)

        val question = contact.validate("make_call", "contact", "Mum?")
        assertEquals("Mum", question.correctedValue)
    }

    @Test
    fun `a list name keeps its punctuation`() {
        val party = list.validate("add_to_list", "list_name", "Party!")
        assertTrue(party.isValid)
        assertNull(party.correctedValue, "Party! is kept as it is")

        val dot = list.validate("add_to_list", "list_name", "Groceries.")
        assertTrue(dot.isValid)
        assertNull(dot.correctedValue, "a list name with a full stop is kept as it is")
    }
}
