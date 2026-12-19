package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.BARE_SPOKEN_PARAM
import com.kernel.ai.core.skills.BARE_TIME_PARAM
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
import com.kernel.ai.core.skills.DAY_CUE_PARAM
import com.kernel.ai.core.skills.DAY_PART_PARAM
import com.kernel.ai.core.skills.TIME_OF_DAY_SLOT
import com.kernel.ai.core.skills.alarmTimeParams
import com.kernel.ai.core.skills.dayAfterIso
import com.kernel.ai.core.skills.hasEveningCue
import com.kernel.ai.core.skills.normalizeSpokenClock
import com.kernel.ai.core.skills.pendingTimeOfDaySlot
import com.kernel.ai.core.skills.reminderScheduleParams
import com.kernel.ai.core.skills.timeOfDayParams
import java.time.LocalDateTime

/**
 * Describes a required parameter that is missing from a matched intent, together with
 * a template for the clarifying question to ask the user.
 *
 * [promptTemplate] may reference existing params using {key} placeholders:
 *   e.g. "What would you like to say to {contact}?"
 */
data class SlotSpec(
    val name: String,
    val promptTemplate: String,
) {
    fun buildPrompt(existingParams: Map<String, String>): String =
        existingParams.entries.fold(promptTemplate) { acc, (k, v) -> acc.replace("{$k}", v) }
}

/**
 * The joining word for a reminder item (#2810): "to" when the item opens with a verb ("call mum", "buy milk"),
 * "about" otherwise ("dentist", "the bins", "my appointment"). The item text is never rewritten — only the joining
 * word changes. An item that opens with "that" ("that I called the vet") reads "about", since "to that ..." is not
 * natural. Plain string checks only, so it is ICU-safe.
 */
fun reminderItemJoiningWord(item: String): String {
    val firstWord = item.trimStart().split(Regex("\\s+"), limit = 2).firstOrNull().orEmpty().lowercase()
    // An item that opens with the word "that" ("that I called the vet") reads "about", since "to that ..." is not
    // natural. The whole word is matched, so "that" is not confused with a verb that happens to start with it.
    return if (firstWord == "that") "about" else if (firstWord in REMINDER_ITEM_VERBS) "to" else "about"
}

/**
 * The verbs a reminder item may open with that make it a verb phrase, so the question reads "remind you to {item}".
 * Kept to common action verbs; a noun that happens to share a spelling ("order", "book", "ticket") is rare enough
 * that the occasional "to" is acceptable, while a clear noun ("dentist", "bins", "appointment") reads "about".
 */
private val REMINDER_ITEM_VERBS = setOf(
    "call", "text", "email", "take", "buy", "pick", "pay", "book", "check", "ring", "put", "get", "send", "feed",
    "water", "go", "do", "make", "clean", "cancel", "renew", "bring", "wash", "drive", "fill", "return", "drop",
    "grab", "print", "post", "reply", "write", "set", "start", "stop", "turn", "switch", "lock", "unlock", "open",
    "close", "fix", "repair", "change", "update", "confirm", "schedule", "arrange", "plan", "prepare", "pack",
    "load", "empty", "clear", "wipe", "dust", "mop", "sweep", "cook", "bake", "boil", "fry", "heat", "charge",
    "recharge", "download", "upload", "install", "uninstall", "delete", "remove", "add", "save", "back", "backup",
    "sync", "restart", "reboot", "reset", "power", "unplug", "plug", "connect", "disconnect", "pair", "unpair",
    "transfer", "move", "copy", "paste", "cut", "scan", "submit", "apply", "register", "sign", "vote", "donate",
    "volunteer", "attend", "join", "leave", "exit", "enter", "park", "refuel", "fuel", "top", "collect", "fetch",
    "carry", "hold", "keep", "store", "stash", "hide", "find", "search", "look", "watch", "see", "meet", "visit",
    "catch", "chase", "throw", "toss", "hang", "dry", "iron", "fold", "sew", "knit", "paint", "draw", "sketch",
    "build", "assemble", "tidy", "organise", "organize", "sort", "align", "level", "measure", "weigh", "count",
    "calculate", "estimate", "budget", "track", "log", "record", "note", "journal", "diary", "remind", "alert",
    "notify", "warn", "ping", "message", "chat", "dial", "phone", "sms", "fax", "ship", "deliver", "receive",
    "accept", "reject", "decline", "approve", "deny", "reschedule", "postpone", "delay", "advance", "shift",
    "swap", "trade", "exchange", "refund", "reimburse", "compensate", "claim", "insure", "vet", "inspect", "test",
    "try", "attempt", "practice", "train", "rehearse", "ready", "reserve", "walk", "run", "jog", "cycle", "ride",
    "sail", "fly",
)


