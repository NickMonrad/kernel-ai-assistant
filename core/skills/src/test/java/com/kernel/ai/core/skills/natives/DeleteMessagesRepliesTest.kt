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
                "My replies about this forget go too. This can't be undone. Yes or no?",
            ForgetMemoryReplies.deleteQuestion(listOf(false to long, true to "Got it, 4417."), spoken = false),
        )
        assertEquals(
            "Delete this message from your chats?\nYou: \"$long\"\nMy replies about this forget go too. This can't be undone. Yes or no?",
            ForgetMemoryReplies.deleteQuestion(listOf(false to long), spoken = false),
        )
    }

    @Test
    fun `the spoken question is short and says how many more are on the screen`() {
        val spoken = ForgetMemoryReplies.deleteQuestion(listOf(false to long) + List(4) { true to "Got it." }, spoken = true)
        assertTrue(spoken.startsWith("Delete these 5 messages from your chats? 1. You: \"My locker code"), spoken)
        assertTrue("2 more on the screen. My replies" in spoken && "This can't be undone." in spoken, spoken)
        assertFalse("buy milk" in spoken || "\n" in spoken, spoken)
    }

    @Test
    fun `the offer is one line, only when messages were found, and shows the button`() {
        assertEquals("", ForgetMemoryReplies.canDelete(0))
        assertEquals(" To remove it from the chat too, say \"delete that message\" next.", ForgetMemoryReplies.canDelete(1))
        assertTrue(ForgetMemoryReplies.offersDelete("Forgotten." + ForgetMemoryReplies.canDelete(3)))
        // Fewer than were hidden: it says so, and a hidden message that only shares words is not offered.
        assertEquals("", ForgetMemoryReplies.canDelete(0, of = 13))
        assertEquals(
            " 2 of the messages say it outright. To remove them from the chat too, say \"delete those messages\" next.", ForgetMemoryReplies.canDelete(2, of = 15),
        )
        assertTrue(ForgetMemoryReplies.offersDelete(ForgetMemoryReplies.canDelete(1, of = 15)))
        assertFalse(ForgetMemoryReplies.offersDelete("Forgotten." + ForgetMemoryReplies.CAN_UNDO))
        listOf("delete that message", "delete those messages").forEach { assertTrue(ForgetUndoWords.isDeleteMessages(it)) }
    }

    @Test
    fun `the reply says what is gone, what can come back, and that a chat's name may still tell it`() {
        assertEquals(
            "Okay, I deleted 2 messages and my replies about forgetting them. You can still say \"undo the forget\" soon to bring back the rest.",
            ForgetMemoryReplies.messagesDeleted(DeletedMessages(2, canUndo = true, untitledChats = emptySet(), hasTitleLeft = false)),
        )
        assertEquals(
            "Okay, I deleted 1 message and my replies about forgetting it. A chat's title may still mention it. You can rename or delete that chat.",
            ForgetMemoryReplies.messagesDeleted(DeletedMessages(1, canUndo = false, untitledChats = emptySet(), hasTitleLeft = true)),
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "yes", "Yes.", "yeah", "yep", "sure", "ok", "Yes please", "yes, delete them", "yes, delete it", "yes delete those messages", "Yes. Delete them.",
            "yes please delete them", "yeah, delete those messages please", "yes, do it", "yes go ahead",
        ],
    )
    fun `a plain yes, or a yes and the words, deletes`(text: String) {
        assertTrue(ForgetMemoryReplies.isYesToDelete(text))
        assertFalse(ForgetMemoryReplies.isNoToDelete(text))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "no", "No.", "nope", "nah", "no thanks", "no thank you", "no, delete it", "no, delete those messages", "No delete them", "no wait, delete them",
            "yes no", "yes, actually no", "yes. No.", "yes, no, keep them", "delete them, no", "oh no, delete it", "sure, no", "yeah nah", "ok no",
            "keep them", "keep it", "leave them", "leave it", "wait", "wait, delete them", "wait, yes", "hold on", "don't", "don't delete them", "do not delete them",
            "dont delete those messages", "never mind", "forget it", "cancel", "stop", "none of them",
            "yes, forget it", "yes forget that", "yes, forget them", "yes?", "Sure?", "OK?", "yes, delete them?", "delete them?", "delete it", "delete them",
            "delete those messages", "delete that message", "please delete them", "remove them", "actually, delete those messages", "oops, delete it", "sorry, delete them",
            "oh, delete them", "yes, wait, delete them", "yes, sorry, delete it", "yes but keep the second one", "yes, but not the first", "yes, delete the first one",
            "yes, delete my alarms", "yes, delete them and set a timer", "yes, the first one", "the first one", "all of them", "both", "maybe", "undo", "undo that",
            "yes set a timer", "set a timer for 5 minutes", "what did I say", "are you sure", "go on then maybe", "yes and no", "yes what time is it", "why", "",
        ],
    )
    fun `anything else keeps the messages`(text: String) = assertFalse(ForgetMemoryReplies.isYesToDelete(text), text)

    @Test
    fun `a no is told from an answer that is close to a yes`() {
        listOf(
            "no", "nope", "nah", "no thanks", "no, delete it", "no, delete those messages", "yes, actually no", "wait", "wait, delete them", "don't", "Don't delete them",
            "do not delete the messages", "keep them", "leave them", "leave them in the chat", "no, keep it please", "not now", "forget it", "never mind",
        ).forEach { assertTrue(ForgetMemoryReplies.isNoToDelete(it), it) }
        // A message with something else in it is not an answer. It drops the question and is handled like any other.
        listOf(
            "set a timer for 5 minutes, no rush", "leave a note for Sam", "don't let me forget to call Mum at 5", "what does no mean", "no, set a timer for 5 minutes",
            "no, the vet is on Friday", "keep the lights on", "wait for my timer", "don't turn on the torch", "no worries, what's the weather", "is there no milk on the list",
            "remember that I have no allergies", "call 111", "no, call 111", "leave me a message from Sam", "do I have no alarms",
        ).forEach { assertFalse(ForgetMemoryReplies.isNoToDelete(it) || ForgetMemoryReplies.isYesToDelete(it) || ForgetMemoryReplies.isUnsureToDelete(it), it) }
        listOf("yes?", "sure?", "OK?", "delete it", "delete those messages", "oops, delete it", "yes, delete them?").forEach {
            assertTrue(ForgetMemoryReplies.isUnsureToDelete(it) && !ForgetMemoryReplies.isNoToDelete(it), it)
        }
        listOf("yes but keep the second one", "yes, forget it", "set a timer for 5 minutes", "undo").forEach {
            assertFalse(ForgetMemoryReplies.isUnsureToDelete(it) || ForgetMemoryReplies.isNoToDelete(it), it)
        }
    }
}
