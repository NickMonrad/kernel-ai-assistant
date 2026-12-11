package com.kernel.ai.core.voice

import android.content.Context
import com.kernel.ai.core.voice.kokoro.KokoroWarmUpMemoryGate
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** The Settings speech speed reaches Inflect Micro's synthesis call (#2509). */
class InflectMicroSpeedTest {
    @TempDir
    lateinit var root: File

    private val context: Context = mockk()
    private val voiceOutputPreferences: VoiceOutputPreferences = mockk(relaxed = true)
    private val memoryGate: KokoroWarmUpMemoryGate = mockk()

    @BeforeEach
    fun setup() {
        every { context.getExternalFilesDir("models") } returns File(root, "models")
        every { context.filesDir } returns File(root, "files")
    }

    @Test
    fun `the reply speed reaches the Inflect runner's synthesis call`() = runBlocking {
        val runner = mockk<InflectMicroOnnxRunner>(relaxed = true)
        val controller = InflectMicroVoiceOutputController(context, voiceOutputPreferences, memoryGate)
        val prepared = PreparedSynthesis(runner, File(root, "espeak"), speed = 1.3f)

        controller.synthesizeChunk(prepared, "həloʊ", generation = 0L)

        verify(exactly = 1) { runner.synthesize("həloʊ", 1.3f, any(), any()) }
    }
}
