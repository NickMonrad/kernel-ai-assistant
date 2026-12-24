package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** #3141: which messages let the model set an alarm, a timer or a reminder, and for which day. */
class ClockRequestTest {

    /** A Thursday. */
    private val clock = Clock.fixed(Instant.parse("2026-12-24T01:00:00Z"), ZoneOffset.UTC)

    private fun runs(text: String?, previousUser: String? = null, previousReply: String? = null) =
        ClockRequest.mayRun(text, previousUser, previousReply)

    private val requests = listOf(
        "wake me at 7", "I need to be up at 6", "don't let me forget the oven in 10 minutes", "give me a nudge at 3",
        "egg timer, 6 minutes", "make sure I leave by 5", "set an alarm for 7", "Set a timer for 10 minutes please",
        "remind me to call Mum at 4", "can you wake me up at half past six?", "could you remind me about the bins tonight",
        "would you set an alarm for 5:30?", "I want to be woken at 8", "I have to be awake by 5 tomorrow", "I've got to get up at 6",
        "alarm 7am", "timer 20 mins", "10 minute timer", "reminder: water the plants at 6", "the usual 6 am alarm",
        "let me know when 15 minutes are up", "tell me when it's 3 o'clock", "tell me in half an hour", "buzz me at 9",
        "ping me in an hour", "give me a shout in 20 minutes", "give us a yell at 5", "I must not miss the 3pm call",
        "I can't be late for work, I start at 8", "I mustn't forget the washing at 2", "don't forget to wake me at 6",
        "I need a reminder to take my pills at 9", "I'd like an alarm for 6:45", "I could use a wake-up call at 7",
        "the cake's in, 25 minutes", "the eggs are on for 6 minutes", "pasta's on, give me 9 minutes",
        "I'm having a nap, wake me in 40 minutes", "I have a flight on Friday, wake me at 4", "I need to leave at 3",
        "I have to take the bread out in 30 minutes", "we need to be out the door by 8:15", "count down 5 minutes",
        "nap for 20 minutes", "help me remember the dentist at 3", "help me get up at 6 tomorrow", "please get me up at 5",
        "are you able to wake me at 6?", "do you mind reminding me at 4? remind me about the bins", "what about an alarm for 6?",
        "how about a timer for 10 minutes?", "time me for 2 minutes", "put a timer on for 8 minutes", "chuck an alarm on for 6",
        "I'm really tired. Set an alarm for 7.", "What's the time? And set a timer for 5 minutes",
        "I have a dentist visit on Tuesday at 3. Remind me the day before.", "don't let me sleep past 7",
        "hey jandal wake me at 7", "yes", "7am", "in 10 minutes", "notify me at noon", "warn me 5 minutes before 3",
        "let me sleep till 9", "make sure we're up by 6", "why don't you wake me at 7", "when the oven's hot remind me to put the roast in",
        "I'd better be up by 5", "can I get an alarm for 7?", "can we do a 5 minute timer?", "same alarm as yesterday",
        "tomorrow 6am alarm", "nudge me about the rent on Friday",
        "I'm knackered, get me up at 7", "I'm baking bread, 35 minutes", "We leave at 6, so wake us at 5", "I don't want to be late for the 9 o'clock",
        "I don't want to sleep past 8, wake me", "Can I have a reminder at 4 to ring Mum?", "Could I get you to wake me at 6?", "I want to get up at 6",
        "I should be up by 7", "I'm meant to be up at 5 tomorrow", "will you wake me at 6?", "do a 3 minute timer", "just wake me at 9",
        "no, make it 7", "Actually 8 is better", "I need to take my pills at 9", "I need to ring the vet at 2", "I've gotta go in 15 minutes",
        "if I'm not up by 8 wake me", "Is it possible to set an alarm for 6?", "I'd love a nudge at 4", "remember to wake me at 7", "7 o'clock alarm tomorrow",
        "The roast goes in at 4, remind me", "Can you make sure I don't miss the 3 o'clock call?", "Please don't let me oversleep", "I forgot my pills yesterday, remind me at 9",
        "let me know at 5", "What's a good time to get up? Set it for that", "half an hour nap, then wake me", "my alarm didn't go off, set a new one for 7",
        "I need waking at 6", "Dentist Tuesday at 3, remind me", "could we have an alarm at 6", "would you mind waking me at 6",
        "I've got a pie in the oven for 25 minutes", "My tea is steeping for 4 minutes", "Is there any chance you could wake me at 6?",
        "It's a 12 minute boil, let me know", "I'm hoping to be up by 6", "I guess set one for 8", "Every weekday at 6:30", "It'd be great if you woke me at 6",
        "I have a pill at 9 and I must take it", "Shall we say 7 for the alarm?",
        "The chicken needs 50 minutes", "OK so I'm up at 5 tomorrow, alarm please", "It is important that I'm up at 5", "Could we try 6:30",
        "Is it ok if you wake me at 6?", "Great, do the same for 7", "no worries, 7 then", "I said 7 not 8, fix it", "You didn't set my alarm for 7",
    )

