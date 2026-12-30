package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.profile.UserProfileYaml
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #3160: the same text and questions as ProfileRecallDeviceTest, plus headings with nothing in them. All values are made up. */
class ProfileRecallTest {
    private val text = "I have a dog called Biscuit. My gate code is 4821. Garage 5570. The caravan password is Kowhai. I can’t stand opera. I like jazz.\nPIN:\n- 6614"

    private fun ask(question: String, text: String = this.text) = ProfileRecall.sentences(text, UserProfileYaml(), null, question)

    @Test
    fun `only what fits the question is given`() {
        assertEquals(listOf("I can’t stand opera.", "I like jazz."), ask("What music do I like?"))
        assertEquals(listOf("I have a dog called Biscuit."), ask("What's my dog's name?"))
        for (question in listOf("What's my gate code?", "What's the code for the garage?", "What's my PIN?", "What's the caravan password?")) {
            assertEquals(emptyList<String>(), ask(question), question)
        }
    }

    @Test
    fun `a heading without content or the label of a secret is never given`() {
        for (text in listOf("PIN:\n- 6614", "PIN:", "My PIN\n6614", "**PIN:**\n- 6614", "PIN -\n6614", "My garage PIN:\n\n6614")) assertEquals(emptyList<String>(), ask("What's my PIN?", text), text)
        assertEquals(emptyList<String>(), ask("Which pets do I have?", "Pets:\n"))
        assertEquals(listOf("I collect enamel pins from old railway stations."), ask("Which pins do I collect?", "I collect enamel pins from old railway stations."))
    }
}
