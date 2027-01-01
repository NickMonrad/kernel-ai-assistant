package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.RepeatWords
import com.kernel.ai.core.skills.RequestedDay
import com.kernel.ai.core.skills.SpokenDates
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor.Companion.FullDate
import com.kernel.ai.core.skills.intent.SpokenDayOrdinals
import com.kernel.ai.core.skills.natives.resolveTime
import com.kernel.ai.core.skills.normalizeSpokenClock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Reads the answer to "What time should I remind you …?" (#2996, #3012). It is read when it has one clear clock and at most one day. A second
 * clock, a number that is not part of the clock or the date ("20 percent"), a range, a "not" beside the clock or a date that cannot be read
 * makes it unclear, and the question is asked again. Other words do not matter: "9am if you can". A bare "9" could be a count, so it needs
 * [FILLERS] before it and an ending or a joining word after it. A clock with am/pm or a colon that opens the answer is not made unclear by a later number.
 */
internal object ReminderAnswer {

    private const val WEEKDAY = "(?:mon(?:day)?|tue(?:s(?:day)?)?|wed(?:s|nesday)?|thu(?:r(?:s(?:day)?)?)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?)"
    private const val MONTH = "(?:january|february|march|april|may|june|july|august|september|october|november|december|jan|feb|mar|apr|jun|jul|aug|sept?|oct|nov|dec)"
    private const val PART = "(?:morning|arvo|afternoon|evening|night)"
    private const val UNIT = "(?:one|two|three|four|five|six|seven|eight|nine)"
    private const val HOUR = "(?:$UNIT|ten|eleven|twelve|\\d{1,2})"
    private const val MINUTE_WORD = "(?:oh $UNIT|(?:twenty|thirty|forty|fifty)(?:[ -]$UNIT)?|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|ten|eleven|twelve)"

    /** The minutes in "10 to 8". "7 to 8 pm" is a range, so of the digits below 13 only 5 and 10 are minutes. */
    private const val MINUTES = "(?:(?:a )?(?:quarter|half)|(?:5|10|1[3-9]|[2-5]\\d|five|$MINUTE_WORD)(?: minutes?)?)"
    private const val SUFFIX = "(?: ?(?:[ap]\\.?m\\b\\.?|o['\u2019]? ?clock\\b|hours\\b|hrs\\b|-?ish\\b))"

    /** Group 1 is a clock that cannot be a count: "9am", "9:30", "half past 9", "noon". Group 2 can be one: "9", "930", "9 30", and "7 to 8", read as its start. */
    private val CLOCK = Regex(
        "(?<![\\w$\u00a3\u20ac#:./-])(?:" +
            "((?:(?:12|twelve) )?(?:noon|midday|midnight)|(?:$MINUTES to|(?:$MINUTES|\\d{1,2}|$UNIT)(?: minutes?)? past|half) $HOUR$SUFFIX*|" +
            "(?:\\d{1,2}[:.][0-5]\\d|\\d{1,2} [0-5]\\d|\\d{1,2}[0-5]\\d|$HOUR $MINUTE_WORD|$HOUR)$SUFFIX+|\\d{1,2}[:.][0-5]\\d)|" +
            "($HOUR to $HOUR(?!$SUFFIX)|\\d{1,2} [0-5]\\d|\\d{1,2}[0-5]\\d|$HOUR $MINUTE_WORD|$HOUR))(?![\\w%]|[:./-]\\w)",
    )
    private val NUMBER = Regex("\\d|\\b(?:$UNIT|ten|eleven|twelve|thirteen|fourteen|fifteen|twenty|thirty|forty|fifty|hundred|half|quarter|noon|midday|midnight)\\b")
    private val DAY = Regex("\\b(?:today|tonight|tomorrow|(?:(?:this|next|coming) )?($WEEKDAY))\\b")

    /** "In the morning", "this arvo", and "morning" beside a day or before the clock. Not "bin night". */
    private val DAY_PART = Regex("\\b(?:(?:early )?in the |this |at )$PART\\b|(?<=day |tomorrow )$PART\\b|\\b$PART(?= (?:at )?\\d)")

    /** Words of a day that is not read here, or that make the day a different one: "friday next week", "every second day", "in march". */
    private val OTHER_DAY = Regex(
        "\\b(?:yesterday|last|weeks?|weekend|weekdays?|fortnight|months?|every|each|christmas|xmas|new year['\u2019]?s?|easter|anzac|waitangi|matariki|boxing day|birthday)\\b|" +
            "\\b(?:in|of|early|late|mid|end of) $MONTH\\b|\\b(?:january|february|march|april|june|july|august|september|october|november|december)\\b",
    )

    /** "Not 9", "anything but friday", "9am is too early", "9am won't work". Not "9am so I'm not late" or "9am, no worries". */
    private const val NOT = "(?:not|never|except|but|[a-z]+n['\u2019]t)"
    private val NOT_BEFORE = Regex("\\b$NOT (?:(?:at|on|by|before|after|until|till|this|the|do|be) )*$")
    private val NOT_AFTER = Regex("^ (?:(?:is|was|will|it) )*(?:too|never|not|no(?! (?:later|worries|problem|matter))|[a-z]+n['\u2019]t)\\b")

    /** A question or another request, not an answer: "what's the weather at 9", "cancel the 8pm one", "remind me to call mum at 5pm". */
    private val REQUEST = Regex(
        "^(?:what(?! about| if)|when(?! i| we)|where|who|why|how(?! about)|which|cancel|stop|delete|remove|clear|change|turn|play|pause|(?:call|ring|phone|text|message|email|tell|show)(?! it| me\\b)|" +
            "send|open|start (?:an?|the|my)|add|read|navigate|find|search|remember|is (?:it|there)|are|do i|does(?! (?:\\d|$HOUR\\b))|did|am i|" +
            "remind me (?:to|about|that)(?! (?:it|this|that)\\b)|(?:set|make|create) (?:me )?(?:an? |the |my )?(?:timer|(?:reminder|alarm) (?:to|about|that)))\\b",
    )

    /** Words before a bare "9" that do not make it a count. */
    private val FILLERS = (
        "hey jandal yes yeah yep yup ok okay k um umm uh ah oh er hm hmm hmmm mm well so right no nah nope sorry actually please just maybe probably perhaps possibly sure " +
            "say said lets let's go with how about what 'bout bout i i'd i'll like reckon think guess suppose mean meant want need wanna make call set put do try it it's its that that's is be can could will " +
            "would you me at by for from around roughly approximately before after till until on in the this a an remind reminder alarm time wait hang hold second sec cool great good fine perfect early late " +
            "bright and then or also either sometime we dunno bang exactly"
        ).split(" ").toSet()

    /** "Dinner at 9": a word that only a time follows here. */
    private val TIME_WORD_BEFORE = Regex("\\b(?:at|by|around|before|after|until|till) (?:like |about |around )?$")

    /** What can follow a bare "9". "9 cats" and "9 mill road" cannot be a time. */
    private val AFTER_BARE = Regex(
        "^(?:$| (?:for|to|on|in|at|by|so|because|cos|cause|if|when|then|before|after|and|but|as|while|or|please|pls|thanks|thank|cheers|mate|with|jandal|ok|okay|yeah|sharp|exactly|ish|maybe|" +
            "probably|instead|eh|bro|do|work|would|will|should|is|sounds|works|suits|i|i'd|i'll|it's|that's|today|tonight|tomorrow|this|next|every|the|$WEEKDAY|$PART)\\b)",
    )

    private val SPACES = Regex("\\s+")
    private val PUNCTUATION = Regex(",|[.!?](?=\\s)")
    private val SPACED_MERIDIEM = Regex("(?<=\\d )([ap]) m\\b|(?<=\\d)([ap]) m\\b", RegexOption.IGNORE_CASE)
    private val HALF_PAST = Regex("\\b(half|quarter)-(past|to)\\b", RegexOption.IGNORE_CASE)
    private val TOMORROW = Regex("\\b(?:tomoz|tmrw|tmr)\\b", RegexOption.IGNORE_CASE)

    private const val DIGIT_ORDINAL = "\\d{1,2}(?:st|nd|rd|th)\\b(?! (?:of )?$MONTH\\b)"

    /** "The first bus" is not a date, so an ordinal in words needs a clock or the end after it. */
    private const val WORD_ORDINAL = "${SpokenDayOrdinals.PATTERN}(?=$| (?:at|by|around|about|in the|please|\\d|$HOUR)\\b)"
    private const val AFTER_WEEKDAY = "(?<!\\bmon |\\btue |\\btues |\\bwed |\\bweds |\\bthu |\\bthur |\\bthurs |\\bfri |\\bsat |\\bsun |day )"
    private val WITHOUT_THE = Regex("(?<!the |of |$MONTH |twenty |thirty |[\\w-])(?=$DIGIT_ORDINAL)|(?:^|(?<=\\bon |day ))(?=$WORD_ORDINAL)", RegexOption.IGNORE_CASE)
    private val WITHOUT_ON = Regex("$AFTER_WEEKDAY(?<!\\bon )\\b(?=the (?:$DIGIT_ORDINAL|$WORD_ORDINAL)|(?<![\\d/])\\d{1,2}/\\d{1,2}(?![\\d/%]| (?:an?|of)\\b))", RegexOption.IGNORE_CASE)

    /** [answer] with plain spaces and one form for each word, and "monday 4th" as "monday the 4th", so that its date is found. */
    fun datedText(answer: String): String = withDates(answer.trim().replace("@", " at ").replace(PUNCTUATION, " ").replace(SPACES, " ").trim().trimEnd('.', '!', '?')
        .replace(SPACED_MERIDIEM, "$1$2m").replace(HALF_PAST, "$1 $2").replace(TOMORROW, "tomorrow").replace(WITHOUT_THE, "the ").replace(WITHOUT_ON, "on "))

    /** "The first bus at 9am" and "on the 5th floor" have no date: without "the" they are not read as one. */
    private fun withDates(text: String): String = OF_A_THING.replace(text) { match ->
        val next = match.groupValues[2].lowercase()
        val isDate = if (match.groupValues[1].first().isDigit()) next !in PLACES else next in FILLERS || next[0].isDigit() || DATE_FOLLOWER.matches(next)
        if (isDate) match.value else match.groupValues[1] + " " + match.groupValues[2]
    }

    private val OF_A_THING = Regex("\\bthe (\\d{1,2}(?:st|nd|rd|th)|${SpokenDayOrdinals.PATTERN}) ([\\w'\u2019]+)", RegexOption.IGNORE_CASE)
    private val DATE_FOLLOWER = Regex("$HOUR|of|$MONTH|today|tomorrow|$WEEKDAY|half|quarter|noon|midday|midnight|morning|please|thanks")
    private val PLACES = setOf("floor", "street", "avenue", "level", "grade", "time")

    /**
     * The day and the clock of [text] in the words that the patterns read, or null when it is unclear. [text] itself when it has no number:
     * "tomorrow at lunchtime" keeps its day. [date] is the date that stands as [dateWord] in [text].
     */
    private fun plain(text: String, today: LocalDate, date: LocalDate? = null, dateWord: String? = null): String? {
        val said = normalizeSpokenClock(text).lowercase().replace('\u2019', '\'').replace(SPACES, " ").trim()
        val start = said.split(" ").dropWhile { it in FILLERS && it !in REQUEST_STARTS }.joinToString(" ")
        val clocks = CLOCK.findAll(said).toList()
        // A clock with am/pm or a colon that opens the answer is the clock. A bare number after it is a count ("for two people", "level 5"),
        // unless a correction or a joining word comes before it ("or 10", "actually 10", "9am 10").
        val lead = clocks.firstOrNull()?.takeIf { opensWithClock(said, it) }
        val counted = if (lead == null) clocks else clocks.filter { clock -> clock == lead || STRONG_CLOCK.containsMatchIn(clock.value) || isCorrection(said, lead, clock) }
        val rest = counted.foldRight(said) { clock, left -> left.replaceRange(clock.range, "|") }
        if (OTHER_DAY.containsMatchIn(rest) || (lead == null && NUMBER.containsMatchIn(rest)) || counted.size > 1) return null
        val day = oneDay(said, today, date, dateWord) ?: return null
        val clock = counted.singleOrNull() ?: return text.takeUnless { isNot(said, DAY.find(said)?.range) || " or " in said }
        if (REQUEST.containsMatchIn(start) || REQUEST.containsMatchIn(said) || isNot(said, clock.range) || isNot(said, DAY.find(said)?.range)) return null
        if (clock.groupValues[1].isEmpty() && !isBareClock(said, clock.range)) return null
        val parts = DAY_PART.findAll(said).toList()
        if (parts.map { PART_WORD.find(it.value)!!.value.replace("arvo", "afternoon") }.distinct().size > 1) return null
        val part = parts.firstOrNull()
        // "11 tomorrow night" is "tomorrow night at 11", and "9 at night" stays as it is.
        val isBefore = part != null && (part.range.first < clock.range.first || ' ' !in part.value)
        val (before, after) = if (isBefore) part?.value.orEmpty() to "" else "" to part?.value.orEmpty()
        return listOf(day, before, "at ${clock.value.replace(SHORT_CLOCK, "$1:$2")}", after).filter { it.isNotEmpty() }.joinToString(" ")
    }

    /** "930" is 9:30. */
    private val SHORT_CLOCK = Regex("^(\\d)([0-5]\\d)(?!\\d)")
    private val PART_WORD = Regex("$PART$")
    private val REQUEST_STARTS = setOf("what", "how", "call", "remind", "set", "make", "is", "do")

    private val STRONG_CLOCK = Regex("[ap]m\\b|\\d:\\d", RegexOption.IGNORE_CASE)

    /** [clock] is the first thing in [said] after fillers, and it has am/pm or a colon. */
    private fun opensWithClock(said: String, clock: MatchResult): Boolean =
        DAY.replace(said.substring(0, clock.range.first), " ").split(" ").all { it.isEmpty() || it in FILLERS } && STRONG_CLOCK.containsMatchIn(clock.value)

    /**
     * A bare number that is an alternative or a correction of [lead]: nothing between them ("9am 10"), a word between them that is one
     * ("9am make it 10", "9am or about 10"), a number between them, or a word after it that joins it to another ("9am for 5 and 6 march").
     */
    private fun isCorrection(said: String, lead: MatchResult, clock: MatchResult): Boolean {
        val between = said.substring(lead.range.last + 1, clock.range.first).split(" ").filter { it.isNotEmpty() }
        val after = said.substring(clock.range.last + 1).trim().split(" ").firstOrNull().orEmpty()
        return between.isEmpty() || (between + after).any { it in CORRECTION_WORDS || it.any { c -> c.isDigit() } }
    }

    private val CORRECTION_WORDS = setOf(
        "or", "and", "actually", "not", "no", "nope", "nah", "than", "to", "till", "until", "instead", "rather", "sorry", "wait",
        "make", "mean", "meant", "maybe", "say", "scratch", "oops", "um", "hmm", "otherwise", "about", "around", "then",
    )

    private fun isNot(said: String, range: IntRange?): Boolean =
        range != null && (NOT_BEFORE.containsMatchIn(said.substring(0, range.first)) || NOT_AFTER.containsMatchIn(said.substring(range.last + 1)))

    private fun isBareClock(said: String, range: IntRange): Boolean {
        if (!AFTER_BARE.containsMatchIn(said.substring(range.last + 1))) return false
        if (TIME_WORD_BEFORE.containsMatchIn(said.substring(0, range.first))) return true
        val before = DAY_PART.replace(DAY.replace(said.substring(0, range.first) + "9", " "), " ").removeSuffix("9")
        return before.split(" ").all { it.isEmpty() || it in FILLERS }
    }

    /** The day word of [said], empty when it has none, or null when its days are not the same: "friday or saturday", but "tomorrow friday". */
    private fun oneDay(said: String, today: LocalDate, date: LocalDate?, dateWord: String?): String? {
        val days = DAY.findAll(said).toList()
        val own = days.firstOrNull { it.value == dateWord }
        val shown = own ?: days.firstOrNull { it.groupValues[1].isEmpty() } ?: days.firstOrNull() ?: return ""
        val shownDate = if (own != null) date else dateOf(shown, today)
        val isSame = days.all { day ->
            day === shown || day.value == shown.value || (day.groupValues[1].isNotEmpty() && shownDate != null && isWeekday(day.groupValues[1], shownDate)) ||
                (shownDate != null && dateOf(day, today) == shownDate)
        }
        return shown.value.takeIf { isSame }
    }

    /** The date of "today", "tonight" or "tomorrow". A weekday has none: which one it means is for the reader. */
    private fun dateOf(day: MatchResult, today: LocalDate): LocalDate? = when {
        day.groupValues[1].isNotEmpty() -> null
        day.value == "tomorrow" -> today.plusDays(1)
        else -> today
    }

    private fun isWeekday(said: String, date: LocalDate): Boolean = date.dayOfWeek.name.startsWith(said.take(3), ignoreCase = true)

    private val CLOCK_VALUE = Regex("^\\d[\\d:.]*\\s*(?:[ap]\\.?\\s?m\\.?)?$", RegexOption.IGNORE_CASE)

    /** True when [value], a time that a slot was given, is a clock and not a number of something else. */
    fun isClock(value: String, today: LocalDate = LocalDate.now()): Boolean =
        CLOCK_VALUE.matches(value.trim()) || plain(datedText(value), today)?.let { CLOCK.containsMatchIn(it) } == true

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

    /**
     * The answer to the time question. [readWhen] reads a day and a clock without a date. [item] is what the reminder is about: a person can
     * say it again, "remind me to call mum at 5pm".
     */
    fun time(answer: String, now: LocalDateTime, item: String?, readWhen: (String) -> Map<String, String>): ReminderSlotReply {
        val today = now.toLocalDate()
        val refused = ReminderSlotReply(value = answer.trim(), schedule = emptyMap())
        val said = if (item.isNullOrBlank()) answer else answer.replace(Regex("(?:\\bto )?\\b" + Regex.escape(item.trim()) + "\\b", RegexOption.IGNORE_CASE), " ")
        val dated = datedText(said)
        RepeatWords.weekdays(dated)?.let { (text, said) ->
            val clock = plain(text, today)?.takeIf { CLOCK.containsMatchIn(it) && !DAY.containsMatchIn(it) } ?: return refused
            return ReminderSlotReply(value = null, schedule = nextWeekday(clock, now, readWhen) + (RepeatWords.PARAM to said))
        }
        val once = RepeatWords.once(dated)
        // "5 march at noon": a noon that is not alone is read as its clock.
        val text = (once?.first ?: dated).replace(NOON, "12 pm")
        val schedule = if (SpokenDates.find(text, today).isEmpty()) {
            readWhen(plain(text, today) ?: return refused)
        } else {
            val said = dateIn(text, today) ?: return refused
            val (swapped, weekday) = withWeekday(text, said)
            val read = readWhen(plain(swapped, today, said.date, weekday) ?: return refused)
            read + ("day" to (dayFor(said, weekday, read["day"]) ?: return refused))
        }
        val marked = if (once == null) schedule else schedule + (RepeatWords.PARAM to once.second)
        return if (marked.isEmpty()) refused else ReminderSlotReply(value = null, schedule = marked)
    }

    /** "Weekdays at 9am": [clock] on the next day from Monday to Friday that it has not passed on. */
    private fun nextWeekday(clock: String, now: LocalDateTime, readWhen: (String) -> Map<String, String>): Map<String, String> {
        val days = (0L..4L).map { now.toLocalDate().plusDays(it) }.filter { it.dayOfWeek < DayOfWeek.SATURDAY }
        for (date in days) {
            val word = when (date) {
                now.toLocalDate() -> "today"
                now.toLocalDate().plusDays(1) -> "tomorrow"
                else -> date.dayOfWeek.name.lowercase()
            }
            val read = readWhen("$word $clock")
            val time = read["time"]?.let { resolveTime(it) }
            if (word != "today" || (time != null && time > now.toLocalTime())) return read + ("day" to word)
        }
        return emptyMap()
    }
}
