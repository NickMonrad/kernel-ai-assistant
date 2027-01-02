package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.datetime.DateTimeDisplaySettings
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.RouterClauses
import com.kernel.ai.core.skills.intent.LockedActionGate
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime

/** The slot of "Shall I cancel it?" and "Which one should I cancel?" (#3421). */
const val CANCEL_CLOCK_SLOT = "cancel_clock"

/** What a reply to the question does. Shared by chat and the Actions screen. */
sealed interface CancelClockStep {
    /** Those are cancelled: the request runs with [params], which hold their ids and how they were when the question was asked. */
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

    /** "true": only the next ring of the alarm goes, and it stays on. */
    internal const val SKIP = "cancel_skip"

    private const val LATE = "I asked that a while ago, so I haven't cancelled anything."
    private const val NOTHING = "OK, I haven't cancelled anything."
    private const val ALARM_STAYS = "OK, I haven't cancelled it. Your alarm is still on."
    private const val TIMER_STAYS = "OK, I haven't cancelled it. Your timer is still running."
    private val EXPIRY: Duration = CONTACT_CHOICE_EXPIRY

    /**
     * [state] is what must still be the same when the answer comes. [seconds] is the length of a timer. [clock] ("06:00") and [repeats]
     * ("every weekday") are an alarm as the question says it. [isSkip]: only its next ring is asked about.
     */
    internal data class Item(
        val id: String,
        val atMillis: Long,
        val label: String?,
        val state: String,
        val seconds: Long? = null,
        val clock: String? = null,
        val repeats: String? = null,
        val isSkip: Boolean = false,
    )

    internal fun ask(intentName: String, items: List<Item>, question: String, quiet: String, now: LocalDateTime) = PendingSlotRequest(
        intentName = intentName,
        existingParams = mapOf(
            ITEMS to toJson(items),
            QUESTION to question,
            QUIET to quiet,
            ASKED_AT to now.toString(),
            ASKED_NANOS to ContactChoiceResolver.monotonicNanos().toString(),
        ),
        missingSlot = SlotSpec(CANCEL_CLOCK_SLOT, question),
    )

    private fun toJson(items: List<Item>): String = JSONArray().apply {
        items.forEach {
            put(
                JSONObject().put("id", it.id).put("time", it.atMillis).put("label", it.label).put("state", it.state).put("seconds", it.seconds)
                    .put("clock", it.clock).put("repeats", it.repeats).put("skip", it.isSkip),
            )
        }
    }.toString()

    internal fun items(json: String?): List<Item> = runCatching {
        val array = JSONArray(json.orEmpty())
        (0 until array.length()).map { i ->
            with(array.getJSONObject(i)) {
                fun text(key: String): String? = if (isNull(key)) null else optString(key).ifBlank { null }
                Item(getString("id"), getLong("time"), text("label"), getString("state"), if (isNull("seconds")) null else getLong("seconds"), text("clock"), text("repeats"), optBoolean("skip"))
            }
        }
    }.getOrDefault(emptyList())

    private const val SOUND = "(?:um+|uh+|er+|hm+|oh|ah|well|actually)"
    private const val THE_ONE = "(?:it|that|that one|this one|(?:the|that|my|this) (?:alarm|timer))"
    private const val END_IT = "(?:(?:(?:can|could) you|you can|let's|go ahead and|please|just) )*" +
        "(?:(?:cancel|delete|remove|stop) $THE_ONE|(?:turn|switch) (?:$THE_ONE off|off $THE_ONE)|get rid of $THE_ONE)(?: for me)?"
    private const val POLITE = "(?:please|thanks|thank you|cheers|ta|mate|jandal|then)"
    private const val YES_WORD = "(?:yes|yeah|yep|yup|ya|aye|ae|sure|sure thing|ok|okay|please do|do it|do that|go ahead|go for it|go on|absolutely|definitely|of course|correct|that's right|" +
        "sounds good|good idea|that'd be (?:good|great))"
    private const val NOT_NEEDED = "(?:i|we) (?:don't|won't) need $THE_ONE(?: any ?more| now)?"
    private val YES = Regex("^(?:$SOUND )*(?:(?:alright|all right) )?(?:(?:$YES_WORD)(?: $YES_WORD| $POLITE| alright| all right)*(?: $END_IT| $NOT_NEEDED)?|(?:$POLITE )?$END_IT)(?: $POLITE)*$")

