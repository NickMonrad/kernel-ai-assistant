package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.LockedActionGate
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3278: a turn whose only tools were memory saves indexes the user's own message, and not the reply. The toolset is the real one. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelSaveTurnIndexTest : ChatViewModelTestFixture() {

    override val kernelAIToolSet: KernelAIToolSet = spyk(KernelAIToolSet { skillRegistry })
    private val realExecutor by lazy { SkillExecutor(skillRegistry) }

    private val message = "The spare key cabinet at the depot uses the code 4821. The handover is next month."
    private val savedPart = "The handover is next month."

    private val userIds = mutableListOf<String>()
    private val replyIds = mutableListOf<String>()
    private val leftOut = mutableListOf<String>()
    private val indexed = mutableListOf<Pair<String, String>>()
    private val memories = mutableListOf<String>()
    private var saveResult: SkillResult = SkillResult.Success("Saved.")

    private val fallThrough: QuickIntentRouter = mockk(relaxed = true) {
        every { route(any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) }
    }

    private fun skill(skillName: String, run: (SkillCall) -> SkillResult) {
        val skill = object : Skill {
            override val name = skillName
            override val description = skillName
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult = run(call)
        }
        every { skillRegistry.get(skillName) } returns skill
    }

    @BeforeEach
    fun record() {
        LockedActionGate.install(locked = { false }, optIn = { false })
        coEvery { kernelAIToolSet.withFramedTurnGate<Any?>(any(), any()) } coAnswers { callOriginal() }
        coEvery { skillExecutor.execute(any(), any(), any(), any()) } coAnswers {
            realExecutor.execute(firstArg(), secondArg(), thirdArg(), arg(3))
        }
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        coEvery { conversationRepository.addUserMessageMarkingPending(any(), any(), any(), any()) } answers {
            userIds += secondArg<String>()
            secondArg<String>()
        }
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } answers {
            replyIds += arg<String>(5)
            arg<String>(5)
        }
        coEvery { conversationRepository.excludeFromIndex(any()) } answers { leftOut += firstArg<List<String>>() }
        coEvery { ragRepository.indexMessage(any(), any(), any()) } answers { indexed += firstArg<String>() to thirdArg<String>() }
        coEvery { ragRepository.getRelevantContext(any(), any(), any(), any(), any()) } returns ""
        skill("save_memory") { call -> saveResult.also { if (it is SkillResult.Success) memories += call.arguments["content"].orEmpty() } }
        skill("load_skill") { SkillResult.Success("Instructions.") }
        skill("run_intent") { SkillResult.Success("Torch is on.") }
        skill("get_weather_gps") { SkillResult.Success("Sunny in Nelson.") }
        skill("search_memory") { SkillResult.Success("The depot is in Petone.") }
    }

    /** One turn: each generation runs [tools] on the real toolset, then streams [reply]. */
    private fun TestScope.turn(
        text: String = message,
        reply: String = "Good to know.",
        router: QuickIntentRouter = fallThrough,
        tools: KernelAIToolSet.() -> Unit = {},
    ) {
        listOf(userIds, replyIds, leftOut, memories).forEach { it.clear() }
        indexed.clear()
        every { inferenceEngine.generate(any()) } answers {
            flow {
                kernelAIToolSet.tools()
                if (reply.isNotEmpty()) emit(GenerationResult.Token(reply))
                emit(GenerationResult.Complete(durationMs = 1L))
            }
        }
        val vm = createViewModel(router)
        advanceUntilIdle()
        vm.onInputChanged(text)
        vm.sendMessage()
        advanceUntilIdle()
        assertEquals(1, userIds.size)
    }

    private fun assertOnlyUserMessageIndexed(text: String = message) {
        assertEquals(listOf(userIds.single() to text), indexed)
        assertEquals(replyIds, leftOut)
    }

    private fun assertNothingIndexed() {
        assertEquals(emptyList<Pair<String, String>>(), indexed)
        assertEquals((userIds + replyIds).toSet(), leftOut.toSet())
    }

    @Test
    fun `a save turn indexes the whole user message and not the reply`() = runTest(dispatcher) {
        turn { saveMemory(savedPart) }

        assertOnlyUserMessageIndexed()
        // The code is in the message index, as for a turn without a tool. It is in no memory.
        assertEquals(listOf(savedPart), memories)
    }

    @Test
    fun `two saves, a skill load before a save, and a save written as text count as a save turn`() = runTest(dispatcher) {
        turn { saveMemory(savedPart); saveMemory("The depot has a key cabinet.") }
        assertOnlyUserMessageIndexed()

        turn { loadSkill("save_memory"); saveMemory(savedPart) }
        assertOnlyUserMessageIndexed()

        turn(reply = """{"name":"save_memory","arguments":{"content":"$savedPart"}}""")
        assertEquals(listOf(savedPart), memories)
        assertOnlyUserMessageIndexed()
    }

    @Test
    fun `a save turn with a blank reply indexes the user message once`() = runTest(dispatcher) {
        turn(reply = "") { saveMemory(savedPart) }
        assertOnlyUserMessageIndexed()
    }

    @Test
    fun `a save that failed indexes the user message, the only copy of the fact`() = runTest(dispatcher) {
        saveResult = SkillResult.Failure("save_memory", "I couldn't save that.")
        turn { saveMemory(savedPart) }
        assertOnlyUserMessageIndexed()
    }

    @Test
    fun `a save turn indexes the same words as a turn without a tool`() = runTest(dispatcher) {
        // The router saves the first sentence, and the model is given the rest.
        val said = "Remember my sister lives in Nelson. What should I cook for dinner?"
        turn(said, reply = "How about a roast?", router = realRouter)
        val withoutTool = indexed.single { it.first == userIds.single() }.second

        turn(said, reply = "How about a roast?", router = realRouter) { saveMemory("The user is planning dinner.") }

        assertEquals(listOf("my sister lives in Nelson", "The user is planning dinner."), memories)
        assertEquals(listOf(userIds.single() to withoutTool), indexed)
    }

    @Test
    fun `a save beside a device action, a weather look-up or a memory search leaves the message out`() = runTest(dispatcher) {
        turn { runIntent("toggle_flashlight_on", "{}"); saveMemory(savedPart) }
        assertNothingIndexed()

        turn { saveMemory(savedPart); getWeather("Nelson", "0") }
        assertNothingIndexed()

        turn { searchMemory("depot"); saveMemory(savedPart) }
        assertNothingIndexed()
    }

    @Test
    fun `a device action, a weather look-up or a memory search alone leaves the message out`() = runTest(dispatcher) {
        turn { runIntent("toggle_flashlight_on", "{}") }
        assertNothingIndexed()

        turn { getWeather("Nelson", "0") }
        assertNothingIndexed()

        turn { searchMemory("depot") }
        assertNothingIndexed()
    }

    @Test
    fun `a forget request stays left out when the model calls a save`() = runTest(dispatcher) {
        listOf(
            "Please forget the code for the spare key cabinet.", "Can you forget that?", "I want you to forget it",
            "My sister moved. Forget her old address", "Delete what I told you about my locker", "Please erase the memory of my locker",
        ).forEach { said ->
            turn(said) { saveMemory("The user has a spare key cabinet.") }
            assertEquals(emptyList<Pair<String, String>>(), indexed, said)
            assertTrue(userIds.single() in leftOut, said)
        }
        turn("Stop remembering my old address, please.") { saveMemory("The user has an old address.") }
        assertEquals(emptyList<Pair<String, String>>(), indexed)
    }

    private val named = "We settled a decision for the dry run yesterday. The trial folder will be named Kowhai."

    @Test
    fun `a call to an intent that does not exist indexes the user message, also beside a save`() = runTest(dispatcher) {
        // Only the first unknown name gets a hint. The skill refuses the next one.
        skill("run_intent") { SkillResult.Failure("run_intent", "I can't do that.") }
        turn(named) { runIntent("textshare", "{}") }
        assertOnlyUserMessageIndexed(named)

        turn(named) { runIntent("textshare", "{}"); runIntent("foldershare", "{}") }
        assertOnlyUserMessageIndexed(named)

        turn(named) { runIntent("textshare", "{}"); saveMemory("The dry run was settled.") }
        assertEquals(listOf("The dry run was settled."), memories)
        assertOnlyUserMessageIndexed(named)
    }

    @Test
    fun `an action that failed indexes the user message, and one that ran after it does not`() = runTest(dispatcher) {
        skill("run_intent") { call -> if (call.arguments["intent_name"] == "toggle_flashlight_on") SkillResult.Success("Torch is on.") else SkillResult.Failure("run_intent", "That didn't work.") }
        turn(named) { runIntent("open_app", """{"app_name":"Depot"}""") }
        assertOnlyUserMessageIndexed(named)

        turn(named) { runIntent("open_app", """{"app_name":"Depot"}"""); runIntent("toggle_flashlight_on", "{}") }
        assertNothingIndexed()
    }

    @Test
    fun `a wrong intent beside an action that ran, a look-up or a search leaves the message out of the index`() = runTest(dispatcher) {
        val after = listOf<Pair<String, KernelAIToolSet.() -> Unit>>(
            "action" to { runIntent("textshare", "{}"); runIntent("toggle_flashlight_on", "{}") },
            "action first" to { runIntent("toggle_flashlight_on", "{}"); runIntent("textshare", "{}") },
            "weather" to { runIntent("textshare", "{}"); getWeather("Nelson", "0") },
            "search" to { runIntent("textshare", "{}"); searchMemory("folder") },
        )
        for ((what, tools) in after) {
            turn(named, tools = tools)
            assertEquals(emptyList<Pair<String, String>>(), indexed, what)
        }
    }

    @Test
    fun `an action that threw halfway or only asked something leaves the message out of the index`() = runTest(dispatcher) {
        skill("run_intent") { throw IllegalStateException("halfway") }
        turn(named) { runIntent("toggle_flashlight_on", "{}") }
        assertEquals(emptyList<Pair<String, String>>(), indexed)

        skill("run_intent") { SkillResult.DirectReply("Which list?") }
        turn(named) { runIntent("toggle_flashlight_on", "{}") }
        assertEquals(emptyList<Pair<String, String>>(), indexed)
    }

    @Test
    fun `a stopped save turn leaves the user message undecided, as any stopped turn does`() = runTest(dispatcher) {
        val stopped = CompletableDeferred<Unit>()
        every { inferenceEngine.generate(any()) } returns flow {
            kernelAIToolSet.saveMemory(savedPart)
            emit(GenerationResult.Token("Good to"))
            stopped.await()
        }
        every { inferenceEngine.cancelGeneration() } answers { stopped.complete(Unit) }
        val vm = createViewModel(fallThrough)
        advanceUntilIdle()
        vm.onInputChanged(message)
        vm.sendMessage()
        advanceUntilIdle()
        vm.cancelGeneration()
        advanceUntilIdle()

        assertEquals(listOf(savedPart), memories)
        assertTrue(userIds.single() !in leftOut)
        assertTrue(indexed.none { it.first == userIds.single() })
    }
}
