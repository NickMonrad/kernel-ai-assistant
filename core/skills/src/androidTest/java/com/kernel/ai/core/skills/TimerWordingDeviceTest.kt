package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime

/** #3347, #3368, #3369: the patterns of [TimerWording], [RouterClauses.commaRequests], [joinSplitMeridiem] and the event clock on Android ICU (#1968). */
@RunWith(AndroidJUnit4::class)
class TimerWordingDeviceTest {

    @Test
    fun timers() {
        val expected = mapOf(
            "Setus 17 mine timer" to "set a 1020 second timer", "chuck on a ten minute timer" to "set a 600 second timer",
            "let\u2019s do a five minute timer" to "set a 300 second timer", "set a timer for an hour thirty" to "set a timer for 5400 seconds",
            "set a timer for 1h30m" to "set a timer for 5400 seconds", "set a timer for one thirty" to "set a timer", "set my ten minute timer to 15" to null, "extend my 10 minute timer by 5 minutes" to null, "that timer is mine" to null,
        )
        assertEquals(expected, expected.keys.associateWith(TimerWording::plain))
        assertEquals(1200L, TimerWording.secondsOf("twenty"))
        assertEquals(900L, TimerWording.newLengthOf("set my ten minute timer to fifteen minutes"))
    }

    @Test
    fun clocks() {
        assertEquals("at 9 pm Tuesday", joinSplitMeridiem("at 9 p. m. Tuesday"))
        assertEquals("at 9 I am leaving", joinSplitMeridiem("at 9 I am leaving"))
        assertEquals("dentist tomorrow at 7:30", CalendarSlotExtractor.withClockColon("dentist tomorrow at 7 30"))
        assertEquals("dentist on 20 january at 7:30", CalendarSlotExtractor.withClockColon("dentist on 20 january 7 30"))
    }

    @Test
    fun commaRequests() {
        val result = QuickIntentRouter().route("set us a 17 min timer, turn on the torch") as RouteResult.Clauses
        assertEquals(listOf("set_timer", "toggle_flashlight_on"), result.clauses.map { (it.result as RouteResult.RegexMatch).intent.intentName })
    }

    /** #3379, #3384: the patterns of [ClockParts] and [RouterClauses.besideAnswer]. */
    @Test
    fun twoRequests() {
        val expected = mapOf(
            "set an alarm for 7 a.m. and an alarm for 6 p.m." to listOf("set an alarm for 7 a.m.", "set an alarm for 6 p.m"),
            "a pasta timer for 10 minutes and an egg timer for 5" to listOf("set a timer for 10 minutes called pasta", "set a timer for 5 minutes called egg"),
            "set a 6am and a 7am alarm" to listOf("set an alarm for 6 am", "set an alarm for 7 am"),
            "set an alarm for noon and midnight" to listOf("set an alarm for 12 pm", "set an alarm for 12 am"),
            "set two 5 minute timers" to listOf("set a timer for 5 minutes", "set a timer for 5 minutes"),
            "set an alarm for monday to friday at 7am and saturday at 9am" to listOf("set an alarm for 7 am monday to friday", "set an alarm for 9 am saturday"),
            "set a timer for an hour and 10 minutes" to null,
            "set a timer for 1 hour and 20 minutes for the roast" to null,
            "set a 1 hour and 15 minute timer" to null,
            "set a timer for 10 minutes for the eggs and bacon" to null,
        )
        assertEquals(expected, expected.keys.associateWith { text -> ClockParts.split(text)?.map { it.text } })
        assertEquals(
            listOf("I need a good pancake recipe" to "wake me at 7:45am tomorrow"),
            RouterClauses.besideAnswer("I need a good pancake recipe and wake me at 7:45am tomorrow"),
        )
        assertEquals(emptyList<Pair<String, String>>(), RouterClauses.besideAnswer("add fish and chips to my list"))
        assertEquals(
            listOf(true, true, true, false, false),
            listOf("email it to mum", "add the ingredients to my list", "save that", "remind me that it\u2019s bin day", "set an alarm for 7am").map(RouterClauses::pointsBack),
        )
    }

    /** #3298, #3408: the patterns of [StatementBesideClock], [RouterClauses.isPlainStatement], [EmergencyCall.tellsOfHarm] and [CallItName]. */
    @Test
    fun statementsAndNames() {
        fun shown(text: String) = when (val result = QuickIntentRouter(clock = { LocalDateTime.of(2027, 1, 7, 4, 7) }).route(text)) {
            is RouteResult.RegexMatch -> listOfNotNull(result.intent.intentName, result.intent.params["day"], result.intent.params["label"]).joinToString(" ")
            is RouteResult.Clauses -> result.clauses.joinToString(" + ") { (it.result as RouteResult.RegexMatch).intent.intentName }
            is RouteResult.FallThrough -> if (result.frame == null) "model" else "refused"
            else -> "$result"
        }
        val expected = mapOf(
            "We\u2019re moving house tomorrow. Can you set me an alarm for 10am?" to "set_alarm tomorrow",
            "I have work tomorrow. Set an alarm for 6am." to "set_alarm tomorrow",
            "Big day tomorrow. Set an alarm for 6am." to "set_alarm tomorrow",
            "We\u2019re going to Taup\u014D tomorrow so set an alarm for 6am" to "set_alarm tomorrow",
            "We're having pasta. Set a timer for 10 minutes." to "set_timer",
            "Set an alarm for 6am. I need to be up early." to "set_alarm",
            "We leave on Saturday. Set an alarm for 6am." to "model",
            "My chest hurts. Set an alarm for 6am." to "refused",
            "Set an alarm for 6am. That\u2019s too early." to "refused",
            "The baby is asleep. Set do not disturb on" to "refused",
            "I have work tomorrow. I don\u2019t need an alarm for 6am." to "refused",
            "I have work tomorrow. Is there an alarm for 6am?" to "refused",
            "I have work tomorrow. Don\u2019t set an alarm for 6am." to "refused",
            "I have work tomorrow so don't set an alarm for 6am" to "refused",
            "We're having pasta. 10 minute timer please." to "set_timer",
            "Can you set an alarm for 6am? I have work tomorrow." to "set_alarm tomorrow",
            "I\u2019m off tomorrow. Don\u2019t wake me until 9am." to "model",
            "My flight was moved to Sunday. Set an alarm for 4am." to "model",
            "I have work tomorrow. I\u2019d like an alarm for 6am." to "set_alarm tomorrow",
            "It\u2019s bin day tomorrow. Remind me at 8pm to put the bins out." to "add_reminder",
            "I was late on Monday so set an alarm for 6am" to "set_alarm",
            "set a 20 minute timer and call it rice" to "set_timer rice",
            "set a timer and call it rice for 20 minutes" to "set_timer rice",
            "set a 20 minute timer and call it off" to "model",
            "set a timer for 20 minutes and call Mum" to "set_timer + make_call",
        )
        assertEquals(expected, expected.keys.associateWith(::shown))
    }
}
