package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class StoredValueRecallTest {

    private fun answer(question: String, vararg memories: String) = StoredValueRecall.answer(question, memories.toList())

    // Positive: exact values, one matching memory.

    @Test
    fun `integer value is returned exactly`() {
        val stored = "The test code for locker 7 is 1475."
        assertEquals(stored, answer("What is the test code for locker 7?", stored))
    }

    @Test
    fun `decimal value is returned exactly`() {
        val stored = "The temperature setting is 16.6 degrees."
        assertEquals(stored, answer("What is my temperature setting?", stored))
    }

    @Test
    fun `long number is returned exactly`() {
        val stored = "My card reference is 4000123456789012."
        assertEquals(stored, answer("What's my card reference?", stored))
    }

    @Test
    fun `leading zeros are kept`() {
        val stored = "The gate code is 0007."
        assertEquals(stored, answer("what is the gate code", stored))
    }

    @Test
    fun `the named locker is picked from three saved lockers`() {
        val six = "The test code for locker 6 is 2007."
        val seven = "The test code for locker 7 is 1475."
        val eight = "The test code for locker 8 is 30521."
        assertEquals(seven, answer("What is the test code for locker 7?", six, seven, eight))
    }

    @Test
    fun `what's my locker code with one locker memory`() {
        val stored = "My locker code is 4417."
        assertEquals(stored, answer("what's my locker code", stored))
    }

    @Test
    fun `when is my flight answers from a stored time`() {
        val stored = "My flight is at 7:45 on Tuesday."
        assertEquals(stored, answer("when is my flight", stored))
    }

    @Test
    fun `when is a lookup word even when the memory has no is`() {
        val stored = "The flight leaves at 7:45 on Tuesday."
        assertEquals(stored, answer("when is my flight", stored))
    }

    @Test
    fun `curly apostrophes match like straight ones`() {
        val stored = "My locker code is 4417."
        assertEquals(stored, answer("What’s my locker code?", stored))
        assertEquals(stored, answer("What‘s my locker code?", stored))
    }

    @Test
    fun `plural in the question matches the singular in memory`() {
        val stored = "My passport number is 123456."
        assertEquals(stored, answer("what are my passport numbers", stored))
    }

    @Test
    fun `possessive in the memory matches the plain word in the question`() {
        val stored = "Mum's birthday is 14 March."
        assertEquals(stored, answer("when is my mum's birthday", stored))
    }

    // Negative: the no-match and ambiguity paths go to the model.

    @Test
    fun `no memory gives null`() {
        assertNull(answer("What is the test code for locker 7?"))
    }

    @Test
    fun `two memories that both answer give null, never a guess`() {
        assertNull(
            answer(
                "what's the code for locker",
                "The code for locker 7 is 1475.",
                "The code for locker 17 is 4817.",
            ),
        )
    }

    @Test
    fun `only a different locker saved gives null`() {
        assertNull(answer("what's the code for locker 7", "The code for locker 8 is 2007."))
    }

    @Test
    fun `a named number must be in the memory`() {
        assertNull(answer("what's the code for locker 17", "The code for locker 7 is 1475."))
    }

    @Test
    fun `a question with no content words gives null`() {
        assertNull(answer("what is my", "My locker code is 4417."))
    }

    @Test
    fun `a question that is not a lookup gives null`() {
        assertNull(answer("locker 7 code", "The test code for locker 7 is 1475."))
    }

    @Test
    fun `a question that names an unrelated word gives null`() {
        assertNull(answer("what is my locker pin", "My locker code is 4417."))
    }

    // Negative: Opus's hijack cases. Each question shares some words with a memory but asks about something else.

    @Test
    fun `gift question does not fire on a birthday memory`() {
        assertNull(answer("what should I get my mum for her birthday", "Mum's birthday is 14 March."))
    }

    @Test
    fun `weekday question does not fire on a birthday memory`() {
        assertNull(answer("what day of the week is my birthday this year", "My birthday is 14 March."))
    }

    @Test
    fun `next-year age question does not fire on a birth-year memory`() {
        assertNull(answer("what is my son's age next year", "My son was born in 2015."))
    }

    @Test
    fun `renewal question does not fire on a passport memory`() {
        assertNull(answer("when should I renew my passport", "My passport expires on 3 May 2031."))
    }

    @Test
    fun `departure question does not fire on a flight memory`() {
        assertNull(answer("what time should I leave for my 9am flight", "My flight is at 7:45 on Tuesday."))
    }

    @Test
    fun `comparison question does not fire on a single place memory`() {
        assertNull(answer("which is closer, my gym or my office", "My gym is 5 minutes away."))
    }
}
