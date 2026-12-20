package com.kernel.ai.core.voice

import android.content.Context
import com.kernel.ai.core.voice.kokoro.KokoroMemorySnapshot
import com.kernel.ai.core.voice.kokoro.KokoroSpeedResult
import com.kernel.ai.core.voice.kokoro.KokoroWarmUpMemoryGate
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** The Settings speech speed reaches Inflect Micro's reply path and its synthesis call (#2509). */
class InflectMicroSpeedTest {
    @TempDir
    lateinit var root: File

    private val context: Context = mockk()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk(relaxed = true)
    private val memoryGate: KokoroWarmUpMemoryGate = mockk()

    @AfterEach
    fun teardown() {
        unmockkObject(InflectPhonemizer)
    }

    @BeforeEach
    fun setup() {
        every { context.getExternalFilesDir("models") } returns File(root, "models")
        every { context.filesDir } returns File(root, "files")
        every { voiceOutputPreferences.voiceGain } returns flowOf(1f)
        every { voiceOutputPreferences.voicePitch } returns flowOf(1f)
        every { voiceOutputPreferences.kokoroSpeechSpeed } returns flowOf(1.3f)
        every { voiceOutputPreferences.selectedSherpaVoice } returns flowOf(SherpaPiperVoice.JennyDioco)
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(
            lowMemory = false,
            memAvailableBytes = 4L * 1024 * 1024 * 1024,
            availMemBytes = 4L * 1024 * 1024 * 1024,
        )
        mockkObject(InflectPhonemizer)
        val voiceDir = SherpaPiperVoice.JennyDioco.voiceDir(context)
        File(voiceDir, SHERPA_MODEL_ONNX_FILE).apply { parentFile?.mkdirs(); writeText("x") }
        File(voiceDir, SHERPA_TOKENS_FILE).writeText("x")
        File(voiceDir, SHERPA_ESPEAK_DATA_DIR).mkdirs()
        InflectMicroModelSpec.requiredModels.forEach { model ->
            InflectMicroModelSpec.modelFile(context, model).apply { parentFile?.mkdirs(); writeText("x") }
        }
    }

    @Test
    fun `the reply speed reaches the Inflect runner's synthesis call`() = runBlocking {
        val runner = mockk<InflectMicroOnnxRunner>(relaxed = true)
        val controller = InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate)
        val prepared = PreparedSynthesis(runner, File(root, "espeak"), speed = 1.3f)

        controller.synthesizeChunk(prepared, "həloʊ", generation = 0L)

