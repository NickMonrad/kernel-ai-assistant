package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.datetime.DateTimeDisplaySettings
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import com.kernel.ai.core.memory.clock.AlarmRepeatRule
import com.kernel.ai.core.memory.clock.ClockAlarm
import com.kernel.ai.core.memory.clock.ClockRepository
import com.kernel.ai.core.memory.clock.ClockTimer
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.LockedActionGate
import io.mockk.coEvery
import io.mockk.confirmVerified
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** #2658, #3195: what is said about the alarms and timers that are set. Thursday 7 January 2027, 9:00, and the times about midnight. */
class ClockAnswersTest {

    private val zone = ZoneId.systemDefault()
    private val repository = mockk<ClockRepository>()
    private val today = LocalDate.of(2027, 1, 7)
    private val tomorrow = today.plusDays(1)
    private var now = today.atTime(9, 0)

    @BeforeEach
    fun setUp() = JvmDatePatterns.install()

    @AfterEach
    fun tearDown() {
        JvmDatePatterns.restore()
        LockedActionGate.install(locked = { false }, optIn = { false })
    }

    private fun answers(): ClockAnswers {
        val clock = Clock.fixed(now.atZone(zone).toInstant(), zone)
        return ClockAnswers(repository, clock, AlarmMover(repository, clock) { error("sets an alarm") })
    }

    private fun millis(at: LocalDateTime) = at.atZone(zone).toInstant().toEpochMilli()

    private fun alarm(hour: Int, minute: Int = 0, label: String? = null, day: LocalDate = tomorrow, rule: AlarmRepeatRule = AlarmRepeatRule.OneOff(day.toEpochDay()), rings: LocalDateTime = day.atTime(hour, minute)) =
        ClockAlarm("$hour:$minute $label $day", label, 0L, true, hour, minute, rule, zone.id, millis(rings), null)

    private fun have(vararg alarms: ClockAlarm) {
        every { repository.observeActiveAlarms() } returns flowOf(alarms.toList())
    }

    private fun alarms(vararg params: Pair<String, String>): String = runBlocking { answers().alarms(mapOf(*params)) }.content

    private val yesNo = "ask" to "yes_no"
    private val six = "old_time" to "6:00"

    /** As the locale and the 12/24 h setting of the machine write it. */
    private fun at(hour: Int, minute: Int = 0) = JandalDateTimeFormat.formatTime(LocalTime.of(hour, minute), DateTimeDisplaySettings.current())

    @Test
    fun `no alarms is said of Jandal only`() {
        have()
        assertEquals("You have no alarms on in Jandal.", alarms())
        assertEquals("You have no alarms on in Jandal.", alarms("next" to "true"))
        assertEquals("No, you have no alarms on in Jandal.", alarms(yesNo, six))
    }

    @Test
    fun `the alarms are read in the order they ring, with day and name`() {
        have(alarm(7, label = "Gym"), alarm(22, day = today), alarm(6, 30, day = today.plusDays(4)))
        assertEquals("You have 3 alarms on: ${at(22)} today, ${at(7)} tomorrow (Gym) and ${at(6, 30)} on Monday.", alarms())
        assertEquals("Yes, you have 3 alarms on: ${at(22)} today, ${at(7)} tomorrow (Gym) and ${at(6, 30)} on Monday.", alarms(yesNo))
        assertEquals("Your next alarm is at ${at(22)} today.", alarms("next" to "true"))
        have(alarm(7, label = "Gym"))
        assertEquals("You have one alarm on: ${at(7)} tomorrow (Gym).", alarms())
    }

    @Test
    fun `five are read, then how many more`() {
        have(*(1..8).map { alarm(it) }.toTypedArray())
        assertEquals("You have 8 alarms on: ${(1..5).joinToString { "${at(it)} tomorrow" }} and 3 more.", alarms())
    }

    @Test
    fun `a yes or no comes first`() {
        have(alarm(7))
        assertEquals("No, there's no alarm for ${at(6)} in Jandal. You have one for ${at(7)} tomorrow.", alarms(yesNo, six))
        // It has no name, so it can be the one for the gym.
        assertEquals("There's no alarm called gym in Jandal. You have one for ${at(7)} tomorrow.", alarms(yesNo, "label" to "gym"))
        assertEquals("No, there's no alarm for Monday in Jandal. You have one for ${at(7)} tomorrow.", alarms(yesNo, "old_day" to "monday"))
        have(alarm(6, label = "Gym"), alarm(7))
        assertEquals("Yes, you have one for ${at(6)} tomorrow (Gym).", alarms(yesNo, six))
        assertEquals("You have one for ${at(6)} tomorrow (Gym).", alarms("label" to "gym"))
        assertEquals("Yes, you have one for ${at(6)} (Gym) tomorrow.", alarms(yesNo, six, "old_day" to "tomorrow"))
    }

