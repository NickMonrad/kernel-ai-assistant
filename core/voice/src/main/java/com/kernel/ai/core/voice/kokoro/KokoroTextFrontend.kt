package com.kernel.ai.core.voice.kokoro

import com.kernel.ai.core.voice.EnglishSpeechTextNormaliser
import com.kernel.ai.core.voice.PronunciationLexicon
import com.kernel.ai.core.voice.PronunciationLexicon.Accent
import com.kernel.ai.core.voice.PronunciationLexicon.Engine
import com.kernel.ai.core.voice.SpeechCardText
import java.text.Normalizer

/** Text preparation for the Kokoro phonemiser, applied after [SpeechCardText.speakable] and number normalisation. */
internal object KokoroTextFrontend {
    /**
     * Normalised text for [locale]'s phonemiser. The pronunciation lexicon's respellings apply before number
     * normalisation, as they do for Sherpa (#2175). Macron vowels then fold to plain ones: phonemis drops words with
     * macrons, but its lexicon knows the plain spellings (#2175). en-gb expands contractions because the en-gb lexicon
     * reads "I'll" as "ˌIl" (ill), so British voices said "I remind you" for "I'll remind you" (#2116, #2117). en-us
     * keeps its lexicon's reading, which the owner judged correct, so its text is unchanged.
     *
     * en-gb expands only the contractions the owner heard misread (picks by ear, Kokoro Emma, en-gb, 18 Dec 2026, on
     * #2728): 'll, I'm, don't and doesn't. Every other contraction stays as written.
     */
    fun phonemizerInput(text: String, locale: String, twentyFourHour: Boolean): String {
        val spoken = foldMacrons(
            PronunciationLexicon.apply(SpeechCardText.speakable(text), Engine.KOKORO, accentOf(locale)),
        )
        val normalised = separateJoinedWords(EnglishSpeechTextNormaliser.normalize(spoken, twentyFourHour))
        return if (locale == NativeKokoroPhonemizer.LOCALE_EN_GB) expandContractions(normalised) else normalised
    }

    /** The accent a Kokoro locale speaks: en-gb is GB, en-us is US. Other locales have none. */
    internal fun accentOf(locale: String): Accent? = when (locale) {
        NativeKokoroPhonemizer.LOCALE_EN_GB -> Accent.GB
        NativeKokoroPhonemizer.LOCALE_EN_US -> Accent.US
        else -> null
    }

    /**
     * Makes each piece of a hyphen- or slash-joined token its own word. phonemis drops the pieces it does not
     * know, such as "ee" in the respelling "Pit-oh-nee", and keeps the rest, so only a word boundary lets the
     * fallback see each piece (#2175).
     */
    internal fun separateJoinedWords(text: String): String = text.replace(JOINED_PIECES, " ")

    /** phonemis drops words with macron vowels (#2175); the plain spelling is what its lexicon knows. */
    internal fun foldMacrons(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)
        .replace(MACRON_VOWEL) { PLAIN_VOWEL.getValue(it.value[0]).toString() }

    private val JOINED_PIECES = Regex("(?<=\\p{L})[-\u2013/](?=\\p{L})")
    private val MACRON_VOWEL = Regex("[āēīōūĀĒĪŌŪ]")
    private val PLAIN_VOWEL = mapOf(
        'ā' to 'a', 'ē' to 'e', 'ī' to 'i', 'ō' to 'o', 'ū' to 'u',
        'Ā' to 'A', 'Ē' to 'E', 'Ī' to 'I', 'Ō' to 'O', 'Ū' to 'U',
    )
    private val WILL = Regex("\\b([A-Za-z]+)['\u2019]ll\\b")
    private val AM = Regex("\\bI['\u2019]m\\b")
    private val DO_NOT = Regex("\\b(do|does)n['\u2019]t\\b", RegexOption.IGNORE_CASE)

    internal fun expandContractions(text: String): String = text
        .replace(WILL) { match -> "${match.groupValues[1]} will" }
        .replace(AM, "I am")
        .replace(DO_NOT) { match ->
            val expanded = "${match.groupValues[1].lowercase()} not"
            if (match.value[0].isUpperCase()) expanded.replaceFirstChar { it.uppercaseChar() } else expanded
        }
}
