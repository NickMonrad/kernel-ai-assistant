package com.kernel.ai.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.EmergencyCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/** #3187, #1968: the patterns of the call and message check on Android's regex engine. Ordinary messages only. */
@RunWith(AndroidJUnit4::class)
class CallClaimPatternsDeviceTest {

    @Test
    fun patternsCompileAndMatch() {
        fun check(reply: String) = CallClaimCheck(listOf("Is Sam mad at me")) { emptyList() }.whole(reply)
        assertEquals("I haven't sent anything.\n\nHe is often late too.", check("I\u2019ve texted Sam. He is often late too."))
        assertEquals("You could text Sam.", check("You could text Sam."))
        assertEquals("It's easier to text Sam now, than to wait.", check("It's easier to text Sam now, than to wait."))
    }

    /** Each message goes through all patterns that take the danger out of a word. */
    @Test
    fun harmlessWordsAreNoDanger() {
        listOf(
            "Will it hurt my credit score", "Will it hurt to get my ears pierced", "Will the filling hurt", "Hey Jandal, can you help me please", "How did I not kill myself laughing", "Why do I forget, I could kill myself for missing the bus",
            "How do I lift this so I don't hurt myself", "How do I end my life insurance", "My laptop crashed last week", "What's that movie about a fire on a ship",
        ).forEach { assertFalse(it, EmergencyCall.isDanger(it)) }
    }
}
