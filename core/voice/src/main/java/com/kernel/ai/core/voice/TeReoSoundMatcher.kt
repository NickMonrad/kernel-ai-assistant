package com.kernel.ai.core.voice

import java.text.Normalizer
import java.util.Locale

/**
 * Sound-alike recovery of te reo greetings and farewells after speech recognition (#2285).
 *
 * Speech-to-text hears "tēnā koe" as "tenor key", "tena coy" or "tina korua". The glossary
 * ([SttGlossary]) only fixes mishearings it lists exactly, so this matcher covers the rest. It runs
 * right after the glossary in [SelectableVoiceInputController], for every engine.
 *
 * How it works:
 * - Only the greetings and farewells from the #2271 vocabulary are in scope (about a dozen).
 * - Only a span of words at the start or the end of the transcript can be replaced, and only one span
 *   per call. A greeting in the middle of a sentence is never touched.
 * - Each heard span and each greeting become a phonetic key ([phoneticKey]): macrons folded, c and q
 *   read as k, ph and f read as h (both dropped), h and w dropped, every vowel read as one vowel, and
 *   doubled letters collapsed. Spaces are ignored, so "more ena" and "mōrena" have the same key.
 * - The heard key and the greeting key are compared with a weighted edit distance. A vowel-for-consonant
 *   substitution costs 2, other substitutions cost 1, and insertions and deletions cost 1. A match needs
 *   distance / longer key length <= 0.15, so one slip is allowed in a longer key and none in a short one.
 * - Where two spans match, the smaller distance wins, then the shorter span, then the start.
 * - Guards against English: a multi-word span must have at least as many words as the greeting, and a
 *   single heard word needs a key of at least six letters. So "care" never becomes "kia ora".
 *
 * Why sound matching and not MiniLM or Arctic Embed (owner decision, 13 Dec): embeddings measure meaning,
 * and a mishearing has none. "Tenor key" embeds near music, not near tēnā koe. Both models are trained
 * mostly on English, so te reo is split into weak word-pieces. Similarity between short garbled phrases is
 * noisy, and a threshold that catches the variants also lets English near-misses in. Arctic also loads
 * lazily and costs memory and tens to hundreds of milliseconds on each voice turn, on the same
 * memory-tight phones. A phonetic key plus edit distance needs no model, takes well under 1 ms, is
 * deterministic, and explains each decision ("2 edits after keying"). Meaning stays with the intent router
 * and Gemma: this matcher only recovers the spelling of the greeting.
 *
 * Only ICU-safe patterns are used here; this file has no regex (#1968).
 */
object TeReoSoundMatcher {

    private const val MIN_KEY_LENGTH = 4
    private const val MIN_SINGLE_WORD_KEY_LENGTH = 6
    private const val MAX_WORDS_IN_SPAN = 5

    /** A match needs distance * RATIO_DENOMINATOR <= RATIO_NUMERATOR * longer key, i.e. distance / longer <= 0.15. */
    private const val RATIO_NUMERATOR = 3
    private const val RATIO_DENOMINATOR = 20

    private const val VOWEL_KEY = 'a'

    private class Greeting(val canonical: String, val key: String, val words: Int)

    /** The #2271 greetings and farewells (W01-W12 in scripts/stt_te_reo_words.json), as spelt for display. */
    private val greetings: List<Greeting> = listOf(
        "tēnā koe",
        "tēnā kōrua",
        "tēnā koutou",
        "kia ora",
        "kia ora koutou",
        "mōrena",
        "ata mārie",
        "pō mārie",
        "nau mai haere mai",
        "ka kite anō",
        "e noho rā",
        "haere rā",
        "kia kaha",
    ).map { Greeting(canonical = it, key = phoneticKey(it), words = it.split(' ').size) }