    /** A microphone that opens by itself writes this with nobody speaking (#2508), and typed it can also mean "leave it". */
    private val THANKS = Regex("^(?:(?:$SOUND|ok|okay|alright|all right|cool|great) )*(?:thanks|thank you|cheers|ta)(?: $POLITE)*$")

    private const val END_VERB = "(?:cancel|delete|remove|stop|touch|turn off|switch off)"
    private const val STAYS = "(?: (?:on|running|going|alone|there|be))?"
    private val NO = Regex(
        "^(?:(?:$SOUND|sorry|no|nah|nope|yeah|ok|okay|please|wait|no wait) )*(?:no|nah|nope|no $POLITE|no way|not really|(?:i|we) don't think so|don't|do not|(?:don't|do not) $END_VERB $THE_ONE" +
            "|(?:don't|do not) turn $THE_ONE off|don't (?:worry|bother)(?: about $THE_ONE)?|never ?mind|forget it|skip it|not now|not yet|(?:(?:yes|yep) )?(?:(?:i|we)'ll )?(?:leave|keep) $THE_ONE$STAYS|(?:i|we) (?:still |do )*(?:need|want) $THE_ONE" +
            "|(?:no|nah|nope) (?:it's|that's|i'm) (?:fine|ok|okay|good|all good))(?: $POLITE)*$",
    )

    /** "Keep the gym one": to one alarm it is a no, and between several it does not say which one goes. */
    private val KEEP = Regex("^(?:(?:$SOUND|yes|yeah|no|nah|nope|ok|okay|please|just) )*(?:keep|leave|not|(?:don't|do not) $END_VERB)(?: (.+?))??$STAYS(?: $POLITE)*$")
    private val NONE_OF_THEM = Regex(
        "^(?:(?:$SOUND|no|nah|nope|ok|okay|please|just) )*(?:none|neither|none of them|neither of them|(?:keep|leave) (?:them|both|all|them all|them both|all of them|both of them)$STAYS" +
            "|(?:don't|do not) $END_VERB (?:any|either|them|any of them|either of them))(?: $POLITE)*$",
    )

    /** "Cancel" can be meant for the question, "I don't need it" for either answer, and "cool" for nothing. They ask again. */
    private val UNCLEAR = Regex(
        "^(?:(?:$SOUND|ok|okay|no|nah|nope|just|please) )*(?:cancel|stop|cancel that|stop that|$END_IT|$NOT_NEEDED|cool|great|nice|awesome|perfect|lovely|sweet|sweet as|alright|all right|all good|maybe" +
            "|$SOUND|wait|hang on|hold on|not sure|i'm not sure|i don't know|what)(?: $POLITE)*$",
    )

    /** "Cancel that" can be meant for the question itself. */
    private val CANCEL_THAT = Regex("^(?:(?:$SOUND|ok|okay|please|just) )*(?:cancel|stop) that(?: $POLITE)*$")

    private fun isYes(said: String) = YES.matches(said) && !THANKS.matches(said) && !CANCEL_THAT.matches(said)
    private fun isNo(said: String) = NO.matches(said)

    /** What the recogniser heard before it failed counts only when it is a clear yes or no. */
    fun isClear(reply: String): Boolean = reply.length <= MAX_CHARS && ClockChoice.plain(reply).let { isYes(it) || isNo(it) }

