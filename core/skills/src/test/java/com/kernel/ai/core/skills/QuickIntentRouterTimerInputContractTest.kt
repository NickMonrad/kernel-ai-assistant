package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

/**
 * #2167 input contract: the router receives the output of TranscriptNormaliser, so these tests route the normalised
 * forms directly (for example "Set a time of a five seconds." arrives here as "Set a timer for five seconds"). They
 * do not exercise the normaliser; the raw-to-route path is covered by TimerMishearPipelineTest in the app module.
 * They also pin the false positives: phrases that must not become set_timer.
 */
class QuickIntentRouterTimerInputContractTest {

    private val router = QuickIntentRouter()

    private fun intentOf(result: QuickIntentRouter.RouteResult): String? = when (result) {
        is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
        is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
        is QuickIntentRouter.RouteResult.ClassifierMatch -> result.intent.intentName
        is QuickIntentRouter.RouteResult.FallThrough -> null
        is QuickIntentRouter.RouteResult.Clauses -> null
    }

    @Test
    fun `normalised connector mishear routes to set timer with the duration`() {
        // "Set a time of a five seconds." and "Set a time at for five seconds." normalise to this.
        val result = router.route("Set a timer for five seconds")
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("set_timer", match.intent.intentName)
        assertEquals("5", match.intent.params["duration_seconds"])
    }

    @Test
    fun `normalised set a timer for minutes routes with the duration in seconds`() {
        // "set a time of 10 minutes" normalises to this.
        val result = router.route("set a timer for 10 minutes")
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("set_timer", match.intent.intentName)
        assertEquals("600", match.intent.params["duration_seconds"])
    }

    @Test
    fun `dangling connector normalised to set a timer asks the duration question`() {
        // "Set a time of" and "set a tim of" normalise to "Set a timer": the timer slot question.
        val result = router.route("Set a timer")
        val needs = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)
        assertEquals("set_timer", needs.intent.intentName)
        assertEquals("duration_seconds", needs.missingSlot.name)
    }

    @Test
    fun `time it with a duration routes as a timer`() {
        // "Time it for five minutes." normalises to this.
        val result = router.route("Set a timer for five minutes")
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("set_timer", match.intent.intentName)
        assertEquals("300", match.intent.params["duration_seconds"])
    }

    @Test
    fun `time it alone stays unrouted`() {
        // Too ambiguous to be a timer without a duration: it falls through, as before.
        assertEquals(null, intentOf(router.route("Time it")))
    }

    @Test
    fun `set a time to call mum is not a timer`() {
        assertEquals(null, intentOf(router.route("set a time to call mum")))
    }

    @Test
    fun `set a time for the meeting is not a timer`() {
        assertNotEquals("set_timer", intentOf(router.route("set a time for the meeting")))
    }

    @Test
    fun `set the time is not a timer`() {
        assertEquals(null, intentOf(router.route("set the time")))
    }

    @Test
    fun `what time is it stays a time query`() {
        assertEquals("get_time", intentOf(router.route("what time is it")))
    }
}
