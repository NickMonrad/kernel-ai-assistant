package com.kernel.ai.core.skills.natives

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/**
 * #2741: every May date parses in the forms the other months accept. "may" is also a modal verb, so the fix
 * canonicalises an exact month name at any length and keeps fuzzy correction at 4+ characters: a sentence where
 * "may" is a verb still reads as no date.
 */
class MayDateParsingTest {

    @ParameterizedTest(name = "important date: {0} -> month {1}, day {2}")
    @CsvSource(
        "1st of may,5,1",
        "may 20th,5,20",
        "20 may,5,20",
        "may 20,5,20",
        "20th of may,5,20",
        "the 1st of may,5,1",
        "may the twentieth,5,20",
        "the twentieth of may,5,20",
        "may twentieth,5,20",
        "twentieth of may,5,20",
        "twenty first of may,5,21",
        "may twenty-first,5,21",
    )
    fun `may parses in every form the other months accept`(input: String, month: Int, day: Int) {
        val parsed = parseImportantDateInput(input)
        assertEquals(month, parsed?.month, "month of '$input'")
        assertEquals(day, parsed?.day, "day of '$input'")
    }

    @ParameterizedTest(name = "important date with a year: {0} -> {1}-{2}-{3}")
    @CsvSource(
        "may 20th 2027,5,20,2027",
        "20th of may 2027,5,20,2027",
        "20 may 2027,5,20,2027",
        "may the twentieth 2027,5,20,2027",
    )
    fun `may parses with a year`(input: String, month: Int, day: Int, year: Int) {
        val parsed = parseImportantDateInput(input)
        assertEquals(month, parsed?.month, "month of '$input'")
        assertEquals(day, parsed?.day, "day of '$input'")
        assertEquals(year, parsed?.year, "year of '$input'")
    }

    @ParameterizedTest(name = "parity with december: {0}")
    @CsvSource(
        "1st of may,1st of december",
        "may 20th,december 20th",
        "20 may,20 december",
        "may the twentieth,december the twentieth",
        "the twentieth of may,the twentieth of december",
    )
    fun `a may date parses as its december counterpart`(may: String, december: String) {
        val mayParsed = parseImportantDateInput(may)
        val decemberParsed = parseImportantDateInput(december)
        assertEquals(decemberParsed?.day, mayParsed?.day, "day parity for '$may'")
        assertEquals(5, mayParsed?.month, "month of '$may'")
        assertEquals(12, decemberParsed?.month, "month of '$december'")
    }

    @Test
    fun `an optional the between month and spoken ordinal parses`() {
        val may = parseImportantDateInput("may the twentieth")
        assertEquals(5, may?.month)
        assertEquals(20, may?.day)
        val dec = parseImportantDateInput("december the twentieth")
        assertEquals(12, dec?.month)
        assertEquals(20, dec?.day)
    }

    @ParameterizedTest(name = "may as a verb is not a date: {0}")
    @CsvSource(
        "I may be late",
        "may be late",
        "she may come",
        "I may go first",
        "may the odds be ever in your favour",
    )
    fun `may as a modal verb still reads as no date`(input: String) {
        assertNull(parseImportantDateInput(input), "'$input' should not parse as a date")
    }

    @Test
    fun `correctMonthSpelling canonicalises may at any length but does not fuzzy-correct 3-character words`() {
        assertEquals("May 20", correctMonthSpelling("may 20"))
        assertEquals("May 20", correctMonthSpelling("MAY 20"))
        // "map", "man" and "mat" are within edit distance 1 of "May" but are common words, not misspellings.
        assertEquals("map 20", correctMonthSpelling("map 20"))
        assertEquals("man 20", correctMonthSpelling("man 20"))
        assertEquals("mat 20", correctMonthSpelling("mat 20"))
        assertNull(parseImportantDateInput("map 20"))
    }
}