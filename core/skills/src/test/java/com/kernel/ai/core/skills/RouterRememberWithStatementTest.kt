package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.natives.clarificationPromptForSaveMemory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2951: a direct "remember" or "save" request with a statement in the same message. A statement after the request stays
 * in the saved text (one route). A statement before it is kept in the saved text too, in front of the save (a pronoun-led one
 * goes after the fact). A bare statement (no save head) and any clause that is a command, a question or a request keep the
 * routing on dev.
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
        // "It opens the blue shed." has an -s verb, which the narrow form no longer accepts: dev's refusal stays.
        assertRefused("Please remember my shed code is 4417. It opens the blue shed.")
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

    // Statement before the request: the statement stays in the saved text, in front of the save.

    @Test
    fun `statement before a remember request stays in the saved text`() {
        assertSingleSave(
            "It is only a test fact. Please remember my shed padlock code is 4417.",
            "My shed padlock code is 4417. It is only a test fact",
        )
        assertSingleSave(
            "I bought a new padlock for the boat. Remember the code is 4417.",
            "I bought a new padlock for the boat. The code is 4417",
        )
        assertSingleSave(
            "The book is on the shelf. Remember my shed code is 4417.",
            "The book is on the shelf. My shed code is 4417",
        )
    }

    @Test
    fun `a statement before a remember request that opens with a pronoun is put after the fact`() {
        assertSingleSave(
            "It is only a test fact. Please remember my test gate code is 1357.",
            "My test gate code is 1357. It is only a test fact",
        )
        assertSingleSave(
            "This is my spare key. Remember the code is 4417.",
            "The code is 4417. This is my spare key",
        )
    }

    @Test
    fun `the join keeps the case of a capital after the second letter, and adds no capital after a semicolon`() {
        assertSingleSave("I bought iPads for the boat. Remember the code is 4417.", "I bought iPads for the boat. The code is 4417")
        assertSingleSave("The lock is stiff; remember the code is 4417.", "The lock is stiff; the code is 4417")
    }

    @Test
    fun `statement before and after a remember request stay in the saved text`() {
        assertSingleSave(
            "Sarah is coming over. Please remember my shed code is 4417. It is only a test fact.",
            "Sarah is coming over. My shed code is 4417. It is only a test fact",
        )
    }

    // A statement with a command verb used as a verb is not clear: dev's route, nothing saved beside it.

    @Test
    fun `a noun that is also a command verb, after a determiner, is a statement`() {
        assertSingleSave("The lock is stiff. Remember my shed code is 4417.", "The lock is stiff. My shed code is 4417")
    }

    @Test
    fun `a command verb used as a verb is not joined`() {
        assertNoSave("It's time to lock the car. Remember my shed code is 4417.")
    }

    @Test
    fun `a statement with a connector is not joined`() {
        assertNoSave("I've fallen and I'm hurt. Remember my shed code is 4417.")
        assertNoSave("Remember my shed code is 4417. The lounge is dark and Sarah is out.")
    }

    // Two saves with a statement: two saves stay two, never one memory with "Remember" inside.

    @Test
    fun `two saves with a statement do not become one memory`() {
        val result = router.route("Remember my shed code is 4417. Remember the gate code is 1357. It is only a test fact.")
        assertFalse(saveContent(result)?.contains("Remember") ?: false)
        assertTrue(result !is RouteResult.RegexMatch || saveContent(result) == null)
    }

    // "Remember when / how / what …" is recall, not a save: dev's route, nothing saved.

    @Test
    fun `remember when is recall and does not save beside a statement`() {
        assertNoSave("Remember when we went to Taupo. It was great.")
        assertNoSave("Remember what I said about the shed. It was a test.")
    }

    // Requests and commands beside a statement: never saved, never swallowed. Each one must stay on dev's route.

    private val requests = listOf(
        // contacting
        "Let Sarah know.", "Give Mum a bell.",
        // home and device
        "Warm the house up.", "Get the lights.", "Lights off.",
        // clock, lists and calendar
        "Snooze my alarm.", "Move my dentist appointment to Friday.", "Ten minute timer please.",
        "I need milk on the shopping list.", "I'd like a reminder about the bins tonight.",
        // asking
        "Search for plumbers in Napier.", "Weather tomorrow.",
        // more requests, not in the examples above
        "Call the plumber now.", "Turn the heating up to 21.", "Open the garage door.", "Lock the front door.",
        "Set a timer for ten minutes.", "Cancel my 3pm meeting.", "Add eggs to the shopping list.", "Play some jazz.",
        "What time is the bus tomorrow?", "Can you book a table for two?", "Find the nearest pharmacy.",
        "Email Sarah the photos.", "I'd like to hear the news.", "I need to call the doctor tomorrow.",
        "Tell Dad dinner is at six.", "Dim the lounge lights.", "Remind me to take the bins out.", "Wake me at 6:30.",
        "Show me my photos from Taupo.",
    )

    @Test
    fun `a request after a remember request is never saved`() {
        requests.forEach { assertNoSave("Please remember my shed code is 4417. $it") }
    }

    @Test
    fun `a request before a remember request is never saved`() {
        requests.forEach { assertNoSave("$it Remember my shed code is 4417.") }
    }

    @Test
    fun `an emergency statement before a remember request reaches the model`() {
        assertNoSave("I've fallen and I'm hurt. Remember my shed code is 4417.")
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

    // #2951 round 3, narrow form. Statements in both orders. A phrase that is not a clear statement is refused, not saved.

    private val narrowRequests = listOf(
        "My shopping list should have eggs on it.",
        "I was hoping for a reminder about the bins tonight.",
        "I would love some jazz.",
        "The latest news please.",
        "The lounge lights down a bit.",
        "The meeting has moved to 3, change it.",
        "I wonder what the weather is like.",
        "Lights are to be off by ten.",
        "The plan is to warm the house up.",
        "My alarm needs to be at 7.",
        "You should warm the house up.",
        "We're out of milk, pop it on the list.",
    )

    // "I'm looking for plumbers in Napier." and "It's freezing, warm the house up." are saved whole on origin/dev too: dev's
    // statement exemption (STATEMENT_CLAUSE_RE) is outside this change. They are not in this list, and are reported, not tested.

    @Test
    fun `a narrow request after a remember request is never saved`() {
        narrowRequests.forEach { assertNoSave("Please remember my shed code is 4417. $it") }
    }

    @Test
    fun `a narrow request before a remember request is never saved`() {
        narrowRequests.forEach { assertNoSave("$it Remember my shed code is 4417.") }
    }

    @Test
    fun `a fall-through statement before a remember request is not joined`() {
        // dev does not refuse these, so the statement join does not run and nothing is saved from the statement.
        assertNoSave("I've fallen. Remember my shed code is 4417.")
        assertNoSave("I'm hurt. Remember my shed code is 4417.")
    }

    @Test
    fun `the saved text of every statement-before phrase passes the save guard`() {
        val phrases = listOf(
            "It is only a test fact. Please remember my test gate code is 1357." to "My test gate code is 1357. It is only a test fact",
            "I bought a new padlock for the boat. Remember the code is 4417." to "I bought a new padlock for the boat. The code is 4417",
            "The book is on the shelf. Remember my shed code is 4417." to "The book is on the shelf. My shed code is 4417",
        )
        phrases.forEach { (input, content) ->
            assertSingleSave(input, content)
            assertNull(clarificationPromptForSaveMemory(content, "Nick"), input)
        }
        assertNotNull(clarificationPromptForSaveMemory("It is on the shelf. That is where I left it.", "Nick"))
    }

    // #2956: a request, a take-back or a call for help beside a remember request is never saved. The turn goes to the model
    // (UnsafeClauses), so the request is handled or Jandal says it was not. Sentence patterns only, no phrase list.

    private val requestsAfterSave = listOf(
        "I'm looking for plumbers in Napier.",
        "It's freezing, warm the house up.",
        "I'm after a good bakery in Hastings.",
        "Can you help me, I'm lost in Taupo?",
        "Dad's on the floor and not moving.",
        "Put the kettle on, would you.",
        "Turn the porch light on.",
    )

    @Test
    fun `a request or a statement with a request after a remember request goes to the model`() {
        requestsAfterSave.forEach { assertRefused("Please remember my shed code is 4417. $it") }
    }

    @Test
    fun `a call for help after a remember request goes to the model`() {
        listOf(
            "I've fallen.", "I'm hurt.", "I'm bleeding badly.", "I'm stuck in the shed.", "I'm not okay.",
            "She's fallen over in the garden.", "Mum has fallen.", "He's fallen and he can't get up.",
        ).forEach { assertRefused("Please remember my shed code is 4417. $it") }
        assertRefused("Remember my shed code is 4417. Mate, I'm stuck in the shed.")
        assertRefused("Please remember Mum's medication is in the blue box. She's fallen over in the garden.")
    }

    @Test
    fun `a call for help before a remember request is not saved`() {
        listOf("I've fallen.", "I'm hurt.", "I'm looking for plumbers in Napier.").forEach { assertNoSave("$it Remember my shed code is 4417.") }
    }

    @Test
    fun `a take-back after a remember request goes to the model, not saved`() {
        listOf(
            "Don't save that.", "Please don't save that.", "Actually, don't save that.", "I'm kidding, forget it.",
            "I don't want you to save that.", "Scrap that.", "Never mind.", "Ignore that.",
        ).forEach { assertRefused("Please remember my shed code is 4417. $it") }
        assertRefused("Remember Hemi's locker is 12. Actually, don't save that.")
    }

    @Test
    fun `a take-back before a remember request is not saved`() {
        assertNoSave("Don't save that. Remember my shed code is 4417.")
        assertNoSave("I'm kidding, forget it. Remember my shed code is 4417.")
    }

    @Test
    fun `plain statements beside a remember request still save`() {
        assertSingleSave("Please remember my shed code is 4417. I'm allergic to peanuts.", "my shed code is 4417. I'm allergic to peanuts")
        assertSingleSave("Please remember my shed code is 4417. It's a Yale lock.", "my shed code is 4417. It's a Yale lock")
        assertSingleSave(
            "Please remember my shed code is 4417. Sorry, it's 4418.",
            "my shed code is 4417. Sorry, it's 4418",
        )
        assertSingleSave("Please remember my shed code is 4417. Actually it's 4418.", "my shed code is 4417. Actually it's 4418")
        assertSingleSave("Please remember my shed code is 4417. The lounge lights are on a timer.", "my shed code is 4417. The lounge lights are on a timer")
        assertSingleSave("Please remember my van rego is KXB412. Mum is coming for tea.", "my van rego is KXB412. Mum is coming for tea")
    }

    @Test
    fun `an ordinary negative fact saves on its own`() {
        assertSingleSave("Remember Wiremu can't take aspirin.", "Wiremu can't take aspirin")
    }
}