    @Test
    fun `a bare hour is either half of the day`() {
        have(alarm(18, day = today))
        assertEquals("Yes, you have one for ${at(18)} today.", alarms(yesNo, "old_time" to "06:00", "old_time_ambiguous" to "true"))
        assertEquals("No, there's no alarm for ${at(7)} or ${at(19)} in Jandal. You have one for ${at(18)} today.", alarms(yesNo, "old_time" to "07:00", "old_time_ambiguous" to "true"))
    }

    @Test
    fun `a day is said once, and an alarm that repeats counts on its days`() {
        val weekdays = AlarmRepeatRule.SelectedWeekdays(0b0011111)
        have(alarm(6, rule = weekdays), alarm(8, label = "Gym"))
        assertEquals("You have 2 alarms tomorrow: ${at(6)} and ${at(8)} (Gym).", alarms("old_day" to "tomorrow"))
        assertEquals("You have one alarm on Monday: ${at(6)}.", alarms("old_day" to "monday"))
        assertEquals("You have 2 alarms on: ${at(6)} every weekday and ${at(8)} tomorrow (Gym).", alarms())
        assertEquals("Your next alarm is at ${at(6)} tomorrow.", alarms("next" to "true"))
        // Today's ring is over at 9.
        assertEquals("No, there's no alarm for today in Jandal. You have 2 alarms on: ${at(6)} every weekday and ${at(8)} tomorrow (Gym).", alarms(yesNo, "old_day" to "today"))
    }

    @Test
    fun `a snoozed alarm is read with the time it rings`() {
        have(alarm(8, 55, day = today, rule = AlarmRepeatRule.Daily, rings = today.atTime(9, 5)))
        assertEquals("You have one alarm on: ${at(9, 5)} today.", alarms())
        assertEquals("Your next alarm is at ${at(9, 5)} today.", alarms("next" to "true"))
    }

    @Test
    fun `today and tomorrow turn at midnight`() {
        now = today.atTime(23, 59)
        have(alarm(4, 30))
        assertEquals("You have one alarm on: ${at(4, 30)} tomorrow.", alarms())
        now = tomorrow.atTime(4, 7)
        assertEquals("You have one alarm on: ${at(4, 30)} today.", alarms())
    }

    @Test
    fun `a locked phone does not say the names`() {
        LockedActionGate.install(locked = { true }, optIn = { false })
        have(alarm(7, label = "Gym"))
        assertEquals("You have one alarm on: ${at(7)} tomorrow.", alarms())
    }

    @Test
    fun `a locked phone ignores a name in the question`() {
        LockedActionGate.install(locked = { true }, optIn = { false })
        have(alarm(7, label = "Gym"))
        for (name in listOf("gym", "work")) assertEquals("You have one alarm on: ${at(7)} tomorrow.", alarms(yesNo, "label" to name))
        assertEquals("You have one alarm tomorrow: ${at(7)}.", alarms(yesNo, "label" to "work", "old_day" to "tomorrow"))
    }

    @Test
    fun `a name that no alarm has is a no when all have one`() {
        have(alarm(7, label = "Gym"))
        assertEquals("No, there's no alarm called flight for tomorrow in Jandal. You have one for ${at(7)} tomorrow (Gym).", alarms(yesNo, "label" to "flight", "old_day" to "tomorrow"))
        have(alarm(4, label = "Flight"))
        assertEquals("Yes, you have one for ${at(4)} (Flight) tomorrow.", alarms(yesNo, "label" to "flight", "old_day" to "tomorrow"))
    }

    @Test
    fun `in the morning is the next morning`() {
        val morning = arrayOf(yesNo, "old_day_part" to "morning", "next_part" to "true")
        // Friday evening, and the alarm for weekdays rings on Monday.
        now = tomorrow.atTime(22, 0)
        have(alarm(6, day = today.plusDays(4), rule = AlarmRepeatRule.SelectedWeekdays(0b0011111)))
        assertEquals("No, there's no alarm for the morning in Jandal. You have one for ${at(6)} every weekday.", alarms(*morning))
        assertEquals("Yes, you have one alarm on: ${at(6)} every weekday.", alarms(yesNo, "old_day_part" to "morning"))
        now = today.atTime(22, 0)
        have(alarm(6, rule = AlarmRepeatRule.SelectedWeekdays(0b0011111)))
        assertEquals("Yes, you have one alarm on: ${at(6)} tomorrow.", alarms(*morning))
        now = tomorrow.atTime(0, 30)
        assertEquals("Yes, you have one alarm today: ${at(6)}.", alarms(*morning))
    }

    @Test
    fun `the weekend is its two days`() {
        have(alarm(6), alarm(8, day = today.plusDays(2)), alarm(9, day = today.plusDays(3)))
        assertEquals("Yes, you have 2 alarms on: ${at(8)} on Saturday and ${at(9)} on Sunday.", alarms(yesNo, "old_day" to "weekend"))
        have(alarm(6))
        assertEquals("No, there's no alarm for the weekend in Jandal. You have one for ${at(6)} tomorrow.", alarms(yesNo, "old_day" to "weekend"))
    }