    /**
     * True when [reply] answers [request], so it is taken although the same words stand in the question ("cancel it", "the pasta timer"). Text can't
     * tell such an answer from Jandal's own voice. Time does: the microphone opens only after the question has been spoken.
     */
    fun isAnswer(request: PendingSlotRequest, reply: String): Boolean =
        request.missingSlot.name == CANCEL_CLOCK_SLOT && (isClear(reply) || (step(request, reply) is CancelClockStep.Chosen && !JUST_A_DAY.containsMatchIn(ClockChoice.plain(reply))))

    /** True when the router knows a request in the reply. A guess of the classifier is not enough to drop the question. */
    fun isCommand(route: RouteResult): Boolean = route is RouteResult.RegexMatch || route is RouteResult.NeedsSlot || route is RouteResult.Clauses

    /** [isCommand]: whether the router knows [reply] as a request. Any other short reply asks again. */
    fun step(pending: PendingSlotRequest, reply: String, now: LocalDateTime = LocalDateTime.now(), isCommand: (String) -> Boolean = { true }): CancelClockStep {
        val items = items(pending.existingParams[ITEMS])
        if (items.isEmpty() || reply.length > MAX_CHARS) return CancelClockStep.NotAnAnswer
        // "Skip it" says no to "Shall I cancel it?", and yes when skipping is what was asked.
        val said = ClockChoice.plain(reply).let { if (items.any(Item::isSkip)) it.replace(SKIP_THAT, "cancel it").replace(SKIP_VERB, "cancel") else it }
        if (items.singleOrNull()?.isSkip == true && !isLate(pending, now) && wantsMore(said, reply)) return askForAllDays(pending, items.single(), now)
        return (if (items.size == 1) one(pending, items.single(), said, now) else which(pending, items, said, now))
            ?: if (!isLate(pending, now) && asksAgain(said, reply, items.size, isCommand)) reask(pending, items, now) else CancelClockStep.NotAnAnswer
    }

    /** "Just for tomorrow" is also the end of the question, so Jandal's own voice can say it. */
    private val JUST_A_DAY = Regex("^(?:shall i )?(?:skip it )?(?:just|only)(?! (?:cancel|delete|remove|stop|turn|switch|skip)\\b)")

    private val ONLY = Regex("\\b(?:but )?(?:just|only)(?: for)?(?= )")
    private val NOT_BUT = Regex("^(?:(?:no|nah|nope) )+(?=(?:just|cancel|skip) )")
    private val IT_FOR = Regex("^(?:(?:it|that)(?: off)? )?(?:just )?(?:for )?")
    private val TAKES_OFF = Regex("\\b(?:just|cancel|delete|remove|stop|turn|switch|one|alarm)\\b")

    /** "Just cancel tomorrow's": one day of an alarm that repeats. That day is skipped when it is the next one, and else the alarm stays on. */
    private fun oneDay(pending: PendingSlotRequest, item: Item, said: String, now: LocalDateTime): CancelClockStep? {
        if (item.repeats == null) return null
        val text = said.replace(ONLY, "just").replace(NOT_BUT, "").replace(SKIP_VERB, "cancel")
        val choice = ClockChoice.said(text)
        val words = choice.words.replace(IT_FOR, "")
        if (!(choice.isToCancel || text.startsWith("just ")) || !TAKES_OFF.containsMatchIn(text)) return null
        if (!ClockChoice.isOneDay(item, words) || ClockChoice.fitting(words, listOf(item), now).isEmpty()) return null
        return skipOrStay(pending, item, words, now)
    }

    private val SKIP_VERB = Regex("\\bskip\\b")
    private val SKIP_THAT = Regex("\\bskip that(?! one\\b)")
    private val MORE = Regex("^(?:$SOUND )*(?:(?:(?:no|nah|nope) )?not (?:just|only) .+|(?:(?:no|nah|nope) )+(?:just )?$END_IT(?: $POLITE)*)$")

    /** "Not just tomorrow" and "no, delete it" to the question about one day. "No, skip it" is not that. */
    private fun wantsMore(said: String, reply: String): Boolean = MORE.matches(said) && !SKIP_VERB.containsMatchIn(reply.lowercase())

