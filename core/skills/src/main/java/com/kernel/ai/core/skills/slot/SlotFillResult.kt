package com.kernel.ai.core.skills.slot

/** Result returned by [SlotFillerManager.onUserReply] and [SlotFillerManager.onMissedReply]. */
sealed class SlotFillResult {
    /** All required slots have been filled — ready to execute the intent. */
    data class Completed(
        val intentName: String,
        val params: Map<String, String>,
    ) : SlotFillResult()

    /** Another required slot is still missing — keep collecting. */
    data class NeedsMore(
        val request: PendingSlotRequest,
    ) : SlotFillResult()

    /**
     * The user provided a value for the current slot, but it failed validation —
     * re-prompt with targeted clarification.
     *
     * The slot-fill remains pending; the user's next reply retries filling the
     * same slot with a corrected value.
     */
    data class InvalidSlot(
        val request: PendingSlotRequest,
    ) : SlotFillResult()

    /**
     * The question ended with nothing created: a blank reply, a cancel word, or silence past the retry cap.
     * [reply] is the one-line confirmation to show or say.
     */
    data class Cancelled(val reply: String) : SlotFillResult()

    /**
     * The question ended on a reply that was not an answer, and nothing was stored. The caller handles that message
     * as a normal turn (router, then model) (#2413). [reply] is an optional polite line to show first — the which-one
     * question sets it when it gives up after a re-ask (#2789); a change of topic leaves it null so nothing is shown.
     */
    data class Abandoned(val reply: String? = null) : SlotFillResult()
}
