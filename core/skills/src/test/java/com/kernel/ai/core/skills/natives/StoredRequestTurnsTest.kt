package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2922. The sentences were written before the first run. Each is routed by the real router and stored as the chat stores it. */
class StoredRequestTurnsTest {

    private val send = Regex("^(?:Tell|Text|Email|Message|Send) ")
    private val router = QuickIntentRouter()
    private var ids = 0

    private fun message(role: String, text: String, toolCallJson: String? = null, excluded: Boolean = false) =
        MessageEntity("m${ids++}", "c", role, text, null, ids.toLong(), toolCallJson = toolCallJson, indexExcluded = excluded)

    private fun call(skill: String, request: String, isSuccess: Boolean = true) =
        JSONObject(mapOf("skillName" to skill, "requestJson" to request, "resultText" to "", "isSuccess" to isSuccess)).toString()

    private val lightsOn = call("run_intent", "{intent_name=toggle_flashlight_on}")

    /** The replies of a turn, or null when the router leaves it to the model. */
    private fun replies(text: String): List<MessageEntity>? {
        fun ran(intent: QuickIntentRouter.MatchedIntent) = message("assistant", "Done.", call(intent.intentName, intent.params.toString()))
        return when (val route = router.route(text)) {
            is RouteResult.RegexMatch -> listOf(ran(route.intent))
            is RouteResult.ClassifierMatch -> listOf(ran(route.intent))
            is RouteResult.NeedsSlot ->
                listOf(message("assistant", "What time?", StoredRequestTurns.messageCall(route.intent.intentName, route.intent.params), excluded = true))
            is RouteResult.Clauses -> route.clauses.mapNotNull { (it.result as? RouteResult.RegexMatch)?.intent?.let(::ran) }
                .ifEmpty { listOf(message("assistant", "Okay, I haven't done anything.", excluded = true)) }
            is RouteResult.FallThrough -> null
        }
    }

    /** [text] is left out of the summary. */
    private fun isLeftOut(text: String, replies: List<MessageEntity>?): Boolean {
        val turn = listOf(message("user", text, excluded = replies != null)) + (replies ?: listOf(message("assistant", "Sure.")))
        return StoredRequestTurns().find(turn).isNotEmpty()
    }

    /** What the router leaves to the model gets the model's call: a text with its body, or any action. */
    private fun keptOf(requests: List<String>) = requests.filterNot { text ->
        val body = text.substringAfter(' ').substringAfter(' ')
        val sent = call("run_intent", "{intent_name=send_sms, message=$body}").takeIf { send.containsMatchIn(text) }
        isLeftOut(text, replies(text) ?: listOf(message("assistant", "Done.", sent ?: lightsOn)))
    }

    /** As the router stores the turns, and for those with a request also as a model turn with an action. */
    private fun lostOf(facts: List<String>) =
        facts.filter { isLeftOut(it, replies(it)) } union facts.take(45).filter { isLeftOut(it, listOf(message("assistant", "Done.", lightsOn))) }

    @Test
    fun `a request with a tool call is left out`() {
        assertEquals(emptyList<String>(), keptOf(requests))
    }

    @Test
    fun `a later request with a tool call is left out`() {
        assertEquals(emptyList<String>(), keptOf(laterRequests))
    }

    @Test
    fun `a turn that says more stays whole, also when the model acted on it`() {
        // The router opens an app for it.
        assertEquals(setOf("Open water swimmer"), lostOf(facts))
    }

    @Test
    fun `a later turn that says more stays whole`() {
        // The first is the text to Ana, as the router stored it. For the others it plays music and starts a call.
        assertEquals(setOf("Text Ana that I'm late. My car is a Corolla.", "Play therapist at a school", "Call options trader for a bank"), lostOf(laterFacts))
    }