    /** It can mean every day, so that is asked before anything goes. */
    private fun askForAllDays(pending: PendingSlotRequest, item: Item, now: LocalDateTime): CancelClockStep {
        val question = "Your ${clockTime(item)} alarm rings ${item.repeats}. Shall I cancel it for all days?"
        return CancelClockStep.Reask(ask(pending.intentName, listOf(item.copy(isSkip = false)), question, quiet = question, now = now))
    }

    private fun skipOrStay(pending: PendingSlotRequest, item: Item, words: String, now: LocalDateTime): CancelClockStep = when {
        ClockChoice.isNextRing(item, words, now) -> chosen(listOf(item.copy(isSkip = true)), pending, now)
        else -> CancelClockStep.End("I can't skip just that day, so I've left it on. It rings ${item.repeats} at ${clockTime(item)}.")
    }

    private fun clockTime(item: Item): String = JandalDateTimeFormat.formatTime(LocalTime.parse(item.clock), DateTimeDisplaySettings.current())

    private val ALL_DAYS = Regex(
        "^((?:(?:$SOUND|ok|okay|sure|yes|yeah|yep|yup|no|nah|nope|please|just|but) )*)($END_IT )?(?:(?:for )?(?:all(?: of)?(?: the)? days|every ?day|every week ?day)|for good|completely|altogether)(?: $POLITE)*$",
    )

    /** "Yes, for all days". Without a yes or a "cancel it" it answers only the question about one day: it is how the other one ends. */
    private fun isForAllDays(item: Item, said: String): Boolean {
        val (lead, verb) = ALL_DAYS.find(said)?.destructured ?: return false
        return item.repeats != null && (item.isSkip || verb.isNotEmpty() || YES_LED.containsMatchIn(lead))
    }

    private val ABOUT_IT = Regex("^(?:(?:$SOUND|ok|okay) )*(?:(?:yes|yeah|yep|yup|sure) |(?:(?:can|could) you )?(?:please |just )*(?:make|move|change|turn|switch|set|put|push|cancel|delete|stop) (?:it|that)\\b)")

    /** What is said first when [reply] is a new request that could seem to answer the question ("yes and set one for 7"): what was asked about is still on. */
    fun stillOn(request: PendingSlotRequest, reply: String, now: LocalDateTime = LocalDateTime.now()): String? {
        val items = items(request.existingParams[ITEMS])
        if (items.isEmpty() || !ABOUT_IT.containsMatchIn(ClockChoice.plain(reply.take(MAX_CHARS)))) return null
        val item = items.singleOrNull()
        return when {
            item == null || isLate(request, now) -> "I haven't cancelled anything."
            item.seconds != null -> "I haven't cancelled your timer, so it's still running."
            else -> "I haven't cancelled your ${clockTime(item)} alarm, so it's still on."
        }
    }

    private fun one(pending: PendingSlotRequest, item: Item, said: String, now: LocalDateTime): CancelClockStep? {
        fun isIt(words: String) = item in ClockChoice.fitting(words, listOf(item), now) && !FIRST.containsMatchIn(words)
        val choice = ClockChoice.said(said)
        oneDay(pending, item, said, now)?.let { return it }
        return when {
            isForAllDays(item, said) -> chosen(listOf(item.copy(isSkip = false)), pending, now)
            isYes(said) || (choice.isToCancel && NAMED.containsMatchIn(choice.words) && isIt(choice.words)) -> chosen(listOf(item), pending, now)
            isNo(said) || (!YES_LED.containsMatchIn(said) && KEEP.find(said)?.groupValues?.get(1)?.let(::isIt) == true) -> CancelClockStep.End(if (item.seconds != null) "OK, I'll leave it running." else "OK, I'll leave it on.")
            // "Yes, cancel the 7am alarm" is about another one.
            !UNCLEAR.matches(said) && CANCELS.find(said)?.groupValues?.get(1)?.let { THING.containsMatchIn(it) && !isIt(it) } == true -> CancelClockStep.NotAnAnswer
            else -> null
        }
    }

