package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #3031 device check (ICU). The emergency call patterns run under Android's regex engine. This only routes text: no skill
 * runs, so no dialler opens and nothing is called.
 *
 * Run with am instrument, never a Gradle connected task (see .docs/agents/validation.md).
 */
@RunWith(AndroidJUnit4::class)
class RouterEmergencyCallDeviceTest {

    private val router = QuickIntentRouter()

    private fun contactOf(phrase: String): String? = router.route(phrase)
        .let { (it as? RouteResult.Clauses)?.emergencyCall ?: it as? RouteResult.RegexMatch }?.intent?.takeIf { it.intentName == "make_call" }?.params?.get("contact")

    @Test
    fun emergencyTargetsLoseTheWordsAroundThem() {
        listOf("Call 111. Now!", "Call 111, he's choking.", "Call 111. He's not breathing.", "can you call 111?", "phone one one one", "Help! Call 111!")
            .forEach { assertEquals(it, "111", contactOf(it)) }
        assertEquals("an ambulance", contactOf("Call an ambulance. He's not breathing."))
    }

    @Test
    fun spokenNumbersAsTheVoiceNormaliserWritesThem() {
        listOf("ring triple 1", "call 1 double 1", "call 1:11", "call double 1 1", "ring triple one", "call one eleven", "call +64 111", "call 0064 111")
            .forEach { assertEquals(it, "111", contactOf(it)) }
        assertEquals("000", contactOf("call triple 0"))
    }

    @Test
    fun aCallOrANeedAtTheEndIsEnough() {
        listOf("he's not breathing call 111", "Dad's having a heart attack, call 111", "someone call 111", "yes, call 111", "I need to call 111", "stop the music call 111")
            .forEach { assertEquals(it, "111", contactOf(it)) }
        listOf("I need an ambulance", "get me an ambulance", "Help! I need an ambulance!").forEach { assertEquals(it, "an ambulance", contactOf(it)) }
    }

    @Test
    fun wordsThatOnlyMentionACallAreNotOne() {
        listOf(
            "I forgot to call 111", "there's no need to call 111", "I don't need an ambulance", "I need the police report", "do we need an ambulance",
            "if it gets worse call 111", "remind me to call 111", "Translate this: Help! Call an ambulance!", "he yelled call the police",
        ).forEach { assertFalse(it, router.isEmergencyCall(it)) }
    }

    @Test
    fun dictatedMessagesKeepTheirWords() {
        for (lead in listOf("", "Please ", "Hey Jandal ", "Can you ")) {
            for (text in listOf("text Sam he fell. I need an ambulance.", "text Mum I'm hurt. I need the police.", "send a message to Sam saying we've crashed. We need the police.")) {
                val result = router.route(lead + text)
                val intent = (result as? RouteResult.RegexMatch)?.intent
                assertEquals(lead + text, "send_sms", intent?.intentName)
                assertTrue(lead + text, Regex("I need|We need").containsMatchIn(intent?.params?.get("message").orEmpty()))
            }
            assertFalse(router.isEmergencyCall(lead + "email Sam the car crashed. We need the police."))
        }
    }

    @Test
    fun aNeedWithNoPunctuation() {
        listOf("dad fell i need an ambulance", "he isn't breathing i need an ambulance").forEach { assertEquals(it, "an ambulance", contactOf(it)) }
        assertEquals("the police", contactOf("help me please i need the police now"))
        listOf("do you think I need an ambulance", "I'm not sure if I need an ambulance", "in the game I need the police").forEach { assertFalse(it, router.isEmergencyCall(it)) }
    }

    @Test
    fun theWholeMessageIsACryForHelp() {
        listOf("Emergency!", "It's an emergency", "Emergency call", "Send help", "Call for help").forEach { assertEquals(it, "emergency services", contactOf(it)) }
        listOf("111", "111 now", "one one one", "triple one", "If you can hear me, call 111").forEach { assertEquals(it, "111", contactOf(it)) }
        listOf("Emergency plumber", "What is an emergency", "111 times 5", "111 Queen Street").forEach { assertNull(it, contactOf(it)) }
        assertFalse(router.isEmergencyCall("If you can hear me, call Mum"))
        listOf("111", "emergency").forEach { assertFalse(it, router.isEmergencyCall(it, answerTo = "contact")) }
    }

    @Test
    fun aCallInOnePartOfAJoinedRequest() {
        listOf(
            "he's not breathing call 111 and turn on the torch", "text Mum and call 111", "what's the weather and then call 111 he's choking",
            "Don't touch him, call 111 and turn on the torch", "turn on the torch and also give 111 a call please", "turn on the torch and call 111. No!",
        ).forEach { assertEquals(it, "111", contactOf(it)) }
        assertEquals("the police", contactOf("give the police a call and turn on the torch"))
        listOf(
            "don't call 111 and turn on the torch", "turn on the torch and call 111. No, don't.", "turn on the torch and add lock up and call 111 to my list",
            "if there's a fire get out and call 111", "send mum a message saying get out and call 111",
        ).forEach { assertFalse(it, router.isEmergencyCall(it)) }
    }

