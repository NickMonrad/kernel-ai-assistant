package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDateTime

/** #3403: an alarm is set at the time that was given: "for noon", "a 6am alarm for tomorrow". The same at every hour of the day. */
class AlarmAtItsTimeRouterTest {

    private val clocks = listOf(LocalDateTime.of(2027, 1, 1, 9, 0), LocalDateTime.of(2027, 1, 1, 4, 7), LocalDateTime.of(2027, 1, 1, 23, 59))

    private fun show(result: RouteResult): String = when (result) {
        is RouteResult.RegexMatch -> "${result.intent.intentName} " + result.intent.params.filterKeys { it in SHOWN }.toSortedMap().values.joinToString(", ")
        is RouteResult.NeedsSlot -> "ask ${result.missingSlot.name} ${result.intent.intentName}"
        else -> "model"
    }.trim()

    private fun check(phrase: String, expected: String) = clocks.forEach { now ->
        val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { now })
        assertEquals(expected.trim(), show(router.route(phrase)), "$phrase at $now")
    }

    /** Day, label, repeat and time, in that order. */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "Set an alarm for noon|set_alarm 12:00",
            "set an alarm for midday|set_alarm 12:00",
            "set an alarm for midnight|set_alarm 0:00",
            "set an alarm for midnight tonight|set_alarm 0:00",
            "set an alarm at noon please|set_alarm 12:00",
            "can you set my alarm for noon|set_alarm 12:00",
            "set an alarm for 12 noon|set_alarm 12:00",
            "set an alarm for 12 midnight|set_alarm 0:00",
            "set an alarm for noon tomorrow|set_alarm tomorrow, 12:00",
            "set an alarm for friday at noon|set_alarm friday, 12:00",
            "set an alarm for noon called lunch|set_alarm lunch, 12:00",
            "set a noon alarm|set_alarm 12:00",
            "wake me at noon|set_alarm 12:00",
            "Set a 6am alarm for tomorrow|set_alarm tomorrow, 6:00",
            "set a 6am alarm tomorrow|set_alarm tomorrow, 6:00",
            "set a 6am alarm|set_alarm 6:00",
            "set a 6:30 am alarm for friday|set_alarm friday, 6:30",
            "set a six am alarm for tomorrow|set_alarm tomorrow, 6:00",
            "set a 7pm alarm for tonight|set_alarm 19:00",
            "I need a 6am alarm for saturday morning|set_alarm saturday, 6:00",
            "a 6am alarm called Gym for tomorrow|set_alarm tomorrow, Gym, 6:00",
            "set a 6am alarm for tomorrow called Gym|set_alarm tomorrow, Gym, 6:00",
            "Set a 6am alarm for tomorrow to go to the gym|set_alarm tomorrow, go to the gym, 6:00",
            "set a 5pm alarm for tomorrow's meeting|set_alarm tomorrow, meeting, 17:00",
            "set a 5pm alarm for tomorrow’s meeting|set_alarm tomorrow, meeting, 17:00",
            "set a noon alarm for tomorrow's lunch|set_alarm tomorrow, lunch, 12:00",
            "set a 6am alarm for friday to catch the bus|set_alarm friday, catch the bus, 6:00",
            "set a 6am alarm for this friday's game|set_alarm friday, game, 6:00",
            "set a 6am alarm for tomorrow morning to take the bins out|set_alarm tomorrow, take the bins out, 6:00",
            "set a 9pm alarm for tonight to take my pills|set_alarm take my pills, 21:00",
            "set a 6am alarm for work|set_alarm work, 6:00",
            "set a 6am alarm every day|set_alarm every day, 6:00",
        ],
    )
    fun `the alarm is set at the time that was given`(phrase: String, expected: String) = check(phrase, expected)

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "set an alarm for 12|ask time_of_day set_alarm",
            "set a 12 alarm for tomorrow|ask time_of_day set_alarm",
            "set a 6 alarm for tomorrow|ask time_of_day set_alarm",
            "set a 6am alarm for tomorrow because I have work|ask time set_alarm",
            "set an alarm for 6 so I get there by noon|ask time_of_day set_alarm",
            // The start or the end of that day.
            "set an alarm for midnight tomorrow|ask time set_alarm",
            "set an alarm for noon or 1pm|ask time set_alarm",
            "set an alarm for tomorrow|ask time set_alarm",
            "my 6am alarm|model",
            "is my 6am alarm set for tomorrow|list_alarms",
            "don't set a 6am alarm|model",
            "set a 6am alarm if it rains|model",
            "set a 20 minute alarm|model",
            "remind me to set an alarm for noon|ask time add_reminder",
            "cancel my noon alarm|cancel_alarm 12:00",
        ],
    )
    fun `what gives no clear time is still asked, and no other request becomes an alarm`(phrase: String, expected: String) = check(phrase, expected)

    private companion object {
        /** Sorted by name: day, label, repeat_said, time. */
        val SHOWN = setOf("day", "label", "repeat_said", "time")
    }
}
