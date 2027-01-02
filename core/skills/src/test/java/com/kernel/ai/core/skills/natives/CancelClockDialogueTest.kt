package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.clock.AlarmRepeatRule
import com.kernel.ai.core.memory.clock.ClockAlarm
import com.kernel.ai.core.memory.clock.ClockRepository
import com.kernel.ai.core.memory.clock.ClockTimer
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.slot.SlotFillResult
import com.kernel.ai.core.datetime.DateTimeDisplaySettings
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import com.kernel.ai.core.skills.slot.SlotFillerManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * #3421: whole dialogues. The sentence goes through the real router, the handler asks about the alarms and timers in a table that can change,
 * the slot manager reads the reply, and what is left in the table is checked. Thursday 7 January 2027, 9:00.
 */
class CancelClockDialogueTest {

    private enum class Reply { CANCELS, SKIPS, KEEPS, ASKS_AGAIN, NEW_REQUEST }

    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.of(2027, 1, 7)
    private val clock = Clock.fixed(today.atTime(9, 0).atZone(zone).toInstant(), zone)
    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private val alarms = mutableListOf<ClockAlarm>()
    private val timers = mutableListOf<ClockTimer>()
    private val skipped = mutableListOf<String>()
    private val repository = mockk<ClockRepository>(relaxed = true) {
        every { observeActiveAlarms() } answers { flowOf(alarms.toList()) }
        every { observeManageableAlarms() } answers { flowOf(alarms.toList()) }
        every { observeUpcomingAlarms() } answers { flowOf(alarms.toList()) }
        every { observeActiveTimers() } answers { flowOf(timers.toList()) }
        coEvery { getAllTimers() } answers { timers.toList() }
        coEvery { cancelAlarm(any()) } answers { alarms.removeAll { it.id == firstArg<String>() } }
        coEvery { cancelAlarms(any()) } answers { alarms.removeAll { it.id in firstArg<Collection<String>>() } }
        coEvery { cancelNextAlarm() } answers { alarms.minByOrNull { it.triggerAtMillis }?.also { alarms.remove(it) } }
        coEvery { skipAlarmOccurrence(any(), any()) } answers {
            val alarm = alarms.firstOrNull { it.id == firstArg<String>() && it.triggerAtMillis == secondArg<Long>() && it.repeatRule !is AlarmRepeatRule.OneOff }
            if (alarm != null) alarms[alarms.indexOf(alarm)] = alarm.copy(triggerAtMillis = alarm.triggerAtMillis + 24 * 3_600_000L).also { skipped += alarm.id }
            alarm != null
        }
        coEvery { cancelTimer(any()) } answers { timers.removeAll { it.id == firstArg<String>() } }
        coEvery { cancelTimers(any()) } answers { timers.removeAll { it.id in firstArg<Collection<String>>() } }
        coEvery { cancelAllTimers() } answers { timers.size.also { timers.clear() } }
    }
    private val handler = NativeIntentHandler(
        context = mockk(relaxed = true), clock = clock, clockRepository = repository, clockAlertController = mockk(relaxed = true), listItemDao = mockk(relaxed = true),
        listNameDao = mockk(relaxed = true), contactAliasRepository = mockk(relaxed = true), importantDateRepository = mockk(relaxed = true),
        calendarBirthdayLookup = mockk(relaxed = true), calendarEventStore = mockk(relaxed = true), memoryRepository = mockk(relaxed = true),
        embeddingEngine = mockk(relaxed = true), cookingConversionService = mockk(relaxed = true), currencyConversionService = mockk(relaxed = true),
        userProfileRepository = mockk(relaxed = true), noteDao = mockk(relaxed = true), noteSmartTitleUseCase = mockk(relaxed = true), listNotificationScheduler = mockk(relaxed = true),
    )
    private val manager = SlotFillerManager(IntentContractRegistry())
    private var now: LocalDateTime = today.atTime(9, 0, 5)

    @BeforeEach
    fun setUp() = JvmDatePatterns.install()

    @AfterEach
    fun tearDown() {
        JvmDatePatterns.restore()
        LockedActionGate.install(locked = { false }, optIn = { false })
    }

    private fun alarm(id: String, hour: Int, minute: Int = 0, label: String? = null, day: LocalDate = today.plusDays(1), rule: AlarmRepeatRule = AlarmRepeatRule.OneOff(day.toEpochDay())) =
        ClockAlarm(id, label, 0L, true, hour, minute, rule, zone.id, day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli(), null)

