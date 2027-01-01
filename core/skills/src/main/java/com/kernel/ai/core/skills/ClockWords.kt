package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult

/** Clock times that the reminder and alarm patterns do not read as they are said (#2826, #3012). */
internal object ClockWords {

    private const val HOUR = "(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"

    /** "2030" is a clock at the start of a time phrase or after "at", "for" or "by". "2575" and "2060" are not. */
    private val FOUR_DIGITS = Regex("^([^\\d]*\\b(?:at|for|by) |)([01]\\d|2[0-3])([0-5]\\d)(?![\\d:]|\\.\\d| ?[ap]\\.?m\\b)")

    /** [phrase], a time phrase in lower case, with "2030" as "20:30". It was read as its first two digits, 20:00. */
    fun withFourDigitClock(phrase: String): String = FOUR_DIGITS.replace(phrase, "$1$2:$3")

    const val CLOCK = "(?:\\d{1,2}(?!\\d)|(?:$HOUR|noon|midday|midnight|half|quarter)\\b)"
    private val OR_CLOCK = Regex("^ ?(?:(?:today|tonight|tomorrow) )?or (?:at |maybe )?$CLOCK")
    private val CLOCK_OR = Regex("\\b(?:$HOUR|noon|midday|midnight) or (?:at |maybe )?$")

    /** True when the clock at [clock] in [phrase] is one of two: "8pm or 9pm". Not "7 or so". */
    fun isOneOfTwo(phrase: String, clock: IntRange): Boolean =
        OR_CLOCK.containsMatchIn(phrase.substring(clock.last + 1)) || CLOCK_OR.containsMatchIn(phrase.substring(0, clock.first))

    private const val DAY = "(?:tonight|tomorrow|(?:on )?(?:mon|tues|wednes|thurs|fri|satur|sun)day)"
    private val MIDDAY = Regex("\\bat midday\\b", RegexOption.IGNORE_CASE)
    private val HOUR_BEFORE_DAY = Regex("\\b(at|by|for) ($HOUR)(?= $DAY\\b)", RegexOption.IGNORE_CASE)

    /** "For seven on friday" as "for 7 on friday". */
    fun withHourDigits(text: String): String = HOUR_BEFORE_DAY.replace(text) { "${it.groupValues[1]} ${spokenHourWord(it.groupValues[2])}" }

    private val DAY_IN_THE_PART = Regex(
        "\\b((?:tomorrow|(?:mon|tues|wednes|thurs|fri|satur|sun)day) )in the (morning|arvo|afternoon|evening)(?= at $CLOCK)",
        RegexOption.IGNORE_CASE,
    )

    /** "On friday in the morning at 9" as "on friday morning at 9", which the patterns read. */
    fun withPartBesideDay(text: String): String = DAY_IN_THE_PART.replace(text) { "${it.groupValues[1]}${plainPart(it.groupValues[2])}" }

    fun plainPart(part: String): String = if (part.equals("arvo", ignoreCase = true)) "afternoon" else part

    /** "At quarter to five tonight" at the end is "tonight at quarter to five", which the patterns read. */
    private val CLOCK_THEN_DAY = Regex(
        "\\b(at (?:(?:half|(?:quarter|five|ten|twenty|\\d{1,2}) (?:past|to)|half past) )?(?:\\d{1,2}(?::\\d{2})?|$HOUR)) (tonight|tomorrow)(?=[.!?]*$)",
        RegexOption.IGNORE_CASE,
    )

    /**
     * [own], or the route of [input] with its clock in words that the patterns read. Only a reminder or an alarm without a time
     * is read again, and the second reading counts only when it is the same request with a time.
     */
    fun placed(input: String, own: RouteResult, route: (String) -> RouteResult): RouteResult {
        val asked = intentOf(own)?.takeIf { it.intentName in DatedRequest.INTENTS && !hasTime(it) } ?: return own
        val plain = withHourDigits(MIDDAY.replace(input, "at noon"))
        return sequenceOf(plain, CLOCK_THEN_DAY.replace(plain, "$2 $1")).filter { it != input }.distinct().map(route).firstOrNull {
            intentOf(it)?.let { read -> read.intentName == asked.intentName && hasTime(read) } == true
        } ?: own
    }

    // ---- Alarms that say their time in words the patterns do not read (#3403) ------------------------------------------

    /** Not one of two: "noon or 1pm", "noon and 6pm". */
    private val TWELVE = Regex("\\b(for|at) (?:(?:12|twelve) )?(noon|midday|midnight)\\b(?! (?:or|and|&) (?:(?:at|for) )?$CLOCK)", RegexOption.IGNORE_CASE)
    private val TONIGHT = Regex("\\btonight (at midnight)\\b|\\b(midnight) tonight\\b", RegexOption.IGNORE_CASE)
    private val ANY_DAY = Regex("\\b(?:today|tonight|tomorrow|(?:mon|tues|wednes|thurs|fri|satur|sun)days?)\\b", RegexOption.IGNORE_CASE)

    private const val HALF = " ?[ap]\\.?m\\b\\.?"
    private const val TIME = "(?:12 )?(?:noon|midday|midnight)|\\d{1,2}(?:[:.]\\d{2})?(?:$HALF)?|$HOUR(?: (?:fifteen|thirty|forty[ -]five))?$HALF"
    private const val WEEKDAY = "(?:mon|tues|wednes|thurs|fri|satur|sun)day"

