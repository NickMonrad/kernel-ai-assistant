package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime

/** #3421: "I don't need the alarm for 6am" asks whether to cancel it. The router only says which alarm or timer is meant; nothing is cancelled by it. */
class ClockRefusalRouterTest {

    private val clocks = listOf(LocalDateTime.of(2027, 1, 7, 4, 7), LocalDateTime.of(2027, 1, 7, 23, 59))

    private fun show(result: RouteResult): String = when (result) {
        is RouteResult.RegexMatch -> (listOf(result.intent.intentName) + result.intent.params.toSortedMap().map { "${it.key}=${it.value}" }).joinToString(" ")
        is RouteResult.NeedsSlot -> "ask ${result.missingSlot.name} ${result.intent.intentName}"
        is RouteResult.Clauses -> result.clauses.joinToString(" + ") { show(it.result) }
        is RouteResult.FallThrough -> "model"
        else -> "$result"
    }

    private fun routes(phrase: String): List<String> = clocks.flatMap { now ->
        val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { now })
        listOf(phrase, phrase.lowercase(), phrase.replace('\'', '\u2019')).map { show(router.route(it)).lowercase() }
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "I don't need the alarm for 6am|kind=alarm old_time=6:00",
            "I don't need an alarm for 6am.|kind=alarm old_time=6:00",
            "I don't need my 6am alarm|kind=alarm old_time=6:00",
            "no I don't want an alarm for 6am|kind=alarm old_time=6:00",
            "No, I don't want the alarm for 6am|kind=alarm old_time=6:00",
            "No. I don't need the 6am alarm.|kind=alarm old_time=6:00",
            "don't worry about the alarm for 6am|kind=alarm old_time=6:00",
            "don't worry about my 6am alarm|kind=alarm old_time=6:00",
            "don't bother with the alarm for 6am|kind=alarm old_time=6:00",
            "don't bother with the 6am alarm thanks|kind=alarm old_time=6:00",
            "I won't need my 6am alarm|kind=alarm old_time=6:00",
            "we won't need the alarm for 6am|kind=alarm old_time=6:00",
            "won't need the alarm for 6am|kind=alarm old_time=6:00",
            "I don't need the 6am alarm anymore|kind=alarm old_time=6:00",
            "I don't need the 6am alarm any more thanks|kind=alarm old_time=6:00",
            "actually I don't need the 6am alarm|kind=alarm old_time=6:00",
            "I don't think I need the 6am alarm|kind=alarm old_time=6:00",
            "I no longer need the 6am alarm|kind=alarm old_time=6:00",
            "no need for the 6am alarm|kind=alarm old_time=6:00",
            "hey Jandal I don't need the 6am alarm|kind=alarm old_time=6:00",
            "I don't need the 6am alarm tomorrow|kind=alarm old_day=tomorrow old_time=6:00",
            "I don't need an alarm tomorrow|kind=alarm old_day=tomorrow",
            "I don't need an alarm for tomorrow|kind=alarm old_day=tomorrow",
            "I don't want my alarm to go off tomorrow|kind=alarm old_day=tomorrow",
            "I don't need an alarm|kind=alarm",
            "I don't need my alarm anymore|kind=alarm",
            "I don't need any alarms tomorrow|kind=alarm old_day=tomorrow",
            "I don't need the gym alarm|kind=alarm label=gym",
            "I don't need my gym alarm tomorrow|kind=alarm label=gym old_day=tomorrow",
            "I don't need a timer|kind=timer",
            "I don't need the timer anymore|kind=timer",
            "I don't need the pasta timer|kind=timer name=pasta",
            "don't worry about the pasta timer|kind=timer name=pasta",
            "I don't need a timer for the pasta|kind=timer name=pasta",
            "I don't need the 10 minute timer|duration_seconds=600 kind=timer",
            "I don't need a timer for 10 minutes|duration_seconds=600 kind=timer",
            "don't bother with a 10 minute timer|duration_seconds=600 kind=timer",
            "I don't reckon I need the 6am alarm|kind=alarm old_time=6:00",
            "thanks but I don't need the 6am alarm|kind=alarm old_time=6:00",
            "I don't need the alarm I set for 6am|kind=alarm old_time=6:00",
            "I don't need that alarm you set|kind=alarm",
            "I don't want my alarm going off tomorrow|kind=alarm old_day=tomorrow",
            "I don't need these alarms anymore|kind=alarm",
            "I don't need any of my alarms tomorrow|kind=alarm old_day=tomorrow",
            "I don't need all these timers|kind=timer",
            // The reason stands beside it, in speech often without a comma.
            "we don't need the 7am alarm tomorrow it's a public holiday|kind=alarm old_day=tomorrow old_time=7:00",
            "I've got the day off tomorrow don't worry about the 6am alarm|kind=alarm old_time=6:00",
            "it's the weekend I don't need my alarm|kind=alarm",
            "dinner's ready so don't worry about the timer|kind=timer",
            "I don't need the 6am alarm, I'm on holiday|kind=alarm old_time=6:00",
            "I'm on holiday tomorrow so I don't need my 6am alarm|kind=alarm old_time=6:00",
            "No school tomorrow. I don't need an alarm for 7am.|kind=alarm old_time=7:00",
            "The pasta is done. I don't need a 10 minute timer.|duration_seconds=600 kind=timer",
            "I don't need the 6am alarm because I'm working from home|kind=alarm old_time=6:00",
        ],
    )
    fun `a refusal says which alarm or timer is meant`(phrase: String, expected: String) =
        routes(phrase).forEach { said -> assertEquals(expected.split(' ').toSet() + "ask_to_cancel", said.split(' ').toSet(), phrase) }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "I don't need an alarm to wake up", "don't worry about it", "I don't need it", "I didn't hear my alarm", "my alarm didn't go off", "I didn't need my alarm",
            "I don't need a smoke alarm", "I don't want a loud alarm", "I don't want another alarm", "I don't need a second alarm for 6am", "I don't need an earlier alarm",
            "I don't want the alarm off", "I don't want my alarm cancelled", "I don't want to miss my alarm", "I don't want my alarm to be so loud", "no need to cancel the alarm", "no need to set an alarm for 6, I'm already up", "no need to set a timer, I've got it",
            "he doesn't need an alarm for 6am", "Mum doesn't need the 6am alarm", "I don't need you to set an alarm for 7am", "why don't I need an alarm",
            "I don't need an alarm app", "I don't need the alarm system", "do I need an alarm for 6am", "I need an alarm for 6am", "don't cancel my 6am alarm",
            "I don't need a kitchen timer", "I don't want the timer to stop", "don't worry about the alarm on the car",
            "I don't need the 6am alarm if it rains", "I don't need the 6am alarm but I need one for 7", "I don't need the 6am alarm do I",
            "I don't need an alarm for 6am, set one for 7", "I don't need the 6am alarm, can you set one for 7am", "I don't need the 6am alarm, cancel it",
            "I don't need an alarm clock", "don't worry about the alarm going off next door", "don't worry about the fire alarm", "I don't need an alarm for the next 10 minutes", "I don't need a timer on the oven",
            "I don't need the 6am alarm it's too early set one for 7", "I don't need the alarm, turn on the lights", "I don't need the 6am alarm, just the 7am one",
            "I don't need an alarm for 6am but what's the weather tomorrow",
        ],
    )
    fun `not about one of their alarms, or more than a refusal`(phrase: String) =
        routes(phrase).forEach { assertFalse("ask_to_cancel" in it, "$phrase: $it") }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "Don't worry, set an alarm for 6am|set_alarm",
            "don't worry set an alarm for 6am|set_alarm",
            "I don't need a timer I need an alarm for 6am|set_alarm",
            "I don't want a timer, set an alarm for 6am|set_alarm",
            "I don't need an alarm I need a timer for 10 minutes|set_timer",
            "don't bother with the timer set an alarm for 6am|set_alarm",
            "I don't want to be late, set an alarm for 6am|set_alarm",
            "cancel my 6am alarm|cancel_alarm",
            "cancel the 6am alarm please|cancel_alarm",
            "I don't need the 6am alarm so cancel it|model",
            "cancel the pasta timer|cancel_timer_named",
        ],
    )
    fun `a request still does what it did`(phrase: String, expected: String) =
        routes(phrase).forEach { assertEquals(expected, it.substringBefore(' '), phrase) }
}