    private fun timer(id: String, label: String?, minutes: Long, left: Long): ClockTimer {
        val started = clock.millis() - (minutes - left) * 60_000
        return ClockTimer(id, started + minutes * 60_000, label, started, minutes * 60_000, started)
    }

    private fun have(vararg alarm: ClockAlarm) {
        alarms.clear()
        alarms += alarm
    }

    private fun run(vararg timer: ClockTimer) {
        timers.clear()
        timers += timer
    }

    private fun ids() = (alarms.map { it.id } + timers.map { it.id }).toSet()

    private fun isCommand(text: String): Boolean = router.route(text).let { it is RouteResult.RegexMatch || it is RouteResult.NeedsSlot || it is RouteResult.Clauses }

    /** One message as the app takes it: an answer to the open question, or a request. Returns what Jandal says, or null for the model. */
    private fun say(text: String): String? {
        if (manager.pendingRequestFor("c") != null) {
            when (val result = manager.onUserReply("c", text, now = now, isCommand = ::isCommand)) {
                is SlotFillResult.Completed -> return handle(result.intentName, result.params)
                is SlotFillResult.NeedsMore -> return result.request.promptMessage
                is SlotFillResult.Cancelled -> return result.reply
                else -> Unit
            }
        }
        val intent = (router.route(text) as? RouteResult.RegexMatch)?.intent ?: return null
        return handle(intent.intentName, intent.params)
    }

    private fun handle(intent: String, params: Map<String, String>): String? = when (val result = runBlocking { handler.handle(intent, params) }) {
        is SkillResult.SlotQuestion -> result.request.promptMessage.also { manager.startSlotFill("c", result.request) }
        is SkillResult.DirectReply -> result.content
        is SkillResult.Success -> result.content
        else -> null
    }

    private fun isAsked() = manager.pendingRequestFor("c") != null

    /** [id]: what a cancel takes away. Nothing else may be gone after any reply, except by a new request that names it. */
    private fun table(refusal: String, rows: List<String>, setUp: () -> Unit): List<DynamicTest> = rows.map { row ->
        val (expected, reply) = row.split("|", limit = 2).map { it.trim() }
        DynamicTest.dynamicTest("$refusal / $reply") {
            JvmDatePatterns.install()
            manager.dropPendingFor("c")
            setUp()
            skipped.clear()
            val before = ids()
            say(refusal)
            assertTrue(isAsked(), "no question")
            val cancelled = expected.substringAfter(' ', "").split(',').filter { it.isNotEmpty() }.toSet()
            val kind = Reply.valueOf(expected.substringBefore(' '))
            val wasPending = manager.pendingRequestFor("c")
            val said = when (val result = manager.onUserReply("c", reply, now = now, isCommand = ::isCommand)) {
                is SlotFillResult.Completed -> (if (result.params["cancel_skip"] == "true") Reply.SKIPS else Reply.CANCELS).also { handle(result.intentName, result.params) }
                is SlotFillResult.NeedsMore -> Reply.ASKS_AGAIN
                is SlotFillResult.Cancelled -> Reply.KEEPS
                else -> Reply.NEW_REQUEST
            }
            assertEquals(kind, said, "${wasPending?.promptMessage} / $reply")
            if (said == Reply.NEW_REQUEST) say(reply)
            assertEquals(if (said == Reply.SKIPS) cancelled else emptySet<String>(), skipped.toSet(), "what is skipped after: $reply")
            assertEquals(if (said == Reply.SKIPS) before else before - cancelled, ids().filter { it in before }.toSet(), "what is left after: $reply")
        }
    }

    private val six = { have(alarm("six", 6), alarm("gym", 7, label = "Gym")); run() }
    private val two = { have(alarm("six", 6), alarm("gym", 7, label = "Gym")); run() }
    private val three = { have(alarm("six", 6), alarm("gym", 7, 30, label = "Gym"), alarm("work", 8, rule = AlarmRepeatRule.SelectedWeekdays(0b0011111))); run() }
    private val cooking = { have(alarm("six", 6)); run(timer("five", null, 5, 4), timer("pasta", "pasta", 10, 7)) }

