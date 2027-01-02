package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2769. A question about a timer ("is a 20 minute timer enough for rice") must not set or list a timer. ADR-0023
 * frame 4 (question about acting) holds it as a framed `Question` fall-through, so the model answers. The commands and
 * the timer reads around it keep their routes. The classifier must never see a framed question.
 */
class QuickIntentRouterTimerQuestionTest {

    /** Counts classifier calls. A framed question must never reach the classifier. */
    private class CountingClassifier : QuickIntentRouter.IntentClassifier {
        var calls = 0
        override fun classify(input: String): QuickIntentRouter.IntentClassifier.Classification? {
            calls++
            return null
        }
    }

    private fun router(classifier: QuickIntentRouter.IntentClassifier? = null) =
        QuickIntentRouter(classifier = classifier, intentContractRegistry = IntentContractRegistry())

    @ParameterizedTest(name = "[{index}] \"{0}\" falls through as a timer question")
    @ValueSource(
        strings = [
            "is a 20 minute timer enough for rice",
            "how long is a 45 minute timer",
            "why is a 45 minute timer too long",
            "what is a 45 minute timer",
            "would a 10 minute timer be enough",
            "what's a 45 minute timer",
            "are two minute timers enough for eggs",
            "is a 20-minute timer enough",
            "is a 5 minute egg timer enough",
            "is a twenty minute timer enough for rice",
            "why is a forty five minute timer too long",
            "is it a 20 minute timer",
            "is a timer for 10 minutes enough",
            "would a timer for ten minutes be enough",
            "Jandal, is a twenty minute timer enough for rice",
        ],
    )
    fun `a question about a timer falls through framed and never reaches the classifier`(input: String) {
        val classifier = CountingClassifier()
        val result = router(classifier).route(input)

        val fallThrough = assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result, "\"$input\"")
        assertEquals(QuickIntentRouter.FallThroughFrame.Question, fallThrough.frame, "frame for \"$input\"")
        assertNull(fallThrough.bestGuess, "best guess for \"$input\"")
        assertEquals(0, classifier.calls, "classifier calls for \"$input\"")
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" stays a plain fall-through with no frame")
    @ValueSource(strings = ["is 20 minutes enough for rice"])
    fun `timer statements and reads that were never routed still fall through without a frame`(input: String) {
        val result = router().route(input)

        val fallThrough = assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result, "\"$input\"")
        assertNull(fallThrough.frame, "frame for \"$input\"")
        assertNull(fallThrough.bestGuess, "best guess for \"$input\"")
    }

    /** #3418: a question about a timer is framed with or without a time. */
    @Test
    fun `a question about a timer without a time is framed`() {
        val result = assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, router().route("is my timer broken"))
        assertEquals(QuickIntentRouter.FallThroughFrame.Question, result.frame)
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" with a command after the question does not run the command")
    @ValueSource(
        strings = [
            "is a 20 minute timer enough, set a 10 minute timer",
            "is a timer for 10 minutes, set a 5 minute timer",
        ],
    )
    fun `a command joined to a timer question never runs`(input: String) {
        val result = router().route(input)

        assertTrue(result is QuickIntentRouter.RouteResult.FallThrough, "\"$input\" routed as $result")
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" -> set_timer {1} seconds")
    @CsvSource(
        "set a 20 minute timer, 1200",
        "20 minute timer, 1200",
        "start a timer for 45 minutes, 2700",
        "can you set a 20 minute timer, 1200",
        "could you start a 10 minute timer, 600",
    )
    fun `timer commands still set the timer for the spoken duration`(input: String, seconds: String) {
        val result = router().route(input)

        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "\"$input\"")
        assertEquals("set_timer", match.intent.intentName, "intent for \"$input\"")
        assertEquals(seconds, match.intent.params["duration_seconds"], "duration for \"$input\"")
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" -> {1}")
    @CsvSource(
        "how long is left on my timer, get_timer_remaining",
        "how much time is left on the timer, get_timer_remaining",
        "what timers do I have, list_timers",
        "list my timers, list_timers",
    )
    fun `timer reads keep their current routes`(input: String, intentName: String) {
        val result = router().route(input)

        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "\"$input\"")
        assertEquals(intentName, match.intent.intentName, "intent for \"$input\"")
    }
}
