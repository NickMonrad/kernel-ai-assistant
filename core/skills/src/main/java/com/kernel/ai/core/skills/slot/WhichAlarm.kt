package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.AlarmChange
import com.kernel.ai.core.skills.normalizeSpokenClock
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** The slot of "Which one should I change?" (#3326). */
const val WHICH_ALARM_SLOT = "which_alarm"

/** The reply when the question is not answered. */
const val WHICH_ALARM_GIVEUP_REPLY = "OK, I haven't changed any alarm."

/** A question about moving an alarm, or about cancelling an alarm or a timer (#3421). Nothing has changed yet, so it may be asked again where the answer can be taken. */
fun isAlarmQuestion(request: PendingSlotRequest): Boolean =
    request.intentName == AlarmChange.INTENT || request.existingParams[AlarmChange.REPLACE] == "true" || request.missingSlot.name == CANCEL_CLOCK_SLOT

/** What a reply to the question does. Shared by chat and the Actions screen. */
sealed interface WhichAlarmStep {
    /** One alarm was named: the request runs with [params]. */
    data class Chosen(val params: Map<String, String>) : WhichAlarmStep

    data class Reask(val request: PendingSlotRequest) : WhichAlarmStep

    data object GiveUp : WhichAlarmStep

    /** The user moved on: the message is a request of its own. */
    data object NotAnAnswer : WhichAlarmStep
}

/** #3326: reads the reply to the which-alarm question: a name, a time, a day or a position. It never picks on a guess. */
object WhichAlarm {
    internal const val CANDIDATES = "which_alarm_candidates"
    internal const val CHOICES = "choices"

    internal data class Candidate(val id: String, val atMillis: Long, val label: String?)

    private val NOT_LETTERS = Regex("[^\\p{L}\\d]+")
    private val AROUND_IT = setOf("the", "my", "one", "alarm", "please", "um", "called", "named", "for", "on")
    private val DAY_WORD = Regex("\\b(today|tonight|tomorrow)(?:['\u2019]s)?\\b", RegexOption.IGNORE_CASE)
    private val ALARM_WORD = Regex("\\balarm\\b", RegexOption.IGNORE_CASE)

    /** A name as it is compared: "Wake-up" and "wake up" are the same. */
    internal fun key(name: String): String = name.lowercase().replace(NOT_LETTERS, " ").trim()

    internal fun toJson(candidates: List<Candidate>): String = JSONArray().apply {
        candidates.forEach { put(JSONObject().put("id", it.id).put("time", it.atMillis).put("label", it.label)) }
    }.toString()

    private fun parse(json: String?): List<Candidate> = runCatching {
        val array = JSONArray(json.orEmpty())
        (0 until array.length()).map { i ->
            array.getJSONObject(i).let { Candidate(it.getString("id"), it.getLong("time"), if (it.isNull("label")) null else it.optString("label").ifBlank { null }) }
        }
    }.getOrDefault(emptyList())

    fun step(pending: PendingSlotRequest, reply: String, now: LocalDateTime = LocalDateTime.now()): WhichAlarmStep {
        val candidates = parse(pending.existingParams[CANDIDATES])
        val index = byName(reply, candidates) ?: byDayWord(reply, candidates, now)
        val resolution = index?.let { WhichReminderResolution.Selected(listOf(it.toLong())) }
            ?: WhichReminderResolver.resolve(
                normalizeSpokenClock(reply.trim().trimEnd('.', '!', '?')).replace(ALARM_WORD, "one"),
                candidates.mapIndexed { i, it -> WhichReminderCandidate(i.toLong(), it.atMillis) },
            )
        return when (resolution) {
            is WhichReminderResolution.Selected ->
                resolution.ids.singleOrNull()?.let { WhichAlarmStep.Chosen(pending.existingParams - CANDIDATES - CHOICES + (AlarmChange.ALARM_ID to candidates[it.toInt()].id)) }
                    ?: reask(pending)
            WhichReminderResolution.Reask -> reask(pending)
            WhichReminderResolution.NotAnAnswer -> WhichAlarmStep.NotAnAnswer
            WhichReminderResolution.Decline -> WhichAlarmStep.GiveUp
        }
    }

    private fun reask(pending: PendingSlotRequest): WhichAlarmStep {
        val misses = nextMissCount(pending.misses, cap = WHICH_REMINDER_MAX_RETRIES) ?: return WhichAlarmStep.GiveUp
        return WhichAlarmStep.Reask(pending.copy(missingSlot = pending.missingSlot.copy(promptTemplate = withRetryApology(pending.missingSlot.promptTemplate)), misses = misses))
    }

    private fun byName(reply: String, candidates: List<Candidate>): Int? {
        val said = key(reply).split(' ').filter { it !in AROUND_IT }.joinToString(" ")
        if (said.isEmpty()) return null
        return candidates.indices.filter { i -> candidates[i].label?.let { name -> key(name).split(' ').filter { it !in AROUND_IT }.joinToString(" ") == said } == true }.singleOrNull()
    }

    /** "Tomorrow's one", "the one tomorrow". With a time beside it the time is what tells. */
    private fun byDayWord(reply: String, candidates: List<Candidate>, now: LocalDateTime): Int? {
        val day = DAY_WORD.find(reply) ?: return null
        val rest = key(reply.replace(day.value, " ", ignoreCase = true)).split(' ').filter { it.isNotEmpty() && it !in AROUND_IT && it != "at" }
        if (rest.isNotEmpty()) return null
        val date = if (day.groupValues[1].equals("tomorrow", ignoreCase = true)) now.toLocalDate().plusDays(1) else now.toLocalDate()
        return candidates.indices.filter { Instant.ofEpochMilli(candidates[it].atMillis).atZone(ZoneId.systemDefault()).toLocalDate() == date }.singleOrNull()
    }
}
