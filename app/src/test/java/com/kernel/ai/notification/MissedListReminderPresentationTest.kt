package com.kernel.ai.notification

import java.time.ZoneId
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** How missed list reminders are shown after a restart (#2209): one each up to three, else one summary. */
class MissedListReminderPresentationTest {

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
    fun `missed reminder text says when it was due`() {
        val dueAt = 1_782_097_200_000L // Mon 22 Jun 2026, 3:00 PM in Auckland

        val text = formatDueText(dueAt, ZoneId.of("Pacific/Auckland"), Locale.US)

        assertEquals("Was due Mon 22 Jun, 3:00 PM", text)
    }
}
