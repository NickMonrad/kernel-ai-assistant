package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2217 — "cancel the alarm for 19:30" was routed as a new alarm, and "delete the 19:30 alarm" cancelled the
 * next alarm whatever its time. An alarm cancel that names a clock time carries that time for the handler to
 * match. A past-tense cancel, or a vetoed one, never creates anything.
 *
 * The regex-layer tests use a null classifier, so a RegexMatch proves the pattern decided the route. The
 * classifier stubs answer set_alarm or set_timer at high confidence to prove those answers never pass through.
 */
class QuickIntentRouterAlarmCancelTest {

    private val regexRouter = QuickIntentRouter()

    private fun classifierReturning(intentName: String) = object : QuickIntentRouter.IntentClassifier {
        override fun classify(input: String) =
            QuickIntentRouter.IntentClassifier.Classification(intentName, 0.95f)
    }

    private fun routedIntent(router: QuickIntentRouter, input: String): String? =
        when (val result = router.route(input)) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.ClassifierMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }

    @ParameterizedTest(name = "[{index}] \"{0}\" -> cancel_alarm at {1}")
    @MethodSource("cancelByTimeRoutes")
    fun `regex layer cancels the alarm at the spoken time`(input: String, time: String, ambiguous: Boolean) {
        val result = regexRouter.route(input)

        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "\"$input\"")
        assertEquals("cancel_alarm", match.intent.intentName, "intent for \"$input\"")
        assertEquals(time, match.intent.params["time"], "time for \"$input\"")
        assertEquals(
            if (ambiguous) "true" else null,
            match.intent.params["time_ambiguous"],
            "time_ambiguous for \"$input\"",
        )
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" never sets an alarm even when the classifier says so")
    @MethodSource("cancelByTimeRoutes")
    fun `cancel by time never becomes a set_alarm or set_timer`(input: String, time: String, ambiguous: Boolean) {
        listOf("set_alarm", "set_timer", "add_reminder").forEach { answer ->
            val router = QuickIntentRouter(classifier = classifierReturning(answer))

            assertEquals("cancel_alarm", routedIntent(router, input), "classifier $answer for \"$input\"")
        }
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" falls through: past tense never creates or cancels")
    @ValueSource(
        strings = [
            "deleted the 5 minute timer",
            "I deleted the 5 minute timer",
            "cancelled the 5 minute timer",
            "removed the 5 minute timer",
            "deleted the alarm for 19:30",
            "I deleted the 19:30 alarm",
            "cancelled the alarm for 7:30 pm",
            "I removed my 6 am alarm",
            "I turned off the 7 pm alarm",
        ],
    )
    fun `past tense cancel falls through without creating anything`(input: String) {
        listOf(null, "set_alarm", "set_timer").forEach { answer ->
            val router = QuickIntentRouter(classifier = answer?.let(::classifierReturning))

            val result = router.route(input)

            assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result, "\"$input\" with $answer")
        }
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" falls through: a question or negation is not a cancel")
    @ValueSource(
        strings = [
            "don't cancel the alarm for 19:30",
            "don't delete the 7 am alarm",
            "how do I cancel the alarm for 7:30 pm",
            "how do I delete the 6 am alarm",
            "should I remove the 7:30 alarm",
            "why did you cancel the 7 am alarm",
            "did you cancel the alarm for 19:30",
        ],
    )
    fun `vetoed alarm cancel falls through without setting an alarm`(input: String) {
        listOf(null, "set_alarm", "cancel_alarm").forEach { answer ->
            val router = QuickIntentRouter(classifier = answer?.let(::classifierReturning))

            val result = router.route(input)

            assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result, "\"$input\" with $answer")
        }
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" keeps its set intent")
    @ValueSource(strings = ["stop the music and set an alarm for 7", "set an alarm for 19:30"])
    fun `a set phrasing with a cancel word is still a set`(input: String) {
        assertEquals("set_alarm", clauseIntents(regexRouter.route(input)).last(), "names for '$input'")
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" keeps the cancel of the next alarm")
    @ValueSource(strings = ["cancel my alarm", "turn off my alarm", "Remove the 10 minute alarm"])
    fun `cancel without a time keeps the next-alarm cancel`(input: String) {
        val result = regexRouter.route(input)

        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result, "\"$input\"")
        assertEquals("cancel_alarm", match.intent.intentName)
        assertEquals(null, match.intent.params["time"], "time for \"$input\"")
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" falls through: names no time the router can resolve")
    @ValueSource(
        strings = [
            "cancel the 7:75 alarm",
            "cancel the alarm for 24:00",
            "cancel the 25:00 alarm",
            "cancel the noon alarm",
            "cancel the alarm at seven",
        ],
    )
    fun `unresolvable alarm cancel time falls through without cancelling the next alarm`(input: String) {
        listOf(null, "set_alarm").forEach { answer ->
            val router = QuickIntentRouter(classifier = answer?.let(::classifierReturning))

            val result = router.route(input)

            assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result, "\"$input\" with $answer")
        }
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" keeps its {1} intent: the cancel verb follows remind or set-to")
    @CsvSource(
        "remind me to stop the car alarm tomorrow at 9|add_reminder",
        "set an alarm for 6 am to turn off the alarm system|set_alarm",
        delimiter = '|',
    )
    fun `a create phrasing whose cancel verb follows remind me to or set to keeps its create intent`(input: String, intent: String) {
        listOf(null, intent).forEach { answer ->
            val router = QuickIntentRouter(classifier = answer?.let(::classifierReturning))

            assertEquals(intent, routedIntent(router, input), "\"$input\" with $answer")
        }
    }

    companion object {
        private fun route(input: String, time: String, ambiguous: Boolean = false): Arguments =
            Arguments.of(input, time, ambiguous)

        /**
         * 24-hour clock times are exact. A bare hour from 1 to 12 with no am or pm is ambiguous: the handler
         * matches the alarm at either the am or the pm time, and asks which when both are set.
         */
        @JvmStatic
        fun cancelByTimeRoutes(): List<Arguments> = listOf(
            // 24-hour forms.
            route("cancel the alarm for 19:30", "19:30"),
            route("delete the 19:30 alarm", "19:30"),
            route("remove the alarm at 18:00", "18:00"),
            route("turn off the 19:30 alarm", "19:30"),
            route("stop the alarm for 06:15", "06:15"),
            route("please delete my 18:00 alarm please", "18:00"),
            route("can you cancel the alarm at 13:45", "13:45"),
            // 12-hour forms with am or pm.
            route("cancel the alarm for 7:30 pm", "19:30"),
            route("delete the 7:30pm alarm", "19:30"),
            route("remove my 6 am alarm", "06:00"),
            route("remove my 6am alarm", "06:00"),
            route("turn off the 6 p.m. alarm", "18:00"),
            route("cancel the 6 pm alarm", "18:00"),
            route("cancel the 12:30 am alarm", "00:30"),
            route("cancel the 12 pm alarm", "12:00"),
            route("delete the 7 am alarm", "07:00"),
            // Spoken half past.
            route("cancel the alarm at half past six", "06:30", ambiguous = true),
            route("cancel the alarm at half past six pm", "18:30"),
            // #2223 — "o'clock", dotted and compact (HHMM) times name the alarm too.
            route("cancel the 7 o'clock alarm", "07:00", ambiguous = true),
            route("cancel the seven o'clock alarm", "07:00", ambiguous = true),
            route("cancel the 7 o’clock alarm", "07:00", ambiguous = true),
            route("cancel the 7.30 alarm", "07:30", ambiguous = true),
            route("cancel the 7.30 pm alarm", "19:30"),
            route("cancel the 19.30 alarm", "19:30"),
            route("cancel the 0730 alarm", "07:30"),
            route("cancel the 1930 alarm", "19:30"),
            // A 4-digit time is 24-hour: 1130 is 11:30, never the 23:30 pm alarm. Spoken "7 30" (STT spacing) is 7:30.
            route("cancel the 1130 alarm", "11:30"),
            route("cancel the 7 30 alarm", "07:30", ambiguous = true),
            // Bare hour with no am or pm: ambiguous between the am and pm alarm.
            route("cancel the alarm for 7:30", "07:30", ambiguous = true),
            route("delete the 7:30 alarm", "07:30", ambiguous = true),
            route("cancel the alarm for 7", "07:00", ambiguous = true),
            route("cancel the alarm for 12:30", "12:30", ambiguous = true),
        )
    }
}
