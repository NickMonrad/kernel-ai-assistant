package com.kernel.ai.core.voice.kokoro

import android.content.Context
import android.util.Log
import com.kernel.ai.core.executorch.ExecuTorchLoadBusyException
import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.download.localFile
import com.kernel.ai.core.voice.PronunciationLexicon
import com.kernel.ai.core.voice.VoiceOutputPreferences
import com.kernel.ai.core.voice.VoiceOutputResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Phonemises nothing: the busy load fails before any text is spoken. */
private class BusyPhonemizer : KokoroPhonemizer {
    override fun phonemize(text: String): PhonemizedText = PhonemizedText("a.", intArrayOf(0, text.length, 0, 1))

    override fun close() = Unit
}

/** Engine whose model load finds another native load holding the ExecuTorch lock (#2327). */
private class BusyEngine(phonemizer: KokoroPhonemizer, modelsDir: File) : KokoroEngine(
    durationFile = File(modelsDir, "duration.pte"),
    synthesizerFile = File(modelsDir, "synth.pte"),
    phonemizer = phonemizer,
) {
    override fun initialize(voiceFile: File) {
        throw ExecuTorchLoadBusyException("another native load holds the ExecuTorch lock")
    }

    override fun close() = Unit
}

class KokoroLoadBusyTest {
    @TempDir
    lateinit var modelsDir: File

    private val context: Context = mockk()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk()
    private val loadMarker: KokoroLoadMarker = mockk(relaxed = true)
    private val memoryGate: KokoroWarmUpMemoryGate = mockk()
    private val inferenceEngine: InferenceEngine = mockk()

    @BeforeEach
    fun setup() {
        every { context.getExternalFilesDir("models") } returns modelsDir
        every { inferenceEngine.isReady } returns MutableStateFlow(true)
        every { voiceOutputPreferences.voiceGain } returns flowOf(1f)
        every { voiceOutputPreferences.voicePitch } returns flowOf(1f)
        every { voiceOutputPreferences.selectedKokoroVoice } returns flowOf(KokoroVoice.EMMA)
        every { memoryGate.snapshot() } returns KokoroMemorySnapshot(false, 4L * 1024 * 1024 * 1024, 4L * 1024 * 1024 * 1024)
        mockkStatic(Log::class)
        KokoroModelFiles.allFiles().forEach { model ->
            model.localFile(context).apply { parentFile?.mkdirs(); writeText("x") }
        }
        // Lexicon is loaded: the test does not read the bundled asset.
        PronunciationLexicon.install(emptyList())
    }

    @AfterEach
    fun teardown() {
        unmockkAll()
    }

    @Test
    fun `a load that waits on another native load is unavailable with the busy message and is not wedged (#2327)`() = runBlocking {
        val factoryCalls = AtomicInteger()
        val controller = KokoroVoiceOutputController(context, voiceOutputPreferences, loadMarker, memoryGate, inferenceEngine).apply {
            phonemizerFactory = { BusyPhonemizer() }
            engineFactory = { phonemizer ->
                factoryCalls.incrementAndGet()
                BusyEngine(phonemizer, modelsDir)
            }
            loadBudgetMs = 5_000L
        }

        val first = withTimeout(10_000) { controller.warmUp() }
        val second = withTimeout(10_000) { controller.warmUp() }

        assertEquals(VoiceOutputResult.Unavailable(KOKORO_LOAD_BUSY_MESSAGE), first)
        assertEquals(VoiceOutputResult.Unavailable(KOKORO_LOAD_BUSY_MESSAGE), second)
        // A wedged engine refuses later attempts without loading; a busy one tries again.
        assertEquals(2, factoryCalls.get())
    }
}
