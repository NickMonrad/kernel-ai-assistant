package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.ClockRequest
import com.kernel.ai.core.skills.normalizeSpokenClock
import com.kernel.ai.core.skills.slot.CancelClockQuestion.Item
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * #3421: which of the listed alarms or timers a reply names. Every word must say something that is true of that one ("the gym one at 7",
 * "the 10 minute pasta timer"), so "keep the gym one" and "add 5 minutes" name none. ICU-safe: no lookbehind.
 */
internal object ClockChoice {

    /** [words] name something. [isToCancel]: "yes" or "cancel" stands before them. */
    data class Said(val words: String, val isToCancel: Boolean)

    private const val SOUND = "(?:um+|uh+|er+|hm+|oh|ah|well|so|actually|just|please|i mean|i meant|i think|it's|that's|that'd be)"
    private const val YES = "(?:yes|yeah|yep|yup|ya|aye|ae|sure|ok|okay|alright|all right)"
    private const val VERB = "(?:cancel|delete|remove|stop|clear|kill|get rid of|(?:turn|switch)(?! on\\b)(?: off)?)"
    private val LEAD = Regex("^(?:$SOUND |($YES) |((?:(?:can|could|would) you |you can |let's |go ahead and )?(?:please |just )*$VERB) |(?:i|we) (?:don't|won't) (?:need|want) )+")
    private val TAIL = Regex("(?: (?:please|thanks|thank you|cheers|ta|mate|jandal|off|then|for me|now|any ?more))+$")
    private val AROUND = setOf("the", "my", "that", "one", "ones", "alarm", "alarms", "timer", "timers", "called", "named", "for", "at", "on")

    /** As it is compared: lower case, no punctuation, times in digits, apostrophes where typing leaves them out. */
    fun plain(text: String): String =
        withApostrophes(text.lowercase().replace(MERIDIEM, "$1m ").replace(DOTTED, "$1:$2")).replace(NOT_WORDS, " ").trim()

    /** "I dont need it" as it is spoken. */
    fun withApostrophes(text: String): String = text.replace('\u2019', '\'').replace(NO_APOSTROPHE) { APOSTROPHES.getValue(it.value.lowercase()) }

    private val MERIDIEM = Regex("\\b([ap])\\.? ?m\\b\\.?")
    private val DOTTED = Regex("\\b(\\d{1,2})\\.(\\d{2})\\b")
    private val NOT_WORDS = Regex("[^\\p{L}\\p{N}':]+")
    private val APOSTROPHES = mapOf("dont" to "don't", "wont" to "won't", "im" to "i'm", "its" to "it's", "thats" to "that's", "lets" to "let's", "thatd" to "that'd")
    private val NO_APOSTROPHE = Regex("\\b(?:${APOSTROPHES.keys.joinToString("|")})\\b", RegexOption.IGNORE_CASE)

    /** The words of [reply] that should name one, without what people say around them. */
    fun said(reply: String): Said {
        val text = plain(reply)
        val lead = LEAD.find("$text ")
        val words = text.drop(lead?.value?.length ?: 0).replace(TAIL, "").trim()
        return Said(words, lead != null && (lead.groupValues[1].isNotEmpty() || lead.groupValues[2].isNotEmpty()))
    }

    /** The items that [words] can mean. More than one: the words don't tell them apart. */
    fun fitting(words: String, items: List<Item>, now: LocalDateTime): List<Item> {
        if (NOT_THIS.containsMatchIn(words)) return emptyList()
        val areTimers = items.all { it.seconds != null }
        val spoken = spoken(words, areTimers)
        val byPlace = (place(spoken, items.size) ?: place(spoken.replace(THE_ONE_AROUND, ""), items.size))?.let { items.getOrNull(it) }
        return items.filter { it == byPlace || names(it, spoken, now) }
    }

    /** "Timer for 5 minutes" and "a 5 minute timer" ask for a new one, and "the gym one on" does not end it. */
    private val NOT_THIS = Regex("^(?:alarm|timer|for)\\b|^an? .*\\b(?:alarm|timer)\\b| on$")

    /** "The 7am one tomorrow" is not 7:01. */
    private val TIME_ONE = Regex("([ap]m|o'?clock) one\\b")

    private fun spoken(text: String, isTimer: Boolean): String = if (isTimer) text else plain(normalizeSpokenClock(text.replace(TIME_ONE, "$1")))

    private fun bare(words: String): String = words.split(' ').filter { it.isNotEmpty() && it !in AROUND }.joinToString(" ")

    private fun bareLabel(item: Item): String? = item.label?.let { bare(spoken(plain(it), item.seconds != null)) }?.ifEmpty { null }

