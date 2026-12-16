package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.IntentClassifier
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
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
        assertTrue(spy.calls.none { it.equals(input, ignoreCase = true) }, "classifier saw framed clause '$input'")
    }

    private fun assertNoCommand(input: String) {
        val result = router.route(input)
        val ran = result is RouteResult.RegexMatch || result is RouteResult.ClassifierMatch
        assertTrue(!ran, "'$input' must not run a command, got $result")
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
    @DisplayName("Polite requests stay requests")
    inner class Polite {

        @Test
        fun `can't you just set an alarm for 7 sets the alarm`() {
            val result = router.route("can't you just set an alarm for 7")
            assertTrue(result is RouteResult.NeedsSlot, "got $result")
            assertEquals("set_alarm", (result as RouteResult.NeedsSlot).intent.intentName)
        }
    }
}
