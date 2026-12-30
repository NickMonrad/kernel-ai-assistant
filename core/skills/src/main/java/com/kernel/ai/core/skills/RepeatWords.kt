package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult

/**
 * "Every Friday at 8pm" sets one alarm or one reminder, because neither can be made to repeat by asking (#3012; #2924 adds it). The
 * reply says so.
 */
internal object RepeatWords {

    /** Param with the words of a repeat that was asked for ("every friday"). */
    const val PARAM = "repeat_said"

    private const val DAY = "(?:mon|tues|wednes|thurs|fri|satur|sun)day"
    private const val EVERY = "\\b(?:every|each) (?:(?:single|other|second) )?(?:day|weekday|weekend|week|fortnight|month|year|morning|arvo|afternoon|evening|night|$DAY)s?\\b"

    /** "On tuesdays", "monday to friday at 7", "daily at 9am". Not "the daily news" or "the monday to friday roster". */
    private const val AT_OR_END = "(?=\\s*(?:(?:at|on|for|called|named)\\b|[.!?]*$))"
    private const val OFTEN = "$EVERY|\\bon (?:weekdays|weekends|${DAY}s)\\b|\\b(?:daily|nightly|weekly|fortnightly|monthly|$DAY (?:to|through|till) $DAY)$AT_OR_END"
    private val REMINDER = Regex(OFTEN, RegexOption.IGNORE_CASE)

    /** An alarm has no task, so "daily" and "on weekdays" are its repeat too. */
    private val ALARM = Regex("$OFTEN|\\b(?:daily|nightly|weekly|weekdays?|weekends|${DAY}s)\\b", RegexOption.IGNORE_CASE)

    /** "Called weekly meeting" is a name. "Called gym every day" is a name and a repeat. */
    private val NAMED = Regex("\\b(?:called|named|labell?ed) (?!.*$EVERY).*", RegexOption.IGNORE_CASE)
    private val EVERY_AT_END = Regex("\\s*\\b(?:every|each)$", RegexOption.IGNORE_CASE)

    /** [result] with [PARAM] when it is an alarm or a reminder that [input] wants to repeat, and without a lone "every" in its words. */
    fun marked(input: String, result: RouteResult): RouteResult {
        val intent = (result as? RouteResult.RegexMatch)?.intent ?: (result as? RouteResult.NeedsSlot)?.intent ?: return result
        val said = when (intent.intentName) {
            "set_alarm" -> ALARM.find(input.replace(NAMED, ""))
            "add_reminder" -> REMINDER.find(input)
            else -> null
        } ?: return result
        val params = intent.params.mapValues { (key, value) -> if (key == "label" || key == "item") value.replace(EVERY_AT_END, "") else value }
            .filter { (key, value) -> key != "label" || value.isNotEmpty() }
        val marked = MatchedIntent(intent.intentName, params + (PARAM to said.value.lowercase()), intent.source)
        return if (result is RouteResult.NeedsSlot) result.copy(intent = marked) else RouteResult.RegexMatch(marked)
    }

    fun alarmNote(params: Map<String, String>): String =
        if (PARAM in params) " It rings once. You can make it repeat on the Alarms screen." else ""

    fun reminderNote(params: Map<String, String>): String =
        if (PARAM in params) " It's just the once: I can't repeat reminders yet." else ""
}
