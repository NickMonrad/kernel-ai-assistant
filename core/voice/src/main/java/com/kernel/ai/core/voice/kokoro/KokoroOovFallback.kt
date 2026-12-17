package com.kernel.ai.core.voice.kokoro

import android.util.Log
import com.kernel.ai.core.voice.PronunciationLexicon

/**
 * Supplies phonemes for words phonemis silently drops (#2175). phonemis gives a word outside its lexicon no
 * phonemes and substitutes nothing, so Kokoro never says it. A dropped word gets English letter-to-sound
 * phonemes (macrons folded, common NZ English vowels); if that yields nothing, the word is spelled out letter by
 * letter. Only the word's length is logged when a fallback is used.
 */
internal object KokoroOovFallback {
    private const val TAG = "KokoroOovFallback"
    private const val SPAN_FIELDS = 4
    private const val VOWEL_LETTERS = "aeiou"

    /**
     * Phoneme characters that count as a vowel nucleus. A located word with none was dropped. Kokoro's en-gb
     * phonemis writes some diphthongs as capitals (Q in "road", W in "town"); without them common words re-spell.
     */
    private const val VOWEL_PHONEMES = "aeiouAIOQWYɑæʌəɛɪɔʊɜɚᵻɒɐ"

    private val WHITESPACE = Regex("\\s+")
    private val NON_ALNUM = Regex("[^a-z0-9]+")
    private val POSSESSIVE = Regex("['\u2019]s$")
    private val QUOTES = Regex("[\"'\u2018\u2019\u201C\u201D]")
    private val CAMEL_CASE = Regex("(\\p{Ll})(\\p{Lu})")
    private val TRAILING_PUNCTUATION = Regex("[^\\p{L}\\p{N}]+$")
    private val EDGE_PUNCTUATION = Regex("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$")

    /** Digraphs and trigraphs, longest first; matched at each position before single letters. */
    private val MULTI = listOf(
        "tion" to "ʃən", "sion" to "ʒən", "tch" to "ʧ", "dge" to "ʤ", "igh" to "aɪ",
        "ch" to "ʧ", "sh" to "ʃ", "th" to "θ", "ph" to "f", "wh" to "w", "ck" to "k", "ng" to "ŋ",
        "qu" to "kw", "gh" to "",
        "ee" to "i", "ea" to "i", "ie" to "i", "oo" to "u", "ew" to "u", "ou" to "aʊ", "ow" to "aʊ",
        "oi" to "ɔɪ", "oy" to "ɔɪ", "ai" to "eɪ", "ay" to "eɪ", "ei" to "eɪ", "au" to "ɔ", "aw" to "ɔ",
        "oa" to "oʊ", "ar" to "ɑɹ", "or" to "ɔɹ", "er" to "ɚ", "ir" to "ɚ", "ur" to "ɚ",
    )
    private val SHORT_VOWEL = mapOf('a' to "æ", 'e' to "ɛ", 'i' to "ɪ", 'o' to "ɑ", 'u' to "ʌ")
    private val LONG_VOWEL = mapOf('a' to "eɪ", 'e' to "i", 'i' to "aɪ", 'o' to "oʊ", 'u' to "ju")
    private val LETTER_NAMES = mapOf(
        'a' to "eɪ", 'b' to "bi", 'c' to "si", 'd' to "di", 'e' to "i", 'f' to "ɛf", 'g' to "ʤi", 'h' to "eɪʧ",
        'i' to "aɪ", 'j' to "ʤeɪ", 'k' to "keɪ", 'l' to "ɛl", 'm' to "ɛm", 'n' to "ɛn", 'o' to "oʊ", 'p' to "pi",
        'q' to "kju", 'r' to "ɑɹ", 's' to "ɛs", 't' to "ti", 'u' to "ju", 'v' to "vi", 'w' to "dʌbəlju",
        'x' to "ɛks", 'y' to "waɪ", 'z' to "zi",
    )
    private val DIGIT_NAMES = mapOf(
        '0' to "zɪɹoʊ", '1' to "wʌn", '2' to "tu", '3' to "θɹi", '4' to "fɔɹ", '5' to "faɪv", '6' to "sɪks",
        '7' to "sɛvən", '8' to "eɪt", '9' to "naɪn",
    )

    /**
     * Phonemes for [text] with every word phonemis dropped filled in. Words phonemis did not locate are
     * phonemised one at a time so no word is skipped. [phonemeOverride] (#2226) gives Kokoro's own phonemes for a
     * word, replacing phonemis's; it receives the word's core, without edge punctuation or a possessive "'s".
     * [phraseRuns] (#2498) gives the phrase overrides in [text]; each replaces the phonemes of its words together.
     * [onFallback] receives the length of each word that needed the fallback.
     */
    fun phonemize(
        phonemizer: KokoroPhonemizer,
        text: String,
        phonemeOverride: (word: String) -> String? = { null },
        phraseRuns: (text: String) -> List<PronunciationLexicon.PhonemeRun> = { emptyList() },
        onFallback: (wordLength: Int) -> Unit = ::logFallback,
    ): String {
        val raw = phonemizer.phonemize(text)
        val retry: (String) -> String? = { retryPhonemes(phonemizer, it) }
        if (raw.wordSpans.isNotEmpty()) {
            return fillLocated(text, raw, retry, phonemeOverride, phraseRuns(text), onFallback)
        }
        return text.split(WHITESPACE).filter { it.isNotEmpty() }.joinToString(" ") { word ->
            fillWord(word, phonemizer.phonemize(word).phonemes, retry, phonemeOverride, onFallback)
        }
    }

