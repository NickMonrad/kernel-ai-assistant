package com.kernel.ai.core.skills.natives

import android.util.Log
import com.kernel.ai.core.datetime.DateTimeDisplaySettings
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import com.kernel.ai.core.memory.clock.AlarmDraft
import com.kernel.ai.core.memory.clock.AlarmRepeatRule
import com.kernel.ai.core.memory.clock.ClockAlarm
import com.kernel.ai.core.memory.clock.ClockRepository
import com.kernel.ai.core.memory.clock.SchedulingResult
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotFillResult
import com.kernel.ai.core.skills.slot.SlotFillerManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** #3326: which alarm moves, to when, and what is said. It is Friday 1 January 2027, 21:00. */
class AlarmMoverTest {

    /** As the user's own locale writes it: "Mon 4 Jan", or "Mon, Jan 4" in the US. */
    private val monday get() = JandalDateTimeFormat.formatWeekdayDayMonth(LocalDate.of(2027, 1, 4), DateTimeDisplaySettings.current())

    private val zone = ZoneId.systemDefault()
    private val now = LocalDateTime.of(2027, 1, 1, 21, 0)
    private val tomorrow = LocalDate.of(2027, 1, 2)
    private val repository = mockk<ClockRepository>()
    private val drafts = mutableListOf<Pair<String, AlarmDraft>>()
    private val setNew = mutableListOf<Map<String, String>>()
    private val mover = AlarmMover(repository, Clock.fixed(now.atZone(zone).toInstant(), zone)) { params ->
        setNew += params
        SkillResult.Success("Alarm set for 8.")
    }

