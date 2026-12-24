package com.kernel.ai.core.skills.natives

import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.skills.QuickIntentRouter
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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** #2516 — a dictated list that reaches save_memory on the LLM path is never saved as a memory. */
class SaveMemoryListGuardTest {

    private val router = QuickIntentRouter()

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

    private fun isDictated(content: String, name: String? = "Nick") =
        dictatedListIntent(router, content, name)?.action == "add_to_list"

    private class Fixture(name: String = "Nick") {
        val memory = mockk<MemoryRepository>(relaxed = true)
        val embeddings = mockk<EmbeddingEngine>(relaxed = true)
        val profile = mockk<UserProfileRepository>()
        val handler = mockk<NativeIntentHandler>()
        val check = mockk<SavedMemoryCheck>()
        val skill: SaveMemorySkill

        init {
            coEvery { profile.getName() } returns name
            coEvery { check.verdict(any(), any(), any()) } returns SavedMemoryVerdict.SUPPORTED
            coEvery { check.chat(any()) } returns emptyList()
            coEvery { embeddings.embedDocument(any()) } returns floatArrayOf(0.1f)
            coEvery { handler.handle(any(), any(), any()) } returns SkillResult.Success("✓ Added to your packing list.")
            skill = SaveMemorySkill(memory, embeddings, profile, handler, check)
        }

        suspend fun llm(content: String) =
            skill.execute(SkillCall("save_memory", mapOf("content" to content), route = IntentRoute.LLM_TOOL))

        suspend fun router(content: String) =
            skill.execute(SkillCall("save_memory", mapOf("content" to content), route = IntentRoute.QUICK_REGEX))
    }

    @Test
    fun `dictated list shapes are detected as add_to_list`() {
        assertTrue(isDictated("here is my list: apples, bread, cheese"))
        assertTrue(isDictated("my list is milk, eggs"))
        assertTrue(isDictated("here is my list: apples, bread, cheese, dates, eggs."))
        assertTrue(isDictated("\"here is my list: apples, bread, cheese\""))
        assertTrue(isDictated("here is my   list:   apples,    bread,\n cheese"))
    }

    @Test
    fun `third person list content is detected using the user's name`() {
        assertTrue(isDictated("Nick's list: apples, bread, cheese"))
        assertTrue(isDictated("Nick's shopping list is milk, eggs"))
    }

    @Test
    fun `curly apostrophe and the user's list are detected`() {
        assertTrue(isDictated("Nick’s shopping list is milk, eggs", "Nick"))
        assertTrue(isDictated("Nick’s list: apples, bread, cheese", "Nick"))
        assertTrue(isDictated("The user's shopping list is milk, eggs", null))
        assertTrue(isDictated("the user’s list: apples, bread", null))
        assertTrue(isDictated("User's list: apples, bread, cheese", null))
    }

    @Test
    fun `location memories about a list are not dictated lists`() {
        assertFalse(isDictated("my list is on the fridge, behind the magnets"))
        assertFalse(isDictated("my list is in the drawer, with the pens"))
        assertFalse(isDictated("my list is next to the calendar, by the door"))
        assertFalse(isDictated("Nick's list is on the fridge, behind the magnets", "Nick"))
    }

    @Test
    fun `real memories that contain commas are not dictated lists`() {
        assertFalse(isDictated("remember that my sister's kids are Ana, Ben and Cy", null))
        assertFalse(isDictated("Nick's sister's kids are Ana, Ben and Cy", "Nick"))
        assertFalse(isDictated("my wifi is in the hall, behind the TV", null))
        assertFalse(isDictated("Nick's wifi is in the hall, behind the TV", "Nick"))
    }

    @Test
    fun `blank, odd and very long input never throws`() {
        assertNull(dictatedListIntent(router, "", null))
        assertNull(dictatedListIntent(router, "   ", "Nick"))
        assertNull(dictatedListIntent(router, "\"\"", "\"\""))
        assertNull(dictatedListIntent(router, "list: ", ""))
        assertNull(dictatedListIntent(router, "my " + " ".repeat(20_000) + "list", null))
        assertNull(dictatedListIntent(router, "\u0000\uD800 list ::: ,,,, ))))", null))
    }

