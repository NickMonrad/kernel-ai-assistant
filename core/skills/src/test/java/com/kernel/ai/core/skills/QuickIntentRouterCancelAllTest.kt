package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * #3157 — "cancel all my alarms" cancelled only the next alarm, and "cancel all my timers" fell through.
 * "all", "every" and "both" with "my / the / of my / of the" after them now carry all=true for alarms and timers.
 * Bare and singular forms keep their old single-item cancel.
 */
class QuickIntentRouterCancelAllTest {

    private val router = QuickIntentRouter()

    private fun regexMatch(input: String): QuickIntentRouter.MatchedIntent {
        val result = router.route(input)
        assertTrue(result is QuickIntentRouter.RouteResult.RegexMatch, "\"$input\" should be a regex match, was $result")
        return (result as QuickIntentRouter.RouteResult.RegexMatch).intent
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" cancels all alarms")
    @ValueSource(
        strings = [
            "cancel all my alarms",
            "cancel all alarms",
            "cancel all the alarms",
            "cancel every alarm",
            "delete all my alarms",
            "remove all my alarms",
            "clear all my alarms",
            "stop all my alarms",
            "turn off all my alarms",
            "dismiss every alarm",
            "please cancel all my alarms",
        ],
    )
    fun `all, every and all of the alarms cancel every alarm`(input: String) {
        val intent = regexMatch(input)
        assertEquals("cancel_alarm", intent.intentName, "intent for \"$input\"")
        assertEquals("true", intent.params["all"], "all for \"$input\"")
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" cancels all timers")
    @ValueSource(
        strings = [
            "cancel all my timers",
            "cancel every timer",
            "cancel all the timers",
            "cancel all of my timers",
            "turn off all my timers",
            "switch all my timers off",
            "stop all my timers",
            "delete all my timers",
            "clear every timer",
        ],
    )
    fun `all, every and all of the timers cancel every timer`(input: String) {
        val intent = regexMatch(input)
        assertEquals("cancel_timer", intent.intentName, "intent for \"$input\"")
        assertEquals("true", intent.params["all"], "all for \"$input\"")
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" keeps the single-item cancel")
    @ValueSource(strings = ["cancel my alarm", "cancel the alarm", "cancel my timer", "cancel the timer", "turn off my alarm"])
    fun `singular cancels still cancel one item`(input: String) {
        val intent = regexMatch(input)
        assertNull(intent.params["all"], "all must not be set for \"$input\"")
        assertNull(intent.params["count"], "count must not be set for \"$input\"")
    }

    @Test
    fun `cancel both timers keeps the two-timer count`() {
        val intent = regexMatch("cancel both timers")
        assertEquals("cancel_timer", intent.intentName)
        assertEquals("2", intent.params["count"])
    }

    @Test
    fun `cancel both alarms cancels all alarms`() {
        val intent = regexMatch("cancel both my alarms")
        assertEquals("cancel_alarm", intent.intentName)
        assertEquals("true", intent.params["all"])
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" never cancels all")
    @ValueSource(
        strings = [
            "don't cancel all my alarms",
            "how do I cancel all my alarms?",
            "did you cancel all my alarms",
            "cancel my 7am alarm",
        ],
    )
    fun `a question, a negation or a timed cancel never cancels every alarm`(input: String) {
        val result = router.route(input)
        val all = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.params?.get("all")
        assertNull(all, "all must not be set for \"$input\" (result $result)")
    }
}
