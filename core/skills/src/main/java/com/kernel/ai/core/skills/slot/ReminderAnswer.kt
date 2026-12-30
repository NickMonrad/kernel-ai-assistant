package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.RepeatWords
import com.kernel.ai.core.skills.RequestedDay
import com.kernel.ai.core.skills.SpokenDates
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor.Companion.FullDate
import com.kernel.ai.core.skills.normalizeSpokenClock
import java.time.LocalDate

/**
 * Reads the answer to "What time should I remind you …?" (#2996, #3012). Only an answer that is a day, a clock or both is read. A number
 * of a date, a percentage or a "not" is never an hour, so everything else is refused and asked again.
 */
internal object ReminderAnswer {

    private const val WEEKDAY = "(?:mon(?:day)?|tue(?:s(?:day)?)?|wed(?:s|nesday)?|thu(?:r(?:s(?:day)?)?)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?)"
    private const val MONTH = "(?:january|february|march|april|may|june|july|august|september|october|november|december|jan|feb|mar|apr|jun|jul|aug|sept?|oct|nov|dec)"
    private const val PART = "(?:morning|arvo|afternoon|evening|night)"
    private const val HOUR = "(?:\\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"
    private const val MINUTES = "(?:oh\\s+\\w+|(?:twenty|thirty|forty|fifty)(?:\\s+(?:one|two|three|four|five|six|seven|eight|nine))?|\\w+teen|ten|eleven|twelve|five|\\d{1,2})"
    private const val CLOCK = "(?:(?:a\\s+)?(?:half|quarter)\\s+(?:past\\s+|to\\s+)?$HOUR|$MINUTES\\s+(?:minutes?\\s+)?(?:past|to)\\s+$HOUR|" +
        "$HOUR(?:[:.]\\d{2}|\\s+(?:\\d{2}|$MINUTES))?|\\d{4}|(?:(?:12|twelve)\\s+)?(?:noon|midday|midnight))(?:\\s*(?:[ap]\\.?m\\.?|o['\u2019]?\\s?clock|hours|hrs|-?ish|sharp))*"

    /** Words before the answer that say nothing about when: "yeah, make it …", "remind me …". */
    private const val LEAD = "(?:hey jandal|yes|yeah|yep|yup|ok|okay|um+|uh+|ah|oh|er|well|so|no|sorry|actually|please|just|maybe|probably|perhaps|sure|say|let['\u2019]?s (?:say|do|go with)|" +
        "go with|how about|what about|i['\u2019]?d like|i think|i said|i meant|make (?:it|that)|set (?:it|that)|do it|it['\u2019]?s|(?:can|could|will|would) you|remind me|(?:set|make) (?:me )?an? (?:reminder|alarm))"
    private val LEAD_RE = Regex("^(?:$LEAD(?:\\s+|$))+", RegexOption.IGNORE_CASE)
    private val ENDING_RE = Regex(
        "\\s+(?:please|pls|thanks|thank you|cheers|mate|jandal|then|exactly|would be (?:good|great|fine|perfect)|(?:is|sounds) (?:good|great|fine|ok|okay|perfect)|works(?: for me)?|will do|or so|i think)$",
        RegexOption.IGNORE_CASE,
    )

    /** "9am for work", "at 2 to pick up hana": what it is for, not when. */
    private val PURPOSE_RE = Regex("\\s+(?:for(?!\\s+\\d)|to(?!\\s+$HOUR\\b)|called|so|because|when)\\s+[a-z][a-z'\u2019 ]*$", RegexOption.IGNORE_CASE)
    private val WHEN_WORD = Regex(
        "\\b(?:today|tonight|tomorrow|yesterday|every|each|not|or|week|weekend|month|noon|midday|midnight|$PART$|$WEEKDAY|$MONTH|" +
            "one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\\b",
        RegexOption.IGNORE_CASE,
    )

    private const val JOIN = "(?:(?:on|at|by|for|from|about|around|say|the)\\s+)*"
    private val NEXT = Regex(
        "^$JOIN(?:(today|tonight|tomorrow|(?:(?:this|next|coming)\\s+)?$WEEKDAY)|((?:in\\s+the|this|at)\\s+$PART|$PART)|($CLOCK))(?=\\s|$)\\s*",
        RegexOption.IGNORE_CASE,
    )

