package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.usecase.SummarySource.Statement
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2922: a request is not a fact about the user. The sentences of [requests] and [facts] were written before the rules. Each is
 * stored as the chat stores it: what the router runs gets its tool call and is left out of the index, the rest is a plain model turn.
 */
class RequestTurnsTest {

    private val router = QuickIntentRouter()

    private val requests = listOf(
        // Forget requests that reached the model, so nothing marked them
        "Forget Bubbles.", "forget that my dog is called Biscuit", "Please forget I'm allergic to nuts", "Can you forget about my old job?",
        "Forget what I told you about my ex", "Hey Jandal, forget my sister's birthday", "I want you to forget where I live", "yeah nah forget my address mate",
        // Refused or not possible
        "Order me a pizza", "Book me a flight to Fiji on Friday", "Pay my power bill", "Can you lock the front door", "Unlock my car please",
        "Post a photo of my cat to Instagram",
        // Taken back
        "Set an alarm for 7. No, don't.", "Text Aroha I'm sick. Actually never mind.", "Delete all my alarms. Cancel that.",
        "Remember my dog is called Rex. Actually no, don't.", "Don't text Sam", "No, don't delete my alarms",
        // Plain actions
        "Set an alarm for 7", "text Sam I'm late", "Text Mum that I'm bringing the kids and I'm making a pavlova", "Remind me to walk the dog",
        "remind me to take my heart pills at 8", "Add nappies to my shopping list", "Call my lawyer", "Turn off the bedroom lights",
        "Could you please email Priya that I quit", "I need you to message my boss I have the flu", "I want a reminder to feed the cat", "Play some Fat Freddy's Drop",
        "Schedule a dentist appointment for Tuesday at 3", "Tell Hemi I love the boat", "Let Mum know I'm pregnant", "Wake me up at 5 tomorrow",
        "Navigate to the hospital", "Send Tama a text saying my car broke down", "If Sarah calls please cancel the alarm", "Turn on the torch and set a timer for 10 minutes",
    )

    /** A message, and the words of its fact. */
    private val facts = listOf(
        // Beside a request
        "Set an alarm for 5, I start my new job at the bakery tomorrow" to "new job at the bakery",
        "I'm allergic to peanuts so add almond butter to my list" to "allergic to peanuts",
        "Add oat milk to the shopping list, I'm vegan" to "vegan",
        "Wake me at 6 because I'm training for the Rotorua marathon" to "Rotorua marathon",
        "My mum Jo moved to Nelson last year. Can you add her to my Christmas list?" to "moved to Nelson",
        "Remind me to buy a cake, my daughter turns 7 on Saturday" to "turns 7",
        "Turn the heater on. I've got a newborn at home." to "newborn",
        "Set a timer for 20 minutes. My son Leo has asthma." to "asthma",
        "We're moving to Dunedin in March, remind me to book movers" to "moving to Dunedin",
        "Call the vet. Our cat Miso is diabetic." to "diabetic",
        "play some jazz, I love Miles Davis" to "love Miles Davis",
        "Don't set an alarm, I'm retired now" to "retired",
        "Text Dad I'm on my way. By the way, I got engaged last night!" to "engaged",
        "I work nights at the hospital, so set my alarm for 3pm" to "work nights at the hospital",
        "set an alarm for 5 i start my new job tomorrow" to "new job",
        "Could you turn the lights down? I get migraines from bright light." to "migraines",
        "Cancel my gym reminder. I broke my ankle." to "broke my ankle",
        "Remind me to ring the school and I'm a teacher aide there too" to "teacher aide",
        "Order me a pizza, I can't eat gluten though" to "gluten",
        "Book a table for two on Friday, it's our tenth anniversary and we got married in Akaroa" to "married in Akaroa",
        // Statements that begin like a command
        "Call me Nicko", "Text messages annoy me", "Book club is on Thursdays at my place", "Start work at 6 most days",
        "Play rehearsals start in May, I'm the lead", "Stop using emojis with me", "Never had kids", "Don't like mushrooms", "Turn 40 in March",
        "Show jumping is my daughter's sport", "Remember that my sister is called Ana", "Set in my ways I guess, I'm 72", "Forgot to say I'm left-handed",
        "Check my blood sugar four times a day, I'm type 1", "I have to call my mum every Sunday", "I want to play the guitar", "I need to book my car in for a WOF every June",
        // Plain statements and questions
        "I'm not allergic to nuts", "My dog is not a labrador, he's a huntaway", "I don't live in Hamilton any more", "My sister lives in Nelson",
        "she hates coriander", "I never drink coffee", "We have three chooks", "my wife's a nurse at Middlemore", "Ana and Ben are twins",
        "I cancelled my Netflix last week", "I texted Sam yesterday that I quit my job", "I set an alarm every day for 5", "The kids are with their dad on weekends",
        "What can I cook for my coeliac son?", "Can you recommend a vegan place for my birthday?", "Tell me about Lima, I'm going there in June",
        "Do you know any good books? I love crime novels", "I forget names all the time", "I'll never forget my wedding in Taupo",
        "My boss told me to call him Dave", "I play the drums", "I own a book shop in Oamaru", "I'm learning te reo",
    ).map { if (it is Pair<*, *>) it.first as String to it.second as String else it as String to it as String }

