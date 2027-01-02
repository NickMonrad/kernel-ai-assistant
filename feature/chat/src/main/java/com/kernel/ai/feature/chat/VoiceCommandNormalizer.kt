package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.QuickIntentRouter

/**
 * Voice-transcript normalisation shared by Quick Actions and Chat (#2762).
 *
 * Pure Kotlin, no Android types: [normalize] turns spoken number words, spoken times and known mishears into the
 * digits and phrases the deterministic routes expect. Both screens route voice input through it, so "what is the
 * square root of twenty one" runs the same route on either screen. Chat keeps the user's own words for everything
 * except routing; see [routeVoiceTranscript].
 */
internal object VoiceCommandNormalizer {
    internal fun normalize(text: String, log: (String) -> Unit = {}): String {
        val original = text.trim()
        val normalized = normalizeAlarmTimeFragments(
            normalizeCommonVoiceMishears(
                normalizeSpokenNumbers(normalizeSpokenTimes(normalizeSpoken24HourTimes(original)))
            )
        )
        if (normalized != original) {
            log("normalized voice command (len=${original.length}) -> len=${normalized.length}")
        }
        val normalizedListCommand = normalizeListVoiceMishears(normalized)
        if (normalizedListCommand != normalized) {
            log("normalized list voice command (len=${normalized.length}) -> len=${normalizedListCommand.length}")
        }
        val listEllipsisMatch = VOICE_ADD_TO_LIST_WITHOUT_VERB.matchEntire(normalizedListCommand)
        if (listEllipsisMatch != null) {
            val item = listEllipsisMatch.groupValues[1].trim()
            val listName = listEllipsisMatch.groupValues[2].trim()
            val firstWord = item.substringBefore(' ').lowercase()
            if (item.isNotBlank() && listName.isNotBlank() && firstWord !in NON_LIST_ITEM_LEAD_WORDS) {
                return "add $item to $listName list"
            }
        }
        return normalizedListCommand
    }

    private fun normalizeAlarmTimeFragments(text: String): String {
        if (!ALARM_TIME_CONTEXT.containsMatchIn(text)) return text
        var normalized = text
        normalized = SPACED_DIGIT_TIME.replace(normalized) { match ->
            val hour = match.groupValues[1].toIntOrNull() ?: return@replace match.value
            val minute = match.groupValues[2].toIntOrNull() ?: return@replace match.value
            val meridiem = match.groupValues[3].lowercase()
            if (hour !in 1..12 || minute !in 0..59) return@replace match.value
            "$hour:${minute.toString().padStart(2, '0')} $meridiem"
        }
        normalized = COMPACT_DIGIT_TIME.replace(normalized) { match ->
            val digits = match.groupValues[1]
            val meridiem = match.groupValues[2].lowercase()
            val (hour, minute) = when (digits.length) {
                3 -> digits.take(1).toInt() to digits.drop(1).toInt()
                4 -> digits.take(2).toInt() to digits.drop(2).toInt()
                else -> return@replace match.value
            }
            if (hour !in 1..12 || minute !in 0..59) return@replace match.value
            "$hour:${minute.toString().padStart(2, '0')} $meridiem"
        }
        normalized = FLATTENED_THIRTY_TIME.replace(normalized) { match ->
            val flattened = match.groupValues[1].toIntOrNull() ?: return@replace match.value
            val hour = flattened - 30
            val meridiem = match.groupValues[2].lowercase()
            if (hour !in 1..12) return@replace match.value
            "$hour:30 $meridiem"
        }
        normalized = SPACED_THIRTY_WORD_TIME.replace(normalized) { match ->
            val hour = match.groupValues[1].toIntOrNull() ?: return@replace match.value
            val meridiem = match.groupValues[2].trim().lowercase()
            if (hour !in 0..23) return@replace match.value
            buildString {
                append(hour)
                append(":30")
                if (meridiem.isNotBlank()) {
                    append(' ')
                    append(meridiem)
                }
            }
        }
        normalized = TO_THIRTY_TIME.replace(normalized, "2:30")
        normalized = FLATTENED_BARE_THIRTY_TIME.replace(normalized) { match ->
            val flattened = match.groupValues[1].toIntOrNull() ?: return@replace match.value
            val hour = flattened - 30
            if (hour !in 1..23) return@replace match.value
            "$hour:30"
        }
        return normalized
    }

