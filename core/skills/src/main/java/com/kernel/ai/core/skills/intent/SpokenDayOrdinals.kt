package com.kernel.ai.core.skills.intent

/**
 * Spoken day ordinals ("the twentieth", "twenty first", "twenty-first", "thirty-first") in a date (#2729). Speech-to-text
 * writes day ordinals as words, so the date readers take a word where they take a digit ordinal, and read it as its day
 * number. Shared by the reminder, calendar and important-date readers, so one word form reads the same everywhere.
 */
internal object SpokenDayOrdinals {
    /**
     * The day words "first" to "thirty-first": the units, the teens, "twentieth" and "thirtieth", the "twenty" and
     * "thirty first" compounds with a space, a hyphen or no separator. A bare word is read only where a caller puts it in
     * a date position (after "the", next to a month, or at the start of a date).
     */
    const val PATTERN =
        "(?:twenty[\\s-]?(?:first|second|third|fourth|fifth|sixth|seventh|eighth|ninth)|thirty[\\s-]?first|twentieth|thirtieth|" +
            "first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|eleventh|twelfth|thirteenth|fourteenth|" +
            "fifteenth|sixteenth|seventeenth|eighteenth|nineteenth)"

    private val WORD_RE = Regex("""(?i)\b$PATTERN\b""")

    /** The day number of each word, keyed by the word with its separators removed ("twentyfirst" for "twenty-first"). */
    private val DAY_NUMBER: Map<String, Int> = buildMap {
        val units = listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth")
        units.forEachIndexed { i, word -> put(word, i + 1) }
        listOf("tenth", "eleventh", "twelfth", "thirteenth", "fourteenth", "fifteenth", "sixteenth", "seventeenth", "eighteenth", "nineteenth")
            .forEachIndexed { i, word -> put(word, i + 10) }
        put("twentieth", 20)
        put("thirtieth", 30)
        units.forEachIndexed { i, word -> put("twenty$word", 21 + i) }
        put("thirtyfirst", 31)
    }

    /** The day number for a day word ("twenty-first" to "21"), or [text] unchanged when it is not one. */
    fun dayDigits(text: String): String {
        val key = text.lowercase().filter { it.isLetter() }
        return DAY_NUMBER[key]?.toString() ?: text
    }

    /** [text] with each day word replaced by its day number ("on the twentieth" to "on the 20"). */
    fun withDayDigits(text: String): String = WORD_RE.replace(text) { dayDigits(it.value) }
}
