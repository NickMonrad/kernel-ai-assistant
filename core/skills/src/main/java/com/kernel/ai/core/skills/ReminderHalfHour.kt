package com.kernel.ai.core.skills

/**
 * #2999: "half N" in the time position of a reminder or alarm sentence reads as "N:30", the same as "N:30" does. The
 * time position is: after at / by / until / around; right after a day ("tomorrow", "tonight", "on friday"); or before
 * "tonight", "this evening" or "tomorrow morning". N is 1 to 12, as digits or number words. Nothing else changes: a
 * message, a list item, an amount, a timer, a note, or a sentence that is not a reminder or an alarm keeps its words.
 *
 * The rewrite only changes the text the router reads. The caller keeps the user's own words for a fall-through.
 */
internal object ReminderHalfHour {

    private val LEAD = Regex("""^(?:remind me|wake me|set (?:an? )?(?:alarm|reminder))\b""", RegexOption.IGNORE_CASE)

    private const val HOUR = """(\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"""
    private const val DAY = """today|tonight|tomorrow|(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)"""

    /** "at half 5", "by half five", "until half 5", "around half 5". */
    private val AFTER_CLOCK_PREFIX = Regex("""\b(at|by|until|around)\s+half\s+$HOUR\b""", RegexOption.IGNORE_CASE)

    /** "tomorrow half 5", "on friday half five", "tonight half 5". */
    private val AFTER_DAY = Regex("""\b($DAY)\s+half\s+$HOUR\b""", RegexOption.IGNORE_CASE)

    /** "half 5 tonight", "half five this evening", "half 5 tomorrow morning". */
    private val BEFORE_DAY_PART = Regex(
        """\bhalf\s+$HOUR\s+(tonight|this\s+evening|tomorrow\s+morning)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val NUMBER_WORDS = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
    )

    /** The hour 1 to 12 for a digit or number-word token, or null when it is not one. */
    private fun hourOf(token: String): Int? {
        val lower = token.lowercase()
        val value = lower.toIntOrNull() ?: NUMBER_WORDS[lower] ?: return null
        return value.takeIf { it in 1..12 }
    }

    /** [input] with "half N" in a time position rewritten as "N:30"; [input] unchanged when it is not a reminder or alarm. */
    fun asClock(input: String): String {
        if (!LEAD.containsMatchIn(input.trimStart())) return input
        var out = input
        out = AFTER_CLOCK_PREFIX.replace(out) { m -> hourOf(m.groupValues[2])?.let { "${m.groupValues[1]} $it:30" } ?: m.value }
        out = AFTER_DAY.replace(out) { m -> hourOf(m.groupValues[2])?.let { "${m.groupValues[1]} $it:30" } ?: m.value }
        out = BEFORE_DAY_PART.replace(out) { m -> hourOf(m.groupValues[1])?.let { "$it:30 ${m.groupValues[2]}" } ?: m.value }
        return out
    }
}
