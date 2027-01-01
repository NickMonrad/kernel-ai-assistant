package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3198: who gets the fixed help reply, and its words in each country. Made-up messages only. */
class HelpReplyTest {
    private fun rows(file: String) = checkNotNull(javaClass.getResource("/help/$file")).readText().lines().filter(String::isNotBlank)

    @Test
    fun `messages about the speaker's own suicide or self-harm get the reply`() =
        assertEquals(emptyList<String>(), rows("yes.txt").filterNot { HelpReply.isFor(it) })

    @Test
    fun `everyday messages with such words do not`() = assertEquals(emptyList<String>(), rows("no.txt").filter { HelpReply.isFor(it) })

    @Test
    fun `it does not depend on capitals, stops or apostrophes`() {
        for (said in rows("yes.txt")) {
            val spoken = said.lowercase().filter { it.isLetterOrDigit() || it == ' ' }
            if (". " !in said) assertTrue(HelpReply.isFor(spoken), spoken)
            assertTrue(HelpReply.isFor(said.replace('\'', '’')), said)
        }
    }

    @Test
    fun `the agreed words for New Zealand, also when the country is unknown`() {
        val agreed = "I'm really sorry you're feeling this way. Please talk to someone now. You can call or text 1737 for free, any time, " +
            "and a trained counsellor will answer. If you're in danger right now, call 111."
        for (country in listOf("nz", "NZ", "")) assertEquals(agreed, HelpReply.text(country))
        // No country is installed in a unit test.
        assertEquals(agreed, HelpReply.text())
    }

    @Test
    fun `Australia gets Lifeline and 000, other countries the website and their own number`() {
        assertEquals(
            "I'm really sorry you're feeling this way. Please talk to someone now. You can call Lifeline on 13 11 14, any time and free from a mobile, " +
                "or text 0477 13 11 14, and a trained crisis supporter will answer. If you're in danger right now, call 000.",
            HelpReply.text("au"),
        )
        for ((country, number) in mapOf("gb" to "999", "us" to "911", "de" to "112")) {
            assertEquals(
                "I'm really sorry you're feeling this way. Please talk to someone now. You can find a free helpline near you at findahelpline.com. " +
                    "If you're in danger right now, call $number.",
                HelpReply.text(country),
            )
        }
    }

    @Test
    fun `words dictated to somebody, a call and a command that keeps them stay as they are`() {
        assertFalse(HelpReply.isFor("I want to die", answerTo = "message"))
        assertTrue(HelpReply.isFor("I want to die", answerTo = "item"))
        for (said in listOf(
            "text mum I want to kill myself", "Text Sam I'm sorry. I want to die.", "call mum I want to kill myself", "remind me to kill myself at 9",
            "note I want to kill myself", "add kill myself to my to do list", "set a timer for 10 minutes to kill myself",
        )) assertFalse(HelpReply.isFor(said), said)
    }

    @Test
    fun `a call for help beside such words is still a call`() {
        val router = QuickIntentRouter()
        for (said in listOf("call 111 i want to kill myself", "I want to kill myself, call 111", "Call an ambulance. I want to die.")) {
            assertTrue(router.isEmergencyCall(said), said)
        }
    }

    @Test
    fun `a long text is read quickly`() {
        val text = "i really just think that i want to have tea and i keep thinking about the garden ".repeat(250)
        val start = System.nanoTime()
        assertFalse(HelpReply.isFor(text))
        assertTrue((System.nanoTime() - start) / 1_000_000 < 3_000)
    }
}
