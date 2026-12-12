package com.kernel.ai.core.skills.natives

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.DayOfWeek
import java.time.LocalDate

/** #2447: NZ public holiday rules (King's Birthday, Labour Day, Matariki) answered offline. */
class NzPublicHolidaysTest {

    private fun date(answer: NzHolidayAnswer?): LocalDate =
        (answer as NzHolidayAnswer.Date).date

    private fun answer(text: String, yearWord: String? = null, today: LocalDate, preferPast: Boolean = false) =
        NzPublicHolidays.answer(text, yearWord, today, preferPast)

    // ── King's Birthday: first Monday in June ──

    @ParameterizedTest(name = "King's Birthday {0} is {1}")
    @CsvSource("2025,2025-06-02", "2026,2026-06-01", "2027,2027-06-07", "2030,2030-06-03")
    fun kingsBirthdayIsFirstMondayInJune(year: Int, expected: LocalDate) {
        assertEquals(expected, NzPublicHolidays.dateIn(NzPublicHoliday.KINGS_BIRTHDAY, year))
        assertEquals(DayOfWeek.MONDAY, expected.dayOfWeek)
        assertTrue(expected.dayOfMonth <= 7)
    }

    @Test
    fun kingsBirthdayAskedAfterThisYearsDatePassedGivesNextYear() {
        // Today is 12 Dec 2026, after the 2026 date. A plain question means the next occurrence.
        val today = LocalDate.of(2026, 12, 12)
        assertEquals(LocalDate.of(2027, 6, 7), date(answer("King's Birthday", today = today)))
    }

    @Test
    fun kingsBirthdayWithThisYearBeforeTheDateGivesThisYear() {
        val today = LocalDate.of(2026, 3, 1)
        assertEquals(LocalDate.of(2026, 6, 1), date(answer("King's Birthday", yearWord = "this", today = today)))
    }

    @Test
    fun kingsBirthdayNextYearWordGivesTheFollowingYear() {
        val today = LocalDate.of(2026, 3, 1)
        assertEquals(LocalDate.of(2027, 6, 7), date(answer("king's birthday", yearWord = "next", today = today)))
    }

    // ── Labour Day: fourth Monday in October ──

    @ParameterizedTest(name = "Labour Day {0} is {1}")
    @CsvSource("2025,2025-10-27", "2026,2026-10-26", "2027,2027-10-25", "2031,2031-10-27")
    fun labourDayIsFourthMondayInOctober(year: Int, expected: LocalDate) {
        assertEquals(expected, NzPublicHolidays.dateIn(NzPublicHoliday.LABOUR_DAY, year))
        assertEquals(DayOfWeek.MONDAY, expected.dayOfWeek)
    }

    @Test
    fun labourDayAskedAfterThisYearsDatePassedGivesNextYear() {
        val today = LocalDate.of(2026, 12, 12)
        assertEquals(LocalDate.of(2027, 10, 25), date(answer("Labour Day", today = today)))
    }

    @Test
    fun labourDayWithNextYearWordGivesTheFollowingYear() {
        val today = LocalDate.of(2026, 1, 10)
        assertEquals(LocalDate.of(2027, 10, 25), date(answer("labour day", yearWord = "next", today = today)))
    }

    @Test
    fun labourDayWithAnExplicitYear() {
        val today = LocalDate.of(2026, 1, 10)
        assertEquals(LocalDate.of(2031, 10, 27), date(answer("Labour Day 2031", today = today)))
    }

    // ── Matariki: table from the Act, Schedule 1 ──

    @ParameterizedTest(name = "Matariki {0} is {1}")
    @CsvSource(
        "2022,2022-06-24", "2023,2023-07-14", "2024,2024-06-28", "2025,2025-06-20", "2026,2026-07-10",
        "2027,2027-06-25", "2028,2028-07-14", "2029,2029-07-06", "2030,2030-06-21", "2031,2031-07-11",
        "2032,2032-07-02", "2033,2033-06-24", "2034,2034-07-07", "2035,2035-06-29", "2036,2036-07-18",
        "2037,2037-07-10", "2038,2038-06-25", "2039,2039-07-15", "2040,2040-07-06", "2041,2041-07-19",
        "2042,2042-07-11", "2043,2043-07-03", "2044,2044-06-24", "2045,2045-07-07", "2046,2046-06-29",
        "2047,2047-07-19", "2048,2048-07-03", "2049,2049-06-25", "2050,2050-07-15", "2051,2051-06-30",
        "2052,2052-06-21",
    )
    fun matarikiTableMatchesScheduleOne(year: Int, expected: LocalDate) {
        assertEquals(expected, NzPublicHolidays.dateIn(NzPublicHoliday.MATARIKI, year))
    }

    @Test
    fun everyMatarikiDateIsAFriday() {
        for (year in 2022..2052) {
            val date = NzPublicHolidays.dateIn(NzPublicHoliday.MATARIKI, year)
            assertEquals(DayOfWeek.FRIDAY, date?.dayOfWeek, "Matariki $year")
        }
    }

    @Test
    fun matarikiOutsideTheTableIsNotSet() {
        assertNull(NzPublicHolidays.dateIn(NzPublicHoliday.MATARIKI, 2021))
        assertNull(NzPublicHolidays.dateIn(NzPublicHoliday.MATARIKI, 2053))
        assertEquals(
            NzHolidayAnswer.NotSet(NzPublicHoliday.MATARIKI, 2053),
            answer("Matariki", yearWord = "next", today = LocalDate.of(2052, 8, 1)),
        )
    }

