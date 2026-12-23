package com.kernel.ai.core.skills.natives

import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillExecutor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2452 — the check inside save_memory: what is saved, what Jandal says after a refusal, and what is logged. */
class SaveMemoryGroundingSkillTest {

    private val logs = mutableListOf<String>()
    private val messages = mockk<MessageDao>()
    private val memory = mockk<MemoryRepository>(relaxed = true)
    private val profile = mockk<UserProfileRepository>()
    private val embeddings = mockk<EmbeddingEngine>()
    private val skill = SaveMemorySkill(memory, embeddings, profile, mockk(relaxed = true), SavedMemoryCheck(messages, memory, profile))
    private val registry = mockk<SkillRegistry>()
    private val toolSet = KernelAIToolSet(
        object : dagger.Lazy<SkillRegistry> {
            override fun get(): SkillRegistry = registry
        },
    )

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } answers { logs += secondArg<String>(); 0 }
        every { Log.i(any<String>(), any<String>()) } answers { logs += secondArg<String>(); 0 }
        every { Log.w(any<String>(), any<String>()) } answers { logs += secondArg<String>(); 0 }
        every { Log.e(any<String>(), any<String>()) } answers { logs += secondArg<String>(); 0 }
        every { Log.e(any<String>(), any<String>(), any()) } answers { logs += secondArg<String>() + thirdArg<Throwable>(); 0 }
        coEvery { profile.getName() } returns "Nick"
        coEvery { profile.get() } returns ""
        coEvery { embeddings.embedDocument(any()) } returns floatArrayOf(0.1f)
        coEvery { messages.modelFacingTextsWith(any(), any(), any()) } returns emptyList()
        every { memory.observeEpisodicMemories() } returns flowOf(emptyList())
        coEvery { memory.getAllCoreMemories() } returns listOf(
            CoreMemoryEntity(id = "m1", content = "Nick's sister is called Corin.", createdAt = 1, lastAccessedAt = 1, source = "user"),
        )
        every { registry.get("save_memory") } returns skill
        chat("user" to "my cat found a new spot", "assistant" to "Corin will be pleased, she likes skiing.", "user" to "she sleeps on the sofa")
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun chat(vararg turns: Pair<String, String>) {
        coEvery { messages.getModelFacingByConversation("chat") } returns turns.mapIndexed { i, (role, text) ->
            MessageEntity(id = "$i", conversationId = "chat", role = role, content = text, thinkingText = null, timestamp = i.toLong())
        }
    }

    private suspend fun save(content: String, route: IntentRoute = IntentRoute.LLM_TOOL, chat: String? = "chat") =
        skill.execute(SkillCall("save_memory", mapOf("content" to content), route = route, conversationId = chat))

    private fun verifySaves(count: Int) =
        coVerify(exactly = count) { memory.addCoreMemory(content = any(), source = any(), embeddingVector = any()) }

    @Test
    fun `a pronoun joined to a person from an older memory is refused, and the reply does not claim a save`() = runTest {
        val result = assertInstanceOf(SkillResult.Failure::class.java, save("Corin sleeps on the sofa"))

        assertEquals(SAVE_NOT_SUPPORTED, result.error)
        assertTrue(result.error.startsWith("I haven't saved that"))
        verifySaves(0)
    }

    @Test
    fun `what the user said is saved`() = runTest {
        assertEquals("✓ Saved: \"Nick's cat sleeps on the sofa\".", (save("Nick's cat sleeps on the sofa") as SkillResult.Success).content)
        verifySaves(1)
    }

    @Test
    fun `what only Jandal said is not the user's words`() = runTest {
        assertInstanceOf(SkillResult.Failure::class.java, save("Nick likes skiing"))
        verifySaves(0)
    }

    @Test
    fun `a name that only another chat has is refused`() = runTest {
        coEvery { messages.modelFacingTextsWith("Teague", "chat", any()) } returns listOf("I had lunch with Teague today")

        assertInstanceOf(SkillResult.Failure::class.java, save("Teague sleeps on the sofa"))
    }

    @Test
    fun `an explicit remember command is not checked`() = runTest {
        for (route in listOf(IntentRoute.QUICK_REGEX, IntentRoute.OTHER)) {
            assertInstanceOf(SkillResult.Success::class.java, save("Corin sleeps on the sofa", route, chat = null))
        }
        coVerify(exactly = 0) { messages.getModelFacingByConversation(any()) }
    }

    @Test
    fun `a model call without a chat, or with an unreadable one, saves nothing`() = runTest {
        assertInstanceOf(SkillResult.Failure::class.java, save("Nick's cat sleeps on the sofa", chat = null))
        coEvery { messages.getModelFacingByConversation("chat") } throws IllegalStateException("closed")
        assertInstanceOf(SkillResult.Failure::class.java, save("Nick's cat sleeps on the sofa"))
        verifySaves(0)
    }

    @Test
    fun `no memory text is logged`() = runTest {
        save("my cat sleeps on the sofa")
        save("Corin sleeps on the sofa")
        coEvery { memory.addCoreMemory(content = any(), source = any(), embeddingVector = any()) } throws IllegalStateException("cat sofa")
        save("Nick's cat sleeps on the sofa")

        assertTrue(logs.isNotEmpty())
        logs.forEach { line -> listOf("sofa", "cat", "Corin").forEach { assertFalse(line.contains(it), line) } }
    }

    @Test
    fun `a text tool call passes its chat`() = runTest {
        val call = """{"name": "save_memory", "arguments": {"content": "Nick's cat sleeps on the sofa"}}"""

        assertInstanceOf(SkillResult.Failure::class.java, SkillExecutor(registry).execute(call))
        assertInstanceOf(SkillResult.Success::class.java, SkillExecutor(registry).execute(call, conversationId = "chat"))
    }

    @Test
    fun `the tool set passes the chat of the running generation and drops it afterwards`() = runTest {
        toolSet.withFramedTurnGate(null) {
            toolSet.setTurnConversation("chat")
            assertTrue("result" in toolSet.saveMemory("Nick's cat sleeps on the sofa"))
        }
        assertEquals(SAVE_NOT_SUPPORTED, toolSet.saveMemory("Nick's cat sleeps on the sofa")["error"])
    }

    @Test
    fun `after a refused save the user sees the refusal, not the model's words`() = runTest {
        toolSet.resetTurnState()
        toolSet.setTurnConversation("chat")
        toolSet.saveMemory("Corin sleeps on the sofa")

        assertTrue(toolSet.terminalToolFailed())
        assertEquals(SAVE_NOT_SUPPORTED, toolSet.terminalToolResult())
        assertFalse(toolSet.actionRanInTurn())
    }

    @Test
    fun `a save after a refused one is shown in its own words`() = runTest {
        toolSet.resetTurnState()
        toolSet.setTurnConversation("chat")
        toolSet.saveMemory("Corin sleeps on the sofa")
        toolSet.saveMemory("Nick's cat sleeps on the sofa")

        assertTrue(toolSet.terminalToolWasDirectReply())
        assertEquals("✓ Saved: \"Nick's cat sleeps on the sofa\".", toolSet.terminalToolResult())
        assertTrue(toolSet.actionRanInTurn())
    }

    @Test
    fun `a refused save after a good one says both`() = runTest {
        toolSet.resetTurnState()
        toolSet.setTurnConversation("chat")
        toolSet.saveMemory("Nick's cat sleeps on the sofa")
        toolSet.saveMemory("Corin sleeps on the sofa")

        assertEquals("✓ Saved: \"Nick's cat sleeps on the sofa\".\n$REST_NOT_SUPPORTED", toolSet.terminalToolResult())
    }

    @Test
    fun `a search after a refused save does not back up a claim that it was saved`() = runTest {
        every { registry.get("search_memory") } returns object : Skill {
            override val name = "search_memory"
            override val description = ""
            override val schema = SkillSchema()
            override suspend fun execute(call: SkillCall): SkillResult = SkillResult.Success("evidence")
        }
        toolSet.resetTurnState()
        toolSet.setTurnConversation("chat")
        toolSet.saveMemory("Corin sleeps on the sofa")
        toolSet.searchMemory("sofa")
        assertFalse(toolSet.actionRanInTurn())

        toolSet.resetTurnState()
        toolSet.searchMemory("sofa")
        assertTrue(toolSet.actionRanInTurn())
    }
}
