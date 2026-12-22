package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/**
 * #2956 (save and answer): one explicit remember request in a message with other sentences. The request is saved at once;
 * the model answers the rest; only a clear take-back stops the save. Both directions: what is saved, and what is not.
 */
class RouterSaveAndAnswerTest {

    private val router = QuickIntentRouter()

    private fun clauses(input: String): List<RouteResult.Clauses.Clause> {
        val result = router.route(input)
        assertInstanceOf(RouteResult.Clauses::class.java, result, input)
        return (result as RouteResult.Clauses).clauses
    }

    private fun saveContent(input: String): String? =
        (clauses(input)[0].result as? RouteResult.RegexMatch)?.intent?.params?.get("content")

    /** The save, then one model turn for the rest. */
    private fun assertSaveAndModel(input: String) {
        val cs = clauses(input)
        assertEquals("save_memory", (cs[0].result as? RouteResult.RegexMatch)?.intent?.intentName, input)
        assertInstanceOf(RouteResult.FallThrough::class.java, cs[1].result, input)
    }

    /** Nothing saved: the take-back is said back, and the rest (if any) goes to the model. */
    private fun assertTakeBack(input: String) {
        val result = router.route(input)
        assertInstanceOf(RouteResult.Clauses::class.java, result, input)
        val r = result as RouteResult.Clauses
        assertEquals(listOf("don't save that"), r.skipped, input)
        assertEquals(true, r.clauses.none { (it.result as? RouteResult.RegexMatch)?.intent?.intentName == "save_memory" }, input)
    }

    /** The save and a command both run, each as its own clause. */
    private fun assertSaveAndCommand(input: String, command: String) {
        val cs = clauses(input)
        assertEquals("save_memory", (cs[0].result as? RouteResult.RegexMatch)?.intent?.intentName, input)
        assertEquals(command, (cs[1].result as? RouteResult.RegexMatch)?.intent?.intentName, input)
    }

    @Test
    fun `a call for help beside a remember request is saved and the model answers`() {
        listOf("I've fallen.", "I'm hurt.", "Mum is hurt.", "Dad is on the floor.", "My son is choking.", "My chest is sore.")
            .forEach { assertSaveAndModel("Remember my locker code is 5521. $it") }
    }

    @Test
    fun `a statement beside the fact stays in the saved text and the model answers it`() {
        assertEquals("my locker code is 5521. She can't have dairy", saveContent("Remember my locker code is 5521. She can't have dairy."))
        assertSaveAndModel("Remember my locker code is 5521. She can't have dairy.")
    }

    @Test
    fun `a clear take-back saves nothing and says so`() {
        listOf(
            "Remember my locker code is 5521. Don't save that.",
            "Remember my locker code is 5521. Please don't save that.",
            "Remember my locker code is 5521. Actually, don't save that.",
            "Remember my locker code is 5521. I'm kidding, forget it.",
            "Remember my locker code is 5521. That was a joke.",
            "Remember my locker code is 5521. Scrap that.",
            "Remember my locker code is 5521. Never mind.",
            "Remember my locker code is 5521, don't save that.",
        ).forEach { assertTakeBack(it) }
    }

    @Test
    fun `a take-back before a remember request is not saved`() {
        val result = router.route("Don't save that. Remember my locker code is 5521.")
        assertEquals(true, (result as? RouteResult.RegexMatch)?.intent?.intentName != "save_memory")
        assertEquals(true, (result as? RouteResult.Clauses)?.clauses?.none { (it.result as? RouteResult.RegexMatch)?.intent?.intentName == "save_memory" } ?: true)
    }

    @Test
    fun `a take-back with a help call still saves nothing and the call reaches the model`() {
        val cs = clauses("Remember my locker code is 5521. Don't save that. I've fallen.")
        assertEquals(listOf("don't save that"), (router.route("Remember my locker code is 5521. Don't save that. I've fallen.") as RouteResult.Clauses).skipped)
        assertInstanceOf(RouteResult.FallThrough::class.java, cs.single().result)
    }

    @Test
    fun `a command beside a remember request runs as its own clause`() {
        assertSaveAndCommand("Remember that my dog is called Biscuit. Add dog food to the shopping list.", "add_to_list")
        // "Turn the porch light on." has no route of its own here, so the model answers it, with its tools under the lock gate.
        assertSaveAndModel("Remember my locker code is 5521. Turn the porch light on.")
    }

    @Test
    fun `a request or question beside a remember request is read-only for the model`() {
        val cs = clauses("Remember my gate code is 7719. If Rawiri calls, cancel the alarm.")
        val rest = cs[1].result as RouteResult.FallThrough
        assertEquals(FallThroughFrame.Conditional, rest.frame)
        assertSaveAndModel("Remember my gate code is 7719. I want you to text Sarah.")
        assertEquals(FallThroughFrame.UnsafeClauses, (clauses("Remember my gate code is 7719. Is it a test?")[1].result as RouteResult.FallThrough).frame)
    }

    @Test
    fun `a to-do beside a fact is saved as a reminder and the model answers`() {
        val cs = clauses("Remember to feed the cat. I've fallen.")
        assertEquals(true, (cs[0].result as RouteResult.RegexMatch).intent.intentName in setOf("add_reminder", "add_to_list"))
        assertInstanceOf(RouteResult.FallThrough::class.java, cs[1].result)
    }

    @Test
    fun `a comma form with a help call is split`() {
        assertSaveAndModel("Remember my gate code is 7719, I've fallen.")
    }

    @Test
    fun `four sentences keep the fact and the rest in order`() {
        val cs = clauses("Remember my gate code is 7719. Sarah is coming over. I've fallen. Stay with me.")
        assertEquals("save_memory", (cs[0].result as RouteResult.RegexMatch).intent.intentName)
        assertInstanceOf(RouteResult.FallThrough::class.java, cs[1].result)
    }

    @Test
    fun `two save heads are not a save and answer`() {
        val result = router.route("Remember my gate code is 7719. Remember the shed code is 3302.")
        assertEquals(true, (result as? RouteResult.Clauses)?.clauses?.none { it.result is RouteResult.FallThrough } ?: true)
    }

    @Test
    fun `recall is not a save and answer`() {
        val result = router.route("Remember when we went to Taupo. It was great.")
        assertEquals(true, (result as? RouteResult.Clauses)?.clauses?.none { it.result is RouteResult.FallThrough } ?: true)
    }
}
