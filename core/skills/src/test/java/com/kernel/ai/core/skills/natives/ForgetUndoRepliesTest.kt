package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.repository.ForgetUndone
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/** #2960: the reply to an undo says what is back, and exactly what is not. On a locked phone it quotes nothing. */
class ForgetUndoRepliesTest {
    private val birthday = ForgetDate(1L, "Mum's birthday", "3 June", 6, 3)

    private fun done(
        memories: List<String> = listOf("My dog is called Biscuit"), summaries: Int = 0, lostSummaries: Int = 0, messages: Int = 0, lostMessages: Int = 0,
        profile: List<String> = emptyList(), isProfileLost: Boolean = false, replacement: String? = null,
    ) = ForgetUndone(memories, summaries, lostSummaries, messages, lostMessages, profile, isProfileLost, emptyList(), replacement)

    private fun reply(d: ForgetUndone, back: List<ForgetDate> = emptyList(), lost: List<ForgetDate> = emptyList(), shows: Boolean = true) =
        ForgetMemoryReplies.undone(d, back, lost, shows)

    @Test
    fun `what is back`() {
        assertEquals("Okay, I've brought back the memory \"My dog is called Biscuit\".", reply(done()))
        assertEquals(
            "Okay, I've brought back the memory \"My dog is called Biscuit\". I'll also use the chat message again.",
            reply(done(messages = 1)),
        )
        assertEquals(
            "Okay, I've brought back 2 memories, 1 chat summary and \"I have a dog\" in your profile. I'll also use the 3 chat messages again.",
            reply(done(memories = listOf("a", "b"), summaries = 1, messages = 3, profile = listOf("I have a dog."))),
        )
        assertEquals("Okay, I'll use the 2 chat messages again.", reply(done(memories = emptyList(), messages = 2)))
    }

    @Test
    fun `what is not back`() {
        assertEquals(
            "Okay, I've brought back the memory \"My dog is called Biscuit\". I couldn't bring back 1 chat summary and 2 chat messages, because the chat was deleted.",
            reply(done(lostSummaries = 1, lostMessages = 2)),
        )
        assertEquals(
            "Okay, I've brought back the memory \"My dog is called Biscuit\". I couldn't put \"I have a dog\" back in your profile, because it has changed since.",
            reply(done(profile = listOf("I have a dog."), isProfileLost = true)),
        )
        assertEquals(
            "I couldn't bring it back. I couldn't bring back 2 chat messages, because the chat was deleted.",
            reply(done(memories = emptyList(), lostMessages = 2)),
        )
        assertEquals(
            "Okay, I've brought back the memory \"My dog is called Biscuit\". \"My dog is called Rusk\" is still saved too.",
            reply(done(replacement = "My dog is called Rusk")),
        )
    }

    @Test
    fun `a locked phone hears no content`() {
        val all = done(messages = 1, profile = listOf("I have a dog."), isProfileLost = true, replacement = "My dog is called Rusk")
        for (said in listOf(reply(all, back = listOf(birthday), shows = false), reply(all, lost = listOf(birthday), shows = false))) {
            for (word in listOf("dog", "Biscuit", "Rusk", "Mum", "birthday", "June")) assertFalse(word in said, said)
        }
        assertEquals("Okay, I've brought back 1 memory.", reply(done(), shows = false))
    }
}