    @TestFactory
    fun `replies to shall I cancel it`() = table(
        "I don't need the alarm for 6am",
        listOf(
            "CANCELS six | yes",
            "CANCELS six | um yes",
            "CANCELS six | oh yes please",
            "CANCELS six | yes cancel that",
            "CANCELS six | yes cancel the 6am alarm",
            "CANCELS six | yes please cancel my 6 o'clock alarm",
            "CANCELS six | cancel the 6am one",
            "CANCELS six | yep the 6am one",
            "CANCELS six | yeah go on",
            "CANCELS six | go on then",
            "CANCELS six | oh go on then",
            "CANCELS six | yeah alright",
            "CANCELS six | yeah that'd be great",
            "CANCELS six | yes thanks",
            "CANCELS six | well yeah",
            "CANCELS six | please cancel it",
            "CANCELS six | can you cancel it",
            "CANCELS six | yes you can cancel it",
            "CANCELS six | cancel it for me please",
            "CANCELS six | yeah just cancel it",
            "CANCELS six | yep get rid of it",
            "CANCELS six | turn it off thanks",
            "CANCELS six | yes, turn that off",
            "CANCELS six | Yes. Cancel it.",
            "CANCELS six | yes cancel tomorrow's alarm",
            "CANCELS six | yes i dont need it",
            "CANCELS six | sure go ahead",
            "CANCELS six | yes yes",
            "CANCELS six | okay",
            "CANCELS six | delete it",
            "CANCELS six | yes cancel the six a.m. alarm",
            "CANCELS six | cancel my alarm",
            "CANCELS six | cancel tomorrow morning's alarm",
            "CANCELS six | yes cancel the alarm for 6am",
            "KEEPS | no",
            "KEEPS | nah it's fine",
            "KEEPS | um no",
            "KEEPS | oh no don't",
            "KEEPS | no dont cancel it",
            "KEEPS | no leave it",
            "KEEPS | keep the 6am alarm",
            "KEEPS | leave the alarm on please",
            "KEEPS | actually no",
            "KEEPS | actually keep it",
            "KEEPS | no way",
            "KEEPS | I don't think so",
            "KEEPS | yeah nah",
            "KEEPS | nah leave it on",
            "KEEPS | no thank you",
            "KEEPS | don't cancel the 6am one",
            "KEEPS | no wait I still need it",
            "KEEPS | never mind",
            "ASKS_AGAIN | no cancel it",
            "ASKS_AGAIN | nah cancel it",
            "ASKS_AGAIN | ok thanks",
            "ASKS_AGAIN | thank you",
            "ASKS_AGAIN | okay thank you",
            "ASKS_AGAIN | Okay. Thank you.",
            "ASKS_AGAIN | thanks",
            "ASKS_AGAIN | what",
            "ASKS_AGAIN | hang on",
            "ASKS_AGAIN | the other one",
            "ASKS_AGAIN | maybe",
            "ASKS_AGAIN | I'm not sure",
            "ASKS_AGAIN | I don't need it",
            "ASKS_AGAIN | hmm let me think",
            "ASKS_AGAIN | both",
            "ASKS_AGAIN | why",
            "ASKS_AGAIN | yes 6",
            "ASKS_AGAIN | yes cancel both",
            "ASKS_AGAIN | yes but not today",
            "ASKS_AGAIN | the gym one",
            "KEEPS | yes keep it",
            "KEEPS | yes leave it on",
            "KEEPS | no I'll keep it",
            "KEEPS | sorry no",
            "KEEPS | skip it",
            "KEEPS | ok skip it",
            "ASKS_AGAIN | yes skip it",
            "KEEPS | I'll keep it thanks",
            "CANCELS six | alright go on",
            "CANCELS six | alright yes",
            "CANCELS six | all right cancel it",
            "ASKS_AGAIN | alright",
            "ASKS_AGAIN | alright then",
            "ASKS_AGAIN | sorry",
            "ASKS_AGAIN | sorry what",
            "ASKS_AGAIN | six",
            "NEW_REQUEST | make it 7",
            "NEW_REQUEST | turn it off tomorrow",
            "ASKS_AGAIN | yes don't",
            "ASKS_AGAIN | yes no",
            "NEW_REQUEST | yes cancel the 7am alarm",
            "NEW_REQUEST gym | cancel my 7am alarm",
            "NEW_REQUEST | no, cancel the 7am alarm",
            "NEW_REQUEST gym | yes cancel the gym alarm",
            "ASKS_AGAIN | ok tomorrow",
            "ASKS_AGAIN | yes tomorrow",
            "ASKS_AGAIN | no cancel the 6am alarm",
            "ASKS_AGAIN | cancel that",
            "ASKS_AGAIN | the 7am one",
            "NEW_REQUEST gym | cancel the gym alarm",
            "NEW_REQUEST | set an alarm for 8am",
            "NEW_REQUEST | what's the weather tomorrow",
            "NEW_REQUEST | turn on the torch",
            "NEW_REQUEST | set a timer for 5 minutes",
            "NEW_REQUEST | what alarms do I have",
            "NEW_REQUEST | who won the rugby last night",
            "NEW_REQUEST | yes it was a really great day at the beach",
            "NEW_REQUEST | what time is it",
            "NEW_REQUEST | yes and set one for 7am",
        ), six,
    )

