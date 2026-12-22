package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.LockedActionPolicy
import java.time.Duration
import java.time.LocalDateTime

/** The slot for "Did you mean Mary Smith?" after a close match (#2980). */
const val CONTACT_CHOICE_SLOT = "contact_choice"

/** Pending params: the bound contact id and the name the question said. A yes dials the id, if it still has that name. */
const val CONTACT_CHOICE_ID = "contact_choice_id"
const val CONTACT_CHOICE_NAME = "contact_choice_name"

/** The name the user refused, set when a new name replaces it. That name is never suggested again (review r1 M2). */
const val CONTACT_CHOICE_REFUSED = "contact_choice_refused"

/** When the question was asked (ISO local date-time). A yes after [CONTACT_CHOICE_EXPIRY] asks again. */
const val CONTACT_CHOICE_ASKED_AT = "contact_choice_asked_at"

/** When the question was asked, on the monotonic clock (nanoseconds). The expiry reads this, never the wall clock (review r2 M5). */
const val CONTACT_CHOICE_ASKED_NANOS = "contact_choice_asked_nanos"
val CONTACT_CHOICE_EXPIRY: Duration = Duration.ofMinutes(2)

/**
 * Reads a reply to "Did you mean Mary Smith?" (#2980). Pure Kotlin, shared by chat ([SlotFillerManager]) and Quick
 * Actions, so both read a reply the same way. It never sees contacts: [UseSuggested] means the bound contact is
 * used by its id, and [NewName] goes through the normal contact validator.
 */
object ContactChoiceResolver {

    /** The monotonic clock behind the expiry. A wall-clock change cannot shorten or lengthen a question (review r2 M5). */
    internal var monotonicNanos: () -> Long = System::nanoTime

    sealed interface Outcome {
        /** A yes, or a yes that names the suggested contact. The bound contact is used, by its id. */
        data object UseSuggested : Outcome

        /** Another name was given. It replaces the contact and goes through the normal contact validator. */
        data class NewName(val name: String) : Outcome

        /** A no: the question ends and nothing is called or sent. */
        data object End : Outcome

        /** Not an answer (a filler word, blank, or the question echoed back). Ask again and count a miss. */
        data object AskAgain : Outcome
    }

    // The phrase sets hold text as [clean] leaves it: apostrophes become spaces, so "that's" is "that s".
    private val NO_PHRASES = setOf(
        "no", "nope", "nah", "no thanks", "no thank you", "never mind", "not her", "not him", "not them",
        "wrong", "that's wrong", "thats wrong",
    ).map { clean(it) }.toSet()
    private val YES_PHRASES = setOf("that's right", "thats right", "correct", "that's her", "thats her", "that's him", "that's them")
        .map { clean(it) }.toSet()
    private val FILLER = setOf("ok", "okay", "sure", "um", "uh", "hmm", "right", "fine", "alright", "all right", "maybe")
    /** Filler a reply may open with before its real answer: "ok yes", "oh yes", "um yes". */
    private val LEAD_FILLER = setOf("ok", "okay", "oh", "um", "uh", "hmm", "well")
    private val YES_LEADS = setOf("yes", "yep", "yeah", "yup")
    private val NO_LEADS = setOf("no", "nope", "nah")
    /** Words that may follow a yes or a no without changing it: "yes call her", "yes that's right". */
    private val YES_TAIL = setOf("call", "her", "him", "them", "that", "s", "is", "right", "correct", "it", "please")
    /** Words that may open a spoken name but are not part of it: "call Tom Hale", "I meant Tom Hale". */
    private val NAME_LEAD = Regex("(?i)^(i\\s+meant|i\\s+mean|call|ring|text|message|dial)\\s+")

    /**
     * [reply] is what the user said. [suggestedName] is the name in the question. [question] is the spoken question,
     * so an echo of it is not an answer. Punctuation is ignored, so "Yes." and "yes, please" count as yes.
     */
    fun resolve(reply: String, suggestedName: String, question: String? = null): Outcome {
        val cleaned = clean(reply)
        if (cleaned.isEmpty() || cleaned in FILLER) return Outcome.AskAgain
        if (question != null && cleaned == clean(question)) return Outcome.AskAgain
        val core = cleaned.split(" ").dropWhile { it in LEAD_FILLER }.joinToString(" ")
        if (core.isEmpty()) return Outcome.AskAgain
        if (core in NO_PHRASES) return Outcome.End
        if (core in YES_PHRASES || LockedActionPolicy.isYes(core)) return Outcome.UseSuggested

        val words = core.split(" ")
        val first = words.first()
        return when {
            first in YES_LEADS -> {
                val rest = words.drop(1)
                val suggestedWords = clean(suggestedName).split(" ")
                when {
                    rest.isEmpty() || rest.all { it in suggestedWords || it in YES_TAIL } -> Outcome.UseSuggested
                    else -> Outcome.NewName(nameOnly(remainderAfterFirstWord(reply)))
                }
            }
            first in NO_LEADS -> {
                val rest = nameOnly(remainderAfterFirstWord(reply))
                if (rest.isBlank()) Outcome.End else Outcome.NewName(rest)
            }
            // Only the suggested name's words, with no yes: an echo of the question, not a new name (review r1 H4).
            else -> if (core.split(" ").all { it in clean(suggestedName).split(" ") }) {
                Outcome.AskAgain
            } else {
                Outcome.NewName(nameOnly(reply.trim().trimEnd('.', '!', '?', ',')))
            }
        }
    }

