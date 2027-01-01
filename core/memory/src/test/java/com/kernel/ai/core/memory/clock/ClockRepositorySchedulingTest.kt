package com.kernel.ai.core.memory.clock

import com.kernel.ai.core.memory.dao.ScheduledAlarmDao
import com.kernel.ai.core.memory.dao.StopwatchDao
import com.kernel.ai.core.memory.dao.WorldClockDao
import com.kernel.ai.core.memory.entity.ScheduledAlarmEntity
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.junit5.MockKExtension
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifySequence
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.time.ZoneId

@ExtendWith(MockKExtension::class)
class ClockRepositorySchedulingTest {
    private val scheduledAlarmDao = mockk<ScheduledAlarmDao>()
    private val scheduler = mockk<ClockScheduler>(relaxed = true)
    private val stopwatchDao = mockk<StopwatchDao>()
    private val worldClockDao = mockk<WorldClockDao>()
    private val clockSoundPreferences = mockk<ClockSoundPreferences>()
    private val clockAlertPreferences = mockk<ClockAlertPreferences>()
    private lateinit var repository: ClockRepositoryImpl

    @BeforeEach
    fun setUp() {
        repository = ClockRepositoryImpl(
            scheduledAlarmDao,
            worldClockDao,
            stopwatchDao,
            scheduler,
            clockSoundPreferences,
            clockAlertPreferences,
        )
        every { scheduler.getPlatformState() } returns ClockPlatformState(
            canScheduleExactAlarms = true,
            notificationsEnabled = true,
            canUseFullScreenIntent = false,
        )
        every { clockSoundPreferences.soundConfig } returns flowOf(ClockSoundConfig())
        every { clockAlertPreferences.alertConfig } returns flowOf(ClockAlertConfig())
    }

    @Test
    fun `alarm scheduling falls back when exact alarm access is denied`() = runTest {
        every { scheduler.getPlatformState() } returns ClockPlatformState(
            canScheduleExactAlarms = false,
            notificationsEnabled = true,
            canUseFullScreenIntent = false,
        )
        every { scheduler.schedule(any()) } returns SchedulingResult.Success(Unit)
        coEvery { scheduledAlarmDao.insert(any()) } just Runs

        val result = repository.createAlarm(
            AlarmDraft(
                label = "Fallback",
                hour = 8,
                minute = 0,
                repeatRule = AlarmRepeatRule.Daily,
                timeZoneId = ZoneId.systemDefault().id,
            ),
        )

        assertTrue(result is SchedulingResult.Success)
        assertTrue(SchedulingWarning.EXACT_ALARM_UNAVAILABLE in (result as SchedulingResult.Success).warnings)
        verify { scheduler.schedule(any()) }
        coVerify { scheduledAlarmDao.insert(any()) }
    }

    @Test
    fun `timer scheduling reports EXACT_ALARM_UNAVAILABLE when exact alarm access is denied (#1990)`() = runTest {
        every { scheduler.getPlatformState() } returns ClockPlatformState(
            canScheduleExactAlarms = false,
            notificationsEnabled = true,
            canUseFullScreenIntent = false,
        )
        every { scheduler.schedule(any()) } returns SchedulingResult.Success(Unit)
        coEvery { scheduledAlarmDao.insert(any()) } just Runs

        val result = repository.scheduleTimer(durationMs = 30_000L, label = "Tea")

        assertTrue(result is SchedulingResult.Success)
        assertTrue(SchedulingWarning.EXACT_ALARM_UNAVAILABLE in (result as SchedulingResult.Success).warnings)
    }

    @Test
    fun `timer scheduling reports no exact-alarm warning when exact alarms are granted (#1990)`() = runTest {
        every { scheduler.schedule(any()) } returns SchedulingResult.Success(Unit)
        coEvery { scheduledAlarmDao.insert(any()) } just Runs

        val result = repository.scheduleTimer(durationMs = 30_000L, label = "Tea")

        assertTrue(result is SchedulingResult.Success)
        assertFalse(SchedulingWarning.EXACT_ALARM_UNAVAILABLE in (result as SchedulingResult.Success).warnings)
    }


