package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotFillResult
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotSpec
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * #2982 review: a reminder time answer spoken on the voice path, after [VoiceCommandNormalizer], gives the same result as
 * the same answer typed. Each answer is run at 14:00 and at 23:30 on a fixed day. "INVALID" means the answer is refused and
 * asked again, never read as a clock.
 */
class RelativeTimeVoiceAnswerTest {

    private val day: LocalDate = LocalDate.of(2026, 11, 27)

    @BeforeEach
    fun mockLog() {
        // The reminder validator logs an unreadable time; the JVM has no android.util.Log.
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.d(any<String>(), any<String>()) } returns 0
    }

    @AfterEach
    fun unmockLog() {
        unmockkStatic(Log::class)
    }

    private fun outcome(answer: String, clock: String): String {
        val (hour, minute) = clock.split(":").map { it.toInt() }
        val now: LocalDateTime = day.atTime(hour, minute)
        val manager = SlotFillerManager(IntentContractRegistry())
        manager.startSlotFill(
            "v",
            PendingSlotRequest("add_reminder", mapOf("item" to "feed the cat"), SlotSpec("time", "What time should I remind you?")),
        )
        return when (val result = manager.onUserReply("v", answer, now = now)) {
            is SlotFillResult.Completed -> "T=${result.params["time"]?.padStart(5, '0')} D=${result.params["day"] ?: "today"}"
            is SlotFillResult.InvalidSlot -> "INVALID"
            else -> result::class.simpleName ?: "OTHER"
        }
    }

    /** Voice answer, normalised as the voice path does, and the typed answer; both must give [want]. */
    private fun assertAnswer(spoken: String, clock: String, want: String) {
        assertEquals(want, outcome(VoiceCommandNormalizer.normalize(spoken), clock), "voice \"$spoken\" at $clock")
        assertEquals(want, outcome(spoken, clock), "typed \"$spoken\" at $clock")
    }

    @Test
    fun `spoken lengths and relative words at 14 00`() {
        assertAnswer("one and a half hours", "14:00", "T=15:30 D=today")
        assertAnswer("in three quarters of an hour", "14:00", "T=14:45 D=today")
        assertAnswer("in an hour and ten minutes", "14:00", "T=15:10 D=today")
        assertAnswer("in two hours and thirty minutes", "14:00", "T=16:30 D=today")
        assertAnswer("in 20 minutes", "14:00", "T=14:20 D=today")
        assertAnswer("in twenty minutes", "14:00", "T=14:20 D=today")
        assertAnswer("after twenty minutes", "14:00", "T=14:20 D=today")
    }

    @Test
    fun `spoken 24-hour times and unreadable hour-minute lengths at 14 00 (#2982 review)`() {
        // 24-hour times keep working as on dev, by voice and typed (the table test pins the typed answers).
        assertAnswer("at nineteen hundred hours", "14:00", "T=19:00 D=today")
        assertAnswer("1900 hrs", "14:00", "T=19:00 D=today")
        // Hour-and-minute shorthand is a length the parser does not read: asked again.
        assertAnswer("1h30", "14:00", "INVALID")
        assertAnswer("in 5 from now", "14:00", "INVALID")
    }

    @Test
    fun `spoken half five answers read as half past at 14 00 (#2997)`() {
        assertAnswer("half five tomorrow", "14:00", "T=17:30 D=tomorrow")
        assertAnswer("half five this arvo", "14:00", "T=17:30 D=today")
        // A morning time already past at 14:00 is today, as the digits "5:30 in the morning" are read (existing rule).
        assertEquals("T=05:30 D=today", outcome("5:30 in the morning", "14:00"))
        assertAnswer("half five in the morning", "14:00", "T=05:30 D=today")
        assertAnswer("half five o'clock", "14:00", "T=17:30 D=today")
    }

    @Test
    fun `spoken lengths it must refuse at 14 00`() {
        assertAnswer("in one twenty minutes", "14:00", "INVALID")
        assertAnswer("a ten minutes", "14:00", "INVALID")
        assertAnswer("ten fifteen minutes", "14:00", "INVALID")
        assertAnswer("in 10 seconds", "14:00", "INVALID")
        assertAnswer("in 2 days", "14:00", "INVALID")
        assertAnswer("in 5", "14:00", "INVALID")
    }

    @Test
    fun `spoken relative answers at 23 30 cross midnight`() {
        assertAnswer("in twenty minutes", "23:30", "T=23:50 D=today")
        assertAnswer("in two hours", "23:30", "T=01:30 D=tomorrow")
    }

    private fun dayShown(answer: String): String =
        if (answer.contains("tonight", ignoreCase = true)) "(handler)" else "today"

    /** An alarm answer through the real slot filler: the time the alarm would be set to, and its day ("today" by default). */
    private fun alarmOutcome(answer: String, clock: String): String {
        val (hour, minute) = clock.split(":").map { it.toInt() }
        val now: LocalDateTime = day.atTime(hour, minute)
        val manager = SlotFillerManager(IntentContractRegistry())
        manager.startSlotFill("alarm", PendingSlotRequest("set_alarm", emptyMap(), SlotSpec("time", "What time?")))
        return when (val result = manager.onUserReply("alarm", answer, now = now)) {
            // Round 2: an am time tonight stores no day; the handler decides (today if still ahead, else tomorrow).
            is SlotFillResult.Completed -> "T=${result.params["time"]} D=${result.params["day"] ?: dayShown(answer)}"
            is SlotFillResult.NeedsMore -> "ASK(${result.request.missingSlot.name})"
            is SlotFillResult.InvalidSlot -> "INVALID"
            else -> result::class.simpleName ?: "OTHER"
        }
    }

    /**
     * #3003 review: the whole-clock rule reads every reply that is a clock phrase, typed and by voice, and refuses the rest.
     * Records each answer at 14:00 and 23:30 to build/reports/whole-clock-table.tsv (the outcome, typed and voice).
     */
    @Test
    fun `whole-clock answers are read or refused, typed and by voice, at 14 00 and 23 30`() {
        val answers = listOf(
            "7 a.m.", "at 7 p.m.", "7.30am", "18.30", "set an alarm for 7am", "set alarm for 6:30 am", "set an alarm for 7",
            "wake me up at 7", "ten past seven", "five to eight", "twenty past six", "twenty to seven", "10 to 8",
            "a quarter to 8", "7 30", "6 45", "7.30", "7ish", "seven thirty", "six forty five", "seven oh five",
            "7 in the morning", "seven thirty in the morning", "half past 7 in the morning", "7 in the evening",
            "8 at night", "5:30 in the arvo", "5 past 7 am", "20 past 6 pm", "6 45 am", "18 30", "tomorrow, 7am",
            "7am, please", "um, 8pm", "yes 7am", "ok 7am", "let's say 7am", "I'd like 7am", "set it for 7am",
            "at about 7am", "7am thank you", "this friday at 8pm", "7am on mon", "sunday morning at 8",
            "tomorrow arvo at 4", "7am for work", "7am for gym",
            "tonight at 12:30", "12 tonight", "set an alarm for 12 tonight", "9pm tonight", "tonight 9pm",
            "7 p.m. tonight", "20 tonight", "1am tonight", "12:30am tonight", "noon tomorrow", "tomorrow at noon",
            "midnight tonight", "midnight tomorrow",
            "cancel the 8pm one", "cancel 20", "stop, 8pm", "never mind, 8pm", "8pm on the 3rd", "not 8", "8 or 9",
            "20 percent", "quarter past", "8pm every friday", "text mum at 5pm", "20 march at 5pm",
        )
        val asks = setOf(
            "set an alarm for 7", "wake me up at 7", "ten past seven", "five to eight", "twenty past six", "twenty to seven",
            "10 to 8", "a quarter to 8", "7 30", "6 45", "7.30", "7ish", "seven thirty", "six forty five", "seven oh five",
        )
        val refused = setOf(
            "8pm on the 3rd", "not 8", "8 or 9", "20 percent", "quarter past", "8pm every friday", "text mum at 5pm",
            "20 march at 5pm",
        )
        val cancelled = setOf("cancel the 8pm one", "cancel 20", "stop, 8pm", "never mind, 8pm")
        val report = mutableListOf("answer\tclock\ttyped\tvoice")
        val failures = mutableListOf<String>()
        for (clock in listOf("14:00", "23:30", "00:30")) for (answer in answers) {
            val typed = alarmOutcome(answer, clock)
            val voice = alarmOutcome(VoiceCommandNormalizer.normalize(answer), clock)
            report += listOf(answer, clock, typed, voice).joinToString("\t")
            if (typed != voice) failures += "'$answer' at $clock: typed $typed, voice $voice"
            val want = when (answer) {
                in asks -> "ASK(time_of_day)"
                in refused -> "INVALID"
                in cancelled -> "Cancelled"
                else -> "T="
            }
            val ok = if (want == "T=") typed.startsWith("T=") else typed == want
            if (!ok) failures += "'$answer' at $clock: got $typed, want $want"
        }
        java.io.File("build/reports").mkdirs()
        java.io.File("build/reports/whole-clock-table.tsv").writeText(report.joinToString("\n") + "\n")
        assertEquals(emptyList<String>(), failures)
    }

    /**
     * #2998 table, through the voice normaliser and typed, at 14:00 and 23:30 (#2998). Answers that were read before must
     * not change, so the second group is pinned to its earlier result.
     */
    @Test
    fun `alarm answers the chat and Quick Actions read as a clock, by voice and typed, at 14 00 and 23 30`() {
        val changed = listOf(
            "1900 hours" to "T=19:00 D=today",
            "at 1900 hours" to "T=19:00 D=today",
            "20 o'clock" to "T=20:00 D=today",
            "tomorrow at 20" to "T=20:00 D=tomorrow",
            "half 5 tonight" to "T=17:30 D=today",
            "half 5 pm" to "T=17:30 D=today",
            "20 please" to "T=20:00 D=today",
            "for 20" to "T=20:00 D=today",
        )
        val unchanged = listOf(
            "5pm" to "T=5pm D=today",
            "20" to "T=20:00 D=today",
            "at 20" to "T=20:00 D=today",
            "5" to "ASK(time_of_day)",
            "half 5" to "ASK(time_of_day)",
        )
        // #3003 review: an answer that is not a whole clock phrase is refused, not stored (chat and Quick Actions alike).
        val refused = listOf(
            "cancel the 8pm one" to "Cancelled",
            "stop, 8pm" to "Cancelled",
            "not 20" to "INVALID",
            "20 percent" to "INVALID",
            "20 or 21" to "INVALID",
            "8pm on the 3rd" to "INVALID",
            "20 march at 5pm" to "INVALID",
            "yesterday at 8pm" to "INVALID",
            "every friday at 8pm" to "INVALID",
            "call 0800 123 456" to "INVALID",
        )
        val failures = mutableListOf<String>()
        val report = mutableListOf("answer\tclock\ttyped\tvoice\twant")
        for (clock in listOf("14:00", "23:30")) {
            for ((answer, want) in changed + unchanged + refused) {
                val typed = alarmOutcome(answer, clock)
                val voice = alarmOutcome(VoiceCommandNormalizer.normalize(answer), clock)
                report += listOf(answer, clock, typed, voice, want).joinToString("\t")
                if (typed != voice) failures += "'$answer' at $clock: typed $typed, voice $voice"
                if (typed != want && want.startsWith("T=")) failures += "'$answer' at $clock: got $typed, want $want"
                if (!want.startsWith("T=") && typed != want) failures += "'$answer' at $clock: got $typed, want $want"
            }
        }
        // "20 tonight" completes here at both clocks; at 23:30 the set_alarm handler refuses the passed time (see
        // NativeIntentHandlerTest, set_alarm tonight at a passed time). "tonight at 12" is midnight at the end of tonight,
        // 00:00 tomorrow, at both clocks.
        val perClock = listOf(
            Triple("20 tonight", "14:00", "T=20:00 D=today"),
            Triple("20 tonight", "23:30", "T=20:00 D=today"),
            Triple("tonight at 12", "14:00", "T=00:00 D=(handler)"),
            Triple("tonight at 12", "23:30", "T=00:00 D=(handler)"),
        )
        for ((answer, clock, want) in perClock) {
            val typed = alarmOutcome(answer, clock)
            val voice = alarmOutcome(VoiceCommandNormalizer.normalize(answer), clock)
            report += listOf(answer, clock, typed, voice, want).joinToString("\t")
            if (typed != want || voice != want) failures += "'$answer' at $clock: typed $typed, voice $voice, want $want"
        }
        java.io.File("build/reports").mkdirs()
        java.io.File("build/reports/alarm-answer-table.tsv").writeText(report.joinToString("\n") + "\n")
        assertEquals(emptyList<String>(), failures)
    }
}
