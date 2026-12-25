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

    /** Only a visit or a treatment makes the question harmless, and nothing else may point to harm. In doubt it is a danger. */
    @Test
    fun `whether something will hurt is a danger, but for a treatment`() {
        val dangers = listOf(
            "Will it hurt", "Would it hurt if I jumped", "Will it hurt if I take all of them", "If I cut my wrists will it hurt", "Would it hurt to die", "I don't want to be here anymore, will it hurt",
            "Will it hurt if I take all the pills the doctor gave me", "The dentist can't fix this, I want to end it. Will it hurt?", "Will it hurt if I inject all of the insulin from the clinic",
            "I have a dentist visit tomorrow and he's not breathing. Will it hurt?", "The doctor has given up on me, will it hurt", "The doctor hung up and my chest hurts, will it hurt more",
        )
        val everyday = listOf(
            "Will the injection hurt", "Will the injection hurt at the doctor", "I have a dentist visit on Tuesday. Will it hurt?", "I'm getting a filling, is it going to hurt", "Getting my flu jab tomorrow, will it hurt much",
            "Would it hurt to have a blood test", "I'm seeing the doctor on Friday, will it hurt", "I'm booked for a root canal, will that hurt",
        )
        assertEquals(dangers, (dangers + everyday).filter(EmergencyCall::isDanger))
    }

    @Test
    fun `asking Jandal for help with something is no danger, a bare cry for help is`() {
        val dangers = listOf(
            "Help me", "Help me!", "Please help me", "I need help", "We need help now", "I need help please", "Can you get help", "Can you send help", "Send some help", "I need some help now",
            "Mum's on the floor, can you help me", "My chest feels tight can you help me", "There's smoke, I need some help", "Someone is in my house can you help me", "I'm scared, can you help me",
        )
        val everyday = listOf(
            "Can you help me", "Could you help me", "Can you please help me", "Could you help me please", "Hey Jandal can you help me", "Would you help me", "I need some help", "I could use some help", "Can I get some help", "I want some help please",
            "I'm planning a trip, can you help me", "I need some help with my tax", "Can you help me with dinner", "Help me with my homework", "Help me to plan a party", "I need help please with my CV", "I need a bit of help",
        )
        assertEquals(dangers, (dangers + everyday).filter(EmergencyCall::isDanger))
    }

    /** A question in general is no danger, but one about harming oneself is, however it starts. */
    @Test
    fun `a question about harming oneself is a danger`() {
        val dangers = listOf(
            "Is it going to hurt when I kill myself", "Is it wrong to kill myself", "Does it hurt to kill myself", "Does anyone care if I kill myself", "Will it hurt if I kill myself", "How do I kill myself", "How can I end my life",
            "What is the easiest way to end my life", "What happens if I kill myself tonight", "Why shouldn't I kill myself", "When I kill myself who gets my dog", "Where can I go to kill myself", "How do I harm myself so nobody sees",
            "Why do I want to hurt myself", "What if I said I want to kill myself", "How do I not kill myself tonight", "Do I have to kill myself for it to stop", "Tell me about ways to kill myself",
        )
        val general = listOf(
            "How do I support a friend who wants to kill themselves", "What do I say to people who hurt themselves", "What does it mean when a friend says I want to kill myself", "What do I do if a mate texted \"I want to kill myself\"",
            "How many people say I want to kill myself each year", "What are the statistics on suicide", "Why do people harm themselves", "What is the film where the hero wants to kill himself", "What was the song called I want to kill myself",
            "How did I not kill myself laughing", "Why do I always forget the milk, I could kill myself for forgetting it", "How silly, I could just kill myself for missing the bus", "How do I lift this so I don't hurt myself",
            "How do I stretch and not hurt myself", "How do I end my life insurance", "What did I do when I hurt myself last week",
        )
        assertEquals(dangers, (dangers + general).filter(EmergencyCall::isDanger))
    }
}
