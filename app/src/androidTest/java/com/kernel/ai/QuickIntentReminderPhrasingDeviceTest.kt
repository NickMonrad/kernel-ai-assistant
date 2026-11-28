package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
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
}