    @Test
    fun `a text to a long name is left out, and a fact beside it stays`() {
        fun reply(contact: String, message: String) =
            listOf(message("assistant", "SMS composer opened.", StoredRequestTurns.messageCall("send_sms", mapOf("contact" to contact, "message" to message))))
        assertEquals(true, isLeftOut("Text Stephen Haleworth I'm running late", reply("Stephen Haleworth", "I'm running late")))
        assertEquals(true, isLeftOut("Text Mary Jane Watson I'm late", reply("Mary Jane Watson", "I'm late")))
        assertEquals(true, isLeftOut("Text Mary Jane Watson that we won", reply("Mary Jane Watson", "we won")))
        assertEquals(false, isLeftOut("Text Mary Jane Watson I'm late, she's my boss", reply("Mary Jane Watson", "I'm late")))
        assertEquals(false, isLeftOut("Text Ana I'm late, I'm a nurse", reply("Ana", "I'm late")))
        assertEquals(null, StoredRequestTurns.messageCall("set_alarm", mapOf("time" to "05:00")))
    }

    @Test
    fun `a fact that repeats words of the message stays, in the router's call and in the model's`() {
        fun replies(contact: String, message: String): List<List<MessageEntity>> {
            val params = JSONObject(mapOf("contact" to contact, "message" to message))
            val model = call("run_intent", JSONObject(mapOf("intent_name" to "send_sms", "parameters" to params)).toString())
            val router = StoredRequestTurns.messageCall("send_sms", mapOf("intent_name" to "send_sms", "contact" to contact, "message" to message))
            return listOf(model, router).map { listOf(message("assistant", "Done.", it)) }
        }
        fun leftOut(text: String, contact: String, message: String) = replies(contact, message).map { isLeftOut(text, it) }
        val yes = listOf(true, true)
        val no = listOf(false, false)
        assertEquals(no, leftOut("Text Mum I'm running late, I'm running the Auckland marathon", "Mum", "I'm running late"))
        assertEquals(no, leftOut("Tell Ana I'm off work, I'm off dairy too", "Ana", "I'm off work"))
        assertEquals(yes, leftOut("Tell Ana I'm off work", "Ana", "I'm off work"))
        assertEquals(yes, leftOut("Text Mum Mum is late, we wait", "Mum", "Mum is late, we wait"))
        assertEquals(yes, leftOut("Text Mary Jane Watson I'm late", "Mary Jane Watson", "I'm late"))
        // The contact is not in an answer, so the longest run is taken out.
        assertEquals(yes, leftOut("I'm running late", "Mum", "I'm running late"))
        assertEquals(no, leftOut("I'm running late, I'm running the Auckland marathon", "Mum", "I'm running late"))
    }

    @Test
    fun `without a tool call every turn stays`() {
        assertEquals(emptyList<String>(), requests.filter { isLeftOut(it, null) })
    }

    @Test
    fun `a look-up and a save stay, a failed action and an answer the app asked for do not`() {
        val text = "Get the lounge nice and dark"
        fun reply(call: String?, excluded: Boolean = false) = listOf(message("assistant", "Reply.", call, excluded))
        assertEquals(false, isLeftOut(text, reply(call("get_weather", "{location=Nelson}"))))
        assertEquals(false, isLeftOut(text, reply(call("save_memory", "{content=$text}"))))
        assertEquals(true, isLeftOut(text, reply(call("run_intent", "{\"intent_name\":\"toggle_flashlight_on\"}", isSuccess = false))))
        assertEquals(true, isLeftOut("5am", reply(null, excluded = true)))
        assertEquals(true, isLeftOut("I'm running late", reply(call("send_sms", "{contact=Mum, message=I'm running late}"))))
        assertEquals(false, isLeftOut("5am, I start my new job tomorrow", reply(call("set_alarm", "{time=05:00}"))))
    }

    @Test
    fun `a turn with a save stays whole, also when the save failed`() {
        for (save in listOf("save_memory", "save_important_date")) {
            for (isSuccess in listOf(true, false)) {
                val replies = listOf(message("assistant", "Done.", lightsOn), message("assistant", "Reply.", call(save, "{content=bins on Tuesday}", isSuccess)))
                assertEquals(false, isLeftOut("Turn on the torch and remember bins on Tuesday", replies), "$save $isSuccess")
            }
        }
    }

