package com.kernel.ai.core.skills.natives

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.DateTimeException
import java.time.LocalDate

/** #2698 LOW: 29 February in a non-leap year is the next leap year's 29 February; other impossible dates still throw. */
class RecurringLeapDayTest {

    @Test
    fun `29 february in 2026 rolls to 29 february 2028`() {
        assertEquals(LocalDate.of(2028, 2, 29), resolveRecurringDate(2, 29, LocalDate.of(2026, 12, 21)))
    }

    @Test
    fun `29 february in a leap year stays in that year`() {
        assertEquals(LocalDate.of(2028, 2, 29), resolveRecurringDate(2, 29, LocalDate.of(2027, 12, 21)))
    }

    @Test
    fun `31 april still throws`() {
        assertThrows(DateTimeException::class.java) { resolveRecurringDate(4, 31, LocalDate.of(2026, 12, 21)) }
    }

    @Test
    fun `past 29 february from 10 jan 2028 steps back to 29 feb 2024, not forward`() {
        assertEquals(LocalDate.of(2024, 2, 29), resolveRecurringDate(2, 29, LocalDate.of(2028, 1, 10), preferPast = true))
    }

    @Test
    fun `past 29 february from 21 dec 2026 is 29 feb 2024`() {
        assertEquals(LocalDate.of(2024, 2, 29), resolveRecurringDate(2, 29, LocalDate.of(2026, 12, 21), preferPast = true))
    }

    @Test
    fun `past 29 february from 1 jan 2100 is 29 feb 2096`() {
        assertEquals(LocalDate.of(2096, 2, 29), resolveRecurringDate(2, 29, LocalDate.of(2100, 1, 1), preferPast = true))
    }
}
