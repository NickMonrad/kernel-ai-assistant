package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.slot.normalizeSlotReply
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime

/** #3347, #3368: how people ask for a timer, and two requests joined by a comma. The clock is Friday 1 January 2027, 09:00. */
class TimerWordingRouterTest {

    private val router = QuickIntentRouter(clock = { LocalDateTime.of(2027, 1, 1, 9, 0) })

    private fun show(result: RouteResult): String = when (result) {
        is RouteResult.RegexMatch -> result.intent.intentName + result.intent.params["duration_seconds"]?.let { " $it" }.orEmpty()
        is RouteResult.NeedsSlot -> "ask ${result.missingSlot.name}"
        is RouteResult.Clauses -> result.clauses.joinToString(" + ") { show(it.result) }
        else -> "model"
    }

    private fun outcome(phrase: String) = show(router.route(phrase))

    @ParameterizedTest
    @CsvSource(
        "set us a 17 min timer,1020",
        "Setus 17 mine timer,1020",
        "set us 17 mine timer,1020",
        "Set us 17 mine timer please,1020",
        "set us a seventeen mine timer,1020",
        "17 minute timer please,1020",
        "17 min it timer,1020",
        "give us a 5 minute timer,300",
        "give us a five minute timer,300",
        "chuck on a 10 minute timer,600",
        "chuck on a ten minute timer,600",
        "I need a ten minute timer,600",
        "can I get a ten minute timer,600",
        "timer 20 mins,1200",
        "set a 17 mine egg timer,1020",
        "set a 1 hour 30 minute timer,5400",
        "set a 1.5 hour timer,5400",
        "set a timer for 1h30m,5400",
    )
    fun `a timer runs with the length that was said`(phrase: String, seconds: String) = assertEquals("set_timer $seconds", outcome(phrase))

    @ParameterizedTest
    @CsvSource(
        "set a timer for an hour thirty,5400",
        "a timer for an hour thirty,5400",
        "set a timer for an hour twenty,4800",
        "set a timer for an hour 20,4800",
        "set a timer for an hour and twenty,4800",
        "set a timer for two hours fifteen,8100",
        "set a timer for a minute thirty,90",
        "set a timer for an hour and a half,5400",
    )
    fun `a number after an hour is minutes`(phrase: String, seconds: String) = assertEquals("set_timer $seconds", outcome(phrase))

    @ParameterizedTest
    @ValueSource(
        strings = [
            "set a timer for one thirty", "set a timer for 1:30", "set a timer for 1 30", "set a timer for one twenty", "set a 17 timer",
            "set a 17 line timer", "set us a timer", "chuck on a timer", "set a timer for 5 minutes and 10",
        ],
    )
    fun `an unclear length is asked`(phrase: String) = assertEquals("ask duration_seconds", outcome(phrase))

