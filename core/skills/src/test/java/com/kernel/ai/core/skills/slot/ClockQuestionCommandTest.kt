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
            "Cancel my noon alarm", "cancel my 7am alarm", "please cancel my noon alarm", "delete my alarm",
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
