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
        // #2956: a save with something to answer beside it is a one-clause joined request.
        ((result as? RouteResult.Clauses)?.clauses?.singleOrNull()?.result ?: result)
            .let { it as? RouteResult.RegexMatch }?.takeIf { it.intent.intentName == "save_memory" }?.intent?.params?.get("content")

    private fun assertSingleSave(input: String, content: String) {
        val result = router.route(input)
        assertInstanceOf(RouteResult.RegexMatch::class.java, result, input)
        assertEquals(content, saveContent(result), input)
    }

    /** #2956: the same save, and the model answers [asked] too. */
    private fun assertSavedAndAnswered(input: String, content: String, asked: String) {
        val result = assertInstanceOf(RouteResult.Clauses::class.java, router.route(input), input)
        assertInstanceOf(RouteResult.RegexMatch::class.java, result.clauses.single().result, input)
        assertEquals(content, saveContent(result), input)
        assertEquals(asked, result.handOff?.handOff, input)
        assertTrue(result.skipped.isEmpty(), input)
    }

    private fun assertRefused(input: String) {
        val result = router.route(input)
        assertEquals(FallThroughFrame.UnsafeClauses, (result as? RouteResult.FallThrough)?.frame, input)
    }

    private fun assertNoSave(input: String) {
        assertEquals(null, saveContent(router.route(input)), input)
    }

    /** The code alone is saved, and [request] goes to the model, which can carry it out. Or nothing is saved, as before (#2951). */
    private fun assertNotSwallowed(input: String, request: String, code: String = "my shed code is 4417") {
        val result = router.route(input)
        val saved = saveContent(result) ?: return
        assertEquals(code, saved, input)
        assertEquals(request, (result as RouteResult.Clauses).handOff?.handOff, input)
    }

    /** [request] was refused with the save. Now the code is saved and the model gets [request], with the [frame] it has alone. */
    private fun assertHandedOver(request: String, frame: FallThroughFrame? = null) {
        val input = "Please remember my code is 4417. $request"
        val result = assertInstanceOf(RouteResult.Clauses::class.java, router.route(input), input)
        assertEquals("my code is 4417", saveContent(result), input)
        assertEquals(request, result.handOff?.handOff, input)
        assertEquals(frame, result.handOff?.frame, input)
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
        assertSavedAndAnswered(
            "Please remember my shed code is 4417. She has an EpiPen in her bag.",
            "my shed code is 4417. She has an EpiPen in her bag",
            "She has an EpiPen in her bag.",
        )
    }

    @Test
    fun `ordinary statements after a remember request stay in the saved text`() {
        assertSavedAndAnswered(
            "Please remember my shed code is 4417. Sarah is coming over.",
            "my shed code is 4417. Sarah is coming over",
            "Sarah is coming over.",
        )
        assertSavedAndAnswered(
            "Please remember my shed code is 4417. I changed it yesterday.",
            "my shed code is 4417. I changed it yesterday",
            "I changed it yesterday.",
        )
        for (said in listOf("It opens the blue shed.", "Aroha's locker is 12.", "She works at the hospital.", "Her husband drives a ute.")) {
            assertSavedAndAnswered("Please remember my shed code is 4417. $said", "my shed code is 4417. ${said.dropLast(1)}", said)
        }
    }

    @Test
    fun `plain take-back after a remember request stays in the saved text`() {
        assertSavedAndAnswered(
            "Please remember my shed code is 4417. That's wrong.",
            "my shed code is 4417. That's wrong",
            "That's wrong.",
        )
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
        assertNotSwallowed("It's time to lock the car. Remember my shed code is 4417.", "It's time to lock the car.")
    }

    @Test
    fun `a statement with a connector is not joined`() {
        assertNotSwallowed("I've fallen and I'm hurt. Remember my shed code is 4417.", "I've fallen and I'm hurt.")
        assertNotSwallowed("Remember my shed code is 4417. The lounge is dark and Sarah is out.", "The lounge is dark and Sarah is out.")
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
    fun `a request after a remember request is never part of the memory`() {
        requests.forEach { assertNotSwallowed("Please remember my shed code is 4417. $it", it) }
    }

    @Test
    fun `a request before a remember request is never saved`() {
        requests.forEach { assertNotSwallowed("$it Remember my shed code is 4417.", it) }
    }

    @Test
    fun `an emergency statement before a remember request reaches the model`() {
        val input = "I've fallen and I'm hurt. Remember my shed code is 4417."
        assertNotSwallowed(input, "I've fallen and I'm hurt.")
        assertNotNull((router.route(input) as RouteResult.Clauses).handOff)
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

    // Not a statement. A clear question or request goes to the model beside the save. Otherwise dev's refusal stays.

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
    fun `a yes or no question beside a remember request goes to the model`() {
        assertHandedOver("Is it a test?")
    }

    @Test
    fun `a conditional command beside a remember request goes to the model`() {
        assertHandedOver("If Sarah calls, cancel the alarm.", FallThroughFrame.Conditional)
    }

    @Test
    fun `a statement joined to another command does not run it`() {
        assertRefused("Please remember my shed code is 4417. It is a test. Turn on the torch.")
    }

    // Mentions, negations and reports never save beside a statement.

    /** A question or a request in the same message left the fact unsaved, although the user said "remember" (#2951, #2956). */
    @Test
    fun `a question beside a remember request is answered and the fact is saved`() {
        val fact = "my sister lives in Nelson"
        for (asked in listOf("What should I cook for dinner?", "Any ideas for dinner?", "How far is it to Picton?", "Can you tell me a joke?", "Do cats like cheese?", "Should I ring her tonight?")) {
            for (input in listOf("Remember my sister lives in Nelson. $asked", "$asked Remember my sister lives in Nelson.")) {
                val result = assertInstanceOf(RouteResult.Clauses::class.java, router.route(input), input)
                assertEquals(fact, saveContent(result), input)
                assertEquals(asked, result.handOff?.handOff, input)
            }
        }
        val more = router.route("Remember my sister lives in Nelson. She works at the hospital. What should I cook for dinner?") as RouteResult.Clauses
        assertEquals("$fact. She works at the hospital", saveContent(more))
        assertEquals("She works at the hospital. What should I cook for dinner?", more.handOff?.handOff)
    }

    @Test
    fun `a correction beside a remember request stays in the saved text`() {
        for (said in listOf("No wait, 4418.", "Sorry, it's 4418.", "I mean 4418.", "Oops, 4418.", "No, 4418.", "Sorry, 4418 not 4417.")) {
            assertEquals("my shed code is 4417. ${said.dropLast(1)}", saveContent(router.route("Remember my shed code is 4417. $said")), said)
        }
    }

    /** "Sorry, find me a plumber." starts as a correction does. It is not kept, and "No wait, Napier." can't be told from it, so nothing changes there. */
    @Test
    fun `a request that starts like a correction is not part of the memory`() {
        for (said in listOf("Oh, find me a plumber.", "No wait, Napier.", "And remember she hates mushrooms.", "Cancel that.")) {
            assertNoSave("Remember my sister lives in Nelson. $said")
            assertNoSave("Remember my sister lives in Nelson. $said What should I cook?")
        }
    }

    /** A code beside a fact about something else was not asked to be kept. */
    @Test
    fun `a code told beside another fact is not saved`() {
        for (code in listOf("Aroha's locker code is 4417.", "Mum's gate has the code 5521.", "She uses the pin 5521.")) {
            for (input in listOf(
                "Remember my sister works in Nelson. $code", "$code Remember my sister works in Nelson.", "Remember my sister works in Nelson. $code What should I cook?",
                "Remember my sister works in Nelson. What should I cook? $code", "Remember my sister works in Nelson. She likes it there. $code What should I cook?",
            )) assertFalse(Regex("4417|tui4ever|5521").containsMatchIn(saveContent(router.route(input)).orEmpty()), input)
        }
    }

    /** What would be neither kept nor answered as a question keeps the refusal, which says that nothing is saved. */
    @Test
    fun `no statement is lost without a word`() {
        for (input in listOf("Remember my sister lives in Nelson. What should I cook? She works at the hospital.", "Remember my sister lives in Nelson. What should I cook? The red one is hers.")) assertNoSave(input)
    }

    @Test
    fun `what is no clear save beside a question is still not saved`() {
        listOf(
            "Remember what I said. What should I cook?", "Remember when we went to Taupo. What a trip that was!", "Do you remember my sister? What should I cook?",
            "I can't remember my code. What should I do?", "Remember my sister lives in Nelson. Forget my shed code.",
        ).forEach { assertNoSave(it) }
    }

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
        narrowRequests.forEach { assertNotSwallowed("Please remember my shed code is 4417. $it", it) }
    }

    @Test
    fun `a narrow request before a remember request is never saved`() {
        narrowRequests.forEach { assertNotSwallowed("$it Remember my shed code is 4417.", it) }
    }

    @Test
    fun `a fall-through statement before a remember request is not joined`() {
        assertNotSwallowed("I've fallen. Remember my shed code is 4417.", "I've fallen.")
        assertNotSwallowed("I'm hurt. Remember my shed code is 4417.", "I'm hurt.")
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

    @Test
    fun `words that say what the saved thing is for run no command`() {
        assertSingleSave("Please remember my shed code is 4417. That is set to cancel the alarm.", "my shed code is 4417. That is set to cancel the alarm")
        assertSingleSave("Remember my gate code is 7719. It's used to turn off the lights.", "my gate code is 7719. It's used to turn off the lights")
        assertSingleSave("Remember the red remote is in the drawer. It's supposed to turn on the TV.", "the red remote is in the drawer. It's supposed to turn on the TV")
    }

    @Test
    fun `a command after a remember request still runs`() {
        listOf(
            "Remember my gate code is 7719. That is set to cancel the alarm. Set a timer for 5 minutes." to "set_timer",
            "Please remember my shed code is 4417. Cancel the alarm." to "cancel_alarm",
            "Remember my shed code is 4417. Now turn on the torch." to "toggle_flashlight_on",
            "Remember my dog is called Max. It's time to cancel the alarm." to "cancel_alarm",
            "Remember my appointment is on Friday. It's supposed to start at 9 and set an alarm for 8am." to "set_alarm",
            "Remember my appointment is on Friday. It's supposed to start at 9 and set a timer for 5 minutes." to "set_timer",
            "Remember my gate code is 7719. It's used to open the front gate and remind me at 5pm to lock it." to "add_reminder",
            "Remember my gate code is 7719. It's used to open the front gate and what's the weather" to "get_weather",
        ).forEach { (input, intent) ->
            val result = assertInstanceOf(RouteResult.Clauses::class.java, router.route(input), input)
            assertEquals(listOf("save_memory", intent), result.clauses.map { (it.result as RouteResult.RegexMatch).intent.intentName }, input)
        }
    }
}
