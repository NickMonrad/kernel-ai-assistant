package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.IntentClassifier
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.IntentRiskLevel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * ADR-0023 frames 2 to 4 and frame 3 (D7), #2634. The phrasings here are fresh: none is copied from golden.jsonl.
 * A spy classifier records every call, so each framed clause can be shown never to reach it.
 */
@DisplayName("Router frames 2-4 and D7 (#2634)")
class RouterFramesTest {

    /** Matches every input with a confident intent and records the argument of each call. */
    private class SpyClassifier : IntentClassifier {
        val calls = mutableListOf<String>()
        override fun classify(input: String): IntentClassifier.Classification? {
            calls += input
            return IntentClassifier.Classification("set_timer", 0.99f)
        }
    }

    private lateinit var spy: SpyClassifier
    private lateinit var router: QuickIntentRouter

    @BeforeEach
    fun setUp() {
        spy = SpyClassifier()
        router = QuickIntentRouter(classifier = spy)
    }

    private fun assertFrame(input: String, expected: FallThroughFrame) {
        val result = router.route(input)
        assertTrue(result is RouteResult.FallThrough, "'$input' should fall through, got $result")
        val fall = result as RouteResult.FallThrough
        assertEquals(expected, fall.frame, "frame for '$input'")
        assertNull(fall.bestGuess, "a framed fall-through has no best guess for '$input'")
        assertTrue(spy.calls.isEmpty(), "classifier was called for framed input '$input': ${spy.calls}")
    }

    /** The pre-PR router (debug bypass on): the oracle for what main did. */
    private val prePr: QuickIntentRouter by lazy { QuickIntentRouter(classifier = spy, frameBypass = { true }) }

    private fun describe(r: RouteResult): String = when (r) {
        is RouteResult.RegexMatch -> "RegexMatch:${r.intent.intentName}"
        is RouteResult.NeedsSlot -> "NeedsSlot:${r.intent.intentName}"
        is RouteResult.FallThrough -> "FallThrough:${r.frame}"
        else -> r::class.simpleName ?: "?"
    }

    /** Not framed, and the same outcome as the pre-PR router: a run, a slot, or an unframed fall-through. */
    private fun assertNotFramed(input: String, router: QuickIntentRouter = this.router) {
        val result = router.route(input)
        assertFalse(result is RouteResult.FallThrough && result.frame != null, "'$input' must not be framed, got $result")
        assertEquals(describe(prePr.route(input)), describe(result), "outcome for '$input' must match the pre-PR router")
    }

    /** Joined to a command by a separator: an unframed fall-through, as before this PR (until the PR 6 clause split). */
    private fun assertJoinedFallThrough(input: String) {
        val result = router.route(input)
        assertTrue(result is RouteResult.FallThrough && result.frame == null && result.bestGuess == null,
            "'$input' should be an unframed fall-through, got $result")
    }

