package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2951 device check (ICU). The remember-with-statement patterns run under Android's regex engine, the same phrases as the
 * JVM unit tests in `RouterRememberWithStatementTest`. A PatternSyntaxException or a different route here is a failure.
 *
 * Run with am instrument, never a Gradle connected task (see .docs/agents/validation.md).
 */
@RunWith(AndroidJUnit4::class)
class RouterRememberStatementDeviceTest {

    private val router = QuickIntentRouter()

    private fun saveContent(result: RouteResult): String? =
        // #2956: a save with something to answer beside it is a one-clause joined request.
        ((result as? RouteResult.Clauses)?.clauses?.singleOrNull()?.result ?: result)
            .let { it as? RouteResult.RegexMatch }?.takeIf { it.intent.intentName == "save_memory" }?.intent?.params?.get("content")

    @Test
    fun statementAfterRememberSavesWholeText() {
        assertEquals(
            "my shed code is 4417. It is only a test fact",
            saveContent(router.route("Please remember my shed code is 4417. It is only a test fact.")),
        )
        assertEquals(
            "my shed code is 4417. Sorry, it's 4418",
            saveContent(router.route("Please remember my shed code is 4417. Sorry, it's 4418.")),
        )
    }

    @Test
    fun statementBeforeRememberStaysInTheSavedText() {
        assertEquals(
            "My shed padlock code is 4417. It is only a test fact",
            saveContent(router.route("It is only a test fact. Please remember my shed padlock code is 4417.")),
        )
    }

    /** #2956: the save, take-back and thanks patterns under ICU. */
    @Test
    fun aSaveWithSomethingElseIsAnsweredToo() {
        val result = router.route("Remember my gate code is 7719. I've fallen.") as RouteResult.Clauses
        assertEquals("my gate code is 7719. I've fallen", saveContent(result))
        assertEquals("I've fallen.", result.handOff?.handOff)
        assertTrue(router.route("Remember my gate code is 7719. It's under the pot.") is RouteResult.RegexMatch)
    }

    @Test
    fun takeBackAndThanksAreNotSaved() {
        val takenBack = router.route("Remember my gate code is 7719. Actually, don\u2019t save that.") as RouteResult.Clauses
        assertTrue(takenBack.clauses.isEmpty() && takenBack.handOff == null)
        assertEquals("my gate code is 7719", saveContent(router.route("Remember my gate code is 7719. Thanks mate.")))
    }

    @Test
    fun aCommandBesideATakenBackSaveStillRunsAndASecondTakeBackStopsIt() {
        val runs = router.route("Remember my gate code is 7719. Don't save that. Set a timer for 5 minutes.") as RouteResult.Clauses
        assertEquals("set_timer", (runs.clauses.single().result as RouteResult.RegexMatch).intent.intentName)
        listOf(
            "Scrap that. Cancel all my alarms. Scrap that.", "Never mind. Call 111. Never mind.", "Scrap that. Text Sarah I'm late.",
            "Scrap that. Turn on the torch. Never mind.", "Scrap that. Remember my shed code is 3302.",
            "Don't save that. Set a timer for 5 minutes. Actually no.",
            "Don't save that. Text Sarah I'm late. Don't bother.",
        ).forEach { said ->
            val result = router.route("Remember my gate code is 7719. $said") as RouteResult.Clauses
            assertTrue(said, result.clauses.isEmpty() && result.handOff?.frame != null)
            assertEquals(said.substringAfter(". "), result.handOff?.handOff)
        }
    }

