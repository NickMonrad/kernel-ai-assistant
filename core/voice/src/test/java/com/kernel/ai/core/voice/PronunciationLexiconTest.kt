package com.kernel.ai.core.voice

import com.google.gson.annotations.SerializedName
import com.kernel.ai.core.voice.PronunciationLexicon.Accent
import com.kernel.ai.core.voice.PronunciationLexicon.Engine
import com.kernel.ai.core.voice.PronunciationLexicon.Entry
import com.kernel.ai.core.voice.kokoro.KokoroTextFrontend
import com.kernel.ai.core.voice.kokoro.KokoroVoice
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.File
import java.text.Normalizer

class PronunciationLexiconTest {

    @AfterEach
    fun clear() {
        PronunciationLexicon.install(emptyList())
    }

    private fun install(vararg entries: Pair<String, String>) {
        PronunciationLexicon.install(entries.map { (w, s) -> Entry(w, s, verify = false) })
    }

    /** Piper path: [SherpaSpeechText.prepare] applies the lexicon with [Engine.PIPER] and no accent. */
    private fun piper(text: String): String = PronunciationLexicon.apply(text, Engine.PIPER)

    /** Kokoro path with the British accent, as the Emma and Daniel voices use. */
    private fun kokoroGb(text: String): String = PronunciationLexicon.apply(text, Engine.KOKORO, Accent.GB)

    /** Kokoro path with the American accent, as the Heart voice uses. */
    private fun kokoroUs(text: String): String = PronunciationLexicon.apply(text, Engine.KOKORO, Accent.US)

    /** Inflect path (#2685): [InflectMicroTextFrontend.normalize] applies the lexicon with [Engine.INFLECT], no accent. */
    private fun inflect(text: String): String = PronunciationLexicon.apply(text, Engine.INFLECT)

    @Test
    fun `inflect applies untagged and piper entries, and an inflect entry wins over both`() {
        PronunciationLexicon.install(
            listOf(
                Entry("Aotearoa", "Ow-teh-aro-a", verify = false),
                Entry("Petone", "Pih-toe-nee", verify = false, engine = Engine.PIPER),
                Entry("Petone", "Pit-ohn-ee", verify = false, engine = Engine.INFLECT),
                Entry("Taupō", "Toe-paw", verify = false, engine = Engine.PIPER),
                Entry("Taupō", "Tow-po", verify = false),
            ),
        )
        assertEquals("Ow-teh-aro-a is home", inflect("Aotearoa is home"))
        assertEquals("Pit-ohn-ee", inflect("Petone"))
        assertEquals("Toe-paw", inflect("Taupo"))
    }

    @Test
    fun `inflect ignores kokoro entries and accent entries, and never reads phonemes`() {
        PronunciationLexicon.install(
            listOf(
                Entry("Petone", "Pit-oh-nee", verify = false, engine = Engine.KOKORO),
                Entry("Waiheke", "Why-heh-kee", verify = false, accent = Accent.US),
                Entry("Jandal", "Jan-dal", verify = false, engine = Engine.KOKORO, phonemes = "ʤˈændəl"),
            ),
        )
        assertEquals("Petone", inflect("Petone"))
        assertEquals("Waiheke", inflect("Waiheke"))
        assertEquals("Jandal", inflect("Jandal"))
        assertEquals(null, PronunciationLexicon.phonemesFor("Jandal", Engine.INFLECT, null))
        assertEquals(emptyList<PronunciationLexicon.PhonemeRun>(), PronunciationLexicon.phonemeRuns("Jandal", Engine.INFLECT, null))
    }

