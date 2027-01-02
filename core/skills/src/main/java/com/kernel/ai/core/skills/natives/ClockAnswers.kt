package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.datetime.DateTimeDisplaySettings
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import com.kernel.ai.core.memory.clock.AlarmRepeatRule
import com.kernel.ai.core.memory.clock.ClockAlarm
import com.kernel.ai.core.memory.clock.ClockRepository
import com.kernel.ai.core.memory.clock.ClockTimer
import com.kernel.ai.core.skills.AlarmChange
import com.kernel.ai.core.skills.ClockQuestion
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.LockedActionGate
import kotlinx.coroutines.flow.first
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * #2658, #3195: the answers to [ClockQuestion], from Jandal's own alarms and timers. They only read. An alarm in the phone's Clock app is not
 * known here, so "no alarms" is said of Jandal. On a locked phone the alarms have no names, as in [AlarmMover] (#2673).
 */
internal class ClockAnswers(
    private val clockRepository: ClockRepository,
    private val clock: Clock,
    private val mover: AlarmMover,
) {
    // ---- Alarms ---------------------------------------------------------------------------------------------------------

    suspend fun alarms(params: Map<String, String>): SkillResult.DirectReply {
        val all = clockRepository.observeActiveAlarms().first().filter { it.enabled }.sortedBy { it.triggerAtMillis }
        return SkillResult.DirectReply(if (all.isEmpty()) none(params) else answer(all, params))
    }

    private fun none(params: Map<String, String>): String =
        (if (params[ClockQuestion.ASK] == ClockQuestion.YES_NO) "No, you" else "You") + " have no alarms on in Jandal."

    private fun answer(all: List<ClockAlarm>, params: Map<String, String>): String {
        val isYesNo = params[ClockQuestion.ASK] == ClockQuestion.YES_NO
        val day = params[AlarmChange.OLD_DAY]
        val date = day?.let { resolveCalendarDate(if (it == "tonight") "today" else it, clock) }
        if (params[AlarmChange.NEXT] == "true" && (date == null || ring(all.first()).toLocalDate() == date)) return "Your next alarm is at ${describe(all.first(), isNext = true)}."
        val fitting = mover.fitting(all, params).filter { alarm -> date == null || (ringsOn(alarm, date) && (day != "tonight" || alarm.hour >= AlarmMover.EVENING)) }
        val isAny = params.keys.none { it in WHICH }
        // The day is said once: "You have 2 alarms tomorrow: 6:00 am and 7:00 am."
        val items = fitting.map { describe(it, on = date) }
        val onDay = date?.let { " " + (if (day == "tonight") "tonight" else dayName(it, now())) }.orEmpty()
        val yes = if (isYesNo) "Yes, you" else "You"
        return when {
            fitting.size == 1 && !isAny -> "$yes have one for ${items.single()}$onDay."
            fitting.isNotEmpty() -> "$yes have ${count(fitting.size)}${onDay.ifEmpty { " on" }}: ${list(items)}."
            else -> "${if (isYesNo) "No, there's" else "There's"} no alarm${asked(params)}$onDay. " +
                if (all.size == 1) "You have one for ${describe(all.single())}." else "You have ${count(all.size)} on: ${list(all.map { describe(it) })}."
        }
    }

    /** What was asked for, without its day: " called gym for 6:00 am". */
    private fun asked(params: Map<String, String>): String {
        val name = params[AlarmChange.LABEL]?.let { " called $it" }.orEmpty()
        val time = mover.oldHours(params)?.let { (hours, minute) -> " for " + hours.sorted().joinToString(" or ") { time(LocalTime.of(it, minute)) } }.orEmpty()
        val part = params[AlarmChange.OLD_DAY_PART]?.let { if (AlarmChange.OLD_DAY in params) "" else " in the $it" }.orEmpty()
        return name + time + part
    }

    private fun count(alarms: Int): String = if (alarms == 1) "one alarm" else "$alarms alarms"

    /** "7:00 am tomorrow (Gym)", "7:00 am every weekday". With [on], a day that is said already, only the time. [isNext]: the day it rings next. */
    private fun describe(alarm: ClockAlarm, on: LocalDate? = null, isNext: Boolean = false): String {
        val at = ring(alarm)
        val isSnoozed = at.hour != alarm.hour || at.minute != alarm.minute
        val day = when {
            on != null -> ""
            isNext || isSnoozed || alarm.repeatRule is AlarmRepeatRule.OneOff -> " " + dayName(at.toLocalDate(), now(at.zone))
            else -> " " + mover.repeats(alarm.repeatRule)
        }
        val time = if (on == null || on == at.toLocalDate()) at.toLocalTime() else LocalTime.of(alarm.hour, alarm.minute)
        val name = alarm.label?.takeIf { it.isNotBlank() && LockedActionGate.personalReadsAllowed() }?.let { " ($it)" }.orEmpty()
        return time(time) + day + name
    }

    /** When it rings next. After a snooze that is not the time it was set for. */
    private fun ring(alarm: ClockAlarm): ZonedDateTime =
        Instant.ofEpochMilli(alarm.triggerAtMillis).atZone(runCatching { ZoneId.of(alarm.timeZoneId) }.getOrDefault(ZoneId.systemDefault()))

    /** An alarm that repeats rings on [date] only when its next ring is not after it: today's 6 am is over at 9. */
    private fun ringsOn(alarm: ClockAlarm, date: LocalDate): Boolean {
        val next = ring(alarm).toLocalDate()
        return next == date || (next < date && alarm.repeatRule.let { it is AlarmRepeatRule.Daily || (it is AlarmRepeatRule.SelectedWeekdays && it.includes(date.dayOfWeek)) })
    }

    private fun now(zone: ZoneId = ZoneId.systemDefault()): ZonedDateTime = clock.instant().atZone(zone)

    private fun dayName(date: LocalDate, now: ZonedDateTime): String = when (ChronoUnit.DAYS.between(now.toLocalDate(), date)) {
        0L -> "today"
        1L -> "tomorrow"
        in 2L..6L -> "on ${JandalDateTimeFormat.formatWeekdayName(date, DateTimeDisplaySettings.current())}"
        else -> "on ${JandalDateTimeFormat.formatWeekdayDayMonth(date, DateTimeDisplaySettings.current())}"
    }

    private fun time(time: LocalTime): String = JandalDateTimeFormat.formatTime(time, DateTimeDisplaySettings.current())

    /** At most [MAX_SAID], then "and 3 more". */
    private fun list(items: List<String>): String {
        val more = items.size - MAX_SAID
        return when {
            more > 0 -> items.take(MAX_SAID).joinToString(", ") + " and $more more"
            items.size > 1 -> items.dropLast(1).joinToString(", ") + " and " + items.last()
            else -> items.single()
        }
    }

    // ---- Timers ---------------------------------------------------------------------------------------------------------

    /** Null when the older reply of the handler says it: no timers, one timer without a yes or no, a list. */
    suspend fun timers(params: Map<String, String>): SkillResult.DirectReply? {
        val now = clock.millis()
        val running = clockRepository.getAllTimers().filter { it.startedAtMillis + it.durationMs > now }.sortedBy { it.startedAtMillis + it.durationMs }
        if (running.isEmpty()) return null
        val name = params[ClockQuestion.TIMER_NAME]?.ifBlank { null }
        val length = params[ClockQuestion.TIMER_SECONDS]?.toLongOrNull()
        val fitting = when {
            length != null -> running.filter { it.durationMs == length * 1000 }
            name != null -> running.filter { it.label?.contains(name, ignoreCase = true) == true }
                // A timer without a name can be the one for the eggs.
                .ifEmpty { running.takeIf { it.size == 1 && it.single().label.isNullOrBlank() }.orEmpty() }
            else -> running
        }
        val ask = params[ClockQuestion.ASK]
        if (ask == null && fitting.size == 1 && running.size == 1) return null
        val left = fitting.map { "your ${kind(it, running)} has ${left(it, now)} left" }
        val reply = when {
            fitting.isEmpty() -> (if (ask == ClockQuestion.YES_NO) "No, there's" else "There's") +
                " no ${length?.let { lengthName(it) } ?: name} timer running. " + sentence(running.map { "your ${kind(it, running)} has ${left(it, now)} left" })
            ask == ClockQuestion.YES_NO -> "Yes, " + list(left) + "."
            ask == ClockQuestion.IS_DONE -> "Not yet, " + list(left) + "."
            else -> sentence(left)
        }
        return SkillResult.DirectReply(reply)
    }

    private fun sentence(parts: List<String>): String = list(parts).replaceFirstChar(Char::uppercase) + "."

    /** "Egg timer". Without a name it is told from others by its length: "10 minute timer". */
    private fun kind(timer: ClockTimer, running: List<ClockTimer>): String {
        val name = timer.label?.trim()?.ifEmpty { null } ?: return if (running.size == 1) "timer" else "${lengthName(timer.durationMs / 1000)} timer"
        return if (name.endsWith("timer", ignoreCase = true)) name else "$name timer"
    }

    private fun parts(seconds: Long): List<Pair<Long, String>> =
        listOf(seconds / 3600 to "hour", seconds % 3600 / 60 to "minute", seconds % 60 to "second").filter { it.first > 0 }

    private fun lengthName(seconds: Long): String = parts(seconds).joinToString(" ") { (count, unit) -> "$count $unit" }

    private fun left(timer: ClockTimer, now: Long): String =
        parts((timer.startedAtMillis + timer.durationMs - now) / 1000).joinToString(" ") { (count, unit) -> if (count == 1L) "$count $unit" else "$count ${unit}s" }.ifEmpty { "less than a second" }

    private companion object {
        const val MAX_SAID = 5
        val WHICH = setOf(AlarmChange.OLD_TIME, AlarmChange.LABEL, AlarmChange.LAST)
    }
}