    @TestFactory
    fun `replies to which alarm`() = table(
        "I don't need my alarms",
        listOf(
            "CANCELS gym | the gym one",
            "CANCELS gym | gym",
            "CANCELS gym | cancel the gym one",
            "CANCELS gym | yes the gym one",
            "CANCELS gym | the gym alarm please",
            "CANCELS gym | um the gym one",
            "CANCELS gym | I mean the gym one",
            "CANCELS gym | I don't need the gym one",
            "CANCELS gym | the 7:30 one",
            "CANCELS gym | half past seven",
            "CANCELS gym | seven thirty",
            "CANCELS gym | half seven",
            "CANCELS gym | the 7.30 one",
            "CANCELS gym | 7:30 tomorrow",
            "CANCELS six | cancel the 6am one",
            "CANCELS six | the 6am alarm",
            "CANCELS six | 6",
            "CANCELS six | six am",
            "CANCELS six | six",
            "ASKS_AGAIN | seven",
            "CANCELS work | the eight one",
            "ASKS_AGAIN | nine",
            "ASKS_AGAIN | one",
            "CANCELS six | the six o'clock one thanks",
            "CANCELS six | just the first one",
            "CANCELS six | the first one",
            "CANCELS six | number one",
            "CANCELS gym | number 2",
            "CANCELS gym | the second one in the list",
            "CANCELS six | 6 in the morning",
            "CANCELS gym | the second one",
            "CANCELS gym | the 2nd one",
            "CANCELS work | the last one",
            "CANCELS work | the weekday one",
            "CANCELS work | the 8 o'clock",
            "CANCELS work | turn off the 8am one",
            "CANCELS six,gym,work | all of them",
            "CANCELS six,gym,work | cancel them all",
            "CANCELS six,gym,work | yes all of them please",
            "CANCELS six,gym,work | all three",
            "KEEPS | none",
            "KEEPS | none of them",
            "KEEPS | no leave them",
            "KEEPS | leave them all on",
            "KEEPS | keep them",
            "KEEPS | neither",
            "KEEPS | no thanks",
            "KEEPS | don't cancel any of them",
            "ASKS_AGAIN | yes",
            "ASKS_AGAIN | cancel it",
            "ASKS_AGAIN | both",
            "ASKS_AGAIN | not the gym one",
            "ASKS_AGAIN | keep the gym one",
            "ASKS_AGAIN | leave the gym alarm on",
            "ASKS_AGAIN | all except the gym one",
            "ASKS_AGAIN | the gym one or the 6am one",
            "ASKS_AGAIN | the morning one",
            "ASKS_AGAIN | the afternoon one",
            "ASKS_AGAIN | noon",
            "ASKS_AGAIN | number",
            "ASKS_AGAIN | quarter past seven",
            "ASKS_AGAIN | the 9am one",
            "ASKS_AGAIN | the tennis one",
            "ASKS_AGAIN | tomorrow",
            "ASKS_AGAIN | the gym one at 6am",
            "ASKS_AGAIN | don't cancel the gym one",
            "ASKS_AGAIN | the one for work",
            "ASKS_AGAIN | thank you",
            "ASKS_AGAIN | maybe the gym one",
            "NEW_REQUEST | set an alarm for 6am on Saturday",
            "NEW_REQUEST | change the gym alarm to 8am",
            "NEW_REQUEST | what's the weather",
            "NEW_REQUEST | play some gym music",
            "NEW_REQUEST | turn on the gym alarm",
            "NEW_REQUEST | switch the gym one on",
            "ASKS_AGAIN | change the gym one",
        ), three,
    )

