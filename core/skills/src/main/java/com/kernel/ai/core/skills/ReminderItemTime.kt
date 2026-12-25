package com.kernel.ai.core.skills

/**
 * #3035: a time at the end of a reminder that belongs to something in the item. Only two shapes count: a message with its own
 * statement ("tell mum the bus leaves at half six"), and a clause after "before", "because" or "until" ("call mum
 * before the shop shuts at 5:30"). In every other item the time is the reminder's, also after
 * "when" and "after" ("call mum when I get home at 5pm").
 */
internal object ReminderItemTime {

    private const val ARTICLE = "(?:the|my|our|your|his|her|their|a)"
    private const val PRONOUN = "(?:i|we|you|he|she|it|they)(?:'\\w+)?"
    private const val VERB = "(?:is|are|leaves?|goes|go|comes?|starts?|begins?|opens?|shuts?|closes?|ends?|finish(?:es)?|lands?|arrives?|gets?|wakes?)"

    /** Someone or something, then what it does: "I'm home", "the bus leaves", "dinner's ready". Not "to leave" or "the start". */
    private const val STATEMENT = "(?:$PRONOUN\\b|(?:$ARTICLE )?(?!(?:to|about|$ARTICLE) )\\S+ (?:(?!$ARTICLE )\\S+ )?(?<!\\bto )$VERB\\b|" +
        "(?:\\S+ )?\\S+'s(?: on| here| coming| leaving| ready)?$)"

    private val MESSAGE_RE = Regex(
        "^(?:(?:tell|text|message) (?:my |the )?\\S+|let (?:my |the )?\\S+ know) (?:that )?$STATEMENT",
        RegexOption.IGNORE_CASE,
    )
    private val CLAUSE_RE = Regex("\\b(?:before|because|until) $STATEMENT", RegexOption.IGNORE_CASE)

    /** The words after the item: only a time, with or without a day before it. */
    private val TIME_RE = Regex("^(?: (?:on )?(?:\\w+day|tomorrow|tonight))? at \\S.{0,30}$", RegexOption.IGNORE_CASE)
    private val DAY_RE = Regex("\\b(?:\\w+day|tomorrow|tonight)\\b", RegexOption.IGNORE_CASE)

    /** An item with every word the user said, and whether the user also gave the reminder a day of its own. */
    class WholeItem(val item: String, val ownDay: Boolean)

    /** The whole item when the time at the end of [input] belongs to [item], else null. */
    fun wholeItem(input: String, item: String): WholeItem? {
        val said = input.replace('’', '\'').trim().trimEnd('.', '!', '?').removeSuffix(" please")
        val start = said.lastIndexOf(item, ignoreCase = true)
        if (item.isEmpty() || start < 0 || !TIME_RE.matches(said.substring(start + item.length))) return null
        if (!MESSAGE_RE.containsMatchIn(item) && !CLAUSE_RE.containsMatchIn(item)) return null
        return WholeItem(said.substring(start), ownDay = DAY_RE.containsMatchIn(said.substring(0, start)))
    }
}