    /** True when [words], which fit [item], say one day of an alarm that repeats. They never mean the whole alarm. */
    fun isOneDay(item: Item, words: String): Boolean {
        if (item.repeats == null) return false
        val said = bare(spoken(words, isTimer = false))
        val label = bareLabel(item)
        return said != label && ONE_DAY.containsMatchIn(if (label == null) said else " $said ".replaceFirst(" $label ", " ").trim())
    }

    /** True when the day of [words] is the one on which [item] rings next, at the time it is set for: a snoozed alarm rings at another time. */
    fun isNextRing(item: Item, words: String, now: LocalDateTime): Boolean {
        val rings = ringsAt(item)
        val day = DAY.find(words)?.groupValues?.get(1) ?: "today"
        return rings.toLocalTime().truncatedTo(ChronoUnit.MINUTES).toString() == item.clock && isOn(rings, day, now)
    }

    private fun names(item: Item, words: String, now: LocalDateTime): Boolean {
        val label = bareLabel(item)
        val said = bare(words)
        if (said.isEmpty()) return false
        if (said == label) return true
        // "Seven" alone is a time, as "7" is.
        HOURS.indexOf(said).takeIf { it >= 0 && item.seconds == null }?.let { return isTimeOf(item, "${it + 2}", now) }
        // The name can be a word such as "morning" too, so the words are read with and without it.
        val withoutName = label?.let { " $said ".replaceFirst(" $it ", " ").trim() }?.takeIf { it != said }
        return listOfNotNull(said, withoutName).any { if (item.seconds != null) isLengthOf(item, it, hasName = it != said) else isTimeOf(item, it, now) }
    }

    // ---- Timers ---------------------------------------------------------------------------------------------------------

    private const val LENGTH_WORD = "(?:\\d+|an?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|(?:thir|four|fif|six|seven|eigh|nine)teen|(?:twen|thir|for|fif|six|seven|eigh|nine)ty|half|quarter|and|of|couple)"
    private const val UNIT = "(?:hours?|hrs?|minutes?|mins?|seconds?|secs?)"
    private const val LENGTH = "(?:$LENGTH_WORD )+$UNIT(?: (?:$LENGTH_WORD )*$UNIT)?(?: and a half)?"
    private val ONLY_LENGTH = Regex("^$LENGTH$")
    private val WITH_LEFT = Regex("^(.+) with $LENGTH left$|^with $LENGTH left$")

    private fun isLengthOf(item: Item, words: String, hasName: Boolean): Boolean {
        // "With 7 minutes left" was right when it was said, so it only stands beside another word for the timer.
        val length = WITH_LEFT.find(words)?.let { it.groupValues[1].ifEmpty { return hasName } } ?: words
        return ONLY_LENGTH.matches(length) && ClockRequest.timerLengthInMessage("$length timer") == item.seconds
    }

    // ---- Alarms ---------------------------------------------------------------------------------------------------------

    private val NOON = Regex("\\b(?:noon|midday)\\b")
    private val MIDNIGHT = Regex("\\bmidnight\\b")
    private val MINUTES_FROM = Regex("\\b(\\d{1,2}|quarter|half)(?: minutes?)? (to|past) (\\d{1,2})(?: ?([ap]m))?\\b")
    private val TIME = Regex("\\b(\\d{1,2})(?::(\\d{2}))?(?: ?([ap]m))?(?: o'?clock)?(?: ?([ap]m))?(?= |$)")
    private val DAY = Regex("\\b(today|tonight|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday)(?:'?s)?(?= |$)")
    private val ONE_DAY = Regex("${DAY.pattern}|\\bthis (?:morning|afternoon|evening)\\b")
    private val HOURS = listOf("two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve")
    private val PART = Regex("\\b(?:(?:in|this) )?(morning|afternoon|evening|night)(?:'s)?(?= |$)")
    private val REPEATS = Regex("\\b(?:(?:every|each) )?(weekdays?|weekends?|day|daily)(?= |$)")

    private fun isTimeOf(item: Item, words: String, now: LocalDateTime): Boolean {
        val rings = ringsAt(item)
        val clock = item.clock?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: rings.toLocalTime()
        var rest = words.replace(NOON, "12 pm").replace(MIDNIGHT, "12 am")
        fun take(pattern: Regex, isTrue: (MatchResult) -> Boolean): Boolean {
            val match = pattern.find(rest) ?: return true
            rest = rest.removeRange(match.range).replace("  ", " ").trim()
            return isTrue(match)
        }
        val fits = take(MINUTES_FROM) { isAt(clock, it) } &&
            take(TIME) { (_, hour, minute, before, after) -> isAt(clock, hour.toInt(), minute.toIntOrNull() ?: 0, before.ifEmpty { after }) } &&
            take(DAY) { if (item.repeats == null) isOn(rings, it.groupValues[1], now) else repeatsOn(item.repeats, clock, it.groupValues[1], now) } &&
            take(PART) { isIn(clock.hour, it.groupValues[1]) } &&
            take(REPEATS) { isEvery(item.repeats.orEmpty(), it.groupValues[1]) }
        return fits && bare(rest).isEmpty()
    }

