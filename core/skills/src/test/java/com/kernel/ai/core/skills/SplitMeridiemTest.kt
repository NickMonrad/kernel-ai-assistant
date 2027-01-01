package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotFillResult
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime

/** #3369: "9 p m" is 9 pm in every command with a time, and "7 30" is 7:30 in an event. The clock is Friday 1 January 2027, 09:00. */
class SplitMeridiemTest {

    private val now = LocalDateTime.of(2027, 1, 1, 9, 0)
    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { now })

    private fun params(phrase: String): Map<String, String> = when (val result = router.route(phrase)) {
        is RouteResult.RegexMatch -> result.intent.params
        is RouteResult.NeedsSlot -> result.intent.params + ("ask" to result.missingSlot.name)
        else -> mapOf("route" to result.toString())
    }.let { it - "raw_query" + ("time" to it["time"].orEmpty().replace(" ", "").replace(".", "")) }

    private fun answer(intent: String, slot: String, answer: String): Map<String, String> {
        val manager = SlotFillerManager(IntentContractRegistry())
        val held = if (intent == "create_calendar_event") mapOf("title" to "Dentist", "date" to "2027-01-04") else mapOf("item" to "ring Ana")
        manager.startSlotFill("c", PendingSlotRequest(intent, if (intent == "set_alarm") emptyMap() else held, SlotSpec(slot, "When?")))
        return (manager.onUserReply("c", answer, now = now) as SlotFillResult.Completed).params
    }

    @ParameterizedTest
    @ValueSource(strings = ["9 p m", "9p m", "9 p. m.", "9 P M", "9 p.m."])
    fun `every command reads a split pm`(clock: String) {
        listOf("remind me to ring Ana at %s", "set an alarm for %s", "add dentist to my calendar tomorrow at %s", "wake me at %s on monday").forEach {
            assertEquals(params(it.format("9 pm")), params(it.format(clock)), it.format(clock))
        }
    }

    @ParameterizedTest
    @CsvSource("6 30 a m,6 30 am", "nine p m,nine pm", "6 a. m.,6 am", "7:30 p m,7:30 pm")
    fun `minutes and number words too`(split: String, written: String) {
        listOf("remind me to ring Ana at %s", "set an alarm for %s").forEach { assertEquals(params(it.format(written)), params(it.format(split)), split) }
    }

    @Test
    fun `I am and a word that starts with m are not am`() {
        listOf("at 9 I am leaving", "remind me at 9 I am busy", "I am 9 a mum of two", "remind me at 9 that I am leaving", "I have 9 a month", "the 9 p milk")
            .forEach { assertEquals(it, joinSplitMeridiem(it)) }
        assertEquals("remind me at 9 am I am leaving", joinSplitMeridiem("remind me at 9 a m I am leaving"))
    }

    @Test
    fun `a full stop that ends a sentence stays`() {
        assertEquals("Wake me at 9 am. Turn on the torch", joinSplitMeridiem("Wake me at 9 a. m. Turn on the torch"))
        assertEquals("at 9 pm Tuesday", joinSplitMeridiem("at 9 p. m. Tuesday"))
        assertEquals("3 pm", joinSplitMeridiem("3 p. m."))
    }

    @Test
    fun `slot answers read a split pm`() {
        listOf("add_reminder", "set_alarm", "create_calendar_event").forEach { intent ->
            listOf("9 p m", "9p m", "9 p. m.").forEach { assertEquals(answer(intent, "time", "9 pm")["time"]?.replace(" ", ""), answer(intent, "time", it)["time"]?.replace(" ", ""), "$intent $it") }
        }
    }

    @Test
    fun `a dictated message keeps its words`() {
        val manager = SlotFillerManager(IntentContractRegistry())
        manager.startSlotFill("c", PendingSlotRequest("send_sms", mapOf("contact" to "Ana"), SlotSpec("message", "What?")))
        assertEquals("see you at 9 p m", (manager.onUserReply("c", "see you at 9 p m", now = now) as SlotFillResult.Completed).params["message"])
    }

    @ParameterizedTest
    @CsvSource(
        "add dentist to my calendar tomorrow at 7 30,add dentist to my calendar tomorrow at 7:30",
        "add dentist to my calendar tomorrow at 7 30 p m,add dentist to my calendar tomorrow at 7:30 pm",
        "add dentist to my calendar on 20 january 7 30,add dentist to my calendar on 20 january at 7:30",
        "add dentist to my calendar on january 20 7 30,add dentist to my calendar on january 20 at 7:30",
        "add dentist to my calendar on friday 7 30,add dentist to my calendar on friday at 7:30",
    )
    fun `a spaced clock in an event is a clock`(spaced: String, colon: String) = assertEquals(params(colon), params(spaced))

    @Test
    fun `a spaced clock in the event answer is a clock`() = assertEquals("7:30", answer("create_calendar_event", "time", "7 30")["time"])

    @ParameterizedTest
    @ValueSource(strings = ["add dentist to my calendar on 20 january 27", "schedule a meeting for 30 minutes at 3"])
    fun `a year and a length are no clock`(phrase: String) =
        assertEquals(phrase, com.kernel.ai.core.skills.intent.CalendarSlotExtractor.withClockColon(phrase))
}
