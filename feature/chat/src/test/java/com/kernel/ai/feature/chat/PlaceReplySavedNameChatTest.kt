package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.natives.SavedNameCheck
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import io.mockk.every
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2979 round 6: in chat, a call, text or email to a saved name runs, a family word runs with no contact list, and an
 * unsaved name stays the place. Uses a fake [SavedNameCheck]: the real check is tested in core:skills.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaceReplySavedNameChatTest : ChatViewModelTestFixture() {

    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val convId = "conv-existing"
    private val contractRouter = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())
    private val tooLong = "one two three four five six seven eight nine ten eleven twelve thirteen"
    private val executed = mutableListOf<String>()
    private val savedContacts = setOf("Nicola", "Sam", "Mum")

    private fun recorder(skill: String): Skill = object : Skill {
        override val name = skill
        override val description = "Recorder"
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            executed += "$skill intent=${call.arguments["intent_name"].orEmpty()} dest=${call.arguments["destination"].orEmpty()}"
            return SkillResult.Success("Done.")
        }
    }

    private fun useRealValidators() {
        val real = SlotValidationRegistry()
        every { slotValidationRegistry.validateParams(any(), any()) } answers { real.validateParams(firstArg(), secondArg()) }
        every { slotValidationRegistry.validate(any(), any(), any()) } answers {
            real.validate(firstArg(), secondArg(), thirdArg())
        }
    }

    /** Opens the destination question with a too-long place, then sends [reply]. Returns what ran and whether the question is still open. */
    private fun TestScope.replyWith(reply: String, saved: SavedNameCheck): Pair<List<String>, Boolean> {
        val vm = createViewModel(contractRouter, saved)
        advanceUntilIdle()
        executed.clear()
        vm.onInputChanged("take me to $tooLong")
        vm.sendMessage()
        advanceUntilIdle()
        executed.clear()
        vm.onInputChanged(reply)
        vm.sendMessage()
        advanceUntilIdle()
        val open = slotFillerManager.pendingRequestFor(convId) != null
        return executed.toList() to open
    }

    @Test
    fun `#2979 round 6 - chat, a call to a saved name runs, and an unsaved name stays the place`() = runTest(dispatcher) {
        useRealValidators()
        every { skillRegistry.get(any()) } answers { recorder(firstArg()) }
        val saved = SavedNameCheck { it in savedContacts }
        advanceUntilIdle()

        val (ran, open) = replyWith("call Nicola", saved)
        assertFalse(open, "the saved-name call drops the destination question")
        assertTrue(ran.any { it.contains("make_call") }, "call Nicola runs as a call: $ran")

        slotFillerManager.dropPending(convId)
        val (asPlace, stillOpen) = replyWith("ring Pizza", saved)
        assertTrue(stillOpen || asPlace.any { it.contains("dest=ring Pizza") }, "ring Pizza stays the place: $asPlace")
        assertFalse(asPlace.any { it.contains("make_call") }, "ring Pizza does not run as a call: $asPlace")
    }

    @Test
    fun `#2979 round 6 - chat, with no contact list call Nicola is the place and call mum still runs`() = runTest(dispatcher) {
        useRealValidators()
        every { skillRegistry.get(any()) } answers { recorder(firstArg()) }
        val denied = SavedNameCheck { false }
        advanceUntilIdle()

        val (asPlace, _) = replyWith("call Nicola", denied)
        assertFalse(asPlace.any { it.contains("make_call") }, "call Nicola is not a call without the contact list: $asPlace")
        assertTrue(asPlace.any { it.contains("dest=call Nicola") } || slotFillerManager.pendingRequestFor(convId) != null,
            "call Nicola stays the place: $asPlace")

        slotFillerManager.dropPending(convId)
        val (mum, _) = replyWith("call mum", denied)
        assertTrue(mum.any { it.contains("make_call") }, "call mum runs as a command: $mum")
        assertNull(slotFillerManager.pendingRequestFor(convId))
    }

    @Test
    fun `#2979 round 6 - chat, a locked phone gives a saved and an unsaved name the same answer, and never looks up`() = runTest(dispatcher) {
        useRealValidators()
        every { skillRegistry.get(any()) } answers { recorder(firstArg()) }
        var lookups = 0
        val counting = SavedNameCheck { lookups++; it in savedContacts }
        com.kernel.ai.core.skills.intent.LockedActionGate.install(locked = { true }, optIn = { false })
        try {
            advanceUntilIdle()
            val saved = replyWith("call Nicola", counting)
            slotFillerManager.dropPending(convId)
            val unsaved = replyWith("call Zelda", counting)
            assertEquals(saved.second, unsaved.second, "open question: saved and unsaved match")
            assertEquals(saved.first.map { it.substringBefore(" dest=") }, unsaved.first.map { it.substringBefore(" dest=") },
                "the same commands run for a saved and an unsaved name")
            assertEquals(0, lookups, "the saved-name check is never asked while locked")
        } finally {
            com.kernel.ai.core.skills.intent.LockedActionGate.install(locked = { false }, optIn = { false })
        }
    }

    @Test
    fun `#2979 round 6 - chat, a bare navigate answer asks again and runs nothing`() = runTest(dispatcher) {
        useRealValidators()
        every { skillRegistry.get(any()) } answers { recorder(firstArg()) }
        val (ran, open) = replyWith("navigate", SavedNameCheck { false })
        assertTrue(open, "the destination question is asked again")
        assertFalse(ran.any { it.startsWith("navigate_to") }, "nothing navigates: $ran")
    }

    @Test
    fun `#3403 - chat, another command while a time question is open runs, and sets no alarm`() = runTest(dispatcher) {
        useRealValidators()
        every { skillRegistry.get(any()) } answers { recorder(firstArg()) }
        val vm = createViewModel(contractRouter, SavedNameCheck { false })
        advanceUntilIdle()
        for ((reply, ran) in listOf("Cancel my noon alarm" to "cancel_alarm", "midday" to "set_alarm")) {
            vm.onInputChanged("set an alarm for 12")
            vm.sendMessage()
            advanceUntilIdle()
            assertEquals("time_of_day", slotFillerManager.pendingRequestFor(convId)?.missingSlot?.name)
            executed.clear()
            vm.onInputChanged(reply)
            vm.sendMessage()
            advanceUntilIdle()
            assertEquals(1, executed.size, "$executed")
            assertTrue(executed.single().contains(ran), "$reply: $executed")
            assertNull(slotFillerManager.pendingRequestFor(convId))
        }
    }

    @Test
    fun `#3403 - chat, backing out of an alarm question with its noun ends the question and runs nothing`() = runTest(dispatcher) {
        useRealValidators()
        every { skillRegistry.get(any()) } answers { recorder(firstArg()) }
        val vm = createViewModel(contractRouter, SavedNameCheck { false })
        advanceUntilIdle()
        for ((question, reply) in listOf("set an alarm for 7" to "cancel the alarm", "set an alarm for 7" to "no, cancel that alarm", "set a timer" to "cancel the timer")) {
            vm.onInputChanged(question)
            vm.sendMessage()
            advanceUntilIdle()
            assertTrue(slotFillerManager.hasPendingFor(convId), question)
            vm.onInputChanged(reply)
            vm.sendMessage()
            advanceUntilIdle()
            assertEquals(emptyList<String>(), executed, "$question | $reply")
            assertFalse(slotFillerManager.hasPendingFor(convId), "$question | $reply")
        }
    }
}