    /** Groups: the time, a day with a word of its own, a day or days after "on", the name or what the alarm is for. */
    private val TIME_BEFORE_ALARM = Regex(
        "^(?:(?:(?:(?:i|we) )?(?:need|want)|set|make|create|add|schedule|put|start|give|get)(?: (?:me|us|up|on))? (?:(?:an?|another|my|the|our) )?|an? |another )?($TIME) alarm" +
            "(?: (?:for |on )?(?:((?:today|tonight|tomorrow)(?: (?:morning|arvo|afternoon|evening|night))?|(?:every|each) [a-z]+)|" +
            "((?:(?:this|next) )?${WEEKDAY}s?(?: (?:morning|arvo|afternoon|evening|night|to $WEEKDAY))?|weekdays|weekends)))?" +
            "( (?:for|called|named|labell?ed) [^,.;!?]+)?$",
        RegexOption.IGNORE_CASE,
    )

    private const val ONE_DAY = "(?:today|tonight|tomorrow|(?:(?:this|next) )?$WEEKDAY)"
    private const val PART_AFTER = "(?: (?:morning|arvo|afternoon|evening|night))?"

    /** "A 6am alarm for tomorrow to go to the gym", "for tomorrow's meeting". Groups: a day, a day after "on", what it is for. */
    private val DAY_THEN_WHAT = Regex("^for (?:((?:today|tonight|tomorrow)$PART_AFTER)|((?:(?:this|next) )?$WEEKDAY$PART_AFTER))(?:['\u2019]s| to) (.+)$", RegexOption.IGNORE_CASE)
    private val ANY_TIME = Regex("\\d|\\bat $CLOCK", RegexOption.IGNORE_CASE)
    private val STARTS_WITH_DAY = Regex("^for $ONE_DAY\\b", RegexOption.IGNORE_CASE)

    /**
     * #3403: [own], or the route of [input] with the time it gives: "an alarm for noon" as "for 12 pm", "a 6am alarm for tomorrow" as "an alarm
     * for 6am tomorrow". Only an alarm without a time, or no request at all, is read again. "Midnight tomorrow" can be the start or the
     * end of that day, and "12" noon or midnight, so the app still asks.
     */
    fun alarmAtItsTime(input: String, own: RouteResult, route: (String) -> RouteResult): RouteResult {
        if (input.length > MAX_ALARM_CHARS || !(own is RouteResult.FallThrough && own.frame == null || isAlarmWithoutTime(own))) return own
        val text = RouterLeads.stripTrailingSignOffs(RouterLeads.strip(input).text).trim(' ', ',', '.', '!', '?')
        val said = TIME_BEFORE_ALARM.find(text)?.let { match ->
            val (time, said, onSaid, called) = match.destructured
            val dayFirst = DAY_THEN_WHAT.find(called.trim())?.destructured
            // "For tomorrow because I have work": the day would be lost in the name, so the app asks. So it does for "tomorrow's 7am flight".
            val isUnclear = if (dayFirst == null) STARTS_WITH_DAY.containsMatchIn(called.trim()) else ANY_TIME.containsMatchIn(dayFirst.component3())
            if (isUnclear) return own
            val day = dayFirst?.component1() ?: said
            val onDay = dayFirst?.component2() ?: onSaid
            val name = dayFirst?.let { "called ${it.component3()}" } ?: called
            listOf("set an alarm for $time", day, if (onDay.isEmpty()) "" else "on $onDay", name.trim()).filter { it.isNotEmpty() }.joinToString(" ")
        } ?: text.takeIf { own !is RouteResult.FallThrough } ?: return own
        val plain = withTwelve(said) ?: said
        return if (plain == text) own else route(plain).takeIf { intentOf(it)?.let { read -> read.intentName == ALARM && hasTime(read) } == true } ?: own
    }

    private fun withTwelve(text: String): String? {
        val twelve = TWELVE.find(text) ?: return null
        val isMidnight = twelve.groupValues[2].equals("midnight", ignoreCase = true)
        val plain = if (isMidnight) TONIGHT.replace(text, "$1$2") else text
        if (isMidnight && ANY_DAY.containsMatchIn(plain)) return null
        return TWELVE.replaceFirst(plain, if (isMidnight) "$1 12 am" else "$1 12 pm")
    }

    private const val ALARM = "set_alarm"
    private const val MAX_ALARM_CHARS = 160

    /** "12 noon" was asked about as "12". */
    private fun isAlarmWithoutTime(own: RouteResult): Boolean = intentOf(own)?.let { asked ->
        asked.intentName == ALARM && "time" !in asked.params && asked.params[BARE_TIME_PARAM].let { it == null || it == "00:00" }
    } == true

    private fun intentOf(result: RouteResult): MatchedIntent? =
        (result as? RouteResult.RegexMatch)?.intent ?: (result as? RouteResult.NeedsSlot)?.intent

    private fun hasTime(intent: MatchedIntent): Boolean = "time" in intent.params || BARE_TIME_PARAM in intent.params
}
