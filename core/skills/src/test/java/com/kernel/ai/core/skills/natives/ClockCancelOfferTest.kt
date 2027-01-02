package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.datetime.DateTimeDisplaySettings
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import com.kernel.ai.core.memory.clock.AlarmRepeatRule
import com.kernel.ai.core.memory.clock.ClockAlarm
import com.kernel.ai.core.memory.clock.ClockRepository
import com.kernel.ai.core.memory.clock.ClockTimer
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** #3421: what Jandal says to a refusal, and what a yes cancels. Through the handler, as the app runs it. Thursday 7 January 2027, 9:00. */
class ClockCancelOfferTest {

    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.of(2027, 1, 7)
    private val tomorrow = today.plusDays(1)
    private val clock = Clock.fixed(today.atTime(9, 0).atZone(zone).toInstant(), zone)
    private val repository = mockk<ClockRepository>(relaxed = true)
    private val handler = NativeIntentHandler(
        context = mockk(relaxed = true), clock = clock, clockRepository = repository, clockAlertController = mockk(relaxed = true), listItemDao = mockk(relaxed = true),
        listNameDao = mockk(relaxed = true), contactAliasRepository = mockk(relaxed = true), importantDateRepository = mockk(relaxed = true),
        calendarBirthdayLookup = mockk(relaxed = true), calendarEventStore = mockk(relaxed = true), memoryRepository = mockk(relaxed = true),
        embeddingEngine = mockk(relaxed = true), cookingConversionService = mockk(relaxed = true), currencyConversionService = mockk(relaxed = true),
        userProfileRepository = mockk(relaxed = true), noteDao = mockk(relaxed = true), noteSmartTitleUseCase = mockk(relaxed = true), listNotificationScheduler = mockk(relaxed = true),
    )

    @BeforeEach
    fun setUp() {
        JvmDatePatterns.install()
        have()
        running()
    }

    @AfterEach
    fun tearDown() {
        JvmDatePatterns.restore()
        LockedActionGate.install(locked = { false }, optIn = { false })
    }

    private fun alarm(hour: Int, minute: Int = 0, label: String? = null, day: LocalDate = tomorrow, rule: AlarmRepeatRule = AlarmRepeatRule.OneOff(day.toEpochDay()), id: String = "$hour:$minute $label $day") =
        ClockAlarm(id, label, 0L, true, hour, minute, rule, zone.id, day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli(), null)

    private fun timer(id: String, label: String?, minutes: Long, left: Long): ClockTimer {
        val started = clock.millis() - (minutes - left) * 60_000
        return ClockTimer(id, started + minutes * 60_000, label, started, minutes * 60_000, started)
    }

    private fun have(vararg alarms: ClockAlarm) = every { repository.observeActiveAlarms() } returns flowOf(alarms.toList())
    private fun running(vararg timers: ClockTimer) = coEvery { repository.getAllTimers() } returns timers.toList()
    private fun at(hour: Int, minute: Int = 0) = JandalDateTimeFormat.formatTime(LocalTime.of(hour, minute), DateTimeDisplaySettings.current())

    private val weekdays = AlarmRepeatRule.SelectedWeekdays(0b0011111)
    private val six = "old_time" to "6:00"

    private fun run(intent: String, params: Map<String, String>) = runBlocking { handler.handle(intent, params) }
    private fun refuse(kind: String, vararg params: Pair<String, String>) = run("ask_to_cancel", mapOf("kind" to kind, *params))
    private fun told(result: SkillResult) = assertInstanceOf(SkillResult.DirectReply::class.java, result).content
    private fun asked(result: SkillResult): PendingSlotRequest = assertInstanceOf(SkillResult.SlotQuestion::class.java, result).request
    private fun asks(vararg params: Pair<String, String>) = asked(refuse("alarm", *params)).promptMessage

    private fun answer(question: PendingSlotRequest, reply: String): SkillResult {
        val manager = com.kernel.ai.core.skills.slot.SlotFillerManager(com.kernel.ai.core.skills.intent.IntentContractRegistry())
        manager.startSlotFill("c", question)
        val done = assertInstanceOf(com.kernel.ai.core.skills.slot.SlotFillResult.Completed::class.java, manager.onUserReply("c", reply, now = today.atTime(9, 0, 5)))
        return run(done.intentName, done.params)
    }

    private fun nothingCancelled() {
        coVerify(exactly = 0) { repository.cancelAlarm(any()) }
        coVerify(exactly = 0) { repository.cancelAlarms(any()) }
        coVerify(exactly = 0) { repository.cancelNextAlarm() }
        coVerify(exactly = 0) { repository.cancelAlarmsByLabel(any()) }
        coVerify(exactly = 0) { repository.cancelTimer(any()) }
        coVerify(exactly = 0) { repository.cancelAllTimers() }
    }

