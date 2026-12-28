package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.profile.UserProfileParser
import com.kernel.ai.core.memory.profile.UserProfileYaml
import com.kernel.ai.core.memory.rag.MessageSearchResult
import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.repository.MemorySearchResult
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SearchMemorySkillTest {
    private val ragRepository = mockk<RagRepository>()
    private val userProfileRepository = mockk<UserProfileRepository>()
    private val skill = SearchMemorySkill(ragRepository, userProfileRepository)

    @Test
    fun `topical recall gives the model only filtered evidence`() = runTest {
        coEvery { userProfileRepository.getName() } returns null
        coEvery { ragRepository.searchMessages(any(), any(), any()) } returns listOf(
            MessageSearchResult(
                role = "user",
                content = "We discussed a dry cleaner last week",
                conversationId = "old-chat",
                timestamp = 1L,
                score = 0.1f,
            ),
        )
        coEvery {
            ragRepository.searchCoreAndEpisodic(any(), any(), includeSiblingContext = false)
        } returns listOf(
            MemorySearchResult(
                id = "coffee",
                content = "my favourite coffee is a flat white",
                source = "core",
                score = 0.2f,
            ),
            MemorySearchResult(
                id = "cleaner",
                content = "The user's preferred cleaner is Star Dry Cleaning.",
                source = "core",
                score = 0.25f,
            ),
        )

        val result = skill.execute(
            SkillCall("search_memory", mapOf("query" to "What's my favourite coffee?")),
        )

        val evidence = assertInstanceOf(SkillResult.Success::class.java, result).content
        assertTrue(evidence.contains("my favourite coffee is a flat white"))
        assertFalse(evidence.contains("Star Dry Cleaning"))
        assertFalse(evidence.contains("We discussed a dry cleaner"))
        assertFalse(evidence.contains("Here's what I found in memory"))
        coVerify(exactly = 1) {
            ragRepository.searchCoreAndEpisodic("What's my favourite coffee?", 5, includeSiblingContext = false)
        }
    }

    @Test
    fun `generic self recall remains a direct list of saved user facts`() = runTest {
        coEvery { userProfileRepository.getName() } returns "Nick"
        coEvery { ragRepository.getAllUserCoreMemories() } returns listOf(
            MemorySearchResult(
                id = "coffee",
                content = "Nick's favourite coffee is a flat white",
                source = "core",
                score = 1f,
            ),
        )

        val result = skill.execute(
            SkillCall("search_memory", mapOf("query" to "What do you remember about me?")),
        )

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result).content
        assertTrue(reply.contains("flat white"))
        assertTrue(reply.contains("• Nick's favourite coffee is a flat white"))
        assertFalse(reply.contains("Core Memory"))
        assertFalse(reply.contains("Nov"))
        coVerify(exactly = 0) { ragRepository.searchCoreAndEpisodic(any(), any(), any()) }
    }

    @Test
    fun `generic self recall with no profile and no memories says nothing is saved`() = runTest {
        coEvery { userProfileRepository.getName() } returns null
        coEvery { userProfileRepository.getStructuredOrParsed() } returns UserProfileYaml()
        coEvery { ragRepository.getAllUserCoreMemories() } returns emptyList()
        coEvery {
            ragRepository.searchCoreAndEpisodic(any(), any(), includeSiblingContext = false)
        } returns emptyList()

        val result = skill.execute(
            SkillCall("search_memory", mapOf("query" to "What do you remember about me?")),
        )

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result).content
        assertEquals(
            "Nothing is saved about you yet. You can add details in Settings, then User Profile.",
            reply,
        )
        assertFalse(reply.contains("No relevant memories found"))
        coVerify(exactly = 0) { ragRepository.searchMessages(any(), any(), any()) }
        coVerify(exactly = 1) {
            ragRepository.searchCoreAndEpisodic("What do you remember about me?", 5, includeSiblingContext = false)
        }
    }

    @Test
    fun `generic self recall lists the profile name and facts when only the profile is filled in`() = runTest {
        coEvery { userProfileRepository.getName() } returns "Test User"
        coEvery { userProfileRepository.getStructuredOrParsed() } returns UserProfileYaml(
            name = "Test User",
            facts = listOf("I like hiking."),
        )
        coEvery { ragRepository.getAllUserCoreMemories() } returns emptyList()
        coEvery {
            ragRepository.searchCoreAndEpisodic(any(), any(), includeSiblingContext = false)
        } returns emptyList()

        val result = skill.execute(
            SkillCall("search_memory", mapOf("query" to "What do you know about me?")),
        )

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result).content
        assertEquals(
            "Here's what I remember about you:\n\n• Name: Test User\n• I like hiking.",
            reply,
        )
    }

    @Test
    fun `generic self recall lists a name with no facts`() = runTest {
        coEvery { userProfileRepository.getName() } returns "Test User"
        coEvery { userProfileRepository.getStructuredOrParsed() } returns UserProfileYaml(name = "Test User")
        coEvery { ragRepository.getAllUserCoreMemories() } returns emptyList()
        coEvery {
            ragRepository.searchCoreAndEpisodic(any(), any(), includeSiblingContext = false)
        } returns emptyList()

        val result = skill.execute(
            SkillCall("search_memory", mapOf("query" to "What do you know about me?")),
        )

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result).content
        assertEquals("Here's what I remember about you:\n\n• Name: Test User", reply)
    }

    @Test
    fun `generic self recall puts profile facts before memories and drops duplicates`() = runTest {
        coEvery { userProfileRepository.getName() } returns "Test User"
        coEvery { userProfileRepository.getStructuredOrParsed() } returns UserProfileYaml(
            name = "Test User",
            facts = listOf("I like hiking.", "Lives in Wellington"),
        )
        coEvery { ragRepository.getAllUserCoreMemories() } returns listOf(
            MemorySearchResult(id = "hiking", content = "I like hiking", source = "core", score = 1f),
            MemorySearchResult(id = "coffee", content = "My favourite coffee is a flat white", source = "core", score = 1f),
        )

        val result = skill.execute(
            SkillCall("search_memory", mapOf("query" to "What do you know about me?")),
        )

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result).content
        assertEquals(
            "Here's what I remember about you:\n\n" +
                "• Name: Test User\n" +
                "• I like hiking.\n" +
                "• Lives in Wellington\n" +
                "• My favourite coffee is a flat white",
            reply,
        )
        coVerify(exactly = 0) { ragRepository.searchCoreAndEpisodic(any(), any(), any()) }
    }

    @Test
    fun `generic self recall lists context and rules as preferences in order and de-duplicates across sections`() = runTest {
        coEvery { userProfileRepository.getName() } returns "Test User"
        coEvery { userProfileRepository.getStructuredOrParsed() } returns UserProfileYaml(
            name = "Test User",
            facts = listOf("Lives in Testville"),
            context = listOf("Has a dog called Rex", "Lives in Testville"),
            rules = listOf("I like hiking.", "Prefers concise answers"),
        )
        coEvery { ragRepository.getAllUserCoreMemories() } returns listOf(
            MemorySearchResult(id = "hiking", content = "I like hiking", source = "core", score = 1f),
            MemorySearchResult(id = "coffee", content = "My favourite coffee is a flat white", source = "core", score = 1f),
        )

        val result = skill.execute(
            SkillCall("search_memory", mapOf("query" to "What do you know about me?")),
        )

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result).content
        assertEquals(
            "Here's what I remember about you:\n\n" +
                "• Name: Test User\n" +
                "• Lives in Testville\n" +
                "• Has a dog called Rex\n" +
                "• Preferences: I like hiking.\n" +
                "• Preferences: Prefers concise answers\n" +
                "• My favourite coffee is a flat white",
            reply,
        )
    }

    private suspend fun selfRecallReply(profile: UserProfileYaml, memories: List<MemorySearchResult> = emptyList()): String {
        coEvery { userProfileRepository.getName() } returns profile.name
        coEvery { userProfileRepository.getStructuredOrParsed() } returns profile
        coEvery { ragRepository.getAllUserCoreMemories() } returns memories
        coEvery {
            ragRepository.searchCoreAndEpisodic(any(), any(), includeSiblingContext = false)
        } returns emptyList()
        val result = skill.execute(SkillCall("search_memory", mapOf("query" to "What do you know about me?")))
        return assertInstanceOf(SkillResult.DirectReply::class.java, result).content
    }

    @Test
    fun `generic self recall built from the real parser lists the name, location and the dog`() = runTest {
        val parsed = UserProfileParser.parse("My name is Test User. I live in Testville. I have a dog called Rex.")

        val reply = selfRecallReply(parsed)

        assertTrue(reply.contains("• Name: Test User"), reply)
        assertTrue(reply.contains("• Location: Testville"), reply)
        assertTrue(reply.contains("Rex"), reply)
        assertFalse(reply.contains("Nothing is saved"))
    }

    @Test
    fun `generic self recall with only a location is not reported as nothing saved`() = runTest {
        val reply = selfRecallReply(UserProfileYaml(location = "Testville"))

        assertEquals("Here's what I remember about you:\n\n• Location: Testville", reply)
    }

    @Test
    fun `generic self recall lists role and location after the name, then environment, facts, context and rules`() = runTest {
        val reply = selfRecallReply(
            UserProfileYaml(
                name = "Test User",
                role = "Engineer",
                location = "Testville",
                environment = listOf("Android phone"),
                facts = listOf("Has a dog called Rex"),
                context = listOf("Works from home"),
                rules = listOf("Prefers short answers"),
            ),
            memories = listOf(MemorySearchResult(id = "m", content = "Likes coffee", source = "core", score = 1f)),
        )

        assertEquals(
            "Here's what I remember about you:\n\n" +
                "• Name: Test User\n" +
                "• Role: Engineer\n" +
                "• Location: Testville\n" +
                "• Android phone\n" +
                "• Has a dog called Rex\n" +
                "• Works from home\n" +
                "• Preferences: Prefers short answers\n" +
                "• Likes coffee",
            reply,
        )
    }

    @Test
    fun `generic self recall skips blank profile entries`() = runTest {
        val reply = selfRecallReply(UserProfileYaml(facts = listOf("", "   ", "Has a dog called Rex")))

        assertEquals("Here's what I remember about you:\n\n• Has a dog called Rex", reply)
    }

    @Test
    fun `generic self recall merges lines that differ only in spacing or trailing punctuation`() = runTest {
        val reply = selfRecallReply(
            UserProfileYaml(facts = listOf("I like  hiking!")),
            memories = listOf(MemorySearchResult(id = "h", content = "I like hiking;", source = "core", score = 1f)),
        )

        assertEquals("Here's what I remember about you:\n\n• I like  hiking!", reply)
    }

    @Test
    fun `generic self recall caps the list at ten lines and says how many more there are`() = runTest {
        val memories = (1..12).map { MemorySearchResult(id = "m$it", content = "Memory $it", source = "core", score = 1f) }

        val reply = selfRecallReply(UserProfileYaml(), memories)

        val bullets = reply.lines().filter { it.startsWith("• ") }
        assertEquals(10, bullets.size)
        assertEquals("• Memory 1", bullets.first())
        assertEquals("• Memory 10", bullets.last())
        assertTrue(reply.endsWith("…and 2 more."), reply)
        assertFalse(reply.contains("Memory 11"))
    }

    @Test
    fun `generic self recall with memories only keeps the memory list and skips the profile prompt`() = runTest {
        coEvery { userProfileRepository.getName() } returns null
        coEvery { userProfileRepository.getStructuredOrParsed() } returns UserProfileYaml()
        coEvery { ragRepository.getAllUserCoreMemories() } returns listOf(
            MemorySearchResult(id = "coffee", content = "My favourite coffee is a flat white", source = "core", score = 1f),
        )

        val result = skill.execute(
            SkillCall("search_memory", mapOf("query" to "What do you know about me?")),
        )

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result).content
        assertEquals("Here's what I remember about you:\n\n• My favourite coffee is a flat white", reply)
    }

    @Test
    fun `generic self recall falls back to episodic memories when core is empty`() = runTest {
        coEvery { userProfileRepository.getName() } returns "Nick"
        coEvery { ragRepository.getAllUserCoreMemories() } returns emptyList()
        coEvery {
            ragRepository.searchCoreAndEpisodic(any(), any(), includeSiblingContext = false)
        } returns listOf(
            MemorySearchResult(
                id = "episode",
                content = "Nick said his sister lives in Wellington",
                source = "episodic",
                score = 0.8f,
            ),
        )

        val result = skill.execute(
            SkillCall("search_memory", mapOf("query" to "What do you remember about me?")),
        )

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result).content
        assertTrue(reply.contains("• Nick said his sister lives in Wellington"))
        assertFalse(reply.contains("Episodic Memory"))
    }

    @Test
    fun `empty topical recall remains a direct reply`() = runTest {
        coEvery { userProfileRepository.getName() } returns null
        coEvery { ragRepository.searchMessages(any(), any(), any()) } returns emptyList()
        coEvery {
            ragRepository.searchCoreAndEpisodic(any(), any(), includeSiblingContext = false)
        } returns emptyList()

        val result = skill.execute(
            SkillCall("search_memory", mapOf("query" to "What's my favourite tea?")),
        )

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result).content
        assertTrue(reply.contains("No relevant memories found"))
    }

    @Test
    fun `preference recall excludes assistant answers and query-only message history`() = runTest {
        coEvery { userProfileRepository.getName() } returns null
        coEvery { ragRepository.searchMessages(any(), any(), any()) } returns listOf(
            MessageSearchResult(
                role = "user",
                content = "What's my favourite tea?",
                conversationId = "old-question",
                timestamp = 1L,
                score = 1f,
            ),
            MessageSearchResult(
                role = "assistant",
                content = "I don't know your favourite tea; only coffee.",
                conversationId = "old-answer",
                timestamp = 2L,
                score = 1f,
            ),
        )
        coEvery {
            ragRepository.searchCoreAndEpisodic(any(), any(), includeSiblingContext = false)
        } returns listOf(
            MemorySearchResult(
                id = "coffee",
                content = "my favourite coffee is a flat white",
                source = "core",
                score = 0.445f,
            ),
        )

        val result = skill.execute(
            SkillCall("search_memory", mapOf("query" to "What's my favourite tea?")),
        )

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result).content
        assertTrue(reply.contains("No relevant memories found"))
    }

    private val longProfile = "I live in Hamilton and work as a nurse. " + "I have been to many towns. ".repeat(50) +
        "My gate code is 4821. My alarm code is 9930. My wifi password is Kowhai77. I like jazz. I enjoy writing code.\nWiFi: Rimu88\nPIN:\n- 6614"

    private suspend fun recall(query: String, question: String? = null, memories: List<MemorySearchResult> = emptyList()): SkillResult {
        coEvery { userProfileRepository.getName() } returns null
        coEvery { userProfileRepository.get() } returns longProfile
        coEvery { userProfileRepository.getStructuredOrParsed() } returns UserProfileYaml(role = "nurse", location = "Hamilton")
        coEvery { ragRepository.searchMessages(any(), any(), any()) } returns emptyList()
        coEvery { ragRepository.searchCoreAndEpisodic(any(), any(), includeSiblingContext = false) } returns memories
        return skill.execute(SkillCall("search_memory", buildMap { put("query", query); question?.let { put("question", it) } }))
    }

    private fun profileIn(result: SkillResult): List<String> =
        assertInstanceOf(SkillResult.Success::class.java, result).content.substringAfter("answer the question]\n").lines().map { it.trim() }

    @Test
    fun `a question about likes gets only the likes from a long profile`() = runTest {
        assertEquals(listOf("I like jazz.", "I enjoy writing code."), profileIn(recall("What music do I like?")))
        assertEquals(listOf("I like jazz.", "I enjoy writing code."), profileIn(recall("music taste")))
        assertEquals(listOf("I like jazz.", "I enjoy writing code."), profileIn(recall("music", question = "What music am I into?")))
    }

    @Test
    fun `a question about something else gets the sentences that share a word with it`() = runTest {
        assertEquals(listOf("The user's role: nurse", "I live in Hamilton and work as a nurse."), profileIn(recall("Where do I work?")))
        assertInstanceOf(SkillResult.DirectReply::class.java, recall("What's my sister called?"))
    }

    @Test
    fun `a sentence with a code or password is never given`() = runTest {
        for (question in listOf("What's my gate code?", "What's the wifi password?", "What's my PIN?", "What's my WiFi?", "What do I like about my alarm?")) {
            val reply = recall(question, question)
            val text = (reply as? SkillResult.Success)?.content ?: (reply as SkillResult.DirectReply).content
            assertFalse(Regex("4821|9930|Kowhai|Rimu|6614").containsMatchIn(text), "$question: $text")
        }
    }

    @Test
    fun `a secret that is named one sentence earlier, or a card number, is not given`() {
        val text = "My PIN has changed. It's 4821 at work. My bank card at work is 4539 1488 0343 6467. I work nights."
        assertEquals(listOf("I work nights."), ProfileRecall.sentences(text, UserProfileYaml(), null, "Where do I work?"))
    }

    @Test
    fun `a code for a thing nobody listed is not given, and a sentence without one stays`() {
        fun ask(sentence: String, question: String) = ProfileRecall.sentences(sentence, UserProfileYaml(), null, question)
        for (thing in listOf("caravan", "boat", "ute", "trailer", "van", "school", "letterbox", "chicken coop", "piano", "sauna")) {
            for (secret in listOf("The $thing code is 4821.", "4821 is the combo of the $thing.", "The $thing PIN is four eight two one.", "The $thing password is Kowhai.", "Password for the $thing: Kowhai.")) {
                assertEquals(emptyList<String>(), ask(secret, "What's the $thing code, PIN, password or combo?"), secret)
            }
        }
        for (secret in listOf("Gate 4821.", "Garage: 5570.", "The safe is 48 21.", "WiFi: Kowhai77")) {
            assertEquals(emptyList<String>(), ask(secret, "What about the gate, garage, safe and wifi?"), secret)
        }
        for (plain in listOf("My car is a 2 door Mazda from 2009.", "I enjoy writing code about my car.")) {
            assertEquals(listOf(plain), ask(plain, "Which car do I have?"))
        }
    }

    @Test
    fun `the profile stands after the saved memories and is not in what the chat stores`() = runTest {
        val memory = MemorySearchResult(id = "tea", content = "my favourite tea is oolong", source = "core", score = 0.2f)
        val evidence = assertInstanceOf(SkillResult.Success::class.java, recall("What's my favourite tea?", memories = listOf(memory))).content
        assertTrue(evidence.indexOf("oolong") in 0 until evidence.indexOf("I like jazz."))

        val stored = toVisibleMemorySearchResult(evidence)
        assertTrue(stored.contains("oolong") && stored.contains("User Profile"))
        assertFalse(stored.contains("jazz"))
        val shown = memorySearchReply(evidence)
        assertTrue(shown.contains("oolong") && shown.contains("Settings, under User Profile"))
        assertFalse(shown.contains("jazz"))
    }
}
