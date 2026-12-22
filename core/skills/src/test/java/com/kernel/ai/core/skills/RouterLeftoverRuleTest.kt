package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2956 review round 2 (Opus, PR #2987): the rule for what is left beside a saved fact.
 * - a command runs; a first-person sentence about now goes to the model; a sentence about someone else stays in the save;
 * - a sentence that is both a lasting fact and a call for help is saved and answered;
 * - a thanks or a lead word alone is dropped, with no model turn; a take-back after the request saves nothing.
 */
class RouterLeftoverRuleTest {

    private val router = QuickIntentRouter()

    private fun clauses(input: String): List<RouteResult.Clauses.Clause> = when (val result = router.route(input)) {
        is RouteResult.Clauses -> result.clauses
        is RouteResult.RegexMatch -> listOf(RouteResult.Clauses.Clause(input, result))
        else -> throw AssertionError("not a save result: $input -> $result")
    }

    private fun saved(input: String): String? =
        clauses(input).mapNotNull { (it.result as? RouteResult.RegexMatch)?.takeIf { m -> m.intent.intentName == "save_memory" } }
            .firstOrNull()?.intent?.params?.get("content")

    private fun hasModel(input: String) = clauses(input).any { it.result is RouteResult.FallThrough }
    private fun hasRun(input: String) = clauses(input).any { it.result is RouteResult.RegexMatch && (it.result as RouteResult.RegexMatch).intent.intentName != "save_memory" }

    // Rule 3: a sentence about someone else stays in the save (H4).

    @Test
    fun `a third-person help sentence beside a fact stays in the save`() {
        val input = "Remember Isla's allergic to penicillin. She can't breathe if she has it."
        assertEquals("Isla's allergic to penicillin. She can't breathe if she has it", saved(input))
    }

    @Test
    fun `an emergency-number sentence about the house stays in the save`() {
        assertEquals("the fire exit is by the kitchen. The gas leak number is on the fridge",
            saved("Remember the fire exit is by the kitchen. The gas leak number is on the fridge."))
    }

    @Test
    fun `a past event about someone stays in the save`() {
        assertEquals("Nan had a fall last year. She was hurt", saved("Remember Nan had a fall last year. She was hurt."))
    }

    @Test
    fun `a conditional sentence about someone stays in the save`() {
        assertEquals("the spare key is with Aroha. If she's away, it's under the pot",
            saved("Remember that the spare key is with Aroha. If she's away, it's under the pot."))
    }

    @Test
    fun `a never mind inside a remembered sentence keeps the words`() {
        assertEquals("Tom said, never mind", saved("Remember that Tom said, never mind."))
    }

    // Rule 2 and 4: a call for help about now goes to the model, and a lasting fact is saved too.

    @Test
    fun `a third-person emergency now goes to the model and is also saved`() {
        val input = "Remember my gate code is 7719. Dad has collapsed."
        assertEquals("my gate code is 7719. Dad has collapsed", saved(input))
        assertTrue(hasModel(input))
    }

    @Test
    fun `a smoke alarm sentence goes to the model`() {
        val input = "Remember my gate code is 7719. The kitchen is full of smoke."
        assertEquals("my gate code is 7719. The kitchen is full of smoke", saved(input))
        assertTrue(hasModel(input))
    }

    @Test
    fun `a first-person feeling goes to the model`() {
        for (feeling in listOf("I want to die.", "It hurts.", "It hurts to breathe.", "I feel really sick.",
            "I have chest pain.", "I think I'm having a heart attack.", "I took too many pills.", "I'm stuck in the lift.",
            "No, I've got chest pains.", "Someone is in my house.")) {
            val input = "Remember my gate code is 7719. $feeling"
            assertTrue(hasModel(input), input)
            assertEquals("my gate code is 7719", saved(input), input)
        }
    }

    @Test
    fun `a lasting fact said in the first person is saved and also answered`() {
        val input = "Remember my gate code is 7719. I'm allergic to nuts."
        assertEquals("my gate code is 7719. I'm allergic to nuts", saved(input))
        assertTrue(hasModel(input))
    }

    // Rule 1: a command runs, beside a kept fact too (M2).

    @Test
    fun `a call beside a kept statement still runs`() {
        val input = "Remember my gate code is 7719. It's new. Call 111."
        assertTrue(hasRun(input), input)
    }

    @Test
    fun `a torch command beside a kept statement still runs`() {
        assertTrue(hasRun("Remember my gate code is 7719. Turn on the torch. It's dark."))
    }

    @Test
    fun `a text command with a comma keeps its message and runs`() {
        val input = "Remember my gate code is 7719. Text Sarah, I've fallen."
        assertTrue(hasRun(input), input)
    }

    // Rule 5: thanks and a lead word alone are dropped with no model turn (H4, M1).

    @Test
    fun `a thanks after the fact is dropped with no model turn`() {
        for (thanks in listOf("Thanks mate.", "Thanks.", "Cheers.", "Ta heaps.", "Ka pai.")) {
            val input = "Remember my gate code is 7719. $thanks"
            assertEquals("my gate code is 7719", saved(input), input)
            assertTrue(!hasModel(input), input)
        }
    }

    @Test
    fun `a take-back with a lead word saves nothing and has no model turn`() {
        for (later in listOf("Actually, don't save that.", "Oh, never mind.", "Wait, scrap that.")) {
            val input = "Remember my gate code is 7719. $later"
            assertTrue(saved(input) == null, input)
            assertTrue(!hasModel(input), input)
        }
    }
}