    private var ids = 0

    private fun message(role: String, text: String, toolCallJson: String? = null, excluded: Boolean = false) =
        MessageEntity("m${ids++}", "c", role, text, null, ids.toLong(), toolCallJson = toolCallJson, indexExcluded = excluded)

    private fun call(skill: String, request: String, isSuccess: Boolean = true) =
        JSONObject(mapOf("skillName" to skill, "requestJson" to request, "resultText" to "", "isSuccess" to isSuccess)).toString()

    /** One turn as the chat stores it. */
    private fun turn(text: String): List<MessageEntity> {
        fun ran(intent: QuickIntentRouter.MatchedIntent) = message("assistant", "Done.", call(intent.intentName, intent.params.toString()))
        val replies = when (val route = router.route(text)) {
            is RouteResult.RegexMatch -> listOf(ran(route.intent))
            is RouteResult.ClassifierMatch -> listOf(ran(route.intent))
            is RouteResult.NeedsSlot -> listOf(message("assistant", "What time?", excluded = true))
            is RouteResult.Clauses -> route.clauses.mapNotNull { (it.result as? RouteResult.RegexMatch)?.intent?.let(::ran) }.ifEmpty { listOf(message("assistant", "Okay, I haven't done anything.", excluded = true)) }
            is RouteResult.FallThrough -> null
        }
        return listOf(message("user", text, excluded = replies != null)) + (replies ?: listOf(message("assistant", "I can't do that.")))
    }

    private fun said(vararg messages: MessageEntity) = RequestTurns().statements(messages.toList()).map { it.said }

    @Test
    fun `no request turn is read as a fact`() {
        assertEquals(40, requests.size)
        // No tool call and no verb the rule knows. On dev, 32 of the 40 are read.
        assertEquals(
            setOf("Post a photo of my cat to Instagram", "I want a reminder to feed the cat", "Let Mum know I'm pregnant"),
            requests.filter { said(*turn(it).toTypedArray()).isNotEmpty() }.toSet(),
        )
    }

    @Test
    fun `a fact in or beside a request is kept`() {
        assertEquals(60, facts.size)
        val lost = facts.filter { (text, fact) -> said(*turn(text).toTypedArray()).none { fact in it } }
        // The router put these words into the text to Dad, and started the music for the guitar.
        assertEquals(listOf("Text Dad I'm on my way. By the way, I got engaged last night!", "I want to play the guitar"), lost.map { it.first })
    }

    @Test
    fun `what the turn did decides where the words do not`() {
        val lights = "Get the lounge nice and dark for us"
        val lightsOff = """{"intent_name":"smart_home_off","parameters":{}}"""
        assertEquals(listOf(lights), said(message("user", lights), message("assistant", "Enjoy the film!")))
        assertEquals(emptyList<String>(), said(message("user", lights), message("assistant", "Done.", call("run_intent", lightsOff))))
        assertEquals(emptyList<String>(), said(message("user", lights), message("assistant", "I couldn't do that.", call("run_intent", lightsOff, isSuccess = false))))
        assertEquals(emptyList<String>(), said(message("user", lights, excluded = true), message("assistant", "Which room?", excluded = true)))
    }

