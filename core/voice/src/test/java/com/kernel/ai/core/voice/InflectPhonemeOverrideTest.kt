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

    /**
     * eSpeak en-us output (eSpeak NG 1.52, `--ipa=3`, zero-width joiners removed) for each input the splice sees. Every
     * word is phonemized alone and inside its sentence, as the app does. An input not recorded fails the test.
     */
    private val recorded: Map<String, String> = mapOf(
        "We had a kōrero about Rangitīkei, and then lunch." to "wiː hæd ɐ kˈɔːɹoʊ ɐbˌaʊt ɹˈændʒɪtˌaɪkaɪ ænd ðˈɛn lˈʌntʃ",
        "kōrero" to "kˈɔːɹoʊ",
        "Rangitīkei" to "ɹˈændʒɪtˌaɪkaɪ",
        "Korero" to "kˈɔːɹoʊ",
        "rangitikei" to "ɹˈændʒɪtˌaɪkaɪ",
        "Welcome to Whangamatā, Sam." to "wˈɛlkʌm tə wˌæŋɡɐmˈɑːɾə sˈæm",
        "Aotearoa is here." to "ˌeɪəɾɛɹˈoʊə ɪz hˈɪɹ",
        "haere rā" to "hˈɛɹ ɹˈɑː",
        "Aotearoa's largest city is Auckland." to "ˌeɪəɾɛɹˈoʊəz lˈɑːɹdʒɪst sˈɪɾi ɪz ˈɔːklənd",
        "AOTEAROA is here." to "ˌeɪəɾɛɹˈoʊə ɪz hˈɪɹ",
        "aotearoa's largest city is Auckland." to "ˌeɪəɾɛɹˈoʊəz lˈɑːɹdʒɪst sˈɪɾi ɪz ˈɔːklənd",
        "Say Aotearoa now." to "sˈeɪ ˌeɪəɾɛɹˈoʊə nˈaʊ",
        "Welcome to Aotearoa, kia ora." to "wˈɛlkʌm tʊ ˌeɪəɾɛɹˈoʊə kˈiə ˈɔːɹə",
        "Kia ora, haere rā, and thanks for asking." to "kˈiə ˈɔːɹə hˈɛɹ ɹˈɑː ænd θˈæŋks fɔːɹ ˈæskɪŋ",
        "Haere rā! See you tomorrow." to "hˈɛɹ ɹˈɑː sˈiː juː təmˈɑːɹoʊ",
        "Haere rā" to "hˈɛɹ ɹˈɑː",
        "Aotearoa's largest city is Auckland." to "ˌeɪəɾɛɹˈoʊəz lˈɑːɹdʒɪst sˈɪɾi ɪz ˈɔːklənd",
        "Aotearoa" to "ˌeɪəɾɛɹˈoʊə",
        "Welcome to Aotearoa, New Zealand." to "wˈɛlkʌm tʊ ˌeɪəɾɛɹˈoʊə nˈuː zˈiːlənd",
        "Haere rā, Sam." to "hˈɛɹ ɹˈɑː sˈæm",
        "\"Aotearoa\" is here." to "ˌeɪəɾɛɹˈoʊə ɪz hˈɪɹ",
        "Aotearoa?" to "ˌeɪəɾɛɹˈoʊə",
        "Aotearoa, New Zealand." to "ˌeɪəɾɛɹˈoʊə nˈuː zˈiːlənd",
        "Kia ora, haere rā, and thanks for asking." to "kˈiə ˈɔːɹə hˈɛɹ ɹˈɑː ænd θˈæŋks fɔːɹ ˈæskɪŋ",
        "Welcome to Aotearoa, kia ora." to "wˈɛlkʌm tʊ ˌeɪəɾɛɹˈoʊə kˈiə ˈɔːɹə",
        "Say Aotearoa now." to "sˈeɪ ˌeɪəɾɛɹˈoʊə nˈaʊ",
        "Say hāngī now." to "sˈeɪ hˈæŋɡi nˈaʊ",
    )

    private fun recordedPhonemizer(calls: MutableList<String>? = null): (String) -> String = { piece ->
        calls?.add(piece)
        checkNotNull(recorded[piece]) { "no recorded eSpeak output for \"$piece\"" }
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
    fun `phonemeword in a sentence is replaced where it sits and the rest of eSpeak's output is kept`() {
        PronunciationLexicon.install(shipped())
        assertEquals(
            "hˌaɪɾɛɾˈɑː sˈiː juː təmˈɑːɹoʊ",
            InflectMicroTextFrontend.phonemizeWithOverrides("Haere rā! See you tomorrow.", recordedPhonemizer()),
        )
        assertEquals(
            "ˌaʊteəɾˈoʊəz lˈɑːɹdʒɪst sˈɪɾi ɪz ˈɔːklənd",
            InflectMicroTextFrontend.phonemizeWithOverrides("Aotearoa's largest city is Auckland.", recordedPhonemizer()),
        )
        assertEquals(
            "wˈɛlkʌm tʊ ˌaʊteəɾˈoʊə nˈuː zˈiːlənd",
            InflectMicroTextFrontend.phonemizeWithOverrides("Welcome to Aotearoa, New Zealand.", recordedPhonemizer()),
        )
        assertEquals(
            "ˌaʊteəɾˈoʊə ɪz hˈɪɹ",
            InflectMicroTextFrontend.phonemizeWithOverrides("\"Aotearoa\" is here.", recordedPhonemizer()),
        )
        assertEquals(
            "hˌaɪɾɛɾˈɑː sˈæm",
            InflectMicroTextFrontend.phonemizeWithOverrides("Haere rā, Sam.", recordedPhonemizer()),
        )
    }

    @Test
    fun `kōrero and Rangitīkei take their round-four phonemes with and without macrons`() {
        PronunciationLexicon.install(shipped())
        assertEquals(
            "wiː hæd ɐ kˈɔɾəɾoʊ ɐbˌaʊt ɹˌʌŋɐtˈɪki ænd ðˈɛn lˈʌntʃ",
            InflectMicroTextFrontend.phonemizeWithOverrides("We had a kōrero about Rangitīkei, and then lunch.", recordedPhonemizer()),
        )
        assertEquals("kˈɔɾəɾoʊ", InflectMicroTextFrontend.phonemizeWithOverrides("Korero", recordedPhonemizer()))
        assertEquals("Rangee-ticky", PronunciationLexicon.apply("rangitikei", Engine.PIPER))
        assertEquals("kōrero", PronunciationLexicon.apply("korero", Engine.INFLECT))
    }

    @Test
    fun `every occurrence in a reply is replaced and the rest of the reply is unchanged`() {
        PronunciationLexicon.install(shipped())
        assertEquals(
            "kˈiə ˈɔːɹə hˌaɪɾɛɾˈɑː ænd θˈæŋks fɔːɹ ˈæskɪŋ",
            InflectMicroTextFrontend.phonemizeWithOverrides("Kia ora, haere rā, and thanks for asking.", recordedPhonemizer()),
        )
        assertEquals(
            "wˈɛlkʌm tʊ ˌaʊteəɾˈoʊə kˈiə ˈɔːɹə",
            InflectMicroTextFrontend.phonemizeWithOverrides("Welcome to Aotearoa, kia ora.", recordedPhonemizer()),
        )
    }

    @Test
    fun `a capitalised word normalises to the entry spelling and gets the override`() {
        PronunciationLexicon.install(shipped())
        assertEquals("Aotearoa is here.", InflectMicroTextFrontend.normalize("AOTEAROA is here.", false))
        assertEquals("Aotearoa's largest city is Auckland.", InflectMicroTextFrontend.normalize("aotearoa's largest city is Auckland.", false))
        assertEquals(
            "ˌaʊteəɾˈoʊə ɪz hˈɪɹ",
            InflectMicroTextFrontend.phonemizeWithOverrides(InflectMicroTextFrontend.normalize("AOTEAROA is here.", false), recordedPhonemizer()),
        )
    }

    @Test
    fun `a word eSpeak does not give in the sentence keeps eSpeak's own sounds`() {
        PronunciationLexicon.install(shipped())
        val sentence = "Aotearoa said"
        val phonemizer: (String) -> String = { piece -> if (piece == sentence) "sˈɛd" else "qqq" }
        assertEquals("sˈɛd", InflectMicroTextFrontend.phonemizeWithOverrides(sentence, phonemizer))
    }

    @Test
    fun `phonemizeWithOverrides without an override is the unchanged path`() {
        // #2274 gave hāngī an Inflect phoneme override; this test is about text with no override, so that entry is left out.
        PronunciationLexicon.install(shipped().filterNot { it.word == "hāngī" && it.engine == PronunciationLexicon.Engine.INFLECT })
        val calls = mutableListOf<String>()
        val out = InflectMicroTextFrontend.phonemizeWithOverrides("Say hāngī now.", recordedPhonemizer(calls))
        assertEquals(listOf("Say hāngī now."), calls)
        assertEquals("sˈeɪ hˈæŋɡi nˈaʊ", out)
    }

    @Test
    fun `an inflect phoneme with a precomposed c cedilla is refused at parse`() {
        assertThrows(IllegalArgumentException::class.java) {
            PronunciationLexicon.parse("""{"entries":[{"word":"Aotearoa","say":"Ow-tee-a-ro-a","engine":"inflect","phonemes":"ˌaʊteəɾˈoʊç"}]}""")
        }
    }
}
