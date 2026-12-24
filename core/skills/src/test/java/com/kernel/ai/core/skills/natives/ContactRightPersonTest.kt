package com.kernel.ai.core.skills.natives

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.ContactsContract
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.memory.ContactAliasRepository
import com.kernel.ai.core.memory.dao.ContactAliasDao
import com.kernel.ai.core.memory.entity.ContactAliasEntity
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_CONFIRM
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_NAME
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.unmockkConstructor
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Who a call, a text or an email goes to, through the whole handler. A name that isn't clear is asked about or refused: it never
 * reaches a different person. Each row says who gets it ("-> Name"), who is asked about ("? Name"), or part of the reply when nobody does.
 * The fake Contacts has contacts without a number or an address. All people are made up.
 */
class ContactRightPersonTest {

    private data class Person(val name: String, val number: String? = null, val email: String? = null)

    private class Aliases : ContactAliasDao {
        val rows = mutableListOf<ContactAliasEntity>()
        override fun getAllAliases(): Flow<List<ContactAliasEntity>> = flowOf(rows.toList())
        override suspend fun getByAlias(alias: String) = rows.firstOrNull { it.alias == alias }
        override suspend fun insert(alias: ContactAliasEntity) { rows += alias }
        override suspend fun delete(alias: String) { rows.removeAll { it.alias == alias } }
    }

    private var people = listOf<Person>()
    private var contactsAccess = true
    private val aliases = Aliases()
    private var lastUri = ""
    private val started = mutableListOf<String>()
    private val context = mockk<Context>(relaxed = true)
    private val resolver = mockk<ContentResolver>()
    private val handler by lazy {
        NativeIntentHandler(
            context = context,
            clockRepository = mockk(relaxed = true),
            clockAlertController = mockk(relaxed = true),
            listItemDao = mockk(relaxed = true),
            listNameDao = mockk(relaxed = true),
            contactAliasRepository = ContactAliasRepository(aliases),
            importantDateRepository = mockk(relaxed = true),
            calendarBirthdayLookup = mockk(relaxed = true),
            calendarEventStore = mockk(relaxed = true),
            memoryRepository = mockk(relaxed = true),
            embeddingEngine = mockk(relaxed = true),
            cookingConversionService = mockk(relaxed = true),
            currencyConversionService = mockk(relaxed = true),
            userProfileRepository = mockk(relaxed = true),
            noteDao = mockk(relaxed = true),
            noteSmartTitleUseCase = mockk(relaxed = true),
            listNotificationScheduler = mockk(relaxed = true),
        )
    }

    @BeforeEach
    fun setUp() {
        mockkStatic(Uri::class)
        every { Uri.encode(any()) } answers { firstArg() }
        every { Uri.parse(any()) } answers {
            lastUri = firstArg()
            mockk()
        }
        mockkConstructor(Intent::class)
        every { anyConstructed<Intent>().setFlags(any()) } returns mockk()
        every { anyConstructed<Intent>().setData(any()) } returns mockk()
        every { anyConstructed<Intent>().putExtra(any(), any<String>()) } returns mockk()
        every { context.startActivity(any()) } answers { started += lastUri }
        every { context.checkSelfPermission(any()) } answers {
            if (firstArg<String>() == android.Manifest.permission.READ_CONTACTS && !contactsAccess) PackageManager.PERMISSION_DENIED else PackageManager.PERMISSION_GRANTED
        }
        every { context.contentResolver } returns resolver
        every { resolver.query(any(), any(), any(), any(), any()) } answers {
            if (!contactsAccess) throw SecurityException("no access")
            rowsFor(secondArg<Array<String>>().toList(), thirdArg(), arg(3))
        }
    }

    @AfterEach
    fun tearDown() {
        unmockkConstructor(Intent::class)
        unmockkStatic(Uri::class)
    }

