package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.memory.dao.QuickActionDao
import com.kernel.ai.core.memory.entity.QuickActionEntity
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.placeReplyRunsOtherCommandWithoutLookup
import com.kernel.ai.core.skills.slot.isPlaceSlot
import com.kernel.ai.core.skills.slot.SlotValidationRegistry
import com.kernel.ai.core.voice.StartListeningCuePlayer
import com.kernel.ai.core.voice.VoiceInputController
import com.kernel.ai.core.voice.VoiceOutputController
import com.kernel.ai.core.voice.VoiceOutputPreferences
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import com.kernel.ai.core.skills.intent.LockedActionGate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * #2979: in Quick Actions a refused destination opens its question, and the next reply is its answer. The router here has
 * the production intent contracts (ActionsViewModelTest uses a router without them). All places are made up.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActionsDestinationQuestionTest {

    private val dispatcher = StandardTestDispatcher()

    private val quickIntentRouter = spyk(QuickIntentRouter(intentContractRegistry = IntentContractRegistry()))
    private val skillRegistry: SkillRegistry = mockk()
    private val quickActionDao: QuickActionDao = mockk()
    private val voiceInputController: VoiceInputController = mockk()
    private val voiceOutputController: VoiceOutputController = mockk()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val startListeningCuePlayer: StartListeningCuePlayer = mockk(relaxed = true)
    private val voiceInputPreferences: com.kernel.ai.core.voice.VoiceInputPreferences = mockk(relaxed = true)
    private val insertedActions = mutableListOf<QuickActionEntity>()
    private val spokenResponsesEnabled = MutableStateFlow(false)
    private val runIntent = CapturingRunIntent()
    private val savedContacts = mutableSetOf<String>()

    private lateinit var viewModel: ActionsViewModel

    private val tooLong = "one two three four five six seven eight nine ten eleven twelve thirteen"

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
        every { quickActionDao.observeAll() } returns flowOf(emptyList())
        coEvery { quickActionDao.insert(capture(insertedActions)) } just Runs
        every { voiceInputController.events } returns emptyFlow()
        every { voiceInputController.stopListening() } just Runs
        coEvery { voiceInputController.prewarm() } just Runs
        every { voiceOutputController.events } returns emptyFlow()
        every { voiceOutputController.stop() } just Runs
        every { voiceOutputPreferences.spokenResponsesEnabled } returns spokenResponsesEnabled
        every { voiceOutputPreferences.placeDidYouMeanEnabled } returns flowOf(false)
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntent
                else -> null
            }
        }
        viewModel = ActionsViewModel(
            quickIntentRouter = quickIntentRouter,
            slotValidationRegistry = SlotValidationRegistry(),
            skillRegistry = skillRegistry,
            quickActionDao = quickActionDao,
            speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
            voiceInputController = voiceInputController,
            voiceOutputController = voiceOutputController,
            voiceOutputPreferences = voiceOutputPreferences,
            startListeningCuePlayer = startListeningCuePlayer,
            voiceInputPreferences = voiceInputPreferences,
            kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
            savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { it in savedContacts },
        )
    }

    @AfterEach
    fun tearDown() {
        insertedActions.clear()
        runIntent.calls.clear()
        savedContacts.clear()
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    @Test
    fun `a refused destination in Quick Actions opens the question and the reply is the destination`() = runTest(dispatcher) {
        viewModel.executeAction("navigate to $tooLong")
        advanceUntilIdle()

        assertEquals("destination", viewModel.pendingSlot.value?.request?.missingSlot?.name)
        assertEquals(0, runIntent.calls.size)

        viewModel.onSlotReply("Taupo")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals("navigate_to", runIntent.calls.last().arguments["intent_name"])
        assertEquals("Taupo", runIntent.calls.last().arguments["destination"])
    }

    @Test
    fun `never mind in Quick Actions ends the destination question and navigates nowhere`() = runTest(dispatcher) {
        viewModel.executeAction("navigate to $tooLong")
        advanceUntilIdle()
        assertEquals("destination", viewModel.pendingSlot.value?.request?.missingSlot?.name, "question must be open first")

        viewModel.onSlotReply("never mind")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(0, runIntent.calls.size)
    }

    @Test
    fun `a navigate reply with its own destination fills the question as Taupo in Quick Actions`() = runTest(dispatcher) {
        viewModel.executeAction("navigate to $tooLong")
        advanceUntilIdle()

        viewModel.onSlotReply("navigate to Taupo")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals("Taupo", runIntent.calls.last().arguments["destination"])
    }

    @Test
    fun `a timer reply drops the destination question in Quick Actions and runs as the timer`() = runTest(dispatcher) {
        viewModel.executeAction("navigate to $tooLong")
        advanceUntilIdle()

        viewModel.onSlotReply("set a timer for 5 minutes")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals("set_timer", runIntent.calls.last().arguments["intent_name"])
    }

    @Test
    fun `cancel navigation in Quick Actions ends the destination question and navigates nowhere`() = runTest(dispatcher) {
        viewModel.executeAction("navigate to $tooLong")
        advanceUntilIdle()

        viewModel.onSlotReply("cancel navigation")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(0, runIntent.calls.size)
    }

    /** #3022 beside #3020: a command that is taken back is no destination, and it runs nothing. */
    @Test
    fun `a taken back command in Quick Actions drops the destination question and runs nothing`() = runTest(dispatcher) {
        for (phrase in listOf("delete all my alarms, no don't", "call mum, no don't")) {
            viewModel.executeAction("navigate to $tooLong")
            advanceUntilIdle()

            viewModel.onSlotReply(phrase)
            advanceUntilIdle()

            assertNull(viewModel.pendingSlot.value, phrase)
            assertEquals(0, runIntent.calls.size, phrase)
            assertEquals("OK, I haven't done anything.", insertedActions.last().resultText, phrase)
        }
    }

    private class CapturingRunIntent : Skill {
        val calls = mutableListOf<SkillCall>()

        override val name: String = "run_intent"
        override val description: String = "Run intent"
        override val schema: SkillSchema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult {
            calls += call
            return SkillResult.Success("Executed ${call.arguments["intent_name"]}")
        }
    }

    @Test
    fun `a place question the cap ends in Quick Actions says OK, I'll leave that, runs nothing, and the next reply does not reopen it`() = runTest(dispatcher) {
        viewModel.executeAction("navigate to $tooLong")
        advanceUntilIdle()
        repeat(2) {
            viewModel.onSlotReply(tooLong)
            advanceUntilIdle()
        }
        assertEquals("destination", viewModel.pendingSlot.value?.request?.missingSlot?.name, "open after two misses")

        viewModel.onSlotReply(tooLong)
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals("OK, I'll leave that.", insertedActions.last().resultText)
        assertEquals(0, runIntent.calls.size)

        viewModel.onSlotReply("Taupo")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value, "the next reply must not reopen it")
        assertTrue(runIntent.calls.none { it.arguments["destination"] == "Taupo" })
    }

    @Test
    fun `sweep - each place name answers the destination question in Quick Actions as the place, and runs nothing else`() = runTest(dispatcher) {
        val failures = mutableListOf<String>()
        for (name in PlaceReplySweep.placeNames) {
            runIntent.calls.clear()
            viewModel.executeAction("navigate to $tooLong")
            advanceUntilIdle()
            viewModel.onSlotReply(name)
            advanceUntilIdle()
            val navigations = runIntent.calls.filter { it.arguments["intent_name"] == "navigate_to" }
            val others = runIntent.calls.filter { it.arguments["intent_name"] != "navigate_to" }
            if (others.isNotEmpty() || navigations.size != 1 || navigations.single().arguments["destination"] != name) {
                failures += "'$name' ran ${runIntent.calls.map { it.arguments["intent_name"] }}"
            }
        }
        println("SWEEP quickactions places=${PlaceReplySweep.placeNames.size} failures=${failures.size} ${failures.take(20)}")
        assertTrue(failures.isEmpty(), "place names that ran something else: $failures")
    }

    @Test
    fun `sweep - each command as the reply in Quick Actions drops the destination question and runs nothing as a place`() = runTest(dispatcher) {
        val failures = mutableListOf<String>()
        // Only commands the real router reads as a command are swept. A reply it cannot read ("text mum") is still read as
        // the place, as before (reported as an exception in the PR); the count of those is printed.
        val sweepRouter = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())
        val routed = PlaceReplySweep.commandReplies.filter { sweepRouter.route(it) !is QuickIntentRouter.RouteResult.FallThrough }
        val unrouted = PlaceReplySweep.commandReplies - routed.toSet()
        println("SWEEP quickactions unrouted=${unrouted.size} ${unrouted.take(100)}")
        // The shape rule decides which replies are commands; the others are places and are swept as names above.
        val commands = routed.filter { placeReplyRunsOtherCommandWithoutLookup(it, sweepRouter.route(it), "navigate_to", "destination") }
        for (command in commands) {
            runIntent.calls.clear()
            viewModel.executeAction("navigate to $tooLong")
            advanceUntilIdle()
            viewModel.onSlotReply(command)
            advanceUntilIdle()
            val asPlace = runIntent.calls.any { it.arguments["intent_name"] == "navigate_to" }
            // The command may open its own question (set a timer asks how long): only a place question still open is a failure.
            val openPlace = viewModel.pendingSlot.value?.request?.let { isPlaceSlot(it.missingSlot.name) } == true
            if (openPlace || asPlace) {
                failures += "'$command' openPlace=$openPlace asPlace=$asPlace"
            }
            viewModel.onSlotReply("never mind")
            advanceUntilIdle()
        }
        println("SWEEP quickactions commands=${commands.size} kept_as_place=${routed.size - commands.size} failures=${failures.size} ${failures.take(20)}")
        assertTrue(failures.isEmpty(), "commands kept as places or left the question open: $failures")
    }

    @Test
    fun `round 4 - the commands that must run run in Quick Actions, and no destination is navigated`() = runTest(dispatcher) {
        val failures = mutableListOf<String>()
        for (command in ROUND4_MUST_RUN) {
            runIntent.calls.clear()
            viewModel.executeAction("navigate to $tooLong")
            advanceUntilIdle()
            viewModel.onSlotReply(command)
            advanceUntilIdle()
            val openPlace = viewModel.pendingSlot.value?.request?.let { isPlaceSlot(it.missingSlot.name) } == true
            val navigated = runIntent.calls.any { it.arguments["intent_name"] == "navigate_to" }
            if (openPlace || navigated) failures += "'$command' openPlace=$openPlace navigated=$navigated"
            viewModel.onSlotReply("never mind")
            advanceUntilIdle()
        }
        assertTrue(failures.isEmpty(), "commands that must run were taken as the place: $failures")
    }

    @Test
    fun `#2979 round 6 - in Quick Actions a call to a saved name runs, and a call to an unsaved name stays the place`() = runTest(dispatcher) {
        savedContacts += "Nicola"
        viewModel.executeAction("navigate to $tooLong")
        advanceUntilIdle()
        viewModel.onSlotReply("call Nicola")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value)
        assertEquals("make_call", runIntent.calls.last().arguments["intent_name"])
    }

    @Test
    fun `#2979 round 6 - in Quick Actions a call to a family word runs with no contact list`() = runTest(dispatcher) {
        viewModel.executeAction("navigate to $tooLong")
        advanceUntilIdle()
        viewModel.onSlotReply("call mum")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value)
        assertEquals("make_call", runIntent.calls.last().arguments["intent_name"])
    }

    @Test
    fun `#3403 - in Quick Actions another command while a time question is open runs, and sets no alarm`() = runTest(dispatcher) {
        for ((reply, ran) in listOf("Cancel my noon alarm" to "cancel_alarm", "midday" to "set_alarm")) {
            viewModel.executeAction("set an alarm for 12")
            advanceUntilIdle()
            assertEquals("time_of_day", viewModel.pendingSlot.value?.request?.missingSlot?.name)
            runIntent.calls.clear()
            viewModel.onSlotReply(reply)
            advanceUntilIdle()
            assertNull(viewModel.pendingSlot.value)
            assertEquals(listOf(ran), runIntent.calls.map { it.arguments["intent_name"] }, reply)
        }
    }

    @Test
    fun `#3403 - in Quick Actions backing out of an alarm question with its noun ends the question and runs nothing`() = runTest(dispatcher) {
        for ((question, reply) in listOf("set an alarm for 7" to "cancel the alarm", "set an alarm for 7" to "no, cancel that alarm", "set a timer" to "cancel the timer")) {
            viewModel.executeAction(question)
            advanceUntilIdle()
            assertTrue(viewModel.pendingSlot.value != null, question)
            viewModel.onSlotReply(reply)
            advanceUntilIdle()
            assertNull(viewModel.pendingSlot.value, "$question | $reply")
            assertEquals(0, runIntent.calls.size, "$question | $reply")
            assertEquals("OK, cancelled.", insertedActions.last().resultText)
        }
    }

    @Test
    fun `#2979 round 6 - in Quick Actions without the saved name, call Nicola is the place`() = runTest(dispatcher) {
        viewModel.executeAction("navigate to $tooLong")
        advanceUntilIdle()
        viewModel.onSlotReply("call Nicola")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value)
        assertEquals("navigate_to", runIntent.calls.last().arguments["intent_name"])
        assertEquals("call Nicola", runIntent.calls.last().arguments["destination"])
    }

    @Test
    fun `#2979 round 6 - in Quick Actions, locked, a saved and an unsaved name give the same answer and no lookup runs`() = runTest(dispatcher) {
        var lookups = 0
        val counting = com.kernel.ai.core.skills.natives.SavedNameCheck { lookups++; it == "Nicola" }
        com.kernel.ai.core.skills.intent.LockedActionGate.install(locked = { true }, optIn = { false })
        try {
            viewModel = ActionsViewModel(
                quickIntentRouter = quickIntentRouter,
                slotValidationRegistry = SlotValidationRegistry(),
                skillRegistry = skillRegistry,
                quickActionDao = quickActionDao,
                speechStopCoordinator = com.kernel.ai.core.voice.SpeechStopCoordinator(io.mockk.mockk(relaxed = true)),
                voiceInputController = voiceInputController,
                voiceOutputController = voiceOutputController,
                voiceOutputPreferences = voiceOutputPreferences,
                startListeningCuePlayer = startListeningCuePlayer,
                voiceInputPreferences = voiceInputPreferences,
                kokoroBackgroundWarmUp = io.mockk.mockk(relaxed = true),
                savedNameCheck = counting,
            )
            viewModel.executeAction("navigate to $tooLong")
            advanceUntilIdle()
            viewModel.onSlotReply("call Nicola")
            advanceUntilIdle()
            val savedCalls = runIntent.calls.map { it.arguments["intent_name"] }
            val savedOpen = viewModel.pendingSlot.value != null
            runIntent.calls.clear()
            viewModel.executeAction("navigate to $tooLong")
            advanceUntilIdle()
            viewModel.onSlotReply("call Zelda")
            advanceUntilIdle()
            assertEquals(savedOpen, viewModel.pendingSlot.value != null, "saved and unsaved: the question is open or closed alike")
            assertEquals(savedCalls, runIntent.calls.map { it.arguments["intent_name"] }, "the same intents run")
            assertEquals(0, lookups, "the saved-name check is never asked while locked")
        } finally {
            com.kernel.ai.core.skills.intent.LockedActionGate.install(locked = { false }, optIn = { false })
        }
    }

    private fun quickActionsEmergency(locked: Boolean) = runTest(dispatcher) {
        LockedActionGate.install(locked = { locked }, optIn = { false })
        try {
            for (phrase in listOf("call 111", "call one one one", "call triple one", "call 112", "call 911", "call 000",
                "help! call 111", "call 111 and unlock the door", "turn on the lights and call 111",
                "he's not breathing call 1:11", "I need an ambulance", "call the police")) {
                runIntent.calls.clear()
                val insertedBefore = insertedActions.size
                viewModel.executeAction("navigate to $tooLong")
                advanceUntilIdle()
                viewModel.onSlotReply(phrase)
                advanceUntilIdle()
                val intents = runIntent.calls.map { it.arguments["intent_name"] }
                // A joined request (Clauses) is handed to chat, where the emergency rule runs it; a single call runs here.
                val handedToChat = insertedActions.drop(insertedBefore).any { it.userQuery == phrase }
                assertTrue(intents.contains("make_call") || handedToChat, "'$phrase' (locked=$locked) makes the emergency call: $intents")
                assertFalse(intents.contains("navigate_to"), "'$phrase' (locked=$locked) does not navigate: $intents")
                assertNull(viewModel.pendingSlot.value, "'$phrase' (locked=$locked) drops the question")
            }
            for (phrase in listOf("111 Queen Street", "Police Museum", "Fire Station Cafe", "Emergency Services Memorial")) {
                runIntent.calls.clear()
                viewModel.executeAction("navigate to $tooLong")
                advanceUntilIdle()
                viewModel.onSlotReply(phrase)
                advanceUntilIdle()
                assertFalse(runIntent.calls.any { it.arguments["intent_name"] == "make_call" }, "'$phrase' is a place, not a call")
            }
        } finally {
            LockedActionGate.install(locked = { false }, optIn = { false })
        }
    }

    @Test
    fun `#3031 Quick Actions, unlocked, emergency phrases are the emergency call and places stay places`() = quickActionsEmergency(false)

    @Test
    fun `#3031 Quick Actions, locked, emergency phrases are the emergency call and places stay places`() = quickActionsEmergency(true)
}