    // ── Full event-set rollback ────────────────────────────────────────

    @Test
    fun `pre alarm failure cancels primary and skips DB insert`() = runTest {
        val scheduledEvents = mutableListOf<ClockScheduledEvent>()
        every { scheduler.schedule(any()) } answers {
            scheduledEvents += args[0] as ClockScheduledEvent
            if (scheduledEvents.size == 1) {
                SchedulingResult.Success(Unit)
            } else {
                SchedulingResult.SchedulingFailed("pre-alarm unavailable")
            }
        }

        coEvery { scheduledAlarmDao.insert(any()) } just Runs
        val draft = AlarmDraft(
            label = "RollbackPre",
            hour = 8,
            minute = 0,
            repeatRule = AlarmRepeatRule.Daily,
            timeZoneId = ZoneId.systemDefault().id,
        )

        val result = repository.createAlarm(draft)

        assertTrue(result is SchedulingResult.SchedulingFailed)
        assertEquals(
            listOf(ClockEventType.ALARM, ClockEventType.PRE_ALARM),
            scheduledEvents.map { it.type },
        )
        verify(exactly = 1) { scheduler.cancel(match { it.type == ClockEventType.ALARM }) }
        coVerify(exactly = 0) { scheduledAlarmDao.insert(any()) }
    }

    // ── Update replacement failure and restore ─────────────────────────

    @Test
    fun `update restores old schedule when replacement fails`() = runTest {
        val now = System.currentTimeMillis()
        val existingId = "alarm-existing"
        coEvery { scheduledAlarmDao.getById(existingId) } returns ScheduledAlarmEntity(
            id = existingId,
            ownerId = existingId,
            triggerAtMillis = now + 86_400_000L,
            label = "Old",
            createdAt = now - 86_400_000L,
            enabled = true,
            entryType = ClockEventType.ALARM.name,
            alarmHour = 7,
            alarmMinute = 0,
        )

        val scheduledEvents = mutableListOf<ClockScheduledEvent>()
        every { scheduler.schedule(any()) } answers {
            scheduledEvents += args[0] as ClockScheduledEvent
            when (scheduledEvents.size) {
                1 -> SchedulingResult.SchedulingFailed("replacement failed")
                2 -> SchedulingResult.Success(Unit)
                else -> error("unexpected extra schedule call")
            }
        }

        val cancelEvents = mutableListOf<ClockScheduledEvent>()
        every { scheduler.cancel(any()) } answers {
            cancelEvents += args[0] as ClockScheduledEvent
        }

        val oldTrigger = now + 86_400_000L
        coEvery { scheduledAlarmDao.insert(match { it.label == "Updated" }) } just Runs
        val draft = AlarmDraft(
            label = "Updated",
            hour = 8,
            minute = 0,
            repeatRule = AlarmRepeatRule.OneOff(java.time.LocalDate.now(ZoneId.systemDefault()).plusDays(1).toEpochDay()),
            timeZoneId = ZoneId.systemDefault().id,
        )

        val result = repository.updateAlarm(existingId, draft)

        assertTrue(result is SchedulingResult.SchedulingFailed)
        result as SchedulingResult.SchedulingFailed
        assertEquals("replacement failed", result.message)
        assertEquals(2, scheduledEvents.size)
        assertEquals(listOf("Updated", "Old"), scheduledEvents.map { it.label })
        assertEquals(listOf(ClockEventType.ALARM, ClockEventType.ALARM), scheduledEvents.map { it.type })
        assertTrue(scheduledEvents[0].occurrenceTriggerAtMillis != oldTrigger)
        assertEquals(oldTrigger, scheduledEvents[1].occurrenceTriggerAtMillis)
        assertTrue(cancelEvents.any { it.eventId == existingId && it.type == ClockEventType.ALARM && it.label == "Old" })
        coVerify(exactly = 0) { scheduledAlarmDao.insert(match { it.label == "Updated" }) }
    }