    @Test
    fun `one that matches is named in the question`() {
        have(alarm(6), alarm(7, label = "Gym"))
        assertEquals("You have an alarm for ${at(6)} tomorrow. Shall I cancel it?", asks(six))
        assertEquals("You have an alarm for ${at(7)} tomorrow (Gym). Shall I cancel it?", asks("label" to "gym"))
        have(alarm(6))
        assertEquals("You have an alarm for ${at(6)} tomorrow. Shall I cancel it?", asks())
        nothingCancelled()
    }

    @Test
    fun `an alarm that repeats is named as one`() {
        have(alarm(6, rule = weekdays))
        assertEquals("You have an alarm for ${at(6)} every weekday. Shall I cancel it?", asks(six))
        assertEquals("You have an alarm for ${at(6)} every weekday. Shall I skip it just for tomorrow?", asks(six, "old_day" to "tomorrow"))
        have(alarm(6, label = "Work", rule = AlarmRepeatRule.Daily))
        assertEquals("You have an alarm for ${at(6)} every day (Work). Shall I cancel it?", asks())
    }

    @Test
    fun `none that matches`() {
        assertEquals("OK, there's no alarm for ${at(6)} in Jandal.", told(refuse("alarm", six)))
        assertEquals("OK, you have no alarms on in Jandal.", told(refuse("alarm")))
        have(alarm(7))
        assertEquals("OK, there's no alarm for ${at(6)} in Jandal. You have one for ${at(7)} tomorrow.", told(refuse("alarm", six)))
        assertEquals("OK, there's no alarm for today in Jandal. You have one for ${at(7)} tomorrow.", told(refuse("alarm", "old_day" to "today")))
        nothingCancelled()
    }

    @Test
    fun `yes cancels that one by its id`() {
        have(alarm(6, id = "six"), alarm(7, id = "seven"))
        assertEquals(SkillResult.Success("Cancelled your ${at(6)} alarm."), answer(asked(refuse("alarm", six)), "yes"))
        coVerify(exactly = 1) { repository.cancelAlarm("six") }
        coVerify(exactly = 1) { repository.cancelAlarm(any()) }
        coVerify(exactly = 0) { repository.cancelNextAlarm() }
    }

    @Test
    fun `yes to an alarm that is gone or not the same cancels nothing`() {
        have(alarm(6, id = "six"))
        val question = asked(refuse("alarm", six))
        have(alarm(7, id = "seven"))
        assertEquals("That alarm isn't on any more, so I haven't cancelled anything.", told(answer(question, "yes")))
        for (changed in listOf(alarm(8, id = "six"), alarm(6, id = "six", label = "Flight"), alarm(6, id = "six", rule = weekdays), alarm(6, id = "six", day = tomorrow.plusDays(1)))) {
            have(changed)
            assertEquals("That alarm has changed since I asked, so I haven't cancelled it.", told(answer(question, "yes")))
        }
        have(alarm(6, id = "six").copy(enabled = false))
        assertEquals("That alarm isn't on any more, so I haven't cancelled anything.", told(answer(question, "yes")))
        nothingCancelled()
    }

    @Test
    fun `an answer without a state or an id never falls back to the next alarm`() {
        have(alarm(6, id = "six"))
        running(timer("t", null, 10, 4))
        run("cancel_alarm", mapOf("cancel_id" to "six"))
        run("cancel_alarm", mapOf("cancel_id" to ""))
        run("cancel_alarm", mapOf("cancel_state" to "x"))
        run("cancel_timer", mapOf("cancel_id" to "t"))
        run("cancel_timer", mapOf("cancel_state" to ""))
        nothingCancelled()
    }

    @Test
    fun `several ask which one`() {
        have(alarm(6, id = "six"), alarm(7, label = "Gym", id = "gym"), alarm(8, rule = weekdays))
        val question = asked(refuse("alarm"))
        assertEquals("You have 3 alarms on. Which one should I cancel: ${at(6)} tomorrow, ${at(7)} tomorrow (Gym) or ${at(8)} every weekday?", question.promptMessage)
        assertEquals(SkillResult.Success("Cancelled your ${at(7)} alarm."), answer(question, "the gym one"))
        coVerify(exactly = 1) { repository.cancelAlarm("gym") }
        have(alarm(6), alarm(18), alarm(7))
        assertEquals("You have 2 alarms that fit. Which one should I cancel: ${at(6)} tomorrow or ${at(18)} tomorrow?", asks(six, "old_time_ambiguous" to "true"))
        have(*(1..7).map { alarm(it) }.toTypedArray())
        assertEquals("You have 7 alarms on. These are the next 5. Which one should I cancel: ${at(1)} tomorrow, ${at(2)} tomorrow, ${at(3)} tomorrow, ${at(4)} tomorrow or ${at(5)} tomorrow?", asks())
    }

