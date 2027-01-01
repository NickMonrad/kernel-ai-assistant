package com.kernel.ai.core.skills

/**
 * #3347, #3368: how people ask for a timer, and how speech recognition writes it: "set us 17 mine timer", "chuck on a ten minute timer",
 * "a timer for an hour thirty". [plain] gives the same request in the words that the timer patterns read.
 *
 * The whole clause must be the request, so a question, a story or a reminder that holds a timer is never changed. ICU-safe: no lookbehind.
 */
internal object TimerWording {

    private const val MAX_CHARS = 120
    private const val NUMBER = "(?:\\d{1,3}\\.\\d{1,2}|\\d{1,4}|(?:$WRITTEN_TENS)(?:[ -](?:$WRITTEN_UNITS))?|$WRITTEN_TEENS|ten|$WRITTEN_UNITS)"
    private const val UNIT = "(?:hours?|hrs?|minutes?|mins?|seconds?|secs?|[hms])(?!\\p{L})"

    /** What speech recognition makes of "min" and "minute". Only directly between a number and "timer": "that timer is mine". */
    private const val HEARD_UNIT = "(?:mines?|min it|minit)\\b"

    /** "An hour", "a minute". "A second timer" is another timer. */
    private const val ONE = "an?(?= (?:hour|hr|minute|min)\\b)"

    /** Groups: count, its half, unit, a half after it, "and", the rest and its unit. "Half an hour" has none of them. */
    private const val LENGTH = "(?:half an? hour|half hour|($NUMBER|$ONE)( and a half)?[ -]?($UNIT|$HEARD_UNIT)( and a half\\b)?(?:( and)? ?($NUMBER)(?:\\b|(?=[hms]))(?:[ -]?($UNIT))?)?)"

    /** "Set us a", "setus", "chuck on a", "give me a", "put a". A bare "give" or "get" is not a request for a timer. */
    private const val PUT_ON = "(?:chuck|put|stick|whack|pop|throw|bung)"
    private const val HEAD = "(?:setus|(?:set|start|create|make|begin|do|$PUT_ON)(?: (?:us|me))?(?: (?:on|up))?|(?:give|get) (?:us|me)|" +
        "(?:i|we) (?:need|want)|(?:can|could) (?:i|we) (?:get|have)|let['\u2019]?s (?:do|have|set))"
    private const val ARTICLE = "(?:an?|the|my|another) "

    /** "Egg" in "ten minute egg timer". */
    private const val KIND = "(?:(?!(?:and|then|to|for|on|before|after|until|is|was|start|set|stop|cancel|my|the|your|timer|am|pm)\\b)[\\p{L}'-]+ ){0,2}"
    private const val TAIL = "(?: on)?(?: from now)?((?: (?:for|to|called|named|labell?ed) [^,;.!?]+)?)"

    private val LENGTH_FIRST = Regex("^(?:$HEAD )?(?:$ARTICLE)??$LENGTH ($KIND)timer$TAIL$", RegexOption.IGNORE_CASE)
    private val TIMER_FIRST = Regex("^(?:$HEAD )?(?:$ARTICLE)?timer(?: on)?(?: (?:for|of))? (?:about |around )?$LENGTH$TAIL$", RegexOption.IGNORE_CASE)
    private val WHOLE_LENGTH = Regex("^(?:for |about |around )?$LENGTH$", RegexOption.IGNORE_CASE)

    private val WHOLE_NUMBER = Regex("^(?:for |about |around )?($NUMBER)$", RegexOption.IGNORE_CASE)
    private const val MAX_BARE_MINUTES = 180

    /**
     * "Set my ten minute timer to fifteen minutes", "make my 10 minute timer 15 minutes": the last length is the new one. Groups of the new
     * length as in [LENGTH], after its bare number. "To take the bread out" is what the timer is for.
     */
    private val CHANGE = Regex(
        "^(?:(?:$HEAD|change|make|move|switch|adjust|extend|increase|reduce|shorten) )?(?:(?:$ARTICLE)|that |this )?$LENGTH ${KIND}timer " +
            "(?:to (?:be )?(?:about )?($NUMBER)|(?:(?:to|for) )?(?:be )?(?:about )?$LENGTH)(?: instead| now)?$",
        RegexOption.IGNORE_CASE,
    )
    private const val NEW_NUMBER = 8