    private val notRequests = listOf(
        "I have a dentist visit on Tuesday at 3. What should I do so I don't forget?", "I have a dentist visit on Tuesday at 3.",
        "What should I do so I don't forget?", "How do I remember appointments?", "What's a good way to remember birthdays?",
        "how do I wake up earlier?", "Why do I always sleep through my alarm?", "What time should I get up for a 9am flight?",
        "Should I set an alarm for the morning?", "how long should I boil an egg?", "is 7 too early for a meeting?",
        "My flight leaves at 6 on Friday.", "The meeting is at 3.", "We had dinner at 7 last night.", "I woke up at 5 this morning.",
        "The kids wake me at 5 every day.", "My alarm went off at 6.", "I hate my alarm.", "They didn't wake me at 7.",
        "thanks", "thank you, that's great", "no thanks", "good morning", "ok cool", "don't set an alarm", "I don't need a reminder.",
        "no need to wake me", "can you recommend a good alarm clock?", "tell me about sleep cycles", "explain how timers work",
        "what do you think about naps?", "Do people sleep better after a walk?", "The bus comes at 8:15.", "It was raining at 4.",
        "My sister arrives on Saturday.", "I start a late shift on Mondays at the warehouse.", "She has a class at 10.",
        "Which day is best for the dentist?", "How long does it take to walk 5 km?", "Who won the game at 7?",
        "Tuesday is bin day.", "remind me what a mortgage is", "There is a school play on Thursday at 6.", "when is the next full moon?",
        "Is it normal to be tired at 3pm?", "I took my pills at 9.",
        "I'm so tired today.", "The concert starts at 8 on Saturday.", "How can I stop forgetting things?", "What's the best way to wake up at 6?", "Mum's birthday is on Tuesday.",
        "Do I need an alarm for a 10am start?", "Does an alarm wake the baby?", "I have an alarm for 7.", "I set an alarm for 7 yesterday.", "Are timers good for studying?",
        "Would a timer help me focus?", "I like getting up at 6.", "My phone reminds me at 9 every day.", "I'm off to bed, good night.", "I had a nap for 20 minutes.",
        "We drove for 3 hours.", "The movie was 2 hours long.", "How do I set an alarm on my watch?", "I walked for 40 minutes.", "The shop closes at 5 on Friday.",
        "I have an exam tomorrow at 9. Any tips?", "Got any advice for a job interview at 10?", "I usually wake up at 6.", "I've been driving for 3 hours.",
        "I need some advice about my dentist visit on Tuesday at 3.", "Every day I wake up at 6.",
    )

    @Test
    fun `a request or a wish runs`() {
        assertTrue(requests.size >= 60)
        assertEquals(emptyList<String>(), requests.filterNot { runs(it) })
    }

    @Test
    fun `a statement, a question, a thank-you or a no does not run`() {
        assertTrue(notRequests.size >= 40)
        assertEquals(emptyList<String>(), notRequests.filter { runs(it) })
    }

    @Test
    fun `no message, or a blank one, runs`() {
        assertTrue(runs(null))
        assertTrue(runs("  "))
    }

    @Test
    fun `an answer to an offer or a question runs, and a new question or a no does not`() {
        val visit = "I have a dentist visit on Tuesday at 3."
        val offer = "Want me to set a reminder for it?"
        assertTrue(runs("It's on Tuesday.", visit, offer))
        assertTrue(runs("The visit is at 3.", "remind me about the dentist", "What time?"))
        assertFalse(runs("What is a root canal?", visit, offer))
        assertFalse(runs("no thanks", visit, offer))
        assertFalse(runs("It's on Tuesday.", visit, "Dentists are open on weekdays."))
    }

    private fun day(
        text: String,
        args: Map<String, String> = mapOf("time" to "15:00"),
        previousUser: String? = null,
        previousReply: String? = null,
        intent: String = "set_alarm",
    ) = ClockRequest.withNamedDay(intent, args, text, previousUser, previousReply, clock)

