package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.RequestedDay
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.natives.isAmbiguousCalendarTime
import com.kernel.ai.core.skills.natives.resolveCalendarDateReply
import java.time.Clock
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

/** The bare hour a create_calendar_event am/pm question asks about, kept in the pending params (#2510). */
private const val CALENDAR_HOUR_PARAM = CalendarSlotExtractor.CALENDAR_HOUR_KEY

/** The questions whose answer is a day or a time. */
private val DAY_SLOTS = setOf("day", "date", "time")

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
        // Every user turn starts here, so a cap-end from the turn before does not reach this turn's routing (#2979).
        capEndedFor = null
        if (!hasPendingFor(conversationId)) return false
        if (QuickIntentRouter.isRememberSaveClause(message) && dropListQuestionFor(conversationId)) return false
        return true
    }

    /** Set when the retry cap ended a question on this turn's reply (see [countMiss]); read once by [takeCapEnded]. */
    private var capEndedFor: String? = null

    /** True when the retry cap ended [conversationId]'s question on the reply this turn is handling. Clears the mark. */
    fun takeCapEnded(conversationId: String): Boolean {
        val ended = capEndedFor == conversationId
        capEndedFor = null
        return ended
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
     * [isCommand] says whether the router knows a reply as a request; only "Shall I cancel it?" asks it (#3421).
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
        isCommand: (String) -> Boolean = { true },
    ): SlotFillResult {
        val pending = pendingRequests[conversationId] ?: return SlotFillResult.Cancelled(SLOT_CANCELLED_REPLY)
        // #3421: before the cancel words, whose "OK, cancelled." would read as if the alarm was cancelled.
        if (pending.missingSlot.name == CANCEL_CLOCK_SLOT) return resolveCancelClock(conversationId, pending, message, now, isCommand)
        withWrittenClock(message, pending.intentName, pending.missingSlot.name).takeIf { it != message }
            ?.let { return onUserReply(conversationId, it, validationRegistry, now) }
        // #3240: "8am the day after tomorrow" is not tomorrow. The answer to another question, such as a message, keeps its words.
        // "In 2 days" is still asked again (#2982).
        if (pending.missingSlot.name in DAY_SLOTS && message.contains("tomorrow", ignoreCase = true)) {
            RequestedDay.asWeekday(message, Clock.fixed(now.toInstant(ZoneOffset.UTC), ZoneOffset.UTC))
                ?.let { return onUserReply(conversationId, it, validationRegistry, now) }
        }
        val reminderReply = scheduleSlotReply(
            pending.intentName,
            pending.missingSlot.name,
            message,
            pending.existingParams,
            now,
        )
        // A bare-hour time reply reads as set_alarm reads it: morning or evening is asked (#2229).
        // Explicit replies ("5pm") keep the existing path and their raw value.
        val alarmSchedule = bareAlarmTimeSchedule(pending.intentName, pending.missingSlot.name, message, now, pending.existingParams)
        // #3003 review: a reply to the alarm time question that is not a whole clock phrase is never stored. A cancel-led reply
        // cancels; anything else asks the time again through the rejected-answer route (#2972 changes that route).
        if (refusesAlarmTimeReply(pending.intentName, pending.missingSlot.name, message, now)) {
            if (isCancelLedAlarmReply(message)) {
                dropPending(conversationId)
                return SlotFillResult.Cancelled(SLOT_CANCELLED_REPLY)
            }
            val retrySpec = SlotSpec(
                name = pending.missingSlot.name,
                promptTemplate = alarmTimeReask(pending.intentName),
            )
            val retryRequest = countMiss(conversationId, pending, retrySpec) ?: return SlotFillResult.Abandoned
            return SlotFillResult.InvalidSlot(retryRequest)
        }
        // H1: a cancel word ends the question only when the slot's own parsing reads nothing as an answer. "No thanks"
        // answers the tonight yes/no question; a reply that the am/pm question does not take ("stop") still cancels.
        if (reminderReply?.schedule.isNullOrEmpty() && alarmSchedule == null &&
            (isSlotCancelReply(message, pending.intentName, pending.missingSlot.name) || (isPlaceSlot(pending.missingSlot.name) && isPlaceCancelReply(message)))
        ) {
            dropPending(conversationId)
            return SlotFillResult.Cancelled(SLOT_CANCELLED_REPLY)
        }
        // #2789 — the which-one reminder question: read the reply against the candidates, not as a slot value.
        if (pending.missingSlot.name == WHICH_REMINDER_SLOT) {
            return resolveWhichReminder(conversationId, pending, message)
        }
        if (pending.missingSlot.name == WHICH_ALARM_SLOT) return resolveWhichAlarm(conversationId, pending, message, now)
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
        // #2979: "here", "my location" or "where I am" for a weather place is the phone's own place: the weather runs with no
        // place, as "what's the weather" does.
        if (pending.missingSlot.name == "location" && isHerePlaceReply(message)) {
            dropPending(conversationId)
            return SlotFillResult.Completed(pending.intentName, pending.existingParams)
        }
        val normalizedMessage = reminderSchedule[pending.missingSlot.name]
            ?: normalizeSlotReply(reminderReply?.value ?: message, pending.missingSlot.name)
        if (normalizedMessage.isBlank() && !isPlaceSlot(pending.missingSlot.name)) {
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
            // #2979: a place question the cap ends on this reply is left with "OK, I'll leave that." (the reply does not
            // reach the model as a turn, and the question does not reopen).
            val retryRequest = countMiss(conversationId, pending, retrySpec)
                ?: return if (isPlaceSlot(pending.missingSlot.name)) {
                    SlotFillResult.Cancelled(SLOT_LEFT_REPLY)
                } else {
                    SlotFillResult.Abandoned
                }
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
     * #2980 — reads a reply to "Did you mean Mary Smith?". A yes dials the bound contact by id, a new name goes through
     * the contact validator, a no ends the question, and anything else counts as a miss. While the phone is locked and
     * personal reads are off, a re-ask does not say the name (review r1 L3).
     */
    private fun resolveContactChoice(
        conversationId: String,
        pending: PendingSlotRequest,
        message: String,
        validationRegistry: SlotValidationRegistry,
        now: LocalDateTime,
    ): SlotFillResult = when (val step = ContactChoiceResolver.step(pending, message, validationRegistry, now)) {
        is ContactChoiceStep.Reask -> {
            val reask = pending.copy(existingParams = step.params).quietIfLocked()
            pendingRequests[conversationId] = reask
            SlotFillResult.NeedsMore(reask)
        }
        is ContactChoiceStep.Dial -> {
            pendingRequests.remove(conversationId)
            SlotFillResult.Completed(pending.intentName, step.params)
        }
        is ContactChoiceStep.NewContact -> {
            pendingRequests.remove(conversationId)
            SlotFillResult.Completed(pending.intentName, step.params)
        }
        is ContactChoiceStep.Invalid -> {
            val retry = countMiss(
                conversationId,
                pending.copy(existingParams = step.base),
                SlotSpec(name = "contact", promptTemplate = step.message),
            ) ?: return SlotFillResult.Abandoned
            SlotFillResult.InvalidSlot(retry)
        }
        ContactChoiceStep.End -> {
            dropPending(conversationId)
            SlotFillResult.Cancelled(SLOT_CANCELLED_REPLY)
        }
        // Another action's words (review r2 rule 3): the question ends, and the message runs as a normal turn.
        ContactChoiceStep.NewCommand -> {
            dropPending(conversationId)
            SlotFillResult.Abandoned
        }
        // Not an answer: ask again, and after the cap the question ends with nothing called or sent.
        ContactChoiceStep.Miss -> {
            val reask = pending.withMiss()?.quietIfLocked()
            if (reask == null) {
                dropPending(conversationId)
                SlotFillResult.Cancelled(SLOT_CANCELLED_REPLY)
            } else {
                pendingRequests[conversationId] = reask
                SlotFillResult.NeedsMore(reask)
            }
        }
    }

    /**
     * #2789 — reads a which-one reminder reply against the candidates the question listed. A reply that names one
     * candidate removes it, "both"/"all" removes them all, an unclear answer re-asks once then gives up politely, and
     * a change of topic drops the slot so the message runs as a normal turn. Nothing is deleted on a guess.
     */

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

    /** #3421: reads the reply to "Shall I cancel it?". */
    private fun resolveCancelClock(conversationId: String, pending: PendingSlotRequest, message: String, now: LocalDateTime, isCommand: (String) -> Boolean): SlotFillResult =
        when (val step = CancelClockQuestion.step(pending, message, now, isCommand)) {
            is CancelClockStep.Chosen -> {
                pendingRequests.remove(conversationId)
                SlotFillResult.Completed(pending.intentName, step.params)
            }
            is CancelClockStep.Reask -> {
                pendingRequests[conversationId] = step.request
                SlotFillResult.NeedsMore(step.request)
            }
            is CancelClockStep.End -> {
                dropPending(conversationId)
                SlotFillResult.Cancelled(step.reply)
            }
            CancelClockStep.NotAnAnswer -> {
                dropPending(conversationId)
                SlotFillResult.Abandoned
            }
        }

    /** #3326: reads the reply to "Which one should I change?". */
    private fun resolveWhichAlarm(conversationId: String, pending: PendingSlotRequest, message: String, now: LocalDateTime): SlotFillResult =
        when (val step = WhichAlarm.step(pending, message, now)) {
            is WhichAlarmStep.Chosen -> {
                pendingRequests.remove(conversationId)
                SlotFillResult.Completed(pending.intentName, step.params)
            }
            is WhichAlarmStep.Reask -> {
                pendingRequests[conversationId] = step.request
                SlotFillResult.NeedsMore(step.request)
            }
            WhichAlarmStep.GiveUp -> {
                dropPending(conversationId)
                SlotFillResult.Cancelled(WHICH_ALARM_GIVEUP_REPLY)
            }
            WhichAlarmStep.NotAnAnswer -> {
                dropPending(conversationId)
                SlotFillResult.Abandoned
            }
        }

    /**
     * A voice turn heard nothing (silence or a capture error) while [conversationId]'s question is pending. It counts
     * against the same cap as a non-answer (#2413): the re-ask carries the count, and the miss past the cap drops the
     * question quietly.
     */
    fun onMissedReply(conversationId: String): SlotFillResult {
        val pending = pendingRequests[conversationId] ?: return SlotFillResult.Cancelled(SLOT_LEFT_REPLY)
        // Review r2 L3: a silent re-ask of the did-you-mean question says no name while the phone is locked.
        val reask = countMiss(conversationId, pending, pending.missingSlot)?.quietIfLocked()?.let(CancelClockQuestion::quietIfLocked)
            ?: return SlotFillResult.Cancelled(SLOT_LEFT_REPLY)
        pendingRequests[conversationId] = reask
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
            // #2979: the cap ended this question on the reply in hand. Its validator must not reopen the question this turn.
            capEndedFor = conversationId
            dropPending(conversationId)
            return null
        }
        pendingRequests[conversationId] = next
        return next
    }

    /** Ends the open question for [conversationId] with nothing acted on. */
    fun dropPending(conversationId: String) {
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

    /** Ends one conversation's open question without touching the others (review r1 H3, M1). */
    fun dropPendingFor(conversationId: String) {
        pendingRequests.remove(conversationId)
    }
}
