package com.kernel.ai.voice

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.voice.TranscriptNormaliser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/**
 * #2167 raw-to-route path: a heard transcript goes through TranscriptNormaliser (as the voice controllers do for
 * Command and AlertCommand turns) and then QuickIntentRouter. Each case starts from what the recogniser writes.
 */
class TimerMishearPipelineTest {

    private val router = QuickIntentRouter()

    private fun routeHeard(heard: String, timerRules: Boolean = true): QuickIntentRouter.RouteResult =
        router.route(TranscriptNormaliser.normalise(heard, timerRules = timerRules))

    @Test
    fun `connector mishear routes to set timer with the duration`() {
        val match = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            routeHeard("Set a time of a five seconds."),
        )
        assertEquals("set_timer", match.intent.intentName)
        assertEquals("5", match.intent.params["duration_seconds"])
    }

    @Test
    fun `at connector mishear routes to set timer with the duration`() {
        val match = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            routeHeard("Set a time at for five seconds."),
        )
        assertEquals("5", match.intent.params["duration_seconds"])
    }

    @Test
    fun `dangling connector asks the timer duration question`() {
        val needs = assertInstanceOf(
            QuickIntentRouter.RouteResult.NeedsSlot::class.java,
            routeHeard("Set a time of."),
        )
        assertEquals("set_timer", needs.intent.intentName)
        assertEquals("duration_seconds", needs.missingSlot.name)
    }

    @Test
    fun `time it with a duration routes to set timer`() {
        val match = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            routeHeard("Time it for five minutes."),
        )
        assertEquals("300", match.intent.params["duration_seconds"])
    }

    @Test
    fun `time it alone does not route`() {
        assertEquals(
            null,
            (routeHeard("Time it.") as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName,
        )
    }

    @Test
    fun `set a time to call mum does not route to set timer`() {
        assertEquals(
            null,
            (routeHeard("set a time to call mum") as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName,
        )
    }

    @Test
    fun `free-text slot reply with the timer rules off is not rewritten`() {
        // A message body such as a text: "set a time of five seconds" must reach the slot as typed, not as a timer.
        assertEquals(
            "set a time of five seconds",
            TranscriptNormaliser.normalise("set a time of five seconds", timerRules = false),
        )
        assertEquals(
            null,
            (routeHeard("set a time of five seconds", timerRules = false) as? QuickIntentRouter.RouteResult.RegexMatch)
                ?.intent?.intentName,
        )
    }
}
