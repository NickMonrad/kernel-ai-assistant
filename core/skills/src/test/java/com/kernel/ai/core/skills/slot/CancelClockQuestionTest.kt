package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.LockedActionGate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime

/** #3421: what ends "Shall I cancel it?". Only a clear yes to this question, soon after it, cancels. */
class CancelClockQuestionTest {

    private val manager = SlotFillerManager(IntentContractRegistry())
    private val now = LocalDateTime.of(2027, 1, 7, 9, 0)
    private val one = """[{"id":"a","time":1800000000000,"label":"Gym","state":"s1"}]"""
    private val two = """[{"id":"a","time":1800000000000,"state":"s1"},{"id":"b","time":1800003600000,"label":"Gym","state":"s2"}]"""
    private val timers = """[{"id":"t1","time":0,"label":"pasta","seconds":600,"state":"s1"},{"id":"t2","time":0,"seconds":300,"state":"s2"}]"""

    @AfterEach
    fun tearDown() = LockedActionGate.install(locked = { false }, optIn = { false })

    private fun ask(items: String = one, intent: String = "cancel_alarm", askedAt: LocalDateTime = now) = manager.startSlotFill(
        "c",
        PendingSlotRequest(
            intentName = intent,
            existingParams = mapOf("cancel_items" to items, "cancel_asked_at" to askedAt.toString(), "cancel_quiet" to "You have an alarm for 6:00 am tomorrow. Shall I cancel it?"),
            missingSlot = SlotSpec("cancel_clock", "You have an alarm for 6:00 am tomorrow (Gym). Shall I cancel it?"),
        ),
    )

    private fun reply(text: String, at: LocalDateTime = now.plusSeconds(5)) = manager.onUserReply("c", text, now = at)

    private fun cancels(result: SlotFillResult, id: String, state: String, intent: String = "cancel_alarm") {
        val done = assertInstanceOf(SlotFillResult.Completed::class.java, result)
        assertEquals(intent, done.intentName)
        assertEquals(mapOf("cancel_id" to id, "cancel_state" to state), done.params)
        assertFalse(manager.hasPending)
    }

    private fun ends(result: SlotFillResult, reply: String) {
        assertEquals(reply, assertInstanceOf(SlotFillResult.Cancelled::class.java, result).reply)
        assertFalse(manager.hasPending)
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["yes", "Yes.", "yeah", "yep", "yes please", "yeah thanks", "ok", "sure", "please do", "go ahead", "do it", "cancel it", "yes cancel it", "Yes, cancel it please.", "turn it off", "yeah turn it off",
            "yes I don't need it", "ok cancel it", "yes, that's right", "yes please cancel the alarm"],
    )
    fun `a clear yes cancels the one that was named`(text: String) {
        ask()
        cancels(reply(text), "a", "s1")
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["no", "No.", "nah", "no thanks", "never mind", "leave it", "leave it on", "keep it", "no keep it", "don't", "don't cancel it", "no don't cancel it", "no, leave it on", "not now", "forget it", "no I still need it", "don't worry"],
    )
    fun `a no says that the alarm stays`(text: String) {
        ask()
        ends(reply(text), "OK, I'll leave it on.")
    }

    @Test
    fun `a no for a timer`() {
        ask("""[{"id":"t1","time":0,"label":"pasta","seconds":600,"state":"s1"}]""", "cancel_timer")
        ends(reply("no"), "OK, I'll leave it running.")
    }

    @ParameterizedTest
    @ValueSource(strings = ["cancel", "stop", "cancel that", "I don't need it", "no I don't need it", "cool", "great", "nice"])
    fun `words that can mean both ask again, and then nothing is cancelled`(text: String) {
        ask()
        val again = assertInstanceOf(SlotFillResult.NeedsMore::class.java, reply(text))
        assertEquals("Sorry, I didn't catch that. You have an alarm for 6:00 am tomorrow (Gym). Shall I cancel it?", again.request.promptMessage)
        assertInstanceOf(SlotFillResult.NeedsMore::class.java, reply(text))
        ends(reply(text), "OK, I haven't cancelled anything.")
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["what's the weather", "yes, and set one for 7am", "set an alarm for 7am", "turn on the torch", "yes but not today", "is it going to rain", "cancel my 7am alarm", "yes it was a great day", "turn off the lights", "ok what time is it",
            "no set it for 7"],
    )
    fun `another request drops the question`(text: String) {
        ask()
        assertEquals(SlotFillResult.Abandoned, reply(text))
        assertFalse(manager.hasPending)
    }

    @Test
    fun `a late yes cancels nothing and says so`() {
        for (at in listOf(now.plusMinutes(2), now.plusHours(3), now.minusMinutes(1))) {
            ask()
            ends(reply("yes", at), "I asked that a while ago, so I haven't cancelled anything.")
        }
        ask()
        ends(reply("no", now.plusHours(3)), "OK, I'll leave it on.")
        ask()
        assertEquals(SlotFillResult.Abandoned, reply("what's the weather", now.plusHours(3)))
    }

    @Test
    fun `a question without the time it was asked is late`() {
        manager.startSlotFill("c", PendingSlotRequest("cancel_alarm", mapOf("cancel_items" to one), SlotSpec("cancel_clock", "Shall I cancel it?")))
        ends(reply("yes"), "I asked that a while ago, so I haven't cancelled anything.")
    }

    @Test
    fun `several are told apart by time, name or place in the list`() {
        for ((text, id) in listOf("the gym one" to "b", "gym" to "b", "the first one" to "a", "the second one" to "b", "the last one" to "b")) {
            ask(two)
            cancels(reply(text), id, if (id == "a") "s1" else "s2")
        }
        for ((text, id) in listOf("the pasta one" to "t1", "the pasta timer" to "t1", "the 5 minute one" to "t2", "the five minute timer" to "t2", "10 minutes" to "t1", "the first one" to "t1")) {
            ask(timers, "cancel_timer")
            cancels(reply(text), id, if (id == "t1") "s1" else "s2", "cancel_timer")
        }
    }

    @Test
    fun `a yes to which one picks none`() {
        for (text in listOf("yes", "both", "cancel it", "cancel")) {
            ask(two)
            assertInstanceOf(SlotFillResult.NeedsMore::class.java, reply(text), text)
        }
        for (text in listOf("none", "no", "never mind", "neither", "no thanks")) {
            ask(two)
            ends(reply(text), "OK, I haven't cancelled anything.")
        }
        ask(two)
        ends(reply("the gym one", now.plusHours(1)), "I asked that a while ago, so I haven't cancelled anything.")
        ask(two)
        assertEquals(SlotFillResult.Abandoned, reply("what's the weather tomorrow"))
    }

    @Test
    fun `silence cancels nothing, and a locked phone repeats no name`() {
        ask()
        LockedActionGate.install(locked = { true }, optIn = { false })
        val again = assertInstanceOf(SlotFillResult.NeedsMore::class.java, manager.onMissedReply("c"))
        assertEquals("Sorry, I didn't catch that. You have an alarm for 6:00 am tomorrow. Shall I cancel it?", again.request.promptMessage)
        val third = assertInstanceOf(SlotFillResult.NeedsMore::class.java, reply("cool"))
        assertFalse("Gym" in third.request.promptMessage)
        assertInstanceOf(SlotFillResult.Cancelled::class.java, manager.onMissedReply("c"))
        assertFalse(manager.hasPending)
    }

    @Test
    fun `the question opens in Quick Actions and by the widget`() {
        ask()
        assertTrue(isAlarmQuestion(manager.pendingRequestFor("c")!!))
    }
}
