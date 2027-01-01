package com.kernel.ai.core.skills

/**
 * #3379: "set an alarm for 7am and an alarm for 6pm", "a pasta timer for 10 minutes and an egg timer for 5". [RouterClauses] cuts a message where
 * a new verb starts. Here the verb is said once, for all of them, so each alarm, timer or reminder is written out as a request of its own, as
 * [AlarmTimes] does for "7am and 8pm". The caller checks that each request routes as read.
 *
 * The whole clause must be such parts: a verb, then things to set with their time, day and name. With any other word it is not this shape. A
 * name or a purpose can have an "and" of its own ("for the eggs and bacon"), since a cut needs a whole part on both sides. ICU-safe: no
 * lookbehind, and no repeated group with overlapping alternatives.
 */
internal object ClockParts {

    enum class Kind(val intentName: String) { ALARM("set_alarm"), TIMER("set_timer"), REMINDER("add_reminder") }

    /**
     * [text] is one full request. Its route must have [label], and [seconds] for a timer with a length. [asks] when it gives no time, so the
     * app asks for it.
     */
    data class Request(val text: String, val kind: Kind, val label: String?, val seconds: Long?, val asks: Boolean)

    private const val MAX_CHARS = RouterClauses.PASTE_CHARS
    /** More than these are read, so that the reply can name them. */
    private const val MAX_PARTS = 6

    private val HEAD = Regex("^(?:${TimerWording.HEAD}|add|schedule|(?:i|we)(?:['\u2019]d| would) like) ", RegexOption.IGNORE_CASE)
    private val WAKE = Regex("^(?:wake|get) (?:me|us)(?: up)? (?=(?:at|for|tomorrow|on)\\b)", RegexOption.IGNORE_CASE)

    /** "Two timers, one for 5 minutes and one for 10", "two 5 minute timers". Groups: how many, a length, what. */
    private val COUNTED = Regex("^(two|2|three|3|a couple of) (?:(${LENGTH}) )?(alarm|timer)s(?:[,:]? |$)", RegexOption.IGNORE_CASE)
    private val SEVERAL = Regex("^(?:my )?(alarm|timer)s (?=for\\b|at\\b)", RegexOption.IGNORE_CASE)
    private val COUNTS = mapOf("two" to 2, "2" to 2, "a couple of" to 2, "three" to 3, "3" to 3)

    private val JOIN = Regex(",? (?:and|then|plus|&)(?: (?:then|also|again))* |, ", RegexOption.IGNORE_CASE)

    // ---- Times ------------------------------------------------------------------------------------------------------

    private const val NUMBER = "(?:\\d{1,4}|(?:$WRITTEN_TENS)(?:[ -](?:$WRITTEN_UNITS))?|$WRITTEN_TEENS|ten|$WRITTEN_UNITS)"
    private const val UNIT = "(?:hours?|hrs?|minutes?|mins?|seconds?|secs?)"
    private const val LENGTH = "(?:half an? hour|(?:$NUMBER|an?)(?: and a half)?[ -]?$UNIT(?: and a half)?(?:(?: and)? $NUMBER[ -]?$UNIT)?)"
    private const val TWELVE = "(?:(?:12 )?(?:noon|midday|midnight))"
    private const val CLOCK = "(?:$TWELVE|(?:[01]?\\d|2[0-3]):[0-5]\\d|${AlarmTimes.CLOCK})"

    private const val END = "(?= |$)"
    private val CLOCK_AT = Regex("(?:(?:for|at) )?($CLOCK)(${AlarmTimes.HALF})?$END", RegexOption.IGNORE_CASE)
    private const val WEEKDAY = "(?:mon|tues|wednes|thurs|fri|satur|sun)day"
    /** Written out as said, so that the reply still says that the alarm rings once (#3012). */
    private const val REPEAT = "(?:every day|(?:on )?(?:weekdays|weekends)|$WEEKDAY to $WEEKDAY)"
    private val DAY_AT = Regex("(?:for )?(?:from )?($REPEAT|(?:on )?${AlarmTimes.DAY})$END", RegexOption.IGNORE_CASE)
    private val LENGTH_AT = Regex("(?:(?:for|of) )?($LENGTH)$END", RegexOption.IGNORE_CASE)
    /** "An egg timer for 5" is minutes. "For 5, 10 and 15 minutes" has its unit at the end. */
    private val COUNT_AT = Regex("for ($NUMBER)$END", RegexOption.IGNORE_CASE)
    private val ONLY_COUNT = Regex("^$NUMBER$", RegexOption.IGNORE_CASE)
    private val NAME_AT = Regex("(?:called|named|labell?ed|for|to) ([^ ,]+(?: [^ ,]+){0,5})", RegexOption.IGNORE_CASE)

