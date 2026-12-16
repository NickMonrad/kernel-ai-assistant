package com.kernel.ai.core.skills.intent

import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.KernelAIToolSet

/** What the lock-screen gate does with one action (#2673). */
sealed interface LockedActionDecision {
    /** Runs. [readBack] is true for a MEDIUM save: the saved result is spoken back. */
    data class Run(val readBack: Boolean = false) : LockedActionDecision

    /** A HIGH action on a locked phone with the opt-in on: nothing runs until the user says yes. */
    data object AskByVoice : LockedActionDecision

    /** Not run. [message] is the reply the user hears or reads. */
    data class Refuse(val message: String) : LockedActionDecision
}

/**
 * The pure rule (#2673). Unlocked, everything runs. Locked, personal reads need the opt-in; otherwise LOW runs,
 * MEDIUM runs with a read-back, and HIGH needs the opt-in plus a spoken yes ([confirmed]).
 */
object LockedActionPolicy {

    /** Reads that give out personal data (calendar, memories, lists, saved dates). Gated like HIGH for speech. */
    val PERSONAL_READS: Set<String> = setOf(
        "read_calendar_events",
        "list_notes",
        "list_important_dates",
        "get_list_items",
        "search_memory",
    )

    const val UNLOCK_TO_DO = "Unlock your phone to do that."
    const val UNLOCK_TO_HEAR = "Unlock your phone to hear that."

    fun decide(
        intentName: String?,
        risk: IntentRiskLevel,
        locked: Boolean,
        optIn: Boolean,
        confirmed: Boolean,
    ): LockedActionDecision {
        if (!locked) return LockedActionDecision.Run()
        if (intentName != null && intentName in PERSONAL_READS) {
            return if (optIn) LockedActionDecision.Run() else LockedActionDecision.Refuse(UNLOCK_TO_HEAR)
        }
        return when (risk) {
            IntentRiskLevel.LOW -> LockedActionDecision.Run()
            IntentRiskLevel.MEDIUM -> LockedActionDecision.Run(readBack = true)
            IntentRiskLevel.HIGH -> when {
                !optIn -> LockedActionDecision.Refuse(UNLOCK_TO_DO)
                confirmed -> LockedActionDecision.Run()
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
            "forget_memory", "confirm_forget_memory" -> "Forget that? Say yes to forget it."
            else -> "Say yes to go ahead."
        }
    }

    /** Words that count as a spoken yes. Deliberately narrow: "sure" and "please" alone do not confirm. */
    private val YES_WORDS = setOf("yes", "yeah", "yep", "yup", "yes please", "go ahead", "do it", "confirm")

    fun isYes(text: String): Boolean = text.trim().trimEnd('.', '!').lowercase() in YES_WORDS
}

/**
 * The single choke point before a skill runs (#2673). [SkillOutcomeEvents.execute] calls [check] for every route: the
 * router, the confirmation path, the widget and the model's tool calls. A refused or asked action never runs.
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
    private val registry by lazy { IntentContractRegistry() }

    /** Wires the device state. [locked] is true for screen-off or keyguard-locked; [optIn] is the saved setting. */
    fun install(locked: () -> Boolean, optIn: () -> Boolean, blockedWhileLocked: () -> Unit = {}) {
        lockedNow = locked
        optInNow = optIn
        onBlocked = blockedWhileLocked
    }

    /** The device state the gate sees: true when the phone is locked or the screen is off. */
    fun isLockedNow(): Boolean = lockedNow()

    /** The action waiting for a spoken yes, or null. It lapses after [PENDING_MS] with no answer. */
    fun pendingCall(): SkillCall? = pending?.takeIf { System.currentTimeMillis() - pendingSince <= PENDING_MS }

    /** Drops the waiting action (silence, a no, or anything else). Returns true when one was waiting. */
    fun cancelPending(): Boolean = pending.also { pending = null } != null

    /** The waiting action when [text] is a yes. It is cleared either way and returned as a confirmed call. */
    fun takeConfirmed(text: String): SkillCall? {
        val call = pendingCall()
        pending = null
        return if (call != null && LockedActionPolicy.isYes(text)) call.copy(route = IntentRoute.CONFIRMATION) else null
    }

    /** The name the policy judges: the intent of a `run_intent` call, else the skill's own name. */
    fun intentNameOf(call: SkillCall): String? =
        if (call.skillName == RUN_INTENT) {
            call.arguments["intent_name"]?.let { KernelAIToolSet.resolveRunIntentName(it) }
        } else {
            call.skillName
        }

    /** Null when the call may run. Otherwise the refusal, or the question that holds it until a yes. */
    fun check(call: SkillCall): SkillResult? {
        val intent = intentNameOf(call)
        val risk = if (intent == null) IntentRiskLevel.HIGH else registry.riskLevel(intent)
        val locked = lockedNow()
        val decision = LockedActionPolicy.decide(
            intentName = intent,
            risk = risk,
            locked = locked,
            optIn = optInNow(),
            confirmed = call.route == IntentRoute.CONFIRMATION,
        )
        val name = when (decision) {
            is LockedActionDecision.Run -> if (decision.readBack) "run_read_back" else "run"
            is LockedActionDecision.AskByVoice -> "ask_by_voice"
            is LockedActionDecision.Refuse -> "refuse"
        }
        // Intent name and decision only: the phrase and the arguments are never logged.
        JandalEvents.record("lock_gate", intent ?: "unknown", "decision" to name, "risk" to risk.name, "locked" to locked)
        return when (decision) {
            is LockedActionDecision.Run -> null
            is LockedActionDecision.AskByVoice -> {
                pending = call
                pendingSince = System.currentTimeMillis()
                SkillResult.Failure(
                    skillName = call.skillName,
                    error = LockedActionPolicy.questionFor(intent ?: call.skillName, call.arguments),
                    technicalDetail = "locked_voice_yes",
                )
            }
            is LockedActionDecision.Refuse -> run {
                onBlocked()
                SkillResult.Failure(
                    skillName = call.skillName,
                    error = decision.message,
                    technicalDetail = "locked_refused",
                )
            }
        }
    }

    /** How long a held HIGH action waits for a yes. Past this it lapses: a late "yes" never runs it. */
    const val PENDING_MS = 45_000L

    private const val RUN_INTENT = "run_intent"
}

/** Replies for a held or cancelled locked action. Plain words, like the other skill replies. */
object LockedActionReplies {
    const val CANCELLED = "Okay, I won't do that."
    const val FAILED = "Sorry, I couldn't do that."
}
