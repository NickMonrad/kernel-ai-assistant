package com.kernel.ai.core.memory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #3004 / #3013: one folding rule for nicknames and contact names. */
class ContactNameFoldingTest {

    @Test
    fun `Latin accents, case and Unicode form fold to plain letters`() {
        assertEquals("nana", ContactNameFolding.fold("Nānā"))
        assertEquals("nana", ContactNameFolding.fold("nana\u0304"))
        assertEquals("jose", ContactNameFolding.fold("José"))
        assertEquals("plumber", ContactNameFolding.fold("Plumber"))
    }

    @Test
    fun `hyphens and runs of spaces fold to one space`() {
        assertEquals("nana jo", ContactNameFolding.fold("Nānā-Jo"))
        assertEquals("nana jo", ContactNameFolding.fold("  Nana   Jo "))
    }

    @Test
    fun `non-Latin marks are kept`() {
        assertEquals(false, ContactNameFolding.fold("ぱぱ") == ContactNameFolding.fold("はは"))
        assertEquals(false, ContactNameFolding.fold("कि") == ContactNameFolding.fold("की"))
    }

    @Test
    fun `a marks-only text keeps its spelling and is not empty`() {
        assertEquals("\u0301", ContactNameFolding.fold("\u0301"))
    }

    @Test
    fun `spelling keeps accents but ignores case, spacing and hyphens`() {
        assertEquals("nānā jo", ContactNameFolding.spelling("Nānā-Jo"))
        assertEquals(false, ContactNameFolding.spelling("Nānā") == ContactNameFolding.spelling("Nana"))
    }
}
