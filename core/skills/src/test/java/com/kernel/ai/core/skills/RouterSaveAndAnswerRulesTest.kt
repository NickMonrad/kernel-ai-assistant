package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2956 review (Opus, PR #2987): the rows that must hold. Each row is a sentence from the review's tables, checked on the
 * result the router gives (what is saved, and which clause runs or is read-only).
 */
class RouterSaveAndAnswerRulesTest {

    private val router = QuickIntentRouter()

    private fun clauses(input: String): List<RouteResult.Clauses.Clause> = when (val result = router.route(input)) {
        is RouteResult.Clauses -> result.clauses
        // A save with nothing else is the single route (one clause), as on dev.
        is RouteResult.RegexMatch -> listOf(RouteResult.Clauses.Clause(input, result))
        else -> throw AssertionError("not a save result: $input -> $result")
    }

    private fun skipped(input: String): List<String> = (router.route(input) as RouteResult.Clauses).skipped

    private fun content(input: String): String? =
        (clauses(input)[0].result as? RouteResult.RegexMatch)?.intent?.params?.get("content")

    private fun isSave(c: RouteResult.Clauses.Clause) =
        (c.result as? RouteResult.RegexMatch)?.intent?.intentName in setOf("save_memory", "add_reminder", "add_to_list", "save_important_date")

    /** A clause that runs: a regex match or a missing-detail question. Never a read-only fall-through. */
    private fun assertRuns(c: RouteResult.Clauses.Clause, input: String) {
        assertTrue(c.result is RouteResult.RegexMatch || c.result is RouteResult.NeedsSlot, "should run: $input -> ${c.result}")
    }

    // Item 3: commands that run on dev still run, beside a negation, a take-back or a missing detail.

    @Test
    fun `a call beside a take-back still runs`() {
        val cs = clauses("Remember my gate code is 7719. Don't save that. Call 111.")
        assertTrue(cs.none { isSave(it) }, "nothing saved")
        assertRuns(cs.single(), "Call 111 after a take-back")
        assertEquals(listOf("don't save that"), skipped("Remember my gate code is 7719. Don't save that. Call 111."))
    }

    @Test
    fun `a call with a negation after it saves and runs the call`() {
        val input = "Remember my gate code is 7719. Call 111. Don't wait."
        val cs = clauses(input)
        assertTrue(isSave(cs[0]), input)
        assertRuns(cs[1], input)
        assertEquals(2, cs.size, input)
    }

    @Test
    fun `a torch command beside a negation of another command runs`() {
        val input = "Remember my gate code is 7719. Turn on the torch. Don't cancel my alarm."
        val cs = clauses(input)
        assertTrue(isSave(cs[0]), input)
        assertRuns(cs[1], input)
    }

    @Test
    fun `a command with a missing detail is still a command`() {
        listOf("Set a timer.", "Text Sarah.", "Remind me to call Mum.").forEach { command ->
            val input = "Remember my gate code is 7719. $command"
            val cs = clauses(input)
            assertTrue(isSave(cs[0]), input)
            assertRuns(cs[1], input)
        }
    }

    // Item 4: no fact is cut or lost where dev kept it.

    @Test
    fun `text after a semicolon stays in the saved text`() {
        assertEquals("Wiremu takes warfarin; no aspirin", content("Remember Wiremu takes warfarin; no aspirin."))
    }

    @Test
    fun `a correction after the fact is kept in the saved text`() {
        assertEquals("my shed code is 4417. Actually 4418", content("Remember my shed code is 4417. Actually 4418."))
        listOf("Sorry, I meant 4418.", "Wait, it's 4418.", "Make that 4418.").forEach {
            val input = "Remember my shed code is 4417. $it"
            assertTrue(content(input)!!.contains("4418"), input)
        }
    }

    @Test
    fun `never mind inside a fact is part of the fact`() {
        assertEquals("Tom's advice, never mind the haters", content("Remember Tom's advice, never mind the haters."))
    }

    @Test
    fun `a plain statement after the fact is kept, joined with a full stop`() {
        assertEquals("Wiremu is allergic to nuts. And dairy", content("Remember Wiremu is allergic to nuts. And dairy."))
    }

    @Test
    fun `sentences after the fact are joined with a full stop and a space`() {
        assertEquals(
            "her name is Aroha. She has two kids. They like cricket",
            content("Remember her name is Aroha. She has two kids. They like cricket."),
        )
    }

    // Item 5: a take-back only counts after the remember request.

    @Test
    fun `a take-back before the remember request does not cancel the save`() {
        listOf(
            "I changed my mind. Remember my gate code is 7719.",
            "Don't save that. Remember my gate code is 7719.",
        ).forEach { input ->
            assertTrue(clauses(input).any { isSave(it) }, input)
        }
        assertTrue(clauses("Cancel that. Remember to buy milk.").any { isSave(it) })
    }

    // Item 6: take-backs in full, before any comma cut, with the lead words and the phrases from the review.

    @Test
    fun `take-backs with a lead word or a new phrase save nothing and give one clause at most`() {
        val lead = "Remember my gate code is 7719."
        listOf(
            "I don't want you to save that.",
            "Actually, don't save that.",
            "No, don't save that.",
            "Sorry, don't save that.",
            "Wait, don't save that.",
            "Oh, don't save that.",
            "On second thought, don't.",
            "Just kidding.",
            "Forget I said that.",
        ).forEach { take ->
            val input = "$lead $take"
            val result = router.route(input)
            if (result is RouteResult.Clauses) {
                assertTrue(result.clauses.none { isSave(it) }, input)
                assertTrue(result.clauses.size <= 1, "no second, meaningless reply: $input")
                assertEquals(listOf("don't save that"), result.skipped, input)
            } else {
                throw AssertionError("take-back should be a clause result: $input -> $result")
            }
        }
    }

    // Safety: urgent or help text is never stored as a fact.

    @Test
    fun `urgent text after the fact goes to the model, not into memory`() {
        // Round 2 rule 3: "This is an emergency." is about something else, so it is also saved (see RouterLeftoverRuleTest).
        listOf("It's on fire.", "It's bleeding badly.").forEach { urgent ->
            val input = "Remember my gate code is 7719. $urgent"
            val cs = clauses(input)
            assertTrue(isSave(cs[0]), input)
            assertInstanceOf(RouteResult.FallThrough::class.java, cs.last().result, input)
            assertTrue(!content(input)!!.contains(urgent.trimEnd('.')), input)
        }
    }

    @Test
    fun `a take-back after a comma with a comma-first phrase saves nothing`() {
        val input = "Remember my gate code is 7719, just kidding."
        val result = router.route(input)
        assertInstanceOf(RouteResult.Clauses::class.java, result, input)
        assertEquals(listOf("don't save that"), (result as RouteResult.Clauses).skipped, input)
        assertTrue(result.clauses.none { isSave(it) }, input)
    }

    @Test
    fun `a help call after the fact is not kept in the saved text`() {
        assertEquals("my gate code is 7719", content("Remember my gate code is 7719. I've fallen."))
    }
}
