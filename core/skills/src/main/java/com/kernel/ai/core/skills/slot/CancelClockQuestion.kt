package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.ClockRequest
import com.kernel.ai.core.skills.intent.LockedActionGate
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.LocalDateTime

/** The slot of "Shall I cancel it?" and "Which one should I cancel?" (#3421). */
const val CANCEL_CLOCK_SLOT = "cancel_clock"

/** What a reply to the question does. Shared by chat and the Actions screen. */
sealed interface CancelClockStep {
    /** That one is cancelled: the request runs with [params], which hold its id and how it was when the question was asked. */
    data class Chosen(val params: Map<String, String>) : CancelClockStep

    data class Reask(val request: PendingSlotRequest) : CancelClockStep

    /** Nothing is cancelled, and [reply] says so. */
    data class End(val reply: String) : CancelClockStep

    /** The user moved on: the message is a request of its own. */
    data object NotAnAnswer : CancelClockStep
}

/**
 * #3421: reads the reply to "You have an alarm for 6:00 am tomorrow. Shall I cancel it?". Only a clear yes cancels, and only soon after the
 * question: a yes that was meant for something else could make someone oversleep.
 */
object CancelClockQuestion {
    internal const val ITEMS = "cancel_items"
    internal const val ASKED_AT = "cancel_asked_at"
    internal const val ASKED_NANOS = "cancel_asked_nanos"

    /** The question as it was asked first. */
    internal const val QUESTION = "cancel_question"

    /** The question without names, for a phone that was locked after it was asked. */
    internal const val QUIET = "cancel_quiet"

    /** The answer, as cancel_alarm and cancel_timer get it. */
    internal const val ID = "cancel_id"
    internal const val STATE = "cancel_state"

    private const val LATE = "I asked that a while ago, so I haven't cancelled anything."
    private const val NOTHING = "OK, I haven't cancelled anything."
    private val EXPIRY: Duration = CONTACT_CHOICE_EXPIRY

    /** [state] is what must still be the same when the answer comes. [seconds] is the length of a timer. */
    internal data class Item(val id: String, val atMillis: Long, val label: String?, val state: String, val seconds: Long? = null)

    internal fun ask(intentName: String, items: List<Item>, question: String, quiet: String, now: LocalDateTime) = PendingSlotRequest(
        intentName = intentName,
        existingParams = mapOf(
            ITEMS to JSONArray().apply {
                items.forEach { put(JSONObject().put("id", it.id).put("time", it.atMillis).put("label", it.label).put("state", it.state).put("seconds", it.seconds)) }
            }.toString(),
            QUESTION to question,
            QUIET to quiet,
            ASKED_AT to now.toString(),
            ASKED_NANOS to ContactChoiceResolver.monotonicNanos().toString(),
        ),
        missingSlot = SlotSpec(CANCEL_CLOCK_SLOT, question),
    )

    private fun items(json: String?): List<Item> = runCatching {
        val array = JSONArray(json.orEmpty())
        (0 until array.length()).map { i ->
            array.getJSONObject(i).let {
                Item(it.getString("id"), it.getLong("time"), if (it.isNull("label")) null else it.optString("label").ifBlank { null }, it.getString("state"), if (it.has("seconds") && !it.isNull("seconds")) it.getLong("seconds") else null)
            }
        }
    }.getOrDefault(emptyList())

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private const val THE_ONE = "(?:it|(?:the|that|my) (?:alarm|timer))"
    private const val END_IT = "(?:(?:cancel|delete|remove|stop) $THE_ONE|(?:turn|switch) (?:it off|off $THE_ONE|(?:the|that|my) (?:alarm|timer) off)|get rid of $THE_ONE)"
    private const val POLITE = "(?:please|thanks|thank you|cheers|ta|mate|jandal)"
    private const val YES_WORD = "(?:yes|yeah|yep|yup|ya|aye|ae|sure|sure thing|ok|okay|please do|do it|do that|go ahead|go for it|absolutely|definitely|of course|correct|that's right|sounds good|good idea|that'd be (?:good|great))"
    private const val NOT_NEEDED = "(?:i|we) (?:don't|won't) need $THE_ONE(?: any ?more| now)?"
    private val YES = regex("^(?:(?:$YES_WORD)(?: $YES_WORD| $POLITE)*(?: $END_IT| $NOT_NEEDED)?|(?:$POLITE )?$END_IT)(?: $POLITE)*$")
    private val NO = regex(
        "^(?:(?:no|nah|nope|ok|okay|oh|actually|please) )*(?:no|nah|nope|no $POLITE|don't|do not|(?:don't|do not) (?:cancel|delete|remove|stop) $THE_ONE|(?:don't|do not) turn (?:it|$THE_ONE) off|don't (?:worry|bother)(?: about (?:it|that))?" +
            "|never ?mind|forget it|skip it|not now|not yet|leave $THE_ONE(?: (?:on|running|alone|there|be))?|leave that|keep $THE_ONE(?: (?:on|running|going))?|(?:i|we) (?:still |do )*(?:need|want) $THE_ONE)(?: $POLITE)*$",
    )

