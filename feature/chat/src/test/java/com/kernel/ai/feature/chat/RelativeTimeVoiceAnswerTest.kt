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
}