    @Test
    fun `llm save_memory with an unnamed dictated list asks which list, with the items, and does not save`() = runTest {
        val f = Fixture()

        val result = f.llm("here is my list: apples, bread, cheese")

        assertInstanceOf(SkillResult.DirectReply::class.java, result)
        assertEquals("Which list should I add these to? Items: apples, bread, cheese.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 0) { f.memory.addCoreMemory(content = any(), source = any(), embeddingVector = any(), origin = any(), sourceMessageIds = any(), statesFact = any()) }
        coVerify(exactly = 0) { f.embeddings.embedDocument(any()) }
        coVerify(exactly = 0) { f.handler.handle(any(), any(), any()) }
    }

    @Test
    fun `llm save_memory with one unnamed item asks about this item`() = runTest {
        val f = Fixture()

        val result = f.llm("here is my list: eggs")

        assertEquals("Which list should I add this to? Item: eggs.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 0) { f.memory.addCoreMemory(content = any(), source = any(), embeddingVector = any(), origin = any(), sourceMessageIds = any(), statesFact = any()) }
    }

    @Test
    fun `llm save_memory with a named list adds through the add_to_list handler and does not save`() = runTest {
        val f = Fixture()

        val result = f.llm("here is my packing list: socks, hats")

        assertInstanceOf(SkillResult.Success::class.java, result)
        coVerify(exactly = 1) {
            f.handler.handle(
                "add_to_list",
                match { it["list_name"]?.contains("packing") == true && it["items"]?.contains("socks") == true },
                IntentRoute.LLM_TOOL,
            )
        }
        coVerify(exactly = 0) { f.memory.addCoreMemory(content = any(), source = any(), embeddingVector = any(), origin = any(), sourceMessageIds = any(), statesFact = any()) }
        coVerify(exactly = 0) { f.embeddings.embedDocument(any()) }
    }

    @Test
    fun `llm save_memory with a location memory saves`() = runTest {
        val f = Fixture()

        val result = f.llm("my list is on the fridge, behind the magnets")

        assertInstanceOf(SkillResult.Success::class.java, result)
        coVerify(exactly = 1) { f.memory.addCoreMemory(content = any(), source = any(), embeddingVector = any(), origin = any(), sourceMessageIds = any(), statesFact = any()) }
        coVerify(exactly = 0) { f.handler.handle(any(), any(), any()) }
    }

    @Test
    fun `llm save_memory with a comma memory still saves`() = runTest {
        val f = Fixture()

        val result = f.llm("my wifi is in the hall, behind the TV")

        assertInstanceOf(SkillResult.Success::class.java, result)
        coVerify(exactly = 1) { f.memory.addCoreMemory(content = any(), source = any(), embeddingVector = any(), origin = any(), sourceMessageIds = any(), statesFact = any()) }
    }

    @Test
    fun `router save_memory with a list-shaped memory still saves`() = runTest {
        val f = Fixture()

        val result = f.router("remember my shopping list is on the fridge, next to the calendar")

        assertInstanceOf(SkillResult.Success::class.java, result)
        coVerify(exactly = 1) { f.memory.addCoreMemory(content = any(), source = any(), embeddingVector = any(), origin = any(), sourceMessageIds = any(), statesFact = any()) }
        coVerify(exactly = 0) { f.handler.handle(any(), any(), any()) }
    }

    @Test
    fun `a saved memory records whose words it is and the message it came from`() = runTest {
        val f = Fixture()
        fun call(route: IntentRoute) =
            SkillCall("save_memory", mapOf("content" to "my wifi is in the hall"), route = route, sourceMessageIds = listOf("msg-1"))

        f.skill.execute(call(IntentRoute.LLM_TOOL))
        f.skill.execute(call(IntentRoute.QUICK_REGEX))

        listOf("model_extracted", "user_stated").forEach { origin ->
            coVerify(exactly = 1) {
                f.memory.addCoreMemory(
                    content = any(), source = any(), embeddingVector = any(), origin = origin, sourceMessageIds = listOf("msg-1"),
                    statesFact = if (origin == "user_stated") isNull() else any(),
                )
            }
        }
    }
}
