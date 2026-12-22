package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.natives.isAmbiguousCalendarTime
import com.kernel.ai.core.skills.natives.resolveCalendarDateReply
import java.time.Clock
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** The bare hour a create_calendar_event am/pm question asks about, kept in the pending params (#2510). */
private const val CALENDAR_HOUR_PARAM = CalendarSlotExtractor.CALENDAR_HOUR_KEY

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

    /**
     * True when [message] is taken as the reply to the open question for [conversationId].
     *
     * Side effect: when the open question is a list-name question and [message] is a remember save_memory sentence
     * (see [QuickIntentRouter.isRememberSaveClause]), that list question is DROPPED and false is returned, so the message
     * routes as a new command. A short "remember the milk" is not dropped: it is taken as the list name.
     */
    fun consumesReplyOrDropsQuestion(conversationId: String, message: String): Boolean {
        if (!hasPendingFor(conversationId)) return false
        if (QuickIntentRouter.isRememberSaveClause(message) && dropListQuestionFor(conversationId)) return false
        return true
    }

    private fun dropListQuestionFor(conversationId: String): Boolean {
        val pending = pendingRequests[conversationId] ?: return false
        if (pending.missingSlot.name != "list_name") return false
        dropPending(conversationId)
        return true
    }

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
        // #2789 — the which-one reminder question: read the reply against the candidates, not as a slot value.
        if (pending.missingSlot.name == WHICH_REMINDER_SLOT) {
            return resolveWhichReminder(conversationId, pending, message)
        }
        // #2980 — "Did you mean Mary Smith?": a yes, a no, or another name, read by the shared resolver.
        if (pending.missingSlot.name == CONTACT_CHOICE_SLOT) {
            return resolveContactChoice(conversationId, pending, message, validationRegistry, now)
        }
        // create_calendar_event with a bare hour next to an evening cue: the day is kept and am/pm is asked on its own (#2510).
        calendarAmPmReply(conversationId, pending, message, now)?.let { return it }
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
     * #2789 — reads a which-one reminder reply against the candidates the question listed. A reply that names one
     * candidate removes it, "both"/"all" removes them all, an unclear answer re-asks once then gives up politely, and
     * a change of topic drops the slot so the message runs as a normal turn. Nothing is deleted on a guess.
     */
    private fun resolveContactChoice(
        conversationId: String,
        pending: PendingSlotRequest,
        message: String,
        validationRegistry: SlotValidationRegistry,
        now: LocalDateTime,
    ): SlotFillResult {
        val suggested = pending.existingParams[CONTACT_CHOICE_NAME].orEmpty()
        return when (val outcome = ContactChoiceResolver.resolve(message, suggested, pending.promptMessage)) {
            // A yes after the expiry asks the same question again, stamped now; nothing is dialled on the old yes.
            // The bound contact id stays in the params: the intent re-reads that contact before it dials.
            ContactChoiceResolver.Outcome.UseSuggested -> if (contactChoiceExpired(pending, now)) {
                val reask = pending.copy(
                    existingParams = pending.existingParams + (CONTACT_CHOICE_ASKED_AT to now.toString()),
                )
                pendingRequests[conversationId] = reask
                SlotFillResult.NeedsMore(reask)
            } else {
                pendingRequests.remove(conversationId)
                SlotFillResult.Completed(pending.intentName, pending.existingParams)
            }
            // A new name goes through the normal contact validator, as any spoken contact does (#2972).
            is ContactChoiceResolver.Outcome.NewName -> {
                val base = pending.existingParams - CONTACT_CHOICE_ID - CONTACT_CHOICE_NAME - CONTACT_CHOICE_ASKED_AT
                val validation = validationRegistry.validate(
                    intentName = pending.intentName,
                    slotName = "contact",
                    value = outcome.name,
                )
                if (!validation.isValid) {
                    val retry = countMiss(
                        conversationId,
                        pending.copy(existingParams = base),
                        SlotSpec(name = "contact", promptTemplate = validation.errorMessage ?: "Please try again."),
                    ) ?: return SlotFillResult.Abandoned
                    return SlotFillResult.InvalidSlot(retry)
                }
                pendingRequests.remove(conversationId)
                SlotFillResult.Completed(
                    intentName = pending.intentName,
                    params = base + ("contact" to (validation.correctedValue ?: outcome.name)),
                )
            }
            ContactChoiceResolver.Outcome.End -> {
                dropPending(conversationId)
                SlotFillResult.Cancelled(SLOT_CANCELLED_REPLY)
            }
            // Not an answer: ask again, and after the cap the question ends with nothing called or sent.
            ContactChoiceResolver.Outcome.AskAgain -> {
                val reask = pending.withMiss()
                if (reask == null) {
                    dropPending(conversationId)
                    SlotFillResult.Cancelled(SLOT_CANCELLED_REPLY)
                } else {
                    pendingRequests[conversationId] = reask
                    SlotFillResult.NeedsMore(reask)
                }
            }
        }
    }

    private fun contactChoiceExpired(pending: PendingSlotRequest, now: LocalDateTime): Boolean {
        val askedAt = pending.existingParams[CONTACT_CHOICE_ASKED_AT]
            ?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
            ?: return false
        return Duration.between(askedAt, now) >= CONTACT_CHOICE_EXPIRY
    }

    private fun resolveWhichReminder(
        conversationId: String,
        pending: PendingSlotRequest,
        message: String,
    ): SlotFillResult {
        val candidates = WhichReminderResolver.parseCandidates(pending.existingParams[WHICH_REMINDER_CANDIDATES])
        return when (val resolution = WhichReminderResolver.resolve(message, candidates)) {
            is WhichReminderResolution.Selected -> {
                pendingRequests.remove(conversationId)
                // The candidates JSON and the spoken choices only served the question; the removal reads the
                // selection and the list id, so they are dropped from the completed params.
                SlotFillResult.Completed(
                    intentName = pending.intentName,
                    params = (pending.existingParams - WHICH_REMINDER_CANDIDATES - "choices") +
                        (WHICH_REMINDER_SELECTION to WhichReminderResolver.selectionJson(resolution.ids)),
                )
            }
            WhichReminderResolution.Reask -> {
                val nextCount = nextMissCount(pending.misses, cap = WHICH_REMINDER_MAX_RETRIES)
                    ?: run {
                        dropPending(conversationId)
                        // Cancelled, not Abandoned: the reply was answer-shaped, so running it on as a normal
                        // turn would send it to the router a second time (#2809 review round 2).
                        return SlotFillResult.Cancelled(WHICH_REMINDER_GIVEUP_REPLY)
                    }
                val reask = pending.copy(
                    missingSlot = pending.missingSlot.copy(
                        promptTemplate = withRetryApology(pending.missingSlot.promptTemplate),
                    ),
                    misses = nextCount,
                )
                pendingRequests[conversationId] = reask
                SlotFillResult.NeedsMore(reask)
            }
            // A change of topic is not an answer: drop the slot and let the message run as a normal turn.
            WhichReminderResolution.NotAnAnswer -> {
                dropPending(conversationId)
                return SlotFillResult.Abandoned
            }
            // The user declined every candidate: cancel with a short line; nothing is deleted.
            WhichReminderResolution.Decline -> {
                dropPending(conversationId)
                return SlotFillResult.Cancelled(WHICH_REMINDER_GIVEUP_REPLY)
            }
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

    /**
     * create_calendar_event with a bare hour next to an evening cue ("tonight at 3"): the day is kept, and the am/pm
     * question is asked on its own. Then "pm", "3pm" or "afternoon" completes the event (#2510). Null for any other reply.
     */
    private fun calendarAmPmReply(
        conversationId: String,
        pending: PendingSlotRequest,
        message: String,
        now: LocalDateTime,
    ): SlotFillResult? {
        if (pending.intentName != "create_calendar_event") return null
        val zone = ZoneId.systemDefault()
        val clock = Clock.fixed(now.atZone(zone).toInstant(), zone)
        val text = message.trim()
        if (pending.missingSlot.name == "date") {
            if (!isAmbiguousCalendarTime(text, clock)) return null
            val hour = CalendarSlotExtractor.bareHourToken(text) ?: return null
            // The day is the words before the time: "tonight" in "tonight at 3". Resolved now, so the question keeps it.
            val dayWords = CalendarSlotExtractor.wordsOf(text).takeWhile { it != "at" && it != "by" }
            val day = resolveCalendarDateReply(dayWords.joinToString(" "), clock) ?: return null
            val request = PendingSlotRequest(
                intentName = pending.intentName,
                existingParams = pending.existingParams - CalendarSlotExtractor.AMBIGUOUS_TIME_KEY +
                    mapOf("date" to day.toString(), CALENDAR_HOUR_PARAM to hour),
                missingSlot = SlotSpec(name = "time", promptTemplate = "What time — ${hour}am or ${hour}pm?"),
                isRecovery = pending.isRecovery,
            )
            pendingRequests[conversationId] = request
            return SlotFillResult.NeedsMore(request)
        }
        if (pending.missingSlot.name != "time") return null
        val hour = pending.existingParams[CALENDAR_HOUR_PARAM] ?: return null
        val time = CalendarSlotExtractor.calendarAmPmAnswer(text, hour)
        if (time == null) {
            val retry = pending.missingSlot.copy(promptTemplate = withRetryApology(pending.missingSlot.promptTemplate))
            val reask = countMiss(conversationId, pending, retry) ?: return SlotFillResult.Abandoned
            return SlotFillResult.NeedsMore(reask)
        }
        pendingRequests.remove(conversationId)
        val params = pending.existingParams - CALENDAR_HOUR_PARAM - CalendarSlotExtractor.AMBIGUOUS_TIME_KEY +
            mapOf("time" to time)
        return SlotFillResult.Completed(pending.intentName, completedSlotParams(params))
    }

    fun cancel() {
        pendingRequests.clear()
        recoveryConversations.clear()
    }
}