fun normalizeSlotReply(text: String, slotName: String): String {
    val trimmed = text.trim()
    if (trimmed.isBlank()) return trimmed

    return when (slotName.lowercase()) {
        "contact" -> trimmed.replace(Regex("^(?:to|for)\\s+", RegexOption.IGNORE_CASE), "").trim()
        "date" -> normalizeDateSlotReply(trimmed)
        "time" -> normalizeTimeSlotReply(trimmed)
        "duration_seconds" -> normalizeDurationSlotReply(trimmed)
        "list_name" -> trimmed
        else -> trimmed
    }
}

/** Schedule keys a reminder reply can fill. */
private val REMINDER_SCHEDULE_KEYS = setOf("day", "time", BARE_TIME_PARAM, BARE_SPOKEN_PARAM, DAY_CUE_PARAM, DAY_PART_PARAM)

private val DAY_TOKEN = Regex(
    """\b((?:next\s+)?(?:today|tomorrow|tonight|monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun))\b""",
    RegexOption.IGNORE_CASE,
)

/**
 * A reply that is only "twelve", "midday", "noon" or "midnight", optionally with "at" first, or "12" or "twelve"
 * before "noon" or "midnight" (#2523). Trailing commas and answer fillers ("please", "thanks") are ignored.
 */
private val LONE_NOON_OR_MIDNIGHT =
    Regex("""^(?:at\s+)?(?:(?:twelve|12)\s+)?(twelve|midday|noon|midnight)$""", RegexOption.IGNORE_CASE)

/** Fillers dropped from a lone noon or midnight reply before it is matched. Same words as [ANSWER_FILLERS] in ReminderBareHour. */
private val LONE_REPLY_FILLERS = setOf("please", "pls", "thanks", "thank", "you", "mate")

/** The lone word ("twelve", "midday", "noon" or "midnight") of a noon or midnight reply, or null for any other text. */
internal fun loneNoonOrMidnightWord(text: String): String? {
    val words = text.trim().split(Regex("\\s+"))
        .map { it.trim(',', '.', '!', '?') }
        .filter { it.isNotEmpty() && it.lowercase() !in LONE_REPLY_FILLERS }
    return LONE_NOON_OR_MIDNIGHT.find(words.joinToString(" "))?.groupValues?.get(1)?.lowercase()
}

/**
 * [text] as the clock digits a lone noon or midnight reply means (#2523): "twelve" is "12", so it asks midday or midnight
 * on set_alarm and reads 12:00 on a reminder, as "12" does; "midday" and "noon" are "12 pm"; "midnight" is "12 am".
 * Other text is returned unchanged.
 */
internal fun loneNoonOrMidnightAsDigits(text: String): String = when (loneNoonOrMidnightWord(text)) {
    null -> text
    "twelve" -> "12"
    "midnight" -> "12 am"
    else -> "12 pm"
}

/**
 * Extracts reminder schedule values from one natural-language reply (#2132).
 *
 * A reply can fill both `day` and `time`, e.g. "tomorrow at 5 pm". A bare hour 1 to 11 with no am/pm
 * becomes [BARE_TIME_PARAM] and is asked am/pm. [existingDay] is the day already filled: it applies to
 * the reply's hour, but on its own it is not a schedule answer.
 */
