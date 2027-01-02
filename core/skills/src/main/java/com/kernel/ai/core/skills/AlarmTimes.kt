package com.kernel.ai.core.skills

/**
 * #2726: "set an alarm at 7 a.m. and 8 p.m." is one alarm for each time. The whole request must be the head, two or three plain
 * times with "and" before the last, and at most a day. With any other word ("and 8 p.m. is dinner", "for work", "every day") it is
 * not this shape.
 */
internal object AlarmTimes {

    private const val WORD_HOUR = "(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"
    private const val HOUR = "(?:1[0-2]|0?[1-9]|$WORD_HOUR)"
    const val CLOCK = "(?:(?:half(?: past)?|quarter (?:past|to)) $HOUR|$WORD_HOUR (?:fifteen|thirty|forty[ -]five)|" +
        "$HOUR(?:[:.][0-5]\\d| o'?clock)?)"
    const val HALF = "(?: ?[ap](?:m\\b|\\.m\\.?))"
    private const val PART = "(?:morning|arvo|afternoon|evening|night)"
    private const val WEEKDAY = "(?:mon|tues|wednes|thurs|fri|satur|sun)day"
    const val DAY = "(?:(?:(?:on )?(?:next |this )?$WEEKDAY|today|tomorrow)(?: $PART)?|tonight|(?:in the|this|at) $PART)"
    private const val NEXT = "(?:, ?(?:(?:and|&) )?| (?:and|&) )(?:(?:also|then) )?(?:(?:another|one)(?: one| alarm)? )?(?:(?:for|at) )?"

    private val TIME_RE = Regex("($CLOCK)($HALF)?(?: ($DAY))?", RegexOption.IGNORE_CASE)
    private val NEXT_RE = Regex(NEXT, RegexOption.IGNORE_CASE)
    private val HEAD_RE = Regex(
        "^(?:set|create|make|add)(?: me)? (?:(?:an?|my|the|(two|2|three|3)) )?alarms? (?:(?:for|at) )?" +
            "(?:((?:on )?$WEEKDAY|today|tomorrow|tonight) )?(?:(?:for|at) )?",
        RegexOption.IGNORE_CASE,
    )
    private val COUNTS = mapOf("two" to 2, "2" to 2, "three" to 3, "3" to 3)
    private val HOURS = listOf("twelve", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven")
    private const val MAX_CHARS = 120
    private const val MAX_ALARMS = QuickIntentRouter.RouteResult.Clauses.MAX_CLAUSES

    private class Time(val clock: String, val half: String, val day: String) {
        /** The hour on the dial, 12 as 0. */
        val hour: Int = hourOf(clock)
    }

    fun hourOf(clock: String): Int = CLOCK_HOUR_RE.findAll(clock.lowercase()).last().value.let { word -> word.toIntOrNull()?.rem(12) ?: HOURS.indexOf(word) }

    /** The minutes of "6:30" and "six thirty" are not the hour. */
    private val CLOCK_HOUR_RE = Regex("(?<![:.\\d])\\d{1,2}|\\b(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\\b")

    /** One request for each alarm that [clause] asks for, or null when it is not two or three plain times. */
    fun split(clause: String): List<String>? {
        val text = RouterLeads.stripTrailingSignOffs(clause.trim()).trim().trimEnd('!', '?', ',', ' ')
        if (text.length > MAX_CHARS) return null
        val request = RouterFrames.needToPayload(text) ?: text
        val head = HEAD_RE.find(request) ?: return null
        val times = timesIn(request.substring(head.range.last + 1)) ?: return null
        val said = COUNTS[head.groupValues[1].lowercase()]
        if (times.size !in 2..MAX_ALARMS || (said != null && said != times.size)) return null
        val days = days(times, head.groupValues[2]) ?: return null
        return times.mapIndexed { i, time ->
            // "7 and 8 pm" and "6 and 6:30 am" share the last word. "11 and 1 pm" do not.
            val next = times.drop(i).firstOrNull { it.half.isNotEmpty() }
            if (next != null && time.hour > next.hour) return null
            listOf("set an alarm for", time.clock, next?.half.orEmpty().trim(), days[i]).filter { it.isNotEmpty() }.joinToString(" ")
        }.takeIf { it.distinct().size == times.size }
    }

    private fun timesIn(text: String): List<Time>? {
        val times = mutableListOf<Time>()
        var at = 0
        var joined = false
        while (true) {
            val time = TIME_RE.matchAt(text, at) ?: return null
            times += Time(time.groupValues[1], time.groupValues[2], time.groupValues[3].trim())
            at = time.range.last + 1
            if (at == text.trimEnd('.').length || at == text.length) return times.takeIf { joined }
            val next = NEXT_RE.matchAt(text, at) ?: return null
            joined = next.value.contains("and ", ignoreCase = true) || '&' in next.value
            at = next.range.last + 1
        }
    }

    /** The day of each time. One day, before the first time or after the last, is for all of them. Null when it is not clear. */
    private fun days(times: List<Time>, first: String): List<String>? = when {
        times.all { it.day.isEmpty() } -> times.map { first }
        first.isNotEmpty() -> null
        times.all { it.day.isNotEmpty() } -> times.map { it.day }
        times.dropLast(1).all { it.day.isEmpty() } -> times.map { times.last().day }
        else -> null
    }
}
