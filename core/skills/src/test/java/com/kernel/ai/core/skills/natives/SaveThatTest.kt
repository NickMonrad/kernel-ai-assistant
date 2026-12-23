package com.kernel.ai.core.skills.natives

import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.OutsideContent
import com.kernel.ai.core.skills.SkillRegistry
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.flowOf
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** "Save that" after a statement (#3103), from the tool call to the stored text. All facts are made up. */
class SaveThatTest {
    private val messages = mockk<MessageDao>()
    private val memory = mockk<MemoryRepository>(relaxed = true)
    private val profile = mockk<UserProfileRepository>()
    private val embeddings = mockk<EmbeddingEngine>()
    private val registry = mockk<SkillRegistry>()
    private val toolSet = KernelAIToolSet(
        object : dagger.Lazy<SkillRegistry> {
            override fun get(): SkillRegistry = registry
        },
    )
    private val stored = mutableListOf<String>()

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        coEvery { profile.getName() } returns "Nick"
        coEvery { profile.get() } returns ""
        coEvery { embeddings.embedDocument(any()) } returns floatArrayOf(0.1f)
        coEvery { messages.modelFacingTextsWith(any(), any(), any()) } returns emptyList()
        every { memory.observeEpisodicMemories() } returns flowOf(emptyList())
        coEvery { memory.getAllCoreMemories() } returns emptyList()
        coEvery { memory.addCoreMemory(content = capture(stored), source = any(), embeddingVector = any()) } returns "id"
        every { registry.get("save_memory") } returns
            SaveMemorySkill(memory, embeddings, profile, mockk(relaxed = true), SavedMemoryCheck(messages, memory, profile))
    }

    @AfterEach
    fun tearDown() = unmockkStatic(Log::class)

    private fun row(i: Int, role: String, text: String, tool: String? = null, forget: String? = null) = MessageEntity(
        id = "$i", conversationId = "chat", role = role, content = text, thinkingText = null, timestamp = i.toLong(), toolCallJson = tool, forgetState = forget,
    )

    /** What is stored when the model sends [content] in a chat of [rows], or null when nothing is. */
    private fun saved(content: String, vararg rows: MessageEntity): String? {
        stored.clear()
        coEvery { messages.getByConversation("chat") } returns rows.toList()
        coEvery { messages.getModelFacingByConversation("chat") } returns rows.filter { it.forgetState == null }
        toolSet.resetTurnState()
        toolSet.setTurnConversation("chat")
        toolSet.saveMemory(content)
        return stored.singleOrNull()
    }

    private fun after(statement: String, content: String, request: String = "righto save that") =
        saved(content, row(0, "user", statement), row(1, "assistant", "Good to know."), row(2, "user", request))

    @Test
    fun `the three contents of the issue save the fact`() {
        assertEquals(
            "The green tarp is in the garage",
            after("the green tarp is in the garage", "The user wants to save the information that the green tarp is in the garage."),
        )
        assertEquals("The spare key is in the blue box", after("the spare key is in the blue box", "The user wants to save information about the spare key being in the blue box."))
        assertEquals("the spare key is in the blue box", after("the spare key is in the blue box", "User wants to save the previous exchange."))
    }

    @Test
    fun `the words about the request go and the fact is saved`() {
        val said = "my locker code is 4471, I'm allergic to nuts, the bins are by the side gate and my gumboots are size 9"
        listOf(
            "User wants to save that the bins are by the side gate" to "The bins are by the side gate",
            "The user would like me to remember that the bins are by the side gate." to "The bins are by the side gate",
            "Nick wants to remember the bins are by the side gate" to "The bins are by the side gate",
            "Nick asked me to save the fact that Nick is allergic to nuts." to "Nick is allergic to nuts",
            "The user is asking to store information regarding the bins being by the side gate" to "The bins are by the side gate",
            "The user wants to save their locker code is 4471" to "Nick's locker code is 4471",
            "The user has asked to remember that they are allergic to nuts" to "Nick is allergic to nuts",
            "The user wants to save the following information: Nick's gumboots are size 9" to "Nick's gumboots are size 9",
            "The user wants to save that the bins are by the side gate to memory." to "The bins are by the side gate",
            "Nick is allergic to nuts" to "Nick is allergic to nuts",
        ).forEach { (content, fact) -> assertEquals(fact, after(said, content), content) }
    }

    @Test
    fun `content that names no fact saves the user's own statement`() {
        listOf(
            Triple("my gumboots are size 9", "User wants to save this information.", "Nick's gumboots are size 9"),
            Triple("I drive a red ute", "The user wants to save the last message", "Nick drives a red ute"),
            Triple("btw, the ladder is behind the shed.", "that", "the ladder is behind the shed."),
            Triple("I'm allergic to nuts", "", "Nick is allergic to nuts"),
            Triple("we moved the freezer to the garage", "Nick wants to remember that this is important.", "we moved the freezer to the garage"),
            Triple("There's a spare key under the pot. The gate is at the back.", "The previous exchange", "There's a spare key under the pot. The gate is at the back."),
            Triple("the green tarp is in the garage", "The user wants to save information about the green tarp", "the green tarp is in the garage"),
        ).forEach { (statement, content, fact) -> assertEquals(fact, after(statement, content), content) }
        for (request in listOf("save that", "Yes, remember that please", "ok save this", "keep that in mind", "save that info")) {
            assertEquals("the ladder is behind the shed", after("the ladder is behind the shed", "User wants to save the previous exchange.", request), request)
        }
    }

    private val nothing = "User wants to save the previous exchange."

    @Test
    fun `nothing is saved when there is no statement before it`() {
        for (before in listOf(
            "where is the green tarp?", "where is the green tarp", "what's the capital of Peru", "how old is the oldest tree", "set a timer for ten minutes",
            "turn on the torch", "tell me a story", "I need a recipe for scones", "I want to know if the shop is open", "can you play some jazz",
            "thanks", "that's great", "she's allergic to nuts", "the tarp is in the garage. where is the ladder?",
        )) assertNull(after(before, nothing), before)
        assertNull(saved(nothing, row(0, "user", "save that")), "empty chat")
        assertNull(saved(nothing), "no rows")
        assertEquals("What would you like me to remember?", toolSet.terminalToolResult())
    }

    @Test
    fun `nothing is saved after outside text, a forgotten message, or for a request that names something else`() {
        val fact = row(0, "user", "the kea is a parrot")
        val request = row(2, "user", "save that")
        assertNull(saved(nothing, fact, row(1, "assistant", "A page about the kea.", OutsideContent.marked(null)), request))
        assertNull(saved(nothing, row(0, "user", "the kea is a parrot", forget = "forgotten"), row(1, "assistant", "OK"), request))
        assertNull(saved(nothing, fact, row(1, "assistant", "OK"), row(2, "user", "forget that", forget = "command"), row(3, "assistant", "OK"), row(4, "user", "save that")))
        assertNull(saved(nothing, fact, row(1, "assistant", "Scones: mix flour and milk."), row(2, "user", "save that recipe")))
        assertNull(saved(nothing, fact, row(1, "assistant", "OK"), row(2, "user", "save my locker code")))
    }

    @Test
    fun `the check of 3092 still decides on the fact in the content`() {
        assertNull(after("the green tarp is in the garage", "The user wants to save the information that Nick's bank is Kauri Mutual."))
        assertNull(after("I don't like olives", "The user wants to save that Nick likes olives"))
        assertNull(after("what's a good PIN?", "The user wants to save the information that Nick's PIN is 2019"))
        coVerify(exactly = 0) { memory.addCoreMemory(content = any(), source = any(), embeddingVector = any()) }
    }
}
