package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.slot.parseReminderSlotReply
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime

/** #3322 on device: the regexes that read a reminder's or an alarm's date with its year run on the Android ICU engine (#1968). */
@RunWith(AndroidJUnit4::class)
class QuickIntentDateWithYearDeviceTest {

    private val now = LocalDateTime.of(2026, 12, 29, 20, 0)
    private val router = QuickIntentRouter(clock = { now })

    private fun params(input: String, intent: String): Map<String, String> {
        val result = router.route(input)
        val match = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent
            ?: (result as? QuickIntentRouter.RouteResult.NeedsSlot)?.intent
            ?: throw AssertionError("\"$input\" did not match a regex: $result")
        assertEquals("\"$input\"", intent, match.intentName)
        return match.params
    }

    @Test
    fun aReminderKeepsItsDateAndTheTitleHasNone() {
        listOf(
            "Remind me to renew my licence on 1 March 2027 at 9am",
            "Remind me to renew my licence on March 1 2027 at 9am",
            "Remind me to renew my licence on March 1st, 2027, at 9am",
            "Remind me to renew my licence on the 1st of March 2027 at 9am",
            "Remind me to renew my licence at 9am on 1 March 2027.",
            "Remind me at 9am, 1 March 2027 to renew my licence",
            "Remind me to renew my licence on Monday, 1 March 2027 9am",
            "Remind me to renew my licence on the first of March twenty twenty-seven at 9am",
            "Remind me to renew my licence on 1 March '27 at 9am",
            "Remind me to renew my licence on 1 March ’27 at 9am",
            "Remind me to renew my licence on 1 March next year at 9am",
            "Remind me to renew my licence on 1/3/2027 at 9am",
            "Remind me to renew my licence on 2027-03-01 at 9am",
            "Remind me to renew my licence on 1 March 2027",
        ).forEach { input ->
            val params = params(input, "add_reminder")
            assertEquals("\"$input\"", "renew my licence", params["item"])
            assertEquals("\"$input\"", "1 March 2027", params["day"])
        }
    }

    @Test
    fun anAlarmKeepsItsDate() {
        listOf(
            "Set an alarm for 6:45 am on 2 March 2027",
            "Set an alarm for March 2nd, 2027 at 6:45 am",
            "Set an alarm on 2 March 2027 at 6:45 am.",
            "Wake me up on Tuesday the 2nd of March 2027 at 6:45 am",
        ).forEach { input ->
            val params = params(input, "set_alarm")
            assertEquals("\"$input\"", "2 March 2027", params["day"])
            assertEquals("\"$input\"", "6:45", params["time"])
        }
    }

    @Test
    fun otherNumbersAndDatesInTheTaskAreNotTheDay() {
        assertEquals(null, params("remind me to call mum at 2030", "add_reminder")["day"])
        assertEquals("buy a 2027 diary", params("remind me to buy a 2027 diary at 5pm", "add_reminder")["item"])
        assertEquals(null, params("remind me to take my antibiotics every day at 9am until 5 January 2027", "add_reminder")["day"])
        assertEquals("today", params("remind me tonight at 9 to confirm the booking on 1 March 2027", "add_reminder")["day"])
        assertEquals("buy a card on 5 January 2027", params("set a reminder for 9pm to buy a card on 5 January 2027", "add_reminder")["item"])
        assertEquals(null, params("set an alarm for 7am every weekday until 5 January 2027", "set_alarm")["day"])
        val flights = params("remind me tomorrow at 9am to book flights for 1 March 2027", "add_reminder")
        assertEquals("tomorrow", flights["day"])
        assertEquals("book flights for 1 March 2027", flights["item"])
    }

    @Test
    fun aDateInTheAnswerToWhenIsThatDate() {
        val schedule = parseReminderSlotReply("1 March 2027 at 9am", "time", mapOf("item" to "renew my licence"), now).schedule
        assertEquals("1 March 2027", schedule["day"])
    }
}