    /** The spoken name without a lead such as "call" or "I meant": "call Tom Hale" gives "Tom Hale". */
    private fun nameOnly(text: String): String {
        var out = text.trim()
        while (NAME_LEAD.containsMatchIn(out)) out = out.replaceFirst(NAME_LEAD, "")
        return out.trim(' ', ',', '.', '!', '?')
    }

    /** The reply without its first word, its trailing "please", and the punctuation around them. "yes, Mark" gives "Mark". */
    private fun remainderAfterFirstWord(reply: String): String =
        reply.trim()
            .replaceFirst(Regex("^\\S+"), "")
            .replace(Regex("(?i)\\bplease\\b[\\s,.!?]*$"), "")
            .trim(' ', ',', '.', '!', '?')

    /** Lower case, letters and digits only, single spaces. */
    private fun clean(text: String): String =
        text.lowercase().replace(Regex("[^\\p{L}\\p{Nd} ]+"), " ").trim().replace(Regex("\\s+"), " ")

    /**
     * What a reply does to the open question (#2980). Chat and Quick Actions both call this, so the expiry, the
     * contact validator and the miss count are the same in both. The caller only maps the step to its own state.
     */
    fun step(
        pending: PendingSlotRequest,
        message: String,
        validationRegistry: SlotValidationRegistry,
        now: LocalDateTime,
    ): ContactChoiceStep {
        val suggested = pending.existingParams[CONTACT_CHOICE_NAME].orEmpty()
        return when (val outcome = resolve(message, suggested, pending.promptMessage)) {
            // A yes after the expiry asks the same question again, stamped now; nothing is dialled on the old yes.
            Outcome.UseSuggested -> if (expired(pending, now)) {
                ContactChoiceStep.Reask(
                    pending.existingParams +
                        (CONTACT_CHOICE_ASKED_AT to now.toString()) +
                        (CONTACT_CHOICE_ASKED_NANOS to monotonicNanos().toString()),
                )
            } else {
                // The bound contact id stays in the params: the intent re-reads that contact before it dials.
                ContactChoiceStep.Dial(pending.existingParams)
            }
            // A new name goes through the normal contact validator, as any spoken contact does (#2972).
            is Outcome.NewName -> {
                val base = pending.existingParams - CONTACT_CHOICE_ID - CONTACT_CHOICE_NAME - CONTACT_CHOICE_ASKED_AT
                val validation = validationRegistry.validate(
                    intentName = pending.intentName,
                    slotName = "contact",
                    value = outcome.name,
                )
                if (validation.isValid) {
                    // The name refused now is kept, so a re-run of the same lookup never suggests it again (review r1 M2).
                    val refused = if (suggested.isBlank()) emptyMap() else mapOf(CONTACT_CHOICE_REFUSED to suggested)
                    ContactChoiceStep.NewContact(base + ("contact" to (validation.correctedValue ?: outcome.name)) + refused)
                } else {
                    ContactChoiceStep.Invalid(base, validation.errorMessage ?: "Please try again.")
                }
            }
            Outcome.End -> ContactChoiceStep.End
            Outcome.AskAgain -> ContactChoiceStep.Miss
        }
    }

    /** True when the question was asked [CONTACT_CHOICE_EXPIRY] or more before [now]. */
    fun expired(pending: PendingSlotRequest, now: LocalDateTime): Boolean {
        pending.existingParams[CONTACT_CHOICE_ASKED_NANOS]?.toLongOrNull()?.let { askedNanos ->
            return monotonicNanos() - askedNanos >= CONTACT_CHOICE_EXPIRY.toNanos()
        }
        // A question with no monotonic stamp falls back to the wall clock.
        val askedAt = pending.existingParams[CONTACT_CHOICE_ASKED_AT]
            ?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
            ?: return false
        // A negative age means the clock went back, so the question counts as expired too (review r1 M5).
        val age = Duration.between(askedAt, now)
        return age.isNegative || age >= CONTACT_CHOICE_EXPIRY
    }
}

/** The result of one reply to the did-you-mean question, mapped by the caller to its own state (#2980). */
sealed interface ContactChoiceStep {
    /** Yes: dial the bound contact by id. [params] keep the id and name. */
    data class Dial(val params: Map<String, String>) : ContactChoiceStep

    /** Yes after the expiry: ask the same question again. [params] carry the new asked-at time. */
    data class Reask(val params: Map<String, String>) : ContactChoiceStep

    /** A new name that passed the contact validator. [params] hold it as `contact`, with no choice params. */
    data class NewContact(val params: Map<String, String>) : ContactChoiceStep

    /** A new name the validator rejects. [base] has no choice params; [message] is the validator's reason. */
    data class Invalid(val base: Map<String, String>, val message: String) : ContactChoiceStep

    /** A no: the question ends, and nothing is called or sent. */
    data object End : ContactChoiceStep

    /** Not an answer: it counts as a miss. */
    data object Miss : ContactChoiceStep
}
