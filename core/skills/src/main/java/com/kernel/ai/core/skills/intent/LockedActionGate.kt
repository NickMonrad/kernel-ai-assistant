package com.kernel.ai.core.skills.intent

import androidx.annotation.VisibleForTesting
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_ID
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_CONFIRM
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_NAME
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_NUMBER
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_REFUSED
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.KernelAIToolSet
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.atomic.AtomicInteger

/** What the lock-screen gate does with one action (#2673). */
sealed interface LockedActionDecision {
    /** Runs. A MEDIUM save runs too: the skill's own success text is the read-back. */
    data object Run : LockedActionDecision

    /** A HIGH action on a locked phone with the opt-in on: nothing runs until the user says yes. */
    data object AskByVoice : LockedActionDecision

    /** Not run. [message] is the reply the user hears or reads. */
    data class Refuse(val message: String) : LockedActionDecision
}

/**
 * The pure rule (#2673). Unlocked, everything runs. Locked, personal reads need the opt-in; otherwise LOW runs,
 * MEDIUM runs, and HIGH needs the opt-in plus a spoken yes ([confirmed]).
 */
object LockedActionPolicy {

    /**
     * Reads that give out personal data: calendar, memories, saved dates, notes and lists. Gated like HIGH for speech.
     * Owner decision, 17 Dec: lists are personal reads too. Writes (adding to a list, saving a note) stay LOW.
     */
    val PERSONAL_READS: Set<String> = setOf(
        "read_calendar_events",
        "list_notes",
        "get_list_items",
        "list_important_dates",
        "search_memory",
        "forget_memory",
    )

    /** Bundled read-only JS skills. Any other `run_js` skill name is HIGH. */
    val BUNDLED_JS_SKILLS: Set<String> = setOf("query-wikipedia", "get-weather-city")

    const val UNLOCK_TO_DO = "Unlock your phone to do that."
    const val UNLOCK_TO_HEAR = "Unlock your phone to hear that."
    const val ONE_AT_A_TIME = "I can only hold one action at a time. Ask me again after that one."

    /** True when the personal context (memory, RAG, profile, stored values) may reach the model or the user. */
    fun personalReadsAllowed(locked: Boolean, optIn: Boolean): Boolean = !locked || optIn

    fun decide(
        intentName: String?,
        risk: IntentRiskLevel,
        locked: Boolean,
        optIn: Boolean,
        confirmed: Boolean,
    ): LockedActionDecision {
        if (!locked) return LockedActionDecision.Run
        if (intentName != null && intentName in PERSONAL_READS) {
            return if (optIn) LockedActionDecision.Run else LockedActionDecision.Refuse(UNLOCK_TO_HEAR)
        }
        return when (risk) {
            IntentRiskLevel.LOW, IntentRiskLevel.MEDIUM -> LockedActionDecision.Run
            IntentRiskLevel.HIGH -> when {
                !optIn -> LockedActionDecision.Refuse(UNLOCK_TO_DO)
                confirmed -> LockedActionDecision.Run
                else -> LockedActionDecision.AskByVoice
            }
        }
    }

    /**
     * The spoken question for a HIGH action. It reads back the whole action, with the values a slot question filled in,
     * e.g. "Text Mum "running late"? Say yes to send it." (#2673).
     */
    fun questionFor(intentName: String, arguments: Map<String, String>): String {
        fun arg(vararg keys: String): String? =
            keys.firstNotNullOfOrNull { key -> arguments[key]?.trim()?.takeIf { it.isNotEmpty() } }
        // #2980: after a did-you-mean yes, the bound contact is named (contact_choice_name), not the word that was said.
        val who = arg("contact_choice_name", "contact") ?: "that person"
        val message = arg("message", "body")?.let { " \u201C$it\u201D" }.orEmpty()
        return when (intentName) {
            "make_call" -> "Call $who? Say yes to call."
            "send_sms" -> "Text $who$message? Say yes to send it."
            "send_email" -> "Email $who${arg("subject")?.let { " about $it" }.orEmpty()}? Say yes to send it."
            "remove_important_date" -> arg("label")?.let { "Remove the important date $it? Say yes to remove it." }
                ?: "Remove that important date? Say yes to remove it."
            "remove_from_list" -> arg("item")?.let { item ->
                "Remove $item from ${arg("list_name") ?: "your list"}? Say yes to remove it."
            } ?: "Remove that item from your list? Say yes to remove it."
            "confirm_forget_memory" -> "Forget that? Say yes to forget it."
            else -> "Say yes to go ahead."
        }
    }

