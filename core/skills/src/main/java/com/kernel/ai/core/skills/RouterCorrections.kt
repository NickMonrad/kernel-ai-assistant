package com.kernel.ai.core.skills

/**
 * Pattern `pattern:self_correction` (#2659, catalogue 16 Dec 2026): the last value wins. A speaker corrects a time or
 * duration they have just said: "set an alarm for 6 no sorry 7" is "set an alarm for 7".
 *
 * The rule runs per clause, inside `QuickIntentRouter.routeSingle`, and only changes the time slot of an alarm, timer
 * or reminder. It never rewrites the user's text for any other intent: payloads (texts, emails, memories, notes, calls,
 * media queries, list items, sums) keep the words the user said, and so does any hand-off to the model.
 *
 * The rule. The correction markers are "no sorry", "I mean" and "actually", said mid-utterance. The text after the last
 * marker must be only a value, with an optional unit and meridiem ("7", "make it fifteen", "7pm", "fifteen minutes").
 * The value it replaces must sit at the END of the text before the marker, right after a time preposition ("for",
 * "at", "until", "till", "by", "past"), so "for no one" or "for the big one" or "at 5 to take 2 pills" are never
 * corrected. The whole value ("6.30", "ten minutes") is replaced; the unit and meridiem are kept unless the correction
 * gives its own. Each applied correction removes one marker, so the loop ends. Inputs over the paste limit are never
 * corrected.
 *
 * Android ICU-safe: no lookbehind, no inline flags, no Unicode character class (#1968).
 */
internal object RouterCorrections {

    /** A value that a time slot can take: digits (with a clock colon or point), or a spoken number up to sixty. */
    private const val VALUE =
        "(?:\\d{1,2}(?:[:.]\\d{2})?" +
            "|(?:twenty|thirty|forty|fifty|sixty)(?:[\\s-]+(?:one|two|three|four|five|six|seven|eight|nine))?" +
            "|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen" +
            "|sixteen|seventeen|eighteen|nineteen|twenty)"

    /** A duration unit after a value ("ten minutes"). */
    private const val UNIT = "(?:\\s+(?:seconds?|minutes?|mins?|hours?|hrs?)\\b)"

    /** A meridiem after a clock value ("7pm", "7 am"). */
    private const val MERIDIEM = "(?:\\s*(?:a\\.m\\.|p\\.m\\.|am|pm))"

    /** Day words that may follow the time in the text before a marker ("for 6 tomorrow"); they are kept as typed. */
    private const val DAY_SUFFIX = "(?:\\s+(?:today|tomorrow|tonight|morning|afternoon|evening|night))*"

    /** The correction marker, said mid-utterance: "no sorry", "I mean" or "actually", then the corrected value. */
    private val MARKER_RE = Regex("\\s(?:no,?\\s+sorry|i\\s+mean|actually)\\b,?\\s*", RegexOption.IGNORE_CASE)

    /**
     * The time slot at the end of the text before a marker: a time preposition (or an earlier marker word, so a chain of
     * corrections works: "6 no sorry 7 actually 8"), the value (group 1), an optional unit (group 2), an optional
     * meridiem (group 3) and an optional day word (group 4).
     */
    private val SLOT_AT_END_RE = Regex(
        "(?:^|\\s)(?:for|at|until|till|by|past|sorry|mean|actually)\\s+($VALUE)($UNIT)?($MERIDIEM)?($DAY_SUFFIX)$",
        RegexOption.IGNORE_CASE,
    )

    /**
     * A value-only correction: optional filler ("make it", "it's", "at", "for"), then the value (group 1), an optional
     * unit (group 2), an optional meridiem (group 3) and an optional "instead". Anything else after a marker is not a
     * correction.
     */
    private val CORRECTION_RE = Regex(
        "^(?:(?:make\\s+it|it['\\u2019]s|it\\s+is|at|for|to|just|say)\\s+)*($VALUE)($UNIT)?($MERIDIEM)?(?:\\s+instead)?[.!?]?$",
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
        if (value.all { it.isDigit() || it == ':' || it == '.' }) return value
        val words = value.lowercase().split(Regex("[\\s-]+"))
        return words.sumOf { NUMBER_WORDS[it] ?: 0 }.toString()
    }

    /**
     * [input] with each self-correction of a time slot applied. Input with no marker, a tail that is not a value, or a
     * marker with no time slot before it comes back unchanged (trimmed). Input over [RouterClauses.PASTE_CHARS] is
     * returned unchanged: it is a paste, not a dictated command.
     */
    fun resolve(input: String): String {
        val start = input.trim()
        if (start.length > RouterClauses.PASTE_CHARS) return start
        var text = start
        while (true) {
            val marker = MARKER_RE.findAll(text).lastOrNull() ?: return text
            val head = text.substring(0, marker.range.first).trimEnd(',', ';')
            val tail = text.substring(marker.range.last + 1).trim()
            val correction = CORRECTION_RE.matchEntire(tail) ?: return text
            val slot = SLOT_AT_END_RE.find(head) ?: return text
            val value = slot.groups[1] ?: return text
            // A unit or meridiem the correction does not give keeps the one the replaced value had.
            val unit = correction.groups[2]?.value ?: slot.groups[2]?.value ?: ""
            val meridiem = correction.groups[3]?.value ?: slot.groups[3]?.value ?: ""
            val daySuffix = slot.groups[4]?.value ?: ""
            text = head.substring(0, value.range.first) + digits(correction.groupValues[1]) + unit + meridiem + daySuffix
        }
    }
}
