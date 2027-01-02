package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime

/** #3298: a statement beside an alarm, a timer or a reminder does not stop it, and the day it names is not lost. Thursday 7 January 2027. */
class StatementBesideClockRouterTest {

    private val morning = LocalDateTime.of(2027, 1, 7, 9, 0)
    private val early = LocalDateTime.of(2027, 1, 7, 4, 7)
    private val late = LocalDateTime.of(2027, 1, 7, 23, 59)
    private val clocks = listOf(morning, early, late)

    private fun route(phrase: String, now: LocalDateTime) = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { now }).route(phrase)

    private fun show(result: RouteResult): String = when (result) {
        is RouteResult.RegexMatch -> (listOf(result.intent.intentName) + SHOWN.mapNotNull { result.intent.params[it] }).joinToString(" ")
        is RouteResult.NeedsSlot -> (listOf("ask ${result.missingSlot.name} ${result.intent.intentName}") + SHOWN.mapNotNull { result.intent.params[it] }).joinToString(" ")
        is RouteResult.Clauses -> (result.clauses.map { show(it.result) } + result.skipped.map { "[$it]" }).joinToString(" + ")
        is RouteResult.FallThrough -> result.frame?.let { "refused" } ?: "model"
        else -> "$result"
    }

    private fun check(phrase: String, expected: String, now: LocalDateTime) = assertEquals(expected, show(route(phrase, now)), "$phrase at $now")

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "We're having pasta. Set a timer for 10 minutes.|set_timer 600",
            "Set a timer for 10 minutes. We're having pasta.|set_timer 600",
            "The baby is asleep. Set a timer for 20 minutes.|set_timer 1200",
            "The roast needs an hour. Set a timer for 1 hour.|set_timer 3600",
            "We have a flight tomorrow. Set a timer for 10 minutes.|set_timer 600",
            "I need to be up early. Set an alarm for 6am.|set_alarm 6:00",
            "Set an alarm for 6am. We have to leave early.|set_alarm 6:00",
            "I love rugby. Set an alarm for 7am.|set_alarm 7:00",
            "Set an alarm for 6am. Thanks heaps.|set_alarm 6:00",
            "I finish work at 5. Remind me to call Mum at 6pm.|add_reminder 18:00 call Mum",
            "The cat is sick. Remind me to ring the vet at 9am.|add_reminder 9:00 ring the vet",
            "We're having rice. Set a 20 minute timer and call it rice.|set_timer 1200 rice",
            "We have visitors tomorrow. Remind me to vacuum at 6pm tonight.|add_reminder today 18:00 vacuum",
            "We're having pasta. Set an alarm for 6am and a timer for 10 minutes.|set_alarm 6:00 + set_timer 600",
        ],
    )
    fun `the request runs at any time of day`(phrase: String, expected: String) = clocks.forEach { check(phrase, expected, it) }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            // The phrase, at 9:00, at 4:07, at 23:59. Without a day the next such time is meant, and that is tomorrow.
            "We're moving house tomorrow. Can you set me an alarm for 10am?|set_alarm tomorrow 10:00|set_alarm tomorrow 10:00|set_alarm 10:00",
            "I have work tomorrow. Set an alarm for 6am.|set_alarm 6:00|set_alarm tomorrow 6:00|set_alarm 6:00",
            "Big day tomorrow. Set an alarm for 6am.|set_alarm 6:00|set_alarm tomorrow 6:00|set_alarm 6:00",
            "I've got a flight tomorrow. Set an alarm for 5am.|set_alarm 5:00|set_alarm tomorrow 5:00|set_alarm 5:00",
            "Set an alarm for 5am. We have a flight tomorrow.|set_alarm 5:00|set_alarm tomorrow 5:00|set_alarm 5:00",
            "i've got a flight tomorrow so set an alarm for 5am|set_alarm 5:00|set_alarm tomorrow 5:00|set_alarm 5:00",
            "I have work tomorrow, could you set an alarm for 6am|set_alarm 6:00|set_alarm tomorrow 6:00|set_alarm 6:00",
            "We're going to Taupō tomorrow. I'm so tired. Set an alarm for 6am.|set_alarm 6:00|set_alarm tomorrow 6:00|set_alarm 6:00",
            "Can you set an alarm for 6am? I have work tomorrow.|set_alarm 6:00|set_alarm tomorrow 6:00|set_alarm 6:00",
            "Can you set me an alarm for 10am? We're moving house tomorrow.|set_alarm tomorrow 10:00|set_alarm tomorrow 10:00|set_alarm 10:00",
            "Could you wake me at 6? Big day tomorrow.|set_alarm 6:00|set_alarm tomorrow 6:00|set_alarm 6:00",
            "My flight was moved to Sunday. Set an alarm for 4am.|model|model|model",
            "My shift was changed to Saturday. Wake me at 5am.|model|model|model",
            "We had to move the game to Saturday. Set an alarm for 6am.|model|model|model",
            "I've been rostered on for Saturday. Set an alarm for 6am.|model|model|model",
            "We were invited to lunch on Sunday. Set an alarm for 6am.|model|model|model",
            "I have work tomorrow. Set an alarm for 6am and 7am.|set_alarm 6:00 + set_alarm 7:00|set_alarm tomorrow 6:00 + set_alarm tomorrow 7:00|set_alarm 6:00 + set_alarm 7:00",
            "I have work tomorrow. Set an alarm for 6.|ask time_of_day set_alarm tomorrow|ask time_of_day set_alarm tomorrow|ask time_of_day set_alarm tomorrow",
            // The evening before or that evening: the model asks or names the day.
            "We have a flight tomorrow. Remind me to pack at 6pm.|model|model|add_reminder 18:00 pack",
            "We're going out tomorrow. Set an alarm for 9pm.|model|model|set_alarm 21:00",
            "We leave on Saturday. Set an alarm for 6am.|model|model|model",
            "We leave on Saturday, set an alarm for 6am|model|model|model",
            "We're going away next week. Set an alarm for 6am.|model|model|model",
        ],
    )
    fun `the day of the statement is the day of the request`(phrase: String, atNine: String, atFour: String, atMidnight: String) {
        check(phrase, atNine, morning)
        check(phrase, atFour, early)
        check(phrase, atMidnight, late)
    }

    @ParameterizedTest
    @ValueSource(strings = ["Set an alarm. I need to be up at 6.", "The cake needs 40 minutes. Set a timer.", "I have a flight tomorrow. Remind me to check in."])
    fun `a time in the statement goes to the model with the request`(phrase: String) = clocks.forEach { check(phrase, "model", it) }

    @ParameterizedTest
    @ValueSource(
        strings = [
            // Somebody is hurt or in danger.
            "Dad fell over. Set an alarm for 6am.", "He had a seizure. Set a timer for 5 minutes.", "My chest hurts. Set an alarm for 6am.",
            "I took too many pills. Set an alarm for 6am.", "There is a fire in the kitchen. Set an alarm for 6am.", "He hit me. Set an alarm for 6am.",
            "Someone is in my house. Set an alarm for 6am.", "My head hurts. Set a timer for 10 minutes.",
            // A question or a condition.
            "We're moving house tomorrow? Set an alarm for 6am.", "Set an alarm for 6am. Unless I have tomorrow off.", "We could go fishing tomorrow. Set an alarm for 5am.",
            "Maybe I have work tomorrow. Set an alarm for 6am.", "In case I sleep in. Set an alarm for 6am.",
            // A take-back, or words about the alarm.
            "Set an alarm for 6am. I changed my mind.", "Set an alarm for 6am. That's too early.", "Set an alarm for 6am. I have one already.",
            "Set an alarm for 6am. My shift has moved.", "Set an alarm for 6am. Not tomorrow.", "My alarm is set for 6am. Set an alarm for 7am.",
            // Quoted, and what somebody said.
            "\"We're moving tomorrow. Set an alarm for 6am.\"", "He said \"We're moving tomorrow. Set an alarm for 6am.\"", "Mum said we're moving tomorrow. Set an alarm for 6am.",
            "The email says we have work tomorrow. Set an alarm for 6am.", "Translate this. I have work tomorrow. Set an alarm for 6am.",
            // Another kind of request.
            "The baby is asleep. Set do not disturb on", "The baby is asleep. Set the volume to 3.", "We're having pasta. Text Mum I'm home.", "We're having pasta. Call Mum.",
            "We're having pasta. Cancel my alarm.", "We have a flight tomorrow. Set an alarm for 5am. Text Mum.",
        ],
    )
    fun `what is no plain statement stays as it was`(phrase: String) = clocks.forEach { check(phrase, "refused", it) }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "No school tomorrow. I don't need an alarm for 7am.",
            "The pasta is done. I don't need a 10 minute timer.",
            "I have work tomorrow. Do I have an alarm for 6am?",
            "I have work tomorrow. Is there an alarm for 6am?",
            "I have work tomorrow. Did you set an alarm for 6am?",
            "I have work tomorrow. An alarm for 6am?",
            "I was late yesterday. My alarm for 6am didn't go off.",
            "I was late yesterday. An alarm for 6am went off.",
            "I have work tomorrow. Mum will wake me up at 6am.",
            "I have work tomorrow. Mum said to set an alarm for 6am.",
            "I have work tomorrow. There's an alarm for 6am.",
            "I have work tomorrow. I already have an alarm for 6am.",
            "I have work tomorrow. Aroha needs an alarm for 6am.",
            "I have work tomorrow. Nobody set an alarm for 6am.",
            "I have work tomorrow. Hemi turned off the alarm for 6am.",
            "I have work tomorrow. I want Mum to wake me up at 6am.",
            "The pasta is done. A 10 minute timer is running.",
            "My alarm for 6am didn't go off. We were late.",
            "The house smells of gas. Set a timer for 10 minutes.",
            "There's someone in the house. Set an alarm for 6am.",
            "We had an accident. Set an alarm for 6am.",
            "The water is rising. Set an alarm for 6am.",
        ],
    )
    fun `words about an alarm or a timer set nothing`(phrase: String) = clocks.forEach { check(phrase, "refused", it) }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "We're having pasta. Timer for 10 minutes.|set_timer 600",
            "Can you set an alarm for 6am? We have to leave early.|set_alarm 6:00",
            "Could you set a timer for 10 minutes? We're having pasta.|set_timer 600",
            "Hey Jandal, can you set a timer for 10 minutes? We're having pasta.|set_timer 600",
            "I need to be up early. I'll need an alarm for 5am.|set_alarm 5:00",
            "I need to be up early. I'm going to need an alarm for 5am.|set_alarm 5:00",
            "We're having pasta. Could you possibly set a timer for 10 minutes?|set_timer 600",
            "We're having pasta. Do you mind setting a timer for 10 minutes?|set_timer 600",
            "We're having pasta. I'd better set a timer for 10 minutes.|set_timer 600",
            "I need to be up early. My alarm for 6am please.|set_alarm 6:00",
            "We're having pasta. 10 minute timer please.|set_timer 600",
            "We're having pasta. Can I get a timer for 10 minutes?|set_timer 600",
            "We're having pasta. Would you mind setting a timer for 10 minutes?|set_timer 600",
            "We're having pasta. Time me for 10 minutes.|set_timer 600",
            "We're having pasta. Give me a 10 minute timer.|set_timer 600",
            "I need to be up early. Get me up at 6am.|set_alarm 6:00",
            "I need to be up early. 6am alarm please.|set_alarm 6:00",
            "I need to be up early. I just need an alarm for 6am.|set_alarm 6:00",
            "I need to be up early. I'd like an alarm for 6am.|set_alarm 6:00",
            "i need to be up early. can you set an alarm for 6 a.m.?|set_alarm 6:00",
        ],
    )
    fun `every way to ask works beside a statement`(phrase: String, expected: String) = clocks.forEach { check(phrase, expected, it) }

    /** The evening before, and a day that is over. */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "It's bin day tomorrow. Remind me at 8pm to put the bins out.|add_reminder 20:00 put the bins out",
            "I've got a big day tomorrow. Set an alarm for 10pm to go to bed.|set_alarm 22:00",
            "I've got a big day tomorrow so set an alarm for 10pm|set_alarm 22:00",
            "I've got a date tomorrow night. Set an alarm for 6pm.|set_alarm 18:00",
            "I was late on Monday so set an alarm for 6am|set_alarm 6:00",
            "I was late on Monday. Set an alarm for 6am.|set_alarm 6:00",
            "I've been up since Tuesday. Set an alarm for 6am.|set_alarm 6:00",
        ],
    )
    fun `the next such time stays`(phrase: String, expected: String) = clocks.forEach { check(phrase, expected, it) }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "I have work tomorrow. Don't set an alarm for 6am.",
            "I have work tomorrow. Please don't set an alarm for 6am.",
            "I have work tomorrow. Do not set an alarm for 6am.",
            "I have work tomorrow. Never set an alarm for 6am.",
            "I have work tomorrow. Don't wake me at 6.",
            "I have work tomorrow. Don't set a timer for 10 minutes.",
            "The baby is asleep. Don't turn on the lights.",
            "The baby is asleep. Don't play music.",
            "I have work tomorrow don't set an alarm for 6am",
            "I have work tomorrow, don't set an alarm for 6am",
            "i'm off tomorrow so please don't set an alarm for 6am",
            "the baby is asleep don't turn on the lights",
        ],
    )
    fun `a command that is refused beside a statement does not run`(phrase: String) = clocks.forEach {
        assertEquals(QuickIntentRouter.FallThroughFrame.Negation, (route(phrase, it) as? RouteResult.FallThrough)?.frame, "$phrase at $it")
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "I'm off tomorrow. Don't wake me until 9am.|model",
            "I'm off tomorrow, don't wake me until 9am|model",
            "I'm off tomorrow. Don't set an alarm for 6am, set one for 9am instead.|model",
            "the baby is asleep don't play music set a timer for 10 minutes|set_timer 600",
            "I'm in a meeting so don't ring, turn on do not disturb|toggle_dnd_on",
        ],
    )
    fun `what is asked for instead still runs`(phrase: String, expected: String) = clocks.forEach { check(phrase, expected, it) }

    @Test
    fun `words of harm and ordinary words`() {
        for (text in listOf("My chest hurts", "he hit me", "Grandad collapsed", "I feel dizzy", "someone's in my house", "the police are here")) assertEquals(true, EmergencyCall.tellsOfHarm(text), text)
        for (text in listOf("Mum is coming on Friday", "I have work tomorrow. Set an alarm for half six", "we have netball practice", "the baby is asleep")) assertEquals(false, EmergencyCall.tellsOfHarm(text), text)
        for (text in listOf("I changed my mind", "that's too early", "we've moved it", "I have one already")) assertEquals(true, OverheardSpeech.refersBack(text), text)
        for (text in listOf("we leave tomorrow", "we have a little time", "we're having pasta")) assertEquals(false, OverheardSpeech.refersBack(text), text)
    }

    private companion object {
        val SHOWN = listOf("day", "time", "duration_seconds", "item", "label")
    }
}
