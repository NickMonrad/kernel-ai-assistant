package com.kernel.ai.feature.settings

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.activity.result.ActivityResult

/** A phone number the user picked, read from the single data row the picker granted access to. */
internal data class PickedPhoneContact(
    val displayName: String,
    val contactId: String,
    val phoneNumber: String,
)

internal sealed interface PhonePickOutcome {
    data class Picked(val contact: PickedPhoneContact) : PhonePickOutcome

    /** The picker was dismissed without a choice. */
    data object Cancelled : PhonePickOutcome

    /** A choice came back but its row could not be read, e.g. no number or no access. */
    data object Unreadable : PhonePickOutcome
}

/**
 * Picks a phone number row rather than a whole contact. The picker grants read access to the returned
 * row only, so the app does not need READ_CONTACTS to use the result.
 */
internal fun phonePickIntent(): Intent =
    Intent(Intent.ACTION_PICK, Phone.CONTENT_URI)

internal fun phonePickOutcome(result: ActivityResult, resolver: ContentResolver): PhonePickOutcome {
    if (result.resultCode != Activity.RESULT_OK) return PhonePickOutcome.Cancelled
    return resolvePickedPhone(resolver, result.data?.data)
}

/**
 * Reads NUMBER, DISPLAY_NAME and CONTACT_ID from the picked row. Never throws: a missing permission,
 * a null cursor or a bad row all come back as [PhonePickOutcome.Unreadable].
 */
internal fun resolvePickedPhone(resolver: ContentResolver, rowUri: Uri?): PhonePickOutcome {
    if (rowUri == null) return PhonePickOutcome.Unreadable
    return try {
        val picked = resolver.query(rowUri, PROJECTION, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val number = cursor.getString(cursor.getColumnIndexOrThrow(Phone.NUMBER))
            val name = cursor.getString(cursor.getColumnIndexOrThrow(Phone.DISPLAY_NAME))
            val contactId = cursor.getString(cursor.getColumnIndexOrThrow(Phone.CONTACT_ID))
            if (number.isNullOrBlank() || contactId.isNullOrBlank()) {
                null
            } else {
                PickedPhoneContact(
                    displayName = name?.takeIf { it.isNotBlank() } ?: number,
                    contactId = contactId,
                    phoneNumber = number,
                )
            }
        }
        picked?.let { PhonePickOutcome.Picked(it) } ?: PhonePickOutcome.Unreadable
    } catch (e: SecurityException) {
        PhonePickOutcome.Unreadable
    } catch (e: IllegalArgumentException) {
        PhonePickOutcome.Unreadable
    } catch (e: Exception) {
        PhonePickOutcome.Unreadable
    }
}

private val PROJECTION = arrayOf(Phone.NUMBER, Phone.DISPLAY_NAME, Phone.CONTACT_ID)
