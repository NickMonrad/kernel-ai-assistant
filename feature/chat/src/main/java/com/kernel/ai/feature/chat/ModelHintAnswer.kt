package com.kernel.ai.feature.chat

private const val DONE_VERBS =
    "added|saved|stored|noted|set|sent|created|made|booked|scheduled|turned|switched|flicked|toggled|enabled|disabled|started|" +
        "stopped|paused|resumed|cancelled|canceled|deleted|removed|cleared|changed|updated|opened|played|called|rung|texted|" +
        "emailed|messaged|muted|adjusted|put"
private const val DOING_VERBS =
    "adding|saving|setting|sending|creating|booking|scheduling|turning|switching|starting|stopping|cancelling|canceling|" +
        "deleting|removing|opening|playing|calling|ringing|texting|emailing|messaging"

/** A reply that says something was done, or is being done now. */
private val ACTION_CLAIMS = listOf(
    // "I've added milk", "I have now sent it", "I set your alarm"
    Regex("""\bi(?:'ve| have)? (?:(?:just|now|already|also|gone ahead and) )*(?:$DONE_VERBS)\b"""),
    // "Your message has been sent", "It's now saved", "The torch is now on"
    Regex("""(?:\b(?:has|have)|'s) (?:(?:now|just|already) )?been (?:$DONE_VERBS)\b"""),
    Regex("""(?:\b(?:is|are)|'s) (?:now|all) (?:$DONE_VERBS|on|off|playing)\b"""),
    // "Your alarm is set for 7"
    Regex("""\byour (?:[\w'-]+ ){1,4}(?:is|are) (?:$DONE_VERBS|on|off|playing)\b"""),
    // "Added to your list." Not "Set ..." or "Put ...", which can be advice.
    Regex("""^(?:added|saved|sent|created|booked|scheduled|turned|switched|cancelled|canceled|deleted|removed)\b"""),
    Regex("""\bi(?:'m| am) (?:(?:now|just) )?(?:$DOING_VERBS)\b"""),
    Regex("""^(?:$DOING_VERBS)\b.*\bnow\b"""),
    Regex("""\bi(?:'ll| will) remember\b"""),
    Regex("""^(?:all )?(?:done|sorted)\b"""),
)

/** Before the claim in its sentence, these make it no claim: "I haven't added", "once I've set", "I can't say it has been sent". */
private val NO_CLAIM_BEFORE = Regex("""n't\b|\b(?:not|never|cannot|no|nothing|if|when|once|after|until|unless|before)\b""")

private val SENTENCES = Regex("(?<=[.!?\\n])\\s*|;\\s*|\\bbut\\b\\s*")

/** True when [reply] says that an action was done. Used only for a turn in which nothing ran (#3178). */
internal fun claimsActionDone(reply: String): Boolean =
    reply.lowercase().replace('’', '\'').replace(Regex("[*_`✓]"), "")
        .split(SENTENCES).map(String::trim).filter { it.isNotEmpty() && !it.endsWith("?") }
        .any { sentence ->
            ACTION_CLAIMS.any { claim ->
                claim.find(sentence)?.let { !NO_CLAIM_BEFORE.containsMatchIn(sentence.substring(0, it.range.first)) } == true
            }
        }

/** A tool, intent or parameter name such as load_skill: the model repeats the hint instead of answering the user. */
private val INTERNAL_NAME = Regex("""\b[a-z]+(?:_[a-z]+)+\b""")

/**
 * True when the model gave the user an answer of its own after a hint that was written for the model (#3178). [afterHint] is the
 * part of [reply] written after the hint. A raw tool call, or the hint repeated, is no answer. When no action ran in the turn, neither is a claim that one
 * did. [savedMemory] is what this turn really saved.
 */
internal fun answersAfterModelHint(reply: String, afterHint: String, actionRan: Boolean, savedMemory: String?): Boolean =
    afterHint.isNotBlank() && !looksLikeToolCallShape(afterHint) && !INTERNAL_NAME.containsMatchIn(reply) &&
        (actionRan || !claimsActionDone(savedMemory?.let { withoutMemoryClaims(reply, it) } ?: reply))
