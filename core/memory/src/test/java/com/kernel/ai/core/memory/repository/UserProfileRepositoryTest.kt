package com.kernel.ai.core.memory.repository

import com.kernel.ai.core.memory.dao.UserProfileDao
import com.kernel.ai.core.memory.entity.UserProfileEntity
import com.kernel.ai.core.memory.profile.ProfileRemovals
import com.kernel.ai.core.memory.profile.ProfileText
import com.kernel.ai.core.memory.profile.UserProfileExtractionUseCase
import com.kernel.ai.core.memory.profile.UserProfileYaml
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Tests that [UserProfileRepository.save] correctly preserves facts
 * from the LLM extraction path.
 */
class UserProfileRepositoryTest {

    private val dao: UserProfileDao = mockk()
    private val extractionUseCase: UserProfileExtractionUseCase = mockk()
    private lateinit var repository: UserProfileRepository

    private var lastUpserted: UserProfileEntity? = null

    @BeforeEach
    fun setUp() {
        every { extractionUseCase.isSkippedForPrecision } returns false
        val entityFlow = MutableStateFlow<UserProfileEntity?>(null)

        every { dao.observe() } returns entityFlow
        coEvery { dao.upsert(any()) } answers {
            lastUpserted = firstArg()
            entityFlow.value = lastUpserted
        }
        coEvery { dao.get() } answers { lastUpserted }
        coEvery { dao.clear() } answers {
            lastUpserted = null
            entityFlow.value = null
        }

        repository = UserProfileRepository(dao, extractionUseCase)
    }

    @Test
    fun `save uses extraction and falls back to parser when extraction returns null`() = runTest {
        coEvery { extractionUseCase.extract(any()) } returns null

        repository.save("my name is Nick")

        coVerify { extractionUseCase.extract("my name is Nick") }
        assertNotNull(lastUpserted, "should have upserted an entity via parser fallback")
        assertEquals("my name is Nick", lastUpserted?.profileText)
    }

    @Test
    fun `save preserves facts from extraction in structured JSON`() = runTest {
        val extracted = UserProfileYaml(
            name = "Nick",
            role = "android software developer",
            facts = listOf("for this application", "building an Android app called Jandal AI"),
        )
        coEvery { extractionUseCase.extract(any()) } returns extracted

        repository.save("my name is Nick, I'm an android software developer for this application")

        coVerify { extractionUseCase.extract(any()) }
        val json = lastUpserted?.structuredJson
        assertNotNull(json, "structuredJson should not be null")
        assertTrue(json!!.contains("name\":\"Nick\""), "JSON should contain name")
        assertTrue(json.contains("android software developer"), "JSON should contain role")
        assertTrue(json.contains("facts"), "JSON should contain facts field")
        assertTrue(json.contains("for this application"),
            "JSON should contain 'for this application', got: $json")
        assertTrue(json.contains("Jandal AI"),
            "JSON should contain 'Jandal AI', got: $json")
    }

    @Test
    fun `save with empty profile stores null structured JSON`() = runTest {
        val extracted = UserProfileYaml()
        coEvery { extractionUseCase.extract(any()) } returns extracted

        repository.save("my name is Nick")

        assertEquals(null, lastUpserted?.structuredJson,
            "empty profile should produce null structuredJson")
    }

    @Test
    fun `observeStructured returns parsed profile with facts`() = runTest {
        val extracted = UserProfileYaml(
            name = "Nick",
            role = "android software developer",
            facts = listOf("for this application"),
        )
        coEvery { extractionUseCase.extract(any()) } returns extracted

        repository.save("my name is Nick, I'm an android software developer for this application")

        val json = lastUpserted?.structuredJson
        assertNotNull(json)
        assertTrue(json!!.contains("name\":\"Nick\""))
        assertTrue(json.contains("for this application"),
            "observed structured JSON should contain fact 'for this application', got: $json")
    }

    @Test
    fun `save trims to maxLength`() = runTest {
        coEvery { extractionUseCase.extract(any()) } returns null

        val longText = "x".repeat(3000)
        repository.save(longText)

        assertEquals(2000, lastUpserted?.profileText?.length)
    }

    @Test
    fun `a stored name null is no name and the rest of the structure stays`() = runTest {
        coEvery { dao.get() } returns
            UserProfileEntity(profileText = "I like jazz.", updatedAt = 1L, structuredJson = """{"name":"null","context":["I like jazz"]}""")
        assertNull(repository.getName())
        assertEquals(UserProfileYaml(context = listOf("I like jazz")), repository.getStructured())
    }

