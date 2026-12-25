package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2956: "remember X. <something else>" keeps its save as it was, and the model answers the something else. */
class RouterRememberAndAnswerTest {

    private val router = QuickIntentRouter()
    private val gate = "Remember my gate code is 7719."

    private fun saves(result: RouteResult): List<String> = when (result) {
        is RouteResult.RegexMatch -> listOf(result)
        is RouteResult.Clauses -> result.clauses.map { it.result }.filterIsInstance<RouteResult.RegexMatch>()
        else -> emptyList()
    }.filter { it.intent.intentName == "save_memory" }.map { it.intent.params["content"].orEmpty() }

    private fun handOff(input: String): String? = (router.route(input) as? RouteResult.Clauses)?.handOff?.handOff

    /**
     * Every made-up probe phrase that saved a memory before this change, with the text it saved then (` | ` between two
     * saves). `same` keeps exactly that text. `thanks` and `takeback` are the only rows whose saved text may change.
     * `forget` rows save nothing since #3040: Jandal asks for one request at a time.
     * `joined` rows save the same words as one memory since #2981: "My shed code is 3302." is no save of its own any more.
     */
    @Test
    fun `every phrase that saved before still saves the same text`() {
        val rows = checkNotNull(javaClass.getResource("/router/remember-2956-saves.tsv")).readText().lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
        assertTrue(rows.size > 250, "${rows.size} rows")
        val wrong = rows.mapNotNull { (kind, before, after, phrase) ->
            val expected = if (kind == "same") before else after
            val route = router.route(phrase)
            // #3064: beside a call for help nothing else runs. The reply names the memory that was not saved.
            val beside = (route as? RouteResult.Clauses)?.takeIf { it.emergencyCall != null }?.emergencyNote.orEmpty()
            if (kind == "same" && "the rest yet: ${phrase.substringBefore(". ").replaceFirstChar(Char::lowercase)}" in beside) return@mapNotNull null
            val got = saves(route).joinToString(" | ")
            if (got == expected) null else "$kind: '$phrase' saved '$got', expected '$expected'"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `anything that is not clearly plain is saved whole and answered`() {
        listOf(
            "I've fallen.", "Help!", "Help.", "111.", "It's 111.", "It's 40.", "The heater is on fire.", "Her chest is sore.",
            "His son is choking.", "The key is in my throat.", "Mum is in the pool.", "It's in my eye.", "It's my heart.", "She took pills.",
            "It's broken.", "I am locked out of the house", "Sorry, I've cut my hand.", "The baby is in the car.", "Ow.", "Cool.",
        ).forEach { said ->
            assertEquals(listOf("my gate code is 7719. ${said.trimEnd('.', '!')}"), saves(router.route("$gate $said")), said)
            assertEquals(said, handOff("$gate $said"), said)
        }
    }

    @Test
    fun `a clearly plain sentence is saved with no model turn`() {
        listOf(
            "It's 4418.", "4418.", "The password is kereru55.", "His number is 021 555 0188.", "It's under the pot.",
            "The spare key is in the top drawer.", "It is only a test fact.", "Actually.", "Wait.", "Ok.",
        ).forEach { said ->
            val result = router.route("$gate $said")
            assertInstanceOf(RouteResult.RegexMatch::class.java, result, said)
            assertEquals(listOf("my gate code is 7719. ${said.trimEnd('.')}"), saves(result), said)
        }
    }

    /** "Don't forget it." went to a model that could only answer "I haven't saved that yet". */
    @Test
    fun `the same request again is saved with no model turn and never reaches the model`() {
        listOf(
            "Don't forget it.", "Don\u2019t forget that!", "Please don't forget.", "And don't you forget it.", "Never forget it.", "Remember that.", "Please remember it.", "Keep that in mind.",
            "Can you keep it in mind?", "Make sure you remember that.", "Be sure you don't forget it.", "I need you to remember this.", "Jot that down.", "Ok, don't forget it, thanks.",
        ).forEach { said ->
            val result = router.route("$gate $said")
            assertInstanceOf(RouteResult.RegexMatch::class.java, result, said)
            assertTrue(saves(result).single().startsWith("my gate code is 7719"), said)
            assertEquals("I've fallen.", handOff("$gate $said I've fallen."), said)
        }
        assertEquals(listOf("my gate code is 7719. Don't forget it"), saves(router.route("Remember that my gate code is 7719. Don't forget it.")))
        for (said in listOf("Remember my gate code is 7719. Don't forget it. Actually, don't save that.", "Remember my gate code is 7719. Actually, don't save that. Remember that.")) {
            assertEquals(emptyList<String>(), saves(router.route(said)), said)
        }
        listOf("Don't forget it, I've fallen.", "Can you write it?", "Don't forget your umbrella.", "Don't forget me.", "Do you remember it?", "Will I remember it?", "Don't let me forget to lock up.", "Forget it all, help.").forEach { said ->
            assertTrue(router.route("$gate $said") !is RouteResult.RegexMatch, said)
        }
    }

    /** #2981 with #2956: a code alone is no save, but beside "remember" it is asked for. The turn was refused and nothing was saved. */
    @Test
    fun `every fact beside a remember is saved, a second code too`() {
        val gateCode = "my gate code is 7719"
        for ((said, facts) in listOf(
            "$gate My shed code is 3302. My dog is called Max." to listOf(gateCode, "My shed code is 3302", "My dog is called Max."),
            "$gate My dog is called Max. My shed code is 3302." to listOf(gateCode, "My dog is called Max", "My shed code is 3302"),
            "Remember my alarm PIN is 4821. My wifi password is kereru55. My car is a Mazda." to listOf("my alarm PIN is 4821", "My wifi password is kereru55", "My car is a Mazda."),
            "$gate My shed code is 3302. Set a timer for 5 minutes." to listOf(gateCode, "My shed code is 3302"),
            "Set a timer for 5 minutes. $gate My shed code is 3302." to listOf(gateCode, "My shed code is 3302"),
        )) assertEquals(facts.map { it.trimEnd('.') }, saves(router.route(said)).map { it.trimEnd('.') }, said)
        // Not asked for, said before the "remember", or taken back.
        for (said in listOf(
            "My shed code is 3302. Set a timer for 5 minutes. $gate", "My shed code is 3302. $gate My dog is called Max.",
            "My shed code is 3302. Set a timer for 5 minutes.", "$gate Don't save that. My shed code is 3302.", "$gate My shed code is 3302. Set a timer for 5 minutes. Don't save that.",
            "Remember to feed the cat. My shed code is 3302. My dog is called Max.",
        )) assertTrue(saves(router.route(said)).none { "3302" in it }, said)
    }

    @Test
    fun `a turn this route gave to the model whole is saved, and answered where it needs an answer`() {
        assertEquals(listOf("my gate code is 7719"), saves(router.route("$gate What's a good side dish?")))
        assertEquals("What's a good side dish?", handOff("$gate What's a good side dish?"))
        // It is no clear statement and no clear request, so it still goes there whole.
        assertEquals("$gate No pulse.", (router.route("$gate No pulse.") as RouteResult.FallThrough).input)
        assertEquals(listOf("my gate code is 7719. No nuts"), saves(router.route("$gate No nuts.")))
        assertInstanceOf(RouteResult.RegexMatch::class.java, router.route("Remember Wiremu takes warfarin; no aspirin."))
    }

    @Test
    fun `one sentence that needs an answer sends every later sentence to the model`() {
        assertEquals("It's 4418. I've fallen.", handOff("Remember my gate code. It's 4418. I've fallen."))
        assertEquals("I've fallen.", handOff("hey jandal, can you please remember my gate code is 7719? I've fallen."))
        assertEquals("I've fallen", handOff("Remember my gate code is 7719\nI've fallen"))
    }

    @Test
    fun `a clear take-back saves nothing, says so, and needs no model`() {
        listOf(
            "Don't save that.", "Actually, don't save that.", "Actually, don\u2019t save that please.", "Scrap that.", "scratch that",
            "Actually no.", "Actually, no", "No, don't.", "Never mind.", "Forget it.", "Forget I said that.", "Just kidding.",
            "Wait, don't save that yet.", "I don't want you to save that.", "Actually. Don't save that.", "Actually. Never mind.", "It's 4418. Don't save that.", "No, don't bother.", "Actually, don't bother.",
            "Don't save that. Thanks.", "nah don't save that", "On second thoughts, don't.",
        ).forEach { said ->
            val result = router.route("$gate $said") as? RouteResult.Clauses
            assertNotNull(result, said)
            assertEquals(emptyList<RouteResult.Clauses.Clause>(), result!!.clauses, said)
            assertNull(result.handOff, said)
            assertEquals("I won't save that.", QuickIntentRouter.wontLine(result.skipped.single()), said)
        }
    }

    /** Who acts on a turn: what runs, what is saved, and whether the model may only read. */
    private fun outcome(result: RouteResult): String = when (result) {
        is RouteResult.RegexMatch ->
            if (result.intent.intentName == "save_memory") "saves ${result.intent.params["content"]}" else "runs ${result.intent.intentName}"
        is RouteResult.NeedsSlot -> "asks ${result.intent.intentName}"
        is RouteResult.ClassifierMatch -> "model"
        is RouteResult.FallThrough -> if (result.frame == null) "model" else "model read-only"
        is RouteResult.Clauses -> (result.clauses.map { it.result } + listOfNotNull(result.handOff)).joinToString(" + ") { outcome(it) }.ifEmpty { "nothing" }
    }

    /** Each take-back with each later request, with and without a second take-back: before this change, and now. */
    @Test
    fun `after a take-back a command that ran before still runs, and a second take-back stops it`() {
        val saved = "saves my gate code is 7719"
        val sms = "$saved + runs send_sms"
        val rows = listOf(
            // said, before after "Don't save that.", now after "Don't save that."
            Triple("Call 111.", "$saved + runs make_call", "runs make_call"),
            Triple("Set a timer for 5 minutes.", "$saved + runs set_timer", "runs set_timer"),
            Triple("Set a timer.", "$saved + asks set_timer", "asks set_timer"),
            Triple("Delete all my alarms.", "$saved + runs cancel_alarm", "runs cancel_alarm"),
            Triple("Text Sarah I'm late.", sms, "runs send_sms"),
            Triple("Remember my shed code is 3302.", "$saved + saves my shed code is 3302", "saves my shed code is 3302"),
        )
        for ((said, before, now) in rows) {
            val explicit = "$gate Don't save that. $said"
            assertEquals(before, outcome(router.routeTurn(explicit)), explicit)
            assertEquals(now, outcome(router.route(explicit)), explicit)
            assertEquals(now, outcome(router.route("$explicit Thanks.")), explicit)

            val other = "$gate Never mind. $said"
            assertEquals("model read-only", outcome(router.routeTurn(other)), other)
            // #3007: a call for help is always made, unless clear words stop it.
            val help = said == "Call 111."
            assertEquals(if (help) now else "model read-only", outcome(router.route(other)), other)
            if (!help) assertEquals(said, handOff(other), other)

            for (second in listOf("Never mind.", "Scrap that.", "Actually no.", "Actually.", "No, don't.", "Don't save that.")) {
                for (input in listOf("$explicit $second", "$other $second")) {
                    // Before: the model, read-only, except that the text message took the second take-back in as its words.
                    val dev = if ("Text Sarah" in said && input.startsWith(explicit) && second != "No, don't.") sms else "model read-only"
                    assertEquals(dev, outcome(router.routeTurn(input)), input)
                    val stopped = !help || second in listOf("Never mind.", "No, don't.")
                    assertEquals(if (stopped) "model read-only" else now, outcome(router.route(input)), input)
                    if (stopped) assertEquals("$said $second", handOff(input), input)
                }
            }
        }
    }

    @Test
    fun `a bare don't after the command beside a take-back stops it, and is still no take-back of the fact`() {
        for (said in listOf("Delete all my alarms.", "Set a timer for 5 minutes.", "Turn on the torch.", "Text Sarah I'm late.")) {
            for (second in listOf("Don't bother.", "Don't.", "Don't do that.", "Don't do it.", "Please don't bother.", "Don\u2019t do that, please.", "Please don't.")) {
                val input = "$gate Don't save that. $said $second"
                assertEquals("model read-only", outcome(router.route(input)), input)
                assertEquals("$said $second", handOff(input), input)
            }
        }
        for (second in listOf("Don't bother.", "Please don't bother.")) {
            val input = "Remember the shop is shut on Mondays. $second"
            assertTrue(outcome(router.route(input)).startsWith("saves the shop is shut on Mondays"), "$input: ${outcome(router.route(input))}")
        }
    }

    @Test
    fun `what else is said beside a take-back reaches the model`() {
        assertEquals("I've fallen.", handOff("$gate Actually, don't save that, I've fallen."))
        assertEquals("I've fallen.", handOff("$gate I've fallen. Don't save that."))
        assertEquals("I've fallen.", handOff("$gate Scrap that. Thanks. I've fallen. Cheers."))
        assertEquals("saves My baby is choking. + model", outcome(router.route("$gate Don't save that. My baby is choking.")))
        assertEquals("model read-only", outcome(router.route("$gate Scrap that. My baby is choking.")))
        // #3064: beside a call for help nothing else runs.
        assertEquals("runs make_call", outcome(router.route("$gate Don't save that, I've fallen. Call 111.")))
        val dropped = router.route("$gate Don't save that. Text Sarah I'm late. See you soon.") as RouteResult.Clauses
        assertEquals("runs send_sms", outcome(dropped))
    }

    @Test
    fun `take-backs and nothing else need no model`() {
        listOf("Never mind. Never mind.", "Scrap that. Actually no.", "Don't save that. Don't save that. Thanks.", "Never mind. Actually.").forEach {
            assertEquals("nothing", outcome(router.route("$gate $it")), it)
        }
    }

    @Test
    fun `a request the classifier matched beside a take-back keeps its route, and carries what may not be saved`() {
        val classified = QuickIntentRouter(classifier = object : QuickIntentRouter.IntentClassifier {
            override fun classify(input: String) =
                if ("brighter" in input) QuickIntentRouter.IntentClassifier.Classification("set_brightness", 0.99f) else null
        })
        val input = "$gate Don't save that. Can you make it brighter in here?"
        val before = outcome(classified.routeTurn(input))
        val now = classified.route(input) as RouteResult.Clauses
        assertEquals(before.removePrefix("saves my gate code is 7719 + "), outcome(now), before)
        assertEquals("my gate code is 7719", now.takenBack)
    }

    @Test
    fun `a sentence about the thing in the fact is not a take-back`() {
        listOf(
            "Remember the milk is off. Please don't keep it.", "Remember the milk is off. Don't store it.",
            "Remember the meeting is private. Don't record it.", "Remember the shop is shut on Mondays. Don't bother.",
            "Remember the shop is shut on Mondays. Please don't bother.",
        ).forEach { input ->
            val result = router.route(input)
            assertTrue(result is RouteResult.FallThrough || saves(result).single().startsWith("the "), "$input: $result")
            assertTrue(result !is RouteResult.Clauses || result.clauses.isNotEmpty(), input)
        }
        assertEquals("the milk is off", saves(router.route("Remember the milk is off. Please don't keep it.")).single())
    }

    @Test
    fun `with a sentence in between, only an explicit take-back cancels the save`() {
        listOf(
            "Remember I'm allergic to nuts. Can I eat satay? Never mind.",
            "Remember I'm allergic to nuts. My brother thinks it's funny. I'm joking.",
            "Remember I'm allergic to nuts. It's 4418. Scrap that.",
        ).forEach { input ->
            val result = router.route(input)
            assertTrue(result !is RouteResult.Clauses || result.clauses.isNotEmpty(), "$input: $result")
        }
        listOf("Don't save that.", "Don't remember that.", "I don't want you to save that.").forEach { said ->
            val result = router.route("Remember I'm allergic to nuts. Can I eat satay? $said") as RouteResult.Clauses
            assertEquals(emptyList<RouteResult.Clauses.Clause>(), result.clauses, said)
            assertEquals("Can I eat satay?", result.handOff?.handOff, said)
        }
    }

    @Test
    fun `a long run of take-backs and remembers stays fast`() {
        val started = System.nanoTime()
        val result = router.route("$gate " + "Scrap that. Remember my gate code is 7719. ".repeat(44)) as RouteResult.Clauses
        assertTrue(result.clauses.isEmpty())
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue(ms < 2_000, "$ms ms")
    }

    @Test
    fun `words that may be about the thing itself do not take the save back`() {
        listOf("Cancel it.", "Leave it.", "I changed my mind.", "Delete the old one.", "No.", "\"Never mind.\"").forEach { said ->
            val got = saves(router.route("$gate $said"))
            assertTrue(got.isEmpty() || got.single().startsWith("my gate code is 7719"), "$said: $got")
            assertTrue((router.route("$gate $said") as? RouteResult.Clauses)?.clauses?.isEmpty() != true, said)
        }
    }

    @Test
    fun `thanks is left out and needs no model`() {
        listOf("Thanks.", "Thanks mate.", "Cheers", "Ta.", "Ka pai.", "Perfect!", "Great, thanks.", "Bye.", "Thanks Jandal.", "Thank you so much.").forEach { said ->
            val result = router.route("$gate $said")
            assertInstanceOf(RouteResult.RegexMatch::class.java, result, said)
            assertEquals(listOf("my gate code is 7719"), saves(result), said)
        }
        assertEquals("I've fallen.", handOff("$gate Thanks. I've fallen."))
        assertEquals("Thanks to you I've fallen.", handOff("$gate Thanks to you I've fallen."))
    }

    @Test
    fun `a dropped negation and a later plain-looking save are answered too`() {
        val bleeding = router.route("$gate Don't hang up, I'm bleeding.") as RouteResult.Clauses
        assertEquals("Don't hang up, I'm bleeding.", bleeding.handOff?.handOff)
        assertEquals(FallThroughFrame.Negation, bleeding.handOff?.frame)
        listOf("My baby is choking.", "My chest is sore.").forEach {
            assertEquals(listOf("my gate code is 7719", it), saves(router.route("$gate $it")))
            assertEquals(it, handOff("$gate $it"))
        }
    }

    @Test
    fun `a conditional command or a paste reaches the model read-only`() {
        val conditional = router.route("Remember that my dog is called Biscuit. If Sarah calls, cancel the alarm.") as RouteResult.Clauses
        assertEquals(FallThroughFrame.Conditional, conditional.handOff?.frame)
        val paste = router.route("$gate " + "The boat is on the lake today. ".repeat(8)) as? RouteResult.Clauses
        assertTrue(paste == null || paste.handOff?.frame != null)
    }

    @Test
    fun `other heads, to-dos and single sentences keep their route`() {
        listOf(
            "Remember to call the vet. I've fallen.", "Don't forget my gate code is 7719. I've fallen.", "Remember when we went to Taupo. It was great.",
            "Save that my gate code is 7719. I've fallen.",
        ).forEach { assertNull(handOff(it), it) }
        assertInstanceOf(RouteResult.RegexMatch::class.java, router.route("Remember my doctor is Dr. Patel"))
        assertInstanceOf(RouteResult.RegexMatch::class.java, router.route("Remember my teacher is Mrs. Kemp"))
    }

    /** #2956: these kept the fact with the take-back inside it. */
    @Test
    fun `a take-back counts for every kind of remember request`() {
        val rows = listOf(
            "Remember my dog is called Max, actually don't save that." to "my dog is called Max",
            "Remember my dog is called Max, actually never mind." to "my dog is called Max",
            "Note that my dog is called Max. Actually, don't save that." to "my dog is called Max",
            "Don't forget my dog is called Max. Actually don't save that." to "my dog is called Max",
            "Remember Mum's birthday is 3 March. Actually, don't save that." to "Mum's birthday is 3 March",
            "Remember to call the vet. Actually, don't save that." to "call the vet",
        )
        for ((said, fact) in rows) {
            val result = router.route(said) as RouteResult.Clauses
            assertEquals(fact, result.takenBack, said)
            assertTrue(result.clauses.isEmpty() && result.handOff == null, "$said: $result")
            assertEquals(listOf("I won't save that."), beside(said).first, said)
        }
    }

    /** A command after the take-back ran before, or was named in the reply. Only a take-back that ends the message is new for these. */
    @Test
    fun `a command after a take-back of a thing to do is not lost`() {
        for (said in listOf("Remember to call the vet. Actually, don't save that. Set a timer for 5 minutes.", "Remember to buy milk. Don't save that. Set a timer for 5 minutes.")) {
            val result = router.route(said)
            val ran = (result as? RouteResult.Clauses)?.clauses?.map { it.result } ?: listOf(result)
            assertTrue(ran.any { (it as? RouteResult.RegexMatch)?.intent?.intentName == "set_timer" }, "$said: $result")
        }
    }

    /** #3051: the forget action reads the take-back, and nothing else may get these words. */
    @Test
    fun `a forget request that is taken back whole goes to the forget action`() {
        val asked = "my old address. My new one is 5 Kea Street."
        for (back in listOf("Never mind.", "No stop.", "Don't save that, I mean it.", "Actually no.")) {
            val result = router.route("Forget $asked $back") as RouteResult.RegexMatch
            assertEquals("forget_memory", result.intent.intentName, back)
            assertTrue(result.intent.params["query"].orEmpty().contains(back.dropLast(1)), back)
        }
        for (more in listOf("What's the weather?", "Just forget it.", "Don't save that, I've fallen.")) {
            assertTrue((router.route("Forget $asked $more") as? RouteResult.RegexMatch)?.intent?.intentName != "forget_memory", more)
        }
    }

    @Test
    fun `a take-back after two requests is about the last one`() {
        val result = router.route("Remember my dog is called Max. Remember my cat is called Tom. Actually, don't save that.") as RouteResult.Clauses
        assertEquals(listOf("my dog is called Max"), saves(result))
        assertEquals("my cat is called Tom", result.takenBack)
        assertNull(result.handOff)
    }

    @Test
    fun `a command between the fact and its take-back still runs`() {
        val result = router.route("Remember my dog is called Max. Turn on the torch. Actually, don't save that.") as RouteResult.Clauses
        assertEquals(emptyList<String>(), saves(result))
        assertEquals("toggle_flashlight_on", (result.clauses.single().result as RouteResult.RegexMatch).intent.intentName)
        assertEquals("my dog is called Max", result.takenBack)
    }

    @Test
    fun `a birthday beside a question is saved, and the question is answered`() {
        val result = router.route("Remember Mum's birthday is 3 March. What should I get her?") as RouteResult.Clauses
        assertEquals(mapOf("label" to "Mum's birthday", "date" to "3 March"), (result.clauses.single().result as RouteResult.RegexMatch).intent.params)
        assertEquals("What should I get her?", result.handOff?.handOff)
    }

    @Test
    fun `a request for an ambulance beside a remember request runs first`() {
        val result = router.route("Remember my gate code is 7719. I need an ambulance.") as RouteResult.Clauses
        assertTrue(result.emergencyCall != null)
        assertEquals("I haven't done the rest yet: Remember my gate code is 7719. Ask me again.", result.emergencyNote)
        // With nothing to name, the reply has no such line.
        for (said in listOf("Remember this. I need an ambulance.", "Remember that. I need an ambulance.", "Remember this. Call 111.")) {
            val alone = router.route(said)
            val call = (alone as? RouteResult.Clauses)?.emergencyCall ?: alone as? RouteResult.RegexMatch
            assertEquals("make_call", call?.intent?.intentName, said)
            assertTrue((alone as? RouteResult.Clauses)?.skipped.orEmpty().none { "rest yet: ." in it }, "$said: $alone")
        }
        // Either order, and never a save beside it: the note says that the fact is still to do.
        for (fact in listOf("my gate code is 7719", "my sister lives in Nelson")) {
            val turns = listOf("Remember $fact. I need an ambulance.", "Remember $fact. Call 111.", "Remember $fact. Call an ambulance.") +
                listOf("I need an ambulance.", "Get me an ambulance.", "Call 111.").map { "$it Remember $fact." }
            for (turn in turns) {
                val call = router.route(turn) as RouteResult.Clauses
                assertTrue(call.emergencyCall != null && saves(call).isEmpty(), turn)
                assertEquals("I haven't done the rest yet: remember $fact. Ask me again.", call.emergencyNote?.replace("Remember", "remember"), turn)
            }
        }
        for (said in listOf("My neighbour can call an ambulance.", "How do I call an ambulance?", "If I fall, call 111.", "Did you call 111?")) {
            assertNull((router.route("Remember my gate code is 7719. $said") as? RouteResult.Clauses)?.emergencyCall, said)
        }
    }

    @Test
    fun `a long hostile turn stays fast`() {
        val started = System.nanoTime()
        router.route("$gate" + " ".repeat(20_000) + "x" + "\n".repeat(20_000) + "\u2019 ".repeat(5_000))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
    }

    /** The reply lines and the words for the model beside what is saved. */
    private fun beside(input: String): Pair<List<String>, String?> = when (val result = router.route(input)) {
        is RouteResult.Clauses -> result.skipped.map { QuickIntentRouter.wontLine(it) } to result.handOff?.handOff
        else -> emptyList<String>() to null
    }

    /**
     * Phone finding: "Please don't keep it." is about the milk, so the fact stays saved. Then "I won't keep it." is untrue, and
     * the model that got the words said "It's not in the saved memory anymore."
     */
    @Test
    fun `no reply line and no model turn for a sentence about the thing in a saved fact`() {
        val verbs = listOf("keep it", "store it", "record it", "hang on to it", "hang onto it any longer", "hold on to it", "keep that", "log it",
            "keep it for me", "keep it in the fridge", "keep them", "write it down", "note that down",
            "bother", "bother keeping it")
        val said = verbs.flatMap { listOf("Don't $it.", "Please don't $it.", "Don\u2019t $it, please.", "Do not $it.", "Just don't $it.") } +
            listOf("Never keep it.", "Don't.")
        val wrong = said.filter { beside("Remember the milk is off. $it") != (emptyList<String>() to null) || saves(router.route("Remember the milk is off. $it")).size != 1 }
        assertEquals(emptyList<String>(), wrong.map { "$it ${beside("Remember the milk is off. $it")}" })
        listOf(
            "Remember the milk is off. No, don't keep it.", "Remember the milk is off. I don't want to keep it.",
            "Remember the milk is off and don't keep it.", "Remember the meeting is private. Don't record it.",
            "Hey Jandal, remember the milk is off. Please don't keep it.",
        ).forEach {
            assertEquals(emptyList<String>() to null, beside(it), it)
            assertEquals(1, saves(router.route(it)).size, it)
        }
        val torch = router.route("Remember the milk is off. Turn on the torch. Don't keep it.") as RouteResult.Clauses
        assertEquals(2 to emptyList<String>(), torch.clauses.size to torch.skipped)
    }

    @Test
    fun `what else is said beside such a sentence is still answered`() {
        assertEquals(emptyList<String>() to "I've fallen.", beside("Remember the milk is off. Don't keep it, I've fallen."))
        assertEquals(emptyList<String>() to "I've fallen.", beside("Remember the milk is off. Don't keep it. I've fallen."))
        listOf("Don't hang up, I'm bleeding.", "Don't leave me.", "Don't let it spread.", "Don't let me eat it.", "Don't keep it I've fallen.", "Don't keep it in here help.",
            "Don't know how to stop it.", "Don't feel it anymore.", "Don't store the gate code.").forEach {
            assertEquals(it, beside("Remember the milk is off. $it").second)
        }
    }

    @Test
    fun `a line that says the fact is not stored never stands beside the save`() {
        listOf("Don't store the gate code.", "Don't save my gate code.", "Don't keep the number.", "Don't hold on to the milk.").forEach {
            assertEquals(1, saves(router.route("$gate $it")).size, it)
            assertEquals(emptyList<String>(), beside("$gate $it").first, it)
        }
    }

    @Test
    fun `a line that is true beside the save stays`() {
        assertEquals(listOf("I won't drink it."), beside("Remember the milk is off. Don't drink it.").first)
        assertEquals(listOf("I won't turn on the torch."), beside("$gate Don't turn on the torch.").first)
        assertEquals(listOf("I won't turn it off."), beside("$gate Turn on the torch. Don't turn it off.").first)
        assertEquals(listOf("I won't call them."), beside("$gate Don't call them.").first)
    }

    /** The other direction: these name the save or the memory, so nothing is saved and the reply says so. */
    @Test
    fun `a real take-back still saves nothing and says so`() {
        listOf(
            "Don't save that.", "Please don't save it.", "Don't remember that.", "Actually, don't save that.", "Scrap that.", "Don't save it to your memory.",
            "Don't save it in memory.", "Please don't keep it in your memory.", "Don't store that in memory.", "Don't put it in your memory.", "Don't put it in your notes.", "Don't keep that in your memories.",
            "Don't save that note.", "Don't save this one.", "Don't remember it for me.", "I don't want that saved.", "I don't want it remembered.",
        ).forEach {
            assertEquals(emptyList<String>(), saves(router.route("Remember the milk is off. $it")), it)
            assertEquals(listOf("I won't save that.") to null, beside("Remember the milk is off. $it"), it)
        }
    }

    @Test
    fun `notes that are not Jandal's are about the thing`() {
        listOf("Don't put it in my notes.", "Don't put it in the notes.", "Don't store it in my memories box.").forEach {
            assertEquals(1, saves(router.route("Remember the milk is off. $it")).size, it)
        }
    }

    @Test
    fun `a very long text routes as it did before`() {
        for (unit in listOf("oh no ", "no, ", "please, don't keep it, please ", "never mind, ", "Don't keep it. ")) for (length in listOf(2_001, 4_000, 15_000)) {
            val input = "Remember the milk is off. " + unit.repeat(length / unit.length + 1)
            assertEquals(router.routeTurn(input), router.route(input), "$unit $length")
        }
    }
}
