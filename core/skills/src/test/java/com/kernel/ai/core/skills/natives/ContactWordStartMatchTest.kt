package com.kernel.ai.core.skills.natives

import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.ContactsContract
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.memory.ContactAliasRepository
import com.kernel.ai.core.memory.entity.ContactAliasEntity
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
 * Word-start contact matching (#2975). Every name here is made up and no call, text or email is sent.
 * The phone and email lookups run against a fake ContentResolver that applies the same SQL LIKE prefilter as
 * the lookup (AND or OR, case-insensitive, ASCII only), then the scorer decides which contact (if any) matches.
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
        // Several words never run over into the next word, and a fragment never matches inside a word (#2977 round 3).
        NameCase("Joan Nash", listOf("Joanna Shaw"), null),
        NameCase("Paul Ash", listOf("Paula Shaw"), null),
        NameCase("Eric Ash", listOf("Erica Shaw"), null),
        NameCase("Robert Adams", listOf("Roberta Damson"), null),
        NameCase("Ann Abel", listOf("Anna Bell"), null),
        NameCase("Hēmi", listOf("Remi Hale"), null),
        NameCase("Tāne", listOf("Jane Thornton"), null),
        // Several words match whole words only: a word start never picks a person (#2975 round 2).
        NameCase("Sam Lee", listOf("Samantha Leeson"), null),
        NameCase("Ann Lee", listOf("Annabel Leeton"), null),
        NameCase("Tim Rose", listOf("Rosemary Timms"), null),
        NameCase("Ann Marie", listOf("Marie Annable"), null),
        NameCase("Jon Smith", listOf("Jonathan Smith"), null),
        NameCase("Dan Ross", listOf("Daniella Rossiter"), null),
        // Macrons and accents never split a word, for scoring. The SQL terms are unchanged.
        NameCase("Rama", listOf("Mārama Hill"), null),
        NameCase("Wiri", listOf("Rāwiri Tane"), null),
        NameCase("Tai", listOf("Mātai Ross"), null),
        NameCase("No", listOf("Kāno Hale"), null),
        NameCase("Mi", listOf("Hēmi Ward"), null),
        NameCase("Mārama", listOf("Mārama Hill"), "Mārama Hill"),
        NameCase("Marama", listOf("Marama Hill"), "Marama Hill"),
        NameCase("Mārama", listOf("Marama Hill"), "Marama Hill"),
        NameCase("Marama", listOf("Mārama Hill"), null),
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
        NameCase("Nicolla Smith", listOf("Nicola Smith", "Brooke Smith"), "Nicola Smith"),
        // Single misheard words: the SQL LIKE prefilter already drops them, before and after (unchanged).
        NameCase("Katherine", listOf("Catherine Ross"), null),
        NameCase("Brian", listOf("Bryan Cole"), null),
        NameCase("Smyth", listOf("Smith Rowe"), null),
        NameCase("Nicolla", listOf("Nicola Smith"), null),
        // #3048: a relationship word matches only a whole word of the name, ignoring case and macrons.
        NameCase("gran", listOf("Grant Jones"), null),
        NameCase("gran", listOf("Granger Hill"), null),
        NameCase("gran", listOf("Gran Smith"), "Gran Smith"),
        NameCase("gran", listOf("gran smith"), "gran smith"),
        NameCase("gran", listOf("Grān Smith"), "Grān Smith"),
        NameCase("gran", listOf("Grant Jones", "Gran Smith"), "Gran Smith"),
        NameCase("my gran", listOf("Gran Smith"), "Gran Smith"),
        NameCase("the gran", listOf("Grant Jones"), null),
        NameCase("pop", listOf("Poppy Smith"), null),
        NameCase("pop", listOf("Pop Hill"), "Pop Hill"),
        NameCase("nan", listOf("Nancy Hill"), null),
        NameCase("nan", listOf("Nan Hill"), "Nan Hill"),
        NameCase("dad", listOf("Dadson Lee"), null),
        NameCase("dad", listOf("Dad Lee"), "Dad Lee"),
        NameCase("mum", listOf("Mummy Dear"), null),
        NameCase("mum", listOf("Mum Jane", "Mum Susan"), null),
        NameCase("my mum", listOf("Mum"), "Mum"),
        NameCase("mum", listOf("Mum"), "Mum"),
        NameCase("nic", listOf("Nicola Smith"), "Nicola Smith"),
        // #3048 must-fix: the contact whose full name was said wins over one that has the word.
        NameCase("my mum", listOf("My Mum", "Mum Taylor"), "My Mum"),
        NameCase("my mum", listOf("Mum Taylor", "My Mum"), "My Mum"),
        NameCase("the boss", listOf("The Boss", "Boss Burgers"), "The Boss"),
        NameCase("the boss", listOf("Boss Burgers", "The Boss"), "The Boss"),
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
    private fun fixture(names: List<String>, aliases: Map<String, ContactAliasEntity> = emptyMap()): Fixture {
        val context = mockk<Context>(relaxed = true)
        val contentResolver = mockk<ContentResolver>(relaxed = true)
        val aliasRepository = mockk<ContactAliasRepository>(relaxed = true)
        coEvery { aliasRepository.getByAlias(any()) } answers { aliases[firstArg<String>()] }
        every { context.contentResolver } returns contentResolver
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_GRANTED
        every {
            contentResolver.query(any(), any(), any(), any(), any())
        } answers {
            val projection = secondArg<Array<String>?>()
            val selection = thirdArg<String?>()
            val args = arg<Array<String>?>(3)
            val rows = names.mapIndexed { i, name -> i to name }
                .filter { (_, name) -> likeMatches(selection, args, name) }
            when (projection?.size) {
                1 -> namesCursor(rows)  // suggestion list: no prefilter, as the query has none
                6 -> phoneCursor(rows)
                else -> emailCursor(rows)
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

    /**
     * The real prefilter: SQLite LIKE with '%term%' terms, joined with AND or OR as the lookup builds them.
     * SQLite's LIKE is ASCII case-insensitive, and a macron is a different letter, so "Marama" never matches "Mārama".
     */
    private fun likeMatches(selection: String?, args: Array<String>?, name: String): Boolean {
        val terms = args?.map { it.trim('%').lowercase() }.orEmpty()
        if (terms.isEmpty()) return true
        val hits = terms.map { name.lowercase().contains(it) }
        return if (selection?.contains(" OR ") == true) hits.any { it } else hits.all { it }
    }

    private fun namesCursor(rows: List<Pair<Int, String>>): Cursor =
        cursorOf(listOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY), rows.map { listOf(it.second) })

    private fun phoneCursor(rows: List<Pair<Int, String>>): Cursor = cursorOf(
        listOf(
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.IS_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.TYPE,
        ),
        rows.map { (i, name) ->
            listOf(phoneNumberOf(i), name, (i + 1).toString(), "0", "0", "0")
        },
    )

    private fun emailCursor(rows: List<Pair<Int, String>>): Cursor = cursorOf(
        listOf(
            ContactsContract.CommonDataKinds.Email.ADDRESS,
            ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY,
            ContactsContract.CommonDataKinds.Email.CONTACT_ID,
            ContactsContract.CommonDataKinds.Email.IS_PRIMARY,
            ContactsContract.CommonDataKinds.Email.IS_SUPER_PRIMARY,
        ),
        rows.map { (i, name) ->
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

    @TestFactory
    fun `email lookup uses the relationship whole-word rule`(): List<DynamicTest> = listOf(
        NameCase("gran", listOf("Grant Jones"), null),
        NameCase("gran", listOf("Gran Smith"), "Gran Smith"),
        NameCase("nan", listOf("Nancy Hill"), null),
        NameCase("dad", listOf("Dadson Lee"), null),
        NameCase("my gran", listOf("Gran Smith"), "Gran Smith"),
    ).map { case ->
        DynamicTest.dynamicTest("email \"${case.said}\" in ${case.contacts} -> ${case.expected}") {
            val f = fixture(case.contacts)
            assertEquals(case.expected, resolveEmail(f, case.said, case.contacts), "said='${case.said}'")
        }
    }

    /** Calls, texts and emails: a relationship word that picks the wrong person must not dial, text or draft. */
    @TestFactory
    fun `call text and email to a relationship word never reach a longer name`(): List<DynamicTest> = listOf(
        Triple("ring pop", listOf("Poppy Smith"), "pop"),
        Triple("call gran", listOf("Grant Jones"), "gran"),
        Triple("call nan", listOf("Nancy Hill"), "nan"),
        Triple("call dad", listOf("Dadson Lee"), "dad"),
    ).flatMap { (label, contacts, word) ->
        listOf("make_call", "send_sms", "send_email").map { skill ->
            DynamicTest.dynamicTest("$skill \"$word\" for \"$label\" in $contacts") {
                val f = fixture(contacts)
                val params = if (skill == "make_call") mapOf("contact" to word) else mapOf("contact" to word, "message" to "hi", "subject" to "hi", "body" to "hi")
                val result = runBlocking { f.handler.handle(skill, params) }
                assertInstanceOf(SkillResult.Failure::class.java, result, "$skill $word")
                verify(exactly = 0) { f.context.startActivity(any()) }
            }
        }
    }

    @Test
    fun `make_call relationship word not in the contacts says who is that and never dials`() {
        val f = fixture(listOf("Poppy Smith", "Grant Jones"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "pop")) }
        val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
        assertEquals("I don't know who your pop is yet. Add them in Tools, People and Contacts.", failure.error)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `make_call saved alias gran still wins over a contact who is not named Gran`() {
        val alias = ContactAliasEntity(alias = "gran", displayName = "Heather Hale", contactId = "7", phoneNumber = "0299000111")
        val f = fixture(listOf("Grant Jones"), aliases = mapOf("gran" to alias))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "gran")) }
        assertEquals("Calling Heather Hale", assertInstanceOf(SkillResult.Success::class.java, result).content)
        verify(exactly = 1) { f.context.startActivity(any()) }
    }

    @Test
    fun `make_call my mum with the one Mum saved dials that contact`() {
        val f = fixture(listOf("Mum"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "my mum")) }
        assertEquals("Calling Mum", assertInstanceOf(SkillResult.Success::class.java, result).content)
    }

    @Test
    fun `make_call my gran with Gran Smith saved dials Gran Smith`() {
        val f = fixture(listOf("Grant Jones", "Gran Smith"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "my gran")) }
        assertEquals("Calling Gran Smith", assertInstanceOf(SkillResult.Success::class.java, result).content)
    }

    /** #3048 must-fix: the full name that was said wins for a call, a text and an email. */
    @TestFactory
    fun `full name said wins over a contact with the word, for call text and email`(): List<DynamicTest> = listOf(
        Triple("my mum", listOf("My Mum", "Mum Taylor"), "My Mum"),
        Triple("my mum", listOf("Mum Taylor", "My Mum"), "My Mum"),
        Triple("the boss", listOf("The Boss", "Boss Burgers"), "The Boss"),
        Triple("the boss", listOf("Boss Burgers", "The Boss"), "The Boss"),
    ).flatMap { (said, contacts, expected) ->
        listOf("make_call", "send_sms", "send_email").map { skill ->
            DynamicTest.dynamicTest("$skill \"$said\" in $contacts -> $expected") {
                val f = fixture(contacts)
                val params = mapOf("contact" to said, "message" to "hi", "subject" to "hi", "body" to "hi")
                when (skill) {
                    "make_call" -> {
                        val result = runBlocking { f.handler.handle(skill, params) }
                        assertEquals("Calling $expected", assertInstanceOf(SkillResult.Success::class.java, result).content)
                    }
                    "send_sms" -> assertEquals(expected, resolvePhone(f, said, contacts))
                    else -> assertEquals(expected, resolveEmail(f, said, contacts))
                }
            }
        }
    }

    @Test
    fun `make_call mum with two Mum contacts does not dial either`() {
        val f = fixture(listOf("Mum Jane", "Mum Susan"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "mum")) }
        assertInstanceOf(SkillResult.Failure::class.java, result)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `make_call on a middle-of-word match fails and never dials`() {
        val f = fixture(listOf("Norman Hale"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "No")) }
        val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
        assertTrue(failure.error.startsWith("I couldn't find No in your contacts"), failure.error)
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
    fun `make_call says the name it found, not the word that was said`() {
        val f = fixture(listOf("Annabel Reid"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "Ann")) }
        assertEquals("Calling Annabel Reid", assertInstanceOf(SkillResult.Success::class.java, result).content)
    }

    @Test
    fun `make_call on a word-start match still dials the one contact`() {
        val f = fixture(listOf("Nicola Smith", "Norman Hale"))
        val method = NativeIntentHandler::class.java.getDeclaredMethod("resolveContactNumber", String::class.java)
            .apply { isAccessible = true }
        assertEquals(phoneNumberOf(0), method.invoke(f.handler, "Nic"))
    }
}
