package com.kernel.ai.core.skills

import com.kernel.ai.core.datetime.DatePatternLookup
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import com.kernel.ai.core.skills.ClockRequest.Decision
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/** #3141: which model calls for an alarm, a timer or a reminder run, which are asked about, and for which day. */
class ClockRequestTest {

    @BeforeEach
    fun usePlainDates() {
        patternsBefore = JandalDateTimeFormat.datePatterns
        JandalDateTimeFormat.datePatterns = DatePatternLookup { _, skeleton -> if ("y" in skeleton) "EEE d MMM y" else "EEE d MMM" }
    }

    @AfterEach
    fun restoreDates() {
        JandalDateTimeFormat.datePatterns = patternsBefore
    }

    private lateinit var patternsBefore: DatePatternLookup

    /** Thursday 24 December 2026, 1 pm. */
    private val clock = Clock.fixed(Instant.parse("2026-12-24T13:00:00Z"), ZoneOffset.UTC)

    private fun decide(
        text: String?,
        day: String? = null,
        time: String = "15:00",
        previousUser: String? = null,
        previousReply: String? = null,
        intent: String = "set_alarm",
    ): Decision = ClockRequest.decide(
        intent,
        buildMap { put("time", time); day?.let { put("day", it) }; put("duration_seconds", "600") },
        text, previousUser, previousReply, clock,
    )

    /** A timer has no day, so its decision shows only how the message is read. */
    private fun kind(text: String?, previousUser: String? = null, previousReply: String? = null): String =
        when (val decision = decide(text, previousUser = previousUser, previousReply = previousReply, intent = "set_timer")) {
            is Decision.Run -> "run"
            is Decision.Stop -> if (decision.held != null) "ask" else "no"
        }

    private fun outcome(decision: Decision): String? = when (decision) {
        is Decision.Run -> decision.args["day"] ?: "none"
        is Decision.Stop -> decision.held?.let { "ask ${it["day"]}" } ?: decision.reply
    }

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

    /** Patterns from the first review: hints, wishes in passing, and other ways to ask. None may end without a run or a question. */
    private val hints = listOf(
        "I'm off to bed, 6:30 start", "chicken goes in now, 50 minutes", "parked until half three", "big day tomorrow, 5am", "bread's proving for an hour",
        "gotta grab the kids at quarter to three", "it'd be good to be reminded about the bins", "my pills are due at 8 and I always forget",
        "keep me from missing the bus at 8:15", "can't afford to sleep in tomorrow", "someone has to get me out of bed at 6", "7 sharp please",
        "nap time, 20 mins", "I'd hate to miss the 3 o'clock call", "same as yesterday but at 8", "tea's brewing, 4 minutes", "bins go out tonight, don't want to forget",
        "do us a favour and yell at me at 5", "how about you wake me at 7", "wouldn't mind a reminder at 4", "I love my alarm at 6", "poke me when it's 3",
        "don't wake me until 9", "don't set it for 7 but for 8", "thanks for that set another one at 8",
    )

    private val declines = listOf(
        "thanks", "thank you", "no thanks", "nah", "no", "maybe later", "not now", "ok thanks", "don't set an alarm", "I don't need a reminder.",
        "no need to wake me", "never mind", "no, leave it", "nah all good", "cheers mate", "please don't remind me",
    )

    @Test
    fun `no request ends without running or a question`() {
        assertEquals(emptyList<String>(), (requests + hints + notRequests).filter { kind(it) == "no" && it !in declines })
        // Most run at once. The rest cost one yes.
        val asked = requests.filter { kind(it) == "ask" }
        assertTrue(asked.size <= requests.size / 3, "asked: $asked")
    }

    @Test
    fun `the plain requests of the issue run at once`() {
        val plain = listOf(
            "wake me at 7", "I need to be up at 6", "don't let me forget the oven in 10 minutes", "give me a nudge at 3", "egg timer, 6 minutes",
            "make sure I leave by 5", "set an alarm for 7", "Set a timer for 10 minutes please", "remind me to call Mum at 4", "can you wake me up at half past six?",
            "are you able to wake me at 6?", "I want you to wake me at 6", "timer 20 mins", "Can I get an alarm for 7?",
        )
        assertEquals(emptyList<String>(), plain.filterNot { kind(it) == "run" })
    }

    @Test
    fun `nothing runs unasked`() {
        val ran = notRequests.filter { kind(it) == "run" }
        assertEquals(emptyList<String>(), ran)
    }

    @Test
    fun `only a clear no or a thank-you sets nothing without a question`() {
        assertEquals(emptyList<String>(), declines.filterNot { kind(it) == "no" })
        assertEquals("run", kind(null))
    }

