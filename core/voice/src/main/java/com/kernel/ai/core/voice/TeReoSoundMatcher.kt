package com.kernel.ai.core.voice

import java.text.Normalizer
import java.util.Locale

/**
 * Sound-alike recovery of longer te reo greetings after speech recognition (#2285).
 *
 * Speech-to-text sometimes hears "tēnā koe" as "tena coy" or "mōrena" as "more ena". [SttGlossary]
 * only fixes mishearings it lists exactly, so this matcher covers a few longer greetings that the
 * glossary cannot list. It runs once per final transcript, right after the glossary, in
 * [SelectableVoiceInputController]. It never runs on partial transcripts or in SlotReply mode.
 *
 * False swaps matter more than hits here. Ordinary English must never be rewritten, so the rules are strict:
 * - Scope: the longer greetings only (tēnā koe, tēnā kōrua, tēnā koutou, mōrena, ka kite anō,
 *   nau mai haere mai, pō mārie, ata mārie). Short greetings (kia ora, kia kaha, haere rā, e noho rā)
 *   are left to exact [SttGlossary] entries.
 * - Only a span of words at the start or end of the transcript can be replaced, and only one span per call.
 *   A greeting in the middle of a sentence is never touched.
 * - A span containing an English function word (are, a, it, my, you, the, to, too, no, ...) or a digit never matches.
 * - A single word matches only when it is the whole transcript. A multi-word span needs at least as many
 *   words as the greeting.
 * - Keys (see [phoneticKey]) keep h and w and keep each vowel's identity, so they are not folded away.
 *   Weighted cost: vowel-for-vowel 1, consonant-for-consonant 2, vowel-for-consonant 3, insert or delete 2.
 *   A greeting of one or two words must match its key exactly (key of 6 letters or more). A greeting of
 *   three or more words with a key of 9 letters or more may differ by at most one edit (cost 2).
 * - Not run while a slot or did-you-mean question is pending; see [GreetingMatchGate].
 *
 * Why sound matching and not MiniLM or Arctic Embed (owner decision, 13 Dec): embeddings measure meaning,
 * and a mishearing has none. Both models are mostly English, so te reo splits into weak word-pieces.
 * Thresholds that catch the variants also let English near-misses in. Arctic also costs memory and tens to
 * hundreds of ms per voice turn, on the same memory-tight phones. A phonetic key plus edit distance is
 * deterministic, explainable, takes well under a millisecond, and needs no model. Meaning stays with the
 * intent router and Gemma: this matcher only recovers the spelling of a greeting.
 *
 * Only ICU-safe patterns are used here; this file has no regex (#1968).
 */
object TeReoSoundMatcher {

    private const val MIN_KEY_LENGTH = 4
    private const val EXACT_ONLY_KEY_LENGTH = 6
    private const val ONE_EDIT_KEY_LENGTH = 9
    private const val MAX_WORDS_IN_SPAN = 5

    private const val COST_VOWEL_FOR_VOWEL = 1
    private const val COST_CONSONANT_FOR_CONSONANT = 2
    private const val COST_VOWEL_FOR_CONSONANT = 3
    private const val COST_INSERT_OR_DELETE = 2
    private const val ONE_EDIT_BUDGET = 2

    /** English function words. A span that contains any of them never matches. */
    private val FUNCTION_WORDS = setOf(
        "are", "a", "an", "it", "eh", "my", "you", "now", "on", "in", "the", "to", "is", "of", "me", "and",
        "i", "too", "no", "at", "or", "for", "ann",
    )

    private class Greeting(val canonical: String, val key: String, val words: Int)

    /** The longer #2271 greetings the matcher covers, spelt for display. */
    private val greetings: List<Greeting> = listOf(
        "tēnā koe",
        "tēnā kōrua",
        "tēnā koutou",
        "mōrena",
        "ka kite anō",
        "nau mai haere mai",
        "pō mārie",
        "ata mārie",
    ).map { Greeting(canonical = it, key = phoneticKey(it), words = it.split(' ').size) }

