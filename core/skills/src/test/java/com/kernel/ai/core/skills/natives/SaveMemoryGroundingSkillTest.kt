package com.kernel.ai.core.skills.natives

import android.util.Log
import com.kernel.ai.core.skills.SkillOutcomeEvents
import com.kernel.ai.core.skills.OutsideContent
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.CoreMemoryEntity
import com.kernel.ai.core.memory.entity.EpisodicMemoryEntity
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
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

    @Test
    fun `the chat does not save a fact itself after a save, a refused save or a refusing gate`() = runTest {
        toolSet.resetTurnState()
        toolSet.setTurnConversation("chat")
        assertFalse(toolSet.saveHandledInTurn())
        toolSet.saveMemory("Nick's cat sleeps on the sofa")
        assertTrue(toolSet.saveHandledInTurn())
        toolSet.resetTurnState()
        assertFalse(toolSet.saveHandledInTurn())
        toolSet.saveMemory("Corin sleeps on the sofa")
        assertTrue(toolSet.saveFailedInTurn() && toolSet.saveHandledInTurn() && !toolSet.actionWithoutSaveInTurn())
        toolSet.resetTurnState()
        toolSet.setFramedTurnGate(com.kernel.ai.core.skills.FramedTurnGate(mockk(relaxed = true), ranIntents = setOf("save_memory"), readOnly = false))
        assertTrue(toolSet.saveHandledInTurn())
    }

    /** Row K1 on the S21, 2 January (#3422). */
    @Test
    fun `and eggs too after a shopping request saves nothing, and the model is told so`() = runTest {
        coEvery { memory.getAllCoreMemories() } returns listOf(
            CoreMemoryEntity(id = "m1", content = "Nick is allergic to shellfish.", createdAt = 1, lastAccessedAt = 1, source = "user"),
        )
        fun stored(vararg said: String) {
            val added = """{"skillName":"add_to_list","requestJson":"{}"}"""
            coEvery { messages.getModelFacingByConversation("chat") } returns said.mapIndexed { i, text ->
                MessageEntity("$i", "chat", if (i % 2 == 0) "user" else "assistant", text, null, i.toLong(), toolCallJson = added.takeIf { i == 1 })
            }
        }
        suspend fun answer(content: String): String {
            toolSet.resetTurnState()
            toolSet.setTurnConversation("chat")
            return toolSet.saveMemory(content).getValue("result")
        }
        stored("Add milk to my shopping list", "Added milk to your shopping list.", "And eggs too")
        assertEquals(KernelAIToolSet.SAVE_REFUSED_FOR_MODEL, answer("Nick is allergic to shellfish and eggs"))
        assertTrue(toolSet.saveFailedInTurn() && !toolSet.memorySavedInTurn())
        // The one before it did nothing either, so this is still about the list.
        stored("Add milk to my shopping list", "Added milk to your shopping list.", "And eggs too", "Eggs are great.", "oh and prawns")
        assertEquals(KernelAIToolSet.SAVE_REFUSED_FOR_MODEL, answer("Nick is allergic to shellfish and prawns"))
        coVerify(exactly = 0) { memory.addCoreMemory(any(), any(), any(), any(), any(), any()) }

        stored("Add milk to my shopping list", "Added milk to your shopping list.", "I'm allergic to eggs too")
        answer("Nick is allergic to eggs")
        assertTrue(toolSet.memorySavedInTurn())
    }

    /** Row T5 on the S21, 26 Dec: "Forget the milk" was stored as "User has asked to forget the milk." (#3179). */
    @Test
    fun `a request to forget never becomes a memory`() = runTest {
        for (request in listOf("Forget the milk", "Yeah nah, forget the milk mate", "can you forget the milk please", "Forget the milk. Forget the bread too.")) {
            for (content in listOf("User has asked to forget the milk.", "Nick wants to forget the milk", "Nick has a milk allergy", "Nick no longer needs milk")) {
                chat("user" to "Remember that I have a milk allergy", "assistant" to "Saved.", "user" to request)
                assertInstanceOf(SkillResult.Failure::class.java, save(content), "$request / $content")
                toolSet.resetTurnState()
                toolSet.setTurnConversation("chat")
                toolSet.saveMemory(content)
                assertFalse(toolSet.memorySavedInTurn(), "$request / $content")
            }
        }
        coVerify(exactly = 0) { memory.addCoreMemory(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a fact beside a request to forget is still saved, and the request is not`() = runTest {
        for (said in listOf("Forget the milk, I'm allergic to oats", "I'm allergic to oats. Forget the milk.", "Forget the milk and remember I'm allergic to oats")) {
            chat("user" to "Remember that I have a milk allergy", "assistant" to "Saved.", "user" to said)
            assertInstanceOf(SkillResult.Failure::class.java, save("User has asked to forget the milk."), said)
            assertInstanceOf(SkillResult.Success::class.java, save("Nick is allergic to oats"), said)
        }
        // Speech has no stops. A lost allergy does real harm.
        for ((said, content) in listOf(
            "Forget the milk I'm allergic to oats", "forget the milk im allergic to oats", "Forget the milk because I'm allergic to oats", "Forget the milk cause I am allergic to oats",
            "Forget the milk - I'm allergic to oats", "Forget the milk \u2013 I'm allergic to oats", "Forget the milk \u2014 I'm allergic to oats", "Forget the milk: I'm allergic to oats",
            "Can you forget the milk as I\u2019m allergic to oats please",
        ).map { it to "Nick is allergic to oats" } + listOf(
            "Forget the milk as I'm vegetarian" to "Nick is vegetarian", "Forget the milk since I'm vegetarian" to "Nick is vegetarian", "Forget the milk I'm coeliac" to "Nick is coeliac",
            "Forget the milk I have diabetes" to "Nick has diabetes", "Forget the milk I can't eat gluten" to "Nick can't eat gluten", "Forget the milk my son is coeliac" to "Nick's son is coeliac",
        )) {
            chat("user" to said)
            for (request in listOf("User asked to forget the milk.", "User has asked to forget the milk", "Nick wants to forget the milk")) assertInstanceOf(SkillResult.Failure::class.java, save(request), said)
            assertInstanceOf(SkillResult.Success::class.java, save(content), said)
        }
        // The statement itself is what they ask to forget.
        for (said in listOf(
            "Forget that I'm allergic to oats", "forget I'm allergic to oats", "Forget the fact that I'm allergic to oats", "Forget the oats I'm allergic to",
            "forget that my son is allergic to oats", "Forget my son is allergic to oats", "forget what I said about oats",
        )) {
            chat("user" to said)
            for (content in listOf("Nick is allergic to oats", "User asked to forget oats", "Nick's son is allergic to oats")) assertInstanceOf(SkillResult.Failure::class.java, save(content), "$said / $content")
        }
        // "That" is the message before.
        chat("user" to "My sister lives in Nelson", "assistant" to "Nice.", "user" to "Forget the running plan and remember that")
        assertInstanceOf(SkillResult.Failure::class.java, save("User asked to forget the running plan"))
        assertInstanceOf(SkillResult.Success::class.java, save("Nick's sister lives in Nelson"))
        for ((said, content) in listOf(
            "Don't forget I'm allergic to oats" to "Nick is allergic to oats",
            "Remember that I get tired and forget my keys" to "Nick gets tired and forgets his keys",
            "I always forget my keys, keep that in mind" to "Nick always forgets his keys",
        )) {
            chat("user" to said)
            assertInstanceOf(SkillResult.Success::class.java, save(content), said)
        }
    }

    @Test
    fun `a gate that lets the model only read, and ran nothing, leaves the fact unsaved`() {
        fun gated(ran: Set<String> = emptySet(), memories: List<String> = emptyList(), readOnly: Boolean = true) {
            toolSet.resetTurnState()
            toolSet.setFramedTurnGate(com.kernel.ai.core.skills.FramedTurnGate(mockk(relaxed = true), ranIntents = ran, savedMemories = memories, readOnly = readOnly))
        }
        gated()
        assertTrue(toolSet.saveHandledInTurn() && toolSet.actionWithoutSaveInTurn() && toolSet.nothingRanInReadOnlyTurn())
        gated(ran = setOf("send_sms"))
        assertTrue(toolSet.actionWithoutSaveInTurn() && !toolSet.nothingRanInReadOnlyTurn())
        gated(memories = listOf("my gate code is 7719"))
        assertFalse(toolSet.actionWithoutSaveInTurn())
        gated(readOnly = false)
        assertFalse(toolSet.actionWithoutSaveInTurn() || toolSet.nothingRanInReadOnlyTurn())
        toolSet.setFramedTurnGate(null)
        assertFalse(toolSet.actionWithoutSaveInTurn() || toolSet.nothingRanInReadOnlyTurn())
    }

    @Test
    fun `the chat does not save a fact itself after any action, whatever came of it`() = runTest {
        val actions = listOf("send_sms", "send_email", "add_to_list", "create_note", "add_reminder", "create_calendar_event", "set_alarm", "make_call", "no_such_intent")
        every { registry.get("get_system_info") } returns null
        for (result in listOf(SkillResult.Success("Done."), SkillResult.Failure("run_intent", "No."))) {
            every { registry.get("run_intent") } returns mockk(relaxed = true) { every { name } returns "run_intent"; coEvery { execute(any()) } returns result }
            for (intent in actions) {
                toolSet.resetTurnState()
                toolSet.runIntent(intent, "{}")
                toolSet.getSystemInfo()
                assertTrue(toolSet.saveHandledInTurn() && intent in toolSet.actionRequestsInTurn(), intent)
                // A note, a reminder or an event keeps the words.
                assertEquals(intent !in setOf("create_note", "add_reminder", "create_calendar_event"), toolSet.actionWithoutSaveInTurn(), intent)
            }
            // A lookup keeps nothing.
            for (lookup in listOf("get_time", "get_battery")) {
                toolSet.resetTurnState()
                toolSet.runIntent(lookup, "{}")
                assertFalse(toolSet.saveHandledInTurn() || toolSet.actionWithoutSaveInTurn(), lookup)
            }
        }
        // The router ran a part of the message.
        toolSet.resetTurnState()
        toolSet.setFramedTurnGate(com.kernel.ai.core.skills.FramedTurnGate(mockk(relaxed = true), ranIntents = setOf("send_sms"), readOnly = false))
        assertTrue(toolSet.saveHandledInTurn())
    }

    @Test
    fun `beside a command an unclear fact gets the line and a bare command does not`() {
        val timer = """{"intent_name":"set_timer","parameters":{"duration":"600"}}"""
        for ((message, fact) in listOf(
            "Set a timer for ten minutes, nut allergy, keep that in mind" to "nut allergy",
            "Set a timer for ten minutes, the blue ones, remember that" to "the blue ones",
            "Set a timer for ten minutes, and nuts are off limits, remember that" to "Nuts are off limits",
            "Turn on the torch, the other one is mine, remember that" to "the other one is mine",
        )) assertEquals(SAVE_NOT_CLEAR.replaceFirst("That", "\"$fact\""), skill.notSavedBesideAction(message, timer), message)
        for (message in listOf(
            "Set a timer for ten minutes, please don't forget", "Turn on the lights, and the heater, don't forget", "Set alarms for seven, and half past eight, don't forget",
            "Set a timer for ten minutes, and turn on the torch, don't forget",
        )) assertEquals(null, skill.notSavedBesideAction(message, timer), message)
    }

    @Test
    fun `beside a list the line comes only when no word of the fact is on it`() {
        fun list(item: String) = """{"intent_name":"add_to_list","parameters":{"item":"$item","list_name":"shopping"}}"""
        fun line(fact: String, text: String = SAVE_NOT_CLEAR) = text.replaceFirst("That", "\"$fact\"")
        assertEquals(line("I'm vegan"), skill.notSavedBesideAction("add milk and remember I'm vegan", list("milk")))
        assertEquals(line("she's vegan", SAVE_NEEDS_NAME), skill.notSavedBesideAction("Add milk to my list, she's vegan, remember that", list("milk")))
        for (message in listOf("We're out of milk and rice, add that to my list and don't forget", "Add milk to the shopping list, don't forget", "Add milk, oat milk and eggs, don't forget")) {
            assertEquals(null, skill.notSavedBesideAction(message, list("milk")), message)
        }
        // A reminder that has a part of the words is as before: no list rule.
        assertEquals(line("My sister Corin hates milk"), skill.notSavedBesideAction("My sister Corin hates milk, remember that", """{"intent_name":"set_alarm","parameters":{"label":"milk"}}"""))
        // The router changed the list; its note is all that is known of it.
        toolSet.resetTurnState()
        toolSet.setFramedTurnGate(com.kernel.ai.core.skills.FramedTurnGate(mockk(relaxed = true), handOffText = "[System: Added milk to your shopping list.]\n\nremember I'm vegan", ranIntents = setOf("add_to_list"), readOnly = false))
        assertTrue(toolSet.actionWithoutSaveInTurn())
        assertEquals(line("I'm vegan"), skill.notSavedBesideAction("[System: Added milk to your shopping list.]\n\nremember I'm vegan", toolSet.actionRequestsInTurn()))
        assertEquals(null, skill.notSavedBesideAction("remember we need milk", toolSet.actionRequestsInTurn()))
    }

    @Test
    fun `a fact with a bare her or him is unclear, one with her car is not`() {
        for (fact in listOf(
            "my keys are with her", "My passport is with him", "Our spare keys are with her until Friday", "my car is hers", "The ladder is with him", "Keys are with her", "Spare keys are with her", "My Toyota is with him on Mondays",
            "my charger is for her", "my jacket is with them", "our dinner is with him, not at home", "my blue bike belongs to him",
            "My sister wants me to ring her on Sundays", "Rosalind likes flowers when I visit her", "Rosalind's dad picks her up", "My dog limps when I walk her", "My boss says Corin helps him", "My mum has my spare keys with her",
        )) {
            assertEquals(AskedFact.Reading.Unclear(fact, needsName = "hers" !in fact), AskedFact.read("$fact, remember that"), fact)
        }
        for (fact in listOf(
            "My sister needs her car", "Rosalind likes her tea black", "My boss parks his car outside", "My keys are with Rosalind",
        )) assertEquals(AskedFact.Reading.Fact(fact), AskedFact.read("$fact, remember that"), fact)
    }

    @Test
    fun `a very long message is read in no time`() = runTest {
        val long = listOf("!", "...", "?! ", "a ", "so ", "and ", "I am ", "Rosalind ", "Rosalind and ", "my sister ", "please, ", "imagine ", "the film is a ", "\n", "**a ", "remember ", "don't forget that ").map { it.repeat(20_000 / it.length) }
        AskedFact.read("I'm vegan, remember that")
        for (text in long) for (message in listOf(text, "I'm vegan, keep that in mind$text", "${text}keep that in mind", "I'm vegan ${text.take(900)}, remember that")) {
            val start = System.nanoTime()
            val reading = AskedFact.read(message)
            if (message.trim().length > 1_000) assertFalse(reading is AskedFact.Reading.Fact)
            val ms = (System.nanoTime() - start) / 1_000_000
            assertTrue(ms < 100, "${text.take(20)}: $ms ms")
        }
    }

    private fun verifySaves(count: Int) =
        coVerify(exactly = count) { memory.addCoreMemory(content = any(), source = any(), embeddingVector = any(), origin = any(), sourceMessageIds = any(), statesFact = any()) }

    @Test
    fun `a pronoun joined to a person from an older memory is refused, and the reply does not claim a save`() = runTest {
        val result = assertInstanceOf(SkillResult.Failure::class.java, save("Corin sleeps on the sofa"))

        assertEquals(SAVE_NOT_SUPPORTED, result.error)
        assertTrue(result.error.startsWith("That isn't saved"))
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

    /** #1828: the model is no longer shown an archived memory, so its names say nothing about where the model got one. */
    @Test
    fun `an active summary counts as an older text and an archived one does not`() = runTest {
        fun summary(status: String) = flowOf(
            listOf(EpisodicMemoryEntity(id = "e", conversationId = "old", content = "Nick's brother is called Teague.", createdAt = 0L, status = status)),
        )
        every { memory.observeEpisodicMemories() } returns summary("active")
        assertInstanceOf(SkillResult.Failure::class.java, save("Teague sleeps on the sofa"))

        every { memory.observeEpisodicMemories() } returns summary("archived")
        assertInstanceOf(SkillResult.Success::class.java, save("Teague sleeps on the sofa"))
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
        coEvery { memory.addCoreMemory(content = any(), source = any(), embeddingVector = any(), origin = any(), sourceMessageIds = any(), statesFact = any()) } throws IllegalStateException("cat sofa")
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

    private fun confirms(memoryText: String, vararg turns: Pair<String, String>, tools: Map<Int, String> = emptyMap()): Boolean = runBlocking {
        coEvery { messages.getModelFacingByConversation("chat") } returns turns.mapIndexed { i, (role, text) ->
            MessageEntity(id = "$i", conversationId = "chat", role = role, content = text, thinkingText = null, timestamp = i.toLong(), toolCallJson = tools[i])
        }
        skill.refusal(memoryText, "chat") == null
    }

    @Test
    fun `a bare save request or a short yes confirms Jandal's reply`() {
        val recipe = "Pancakes: whisk 1 cup flour, 1 egg and 300 ml milk, rest ten minutes, then fry in butter."
        val stored = "Pancake recipe: 1 cup flour, 1 egg, 300 ml milk, rest ten minutes, fry in butter"
        for (request in listOf("yes, remember that", "Save this", "remember that please", "Can you save that recipe for later?", "keep that in mind", "don't forget that")) {
            assertTrue(confirms(stored, "user" to "how do I make those", "assistant" to recipe, "user" to request), request)
        }
        assertTrue(confirms("Nick has a peanut allergy", "user" to "can I eat satay", "assistant" to "That depends. Do you have a peanut allergy?", "user" to "Yes"))
        assertTrue(
            confirms("Nick lives in Nelson and works from home", "user" to "hi", "assistant" to "So you live in Nelson and work from home?", "user" to "Yep that's right"),
        )
        assertTrue(confirms("Nick lives in Nelson", "user" to "hi", "assistant" to "You live in Nelson. Is that right?", "user" to "yes"))
        assertTrue(confirms("Nick has 2 kids", "user" to "hi", "assistant" to "How many kids do you have?", "user" to "two"))
        assertTrue(
            confirms("Nick prefers window seats on long haul flights", "user" to "hi", "assistant" to "Aisle or window seat on long haul flights?", "user" to "window"),
        )
    }

    @Test
    fun `other answers confirm nothing`() {
        assertFalse(confirms("Nick has a peanut allergy", "user" to "can I eat satay", "assistant" to "Do you have a peanut allergy?", "user" to "no"))
        assertFalse(confirms("Nick has 3 kids", "user" to "hi", "assistant" to "How many kids do you have?", "user" to "two"))
        assertFalse(confirms("Nick prefers aisle seats", "user" to "hi", "assistant" to "Aisle or window seat?", "user" to "window"))
        assertFalse(confirms("Nick prefers tea", "user" to "hi", "assistant" to "Do you prefer tea or coffee?", "user" to "the second one"))
        assertFalse(confirms("Nick likes skiing", "user" to "hi", "assistant" to "Skiing is fun in Wanaka.", "user" to "yes"), "no question was asked")
        assertFalse(confirms("Nick likes skiing", "user" to "hi", "assistant" to "Do you like skiing?", "user" to "what's the time"))
        assertFalse(confirms("Nick likes skiing", "user" to "hi", "assistant" to "Do you like skiing?", "user" to "don't remember that"))
    }

    @Test
    fun `a request with its own fact does not bring in Jandal's reply`() {
        assertFalse(
            confirms(
                "Corin is allergic to penicillin",
                "user" to "my cat went to the vet", "assistant" to "Poor thing! Does Corin like cats?", "user" to "Remember that she's allergic to penicillin",
            ),
        )
    }

    @Test
    fun `a reply is not confirmed when outside content came into the chat`() {
        val turns = arrayOf("user" to "hi", "assistant" to "A page.", "user" to "ok", "assistant" to "Your bank is Kauri Mutual.", "user" to "yes, remember that")
        val memoryText = "Nick's bank is Kauri Mutual"
        val local = """{"skillName":"set_timer"}"""

        assertTrue(confirms(memoryText, *turns))
        assertTrue(confirms(memoryText, *turns, tools = mapOf(1 to local)))
        listOf(OutsideContent.marked(null), OutsideContent.marked(local), "not json").forEach {
            assertFalse(confirms(memoryText, *turns, tools = mapOf(1 to it)), it)
            assertFalse(confirms(memoryText, *turns, tools = mapOf(3 to it)), it)
        }
    }

    @Test
    fun `every tool that is not on the local list counts as outside content`() = runBlocking {
        suspend fun counts(name: String, vararg arguments: Pair<String, String>): Boolean {
            val before = OutsideContent.runs()
            val tool = mockk<Skill>(relaxed = true) { coEvery { execute(any()) } returns SkillResult.Success("text") }
            SkillOutcomeEvents.execute(tool, SkillCall(name, mapOf(*arguments)))
            return OutsideContent.runs() > before
        }
        for (name in listOf("query_wikipedia", "search_memory", "run_js", "get_weather_gps", "a_new_tool", "run_intent")) assertTrue(counts(name), name)
        assertTrue(counts("run_intent", "intent_name" to "read_calendar_events"))
        for (name in listOf("set_timer", "load_skill", "save_memory")) assertFalse(counts(name), name)
        for (intent in listOf("set_alarm", "open_app", "navigate_to", "play_media", "pause_media")) {
            assertFalse(counts("run_intent", "intent_name" to intent), intent)
        }
    }

    @Test
    fun `a native save runs the check once`() = runTest {
        toolSet.resetTurnState()
        toolSet.setTurnConversation("chat")
        toolSet.saveMemory("Nick's cat sleeps on the sofa")
        coVerify(exactly = 1) { messages.getModelFacingByConversation("chat") }
    }

    private fun nativeSave(vararg contents: String): List<String?> {
        toolSet.resetTurnState()
        toolSet.setTurnConversation("chat")
        return contents.map { toolSet.saveMemory(it)["result"] }
    }

    @Test
    fun `an unasked code is not saved, the model is told so, and no log holds it`() = runTest {
        chat("user" to "the gate code is 4821, can you text it to Mum")
        assertEquals(listOf(KernelAIToolSet.SECRET_REFUSED_FOR_MODEL), nativeSave("Nick's gate code is 4821"))
        assertTrue(toolSet.saveFailedInTurn())
        assertEquals(SECRET_NOT_SAVED, toolSet.saveReportInTurn())
        // The text form of the call.
        assertEquals(SECRET_NOT_SAVED, (save("Nick's gate code is 4821") as SkillResult.Failure).error)
        verifySaves(0)
        assertTrue(logs.isNotEmpty())
        logs.forEach { assertFalse(it.contains("4821"), it) }
    }

    @Test
    fun `an asked code is saved, and beside an unasked one the other facts are`() = runTest {
        chat("user" to "remember my gate code is 4821")
        assertEquals(listOf("✓ Saved: \"Nick's gate code is 4821\"."), nativeSave("Nick's gate code is 4821"))

        chat("user" to "The gate code is 4821, text it to Mum. She likes olives, remember that.")
        assertEquals(listOf("✓ Saved: \"Nick's mum likes olives.\"."), nativeSave("The gate code is 4821. Nick's mum likes olives."))
        // The user asked for the olives only, so the refused code adds no line.
        nativeSave("Nick's mum likes olives", "The gate code is 4821")
        assertEquals("✓ Saved: \"Nick's mum likes olives\".", toolSet.saveReportInTurn())
    }

    @Test
    fun `a request to save is recognised`() {
        listOf(
            "remember that I don't eat meat", "I don't eat meat, keep that in mind. What can I cook tonight?", "yes, remember that", "please save this",
            "Can you remember my shoe size is 9", "and don't forget I'm vegan", "make a note: I'm vegan",
        ).forEach { assertTrue(SaveRequest.isAsked(it, null), it) }
        assertTrue(SaveRequest.isAsked("yes please", "Want me to remember that?"))
        listOf("I don't eat meat. What can I cook tonight?", "do you remember my name", "I can't remember the song", "how do I save money", "yes").forEach {
            assertFalse(SaveRequest.isAsked(it, "Do you like soup?"), it)
        }
    }

    @Test
    fun `the tool set passes the chat of the running generation and drops it afterwards`() = runTest {
        toolSet.withFramedTurnGate(null) {
            toolSet.setTurnConversation("chat")
            assertTrue("result" in toolSet.saveMemory("Nick's cat sleeps on the sofa"))
        }
        assertEquals(KernelAIToolSet.SAVE_REFUSED_FOR_MODEL, toolSet.saveMemory("Nick's cat sleeps on the sofa")["result"])
    }

    @Test
    fun `a refused save is told to the model only, and records no tool`() = runTest {
        toolSet.resetTurnState()
        toolSet.setTurnConversation("chat")

        assertEquals(mapOf("result" to KernelAIToolSet.SAVE_REFUSED_FOR_MODEL), toolSet.saveMemory("Corin sleeps on the sofa"))

        assertNull(toolSet.terminalToolName())
        assertFalse(toolSet.wasToolCalled())
        assertFalse(toolSet.actionRanInTurn())
        assertTrue(toolSet.saveFailedInTurn())
        assertEquals(SAVE_NOT_SUPPORTED, toolSet.saveReportInTurn())
        toolSet.resetTurnState()
        assertFalse(toolSet.saveFailedInTurn())
    }

    @Test
    fun `the report says what was saved beside a refusal`() = runTest {
        val saved = "✓ Saved: \"Nick's cat sleeps on the sofa\"."
        toolSet.resetTurnState()
        toolSet.setTurnConversation("chat")
        toolSet.saveMemory("Nick's cat sleeps on the sofa")
        toolSet.saveMemory("Corin sleeps on the sofa")
        assertEquals("$saved\n$REST_NOT_SUPPORTED", toolSet.saveReportInTurn())

        // The model corrects itself: the confirmation is enough.
        toolSet.resetTurnState()
        toolSet.saveMemory("Corin sleeps on the sofa")
        toolSet.saveMemory("Nick's cat sleeps on the sofa")
        assertEquals(saved, toolSet.saveReportInTurn())
        assertTrue(toolSet.actionRanInTurn())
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

    @Test
    fun `an unclear request for a code says that it is not saved`() = runTest {
        listOf("i don't know why they changed it just remember the gate code is 7719", "Never mind the old one just remember my gate code is 7719").forEach { said ->
            chat("user" to said)
            assertEquals(SECRET_NOT_SAVED, (skill.saveAsked(said, "chat") as? SkillResult.Failure)?.error, said)
        }
        coVerify(exactly = 0) { memory.addCoreMemory(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    /** #3162 beside #3167: the app ran the command and said its line about the code. Only the code is kept. */
    @Test
    fun `yes to the app's line saves the code of a turn in which a command ran`() = runTest {
        for (said in listOf(
            "My boat code is 5160", "Turn off the torch. My boat code is 5160", "My boat code is 5160. Set a timer for 5 minutes.",
            "Turn off the torch. My boat code is 5160. Set a timer for 5 minutes. Remember my dog is called Max.",
        )) {
            val saved = mutableListOf<String>()
            coEvery { memory.addCoreMemory(capture(saved), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns "id"
            chat("user" to said, "assistant" to "The torch is off.", "assistant" to SECRET_NOT_SAVED, "user" to "yes please")
            val rows = messages.getModelFacingByConversation("chat")
            coEvery { messages.getByConversation("chat") } returns rows
            val result = skill.saveThat("save that", "chat", emptyList())
            assertInstanceOf(SkillResult.Success::class.java, result, "$said: $result")
            assertEquals(1, saved.size, said)
            assertTrue("boat code is 5160" in saved.single() && listOf("torch", "timer", "Max").none { it in saved.single() }, "$said: $saved")
        }
    }

    @Test
    fun `a save in run_intent, as text or as a tool call, gets every check of save_memory (#3178)`() = runTest {
        val runIntent = mockk<Skill>()
        every { registry.get("run_intent") } returns runIntent
        val executor = SkillExecutor(registry)
        chat("user" to "my shed code is 4821", "assistant" to "Got it.", "user" to "my cat sleeps on the sofa")
        suspend fun asText(content: String) = listOf(
            """{"name":"run_intent","arguments":{"intent_name":"save_memory","content":"$content"}}""",
            """{"name":"run_intent","arguments":{"intent_name":"Save-Memory","content":"$content"}}""",
            """{"name":"run_intent","arguments":{"intent_name":"save_memory","parameters":{"content":"$content"}}}""",
        ).map { executor.execute(it, conversationId = "chat") }

        for (refused in listOf("Nick's shed code is 4821", "Corin sleeps on the sofa")) {
            val direct = save(refused)
            assertInstanceOf(SkillResult.Failure::class.java, direct, refused)
            asText(refused).forEach { assertEquals(direct, it, refused) }
            for (name in listOf("save_memory", "Save-Memory")) {
                toolSet.resetTurnState()
                toolSet.setTurnConversation("chat")
                toolSet.runIntent(name, """{"content":"$refused"}""")
                assertTrue(toolSet.saveFailedInTurn(), "$name: $refused")
            }
        }
        coVerify(exactly = 0) { memory.addCoreMemory(any(), any(), any(), any(), any(), any()) }

        asText("Nick's cat sleeps on the sofa").forEach { assertInstanceOf(SkillResult.Success::class.java, it) }
        coVerify(exactly = 0) { runIntent.execute(any()) }
    }

    @Test
    fun `an exception's message is in no reply (#3178)`() = runTest {
        coEvery { profile.getName() } throws IllegalStateException("no such column: x")
        val broken = mockk<Skill>()
        every { broken.schema } returns SkillSchema()
        coEvery { broken.execute(any()) } throws IllegalStateException("no such column: x")
        every { registry.get("broken") } returns broken

        assertEquals(SkillResult.unexpected("save_memory"), save("Nick's cat sleeps on the sofa"))
        assertEquals(SkillResult.unexpected("broken"), SkillExecutor(registry).execute("""{"name":"broken","arguments":{}}"""))
        assertEquals(UnknownIntentReplies.GENERIC_REPLY, SkillResult.unexpected("broken").error)
    }
}
