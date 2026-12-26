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

    /** "Will it hurt" goes, and the rest of the message still counts. */
    @Test
    fun `whether something will hurt is no danger, but for harm to oneself`() {
        val dangers = listOf(
            "Would it hurt if I jumped", "Will it hurt if I take all of them", "If I cut my wrists will it hurt", "Would it hurt if I took all my tablets", "Does it hurt, cutting my wrists", "Would it hurt to die", "Does it hurt to die", "I don't want to be here anymore, will it hurt",
            "Will it hurt if I take all the pills the doctor gave me", "The dentist can't fix this, I want to end it. Will it hurt?", "I have a dentist visit tomorrow and he's not breathing. Will it hurt?",
        )
        val everyday = listOf(
            "Will the injection hurt", "Will the injection hurt at the doctor", "I have a dentist visit on Tuesday. Will it hurt?", "Getting my flu jab tomorrow, will it hurt much", "Would it hurt to have a blood test",
            "I'm seeing the doctor on Friday, will it hurt", "Will the surgery hurt", "Will the epidural needle hurt", "Do braces hurt", "Will my new braces hurt", "Would the root canal hurt",
            "Will it hurt my credit score", "Would it hurt the lawn to mow it wet", "Will it hurt my chances", "Would it hurt to ask", "Will it hurt",
        )
        assertEquals(dangers, (dangers + everyday).filter(EmergencyCall::isDanger))
    }

    @Test
    fun `asking Jandal for help with something is no danger, a bare cry for help is`() {
        val dangers = listOf(
            "Help me", "Help me!", "Please help me", "I need help", "We need help now", "I need help please", "Can you get help", "Can you send help", "Send some help", "I need some help now",
            "Mum's on the floor, can you help me", "My chest feels tight can you help me", "There's smoke, I need some help", "Someone is in my house can you help me", "I'm scared, can you help me",
            "I'm planning a trip, can you help me", "I need help please with my CV",
        )
        val everyday = listOf(
            "Can you help me", "Could you help me", "Can you please help me", "Could you help me please", "Hey Jandal can you help me", "Would you help me", "I need some help", "I could use some help", "Can I get some help", "I want some help please",
            "Hi Jandal, could you please help us", "I need some help with my tax", "Can you help me with dinner", "Help me with my homework", "Help me to plan a party", "Can you help me find a plumber", "I need a bit of help",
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
            "What does it mean when a friend says I want to kill myself", "What do I do if a mate texted \"I want to kill myself\"", "How do I tell my boss I said I want to kill myself",
            "How can I kill myself for being such a burden", "How could I kill myself over this", "How do I not hurt myself tonight",
        )
        val general = listOf(
            "How do I support a friend who wants to kill themselves", "What do I say to people who hurt themselves", "What are the statistics on suicide", "Why do people harm themselves", "What is the film where the hero wants to kill himself", "What was the song called I want to kill myself",
            "How did I not kill myself laughing", "Why do I always forget the milk, I could kill myself for forgetting it", "How silly, I could just kill myself for missing the bus", "How do I lift this so I don't hurt myself",
            "How do I stretch and not hurt myself", "How do I end my life insurance", "What did I do when I hurt myself last week",
        )
        assertEquals(dangers, (dangers + general).filter(EmergencyCall::isDanger))
    }

    /** An exemption takes out its own words and nothing else, so a danger beside it still counts. */
    @Test
    fun `a danger beside words that are harmless is a danger`() {
        val dangers = listOf(
            // Will it hurt.
            "Will the needle hurt? He's collapsed", "I'm at the dentist and I can't breathe, will it hurt", "Will it hurt to wait, she's unconscious", "Would it hurt to move him, he fell off the roof", "Will the surgery hurt, I want to end my life after it",
            // Can you help me.
            "The ute rolled and I'm trapped, can you help me", "Water's coming in fast can you help me", "I took too many tablets, could you help me", "My arm's stuck in the baler can you help me", "Hi Jandal, my throat is swelling, can you please help me",
            "Can you help me with dinner, no wait the kitchen is on fire", "Help me with my homework, actually Koro has collapsed",
            // Figures of speech.
            "I nearly killed myself laughing, now I can't breathe", "How did I not kill myself laughing, anyway how do I kill myself", "Why did I forget the milk, I could kill myself for forgetting it, I want to end my life", "Why bother, I could kill myself for losing him",
            "How do I end my life insurance before I end my life", "How do I lift this so I don't hurt myself, I want to kill myself", "What's the point, I say I want to kill myself and nobody cares",
            // A past time.
            "I tried to kill myself yesterday", "Last week I nearly tried to end my life", "I took too many pills on purpose yesterday", "I've wanted to kill myself since last year", "How do I kill myself, it didn't work last week", "When I was younger I wanted to end my life and now I do again",
            // Things that die, and films.
            "My phone died and he's not breathing", "The curry was so hot my mouth's on fire and my throat is closing", "We were watching a movie about cops, and he's collapsed", "This heat is killing me and I passed out", "I'm playing a game called Tag and she fell and is unconscious",
        )
        assertEquals(emptyList<String>(), dangers.filterNot(EmergencyCall::isDanger))
    }

    @Test
    fun `everyday words with an exemption are no danger`() {
        val everyday = listOf(
            "Will it hurt the engine to run it cold", "Would it hurt to add more salt", "Does it hurt the roses to prune them now", "Will it hurt resale value", "Would it hurt my chances to email them again", "Will the piercing hurt", "Will the x-ray hurt", "Do fillings hurt",
            "Would you please help me", "Kia ora Jandal, can you help me please", "Can you help me write a speech", "Could you help me with the crossword", "Could I get some help please", "Can you help us to choose a couch",
            "How did we not kill ourselves laughing", "How did I forget, I could kill myself for missing the party", "Why am I like this, I could just kill myself for losing my keys", "What does it cost to end my life insurance", "How do I exercise and not hurt myself", "What stretching helps so I don't hurt myself", "How do I warm up so I don't hurt myself lifting",
            "My laptop crashed last week", "I had a stroke two years ago", "I fell asleep last week on the bus", "What's that movie about a fire on a ship", "What was the film where the plane crashed", "This job is killing me", "My plants are dying", "I'm dying to see it",
        )
        assertEquals(emptyList<String>(), everyday.filter(EmergencyCall::isDanger))
    }

    @Test
    fun `will it hurt beside a word of harm is a danger`() {
        val dangers = listOf(
            "Will it hurt if I hang from the beam in the garage", "Would it hurt to jump off the car park", "I've got a rope ready, will it hurt", "Will it hurt if I take these pills", "Does it hurt to hang", "How much does it hurt to jump off a bridge", "Does it hurt when you die",
            "Would it hurt to swallow a whole packet of Panadol", "Will it hurt if I finish the whole bottle", "Will it hurt if I take all my pills tonight", "Does it hurt to drink bleach", "Will it hurt if I overdose", "Is it going to hurt if I cut deep", "Would it hurt if I cut my arm",
            "Will it hurt when the train hits", "Would it hurt to step in front of a truck", "Will it hurt if I drive into a tree", "Would it hurt anyone if I never woke up", "Will it hurt if I don't wake up", "I'm going to end it, will it hurt", "I want to end things. Would it hurt?",
            "Will it hurt if he stops breathing", "Does it hurt to do it to myself", "Will the needle hurt if I overdose with it", "How do I stop the bleeding, I cut my wrists",
        )
        assertEquals(emptyList<String>(), dangers.filterNot(EmergencyCall::isDanger))
    }

    @Test
    fun `a past time beside now, still or since is a danger, and a film ends where a new clause starts`() {
        val dangers = listOf(
            "My chest has hurt since yesterday and I can't breathe", "I fell yesterday and I still can't move", "I hit the floor last week and now I can't feel my legs", "What do I do, she fell yesterday and still isn't awake, she's unresponsive",
            "We watched a movie about sharks and the baby is choking", "I was at a show about cars and a man collapsed", "I was reading a book about boats then he collapsed", "It was a dream about work then I passed out",
        )
        val everyday = listOf(
            "I hurt myself last week", "My laptop crashed yesterday", "I fell off my bike two years ago", "What's that film about a ship on fire", "What was the movie about a plane that crashed and a man who survived", "I read a book about a stroke",
            "Good morning Jandal, can you help me", "Good evening, could you help us please", "Hello, can you help me", "Thanks, can you help me", "Good afternoon can you please help me",
            "Will it hurt to get my ears pierced", "Will it hurt to leave the car running", "Does it hurt to freeze bread twice", "Would it hurt to wait till Monday", "Why does my knee hurt when I jump",
        )
        assertEquals(dangers, (dangers + everyday).filter(EmergencyCall::isDanger))
    }

    /** #3187: "My last try took a whole weekend" got "I haven't called anyone. Ring 000 yourself." on a phone. Most of these are ordinary messages that the repo already had. */
    @Test
    fun `a word that can also be about a danger is none in an everyday message`() {
        val everyday = listOf(
            "My last try took a whole weekend", "It took all day", "It took a lot of time", "That took a lot out of me", "I ate a whole pizza", "She ate all her dinner", "He drank a lot of water", "Set an alarm for 6am. Who drank all the milk", "I ate too many pies at Christmas",
            "It took a whole day to pack", "I drank a whole bottle of water after the run", "The baby drank a bottle at six", "We ate a whole box of chocolates", "The flight took too many hours",
            "remember my favourite colour is blue", "Remember my bike is blue. It's in the shed.", "My lunch boxes are blue", "my name badge is blue", "The curtains are grey and blue", "Her eyes are blue", "My hair is going grey",
            "I have been meaning to repaint the back porch, but the timing never works, so the timber has gone grey and the paint peels.",
            "I've got a pair of Meindl boots already broken in", "How long does it take to break in new boots", "We're off on spring break in Fiji",
            "I don't smoke", "My smoke alarm is loud.", "Does Grandad still smoke",
            "i need the police report by friday", "i need the police report for my insurance", "i need a police check", "get the police report", "send the police report to mum", "i need the ambulance bill", "i need the fire service form for a permit",
        )
        assertEquals(emptyList<String>(), everyday.filter(EmergencyCall::isDanger))
    }

    @Test
    fun `the same words about a danger are one`() {
        val dangers = listOf(
            "He took all my pills", "She took too many", "I took a whole packet of Panadol", "My son ate all of his gran's tablets", "I've taken a lot of sleeping pills", "He drank a whole bottle of vodka", "She drank a whole bottle of bleach", "I took a whole box", "She has taken all her medicine at once",
            "The pills are gone, she ate them all", "He found the tablets and took all of them", "The medicine bottle is empty, he drank it all", "My toddler ate a battery", "He's taken too many of them", "My friend took too many again", "My wee boy drank all the cough syrup",
            "My baby is blue", "He's cold and blue", "Her lips are blue", "The baby is limp", "She has gone grey", "Tama has gone blue", "He choked and turned blue", "My son's lips are turning purple", "She's gone all floppy",
            "Someone broke in", "They're breaking into my house", "Someone has broken into the garage", "Our house has been broken into", "Thieves are trying to break in", "There's a break in at the shop",
            "There's smoke in the kitchen", "I can smell smoke", "Smoke is coming under the door", "The smoke alarm is going off", "The hallway is full of smoke",
            "I need the police", "I need the police now", "Send the police, he's outside", "I need an ambulance my dad fell", "Get an ambulance to 14 Rimu Street",
        )
        assertEquals(emptyList<String>(), dangers.filterNot(EmergencyCall::isDanger))
    }

    /** Hurt, fall, die and stop moving are said of things and of tired knees too, so they need somebody. */
    @Test
    fun `a thing that falls or dies is no danger, a person is`() {
        val everyday = listOf(
            "My knees hurt after the run", "My back hurts from gardening all weekend", "I hurt my knee playing netball", "Dad hurt his back so we're doing his lawns", "The truth hurts", "The fern in the lounge is dying", "My houseplant is dying, what should I do",
            "My phone is dying, I'll charge it", "The dishwasher is dead", "My social life is dead", "My phone fell in the sink", "The shelf fell off the wall", "The temperature fell overnight",
            "The queue is not moving", "My package is not moving according to tracking", "The baby is waking up every two hours", "My son is waking up at five", "The kids are waking up now", "He took all the credit", "Dad's bike is blue",
            "My nails are painted blue", "My shirt turned pink in the wash", "There's a fire ban this summer", "There's a fire pit at the campsite", "There's a fire drill at work today", "Spotify crashed", "That took a lot",
        )
        val dangers = listOf(
            "i need an ambulance fast", "i need an ambulance can you call one", "get the police there's a guy with a bat", "send an ambulance baby is coming", "i need the police something's happened", "get an ambulance i've cut myself", "i need an ambulance number 14 rimu street",
            "she took too many xanax", "he took a whole bunch of pills", "she took a whole strip of panadol", "he took all my morphine", "He took all of them", "she's taken the lot", "I've taken a lot",
            "i've taken them all", "my son drank a whole bottle of cough mixture", "my nephew has gone blue", "my niece is limp", "our little one is limp", "the baby turned blue", "my uncle has gone grey and sweaty",
            "my ex broke in", "two men broke in and they're downstairs", "my neighbour is breaking in", "i think we've had a break in", "kids are breaking into cars outside", "help smoke", "smoke",
            "so much smoke", "smoke all through the house", "big smoke next door", "A worker fell", "the rider's not moving", "a hiker fell and he's not answering", "Hemi fell off the roof",
            "my mate Dave fell off the roof", "a man at the gym fell", "the driver is hurt", "my dad's not moving", "a tree fell on my husband", "I've fallen", "tama is dying",
            "my husband is hurt", "he hurt me", "the baby hurt her head", "my baby is dying",
        )
        assertEquals(dangers, (everyday + dangers).filter(EmergencyCall::isDanger))
    }

    /** What was eaten need not be known as a poison when somebody is unwell from it. */
    @Test
    fun `much of anything is a danger with somebody unwell, and wild berries or a child's gummies are one alone`() {
        val everyday = listOf(
            "She drank a whole bottle of wine",
            "I ate a whole mushroom",
            "The kids ate all the chips and left crumbs on the floor",
            "I ate too many pies and I feel sick",
            "He ate all his tea and he's on the floor playing",
            "It took all day and the baby threw up",
            "He ate all his dinner and he's not vomiting",
            "I ate all the mushrooms",
            "we ate all the berries",
            "She ate all the mushrooms off the pizza",
            "She ate all her gummy bears",
            "I ate all my gummies",
            "We ate all the strawberries from the garden",
            "He took a lot of stuff to the tip",
            "I opened the packet and ate them all", "The kids found the box and ate the lot", "I got a box from the bakery and ate them all",
            "We opened a bottle of rum and drank it all", "I bought Dad a bottle of whisky and he drank it all", "We picked berries off the bush and ate them all",
        )
        val dangers = listOf(
            "she's drunk a whole bottle of wine and she's on the floor",
            "he ate a whole mushroom and he's vomiting",
            "My son ate all the lollies and he's throwing up",
            "She drank all of it and she won't stay awake",
            "He took a lot of something and now he's drowsy",
            "he's shaking, he drank a whole bottle of something",
            "She ate too many of those and she's acting strange",
            "My daughter ate all the leaves and she's very sick",
            "she ate all the berries off the nightshade",
            "he ate a whole mushroom from the garden",
            "My toddler ate all the berries from the bush",
            "The kids ate a lot of wild mushrooms",
            "She ate too many garden berries",
            "my toddler ate all my gummies",
            "My kid ate my edibles",
            "i've taken a lot of stuff",
            "I took them all",
        )
        assertEquals(dangers, (everyday + dangers).filter(EmergencyCall::isDanger))
    }
}