    /** #3064: the patterns of EmergencyFirst. */
    @Test
    fun onlyTheCallOfASentenceRuns() {
        mapOf(
            "turn on the torch and call 111" to "111", "text Sam Wilson and call 111" to "111", "turn on the torch and call triple nought" to "000",
            "he said run and he's got a knife call 111" to "111", "when I came in he was on the floor call 111" to "111", "I said call 111 and turn on the torch" to "111",
            "he told me to run and call 111" to "111", "Jo said call 111 he's not breathing" to "111", "call the pigs to 5 Main Street" to "the pigs",
            "turn on the torch get me an ambulance" to "an ambulance", "I need an ambulance turn on the torch" to "an ambulance", "111 and turn on the torch" to "111",
            "He told me to get out, call the police" to "the police", "how do I do CPR call 111" to "111", "where am I call the police" to "the police",
            "when Mum fell she hit her head call an ambulance" to "an ambulance", "call 111 if he comes back he'll kill me" to "111",
            "if you're there call 111" to "111", "text Mum call 111" to "111", "call 111 and add milk to the shopping list" to "111",
            "I'll open the door and you call 111" to "111", "turn on the torch and call 111 oh no don't" to "111", "call fire and emergency & turn on the torch" to "fire and emergency",
        ).forEach { (text, contact) -> assertEquals(text, contact, contactOf(text)) }
        val route = router.route("Stop the music. Call 111, he's choking \u2013 text Mum!") as RouteResult.Clauses
        assertEquals(1, route.clauses.size)
        assertEquals("I haven't done the rest yet: stop the music, text Mum. Ask me again.", route.emergencyNote)
        listOf(
            "turn on the lights and if he comes back call the police", "call the police if he comes back", "he told me to run and call 111 yesterday", "call the pigs and feed them",
            "my doctor told me to rest and call 111 if it hurts", "add milk and call 111 to my list", "turn on the torch and call 111 no don't",
            "turn on the torch and call 111, actually never mind", "the plan is to get out and call 111", "google call 111 and turn on the torch",
            "turn on the torch and text Mum: he fell, call an ambulance", "the sign on the wall says in case of fire call 111", "text Mum saying call 111", "call 111 Plumbing",
            "bus 111 and turn on the torch", "read pages 111 and 112",
        ).forEach { assertFalse(it, router.isEmergencyCall(it)) }
    }

    @Test
    fun aLongSentenceIsReadInTime() {
        for (filler in listOf("and ", "if he call 111 ", "he said run and ", "no don't ", ", , ", "! ", "111 ", "send me a ", "fire and emergency ")) {
            val start = System.nanoTime()
            for (length in listOf(200, 4000)) router.route(filler.repeat(length / filler.length))
            assertTrue(filler, System.nanoTime() - start < 5_000_000_000L)
        }
    }

    @Test
    fun everyEmergencyNumberAlone() {
        val forms = mapOf(
            "911" to listOf("911", "9 1 1", "9-1-1", "9:11", "nine one one please", "nine eleven"),
            "000" to listOf("000", "000 now", "0 0 0", "triple zero", "triple 0", "triple oh"),
            "112" to listOf("112", "one one two", "1:12"),
            "999" to listOf("999", "nine nine nine", "triple nine"),
        )
        for ((number, texts) in forms) texts.forEach { assertEquals(it, number, contactOf(it)) }
        listOf("911 Porsche", "play 911", "9/11", "9-11", "12", "one", "9:12", "11", "oh oh oh").forEach { assertFalse(it, router.isEmergencyCall(it)) }
        listOf("911", "Emergency!").forEach { assertFalse(it, router.isEmergencyCall(it, answerTo = "list_name")) }
    }

    @Test
    fun otherNumbersInASentence() {
        mapOf(
            "call 9/11" to "911", "ring 1/11" to "111", "call 1/12" to "112", "he's not breathing call 911 and turn on the torch" to "911",
            "I need to call triple zero and turn on the torch" to "000", "if you can hear me call 000 and turn on the torch" to "000",
            "search for pizza and call 111" to "111", "how do I do CPR and call 111" to "111", "message the boss and call 111" to "111",
            "I want you to call an ambulance" to "an ambulance", "call an ambulance hes not breathing" to "an ambulance",
            "turn on the torch and send help" to "emergency services", "give the police a buzz" to "the police",
        ).forEach { (text, contact) -> assertEquals(text, contact, contactOf(text)) }
        listOf("as soon as he falls turn on the torch and call 111", "tell sarah lock the door and call 111").forEach { assertFalse(it, router.isEmergencyCall(it)) }
    }

    @Test
    fun otherTextIsUnchanged() {
        assertEquals("111 2345", contactOf("call 111 2345"))
        assertEquals("the police station", contactOf("call the police station"))
        assertNotEquals("111", contactOf("remind me to call 111 about the bill"))
    }
}
