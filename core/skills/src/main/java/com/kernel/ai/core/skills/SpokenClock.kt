package com.kernel.ai.core.skills

import java.util.Locale

/*
 * Spoken clock words to digits for reminder times (#2146). Shared by every reminder reply path: typed,
 * voice, and the chat screen. Number words are rewritten only in a clock context: an hour word after
 * at/past/to/by/until/around, before o'clock, am/pm or a day part, or after "half"; a minute word before
 * "to"/"past" an hour, or after an hour word ("seven thirty"). "buy one more" and "take two tablets" stay as spoken.
 */

private val HOUR_WORDS: Map<String, Int> = mapOf(
    "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
    "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
)

/** The hour a single spoken hour word names ("eleven", "twelve"), or null. */
internal fun spokenHourWord(word: String): Int? = HOUR_WORDS[word.trim().lowercase()]

private val UNIT_WORDS: Map<String, Int> = mapOf(
    "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
)

private val TENS_WORDS: Map<String, Int> = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50)

/** Minute words that are not a tens word plus a unit word. */
private val MINUTE_WORD_VALUES: Map<String, Int> = mapOf("five" to 5, "ten" to 10, "fifteen" to 15)

private val HOUR_WORD = HOUR_WORDS.keys.joinToString("|")

/** A minute as spoken: "five", "ten", "fifteen", a tens word alone ("twenty"), or tens plus a unit ("twenty one", "fifty nine"). */
private val MINUTE_WORD =
    "(?:${TENS_WORDS.keys.joinToString("|")})(?:[\\s-]+(?:${UNIT_WORDS.keys.joinToString("|")}))?|${MINUTE_WORD_VALUES.keys.joinToString("|")}"

/** Any number word: a minute word followed by one is not the whole minute, and an hour word after one is not an hour. */
private val ANY_NUMBER_WORD = "oh|o|${TENS_WORDS.keys.joinToString("|")}|fifteen|$HOUR_WORD"

/** A number word right before an hour word makes it part of a larger number ("oh seven", "twenty one"), not a clock hour. */
private val NUMBER_BEFORE_HOUR = """(?<!\b(?:$ANY_NUMBER_WORD)\s)"""

/** "ten to eight", "twenty five past seven": a minute word, "to" or "past", then an hour. */
private val MINUTE_TO_HOUR = Regex("""\b($MINUTE_WORD)\s+(to|past)\s+($HOUR_WORD|\d{1,2})\b""", RegexOption.IGNORE_CASE)

/** "half seven" is seven thirty. */
private val HALF_HOUR_WORD = Regex("""\bhalf\s+($HOUR_WORD)\b""", RegexOption.IGNORE_CASE)

/**
 * "half 5" (digits) is 5:30 (#2993, #2997). It reads only in a clock context: as a whole reply, or with a clock or day word
 * before it ("at", "by", "until", "till", "around", "about", "before", "after", "for", "tomorrow", "on friday"), and with a
 * clock or day word after it ("please", am or pm, "o'clock", "or so", "tonight", "tomorrow", "on friday", "this arvo",
 * "in the evening"). Each list is closed: "buy half 2 cakes" and "half 13" stay as said.
 */
private const val DAY_NAMES = "monday|tuesday|wednesday|thursday|friday|saturday|sunday"
private const val PART_OF_DAY = "arvo|afternoon|evening|morning|night"
private val HALF_HOUR_DIGITS = Regex(
    """(^|\b(?:at|by|until|till|around|about|before|after|for)\s+|\b(?:today|tonight|tomorrow|(?:on\s+)?(?:$DAY_NAMES))\s+)""" +
        """half\s+(1[0-2]|[1-9])""" +
        """(?=\s*(?:[.,!?]|please\b|thanks\b|[ap]\.?m\b|o'?clock\b|or\s+so\b|today\b|tonight\b|tomorrow\b|""" +
        """on\s+(?:$DAY_NAMES)\b|(?:this|in\s+the)\s+(?:$PART_OF_DAY)\b|$))""",
    RegexOption.IGNORE_CASE,
)

/** "seven thirty", "seven fifteen", "seven oh five", "seven ten", "seven twenty one". */
private val HOUR_WORD_THEN_MINUTE = Regex(
    """$NUMBER_BEFORE_HOUR\b($HOUR_WORD)\s+(?:(?:oh|o)\s+)?($MINUTE_WORD)\b(?!\s+(?:$ANY_NUMBER_WORD)\b)""",
    RegexOption.IGNORE_CASE,
)

/** An hour word after at/past/to/by/until/around: "at seven", "half past seven", "quarter to one". */
private val HOUR_WORD_IN_CONTEXT = Regex(
    """\b(at|past|to|by|until|around|till)(\s+)($HOUR_WORD)\b""",
    RegexOption.IGNORE_CASE,
)

/** An hour word before o'clock, am/pm, a day part or a day: "seven o'clock", "seven in the evening", "seven tomorrow". */
private val HOUR_WORD_BEFORE_DAY_PART = Regex(
    """$NUMBER_BEFORE_HOUR\b($HOUR_WORD)(?=\s+(?:o'?clock|[ap]\.?m\b|in\s+the\s+(?:morning|afternoon|evening)\b|at\s+night\b|tonight\b|this\s+evening\b|tomorrow\b|today\b))""",
    RegexOption.IGNORE_CASE,
)

