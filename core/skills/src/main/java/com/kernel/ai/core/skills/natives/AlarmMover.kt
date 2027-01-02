package com.kernel.ai.core.skills.natives

import android.util.Log
import com.kernel.ai.core.datetime.DateTimeDisplaySettings
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import com.kernel.ai.core.memory.clock.AlarmDraft
import com.kernel.ai.core.memory.clock.AlarmRepeatRule
import com.kernel.ai.core.memory.clock.ClockAlarm
import com.kernel.ai.core.memory.clock.ClockRepository
import com.kernel.ai.core.memory.clock.SchedulingResult
import com.kernel.ai.core.skills.AlarmChange
import com.kernel.ai.core.skills.AlarmName
import com.kernel.ai.core.skills.BARE_SPOKEN_PARAM
import com.kernel.ai.core.skills.BARE_TIME_PARAM
import com.kernel.ai.core.skills.DAY_CUE_PARAM
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.pendingTimeOfDaySlot
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.skills.slot.WHICH_ALARM_SLOT
import com.kernel.ai.core.skills.slot.WhichAlarm
import kotlinx.coroutines.flow.first
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

/**
 * #3326: moves an alarm that is on to another time. The alarm is updated in place, so its name, days and sound stay, and the old time is
 * given up only when the new one is scheduled ([ClockRepository.updateAlarm] puts it back otherwise). Nothing is changed on a guess: when
 * several alarms fit, or the new hour can be morning or evening, it asks. [setNew] sets a new alarm, with the parameters of set_alarm.
 */
