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
        assertTrue(saveContent(router.route("Please remember my code is 4417. The lounge is dark so switch the lamp on.")) == null)
    }
}
