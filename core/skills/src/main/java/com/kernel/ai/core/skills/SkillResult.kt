package com.kernel.ai.core.skills

import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.natives.UnknownIntentReplies
import com.kernel.ai.core.skills.slot.PendingSlotRequest

/**
 * Result returned by a [Skill] after execution.
 *
 * ## Choosing between [Success] and [DirectReply]
 *
 * | Variant | When to use | LLM invoked? |
 * |---------|-------------|--------------|
 * | [DirectReply] | Skill returns **structured or numeric data** (weather readings, search results, sensor values, lists). Output is already complete — LLM rephrasing risks corrupting numbers/units. | ❌ Shown verbatim |
 * | [Success] | Skill performs an **action** and the LLM should narrate the outcome naturally (e.g. toggle flashlight, set alarm, save memory). Conversational wrapping adds value. | ✅ Injected as system context |
 *
 * ### Example — why this matters
 * `GetWeatherSkill` originally returned [Success], which injected the formatted string
 * as `[System: ...]` context. The LLM then summarised it and corrupted `16.6°C` → `6.6°C`.
 * Switching to [DirectReply] fixed this by bypassing the LLM entirely.
 *
 * ### UI behaviour
 * Both [Success] and [DirectReply] display an intent chip in the chat UI via [ToolCallInfo].
 * [DirectReply] uses `appendAssistantMessageWithToolCall()` in `ChatViewModel`.
 */
sealed class SkillResult {
    /** Skill ran successfully. [content] is injected back into the conversation as system context
     *  so the LLM can produce a natural conversational wrapper around it.
     *
     *  [spokenSummary] is an optional concise phrase for TTS — voice surfaces should speak this
     *  instead of [content] when provided. Use it for skills that return structured data that
     *  reads awkwardly aloud (e.g. compact units, emojis, multi-line formatting). */
    data class Success(
        val content: String,
        val presentation: ToolPresentation? = null,
        val spokenSummary: String? = null,
        /** The words of the memory that was stored, in full. [content] shows only the start of a long one. */
        val savedText: String? = null,
    ) : SkillResult()
    /** Skill ran successfully and [content] should be shown to the user verbatim — the LLM is
     *  bypassed entirely. Use for skills that return structured data (e.g. weather readings,
     *  sensor values) where LLM rephrasing risks corrupting numbers or units.
     *
     *  [spokenSummary] is an optional concise phrase for TTS — voice surfaces should speak this
     *  instead of [content] when provided. Keeps the display text rich while the spoken version
     *  expands units and drops emojis/formatting that TTS would read literally. */
    data class DirectReply(
        val content: String,
        val presentation: ToolPresentation? = null,
        val spokenSummary: String? = null,
        /**
         * #3157: [content] says nothing is cancelled. Only a chat that can take an answer offers [CancelCountOffer.chatReply] instead, and
         * holds a yes to cancel all of them. Quick Actions and the widget show [content].
         */
        val cancelCountOffer: CancelCountOffer? = null,
    ) : SkillResult() {
        /** The question a chat that can take a yes shows, with the held cancel it runs (#3157). */
        data class CancelCountOffer(val chatReply: String)
    }
    /** Skill not found in registry. */
    data class UnknownSkill(val skillName: String) : SkillResult()
    /**
     * Skill found but execution failed. Fields:
     *
     * - [error] is the user-facing reply text. Quick-route branches, the model-path bubble and voice
     *   show it as-is. Only the text tool-call path (ChatViewModel.tryExecuteToolCall via
     *   failureChatReply, skipping send_email) prepends "I tried to do that but something went wrong:",
     *   and only when [technicalDetail] is null. Quick Actions (ActionsViewModel) prepends
     *   "Action failed:" under the same condition. Voice (VoiceCommandHandler) speaks [error] as-is.
     * - [fallThroughToModel] = true marks an internal miss. Chat (quick-route path), Quick Actions
     *   and voice hand the original request to the model and do NOT display [error]. Use it only
     *   when the model should answer instead. Several ChatViewModel failure branches do not read
     *   this flag yet; that gap is tracked in #1876.
     * - [technicalDetail] is the diagnostic (e.g. "Unknown intent: x"). It is sent to the model under the `detail` key. It is never shown in bubbles, cards or speech.
     *   Setting it also stops the prefixes above, so [error] is shown as written.
     * - [actions] are optional in-app recovery buttons for failures the user can fix inside the app
     *   (e.g. "Add in People & Contacts" for an unknown contact). Every action only opens an in-app
     *   screen; none performs a side effect. [error] always names the in-app next step, because
     *   surfaces that don't render buttons (chat text, model tool replies, voice) print only [error].
     * - [modelHint] is text written for the model (a missing parameter, a wrong skill name), so it can try again (#3178).
     *   Only the model reads it: [error] stays the reply for the user on every surface. Make one with [SkillResult.modelHint].
     *
     * A Failure with both [fallThroughToModel] and [technicalDetail] is handled as a fallthrough.
     */
    data class Failure(
        val skillName: String,
        val error: String,
        val fallThroughToModel: Boolean = false,
        val technicalDetail: String? = null,
        val actions: List<SettingsAction> = emptyList(),
        val modelHint: String? = null,
    ) : SkillResult() {
        /** What the model reads: the hint when there is one, else [error]. Never show this to the user. */
        val textForModel: String get() = modelHint ?: error
    }
    /** Skill output was malformed JSON or failed schema validation. */
    data class ParseError(val rawOutput: String, val reason: String) : SkillResult()
    /**
     * The skill paused to ask a slot question (#2789). [request] is the [PendingSlotRequest] to register with the
     * [com.kernel.ai.core.skills.slot.SlotFillerManager]; the caller shows [PendingSlotRequest.promptMessage] and the
     * user's next reply is resolved against it instead of routing to the model. Used when a removal finds several
     * candidates and asks which one.
     */
    data class SlotQuestion(val request: PendingSlotRequest) : SkillResult()
    /** Skill requires a device capability (e.g. CALL_PHONE permission) to proceed.
     *  [capabilityKey] identifies the blocked capability from [CapabilityRegistry].
     *  [skillName] is the original intent/skill name.
     *  [contextParams] carries resolved data (e.g. phone number) for retry or fallback. */
    data class CapabilityRequired(
        val capabilityKey: CapabilityKey,
        val skillName: String,
        val contextParams: Map<String, String> = emptyMap(),
    ) : SkillResult()

    companion object {
        /**
         * A failure whose text [hint] is for the model only (#3178): a missing or malformed parameter, a wrong skill or intent name.
         * Nothing ran. The user gets [UnknownIntentReplies.GENERIC_REPLY] when the model gives no answer of its own.
         */
        fun modelHint(skillName: String, hint: String): Failure =
            Failure(skillName, UnknownIntentReplies.GENERIC_REPLY, modelHint = hint)

        /** A failure from an exception (#3178). The user gets the general line; the caller logs what went wrong. */
        fun unexpected(skillName: String): Failure = Failure(skillName, UnknownIntentReplies.GENERIC_REPLY)
    }
}