    /** "Extend my 10 minute timer by 5 minutes", "add 5 minutes to my 10 minute timer". */
    private val MORE_OR_LESS = Regex(
        "^(?:(?:$HEAD|change|move|adjust|extend|increase|reduce|shorten|lengthen) )?(?:(?:$ARTICLE)|that |this )?(?:$LENGTH )?${KIND}timer by (?:about )?(?:$LENGTH|$NUMBER)$|" +
            "^add (?:another )?$LENGTH (?:on )?to (?:(?:$ARTICLE)|that |this )?(?:$LENGTH )?${KIND}timer$",
        RegexOption.IGNORE_CASE,
    )

    /** True when [clause] gives a timer that has a length another one. The app can't change a running timer, so the model answers. */
    fun isChange(clause: String): Boolean = clause.length <= MAX_CHARS && clause.contains("timer", ignoreCase = true) &&
        words(clause).let { CHANGE.matches(it) || MORE_OR_LESS.matches(it) }

    /** The new length of a change request, in seconds, or null when [clause] is none or the length is not clear. */
    fun newLengthOf(clause: String): Long? {
        if (!isChange(clause)) return null
        val groups = CHANGE.find(words(clause))?.groupValues ?: return null
        if (groups[NEW_NUMBER].isNotEmpty()) return numberOf(groups[NEW_NUMBER])?.let { (it * 60).toLong() }?.takeIf { it > 0 }
        return seconds(groups.subList(NEW_NUMBER + 1, NEW_NUMBER + 1 + LENGTH_GROUPS))
    }

    private const val LENGTH_GROUPS = 7

    /** The index of the group after [LENGTH]: [KIND] in the first pattern, the tail in the second. */
    private const val AFTER_LENGTH = 8

    private const val CLOCK_HOUR = "(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"

    /**
     * A timer whose length is not clear, so the app asks for it: none ("set us a timer"), a number with no unit ("set a 17 timer", "a 17 line
     * timer"), or one that can be hours and minutes, minutes and seconds or a clock ("for one thirty", "for 1:30").
     */
    private val UNCLEAR = Regex(
        "^(?:(?:setus|(?:set|start|create|make|begin|do|$PUT_ON) (?:us|me|on|up|us up|me up)|$PUT_ON|(?:give|get) (?:us|me)) (?:$ARTICLE)?timer(?: on)?|" +
            "$HEAD (?:$ARTICLE)?$NUMBER (?:(?!$UNIT|[ap]m\\b)[\\p{L}'-]+ )?timer|" +
            "(?:$HEAD )?(?:$ARTICLE)?timer for (?:$CLOCK_HOUR (?:ten|fifteen|(?:twenty|thirty|forty|fifty)(?:[ -]five)?)|\\d{1,2}[: ][0-5]\\d))$",
        RegexOption.IGNORE_CASE,
    )

    /** The first words of a timer request that no other command opens with ("give us a 5 minute timer"). For [RouterClauses]. */
    const val REQUEST_HEAD = "(?:setus|(?:give|get)\\s+(?:us|me)|$PUT_ON(?:\\s+(?:us|me))?(?:\\s+on)?)\\s+(?:an?\\s+)?" +
        "(?:[\\p{L}\\d'-]+\\s+){0,6}?timer(?=\\s*(?:[,.;!?]|$)|\\s+(?:on|for|to|called|named|please|thanks|and|then)\\b)"

    private val SPACES = Regex("\\s+")
    private val JOINED_LENGTH = Regex("\\dh\\d", RegexOption.IGNORE_CASE)
    private val PLAIN_UNIT = Regex(UNIT, RegexOption.IGNORE_CASE)

    private fun words(clause: String): String = RouterLeads.stripTrailingSignOffs(RouterLeads.strip(clause).text)
        .replace(SPACES, " ").trim(' ', ',', '.', '!', '?')

    /** True when [clause] is a timer with its length and nothing else, with or without a verb: "17 minute timer". */
    fun isRequest(clause: String): Boolean = clause.length <= MAX_CHARS && !isChange(clause) && words(clause).let { LENGTH_FIRST.matches(it) || TIMER_FIRST.matches(it) }