    /** True when the whole of [answer] is one day, one clock or both, with a part of the day, and polite words around them. */
    fun isWhole(answer: String): Boolean {
        val plain = answer.trim().replace(COMMA, " ").replace(SPACES, " ").trimEnd('.', '!', '?').trim()
        var rest = plain.replace(LEAD_RE, "")
        while (ENDING_RE.containsMatchIn(rest)) rest = rest.replace(ENDING_RE, "")
        return isWhen(rest) || PURPOSE_RE.find(rest)?.let { !WHEN_WORD.containsMatchIn(it.value) && isWhen(rest.substring(0, it.range.first)) } == true
    }

    private fun isWhen(text: String): Boolean {
        var rest = text
        val seen = mutableSetOf<Int>()
        while (rest.isNotEmpty()) {
            val next = NEXT.find(rest) ?: return false
            val kind = (1..3).first { next.groupValues[it].isNotEmpty() }
            if (!seen.add(kind) && kind != PART_OF_DAY) return false
            rest = rest.substring(next.range.last + 1)
        }
        return seen.isNotEmpty()
    }

    private const val PART_OF_DAY = 2
    private val COMMA = Regex(",|[.!?](?=\\s)")
    private val SPACES = Regex("\\s+")
    private val NUMBER = Regex("\\d|\\b(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|noon|midday|midnight|half|quarter)\\b", RegexOption.IGNORE_CASE)

    /** The day in these is not the one that would be read: "not friday", "friday or saturday", "friday next week", "a friday in march". */
    private val OTHER_DAY = Regex("\\b(?:not|or|except|never|week|fortnight|month)\\b|n['\u2019]t\\b|\\b(?:in|of|early|late|mid|end of)\\s+$MONTH\\b", RegexOption.IGNORE_CASE)

    /**
     * True when [answer] must not be read: it has a number that is not a clock ("20 percent", "8pm or 9pm"), or a day that is not meant.
     * "Tomorrow at lunchtime" has no number, so its day is kept and the time is asked.
     */
    fun refuses(answer: String): Boolean = !isWhole(answer) && (NUMBER.containsMatchIn(answer) || OTHER_DAY.containsMatchIn(answer))

    private val TOMORROW = Regex("\\b(?:tomoz|tmrw|tmr)\\b", RegexOption.IGNORE_CASE)
    private val BARE_ORDINAL = Regex("^(?=\\d{1,2}(?:st|nd|rd|th)\\b(?!\\s+(?:of\\s+)?$MONTH))", RegexOption.IGNORE_CASE)

    /** [answer] without its polite start, and "20th at 9" as "the 20th at 9", so that its date is found. */
    fun datedText(answer: String): String = answer.trim().replace(COMMA, " ").replace("@", " at ").replace(SPACES, " ").replace(LEAD_RE, "")
        .replace(TOMORROW, "tomorrow").replace(BARE_ORDINAL, "the ")

    /** The one date that [text] names, or null when it has none, more than one, one that does not exist or one with a wrong weekday. */
    fun dateIn(text: String, today: LocalDate): FullDate? =
        SpokenDates.find(text, today).singleOrNull()?.takeIf { said -> said.date?.let { said.weekday == null || it.dayOfWeek.name.equals(said.weekday, ignoreCase = true) } == true }

    private val DATE_WORDS = Regex("\\b$MONTH\\b|\\b\\d{1,2}(?:st|nd|rd|th)\\b|\\b\\d{1,2}/\\d{1,2}\\b", RegexOption.IGNORE_CASE)

    /** The question after an answer that was not read. */
    fun question(answer: String): String =
        if (DATE_WORDS.containsMatchIn(answer)) {
            "Sorry, I didn't understand that date. Which day and what time should I remind you?"
        } else {
            "Sorry, I didn't understand that time. What time should I remind you?"
        }

    /**
     * [text] with [said] as a weekday, which the patterns read. The weekday is one that [text] does not have.
     */
    fun withWeekday(text: String, said: FullDate): Pair<String, String> {
        val weekday = if (text.contains("monday", ignoreCase = true)) "tuesday" else "monday"
        return text.replaceRange(said.range, weekday) to weekday
    }

