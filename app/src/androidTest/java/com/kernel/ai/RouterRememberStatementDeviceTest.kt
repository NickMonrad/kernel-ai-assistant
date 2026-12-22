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
        (result as? RouteResult.RegexMatch)?.takeIf { it.intent.intentName == "save_memory" }?.intent?.params?.get("content")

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

    // #2956 review: the save-and-answer rules, under Android's regex engine (ICU). Same phrases as RouterSaveAndAnswerRulesTest.

    @Test
    fun takeBackThenCallSavesNothingAndRunsTheCall() {
        val result = router.route("Remember my gate code is 7719. Don't save that. Call 111.")
        val clauses = (result as RouteResult.Clauses).clauses
        assertTrue(clauses.none { (it.result as? RouteResult.RegexMatch)?.intent?.intentName == "save_memory" })
        assertTrue(clauses.any { it.result is RouteResult.RegexMatch })
    }

    @Test
    fun correctionAndSemicolonStayInTheSavedText() {
        assertEquals("my shed code is 4417. Actually 4418", saveContent(router.route("Remember my shed code is 4417. Actually 4418.")))
        assertEquals("Wiremu takes warfarin; no aspirin", saveContent(router.route("Remember Wiremu takes warfarin; no aspirin.")))
    }

    @Test
    fun neverMindInsideTheFactStaysInTheSavedText() {
        assertEquals("Tom's advice, never mind the haters", saveContent(router.route("Remember Tom's advice, never mind the haters.")))
    }

    @Test
    fun urgentTextIsNotSavedAsAFact() {
        val clauses = (router.route("Remember my gate code is 7719. It's on fire.") as RouteResult.Clauses).clauses
        assertEquals("my gate code is 7719", saveContent(clauses.first().result))
        assertTrue(clauses.last().result is RouteResult.FallThrough)
    }
}