    /** #3007: the take-back patterns for a command under ICU. Routes only, nothing runs. */
    @Test
    fun aTakenBackCommandRunsNothing() {
        listOf(
            "Delete all my alarms. No, don't.", "Delete all my alarms. Actually, don\u2019t.", "Delete all my alarms. Don't.",
            "Set a timer for 5 minutes. Cancel that.", "Delete all my alarms. Yeah, nah.", "Turn on the torch, no don't.", "Turn on the torch. Wait, no.", "Turn on the torch. No, wait, don't.",
            "Delete all my alarms. No, don't delete them.", "Text Sarah I'm late. No, don't send it.", "delete all my alarms no don't",
        ).forEach { assertEquals(it, "OK, I haven't done anything.", (router.route(it) as? RouteResult.Clauses)?.replyOnly) }
        val help = router.route("Cancel my alarm. No, don't, I've fallen.") as RouteResult.Clauses
        assertEquals("I've fallen.", help.handOff?.handOff)
        val named = router.route("Open the camera. No, don't. I've fallen.") as RouteResult.Clauses
        assertTrue(named.clauses.isEmpty() && named.handOff?.handOff == "I've fallen.")
        val other = router.route("Cancel my alarm. Don't turn on the torch.") as RouteResult.Clauses
        assertEquals("cancel_alarm", (other.clauses.single().result as RouteResult.RegexMatch).intent.intentName)
        listOf("Turn on the torch. Don't turn it off.", "Cancel my Monday alarm. Don't cancel my Tuesday alarm.", "Check my timer. Cancel it.")
            .forEach { assertTrue(it, (router.route(it) as? RouteResult.Clauses)?.replyOnly == null) }
        // "It" is about the later command, and words for someone in the room do not stop a call for help.
        assertEquals(2, (router.route("Turn off the torch. Turn on the wifi. Don't turn it off.") as RouteResult.Clauses).clauses.size)
        // After a take-back the model may answer but not act, and a new command runs.
        val flat = router.route("Delete all my alarms. No, don't. I'm feeling a bit flat today.") as RouteResult.Clauses
        assertTrue(flat.clauses.isEmpty() && flat.handOff?.frame != null)
        val timer = router.route("Delete all my alarms. No, don't. Can you set a timer for 5 minutes, please?") as RouteResult.Clauses
        assertEquals("set_timer", (timer.clauses.single().result as RouteResult.RegexMatch).intent.intentName)
        listOf("Call 111. Don't do it!", "call 111 oh my god no no", "Call 111, oh no, oh no.", "Call 111. Stop!")
            .forEach { assertEquals(it, "make_call", (router.route(it) as RouteResult.RegexMatch).intent.intentName) }
        assertEquals("OK, I haven't done anything.", (router.route("Call 111. No, don't.") as RouteResult.Clauses).replyOnly)
        assertTrue(router.route("cancel the alarm called never mind").let { (it as? RouteResult.Clauses)?.replyOnly } == null)
    }

    /** #3007: routes only; nothing dials or is set here. */
    @Test
    fun aCallForHelpOrANewTimeAfterATakeBackCounts() {
        listOf("Call Mum. No, don't, call 111.", "Delete all my alarms. No, don't. Send help.", "Remember the gate is locked. Don't save that. Call 111.")
            .forEach { assertTrue(it, (router.route(it) as RouteResult.Clauses).emergencyCall != null) }
        listOf(
            "Set an alarm for 7am. Actually no. Make it 8am." to "set_alarm", "Set an alarm for 7am. No, don\u2019t. 8:30 p.m." to "set_alarm",
            "Set a timer for 5 minutes. Actually no. 1 hour and 30 minutes." to "set_timer",
        ).forEach { (said, intent) ->
            val result = router.route(said) as RouteResult.Clauses
            assertEquals(said, intent, (result.clauses.single().result as RouteResult.RegexMatch).intent.intentName)
        }
    }

