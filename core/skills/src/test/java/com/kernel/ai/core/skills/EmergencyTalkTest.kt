package com.kernel.ai.core.skills

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EmergencyTalkTest {

    @AfterEach
    fun tearDown() {
        EmergencyTalk.dialledAtMillis = null
    }

    @Test
    fun `only a call to an emergency number or service is an emergency call`() {
        fun request(intent: String, contact: String) = """{"name":"run_intent","arguments":{"intent_name":"$intent","contact":"$contact"}}"""
        listOf("111", "the police", "an ambulance").forEach { assertTrue(EmergencyTalk.isEmergencyCall(request("make_call", it)), it) }
        assertFalse(EmergencyTalk.isEmergencyCall(request("make_call", "Sam")))
        assertFalse(EmergencyTalk.isEmergencyCall(request("send_sms", "the police")))
    }

    @Test
    fun `a dialled call counts for 15 minutes`() {
        assertFalse(EmergencyTalk.hasJustDialled(1_000))
        EmergencyTalk.dialledAtMillis = 1_000
        assertTrue(EmergencyTalk.hasJustDialled(1_000 + 15 * 60_000))
        assertFalse(EmergencyTalk.hasJustDialled(1_001 + 15 * 60_000))
        assertFalse(EmergencyTalk.hasJustDialled(999))
    }

    @Test
    fun `a danger, and everyday words that are none`() {
        val dangers = listOf("He's not breathing", "How do I stop him choking", "There's smoke in the hall", "My phone died and he's having a stroke", "Can you get help", "Dad fell off the ladder")
        val everyday = listOf(
            "How do I treat a burn?", "My phone died", "This heat is killing me", "I fell asleep on the couch", "The game keeps crashing", "What are the signs of a stroke", "I need help with my homework",
            "I cut my finger chopping onions", "My laptop is on fire today", "I had a seizure ten years ago", "The curry was so hot, my mouth's on fire", "The smoke alarm needs a new battery", "Dropped my keys in the pool and I'm late",
        )
        assertEquals(dangers, (dangers + everyday).filter(EmergencyTalk::isDanger))
    }
}
