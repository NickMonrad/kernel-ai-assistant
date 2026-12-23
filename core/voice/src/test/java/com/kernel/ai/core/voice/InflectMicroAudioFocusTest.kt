package com.kernel.ai.core.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log
import com.kernel.ai.core.voice.kokoro.KokoroMemorySnapshot
import com.kernel.ai.core.voice.kokoro.KokoroWarmUpMemoryGate
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Audio focus for Inflect Micro speech (#2372): a refused or delayed request plays nothing and the reply still ends. */
class InflectMicroAudioFocusTest {
    @TempDir
    lateinit var root: File

    private val context: Context = mockk()
    private val audioManager: AudioManager = mockk(relaxed = true)
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val memoryGate: KokoroWarmUpMemoryGate = mockk()
    private val sink = RecordingSink()
    private val synthesisCalls = AtomicInteger(0)

    @BeforeEach
    fun setup() {
        mockkStatic(Log::class)
        every { context.getExternalFilesDir("models") } returns File(root, "models")
        every { context.filesDir } returns File(root, "files")
        every { context.getSystemService(any<String>()) } returns audioManager
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returns AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        // The focus request builds AudioFocusRequest and AudioAttributes; their stubbed setters return null in JVM tests.
        mockkConstructor(AudioFocusRequest.Builder::class)
        every { anyConstructed<AudioFocusRequest.Builder>().setAudioAttributes(any()) } answers { self as AudioFocusRequest.Builder }
        every { anyConstructed<AudioFocusRequest.Builder>().setAcceptsDelayedFocusGain(any()) } answers { self as AudioFocusRequest.Builder }
        every { anyConstructed<AudioFocusRequest.Builder>().setWillPauseWhenDucked(any()) } answers { self as AudioFocusRequest.Builder }
        every { anyConstructed<AudioFocusRequest.Builder>().setOnAudioFocusChangeListener(any()) } answers { self as AudioFocusRequest.Builder }
        every { anyConstructed<AudioFocusRequest.Builder>().build() } returns mockk<AudioFocusRequest>()
        mockkConstructor(AudioAttributes.Builder::class)
        every { anyConstructed<AudioAttributes.Builder>().setUsage(any()) } answers { self as AudioAttributes.Builder }
        every { anyConstructed<AudioAttributes.Builder>().setContentType(any()) } answers { self as AudioAttributes.Builder }
        every { anyConstructed<AudioAttributes.Builder>().build() } returns mockk<AudioAttributes>()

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

    @AfterEach
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `refused audio focus opens no track, writes nothing and ends the reply with SpeakingStopped (#2372)`() =
        runBlocking {
            every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returns AudioManager.AUDIOFOCUS_REQUEST_FAILED
            val controller = controllerWithRunner()
            val events = Channel<VoiceOutputEvent>(Channel.UNLIMITED)
            val collector = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { controller.events.collect { events.send(it) } }
                assertEquals(VoiceOutputResult.Spoken, controller.prepareForReply())

            controller.openStreamingSession(VoiceSpeakRequest("Hello there.")).append("Hello there.", isFinal = true)

            assertEquals(VoiceOutputEvent.SpeakingRefused, withTimeout(5_000) { events.receive() })
            assertEquals(VoiceOutputEvent.SpeakingStopped, withTimeout(5_000) { events.receive() })
            assertEquals(0, sink.opened.get())
            assertEquals(0, sink.writes.get())
            verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any()) }
            collector.cancel()
            controller.stop()
        }

    @Test
    fun `delayed audio focus is not treated as granted and opens no track (#2372)`() = runBlocking {
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returns AudioManager.AUDIOFOCUS_REQUEST_DELAYED
        val controller = controllerWithRunner()
        assertEquals(VoiceOutputResult.Spoken, controller.prepareForReply())

        withTimeout(5_000) {
            controller.openStreamingSession(VoiceSpeakRequest("Hello there.")).append("Hello there.", isFinal = true)
        }
        delay(200)

        assertEquals(0, sink.opened.get())
        verify(exactly = 0) { audioManager.abandonAudioFocusRequest(any()) }
        controller.stop()
    }

    @Test
    fun `granted audio focus plays the reply and releases the focus when it ends (#2372)`() = runBlocking {
        val controller = controllerWithRunner()
        assertEquals(VoiceOutputResult.Spoken, controller.prepareForReply())

        withTimeout(5_000) {
            controller.openStreamingSession(VoiceSpeakRequest("Hello there.")).append("Hello there.", isFinal = true)
        }
        awaitWrites(1)

        assertEquals(1, sink.opened.get())
        verify(atLeast = 1) { audioManager.requestAudioFocus(any<AudioFocusRequest>()) }
        controller.stop()
        verify(atLeast = 1) { audioManager.abandonAudioFocusRequest(any()) }
    }

    @Test
    fun `the caller can speak again after a refused reply (#2372)`() = runBlocking {
        every { audioManager.requestAudioFocus(any<AudioFocusRequest>()) } returnsMany listOf(
            AudioManager.AUDIOFOCUS_REQUEST_FAILED,
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
        )
        val controller = controllerWithRunner()
        assertEquals(VoiceOutputResult.Spoken, controller.prepareForReply())

        withTimeout(5_000) {
            controller.openStreamingSession(VoiceSpeakRequest("Refused reply.")).append("Refused reply.", isFinal = true)
        }
        delay(200)
        assertEquals(0, sink.opened.get())

        withTimeout(5_000) {
            controller.openStreamingSession(VoiceSpeakRequest("Granted reply.")).append("Granted reply.", isFinal = true)
        }
        awaitWrites(1)
        assertEquals(1, sink.opened.get())
        controller.stop()
    }

    private fun controllerWithRunner(): InflectMicroVoiceOutputController {
        val runner = mockk<InflectMicroOnnxRunner>(relaxed = true)
        every { runner.synthesize(any(), any(), any(), any()) } answers {
            synthesisCalls.incrementAndGet()
            mockk(relaxed = true)
        }
        return InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate).apply {
            runnerFactory = { runner }
            phonemizer = { _, _ -> "həlˈoʊ." }
            sink = this@InflectMicroAudioFocusTest.sink
        }
    }

    private suspend fun awaitWrites(expected: Int) {
        withTimeout(5_000) {
            while (sink.writes.get() < expected) delay(10)
        }
    }

    /** Counts the tracks opened and the writes made, so a test can tell whether any audio reached the output. */
    private class RecordingSink : VoicePcmSink {
        val opened = AtomicInteger(0)
        val writes = AtomicInteger(0)

        override fun open(sampleRate: Int, pitch: Float): VoicePcmTrack {
            opened.incrementAndGet()
            return object : VoicePcmTrack {
                override fun write(samples: FloatArray, gain: Float, isCurrent: () -> Boolean) {
                    if (isCurrent()) writes.incrementAndGet()
                }

                override fun drain(isCurrent: () -> Boolean) = Unit

                override fun discard() = Unit

                override fun release() = Unit
            }
        }

        override fun silenceActive() = Unit
    }

    private companion object {
        const val SHERPA_ESPEAK_DATA_DIR = "espeak-ng-data"
    }
}
