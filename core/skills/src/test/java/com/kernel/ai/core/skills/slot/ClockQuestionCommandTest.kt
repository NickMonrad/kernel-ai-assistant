package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDateTime

/**
 * #3403: while a question about a time is open, another command is a command, not the answer. "Cancel my noon alarm" after
 * "Midday or midnight?" set a second noon alarm.
 */
class ClockQuestionCommandTest {
    private val router = QuickIntentRouter(
        intentContractRegistry = IntentContractRegistry(),
        clock = { LocalDateTime.of(2027, 1, 1, 9, 0) },
    )

    private fun runsOther(question: String, reply: String): Boolean {
        val open = router.route(question) as QuickIntentRouter.RouteResult.NeedsSlot
        return mayBeOtherCommand(reply, open.missingSlot.name) &&
            placeReplyRunsOtherCommandWithoutLookup(reply, router.route(reply), open.intent.intentName, open.missingSlot.name)
    }

    private val questions = listOf(
        "set an alarm for 12", "set an alarm for 7", "set another alarm", "remind me to call mum",
        "remind me to call mum tonight at 2", "add a dentist appointment to my calendar",
    )

    @Test
    fun `another command runs, whichever time question is open`() {
        val commands = listOf(
            "Cancel my noon alarm", "cancel my 7am alarm", "please cancel my noon alarm", "cancel the gym alarm", "cancel all my alarms",
            "cancel my 5 minute timer", "change my 7am alarm to 8am", "cancel my noon alarm and set one for 8am",
            "set a timer for 5 minutes", "what's the weather tomorrow", "what time is it", "turn on the torch",
            "turn off the lights at 5pm", "remind me to feed the cat at 5pm", "add milk to my shopping list", "call mum",
            "set a timer for 5 minutes and turn on the torch", "cancel my 7am alarm and turn on the torch", "play some music",
        )
        val taken = questions.flatMap { q -> commands.filterNot { runsOther(q, it) }.map { "$q | $it" } }
        assertEquals(emptyList<String>(), taken)
    }

    @Test
    fun `an answer stays the answer`() {
        val answers = listOf(
            "midday", "noon please", "midnight", "morning", "in the morning", "at night", "8am", "at 8", "tomorrow morning at 8",
            "half past 7", "quarter to 1", "in 20 minutes", "5 minutes", "tomorrow", "on friday", "make it 5pm", "change it to 5pm",
            "set it for noon", "set a reminder for 8am", "set an alarm for 8am", "start at 5pm", "remind me at 8", "remind me tomorrow at 5pm", "remind me at 5pm please", "ring me at 8",
            "yes", "no", "cancel", "never mind", "cancel it", "stop, 8pm", "after lunch",
        )
        val dropped = questions.flatMap { q -> answers.filter { runsOther(q, it) }.map { "$q | $it" } }
        assertEquals(emptyList<String>(), dropped)
    }

    @ParameterizedTest
    @CsvSource("set an alarm for 8am, true", "cancel my noon alarm, true", "set a timer for 5 minutes, false", "5 minutes, false", "make it 5 minutes, false")
    fun `a timer's length question`(reply: String, runs: Boolean) = assertEquals(runs, runsOther("set a timer", reply))

    /** What the filler does with a reply that is not another command. */
    private fun answer(question: String, reply: String): SlotFillResult {
        assertFalse(runsOther(question, reply), "$question | $reply")
        val open = router.route(question) as QuickIntentRouter.RouteResult.NeedsSlot
        val manager = SlotFillerManager(IntentContractRegistry())
        manager.startSlotFill("c", PendingSlotRequest(open.intent.intentName, open.intent.params, open.missingSlot))
        return manager.onUserReply("c", reply, now = LocalDateTime.of(2027, 1, 1, 9, 0))
    }

    @Test
    fun `a cancel that names only the kind of the open question ends the question`() {
        val alarm = listOf(
            "cancel the alarm", "cancel that alarm", "stop the alarm", "Cancel the alarm.", "no, cancel the alarm", "actually cancel that alarm",
            "delete my alarm", "can you cancel the alarm please", "turn off the alarm", "turn the alarm off", "delete it",
        )
        val replies = listOf("set an alarm for 12", "set an alarm for 7", "set another alarm").associateWith { alarm } +
            mapOf(
                "set a timer" to listOf("cancel the timer", "stop the timer", "no, cancel the timer", "delete it"),
                "remind me to call mum" to listOf("cancel the reminder", "no, delete that reminder", "delete it"),
                "remind me to call mum tonight at 2" to listOf("cancel the reminder", "delete it"),
            )
        val open = replies.flatMap { (q, all) -> all.filterNot { answer(q, it) == SlotFillResult.Cancelled(SLOT_CANCELLED_REPLY) }.map { "$q | $it" } }
        assertEquals(emptyList<String>(), open)
    }

    @Test
    fun `a cancel of another kind, or of a named alarm, still runs`() {
        for ((question, reply) in listOf(
            "set an alarm for 7" to "cancel the timer", "set an alarm for 7" to "change my gym alarm to 8am", "set a timer" to "cancel the alarm", "remind me to call mum" to "cancel the alarm",
            "set an alarm for 12" to "no, cancel my noon alarm", "set a timer" to "cancel the 10 minute timer", "set a timer" to "cancel all my timers",
        )) assertTrue(runsOther(question, reply), "$question | $reply")
    }

    @Test
    fun `with an alarm question open, no other alarm is deleted or moved`() {
        for (reply in listOf("cancel the alarm and turn on the torch", "cancel the alarm and set one for 8am", "change the alarm to 8am")) {
            assertFalse(runsOther("set an alarm for 7", reply), reply)
        }
    }

    @Test
    fun `a reminder about it keeps what the open reminder is about`() {
        for (reply in listOf("remind me about it at 5pm", "remind me to do it at 5pm", "remind me to do that at 5pm", "remind me about this at 5pm")) {
            val done = answer("remind me to call mum tonight at 2", reply) as SlotFillResult.Completed
            assertEquals("call mum" to "17:00", done.params["item"] to done.params["time"], reply)
        }
        for (question in listOf("remind me to call mum tonight at 2", "remind me to call mum")) {
            for (reply in listOf("remind me to do it at 5", "remind me about it at 5pm")) {
                val item = when (val result = answer(question, reply)) {
                    is SlotFillResult.Completed -> result.params["item"]
                    is SlotFillResult.NeedsMore -> result.request.existingParams["item"]
                    is SlotFillResult.InvalidSlot -> result.request.existingParams["item"]
                    else -> null
                }
                assertEquals("call mum", item, "$question | $reply")
            }
        }
    }

    @Test
    fun `only a reply that starts as a command does is routed, and only for a place or a time`() {
        for (slot in listOf("message", "item", "contact", "title", "list_name", "label")) assertFalse(mayBeOtherCommand("cancel my noon alarm", slot), slot)
        for (slot in listOf("time", "time_of_day", "date", "day", "duration_seconds")) {
            for (reply in listOf("please cancel my noon alarm", "call mum")) assertTrue(mayBeOtherCommand(reply, slot), "$slot: $reply")
            for (reply in listOf("6", "in the evening", "make it 5pm")) assertFalse(mayBeOtherCommand(reply, slot), "$slot: $reply")
        }
        for (slot in listOf("destination", "location")) assertTrue(mayBeOtherCommand("Taupo", slot), slot)
    }
}