    @Test
    fun `with two calls a further part is a request only when one of them holds it`() {
        val two = listOf(message("assistant", "Done.", call("set_timer", "{duration_seconds=300}")), message("assistant", "Added.", call("add_to_list", "{item=milk}")))
        assertEquals(true, isLeftOut("Set a timer for 5 minutes, add milk to the list", two))
        val lost = listOf("Set a timer and add milk to the list, new job at the bakery", "Set a timer, add milk, new job at the bakery", "Set a timer, add milk, cataracts")
        assertEquals(emptyList<String>(), lost.filter { isLeftOut(it, two) })
    }

    @Test
    fun `long input stays fast`() {
        for (unit in listOf("i ", "the lights ", ", ", "text sam ", "\u2019", "please ")) {
            val text = unit.repeat(1_000 / unit.length)
            val start = System.nanoTime()
            isLeftOut(text, listOf(message("assistant", "Done.", call("send_sms", "{contact=Sam, message=$text}"))))
            assertTrue(System.nanoTime() - start < 1_000_000_000L, "slow on \"$unit\"")
        }
    }

    private val requests = listOf(
        "Set an alarm for 5:45 tomorrow",
        "Wake me up at half past six",
        "Set a timer for 90 seconds",
        "Set a 20 minute timer called rice",
        "Stop the timer",
        "Turn off my 6:30 alarm",
        "Remind me to water the garden this evening",
        "Remind me to pay the rent on the first",
        "Remind me to text Mere at lunchtime",
        "Remind me at 4 to defrost the chicken",
        "Add yoghurt to my shopping list",
        "Add apples, pears and grapes to the shopping list",
        "Add shampoo and toothpaste to my shopping list",
        "Put batteries on my shopping list",
        "Add flour, sugar, eggs and baking powder to my shopping list",
        "Make a list called hiking gear",
        "Take cheese off the shopping list",
        "Switch the torch off",
        "Turn on the hallway light",
        "Turn off the kitchen light, thanks",
        "Turn the volume down",
        "Volume to 60 percent",
        "Turn the brightness down",
        "Turn off do not disturb",
        "Turn on wifi please",
        "Turn bluetooth off",
        "Play some Bic Runga",
        "Play Lorde on YouTube Music",
        "Resume the music",
        "Skip this track please",
        "Play some jazz in the lounge",
        "Call Mum",
        "Phone Uncle Ray",
        "Text Hana I'll be ten minutes late",
        "Text Dad good luck today, thinking of you",
        "Tell Josh the gate is open",
        "Send Lani a text saying we're on our way",
        "Email Tom I'm sick today",
        "Navigate to the closest pharmacy",
        "Get directions to Te Papa",
        "Open YouTube",
        "Open the calculator",
        "Schedule a dentist appointment for Wednesday at 2",
        "Put yoga on my calendar for Thursday at 6pm",
        "Add an event called school fair on Sunday at 11",
        "Okay, set an alarm for 9",
        "Please turn the fan off, Jandal",
        "Would you set a reminder to feed the fish",
        "I want a timer for 12 minutes",
        "Set an alarm for 7 and a timer for 5 minutes",
    )

