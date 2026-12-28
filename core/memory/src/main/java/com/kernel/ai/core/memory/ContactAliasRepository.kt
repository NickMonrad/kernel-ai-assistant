package com.kernel.ai.core.memory

import com.kernel.ai.core.memory.dao.ContactAliasDao
import com.kernel.ai.core.memory.entity.ContactAliasEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** What a spoken nickname resolves to (#3004). */
sealed interface AliasLookup {
    /** The stored spelling is the one spoken. */
    data class Exact(val entity: ContactAliasEntity) : AliasLookup

    /** Matches only after folding, and every folded row is the same contact with the same number. */
    data class Folded(val entity: ContactAliasEntity) : AliasLookup

    /** Folded rows for different people or numbers: nobody may be picked. */
    data object Ambiguous : AliasLookup

    data object None : AliasLookup
}

@Singleton
class ContactAliasRepository @Inject constructor(private val dao: ContactAliasDao) {
    fun getAllAliases(): Flow<List<ContactAliasEntity>> = dao.getAllAliases()

    private fun normalise(alias: String): String =
        alias.trim().lowercase()
            .removePrefix("my ").removePrefix("the ")
            .trim()

    /**
     * An exact stored spelling always wins. Otherwise the nickname matches after [ContactNameFolding.fold] (#3004),
     * but only when every folded row is the same contact with the same number. Storage keys are unchanged, so
     * "nana" and "nānā" can be saved side by side.
     */
    suspend fun lookup(alias: String): AliasLookup {
        val key = normalise(alias)
        dao.getByAlias(key)?.let { return AliasLookup.Exact(it) }
        val folded = ContactNameFolding.fold(key)
        val matches = dao.getAllAliases().firstOrNull().orEmpty()
            .filter { ContactNameFolding.fold(it.alias) == folded }
        if (matches.isEmpty()) return AliasLookup.None
        val sameContact = matches.map { it.contactId }.distinct().size == 1
        val sameNumber = matches.map { digitsOnly(it.phoneNumber) }.distinct().size == 1
        return if (sameContact && sameNumber) AliasLookup.Folded(matches.first()) else AliasLookup.Ambiguous
    }

    /** The entity for an exact or unambiguous folded match, otherwise null. */
    suspend fun getByAlias(alias: String): ContactAliasEntity? = when (val found = lookup(alias)) {
        is AliasLookup.Exact -> found.entity
        is AliasLookup.Folded -> found.entity
        AliasLookup.Ambiguous, AliasLookup.None -> null
    }

    suspend fun addAlias(
        alias: String,
        displayName: String,
        contactId: String,
        phoneNumber: String,
    ) {
        dao.insert(ContactAliasEntity(normalise(alias), displayName, contactId, phoneNumber))
    }

    suspend fun deleteAlias(alias: String) = dao.delete(normalise(alias))

    private fun digitsOnly(phone: String): String = phone.filter { it.isDigit() || it == '+' }
}
