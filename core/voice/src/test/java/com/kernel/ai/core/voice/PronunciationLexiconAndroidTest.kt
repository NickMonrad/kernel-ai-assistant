package com.kernel.ai.core.voice

import com.kernel.ai.core.voice.PronunciationLexicon.Accent
import com.kernel.ai.core.voice.PronunciationLexicon.Engine
import java.io.File
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The built-in Android TTS voice's respellings (#2274), and proof that no other engine's speech changes. */
class PronunciationLexiconAndroidTest {

    @AfterEach
    fun clear() {
        PronunciationLexicon.install(emptyList())
    }

    private fun shipped(): List<PronunciationLexicon.Entry> =
        PronunciationLexicon.parse(File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").readText())

    private fun android(text: String) = PronunciationLexicon.apply(text, Engine.ANDROID)

    @Test
    fun `built-in voice respells the listed words, with and without macrons and any capitals`() {
        PronunciationLexicon.install(shipped())
        assertEquals("Kee-ora", android("Kia ora"))
        assertEquals("Kee-ora", android("KIA ORA"))
        assertEquals("Kee-ora", android("Kiaora"))
        assertEquals("ka keetay ah nor", android("ka kite anō"))
        assertEquals("ka keetay ah nor", android("Ka kite ano"))
        assertEquals("ka keetay ah nor", android("KA KITE ANO"))
        assertEquals("ka keetay ah nor!", android("ka kite anō!"))
        assertEquals("Maw-reh-nah", android("Mōrena"))
        assertEquals("Maw-reh-nah", android("morena"))
        assertEquals("Toe-paw", android("Taupo"))
        assertEquals("Fukka-ta-nay", android("Whakatāne"))
        assertEquals("Far-noe", android("whanau"))
        assertEquals("hydeh rah", android("Haere ra"))
        assertEquals("Rungatickee", android("Rangitikei"))
        assertEquals("Rota-rooa", android("Rotorua"))
    }

    @Test
    fun `built-in voice leaves ka kite alone and respells ka kite ano with punctuation`() {
        PronunciationLexicon.install(shipped())
        assertEquals("ka kite", android("ka kite"))
        assertEquals("ka kite, ka keetay ah nor.", android("ka kite, ka kite anō."))
    }

    @Test
    fun `built-in voice matches whole words only, keeps punctuation and possessives`() {
        PronunciationLexicon.install(shipped())
        assertEquals("Toe-paw's lovely, Far-noe!", android("Taupō's lovely, whānau!"))
        assertEquals("Kia orana", android("Kia orana"))
        assertEquals("Whakatāne2", android("Whakatāne2"))
    }

    @Test
    fun `built-in voice leaves Aotearoa, korero and Whangarei as written`() {
        PronunciationLexicon.install(shipped())
        assertEquals("Aotearoa", android("Aotearoa"))
        assertEquals("kōrero", android("kōrero"))
        assertEquals("Whangārei", android("Whangārei"))
    }

    @Test
    fun `android entries never reach Piper, Kokoro or Inflect`() {
        PronunciationLexicon.install(shipped())
        assertEquals("Rota-rooa", android("Rotorua"))
        assertTrue(PronunciationLexicon.apply("Rotorua", Engine.PIPER) != "Rota-rooa")
        assertTrue(PronunciationLexicon.apply("Rotorua", Engine.KOKORO, Accent.GB) != "Rota-rooa")
        assertTrue(PronunciationLexicon.apply("Rotorua", Engine.INFLECT) != "Rota-rooa")
    }

    @Test
    fun `other engines speak exactly as before the android entries (#2274)`() {
        val samples = listOf(
            "Kia ora, Mōrena! Taupō and Whakatāne, whānau, haere rā.",
            "Rangitīkei and Rotorua, kōrero about Aotearoa and Whangārei, hāngī and hangi.",
            "Ka kite anō, nau mai haere mai. Jandal's Rotorua's trip.",
        )
        val engines = listOf(
            Triple(Engine.PIPER, null, "piper"),
            Triple(Engine.KOKORO, Accent.GB, "kokoro gb"),
            Triple(Engine.KOKORO, Accent.US, "kokoro us"),
            Triple(Engine.INFLECT, null, "inflect"),
        )
        val all = shipped()
        val withoutAndroid = all.filter { it.engine != Engine.ANDROID }
        for ((engine, accent, label) in engines) {
            PronunciationLexicon.install(all)
            val before = samples.map { PronunciationLexicon.apply(it, engine, accent) }
            PronunciationLexicon.install(withoutAndroid)
            val after = samples.map { PronunciationLexicon.apply(it, engine, accent) }
            assertEquals(after, before, "$label output changed by the android entries")
        }
    }

    @Test
    fun `inflect speaks hangi and hāngī with the owner's phonemes`() {
        PronunciationLexicon.install(shipped())
        for (text in listOf("Say hāngī now", "Say hangi now", "Say Hangi now")) {
            val spans = PronunciationLexicon.inflectPhonemeSpans(text)
            assertEquals(1, spans.size, text)
            assertEquals("hˈɑːŋɡiː", spans.single().phonemes, text)
        }
    }
}
