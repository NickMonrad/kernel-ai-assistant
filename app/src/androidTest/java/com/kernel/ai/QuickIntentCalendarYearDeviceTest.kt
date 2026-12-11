package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.natives.calendarAmPmAnswerOnDevice
import com.kernel.ai.core.skills.natives.resolveCalendarDateReplyOnDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/**
 * #2478 on device: a calendar date keeps its year, and a date followed by a bare hour or a clock time keeps the time.
 * The date and time come from the calendar slot regexes, which run on the Android ICU engine here; the JVM unit tests
 * cannot cover that (#1968).
 *
 * The years are relative to the device clock (this year, next year, last year), so the cases stay valid as time
 * passes. [QuickIntentRouter.route] reads the system clock and takes no clock argument, so the device run uses it.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentCalendarYearDeviceTest {

    private val router = QuickIntentRouter()
    private val thisYear = LocalDate.now().year
    private val nextYear = thisYear + 1
    private val nextYearTwoDigits = "%02d".format(nextYear % 100)

    private fun calendarParams(input: String): Map<String, String> {
        // A phrase with no date comes back as NeedsSlot, with the same params, so both are read here (#2510).
        val result = router.route(input)
        val intent = when (result) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent
            else -> throw AssertionError("\"$input\" did not match a regex: $result")
        }
        assertEquals("\"$input\"", "create_calendar_event", intent.intentName)
        return intent.params
    }

    @Test
    fun monthDayFourDigitYearIsKept() {
        assertEquals("25 Dec $nextYear", calendarParams("add dentist on Dec 25 $nextYear to my calendar")["date"])
    }

    @Test
    fun dayMonthTwoDigitYearIsKept() {
        assertEquals("25 Dec $nextYear", calendarParams("add dentist on 25 Dec $nextYearTwoDigits to my calendar")["date"])
    }

    @Test
    fun apostropheYearIsKeptStraightAndCurly() {
        assertEquals("25 Dec $nextYear", calendarParams("add dentist on 25 Dec '$nextYearTwoDigits to my calendar")["date"])
        assertEquals("25 Dec $nextYear", calendarParams("add dentist on 25 Dec ’$nextYearTwoDigits to my calendar")["date"])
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
    fun fourDigitClockTimeIsKeptAsTime() {
        val params = calendarParams("add dentist on June 5 1530 to my calendar")
        assertEquals("5 June", params["date"])
        assertEquals("15:30", params["time"])
    }

    @Test
    fun amPmSuffixesColonsAndDotsAreNotBareHours() {
        assertEquals(null, calendarParams("add dentist on June 5 3pm to my calendar")["time"])
        assertEquals(null, calendarParams("add dentist on June 5 3:30 to my calendar")["time"])
        assertEquals(null, calendarParams("add dentist on June 5 2.30 to my calendar")["time"])
    }

    @Test
    fun countedNumbersAreNotBareHours() {
        assertEquals(null, calendarParams("add dentist on June 5 10 people to my calendar")["time"])
        assertEquals(null, calendarParams("add dentist on June 5 2 hours to my calendar")["time"])
    }

    @Test
    fun christmasWithAYearResolvesToThatYear() {
        assertEquals(LocalDate.of(nextYear, 12, 25), resolveCalendarDateReplyOnDevice("Christmas $nextYear"))
    }

    @Test
    fun anExplicitPastYearIsRefused() {
        assertNull(resolveCalendarDateReplyOnDevice("Christmas ${thisYear - 1}"))
        assertNull(resolveCalendarDateReplyOnDevice("Dec 25 ${thisYear - 1}"))
    }

    @Test
    fun ordinaryDateWithoutYearOrHourIsUnchanged() {
        val params = calendarParams("add dentist on 25 December to my calendar")
        assertEquals("25 December", params["date"])
        assertEquals(null, params["time"])
    }

    // #2479 and #2510 on device: the bare-hour and day-part regexes run on the Android ICU engine.

    @Test
    fun tuesAtThreeIsThreePm() {
        assertEquals("15:00", calendarParams("add dentist on Tues at 3 to my calendar")["time"])
    }

    @Test
    fun tomorrowAfternoonAtThreeIsThreePm() {
        assertEquals("15:00", calendarParams("add dentist tomorrow afternoon at 3 to my calendar")["time"])
    }

    @Test
    fun afternoonInTheTitleDoesNotDecideTheTime() {
        assertEquals("15:00", calendarParams("add afternoon tea on Tuesday at 3 to my calendar")["time"])
    }

    @Test
    fun amAsAWordAfterTheHourIsNotACue() {
        assertEquals("15:00", calendarParams("add dentist on Tues at 3 if I am free to my calendar")["time"])
    }

    @Test
    fun splitLetterAndDottedPmAnswersAreReadAsPm() {
        // The am/pm answer reader, on the device: "p m" from speech and "3 p.m." as typed both mean 15:00 (#2510).
        assertEquals("15:00", calendarAmPmAnswerOnDevice("3 p m", "3"))
        assertEquals("15:00", calendarAmPmAnswerOnDevice("3 p.m.", "3"))
    }

    @Test
    fun tonightAtThreeIsAskedNotGuessed() {
        val params = calendarParams("add dentist tonight at 3 to my calendar")
        assertEquals("true", params["ambiguous_time"])
        assertEquals(null, params["time"])
    }
}