    /** Words that count as a spoken yes. Deliberately narrow: "sure" and "please" alone do not confirm. */
    private val YES_WORDS = setOf("yes", "yeah", "yep", "yup", "yes please", "go ahead", "do it", "confirm")
    private val NO_WORDS = setOf("no", "nope", "no thanks", "no thank you", "cancel", "don't", "dont")

    fun isYes(text: String): Boolean = text.trim().trimEnd('.', '!').lowercase() in YES_WORDS


    /** A clear no: it cancels the held action and ends the turn (#2673). */

    fun isNo(text: String): Boolean = text.trim().trimEnd('.', '!').lowercase() in NO_WORDS
}

/**
 * The single choke point before a skill runs (#2673). [SkillOutcomeEvents.execute] calls [check] for every route: the
 * router, the confirmation path, the widget and the model's tool calls. A refused or asked action never runs.
 *
 * A held HIGH action belongs to one conversation: [beginTurn] names the conversation of each chat turn. Only a yes in
 * that conversation runs it, and a no or any other reply cancels it. The hold lapses after [PENDING_MS].
 * Owner decision, 17 Dec: unlocking does NOT drop a held action. The user can unlock, read the question and then say
 * yes (or no) in the same conversation; the same question stays in chat. A yes or no in a different conversation never
 * runs it. A widget or Actions request for a HIGH action cancels it (see [cancelPending]).
 * Callers outside chat cancel a hold they receive at once, so it never waits for a chat turn.
 *
 * The lock state and the opt-in are read through [install], so unit tests set them directly. Until [install] runs the
 * device counts as unlocked, which keeps the skill tests unchanged; the app installs it in `Application.onCreate`.
 */
object LockedActionGate {

    @Volatile private var lockedNow: () -> Boolean = { false }
    @Volatile private var optInNow: () -> Boolean = { false }
    @Volatile private var onBlocked: () -> Unit = {}
    @Volatile private var pending: SkillCall? = null
    @Volatile private var pendingSince = 0L
    @Volatile private var pendingScope: String? = null
    @Volatile private var turnScope: String? = null
    @Volatile private var turnHold: String? = null
    @Volatile private var turnHeldHigh = false
    /** The question asked for the held action, kept so a chat that adopts a quick-action hold can show it. */
    @Volatile private var pendingQuestion: String? = null
    /** The quick action text a hold handed to chat was asked for; only the chat turn with this text adopts it. */
    @Volatile private var handoffQuery: String? = null
    @Volatile private var answerMic: () -> Boolean = { false }
    /** #2682 round 7 (M-a): a number for each hold, new on every hold and every adopt. A lapse cancels only its own hold. */
    private val holdSeq = AtomicInteger(0)
    @Volatile private var activeHoldId = 0
    /** The id of the hold last put to the user as a question (M-b). A refused call never sets it. */
    @Volatile private var askedHoldId = 0
    private val unheard = MutableSharedFlow<UnheardAnswer>(extraBufferCapacity = 4)

    /**
     * An unheard answer. [overlaySpeaksCancel] (#2858): the lock-screen overlay speaks the cancel line itself before it
     * closes, so the chat only shows it and does not speak it again.
     */
    data class UnheardAnswer(val conversationId: String, val overlaySpeaksCancel: Boolean)

    /**
     * Conversations whose held action the answer mic heard nothing for (silence, or the overlay closed). The hold is
     * already cancelled; the chat says "Okay, I won't do that." (#2673).
     */
    val unheardAnswers: SharedFlow<UnheardAnswer> = unheard.asSharedFlow()
    private val registry by lazy { IntentContractRegistry() }

