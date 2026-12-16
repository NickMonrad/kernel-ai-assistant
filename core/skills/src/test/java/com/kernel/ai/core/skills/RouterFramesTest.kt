package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.IntentClassifier
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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

    /** The pre-PR router (debug bypass on, D7 switch off): the oracle for what main did. */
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
        fun `I need to set an alarm asks am or pm`() {
            val result = router.route("I need to set an alarm for 7")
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
        fun `I need to tell Sarah to set an alarm is a statement`() {
            assertFrame("I need to tell Sarah to set an alarm for 6", FallThroughFrame.Statement)
        }

        @Test
        fun `I need to find a gas station is a statement, not a search`() {
            assertFrame("I need to find a gas station", FallThroughFrame.Statement)
        }

        @Test
        fun `a timed adjunct before a statement keeps the statement`() {
            assertFrame("tonight I already stopped the timer", FallThroughFrame.Statement)
        }
    }

    @Nested
    @DisplayName("Frame 4: question about acting")
    inner class Question {

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(
            strings = [
                "should I set an alarm",
                "did I set an alarm",
                "can I cancel my timer",
                "what happens if I delete the alarm",
                "how do I stop the timer",
                "tomorrow should I set an alarm for 6",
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
        @ValueSource(strings = ["should I set an alarm", "did I set an alarm"])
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
                "don't call mum. call dad",
                "should I set an alarm? set one for 7",
            ],
        )
        fun `joined to a command falls through unframed`(input: String) {
            assertJoinedFallThrough(input)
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
    @DisplayName("D7 switch (#2671 F1): tests flip the switch as a parameter")
    inner class D7Switch {

        private val switchOn: QuickIntentRouter by lazy { QuickIntentRouter(classifier = spy, needToRunsOther = true) }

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
        fun `with the switch on, cancel phrasings stay a statement`(input: String) {
            val result = switchOn.route(input)
            assertTrue(result is RouteResult.FallThrough && result.frame == FallThroughFrame.Statement, "'$input' got $result")
        }

        @Test
        fun `with the switch on, I need to call mum runs make_call`() {
            val result = switchOn.route("I need to call mum")
            assertEquals("RegexMatch:make_call", describe(result))
        }

        @Test
        fun `with the switch on, a reminder payload is restored as NeedsSlot`() {
            val result = switchOn.route("I need to set a reminder to pay the power bill at 5")
            assertEquals("NeedsSlot:add_reminder", describe(result))
        }

        @Test
        fun `with the switch off, I need to call mum is a statement`() {
            assertFrame("I need to call mum", FallThroughFrame.Statement)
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
        fun `I already stopped the timer, thanks stays a statement`() {
            assertFrame("I already stopped the timer, thanks", FallThroughFrame.Statement)
        }

        @Test
        fun `can't you just set an alarm for 7 sets the alarm`() {
            val result = router.route("can't you just set an alarm for 7")
            assertTrue(result is RouteResult.NeedsSlot, "got $result")
            assertEquals("set_alarm", (result as RouteResult.NeedsSlot).intent.intentName)
        }
    }
}