    private fun normalizeSpokenTimes(text: String): String {
        return SPOKEN_TIME_PHRASE.replace(text) { match ->
            val hourWord = match.groupValues[1].lowercase()
            val minutePhrase = match.groupValues[2].trim()
            val meridiem = match.groupValues[4].trim()
            // #2770: keep the whitespace that followed the spoken time so "seven thirty called"
            // does not collapse into "7:30called".
            val spacing = match.groupValues[3]
            val hour = parseSpokenHour(hourWord) ?: return@replace match.value
            val minute = parseSpokenMinutePhrase(minutePhrase) ?: return@replace match.value
            buildString {
                append(hour)
                append(':')
                append(minute.toString().padStart(2, '0'))
                if (meridiem.isNotBlank()) {
                    append(if (spacing.isEmpty()) " " else spacing)
                    append(meridiem.lowercase())
                } else {
                    append(spacing)
                }
            }
        }
    }

    /**
     * #2770 review: 24-hour spoken times ("sixteen forty five" -> 16:45, "twenty fifteen" -> 20:15).
     * #2795: only when a time cue sits right before the number ("alarm ... for", "at", "time is"),
     * never because a context word appears anywhere in the sentence: "what time did the war end in
     * nineteen forty five" is a year, not 19:45. A 24-hour time never carries am/pm, so a conflicting
     * meridiem is dropped ("sixteen forty five pm" -> 16:45) and the alarm router never sees an
     * empty time.
     */
    private fun normalizeSpoken24HourTimes(text: String): String {
        val cued = SPOKEN_24H_TIME.replace(text) { match ->
            val cueBefore = TIME_CUE_BEFORE_NUMBER.containsMatchIn(text.substring(0, match.range.first))
            if (!cueBefore) return@replace match.value
            val hour = spokenHour24(match.groupValues[1]) ?: return@replace match.value
            val minute = spokenMinute(match.groupValues[2], match.groupValues[3]) ?: return@replace match.value
            if (hour !in 13..23 || minute !in 0..59) return@replace match.value
            // #2795 review: a 13-23 hour with "am" conflicts (am is 00:00-12:59), so it must not
            // produce a time; leave the words so the router asks. "pm" is dropped below instead.
            val after = text.substring(match.range.last + 1)
            if (AM_AFTER_24H_TIME.containsMatchIn(after)) return@replace match.value
            "$hour:${minute.toString().padStart(2, '0')}"
        }
        return SPOKEN_24H_WITH_MERIDIEM.replace(cued) { match ->
            "${match.groupValues[1]}:${match.groupValues[2]}"
        }
    }

    /** #2770 review: true when the transcript is talking about a clock time, not a year or a count. */
    private fun isTimeContext(text: String): Boolean =
        ALARM_TIME_CONTEXT.containsMatchIn(text) || TIME_CONTEXT_WORD.containsMatchIn(text)

    /** #2770 review: the hour of a 24-hour spoken time: "thirteen" -> 13, "twenty-three" -> 23. */
    private fun spokenHour24(word: String): Int? {
        val normalized = word.lowercase()
        BASIC_SPOKEN_NUMBERS[normalized]?.takeIf { it in 13..19 }?.let { return it }
        if (normalized == "twenty") return 20
        val parts = normalized.split(' ', '-')
        if (parts.size == 2 && parts[0] == "twenty") {
            return when (parts[1]) {
                "one" -> 21
                "two" -> 22
                "three" -> 23
                else -> null
            }
        }
        return null
    }

    /** #2770 review: the minutes of a 24-hour spoken time: "forty" + "five" -> 45, "thirty" -> 30. */
    private fun spokenMinute(tensWord: String, singleWord: String): Int? {
        val tens = tensWord.lowercase()
        val base = BASIC_SPOKEN_NUMBERS[tens]?.takeIf { it in 10..19 }
            ?: TENS_SPOKEN_NUMBERS[tens]?.takeIf { it in 20..50 }
            ?: return null
        if (singleWord.isBlank()) return base
        val single = BASIC_SPOKEN_NUMBERS[singleWord.lowercase()]?.takeIf { it in 1..9 } ?: return null
        return base + single
    }

    private fun parseSpokenMinutePhrase(phrase: String): Int? {
        val normalized = phrase.trim().lowercase()
        if (normalized.isBlank()) return null
        val minute = parseSpokenNumberPhrase(normalized)?.toIntOrNull() ?: return null
        return minute.takeIf { it in 0..59 }
    }

