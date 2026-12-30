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
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_ASKED_AT
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_ASKED_NANOS
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_CONFIRM
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_NUMBER
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_ID
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_REFUSED
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_NAME
import io.mockk.Runs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import com.kernel.ai.core.memory.dao.ContactAliasDao
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Assertions.assertFalse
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
        // Review r5: an accent is no difference to the name, so the plain spelling finds the accented contact (#2980).
        NameCase("Marama", listOf("Mārama Hill"), "Mārama Hill"),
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
        // #3048 step 4: a macron on the first letter of a relationship word is still found.
        NameCase("aunt", listOf("Āunt Rose"), "Āunt Rose"),
        NameCase("mum", listOf("Mum"), "Mum"),
    )

    private class Fixture(
        val context: Context,
        val contentResolver: ContentResolver,
        val aliasRepository: ContactAliasRepository,
        val handler: NativeIntentHandler,
        val aliasDao: FakeAliasDao,
    )

    /** In-memory alias table, so the handler tests use the REAL [ContactAliasRepository] (#3013 L4). */
    private class FakeAliasDao : ContactAliasDao {
        val rows = mutableListOf<ContactAliasEntity>()
        override fun getAllAliases(): Flow<List<ContactAliasEntity>> = flowOf(rows.toList())
        override suspend fun getByAlias(alias: String): ContactAliasEntity? = rows.firstOrNull { it.alias == alias }
        override suspend fun insert(alias: ContactAliasEntity) {
            rows.removeAll { it.alias == alias.alias }
            rows.add(alias)
        }
        override suspend fun delete(alias: String) {
            rows.removeAll { it.alias == alias }
        }
    }

    private fun Fixture.store(entity: ContactAliasEntity) {
        aliasDao.rows.add(entity)
    }

    /**
     * Builds a handler whose ContentResolver returns [names] for every query. Each contact gets one
     * phone number ("0211" + index) and one email ("person<index>@example.com").
     */
    private fun fixture(
        names: List<String>,
        noNumber: Set<String> = emptySet(),
        noEmail: Set<String> = emptySet(),
        failGlob: Boolean = false,
        numbers: Map<String, String> = emptyMap(),
    ): Fixture {
        val context = mockk<Context>(relaxed = true)
        val contentResolver = mockk<ContentResolver>(relaxed = true)
        val aliasDao = FakeAliasDao()
        val aliasRepository = ContactAliasRepository(aliasDao)
        every { context.contentResolver } returns contentResolver
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_GRANTED
        every {
            contentResolver.query(any(), any(), any(), any(), any())
        } answers {
            val projection = secondArg<Array<String>?>()
            val selection = thirdArg<String?>()
            if (failGlob && selection?.contains(" GLOB ") == true) throw IllegalArgumentException("GLOB unsupported")
            val args = arg<Array<String>?>(3)
            val rows = names.mapIndexed { i, name -> i to name }
                .filter { (i, name) ->
                    // A confirmed contact is re-read by its id (#2980); the fake's contact id is row index + 1.
                    if (selection?.contains("${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?") == true) (i + 1).toString() == args?.firstOrNull()
                    // #3016: a stored ID is confirmed by reading the contact with that _id from Contacts.
                    else if (selection == "${ContactsContract.Contacts._ID} = ?") (i + 1).toString() == args?.firstOrNull()
                    else likeMatches(selection, args, name)
                }
            when (projection?.size) {
                1 -> namesCursor(rows)  // suggestion list: no prefilter, as the query has none
                6 -> phoneCursor(rows.filter { it.second !in noNumber }, numbers)
                else -> emailCursor(rows.filter { it.second !in noEmail })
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
        return Fixture(context, contentResolver, aliasRepository, handler, aliasDao)
    }

    private fun phoneNumberOf(index: Int) = "0211%04d".format(index + 1)

    /**
     * The real prefilter: SQLite GLOB patterns from [ContactNameGlob], joined with AND or OR as the lookup builds them.
     * GLOB is case-sensitive; a character class in the pattern lists the accented forms, so "Marama" matches "Mārama".
     */
    private fun likeMatches(selection: String?, args: Array<String>?, name: String): Boolean {
        if (selection?.contains(" LIKE ") == true) {
            val needles = args?.map { it.trim('%').lowercase() }.orEmpty()
            val hay = name.lowercase()
            return if (selection.contains(" OR ")) needles.any { hay.contains(it) } else needles.all { hay.contains(it) }
        }
        val patterns = args?.toList().orEmpty()
        if (patterns.isEmpty()) return true
        val hits = patterns.map { globRegex(it).matches(name) }
        return if (selection?.contains(" OR ") == true) hits.any { it } else hits.all { it }
    }

    /** Converts the GLOB subset [ContactNameGlob] writes: `*`, `?`, and `[...]` character classes. */
    private fun globRegex(glob: String): Regex {
        val out = StringBuilder()
        var i = 0
        while (i < glob.length) {
            when (val c = glob[i]) {
                '*' -> { out.append(".*"); i++ }
                '?' -> { out.append("."); i++ }
                '[' -> {
                    val end = glob.indexOf(']', i + 1)
                    val members = glob.substring(i + 1, end).map { Regex.escape(it.toString()) }
                    out.append("(?:").append(members.joinToString("|")).append(")")
                    i = end + 1
                }
                else -> { out.append(Regex.escape(c.toString())); i++ }
            }
        }
        return Regex(out.toString(), RegexOption.DOT_MATCHES_ALL)
    }

    private fun namesCursor(rows: List<Pair<Int, String>>): Cursor =
        cursorOf(listOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY), rows.map { listOf(it.second) })

    private fun phoneCursor(rows: List<Pair<Int, String>>, numbers: Map<String, String> = emptyMap()): Cursor = cursorOf(
        listOf(
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.IS_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.TYPE,
        ),
        rows.map { (i, name) ->
            listOf(numbers[name] ?: phoneNumberOf(i), name, (i + 1).toString(), "0", "0", "0")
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

    // ── #2980: how sure a match is. EXACT dials at once; CLOSE asks first. Made-up names only. ──

    private data class StrengthCase(
        val said: String,
        val contacts: List<String>,
        val expected: NativeIntentHandler.ContactMatchStrength?,
    )

    private val exact = NativeIntentHandler.ContactMatchStrength.EXACT
    private val close = NativeIntentHandler.ContactMatchStrength.CLOSE

    /** Phone and SMS/call strength. Null means no single match (no question and no call). */
    private val strengthCases = listOf(
        // Dial at once: the whole name, the same words in another order, or the start before a real space.
        StrengthCase("Mary Smith", listOf("Mary Smith"), exact),
        StrengthCase("Mary", listOf("Mary Smith"), exact),
        StrengthCase("Mary Smith", listOf("Smith, Mary"), exact),
        StrengthCase("Mary Jane", listOf("Mary Jane Watson"), exact),
        StrengthCase("Mary Smith", listOf("Mary Smith Jones"), exact),
        StrengthCase("Mārama Hill", listOf("Marama Hill"), exact),
        // Ask first: a possessive, hyphen, or apostrophe is not a space, and a surname, a part, or a fuzzy match is close.
        StrengthCase("Mary", listOf("Mary's Mum"), close),
        StrengthCase("Sam", listOf("Sam's Garage"), close),
        StrengthCase("Jo", listOf("Jo-Anne Reid"), close),
        StrengthCase("Mary Smith", listOf("Mary Smith-Jones"), close),
        StrengthCase("Smith", listOf("Mary Smith"), close),
        StrengthCase("Ann", listOf("Annabel Reid"), close),
        StrengthCase("Mary Watson", listOf("Mary Jane Watson"), close),
        StrengthCase("Mark Smith", listOf("Mary Smith"), close),
        StrengthCase("Nic", listOf("Nicola Smith"), close),
        StrengthCase("Tin", listOf("Justin Bell", "Tina Moore"), close),
        // Two contacts called the same thing: no pick at all (as before).
        StrengthCase("Mary Smith", listOf("Mary Smith", "Mary Smith"), null),
    )

    @TestFactory
    fun `phone and SMS match strength decides dial or ask`(): List<DynamicTest> = strengthCases.map { case ->
        DynamicTest.dynamicTest("\"${case.said}\" in ${case.contacts} -> ${case.expected}") {
            val f = fixture(case.contacts)
            val match = resolveMatch(f, case.said)
            assertEquals(case.expected, match?.strength, "said='${case.said}' contacts=${case.contacts}")
        }
    }

    @TestFactory
    fun `email match strength uses the same rule`(): List<DynamicTest> = listOf(
        StrengthCase("Mary Smith", listOf("Mary Smith"), exact),
        StrengthCase("Mary", listOf("Mary's Mum"), close),
        StrengthCase("Sam", listOf("Sam's Garage"), close),
        StrengthCase("Smith", listOf("Mary Smith"), close),
    ).map { case ->
        DynamicTest.dynamicTest("email \"${case.said}\" in ${case.contacts} -> ${case.expected}") {
            val f = fixture(case.contacts)
            assertEquals(case.expected, resolveEmailMatch(f, case.said)?.strength, "said='${case.said}'")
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
        val f = fixture(listOf("Grant Jones"))
        f.store(alias)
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

    /** #3048 step 4: a close form only ("Jo's Mum", "Mum's Work", "Tim's Dad") never dials at once. */
    @TestFactory
    fun `close family names never dial at once`(): List<DynamicTest> = listOf("my mum", "my dad").map { said ->
        DynamicTest.dynamicTest("make_call \"$said\" with close matches never dials") {
            val f = fixture(listOf("Jo's Mum", "Mum's Work", "Tim's Dad"))
            runBlocking { f.handler.handle("make_call", mapOf("contact" to said)) }
            verify(exactly = 0) { f.context.startActivity(any()) }
        }
    }

    @Test
    fun `make_call mum with the one Mum saved dials that contact`() {
        val f = fixture(listOf("Mum"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "mum")) }
        assertEquals("Calling Mum", assertInstanceOf(SkillResult.Success::class.java, result).content)
        verify(exactly = 1) { f.context.startActivity(any()) }
    }

    @Test
    fun `make_call mum with two Mum contacts does not dial either`() {
        val f = fixture(listOf("Mum Jane", "Mum Susan"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "mum")) }
        val question = assertInstanceOf(SkillResult.SlotQuestion::class.java, result)
        assertEquals("I found more than one mum: Mum Jane or Mum Susan. Who do you mean?", question.request.promptMessage)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `a saved nickname is exact even when the name only resembles the contact`() {
        val f = fixture(listOf("Alice Smith"))
        f.store(ContactAliasEntity(
            alias = "wife",
            displayName = "Alice Smith",
            contactId = "1",
            phoneNumber = "0211000001",
        ))
        assertEquals(exact, resolveMatch(f, "my wife")?.strength)
    }

    private fun resolveMatch(f: Fixture, said: String): NativeIntentHandler.ContactMatch? {
        val method = NativeIntentHandler::class.java.getDeclaredMethod("resolveContactMatch", String::class.java)
            .apply { isAccessible = true }
        return method.invoke(f.handler, said) as NativeIntentHandler.ContactMatch?
    }

    private fun resolveEmailMatch(f: Fixture, said: String): NativeIntentHandler.EmailMatch? {
        val method = NativeIntentHandler::class.java.getDeclaredMethod("resolveContactEmailMatch", String::class.java)
            .apply { isAccessible = true }
        return method.invoke(f.handler, said) as NativeIntentHandler.EmailMatch?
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
    fun `make_call on a close word start asks with the name it found`() {
        // #2980: "Ann" for Annabel Reid is close, so it asks first; the question says the found name, not "Ann".
        val f = fixture(listOf("Annabel Reid"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "Ann")) }
        val question = assertInstanceOf(SkillResult.SlotQuestion::class.java, result)
        assertEquals("Did you mean Annabel Reid?", question.request.promptMessage)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `make_call on a word-start match still dials the one contact`() {
        val f = fixture(listOf("Nicola Smith", "Norman Hale"))
        val method = NativeIntentHandler::class.java.getDeclaredMethod("resolveContactNumber", String::class.java)
            .apply { isAccessible = true }
        assertEquals(phoneNumberOf(0), method.invoke(f.handler, "Nic"))
    }

    // ── #2980: a close match asks "Did you mean ...?" before it dials or sends ──

    private fun contactIdOf(f: Fixture, said: String): String =
        resolveMatch(f, said)!!.contactId

    @Test
    fun `make_call on a close match asks first and dials nothing`() {
        val f = fixture(listOf("Mary Smith"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "Mark Smith")) }
        val question = assertInstanceOf(SkillResult.SlotQuestion::class.java, result)
        assertEquals("contact_choice", question.request.missingSlot.name)
        assertEquals("Did you mean Mary Smith?", question.request.promptMessage)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `make_call on an exact name dials at once with no question`() {
        val f = fixture(listOf("Mary Smith"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "Mary Smith")) }
        assertInstanceOf(SkillResult.Success::class.java, result)
        verify(exactly = 1) { f.context.startActivity(any()) }
    }

    @Test
    fun `yes to the question dials the bound contact by id`() {
        val f = fixture(listOf("Mary Smith"))
        val id = contactIdOf(f, "Mark Smith")
        val params = mapOf("contact" to "Mark Smith", CONTACT_CHOICE_ID to id, CONTACT_CHOICE_NAME to "Mary Smith")
        val result = runBlocking { f.handler.handle("make_call", params) }
        assertInstanceOf(SkillResult.Success::class.java, result)
        verify(exactly = 1) { f.context.startActivity(any()) }
    }

    @Test
    fun `a yes to a contact whose name has changed dials nobody`() {
        val f = fixture(listOf("Mary Smith"))
        val id = contactIdOf(f, "Mark Smith")
        val params = mapOf("contact" to "Mark Smith", CONTACT_CHOICE_ID to id, CONTACT_CHOICE_NAME to "Mary Smithers")
        val result = runBlocking { f.handler.handle("make_call", params) }
        assertInstanceOf(SkillResult.Failure::class.java, result)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `send_sms on a close match asks first and opens no composer`() {
        val f = fixture(listOf("Mary Smith"))
        val result = runBlocking {
            f.handler.handle("send_sms", mapOf("contact" to "Mark Smith", "message" to "hi"))
        }
        val question = assertInstanceOf(SkillResult.SlotQuestion::class.java, result)
        assertEquals("Did you mean Mary Smith?", question.request.promptMessage)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `a model-route call on a close match gets a plain not-found, with no name and no question (review r1 H6)`() {
        val f = fixture(listOf("Mary Smith"))
        val result = runBlocking {
            f.handler.handle("make_call", mapOf("contact" to "Mark Smith"), IntentRoute.LLM_TOOL)
        }
        val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
        assertTrue(failure.error.startsWith("I couldn't find that contact"), failure.error)
        assertFalse(failure.error.contains("Mary"), failure.error)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `a model-route call ignores forged choice params and never dials them`() {
        val f = fixture(listOf("Mary Smith"))
        val forged = mapOf("contact" to "Mark Smith", CONTACT_CHOICE_ID to "999", CONTACT_CHOICE_NAME to "Mary Smith")
        val result = runBlocking { f.handler.handle("make_call", forged, IntentRoute.LLM_TOOL) }
        assertInstanceOf(SkillResult.Failure::class.java, result)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `a choice id without its name is ignored, so the close match asks (review r1 H6)`() {
        val f = fixture(listOf("Mary Smith"))
        val id = contactIdOf(f, "Mark Smith")
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "Mark Smith", CONTACT_CHOICE_ID to id)) }
        assertInstanceOf(SkillResult.SlotQuestion::class.java, result)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `the reply after a yes names the matched contact, not the said name (review r1 L1)`() {
        val f = fixture(listOf("Mary Smith"))
        val id = contactIdOf(f, "Mark Smith")
        val params = mapOf("contact" to "Mark Smith", "message" to "hi", CONTACT_CHOICE_ID to id, CONTACT_CHOICE_NAME to "Mary Smith")
        val result = runBlocking { f.handler.handle("send_sms", params) }
        val success = assertInstanceOf(SkillResult.Success::class.java, result)
        assertTrue(success.content.contains("Mary Smith"), success.content)
        assertFalse(success.content.contains("Mark"), success.content)
    }

    @Test
    fun `a refused name is not suggested again, it is couldn't find (review r1 M2)`() {
        val f = fixture(listOf("Mary Smith"))
        val params = mapOf("contact" to "Mark Smith", CONTACT_CHOICE_CONFIRM to "true", CONTACT_CHOICE_REFUSED to "Mary Smith")
        val result = runBlocking { f.handler.handle("make_call", params) }
        val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
        assertTrue(failure.error.startsWith("I couldn't find Mark Smith"), failure.error)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `an exact match outranks a close one (review r1 L2)`() {
        val f = fixture(listOf("Smith, Jane", "Jane Smith-Hale"))
        val match = resolveMatch(f, "Jane Smith")!!
        assertEquals("Smith, Jane", match.displayName)
        assertEquals(exact, match.strength)
    }

    @Test
    fun `a first-name exact match outranks a close one for the same first name (review r1 L2)`() {
        val f = fixture(listOf("Mary Smith", "Mary's Mum"))
        val match = resolveMatch(f, "Mary")!!
        assertEquals("Mary Smith", match.displayName)
        assertEquals(exact, match.strength)
    }

    /** Review r2 R2-H3: a model call that is not found gets no names, and is told not to try again. */
    @Test
    fun `a model call not found gets the plain reply with no names and a do-not-retry detail (review r2 H3)`() {
        val f = fixture(listOf("Mary Smith", "Stephen Hale"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "Zed Quinn"), IntentRoute.LLM_TOOL) }
        val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
        assertEquals("I couldn't find that contact.", failure.error)
        assertEquals("Ask the user for the name. Do not try again.", failure.technicalDetail)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    /** Review r2 rule 4: a name given in a reply is asked for with the confirm flag, and never dialled, even exact. */
    @Test
    fun `a confirmed name is asked for and never dialled, even on an exact match (review r2 rule 4)`() {
        val f = fixture(listOf("Tom Hale"))
        val params = mapOf("contact" to "Tom Hale", "message" to "hi", CONTACT_CHOICE_CONFIRM to "true")
        val result = runBlocking { f.handler.handle("send_sms", params) }
        val question = assertInstanceOf(SkillResult.SlotQuestion::class.java, result)
        assertEquals("Did you mean Tom Hale?", question.request.promptMessage)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `a confirmed name that was refused is couldn't find, not asked again (review r1 M2)`() {
        val f = fixture(listOf("Tom Hale"))
        val params = mapOf("contact" to "Tom Hale", CONTACT_CHOICE_CONFIRM to "true", CONTACT_CHOICE_REFUSED to "Tom Hale")
        val result = runBlocking { f.handler.handle("make_call", params) }
        val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
        assertTrue(failure.error.startsWith("I couldn't find Tom Hale"), failure.error)
    }

    /** Review r3 H1: a confirmed name that is no contact (a number, an address) starts nothing. */
    @Test
    fun `a confirmed number or address that matches no contact starts nothing (review r3 H1)`() {
        val f = fixture(listOf("Mary Smith"))
        for (said in listOf("5", "021 555 1234", "tom@example.com")) {
            val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to said, CONTACT_CHOICE_CONFIRM to "true")) }
            assertEquals("Say 'call' and the number.", assertInstanceOf(SkillResult.Failure::class.java, result, said).error, said)
        }
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    @Test
    fun `a confirmed text or email with no contact starts nothing (review r3 H1)`() {
        val f = fixture(listOf("Mary Smith"))
        val sms = runBlocking { f.handler.handle("send_sms", mapOf("contact" to "111", "message" to "hi", CONTACT_CHOICE_CONFIRM to "true")) }
        assertEquals("Say 'text' and the number.", assertInstanceOf(SkillResult.Failure::class.java, sms).error)
        for (said in listOf("5", "tom@example.com")) {
            val mail = runBlocking {
                f.handler.handle("send_email", mapOf("contact" to said, "subject" to "s", "body" to "b", CONTACT_CHOICE_CONFIRM to "true"))
            }
            assertEquals("Say 'email' and the address.", assertInstanceOf(SkillResult.Failure::class.java, mail, said).error, said)
        }
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    /** Review r3 H1: two contacts with the same name have no single id to bind, so they say which one and start nothing. */
    @Test
    fun `a confirmed name shared by two contacts says which one, and starts nothing (review r3 H1)`() {
        val f = fixture(listOf("Tom Hale", "Tom Hale"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "Tom Hale", CONTACT_CHOICE_CONFIRM to "true")) }
        assertEquals("I found more than one Tom Hale. Say which one.", assertInstanceOf(SkillResult.Failure::class.java, result).error)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    /** Review r3: an ordinary exact name with no confirm still dials at once. */
    @Test
    fun `an exact name with no confirm still dials at once (review r3)`() {
        val f = fixture(listOf("Tom Hale"))
        runBlocking { f.handler.handle("make_call", mapOf("contact" to "Tom Hale")) }
        verify(exactly = 1) { f.context.startActivity(any()) }
    }

    /** Review r3 item 8: the permission card names the bound contact, not the word the user said. */
    @Test
    fun `a bound choice without contacts permission names the bound contact (review r3 item 8)`() {
        val f = fixture(listOf("Mary Smith"))
        every { f.context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_DENIED
        val result = runBlocking {
            f.handler.handle("make_call", mapOf("contact" to "Mark Smith", CONTACT_CHOICE_ID to "1", CONTACT_CHOICE_NAME to "Mary Smith"))
        }
        assertEquals("Mary Smith", assertInstanceOf(SkillResult.CapabilityRequired::class.java, result).contextParams["contact"])
    }

    /** Review r3 item 9: a yes keeps the number the question matched, not the contact's primary number. */
    @Test
    fun `a bound choice keeps the number it matched (review r3 item 9)`() {
        val f = fixture(listOf("Tom Hale"))
        assertEquals("0299999999", f.handler.boundContactMatch("1", "Tom Hale", "0299999999")?.phoneNumber)
    }

    /** Review r4 item 4: a confirmed nickname whose alias has no contact id starts nothing. */
    @Test
    fun `a confirmed nickname with no contact id starts nothing (review r4 item 4)`() {
        val f = fixture(listOf("Mary Smith"))
        f.store(ContactAliasEntity(
            alias = "nick",
            displayName = "Nick Smith",
            contactId = "",
            phoneNumber = "0299999999",
        ))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "Nick", CONTACT_CHOICE_CONFIRM to "true")) }
        assertInstanceOf(SkillResult.Failure::class.java, result)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    /** Review r4 item 2: a model call never carries a did-you-mean key, so a forged confirm cannot ask about Mary. */
    @Test
    fun `a model call with forged did-you-mean keys gets no did-you-mean question (review r4 item 2)`() {
        val f = fixture(listOf("Mary Smith"))
        val forged = mapOf(
            "contact" to "Mark Smith",
            CONTACT_CHOICE_CONFIRM to "true",
            CONTACT_CHOICE_REFUSED to "Tom Hale",
            CONTACT_CHOICE_NUMBER to "0299999999",
            CONTACT_CHOICE_ASKED_AT to "2000-01-01T00:00",
            CONTACT_CHOICE_ASKED_NANOS to "1",
        )
        val result = runBlocking { f.handler.handle("make_call", forged, IntentRoute.LLM_TOOL) }
        assertFalse(result is SkillResult.SlotQuestion, result.toString())
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    /**
     * Review r5: an accent or a macron is no difference to a name. The contacts provider's LIKE folds ASCII case only,
     * so "Marama" never reached "Mārama" before the scorer could fold it. Each request must match exactly as its
     * accented spelling does.
     */
    @Test
    fun `a name typed without its accents or macrons matches as the accented spelling does (review r5)`() {
        val cases = listOf(
            Triple("Marama Hill", "Mārama Hill", "Mārama Hill"),
            Triple("Marama", "Mārama", "Mārama Hill"),
            Triple("Mārama Hill", "Marama Hill", "Marama Hill"),
            Triple("Mārama", "Marama", "Marama Hill"),
            Triple("Jose Ruiz", "José Ruiz", "José Ruiz"),
            Triple("Jose", "José", "José Ruiz"),
            Triple("José Ruiz", "Jose Ruiz", "Jose Ruiz"),
            Triple("José", "Jose", "Jose Ruiz"),
        )
        for ((request, baseline, contact) in cases) {
            val expected = resolveMatch(fixture(listOf(contact)), baseline)
            val actual = resolveMatch(fixture(listOf(contact)), request)
            assertNotNull(actual, request)
            assertEquals(expected?.displayName, actual?.displayName, request)
            assertEquals(expected?.strength, actual?.strength, request)
        }
    }

    /** Review r5: "Rama" is still no match for "Mārama": the accent fold changes spelling, not word boundaries. */
    @Test
    fun `a fragment of an accented name still does not match it (review r5)`() {
        assertNull(resolveMatch(fixture(listOf("Mārama Hill")), "Rama"))
    }

    /** Review r5: someone with "Marama" and "Mārama" in contacts is never given one of them silently. */
    @Test
    fun `a name that matches both a plain and an accented contact is never picked silently (review r5)`() {
        val f = fixture(listOf("Marama Hill", "Mārama Hill"))
        assertNull(resolveMatch(f, "Marama Hill"))
        assertNull(resolveMatch(f, "Mārama Hill"))
    }

    @Test
    fun `a confirmed name matching a plain and an accented contact says which one (review r5)`() {
        val f = fixture(listOf("Marama Hill", "Mārama Hill"))
        val result = runBlocking { f.handler.handle("make_call", mapOf("contact" to "Marama Hill", CONTACT_CHOICE_CONFIRM to "true")) }
        assertEquals("I found more than one Marama Hill. Say which one.", assertInstanceOf(SkillResult.Failure::class.java, result).error)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    /**
     * Review r5: the email path folds the same way. Before the fix the existence check saw the contact but the address
     * lookup did not, so the composer opened with no recipient.
     */
    @Test
    fun `an email to a name typed without its macron opens the composer to that contact's address (review r5)`() {
        val f = fixture(listOf("Mārama Hill"))
        val result = runBlocking {
            f.handler.handle("send_email", mapOf("contact" to "Marama Hill", "subject" to "s", "body" to "b"))
        }
        val success = assertInstanceOf(SkillResult.Success::class.java, result)
        assertTrue(success.content.contains("@"), success.content)
        verify(exactly = 1) { f.context.startActivity(any()) }
    }

    private fun nfd(text: String): String = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)

    /** Review r6 H1: a stored decomposed name ("a" + combining macron) is found by a plain request. */
    @Test
    fun `a decomposed accented name is found by its plain spelling (review r6 H1)`() {
        assertEquals(nfd("Mārama Hill"), resolveMatch(fixture(listOf(nfd("Mārama Hill"))), "Marama Hill")?.displayName)
        assertEquals(nfd("Mārama Hill"), resolveMatch(fixture(listOf(nfd("Mārama Hill"))), "Marama")?.displayName)
    }

    /** Review r6 H1: a plain and a decomposed contact are both candidates, so neither is picked silently. */
    @Test
    fun `a plain and a decomposed contact are both found and neither is picked silently (review r6 H1)`() {
        val f = fixture(listOf("Marama Hill", nfd("Mārama Hill")))
        assertNull(resolveMatch(f, "Marama Hill"))
        assertNull(resolveMatch(f, "Marama"))
    }

    /** Review r6 H1: "Rama" stays no match for a decomposed accented name. */
    @Test
    fun `a fragment of a decomposed accented name still does not match it (review r6 H1)`() {
        assertNull(resolveMatch(fixture(listOf(nfd("Mārama Hill"))), "Rama"))
    }

    /**
     * Review r6 H1: "Mark Smithson" is a loose AND hit for "Mark Smith" and does not score, while "Mary Smith" only
     * matches the OR query (no "k" for the GLOB prefilter of "mark"). The OR query must run and find it.
     */
    @Test
    fun `a loose AND hit does not stop the OR query finding a close name (review r6 H1)`() {
        assertEquals("Mary Smith", resolveMatch(fixture(listOf("Mark Smithson", "Mary Smith")), "Mark Smith")?.displayName)
    }

    /** Review r6 H1: "Mark Smith" still asks about "Mary Smith" rather than dialling it. */
    @Test
    fun `Mark Smith still asks about Mary Smith (review r6 H1)`() {
        assertEquals(
            NativeIntentHandler.ContactMatchStrength.CLOSE,
            resolveMatch(fixture(listOf("Mary Smith")), "Mark Smith")?.strength,
        )
    }

    /** Review r6 M1: an accent-only twin in the Contacts table means the spelling must be asked. */
    @Test
    fun `an accent-only twin without a number asks which spelling is meant (review r6 M1)`() {
        val f = fixture(listOf("Marama Hill", "Mārama Hill"), noNumber = setOf("Marama Hill"))
        val match = resolveMatch(f, "Marama Hill")
        assertEquals("Mārama Hill", match?.displayName)
        assertEquals(NativeIntentHandler.ContactMatchStrength.CLOSE, match?.strength)
    }

    /** Review r6 M1: with no accent-only twin, an accented contact is still dialled at once. */
    @Test
    fun `an accented name with no accent-only twin still dials at once (review r6 M1)`() {
        assertEquals(
            NativeIntentHandler.ContactMatchStrength.EXACT,
            resolveMatch(fixture(listOf("Mārama Hill")), "Marama Hill")?.strength,
        )
    }

    /** Review r6 M1: the same rule for email. */
    @Test
    fun `an email to an accent-only twin asks which spelling is meant (review r6 M1)`() {
        val f = fixture(listOf("Marama Hill", "Mārama Hill"), noEmail = setOf("Marama Hill"))
        val match = resolveEmailMatch(f, "Marama Hill")
        assertEquals("Mārama Hill", match?.displayName)
        assertEquals(NativeIntentHandler.ContactMatchStrength.CLOSE, match?.strength)
    }

    /** Review r6 L1: a provider that rejects GLOB falls back to LIKE and still finds the contact. */
    @Test
    fun `a provider that rejects GLOB falls back to LIKE and still finds the contact (review r6 L1)`() {
        assertEquals("Marama Hill", resolveMatch(fixture(listOf("Marama Hill"), failGlob = true), "Marama")?.displayName)
    }

    /** Review r6 M1a: "call Marama" (first name) against "Marama Hill" (no number) and "Mārama Hill" must ask. */
    @Test
    fun `a first name that matches an accent-only twin asks which one is meant (review r6 M1a)`() {
        val f = fixture(listOf("Marama Hill", "Mārama Hill"), noNumber = setOf("Marama Hill"))
        val match = resolveMatch(f, "Marama")
        assertEquals("Mārama Hill", match?.displayName)
        assertEquals(NativeIntentHandler.ContactMatchStrength.CLOSE, match?.strength)
    }

    /** Review r6 M1a: the same first-name rule for email. */
    @Test
    fun `a first name email to an accent-only twin asks which one is meant (review r6 M1a)`() {
        val f = fixture(listOf("Marama Hill", "Mārama Hill"), noEmail = setOf("Marama Hill"))
        val match = resolveEmailMatch(f, "Marama")
        assertEquals("Mārama Hill", match?.displayName)
        assertEquals(NativeIntentHandler.ContactMatchStrength.CLOSE, match?.strength)
    }

    /**
     * Review r6 M1b: the nickname "boss" points to "Mārama Hill", who has no email. "Marama Hill" has one. The email
     * must ask about "Marama Hill", not open a draft to them, because only the nickname's own contact may be EXACT.
     */
    @Test
    fun `a nickname email never opens a draft to another contact (review r6 M1b)`() {
        val f = fixture(listOf("Mārama Hill", "Marama Hill"), noEmail = setOf("Mārama Hill"))
        f.store(ContactAliasEntity(
            alias = "boss",
            displayName = "Mārama Hill",
            contactId = "1",
            phoneNumber = "0211000001",
        ))
        // The nickname points at a person, so the other one is not even asked about: the reply says there is no address.
        assertNull(resolveEmailMatch(f, "boss"))
    }

    private val numberA = "0299000002"
    private val numberB = "0211000001"

    /** Review r6 L5, r7 H1: one person stored twice in NFC and NFD with the same number is found, with that number. */
    @Test
    fun `one person stored twice in NFC and NFD with one number does not start a question (review r6 L5)`() {
        val decomposed = nfd("Mārama Hill")
        val f = fixture(listOf("Mārama Hill", decomposed), numbers = mapOf("Mārama Hill" to numberA, decomposed to numberA))
        assertEquals(numberA, resolveMatch(f, "Mārama Hill")?.phoneNumber)
    }

    /** Review r6 L5, r7 H1: one person stored twice in case and spacing with one number is found, with that number. */
    @Test
    fun `one person stored twice in case or spacing with one number does not start a question (review r6 L5)`() {
        val f = fixture(listOf("Marama  Hill", "marama hill"), numbers = mapOf("Marama  Hill" to numberA, "marama hill" to numberA))
        assertEquals(numberA, resolveMatch(f, "Marama Hill")?.phoneNumber)
    }

    /** Review r7 H1: two people whose names differ only in case or spacing, with different numbers, are never picked. */
    @Test
    fun `two people with different numbers under case or spacing variants are never picked (review r7 H1)`() {
        val numbers = mapOf("Tom Hale" to numberA, "tom hale" to numberB)
        assertNull(resolveMatch(fixture(listOf("Tom Hale", "tom hale"), numbers = numbers), "Tom Hale"))
        assertNull(resolveMatch(fixture(listOf("tom hale", "Tom Hale"), numbers = numbers), "Tom Hale"))
        assertNull(resolveMatch(fixture(listOf("Tom Hale", "tom hale"), numbers = numbers), "Tom"))
        assertNull(resolveMatch(fixture(listOf("tom hale", "Tom Hale"), numbers = numbers), "Tom"))
    }

    /** Review r7 H1: a double space is spelling only, but two numbers still make two people. */
    @Test
    fun `a double space variant with a different number is never picked (review r7 H1)`() {
        val numbers = mapOf("Tom  Hale" to numberA, "tom hale" to numberB)
        assertNull(resolveMatch(fixture(listOf("Tom  Hale", "tom hale"), numbers = numbers), "Tom Hale"))
        assertNull(resolveMatch(fixture(listOf("tom hale", "Tom  Hale"), numbers = numbers), "Tom Hale"))
    }

    /** Review r7 H1: NFC and NFD copies with different numbers are two people. */
    @Test
    fun `NFC and NFD copies with different numbers are never picked (review r7 H1)`() {
        val decomposed = nfd("Mārama Hill")
        val numbers = mapOf("Mārama Hill" to numberA, decomposed to numberB)
        assertNull(resolveMatch(fixture(listOf("Mārama Hill", decomposed), numbers = numbers), "Mārama Hill"))
        assertNull(resolveMatch(fixture(listOf(decomposed, "Mārama Hill"), numbers = numbers), "Mārama Hill"))
    }

    /** Review r7 H1: a plain and an accented twin with different numbers is never picked, by first or full name. */
    @Test
    fun `an accent twin with a different number is never picked (review r7 H1)`() {
        val numbers = mapOf("Marama Hill" to numberA, "Mārama Hill" to numberB)
        val f = fixture(listOf("Marama Hill", "Mārama Hill"), numbers = numbers)
        assertNull(resolveMatch(f, "Marama"))
        assertNull(resolveMatch(f, "Marama Hill"))
    }

    /** Review r7 H1: identical names with one number are one person, so the call goes at once. */
    @Test
    fun `identical names with the same number are one person (review r7 H1)`() {
        val f = fixture(listOf("Tom Hale", "Tom Hale"), numbers = mapOf("Tom Hale" to numberA))
        assertEquals(numberA, resolveMatch(f, "Tom Hale")?.phoneNumber)
    }

    /** Review r7 H1: identical names with different numbers are two people and start no call. */
    @Test
    fun `identical names with different numbers are never picked (review r7 H1)`() {
        val f = fixture(listOf("Tom Hale", "Tom Hale"))
        assertNull(resolveMatch(f, "Tom Hale"))
    }

    /** Review r7: the text path gives the same answer as the call path for an accent-only twin with no number. */
    @Test
    fun `a text to a first name with an accent-only twin asks which one is meant (review r7 M1a)`() {
        val f = fixture(listOf("Marama Hill", "Mārama Hill"), noNumber = setOf("Marama Hill"))
        val result = runBlocking { f.handler.handle("send_sms", mapOf("contact" to "Marama", "message" to "hi")) }
        val question = assertInstanceOf(SkillResult.SlotQuestion::class.java, result)
        assertEquals("Did you mean Mārama Hill?", question.request.promptMessage)
        verify(exactly = 0) { f.context.startActivity(any()) }
    }

    /** #3004: a nickname that matches only by accents dials its contact when no contact has the spoken name. */
    @Test
    fun `a nickname typed with accents dials its contact when no contact has that name (#3004)`() {
        val f = fixture(listOf("Someone Else"))
        f.store(ContactAliasEntity(
            alias = "nana", displayName = "Nana Person", contactId = "7", phoneNumber = "0299000007",
        ))
        val match = resolveMatch(f, "Nānā")
        assertEquals("0299000007", match?.phoneNumber)
        assertEquals(exact, match?.strength)
    }

    /** #3004: a contact with exactly the spoken name beats a nickname that matches only by accents. */
    @Test
    fun `a contact with the exact spoken name beats a nickname that matches only by accents (#3004)`() {
        val f = fixture(listOf("Nānā"))
        f.store(ContactAliasEntity(
            alias = "nana", displayName = "Nana Person", contactId = "7", phoneNumber = "0299000007",
        ))
        val match = resolveMatch(f, "Nānā")
        assertEquals("Nānā", match?.displayName)
        assertEquals(phoneNumberOf(0), match?.phoneNumber)
    }

    /** #3004: an exact nickname spelling wins even when a contact has the spoken name. */
    @Test
    fun `an exact nickname spelling wins over a contact with the same spoken name (#3004)`() {
        val f = fixture(listOf("Nānā"))
        f.store(ContactAliasEntity(
            alias = "nānā", displayName = "Nana Person", contactId = "7", phoneNumber = "0299000007",
        ))
        assertEquals("0299000007", resolveMatch(f, "Nānā")?.phoneNumber)
    }

    /** #3004: an email to a folded nickname goes to that nickname's contact, when no contact has the spoken name. */
    @Test
    fun `an email to a folded nickname goes to its contact when no contact has the spoken name (#3004)`() {
        val f = fixture(listOf("Someone Else", "Nana Person"))
        f.store(ContactAliasEntity(
            alias = "nana", displayName = "Nana Person", contactId = "2", phoneNumber = "0211000002",
        ))
        val match = resolveEmailMatch(f, "Nānā")
        assertEquals("Nana Person", match?.displayName)
        assertEquals(exact, match?.strength)
    }

    /** #3013 H1: two people share the folded nickname and no contact has the spoken name: nobody is picked. */
    @Test
    fun `two people share a folded nickname and no contact has the spoken name, so nobody is picked (H1)`() {
        val f = fixture(listOf("Nana Smith"))
        f.store(ContactAliasEntity(alias = "nana", displayName = "Ann Ray", contactId = "9", phoneNumber = "0299000009"))
        f.store(ContactAliasEntity(alias = "nānā", displayName = "Bea Lin", contactId = "10", phoneNumber = "0299000010"))
        assertNull(resolveMatch(f, "Nána"))
        assertNull(resolveEmailMatch(f, "Nána"))
    }

    /** #3013 M1: a contact with exactly the spoken name beats an accent-only nickname, decomposed spelling too. */
    @Test
    fun `a contact named exactly beats an accent-only nickname, decomposed spelling too (M1)`() {
        val f = fixture(listOf("Nānā"))
        f.store(ContactAliasEntity(alias = "nana", displayName = "Nana Person", contactId = "7", phoneNumber = "0299000007"))
        assertEquals("Nānā", resolveMatch(f, nfd("Nānā"))?.displayName)
    }

    /** #3013 M1: "The" in the name and a plain-word nickname: the contact with the full name wins. */
    @Test
    fun `a contact with The in its name beats a plain-word nickname (M1)`() {
        val f = fixture(listOf("The Plümber"))
        f.store(ContactAliasEntity(alias = "plumber", displayName = "Pat Ray", contactId = "9", phoneNumber = "0299000009"))
        assertEquals("The Plümber", resolveMatch(f, "The Plümber")?.displayName)
    }

    /** #3013 L1: the exact contact "Nana Smith" beats a nickname stored as "nána smith"; the contact's own name comes back. */
    @Test
    fun `an exact contact beats a nickname stored with accents and spacing as the same spoken name (L1)`() {
        val f = fixture(listOf("Nana Smith"))
        f.store(ContactAliasEntity(alias = "nána smith", displayName = "Pat Ray", contactId = "9", phoneNumber = "0299000009"))
        val match = resolveMatch(f, "Nana Smith")
        assertEquals("Nana Smith", match?.displayName)
        assertEquals(exact, match?.strength)
    }

    /** #3013 M1: two contacts found by name and an accent-only nickname: nobody is picked. */
    @Test
    fun `two contacts found by name beat an accent-only nickname, so nobody is picked (M1)`() {
        val f = fixture(listOf("José Ruiz", "José Smith"))
        f.store(ContactAliasEntity(alias = "jose", displayName = "Ann Ray", contactId = "9", phoneNumber = "0299000009"))
        assertNull(resolveMatch(f, "José"))
    }

    /** #3013 M1: the same, when the nickname's own contact is one of the two found by name. */
    @Test
    fun `two contacts found by name are nobody even when one is the nickname's own contact (M1)`() {
        val f = fixture(listOf("José Ruiz", "José Smith"))
        f.store(ContactAliasEntity(alias = "jose", displayName = "José Smith", contactId = "2", phoneNumber = "0211000002"))
        assertNull(resolveMatch(f, "José"))
    }

    /** #3013 M1 for email: two contacts found by name and an accent-only nickname: nobody is picked. */
    @Test
    fun `an email to an accent-only nickname with two contacts found by name is nobody (M1)`() {
        val f = fixture(listOf("José Ruiz", "José Smith", "Ann Ray"))
        f.store(ContactAliasEntity(alias = "jose", displayName = "Ann Ray", contactId = "3", phoneNumber = "0299000003"))
        assertNull(resolveEmailMatch(f, "José"))
    }

    /** #3013 M2: an empty contact "Nána" must not hand the call to "Nana Smith" through a close name. */
    @Test
    fun `an empty exact contact does not hand the call to a close name (M2)`() {
        val f = fixture(listOf("Nána", "Nana Smith"), noNumber = setOf("Nána"))
        f.store(ContactAliasEntity(alias = "nana", displayName = "Ann Ray", contactId = "9", phoneNumber = "0299000009"))
        f.store(ContactAliasEntity(alias = "nānā", displayName = "Bea Lin", contactId = "10", phoneNumber = "0299000010"))
        assertNull(resolveMatch(f, "Nána"))
    }

    /** #3013 M2 for email: the same empty "Nána" does not open a draft to "Nana Smith". */
    @Test
    fun `an empty exact contact does not open an email to a close name (M2)`() {
        val f = fixture(listOf("Nána", "Nana Smith"), noNumber = setOf("Nána"), noEmail = setOf("Nána"))
        f.store(ContactAliasEntity(alias = "nana", displayName = "Ann Ray", contactId = "9", phoneNumber = "0299000009"))
        f.store(ContactAliasEntity(alias = "nānā", displayName = "Bea Lin", contactId = "10", phoneNumber = "0299000010"))
        assertNull(resolveEmailMatch(f, "Nána"))
    }

    /** #3013 M2: an accent-only nickname with a different person found by name asks, and dials nothing yet. */
    @Test
    fun `an accent-only nickname asks about a different person found by name instead of dialling (M2)`() {
        val f = fixture(listOf("José Ruiz"))
        f.store(ContactAliasEntity(alias = "jose", displayName = "Ann Ray", contactId = "9", phoneNumber = "0299000009"))
        val match = resolveMatch(f, "José")
        assertEquals("José Ruiz", match?.displayName)
        assertEquals(close, match?.strength)
    }

    /** #3013 M2 for email: the same question, never a draft before the yes. */
    @Test
    fun `an accent-only nickname email asks about a different person found by name (M2)`() {
        val f = fixture(listOf("José Ruiz"))
        f.store(ContactAliasEntity(alias = "jose", displayName = "Ann Ray", contactId = "9", phoneNumber = "0299000009"))
        val match = resolveEmailMatch(f, "José")
        assertEquals("José Ruiz", match?.displayName)
        assertEquals(close, match?.strength)
    }

    /** #3013 permission: without READ_CONTACTS the accent-only nickname is used (accepted, stated in the PR). */
    @Test
    fun `without contacts permission an accent-only nickname still dials (accepted, #3013)`() {
        val f = fixture(listOf("Someone Else"))
        f.store(ContactAliasEntity(alias = "nana", displayName = "Nana Person", contactId = "7", phoneNumber = "0299000007"))
        every { f.contentResolver.query(any(), any(), any(), any(), any()) } throws SecurityException("denied")
        assertEquals("0299000007", resolveMatch(f, "Nānā")?.phoneNumber)
    }

    /** #3013 L2: any other failure of the contact check means the accent-only nickname is not used. */
    @Test
    fun `when the contact check fails for another reason the accent-only nickname is not used (L2)`() {
        val f = fixture(listOf("Someone Else"))
        f.store(ContactAliasEntity(alias = "nana", displayName = "Nana Person", contactId = "7", phoneNumber = "0299000007"))
        every { f.contentResolver.query(any(), any(), any(), any(), any()) } throws IllegalStateException("boom")
        assertNotEquals("0299000007", resolveMatch(f, "Nānā")?.phoneNumber)
    }

    /**
     * #2979 round 4: a call reply to a place question never reaches the handler unless it is "the"/"my"/home/work or an
     * emergency. The handler accepts one whole word of a contact ("Pizza" dials "Bella Pizza"), so a reply such as "Ring
     * Pizza" must be read as the place. Made-up contacts are named here, nobody is dialled.
     */
    @Test
    fun `round 4 - a call reply that names a contact by one word is kept as the place`() {
        val router = com.kernel.ai.core.skills.QuickIntentRouter(
            intentContractRegistry = com.kernel.ai.core.skills.intent.IntentContractRegistry(),
        )
        val replies = listOf(
            "Phone Repairs", "Phone World", "Ring Pizza", "Call Me Sam", "Ring o' Bells", "Dial Tone Records",
            "Call Me Maybe Karaoke", "Ring Ring Pizza", "Phone Repairs Plus", "Call Shop", "Ring Fencing",
        )
        val reachesHandler = replies.filter {
            com.kernel.ai.core.skills.slot.placeReplyRunsOtherCommandWithoutLookup(it, router.route(it), "navigate_to", "destination")
        }
        assertTrue(reachesHandler.isEmpty(), "these call replies would reach the handler from a place question: $reachesHandler")
    }
}
