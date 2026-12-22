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
            "It is only a test fact. My shed padlock code is 4417",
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
}
