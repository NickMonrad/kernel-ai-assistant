package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime

/** #3393, #3378: the patterns of [AlarmName] and [RequestReason] on Android ICU (#1968), and that a long message does not slow them down. */
@RunWith(AndroidJUnit4::class)
class AlarmNameDeviceTest {

    private val now = LocalDateTime.of(2027, 1, 1, 9, 0)
    private val router = QuickIntentRouter(clock = { now })

    private fun labelAndTime(phrase: String): String? =
        (router.route(phrase) as? RouteResult.RegexMatch)?.intent?.let { "${it.intentName} ${it.params["label"]} ${it.params["time"]}" }

    @Test
    fun names() {
        val expected = mapOf(
            "Set an alarm called Gym for 7am" to "set_alarm Gym 7:00",
            "set a gym alarm for 7am" to "set_alarm gym 7:00",
            "set gym alarm for 7am" to "set_alarm gym 7:00",
            "gym alarm for 7am" to "set_alarm gym 7:00",
            "set an alarm called Mum\u2019s birthday for 9am" to "set_alarm Mum\u2019s birthday 9:00",
            "set an alarm for 7am called t\u0101whiri" to "set_alarm t\u0101whiri 7:00",
            "set an early alarm for 5am" to "set_alarm null 5:00",
            "set another alarm for 7am" to "set_alarm null 7:00",
            // #3403
            "set an alarm for noon" to "set_alarm null 12:00",
            "set an alarm for midnight tonight" to "set_alarm null 0:00",
            "set an alarm for noon or 1pm" to "set_alarm null null",
            "set a 6am alarm for tomorrow" to "set_alarm null 6:00",
            "set a six thirty am alarm for tomorrow" to "set_alarm null 6:30",
            "set a 6am alarm for tomorrow called Gym" to "set_alarm Gym 6:00",
            "cancel my gym alarm" to "cancel_alarm gym null",
            "cancel the alarm called Gym" to "cancel_alarm Gym null",
            "turn my gym alarm off" to "cancel_alarm gym null",
            "cancel my noon alarm" to "cancel_alarm null 12:00",
            "cancel the alarm at midnight" to "cancel_alarm null 00:00",
            "cancel my alarm" to "cancel_alarm null null",
            "set an alarm for 6 am my boss will be annoyed if I\u2019m late" to "set_alarm null 6:00",
            "set an alarm for 6 am. My boss will be annoyed if I'm late" to "set_alarm null 6:00",
            "set an alarm for 6 am if it rains" to null,
            "set an alarm for 6am, I only need it if I'm working" to null,
            "set an alarm for 6am, it should only ring if it's raining" to null,
            "set a 6am alarm named gym for tomorrow" to "set_alarm gym 6:00",
            "set a 6am alarm for tomorrow to go to the gym" to "set_alarm go to the gym 6:00",
            "set a 5pm alarm for tomorrow\u2019s meeting" to "set_alarm meeting 17:00",
            "I'm sick cancel my work alarm" to "cancel_alarm work null",
            "cancel my gym alarm and my work alarm" to null,
            "cancel my usual work alarm" to "cancel_alarm usual work null",
            "set a fresh bread alarm for 7am" to "set_alarm fresh bread 7:00",
            "set an alarm called work for 7am and one called gym for 6pm" to null,
            "set an alarm for 6am, I want to be woken if it snows" to null,
            "cancel my upcoming alarm" to "cancel_alarm null null",
        )
        assertEquals(expected, expected.keys.associateWith(::labelAndTime))
    }

    @Test
    fun longMessages() {
        val messages = listOf(
            "set a " + "gym ".repeat(37) + "alarm", "set an alarm called " + "gym ".repeat(34), "alarm ".repeat(26), "set a gym alarm for 7 " + "and 7 ".repeat(23), "set an alarm for 7 called ".repeat(6),
            "cancel my " + "gym ".repeat(36) + "alarm", "turn " + "a ".repeat(70) + "alarm off", "cancel alarm for " + "a ".repeat(70),
            "set an alarm for 6 " + "my boss ".repeat(26) + "if", "a 6 i ".repeat(38) + " if x", "set ".repeat(40), "set an alarm for 7 " + "i am ".repeat(40) + " if ",
        )
        val start = System.nanoTime()
        for (message in messages) {
            AlarmName.route(message) { RouteResult.FallThrough(it) }
            AlarmName.ofCancel(message, now)
            RequestReason.requestIn(message)
            AlarmName.notTheNextOne(message, RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("cancel_alarm", emptyMap())), now)
        }
        val millis = (System.nanoTime() - start) / 1_000_000
        assertTrue("$millis ms", millis < 1_000)
    }
}
