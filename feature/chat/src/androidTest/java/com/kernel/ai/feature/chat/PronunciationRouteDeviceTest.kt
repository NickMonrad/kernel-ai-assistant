package com.kernel.ai.feature.chat

import androidx.test.platform.app.InstrumentationRegistry
import com.kernel.ai.core.voice.PronunciationWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #2299 on a device: the pronunciation patterns run on Android's ICU-backed `java.util.regex`, while the JVM
 * unit tests use the JDK engine. These cases pin the captured subject for each form and the spelling gate,
 * so an ICU-only construct fails here rather than in a user's chat. CI compiles this file; it runs on a phone.
 */
class PronunciationRouteDeviceTest {

    private val noLexicon: (String) -> String? = { null }

    private fun subjectOf(regex: Regex, text: String): String? =
        regex.matchEntire(text)?.groupValues?.get(1)

    @Test
    fun pronounce_forms_capture_the_subject_on_android_regex() {
        assertEquals("whanau", subjectOf(PRONOUNCE_QUERY, "Can you pronounce whanau"))
        assertEquals("whānau", subjectOf(PRONOUNCE_QUERY, "could you pronounce whānau?"))
        assertEquals("whanau", subjectOf(PRONOUNCE_QUERY, "can you please pronounce whanau"))
        assertEquals("whanau correctly", subjectOf(PRONOUNCE_QUERY, "how do you pronounce whanau correctly"))
        assertEquals("tangihanga", subjectOf(PRONOUNCE_QUERY, "pronunciation of tangihanga"))
        assertEquals("tangihanga", subjectOf(HOW_IS_PRONOUNCED_QUERY, "how is tangihanga pronounced"))
        assertEquals("tangihanga", subjectOf(HOW_IS_PRONOUNCED_QUERY, "how is tangihanga pronounced please"))
        assertEquals("whanau\u00A0correctly", subjectOf(PRONOUNCE_QUERY, "how do you pronounce whanau\u00A0correctly"))
    }

    @Test
    fun say_forms_capture_the_subject_on_android_regex() {
        assertEquals("tangihanga", subjectOf(HOW_DO_YOU_SAY_QUERY, "how do you say tangihanga"))
        assertEquals("whanau", subjectOf(SAY_QUERY, "can you say whanau"))
        assertEquals("whanau", subjectOf(SAY_QUERY, "say whanau"))
        assertEquals("hi to my mum", subjectOf(SAY_QUERY, "say hi to my mum"))
    }

    @Test
    fun english_vocabulary_and_te_reo_mention_run_on_android() {
        // #2602: vocab.txt (core:voice assets, merged into this test APK) is read through the test's AssetManager, and
        // the "te reo" mention regex runs on ICU here.
        PronunciationWords.ensureLoaded(InstrumentationRegistry.getInstrumentation().targetContext)
        assertTrue(PronunciationWords.isEnglishWord("tomato"))
        assertTrue(PronunciationWords.isEnglishWord("karate"))
        assertTrue(PronunciationWords.isEnglishWord("tea"))
        assertTrue(PronunciationWords.isEnglishWord("pie"))
        assertNull(pronunciationReply("how do you say tea", emptyList(), noLexicon, lexiconWords = { emptyList() }))
        assertNull(pronunciationReply("how do you say pie", emptyList(), noLexicon, lexiconWords = { emptyList() }))
        assertFalse(PronunciationWords.isEnglishWord("wairua"))
        assertNull(pronunciationReply("how do you say tomato", emptyList(), noLexicon, lexiconWords = { emptyList() }))
        assertNull(pronunciationReply("how do you pronounce karate", emptyList(), noLexicon, lexiconWords = { emptyList() }))
        assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how do you say wairua", emptyList(), noLexicon, lexiconWords = { emptyList() }))
        assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how do you pronounce tomato te reo", emptyList(), noLexicon, lexiconWords = { emptyList() }))
        assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how do you pronounce tomato Maori", emptyList(), noLexicon, lexiconWords = { emptyList() }))
    }

    @Test
    fun spelling_gate_runs_on_android_regex() {
        assertTrue(isTeReoSpelling("tangihanga"))
        assertTrue(isTeReoSpelling("“pōwhiri”"))
        assertFalse(isTeReoSpelling("hello"))
        assertFalse(isTeReoSpelling("chur"))
        assertFalse(isTeReoSpelling("Fano"))
    }

    @Test
    fun pronunciation_reply_routes_on_android_regex() {
        // No lexicon here: the lexicon test in this process loads it, and whanau/haka would then get its reply.
        assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how do you pronounce tangihanga", emptyList(), noLexicon, lexiconWords = { emptyList() }))
        assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how is tangihanga pronounced please", emptyList(), noLexicon, lexiconWords = { emptyList() }))
        assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how do you pronounce whanau\u00A0correctly", emptyList(), noLexicon, lexiconWords = { emptyList() }))
        assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how do you say Matariki", emptyList(), noLexicon, lexiconWords = { emptyList() }))
        assertNull(pronunciationReply("how do you say hello", emptyList(), noLexicon, lexiconWords = { emptyList() }))
        assertNull(pronunciationReply("say hi", emptyList(), noLexicon, lexiconWords = { emptyList() }))
    }

    @Test
    fun sound_alike_mangles_route_on_android_regex() {
        // #2587: explicit word lists, not the loaded lexicon: loading it here would change the answers of the
        // other tests in this process (see pronunciation_reply_routes_on_android_regex).
        val words = listOf("Whakatāne", "Tauranga", "Aotearoa")
        assertEquals(
            "Here's how I say it: Whakatāne. $TE_AKA_PRONUNCIATION_POINTER",
            pronunciationReply("how do you say Wakatane", emptyList(), noLexicon, lexiconWords = { words }),
        )
        assertNull(pronunciationReply("how do you say hangar", emptyList(), noLexicon, lexiconWords = { words }))
        assertNull(pronunciationReply("how do you say tangy", emptyList(), noLexicon, lexiconWords = { words }))
        assertNull(pronunciationReply("how do you say fakataney", emptyList(), noLexicon, lexiconWords = { words }))
    }

    @Test
    fun wake_and_greeting_leads_are_stripped_on_android_regex() {
        assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("Jandal, can you pronounce tangihanga", emptyList()))
        assertEquals(
            TE_AKA_PRONUNCIATION_POINTER,
            pronunciationReply("Kia ora Jandal, please how do you pronounce tangihanga", emptyList()),
        )
        assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("e hoa, how is tangihanga pronounced", emptyList()))
    }

    @Test
    fun lexicon_place_names_and_the_haka_route_on_android_regex() {
        PronunciationWords.ensureLoaded(InstrumentationRegistry.getInstrumentation().targetContext)
        assertEquals("Tauranga", PronunciationWords.spokenWordFor("tauranga"))
        assertEquals(
            "Here's how I say it: Tauranga. $TE_AKA_PRONUNCIATION_POINTER",
            pronunciationReply("how do you pronounce Tauranga", emptyList()),
        )
        assertEquals(TE_AKA_PRONUNCIATION_POINTER, pronunciationReply("how do you pronounce the haka", emptyList(), noLexicon, lexiconWords = { emptyList() }))
    }
}