    private fun which(pending: PendingSlotRequest, items: List<Item>, said: String, now: LocalDateTime): CancelClockStep? {
        if (isNo(said) || NONE_OF_THEM.matches(said)) return CancelClockStep.End(NOTHING)
        val words = ClockChoice.said(said).words
        if (ClockChoice.isAll(words, items.size)) return chosen(items, pending, now)
        val item = ClockChoice.fitting(words, items, now).singleOrNull() ?: return null
        return if (ClockChoice.isOneDay(item, words)) skipOrStay(pending, item, words, now) else chosen(listOf(item), pending, now)
    }

    private fun chosen(items: List<Item>, pending: PendingSlotRequest, now: LocalDateTime): CancelClockStep = when {
        isLate(pending, now) -> CancelClockStep.End(LATE)
        items.size == 1 -> CancelClockStep.Chosen(mapOf(ID to items.single().id, STATE to items.single().state) + if (items.single().isSkip) mapOf(SKIP to "true") else emptyMap())
        else -> CancelClockStep.Chosen(mapOf(ITEMS to toJson(items)))
    }

    /** "Ok, tomorrow" is no yes to an alarm of tomorrow. */
    private val NAMED = Regex("\\b(?:one|alarm|timer)\\b")
    private val FIRST = Regex("^(?:the )?(?:first|last|second|1st|2nd|number)\\b")
    private val YES_LED = Regex("^(?:$SOUND )*(?:yes|yeah) ")
    private val CANCELS = Regex("^(?:(?:$SOUND|ok|okay|yes|yeah|yep|no|nah|nope|please|just) )*(?:cancel|delete|remove|stop|turn off|switch off) (.+)$")
    private val THE_LED = Regex("^(?:the|that|this) .*\\b(?:one|alarm|timer)$")
    private val THING = Regex("\\b(?:alarms?|timers?)$")
    private val ASKS = Regex("^(?:(?:$SOUND|ok|okay|yes|yeah|no) )*(?:what|what's|who|who's|when|where|why|how|how's|which|is|are|do|does|did|can|could|will|would|should|tell|show) ")
    private val CANCEL_LED = Regex("^(?:(?:$SOUND|ok|okay|yes|yeah|yep|no|nah|nope|please|just) )*(?:cancel|stop|don't|do not)\\b")

    /** An answer that can't be read, and not a request or a question of its own. */
    private fun asksAgain(said: String, reply: String, size: Int, isCommand: (String) -> Boolean): Boolean {
        val length = said.split(' ').size
        if (isYes(said) || UNCLEAR.matches(said) || THANKS.matches(said)) return true
        if (length <= MAX_KEEP_WORDS && (KEEP.matches(said) || THE_LED.matches(said))) return true
        if (length > (if (size == 1) MAX_WORDS else MAX_WHICH_WORDS) || ASKS.containsMatchIn(said) || isCommand(reply)) return false
        return CANCEL_LED.containsMatchIn(said) || !RouterClauses.hasHead(said)
    }

    private const val MAX_CHARS = 160
    private const val MAX_WORDS = 5
    private const val MAX_WHICH_WORDS = 8
    private const val MAX_KEEP_WORDS = 9

    private fun reask(pending: PendingSlotRequest, items: List<Item>, now: LocalDateTime): CancelClockStep {
        val again = pending.withMiss(pending.missingSlot.copy(promptTemplate = withRetryApology(pending.missingSlot.promptTemplate)))
            ?: return CancelClockStep.End(if (items.size > 1) NOTHING else if (items.single().seconds != null) TIMER_STAYS else ALARM_STAYS)
        val stamps = mapOf(ASKED_AT to now.toString(), ASKED_NANOS to ContactChoiceResolver.monotonicNanos().toString())
        return CancelClockStep.Reask(quietIfLocked(again.copy(existingParams = again.existingParams + stamps)))
    }

    /** The question as it is said again: on a locked phone without the names. */
    fun quietIfLocked(request: PendingSlotRequest): PendingSlotRequest {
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