    @Test
    fun `an answer or a correction runs`() {
        val visit = "I have a dentist visit on Tuesday at 3."
        val offer = "Would you like me to set a reminder for it?"
        listOf("yes please", "yes, for Monday", "at 4", "tomorrow", "It's on Tuesday.", "sure, 9am").forEach { assertEquals("run", kind(it, visit, offer), it) }
        listOf("make it 8", "no, 7", "sorry, Tuesday", "I meant 7pm", "8 actually").forEach { assertEquals("run", kind(it, "wake me at 7", "Alarm set for Fri 25 Dec 2026 at 7:00 am."), it) }
        assertEquals("ask", kind("The meeting is at 3.", "wake me at 7", "Alarm set for Fri 25 Dec 2026 at 7:00 am."))
        assertEquals("ask", kind("yes", visit, "Dentists are open on weekdays."))
        assertEquals("ask", kind("What is a root canal?", visit, offer))
        assertEquals("no", kind("no thanks", visit, offer))
    }

    @Test
    fun `the question holds the exact time and day`() {
        val visit = "I have a dentist visit on Tuesday at 3. What should I do so I don't forget?"
        val stop = decide(visit) as Decision.Stop
        assertEquals("Want me to set an alarm for 3 pm on Tuesday?", stop.reply)
        assertEquals("2026-12-29", stop.held?.get("day"))
        assertEquals("Want me to set an alarm for 3 pm on Tuesday?", (decide(visit, day = "tomorrow") as Decision.Stop).reply)
        assertEquals("Want me to set an alarm for 3 pm today?", (decide("I'm tired") as Decision.Stop).reply)
        assertEquals("Want me to set an alarm for 7:30 am tomorrow?", (decide("I'm tired", time = "07:30") as Decision.Stop).reply)
        assertEquals("Want me to set a timer for 10 minutes?", (decide("The pasta is on", intent = "set_timer") as Decision.Stop).reply)
        val reminder = ClockRequest.decide("add_reminder", mapOf("item" to "dentist", "time" to "15:00"), visit, null, null, clock) as Decision.Stop
        assertEquals("Want me to set a reminder for 3 pm on Tuesday: dentist?", reminder.reply)
    }

    @Test
    fun `the one day in the request is used, whatever the call says`() {
        val expected = mapOf(
            "wake me at 7 on Tuesday" to "2026-12-29", "set an alarm for 7 tomorrow" to "2026-12-25", "alarm tomorrow at 6" to "2026-12-25",
            "tomorrow, wake me at 6" to "2026-12-25", "remind me on Monday at 9 to call the bank" to "2026-12-28", "I need to be up at 6 on Saturday" to "2026-12-26",
            "remind me on 5 January at 3" to "2027-01-05", "remind me on January 5 at 3" to "2027-01-05", "set an alarm for 8 on Christmas Day" to "2026-12-25",
            "nudge me at 3 the day after tomorrow" to "2026-12-26", "wake me at 7 in 3 days" to "2026-12-27", "give me a shout on Sunday at 10" to "2026-12-27",
            "make sure I leave by 5 on Friday" to "2026-12-25", "can you wake me on Tuesday at 6?" to "2026-12-29", "reminder: bins, Monday 7pm" to "2026-12-28",
            "I was late on Monday, so wake me at 6 tomorrow" to "2026-12-25", "remind me to call Mum on Sunday at 5" to "2026-12-27",
            "wake me at 6 on Friday for my flight" to "2026-12-25", "wake me for my flight on Friday at 4" to "2026-12-25", "set an alarm for Tuesday the 29th at 7" to "2026-12-29",
            "remind me on the twenty ninth at 9" to "2026-12-29", "wake me at 7 on R\u0101t\u016b" to "2026-12-29", "remind me \u0101p\u014dp\u014d at 9" to "2026-12-25",
            "set an alarm for 7 on te R\u0101mere" to "2026-12-25", "wake me 7am Wed" to "2026-12-30", "alarm Sat 7am" to "2026-12-26", "set a reminder for Tuesday 3pm: dentist" to "2026-12-29", "remind me at 9 in two weeks" to "2027-01-07",
        )
        for (call in listOf(null, "today", "tomorrow", "2026-12-31")) {
            assertEquals(expected, expected.keys.associateWith { outcome(decide(it, day = call))?.let { day -> if (day == "tomorrow") "2026-12-25" else day } }, "call: $call")
        }
    }