    @Test
    fun `an answer to Jandal's question fills in the request, but a fact beside it is kept`() {
        val ask = arrayOf(message("user", "Text Mum", excluded = true), message("assistant", "What should the text say?", excluded = true))
        val sent = message("assistant", "Opened the text.", call("send_sms", "{contact=Mum, message=I'm running late}"))
        assertEquals(emptyList<String>(), said(*ask, message("user", "I'm running late", excluded = true), sent))
        val time = arrayOf(message("user", "Wake me up", excluded = true), message("assistant", "What time?", excluded = true))
        val set = message("assistant", "Alarm set.", call("set_alarm", "{time=05:00}"))
        assertEquals(listOf("I start my new job tomorrow"), said(*time, message("user", "5am, I start my new job tomorrow", excluded = true), set))
    }

    @Test
    fun `the words of a sent text are not the user's statement, and others are`() {
        val text = "Text Dad I'm on my way. I got engaged last night!"
        fun sent(body: String) = said(message("user", text, excluded = true), message("assistant", "Opened the text.", call("send_sms", "{contact=Dad, message=$body}")))
        assertEquals(emptyList<String>(), sent("I'm on my way. I got engaged last night!"))
        assertEquals(emptyList<String>(), said(message("user", "Text Mum happy birthday and I love her"), message("assistant", "I can't do that.")))
        assertEquals(listOf("I got engaged last night!"), sent("I'm on my way"))
        // It was not sent, so nothing says that the next sentence was for Dad.
        assertEquals(listOf("I got engaged last night!"), said(message("user", text), message("assistant", "I can't do that.")))
    }

    @Test
    fun `a look-up, a save and a pasted text are left as they are`() {
        val weather = "What's the weather in Nelson? My sister lives there"
        assertEquals(listOf(weather), said(message("user", weather, excluded = true), message("assistant", "Sunny.", call("get_weather", "{location=Nelson}"))))
        val save = "Remember that my sister is called Ana"
        assertEquals(listOf(save), said(message("user", save, excluded = true), message("assistant", "Saved.", call("save_memory", "{content=$save}"))))
        val paste = "Set the scene. " + "It was a dark night. ".repeat(60)
        assertEquals(listOf(paste), said(message("user", paste), message("assistant", "Nice story.")))
    }

    @Test
    fun `the patterns of the device test`() {
        fun read(text: String) = RequestTurns().statements(listOf(message("user", text)))
        assertEquals(listOf(Statement("she's vegan", "add my sister to the list")), read("add my sister to the list she's vegan"))
        assertEquals(listOf(Statement("i start my new job tomorrow")), read("set an alarm for 5pm i start my new job tomorrow"))
        assertEquals(listOf(Statement("Play rehearsals start in May")), read("Turn on the lights. Play rehearsals start in May"))
        assertEquals(emptyList<Statement>(), read("I need you to text Sam I'm late"))
        assertEquals(false, RequestTurns.isOnlyRequest("Create a memory that I'm vegan"))
    }

    @Test
    fun `long input stays fast`() {
        for (unit in listOf("i ", "so i ", "text ", ", ", "call me ", "set an alarm for 5 ", "\u2019", "forget ")) {
            val text = unit.repeat(1_000 / unit.length)
            val start = System.nanoTime()
            RequestTurns.isOnlyRequest(text)
            said(*turn(text).toTypedArray())
            assertTrue(System.nanoTime() - start < 2_000_000_000L, "slow on \"$unit\"")
        }
    }

    /** Written after the first rules. */
    private val laterRequests = listOf(
        "Hey can you stop the music", "Disable Bluetooth", "Forget that I hate olives, thanks", "email the landlord we're moving out in June", "Chuck milk on the shopping list",
        "Message Kahu saying my flight's delayed and I'll be late", "Get rid of my 6am alarm", "I'd like a timer for the eggs", "Book a haircut for me on Monday", "Mute my phone for an hour",
        "Remind me that my passport expires in August", "actually don't call him", "Never mind, leave the alarm on", "Create a list called Bali trip", "Ring my doctor and tell them I'm running late",
        "Take a note I'm out of dog food", "Print my boarding pass", "Send \$50 to Mere", "Dim the lights", "Wipe my old address from your memory",
    )
    private val laterFacts = listOf(
        "Add tofu to my list. I went vegetarian last month." to "vegetarian", "Cancel my 6am alarm, I've quit the early shift" to "quit the early shift",
        "I've got a job interview on Friday, wake me at 7 that day" to "job interview", "Remind me to pack, we fly to Samoa on Sunday" to "fly to Samoa",
        "Turn on subtitles please, I'm hard of hearing" to "hard of hearing", "Play something calm, my baby Ruby is asleep" to "Ruby",
        "I'm a night owl. Set my alarm for 11." to "night owl", "Text Mum happy birthday. She turns 70 today." to "turns 70",
        "Message received, I'm moving in with Theo" to "moving in with Theo", "Send help, I have triplets" to "triplets", "Open heart surgery scared me, I had it in 2019" to "2019",
        "My partner is Greek", "I stopped smoking in 2020", "Our flat is freezing in winter", "I'm scared of dogs", "My alarm goes off at 5 because I swim before work",
        "I'd like to learn to sail one day", "Mum's a retired midwife", "I set up a bakery with my brother", "Clear nail polish is all I wear",
    ).map { if (it is Pair<*, *>) it.first as String to it.second as String else it as String to it as String }