fun parseReminderScheduleReply(
    text: String,
    existingDay: String? = null,
    now: LocalDateTime = LocalDateTime.now(),
    existingDayPart: String? = null,
): Map<String, String> {
    val spoken = normalizeSpokenClock(text.trim()).trimEnd('.', '!', '?')
    if (spoken.isBlank()) return emptyMap()
    val lone = loneNoonOrMidnightWord(spoken)
    val existingDayWord = existingDay?.let(::normalizeReminderDay)
    // Midnight on a day said with "night" is the end of that night, read as "12 at night" as "twelve" is (#2164, #2523).
    val cleaned = if (lone == "midnight" && existingDayWord != null && existingDayWord !in setOf("today", "tonight") &&
        existingDayPart == "night"
    ) {
        "12 at night"
    } else {
        loneNoonOrMidnightAsDigits(spoken)
    }

    val replyDay = DAY_TOKEN.find(cleaned)?.groupValues?.get(1)?.let(::normalizeReminderDay)
    val day = replyDay ?: existingDayWord
    val schedule = reminderScheduleParams(cleaned, day, hasEveningCue(cleaned), now, existingDayPart)
        .filterKeys { it in REMINDER_SCHEDULE_KEYS }
        .let { s ->
            // Midnight on today or tonight is the midnight that ends that day: 00:00 on the day after (#2523).
            if (lone == "midnight" && day in setOf("today", "tonight")) {
                dayAfterIso("today", now)?.let { s + ("day" to it) } ?: s
            } else {
                s
            }
        }
    val hasSchedule = "time" in schedule || BARE_TIME_PARAM in schedule || DAY_PART_PARAM in schedule
    if (replyDay == null && !hasSchedule) return emptyMap()
    return schedule
}

/**
 * A reply to a reminder slot question, split into the text for the slot being asked and the
 * schedule values the same reply carries.
 *
 * [value] is null when the reply is only schedule words, so the asked slot has nothing to take.
 */
data class ReminderSlotReply(
    val value: String?,
    val schedule: Map<String, String>,
    /** The am/pm question got a reply that is not an answer: ask it again, store nothing. */
    val unanswered: Boolean = false,
)

private val REMINDER_SCHEDULE_SLOTS = setOf("day", "time")

private val REMINDER_DAY_PHRASE = "(?:today|tomorrow|tonight|(?:next\\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))"

/** A day part said after the day: "tomorrow evening at 7". */
private val REMINDER_DAY_PART = "(?:morning|afternoon|evening|night)"

// Times need am/pm or a colon, or the "N to H" form, so a bare number inside an item ("call 3 people") is never a time.
// The dot after "a.m" / "p.m" is optional: replies lose their final dot when trailing punctuation is trimmed.
private val REMINDER_TIME_PHRASE =
    "(?:\\d{1,2}(?::\\d{2})?\\s*(?:am|pm|a\\.m\\.?|p\\.m\\.?)|\\d{1,2}:\\d{2}|(?:quarter|\\d{1,2})\\s+to\\s+\\d{1,2}(?:\\s*(?:am|pm|a\\.m\\.?|p\\.m\\.?))?)"

/** The hour of a bare-hour phrase: "7", "6:30", "10 to 8" (ten to eight) or "quarter to 1". */
private val REMINDER_HOUR = "(?:quarter\\s+to\\s+\\d{1,2}|\\d{1,2}(?::\\d{2})?(?:\\s+to\\s+\\d{1,2})?)"

/** A whole schedule phrase: "tomorrow", "on friday at 9am", "at 5 pm", "by 5pm on monday". */
private val REMINDER_SCHEDULE_PHRASE = Regex(
    "^(?:(?:on\\s+)?$REMINDER_DAY_PHRASE(?:\\s+$REMINDER_DAY_PART)?(?:\\s+(?:at|by)\\s+$REMINDER_TIME_PHRASE)?" +
        "|(?:at|by)\\s+$REMINDER_TIME_PHRASE(?:\\s+(?:on\\s+)?$REMINDER_DAY_PHRASE)?)$",
    RegexOption.IGNORE_CASE,
)

