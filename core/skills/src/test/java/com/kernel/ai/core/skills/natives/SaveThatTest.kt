package com.kernel.ai.core.skills.natives

import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.repository.MemoryOrigin
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.OutsideContent
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.slot.SlotAnswers
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.flowOf
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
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
    private val origins = mutableListOf<String>()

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
        coEvery { memory.addCoreMemory(content = capture(stored), source = any(), embeddingVector = any(), origin = capture(origins), sourceMessageIds = any(), statesFact = any()) } returns "id"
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
        origins.clear()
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
            "Nick wants to remember that the bins are by the side gate" to "The bins are by the side gate",
            "Nick asked me to save the fact that Nick is allergic to nuts." to "Nick is allergic to nuts",
            "The user is asking to store information regarding the bins being by the side gate" to "The bins are by the side gate",
            "The user wants to save the fact that their locker code is 4471" to "Nick's locker code is 4471",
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

    @Test
    fun `only the user's own statement is stored as stated by the user`() {
        after("my gumboots are size 9", "User wants to save this information.")
        assertEquals(listOf(MemoryOrigin.USER_STATED), origins)
        // The model's own words, also when they hold the same fact.
        for (content in listOf("The user wants to save that the bins are by the side gate", "the bins are by the side gate")) {
            after("the bins are by the side gate", content)
            assertEquals(listOf(MemoryOrigin.MODEL_EXTRACTED), origins, content)
        }
        // Jandal's reply, confirmed by the user, is not the user's statement.
        saved(
            "The bins go out on Friday",
            row(0, "user", "which day do the bins go out"), row(1, "assistant", "The bins go out on Friday."), row(2, "user", "save that"),
        )
        assertEquals(listOf(MemoryOrigin.MODEL_EXTRACTED), origins)
    }

    @Test
    fun `a topic the statement does not share is not replaced by the statement`() {
        val yellow = "my tomato leaves are yellow"
        for (content in listOf(
            "The user wants to save information about Epsom salts", "The user wants to save information about Epsom salts for tomato plants",
            "User wants to save information about their dog", "User wants to save the previous exchange about Epsom salts", "The user wants to save the recipe",
        )) assertNull(after(yellow, content), content)
        assertEquals("Nick's tomato leaves are yellow", after(yellow, "User wants to save information about their tomato leaves"))
        assertEquals("Nick's tomato leaves are yellow", after(yellow, "User wants to save the previous exchange about yellow leaves"))
    }

    @Test
    fun `a real want or thing keeps its words`() {
        val album = "Nick wants to record an album and his studio is in Napier"
        assertEquals(album, after("I want to record an album and my studio is in Napier", album))
        assertEquals("Current job is at the port", after("my current job is at the port", "Current job is at the port"))
        // The older guard asks about these (#3112). They must not be cut up.
        for (want in listOf("Nick wants to save money because the rent is going up", "Nick wants to save that money for the kids", "Nick wants to store the boat that is in the garage")) {
            assertNull(after(want.replace("Nick wants", "I want"), want), want)
            assertEquals("", SaveThat.read(want, "Nick").text)
        }
    }

    /** The chat notes slot answers only while the app runs: with [noted] false it is a question of the model, or a restart. */
    private fun chat(first: String, reply: String, statement: String, noted: Boolean = false): String? {
        val id = if (noted) "noted".also(SlotAnswers::note) else "not noted"
        val rows = listOf("user" to first, "assistant" to reply, "user" to statement, "assistant" to "OK.", "user" to "save that")
            .mapIndexed { i, (role, text) -> row(i, role, text) }
        return saved(nothing, *rows.mapIndexed { i, r -> if (i == 2) r.copy(id = id) else r }.toTypedArray())
    }

    @Test
    fun `an answer to a slot question is not a statement`() {
        val long = "I can text them for you. Tell me the words that you want me to send. What should it say?"
        assertNull(chat("text mum", long, "I'm running late", noted = true))
        for (noted in listOf(true, false)) {
            for (question in listOf("What should the text say?", "Sure! What should the text say?", "Okay, what should the text say?", "For the text, what should it say?")) {
                assertNull(chat("text mum", question, "I'm running late", noted), "$question noted=$noted")
            }
        }
    }

    @Test
    fun `a reply that says something and then asks does not block the save`() {
        for (reply in listOf("Lima. Anything else I can help with?", "Nice, do you garden much?", "Good one! Do you collect shoes?")) {
            assertEquals("Nick's shoe size is 11", chat("what's the capital of Peru?", reply, "my shoe size is 11"), reply)
        }
        assertEquals("Nick's shoe size is 11", chat("kia ora Jandal", "How can I help?", "my shoe size is 11"))
    }

    @Test
    fun `a topic that the statement does not share makes Jandal ask`() {
        assertNull(after("I park on level 3 at work", "The user would like me to remember their parking spot."))
        assertEquals("What would you like me to remember?", toolSet.terminalToolResult())
    }

    @Test
    fun `a text about the request only is never saved`() {
        val contents = listOf(
            "The user said: righto save that", "Save that information", "User confirmed they want this saved to memory.", "User prefers to save things.",
            "The user has provided information to be saved",
        )
        for (content in contents) {
            assertNull(after("where is the ladder?", content), content)
            assertEquals("the ladder is behind the shed", after("the ladder is behind the shed", content), content)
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

    /** Row C2c of the S21 checks (#3146). The model still gets these after "yes, remember that" to a question. */
    @Test
    fun `a text about the request only is not saved after a recipe`() {
        for (content in listOf(
            "remember that", "remember that Nick said Yes, remember that", "User agreed to remember that", "Nick confirmed the request to save", "The user said yes, please remember this",
        )) {
            for (request in listOf("yes, remember that", "ok save that recipe")) {
                assertNull(saved(content, row(0, "user", "Give me a simple pancake recipe"), row(1, "assistant", "Mix flour, egg and milk. Anything else?"), row(2, "user", request)), content)
            }
        }
        assertEquals("Nick likes to be told the plan early", after("I like to be told the plan early", "Nick likes to be told the plan early"))
        assertEquals("The bins go out on Friday", saved("The bins go out on Friday", row(0, "user", "bin day?"), row(1, "assistant", "The bins go out on Friday. Right?"), row(2, "user", "yes, remember that")))
    }

    @Test
    fun `the app answers a message that only asks for a save`() {
        val none = "Good to know."
        for (text in listOf("save that", "Yes, remember that!", "remember that", "bear that in mind", "keep that in mind please", "don't forget that", "add that to your memory", "write that down", "can you remember this?", "make a note of that", "righto save that")) {
            assertTrue(SaveRequest.isForTheApp(text, none), text)
            assertTrue(SaveRequest.isForTheApp(text, null), text)
        }
        for (text in listOf(
            "keep it", "keep that", "keep it down", "keep it cool please", "store it cool", "save that recipe", "remember that I'm vegan", "add that", "put it in", "can you write it for me", "will that save", "forget that", "don't save that", "yes", "save", "save that and set a timer",
        )) assertFalse(SaveRequest.isForTheApp(text, none), text)
        for (reply in listOf("Would you like the metric version?", "Mix it. Want more? Just ask.", "I can remember that for you.", "Let me know if I should keep it.", "I'll save it if you\u2019d like.")) {
            assertFalse(SaveRequest.isForTheApp("yes, remember that", reply), reply)
            assertTrue(SaveRequest.isForTheApp("remember that", reply), reply)
        }
    }

    @Test
    fun `an answer to an offer to save or keep goes to the model`() {
        for (text in listOf("keep it", "save it", "remember that", "yes, save it")) {
            assertFalse(SaveRequest.isForTheApp(text, "Do you want to save it or cancel?"), text)
        }
        assertFalse(SaveRequest.isForTheApp("keep it", "Keep the alarm or cancel it?"))
    }

    @Test
    fun `only a plain question or command holds no fact`() {
        for (text in listOf(
            "How old is the oldest tree?", "how old is the oldest tree", "Give me a simple pancake recipe", "What's the capital of Peru?", "where is the ladder", "How do I make scones?",
            "What can I cook tonight?", "Can you tell me a story?", "Set a timer for ten minutes", "turn on the torch", "please explain gravity", "how many people live in Nelson".replace("live", "are"),
        )) assertTrue(SaveThat.holdsNoFact(text), text)
        for (text in listOf(
            "My passport expires in March", "I start work at seven", "Start a new job on Monday", "Bin day changed to Thursday", "Book club starts at six", "Play rehearsal runs late", "Corin moved to Napier",
            "Will is my brother", "May suits me best", "Had two teeth out", "Turn 40 in June", "Open late on Fridays, the library", "When it rains the gate sticks", "What I love is jazz", "How I take tea: black",
            "What can I cook tonight, I'm vegan", "What can I cook for my son?", "Give me a recipe that Rosalind can eat", "Give me a recipe, no nuts", "Did you know Hester is vegan?", "Did I say I moved to Nelson?",
            "What's good for a cold? I sneeze a lot", "Remind me my car service is due", "Text Mum I'm late", "Set an alarm for six because I start early", "Prefer tea over coffee", "Level 3, bay 12", "thanks", "",
            "Give me ideas for Rosalind's birthday", "The dog hates thunder", "Our lease ends in October", "Never eat olives", "Tell me when the bus goes",
        )) assertFalse(SaveThat.holdsNoFact(text), text)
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
        coVerify(exactly = 0) { memory.addCoreMemory(content = any(), source = any(), embeddingVector = any(), origin = any(), sourceMessageIds = any(), statesFact = any()) }
    }
}