    private operator fun MatchResult.component1() = value
    private operator fun MatchResult.component2() = groupValues[1]
    private operator fun MatchResult.component3() = groupValues[2]
    private operator fun MatchResult.component4() = groupValues[3]
    private operator fun MatchResult.component5() = groupValues[4]

    private fun isAt(clock: LocalTime, hour: Int, minute: Int, half: String): Boolean = clock.minute == minute && when {
        half.isNotEmpty() -> hour in 1..12 && clock.hour == hour % 12 + if (half == "pm") 12 else 0
        // "6" can be either half of the day. Two that fit are asked about again.
        hour <= 12 -> clock.hour % 12 == hour % 12
        else -> clock.hour == hour
    }

    private fun isAt(clock: LocalTime, said: MatchResult): Boolean {
        val (minutes, way, hour, half) = said.destructured
        val from = when (minutes) {
            "quarter" -> 15
            "half" -> 30
            else -> minutes.toInt()
        }
        if (from !in 1..59) return false
        val whole = clock.plusMinutes(if (way == "to") from.toLong() else -from.toLong())
        return whole.minute == 0 && isAt(whole, hour.toInt(), 0, half)
    }

    private fun isOn(rings: LocalDateTime, day: String, now: LocalDateTime): Boolean = when (day) {
        "today" -> rings.toLocalDate() == now.toLocalDate()
        "tonight" -> rings.toLocalDate() == now.toLocalDate() && rings.hour >= EVENING
        "tomorrow" -> rings.toLocalDate() == now.toLocalDate().plusDays(1)
        else -> rings.dayOfWeek.name.equals(day, ignoreCase = true)
    }

    private fun ringsAt(item: Item): LocalDateTime = Instant.ofEpochMilli(item.atMillis).atZone(ZoneId.systemDefault()).toLocalDateTime()

    /** Whether an alarm that rings [repeats] ("every weekday", "every Monday and Friday") rings on [day]. */
    private fun repeatsOn(repeats: String, clock: LocalTime, day: String, now: LocalDateTime): Boolean {
        val date = when (day) {
            "today", "tonight" -> now.dayOfWeek
            "tomorrow" -> now.dayOfWeek.plus(1)
            else -> DayOfWeek.valueOf(day.uppercase())
        }
        return (day != "tonight" || clock.hour >= EVENING) && when (repeats) {
            "every day" -> true
            "every weekday" -> date < DayOfWeek.SATURDAY
            "every weekend" -> date >= DayOfWeek.SATURDAY
            else -> repeats.contains(date.name, ignoreCase = true)
        }
    }

    private fun isIn(hour: Int, part: String): Boolean = when (part) {
        "morning" -> hour < 12
        "afternoon" -> hour in 12 until EVENING
        "evening" -> hour >= EVENING
        else -> hour >= EVENING || hour < 5
    }

    private fun isEvery(repeats: String, said: String): Boolean = when {
        said.startsWith("weekday") -> "weekday" in repeats
        said.startsWith("weekend") -> "weekend" in repeats
        else -> "every day" in repeats
    }

    private const val EVENING = 17

    // ---- The place in the list, and all of them ---------------------------------------------------------------------------

    private val THE_ONE_AROUND = Regex("^(?:the|my|that) |(?: (?:one|alarm|timer))?(?: (?:in|on) the list)?$")
    private val ORDINALS = listOf("first|1st", "second|2nd", "third|3rd", "fourth|4th", "fifth|5th").map { Regex("^(?:$it)$") }
    private val NUMBER = Regex("^number (one|two|three|four|five|[1-5])$")
    private val COUNTS = listOf("one", "two", "three", "four", "five")

    /** "The second one" is 1. Null when [words] are no place. */
    private fun place(words: String, size: Int): Int? {
        if (words == "last") return size - 1
        NUMBER.find(words)?.let { found -> return found.groupValues[1].let { it.toIntOrNull()?.minus(1) ?: COUNTS.indexOf(it) } }
        return ORDINALS.indexOfFirst { it.matches(words) }.takeIf { it >= 0 }
    }

    private val ALL = Regex("^(?:(all|both|every ?one|everything|the lot)(?: (?:of )?(?:them|those|these))?|(?:them|those|these) (all|both)|all (two|three|four|five|[2-5])(?: of them)?)$")

    /** "All of them", and "both" when there are two. Not "all my alarms", which can be more than the question named. */
    fun isAll(words: String, size: Int): Boolean {
        val match = ALL.find(words) ?: return false
        val (first, second, count) = match.destructured
        if (count.isNotEmpty()) return (count.toIntOrNull() ?: (COUNTS.indexOf(count) + 1)) == size
        return (first != "both" && second != "both") || size == 2
    }
}
