package com.kernel.ai.core.memory.usecase

import com.kernel.ai.core.memory.entity.MessageEntity
import org.json.JSONObject

/**
 * Decides which user turns may feed episodic distillation (#2922).
 *
 * A user turn is left out when the reply the chat stored for it is either:
 * - a forget-flow answer (`forget_memory`: the request and its question; `confirm_forget_memory`: a yes, a choice or a
 *   keep). The turn names a memory to delete or keep. It never states a fact, so distilling it gives a false memory such
 *   as "their dog is not named Biscuit";
 * - a failed skill call (`isSuccess` false): the action was refused or did not happen, so the request is not a memory.
 *
 * The rule reads only the tool call already stored with the reply (skill name and success in `toolCallJson`). It does not
 * read the words of the turn. A turn with no stored reply is kept, and so is every other turn, so an unrelated fact
 * in the same chat is still distilled.
 */
internal object DistillationTurnFilter {
    /** Skills whose replies answer a forget request, its yes or choice, or a keep (#2581, #2584). */
    private val FORGET_SKILLS = setOf("forget_memory", "confirm_forget_memory")

    /** The user turns of [messages] (in their stored order) that may feed distillation. */
    fun distillableUserTurns(messages: List<MessageEntity>): List<MessageEntity> =
        messages.filterIndexed { index, message ->
            message.role == "user" && !answersForgetOrRefusedAction(messages.getOrNull(index + 1))
        }

    /** True when [reply] is the chat's answer to the turn before it, and that answer is a forget or a refused action. */
    private fun answersForgetOrRefusedAction(reply: MessageEntity?): Boolean {
        if (reply == null || reply.role != "assistant") return false
        val json = reply.toolCallJson ?: return false
        val call = runCatching { JSONObject(json) }.getOrNull() ?: return false
        val skillName = call.optString("skillName")
        if (skillName.isEmpty()) return false
        return skillName in FORGET_SKILLS || !call.optBoolean("isSuccess", true)
    }
}
