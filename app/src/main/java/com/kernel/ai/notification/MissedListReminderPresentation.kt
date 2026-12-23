package com.kernel.ai.notification

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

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

/** Says when a missed reminder was due, for example "Was due Mon 22 Jun, 3:00 PM" (#2209). */
internal fun formatDueText(dueAtMs: Long, zone: ZoneId, locale: Locale): String {
    val due = DateTimeFormatter.ofPattern("EEE d MMM, h:mm a", locale)
        .format(Instant.ofEpochMilli(dueAtMs).atZone(zone))
    return "Was due $due"
}
