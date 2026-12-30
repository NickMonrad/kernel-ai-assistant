package com.kernel.ai.core.memory

import java.text.Normalizer

/**
 * Name folding shared by saved nicknames and contact names (#3004, #3013). The repository and the contact
 * lookup in core:skills both use it, so they agree on what counts as the same name.
 */
object ContactNameFolding {
    private val separators = Regex("[\\s\\-\u2010\u2011\u2012\u2013]+")

    /**
     * Matching key: NFD, then combining marks removed only after a Latin letter (so Japanese voiced marks and
     * Devanagari vowel signs stay), lowercase, and hyphens and spaces as one space. A text that would fold to
     * nothing keeps its spelling key, so a marks-only text never equals another.
     */
    fun fold(text: String): String {
        val folded = dropLatinMarks(Normalizer.normalize(text, Normalizer.Form.NFD))
            .lowercase()
            .replace(separators, " ")
            .trim()
        return folded.ifEmpty { spelling(text) }
    }

    /** Spelling key: NFC, lowercase, hyphens and spaces as one space. Accents still count. */
    fun spelling(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFC)
            .lowercase()
            .replace(separators, " ")
            .trim()

    private fun dropLatinMarks(nfd: String): String {
        val out = StringBuilder(nfd.length)
        var afterLatin = false
        for (cp in nfd.codePoints().toArray()) {
            val isMark = Character.getType(cp) == Character.NON_SPACING_MARK.toInt()
            if (isMark && afterLatin) continue
            out.appendCodePoint(cp)
            afterLatin = Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN
        }
        return out.toString()
    }
}
