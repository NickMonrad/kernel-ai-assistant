package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The am/pm question for a calendar bare hour, through the router and the slot filler (#2510). When the time is said up
 * front, the router asks the time next with the day already resolved, so the day is never asked again. The router reads
 * the device clock, so the expected days are taken from [LocalDate.now].
 */
class CalendarAmPmSlotTest {

    private val now: LocalDateTime = LocalDateTime.of(2026, 12, 11, 14, 0)
    private val manager = SlotFillerManager(IntentContractRegistry())
    private val today: LocalDate = LocalDate.now()

    /** Routes [input] and starts the slot fill the router asks for, as ChatViewModel does for a NeedsSlot. */
    private fun startFrom(conversationId: String, input: String): PendingSlotRequest {
        val routed = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, QuickIntentRouter().route(input))
        val request = PendingSlotRequest(
            intentName = routed.intent.intentName,
            existingParams = routed.intent.params,
            missingSlot = routed.missingSlot,
        )
        manager.startSlotFill(conversationId, request)
        return request
    }

    @Test
    fun `tonight at 3 asks what time up front, with today already resolved`() {
        val request = startFrom("c1", "add dentist tonight at 3 to my calendar")
        assertEquals("time", request.missingSlot.name)
        assertEquals("What time — 3am or 3pm?", request.missingSlot.promptTemplate)
        assertEquals(today.toString(), request.existingParams["date"])
    }

    @Test
    fun `tonight at 3 then pm books today at 15 00`() {
        startFrom("c2", "add dentist tonight at 3 to my calendar")
        val result = assertInstanceOf(SlotFillResult.Completed::class.java, manager.onUserReply("c2", "pm", now = now))
        assertEquals("create_calendar_event", result.intentName)
        assertEquals("Dentist", result.params["title"])
        assertEquals(today.toString(), result.params["date"])
        assertEquals("15:00", result.params["time"])
        assertNull(result.params[CalendarSlotExtractor.AMBIGUOUS_TIME_KEY])
        assertNull(result.params[CalendarSlotExtractor.CALENDAR_HOUR_KEY])
    }

    @Test
    fun `tomorrow night at 3 then am books tomorrow at 03 00`() {
        startFrom("c3", "add dentist tomorrow night at 3 to my calendar")
        val result = assertInstanceOf(SlotFillResult.Completed::class.java, manager.onUserReply("c3", "am", now = now))
        assertEquals(today.plusDays(1).toString(), result.params["date"])
        assertEquals("03:00", result.params["time"])
    }

    @Test
    fun `the am or pm reply can be an hour with a cue, a cue alone, a day part, or split letters`() {
        val expected = mapOf(
            "3pm" to "15:00",
            "afternoon" to "15:00",
            "3am" to "03:00",
            "am" to "03:00",
            "in the morning" to "03:00",
            "3 p m" to "15:00",
            "half past three pm" to "15:30",
        )
        for ((reply, time) in expected) {
            val id = "reply $reply"
            startFrom(id, "add dentist tonight at 3 to my calendar")
            val result = assertInstanceOf(SlotFillResult.Completed::class.java, manager.onUserReply(id, reply, now = now))
            assertEquals(time, result.params["time"], "time for \"$reply\"")
        }
    }

    @Test
    fun `a reply with both am and pm is not an answer, so the question is asked again`() {
        startFrom("c4", "add dentist tonight at 3 to my calendar")
        val again = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onUserReply("c4", "3am or 3pm", now = now)).request
        assertEquals("time", again.missingSlot.name)
        assertEquals("Sorry, I didn't catch that. What time — 3am or 3pm?", again.missingSlot.promptTemplate)
    }

    @Test
    fun `an echo of the question is asked again, not booked as am`() {
        startFrom("c5", "add dentist tonight at 3 to my calendar")
        assertInstanceOf(
            SlotFillResult.NeedsMore::class.java,
            manager.onUserReply("c5", "What time — 3am or 3pm?", now = now),
        )
    }

    @Test
    fun `a reply with no am, pm or day part asks what time again, with one apology`() {
        startFrom("c6", "add dentist tonight at 3 to my calendar")
        val again = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onUserReply("c6", "3", now = now)).request
        assertEquals("time", again.missingSlot.name)
        assertEquals("Sorry, I didn't catch that. What time — 3am or 3pm?", again.missingSlot.promptTemplate)
    }

    @Test
    fun `stop cancels the am or pm question`() {
        startFrom("c7", "add dentist tonight at 3 to my calendar")
        assertInstanceOf(SlotFillResult.Cancelled::class.java, manager.onUserReply("c7", "stop", now = now))
    }

    @Test
    fun `tonight at 3 typed at the day question still asks the time, with the day kept`() {
        manager.startSlotFill(
            "c8",
            PendingSlotRequest(
                intentName = "create_calendar_event",
                existingParams = mapOf("title" to "Dentist"),
                missingSlot = SlotSpec(name = "date", promptTemplate = "What day is Dentist for?"),
            ),
        )
        val next = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onUserReply("c8", "tonight at 3", now = now)).request
        assertEquals("time", next.missingSlot.name)
        assertEquals("What time — 3am or 3pm?", next.missingSlot.promptTemplate)
        assertEquals(now.toLocalDate().toString(), next.existingParams["date"])
    }
}
