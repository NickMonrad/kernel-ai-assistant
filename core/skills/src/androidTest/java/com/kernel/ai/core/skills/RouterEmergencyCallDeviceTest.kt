package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #3031, #3064 device check (ICU). The emergency call patterns run under Android's regex engine. This only routes text: no skill
 * runs, so no dialler opens and nothing is called.
 *
 * It is in this module, not in :app, so that its test APK holds the router of this checkout. A test in :app runs the router of the
 * Jandal app that is installed on the phone, which can be an older one.
 *
 * Run with am instrument, never a Gradle connected task (see .docs/agents/validation.md).
 */
@RunWith(AndroidJUnit4::class)
class RouterEmergencyCallDeviceTest {

    private val router = QuickIntentRouter()

    private fun contactOf(phrase: String): String? = router.route(phrase)
        .let { (it as? RouteResult.Clauses)?.emergencyCall ?: it as? RouteResult.RegexMatch }?.intent?.takeIf { it.intentName == "make_call" }?.params?.get("contact")

    /** Fails with every phrase that gives something else than [expected], not only the first. */
    private fun check(phrases: Iterable<String>, expected: (String) -> String?, actual: (String) -> String?) {
        val wrong = phrases.filter { actual(it) != expected(it) }
        assertTrue("${wrong.size} wrong:\n" + wrong.joinToString("\n") { "$it: expected ${expected(it)}, was ${actual(it)}" }, wrong.isEmpty())
    }

    /**
     * Each line of the file is a sentence, a tab and what the JVM gives for it ("-" when the phone app does not open), so this compares
     * Android with the JVM. EmergencyDeviceRowsTest keeps the file equal to the JVM's result.
     */
    @Test
    fun everySentenceGivesTheResultOfTheJvm() {
        val rows = InstrumentationRegistry.getInstrumentation().context.assets.open("emergency-rows.tsv").bufferedReader().readLines().associate { it.substringBefore('\t') to it.substringAfter('\t') }
        assertTrue("${rows.size} rows", rows.size >= 2000)
        check(rows.keys, rows::getValue) { text ->
            val route = router.route(text)
            contactOf(text)?.takeIf { EmergencyCall.target(it) != null }?.let { listOfNotNull(it, (route as? RouteResult.Clauses)?.emergencyNote).joinToString(" / ") } ?: "-"
        }
    }

    @Test
    fun emergencyTargetsLoseTheWordsAroundThem() {
        listOf("Call 111. Now!", "Call 111, he's choking.", "Call 111. He's not breathing.", "can you call 111?", "phone one one one", "Help! Call 111!")
            .let { all -> check(all, { "111" }, ::contactOf) }
        assertEquals("an ambulance", contactOf("Call an ambulance. He's not breathing."))
    }

    @Test
    fun spokenNumbersAsTheVoiceNormaliserWritesThem() {
        listOf("ring triple 1", "call 1 double 1", "call 1:11", "call double 1 1", "ring triple one", "call one eleven", "call +64 111", "call 0064 111")
            .let { all -> check(all, { "111" }, ::contactOf) }
        assertEquals("000", contactOf("call triple 0"))
    }

    @Test
    fun aCallOrANeedAtTheEndIsEnough() {
        listOf("he's not breathing call 111", "Dad's having a heart attack, call 111", "someone call 111", "yes, call 111", "I need to call 111", "stop the music call 111")
            .let { all -> check(all, { "111" }, ::contactOf) }
        listOf("I need an ambulance", "get me an ambulance", "Help! I need an ambulance!").let { all -> check(all, { "an ambulance" }, ::contactOf) }
    }

    @Test
    fun wordsThatOnlyMentionACallAreNotOne() {
        listOf(
            "I forgot to call 111", "there's no need to call 111", "I don't need an ambulance", "I need the police report", "do we need an ambulance",
            "if it gets worse call 111", "remind me to call 111", "Translate this: Help! Call an ambulance!", "he yelled call the police",
        ).let { all -> check(all, { "false" }) { router.isEmergencyCall(it).toString() } }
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
        listOf("dad fell i need an ambulance", "he isn't breathing i need an ambulance").let { all -> check(all, { "an ambulance" }, ::contactOf) }
        assertEquals("the police", contactOf("help me please i need the police now"))
        listOf("do you think I need an ambulance", "I'm not sure if I need an ambulance", "in the game I need the police").let { all -> check(all, { "false" }) { router.isEmergencyCall(it).toString() } }
    }

