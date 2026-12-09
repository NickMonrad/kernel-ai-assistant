package com.kernel.ai.core.skills.slot

/**
 * Misses a pending slot question takes before it ends (#2413). A miss is a silent voice turn, a reply that is not an
 * answer, or an invalid value. Typed and voice share this one cap; the miss past it ends the question.
 */
const val SLOT_MAX_RETRIES = 2

/** Confirmation when a cancel word or a blank reply ends a slot question. */
const val SLOT_CANCELLED_REPLY = "OK, cancelled."

/** Confirmation when silence uses up the retry cap: the question is left and nothing is created. */
const val SLOT_LEFT_REPLY = "OK, I'll leave that."

/** The miss count after one more miss on a question that has [misses] so far, or null when the cap ends it. */
fun nextMissCount(misses: Int, cap: Int = SLOT_MAX_RETRIES): Int? = (misses + 1).takeIf { it <= cap }

/**
 * A reply that is only a cancel word: "stop", "cancel", "never mind", "forget it", "no thanks". Light punctuation,
 * a leading "ok", "no" or "please", and a trailing "please" or "thanks" are allowed. Whole message only, so
 * "cancel the 5pm one" is not cancel, and a bare "no" is not cancel. Plain ICU-compatible syntax (#1968).
 */
private val SLOT_CANCEL_REPLY = Regex(
    """(?:(?:ok(?:ay)?|no|just|please)[\s,.!]+)*(?:stop|cancel|never\s*mind|forget\s+it|no\s+thanks|leave\s+it)""" +
        """(?:\s+(?:it|that))?(?:[\s,.!]+(?:please|thanks|thank you))*[\s,.!?]*""",
    RegexOption.IGNORE_CASE,
)

/** True when [message] is a cancel word on its own; see [SLOT_CANCEL_REPLY]. */
fun isSlotCancelReply(message: String): Boolean = SLOT_CANCEL_REPLY.matches(message.trim())
