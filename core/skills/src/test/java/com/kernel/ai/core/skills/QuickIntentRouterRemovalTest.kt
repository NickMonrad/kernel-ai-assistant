package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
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
 * test there proves the regex layer decided the route. Classifier stubs answer set_timer or a timer cancel
 * at high confidence to prove a removal lead or a negated cancel never passes that answer through.
 */
class QuickIntentRouterRemovalTest {

    private val regexRouter = QuickIntentRouter()

    private fun classifierReturning(intentName: String) = object : QuickIntentRouter.IntentClassifier {
        override fun classify(input: String) =
            QuickIntentRouter.IntentClassifier.Classification(intentName, 0.95f)
    }

    private fun regexMatch(input: String): QuickIntentRouter.RouteResult.RegexMatch =
        assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, regexRouter.route(input))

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
            "don't remove walk the dog from my reminders",
        ],
    )
    fun `negated, question-framed or preposition-named timer removals do not cancel`(input: String) {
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
            // A comma ends the clause, so a leading "thanks," or "no," does not veto the cancel.
            route("thanks, remove the 5 minute timer", "cancel_timer_named", mapOf("name" to "5 minute")),
            route("no, remove the 5 minute timer", "cancel_timer_named", mapOf("name" to "5 minute")),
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
            route("set a timer for 5 minutes and remove milk from my shopping list", "set_timer"),
        )
    }
}
