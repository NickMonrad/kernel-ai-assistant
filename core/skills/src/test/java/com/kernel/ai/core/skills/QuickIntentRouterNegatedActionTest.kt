package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.util.stream.Stream

/**
 * #2566 — a negated action verb ("can't set a timer", "didn't set my alarm") is a complaint or a statement. It falls
 * through to the model and never runs the action. The positive forms, and the negations that are not a command
 * ("don't forget to remind me", "remind me not to eat late"), still route.
 *
 * The regex-layer tests use a null classifier, so a RegexMatch or NeedsSlot proves the pattern decided the route.
 * The classifier stub answers set_timer at high confidence to prove a negated command never reaches the classifier.
 */
class QuickIntentRouterNegatedActionTest {

    private val regexRouter = QuickIntentRouter()

    private fun classifierReturning(intentName: String) = object : QuickIntentRouter.IntentClassifier {
        override fun classify(input: String) =
            QuickIntentRouter.IntentClassifier.Classification(intentName, 0.95f)
    }

    private fun routedIntent(router: QuickIntentRouter, input: String): String? =
        when (val result = router.route(input)) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.ClassifierMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }

    @ParameterizedTest(name = "[{index}] \"{0}\" falls through")
    @MethodSource("negatedCommands")
    fun `negated action verb falls through to the model`(input: String) {
        val result = regexRouter.route(input)
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, result, "\"$input\"")
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" falls through even with a classifier set_timer answer")
    @ValueSource(
        strings = [
            "can't set a timer for 5 minutes",
            "Jandal won't set a timer for 5 minutes",
            "Jandal didn't set my alarm for 7am",
        ],
    )
    fun `classifier answer is discarded for a negated command`(input: String) {
        val router = QuickIntentRouter(classifier = classifierReturning("set_timer"))
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, router.route(input), "\"$input\"")
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" -> {1}")
    @MethodSource("positiveRoutes")
    fun `positive forms still route`(input: String, intent: String) {
        assertEquals(intent, routedIntent(regexRouter, input), "intent for \"$input\"")
    }

    // The negation guard must not fire on these. A classifier answer is used only when nothing else routes, so a
    // ClassifierMatch (not FallThrough) proves the guard let the input through.
    @ParameterizedTest(name = "[{index}] \"{0}\" is not blocked by the negation guard")
    @ValueSource(
        strings = [
            "remind me not to eat late",
            "don't forget to remind me to call mum at 5",
            "set an alarm, don't be late",
        ],
    )
    fun `non-command negations are not blocked by the negation guard`(input: String) {
        val router = QuickIntentRouter(classifier = classifierReturning("add_reminder"))
        val result = router.route(input)
        assertEquals(false, result is QuickIntentRouter.RouteResult.FallThrough, "guard fired for \"$input\"")
    }

    companion object {
        @JvmStatic
        fun negatedCommands(): Stream<Arguments> = Stream.of(
            Arguments.of("can't set a timer for 5 minutes"),
            Arguments.of("cannot set a timer for 5 minutes"),
            Arguments.of("I don't want you to set a timer"),
            Arguments.of("I don't need you to set an alarm for 7am"),
            Arguments.of("Jandal won't set a timer for 5 minutes"),
            Arguments.of("wont set a timer for 5 minutes"),
            Arguments.of("Jandal didn't set my alarm for 7am"),
            Arguments.of("didnt set my alarm for 7am"),
            Arguments.of("did not set my alarm for 7am"),
            Arguments.of("Jandal doesn't set alarms for me"),
            Arguments.of("Jandal does not set a timer"),
            Arguments.of("don't set a timer for 5 minutes"),
            Arguments.of("do not set an alarm for 7am"),
            Arguments.of("isn't setting my alarm right"),
            Arguments.of("never set an alarm for 7am"),
            Arguments.of("not set an alarm for 7am"),
            Arguments.of("can’t set a timer for 5 minutes"),
            Arguments.of("Jandal didn’t turn on the torch"),
            Arguments.of("can't remind me to call mum at 5"),
            Arguments.of("didn't add the milk reminder"),
            Arguments.of("can't create a calendar event for tomorrow"),
            Arguments.of("Jandal won't text mum saying hi"),
            Arguments.of("can't cancel my timer"),
        )

        @JvmStatic
        fun positiveRoutes(): Stream<Arguments> = Stream.of(
            // Positive forms keep routing.
            Arguments.of("set a timer for 5 minutes", "set_timer"),
            Arguments.of("set an alarm for 7am", "set_alarm"),
            Arguments.of("can you set a timer", "set_timer"),
            Arguments.of("Jandal, set a timer for 5 minutes", "set_timer"),
            // A negated clause is dropped; the positive command after it still routes.
            Arguments.of("can't set a timer, set an alarm for 7am", "set_alarm"),
            Arguments.of("don't stop the music, set a timer for 5 minutes", "set_timer"),
        )
    }
}
