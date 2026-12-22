package com.kernel.ai.core.memory

import com.kernel.ai.core.memory.dao.ContactAliasDao
import com.kernel.ai.core.memory.entity.ContactAliasEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ContactAliasRepository @Inject constructor(private val dao: ContactAliasDao) {
    fun getAllAliases(): Flow<List<ContactAliasEntity>> = dao.getAllAliases()

    private fun normalise(alias: String): String =
        alias.trim().lowercase()
            .removePrefix("my ").removePrefix("the ")
            .trim()

    /**
     * The saved nickname for [alias] (#3004). An exact stored spelling always wins. Otherwise a nickname matches
     * when it is the same after accents, Unicode form and case are folded, and only if every such row belongs to
     * one contact. Two different people with the same folded spelling match nobody: null, never a silent pick.
     * Storage keys are unchanged, so "nānā" can sit beside "nana".
     */
    suspend fun getByAlias(alias: String): ContactAliasEntity? {
        val key = normalise(alias)
        dao.getByAlias(key)?.let { return it }
        val folded = foldAlias(key)
        val matches = dao.getAllAliases().firstOrNull().orEmpty().filter { foldAlias(it.alias) == folded }
        return matches.firstOrNull()?.takeIf { matches.map { row -> row.contactId }.distinct().size == 1 }
    }

    /** Accents (combining marks after NFD), Unicode form, case and spacing folded. The stored key is not changed. */
    private fun foldAlias(text: String): String =
        java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .lowercase()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .joinToString(" ")

    suspend fun addAlias(
        alias: String,
        displayName: String,
        contactId: String,
        phoneNumber: String,
    ) {
        dao.insert(ContactAliasEntity(normalise(alias), displayName, contactId, phoneNumber))
    }

    suspend fun deleteAlias(alias: String) = dao.delete(normalise(alias))
}
