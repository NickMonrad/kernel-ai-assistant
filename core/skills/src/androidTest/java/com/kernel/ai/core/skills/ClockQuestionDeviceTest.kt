package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.slot.CancelClockQuestion
import com.kernel.ai.core.skills.slot.CancelClockStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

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
            "i dont need the alarm for 6am" to "ask_to_cancel alarm 6:00",
            "I don\u2019t need either alarm" to "ask_to_cancel alarm",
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

    /** #3421: the replies to "Shall I cancel it?" and "Which one should I cancel?". The step is the id that goes, or what else happens. */
    @Test
    fun repliesToTheQuestion() {
        val now = LocalDateTime.of(2027, 1, 7, 9, 0)
        fun item(id: String, hour: Int, label: String?) =
            CancelClockQuestion.Item(id, now.plusDays(1).withHour(hour).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), label, "s", clock = "%02d:00".format(Locale.ROOT, hour))
        val weekday = listOf(item("work", 6, null).copy(repeats = "every weekday"))
        fun timer(id: String, label: String?, seconds: Long) = CancelClockQuestion.Item(id, 0L, label, "s", seconds)
        val one = listOf(item("six", 6, null))
        val two = listOf(item("six", 6, null), item("gym", 7, "Gym"))
        val timers = listOf(timer("five", null, 300), timer("pasta", "pasta", 600))
        fun read(items: List<CancelClockQuestion.Item>, reply: String): String =
            when (val step = CancelClockQuestion.step(CancelClockQuestion.ask("cancel_alarm", items, "Q", "Q", now), reply, now) { false }) {
                is CancelClockStep.Chosen -> (if (CancelClockQuestion.SKIP in step.params) "skip " else "") + (step.params[CancelClockQuestion.ID] ?: "all")
                is CancelClockStep.Reask -> "again"
                is CancelClockStep.End -> "keeps"
                CancelClockStep.NotAnAnswer -> "new"
            }
        val expected = mapOf(
            one to mapOf(
                "Yes, cancel the 6 a.m. alarm." to "six", "yes i dont need it" to "six", "go on then" to "six", "yes cancel the 7am alarm" to "new",
                "no cancel it" to "again", "Okay. Thank you." to "again", "no I don\u2019t think so" to "keeps",
                "alright go on" to "six", "yes keep it" to "keeps", "sorry no" to "keeps",
            ),
            weekday to mapOf(
                "just cancel tomorrow\u2019s alarm" to "skip work", "yes but only tomorrow" to "skip work", "just cancel Monday\u2019s" to "keeps", "just this morning\u2019s" to "keeps",
                "yes for all days" to "work", "yes" to "work",
            ),
            two to mapOf("the gym one" to "gym", "seven" to "gym", "the 7am one tomorrow" to "gym", "half past six" to "again", "the 7.00 one" to "gym", "just the first one" to "six", "keep the gym one" to "again", "both" to "all"),
            timers to mapOf("the five minute timer" to "five", "the 10 minute pasta timer" to "pasta", "not the 5 minute one" to "again", "add 5 minutes" to "new"),
        )
        val asksToSkip = weekday.map { it.copy(isSkip = true) }
        val skips = mapOf("Yes, skip it." to "skip work", "skip it" to "skip work", "skip that" to "skip work", "don\u2019t skip it" to "keeps", "not just tomorrow" to "again", "no, delete it" to "again")
        assertEquals(skips, skips.keys.associateWith { read(asksToSkip, it) })
        for ((items, replies) in expected) assertEquals(replies, replies.keys.associateWith { read(items, it) })
    }

    @Test
    fun framesWithoutATime() {
        val expected = mapOf(
            "I didn\u2019t hear my alarm this morning" to FallThroughFrame.Statement,
            "my alarm didn\u2019t go off" to FallThroughFrame.Statement,
            "my wife\u2019s alarm went off" to FallThroughFrame.Statement,
            "I slept through my alarm again" to FallThroughFrame.Statement,
            "why didn\u2019t my alarm go off this morning" to FallThroughFrame.Question,
            "I don\u2019t need an alarm to wake up" to FallThroughFrame.Negation,
            "couldn\u2019t hear my alarm" to FallThroughFrame.Statement,
            // #3421: one of their own asks whether to cancel it.
            "I don\u2019t need my alarm tomorrow" to "ask_to_cancel",
            "the alarm is going off" to null,
            "my alarm didn\u2019t go off, set one for 7" to null,
            "my alarm didn\u2019t go off call mum" to null,
            "my alarm won\u2019t stop" to null,
        )
        assertEquals(expected, expected.keys.associateWith { phrase ->
            when (val route = router.route(phrase)) {
                is RouteResult.RegexMatch -> route.intent.intentName
                else -> (route as RouteResult.FallThrough).frame
            }
        })
    }

    @Test
    fun longMessage() {
        val long = "I have work, " + "the cat and the dog ".repeat(90) + "alarm for 6am"
        val start = System.nanoTime()
        AskedForClock.wantsNone(long)
        AskedForClock.frameWithoutTime("my alarm didn't go off" + " on time at all".repeat(30) + " x")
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
