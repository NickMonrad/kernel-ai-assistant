package com.kernel.ai.core.skills.natives

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/**
 * #2774: abbreviated month names route as important dates but the MMMM formatters only read full month names, so
 * "jan fifth" and "sept 20th" failed with "Could not parse date". Each abbreviation, with or without a full stop,
 * is canonicalised to its full name before parsing, in every form a full name is accepted.
 */
class AbbreviatedMonthParsingTest {

    @ParameterizedTest(name = "important date: {0} -> month {1}, day {2}")
    @CsvSource(
        "jan fifth,1,5",
        "JAN FIFTH,1,5",
        "sept 20th,9,20",
        "SEPT 20TH,9,20",
        "20 aug,8,20",
        "20 AUG,8,20",
        "feb the second,2,2",
        "FEB THE SECOND,2,2",
        "jan. fifth,1,5",
        "feb. the second,2,2",
        "dec. 25,12,25",
        "DEC. 25,12,25",
        "5 jan,1,5",
        "5th of jan,1,5",
        "fifth of jan,1,5",
    )
    fun `abbreviated months parse in every form a full name is accepted`(input: String, month: Int, day: Int) {
        val parsed = parseImportantDateInput(input)
        assertEquals(month, parsed?.month, "month of '$input'")
        assertEquals(day, parsed?.day, "day of '$input'")
    }

    @ParameterizedTest(name = "important date with a year: {0} -> {1}-{2}-{3}")
    @CsvSource(
        "5 Jan 2027,1,5,2027",
        "5 JAN 2027,1,5,2027",
        "25 dec 2027,12,25,2027",
        "dec 25 2027,12,25,2027",
    )
    fun `abbreviated months parse with a year`(input: String, month: Int, day: Int, year: Int) {
        val parsed = parseImportantDateInput(input)
        assertEquals(month, parsed?.month, "month of '$input'")
        assertEquals(day, parsed?.day, "day of '$input'")
        assertEquals(year, parsed?.year, "year of '$input'")
    }

    @ParameterizedTest(name = "every abbreviation: {0} -> month {1}")
    @CsvSource(
        "jan,1", "feb,2", "mar,3", "apr,4", "jun,6", "jul,7",
        "aug,8", "sep,9", "sept,9", "oct,10", "nov,11", "dec,12",
    )
    fun `every abbreviation parses bare, with a full stop and in upper case`(abbreviation: String, month: Int) {
        for (form in listOf("$abbreviation 5", "$abbreviation. 5", "$abbreviation 5".uppercase())) {
            val parsed = parseImportantDateInput(form)
            assertEquals(month, parsed?.month, "month of '$form'")
            assertEquals(5, parsed?.day, "day of '$form'")
        }
    }

    @Test
    fun `may still parses as a full month name`() {
        val parsed = parseImportantDateInput("may 20th")
        assertEquals(5, parsed?.month)
        assertEquals(20, parsed?.day)
    }

    @ParameterizedTest(name = "not a date: {0}")
    @CsvSource(
        "jan is my neighbour",
        "my friend jan called",
        "maria called",
        "jane 15",
    )
    fun `an abbreviation inside a non-date sentence is not touched`(input: String) {
        assertNull(parseImportantDateInput(input), "'$input' should not parse as a date")
    }

    @Test
    fun `canonicaliseMonthAbbreviations rewrites whole-word abbreviations only`() {
        assertEquals("January fifth", canonicaliseMonthAbbreviations("jan fifth"))
        assertEquals("December 25", canonicaliseMonthAbbreviations("Dec. 25"))
        assertEquals("September 20", canonicaliseMonthAbbreviations("SEPT 20"))
        // Full names and longer words are untouched.
        assertEquals("january", canonicaliseMonthAbbreviations("january"))
        assertEquals("jane", canonicaliseMonthAbbreviations("jane"))
        assertEquals("march", canonicaliseMonthAbbreviations("march"))
        assertEquals("september", canonicaliseMonthAbbreviations("september"))
    }
}