    /** The first 45 hold a request too. */
    private val facts = listOf(
        "Add tomatoes to the list, my partner grows the rest",
        "Set an alarm for 5:30, rowing practice before work",
        "Remind me to pick up Noa, she's at gymnastics",
        "Turn off the TV, the kids have exams",
        "Wake me at 7, big interview at Fonterra",
        "Play some reggae, Mum met Bob Marley once",
        "Set a timer for 15 minutes. Our oven runs hot.",
        "Cancel the gym alarm, torn hamstring",
        "Add tofu since we stopped eating meat",
        "Turn on the lamp, poor eyesight",
        "Ring Uncle Ray. He turned 80 today.",
        "Add Lupe to my contacts, she's our new nanny",
        "set an alarm for 6 my flight to Apia leaves at 9",
        "turn the heater on the baby has a cold",
        "Turn it down - my flatmate is asleep",
        "I'm hosting Diwali. Add sparklers to the shopping list.",
        "We have a newborn, turn the volume down",
        "Off to uni in Dunedin tomorrow, wake me at 5",
        "Remind me at 8 to do my stretches, slipped disc",
        "Set a timer for the dumplings, a recipe from my gran in Xi'an",
        "Open the camera, our garden won a prize",
        "Add chicken feed to the list. Six hens now!",
        "Set an alarm for 3am, driving my son to the airport",
        "Navigate to the temple, we volunteer there",
        "Turn the lights off, sensory overload with my autism",
        "Remind me to email Tess, my thesis supervisor",
        "Create a list called wedding, big day in February",
        "Can you start a timer for 30 minutes? I'm marking Year 9 essays.",
        "Remind me to cancel Netflix because I lost my job",
        "Stop the music, Dad's on oxygen and needs rest",
        "Add formula, triplets drink a lot",
        "Schedule a vet visit for Thursday, Milo is diabetic",
        "Set an alarm for 10, no work on Mondays for me",
        "Ok Jandal, dim the lights, eye surgery yesterday",
        "Delete the school run alarm, both girls catch the bus now",
        "Play Six60, saw them live in Hamilton",
        "Add lentils to my list, vegetarian household",
        "Remind me on Friday that my visa expires",
        "Turn the brightness up, cataracts",
        "Set a reminder for Nani's birthday, turning 90",
        "Skip this track, my ex loved it",
        "Add sugar free jam, diabetes runs in the family",
        "Would you wake me at 4? I bake bread for the market.",
        "Turn on the fan, menopause is brutal",
        "Set a timer for an hour, piano lesson with my student",
        "Call me Tee",
        "I'm a paramedic",
        "My horse is called Nugget",
        "We rent in Petone",
        "Vegan since 2015",
        "I never learned to drive",
        "My cousin lives in Lagos",
        "Raised by my aunt in Tokoroa",
        "Our boat is called Second Wind",
        "I sing in a choir",
        "My mother taught Latin",
        "Open water swimmer",
        "I'm scared of heights",
        "Set theory was my PhD topic",
        "Colour blind, red and green",
        "I speak Tamil with my kids",
        "Call centres make me anxious",
        "My manager is Tevita",
        "Twins run in our family",
        "I cancelled the gym because of my knee",
        "Remember my locker is number 14",
        "Timers never work for me",
        "My favourite food is laksa",
        "I cycle to Seaview daily",
        "Reminders from my mum are enough",
    )

    /** Written after the rule. The one change since its first run: "on call at the fire station" is no longer taken for a detail. */
    private val laterRequests = listOf(
        "Set an alarm for 6:50 on Monday",
        "Wake me at five thirty",
        "Set a timer for two hours",
        "Set a timer called pasta for 9 minutes",
        "Pause the timer",
        "Cancel all my alarms",
        "Remind me to feed the cat tonight",
        "Remind me to renew the car rego on Thursday",
        "Remind me to ring Pita after lunch",
        "Remind me at 7 to turn the oven off",
        "Add honey to the shopping list",
        "Add carrots, onions and potatoes to my shopping list",
        "Add dish soap and sponges to the shopping list",
        "Put washing powder on the shopping list",
        "Add ham, cheese, wraps and lettuce to the shopping list",
        "Create a list called Christmas gifts",
        "Remove milk from the shopping list",
        "Turn the flashlight on",
        "Turn off the lounge light please",
        "Turn on the porch light",
        "Volume up",
        "Set the volume to 25 percent",
        "Set brightness to 70",
        "Turn do not disturb on",
        "Turn off bluetooth please",
        "Turn wifi off",
        "Play some Stan Walker",
        "Play Marlon Williams on Spotify please",
        "Stop playing",
        "Back to the one before",
        "Play something relaxing",
        "Call Aroha on speaker",
        "Ring the doctor",
        "Text Kahu I'll pick you up at 4",
        "Text Nan thanks for dinner, it was lovely",
        "Message Ben saying the game is off",
        "Tell Mia I'm outside",
        "Email Sue I'll send the form tomorrow",
        "Navigate to Wellington Hospital",
        "Directions to the nearest supermarket",
        "Open Netflix",
        "Open my calculator",
        "Schedule a car service for Friday at 9",
        "Add piano lesson to my calendar on Wednesday at 4pm",
        "Create an event called book club on Tuesday at 7",
        "Jandal, set an alarm for 10 please",
        "Could you turn the lamp off",
        "Can I get a timer for 3 minutes",
        "I need an alarm for 4pm",
        "Turn on the fan and turn off the lights",
    )

