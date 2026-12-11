package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2478 on device: a calendar date with a year keeps the year, and a date followed by a bare hour keeps the hour.
 * The date and time come from the calendar slot regexes, which run on the Android ICU engine here; the JVM unit
 * tests cannot cover that (#1968).
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentCalendarYearDeviceTest {

    private val router = QuickIntentRouter()

    private fun calendarParams(input: String): Map<String, String> {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("\"$input\"", "create_calendar_event", intent.intentName)
        return intent.params
    }

    @Test
    fun monthDayFourDigitYearIsKept() {
        assertEquals("25 Dec 2027", calendarParams("add dentist on Dec 25 2027 to my calendar")["date"])
    }

    @Test
    fun dayMonthTwoDigitYearIsKept() {
        assertEquals("25 Dec 2027", calendarParams("add dentist on 25 Dec 27 to my calendar")["date"])
    }

    @Test
    fun monthDayBareHourIsKeptAsTime() {
        val params = calendarParams("add dentist on June 5 3 to my calendar")
        assertEquals("5 June", params["date"])
        assertEquals("03:00", params["time"])
    }

    @Test
    fun dayMonthBareHourIsKeptAsTime() {
        val params = calendarParams("add dentist on 5 June 10 to my calendar")
        assertEquals("5 June", params["date"])
        assertEquals("10:00", params["time"])
    }

    @Test
    fun ordinaryDateWithoutYearOrHourIsUnchanged() {
        val params = calendarParams("add dentist on 25 December to my calendar")
        assertEquals("25 December", params["date"])
        assertEquals(null, params["time"])
    }
}
