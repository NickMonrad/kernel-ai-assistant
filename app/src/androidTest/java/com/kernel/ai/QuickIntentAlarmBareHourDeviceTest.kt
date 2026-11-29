package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime

/**
 * #2229 and #2219 on device: set_alarm bare hours and spoken 24-hour clocks through [QuickIntentRouter]'s regex
 * layer on the Android regex engine. The clock is fixed to Friday 2026-11-27 09:00; a null classifier means every
 * RegexMatch below comes from a pattern.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentAlarmBareHourDeviceTest {

    private val router = QuickIntentRouter(clock = { LocalDateTime.of(2026, 11, 27, 9, 0) })

    private fun regexParams(input: String, intent: String = "set_alarm"): Map<String, String> {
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
    fun bareHourAsksMorningOrEvening() {
        val needs = askedSlot("set an alarm for 7")
        assertEquals("set_alarm", needs.intent.intentName)
        assertEquals("07:00", needs.intent.params["bare_time"])
        assertNull(needs.intent.params["time"])
    }

    @Test
    fun flattenedOclockBareHourAsksMorningOrEvening() {
        assertEquals("08:00", askedSlot("set an alarm for 80'clock").intent.params["bare_time"])
    }

    @Test
    fun bareHourAskKeepsTheTomorrowDay() {
        val needs = askedSlot("set an alarm for 2 tomorrow for the night shift")
        assertEquals("02:00", needs.intent.params["bare_time"])
        assertEquals("tomorrow", needs.intent.params["day"])
    }

    @Test
    fun wakeAtBareHourIsMorningWithNoQuestion() {
        assertEquals("7:00", regexParams("wake me at 7")["time"])
    }

    @Test
    fun remindMeAtBareHourKeepsTheLegacyTime() {
        assertEquals("7:00", regexParams("remind me at 7")["time"])
    }

    @Test
    fun explicitAmPmSetsTheClockDirectly() {
        assertEquals("7:30", regexParams("set an alarm for 7:30am")["time"])
    }

    @Test
    fun spokenTwentyThreeHundredIsTheEveningClock() {
        assertEquals("23:00", regexParams("set an alarm for twenty three hundred")["time"])
    }

    @Test
    fun bareTwelveAsksMiddayOrMidnight() {
        val needs = askedSlot("set an alarm for 12")
        assertEquals("00:00", needs.intent.params["bare_time"])
        assertEquals("12", needs.intent.params["bare_spoken"])
    }

    @Test
    fun leadingZeroAndHundredHourReadAsTheExplicitClock() {
        assertEquals(
            regexParams("set an alarm for 6am")["time"],
            regexParams("set an alarm for oh six hundred")["time"],
        )
    }
}
