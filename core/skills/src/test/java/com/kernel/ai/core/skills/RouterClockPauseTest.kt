package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/** #3177: a pause mark between a clock's name and its length or time routes as the phrase does without the mark. */
class RouterClockPauseTest {

    private val router = QuickIntentRouter()

    @ParameterizedTest(name = "{0}")
    @CsvSource(
        delimiter = '|',
        value = [
            "Egg timer, 6 minutes | 360",
            "egg timer - 6 minutes | 360",
            "egg timer: 6 minutes | 360",
            "Egg timer... 6 minutes. | 360",
            "pasta timer \u2014 11 mins | 660",
            "Timer, 10 minutes | 600",
            "Timer. 10 minutes. | 600",
            "timer, 90 seconds please | 90",
            "hangi timer, 3 hours | 10800",
            "my rice timer, 12 minutes thanks | 720",
            "set an egg timer, 6 minutes | 360",
            "start a timer, 20 minutes, thanks | 1200",
            "Hey Jandal, hard boiled egg timer, 9 minutes | 540",
            "countdown \u2013 5 minutes | 300",
            "roast timer, 1 hour 30 minutes | 5400",
            "roast timer, 1 hour and 15 minutes | 4500",
            "6 minutes, egg timer | 360",
        ],
    )
    fun `a timer and its length`(phrase: String, seconds: String) {
        val intent = (router.route(phrase) as RouteResult.RegexMatch).intent
        assertEquals("set_timer", intent.intentName)
        assertEquals(seconds, intent.params["duration_seconds"])
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = ["Alarm, 7am | 7:00", "Alarm - 6:30 am | 6:30", "alarm: 9pm | 21:00", "7am, alarm | 7:00"])
    fun `an alarm and its time`(phrase: String, time: String) {
        val intent = (router.route(phrase) as RouteResult.RegexMatch).intent
        assertEquals("set_alarm", intent.intentName)
        assertEquals(time, intent.params["time"])
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = [
            "I bought an egg timer, 6 minutes later it broke",
            "My egg timer, 6 minutes in, stopped working",
            "We missed the alarm, 7am",
            "The alarm, 7am every day, drives me mad",
            "alarm, 7am on Friday",
            "timer, 5 minutes after the pasta goes in",
            "timer, 5 minutes, 30 seconds",
            "eggs, 6 minutes",
        ],
    )
    fun `a sentence that only holds the words is left to the model`(phrase: String) {
        assertTrue(router.route(phrase) is RouteResult.FallThrough, "$phrase -> ${router.route(phrase)}")
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = ["timer 1 hour 30 minutes | 5400", "timer 5 minutes 30 seconds | 330", "timer 5 minutes | 300"])
    fun `a short timer keeps the second part of its length`(phrase: String, seconds: String) {
        assertEquals(seconds, (router.route(phrase) as RouteResult.RegexMatch).intent.params["duration_seconds"])
    }
}