    private val UNITS = Regex("$UNIT\\b", RegexOption.IGNORE_CASE)

    // ---- What is set ------------------------------------------------------------------------------------------------

    /** Groups: the words before it, what it is. */
    private val THING = Regex("^(?:(?:an?|another|my|the|one more) )?((?:[^ ,]+ ){0,6}?)(alarm|timer)$END(?! clock\\b)", RegexOption.IGNORE_CASE)
    private val ANOTHER = Regex("^(?:another(?: one)?|one|a second one|a second|one more)$END", RegexOption.IGNORE_CASE)
    /** "And a 15 minute one", "and a 6am one". */
    private val A_ONE = Regex("^(?:an?|another) ([^,]+?) one$END", RegexOption.IGNORE_CASE)
    private val REMINDER = Regex("^(?:a|another) reminder (?:to|for|at|about|on|tomorrow|tonight)\\b", RegexOption.IGNORE_CASE)
    /** "A 5 minute and a 10 minute timer", "a 6am and a 7am alarm": the first has no thing of its own. */
    private val WITHOUT_THING = Regex("^(?:an?|another|my|the) ($LENGTH|$CLOCK${AlarmTimes.HALF})$", RegexOption.IGNORE_CASE)

    private class Part(
        val kind: Kind,
        /** It names what is set, so it has more of its own than a bare time: "an alarm for 8", not "one for 8" or "8". */
        val isOwn: Boolean,
        val clock: String = "",
        val half: String = "",
        val day: String = "",
        val length: String = "",
        /** A length without its unit. */
        val count: String = "",
        val name: String? = null,
        val whole: String = "",
        val isWake: Boolean = false,
        /** Only a number, with not even a "for". */
        val isBareCount: Boolean = false,
        /** The name came before the time, so it is for the times after it too: "for my pills at 7am and 8pm". */
        val isNameFirst: Boolean = false,
        /** Only a time, with not even "one" before it. */
        val isBare: Boolean = false,
    ) {
        val hasTime get() = clock.isNotEmpty() || length.isNotEmpty() || count.isNotEmpty() || kind == Kind.REMINDER
        fun with(
            clock: String = this.clock, half: String = this.half, day: String = this.day, length: String = this.length, name: String? = this.name,
            isNameFirst: Boolean = this.isNameFirst, isBare: Boolean = this.isBare,
        ) = Part(kind, isOwn, clock, half, day, length, count, name, whole, isWake, isBareCount, isNameFirst, isBare)
    }

    /** One request for each thing that [clause] sets, or null when it is not two or more of them. */
    fun split(clause: String): List<Request>? {
        if (clause.length > MAX_CHARS || !WORTH_READING.containsMatchIn(clause)) return null
        val text = THANKS.replace(RouterLeads.stripTrailingSignOffs(clause.trim()), "").trim().trim('!', '?', '.', ',', ' ').replace(SPACES, " ")
        WAKE.find(text)?.let { wake -> return requests(parts(text.substring(wake.range.last + 1), Kind.ALARM, isWake = true)) }
        val body = HEAD.replaceFirst(text, "")
        val counted = COUNTED.find(body)
        if (counted != null) {
            val (said, length, what) = counted.destructured
            val count = COUNTS.getValue(said.lowercase())
            val kind = kindOf(what)
            val rest = body.substring(counted.range.last + 1)
            val each = when {
                length.isNotEmpty() -> parts(listOf("for $length", rest).filter { it.isNotEmpty() }.joinToString(" "), kind)
                else -> parts(rest, kind)
            } ?: return null
            if (each.size == count) return requests(each)
            // "Two timers for 5 minutes". An alarm rings once at its time.
            return if (each.size == 1 && kind == Kind.TIMER && each[0].hasTime) requests(List(count) { each[0] }, mayRepeat = true) else null
        }
        val several = SEVERAL.find(body)
        return requests(if (several != null) parts(body.substring(several.range.last + 1), kindOf(several.groupValues[1])) else parts(body, null))
    }