    private fun parseSpokenHour(raw: String): Int? {
        val normalized = raw.trim().lowercase()
        return normalized.toIntOrNull()
            ?.takeIf { it in 1..12 }
            ?: BASIC_SPOKEN_NUMBERS[normalized]?.takeIf { it in 1..12 }
    }

    private fun normalizeCommonVoiceMishears(text: String): String {
        var normalized = text
        COMMON_VOICE_PHRASE_REPLACEMENTS.forEach { (regex, replacement) ->
            normalized = regex.replace(normalized, replacement)
        }
        return normalized
    }

    private fun normalizeListVoiceMishears(text: String): String {
        VOICE_ADD_BRIDGE_ITEM_TO_LIST.matchEntire(text)?.let { match ->
            return "add bread to ${match.groupValues[1]}list"
        }
        VOICE_ADD_BRED_TO_LIST_MISHEAR.matchEntire(text)?.let { match ->
            return "add bread to ${match.groupValues[1]}list"
        }
        VOICE_ADD_BREAD_TO_LIST_MISHEAR.matchEntire(text)?.let { match ->
            return "add bread to ${match.groupValues[1]}list"
        }
        VOICE_ADD_TO_LIST_LEADING_AT.matchEntire(text)?.let { match ->
            return "add ${match.groupValues[1].trim()} to ${match.groupValues[2]}list"
        }
        val addToListLastMatch = VOICE_ADD_TO_LIST_ENDING_LAST.matchEntire(text) ?: return text
        return addToListLastMatch.groupValues[1] + "list"
    }

    /**
     * #2772: a voice list add to a shopping or grocery list gets the grocery homophone fix. Applied where the list item
     * is resolved, from [executeIntent] (Quick Actions) and the Chat matched-intent path, so both screens share it. Typed
     * input ([voice] false) and other lists are returned unchanged. The item text and any `items` JSON or CSV are
     * rewritten; the whole-word table never touches "flowers" or a longer word.
     */
    internal fun groceryListParams(intentName: String, params: Map<String, String>, voice: Boolean): Map<String, String> {
        if (!voice || intentName !in GROCERY_ADD_INTENTS) return params
        val listName = (params["list_name"] ?: params["list_name_for_creation"]).orEmpty().trim().lowercase()
        val isGroceryList = listName in GROCERY_LIST_NAMES || (listName.isEmpty() && intentName == "bulk_add_to_list")
        if (!isGroceryList) return params
        return params.mapValues { (key, value) ->
            if (key == "item" || key == "items") fixGroceryHomophones(value) else value
        }
    }

    private fun fixGroceryHomophones(text: String): String {
        var fixed = text
        GROCERY_HOMOPHONE_PATTERNS.forEach { (pattern, meant) ->
            fixed = pattern.replace(fixed) { match ->
                if (match.value.first().isUpperCase()) meant.replaceFirstChar { it.uppercaseChar() } else meant
            }
        }
        return fixed
    }

    internal fun looksLikeStandaloneNumberPhrase(text: String): Boolean {
        val words = text.lowercase()
            .replace(Regex("[^a-z\\s-]"), " ")
            .trim()
            .split(Regex("\\s+"))
            .filter(String::isNotBlank)
        return words.isNotEmpty() && words.all { SPOKEN_NUMBER_WORDS.contains(it) }
    }