    @TestFactory
    fun `replies to which timer`() = table(
        "I don't need the timers",
        listOf(
            "CANCELS five | the 5 minute one",
            "CANCELS five | 5 minutes",
            "CANCELS five | the five minute timer",
            "CANCELS five | cancel the 5 minute one",
            "CANCELS five | stop the 5 minute timer",
            "CANCELS five | yeah the 5 minute one please",
            "CANCELS five | the first one",
            "CANCELS pasta | the pasta one",
            "CANCELS pasta | pasta",
            "CANCELS pasta | the pasta timer with 7 minutes left",
            "CANCELS pasta | the 10 minute pasta timer",
            "CANCELS pasta | 10 minutes",
            "CANCELS pasta | the last one",
            "CANCELS pasta | yes cancel the pasta timer",
            "CANCELS five,pasta | both",
            "CANCELS five,pasta | both of them",
            "CANCELS five,pasta | cancel both please",
            "CANCELS five,pasta | all of them",
            "KEEPS | neither",
            "KEEPS | keep both",
            "KEEPS | leave them running",
            "KEEPS | no",
            "ASKS_AGAIN | keep the 5 minute one",
            "ASKS_AGAIN | not the 5 minute one",
            "ASKS_AGAIN | leave the 5 minute one",
            "ASKS_AGAIN | leave the 5 minute timer running",
            "ASKS_AGAIN | just not the pasta one",
            "ASKS_AGAIN | wait 5 minutes",
            "ASKS_AGAIN | in 5 minutes",
            "ASKS_AGAIN | the pasta and the 5 minute one",
            "ASKS_AGAIN | 5 more minutes",
            "ASKS_AGAIN | the 5 minute pasta timer",
            "ASKS_AGAIN | the 20 minute one",
            "ASKS_AGAIN | the one with 4 minutes left",
            "ASKS_AGAIN | yes",
            "ASKS_AGAIN | the rice one",
            "NEW_REQUEST | set a timer for 5 minutes",
            "NEW_REQUEST | a 5 minute timer",
            "NEW_REQUEST | timer for 5 minutes",
            "NEW_REQUEST | pause the 5 minute timer",
            "NEW_REQUEST | restart the 5 minute timer",
            "NEW_REQUEST | check the 5 minute timer",
            "NEW_REQUEST | add 5 minutes",
            "NEW_REQUEST | how long is left on the 5 minute timer",
            "NEW_REQUEST | remind me in 5 minutes",
        ), cooking,
    )

    /** Next on Friday the 8th. */
    private val weekday = { have(alarm("work", 6, rule = weekdays), alarm("gym", 7, label = "Gym")); run() }
    private val weekdays = AlarmRepeatRule.SelectedWeekdays(0b0011111)

    private val oneDay = listOf(
        "SKIPS work | just cancel tomorrow's alarm",
        "SKIPS work | just cancel tomorrow's",
        "SKIPS work | cancel tomorrow's alarm",
        "SKIPS work | yes just tomorrow's alarm",
        "SKIPS work | yes cancel tomorrow's one",
        "SKIPS work | yes cancel the one for tomorrow",
        "SKIPS work | yes but only tomorrow",
        "SKIPS work | no just tomorrow",
        "SKIPS work | only tomorrow",
        "SKIPS work | just for tomorrow",
        "SKIPS work | yes just for tomorrow please",
        "SKIPS work | just cancel it for tomorrow",
        "SKIPS work | just skip tomorrow",
        "SKIPS work | cancel tomorrow morning's alarm",
        "SKIPS work | yes cancel Friday's alarm",
        "SKIPS work | cancel the 6am one tomorrow",
        "SKIPS work | turn it off tomorrow",
        "KEEPS | just cancel Monday's",
        "KEEPS | yes cancel the one for Monday",
        "KEEPS | just cancel today's alarm",
        "KEEPS | just this morning's",
        "KEEPS | keep tomorrow's alarm",
        "KEEPS | no",
        "ASKS_AGAIN | tomorrow",
        "ASKS_AGAIN | ok tomorrow",
        "ASKS_AGAIN | just cancel Sunday's",
        "ASKS_AGAIN | yes but not tomorrow",
        "CANCELS work | yes cancel it for all days",
        "CANCELS work | yes for all days",
        "CANCELS work | cancel it for every day",
        "CANCELS work | cancel it completely",
    )

    @TestFactory
    fun `a day never cancels an alarm that repeats`() = table("I don't need the 6am alarm", oneDay + listOf("CANCELS work | yes", "CANCELS work | yes cancel the 6am alarm", "CANCELS work | cancel the weekday one", "ASKS_AGAIN | for all days"), weekday)

