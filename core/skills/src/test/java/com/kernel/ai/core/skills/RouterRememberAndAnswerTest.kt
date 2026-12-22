package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2956: "remember X. <something else>" keeps its save as it was, and the model answers the something else. */
class RouterRememberAndAnswerTest {

    private val router = QuickIntentRouter()
    private val gate = "Remember my gate code is 7719."

    private fun saves(result: RouteResult): List<String> = when (result) {
        is RouteResult.RegexMatch -> listOf(result)
        is RouteResult.Clauses -> result.clauses.map { it.result }.filterIsInstance<RouteResult.RegexMatch>()
        else -> emptyList()
    }.filter { it.intent.intentName == "save_memory" }.map { it.intent.params["content"].orEmpty() }

    private fun handOff(input: String): String? = (router.route(input) as? RouteResult.Clauses)?.handOff?.handOff

    /**
     * Every made-up probe phrase that saved a memory before this change, with the text it saved then (` | ` between two
     * saves). `same` keeps exactly that text. `thanks` and `takeback` are the only rows whose saved text may change.
     */
    @Test
    fun `every phrase that saved before still saves the same text`() {
        val rows = checkNotNull(javaClass.getResource("/router/remember-2956-saves.tsv")).readText().lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
        assertTrue(rows.size > 250, "${rows.size} rows")
        val wrong = rows.mapNotNull { (kind, before, after, phrase) ->
            val expected = if (kind == "same") before else after
            val got = saves(router.route(phrase)).joinToString(" | ")
            if (got == expected) null else "$kind: '$phrase' saved '$got', expected '$expected'"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `anything that is not clearly plain is saved whole and answered`() {
        listOf(
            "I've fallen.", "Help!", "Help.", "111.", "It's 111.", "It's 40.", "The heater is on fire.", "Her chest is sore.",
            "His son is choking.", "The key is in my throat.", "Mum is in the pool.", "It's in my eye.", "It's my heart.", "She took pills.",
            "It's broken.", "I am locked out of the house", "Sorry, I've cut my hand.", "The baby is in the car.", "Ow.", "Cool.",
        ).forEach { said ->
            assertEquals(listOf("my gate code is 7719. ${said.trimEnd('.', '!')}"), saves(router.route("$gate $said")), said)
            assertEquals(said, handOff("$gate $said"), said)
        }
    }

    @Test
    fun `a clearly plain sentence is saved with no model turn`() {
        listOf(
            "It's 4418.", "4418.", "The password is kereru55.", "His number is 021 555 0188.", "It's under the pot.",
            "The spare key is in the top drawer.", "It is only a test fact.", "Actually.", "Wait.", "Ok.",
        ).forEach { said ->
            val result = router.route("$gate $said")
            assertInstanceOf(RouteResult.RegexMatch::class.java, result, said)
            assertEquals(listOf("my gate code is 7719. ${said.trimEnd('.')}"), saves(result), said)
        }
    }

    @Test
    fun `a turn this route already gave to the model whole still goes there whole`() {
        listOf("No pulse.", "No nuts.", "What's a good side dish?").forEach { said ->
            val result = router.route("$gate $said")
            assertInstanceOf(RouteResult.FallThrough::class.java, result, said)
            assertEquals("$gate $said", (result as RouteResult.FallThrough).input, said)
        }
        assertInstanceOf(RouteResult.RegexMatch::class.java, router.route("Remember Wiremu takes warfarin; no aspirin."))
    }

    @Test
    fun `one sentence that needs an answer sends every later sentence to the model`() {
        assertEquals("It's 4418. I've fallen.", handOff("Remember my gate code. It's 4418. I've fallen."))
        assertEquals("I've fallen.", handOff("hey jandal, can you please remember my gate code is 7719? I've fallen."))
        assertEquals("I've fallen", handOff("Remember my gate code is 7719\nI've fallen"))
    }

    @Test
    fun `a clear take-back saves nothing, says so, and needs no model`() {
        listOf(
            "Don't save that.", "Actually, don't save that.", "Actually, don\u2019t save that please.", "Scrap that.", "scratch that",
            "Actually no.", "Actually, no", "No, don't.", "Never mind.", "Forget it.", "Forget I said that.", "Just kidding.",
            "Wait, don't save that yet.", "I don't want you to save that.", "Actually. Don't save that.", "Actually. Never mind.", "It's 4418. Don't save that.", "No, don't bother.", "Actually, don't bother.",
            "Don't save that. Thanks.", "nah don't save that", "On second thoughts, don't.",
        ).forEach { said ->
            val result = router.route("$gate $said") as? RouteResult.Clauses
            assertNotNull(result, said)
            assertEquals(emptyList<RouteResult.Clauses.Clause>(), result!!.clauses, said)
            assertNull(result.handOff, said)
            assertEquals("I won't save that.", QuickIntentRouter.wontLine(result.skipped.single()), said)
        }
    }

    /** A take-back ends the turn's actions: whatever follows, nothing runs, nothing is saved, and the model hears all of it. */
    @Test
    fun `after a take-back nothing runs or is saved, and the model gets all the later text read-only`() {
        val later = listOf(
            "Call 111.", "Call Mum.", "Cancel all my alarms.", "Delete all my alarms.", "Text Sarah I'm late.", "Turn on the torch.",
            "Turn off the heater.", "Set a timer for 5 minutes.", "Set a timer.", "Remember my shed code is 3302.", "My shed code is 3302.",
            "I've fallen.", "It's 4418.", "Turn on the torch. Set a timer for 5 minutes.",
        )
        for (first in listOf("Scrap that.", "Never mind.", "Don't save that.", "Actually, don't save that.")) {
            for (said in later) for (second in listOf("", " Never mind.", " Scrap that.", " Don't save that.", " No, don't.")) {
                val input = "$gate $first $said$second"
                val result = router.route(input) as RouteResult.Clauses
                assertEquals(emptyList<RouteResult.Clauses.Clause>(), result.clauses, input)
                assertEquals("$said$second", result.handOff?.handOff, input)
                assertNotNull(result.handOff?.frame, input)
            }
        }
        assertEquals("I've fallen.", handOff("$gate Actually, don't save that, I've fallen."))
        assertEquals("I've fallen.", handOff("$gate I've fallen. Don't save that."))
        assertEquals("I've fallen.", handOff("$gate Scrap that. Thanks. I've fallen. Cheers."))
    }

    @Test
    fun `a sentence about the thing in the fact is not a take-back`() {
        listOf(
            "Remember the milk is off. Please don't keep it.", "Remember the milk is off. Don't store it.",
            "Remember the meeting is private. Don't record it.", "Remember the shop is shut on Mondays. Don't bother.",
            "Remember the shop is shut on Mondays. Please don't bother.",
        ).forEach { input ->
            val result = router.route(input)
            assertTrue(result is RouteResult.FallThrough || saves(result).single().startsWith("the "), "$input: $result")
            assertTrue(result !is RouteResult.Clauses || result.clauses.isNotEmpty(), input)
        }
        assertEquals("the milk is off", saves(router.route("Remember the milk is off. Please don't keep it.")).single())
    }

    @Test
    fun `with a sentence in between, only an explicit take-back cancels the save`() {
        listOf(
            "Remember I'm allergic to nuts. Can I eat satay? Never mind.",
            "Remember I'm allergic to nuts. My brother thinks it's funny. I'm joking.",
            "Remember I'm allergic to nuts. It's 4418. Scrap that.",
        ).forEach { input ->
            val result = router.route(input)
            assertTrue(result !is RouteResult.Clauses || result.clauses.isNotEmpty(), "$input: $result")
        }
        listOf("Don't save that.", "Don't remember that.", "I don't want you to save that.").forEach { said ->
            val result = router.route("Remember I'm allergic to nuts. Can I eat satay? $said") as RouteResult.Clauses
            assertEquals(emptyList<RouteResult.Clauses.Clause>(), result.clauses, said)
            assertEquals("Can I eat satay?", result.handOff?.handOff, said)
        }
    }

    @Test
    fun `a long run of take-backs and remembers stays fast`() {
        val started = System.nanoTime()
        val result = router.route("$gate " + "Scrap that. Remember my gate code is 7719. ".repeat(500)) as RouteResult.Clauses
        assertTrue(result.clauses.isEmpty())
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue(ms < 2_000, "$ms ms")
    }

    @Test
    fun `words that may be about the thing itself do not take the save back`() {
        listOf("Cancel it.", "Leave it.", "I changed my mind.", "Delete the old one.", "No.", "\"Never mind.\"").forEach { said ->
            val got = saves(router.route("$gate $said"))
            assertTrue(got.isEmpty() || got.single().startsWith("my gate code is 7719"), "$said: $got")
            assertTrue((router.route("$gate $said") as? RouteResult.Clauses)?.clauses?.isEmpty() != true, said)
        }
    }

    @Test
    fun `thanks is left out and needs no model`() {
        listOf("Thanks.", "Thanks mate.", "Cheers", "Ta.", "Ka pai.", "Perfect!", "Great, thanks.", "Bye.", "Thanks Jandal.", "Thank you so much.").forEach { said ->
            val result = router.route("$gate $said")
            assertInstanceOf(RouteResult.RegexMatch::class.java, result, said)
            assertEquals(listOf("my gate code is 7719"), saves(result), said)
        }
        assertEquals("I've fallen.", handOff("$gate Thanks. I've fallen."))
        assertEquals("Thanks to you I've fallen.", handOff("$gate Thanks to you I've fallen."))
    }

    @Test
    fun `a dropped negation and a later plain-looking save are answered too`() {
        val bleeding = router.route("$gate Don't hang up, I'm bleeding.") as RouteResult.Clauses
        assertEquals("Don't hang up, I'm bleeding.", bleeding.handOff?.handOff)
        assertEquals(FallThroughFrame.Negation, bleeding.handOff?.frame)
        listOf("My baby is choking.", "My chest is sore.").forEach {
            assertEquals(listOf("my gate code is 7719", it), saves(router.route("$gate $it")))
            assertEquals(it, handOff("$gate $it"))
        }
    }

    @Test
    fun `a conditional command or a paste reaches the model read-only`() {
        val conditional = router.route("Remember that my dog is called Biscuit. If Sarah calls, cancel the alarm.") as RouteResult.Clauses
        assertEquals(FallThroughFrame.Conditional, conditional.handOff?.frame)
        val paste = router.route("$gate " + "The boat is on the lake today. ".repeat(8)) as? RouteResult.Clauses
        assertTrue(paste == null || paste.handOff?.frame != null)
    }

    @Test
    fun `other heads, to-dos and single sentences keep their route`() {
        listOf(
            "Remember to call the vet. I've fallen.", "Don't forget my gate code is 7719. I've fallen.", "Remember when we went to Taupo. It was great.",
            "Save that my gate code is 7719. I've fallen.",
        ).forEach { assertNull(handOff(it), it) }
        assertInstanceOf(RouteResult.RegexMatch::class.java, router.route("Remember my doctor is Dr. Patel"))
        assertInstanceOf(RouteResult.RegexMatch::class.java, router.route("Remember my teacher is Mrs. Kemp"))
    }

    @Test
    fun `a long hostile turn stays fast`() {
        val started = System.nanoTime()
        router.route("$gate" + " ".repeat(20_000) + "x" + "\n".repeat(20_000) + "\u2019 ".repeat(5_000))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
    }
}
