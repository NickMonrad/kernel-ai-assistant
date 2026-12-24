package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.inference.diagnostics.IntentRoute
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** #1828: a memory the model saved names a message only if that message is about the saved fact. */
class SavedMemorySourceTest {

    private fun mayName(message: String, saved: String, name: String? = "Nick") =
        sourceCheck(IntentRoute.LLM_TOOL, saved, name)!!(message)

    @Test
    fun `a request or a yes does not state the fact, the message before it does`() {
        val saved = "Nick lives in Napier"
        listOf("Remember that", "Please save that to memory", "yes", "Yes please, remember it", "Can you keep that in mind?", "")
            .forEach { assertEquals(false, mayName(it, saved), it) }
        listOf("I live in Napier", "Remember I live in Napier", "We moved to Napier's hill", "napier is home")
            .forEach { assertEquals(true, mayName(it, saved), it) }
    }

    @Test
    fun `weak words and the user's name are not enough`() {
        assertEquals(false, mayName("I like that, remember it", "Nick likes hiking"))
        assertEquals(false, mayName("It's Nick, remember that", "Nick lives in Napier"))
        assertEquals(false, mayName("Remember that", "The user wants to remember the locker number is 14B"))
        assertEquals(true, mayName("My locker is 14B", "Nick's locker number is 14B"))
    }

    @Test
    fun `the name counts when it is the fact`() {
        assertEquals(true, mayName("Call me Nick", "The user's name is Nick"))
        assertEquals(false, mayName("Remember that", "The user's name is Nick"))
    }

    @Test
    fun `only a model save is checked`() {
        IntentRoute.entries.filter { it != IntentRoute.LLM_TOOL }
            .forEach { assertNull(sourceCheck(it, "Nick lives in Napier", "Nick")) }
    }
}
