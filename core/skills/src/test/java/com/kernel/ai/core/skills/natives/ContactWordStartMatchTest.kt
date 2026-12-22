package com.kernel.ai.core.skills.natives

import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.ContactsContract
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.memory.ContactAliasRepository
import com.kernel.ai.core.memory.ImportantDateRepository
import com.kernel.ai.core.memory.clock.ClockRepository
import com.kernel.ai.core.memory.dao.ListItemDao
import com.kernel.ai.core.memory.dao.ListNameDao
import com.kernel.ai.core.memory.dao.NoteDao
import com.kernel.ai.core.memory.notification.ListNotificationScheduler
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.usecase.NoteSmartTitleUseCase
import com.kernel.ai.core.skills.SkillResult
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * Word-start contact matching (#2975). Every name here is made up and no call, text or email is sent:
 * the phone and email lookups run against a fake ContentResolver that returns every row, so the scoring
 * alone decides which contact (if any) matches.
 */
class ContactWordStartMatchTest {

    private data class NameCase(val said: String, val contacts: List<String>, val expected: String?)

    /** Phone lookup table: what was said, the contact list, and the name that must be picked (null = none). */
    private val nameCases = listOf(
        // A middle-of-word match never picks a person.
        NameCase("No", listOf("Norman Hale"), null),
        NameCase("no", listOf("Norman Hale"), null),
        NameCase("No", listOf("Norman Hale", "Brooke Ward"), null),
        NameCase("ok", listOf("Brooke Ward"), null),
        NameCase("it", listOf("Smith Rowe"), null),
        NameCase("it", listOf("Smith Rowe", "Kit Dale"), null),
        NameCase("um", listOf("Mum"), null),
        NameCase("ann", listOf("Joanne Park"), null),
        NameCase("ell", listOf("Mitchell Dane"), null),
        NameCase("son", listOf("Jackson Reid"), null),
        NameCase("ren", listOf("Lauren Bell"), null),
        NameCase("umbing", listOf("Acme Plumbing Ltd"), null),
        NameCase("Lee", listOf("Alee Smith"), null),
        NameCase("ina", listOf("Nina Smith"), null),
        NameCase("wife", listOf("Ourwife Trust"), null),
        // One or two letters pick a person only when a word of the name is exactly that.
        NameCase("Al", listOf("Alice Park"), null),
        NameCase("Bo", listOf("Bob Stone"), null),
        NameCase("Ed", listOf("Edward Lee"), null),
        NameCase("Jo", listOf("Joanne Bloggs"), null),
        NameCase("Ed Ward", listOf("Edward Lee"), null),
        NameCase("J Smith", listOf("John Smith"), null),
        // Two or more matches at the same score still fail, as before.
        NameCase("Nic", listOf("Nicola", "Nicholas"), null),
        NameCase("Smith", listOf("Laurelle Smith", "Brooke Smith"), null),
        NameCase("Sam", listOf("Sam Lee", "Sam Park"), null),
        // Word-start and exact whole-word matches still resolve.
        NameCase("Nic", listOf("Nicola Smith"), "Nicola Smith"),
        NameCase("nic", listOf("Nicola Smith", "Norman Hale"), "Nicola Smith"),
        NameCase("Tin", listOf("Justin Bell", "Tina Moore"), "Tina Moore"),
        NameCase("Mum", listOf("Mum"), "Mum"),
        NameCase("Mum", listOf("Mum", "Mummy Dear"), "Mum"),
        NameCase("Jo", listOf("Jo Bloggs"), "Jo Bloggs"),
        NameCase("Jo", listOf("Mary Jo"), "Mary Jo"),
        NameCase("Al", listOf("Al Chen", "Alan Chen"), "Al Chen"),
        NameCase("Ed", listOf("Ed Ward"), "Ed Ward"),
        NameCase("Sam", listOf("Sam Lee", "Samuel Ng"), "Sam Lee"),
        NameCase("Park", listOf("Parkinson Jo", "Mary Park"), "Mary Park"),
        NameCase("Smith", listOf("Smithers Jones"), "Smithers Jones"),
        NameCase("Laurel", listOf("Laurelle Smith"), "Laurelle Smith"),
        NameCase("Plumb", listOf("Acme Plumbing Ltd"), "Acme Plumbing Ltd"),
        NameCase("Acme", listOf("Acme Plumbing Ltd"), "Acme Plumbing Ltd"),
        NameCase("Acme Plumbing", listOf("Acme Plumbing Ltd"), "Acme Plumbing Ltd"),
        NameCase("Mary Jane", listOf("Mary-Jane Watson"), "Mary-Jane Watson"),
        NameCase("Ann Marie", listOf("Annmarie Lee"), "Annmarie Lee"),
        NameCase("Nicola", listOf("Nicola 🌸 Smith"), "Nicola 🌸 Smith"),
        NameCase("J. Smith", listOf("J Smith"), "J Smith"),
        NameCase("Sam O'Brien", listOf("Sam O'Brien"), "Sam O'Brien"),
        NameCase("Māui Tāmati", listOf("Māui Tāmati", "Mary Smith"), "Māui Tāmati"),
        NameCase("Māui", listOf("Māui Tāmati"), "Māui Tāmati"),
        // Misheard names that match one whole word, one letter off, still resolve.
        NameCase("Nicolla", listOf("Nicola Smith"), "Nicola Smith"),
        NameCase("Nicolla Smith", listOf("Nicola Smith", "Brooke Smith"), "Nicola Smith"),
        NameCase("Smyth", listOf("Smith Rowe"), "Smith Rowe"),
        NameCase("Katherine", listOf("Catherine Ross"), "Catherine Ross"),
        NameCase("Brian", listOf("Bryan Cole"), "Bryan Cole"),
    )

    private class Fixture(
        val context: Context,
        val contentResolver: ContentResolver,
        val handler: NativeIntentHandler,
    )

    /**
     * Builds a handler whose ContentResolver returns [names] for every query. Each contact gets one
     * phone number ("0211" + index) and one email ("person<index>@example.com").
     */
    private fun fixture(names: List<String>): Fixture {
        val context = mockk<Context>(relaxed = true)
        val contentResolver = mockk<ContentResolver>(relaxed = true)
        val aliasRepository = mockk<ContactAliasRepository>(relaxed = true)
        coEvery { aliasRepository.getByAlias(any()) } returns null
        every { context.contentResolver } returns contentResolver
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_GRANTED
        every {
            contentResolver.query(any(), any(), any(), any(), any())
        } answers {
            val projection = secondArg<Array<String>?>()
            when (projection?.size) {
                1 -> namesCursor(names)
                6 -> phoneCursor(names)
                else -> emailCursor(names)
            }
        }
        val handler = NativeIntentHandler(
            context = context,
            clockRepository = mockk<ClockRepository>(relaxed = true),
            clockAlertController = mockk<ClockAlertController>(relaxed = true),
            listItemDao = mockk<ListItemDao>(relaxed = true),
            listNameDao = mockk<ListNameDao>(relaxed = true),
            contactAliasRepository = aliasRepository,
            importantDateRepository = mockk<ImportantDateRepository>(relaxed = true),
            calendarBirthdayLookup = mockk<CalendarBirthdayLookup>(relaxed = true),
            calendarEventStore = mockk<CalendarEventStore>(relaxed = true),
            memoryRepository = mockk<MemoryRepository>(relaxed = true),
            embeddingEngine = mockk<EmbeddingEngine>(relaxed = true),
            cookingConversionService = mockk<CookingConversionService>(relaxed = true),
            currencyConversionService = mockk<CurrencyConversionService>(relaxed = true),
            userProfileRepository = mockk<UserProfileRepository>(relaxed = true),
            noteDao = mockk<NoteDao>(relaxed = true),
            noteSmartTitleUseCase = mockk<NoteSmartTitleUseCase>(relaxed = true),
            listNotificationScheduler = mockk<ListNotificationScheduler>(relaxed = true),
        )
        return Fixture(context, contentResolver, handler)
    }

    private fun phoneNumberOf(index: Int) = "0211%04d".format(index + 1)

    private fun namesCursor(names: List<String>): Cursor =
        cursorOf(listOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY), names.map { listOf(it) })

    private fun phoneCursor(names: List<String>): Cursor = cursorOf(
        listOf(
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.IS_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.TYPE,
        ),
        names.mapIndexed { i, name ->
            listOf(phoneNumberOf(i), name, (i + 1).toString(), "0", "0", "0")
        },
    )

    private fun emailCursor(names: List<String>): Cursor = cursorOf(
        listOf(
            ContactsContract.CommonDataKinds.Email.ADDRESS,
            ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY,
            ContactsContract.CommonDataKinds.Email.CONTACT_ID,
            ContactsContract.CommonDataKinds.Email.IS_PRIMARY,
            ContactsContract.CommonDataKinds.Email.IS_SUPER_PRIMARY,
        ),
        names.mapIndexed { i, name ->
            listOf("person$i@example.com", name, (i + 1).toString(), "1", "0")
        },
    )

    /** A cursor over [rows]; column values are read by position, numeric flags as 0 or 1. */
    private fun cursorOf(columns: List<String>, rows: List<List<String>>): Cursor {
        val cursor = mockk<Cursor>()
        var index = -1
        every { cursor.moveToNext() } answers {
            index += 1
            index < rows.size
        }
        every { cursor.getColumnIndexOrThrow(any()) } answers {
            columns.indexOf(firstArg<String>()).also { check(it >= 0) { "Unknown column ${firstArg<String>()}" } }
        }
        every { cursor.getString(any()) } answers { rows[index][firstArg<Int>()] }
        every { cursor.getInt(any()) } answers { rows[index][firstArg<Int>()].toIntOrNull() ?: 0 }
        every { cursor.close() } just Runs
        return cursor
    }

    private fun resolvePhone(f: Fixture, said: String, names: List<String>): String? {
        val method = NativeIntentHandler::class.java.getDeclaredMethod("resolveContactNumber", String::class.java)
            .apply { isAccessible = true }
        val number = method.invoke(f.handler, said) as String? ?: return null
        val index = names.indices.firstOrNull { phoneNumberOf(it) == number } ?: return null
        return names[index]
    }

    private fun resolveEmail(f: Fixture, said: String, names: List<String>): String? {
        val method = NativeIntentHandler::class.java.getDeclaredMethod("resolveContactEmail", String::class.java)
            .apply { isAccessible = true }
        val address = method.invoke(f.handler, said) as String? ?: return null
        val index = address.removePrefix("person").removeSuffix("@example.com").toInt()
        return names[index]
    }

    @TestFactory
    fun `phone lookup picks a whole word or word start only`(): List<DynamicTest> = nameCases.map { case ->
        DynamicTest.dynamicTest("\"${case.said}\" in ${case.contacts} -> ${case.expected}") {
            val f = fixture(case.contacts)
            val picked = resolvePhone(f, case.said, case.contacts)
            assertEquals(case.expected, picked, "said='${case.said}' contacts=${case.contacts}")
        }
    }

    @TestFactory
    fun `email lookup uses the same word rules`(): List<DynamicTest> = listOf(
        NameCase("No", listOf("Norman Hale"), null),
        NameCase("Jo", listOf("Joanne Bloggs"), null),
        NameCase("Ed", listOf("Edward Lee"), null),
        NameCase("Ed", listOf("Ed Ward"), "Ed Ward"),
        NameCase("Nic", listOf("Nicola Smith"), "Nicola Smith"),
        NameCase("Mary Jane", listOf("Mary-Jane Watson"), "Mary-Jane Watson"),
    ).map { case ->
        DynamicTest.dynamicTest("email \"${case.said}\" in ${case.contacts} -> ${case.expected}") {
            val f = fixture(case.contacts)
            assertEquals(case.expected, resolveEmail(f, case.said, case.contacts), "said='${case.said}'")
        }
    }

    @Test
    fun `make_call on a middle-of-word match fails with the closest name and never dials`() {
        val f = fixture(listOf("Norman Hale"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "No")) }
        val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
        assertTrue(failure.error.contains("Closest contact: Norman Hale"), failure.error)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `send_sms on a middle-of-word match opens no composer`() {
        val f = fixture(listOf("Norman Hale"))
        val result = runBlocking {
            f.handler.handle("send_sms", mapOf("contact" to "No", "message" to "On my way"))
        }
        assertInstanceOf(SkillResult.Failure::class.java, result)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `make_call on a word-start match still dials the one contact`() {
        val f = fixture(listOf("Nicola Smith", "Norman Hale"))
        val method = NativeIntentHandler::class.java.getDeclaredMethod("resolveContactNumber", String::class.java)
            .apply { isAccessible = true }
        assertEquals(phoneNumberOf(0), method.invoke(f.handler, "Nic"))
    }
}