    private fun fillLocated(
        text: String,
        raw: PhonemizedText,
        retry: (String) -> String?,
        phonemeOverride: (String) -> String?,
        runs: List<PronunciationLexicon.PhonemeRun>,
        onFallback: (Int) -> Unit,
    ): String {
        val input = text.codePoints().toArray()
        val phonemes = raw.phonemes.codePoints().toArray()
        val spanCount = raw.wordSpans.size / SPAN_FIELDS
        // A phrase run starts at the span of its first word and covers as many spans as it has words (#2498).
        val runAt = HashMap<Int, PronunciationLexicon.PhonemeRun>()
        for (run in runs) {
            val first = (0 until spanCount).firstOrNull { coreStart(raw, it, input) == run.start } ?: continue
            val last = first + run.phonemes.size - 1
            if (last >= spanCount) continue
            // Exactly the phrase's words start inside the run. A span may carry punctuation before its word, and
            // after it.
            val lastStart = coreStart(raw, last, input)
            val nextStart = if (last + 1 < spanCount) coreStart(raw, last + 1, input) else Int.MAX_VALUE
            if (lastStart !in run.start until run.end || nextStart < run.end) continue
            // Letters or digits after the phrase (koutou's, koutou.com) would be dropped by the run: skip it, so the
            // words are spoken as they would be without a phrase entry.
            val lastEnd = wordRange(raw, last, input.size).second
            if ((run.end until lastEnd).any { Character.isLetterOrDigit(input[it]) }) continue
            if (runAt.keys.any { it in first..last }) continue
            runAt[first] = run
        }
        val out = StringBuilder(raw.phonemes.length + 16)
        var cursor = 0
        var span = 0
        while (span < spanCount) {
            val run = runAt[span]
            val width = run?.phonemes?.size ?: 1
            for (index in span until span + width) {
                val base = index * SPAN_FIELDS
                val start = raw.wordSpans[base + 2].coerceIn(cursor, phonemes.size)
                val end = (start + raw.wordSpans[base + 3]).coerceIn(start, phonemes.size)
                out.append(String(phonemes, cursor, start - cursor))
                val (wordStart, wordEnd) = wordRange(raw, index, input.size)
                val segment = String(phonemes, start, end - start)
                val token = run?.phonemes?.get(index - span)
                out.append(
                    if (token != null && token != PronunciationLexicon.KEEP_PHONEME) {
                        val lead = String(input, wordStart, coreStart(raw, index, input) - wordStart)
                        runPiece(lead, token, segment)
                    } else {
                        fillWord(String(input, wordStart, wordEnd - wordStart), segment, retry, phonemeOverride, onFallback)
                    },
                )
                cursor = end
            }
            span += width
        }
        out.append(String(phonemes, cursor, phonemes.size - cursor))
        return out.toString()
    }

    /** The code point range of the located word at [span], clamped to [size]. */
    private fun wordRange(raw: PhonemizedText, span: Int, size: Int): Pair<Int, Int> {
        val base = span * SPAN_FIELDS
        val start = raw.wordSpans[base].coerceIn(0, size)
        return start to (start + raw.wordSpans[base + 1]).coerceIn(start, size)
    }

    /** The code point index where the word at [span] starts: after any punctuation phonemis left before it. */
    private fun coreStart(raw: PhonemizedText, span: Int, input: IntArray): Int {
        val (start, end) = wordRange(raw, span, input.size)
        return (start until end).firstOrNull { Character.isLetterOrDigit(input[it]) } ?: end
    }

    /**
     * One word of a phrase override: the punctuation before the word in the text ([lead]), the word's phonemes, then
     * the punctuation phonemis emitted after the word. Phonemis also keeps leading punctuation in the segment, so only
     * the non-letters after the segment's last letter are taken: [lead] already supplies the leading ones.
     */
    private fun runPiece(lead: String, token: String, segment: String): String =
        lead + token + segment.takeLastWhile { !it.isLetter() && !it.isWhitespace() }

