package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * #3157 — "cancel all my alarms" cancelled only the next alarm, and "cancel all my timers" fell through. A plain
 * all, every or both (PlainAllCancel) now cancels every alarm or timer. Anything that limits it, asks a question, or
 * takes it back falls through to the model: it never cancels all and never cancels the next alarm.
 */
class QuickIntentRouterCancelAllTest {

    private val router = QuickIntentRouter()

    private fun regexMatch(input: String): QuickIntentRouter.MatchedIntent {
        val result = router.route(input)
        assertTrue(result is QuickIntentRouter.RouteResult.RegexMatch, "\"$input\" should be a regex match, was $result")
        return (result as QuickIntentRouter.RouteResult.RegexMatch).intent
    }

    private fun assertFallsThrough(input: String) {
        val result = router.route(input)
        assertTrue(result is QuickIntentRouter.RouteResult.FallThrough, "\"$input\" should fall through, was $result")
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
            "turn all my alarms off",
            "switch all my alarms off",
            "dismiss every alarm",
            "please cancel all my alarms",
            "cancel all my alarms please",
            "cancel all my alarms now",
            "cancel all my alarms thanks",
            "cancel all my alarms, I don't need them",
            "cancel all of my alarms",
            "cancel every single alarm",
            "can I cancel all my alarms",
            "i'm on holiday so cancel all my alarms",
            "i have the day off cancel all my alarms",
            "i didn't sleep well so turn off all my alarms",
            "my flight was cancelled so cancel all my alarms",
            "Delete all my alarms. Yes.",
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
            "end all my timers",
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
    fun `cancel both my alarms asks for exactly two alarms`() {
        val intent = regexMatch("cancel both my alarms")
        assertEquals("cancel_alarm", intent.intentName)
        assertEquals("2", intent.params["count"])
        assertNull(intent.params["all"])
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" falls through: a limit, a day, a label or a second noun")
    @ValueSource(
        strings = [
            "cancel all my alarms except the gym alarm",
            "cancel all but my work alarm",
            "leave my gym alarm but cancel all my other alarms",
            "cancel all my alarms on Monday",
            "cancel all my alarms before 8",
            "cancel all my alarms this week",
            "cancel all my work alarms",
            "cancel both my work alarms",
            "cancel every weekday alarm",
            "turn off all my repeating alarms",
            "cancel all 3 alarms",
            "cancel all my alarms called work",
            "turn off all notifications except alarms",
            "turn off all sounds except my alarm",
            "cancel all my timers and my alarm",
            "cancel both my timer and my alarm",
            "cancel all my timers except the pasta one",
            "cancel all my timers but the pasta one",
            "cancel all my timers called pasta",
            "cancel all my alarms and timers please",
            "clear all my notifications and alarm",
            "stop all the alarms ringing",
        ],
    )
    fun `a limited all falls through and never cancels all or the next alarm`(input: String) {
        assertFallsThrough(input)
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" falls through: a question, a negation or a claim")
    @ValueSource(
        strings = [
            "did you cancel all my alarms",
            "did you turn off all my timers",
            "did you say you'd cancel all my alarms",
            "were you able to cancel all my alarms",
            "how do I cancel all my alarms?",
            "how to cancel all my alarms",
            "is there a way to cancel all my alarms",
            "tell me how to cancel all my alarms",
            "don't cancel all my alarms",
            "i didn't say cancel all my alarms",
            "i asked you to cancel all my alarms",
            "i told you to cancel all my alarms",
            "i didn't ask you to cancel all my timers",
            "does that cancel all my timers",
            "will that cancel all my alarms",
            "you were supposed to cancel all my alarms",
        ],
    )
    fun `a question, a negation or a claim never cancels all`(input: String) {
        assertFallsThrough(input)
    }

    @Test
    fun `a correction after the all falls through`() {
        assertFallsThrough("cancel all my alarms. Actually just the next one")
    }
}
