package com.kernel.ai.feature.chat

import com.kernel.ai.core.memory.clock.AlarmRepeatRule
import com.kernel.ai.core.memory.clock.ClockAlarm
import com.kernel.ai.core.memory.clock.ClockRepository
import com.kernel.ai.core.memory.clock.ClockTimer
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.natives.NativeIntentHandler
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import java.time.LocalDate
import java.time.ZoneId

/** Alarms and timers in memory behind the real intent handler, for whole dialogues through a view model (#3421). */
internal class ClockTable {
    val alarms = mutableListOf<ClockAlarm>()
    val timers = mutableListOf<ClockTimer>()
    val ran = mutableListOf<String?>()
    val skipped = mutableListOf<String>()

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
            val alarm = alarms.firstOrNull { it.id == firstArg<String>() && it.triggerAtMillis == secondArg<Long>() }
            if (alarm != null) alarms[alarms.indexOf(alarm)] = alarm.copy(triggerAtMillis = alarm.triggerAtMillis + 24 * 3_600_000L).also { skipped += alarm.id }
            alarm != null
        }
        coEvery { cancelTimer(any()) } answers { timers.removeAll { it.id == firstArg<String>() } }
    }
    private val handler = NativeIntentHandler(
        context = mockk(relaxed = true), clockRepository = repository, clockAlertController = mockk(relaxed = true), listItemDao = mockk(relaxed = true),
        listNameDao = mockk(relaxed = true), contactAliasRepository = mockk(relaxed = true), importantDateRepository = mockk(relaxed = true),
        calendarBirthdayLookup = mockk(relaxed = true), calendarEventStore = mockk(relaxed = true), memoryRepository = mockk(relaxed = true),
        embeddingEngine = mockk(relaxed = true), cookingConversionService = mockk(relaxed = true), currencyConversionService = mockk(relaxed = true),
        userProfileRepository = mockk(relaxed = true), noteDao = mockk(relaxed = true), noteSmartTitleUseCase = mockk(relaxed = true), listNotificationScheduler = mockk(relaxed = true),
    )

    val skill = object : Skill {
        override val name = "run_intent"
        override val description = name
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult {
            ran += call.arguments["intent_name"]
            return handler.handle(call.arguments.getValue("intent_name"), call.arguments - "intent_name")
        }
    }

    fun alarm(id: String, hour: Int, label: String? = null, isDaily: Boolean = false) {
        val day = LocalDate.now().plusDays(1)
        val zone = ZoneId.systemDefault()
        alarms += ClockAlarm(id, label, 0L, true, hour, 0, if (isDaily) AlarmRepeatRule.Daily else AlarmRepeatRule.OneOff(day.toEpochDay()), zone.id, day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli(), null)
    }

    fun timer(id: String, label: String?, minutes: Long) {
        val started = System.currentTimeMillis()
        timers += ClockTimer(id, started + minutes * 60_000, label, started, minutes * 60_000, started)
    }

    fun ids() = (alarms.map { it.id } + timers.map { it.id }).toSet()
}
