package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.ClockRequest.Decision
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/** #3141: which model calls for an alarm, a timer or a reminder run, and which are asked about. */
class ClockRequestTest {

    /** Thursday 24 December 2026, 1 pm. */
    private val clock = Clock.fixed(Instant.parse("2026-12-24T13:00:00Z"), ZoneOffset.UTC)

    private fun decide(text: String?, day: String? = null, time: String = "15:00", reply: String? = null, intent: String = "set_alarm"): Decision =
        ClockRequest.decide(
            intent,
            buildMap { put("time", time); day?.let { put("day", it) }; put("duration_seconds", "600") },
            text, reply, clock,
        )

    /** A timer has no day, so its decision shows only how the message is read. */
    private fun kind(text: String?, reply: String? = null): String = when (decide(text, reply = reply, intent = "set_timer")) {
        Decision.Run -> "run"
        Decision.No -> "no"
        is Decision.Ask -> "ask"
    }

    /** "run", or the day that is asked about. */
    private fun day(text: String, call: String? = null, time: String = "15:00"): String =
        when (val decision = decide(text, day = call, time = time)) {
            is Decision.Ask -> decision.held.getValue("day")
            else -> if (decision == Decision.Run) "run" else "no"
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

    /** Hints and other ways to ask. */
    private val hints = listOf(
        "I'm off to bed, 6:30 start", "chicken goes in now, 50 minutes", "parked until half three", "big day tomorrow, 5am", "bread's proving for an hour",
        "gotta grab the kids at quarter to three", "it'd be good to be reminded about the bins", "my pills are due at 8 and I always forget",
        "keep me from missing the bus at 8:15", "can't afford to sleep in tomorrow", "someone has to get me out of bed at 6", "7 sharp please",
        "nap time, 20 mins", "I'd hate to miss the 3 o'clock call", "same as yesterday but at 8", "tea's brewing, 4 minutes", "bins go out tonight, don't want to forget",
        "do us a favour and yell at me at 5", "how about you wake me at 7", "wouldn't mind a reminder at 4", "I love my alarm at 6", "poke me when it's 3",
        "don't wake me until 9", "don't set it for 7 but for 8", "thanks for that set another one at 8",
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

    private val declines = listOf(
        "no thanks", "nah", "no", "maybe later", "not now", "don't set an alarm", "I don't need a reminder.", "no need to wake me", "never mind",
        "no, leave it", "nah all good", "please don't remind me", "not sure", "don't set one, thanks",
        "no don't set one", "no don't", "no, don't worry about it", "don't", "nah don't bother", "no don't do that",
    )

    @Test
    fun `no request ends with nothing, and nearly all run at once`() {
        assertEquals(emptyList<String>(), (requests + hints).filter { kind(it) == "no" })
        val asked = requests.filter { kind(it) == "ask" }
        assertTrue(asked.size * 10 <= requests.size, "asked: $asked")
        val askedHints = hints.filter { kind(it) == "ask" }
        assertTrue(askedHints.size * 3 <= hints.size, "asked: $askedHints")
    }

    @Test
    fun `few messages that ask for nothing set something`() {
        val ran = notRequests.filter { kind(it) == "run" }
        assertTrue(ran.size * 40 <= notRequests.size * 6, "ran: $ran")
        assertEquals("ask", kind("I have a dentist visit on Tuesday at 3. What should I do so I don't forget?"))
        assertEquals("ask", kind("I have a dentist visit on Tuesday at 3."))
    }

    @Test
    fun `only a clear no or a thank-you sets nothing without a question`() {
        val offer = "Would you like me to set a reminder for it?"
        assertEquals(emptyList<String>(), declines.filterNot { kind(it, offer) == "no" && kind(it) == "no" })
        listOf("thanks", "thank you", "cheers mate", "ok thanks", "great, thanks heaps").forEach { assertEquals("no", kind(it, "Alarm set for 7:00 am."), it) }
        listOf("not 7, 8", "thanks, yes", "no, make it 8", "no, 7", "ok thanks", "don't wake me until 9", "don't set it for 7 but for 8", "never mind that, 8 is fine")
            .forEach { assertEquals("run", kind(it, offer), it) }
        listOf("don't wake me at 7, wake me at 8", "don't let me oversleep", "no don't let me sleep in", "no don't forget to wake me at 7", "I don't want to be late, 7am").forEach { assertEquals("run", kind(it), it) }
        assertEquals("run", kind(null))
    }

    @Test
    fun `an answer, a yes or a correction runs`() {
        val offer = "Would you like me to set a reminder for it?"
        listOf("yes please", "yes, for Monday", "at 4", "tomorrow", "It's on Tuesday.", "sure, 9am", "the second one").forEach { assertEquals("run", kind(it, offer), it) }
        listOf("make it 8", "sorry, Tuesday", "I meant 7pm", "8 actually").forEach { assertEquals("run", kind(it, "Alarm set for Fri 25 Dec 2026 at 7:00 am."), it) }
        assertEquals("ask", kind("What is a root canal?", offer))
        assertEquals("ask", kind("The weather is nice.", "Alarm set for 7:00 am."))
    }

    @Test
    fun `the one other day in the message is asked about`() {
        val expected = mapOf(
            "wake me at 3 on Tuesday" to "2026-12-29", "tomorrow, wake me at 3" to "2026-12-25", "remind me on 5 January at 3" to "2027-01-05",
            "remind me on January 5 at 3" to "2027-01-05", "nudge me at 3 the day after tomorrow" to "2026-12-26", "set it at 3 for the day after tomorrow" to "2026-12-26",
            "set an alarm for Tuesday the 29th at 3" to "2026-12-29", "remind me on the twenty ninth at 3" to "2026-12-29", "wake me at 3 on R\u0101t\u016b" to "2026-12-29",
            "remind me \u0101p\u014dp\u014d at 3" to "2026-12-25", "wake me 3pm Wed" to "2026-12-30", "alarm Sat 3pm" to "2026-12-26", "wake me at 3 on Christmas" to "2026-12-25",
            "remind me at 3 on Matariki" to "2027-06-25",
            "I have a flight on Friday, wake me at 3" to "2026-12-25", "set a reminder for Tuesday 3pm: dentist" to "2026-12-29",
        )
        assertEquals(expected, expected.keys.associateWith { day(it) })
        assertEquals(expected, expected.keys.associateWith { day(it, call = "2026-12-31") })
        // The same day in the call: nothing to ask.
        assertEquals(emptyList<String>(), expected.filterNot { (text, date) -> day(text, call = date) == "run" }.keys.toList())
        assertEquals("run", day("wake me at 3 on Tuesday", call = "tuesday"))
    }

    @Test
    fun `an unclear day is asked about with the day of the call`() {
        listOf(
            "wake me at 3 on Monday or Tuesday", "remind me at 3 the day before Friday", "wake me at 3 next Friday", "remind me at 3 next week", "wake me at 3 in 3 days",
            "wake me at 3 a week on Friday", "wake me at 3 on Tuesday week", "wake me on Monday the 29th at 3", "wake me at 3 but not on Friday",
            "remind me at 3 on New Year's Day", "remind me in a couple of days at 3", "remind me at the end of the month at 3", "remind me at 3 in a few weeks",
            "wake me at 3 on Mother's Day", "remind me at 3 on my birthday", "remind me at 3 in 10 days time", "nudge me at 3 the day before", "remind me about the rego in March at 3",
            "remind me in a fortnight at 3", "remind me at 3 on the first of the month", "I have a dentist visit on Tuesday at 3. Remind me the day before.",
        ).forEach {
            assertEquals("2026-12-30", day(it, call = "2026-12-30"), it)
            assertEquals("2026-12-24", day(it), it)
        }
    }

    @Test
    fun `with no other day the call stays as it is`() {
        for (call in listOf(null, "today", "tomorrow", "tuesday")) assertEquals("run", day("wake me at 3", call = call), "call: $call")
        assertEquals("run", day("wake me at 3 today"))
        assertEquals("run", day("remind me on Thursday at 3", call = "today"), "today's own weekday")
        assertEquals("run", day("wake me at 7 today", time = "07:00"), "7 am has passed, so the next one")
        assertEquals("run", day("remind me in 20 minutes"))
        listOf(
            "wake me at 3 every day", "big day at work, wake me at 3", "remind me to wrap the christmas presents at 3", "remind me at 3 to plan the day", "remind me at 3 to book a day off",
            "it's been a long day, wake me at 3", "remind me at 3 it's bin day", "I've been tired for weeks, wake me at 3", "that's it for the day, wake me at 3", "remind me at 3 to ring the birthday shop",
        ).forEach { assertEquals("run", day(it, call = "tomorrow"), it) }
    }

    @Test
    fun `an answer to an offer of a day gets an offered day`() {
        val offer = "Your dentist is on Tuesday. Want me to set a reminder for 3 pm?"
        val twoDays = "Should I remind you on Monday or Tuesday?"
        fun answer(text: String, call: String?, reply: String = offer) = (decide(text, day = call, reply = reply) as? Decision.Ask)?.question ?: "run"
        // Whatever the words of the answer.
        for (text in listOf("yes", "sure, at 3", "ok great", "at 3", "3 pm", "make it 3", "rightio", "too right", "that'd be a help", "set it for 3", "remind me please", "yes, remind me at 3")) {
            for (call in listOf(null, "tomorrow")) assertEquals("Did you mean Tuesday 29 December, 3 pm?", answer(text, call), "$text / $call")
            assertEquals("run", answer(text, "tuesday"), text)
            for (call in listOf(null, "tomorrow")) assertEquals("Did you mean Monday 28 December, 3 pm?", answer(text, call, twoDays), "$text / $call")
            for (call in listOf("monday", "tuesday")) assertEquals("run", answer(text, call, twoDays), "$text / $call")
            assertEquals("run", answer(text, "tomorrow", reply = "Want me to set a reminder for 3 pm?"), "$text: no day in the offer")
        }
        assertEquals("Did you mean Tuesday 29 December, 3 pm?", answer("yes", "tuesday", "Your dentist is on Tuesday. Want me to remind you the day before?"), "no clear day")
        assertEquals("Did you mean Wednesday 30 December, 3 pm?", answer("yes, on Wednesday", "tomorrow"), "the message comes first")
        listOf("wake me at 3", "actually, set an alarm for 3", "can you remind me at 3 to feed the cat", "I need a reminder at 3 for the bins")
            .forEach { assertEquals("run", answer(it, "tomorrow"), it) }
        assertEquals("run", answer("make it 3", "tomorrow", "Alarm set for Tuesday at 7:00 am."), "no offer")
    }

    @Test
    fun `the question names the exact call`() {
        fun question(text: String, day: String? = null, intent: String = "set_alarm") = (decide(text, day = day, intent = intent) as Decision.Ask).question
        assertEquals("Did you mean Tuesday 29 December, 3 pm?", question("wake me at 3 on Tuesday", day = "tomorrow"))
        assertEquals("Want me to set an alarm for 3 pm on Tuesday 29 December?", question("I have a dentist visit on Tuesday at 3."))
        assertEquals("Want me to set an alarm for 3 pm on Thursday 24 December?", question("I'm tired"))
        assertEquals("Want me to set a timer for 10 minutes?", question("The pasta is on", intent = "set_timer"))
        val reminder = ClockRequest.decide("add_reminder", mapOf("item" to "dentist", "time" to "15:00"), "I'm tired", null, clock) as Decision.Ask
        assertEquals("Want me to set a reminder for 3 pm on Thursday 24 December: dentist?", reminder.question)
    }

    @Test
    fun `a yes is only a yes`() {
        listOf("yes", "Yes please!", "ok", "great", "cool", "good idea", "sure", "yeah, do it", "ok great thanks", "sweet as", "sounds good", "That'd be great", "thanks, yes")
            .forEach { assertTrue(ClockRequest.isYes(it), it) }
        listOf("no", "thanks", "yes but at 4", "ok, tell me a joke", "cool, what's the weather?", "", "great, make it Friday").forEach { assertFalse(ClockRequest.isYes(it), it) }
    }

    @Test
    fun `only a sentence that says one is set is left out of the answer`() {
        listOf(
            "I have set a reminder for 15:00, but the appointment is on Tuesday.", "Done!", "All set.", "Alarm set!", "Reminder set for 3 pm on Tuesday.", "Your alarm is set.", "I've gone ahead and set an alarm for 3 p.m. on Tuesday.",
            "I'll remind you at 3.", "The timer is running.", "Your alarm for Tuesday, 29 December is now set.", "It's set for 3 pm.", "I\u2019ve added that.", "I just set it for you!",
            "A reminder has been added.", "I've set another one.", "I\u2019ll set an alarm for you.",
        ).forEach {
            assertEquals("", ClockRequest.withoutClaims(it), it)
            assertEquals("Bring your card.\n\n- Leave early.", ClockRequest.withoutClaims("Bring your card. $it\n\n- Leave early.").replace("card. - ", "card.\n\n- "), it)
        }
        listOf(
            "Set the oven to 180 \u00b0C.\n\n1. Whisk the eggs.\n2. Set a timer for 20 minutes.\n3. Bake until the custard is set.", "Put it in your calendar, and leave ten minutes early.",
            "Use a timer for 8 minutes so the yolk is set.", "Make sure your alarm is set before bed.", "Open Clock. Once the alarm is set, a small icon shows.", "The table is set for six.",
            "I haven't set anything.", "Would you like me to set a reminder?", "I'll set one if you like.", "You can go ahead when the light goes off.", "No worries. It takes 5 minutes to get going.",
            "Got it. Dentist on Tuesday.", "The film is set in Paris.", "I've put it simply here.", "I've made one change to the recipe.", "Get everything ready the night before.", "Your phone needs a set of batteries.", "",
        ).forEach { assertEquals(it, ClockRequest.withoutClaims(it), it) }
    }

    @Test
    fun `a very long message is read in no time`() {
        for (piece in listOf("i need to be up ", "wake ", "set a ", "on the first ", "remind me to for ", "yes ", "no ", "1 ", "a", "thanks for ", "alarm set ", "don't set ")) {
            val long = piece.repeat(20_000 / piece.length + 1)
            assertTimeoutPreemptively(Duration.ofSeconds(1), { decide(long, reply = long); ClockRequest.withoutClaims(long) }, piece)
            assertTimeoutPreemptively(Duration.ofSeconds(1), { decide(long.take(1_000), reply = long.take(1_000)); ClockRequest.isYes(long.take(1_000)) }, piece)
        }
        assertEquals("run", kind("wake me at 3. " + "blah ".repeat(4_000)))
    }

    /** #3322: the date is in the reminder's title, so the call's own day stands. */
    @Test
    fun `a date in the title is not asked about`() {
        listOf(
            "remind me tonight at 9 to confirm the booking on 1 March 2027",
            "remind me in 20 minutes to check the flight on 1 March 2027",
            "remind me at 9pm to check the photos taken on 5 January 2025",
            "remind me to take my antibiotics every day at 9pm until 5 January 2027",
            "at 5pm remind me to confirm the booking on 1 March 2027",
            "at half past five remind me to confirm the booking on 1 March 2027",
        ).forEach { assertEquals("run", day(it), it) }
        assertEquals("run", day("remind me tomorrow at 9 to confirm the booking on 1 March 2027", call = "tomorrow"))
    }

    /** #3322: "morning", "one" and "two" before the request are no time of the reminder, so the date is still the day asked for. */
    @Test
    fun `a greeting or a count before the request does not hide its date`() {
        for (lead in listOf("good morning,", "good evening Jandal", "one more thing,", "okay two things,", "look at two things,")) {
            val text = "$lead remind me to call mum on 1 March 2027 at 9am"
            for (call in listOf(null, "tomorrow")) assertEquals("2027-03-01", day(text, call, time = "09:00"), "$text, $call")
            assertEquals("run", day(text, "1 March 2027", time = "09:00"), text)
        }
    }

    /** #3322: "1 March 2025" has passed. The model's call for tomorrow, or for no day, is asked about by its own day. */
    @Test
    fun `a call for another day than a date that has passed is asked`() {
        val text = "remind me to renew my licence on 1 March 2025 at 3pm"
        assertEquals("Want me to set an alarm for 3 pm on Thursday 24 December?", (decide(text) as Decision.Ask).question)
        assertEquals("Want me to set an alarm for 3 pm on Friday 25 December?", (decide(text, day = "tomorrow") as Decision.Ask).question)
        // The action itself says that the date has passed.
        assertEquals(Decision.Run, decide(text, day = "1 March 2025"))
        assertEquals("2027-03-01", day("remind me to renew my licence on 1 March 2027 at 3pm", call = "tomorrow"))
        assertEquals("run", day("remind me to renew my licence on 1 March 2027 at 3pm", call = "1 March 2027"))
    }

    // ---- #3394: the answer to the question, and when the question stands alone --------------------------------------

    private val house = "I have to move house tomorrow, can you set an alarm for 6:30am"

    private fun clockAt(dateTime: String): Clock =
        java.time.LocalDateTime.parse(dateTime).atZone(java.time.ZoneId.of("UTC")).let { Clock.fixed(it.toInstant(), it.zone) }

    @Test
    fun `issue3394 before the alarm time a call without a day is asked about, and after it the call runs`() {
        for (early in listOf("2027-01-02T00:16", "2027-01-02T04:07", "2027-01-02T06:29")) {
            val ask = ClockRequest.decide("set_alarm", mapOf("time" to "06:30"), house, null, clockAt(early)) as Decision.Ask
            assertEquals("2027-01-03", ask.held["day"], early)
            assertTrue(ask.isWholeReply, early)
        }
        for (late in listOf("2027-01-02T06:30", "2027-01-02T23:59")) {
            assertEquals(Decision.Run, ClockRequest.decide("set_alarm", mapOf("time" to "06:30"), house, null, clockAt(late)), late)
        }
    }

    @Test
    fun `issue3394 the question stands alone only when the message asks for nothing else`() {
        fun alone(text: String) = (ClockRequest.decide("set_alarm", mapOf("time" to "06:30", "day" to "2027-01-05"), text, null, clockAt("2027-01-02T04:07")) as Decision.Ask).isWholeReply
        for (text in listOf(house, "wake me at 6:30 tomorrow", "Big day tomorrow. Alarm for 6:30 please.", "I need to be up at 6:30 tomorrow, we're going fishing",
            "I also need an alarm for 6:30 tomorrow", "Remind me to check the weather at 6:30 tomorrow", "I need to leave at 7 tomorrow, wake me at 6:30",
            "I need an early start tomorrow, alarm at 6:30", "The weather is bad tomorrow so wake me at 6:30", "Early flight tomorrow, wake me at 6:30")) assertTrue(alone(text), text)
        for (text in listOf(
            "I have a flight tomorrow. What should I do so I don't miss it?",
            "What's the capital of Peru? And set an alarm for 6:30 tomorrow",
            "Tell me a joke and set an alarm for 6:30 tomorrow",
            "Help me plan my morning tomorrow, I have to be up at 6:30am",
            "I need a good pancake recipe and wake me at 6:30 tomorrow",
            "Give me a pancake recipe and wake me at 6:30 tomorrow",
            "Wake me at 6:30 tomorrow, also the weather for tomorrow",
            "Wake me at 6:30 tomorrow and also the weather for tomorrow",
            "Wake me at 6:30 tomorrow also the weather for tomorrow",
            "Convert 5 miles to km and set an alarm for 6:30 tomorrow",
            "Translate good morning to French and set an alarm for 6:30 tomorrow",
            "I'd like some packing tips, and an alarm for 6:30 tomorrow",
        )) assertFalse(alone(text), text)
    }

    @Test
    fun `issue3394 a day is an answer to the question`() {
        // A Saturday.
        val clock = clockAt("2027-01-02T04:07")
        val held = mapOf("time" to "06:30", "day" to "2027-01-03")
        fun day(text: String, call: Map<String, String> = held) = ClockRequest.heldAnswer(call, text, clock)?.get("day")
        for (text in listOf("tomorrow", "Yes, tomorrow.", "sunday", "on Sunday please", "the 3rd", "3 January", "I meant tomorrow", "tomorrow morning", "tomorrow at 6:30", "yes, 6:30 am tomorrow", "Yep, 6:30", "apopo")) {
            assertEquals("2027-01-03", day(text), text)
        }
        for (text in listOf("today", "no, today", "No, this morning", "nah, today please")) assertEquals("2027-01-02", day(text), text)
        assertEquals("2027-01-04", day("no, Monday"))
        for (text in listOf(
            "yes", "no", "not tomorrow", "tomorrow at 7", "what's on tomorrow?", "what's the weather tomorrow", "tomorrow or Monday", "next week", "remind me tomorrow",
            "yesterday", "never mind", "tomorrow is a holiday", "call mum tomorrow", "",
        )) assertNull(ClockRequest.heldAnswer(held, text, clock), text)
        assertNull(ClockRequest.heldAnswer(held, "today", clockAt("2027-01-02T07:00")), "it has passed")
        assertNull(ClockRequest.heldAnswer(mapOf("duration_seconds" to "600"), "tomorrow", clock), "a timer has no day")
        assertEquals("2027-01-03", ClockRequest.heldAnswer(mapOf("title" to "Golf", "date" to "2027-01-04"), "tomorrow", clock)?.get("date"))
    }

    @Test
    fun `issue3394 a date in the answer is that date, not the day in the question`() {
        val clock = clockAt("2027-01-02T04:07")
        fun day(text: String, held: String = "2027-01-03", time: String = "06:30") = ClockRequest.heldAnswer(mapOf("time" to time, "day" to held), text, clock)?.get("day")
        for (text in listOf("no, Sunday the 10th", "Sunday 10 January", "Sunday, January 10th", "the 10th", "10 January", "no, Sunday the 10th at 6:30")) assertEquals("2027-01-10", day(text), text)
        assertEquals("2027-01-12", day("Tuesday the 12th", held = "2027-01-05"))
        assertEquals("2027-01-12", ClockRequest.heldAnswer(mapOf("title" to "Golf", "date" to "2027-01-05"), "no, Tuesday the 12th", clock)?.get("date"))
        for (text in listOf("Sunday the 3rd", "Sunday 3 January", "sunday")) assertEquals("2027-01-03", day(text), text)
        for (text in listOf("Sunday 10th", "Sunday the 10", "Sunday 10", "Sunday week", "next Sunday", "the Sunday after", "Sunday the 11th")) assertNull(day(text), text)
        assertNull(day("Sunday the 10", time = "10:00"), "a date, not a time")
        assertEquals("2027-01-03", day("sunday at 3", time = "15:00"))
        assertEquals("2027-01-03", day("sunday at seven", time = "07:00"))
        assertNull(day("sunday at 4", time = "15:00"))
    }

    @Test
    fun `issue3394 a held call passes with its day and time`() {
        val clock = clockAt("2027-01-02T04:07")
        for ((held, passed) in listOf(
            mapOf("time" to "04:08", "day" to "2027-01-02") to false, mapOf("time" to "04:07", "day" to "2027-01-02") to true, mapOf("time" to "06:30", "day" to "2027-01-01") to true,
            mapOf("title" to "Golf", "date" to "2027-01-02") to false, mapOf("title" to "Golf", "date" to "2027-01-01") to true, mapOf("duration_seconds" to "600") to false,
        )) assertEquals(passed, ClockRequest.hasPassed(held, clock), "$held")
    }

    @Test
    fun `issue3394 an alarm set without a verb is a claim`() {
        for (claim in listOf("There you go, an alarm set for 6:30 am tomorrow.", "Done, your alarm set for 6:30 am.", "Okay! An alarm set for 7.")) assertEquals("", ClockRequest.withoutClaims(claim).replace("Okay!", "").trim(), claim)
        for (advice in listOf("It helps to have an alarm set for 7.", "Keep an alarm set for the night before.")) assertEquals(advice, ClockRequest.withoutClaims(advice))
    }
}