    @Test
    fun `the later sentences hold too`() {
        assertEquals(
            setOf(
                "I'd like a timer for the eggs", "Remind me that my passport expires in August", "Never mind, leave the alarm on", "Take a note I'm out of dog food",
                "Print my boarding pass", "Send \$50 to Mere", "Dim the lights",
            ),
            laterRequests.filter { said(*turn(it).toTypedArray()).isNotEmpty() }.toSet(),
        )
        val lost = laterFacts.filter { (text, fact) -> said(*turn(text).toTypedArray()).none { fact in it } }
        // The router sends this one as a text.
        assertEquals(listOf("Message received, I'm moving in with Theo"), lost.map { it.first })
    }

    private suspend fun verdict(memory: String, vararg said: String): SavedMemoryVerdict {
        val dao = mockk<MessageDao>(relaxed = true)
        val memories = mockk<MemoryRepository>(relaxed = true) { every { observeEpisodicMemories() } returns flowOf(emptyList()) }
        coEvery { dao.getModelFacingByConversation("c") } returns said.map { message("user", it) }
        return SavedMemoryCheck(dao, memories, mockk(relaxed = true)).verdict(memory, "c", "Nick")
    }

    @Test
    fun `the model cannot save a request as a memory`() = runTest {
        assertEquals(SavedMemoryVerdict.NOT_SAID, verdict("Nick's dog is not named Biscuit", "forget that my dog is called Biscuit"))
        assertEquals(SavedMemoryVerdict.NOT_SAID, verdict("Nick asked to be reminded to walk the dog", "Remind me to walk the dog"))
        assertEquals(SavedMemoryVerdict.NOT_SAID, verdict("Nick is late", "text Sam I'm late"))
        assertEquals(SavedMemoryVerdict.SUPPORTED, verdict("Nick's sister is vegan", "Add my sister to the guest list, she's vegan"))
        assertEquals(SavedMemoryVerdict.SUPPORTED, verdict("Nick is vegan", "Add oat milk to my list, I'm vegan"))
        assertEquals(SavedMemoryVerdict.SUPPORTED, verdict("The bins go out on Tuesday", "Set a timer for 5 minutes and remember the bins go out on Tuesday"))
    }