    @TestFactory
    fun `only tomorrow is refused, so a yes skips tomorrow`() = table(
        "I don't need my alarm tomorrow",
        oneDay + listOf("SKIPS work | yes", "SKIPS work | yes please", "SKIPS work | yes cancel it", "CANCELS work | no cancel it for all days", "CANCELS work | no, all days", "CANCELS work | for all days") +
            listOf(
                "SKIPS work | skip it", "SKIPS work | ok skip it", "SKIPS work | please skip it", "SKIPS work | yes skip it", "SKIPS work | yes please skip it", "SKIPS work | Yes, skip it.", "SKIPS work | just skip it", "SKIPS work | skip that", "SKIPS work | yeah skip that one", "SKIPS work | skip it please", "SKIPS work | can you skip it", "SKIPS work | yes skip the alarm", "SKIPS work | just skip it for tomorrow", "SKIPS work | yes skip tomorrow",
                "KEEPS | don't skip it", "KEEPS | no don't skip it", "KEEPS | no", "ASKS_AGAIN | no delete it", "ASKS_AGAIN | no, delete it", "ASKS_AGAIN | no cancel it", "ASKS_AGAIN | not just tomorrow", "ASKS_AGAIN | no not just tomorrow", "ASKS_AGAIN | not only tomorrow", "ASKS_AGAIN | skip", "ASKS_AGAIN | no skip it",
            ),
    ) { have(alarm("work", 6, rule = weekdays)); run() }

    @TestFactory
    fun `a day that the app can't skip`() = table(
        "I don't need my alarm on Monday",
        oneDay + listOf("CANCELS work | yes", "CANCELS work | yes cancel it", "ASKS_AGAIN | for all days"),
    ) { have(alarm("work", 6, rule = weekdays)); run() }

    @TestFactory
    fun `a day in a list never cancels the one that repeats`() = table(
        "I don't need my alarms",
        listOf(
            "ASKS_AGAIN | tomorrow's one", "ASKS_AGAIN | cancel tomorrow's alarm", "CANCELS sat | Saturday's one", "CANCELS gym | the 7am one tomorrow", "SKIPS work | the 6am one tomorrow",
            "SKIPS work | just cancel the 6am one tomorrow", "KEEPS | cancel Monday's alarm", "CANCELS work | the weekday one", "CANCELS work | the 6am one", "ASKS_AGAIN | Sunday's one",
        ),
    ) { have(alarm("work", 6, rule = weekdays), alarm("gym", 7), alarm("sat", 9, day = today.plusDays(2))); run() }

    @TestFactory
    fun `tomorrow is refused and two alarms ring then`() = table(
        "I don't need my alarms tomorrow",
        listOf("SKIPS work | the 6am one", "SKIPS work | the first one", "CANCELS gym | the 7am one", "CANCELS gym | skip the gym one", "SKIPS work | skip the 6am one", "SKIPS work | skip the first one", "ASKS_AGAIN | don't skip the gym one", "KEEPS | neither", "ASKS_AGAIN | yes"), weekday,
    )

    @Test
    fun `what is said about an alarm that repeats`() {
        fun at(hour: Int) = JandalDateTimeFormat.formatTime(LocalTime.of(hour, 0), DateTimeDisplaySettings.current())
        val stays = "I can't skip just that day, so I've left it on. It rings every weekday at ${at(6)}."
        weekday()
        say("I don't need the 6am alarm")
        assertEquals("Skipped your ${at(6)} alarm for tomorrow. It's still on every weekday.", say("just cancel tomorrow's alarm"))
        weekday()
        say("I don't need the 6am alarm")
        assertEquals(stays, say("just cancel Monday's alarm"))
        say("I don't need the 6am alarm")
        assertEquals("Cancelled your ${at(6)} alarm for every weekday.", say("yes"))
        have(alarm("work", 6, rule = weekdays))
        assertEquals("You have an alarm for ${at(6)} every weekday. Shall I skip it just for tomorrow?", say("I don't need my alarm tomorrow"))
        assertEquals("Skipped your ${at(6)} alarm for tomorrow. It's still on every weekday.", say("yes"))
        assertEquals("You have an alarm for ${at(6)} every weekday. I can't skip just that day. Shall I cancel it for all days?", say("I don't need my alarm on Tuesday"))
        say("no")
        weekday()
        assertEquals("You have 2 alarms that fit. Which one should I turn off just for tomorrow: ${at(6)} every weekday or ${at(7)} tomorrow (Gym)?", say("I don't need my alarms tomorrow"))
        val both = say("both")!!
        assertEquals(setOf("work"), ids())
        assertTrue("still on for the other days" in both, both)
    }