    /** "Cancel" can be meant for the question, "I don't need it" for either answer, and "cool" for nothing. They ask again. */
    private val UNCLEAR = regex("^(?:(?:ok|okay|no|nah|oh|just|please) )*(?:cancel|stop|cancel that|stop that|$NOT_NEEDED|cool|great|nice|awesome|perfect|lovely|sweet|sweet as|alright|all right|all good|maybe|um+|uh+|hm+|not sure|i don't know|what)(?: $POLITE)*$")
    private val NONE_OF_THEM = regex("^(?:no )?(?:none|neither|none of them|neither of them|keep (?:them|both|them all|all of them))(?: $POLITE)*$")
    private val PUNCTUATION = Regex("[\\s,.!?]+")

    private fun plain(reply: String): String = reply.replace('\u2019', '\'').replace(PUNCTUATION, " ").trim()

    private fun isYes(said: String) = YES.matches(said)
    private fun isNo(said: String) = NO.matches(said)

    /** What the recogniser heard before it failed counts only when it is a clear yes or no. */
    fun isClear(reply: String): Boolean = plain(reply).let { isYes(it) || isNo(it) }

    fun step(pending: PendingSlotRequest, reply: String, now: LocalDateTime = LocalDateTime.now()): CancelClockStep {
        val items = items(pending.existingParams[ITEMS])
        val said = plain(reply)
        val one = items.singleOrNull() ?: return if (items.isEmpty()) CancelClockStep.NotAnAnswer else which(pending, items, reply, said, now)
        return when {
            isYes(said) -> chosen(one, pending, now)
            isNo(said) -> CancelClockStep.End(if (one.seconds != null) "OK, I'll leave it running." else "OK, I'll leave it on.")
            UNCLEAR.matches(said) && !isLate(pending, now) -> reask(pending, now)
            else -> CancelClockStep.NotAnAnswer
        }
    }

    private fun chosen(item: Item, pending: PendingSlotRequest, now: LocalDateTime): CancelClockStep =
        if (isLate(pending, now)) CancelClockStep.End(LATE) else CancelClockStep.Chosen(mapOf(ID to item.id, STATE to item.state))

    private fun which(pending: PendingSlotRequest, items: List<Item>, reply: String, said: String, now: LocalDateTime): CancelClockStep {
        if (isNo(said) || NONE_OF_THEM.matches(said)) return CancelClockStep.End(NOTHING)
        if (isYes(said) || UNCLEAR.matches(said)) return if (isLate(pending, now)) CancelClockStep.End(LATE) else reask(pending, now)
        if (items.all { it.seconds != null }) return timer(items, reply)?.let { chosen(it, pending, now) } ?: byPlace(pending, items, reply, now)
        val asAlarms = PendingSlotRequest(pending.intentName, mapOf(WhichAlarm.CANDIDATES to pending.existingParams[ITEMS].orEmpty()), pending.missingSlot)
        return when (val step = WhichAlarm.step(asAlarms, reply, now)) {
            is WhichAlarmStep.Chosen -> chosen(items.first { it.id == step.params[com.kernel.ai.core.skills.AlarmChange.ALARM_ID] }, pending, now)
            is WhichAlarmStep.Reask -> if (isLate(pending, now)) CancelClockStep.End(LATE) else reask(pending, now)
            WhichAlarmStep.GiveUp -> CancelClockStep.End(NOTHING)
            WhichAlarmStep.NotAnAnswer -> CancelClockStep.NotAnAnswer
        }
    }

