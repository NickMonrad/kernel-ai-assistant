package com.kernel.ai.feature.settings

import android.app.Activity
import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.activity.result.ActivityResult
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ContactPhonePickerTest {
    private lateinit var resolver: ContentResolver
    private lateinit var rowUri: Uri

    @BeforeEach
    fun setUp() {
        resolver = mockk()
        rowUri = mockk()
    }

    private fun cursorWithRow(number: String?, name: String?, contactId: String?): Cursor {
        val cursor = mockk<Cursor>(relaxed = true)
        every { cursor.moveToFirst() } returns true
        every { cursor.getColumnIndexOrThrow(Phone.NUMBER) } returns 0
        every { cursor.getColumnIndexOrThrow(Phone.DISPLAY_NAME) } returns 1
        every { cursor.getColumnIndexOrThrow(Phone.CONTACT_ID) } returns 2
        every { cursor.getString(0) } returns number
        every { cursor.getString(1) } returns name
        every { cursor.getString(2) } returns contactId
        justRun { cursor.close() }
        return cursor
    }

    @Test
    fun `happy path reads number, name and contact id from the picked row`() {
        val cursor = cursorWithRow(number = "021 000 0000", name = "Test Alias", contactId = "2065")
        every { resolver.query(rowUri, any(), null, null, null) } returns cursor

        val outcome = resolvePickedPhone(resolver, rowUri)

        assertEquals(
            PhonePickOutcome.Picked(
                PickedPhoneContact(displayName = "Test Alias", contactId = "2065", phoneNumber = "021 000 0000"),
            ),
            outcome,
        )
        verify { resolver.query(rowUri, any(), null, null, null) }
    }

    @Test
    fun `null cursor is unreadable, not a crash`() {
        every { resolver.query(rowUri, any(), null, null, null) } returns null

        assertEquals(PhonePickOutcome.Unreadable, resolvePickedPhone(resolver, rowUri))
    }

    @Test
    fun `empty cursor is unreadable`() {
        val cursor = mockk<Cursor>(relaxed = true)
        every { cursor.moveToFirst() } returns false
        justRun { cursor.close() }
        every { resolver.query(rowUri, any(), null, null, null) } returns cursor

        assertEquals(PhonePickOutcome.Unreadable, resolvePickedPhone(resolver, rowUri))
    }

    @Test
    fun `row without a number is unreadable`() {
        val cursor = cursorWithRow(number = null, name = "Test Alias", contactId = "2065")
        every { resolver.query(rowUri, any(), null, null, null) } returns cursor

        assertEquals(PhonePickOutcome.Unreadable, resolvePickedPhone(resolver, rowUri))
    }

    @Test
    fun `missing READ_CONTACTS SecurityException is caught and unreadable`() {
        every { resolver.query(rowUri, any(), null, null, null) } throws
            SecurityException("Permission Denial: requires android.permission.READ_CONTACTS")

        assertEquals(PhonePickOutcome.Unreadable, resolvePickedPhone(resolver, rowUri))
    }

    @Test
    fun `IllegalArgumentException from a bad column is caught and unreadable`() {
        val cursor = mockk<Cursor>(relaxed = true)
        every { cursor.moveToFirst() } returns true
        every { cursor.getColumnIndexOrThrow(any()) } throws IllegalArgumentException("no such column")
        justRun { cursor.close() }
        every { resolver.query(rowUri, any(), null, null, null) } returns cursor

        assertEquals(PhonePickOutcome.Unreadable, resolvePickedPhone(resolver, rowUri))
    }

    @Test
    fun `missing picked uri is unreadable without touching the resolver`() {
        assertEquals(PhonePickOutcome.Unreadable, resolvePickedPhone(resolver, null))
    }

    @Test
    fun `dismissed picker is cancelled, not an error`() {
        val result = ActivityResult(Activity.RESULT_CANCELED, null)

        assertTrue(phonePickOutcome(result, resolver) is PhonePickOutcome.Cancelled)
    }
}