    private val laterFacts = listOf(
        "Add oysters to the list, my husband dives for them",
        "Set an alarm for 6, half marathon training",
        "Remind me to buy a card, Mum and Dad's ruby wedding",
        "Turn off the radio, tinnitus",
        "Wake me at 8, I had a late shift at the pub",
        "Play some country, Dad raised me on it",
        "Set a timer for 9 minutes. My eggs go hard, never soft.",
        "Cancel the football reminder, our coach quit",
        "Add soy milk as my stomach can't take dairy",
        "Turn on the light, macular degeneration",
        "Call Nana. She lost her husband in May.",
        "Add Ropata to my contacts, he fixes our boat",
        "set an alarm for 5 my ferry to Picton goes at 7",
        "remind me to walk Duke he pulls on the lead",
        "Turn the music off - our toddler naps at noon",
        "I'm vegetarian. Put halloumi on the shopping list.",
        "We moved to Timaru last week, remind me to redirect the mail",
        "Bad back, set a timer for my stretches",
        "Remind me at 10 to check my sugar, type 1 since I was four",
        "Set a timer for the bread, sourdough every Sunday",
        "Open the camera, first snow at our place in Wanaka",
        "Add hay to the list. The ponies are hungry.",
        "Set an alarm for 2am, on call at the fire station",
        "Navigate to the marae, tangi for my koro",
        "Turn the lights down, epilepsy",
        "Text Ana that I'm late. My car is a Corolla.",
        "Create a list called baby, due in April",
        "Can you set an alarm for 7? Graduation is tomorrow!",
        "Remind me to phone Work and Income because I'm on a benefit",
        "Stop the timer, burnt the pie again",
        "Add wet wipes, two under two",
        "Schedule a physio visit for Friday, broken collarbone",
        "Set an alarm for 11, students like me sleep in",
        "Hey Jandal, turn the volume up, hearing aid is broken",
        "Delete the 5am alarm, we sold the farm",
        "Play Split Enz, my first concert",
        "Add mushrooms to my list, wife is vegan",
        "Remind me tomorrow that my son sits his licence",
        "Dim the lights, concussion from rugby",
        "Set a reminder for Leilani's birthday, my god-daughter",
        "Next song, this one was our wedding dance",
        "Add plasters, haemophilia in the family",
        "Could you wake me at 5? Crayfish season starts.",
        "Turn on the heater, Raynaud's",
        "Set a timer for 40 minutes, therapy call with Dr Singh",
        "Call me Fitz",
        "I'm an electrician",
        "My parrot is called Mango",
        "We own a dairy in Bluff",
        "Coeliac, diagnosed at 30",
        "I'm not on Facebook",
        "My uncle lives in Suva",
        "Born in Apia",
        "Our house is off grid",
        "I paint miniatures",
        "My gran spoke Gaelic",
        "Play therapist at a school",
        "I'm afraid of needles",
        "Open mic nights are my thing",
        "Deaf in my left ear",
        "I teach te reo to adults",
        "Alarm bells ring when my ex calls",
        "My landlord is Mrs Chen",
        "Father of five",
        "I set my alarm early because I row",
        "Don't forget I park in bay 9",
        "Call options trader for a bank",
        "My favourite fruit is feijoa",
        "I commute from Levin",
        "Messages from my ex upset me",
    )
}