    @ParameterizedTest
    @CsvSource(
        "how long is left on my 17 minute timer,get_timer_remaining 1020",
        "is my 20 minute timer finished,get_timer_remaining 1200",
        "how long is left,model",
        "set a timer for 3 eggs,model",
        "that timer is mine,model",
        "mine 17 blocks,model",
        "don't set a ten minute timer,model",
        "don't give us a ten minute timer,model",
        "I set a ten minute timer yesterday,model",
        "my ten minute timer didn't go off,model",
        "is a ten minute timer enough for rice,model",
        "buy a ten minute timer,model",
        "add a ten minute timer to my shopping list,add_to_list",
        "remind me to set a ten minute timer,ask time",
        "cancel the ten minute timer,cancel_timer_named",
        "set a timer for 5pm,model",
    )
    fun `other talk of a timer stays as it was`(phrase: String, expected: String) = assertEquals(expected, outcome(phrase))

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "set us a 17 min timer, turn on the torch|set_timer 1020 + toggle_flashlight_on",
            "turn on the torch, set us 17 mine timer|toggle_flashlight_on + set_timer 1020",
            "set a timer for 5 minutes, turn on the torch|set_timer 300 + toggle_flashlight_on",
            "turn on the torch, chuck on a ten minute timer|toggle_flashlight_on + set_timer 600",
            "stop the music, set a timer for 5 minutes|stop_media + set_timer 300",
            "give us a 5 minute timer and turn on the torch|set_timer 300 + toggle_flashlight_on",
        ],
    )
    fun `two requests are both done`(phrase: String, expected: String) = assertEquals(expected, outcome(phrase))

    @Test
    fun `a call after a comma is named and not started`() {
        val result = router.route("set a timer for 5 minutes, call Ana") as RouteResult.Clauses
        assertEquals("set_timer 300", show(result))
        assertEquals(listOf("I haven't done the rest yet: call Ana. Ask me again."), result.skipped)
    }

    /** The app can't change a running timer, so the model gets the request, as it gets "change my timer". Never the old length. */
    @ParameterizedTest
    @CsvSource(
        "set my ten minute timer to fifteen minutes,900",
        "set the ten minute timer to 15 minutes,900",
        "set the twenty minute timer to thirty minutes,1800",
        "set my ten minute timer to 15,900",
        "set my 10 minute timer to 15 minutes,900",
        "set my 10 minute timer to 15 minutes please,900",
        "set my 10 minute egg timer to an hour thirty,5400",
        "change my ten minute timer to fifteen minutes,900",
        "make my ten minute timer fifteen minutes,900",
        "make my 10 minute timer 15 minutes,900",
        "make my 10 minute timer 15 minutes instead,900",
    )
    fun `a new length for a timer never sets the old one`(phrase: String, seconds: Long) {
        assertEquals("model", outcome(phrase))
        assertEquals(seconds, ClockRequest.timerLengthInMessage(phrase), "the model's call")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "extend my 10 minute timer by 5 minutes", "extend my ten minute timer by five minutes", "extend my 10 minute timer by 5",
            "shorten the 10 minute timer by 2 minutes", "add 5 minutes to my 10 minute timer",
        ],
    )
    fun `more time on a timer starts no new one`(phrase: String) {
        assertEquals("model", outcome(phrase))
        assertEquals(null, ClockRequest.timerLengthInMessage(phrase))
    }

    @Test
    fun `one weather question with a comma gives one answer`() {
        assertEquals("get_weather", outcome("what's the weather like, is it going to rain"))
        assertEquals("get_weather", outcome("what's the weather tomorrow, is it going to rain"))
        assertEquals("set_timer 300 + get_weather", outcome("what's the weather like, is it going to rain, set a timer for 5 minutes"))
    }

    @Test
    fun `a new length in a joined request never sets the old one`() =
        listOf("turn on the torch and set my ten minute timer to fifteen minutes", "turn on the torch, set my 10 minute timer to 15 minutes")
            .forEach { assertEquals(false, "600" in outcome(it), it) }

    @ParameterizedTest
    @ValueSource(strings = ["set a ten minute timer to take the bread out", "set a 10 minute timer to call mum", "set a ten minute timer to feed 2 cats"])
    fun `what a timer is for is no new length`(phrase: String) = assertEquals("set_timer 600", outcome(phrase))

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "set a timer, turn on the torch|toggle_flashlight_on + ask duration_seconds",
            "turn on the torch, set a timer|toggle_flashlight_on + ask duration_seconds",
            "set an alarm for 7, turn off the torch|toggle_flashlight_off + ask time_of_day",
            "set a timer for 5 minutes, what's the weather|set_timer 300 + get_weather",
            "set a timer for 5 minutes, is it going to rain|set_timer 300 + get_weather",
            "remove oat biscuits from my grocery list, turn on the torch|remove_from_list + toggle_flashlight_on",
            "what's the weather, set a timer for 5 minutes|set_timer 300 + get_weather",
        ],
    )
    fun `the complete requests run and the question comes last`(phrase: String, expected: String) {
        val result = router.route(phrase) as RouteResult.Clauses
        assertEquals(expected, show(result))
        assertEquals(emptyList<String>(), result.skipped)
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "set a timer for 5 minutes, text sam dinner is ready|text sam dinner is ready",
        ],
    )
    fun `a message or a question that does not run is named`(phrase: String, named: String) {
        val result = router.route(phrase) as RouteResult.Clauses
        assertEquals("set_timer 300", show(result))
        assertEquals(listOf("I haven't done the rest yet: $named. Ask me again."), result.skipped)
    }

    /** #3384: the model answers it, so it is no longer only named. */
    @Test
    fun `a question after a comma is answered`() {
        val result = router.route("set a timer for 5 minutes, how long do I boil eggs?") as RouteResult.Clauses
        assertEquals("set_timer 300 + model", show(result))
        assertEquals(emptyList<String>(), result.skipped)
    }

    @Test
    fun `a fourth request is named`() {
        val result = router.route("set a timer for 5 minutes, turn on the torch, stop the music, open the camera") as RouteResult.Clauses
        assertEquals("set_timer 300 + toggle_flashlight_on + stop_media", show(result))
        assertEquals(listOf("I haven't done the rest yet: open the camera. Ask me again."), result.skipped)
    }

    /** A turn with a frame gets no tools, so the model could not set the timer that it set before. */
    @ParameterizedTest
    @ValueSource(strings = ["Setus 17 mine timer. What's the capital of France?", "give us a five minute timer. Also milk goes on the shopping list"])
    fun `a timer beside a question stays with the model and keeps its tools`(phrase: String) =
        assertEquals(null, (router.route(phrase) as RouteResult.FallThrough).frame)

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "add milk, bread, eggs to my shopping list|add_to_list",
            "play Hello, Goodbye|play_media",
            "text Ana I'm late, turn on the oven|send_sms",
            "remember my bike is red, turn on the torch|save_memory",
            "set a timer for 5 minutes, start now|set_timer 300",
            "set a timer for 5 minutes, actually 10|set_timer 600",
            "set a timer, 10 minutes|set_timer 600",
            "set an alarm for 7am, call it gym|set_alarm",
            "cancel all my alarms, set an alarm for 8am|model",
            "don't forget, cancel the alarm|save_memory",
            "when I get home, turn on the lights|model",
        ],
    )
    fun `a comma inside one request does not split it`(phrase: String, expected: String) = assertEquals(expected, outcome(phrase))

    @ParameterizedTest
    @CsvSource("an hour thirty,5400", "an hour twenty,4800", "17 mins,1020", "twenty,1200", "20,1200", "300,300", "30 seconds,30", "1.5 hours,5400")
    fun `an answer to How long is read the same way`(answer: String, seconds: String) =
        assertEquals(seconds, normalizeSlotReply(answer, "duration_seconds"))

    @Test
    fun `an unclear answer is not a length`() =
        listOf("one thirty", "20 mine", "5 minutes and 10", "five minutes and ten").forEach { assertNotEquals(true, normalizeSlotReply(it, "duration_seconds").all(Char::isDigit), it) }
}