    /**
     * Returns [text] with at most one greeting at its start or end corrected to its list spelling.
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
            val head = words[count - 1]
            if (isBlocked(normalised, head)) break
            best = pick(best, candidate(normalised, words, from = 0, count = count, fromStart = true, whole = words.size == 1))
        }
        for (count in 1..maxSpan) {
            val tail = words[words.size - count]
            if (isBlocked(normalised, tail)) break
            best = pick(best, candidate(normalised, words, from = words.size - count, count = count, fromStart = false, whole = words.size == 1))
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

    /**
     * Phonetic key for [text]: letters only, lowercase, macrons folded. ph reads as f and wh as w; c and q read
     * as k; y reads as i; doubled letters collapse. h, w and each vowel keep their identity.
     */
    internal fun phoneticKey(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD).lowercase(Locale.ROOT)
        val out = StringBuilder(decomposed.length)
        var i = 0
        while (i < decomposed.length) {
            val c = decomposed[i]
            val next = if (i + 1 < decomposed.length) decomposed[i + 1] else ' '
            i++
            if (!c.isLetter()) continue // combining macrons, spaces and punctuation
            val mapped: Char = when {
                c == 'p' && next == 'h' -> { i++; 'f' }
                c == 'w' && next == 'h' -> { i++; 'w' }
                c == 'c' || c == 'q' -> 'k'
                c == 'y' -> 'i'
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
        val cost: Int,
        val canonical: String,
        val fromStart: Boolean,
    )

    /** Lowest cost wins, then the shorter span, then the span at the start. */
    private fun pick(current: Candidate?, challenger: Candidate?): Candidate? {
        if (challenger == null) return current
        if (current == null) return challenger
        return when {
            challenger.cost != current.cost -> if (challenger.cost < current.cost) challenger else current
            challenger.wordCount != current.wordCount -> if (challenger.wordCount < current.wordCount) challenger else current
            else -> if (challenger.fromStart && !current.fromStart) challenger else current
        }
    }

    private fun candidate(
        text: String,
        words: List<IntRange>,
        from: Int,
        count: Int,
        fromStart: Boolean,
        whole: Boolean,
    ): Candidate? {
        if (count == 1 && !whole) return null
        val start = words[from].first
        val end = words[from + count - 1].last + 1
        val key = phoneticKey(text.substring(start, end))
        if (key.length < MIN_KEY_LENGTH) return null
        var best: Candidate? = null
        for (greeting in greetings) {
            if (count > 1 && count < greeting.words) continue
            val cost = weightedCost(key, greeting.key)
            if (!withinBudget(cost, greeting.key.length, greeting.words)) continue
            if (best == null || cost < best.cost) {
                best = Candidate(start, end, count, cost, greeting.canonical, fromStart)
            }
        }
        return best
    }

    /**
     * A greeting of three or more words with a key of 9 or more letters may cost one edit. Every other
     * greeting with a key of 6 or more letters must match exactly, so two-word names such as "Tina Correa"
     * never become "tēnā kōrua".
     */
    private fun withinBudget(cost: Int, greetingKeyLength: Int, greetingWords: Int): Boolean = when {
        greetingWords >= 3 && greetingKeyLength >= ONE_EDIT_KEY_LENGTH -> cost <= ONE_EDIT_BUDGET
        greetingKeyLength >= EXACT_ONLY_KEY_LENGTH -> cost == 0
        else -> false
    }

    private fun weightedCost(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it * COST_INSERT_OR_DELETE }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i * COST_INSERT_OR_DELETE
            for (j in 1..b.length) {
                val substitution = previous[j - 1] + substitutionCost(a[i - 1], b[j - 1])
                current[j] = minOf(
                    previous[j] + COST_INSERT_OR_DELETE,
                    current[j - 1] + COST_INSERT_OR_DELETE,
                    substitution,
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

    private fun substitutionCost(x: Char, y: Char): Int = when {
        x == y -> 0
        isVowel(x) && isVowel(y) -> COST_VOWEL_FOR_VOWEL
        !isVowel(x) && !isVowel(y) -> COST_CONSONANT_FOR_CONSONANT
        else -> COST_VOWEL_FOR_CONSONANT
    }

    private fun isVowel(c: Char): Boolean = c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u'

    /** A word that stops a span from growing: a digit, or an English function word. */
    private fun isBlocked(text: String, word: IntRange): Boolean {
        val raw = text.substring(word.first, word.last + 1)
        if (raw.any { it.isDigit() }) return true
        return raw.lowercase(Locale.ROOT) in FUNCTION_WORDS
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
