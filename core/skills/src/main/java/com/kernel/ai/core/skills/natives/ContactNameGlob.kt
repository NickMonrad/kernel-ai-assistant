package com.kernel.ai.core.skills.natives

import java.text.Normalizer

/**
 * The name filter for the contacts provider (#2980, review r5).
 *
 * The provider's `LIKE` folds case for all scripts but not accents, so a term "marama" never matches the stored name
 * "Mārama": the scorer folds accents, but it never receives the row. `GLOB` is case-sensitive, but a character class lists every form of a
 * letter, so each term becomes a pattern that matches the letters with or without their accents and in either case.
 * The term still has to appear letter for letter, so "rama" stays a fragment and never matches "Mārama" whole.
 *
 * Why this and not the alternatives: a filter URI does its own name normalising, which is undocumented and varies by
 * Android version and phone maker; a scan that reads every display name and folds in Kotlin reads all contacts on every
 * lookup. This keeps the provider's own prefilter, so the cost stays as it was.
 */
internal object ContactNameGlob {

    /** Every form of each letter a-z, in both cases: "a" → "aAàÀáÁ…". Built once from the Latin blocks. */
    private val formsByLetter: Map<Char, String> by lazy { buildForms() }

    /** A GLOB pattern for one search term: the term anywhere in the name, accents and case ignored. */
    fun pattern(term: String): String = buildString {
        append('*')
        // A `*` between letters lets a decomposed name ("a" + combining mark) match; the scorer still decides on whole words.
        for (ch in term) {
            append(charClass(ch))
            append('*')
        }
    }

    private fun charClass(ch: Char): String = when (ch) {
        '*' -> "[*]"
        '?' -> "[?]"
        '[' -> "[[]"
        else -> formsByLetter[ch.lowercaseChar()]?.let { "[$it]" }
            ?: setOf(ch, ch.lowercaseChar(), ch.uppercaseChar()).let { forms ->
                // A letter with no accent class keeps both cases of the character the user typed (review r6 L2).
                if (forms.size == 1) ch.toString() else "[${forms.joinToString("")}]"
            }
    }

    private fun buildForms(): Map<Char, String> {
        val forms = LinkedHashMap<Char, LinkedHashSet<Char>>()
        ('a'..'z').forEach { letter ->
            forms.getOrPut(letter) { linkedSetOf() }.addAll(listOf(letter, letter.uppercaseChar()))
        }
        val blocks = listOf(0x00C0..0x024F, 0x1E00..0x1EFF)
        for (block in blocks) {
            for (cp in block) {
                val text = String(Character.toChars(cp))
                val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
                if (decomposed.length < 2) continue
                val base = decomposed[0].lowercaseChar()
                if (base !in 'a'..'z') continue
                val set = forms.getOrPut(base) { linkedSetOf() }
                for (variant in listOf(text, text.lowercase(), text.uppercase())) {
                    if (variant.length == 1) set.add(variant[0])
                }
            }
        }
        return forms.mapValues { (_, set) -> set.joinToString("") }
    }
}
