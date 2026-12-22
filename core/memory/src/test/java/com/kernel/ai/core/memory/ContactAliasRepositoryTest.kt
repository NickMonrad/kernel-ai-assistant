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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** #3004: a saved nickname matches after accents, case and Unicode form are folded. Storage keys are unchanged. */
class ContactAliasRepositoryTest {

    private val dao = mockk<ContactAliasDao>(relaxed = true)
    private val repository = ContactAliasRepository(dao)

    private fun nfd(text: String) = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)

    private fun stored(alias: String, contactId: String) =
        ContactAliasEntity(alias = alias, displayName = "Person $contactId", contactId = contactId, phoneNumber = "0211000001")

    /** The table holds [rows]; the exact lookup finds [exact] by its stored key. */
    private fun table(rows: List<ContactAliasEntity>) {
        every { dao.getAllAliases() } returns flowOf(rows)
        coEvery { dao.getByAlias(any()) } answers { rows.firstOrNull { it.alias == firstArg<String>() } }
    }

    @Test
    fun `an exact spelling wins over an accent-only match`() = runBlocking {
        table(listOf(stored("nana", "1"), stored("nānā", "2")))
        assertEquals("1", repository.getByAlias("nana")?.contactId)
        assertEquals("2", repository.getByAlias("nānā")?.contactId)
    }

    @Test
    fun `a request with accents finds a plain stored nickname`() = runBlocking {
        table(listOf(stored("nana", "1")))
        assertEquals("1", repository.getByAlias("nānā")?.contactId)
    }

    @Test
    fun `a request without accents finds a decomposed stored nickname`() = runBlocking {
        table(listOf(stored(nfd("nānā"), "1")))
        assertEquals("1", repository.getByAlias("nana")?.contactId)
    }

    @Test
    fun `a request with accents finds a decomposed stored nickname`() = runBlocking {
        table(listOf(stored(nfd("nānā"), "1")))
        assertEquals("1", repository.getByAlias("nānā")?.contactId)
    }

    @Test
    fun `José and Jose find each other`() = runBlocking {
        table(listOf(stored("jose", "1")))
        assertEquals("1", repository.getByAlias("José")?.contactId)
        table(listOf(stored("josé", "1")))
        assertEquals("1", repository.getByAlias("Jose")?.contactId)
    }

    @Test
    fun `an accent-only match for two different people is never picked`() = runBlocking {
        table(listOf(stored("nana", "1"), stored("nānā", "2")))
        assertNull(repository.getByAlias("nána"))
    }

    @Test
    fun `two nicknames for one person are one person`() = runBlocking {
        table(listOf(stored("nana", "1"), stored("nānā", "1")))
        assertEquals("1", repository.getByAlias("nána")?.contactId)
    }

    @Test
    fun `saving an accented nickname keeps its own key and touches no other row`() = runBlocking {
        repository.addAlias("nānā", "Person 2", "2", "0211000002")
        coVerify(exactly = 1) { dao.insert(match { it.alias == "nānā" && it.contactId == "2" }) }
        coVerify(exactly = 0) { dao.delete(any()) }
    }
}