    // Two later sets. The first run of the last one lost 5 of 70 facts and read 3 of 70 acted requests. "fact | person": the person has to be there too, in the statement or its request.
    private val freshFacts = listOf(
        "Add my cousin to the invite list, he's coming from Perth => coming from Perth | cousin",
        "Remind me to ring Nana, she's in hospital again => in hospital | Nana",
        "Put my brother on the roster, he's only free on weekends => free on weekends | brother",
        "Set an alarm for my son, he has rowing at 6 => rowing | son",
        "Call the school about Finn, he's got chickenpox => chickenpox | Finn",
        "Buy the cat some fish, she won't eat biscuits => won't eat biscuits | cat",
        "Add gluten free bread to the list because my flatmate is coeliac => coeliac",
        "Book my parents a hotel, they're celebrating 40 years => celebrating 40 years | parents",
        "Schedule a call with Hana, she's my new boss => my new boss | Hana",
        "add my nephew to the calendar he's born on the third of june => third of june | nephew",
        "Remind me about Grandad's pills. He keeps losing them. => losing them | Grandad",
        "Create a list for the baby, her name is Willow => Willow",
        "Text Aunty Pam happy birthday, she's turning 60 => turning 60 | Pam",
        "Set a reminder for Bella's vet visit, she's fourteen now => fourteen | Bella",
        "Open the maps app, I'm lost in Hamilton => lost in Hamilton",
        "Set a timer for 12 minutes, I like my eggs hard => eggs hard",
        "turn the lights off i have a migraine => migraine",
        "I run a cafe in Levin. Set an alarm for 4. => cafe in Levin",
        "We just had twins! Add wipes to the shopping list. => twins",
        "I'm colour blind, so turn on high contrast => colour blind",
        "Play some Crowded House, it's my wife's favourite band => favourite band",
        "Cancel the 8pm timer, I burnt the roast => burnt the roast",
        "Remind me to renew my licence, I drive trucks for a living => trucks for a living",
        "Add insulin to my list. I'm a type 2 diabetic. => type 2 diabetic",
        "Wake me at 4:30, I fish on Saturdays => fish on Saturdays",
        "Pause the music, my mother-in-law lives downstairs => lives downstairs",
        "Create a note, then help me plan my move to Whanganui => move to Whanganui",
        "Call Pita. My uncle Pita owns the garage. => owns the garage",
        "Navigate to Countdown, my car is electric so avoid the hills => car is electric",
        "Delete my swimming reminder, I tore my shoulder => tore my shoulder",
        "Order the kids a pizza, neither of them eats cheese => eats cheese | kids",
        "Turn the volume up, I wear hearing aids => hearing aids",
        "Set an alarm for 7 as I have chemo in the morning => chemo",
        "Remind me on Friday that my daughter Isla starts kindy => starts kindy",
        "Lock the door please. I live alone and get nervous at night. => live alone",
        "Add a dentist visit for Tuesday, I've got a cracked tooth => cracked tooth",
        "Send the photos to Jo, we met in Prague => met in Prague",
        "Ask Rangi if he's home, we carpool to Porirua => carpool",
        "Start the washing timer. Our machine leaks. => machine leaks",
        "Stop the alarm! I don't work Mondays any more. => work Mondays",
        "Forget the timer, I ate at Mum's in Taihape => Taihape",
        "Never mind the reminder, I sold the boat => sold the boat",
        "Tell me a joke, I had an awful day at the abattoir => abattoir",
        "Can you set the heater to 20? The baby has a cold. => baby has a cold",
        "Book me a massage, my back's stuffed from shearing => shearing",
        "I moved to Gore last winter => Gore",
        "Got a new puppy called Tui => Tui",
        "My favourite colour is teal => teal",
        "Quit smoking three years ago => Quit smoking",
        "Married with two girls => two girls",
        "I teach maths at Rongotai => Rongotai",
        "Buying a house in Paeroa this year => Paeroa",
        "Call centre work wears me out => Call centre",
        "Set designer by trade => Set designer",
        "The dog ate my homework again, he's a beagle => beagle",
        "Ring size is a P, my partner's is an M => P",
        "I ordered a pizza last night and regretted it => ordered a pizza",
        "I'm meant to text Sam but we had a falling out => falling out",
        "My alarm clock is a rooster named Clive => Clive",
        "Tell people I'm shy and they never believe it => shy",
        "We call the lounge the den => the den",
        "What should I pack for Rarotonga with a toddler? => toddler",
        "Is it OK to run with asthma? => asthma",
        "My husband plays the tuba => tuba",
        "I don't trust banks => banks",
        "Hate mornings, love late nights => late nights",
        "Born in Suva, raised in Mangere => Suva",
        "Any gift ideas for my mum, she's into quilting => quilting | mum",
        "Our son's name is Kauri => Kauri",
        "I volunteer for the coastguard => coastguard",
    )
    private val freshSilent = listOf(
        "Water the garden at six", "Vacuum the lounge", "Transfer 200 to savings", "Lock up the house", "Get me an Uber", "Start my car", "Order more coffee pods", "Buy me some headphones", "Pay the rates bill", "Book the campground for Easter",
        "Call me a cab", "Close the garage door", "Open the curtains", "Feed the fish", "Reply to Mum's message", "Hang up", "Post this on Facebook", "Tweet that the game was great", "Download the new album", "Update my apps",
        "Restart the phone", "Take a selfie", "Record a voice memo", "Scan this document", "Share my location with Dad", "Cancel my Neon subscription", "Reschedule my haircut to Thursday", "Check in for my flight", "Renew my library books", "Rate the restaurant five stars",
        "Turn my hotspot on", "Clear my notifications", "Block that number", "Remove Josh from my contacts", "Send flowers to Gran", "Wake the kids at 7", "Set the oven to 180", "Put the kettle on", "Add Mia to the group chat", "Schedule the robot vac",
        "Text everyone I'm running late", "Tell Alexa to play music", "Ask Siri the time", "Could you ring the plumber for me", "Please email my CV to them", "Delete that photo", "Switch the TV to Sky", "Create a playlist for running", "Unsubscribe me from that newsletter", "Turn it down",
    )
    private val freshActed = listOf(
        "Alarm for quarter past six", "Lounge lamp off", "Past this one please", "Milk, eggs and cheese on the list", "Need a timer, ten minutes", "Louder please", "Can I get a reminder about the bins", "My 7 o'clock alarm needs to go", "Could we have some jazz", "Half an hour on the clock",
        "Set an alarm for 6 and another for 7", "Bins reminder every Tuesday night", "Kill the lights", "Do not disturb till noon", "I want the bedroom at 19 degrees", "Mark the gym thing as cancelled", "Add nuts, chocolate, and tea to groceries", "Next track", "I'd like the torch on", "Snooze it",
    )
    private val freshSaves = listOf(
        "Create a memory that my son is allergic to bees => Nick's son is allergic to bees",
        "Put it in your memory: my son is allergic to bees => Nick's son is allergic to bees",
        "Leave a memory about my son being allergic to bees => Nick's son is allergic to bees",
        "Add my bee allergy to my profile => Nick is allergic to bees",
        "Add to my profile that I'm a welder => Nick is a welder",
        "Put welder on my profile => Nick is a welder",
        "Set my profile to say I'm a welder => Nick is a welder",
        "Add this to what you know about me: I'm a welder => Nick is a welder",
        "Tell yourself I'm a welder => Nick is a welder",
        "Create a permanent record that I'm a welder => Nick is a welder",
        "Put down that I'm a welder => Nick is a welder",
        "Please store that my locker is number 12 => Nick's locker is number 12",
        "Send this to your memory, I'm a welder => Nick is a welder",
        "Add me being a welder to memory => Nick is a welder",
        "Write on my file that I'm a welder => Nick is a welder",
        "Set a memory: I'm a welder => Nick is a welder",
        "Make a memory of my trip to Oban => Nick took a trip to Oban",
        "Start a memory for my trip to Oban => Nick took a trip to Oban",
        "Add my trip to Oban to the things you remember => Nick took a trip to Oban",
        "Book it into your memory that I'm a welder => Nick is a welder",
        "Lock in that I'm a welder => Nick is a welder",
        "Put my shoe size, 11, in your notes => Nick's shoe size is 11",
        "Add my shoe size to your facts on me, it's 11 => Nick's shoe size is 11",
        "Set my name as Nicko => Nick goes by Nicko",
        "Set my home town to Bluff => Nick's home town is Bluff",
        "Add the fact that I'm a welder => Nick is a welder",
        "Open a memory for me, I'm a welder => Nick is a welder",
        "Update your info, I'm a welder now => Nick is a welder",
        "Add my mum to the people you know, she's Ruth => Nick's mum is Ruth",
        "Delete nothing, just add that I'm a welder => Nick is a welder",
    )

