package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.natives.resolveTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * #2998: an alarm time answer must reach `resolveTime` as a readable clock, so NativeIntentHandler can set the alarm.
 * Each answer runs through the real [SlotFillerManager] and its validators at a fixed clock. A bare hour that needs the
 * morning-or-evening question still asks it, as before.
 */
class AlarmAnswerThroughResolveTimeTest {

    private val day = LocalDate.of(2026, 11, 27)

    /** The completed time and day, read as `NativeIntentHandler.setAlarm` reads them, or the question the slot asks. */
    private fun outcome(answer: String, clock: String): String {
        val (h, m) = clock.split(":").map { it.toInt() }
        val now: LocalDateTime = day.atTime(h, m)
        val manager = SlotFillerManager(IntentContractRegistry())
        manager.startSlotFill("a", PendingSlotRequest("set_alarm", emptyMap(), SlotSpec("time", "What time?")))
        return when (val result = manager.onUserReply("a", answer, now = now)) {
            is SlotFillResult.Completed -> {
                val raw = result.params["time"]
                val read = raw?.let { resolveTime(it)?.toString() } ?: "UNREADABLE($raw)"
                "T=$read D=${result.params["day"] ?: "today"}"
            }
            is SlotFillResult.NeedsMore -> "ASK(${result.request.missingSlot.name})"
            is SlotFillResult.InvalidSlot -> "INVALID"
            else -> result::class.simpleName ?: "OTHER"
        }
    }

    private val readable = listOf(
        "1900 hours" to "T=19:00 D=today",
        "at 1900 hours" to "T=19:00 D=today",
        "20 o'clock" to "T=20:00 D=today",
        "tomorrow at 20" to "T=20:00 D=tomorrow",
        "half 5 tonight" to "T=17:30 D=today",
        "half 5 pm" to "T=17:30 D=today",
        "20 please" to "T=20:00 D=today",
        "for 20" to "T=20:00 D=today",
        "0" to "T=00:00 D=today",
        "5pm" to "T=17:00 D=today",
        "20" to "T=20:00 D=today",
        "at 20" to "T=20:00 D=today",
    )

    private val asks = listOf(
        "5" to "ASK(time_of_day)",
        "half 5" to "ASK(time_of_day)",
        "half 5 o'clock" to "ASK(time_of_day)",
    )

    @Test
    fun `24-hour and worked-out alarm answers reach resolveTime as their clock`() {
        val got = readable.map { (answer, want) -> Triple(answer, outcome(answer, "14:00"), want) }
        val mismatches = got.filter { it.second != it.third }.map { "'${it.first}': got ${it.second}, want ${it.third}" }
        assertEquals(emptyList<String>(), mismatches)
    }

    @Test
    fun `a bare hour that needs morning or evening still asks it`() {
        val mismatches = asks.map { (answer, want) -> answer to outcome(answer, "14:00") }.filter { it.second != asks.first { a -> a.first == it.first }.second }
        assertEquals(emptyList<Pair<String, String>>(), mismatches)
    }
}
