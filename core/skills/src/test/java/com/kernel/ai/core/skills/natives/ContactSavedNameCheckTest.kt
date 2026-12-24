package com.kernel.ai.core.skills.natives

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.ContactsContract
import com.kernel.ai.core.memory.ContactAliasRepository
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.placeReplyRunsOtherCommand
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2979 round 6: the real saved-name check, over made-up contacts. Each reply runs through the real router and the real
 * place-reply rule, with the contacts the phone would hold.
 */
class ContactSavedNameCheckTest {

    private val contacts = listOf(
        "Dave Phone Repairs", "World Travel Jo", "Shop Manager", "Warehouse Pete", "Bella Pizza",
        "Smith Fencing Ltd", "Jones Plumbing", "Nicola Reid", "Sam", "Mum",
    )

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun check(permissionGranted: Boolean = true, names: List<String> = contacts): ContactSavedNameCheck {
        val context = mockk<Context>()
        every { context.checkSelfPermission(Manifest.permission.READ_CONTACTS) } returns
            if (permissionGranted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
        val resolver = mockk<ContentResolver>()
        every { context.contentResolver } returns resolver
        every { resolver.query(any(), any(), any(), any(), any()) } answers {
            cursorOf(names)
        }
        val alias = mockk<ContactAliasRepository>()
        coEvery { alias.getByAlias(any()) } returns null
        return ContactSavedNameCheck(context, alias)
    }

    private fun cursorOf(names: List<String>): Cursor {
        val cursor = mockk<Cursor>()
        var index = -1
        every { cursor.moveToNext() } answers { index += 1; index < names.size }
        every { cursor.getColumnIndexOrThrow(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY) } returns 0
        every { cursor.getString(0) } answers { names[index] }
        every { cursor.close() } just Runs
        return cursor
    }

    private fun runs(reply: String, saved: ContactSavedNameCheck): Boolean = runBlocking {
        placeReplyRunsOtherCommand(reply, router.route(reply), "navigate_to", "destination", saved)
    }

    @Test
    fun `an exact whole contact name, a first name of a two-word contact, and a family word are saved`() = runBlocking {
        val saved = check()
        assertTrue(saved.isSavedName("Sam"))
        assertTrue(saved.isSavedName("Mum"))
        assertTrue(saved.isSavedName("Nicola"))
        assertTrue(saved.isSavedName("nicola reid"))
        assertTrue(saved.isSavedName("Dave Phone Repairs"))
    }

    @Test
    fun `a place word, a business word, a middle or last word, or a longer name is not a saved name`() = runBlocking {
        val saved = check()
        assertFalse(saved.isSavedName("Pizza"), "last word of Bella Pizza, not a first name")
        assertTrue(saved.isSavedName("Bella"), "first name of the two-word contact Bella Pizza")
        assertFalse(saved.isSavedName("World"), "first word of a three-word contact")
        assertFalse(saved.isSavedName("Shop"), "business word, first word of Shop Manager")
        assertFalse(saved.isSavedName("Warehouse"), "business word, first word of Warehouse Pete")
        assertFalse(saved.isSavedName("Phone"), "middle word of Dave Phone Repairs")
        assertFalse(saved.isSavedName("Dave"), "first word of a three-word contact")
        assertFalse(saved.isSavedName("Smith"), "first word of a three-word contact")
    }

    @Test
    fun `the seven made-up names and the contact list give the expected run or place`() {
        val saved = check()
        assertTrue(runs("call Nicola", saved), "'call Nicola' runs")
        assertFalse(runs("ring Pizza", saved), "'Ring Pizza' stays the place")
        assertFalse(runs("Phone World", saved), "'Phone World' stays the place")
        assertFalse(runs("Phone Shop", saved), "'Phone Shop' stays the place")
        assertFalse(runs("Phone Warehouse", saved), "'Phone Warehouse' stays the place")
        assertTrue(runs("call mum", saved), "'call mum' runs as a family word")
        assertTrue(runs("email Sam about work", saved), "'email Sam about work' runs")
        assertTrue(runs("call Bella", saved), "'call Bella' runs: Bella is the first name of Bella Pizza")
    }

    @Test
    fun `without the contacts permission, or on any error, nothing is saved, and call mum still runs`() {
        val denied = check(permissionGranted = false)
        assertFalse(runBlocking { denied.isSavedName("Nicola") })
        assertFalse(runs("call Nicola", denied), "'call Nicola' stays the place")
        assertTrue(runs("call mum", denied), "'call mum' still runs as a command")

        val broken = mockk<Context>()
        every { broken.checkSelfPermission(any()) } throws SecurityException("denied")
        val alias = mockk<ContactAliasRepository>()
        coEvery { alias.getByAlias(any()) } returns null
        assertFalse(runBlocking { ContactSavedNameCheck(broken, alias).isSavedName("Nicola") })
    }

    @Test
    fun `a nickname is saved even without the contacts permission, as the handler finds it`() = runBlocking {
        val context = mockk<Context>()
        every { context.checkSelfPermission(Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_DENIED
        val alias = mockk<ContactAliasRepository>()
        coEvery { alias.getByAlias(any()) } returns mockk(relaxed = true)
        assertTrue(ContactSavedNameCheck(context, alias).isSavedName("Bub"))
    }

    @Test
    fun `a two-word first name with a macron is saved, macrons ignored`() = runBlocking {
        assertTrue(check(names = listOf("Mārama Tait")).isSavedName("Marama"))
        assertTrue(check(names = listOf("Mārama Tait")).isSavedName("mārama"))
    }

    @Test
    fun `a four-word contact name is saved in whole, and a first word of it is not`() {
        val four = check(names = listOf("Mary Ann Jane Smith"))
        assertTrue(runs("call Mary Ann Jane Smith", four), "the whole four-word name runs")
        assertFalse(runs("call Mary", four), "a known limit: a three-word or longer contact's first name stays the place")
    }

    @Test
    fun `the lookup runs off the calling thread`() = runBlocking {
        var lookupThread: Thread? = null
        val context = mockk<Context>()
        every { context.checkSelfPermission(Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        val resolver = mockk<ContentResolver>()
        every { context.contentResolver } returns resolver
        every { resolver.query(any(), any(), any(), any(), any()) } answers {
            lookupThread = Thread.currentThread()
            cursorOf(listOf("Sam"))
        }
        val alias = mockk<ContactAliasRepository>()
        coEvery { alias.getByAlias(any()) } returns null
        ContactSavedNameCheck(context, alias).isSavedName("Sam")
        assertFalse(lookupThread == null || lookupThread === Thread.currentThread(), "the contact query leaves the caller's thread")
    }

    @Test
    fun `a place word is not a saved first name, and a two-word name with a place word is not saved as a whole`() = runBlocking {
        val saved = check(names = listOf("Hill Tarbet"))
        assertFalse(saved.isSavedName("Hill"), "place word as first name")
        assertTrue(saved.isSavedName("Hill Tarbet"), "the whole contact name is still saved")
    }
}
