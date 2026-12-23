package com.kernel.ai.notification

import com.kernel.ai.core.datetime.DateTimeStyle
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Up to this many missed reminders are each shown; more than this become one summary (#2209). */
internal const val MISSED_INDIVIDUAL_LIMIT = 3

/** How missed list reminders are shown after a restart (#2209). */
internal sealed interface MissedPresentation {
    data object None : MissedPresentation
    data object Individual : MissedPresentation
    data class Summary(val count: Int) : MissedPresentation
}

internal fun missedPresentation(count: Int): MissedPresentation = when {
    count <= 0 -> MissedPresentation.None
    count <= MISSED_INDIVIDUAL_LIMIT -> MissedPresentation.Individual
    else -> MissedPresentation.Summary(count)
}

/**
 * Says when a missed reminder was due, in the user's Date & time setting (#2202). The year is shown only when the due
 * date is not in [today]'s year, so "Was due Mon 22 Jun at 3:00 pm" reads naturally in the same year.
 */
internal fun formatDueText(dueAtMs: Long, zone: ZoneId, style: DateTimeStyle, today: LocalDate): String {
    val due = Instant.ofEpochMilli(dueAtMs).atZone(zone).toLocalDateTime()
    val text = if (due.year == today.year) {
        "${JandalDateTimeFormat.formatWeekdayDayMonth(due.toLocalDate(), style)} at ${JandalDateTimeFormat.formatTime(due.toLocalTime(), style)}"
    } else {
        JandalDateTimeFormat.formatWeekdayDateAtTime(due, style)
    }
    return "Was due $text"
}

/** Summary title. Says "missed", not why: the app cannot know the phone was off (#2209). */
internal fun missedSummaryTitle(count: Int): String = "$count list reminders were missed"
