package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class StoredValueRecallTest {

    private val nick = "Nick"

    private fun answer(question: String, vararg memories: String, userName: String? = nick) =
        StoredValueRecall.answer(question, memories.toList(), userName)

    // Positive: exact values. Memories are third person, as save_memory stores them.

    @Test
    fun `integer value is returned exactly`() {
        val stored = "The test code for locker 7 is 1475."
        assertEquals(stored, answer("What is the test code for locker 7?", stored))
    }

    @Test
    fun `decimal value is returned exactly`() {
        val stored = "The temperature setting is 16.6 degrees."
        assertEquals(stored, answer("What is the temperature setting 16.6?", stored))
    }

    @Test
    fun `long number is returned exactly`() {
        val stored = "Nick's card reference is 4000123456789012."
        assertEquals(stored, answer("What's my card reference 4000123456789012?", stored))
    }

    @Test
    fun `leading zeros are kept`() {
        val stored = "The gate code is 0007."
        assertEquals(stored, answer("what is the gate code 0007", stored))
    }

    @Test
    fun `the named locker is picked from three saved lockers`() {
        val six = "The test code for locker 6 is 2007."
        val seven = "The test code for locker 7 is 1475."
        val eight = "The test code for locker 8 is 30521."
        assertEquals(seven, answer("What is the test code for locker 7?", six, seven, eight))
    }

    @Test
    fun `what's my locker code with one third-person locker memory`() {
        val stored = "Nick's locker code is 2280."
        assertEquals(stored, answer("what's my locker code", stored))
    }

    @Test
    fun `my favourite colour with a third-person memory`() {
        val stored = "Nick's favourite colour is blue."
        assertEquals(stored, answer("what's my favourite colour", stored))
    }

    @Test
    fun `my phone number with a third-person memory`() {
        val stored = "Nick's phone number is 021 555 1234."
        assertEquals(stored, answer("what's my phone number", stored))
    }

    @Test
    fun `when is my flight answers from a stored time`() {
        val stored = "Nick's flight is at 7:45 on Tuesday."
        assertEquals(stored, answer("when is my flight", stored))
    }

    @Test
    fun `tell me a stored code answers verbatim`() {
        val stored = "The code for locker 7 is 1475."
        assertEquals(stored, answer("tell me the code for locker 7", stored))
    }

    @Test
    fun `curly apostrophes match like straight ones`() {
        val stored = "Nick's locker code is 2280."
        assertEquals(stored, answer("What’s my locker code?", stored))
        assertEquals(stored, answer("What‘s my locker code?", stored))
    }

    @Test
    fun `plural in the question matches the singular in memory`() {
        val stored = "Nick's passport number is 123456."
        assertEquals(stored, answer("what are my passport numbers", stored))
    }

    @Test
    fun `possessive in the memory matches the plain word in the question`() {
        val stored = "Mum's birthday is 14 March."
        assertEquals(stored, answer("when is my mum's birthday", stored, userName = null))
    }

    @Test
    fun `a first-person memory is the user's own`() {
        val stored = "My locker code is 2280."
        assertEquals(stored, answer("what's my locker code", stored, userName = null))
    }

    // Negative: no match, ambiguity, and non-lookup questions go to the model.

    @Test
    fun `no memory gives null`() {
        assertNull(answer("What is the test code for locker 7?"))
    }

    @Test
    fun `two memories that both answer give null, never a guess`() {
        assertNull(
            answer(
                "what's the code for locker 7 1475",
                "The code for locker 7 is 1475.",
                "The code for locker 7 is 1475 too.",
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
        assertNull(answer("what is my", "Nick's locker code is 4417."))
    }

    @Test
    fun `a question that is not a lookup gives null`() {
        assertNull(answer("locker 7 code", "The test code for locker 7 is 1475."))
    }

    @Test
    fun `a question that names an unrelated word gives null`() {
        assertNull(answer("what is my locker pin", "Nick's locker code is 4417."))
    }

    @Test
    fun `a possessive for an unknown name is treated as someone else's`() {
        assertNull(answer("what's my locker code", "Nick's locker code is 2280.", userName = null))
    }

    // H1: ordinary chat must not get an unrelated memory. Each question here fired before the fix.

    @Test
    fun `tell me more does not fire`() {
        assertNull(answer("tell me more", "Nick wants to exercise more."))
    }

    @Test
    fun `what do you think does not fire`() {
        assertNull(answer("what do you think", "Nick thinks the test code is 1475."))
    }

    @Test
    fun `what's up does not fire`() {
        assertNull(answer("what's up", "Nick is up early."))
    }

    @Test
    fun `what can you do does not fire`() {
        assertNull(answer("what can you do", "Nick can do the test code 1475."))
    }

    @Test
    fun `what's your name does not fire`() {
        assertNull(answer("what's your name", "Nick's name is Nick."))
    }

    @Test
    fun `what's going on does not fire`() {
        assertNull(answer("what's going on", "Nick is going on a trip."))
    }

    @Test
    fun `what's new does not fire`() {
        assertNull(answer("what's new", "Nick has a new bike."))
    }

    @Test
    fun `what is a mortgage does not fire`() {
        assertNull(answer("what is a mortgage", "Nick's mortgage is with the bank."))
    }

    @Test
    fun `what's for dinner does not fire`() {
        assertNull(answer("what's for dinner", "Nick's dinner is pasta."))
    }

    @Test
    fun `what happened does not fire`() {
        assertNull(answer("what happened", "Nick's flight happened on Tuesday."))
    }

    @Test
    fun `what did I say does not fire`() {
        assertNull(answer("what did I say", "Nick wants to exercise more."))
    }

    @Test
    fun `tell me a story does not fire`() {
        assertNull(answer("tell me a story", "Nick's story is about a dog."))
    }

    @Test
    fun `which dog does not fire`() {
        assertNull(answer("which dog", "Nick's dog is called Rex."))
    }

    @Test
    fun `second-person questions do not fire even when the memory uses the same word`() {
        assertNull(answer("what's your locker code 2280", "Your locker code is 2280."))
    }

    @Test
    fun `what's the news does not fire, news is not stemmed to new`() {
        assertNull(answer("what's the news", "Nick has new glasses."))
    }

    // H2: "my X" must not take a third party's X.

    @Test
    fun `my PIN does not take the wife's PIN`() {
        assertNull(answer("what's my PIN", "Nick's wife's PIN is 4821."))
    }

    @Test
    fun `my name does not take mum's name`() {
        assertNull(answer("what's my name", "Mum's name is Jan."))
    }

    @Test
    fun `my phone number does not take mum's phone number`() {
        assertNull(answer("what's my phone number", "Mum's phone number is 021 555 1234."))
    }

    @Test
    fun `my locker code does not take mum's locker code`() {
        assertNull(answer("what's my locker code", "Mum's locker code is 2280."))
    }

    @Test
    fun `my favourite colour does not take mum's favourite colour`() {
        assertNull(answer("what's my favourite colour", "Mum's favourite colour is green."))
    }

    // Stem guards: the rule is conservative.

    @Test
    fun `short words and -ss -is -us words are not stemmed`() {
        assertEquals("news", StoredValueRecall.stem("news"))
        assertEquals("boss", StoredValueRecall.stem("boss"))
        assertEquals("grass", StoredValueRecall.stem("grass"))
        assertEquals("this", StoredValueRecall.stem("this"))
        assertEquals("bonus", StoredValueRecall.stem("bonus"))
        assertEquals("locker", StoredValueRecall.stem("lockers"))
        assertEquals("code", StoredValueRecall.stem("codes"))
    }
}
