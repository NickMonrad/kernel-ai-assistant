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
                val end = if (AlarmChange.OLD_DAY in params && ringsOnSeveralDays(alarm)) "Shall I cancel it for all days?" else "Shall I cancel it?"
                ask("cancel_alarm", different.map(::item)) { hasNames -> "You have an alarm for ${describe(alarm, hasNames)}. $end" }
            }
            else -> {
                val listed = different.take(MAX_LISTED)
                val first = "You have ${different.size} alarms ${if (params.isEmpty()) "on" else "that fit"}." + if (different.size > MAX_LISTED) " These are the next $MAX_LISTED." else ""
                ask("cancel_alarm", listed.map(::item)) { hasNames -> "$first Which one should I cancel: ${choices(listed.map { describe(it, hasNames) })}?" }
            }
        }
    }

    private fun item(alarm: ClockAlarm) = Item(
        alarm.id, alarm.triggerAtMillis, alarm.label?.takeIf { LockedActionGate.personalReadsAllowed() }, state(alarm),
        clock = clockTime(alarm).toString(), repeats = if (alarm.repeatRule is AlarmRepeatRule.OneOff) null else mover.repeats(alarm.repeatRule),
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

    private fun ringsOnSeveralDays(alarm: ClockAlarm): Boolean = when (val rule = alarm.repeatRule) {
        is AlarmRepeatRule.OneOff -> false
        AlarmRepeatRule.Daily -> true
        is AlarmRepeatRule.SelectedWeekdays -> DayOfWeek.entries.count(rule::includes) > 1
    }

    /** What the question was about. The name is not written out. */
    private fun state(alarm: ClockAlarm): String = with(alarm) { "$hour:$minute $repeatRule $triggerAtMillis $timeZoneId ${label.orEmpty().hashCode()}" }

    suspend fun cancelAlarm(params: Map<String, String>): SkillResult {
        val all = alarmsOn()
        params[CancelClockQuestion.ITEMS]?.let { asked ->
            return cancelEach(asked, all, { it.id }, ::state, { "${describe(it, LockedActionGate.personalReadsAllowed())} alarm" }, clockRepository::cancelAlarm, "alarms on")
        }
        val alarm = all.firstOrNull { it.id == params[CancelClockQuestion.ID] } ?: return SkillResult.DirectReply("That alarm isn't on any more, so I haven't cancelled anything.")
        if (state(alarm) != params[CancelClockQuestion.STATE]) return SkillResult.DirectReply("That alarm has changed since I asked, so I haven't cancelled it.")
        clockRepository.cancelAlarm(alarm.id)
        val hasTwin = all.any { it.id != alarm.id && state(it) == state(alarm) }
        return SkillResult.Success("Cancelled your ${time(alarm)} alarm." + if (hasTwin) " You have another one for the same time." else "")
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
            return cancelEach(asked, running, { it.id }, ::state, { answers.kind(if (LockedActionGate.personalReadsAllowed()) it else it.copy(label = null), running) }, clockRepository::cancelTimer, "timers running")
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
        cancel: suspend (String) -> Unit,
        kind: String,
    ): SkillResult {
        val items = CancelClockQuestion.items(asked)
        val same = all.filter { one -> items.any { it.id == id(one) && it.state == state(one) } }
        if (same.isEmpty()) return SkillResult.DirectReply("None of them is ${kind.substringAfter(' ')} as it was when I asked, so I haven't cancelled anything.")
        same.forEach { cancel(id(it)) }
        val missed = items.size - same.size
        val left = all.size - same.size
        val names = same.map { "your ${name(it)}" }
        return SkillResult.Success(
            "Cancelled ${if (names.size == 1) names.single() else names.dropLast(1).joinToString(", ") + " and " + names.last()}." +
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
        private val AN = Regex("^(?:[aeiou]|8|11\\b|18\\b)", RegexOption.IGNORE_CASE)

        /** True when [params] of cancel_alarm or cancel_timer are the answer to the question. They never cancel another one. */
        fun isAnswer(params: Map<String, String>): Boolean = CancelClockQuestion.ITEMS in params || CancelClockQuestion.ID in params || CancelClockQuestion.STATE in params
    }
}
