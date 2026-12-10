package com.kernel.ai.core.skills.slot

/**
 * Validators for the structured slots that had none (#2414). A reply the slot's skill cannot use is an invalid value,
 * so it counts against the shared miss cap and re-asks, instead of failing the action on the first reply.
 *
 * Every validator returns valid without a corrected value, so the skill still parses the whole reply. For example,
 * "Sunday at 3:00 p.m." stays intact for the calendar handler to read the time from.
 */

/** Replies that open like a request or chit-chat, not a name, list, app or place: "Tell me a joke", "Can you help". */
private val NON_ANSWER_OPENER = Regex(
    """^(?:tell\s+me|can\s+you|could\s+you|would\s+you|will\s+you|do\s+you|are\s+you|sorry|hello|hi\s+there|""" +
        """thank\s+you|thanks|yes|yeah|yep|nope|nah|i\s+don'?t|i\s+do\s+not)\b""",
    RegexOption.IGNORE_CASE,
)

/** Words that make a reply a date: weekdays, relative days, month names, a number, or a named occasion. */
private val DATE_CUE = Regex(
    """\b(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun|""" +
        """today|tomorrow|tonight|next|this|weekend|week|month|year|""" +
        """january|february|march|april|may|june|july|august|september|october|november|december|""" +
        """jan|feb|mar|apr|jun|jul|aug|sep|sept|oct|nov|dec|""" +
        """christmas|easter|new\s+year|boxing\s+day|waitangi|anzac|halloween|valentine'?s)\b|\d""",
    RegexOption.IGNORE_CASE,
)

/**
 * A name, list, app or place. Blank, a question, a request, or a reply with no letters is not an answer. More words
 * than [maxWords] is a sentence, not a name. Unknown names still pass: the skill reports a name it cannot find.
 */
class NameSlotValidator(
    private val maxWords: Int,
    private val question: String,
) : SlotValidator {
    override fun validate(intentName: String, slotName: String, value: String): SlotValidationResult {
        val trimmed = value.trim()
        val isAnswer = trimmed.any { it.isLetter() } &&
            !trimmed.endsWith("?") &&
            !NON_ANSWER_OPENER.containsMatchIn(trimmed) &&
            trimmed.split(Regex("\\s+")).size <= maxWords
        return if (isAnswer) {
            SlotValidationResult.valid()
        } else {
            SlotValidationResult.invalid("Sorry, I didn't catch that. $question")
        }
    }
}

/**
 * A calendar or important-date day. A reply is a date when it names a weekday, a relative day, a month, a number,
 * or a named occasion. Anything else, such as "Tell me a joke" or "banana", is not a date.
 */
class DateSlotValidator(private val question: String) : SlotValidator {
    override fun validate(intentName: String, slotName: String, value: String): SlotValidationResult =
        if (DATE_CUE.containsMatchIn(value.trim())) {
            SlotValidationResult.valid()
        } else {
            SlotValidationResult.invalid("Sorry, I didn't catch that. $question")
        }
}
