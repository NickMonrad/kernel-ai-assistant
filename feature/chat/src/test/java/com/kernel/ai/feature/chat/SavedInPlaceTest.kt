package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #2990. */
class SavedInPlaceTest {
    private fun replies(content: String) = mapOf(MatchedIntent("save_memory", mapOf("content" to content)) to "Saved: $content")

    @Test
    fun `two notes at once are each taken once, and other words take nothing away`() {
        SavedInPlace.put("one", replies("1"), now = 0)
        SavedInPlace.put("two ", replies("2"), now = 5)
        assertEquals(emptyMap<MatchedIntent, String>(), SavedInPlace.take("three", now = 6))
        assertEquals(replies("1"), SavedInPlace.take(" one", now = 7))
        assertEquals(replies("2"), SavedInPlace.take("two", now = 8))
        assertEquals(emptyMap<MatchedIntent, String>(), SavedInPlace.take("two", now = 9))
    }

    @Test
    fun `an entry expires, and the oldest makes room`() {
        SavedInPlace.put("old", replies("1"), now = 0)
        assertEquals(emptyMap<MatchedIntent, String>(), SavedInPlace.take("old", now = SavedInPlace.KEPT_MS))

        for (n in 0..SavedInPlace.MAX_ENTRIES) SavedInPlace.put("$n", replies("$n"), now = 0)
        val kept = (0..SavedInPlace.MAX_ENTRIES).filter { SavedInPlace.take("$it", now = 1).isNotEmpty() }
        assertEquals((1..SavedInPlace.MAX_ENTRIES).toList(), kept)
    }
}