    /** Milliseconds now. Tests replace it to check the lapse rule (and reset it afterwards). */
    @VisibleForTesting
    @Volatile var clock: () -> Long = { System.currentTimeMillis() }

    /**
     * #2837: the conversation and id of the last hold that lapsed or was cancelled without an answer. A yes or no there is
     * answered with the cancel or timed-out copy, never by the model. Cleared by the next message that is not a yes or no.
     */
    @Volatile private var closedScope: String? = null
    @Volatile private var closedId = 0

    /** Wires the device state. [locked] is true for screen-off or keyguard-locked; [optIn] is the saved setting. */
    fun install(
        locked: () -> Boolean,
        optIn: () -> Boolean,
        blockedWhileLocked: () -> Unit = {},
        openAnswerMic: () -> Boolean = { false },
    ) {
        lockedNow = locked
        optInNow = optIn
        onBlocked = blockedWhileLocked
        answerMic = openAnswerMic
    }

    /** The device state the gate sees: true when the phone is locked or the screen is off. */
    fun isLockedNow(): Boolean = lockedNow()

    /** True when the personal context may reach the model or the user (locked and opt-in off means no). */
    fun personalReadsAllowed(): Boolean = LockedActionPolicy.personalReadsAllowed(lockedNow(), optInNow())

    /** Starts a chat turn in [conversationId]: resets the turn's hold record and the one-HIGH-per-turn rule. */
    fun beginTurn(conversationId: String?) {
        turnScope = conversationId
        turnHold = null
        turnHeldHigh = false
    }

    /** The reply the gate held this turn (a refusal or a question), or null. The model path shows it instead of its reply. */
    fun turnHoldText(): String? = turnHold

    /**
     * The held action when it can still be confirmed in [conversationId]: same conversation and not lapsed. A hold in
     * another conversation, or a lapsed one, is cleared and null is returned. A hold a quick action handed to chat is
     * not in any conversation until a chat adopts it ([adoptHandoff]), so it reads as null here without being cleared.
     */
    fun pendingCall(conversationId: String?): SkillCall? {
        val held = pending ?: return null
        if (lapsed()) {
            closeHold()
            return null
        }
        if (pendingScope == HANDOFF_SCOPE) return null
        if (conversationId == null || conversationId != pendingScope) {
            clearHold()
            return null
        }
        return held
    }

    /** The id of the live hold, or 0 when none is live. Used to tie a lapse timer to its own hold. */
    fun currentHoldId(): Int = if (pending != null && !lapsed()) activeHoldId else 0

    /** The question of the live hold, for a re-ask after silence (#2837). Null when no hold is live. */
    fun heldQuestion(): String? = if (pending == null || lapsed()) null else pendingQuestion

    /** The id of the hold last asked aloud or on screen. An answer passes it to [takeConfirmed] (M-b). */
    fun askedHoldId(): Int = askedHoldId

    /** True when a live hold waits in [conversationId]. Unlike [pendingCall] it never clears a hold. */
    fun isHeldIn(conversationId: String?): Boolean = conversationId != null && liveHoldConversation() == conversationId

    /** The conversation a live hold waits in, or null (none, lapsed, or not yet adopted by a chat). */
    fun liveHoldConversation(): String? {
        if (pending == null || lapsed()) return null
        return pendingScope?.takeIf { it != HANDOFF_SCOPE }
    }

    /** True when a voice quick action handed over a live hold for a chat turn with [text] (see [adoptHandoff]). */
    fun handoffWaitingFor(text: String): Boolean =
        pending != null && pendingScope == HANDOFF_SCOPE && !lapsed() && normalise(text) == handoffQuery?.let(::normalise)

    /**
     * A chat turn adopts the hold a voice quick action handed over (#2673): only the turn whose [text] is the quick
     * action's own, while it has not lapsed. The hold moves to [conversationId] and its 45 s restart now, when the
     * question is asked. Returns the question to show and speak, or null.
     */
    fun adoptHandoff(conversationId: String, text: String): String? {
        if (pending == null || pendingScope != HANDOFF_SCOPE) return null
        if (lapsed()) {
            clearHold()
            return null
        }
        if (normalise(text) != handoffQuery?.let(::normalise)) return null
        pendingScope = conversationId
        pendingSince = clock()
        activeHoldId = holdSeq.incrementAndGet()
        askedHoldId = activeHoldId
        handoffQuery = null
        turnScope = conversationId
        turnHeldHigh = true
        turnHold = pendingQuestion
        JandalEvents.record("lock_gate", "handoff_adopted")
        return pendingQuestion
    }

