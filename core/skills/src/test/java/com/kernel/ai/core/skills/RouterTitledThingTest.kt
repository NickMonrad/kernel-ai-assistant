package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.IntentClassifier
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/** #2914: the words around a note name it. They never run. */
class RouterTitledThingTest {

    private val router = QuickIntentRouter()

    private fun guessing(intent: String, confidence: Float) = QuickIntentRouter(
        classifier = object : IntentClassifier {
            override fun classify(input: String) = IntentClassifier.Classification(intent, confidence)
        },
    )

    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = [
            "delete the note cancel the alarm",
            "delete my work note cancel the alarm",
            "delete the alarm note",
            "chuck out the note cancel the alarm",
            "I want to delete the note cancel the alarm",
            "delete my note \"cancel the alarm\"",
            "Can you delete the note called cancel the alarm",
            "I need to delete the note cancel the alarm",
            "remove the note stop the timer",
            "get rid of the note turn off the torch",
            "delete the memo play some music",
            "read me the note cancel the alarm",
        ],
    )
    fun `a command in the name of a thing never runs`(phrase: String) {
        val route = router.route(phrase) as? RouteResult.FallThrough
        assertEquals(FallThroughFrame.Statement, route?.frame, phrase)
        assertEquals(null, route?.bestGuess, phrase)
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(floats = [0.6f, 0.95f])
    fun `a classifier guess at another command does not run either`(confidence: Float) {
        val route = guessing("make_call", confidence).route("delete the note call mum") as RouteResult.FallThrough
        assertEquals(FallThroughFrame.Statement, route.frame)
        assertEquals(null, route.bestGuess)
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
        delimiter = '|',
        value = [
            "delete the alarm | cancel_alarm",
            "delete the reminder to cancel the alarm | remove_from_list",
            "remove the note from my shopping list | remove_from_list",
            "show me the list of timers | list_timers",
            "read the list | get_list_items",
            "show me a list of pharmacies near me | find_nearby",
            "delete the note, cancel the alarm | cancel_alarm",
            "read my note and turn on the lights | smart_home_on",
            "delete the alarm make a note to buy milk | cancel_alarm",
        ],
    )
    fun `a request about the thing itself keeps its route`(phrase: String, intent: String) {
        assertEquals(intent, (router.route(phrase) as RouteResult.RegexMatch).intent.intentName)
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["delete the note call 111", "delete the note, call an ambulance"])
    fun `a call for help still runs`(phrase: String) {
        val route = router.route(phrase)
        assertTrue(route is RouteResult.Clauses && route.emergencyCall != null, "$phrase -> $route")
    }
}