    private val AROUND_TIMER = setOf("the", "my", "one", "timer", "please", "called", "named", "for", "um")

    /** "The pasta one", "the 10 minute timer". Null when it is none of them, or more than one. */
    private fun timer(items: List<Item>, reply: String): Item? {
        fun name(words: String) = WhichAlarm.key(words).split(' ').filter { it !in AROUND_TIMER }.joinToString(" ")
        val said = name(reply).ifEmpty { return null }
        items.filter { it.label != null && name(it.label) == said }.let { if (it.isNotEmpty()) return it.singleOrNull() }
        if (said.split(' ').size > 4) return null
        val seconds = ClockRequest.timerLengthInMessage("$said timer") ?: return null
        return items.filter { it.seconds == seconds }.singleOrNull()
    }

    private fun byPlace(pending: PendingSlotRequest, items: List<Item>, reply: String, now: LocalDateTime): CancelClockStep =
        when (val place = WhichReminderResolver.resolve(reply.trim().trimEnd('.', '!', '?').replace(TIMER_WORD, "one"), items.indices.map { WhichReminderCandidate(it.toLong(), null) })) {
            is WhichReminderResolution.Selected -> place.ids.singleOrNull()?.let { chosen(items[it.toInt()], pending, now) } ?: reask(pending, now)
            WhichReminderResolution.Reask -> if (isLate(pending, now)) CancelClockStep.End(LATE) else reask(pending, now)
            WhichReminderResolution.Decline -> CancelClockStep.End(NOTHING)
            WhichReminderResolution.NotAnAnswer -> CancelClockStep.NotAnAnswer
        }

    private val TIMER_WORD = regex("\\btimer\\b")

    private fun reask(pending: PendingSlotRequest, now: LocalDateTime): CancelClockStep {
        val again = pending.withMiss(pending.missingSlot.copy(promptTemplate = withRetryApology(pending.missingSlot.promptTemplate))) ?: return CancelClockStep.End(NOTHING)
        val stamps = mapOf(ASKED_AT to now.toString(), ASKED_NANOS to ContactChoiceResolver.monotonicNanos().toString())
        return CancelClockStep.Reask(quietIfLocked(again.copy(existingParams = again.existingParams + stamps)))
    }

    /** The question as it is said again: on a locked phone without the names. */
    internal fun quietIfLocked(request: PendingSlotRequest): PendingSlotRequest {
        val quiet = request.existingParams[QUIET]
        if (request.missingSlot.name != CANCEL_CLOCK_SLOT || quiet == null || LockedActionGate.personalReadsAllowed()) return request
        return request.copy(missingSlot = request.missingSlot.copy(promptTemplate = withRetryApology(quiet)))
    }

    /** As [ContactChoiceResolver.expired]: either clock is enough. Without the time it was asked it is late. */
    private fun isLate(pending: PendingSlotRequest, now: LocalDateTime): Boolean {
        val nanos = pending.existingParams[ASKED_NANOS]?.toLongOrNull()?.let { ContactChoiceResolver.monotonicNanos() - it }
        if (nanos != null && (nanos < 0 || nanos >= EXPIRY.toNanos())) return true
        val asked = pending.existingParams[ASKED_AT]?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() } ?: return true
        return Duration.between(asked, now).let { it.isNegative || it >= EXPIRY }
    }

    /** True while [request] can still be answered after [lastMessage] of Jandal: only when that is this question. Another message in between ends it. */
    fun isStillAsked(request: PendingSlotRequest, lastMessage: String?): Boolean {
        if (request.missingSlot.name != CANCEL_CLOCK_SLOT) return true
        // A question that was only said again by voice stands in the chat as it was asked first.
        val asked = listOfNotNull(request.promptMessage, request.existingParams[QUESTION], request.existingParams[QUIET]).map { it.removePrefix("$SLOT_RETRY_APOLOGY ") }
        return lastMessage != null && lastMessage.trim().removePrefix("$SLOT_RETRY_APOLOGY ") in asked
    }
}