    /**
     * Drops the waiting action. Returns true only when it was still live (not lapsed). A lapsed hold is cleared without
     * counting as a cancel.
     */
    fun cancelPending(): Boolean {
        val live = pending != null && !lapsed()
        // A lapsed hold is closed too, so a yes or no after it is still answered without the model (#2837).
        if (pending != null) closeHold() else clearHold()
        return live
    }

    /**
     * #2837: the id of the hold in [conversationId] that lapsed or was cancelled without an answer, or 0. A hold that
     * lapsed but is still in memory counts, so no timer has to fire first.
     */
    fun closedHoldIdIn(conversationId: String?): Int {
        if (conversationId == null) return 0
        if (pending != null && pendingScope == conversationId && lapsed()) return activeHoldId
        return if (closedScope == conversationId) closedId else 0
    }

    /**
     * #2837: a message that is not a yes or no ends the closed window of [conversationId] only. Another conversation's
     * record is left alone, and so is a live hold.
     */
    fun clearClosedHold(conversationId: String?) {
        if (conversationId == null) return
        if (closedScope == conversationId) {
            closedScope = null
            closedId = 0
        }
        if (pending != null && pendingScope == conversationId && lapsed()) clearHold()
    }

    /**
     * Opens the mic once for the answer to a held question while the phone is locked, through the lock-screen voice
     * overlay. False when it could not open; the hold then waits for an answer in chat until it lapses.
     */
    fun requestAnswerMic(): Boolean {
        val opened = runCatching { answerMic() }.getOrDefault(false)
        JandalEvents.record("lock_gate", "answer_mic", "opened" to opened)
        return opened
    }

    /**
     * The answer mic heard nothing (silence, or the overlay was closed): silence means no. Cancels a live hold and tells
     * its chat, which says "Okay, I won't do that.". True when a live hold was cancelled.
     */
    fun answerNotHeard(overlaySpeaksCancel: Boolean = false): Boolean {
        val conversation = liveHoldConversation() ?: return false
        closeHold()
        JandalEvents.record("lock_gate", "answer_unheard")
        unheard.tryEmit(UnheardAnswer(conversation, overlaySpeaksCancel))
        return true
    }

    /** #2673 (M4): milliseconds left of the held action's 45 s, never negative. */
    fun remainingHoldMs(): Long = (PENDING_MS - (clock() - pendingSince)).coerceAtLeast(0L)

    /**
     * #2673 (M4): the 45 s ran out with nobody answering (no answer mic opened). Cancels the hold still waiting in
     * [conversationId]. True when it was waiting, so the chat says the cancel text. A hold answered first is gone: false.
     */
    fun cancelWaitingIn(conversationId: String?, holdId: Int): Boolean {
        if (conversationId == null || pending == null || pendingScope != conversationId) return false
        // #2682 round 7 (M-a): a lapse timer cancels only the hold it was set for, never a later hold in the same chat.
        if (holdId != activeHoldId) return false
        closeHold()
        JandalEvents.record("lock_gate", "answer_lapsed")
        return true
    }

    private fun lapsed(): Boolean = clock() - pendingSince > PENDING_MS

    private fun clearHold() {
        pending = null
        pendingQuestion = null
        handoffQuery = null
    }

    /** Drops the live hold and records it as closed without an answer, for [closedHoldIdIn]. */
    private fun closeHold() {
        val scope = pendingScope
        if (pending != null && scope != null && scope != HANDOFF_SCOPE) {
            closedScope = scope
            closedId = activeHoldId
        }
        clearHold()
    }

    private fun normalise(text: String): String = text.trim().lowercase()

