package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor.Companion.FullDate
import com.kernel.ai.core.skills.natives.resolveCalendarDate
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * #3322: a reminder or an alarm for "1 March 2027" was set for tomorrow, because no pattern read the year. The date is read as a
 * weekday, which every pattern knows (as in #3240), and the answer gets the date back. When the date is not read as the day, a
 * reminder or alarm without a day of its own goes to the model, so it is never set for another day.
 *
 * #2826: the same for a date without a year ("5 March", "1/3", "the 20th"). Some patterns do read those, so a route that has the date
 * already stays, and so does one that goes to the model.
 *
 * [readText] is the route of a sentence without this step. [conflict] asks about a weekday that does not fit its date.
 */
internal class DatedRequest(
    private val today: LocalDate,
    private val readText: (String) -> RouteResult,
    private val conflict: (String, LocalDate?) -> String?,
) {
    /** Null when [input] has no date, or asks for no reminder or alarm: every other sentence keeps its route. */
    fun route(input: String): RouteResult? {
        if (input.length > RouterClauses.PASTE_CHARS) return null
        val isRequest = RequestedDay.SET_WITH.containsMatchIn(input)
        if (!isRequest && !input.contains("forget", ignoreCase = true)) return null
        val withYear = CalendarSlotExtractor.datesWithYear(input, today)
        val dates = withYear.ifEmpty { SpokenDates.withoutYear(input, today) }.filter { DATE_END_RE.containsMatchIn(input.substring(it.range.last + 1)) }
        if (dates.isEmpty()) return null
        val said = dates.singleOrNull()
        val weekday = QuickIntentRouter.WEEKDAY_WORDS_FOR_DATE.first { day -> dates.none { it.weekday == day } && !input.contains(day, ignoreCase = true) }
        val texts = said?.let { withWeekday(input, it.range, weekday) }.orEmpty()
        if (texts.any { RouterClauses.split(it).size > 1 }) return null

        val own = readText(input)
        val ownIntent = intentOf(own)
        val isSet = ownIntent?.intentName in INTENTS
        if (withYear.isEmpty()) shortDateRoute(input, own, ownIntent, isRequest, dates)?.let { return it }
        // "Don't forget Dad's birthday on 5 May 2027" is a date to keep. "Don't forget to buy milk on 1 March" is a thing to do (#2826).
        if (!isRequest && ownIntent?.intentName == "save_important_date" && !isToDo(ownIntent)) return own
        // "Tonight at 9 to confirm the booking on 1 March 2027", "every day at 9am until 5 January 2027": the date is not when it rings.
        if (dates.any { RequestedDay.isNotTheDay(input, it.range) }) return own
        val rest = dates.foldRight(input) { date, text -> text.replaceRange(date.range, " ") }
        if (isSet && ownIntent?.params?.get("day")?.let { rest.contains(it, ignoreCase = true) } == true) return own
        // "Tell Mum I'm back on 1 March 2027". But "don't forget the trip is on 1 March 2027 at 9am" is never set for tomorrow.
        if (said != null && RequestedDay.isDateInItem(input, said.range)) {
            return if (isSet && !isRequest) RouteResult.FallThrough(input = input.trim()) else own
        }

        val routed = texts.asSequence().map(readText).firstOrNull { result ->
            intentOf(result)?.let { it.intentName in INTENTS && it.params["day"] == weekday && it.params.none { (key, value) -> key != "day" && value.contains(weekday, ignoreCase = true) } } == true
        }
        val intent = routed?.let(::intentOf)
        val itemEnd = said?.let { itemEnd(intent, input, it) }
        if (said != null && intent != null && (itemEnd == null || isDeadline(itemEnd, intent))) {
            val question = said.weekday?.let { conflict("$it ${said.text}", said.date) }
            val dated = withoutBy(intent).copy(params = withoutBy(intent).params + ("day" to dayText(said, intent)) + (question?.let { mapOf(DAY_CONFLICT_PARAM to it) } ?: emptyMap()))
            return if (routed is RouteResult.NeedsSlot) routed.copy(intent = dated) else RouteResult.RegexMatch(dated)
        }
        // "Remind me about 5 March" is about the date.
        val isAboutDate = said != null && ownIntent?.params?.get("item").equals(input.substring(said.range), ignoreCase = true)
        // A question for the time stays a question: it has all the words, so the user sees what was not read.
        val isAsked = own is RouteResult.NeedsSlot && BARE_TIME_PARAM !in own.intent.params
        if (!isSet || isAsked) return own
        return (if (itemEnd != null || isAboutDate) askWhen(input, dates) else null) ?: RouteResult.FallThrough(input = input.trim())
    }

    /** What a date without a year adds (#2826). Null when the rules for every date go on. */
    private fun shortDateRoute(input: String, own: RouteResult, ownIntent: MatchedIntent?, isRequest: Boolean, dates: List<FullDate>): RouteResult? {
        if (ownIntent == null) return own
        if (ownIntent.intentName !in INTENTS) return own.takeIf { isRequest || !isToDo(ownIntent) }
        val ownDay = ownIntent.params["day"]
        val day = ownDay?.let { resolveCalendarDate(it, java.time.Clock.fixed(today.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC)) }
        // "Friday 1 January" read as "friday" is the date only by chance, so the weekday alone does not count.
        // "31st April" is no date: it goes on as it was said, and the action asks.
        val isRead = ownDay != null && ownDay !in QuickIntentRouter.WEEKDAY_WORDS_FOR_DATE &&
            dates.any { if (it.date != null) it.date == day else ownDay.filter(Char::isDigit) == it.text.filter(Char::isDigit) }
        if (!isRead) return null
        // "Pay the invoice from 1 March at 5pm" was cut to "pay the invoice from" and set for 1 March.
        val end = itemEnd(ownIntent, input, dates.last()) ?: return own
        if (dates.size == 1 && isDeadline(end, ownIntent)) {
            return with(withoutBy(ownIntent)) { if (own is RouteResult.NeedsSlot) own.copy(intent = this) else RouteResult.RegexMatch(this) }
        }
        return askWhen(input, dates) ?: RouteResult.FallThrough(input = input.trim())
    }

    /**
     * "Pay board from 5 March at 5pm" can be for 5 March or for the next 5pm, so the clock is dropped and the reminder asks when, with the
     * whole title. Null when the dates are not in the title.
     */
    private fun askWhen(input: String, dates: List<FullDate>): RouteResult? {
        val hidden = dates.foldRight(input) { date, text -> text.replaceRange(date.range, RequestedDay.HIDDEN) }
        val item = intentOf(readText(hidden))?.takeIf { it.intentName == "add_reminder" }?.params?.get("item") ?: return null
        if (item.split(RequestedDay.HIDDEN).size != dates.size + 1) return null
        val title = dates.fold(item) { text, date -> text.replaceFirst(RequestedDay.HIDDEN, input.substring(date.range)) }
        val question = CONTRACTS.nextMissingSlot("add_reminder", mapOf("item" to title)) ?: return null
        return RouteResult.NeedsSlot(MatchedIntent("add_reminder", mapOf("item" to title)), question)
    }

    /** An alarm takes the date with its year: the check of its day accepts no other date. */
    private fun dayText(said: FullDate, intent: MatchedIntent): String =
        if (intent.intentName == "set_alarm" && said.date != null) said.date.format(WITH_YEAR) else said.text

    private fun itemEnd(intent: MatchedIntent?, input: String, said: FullDate): String? =
        RequestedDay.joiningWord(intent?.params?.get("item").orEmpty(), input.substring(0, said.range.first))

    /** "Pay the bill by the 20th at 5pm" has a day and a clock, so it rings then. */
    private fun isDeadline(itemEnd: String, intent: MatchedIntent): Boolean =
        itemEnd == "by" && ("time" in intent.params || BARE_TIME_PARAM in intent.params)

    /** [intent] with "pay the bill" for "pay the bill by". */
    private fun withoutBy(intent: MatchedIntent): MatchedIntent =
        intent.copy(params = intent.params.mapValues { (key, value) -> if (key == "item") value.replace(BY_AT_END_RE, "") else value })

    /** "Don't forget to buy milk on 1 March" was saved as an important date, or as a memory when it had a time. */
    private fun isToDo(intent: MatchedIntent): Boolean = when (intent.intentName) {
        "save_important_date" -> intent.params["label"].orEmpty().startsWith("to ", ignoreCase = true)
        "save_memory" -> intent.params["content"].orEmpty().startsWith("to ", ignoreCase = true)
        else -> false
    }

    /** [input] with [weekday] in place of the date at [range], in the word orders that the patterns read: "on monday at 9am", "monday at 9am". */
    private fun withWeekday(input: String, range: IntRange, weekday: String): List<String> {
        // "At 9am, 1 March 2027" and "1 March 2027, at 9am": the comma belongs to the date. "1 March 2027 9am" has no "at".
        val before = input.substring(0, range.first).replace(COMMA_AT_END_RE, " ").replaceFirst(ADD_REMINDER_RE, "set ")
        val after = input.substring(range.last + 1).replace(COURTESY_RE, "").replace(IN_THE_PART_RE) { " ${ClockWords.plainPart(it.groupValues[1])}" }.replace(COMMA_BEFORE_TIME_RE, " ").replace(TIME_WITHOUT_AT_RE, " at ")
        // "Could you set a reminder to X on monday at 9" is read as "remind me to X on monday at 9".
        return listOf(before, before.replace(ON_AT_END_RE, " "), before.replaceFirst(SET_REMINDER_RE, "remind me ")).distinct()
            .map { ClockWords.withHourDigits(it + weekday + after) }
    }

    private fun intentOf(result: RouteResult): MatchedIntent? =
        (result as? RouteResult.RegexMatch)?.intent ?: (result as? RouteResult.NeedsSlot)?.intent

    companion object {
        val INTENTS = setOf("add_reminder", "set_alarm")
        private val CONTRACTS = IntentContractRegistry()
        private val WITH_YEAR = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)

        /** What follows the date a reminder or an alarm is set for (#3322). "The 1 March 2027 booking" is part of the task. */
        private val DATE_END_RE = Regex(
            """^\s*(?:$|[.!?,;\d]|(?:at|by|in|to|that|for|and|or|then|around|about|noon|midnight|midday|morning|afternoon|evening|night|called|named|please|pls|thanks|thank|cheers|ta|remind|set|wake)\b)""",
            RegexOption.IGNORE_CASE,
        )
        private val COMMA_AT_END_RE = Regex(""",\s+$""")
        private val COMMA_BEFORE_TIME_RE = Regex("""^\s*,\s*(?=(?:at|by)\b|\d)""", RegexOption.IGNORE_CASE)
        private val TIME_WITHOUT_AT_RE = Regex("""^\s+(?:(?=\d)|for\s+(?=\d{1,2}(?::\d{2}|\s?[ap]\.?m\b)))""", RegexOption.IGNORE_CASE)
        private val COURTESY_RE = Regex("""[\s,]*\b(?:please|pls|plz|thanks|thank\s+you|cheers|ta)[\s.!]*$""", RegexOption.IGNORE_CASE)

        /** "On 5 March in the morning" is "on 5 March morning". */
        private val IN_THE_PART_RE = Regex("""^\s+in\s+the\s+(morning|arvo|afternoon|evening)(?=[\s.!?]*$|\s+at\s+${ClockWords.CLOCK})""", RegexOption.IGNORE_CASE)
        private val BY_AT_END_RE = Regex("""\s+by$""", RegexOption.IGNORE_CASE)
        private val ON_AT_END_RE = Regex("""\s+on\s+$""", RegexOption.IGNORE_CASE)
        private val ADD_REMINDER_RE = Regex("""\badd\s+(?=(?:an?\s+)?reminder\b)""", RegexOption.IGNORE_CASE)
        private val SET_REMINDER_RE = Regex("""\b(?:set|create|make)\s+(?:me\s+)?(?:an?\s+)?reminder\s+(?=(?:to|about)\b)""", RegexOption.IGNORE_CASE)
    }
}
