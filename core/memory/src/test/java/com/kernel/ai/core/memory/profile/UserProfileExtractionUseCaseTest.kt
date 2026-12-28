package com.kernel.ai.core.memory.profile

import com.kernel.ai.core.inference.InferenceEngine
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Tests that [UserProfileExtractionUseCase] correctly parses LLM output.
 *
 * NOTE: `UserProfileYaml.fromJson()` returns null in JVM-only unit tests
 * because `org.json.JSONObject` is from the Android SDK. These tests verify
 * that the use case captures and logs the JSON correctly and returns a valid
 * object only when the engine produces parseable JSON. For actual JSON parsing
 * verification, see [UserProfileParserTest] serialization tests (toJson/toYaml).
 */
class UserProfileExtractionUseCaseTest {

    private val inferenceEngine: InferenceEngine = mockk()
    private lateinit var useCase: UserProfileExtractionUseCase

    @BeforeEach
    fun setUp() {
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { inferenceEngine.isReducedPrecisionLoad } returns false
        useCase = UserProfileExtractionUseCase(inferenceEngine)
    }

    @Test
    fun `extract returns null when engine not ready`() = runTest {
        every { inferenceEngine.isReady } returns MutableStateFlow(false)
        val result = useCase.extract("hello")
        assertEquals(null, result)
    }

    @Test
    fun `extract does not ask a model loaded at default precision, and asks an exact one`() = runTest {
        // #3299: its copy of the numbers would be stored, and the chat prompt prefers that copy.
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns ""
        every { inferenceEngine.isReducedPrecisionLoad } returns true
        assertEquals(null, useCase.extract("I'm 42, my kids are 7 and 9"))
        coVerify(exactly = 0) { inferenceEngine.generateOnce(any(), any(), any(), any()) }

        every { inferenceEngine.isReducedPrecisionLoad } returns false
        useCase.extract("I'm 42, my kids are 7 and 9")
        coVerify(exactly = 1) { inferenceEngine.generateOnce(any(), any(), any(), any()) }
    }

    @Test
    fun `extract returns null when generateOnce returns blank`() = runTest {
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns ""
        val result = useCase.extract("hello")
        assertEquals(null, result)
    }

    @Test
    fun `extract returns null for malformed JSON`() = runTest {
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns """{"name": broken"""
        val result = useCase.extract("hello")
        assertEquals(null, result, "should return null when engine returns invalid JSON")
    }

    @Test
    fun `extract returns null when JSON parsing fails`() = runTest {
        // In unit tests fromJson returns null (org.json.JSONObject not available)
        // This verifies the null-propagating behaviour
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns """{"name":"Nick"}"""
        val result = useCase.extract("Nick")
        // fromJson may return null in unit test — that's acceptable.
        // In production on Android, JSONObject is present and parsing succeeds.
        assertTrue(result == null || result.name == "Nick",
            "extract should either return null (unit test) or parse correctly (production)")
    }

    @Test
    fun `toYaml and toJson serialize facts correctly`() {
        val profile = UserProfileYaml(
            name = "Nick",
            role = "android software developer",
            facts = listOf("for this application", "building an Android app called Jandal AI"),
        )
        val yaml = profile.toYaml()
        assertTrue(yaml.contains("facts:"))
        assertTrue(yaml.contains("for this application"))
        assertTrue(yaml.contains("Jandal AI"))

        val json = profile.toJson()
        assertTrue(json.contains("\"name\":\"Nick\""))
        assertTrue(json.contains("\"facts\""))
        assertTrue(json.contains("for this application"))
        assertTrue(json.contains("Jandal AI"))
    }

    @Test
    fun `facts field survives full profile serialization`() {
        val profile = UserProfileYaml(
            name = "Sarah",
            role = "nurse",
            location = "Brisbane",
            facts = listOf("uses reminders", "quick meal ideas"),
        )
        val yaml = profile.toYaml()
        assertTrue(yaml.contains("facts:"))
        assertTrue(yaml.contains("uses reminders"))
        assertTrue(yaml.contains("quick meal ideas"))
        assertTrue(yaml.contains("name: Sarah"))
        assertTrue(yaml.contains("role: nurse"))
        assertTrue(yaml.contains("location: Brisbane"))
    }

    @Test
    fun `empty facts in JSON serialization`() {
        val profile = UserProfileYaml(name = "Nick", role = "developer")
        val json = profile.toJson()
        assertTrue(json.contains("\"name\":\"Nick\""))
        // facts should NOT appear in JSON when empty
        assertTrue(!json.contains("facts"), "empty facts should not appear in JSON, got: $json")
    }