    @Test
    fun `inflect uses the owner's 30 Dec picks from the shipped lexicon, with and without macrons`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").readText()))
        val inflect = listOf(
            "Kāpiti" to "Kah-pitty", "Kapiti" to "Kah-pitty",
            "whānau" to "Fah-noe", "whanau" to "Fah-noe",
            "Te Anau" to "tee ah-no", "te anau" to "tee ah-no",
            "Whakatāne" to "Fukka-ta-nay", "Whakatane" to "Fukka-ta-nay",
            "Pāpāmoa" to "Pappa-moa", "Papamoa" to "Pappa-moa",
            "Rangiora" to "Rung-ee-ora",
            "Rotorua" to "Ro-toe-roo-ah",
            "tamariki" to "tummer-ree-kee",
            "Whangamatā" to "Fung-a-muh-tah", "Whangamata" to "Fung-a-muh-tah",
            "Whangaparāoa" to "Fung-a-puh-rowa", "Whangaparaoa" to "Fung-a-puh-rowa",
            "Whitianga" to "Fitty-ung-ah",
        )
        for ((written, said) in inflect) {
            assertEquals(said, PronunciationLexicon.apply(written, Engine.INFLECT), written)
        }
        // Mōrena and marae already reach Inflect with the owner's spelling, so they have no inflect entry.
        assertEquals("maw-reh-nuh", PronunciationLexicon.apply("Mōrena", Engine.INFLECT))
        assertEquals("muh-ry", PronunciationLexicon.apply("marae", Engine.INFLECT))
        // Phrases: the owner's words inside a longer phrase.
        assertEquals("Para-puh-ram Beach", PronunciationLexicon.apply("Paraparaumu Beach", Engine.INFLECT))
        assertEquals("Kah-pitty Coast", PronunciationLexicon.apply("Kāpiti Coast", Engine.INFLECT))
        assertEquals("Fukka-ta-nay Heads", PronunciationLexicon.apply("Whakatāne Heads", Engine.INFLECT))
        assertEquals("Welcome to tee ah-no.", PronunciationLexicon.apply("Welcome to Te Anau.", Engine.INFLECT))
        assertEquals("uh-tuh mah-dih-eh", PronunciationLexicon.apply("ata mārie", Engine.INFLECT))
    }

    @Test
    fun `round-two owner picks for Inflect tautoko and Heart us entries leave Piper and Emma unchanged`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").readText()))
        assertEquals("toh-taw-koh", PronunciationLexicon.apply("tautoko", Engine.INFLECT))
        assertEquals("toe-tor-kor", PronunciationLexicon.apply("tautoko", Engine.PIPER))
        assertEquals("Pappa-moa", PronunciationLexicon.apply("Pāpāmoa", Engine.KOKORO, Accent.US))
        assertEquals("Pappa-moa", PronunciationLexicon.apply("Papamoa", Engine.KOKORO, Accent.US))
        assertEquals("Papper-moa", PronunciationLexicon.apply("Pāpāmoa", Engine.KOKORO, Accent.GB))
        assertEquals("Papper-moa", PronunciationLexicon.apply("Pāpāmoa", Engine.PIPER))
        assertEquals("Fung-a-puh-rowa", PronunciationLexicon.apply("Whangaparāoa", Engine.KOKORO, Accent.US))
        assertEquals("Whangaparāoa", PronunciationLexicon.apply("Whangaparāoa", Engine.KOKORO, Accent.GB))
        assertEquals("Whangaparāoa", PronunciationLexicon.apply("Whangaparāoa", Engine.PIPER))
        assertEquals("Fitty-ung-ah", PronunciationLexicon.apply("Whitianga", Engine.KOKORO, Accent.US))
        assertEquals("Whitianga", PronunciationLexicon.apply("Whitianga", Engine.KOKORO, Accent.GB))
        assertEquals("Fung-a-puh-rowa", PronunciationLexicon.apply("Whangaparāoa", Engine.INFLECT))
    }

    @Test
    fun `the inflect picks leave piper and kokoro unchanged`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").readText()))
        assertEquals("Car-pity", PronunciationLexicon.apply("Kāpiti", Engine.PIPER))
        assertEquals("tah-mah-ree-kee", PronunciationLexicon.apply("tamariki", Engine.PIPER))
        assertEquals("Fukka-tarn-ee", PronunciationLexicon.apply("Whakatāne", Engine.PIPER))
        assertEquals("Fukka-ta-nay", PronunciationLexicon.apply("Whakatāne", Engine.KOKORO, Accent.US))
        assertEquals("Whitianga", PronunciationLexicon.apply("Whitianga", Engine.PIPER))
        assertEquals("Whitianga", PronunciationLexicon.apply("Whitianga", Engine.KOKORO, Accent.GB))
    }

    @Test
    fun `inflect keeps the whole-word and macron rules`() {
        PronunciationLexicon.install(listOf(Entry("whānau", "fah-now", verify = false)))
        assertEquals("fah-now, all of you", inflect("Whanau, all of you"))
        assertEquals("whanaus", inflect("whanaus"))
        assertEquals("Te fah-now", inflect("Te whānau"))
    }

    @Test
    fun `inflect and piper engine entries and accent rules are checked when the file parses`() {
        val entries = PronunciationLexicon.parse(
            """{"entries":[{"word":"Petone","say":"Pit-ohn-ee","engine":"inflect"}]}""",
        )
        assertEquals(listOf(Entry("Petone", "Pit-ohn-ee", verify = false, engine = Engine.INFLECT)), entries)
        assertThrows(IllegalArgumentException::class.java) {
            PronunciationLexicon.parse("""{"entries":[{"word":"Petone","say":"x","engine":"inflect","accent":"gb"}]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PronunciationLexicon.parse("""{"entries":[{"word":"Jandal","say":"x","engine":"inflect","phonemes":"ʤˈæQdəl"}]}""")
        }
    }

    @Test
    fun `parses word, say and verify and defaults verify to false`() {
        val entries = PronunciationLexicon.parse(
            """{"entries":[{"word":"Petone","say":"Pih-toe-nee"},{"word":"Taupō","say":"Toe-paw","verify":true}]}""",
        )
        assertEquals(
            listOf(
                Entry("Petone", "Pih-toe-nee", verify = false),
                Entry("Taupō", "Toe-paw", verify = true),
            ),
            entries,
        )
    }

    @Test
    fun `parses optional engine and accent, and files without them still load with both`() {
        val entries = PronunciationLexicon.parse(
            """{"entries":[
                {"word":"Petone","say":"Pih-toe-nee","engine":"piper"},
                {"word":"Petone","say":"Pit-oh-nee","engine":"kokoro"},
                {"word":"schedule","say":"Skej-ewel","accent":"us"},
                {"word":"Waiheke","say":"Why-heh-kee","verify":false}
            ]}""",
        )
        assertEquals(
            listOf(
                Entry("Petone", "Pih-toe-nee", verify = false, engine = Engine.PIPER),
                Entry("Petone", "Pit-oh-nee", verify = false, engine = Engine.KOKORO),
                Entry("schedule", "Skej-ewel", verify = false, accent = Accent.US),
                Entry("Waiheke", "Why-heh-kee", verify = false),
            ),
            entries,
        )
    }

    @Test
    fun `unknown engine or accent value rejects the file`() {
        assertThrows(IllegalArgumentException::class.java) {
            PronunciationLexicon.parse("""{"entries":[{"word":"Petone","say":"Pih-toe-nee","engine":"cori"}]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PronunciationLexicon.parse("""{"entries":[{"word":"schedule","say":"Skej-ewel","accent":"au"}]}""")
        }
    }

    @Test
    fun `piper entry with an accent rejects the file`() {
        assertThrows(IllegalArgumentException::class.java) {
            PronunciationLexicon.parse(
                """{"entries":[{"word":"schedule","say":"Shed-yool","engine":"piper","accent":"gb"}]}""",
            )
        }
    }

    @Test
    fun `entry without say is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            PronunciationLexicon.parse("""{"entries":[{"word":"Petone"}]}""")
        }
    }

    @Test
    fun `raw entry fields keep their JSON names, so R8 renaming cannot drop them`() {
        // Gson reads RawEntry by reflection; the keep rule stops renaming, @SerializedName keeps the JSON keys.
        val raw = Class.forName("com.kernel.ai.core.voice.PronunciationLexicon\$RawEntry")
        val jsonNames = raw.declaredFields
            .filterNot { it.isSynthetic }
            .associate { it.name to it.getAnnotation(SerializedName::class.java)?.value }
        assertEquals(
            mapOf(
                "word" to "word",
                "say" to "say",
                "verify" to "verify",
                "engine" to "engine",
                "accent" to "accent",
                "phonemes" to "phonemes",
            ),
            jsonNames,
        )
    }

    @Test
    fun `engine field limits an entry to its engine`() {
        PronunciationLexicon.install(
            listOf(
                Entry("Petone", "Pih-toe-nee", verify = false, engine = Engine.PIPER),
                Entry("Petone", "Pit-oh-nee", verify = false, engine = Engine.KOKORO),
            ),
        )
        assertEquals("Pih-toe-nee", piper("Petone"))
        assertEquals("Pit-oh-nee", PronunciationLexicon.apply("Petone", Engine.KOKORO, Accent.GB))
        assertEquals("Pit-oh-nee", PronunciationLexicon.apply("Petone", Engine.KOKORO, Accent.US))
    }

    @Test
    fun `accent field limits a Kokoro entry to its accent and never reaches Piper`() {
        PronunciationLexicon.install(
            listOf(
                Entry("schedule", "Shed-yool", verify = false, accent = Accent.GB),
                Entry("schedule", "Skej-ewel", verify = false, accent = Accent.US),
            ),
        )
        assertEquals("Shed-yool", PronunciationLexicon.apply("schedule", Engine.KOKORO, Accent.GB))
        assertEquals("Skej-ewel", PronunciationLexicon.apply("schedule", Engine.KOKORO, Accent.US))
        assertEquals("schedule", PronunciationLexicon.apply("schedule", Engine.KOKORO, null))
        assertEquals("schedule", piper("schedule"))
    }

    @Test
    fun `untagged entry applies to every engine and accent`() {
        install("Waiheke" to "Why-heh-kee")
        assertEquals("Why-heh-kee", piper("Waiheke"))
        assertEquals("Why-heh-kee", PronunciationLexicon.apply("Waiheke", Engine.KOKORO, Accent.GB))
        assertEquals("Why-heh-kee", PronunciationLexicon.apply("Waiheke", Engine.KOKORO, Accent.US))
        assertEquals("Why-heh-kee", PronunciationLexicon.apply("Waiheke", Engine.KOKORO, null))
    }

    @Test
    fun `an engine or accent entry wins over an untagged entry for the same word, in either file order`() {
        val untagged = Entry("Petone", "Untagged", verify = false)
        val piperOnly = Entry("Petone", "Piper", verify = false, engine = Engine.PIPER)
        val gbOnly = Entry("Petone", "Gb", verify = false, accent = Accent.GB)
        PronunciationLexicon.install(listOf(untagged, piperOnly, gbOnly))
        assertEquals("Piper", piper("Petone"))
        assertEquals("Gb", PronunciationLexicon.apply("Petone", Engine.KOKORO, Accent.GB))
        assertEquals("Untagged", PronunciationLexicon.apply("Petone", Engine.KOKORO, Accent.US))
        PronunciationLexicon.install(listOf(gbOnly, piperOnly, untagged))
        assertEquals("Piper", piper("Petone"))
        assertEquals("Gb", PronunciationLexicon.apply("Petone", Engine.KOKORO, Accent.GB))
    }

    @Test
    fun `accent entry beats engine entry for the same word even when listed after it`() {
        PronunciationLexicon.install(
            listOf(
                Entry("Petone", "Kokoro", verify = false, engine = Engine.KOKORO),
                Entry("Petone", "Heart", verify = false, accent = Accent.US),
            ),
        )
        assertEquals("Heart", PronunciationLexicon.apply("Petone", Engine.KOKORO, Accent.US))
        assertEquals("Kokoro", PronunciationLexicon.apply("Petone", Engine.KOKORO, Accent.GB))
        assertEquals("Petone", piper("Petone"))
    }

    @Test
    fun `Kokoro voices take the accent of their locale`() {
        KokoroVoice.values().forEach { voice ->
            val expected = if (voice == KokoroVoice.HEART) Accent.US else Accent.GB
            assertEquals(expected, KokoroTextFrontend.accentOf(voice.locale), voice.name)
        }
        assertEquals(null, KokoroTextFrontend.accentOf("en-au"))
    }

    @Test
    fun `Kokoro phonemizer input uses the entry for the voice's accent`() {
        PronunciationLexicon.install(
            listOf(
                Entry("schedule", "Shed-yool", verify = false, accent = Accent.GB),
                Entry("schedule", "Skej-ewel", verify = false, accent = Accent.US),
            ),
        )
        assertEquals("Shed yool", KokoroTextFrontend.phonemizerInput("schedule", "en-gb", false))
        assertEquals("Skej ewel", KokoroTextFrontend.phonemizerInput("schedule", "en-us", false))
    }

    @Test
    fun `replaces the whole word and keeps surrounding punctuation`() {
        install("Petone" to "Pih-toe-nee")
        assertEquals("Pih-toe-nee, Lower Hutt.", piper("Petone, Lower Hutt."))
        assertEquals("Pih-toe-nee's station?", piper("Petone's station?"))
    }

    @Test
    fun `matching is case insensitive`() {
        install("Petone" to "Pih-toe-nee")
        assertEquals("Pih-toe-nee", piper("petone"))
        assertEquals("Pih-toe-nee", piper("PETONE"))
    }

    @Test
    fun `macrons fold both ways and NFD input matches`() {
        install("Taupō" to "Toe-paw")
        assertEquals("Toe-paw", piper("Taupō"))
        assertEquals("Toe-paw", piper("Taupo"))
        assertEquals("Toe-paw", piper("TAUPO"))
        assertEquals("Toe-paw", piper("Tau\u0304po"))
        assertEquals("Toe-paw", piper("Tau\u0304po".uppercase()))
    }

    @Test
    fun `macron-less entry matches macron input`() {
        install("Taupo" to "Toe-paw")
        assertEquals("Toe-paw", piper("Taupō"))
    }

    @Test
    fun `NFD output keeps surrounding text in NFC`() {
        install("Taupo" to "Toe-paw")
        assertEquals("to Toe-paw.", piper("to Tau\u0304po."))
    }

    @Test
    fun `does not match inside a longer word, including after a macron`() {
        install("Petone" to "Pih-toe-nee", "Ōtaki" to "Oh-tah-kee")
        assertEquals("Petonei", piper("Petonei"))
        assertEquals("xŌtaki", piper("xŌtaki"))
        assertEquals("Oh-tah-kee", piper("Ōtaki"))
    }

    @Test
    fun `multi-word entry matches as one unit`() {
        install("Te Awamutu" to "Tay ah-wah-moo-too")
        assertEquals("Tay ah-wah-moo-too is north.", piper("Te Awamutu is north."))
        assertEquals("Tay ah-wah-moo-too", piper("te awamutu"))
    }

    @Test
    fun `multi-word entry matches across any whitespace between its words`() {
        install("Te Awamutu" to "Tay ah-wah-moo-too", "Lower Hutt" to "Lower Hut-uh")
        assertEquals("Tay ah-wah-moo-too is north.", piper("Te  Awamutu is north."))
        assertEquals("Off at Lower Hut-uh.", piper("Off at Lower\nHutt."))
        assertEquals("Lower Hut-uh", piper("lower\t\u00A0hutt"))
    }

    @Test
    fun `longer entry wins over a shorter entry that starts the same way`() {
        install("Hutt" to "Hut", "Lower Hutt" to "Lower Hut-uh")
        assertEquals("Lower Hut-uh and Hut", piper("Lower Hutt and Hutt"))
    }

    @Test
    fun `replacements are not re-scanned, so one entry cannot trigger another`() {
        install("Petone" to "Taupō", "Taupō" to "Toe-paw")
        assertEquals("Taupō", piper("Petone"))
    }

    @Test
    fun `empty lexicon leaves text unchanged`() {
        PronunciationLexicon.install(emptyList())
        assertEquals("Petone", piper("Petone"))
    }

    @Test
    fun `shipped asset parses and contains the Petone entries for each engine`() {
        // Unit tests run with the module directory as the working directory.
        val json = File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").readText()
        val petone = PronunciationLexicon.parse(json).filter { it.word == "Petone" }
        assertEquals(
            listOf(Engine.PIPER, Engine.KOKORO),
            petone.map { it.engine },
        )
        assertEquals(listOf("Pih-toe-nee", "Pit-oh-nee"), petone.map { it.say })
        assertEquals(listOf(false, false), petone.map { it.verify })
    }

    @Test
    fun `shipped asset matches both Whanganui and Wanganui spellings`() {
        val json = File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").readText()
        PronunciationLexicon.install(PronunciationLexicon.parse(json))
        assertEquals("Wonga-noo-ee", piper("Whanganui"))
        assertEquals("Wonga-noo-ee", piper("Wanganui"))
    }

    @Test
    fun `shipped asset respells Jandal so Cori says JAN-dl wherever it is spoken`() {
        val json = File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").readText()
        PronunciationLexicon.install(PronunciationLexicon.parse(json))
        assertEquals("Hey Jandle, add milk.", SherpaSpeechText.prepare("Hey Jandal, add milk."))
        assertEquals("Jandle's reply: two Jandles.", SherpaSpeechText.prepare("jandal's reply: two jandals."))
    }

    @Test
    fun `shipped asset respells Kia ora as Kee-ora in any case and inside sentences`() {
        val json = File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").readText()
        PronunciationLexicon.install(PronunciationLexicon.parse(json))
        assertEquals("Kee-ora, I'm Jandle.", SherpaSpeechText.prepare("Kia ora, I'm Jandal."))
        assertEquals("Well, Kee-ora to you!", SherpaSpeechText.prepare("Well, kia ora to you!"))
        assertEquals("Kee-ora.", SherpaSpeechText.prepare("KIA ORA"))
        // Speech prep turns a line break into a sentence break first, so the lexicon-level test covers \n.
        assertEquals("Kee-ora, mate.", SherpaSpeechText.prepare("Kia  ora, mate."))
        assertEquals("Kee-ora!", SherpaSpeechText.prepare("Kiaora!"))
    }

    @Test
    fun `Kia ora inside a longer word or phrase is left alone`() {
        val json = File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").readText()
        PronunciationLexicon.install(PronunciationLexicon.parse(json))
        assertEquals("Kia orana.", SherpaSpeechText.prepare("Kia orana."))
        assertEquals("Akia ora.", SherpaSpeechText.prepare("Akia ora."))
    }

    @Test
    fun `shipped asset respells mahi as ma-hee in any case, with a macron, and inside a sentence`() {
        val json = File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").readText()
        PronunciationLexicon.install(PronunciationLexicon.parse(json))
        assertEquals("ma-hee", piper("mahi"))
        assertEquals("ma-hee", piper("Mahi"))
        assertEquals("ma-hee", piper("MAHI"))
        assertEquals("ma-hee", piper("Māhi"))
        assertEquals("Ka pai tō ma-hee.", SherpaSpeechText.prepare("Ka pai tō mahi."))
    }

    @Test
    fun `mahi is respelled only as a whole word`() {
        val json = File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").readText()
        PronunciationLexicon.install(PronunciationLexicon.parse(json))
        assertEquals("mahimahi", piper("mahimahi"))
        assertEquals("omahi", piper("omahi"))
        assertEquals("mahis", piper("mahis"))
        assertEquals("mahi2", piper("mahi2"))
    }

    @Test
    fun `Sherpa speech preparation applies the lexicon before number handling`() {
        install("Petone" to "Pih-toe-nee")
        assertEquals(
            "Pih-toe-nee is twelve minutes away.",
            SherpaSpeechText.prepare("Petone is 12 minutes away."),
        )
    }

    /**
     * Owner picks by ear for Kokoro Emma (en-gb), 2026-11-29 (#2193), updated in rounds 5-6: the written form and
     * the respelling the voice reads. Heart (en-us) differs for some of these; see [roundSixRespellings].
     */
    private val ownerPicks = listOf(
        "Aotearoa" to "Ow-tee-a-ro-a",
        "Coromandel" to "Corra-mandul",
        "Hāwera" to "Hah-wer-a",
        "Hokitika" to "Hocky-ticka",
        "Jandal" to "Jandle",
        "Kaikōura" to "Kye-kora",
        "Kaitaia" to "Kye-tie-a",
        "Kāpiti" to "Car-pity",
        "Kerikeri" to "Kerry-kerry",
        "Kia ora" to "Kee-ora",
        "mahi" to "ma-hee",
        "Manawatū" to "Manna-wa-too",
        "Mangawhai" to "Mong-a-wye",
        "Māori" to "Mao-ree",
        "Matamata" to "Mat-a-mat-a",
        "Mataura" to "Mah-tow-rah",
        "Mount Maunganui" to "Mount Mong-a-noo-ee",
        "Ngāruawāhia" to "Nah-roo-wah-hee-ah",
        "Ōamaru" to "Oh-a-ma-roo",
        "Ohakune" to "Oh-ah-koo-nee",
        "Ōhope" to "Oh-hoe-pee",
        "Ōpōtiki" to "Oh-puh-ticky",
        "Ōtaki" to "Oh-tacky",
        "Ōtautahi" to "Oh-toe-ta-hee",
        "Paekākāriki" to "Pie-ka-ka-ree-kee",
        "Pāpāmoa" to "Papper-moa",
        "Paraparaumu" to "Para-puh-ram",
        "Petone" to "Pit-oh-nee",
        "Porirua" to "Pory-roo-ah",
        "Pūkekohe" to "Pooky-co-hee",
        "Rangiora" to "Rangee-ora",
        "Rangitīkei" to "Rangee-ticky",
        "Remutaka" to "Reh-moo-ta-ka",
        "Rotorua" to "Roe-tuh-rua",
        "Ruapehu" to "Rua-pay-hoo",
        "Taihape" to "Tie-happy",
        "Tāmaki Makaurau" to "Tah-ma-kee mah-ka-row",
        "Taranaki" to "Tarra-nacky",
        "Taumarunui" to "Tamra-nwee",
        "Taupō" to "Tau-po",
        "Tauranga" to "Tau-ronga",
        "Te Awamutu" to "Tee Ah-wah-moo-too",
        "Te Papa" to "Tee Pah-pah",
        "Te Puke" to "Tee Pu-key",
        "Tokoroa" to "Toe-kah-row-ah",
        "Tongariro" to "Tong-a-ree-roe",
        "Tūrangi" to "Too-rangi",
        "Waiheke" to "Why-heh-kee",
        "Waikato" to "Why-ka-toe",
        "Waiouru" to "Why-oo-roo",
        "Waipukurau" to "Why-pook-a-rao",
        "Wairoa" to "Why-row-a",
        "Waitākere" to "Why-tak-a-ree",
        "Waitaki" to "Why-tacky",
        "Whakarewarewa" to "Fah-ka-ray-wah-ray-wah",
        "Whakatāne" to "Fukka-tarn-ay",
        "whānau" to "Far-noe",
        "Whanganui" to "Wonga-noo-ee",
        "Whangārei" to "Fong-a-ray",
    )

    /**
     * The ten names whose respelling changed for Kokoro (#2193, #2226). Piper (Cori) keeps the 2026-11-14 spelling, so
     * each has a `piper` entry with the old say and a `kokoro` entry with the pick above.
     */
    private val pipedSplit = mapOf(
        "Matamata" to "Mah-tah-mah-tah",
        "Petone" to "Pih-toe-nee",
        "Porirua" to "Pore-ee-roo-uh",
        "Pūkekohe" to "Pook-ee-koh-ee",
        "Taumarunui" to "Toe-mah-ruh-noo-ee",
        "Taupō" to "Toe-paw",
        "Tauranga" to "Toe-rung-ah",
        "Te Awamutu" to "Tee Ah-wa-moo-too",
        "Waikato" to "Why-kat-o",
        "Whakatāne" to "Fukka-tarn-ee",
    )

    private fun shippedAsset(): String = File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").readText()

    private fun withoutMacrons(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}"), "")

    @Test
    fun `shipped asset respells every owner-picked place name for Kokoro, with and without macrons`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        ownerPicks.filterNot { (word, _) -> hasOwnerPhonemes(word, Accent.GB) }.forEach { (word, say) ->
            assertEquals(say, kokoroGb(word), "written: $word")
            assertEquals(say, kokoroGb(withoutMacrons(word)), "without macrons: $word")
        }
    }

    @Test
    fun `shipped asset gives Piper every owner pick, and the old respelling for the ten split names`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        ownerPicks.forEach { (word, say) ->
            val expected = pipedSplit[word] ?: say
            assertEquals(expected, piper(word), "written: $word")
            assertEquals(expected, piper(withoutMacrons(word)), "without macrons: $word")
        }
    }

    @Test
    fun `only per-voice and per-accent respellings have several entries, each with its own engine and accent`() {
        val entries = PronunciationLexicon.parse(shippedAsset())
        val several = entries.groupBy { it.word }.filterValues { it.size > 1 }
        assertEquals(
            pipedSplit.keys + setOf(
                "Aotearoa", "Whangamatā", "Rangitīkei", "Ruapehu", "Kāpiti", "Pāpāmoa", "Rangiora", "Whangaparāoa", "Whitianga", "Jandal", "Jandals", "Rotorua", "Tokoroa", "whānau", "tēnā", "koe", "katoa", "koutou",
                // #2274 round-2 picks: Piper and Kokoro entries for the same word.
                "mōrena", "haere", "mai", "nau", "puku", "mā", "wā", "hāngī", "hapū",
                // #2274 round-3 to round-6 picks and the #2498 phrase entries: Piper and Kokoro entries for one word.
                "tēnā kōrua", "tēnā koutou", "ata mārie", "pō mārie", "ka kite anō", "haere rā", "e noho rā", "ka pai",
                "mā te wā", "kia kaha", "kaitiaki", "whenua", "tamariki", "kōrero", "tautoko", "waiata", "haka", "marae",
                "iwi", "tapu", "koha", "kaupapa",
                // #2558: Piper and Kokoro entries for the Te Anau phrase.
                "te anau",
                // #2274: an untagged entry and the built-in voice's own entry for Kia ora.
                "Kia ora", "Kiaora",
            ),
            several.keys,
        )
        several.forEach { (word, group) ->
            assertEquals(group.size, group.map { it.engine to it.accent }.toSet().size, word)
        }
    }

    @Test
    fun `shipped asset marks every owner pick verify false`() {
        val entries = PronunciationLexicon.parse(shippedAsset())
        ownerPicks.forEach { (word, _) ->
            val picks = entries.filter { it.word == word }
            assertEquals(true, picks.isNotEmpty(), "entry: $word")
            picks.forEach { assertEquals(false, it.verify, "verify: $word") }
        }
    }

    @Test
    fun `shipped asset matches multi-word names as whole phrases in sentences`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals(
            "Off to Mount Mong-a-noo-ee, then Tee Pah-pah.",
            piper("Off to Mount Maunganui, then Te Papa."),
        )
        assertEquals("Tee Pu-key", piper("Te\u00A0Puke"))
        assertEquals("Tah-ma-kee mah-ka-row", piper("tamaki  makaurau"))
        assertEquals("Te Pukeko", piper("Te Pukeko"))
    }

    @Test
    fun `shipped asset respells the ten split names differently for Piper and Kokoro`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("Mah-tah-mah-tah, Tee Ah-wa-moo-too.", piper("Matamata, Te Awamutu."))
        assertEquals("Mat-a-mat-a, Tee Ah-wah-moo-too.", kokoroGb("Matamata, Te Awamutu."))
        assertEquals("Why-kat-o, Pih-toe-nee.", piper("Waikato, Petone."))
        assertEquals("Why-ka-toe, Pit-oh-nee.", kokoroGb("Waikato, Petone."))
    }

    private data class Respelling(val word: String, val piper: String, val gb: String, val us: String)

    /**
     * Rounds 5-6 (#2193): the respelling of each changed name on the Piper path, Kokoro gb (Emma) and Kokoro us
     * (Heart). A name with no us entry says the same for gb and us.
     */
    private val roundSixRespellings = listOf(
        Respelling("Hokitika", piper = "Hocky-ticka", gb = "Hocky-ticka", us = "Hocky-ticka"),
        Respelling("Ruapehu", piper = "Rua-pay-hoo", gb = "Rua-pay-hoo", us = "Roo-a-pay-hoo"),
        Respelling("Aotearoa", piper = "Ow-tee-a-ro-a", gb = "Ow-tee-a-ro-a", us = "Ow-tee-a-ro-wa"),
        // Heart's us is a round-8 phoneme override: the text keeps the written word for phonemis to locate.
        Respelling("Rotorua", piper = "Roe-tuh-rua", gb = "Roe-tuh-rua", us = "Rotorua"),
        Respelling("Matamata", piper = "Mah-tah-mah-tah", gb = "Mat-a-mat-a", us = "Matta-matta"),
        Respelling("Invercargill", piper = "Invercargill", gb = "Invercargill", us = "Inver car gill"),
        Respelling("Kāpiti", piper = "Car-pity", gb = "Car-pity", us = "Kah-pitty"),
        Respelling("Whakatāne", piper = "Fukka-tarn-ee", gb = "Fukka-tarn-ay", us = "Fukka-ta-nay"),
    )

    @Test
    fun `shipped asset respells each round-six name on the Piper path and for Kokoro gb and us, macrons or not`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        roundSixRespellings.forEach { r ->
            for (written in listOf(r.word, withoutMacrons(r.word))) {
                assertEquals(r.piper, piper(written), "Piper: $written")
                assertEquals(r.gb, kokoroGb(written), "Kokoro gb: $written")
                assertEquals(r.us, kokoroUs(written), "Kokoro us: $written")
            }
        }
    }

    @Test
    fun `Heart keeps the Emma respelling for every owner pick that has no us override`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        val usOverrides = roundSixRespellings.filter { it.us != it.gb }.map { it.word }.toSet()
        // #2685 round 2: Heart's own spellings for Pāpāmoa (and the two names with no Emma pick) are us overrides too.
        val round2HeartOverrides = setOf("Pāpāmoa", "Whangaparāoa", "Whitianga")
        ownerPicks.filterNot { (word, _) -> word in usOverrides || word in round2HeartOverrides || hasOwnerPhonemes(word, Accent.US) }
            .forEach { (word, say) ->
            assertEquals(say, kokoroUs(word), "Heart: $word")
        }
    }

    /** #2226: a Kokoro phoneme override. The word stays in the text; Kokoro splices phonemes over its span. */
    private fun phonemeEntry(word: String, say: String, phonemes: String, accent: Accent? = null) =
        Entry(word, say, verify = false, accent = accent, phonemes = phonemes)

    @Test
    fun `parses phonemes and keeps the accent with them`() {
        val entry = PronunciationLexicon.parse(
            """{"entries":[{"word":"Jandal","say":"Jandle","phonemes":"ʤˈændəl","accent":"us"}]}""",
        ).single()
        assertEquals("ʤˈændəl", entry.phonemes)
        assertEquals(Accent.US, entry.accent)
    }

    @Test
    fun `an entry without phonemes parses with phonemes null`() {
        val entry = PronunciationLexicon.parse("""{"entries":[{"word":"Petone","say":"Pih-toe-nee"}]}""").single()
        assertEquals(null, entry.phonemes)
    }

    @Test
    fun `phonemes with engine piper reject the file`() {
        assertThrows(IllegalArgumentException::class.java) {
            PronunciationLexicon.parse(
                """{"entries":[{"word":"Jandal","say":"Jandle","phonemes":"ʤˈændəl","engine":"piper"}]}""",
            )
        }
    }

    @Test
    fun `phonemes outside the Kokoro vocabulary reject the file`() {
        // U+025D (ɝ) is not in the Kokoro vocabulary.
        assertThrows(IllegalArgumentException::class.java) {
            PronunciationLexicon.parse("""{"entries":[{"word":"Jandal","say":"Jandle","phonemes":"ʤˈændəɝ"}]}""")
        }
    }

    @Test
    fun `phonemes must be non-blank and have one token for each word`() {
        val bad = listOf(
            """{"entries":[{"word":"Jandal","say":"Jandle","phonemes":"  "}]}""",
            """{"entries":[{"word":"Jandal","say":"Jandle","phonemes":"ʤˈænd əl"}]}""",
            """{"entries":[{"word":"Te Awamutu","say":"Tee Ah","phonemes":"tˈi"}]}""",
            """{"entries":[{"word":"tēnā koutou","say":"te-nah koh-toh","phonemes":"tˈenɑː"}]}""",
            """{"entries":[{"word":"tēnā koutou","say":"te-nah koh-toh","phonemes":"tˈenɑː kˌOtˈO kˈO"}]}""",
        )
        bad.forEach { json ->
            assertThrows(IllegalArgumentException::class.java) { PronunciationLexicon.parse(json) }
        }
    }

    @Test
    fun `a phrase takes one phoneme token for each of its words, kept in order with single spaces`() {
        val entry = PronunciationLexicon.parse(
            """{"entries":[{"word":"tēnā  koutou","say":"te-nah koh-toh","phonemes":"tˈenɑː   kˌOtˈO","accent":"us"}]}""",
        ).single()
        assertEquals("tˈenɑː kˌOtˈO", entry.phonemes)
    }

    @Test
    fun `a phoneme override with punctuation, a combining tilde or an arrow rejects the file`() {
        listOf("ʤˈændəl.", "ʤˈændəl\u0303", "ʤˈændəl\u2193").forEach { phonemes ->
            assertThrows(IllegalArgumentException::class.java) {
                PronunciationLexicon.parse("""{"entries":[{"word":"Jandal","say":"Jandle","phonemes":"$phonemes"}]}""")
            }
        }
    }

    @Test
    fun `a phoneme override word must be one token of letters, marks and digits`() {
        listOf("Jan-dal", "Jandal's", "Jandal/s").forEach { word ->
            assertThrows(IllegalArgumentException::class.java) {
                PronunciationLexicon.parse("""{"entries":[{"word":"$word","say":"Jandle","phonemes":"ʤˈændəl"}]}""")
            }
        }
    }

    @Test
    fun `an untagged phoneme override is Kokoro only, and its say still applies to Piper`() {
        PronunciationLexicon.install(listOf(phonemeEntry("Jandal", "Jandle", "ʤˈændəl")))
        assertEquals("Jandle", piper("Jandal"))
        assertEquals("Jandal", kokoroUs("Jandal"))
        assertEquals("Jandal", kokoroGb("Jandal"))
        assertEquals("ʤˈændəl", PronunciationLexicon.phonemesFor("jandal", Engine.KOKORO, Accent.US))
        assertEquals("ʤˈændəl", PronunciationLexicon.phonemesFor("JANDAL", Engine.KOKORO, Accent.GB))
        assertEquals(null, PronunciationLexicon.phonemesFor("Jandal", Engine.PIPER, null))
    }

    @Test
    fun `an accent phoneme override applies to its accent only and never reaches Piper`() {
        PronunciationLexicon.install(listOf(phonemeEntry("Jandal", "Heart", "ʤˈændəl", accent = Accent.US)))
        assertEquals("ʤˈændəl", PronunciationLexicon.phonemesFor("Jandal", Engine.KOKORO, Accent.US))
        assertEquals(null, PronunciationLexicon.phonemesFor("Jandal", Engine.KOKORO, Accent.GB))
        assertEquals("Jandal", kokoroGb("Jandal"))
        assertEquals("Jandal", piper("Jandal"))
    }

    @Test
    fun `an accent phoneme override beats an untagged say for its accent only`() {
        PronunciationLexicon.install(
            listOf(
                Entry("Jandal", "Jandle", verify = false),
                phonemeEntry("Jandal", "Heart", "ʤˈændəl", accent = Accent.US),
            ),
        )
        assertEquals("Jandal", kokoroUs("Jandal"))
        assertEquals("Jandle", kokoroGb("Jandal"))
        assertEquals(null, PronunciationLexicon.phonemesFor("Jandal", Engine.KOKORO, Accent.GB))
        assertEquals("Jandle", piper("Jandal"))
    }

    @Test
    fun `an accent say beats an untagged phoneme override for its accent`() {
        PronunciationLexicon.install(
            listOf(
                phonemeEntry("Jandal", "Jandle", "ʤˈændəl"),
                Entry("Jandal", "Heart", verify = false, accent = Accent.US),
            ),
        )
        assertEquals("Heart", kokoroUs("Jandal"))
        assertEquals(null, PronunciationLexicon.phonemesFor("Jandal", Engine.KOKORO, Accent.US))
        assertEquals("ʤˈændəl", PronunciationLexicon.phonemesFor("Jandal", Engine.KOKORO, Accent.GB))
    }

    @Test
    fun `an untagged phoneme override does not outrank a piper entry for the same word`() {
        PronunciationLexicon.install(
            listOf(
                phonemeEntry("Jandal", "Jandle", "ʤˈændəl"),
                Entry("Jandal", "Jandal-piper", verify = false, engine = Engine.PIPER),
            ),
        )
        assertEquals("Jandal-piper", piper("Jandal"))
    }

    @Test
    fun `a phoneme word stays in the text mid-sentence, with punctuation or a possessive, and the plural is separate`() {
        PronunciationLexicon.install(
            listOf(
                phonemeEntry("Jandal", "Jandle", "ʤˈændəl", accent = Accent.US),
                Entry("Jandals", "Jandles", verify = false),
            ),
        )
        assertEquals("Hey, I'm Jandal, your assistant.", kokoroUs("Hey, I'm Jandal, your assistant."))
        assertEquals("Ask Jandal's team?", kokoroUs("Ask Jandal's team?"))
        assertEquals("Jandles, Jandal.", kokoroUs("Jandals, Jandal."))
    }

    @Test
    fun `a phoneme override matches macron and plain spellings`() {
        PronunciationLexicon.install(listOf(phonemeEntry("whānau", "Far-noe", "fˈɑːnO", accent = Accent.US)))
        assertEquals("fˈɑːnO", PronunciationLexicon.phonemesFor("whanau", Engine.KOKORO, Accent.US))
        assertEquals("fˈɑːnO", PronunciationLexicon.phonemesFor("Whānau", Engine.KOKORO, Accent.US))
        assertEquals("whānau", kokoroUs("whānau"))
    }

    @Test
    fun `shipped asset says Taumarunui as the round-7 Heart pick, round-9 phonemes for Emma, and the Piper spelling`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("Tamra-nwee", kokoroUs("Taumarunui"))
        assertEquals(null, PronunciationLexicon.phonemesFor("Taumarunui", Engine.KOKORO, Accent.US))
        assertEquals("tˈɑːmɹənˈuːɪ", PronunciationLexicon.phonemesFor("Taumarunui", Engine.KOKORO, Accent.GB))
        assertEquals("Toe-mah-ruh-noo-ee", piper("Taumarunui"))
    }

    /**
     * Owner picks by ear, 2026-11-30. Round 8 (#2226): Heart and Emma phonemes. Round 9 (#2226): Emma (gb) phonemes.
     * `say` is the entry's respelling; `piperSay` is what Piper speaks, which differs for Taumarunui.
     */
    private data class PhonemePick(
        val word: String,
        val accent: Accent,
        val say: String,
        val phonemes: String,
        val piperSay: String = say,
    )

    private val ownerPhonemePicks = listOf(
        PhonemePick("Jandal", Accent.US, "Jandle", "ʤˈændəl"),
        PhonemePick("Jandals", Accent.US, "Jandles", "ʤˈændəlz"),
        PhonemePick("Rotorua", Accent.US, "Roe-tuh-rua", "ɹˌOɾəɹˈuːə"),
        PhonemePick("Tokoroa", Accent.US, "Toe-kah-row-ah", "tˈOkəɹˌOə"),
        PhonemePick("Tokoroa", Accent.GB, "Toe-kah-row-ah", "tˈQkɐɹˈQə"),
        PhonemePick("whānau", Accent.US, "Far-noe", "fˈɑːnoʊ"),
        PhonemePick("Jandal", Accent.GB, "Jandle", "ʤˈandəl"),
        PhonemePick("Jandals", Accent.GB, "Jandles", "ʤˈandəlz"),
        PhonemePick("Taumarunui", Accent.GB, "Tamra-nwee", "tˈɑːmɹənˈuːɪ", piperSay = "Toe-mah-ruh-noo-ee"),
        PhonemePick("whānau", Accent.GB, "Far-noe", "fˈɑːnQ"),
        PhonemePick("tēnā", Accent.US, "te-nah", "tˈenɑː"),
        PhonemePick("tēnā", Accent.GB, "te-nah", "tˈenɑː"),
        PhonemePick("koe", Accent.US, "kweh", "kwˈe"),
        PhonemePick("koe", Accent.GB, "kweh", "kwˈe"),
        PhonemePick("katoa", Accent.US, "kah-taw-ah", "kɑtˈoːə"),
        PhonemePick("katoa", Accent.GB, "kah-taw-ah", "kɑːtˈɔːə"),
        PhonemePick("koutou", Accent.US, "koh-toh", "kˈOtO"),
        PhonemePick("koutou", Accent.GB, "koh-toh", "kˈQtQ"),
    )

    private fun hasOwnerPhonemes(word: String, accent: Accent) =
        ownerPhonemePicks.any { it.word == word && it.accent == accent }

    @Test
    fun `owner phonemes are found for their accent with macrons and without them`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        ownerPhonemePicks.forEach { pick ->
            for (written in listOf(pick.word, withoutMacrons(pick.word))) {
                assertEquals(
                    pick.phonemes,
                    PronunciationLexicon.phonemesFor(written, Engine.KOKORO, pick.accent),
                    "$written ${pick.accent}",
                )
            }
        }
    }

    @Test
    fun `owner phonemes apply to their accent only, and the other accent keeps its shipped say`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        ownerPhonemePicks.forEach { pick ->
            val other = if (pick.accent == Accent.US) Accent.GB else Accent.US
            val expected = ownerPhonemePicks.firstOrNull { it.word == pick.word && it.accent == other }?.phonemes
            val actual = PronunciationLexicon.phonemesFor(pick.word, Engine.KOKORO, other)
            assertEquals(expected, actual, "${pick.word} $other")
        }
        assertEquals("Roe-tuh-rua", kokoroGb("Rotorua"))
        assertEquals("Tamra-nwee", kokoroUs("Taumarunui"))
    }

    @Test
    fun `owner phonemes never reach Piper, which keeps its own spelling`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        ownerPhonemePicks.forEach { pick ->
            assertEquals(pick.piperSay, piper(pick.word), "Piper: ${pick.word} ${pick.accent}")
        }
    }

    @Test
    fun `an owner phoneme word stays in the Kokoro text so phonemis can locate it`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("Hey Jandal, Rotorua's whanau.", kokoroUs("Hey Jandal, Rotorua's whanau."))
        assertEquals("Tokoroa, Jandal.", kokoroGb("Tokoroa, Jandal."))
    }

    @Test
    fun `tēnā and koe are respelled for Piper as te-nah and kweh, as whole words only`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("te-nah kweh, welcome", piper("tēnā koe, welcome"))
        assertEquals("te-nah kweh, welcome", piper("tena koe, welcome"))
        assertEquals("koenig", piper("koenig"))
        assertEquals("tēnāshop", piper("tēnāshop"))
    }

    @Test
    fun `tēnā and koe stay in the Kokoro text for both accents so phonemis can locate them`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("Tēnā koe, welcome to Jandal.", kokoroUs("Tēnā koe, welcome to Jandal."))
        assertEquals("Tēnā koe, welcome to Jandal.", kokoroGb("Tēnā koe, welcome to Jandal."))
    }

    @Test
    fun `koutou and katoa are respelled for Piper as koh-toh and kah-taw-ah, as whole words only`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("te-nah koh-toh kah-taw-ah", piper("tēnā koutou katoa"))
        assertEquals("koutoukou", piper("koutoukou"))
        assertEquals("katoas", piper("katoas"))
    }

    @Test
    fun `koutou and katoa stay in the Kokoro text for both accents so phonemis can locate them`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        val text = "Tēnā koutou, tēnā koutou, tēnā koutou katoa."
        assertEquals(text, kokoroUs(text))
        assertEquals(text, kokoroGb(text))
    }

    /** #2274 round-2 owner picks, Kokoro: word, accent and the exact IPA chosen. Heart is us, Emma is gb. */
    private val roundTwoKokoroPicks = listOf(
        Triple("mōrena", Accent.US, "mOɾˈɛnɐ"),
        Triple("mōrena", Accent.GB, "mQɾˈɛnɐ"),
        Triple("nau", Accent.US, "nˈW"),
        Triple("nau", Accent.GB, "nˈW"),
        Triple("mai", Accent.US, "mˈI"),
        Triple("mai", Accent.GB, "mˈI"),
        Triple("haere", Accent.US, "hˈIɾɛ"),
        Triple("haere", Accent.GB, "hˈIɾɛ"),
        Triple("anō", Accent.US, "ˈɐnO"),
        Triple("kaitiaki", Accent.US, "kˌItɪˈɐkɪ"),
        Triple("puku", Accent.US, "pˈʊkʊ"),
        Triple("puku", Accent.GB, "pˈʊkʊ"),
        Triple("hāngī", Accent.US, "hˈɑːŋi"),
        Triple("hapū", Accent.US, "hˈɐpu"),
        Triple("mā", Accent.US, "mˈɑː"),
        Triple("mā", Accent.GB, "mˈɑː"),
        Triple("wā", Accent.US, "wˈɑː"),
        Triple("wā", Accent.GB, "wˈɑː"),
        Triple("noho", Accent.GB, "nˈɔhɔ"),
    )

    /** #2274 round-2 owner picks, Piper (Cori): the respelling for each changed word or phrase. */
    private val roundTwoPiperPicks = listOf(
        "tēnā kōrua" to "tay-nah kaw-doo-uh",
        "mōrena" to "maw-reh-nuh",
        "ata mārie" to "uh-tuh mah-dih-eh",
        "pō mārie" to "paw mah-dih-eh",
        "ka kite anō" to "kuh kih-teh uh-naw",
        "mā te wā" to "mah teh wah",
        "waiata" to "weye-uh-tuh",
        "haka" to "huh-kuh",
        "hāngī" to "hah-ngee",
        "hapū" to "huh-poo",
        "koha" to "koh-huh",
    )

    @Test
    fun `round-two Piper picks respell each changed word or phrase for Cori, macrons or not`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        roundTwoPiperPicks.forEach { (word, say) ->
            for (written in listOf(word, withoutMacrons(word))) {
                assertEquals(say, piper(written), "Piper: $written")
            }
        }
        assertEquals("tay-nah kaw-doo-uh, how are you both?", piper("tēnā kōrua, how are you both?"))
        assertEquals("uh-tuh mah-dih-eh", piper("ata mārie"))
        assertEquals("paw mah-dih-eh", piper("pō mārie"))
        assertEquals("kuh kih-teh uh-naw", piper("ka kite anō"))
        assertEquals("mah teh wah", piper("mā te wā"))
    }

    @Test
    fun `round-two phrases leave Marie Curie and PO Box unchanged for Cori`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("Marie Curie", piper("Marie Curie"))
        assertEquals("marie curie", piper("marie curie"))
        assertEquals("PO Box", piper("PO Box"))
        assertEquals("Po box", piper("Po box"))
    }

    @Test
    fun `round-two Piper picks leave the words Cori keeps as they were`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        // "ka" and "rā" are not respelled alone: their phrase entries are the only Piper changes.
        // "ka pai" has no Cori pick in any round, so it stays as written.
        assertEquals("ka pai", piper("ka pai"))
        assertEquals("te-nah koh-toh", piper("tēnā koutou"))
        assertEquals("te-nah kweh", piper("tēnā koe"))
        // Round 3-6 picks now change these Cori words; kōrero has no pick, so it stays.
        assertEquals("tah-mah-ree-kee kye-tee-ah-kee fen-oo-ah", piper("tamariki kaitiaki whenua"))
        assertEquals("koh-pah-puh toe-tor-kor kōrero", piper("kaupapa tautoko kōrero"))
    }

    @Test
    fun `round-two Kokoro picks give the exact phonemes for Heart and Emma, macrons or not`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        roundTwoKokoroPicks.forEach { (word, accent, phonemes) ->
            for (written in listOf(word, withoutMacrons(word))) {
                assertEquals(phonemes, PronunciationLexicon.phonemesFor(written, Engine.KOKORO, accent), "$written $accent")
            }
        }
    }

    @Test
    fun `round-two Kokoro phonemes keep their word in the text and never reach Piper`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("Mōrena, Sam.", kokoroUs("Mōrena, Sam."))
        assertEquals("Mōrena, Sam.", kokoroGb("Mōrena, Sam."))
        assertEquals("maw-reh-nuh, Sam.", piper("Mōrena, Sam."))
        assertEquals(null, PronunciationLexicon.phonemesFor("mōrena", Engine.PIPER, null))
    }

    @Test
    fun `round-two Kokoro picks apply to their accent only`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        // Kaitiaki and Kite are Heart picks; Emma kept her shipped behaviour (no entry).
        assertEquals(null, PronunciationLexicon.phonemesFor("kaitiaki", Engine.KOKORO, Accent.GB))
        assertEquals(null, PronunciationLexicon.phonemesFor("kite", Engine.KOKORO, Accent.GB))
        // Heart's waiata, haka and koha picks came in rounds 3-6; Emma kept her shipped behaviour for them.
        assertEquals("wˈɑɪɑːtɑː", PronunciationLexicon.phonemesFor("waiata", Engine.KOKORO, Accent.US))
        assertEquals(null, PronunciationLexicon.phonemesFor("waiata", Engine.KOKORO, Accent.GB))
        assertEquals("hˈɑːkə", PronunciationLexicon.phonemesFor("haka", Engine.KOKORO, Accent.US))
        assertEquals(null, PronunciationLexicon.phonemesFor("haka", Engine.KOKORO, Accent.GB))
        assertEquals("kˈoːhɑː", PronunciationLexicon.phonemesFor("koha", Engine.KOKORO, Accent.US))
        assertEquals(null, PronunciationLexicon.phonemesFor("koha", Engine.KOKORO, Accent.GB))
    }

    @Test
    fun `round-two Kokoro picks leave the words Heart and Emma keep, and the unpicked tokens, unchanged`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        // "ka" (Heart, W13 blank) and "rā" (Heart, W11 none) are held: no Heart entry.
        assertEquals(null, PronunciationLexicon.phonemesFor("ka", Engine.KOKORO, Accent.US))
        assertEquals(null, PronunciationLexicon.phonemesFor("rā", Engine.KOKORO, Accent.US))
        // "kite" (Heart) has no word entry: it would break the English word. It is spoken only inside "ka kite anō" (#2498).
        assertEquals(null, PronunciationLexicon.phonemesFor("kite", Engine.KOKORO, Accent.US))
        assertEquals("kite", kokoroUs("kite"))
        // "te" and "e" are held: a single-letter or article entry would also hit "Te Kuiti" and "e-mail".
        assertEquals(null, PronunciationLexicon.phonemesFor("te", Engine.KOKORO, Accent.US))
        assertEquals(null, PronunciationLexicon.phonemesFor("te", Engine.KOKORO, Accent.GB))
        assertEquals(null, PronunciationLexicon.phonemesFor("e", Engine.KOKORO, Accent.GB))
        assertEquals("e-mail, Te Kuiti", kokoroGb("e-mail, Te Kuiti"))
        assertEquals("ka pai", kokoroUs("ka pai"))
        assertEquals("rā", kokoroUs("rā"))
        // Koutou is held for Heart and Emma: W04 (kia ora koutou) keeps its shipped phonemes.
        assertEquals("kˈOtO", PronunciationLexicon.phonemesFor("koutou", Engine.KOKORO, Accent.US))
        assertEquals("kˈQtQ", PronunciationLexicon.phonemesFor("koutou", Engine.KOKORO, Accent.GB))
        // Kia ora keeps its shipped respelling; the koutou phonemes keep the word in the text.
        assertEquals("Kee-ora koutou", kokoroUs("kia ora koutou"))
        assertEquals("Kee-ora koutou", kokoroGb("kia ora koutou"))
    }

    @Test
    fun `short all-capitals acronyms are never respelled, for any engine`() {
        install("ma" to "mah", "wa" to "wah", "ra" to "dah", "po" to "paw", "ata" to "uh-tuh")
        val acronyms = "MA WA RA PO Box ATA"
        assertEquals(acronyms, piper(acronyms))
        assertEquals(acronyms, kokoroUs(acronyms))
        assertEquals(acronyms, kokoroGb(acronyms))
        assertEquals(null, PronunciationLexicon.phonemesFor("MA", Engine.KOKORO, Accent.US))
        // Ordinary case still matches: lower case, and a capital first letter.
        assertEquals("mah wah dah paw uh-tuh", piper("ma wa ra po ata"))
        assertEquals("mah", piper("Ma"))
    }

    @Test
    fun `shipped asset keeps mā and wā matching in lower case and with a capital first letter`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("mˈɑː", PronunciationLexicon.phonemesFor("mā", Engine.KOKORO, Accent.US))
        assertEquals("mˈɑː", PronunciationLexicon.phonemesFor("Mā", Engine.KOKORO, Accent.US))
        assertEquals("wˈɑː", PronunciationLexicon.phonemesFor("wā", Engine.KOKORO, Accent.GB))
        assertEquals(null, PronunciationLexicon.phonemesFor("MA", Engine.KOKORO, Accent.US))
        assertEquals(null, PronunciationLexicon.phonemesFor("WA", Engine.KOKORO, Accent.GB))
        assertEquals(null, PronunciationLexicon.phonemesFor("RA", Engine.KOKORO, Accent.GB))
        assertEquals("MA WA RA", kokoroGb("MA WA RA"))
        assertEquals("mā te wā", kokoroUs("mā te wā"))
    }

    /** #2274 round-3 to round-6 owner picks for Cori (Piper): the respelling for each word or phrase. */
    private val laterRoundPiperPicks = listOf(
        "haere rā" to "hye-reh-rah",
        "nau mai haere mai" to "noh-my-high-ree-my",
        "e noho rā" to "yeh-noh-hor-rah",
        "kaitiaki" to "kye-tee-ah-kee",
        "whenua" to "fen-oo-ah",
        "tamariki" to "tah-mah-ree-kee",
        "puku" to "pook-yoo",
        "tautoko" to "toe-tor-kor",
        "marae" to "muh-ry",
        "iwi" to "ee-wee",
        "tapu" to "tahh-pu",
        "kaupapa" to "koh-pah-puh",
        "kia kaha" to "kee-uh kaha",
    )

    /**
     * #2274 round-3 to round-6 owner picks for Kokoro, and the phrase entries they need (#2498): Heart is us,
     * Emma is gb. Phrase phonemes are one token per word, in order.
     */
    private val laterRoundKokoroPicks = listOf(
        Triple("tēnā kōrua", Accent.US, "tˈɛnɑː kˈoːɾuɐ"),
        Triple("tēnā kōrua", Accent.GB, "tˈɛnɑː kˈoːɾuɐ"),
        Triple("tēnā koutou", Accent.US, "tˈenɑː kˌOtˈO"),
        Triple("tēnā koutou", Accent.GB, "tˈenɑː kˌQtˈQ"),
        Triple("ata mārie", Accent.US, "ˈɐtɐ mˈɑːɾiːeɪ"),
        Triple("ata mārie", Accent.GB, "ˈɐtɐ mˈɑːɾiːeɪ"),
        Triple("pō mārie", Accent.US, "pˈoː mˈɑːɾiːeɪ"),
        Triple("pō mārie", Accent.GB, "pˈoː mˈɑːɾiːeɪ"),
        Triple("ka kite anō", Accent.US, "kˈɐ kˈɪtɛ ˈɐnO"),
        Triple("ka kite anō", Accent.GB, "kˈɑː kˈiːtɛ ɑːnˈoː"),
        Triple("haere rā", Accent.US, "hˈIɾɛ ɾˈɑː"),
        Triple("haere rā", Accent.GB, "_ ɾˈɑː"),
        Triple("e noho rā", Accent.US, "ˈɛ nˈɔhɔ ɾˈɑː"),
        Triple("e noho rā", Accent.GB, "ˈɛ nˈɔhɔ ɾˈɑː"),
        Triple("ka pai", Accent.US, "kˈɑː pˈɑːɪ"),
        Triple("ka pai", Accent.GB, "kˈɑː pɑːɪ"),
        Triple("mā te wā", Accent.US, "mˈɑː tˈɛ wˈɑː"),
        Triple("mā te wā", Accent.GB, "mˈɑː tˈɛ wˈɑː"),
        Triple("whenua", Accent.US, "fˈɛnʊə"),
        Triple("tamariki", Accent.US, "tˌʌməɹˈiːki"),
        Triple("kōrero", Accent.US, "kˈoːɾɛɾoː"),
        Triple("kōrero", Accent.GB, "kˈoɾɛɾoː"),
        Triple("tautoko", Accent.US, "tˈoːtɔkoː"),
        Triple("tautoko", Accent.GB, "tˈɑːʊtɔːkoː"),
        Triple("waiata", Accent.US, "wˈɑɪɑːtɑː"),
        Triple("haka", Accent.US, "hˈɑːkə"),
        Triple("marae", Accent.US, "məɹˈI"),
        Triple("iwi", Accent.US, "ˈiːwi"),
        Triple("tapu", Accent.US, "tˈɑːpuː"),
        Triple("koha", Accent.US, "kˈoːhɑː"),
        Triple("kaupapa", Accent.US, "kˈoːpɑpɑ"),
        Triple("kaupapa", Accent.GB, "kˈoːpɑːpɐ"),
        Triple("kia kaha", Accent.US, "kˈiːɐ _"),
        Triple("kia kaha", Accent.GB, "kˈiːə _"),
    )

    @Test
    fun `round three to six Piper picks resolve for Cori, macrons or not`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        laterRoundPiperPicks.forEach { (word, say) ->
            for (written in listOf(word, withoutMacrons(word))) {
                assertEquals(say, piper(written), "Piper: $written")
            }
        }
    }

    @Test
    fun `round three to six Kokoro picks resolve for Heart and Emma, macrons or not`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        laterRoundKokoroPicks.forEach { (word, accent, phonemes) ->
            for (written in listOf(word, withoutMacrons(word))) {
                assertEquals(phonemes, kokoroPhonemes(written, accent), "$written $accent")
            }
        }
    }

    @Test
    fun `a phrase's phonemes apply to its accent only, and kia ora koutou keeps the koutou it always had`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals(null, PronunciationLexicon.phonemesFor("tēnā koutou", Engine.KOKORO, null))
        assertEquals(null, PronunciationLexicon.phonemesFor("tēnā koutou", Engine.PIPER, null))
        assertEquals("kˈOtO", PronunciationLexicon.phonemesFor("koutou", Engine.KOKORO, Accent.US))
        assertEquals(emptyList<PronunciationLexicon.PhonemeRun>(), PronunciationLexicon.phonemeRuns("kia ora koutou", Engine.KOKORO, Accent.US))
        assertEquals("Kee-ora koutou", kokoroUs("kia ora koutou"))
    }

    @Test
    fun `a phrase with phonemes beats the word it starts with, and the run covers the phrase only`() {
        PronunciationLexicon.install(
            listOf(
                phonemeEntry("tēnā", "te-nah", "tˈenɑː", accent = Accent.US),
                phonemeEntry("tēnā koutou", "te-nah koh-toh", "tˈenɑː kˌOtˈO", accent = Accent.US),
            ),
        )
        assertEquals("tˈenɑː", PronunciationLexicon.phonemesFor("tēnā", Engine.KOKORO, Accent.US))
        assertEquals("tˈenɑː kˌOtˈO", kokoroPhonemes("tēnā koutou", Accent.US))
        assertEquals(
            listOf(PronunciationLexicon.PhonemeRun(8, 19, listOf("tˈenɑː", "kˌOtˈO"))),
            PronunciationLexicon.phonemeRuns("Kia ora tēnā koutou, Sam", Engine.KOKORO, Accent.US),
        )
        // A lone tēnā takes its word entry, and no phrase run.
        assertEquals(emptyList<PronunciationLexicon.PhonemeRun>(), PronunciationLexicon.phonemeRuns("tēnā, Sam", Engine.KOKORO, Accent.US))
    }

    @Test
    fun `a Piper phrase beats the word it starts with, and the word still applies elsewhere`() {
        install("tēnā" to "te-nah", "tēnā koutou" to "te-nah koh-toh")
        assertEquals("te-nah koh-toh, Sam", piper("tēnā koutou, Sam"))
        assertEquals("te-nah kōrua", piper("tēnā kōrua"))
    }

    @Test
    fun `kia kaha takes the round-3 kia pick, Kokoro keeps its own kaha, and other kia phrases are unchanged`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("kee-uh kaha, keep going", piper("kia kaha, keep going"))
        assertEquals("kˈiːɐ _", kokoroPhonemes("kia kaha", Accent.US))
        assertEquals("Kia kaha, Sam", kokoroUs("Kia kaha, Sam"))
        assertEquals(
            listOf(PronunciationLexicon.PhonemeRun(0, 8, listOf("kˈiːɐ", PronunciationLexicon.KEEP_PHONEME))),
            PronunciationLexicon.phonemeRuns("Kia kaha, Sam", Engine.KOKORO, Accent.US),
        )
        assertEquals("Kee-ora", piper("Kia ora"))
        assertEquals("kia orana", piper("kia orana"))
    }

    @Test
    fun `the keep token is allowed in a phrase only, and its word takes no phonemes from the entry`() {
        assertThrows(IllegalArgumentException::class.java) {
            PronunciationLexicon.parse("""{"entries":[{"word":"kia","say":"kee-uh","phonemes":"_"}]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PronunciationLexicon.parse("""{"entries":[{"word":"kia kaha","say":"kee-uh kaha","phonemes":"kˈiːɐ ?"}]}""")
        }
        val entry = PronunciationLexicon.parse(
            """{"entries":[{"word":"kia kaha","say":"kee-uh kaha","phonemes":"kˈiːɐ _"}]}""",
        ).single()
        assertEquals("kˈiːɐ _", entry.phonemes)
    }

    /**
     * Kokoro phonemes for [written] in [accent]: a word's come from [PronunciationLexicon.phonemesFor], a phrase's from
     * its run, one token per word (#2498). Phrases have no single phoneme string, so phonemesFor returns null for them.
     */
    private fun kokoroPhonemes(written: String, accent: Accent): String? =
        if (written.any { it.isWhitespace() || Character.isSpaceChar(it) }) {
            PronunciationLexicon.phonemeRuns(written, Engine.KOKORO, accent).singleOrNull()?.phonemes?.joinToString(" ")
        } else {
            PronunciationLexicon.phonemesFor(written, Engine.KOKORO, accent)
        }

    @Test
    fun `phonemesFor returns null for a phrase, however its words are spaced`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals(null, PronunciationLexicon.phonemesFor("tēnā koutou", Engine.KOKORO, Accent.US))
        assertEquals(null, PronunciationLexicon.phonemesFor("tēnā koutou", Engine.KOKORO, Accent.GB))
        assertEquals(null, PronunciationLexicon.phonemesFor("kia kaha", Engine.KOKORO, Accent.US))
        assertEquals("tˈenɑː kˌOtˈO", kokoroPhonemes("tēnā koutou", Accent.US))
    }

    @Test
    fun `a no-break space between the words of a phrase still matches the phrase`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("noh-my-high-ree-my now", piper("nau mai haere mai now"))
    }

    @Test
    fun `nau mai with a comma matches the written form Nau mai, haere mai`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("noh-my, high-ree-my now", piper("Nau mai, haere mai now"))
        assertEquals("noh-my-high-ree-my now", piper("nau mai haere mai now"))
    }

    @Test
    fun `bare ra is not respelled for Emma, and haere ra keeps its gb sound`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("ra", kokoroGb("ra"))
        assertEquals("Ra", kokoroGb("Ra"))
        assertEquals(null, PronunciationLexicon.phonemesFor("ra", Engine.KOKORO, Accent.GB))
        assertEquals(null, PronunciationLexicon.phonemesFor("rā", Engine.KOKORO, Accent.GB))
        // Emma's haere rā: haere keeps its gb word entry, and rā comes from the phrase.
        assertEquals("_ ɾˈɑː", kokoroPhonemes("haere rā", Accent.GB))
        assertEquals("hˈIɾɛ", PronunciationLexicon.phonemesFor("haere", Engine.KOKORO, Accent.GB))
        assertEquals("haere rā", kokoroGb("haere rā"))
    }

    @Test
    fun `te anau takes the owner pick for Cori and both Kokoro voices, as a phrase`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("Welcome to tee ar-no.", piper("Welcome to Te Anau."))
        assertEquals("tee ar-no", piper("te anau"))
        assertEquals("tˈiː ˈɑːnO", kokoroPhonemes("te anau", Accent.US))
        assertEquals("tˈiː ˈɑːnQ", kokoroPhonemes("Te Anau", Accent.GB))
        assertEquals(
            listOf(PronunciationLexicon.PhonemeRun(11, 18, listOf("tˈiː", "ˈɑːnO"))),
            PronunciationLexicon.phonemeRuns("Welcome to Te Anau.", Engine.KOKORO, Accent.US),
        )
        assertEquals("Welcome to Te Anau.", kokoroUs("Welcome to Te Anau."))
    }

    @Test
    fun `bare te and other Te place names are unchanged by the te anau phrase`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("te", piper("te"))
        assertEquals("Te reo", piper("Te reo"))
        assertEquals("Te reo", kokoroUs("Te reo"))
        assertEquals("Te Anaum", piper("Te Anaum"))
        assertEquals(null, PronunciationLexicon.phonemesFor("te", Engine.KOKORO, Accent.US))
        assertEquals(emptyList<PronunciationLexicon.PhonemeRun>(), PronunciationLexicon.phonemeRuns("Te reo", Engine.KOKORO, Accent.US))
        assertEquals(emptyList<PronunciationLexicon.PhonemeRun>(), PronunciationLexicon.phonemeRuns("Te Anaum", Engine.KOKORO, Accent.GB))
    }

    @Test
    fun `Te Awamutu stays unchanged by the te anau entries`() {
        PronunciationLexicon.install(PronunciationLexicon.parse(shippedAsset()))
        assertEquals("Tee Ah-wa-moo-too", piper("Te Awamutu"))
        assertEquals("Tee Ah-wah-moo-too", kokoroGb("Te Awamutu"))
        assertEquals("Tee Ah-wah-moo-too", kokoroUs("Te Awamutu"))
        assertEquals(emptyList<PronunciationLexicon.PhonemeRun>(), PronunciationLexicon.phonemeRuns("Te Awamutu", Engine.KOKORO, Accent.US))
        assertEquals(emptyList<PronunciationLexicon.PhonemeRun>(), PronunciationLexicon.phonemeRuns("Te Awamutu", Engine.KOKORO, Accent.GB))
    }

    @Test
    fun `ensureLoaded from the app context fills the spoken-word lookup that text routing reads`() {
        PronunciationLexicon.unloadForTest()
        val assets = mockk<android.content.res.AssetManager>()
        every { assets.open(PronunciationLexicon.ASSET_NAME) } answers {
            File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").inputStream()
        }
        val context = mockk<android.content.Context>()
        every { context.assets } returns assets
        PronunciationWords.ensureLoaded(context)
        assertEquals("Tauranga", PronunciationWords.spokenWordFor("tauranga"))
        assertEquals("Aotearoa", PronunciationWords.spokenWordFor("AOTEAROA"))
        assertEquals(null, PronunciationWords.spokenWordFor("Jandal ever"))
    }

    @Test
    fun `spoken word lookup returns the lexicon spelling ignoring case, macrons and spacing`() {
        install("Tauranga" to "Tow-ran-ga", "Whakatāne" to "Fah-kah-tah-nay")
        assertEquals("Tauranga", PronunciationWords.spokenWordFor("tauranga"))
        assertEquals("Whakatāne", PronunciationWords.spokenWordFor("whakatane"))
        assertEquals("Whakatāne", PronunciationWords.spokenWordFor("  Whakatāne  "))
        assertEquals(null, PronunciationWords.spokenWordFor("Hamilton"))
        assertEquals(null, PronunciationWords.spokenWordFor(""))
    }
}