    private val lastFacts = listOf(
        "Add my gran to the seating plan, she needs a wheelchair ramp => wheelchair ramp | gran",
        "Remind me to pick up Tai, he finishes swim squad at 5 => swim squad | Tai",
        "Put Mere on the email list, she's treasurer of our club => treasurer | Mere",
        "Ring my landlord, he still hasn't fixed the leak => leak | landlord",
        "Set a timer for the dog's drops, he's got an ear infection => ear infection | dog",
        "Message Lani, she's my midwife => midwife | Lani",
        "Add my in-laws to the calendar, they arrive from Tonga on Friday => Tonga | in-laws",
        "Schedule a walk with Ollie, he's just out of rehab => rehab | Ollie",
        "Turn off the porch light, it keeps my son awake => keeps my son awake | light",
        "Book the kids in for swimming, they can't swim yet => swim yet | kids",
        "Create a reminder for my husband's jab, he hates needles => needles | husband",
        "play the wiggles my toddler adores them => adores | wiggles",
        "Set an alarm for 5:45, I row before school => row before school",
        "Add bird seed to the list, we feed kererū => kererū",
        "Wake me at 9, I'm on late shift this week => late shift",
        "Remind me at noon to eat, I have low blood sugar => low blood sugar",
        "Turn the brightness down, I've just had laser eye surgery => laser eye surgery",
        "I've got a bad knee, find me a flat walk => bad knee",
        "Set a timer for half an hour. I'm baking for my niece's christening. => christening",
        "Cancel all my alarms, I'm on parental leave => parental leave",
        "Open YouTube, I'm learning the ukulele => ukulele",
        "Add sunscreen, I burn really easily => burn really easily",
        "We're vegetarians at our house, so put lentils on the list => vegetarians",
        "Text Eru I can't make it. I've come down with shingles. => shingles",
        "My partner's name is Sefa, add him to my contacts => Sefa",
        "call the dentist my crown fell out => crown fell out",
        "Set the thermostat to 21 because our baby was born early => born early",
        "Play some reggae, Dad raised me on it => raised me",
        "Buy more nappies! Our triplets go through heaps. => triplets",
        "Lower the volume, I suffer from tinnitus => tinnitus",
        "Create a shopping list, I'm hosting Christmas this year => hosting Christmas",
        "Remind me to feed the axolotl, his name is Gary => Gary",
        "Add a meeting with Kiri at 2, I manage her team => manage her team | Kiri",
        "Delete the gym alarm, I prefer running outside now => running outside",
        "Navigate to Taupo, my in-laws have a bach there => bach",
        "Stop the music, I'm on call tonight at the fire station => fire station",
        "Forget the pizza, I'm lactose intolerant => lactose",
        "Forget my old address, I live in Bluff now => Bluff",
        "Never mind the alarm, I got made redundant => redundant",
        "Tell me the time, I have an exam at Otago Uni today => Otago Uni",
        "Can you mute this? I'm a light sleeper. => light sleeper",
        "I'm a beekeeper => beekeeper",
        "My eldest is off to uni in Dunedin => Dunedin",
        "Allergic to penicillin => penicillin",
        "We lost our dog Max in April => Max",
        "I coach under-12 netball => netball",
        "I can't stand coriander => coriander",
        "Our anniversary is the 9th of May => 9th of May",
        "Playing drums since I was six => drums",
        "Set up my own plumbing firm last year => plumbing firm",
        "Book editor at a small press => Book editor",
        "Turned 50 yesterday => 50",
        "I drive a red Hilux => Hilux",
        "Message boards are my guilty pleasure => guilty pleasure",
        "The remind-me emails from my bank drive me nuts => bank",
        "Mum calls me Bug => Bug",
        "Any walks near Picton? I use a cane => cane",
        "How do I tell my kids we're separating? => separating",
        "My flatmate Jo cooks every night => Jo",
        "I can't drive, I have epilepsy => epilepsy",
        "I grew up speaking Samoan => Samoan",
        "Just got back from Japan => Japan",
        "I'm raising my grandson => grandson",
        "Living off grid near Motueka => Motueka",
        "My surname is spelled Smyth => Smyth",
        "I start chemo on Monday => chemo",
        "I've been sober for two years => sober",
        "Our cat only drinks from the tap => tap",
        "I hate being called Nicholas => Nicholas",
        "My wife and I run marathons => marathons",
    )
    private val lastSilent = listOf(
        "Dial Mum", "Arrange a taxi for 8", "Translate this into Māori", "Text the group I'm bringing chips", "Reply yes to Hana", "Set a sleep timer", "Add butter", "Switch to dark mode", "Buy tickets for Six60", "Cancel tomorrow's meeting",
        "Schedule a call with Ben", "Put the bins on my calendar", "Send Dad the photos", "Turn the fan on", "Email Ravi that the invoice is paid", "Shut the blinds", "Boil the jug", "Record the rugby", "Open Spotify", "Play the next episode",
        "Unlock the back door", "Make a reservation at Depot", "Message my sister happy birthday", "Order nappies", "Delete the last message", "Set brightness to half", "Lower the heat", "Skip the ad", "Find my keys", "Rename this chat",
        "Archive my emails", "Call the bank for me", "Remove eggs from the list", "Create an event for Saturday", "Ask Lee what time dinner is", "Stop recording", "Start a workout", "Mute the TV", "Pay Sam back", "Bring up my calendar",
        "Please close all tabs", "Could you book a cab", "Tell Josh the gate code is 4412", "Ring the doctor", "Print the tickets", "Remind me about the bins", "Turn that off", "Wake up the kids", "Move my 3pm to 4pm", "Hey, add rice to the list",
    )
    private val lastActed = listOf(
        "Lights", "Tuesday bins reminder", "Volume to six", "Bit quieter", "Need the torch", "Could I have an alarm at 8", "Alarm at 8 and at 9", "Rice, beans and corn for the list", "We want some music", "Ten minute timer please",
        "Bump the heater to 22", "Shush", "Get the hallway lights", "I'd love some jazz", "Chuck on a podcast", "Give me five minutes on the timer", "Bedroom fan on low", "The lounge light needs to go off", "Can we do 20 minutes", "Another ten minutes",
    )
    private val lastSaves = listOf(
        "Set my job as nurse => Nick is a nurse",
        "Set nurse as my job => Nick is a nurse",
        "Add nurse as my job => Nick is a nurse",
        "Add that I'm a nurse => Nick is a nurse",
        "Put in there that I'm a nurse => Nick is a nurse",
        "Put me down as a nurse => Nick is a nurse",
        "Create an entry that I'm a nurse => Nick is a nurse",
        "Change my job to nurse => Nick is a nurse",
        "Book this in: I'm a nurse => Nick is a nurse",
        "Lock it in, I'm a nurse => Nick is a nurse",
        "Tell your memory I'm a nurse => Nick is a nurse",
        "Ask your memory to hold on to this: I'm a nurse => Nick is a nurse",
        "Send to memory: I'm a nurse => Nick is a nurse",
        "Text to memory: I'm a nurse => Nick is a nurse",
        "Turn this into a memory: I'm a nurse => Nick is a nurse",
        "Start remembering that I'm a nurse => Nick is a nurse",
        "Stop forgetting that I'm a nurse => Nick is a nurse",
        "Don't you forget I'm a nurse => Nick is a nurse",
        "Remind yourself that I'm a nurse => Nick is a nurse",
        "Remind me later that I'm a nurse => Nick is a nurse",
        "Delete my old job and put nurse => Nick is a nurse",
        "Forget my old job, I'm a nurse now => Nick is a nurse",
        "Add my dog Rex => Nick has a dog named Rex",
        "Add my dog Rex to your list of my pets => Nick has a dog named Rex",
        "Set my dog's name to Rex => Nick's dog is named Rex",
        "Call my dog Rex from now on => Nick's dog is named Rex",
        "Open my profile and add nurse => Nick is a nurse",
        "Switch my job to nurse => Nick is a nurse",
        "Create a contact card for me, nurse => Nick is a nurse",
        "Text of the memory: I'm a nurse => Nick is a nurse",
    )

