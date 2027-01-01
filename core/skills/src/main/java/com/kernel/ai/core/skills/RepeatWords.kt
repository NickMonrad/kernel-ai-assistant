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
    private const val OFTEN = "$EVERY|\\bon (?:weekdays|weekends|${DAY}s)\\b|\\b(?:daily|nightly|weekly|fortnightly|monthly|${DAY}s|$DAY (?:to|through|till) $DAY)$AT_OR_END"
    private val REMINDER = Regex(OFTEN, RegexOption.IGNORE_CASE)

    /** An alarm has no task, so "daily" and "on weekdays" are its repeat too. */
    private val ALARM = Regex("$OFTEN|\\b(?:daily|nightly|weekly|weekdays?|weekends|${DAY}s)\\b", RegexOption.IGNORE_CASE)

    /** True when [text], without the name of its alarm, says that the alarm repeats. */
    fun isSaid(text: String): Boolean = ALARM.containsMatchIn(text)

    /** "Called weekly meeting" is a name. "Called gym every day" is a name and a repeat. */
    private val NAMED = Regex("\\b(?:called|named|labell?ed) (?!.*$EVERY).*", RegexOption.IGNORE_CASE)
    private val EVERY_AT_END = Regex("\\s*\\b(?:every|each)$", RegexOption.IGNORE_CASE)

    private val DAYS = Regex("(?<!\\b(?:every|each|most|some|all) )\\b(on |for )?($DAY)s\\b(?=\\s*(?:(?:at|by|for|to|in the (?:morning|arvo|afternoon|evening))\\b|[.!?]*$))", RegexOption.IGNORE_CASE)
    private val OTHER_DAY = Regex("\\b(?:today|tonight|tomorrow|$DAY)\\b", RegexOption.IGNORE_CASE)
    private val ANY_DAYS = Regex("\\b${DAY}s\\b", RegexOption.IGNORE_CASE)

    /**
     * "On tuesdays at 6pm" as "on tuesday at 6pm", so it is the next Tuesday and not tomorrow. [marked] still sees the user's words.
     * "On tuesdays and fridays" stays, and so do the days of the task ([isOfTask]).
     */
    fun withOneDay(input: String): String {
        if (input.length > RouterClauses.PASTE_CHARS || !RequestedDay.SET_WITH.containsMatchIn(input)) return input
        return oneDayOf(input)?.first ?: input
    }

    /** [text] with its "on tuesdays" as "on tuesday", and the words said. Null when it has none, more than one day, or a day of the task. */
    fun oneDayOf(text: String): Pair<String, String>? {
        val days = DAYS.find(text.replace(NAMED, "")) ?: return null
        if (ANY_DAYS.findAll(text).count() > 1 || OTHER_DAY.containsMatchIn(text) || isOfTask(text, days.range)) return null
        return text.replaceRange(days.range, days.groupValues[1].ifEmpty { "on " } + days.groupValues[2]) to days.value.lowercase()
    }

    private val EVERY_DAY = Regex("\\b(?:(?:every|each) (?:(day)|(morning|arvo|afternoon|evening|night)|($DAY)s?)|(daily)|(?:on )?($DAY)s)\\b", RegexOption.IGNORE_CASE)

    /**
     * The answer "every friday at 9" as "friday at 9", with the words for [PARAM], so the reply says that it is set once. Null when [answer]
     * does not repeat, or names more than one day.
     */
    fun once(answer: String): Pair<String, String>? {
        val said = EVERY_DAY.findAll(answer).singleOrNull() ?: return null
        val (_, part, day, _, days) = said.destructured
        val plain = if (part.isNotEmpty()) "in the $part" else day + days
        return answer.replaceRange(said.range, plain).trim() to said.value.lowercase()
    }

    private val WEEKDAYS = Regex("\\b(?:(?:on|every|each) )?(?:weekdays?|monday (?:to|through|till) friday)\\b", RegexOption.IGNORE_CASE)

    /** The answer "weekdays at 9am" as "at 9am", with the words for [PARAM]. Null when [answer] does not say weekdays. */
    fun weekdays(answer: String): Pair<String, String>? =
        WEEKDAYS.find(answer)?.let { answer.removeRange(it.range).trim() to it.value.lowercase() }

    private val EVERY_IN_TASK = Regex("\\b(?:every|each) (?:day|($DAY))(?=\\s*(?:(?:at|by)\\b|[.!?]*$))", RegexOption.IGNORE_CASE)

    /** [once] for a task with its day at the end: "ring mum every friday at 6pm". Not "check if they open every friday". */
    fun onceInTask(text: String): Pair<String, String>? {
        val said = EVERY_IN_TASK.findAll(text).singleOrNull() ?: return null
        if (OTHER_DAY.findAll(text).count() > 1 || RequestedDay.isDateInItem(text, said.range)) return null
        return text.replaceRange(said.range, said.groupValues[1]).replace(Regex(" {2,}"), " ").trim() to said.value.lowercase()
    }

    /**
     * True when the "fridays" at [range] belong to the task: "at 5pm to ask about working on fridays" (the time comes before the task),
     * "change training to fridays", "check if they open on fridays".
     */
    private fun isOfTask(text: String, range: IntRange): Boolean {
        val before = text.substring(0, range.last + 1).substringBeforeLast(' ', "") + " "
        val word = RequestedDay.joiningWord(before.trim().removeSuffix(" on"), before)
        // "An alarm at 7am for fridays" rings then. "Remind me to book the hall for fridays" does not say so.
        val isJoined = word != null && (word !in setOf("for", "by") || !RequestedDay.SET_WITH.containsMatchIn(before) || RequestedDay.TASK_START.containsMatchIn(before))
        return isJoined || RequestedDay.isNotTheDay(text, range) || RequestedDay.isDateInItem(text, range)
    }

    /** "On tuesdays and fridays at 6pm": more than one day that the request rings on, and none of them read. */
    private fun hasUnreadDays(input: String, params: Map<String, String>): Boolean {
        val plain = input.replace(NAMED, "")
        val days = ANY_DAYS.findAll(plain).map { it.range }.toList()
        return "day" !in params && days.size > 1 && DAYS.find(plain, days.last().first) != null && days.none { isOfTask(plain, it) }
    }

    /**
     * [result] with [PARAM] when it is an alarm or a reminder that [input] wants to repeat, and without a lone "every" in its words. With
     * more than one day it goes to the model.
     */
    fun marked(input: String, result: RouteResult): RouteResult {
        val intent = (result as? RouteResult.RegexMatch)?.intent ?: (result as? RouteResult.NeedsSlot)?.intent ?: return result
        if (intent.intentName in DatedRequest.INTENTS && hasUnreadDays(input, intent.params)) return RouteResult.FallThrough(input = input.trim())
        val said = when (intent.intentName) {
            "set_alarm" -> ALARM.find(input.replace(NAMED, ""))
            "add_reminder" -> REMINDER.find(input)?.takeUnless { if (ANY_DAYS.containsMatchIn(it.value)) isOfTask(input, it.range) else RequestedDay.isDateInItem(input, it.range) }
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
