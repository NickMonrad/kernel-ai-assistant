package com.kernel.ai.core.voice.kokoro

import android.content.Context
import android.media.AudioManager
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.download.localFile
import com.kernel.ai.core.voice.PronunciationLexicon
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import com.kernel.ai.core.voice.VoiceSpeakRequest
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A phonemiser whose native call never returns (#2257, review N1). Like [NativeKokoroPhonemizer], `phonemize` and
 * `close` share one monitor, so a close waits on a call still in flight.
 */
private class WedgedPhonemizer(private val release: CountDownLatch) : KokoroPhonemizer {
    val entered = CountDownLatch(1)
    val closed = CountDownLatch(1)

    @Synchronized
    override fun phonemize(text: String): PhonemizedText {
        entered.countDown()
        release.await()
        return PhonemizedText("a.", intArrayOf(0, 1, 0, 1))
    }

    @Synchronized
    override fun close() = closed.countDown()
}

/** A stuck phonemiser must not hold the engine lock forever: unloading and voice switches stay bounded (review N1). */
class KokoroWedgedPhonemizerTest {
    @TempDir
    lateinit var modelsDir: File

    private val context: Context = mockk()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val loadMarker: KokoroLoadMarker = mockk(relaxed = true)
    private val memoryGate: KokoroWarmUpMemoryGate = mockk()
    private val inferenceEngine: InferenceEngine = mockk()
    private val release = CountDownLatch(1)
    private val phonemizer = WedgedPhonemizer(release)

    @BeforeEach
    fun setup() {
        every { context.getExternalFilesDir("models") } returns modelsDir
        every { context.getSystemService(any<String>()) } returns mockk<AudioManager>(relaxed = true)
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { voiceOutputPreferences.voiceGain } returns flowOf(1f)
        every { voiceOutputPreferences.voicePitch } returns flowOf(1f)
        every { voiceOutputPreferences.kokoroSpeechSpeed } returns flowOf(1f)
        // Lexicon is loaded: the test does not read the bundled asset.
        PronunciationLexicon.install(emptyList())
    }

    @AfterEach
    fun teardown() {
        release.countDown()
    }

    private fun controller(voice: KokoroVoice): KokoroVoiceOutputController {
        every { voiceOutputPreferences.selectedKokoroVoice } returns flowOf(voice)
        return KokoroVoiceOutputController(context, voiceOutputPreferences, loadMarker, memoryGate, inferenceEngine).apply {
            synthesisBudgetMs = { _, _ -> 300L }
            loadBudgetMs = 300L
        }
    }

    /** Puts a loaded engine whose phonemiser is [phonemizer] into the controller, with no call in flight. */
    private fun KokoroVoiceOutputController.installEngine(voice: KokoroVoice) {
        val engine = KokoroEngine(
            durationFile = File(modelsDir, "duration.pte"),
            synthesizerFile = File(modelsDir, "synth.pte"),
            phonemizer = phonemizer,
        )
        fieldOf("engine").set(this, engine)
        fieldOf("engineVoice").set(this, voice)
    }

    /** Puts a loaded engine with a stuck phonemiser into the controller, and starts the call that blocks in it. */
    private fun KokoroVoiceOutputController.loadWedgedEngine(voice: KokoroVoice) {
        installEngine(voice)
        Thread { phonemizer.phonemize("stuck") }.apply { isDaemon = true }.start()
        assertTrue(phonemizer.entered.await(5, TimeUnit.SECONDS), "the phonemiser call did not start")
    }

    private fun KokoroVoiceOutputController.fieldOf(name: String) =
        KokoroVoiceOutputController::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Test
    fun `unloading while a phonemiser call is stuck releases the engine lock within the budget`() = runBlocking {
        val controller = controller(KokoroVoice.EMMA)
        controller.loadWedgedEngine(KokoroVoice.EMMA)

        controller.unloadEngine("test")
        // unloadEngine closes on a background coroutine. Wait for its stuck close to time out, or warmUp can take the
        // lock first and find the engine still loaded (#2490).
        withTimeout(10_000) { controller.wedged.first { it } }

        // warmUp needs the engine lock. Before the fix, the close inside unloadEngine held it forever.
        val result = withTimeout(10_000) { controller.warmUp() }
        assertTrue(
            result is VoiceOutputResult.Unavailable && result.message == KOKORO_WEDGED_MESSAGE,
            "expected the wedge refusal after a stuck close, got $result",
        )
    }

    @Test
    fun `a voice switch after a stuck close loads no second engine`() = runBlocking {
        // Every file the other locale needs is present, so the load would reach the native loader without the refusal.
        KokoroModelFiles.allFiles().forEach { model ->
            model.localFile(context).apply { parentFile?.mkdirs(); writeText("x") }
        }
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 4L * GIB, 4L * GIB)
        val controller = controller(KokoroVoice.HEART)
        controller.loadWedgedEngine(KokoroVoice.EMMA)

        val result = withTimeout(10_000) { controller.warmUp() }

        assertEquals(KOKORO_WEDGED_MESSAGE, (result as VoiceOutputResult.Unavailable).message)
        verify(exactly = 0) { loadMarker.loading() }
    }

    /** Every Kokoro file exists, so a load reaches the native code instead of the missing-file refusal. */
    private fun writeModelFiles() {
        KokoroModelFiles.allFiles().forEach { model -> model.localFile(context).apply { parentFile?.mkdirs(); writeText("x") } }
    }

    @Test
    fun `an engine whose phonemiser call outlived its budget is closed once that call returns`() = runBlocking {
        writeModelFiles()
        val controller = controller(KokoroVoice.EMMA)
        controller.installEngine(KokoroVoice.EMMA)

        withTimeout(10_000) { controller.speak(VoiceSpeakRequest(text = "Hello there.")) }

        assertTrue(controller.wedged.value, "the stuck phonemiser call did not wedge the engine")
        release.countDown()
        assertTrue(phonemizer.closed.await(5, TimeUnit.SECONDS), "the stuck engine was never closed")
    }

    @Test
    fun `a phonemiser whose load never returns is refused within the load budget`() = runBlocking {
        writeModelFiles()
        val controller = controller(KokoroVoice.EMMA).apply { phonemizerFactory = { release.await(); phonemizer } }

        val result = withTimeout(10_000) { controller.warmUp() }

        assertEquals(KOKORO_WEDGED_MESSAGE, (result as VoiceOutputResult.Unavailable).message)
        assertTrue(controller.wedged.value)
    }

    @Test
    fun `a timed-out phonemiser load clears the load marker only once its late result is released`() = runBlocking {
        writeModelFiles()
        val markerCleared = CountDownLatch(1)
        every { loadMarker.loaded() } answers { markerCleared.countDown() }
        val controller = controller(KokoroVoice.EMMA).apply { phonemizerFactory = { release.await(); phonemizer } }

        withTimeout(10_000) { controller.warmUp() }

        verify(exactly = 0) { loadMarker.loaded() }
        release.countDown()
        assertTrue(markerCleared.await(5, TimeUnit.SECONDS), "the late phonemiser release never cleared the load marker")
        verify(exactly = 1) { loadMarker.loaded() }
    }

    @Test
    fun `a model initialisation that never returns is refused within the load budget`() = runBlocking {
        writeModelFiles()
        val controller = controller(KokoroVoice.EMMA).apply {
            phonemizerFactory = { phonemizer }
            engineFactory = { stuckPhonemizer ->
                object : KokoroEngine(File(modelsDir, "duration.pte"), File(modelsDir, "synth.pte"), stuckPhonemizer) {
                    override fun initialize(voiceFile: File) = release.await()
                }
            }
        }

        val result = withTimeout(10_000) { controller.warmUp() }

        assertEquals(KOKORO_WEDGED_MESSAGE, (result as VoiceOutputResult.Unavailable).message)
        assertTrue(controller.wedged.value)
    }

    @Test
    fun `a same-locale voice swap that never returns is refused within the load budget`() = runBlocking {
        writeModelFiles()
        val controller = controller(KokoroVoice.DANIEL)
        val stuckLoad = object : KokoroEngine(File(modelsDir, "duration.pte"), File(modelsDir, "synth.pte"), phonemizer) {
            override fun loadVoice(voiceFile: File) = release.await()
        }
        controller.fieldOf("engine").set(controller, stuckLoad)
        controller.fieldOf("engineVoice").set(controller, KokoroVoice.EMMA)

        val result = withTimeout(10_000) { controller.warmUp() }

        assertEquals(KOKORO_WEDGED_MESSAGE, (result as VoiceOutputResult.Unavailable).message)
        assertTrue(controller.wedged.value)
    }

    private companion object {
        const val GIB = 1024L * 1024 * 1024
    }
}