    /** [answer] with [said] as a weekday, and a noon after it as a clock. */
    fun itemWithWeekday(answer: String, said: FullDate): Pair<String, String> {
        val rest = said.range.last + 1
        return withWeekday(answer.substring(0, rest) + answer.substring(rest).replace(NOON, "12 pm"), said)
    }

    /** "Ring mum on 5 march at lunchtime": the date is the day, and the title keeps the words that were not read. */
    fun isDayOfReminder(answer: String, said: FullDate): Boolean = ON_AT_END.containsMatchIn(answer.substring(0, said.range.first).trimEnd())

    /** The schedule's day for [said], when it was read as [weekday]. "5 March at 12 at night" is the start of the next day. */
    fun dayFor(said: FullDate, weekday: String, read: String?): String? = when {
        read == weekday -> said.text
        read != null && ISO.matches(read) -> said.date?.plusDays(1)?.toString()
        else -> null
    }

    private val ISO = Regex("\\d{4}-\\d{2}-\\d{2}")

    /**
     * The answer to "What would you like me to remind you about?" when the date in it can be the task's own: "pay board from 5 march at 5pm".
     * As in a whole request, the title is kept, a clock beside the date is dropped and the time is asked. Null when the date stands alone.
     */
    fun dateOfTask(answer: String, said: FullDate, read: (String) -> ReminderSlotReply): ReminderSlotReply? {
        val before = answer.substring(0, said.range.first)
        val word = RequestedDay.joiningWord(before.trim().replace(ON_AT_END, ""), " $before")
        val hidden = read(answer.replaceRange(said.range, RequestedDay.HIDDEN))
        val isDeadline = word == "by" && "time" in hidden.schedule
        val isInTask = (word != null && !isDeadline) || RequestedDay.isDateInItem(answer, said.range)
        val title = hidden.value?.takeIf { isInTask && RequestedDay.HIDDEN in it } ?: return null
        val schedule = if ("day" in hidden.schedule || !title.endsWith(RequestedDay.HIDDEN)) hidden.schedule else emptyMap()
        return ReminderSlotReply(value = title.replace(RequestedDay.HIDDEN, answer.substring(said.range)), schedule = schedule)
    }

    private val NOON = Regex("\\b(?:(?:12|twelve)\\s+)?(?:noon|midday)\\b", RegexOption.IGNORE_CASE)
    private val ON_AT_END = Regex("\\s+on$", RegexOption.IGNORE_CASE)

    /** [answer] without "every day" and its dates, so "the second of march" and "every day" are not lengths of time. */
    fun withoutDays(answer: String, today: LocalDate): String {
        val text = datedText(answer).let { RepeatWords.once(it)?.first ?: it }
        return SpokenDates.find(text, today).foldRight(text) { said, rest -> rest.removeRange(said.range) }.replace(SPACES, " ").trim()
    }

    /** The answer to the time question. [readWhen] reads a day and a clock without a date. */
    fun time(answer: String, today: LocalDate, readWhen: (String) -> Map<String, String>): ReminderSlotReply {
        val once = RepeatWords.once(datedText(answer))
        // "5 march at noon": a noon that is not alone is read as its clock.
        val text = (once?.first ?: datedText(answer)).replace(NOON, "12 pm")
        val refused = ReminderSlotReply(value = answer.trim(), schedule = emptyMap())
        val dates = SpokenDates.find(text, today)
        val schedule = if (dates.isEmpty()) {
            if (refuses(normalizeSpokenClock(text))) return refused
            readWhen(text)
        } else {
            val said = dateIn(text, today) ?: return refused
            val (plain, weekday) = withWeekday(text, said)
            if (refuses(normalizeSpokenClock(plain))) return refused
            val read = readWhen(plain)
            read + ("day" to (dayFor(said, weekday, read["day"]) ?: return refused))
        }
        val marked = if (once == null) schedule else schedule + (RepeatWords.PARAM to once.second)
        return if (marked.isEmpty()) refused else ReminderSlotReply(value = null, schedule = marked)
    }
}
