package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.rag.RagRepository
import com.kernel.ai.core.memory.repository.MemorySearchResult
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class VerbatimStoredValueTest {

    private fun core(content: String, id: String = "m1") =
        MemorySearchResult(id = id, content = content, source = "core", score = 0.1f)

    @Test
    fun `integer value is returned exactly`() {
        val stored = "The test code for locker 7 is 1475."
        assertEquals(stored, verbatimStoredValueReply("What is the test code for locker 7?", listOf(core(stored))))
    }

    @Test
    fun `decimal value is returned exactly`() {
        val stored = "The temperature setting is 16.6 degrees."
        assertEquals(stored, verbatimStoredValueReply("What is my temperature setting?", listOf(core(stored))))
    }

    @Test
    fun `long number is returned exactly`() {
        val stored = "My card reference is 4000123456789012."
        assertEquals(stored, verbatimStoredValueReply("What's my card reference?", listOf(core(stored))))
    }

    @Test
    fun `leading zeros are kept`() {
        val stored = "The gate code is 0007."
        assertEquals(stored, verbatimStoredValueReply("what is the gate code", listOf(core(stored))))
    }

    @Test
    fun `no match leaves the model path`() {
        assertNull(verbatimStoredValueReply("What is the test code for locker 7?", emptyList()))
    }

    @Test
    fun `several matches are not guessed between`() {
        val matches = listOf(
            core("The test code for locker 7 is 1475.", id = "a"),
            core("The test code for locker 8 is 2007.", id = "b"),
        )
        assertNull(verbatimStoredValueReply("What is the test code for locker?", matches))
    }

    @Test
    fun `episodic match is not used`() {
        val episodic = MemorySearchResult(
            id = "e1",
            content = "We talked about locker 7 and the code 1475.",
            source = "episodic",
            score = 0.1f,
        )
        assertNull(verbatimStoredValueReply("What is the test code for locker 7?", listOf(episodic)))
    }

    @Test
    fun `non-numeric memory is unaffected`() {
        val stored = "My favourite colour is blue."
        assertNull(verbatimStoredValueReply("What is my favourite colour?", listOf(core(stored))))
    }

    @Test
    fun `non-lookup query is unaffected`() {
        val stored = "The test code for locker 7 is 1475."
        assertNull(verbatimStoredValueReply("locker 7 code", listOf(core(stored))))
    }

    @Test
    fun `single match sharing no content word is unaffected`() {
        val stored = "My passport expiry is 2031."
        assertNull(verbatimStoredValueReply("What is the test code for locker 7?", listOf(core(stored))))
    }

    @Test
    fun `skill returns the stored text as a direct reply`() = runTest {
        val stored = "The test code for locker 7 is 1475."
        val ragRepository = mockk<RagRepository>()
        val userProfileRepository = mockk<UserProfileRepository>()
        coEvery { userProfileRepository.getName() } returns null
        coEvery { ragRepository.searchMessages(any(), any(), any()) } returns emptyList()
        coEvery {
            ragRepository.searchCoreAndEpisodic(any(), any(), includeSiblingContext = false)
        } returns listOf(core(stored))
        val skill = SearchMemorySkill(ragRepository, userProfileRepository)

        val result = skill.execute(SkillCall("search_memory", mapOf("query" to "What is the test code for locker 7?")))

        assertEquals(SkillResult.DirectReply(stored), result)
    }

    @Test
    fun `two lockers saved never answers the wrong one`() {
        val matches = listOf(
            core("The code for locker 7 is 1475.", id = "a"),
            core("The code for locker 17 is 4817.", id = "b"),
        )
        assertNull(verbatimStoredValueReply("what's the code for locker 7", matches))
    }

    @Test
    fun `only a different locker saved is not used for the named one`() {
        val stored = "The code for locker 8 is 2007."
        assertNull(verbatimStoredValueReply("what's the code for locker 7", listOf(core(stored))))
    }

    @Test
    fun `the named locker is returned when it is the only match`() {
        val stored = "The code for locker 7 is 1475."
        assertEquals(stored, verbatimStoredValueReply("what's the code for locker 7", listOf(core(stored))))
    }

    @Test
    fun `when is a lookup word for a stored time`() {
        val stored = "My flight is at 7:45 on Tuesday."
        assertEquals(stored, verbatimStoredValueReply("when is my flight", listOf(core(stored))))
    }
}
