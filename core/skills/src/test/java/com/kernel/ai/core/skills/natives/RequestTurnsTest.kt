package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.dao.MessageDao
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.repository.MemoryRepository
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

    private fun said(vararg messages: MessageEntity) = RequestTurns().statements(messages.toList())

    @Test
    fun `no request turn is read as a fact`() {
        assertEquals(40, requests.size)
        assertEquals(emptyMap<String, List<String>>(), requests.associateWith { said(*turn(it).toTypedArray()) }.filterValues { it.isNotEmpty() })
    }

    @Test
    fun `a fact in or beside a request is kept`() {
        assertEquals(60, facts.size)
        val lost = facts.filter { (text, fact) -> said(*turn(text).toTypedArray()).none { fact in it } }
        // These words went into the text to Dad, so they count as his.
        assertEquals(listOf("Text Dad I'm on my way. By the way, I got engaged last night!"), lost.map { it.first })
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
        assertEquals(listOf("I got engaged last night!"), sent("I'm on my way"))
        // It was not sent, so nothing says which words were for Dad.
        assertEquals(emptyList<String>(), said(message("user", text), message("assistant", "I can't do that.")))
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
    fun `an introduction keeps all but the request`() {
        assertEquals("I'm Nick, I live in Otaki. Keep it brief with me.", RequestTurns.withoutRequests("I'm Nick, I live in Otaki. Set an alarm for 7. Keep it brief with me."))
        assertEquals("", RequestTurns.withoutRequests("Remind me to walk the dog"))
        // The same lines run on the phone's ICU engine in SavedMemoryGroundingDeviceTest.
        assertEquals("i start my new job tomorrow", RequestTurns.withoutRequests("set an alarm for 5pm i start my new job tomorrow, let Sam know"))
        assertEquals("Play rehearsals start in May", RequestTurns.withoutRequests("Navigate to the hall. Play rehearsals start in May"))
        assertEquals("call me Nicko", RequestTurns.withoutRequests("I'd like a timer, call me Nicko"))
        assertEquals("", RequestTurns.withoutRequests("I need you to text Sam I'm late"))
        val intro = "Nick here, call me Nicko. Wife's Jo, kids are Ana & Ben — I’m a sparky. Tell me things straight."
        assertEquals(intro, RequestTurns.withoutRequests(intro))
    }

    @Test
    fun `long input stays fast`() {
        for (unit in listOf("i ", "so i ", "text ", ", ", "call me ", "set an alarm for 5 ", "\u2019", "forget ")) {
            val text = unit.repeat(1_000 / unit.length)
            val start = System.nanoTime()
            RequestTurns.withoutRequests(text)
            assertTrue(System.nanoTime() - start < 2_000_000_000L, "slow on \"$unit\"")
        }
    }

    /** Written after the rules. The first run, before any change for them, leaked 4 of the 20 requests and lost 1 of the 20 facts. */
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
        assertEquals(emptyMap<String, List<String>>(), laterRequests.associateWith { said(*turn(it).toTypedArray()) }.filterValues { it.isNotEmpty() })
        val lost = laterFacts.filter { (text, fact) -> said(*turn(text).toTypedArray()).none { fact in it } }
        assertEquals(listOf("Text Mum happy birthday. She turns 70 today."), lost.map { it.first })
    }

    @Test
    fun `a request to keep a fact beside an action is kept, and one for someone else is not`() {
        assertEquals(listOf("the bins go out on Tuesday, keep that in mind"), said(*turn("the bins go out on Tuesday, keep that in mind, and set a timer for 5 minutes").toTypedArray()))
        assertEquals("remember the bins go out on Tuesday", RequestTurns.withoutRequests("Turn on the torch and remember the bins go out on Tuesday"))
        assertEquals("Put in your memory that my sister is Ana", RequestTurns.withoutRequests("Put in your memory that my sister is Ana"))
        assertEquals("", RequestTurns.withoutRequests("Text Mum don't forget I'm late"))
    }

    @Test
    fun `the model cannot save a request as a memory`() = runTest {
        val dao = mockk<MessageDao>(relaxed = true)
        val memories = mockk<MemoryRepository>(relaxed = true) {
            every { observeEpisodicMemories() } returns flowOf(emptyList())
        }
        val check = SavedMemoryCheck(dao, memories, mockk(relaxed = true))
        suspend fun verdict(memory: String, said: String): SavedMemoryVerdict {
            coEvery { dao.getModelFacingByConversation("c") } returns listOf(message("user", said))
            return check.verdict(memory, "c", "Nick")
        }
        assertEquals(SavedMemoryVerdict.NOT_SAID, verdict("Nick's dog is not named Biscuit", "forget that my dog is called Biscuit"))
        assertEquals(SavedMemoryVerdict.NOT_SAID, verdict("Nick asked to be reminded to walk the dog", "Remind me to walk the dog"))
        assertEquals(SavedMemoryVerdict.NOT_SAID, verdict("Nick is late", "text Sam I'm late"))
        assertEquals(SavedMemoryVerdict.SUPPORTED, verdict("Nick's sister is vegan", "Add my sister to the guest list, she's vegan"))
        assertEquals(SavedMemoryVerdict.SUPPORTED, verdict("Nick is vegan", "Add oat milk to my list, I'm vegan"))
        assertEquals(SavedMemoryVerdict.SUPPORTED, verdict("The bins go out on Tuesday", "Set a timer for 5 minutes and remember the bins go out on Tuesday"))
    }
}