private val TEEN_WORDS: Map<String, Int> = mapOf(
    "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16,
    "seventeen" to 17, "eighteen" to 18, "nineteen" to 19,
)

/** A 24-hour hour: a teen, "twenty" with a unit up to four ("twenty three"), or "oh" plus a unit ("oh seven"). */
private val HOUR24_WORD_STRICT =
    "(?:${TEEN_WORDS.keys.joinToString("|")}|twenty[\\s-]+(?:one|two|three|four)|(?:oh|o)[\\s-]+(?:${UNIT_WORDS.keys.joinToString("|")}))"

/** [HOUR24_WORD_STRICT] or a bare "twenty": "twenty hundred" is 20:00 (the hundred forms only). */
private val HOUR24_WORD =
    "(?:${TEEN_WORDS.keys.joinToString("|")}|twenty(?:[\\s-]+(?:one|two|three|four))?|(?:oh|o)[\\s-]+(?:${UNIT_WORDS.keys.joinToString("|")}))"

/** A minute after a 24-hour hour: "oh five", or a minute word ("thirty", "fifteen"). */
private val MINUTE_AFTER_HOUR24 = "(?:(?:oh|o)[\\s-]+(?:${UNIT_WORDS.keys.joinToString("|")})|$MINUTE_WORD)"

/** Clock context for a 24-hour hour word alone: after at/by/until/around/past/to/from. A bare number word is never rewritten. */
private val CLOCK_PREFIX = """\b(?:at|by|until|till|around|past|to|from)\s+"""

/** Clock context for multi-word 24-hour forms: as [CLOCK_PREFIX], also after "for", or at the start of the reply. */
private val CLOCK_PREFIX_ANY = """(^|\b(?:at|by|until|till|around|past|to|from|for)\s+)"""

/** After the form: end of the reply, punctuation, "to", a day word, or "hours". "twenty three hundred dollars" stays as spoken. */
private val CLOCK_SUFFIX =
    """(?=\s*$|\s*[.,!?]|\s+(?:to|tomorrow|today|tonight|this\s+evening|morning|afternoon|evening|night|hours?)\b)"""

/** "nineteen hundred hours", "twenty three hundred hours": 24-hour forms with "hours" are clock times anywhere. */
private val HOUR24_HUNDRED_HOURS = Regex("""\b($HOUR24_WORD)[\s-]+hundred[\s-]+hours?\b""", RegexOption.IGNORE_CASE)

/** "seven hundred hours" in clock context: "work two hundred hours" is a count. */
private val HOUR_HUNDRED_HOURS = Regex(
    """$CLOCK_PREFIX_ANY($HOUR_WORD)[\s-]+hundred[\s-]+hours?\b""",
    RegexOption.IGNORE_CASE,
)

/** "nineteen hundred", "oh seven hundred" in clock context. */
private val HOUR24_HUNDRED = Regex("""$CLOCK_PREFIX_ANY($HOUR24_WORD)[\s-]+hundred\b$CLOCK_SUFFIX""", RegexOption.IGNORE_CASE)

/** "nineteen thirty", "twenty three thirty", "oh seven oh five" in clock context. */
private val HOUR24_THEN_MINUTE = Regex(
    """$CLOCK_PREFIX_ANY($HOUR24_WORD_STRICT)[\s-]+($MINUTE_AFTER_HOUR24)\b$CLOCK_SUFFIX""",
    RegexOption.IGNORE_CASE,
)

/** A 24-hour hour word after at/by/until/around/past/to/from: "at nineteen" is 19. */
private val HOUR24_IN_CONTEXT = Regex("""($CLOCK_PREFIX)($HOUR24_WORD_STRICT)$CLOCK_SUFFIX""", RegexOption.IGNORE_CASE)

private val HALF_PAST_DIGITS = Regex("""\bhalf\s+past\s+(\d{1,2})\b""", RegexOption.IGNORE_CASE)
private val QUARTER_PAST_DIGITS = Regex("""\bquarter\s+past\s+(\d{1,2})\b""", RegexOption.IGNORE_CASE)

/** "7 30 p.m." (spaced digits) reads as 7:30 p.m. The lookahead also matches at the end of the reply. */
private val SPACED_DIGIT_TIME = Regex(
    """\b(\d{1,2})\s+(\d{2})\s*(am|pm|a\.?m\.?|p\.?m\.?)(?![a-z])""",
    RegexOption.IGNORE_CASE,
)

/**
 * #3369: "9 p m", "9p m" and "9 p. m.", as speech recognition writes "9 pm". Only directly after a digit or a word of a clock, so "at 9 I am
 * leaving" and "plan a m" stay. Groups: what stands before, the letter, and a full stop after the "m".
 */
