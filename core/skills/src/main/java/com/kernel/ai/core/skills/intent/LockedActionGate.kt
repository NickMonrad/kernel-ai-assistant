package com.kernel.ai.core.skills.intent

import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.KernelAIToolSet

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
     * Reads that give out personal data: calendar, memories, saved dates and notes. Gated like HIGH for speech.
     * Notes are a personal read here: owner to confirm (see the PR body).
     */
    val PERSONAL_READS: Set<String> = setOf(
        "read_calendar_events",
        "list_notes",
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

    /** The spoken question for a HIGH action, e.g. "Call Mum? Say yes to call." */
    fun questionFor(intentName: String, arguments: Map<String, String>): String {
        val who = arguments["contact"]?.trim()?.takeIf { it.isNotEmpty() }
        return when (intentName) {
            "make_call" -> "Call ${who ?: "that person"}? Say yes to call."
            "send_sms" -> "Text ${who ?: "that person"}? Say yes to send it."
            "send_email" -> "Email ${who ?: "that person"}? Say yes to send it."
            "remove_important_date" -> "Remove that important date? Say yes to remove it."
            "remove_from_list" -> "Remove that item from your list? Say yes to remove it."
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
 * A held HIGH action belongs to one conversation: [beginTurn] names the conversation of each chat turn, and only a
 * yes in that conversation, while the phone is still locked, runs it. Any other reply, an unlock, or a lapse clears it.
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
    private val registry by lazy { IntentContractRegistry() }

    /** Milliseconds now. Tests replace it to check the lapse rule. */
    @Volatile internal var clock: () -> Long = { System.currentTimeMillis() }

    /** Wires the device state. [locked] is true for screen-off or keyguard-locked; [optIn] is the saved setting. */
    fun install(locked: () -> Boolean, optIn: () -> Boolean, blockedWhileLocked: () -> Unit = {}) {
        lockedNow = locked
        optInNow = optIn
        onBlocked = blockedWhileLocked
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
     * The held action when it can still be confirmed in [conversationId]: same conversation, phone still locked, not
     * lapsed. Anything else clears it and returns null. The live check is the only way to read it.
     */
    fun pendingCall(conversationId: String?): SkillCall? {
        val held = pending ?: return null
        val live = conversationId != null &&
            conversationId == pendingScope &&
            lockedNow() &&
            clock() - pendingSince <= PENDING_MS
        if (!live) {
            pending = null
            return null
        }
        return held
    }

    /**
     * True when a hold in [conversationId] is still waiting and has not lapsed, whether or not the phone is locked now. A clear
     * no only cancels it and runs nothing, so it needs no lock (#2673). A yes still needs [pendingCall].
     */
    fun hasLiveHoldForNo(conversationId: String?): Boolean {
        val live = pending != null && conversationId != null && conversationId == pendingScope &&
            clock() - pendingSince <= PENDING_MS
        if (!live) pending = null
        return live
    }

    /**
     * Drops the waiting action. Returns true only when it was still live (not lapsed and confirmable). A lapsed or
     * unlocked hold is cleared without counting as a cancel.
     */
    fun cancelPending(): Boolean {
        val live = pendingCall(pendingScope) != null
        pending = null
        return live
    }

    /** The waiting action when [text] is a yes in [conversationId]. It is cleared either way. */
    fun takeConfirmed(text: String, conversationId: String?): SkillCall? {
        val call = pendingCall(conversationId) ?: return null
        pending = null
        return if (LockedActionPolicy.isYes(text)) call.copy(route = IntentRoute.CONFIRMATION) else null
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

    /** Null when the call may run. Otherwise the refusal, or the question that holds it until a yes. */
    fun check(call: SkillCall, outsideChat: Boolean = false): SkillResult? {
        val intent = intentNameOf(call)
        val risk = riskOf(call, intent)
        val locked = lockedNow()
        val raw = LockedActionPolicy.decide(
            intentName = intent,
            risk = risk,
            locked = locked,
            optIn = optInNow(),
            confirmed = call.route == IntentRoute.CONFIRMATION,
        )
        // A second HIGH action in one turn is refused, not held: the user answers the first one before the next.
        val decision = if (!outsideChat && raw == LockedActionDecision.AskByVoice && turnHeldHigh) {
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
                if (outsideChat) {
                    // No chat to answer in: say so and hold nothing. An earlier chat hold must not survive to a later yes (M1).
                    cancelPending()
                    return SkillResult.Failure(call.skillName, LockedActionReplies.OPEN_CHAT, technicalDetail = "locked_voice_yes")
                }
                val question = LockedActionPolicy.questionFor(intent ?: call.skillName, call.arguments)
                pending = call
                pendingSince = clock()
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
                    technicalDetail = "locked_refused",
                )
            }
        }
    }

    /**
     * For a caller outside chat (Actions tab, widget). It cannot take a spoken yes, so a hold it receives is cancelled
     * at once and the user is pointed at chat. Nothing waits for a later chat turn.
     */

    /** How long a held HIGH action waits for a yes. Past this it lapses: a late "yes" never runs it. */
    const val PENDING_MS = 45_000L

    private const val RUN_INTENT = "run_intent"
}

/** Replies for a held or cancelled locked action. Plain words, like the other skill replies. */
object LockedActionReplies {
    const val CANCELLED = "Okay, I won't do that."
    const val FAILED = "Sorry, I couldn't do that."
    const val OPEN_CHAT = "Open Jandal chat to confirm that."
}
