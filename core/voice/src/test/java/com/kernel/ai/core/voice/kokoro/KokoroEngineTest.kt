package com.kernel.ai.core.voice.kokoro

import com.kernel.ai.core.voice.PronunciationLexicon
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class KokoroEngineTest {
    private class RecordingPhonemizer : KokoroPhonemizer {
        val inputs = mutableListOf<String>()

        /** One located word spanning the whole input, with a single vowel phoneme. */
        override fun phonemize(text: String): PhonemizedText {
            inputs += text
            return PhonemizedText("a", intArrayOf(0, text.length, 0, 1))
        }

        override fun close() = Unit
    }

    @Test
    fun split_text_passes_already_normalised_text_to_the_phonemiser_unchanged() {
        val phonemizer = RecordingPhonemizer()
        // Model files are only read by initialize(); splitText() needs no model.
        val engine = KokoroEngine(File("unused"), File("unused"), phonemizer)

        engine.splitText("Tomorrow it will be minus four degrees, the coldest since nineteen ninety nine.", KokoroEngine.SPEED)

        assertEquals(
            listOf("Tomorrow it will be minus four degrees, the coldest since nineteen ninety nine."),
            phonemizer.inputs,
        )
    }

    @Test
    fun blank_input_is_rejected_before_the_phonemiser_runs() {
        val phonemizer = RecordingPhonemizer()
        val engine = KokoroEngine(File("unused"), File("unused"), phonemizer)

        assertThrows(IllegalArgumentException::class.java) { engine.splitText("   ", KokoroEngine.SPEED) }
        assertEquals(emptyList<String>(), phonemizer.inputs)
    }

    /** phonemis's output for "Jandal." when it locates "Jandal" with one vowel and the full stop after it. */
    private class WordPhonemizer(override val accent: PronunciationLexicon.Accent?) : KokoroPhonemizer {
        override fun phonemize(text: String): PhonemizedText = PhonemizedText("a.", intArrayOf(0, 6, 0, 1))

        override fun close() = Unit
    }

    @Test
    fun `a us phoneme override reaches Kokoro's text for a us voice only`() {
        val before = PronunciationLexicon.installed()
        try {
            PronunciationLexicon.install(
                listOf(
                    PronunciationLexicon.Entry(
                        "Jandal",
                        "Jandle",
                        verify = false,
                        accent = PronunciationLexicon.Accent.US,
                        phonemes = "ʤˈændəl",
                    ),
                ),
            )
            val us = KokoroEngine(File("unused"), File("unused"), WordPhonemizer(PronunciationLexicon.Accent.US))
            val gb = KokoroEngine(File("unused"), File("unused"), WordPhonemizer(PronunciationLexicon.Accent.GB))
            assertEquals(listOf("ʤˈændəl."), us.splitText("Jandal.", KokoroEngine.SPEED))
            assertEquals(listOf("a."), gb.splitText("Jandal.", KokoroEngine.SPEED))
        } finally {
            PronunciationLexicon.install(before)
        }
    }

    @Test
    fun `a locale maps to the accent its phonemiser speaks`() {
        assertEquals(PronunciationLexicon.Accent.GB, KokoroTextFrontend.accentOf("en-gb"))
        assertEquals(PronunciationLexicon.Accent.US, KokoroTextFrontend.accentOf("en-us"))
        assertEquals(null, KokoroTextFrontend.accentOf("fr-fr"))
    }
}
