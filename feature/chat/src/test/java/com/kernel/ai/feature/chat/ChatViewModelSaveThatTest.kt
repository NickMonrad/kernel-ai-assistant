package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.GenerationResult
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.natives.SAVE_NOT_SUPPORTED
import com.kernel.ai.core.skills.natives.SaveMemorySkill
import com.kernel.ai.core.skills.natives.SavedMemoryCheck
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #3143, #3146: "save that" and nothing else is answered by the app. The real save skill runs; the model must not. All facts are made up. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelSaveThatTest : ChatViewModelTestFixture() {

    private val messageDao = mockk<MessageDao>()
    private val rows = CopyOnWriteArrayList<MessageEntity>()
    private val saved = CopyOnWriteArrayList<String>()
    private val sources = CopyOnWriteArrayList<List<String>>()
    private var modelReply = "Noted."
    private var generations = 0
    private val leak = "The user is asking me to save the previous exchange. I need to use the `save_memory` tool for this request."

    @BeforeEach
    fun setUpSkill() {
        coEvery { userProfileRepository.getName() } returns "Nick"
        coEvery { userProfileRepository.get() } returns ""
        coEvery { memoryRepository.getAllCoreMemories() } returns emptyList()
        every { memoryRepository.observeEpisodicMemories() } returns flowOf(emptyList())
        coEvery {
            memoryRepository.addCoreMemory(content = any(), source = any(), embeddingVector = any(), origin = any(), sourceMessageIds = capture(sources), statesFact = any())
        } answers { saved += firstArg<String>(); "m" }
        coEvery { embeddingEngine.embedDocument(any()) } returns floatArrayOf(0.1f)
        coEvery { messageDao.modelFacingTextsWith(any(), any(), any()) } returns emptyList()
        coEvery { messageDao.getByConversation(any()) } answers { rows.toList() }
        coEvery { messageDao.getModelFacingByConversation(any()) } answers { rows.toList() }
        every { skillRegistry.get("save_memory") } returns
            SaveMemorySkill(memoryRepository, embeddingEngine, userProfileRepository, mockk(relaxed = true), SavedMemoryCheck(messageDao, memoryRepository, userProfileRepository))
        every { kernelAIToolSet.terminalToolName() } returns null
        coEvery { conversationRepository.addMessage(any(), any(), any(), any(), any(), any()) } answers {
            val id = arg<String?>(5) ?: "row${rows.size}"
            rows += MessageEntity(id, "conv-existing", secondArg(), thirdArg(), null, rows.size.toLong())
            id
        }
        coEvery { conversationRepository.addUserMessageMarkingPending(any(), any(), any(), any()) } answers {
            secondArg<String>().also { rows += MessageEntity(it, "conv-existing", "user", thirdArg(), null, rows.size.toLong()) }
        }
        coEvery { inferenceEngine.generate(any()) } returns flow {
            generations++
            emit(GenerationResult.Token(modelReply))
            emit(GenerationResult.Complete(durationMs = 0))
        }
    }

    private fun TestScope.send(viewModel: ChatViewModel, text: String): String {
        val before = rows.count { it.role == "assistant" }
        viewModel.onInputChanged(text)
        viewModel.sendMessage()
        // The save skill works on the IO dispatcher, which the test clock does not wait for.
        val end = System.currentTimeMillis() + 5_000
        do {
            advanceUntilIdle()
            if (rows.count { it.role == "assistant" } == before) Thread.sleep(2)
        } while (rows.count { it.role == "assistant" } == before && System.currentTimeMillis() < end)
        advanceUntilIdle()
        return rows.last { it.role == "assistant" }.content
    }

    /** The reply to [request] after [first] and Jandal's [answer], and how often the model ran for it. */
    private fun TestScope.replyAfter(first: String, answer: String, request: String, router: QuickIntentRouter? = null): Pair<String, Int> {
        rows.clear()
        saved.clear()
        sources.clear()
        val viewModel = createViewModel(router ?: mockk<QuickIntentRouter>(relaxed = true) { every { route(any()) } answers { QuickIntentRouter.RouteResult.FallThrough(input = firstArg()) } })
        advanceUntilIdle()
        modelReply = answer
        send(viewModel, first)
        modelReply = leak
        generations = 0
        val before = rows.count { it.role == "assistant" }
        val reply = send(viewModel, request)
        // Nothing streams, so stopping leaves no empty bubble.
        if (generations == 0) {
            viewModel.cancelGeneration()
            advanceUntilIdle()
            val shown = viewModel.getConversationAsText().orEmpty()
            assertTrue(shown.trim().endsWith(reply), shown)
            assertEquals(before + 1, rows.count { it.role == "assistant" })
        }
        return reply to generations
    }

    @Test
    fun `save that after an answer gets the honest text without a model turn`() = runTest(dispatcher) {
        for (request in listOf("Save that", "yes, remember that", "remember that", "keep that in mind", "Can you remember that?")) {
            for ((question, answer) in listOf("How old is the oldest tree?" to "I don't have that.", "Give me a simple pancake recipe" to "Mix flour, egg and milk. Fry it in butter.")) {
                assertEquals(SAVE_NOT_SUPPORTED to 0, replyAfter(question, answer, request), "$question / $request")
                assertTrue(saved.isEmpty(), request)
            }
        }
    }

    @Test
    fun `save that after the user's own statement saves it without a model turn`() = runTest(dispatcher) {
        for (request in listOf("Save that", "yes, remember that", "keep that in mind")) {
            assertEquals("\u2713 Saved: \"the ladder is behind the shed\"." to 0, replyAfter("the ladder is behind the shed", "Good to know.", request), request)
            assertEquals(listOf("the ladder is behind the shed"), saved.toList(), request)
            assertEquals(listOf(rows.first { it.role == "user" }.id), sources.single(), request)
        }
    }

    /** #3162: the model said "Okay, saved." and nothing was. */
    @Test
    fun `yes to the app's own line about a code saves the code, and no does not`() = runTest(dispatcher) {
        for (request in listOf("yes please", "Yes", "keep it", "please do", "ok save it", "save that", "remember that")) {
            assertEquals("\u2713 Saved: \"Nick's boat code is 4386\"." to 0, replyAfter("My boat code is 4386", "unused", request, realRouter), request)
            assertEquals(listOf("Nick's boat code is 4386"), saved.toList(), request)
        }
        for (said in listOf("Kia ora, my boat code is 4386", "The boat code is 4386.", "4386 is my boat code", "Hey Jandal, just so you know, my boat code is 4386", "Here's my gate code: 4386", "My camera login is kiri.t")) {
            assertEquals(0, replyAfter(said, "unused", "yes please", realRouter).second, said)
            assertTrue(saved.single().let { "4386" in it || "kiri.t" in it } && "ora" !in saved.single(), "$said: $saved")
        }
        for (request in listOf("No", "no thanks", "don't")) {
            assertEquals("Okay, I won't save it." to 0, replyAfter("My boat code is 4386", "unused", request, realRouter), request)
            assertEquals(emptyList<String>(), saved.toList(), request)
        }
    }

    /** #3162 beside #3167: the app says its line about the code in a message of its own, after the command. */
    @Test
    fun `yes after a command and the line about a code saves only the code`() = runTest(dispatcher) {
        every { skillRegistry.get("set_timer") } returns object : com.kernel.ai.core.skills.Skill {
            override val name = "set_timer"
            override val description = name
            override val schema = com.kernel.ai.core.skills.SkillSchema()
            override suspend fun execute(call: com.kernel.ai.core.skills.SkillCall) = com.kernel.ai.core.skills.SkillResult.Success("Timer set.")
        }
        for (said in listOf("Set a timer for 5 minutes. My boat code is 5160", "My boat code is 5160. Set a timer for 5 minutes.")) {
            val (reply, runs) = replyAfter(said, "unused", "yes please", realRouter)
            assertEquals(0, runs, "$said: $rows")
            assertTrue(reply.startsWith("\u2713 Saved: \"Nick's boat code is 5160"), "$said: $reply")
            assertEquals(listOf("Nick's boat code is 5160"), saved.map { it.trimEnd('.') }, said)
        }
    }

    @Test
    fun `save that goes to the model when the message before may hold a fact`() = runTest(dispatcher) {
        for (said in listOf("My passport expires in March", "I start work at seven", "Bin day changed to Thursday", "What can I cook tonight, I'm vegan", "thanks")) {
            assertTrue(replyAfter(said, "Good to know.", "save that").second > 0, said)
        }
    }

    @Test
    fun `a yes to a question and a message with its own content go to the model as before`() = runTest(dispatcher) {
        for ((answer, request) in listOf(
            "Mix flour, egg and milk. Shall I keep it for you?" to "yes, remember that",
            "Mix flour, egg and milk." to "keep it down",
            "Mix flour, egg and milk." to "save that recipe",
            "Mix flour, egg and milk." to "remember that and tell me about crepes",
        )) {
            val (reply, runs) = replyAfter("Give me a simple pancake recipe", answer, request)
            assertTrue(runs > 0, request)
            assertFalse(reply.isBlank(), request)
        }
    }
}
