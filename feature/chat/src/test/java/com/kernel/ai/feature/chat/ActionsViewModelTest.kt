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
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ActionsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private val quickIntentRouter = spyk(QuickIntentRouter())
    private val skillRegistry: SkillRegistry = mockk()
    private val quickActionDao: QuickActionDao = mockk()
    private val voiceInputController: VoiceInputController = mockk()
    private val voiceOutputController: VoiceOutputController = mockk()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val startListeningCuePlayer: StartListeningCuePlayer = mockk(relaxed = true)
    private val voiceInputPreferences: com.kernel.ai.core.voice.VoiceInputPreferences = mockk(relaxed = true)
    private val insertedActions = mutableListOf<QuickActionEntity>()
    private val spokenResponsesEnabled = MutableStateFlow(false)

    private lateinit var viewModel: ActionsViewModel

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
                "run_intent" -> CapturingRunIntentSkill.default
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
                savedNameCheck = com.kernel.ai.core.skills.natives.SavedNameCheck { false },
        )
    }

    /** Asks [first] in Quick Actions, answers [reply], and gives the params of the call that runs. */
    private fun kotlinx.coroutines.test.TestScope.askThenReply(first: String, reply: String): Map<String, String> {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers { runIntentSkill.takeIf { firstArg<String>() == "run_intent" } }
        viewModel.executeAction(first)
        advanceUntilIdle()
        assertNotNull(viewModel.pendingSlot.value)
        viewModel.onSlotReply(reply)
        advanceUntilIdle()
        return runIntentSkill.calls.single().arguments
    }

    @Test
    fun `the day after tomorrow answers What day in two days (#3240)`() = runTest(dispatcher) {
        val call = askThenReply("Add dentist to my calendar", "the day after tomorrow")
        assertEquals("create_calendar_event", call["intent_name"])
        val date = com.kernel.ai.core.skills.natives.resolveCalendarDateReplyOnDevice(call.getValue("date"))
        assertEquals(java.time.LocalDate.now().plusDays(2), date)
    }

    @Test
    fun `the day after tomorrow in the reminder answer is its day (#3240)`() = runTest(dispatcher) {
        val call = askThenReply("Set a reminder", "ring mum the day after tomorrow at 8am")
        val day = java.time.LocalDate.now().plusDays(2).dayOfWeek.name.lowercase()
        assertEquals(listOf("add_reminder", "ring mum", day, "8:00"), listOf("intent_name", "item", "day", "time").map(call::get))
    }

    @Test
    fun `8am the day after tomorrow in the alarm answer is its day (#3240)`() = runTest(dispatcher) {
        val call = askThenReply("set alarm", "8am the day after tomorrow")
        val day = java.time.LocalDate.now().plusDays(2).dayOfWeek.name.lowercase()
        assertEquals(listOf("set_alarm", day, "8:00"), listOf("intent_name", "day", "time").map(call::get))
    }

    @Test
    fun `a split pm answers the time of a reminder and an alarm (#3369)`() = runTest(dispatcher) {
        assertEquals("21:00", askThenReply("remind me to ring Ana", "9 p m")["time"])
        assertEquals("21:00", askThenReply("set alarm", "9 30 p m").getValue("time").replace(":30", ":00"))
    }

    @Test
    fun `a spoken timer length with a bare second number keeps its minutes (#3368)`() {
        val router = com.kernel.ai.core.skills.QuickIntentRouter()
        fun seconds(said: String) = (router.route(VoiceCommandNormalizer.normalize(said)) as? com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.RegexMatch)
            ?.intent?.params?.get("duration_seconds")
        assertEquals(
            listOf("5400", "4800", "1020", "600", null),
            listOf("set a timer for an hour thirty", "set a timer for an hour twenty", "set us a seventeen mine timer", "chuck on a ten minute timer", "set a timer for one thirty").map(::seconds),
        )
    }

    @Test
    fun `the day after tomorrow at 7am in the alarm answer is its day (#3240)`() = runTest(dispatcher) {
        val call = askThenReply("set alarm", "the day after tomorrow at 7am")
        val day = java.time.LocalDate.now().plusDays(2).dayOfWeek.name.lowercase()
        assertEquals(listOf("set_alarm", day, "7:00"), listOf("intent_name", "day", "time").map(call::get))
    }

    @Test
    fun `8 the day after tomorrow in the alarm answer asks morning or evening and keeps the day (#3240)`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers { runIntentSkill.takeIf { firstArg<String>() == "run_intent" } }
        viewModel.executeAction("set alarm")
        advanceUntilIdle()
        viewModel.onSlotReply("8 the day after tomorrow")
        advanceUntilIdle()
        assertEquals("Morning or evening?", viewModel.pendingSlot.value?.request?.promptMessage)
        assertTrue(runIntentSkill.calls.isEmpty())

        viewModel.onSlotReply("morning")
        advanceUntilIdle()
        val day = java.time.LocalDate.now().plusDays(2).dayOfWeek.name.lowercase()
        assertEquals(listOf(day, "08:00"), listOf("day", "time").map(runIntentSkill.calls.single().arguments::get))
    }

    @Test
    fun `a typed remember sentence drops the open Which list question and runs as save_memory (#2551)`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("add to my list")
        advanceUntilIdle()
        viewModel.onSlotReply("milk")
        advanceUntilIdle()
        assertEquals("list_name", viewModel.pendingSlot.value?.request?.missingSlot?.name)

        viewModel.onSlotReply("Jandal, remember my passport is in the drawer")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals("save_memory", runIntentSkill.calls.last().arguments["intent_name"])
        assertEquals("my passport is in the drawer", runIntentSkill.calls.last().arguments["content"])
    }

    @Test
    fun `a short remember reply is still the list name in Actions, as in chat (#2551)`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("add to my list")
        advanceUntilIdle()
        viewModel.onSlotReply("milk")
        advanceUntilIdle()

        viewModel.onSlotReply("remember the milk")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(
            mapOf(
                "intent_name" to "add_to_list",
                "item" to "milk",
                "list_name" to "remember the milk",
            ),
            runIntentSkill.calls.single().arguments,
        )
    }

    /** #3031: the skill is a recorder, so nothing dials. */
    private fun runsOnly(contact: String) {
        val calls = CapturingRunIntentSkill.default.calls.map { it.arguments }
        assertEquals(listOf(mapOf("intent_name" to "make_call", "contact" to contact)), calls)
        assertNull(viewModel.pendingSlot.value)
    }

    @Test
    fun `an emergency call as a slot reply drops the question and runs (#3031)`() = runTest(dispatcher) {
        viewModel.executeAction("add to my list")
        advanceUntilIdle()
        viewModel.onSlotReply("milk")
        advanceUntilIdle()
        assertEquals("list_name", viewModel.pendingSlot.value?.request?.missingSlot?.name)

        viewModel.onSlotReply("he's not breathing call 1:11", InputMode.Voice)
        advanceUntilIdle()

        runsOnly("111")
    }

    @Test
    fun `a new emergency command is not ignored while a question is open (#3031)`() = runTest(dispatcher) {
        viewModel.executeAction("send a message")
        advanceUntilIdle()
        assertNotNull(viewModel.pendingSlot.value)

        viewModel.executeAction("ring triple one", InputMode.Voice)
        advanceUntilIdle()

        runsOnly("111")
    }

    @Test
    fun `an emergency in a dictated message stays text, a bare emergency call does not (#3031)`() = runTest(dispatcher) {
        viewModel.executeAction("send a message")
        advanceUntilIdle()
        viewModel.onSlotReply("Nick")
        advanceUntilIdle()
        viewModel.onSlotReply("I need an ambulance")
        advanceUntilIdle()
        assertEquals("I need an ambulance", CapturingRunIntentSkill.default.calls.single().arguments["message"])
        CapturingRunIntentSkill.default.reset()

        viewModel.executeAction("send a message")
        advanceUntilIdle()
        viewModel.onSlotReply("Nick")
        advanceUntilIdle()
        viewModel.onSlotReply("Call 111")
        advanceUntilIdle()
        runsOnly("111")
    }

    @Test
    fun `typed and voice verb-first arithmetic reach native intent execution`() = runTest(dispatcher) {
        viewModel.executeAction("Add twenty-five and fifteen")
        advanceUntilIdle()

        viewModel.executeAction("Divide one hundred by ten", InputMode.Voice)
        advanceUntilIdle()

        assertEquals(2, insertedActions.size)
        assertEquals("calculate_arithmetic", insertedActions[0].skillName)
        assertEquals("calculate_arithmetic", insertedActions[1].skillName)
        assertEquals(
            mapOf("intent_name" to "calculate_arithmetic", "expression" to "25 + 15"),
            CapturingRunIntentSkill.default.calls[0].arguments,
        )
        assertEquals(
            mapOf("intent_name" to "calculate_arithmetic", "expression" to "100 / 10"),
            CapturingRunIntentSkill.default.calls[1].arguments,
        )
    }

    @Test
    fun `a joined request from Quick Actions hands off to chat and runs no clause here (ADR 0023 step 2)`() = runTest(dispatcher) {
        val input = "set a timer for 5 minutes and turn on the torch"
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            if (firstArg<String>() == "run_intent") runIntentSkill else null
        }
        every { quickIntentRouter.route(input) } returns QuickIntentRouter.RouteResult.Clauses(
            input = input,
            clauses = listOf(
                QuickIntentRouter.RouteResult.Clauses.Clause(
                    "set a timer for 5 minutes",
                    QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("set_timer", mapOf("duration" to "5 minutes"))),
                ),
                QuickIntentRouter.RouteResult.Clauses.Clause(
                    "turn on the torch",
                    QuickIntentRouter.RouteResult.RegexMatch(QuickIntentRouter.MatchedIntent("toggle_flashlight_on", emptyMap())),
                ),
            ),
            handOff = null,
        )
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events += it }
        }

        viewModel.executeAction(input)
        advanceUntilIdle()

        assertEquals(emptyList<Any?>(), runIntentSkill.calls)
        assertEquals(
            listOf(ActionsViewModel.UiEvent.NavigateToChat(input, speakResponse = false)),
            events,
        )
    }

    @Test
    fun `a command for later from Quick Actions goes to chat, which asks, and runs nothing here (#2703)`() = runTest(dispatcher) {
        val input = "after lunch set a timer for 10 minutes"
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            if (firstArg<String>() == "run_intent") runIntentSkill else null
        }
        every { quickIntentRouter.route(input) } returns QuickIntentRouter().route(input)
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events += it }
        }

        viewModel.executeAction(input)
        advanceUntilIdle()

        assertEquals(emptyList<Any?>(), runIntentSkill.calls)
        assertEquals(listOf(ActionsViewModel.UiEvent.NavigateToChat(input, speakResponse = false)), events)
    }

    @Test
    fun `a forget request from Quick Actions hands off to chat and runs nothing here (#2581)`() = runTest(dispatcher) {
        val input = "forget that I'm allergic to nuts"
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            if (firstArg<String>() == "run_intent") runIntentSkill else null
        }
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events += it }
        }

        viewModel.executeAction(input)
        advanceUntilIdle()

        assertEquals("forget_memory_handoff", insertedActions.single().skillName)
        // #2960: the history must not keep what is to be forgotten.
        assertEquals("Forget a memory", insertedActions.single().userQuery)
        assertFalse(insertedActions.single().toString().contains("nuts"))

        // The undo goes the same way, with its own words.
        viewModel.executeAction("undo the forget")
        advanceUntilIdle()
        val undo = insertedActions.last()
        assertEquals(listOf("Undo a forget", "undo_forget_handoff", "Opening Jandal to bring that back…"), listOf(undo.userQuery, undo.skillName, undo.resultText))
        assertEquals(emptyList<Any?>(), runIntentSkill.calls)
        events.removeLast()
        assertEquals(emptyList<Any?>(), runIntentSkill.calls)
        assertEquals(
            listOf(ActionsViewModel.UiEvent.NavigateToChat(input, speakResponse = false)),
            events,
        )
    }

    @Test
    fun `missing custom place list hands Quick Actions request to chat`() = runTest(dispatcher) {
        val input = "what do I need from the garden centre"
        val runIntentSkill = object : Skill {
            override val name = "run_intent"
            override val description = "Run a native intent"
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult =
                SkillResult.Failure(
                    "get_list_items",
                    "I couldn't find a list called \"garden centre\".",
                    fallThroughToModel = true,
                )
        }
        every { skillRegistry.get(any()) } answers {
            if (firstArg<String>() == "run_intent") runIntentSkill else null
        }
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events += it }
        }

        viewModel.executeAction(input)
        advanceUntilIdle()

        assertEquals("llm_fallthrough", insertedActions.single().skillName)
        assertEquals(input, insertedActions.single().userQuery)
        assertEquals(
            listOf(ActionsViewModel.UiEvent.NavigateToChat(input, speakResponse = false)),
            events,
        )
    }

    @Test
    fun `weather place with no match hands Quick Actions request to chat`() = runTest(dispatcher) {
        // #2431: the weather fall-through is handed to chat; chat re-runs the request and reads the geocoder's memo.
        val input = "what's the weather like in Game of Thrones"
        val runIntentSkill = object : Skill {
            override val name = "run_intent"
            override val description = "Run a native intent"
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult =
                SkillResult.Failure(
                    "get_weather_gps",
                    "I couldn't find that location for weather.",
                    fallThroughToModel = true,
                    technicalDetail = "get_weather: no place matched \"Game of Thrones\"",
                )
        }
        every { skillRegistry.get(any()) } answers {
            if (firstArg<String>() == "run_intent") runIntentSkill else null
        }
        val events = mutableListOf<ActionsViewModel.UiEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events += it }
        }

        viewModel.executeAction(input)
        advanceUntilIdle()

        assertEquals("llm_fallthrough", insertedActions.single().skillName)
        assertEquals(
            listOf(ActionsViewModel.UiEvent.NavigateToChat(input, speakResponse = false)),
            events,
        )
    }

    @AfterEach
    fun tearDown() {
        insertedActions.clear()
        CapturingRunIntentSkill.default.reset()
        Dispatchers.resetMain()
        unmockkStatic(Log::class)
    }

    @Test
    fun `send sms bare flow asks for contact then message before executing`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("send a message")
        advanceUntilIdle()

        assertEquals("Who do you want to send a message to?", viewModel.pendingSlot.value?.request?.promptMessage)
        assertEquals(0, insertedActions.size)
        assertEquals(0, runIntentSkill.calls.size)

        viewModel.onSlotReply("Nick")
        advanceUntilIdle()

        val pendingMessage = viewModel.pendingSlot.value
        assertNotNull(pendingMessage)
        assertEquals("message", pendingMessage?.request?.missingSlot?.name)
        assertEquals("What would you like to say to Nick?", pendingMessage?.request?.promptMessage)
        assertEquals(0, insertedActions.size)
        assertEquals(0, runIntentSkill.calls.size)

        viewModel.onSlotReply("Meet me at 5")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(1, insertedActions.size)
        assertEquals(1, runIntentSkill.calls.size)
        assertEquals(
            mapOf(
                "intent_name" to "send_sms",
                "contact" to "Nick",
                "message" to "Meet me at 5",
            ),
            runIntentSkill.calls.single().arguments,
        )
        assertEquals("send a message", insertedActions.single().userQuery)
        assertEquals("send_sms", insertedActions.single().skillName)
        assertEquals("Executed send_sms", insertedActions.single().resultText)
        assertEquals(true, insertedActions.single().isSuccess)
    }

    @Test
    fun `contact recovery failure keeps the named prompt out of persisted quick action spoken summary`() = runTest(dispatcher) {
        val runIntentSkill = object : Skill {
            override val name = "run_intent"
            override val description = "Run a native intent"
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult = SkillResult.Failure(
                skillName = "run_intent",
                error = "I don't know who Nick is yet. Add them in Tools, People and Contacts.",
                technicalDetail = "Unresolved contact: send_sms",
                actions = listOf(
                    com.kernel.ai.core.skills.SettingsAction(
                        label = "Add Nick",
                        deepLink = com.kernel.ai.core.skills.SettingsDeepLink(
                            destination = com.kernel.ai.core.skills.ContactLookupRecovery.PEOPLE_DESTINATION,
                        ),
                    ),
                ),
            )
        }
        every { skillRegistry.get(any()) } answers {
            if (firstArg<String>() == "run_intent") runIntentSkill else null
        }

        viewModel.executeAction("send a message")
        advanceUntilIdle()
        viewModel.onSlotReply("Nick")
        advanceUntilIdle()
        viewModel.onSlotReply("Meet me at 5")
        advanceUntilIdle()

        assertEquals(1, insertedActions.size)
        assertEquals("send a message", insertedActions.single().userQuery)
        assertEquals(null, insertedActions.single().spokenSummary)
     }

    @Test
    fun `unknown contact in the send sms slot flow ends with the contacts reply, not a re-ask`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill(
            responder = {
                com.kernel.ai.core.skills.ContactLookupRecovery.notFoundResult("send_sms", "Zorblax")
            },
        )
        every { skillRegistry.get(any()) } answers {
            if (firstArg<String>() == "run_intent") runIntentSkill else null
        }

        viewModel.executeAction("send a message")
        advanceUntilIdle()
        viewModel.onSlotReply("Zorblax")
        advanceUntilIdle()
        viewModel.onSlotReply("hi")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(1, runIntentSkill.calls.size)
        assertEquals(1, insertedActions.size)
        assertEquals(false, insertedActions.single().isSuccess)
        assertEquals("Tap below to sort it.", insertedActions.single().resultText)
        assertEquals(
            "I couldn't find Zorblax in your contacts. Add them in Tools, People and Contacts.",
            viewModel.settingsActionState.value?.message,
        )
    }

    @Test
    fun `send email bare flow waits for contact subject and body before executing`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("send an email")
        advanceUntilIdle()

        assertEquals("Who would you like to email?", viewModel.pendingSlot.value?.request?.promptMessage)
        assertEquals(0, insertedActions.size)

        viewModel.onSlotReply("to Nick")
        advanceUntilIdle()

        assertEquals("subject", viewModel.pendingSlot.value?.request?.missingSlot?.name)
        assertEquals(
            "What's the subject of your email to Nick?",
            viewModel.pendingSlot.value?.request?.promptMessage,
        )
        assertEquals(0, insertedActions.size)
        assertEquals(0, runIntentSkill.calls.size)

        viewModel.onSlotReply("Weekend plans")
        advanceUntilIdle()

        assertEquals("body", viewModel.pendingSlot.value?.request?.missingSlot?.name)
        assertEquals("What would you like the email to say?", viewModel.pendingSlot.value?.request?.promptMessage)
        assertEquals(0, insertedActions.size)
        assertEquals(0, runIntentSkill.calls.size)

        viewModel.onSlotReply("Let's catch up on Saturday")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(1, insertedActions.size)
        assertEquals(1, runIntentSkill.calls.size)
        assertEquals(
            mapOf(
                "intent_name" to "send_email",
                "contact" to "Nick",
                "subject" to "Weekend plans",
                "body" to "Let's catch up on Saturday",
            ),
            runIntentSkill.calls.single().arguments,
        )
        assertEquals("send an email", insertedActions.single().userQuery)
        assertEquals("send_email", insertedActions.single().skillName)
        assertEquals("Executed send_email", insertedActions.single().resultText)
    }

    @Test
    fun `add to list flow preserves list-name reply for exact-first native resolution`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("add to my list")
        advanceUntilIdle()

        assertEquals("What would you like to add?", viewModel.pendingSlot.value?.request?.promptMessage)

        viewModel.onSlotReply("milk")
        advanceUntilIdle()

        assertEquals("list_name", viewModel.pendingSlot.value?.request?.missingSlot?.name)
        assertEquals("Which list should I add it to?", viewModel.pendingSlot.value?.request?.promptMessage)

        viewModel.onSlotReply("on my shopping list")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(
            mapOf(
                "intent_name" to "add_to_list",
                "item" to "milk",
                "list_name" to "on my shopping list",
            ),
            runIntentSkill.calls.single().arguments,
        )
    }

    @Test
    fun `explicitly named list add dispatches add_to_list with extracted arguments`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("Please add golden journey item to the list named Widget test")
        advanceUntilIdle()

        assertEquals(
            mapOf(
                "intent_name" to "add_to_list",
                "item" to "golden journey item",
                "list_name" to "Widget test",
            ),
            runIntentSkill.calls.single().arguments,
        )
        assertEquals("add_to_list", insertedActions.single().skillName)
        assertEquals(true, insertedActions.single().isSuccess)
    }
    @Test
    fun `list clarification direct reply is retained as the user-facing action result`() = runTest(dispatcher) {
        val clarification = "What would you like to add?"
        val runIntentSkill = object : Skill {
            override val name = "run_intent"
            override val description = "Run a native intent"
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult =
                SkillResult.DirectReply(clarification)
        }
        every { skillRegistry.get(any()) } answers {
            if (firstArg<String>() == "run_intent") runIntentSkill else null
        }

        viewModel.executeAction("Add an item to my shopping list", InputMode.Voice)
        advanceUntilIdle()

        assertEquals("add_to_list", insertedActions.single().skillName)
        assertEquals(clarification, insertedActions.single().resultText)
        assertEquals(true, insertedActions.single().isSuccess)
    }

    @Test
    fun `create list flow preserves leading words in list names`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("create a list")
        advanceUntilIdle()

        assertEquals("What would you like to call the list?", viewModel.pendingSlot.value?.request?.promptMessage)

        viewModel.onSlotReply("The Boys")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(
            mapOf(
                "intent_name" to "create_list",
                "list_name" to "The Boys",
            ),
            runIntentSkill.calls.single().arguments,
        )
    }

    @Test
    fun `shopping list replies preserve original names for exact-first resolution`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("add milk to my list")
        advanceUntilIdle()
        viewModel.onSlotReply("on my shopping list")
        advanceUntilIdle()

        assertEquals(
            mapOf(
                "intent_name" to "add_to_list",
                "item" to "milk",
                "list_name" to "on my shopping list",
            ),
            runIntentSkill.calls.single().arguments,
        )

        runIntentSkill.calls.clear()
        viewModel.executeAction("create a list")
        advanceUntilIdle()
        viewModel.onSlotReply("My Tasks")
        advanceUntilIdle()

        assertEquals(
            mapOf(
                "intent_name" to "create_list",
                "list_name" to "My Tasks",
            ),
            runIntentSkill.calls.single().arguments,
        )
    }

    @Test
    fun `blank slot reply cancels slot fill and inserts nothing`() = runTest(dispatcher) {
        viewModel.executeAction("send a message")
        advanceUntilIdle()

        assertNotNull(viewModel.pendingSlot.value)

        viewModel.onSlotReply("   ")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(0, insertedActions.size)
    }

    @Test
    fun `typed cancel word ends the open time question with a one-line reply and no action`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)
        viewModel.executeAction("Remind me to buy milk")
        advanceUntilIdle()
        assertEquals("time", viewModel.pendingSlot.value?.request?.missingSlot?.name)

        viewModel.onSlotReply("stop")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(listOf("OK, cancelled."), insertedActions.map { it.resultText })
        verify(exactly = 0) { quickIntentRouter.route("stop") }
        assertEquals(emptyList<SkillCall>(), runIntentSkill.calls)
    }

    @Test
    fun `third typed non-answer to the am or pm question ends the slot and the reply runs as a normal turn`() =
        runTest(dispatcher) {
            viewModel.executeAction("Remind me to buy milk tomorrow")
            advanceUntilIdle()
            viewModel.onSlotReply("this evening at 4")
            advanceUntilIdle()
            assertEquals("time_of_day", viewModel.pendingSlot.value?.request?.missingSlot?.name)

            viewModel.onSlotReply("hmm")
            viewModel.onSlotReply("banana")
            advanceUntilIdle()
            assertNotNull(viewModel.pendingSlot.value)

            viewModel.onSlotReply("what's the weather")
            advanceUntilIdle()
            assertNull(viewModel.pendingSlot.value)
            assertEquals("what's the weather", insertedActions.last().userQuery)
        }

    @Test
    fun `typed replies the reminder time cannot read count as misses and the third runs as a normal turn`() =
        runTest(dispatcher) {
            val runIntentSkill = CapturingRunIntentSkill()
            stubRunIntent(runIntentSkill)
            viewModel.executeAction("Remind me to buy milk")
            advanceUntilIdle()
            val openQuestion = requireNotNull(viewModel.pendingSlot.value).questionId
            viewModel.onSlotReply("Tell me a joke")
            advanceUntilIdle()
            assertEquals("time", viewModel.pendingSlot.value?.request?.missingSlot?.name)
            val firstMissQuestion = requireNotNull(viewModel.pendingSlot.value).questionId
            assertNotEquals(openQuestion, firstMissQuestion)

            viewModel.onSlotReply("banana")
            advanceUntilIdle()
            assertEquals("time", viewModel.pendingSlot.value?.request?.missingSlot?.name)
            assertNotEquals(firstMissQuestion, requireNotNull(viewModel.pendingSlot.value).questionId)
            assertTrue(insertedActions.isEmpty())

            viewModel.onSlotReply("what is the capital of France")
            advanceUntilIdle()
            assertNull(viewModel.pendingSlot.value)
            assertEquals("what is the capital of France", insertedActions.last().userQuery)
            assertEquals("llm_fallthrough", insertedActions.last().skillName)
            // Once to see if it is another command (#3403), once as the normal turn.
            verify(exactly = 2) { quickIntentRouter.route("what is the capital of France") }
            assertEquals(emptyList<SkillCall>(), runIntentSkill.calls)
        }

    @Test
    fun `executeAction is ignored while slot fill is pending`() = runTest(dispatcher) {
        viewModel.executeAction("send a message")
        advanceUntilIdle()

        val pendingBefore = viewModel.pendingSlot.value
        assertNotNull(pendingBefore)

        viewModel.executeAction("send an email")
        advanceUntilIdle()

        val pendingAfter = viewModel.pendingSlot.value
        assertNotNull(pendingAfter)
        assertEquals(pendingBefore?.request?.intentName, pendingAfter?.request?.intentName)
        assertEquals(pendingBefore?.request?.missingSlot?.name, pendingAfter?.request?.missingSlot?.name)
        assertEquals(pendingBefore?.request?.promptMessage, pendingAfter?.request?.promptMessage)
        assertEquals(0, insertedActions.size)
    }

    @Test
    fun `onSlotReply with no pending slot is a no op`() = runTest(dispatcher) {
        viewModel.onSlotReply("Nick")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(0, insertedActions.size)
    }

    @Test
    fun `sequential independent slot fills do not leak values`() = runTest(dispatcher) {
        // Complete open_app with app_name=Spotify
        viewModel.executeAction("launch an app")
        advanceUntilIdle()
        assertNotNull(viewModel.pendingSlot.value)
        assertEquals("app_name", viewModel.pendingSlot.value?.request?.missingSlot?.name)

        viewModel.onSlotReply("Spotify")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value)
        assertEquals(1, insertedActions.size)
        // Use the default run_intent skill (set up in setUp)
        assertEquals("Spotify", CapturingRunIntentSkill.default.calls[0].arguments["app_name"])

        // Then complete set_timer with duration_seconds
        CapturingRunIntentSkill.default.reset()
        insertedActions.clear()
        viewModel.executeAction("set a timer")
        advanceUntilIdle()
        assertNotNull(viewModel.pendingSlot.value)
        assertEquals("duration_seconds", viewModel.pendingSlot.value?.request?.missingSlot?.name)

        viewModel.onSlotReply("5 minutes")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value)
        assertEquals(1, insertedActions.size)
        // MUST NOT leak app_name from first slot fill
        assertNull(CapturingRunIntentSkill.default.calls[0].arguments["app_name"])
        assertEquals("300", CapturingRunIntentSkill.default.calls[0].arguments["duration_seconds"])
    }

    @Test
    fun `Quick Actions alarm answers 1900 hours and 20 o'clock complete with the clock (#2998)`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("set alarm")
        advanceUntilIdle()
        assertEquals("time", viewModel.pendingSlot.value?.request?.missingSlot?.name)
        viewModel.onSlotReply("1900 hours")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value)
        assertEquals("19:00", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `Quick Actions alarm answer that is not a clock is asked again and not stored (#3003)`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("set alarm")
        advanceUntilIdle()
        viewModel.onSlotReply("20 percent")
        advanceUntilIdle()
        assertEquals("time", viewModel.pendingSlot.value?.request?.missingSlot?.name)
        assertTrue(runIntentSkill.calls.isEmpty())
    }

    @Test
    fun `Quick Actions alarm answer cancel-led is cancelled and nothing is set (#3003)`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("set alarm")
        advanceUntilIdle()
        viewModel.onSlotReply("cancel the 8pm one")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value)
        assertTrue(runIntentSkill.calls.isEmpty())
    }

    @Test
    fun `Quick Actions alarm answer 20 o'clock completes with 20 00 (#2998)`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("set alarm")
        advanceUntilIdle()
        viewModel.onSlotReply("20 o'clock")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value)
        assertEquals("20:00", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `reminder time reply completes an item-first reminder without a day`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("Remind me to buy milk")
        advanceUntilIdle()
        assertEquals("time", viewModel.pendingSlot.value?.request?.missingSlot?.name)

        viewModel.onSlotReply("5 pm")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(
            mapOf(
                "intent_name" to "add_reminder",
                "item" to "buy milk",
                "time" to "17:00",
            ),
            runIntentSkill.calls.single().arguments,
        )
    }

    @Test
    fun `reminder item reply with a time keeps the item and completes without a time question`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("Set a reminder")
        advanceUntilIdle()
        assertEquals("item", viewModel.pendingSlot.value?.request?.missingSlot?.name)

        viewModel.onSlotReply("put the bins out at 5 pm")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(
            mapOf(
                "intent_name" to "add_reminder",
                "item" to "put the bins out",
                "time" to "17:00",
            ),
            runIntentSkill.calls.single().arguments,
        )
    }

    @Test
    fun `reminder item reply with a count keeps the count in the item and asks for the time`() = runTest(dispatcher) {
        viewModel.executeAction("Set a reminder")
        advanceUntilIdle()
        val itemQuestion = requireNotNull(viewModel.pendingSlot.value).questionId

        viewModel.onSlotReply("call 3 people")
        advanceUntilIdle()

        val pending = requireNotNull(viewModel.pendingSlot.value).request
        assertEquals("time", pending.missingSlot.name)
        assertEquals(mapOf("item" to "call 3 people"), pending.existingParams)
        assertNotEquals(itemQuestion, requireNotNull(viewModel.pendingSlot.value).questionId)
    }

    @Test
    fun `reminder item reply with a short day word keeps it in the item and asks for the time`() = runTest(dispatcher) {
        viewModel.executeAction("Set a reminder")
        advanceUntilIdle()

        viewModel.onSlotReply("put on sun cream")
        advanceUntilIdle()

        val pending = requireNotNull(viewModel.pendingSlot.value).request
        assertEquals("time", pending.missingSlot.name)
        assertEquals(mapOf("item" to "put on sun cream"), pending.existingParams)
    }

    @Test
    fun `bare set a reminder asks for the item without falling through to chat`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("Set a reminder")
        advanceUntilIdle()

        assertEquals("item", viewModel.pendingSlot.value?.request?.missingSlot?.name)
        assertEquals(0, insertedActions.size)
        assertEquals(0, runIntentSkill.calls.size)
    }

    @Test
    fun `incomplete reminder starts slot-fill without navigating to chat`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("Remind me to buy milk")
        advanceUntilIdle()

        // Slot-fill is active with time missing
        assertEquals("time", viewModel.pendingSlot.value?.request?.missingSlot?.name)
        assertEquals("add_reminder", viewModel.pendingSlot.value?.request?.intentName)
        assertEquals("buy milk", viewModel.pendingSlot.value?.request?.existingParams["item"])
        // No direct execution
        assertEquals(0, runIntentSkill.calls.size)
        // No fallthrough to chat/LLM (no llm_fallthrough entity inserted)
        assertEquals(0, insertedActions.size)
    }

    @Test
    fun `complete time-only reminder executes directly without slot-fill`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("Remind me to buy milk at 5 pm")
        advanceUntilIdle()

        // No pending slot — executed directly
        assertNull(viewModel.pendingSlot.value)
        assertEquals(1, runIntentSkill.calls.size)
    }

    @Test
    fun `combined reminder with next Monday at 5 pm fills all slots`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("Remind me to buy milk")
        advanceUntilIdle()
        assertEquals("time", viewModel.pendingSlot.value?.request?.missingSlot?.name)

        viewModel.onSlotReply("Next Monday at 5 pm")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(
            mapOf(
                "intent_name" to "add_reminder",
                "item" to "buy milk",
                "day" to "next monday",
                "time" to "17:00",
            ),
            runIntentSkill.calls.single().arguments,
        )
    }

    @Test
    fun `a date in the answer sets that date, and a number that is not a clock is asked again`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers { if (firstArg<String>() == "run_intent") runIntentSkill else null }

        viewModel.executeAction("Remind me to buy milk")
        advanceUntilIdle()
        viewModel.onSlotReply("20 percent")
        advanceUntilIdle()
        assertEquals("time", viewModel.pendingSlot.value?.request?.missingSlot?.name)
        assertEquals(0, runIntentSkill.calls.size)

        viewModel.onSlotReply("5 march")
        advanceUntilIdle()
        assertEquals("5 March", viewModel.pendingSlot.value?.request?.existingParams?.get("day"))
        assertEquals(0, runIntentSkill.calls.size)

        viewModel.onSlotReply("9am")
        advanceUntilIdle()
        assertEquals(
            mapOf("intent_name" to "add_reminder", "item" to "buy milk", "day" to "5 March", "time" to "9:00"),
            runIntentSkill.calls.single().arguments,
        )
    }

    @Test
    fun `reminder item reply with p m time keeps the day and completes with the time`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("Set a reminder")
        advanceUntilIdle()
        viewModel.onSlotReply("ring mum tomorrow at 5 p.m.")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals(
            mapOf(
                "intent_name" to "add_reminder",
                "item" to "ring mum",
                "day" to "tomorrow",
                "time" to "17:00",
            ),
            runIntentSkill.calls.single().arguments,
        )
    }

    @Test
    fun `reminder item reply that is only a p m time asks for the item again with the time kept`() = runTest(dispatcher) {
        viewModel.executeAction("Set a reminder")
        advanceUntilIdle()
        viewModel.onSlotReply("at 5 p.m.")
        advanceUntilIdle()

        val pending = requireNotNull(viewModel.pendingSlot.value).request
        assertEquals("item", pending.missingSlot.name)
        assertEquals(mapOf("time" to "17:00"), pending.existingParams)
    }

    @Test
    fun `reminder item reply with a bare hour on tomorrow asks morning or evening and keeps the day`() = runTest(dispatcher) {
        viewModel.executeAction("Set a reminder")
        advanceUntilIdle()
        viewModel.onSlotReply("ring mum tomorrow")
        advanceUntilIdle()
        viewModel.onSlotReply("this evening at 4")
        advanceUntilIdle()

        val pending = requireNotNull(viewModel.pendingSlot.value).request
        assertEquals("time_of_day", pending.missingSlot.name)
        assertEquals("ring mum", pending.existingParams["item"])
        assertEquals("tomorrow", pending.existingParams["day"])
        assertEquals("04:00", pending.existingParams["bare_time"])
    }

    @Test
    fun `reminder tonight then a bare hour reply runs with day today`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("Remind me to buy milk tonight")
        advanceUntilIdle()
        viewModel.onSlotReply("5 pm")
        advanceUntilIdle()

        val arguments = runIntentSkill.calls.single().arguments
        assertEquals("today", arguments["day"])
        assertEquals("17:00", arguments["time"])
    }

    @Test
    fun `reminder tonight then a bare hour and a no thanks runs at the pm hour and does not cancel`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)

        viewModel.executeAction("Remind me to buy milk tonight")
        advanceUntilIdle()
        viewModel.onSlotReply("3")
        advanceUntilIdle()
        viewModel.onSlotReply("No thanks")
        advanceUntilIdle()

        val arguments = runIntentSkill.calls.single().arguments
        assertEquals("today", arguments["day"])
        assertEquals("15:00", arguments["time"])
        assertTrue(insertedActions.none { it.resultText == "OK, cancelled." })
    }

    @Test
    fun `spoken reminder item keeps its number words when the reply has a day`() = runTest(dispatcher) {
        viewModel.executeAction("Set a reminder")
        advanceUntilIdle()
        viewModel.onSlotReply("buy one more tomorrow")
        advanceUntilIdle()

        val pending = requireNotNull(viewModel.pendingSlot.value).request
        assertEquals("time", pending.missingSlot.name)
        assertEquals("buy one more", pending.existingParams["item"])
        assertEquals("tomorrow", pending.existingParams["day"])
    }

    @Test
    fun `spoken seven o'clock in the evening is 19 00 and not 70 o'clock`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("Remind me to buy milk")
        advanceUntilIdle()
        viewModel.onSlotReply("seven o'clock in the evening")
        advanceUntilIdle()

        assertEquals("19:00", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `spoken half past seven in the evening completes at 19 30`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("Remind me to buy milk")
        advanceUntilIdle()
        viewModel.onSlotReply("half past seven in the evening")
        advanceUntilIdle()

        assertEquals("19:30", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `spoken ten to eight in the evening completes at 19 50`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }

        viewModel.executeAction("Remind me to buy milk")
        advanceUntilIdle()
        viewModel.onSlotReply("ten to eight in the evening")
        advanceUntilIdle()

        assertEquals("19:50", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `unclear spoken answer to morning or evening is asked again with an apology`() = runTest(dispatcher) {
        viewModel.executeAction("Set a reminder")
        advanceUntilIdle()
        viewModel.onSlotReply("ring mum tomorrow")
        advanceUntilIdle()
        viewModel.onSlotReply("this evening at 4")
        advanceUntilIdle()
        viewModel.onSlotReply("yes please")
        advanceUntilIdle()

        val pending = requireNotNull(viewModel.pendingSlot.value).request
        assertEquals("time_of_day", pending.missingSlot.name)
        assertEquals("Sorry, I didn't catch that. Morning or evening?", pending.missingSlot.promptTemplate)
        assertEquals("04:00", pending.existingParams["bare_time"])
    }

    @Test
    fun `morning or evening answer in words runs the reminder at the pm time`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }
        viewModel.executeAction("Set a reminder")
        advanceUntilIdle()
        viewModel.onSlotReply("ring mum tomorrow at 6")
        advanceUntilIdle()
        viewModel.onSlotReply("in the evening please")
        advanceUntilIdle()
        assertEquals(
            mapOf("intent_name" to "add_reminder", "item" to "ring mum", "day" to "tomorrow", "time" to "18:00"),
            runIntentSkill.calls.single().arguments,
        )
    }

    @Test
    fun `morning or evening answer with a clock time runs the reminder at the pm time`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }
        viewModel.executeAction("Set a reminder")
        advanceUntilIdle()
        viewModel.onSlotReply("ring mum tomorrow at 6")
        advanceUntilIdle()
        viewModel.onSlotReply("6 pm")
        advanceUntilIdle()
        assertEquals("18:00", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `spoken hour oh minutes pm reply runs the reminder at the clock minutes`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }
        viewModel.executeAction("Remind me to buy milk")
        advanceUntilIdle()
        viewModel.onSlotReply("seven oh five pm")
        advanceUntilIdle()
        assertEquals("19:05", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `spoken this evening at 2 asks do you mean 2 in the morning`() = runTest(dispatcher) {
        viewModel.executeAction("Remind me to buy milk")
        advanceUntilIdle()
        viewModel.onSlotReply("this evening at 2")
        advanceUntilIdle()
        assertEquals(
            "Do you mean 2 in the morning? Yes or no.",
            viewModel.pendingSlot.value?.request?.missingSlot?.promptTemplate,
        )
    }

    @Test
    fun `spoken item before a day word keeps its number word`() = runTest(dispatcher) {
        viewModel.executeAction("Set a reminder")
        advanceUntilIdle()
        viewModel.onSlotReply("buy one tomorrow")
        advanceUntilIdle()
        val pending = requireNotNull(viewModel.pendingSlot.value).request
        assertEquals("buy one", pending.existingParams["item"])
        assertEquals("tomorrow", pending.existingParams["day"])
    }

    @Test
    fun `spoken tens and unit minute answers the time on tomorrow after an evening hour`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }
        viewModel.executeAction("Remind me to buy milk tomorrow")
        advanceUntilIdle()
        viewModel.onSlotReply("this evening at 4")
        advanceUntilIdle()
        viewModel.onSlotReply("seven twenty one pm")
        advanceUntilIdle()
        assertEquals("19:21", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `spoken N to H with a minute of 21 or more answers the time slot`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }
        viewModel.executeAction("Remind me to buy milk")
        advanceUntilIdle()
        viewModel.onSlotReply("twenty one to eight pm")
        advanceUntilIdle()
        assertEquals("19:39", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `spoken this evening at N to H answers the time slot in pm`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }
        viewModel.executeAction("Remind me to buy milk")
        advanceUntilIdle()
        viewModel.onSlotReply("this evening at twenty to eight")
        advanceUntilIdle()
        assertEquals("19:40", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `spoken tonight at N to twelve answers 23 minutes to midnight`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> runIntentSkill
                else -> null
            }
        }
        viewModel.executeAction("Remind me to buy milk")
        advanceUntilIdle()
        viewModel.onSlotReply("tonight at twenty to twelve")
        advanceUntilIdle()
        assertEquals("23:40", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `reminder without a day then this evening at 7 on tomorrow runs without a morning or evening question`() =
        runTest(dispatcher) {
            val runIntentSkill = CapturingRunIntentSkill()
            every { skillRegistry.get(any()) } answers {
                when (firstArg<String>()) {
                    "run_intent" -> runIntentSkill
                    else -> null
                }
            }
            viewModel.executeAction("Remind me to buy milk tomorrow")
            advanceUntilIdle()
            viewModel.onSlotReply("this evening at 7")
            advanceUntilIdle()
            assertEquals(
                mapOf("intent_name" to "add_reminder", "item" to "buy milk", "day" to "tomorrow", "time" to "19:00"),
                runIntentSkill.calls.single().arguments,
            )
        }

    @Test
    fun `issue3178 a quick action that throws shows the plain line, not the exception`() = runTest(dispatcher) {
        val failingSkill = CapturingRunIntentSkill { throw IllegalStateException("camera service down") }
        every { skillRegistry.get(any()) } answers { failingSkill.takeIf { firstArg<String>() == "run_intent" } }

        viewModel.executeAction("turn on the torch")
        advanceUntilIdle()

        assertEquals("I couldn't do that one. Try asking another way.", viewModel.error.value)
        assertEquals("I couldn't do that one. Try asking another way.", insertedActions.single().resultText)
    }

    @Test
    fun `slot reply execution failure records truthful error state`() = runTest(dispatcher) {
        val failingSkill = CapturingRunIntentSkill { throw IllegalStateException("Dialer exploded") }
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> failingSkill
                else -> null
            }
        }

        viewModel.executeAction("send a message")
        advanceUntilIdle()
        viewModel.onSlotReply("Nick")
        advanceUntilIdle()
        viewModel.onSlotReply("Meet me at 5")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals("I couldn't do that one. Try asking another way.", viewModel.error.value)
        assertEquals(1, insertedActions.size)
        assertEquals("I couldn't do that one. Try asking another way.", insertedActions.single().resultText)
        assertEquals(false, insertedActions.single().isSuccess)
    }

    @Test
    fun `spoken reminder reply half past seven in the evening runs at 19 30`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)
        viewModel.executeAction("Remind me to buy milk tomorrow", InputMode.Voice)
        advanceUntilIdle()
        viewModel.onSlotReply("half past seven in the evening")
        advanceUntilIdle()
        assertEquals("19:30", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `spoken reminder reply seven thirty pm runs at 19 30`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)
        viewModel.executeAction("Remind me to buy milk tomorrow", InputMode.Voice)
        advanceUntilIdle()
        viewModel.onSlotReply("seven thirty pm")
        advanceUntilIdle()
        assertEquals("19:30", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `spoken reminder reply quarter to eight at night runs at 19 45`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)
        viewModel.executeAction("Remind me to buy milk tomorrow", InputMode.Voice)
        advanceUntilIdle()
        viewModel.onSlotReply("quarter to eight at night")
        advanceUntilIdle()
        assertEquals("19:45", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `spoken reminder reply quarter past seven pm runs at 19 15`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)
        viewModel.executeAction("Remind me to buy milk tomorrow", InputMode.Voice)
        advanceUntilIdle()
        viewModel.onSlotReply("quarter past seven pm")
        advanceUntilIdle()
        assertEquals("19:15", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `spoken reminder reply five past seven pm runs at 19 05`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)
        viewModel.executeAction("Remind me to buy milk tomorrow", InputMode.Voice)
        advanceUntilIdle()
        viewModel.onSlotReply("five past seven pm")
        advanceUntilIdle()
        assertEquals("19:05", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `spoken reminder reply seven in the evening runs at 19 00 without a question`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)
        viewModel.executeAction("Remind me to buy milk tomorrow", InputMode.Voice)
        advanceUntilIdle()
        viewModel.onSlotReply("seven in the evening")
        advanceUntilIdle()
        assertEquals("19:00", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `speech to text 7 colon 30 p m runs at 19 30`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)
        viewModel.executeAction("Remind me to buy milk tomorrow", InputMode.Voice)
        advanceUntilIdle()
        viewModel.onSlotReply("7:30 p.m.")
        advanceUntilIdle()
        assertEquals("19:30", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `speech to text 7 30 p m runs at 19 30`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)
        viewModel.executeAction("Remind me to buy milk tomorrow", InputMode.Voice)
        advanceUntilIdle()
        viewModel.onSlotReply("7 30 p.m.")
        advanceUntilIdle()
        assertEquals("19:30", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `spoken half past 7 on a named day is 19 30 with no morning or evening question`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)
        viewModel.executeAction("Remind me to buy milk tomorrow", InputMode.Voice)
        advanceUntilIdle()
        viewModel.onSlotReply("half past 7")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value)
        assertEquals("19:30", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `evening reply on the actions screen sets the pm time`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)

        viewModel.executeAction("set an alarm for 7")
        advanceUntilIdle()
        assertEquals("Morning or evening?", viewModel.pendingSlot.value?.request?.promptMessage)

        viewModel.onSlotReply("evening")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals("19:00", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `morning reply on the actions screen sets the am time`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)

        viewModel.executeAction("set an alarm for 7")
        advanceUntilIdle()
        viewModel.onSlotReply("morning")
        advanceUntilIdle()

        assertNull(viewModel.pendingSlot.value)
        assertEquals("07:00", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `unclear morning or evening reply re-asks once without stacking the apology`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)

        viewModel.executeAction("set an alarm for 7")
        advanceUntilIdle()
        viewModel.onSlotReply("banana")
        advanceUntilIdle()
        assertEquals(
            "Sorry, I didn't catch that. Morning or evening?",
            viewModel.pendingSlot.value?.request?.promptMessage,
        )
        viewModel.onSlotReply("hmm")
        advanceUntilIdle()
        assertEquals(
            "Sorry, I didn't catch that. Morning or evening?",
            viewModel.pendingSlot.value?.request?.promptMessage,
        )
        assertEquals(0, runIntentSkill.calls.size)

        viewModel.onSlotReply("evening")
        advanceUntilIdle()
        assertEquals("19:00", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `bare time reply on the actions screen asks morning or evening then sets the pm time`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)

        viewModel.executeAction("create an alarm")
        advanceUntilIdle()
        assertEquals("time", viewModel.pendingSlot.value?.request?.missingSlot?.name)

        viewModel.onSlotReply("7")
        advanceUntilIdle()
        assertEquals("time_of_day", viewModel.pendingSlot.value?.request?.missingSlot?.name)
        assertEquals("Morning or evening?", viewModel.pendingSlot.value?.request?.promptMessage)

        viewModel.onSlotReply("evening")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value)
        assertEquals("19:00", runIntentSkill.calls.single().arguments["time"])
    }

    @Test
    fun `bare 12 on the actions screen asks midday or midnight and midnight sets 00 00`() = runTest(dispatcher) {
        val runIntentSkill = CapturingRunIntentSkill()
        stubRunIntent(runIntentSkill)

        viewModel.executeAction("set an alarm for 12")
        advanceUntilIdle()
        assertEquals("Midday or midnight?", viewModel.pendingSlot.value?.request?.promptMessage)

        viewModel.onSlotReply("midnight")
        advanceUntilIdle()
        assertNull(viewModel.pendingSlot.value)
        assertEquals("00:00", runIntentSkill.calls.single().arguments["time"])
    }

    private fun stubRunIntent(skill: CapturingRunIntentSkill) {
        every { skillRegistry.get(any()) } answers {
            when (firstArg<String>()) {
                "run_intent" -> skill
                else -> null
            }
        }
    }

    private class CapturingRunIntentSkill(
        private val responder: (SkillCall) -> SkillResult = {
            SkillResult.Success("Executed ${it.arguments["intent_name"]}")
        },
    ) : Skill {
        val calls = mutableListOf<SkillCall>()

        override val name: String = "run_intent"
        override val description: String = "Run intent"
        override val schema: SkillSchema = SkillSchema()

        override suspend fun execute(call: SkillCall): SkillResult {
            calls += call
            return responder(call)
        }

        fun reset() {
            calls.clear()
        }

        companion object {
            val default = CapturingRunIntentSkill()
        }
    }
}