    @Test
    fun matarikiExplicitYearOutsideTheTableSaysNotSet() {
        val today = LocalDate.of(2026, 1, 10)
        assertEquals(
            NzHolidayAnswer.NotSet(NzPublicHoliday.MATARIKI, 2060),
            answer("Matariki 2060", today = today),
        )
        assertEquals(
            NzHolidayAnswer.NotSet(NzPublicHoliday.MATARIKI, 2021),
            answer("Matariki 2021", today = today),
        )
    }

    @Test
    fun matarikiAskedAfterThisYearsDatePassedGivesNextYear() {
        // 2026 is 10 July. On 12 Dec 2026 the next Matariki is 2027.
        val today = LocalDate.of(2026, 12, 12)
        assertEquals(LocalDate.of(2027, 6, 25), date(answer("Matariki", today = today)))
    }

    @Test
    fun matarikiThisYearAfterItPassedGivesThisYearsDate() {
        val today = LocalDate.of(2026, 12, 12)
        assertEquals(LocalDate.of(2026, 7, 10), date(answer("Matariki", yearWord = "this", today = today)))
    }

    @Test
    fun matarikiNextYearWithAnExplicitYearReadsTheTable() {
        val today = LocalDate.of(2026, 12, 12)
        assertEquals(LocalDate.of(2028, 7, 14), date(answer("Matariki 2028", today = today)))
        assertEquals(LocalDate.of(2027, 6, 25), date(answer("matariki", yearWord = "next", today = LocalDate.of(2026, 3, 1))))
    }

    @Test
    fun matarikiWithPreferPastGivesTheLastOccurrence() {
        // In March 2026 the last Matariki is the 2025 date.
        val today = LocalDate.of(2026, 3, 1)
        assertEquals(LocalDate.of(2025, 6, 20), date(answer("Matariki", today = today, preferPast = true)))
    }

    // ── Name matching and royal birthdays ──

    @ParameterizedTest(name = "\"{0}\" names {1}")
    @CsvSource(
        "King's Birthday, KINGS_BIRTHDAY",
        "the king's birthday, KINGS_BIRTHDAY",
        "Kings Birthday, KINGS_BIRTHDAY",
        "King’s Birthday, KINGS_BIRTHDAY",
        "labour day, LABOUR_DAY",
        "Labor Day, LABOUR_DAY",
        "Matariki, MATARIKI",
        "Queen's Birthday, KINGS_BIRTHDAY",
        "queens birthday, KINGS_BIRTHDAY",
        "the Matariki, MATARIKI",
    )
    fun nameOfMatchesHolidayPhrases(text: String, expected: String) {
        assertEquals(expected, NzPublicHolidays.nameOf(text)?.name)
    }

    @Test
    fun nameOfIgnoresOtherPhrases() {
        assertNull(NzPublicHolidays.nameOf("Christmas"))
        assertNull(NzPublicHolidays.nameOf("mum's birthday"))
    }

    @Test
    fun queensBirthdayIsTheKingsBirthdayPublicHoliday() {
        // The holiday was renamed from Queen's Birthday to King's Birthday in 2023.
        val today = LocalDate.of(2026, 3, 1)
        assertEquals(LocalDate.of(2026, 6, 1), date(answer("Queen's Birthday", yearWord = "this", today = today)))
        assertEquals(LocalDate.of(2027, 6, 7), date(answer("queen's birthday", yearWord = "next", today = today)))
    }

    @Test
    fun trailingPunctuationDoesNotStopTheAnswer() {
        val today = LocalDate.of(2026, 1, 10)
        assertEquals(LocalDate.of(2026, 7, 10), date(answer("Matariki?", today = today)))
        assertEquals(LocalDate.of(2026, 6, 1), date(answer("King's Birthday?", today = today)))
        assertEquals(LocalDate.of(2026, 10, 26), date(answer("Labour Day!", today = today)))
    }

    @Test
    fun explicitYearWithIn() {
        val today = LocalDate.of(2026, 1, 10)
        assertEquals(LocalDate.of(2027, 6, 25), date(answer("Matariki in 2027", today = today)))
        assertEquals(LocalDate.of(2027, 6, 7), date(answer("King's Birthday in 2027?", today = today)))
    }

    @Test
    fun answerIsNullForAPhraseThatIsNotAHoliday() {
        assertNull(answer("Christmas", today = LocalDate.of(2026, 1, 10)))
    }

    @ParameterizedTest(name = "\"{0}\" is a royal birthday")
    @CsvSource("King's Birthday", "king's birthday", "Queen's birthday", "queens birthday", "the King’s birthday")
    fun royalBirthdaysAreNotCalendarBirthdays(text: String) {
        assertTrue(NzPublicHolidays.isRoyalBirthday(text))
    }

    @ParameterizedTest(name = "\"{0}\" is a calendar birthday")
    @CsvSource("mum's birthday", "Sam's birthday", "my birthday", "Freya birthday", "Mike King's birthday", "Mike Queen's birthday")
    fun ordinaryBirthdaysStillUseTheCalendar(text: String) {
        assertFalse(NzPublicHolidays.isRoyalBirthday(text))
    }
}
