package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.NzShippedVectors
import com.kernel.ai.core.memory.entity.KiwiMemoryEntity
import com.kernel.ai.core.inference.download.KernelModel
import com.kernel.ai.core.memory.repository.MemoryRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.verify
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** #3331: seeding uses shipped vectors when they match, embeds the rest, and sets the flag only when every fact is stored. */
class NzTruthSeedingServiceTest {

    private val dim = NzShippedVectors.DIMENSIONS
    private val facts = listOf(
        fact("nz_001", "Hangi is an earth oven."),
        fact("nz_002", "Kai is food."),
    )
    private lateinit var persona: JandalPersona
    private lateinit var repository: MemoryRepository
    private lateinit var engine: EmbeddingEngine

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        persona = mockk(relaxed = true)
        repository = mockk(relaxed = true)
        engine = mockk()
        every { persona.nzTruths } returns facts
        every { persona.isTruthsSeeded } returns false
        coEvery { repository.getAllKiwiMemories() } returns emptyList()
        coEvery { repository.insertKiwiRowsWithVectors(any()) } returns Unit
    }

    private fun fact(id: String, text: String) = JandalPersona.NzTruthEntry(
        id = id,
        term = id,
        category = "culture",
        definition = text,
        triggerContext = "",
        vibeLevel = 1,
        vectorText = text,
        metadataJson = "{}",
    )

    private fun vector(seed: Int) = FloatArray(dim) { (it + seed) * 0.001f }

    private fun shippedFor(vararg pairs: Pair<JandalPersona.NzTruthEntry, Int>): NzShippedVectors {
        val entries = pairs.map { (truth, seed) ->
            NzShippedVectors.Entry(truth.id, NzShippedVectors.sha256Hex(truth.vectorText), vector(seed))
        }
        return NzShippedVectors.fromBytes(NzShippedVectors.encode(entries, KernelModel.ARCTIC_EMBED_M_V1_5.sha256.orEmpty()))
    }

    private fun service(shipped: NzShippedVectors) =
        NzTruthSeedingService(persona, repository, engine, shipped)

    @Test
    fun `all shipped vectors are used and the engine is never called`() = runBlocking {
        val shipped = shippedFor(facts[0] to 1, facts[1] to 2)

        service(shipped).doSeedIfNeeded()

        coVerify(exactly = 0) { engine.embedDocument(any()) }
        val rows = slot<List<Pair<KiwiMemoryEntity, FloatArray>>>()
        coVerify(exactly = 1) { repository.insertKiwiRowsWithVectors(capture(rows)) }
        assertEquals(listOf("nz_001", "nz_002"), rows.captured.map { it.first.id })
        assertArrayEquals(vector(1), rows.captured[0].second)
        verify { persona.markTruthsSeeded() }
    }

    @Test
    fun `a fact without a shipped vector is embedded and the rest are not`() = runBlocking {
        val shipped = shippedFor(facts[0] to 1)
        coEvery { engine.embedDocument(facts[1].vectorText) } returns vector(9)

        service(shipped).doSeedIfNeeded()

        coVerify(exactly = 1) { engine.embedDocument(any()) }
        coVerify(exactly = 1) { engine.embedDocument(facts[1].vectorText) }
        val rows = slot<List<Pair<KiwiMemoryEntity, FloatArray>>>()
        coVerify { repository.insertKiwiRowsWithVectors(capture(rows)) }
        assertArrayEquals(vector(9), rows.captured[1].second)
    }

    @Test
    fun `a missing asset embeds every fact as before`() = runBlocking {
        coEvery { engine.embedDocument(any()) } returns vector(5)

        service(NzShippedVectors.fromBytes(null)).doSeedIfNeeded()

        coVerify(exactly = 2) { engine.embedDocument(any()) }
        verify { persona.markTruthsSeeded() }
    }

    @Test
    fun `engine not ready and no shipped vector stores nothing, wipes nothing and sets no flag`() = runBlocking {
        coEvery { engine.embedDocument(any()) } returns FloatArray(0)

        service(NzShippedVectors.fromBytes(null)).doSeedIfNeeded()

        coVerify(exactly = 0) { repository.insertKiwiRowsWithVectors(any()) }
        coVerify(exactly = 0) { repository.deleteAllKiwiMemoriesBySource(any()) }
        coVerify(exactly = 0) { repository.resetKiwiVecTable() }
        verify(exactly = 0) { persona.markTruthsSeeded() }
    }

    @Test
    fun `an already seeded phone does nothing on upgrade`() = runBlocking {
        every { persona.isTruthsSeeded } returns true
        coEvery { repository.getAllKiwiMemories() } returns listOf(
            KiwiMemoryEntity(id = "nz_001", content = "x", createdAt = 0, lastAccessedAt = 0, source = JandalPersona.SOURCE),
        )

        service(shippedFor(facts[0] to 1, facts[1] to 2)).doSeedIfNeeded()

        coVerify(exactly = 0) { engine.embedDocument(any()) }
        coVerify(exactly = 0) { repository.insertKiwiRowsWithVectors(any()) }
        coVerify(exactly = 0) { repository.deleteAllKiwiMemoriesBySource(any()) }
        coVerify(exactly = 0) { repository.resetKiwiVecTable() }
        verify(exactly = 0) { persona.markTruthsSeeded() }
    }

    @Test
    fun `a flag without any stored fact reseeds from the shipped vectors`() = runBlocking {
        every { persona.isTruthsSeeded } returns true
        coEvery { repository.getAllKiwiMemories() } returns emptyList()

        service(shippedFor(facts[0] to 1, facts[1] to 2)).doSeedIfNeeded()

        verify { persona.resetTruthsSeeded() }
        coVerify(exactly = 1) { repository.insertKiwiRowsWithVectors(any()) }
        verify { persona.markTruthsSeeded() }
    }

    @Test
    fun `seeding never drops the kiwi vec table`() = runBlocking {
        service(shippedFor(facts[0] to 1, facts[1] to 2)).doSeedIfNeeded()

        coVerify(exactly = 0) { repository.resetKiwiVecTable() }
    }

    @Test
    fun `a failed batch leaves the flag unset and does not throw out of the seed`() = runBlocking {
        coEvery { repository.insertKiwiRowsWithVectors(any()) } throws IllegalStateException("disk")

        service(shippedFor(facts[0] to 1, facts[1] to 2)).seedSafely()

        verify(exactly = 0) { persona.markTruthsSeeded() }
    }

    @Test
    fun `a cancelled seed is not swallowed`() = runBlocking {
        coEvery { repository.insertKiwiRowsWithVectors(any()) } throws kotlinx.coroutines.CancellationException("stop")

        assertThrows<kotlinx.coroutines.CancellationException> {
            service(shippedFor(facts[0] to 1, facts[1] to 2)).seedSafely()
        }
        verify(exactly = 0) { persona.markTruthsSeeded() }
    }

    @Test
    fun `a bumped fact text is stored with its new vector`() = runBlocking {
        val corrected = fact("nz_001", "Hangi is an earth oven cooked for hours.")
        every { persona.nzTruths } returns listOf(corrected, facts[1])
        val shipped = shippedFor(corrected to 7, facts[1] to 2)

        service(shipped).doSeedIfNeeded()

        val rows = slot<List<Pair<KiwiMemoryEntity, FloatArray>>>()
        coVerify { repository.insertKiwiRowsWithVectors(capture(rows)) }
        assertEquals("Hangi is an earth oven cooked for hours.", rows.captured[0].first.content)
        assertArrayEquals(vector(7), rows.captured[0].second)
        assertEquals(2, rows.captured.size)
    }
}