internal class AlarmMover(
    private val clockRepository: ClockRepository,
    private val clock: Clock,
    private val setNew: (Map<String, String>) -> SkillResult,
) {
    /** The alarm that was set or moved last, for "that alarm". Kept in memory only: after a restart the user is asked. */
    private data class Last(val id: String, val atMillis: Long, val movedFrom: LocalTime? = null)

    @Volatile private var last: Last? = null

    fun noteSet(alarmId: String) {
        last = Last(alarmId, clock.millis())
    }

    suspend fun move(params: Map<String, String>): SkillResult {
        val alarms = clockRepository.observeActiveAlarms().first().filter { it.enabled }
        val day = (params["day"]?.ifBlank { null } ?: params["date"])?.trim()?.ifBlank { null }
        val date = day?.let { resolveCalendarDate(it, clock) ?: return SkillResult.DirectReply("I couldn't read \"$it\" as a day, so I haven't changed any alarm.") }
        val time = params["time"]?.ifBlank { null }?.let {
            resolveTime(it) ?: return SkillResult.DirectReply("I couldn't read \"$it\" as a time, so I haven't changed any alarm.")
        }
        val fitting = find(alarms, params)
        if (fitting.isEmpty()) return noneFits(alarms, params)
        // Two alarms that are the same in every way: it does not matter which one moves.
        val different = fitting.distinctBy { listOf(it.hour, it.minute, it.label, it.repeatRule, it.triggerAtMillis) }
        if (different.size > 1) return askWhich(different, params)
        return moveOne(different.single(), params, time, date, day)
    }

    private fun find(alarms: List<ClockAlarm>, params: Map<String, String>): List<ClockAlarm> {
        params[AlarmChange.ALARM_ID]?.let { id -> return alarms.filter { it.id == id } }
        // When that alarm has rung or was cancelled, no other one is taken for it.
        if (params[AlarmChange.LAST] == "true") lastOne()?.let { last -> return alarms.filter { it.id == last.id } }
        if (params[AlarmChange.NEXT] == "true") return listOfNotNull(alarms.minByOrNull { it.triggerAtMillis })
        val fitting = fitting(alarms, params)
        val day = params[AlarmChange.OLD_DAY] ?: return fitting
        val date = resolveCalendarDate(if (day == "tonight") "today" else day, clock)
        return fitting.filter { it.ringsOn(date) && (day != "tonight" || it.hour >= EVENING) }
    }

    /** The [alarms] with the time, the part of the day and the name of [params], on whatever day they ring. */
    fun fitting(alarms: List<ClockAlarm>, params: Map<String, String>): List<ClockAlarm> {
        if (params[AlarmChange.LAST] == "true") lastOne()?.let { last -> return alarms.filter { it.id == last.id } }
        var fitting = alarms
        oldHours(params)?.let { (hours, minute) -> fitting = fitting.filter { it.hour in hours && it.minute == minute } }
        params[AlarmChange.OLD_DAY_PART]?.let { part -> fitting = fitting.filter { it.isIn(part) } }
        params[AlarmChange.LABEL]?.ifBlank { null }?.let { name -> fitting = named(fitting, name) }
        return fitting
    }

    private fun lastOne(): Last? = last?.takeIf { clock.millis() - it.atMillis < LAST_COUNTS_MS }

    fun oldHours(params: Map<String, String>): Pair<Set<Int>, Int>? {
        val old = params[AlarmChange.OLD_TIME]?.let { resolveTime(it) } ?: return null
        val isEither = params[AlarmChange.OLD_TIME_AMBIGUOUS] == "true"
        return (if (isEither) setOf(old.hour % 12, old.hour % 12 + 12) else setOf(old.hour)) to old.minute
    }

    /** The alarms called [name]. "My wake up alarm" and "my weekday alarm" are also what people call an alarm that has no such name. */
    fun named(alarms: List<ClockAlarm>, name: String): List<ClockAlarm> {
        val said = WhichAlarm.key(name)
        alarms.filter { it.label != null && WhichAlarm.key(it.label.orEmpty()) == said }.ifEmpty { null }?.let { return it }
        alarms.filter { alarm -> alarm.label?.let { " ${WhichAlarm.key(it)} ".contains(" $said ") } == true }.ifEmpty { null }?.let { return it }
        PART_AND_NAME.find(said)?.destructured?.let { (part, rest) -> return named(alarms.filter { it.isIn(part) }, rest) }
        return when (said) {
            "wake up", "wakeup", "waking" -> alarms.filter { it.isIn("morning") }
            "weekday", "weekdays", "work day", "workday" -> alarms.filter { it.repeatRule == AlarmRepeatRule.SelectedWeekdays(WEEKDAYS) }
            "weekend" -> alarms.filter { it.repeatRule == AlarmRepeatRule.SelectedWeekdays(WEEKEND) }
            "daily", "everyday" -> alarms.filter { it.repeatRule == AlarmRepeatRule.Daily }
            // "My usual work alarm" is the alarm called "Work", when none has the full name.
            else -> AlarmName.withoutKind(said).takeIf { it.isNotEmpty() && it != said }?.let { named(alarms, it) }.orEmpty()
        }
    }

    /** "You have one at 6:00 am (Gym)." after a request for an alarm that is not there (#3393). At most the next three, without names on a locked phone. */
    fun whatIsOn(alarms: List<ClockAlarm>): String {
        val hasNames = LockedActionGate.personalReadsAllowed()
        val listed = alarms.sortedBy { it.triggerAtMillis }.take(MAX_NAMED).map { alarm ->
            time(LocalTime.of(alarm.hour, alarm.minute)) + alarm.label?.takeIf { hasNames && it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        }
        val list = if (listed.size > 1) listed.dropLast(1).joinToString(", ") + " and " + listed.last() else listed.singleOrNull() ?: return ""
        return when {
            alarms.size == 1 -> "You have one at $list."
            alarms.size > MAX_NAMED -> "You have ${alarms.size} alarms on. The next $MAX_NAMED are at $list."
            else -> "You have alarms at $list."
        }
    }

    private fun noneFits(alarms: List<ClockAlarm>, params: Map<String, String>): SkillResult {
        val hours = oldHours(params)
        val described = when {
            hours != null -> "no alarm on at " + hours.first.sorted().joinToString(" or ") { time(LocalTime.of(it, hours.second)) }
            alarms.isEmpty() -> "no alarms on"
            else -> "no alarm on like that"
        }
        if (params[AlarmChange.REPLACE] == "true") return setInstead(described, params)
        // The same request twice in a row, as a model can send it: not "you have no alarm at 6:00", which sounds as if nothing was done.
        val moved = last?.takeIf { it.movedFrom != null && clock.millis() - it.atMillis < SAME_REQUEST_MS }
        val from = moved?.movedFrom?.takeIf { hours != null && it.hour in hours.first && it.minute == hours.second }
        if (from != null) alarms.firstOrNull { it.id == moved.id }?.let {
            return SkillResult.DirectReply("I've already moved your ${time(from)} alarm to ${time(LocalTime.of(it.hour, it.minute))}.")
        }
        if (params[AlarmChange.ALARM_ID] != null || (params[AlarmChange.LAST] == "true" && lastOne() != null)) return SkillResult.DirectReply("That alarm isn't on any more, so I haven't changed anything.")
        return SkillResult.DirectReply("You have $described, so I haven't changed anything.")
    }

    /** "Cancel my 6am alarm and set one for 8" without an alarm at 6: the half that can be done is done, and the reply says which. */
    private fun setInstead(described: String, params: Map<String, String>): SkillResult {
        val new = params.filterKeys { it in NEW_ALARM_KEYS } + asked(params)
        pendingTimeOfDaySlot(new)?.let { slot ->
            return question("set_alarm", new + (AlarmChange.REPLACE to "true"), slot.copy(promptTemplate = "You have $described, so there's nothing to cancel. For the new one: ${slot.promptTemplate.replaceFirstChar(Char::lowercase)}"))
        }
        val first = "You have $described, so there was nothing to cancel."
        return when (val result = setNew(new)) {
            is SkillResult.Success -> result.copy(content = "$first ${result.content}", spokenSummary = "$first ${result.spokenSummary ?: result.content}")
            is SkillResult.DirectReply -> result.copy(content = "$first ${result.content}")
            is SkillResult.Failure -> SkillResult.DirectReply("$first I haven't set a new one. ${result.error}")
            else -> result
        }
    }

    private fun asked(params: Map<String, String>): Map<String, String> = buildMap {
        params[AlarmChange.NEW_BARE_TIME]?.let { put(BARE_TIME_PARAM, it) }
        params[AlarmChange.NEW_BARE_SPOKEN]?.let { put(BARE_SPOKEN_PARAM, it) }
    }

    private fun askWhich(alarms: List<ClockAlarm>, params: Map<String, String>): SkillResult {
        // A name can be private, so a locked phone does not say it (#2673).
        val hasNames = LockedActionGate.personalReadsAllowed()
        val listed = alarms.sortedBy { it.triggerAtMillis }.take(MAX_LISTED)
        val choices = listed.map { describe(it, hasNames) }
        val more = if (alarms.size > MAX_LISTED) " These are the next $MAX_LISTED." else ""
        return question(
            AlarmChange.INTENT,
            params + mapOf(
                WhichAlarm.CHOICES to choices.dropLast(1).joinToString(", ") + " or " + choices.last(),
                WhichAlarm.CANDIDATES to WhichAlarm.toJson(listed.map { WhichAlarm.Candidate(it.id, ringTime(it).toInstant().toEpochMilli(), it.label) }),
            ),
            SlotSpec(WHICH_ALARM_SLOT, "You have ${alarms.size} alarms that fit.$more Which one should I change: {${WhichAlarm.CHOICES}}?"),
        )
    }

    private fun question(intentName: String, params: Map<String, String>, slot: SlotSpec): SkillResult =
        SkillResult.SlotQuestion(PendingSlotRequest(intentName = intentName, existingParams = params, missingSlot = slot))

    private suspend fun moveOne(alarm: ClockAlarm, params: Map<String, String>, time: LocalTime?, date: LocalDate?, day: String?): SkillResult {
        val oldTime = LocalTime.of(alarm.hour, alarm.minute)
        val isRepeating = alarm.repeatRule !is AlarmRepeatRule.OneOff
        if (isRepeating && (date != null || params[AlarmChange.OLD_DAY]?.let { !isItsOnlyDay(alarm.repeatRule, it) } == true)) {
            return SkillResult.DirectReply(
                "Your ${time(oldTime)} alarm repeats ${repeats(alarm.repeatRule)}, and I can't change it for one day only. I haven't changed it.",
            )
        }
        val known = params.filterKeys { it !in FINDING_KEYS } + (AlarmChange.ALARM_ID to alarm.id)
        val newTime = time
            ?: params[AlarmChange.NEW_BARE_TIME]?.let { bare ->
                sameHalf(oldTime, bare) ?: run {
                    val asking = known - AlarmChange.NEW_BARE_TIME - AlarmChange.NEW_BARE_SPOKEN + asked(params)
                    return question(AlarmChange.INTENT, asking, pendingTimeOfDaySlot(asking) ?: return askTime(oldTime, known))
                }
            }
            ?: oldTime.takeIf { date != null }
            ?: return askTime(oldTime, known)

        val zone = runCatching { ZoneId.of(alarm.timeZoneId) }.getOrDefault(ZoneId.systemDefault())
        val now = clock.instant().atZone(zone)
        val oldDate = (alarm.repeatRule as? AlarmRepeatRule.OneOff)?.let { LocalDate.ofEpochDay(it.dateEpochDay) }
        val newDate = when {
            oldDate == null -> null
            date != null -> date.also {
                if (!it.atTime(newTime).atZone(zone).isAfter(now)) {
                    val isTonight = params[DAY_CUE_PARAM] == "tonight"
                    return SkillResult.DirectReply("${time(newTime)} ${if (isTonight) "tonight" else dayName(it, now)} has passed, so I haven't changed your ${time(oldTime)} alarm.")
                }
            }
            oldDate.atTime(newTime).atZone(zone).isAfter(now) -> oldDate
            else -> alarmDateFor(null, newTime, now)
        }
        if (newTime == oldTime && newDate == oldDate) {
            return SkillResult.DirectReply("Your alarm is already set for ${time(oldTime)}${newDate?.let { " ${dayName(it, now)}" }.orEmpty()}.")
        }

        val draft = AlarmDraft(
            label = alarm.label,
            hour = newTime.hour,
            minute = newTime.minute,
            repeatRule = newDate?.let { AlarmRepeatRule.OneOff(it.toEpochDay()) } ?: alarm.repeatRule,
            timeZoneId = alarm.timeZoneId,
            soundUri = alarm.soundUri,
        )
        return when (val result = clockRepository.updateAlarm(alarm.id, draft)) {
            is SchedulingResult.Success -> {
                last = Last(alarm.id, clock.millis(), movedFrom = oldTime)
                val rings = Instant.ofEpochMilli(result.data.triggerAtMillis).atZone(zone)
                val isDaySaid = newDate != null && (newDate != oldDate || day != null || rings.isAfter(now.plusDays(1)))
                val to = time(newTime) + if (isDaySaid) " ${dayName(rings.toLocalDate(), now)}" else ""
                val reply = "Moved your ${time(oldTime)} alarm to $to." + if (isRepeating) " It still repeats ${repeats(alarm.repeatRule)}." else ""
                SkillResult.Success(content = reply, spokenSummary = reply)
            }
            is SchedulingResult.NotificationBlocked ->
                SkillResult.DirectReply("I couldn't move your ${time(oldTime)} alarm, because notifications are off for Jandal. It's still set for ${time(oldTime)}. You can turn notifications on in Settings.")
            is SchedulingResult.ExactAlarmBlocked -> notMoved(oldTime)
            is SchedulingResult.SchedulingFailed -> {
                Log.w(TAG, "alarm not moved: ${result.message}")
                // The repository could not put the old one back either.
                if (result.message?.contains("could not be restored") == true) {
                    SkillResult.DirectReply("I couldn't move your ${time(oldTime)} alarm, and it may not ring now. Please check it on the Alarms screen.")
                } else {
                    notMoved(oldTime)
                }
            }
        }
    }

    private fun notMoved(oldTime: LocalTime): SkillResult =
        SkillResult.DirectReply("I couldn't move your ${time(oldTime)} alarm. It's still set for ${time(oldTime)}.")

    private fun askTime(oldTime: LocalTime, params: Map<String, String>): SkillResult =
        question(AlarmChange.INTENT, params, SlotSpec("time", "What time should I move your ${time(oldTime)} alarm to?"))

    /** "My Monday alarm" is the whole alarm when it repeats only on Mondays. */
    private fun isItsOnlyDay(rule: AlarmRepeatRule, day: String): Boolean =
        rule is AlarmRepeatRule.SelectedWeekdays && DayOfWeek.entries.filter(rule::includes).singleOrNull()?.name.equals(day, ignoreCase = true)

    /** "To 8" for an alarm at 6 am is 8 am. Null when the other 8 is as near or nearer, and for 12, so morning or evening is asked. */
    private fun sameHalf(old: LocalTime, bare: String): LocalTime? {
        val said = resolveTime(bare)?.takeIf { it.hour % 12 != 0 } ?: return null
        val candidate = LocalTime.of(said.hour % 12 + if (old.hour >= 12) 12 else 0, said.minute)
        val minutes = kotlin.math.abs(candidate.toSecondOfDay() - old.toSecondOfDay()) / 60
        return candidate.takeIf { minutes < SIX_HOURS }
    }

    /** When it rings next, or was due before a snooze: the time it is known by. */
    private fun ringTime(alarm: ClockAlarm): ZonedDateTime {
        val zone = runCatching { ZoneId.of(alarm.timeZoneId) }.getOrDefault(ZoneId.systemDefault())
        return Instant.ofEpochMilli(alarm.triggerAtMillis).atZone(zone).with(LocalTime.of(alarm.hour, alarm.minute))
    }

    private fun ClockAlarm.ringsOn(date: LocalDate?): Boolean = when (val rule = repeatRule) {
        is AlarmRepeatRule.OneOff -> date != null && rule.dateEpochDay == date.toEpochDay()
        AlarmRepeatRule.Daily -> true
        is AlarmRepeatRule.SelectedWeekdays -> date != null && rule.includes(date.dayOfWeek)
    }

    private fun ClockAlarm.isIn(part: String): Boolean = when (part) {
        "morning" -> hour < 12
        "afternoon" -> hour in 12 until EVENING
        "evening" -> hour >= EVENING
        else -> hour >= EVENING || hour < 5
    }

    /** "6:30 am tomorrow (Gym)", "7:00 am every weekday". */
    private fun describe(alarm: ClockAlarm, hasName: Boolean): String {
        val at = ringTime(alarm)
        val day = if (alarm.repeatRule is AlarmRepeatRule.OneOff) dayName(at.toLocalDate(), clock.instant().atZone(at.zone)) else repeats(alarm.repeatRule)
        return "${time(at.toLocalTime())} $day" + alarm.label?.takeIf { hasName && it.isNotBlank() }?.let { " ($it)" }.orEmpty()
    }

    fun repeats(rule: AlarmRepeatRule): String = when {
        rule !is AlarmRepeatRule.SelectedWeekdays || rule.daysMask == (WEEKDAYS or WEEKEND) -> "every day"
        rule.daysMask == WEEKDAYS -> "every weekday"
        rule.daysMask == WEEKEND -> "every weekend"
        else -> DayOfWeek.entries.filter(rule::includes).map { it.getDisplayName(TextStyle.FULL, Locale.ENGLISH) }
            .let { days -> "every " + if (days.size == 1) days.single() else days.dropLast(1).joinToString(", ") + " and " + days.last() }
    }

    private fun dayName(date: LocalDate, now: ZonedDateTime): String = when (date) {
        now.toLocalDate() -> "today"
        now.toLocalDate().plusDays(1) -> "tomorrow"
        else -> "on ${JandalDateTimeFormat.formatWeekdayDayMonth(date, DateTimeDisplaySettings.current())}"
    }

    private fun time(time: LocalTime): String = JandalDateTimeFormat.formatTime(time, DateTimeDisplaySettings.current())

    companion object {
        private const val TAG = "KernelAI"
        private const val LAST_COUNTS_MS = 30 * 60 * 1000L
        private const val SAME_REQUEST_MS = 2 * 60 * 1000L
        const val EVENING = 17
        private const val SIX_HOURS = 6 * 60
        private const val MAX_LISTED = 5
        private const val MAX_NAMED = 3

        /** "Morning gym", for an alarm in the morning called "Gym". */
        private val PART_AND_NAME = Regex("^(morning|afternoon|evening|night) (.+)$")
        private const val WEEKDAYS = 0b0011111
        private const val WEEKEND = 0b1100000
        private val NEW_ALARM_KEYS = setOf("time", "day", "date", DAY_CUE_PARAM)

        /** What only served to find the alarm. */
        private val FINDING_KEYS = setOf(
            AlarmChange.OLD_TIME, AlarmChange.OLD_TIME_AMBIGUOUS, AlarmChange.OLD_DAY, AlarmChange.OLD_DAY_PART, AlarmChange.LABEL,
            AlarmChange.LAST, AlarmChange.NEXT, AlarmChange.REPLACE, WhichAlarm.CHOICES, WhichAlarm.CANDIDATES,
        )
    }
}