    internal fun normalizeSpokenNumbers(text: String): String {
        // #2770: the lookahead after the first word leaves ordinals alone ("twenty first" stays words),
        // and "and" only joins a phrase after "hundred" or "thousand" ("a hundred and twenty" -> 120),
        // so "twenty five and fifteen" is never summed into 40. "second" is not blocked: a number
        // followed by "second" is a duration ("wait one second"), not an ordinal.
        val pattern = Regex(
            "\\b(?:zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|thousand|oh(?!'?clock)|o(?!'?clock))(?![ -]*(?:first|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|eleventh|twelfth|twentieth|thirtieth|fortieth|fiftieth|sixtieth|seventieth|eightieth|ninetieth|hundredth|thousandth)\\b)(?:(?:[ -]+|(?<=hundred)\\s+and\\s+|(?<=thousand)\\s+and\\s+)(?:zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|thousand|oh(?!'?clock)|o(?!'?clock)))*\\b",
            RegexOption.IGNORE_CASE,
        )
        // #2770 review: a year is never read in a time context (alarm, wake me, remind me, "time",
        // "o'clock", or "at" right before the number: "meeting at twenty thirty" is 20:30), and a
        // phrase right before a duration unit is never a year ("timer for twenty twenty seconds"
        // is 40 seconds, not 2020 seconds).
        val allowYear = !isTimeContext(text)
        return pattern.replace(text) { match ->
            val beforeDuration = DURATION_UNIT_AFTER_NUMBER.containsMatchIn(text.substring(match.range.last + 1))
            // #2795: a phrase shaped like a spoken 24-hour time is a time or a year, never a sum.
            // After a time cue its minutes were already invalid (valid ones became HH:MM above), so
            // it stays words and the router asks. Without a cue it is a year only when unambiguous.
            if (!beforeDuration && SPOKEN_TIME_SHAPE.matches(match.value)) {
                val cueBefore = TIME_CUE_BEFORE_NUMBER.containsMatchIn(text.substring(0, match.range.first))
                if (cueBefore) return@replace match.value
                uncuedTimeShape(match.value)?.let { return@replace it }
                if (isAmbiguousTwentyThirty(match.value)) return@replace match.value
            }
            val atBeforeNumber = AT_BEFORE_NUMBER.containsMatchIn(text.substring(0, match.range.first))
            parseSpokenNumberPhrase(match.value, allowYear && !atBeforeNumber && !beforeDuration) ?: match.value
        }
    }

    /**
     * #2795: the year reading of a time-shaped phrase outside a time cue, or null when it is not a
     * year. "nineteen NN" is a year ("nineteen ninety" -> 1990, "nineteen forty five" -> 1945).
     * "twenty NN" is a year when NN is two words ("twenty twenty seven" -> 2027) or a single tens
     * word other than "thirty" ("twenty ten" -> 2010, "twenty twenty" -> 2020). "twenty thirty" is
     * left to [isAmbiguousTwentyThirty], because 20:30 is a far more common spoken time than 2030.
     */
    private fun uncuedTimeShape(phrase: String): String? {
        val tokens = phrase.lowercase().split(Regex("[ -]+")).filter(String::isNotBlank)
        val hourWords = if (tokens[0] == "twenty" && tokens.size >= 2 && tokens[1] in setOf("one", "two", "three")) 2 else 1
        val suffix = tokens.drop(hourWords)
        if (suffix.isEmpty()) return null
        val yearStart = when (tokens[0]) {
            "nineteen" -> 1900
            "twenty" -> when {
                suffix.size >= 2 -> 2000
                suffix[0] == "thirty" -> null
                else -> 2000
            }
            else -> null
        } ?: return null
        val suffixValue = parseSpokenNumberPhrase(suffix.joinToString(" "), allowYear = false)?.toIntOrNull() ?: return null
        return if (suffixValue in 0..99) "${yearStart + suffixValue}" else null
    }

    /** #2795 review: "twenty thirty" is the spoken time 20:30 far more often than the year 2030, so outside a time cue it stays words. */
    private fun isAmbiguousTwentyThirty(phrase: String): Boolean {
        val tokens = phrase.lowercase().split(Regex("[ -]+")).filter(String::isNotBlank)
        return tokens.size == 2 && tokens[0] == "twenty" && tokens[1] == "thirty"
    }