    /** [words] as one request ("an alarm for 6pm"), or null. */
    fun one(words: String): Request? = thing(words.trim().trim('.', '!', '?').replace(SPACES, " "))?.takeIf { it.hasTime }?.let { write(listOf(it)).single() }

    /** [RouterLeads] keeps it after "am", which can be a verb. */
    private val THANKS = Regex("[ ,]+(?:please|thanks|thank you|cheers|ta)[ .!]*$", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("\\s+")
    private val WORTH_READING = Regex("\\b(?:alarms?|timers?|wake|get)\\b", RegexOption.IGNORE_CASE)

    private fun kindOf(what: String) = if (what.startsWith("a", ignoreCase = true)) Kind.ALARM else Kind.TIMER

    /** [text] as parts. [kind] is what was named before them ("two timers, …", "wake me …"), or null when the first part names it. */
    private fun parts(text: String, kind: Kind?, isWake: Boolean = false): List<Part>? {
        val read = mutableListOf<Part>()
        return read.takeIf { addParts(text, kind, isWake, it) }
    }

    private fun addParts(text: String, kind: Kind?, isWake: Boolean, read: MutableList<Part>): Boolean {
        if (read.size >= MAX_PARTS) return false
        fun part(words: String): Part? = if (read.isEmpty() && kind == null) thing(words) else next(words, read.lastOrNull(), kind ?: read.last().kind, isWake)
        val size = read.size
        for (join in JOIN.findAll(text)) {
            val words = text.substring(0, join.range.first)
            val rest = text.substring(join.range.last + 1)
            // A reminder takes the words after it.
            val part = (part(words) ?: withThingOf(words, rest).takeIf { read.isEmpty() && kind == null })?.takeIf { it.kind != Kind.REMINDER } ?: continue
            read += part
            if (addParts(rest, kind, isWake, read)) return true
            while (read.size > size) read.removeAt(read.lastIndex)
        }
        return part(text)?.let { read += it } != null
    }

    private fun withThingOf(words: String, rest: String): Part? {
        val time = WITHOUT_THING.find(words)?.groupValues?.get(1) ?: return null
        val next = JOIN.split(rest).firstNotNullOfOrNull { THING.find(it) } ?: return null
        val kind = kindOf(next.groupValues[2])
        // "A 5 minute" says a length and "a 6am" a clock, so the thing named later must be that one.
        return tail(time, kind, isOwn = true)?.takeIf { (it.length.isNotEmpty()) == (kind == Kind.TIMER) && it.hasTime }?.takeIf {
            // "A 1 hour and 15 minute timer" is one timer.
            kind == Kind.ALARM || ARTICLE.containsMatchIn(rest) || sizeOf(LENGTH_AT.find(rest)?.value.orEmpty(), last = false) >= sizeOf(it.length, last = true)
        }
    }

    private fun next(words: String, before: Part?, kind: Kind, isWake: Boolean): Part? {
        if (REMINDER.containsMatchIn(words)) return if (before == null) null else Part(Kind.REMINDER, isOwn = true, whole = "set $words")
        thing(words)?.let { return it }
        A_ONE.find(words)?.let { one ->
            return tail("${one.groupValues[1]}${words.substring(one.range.last + 1)}", kind, isOwn = false)?.takeIf { it.hasTime }
        }
        val rest = ANOTHER.find(words)?.let { words.substring(it.range.last + 1).trim() } ?: words
        if (rest.isEmpty()) return null
        if (kind == Kind.TIMER && rest == words && ONLY_COUNT.matches(rest)) return Part(kind, isOwn = false, count = rest, isBareCount = true, isBare = true)
        val part = tail(rest, kind, isOwn = false, isWake)?.with(isBare = rest == words) ?: return null
        if (!part.hasTime && part.day.isEmpty()) return null
        if (kind != Kind.TIMER || rest != words || before == null) return part
        // "An hour and 10 minutes" is one length, also "for the roast", and "5 minutes and 10" has no unit.
        return part.takeIf { part.length.isEmpty() || before.length.isEmpty() || before.name != null && part.name != null || sizeOf(part.length, last = false) >= sizeOf(before.length, last = true) }
    }

    /** "A 10 minute egg timer for the kids", "a gym alarm for 7am", "a timer". */
    private fun thing(words: String): Part? {
        val thing = THING.find(words) ?: return null
        val kind = kindOf(thing.groupValues[2])
        val before = thing.groupValues[1].trim()
        val after = words.substring(thing.range.last + 1).trim()
        var time: MatchResult? = null
        var name: String? = null
        if (before.isNotEmpty()) {
            time = (if (kind == Kind.TIMER) LENGTH_AT else CLOCK_AT).find(before)?.takeIf { it.range.first == 0 && !before.startsWith("for ", ignoreCase = true) }
            val rest = before.substring(time?.range?.last?.plus(1) ?: 0).trim()
            if (rest.isNotEmpty()) {
                val plain = AlarmName.withoutKind(rest)
                name = plain.takeIf { it.isNotEmpty() }?.let { said -> nameOf(said)?.takeIf { said.split(' ').none { word -> word.lowercase() in SMALL } } ?: return null }
            }
        }
        val said = tail(after, kind, isOwn = true) ?: return null
        if (time != null && said.hasTime || name != null && said.name != null) return null
        val isAlarm = kind == Kind.ALARM
        return Part(
            kind, isOwn = true,
            clock = if (isAlarm && time != null) time.groupValues[1] else said.clock,
            half = if (isAlarm && time != null) time.groupValues[2].trim() else said.half,
            day = said.day,
            length = if (!isAlarm && time != null) time.groupValues[1] else said.length,
            count = said.count,
            name = name ?: said.name,
            isNameFirst = name != null || said.isNameFirst,
        )
    }

    /** The time, the day and the name after the thing, in any order, each once. Null when there are other words. */
    private fun tail(words: String, kind: Kind, isOwn: Boolean, isWake: Boolean = false): Part? {
        var clock = ""
        var half = ""
        var day = ""
        var length = ""
        var count = ""
        var name: String? = null
        var isNameFirst = false
        var at = 0
        while (at < words.length) {
            if (words[at] == ' ') { at++; continue }
            val clockAt = if (kind == Kind.ALARM && clock.isEmpty()) CLOCK_AT.matchAt(words, at) else null
            val dayAt = if (kind == Kind.ALARM && day.isEmpty()) DAY_AT.matchAt(words, at) else null
            val isOpen = kind == Kind.TIMER && length.isEmpty() && count.isEmpty()
            val lengthAt = if (isOpen) LENGTH_AT.matchAt(words, at) else null
            val countAt = if (isOpen && lengthAt == null) COUNT_AT.matchAt(words, at) else null
            val match = clockAt ?: dayAt ?: lengthAt ?: countAt
            when {
                clockAt != null -> { clock = clockAt.groupValues[1]; half = clockAt.groupValues[2].trim() }
                dayAt != null -> day = dayAt.groupValues[1]
                lengthAt != null -> length = lengthAt.groupValues[1]
                countAt != null -> count = countAt.groupValues[1]
                name != null || isWake -> return null
                else -> {
                    val said = NAME_AT.matchAt(words, at) ?: return null
                    // The name ends before the first time or day.
                    val end = said.groupValues[1].indices.filter { said.groupValues[1][it] == ' ' }.map { said.range.last + 1 - said.groupValues[1].length + it }
                        .firstOrNull { space -> startsTime(words, space + 1, kind) } ?: (said.range.last + 1)
                    name = nameOf(words.substring(said.range.last + 1 - said.groupValues[1].length, end)) ?: return null
                    isNameFirst = clock.isEmpty() && length.isEmpty() && count.isEmpty()
                    at = end
                    continue
                }
            }
            at = match!!.range.last + 1
        }
        return Part(kind, isOwn, clock, half, day, length, count, name?.takeIf { it !in FOR_THE_SPEAKER }, isWake = isWake, isNameFirst = isNameFirst)
    }

    private fun startsTime(words: String, at: Int, kind: Kind): Boolean =
        if (kind == Kind.ALARM) CLOCK_AT.matchAt(words, at) != null || DAY_AT.matchAt(words, at) != null
        else LENGTH_AT.matchAt(words, at) != null || COUNT_AT.matchAt(words, at) != null

    private val ARTICLE = Regex("^(?:the|an?|my|our) ", RegexOption.IGNORE_CASE)
    private val FOR_THE_SPEAKER = setOf("me", "us")
    private const val MAX_NAME_WORDS = 5

    /** Words that start another thought, so that they are in no name here: "for work and what's the weather", "if I'm late". */
    private val NOT_IN_A_NAME = (
        "what what's whats how when where who who's why which if unless or but so because i i'm i'll i've it it's is are was were not don't no please that this it " +
            "alarm alarms timer timers reminder reminders list calendar diary every each daily weekly minute minutes hour hours second seconds am pm " +
            "monday tuesday wednesday thursday friday saturday sunday weekday weekdays weekend weekends"
        ).split(' ').toSet()

    private fun nameOf(words: String): String? {
        val name = words.trim().replace(ARTICLE, "")
        val all = name.lowercase().replace('\u2019', '\'').split(' ')
        return name.takeIf {
            all.size in 1..MAX_NAME_WORDS && all.none { word -> word.isEmpty() || word.first().isDigit() || word in NOT_IN_A_NAME } &&
                all.first() !in JOINERS && all.last() !in JOINERS
        }
    }

    /** In no name that stands before "alarm" or "timer": "a note to buy a timer". */
    private val SMALL = setOf("a", "an", "the", "for", "to", "at", "on", "of", "in", "with", "my", "your", "needs", "need", "have", "has")
    private val JOINERS = setOf("and", "then", "plus", "&", "a", "an", "the", "for", "to", "at", "on")

    /** The size of the first or the last unit in [length], in seconds. */
    private fun sizeOf(length: String, last: Boolean): Int {
        val units = UNITS.findAll(length).toList()
        return when ((if (last) units.lastOrNull() else units.firstOrNull())?.value?.first()?.lowercaseChar()) { 'h' -> 3600; 's' -> 1; else -> 60 }
    }

    // ---- Written out ------------------------------------------------------------------------------------------------

    private fun requests(parts: List<Part>?, mayRepeat: Boolean = false): List<Request>? {
        if (parts == null || parts.size < 2) return null
        // "An alarm for 7am and a timer" asks for the timer. Two of them without a time are for the model.
        val untimed = parts.filter { !it.hasTime && it.day.isEmpty() }
        if (untimed.size > 1 || untimed.any { part -> parts.any { it !== part && it.kind == part.kind } }) return null
        // "5 minutes and 10" is asked about, as one timer.
        if (parts.last().isBareCount) return null
        val timed = withSharedTimes(withNames(withUnits(parts))) ?: return null
        return write(timed).let { if (mayRepeat) it else it.distinct() }.takeIf { it.size > 1 }
    }

    private fun withNames(parts: List<Part>): List<Part> {
        val out = parts.toMutableList()
        for (i in 1 until out.size) if (out[i].isBare && out[i].name == null && out[i - 1].isNameFirst && out[i].kind == out[i - 1].kind) {
            out[i] = out[i].with(name = out[i - 1].name, isNameFirst = true)
        }
        return out
    }

    /** "20 minute" as "20 minutes", since the reply can read it out. */
    private fun plural(length: String): String = ONE_UNIT.replace(length) { if (it.groupValues[1].lowercase() in ONE) it.value else "${it.value}s" }

    private val ONE_UNIT = Regex("([^ -]+)[ -](?:hour|hr|minute|min|second|sec)$", RegexOption.IGNORE_CASE)
    private val ONE = setOf("1", "one", "a", "an", "half")

    private fun withUnits(parts: List<Part>): List<Part> = parts.mapIndexed { i, part ->
        if (part.count.isEmpty()) return@mapIndexed part
        val unit = parts.drop(i + 1).takeIf { part.isBareCount || !parts.getOrElse(i + 1) { part }.isOwn }?.firstOrNull { it.length.isNotEmpty() }
            ?.let { UNITS.find(it.length)?.value } ?: "minutes"
        part.with(length = "${part.count} $unit")
    }

    /**
     * "7am on monday and wednesday", "monday and tuesday at 7am", "7 and one for 8pm", "6am tomorrow and one for 7am": what a part leaves out
     * is in the part beside it. A part that names its own alarm shares only a day said before it. Null when it is not clear.
     */
    private fun withSharedTimes(parts: List<Part>): List<Part>? {
        val out = parts.toMutableList()
        fun isAlarm(i: Int) = i in out.indices && out[i].kind == Kind.ALARM && (out[i].hasTime || out[i].day.isNotEmpty())
        for (i in out.indices) if (isAlarm(i) && out[i].clock.isEmpty()) {
            val from = listOf(i - 1, i + 1).firstOrNull { isAlarm(it) && out[it].clock.isNotEmpty() && (it < i || !out[it].isOwn) } ?: return null
            if (out[i].isOwn && from < i) return null
            out[i] = out[i].with(clock = out[from].clock, half = out[from].half)
        }
        for (i in out.indices.reversed()) if (isAlarm(i) && isAlarm(i + 1) && !out[i + 1].isOwn) {
            val next = out[i + 1]
            if (out[i].half.isEmpty() && next.half.isNotEmpty() && hourOf(out[i].clock) != null) {
                // "11 and one for 1 pm" do not share the last word.
                if (hourOf(out[i].clock)!! <= (hourOf(next.clock) ?: -1)) out[i] = out[i].with(half = next.half)
            }
            if (out[i].day.isEmpty() && next.isBare) out[i] = out[i].with(day = dayFor(out[i], next.day))
        }
        for (i in 1 until out.size) if (isAlarm(i) && isAlarm(i - 1) && out[i].day.isEmpty() && !TODAY.containsMatchIn(out[i - 1].day)) {
            out[i] = out[i].with(day = dayFor(out[i], out[i - 1].day))
        }
        return out
    }

    /** "10pm tonight and one for 6am": the second is not tonight. */
    private val TODAY = Regex("^(?:today|tonight|this )", RegexOption.IGNORE_CASE)
    private val PART_OF_DAY = Regex(" ?(?:(?:in the|this|at) )?(?:morning|arvo|afternoon|evening|night)$", RegexOption.IGNORE_CASE)

    /** The [day] of the part beside [part]. "7am tomorrow morning and 6pm" share only "tomorrow". */
    private fun dayFor(part: Part, day: String): String = if (part.half.isEmpty() && hourOf(part.clock) != null) day else day.replace(PART_OF_DAY, "")

    private val EXPLICIT = Regex("^(?:0\\d|1[3-9]|2\\d):|$TWELVE", RegexOption.IGNORE_CASE)

    private fun hourOf(clock: String): Int? = if (EXPLICIT.containsMatchIn(clock)) null else AlarmTimes.hourOf(clock)

    private fun write(parts: List<Part>): List<Request> = parts.map { part ->
        // "A timer for the eggs" has no length. The app asks for it, and the question comes only without the name.
        val name = part.name.takeIf { part.hasTime }
        val called = name?.let { "called $it" }.orEmpty()
        val words = when (part.kind) {
            Kind.REMINDER -> listOf(part.whole)
            Kind.TIMER -> listOf("set a timer", if (part.length.isEmpty()) "" else "for ${plural(part.length)}", called)
            Kind.ALARM -> {
                // "Midnight tomorrow" can be the start or the end of that day, so it stays as said.
                val isNight = part.clock.contains("midnight", ignoreCase = true) && (part.day.isEmpty() || part.day.equals("tonight", ignoreCase = true))
                val isTwelve = isNight || part.clock.contains("noon", ignoreCase = true) || part.clock.contains("midday", ignoreCase = true)
                val time = if (!isTwelve) listOf(part.clock, part.half) else listOf(if (isNight) "12 am" else "12 pm")
                val day = part.day.takeUnless { isNight }.orEmpty()
                listOf(if (part.isWake) "wake me at" else if (part.clock.isEmpty()) "set an alarm" else "set an alarm for") + time + listOf(day, called)
            }
        }
        Request(
            words.filter { it.isNotEmpty() }.joinToString(" "), part.kind, name,
            part.length.takeIf { it.isNotEmpty() }?.let(TimerWording::secondsOf), asks = !part.hasTime,
        )
    }
}