    @Nested
    @DisplayName("Frame 2: negation")
    inner class Negation {

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(
            strings = [
                "don't stop the timer",
                "never delete my alarm",
                "I won't cancel the alarm",
                "please don't cancel my timer",
                "kia ora Jandal, don't set an alarm for 6",
            ],
        )
        fun `a negated command falls through with the Negation frame`(input: String) {
            assertFrame(input, FallThroughFrame.Negation)
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(strings = ["tomorrow don't cancel the alarm", "at 6pm don't set a timer", "on Friday don't cancel the timer"])
        fun `a leading adjunct does not hide the negation`(input: String) {
            assertFrame(input, FallThroughFrame.Negation)
        }

        @Test
        fun `don't forget is a request, not a negation`() {
            val result = router.route("don't forget to set an alarm for 7")
            assertTrue(result !is RouteResult.FallThrough || result.frame == null, "got $result")
        }
    }

    @Nested
    @DisplayName("Frame 3: statement and past")
    inner class Statement {

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(
            strings = [
                "I already set the alarm for 7",
                "I've already cancelled the alarm",
                "my timer is set for 10 minutes",
                "I just stopped the timer",
            ],
        )
        fun `a past clock command or a clock statement falls through`(input: String) {
            assertFrame(input, FallThroughFrame.Statement)
        }

        @Test
        fun `I've got to create an alarm asks am or pm`() {
            val result = router.route("I've got to create an alarm for 9")
            assertTrue(result is RouteResult.NeedsSlot, "got $result")
            assertEquals("set_alarm", (result as RouteResult.NeedsSlot).intent.intentName)
        }

        @Test
        fun `I have to set a timer runs the timer`() {
            val result = router.route("I have to set a timer for 3 minutes")
            assertTrue(result is RouteResult.RegexMatch, "got $result")
            assertEquals("set_timer", (result as RouteResult.RegexMatch).intent.intentName)
        }

        @Test
        fun `I've got to set an alarm asks am or pm`() {
            val result = router.route("I've got to set an alarm for 9")
            assertTrue(result is RouteResult.NeedsSlot, "got $result")
            assertEquals("set_alarm", (result as RouteResult.NeedsSlot).intent.intentName)
        }

        @Test
        fun `I need to cancel the alarm is a statement and runs nothing`() {
            assertFrame("I need to cancel the alarm later on", FallThroughFrame.Statement)
        }

        @Test
        fun `I've got to tell Alex to set an alarm is a statement`() {
            assertFrame("I've got to tell Alex to set an alarm for 9", FallThroughFrame.Statement)
        }

        @Test
        fun `I need to find a pharmacy runs find_nearby (D7 owner ruling 17 Dec)`() {
            assertEquals("RegexMatch:find_nearby", describe(router.route("I need to find a pharmacy")))
        }

        @Test
        fun `a timed adjunct before a statement keeps the statement`() {
            assertFrame("tonight I had stopped the timer", FallThroughFrame.Statement)
        }
    }

    @Nested
    @DisplayName("Frame 4: question about acting")
    inner class Question {

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(
            strings = [
                "should I set an alarm",
                "did I delete an alarm",
                "what happens if I delete the alarm",
                "how do I stop the timer",
                "this evening should I set an alarm for 8",
            ],
        )
        fun `a question about acting falls through with the Question frame`(input: String) {
            assertFrame(input, FallThroughFrame.Question)
        }

        @Test
        fun `a question without an acting verb is not framed`() {
            val result = router.route("when is my next alarm")
            assertTrue(result !is RouteResult.FallThrough || result.frame == null, "got $result")
        }
    }

    @Nested
    @DisplayName("Question head is I + should / did / can / how / what if only (H1)")
    inner class QuestionHeadLimits {

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(strings = ["can we play some music", "shall we play some music", "could I set an alarm for 6am"])
        fun `these are not framed`(input: String) {
            assertNotFramed(input)
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(strings = ["should I set an alarm", "did I delete an alarm"])
        fun `these are framed as questions`(input: String) {
            assertFrame(input, FallThroughFrame.Question)
        }
    }

    @Nested
    @DisplayName("A frame head joined to a command is not framed (H2)")
    inner class JoinedCommands {

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(
            strings = [
                "don't play that, play some jazz",
                "don't call mum, call dad",
                "no, don't set it for 7, set it for 8",
                "you didn't set my alarm, set it for 7 please",
                "I've got to be up at 5 so set an alarm for 4:30",
                "I have to leave at 7, can you remind me at 6:30",
                "I have to wake up at 6, set an alarm",
                "don't remind me, just set a timer",
                "should I set an alarm? set one for 7",
            ],
        )
        fun `joined to a command falls through unframed`(input: String) {
            assertJoinedFallThrough(input)
        }

        @Test
        fun `a negated sentence before a command drops the negation and runs only the command`() {
            // ADR 0023 PR a2.2: "don't call mum" never runs; "call dad" is the one clause left, with its own confirmation.
            assertEquals(listOf("make_call"), clauseIntents(router.route("don't call mum. call dad")))
        }
    }

    @Nested
    @DisplayName("Adjuncts and the bypass switch")
    inner class AdjunctsAndBypass {

        @Test
        fun `three leading adjuncts still reach the negation`() {
            assertFrame("tonight tomorrow at 5 don't cancel the alarm", FallThroughFrame.Negation)
        }

        @Test
        fun `make sure after a negation is not a command, so it stays framed`() {
            assertFrame("don't remind me, make sure it's quiet", FallThroughFrame.Negation)
        }

        @Test
        fun `the debug bypass skips the frame steps`() {
            val bypassed = QuickIntentRouter(classifier = null, frameBypass = { true })
            val result = bypassed.route("don't cancel the alarm")
            assertFalse(result is RouteResult.FallThrough && result.frame != null, "bypass must not frame, got $result")
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(strings = ["don't stop the music", "don't turn off the lights", "don't play that, play some jazz"])
        fun `the bypass keeps main's negation fall-through`(input: String) {
            val bypassed = QuickIntentRouter(classifier = null, frameBypass = { true })
            val result = bypassed.route(input)
            assertTrue(result is RouteResult.FallThrough && result.frame == null, "'$input' bypass must be an unframed fall-through, got $result")
        }

        @Test
        fun `the bypass routes I need to call mum as main did`() {
            val bypassed = QuickIntentRouter(classifier = null, frameBypass = { true })
            assertEquals("RegexMatch:make_call", describe(bypassed.route("I need to call mum")))
        }

        @Test
        fun `the bypass routes I need to cancel my 6am alarm as main did`() {
            val bypassed = QuickIntentRouter(classifier = null, frameBypass = { true })
            assertEquals("RegexMatch:cancel_alarm", describe(bypassed.route("I need to cancel my 6am alarm")))
        }
    }

    @Nested
    @DisplayName("D7 (owner ruling 17 Dec 2026): I need to X runs a plain command; cancel or stop of an alarm or timer does not")
    inner class D7Runs {

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(
            strings = [
                "I need to cancel my 6am alarm",
                "I need to delete my timer",
                "I need to dismiss the alarm",
                "I need to stop the timer",
                "I need to turn off the alarm",
            ],
        )
        fun `cancel or stop of an alarm or timer stays a statement`(input: String) {
            assertFrame(input, FallThroughFrame.Statement)
        }

        @Test
        fun `I need to call mum is a statement, make_call is HIGH risk (owner 17 Dec)`() {
            assertFrame("I need to call mum", FallThroughFrame.Statement)
        }

        @Test
        fun `I need to set a reminder to pay the power bill at 5 restores the NeedsSlot`() {
            assertEquals("NeedsSlot:add_reminder", describe(router.route("I need to set a reminder to pay the power bill at 5")))
        }

        @Test
        fun `I need to find a pharmacy runs find_nearby`() {
            assertEquals("RegexMatch:find_nearby", describe(router.route("I need to find a pharmacy")))
        }

        @Test
        fun `I need to add milk to the shopping list runs add_to_list`() {
            assertEquals("RegexMatch:add_to_list", describe(router.route("I need to add milk to the shopping list")))
        }
    }

    @Nested
    @DisplayName("Polite requests stay requests")
    inner class Polite {

        @Test
        fun `don't set an alarm, please stays a negation`() {
            assertFrame("don't set an alarm, please", FallThroughFrame.Negation)
        }

        @Test
        fun `I have stopped the timer, thanks stays a statement`() {
            assertFrame("I have stopped the timer, thanks", FallThroughFrame.Statement)
        }

        @Test
        fun `can't you just set an alarm for 7 sets the alarm`() {
            val result = router.route("can't you just set an alarm for 7")
            assertTrue(result is RouteResult.NeedsSlot, "got $result")
            assertEquals("set_alarm", (result as RouteResult.NeedsSlot).intent.intentName)
        }
    }

    /** One phrasing per HIGH-risk intent. The coverage test below fails if a HIGH intent has no phrasing here. */
    private val HIGH_SAMPLES = mapOf(
        "make_call" to "call mum",
        "send_sms" to "text Sarah running late",
        "send_email" to "email Sarah the invoice",
        "remove_important_date" to "remove Sarah's birthday",
        "remove_from_list" to "delete eggs from my grocery list",
    )

    @Nested
    @DisplayName("Owner 17 Dec: HIGH-risk intents never run from a frame; can I runs plain commands")
    inner class HighRiskAndCanI {

        @Test
        fun `every HIGH contract has a sample phrasing, so the block below covers it`() {
            // #2673, #2960: forget_memory, confirm_forget_memory, undo_forget and run_js are HIGH but reach the gate from chat or the
            // model, not from a router regex, so they need no router sample. The frame rule still covers them.
            val routerHigh = IntentContractRegistry().intentsWithRisk(IntentRiskLevel.HIGH) -
                setOf("forget_memory", "confirm_forget_memory", "undo_forget", "run_js")
            assertEquals(HIGH_SAMPLES.keys, routerHigh)
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(strings = ["make_call", "send_sms", "send_email", "remove_important_date", "remove_from_list"])
        fun `a HIGH intent is a statement under I need to`(intent: String) {
            val sample = HIGH_SAMPLES.getValue(intent)
            assertEquals("$intent", intentOf(router.route(sample)), "sample for $intent must route to it alone")
            assertFrame("I need to $sample", FallThroughFrame.Statement)
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(strings = ["make_call", "send_sms", "send_email", "remove_important_date", "remove_from_list"])
        fun `a HIGH intent is a question under can I`(intent: String) {
            val sample = HIGH_SAMPLES.getValue(intent)
            assertFrame("can I $sample", FallThroughFrame.Question)
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(
            strings = [
                "can I set a timer for 5 minutes",
                "can I play some music",
                "can I add eggs to the shopping list",
                "can I turn on the torch",
            ],
        )
        fun `can I plus a plain command runs it`(input: String) {
            val result = router.route(input)
            assertTrue(result is RouteResult.RegexMatch || result is RouteResult.NeedsSlot, "'$input' got $result")
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(
            strings = [
                "can I set two timers at once",
                "can I set an alarm for 6 without it ringing",
                "can I set a timer from the lock screen",
                "can I play music while the timer's running",
                "can I set alarms on this",
            ],
        )
        fun `can I with a capability marker stays a question`(input: String) {
            assertFrame(input, FallThroughFrame.Question)
        }

        @Test
        fun `can you set a timer is still a polite request, unchanged`() {
            assertEquals("set_timer", intentOf(router.route("can you set a timer for 5 minutes")))
        }

        @Test
        fun `should I and did I stay framed questions`() {
            assertFrame("should I set an alarm for 9 at once", FallThroughFrame.Question)
            assertFrame("did I delete an alarm", FallThroughFrame.Question)
        }

        private fun intentOf(r: RouteResult): String? = when (r) {
            is RouteResult.RegexMatch -> r.intent.intentName
            is RouteResult.NeedsSlot -> r.intent.intentName
            else -> null
        }
    }

    @Nested
    @DisplayName("Final review (17 Dec): adverbs, need-to variants, smart-home guard, while")
    inner class FinalReview {

        private fun intentName(r: RouteResult): String? = when (r) {
            is RouteResult.RegexMatch -> r.intent.intentName
            is RouteResult.NeedsSlot -> r.intent.intentName
            else -> null
        }

        @Test
        fun `M1 can I just set a timer runs set_timer`() {
            assertEquals("set_timer", intentName(router.route("can I just set a timer for 5 minutes")))
        }

        @Test
        fun `M1 can I also set an alarm for 7 runs the set_alarm path`() {
            assertEquals("set_alarm", intentName(router.route("can I also set an alarm for 7")))
        }

        @Test
        fun `M1 can I just stop the timer runs like the bare command`() {
            assertEquals(intentName(router.route("stop the timer")), intentName(router.route("can I just stop the timer")))
            assertEquals("cancel_timer", intentName(router.route("can I just stop the timer")))
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(
            strings = ["can I cancel my alarm", "can I stop the timer", "can I just cancel my 7am alarm", "can I cancel the 10 minute timer"],
        )
        fun `can I cancel or stop runs exactly like the bare command (owner 17 Dec)`(input: String) {
            val bare = input.removePrefix("can I just ").removePrefix("can I ")
            assertEquals(intentName(router.route(bare)), intentName(router.route(input)), "'$input' vs bare '$bare'")
            assertTrue(intentName(router.route(input)) != null, "'$input' should run, got ${router.route(input)}")
        }

        @Test
        fun `can I cancel with a capability marker stays a question`() {
            assertFrame("can I cancel an alarm from the lock screen", FallThroughFrame.Question)
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(
            strings = [
                "I really need to cancel the alarm",
                "I just need to stop the timer",
                "I gotta cancel the alarm",
                "I've gotta stop the alarm",
                "I really gotta stop the timer",
                "I've got to cancel my timer",
            ],
        )
        fun `M2 a cancel or stop under any need-to variant stays a statement`(input: String) {
            assertFrame(input, FallThroughFrame.Statement)
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(
            strings = [
                "I really need to call mum",
                "I gotta call mum",
                "I've gotta email Sarah the invoice",
                "I just need to text Sarah running late",
            ],
        )
        fun `M2 a HIGH intent under any need-to variant is a statement`(input: String) {
            assertFrame(input, FallThroughFrame.Statement)
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(
            strings = [
                "can I please call mum",
                "can I quickly text Sarah running late",
                "can I go ahead and call mum",
            ],
        )
        fun `M2 a HIGH intent under can I with a please, quickly or go ahead is a question`(input: String) {
            assertFrame(input, FallThroughFrame.Question)
        }

        @Test
        fun `M2 a plain command under a need-to variant still runs`() {
            assertEquals("add_to_list", intentName(router.route("I really need to add milk to the shopping list")))
        }

        @Test
        fun `L1 can I turn the alarm off is framed and runs nothing`() {
            assertFrame("can I turn the alarm off", FallThroughFrame.Question)
        }

        @Test
        fun `L1 I need to turn the alarm off is framed and runs nothing`() {
            assertFrame("I need to turn the alarm off", FallThroughFrame.Statement)
        }

        @Test
        fun `L3 while as a duration is not a capability marker`() {
            assertFalse(RouterFrames.hasCapabilityMarker("set a timer for a while"))
            assertFalse(RouterFrames.hasCapabilityMarker("set a timer for a while please"))
        }

        @Test
        fun `L3 while before a clause still is a marker`() {
            assertTrue(RouterFrames.hasCapabilityMarker("play music while the timer is running"))
        }

        @Test
        fun `can you set a timer stays unchanged`() {
            assertEquals("set_timer", intentName(router.route("can you set a timer for 5 minutes")))
        }
    }

    @Nested
    @DisplayName("Frame 5: remind (#2635, #2615, #2582)")
    inner class Remind {

        /** The reminder's slot, when the route asks for it: the item and the missing slot name. */
        private fun askedSlot(input: String): Pair<String, String?> {
            val result = router.route(input)
            assertTrue(result is RouteResult.NeedsSlot, "'$input' should ask for a slot, got $result")
            val asked = result as RouteResult.NeedsSlot
            assertEquals("add_reminder", asked.intent.intentName, "intent for '$input'")
            return asked.intent.params["item"].orEmpty() to asked.missingSlot.name
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(
            strings = [
                "remind me to cancel the alarm",
                "tomorrow remind me to cancel the alarm",
                "remind me to stop the timer",
                "remind me to set an alarm for 7",
                "remind me to ask Tom to set an alarm for 8",
                "remind me to cancel the alarm for 7",
                "add a reminder to switch off the alarm",
                "don't forget to remind me to cancel the alarm",
                "remember to remind me to stop the timer",
                "don't let me forget to cancel the alarm",
            ],
        )
        fun `a remind task that is a clock command never runs and the reminder asks its own time`(input: String) {
            val (_, slot) = askedSlot(input)
            assertEquals("time", slot, "missing slot for '$input'")
            assertTrue(spy.calls.isEmpty(), "classifier was called for '$input': ${spy.calls}")
        }

        @Test
        fun `a time-first reminder whose task is a cancel keeps its own time and runs nothing`() {
            val result = router.route("set a reminder for 5pm to cancel the alarm")
            assertTrue(result is RouteResult.RegexMatch, "got $result")
            val intent = (result as RouteResult.RegexMatch).intent
            assertEquals("add_reminder", intent.intentName)
            assertEquals("cancel the alarm", intent.params["item"])
            assertEquals("17:00", intent.params["time"])
        }

        @Test
        fun `a time inside a nested frame stays in the item`() {
            val (item, slot) = askedSlot("remind me to ask Tom to set an alarm for 8")
            assertEquals("ask Tom to set an alarm for 8", item)
            assertEquals("time", slot)
        }

        @Test
        fun `a clock task keeps its own time in the item and the reminder asks its own`() {
            val (item, slot) = askedSlot("remind me to set an alarm for 7")
            assertEquals("set an alarm for 7", item)
            assertEquals("time", slot)
        }

        @ParameterizedTest(name = "[{index}] {0} -> {1}")
        @org.junit.jupiter.params.provider.CsvSource(
            delimiter = '|',
            value = [
                "remind me to stop the timer at 5pm|stop the timer at 5pm",
                "remind me to stop the timer by 5pm|stop the timer by 5pm",
                "remind me to turn off the alarm at 7pm|turn off the alarm at 7pm",
            ],
        )
        fun `a cancel task keeps its trailing time, and the reminder asks its own time (#2745)`(input: String, item: String) {
            val result = router.route(input)
            assertTrue(result is RouteResult.NeedsSlot, "got $result for '$input'")
            val asked = result as RouteResult.NeedsSlot
            assertEquals("add_reminder", asked.intent.intentName, "intent for '$input'")
            assertEquals(item, asked.intent.params["item"], "item for '$input'")
            assertEquals("time", asked.missingSlot.name, "slot for '$input'")
            assertTrue(spy.calls.isEmpty(), "classifier was called for '$input': ${spy.calls}")
        }

        @Test
        fun `a cancel task with a trailing day takes the day and asks its time`() {
            val result = router.route("remind me to cancel the alarm on friday")
            assertTrue(result is RouteResult.NeedsSlot, "got $result")
            val asked = result as RouteResult.NeedsSlot
            assertEquals("add_reminder", asked.intent.intentName)
            assertEquals("cancel the alarm", asked.intent.params["item"])
            assertEquals("friday", asked.intent.params["day"])
            assertEquals("time", asked.missingSlot.name)
            assertTrue(spy.calls.isEmpty(), "classifier was called: ${spy.calls}")
        }

        @ParameterizedTest(name = "[{index}] {0} -> {1} {2}")
        @org.junit.jupiter.params.provider.CsvSource(
            delimiter = '|',
            value = [
                "remind me at noon to eat lunch|eat lunch|12:00",
                "remind me to eat lunch at noon|eat lunch|12:00",
                "remind me at midnight to lock the back door|lock the back door|0:00",
            ],
        )
        fun `noon and midnight are read as clock times`(input: String, item: String, time: String) {
            val result = router.route(input)
            assertTrue(result is RouteResult.RegexMatch, "got $result for '$input'")
            val intent = (result as RouteResult.RegexMatch).intent
            assertEquals("add_reminder", intent.intentName, "intent for '$input'")
            assertEquals(item, intent.params["item"], "item for '$input'")
            assertEquals(time, intent.params["time"], "time for '$input'")
        }

        @Test
        fun `a get-up or wake-up reminder with a time reaches the old path`() {
            assertNotFramed("remind me to get up at 6")
            assertNotFramed("remind me to wake up at 6am")
        }

        @Test
        fun `a bare sun after a noun lead is task text and a bare sat after a verb phrase is a day`() {
            val (item, slot) = askedSlot("remind me to sit in the sun")
            assertEquals("sit in the sun", item)
            assertEquals("time", slot)
            val result = router.route("remind me to sit in the sun at 5pm")
            assertTrue(result is RouteResult.RegexMatch, "got $result")
            val intent = (result as RouteResult.RegexMatch).intent
            assertEquals("sit in the sun", intent.params["item"])
            assertNull(intent.params["day"])
            assertEquals("17:00", intent.params["time"])
        }

        @Test
        fun `some before a noun keeps the noun in the item and is not a day`() {
            val result = router.route("remind me to get some sun at 2pm")
            assertTrue(result is RouteResult.RegexMatch, "got $result")
            val intent = (result as RouteResult.RegexMatch).intent
            assertEquals("get some sun", intent.params["item"])
            assertNull(intent.params["day"])
        }

        @Test
        fun `on sat is read as saturday`() {
            val (item, slot) = askedSlot("remind me to go out on sat")
            assertEquals("go out", item)
            assertEquals("time", slot)
            assertEquals("saturday", (router.route("remind me to go out on sat") as RouteResult.NeedsSlot).intent.params["day"])
        }

        @Test
        fun `the adjunct day is kept and the time is still asked`() {
            val result = router.route("tomorrow remind me to cancel the alarm")
            assertTrue(result is RouteResult.NeedsSlot)
            assertEquals("tomorrow", (result as RouteResult.NeedsSlot).intent.params["day"])
        }

        @Test
        fun `a time-first reminder takes its time and its task`() {
            val result = router.route("set a reminder for 5pm to call mum")
            assertTrue(result is RouteResult.RegexMatch, "got $result")
            val intent = (result as RouteResult.RegexMatch).intent
            assertEquals("add_reminder", intent.intentName)
            assertEquals("call mum", intent.params["item"])
            assertEquals("17:00", intent.params["time"])
        }

        @Test
        fun `a plain task with a trailing time keeps the reminder time`() {
            val result = router.route("remind me to buy milk at 5pm")
            assertTrue(result is RouteResult.RegexMatch, "got $result")
            assertEquals("17:00", (result as RouteResult.RegexMatch).intent.params["time"])
        }

        @Test
        fun `a get-up or wake-up task falls through unframed`() {
            assertNotFramed("remind me to get up at dawn")
        }

        @Test
        fun `a reminder with no task keeps the old path`() {
            assertEquals("add_reminder", (router.route("remind me") as RouteResult.NeedsSlot).intent.intentName)
        }

        @Test
        fun `the debug bypass skips the frame and keeps the pre-PR route`() {
            val result = prePr.route("remind me to cancel the alarm")
            assertEquals("add_reminder", (result as RouteResult.NeedsSlot).intent.intentName)
            assertEquals("cancel the alarm", result.intent.params["item"])
        }
    }

    @Nested
    @DisplayName("Frames 6, 6b, 7 and 8: remember, don't forget, forget (#2636)")
    inner class Memory {

        /** The intent name of a regex or slot route, or null for a fall-through. */
        private fun intentOf(input: String): String? = when (val r = router.route(input)) {
            is RouteResult.RegexMatch -> r.intent.intentName
            is RouteResult.NeedsSlot -> r.intent.intentName
            else -> null
        }

        /** The params of a regex route, asserting it is [intent]. */
        private fun paramsOf(input: String, intent: String): Map<String, String> {
            val result = router.route(input)
            assertTrue(result is RouteResult.RegexMatch, "'$input' should route to $intent, got $result")
            val matched = (result as RouteResult.RegexMatch).intent
            assertEquals(intent, matched.intentName, "intent for '$input'")
            assertTrue(spy.calls.isEmpty(), "classifier was called for framed input '$input': ${spy.calls}")
            return matched.params
        }

        @ParameterizedTest(name = "[{index}] {0} stores its content verbatim")
        @org.junit.jupiter.params.provider.CsvSource(
            delimiter = '|',
            value = [
                "remember that the shed code is 4471|the shed code is 4471",
                "note that the gate code is 0093|the gate code is 0093",
                "keep in mind that Ben is allergic to bees|Ben is allergic to bees",
            ],
        )
        fun `frame 6 stores the text after remember that as the memory, verbatim`(input: String, content: String) {
            assertEquals(content, paramsOf(input, "save_memory")["content"], "content for '$input'")
        }

        @Test
        fun `frame 6 keeps a set alarm inside the memory and runs nothing`() {
            assertEquals("I set an alarm for 7", paramsOf("remember that I set an alarm for 7", "save_memory")["content"])
        }

        @Test
        fun `a named birthday under remember that keeps the important-date rule`() {
            assertEquals("save_important_date", intentOf("remember that Nan's birthday is 3 June"))
        }

        @Test
        fun `remember this with nothing after it is not a frame 6 memory`() {
            assertNotFramed("remember this")
        }

        @Test
        fun `rule 1 a set timer that starts the task runs`() {
            assertEquals("set_timer", intentOf("remember to set a timer for 10 minutes"))
        }

        @Test
        fun `rule 1 a calendar event with a calendar verb is created (owner ruling 17 Dec)`() {
            assertEquals("create_calendar_event", intentOf("don't forget to put the orthodontist in my calendar for Monday at 9"))
        }

        @Test
        fun `rule 2 a cancel of an alarm is a to-do item and never runs`() {
            val (item, list) = listAddOf("remember to clear the alarm for the gym")
            assertEquals("clear the alarm for the gym", item)
            assertEquals("to-do list", list)
        }

        @Test
        fun `rule 2 a device command is a to-do item and never runs`() {
            val (item, list) = listAddOf("don't forget to turn the bedroom fan up")
            assertEquals("turn the bedroom fan up", item)
            assertEquals("to-do list", list)
        }

        @Test
        fun `rule 4 a task with a day and a clock time is a reminder`() {
            val params = paramsOf("remember to ring the vet on Tuesday at 10am", "add_reminder")
            assertEquals("ring the vet", params["item"])
            assertEquals("tuesday", params["day"])
            assertEquals("10:00", params["time"])
        }

        @Test
        fun `rule 5 a grocery task goes to the shopping list`() {
            val (item, list) = listAddOf("remember to buy printer ink")
            assertEquals("printer ink", item)
            assertEquals("shopping list", list)
        }

        @ParameterizedTest(name = "[{index}] {0} is a to-do item, not a grocery item")
        @ValueSource(strings = ["remember to pick up the kids", "remember to grab a coffee with Priya", "remember to order printer ink"])
        fun `rule 5 a person or an action that is not grocery-shaped goes to the to-do list`(input: String) {
            val (_, list) = listAddOf(input)
            assertEquals("to-do list", list, "list for '$input'")
        }

        @Test
        fun `rule 5 a named list takes the item`() {
            val (item, list) = listAddOf("don't forget to add a new cable to the party list")
            assertEquals("a new cable", item)
            assertEquals("party list", list)
        }

        @Test
        fun `a message task is framed and never sends or runs`() {
            assertTrue(router.route("remember to text the plumber that the tap is fixed") is RouteResult.FallThrough)
            assertTrue(spy.calls.isEmpty(), "classifier was called: ${spy.calls}")
        }

        @Test
        fun `frame 6b a grocery noun phrase goes to the shopping list`() {
            val (item, list) = listAddOf("don't forget the coffee beans")
            assertEquals("coffee beans", item)
            assertEquals("shopping list", list)
        }

        @Test
        fun `frame 6b a timed noun phrase is a reminder with its time`() {
            val params = paramsOf("don't forget the vet at 4pm tomorrow", "add_reminder")
            assertEquals("the vet", params["item"])
            assertEquals("16:00", params["time"])
            assertEquals("tomorrow", params["day"])
        }

        @Test
        fun `frame 8 a forgotten fact is a memory and the lamp it names is not switched on`() {
            assertEquals("forget_memory", intentOf("forget that the lamp is on"))
        }

        @Test
        fun `frame 8 a forget with a command head is never a memory`() {
            assertNotEquals("forget_memory", intentOf("forget that set a timer for 5"))
        }

        @Test
        fun `joined to a command, a remember-to task never cancels the timer`() {
            assertNotEquals("cancel_timer", intentOf("remember to buy milk and stop the timer"))
        }

        @Test
        fun `the debug bypass keeps the pre-PR memory route for remember to cancel the alarm`() {
            assertEquals("save_memory", (prePr.route("remember to cancel the alarm") as RouteResult.RegexMatch).intent.intentName)
        }

        @ParameterizedTest(name = "[{index}] {0} is a memory, not a shopping item (H1)")
        @ValueSource(
            strings = [
                "don't forget the dentist",
                "don't forget the plumber",
                "don't forget the vet",
                "don't forget Tom",
                "don't forget Grandma",
                "don't forget the rent",
                "don't forget the bins",
                "don't forget your passport",
            ],
        )
        fun `frame 6b a bare noun with no grocery signal is a memory`(input: String) {
            paramsOf(input, "save_memory")
        }

        @ParameterizedTest(name = "[{index}] {0} is a to-do item, not shopping (H1)")
        @ValueSource(strings = ["remember to pick up Tom", "don't forget to pick up Mia", "remember to grab Tom from school"])
        fun `frame 7 pick up or grab with no grocery signal is a to-do item`(input: String) {
            val (_, list) = listAddOf(input)
            assertEquals("to-do list", list, "list for '$input'")
        }

        @ParameterizedTest(name = "[{index}] {0} is still a shopping item")
        @ValueSource(
            strings = [
                "don't forget the butter",
                "remember to buy eggs and bread",
                "don't forget 2 litres of milk",
                "remember to grab some bananas",
            ],
        )
        fun `a grocery signal (food word, quantity or list of food) still goes to the shopping list`(input: String) {
            val (_, list) = listAddOf(input)
            assertEquals("shopping list", list, "list for '$input'")
        }

        @ParameterizedTest(name = "[{index}] {0} is vetoed and falls through (M1)")
        @ValueSource(
            strings = [
                "forget that turn off the lights",
                "forget that turn on the lamp",
                "forget that play some music",
                "forget that I like tea and turn off the lights",
            ],
        )
        fun `a vetoed forget ends in a framed fall-through and never runs the command`(input: String) {
            val result = router.route(input)
            assertTrue(result is RouteResult.FallThrough, "'$input' should fall through, got $result")
            assertTrue(spy.calls.isEmpty(), "classifier was called for framed input '$input': ${spy.calls}")
        }

        @ParameterizedTest(name = "[{index}] {0} is not a remember-that memory (question)")
        @ValueSource(strings = ["remember who called", "remember why I came in here", "remember which bin is the recycling"])
        fun `frame 6 leaves a question to the other routes`(input: String) {
            assertNotEquals("save_memory", intentOf(input), "'$input' is a question, not a memory")
        }

        @Test
        fun `a day part alone is kept in the whole task, not cut to a reminder item`() {
            val (item, list) = listAddOf("remember to block out Friday afternoon")
            assertEquals("block out Friday afternoon", item)
            assertEquals("to-do list", list)
        }

        @ParameterizedTest(name = "[{index}] {0} is a memory: a food word that is not the head noun (MED-1)")
        @ValueSource(strings = ["don't forget the water bill", "don't forget the fish tank", "don't forget the oil change"])
        fun `a food word used as a modifier is not a grocery item`(input: String) {
            paramsOf(input, "save_memory")
        }

        @ParameterizedTest(name = "[{index}] {0} is a to-do item (MED-1)")
        @ValueSource(
            strings = [
                "remember to pick up the chicken coop",
                "remember to pick up litter",
                "remember to pick up the water bill",
                "remember to buy the oil change",
            ],
        )
        fun `a service or a food modifier with pick up or buy is a to-do item`(input: String) {
            assertEquals("to-do list", listAddOf(input).second, "list for '$input'")
        }

        @ParameterizedTest(name = "[{index}] {0} is shopping (MED-2)")
        @ValueSource(
            strings = [
                "remember to get milk, eggs and flour",
                "remember to pick up sunscreen",
                "remember to pick up avocados",
                "don't forget the hummus",
                "remember to pick up tortillas",
                "remember to grab a cake",
            ],
        )
        fun `everyday groceries are shopping`(input: String) {
            assertEquals("shopping list", listAddOf(input).second, "list for '$input'")
        }

        @Test
        fun `get a service is a to-do item, not shopping (MED-2)`() {
            assertEquals("to-do list", listAddOf("remember to get the car serviced").second)
        }

        @ParameterizedTest(name = "[{index}] {0} is not a grocery list (LOW-1)")
        @ValueSource(strings = ["remember to pick up Tom and some milk", "don't forget Tom and some milk"])
        fun `one food word does not make the whole list a grocery list`(input: String) {
            val result = router.route(input)
            val list = (result as? RouteResult.RegexMatch)?.intent?.params?.get("list_name")
            assertNotEquals("shopping list", list, "'$input' must not be shopping, got $result")
        }

        @ParameterizedTest(name = "[{index}] {0} is a framed statement fall-through (M1, LOW-2)")
        @ValueSource(strings = ["forget that unlock the door", "forget that lock the back door"])
        fun `a vetoed forget with a lock command is a framed statement, never run`(input: String) {
            val result = router.route(input)
            assertTrue(result is RouteResult.FallThrough, "'$input' should fall through, got $result")
            assertEquals(FallThroughFrame.Statement, (result as RouteResult.FallThrough).frame)
        }

        @ParameterizedTest(name = "[{index}] {0} is a to-do item, not shopping (round 4, MED-1)")
        @ValueSource(
            strings = [
                "remember to get Sarah from the airport",
                "remember to get Jack from school",
                "remember to get Tom",
                "remember to add Tom",
                "remember to buy Tom lunch",
                "remember to get the car washed",
                "remember to get a flu shot",
                "remember to get the bins out",
                "remember to buy a new phone",
            ],
        )
        fun `every grocery verb needs a food signal, so these are to-do items`(input: String) {
            assertEquals("to-do list", listAddOf(input).second, "list for '$input'")
        }

        @ParameterizedTest(name = "[{index}] {0} is not shopping (round 4, MED-1)")
        @ValueSource(strings = ["remember to get ready", "remember to get some sleep", "remember to get up early"])
        fun `get with no object is never shopping`(input: String) {
            val list = (router.route(input) as? RouteResult.RegexMatch)?.intent?.params?.get("list_name")
            assertNotEquals("shopping list", list, "'$input' must not be shopping")
        }

        @ParameterizedTest(name = "[{index}] {0} is shopping (round 4, MED-2)")
        @ValueSource(
            strings = [
                "remember to grab chicken breasts",
                "don't forget the chicken breasts",
                "remember to grab mac and cheese",
                "don't forget mac and cheese",
                "remember to pick up eggs please",
                "remember to pick up chicken thighs",
                "remember to buy steak",
                "remember to buy sourdough",
                "remember to buy cheddar",
                "remember to buy loo paper",
            ],
        )
        fun `cuts, units with and, courtesy words and the gaps are shopping`(input: String) {
            assertEquals("shopping list", listAddOf(input).second, "list for '$input'")
        }

        @ParameterizedTest(name = "[{index}] {0} still works (round 4, keep)")
        @ValueSource(
            strings = [
                "remember to pick up toilet paper",
                "remember to buy dog food",
                "remember to buy peanut butter",
                "remember to buy olive oil",
                "remember to buy a loaf of bread",
                "remember to buy 2 litres of milk",
                "remember to buy salt and pepper",
                "remember to pick up fish and chips",
                "remember to add milk, eggs and flour",
            ],
        )
        fun `the everyday groceries that already worked still go to shopping`(input: String) {
            assertEquals("shopping list", listAddOf(input).second, "list for '$input'")
        }

        @ParameterizedTest(name = "[{index}] {0} is a to-do: a person with an object (round 5, MED-1b)")
        @ValueSource(strings = ["remember to buy Ella a pie", "remember to buy Sarah a coffee", "remember to get Nikau some chips"])
        fun `buy or get a person and a food is a to-do item, not shopping`(input: String) {
            assertEquals("to-do list", listAddOf(input).second, "list for '$input'")
        }

        @ParameterizedTest(name = "[{index}] {0} is shopping (round 5, keep)")
        @ValueSource(strings = ["remember to buy some chips", "remember to buy a pie", "remember to get a loaf of bread"])
        fun `plain buy or get with a determiner and a food is shopping`(input: String) {
            assertEquals("shopping list", listAddOf(input).second, "list for '$input'")
        }

        @ParameterizedTest(name = "[{index}] {0} is shopping (round 5, LOW-3)")
        @ValueSource(strings = ["remember to buy spaghetti", "remember to buy toothbrushes", "remember to buy dishwashing liquid"])
        fun `spaghetti, toothbrushes and dishwashing liquid are shopping`(input: String) {
            assertEquals("shopping list", listAddOf(input).second, "list for '$input'")
        }

        private fun listAddOf(input: String): Pair<String?, String?> {
            val params = paramsOf(input, "add_to_list")
            return params["item"] to params["list_name"]
        }
    }

    /** #2724, #2744, #2787 and the noun-phrase question frame (ADR-0023 PR 2, #2634). Phrasings are fresh, not copied from golden.jsonl. */
    @Nested
    @DisplayName("Negation, remind-that and noun-phrase question frames (#2634, #2724, #2744, #2787)")
    inner class PrFrames {

        @ParameterizedTest(name = "[{index}] {0} is a negation and never reaches the classifier")
        @ValueSource(
            strings = [
                "no need to set an alarm for 6, I'm already up",
                "no need to cancel the alarm",
                "no need to set a timer, I've got it",
                "tomorrow don't cancel the alarm",
                "at 5pm don't set an alarm for 6",
            ],
        )
        fun `no need to and an adjunct before a negation are framed negations`(input: String) {
            assertFrame(input, FallThroughFrame.Negation)
        }

        @ParameterizedTest(name = "[{index}] {0} is a question and never reaches the classifier")
        @ValueSource(strings = ["should I set an alarm for 7", "did I delete the alarm for 7", "did I cancel the alarm", "should I cancel the alarm"])
        fun `should I and did I about an alarm are framed questions`(input: String) {
            assertFrame(input, FallThroughFrame.Question)
        }

        @ParameterizedTest(name = "[{index}] {0} is a framed question, not an alarm (#2787)")
        @ValueSource(strings = ["is a 7am alarm too early", "would a 6am alarm be too early", "is 6:30 too early for an alarm"])
        fun `noun-phrase questions about an alarm fall through as questions`(input: String) {
            assertFrame(input, FallThroughFrame.Question)
        }

        @ParameterizedTest(name = "[{index}] {0} reads the timer (#2787)")
        @ValueSource(strings = ["is my 20 minute timer finished", "how long is my 20 minute timer", "what's the 20 minute timer at"])
        fun `status questions about my own timer with its duration read get_timer_remaining`(input: String) {
            val result = router.route(input)
            assertTrue(result is RouteResult.RegexMatch && result.intent.intentName == "get_timer_remaining",
                "'$input' should read the timer, got $result")
            assertTrue(spy.calls.isEmpty(), "classifier was called for '$input': ${spy.calls}")
        }

        @Test
        fun `a duration question about my timer that is not a status read stays a framed question`() {
            assertFrame("is my 20 minute timer enough for rice", FallThroughFrame.Question)
        }

        /** Ungated (#2634 review, HIGH): no frame, so the model keeps its tools; the classifier never sees it. */
        private fun assertUngatedFallThrough(input: String) {
            val result = router.route(input)
            assertTrue(result is RouteResult.FallThrough && result.frame == null && result.bestGuess == null,
                "'$input' must fall through ungated, got $result")
            assertTrue(spy.calls.isEmpty(), "classifier was called for '$input': ${spy.calls}")
        }

        @ParameterizedTest(name = "[{index}] {0} falls through ungated; its command never runs (#2744)")
        @ValueSource(
            strings = [
                "remind me that I set an alarm for 7",
                "Jandal, remind me that I set an alarm for 7",
                "remind me that the alarm is set for 7",
                "remind me that the bins go out tomorrow at 7",
                "remind me that I need milk",
                "can you remind me that I need milk",
            ],
        )
        fun `remind me that falls through ungated and never routes its embedded command`(input: String) {
            assertUngatedFallThrough(input)
        }

        /** Joined (#2634 review round 2): the timer runs, and the remind-that clause goes to the model as a clause, not dropped. */
        @Test
        fun `a remind-that clause in a joined request goes to the model as its own clause and the timer still runs`() {
            val result = router.route("set a timer for 10 minutes and remind me that the oven is on")
            assertTrue(result is RouteResult.Clauses, "joined remind-that must be a Clauses result, got $result")
            val clauses = (result as RouteResult.Clauses).clauses
            assertEquals(2, clauses.size, "two clauses: the timer and the remind-that clause")
            assertTrue(clauses[0].result is RouteResult.RegexMatch && (clauses[0].result as RouteResult.RegexMatch).intent.intentName == "set_timer")
            assertTrue(clauses[1].result is RouteResult.FallThrough && (clauses[1].result as RouteResult.FallThrough).frame == null,
                "the remind-that clause must fall through to the model, got ${clauses[1].result}")
            assertTrue(spy.calls.isEmpty(), "classifier was called: ${spy.calls}")
        }

        @Test
        fun `a remind-that clause after a timer never sets an alarm and the statement reaches the model`() {
            val result = router.route("set a timer for 10 minutes then remind me that I set an alarm for 7")
            assertTrue(result is RouteResult.Clauses, "joined remind-that must be a Clauses result, got $result")
            val clauses = (result as RouteResult.Clauses).clauses
            assertTrue(clauses.none { c -> (c.result as? RouteResult.RegexMatch)?.intent?.intentName == "set_alarm" || c.result is RouteResult.NeedsSlot },
                "no alarm may be set or asked for, got $result")
        }

        @ParameterizedTest(name = "[{index}] {0} never opens a set_alarm slot (#2634 review round 2)")
        @ValueSource(
            strings = [
                "don't forget to remind me that I set an alarm for 7",
                "remember to remind me that I set an alarm for 7",
                "I need you to remind me that I set an alarm for 7",
                "remind me, that I set an alarm for 7",
                "can you remind me, that I set an alarm for 7",
            ],
        )
        fun `remind-that with a lead or a comma never routes its embedded alarm`(input: String) {
            val result = router.route(input)
            assertTrue(result !is RouteResult.NeedsSlot && result !is RouteResult.RegexMatch,
                "'$input' must not route its command, got $result")
            assertTrue(spy.calls.isEmpty(), "classifier was called for '$input': ${spy.calls}")
        }

        @Test
        fun `a remind-that clause inside a larger request never routes its embedded command`() {
            val result = router.route("tell me a joke and then remind me that I set an alarm for 7")
            assertTrue(result !is RouteResult.NeedsSlot && result !is RouteResult.RegexMatch,
                "the embedded alarm must not route, got $result")
            assertTrue(spy.calls.none { it.contains("remind", ignoreCase = true) },
                "the remind-that text must never reach the classifier: ${spy.calls}")
        }

        @Test
        fun `a polite passive request about an alarm is not a framed question`() {
            val result = router.route("could a 6am alarm be set for tomorrow")
            assertTrue(!(result is RouteResult.FallThrough && result.frame == FallThroughFrame.Question),
                "a request must not be framed as a question, got $result")
        }

        @ParameterizedTest(name = "[{index}] {0} keeps its pre-PR route (commands stay commands)")
        @ValueSource(strings = ["could you set an alarm for 7", "I need to set an alarm", "I need to set a timer for 5 minutes", "set a 7am alarm"])
        fun `commands and the D7 clock statements keep their pre-PR routes`(input: String) {
            assertNotFramed(input)
        }
    }
}
