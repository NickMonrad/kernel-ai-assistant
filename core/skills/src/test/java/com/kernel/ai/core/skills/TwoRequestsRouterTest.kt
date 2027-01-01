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

/** #3379, #3384: two requests in one sentence are both done, in an order in which neither stops the other, or the reply names what is not. */
class TwoRequestsRouterTest {

    private val clocks = listOf(LocalDateTime.of(2027, 1, 1, 9, 0), LocalDateTime.of(2027, 1, 1, 4, 7), LocalDateTime.of(2027, 1, 1, 23, 59))

    private fun show(result: RouteResult, text: String): String = when (result) {
        is RouteResult.RegexMatch -> (listOf(NAMES[result.intent.intentName] ?: result.intent.intentName) + SHOWN.mapNotNull { result.intent.params[it] }).joinToString(" ")
        is RouteResult.NeedsSlot -> "ask ${NAMES[result.intent.intentName] ?: result.intent.intentName}"
        is RouteResult.Clauses -> (result.clauses.map { show(it.result, it.text) } + result.skipped.map { "[$it]" }).joinToString(" + ")
        is RouteResult.FallThrough -> if (result.frame == null) "model: $text" else "model ${result.frame}: $text"
        else -> "$result"
    }

    private fun check(phrase: String, expected: String) = clocks.forEach { now ->
        val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { now })
        assertEquals(expected, show(router.route(phrase), phrase), "$phrase at $now")
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "Set an alarm for 7am and an alarm for 6pm|alarm 7:00 + alarm 18:00",
            "set an alarm for 7 a.m. and an alarm for 6 p.m.|alarm 7:00 + alarm 18:00",
            "set an alarm for seven thirty am and an alarm for eight am please|alarm 7:30 + alarm 8:00",
            "set an alarm for 06:30 and an alarm for 18:00|alarm 6:30 + alarm 18:00",
            "set an alarm for 7am, an alarm for 8am and an alarm for 9am|alarm 7:00 + alarm 8:00 + alarm 9:00",
            "set an alarm called gym for 7am and one called work for 8am|alarm 7:00 gym + alarm 8:00 work",
            "set an alarm for work at 7am and one for gym at 6pm|alarm 7:00 work + alarm 18:00 gym",
            "could you please set a gym alarm for 6am and a work alarm for 7am|alarm 6:00 gym + alarm 7:00 work",
            "set an alarm for 9am called tea and toast and one for 10am called work|alarm 9:00 tea and toast + alarm 10:00 work",
            "set an alarm for my pills at 7am and 8pm|alarm 7:00 pills + alarm 20:00 pills",
            "set a 6am and a 7am alarm|alarm 6:00 + alarm 7:00",
            "set two alarms, one for 7am and one for 8am|alarm 7:00 + alarm 8:00",
            "set an alarm for noon and 6pm|alarm 12:00 + alarm 18:00",
            "set an alarm for noon and midnight|alarm 12:00 + alarm 0:00",
            "wake me up at 6 and again at 6:30|alarm 6:00 + alarm 6:30",
            "i need an alarm for 7am and another at 8am|alarm 7:00 + alarm 8:00",
            "set an alarm for 7am on monday and wednesday|alarm 7:00 monday + alarm 7:00 wednesday",
            "set an alarm for 10pm tonight and an alarm for 6am tomorrow|alarm 22:00 + alarm 6:00 tomorrow",
            "set an alarm for 7 tomorrow morning and another at 8|alarm 7:00 tomorrow + alarm 8:00 tomorrow",
            "set an alarm for 10pm tonight and one called gym for 6am|alarm 22:00 + alarm 6:00 gym",
            "set an alarm for 10pm and an alarm for 6am tomorrow|alarm 22:00 + alarm 6:00 tomorrow",
            "set an alarm called walk for 7am tomorrow morning and one called gym for 6pm|alarm 7:00 tomorrow walk + alarm 18:00 tomorrow gym",
            "set an alarm for 7 and an alarm for 8|ask alarm + ask alarm",
        ],
    )
    fun `two alarms are both set`(phrase: String, expected: String) = check(phrase, expected)

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "a pasta timer for 10 minutes and an egg timer for 5|timer 600 pasta + timer 300 egg",
            "Set a 10 minute timer for the eggs and a 20 minute timer for the potatoes|timer 600 eggs + timer 1200 potatoes",
            "set a timer called pasta for 10 minutes and one called eggs for 5 minutes|timer 600 pasta + timer 300 eggs",
            "set a 10 minute timer for rice and beans and a 20 minute timer for chicken|timer 600 rice and beans + timer 1200 chicken",
            "set a timer for the roast for 1 hour and 20 minutes and a timer for the veges for 30 minutes|timer 4800 roast + timer 1800 veges",
            "set a timer for 5 minutes and 10 minutes|timer 300 + timer 600",
            "set a timer for 5 minutes and then 10 minutes|timer 300 + timer 600",
            "set a timer for 1 hour and 20 minutes and 30 minutes|timer 4800 + timer 1800",
            "set a timer for 5 and 10 minutes|timer 300 + timer 600",
            "set a 10 minute timer and a 15 minute one|timer 600 + timer 900",
            "start a timer for 8 minutes and then another one for 12 minutes|timer 480 + timer 720",
            "chuck on a ten minute timer and a twenty minute timer|timer 600 + timer 1200",
            "set two timers, one for 5 minutes and one for 10 minutes|timer 300 + timer 600",
            "set two 5 minute timers|timer 300 + timer 300",
            "set two timers for 5 minutes|timer 300 + timer 300",
            "set timers for 5, 10, 15 and 20 minutes|timer 300 + timer 600 + timer 900 + [I haven't done the rest yet: set a timer for 20 minutes. Ask me again.]",
        ],
    )
    fun `two timers are both started`(phrase: String, expected: String) = check(phrase, expected)

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "set an alarm for 7am and a timer for 10 minutes|alarm 7:00 + timer 600",
            "set a timer for 10 minutes and an alarm for 7am|timer 600 + alarm 7:00",
            "set an alarm for 7am and a timer|alarm 7:00 + ask timer",
            "set an alarm for 7am and a timer for the eggs|alarm 7:00 + ask timer",
            "set an alarm for 6pm and a reminder to call mum at 5pm|alarm 18:00 + add_reminder 17:00 call mum",
            "turn on the torch and set a timer for 5 minutes and another for 10 minutes|toggle_flashlight_on + timer 300 + timer 600",
        ],
    )
    fun `an alarm, a timer and a reminder are all set`(phrase: String, expected: String) = check(phrase, expected)

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "set a timer for an hour and 10 minutes|timer 4200",
            "set a timer for 2 minutes and 30 seconds|timer 150",
            "set a 1 hour and 15 minute timer|timer 4500",
            "set a timer for 1 hour and 20 minutes|timer 4800",
            "set a timer for 10 minutes for the eggs and bacon|timer 600",
            "set an alarm for 6am and an alarm for 6am|alarm 6:00",
            "set an alarm for 12|ask alarm",
            "Set a timer for 1 hour and 20 minutes for the roast|timer 4800",
            "set a timer for 2 minutes and 30 seconds for the eggs|timer 150",
            "set a timer for 1 hour and 20 minutes called roast|timer 4800 roast",
            "set a timer for 1 hour and 20 minutes to check the roast|timer 4800",
            "remind me at 5pm to check the weather and what's on tv|add_reminder 17:00 check the weather and what's on tv",
            "add what's the time to my shopping list|add_to_list what's the time",
            "set an alarm for 7am called where's the coffee|alarm 7:00 where's the coffee",
            "how do i set an alarm and turn on the torch|model UnsafeClauses: how do i set an alarm and turn on the torch",
            "text mum i need a pancake recipe and wake me at 7am|send_sms mum i need a pancake recipe and wake me at 7am",
        ],
    )
    fun `one request stays one`(phrase: String, expected: String) = check(phrase, expected)

    /** "To friday" is no name, and the days between must not be lost without a word. */
    @ParameterizedTest
    @ValueSource(strings = ["Set an alarm for monday to friday at 7am and saturday at 9am", "set an alarm for 7am monday to friday and 9am on saturday", "set an alarm for 7am from monday to friday and a timer for 10 minutes"])
    fun `a range of days is no name`(phrase: String) = clocks.forEach { now ->
        val route = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { now }).route(phrase)
        val intents = (route as? RouteResult.Clauses)?.clauses?.map { (it.result as RouteResult.RegexMatch).intent } ?: listOf((route as RouteResult.RegexMatch).intent)
        assertTrue(intents.none { "label" in it.params }, "$phrase: $intents")
        assertEquals("monday to friday", intents.first().params["repeat_said"], phrase)
        assertEquals(2, intents.size, phrase)
    }

    /** What the model answers comes after the commands, so a command on that answer is not run before it. */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "Find me a curry recipe and add the ingredients to my shopping list",
            "find me a recipe for scones and make a note of it",
            "show me a recipe and email it to mum",
            "Show me a cake recipe and add everything to my shopping list",
            "show me a cake recipe and add what I need to my shopping list",
            "tell me a joke and text it to sam",
            "give me some ideas for dinner and add them to my notes",
            "find me a pancake recipe and add the steps to a note",
            "tell me about the museum and navigate there",
        ],
    )
    fun `a command on the answer never runs before the answer`(phrase: String) = clocks.forEach { now ->
        val route = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { now }).route(phrase)
        assertTrue(route is RouteResult.FallThrough, "$phrase: $route")
    }

    /** "Everything" is the answer only where nothing follows it. */
    @Test
    fun `everything bagels are no answer`() {
        assertEquals(
            listOf(false, true, true),
            listOf("add everything bagels to my list", "add everything to my list", "add what we need to my list").map(RouterClauses::pointsBack),
        )
        check("what's the capital of france and add everything bagels to my shopping list", "model: what's the capital of france and add everything bagels to my shopping list")
        check("show me a cake recipe and add everything bagels to my shopping list", "add_to_list everything bagels + model: show me a cake recipe")
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "what's on my calendar tomorrow and wake me at 6am|alarm 6:00 + read_calendar_events",
            "what's the weather tomorrow and set an alarm for 7am|alarm 7:00 + get_weather tomorrow",
            "turn on do not disturb and set an alarm for 6am|alarm 6:00 + toggle_dnd_on",
        ],
    )
    fun `what can ask for a permission comes after what can not`(phrase: String, expected: String) = check(phrase, expected)

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "call 1737 and turn on the torch|make_call 1737 + toggle_flashlight_on",
            "call lifeline and set a timer for 5 minutes|make_call lifeline + timer 300",
            "ring healthline and turn on the torch|make_call healthline + toggle_flashlight_on",
            "call the poison centre and turn on the lights|make_call the poison centre + smart_home_on",
            "turn on the torch and call lifeline|toggle_flashlight_on + make_call lifeline",
        ],
    )
    fun `a call to a helpline keeps its place`(phrase: String, expected: String) = check(phrase, expected)

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "open spotify and set a timer for 20 minutes|timer 1200 + open_app spotify",
            "turn on aeroplane mode and set an alarm for 6am|alarm 6:00 + toggle_airplane_mode",
            "turn on aeroplane mode then set an alarm for 6am|alarm 6:00 + toggle_airplane_mode",
            "call mum and turn on the torch|toggle_flashlight_on + make_call mum",
            "set a timer and turn on the torch|toggle_flashlight_on + ask timer",
            "turn on aeroplane mode and set an alarm|ask alarm + toggle_airplane_mode",
            "set a timer for 5 minutes and open spotify|timer 300 + open_app spotify",
        ],
    )
    fun `an app that opens comes last`(phrase: String, expected: String) = check(phrase, expected)

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "I need a good pancake recipe and wake me at 7:45am tomorrow|alarm 7:45 tomorrow + model: I need a good pancake recipe",
            "wake me at 7:45am tomorrow and I need a good pancake recipe|alarm 7:45 tomorrow + model: I need a good pancake recipe",
            "give me a recipe for fish and chips and set a timer for 20 minutes|timer 1200 + model: give me a recipe for fish and chips",
            "tell me a joke and set a timer for 5 minutes|timer 300 + model: tell me a joke",
            "set a timer for 5 minutes and what's the capital of france|timer 300 + model: what's the capital of france",
            "set an alarm for 7 a.m. and what's the capital of france|alarm 7:00 + model: what's the capital of france",
            "open spotify and give me a recipe for scones|open_app spotify + model: give me a recipe for scones",
            "set an alarm for 7am and what's the weather tomorrow|alarm 7:00 + get_weather tomorrow",
            "what's the weather and turn on the torch and set a timer for 5 minutes|toggle_flashlight_on + timer 300 + get_weather",
            "set an alarm for 7am, turn on the torch and what's the weather|alarm 7:00 + toggle_flashlight_on + get_weather",
            "add milk to my shopping list and what's the weather|add_to_list milk + get_weather",
            "remind me to call mum at 5pm and what's the weather|add_reminder 17:00 call mum + get_weather",
        ],
    )
    fun `something to answer is not lost beside a command`(phrase: String, expected: String) {
        clocks.forEach { now ->
            val route = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { now }).route(phrase)
            assertEquals(expected, show(route, phrase), "$phrase at $now")
        }
    }

    @Test
    fun `a long message is read in time`() {
        val messages = listOf(
            "set an alarm for " + "7 and ".repeat(60) + "7", "set a timer for " + "5 minutes and ".repeat(30), "set a timer for " + "eggs and ".repeat(40),
            "set a " + "gym ".repeat(60) + "alarm and", "set an alarm called " + "a and ".repeat(60), "set a timer for " + "a b c and 5 minutes and ".repeat(18),
            "i need a " + "good ".repeat(60) + "recipe", "what " + "and what ".repeat(50), "a 5 minute and ".repeat(25) + "timer",
        )
        messages.forEach { ClockParts.split(it); RouterClauses.besideAnswer(it) }
        val start = System.nanoTime()
        messages.forEach { ClockParts.split(it); RouterClauses.besideAnswer(it) }
        val millis = (System.nanoTime() - start) / 1_000_000
        assertTrue(millis < 500, "$millis ms")
    }

    private companion object {
        val NAMES = mapOf("set_alarm" to "alarm", "set_timer" to "timer")
        val SHOWN = listOf("time", "duration_seconds", "day", "label", "item", "app_name", "contact", "message")
    }
}
