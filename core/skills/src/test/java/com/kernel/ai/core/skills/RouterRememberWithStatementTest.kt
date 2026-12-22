package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2951: a direct "remember" or "save" request with a statement in the same message. A statement after the request stays
 * in the saved text (one route). A statement before it is dropped, and the save is routed from its head. A bare statement
 * (no save head) and any clause that is a command, a question or a request keep the routing on dev.
 */
class RouterRememberWithStatementTest {

    private val router = QuickIntentRouter()

    private fun saveContent(result: RouteResult): String? =
        (result as? RouteResult.RegexMatch)?.takeIf { it.intent.intentName == "save_memory" }?.intent?.params?.get("content")

    private fun assertSingleSave(input: String, content: String) {
        val result = router.route(input)
        assertInstanceOf(RouteResult.RegexMatch::class.java, result, input)
        assertEquals(content, saveContent(result), input)
    }

    private fun assertRefused(input: String) {
        val result = router.route(input)
        assertEquals(FallThroughFrame.UnsafeClauses, (result as? RouteResult.FallThrough)?.frame, input)
    }

    private fun assertNoSave(input: String) {
        assertEquals(null, saveContent(router.route(input)), input)
    }

    // Statement after the request: one save, the statement stays in the saved text.

    @Test
    fun `statement after a remember request stays in the saved text`() {
        assertSingleSave(
            "Please remember my shed code is 4417. It is only a test fact.",
            "my shed code is 4417. It is only a test fact",
        )
    }

    @Test
    fun `correction after a remember request stays in the saved text`() {
        assertSingleSave("Please remember my shed code is 4417. Sorry, it's 4418.", "my shed code is 4417. Sorry, it's 4418")
    }

    @Test
    fun `fact about a person after a remember request stays in the saved text`() {
        assertSingleSave(
            "Please remember my shed code is 4417. She has an EpiPen in her bag.",
            "my shed code is 4417. She has an EpiPen in her bag",
        )
    }

    @Test
    fun `ordinary statements after a remember request stay in the saved text`() {
        assertSingleSave("Please remember my shed code is 4417. Sarah is coming over.", "my shed code is 4417. Sarah is coming over")
        assertSingleSave("Please remember my shed code is 4417. I changed it yesterday.", "my shed code is 4417. I changed it yesterday")
        assertSingleSave("Please remember my shed code is 4417. It opens the blue shed.", "my shed code is 4417. It opens the blue shed")
    }

    @Test
    fun `plain take-back after a remember request stays in the saved text`() {
        assertSingleSave("Please remember my shed code is 4417. That's wrong.", "my shed code is 4417. That's wrong")
    }

    @Test
    fun `save head without please, and a contraction statement, save the same way`() {
        assertSingleSave("Remember my shed code is 4417. It is only a test fact.", "my shed code is 4417. It is only a test fact")
        assertSingleSave("Please remember my shed code is 4417. It's only a test fact.", "my shed code is 4417. It's only a test fact")
    }

    // Statement before the request: the first sentence is dropped, the save is routed from its head.

    @Test
    fun `statement before a remember request is dropped and the save is routed from its head`() {
        assertSingleSave("It is only a test fact. Please remember my shed padlock code is 4417.", "my shed padlock code is 4417")
    }

    @Test
    fun `statement before a remember request, with a statement after it, keeps the statement after`() {
        assertSingleSave(
            "Sarah is coming over. Please remember my shed code is 4417. It is only a test fact.",
            "my shed code is 4417. It is only a test fact",
        )
    }

    // Two facts: unchanged, each saves on its own.

    @Test
    fun `two remember requests in one message still save as two`() {
        val result = router.route("Please remember my shed code is 4417. Remember the blue shed is by the fence.")
        assertInstanceOf(RouteResult.Clauses::class.java, result)
        assertTrue(result is RouteResult.Clauses && result.clauses.size == 2)
    }

    // Bare statements (no save head) behave as on dev: refused as a joined turn, and nothing is saved.

    @Test
    fun `bare statements without a save head are not saved`() {
        assertRefused("My flight is delayed. The airline is hopeless.")
        assertRefused("My mum is in hospital. She has pneumonia.")
        assertRefused("My back is sore. It has been hurting for days.")
        assertRefused("It is raining. My washing is outside.")
        assertNoSave("My flight is delayed. The airline is hopeless.")
        assertNoSave("It is raining. My washing is outside.")
    }

    // Spoken input without punctuation is unchanged (one clause, as on dev).

    @Test
    fun `unpunctuated remember request keeps its dev content`() {
        assertSingleSave(
            "please remember my shed code is 4417 it is only a test fact",
            "my shed code is 4417 it is only a test fact",
        )
    }

    // Not a statement: keep the refusal on dev.

    @Test
    fun `a request to text someone beside a remember request keeps the refusal`() {
        assertRefused("Please remember my code is 4417. I want you to text Sarah.")
    }

    @Test
    fun `a command after a conjunction beside a remember request keeps the refusal`() {
        assertRefused("Please remember my code is 4417. The lounge is dark so switch the lamp on.")
    }

    @Test
    fun `a put-it command beside a remember request keeps the refusal`() {
        assertRefused("Please remember my code is 4417. The meeting is at 3, put it in my calendar.")
    }

    @Test
    fun `a yes or no question beside a remember request keeps the refusal`() {
        assertRefused("Please remember my code is 4417. Is it a test?")
    }

    @Test
    fun `a conditional command beside a remember request keeps the refusal`() {
        assertRefused("Please remember my code is 4417. If Sarah calls, cancel the alarm.")
    }

    @Test
    fun `a statement joined to another command does not run it`() {
        assertRefused("Please remember my shed code is 4417. It is a test. Turn on the torch.")
    }

    // Mentions, negations and reports never save beside a statement.

    @Test
    fun `negated remember request does not save`() {
        assertNoSave("Please don't remember my shed padlock code is 4417. It is only a test fact.")
    }

    @Test
    fun `question about remembering does not save`() {
        assertNoSave("Did you remember my new test shed padlock code is 4417? It is only a test fact.")
    }

    @Test
    fun `report about remembering does not save`() {
        assertNoSave("I told you to remember my shed padlock code is 4417. It is only a test fact.")
    }
}
