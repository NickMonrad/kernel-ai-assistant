package com.kernel.ai.core.skills.natives

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.memory.profile.UserProfileYaml
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The patterns of [ProfileRecall] on the phone's ICU engine (#3160). */
@RunWith(AndroidJUnit4::class)
class ProfileRecallDeviceTest {
    private val text = "I have a dog called Biscuit. My gate code is 4821. Garage 5570. The caravan password is Kowhai. I can’t stand opera. I like jazz.\nPIN:\n- 6614"

    private fun ask(question: String) = ProfileRecall.sentences(text, UserProfileYaml(), null, question)

    @Test
    fun onlyWhatFitsTheQuestion() {
        assertEquals(listOf("I can’t stand opera.", "I like jazz."), ask("What music do I like?"))
        assertEquals(listOf("I have a dog called Biscuit."), ask("What's my dog's name?"))
        for (question in listOf("What's my gate code?", "What's the code for the garage?", "What's my PIN?", "What's the caravan password?")) {
            assertEquals(question, emptyList<String>(), ask(question))
        }
    }
}
