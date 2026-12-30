package com.kernel.ai.feature.chat

import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.memory.entity.KiwiMemoryEntity
import com.kernel.ai.core.memory.repository.MemoryRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Seeding of the NZ truth memories waits for the chat model, pauses for loads and answers, resumes an unfinished run, and sets
 * the seeded flag only when every fact is stored (#3331).
 */
class NzTruthSeedingServiceTest {

    @BeforeEach
    fun mockLog() {
        mockkStatic(Log::class)
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.d(any<String>(), any<String>()) } returns 0
    }

    @AfterEach
    fun unmockLog() {
        unmockkStatic(Log::class)
    }

    private val truths = listOf("nz_1", "nz_2", "nz_3").map { id ->
        JandalPersona.NzTruthEntry(
            id = id,
            term = "term $id",
            category = "agent_identity",
            definition = "definition $id",
            triggerContext = "",
            vibeLevel = 1,
            vectorText = "vector text $id",
            metadataJson = "{}",
        )
    }

    private class Harness(truths: List<JandalPersona.NzTruthEntry>) {
        val ready = MutableStateFlow(false)
        val generating = MutableStateFlow(false)
        val kiwi = mutableListOf<KiwiMemoryEntity>()
        val embedCalls = mutableListOf<String>()
        var embedAnswers: (String) -> FloatArray = { floatArrayOf(0.1f, 0.2f) }

        val persona: JandalPersona = mockk(relaxed = true) {
            every { isTruthsSeeded } returns false
            every { nzTruths } returns truths
        }
        val memory: MemoryRepository = mockk(relaxed = true)
        val embedder: EmbeddingEngine = mockk()
        val inference: InferenceEngine = mockk {
            every { isReady } returns ready
            every { isGenerating } returns generating
        }

        init {
            coEvery { memory.getAllKiwiMemories() } answers { kiwi.toList() }
            coEvery { memory.upsertKiwiMemory(any(), any()) } answers {
                kiwi += firstArg<KiwiMemoryEntity>()
            }
            coEvery { embedder.embedDocument(any()) } answers {
                val text = firstArg<String>()
                embedCalls += text
                embedAnswers(text)
            }
        }

        fun service() = NzTruthSeedingService(persona, memory, embedder, inference)

        fun stored(vararg ids: String, vectorized: Boolean = true) {
            ids.forEach { id ->
                kiwi += KiwiMemoryEntity(
                    id = id,
                    content = "old $id",
                    createdAt = 0L,
                    lastAccessedAt = 0L,
                    source = JandalPersona.SOURCE,
                    vectorized = vectorized,
                )
            }
        }
    }

    @Test
    fun `seeding waits for the chat model to load before it stores anything`() = runTest(StandardTestDispatcher()) {
        val h = Harness(truths)
        val job = launch { h.service().doSeedIfNeeded() }

        advanceTimeBy(60_000)
        assertEquals(0, h.embedCalls.size)

        h.ready.value = true
        advanceUntilIdle()
        job.join()

        assertEquals(3, h.kiwi.size)
        coVerify(exactly = 1) { h.persona.markTruthsSeeded() }
    }

    @Test
    fun `seeding pauses while an answer runs and resumes after it`() = runTest(StandardTestDispatcher()) {
        val h = Harness(truths)
        h.ready.value = true
        h.embedAnswers = { text ->
            if (text == "vector text nz_1") h.generating.value = true // an answer starts after the first fact
            floatArrayOf(0.1f)
        }
        val job = launch { h.service().doSeedIfNeeded() }

        advanceTimeBy(60_000)
        assertEquals(listOf("vector text nz_1"), h.embedCalls)

        h.generating.value = false
        advanceUntilIdle()
        job.join()

        assertEquals(3, h.embedCalls.size)
        coVerify(exactly = 1) { h.persona.markTruthsSeeded() }
    }

    @Test
    fun `an unfinished run resumes from the facts still missing`() = runTest(StandardTestDispatcher()) {
        val h = Harness(truths)
        h.ready.value = true
        h.stored("nz_1", "nz_2")

        h.service().doSeedIfNeeded()

        assertEquals(listOf("vector text nz_3"), h.embedCalls)
        assertEquals(listOf("nz_1", "nz_2", "nz_3"), h.kiwi.map { it.id })
        coVerify(exactly = 0) { h.memory.deleteAllKiwiMemoriesBySource(any()) }
        coVerify(exactly = 0) { h.memory.resetKiwiVecTable() }
        coVerify(exactly = 1) { h.persona.markTruthsSeeded() }
    }

    @Test
    fun `stored facts from an older version are wiped and seeded again`() = runTest(StandardTestDispatcher()) {
        val h = Harness(truths)
        h.ready.value = true
        h.stored("nz_1", "old_fact")

        h.service().doSeedIfNeeded()

        assertEquals(3, h.embedCalls.size)
        coVerify(exactly = 1) { h.memory.deleteAllKiwiMemoriesBySource(JandalPersona.SOURCE) }
        coVerify(exactly = 1) { h.memory.resetKiwiVecTable() }
        coVerify(exactly = 1) { h.persona.markTruthsSeeded() }
    }

    @Test
    fun `a fact the embedding engine skips is retried and the flag waits for it`() = runTest(StandardTestDispatcher()) {
        val h = Harness(truths)
        h.ready.value = true
        var notReadyOnce = true
        h.embedAnswers = { text ->
            if (text == "vector text nz_2" && notReadyOnce) {
                notReadyOnce = false
                FloatArray(0)
            } else {
                floatArrayOf(0.1f)
            }
        }
        val job = launch { h.service().doSeedIfNeeded() }

        advanceTimeBy(1_000)
        coVerify(exactly = 0) { h.persona.markTruthsSeeded() }
        assertEquals(2, h.kiwi.size)

        advanceUntilIdle()
        job.join()

        assertEquals(3, h.kiwi.size)
        coVerify(exactly = 1) { h.persona.markTruthsSeeded() }
    }

    @Test
    fun `seeding still finishes when the chat model never loads`() = runTest(StandardTestDispatcher()) {
        val h = Harness(truths)
        h.service().doSeedIfNeeded()

        assertEquals(3, h.kiwi.size)
        coVerify(exactly = 1) { h.persona.markTruthsSeeded() }
    }
}
