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
        Row("reminder", "remind me to feed the cat", listOf("in 5"), "14:00", "T=17:00 D=today", "bare number after in"),
        Row("reminder", "remind me to feed the cat", listOf("later"), "14:00", "INVALID(Sorry, I didn't understand that time. What time should I remind you?)"),
        // Alarms.
        Row("alarm", "set alarm", listOf("in 20 minutes"), "14:00", "T=14:20 D=today", "relative"),
        Row("alarm", "set alarm", listOf("in an hour"), "14:00", "T=15:00 D=today", "relative"),
        Row("alarm", "set alarm", listOf("half an hour"), "14:00", "T=14:30 D=today", "relative"),
        Row("alarm", "set alarm", listOf("in an hour and a half"), "14:00", "T=15:30 D=today", "relative"),
        Row("alarm", "set alarm", listOf("twenty minutes from now"), "14:00", "T=14:20 D=today", "relative"),
        Row("alarm", "set alarm", listOf("in 20 minutes"), "23:50", "T=00:10 D=tomorrow", "crosses midnight"),
        Row("alarm", "set alarm", listOf("20"), "14:00", "T=20 D=today"),
        Row("alarm", "set alarm", listOf("at 20"), "14:00", "T=20 D=today"),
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
        Row("timer", "set a timer", listOf("in 5"), "14:00", "INVALID(Sorry, I didn't understand that duration. How long should the timer be?)"),
        Row("timer", "set a timer", listOf("forty five seconds"), "14:00", "INVALID(Sorry, I didn't understand that duration. How long should the timer be?)"),
        Row("reminder", "remind me to feed the cat", listOf("in 20 minutes please"), "14:00", "T=14:20 D=today", "polite"),
        Row("reminder", "remind me to feed the cat", listOf("in 20 minutes, please"), "14:00", "T=14:20 D=today", "polite"),
        Row("alarm", "set alarm", listOf("in an hour please"), "14:00", "T=15:00 D=today", "polite"),
        Row("timer", "set a timer", listOf("half an hour please"), "14:00", "S=1800", "polite"),
        Row("timer", "set a timer", listOf("half an hour, thanks"), "14:00", "S=1800", "polite"),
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
            is SlotFillResult.InvalidSlot -> "INVALID(${r.request.missingSlot.promptTemplate})"
            is SlotFillResult.Cancelled -> "CANCELLED"
            SlotFillResult.Abandoned -> "ABANDONED"
            null -> "NO_REPLY"
        }
    }

    private fun canonicalTime(raw: String?): String =
        raw?.let { resolveTime(it)?.let(LocalTime::toString) ?: it } ?: "-"

    private fun canonicalDay(raw: String?): String = if (raw == null || raw == "today" || raw == "tonight") "today" else raw

    /** The expected outcome of a row: the value it names, or for a "keep" row, the value recorded before the change. */
    private fun wantFor(row: Row): String? = row.want.takeIf { it != "keep" }

    @Test
    fun `relative and clock answers to reminder, alarm and timer questions`() {
        val outcomes = rows.map { row -> row to outcome(row, row.clock) }
        val lines = outcomes.map { (row, got) ->
            val want = wantFor(row)
            val status = when {
                want == null -> "KEEP"
                got == want -> "PASS"
                else -> "FAIL"
            }
            listOf(row.kind, row.opener, row.replies.joinToString(" | "), row.clock, row.note, got, want ?: "(keep: today's value)", status)
                .joinToString("\t")
        }
        File("build/reports").mkdirs()
        File("build/reports/relative-time-answers.tsv").writeText(
            (listOf("kind\topener\treplies\tclock\tnote\tgot\twant\tstatus") + lines).joinToString("\n") + "\n",
        )
        val failures = outcomes.mapNotNull { (row, got) ->
            val want = wantFor(row) ?: return@mapNotNull null
            if (got == want) null else "${row.kind} '${row.replies.joinToString(" | ")}' at ${row.clock}: got $got, want $want"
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