    @Test
    fun `the day in the request is added when the call has none`() {
        val expected = mapOf(
            "wake me at 7 on Tuesday" to "2026-12-29",
            "set an alarm for 7 tomorrow" to "2026-12-25",
            "alarm tomorrow at 6" to "2026-12-25",
            "tomorrow wake me at 6" to "2026-12-25",
            "remind me on Monday at 9 to call the bank" to "2026-12-28",
            "I need to be up at 6 on Saturday" to "2026-12-26",
            "remind me about the dentist on 5 January at 3" to "2027-01-05",
            "remind me on January 5 at 3" to "2027-01-05",
            "set an alarm for 8 on Christmas Day" to "2026-12-25",
            "nudge me at 3 the day after tomorrow" to "2026-12-26",
            "wake me at 7 in 3 days" to "2026-12-27",
            "give me a shout on Sunday at 10" to "2026-12-27",
            "don't let me forget the rent on Wednesday at 9" to "2026-12-30",
            "make sure I leave by 5 on Friday" to "2026-12-25",
            "can you wake me on Tuesday at 6?" to "2026-12-29",
            "reminder: bins, Monday 7pm" to "2026-12-28",
            "I was late on Monday, so wake me at 6 tomorrow" to "2026-12-25",
        )
        assertEquals(expected, expected.keys.associateWith { day(it)["day"] })
        assertEquals(emptyList<String>(), expected.keys.filter { DAY_CONFLICT_PARAM in day(it) })
    }

    @Test
    fun `a day that is not clear is asked about`() {
        assertEquals("Should that be for Friday?", day("I have a flight on Friday, wake me at 4")[DAY_CONFLICT_PARAM])
        val asked = listOf(
            "wake me at 7 on Monday or Tuesday", "remind me at 9 next week", "remind me at 5 the day before Friday", "wake me at 8 this weekend",
        )
        assertEquals(asked.associateWith { "Which day should that be for?" }, asked.associateWith { day(it)[DAY_CONFLICT_PARAM] })
        assertEquals(emptyList<String>(), asked.filter { "day" in day(it) })
    }

    @Test
    fun `a message without another day changes nothing`() {
        val args = mapOf("time" to "15:00")
        listOf(
            "wake me at 7", "remind me at 5 today", "wake me in 20 minutes, I fly on Friday", "set an alarm tonight at 9", "I may be late, remind me at 3",
            "I worked on Monday, wake me at 7", "The bins go out every Tuesday. Set an alarm for 6.",
        ).forEach { assertEquals(args, day(it, args), it) }
        assertEquals(args, day("timer for 10 minutes on Tuesday", args, intent = "set_timer"))
    }

    @Test
    fun `the day in the call stays, unless it is today and the user named another`() {
        assertEquals("friday", day("wake me at 7 on Tuesday", mapOf("time" to "07:00", "day" to "friday"))["day"])
        assertEquals("tuesday", day("wake me at 7 on Tuesday", mapOf("time" to "07:00", "date" to "tuesday"))["day"])
        assertEquals("2026-12-29", day("wake me at 7 on Tuesday", mapOf("time" to "07:00", "day" to "today"))["day"])
    }

    @Test
    fun `a yes takes the day from the offer or from the message before it`() {
        val visit = "I have a dentist visit on Tuesday at 3. What should I do so I don't forget?"
        assertEquals("2026-12-29", day("yes", previousUser = visit, previousReply = ClockRequest.FALLBACK_REPLY)["day"])
        assertEquals("2026-12-28", day("yes please", previousUser = visit, previousReply = "Want me to set a reminder for Monday?")["day"])
        assertEquals(null, day("wake me at 7", previousUser = visit, previousReply = ClockRequest.FALLBACK_REPLY)["day"])
    }

    @Test
    fun `a claim is told from advice and from an offer`() {
        listOf(
            "I have set a reminder for 15:00, but please check the day.", "Your alarm is set for 3.", "Done. I'll remind you at 3.",
            "I've added a reminder.", "Alarm set for Thu at 15:00.",
            "No worries, I've set an alarm.", "I can see it's on Tuesday, so I've set a reminder.", "I've set a reminder, let me know if you need more.",
        ).forEach { assertTrue(ClockRequest.claimsSet(it), it) }
        listOf(
            "You could set a reminder for Monday.", "Do you want me to set an alarm?", "I haven't set an alarm.", ClockRequest.FALLBACK_REPLY,
            "I can set a reminder for you.", "Put it on the fridge.", "If you like, I'll remind you.",
            "You should check that your alarm is set.", "No alarm is set.", "Once your alarm is set, relax.", "I have not set an alarm.",
        ).forEach { assertFalse(ClockRequest.claimsSet(it), it) }
    }
}
