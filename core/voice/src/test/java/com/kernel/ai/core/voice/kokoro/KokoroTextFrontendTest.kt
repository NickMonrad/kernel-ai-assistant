package com.kernel.ai.core.voice.kokoro

import com.kernel.ai.core.voice.SpeechCardText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KokoroTextFrontendTest {
    @Test
    fun en_gb_expands_contractions_the_british_lexicon_reads_wrongly() {
        // The en-gb lexicon reads "I'll" as "ill" (#2116 comment: "I remind you"), so it must be expanded.
        assertEquals(
            "I will remind you",
            KokoroTextFrontend.phonemizerInput("I'll remind you", NativeKokoroPhonemizer.LOCALE_EN_GB, false),
        )
    }

    @Test
    fun en_gb_expands_only_the_owner_picked_contractions() {
        // Owner's picks by ear (Kokoro Emma, en-gb, 18 Dec 2026, #2728): 'll, I'm, don't and doesn't expand.
        assertEquals(
            "I will stop. I am late. We will go. I do not stop. It does not work.",
            KokoroTextFrontend.phonemizerInput(
                "I'll stop. I'm late. We'll go. I don't stop. It doesn't work.",
                NativeKokoroPhonemizer.LOCALE_EN_GB,
                false,
            ),
        )
    }

    @Test
    fun en_gb_expands_will_for_any_subject() {
        assertEquals(
            "You will be fine. She will call.",
            KokoroTextFrontend.expandContractions("You'll be fine. She'll call."),
        )
    }

    @Test
    fun en_gb_expands_capitalised_forms_keeping_their_capital() {
        assertEquals(
            "I am here. Do not go. Does not matter.",
            KokoroTextFrontend.expandContractions("I'm here. Don't go. Doesn't matter."),
        )
    }

    @Test
    fun en_gb_expands_curly_apostrophes() {
        assertEquals(
            "I will remind you. I am here. Do not go. It does not work.",
            KokoroTextFrontend.expandContractions("I\u2019ll remind you. I\u2019m here. Don\u2019t go. It doesn\u2019t work."),
        )
    }

    @Test
    fun en_gb_keeps_every_other_contraction_as_written() {
        val kept = "I can't stop. We won't stop. You shan't pass. I didn't stop. It isn't fine. " +
            "They wasn't there. You're late. We've got it. They'd know. Can't, won't, shan't."
        assertEquals(kept, KokoroTextFrontend.expandContractions(kept))
    }

    @Test
    fun en_gb_keeps_other_contractions_with_curly_apostrophes() {
        val kept = "I can\u2019t stop. We won\u2019t stop. You\u2019re late. We\u2019ve got it."
        assertEquals(kept, KokoroTextFrontend.expandContractions(kept))
    }

    @Test
    fun speech_card_line_break_after_closing_quote_adds_no_full_stop() {
        // #2177: `wings."` followed by a line break gained a second full stop before the next sentence.
        assertEquals(
            "He said not wings.\" Next",
            KokoroTextFrontend.phonemizerInput(
                SpeechCardText.speakable("He said not wings.\"\nNext"),
                NativeKokoroPhonemizer.LOCALE_EN_GB,
                false,
            ),
        )
    }

    @Test
    fun en_us_keeps_the_contraction_because_its_lexicon_reads_it_correctly() {
        assertEquals(
            "I'll remind you",
            KokoroTextFrontend.phonemizerInput("I'll remind you", NativeKokoroPhonemizer.LOCALE_EN_US, false),
        )
    }

    @Test
    fun card_cleaning_and_number_normalisation_run_before_the_phonemiser() {
        assertEquals(
            "It happened in nineteen ninety nine. " +
                "Monday the twenty third of November: twenty seven degrees, ninety two percent rain.",
            KokoroTextFrontend.phonemizerInput(
                "It happened in 1999. Mon 23 Nov: 27°C, 92% rain.",
                NativeKokoroPhonemizer.LOCALE_EN_US,
                false,
            ),
        )
    }

    @Test
    fun macron_vowels_reach_phonemis_as_plain_vowels_in_both_normal_forms() {
        // phonemis drops macron words, and its lexicon knows the plain spellings (Māori, whānau, kākāpō, Whangārei).
        // A decomposed macron (a + U+0304) must fold the same way as the precomposed letter.
        assertEquals(
            "Maori whanau kakapo Whangarei Maori",
            KokoroTextFrontend.phonemizerInput(
                "Māori whānau kākāpō Whangārei Ma\u0304ori",
                NativeKokoroPhonemizer.LOCALE_EN_GB,
                false,
            ),
        )
    }
}