/**
 * A bare hour with a day or "this evening": "tomorrow at 6", "on monday at 3", "at 7 tomorrow",
 * "this evening at 7". The hour has no am/pm, so it is a day plus a bare hour, and the am/pm question follows.
 */
private val REMINDER_BARE_HOUR_PHRASE = Regex(
        "^(?:(?:at|by)\\s+$REMINDER_HOUR\\s+(?:on\\s+)?$REMINDER_DAY_PHRASE" +
        "|(?:(?:on\\s+)?$REMINDER_DAY_PHRASE(?:\\s+$REMINDER_DAY_PART)?|this\\s+evening)\\s+(?:at|by)\\s+$REMINDER_HOUR)$",
    RegexOption.IGNORE_CASE,
)

private fun isReminderSchedulePhrase(phrase: String): Boolean =
    REMINDER_SCHEDULE_PHRASE.matches(phrase) || REMINDER_BARE_HOUR_PHRASE.matches(phrase)

/** A preposition left at the end of an item once its day words moved to the schedule: "book a table for friday". */
private val TRAILING_PREPOSITION = Regex("""\s+(?:for|on|at|by)$""", RegexOption.IGNORE_CASE)

private fun parseReminderPhraseSchedule(
    text: String,
    existingDay: String?,
    now: LocalDateTime,
    existingDayPart: String? = null,
): Map<String, String> =
    parseReminderScheduleReply(text.trim().trimEnd('.', '!', '?'), existingDay, now, existingDayPart)

/**
 * Splits a reply to a reminder slot question.
 *
 * For `day` and `time` the reply is the schedule itself, so [ReminderSlotReply.value] is null
 * whenever the reply carries schedule values. For the am/pm question ([TIME_OF_DAY_SLOT]) the reply is
 * morning or evening (yes or no when the hour was given with "tonight"). For any other missing slot (the
 * item) the reply is the item, unless it ends in a separate schedule phrase: "put the bins out at 5 pm"
 * gives item "put the bins out" and time 17:00, while "call 3 people" and "put on sun cream" stay whole.
 * "ring mum tomorrow at 6" gives item "ring mum" and day tomorrow; the bare hour is then asked am/pm.
 * A reply that is only a schedule phrase gives a null value.
 */
fun parseReminderSlotReply(
    text: String,
    missingSlot: String,
    existingParams: Map<String, String> = emptyMap(),
    now: LocalDateTime = LocalDateTime.now(),
): ReminderSlotReply {
    val trimmed = text.trim()
    val existingDay = existingParams["day"]
    if (missingSlot == TIME_OF_DAY_SLOT) {
        val schedule = timeOfDayParams(
            existingParams[BARE_TIME_PARAM],
            existingDay,
            trimmed,
            now,
            existingParams[DAY_PART_PARAM],
            existingParams[BARE_SPOKEN_PARAM],
        ) ?: return ReminderSlotReply(value = null, schedule = emptyMap(), unanswered = true)
        return ReminderSlotReply(value = null, schedule = schedule)
    }
    // Spoken clock words become digits here, for every reminder reply path: typed, voice and the chat screen.
    val spoken = normalizeSpokenClock(trimmed)
    if (missingSlot in REMINDER_SCHEDULE_SLOTS) {
        val schedule = parseReminderPhraseSchedule(spoken, existingDay, now, existingParams[DAY_PART_PARAM])
        return ReminderSlotReply(value = if (schedule.isEmpty()) trimmed else null, schedule = schedule)
    }
    val phrase = spoken.trimEnd('.', '!', '?')
    if (isReminderSchedulePhrase(phrase)) {
        val schedule = parseReminderPhraseSchedule(phrase, existingDay, now)
        if (schedule.isNotEmpty()) return ReminderSlotReply(value = null, schedule = schedule)
    }
    // Earliest split first, so the item keeps as many words as possible. Splits are on the raw words, so the
    // item keeps number words as said; each tail is normalised on its own.
    val words = trimmed.trimEnd('.', '!', '?').split(Regex("\\s+"))
    for (count in 1 until words.size) {
        val head = words.take(count).joinToString(" ")
        val tail = normalizeSpokenClock(words.drop(count).joinToString(" "))
        if (!isReminderSchedulePhrase(tail)) continue
        val schedule = parseReminderPhraseSchedule(tail, existingDay, now)
        if (schedule.isNotEmpty()) return ReminderSlotReply(value = head.replace(TRAILING_PREPOSITION, ""), schedule = schedule)
    }
    return ReminderSlotReply(value = trimmed, schedule = emptyMap())
}