    @Test
    fun aSentenceAboutTheThingInTheFactKeepsTheSave() {
        assertEquals("the milk is off", saveContent(router.route("Remember the milk is off. Please don't keep it.")))
        listOf(
            "Remember the milk is off. Don't store it.", "Remember the meeting is private. Don't record it.",
            "Remember the shop is shut on Mondays. Don't bother.",
        ).forEach { assertTrue(it, (router.route(it) as? RouteResult.Clauses)?.clauses?.isEmpty() != true) }
        // Nothing beside the save: no "I won't keep it." line and no model turn.
        listOf(
            "Please don't keep it.", "Don\u2019t store it.", "Don't hang on to it.", "Please don't hold on to it any longer.",
            "Don't keep it in the fridge.", "Don't write it down.", "Don't bother.",
        ).forEach { assertTrue(it, router.route("Remember the milk is off. $it") is RouteResult.RegexMatch) }
        val advice = router.route("Remember the milk is off. Don't keep it, I've fallen.") as RouteResult.Clauses
        assertTrue(advice.skipped.isEmpty())
        assertEquals("I've fallen.", advice.handOff?.handOff)
    }

    @Test
    fun aTakeBackThatNamesTheMemorySavesNothing() {
        listOf("Please don't keep it in your memory.", "Don't save that note.", "I don't want that saved.").forEach { said ->
            val result = router.route("Remember the milk is off. $said") as RouteResult.Clauses
            assertTrue(said, result.clauses.isEmpty() && result.handOff == null)
        }
    }

    /** ICU backtracks without end on a repeat inside a repeat; the JVM hides it. */
    @Test(timeout = 20_000)
    fun aLongRunOfSymbolsOrLeadWordsIsFast() {
        listOf("-", "=", "\u2014", "- ", ", ", "no, ", "oh no ", "never mind, ", "please, ", "hmm, ").forEach { unit ->
            val run = unit.repeat(1_900 / unit.length)
            listOf("${run}x", "Don't save that$run x", "Don't keep it$run x").forEach { said ->
                router.route("Remember the milk is off. $said".take(2_000))
            }
        }
    }

    @Test
    fun bareStatementsAreStillRefused() {
        val result = router.route("It is raining. My washing is outside.")
        assertEquals(FallThroughFrame.UnsafeClauses, (result as RouteResult.FallThrough).frame)
        assertTrue(saveContent(result) == null)
    }

    @Test
    fun commandBesideRememberIsNotSavedAsWhole() {
        for (request in listOf("The lounge is dark so switch the lamp on.", "What should I cook for dinner?", "Any ideas for dinner?")) {
            val result = router.route("Please remember my code is 4417. $request") as RouteResult.Clauses
            assertEquals("my code is 4417", saveContent(result))
            assertEquals(request, result.handOff?.handOff)
        }
        for (said in listOf("It opens the blue shed.", "Aroha's locker is 12.", "Her husband drives a ute.", "No wait, 4418.")) {
            assertEquals("my code is 4417. ${said.dropLast(1)}", saveContent(router.route("Please remember my code is 4417. $said")))
        }
    }

    /** #2986: the stops that speech leaves out, under ICU. */
    @Test
    fun speechWithoutStopsIsAnsweredToo() {
        for ((said, asked) in listOf("i've fallen" to "i've fallen", "what should i cook for dinner" to "what should i cook for dinner", "my chest hurts" to "my chest hurts")) {
            val result = router.route("remember my gate code is 7719 $said") as RouteResult.Clauses
            assertEquals(asked, result.handOff?.handOff)
        }
        val back = router.route("remember my dog is called max actually don\u2019t save that") as RouteResult.Clauses
        assertTrue(back.clauses.isEmpty() && back.takenBack == "my dog is called max")
        assertEquals("my favourite song is where is the love", saveContent(router.route("remember my favourite song is where is the love")))
        router.route("remember my gate code is 7719 " + "is my ".repeat(60))
    }

    /** #2844 */
    @Test
    fun aNamedBirthdayIsSaved() {
        val result = router.route("arohas birthday is on the 14th of may") as RouteResult.RegexMatch
        assertEquals("save_important_date", result.intent.intentName)
        assertTrue(router.route("Aroha's birthday is 2 weeks away") !is RouteResult.RegexMatch)
    }
}
