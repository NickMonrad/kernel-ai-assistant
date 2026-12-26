package com.kernel.ai.core.skills

import java.time.Clock
import java.time.LocalDate

/** #3240: "the day after tomorrow" was read as "tomorrow". Here it becomes its weekday, which every pattern reads. */
internal object DayAfterTomorrow {
    private val SAID = Regex("(?i)\\b(?:the )?day after tomorrow\\b")
    private val OTHER_DAY = Regex(
        "(?i)\\b(?:today|tonight|tomorrow|this (?:morning|arvo|afternoon|evening)|next week|(?:mon|tues|wednes|thurs|fri|satur|sun)days?|\\d{1,2}(?:st|nd|rd|th))\\b",
    )
    private val DOTTED = Regex("(?i)(\\d) ?([ap])\\.m\\b\\.?")
    private val TIME = Regex("(?i)\\d|\\b(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|noon|midday|midnight|hour)\\b")

    /** Without one of these, "I" is who asks ("I need an alarm for …") and not part of an item. */
    val SET_WITH = Regex("(?i)\\b(?:remind|reminder)\\b")
    private val CLAUSE = Regex(
        "(?i)\\b(?:i|we|he|she|they)\\b(?=['\u2019 ])|\\b[a-z]+['\u2019](?:m|re|ll|ve|d)\\b|\\b(?:it|that|there|what|who)['\u2019]s\\b|\\b(?:is|are|isn['\u2019]t|aren['\u2019]t|can['\u2019]t|won['\u2019]t)\\b|" +
            "\\bthat (?:the|my|our|your|his|their|there)\\b|\\b(?:tell|text|email|message|let) \\S+ (?:know )?(?:the|my|our) \\S+ \\S",
    )

    /** A word that no pattern reads as a day. It stands for the day while a request routes whose item holds the day. */
    const val HIDDEN = "overmorrow"

    /** [message] with [instead] (its weekday) for the day, or null when it doesn't name that day, or names another day too. */
    fun replaced(message: String, clock: Clock, instead: String = LocalDate.now(clock).plusDays(2).dayOfWeek.name.lowercase()): String? {
        val said = SAID.find(message) ?: return null
        // "5:30 p.m.", as speech writes it, isn't read next to a bare weekday.
        return message.replaceRange(said.range, instead).replace(DOTTED, "$1$2m").takeIf { !OTHER_DAY.containsMatchIn(message.removeRange(said.range)) }
    }

    /** The day as it was said, when it belongs to what is reminded of ("to text Sam that we fly out the day after tomorrow"). */
    fun inItem(message: String): String? {
        val said = SAID.find(message) ?: return null
        val before = message.substring(0, said.range.first)
        val item = SET_WITH.find(before)?.let { before.substring(it.range.last + 1).substringAfter(" to ", "") } ?: before
        // "At 5pm to book a table for the day after tomorrow": the reminder has its time already.
        val isForThatDay = item.endsWith("for ", ignoreCase = true) && TIME.containsMatchIn(before.removeSuffix(item))
        return said.value.takeIf { isForThatDay || CLAUSE.containsMatchIn(item) }
    }
}