    private fun rowsFor(columns: List<String>, selection: String?, args: Array<String>?): Cursor {
        val rows = people.mapIndexed { i, p -> (i + 1).toString() to p }.filter { (id, p) ->
            val hits = args.orEmpty().map { if (selection!!.contains("GLOB")) glob(it).matches(p.name) else it == id }
            when {
                selection.orEmpty().contains(" OR ") -> hits.any { it }
                else -> hits.all { it }
            } && (ContactsContract.CommonDataKinds.Phone.NUMBER !in columns || columns.size != 6 || p.number != null) &&
                (columns.size != 5 || p.email != null)
        }
        var at = -1
        return mockk {
            every { moveToNext() } answers { ++at < rows.size }
            every { getColumnIndexOrThrow(any()) } answers { columns.indexOf(firstArg<String>()) }
            every { getString(any()) } answers {
                val (id, p) = rows[at]
                when {
                    columns.size == 1 -> p.name
                    firstArg<Int>() == 0 -> if (columns.size == 6) p.number else p.email
                    firstArg<Int>() == 1 -> p.name
                    else -> id
                }
            }
            every { getInt(any()) } returns 0
            every { close() } returns Unit
        }
    }

    private fun glob(pattern: String): Regex = Regex(
        Regex("""\[([^\]]*)\]|\*|[^*\[]+""").findAll(pattern).joinToString("") { m ->
            when {
                m.value == "*" -> ".*"
                m.value.startsWith("[") -> m.groupValues[1].map { Regex.escape(it.toString()) }.joinToString("|", "(?:", ")")
                else -> Regex.escape(m.value)
            }
        },
    )

    private fun nickname(alias: String, name: String, number: String? = null) {
        val id = people.indexOfFirst { it.name == name } + 1
        aliases.rows += ContactAliasEntity(alias, name, id.toString(), number ?: people[id - 1].number.orEmpty())
    }

    private fun ask(intent: String, who: String, extra: Map<String, String> = emptyMap(), route: IntentRoute = IntentRoute.OTHER): String {
        started.clear()
        val result = runBlocking {
            handler.handle(intent, mapOf("contact" to who, "message" to "late", "subject" to "lunch", "body" to "noon") + extra, route)
        }
        val uri = started.singleOrNull() ?: ""
        val to = uri.substringAfter(':', "").substringBefore('?')
        val reply = when (result) {
            is SkillResult.Success -> result.content
            is SkillResult.DirectReply -> result.content
            is SkillResult.Failure -> result.error
            is SkillResult.SlotQuestion -> return "? " + result.request.existingParams[CONTACT_CHOICE_NAME].also { assertEquals("", uri) }
            else -> result.toString()
        }
        return if (to.isEmpty()) reply else "-> " + people.first { to == it.number || to == it.email }.name
    }