    @Test
    fun `two that are the same are cancelled one at a time, and the reply says so`() {
        have(alarm(6, id = "a"), alarm(6, id = "b"))
        val question = asked(refuse("alarm", six))
        assertEquals("You have an alarm for ${at(6)} tomorrow. Shall I cancel it?", question.promptMessage)
        assertEquals(SkillResult.Success("Cancelled your ${at(6)} alarm. You have another one for the same time."), answer(question, "yes"))
        coVerify(exactly = 1) { repository.cancelAlarm(any()) }
    }

    @Test
    fun `a timer`() {
        running(timer("t", "pasta", 10, 4))
        val question = asked(refuse("timer", "name" to "pasta"))
        assertEquals("You have a pasta timer with 4 minutes left. Shall I cancel it?", question.promptMessage)
        assertEquals(SkillResult.Success("Cancelled your pasta timer."), answer(question, "yes"))
        coVerify(exactly = 1) { repository.cancelTimer("t") }
        running(timer("t", "egg", 10, 1))
        assertEquals("You have an egg timer with 1 minute left. Shall I cancel it?", asked(refuse("timer")).promptMessage)
        running(timer("t", null, 10, 4))
        assertEquals("You have a timer with 4 minutes left. Shall I cancel it?", asked(refuse("timer")).promptMessage)
    }

    @Test
    fun `several timers, none, and one that is over`() {
        running(timer("t", "pasta", 10, 4), timer("u", null, 30, 20))
        val which = asked(refuse("timer"))
        assertEquals("You have 2 timers running. Which one should I cancel: the pasta timer with 4 minutes left or the 30 minute timer with 20 minutes left?", which.promptMessage)
        assertEquals(SkillResult.Success("Cancelled your 30 minute timer."), answer(which, "the 30 minute one"))
        clearMocks(repository, answers = false)
        assertEquals("OK, there's no egg timer running. Your pasta timer has 4 minutes left and your 30 minute timer has 20 minutes left.", told(refuse("timer", "name" to "egg")))
        val question = asked(refuse("timer", "name" to "pasta"))
        running()
        assertEquals("That timer isn't running any more, so I haven't cancelled anything.", told(answer(question, "yes")))
        running(timer("t", "pasta", 10, 0))
        assertEquals("That timer isn't running any more, so I haven't cancelled anything.", told(answer(question, "yes")))
        running(timer("t", "pasta", 20, 14))
        assertEquals("That timer has changed since I asked, so I haven't cancelled it.", told(answer(question, "yes")))
        running()
        assertEquals("OK, no timers are running.", told(refuse("timer")))
        assertEquals("OK, no timers are running.", told(refuse("timer", "name" to "egg")))
        nothingCancelled()
    }

    @Test
    fun `a locked phone says no names and asks by time`() {
        LockedActionGate.install(locked = { true }, optIn = { false })
        have(alarm(6, label = "Clinic", id = "six"))
        for (question in listOf(asked(refuse("alarm", six)), asked(refuse("alarm", "label" to "clinic")), asked(refuse("alarm", "label" to "gym")))) {
            assertEquals("You have an alarm for ${at(6)} tomorrow. Shall I cancel it?", question.promptMessage)
            assertFalse("Clinic" in question.toString(), question.toString())
        }
        assertEquals(SkillResult.Success("Cancelled your ${at(6)} alarm."), answer(asked(refuse("alarm", six)), "yes"))
        have(alarm(6, label = "Clinic", id = "a"), alarm(7, label = "Gym", id = "b"))
        assertFalse(listOf("Clinic", "Gym").any { it in asked(refuse("alarm")).toString() })
        assertEquals("OK, there's no alarm for ${at(9)} in Jandal. You have 2 alarms on: ${at(6)} tomorrow and ${at(7)} tomorrow.", told(refuse("alarm", "old_time" to "9:00")))
        running(timer("t", "Clinic", 10, 4))
        val timer = asked(refuse("timer", "name" to "gym"))
        assertFalse("Clinic" in timer.toString())
        assertEquals("You have a timer with 4 minutes left. Shall I cancel it?", timer.promptMessage)
        assertEquals(SkillResult.Success("Cancelled your timer."), answer(timer, "yes"))
    }

    @Test
    fun `a question that was asked before the phone was locked is repeated without the name`() {
        have(alarm(6, label = "Clinic"))
        val question = asked(refuse("alarm", six))
        assertEquals("You have an alarm for ${at(6)} tomorrow (Clinic). Shall I cancel it?", question.promptMessage)
        val manager = com.kernel.ai.core.skills.slot.SlotFillerManager(com.kernel.ai.core.skills.intent.IntentContractRegistry())
        manager.startSlotFill("c", question)
        LockedActionGate.install(locked = { true }, optIn = { false })
        val again = manager.onMissedReply("c") as com.kernel.ai.core.skills.slot.SlotFillResult.NeedsMore
        assertEquals("Sorry, I didn't catch that. You have an alarm for ${at(6)} tomorrow. Shall I cancel it?", again.request.promptMessage)
    }
}
