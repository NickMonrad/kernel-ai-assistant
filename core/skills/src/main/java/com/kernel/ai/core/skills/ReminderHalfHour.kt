package com.kernel.ai.core.skills

/**
 * #2999: "half N" in the time position of a reminder or alarm sentence reads as "N:30", the same as "N:30" does. The time
 * position is the one right after the reminder lead: "remind me at half 5", "remind me tomorrow at half 5", "set reminder
 * for half 5", "remind me on friday half 5", "remind me half 5 tonight". Only that one "half N" is rewritten. A "half N" later
 * in the sentence ("remind me at 3 to ring at half 5", "ring at half 5 about the bus") keeps its words, and so does any
 * sentence that is not a reminder or an alarm (a message, a list item, an amount, a timer, a note).
 *
 * The lead words before the reminder lead ("please", "can you", "hey") are removed with the router's own lead stripping,
 * and put back on the rewritten sentence. The rewrite only changes the text the router reads: the caller keeps the user's
 * own words for every route that does not give a timed reminder or alarm.
 */
internal object ReminderHalfHour {

    /** The reminder or alarm lead, from the start of the sentence after the router's lead words are removed. */
    private const val LEAD = """(?:remind me|wake me(?: up)?|set (?:an? )?(?:alarm|reminder))"""

    private const val HOUR = """(\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"""
    private const val DAY = """(?:today|tonight|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday)"""

    /** "remind me at half 5", "remind me tomorrow by half five", "set reminder for half 5", "wake me up at half 6". */
    private val AFTER_LEAD_PREFIX = Regex(
        """^($LEAD\s+(?:(?:on\s+)?$DAY\s+)?(?:at|by|until|around|for)\s+)half\s+$HOUR\b""",
        RegexOption.IGNORE_CASE,
    )

    /** "remind me tomorrow half 5", "remind me on friday half five". */
    private val AFTER_LEAD_DAY = Regex("""^($LEAD\s+)($DAY)\s+half\s+$HOUR\b""", RegexOption.IGNORE_CASE)

    /** "remind me half 5 tonight", "remind me half five this evening", "remind me half 5 tomorrow morning". */
    private val AFTER_LEAD_DAY_PART = Regex(
        """^($LEAD\s+)half\s+$HOUR\s+(tonight|this\s+evening|tomorrow\s+morning)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * "remind me to feed the cat at half 5": the time comes last, after the item. Only the last "at / by / until / around half N"
     * of a reminder sentence is read as the time; the user's own sentence wins when it already has a time ([route]).
     */
    private val TRAILING_TIME = Regex(
        """^($LEAD\b.*\s)(at|by|until|around)\s+half\s+$HOUR(\s*[.!?]*)$""",
        RegexOption.IGNORE_CASE,
    )

    private val LEAD_RE = Regex("""^$LEAD\b""", RegexOption.IGNORE_CASE)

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

    /**
     * [input] with the one time-position "half N" rewritten as "N:30"; [input] unchanged when it is not a reminder or alarm
     * sentence, or has no "half N" right after the lead.
     */
    fun asClock(input: String, trailing: Boolean = true): String {
        val trimmed = input.trim()
        // The router's lead stripping ("please", "can you", "hey", the app name) comes off first; the lead words are put back.
        val body = RouterLeads.strip(trimmed).text
        if (body.isEmpty() || !trimmed.endsWith(body)) return input
        if (!LEAD_RE.containsMatchIn(body)) return input
        val prefix = trimmed.substring(0, trimmed.length - body.length)
        val rewritten = rewriteTimePosition(body, trailing) ?: return input
        return prefix + rewritten
    }

    /** A message (tell, text, say, email, message, let ... know) or a booking ("for tomorrow") is not a reminder's time. */
    private val MESSAGE_ITEM_RE = Regex("""\b(?:tell|text|say|says|saying|email|message)\b|\blet\b.*\bknow\b""", RegexOption.IGNORE_CASE)
    private val BOOKING_ITEM_RE = Regex("""\bfor\s+(?:today|tonight|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\s*$""", RegexOption.IGNORE_CASE)

    /** A word that cannot end the item before the time: "the bus is at half 6" stops on "is" and is not a reminder time. */
    private val HANGING_WORDS = setOf(
        "is", "are", "was", "were", "be", "for", "and", "or", "to", "the", "a", "an", "of", "with", "on", "about",
        "that", "when", "if", "will", "at", "by", "until", "around", "from", "than",
    )

    /** [item] is the reminder text before the trailing "at / by half N": it must not be a message, a booking or stop hanging. */
    private fun isTrailingTime(item: String): Boolean {
        val text = item.trim()
        if (MESSAGE_ITEM_RE.containsMatchIn(text) || BOOKING_ITEM_RE.containsMatchIn(text)) return false
        val last = text.substringAfterLast(' ').lowercase()
        return last !in HANGING_WORDS
    }

    /** [body] with its time-position "half N" rewritten, or null when there is none. */
    private fun rewriteTimePosition(body: String, trailing: Boolean): String? {
        AFTER_LEAD_PREFIX.find(body)?.let { m ->
            val hour = hourOf(m.groupValues[2]) ?: return null
            return "${m.groupValues[1]}$hour:30" + body.substring(m.range.last + 1)
        }
        AFTER_LEAD_DAY.find(body)?.let { m ->
            val hour = hourOf(m.groupValues[3]) ?: return null
            return "${m.groupValues[1]}${m.groupValues[2]} $hour:30" + body.substring(m.range.last + 1)
        }
        AFTER_LEAD_DAY_PART.find(body)?.let { m ->
            val hour = hourOf(m.groupValues[2]) ?: return null
            return "${m.groupValues[1]}$hour:30 ${m.groupValues[3]}" + body.substring(m.range.last + 1)
        }
        if (!trailing) return null
        TRAILING_TIME.find(body)?.let { m ->
            // Round 2: not the reminder time when the item passes on a message, is a booking, or stops on a hanging word.
            if (!isTrailingTime(m.groupValues[1])) return null
            val hour = hourOf(m.groupValues[3]) ?: return null
            return "${m.groupValues[1]}${m.groupValues[2]} $hour:30${m.groupValues[4]}"
        }
        return null
    }
}
