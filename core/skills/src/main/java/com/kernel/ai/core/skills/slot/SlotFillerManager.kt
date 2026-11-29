package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.BARE_TIME_PARAM
import com.kernel.ai.core.skills.TIME_OF_DAY_SLOT
import com.kernel.ai.core.skills.alarmTimeParams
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
     *         [SlotFillResult.InvalidSlot] when the value is present but invalid, or
     *         [SlotFillResult.Cancelled] if [message] is blank.
     */
    fun onUserReply(
        conversationId: String,
        message: String,
        validationRegistry: SlotValidationRegistry = this.slotValidationRegistry,
        now: LocalDateTime = LocalDateTime.now(),
    ): SlotFillResult {
        val pending = pendingRequests[conversationId] ?: return SlotFillResult.Cancelled
        val reminderReply = if (pending.intentName == "add_reminder" ||
            (pending.intentName == "set_alarm" && pending.missingSlot.name == TIME_OF_DAY_SLOT)
        ) {
            parseReminderSlotReply(message, pending.missingSlot.name, pending.existingParams, now)
        } else {
            null
        }
        // A reply to the am/pm question that is not an answer asks it again, with an apology; nothing is stored.
        if (reminderReply?.unanswered == true) {
            val reask = pending.copy(missingSlot = apologisedTimeOfDayQuestion(pending.missingSlot, pending.existingParams))
            pendingRequests[conversationId] = reask
            return SlotFillResult.NeedsMore(reask)
        }
        val reminderSchedule = reminderReply?.schedule.orEmpty()
        if (reminderReply != null &&
            reminderReply.value == null &&
            pending.missingSlot.name !in reminderSchedule
        ) {
            return answerWithSchedule(conversationId, pending, reminderSchedule)
        }
        // A bare-hour time reply reads as set_alarm reads it: morning or evening is asked (#2229).
        // Explicit replies ("5pm") keep the existing path and their raw value.
        if (pending.intentName == "set_alarm" && pending.missingSlot.name == "time") {
            val alarmSchedule = alarmTimeParams(message, now)
            if (alarmSchedule.containsKey(BARE_TIME_PARAM)) {
                return answerWithSchedule(conversationId, pending, alarmSchedule)
            }
        }
        val normalizedMessage = reminderSchedule[pending.missingSlot.name]
            ?: normalizeSlotReply(reminderReply?.value ?: message, pending.missingSlot.name)
        if (normalizedMessage.isBlank()) {
            pendingRequests.remove(conversationId)
            recoveryConversations.remove(conversationId)
            return SlotFillResult.Cancelled
        }

        // Validate the normalized value before accepting it
        val validationResult = validationRegistry.validate(
            intentName = pending.intentName,
            slotName = pending.missingSlot.name,
            value = normalizedMessage,
        )
        if (!validationResult.isValid) {
            // Invalid value — re-prompt with targeted clarification.
            // Keep the slot fill pending so the user's next reply retries this slot.
            val retrySpec = SlotSpec(
                name = pending.missingSlot.name,
                promptTemplate = validationResult.errorMessage
                    ?: "Please try again.",
            )
            val retryRequest = PendingSlotRequest(
                intentName = pending.intentName,
                existingParams = pending.existingParams,
                missingSlot = retrySpec,
                isRecovery = pending.isRecovery,
            )
            // Store the retry request so the next user message retries the same slot
            pendingRequests[conversationId] = retryRequest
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