    @Test
    fun `update returns clear failure when restore also fails`() = runTest {
        val now = System.currentTimeMillis()
        val existingId = "alarm-restore-fail"
        coEvery { scheduledAlarmDao.getById(existingId) } returns ScheduledAlarmEntity(
            id = existingId,
            ownerId = existingId,
            triggerAtMillis = now + 86_400_000L,
            label = "Original",
            createdAt = now - 86_400_000L,
            enabled = true,
            entryType = ClockEventType.ALARM.name,
            alarmHour = 7,
            alarmMinute = 0,
        )

        val scheduledEvents = mutableListOf<ClockScheduledEvent>()
        every { scheduler.schedule(any()) } answers {
            scheduledEvents += args[0] as ClockScheduledEvent
            SchedulingResult.ExactAlarmBlocked
        }

        coEvery { scheduledAlarmDao.insert(any()) } just Runs
        val draft = AlarmDraft(
            label = "Updated",
            hour = 8,
            minute = 0,
            repeatRule = AlarmRepeatRule.OneOff(java.time.LocalDate.now(ZoneId.systemDefault()).plusDays(1).toEpochDay()),
            timeZoneId = ZoneId.systemDefault().id,
        )

        val result = repository.updateAlarm(existingId, draft)

        assertTrue(result is SchedulingResult.SchedulingFailed)
        verify(atLeast = 1) { scheduler.cancel(match { it.label == "Original" }) }
        assertEquals(listOf("Updated", "Original"), scheduledEvents.map { it.label })
        coVerify(exactly = 0) { scheduledAlarmDao.insert(any()) }
        assertTrue((result as SchedulingResult.SchedulingFailed).message?.contains("Manual intervention") == true)
    }

    // ── Moving an alarm by voice (#3326) ────────────────────────────────

    private fun snoozedWeekdayAlarm(now: Long) = ScheduledAlarmEntity(
        id = "alarm-move",
        ownerId = "alarm-move",
        triggerAtMillis = now + 86_400_000L,
        label = "Work",
        createdAt = now - 86_400_000L,
        enabled = true,
        entryType = ClockEventType.ALARM.name,
        alarmHour = 6,
        alarmMinute = 30,
        repeatType = "DAILY",
        soundUri = "content://media/internal/audio/media/7",
        snoozedUntilMs = now + 300_000L,
    )

    private val moved = AlarmDraft("Work", 7, 0, AlarmRepeatRule.Daily, ZoneId.systemDefault().id, "content://media/internal/audio/media/7")

    @Test
    fun `a moved alarm keeps its row, name, days and sound, and its snooze ends`() = runTest {
        val existing = snoozedWeekdayAlarm(System.currentTimeMillis())
        coEvery { scheduledAlarmDao.getById("alarm-move") } returns existing
        every { scheduler.schedule(any()) } returns SchedulingResult.Success(Unit)
        val saved = mutableListOf<ScheduledAlarmEntity>()
        coEvery { scheduledAlarmDao.insert(capture(saved)) } just Runs

        assertTrue(repository.updateAlarm("alarm-move", moved) is SchedulingResult.Success)

        val row = saved.single()
        assertEquals(existing.copy(alarmHour = 7, alarmMinute = 0, triggerAtMillis = row.triggerAtMillis, timeZoneId = moved.timeZoneId, snoozedUntilMs = null), row)
    }

    @Test
    fun `when the moved alarm can't be saved, the old one is scheduled again`() = runTest {
        val existing = snoozedWeekdayAlarm(System.currentTimeMillis())
        coEvery { scheduledAlarmDao.getById("alarm-move") } returns existing
        val scheduled = mutableListOf<ClockScheduledEvent>()
        every { scheduler.schedule(capture(scheduled)) } returns SchedulingResult.Success(Unit)
        coEvery { scheduledAlarmDao.insert(any()) } throws IllegalStateException("disk full")

        assertTrue(repository.updateAlarm("alarm-move", moved) is SchedulingResult.SchedulingFailed)

        // The last schedule of the alarm and of its snooze are the old ones.
        assertEquals(existing.triggerAtMillis, scheduled.last { it.eventId == "alarm-move" }.triggerAtMillis)
        assertTrue(scheduled.any { it.triggerAtMillis == existing.snoozedUntilMs })
    }
}