    @Test
    fun `just after midnight tomorrow can be the day that has just begun`() {
        now = today.atTime(0, 30)
        have(alarm(6, day = today))
        assertEquals("Yes, you have one alarm on: ${at(6)} today.", alarms(yesNo, "old_day" to "tomorrow"))
        // Said at 00:20 on Thursday, "tomorrow" would be taken for Thursday morning.
        now = today.atTime(0, 20)
        have(alarm(6, day = tomorrow))
        assertEquals("Yes, you have one alarm on: ${at(6)} on Friday.", alarms(yesNo, "old_day" to "tomorrow"))
        assertEquals("Yes, you have one for ${at(6)} on Friday.", alarms(yesNo, "old_time" to "6:00", "old_day" to "tomorrow"))
        have(alarm(6, day = today), alarm(7, day = tomorrow))
        assertEquals("Yes, you have 2 alarms on: ${at(6)} today and ${at(7)} on Friday.", alarms(yesNo, "old_day" to "tomorrow"))
        have(alarm(6, day = today))
        now = today.atTime(4, 7)
        assertEquals("No, there's no alarm for tomorrow in Jandal. You have one for ${at(6)} today.", alarms(yesNo, "old_day" to "tomorrow"))
    }

    @Test
    fun `a snoozed alarm is found by both of its times`() {
        have(alarm(8, 55, day = today, rings = today.atTime(9, 5)))
        for (time in listOf("9:05", "8:55")) assertEquals("Yes, you have one for ${at(9, 5)} today.", alarms(yesNo, "old_time" to time))
    }

    @Test
    fun `what was asked is said back`() {
        have(alarm(7, label = "Gym"))
        assertEquals("No, there's no alarm for ${at(6)} tomorrow in Jandal. You have one for ${at(7)} tomorrow (Gym).", alarms(yesNo, six, "old_day" to "tomorrow"))
        assertEquals("No, there's no alarm for this morning in Jandal. You have one for ${at(7)} tomorrow (Gym).", alarms(yesNo, "old_day" to "today", "old_day_part" to "morning"))
    }

    @Test
    fun `reading changes nothing`() {
        have(alarm(7))
        alarms(yesNo, six)
        verify { repository.observeActiveAlarms() }
        confirmVerified(repository)
    }

    // ---- Timers ---------------------------------------------------------------------------------------------------------

    private fun timer(minutes: Int, leftSeconds: Int, label: String? = null) =
        ClockTimer(id = "$minutes$label", label = label, durationMs = minutes * 60_000L, triggerAtMillis = millis(now) + leftSeconds * 1000L, startedAtMillis = millis(now) + leftSeconds * 1000L - minutes * 60_000L, createdAtMillis = 0L)

    private fun run(vararg timers: ClockTimer) {
        coEvery { repository.getAllTimers() } returns timers.toList()
    }

    private fun timers(vararg params: Pair<String, String>): String? = runBlocking { (answers().timers(mapOf(*params)) as SkillResult.DirectReply?)?.content }

    @Test
    fun `is it running, is it done`() {
        run(timer(10, 270))
        assertEquals("Yes, your timer has 4 minutes 30 seconds left.", timers(yesNo))
        assertEquals("Not yet, your timer has 4 minutes 30 seconds left.", timers("ask" to "done"))
        // A timer without a name can be the one for the eggs. The older reply says how long.
        assertEquals("Yes, your timer has 4 minutes 30 seconds left.", timers(yesNo, "name" to "egg"))
        assertNull(timers("name" to "egg"))
        assertNull(timers())
        assertEquals("No, there's no 5 minute timer running. Your timer has 4 minutes 30 seconds left.", timers(yesNo, "duration_seconds" to "300"))
    }

    @Test
    fun `several timers are told apart`() {
        run(timer(10, 61, "Egg"), timer(20, 600), timer(90, 3600, "Roast timer"))
        assertEquals("Your Egg timer has 1 minute 1 second left.", timers("name" to "egg"))
        assertEquals("Yes, your 20 minute timer has 10 minutes left.", timers(yesNo, "duration_seconds" to "1200"))
        assertEquals("Your Egg timer has 1 minute 1 second left, your 20 minute timer has 10 minutes left and your Roast timer has 1 hour left.", timers())
        assertEquals(
            "There's no pasta timer running. Your Egg timer has 1 minute 1 second left, your 20 minute timer has 10 minutes left and your Roast timer has 1 hour left.",
            timers(yesNo, "name" to "pasta"),
        )
    }

    @Test
    fun `no timers is left to the older reply`() {
        run()
        assertNull(timers(yesNo))
        coVerify(exactly = 1) { repository.getAllTimers() }
        confirmVerified(repository)
    }
}
