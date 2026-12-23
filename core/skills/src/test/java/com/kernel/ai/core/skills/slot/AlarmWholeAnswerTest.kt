package com.kernel.ai.core.skills.slot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import com.kernel.ai.core.skills.BARE_TIME_PARAM
import com.kernel.ai.core.skills.DAY_CUE_PARAM
import com.kernel.ai.core.skills.natives.resolveTime
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import java.time.LocalDateTime

/**
 * #3003 follow-up (Opus review): a worked-out alarm time is kept only when the whole reply is a clock phrase. Any other
 * reply that mentions a number is refused, not stored: it is never read as a time, and the reply asks again or cancels.
 */
class AlarmWholeAnswerTest {

    private val clocks = listOf("14:00", "23:30", "00:05")

    private fun at(clock: String): LocalDateTime {
        val (h, m) = clock.split(":").map { it.toInt() }
        return LocalDateTime.of(2026, 11, 27, h, m)
    }

    private fun schedule(message: String, clock: String) =
        bareAlarmTimeSchedule("set_alarm", "time", message, at(clock), emptyMap())

    /** Each of these is refused at every clock: no schedule is returned, so nothing is stored. */
    private val refused = listOf(
        "cancel the 8pm one",
        "not 20",
        "not 8pm, 9pm",
        "20 or 21",
        "20 percent",
        "text mum at 5pm",
        "call 0800 123 456",
        "set a timer for 20",
        "8pm on the 3rd",
        "20 march at 5pm",
        "yesterday at 8pm",
        "every friday at 8pm",
        "8pm or 9pm",
    )

    @Test
    fun `an answer that is not a whole clock phrase is refused at every clock`() {
        val stored = mutableListOf<String>()
        for (clock in clocks) for (reply in refused) {
            if (schedule(reply, clock) != null) stored += "'$reply' at $clock"
        }
        assertEquals(emptyList<String>(), stored)
    }

