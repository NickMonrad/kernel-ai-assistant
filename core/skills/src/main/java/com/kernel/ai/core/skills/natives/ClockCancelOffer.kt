package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.clock.AlarmRepeatRule
import com.kernel.ai.core.memory.clock.ClockAlarm
import com.kernel.ai.core.memory.clock.ClockRepository
import com.kernel.ai.core.memory.clock.ClockTimer
import com.kernel.ai.core.skills.AlarmChange
import com.kernel.ai.core.skills.ClockQuestion
import com.kernel.ai.core.skills.ClockRefusal
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.slot.CancelClockQuestion
import com.kernel.ai.core.skills.slot.CancelClockQuestion.Item
import kotlinx.coroutines.flow.first
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/**
 * #3421: asks whether to cancel the alarm or timer that a refusal ([ClockRefusal]) is about, and cancels it by its id after a yes, when it is
 * still on and the same. The matching is that of [ClockAnswers]. On a locked phone no names are said, and a name in the sentence is ignored.
 */
internal class ClockCancelOffer(
    private val clockRepository: ClockRepository,
    private val clock: Clock,
    private val answers: ClockAnswers,
    private val mover: AlarmMover,
) {
    suspend fun offer(params: Map<String, String>): SkillResult = if (params[ClockRefusal.KIND] == ClockRefusal.TIMER) timers(params) else alarms(params)

    // ---- Alarms ---------------------------------------------------------------------------------------------------------

    private suspend fun alarmsOn(): List<ClockAlarm> = clockRepository.observeActiveAlarms().first().filter { it.enabled }.sortedBy { it.triggerAtMillis }

    private suspend fun alarms(said: Map<String, String>): SkillResult {
        val all = alarmsOn()
        val params = (said - ClockRefusal.KIND).let { if (LockedActionGate.personalReadsAllowed()) it else it - AlarmChange.LABEL }
        val fitting = if (params[AlarmChange.NEXT] == "true") all.take(1) else answers.fitting(all, params, answers.daysOf(params))
        // Two that are the same in every way are asked about as one. The reply says that the other one is still on.
        val different = fitting.distinctBy(::state)
        return when {
            all.isEmpty() && params.isEmpty() -> SkillResult.DirectReply("OK, you have no alarms on in Jandal.")
            different.isEmpty() -> SkillResult.DirectReply("OK, there's ${answers.noneLike(params)}" + if (all.isEmpty()) "" else " ${answers.whatIsOn(all)}")
            different.size == 1 -> {
                val alarm = different.single()
                val canSkip = skips(alarm, params)
                val end = when {
                    canSkip -> "Shall I skip it just for ${answers.nextDay(alarm)}?"
                    isOneDay(params) && alarm.repeatRule !is AlarmRepeatRule.OneOff -> "$CANT_SKIP Shall I cancel it for all days?"
                    else -> "Shall I cancel it?"
                }
                ask("cancel_alarm", listOf(item(alarm, canSkip))) { hasNames -> "You have an alarm for ${describe(alarm, hasNames)}. $end" }
            }
            else -> {
                val listed = different.take(MAX_LISTED)
                val first = "You have ${different.size} alarms ${if (params.isEmpty()) "on" else "that fit"}." + if (different.size > MAX_LISTED) " These are the next $MAX_LISTED." else ""
                val repeating = listed.filter { it.repeatRule !is AlarmRepeatRule.OneOff }.takeIf { isOneDay(params) }.orEmpty()
                val canSkip = repeating.isNotEmpty() && repeating.all { skips(it, params) }
                val which = when {
                    canSkip -> "Which one should I turn off just for ${answers.nextDay(repeating.first())}"
                    repeating.isNotEmpty() -> "$CANT_SKIP One that repeats is cancelled for all days. Which one should I cancel"
                    else -> "Which one should I cancel"
                }
                ask("cancel_alarm", listed.map { item(it, canSkip && it in repeating) }) { hasNames -> "$first $which: ${choices(listed.map { describe(it, hasNames) })}?" }
            }
        }
    }

    /** "I don't need my alarm tomorrow", "… in the morning", "my next alarm": one ring is refused, not every one of an alarm that repeats. */
    private fun isOneDay(params: Map<String, String>): Boolean = AlarmChange.OLD_DAY in params || params[ClockQuestion.NEXT_PART] == "true" || params[AlarmChange.NEXT] == "true"

    /** The app can skip only the next ring, and not one that was snoozed ([ClockRepository.skipAlarmOccurrence]). */
    private fun skips(alarm: ClockAlarm, params: Map<String, String>): Boolean {
        if (!isOneDay(params) || alarm.repeatRule is AlarmRepeatRule.OneOff) return false
        val ring = answers.ring(alarm)
        if (ring.toLocalTime().truncatedTo(ChronoUnit.MINUTES) != LocalTime.of(alarm.hour, alarm.minute)) return false
        val days = answers.daysOf(params) ?: return true
        return ring.toLocalDate() in days && (params[AlarmChange.OLD_DAY] != ClockQuestion.WEEKEND || days.count { ringsOn(alarm, it.dayOfWeek) } == 1)
    }

    private fun item(alarm: ClockAlarm, isSkip: Boolean) = Item(
        alarm.id, alarm.triggerAtMillis, alarm.label?.takeIf { LockedActionGate.personalReadsAllowed() }, state(alarm),
        clock = clockTime(alarm).toString(), repeats = if (alarm.repeatRule is AlarmRepeatRule.OneOff) null else mover.repeats(alarm.repeatRule), isSkip = isSkip,
    )

    /** "6:00 am tomorrow (Gym)", "6:00 am every weekday". One that repeats is always named as one, also while it is snoozed. */
    private fun describe(alarm: ClockAlarm, hasNames: Boolean): String {
        val named = if (hasNames) alarm else alarm.copy(label = null)
        if (alarm.repeatRule is AlarmRepeatRule.OneOff) return answers.describe(named)
        return "${time(alarm)} ${mover.repeats(alarm.repeatRule)}" + named.label?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
    }

    /** A snoozed alarm for one day is known by the time it rings now. */
    private fun time(alarm: ClockAlarm): String = answers.time(clockTime(alarm))

    private fun clockTime(alarm: ClockAlarm): LocalTime =
        if (alarm.repeatRule is AlarmRepeatRule.OneOff) answers.ring(alarm).toLocalTime().truncatedTo(ChronoUnit.MINUTES) else LocalTime.of(alarm.hour, alarm.minute)

    private fun ringsOn(alarm: ClockAlarm, day: DayOfWeek): Boolean = alarm.repeatRule.let { it !is AlarmRepeatRule.SelectedWeekdays || it.includes(day) }

    /** What the question was about. The name is not written out. */
    private fun state(alarm: ClockAlarm): String = with(alarm) { "$hour:$minute $repeatRule $triggerAtMillis $timeZoneId ${label.orEmpty().hashCode()}" }

    suspend fun cancelAlarm(params: Map<String, String>): SkillResult {
        val all = alarmsOn()
        params[CancelClockQuestion.ITEMS]?.let { asked ->
            return cancelEach(asked, all, { it.id }, ::state, { "${describe(it, LockedActionGate.personalReadsAllowed())} alarm" }, "alarms on") { alarm, isSkip ->
                if (isSkip) clockRepository.skipAlarmOccurrence(alarm.id, alarm.triggerAtMillis) else true.also { clockRepository.cancelAlarm(alarm.id) }
            }
        }
        val alarm = all.firstOrNull { it.id == params[CancelClockQuestion.ID] } ?: return SkillResult.DirectReply("That alarm isn't on any more, so I haven't cancelled anything.")
        if (state(alarm) != params[CancelClockQuestion.STATE]) return SkillResult.DirectReply("That alarm has changed since I asked, so I haven't cancelled it.")
        val twin = if (all.any { it.id != alarm.id && state(it) == state(alarm) }) " You have another one for the same time." else ""
        val repeats = if (alarm.repeatRule is AlarmRepeatRule.OneOff) null else mover.repeats(alarm.repeatRule)
        if (params[CancelClockQuestion.SKIP] == "true") {
            if (!clockRepository.skipAlarmOccurrence(alarm.id, alarm.triggerAtMillis)) return SkillResult.DirectReply("I couldn't skip it, so your ${time(alarm)} alarm is still on.")
            return SkillResult.Success("Skipped your ${time(alarm)} alarm for ${answers.nextDay(alarm)}. It's still on $repeats.$twin")
        }
        clockRepository.cancelAlarm(alarm.id)
        return SkillResult.Success("Cancelled your ${time(alarm)} alarm${repeats?.let { " for $it" }.orEmpty()}.$twin")
    }

    // ---- Timers ---------------------------------------------------------------------------------------------------------

    private suspend fun timers(said: Map<String, String>): SkillResult {
        val isQuiet = !LockedActionGate.personalReadsAllowed()
        val running = answers.running().let { timers -> if (isQuiet) timers.map { it.copy(label = null) } else timers }
        val params = (said - ClockRefusal.KIND).let { if (isQuiet) it - ClockQuestion.TIMER_NAME else it }
        val fitting = answers.fittingTimers(running, params)
        if (running.isEmpty()) return SkillResult.DirectReply("OK, no timers are running.")
        if (fitting.isEmpty()) return SkillResult.DirectReply("OK, there's ${answers.noTimerLike(running, params)}")
        val items = fitting.map { Item(it.id, it.startedAtMillis + it.durationMs, it.label, state(it), it.durationMs / 1000) }
        fun named(timer: ClockTimer, hasNames: Boolean) =
            (if (hasNames) answers.kind(timer, running) else answers.kind(timer.copy(label = null), running)) + " with ${answers.left(timer)} left"
        if (fitting.size == 1) return ask("cancel_timer", items) { hasNames -> "You have ${withArticle(named(fitting.single(), hasNames))}. Shall I cancel it?" }
        val listed = fitting.take(MAX_LISTED)
        val first = "You have ${fitting.size} timers ${if (params.isEmpty()) "running" else "that fit"}." + if (fitting.size > MAX_LISTED) " These are the next $MAX_LISTED." else ""
        return ask("cancel_timer", items.take(MAX_LISTED)) { hasNames -> "$first Which one should I cancel: ${choices(listed.map { "the " + named(it, hasNames) })}?" }
    }

    private fun state(timer: ClockTimer): String = "${timer.durationMs} ${timer.startedAtMillis}"

    suspend fun cancelTimer(params: Map<String, String>): SkillResult {
        val running = answers.running()
        params[CancelClockQuestion.ITEMS]?.let { asked ->
            return cancelEach(asked, running, { it.id }, ::state, { answers.kind(if (LockedActionGate.personalReadsAllowed()) it else it.copy(label = null), running) }, "timers running") { timer, _ -> true.also { clockRepository.cancelTimer(timer.id) } }
        }
        val timer = running.firstOrNull { it.id == params[CancelClockQuestion.ID] } ?: return SkillResult.DirectReply("That timer isn't running any more, so I haven't cancelled anything.")
        if (state(timer) != params[CancelClockQuestion.STATE]) return SkillResult.DirectReply("That timer has changed since I asked, so I haven't cancelled it.")
        clockRepository.cancelTimer(timer.id)
        return SkillResult.Success("Cancelled your ${answers.kind(if (LockedActionGate.personalReadsAllowed()) timer else timer.copy(label = null), running)}.")
    }

    /** "All of them": each one that the question named, when it is still there and the same. The reply names them, and says what is left. */
    private suspend fun <T> cancelEach(
        asked: String,
        all: List<T>,
        id: (T) -> String,
        state: (T) -> String,
        name: (T) -> String,
        kind: String,
        cancel: suspend (one: T, isSkip: Boolean) -> Boolean,
    ): SkillResult {
        val items = CancelClockQuestion.items(asked)
        val skips = items.filter { it.isSkip }.map { it.id }.toSet()
        val same = all.filter { one -> items.any { it.id == id(one) && it.state == state(one) } }.filter { cancel(it, id(it) in skips) }
        if (same.isEmpty()) return SkillResult.DirectReply("None of them is ${kind.substringAfter(' ')} as it was when I asked, so I haven't cancelled anything.")
        val missed = items.size - same.size
        val left = all.size - same.size
        val names = same.map { "your ${name(it)}" + if (id(it) in skips) " for one day" else "" }
        val isStillOn = same.any { id(it) in skips }
        return SkillResult.Success(
            "Cancelled ${if (names.size == 1) names.single() else names.dropLast(1).joinToString(", ") + " and " + names.last()}." +
                (if (isStillOn) " What repeats is still on for the other days." else "") +
                when (missed) {
                    0 -> ""
                    1 -> " One of them has changed or isn't ${kind.substringAfter(' ')} any more, so I haven't cancelled that one."
                    else -> " $missed of them have changed or aren't ${kind.substringAfter(' ')} any more, so I haven't cancelled those."
                } +
                if (left == 0 || missed > 0) "" else " You still have $left other ${if (left == 1) kind.replaceFirst("s ", " ") else kind}.",
        )
    }

    // ---- The question -----------------------------------------------------------------------------------------------------

    private fun ask(intentName: String, items: List<Item>, question: (hasNames: Boolean) -> String): SkillResult = SkillResult.SlotQuestion(
        CancelClockQuestion.ask(intentName, items, question(LockedActionGate.personalReadsAllowed()), quiet = question(false), now = LocalDateTime.now(clock)),
    )

    private fun choices(items: List<String>): String = items.dropLast(1).joinToString(", ") + " or " + items.last()

    private fun withArticle(name: String): String = (if (AN.containsMatchIn(name)) "an " else "a ") + name

    companion object {
        private const val MAX_LISTED = 5
        private const val CANT_SKIP = "I can't skip just that day."
        private val AN = Regex("^(?:[aeiou]|8|11\\b|18\\b)", RegexOption.IGNORE_CASE)

        /** True when [params] of cancel_alarm or cancel_timer are the answer to the question. They never cancel another one. */
        fun isAnswer(params: Map<String, String>): Boolean = CancelClockQuestion.ITEMS in params || CancelClockQuestion.ID in params || CancelClockQuestion.STATE in params
    }
}
