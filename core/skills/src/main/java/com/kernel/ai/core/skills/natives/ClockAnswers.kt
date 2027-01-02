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
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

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

    private fun answer(all: List<ClockAlarm>, said: Map<String, String>): String {
        // On a locked phone a yes or a no to a name would give the name away, so only the times are said (#2673).
        val isHidden = AlarmChange.LABEL in said && !LockedActionGate.personalReadsAllowed()
        val params = if (isHidden) said - AlarmChange.LABEL - ClockQuestion.ASK else said
        val isYesNo = params[ClockQuestion.ASK] == ClockQuestion.YES_NO
        val days = daysOf(params)
        if (params[AlarmChange.NEXT] == "true" && (days == null || ring(all.first()).toLocalDate() in days)) return "Your next alarm is at ${describe(all.first(), isNext = true)}."
        val fitting = fitting(all, params, days)
        // A day is said once: "You have 2 alarms tomorrow: 6:00 am and 7:00 am."
        val day = days?.singleOrNull()
        val items = fitting.map { alarm ->
            if (day == null && days != null && params[AlarmChange.OLD_DAY] != ClockQuestion.WEEKEND) describe(alarm, on = days.first { ringsOn(alarm, it) }, saysDay = true) else describe(alarm, on = day)
        }
        val onDay = day?.let { " " + if (params[AlarmChange.OLD_DAY] == "tonight") "tonight" else dayName(it, now()) }.orEmpty()
        val yes = if (isYesNo) "Yes, you" else "You"
        if (fitting.size == 1 && params.keys.any { it in WHICH }) return "$yes have one for ${items.single()}$onDay."
        if (fitting.isNotEmpty()) return "$yes have ${count(fitting.size)}${onDay.ifEmpty { " on" }}: ${list(items)}."
        // An alarm without a name can be the one for the flight, so that is no plain "no".
        val mayBeIt = AlarmChange.LABEL in params && fitting(all, params - AlarmChange.LABEL, days).any { it.label.isNullOrBlank() }
        return "${if (isYesNo && !mayBeIt) "No, there's" else "There's"} ${noneLike(params)} ${whatIsOn(all)}"
    }

    /** "no alarm for 6:00 am tomorrow in Jandal." */
    fun noneLike(params: Map<String, String>): String = "no alarm${asked(params, daysOf(params)?.singleOrNull())} in Jandal."

    fun whatIsOn(all: List<ClockAlarm>): String =
        if (all.size == 1) "You have one for ${describe(all.single())}." else "You have ${count(all.size)} on: ${list(all.map { describe(it) })}."

    fun fitting(all: List<ClockAlarm>, params: Map<String, String>, days: List<LocalDate>?): List<ClockAlarm> {
        // A snoozed alarm is found by the time it was set for and by the time it rings now.
        val asItRings = all.map { alarm -> ring(alarm).let { alarm.copy(hour = it.hour, minute = it.minute) } }
        val ids = (mover.fitting(all, params) + mover.fitting(asItRings, params)).map { it.id }.toSet()
        return all.filter { alarm ->
            alarm.id in ids && (days == null || days.any { ringsOn(alarm, it) }) && (params[AlarmChange.OLD_DAY] != "tonight" || ring(alarm).hour >= AlarmMover.EVENING)
        }
    }

    /** The days that are meant, or null when none is said. */
    fun daysOf(params: Map<String, String>): List<LocalDate>? {
        val now = now()
        val today = now.toLocalDate()
        val said = params[AlarmChange.OLD_DAY]
        return when {
            said == null && params[ClockQuestion.NEXT_PART] == "true" -> {
                // At 9 pm "in the morning" is tomorrow. At 9 am it can be later this morning too.
                val start = PART_STARTS[params[AlarmChange.OLD_DAY_PART]] ?: AlarmMover.EVENING
                if (now.hour < start) listOf(today) else listOf(today, today.plusDays(1))
            }
            said == null -> null
            said == ClockQuestion.WEEKEND -> if (today.dayOfWeek == DayOfWeek.SUNDAY) listOf(today) else today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)).let { listOf(it, it.plusDays(1)) }
            // Before 3 am it can be the day that has just begun, as for a request (#3394).
            said == "tomorrow" && now.hour < DAY_BEGINS -> listOf(today, today.plusDays(1))
            else -> resolveCalendarDate(if (said == "tonight") "today" else said, clock)?.let(::listOf)
        }
    }

    /** What was asked for: " called gym for tomorrow morning", " for 6:00 am on Monday". */
    private fun asked(params: Map<String, String>, date: LocalDate?): String {
        val name = params[AlarmChange.LABEL]?.let { " called $it" }.orEmpty()
        val time = mover.oldHours(params)?.let { (hours, minute) -> " for " + hours.sorted().joinToString(" or ") { time(LocalTime.of(it, minute)) } }.orEmpty()
        val part = params[AlarmChange.OLD_DAY_PART]
        val said = params[AlarmChange.OLD_DAY]
        val day = when {
            said == null -> part?.let { if (params[ClockQuestion.NEXT_PART] == "true") "the $it" else return "$name$time in the $it" }
            said == "tonight" || said == "tomorrow" -> said
            said == ClockQuestion.WEEKEND -> "the weekend"
            else -> date?.let { dayName(it, now()) }
        } ?: return name + time
        val whole = if (said == null || part == null) day else if (day == "today") "this $part" else "$day $part"
        return name + time + if (time.isEmpty() || whole.startsWith("the ")) " for ${whole.removePrefix("on ")}" else " $whole"
    }

    private fun count(alarms: Int): String = if (alarms == 1) "one alarm" else "$alarms alarms"

    /** "7:00 am tomorrow (Gym)", "7:00 am every weekday". With [on], a day that is said already, only the time. [saysDay] adds it. [isNext]: the day it rings next. */
    fun describe(alarm: ClockAlarm, on: LocalDate? = null, isNext: Boolean = false, saysDay: Boolean = false): String {
        val at = ring(alarm)
        val isSnoozed = at.hour != alarm.hour || at.minute != alarm.minute
        val day = when {
            on != null -> if (saysDay) " " + oneOfTwoDays(on, now(at.zone)) else ""
            isNext || isSnoozed || alarm.repeatRule is AlarmRepeatRule.OneOff -> " " + dayName(at.toLocalDate(), now(at.zone))
            else -> " " + mover.repeats(alarm.repeatRule) + skipped(alarm, at)
        }
        val time = if (on == null || on == at.toLocalDate()) at.toLocalTime() else LocalTime.of(alarm.hour, alarm.minute)
        val name = alarm.label?.takeIf { it.isNotBlank() && LockedActionGate.personalReadsAllowed() }?.let { " ($it)" }.orEmpty()
        return time(time) + day + name
    }

    /** ", skipping tomorrow" (#3421): the ring before the next one is still to come, and it was skipped. */
    private fun skipped(alarm: ClockAlarm, next: ZonedDateTime): String {
        val now = now(next.zone)
        val days = generateSequence(now.toLocalDate()) { it.plusDays(1) }.takeWhile { it < next.toLocalDate() }
            .filter { alarm.repeatRule.let { rule -> rule !is AlarmRepeatRule.SelectedWeekdays || rule.includes(it.dayOfWeek) } && it.atTime(alarm.hour, alarm.minute).atZone(next.zone) > now }.toList()
        return if (days.isEmpty()) "" else ", skipping " + list(days.map { dayName(it, now).removePrefix("on ") })
    }

    /** When it rings next. After a snooze that is not the time it was set for. */
    fun ring(alarm: ClockAlarm): ZonedDateTime =
        Instant.ofEpochMilli(alarm.triggerAtMillis).atZone(runCatching { ZoneId.of(alarm.timeZoneId) }.getOrDefault(ZoneId.systemDefault()))

    /** An alarm that repeats rings on [date] only when its next ring is not after it: today's 6 am is over at 9. */
    private fun ringsOn(alarm: ClockAlarm, date: LocalDate): Boolean {
        val next = ring(alarm).toLocalDate()
        return next == date || (next < date && alarm.repeatRule.let { it is AlarmRepeatRule.Daily || (it is AlarmRepeatRule.SelectedWeekdays && it.includes(date.dayOfWeek)) })
    }

    private fun now(zone: ZoneId = ZoneId.systemDefault()): ZonedDateTime = clock.instant().atZone(zone)

    /** "tomorrow", "Monday": the day [alarm] rings next. */
    fun nextDay(alarm: ClockAlarm): String = ring(alarm).let { dayName(it.toLocalDate(), now(it.zone)) }.removePrefix("on ")

    private fun dayName(date: LocalDate, now: ZonedDateTime): String = when (ChronoUnit.DAYS.between(now.toLocalDate(), date)) {
        0L -> "today"
        1L -> "tomorrow"
        in 2L..6L -> "on ${JandalDateTimeFormat.formatWeekdayName(date, DateTimeDisplaySettings.current())}"
        else -> "on ${JandalDateTimeFormat.formatWeekdayDayMonth(date, DateTimeDisplaySettings.current())}"
    }

    /** Before 3 am "tomorrow" was asked about, and it can be the day that has just begun: the day after that has its name. */
    private fun oneOfTwoDays(date: LocalDate, now: ZonedDateTime): String =
        if (now.hour < DAY_BEGINS && date > now.toLocalDate()) "on ${JandalDateTimeFormat.formatWeekdayName(date, DateTimeDisplaySettings.current())}" else dayName(date, now)

    fun time(time: LocalTime): String = JandalDateTimeFormat.formatTime(time, DateTimeDisplaySettings.current())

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
        val running = running()
        if (running.isEmpty()) return null
        val length = params[ClockQuestion.TIMER_SECONDS]?.toLongOrNull()
        val fitting = fittingTimers(running, params)
        val ask = params[ClockQuestion.ASK]
        if (ask == null && fitting.size == 1 && running.size == 1) return null
        val left = fitting.map { "your ${kind(it, running)} has ${left(it, now)} left" }
        val reply = when {
            fitting.isEmpty() -> (if (ask == ClockQuestion.YES_NO && (length != null || running.none { it.label.isNullOrBlank() })) "No, there's" else "There's") +
                " ${noTimerLike(running, params)}"
            ask == ClockQuestion.YES_NO -> "Yes, " + list(left) + "."
            ask == ClockQuestion.IS_DONE -> "Not yet, " + list(left) + "."
            else -> sentence(left)
        }
        return SkillResult.DirectReply(reply)
    }

    /** The timers that are not over yet, the next one first. */
    suspend fun running(): List<ClockTimer> =
        clockRepository.getAllTimers().filter { it.startedAtMillis + it.durationMs > clock.millis() }.sortedBy { it.startedAtMillis + it.durationMs }

    fun fittingTimers(running: List<ClockTimer>, params: Map<String, String>): List<ClockTimer> {
        val name = params[ClockQuestion.TIMER_NAME]?.ifBlank { null }
        val length = params[ClockQuestion.TIMER_SECONDS]?.toLongOrNull()
        return when {
            length != null -> running.filter { it.durationMs == length * 1000 }
            name != null -> running.filter { it.label?.contains(name, ignoreCase = true) == true }
                // A timer without a name can be the one for the eggs.
                .ifEmpty { running.takeIf { it.size == 1 && it.single().label.isNullOrBlank() }.orEmpty() }
            else -> running
        }
    }

    /** "no egg timer running. Your pasta timer has 4 minutes left." */
    fun noTimerLike(running: List<ClockTimer>, params: Map<String, String>): String =
        "no ${params[ClockQuestion.TIMER_SECONDS]?.toLongOrNull()?.let { lengthName(it) } ?: params[ClockQuestion.TIMER_NAME]} timer running. " +
            sentence(running.map { "your ${kind(it, running)} has ${left(it, clock.millis())} left" })

    private fun sentence(parts: List<String>): String = list(parts).replaceFirstChar(Char::uppercase) + "."

    /** "Egg timer". Without a name it is told from others by its length: "10 minute timer". */
    fun kind(timer: ClockTimer, running: List<ClockTimer>): String {
        val name = timer.label?.trim()?.ifEmpty { null } ?: return if (running.size == 1) "timer" else "${lengthName(timer.durationMs / 1000)} timer"
        return if (name.endsWith("timer", ignoreCase = true)) name else "$name timer"
    }

    private fun parts(seconds: Long): List<Pair<Long, String>> =
        listOf(seconds / 3600 to "hour", seconds % 3600 / 60 to "minute", seconds % 60 to "second").filter { it.first > 0 }

    private fun lengthName(seconds: Long): String = parts(seconds).joinToString(" ") { (count, unit) -> "$count $unit" }

    fun left(timer: ClockTimer, now: Long = clock.millis()): String =
        parts((timer.startedAtMillis + timer.durationMs - now) / 1000).joinToString(" ") { (count, unit) -> if (count == 1L) "$count $unit" else "$count ${unit}s" }.ifEmpty { "less than a second" }

    private companion object {
        const val MAX_SAID = 5
        const val DAY_BEGINS = 3
        val PART_STARTS = mapOf("morning" to DAY_BEGINS, "afternoon" to 12)
        val WHICH = setOf(AlarmChange.OLD_TIME, AlarmChange.LABEL, AlarmChange.LAST)
    }
}