    /**
     * The waiting action when [text] is a yes in [conversationId]. It runs only when [askedId] is the hold that is still
     * live, so a yes confirms the question that was put to the user (M-b). It is cleared either way.
     */
    fun takeConfirmed(text: String, conversationId: String?, askedId: Int): SkillCall? {
        val call = pendingCall(conversationId) ?: return null
        val isAsked = askedId != 0 && askedId == activeHoldId && askedId == askedHoldId
        clearHold()
        return if (isAsked && LockedActionPolicy.isYes(text)) call.copy(route = IntentRoute.CONFIRMATION) else null
    }

    /** The name the policy judges: the intent of a `run_intent` call, else the skill's own name. */
    fun intentNameOf(call: SkillCall): String? =
        if (call.skillName == RUN_INTENT) {
            call.arguments["intent_name"]?.let { KernelAIToolSet.resolveRunIntentName(it) }
        } else {
            call.skillName
        }

    /** The risk the gate judges. An unknown intent is HIGH; a `run_js` skill is LOW only when it is bundled. */
    private fun riskOf(call: SkillCall, intent: String?): IntentRiskLevel = when {
        intent == null -> IntentRiskLevel.HIGH
        intent == "run_js" && call.arguments["skill_name"] !in LockedActionPolicy.BUNDLED_JS_SKILLS -> IntentRiskLevel.HIGH
        else -> registry.riskLevel(intent)
    }

    /**
     * Null when the call may run. Otherwise the refusal, or the question that holds it until a yes. A voice quick action
     * passes [voiceHandoffQuery] (its own text): a HIGH call it makes is then held for the chat it hands over to, which
     * asks the question and takes the spoken answer (see [adoptHandoff]). Other callers outside chat get [LockedActionReplies.OPEN_CHAT].
     */
    /** Every did-you-mean key: a model call never carries one, so the gate strips them before it holds the call (r3 item 10). */
    private val CHOICE_KEYS = setOf(CONTACT_CHOICE_ID, CONTACT_CHOICE_NAME, CONTACT_CHOICE_NUMBER, CONTACT_CHOICE_CONFIRM, CONTACT_CHOICE_REFUSED)

