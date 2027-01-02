package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime

/** #3416, #2658, #3195: words about an alarm or a timer never set one, and the questions that Jandal can answer are answered. */
class ClockQuestionRouterTest {

    private val clocks = listOf(LocalDateTime.of(2027, 1, 7, 9, 0), LocalDateTime.of(2027, 1, 7, 4, 7), LocalDateTime.of(2027, 1, 7, 23, 59))

    private fun show(result: RouteResult): String = when (result) {
        is RouteResult.RegexMatch -> (listOf(result.intent.intentName) + result.intent.params.toSortedMap().filterKeys { it !in UNSHOWN }.map { "${it.key}=${it.value}" }).joinToString(" ")
        is RouteResult.NeedsSlot -> "ask ${result.missingSlot.name} ${result.intent.intentName}"
        is RouteResult.Clauses -> result.clauses.joinToString(" + ") { show(it.result) }
        is RouteResult.FallThrough -> listOfNotNull("model", result.frame?.name).joinToString(" ")
        else -> "$result"
    }

    private fun check(phrase: String, expected: String) = clocks.forEach { now ->
        val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { now })
        listOf(phrase, phrase.lowercase()).forEach { assertEquals(expected.lowercase(), show(router.route(it)).lowercase(), "$it at $now") }
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "What alarms do I have?|list_alarms",
            "what alarms have I got on|list_alarms",
            "list my alarms|list_alarms",
            "can you read out my alarms|list_alarms",
            "how many alarms have I got|list_alarms",
            "What alarms do I have tomorrow?|list_alarms old_day=tomorrow",
            "what alarms do I have on Monday|list_alarms old_day=monday",
            "When's my next alarm?|list_alarms next=true",
            "what time is my next alarm|list_alarms next=true",
            "how long until my alarm goes off|list_alarms next=true",
            "what time is my alarm for tomorrow|list_alarms old_day=tomorrow",
            "when is my gym alarm|list_alarms label=gym",
            "Did I set an alarm for 6am?|list_alarms ask=yes_no old_time=6:00",
            "Do I have an alarm for 6am?|list_alarms ask=yes_no old_time=6:00",
            "do I have an alarm for 6|list_alarms ask=yes_no old_time=06:00 old_time_ambiguous=true",
            "did I set an alarm for tomorrow|list_alarms ask=yes_no old_day=tomorrow",
            "have I got a 6am alarm tomorrow|list_alarms ask=yes_no old_day=tomorrow old_time=6:00",
            "do I have any alarms in the morning|list_alarms ask=yes_no next_part=true old_day_part=morning",
            "is there an alarm set|list_alarms ask=yes_no",
            "is my alarm for 6am on|list_alarms ask=yes_no old_time=6:00",
            "is my gym alarm set|list_alarms ask=yes_no label=gym",
            "did you set that alarm|list_alarms ask=yes_no last=true",
            "check I have an alarm for 6am|list_alarms ask=yes_no old_time=6:00",
            "can you check my alarm is set for 6am|list_alarms ask=yes_no old_time=6:00",
            "do I have an alarm for my flight tomorrow|list_alarms ask=yes_no label=flight old_day=tomorrow",
            "do I have an alarm for work on Saturday morning|list_alarms ask=yes_no label=work old_day=saturday old_day_part=morning",
            "do I have an alarm for the gym in the morning|list_alarms ask=yes_no label=gym next_part=true old_day_part=morning",
            "do I have an alarm for the weekend|list_alarms ask=yes_no old_day=weekend",
            "do I have any alarms this weekend|list_alarms ask=yes_no old_day=weekend",
            "is my morning alarm on|list_alarms ask=yes_no old_day_part=morning",
            "check if I have an alarm for 6am|list_alarms ask=yes_no old_time=6:00",
            "Is my timer still running?|get_timer_remaining ask=yes_no",
            "is the egg timer still going|get_timer_remaining ask=yes_no name=egg",
            "is my timer done|get_timer_remaining ask=done",
            "did my timer go off|get_timer_remaining ask=done",
            "do I have a timer on|get_timer_remaining ask=yes_no",
            "did I set a timer for 10 minutes|get_timer_remaining ask=yes_no duration_seconds=600",
            "How long is left on my timer?|get_timer_remaining",
            "How long on the egg timer?|get_timer_remaining name=egg",
            "how long until my timer goes off|get_timer_remaining",
            "how long is left on my 10 minute timer|get_timer_remaining duration_seconds=600",
            "what timers are on?|list_timers",
            "are there any timers running|list_timers ask=yes_no",
            "what alarms do I have and what timers are on|list_alarms + list_timers",
        ],
    )
    fun `a question is answered`(phrase: String, expected: String) = check(phrase, expected)

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "I don't need an alarm for 6am|ask_to_cancel kind=alarm old_time=6:00",
            "I won't need my alarm for 6am|ask_to_cancel kind=alarm old_time=6:00",
            "no alarm for 6am|model Negation",
            "You don't need to set an alarm for 6am|model Negation",
            "How do I set an alarm for 6am?|model Question",
            "do I need an alarm for 6am|model Question",
            "why did my alarm for 6am not go off|model Question",
            "I don't need a 10 minute timer|ask_to_cancel duration_seconds=600 kind=timer",
            "I don't think I need an alarm for 6am|ask_to_cancel kind=alarm old_time=6:00",
            "never mind the alarm for 6am|model",
            "I have an alarm for 6am|model Statement",
            "I missed my alarm for 6am|model Statement",
            "my alarm for 6am didn't go off|model Statement",
            "alarm for 6am went off|model Statement",
            "Mum has an alarm for 6am|model Statement",
            "you set an alarm for 6am|model Statement",
            "thanks for setting an alarm for 6am|model Statement",
            "I forgot to set an alarm for 6am|model",
            "my 10 minute timer went off|model Statement",
            "I have a 10 minute timer on|model Statement",
            "nah don't need an alarm for 6am|ask_to_cancel kind=alarm old_time=6:00",
            "don't need an alarm for 6am|ask_to_cancel kind=alarm old_time=6:00",
            "don't want a 10 minute timer|ask_to_cancel duration_seconds=600 kind=timer",
            "no I don't want an alarm for 6am|ask_to_cancel kind=alarm old_time=6:00",
            "no we don't want an alarm for 6am|ask_to_cancel kind=alarm old_time=6:00",
            "no don't want an alarm for 6am|ask_to_cancel kind=alarm old_time=6:00",
            "no I don't want a 10 minute timer|ask_to_cancel duration_seconds=600 kind=timer",
            "don't worry about the alarm for 6am|ask_to_cancel kind=alarm old_time=6:00",
            "don't worry about an alarm for 6am|ask_to_cancel kind=alarm old_time=6:00",
            "don't bother with an alarm for 7am|ask_to_cancel kind=alarm old_time=7:00",
            "don't bother with setting an alarm for 7am|ask_to_cancel kind=alarm old_time=7:00",
            "nah I'm good I don't need an alarm for 7am|ask_to_cancel kind=alarm old_time=7:00",
            "I said don't set an alarm for 7am|model Negation",
            // As before: these have no alarm of their own to set.
            "no set it for 7am|model",
            "no make it an alarm for 7am|model",
            "I didn't hear my alarm for 6am|model Statement",
            "there was no alarm at 6am|model Statement",
            "my alarm for 6am isn't working|model Statement",
            "won't need an alarm for 6am|ask_to_cancel kind=alarm old_time=6:00",
            "I don't have an alarm for 6am|model",
            "I have an alarm for 6am can you set one for 7am|model",
            // More is asked than the answer or the refusal, so the model may act.
            "do I have an alarm for 6am if not set one|model",
            "I don't need an alarm for 6am, set one for 7am|model",
            "What alarms do I have? Cancel them all.|model",
        ],
    )
    fun `words about one set nothing`(phrase: String, expected: String) = check(phrase, expected)

    /** #3418 on the S21: no time was said, so the patterns found nothing, and the model set an alarm for "I didn't hear my alarm this morning". */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "I didn't hear my alarm this morning|model Statement",
            "my alarm didn't go off|model Statement",
            "my alarm didn't go off this morning|model Statement",
            "hey Jandal my alarm didn't go off|model Statement",
            "oh no my alarm didn't go off|model Statement",
            "my wife's alarm went off|model Statement",
            "my timer went off|model Statement",
            "the alarm went off at 7 this morning|model Statement",
            "my alarm didn't wake me up|model Statement",
            "I slept through my alarm|model Statement",
            "I slept through my alarm again|model Statement",
            "I missed my alarm|model Statement",
            "I hate my alarm|model Statement",
            "my alarm isn't working|model Statement",
            "my timer didn't go off|model Statement",
            "I didn't hear the timer|model Statement",
            "why didn't my alarm go off this morning|model Question",
            "why didn't my alarm go off|model Question",
            "why didn't my alarm wake me up|model Question",
            "why is my alarm so quiet|model Question",
            "what happened to my alarm|model Question",
            "why didn't the timer go off|model Question",
            "I don't want an alarm|ask_to_cancel kind=alarm",
            "I don't need an alarm to wake up|model Negation",
            "I don't need an alarm tomorrow|ask_to_cancel kind=alarm old_day=tomorrow",
            "I don't need any alarms|ask_to_cancel kind=alarm",
            "no need for an alarm|ask_to_cancel kind=alarm",
            "didn't hear the alarm this morning|model Statement",
            "slept through my alarm|model Statement",
            "missed my alarm|model Statement",
            "I can't hear my alarm|model Statement",
            "I couldn't hear my alarm|model Statement",
            "my alarm only vibrated|model Statement",
            "I got up before my alarm|model Statement",
            // Asks whether to cancel it (#3421), or the model may have to stop the one that is meant.
            "I don't need the timer anymore|ask_to_cancel kind=timer",
            "actually I don't need the timer|ask_to_cancel kind=timer",
            "I don't need my alarm tomorrow|ask_to_cancel kind=alarm old_day=tomorrow",
            "I won't need my alarm tomorrow|ask_to_cancel kind=alarm old_day=tomorrow",
            "I don't want that alarm|ask_to_cancel kind=alarm",
            "don't bother with the alarm|ask_to_cancel kind=alarm",
            "don't worry about my alarm|ask_to_cancel kind=alarm",
            "I'm up I don't need the alarm|ask_to_cancel kind=alarm",
            "no alarm tomorrow|model",
            "the alarm is going off|model",
            "the timer is going off|model",
            "my timer's done|model",
            "can't hear my alarm turn it up|model",
            "slept through my alarm call mum|model",
            // More is asked, or it is not clear what is wanted: the model may act.
            "my alarm didn't go off, set one for 7|model",
            "my alarm didn't go off this morning set one for 7|model",
            "my alarm didn't go off this morning so set one for tomorrow|model",
            "my alarm didn't go off and I need one for tomorrow|model",
            "my alarm didn't go off call mum|model",
            "my alarm didn't go off email my boss|model",
            "my alarm didn't go off can you check it|model",
            "I missed my alarm tell Sarah to wait|model",
            "I slept through my alarm wake me up in 10 minutes|model",
            "tell Sarah my alarm didn't go off|model",
            "text mum my alarm didn't go off|model",
            "I hate my alarm turn it off|model",
            "I don't need a timer call mum|model",
            "my alarm won't stop|model",
            "my alarm keeps going off|model",
            "I forgot my alarm|model",
            "I forgot to set an alarm|model",
            "never mind the alarm|model",
            "don't worry about it|model",
            "no more alarms|model",
            "the smoke alarm went off|model",
        ],
    )
    fun `words without a time set nothing either`(phrase: String, expected: String) = check(phrase, expected)

    @Test
    fun `a report that an alarm is off sets nothing`() {
        clocks.forEach { now ->
            val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { now })
            assert(router.route("I turned off my alarm for 6am") is RouteResult.FallThrough)
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Alarm for 6am", "6am alarm please", "I need an alarm for 6am", "can I get an alarm for 6am", "alarm 6am thanks", "I need my alarm for 6am",
            "my alarm for 6am please", "let's set an alarm for 6am", "I'd better set an alarm for 6am", "yes, set an alarm for 6am", "no, set an alarm for 6am",
            "I think I need an alarm for 6am", "Mum needs an alarm for 6am", "alarm for 6am because I have a flight", "I'm going to bed, alarm for 6am",
            "I have work tomorrow I need an alarm for 6am", "any chance of an alarm for 6am", "before I forget, alarm for 6am", "why don't you set an alarm for 6am",
            "I can't be late, alarm for 6am", "I was hoping you could set an alarm for 6am", "an alarm for 6am would be great", "you can set an alarm for 6am",
        ],
    )
    fun `a request still sets an alarm`(phrase: String) = clocks.forEach { now ->
        val result = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { now }).route(phrase)
        assertEquals("set_alarm 6:00", (result as? RouteResult.RegexMatch)?.intent?.let { "${it.intentName} ${it.params["time"]}" }, "$phrase at $now")
    }

    /** #3418, first review: no list holds all the ways to ask, so only what is plainly no request is held back. */
    @ParameterizedTest
    @ValueSource(
        strings = [
            "can you quickly set an alarm for 6am", "can ya set an alarm for 6am", "can you help me set an alarm for 6am", "do you think you could set an alarm for 6am?",
            "do you reckon you could set an alarm for 6am?", "how about we set an alarm for 6am", "shall I set an alarm for 6am", "good night set an alarm for 6am",
            "excuse me set an alarm for 6am", "going to bed set an alarm for 6am", "I should probably set an alarm for 6am", "I think I'll need an alarm for 6am",
            "I'd probably better set an alarm for 6am", "it'd be good to have an alarm for 6am", "all I need is an alarm for 6am", "I need um an alarm for 6am",
            "my husband wants an alarm for 6am", "yeah alarm for 6am is fine", "never mind set an alarm for 6am", "I don't need a timer I need an alarm for 6am",
            "my last alarm didn't go off set an alarm for 6am", "what time is it set an alarm for 6am", "no gym tomorrow alarm for 6am", "don't bother with the timer set an alarm for 6am", "no I want an alarm for 6am",
            "no you set an alarm for 6am", "don't worry set an alarm for 6am", "no I'm good set an alarm for 6am", "couldn't hear my alarm wake me at 6am", "missed my alarm set an alarm for 6am", "I can't hear my alarm set an alarm for 6am", "I've got a flight alarm for 6am",
        ],
    )
    fun `a loose request still sets an alarm`(phrase: String) = `a request still sets an alarm`(phrase)

    @Test
    fun `a thousand characters are read in time`() {
        val words = listOf("no I don't want ", "don't worry about ", "nah I'm good ", "I said don't set ", "there was no 6 and a ", "my 10 minute ", "I didn't hear my 6 ", "no, so, and ")
        for (word in words) for (end in listOf("alarm for 6am", "alarm for 6am isn't", "")) {
            val long = word.repeat(1_000 / word.length) + end
            val start = System.nanoTime()
            AskedForClock.wantsNone(long)
            AskedForClock.frameWithoutTime(long)
            val millis = (System.nanoTime() - start) / 1_000_000
            assertTrue(millis < 500, "$word… $end: $millis ms")
        }
    }

    @Test
    fun `a long end after a report is read in time`() {
        for (word in listOf(" at all", " on time", " this morning", " to go off", " 7 am", " wake me up", " me up off")) {
            val long = "my alarm didn't go off" + word.repeat(500 / word.length) + " x"
            val start = System.nanoTime()
            assertEquals(null, AskedForClock.frameWithoutTime(long))
            assertTrue((System.nanoTime() - start) / 1_000_000 < 500, word)
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "10 minute timer", "a 10 minute timer is fine", "timer for 10 minutes please", "I need the timer for 10 minutes", "how about a 10 minute timer", "the pasta needs a 10 minute timer",
            "I've put the rice on, 10 minute timer please", "chicken's in the oven, 10 minute timer", "I'd love a 10 minute timer", "just 10 minutes on the timer",
            "could do with a 10 minute timer",
        ],
    )
    fun `a request still sets a timer`(phrase: String) = check(phrase, "set_timer duration_seconds=600")

    @ParameterizedTest
    @ValueSource(
        strings = [
            "do I have a smoke alarm", "have I set the house alarm", "did I set the alarm at work", "is my alarm loud enough", "do you have alarms",
            "do I have an alarm for the 15th", "is my phone's alarm on", "do I have any alarms before 7", "is my timer broken", "show me alarms on amazon",
            "did I set an alarm for 6am or 7am", "do I have an egg timer",
        ],
    )
    fun `another question is not answered from the clock table`(phrase: String) = clocks.forEach { now ->
        val result = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { now }).route(phrase)
        assert(result is RouteResult.FallThrough) { "$phrase: $result" }
    }

    /** The sentences that were compared with the version before #3416: what asks for one sets it as before, and what does not sets none. */
    @Test
    fun `the compared sentences`() {
        val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { clocks.first() })
        val lines = checkNotNull(javaClass.classLoader?.getResource("clock_sentences.txt")).readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }
        assert(lines.size > 500)
        val wrong = lines.filter { line ->
            val (expected, phrase) = line.split('|')
            val result = router.route(phrase)
            val intents = when (result) {
                is RouteResult.RegexMatch -> listOf(result.intent.intentName)
                is RouteResult.NeedsSlot -> listOf(result.intent.intentName)
                is RouteResult.Clauses -> result.clauses.mapNotNull { (it.result as? RouteResult.RegexMatch)?.intent?.intentName ?: (it.result as? RouteResult.NeedsSlot)?.intent?.intentName }
                else -> emptyList()
            }
            if (expected == "-") intents.any { it == "set_alarm" || it == "set_timer" } else expected !in intents
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** Without a frame the model may act, so the check of its own call (#3141) has to hold an alarm that nobody asked for. */
    @Test
    fun `the model does not set one for these words either`() {
        val zone = java.time.ZoneId.systemDefault()
        val clock = java.time.Clock.fixed(clocks.first().atZone(zone).toInstant(), zone)
        val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry(), clock = { clocks.first() })
        val set = checkNotNull(javaClass.classLoader?.getResource("clock_sentences.txt")).readText().lines().filter { it.startsWith("-|") }.map { it.drop(2) }.filter { it !in BEFORE }.filter { phrase ->
            val route = router.route(phrase)
            route is RouteResult.FallThrough && route.frame == null && when {
                phrase.contains("timer") -> ClockRequest.decide("set_timer", mapOf("duration_seconds" to "600"), phrase, null, clock)
                else -> ClockRequest.decide("set_alarm", mapOf("time" to "06:00"), phrase, null, clock)
            } is ClockRequest.Decision.Run
        }
        assertEquals(emptyList<String>(), set)
    }

    /** #3418 on the S21: the reply before had "alarm" and "set" in it, so "this morning" was read as another day for an alarm that was set. */
    @Test
    fun `a report after words about an alarm is no answer`() {
        val zone = java.time.ZoneId.systemDefault()
        val clock = java.time.Clock.fixed(LocalDateTime.of(2027, 1, 7, 0, 29).atZone(zone).toInstant(), zone)
        val before = "If you don't want an alarm, there's no need to set one. We'll stick to what you need."
        fun decide(text: String, reply: String) = ClockRequest.decide("set_alarm", mapOf("time" to "07:00"), text, reply, clock)
        for (text in listOf("I didn't hear my alarm this morning", "my alarm didn't go off this morning", "I slept through my alarm today")) {
            assertTrue(decide(text, before) is ClockRequest.Decision.Ask, text)
        }
        assertTrue(decide("no, 7", "I've set an alarm for 8:00 am.") is ClockRequest.Decision.Run)
        assertTrue(decide("my alarm didn't go off this morning, set one for 7", before) is ClockRequest.Decision.Run)
        assertTrue(decide("I usually have my alarm at 7", "What time should I set the alarm for?") is ClockRequest.Decision.Run)
    }

    @Test
    fun `a long message is no question and is read quickly`() {
        val long = "do I have an alarm " + "for the gym and ".repeat(400)
        assertEquals(null, ClockQuestion.read(long, clocks.first()))
        val start = System.nanoTime()
        AskedForClock.wantsNone("I have work, " + "a b c ".repeat(300) + "alarm for 6am")
        assert(System.nanoTime() - start < 2_000_000_000)
    }

    private companion object {
        /** The patterns never set one for these, so they went to the model before #3416 too. */
        val BEFORE = setOf("can you set alarms", "can you set timers", "I turned my alarm off for 6am", "I've got an alarm set for 6am", "I put an alarm on for 6am", "my alarm goes off at 6am")
        val UNSHOWN = setOf("raw_query", "hours", "minutes")
    }
}