    @Test
    fun `not just tomorrow asks about all days first`() {
        for (reply in listOf("no, delete it", "not just tomorrow", "no cancel it")) {
            for ((answer, left) in mapOf("yes" to emptySet(), "no" to setOf("work"), "hang on" to setOf("work"), "just tomorrow" to setOf("work"))) {
                have(alarm("work", 6, rule = weekdays))
                skipped.clear()
                say("I don't need my alarm tomorrow")
                val asked = say(reply)!!
                assertTrue(asked.startsWith("Your ") && asked.endsWith(" alarm rings every weekday. Shall I cancel it for all days?"), asked)
                assertEquals(setOf("work"), ids())
                say(answer)
                assertEquals(left, ids(), "$reply / $answer")
                assertEquals(if (answer == "just tomorrow") listOf("work") else emptyList<String>(), skipped)
                manager.dropPendingFor("c")
            }
        }
    }

    @Test
    fun `the list of alarms tells of a ring that is skipped`() {
        have(alarm("work", 6, rule = weekdays))
        assertFalse("skipping" in say("what alarms do I have")!!)
        say("I don't need my alarm tomorrow")
        say("yes skip it")
        assertTrue("every weekday, skipping tomorrow" in say("what alarms do I have")!!, say("what alarms do I have"))
    }

    @Test
    fun `an alarm that changes or can't be skipped stays on`() {
        weekday()
        say("I don't need the 6am alarm")
        alarms[0] = alarms[0].copy(hour = 5)
        assertEquals("That alarm has changed since I asked, so I haven't cancelled it.", say("just cancel tomorrow's"))
        // Snoozed: it rings at another time than the one it is set for, and the app can't skip that.
        have(alarm("work", 6, rule = weekdays).let { it.copy(triggerAtMillis = it.triggerAtMillis + 9 * 60_000) })
        skipped.clear()
        assertTrue("I can't skip just that day" in say("I don't need my alarm tomorrow")!!)
        assertTrue("so I've left it on" in say("just cancel tomorrow's")!!)
        assertEquals(emptyList<String>(), skipped)
        assertEquals(setOf("work"), ids())
    }

    @Test
    fun `no cancel it asks again twice, then says that the alarm is still on`() {
        six()
        say("I don't need the alarm for 6am")
        assertTrue(say("no cancel it")!!.startsWith("Sorry, I didn't catch that. You have an alarm for"))
        assertTrue(say("no cancel it")!!.endsWith("Shall I cancel it?"))
        assertEquals("OK, I haven't cancelled it. Your alarm is still on.", say("no cancel it"))
        assertEquals(setOf("six", "gym"), ids())
        cooking()
        say("I don't need the pasta timer")
        repeat(2) { say("hang on") }
        assertEquals("OK, I haven't cancelled it. Your timer is still running.", say("hang on"))
        say("I don't need the timers")
        repeat(2) { say("not the pasta one") }
        assertEquals("OK, I haven't cancelled anything.", say("not the pasta one"))
        assertEquals(setOf("six", "five", "pasta"), ids())
    }

    @Test
    fun `a clear answer after an unclear one still counts`() {
        six()
        say("don't worry about the 6am alarm")
        say("no cancel it")
        say("yes cancel it")
        assertEquals(setOf("gym"), ids())
        cooking()
        say("I don't need the timers")
        say("keep the 5 minute one")
        say("the pasta one")
        assertEquals(setOf("six", "five"), ids())
    }

    @Test
    fun `all of them names what was cancelled and what was not`() {
        cooking()
        say("I don't need the timers")
        assertEquals("Cancelled your 5 minute timer and your pasta timer.", say("both"))
        three()
        say("I don't need my alarms")
        val six = alarms.first { it.id == "six" }
        alarms.remove(six)
        alarms += six.copy(hour = 5)
        alarms.removeAll { it.id == "gym" }
        val reply = say("all of them")!!
        assertEquals(setOf("six"), ids())
        assertTrue(reply.startsWith("Cancelled your ") && "every weekday" in reply && "Gym" !in reply, reply)
        assertTrue("2 of them have changed or aren't on any more, so I haven't cancelled those." in reply, reply)
    }

