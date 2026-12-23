package com.kernel.ai.notification

import com.kernel.ai.core.datetime.DateFormatChoice
import com.kernel.ai.core.datetime.DateTimeStyle
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** How missed list reminders are shown after a restart (#2209): one each up to three, else one summary. */
class MissedListReminderPresentationTest {
    private val zone = ZoneId.of("Pacific/Auckland")
    private val style = DateTimeStyle(twentyFourHour = false, date = DateFormatChoice.DAY_MONTH_YEAR, locale = Locale.US)
    private val dueAt = 1_782_097_200_000L // Mon 22 Jun 2026, 3:00 pm in Auckland

    @Test
    fun `no missed reminders shows nothing`() {
        assertEquals(MissedPresentation.None, missedPresentation(0))
    }

    @Test
    fun `one to three missed reminders are each shown once`() {
        assertEquals(MissedPresentation.Individual, missedPresentation(1))
        assertEquals(MissedPresentation.Individual, missedPresentation(3))
    }

    @Test
    fun `more than three missed reminders become one summary, not a flood`() {
        assertEquals(MissedPresentation.Summary(count = 4), missedPresentation(4))
        assertEquals(MissedPresentation.Summary(count = 40), missedPresentation(40))
    }

    @Test
    fun `missed reminder says when it was due, in the same year`() {
        assertEquals("Was due Mon 22 Jun at 3:00 pm", formatDueText(dueAt, zone, style, LocalDate.of(2026, 9, 1)))
    }

    @Test
    fun `missed reminder from an earlier year includes the year`() {
        assertEquals("Was due Mon 22 Jun 2026 at 3:00 pm", formatDueText(dueAt, zone, style, LocalDate.of(2027, 1, 5)))
    }

    @Test
    fun `summary title says missed, not that the phone was off`() {
        assertEquals("4 list reminders were missed", missedSummaryTitle(4))
    }
}
