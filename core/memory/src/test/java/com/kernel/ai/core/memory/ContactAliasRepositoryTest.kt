package com.kernel.ai.core.memory

import com.kernel.ai.core.memory.dao.ContactAliasDao
import com.kernel.ai.core.memory.entity.ContactAliasEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3004 / #3013: saved nicknames fold after accents, case and spacing. Storage keys are unchanged. */
class ContactAliasRepositoryTest {

    private val dao = mockk<ContactAliasDao>(relaxed = true)
    private val repository = ContactAliasRepository(dao)

    private fun nfd(text: String) = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)

    private fun stored(alias: String, contactId: String, phone: String = "0211000001") =
        ContactAliasEntity(alias = alias, displayName = "Person $contactId", contactId = contactId, phoneNumber = phone)

    /** The table holds [rows]; the exact lookup finds a row by its stored key. */
    private fun table(rows: List<ContactAliasEntity>) {
        every { dao.getAllAliases() } returns flowOf(rows)
        coEvery { dao.getByAlias(any()) } answers { rows.firstOrNull { it.alias == firstArg<String>() } }
    }

    @Test
    fun `an exact spelling wins over an accent-only match`() = runBlocking {
        table(listOf(stored("nana", "1"), stored("nānā", "2")))
        assertEquals(AliasLookup.Exact(stored("nana", "1")), repository.lookup("nana"))
        assertEquals(AliasLookup.Exact(stored("nānā", "2")), repository.lookup("nānā"))
    }

    @Test
    fun `an accented request finds a plain stored nickname`() = runBlocking {
        table(listOf(stored("nana", "1")))
        assertEquals("1", (repository.lookup("nānā") as AliasLookup.Folded).entity.contactId)
    }

    @Test
    fun `a plain request finds a decomposed stored nickname, and the other way round`() = runBlocking {
        table(listOf(stored(nfd("nānā"), "1")))
        assertEquals("1", (repository.lookup("nana") as AliasLookup.Folded).entity.contactId)
        table(listOf(stored("nānā", "1")))
        assertEquals("1", (repository.lookup(nfd("nana")) as AliasLookup.Folded).entity.contactId)
    }

    @Test
    fun `José and Jose find each other`() = runBlocking {
        table(listOf(stored("jose", "1")))
        assertEquals("1", (repository.lookup("José") as AliasLookup.Folded).entity.contactId)
        table(listOf(stored("josé", "1")))
        assertEquals("1", (repository.lookup("Jose") as AliasLookup.Folded).entity.contactId)
    }

    @Test
    fun `folded matches for two different people are ambiguous, never a pick (H1)`() = runBlocking {
        table(listOf(stored("nana", "1"), stored("nānā", "2")))
        assertEquals(AliasLookup.Ambiguous, repository.lookup("nána"))
        assertEquals(null, repository.getByAlias("nána"))
    }

    @Test
    fun `two folded rows for one contact with the same number are one person (L1)`() = runBlocking {
        table(listOf(stored("nana", "1"), stored("nānā", "1")))
        assertEquals("1", (repository.lookup("nána") as AliasLookup.Folded).entity.contactId)
    }

    @Test
    fun `two folded rows for one contact with different numbers are ambiguous (L1)`() = runBlocking {
        table(listOf(stored("nana", "1", "0211000001"), stored("nānā", "1", "0299000009")))
        assertEquals(AliasLookup.Ambiguous, repository.lookup("nána"))
    }

    @Test
    fun `hyphens and spaces fold the same way (L3)`() = runBlocking {
        table(listOf(stored("nānā-jo", "1")))
        assertEquals("1", (repository.lookup("Nana Jo") as AliasLookup.Folded).entity.contactId)
        table(listOf(stored("nana jo", "1")))
        assertEquals("1", (repository.lookup("nānā-jo") as AliasLookup.Folded).entity.contactId)
    }

    @Test
    fun `a Japanese nickname does not fold onto its voiced twin (M3)`() = runBlocking {
        table(listOf(stored("ぱぱ", "1")))
        assertEquals(AliasLookup.None, repository.lookup("はは"))
    }

    @Test
    fun `a Devanagari vowel sign does not fold away (M3)`() = runBlocking {
        table(listOf(stored("कि", "1")))
        assertEquals(AliasLookup.None, repository.lookup("की"))
    }

    @Test
    fun `a marks-only nickname never folds to an empty key, so it matches no other (M3)`() = runBlocking {
        table(listOf(stored("\u0301", "1")))
        assertEquals(AliasLookup.None, repository.lookup("\u0302"))
        assertEquals(AliasLookup.Exact(stored("\u0301", "1")), repository.lookup("\u0301"))
    }

    @Test
    fun `saving an accented nickname keeps its own key and touches no other row`() = runBlocking {
        repository.addAlias("nānā", "Person 2", "2", "0211000002")
        coVerify(exactly = 1) { dao.insert(match { it.alias == "nānā" && it.contactId == "2" }) }
        coVerify(exactly = 0) { dao.delete(any()) }
    }

    @Test
    fun `getByAlias returns nothing for an ambiguous nickname`() = runBlocking {
        table(listOf(stored("nana", "1"), stored("nānā", "2")))
        assertTrue(repository.getByAlias("nána") == null)
    }
}
