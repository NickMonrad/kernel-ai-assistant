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
        // #2514: a trailing bare hour reads as "at 3" does, 15:00 (no day part).
        val params = calendarParams("add dentist on June 5 3 to my calendar")
        assertEquals("5 June", params["date"])
        assertEquals("15:00", params["time"])
        assertEquals("15:00", calendarParams("add dentist on June 5 at 3 to my calendar")["time"])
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
        // #2536: "3pm" after a day and month is the time, read as written.
        assertEquals("3pm", calendarParams("add dentist on June 5 3pm to my calendar")["time"])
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

    // #2521 on device: the "add X tonight at N" and "add X this evening at N" forms, without "to my calendar", route
    // to the calendar handling, and the list, reminder and alarm phrasing do not.

    @Test
    fun addTonightAtThreeWithoutCalendarEndingIsAsked() {
        val params = calendarParams("add dentist tonight at 3")
        assertEquals("true", params["ambiguous_time"])
        assertEquals(null, params["time"])
    }

    @Test
    fun addThisEveningAtThreeWithoutCalendarEndingIsAsked() {
        val params = calendarParams("add dentist this evening at 3")
        assertEquals("true", params["ambiguous_time"])
        assertEquals(null, params["time"])
    }

    @Test
    fun addTonightAtSevenIsPmWithoutCalendarEnding() {
        assertEquals("19:00", calendarParams("add dentist tonight at 7")["time"])
    }

    @Test
    fun listReminderAndAlarmPhrasingKeepTheirRoutes() {
        assertEquals(false, router.route("add milk to my list tonight at 3").isCalendar())
        assertEquals(false, router.route("add a reminder tonight at 3").isCalendar())
        assertEquals(false, router.route("add an alarm tonight at 3").isCalendar())
        assertEquals(false, router.route("remind me tonight at 3").isCalendar())
    }

    @Test
    fun memoTodoTaskPlaylistAndDigitTitlesDoNotBecomeCalendarEvents() {
        listOf(
            "add memo tonight at 3",
            "add a voice memo tonight at 3",
            "create a voice memo tonight at 7",
            "add to-do call mum tonight at 3",
            "add task call mum tonight at 3",
            "add playlist road trip tonight at 3",
            "add important date tonight at 3",
            "add 3 apples tonight at 4",
            "add R2D2 meetup tonight at 3",
            "add team 5 practice tonight at 7",
        ).forEach { input ->
            assertEquals("\"$input\" must not be a calendar event", false, router.route(input).isCalendar())
        }
    }

    @Test
    fun aNumberBeforeTonightIsNotTheTime() {
        // "for 4" is a party size: the "at" time after it is the time, so 19:00 (not 04:00 or an am/pm question).
        assertEquals("19:00", calendarParams("book a table for 4 tonight at 7")["time"])
        assertEquals("19:00", calendarParams("add dinner for 2 tonight at 7")["time"])
        assertEquals("true", calendarParams("add dinner for 4 tonight at 3")["ambiguous_time"])
    }

    @Test
    fun anExplicitForTimeBeatsAnAddressNumber() {
        // An explicit "for 7pm" keeps priority over the house number after "at" (#2521 review).
        assertEquals("7pm", calendarParams("add dinner for 7pm at 12 Queen St to my calendar")["time"])
        assertEquals("7pm", calendarParams("add dinner on June 5 for 7pm at 12 Queen St to my calendar")["time"])
    }

    // #2536 on device: the day and month regexes, "for <duration>" and the "at" word boundary run on the Android ICU engine.

    @Test
    fun forDurationIsNotATimeAfterMonthDay() {
        val params = calendarParams("add dentist on June 5 3 for 2 hours to my calendar")
        assertEquals("5 June", params["date"])
        assertEquals("15:00", params["time"])
    }

    @Test
    fun tonightAfterMonthDayIsADayPartAndAsksAmPm() {
        val params = calendarParams("add dentist on June 5 3 tonight to my calendar")
        assertEquals("5 June", params["date"])
        assertEquals("true", params["ambiguous_time"])
    }

    @Test
    fun atInsideAWordIsNotATime() {
        assertEquals("15:00", calendarParams("create an event called great 8 at 3 tomorrow")["time"])
    }

    @Test
    fun addToTheListIsNotACreateList() {
        // Falls through to the model (no regex takes a trailing time), never create_list named "eggs to the list".
        assertEquals(false, router.route("add eggs to the list tonight at 3").intentIs("create_list"))
        assertEquals(true, router.route("add eggs to the list").intentIs("add_to_list"))
    }

    @Test
    fun createListStillRoutesWithAToThePhraseAfterTheListNoun() {
        assertEquals(true, router.route("make a packing list for the trip to the beach").intentIs("create_list"))
        assertEquals(true, router.route("create a shopping list to take to the bach").intentIs("create_list"))
    }

    @Test
    fun dayAndMonthInTheTitleDoesNotReplaceTonight() {
        assertEquals("tonight", calendarParams("add football tonight at 7 may be cancelled to my calendar")["date"])
        assertEquals("tonight", calendarParams("add 4th of July party tonight at 8 to my calendar")["date"])
        assertEquals("tonight", calendarParams("add June 5 reunion planning tonight at 8 to my calendar")["date"])
    }

    @Test
    fun decimalAndShortDurationsAreNotTimes() {
        assertEquals("15:00", calendarParams("add dentist on June 5 3 for 1.5 hours to my calendar")["time"])
        assertEquals("15:00", calendarParams("add dentist on June 5 3 for 2h to my calendar")["time"])
        assertEquals("15:00", calendarParams("add stay on June 5 3 for 3 nights to my calendar")["time"])
    }

    @Test
    fun pmWithoutAFinalDotIsPm() {
        assertEquals("3 p.m", calendarParams("add dentist on June 5 at 3 p.m to my calendar")["time"])
        assertEquals("3 p.m", calendarParams("add dentist on June 5 at 3 P.M to my calendar")["time"])
    }

    @Test
    fun dottedClockTimesAreTimes() {
        assertEquals("19:30", calendarParams("add dentist at 7.30 tomorrow to my calendar")["time"])
        assertEquals("09:15", calendarParams("add dentist tomorrow at 9.15 to my calendar")["time"])
        assertEquals("19:30", calendarParams("add dentist at 7:30 tomorrow to my calendar")["time"])
    }

    @Test
    fun thisEveningAfterMonthDay() {
        assertEquals("19:00", calendarParams("add dentist on June 5 7 this evening to my calendar")["time"])
        val asked = calendarParams("add dentist on June 5 3 this evening to my calendar")
        assertEquals("5 June", asked["date"])
        assertEquals("true", asked["ambiguous_time"])
    }

    @Test
    fun bareHourBeforeAThisDayPartOrADayNameKeepsItsTime() {
        assertEquals("19:00", calendarParams("add dentist at 7 this evening to my calendar")["time"])
        assertEquals("07:00", calendarParams("add dentist at 7 this morning to my calendar")["time"])
        assertEquals("15:00", calendarParams("add dentist at 3 thursday to my calendar")["time"])
    }

    @Test
    fun ordinalSuffixesStillReadAsOrdinals() {
        val params = calendarParams("add dentist on June 5th at 3 to my calendar")
        assertEquals("5 June", params["date"])
        assertEquals("15:00", params["time"])
    }

    @Test
    fun dottedMeridiemAndCommaDecimalAreRead() {
        assertEquals("7.30 p.m.", calendarParams("add dentist at 7.30 p.m. tomorrow to my calendar")["time"])
        assertEquals("15:00", calendarParams("add dentist on June 5 3 for 1,5 hours to my calendar")["time"])
    }

    private fun QuickIntentRouter.RouteResult.intentIs(name: String): Boolean = when (this) {
        is QuickIntentRouter.RouteResult.RegexMatch -> intent.intentName == name
        is QuickIntentRouter.RouteResult.NeedsSlot -> intent.intentName == name
        else -> false
    }

    private fun QuickIntentRouter.RouteResult.isCalendar(): Boolean = when (this) {
        is QuickIntentRouter.RouteResult.RegexMatch -> intent.intentName == "create_calendar_event"
        is QuickIntentRouter.RouteResult.NeedsSlot -> intent.intentName == "create_calendar_event"
        else -> false
    }
}