    @Test
    fun `a stored structure with no value left is read from the text again`() = runTest {
        coEvery { dao.get() } returns
            UserProfileEntity(profileText = "My name is Tama.", updatedAt = 1L, structuredJson = """{"name":"null"}""")
        assertNull(repository.getStructured())
        assertEquals("Tama", repository.getStructuredOrParsed().name)
    }

    @Test
    fun `a typed word for no name is no name`() = runTest {
        for (text in listOf("Name: Unknown", "Name: None", "My name is Null.")) {
            coEvery { dao.get() } returns UserProfileEntity(profileText = text, updatedAt = 1L)
            assertNull(repository.getName(), text)
        }
    }

    @Test
    fun `a save that was running during a forget does not put the fact back`() = runTest {
        coEvery { extractionUseCase.extract(any()) } coAnswers {
            ProfileRemovals.add(ProfileText.sentences("I like tea. I like jazz.").take(1))
            UserProfileYaml(rules = listOf("I like tea", "I like jazz"))
        }

        repository.save("I like tea. I like jazz.")

        assertEquals("I like jazz.", lastUpserted?.profileText)
        assertEquals(listOf("I like jazz"), repository.getStructured()?.rules)

        // A later save is the user's own new text.
        coEvery { extractionUseCase.extract(any()) } returns null
        repository.save("I like tea.")
        assertEquals("I like tea.", lastUpserted?.profileText)
    }

    /** #3299: what [UserProfileExtractionUseCase] does while the model runs at default precision. */
    private fun modelIsAtDefaultPrecision(isTrue: Boolean, copy: UserProfileYaml? = null) {
        every { extractionUseCase.isSkippedForPrecision } returns isTrue
        coEvery { extractionUseCase.extract(any()) } returns copy
    }

    @Test
    fun `at default precision the text is kept word for word, with no structure, and the name is still found`() = runTest {
        modelIsAtDefaultPrecision(true)
        val names = mapOf(
            "I'm 42, my kids are 7 and 9" to null,
            "My name is Sam and my kids are 7 and 9." to "Sam",
            "I'm Sam, a nurse in Hamilton, and I'm allergic to nuts." to "Sam",
        )
        for ((text, name) in names) {
            repository.saveRaw(text)
            assertNull(repository.getStructured(), text)
            repository.save(text)
            assertEquals(text, repository.get())
            assertNull(repository.getStructured(), text)
            assertEquals(name, repository.getName(), text)
        }
    }

    @Test
    fun `a long profile at default precision keeps its first characters up to the limit`() = runTest {
        modelIsAtDefaultPrecision(true)
        val text = "My name is Sam and my kids are 7 and 9. " + "I like jazz and long walks. ".repeat(100)

        repository.save(text)

        assertEquals(text.take(repository.maxLength), repository.get())
        assertNull(repository.getStructured())
        assertEquals("Sam", repository.getName())
    }

    @Test
    fun `saving again at default precision drops the old structure, and a later exact save makes a new one`() = runTest {
        val old = UserProfileYaml(name = "Sam", facts = listOf("kids are 7 and 9"))
        modelIsAtDefaultPrecision(false, old)
        repository.save("My name is Sam and my kids are 7 and 9.")
        assertEquals(old, repository.getStructured())

        // The raw save alone: the caller can be cancelled before the full save ends.
        val newText = "My name is Sam and my kids are 8 and 10."
        modelIsAtDefaultPrecision(true)
        repository.saveRaw(newText)
        assertNull(repository.getStructured())
        repository.save(newText)
        assertNull(repository.getStructured())
        assertEquals(newText, repository.get())

        val new = UserProfileYaml(name = "Sam", facts = listOf("kids are 8 and 10"))
        modelIsAtDefaultPrecision(false, new)
        repository.save(newText)
        assertEquals(new, repository.getStructured())
    }

    @Test
    fun `a forget during a save at default precision leaves the rest of the text and no structure`() = runTest {
        modelIsAtDefaultPrecision(true)
        coEvery { extractionUseCase.extract(any()) } coAnswers {
            ProfileRemovals.add(ProfileText.sentences("I like tea. I like jazz.").take(1))
            null
        }
        repository.save("I like tea. I like jazz.")
        assertEquals("I like jazz.", repository.get())
        assertNull(repository.getStructured())
    }
}