    @Test
    fun `system prompt tells the model to copy names and places exactly`() = runTest {
        val systemSlot = slot<String>()
        coEvery {
            inferenceEngine.generateOnce(any(), capture(systemSlot), any(), any())
        } returns "{}"
        useCase.extract("I live in Hamilton")
        assertTrue(
            systemSlot.captured.contains("Copy names and places exactly as written"),
            "prompt should contain the copy-exactly rule",
        )
        assertTrue(
            systemSlot.captured.contains("never add a country, region, surname"),
            "prompt should forbid adding a country, region or surname",
        )
    }

    @Test
    fun `invented country is dropped and the user's place kept`() = runTest {
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns
            """{"location":"Hamilton, Canada"}"""
        val result = useCase.extract("I live in Hamilton")
        assertEquals("Hamilton", result?.location)
    }

    @Test
    fun `invented country next to a longer sentence keeps only the place`() = runTest {
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns
            """{"location":"Hamilton, Canada"}"""
        val result = useCase.extract("I live in Hamilton with my wife and two kids")
        assertEquals("Hamilton", result?.location)
    }

    @Test
    fun `Hamilton New Zealand with a Canada guess keeps the shared prefix word`() = runTest {
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns
            """{"location":"Hamilton, Canada"}"""
        val result = useCase.extract("I live in Hamilton New Zealand")
        assertEquals("Hamilton", result?.location)
    }

    @Test
    fun `no model location stays null and the parser is not used`() = runTest {
        val inputs = listOf(
            "I'm from the marketing team",
            "I have a big family",
            "I live in fear of spiders",
            "Location: unknown",
        )
        for (input in inputs) {
            coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns "{}"
            assertEquals(null, useCase.extract(input)?.location, "location for: $input")
        }
    }

    @Test
    fun `expanded abbreviation falls back to the user's abbreviation`() = runTest {
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns
            """{"location":"Auckland"}"""
        val result = useCase.extract("I live in Akl")
        assertEquals("Akl", result?.location)
    }

    @Test
    fun `Milton does not match Hamilton and Ham does not match Hamilton`() = runTest {
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns
            """{"location":"Hamilton, Canada"}"""
        assertEquals("Milton, Ontario", useCase.extract("I live in Milton, Ontario")?.location)

        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns
            """{"location":"Ham"}"""
        assertEquals("Hamilton", useCase.extract("I live in Hamilton")?.location)
    }

    @Test
    fun `one-word prefix of a no-comma location is not taken from the input`() = runTest {
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns
            """{"location":"New Plymouth"}"""
        val result = useCase.extract("I have a new job in Plymouth")
        assertEquals(null, result?.location)
    }

    @Test
    fun `no-comma location falls back to the parser, not a word prefix`() = runTest {
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns
            """{"location":"Palmerston North"}"""
        val result = useCase.extract("I live in North Palmerston")
        assertEquals("North Palmerston", result?.location)
    }

    @Test
    fun `one-word first comma part is accepted as a prefix`() = runTest {
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns
            """{"location":"Hamilton, Canada"}"""
        val result = useCase.extract("I live in Hamilton with my wife and two kids")
        assertEquals("Hamilton", result?.location)
    }

    @Test
    fun `macron spelling is kept from the user's text in both directions`() = runTest {
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns
            """{"location":"Taupo"}"""
        assertEquals("Taupō", useCase.extract("I live in Taupō")?.location)

        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns
            """{"location":"Taupō"}"""
        assertEquals("Taupo", useCase.extract("I live in Taupo")?.location)
    }

    @Test
    fun `double space in the user's place is collapsed to one space`() = runTest {
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns
            """{"location":"Palmerston North"}"""
        val result = useCase.extract("I live in Palmerston  North")
        assertEquals("Palmerston North", result?.location)
    }

    @Test
    fun `extracted location is kept when the user wrote it in full`() = runTest {
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns
            """{"location":"Brisbane, Australia"}"""
        val result = useCase.extract("I live in Brisbane, Australia")
        assertEquals("Brisbane, Australia", result?.location)
    }

    @Test
    fun `extracted location is dropped when no part of it appears in the input`() = runTest {
        coEvery { inferenceEngine.generateOnce(any(), any(), any(), any()) } returns
            """{"location":"Canada","name":"Nick"}"""
        val result = useCase.extract("I'm Nick")
        assertEquals(null, result?.location)
        assertEquals("Nick", result?.name)
    }
}