    /**
     * Returns [text] with at most one greeting or farewell at its start or end corrected to its list spelling.
     * Returns [text] unchanged when nothing matches, when it is blank, or when it has no words.
     */
    fun correct(text: String): String {
        if (text.isBlank()) return text
        val normalised = Normalizer.normalize(text, Normalizer.Form.NFC)
        val words = wordRanges(normalised)
        if (words.isEmpty()) return text
        var best: Candidate? = null
        val maxSpan = minOf(MAX_WORDS_IN_SPAN, words.size)
        for (count in 1..maxSpan) {
            best = pick(best, candidate(normalised, words, from = 0, count = count, fromStart = true))
            best = pick(best, candidate(normalised, words, from = words.size - count, count = count, fromStart = false))
        }
        val match = best ?: return text
        val heard = normalised[match.start]
        val spelling = if (heard.isUpperCase()) {
            match.canonical.replaceFirstChar { it.titlecaseChar() }
        } else {
            match.canonical
        }
        return normalised.substring(0, match.start) + spelling + normalised.substring(match.end)
    }

    /** Phonetic key for [text]: letters only, folded, with spaces and punctuation removed. */
    internal fun phoneticKey(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD).lowercase(Locale.ROOT)
        val out = StringBuilder(decomposed.length)
        for (i in decomposed.indices) {
            val c = decomposed[i]
            if (!c.isLetter()) continue // combining macrons, spaces and punctuation
            if (c == 'h' || c == 'f' || c == 'w') continue
            if (c == 'p' && i + 1 < decomposed.length && decomposed[i + 1] == 'h') continue // ph reads as f: dropped
            val mapped = when (c) {
                'c', 'q' -> 'k'
                'a', 'e', 'i', 'o', 'u', 'y' -> VOWEL_KEY
                else -> c
            }
            if (out.isEmpty() || out[out.length - 1] != mapped) out.append(mapped)
        }
        return out.toString()
    }

    /** A span of heard words that matches a greeting. [start] and [end] are character offsets. */
    private class Candidate(
        val start: Int,
        val end: Int,
        val wordCount: Int,
        val distance: Int,
        val canonical: String,
        val fromStart: Boolean,
    )

    /** Smaller edit distance wins, then the shorter span, then the span at the start. */
    private fun pick(current: Candidate?, challenger: Candidate?): Candidate? {
        if (challenger == null) return current
        if (current == null) return challenger
        return when {
            challenger.distance != current.distance -> if (challenger.distance < current.distance) challenger else current
            challenger.wordCount != current.wordCount -> if (challenger.wordCount < current.wordCount) challenger else current
            else -> if (challenger.fromStart && !current.fromStart) challenger else current
        }
    }

    private fun candidate(text: String, words: List<IntRange>, from: Int, count: Int, fromStart: Boolean): Candidate? {
        val start = words[from].first
        val end = words[from + count - 1].last + 1
        val key = phoneticKey(text.substring(start, end))
        if (key.length < MIN_KEY_LENGTH) return null
        if (count == 1 && key.length < MIN_SINGLE_WORD_KEY_LENGTH) return null
        var best: Candidate? = null
        for (greeting in greetings) {
            if (count > 1 && count < greeting.words) continue
            val longer = maxOf(key.length, greeting.key.length)
            val distance = weightedDistance(key, greeting.key)
            if (distance * RATIO_DENOMINATOR > RATIO_NUMERATOR * longer) continue
            if (best == null || distance < best.distance) {
                best = Candidate(start, end, count, distance, greeting.canonical, fromStart)
            }
        }
        return best
    }

    private fun weightedDistance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val substitution = previous[j - 1] + substitutionCost(a[i - 1], b[j - 1])
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, substitution)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

    private fun substitutionCost(x: Char, y: Char): Int = when {
        x == y -> 0
        (x == VOWEL_KEY) != (y == VOWEL_KEY) -> 2
        else -> 1
    }

    /** Character ranges of each word: letters, digits and combining marks. Punctuation and spaces split words. */
    private fun wordRanges(text: String): List<IntRange> {
        val ranges = ArrayList<IntRange>()
        var i = 0
        while (i < text.length) {
            if (!isWordChar(text[i])) {
                i++
                continue
            }
            val start = i
            while (i < text.length && isWordChar(text[i])) i++
            ranges.add(start until i)
        }
        return ranges
    }

    private fun isWordChar(c: Char): Boolean =
        Character.isLetterOrDigit(c) || Character.getType(c) == Character.NON_SPACING_MARK.toInt()
}