    @Test
    fun theWholeMessageIsACryForHelp() {
        listOf("Emergency!", "It's an emergency", "Emergency call", "Send help", "Call for help").let { all -> check(all, { "emergency services" }, ::contactOf) }
        listOf("111", "111 now", "one one one", "triple one", "If you can hear me, call 111").let { all -> check(all, { "111" }, ::contactOf) }
        listOf("Emergency plumber", "What is an emergency", "111 times 5", "111 Queen Street").let { all -> check(all, { null }, ::contactOf) }
        assertFalse(router.isEmergencyCall("If you can hear me, call Mum"))
        listOf("111", "emergency").let { all -> check(all, { "false" }) { router.isEmergencyCall(it, answerTo = "contact").toString() } }
    }

    @Test
    fun aCallInOnePartOfAJoinedRequest() {
        listOf(
            "he's not breathing call 111 and turn on the torch", "text Mum and call 111", "what's the weather and then call 111 he's choking",
            "Don't touch him, call 111 and turn on the torch", "turn on the torch and also give 111 a call please", "turn on the torch and call 111. No!",
        ).let { all -> check(all, { "111" }, ::contactOf) }
        assertEquals("the police", contactOf("give the police a call and turn on the torch"))
        listOf(
            "don't call 111 and turn on the torch", "turn on the torch and call 111. No, don't.", "turn on the torch and add lock up and call 111 to my list",
            "if there's a fire get out and call 111", "send mum a message saying get out and call 111",
        ).let { all -> check(all, { "false" }) { router.isEmergencyCall(it).toString() } }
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
        ).let { all -> check(all.keys, all::get, ::contactOf) }
        val route = router.route("Stop the music. Call 111, he's choking \u2013 text Mum!") as RouteResult.Clauses
        assertEquals(1, route.clauses.size)
        assertEquals("I haven't done the rest yet: stop the music, text Mum. Ask me again.", route.emergencyNote)
        listOf(
            "turn on the lights and if he comes back call the police", "call the police if he comes back", "yesterday he told me to run and call 111", "call the pigs and feed them",
            "add milk and call 111 to my list", "turn on the torch and call 111 no don't",
            "turn on the torch and call 111, actually never mind", "the plan is to get out and call 111", "google call 111 and turn on the torch",
            "turn on the torch and text Mum: he fell, call an ambulance", "the sign on the wall says in case of fire call 111", "text Mum saying call 111", "call 111 Plumbing",
            "bus 111 and turn on the torch", "read pages 111 and 112",
        ).let { all -> check(all, { "false" }) { router.isEmergencyCall(it).toString() } }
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
        for ((number, texts) in forms) check(texts, { number }, ::contactOf)
        listOf("911 Porsche", "play 911", "9/11", "9-11", "12", "one", "9:12", "11", "oh oh oh").let { all -> check(all, { "false" }) { router.isEmergencyCall(it).toString() } }
        listOf("911", "Emergency!").let { all -> check(all, { "false" }) { router.isEmergencyCall(it, answerTo = "list_name").toString() } }
    }

    @Test
    fun otherNumbersInASentence() {
        mapOf(
            "call 9/11" to "911", "ring 1/11" to "111", "call 1/12" to "112", "he's not breathing call 911 and turn on the torch" to "911",
            "I need to call triple zero and turn on the torch" to "000", "if you can hear me call 000 and turn on the torch" to "000",
            "search for pizza and call 111" to "111", "how do I do CPR and call 111" to "111", "message the boss and call 111" to "111",
            "I want you to call an ambulance" to "an ambulance", "call an ambulance hes not breathing" to "an ambulance",
            "turn on the torch and send help" to "emergency services", "give the police a buzz" to "the police",
        ).let { all -> check(all.keys, all::get, ::contactOf) }
        listOf("as soon as he falls turn on the torch and call 111", "tell sarah lock the door and call 111").let { all -> check(all, { "false" }) { router.isEmergencyCall(it).toString() } }
    }

    @Test
    fun otherTextIsUnchanged() {
        assertEquals("111 2345", contactOf("call 111 2345"))
        assertEquals("the police station", contactOf("call the police station"))
        assertNotEquals("111", contactOf("remind me to call 111 about the bill"))
    }
}