    /** [clause] in the words that the timer patterns read, or null when it is no timer request or they read it already. */
    fun plain(clause: String): String? {
        if (clause.length > MAX_CHARS || !clause.contains("timer", ignoreCase = true) || isChange(clause)) return null
        val said = words(clause)
        LENGTH_FIRST.find(said)?.let { match ->
            if (isRead(match, mayHaveTwo = false)) return null
            val seconds = seconds(match) ?: return BARE
            return "set a $seconds second ${match.groupValues[AFTER_LENGTH]}timer${match.groupValues[AFTER_LENGTH + 1]}"
        }
        TIMER_FIRST.find(said)?.let { match ->
            if (isRead(match, mayHaveTwo = true)) return null
            val seconds = seconds(match) ?: return BARE
            return "set a timer for $seconds seconds${match.groupValues[AFTER_LENGTH]}"
        }
        return BARE.takeIf { UNCLEAR.matches(said) }
    }

    private const val BARE = "set a timer"

    /**
     * The seconds of an answer to "How long?" that is only a length ("an hour thirty"), or null. A number alone is minutes, as in
     * [ClockRequest.timerLengthInMessage]: "20" was 20 seconds.
     */
    fun secondsOf(answer: String): Long? {
        if (answer.length > MAX_CHARS) return null
        val said = words(answer)
        WHOLE_NUMBER.find(said)?.let { match -> return numberOf(match.groupValues[1])?.takeIf { it > 0 && it <= MAX_BARE_MINUTES }?.let { (it * 60).toLong() } }
        return WHOLE_LENGTH.find(said)?.takeIf { PLAIN_UNIT.matches(it.groupValues[3]) }?.let(::seconds)
    }

    /** True when [answer] is a length whose parts do not add up to one: "5 minutes and 10". */
    fun isUnclearLength(answer: String): Boolean = answer.length <= MAX_CHARS &&
        WHOLE_LENGTH.find(words(answer))?.let { PLAIN_UNIT.matches(it.groupValues[3]) && seconds(it) == null } == true

    /** Digits with their own units: the patterns read those, except "1h30m". */
    private fun isRead(match: MatchResult, mayHaveTwo: Boolean): Boolean {
        val (count, half, unit, halfAfter, _, rest, restUnit) = match.destructured
        return count.toIntOrNull() != null && half.isEmpty() && halfAfter.isEmpty() && PLAIN_UNIT.matches(unit) && !JOINED_LENGTH.containsMatchIn(match.value) &&
            (rest.isEmpty() || (mayHaveTwo && rest.toIntOrNull() != null && restUnit.isNotEmpty()))
    }

    /** Null when the parts do not add up to one length: "an hour 75", "ten minutes two hours". */
    private fun seconds(match: MatchResult): Long? = seconds(match.groupValues.subList(1, 1 + LENGTH_GROUPS))

    private fun seconds(groups: List<String>): Long? {
        val (count, half, unit, halfAfter, and) = groups
        val (rest, restUnit) = groups.drop(5)
        if (count.isEmpty()) return HALF_HOUR
        val size = sizeOf(unit)
        var total = (numberOf(count) ?: return null) * size
        if (half.isNotEmpty() || halfAfter.isNotEmpty()) total += size / 2
        if (rest.isNotEmpty()) {
            val number = numberOf(rest) ?: return null
            val restSize = if (restUnit.isEmpty()) size / 60 else sizeOf(restUnit)
            // "An hour thirty" and "a minute thirty". "5 minutes and 10" can be two timers, and "an hour 2" is no time.
            val isClear = restUnit.isNotEmpty() || (number in 5.0..59.0 && (size == HOUR || and.isEmpty()))
            if (!isClear || restSize == 0L || restSize >= size || halfAfter.isNotEmpty()) return null
            total += number * restSize
        }
        return total.toLong().takeIf { it > 0 }
    }

    private const val HOUR = 3600L
    private const val HALF_HOUR = 1800L

    private fun sizeOf(unit: String): Long = when (unit.first().lowercaseChar()) { 'h' -> HOUR; 's' -> 1L; else -> 60L }

    private fun numberOf(words: String): Double? = words.toDoubleOrNull() ?: writtenQuantity(words.lowercase())?.toDouble()
}
