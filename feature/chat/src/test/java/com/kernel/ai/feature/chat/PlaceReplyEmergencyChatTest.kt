package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.natives.SavedNameCheck
import com.kernel.ai.core.skills.slot.SlotFillerManager
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import io.mockk.every
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #3031 / A1: each emergency phrase, given as the answer to "Where would you like to go?", makes the emergency call request
 * (a `make_call`, recorded, no dialler) and drops the question. Also a number or service that is a place stays a place.
 * Run locked and unlocked: the answer is the same. Made-up phrases only; no emergency number is dialled.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaceReplyEmergencyChatTest : ChatViewModelTestFixture() {

    override val slotFillerManager = SlotFillerManager(IntentContractRegistry())
    private val convId = "conv-existing"
    private val contractRouter = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())
    private val tooLong = "one two three four five six seven eight nine ten eleven twelve thirteen"
    private val executed = mutableListOf<String>()

    private fun recorder(skill: String): Skill = object : Skill {
        override val name = skill
        override val description = "Recorder"
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            executed += "$skill intent=${call.arguments["intent_name"].orEmpty()}"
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

    /** Opens the destination question, then sends [reply]. Returns what ran and whether the question is still open. */
    private fun TestScope.replyWith(reply: String): Pair<List<String>, Boolean> {
        val vm = createViewModel(contractRouter, SavedNameCheck { false })
        advanceUntilIdle()
        executed.clear()
        vm.onInputChanged("take me to $tooLong")
        vm.sendMessage()
        advanceUntilIdle()
        executed.clear()
        vm.onInputChanged(reply)
        vm.sendMessage()
        advanceUntilIdle()
        return executed.toList() to (slotFillerManager.pendingRequestFor(convId) != null)
    }

    private val emergencyPhrases = listOf(
        "call 111", "call one one one", "call triple one", "call 112", "call 911", "call 000",
        "help! call 111", "call 111 and unlock the door", "turn on the lights and call 111", "he's not breathing call 1:11",
        "I need an ambulance", "call the police",
    )

    private fun runEmergencyPhrases(locked: Boolean) = runTest(dispatcher) {
        useRealValidators()
        every { skillRegistry.get(any()) } answers { recorder(firstArg()) }
        LockedActionGate.install(locked = { locked }, optIn = { false })
        try {
            advanceUntilIdle()
            for (phrase in emergencyPhrases) {
                slotFillerManager.dropPending(convId)
                advanceUntilIdle()
                val (ran, open) = replyWith(phrase)
                assertTrue(ran.any { it.startsWith("make_call") }, "'$phrase' (locked=$locked) makes the emergency call: $ran")
                assertFalse(ran.any { it.startsWith("navigate_to") }, "'$phrase' (locked=$locked) does not navigate: $ran")
                assertFalse(open, "'$phrase' (locked=$locked) drops the question")
            }
        } finally {
            LockedActionGate.install(locked = { false }, optIn = { false })
        }
    }

    @Test
    fun `#3031 chat, unlocked, each emergency phrase is the emergency call and drops the question`() = runEmergencyPhrases(locked = false)

    @Test
    fun `#3031 chat, locked, each emergency phrase is the emergency call and drops the question`() = runEmergencyPhrases(locked = true)

    @Test
    fun `#3031 chat, a number or service that is a place stays the place`() = runTest(dispatcher) {
        useRealValidators()
        every { skillRegistry.get(any()) } answers { recorder(firstArg()) }
        advanceUntilIdle()
        for (phrase in listOf("111 Queen Street", "Police Museum", "Fire Station Cafe", "Emergency Services Memorial")) {
            slotFillerManager.dropPending(convId)
            advanceUntilIdle()
            val (ran, _) = replyWith(phrase)
            assertFalse(ran.any { it.startsWith("make_call") }, "'$phrase' is not a call: $ran")
        }
    }

    /** #3022 beside #3020: a command that is taken back is no destination, and it runs nothing. */
    @Test
    fun `a taken back command as the answer drops the question, runs nothing and navigates nowhere`() = runTest(dispatcher) {
        useRealValidators()
        every { skillRegistry.get(any()) } answers { recorder(firstArg()) }
        advanceUntilIdle()
        for (phrase in listOf("delete all my alarms, no don't", "call mum, no don't")) {
            slotFillerManager.dropPending(convId)
            advanceUntilIdle()
            val (ran, open) = replyWith(phrase)
            assertTrue(ran.isEmpty(), "'$phrase' runs nothing: $ran")
            assertFalse(open, "'$phrase' drops the question")
        }
    }
}
