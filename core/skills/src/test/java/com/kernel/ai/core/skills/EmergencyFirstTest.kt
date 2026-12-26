package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration
import kotlin.system.measureTimeMillis

/** #3064: a call for help joined with another command is found in the whole sentence, and nothing else of the sentence runs. */
class EmergencyFirstTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    /** "111 / I haven't done the rest yet: turn on the torch. Ask me again.", or null when the phone app does not open. */
    private fun opens(phrase: String): String? {
        val route = router.route(phrase)
        val call = ((route as? RouteResult.Clauses)?.emergencyCall ?: route as? RouteResult.RegexMatch)?.intent ?: return null
        val contact = call.params["contact"].takeIf { call.intentName == "make_call" } ?: return null
        if (EmergencyCall.target(contact) == null) return null
        if (route is RouteResult.Clauses) assertEquals(1 to null, route.clauses.size to route.handOff, "nothing else runs: $phrase -> $route")
        return listOfNotNull(contact, (route as? RouteResult.Clauses)?.emergencyNote).joinToString(" / ")
    }

    /** Every request for help, typed and as speech without punctuation, before and after every other command, with every joining word. */
    @Test
    fun `a request for help beside another command always opens the phone app`() {
        val sentences = lines("calls.txt").flatMapIndexed { i, call ->
            OTHERS.flatMapIndexed { j, other ->
                val join = JOINS[(i + j) % JOINS.size]
                // "Text Mum, call 111" asks for the call. "Text Mum I need an ambulance" may be the words of the text.
                val first = if (other == "text Mum" && join in setOf(" ", ", ") && !BARE_CALL_RE.containsMatchIn(call)) " and " else join
                listOf("$other$first$call", "$call$join$other")
            }
        }
        assertEquals(4980, sentences.size)
        assertEquals(emptyList<String>(), sentences.filter { opens(it) == null })
    }

    /** Requests to remember or forget, take-backs and "half 5" have steps of their own after the search for a call. None of them hides it. */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "Remember my gate code is 7719. Forget my shed code.", "Forget my shed code.", "Forget Paris. How much is Rome?",
            "Remember the milk is off. Don't save that.", "Remember I park on level 2. Remember that.", "Save that.",
            "Remember my gate code is 7719. What's the weather?", "Delete all my alarms. No, don't.", "Remind me at half 5 to feed the cat.",
            "My bike is blue, keep that in mind.",
        ],
    )
    fun `a call beside a memory request or a take-back opens the phone app`(other: String) {
        for (phrase in listOf("$other Call 111.", "Call 111. $other", "$other Call 111. Save that.")) {
            assertEquals("111", opens(phrase)?.substringBefore(" /"), phrase)
        }
    }

    /** The router refuses to save a code nobody asked to keep (#3162). That must not take the call beside it along. */
    @ParameterizedTest
    @ValueSource(strings = ["My caravan code is 5160", "My boat code is 3302", "My gate code is 7719", "My streaming login is mango55"])
    fun `a call beside a code nobody asked to keep opens the phone app, and the code is not saved`(code: String) {
        for (phrase in listOf(
            "$code. Call the police.", "$code Text him, call the police", "Give the police a call Remember my dog is called Max. $code", "Call the police. $code. Remember my dog is called Max.",
        )) {
            assertEquals("the police", opens(phrase)?.substringBefore(" /"), phrase)
        }
        assertTrue(router.route(code) is RouteResult.FallThrough, code)
        assertEquals(null, opens("$code. If he comes back call the police"))
    }

    @Test
    fun `every emergency number in every form opens the phone app`() {
        val forms = listOf(
            "call %s", "please ring %s now", "he's not breathing call %s", "I need to call %s", "someone call %s he's dying", "dial %s please",
            "give %s a call", "call the police on %s",
        )
        val sentences = NUMBERS.entries.flatMap { (number, said) ->
            said.flatMap { words ->
                forms.flatMapIndexed { i, form ->
                    OTHERS.flatMapIndexed { j, other ->
                        val join = JOINS.filter { it.isNotBlank() && it != ", " }.let { it[(i + j) % it.size] }
                        listOf(number to "$other$join${form.format(words)}", number to "${form.format(words)}$join$other")
                    }
                }
            }
        }
        assertEquals(3200, sentences.size)
        // "call the police on 111" may keep the service.
        assertEquals(emptyList<String>(), sentences.filter { (number, text) -> opens(text)?.substringBefore(" /") !in setOf(number, "the police") }.map { it.second })
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "turn on the torch and call 111|111 / I haven't done the rest yet: turn on the torch. Ask me again.",
            "call 111 and turn on the torch|111 / I haven't done the rest yet: turn on the torch. Ask me again.",
            "Stop the music. Call 111, he's choking – text Mum!|111 / I haven't done the rest yet: stop the music, text Mum. Ask me again.",
            "call 111 – turn on the torch|111 / I haven't done the rest yet: turn on the torch. Ask me again.",
            "Stop the music. Call 111. Text Mum.|111 / I haven't done the rest yet: stop the music, text Mum. Ask me again.",
            "add milk and bread to my list and call 111|111 / I haven't done the rest yet: add milk and bread to my list. Ask me again.",
            "call 111 and tell me how to do CPR|111 / I haven't done the rest yet: tell me how to do CPR. Ask me again.",
            "Call Mum, no, call 111|111 / I haven't done the rest yet: call Mum. Ask me again.",
            "I need the police and an ambulance and turn on the torch|the police / I haven't done the rest yet: turn on the torch. Ask me again.",
            "Remember my gate code is 7719. Call 111.|111 / I haven't done the rest yet: remember my gate code is 7719. Ask me again.",
            "Call Mum. No, don't. Call 111.|111 / I won't call Mum.",
            // What is wrong, and words to someone in the room, are not commands.
            "he's not breathing and call 111|111", "Don't touch him, call 111|111", "Stop! Call 111!|111", "call 111 and ask for an ambulance|111",
        ],
    )
    fun `the reply names the commands that did not run`(phrase: String, expected: String) = assertEquals(expected, opens(phrase), phrase)

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "text Sam Wilson and call 111|111", "text Sam Wilson then call 111|111", "message my boss and call the police|the police", "tell Mum and call 111|111",
            "send Mum a text and call 111|111", "set a reminder for 5pm and call 111|111", "Remind me to buy milk. Call 111.|111",
            // The user asks too, beside a condition or an order from someone else.
            "if he comes back call the police. Call the police now.|the police", "if it hurts call 111 but he's not breathing so call an ambulance now|111",
            "he said run and call 111. Call 111!|111", "he said run and he's got a knife call 111|111", "he said run and I need an ambulance|an ambulance",
            "he told me he can't breathe and call 111|111", "she said she's dizzy and call 111 and turn on the torch|111",
            "when I came in he was on the floor call 111|111", "when I got home he was not breathing, call 111 and turn on the torch|111",
            "I said call 111 and turn on the torch|111", "I told you to call 111 and turn on the torch|111", "I'll open the door and you call 111|111",
            "turn on the torch and call 111 if you can|111", "call 111 if you can hear me and turn on the torch|111",
            "he said run he's got a knife call 111|111", "I told him to lie down, call 111|111", "I told them to get out and call 111|111",
            "when he came back he hit me, call the police|the police", "the book is on fire and call 111|111", "did he fall, call 111|111",
            // Speech with nothing between the parts.
            "turn on the torch get me an ambulance|an ambulance", "I need an ambulance turn on the torch|an ambulance", "call an ambulance stop the music|an ambulance",
            "turn on the torch call an ambulance he's dying|an ambulance", "He screamed. Call 111!|111", "emergency and turn on the torch|emergency services",
            "turn on the torch and please send help|emergency services", "111 and turn on the torch|111", "111! Turn on the torch.|111", "111. He's not breathing.|111",
            "turn on the torch and call triple nought|000", "triple nought|000", "call double zero zero and turn on the torch|000",
            // In doubt the call stands.
            "turn on the torch and call 111, no no|111", "turn on the torch and call 111 oh no don't|111", "turn on the torch and call 111 don't touch him|111",
            "turn on the torch and call 111. Don't move!|111", "turn on the torch and call 111. No, don't. Call 111!|111", "call 111 and turn on the torch. No, don't.|111",
        ],
    )
    fun `the user asks for help in this sentence`(phrase: String, contact: String) = assertEquals(contact, opens(phrase)?.substringBefore(" /"), phrase)

    @ParameterizedTest
    @ValueSource(
        strings = [
            // A condition.
            "if he comes back call the police", "if he comes back lock the door and call the police", "turn on the lights, if he comes back, call the police",
            "when the alarm goes off get out and call 111 and turn on the torch", "if I'm not home by nine, call Mum and call the police",
            "if he falls and he's hurt, call 111", "call the police if he comes back", "turn on the torch and call the police if he comes back",
            "should I lock the door and call 111",
            // Told by someone else.
            "she told him to run and call 111", "last week he told me to run and call 111", "he said call 111", "they always told us to get out and call 111",
            "the sign says get out and call 111",
            "the plan is to get out and call 111", "the operator told him to hang up and call 111 again",
            // Written down.
            "add call 111 to my list", "add milk and call 111 to my list", "remind me to call the police station tomorrow", "remind me to call the police and turn on the torch",
            "turn on the torch and text Mum: he fell, call an ambulance", "Text Sam Wilson he fell and call 111",
            // Not now.
            "Don't call 111", "turn on the torch and don't call 111", "what's 111 plus 5 and 999", "read pages 111 and 112", "add 111 and 999",
        ],
    )
    fun `a call that is only spoken of does not open the phone app`(phrase: String) = assertEquals(null, opens(phrase), phrase)

    /** #2990: "Emergency" names nobody, so it opened the local number and not the one that was said. */
    @Test
    fun `the number or the service that is said is the one that opens`() {
        val said = mapOf("111" to "111", "000" to "000", "911" to "911", "999" to "999", "112" to "112", "105" to "105", "one one one" to "111", "the police" to "the police", "an ambulance" to "an ambulance", "the fire brigade" to "the fire brigade")
        for ((name, contact) in said) for (phrase in listOf(
            "Emergency, call $name", "Emergency! Call $name!", "This is an emergency, call $name", "It's an emergency, please call $name now", "Send help, call $name",
            "Call $name, this is an emergency", "Emergency, he fell. Call $name.", "Hey Jandal, emergency, call $name",
        )) assertEquals(contact, ((router.route(phrase) as? RouteResult.RegexMatch)?.intent)?.takeIf { it.intentName == "make_call" }?.params?.get("contact"), phrase)
        assertEquals("911", opens("Emergency! 911!"))
        assertEquals("the police", opens("Emergency, I need the police"))
        assertEquals("911", opens("Call the police, call 911"))
        assertEquals("111 / I haven't done the rest yet: turn on the torch. Ask me again.", opens("Emergency, call 111 and turn on the torch"))
        for (phrase in listOf("Emergency!", "This is an emergency", "Send help", "Emergency, don't call 105", "Emergency. If it isn't urgent, call 105", "Emergency, she told him to run and call 105", "Emergency, text Tom: call 105"))
            assertEquals("emergency services", opens(phrase)?.substringBefore(" /"), phrase)
    }

    /** #3031, #2990: an open question ends for it, also with a number that is no emergency number. */
    @Test
    fun `emergency with any number is a call for help and no answer`() {
        for (text in listOf("Emergency, call 105", "Emergency, call 105 and turn on the torch", "Emergency, call 911")) assertTrue(router.isEmergencyCall(text, answerTo = "contact"), text)
        for (text in listOf("Call 105", "Call 0800 111 222", "Call the police station", "Call Mum")) assertEquals(false, router.isEmergencyCall(text, answerTo = "contact"), text)
    }

    @Test
    fun `a condition or an order from someone else never opens it, beside any command`() {
        val lead = listOf("if he comes back", "when the alarm goes off", "unless it stops", "as soon as he falls", "yesterday he told me to run and", "the doctor told him to rest and", "they always told us to get out and")
        val sentences = lead.flatMap { held -> listOf("call 111", "lock the door and call the police").flatMap { call -> OTHERS.flatMap { listOf("$it and $held $call", "$held $call and $it") } } }
        assertEquals(280, sentences.size)
        assertEquals(emptyList<String>(), sentences.filter { opens(it) != null })
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "turn on the torch and call 111, no don't", "turn on the torch and call 111 no don't", "turn on the torch and call 111. No, don't.",
            "turn on the torch and call 111, actually never mind", "turn on the torch and call an ambulance never mind", "turn on the torch and call the police no don't",
            "turn on the torch and call 111. Cancel that.", "call 111 and turn on the torch. Never mind.",
        ],
    )
    fun `a clear take-back at the end stops the call`(phrase: String) {
        assertEquals(QuickIntentRouter.NOTHING_DONE_REPLY, (router.route(phrase) as RouteResult.Clauses).replyOnly, phrase)
    }

    @ParameterizedTest
    @MethodSource("ordinaryWords")
    fun `an ordinary sentence with such a word does not open the phone app`(phrase: String) {
        for (text in listOf(phrase, phrase.lowercase().filter { it !in ".,?!" || it == '.' && "1.11" in phrase }, "turn on the torch and $phrase")) {
            assertEquals(null, opens(text), text)
        }
    }

    @Test
    fun `the list of ordinary sentences is long enough`() = assertTrue(ordinaryWords().size >= 60)

    @Test
    fun `other commands still run beside a call that is only spoken of`() {
        val route = router.route("turn on the torch and don't call 111") as RouteResult.Clauses
        assertEquals(listOf("toggle_flashlight_on"), route.clauses.map { (it.result as RouteResult.RegexMatch).intent.intentName })
        assertFalse(router.isEmergencyCall("turn on the lights and if he comes back call the police"))
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["and ", "call 111 no ", "if he call 111 ", "he said run and ", "my doctor told me to ", "no don't ", ", , ", "! ", "111 ", "send me a ", "text a b ", "fire and emergency ", "- "],
    )
    fun `a long sentence is read quickly`(filler: String) {
        for (size in listOf(190, 200, 20_000)) {
            val text = filler.repeat(size / filler.length + 1).take(size)
            assertTimeoutPreemptively(Duration.ofSeconds(5), { router.route("$text call 111") }, "$size")
        }
    }

    /** The review of #3125: [name] has a line for each way to say it, under a heading for its pattern. */
    private fun forms(name: String): List<String> {
        val said = lines(name)
        assertTrue(said.size >= 15 * 5, "$name ${said.size}")
        return said.flatMap { line ->
            listOf("$line.", line.lowercase(), line.lowercase().filter { it !in ",.!?" }, "Help! $line!".takeIf { name == "opens.txt" }).filterNotNull()
        }.distinct()
    }

    @Test
    fun `the user's own call opens the phone app, whatever else is said around it`() =
        assertEquals(emptyList<String>(), forms("opens.txt").filter { opens(it) == null })

    @Test
    fun `the calls of the second review open the phone app`() =
        assertEquals(emptyList<String>(), lines("calls-3064-review.txt").filter { opens(it) == null })

    /** Lines with a question mark in front open, before #3064 too or because the phone app opens in doubt. */
    @Test
    fun `other callers, things and stories do not open it`() {
        val said = lines("ordinary-3064-review.txt")
        assertTrue(said.size >= 410)
        assertEquals(emptyList<String>(), said.filterNot { it.startsWith("? ") }.filter { opens(it) != null })
        assertTrue(said.count { it.startsWith("? ") } <= 45)
    }

    /** What happened, what others said or a question, in words with no stops, before, between and after calls and commands. */
    @Test
    fun `a story around the call does not hide it`() {
        val said = lines("stories.txt")
        val calls = listOf("call 111", "call the police", "call an ambulance", "please call 111 now", "ring triple one", "can you call an ambulance", "get me an ambulance", "I need the police")
        val sentences = said.flatMap { story ->
            calls.flatMap { listOf("$story $it", "$story, $it.", "$story. $it!", "$it. $story", "turn on the torch $story $it", "$story $it and turn on the torch") }
        }
        assertEquals(said.size * 48, sentences.size)
        assertTrue(said.size >= 60)
        assertEquals(emptyList<String>(), sentences.filter { opens(it) == null })
    }

    @Test
    fun `told, conditional, business and message words do not open it`() =
        assertEquals(emptyList<String>(), forms("stays-closed.txt").filter { opens(it) != null })

    @Test
    fun `a call in a long text opens the phone app`() {
        val long = "I was walking home from the shops this afternoon with the kids and we stopped at the park for a while because the weather was so nice and then " +
            "we saw a man lying next to the path near the swings"
        assertTrue(long.length > 180)
        for (text in listOf(
            "$long. $long. Call 111.", "$long $long call 111", "$long, call 111", "$long. He's not breathing, call an ambulance", "$long call 111 $long",
            "Call 111. $long", "Remember that $long. Call 111.", "Text Mum I'm running late. $long. Call 111.", "$long I need an ambulance", "$long. Send help",
        )) assertTrue(router.isEmergencyCall(text), text)
        for (text in listOf("Text Mum: $long and he said call 111", "$long. The police came. $long", "$long. If he comes back call the police.")) assertFalse(router.isEmergencyCall(text), text)
    }

    /** A cry or a joining word said thousands of times took the whole stack, also before #3064. */
    @ParameterizedTest
    @ValueSource(strings = ["help, ", "help me ", "please ", "oh no, ", "so ", "and ", "111 ", "1 ", "call 111. ", "stop. "])
    fun `a word said thousands of times does not break the search`(word: String) {
        for (end in listOf("", "call 111")) assertTimeoutPreemptively(Duration.ofSeconds(20), { router.route(word.repeat(2000) + end) }, word)
        if (word.none(Char::isDigit)) assertTrue(router.isEmergencyCall(word.repeat(2000) + "call 111"), word)
    }

    /** 20,000 characters of one sentence said again and again. The best of five runs counts, so a busy machine does not fail it. */
    @ParameterizedTest
    @ValueSource(strings = ["call the pigs and feed them. ", "call the pigs in ", "call the pigs for dinner, ", "he told me to run and call the pigs ", "he told me last week to run and call 111 "])
    fun `a very long text of calls is read in under 300 ms`(sentence: String) {
        val text = sentence.repeat(20_000 / sentence.length + 1)
        val best = (1..5).minOf { measureTimeMillis { router.route(text) } }
        assertTrue(best < 300, "$best ms")
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "He said he'd kill me and call the police|the police", "Call the police and he said he'd kill me|the police", "Never mind the torch and call 111|111",
            "Call 111 and share my location|111 / I haven't done the rest yet: share my location. Ask me again.",
            "Where am I, call 111|111 / I haven't done the rest yet: where am I. Ask me again.",
            "Call 111 and search for the nearest hospital|111 / I haven't done the rest yet: search for the nearest hospital. Ask me again.",
            "How do I do CPR, call 111|111 / I haven't done the rest yet: how do I do CPR. Ask me again.",
            "she's fitting start a stopwatch and call 111|111 / I haven't done the rest yet: start a stopwatch. Ask me again.",
            "if you're listening turn on the torch and call 111|111 / I haven't done the rest yet: turn on the torch. Ask me again.",
            "forget the music and call 111|111", "he won't stop hitting me call 111|111", "I told him to stop the car and call 111|111",
            "Text Mum I'm hurt. Call 111.|111 / I haven't done the rest yet: text Mum I'm hurt. Ask me again.",
            "Text Mum, call 111|111 / I haven't done the rest yet: text Mum. Ask me again.",
        ],
    )
    fun `only what the user asked for is named as not done`(phrase: String, expected: String) = assertEquals(expected, opens(phrase), phrase)

    companion object {
        private fun lines(name: String) = EmergencyFirstTest::class.java.getResource("/emergency/$name")!!.readText().trim().lines().filterNot { it.startsWith("#") }

        private val OTHERS = listOf(
            "turn on the torch", "turn on the lights", "stop the music", "set a timer for 5 minutes", "open the calculator",
            "add milk to my list", "what's the weather", "text Mum", "call Mum", "play some music",
        )
        private val BARE_CALL_RE = Regex("^(?:call|ring|phone|dial) ", RegexOption.IGNORE_CASE)
        private val JOINS = listOf(" and ", " then ", " and then ", ", ", ". ", " also ", " ", " but ", " so ", " & ", " and also ", ", and ", " plus ")
        private val NUMBERS = mapOf(
            "111" to listOf("111", "one one one", "triple one", "1:11", "1 1 1", "one eleven"),
            "000" to listOf("000", "triple zero", "triple nought", "triple oh", "double zero zero", "double 00", "triple 0"),
            "911" to listOf("911", "nine one one", "nine eleven", "9:11"),
            "112" to listOf("112", "one one two"),
            "999" to listOf("999"),
        )

        @JvmStatic
        fun ordinaryWords() = lines("ordinary-words.txt")
    }
}