/**
 * The reply to a pending slot, read the way the reminder and set_alarm rules read it (#2234): the schedule split for
 * add_reminder and the morning/evening reply to set_alarm's am/pm question. Null when the slot takes the plain reply.
 */
fun scheduleSlotReply(
    intentName: String,
    missingSlot: String,
    message: String,
    existingParams: Map<String, String>,
    now: LocalDateTime = LocalDateTime.now(),
): ReminderSlotReply? =
    if (intentName == "add_reminder" || (intentName == "set_alarm" && missingSlot == TIME_OF_DAY_SLOT)) {
        parseReminderSlotReply(message, missingSlot, existingParams, now)
    } else {
        null
    }

/**
 * A set_alarm `time` reply that is a bare hour (#2229): the schedule params that ask morning or evening. Null when the reply
 * is an explicit time or the slot is not set_alarm's `time`. Shared by the chat slot filler and the Actions screen (#2234).
 */
fun bareAlarmTimeSchedule(
    intentName: String,
    missingSlot: String,
    message: String,
    now: LocalDateTime = LocalDateTime.now(),
): Map<String, String>? {
    if (intentName != "set_alarm" || missingSlot != "time") return null
    // A lone "noon", "midday", "midnight" or "twelve" is the clock it means (#2523), so it is read as that clock.
    val trimmed = message.trim().trimEnd('.', '!', '?')
    val lone = loneNoonOrMidnightAsDigits(trimmed)
    if (lone != trimmed) return alarmTimeParams(lone, now)
    return alarmTimeParams(message, now).takeIf { it.containsKey(BARE_TIME_PARAM) }
}

/**
 * The am/pm question again after a reply that was not an answer: "Sorry, I didn't catch that. Morning or evening?"
 * The question is rebuilt from [existingParams], so repeated misses do not stack the apology.
 */
fun apologisedTimeOfDayQuestion(slot: SlotSpec, existingParams: Map<String, String>): SlotSpec {
    val question = pendingTimeOfDaySlot(existingParams)?.promptTemplate ?: slot.promptTemplate
    return slot.copy(promptTemplate = "$SLOT_RETRY_APOLOGY $question")
}

/** The apology that opens a slot re-ask (#2416). */
const val SLOT_RETRY_APOLOGY = "Sorry, I didn't catch that."

/**
 * The apology in front of a re-ask of [question], or "" when [question] already opens with one. A question that was
 * apologised on an earlier miss keeps its single apology, so a silence after a non-answer does not speak it twice
 * (#2416). Used by the display and the spoken text of every re-ask.
 */
fun retryApologyPrefix(question: String): String =
    if (question.trimStart().startsWith("sorry", ignoreCase = true)) "" else "$SLOT_RETRY_APOLOGY "

/** [question] re-asked with one apology in front (#2416). */
fun withRetryApology(question: String): String = retryApologyPrefix(question) + question

/**
 * The slot to ask next: the first required slot still blank, else the am/pm question for a pending
 * bare hour (#2132). While that question is pending it stands in for the blank "time".
 */
fun firstMissingSlot(requiredSlots: Map<String, SlotSpec>, params: Map<String, String>): SlotSpec? {
    val timeOfDay = pendingTimeOfDaySlot(params) ?: pendingCalendarAmPmSlot(params)
    val missing = requiredSlots.entries
        .firstOrNull { (key, _) -> params[key].isNullOrBlank() && !(timeOfDay != null && key == "time") }
        ?.value
        ?: timeOfDay
    // #2810: the reminder time question joins the item with "to" or "about" depending on whether the item is a verb
    // phrase or a noun phrase. The joining word is computed here, once, so both the registry and the router template
    // read the same natural wording.
    return if (missing?.name == "time" && params["item"] != null) {
        missing.copy(promptTemplate = missing.promptTemplate.replace("{join}", reminderItemJoiningWord(params["item"].orEmpty())))
    } else {
        missing
    }
}

