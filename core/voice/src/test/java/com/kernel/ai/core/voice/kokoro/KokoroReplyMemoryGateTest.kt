package com.kernel.ai.core.voice.kokoro

import android.content.Context
import android.media.AudioManager
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.voice.VoiceOutputEvent
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Reply-time Kokoro load is gated on memory (#2170); the fallback chain takes over when it refuses. */
class KokoroReplyMemoryGateTest {
    private companion object {
        const val GIB = 1024L * 1024 * 1024
    }

    @TempDir
    lateinit var modelsDir: File

    private val context: Context = mockk()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val loadMarker: KokoroLoadMarker = mockk(relaxed = true)
    private val memoryGate: KokoroWarmUpMemoryGate = mockk()
    private val inferenceEngine: InferenceEngine = mockk()

    @BeforeEach
    fun setup() {
        // Empty models dir: a load would stop at the model-file check, so a result of "Download ..." proves no
        // memory refusal happened. The audio manager is only touched when a reply stops; a relaxed mock covers it.
        every { context.getExternalFilesDir("models") } returns modelsDir
        every { context.getSystemService(any<String>()) } returns mockk<AudioManager>(relaxed = true)
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { voiceOutputPreferences.selectedKokoroVoice } returns flowOf(KokoroVoice.EMMA)
        every { voiceOutputPreferences.voiceGain } returns flowOf(1f)
        every { voiceOutputPreferences.voicePitch } returns flowOf(1f)
        every { voiceOutputPreferences.kokoroSpeechSpeed } returns flowOf(1f)
    }

    private fun controller() = KokoroVoiceOutputController(
        context,
        voiceOutputPreferences,
        loadMarker,
        memoryGate,
        inferenceEngine,
    )

    @Test
    fun `a reply that needs a full load is refused below 1_25 GiB and never marks a load`() = runBlocking {
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 1L * GIB, 1L * GIB)

        val result = controller().speak(VoiceSpeakRequest(text = "Hello there."))

        assertTrue(
            result is VoiceOutputResult.Unavailable && result.message == KOKORO_LOW_MEMORY_MESSAGE,
            "expected the memory refusal so the fallback speaks, got $result",
        )
        verify(exactly = 1) { memoryGate.snapshot() }
        verify(exactly = 0) { loadMarker.loading() }
    }

    @Test
    fun `the debug bypass skips the memory refusal for measurement`() = runBlocking {
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 1L * GIB, 1L * GIB)
        val controller = controller().apply { debugBypassReplyMemoryGate = true }

        val result = controller.speak(VoiceSpeakRequest(text = "Hello there."))

        assertTrue(
            result is VoiceOutputResult.Unavailable && result.message.startsWith("Download "),
            "expected the bypass to reach the model-file check, got $result",
        )
        verify(exactly = 1) { memoryGate.snapshot() }
    }

    @Test
    fun `a reply with enough memory reaches the model-file check instead of the memory refusal`() = runBlocking {
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 4L * GIB, 4L * GIB)

        val result = controller().speak(VoiceSpeakRequest(text = "Hello there."))

        assertTrue(
            result is VoiceOutputResult.Unavailable && result.message.startsWith("Download "),
            "expected the model-file check to answer, got $result",
        )
    }

    /** Collects [KokoroVoiceOutputController.events] from before the first call, so no notice is missed (#2522). */
    private fun CoroutineScope.collectNotices(kokoro: KokoroVoiceOutputController): Pair<Job, MutableList<VoiceOutputEvent>> {
        val seen = mutableListOf<VoiceOutputEvent>()
        val job = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            kokoro.events.collect { event -> synchronized(seen) { seen += event } }
        }
        return job to seen
    }

    private fun count(seen: MutableList<VoiceOutputEvent>): Int =
        synchronized(seen) { seen.count { it == VoiceOutputEvent.KokoroMemoryFallback } }

    @Test
    fun `a refused reply emits the notice on each refusal, not only the first`() = runBlocking {
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 1L * GIB, 1L * GIB)
        val kokoro = controller()
        val (job, seen) = collectNotices(kokoro)

        kokoro.speakWithRemainder(VoiceSpeakRequest(text = "First reply."), speakRemainder = { VoiceOutputResult.Spoken })
        kokoro.speakWithRemainder(VoiceSpeakRequest(text = "Second reply."), speakRemainder = { VoiceOutputResult.Spoken })
        job.cancel()

        assertEquals(2, count(seen), "one notice per refused reply, got $seen")
    }

    @Test
    fun `a reply warm-up refused below 1_25 GiB emits the notice once and never loads`() = runBlocking {
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 1L * GIB, 1L * GIB)
        val kokoro = controller()
        val (job, seen) = collectNotices(kokoro)

        val result = kokoro.warmUpForReply()
        job.cancel()

        assertTrue(result is VoiceOutputResult.Unavailable && result.message == KOKORO_LOW_MEMORY_MESSAGE, "got $result")
        assertEquals(1, count(seen))
        verify(exactly = 0) { loadMarker.loading() }
    }

    @Test
    fun `plain warmUp skips the memory check and emits no notice, so its callers must check first`() = runBlocking {
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 1L * GIB, 1L * GIB)
        val kokoro = controller()
        val (job, seen) = collectNotices(kokoro)

        val result = kokoro.warmUp()
        job.cancel()

        assertTrue(result is VoiceOutputResult.Unavailable && result.message.startsWith("Download "), "got $result")
        verify(exactly = 0) { memoryGate.snapshot() }
        assertEquals(0, count(seen))
    }

    @Test
    fun `warmUpIfHeadroom below the warm-up floor refuses without marking a load or emitting a notice`() = runBlocking {
        every { memoryGate.hasHeadroom(any()) } returns false
        val kokoro = controller()
        val (job, seen) = collectNotices(kokoro)

        val result = kokoro.warmUpIfHeadroom()
        job.cancel()

        assertTrue(result is VoiceOutputResult.Unavailable && result.message == KOKORO_LOW_MEMORY_MESSAGE, "got $result")
        verify(exactly = 1) { memoryGate.hasHeadroom(any()) }
        verify(exactly = 0) { loadMarker.loading() }
        verify(exactly = 0) { memoryGate.snapshot() }
        assertEquals(0, count(seen))
    }

    @Test
    fun `a sample played with speak does not emit the notice even when memory is short`() = runBlocking {
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 1L * GIB, 1L * GIB)
        val kokoro = controller()
        val (job, seen) = collectNotices(kokoro)

        val result = kokoro.speak(VoiceSpeakRequest(text = "Sample."))
        job.cancel()

        assertTrue(result is VoiceOutputResult.Unavailable && result.message == KOKORO_LOW_MEMORY_MESSAGE, "got $result")
        assertEquals(0, count(seen))
    }

    @Test
    fun `a reply with enough memory sends no notice, even when the model file is missing`() = runBlocking {
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 4L * GIB, 4L * GIB)
        val kokoro = controller()
        val (job, seen) = collectNotices(kokoro)

        val result = kokoro.speakWithRemainder(VoiceSpeakRequest(text = "Hello there."), speakRemainder = { VoiceOutputResult.Spoken })
        job.cancel()

        assertTrue(result is VoiceOutputResult.Unavailable && result.message.startsWith("Download "), "got $result")
        assertEquals(0, count(seen))
    }

    @Test
    fun `a refused reply with nothing queued hands the whole reply back, so the fallback speaks it`() = runBlocking {
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 1L * GIB, 1L * GIB)
        var remainderCalls = 0

        val result = controller().speakWithRemainder(
            VoiceSpeakRequest(text = "Hello there."),
            speakRemainder = { remainderCalls++; VoiceOutputResult.Spoken },
        )

        assertTrue(result is VoiceOutputResult.Unavailable && result.message == KOKORO_LOW_MEMORY_MESSAGE, "got $result")
        assertEquals(0, remainderCalls, "nothing was spoken, so the remainder hook must not run")
    }

    @Test
    fun `a low-memory speed check sends no notice`() = runBlocking {
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 1L * GIB, 1L * GIB)
        val kokoro = controller()
        val (job, seen) = collectNotices(kokoro)

        val result = kokoro.measureSpeed()
        job.cancel()

        assertTrue(result is KokoroSpeedResult.Unavailable && result.memoryShort, "got $result")
        assertEquals(0, count(seen))
    }
}
