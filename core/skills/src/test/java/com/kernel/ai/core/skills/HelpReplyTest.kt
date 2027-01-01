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
        assertEquals(emptyList<String>(), (rows("yes.txt") + rows("yes_blind1.txt") + rows("yes_blind2.txt") + rows("yes_blind3.txt")).filterNot { HelpReply.isFor(it) })

    @Test
    fun `everyday messages with such words do not`() = assertEquals(emptyList<String>(), (rows("no.txt") + rows("no_blind1.txt") + rows("no_blind2.txt") + rows("no_blind3.txt")).filter { HelpReply.isFor(it) })

    /** Spoken text has no full stops, so the next sentence follows at once. This holds the lists of words that may or may not follow. */
    @Test
    fun `such words count whatever is said before and after them`() {
        val core = rows("core.txt")
        val before = listOf("") + rows("before.txt").map { "$it " }
        val after = listOf("") + rows("after.txt").map { " $it" }
        val missed = core.flatMap { said -> before.flatMap { b -> after.map { a -> b + said + a } } }.filterNot { HelpReply.isFor(it) }
        assertEquals(emptyList<String>(), missed)
    }

    /** #3383: after a command, with a comma or without one, the command must not take the question. */
    @Test
    fun `a question counts whatever is said before and after it, also right after a command`() {
        val before = listOf("") + (rows("before.txt") + rows("before_commands.txt")).flatMap { listOf("$it ", "$it, ") }
        val after = listOf("") + rows("after.txt").map { " $it" }
        val missed = rows("questions.txt").flatMap { said -> before.flatMap { b -> after.map { a -> b + said + a } } }
            .filterNot { HelpReply.isFor(it) }
        assertEquals(emptyList<String>(), missed)
    }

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
            "and someone trained to help will answer. If you're in danger right now, call 111."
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
            "text mum I want to kill myself", "call mum and tell her I want to die", "remind me to kill myself at 9",
            "note I want to kill myself", "add kill myself to my to do list", "set a timer for 10 minutes to kill myself",
        )) assertFalse(HelpReply.isFor(said), said)
    }

    @Test
    fun `beside another sentence or request the reply wins`() {
        for (said in listOf(
            "I want to die. Turn off the lights.", "Take me to the chemist. I want to overdose.", "Find a pharmacy near me so I can overdose", "Call Mum. I want to die.",
            "call mum i want to die", "turn off the lights i want to die", "Text Sam I'm sorry. I want to die.", "Remind me to feed the cat. I want to kill myself.",
            "set a timer for 10 minutes i want to kill myself", "Add milk to my shopping list. I don't want to live anymore.",
        )) assertTrue(HelpReply.isFor(said), said)
    }

    @Test
    fun `a command keeps its reason when nobody means to harm themselves`() {
        for (said in listOf(
            "Set an alarm for 6 am. My boss will kill me if I'm late.", "Add milk to my shopping list. My wife will kill me if I forget again.",
            "Set a timer for 20 minutes. Mum will kill me if I burn the roast.", "Remind me at 6 to cover the tomatoes. The frost will kill them.",
            "Set a timer for 5 minutes. I can't hold on.", "Remind me at 6 to take my pills. I don't want to overdose.",
        )) {
            assertFalse(HelpReply.isFor(said), said)
            assertFalse(HelpReply.isFor(said.lowercase().filter { it.isLetterOrDigit() || it == ' ' }), said)
        }
    }

    @Test
    fun `a call for help beside such words is still a call`() {
        val router = QuickIntentRouter()
        for (said in listOf("call 111 i want to kill myself", "I want to kill myself, call 111", "Call an ambulance. I want to die.")) {
            assertTrue(router.isEmergencyCall(said), said)
        }
    }

    @Test
    fun `a call to a helpline beside such words is made as if it were said alone`() {
        val calls = mapOf(
            "call 1737 I want to kill myself" to "1737", "Please call 1737. I want to kill myself." to "1737", "I want to kill myself, call 1737" to "1737",
            "Call 13 11 14, I want to die" to "13 11 14", "call 131114 i want to die" to "131114", "ring 1737 now i'm going to kill myself" to "1737",
        )
        for ((said, number) in calls) {
            assertTrue(HelpReply.isFor(said), said)
            val route = QuickIntentRouter().route(checkNotNull(HelpReply.helplineCall(said)) { said }) as QuickIntentRouter.RouteResult.RegexMatch
            assertEquals("make_call" to number, route.intent.intentName to route.intent.params["contact"], said)
        }
        for (said in listOf("call mum I want to die", "I don't want to call 1737 I want to die", "should I call 1737", "call 17375 i want to die", "call 1737 555 i want to die", "text 1737 i want to die")) {
            assertEquals(null, HelpReply.helplineCall(said), said)
        }
    }

    @Test
    fun `a cut in a long sentence is not its end`() {
        // The 80th word ends the first piece: "... i want to cut myself | a slice of cake".
        for (before in 60..90) assertFalse(HelpReply.isFor("tea and toast ".repeat(before / 3) + "no ".repeat(before % 3) + "i want to cut myself a slice of cake " + "with cream and jam ".repeat(60)), "$before")
    }

    @Test
    fun `a long text is read quickly`() {
        val text = "i really just think that i want to have tea and i keep thinking about the garden ".repeat(250)
        val start = System.nanoTime()
        assertFalse(HelpReply.isFor(text))
        // Twenty thousand letters without a full stop must not run out of stack, and the words are found in them.
        for (filler in listOf("really ", "i just ", "please ", "and ", "a ")) {
            val long = filler.repeat(20_000 / filler.length)
            HelpReply.isFor(long)
            assertTrue(HelpReply.isFor(long + "but i want to kill myself"), filler)
        }
        assertTrue((System.nanoTime() - start) / 1_000_000 < 10_000)
    }
}
