package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * State machine that manages multi-turn slot-filling for quick intents in conversation mode.
 *
 * **Flow:**
 * 1. [QuickIntentRouter.route] returns [QuickIntentRouter.RouteResult.NeedsSlot] when a
 *    regex-matched intent is missing a required parameter.
 * 2. [ChatViewModel] calls [startSlotFill], stores the [PendingSlotRequest], and shows
 *    [PendingSlotRequest.promptMessage] as an assistant bubble.
 * 3. On the user's next message, [ChatViewModel] detects [hasPending] and calls
 *    [onUserReply] *instead* of routing to QIR or the LLM.
 * 4. [onUserReply] normalises the reply, then validates via [SlotValidationRegistry];
 *    if invalid it returns [SlotFillResult.InvalidSlot] with a re-prompt instead of dispatching.
 * 5. [onUserReply] merges the reply, asks [IntentContractRegistry.nextMissingSlot], and either
 *    returns [SlotFillResult.NeedsMore] with the next prompt or [SlotFillResult.Completed]
 *    with the fully merged params.
 * 6. [ChatViewModel] executes the completed intent exactly as it would a direct QIR match.
 *
 * This class is a `@Singleton` so it survives configuration changes alongside ChatViewModel.
 * State is intentionally *not* persisted across process death — an interrupted slot fill
 * is a recoverable UX edge case (user simply re-asks).
 */
