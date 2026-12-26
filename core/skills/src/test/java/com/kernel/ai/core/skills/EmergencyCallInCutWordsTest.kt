package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #3127: speech recognition can fail after any word, so every sentence here is cut after each of its words. Only a call verb with an
 * emergency number or service behind it may open the dialler. All other words are left for the user to check.
 */
class EmergencyCallInCutWordsTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun cuts(sentence: String): List<String> {
        val words = sentence.split(" ")
        return words.indices.map { words.take(it + 1).joinToString(" ") }
    }

    private fun calls(text: String) = router.emergencyCallInCutWords(text) != null

    private val ordinary = listOf(
        "111 divided by 3", "111 Main Street is my new address", "111 grams of sugar in ounces", "one one one is a palindrome",
        "999 dollars in euros", "nine nine nine plus one", "911 Porsche top speed", "911 is my favourite car", "000 is not a valid pin",
        "112 miles in kilometres", "112 divided by 4", "triple one is three digits",
        "emergency contacts should be saved on paper", "emergency plumber near me", "emergency kit checklist for an earthquake",
        "emergency services week is in September", "emergency exit signs are green", "help me write an email to my landlord",
        "help me with my homework", "police cars are blue and yellow", "police academy is a funny film", "ambulance officers work long shifts",
        "ambulance is spelled with an e", "fire brigade museum opening hours", "the police came to our school today",
        "the ambulance took ages last week", "I need an ambulance costume for the play", "I need the police report by Friday",
        "remind me to call the police about the noise tomorrow", "remind me to call 111 about my fine", "add call the police to my to do list",
        "don't call the police about the party", "never call 111 for a joke", "what happens if I call 111 by mistake",
        "my sister wants to call the police about her neighbour", "he said he would call an ambulance yesterday",
        "I called the police last night about the noise", "call mum about dinner on Sunday", "call Polly about the netball",
        "ring the dentist tomorrow morning", "call 1 800 flowers", "phone Anne about the boat",
        "set a timer for 111 seconds", "play 911 by Lady Gaga", "text Sam that the police are outside", "turn on the torch",
        "add 999 to 111", "what is the number for the police", "note that the fire engine was red", "navigate to the police station",
        "remind me to contact the police about my statement", "who do I contact 111 or the doctor", "save a contact 111 Taxis",
        "the best contact police have is my brother", "don't contact the police about the party", "what is the contact number for the police",
    )

    @Test
    fun `an ordinary sentence cut after any word opens nothing`() {
        assertTrue(ordinary.size >= 40)
        val opened = ordinary.flatMap(::cuts).filter(::calls)
        assertEquals(emptyList<String>(), opened)
    }

    /** The words up to and with the target, then what is said after it. */
    private val callsForHelp = listOf(
        "call 111" to "my dad fell down the stairs", "call 111" to "he's choking", "please call 111" to "right now", "ring 111" to "please",
        "dial 111" to "now", "phone 111" to "quick", "call one one one" to "now please", "call triple one" to "someone is hurt",
        "call 911" to "there's a fire", "call 999" to "please", "call 000" to "now", "call 112" to "quickly",
        "call an ambulance" to "my mum can't breathe", "please call an ambulance" to "quickly", "ring the police" to "someone's in the house",
        "call the police" to "now", "call the fire brigade" to "the kitchen is on fire", "call emergency" to "services please",
        "help call 111" to "please", "Jandal call the police" to "please", "can you call an ambulance" to "please",
        "he's not breathing call 111" to "now", "quick call an ambulance" to "she collapsed", "phone the ambulance" to "now",
        "contact 111" to "please", "contact the police" to "now",
    )

    @Test
    fun `a call for help opens the dialler as soon as the target was heard, and not before`() {
        assertTrue(callsForHelp.size >= 20)
        val problems = callsForHelp.flatMap { (request, rest) ->
            cuts(request).dropLast(1).filter(::calls).map { "too early: $it" } +
                (listOf(request) + cuts(rest).map { "$request $it" }).filterNot(::calls).map { "missed: $it" }
        }
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    fun `the call names the target and only the dialler`() {
        val intent = router.emergencyCallInCutWords("please call the police now")
        assertNotNull(intent)
        assertEquals("make_call", intent!!.intentName)
        assertEquals(mapOf("contact" to "the police", "dialler_only" to "true"), intent.params)
    }

    /** Accepted: the words heard are a whole call for help. The dialler opens and the user sees that it is not what they meant. */
    @Test
    fun `an ordinary call cut where it is a whole call for help opens the dialler`() {
        assertEquals(listOf("call the police"), cuts("call the police station").filter(::calls))
        assertEquals(listOf("call emergency"), cuts("call emergency plumbers").filter(::calls))
        assertTrue(calls("Text Dave call 111"))
    }

    @Test
    fun `words dictated into a message are a call only when they are nothing else`() {
        assertNull(router.emergencyCallInCutWords("tell him to call the police", answerTo = "message"))
        assertNotNull(router.emergencyCallInCutWords("call the police", answerTo = "message"))
    }

    // #2877: these are the free-text questions a stall can cut off.
    @Test
    fun `a call for help said to a free-text question is found, an ordinary answer is not`() {
        listOf("item", "content", "message", "body", "subject", "title", "label").forEach { slot ->
            listOf("Call 111", "contact 111", "call an ambulance", "please call 111 now").forEach {
                assertNotNull(router.emergencyCallInCutWords(it, answerTo = slot), "$slot: $it")
            }
            listOf("Check the test", "Call", "call mum", "tell him to contact the police").forEach {
                assertNull(router.emergencyCallInCutWords(it, answerTo = slot), "$slot: $it")
            }
        }
    }

    // #2877: the wake word and the voice pop-up hand on text. The text must reach the dialler and no contact.
    @Test
    fun `the command for a cut call names only an emergency number and routes to that call`() {
        val commands = callsForHelp.map { (request, _) -> request to router.cutCallCommand(request) }
        assertEquals("call 111", router.cutCallCommand("call the police"))
        assertEquals("call 999", router.cutCallCommand("call 999"))
        commands.forEach { (request, command) ->
            assertTrue(command != null && Regex("call (111|112|000|911|999)").matches(command), "$request: $command")
            val intent = (router.route(command!!) as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("make_call" to command.removePrefix("call "), intent.intentName to intent.params["contact"], request)
        }
        assertEquals(emptyList<String>(), ordinary.filter { router.cutCallCommand(it) != null })
    }
}
