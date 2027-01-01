package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime

/** #3326, #3199: the patterns of [AlarmChange] on Android ICU (#1968), and that a long message does not slow them down. */
@RunWith(AndroidJUnit4::class)
class AlarmChangeDeviceTest {

    private val now = LocalDateTime.of(2027, 1, 1, 9, 0)

    @Test
    fun changes() {
        val expected = mapOf(
            "move my 6am alarm to 8" to mapOf("old_time" to "6:00", "new_bare_time" to "08:00"),
            "change that alarm to eleven" to mapOf("last" to "true", "new_bare_time" to "11:00"),
            "push back my alarm to 8am" to mapOf("time" to "8:00"),
            "change my alarm called gym to 7am" to mapOf("label" to "gym", "time" to "7:00"),
            "move tomorrow\u2019s alarm to 9am" to mapOf("old_day" to "tomorrow", "time" to "9:00"),
            "make my alarm half an hour later" to emptyMap(),
            "cancel my 6am alarm and set one for 8am" to mapOf("old_time" to "6:00", "time" to "8:00", "replace" to "true"),
            "push my alarm back 15" to emptyMap(),
            "delay my alarm by twenty five" to emptyMap(),
            "set my alarm for 8" to null,
            "change my alarm sound" to null,
        )
        assertEquals(expected, expected.keys.associateWith { AlarmChange.read(it, now) })
        assertEquals(mapOf("new_bare_time" to "08:00", "last" to "true"), AlarmChange.readFollowUp("no, make that 8 instead", now))
        assertTrue(AlarmChange.saysAlarmIsSet("Moved your 6:00 am alarm to 8:00 am."))
        assertTrue(AlarmChange.asksForChange("could you shift the alarm a touch, say 8am"))
        assertFalse(AlarmChange.asksForChange("I need to move my car in the morning, set an alarm for 8am"))
        assertFalse(AlarmChange.asksForChange("I have to move house tomorrow, so turn off my alarm"))
        assertEquals(mapOf("last" to "true"), AlarmChange.readFollowUp("push it back 15", now))
        assertFalse(AlarmChange.mayModelChange("don\u2019t change my alarm", null))
    }

    @Test
    fun longMessages() {
        val messages = listOf("no, ".repeat(39) + "make", "change my " + "gym ".repeat(36) + "alarm", "move ".repeat(400), "cancel my " + "a ".repeat(60) + "alarm and set", "set ".repeat(250), "shift it " + "twenty ".repeat(20))
        val start = System.nanoTime()
        for (message in messages) {
            AlarmChange.read(message, now)
            AlarmChange.readFollowUp(message, now)
            AlarmChange.asksForChange(message)
            AlarmChange.mayModelChange(message, null)
        }
        val millis = (System.nanoTime() - start) / 1_000_000
        assertTrue("took $millis ms", millis < 500)
    }
}
