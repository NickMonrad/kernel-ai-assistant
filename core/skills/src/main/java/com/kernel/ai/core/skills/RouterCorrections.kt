package com.kernel.ai.core.skills

/**
 * Pattern `pattern:self_correction` (#2659, catalogue 16 Dec 2026): the last value wins. A speaker corrects a value they
 * have just said: "set an alarm for 6 no sorry 7" is "set an alarm for 7". Runs on the lead-stripped input, before the
 * clause split, so every later step sees the corrected text.
 *
 * The rule. The correction markers are "no sorry", "I mean" and "actually", said mid-utterance. When the text after the
 * last marker is only a value ("7", "make it fifteen", "fifteen minutes"), the last value before the marker is replaced
 * by it. Any other tail (a command, a longer sentence) leaves the input unchanged, so a real "actually" stays as typed.
 * Each applied correction removes one marker, so the loop ends.
 *
 * Android ICU-safe: no lookbehind, no inline flags, no Unicode character class (#1968).
 */
internal object RouterCorrections {

    /** A value that a slot can take: digits (with an optional clock colon), or a spoken number up to sixty. */
    private const val VALUE =
        "(?:\\d{1,2}(?::\\d{2})?" +
            "|(?:twenty|thirty|forty|fifty|sixty)(?:[\\s-]+(?:one|two|three|four|five|six|seven|eight|nine))?" +
            "|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen" +
            "|sixteen|seventeen|eighteen|nineteen|twenty)"

    /** A duration unit after a value ("ten minutes"). */
    private const val UNIT = "(?:\\s+(?:seconds?|minutes?|mins?|hours?|hrs?)\\b)"

    /** The correction marker, said mid-utterance: "no sorry", "I mean" or "actually", then the corrected value. */
    private val MARKER_RE = Regex("\\s(?:no,?\\s+sorry|i\\s+mean|actually)\\b,?\\s*", RegexOption.IGNORE_CASE)

    /** The value and its unit in the text before a marker: the candidates the correction replaces. */
    private val HEAD_VALUE_RE = Regex("\\b($VALUE\\b)($UNIT)?", RegexOption.IGNORE_CASE)

    /**
     * A value-only correction: optional filler ("make it", "it's", "at", "for"), then the value, an optional unit and an
     * optional "instead". Anything else after a marker is not a correction.
     */
    private val CORRECTION_RE = Regex(
        "^(?:(?:make\\s+it|it['\\u2019]s|it\\s+is|at|for|to|just|say)\\s+)*($VALUE\\b)($UNIT)?(?:\\s+instead)?[.!?]?$",
        RegexOption.IGNORE_CASE,
    )

    private val NUMBER_WORDS: Map<String, Int> = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
        "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16,
        "seventeen" to 17, "eighteen" to 18, "nineteen" to 19, "twenty" to 20, "thirty" to 30, "forty" to 40,
        "fifty" to 50, "sixty" to 60,
    )

    /** The value as digits, so the routing regexes (which read digits) take a spoken correction: "fifteen" → "15". */
    private fun digits(value: String): String {
        if (value.all { it.isDigit() || it == ':' }) return value
        val words = value.lowercase().split(Regex("[\\s-]+"))
        return words.sumOf { NUMBER_WORDS[it] ?: 0 }.toString()
    }

    /**
     * [input] with each self-correction applied. Input with no marker, or whose tail after the last marker is not a value,
     * comes back unchanged (trimmed).
     */
    fun resolve(input: String): String {
        var text = input.trim()
        while (true) {
            val marker = MARKER_RE.findAll(text).lastOrNull() ?: return text
            val head = text.substring(0, marker.range.first).trimEnd(',', ';')
            val tail = text.substring(marker.range.last + 1).trim()
            val correction = CORRECTION_RE.matchEntire(tail) ?: return text
            val target = HEAD_VALUE_RE.findAll(head).lastOrNull() ?: return text
            // A unit that the correction does not give keeps the unit of the value it replaces ("ten minutes" → "fifteen minutes").
            val unit = correction.groups[2]?.value ?: target.groups[2]?.value ?: ""
            val replacement = digits(correction.groupValues[1]) + unit
            text = head.substring(0, target.range.first) + replacement + head.substring(target.range.last + 1)
        }
    }
}
