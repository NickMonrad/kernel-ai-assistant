package com.kernel.ai.core.skills

/**
 * #3035: a time at the end of a reminder that belongs to something in the item. Only two shapes count, and only when what
 * happens stands right before the time: a message with its own
 * statement ("tell mum the bus leaves at half six"), and a clause after "before", "because" or "until" ("call mum
 * before the shop shuts at 5:30"). In every other item the time is the reminder's, also after
 * "when" and "after" ("call mum when I get home at 5pm").
 */
internal object ReminderItemTime {

    private const val ARTICLE = "(?:the|my|our|your|his|her|their|a)"
    private const val PRONOUN = "(?:i|we|you|he|she|it|they)"
    private const val PLACE = "(?: on| in| up| home| here| there)?"
    private const val VERB = "(?:leaves?|goes|go|comes?|starts?|begins?|opens?|shuts?|closes?|ends?|finish(?:es)?|lands?|arrives?|gets?|wakes?|meets?|rains?)$PLACE"
    private const val DOING = "(?:leav|go|com|start|beginn|open|shutt|clos|end|finish|land|arriv|gett|wak|meet)ing$PLACE"

    /** What happens at the time, up to the "at": "I'm leaving", "the bus leaves", "the party is on". Not "I love you" or "dinner is ready". */
    private const val STATEMENT = "(?:$PRONOUN(?:(?:'ll| will)? $VERB|(?:'m|'re|'s| am| are| is) $DOING|(?:'ll| will) be (?:home|there|$DOING)|(?:'s| is)(?: on)?)|" +
        "(?:$ARTICLE )?(?!(?:to|about|when|where|what|who|how|why|after|once|if|$ARTICLE|$PRONOUN(?:'\\w+)?) )\\S+(?: (?!$ARTICLE )\\S+)?(?:(?<!\\bto) $VERB|(?:'s| is| are)(?: on)?))$"

    private val MESSAGE_RE = Regex(
        "^(?:(?:tell|text|message) (?:my |the )?\\S+|let (?:my |the )?\\S+ know) (?:that )?$STATEMENT",
        RegexOption.IGNORE_CASE,
    )
    private val CLAUSE_RE = Regex("\\b(?:before|because|until) $STATEMENT", RegexOption.IGNORE_CASE)

    /** The words after the item: only a time, with or without a day before it. */
    private val TIME_RE = Regex("^(?: (?:on )?(?:\\w+day|tomorrow|tonight))? at \\S.{0,30}$", RegexOption.IGNORE_CASE)

    /** The item with every word the user said when the time at the end of [input] belongs to [item], else null. */
    fun wholeItem(input: String, item: String): String? {
        val said = input.replace('’', '\'').trim().trimEnd('.', '!', '?').removeSuffix(" please")
        val start = said.lastIndexOf(item, ignoreCase = true)
        if (item.isEmpty() || start < 0 || !TIME_RE.matches(said.substring(start + item.length))) return null
        if (!MESSAGE_RE.containsMatchIn(item) && !CLAUSE_RE.containsMatchIn(item)) return null
        return said.substring(start)
    }

    private val TOMORROW_RE = Regex("\\btomorrow\\b", RegexOption.IGNORE_CASE)
    private val TODAY_RE = Regex("\\b(?:today|tonight|this)\\b", RegexOption.IGNORE_CASE)

    /**
     * False when the router took [day] from the time alone: at 3 pm, "at 8" is 8 am tomorrow. That day goes with the time. Only today and
     * tomorrow are ever taken that way; a weekday or a date is always the user's.
     */
    fun isDaySaid(input: String, day: String?): Boolean = when (day) {
        "tomorrow" -> TOMORROW_RE.containsMatchIn(input)
        "today" -> TODAY_RE.containsMatchIn(input)
        else -> true
    }
}
