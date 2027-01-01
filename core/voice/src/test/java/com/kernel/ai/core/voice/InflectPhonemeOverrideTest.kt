package com.kernel.ai.core.voice

import com.kernel.ai.core.voice.PronunciationLexicon.Accent
import com.kernel.ai.core.voice.PronunciationLexicon.Engine
import com.kernel.ai.core.voice.PronunciationLexicon.Entry
import com.kernel.ai.core.voice.kokoro.KokoroTts
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Inflect phoneme overrides (#3362): exact IPA for a written span, spliced into the eSpeak output. */
class InflectPhonemeOverrideTest {

    @AfterEach
    fun clearLexicon() = PronunciationLexicon.unloadForTest()

    private fun shipped(): List<Entry> =
        PronunciationLexicon.parse(File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").readText())

    /** Fake phonemizer: records each call and returns a marker per input, so splicing is visible. */
    private fun fakePhonemizer(calls: MutableList<String>): (String) -> String = { piece ->
        calls += piece
        "<" + piece.trim() + ">"
    }

    @Test
    fun `shipped file parses strictly and carries the three round-three phoneme overrides`() {
        PronunciationLexicon.install(shipped())
        assertEquals(
            listOf(
                PronunciationLexicon.InflectPhonemeSpan(0, 8, "ˌaʊteəɾˈoʊə"),
            ),
            PronunciationLexicon.inflectPhonemeSpans("Aotearoa"),
        )
        assertEquals("hˌaɪɾɛɾˈɑː", PronunciationLexicon.inflectPhonemeSpans("haere rā")[0].phonemes)
        assertEquals("fˌʌŋəmətˈɑː", PronunciationLexicon.phonemesFor("Whangamatā", Engine.KOKORO, Accent.US))
        assertEquals(null, PronunciationLexicon.phonemesFor("Whangamatā", Engine.KOKORO, Accent.GB))
    }

    @Test
    fun `inflect phoneme matches ignore case, macrons and trailing punctuation`() {
        PronunciationLexicon.install(shipped())
        for (text in listOf("aotearoa", "AOTEAROA", "Aotearōa", "Aotearoa's", "Aotearoa,", "Aotearoa.")) {
            assertEquals(1, PronunciationLexicon.inflectPhonemeSpans(text).size, text)
        }
        for (text in listOf("haere rā", "Haere Rā", "haere ra", "Haere  rā")) {
            assertEquals(1, PronunciationLexicon.inflectPhonemeSpans(text).size, text)
        }
    }

    @Test
    fun `haere mai and bare haere or ra keep their normal speech`() {
        PronunciationLexicon.install(shipped())
        assertEquals(emptyList<PronunciationLexicon.InflectPhonemeSpan>(), PronunciationLexicon.inflectPhonemeSpans("haere mai"))
        assertEquals(emptyList<PronunciationLexicon.InflectPhonemeSpan>(), PronunciationLexicon.inflectPhonemeSpans("haere"))
        assertEquals(emptyList<PronunciationLexicon.InflectPhonemeSpan>(), PronunciationLexicon.inflectPhonemeSpans("ra"))
    }

    @Test
    fun `phonemes for a named word are not spoken by Kokoro or Piper`() {
        PronunciationLexicon.install(shipped())
        assertEquals(null, PronunciationLexicon.phonemesFor("Aotearoa", Engine.KOKORO, Accent.GB))
        assertEquals(emptyList<PronunciationLexicon.PhonemeRun>(), PronunciationLexicon.phonemeRuns("haere rā", Engine.PIPER, null))
        assertEquals("Ow-tee-a-ro-a", PronunciationLexicon.apply("Aotearoa", Engine.PIPER))
    }

    @Test
    fun `inflect phonemes are refused for capitals, digits, spaces and punctuation`() {
        for (bad in listOf("hˈI", "ˌaʊ1", "ˌaʊ teə", "ˌaʊ'", "ˌaʊ,", "aʊ_")) {
            assertThrows(IllegalArgumentException::class.java) {
                PronunciationLexicon.parse("""{"entries":[{"word":"Aotearoa","say":"Aotearoa","engine":"inflect","phonemes":"$bad"}]}""")
            }
        }
    }

    @Test
    fun `a bad inflect phoneme drops only its own override at run time`() {
        val json = """{"entries":[
            {"word":"Aotearoa","say":"Ow-tee-a-ro-a","engine":"inflect","phonemes":"ˌaʊT"},
            {"word":"Jandal","say":"Jan-dal"}]}"""
        val entries = PronunciationLexicon.parse(json, lenientPhonemes = true)
        assertEquals(null, entries[0].phonemes)
        PronunciationLexicon.install(entries)
        assertEquals("Ow-tee-a-ro-a is home.", PronunciationLexicon.apply("Aotearoa is home.", Engine.INFLECT))
        assertEquals("Jan-dal", PronunciationLexicon.apply("Jandal", Engine.INFLECT))
        assertEquals(emptyList<PronunciationLexicon.InflectPhonemeSpan>(), PronunciationLexicon.inflectPhonemeSpans("Aotearoa"))
    }

    @Test
    fun `every inflect phoneme symbol is in Inflect's vocabulary and A to Z is refused`() {
        assertTrue(InflectMicroOnnxRunner.isPhonemeSymbol('ɾ'.code))
        assertTrue(InflectMicroOnnxRunner.isPhonemeSymbol('ː'.code))
        assertTrue(InflectMicroOnnxRunner.isPhonemeSymbol('a'.code))
        for (c in 'A'..'Z') assertFalse(InflectMicroOnnxRunner.isPhonemeSymbol(c.code), c.toString())
        assertFalse(InflectMicroOnnxRunner.isPhonemeSymbol(' '.code))
        assertFalse(InflectMicroOnnxRunner.isPhonemeSymbol('\''.code))
        assertFalse(InflectMicroOnnxRunner.isPhonemeSymbol('0'.code))
        assertFalse(KokoroTts.isPhonemeSymbol('\u0000'.code))
    }

    @Test
    fun `phonemizeWithOverrides speaks the override in place of the word, each time it appears`() {
        PronunciationLexicon.install(shipped())
        val calls = mutableListOf<String>()
        val out = InflectMicroTextFrontend.phonemizeWithOverrides("Aotearoa said hi. Aotearoa's here, Aotearoa!", fakePhonemizer(calls))
        assertEquals(3, out.split("ˌaʊteəɾˈoʊə").size - 1)
        assertFalse(calls.any { it.contains("Aotearoa") })
        assertTrue(out.startsWith("ˌaʊteəɾˈoʊə"))
    }

    @Test
    fun `phonemizeWithOverrides without an override is the unchanged path`() {
        PronunciationLexicon.install(shipped())
        val calls = mutableListOf<String>()
        val out = InflectMicroTextFrontend.phonemizeWithOverrides("Welcome home.", fakePhonemizer(calls))
        assertEquals(listOf("Welcome home."), calls)
        assertEquals("<Welcome home.>", out)
    }

    @Test
    fun `phonemizeWithOverrides splices the phrase haere ra and keeps the text around it`() {
        PronunciationLexicon.install(shipped())
        val calls = mutableListOf<String>()
        val out = InflectMicroTextFrontend.phonemizeWithOverrides("Kia ora, haere rā.", fakePhonemizer(calls))
        assertTrue(out.contains("hˌaɪɾɛɾˈɑː"), out)
        assertFalse(calls.any { it.contains("haere") }, calls.toString())
        assertTrue(out.endsWith("."), out)
    }
}