/**
 * The am/pm question for a create_calendar_event bare hour that is not answered yet (#2510): "What time — 3am or 3pm?".
 * Null when no bare hour is pending or the time is already set.
 */
fun pendingCalendarAmPmSlot(params: Map<String, String>): SlotSpec? {
    val hour = params[CalendarSlotExtractor.CALENDAR_HOUR_KEY]?.takeIf { it.isNotBlank() } ?: return null
    if (!params["time"].isNullOrBlank()) return null
    return SlotSpec(name = "time", promptTemplate = "What time — ${hour}am or ${hour}pm?")
}

/**
 * The params of a completed reminder. "tonight" is today for the handler, and [DAY_CUE_PARAM] keeps the word
 * for the past-time message. The am/pm question's own keys are not part of the reminder.
 */
fun completedSlotParams(params: Map<String, String>): Map<String, String> {
    val reminder = params - BARE_TIME_PARAM - BARE_SPOKEN_PARAM - TIME_OF_DAY_SLOT - DAY_PART_PARAM
    return if (reminder["day"] == "tonight") reminder + mapOf("day" to "today", DAY_CUE_PARAM to "tonight") else reminder
}


private fun normalizeReminderDay(raw: String): String {
    val maybeNext = if (raw.startsWith("next ", ignoreCase = true)) "next " else ""
    val day = raw.removePrefix("next ").removePrefix("Next ").lowercase()
    val normalized = when (day) {
        "mon" -> "monday"
        "tue", "tues" -> "tuesday"
        "wed" -> "wednesday"
        "thu", "thur", "thurs" -> "thursday"
        "fri" -> "friday"
        "sat" -> "saturday"
        "sun" -> "sunday"
        else -> day
    }
    return "$maybeNext$normalized"
}

private fun normalizeTimeSlotReply(trimmed: String): String {
    val withoutCommand = trimmed.replace(TIME_RESTATED_COMMAND, "")
    return withoutCommand.replace(Regex("^(?:for|at|by)\\s+", RegexOption.IGNORE_CASE), "").trim()
}

/** A time reply that restates the alarm command: "set an alarm for 6", "set a timer for 6" (#2585). */
private val TIME_RESTATED_COMMAND = Regex(
    """^(?:set\s+(?:an?|the)?\s*(?:alarm|timer|time)\s+(?:for|at)|timer\s+for)\s+""",
    RegexOption.IGNORE_CASE,
)

/** A duration reply that restates the timer command: "set a timer for 10 minutes", "set a time for five minutes" (#2585). */
private val DURATION_RESTATED_COMMAND = Regex(
    """^(?:set\s+(?:an?|the)?\s*(?:timer|time)\s+for|timer\s+for)\s+""",
    RegexOption.IGNORE_CASE,
)

/**
 * Convert a natural-language duration string to total seconds.
 *
 * Supports patterns like "5 minutes", "30 seconds", "1 hour", "2 hours 30 minutes",
 * "minute 5", "a minute", "an hour", and simple word numbers ("two minutes", "one hour").
 * Returns the raw input if parsing fails, letting downstream code produce a clear error.
 */
