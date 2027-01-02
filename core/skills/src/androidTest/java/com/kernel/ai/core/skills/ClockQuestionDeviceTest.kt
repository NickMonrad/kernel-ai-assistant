package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.slot.CancelClockQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime

/** #3416, #2658, #3195, #3421: the patterns of [ClockQuestion], [ClockRefusal] and [AskedForClock] on Android ICU (#1968), and that a long message does not slow them down. */
@RunWith(AndroidJUnit4::class)
class ClockQuestionDeviceTest {

    private val router = QuickIntentRouter(clock = { LocalDateTime.of(2027, 1, 7, 9, 0) })

    private fun show(phrase: String): String? = (router.route(phrase) as? RouteResult.RegexMatch)?.intent?.let { intent ->
        (listOf(intent.intentName) + SHOWN.mapNotNull { key -> intent.params[key] }).joinToString(" ")
    }

    @Test
    fun routes() {
        val expected = mapOf(
            "What alarms do I have?" to "list_alarms",
            "What alarms do I have tomorrow?" to "list_alarms tomorrow",
            "When\u2019s my next alarm?" to "list_alarms true",
            "how long until my alarm goes off" to "list_alarms true",
            "Did I set an alarm for 6am?" to "list_alarms yes_no 6:00",
            "check if I\u2019ve got an alarm for 6am" to "list_alarms yes_no 6:00",
            "is my alarm for 6am on" to "list_alarms yes_no 6:00",
            "do I have an alarm called t\u0101whiri" to "list_alarms yes_no t\u0101whiri",
            "Is my timer still running?" to "get_timer_remaining yes_no",
            "How long on the egg timer?" to "get_timer_remaining egg",
            "did I set a timer for 10 minutes" to "get_timer_remaining yes_no 600",
            "what timers are on?" to "list_timers",
            "I don\u2019t need an alarm for 6am" to "ask_to_cancel alarm 6:00",
            "my alarm for 6am didn\u2019t go off" to null,
            "how do I set an alarm for 6am" to null,
            "do I have a smoke alarm" to null,
            "do I have an alarm for the 15th" to null,
            "no I don\u2019t want an alarm for 6am" to "ask_to_cancel alarm 6:00",
            "don\u2019t worry about the alarm for 6am" to "ask_to_cancel alarm 6:00",
            "nah I\u2019m good I don\u2019t need an alarm for 7am" to "ask_to_cancel alarm 7:00",
            "I said don\u2019t set an alarm for 7am" to null,
            "my alarm for 6am isn\u2019t working" to null,
            "don\u2019t bother with the timer set an alarm for 6am" to "set_alarm 6:00",
            "nah don\u2019t need an alarm for 6am" to "ask_to_cancel alarm 6:00",
            "it\u2019s the weekend I don\u2019t need my alarm" to "ask_to_cancel alarm",
            "I don\u2019t need a timer for the pasta" to "ask_to_cancel timer pasta",
            "I don\u2019t need the alarm I set for 6am, I\u2019m on holiday" to "ask_to_cancel alarm 6:00",
            "I don\u2019t need an alarm to wake up" to null,
            "I don\u2019t need an alarm for 6am, set one for 7" to null,
            "how come my alarm for 6am didn\u2019t go off" to null,
            "I wonder if I set an alarm for 6am" to null,
            "check I have an alarm for 6am" to "list_alarms yes_no 6:00",
            "do I have an alarm for my flight tomorrow" to "list_alarms yes_no tomorrow flight",
            "do I have an alarm for the weekend" to "list_alarms yes_no weekend",
            "shall I set an alarm for 6am" to "set_alarm 6:00",
            "my last alarm didn\u2019t go off set an alarm for 6am" to "set_alarm 6:00",
            "no gym tomorrow alarm for 6am" to "set_alarm 6:00",
            "alarm for 6am" to "set_alarm 6:00",
            "let\u2019s set an alarm for 6am" to "set_alarm 6:00",
            "I have work tomorrow I need an alarm for 6am" to "set_alarm 6:00",
            "Mum needs an alarm for 6am" to "set_alarm 6:00",
            "alarm for 6am because I have a flight" to "set_alarm 6:00",
            "chicken\u2019s in the oven, 10 minute timer" to "set_timer 600",
        )
        assertEquals(expected, expected.keys.associateWith(::show))
    }

    @Test
    fun longMessage() {
        val long = "I have work, " + "the cat and the dog ".repeat(90) + "alarm for 6am"
        val start = System.nanoTime()
        AskedForClock.wantsNone(long)
        ClockQuestion.read(long, LocalDateTime.of(2027, 1, 7, 9, 0))
        ClockRefusal.read(long, LocalDateTime.of(2027, 1, 7, 9, 0))
        ClockRefusal.read(("no no no thanks ok " + "I don\u2019t need ".repeat(8)).take(150) + " alarm", LocalDateTime.of(2027, 1, 7, 9, 0))
        CancelClockQuestion.isClear("yes yes ok ".repeat(200) + "but")
        assertTrue(System.nanoTime() - start < 2_000_000_000)
    }

    private companion object {
        val SHOWN = listOf("kind", "ask", "next", "old_day", "old_time", "label", "name", "duration_seconds", "time")
    }
}