    /**
     * [segment] unchanged when it already has a vowel or the word has nothing speakable. Otherwise phonemis is retried
     * on the word with quotes stripped and CamelCase split, then letter-to-sound. A word whose spelled form is blank
     * keeps phonemis's segment, so a standalone "'s" still says "s". A phoneme override takes precedence over all of
     * that, and keeps the punctuation phonemis emitted for the word.
     */
    private fun fillWord(
        word: String,
        segment: String,
        retry: (String) -> String?,
        phonemeOverride: (String) -> String?,
        onFallback: (Int) -> Unit,
    ): String {
        // Keep the punctuation phonemis emitted for this word, so pauses at sentence ends survive.
        val punctuation = segment.filter { !it.isLetter() && !it.isWhitespace() }
        overrideFor(word, phonemeOverride)?.let { return it + punctuation }
        if (!hasSpeakableCharacter(word) || segment.any { it in VOWEL_PHONEMES }) return segment
        retry(word)?.let { return it.trim() + punctuation }
        val spoken = spokenForm(word)
        if (spoken.isBlank()) return segment
        onFallback(word.length)
        return spoken + punctuation
    }

    /** Kokoro's phonemes for [word]'s core; a possessive "'s" becomes "z" after them. Null when there is no override. */
    private fun overrideFor(word: String, phonemeOverride: (String) -> String?): String? {
        val core = word.replace(EDGE_PUNCTUATION, "")
        val possessive = POSSESSIVE.containsMatchIn(core.lowercase())
        val stem = if (possessive) core.dropLast(2) else core
        if (stem.isEmpty()) return null
        val phonemes = phonemeOverride(stem) ?: return null
        return if (possessive) phonemes + "z" else phonemes
    }

    /** phonemis's phonemes for [word] after quote removal, CamelCase splitting and trailing punctuation removal; null if that changes nothing or has no vowel. */
    private fun retryPhonemes(phonemizer: KokoroPhonemizer, word: String): String? {
        val cleaned = word.replace(QUOTES, "").replace(CAMEL_CASE, "$1 $2").replace(TRAILING_PUNCTUATION, "")
        if (cleaned.isBlank() || cleaned == word) return null
        return phonemizer.phonemize(cleaned).phonemes.takeIf { phonemes -> phonemes.any { it in VOWEL_PHONEMES } }
    }

    private fun hasSpeakableCharacter(word: String): Boolean =
        PronunciationLexicon.fold(word).any { it in 'a'..'z' || it in '0'..'9' }

    private fun spokenForm(word: String): String {
        val folded = PronunciationLexicon.fold(word).lowercase()
        val possessive = POSSESSIVE.containsMatchIn(folded)
        val stem = if (possessive) POSSESSIVE.replace(folded, "") else folded
        val parts = stem.split(NON_ALNUM).filter { it.isNotEmpty() }
        return parts.mapIndexed { index, part ->
            val possessiveSuffix = if (possessive && index == parts.lastIndex) "z" else ""
            letterToSound(part).ifEmpty { spellOut(part) } + possessiveSuffix
        }.joinToString(" ")
    }

    /**
     * Simple English letter-to-sound for a lowercase a-z part. Returns "" for a part with digits so the caller
     * spells it out. Known limits: no stress marks, no real morphology, no exceptions beyond the rules here.
     */
    private fun letterToSound(part: String): String {
        if (part.any { it !in 'a'..'z' }) return ""
        val silentE = part.length > 2 && part.last() == 'e' &&
            part[part.length - 2] !in VOWEL_LETTERS && part.dropLast(1).any { it in VOWEL_LETTERS }
        val body = if (silentE) part.dropLast(1) else part
        val out = StringBuilder()
        var i = 0
        while (i < body.length) {
            val multi = MULTI.firstOrNull { body.startsWith(it.first, i) }
            if (multi != null) {
                out.append(multi.second)
                i += multi.first.length
                continue
            }
            val doubled = i + 1 < body.length && body[i + 1] == body[i] && body[i] !in VOWEL_LETTERS
            out.append(letterSound(body, i, silentE))
            i += if (doubled) 2 else 1
        }
        return out.toString()
    }

    private fun letterSound(body: String, i: Int, silentE: Boolean): String {
        val c = body[i]
        val next = body.getOrNull(i + 1)
        val last = i == body.lastIndex
        val nextIsVowel = next != null && next in VOWEL_LETTERS
        return when (c) {
            in VOWEL_LETTERS -> when {
                silentE && i == body.length - 2 && next != null && !nextIsVowel -> LONG_VOWEL.getValue(c)
                c == 'a' && last -> "ə"
                else -> SHORT_VOWEL.getValue(c)
            }
            'y' -> if (i == 0 || nextIsVowel) "j" else "i"
            'c' -> if (next != null && next in "eiy") "s" else "k"
            'g' -> if (next != null && next in "eiy") "ʤ" else "ɡ"
            'h' -> if (last && i > 0 && body[i - 1] in VOWEL_LETTERS) "" else "h"
            's' -> if (i > 0 && body[i - 1] in VOWEL_LETTERS && nextIsVowel) "z" else "s"
            'x' -> "ks"
            'q' -> "k"
            'j' -> "ʤ"
            'r' -> "ɹ"
            else -> c.toString()
        }
    }

    private fun spellOut(part: String): String =
        part.mapNotNull { LETTER_NAMES[it] ?: DIGIT_NAMES[it] }.joinToString(" ")

    private fun logFallback(wordLength: Int) {
        Log.w(TAG, "phonemis dropped a word of $wordLength characters; used letter-to-sound fallback")
    }
}