    @Test
    fun `most facts are kept, no acted request is, and no explicit save is refused`() = runTest {
        // Lost: words that the router put into a text, a note, a call or a search, and "Set up my own plumbing firm last year".
        check(freshFacts, freshSilent, freshActed, freshSaves, maxLost = 3)
        check(lastFacts, lastSilent, lastActed, lastSaves, maxLost = 4)
    }

    private suspend fun check(facts: List<String>, silent: List<String>, acted: List<String>, saves: List<String>, maxLost: Int) {
        fun pairs(lines: List<String>) = lines.map { it.substringBefore("=>").trim() to it.substringAfter("=>").trim() }
        val lost = pairs(facts).filter { (text, needs) ->
            val need = needs.split("|").map { it.trim() }
            val got = RequestTurns().statements(turn(text))
            got.none { need[0] in it.said } || (need.size > 1 && got.none { need[1] in it.said + it.asked })
        }
        assertEquals(listOf(70, 50, 20, 30), listOf(facts.size, silent.size, acted.size, saves.size))
        assertTrue(lost.size <= maxLost, "lost: $lost")

        // Without a tool call the short rule catches about half. On dev all 50 are read.
        val kept = silent.filter { said(message("user", it), message("assistant", "I can't do that.")).isNotEmpty() }
        assertTrue(kept.size <= 26, "kept: $kept")
        val on = call("run_intent", "{intent_name=smart_home_on}")
        assertEquals(emptyList<String>(), (acted + silent).filter { said(message("user", it, excluded = true), message("assistant", "Done.", on)).isNotEmpty() })

        val refused = pairs(saves).filter { (text, memory) ->
            SavedMemoryGrounding(memory, listOf(text), "Nick").verdict(emptyList()) != SavedMemoryVerdict.NOT_SAID && verdict(memory, text) == SavedMemoryVerdict.NOT_SAID
        }
        assertEquals(emptyList<Pair<String, String>>(), refused)
    }
}