    private fun parseSpokenNumberPhrase(phrase: String, allowYear: Boolean = true): String? {
        val tokens = phrase.lowercase()
            .split(Regex("[ -]+"))
            .filter(String::isNotBlank)
            .filter { it != "and" }
        if (tokens.isEmpty()) return null

        if (tokens.size >= 2 && tokens.all { SINGLE_DIGIT_SPOKEN_NUMBERS.containsKey(it) }) {
            return tokens.joinToString(separator = "") { SINGLE_DIGIT_SPOKEN_NUMBERS.getValue(it).toString() }
        }

        // #2770: only real year prefixes form a year: "nineteen"/"twenty" followed by a tens word
        // (1900s, 2020-2099) or "two thousand (and) NN". Other teen or tens words are alarm times
        // or durations ("thirteen thirty" -> 13:30 via the sum, "ninety ninety" -> 180), never years.
        if (allowYear) {
            val yearStart = when {
                tokens.size >= 2 && (tokens[0] == "nineteen" || tokens[0] == "twenty") &&
                    TENS_SPOKEN_NUMBERS.containsKey(tokens[1]) -> if (tokens[0] == "nineteen") 1900 else 2000
                tokens.size >= 3 && tokens[0] == "two" && tokens[1] == "thousand" -> 2000
                else -> null
            }
            if (yearStart != null) {
                // The last two digits are spoken as one number from 00 to 99: "eighty four" -> 84,
                // "ninety" -> 90, "twenty seven" -> 27.
                val suffix = parseSpokenNumberPhrase(
                    tokens.drop(if (yearStart == 2000 && tokens[1] == "thousand") 2 else 1).joinToString(" "),
                    allowYear,
                )?.toIntOrNull()
                if (suffix != null && suffix in 0..99) return "${yearStart + suffix}"
            }
        }

        var total = 0
        var current = 0
        var sawValue = false
        for (token in tokens) {
            when {
                BASIC_SPOKEN_NUMBERS.containsKey(token) -> {
                    current += BASIC_SPOKEN_NUMBERS.getValue(token)
                    sawValue = true
                }
                TENS_SPOKEN_NUMBERS.containsKey(token) -> {
                    current += TENS_SPOKEN_NUMBERS.getValue(token)
                    sawValue = true
                }
                token == "hundred" -> {
                    current = if (current == 0) 100 else current * 100
                    sawValue = true
                }
                token == "thousand" -> {
                    val group = if (current == 0) 1 else current
                    total += group * 1000
                    current = 0
                    sawValue = true
                }
                else -> return null
            }
        }
        return if (sawValue) (total + current).toString() else null
    }