    @Test
    fun `a day that is not clearly when is asked about`() {
        val expected = mapOf(
            "I have a flight on Friday, wake me at 4 pm" to "ask 2026-12-25", "remind me about the dentist on Tuesday at 3" to "ask 2026-12-29",
            "remind me to buy a card for Friday's party at 5" to "ask 2026-12-25", "remind me to finish the Tuesday report at 5" to "ask 2026-12-29",
            "remind me to prep Tuesday's meeting at 5" to "ask 2026-12-29", "remind me to pack for my flight on Friday at 8" to "ask 2026-12-25",
            "remind me to pay the rent by Friday at 5" to "ask 2026-12-25", "wake me at 7 every Tuesday" to "ask 2026-12-29",
            "wake me at 7 on Monday or Tuesday" to "Which day should that be for?", "remind me at 9 next week" to "Which day should that be for?",
            "remind me at 5 the day before Friday" to "Which day should that be for?", "wake me at 8 this weekend" to "Which day should that be for?",
            "wake me at 8 on Boxing Day" to "Which day should that be for?", "wake me at 7 on Tuesday week" to "Which day should that be for?",
            "wake me at 7 a week on Friday" to "Which day should that be for?", "wake me at 7 next Friday" to "ask 2026-12-25",
            "wake me on Monday the 29th at 7" to "Which day should that be for?",
        )
        assertEquals(expected, expected.keys.associateWith { outcome(decide(it)) })
        // The call's own day is what is asked about when the user's words give none.
        assertEquals("ask 2026-12-26", outcome(decide("wake me at 8 on Boxing Day", day = "2026-12-26")))
    }

    @Test
    fun `today, today's own weekday and no day`() {
        assertEquals("today", outcome(decide("remind me on Thursday at 3", day = "today")))
        assertEquals("ask 2026-12-31", outcome(decide("remind me on Thursday at 3")))
        assertEquals("none", outcome(decide("wake me at 3")))
        assertEquals("none", outcome(decide("wake me at 7", day = "today", time = "07:00")), "7 am has passed, so the next one")
        assertEquals("tomorrow", outcome(decide("wake me at 7", day = "tomorrow", time = "07:00")))
        assertEquals("ask 2026-12-25", outcome(decide("wake me at 3", day = "tomorrow")))
        assertEquals("ask 2026-12-29", outcome(decide("wake me at 3", day = "tuesday")))
        assertEquals("That time has already passed. What time should I set it for?", outcome(decide("wake me today at 7", time = "07:00")))
        assertEquals("none", outcome(decide("wake me in 2 hours, I fly on Friday")))
    }

    @Test
    fun `an answer keeps the earlier day`() {
        val visit = "I have a dentist visit on Tuesday at 3."
        fun answer(text: String, reply: String, user: String = visit, day: String? = null) = outcome(decide(text, day = day, previousUser = user, previousReply = reply))
        assertEquals("2026-12-28", answer("yes please", "Would you like me to set a reminder for Monday?"))
        assertEquals("ask 2026-12-29", answer("yes please", "Would you like me to set a reminder?"))
        assertEquals("2026-12-29", answer("make it 4", "Want me to set an alarm for 3 pm on Tuesday?", day = "today"))
        assertEquals("2026-12-29", answer("no, 3 pm", "Alarm set for Tue 29 Dec 2026 at 7:00 am.", user = "wake me at 7 on Tuesday"))
        assertEquals("2026-12-29", answer("3 pm", "What time should I set it for?", user = "wake me on Tuesday"))
        assertEquals("2026-12-26", answer("make it Saturday", "Want me to set an alarm for 3 pm on Tuesday?"))
        assertEquals("none", outcome(decide("wake me at 3", previousUser = visit, previousReply = "Dentists are open on weekdays.")))
    }

    @Test
    fun `a yes is only a yes`() {
        listOf("yes", "Yes please!", "ok", "great", "cool", "good idea", "sure", "yeah, do it", "ok great thanks", "sweet as", "sounds good", "That'd be great", "k\u0101 pai".replace("\u0101", "a"))
            .forEach { assertTrue(ClockRequest.isYes(it), it) }
        listOf("no", "thanks", "yes but at 4", "ok, tell me a joke", "cool, what's the weather?", "", "great, make it Friday").forEach { assertFalse(ClockRequest.isYes(it), it) }
    }

    @Test
    fun `a very long message is read in no time and asked about`() {
        for (piece in listOf("i need to be up ", "wake ", "set a ", "on the first ", "remind me to for ", "yes ", "no ", "1 ", "a", "i'm on for in ", "to a for ")) {
            val long = piece.repeat(20_000 / piece.length + 1)
            assertTimeoutPreemptively(Duration.ofSeconds(1), { decide(long, previousUser = long, previousReply = long) }, piece)
            val near = long.take(1_000)
            assertTimeoutPreemptively(Duration.ofSeconds(1), { decide(near, previousUser = near, previousReply = near); ClockRequest.isYes(near) }, piece)
        }
        assertEquals("ask 2026-12-24", outcome(decide("wake me at 3. " + "blah ".repeat(4_000))))
    }
}
