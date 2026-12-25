package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EmergencyDangerTest {

    @Test
    fun `a danger, and everyday words that are none`() {
        val dangers = listOf("He's not breathing", "How do I stop him choking", "There's smoke in the hall", "My phone died and he's having a stroke", "Can you get help", "Dad fell off the ladder")
        val everyday = listOf(
            "How do I treat a burn?", "My phone died", "This heat is killing me", "I fell asleep on the couch", "The game keeps crashing", "What are the signs of a stroke", "I need help with my homework",
            "I cut my finger chopping onions", "My laptop is on fire today", "I had a seizure ten years ago", "The curry was so hot, my mouth's on fire", "The smoke alarm needs a new battery", "Dropped my keys in the pool and I'm late",
        )
        assertEquals(dangers, (dangers + everyday).filter(EmergencyCall::isDanger))
    }
}
