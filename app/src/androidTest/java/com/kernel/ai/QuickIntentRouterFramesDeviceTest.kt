package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR-0023 frames 2 to 4 and the noun-phrase question frame (#2634, #2724, #2744, #2787) on device: the frame regexes
 * must compile and match on the Android regex engine (ICU), not only on the JVM. A null classifier means every
 * RegexMatch comes from a pattern, and a framed clause never reaches a classifier.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentRouterFramesDeviceTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun assertFramed(input: String, frame: QuickIntentRouter.FallThroughFrame) {
        val result = router.route(input)
        assertTrue("\"$input\" must be framed as $frame, was $result",
            result is QuickIntentRouter.RouteResult.FallThrough && result.frame == frame)
    }

    @Test
    fun negationsWithNoNeedToAreFramed() {
        assertFramed("no need to set an alarm for 6, I'm already up", QuickIntentRouter.FallThroughFrame.Negation)
        assertFramed("no need to cancel the alarm", QuickIntentRouter.FallThroughFrame.Negation)
        assertFramed("tomorrow don't cancel the alarm", QuickIntentRouter.FallThroughFrame.Negation)
    }

    @Test
    fun questionsAboutActingAreFramed() {
        assertFramed("should I set an alarm for 7", QuickIntentRouter.FallThroughFrame.Question)
        assertFramed("did I cancel the alarm", QuickIntentRouter.FallThroughFrame.Question)
    }

    @Test
    fun nounPhraseQuestionsAboutAlarmsAreFramed() {
        assertFramed("is a 7am alarm too early", QuickIntentRouter.FallThroughFrame.Question)
        assertFramed("would a 6am alarm be too early", QuickIntentRouter.FallThroughFrame.Question)
        assertFramed("is 6:30 too early for an alarm", QuickIntentRouter.FallThroughFrame.Question)
    }

    @Test
    fun timerStatusQuestionsReadTheTimer() {
        for (input in listOf("is my 20 minute timer finished", "how long is my 20 minute timer", "what's the 20 minute timer at")) {
            val result = router.route(input)
            assertTrue("\"$input\" must read the timer, was $result",
                result is QuickIntentRouter.RouteResult.RegexMatch && result.intent.intentName == "get_timer_remaining")
        }
    }

    @Test
    fun rememberThatStatementsFallThroughUngatedAndNeverRunACommand() {
        for (input in listOf("remind me that I set an alarm for 7", "Jandal, remind me that I set an alarm for 7", "can you remind me that I need milk")) {
            val result = router.route(input)
            assertTrue("\"$input\" must fall through ungated, was $result",
                result is QuickIntentRouter.RouteResult.FallThrough && result.frame == null)
        }
    }

    @Test
    fun commandsKeepTheirRoutes() {
        val result = router.route("could you set an alarm for 7")
        assertTrue("could you set an alarm for 7 must ask for the time, was $result",
            result is QuickIntentRouter.RouteResult.NeedsSlot && result.intent.intentName == "set_alarm")
        val plain = router.route("set an alarm for 7am")
        assertTrue(plain is QuickIntentRouter.RouteResult.RegexMatch && (plain as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName == "set_alarm")
        assertEquals("set_timer", (router.route("set a timer for 5 minutes") as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
    }
}
