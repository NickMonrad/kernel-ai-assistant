package com.kernel.ai.core.voice

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SttGlossaryTest {

    private val glossary = SttGlossary.fromJson(
        File("src/lexicon/assets/${SttGlossary.ASSET_NAME}").readText(),
    )

    @Test
    fun `corrects observed mis-hearings of place names and Maori words`() {
        assertEquals("Tauranga", glossary.apply("todang"))
        assertEquals("Pūkekohe", glossary.apply("pkokoi"))
        assertEquals("Taupō", glossary.apply("tapo"))
        assertEquals("Whakatāne", glossary.apply("wakatani"))
        assertEquals("Te Awamutu", glossary.apply("tawyuto"))
        assertEquals("Paraparaumu Beach", glossary.apply("paraporamuach"))
    }

    @Test
    fun `corrects Whangārei and Paraparaumu mis-hearings from the owner's report`() {
        assertEquals("Whangārei", glossary.apply("funga day"))
        assertEquals("Whangārei", glossary.apply("Funga Day"))
        assertEquals("Paraparaumu", glossary.apply("pararapr"))
        assertEquals("Navigate to Paraparaumu", glossary.apply("Navigate to pararapr"))
        assertEquals("funga days", glossary.apply("funga days"))
    }

    @Test
    fun `corrects the whanau mis-hearing from the Honor field report`() {
        assertEquals("How do you pronounce whānau", glossary.apply("How do you pronounce Fano"))
        assertEquals("whānau", glossary.apply("farno"))
        assertEquals("fanout", glossary.apply("fanout"))
    }

    @Test
    fun `corrects the unambiguous greeting mis-hearings from #2285`() {
        assertEquals("tēnā koe", glossary.apply("tena coy"))
        assertEquals("kia ora", glossary.apply("key ora"))
        assertEquals("Hey Jandal mōrena", glossary.apply("Hey Jandal more ena"))
        assertEquals("ka kite anō", glossary.apply("car kitty anno"))
        assertEquals("haere rā", glossary.apply("fair a raw"))
        assertEquals("keyword", glossary.apply("keyword"))
    }

    @Test
    fun `corrects the f forms of Whakatane and its close forms`() {
        assertEquals("Whakatāne", glossary.apply("Fakatane"))
        assertEquals("Whakatāne", glossary.apply("fakatani"))
        assertEquals("Whakatāne", glossary.apply("fakatarni"))
        assertEquals("What what's the weather in Whakatāne", glossary.apply("What what's the weather in Fakatane"))
    }

    @Test
    fun `corrects the f forms of other Wh place names`() {
        assertEquals("Whangamatā", glossary.apply("fangamata"))
        assertEquals("Whanganui", glossary.apply("fanganui"))
        assertEquals("Whangaparāoa", glossary.apply("fangaparaoa"))
        assertEquals("Whangārei", glossary.apply("fangarei"))
        assertEquals("Whakarewarewa", glossary.apply("fakarewarewa"))
        assertEquals("Whitianga", glossary.apply("fitianga"))
        assertEquals("Navigate to Whitianga", glossary.apply("Navigate to Fitianga"))
    }

    @Test
    fun `ordinary words that start with f stay as they are`() {
        listOf("fact", "fan", "fare", "fit", "fitting", "fanatic", "fangs", "fake tan", "fakatava").forEach { phrase ->
            assertEquals(phrase, glossary.apply(phrase), phrase)
        }
    }

    @Test
    fun `corrects Jandal words inside a sentence`() {
        assertEquals("Kia ora Jandal", glossary.apply("kyotogendo"))
        assertEquals("Can I wear my Jandals to Raglan", glossary.apply("Can I wear my jandles to Raglan"))
        assertEquals("add Jandal", glossary.apply("add gandal"))
    }

    @Test
    fun `matching ignores case and macrons in the heard text`() {
        assertEquals("Pūkekohe", glossary.apply("PKOKOI"))
        assertEquals("Taupō", glossary.apply("tāpo"))
        assertEquals("Porirua", glossary.apply("pori rua"))
    }

    @Test
    fun `matches any run of whitespace between the words of a wrong form`() {
        assertEquals("Pūkekohe", glossary.apply("puka  koi"))
        assertEquals("Taihape", glossary.apply("tai\thae"))
        assertEquals("Matamata", glossary.apply("mam mata"))
    }

    @Test
    fun `is whole-word so longer words containing a wrong form are untouched`() {
        assertEquals("todangle", glossary.apply("todangle"))
        assertEquals("xtodang", glossary.apply("xtodang"))
        assertEquals("tapos", glossary.apply("tapos"))
    }

    @Test
    fun `leaves English words that share sounds with wrong forms alone`() {
        listOf("gender", "gentle breeze", "gal", "in", "auntie", "aunty", "mum", "mom", "set", "add").forEach { phrase ->
            assertEquals(phrase, glossary.apply(phrase), phrase)
        }
    }

    @Test
    fun `leaves near-neighbours of wrong forms unchanged`() {
        listOf("handles", "candles", "chandler", "chandlery", "Don Eden").forEach { phrase ->
            assertEquals(phrase, glossary.apply(phrase), phrase)
        }
    }

    @Test
    fun `leaves correct forms and ordinary text unchanged`() {
        listOf(
            "Tauranga",
            "Pūkekohe",
            "Pukekohe",
            "Porirua harbour",
            "Waikato River",
            "Hey Jandal",
            "my Jandals",
            "Paraparaumu Beach",
            "Kia ora Jandal",
            "",
        ).forEach { phrase ->
            assertEquals(phrase, glossary.apply(phrase), phrase)
        }
    }

    @Test
    fun `applying the glossary twice changes nothing more`() {
        listOf(
            "todang and pkokoi",
            "kyotogendo, jandles and paraporamuach",
            "wakatani at Raglan",
        ).forEach { sample ->
            val once = glossary.apply(sample)
            assertEquals(once, glossary.apply(once), sample)
        }
    }

    @Test
    fun `an empty glossary never changes text`() {
        val empty = SttGlossary.fromJson("""{"entries":[]}""")
        assertEquals("todang", empty.apply("todang"))
    }

    @Test
    fun `an entry without wrong forms fails loudly instead of silently emptying`() {
        assertThrows(IllegalArgumentException::class.java) {
            SttGlossary.fromJson("""{"entries":[{"correct":"Tauranga","wrong":[]}]}""")
        }
    }
}
