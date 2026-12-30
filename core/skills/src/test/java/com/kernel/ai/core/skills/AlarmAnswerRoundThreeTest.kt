package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.bareAlarmTimeSchedule
import com.kernel.ai.core.skills.slot.SlotFillResult
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * #3003 coordinator round 3. Whole sentences through [QuickIntentRouter.route], at 14:00, 23:30 and 00:30.
 */
class AlarmAnswerRoundThreeTest {

    private val clocks = listOf("14:00", "23:30", "00:30")

    private fun routeAt(sentence: String, clock: String): QuickIntentRouter.RouteResult {
        val (h, m) = clock.split(":").map { it.toInt() }
        return QuickIntentRouter(clock = { LocalDate.of(2026, 11, 27).atTime(h, m) }).route(sentence)
    }

    private fun params(r: QuickIntentRouter.RouteResult): Map<String, String>? =
        (r as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.params

    /** "ASK" when the route asks for the time again, else the time it would set. */
    private fun timeOrAsk(r: QuickIntentRouter.RouteResult): String {
        if (r is QuickIntentRouter.RouteResult.NeedsSlot) return "ASK"
        val p = params(r) ?: return r::class.simpleName ?: "other"
        if (p.containsKey(BARE_TIME_PARAM)) return "ASK"
        return p["time"] ?: "no time"
    }

    @Test
    fun `the label survives the twelve tonight branch in a whole sentence`() {
        val cases = listOf(
            "set an alarm for 12 tonight called pills" to "pills",
            "set an alarm for tonight at 12 called pills" to "pills",
            "set an alarm for tonight at 12:30 called pills" to "pills",
            "set an alarm for 12 tonight for the pills" to "pills",
            "wake me at 12 tonight for the fireworks" to "fireworks",
        )
        for (clock in clocks) for ((sentence, label) in cases) {
            val p = params(routeAt(sentence, clock))
            assertEquals(label, p?.get("label"), "$sentence at $clock: $p")
            assertNull(p?.get("day"), "$sentence at $clock: $p")
        }
        assertEquals("00:30", params(routeAt("set an alarm for tonight at 12:30 called pills", "14:00"))?.get("time"))
        assertEquals("00:00", params(routeAt("set an alarm for 12 tonight called pills", "14:00"))?.get("time"))
    }

    @Test
    fun `twelve in the morning with a day or a lead-in is asked again, never noon`() {
        // Each has the alarm lead, so the router reads it as an alarm. Without a lead it is not an alarm command at all.
        val asks = listOf(
            "tomorrow at 12 in the morning", "tomorrow at 12:30 in the morning", "12:30 tomorrow morning",
            "half past 12 tomorrow morning", "monday at 12 in the morning", "yes 12 in the morning", "12 this morning",
            "tomorrow at 12:30 in the morning",
        ).map { "set an alarm for $it" }
        for (clock in clocks) for (sentence in asks) {
            val got = timeOrAsk(routeAt(sentence, clock))
            assertEquals("ASK", got, "$sentence at $clock")
        }
    }

    @Test
    fun `bare twelve in the morning is the small hours`() {
        for (clock in clocks) {
            assertEquals("00:00", timeOrAsk(routeAt("set an alarm for 12 in the morning", clock)), "at $clock")
            assertEquals("00:15", timeOrAsk(routeAt("set an alarm for 12:15 in the morning", clock)), "at $clock")
        }
    }

    @Test
    fun `a for X label without the is kept, through the filler and the schedule`() {
        for (clock in clocks) {
            val at = LocalDateTime.of(2026, 11, 27, clock.substringBefore(":").toInt(), clock.substringAfter(":").toInt())
            for ((answer, label) in listOf("10 for work" to "work", "5 for dinner" to "dinner", "7 for swimming" to "swimming")) {
                val p = bareAlarmTimeSchedule("set_alarm", "time", answer, at, emptyMap())
                assertEquals(label, p?.get("label"), "'$answer' at $clock: $p")
            }
        }
        // "10 for work" then "morning": the label is kept on the alarm.
        val manager = SlotFillerManager(IntentContractRegistry())
        manager.startSlotFill("w", PendingSlotRequest("set_alarm", emptyMap(), SlotSpec("time", "What time?")))
        val first = manager.onUserReply("w", "10 for work", now = LocalDateTime.of(2026, 11, 27, 14, 0))
        assertEquals(true, first is SlotFillResult.NeedsMore, "asks morning or evening: $first")
        val second = manager.onUserReply("w", "morning", now = LocalDateTime.of(2026, 11, 27, 14, 0))
        val done = second as? SlotFillResult.Completed
        assertEquals("work", done?.params?.get("label"), "label kept: $second")
        assertEquals("10:00", done?.params?.get("time"), "time: $second")
    }
}

