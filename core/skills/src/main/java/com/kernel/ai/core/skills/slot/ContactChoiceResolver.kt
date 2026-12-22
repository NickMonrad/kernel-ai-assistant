package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.LockedActionPolicy
import java.time.Duration
import java.time.LocalDateTime

/** The slot for "Did you mean Mary Smith?" after a close match (#2980). */
const val CONTACT_CHOICE_SLOT = "contact_choice"

/** Pending params: the bound contact id and the name the question said. A yes dials the id, if it still has that name. */
const val CONTACT_CHOICE_ID = "contact_choice_id"
const val CONTACT_CHOICE_NAME = "contact_choice_name"

/** When the question was asked (ISO local date-time). A yes after [CONTACT_CHOICE_EXPIRY] asks again. */
const val CONTACT_CHOICE_ASKED_AT = "contact_choice_asked_at"
val CONTACT_CHOICE_EXPIRY: Duration = Duration.ofMinutes(2)

/**
 * Reads a reply to "Did you mean Mary Smith?" (#2980). Pure Kotlin, shared by chat ([SlotFillerManager]) and Quick
 * Actions, so both read a reply the same way. It never sees contacts: [UseSuggested] means the bound contact is
 * used by its id, and [NewName] goes through the normal contact validator.
 */
object ContactChoiceResolver {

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

    private val NO_PHRASES = setOf("no", "nope", "no thanks", "never mind")
    private val FILLER = setOf("ok", "okay", "sure", "um", "uh", "hmm", "right", "fine", "alright", "all right", "maybe")
    private val YES_LEADS = setOf("yes", "yep", "yeah", "yup")
    private val NO_LEAD = "no"

    /**
     * [reply] is what the user said. [suggestedName] is the name in the question. [question] is the spoken question,
     * so an echo of it is not an answer. Punctuation is ignored, so "Yes." and "yes, please" count as yes.
     */
    fun resolve(reply: String, suggestedName: String, question: String? = null): Outcome {
        val cleaned = clean(reply)
        if (cleaned.isEmpty() || cleaned in FILLER) return Outcome.AskAgain
        if (question != null && cleaned == clean(question)) return Outcome.AskAgain
        if (cleaned in NO_PHRASES) return Outcome.End
        if (LockedActionPolicy.isYes(cleaned)) return Outcome.UseSuggested

        val words = cleaned.split(" ")
        val first = words.first()
        return when {
            first in YES_LEADS -> {
                val rest = words.drop(1).filter { it != "please" }
                val suggestedWords = clean(suggestedName).split(" ")
                when {
                    rest.isEmpty() || rest.all { it in suggestedWords } -> Outcome.UseSuggested
                    else -> Outcome.NewName(remainderAfterFirstWord(reply))
                }
            }
            first == NO_LEAD -> {
                val rest = remainderAfterFirstWord(reply)
                if (rest.isBlank()) Outcome.End else Outcome.NewName(rest)
            }
            else -> Outcome.NewName(reply.trim().trimEnd('.', '!', '?', ','))
        }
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
                ContactChoiceStep.Reask(pending.existingParams + (CONTACT_CHOICE_ASKED_AT to now.toString()))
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
                    ContactChoiceStep.NewContact(base + ("contact" to (validation.correctedValue ?: outcome.name)))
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
        val askedAt = pending.existingParams[CONTACT_CHOICE_ASKED_AT]
            ?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
            ?: return false
        return Duration.between(askedAt, now) >= CONTACT_CHOICE_EXPIRY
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
