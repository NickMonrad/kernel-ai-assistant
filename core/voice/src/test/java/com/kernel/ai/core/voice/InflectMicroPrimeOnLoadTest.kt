package com.kernel.ai.core.voice

import android.content.Context
import com.kernel.ai.core.voice.kokoro.KokoroMemorySnapshot
import com.kernel.ai.core.voice.kokoro.KokoroWarmUpMemoryGate
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A fresh Inflect load runs one silent priming synthesis in the background (#2501). */
class InflectMicroPrimeOnLoadTest {
    @TempDir
    lateinit var root: File

    private val context: Context = mockk()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val memoryGate: KokoroWarmUpMemoryGate = mockk()
    private val synthesisCalls = AtomicInteger(0)

    @BeforeEach
    fun setup() {
        every { context.getExternalFilesDir("models") } returns File(root, "models")
        every { context.filesDir } returns File(root, "files")
        every { voiceOutputPreferences.selectedSherpaVoice } returns flowOf(SherpaPiperVoice.JennyDioco)
        every { voiceOutputPreferences.voiceGain } returns flowOf(1f)
        every { voiceOutputPreferences.voicePitch } returns flowOf(1f)
        every { voiceOutputPreferences.kokoroSpeechSpeed } returns flowOf(1f)
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(
            lowMemory = false,
            memAvailableBytes = 4L * 1024 * 1024 * 1024,
            availMemBytes = 4L * 1024 * 1024 * 1024,
        )
        InflectMicroModelSpec.requiredModels.forEach { model ->
            InflectMicroModelSpec.modelFile(context, model).apply { parentFile?.mkdirs(); writeText("x") }
        }
        val voiceDir = SherpaPiperVoice.JennyDioco.voiceDir(context)
        File(voiceDir, SHERPA_MODEL_ONNX_FILE).apply { parentFile?.mkdirs(); writeText("x") }
        File(voiceDir, SHERPA_TOKENS_FILE).writeText("x")
        File(voiceDir, SHERPA_ESPEAK_DATA_DIR).mkdirs()
    }

    @Test
    fun priming_runs_once_per_fresh_load_and_not_on_a_warm_call() = runBlocking {
        val controller = controllerWithRunner(synthesisReturns = true)

        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        awaitSynthesisCalls(1)
        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        delay(200)
        assertEquals(1, synthesisCalls.get())

        controller.unloadEngine()
        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        awaitSynthesisCalls(2)
    }

    @Test
    fun a_failed_priming_synthesis_does_not_fail_the_load() = runBlocking {
        val failure = CompletableDeferred<Exception>()
        val controller = controllerWithRunner(synthesisReturns = false).apply {
            primeFailureHook = { failure.complete(it) }
        }

        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        // Awaits the background prime itself: the failure is caught and reported, not thrown into the load.
        val error = withTimeout(5_000) { failure.await() }
        assertTrue(error is IllegalStateException)
        assertEquals(1, synthesisCalls.get())
    }

    @Test
    fun a_reply_triggered_load_does_not_prime() = runBlocking {
        val controller = controllerWithRunner(synthesisReturns = true)

        assertEquals(VoiceOutputResult.Spoken, controller.prepareForReply())
        delay(300)
        assertEquals(0, synthesisCalls.get())
    }

    /**
     * The ordering that left chat voice cold (#2501): a runner loaded by a non-priming path (the speed check or a
     * reply) must still be primed by the next idle warm-up, once, and a repeat warm-up must not prime again.
     */
    @Test
    fun a_warm_up_after_a_non_priming_load_primes_the_loaded_runner_once() = runBlocking {
        val controller = controllerWithRunner(synthesisReturns = true)

        assertEquals(VoiceOutputResult.Spoken, controller.prepareForReply())
        delay(200)
        assertEquals(0, synthesisCalls.get())

        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        awaitSynthesisCalls(1)
        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        delay(200)
        assertEquals(1, synthesisCalls.get(), "a warm call on an already-primed runner primed again")
    }

    /** L1: a runner that has already synthesised a reply is not primed again by the next warm-up. */
    @Test
    fun a_reply_synthesis_marks_the_runner_primed_so_a_warm_up_does_not_prime_again() = runBlocking {
        val controller = controllerWithRunner(synthesisReturns = true)
        assertEquals(VoiceOutputResult.Spoken, controller.prepareForReply())

        controller.openStreamingSession(VoiceSpeakRequest("Hello there.")).append("Hello there.", isFinal = true)
        awaitSynthesisCalls(1)

        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        delay(300)
        assertEquals(1, synthesisCalls.get(), "a warm-up primed a runner that had already synthesised")
    }

    /** L2: a stuck synthesis drops the runner, so the primed mark must not keep pointing at it. */
    @Test
    fun a_stuck_reply_synthesis_clears_the_primed_mark() = runBlocking {
        val release = CountDownLatch(1)
        val runner = mockk<InflectMicroOnnxRunner>(relaxed = true)
        every { runner.synthesize(any(), any(), any(), any()) } answers {
            if (synthesisCalls.incrementAndGet() == 1) mockk(relaxed = true) else {
                release.await(5, TimeUnit.SECONDS)
                mockk(relaxed = true)
            }
        }
        val controller = InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate).apply {
            runnerFactory = { runner }
            phonemizer = { _, _ -> "həlˈoʊ." }
            synthesisBudgetMs = { _, _ -> 300L }
        }
        try {
            assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
            awaitSynthesisCalls(1)
            delay(200)
            assertEquals(runner, primedRunnerOf(controller), "the prime did not mark the runner")

            withTimeout(5_000) {
                controller.openStreamingSession(VoiceSpeakRequest("Hello there.")).append("Hello there.", isFinal = true)
            }
            assertEquals(null, primedRunnerOf(controller), "a stuck runner stayed marked as primed")
        } finally {
            release.countDown()
        }
    }

    /** L2: a reload that reuses the same runner instance is primed again, so the mark is cleared on replacement. */
    @Test
    fun a_reloaded_runner_is_primed_even_when_the_factory_returns_the_same_instance() = runBlocking {
        val controller = controllerWithRunner(synthesisReturns = true)
        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        awaitSynthesisCalls(1)
        delay(200)

        // Force a reload on the next prepare by pointing the loaded directory elsewhere.
        InflectMicroVoiceOutputController::class.java.getDeclaredField("runnerDirectory").apply {
            isAccessible = true
            set(controller, File(root, "elsewhere"))
        }
        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        awaitSynthesisCalls(2)
    }

    private fun primedRunnerOf(controller: InflectMicroVoiceOutputController): Any? =
        InflectMicroVoiceOutputController::class.java.getDeclaredField("primedRunner").let {
            it.isAccessible = true
            it.get(controller)
        }

    @Test
    fun a_reply_arriving_mid_prime_waits_no_longer_than_that_prime() = runBlocking {
        val releasePrime = CountDownLatch(1)
        val controller = controllerWithRunner(synthesisReturns = true, blockFirstSynthesisUntil = releasePrime)

        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        awaitSynthesisCalls(1)
        val reply = async(Dispatchers.IO) { controller.prepareForReply() }
        delay(300)
        assertFalse(reply.isCompleted, "the reply finished while the prime still held the lock")

        releasePrime.countDown()
        assertEquals(VoiceOutputResult.Spoken, withTimeout(2_000) { reply.await() })
        assertEquals(1, synthesisCalls.get(), "the reply added a second prime")
    }

    @Test
    fun priming_resets_cancellation_before_it_synthesizes() = runBlocking {
        val runner = mockk<InflectMicroOnnxRunner>(relaxed = true)
        every { runner.synthesize(any(), any(), any(), any()) } answers {
            synthesisCalls.incrementAndGet()
            mockk(relaxed = true)
        }
        val controller = InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate).apply {
            runnerFactory = { runner }
            phonemizer = { _, _ -> "həlˈoʊ." }
        }

        assertEquals(VoiceOutputResult.Spoken, controller.warmUp())
        awaitSynthesisCalls(1)
        verify(atLeast = 1) { runner.resetCancellation() }
    }

    /**
     * The reply's first append goes through openReply's chunker with [firstSpeechChunkCap] (#2505 review L-a). The
     * uncapped first chunk here is 112 characters; a hard-coded null in openReply would send that on to synthesis.
     */
    @Test
    fun a_reply_first_append_is_chunked_with_the_first_chunk_cap() = runBlocking {
        val phonemized = CopyOnWriteArrayList<String>()
        val controller = controllerWithRunner(synthesisReturns = true).apply {
            phonemizer = { text, _ ->
                phonemized += text
                "həlˈoʊ."
            }
        }
        assertEquals(VoiceOutputResult.Spoken, controller.prepareForReply())
        val reply = "Sure, I can help you plan the trip today. " +
            "Then we can book the bus, the hotel and the rooms for the whole group. " +
            "After that we pick the route and the times."

        controller.openStreamingSession(VoiceSpeakRequest(reply)).append(reply, isFinal = true)

        val first = withTimeout(5_000) {
            while (phonemized.none { it.startsWith("Sure") }) delay(10)
            phonemized.first { it.startsWith("Sure") }
        }
        assertTrue(first.length <= InflectMicroTextFrontend.MAX_FIRST_SPEECH_CHUNK_CHARS, first)
    }

    @Test
    fun priming_is_skipped_for_a_runner_that_is_no_longer_live_or_is_wedged() {
        val live = mockk<InflectMicroOnnxRunner>()
        val replaced = mockk<InflectMicroOnnxRunner>()
        assertTrue(primeShouldRun(live, live, runnerWedged = false, phonemizerWedged = false))
        assertFalse(primeShouldRun(live, replaced, runnerWedged = false, phonemizerWedged = false))
        assertFalse(primeShouldRun(live, null, runnerWedged = false, phonemizerWedged = false))
        assertFalse(primeShouldRun(live, live, runnerWedged = true, phonemizerWedged = false))
        assertFalse(primeShouldRun(live, live, runnerWedged = false, phonemizerWedged = true))
    }

    private fun controllerWithRunner(
        synthesisReturns: Boolean,
        blockFirstSynthesisUntil: CountDownLatch? = null,
    ): InflectMicroVoiceOutputController {
        val runner = mockk<InflectMicroOnnxRunner>(relaxed = true)
        every { runner.synthesize(any(), any(), any(), any()) } answers {
            val call = synthesisCalls.incrementAndGet()
            if (call == 1 && blockFirstSynthesisUntil != null) blockFirstSynthesisUntil.await(5, TimeUnit.SECONDS)
            if (synthesisReturns) mockk(relaxed = true) else throw IllegalStateException("priming failed in test")
        }
        return InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate).apply {
            runnerFactory = { runner }
            phonemizer = { _, _ -> "həlˈoʊ." }
        }
    }

    private suspend fun awaitSynthesisCalls(expected: Int) {
        withTimeout(5_000) {
            while (synthesisCalls.get() < expected) delay(10)
        }
        assertTrue(synthesisCalls.get() >= expected)
    }
}