    @Test
    fun `all of them cancels only the ones the question named`() {
        have(*(1..7).map { alarm("a$it", it) }.toTypedArray())
        say("I don't need my alarms")
        val reply = say("all of them")!!
        assertEquals(setOf("a6", "a7"), ids())
        assertTrue(reply.endsWith("You still have 2 other alarms on."), reply)
    }

    @Test
    fun `none of all of them is there any more`() {
        cooking()
        say("I don't need the timers")
        timers.clear()
        assertEquals("None of them is running as it was when I asked, so I haven't cancelled anything.", say("both"))
        assertEquals(setOf("six"), ids())
    }

    @Test
    fun `a locked phone names no alarm after all of them`() {
        three()
        LockedActionGate.install(locked = { true }, optIn = { false })
        say("I don't need my alarms")
        assertFalse("Gym" in say("all of them")!!)
        assertEquals(emptySet<String>(), ids())
    }

    @Test
    fun `days and positions that could mean two alarms ask again`() {
        // The 9th is a Saturday and not the second in the list; "the 2nd" is the second.
        have(alarm("fri", 6), alarm("sat", 6, day = today.plusDays(2)), alarm("sun", 9, day = today.plusDays(3)))
        for ((reply, id) in listOf("the Saturday one" to "sat", "Sunday" to "sun", "tomorrow's one" to "fri", "the one on Saturday" to "sat", "Saturday at 6" to "sat", "the 2nd one" to "sat")) {
            val before = ids()
            say("I don't need my alarms")
            say(reply)
            assertEquals(before - id, ids(), reply)
            have(alarm("fri", 6), alarm("sat", 6, day = today.plusDays(2)), alarm("sun", 9, day = today.plusDays(3)))
        }
        say("I don't need my alarms")
        assertTrue("Which one" in say("the 6am one")!!)
        assertEquals(DayOfWeek.THURSDAY, today.dayOfWeek)
        assertEquals(3, alarms.size)
    }

    @Test
    fun `a name that is a command word or a number is still a name`() {
        have(alarm("a", 6, label = "Check the oven"), alarm("b", 7, label = "Walk 2"))
        say("I don't need my alarms")
        say("the check the oven one")
        assertEquals(setOf("b"), ids())
        have(alarm("a", 6, label = "Gym"), alarm("b", 7, label = "Gym"))
        say("I don't need my alarms")
        assertTrue("Which one" in say("the gym one")!!)
        say("the gym one at 7")
        assertEquals(setOf("a"), ids())
    }

    @Test
    fun `typed without apostrophes, and words that are no name`() {
        six()
        for (refusal in listOf("i dont need the alarm for 6am", "dont worry about the 6am alarm", "i wont need my 6am alarm", "I dont want the alarm for 6am", "im on holiday, i dont need my 6am alarm")) {
            assertTrue("Shall I cancel it?" in say(refusal).orEmpty(), refusal)
            say("no")
        }
        cooking()
        assertTrue("Shall I cancel it?" in say("i dont need the pasta timer").orEmpty())
        say("no")
        for (odd in listOf(
            "I don't need this alarm", "I don't need either alarm", "I don't need the last alarm", "I don't need the first alarm", "I don't need the second alarm", "I don't need any of these alarms",
            "I don't need this timer", "I don't need either timer", "I don't need the first timer", "I don't need the last timer", "I don't need any more timers", "don't worry about the first timer",
        )) {
            three()
            run(timer("five", null, 5, 4), timer("pasta", "pasta", 10, 7))
            manager.dropPendingFor("c")
            val reply = say(odd)
            assertFalse(reply.orEmpty().contains(Regex("called|no (?:more|first|last|this|either|second) ")), "$odd: $reply")
            assertEquals(5, ids().size)
        }
    }

    @Test
    fun `a long reply is no answer and costs nothing`() {
        val start = System.nanoTime()
        for (reply in listOf("yes ", "please ", "just the one ", "keep the ", "5 minutes and ", "ok thanks ", "no cancel it ")) {
            for (length in listOf(150, 20_000)) {
                three()
                say("I don't need my alarms")
                manager.onUserReply("c", reply.repeat(length / reply.length) + "but", now = now, isCommand = { false })
                manager.dropPendingFor("c")
                assertEquals(3, ids().size, reply)
            }
        }
        assertTrue(System.nanoTime() - start < 5_000_000_000)
    }
}
