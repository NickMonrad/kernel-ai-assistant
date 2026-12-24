package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.natives.resolveTime
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * #2982: a slot answer that is a relative time or a length ("in 20 minutes", "half an hour") is read as that time or
 * length, for reminders, alarms and timers. Each row starts the real question with [QuickIntentRouter] and answers it
 * through [SlotFillerManager] with the real validators, at a fixed clock. Rows with no relative words are clock and
 * bare-number answers: their expected values are the outcomes recorded before the fix, and they must not change.
 *
 * The outcome of every row is written to `build/reports/relative-time-answers.tsv` (before and after in the PR body).
 */
class RelativeTimeAnswerTableTest {

    private val day: LocalDate = LocalDate.of(2026, 11, 27)

    private data class Row(
        val kind: String,
        val opener: String,
        val replies: List<String>,
        val clock: String,
        val want: String,
        val note: String = "",
    )

    private val rows = listOf(
        // Reminders: a relative answer is the clock it reads at now plus the amount.
        Row("reminder", "remind me to feed the cat", listOf("in 20 minutes"), "14:00", "T=14:20 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("in 20 mins"), "14:00", "T=14:20 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("in an hour"), "14:00", "T=15:00 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("in 1 hour"), "14:00", "T=15:00 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("in an hour and a half"), "14:00", "T=15:30 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("half an hour"), "14:00", "T=14:30 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("in half an hour"), "14:00", "T=14:30 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("quarter of an hour"), "14:00", "T=14:15 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("in a quarter of an hour"), "14:00", "T=14:15 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("twenty minutes from now"), "14:00", "T=14:20 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("in twenty minutes"), "14:00", "T=14:20 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("in twenty five minutes"), "14:00", "T=14:25 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("in forty-five minutes"), "14:00", "T=14:45 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("in 90 minutes"), "14:00", "T=15:30 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("in 2 hours"), "14:00", "T=16:00 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("20 minutes"), "14:00", "T=14:20 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("an hour"), "14:00", "T=15:00 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("in 20 minutes"), "06:30", "T=06:50 D=today", "relative"),
        Row("reminder", "remind me to feed the cat", listOf("in 20 minutes"), "23:50", "T=00:10 D=tomorrow", "crosses midnight"),
        Row("reminder", "remind me to feed the cat", listOf("in an hour"), "23:30", "T=00:30 D=tomorrow", "crosses midnight"),
        Row("reminder", "remind me to feed the cat", listOf("half an hour"), "23:45", "T=00:15 D=tomorrow", "crosses midnight"),
        Row("reminder", "remind me to feed the cat", listOf("twenty minutes from now"), "23:50", "T=00:10 D=tomorrow", "crosses midnight"),
        Row("reminder", "remind me to feed the cat", listOf("in an hour and a half"), "23:30", "T=01:00 D=tomorrow", "crosses midnight"),
        // Reminders: clock answers keep their meaning.
        Row("reminder", "remind me to feed the cat", listOf("20"), "14:00", "T=20:00 D=today"),
        Row("reminder", "remind me to feed the cat", listOf("at 20"), "14:00", "T=20:00 D=today"),
        Row("reminder", "remind me to feed the cat", listOf("20:00"), "14:00", "T=20:00 D=today"),
        Row("reminder", "remind me to feed the cat", listOf("8"), "14:00", "T=08:00 D=tomorrow", "am/pm question"),
        Row("reminder", "remind me to feed the cat", listOf("8", "evening"), "14:00", "T=08:00 D=tomorrow", "after am/pm"),
        Row("reminder", "remind me to feed the cat", listOf("half past 8"), "14:00", "T=08:30 D=tomorrow"),
        Row("reminder", "remind me to feed the cat", listOf("tomorrow at 9"), "14:00", "T=09:00 D=tomorrow"),
        Row("reminder", "remind me to feed the cat", listOf("9 pm"), "14:00", "T=21:00 D=today"),
        Row("reminder", "remind me to feed the cat", listOf("5pm"), "14:00", "T=17:00 D=today"),
        Row("reminder", "remind me to feed the cat", listOf("8 am"), "14:00", "T=08:00 D=today"),
        Row("reminder", "remind me to feed the cat", listOf("in 5"), "14:00", "INVALID", "bare number after in"),
        Row("reminder", "remind me to feed the cat", listOf("later"), "14:00", "INVALID"),
        // Alarms.
        Row("alarm", "set alarm", listOf("in 20 minutes"), "14:00", "T=14:20 D=today", "relative"),
        Row("alarm", "set alarm", listOf("in an hour"), "14:00", "T=15:00 D=today", "relative"),
        Row("alarm", "set alarm", listOf("half an hour"), "14:00", "T=14:30 D=today", "relative"),
        Row("alarm", "set alarm", listOf("in an hour and a half"), "14:00", "T=15:30 D=today", "relative"),
        Row("alarm", "set alarm", listOf("twenty minutes from now"), "14:00", "T=14:20 D=today", "relative"),
        Row("alarm", "set alarm", listOf("in 20 minutes"), "23:50", "T=00:10 D=tomorrow", "crosses midnight"),
        Row("alarm", "set alarm", listOf("20"), "14:00", "T=20:00 D=today", "bare 24-hour hour (#2993)"),
        Row("alarm", "set alarm", listOf("at 20"), "14:00", "T=20:00 D=today", "bare 24-hour hour (#2993)"),
        Row("alarm", "set alarm", listOf("7pm"), "14:00", "T=19:00 D=today"),
        Row("alarm", "set alarm", listOf("8"), "14:00", "ASK(Morning or evening?)", "am/pm question"),
        Row("alarm", "set alarm", listOf("tomorrow at 9"), "14:00", "ASK(Morning or evening?)"),
        // Timers: a relative answer is a length of that many minutes.
        Row("timer", "set a timer", listOf("half an hour"), "14:00", "S=1800", "length"),
        Row("timer", "set a timer", listOf("quarter of an hour"), "14:00", "S=900", "length"),
        Row("timer", "set a timer", listOf("an hour and a half"), "14:00", "S=5400", "length"),
        Row("timer", "set a timer", listOf("in 20 minutes"), "14:00", "S=1200", "length"),
        Row("timer", "set a timer", listOf("in an hour"), "14:00", "S=3600", "length"),
        Row("timer", "set a timer", listOf("twenty minutes from now"), "14:00", "S=1200", "length"),
        Row("timer", "set a timer", listOf("twenty minutes"), "14:00", "S=1200"),
        Row("timer", "set a timer", listOf("an hour"), "14:00", "S=3600"),
        Row("timer", "set a timer", listOf("ten minutes"), "14:00", "S=600"),
        Row("timer", "set a timer", listOf("5 minutes"), "14:00", "S=300"),
        Row("timer", "set a timer", listOf("in 5"), "14:00", "INVALID"),
        Row("timer", "set a timer", listOf("forty five seconds"), "14:00", "INVALID"),
        Row("reminder", "remind me to feed the cat", listOf("in 20 minutes please"), "14:00", "T=14:20 D=today", "polite"),
        Row("reminder", "remind me to feed the cat", listOf("in 20 minutes, please"), "14:00", "T=14:20 D=today", "polite"),
        Row("alarm", "set alarm", listOf("in an hour please"), "14:00", "T=15:00 D=today", "polite"),
        Row("timer", "set a timer", listOf("half an hour please"), "14:00", "S=1800", "polite"),
        Row("timer", "set a timer", listOf("half an hour, thanks"), "14:00", "S=1800", "polite"),
        // #2982 review: lengths and relative words the parser reads, and lengths it must refuse (never a clock).
        Row("reminder", "remind me to feed the cat", listOf("in about 20 minutes"), "14:00", "T=14:20 D=today", "about"),
        Row("reminder", "remind me to feed the cat", listOf("in 20 minutes or so"), "14:00", "T=14:20 D=today", "or so"),
        Row("reminder", "remind me to feed the cat", listOf("after 20 minutes"), "14:00", "T=14:20 D=today", "after"),
        Row("reminder", "remind me to feed the cat", listOf("20 minutes before 5"), "14:00", "INVALID", "refused"),
        Row("reminder", "remind me to feed the cat", listOf("20 minutes' time"), "14:00", "T=14:20 D=today", "time"),
        Row("reminder", "remind me to feed the cat", listOf("in 1 hour 20 minutes"), "14:00", "T=15:20 D=today", "h m"),
        Row("reminder", "remind me to feed the cat", listOf("2 hours 30 minutes"), "14:00", "T=16:30 D=today", "h m"),
        Row("reminder", "remind me to feed the cat", listOf("in an hour and ten minutes"), "14:00", "T=15:10 D=today", "h and m"),
        Row("reminder", "remind me to feed the cat", listOf("in 2.5 hours"), "14:00", "T=16:30 D=today", "decimal"),
        Row("reminder", "remind me to feed the cat", listOf("in 2 days"), "14:00", "INVALID", "refused"),
        Row("reminder", "remind me to feed the cat", listOf("in 10 seconds"), "14:00", "INVALID", "refused"),
        Row("reminder", "remind me to feed the cat", listOf("in 20m"), "14:00", "INVALID", "refused"),
        Row("reminder", "remind me to feed the cat", listOf("one and a half hours"), "14:00", "T=15:30 D=today", "and a half"),
        Row("reminder", "remind me to feed the cat", listOf("in three quarters of an hour"), "14:00", "T=14:45 D=today", "quarters"),
        Row("reminder", "remind me to feed the cat", listOf("a ten minutes"), "14:00", "INVALID", "not a count"),
        Row("reminder", "remind me to feed the cat", listOf("ten fifteen minutes"), "14:00", "INVALID", "not a count"),
        Row("reminder", "remind me to feed the cat", listOf("in one twenty minutes"), "14:00", "INVALID", "not a count"),
        Row("reminder", "remind me to feed the cat", listOf("in 71582789 hours"), "14:00", "INVALID", "overflow"),
        Row("reminder", "remind me to feed the cat", listOf("in 10"), "14:00", "INVALID", "bare number after in"),
        Row("reminder", "remind me to feed the cat", listOf("in 20"), "14:00", "INVALID", "bare number after in"),
        Row("reminder", "remind me to feed the cat", listOf("in 0 minutes"), "14:00", "INVALID", "zero"),
        Row("reminder", "remind me to feed the cat", listOf("in 1 minute"), "14:00", "T=14:01 D=today", "one minute"),
        Row("reminder", "remind me to feed the cat", listOf("in 20 minutes"), "23:30", "T=23:50 D=today", "23:30"),
        Row("reminder", "remind me to feed the cat", listOf("in 2 hours"), "23:30", "T=01:30 D=tomorrow", "crosses midnight"),
        Row("reminder", "remind me to feed the cat", listOf("in about 20 minutes"), "23:50", "T=00:10 D=tomorrow", "crosses midnight"),
        Row("reminder", "remind me to feed the cat", listOf("1900 hours"), "14:00", "T=19:00 D=today", "exempt military hours"),
        Row("reminder", "remind me to feed the cat", listOf("half five"), "14:00", "T=17:30 D=today", "half five reads 17:30"),
        Row("alarm", "set alarm", listOf("half five"), "14:00", "ASK(Morning or evening?)", "bare hour is asked"),
        Row("reminder", "remind me tomorrow to feed the cat", listOf("half an hour"), "14:00", "INVALID", "a day is already set"),
        Row("reminder", "remind me tomorrow to feed the cat", listOf("in 20 minutes"), "14:00", "INVALID", "a day is already set"),
        Row("alarm", "set alarm", listOf("in about 20 minutes"), "14:00", "T=14:20 D=today", "about"),
        Row("alarm", "set alarm", listOf("in 1 hour 20 minutes"), "14:00", "T=15:20 D=today", "h m"),
        Row("alarm", "set alarm", listOf("in 2 days"), "14:00", "INVALID", "refused"),
        Row("alarm", "set alarm", listOf("in 5"), "14:00", "INVALID", "bare number after in"),
        Row("alarm", "set alarm", listOf("20 minutes before 5"), "14:00", "INVALID", "refused"),
        Row("alarm", "set alarm", listOf("in 20m"), "14:00", "INVALID", "refused"),
        Row("timer", "set a timer", listOf("in 20 minutes or so"), "14:00", "S=1200", "or so"),
        Row("timer", "set a timer", listOf("in 10 seconds"), "14:00", "INVALID", "timer keeps its own reading"),
        // Round 2 (#2982 review): lengths with an hour and minutes are asked again; 24-hour times keep working as on dev.
        Row("reminder", "remind me to feed the cat", listOf("1h30"), "14:00", "INVALID", "length with h30"),
        Row("reminder", "remind me to feed the cat", listOf("8h30"), "14:00", "INVALID", "length with h30"),
        Row("reminder", "remind me to feed the cat", listOf("5 from now"), "14:00", "INVALID", "no amount with from now"),
        Row("reminder", "remind me to feed the cat", listOf("at 1900 hours"), "14:00", "T=19:00 D=today", "24-hour kept"),
        Row("reminder", "remind me to feed the cat", listOf("1900 hrs"), "14:00", "T=19:00 D=today", "24-hour kept"),
        Row("reminder", "remind me to feed the cat", listOf("0700 hrs"), "14:00", "T=07:00 D=today", "24-hour kept; dev reads today"),
        Row("reminder", "remind me to feed the cat", listOf("19:00 hours"), "14:00", "T=19:00 D=today", "24-hour kept"),
        Row("reminder", "remind me to feed the cat", listOf("nineteen hundred hours"), "14:00", "T=19:00 D=today", "24-hour kept"),
        Row("alarm", "set alarm", listOf("at 1900 hours"), "14:00", "T=1900 hours D=today", "stored raw on dev too (pre-existing)"),
        Row("alarm", "set alarm", listOf("1h30"), "14:00", "INVALID", "dev asks Morning or evening"),
        Row("reminder", "remind me to feed the cat", listOf("in 24 hours"), "14:00", "T=14:00 D=tomorrow", "a full day, tomorrow"),
    )

    private fun now(clock: String): LocalDateTime {
        val (hour, minute) = clock.split(":").map { it.toInt() }
        return day.atTime(hour, minute)
    }

    /** One canonical outcome for a row, from the real router's question and the real slot filler. */
    private fun outcome(row: Row, clock: String): String {
        val at = now(clock)
        val route = QuickIntentRouter(clock = { at }).route(row.opener)
        val needs = route as? QuickIntentRouter.RouteResult.NeedsSlot
            ?: return "NOT_A_SLOT(${route::class.simpleName})"
        val manager = SlotFillerManager(IntentContractRegistry())
        val id = "row"
        manager.startSlotFill(id, PendingSlotRequest(needs.intent.intentName, needs.intent.params, needs.missingSlot))
        var result: SlotFillResult? = null
        for (reply in row.replies) {
            result = manager.onUserReply(id, reply, now = at)
            if (result !is SlotFillResult.NeedsMore && result !is SlotFillResult.InvalidSlot) break
        }
        return when (val r = result) {
            is SlotFillResult.Completed -> if (row.kind == "timer") {
                "S=${r.params["duration_seconds"]}"
            } else {
                "T=${canonicalTime(r.params["time"])} D=${canonicalDay(r.params["day"])}"
            }
            is SlotFillResult.NeedsMore -> "ASK(${r.request.missingSlot.promptTemplate})"
            is SlotFillResult.InvalidSlot -> "INVALID"
            is SlotFillResult.Cancelled -> "CANCELLED"
            SlotFillResult.Abandoned -> "ABANDONED"
            null -> "NO_REPLY"
        }
    }

    private fun canonicalTime(raw: String?): String =
        raw?.let { resolveTime(it)?.let(LocalTime::toString) ?: it } ?: "-"

    private fun canonicalDay(raw: String?): String = if (raw == null || raw == "today" || raw == "tonight") "today" else raw


    @Test
    fun `relative and clock answers to reminder, alarm and timer questions`() {
        val outcomes = rows.map { row -> row to outcome(row, row.clock) }
        val lines = outcomes.map { (row, got) ->
            val status = if (got == row.want) "PASS" else "FAIL"
            listOf(row.kind, row.opener, row.replies.joinToString(" | "), row.clock, row.note, got, row.want, status)
                .joinToString("\t")
        }
        File("build/reports").mkdirs()
        File("build/reports/relative-time-answers.tsv").writeText(
            (listOf("kind\topener\treplies\tclock\tnote\tgot\twant\tstatus") + lines).joinToString("\n") + "\n",
        )
        val failures = outcomes.mapNotNull { (row, got) ->
            if (got == row.want) null else "${row.kind} '${row.replies.joinToString(" | ")}' at ${row.clock}: got $got, want ${row.want}"
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun `remind me in 20 minutes in a full sentence still reads the relative time`() {
        val route = QuickIntentRouter(clock = { now("14:00") }).route("remind me in 20 minutes to feed the cat")
        val intent = (route as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("T=14:20 D=today", "T=${canonicalTime(intent.params["time"])} D=${canonicalDay(intent.params["day"])}")
    }
}