    /** The answers that were right before the review stay right: each keeps its time at every clock. */
    @Test
    fun `a whole clock phrase keeps its time`() {
        val expected = mapOf(
            "1900 hours" to "19:00",
            "at 1900 hours" to "19:00",
            "20 o'clock" to "20:00",
            "half 5 tonight" to "17:30",
            "half 5 pm" to "17:30",
            "20 please" to "20:00",
            "make it 8pm" to "20:00",
        )
        val wrong = mutableListOf<String>()
        for (clock in clocks) for ((reply, time) in expected) {
            val params = schedule(reply, clock)
            if (params == null || params["time"] != time || params.containsKey("label")) {
                wrong += "'$reply' at $clock: $params, want $time"
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** "tomorrow at 20" and "tonight at 12" keep their day; "tonight at 12" is midnight at the end of tonight, never noon. */
    @Test
    fun `the day word is kept and tonight at 12 is midnight`() {
        val tomorrow = schedule("tomorrow at 20", "14:00")
        assertEquals("tomorrow", tomorrow?.get("day"))
        assertEquals("20:00", tomorrow?.get("time"))
        val midnight = schedule("tonight at 12", "14:00")
        // Round 2: an am time tonight carries no day; the handler picks today if still ahead, otherwise tomorrow.
        assertNull(midnight?.get("day"))
        assertEquals("00:00", midnight?.get("time"))
    }

    /** A cancel word ends the question, with or without a clock after it. The refusal says so for the filler. */
    @Test
    fun `a cancel-led reply is refused so the filler cancels it`() {
        assertNull(schedule("stop, 8pm", "14:00"))
        assertNull(schedule("never mind, 8pm", "14:00"))
        assertNull(schedule("cancel the 8pm one", "14:00"))
    }

    private val mustRead = listOf(
        "7 a.m." to "07:00", "at 7 p.m." to "19:00", "7.30am" to "07:30", "18.30" to "18:30", "set an alarm for 7am" to "07:00",
        "set alarm for 6:30 am" to "06:30", "7 in the morning" to "07:00", "seven thirty in the morning" to "07:30",
        "half past 7 in the morning" to "07:30", "7 in the evening" to "19:00", "8 at night" to "20:00",
        "5:30 in the arvo" to "17:30", "5 past 7 am" to "07:05", "20 past 6 pm" to "18:20", "6 45 am" to "06:45",
        "18 30" to "18:30", "tomorrow, 7am" to "07:00", "7am, please" to "07:00", "um, 8pm" to "20:00", "yes 7am" to "07:00",
        "ok 7am" to "07:00", "let's say 7am" to "07:00", "I'd like 7am" to "07:00", "set it for 7am" to "07:00",
        "at about 7am" to "07:00", "7am thank you" to "07:00", "this friday at 8pm" to "20:00", "7am on mon" to "07:00",
        "sunday morning at 8" to "08:00", "tomorrow arvo at 4" to "16:00", "7am for work" to "07:00", "7am for gym" to "07:00",
        "tonight at 12:30" to "00:30", "12 tonight" to "00:00", "set an alarm for 12 tonight" to "00:00", "9pm tonight" to "21:00",
        "tonight 9pm" to "21:00", "7 p.m. tonight" to "19:00", "20 tonight" to "20:00", "1am tonight" to "01:00",
        "12:30am tonight" to "00:30", "noon tomorrow" to "12:00", "tomorrow at noon" to "12:00", "midnight tonight" to "00:00",
    )

    /** The answers that must read as a clock. Explicit forms read to the clock below; the hour asks in the rows that follow. */
    @Test
    fun `whole-clock answers read as their clock`() {
        val wrong = mutableListOf<String>()
        for (clock in clocks) for ((reply, want) in mustRead) {
            val result = SlotFillerManager(IntentContractRegistry()).let { manager ->
                manager.startSlotFill("alarm", PendingSlotRequest("set_alarm", emptyMap(), SlotSpec("time", "What time?")))
                manager.onUserReply("alarm", reply, now = at(clock))
            }
            val params = (result as? SlotFillResult.Completed)?.params
            val got = params?.get("time")?.let { resolveTime(it) }?.toString()
            if (got != want) wrong += "'$reply' at $clock: ${result::class.simpleName} $params, want $want"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** The hour with no am/pm or day part still asks: it returns the bare time, not a clock. */
    @Test
    fun `a bare hour or half hour still asks morning or evening`() {
        for (reply in listOf("set an alarm for 7", "7 30", "6 45", "7.30", "7ish", "seven thirty", "ten past seven", "a quarter to 8")) {
            val params = schedule(reply, "14:00")
            assertEquals(true, params?.containsKey(BARE_TIME_PARAM), "'$reply': $params")
        }
    }

    /** 1am and 12:30am tonight mean the coming night, so they ring tomorrow even at 23:30. */
    @Test
    fun `am tonight means the coming night and pm or 24-hour tonight is today`() {
        // Round 2: am tonight carries no day (the handler decides).
        assertNull(schedule("1am tonight", "23:30")?.get("day"))
        assertNull(schedule("12:30am tonight", "23:30")?.get("day"))
        assertEquals("today", schedule("20 tonight", "23:30")?.get("day"))
        assertEquals("tonight", schedule("20 tonight", "23:30")?.get(DAY_CUE_PARAM))
        assertEquals("today", schedule("9pm tonight", "23:30")?.get("day"))
        assertEquals("tonight", schedule("tonight 9pm", "23:30")?.get(DAY_CUE_PARAM))
    }

    private val mustRefuse = listOf(
        "cancel the 8pm one", "cancel 20", "stop, 8pm", "never mind, 8pm", "8pm on the 3rd", "not 8", "8 or 9", "20 percent",
        "quarter past", "8pm every friday", "text mum at 5pm", "20 march at 5pm",
    )

    @Test
    fun `refused answers stay refused after the wider rule`() {
        val stored = mutableListOf<String>()
        for (clock in clocks) for (reply in mustRefuse) {
            if (schedule(reply, clock) != null) stored += "'$reply' at $clock"
        }
        assertEquals(emptyList<String>(), stored)
    }
}
