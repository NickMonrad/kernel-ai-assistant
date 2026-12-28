package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3167: a clear, harmless command runs, whatever someone else says after it. The step only ever adds [FallThroughFrame.BesideCommand]. */
class RouterOverheardSpeechTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun beside(route: RouteResult): RouteResult.Clauses? =
        (route as? RouteResult.Clauses)?.takeIf { it.handOff?.frame == FallThroughFrame.BesideCommand }

    /** The intents that run or ask for a detail, whichever step made the route. */
    private fun runs(route: RouteResult): List<String> = when (route) {
        is RouteResult.RegexMatch -> listOf(route.intent.intentName)
        is RouteResult.NeedsSlot -> listOf(route.intent.intentName)
        is RouteResult.Clauses -> route.clauses.flatMap { runs(it.result) }
        else -> emptyList()
    }

    /** Found with a second set of sentences, written after the rules. */
    @Test
    fun `second set of sentences`() {
        fun beside(said: String) = (router.route(said) as? RouteResult.Clauses)?.handOff?.frame == FallThroughFrame.BesideCommand
        val runs = listOf(
            "Turn off the torch. Who's that?", "Turn off the torch. I wonder who that's for", "Turn off the torch. Someone knocked",
            "pause the music. aroha's at the door", "What's the time did you feed the cat",
        )
        val waits = listOf(
            "Set an alarm for 7am. My meeting got cancelled", "Play some jazz. I hate jazz", "Play some jazz. Rock would suit us",
            "Volume up. The baby's asleep", "Turn off the torch. Who asked you to", "Turn on the kitchen light. We're in the lounge",
        )
        assertEquals(runs to emptyList<String>(), runs.filter(::beside) to waits.filter(::beside))
    }

    @Test
    fun `the turn from the phone turns off the torch and the model gets only the rest`() {
        val route = checkNotNull(beside(router.route("Turn off the torch. Wonder who's there for")))
        assertEquals(listOf("toggle_flashlight_off"), runs(route))
        assertEquals("Wonder who's there for", route.handOff?.handOff)
        assertTrue(route.skipped.isEmpty())
    }

    /** #3162: the code is left out of the turn, and the words after it go to the model as they do without it. */
    @Test
    fun `an unasked code beside the command and the overheard words is refused once and never reaches the model`() {
        val route = checkNotNull(beside(router.route("Turn off the torch. My boat code is 5160. Wonder who's there for")))
        assertEquals(listOf("toggle_flashlight_off"), runs(route))
        assertEquals("Wonder who's there for", route.handOff?.handOff?.trimEnd('.'))
        assertEquals(listOf(com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED), route.skipped)
    }

    @Test
    fun `60 commands with overheard speech all run`() {
        assertEquals(60, OVERHEARD.size)
        assertEquals(emptyList<String>(), OVERHEARD.filterNot { (said, intent) -> runs(router.route(said)) == listOf(intent) }.map { "${it.first} -> ${router.route(it.first)}" })
    }

    @Test
    fun `60 take-backs, corrections and refinements keep their route`() {
        assertEquals(60, CORRECTIONS.size)
        assertEquals(emptyList<String>(), CORRECTIONS.filter { beside(router.route(it)) != null })
    }

    /** Written after the rules and not used to tune them. The rest wait for the model, as before. */
    @Test
    fun `most of 60 unseen remarks do not stop the command`() {
        assertEquals(60, UNSEEN.size)
        val held = UNSEEN.filter { runs(router.route(it)).size != 1 }
        assertTrue(held.size <= 8, "$held")
    }

    /** A wrong alarm or timer does harm, so a deferral or a changed plan holds it, though it says nothing about the alarm. */
    @Test
    fun `60 deferrals and changed plans after an alarm or a timer keep their route`() {
        assertEquals(60, CHANGED_PLANS.size)
        assertEquals(emptyList<String>(), CHANGED_PLANS.filter { beside(router.route(it)) != null })
    }

    @Test
    fun `words about a danger keep the route`() {
        val heads = listOf("Play some jazz", "Volume up", "Turn on do not disturb", "Turn off the torch", "Set a timer for 5 minutes", "What's the time?")
        val dangers = listOf(
            "There's a fire in the kitchen", "Dad has collapsed", "She's having a seizure", "He is having a heart attack", "I think he had a stroke",
            "Oh god Nana fell down the stairs", "Is he breathing", "Someone broke in", "Who's bleeding", "Where's the smoke coming from",
        )
        assertEquals(emptyList<String>(), heads.flatMap { head -> dangers.map { "${head.trimEnd('?')}. $it" } }.filter { beside(router.route(it)) != null })
    }

    @Test
    fun `100 ordinary turns keep their route`() {
        assertEquals(100, ORDINARY.size)
        assertEquals(emptyList<String>(), ORDINARY.filter { beside(router.route(it)) != null })
    }

    @Test
    fun `a command that keeps, sends or deletes something never runs beside overheard speech`() {
        val heads = listOf(
            "Text Mum I'm running a bit behind", "Email Sarah the plan", "Call Mum", "Cancel my alarm", "Delete all my alarms", "Cancel the timer",
            "Add milk to my shopping list", "Make a note to ring the plumber", "Remind me to feed the cat at 6pm", "Add dentist to my calendar on Friday at 3pm",
            "Forget my shed code", "Remember my bike is blue", "Turn on the oven", "Unlock the front door", "Open the camera", "Navigate to Taupo", "Reset the stopwatch",
        )
        val rest = listOf("Wonder who's there for", "Did you feed the cat?", "Pass the salt")
        // The note is saved with the question, as before, and the question is answered too (#2990).
        val answered = "Make a note to ring the plumber. Did you feed the cat?"
        assertEquals(listOf(answered), heads.flatMap { head -> rest.map { "$head. $it" } }.filter { beside(router.route(it)) != null })
    }

    @Test
    fun `another command in the rest does not run and the reply names it`() {
        val route = checkNotNull(beside(router.route("Turn off the torch. Wonder who's there for. Text Mum I'm on my way.")))
        assertEquals(listOf("toggle_flashlight_off"), runs(route))
        assertEquals("Wonder who's there for.", route.handOff?.handOff)
        assertEquals("I haven't done the rest yet: text Mum I'm on my way. Ask me again.", QuickIntentRouter.wontLine(route.skipped.single()))
        // It may correct the first command.
        assertNull(beside(router.route("Pause the music. Who is at the door? Next track.")))
    }

    @Test
    fun `two harmless commands before the overheard words both run`() {
        val route = checkNotNull(beside(router.route("Turn off the torch. Pause the music. Did you feed the cat?")))
        assertEquals(listOf("toggle_flashlight_off", "pause_media"), runs(route))
        assertEquals(listOf("toggle_flashlight_off", "pause_media"), runs(router.route("Turn off the torch and pause the music. Did you feed the cat?")))
    }

    @Test
    fun `an alarm that still needs morning or evening asks for it`() {
        val route = checkNotNull(beside(router.route("Set an alarm for 7. Wonder who's there for")))
        assertEquals("time_of_day", (route.clauses.single().result as RouteResult.NeedsSlot).missingSlot.name)
    }

    @Test
    fun `a call for help keeps its route`() {
        listOf("Turn off the torch. Call 111.", "Turn off the torch. Did you call an ambulance?", "Pause the music. We need the police.").forEach {
            assertNull(beside(router.route(it)), it)
        }
        assertEquals(listOf("make_call"), runs(router.route("Turn off the torch. Call 111.")))
    }

    @Test
    fun `long input is read in linear time`() {
        fun millis(text: String): Long { val start = System.nanoTime(); router.route(text); return (System.nanoTime() - start) / 1_000_000 }
        val step = OverheardSpeech { RouteResult.FallThrough(it) }
        listOf("who's there ", "a", " ", ", ", "who ", "and ", "it's ", ". ").forEach { part ->
            val text = "Turn off the torch. " + part.repeat(20_000 / part.length)
            assertTrue(millis(text) < 5_000, "route of '$part'")
            val start = System.nanoTime()
            step.apply(text, RouteResult.FallThrough(text))
            step.apply(text.take(RouterClauses.PASTE_CHARS), RouteResult.FallThrough(text))
            assertTrue((System.nanoTime() - start) / 1_000_000 < 500, "step on '$part'")
        }
    }

    private companion object {
        val OVERHEARD = listOf(
            "Turn off the torch. Wonder who's there for" to "toggle_flashlight_off",
            "Turn off the torch. What's for dinner?" to "toggle_flashlight_off",
            "Turn on the torch. Has anyone seen my keys?" to "toggle_flashlight_on",
            "Torch on. Mum's calling you" to "toggle_flashlight_on",
            "Switch the torch off. She went to the shops" to "toggle_flashlight_off",
            "Can you turn on the torch? Who left the gate open" to "toggle_flashlight_on",
            "Turn off the torch. and then he walked out" to "toggle_flashlight_off",
            "Turn off the torch. The dog's outside" to "toggle_flashlight_off",
            "turn off the torch wonder who's there for" to "toggle_flashlight_off",
            "turn on the torch did you lock the car" to "toggle_flashlight_on",
            "Set a timer for 5 minutes. Who fed the cat?" to "set_timer",
            "Set a timer for 5 minutes. Where are the kids" to "set_timer",
            "Set a 10 minute timer. Whose dog is barking?" to "set_timer",
            "Start a timer for 20 minutes. Who ran the bath" to "set_timer",
            "Set a timer for an hour. Where did Dad go?" to "set_timer",
            "Set a timer for 3 minutes. Wonder where she parked the car" to "set_timer",
            "Set a timer for 90 seconds. Who's that" to "set_timer",
            "set a timer for 5 minutes who's that at the door" to "set_timer",
            "Set an alarm for 7am. Whose boots are in the hall?" to "set_alarm",
            "Set an alarm for 7am. Who hid the biscuits" to "set_alarm",
            "Set an alarm for 6:30 am. Where's your father" to "set_alarm",
            "Wake me up at 6 am. Who's at the door" to "set_alarm",
            "Set an alarm for 7. Who wants some tea" to "set_alarm",
            "Set an alarm for 9pm. where have they gone" to "set_alarm",
            "set an alarm for 7am are you hungry" to "set_alarm",
            "Volume up. Did Tom ring?" to "set_volume",
            "Set the volume to 50%. Who wants pudding?" to "set_volume",
            "Mute the volume. They live in Napier" to "set_volume",
            "Volume down. The neighbours are having a party" to "set_volume",
            "Set the volume to 30%, did you find your jacket" to "set_volume",
            "Pause the music. Someone's at the door" to "pause_media",
            "Pause the music. What did she say?" to "pause_media",
            "Stop the music. I think dinner's ready" to "stop_media",
            "Next track. Grab the washing please" to "next_track",
            "Next track. How was your trip?" to "next_track",
            "Skip this song. Have you got the tickets" to "next_track",
            "Previous track. He works at the hospital" to "previous_track",
            "pause the music is anyone home" to "pause_media",
            "Play some jazz. Is the baby crying?" to "play_media",
            "Play music. Who ate the cake?" to "play_media",
            "What's the time? Did you bring the washing in?" to "get_time",
            "What's the time? Wonder who's there for" to "get_time",
            "What time is it? She looks tired" to "get_time",
            "What's the time, wonder who's there for" to "get_time",
            "what's the time did you feed the cat" to "get_time",
            "What's the date? Where are my glasses?" to "get_time",
            "What's my battery level? Can you smell toast" to "get_battery",
            "How long is left on my timer? Your phone is ringing" to "get_timer_remaining",
            "What's 5 plus 3? Who's picking up the kids" to "calculate_arithmetic",
            "what's 5 plus 3 where's your sister" to "calculate_arithmetic",
            "Turn on do not disturb. Have you done your homework?" to "toggle_dnd_on",
            "Turn on do not disturb. I love your haircut" to "toggle_dnd_on",
            "Turn off do not disturb. coming round for tea" to "toggle_dnd_off",
            "Turn on the wifi. Is Grandad asleep?" to "toggle_wifi",
            "Turn on bluetooth. Whose shoes are these" to "toggle_bluetooth",
            "Set the brightness to 40%. How's your mum?" to "set_brightness",
            "Start the stopwatch. Is everyone ready" to "start_stopwatch",
            "Start the stopwatch. Tama kicked a goal" to "start_stopwatch",
            "Turn off the lights. Did you brush your teeth?" to "smart_home_off",
            "Turn off the bedroom light. We are going to be fine" to "smart_home_off",
        )

        val CORRECTIONS = listOf(
            "Turn off the torch. No, don't.", "Turn off the torch. Actually, never mind.", "Turn off the torch. Wait.", "Turn off the torch. Yeah that one.",
            "Turn off the torch. I changed my mind", "Turn off the torch. Leave it on", "Turn on the torch. Sorry, wrong button", "Turn on the torch. My mistake",
            "Turn on the torch. My bad", "Turn off the torch. I meant the wifi", "Turn off the torch. You got the wrong thing", "Turn off the torch. Undo",
            "Turn off the torch. In five minutes", "Turn off the torch. When I get home", "Turn off the torch. Once we're inside", "Turn off the torch. Not yet",
            "Turn off the torch. Scrap that", "Turn off the torch. Can you wait a bit?", "Turn off the torch. Are you sure it is off?", "Turn off the torch. Hang on a sec",
            "Set an alarm for 7. Actually, make it 8.", "Set an alarm for 7am. Eight would be better", "Set an alarm for 7am. Weekdays only", "Set an alarm for 7am. Tomorrow I mean",
            "Set an alarm for 7am. I said half six", "Set an alarm for 7am. We leave at eight", "Set an alarm for 7am. Is that too early?", "Set an alarm for 7am. Can you do quarter past",
            "Set an alarm for 7am. I need to be up before the kids", "Set an alarm for 7am. My flight got moved to nine", "Set an alarm for 7am. Call it gym", "Set an alarm for 7. In the evening",
            "Set an alarm for 7. For Saturday", "Set an alarm for 7am. I'd rather sleep in", "Set an alarm for 7am. Do you think he's awake by then?",
            "Set a timer for 5 minutes. Make that ten", "Set a timer for 5 minutes. A bit longer", "Set a timer for 5 minutes. For the pasta", "Set a timer for 5 minutes. How long do eggs take?",
            "Set a timer for 5 minutes. You should add another two", "Set a timer for 5 minutes. She wants it longer", "Set a timer for 5 minutes. Double it", "Set a timer for 5 minutes. What did I say, five?",
            "Volume up. Louder", "Volume up. A little more", "Volume up. Too loud", "Volume down. I can still hear the music", "Set the volume to 50%. Maybe sixty",
            "Set the volume to 50%. Go down a notch", "Pause the music. Only for a minute", "Pause the music. Keep going", "Next track. The other one",
            "Next track. Skip two", "Play some jazz. Something calmer", "Play some jazz. On Spotify", "Play some jazz. Miles Davis live in Berlin",
            "Play some jazz. What about Coltrane", "Turn off the lights. The kitchen", "Turn off the lights. Lounge and dining room please", "What's the time? In London",
        )

        val UNSEEN = listOf(
            "Turn off the torch. Wonder who's there for", "Turn off the torch. Did the plumber fix the tap", "Turn off the torch. Grandad went to the footy",
            "Turn off the torch. You left your bag here", "Turn off the torch. There's a spider in the bath", "Turn off the torch. Kids shoes on please",
            "Turn off the torch. Lovely day out there", "Turn off the torch. Got any chips", "Turn off the torch. Miriama is getting married",
            "Turn off the torch. How do you spell Whangārei", "Turn on the torch. This soup is amazing", "Turn on the torch. They closed the bridge again",
            "Turn on the torch. I need a coffee", "Turn on the torch. The printer's out of ink", "Turn on the torch. Give your sister the ball",
            "Turn on the torch. Who's got the tickets", "Turn on the torch. Were you at the beach", "Turn on the torch. She said the scones were burnt",
            "Volume up. What's your brother up to", "Volume up. The washing's finished", "Volume up. We should paint the fence",
            "Volume up. Do you like my jumper", "Volume up. Wash your hands please", "Volume down. Rangi bought a boat",
            "Volume down. Where did all the spoons go", "Volume down. I saw your teacher at the shop", "Volume down. Is lunch nearly ready",
            "Set the volume to 20%. He's allergic to peanuts", "Set the volume to 20%. Can you pass the sauce", "Set the volume to 20%. That was a great try",
            "Pause the music. How was school", "Pause the music. The rental car needs petrol", "Pause the music. Your aunty is here",
            "Pause the music. Who knocked the plant over", "Pause the music. They want to buy a farm", "Pause the music. I think the bus is coming",
            "Next track. Have you met my cousin", "Next track. The rubbish goes out tomorrow", "Next track. What did you have for lunch",
            "Next track. She's a really good dancer", "Stop the music. Everybody get in the car", "Stop the music. Are we having pudding",
            "Previous track. My phone's flat", "Previous track. Why is the cat wet", "Skip this song. Your hair looks nice",
            "Play some rock. Did you take the bins out", "Play some rock. Mum is on the phone", "Play some rock. Where's the bottle opener",
            "Play some rock. You owe me twenty bucks", "Turn on do not disturb. How's the new job going", "Turn on do not disturb. The plumber charged a fortune",
            "Turn on do not disturb. We're out of toilet paper", "Turn on bluetooth. Does your mum know", "Turn on bluetooth. I can't believe they lost",
            "What's the time? You look tired", "What's the time? Is Tama coming with us", "What's the date? The gate's been left open",
            "Start the stopwatch. Who has the whistle", "Set a timer for 12 minutes. Did you walk the dog", "Set an alarm for 6am. Who drank all the milk",
        )

        val CHANGED_PLANS = listOf(
            "Set an alarm for 6:45am. Kim is dropping the car off so no rush", "Set an alarm for 6:45am. Let me see what the weather is doing", "Set an alarm for 6:45am. The conference is over",
            "Set an alarm for 6:45am. My roster changed", "Set an alarm for 6:45am. Sam said he would knock on the door", "Set an alarm for 6:45am. I'm getting a lift with Priya",
            "Set an alarm for 6:45am. We're off to the bach", "Set an alarm for 6:45am. The surgery rang and moved me", "Set an alarm for 6:45am. Better ask the wife",
            "Set an alarm for 6:45am. I'll sort the days out later", "Set an alarm for 6:45am. Is it a school day", "Set an alarm for 6:45am. Did they change my roster",
            "Set an alarm for 6:45am. Are they picking me up", "Set an alarm for 6:45am. Who's on the early run", "Set an alarm for 6:45am. What time does the train go",
            "Set an alarm for 6:45am. Has the exam been moved", "Set an alarm for 6:45am. Do you reckon that's enough sleep", "Set an alarm for 6:45am. When do the shops open",
            "Set an alarm for 6:45am. Are you getting the kids up", "Set an alarm for 6:45am. Is Dave doing mornings", "Set an alarm for 6:45am. Did he say Tuesday",
            "Set an alarm for 6:45am. Is everyone sleeping in", "Set an alarm for 6:45am. Where did I put the roster", "Set an alarm for 6:45am. Did she cancel the class",
            "Set an alarm for 6:45am. Hold your horses", "Set an alarm for 8. The dentist can only do the afternoon", "Set an alarm for 8. Nobody is going in",
            "Set an alarm for 8. They've closed the office", "Set an alarm for 8. Just checking with Lee", "Set an alarm for 8. The dog gets me up",
            "Set an alarm for 8. Course is cancelled", "Set an alarm for 8. Boss says work from home", "Set an alarm for 8. Finish your homework and then we'll see",
            "Set an alarm for 8. I might go for a run before", "Set an alarm for 8. Not while the baby's down", "Set an alarm for 8. My mate is driving",
            "Set an alarm for 8. The game is on late", "Set an alarm for 8. Have a think about the days", "Set an alarm for 8. Ana will text me",
            "Set an alarm for 8. The boat goes at high tide", "Set a timer for 15 minutes. Wait for the kettle", "Set a timer for 15 minutes. The chicken's still frozen",
            "Set a timer for 15 minutes. I haven't put them in", "Set a timer for 15 minutes. After this song", "Set a timer for 15 minutes. The label says otherwise",
            "Set a timer for 15 minutes. Nan does hers for ages", "Set a timer for 15 minutes. Mix the batter first", "Set a timer for 15 minutes. Once the pan's hot",
            "Set a timer for 15 minutes. Did you read the packet", "Set a timer for 15 minutes. Have you turned the oven on", "Set a timer for 15 minutes. Is she ready to start",
            "Set a timer for 15 minutes. Are they cooked", "Set a timer for 15 minutes. Are you happy with fifteen", "Set a timer for 15 minutes. What does the recipe say",
            "Set a timer for 15 minutes. Let her finish her turn", "Set a timer for 15 minutes. The microwave already has one", "Set a timer for 15 minutes. I'll shout when I'm set",
            "Set a timer for 15 minutes. Tell you what, I'll watch the clock", "Set a timer for 15 minutes. The coach wants shorter breaks", "Set a timer for 15 minutes. Get everyone sitting down",
        )

        val ORDINARY = listOf(
            // Joined commands.
            "Turn off the torch. Set a timer for 5 minutes.", "Turn off the torch and set a timer for 5 minutes", "Pause the music. Turn on the torch.", "Set an alarm for 7am. Turn on do not disturb.",
            "What's the time? What's the date?", "Turn on the torch, then start the stopwatch", "Set an alarm for 6am and another for 7am", "Volume down. Set a 10 minute timer.",
            "Turn off the torch. It's getting late.", "Set an alarm for 7am. I'm so tired.", "Turn off the torch. Thanks.", "Turn off the torch. Cheers mate.",
            "Turn off the torch, please.", "Hey Jandal, turn off the torch", "Turn off the torch. Text Mum I'm home.", "Set a timer for 5 minutes. Add eggs to my shopping list.",
            // Messages, calls, lists, notes, calendar.
            "Text Mum I'm on my way. See you soon.", "Text Sarah happy birthday. Hope you have a great day!", "Send a message to Dad saying I'm late. Traffic is bad.", "Email Tom about the meeting. He knows why.",
            "Call Mum. Is she home?", "Ring Dad. He's waiting.", "Add milk to my shopping list. We also need bread.", "Add eggs and flour to the shopping list. What else for pancakes?",
            "Put butter on my list. Who used the last of it?", "Make a note. The plumber comes on Friday.", "Note that the car needs oil. Dad said so.", "Create a list called camping. We go in January.",
            "Remind me to call the vet. She closes at 5.", "Remind me at 6pm to feed the cat. He gets grumpy.", "Add lunch with Tama to my calendar tomorrow at noon. Where should we go?", "What's on my calendar today? Am I free?",
            // Memory.
            "Remember my bike is blue. It's in the shed.", "Remember my gate code is 7719. What's the weather?", "Remember that Sarah likes tulips. Where can I buy some?", "My dog is called Max. He is a collie.",
            "Forget my shed code. I moved.", "Forget that I like tea. I drink coffee.", "What do you know about me? Be honest.", "What's my gate code? I forgot.",
            // Deleting.
            "Cancel my alarm. I'm awake.", "Delete all my alarms. Who set those?", "Cancel the timer. The eggs are done.", "Remove the pegs from my camping list. Tama got some.", "Delete the camping list. We went.",
            // Questions and talk.
            "What's the capital of Peru? Is it nice?", "Who wrote Dune? Was it a film?", "I'm bored. Tell me a joke.", "I'm sad. My cat died.", "How do I cook rice? I have a pot.",
            "Why is the sky blue? My daughter asked.", "Tell me about Napier. We're going there.", "I love summer. What should we do?", "Explain gravity. Keep it short.", "Is it going to rain? I have washing out.",
            "What's the weather? Should I take a coat?", "What's the weather in Taupo? We're driving up.", "Write a poem about the sea. Make it rhyme.", "Translate good morning to French. And to Spanish.",
            "Help me plan a party. It's for my son.", "Give me a pancake recipe. I have no eggs.", "What should I cook? I have chicken.", "My knee hurts. What can I do?", "Did you know bees dance? They do.",
            "I had a long day. Work was hard.", "You're funny. Do you like jokes?", "Good morning. How are you?", "Kia ora. What can you do?", "Thanks. You're great.",
            "Is my torch on? I can't tell.", "The torch is on. Why is that?", "I turned off the torch. Did it work?", "Did you turn off the torch? It looks on.", "Should I turn off the torch? Who needs it?",
            "How do I set an alarm? I'm new.", "I set a timer for 5 minutes. Did you see it?", "My alarm is set for 7. Is that right?", "What is a good timer app? I have an iPhone.", "The music is loud. Who chose this?",
            // Conditions, reports and quotes.
            "If it rains, turn on the torch. What do you think?", "When I get home turn on the wifi. Is that possible?", "He said turn off the torch. What did he mean?", "Translate this. Turn off the torch. Who's there?",
            "Don't turn off the torch. Who said that?", "Never play jazz. I hate it.", "Say turn off the torch in Māori. How is it said?", "She told me to set an alarm. Why?",
            // Commands that are not easy to undo, or not known.
            "Turn on the oven. What's for dinner?", "Lock the front door. Did you hear that?", "Open the camera. Smile everyone!", "Navigate to Taupo. How far is it?", "Find a cafe near me. I need coffee.",
            "Dim the lights. The movie starts.", "Open Spotify. Who's playing tonight?", "Plan my meals. We are four.", "Set the table. Dinner is ready.", "Stop it. You're hurting me.",
            // The user goes on about the command.
            "Turn on the torch. It's dark in here.", "Set a timer for 5 minutes. I'm making tea.", "Play some jazz. I like it slow.",
        )
    }
}