    fun check(
        incoming: SkillCall,
        outsideChat: Boolean = false,
        voiceHandoffQuery: String? = null,
        /** The lock state the caller read once (review r2 H2). Null reads the device now. */
        lockedNowOverride: Boolean? = null,
    ): SkillResult? {
        // Review r2 H6: a model call never carries a did-you-mean choice; only our own question sets one, so these are
        // stripped before the gate holds the call, paired or not.
        val call = if (incoming.route == IntentRoute.LLM_TOOL) {
            incoming.copy(arguments = incoming.arguments - CHOICE_KEYS)
        } else {
            incoming
        }
        val intent = intentNameOf(call)
        val risk = riskOf(call, intent)
        val locked = lockedNowOverride ?: lockedNow()
        val raw = LockedActionPolicy.decide(
            intentName = intent,
            risk = risk,
            locked = locked,
            optIn = optInNow(),
            confirmed = call.route == IntentRoute.CONFIRMATION,
        )
        // A second HIGH action in one turn, or while a hold is still live, is refused, not held: the user answers the
        // first one before the next. A refused call never overwrites the waiting one (M-b).
        val liveHold = pending != null && !lapsed()
        val decision = if (!outsideChat && raw == LockedActionDecision.AskByVoice && (turnHeldHigh || liveHold)) {
            LockedActionDecision.Refuse(LockedActionPolicy.ONE_AT_A_TIME)
        } else {
            raw
        }
        val name = when (decision) {
            is LockedActionDecision.Run -> "run"
            is LockedActionDecision.AskByVoice -> "ask_by_voice"
            is LockedActionDecision.Refuse -> "refuse"
        }
        // Intent name and decision only: the phrase and the arguments are never logged.
        JandalEvents.record("lock_gate", intent ?: "unknown", "decision" to name, "risk" to risk.name, "locked" to locked)
        return when (decision) {
            is LockedActionDecision.Run -> null
            is LockedActionDecision.AskByVoice -> {
                // A model-route call never names a contact, and a choice id without its name is no choice (#2980, review r1 H6).
                val pairedChoice = call.arguments[CONTACT_CHOICE_ID] != null && call.arguments[CONTACT_CHOICE_NAME] != null
                val questionArgs = if (call.route == IntentRoute.LLM_TOOL || !pairedChoice) {
                    call.arguments - CHOICE_KEYS
                } else {
                    call.arguments
                }
                val question = LockedActionPolicy.questionFor(intent ?: call.skillName, questionArgs)
                if (outsideChat && voiceHandoffQuery != null) {
                    // A voice quick action: held for the chat it hands over to. It replaces any older hold.
                    clearHold()
                    pending = call
                    pendingQuestion = question
                    pendingSince = clock()
                    activeHoldId = holdSeq.incrementAndGet()
                    pendingScope = HANDOFF_SCOPE
                    handoffQuery = voiceHandoffQuery
                    return SkillResult.Failure(call.skillName, question, technicalDetail = HANDOFF_DETAIL)
                }
                if (outsideChat) {
                    // No chat to answer in: say so and hold nothing. An earlier chat hold must not survive to a later yes (M1).
                    cancelPending()
                    return SkillResult.Failure(call.skillName, LockedActionReplies.OPEN_CHAT, technicalDetail = "locked_voice_yes")
                }
                closedScope = null
                closedId = 0
                pending = call
                pendingQuestion = question
                pendingSince = clock()
                activeHoldId = holdSeq.incrementAndGet()
                askedHoldId = activeHoldId
                pendingScope = turnScope
                turnHeldHigh = true
                turnHold = question
                SkillResult.Failure(
                    skillName = call.skillName,
                    error = question,
                    technicalDetail = "locked_voice_yes",
                )
            }
            is LockedActionDecision.Refuse -> {
                // A second HIGH keeps the first question on screen and adds the one-at-a-time note (#2673).
                if (!outsideChat) {
                    val firstQuestion = turnHold
                    turnHold = if (decision.message == LockedActionPolicy.ONE_AT_A_TIME && firstQuestion != null) {
                        "$firstQuestion ${LockedActionPolicy.ONE_AT_A_TIME}"
                    } else {
                        decision.message
                    }
                }
                onBlocked()
                SkillResult.Failure(
                    skillName = call.skillName,
                    error = decision.message,
                    technicalDetail = REFUSED_DETAIL,
                )
            }
        }
    }

    /** How long a held HIGH action waits for a yes. Past this it lapses: a late "yes" never runs it. */
    const val PENDING_MS = 45_000L

    /**
     * #2700/#2837: the least hold time left for a silence re-ask on the lock-screen answer mic. The overlay's native
     * silence budget is 10 s, so the re-ask prompt plus a full listening window fits in this.
     */
    const val REASK_MIN_HOLD_MS = 15_000L

    /**
     * #2837: the least hold time left for a silence re-ask on the chat mic. The re-ask prompt, the delay before the mic
     * reopens, and a full 15 s Sherpa capture window must all land before the hold lapses (about 25 s).
     */
    const val CHAT_REASK_MIN_HOLD_MS = 25_000L

    /** technicalDetail of a HIGH call a voice quick action handed to chat for its spoken yes. */
    const val HANDOFF_DETAIL = "locked_handoff"

    /** technicalDetail of a HIGH call the gate refused with the opt-in off. The refusal fails that call with its unlock line. */
    const val REFUSED_DETAIL = "locked_refused"

    private const val RUN_INTENT = "run_intent"

    /** Scope of a hold a quick action handed to chat, before a chat adopts it. Never a conversation id. */
    private const val HANDOFF_SCOPE = "\u0000quick_action_handoff"
}

/** Replies for a held or cancelled locked action. Plain words, like the other skill replies. */
object LockedActionReplies {
    const val CANCELLED = "Okay, I won't do that."
    const val FAILED = "Sorry, I couldn't do that."
    const val OPEN_CHAT = "Open Jandal chat to confirm that."
    /** A yes after the held question lapsed or was cancelled (#2837): nothing ran, so the reply says so. */
    const val LAPSED = "That request timed out, so I didn't do it. Ask me again."
}