private fun normalizeDurationSlotReply(trimmed: String): String {
    // A restated command ("set a time for five minutes") is stripped first; anything else still has to parse on its own.
    val input = trimmed.trim().replace(DURATION_RESTATED_COMMAND, "").lowercase()

    // Word-to-number mapping for simple English number words
    val wordNumbers = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4,
        "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15,
        "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19, "twenty" to 20,
        "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60,
    )

    // Multiplier per time unit
    fun unitMultiplier(unit: String): Long? = when (unit) {
        "second", "seconds", "sec", "secs", "s" -> 1
        "minute", "minutes", "min", "mins", "m" -> 60
        "hour", "hours", "hr", "hrs", "h" -> 3600
        else -> null
    }

    // Try to extract a numeric value and unit
    fun parseValue(raw: String): Pair<Long, Long>? {
        // Pattern 1: "<value> <unit>"  e.g. "5 minutes", "2 hours"
        val simplePattern = Regex("""^(?:about\s+|around\s+)?(\d+)\s+(second|seconds|sec|secs|s|minute|minutes|min|mins|m|hour|hours|hr|hrs|h)\s*(?:and\s+)?(\d+)?\s*(second|seconds|sec|secs|s|minute|minutes|min|mins|m|hour|hours|hr|hrs|h)?$""")
        val m1 = simplePattern.matchEntire(raw)
        if (m1 != null) {
            val v1 = m1.groupValues[1].toLongOrNull() ?: return null
            val u1 = unitMultiplier(m1.groupValues[2]) ?: return null
            var total = v1 * u1
            if (m1.groupValues[3].isNotBlank() && m1.groupValues[4].isNotBlank()) {
                val v2 = m1.groupValues[3].toLongOrNull() ?: return null
                val u2 = unitMultiplier(m1.groupValues[4]) ?: return null
                total += v2 * u2
            }
            return Pair(total, u1.coerceAtLeast(1) / 60)
        }

        // Pattern 2: word number + unit  e.g. "five minutes", "two hours"
        val wordPattern = Regex("""^(?:about\s+|around\s+)?([a-z]+)\s+(second|seconds|sec|secs|s|minute|minutes|min|mins|m|hour|hours|hr|hrs|h)$""")
        val m2 = wordPattern.matchEntire(raw)
        if (m2 != null) {
            val number = wordNumbers[m2.groupValues[1]] ?: return null
            val mult = unitMultiplier(m2.groupValues[2]) ?: return null
            return Pair(number.toLong() * mult, mult)
        }

        // Pattern 3: "a minute", "an hour" — special case for "a"/"an"
        val aPattern = Regex("""^(?:a|an)\s+(second|seconds|sec|secs|s|minute|minutes|min|mins|m|hour|hours|hr|hrs|h)$""")
        val m3 = aPattern.matchEntire(raw)
        if (m3 != null) {
            val mult = unitMultiplier(m3.groupValues[1]) ?: return null
            return Pair(1 * mult, mult)
        }

        // Pattern 4: unit-first  e.g. "minute 5"
        val unitFirstPattern = Regex("""^(second|seconds|sec|secs|s|minute|minutes|min|mins|m|hour|hours|hr|hrs|h)\s+(\d+)$""")
        val m4 = unitFirstPattern.matchEntire(raw)
        if (m4 != null) {
            val mult = unitMultiplier(m4.groupValues[1]) ?: return null
            val number = m4.groupValues[2].toLongOrNull() ?: return null
            return Pair(number * mult, mult)
        }

        return null
    }

    val parsed = parseValue(input)
    return if (parsed != null) {
        parsed.first.toString()
    } else {
        // Return raw — downstream handler will produce a clear error
        trimmed
    }
}

private fun normalizeDateSlotReply(trimmed: String): String {
    DATE_SLOT_TRAILING_VALUE.matchEntire(trimmed)?.groupValues?.get(1)?.trim()?.let { return it }
    return trimmed.replace(Regex("^(?:on|for)\\s+", RegexOption.IGNORE_CASE), "").trim()
}

private val DATE_SLOT_TRAILING_VALUE = Regex(
    """(?i).*(?:\b(?:is|on|for)\b)\s+((?:\d{1,2}(?:st|nd|rd|th)?(?:\s+of)?\s+[a-zA-Z]+(?:\s+\d{4})?|[a-zA-Z]+\s+\d{1,2}(?:st|nd|rd|th)?(?:,?\s+\d{4})?|\d{4}-\d{2}-\d{2}|\d{1,2}[/-]\d{1,2}[/-]\d{4}|today|tomorrow|tonight|(?:this|next)\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|week|month|year)|monday|tuesday|wednesday|thursday|friday|saturday|sunday))$""",
)