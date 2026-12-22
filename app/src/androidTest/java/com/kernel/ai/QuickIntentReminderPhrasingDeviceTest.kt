package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.slot.bareAlarmTimeSchedule
import com.kernel.ai.core.skills.slot.parseReminderScheduleReply
import com.kernel.ai.core.skills.slot.parseReminderSlotReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime

/**
 * #2164 on device: reminder day-part and midnight phrasings through [QuickIntentRouter]'s regex layer on the
 * Android regex engine. The clock is fixed to Friday 2026-11-27 09:00; a null classifier means every
 * RegexMatch below comes from a pattern.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentReminderPhrasingDeviceTest {

    private val router = QuickIntentRouter(clock = { LocalDateTime.of(2026, 11, 27, 9, 0) })

    private fun regexParams(input: String, intent: String): Map<String, String> {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        val matched = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals(intent, matched.intentName)
        return matched.params
    }

    private fun askedSlot(input: String): QuickIntentRouter.RouteResult.NeedsSlot {
        val result = router.route(input)
        assertTrue("\"$input\" did not ask for a slot: $result", result is QuickIntentRouter.RouteResult.NeedsSlot)
        return result as QuickIntentRouter.RouteResult.NeedsSlot
    }

    @Test
    fun nightAtTwelveIsMidnightOnTheDayAfter() {
        val params = regexParams("remind me to ring mum tomorrow night at 12", "add_reminder")
        assertEquals("0:00", params["time"])
        assertEquals("2026-11-29", params["day"])
    }

    @Test
    fun nineTomorrowNightIsNinePm() {
        val params = regexParams("set an alarm for 9 tomorrow night", "set_alarm")
        assertEquals("21:00", params["time"])
        assertEquals("tomorrow", params["day"])
    }

    @Test
    fun dayAtTimeToTaskIsAReminderNotAnAlarm() {
        val params = regexParams("remind me on friday at 3pm to call sam", "add_reminder")
        assertEquals("call sam", params["item"])
        assertEquals("friday", params["day"])
        assertEquals("15:00", params["time"])
    }

    @Test
    fun wakeUpRemindersFallThroughToTheModel() {
        val result = router.route("remind me to wake up tomorrow morning at 7")
        assertTrue("wake-up reminder should fall through but routed: $result", result is QuickIntentRouter.RouteResult.FallThrough)
    }

    @Test
    fun tomorrowAtTenToTwelveKeepsTheTaskAndTakesTheCalendarTime() {
        // Named day, bare hour: the calendar rule reads the spoken hour 12 as noon, so 10 to 12 is 11:50 with no question (owner 17 Dec).
        val params = regexParams("remind me tomorrow at 10 to 12 to ring mum", "add_reminder")
        assertEquals("ring mum", params["item"])
        assertEquals("tomorrow", params["day"])
        assertEquals("11:50", params["time"])
    }

    @Test
    fun fridayNightBookingWithoutATimeAsksWhatTime() {
        val needsSlot = askedSlot("remind me to book a table for friday night")
        assertEquals("time", needsSlot.missingSlot.name)
        assertEquals("book a table", needsSlot.intent.params["item"])
        assertEquals("friday", needsSlot.intent.params["day"])
        assertEquals("night", needsSlot.intent.params["day_part"])
    }

    @Test
    fun tomorrowAtTwoForTheNightShiftIsTwoPmWithNoQuestion() {
        // Named day, bare hour 2: the calendar rule gives 14:00 (owner 17 Dec). The night-shift label is not a day part.
        val params = regexParams("remind me to ring mum tomorrow at 2 for the night shift", "add_reminder")
        assertEquals("ring mum", params["item"])
        assertEquals("tomorrow", params["day"])
        assertEquals("14:00", params["time"])
        assertNull(params["day_part"])
    }

    @Test
    fun atSevenThisMorningIsSevenAmWithNoQuestion() {
        val params = regexParams("remind me to ring mum at 7 this morning", "add_reminder")
        assertEquals("7:00", params["time"])
    }

    @Test
    fun atTwoOnFridayNightAsksMorningOrNight() {
        val needsSlot = askedSlot("remind me to ring mum at 2 on friday night")
        assertEquals("Morning or night?", needsSlot.missingSlot.promptTemplate)
        assertEquals("friday", needsSlot.intent.params["day"])
    }

    /** #2523: the lone noon, midday, midnight and twelve time replies, read by the slot regex on the Android engine. */
    @Test
    fun loneNoonAndMidnightTimeRepliesReadAsTheirClock() {
        val now = LocalDateTime.of(2026, 11, 27, 9, 0)
        assertEquals("12:00", parseReminderScheduleReply("Noon.", now = now)["time"])
        assertEquals("12:00", parseReminderScheduleReply("at midday", now = now)["time"])
        assertEquals("12:00", parseReminderScheduleReply("twelve", now = now)["time"])
        assertEquals("0:00", parseReminderScheduleReply("midnight", now = now)["time"])
        assertEquals("12:00", parseReminderScheduleReply("twelve noon, please", now = now)["time"])
        assertEquals("12:00", parseReminderScheduleReply("12 noon", now = now)["time"])
        assertEquals("2026-11-28", parseReminderScheduleReply("midnight", existingDay = "today", now = now)["day"])
    }

    @Test
    fun loneTwelveTimeReplyForAnAlarmAsksMiddayOrMidnight() {
        val now = LocalDateTime.of(2026, 11, 27, 9, 0)
        // "bare_spoken" is BARE_SPOKEN_PARAM, internal to core:skills.
        assertEquals("12", bareAlarmTimeSchedule("set_alarm", "time", "Twelve.", now)?.get("bare_spoken"))
        assertEquals("12:00", bareAlarmTimeSchedule("set_alarm", "time", "noon", now)?.get("time"))
    }
    /** #2982 review, on the Android regex engine: a relative answer reads the clock, and a length it cannot read is refused. */
    @Test
    fun relativeAnswersReadTheClockAndUnreadableLengthsAreRefused() {
        val now = LocalDateTime.of(2026, 11, 27, 9, 0)
        assertEquals("09:20", parseReminderSlotReply("in 20 minutes", "time", emptyMap(), now).schedule["time"])
        assertEquals("10:30", parseReminderSlotReply("one and a half hours", "time", emptyMap(), now).schedule["time"])
        assertEquals("10:10", parseReminderSlotReply("in an hour and ten minutes", "time", emptyMap(), now).schedule["time"])
        // Refused: no schedule is read from the reply, so the time question asks again.
        assertNull(parseReminderSlotReply("in 2 days", "time", emptyMap(), now).schedule["time"])
        assertNotEquals("20:00", parseReminderSlotReply("20 minutes before 5", "time", emptyMap(), now).schedule["time"])
        // "half 5" as a spoken reply is 5:30, read by the voice path as "half 5" (#2993).
        assertEquals("17:30", parseReminderSlotReply("half 5", "time", emptyMap(), LocalDateTime.of(2026, 11, 27, 14, 0)).schedule["time"])
    }
}
