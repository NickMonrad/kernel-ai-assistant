package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.EmergencyCall
import com.kernel.ai.core.skills.natives.CALENDAR_DATE_PASSED
import com.kernel.ai.core.skills.natives.isAmbiguousCalendarTime
import com.kernel.ai.core.skills.natives.isPastCalendarDateReply
import com.kernel.ai.core.skills.natives.parseImportantDateInput
import com.kernel.ai.core.skills.natives.resolveCalendarDateReply
import java.time.Clock

/**
 * Validators for the structured slots that had none (#2414). A reply the slot's skill cannot use is an invalid value,
 * so it counts against the shared miss cap and re-asks, instead of failing the action on the first reply.
 *
 * Validators never change a reply to make it pass. Name replies may lose a trailing "?" (speech recognition adds one),
 * and that is the only correction. Dates are read by the same parsers the handlers use at dispatch.
 */

/** A closing full stop or question mark on a contact reply: "My wife." and "Mum?" are the names. Nothing else is stripped. */
private val CLOSING_PUNCTUATION = Regex("""[.?]+$""")

/**
 * Courtesy replies that answer nothing on their own. Only the whole reply counts: "Yes Mum" is a name, and so is "Norman"
 * (it contains "no"). Filler words ("oh", "er", "the") and yes/no words are not names.
 */
internal val COURTESY_REPLY = Regex(
    """^(?:yes|yeah|yep|nope|nah|no|ok|okay|um|uh|er|oh|it|the|and|you|her|hi|what|sorry|hello|hi\s+there|thanks|thank\s+you)[.!?]?$""",
    RegexOption.IGNORE_CASE,
)

/** Requests and chit-chat that open a reply: "Tell me a joke", "I don't know". Matched at the start only. */
private val REQUEST_OPENER = Regex(
    """^(?:tell\s+me|can\s+you|could\s+you|would\s+you|will\s+you|do\s+you|are\s+you|i\s+don['’]?t|i\s+do\s+not)\b""",
    RegexOption.IGNORE_CASE,
)

/** Separators a typed or spoken phone number carries: "021 555 1234", "+64 21-555 (1234)". */
private val PHONE_SEPARATORS = Regex("[\\s\\-().+]")

/**
 * A contact, list, app or place. A contact may also be a phone number, including an emergency number such as "111"
 * ([acceptsPhoneNumber], the same test the call and SMS handlers use). Otherwise a reply is blank, a courtesy word, a
 * request, a question, a reply with no letters, or longer than [maxWords] of a name. Unknown names still pass: the skill
 * reports a name it cannot find.
 */
class NameSlotValidator(
    private val maxWords: Int,
    private val question: String,
    private val acceptsPhoneNumber: Boolean = false,
    private val stripClosingPunctuation: Boolean = false,
) : SlotValidator {
    override fun validate(intentName: String, slotName: String, value: String): SlotValidationResult {
        val raw = value.trim()
        // Speech recognition and typing add a closing full stop or question mark to a contact: "My wife." is "My wife".
        val reply = if (stripClosingPunctuation) raw.replace(CLOSING_PUNCTUATION, "").trim() else raw
        val corrected = reply.takeIf { it != raw }
        // #3031: "111, he's choking on something" is an answer, however long it is.
        if (intentName == "make_call" && EmergencyCall.target(reply) != null) return SlotValidationResult.valid(corrected)
        val digits = reply.replace(PHONE_SEPARATORS, "")
        if (acceptsPhoneNumber && digits.isNotEmpty() && digits.all { it.isDigit() }) {
            return SlotValidationResult.valid(corrected)
        }
        val isAnswer = reply.any { it.isLetter() } &&
            !COURTESY_REPLY.containsMatchIn(reply) &&
            !REQUEST_OPENER.containsMatchIn(reply) &&
            reply.split(Regex("\\s+")).size <= maxWords
        return if (isAnswer) {
            SlotValidationResult.valid(corrected)
        } else {
            SlotValidationResult.invalid("Sorry, I didn't catch that. $question")
        }
    }
}

/**
 * A calendar day for create_calendar_event. Valid when [resolveCalendarDateReply] reads a date from the reply, the same
 * path the handler takes. A time in the reply ("Sunday at 3:00 p.m.") is left for the handler to read.
 */
class CalendarDateValidator(
    private val question: String,
    private val clock: Clock = Clock.systemDefaultZone(),
) : SlotValidator {
    override fun validate(intentName: String, slotName: String, value: String): SlotValidationResult = when {
        resolveCalendarDateReply(value.trim(), clock) != null -> SlotValidationResult.valid()
        // "tonight at 3" asks for the time, not the day (#2510).
        isAmbiguousCalendarTime(value.trim(), clock) ->
            SlotValidationResult.invalid("Is that am or pm? Say the time with am or pm, or in 24-hour form.")
        // A date before today is named as such, not as a parse failure (#2483).
        isPastCalendarDateReply(value.trim(), clock) -> SlotValidationResult.invalid("$CALENDAR_DATE_PASSED. $question")
        else -> SlotValidationResult.invalid("Sorry, I didn't catch that. $question")
    }
}

/**
 * An important date for save_important_date. Valid when [parseImportantDateInput] reads it, the same parser the
 * handler uses at dispatch.
 */
class ImportantDateValidator(private val question: String) : SlotValidator {
    override fun validate(intentName: String, slotName: String, value: String): SlotValidationResult =
        if (parseImportantDateInput(value.trim()) != null) {
            SlotValidationResult.valid()
        } else {
            SlotValidationResult.invalid("Sorry, I didn't catch that. $question")
        }
}
