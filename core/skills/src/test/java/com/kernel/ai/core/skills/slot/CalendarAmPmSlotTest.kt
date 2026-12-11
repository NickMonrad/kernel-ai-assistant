package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

/**
 * The am/pm question for a calendar bare hour, through the router and the slot filler (#2510). The day is kept and the
 * question is asked on its own, so a reply to it never asks for the day again. The clock is 2pm on Fri 11 Dec 2026.
 */
class CalendarAmPmSlotTest {

    private val now: LocalDateTime = LocalDateTime.of(2026, 12, 11, 14, 0)
    private val manager = SlotFillerManager(IntentContractRegistry())

    /** Routes [input] to create_calendar_event and starts its slot fill, as ChatViewModel does for a NeedsSlot. */
    private fun startFrom(conversationId: String, input: String) {
        val routed = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, QuickIntentRouter().route(input))
        manager.startSlotFill(
            conversationId,
            PendingSlotRequest(
                intentName = routed.intent.intentName,
                existingParams = routed.intent.params,
                missingSlot = routed.missingSlot,
            ),
        )
    }

    /** "tonight at 3" as the day reply: the day is kept and the am/pm question is asked on its own. */
    private fun askAmPm(conversationId: String): SlotFillResult.NeedsMore {
        startFrom(conversationId, "add dentist tonight at 3 to my calendar")
        return assertInstanceOf(
            SlotFillResult.NeedsMore::class.java,
            manager.onUserReply(conversationId, "tonight at 3", now = now),
        )
    }

    @Test
    fun `tonight at 3 keeps the day and asks what time, not the day again`() {
        val next = askAmPm("c1").request
        assertEquals("time", next.missingSlot.name)
        assertEquals("What time — 3am or 3pm?", next.missingSlot.promptTemplate)
        assertEquals("2026-12-11", next.existingParams["date"])
        assertNull(next.existingParams[CalendarSlotExtractor.AMBIGUOUS_TIME_KEY])
    }

    @Test
    fun `pm completes the event at 15 00 on the kept day`() {
        askAmPm("c2")
        val result = assertInstanceOf(SlotFillResult.Completed::class.java, manager.onUserReply("c2", "pm", now = now))
        assertEquals("create_calendar_event", result.intentName)
        assertEquals("Dentist", result.params["title"])
        assertEquals("2026-12-11", result.params["date"])
        assertEquals("15:00", result.params["time"])
        assertNull(result.params[CalendarSlotExtractor.AMBIGUOUS_TIME_KEY])
        assertNull(result.params["calendar_bare_hour"])
    }

    @Test
    fun `the am or pm reply can be an hour with a cue, a cue alone, or a day part`() {
        val expected = mapOf(
            "3pm" to "15:00",
            "afternoon" to "15:00",
            "3am" to "03:00",
            "am" to "03:00",
            "in the morning" to "03:00",
        )
        for ((reply, time) in expected) {
            val id = "reply $reply"
            askAmPm(id)
            val result = assertInstanceOf(SlotFillResult.Completed::class.java, manager.onUserReply(id, reply, now = now))
            assertEquals(time, result.params["time"], "time for \"$reply\"")
        }
    }

    @Test
    fun `a reply with no am, pm or day part asks what time again, with one apology`() {
        askAmPm("c3")
        val again = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onUserReply("c3", "3", now = now)).request
        assertEquals("time", again.missingSlot.name)
        assertEquals("Sorry, I didn't catch that. What time — 3am or 3pm?", again.missingSlot.promptTemplate)
    }

    @Test
    fun `stop cancels the am or pm question`() {
        askAmPm("c4")
        assertInstanceOf(SlotFillResult.Cancelled::class.java, manager.onUserReply("c4", "stop", now = now))
    }
}
