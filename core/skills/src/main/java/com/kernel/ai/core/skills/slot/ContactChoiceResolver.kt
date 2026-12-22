package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.LockedActionPolicy

/** The slot for "Did you mean Mary Smith?" after a close match (#2980). */
const val CONTACT_CHOICE_SLOT = "contact_choice"

/** Pending params: the bound contact id and the name the question said. A yes dials the id, if it still has that name. */
const val CONTACT_CHOICE_ID = "contact_choice_id"
const val CONTACT_CHOICE_NAME = "contact_choice_name"

/** When the question was asked (ISO local date-time). A yes after [CONTACT_CHOICE_EXPIRY] asks again. */
const val CONTACT_CHOICE_ASKED_AT = "contact_choice_asked_at"
val CONTACT_CHOICE_EXPIRY: java.time.Duration = java.time.Duration.ofMinutes(2)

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
}