@Singleton
class SlotFillerManager @Inject constructor(
    private val intentContractRegistry: IntentContractRegistry,
    private val slotValidationRegistry: SlotValidationRegistry = SlotValidationRegistry(),
) {
    private val pendingRequests = mutableMapOf<String, PendingSlotRequest>()

    /** Tracks which conversations have a recovery-originated slot fill in progress (P0 guard). */
    private val recoveryConversations = mutableSetOf<String>()

    val hasPending: Boolean get() = pendingRequests.isNotEmpty()

    fun hasPendingFor(conversationId: String): Boolean = pendingRequests.containsKey(conversationId)

    val pendingRequest: PendingSlotRequest? get() = pendingRequests.values.firstOrNull()

    fun pendingRequestFor(conversationId: String): PendingSlotRequest? = pendingRequests[conversationId]

    fun startSlotFill(conversationId: String, request: PendingSlotRequest) {
        pendingRequests[conversationId] = request
    }

    /** Mark a slot fill as originating from recovery (risk gate check). */
    fun markRecovery(conversationId: String) { recoveryConversations.add(conversationId) }

    /** Check if the in-progress slot fill for [conversationId] came from recovery. */
    fun isRecovery(conversationId: String): Boolean = conversationId in recoveryConversations

    /** Clear recovery-origin tracking for [conversationId]. */
    fun clearRecovery(conversationId: String) { recoveryConversations.remove(conversationId) }

    /**
     * Called with the user's reply when a slot fill is in progress.
     *
     * Steps: normalise → validate → merge → check for next missing slot.
     *
     * @return [SlotFillResult.Completed] with all params merged when the slot contract is
     *         satisfied, [SlotFillResult.NeedsMore] when another required slot remains,
     *         [SlotFillResult.InvalidSlot] when the value is present but invalid,
     *         [SlotFillResult.Cancelled] for a blank reply or a cancel word, or [SlotFillResult.Abandoned] when the
     *         retry cap ends the question on a non-answer.
     */
    fun onUserReply(
        conversationId: String,
        message: String,
        validationRegistry: SlotValidationRegistry = this.slotValidationRegistry,
        now: LocalDateTime = LocalDateTime.now(),
    ): SlotFillResult {
        val pending = pendingRequests[conversationId] ?: return SlotFillResult.Cancelled(SLOT_CANCELLED_REPLY)
        val reminderReply = scheduleSlotReply(
            pending.intentName,
            pending.missingSlot.name,
            message,
            pending.existingParams,
            now,
        )
        // A bare-hour time reply reads as set_alarm reads it: morning or evening is asked (#2229).
        // Explicit replies ("5pm") keep the existing path and their raw value.
        val alarmSchedule = bareAlarmTimeSchedule(pending.intentName, pending.missingSlot.name, message, now)
        // H1: a cancel word ends the question only when the slot's own parsing reads nothing as an answer. "No thanks"
        // answers the tonight yes/no question; a reply that the am/pm question does not take ("stop") still cancels.
        if (reminderReply?.schedule.isNullOrEmpty() && alarmSchedule == null && isSlotCancelReply(message)) {
            dropPending(conversationId)
            return SlotFillResult.Cancelled(SLOT_CANCELLED_REPLY)
        }
        // A reply to the am/pm question that is not an answer asks it again, with an apology; nothing is stored.
        if (reminderReply?.unanswered == true) {
            val reask = countMiss(
                conversationId,
                pending,
                apologisedTimeOfDayQuestion(pending.missingSlot, pending.existingParams),
            ) ?: return SlotFillResult.Abandoned
            return SlotFillResult.NeedsMore(reask)
        }
        val reminderSchedule = reminderReply?.schedule.orEmpty()
        if (reminderReply != null &&
            reminderReply.value == null &&
            pending.missingSlot.name !in reminderSchedule
        ) {
            return answerWithSchedule(conversationId, pending, reminderSchedule)
        }
        alarmSchedule?.let { return answerWithSchedule(conversationId, pending, it) }
        val normalizedMessage = reminderSchedule[pending.missingSlot.name]
            ?: normalizeSlotReply(reminderReply?.value ?: message, pending.missingSlot.name)
        if (normalizedMessage.isBlank()) {
            dropPending(conversationId)
            return SlotFillResult.Cancelled(SLOT_CANCELLED_REPLY)
        }

        // Validate the normalized value before accepting it
        val validationResult = validationRegistry.validate(
            intentName = pending.intentName,
            slotName = pending.missingSlot.name,
            value = normalizedMessage,
        )
        if (!validationResult.isValid) {
            // Invalid value — re-prompt with targeted clarification. The slot stays pending for the next reply,
            // and the miss counts against its retry cap (#2413).
            val retrySpec = SlotSpec(
                name = pending.missingSlot.name,
                promptTemplate = validationResult.errorMessage
                    ?: "Please try again.",
            )
            val retryRequest = countMiss(conversationId, pending, retrySpec) ?: return SlotFillResult.Abandoned
            return SlotFillResult.InvalidSlot(retryRequest)
        }

        // Use corrected value if provided by validator. A reminder reply may also carry
        // the other schedule slot, e.g. "tomorrow at 5 pm" fills both day and time.
        val finalValue = validationResult.correctedValue ?: normalizedMessage
        val mergedParams = pending.existingParams +
            reminderSchedule +
            mapOf(pending.missingSlot.name to finalValue)
        val nextMissingSlot = intentContractRegistry.nextMissingSlot(
            intentName = pending.intentName,
            params = mergedParams,
        )
        return if (nextMissingSlot != null) {
            val nextRequest = PendingSlotRequest(
                intentName = pending.intentName,
                existingParams = mergedParams,
                missingSlot = nextMissingSlot,
                isRecovery = pending.isRecovery,
            )
            pendingRequests[conversationId] = nextRequest
            SlotFillResult.NeedsMore(nextRequest)
        } else {
            pendingRequests.remove(conversationId)
            SlotFillResult.Completed(
                intentName = pending.intentName,
                params = completedSlotParams(mergedParams),
            )
        }
    }

    /**
     * A voice turn heard nothing (silence or a capture error) while [conversationId]'s question is pending. It counts
     * against the same cap as a non-answer (#2413): the re-ask carries the count, and the miss past the cap drops the
     * question quietly.
     */
    fun onMissedReply(conversationId: String): SlotFillResult {
        val pending = pendingRequests[conversationId] ?: return SlotFillResult.Cancelled(SLOT_LEFT_REPLY)
        val reask = countMiss(conversationId, pending, pending.missingSlot)
            ?: return SlotFillResult.Cancelled(SLOT_LEFT_REPLY)
        return SlotFillResult.NeedsMore(reask)
    }

    /**
     * One more miss on [pending] (#2413). Stores the re-ask with [missingSlot] and the new count. Once the cap is
     * spent, drops the question and returns null.
     */
    private fun countMiss(
        conversationId: String,
        pending: PendingSlotRequest,
        missingSlot: SlotSpec,
    ): PendingSlotRequest? {
        val next = pending.withMiss(missingSlot)
        if (next == null) {
            dropPending(conversationId)
            return null
        }
        pendingRequests[conversationId] = next
        return next
    }

    private fun dropPending(conversationId: String) {
        pendingRequests.remove(conversationId)
        recoveryConversations.remove(conversationId)
    }

    /** Stores the schedule that answers [pending], then asks the next missing slot or completes the intent. */
    private fun answerWithSchedule(
        conversationId: String,
        pending: PendingSlotRequest,
        schedule: Map<String, String>,
    ): SlotFillResult {
        val mergedParams = pending.existingParams + schedule
        val nextMissingSlot = intentContractRegistry.nextMissingSlot(
            intentName = pending.intentName,
            params = mergedParams,
        )
        if (nextMissingSlot != null) {
            val nextRequest = PendingSlotRequest(
                intentName = pending.intentName,
                existingParams = mergedParams,
                missingSlot = nextMissingSlot,
                isRecovery = pending.isRecovery,
            )
            pendingRequests[conversationId] = nextRequest
            return SlotFillResult.NeedsMore(nextRequest)
        }
        // The schedule alone answered the asked slot (e.g. the am/pm question) and nothing else is missing.
        pendingRequests.remove(conversationId)
        return SlotFillResult.Completed(pending.intentName, completedSlotParams(mergedParams))
    }

    fun cancel() {
        pendingRequests.clear()
        recoveryConversations.clear()
    }
}