private val SPLIT_MERIDIEM = Regex(
    """(\d|\b(?:$HOUR_WORD|fifteen|twenty|thirty|forty|fifty|o['\u2019]?clock)\b)([ \t\u00a0]*)([ap])(\.?)[ \t\u00a0]+m\b(\.?)(?!['\u2019])""",
    RegexOption.IGNORE_CASE,
)
/** Not "9 p. m. Tuesday": a day or a month has a capital letter too. */
private val NEW_SENTENCE = Regex("""^\s+(?!(?:Mon|Tues|Wednes|Thurs|Fri|Satur|Sun)day|(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)|I\b)\p{Lu}""")

/** [text] with a split am or pm joined: "9 p m" is "9 pm". A full stop that ends the sentence stays. */
internal fun joinSplitMeridiem(text: String): String = SPLIT_MERIDIEM.replace(text) { m ->
    val (before, gap, letter, dot, stop) = m.destructured
    // The stop of "p. m." belongs to it, unless a sentence ends there. The stop of "p m." ends one.
    val end = if (stop.isNotEmpty() && (dot.isEmpty() || NEW_SENTENCE.containsMatchIn(text.substring(m.range.last + 1)))) "." else ""
    "$before$gap${letter.lowercase()}m$end"
}

private fun minuteValue(word: String): Int {
    val parts = word.lowercase().split(Regex("[\\s-]+"))
    val tens = TENS_WORDS[parts[0]] ?: return MINUTE_WORD_VALUES.getValue(parts[0])
    return tens + (parts.getOrNull(1)?.let { UNIT_WORDS.getValue(it) } ?: 0)
}

private fun hourValue(word: String): Int = word.toIntOrNull() ?: HOUR_WORDS.getValue(word.lowercase())

private fun hour24Value(word: String): Int {
    val parts = word.lowercase().split(Regex("[\\s-]+"))
    return when (parts[0]) {
        "oh", "o" -> UNIT_WORDS.getValue(parts[1])
        "twenty" -> 20 + (parts.getOrNull(1)?.let { UNIT_WORDS.getValue(it) } ?: 0)
        else -> TEEN_WORDS.getValue(parts[0])
    }
}

/** A minute after a 24-hour hour: "oh five" is 5, anything else is a minute word. */
private fun minuteOrOh(word: String): Int {
    val parts = word.lowercase().split(Regex("[\\s-]+"))
    return if (parts[0] == "oh" || parts[0] == "o") UNIT_WORDS.getValue(parts[1]) else minuteValue(word)
}

private fun clockDigits(hour: Int, minute: Int): String = String.format(Locale.ROOT, "%02d:%02d", hour, minute)

/**
 * [text] with spoken clock words in clock contexts rewritten as digits ("ten to eight" to "10 to 8",
 * "half seven" to "7:30", "seven o'clock" to "7 o'clock"). Other words, and "buy one more", are left as spoken.
 */
internal fun normalizeSpokenClock(text: String): String {
    var out = HOUR24_HUNDRED_HOURS.replace(joinSplitMeridiem(text)) { m -> clockDigits(hour24Value(m.groupValues[1]), 0) }
    out = HOUR_HUNDRED_HOURS.replace(out) { m -> m.groupValues[1] + clockDigits(hourValue(m.groupValues[2]), 0) }
    out = HOUR24_HUNDRED.replace(out) { m -> m.groupValues[1] + clockDigits(hour24Value(m.groupValues[2]), 0) }
    out = HOUR24_THEN_MINUTE.replace(out) { m -> m.groupValues[1] + clockDigits(hour24Value(m.groupValues[2]), minuteOrOh(m.groupValues[3])) }
    out = HOUR24_IN_CONTEXT.replace(out) { m -> m.groupValues[1] + hour24Value(m.groupValues[2]).toString() }
    out = MINUTE_TO_HOUR.replace(out) { m ->
        "${minuteValue(m.groupValues[1])} ${m.groupValues[2].lowercase()} ${hourValue(m.groupValues[3])}"
    }
    out = HALF_HOUR_WORD.replace(out) { m -> "${hourValue(m.groupValues[1])}:30" }
    out = HALF_HOUR_DIGITS.replace(out) { m -> "${m.groupValues[1]}${m.groupValues[2]}:30" }
    out = HOUR_WORD_THEN_MINUTE.replace(out) { m ->
        String.format(Locale.ROOT, "%d:%02d", hourValue(m.groupValues[1]), minuteValue(m.groupValues[2]))
    }
    out = HOUR_WORD_IN_CONTEXT.replace(out) { m -> "${m.groupValues[1]}${m.groupValues[2]}${hourValue(m.groupValues[3])}" }
    out = HOUR_WORD_BEFORE_DAY_PART.replace(out) { m -> hourValue(m.groupValues[1]).toString() }
    out = HALF_PAST_DIGITS.replace(out) { m -> "${m.groupValues[1]}:30" }
    out = QUARTER_PAST_DIGITS.replace(out) { m -> "${m.groupValues[1]}:15" }
    return SPACED_DIGIT_TIME.replace(out) { m ->
        val hour = m.groupValues[1].toInt()
        val minute = m.groupValues[2].toInt()
        if (hour !in 1..12 || minute !in 0..59) return@replace m.value
        "$hour:${m.groupValues[2]} ${m.groupValues[3]}"
    }
}
