package com.kernel.ai.core.skills.natives

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import com.kernel.ai.core.memory.ContactAliasRepository
import com.kernel.ai.core.skills.slot.isBusinessWord
import com.kernel.ai.core.skills.slot.isPlaceWord
import com.kernel.ai.core.skills.slot.normaliseName
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * #2979 round 6: is this spoken name a saved contact? Used only when a place question is open and the reply is a call, text
 * or email. Never asks for a permission. Logs no names.
 */
fun interface SavedNameCheck {
    suspend fun isSavedName(name: String): Boolean
}

/**
 * The real check, from the contacts the phone holds and the nickname table. True only for an exact whole contact name, an
 * exact nickname, or the first name of a contact whose name is exactly two words, when that first name is not a place
 * word or a business word. Without the contacts permission, or on any error: false.
 */
class ContactSavedNameCheck @Inject constructor(
    @ApplicationContext private val context: Context,
    private val aliasRepository: ContactAliasRepository,
) : SavedNameCheck {

    override suspend fun isSavedName(name: String): Boolean = withContext(Dispatchers.IO) {
        val wanted = normaliseName(name)
        if (wanted.isEmpty()) return@withContext false
        try {
            // Nicknames come from the app's own table, which the handler reads without the permission.
            if (aliasRepository.getByAlias(name) != null) return@withContext true
            if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                return@withContext false
            }
            displayNames().map(::normaliseName).any { contact ->
                contact == wanted || isFirstNameOfTwoWordContact(contact, wanted)
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun isFirstNameOfTwoWordContact(contact: String, wanted: String): Boolean {
        val words = contact.split(' ')
        return words.size == 2 && words[0] == wanted && !isPlaceWord(wanted) && !isBusinessWord(wanted)
    }

    private fun displayNames(): List<String> {
        val names = mutableListOf<String>()
        context.contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
            null,
            null,
            null,
        )?.use { cursor ->
            val column = cursor.getColumnIndexOrThrow(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
            while (cursor.moveToNext()) {
                cursor.getString(column)?.takeIf { it.isNotBlank() }?.let(names::add)
            }
        }
        return names
    }
}
