package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2205 — "Remove walk the dog from my reminders" was answered "Short timer set for one minute".
 * No regex matched the phrase, so it reached the BERT-tiny classifier, which returned set_timer.
 *
 * Removal phrasings must route to list or cancel intents and never to a timer, alarm or reminder create.
 * The classifier stub below always answers set_timer at high confidence, so any test that passes proves
 * the regex layer decided the route.
 */
class QuickIntentRouterRemovalTest {

    private val setTimerClassifier = object : QuickIntentRouter.IntentClassifier {
        override fun classify(input: String) =
            QuickIntentRouter.IntentClassifier.Classification("set_timer", 0.95f)
    }

    private val router = QuickIntentRouter(classifier = setTimerClassifier)

    private fun routedIntentName(result: QuickIntentRouter.RouteResult): String? = when (result) {
        is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
        is QuickIntentRouter.RouteResult.ClassifierMatch -> result.intent.intentName
        is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
        is QuickIntentRouter.RouteResult.FallThrough -> null
    }

    @Test
    fun `remove walk the dog from my reminders routes to remove_from_list`() {
        val result = router.route("Remove walk the dog from my reminders")

        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("remove_from_list", match.intent.intentName)
        assertEquals("walk the dog", match.intent.params["item"])
        assertEquals("reminders list", match.intent.params["list_name"])
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" never creates a timer, alarm or reminder")
    @ValueSource(
        strings = [
            "Remove walk the dog from my reminders",
            "Delete walk the dog from my reminders",
            "Remove my reminders",
            "Delete the reminder to walk the dog",
            "Remove the reminder for 5 minutes",
            "Remove the reminder in 5 minutes",
            "Delete the 5 minute reminder",
            "Remove the 5 minute timer",
            "Delete the 10 minute timer",
            "Remove the timer for 5 minutes",
            "Delete the timer for 30 seconds",
            "Remove the 10 minute alarm",
            "Delete the 7 am alarm",
            "Delete the alarm for 6 am",
            "Remove the alarm at 7:30",
        ],
    )
    fun `removal phrasings mentioning reminders timers or alarms do not route to a create intent`(input: String) {
        val intentName = routedIntentName(router.route(input))

        assertFalse(
            intentName in setOf("set_timer", "set_alarm", "add_reminder"),
            "\"$input\" routed to $intentName",
        )
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" routes to remove_from_list")
    @ValueSource(
        strings = [
            "Remove walk the dog from my alarms list",
            "Delete milk from my timer list",
            "Remove eggs from my reminders list",
            "Remove eggs from my 10 minute timer list",
        ],
    )
    fun `remove from my any list name routes to remove_from_list`(input: String) {
        val result = router.route(input)

        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
        assertEquals("remove_from_list", match.intent.intentName)
    }
}
