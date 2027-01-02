package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime

/** #3393: what an alarm is called when it is set and cancelled. #3378: a reason with an "if" in it. The clock is Friday 1 January 2027, 09:00. */
class AlarmNameRouterTest {

    private val now = LocalDateTime.of(2027, 1, 1, 9, 0)
    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { now })

    private fun show(result: RouteResult): String = when (result) {
        is RouteResult.RegexMatch -> "${result.intent.intentName} " + listOfNotNull(
            result.intent.params["label"], result.intent.params["time"] ?: result.intent.params["duration_seconds"], result.intent.params["day"],
        ).joinToString(", ")
        is RouteResult.NeedsSlot -> "ask ${result.missingSlot.name} ${result.intent.intentName} " +
            listOfNotNull(result.intent.params["label"], result.intent.params["bare_time"], result.intent.params["day"]).joinToString(", ")
        is RouteResult.Clauses -> result.clauses.joinToString(" + ") { show(it.result) }
        else -> "model"
    }.trim()

    private fun outcome(phrase: String) = show(router.route(phrase))

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "Set an alarm called Gym for 7am|set_alarm Gym, 7:00",
            "Set a Gym alarm for 7am|set_alarm Gym, 7:00",
            "set an alarm for 7am called Gym|set_alarm Gym, 7:00",
            "set an alarm named school run for 8:15 am|set_alarm school run, 8:15",
            "set an alarm labelled pills at 9pm|set_alarm pills, 21:00",
            "Hey Jandal, can you set an alarm called gym for 7am please|set_alarm gym, 7:00",
            "set an alarm called take the bins out at 8pm|set_alarm take the bins out, 20:00",
            "set an alarm called Mum's birthday for 9am tomorrow|set_alarm Mum's birthday, 9:00, tomorrow",
            "set an alarm for 7am called day one|set_alarm day one, 7:00",
            "set an alarm called gym for 7|ask time_of_day set_alarm gym, 07:00",
            "set an alarm called gym|ask time set_alarm gym",
            "set an alarm for gym at 7am|set_alarm gym, 7:00",
            "set an alarm for the gym at 7|ask time_of_day set_alarm gym, 07:00",
            "set an alarm for work|ask time set_alarm work",
            "set a gym alarm|ask time set_alarm gym",
            "set gym alarm for 7am|set_alarm gym, 7:00",
            "gym alarm for 7am|set_alarm gym, 7:00",
            "set the school alarm for 8am on monday|set_alarm school, 8:00, monday",
            "set Mia's alarm for 6:30am|set_alarm Mia's, 6:30",
            "set another gym alarm for 7am|set_alarm gym, 7:00",
            "set an early work alarm for 5am|set_alarm early work, 5:00",
            "set a fresh bread alarm for 7am|set_alarm fresh bread, 7:00",
            "set a main course alarm for 6pm|set_alarm main course, 18:00",
            "set a new gym alarm for 7am|set_alarm gym, 7:00",
            "set an alarm called mum and dad for 7am|set_alarm mum and dad, 7:00",
            "set an alarm called work for 7am and set an alarm called gym for 6pm|set_alarm work, 7:00 + set_alarm gym, 18:00",
            // Both are set (#3379).
            "set an alarm called work for 7am and an alarm called gym for 6pm|set_alarm work, 7:00 + set_alarm gym, 18:00",
            "set a 7am alarm called gym and an 8am alarm called work|set_alarm gym, 7:00 + set_alarm work, 8:00",
            "set an alarm called work for 7am and one called gym for 6pm|set_alarm work, 7:00 + set_alarm gym, 18:00",
            "set a work alarm for 7am and a gym alarm for 6pm|set_alarm work, 7:00 + set_alarm gym, 18:00",
            "set a gym alarm for 7am and 8am|set_alarm gym, 7:00 + set_alarm gym, 8:00",
            "set a wake up alarm for 7am|set_alarm wake up, 7:00",
            "set a night shift alarm for 6pm|set_alarm night shift, 18:00",
            "set a gym alarm for 7am and turn on the torch|set_alarm gym, 7:00 + toggle_flashlight_on",
            "set a 6am alarm named gym for tomorrow|set_alarm gym, 6:00, tomorrow",
            "set an alarm for 7am called gym on weekdays|set_alarm gym, 7:00",
            "set an alarm for 7am called gym on mondays|set_alarm gym, 7:00, monday",
            "set an alarm called gym on weekdays at 7am|model",
        ],
    )
    fun `an alarm is set with its name`(phrase: String, expected: String) = assertEquals(expected, outcome(phrase))

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "set another alarm for 7am|set_alarm 7:00",
            "set a new alarm for 7am|set_alarm 7:00",
            "set an early alarm for 5am|set_alarm 5:00",
            "set a quick alarm for 7am|set_alarm 7:00",
            "set a morning alarm for 7am|set_alarm 7:00",
            "set an early morning alarm for 5|ask time_of_day set_alarm 05:00",
            "set an alarm for early tomorrow at 6am|set_alarm 6:00, tomorrow",
            "set a tomorrow morning alarm for 6am|set_alarm 6:00",
            "set a weekday alarm for 7am|set_alarm 7:00",
            "set a one time alarm for 7am|set_alarm 7:00",
            "set an every day alarm for 7am|set_alarm 7:00",
            "set my main alarm for 7am|set_alarm 7:00",
            "set a custom alarm for 7am|set_alarm 7:00",
            "set my alarm for 7am|set_alarm 7:00",
            "set the house alarm for 10pm|set_alarm 22:00",
            "set an alarm for me|ask time set_alarm",
            "set an alarm for later|ask time set_alarm",
            "set an alarm for the morning|ask time set_alarm",
            "set the house alarm|model",
            "set a 20 minute alarm|model",
            "set an alarm called gym for 20 minutes|model",
            "don't set a gym alarm for 7am|model",
            "did I set a gym alarm for 7am|list_alarms gym",
            "I set a gym alarm for 7am|model",
        ],
    )
    fun `ordinary words are no name`(phrase: String, expected: String) = assertEquals(expected, outcome(phrase))

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "cancel my gym alarm|cancel_alarm gym",
            "can you delete the school run alarm please|cancel_alarm school run",
            "cancel the alarm called Gym|cancel_alarm Gym",
            "cancel my alarm for work|cancel_alarm work",
            "turn my gym alarm off|cancel_alarm gym",
            "cancel my night shift alarm|cancel_alarm night shift",
            "cancel Sam's alarm|cancel_alarm Sam's",
            "cancel my 7am gym alarm|cancel_alarm gym, 07:00",
            "cancel my noon alarm|cancel_alarm 12:00",
            "delete my midday alarm please|cancel_alarm 12:00",
            "turn off the midnight alarm|cancel_alarm 00:00",
            "cancel the alarm for noon|cancel_alarm 12:00",
            "cancel my alarm at midnight|cancel_alarm 00:00",
            // As before.
            "cancel my alarm|cancel_alarm",
            "cancel my next alarm|cancel_alarm",
            "stop that bloody alarm|cancel_alarm",
            "cancel my early alarm|cancel_alarm",
            "turn off the smoke alarm|cancel_alarm",
            "cancel my 12pm alarm|cancel_alarm 12:00",
            "cancel my morning alarm|model",
            "cancel my alarm for tomorrow|model",
            "I need to cancel my gym alarm|model",
            "don't cancel my gym alarm|model",
            "cancel my upcoming alarm|cancel_alarm", "cancel my only alarm|cancel_alarm", "cancel the scheduled alarm|cancel_alarm", "cancel the pending alarm|cancel_alarm",
            "cancel my latest alarm|cancel_alarm", "cancel my most recent alarm|cancel_alarm", "cancel my previous alarm|cancel_alarm", "cancel my main alarm|cancel_alarm",
            "cancel the entire alarm|cancel_alarm", "cancel the whole alarm|cancel_alarm", "cancel the remaining alarm|cancel_alarm", "cancel the wrong alarm|cancel_alarm",
            "turn off that beeping alarm|cancel_alarm", "stop the noisy alarm|cancel_alarm", "cancel that silly alarm|cancel_alarm", "cancel my dumb alarm|cancel_alarm",
            "cancel the app alarm|cancel_alarm", "cancel the actual alarm|cancel_alarm", "cancel the manual alarm|cancel_alarm", "cancel my one time alarm|model",
            "turn off the vibrating alarm|cancel_alarm",
            // Not the next alarm, whichever that is.
            "cancel my daily work alarm|cancel_alarm daily work", "cancel my weekday work alarm|cancel_alarm weekday work", "cancel my usual work alarm|cancel_alarm usual work",
            "cancel my old work alarm|cancel_alarm old work", "cancel my main work alarm|cancel_alarm main work", "cancel my upcoming work alarm|cancel_alarm upcoming work",
            "cancel my next work alarm|cancel_alarm next work", "cancel my other work alarm|cancel_alarm work", "cancel my monday work alarm|model",
            "cancel my daily alarm|cancel_alarm", "I'm sick cancel my usual work alarm|cancel_alarm usual work",
            "I'm sick cancel my work alarm|cancel_alarm work",
            "I'm sick, cancel my work alarm|cancel_alarm work",
            "cancel my gym alarm because I'm sick|cancel_alarm gym",
            "I'm sick cancel my alarm|cancel_alarm",
            "cancel my gym alarm and my work alarm|model",
            "cancel the gym and work alarms|model",
        ],
    )
    fun `an alarm is cancelled by its name`(phrase: String, expected: String) = assertEquals(expected, outcome(phrase))

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "move my noon alarm to 1pm|change_alarm 13:00",
            "move my 7am alarm to midday|change_alarm 12:00",
            "move my gym alarm to midnight|change_alarm gym, 0:00",
            "move my night shift alarm to 5pm|change_alarm night shift, 17:00",
        ],
    )
    fun `an alarm moves by its name`(phrase: String, expected: String) = assertEquals(expected, outcome(phrase))

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "set an alarm for 6 am my boss will be annoyed if I'm late|set_alarm 6:00",
            "Set an alarm for 6 am. My boss will be annoyed if I'm late|set_alarm 6:00",
            "set a gym alarm for 6 am my mate will be annoyed if I'm late|set_alarm gym, 6:00",
            "set an alarm for 6 am tomorrow because I get in trouble if I'm late|set_alarm 6:00, tomorrow",
            "wake me up at 6 I'll be in trouble if I'm late|set_alarm 6:00",
            "set an alarm for 6am I won't wake up if it's quiet|set_alarm 6:00",
            "set an alarm for 7 I don't know what I'll do if I miss this exam|ask time_of_day set_alarm 07:00",
            "set a timer for 10 minutes the cake will burn if I forget|set_timer 600",
            "remind me to take my pills at 8 I get sick if I forget|add_reminder 08:00, tomorrow",
        ],
    )
    fun `a reason with an if in it is no condition`(phrase: String, expected: String) = assertEquals(expected, outcome(phrase))

    @ParameterizedTest
    @ValueSource(
        strings = [
            "set an alarm for 6 if it rains", "set an alarm for 6 am tomorrow if I have work", "set an alarm if I have work tomorrow", "wake me at 6 if it's sunny",
            "set a gym alarm for 7am if it rains", "set a timer for 10 minutes if the oven is on", "set an alarm for 6am I want to know if it will rain",
            "if it rains tomorrow set an alarm for 6",
            "set an alarm for 6am, I only need it if I'm working", "set an alarm for 6am, I want it only if it rains", "set an alarm for 6am, it should only ring if it's raining",
            "set an alarm for 6am, I don't want it if it rains", "set a timer for 10 minutes, I only need it if the oven is on", "set an alarm for 6am, it should go off if it rains",
            "set an alarm for 6am, I won't need it if I'm sick", "set an alarm for 6am, I want to be woken if it snows",
            "set an alarm for 6am, it has to wake me if it rains", "set an alarm for 6am, I won't need waking if it rains",
        ],
    )
    fun `a condition on the request is not run`(phrase: String) = assertEquals("model", outcome(phrase))

    @Test
    fun `days after the name are a repeat, as without a name`() {
        for (phrase in listOf("set an alarm for 7am called gym on weekdays", "set an alarm for 7am called gym every weekday", "set a gym alarm for 7am on weekdays", "set a daily work alarm for 7am"))
            assertTrue(RepeatWords.PARAM in (router.route(phrase) as RouteResult.RegexMatch).intent.params, phrase)
    }
}
