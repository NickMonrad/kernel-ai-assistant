package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2205 — "Remove walk the dog from my reminders" was answered "Short timer set for one minute".
 * No regex matched the phrase, so it reached the BERT-tiny classifier, which returned set_timer.
 *
 * The regex-layer tests use a null classifier, so a RegexMatch can only come from a pattern: a passing
 * test there proves the regex layer decided the route. Classifier stubs answer set_timer, get_weather or a
 * timer cancel at high confidence to prove a removal lead or a vetoed cancel never passes that answer through.
 */
class QuickIntentRouterRemovalTest {

    private val regexRouter = QuickIntentRouter()

    private fun classifierReturning(intentName: String) = object : QuickIntentRouter.IntentClassifier {
        override fun classify(input: String) =
            QuickIntentRouter.IntentClassifier.Classification(intentName, 0.95f)
    }

    private fun regexMatch(input: String): QuickIntentRouter.RouteResult.RegexMatch =
        assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, regexRouter.route(input))

    private fun routedIntent(router: QuickIntentRouter, input: String): String? =
        when (val result = router.route(input)) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.ClassifierMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }

    @ParameterizedTest(name = "[{index}] \"{0}\" -> {1}")
    @MethodSource("regexRoutes")
    fun `regex layer routes removal, list and cancel phrasings`(
        input: String,
        intentName: String,
        expectedParams: Map<String, String>,
    ) {
        val match = regexMatch(input)

        assertEquals(intentName, match.intent.intentName)
        expectedParams.forEach { (key, value) ->
            assertEquals(value, match.intent.params[key], "param '$key' for \"$input\"")
        }
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" never creates a timer, alarm or reminder")
    @ValueSource(
        strings = [
            "Remove my reminders",
            "Delete the reminder to walk the dog",
            "Remove the reminder for 5 minutes",
            "Remove the reminder in 5 minutes",
            "Delete the 5 minute reminder",
            "um remove the reminder at 5pm",
            "can you please remove my reminders please",
        ],
    )
    fun `removal phrasings mentioning reminders do not route to a create intent`(input: String) {
        val result = regexRouter.route(input)

        val intentName = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName
        assertFalse(intentName in CREATE_INTENTS, "\"$input\" routed to $intentName")
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" falls through when the classifier says set_timer")
    @ValueSource(strings = ["Remove my reminders", "um remove my reminders", "Delete the reminder to walk the dog"])
    fun `classifier set_timer answer is discarded for a removal lead`(input: String) {
        val router = QuickIntentRouter(classifier = classifierReturning("set_timer"))

        val result = router.route(input)

        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result)
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" falls through instead of removing a reminder")
    @ValueSource(
        strings = [
            "Remove it from my reminders",
            "delete a from my reminders",
            "Remove that from the reminders",
            "um remove them from my reminders",
        ],
    )
    fun `pronoun or one-letter item removed from reminders falls through`(input: String) {
        val result = regexRouter.route(input)

        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result)
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" does not cancel or remove")
    @ValueSource(
        strings = [
            "How do I remove a timer",
            "don't remove the timer",
            "Should I get rid of the egg timer",
            "Remove the batteries from the kitchen timer",
            "Cancel the calendar for the timer",
            "Cancel the reminder for the 5 minute timer",
            "don't remove walk the dog from my reminders",
        ],
    )
    fun `negated, question-framed or determiner-prepositioned timer removals do not cancel`(input: String) {
        val result = regexRouter.route(input)

        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result)
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" discards a classifier cancel")
    @ValueSource(strings = ["don't remove the timer", "How do I remove a timer"])
    fun `classifier cancel answer is discarded for a negated or question-framed timer removal`(input: String) {
        val router = QuickIntentRouter(classifier = classifierReturning("cancel_timer_named"))

        val result = router.route(input)

        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result)
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" falls through and never creates a timer")
    @ValueSource(
        strings = [
            "don't cancel the 5 minute timer",
            "how do I cancel the 5 minute timer",
            "no stop the 5 minute timer",
        ],
    )
    fun `vetoed timer cancel falls through the whole route even when the classifier says set_timer`(input: String) {
        val setTimerRouter = QuickIntentRouter(classifier = classifierReturning("set_timer"))

        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, regexRouter.route(input))
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, setTimerRouter.route(input))
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" never routes to set_timer")
    @ValueSource(
        strings = [
            "don't cancel the 5 minute timer",
            "how do I cancel the 5 minute timer",
            "can I cancel the 10 minute timer",
            "no stop the 5 minute timer",
            "cancel the 5 minutes of rest timer",
            "stop the 2 minutes to go timer",
        ],
    )
    fun `timer cancel phrasings never route to set_timer`(input: String) {
        val setTimerRouter = QuickIntentRouter(classifier = classifierReturning("set_timer"))

        assertFalse(routedIntent(regexRouter, input) == "set_timer", "regex routed \"$input\" to set_timer")
        assertFalse(routedIntent(setTimerRouter, input) == "set_timer", "classifier path routed \"$input\" to set_timer")
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" never runs the stop and sets the timer")
    @ValueSource(strings = ["stop the music and set a timer for 5 minutes"])
    fun `stop joined to a set-timer clause by and runs the stop and the timer`(input: String) {
        // Owner ruling D1: "stop the music" runs as its own clause, next to the timer.
        val names = clauseIntents(regexRouter.route(input))
        assertEquals(listOf("stop_media", "set_timer"), names, "names for '$input'")
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" drops the negated stop and never runs it")
    @ValueSource(strings = ["don't stop the music and set a timer for 5 minutes"])
    fun `a negated stop joined to a set-timer clause never runs and the timer is set`(input: String) {
        // A negated clause ("don't stop") never runs: stop_media is absent, and the timer is the only command.
        val names = clauseIntents(regexRouter.route(input))
        assertEquals(listOf("set_timer"), names, "names for '$input'")
        assertTrue(names.none { it == "cancel_timer" || it == "cancel_alarm" || it == "stop_media" }, "names for '$input': $names")
    }

    @Test
    fun `classifier answer survives a cancel verb in a sentence that names no timer`() {
        val weatherRouter = QuickIntentRouter(classifier = classifierReturning("get_weather"))

        assertEquals("get_weather", routedIntent(weatherRouter, "what time does the rain stop"))
    }

    @Test
    fun `classifier set_timer answer is dropped when a vetoed cancel names a timer`() {
        val setTimerRouter = QuickIntentRouter(classifier = classifierReturning("set_timer"))

        assertInstanceOf(
            QuickIntentRouter.RouteResult.FallThrough::class.java,
            setTimerRouter.route("don't cancel the 5 minute timer"),
        )
        assertInstanceOf(
            QuickIntentRouter.RouteResult.FallThrough::class.java,
            setTimerRouter.route("why does my timer stop"),
        )
    }

    companion object {
        private val CREATE_INTENTS = setOf("set_timer", "set_alarm", "add_reminder")

        private fun route(
            input: String,
            intentName: String,
            params: Map<String, String> = emptyMap(),
        ): Arguments = Arguments.of(input, intentName, params)

        @JvmStatic
        fun regexRoutes(): List<Arguments> = listOf(
            // Reminders: the container noun, with and without the filler / please leads.
            route(
                "Remove walk the dog from my reminders",
                "remove_from_list",
                mapOf("item" to "walk the dog", "list_name" to "reminders list", "fallback_list_name" to "to-do list"),
            ),
            route("Delete walk the dog from my reminders", "remove_from_list", mapOf("item" to "walk the dog")),
            route("um remove walk the dog from my reminders", "remove_from_list", mapOf("item" to "walk the dog")),
            route(
                "can you please remove walk the dog from my reminders please",
                "remove_from_list",
                mapOf("item" to "walk the dog"),
            ),
            route(
                "okay, please remove walk the dog from my reminders.",
                "remove_from_list",
                mapOf("item" to "walk the dog"),
            ),
            // Explicit "from my <name> list" works for any list name.
            route("Remove walk the dog from my alarms list", "remove_from_list", mapOf("item" to "walk the dog")),
            route("Delete milk from my timer list", "remove_from_list", mapOf("item" to "milk")),
            route(
                "Remove eggs from my reminders list",
                "remove_from_list",
                mapOf("item" to "eggs", "list_name" to "reminders list"),
            ),
            route("Remove eggs from my 10 minute timer list", "remove_from_list", mapOf("item" to "eggs")),
            // Timer removals become cancels, never a 300 s set_timer.
            route("Remove the 5 minute timer", "cancel_timer_named", mapOf("name" to "5 minute")),
            route("um remove the 5 minute timer", "cancel_timer_named", mapOf("name" to "5 minute")),
            route("so, clear the 5 minute timer", "cancel_timer_named", mapOf("name" to "5 minute")),
            route("Get rid of the 5 minute timer", "cancel_timer_named", mapOf("name" to "5 minute")),
            route("Delete the 10 minute timer", "cancel_timer_named", mapOf("name" to "10 minute")),
            route("Cancel the 5 minute timer", "cancel_timer_named", mapOf("name" to "5 minute")),
            route("Remove the pasta timer", "cancel_timer_named", mapOf("name" to "pasta")),
            // Full timer names survive: prepositions without a determiner, and "and", stay in the name.
            route("Cancel the cup of tea timer", "cancel_timer_named", mapOf("name" to "cup of tea")),
            route("Stop the fish and chips timer", "cancel_timer_named", mapOf("name" to "fish and chips")),
            route("Cancel the time to go timer", "cancel_timer_named", mapOf("name" to "time to go")),
            route("Cancel the bread and butter timer", "cancel_timer_named", mapOf("name" to "bread and butter")),
            route("Cancel the 5 minutes of rest timer", "cancel_timer_named", mapOf("name" to "5 minutes of rest")),
            route("Stop the 2 minutes to go timer", "cancel_timer_named", mapOf("name" to "2 minutes to go")),
            // A comma ends the clause, so a leading "thanks," or "no," does not veto the cancel.
            route("thanks, remove the 5 minute timer", "cancel_timer_named", mapOf("name" to "5 minute")),
            route("no, remove the 5 minute timer", "cancel_timer_named", mapOf("name" to "5 minute")),
            // A comma also ends the name: "stop the music, set a timer" is a set, not a cancel of "music, set a".
            route("stop the music, set a timer for 5 minutes", "set_timer", mapOf("duration_seconds" to "300")),
            route("Remove the timer for 5 minutes", "cancel_timer"),
            route("Remove all timers", "cancel_timer", mapOf("all" to "true")),
            route("Cancel my timers", "cancel_timer", mapOf("all" to "true")),
            // Alarm removals become cancels.
            route("Remove the 10 minute alarm", "cancel_alarm"),
            route("Delete the 7 am alarm", "cancel_alarm"),
            route("Delete the alarm for 6 am", "cancel_alarm"),
            route("Remove the alarm at 7:30", "cancel_alarm"),
            route("Cancel the 7 am alarm", "cancel_alarm"),
            // Guards: create phrasings that contain a removal verb keep their create intent.
            route("remind me to remove the bins at 7pm", "add_reminder"),
            route("set a timer for 5 minutes and take eggs off the grocery list", "set_timer"),
        )
    }
}