    @BeforeEach
    fun setUp() {
        JvmDatePatterns.install()
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>()) } returns 0
        coEvery { repository.updateAlarm(any(), any()) } answers {
            val draft = secondArg<AlarmDraft>()
            drafts += firstArg<String>() to draft
            val day = (draft.repeatRule as? AlarmRepeatRule.OneOff)?.let { LocalDate.ofEpochDay(it.dateEpochDay) } ?: tomorrow
            SchedulingResult.Success(alarm(firstArg(), draft.hour, draft.minute, draft.label, day, draft.repeatRule))
        }
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
        JvmDatePatterns.restore()
        LockedActionGate.install(locked = { false }, optIn = { false })
    }

    private fun alarm(
        id: String,
        hour: Int,
        minute: Int = 0,
        label: String? = null,
        day: LocalDate = tomorrow,
        rule: AlarmRepeatRule = AlarmRepeatRule.OneOff(day.toEpochDay()),
    ) = ClockAlarm(id, label, 0L, true, hour, minute, rule, zone.id, day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli(), "content://sound/3")

    private fun have(vararg alarms: ClockAlarm) {
        every { repository.observeActiveAlarms() } returns flowOf(alarms.toList())
    }

    private fun move(vararg params: Pair<String, String>): SkillResult = runBlocking { mover.move(mapOf(*params)) }

    private fun text(result: SkillResult): String = when (result) {
        is SkillResult.Success -> result.content
        is SkillResult.DirectReply -> result.content
        is SkillResult.SlotQuestion -> result.request.promptMessage
        else -> result.toString()
    }

    private fun assertNothingChanged() {
        coVerify(exactly = 0) { repository.updateAlarm(any(), any()) }
        coVerify(exactly = 0) { repository.createAlarm(any()) }
        coVerify(exactly = 0) { repository.cancelAlarm(any()) }
        assertTrue(setNew.isEmpty())
    }

    @Test
    fun `issue3393 a name with a part of the day is found as it is stored, or as a name in that part`() {
        have(alarm("a", 18, 0, "Night shift"), alarm("b", 7, 0, "Gym"), alarm("c", 19, 0, "Gym"))
        assertEquals("Moved your 6:00 pm alarm to 5:00 pm.", text(move("label" to "night shift", "time" to "17:00")))
        assertEquals("Moved your 7:00 am alarm to 8:00 am.", text(move("label" to "morning gym", "time" to "08:00")))
    }

    @Test
    fun `the alarm moves, and its name, day and sound stay`() {
        have(alarm("a", 10, 30, "Smoko"), alarm("b", 7))
        val result = move("old_time" to "10:30", "old_time_ambiguous" to "true", "new_bare_time" to "11:00")
        assertEquals("Moved your 10:30 am alarm to 11:00 am.", text(result))
        assertEquals(listOf("a" to AlarmDraft("Smoko", 11, 0, AlarmRepeatRule.OneOff(tomorrow.toEpochDay()), zone.id, "content://sound/3")), drafts)
    }

    @Test
    fun `a repeating alarm keeps its days`() {
        have(alarm("a", 6, 30, rule = AlarmRepeatRule.SelectedWeekdays(0b0011111)))
        assertEquals("Moved your 6:30 am alarm to 7:00 am. It still repeats every weekday.", text(move("new_bare_time" to "07:00")))
        assertEquals(AlarmRepeatRule.SelectedWeekdays(0b0011111), drafts.single().second.repeatRule)
    }

    @Test
    fun `a repeating alarm is not changed for one day`() {
        have(alarm("a", 6, 30, rule = AlarmRepeatRule.Daily))
        val said = "Your 6:30 am alarm repeats every day, and I can't change it for one day only. I haven't changed it."
        assertEquals(said, text(move("time" to "07:00", "day" to "tomorrow")))
        assertEquals(said, text(move("time" to "07:00", "old_day" to "tomorrow")))
        assertNothingChanged()
    }

    @Test
    fun `an alarm that repeats only on that day moves`() {
        have(alarm("a", 6, 30, rule = AlarmRepeatRule.SelectedWeekdays(0b0000001)))
        assertEquals("Moved your 6:30 am alarm to 7:00 am. It still repeats every Monday.", text(move("time" to "07:00", "old_day" to "monday")))
        have(alarm("a", 6, 30, rule = AlarmRepeatRule.SelectedWeekdays(0b0000011)))
        assertTrue("for one day only" in text(move("time" to "07:00", "old_day" to "monday")))
        assertEquals(1, drafts.size)
    }

    @Test
    fun `to 12 always asks, so an alarm at 5 am does not go to midnight`() {
        for (hour in listOf(5, 11, 13, 23)) {
            have(alarm("a", hour))
            assertTrue(move("new_bare_time" to "12:00") is SkillResult.SlotQuestion, "$hour")
        }
        assertNothingChanged()
    }

    @Test
    fun `morning or evening is asked only when the alarm does not tell`() {
        have(alarm("a", 6))
        assertEquals("Moved your 6:00 am alarm to 8:00 am.", text(move("new_bare_time" to "08:00")))
        // 1 pm is nearer to 11 am than 1 am is.
        have(alarm("b", 11))
        val asked = move("new_bare_time" to "01:00")
        assertEquals("Morning or evening?", text(asked))
        assertEquals("Moved your 11:00 am alarm to 1:00 pm.", text(answer(asked, "afternoon")))
        have(alarm("c", 12))
        assertEquals("Moved your 12:00 pm alarm to 1:00 pm.", text(move("new_bare_time" to "01:00")))
    }

    /** The reply goes through the chat's slot filler and runs the request again, as in the app. */
    private fun answer(question: SkillResult, reply: String): SkillResult {
        val filler = SlotFillerManager(IntentContractRegistry())
        filler.startSlotFill("c", (question as SkillResult.SlotQuestion).request)
        val filled = filler.onUserReply("c", reply, now = now)
        assertTrue(filled is SlotFillResult.Completed, "$filled")
        filled as SlotFillResult.Completed
        assertEquals("change_alarm", filled.intentName)
        return runBlocking { mover.move(filled.params) }
    }

    @Test
    fun `a missing time is asked, and the answer is read with the alarm in mind`() {
        have(alarm("a", 6), alarm("b", 9))
        val asked = move("old_time" to "06:00")
        assertEquals("What time should I move your 6:00 am alarm to?", text(asked))
        assertEquals("Moved your 6:00 am alarm to 7:30 am.", text(answer(asked, "half past seven")))
        assertEquals("Moved your 6:00 am alarm to 9:00 pm.", text(answer(asked, "9 p m")))
    }

    @Test
    fun `an answer that is no time asks again about the change`() {
        have(alarm("a", 6))
        val filler = SlotFillerManager(IntentContractRegistry())
        filler.startSlotFill("c", (move() as SkillResult.SlotQuestion).request)
        val again = filler.onUserReply("c", "20 percent", now = now)
        assertTrue(again is SlotFillResult.InvalidSlot, "$again")
        assertEquals("Sorry, I didn't catch that. What time should I move it to?", filler.pendingRequestFor("c")?.promptMessage)
        assertTrue(filler.onUserReply("c", "never mind", now = now) is SlotFillResult.Cancelled)
        assertNothingChanged()
    }

    private val several = arrayOf(alarm("a", 6, 30), alarm("b", 7, 0, "Gym"), alarm("c", 19, 0, day = LocalDate.of(2027, 1, 4)))

    @Test
    fun `several alarms ask which one`() {
        have(*several)
        val asked = move("time" to "08:00")
        assertEquals("You have 3 alarms that fit. Which one should I change: 6:30 am tomorrow, 7:00 am tomorrow (Gym) or 7:00 pm on $monday?", text(asked))
        assertNothingChanged()
        for ((reply, id) in mapOf("the gym one" to "b", "gym" to "b", "half past six" to "a", "the 7am one" to "b", "the 7 pm alarm" to "c", "monday" to "c", "the second one" to "b", "the last one" to "c")) {
            drafts.clear()
            answer(asked, reply)
            assertEquals(listOf(id), drafts.map { it.first }, reply)
        }
    }

    @Test
    fun `an unclear answer asks once more and then changes nothing`() {
        have(*several)
        val filler = SlotFillerManager(IntentContractRegistry())
        filler.startSlotFill("c", (move("time" to "08:00") as SkillResult.SlotQuestion).request)
        assertTrue(filler.onUserReply("c", "both", now = now) is SlotFillResult.NeedsMore)
        assertEquals("OK, I haven't changed any alarm.", (filler.onUserReply("c", "the 7 one", now = now) as SlotFillResult.Cancelled).reply)
        filler.startSlotFill("c", (move("time" to "08:00") as SkillResult.SlotQuestion).request)
        assertTrue(filler.onUserReply("c", "what's the weather in Taupo", now = now) is SlotFillResult.Abandoned)
        assertNothingChanged()
    }

    @Test
    fun `a locked phone does not say the names`() {
        have(*several)
        LockedActionGate.install(locked = { true }, optIn = { false })
        assertFalse("Gym" in text(move("time" to "08:00")))
    }

    @Test
    fun `a bare hour fits the morning and the evening`() {
        have(alarm("a", 7), alarm("b", 19))
        assertTrue(move("old_time" to "07:00", "old_time_ambiguous" to "true", "time" to "08:00") is SkillResult.SlotQuestion)
        assertEquals("Moved your 7:00 pm alarm to 8:00 pm.", text(move("old_time" to "19:00", "new_bare_time" to "08:00")))
    }

    @Test
    fun `an alarm is found by its name or day`() {
        have(alarm("a", 6, label = "Wake-up"), alarm("b", 7, 0, "Gym class"), alarm("c", 9, 0, day = LocalDate.of(2027, 1, 4)), alarm("d", 5, rule = AlarmRepeatRule.SelectedWeekdays(0b1100000)))
        for ((by, id) in mapOf(("label" to "gym") to "b", ("label" to "wake up") to "a", ("label" to "weekend") to "d", ("old_day" to "monday") to "c", ("next" to "true") to "d")) {
            drafts.clear()
            move(by, "time" to "10:00")
            assertEquals(listOf(id), drafts.map { it.first }, "$by")
        }
    }

    @Test
    fun `that alarm is the last one that was set or moved`() {
        have(*several)
        assertTrue(move("last" to "true", "time" to "08:00") is SkillResult.SlotQuestion)
        mover.noteSet("b")
        assertEquals("Moved your 7:00 am alarm to 8:00 am.", text(move("last" to "true", "new_bare_time" to "08:00")))
    }

    @Test
    fun `that alarm, when it has rung or was cancelled, is not another alarm`() {
        mover.noteSet("b")
        have(alarm("a", 6, 30))
        assertEquals("That alarm isn't on any more, so I haven't changed anything.", text(move("last" to "true", "time" to "08:00")))
        have()
        assertEquals("That alarm isn't on any more, so I haven't changed anything.", text(move("last" to "true", "time" to "08:00")))
        assertNothingChanged()
    }

    @Test
    fun `no alarm fits, so nothing is added`() {
        have(alarm("a", 7))
        assertEquals("You have no alarm on at 6:00 am, so I haven't changed anything.", text(move("old_time" to "6:00", "time" to "08:00")))
        assertEquals("You have no alarm on at 6:00 am or 6:00 pm, so I haven't changed anything.", text(move("old_time" to "06:00", "old_time_ambiguous" to "true", "time" to "08:00")))
        assertEquals("You have no alarm on like that, so I haven't changed anything.", text(move("label" to "gym", "time" to "08:00")))
        have(alarm("a", 7).copy(enabled = false))
        assertEquals("You have no alarms on, so I haven't changed anything.", text(move("time" to "08:00")))
        assertNothingChanged()
    }

    @Test
    fun `the same request again says that it is done`() {
        have(alarm("a", 6))
        move("old_time" to "6:00", "time" to "08:00")
        have(alarm("a", 8))
        assertEquals("I've already moved your 6:00 am alarm to 8:00 am.", text(move("old_time" to "6:00", "time" to "08:00")))
        assertEquals(1, drafts.size)
    }

    @Test
    fun `cancel and set moves the alarm, and sets one when there is none to cancel`() {
        have(alarm("a", 6, label = "Work"))
        assertEquals("Moved your 6:00 am alarm to 8:00 am.", text(move("old_time" to "6:00", "new_bare_time" to "08:00", "replace" to "true")))
        assertTrue(setNew.isEmpty())
        have()
        assertEquals("You have no alarm on at 6:00 am, so there was nothing to cancel. Alarm set for 8.", text(move("old_time" to "6:00", "time" to "08:00", "day" to "tomorrow", "replace" to "true")))
        assertEquals(listOf(mapOf("time" to "08:00", "day" to "tomorrow")), setNew)
        val asked = move("old_time" to "6:00", "new_bare_time" to "08:00", "replace" to "true") as SkillResult.SlotQuestion
        assertEquals("set_alarm", asked.request.intentName)
        assertEquals("You have no alarm on at 6:00 am, so there's nothing to cancel. For the new one: morning or evening?", asked.request.promptMessage)
    }

    @Test
    fun `when the alarm can't move, it stays and the reply says so`() {
        have(alarm("a", 6))
        fun failing(result: SchedulingResult<ClockAlarm>): String {
            coEvery { repository.updateAlarm(any(), any()) } returns result
            return text(move("time" to "08:00"))
        }
        assertEquals("I couldn't move your 6:00 am alarm. It's still set for 6:00 am.", failing(SchedulingResult.SchedulingFailed("no")))
        assertEquals("I couldn't move your 6:00 am alarm. It's still set for 6:00 am.", failing(SchedulingResult.ExactAlarmBlocked))
        assertTrue("It's still set for 6:00 am" in failing(SchedulingResult.NotificationBlocked))
        assertTrue("it may not ring now" in failing(SchedulingResult.SchedulingFailed("x could not be restored. y")))
        coVerify(exactly = 0) { repository.cancelAlarm(any()) }
    }

    @Test
    fun `the day changes only when it was said or the time has passed`() {
        have(alarm("a", 23, day = now.toLocalDate()))
        // 8 pm today has passed at 9 pm.
        assertEquals("Moved your 11:00 pm alarm to 8:00 pm tomorrow.", text(move("new_bare_time" to "08:00")))
        assertEquals("Moved your 11:00 pm alarm to 11:00 pm on $monday.", text(move("day" to "monday")))
        drafts.clear()
        assertEquals("8:00 pm tonight has passed, so I haven't changed your 11:00 pm alarm.", text(move("time" to "20:00", "day" to "today", "day_cue" to "tonight")))
        assertEquals("Your alarm is already set for 11:00 pm today.", text(move("time" to "23:00")))
        assertTrue(drafts.isEmpty())
    }

    @Test
    fun `an unreadable time or day changes nothing`() {
        have(alarm("a", 6))
        assertTrue("so I haven't changed any alarm" in text(move("time" to "soonish")))
        assertTrue("so I haven't changed any alarm" in text(move("time" to "08:00", "day" to "someday")))
        assertNothingChanged()
    }
}
