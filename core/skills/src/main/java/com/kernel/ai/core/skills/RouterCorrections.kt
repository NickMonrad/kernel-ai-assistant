package com.kernel.ai.core.skills

/**
 * Pattern `pattern:self_correction` (#2659, catalogue 16 Dec 2026; #2749): the last value wins. A speaker corrects a time
 * or duration they have just said: "set an alarm for 6 no sorry 7" is "set an alarm for 7".
 *
 * The rule runs per clause, inside `QuickIntentRouter.routeSingle`, and only changes the time slot of an alarm, timer
 * or reminder. It never rewrites the user's text for any other intent: payloads (texts, emails, memories, notes, calls,
 * media queries, list items, sums) keep the words the user said, and so does any hand-off to the model.
 *
 * The rule. The correction markers are "sorry", "no actually", "I meant" and "actually" (owner ruling, 19 Dec 2026: the
 * extra markers are in). A run of markers is one marker, in any order, with or without commas ("no, sorry, I meant").
 * A bare "no" is not a marker: it needs "sorry", "actually" or "I meant" in the same run. The text after the last marker
 * starts with a value, with an optional unit and meridiem ("7", "make it fifteen", "7pm", "fifteen minutes"). Anything
 * after the value is kept as the rest of the command: a sign-off ("7, thanks"), a day ("7 tomorrow") or the task
 * ("7 to call mum").
 * The value it replaces must sit at the END of the text before the marker, right after a time preposition ("for",
 * "at", "in", "until", "till", "by", "past"), so "for no one" or "for the big one" or "at 5 to take 2 pills" are never
 * corrected. A full stop before the marker ends the head ("set an alarm for 6. Actually 7."). The whole value ("6.30",
 * "ten minutes") is replaced; the unit and meridiem are kept unless the correction gives its own. Each applied
 * correction removes one marker, so the loop ends. Inputs over the paste limit are never corrected.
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

    /**
     * A run of correction markers, said mid-utterance. The run must hold at least one of "sorry", "actually" or "I meant"
     * (the lookahead), so a lone "no" is never a marker: "set an alarm for 6 no 7" is not corrected, and a dictated
     * "text mum no I can't make it" keeps its words.
     */
    internal val MARKER_RE = Regex(
        "\\s(?=(?:(?:no|sorry|actually|i\\s+mean(?:t)?)\\b,?\\s*)*(?:sorry|actually|i\\s+mean(?:t)?)\\b)" +
            "(?:(?:no|sorry|actually|i\\s+mean(?:t)?)\\b,?\\s*)+",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The time slot at the end of the text before a marker: a time preposition (or an earlier marker word, so a chain of
     * corrections works: "6 no sorry 7 actually 8"), the value (group 1), an optional unit (group 2), an optional
     * meridiem (group 3) and an optional day word (group 4).
     */
    private val SLOT_AT_END_RE = Regex(
        "(?:^|\\s)(?:for|at|in|until|till|by|past|sorry|mean|meant|actually)\\s+($VALUE)($UNIT)?($MERIDIEM)?($DAY_SUFFIX)$",
        RegexOption.IGNORE_CASE,
    )

    /**
     * A value-first correction: optional filler ("make it", "it's", "at", "for"), then the value (group 1), an optional
     * unit (group 2), an optional meridiem (group 3) and an optional "instead". Group 4 is the rest of the command after
     * the value (a sign-off, a day or the task), kept as typed. The value must end at a word boundary.
     */
    private val CORRECTION_RE = Regex(
        "^(?:(?:make\\s+it|it['\\u2019]s|it\\s+is|at|for|to|just|say)\\s+)*($VALUE)($UNIT)?($MERIDIEM)?(?:\\s+instead)?(?!\\w)(.*)$",
        RegexOption.IGNORE_CASE,
    )

    /** The rest of a correction that holds a digit, a number word, a unit, a preposition or a marker word. */
    private val REST_AMBIGUOUS_RE = Regex(
        "\\d|\\b(?:at|for|in|by|until|till|past|no|sorry|actually|mean|meant|minutes?|hours?|seconds?|mins?|hrs?|" +
            "one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|" +
            "seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty)\\b",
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
     * True when [input] still holds a correction that [resolve] declines: a marker, a value and a time slot line up, but the
     * rest of the correction is ambiguous ("6 actually 7 at 8 pm"). The caller falls through; the uncorrected value never runs.
     */
    fun declines(input: String): Boolean {
        val text = input.trim()
        if (text.length > RouterClauses.PASTE_CHARS) return false
        val marker = MARKER_RE.findAll(text).lastOrNull() ?: return false
        val head = text.substring(0, marker.range.first).trimEnd(',', ';', '.')
        val tail = text.substring(marker.range.last + 1).trim()
        val correction = CORRECTION_RE.matchEntire(tail) ?: return false
        SLOT_AT_END_RE.find(head) ?: return false
        val rest = correction.groupValues[4].trim().trim(',', ';', '.', '!', '?').trim()
        return REST_AMBIGUOUS_RE.containsMatchIn(rest)
    }

    /**
     * [input] with each self-correction of a time slot applied. Input with no marker, a tail that does not start with a
     * value, or a marker with no time slot before it comes back unchanged (trimmed). Input over [RouterClauses.PASTE_CHARS]
     * is returned unchanged: it is a paste, not a dictated command.
     */
    fun resolve(input: String): String {
        val start = input.trim()
        if (start.length > RouterClauses.PASTE_CHARS) return start
        var text = start
        while (true) {
            val marker = MARKER_RE.findAll(text).lastOrNull() ?: return text
            val head = text.substring(0, marker.range.first).trimEnd(',', ';', '.')
            val tail = text.substring(marker.range.last + 1).trim()
            val correction = CORRECTION_RE.matchEntire(tail) ?: return text
            val slot = SLOT_AT_END_RE.find(head) ?: return text
            val value = slot.groups[1] ?: return text
            // A unit or meridiem the correction does not give keeps the one the replaced value had.
            val unit = correction.groups[2]?.value ?: slot.groups[2]?.value ?: ""
            val meridiem = correction.groups[3]?.value ?: slot.groups[3]?.value ?: ""
            val daySuffix = slot.groups[4]?.value ?: ""
            val rest = correction.groupValues[4].trim().trim(',', ';', '.', '!', '?').trim()
            // A rest that carries its own time, number, unit or marker is ambiguous ("6 actually 7 at 8 pm"): not corrected.
            if (REST_AMBIGUOUS_RE.containsMatchIn(rest)) return text
            val restPart = if (rest.isEmpty()) "" else " $rest"
            text = head.substring(0, value.range.first) +
                digits(correction.groupValues[1]) + unit + meridiem + daySuffix + restPart
        }
    }
}
