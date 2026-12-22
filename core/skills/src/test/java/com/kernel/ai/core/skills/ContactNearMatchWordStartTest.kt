package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** "Closest contact" help for a failed lookup (#2975). Made-up names only. */
class ContactNearMatchWordStartTest {

    @Test
    fun `a two-letter start of a name is a closest contact for the failure text`() {
        assertEquals(listOf("Norman Hale"), ContactLookupRecovery.nearMatches("No", listOf("Norman Hale")))
    }

    @Test
    fun `a word start is a closest contact when the name is longer`() {
        assertEquals(listOf("Samuel Ng"), ContactLookupRecovery.nearMatches("Sam", listOf("Samuel Ng")))
    }

    @ParameterizedTest(name = "\"{0}\" is not a closest contact for \"{1}\" (middle of a word)")
    @CsvSource(
        "um, Mum",
        "ok, Brooke",
        "it, Smith",
        "ann, Joanne",
    )
    fun `a middle-of-word part is never a closest contact`(query: String, candidate: String) {
        assertTrue(ContactLookupRecovery.nearMatches(query, listOf(candidate)).isEmpty())
    }

    @Test
    fun `one letter is too short to suggest anyone`() {
        assertTrue(ContactLookupRecovery.nearMatches("N", listOf("Norman Hale")).isEmpty())
    }
}
