package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.util.stream.Stream

/**
 * #2566 — a negated command at the head of the input ("can't set a timer", "didn't set my alarm", "it isn't playing
 * music") is a complaint or a statement. The whole input falls through to the model; no payload is rebuilt from a
 * remainder. A negation after a content verb or connector, a question, a softener or a song title does not veto.
 *
 * Expected results for the non-vetoed inputs are the results on the base branch before #2566 (probe2568 base run).
 * The regex-layer tests use a null classifier; the veto tests use a classifier stub answering set_timer at high
 * confidence, which must never reach a vetoed input.
 */
class QuickIntentRouterNegatedActionTest {

    private val regexRouter = QuickIntentRouter()

    private fun classifierReturning(intentName: String) = object : QuickIntentRouter.IntentClassifier {
        override fun classify(input: String) =
            QuickIntentRouter.IntentClassifier.Classification(intentName, 0.95f)
    }

    private fun routedIntent(router: QuickIntentRouter, input: String): String? =
        when (val result = router.route(input).let { r ->
            // A one-clause joined request with a dropped negated part routes as its clause.
            (r as? QuickIntentRouter.RouteResult.Clauses)?.takeIf { it.clauses.size == 1 }?.clauses?.single()?.result ?: r
        }) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.ClassifierMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }

    @ParameterizedTest(name = "[{index}] \"{0}\" falls through")
    @MethodSource("negatedCommands")
    fun `negated command at the head falls through to the model`(input: String) {
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, regexRouter.route(input), "\"$input\"")
    }

    // Unchanged from base: a bare "no," before a positive command falls through (no veto, no route).
    @ParameterizedTest(name = "[{index}] \"{0}\" falls through on base")
    @ValueSource(strings = ["no, set it for 7am"])
    fun `bare no before a command is unchanged`(input: String) {
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, regexRouter.route(input), "\"$input\"")
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" falls through even with a classifier set_timer answer")
    @ValueSource(
        strings = [
            "can't set a timer for 5 minutes",
            "Jandal won't set a timer for 5 minutes",
            "Jandal didn't set my alarm for 7am",
            "it isn't playing music",
            "you never reminded me to call mum",
            "it's not cancelling my alarm",
        ],
    )
    fun `classifier answer is discarded for a vetoed input`(input: String) {
        val router = QuickIntentRouter(classifier = classifierReturning("set_timer"))
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, router.route(input), "\"$input\"")
    }

    // F1 — a negation after a content verb or connector: the payload is the base payload, never a fragment.
    @ParameterizedTest(name = "[{index}] \"{0}\" routes as base ({1})")
    @MethodSource("payloadInputs")
    fun `negation inside a payload keeps the base payload`(input: String, intent: String, paramKey: String?, paramValue: String?) {
        val result = regexRouter.route(input)
        assertEquals(intent, routedIntent(regexRouter, input), "intent for \"$input\"")
        if (paramKey != null) {
            val params = when (result) {
                is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.params
                is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.params
                else -> emptyMap()
            }
            assertEquals(paramValue, params[paramKey], "$paramKey for \"$input\"")
        }
    }

    // F2 — polite commands, song titles, softeners and "to not" / "to never" reminders route as base.
    @ParameterizedTest(name = "[{index}] \"{0}\" routes as base ({1})")
    @MethodSource("baseRoutes")
    fun `non-vetoed inputs route as base`(input: String, intent: String, paramKey: String?, paramValue: String?) {
        assertEquals(intent, routedIntent(regexRouter, input), "intent for \"$input\"")
        if (paramKey != null) {
            val params = when (val result = regexRouter.route(input).let { r ->
                // A one-clause joined request with a dropped negated part routes as its clause.
                (r as? QuickIntentRouter.RouteResult.Clauses)?.takeIf { it.clauses.size == 1 }?.clauses?.single()?.result ?: r
            }) {
                is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.params
                is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.params
                else -> emptyMap()
            }
            assertEquals(paramValue, params[paramKey], "$paramKey for \"$input\"")
        }
    }

    // F3 — a negated command followed by a second command falls through as a whole.
    @ParameterizedTest(name = "[{index}] \"{0}\" falls through")
    @ValueSource(
        strings = [
            "don't call mum, text her saying I'm late",
            "don't text dad, call mum",
        ],
    )
    fun `negated first clause followed by a second command falls through`(input: String) {
        val router = QuickIntentRouter(classifier = classifierReturning("set_timer"))
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, regexRouter.route(input), "\"$input\"")
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, router.route(input), "\"$input\"")
    }

    // The guard does not fire on these: a classifier answer (not FallThrough) proves it.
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
            Arguments.of("I don't want you to set a timer"),
            Arguments.of("I don't need you to set an alarm for 7am"),
            Arguments.of("it isn't playing music"),
            Arguments.of("you never reminded me to call mum"),
            Arguments.of("it's not cancelling my alarm"),
            Arguments.of("you didn't remind me"),
            Arguments.of("can't set a timer, set an alarm for 7am"),
            Arguments.of("don't stop the music, set a timer for 5 minutes"),
            Arguments.of("don't turn on the torch"),
            // M1 — discourse leads, why/how-come forms, still/just, I'm/I've/you've not
            Arguments.of("why didn't you set my alarm for 7am"),
            Arguments.of("how come you didn't set my alarm for 7am"),
            Arguments.of("so you didn't set my alarm for 7am"),
            Arguments.of("but you didn't set my alarm for 7am"),
            Arguments.of("oh you didn't set my alarm for 7am"),
            Arguments.of("um you didn't set my alarm for 7am"),
            Arguments.of("you still haven't set my alarm for 7am"),
            Arguments.of("you've not set my alarm for 7am"),
            Arguments.of("I'm not setting a timer"),
            Arguments.of("why won't you play music"),
            Arguments.of("why can't you set a timer for 5 minutes"),
            Arguments.of("hey, don't set a timer"),
            Arguments.of("nah, don't set the alarm"),
            // F3
            Arguments.of("don't call mum, text her saying I'm late"),
            Arguments.of("don't text dad, call mum"),
        )

        /** F1: (input, intent, param key, expected value) on the base branch. A null intent means base falls through. */
        @JvmStatic
        fun payloadInputs(): Stream<Arguments> = Stream.of(
            // The contact is the name only; the body is the message (ADR 0023 frame 9, #2637).
            Arguments.of("text mum I can't come tonight", "send_sms", "contact", "mum"),
            Arguments.of("text dad I won't be home for dinner", "send_sms", "contact", "dad"),
            Arguments.of("message Sam that we don't need milk", "send_sms", "message", "we don't need milk"),
            Arguments.of("remind me at 5pm to tell mum I can't come", "add_reminder", "item", "tell mum I can't come"),
            Arguments.of("remember that Sarah can't play on Saturdays", "save_memory", "content", "Sarah can't play on Saturdays"),
            Arguments.of("play I can't make you love me", "play_media", "query", "I can't make you love me"),
            Arguments.of("call mum, don't text her", "make_call", "contact", "mum, don't text her"),
            Arguments.of("set a timer for 5 minutes, don't stop it", "set_timer", "duration_seconds", "300"),
            Arguments.of("send a text to Sam that I didn't set the alarm", "send_sms", "message", "I didn't set the alarm"),
            Arguments.of("note that the car isn't starting", "save_memory", "content", "the car isn't starting"),
        )

        /** F2 and the original positive cases: (input, intent, param key, expected value) on the base branch. */
        @JvmStatic
        fun baseRoutes(): Stream<Arguments> = Stream.of(
            // Song and media titles: the negation follows the verb, so no veto.
            Arguments.of("play Don't Stop Me Now", "play_media", "query", "Don't Stop Me Now"),
            Arguments.of("play don't stop believing", "play_media", "query", "don't stop believing"),
            Arguments.of("play Can't Stop by Red Hot Chili Peppers", "play_media", "query", "Can't Stop"),
            Arguments.of("play Don't Start Now by Dua Lipa", "play_media", "query", "Don't Start Now"),
            Arguments.of("play songs that never stop", "play_media", "query", "songs that never stop"),
            // "to not" / "to never" inside a reminder is content, not a negated command.
            Arguments.of("remind me to not call dad", "add_reminder", "item", "not call dad"),
            Arguments.of("remind me to never text my ex at 9pm", "add_reminder", "item", "never text my ex"),
            // Polite and softened forms: exempt by the head rule.
            Arguments.of("can you set a timer", "set_timer", null, null),
            Arguments.of("why don't you set a timer for 5 minutes", "set_timer", "duration_seconds", "300"),
            Arguments.of("can't you set a timer for 5 minutes", "set_timer", "duration_seconds", "300"),
            Arguments.of("could you not set an alarm for 7am", "set_alarm", "hours", "7"),
            Arguments.of("why not set a timer for 10 minutes", "set_timer", "duration_seconds", "600"),
            Arguments.of("never mind, set a timer for 3 minutes", "set_timer", "duration_seconds", "180"),
            Arguments.of("not now, set a timer for 2 minutes", "set_timer", "duration_seconds", "120"),
            Arguments.of("I don't know, set a timer for 5 minutes", "set_timer", "duration_seconds", "300"),
            Arguments.of("can't sleep. play some rain sounds", "play_media", "query", "some rain sounds"),
            Arguments.of("set an alarm for 6am, I can't be late", "set_alarm", "hours", "6"),
            Arguments.of("set a timer for 5 minutes, not 10", "set_timer", "duration_seconds", "300"),
            Arguments.of("set a timer for 5 minutes, and don't cancel it", "set_timer", "duration_seconds", "300"),
            Arguments.of("remind me to call mum, not dad", "add_reminder", "item", "call mum, not dad"),
            Arguments.of("turn off the torch, it's not needed", "toggle_flashlight_off", null, null),
            Arguments.of("what time is it, my alarm didn't set", "get_time", null, null),
            Arguments.of("remember my son can't eat nuts", "save_memory", "content", "my son can't eat nuts"),
        )
    }
}