    private fun check(vararg rows: Triple<String, String, String>) {
        val wrong = rows.mapNotNull { (intent, who, expected) ->
            count++
            val got = ask(intent, who)
            val ok = if (expected.startsWith("->") || expected.startsWith("?")) got == expected else expected in got && !got.startsWith("->") && !got.startsWith("?")
            "$intent $who: expected <$expected>, got <$got>".takeUnless { ok }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    private var count = 0
    private infix fun Pair<String, String>.gives(expected: String) = Triple(first, second, expected)
    private val call = "make_call"
    private val text = "send_sms"
    private val email = "send_email"

    @Test
    fun `sixty names reach the right person or nobody`() {
        nicknames()
        noNumber()
        noEmail()
        letters()
        assertTrue(count >= 60, "$count")
    }

    private fun reset(vararg list: Person) {
        people = list.toList()
        aliases.rows.clear()
    }

    /** A nickname points at one person and never falls through to another. */
    private fun nicknames() {
        reset(
            Person("Hettie Marsden", "0211"), Person("Mum Quilter", "0212", "mq@example.com"), Person("Hettie Marsden-Rowe", "0213", "hmr@example.com"),
            Person("Orla Finch", null, "of@example.com"), Person("Bossy Tate", "0215", "bt@example.com"), Person("Koko Wren", "0216", "kw@example.com"),
        )
        nickname("mum", "Hettie Marsden")
        nickname("boss", "Orla Finch")
        nickname("kōkō", "Hettie Marsden")
        nickname("birdie", "Bossy Tate")
        check(
            email to "mum" gives "Hettie Marsden has no email address saved.",
            email to "my mum" gives "Hettie Marsden has no email address saved.",
            email to "Mum" gives "Hettie Marsden has no email address saved.",
            call to "mum" gives "-> Hettie Marsden",
            text to "my mum" gives "-> Hettie Marsden",
            call to "Mum Quilter" gives "-> Mum Quilter",
            email to "Mum Quilter" gives "-> Mum Quilter",
            call to "the boss" gives "Orla Finch has no phone number saved.",
            text to "boss" gives "Orla Finch has no phone number saved.",
            email to "the boss" gives "-> Orla Finch",
            call to "kōkō" gives "-> Hettie Marsden",
            email to "kōkō" gives "Hettie Marsden has no email address saved.",
            // Only like the nickname, and another person has the name: asked.
            call to "koko" gives "? Koko Wren",
            email to "koko" gives "? Koko Wren",
            call to "birdie" gives "-> Bossy Tate",
            email to "birdie" gives "-> Bossy Tate",
        )
        // The model gets no name.
        assertEquals("That contact has no email address saved.", ask(email, "mum", route = IntentRoute.LLM_TOOL))
    }

    /** A contact without a number isn't in the phone table: the next name there is somebody else. */
    private fun noNumber() {
        reset(
            Person("Wes Tarbet", null, "wt@example.com"), Person("Wes Tarbet Lowrie", "0221", "wtl@example.com"),
            Person("Nan", null), Person("Nan Oakes", "0222"),
            Person("Ivo Brand", "0223"), Person("Ivo Castell", null),
            Person("Fern Daley", "0224"), Person("Fern Daley", null),
            Person("Rhys", "0225"), Person("Rhys Ember", null),
            Person("Tane Holt", null), Person("Tāne Holt", "0226"),
            Person("Lowen Pike", null),
        )
        check(
            call to "Wes Tarbet" gives "Wes Tarbet has no phone number saved.",
            text to "Wes Tarbet" gives "with no number chosen",
            email to "Wes Tarbet" gives "-> Wes Tarbet",
            call to "Tarbet Wes" gives "Wes Tarbet has no phone number saved.",
            call to "Wes Tarbet Lowrie" gives "-> Wes Tarbet Lowrie",
            text to "Wes Tarbet Lowrie" gives "-> Wes Tarbet Lowrie",
            call to "Wes" gives "? Wes Tarbet Lowrie",
            call to "nan" gives "Nan has no phone number saved.",
            call to "my nan" gives "Nan has no phone number saved.",
            text to "nan" gives "with no number chosen",
            call to "Nan Oakes" gives "-> Nan Oakes",
            // Two people fit the first name, and one has a number.
            call to "Ivo" gives "? Ivo Brand",
            text to "Ivo" gives "? Ivo Brand",
            call to "Ivo Brand" gives "-> Ivo Brand",
            // A copy without a number, and a longer name without one, take nothing from a clear name.
            call to "Fern Daley" gives "-> Fern Daley",
            text to "Fern" gives "-> Fern Daley",
            call to "Rhys" gives "-> Rhys",
            call to "Tane Holt" gives "? Tāne Holt",
            call to "Tāne Holt" gives "-> Tāne Holt",
            call to "Lowen Pike" gives "Lowen Pike has no phone number saved.",
        )
        assertEquals("Wes Tarbet has no phone number saved.", ask(call, "Wes Tarbet", mapOf(CONTACT_CHOICE_CONFIRM to "true")))
        assertEquals("That contact has no phone number saved.", ask(call, "Wes Tarbet", route = IntentRoute.LLM_TOOL))
    }

    /** Phone row K2: the contact with the spoken name and somebody else's nickname like it. */
    @Test
    fun `a contact with the spoken name and a nickname like it without the accent is asked about`() {
        reset(Person("Zoë Mossop", "0261", "zm@example.com"), Person("Hettie Marsden", "0262", "hm@example.com"))
        nickname("zoe", "Hettie Marsden")
        check(text to "Zoë" gives "? Zoë Mossop", call to "Zoë" gives "? Zoë Mossop", email to "Zoë" gives "? Zoë Mossop", text to "zoe" gives "-> Hettie Marsden")
    }

    /** What the router makes of [said], and who gets it. A question for the message is answered with "running late". */
    private fun say(said: String): String {
        val router = com.kernel.ai.core.skills.QuickIntentRouter()
        val intent = when (val route = router.route(said)) {
            is com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.RegexMatch -> route.intent
            is com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.NeedsSlot -> route.intent
            else -> return route::class.simpleName!!
        }
        return ask(intent.intentName, intent.params.getValue("contact"), intent.params - "contact")
    }

    /**
     * Phone row I2. A nickname needs no access to the contacts. In "text test friend running late" the router can't tell where a
     * two-word name ends, with or without access, so it leaves the sentence to the model (#2637).
     */
    @Test
    fun `without contacts access a two-word nickname gets its text once the router can see where the name ends`() {
        reset(Person("Test Persona", "0263"))
        nickname("test friend", "Test Persona")
        for (access in listOf(true, false)) {
            contactsAccess = access
            assertEquals("-> Test Persona", say("Text Test Friend running late"))
            assertEquals("-> Test Persona", say("Send a text to test friend"))
            assertEquals("-> Test Persona", say("Send a text to test friend saying running late"))
            assertEquals("FallThrough", say("Text test friend running late"))
        }
        // An unknown name is never guessed: the reply asks for access.
        assertTrue("ContactLookup" in say("Send a text to other friend saying running late"))
    }

    private fun noEmail() {
        reset(
            Person("Edda Crane", "0231"), Person("Edda Crane Moody", "0232", "ecm@example.com"),
            Person("Dad", "0233"), Person("Dad Purvis", "0234", "dp@example.com"),
            Person("Joss Kerr", "0235", "jk@example.com"), Person("Joss Lind", "0236"),
        )
        check(
            email to "Edda Crane" gives "with no address chosen",
            call to "Edda Crane" gives "-> Edda Crane",
            email to "Edda Crane Moody" gives "-> Edda Crane Moody",
            email to "dad" gives "with no address chosen",
            email to "my dad" gives "with no address chosen",
            call to "my dad" gives "-> Dad",
            email to "Joss" gives "? Joss Kerr",
            email to "Joss Kerr" gives "-> Joss Kerr",
        )
    }

    /** A letter that has no plain form is a letter of its own. Macrons and accents still don't matter. */
    private fun letters() {
        reset(
            Person("Særla", "0241", "s1@example.com"), Person("Łucja Brzoza", "0242"), Person("Đorđe Vuk", "0243"),
            Person("たなか", "0244", "t@example.com"), Person("さとう はな", "0245"), Person("Māia Rook", "0246"), Person("Bjørn", "0247"),
            Person("Анна Белова", "0248"), Person("がく", "0249"), Person("Kaʻimi Lono", "0250"), Person("Mina ❤️", "0251"), Person("김민준", "0252"),
        )
        check(
            call to "Sørla" gives "couldn't find",
            text to "Sørla" gives "couldn't find",
            email to "Sørla" gives "couldn't find",
            call to "Særla" gives "-> Særla",
            call to "særla" gives "-> Særla",
            call to "Ucja Brzoza" gives "couldn't find",
            call to "Łucja Brzoza" gives "-> Łucja Brzoza",
            call to "łucja" gives "-> Łucja Brzoza",
            call to "Đorđe" gives "-> Đorđe Vuk",
            call to "Øorøe" gives "couldn't find",
            call to "たなか" gives "-> たなか",
            call to "すずき" gives "couldn't find",
            email to "すずき" gives "couldn't find",
            call to "さとう" gives "-> さとう はな",
            call to "かく" gives "couldn't find",
            call to "がく" gives "-> がく",
            call to "Maia Rook" gives "-> Māia Rook",
            call to "Māia" gives "-> Māia Rook",
            call to "Bjørn" gives "-> Bjørn",
            call to "Bjærn" gives "couldn't find",
            call to "Анна" gives "-> Анна Белова",
            call to "Инна" gives "couldn't find",
            call to "Ka'imi Lono" gives "-> Kaʻimi Lono",
            call to "Mina" gives "-> Mina ❤️",
            call to "김민준" gives "-> 김민준",
            call to "김민수" gives "couldn't find",
        )
    }
}
