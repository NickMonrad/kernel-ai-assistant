package com.kernel.ai.core.memory.usecase

import com.kernel.ai.core.memory.entity.MessageEntity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #2922: forget-flow and refused-action turns never reach distillation; every other user turn does. */
class DistillationTurnFilterTest {

    private fun user(id: String, content: String, at: Long) =
        MessageEntity(id = id, conversationId = "c", role = "user", content = content, thinkingText = null, timestamp = at)

    private fun assistant(id: String, content: String, at: Long, skillName: String? = null, isSuccess: Boolean = true) =
        MessageEntity(
            id = id,
            conversationId = "c",
            role = "assistant",
            content = content,
            thinkingText = null,
            timestamp = at,
            toolCallJson = skillName?.let {
                """{"skillName":"$it","requestJson":"{}","resultText":"$content","isSuccess":$isSuccess}"""
            },
        )

    private fun distillable(vararg messages: MessageEntity): List<String> =
        DistillationTurnFilter.distillableUserTurns(messages.toList()).map { it.id }

    @Test
    fun `a forget request is not distilled`() {
        val result = distillable(
            user("u1", "Forget that my dog is called Biscuit", 1),
            assistant("a1", "Forget Biscuit? Say yes to delete it.", 2, "forget_memory"),
        )
        assertEquals(emptyList<String>(), result)
    }

    @Test
    fun `a yes confirming a forget is not distilled`() {
        val result = distillable(
            user("u1", "Forget that my dog is called Biscuit", 1),
            assistant("a1", "Forget Biscuit? Say yes to delete it.", 2, "forget_memory"),
            user("u2", "yes", 3),
            assistant("a2", "Deleted the memory.", 4, "confirm_forget_memory"),
        )
        assertEquals(emptyList<String>(), result)
    }

    @Test
    fun `a no that keeps a memory is not distilled`() {
        val result = distillable(
            user("u1", "Forget that my dog is called Biscuit", 1),
            assistant("a1", "Forget Biscuit? Say yes to delete it.", 2, "forget_memory"),
            user("u2", "no, keep it", 3),
            assistant("a2", "Okay, I'll keep it.", 4, "confirm_forget_memory"),
        )
        assertEquals(emptyList<String>(), result)
    }

    @Test
    fun `a refused action is not distilled`() {
        val result = distillable(
            user("u1", "Remind me to walk the dog tomorrow at 7", 1),
            assistant("a1", "I couldn't set that reminder.", 2, "add_reminder", isSuccess = false),
        )
        assertEquals(emptyList<String>(), result)
    }

    @Test
    fun `an unrelated fact in the same chat as a forget is still distilled`() {
        val result = distillable(
            user("u1", "Forget that my dog is called Biscuit", 1),
            assistant("a1", "Forget Biscuit? Say yes to delete it.", 2, "forget_memory"),
            user("u2", "I'm allergic to nuts", 3),
            assistant("a2", "Noted.", 4),
        )
        assertEquals(listOf("u2"), result)
    }

    @Test
    fun `a real negative fact is still distilled`() {
        val result = distillable(
            user("u1", "I'm not allergic to nuts", 1),
            assistant("a1", "Got it.", 2),
        )
        assertEquals(listOf("u1"), result)
    }

    @Test
    fun `a tool-backed reply that succeeded keeps its user turn`() {
        val result = distillable(
            user("u1", "Tell me about Lima", 1),
            assistant("a1", "Lima is the capital of Peru.", 2, "query_wikipedia"),
        )
        assertEquals(listOf("u1"), result)
    }

    @Test
    fun `a user turn with no reply is kept`() {
        val result = distillable(user("u1", "My sister lives in Nelson", 1))
        assertEquals(listOf("u1"), result)
    }
}
