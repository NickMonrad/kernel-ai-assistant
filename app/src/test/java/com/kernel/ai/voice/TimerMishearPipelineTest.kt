package com.kernel.ai.voice

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.voice.TranscriptNormaliser
import com.kernel.ai.core.voice.VoiceCaptureMode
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
    fun `chat mic dictation set a time for 5 minutes routes to set timer`() {
        val heard = "set a time for 5 minutes"
        val normalised = TranscriptNormaliser.normalise(heard, timerRules = VoiceCaptureMode.Dictation.allowsTimerMishearRules)
        val match = assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            router.route(normalised),
        )
        assertEquals("set_timer", match.intent.intentName)
        assertEquals("300", match.intent.params["duration_seconds"])
    }

    @Test
    fun `free-text slot reply time it for ten minutes is not rewritten`() {
        // A chat message body: the reply must reach the slot as spoken, not become a timer.
        val heard = "time it for ten minutes"
        assertEquals(
            heard,
            TranscriptNormaliser.normalise(heard, timerRules = VoiceCaptureMode.SlotReply.allowsTimerMishearRules),
        )
    }
}
