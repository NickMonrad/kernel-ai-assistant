package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.DeletedMessages
import com.kernel.ai.core.skills.ForgetUndoWords
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** #2939: the words and the texts of the offer to delete the chat messages after a forget. */
class DeleteMessagesRepliesTest {
    private val long = "My locker code is 4417 and I need to book the vet for Biscuit on Friday, and then buy milk on the way home."

    @ParameterizedTest
    @ValueSource(
        strings = [
            "delete those messages", "Delete that message.", "delete the messages too", "yes, delete those messages please", "remove them from the chat",
            "get rid of those messages", "delete them", "Actually, delete those messages", "can you delete those messages", "delete the chat messages from my chats as well",
        ],
    )
    fun `words that ask for the question`(text: String) = assertTrue(ForgetUndoWords.isDeleteMessages(text))

    @ParameterizedTest
    @ValueSource(
        strings = [
            "delete my alarms", "delete the message to Sam", "delete the last message", "don't delete those messages", "delete those messages and set a timer",
            "did you delete those messages", "delete my chats", "delete all messages", "yes", "undo", "delete the shopping list", "how do I delete messages",
        ],
    )
    fun `words that mean something else`(text: String) = assertFalse(ForgetUndoWords.isDeleteMessages(text))

    @Test
    fun `the question shows every message in full, says whose it is, and that it can't be undone`() {
        assertEquals(
            "Delete these 2 messages from your chats?\n1. You: \"$long\"\n2. Jandal: \"Got it, 4417.\"\n" +
                "What we just said about forgetting them goes too. This can't be undone. Yes or no?",
            ForgetMemoryReplies.deleteQuestion(listOf(false to long, true to "Got it, 4417."), spoken = false),
        )
        assertEquals(
            "Delete this message from your chats?\nYou: \"$long\"\nWhat we just said about forgetting it goes too. This can't be undone. Yes or no?",
            ForgetMemoryReplies.deleteQuestion(listOf(false to long), spoken = false),
        )
    }

    @Test
    fun `the spoken question is short and says how many more are on the screen`() {
        val spoken = ForgetMemoryReplies.deleteQuestion(listOf(false to long) + List(4) { true to "Got it." }, spoken = true)
        assertTrue(spoken.startsWith("Delete these 5 messages from your chats? 1. You: \"My locker code"), spoken)
        assertTrue("2 more on the screen. What we just said" in spoken && "This can't be undone." in spoken, spoken)
        assertFalse("buy milk" in spoken || "\n" in spoken, spoken)
    }

    @Test
    fun `the offer is one line, only when messages were found, and shows the button`() {
        assertEquals("", ForgetMemoryReplies.canDelete(0))
        assertEquals(" To remove it from the chat too, say \"delete that message\" next.", ForgetMemoryReplies.canDelete(1))
        assertTrue(ForgetMemoryReplies.offersDelete("Forgotten." + ForgetMemoryReplies.canDelete(3)))
        assertFalse(ForgetMemoryReplies.offersDelete("Forgotten." + ForgetMemoryReplies.CAN_UNDO))
        listOf("delete that message", "delete those messages").forEach { assertTrue(ForgetUndoWords.isDeleteMessages(it)) }
    }

    @Test
    fun `the reply says what is gone, what can come back, and that a chat's name may still tell it`() {
        assertEquals(
            "Okay, I deleted 2 messages and what we said about forgetting them. You can still say \"undo the forget\" soon to bring back the rest.",
            ForgetMemoryReplies.messagesDeleted(DeletedMessages(2, canUndo = true, untitledChats = emptySet(), mayBeInTitle = false)),
        )
        assertEquals(
            "Okay, I deleted 1 message and what we said about forgetting it. A chat's title may still mention it. You can rename or delete that chat.",
            ForgetMemoryReplies.messagesDeleted(DeletedMessages(1, canUndo = false, untitledChats = emptySet(), mayBeInTitle = true)),
        )
    }

    @Test
    fun `only a plain yes deletes`() {
        listOf("yes", "Yes please", "yes, delete them", "sure", "yes delete those messages").forEach { assertTrue(ForgetMemoryReplies.isYesToDelete(it), it) }
        listOf("yes, forget it", "forget it", "yes but keep the second one", "yes set a timer", "the first one", "no", "maybe", "all of them", "undo").forEach {
            assertFalse(ForgetMemoryReplies.isYesToDelete(it), it)
        }
        listOf("no", "no thanks", "keep them", "forget it", "never mind").forEach { assertTrue(ForgetMemoryReplies.isNoToDelete(it), it) }
    }
}
