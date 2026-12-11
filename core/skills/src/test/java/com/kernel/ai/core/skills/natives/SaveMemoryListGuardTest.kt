package com.kernel.ai.core.skills.natives

import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2516 — a list that reaches save_memory is asked about, not saved; real memories with commas still save. */
class SaveMemoryListGuardTest {

    private val question = "Which list should I add these to?"

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    @Test
    fun `dictated list content is intercepted`() {
        assertEquals(question, dictatedListPromptForSaveMemory("here is my list: apples, bread, cheese", "Nick"))
        assertEquals(question, dictatedListPromptForSaveMemory("my list is milk, eggs", "Nick"))
        assertEquals(question, dictatedListPromptForSaveMemory("here is my list: apples, bread, cheese, dates, eggs.", null))
        assertEquals(question, dictatedListPromptForSaveMemory("\"here is my list: apples, bread, cheese\"", null))
        assertEquals(question, dictatedListPromptForSaveMemory("here is my   list:   apples,    bread,\n cheese", null))
    }

    @Test
    fun `third person list content is intercepted using the user's name`() {
        assertEquals(question, dictatedListPromptForSaveMemory("Nick's list: apples, bread, cheese", "Nick"))
        assertEquals(question, dictatedListPromptForSaveMemory("Nick's shopping list is milk, eggs", "Nick"))
    }

    @Test
    fun `real memories that contain commas are kept`() {
        assertNull(dictatedListPromptForSaveMemory("remember that my sister's kids are Ana, Ben and Cy", null))
        assertNull(dictatedListPromptForSaveMemory("Nick's sister's kids are Ana, Ben and Cy", "Nick"))
        assertNull(dictatedListPromptForSaveMemory("my wifi is in the hall, behind the TV", null))
        assertNull(dictatedListPromptForSaveMemory("Nick's wifi is in the hall, behind the TV", "Nick"))
    }

    @Test
    fun `blank, odd and very long input never throws`() {
        assertNull(dictatedListPromptForSaveMemory("", null))
        assertNull(dictatedListPromptForSaveMemory("   ", "Nick"))
        assertNull(dictatedListPromptForSaveMemory("\"\"", "\"\""))
        assertNull(dictatedListPromptForSaveMemory("list: ", ""))
        assertNull(dictatedListPromptForSaveMemory("my " + " ".repeat(20_000) + "list", null))
        assertNull(dictatedListPromptForSaveMemory("\u0000\uD800 list ::: ,,,, ))))", null))
    }

    @Test
    fun `save_memory with a dictated list does not save and asks which list`() = runTest {
        val memory = mockk<MemoryRepository>(relaxed = true)
        val embeddings = mockk<EmbeddingEngine>(relaxed = true)
        val profile = mockk<UserProfileRepository>()
        coEvery { profile.getName() } returns "Nick"
        val skill = SaveMemorySkill(memory, embeddings, profile)

        val result = skill.execute(SkillCall("save_memory", mapOf("content" to "here is my list: apples, bread, cheese")))

        assertInstanceOf(SkillResult.DirectReply::class.java, result)
        assertEquals(question, (result as SkillResult.DirectReply).content)
        coVerify(exactly = 0) { memory.addCoreMemory(content = any(), source = any(), embeddingVector = any()) }
    }

    @Test
    fun `save_memory with a comma memory still saves`() = runTest {
        val memory = mockk<MemoryRepository>(relaxed = true)
        val embeddings = mockk<EmbeddingEngine>(relaxed = true)
        val profile = mockk<UserProfileRepository>()
        coEvery { profile.getName() } returns "Nick"
        val skill = SaveMemorySkill(memory, embeddings, profile)

        coEvery { embeddings.embedDocument(any()) } returns floatArrayOf(0.1f)

        val result = skill.execute(SkillCall("save_memory", mapOf("content" to "my wifi is in the hall, behind the TV")))

        assertInstanceOf(SkillResult.Success::class.java, result)
        coVerify(exactly = 1) { memory.addCoreMemory(content = any(), source = any(), embeddingVector = any()) }
    }
}