    private val VOICE_ADD_TO_LIST_WITHOUT_VERB = Regex(
        """^(.+?)\s+to\s+(?:(?:my|the)\s+)?(.+?)\s+list$""",
        RegexOption.IGNORE_CASE,
    )
    private val VOICE_ADD_BRIDGE_ITEM_TO_LIST = Regex(
        """^add\s+a\s+bridge\s+to\s+((?:(?:my|the)\s+)?)list$""",
        RegexOption.IGNORE_CASE,
    )
    private val VOICE_ADD_BRED_TO_LIST_MISHEAR = Regex(
        """^(?:and|add)\s+bred\s+to\s+((?:(?:my|the)\s+)?)last$""",
        RegexOption.IGNORE_CASE,
    )
    private val VOICE_ADD_BREAD_TO_LIST_MISHEAR = Regex(
        """^at\s+bridge\s+to\s+((?:(?:my|the)\s+)?)last$""",
        RegexOption.IGNORE_CASE,
    )
    private val VOICE_ADD_TO_LIST_LEADING_AT = Regex(
        """^(?:at|and)\s+(.+?)\s+to\s+((?:(?:my|the)\s+)?)last$""",
        RegexOption.IGNORE_CASE,
    )
    private val VOICE_ADD_TO_LIST_ENDING_LAST = Regex(
        """^((?:add\s+.+?\s+to|put\s+.+?\s+on|(?:chuck|stick|bung|pop|toss)\s+.+?\s+on)\s+(?:(?:my|the)\s+)?)last$""",
        RegexOption.IGNORE_CASE,
    )
    private val SPOKEN_TIME_PHRASE = Regex(
        """\b(\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\s+((?:oh|o|zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty)(?:[ -]+(?:one|two|three|four|five|six|seven|eight|nine))?)(\s*)(am|pm|a\.m\.|p\.m\.)?\b""",
        RegexOption.IGNORE_CASE,
    )
    private val ALARM_TIME_CONTEXT = Regex(
        """\b(?:alarm|wake\s+me|remind\s+me)\b""",
        RegexOption.IGNORE_CASE,
    )
    /** #2770 review: words that mark a clock-time context: "time", "o'clock". */
    private val TIME_CONTEXT_WORD = Regex("""\b(?:time|o'clock|oclock)\b""", RegexOption.IGNORE_CASE)
    /** #2770 review: "at" right before a number phrase. */
    private val AT_BEFORE_NUMBER = Regex("""\bat\s+$""", RegexOption.IGNORE_CASE)
    /**
     * #2795: a time cue right before a number phrase: "at" ("remind me at", "meeting at"),
     * "alarm" followed only by allowlisted words ("set an alarm for tomorrow"), or "time is"
     * ("what time is twenty thirty"). The words between "alarm" and the time are restricted to a
     * small allowlist (at most 3) so quantities and years after "alarm" ("the alarm rang twenty
     * fifteen times") are not read as clock times. A cue anywhere else does not make a number a time.
     */
    private val TIME_CUE_BEFORE_NUMBER = Regex(
        """\bat\s+$|\balarm\b(?:\s+(?:for|at|tomorrow|today|tonight|this|morning|evening|on|monday|tuesday|wednesday|thursday|friday|saturday|sunday)){0,3}\s+$|\btime\s+is\s+$""",
        RegexOption.IGNORE_CASE,
    )
    /** #2795 review: "am"/"a.m." right after a spoken 24-hour time; a 13-23 hour never carries am. */
    private val AM_AFTER_24H_TIME = Regex("""^\s*(?:am|a\.m\.)(?![a-zA-Z])""", RegexOption.IGNORE_CASE)
    /** #2795: a spoken 24-hour time shape: hour thirteen..twenty-three, minutes ten..ninety. */
    private val SPOKEN_TIME_SHAPE = Regex(
        """\b(?:thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty(?:[ -](?:one|two|three))?)\s+(?:ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)(?:[ -]+(?:one|two|three|four|five|six|seven|eight|nine))?\b""",
        RegexOption.IGNORE_CASE,
    )
    /** #2795: a 24-hour digit time carrying am/pm; the meridiem is dropped. */
    private val SPOKEN_24H_WITH_MERIDIEM = Regex(
        """\b(1[3-9]|2[0-3]):([0-5]\d)\s*(?:am|pm|a\.m\.|p\.m\.)(?![a-zA-Z])""",
        RegexOption.IGNORE_CASE,
    )
    /** #2770 review: a 24-hour spoken time: hour thirteen..twenty-three, minutes ten..fifty-nine. */
    private val SPOKEN_24H_TIME = Regex(
        """\b(thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty(?:[ -](?:one|two|three))?)\s+(ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty)(?:[ -]+(one|two|three|four|five|six|seven|eight|nine))?\b""",
        RegexOption.IGNORE_CASE,
    )
    private val SPACED_DIGIT_TIME = Regex(
        """\b(\d{1,2})\s+(\d{2})\s*(am|pm|a\.m\.|p\.m\.)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val COMPACT_DIGIT_TIME = Regex(
        """\b(\d{3,4})\s*(am|pm|a\.m\.|p\.m\.)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val FLATTENED_THIRTY_TIME = Regex(
        """\b(3[1-9]|4[0-2])\s*(am|pm|a\.m\.|p\.m\.)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val SPACED_THIRTY_WORD_TIME = Regex(
        """\b(\d{1,2})\s+(?:thirty|dirty)\s*(am|pm|a\.m\.|p\.m\.)?\b""",
        RegexOption.IGNORE_CASE,
    )
    /** #2770: a bare flattened time is never a duration, so "forty five minutes" stays "45 minutes". */
    private val FLATTENED_BARE_THIRTY_TIME = Regex(
        """(?<![:\d])(3[1-9]|4\d|5[0-3])(?![:\d])(?!\s*(?:minute|minutes|min|mins|hour|hours|hr|hrs|second|seconds|sec|secs)\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val TO_THIRTY_TIME = Regex(
        """\b(?:to|too)\s+30\b""",
        RegexOption.IGNORE_CASE,
    )
    private val COMMON_VOICE_PHRASE_REPLACEMENTS = listOf(
        Regex("""^add\s+and\s+""", RegexOption.IGNORE_CASE) to "add ",
        Regex("""^cole\s+""", RegexOption.IGNORE_CASE) to "call ",
        Regex("""^cold\s+""", RegexOption.IGNORE_CASE) to "call ",
        Regex("""\bsure\s+i\s+mean\b""", RegexOption.IGNORE_CASE) to "show me",
        Regex("""\bsure\s+me\b""", RegexOption.IGNORE_CASE) to "show me",
        Regex("""\bsarah\s+a\b""", RegexOption.IGNORE_CASE) to "set a",
        Regex("""\bsit\s+a\b""", RegexOption.IGNORE_CASE) to "set a",
        Regex("""\bsit\s+on\s+the\s+lam\b""", RegexOption.IGNORE_CASE) to "set an alarm",
        Regex("""\bcancel\s+the\s+time\s+of\b""", RegexOption.IGNORE_CASE) to "cancel the timer",
        Regex("""\bminute\s+time\b""", RegexOption.IGNORE_CASE) to "minute timer",
        Regex("""\bstart\s+time\s+for\b""", RegexOption.IGNORE_CASE) to "start timer for",
        // #3346: voice STT sometimes drops the final "r" of "timer" ("time"/"tim"). Only match whole-utterance
        // commands (with optional leading "please"/"can you"), and require a duration after "for".
        Regex(
            """^((?:(?:please|can\s+you)[,\s]+)?(?:start|set)\s+a)\s+time?\s+(for\s+(?:(?:\d+(?:\.\d+)?\s*[hms]|(?:half\s+an?|quarter\s+of\s+an?|an?|\d+(?:\.\d+)?|(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty)(?:[\s-](?:one|two|three|four|five|six|seven|eight|nine))?)(?:\s+and\s+a\s+half)?\s+(?:seconds?|secs?|minutes?|mins?|hours?|hrs?))(?:\s+(?:and\s+)?\d+\s+(?:seconds?|secs?|minutes?|mins?))?)(?:\s*,?\s*(?:please|now))?\s*[.,!?]?)$""",
            RegexOption.IGNORE_CASE,
        ) to "$1 timer $2",
        Regex(
            """^((?:(?:please|can\s+you)[,\s]+)?(?:cancel|stop|pause|resume)\s+(?:the|my|this|that))\s+time?(?=(?:\s*,?\s*(?:please|now))?\s*[.,!?]?$)""",
            RegexOption.IGNORE_CASE,
        ) to "$1 timer",
        Regex("""\bwhy\s+fine\b""", RegexOption.IGNORE_CASE) to "wifi",
        Regex("""\bwhy\s+fi\b""", RegexOption.IGNORE_CASE) to "wifi",
        Regex("""\bday\s+in\s+day\b""", RegexOption.IGNORE_CASE) to "dnd",
        Regex("""\bnext\s+drink\b""", RegexOption.IGNORE_CASE) to "next track",
        Regex("""\bget\s+system\s+far\b""", RegexOption.IGNORE_CASE) to "get system info",
        Regex(
            """\b((?:create|make|start|new)(?:\s+(?:a|an))?(?:\s+new)?)\s+lust\b""",
            RegexOption.IGNORE_CASE,
        ) to "$1 list",
        Regex("""\bhuge\s+your\s+music\b""", RegexOption.IGNORE_CASE) to "youtube music",
        Regex("""\byou\s+tube\s+music\b""", RegexOption.IGNORE_CASE) to "youtube music",
        Regex("""\bnujood\s+music\b""", RegexOption.IGNORE_CASE) to "youtube music",
        Regex("""\bnew\s+job\s+music\b""", RegexOption.IGNORE_CASE) to "youtube music",
        Regex("""\bplay\s+exam\b""", RegexOption.IGNORE_CASE) to "plexamp",
        Regex("""\bplex\s+amp\b""", RegexOption.IGNORE_CASE) to "plexamp",
        Regex("""\bcomplex\s+amp\b""", RegexOption.IGNORE_CASE) to "plexamp",
        Regex("""\bplagues\s+amp\b""", RegexOption.IGNORE_CASE) to "plexamp",
        Regex("""\bpen\s+adult\b""", RegexOption.IGNORE_CASE) to "panadol",
        Regex("""\bspaghetti\s+pastor\b""", RegexOption.IGNORE_CASE) to "spaghetti pasta",
        Regex("""\bpowerpoint\s+dick\b""", RegexOption.IGNORE_CASE) to "powerpoint deck",
        Regex("""\bwhat(?:'s| is)\s+the\s+day\s+today\b""", RegexOption.IGNORE_CASE) to "what's the date today",
    )
    private val NON_LIST_ITEM_LEAD_WORDS = setOf(
        "add", "put", "show", "open", "go", "take", "remove", "delete", "clear",
        "display", "read", "create", "make", "start", "what", "what's", "whats",
    )
    /** #2772: intents whose item text is a list item, and so may take the grocery homophone fix. */
    private val GROCERY_ADD_INTENTS = setOf("add_to_list", "bulk_add_to_list")

    /** #2772: list names that count as a shopping or grocery list. Other lists are never changed. */
    private val GROCERY_LIST_NAMES = setOf("shopping list", "shopping", "grocery list", "grocery", "groceries", "groceries list")

    /**
     * #2772: heard word to the word a shopper meant, one pair per line. Add only pairs the owner has reported. Whole words
     * only, so "flowers" stays "flowers".
     */
    private val GROCERY_HOMOPHONES = listOf(
        "flower" to "flour",
        "salary" to "celery",
        "salaryy" to "celery",
    )
    private val GROCERY_HOMOPHONE_PATTERNS = GROCERY_HOMOPHONES.map { (heard, meant) ->
        Regex("""\b$heard\b""", RegexOption.IGNORE_CASE) to meant
    }

    /** #2770 review: a duration unit right after a number phrase, so the phrase is never a year. */
    private val DURATION_UNIT_AFTER_NUMBER = Regex(
        """^\s*(?:seconds?|minutes?|hours?|mins?|secs?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val BASIC_SPOKEN_NUMBERS = mapOf(
        "zero" to 0,
        "one" to 1,
        "two" to 2,
        "three" to 3,
        "four" to 4,
        "five" to 5,
        "six" to 6,
        "seven" to 7,
        "eight" to 8,
        "nine" to 9,
        "ten" to 10,
        "eleven" to 11,
        "twelve" to 12,
        "thirteen" to 13,
        "fourteen" to 14,
        "fifteen" to 15,
        "sixteen" to 16,
        "seventeen" to 17,
        "eighteen" to 18,
        "nineteen" to 19,
    )
    private val TENS_SPOKEN_NUMBERS = mapOf(
        "twenty" to 20,
        "thirty" to 30,
        "forty" to 40,
        "fifty" to 50,
        "sixty" to 60,
        "seventy" to 70,
        "eighty" to 80,
        "ninety" to 90,
    )
    private val SINGLE_DIGIT_SPOKEN_NUMBERS = BASIC_SPOKEN_NUMBERS
        .filterValues { it in 0..9 }
        .toMutableMap()
        .apply {
            put("oh", 0)
            put("o", 0)
        }
    private val SPOKEN_NUMBER_WORDS = BASIC_SPOKEN_NUMBERS.keys +
        TENS_SPOKEN_NUMBERS.keys +
        setOf("hundred", "thousand", "oh", "o")

    /**
     * Routing for a Chat voice transcript (#2762). The payload rule (PR #2762 body):
     *
     * - The raw transcript routes first, exactly as typed Chat input does. If it matches anything, that route wins.
     * - Only when the raw transcript falls through to the model (no frame) is the normalised text routed, and the
     *   normalised route is used only if it is one of [PAYLOAD_FREE_VOICE_ROUTE_INTENTS] (a regex or confident classifier
     *   match). Those intents carry numbers, times or places, never dictated words, so normalising them cannot change
     *   a payload.
     * - Every other case returns the raw route. Dictated payloads (SMS and email bodies, notes, memories, list and
     *   reminder items) therefore keep the user's own words.
     *
     * The message bubble, history, model prompt and fall-through text always use the raw transcript; only the routing
     * decision reads this result.
     */
    fun routeVoiceTranscript(router: QuickIntentRouter, transcript: String): QuickIntentRouter.RouteResult {
        val raw = router.route(transcript)
        if (raw !is QuickIntentRouter.RouteResult.FallThrough || raw.frame != null) return raw
        val normalised = normalize(transcript)
        if (normalised == transcript) return raw
        val candidate = router.route(normalised)
        val intent = when (candidate) {
            is QuickIntentRouter.RouteResult.RegexMatch -> candidate.intent
            is QuickIntentRouter.RouteResult.ClassifierMatch ->
                if (candidate.needsConfirmation) return raw else candidate.intent
            else -> return raw
        }
        return if (intent.intentName in PAYLOAD_FREE_VOICE_ROUTE_INTENTS) candidate else raw
    }

    /**
     * Read-only intents whose parameters hold numbers, units, dates or places, never dictated words, and which never
     * change device state. A misheard or question-shaped transcript must not cause an action through the normalised
     * route, so timers, alarms, DND, volume and brightness are not here: they route only from the raw transcript.
     */
    private val PAYLOAD_FREE_VOICE_ROUTE_INTENTS = setOf(
        "calculate_arithmetic", "convert_units", "convert_currency", "get_date_diff", "get_time", "get_weather",
        "get_battery", "get_timer_remaining",
    )
}