        verify(exactly = 1) { runner.synthesize("həloʊ", 1.3f, any(), any()) }
    }

    @Test
    fun `an Inflect reply synthesises at the Settings speech speed through the runner (#2509)`() = runBlocking {
        val runner = mockk<InflectMicroOnnxRunner>(relaxed = true)
        // The warm-up prime runs on a background scope (#2501); completing this once it reaches the runner lets the
        // test wait for it, so the reply cannot take the synthesis lock first and skip the prime (a race, not test order).
        val primed = CompletableDeferred<Unit>()
        every { runner.synthesize(any(), any(), any(), any()) } answers {
            if (firstArg<String>() == PRIME_PHONEMES) primed.complete(Unit)
            InflectOnnxSynthesis(
                phonemeText = "həloʊ",
                tokenCount = 5,
                durationMeanShape = longArrayOf(1),
                durationMaskShape = longArrayOf(1),
                waveform = FloatArray(4_800),
                waveformShape = longArrayOf(1, 4_800),
                synthesisMs = 1L,
            )
        }
        // Distinct phonemes for the warm-up prime ("Hello.") and the reply, so a reply chunk is told apart from the prime.
        every { InflectPhonemizer.phonemize(any(), any()) } returns REPLY_PHONEMES
        every { InflectPhonemizer.phonemize(PRIME_TEXT, any()) } returns PRIME_PHONEMES
        val controller = InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate).apply {
            runnerFactory = { runner }
        }

        withTimeout(10_000) {
            controller.warmUp()
            primed.await()
            val reply = controller.openStreamingSession(VoiceSpeakRequest(text = "Hello there, this is a reply."))
            reply.append("Hello there, this is a reply.", isFinal = true)
        }

        // The reply's chunks are synthesised at the Settings speed.
        verify(atLeast = 1) { runner.synthesize(REPLY_PHONEMES, 1.3f, any(), any()) }
        // The warm-up prime runs once at the default speed (#2501) and is the only synthesis at 1.0.
        verify(exactly = 1) { runner.synthesize(PRIME_PHONEMES, 1.0f, any(), any()) }
        // A reply chunk at 1.0 would be caught here: the reply phonemes never reach the runner at the default speed.
        verify(exactly = 0) { runner.synthesize(REPLY_PHONEMES, 1.0f, any(), any()) }
    }

    @Test
    fun `a reply stop does not cancel an Inflect check that is measuring (#2840)`() = runBlocking {
        val runner = mockk<InflectMicroOnnxRunner>(relaxed = true)
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        every { runner.synthesize(any(), any(), any(), any()) } answers {
            entered.countDown()
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            InflectOnnxSynthesis(
                phonemeText = "həloʊ",
                tokenCount = 5,
                durationMeanShape = longArrayOf(1),
                durationMaskShape = longArrayOf(1),
                waveform = FloatArray(4_800),
                waveformShape = longArrayOf(1, 4_800),
                synthesisMs = 1L,
            )
        }
        every { InflectPhonemizer.phonemize(any(), any()) } returns REPLY_PHONEMES
        val controller = InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate).apply {
            runnerFactory = { runner }
        }

        val check = async(Dispatchers.IO) { controller.measureSpeed() }
        assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
        // A reply that stops (or a chat screen that leaves) calls stop(); it must not cancel the check's synthesis.
        controller.stop()
        release.countDown()
        check.await()

        verify(exactly = 0) { runner.cancel() }
    }

    @Test
    fun `a check that waits past the lock wait reports busy and does not leave the lock held (#2840)`() = runBlocking {
        val runner = mockk<InflectMicroOnnxRunner>(relaxed = true)
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        every { runner.synthesize(any(), any(), any(), any()) } answers {
            entered.countDown()
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            silentSynthesis()
        }
        every { InflectPhonemizer.phonemize(any(), any()) } returns REPLY_PHONEMES
        val controller = InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate).apply {
            runnerFactory = { runner }
        }
        // The first check holds the synthesis lock, as a reply would.
        val holder = async(Dispatchers.IO) { controller.measureSpeed() }
        assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))

        controller.lockWaitMs = 50L
        val busy = controller.measureSpeed()

        assertTrue(busy is KokoroSpeedResult.Unavailable && busy.timedOut)
        assertEquals(INFLECT_CHECK_TIMED_OUT_MESSAGE, (busy as KokoroSpeedResult.Unavailable).message)
        release.countDown()
        holder.await()
        // The lock is free again: a later check acquires it without waiting out the lock wait.
        val again = withTimeout(5_000) { controller.measureSpeed() }
        assertFalse(again is KokoroSpeedResult.Unavailable && again.timedOut)
    }

    @Test
    fun `an abandoned check stops between chunks and releases its locks (#2840)`() = runBlocking {
        val runner = mockk<InflectMicroOnnxRunner>(relaxed = true)
        val abandoned = java.util.concurrent.atomic.AtomicBoolean(false)
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        every { runner.synthesize(any(), any(), any(), any()) } answers {
            calls.incrementAndGet()
            // The caller gives up at its bound during the first chunk.
            abandoned.set(true)
            silentSynthesis()
        }
        every { InflectPhonemizer.phonemize(any(), any()) } returns REPLY_PHONEMES
        val controller = InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate).apply {
            runnerFactory = { runner }
        }

        val result = controller.measureSpeed(isAbandoned = { abandoned.get() })

        assertTrue(result is KokoroSpeedResult.Unavailable && result.timedOut)
        // No further synthesis pass runs once the check is abandoned.
        assertEquals(1, calls.get())
        // Both locks are released: a fresh check runs to completion.
        val again = withTimeout(5_000) { controller.measureSpeed() }
        assertFalse(again is KokoroSpeedResult.Unavailable && again.timedOut)
    }

    private fun silentSynthesis() = InflectOnnxSynthesis(
        phonemeText = "həloʊ",
        tokenCount = 5,
        durationMeanShape = longArrayOf(1),
        durationMaskShape = longArrayOf(1),
        waveform = FloatArray(4_800),
        waveformShape = longArrayOf(1, 4_800),
        synthesisMs = 1L,
    )

    private companion object {
        const val PRIME_TEXT = "Hello."
        const val PRIME_PHONEMES = "pɹaɪm"
        const val REPLY_PHONEMES = "həloʊ"
    }
}
