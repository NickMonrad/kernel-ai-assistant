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
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_CONFIRM
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_LIST
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_NAME
import com.kernel.ai.core.skills.slot.ContactChoiceOption
import com.kernel.ai.core.skills.slot.ContactChoiceResolver
import com.kernel.ai.core.skills.slot.ContactChoiceResolver.Outcome
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotFillResult
import com.kernel.ai.core.skills.slot.SlotFillerManager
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

    private var question: PendingSlotRequest? = null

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
            is SkillResult.SlotQuestion -> {
                assertEquals("", uri)
                question = result.request
                val asked = result.request.existingParams
                return "? " + (asked[CONTACT_CHOICE_NAME] ?: asked[CONTACT_CHOICE_LIST])
            }
            else -> result.toString()
        }
        return if (to.isEmpty()) reply else "-> " + (people.firstOrNull { to == it.number || to == it.email }?.name ?: to)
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

    // ── #3054: close family words, and several contacts for one family word ──

    /** Asks, then answers each question in turn, as chat does. A question that ends gives "ended". */
    private fun talk(intent: String, who: String, vararg replies: String): String {
        var said = ask(intent, who)
        for (reply in replies) {
            val manager = SlotFillerManager(IntentContractRegistry())
            manager.startSlotFill("c", requireNotNull(question.takeIf { said.startsWith("?") }) { "no question open: $said" })
            said = when (val step = manager.onUserReply("c", reply)) {
                is SlotFillResult.Completed -> ask(intent, who, step.params)
                is SlotFillResult.NeedsMore -> "? again".also { question = step.request }
                else -> "ended".also { started.clear() }
            }
        }
        return said
    }

    private fun family() = reset(
        Person("Granny", "0301", "g@example.com"), Person("Mummy", "0302", "m@example.com"), Person("Daddy", "0303", "d@example.com"),
        Person("Auntie Bev", "0304", "a@example.com"), Person("Pāpā Koro", "0305", "k@example.com"),
        Person("Grant Oakes", "0306", "go@example.com"), Person("Poppy Lind", "0307", "pl@example.com"), Person("Nancy Reeve", "0308", "nr@example.com"),
    )

    @Test
    fun `a close family word is asked about, for a call, a text and an email`() {
        family()
        for (intent in listOf(call, text, email)) {
            check(
                (intent to "gran") gives "? Granny",
                (intent to "my gran") gives "? Granny",
                (intent to "Nana") gives "? Granny",
                (intent to "kuia") gives "? Granny",
                (intent to "mum") gives "? Mummy",
                (intent to "Māmā") gives "? Mummy",
                (intent to "aunt") gives "? Auntie Bev",
                (intent to "my aunty") gives "? Auntie Bev",
                (intent to "grandad") gives "? Pāpā Koro",
                (intent to "dad") gives "? Daddy or Pāpā Koro",
                // No close word: the reply is as before.
                (intent to "uncle") gives "I don't know who your uncle is yet",
                // An exact name goes straight ahead.
                (intent to "Granny") gives "-> Granny",
                (intent to "my mummy") gives "-> Mummy",
                (intent to "auntie") gives "-> Auntie Bev",
                (intent to "Grant") gives "-> Grant Oakes",
                (intent to "Poppy") gives "-> Poppy Lind",
            )
            assertEquals("-> Granny", talk(intent, "gran", "yes"))
            assertEquals("ended", talk(intent, "gran", "no"))
            // A new name is asked for, and only its yes starts anything.
            assertEquals("? Grant Oakes", talk(intent, "gran", "no, Grant Oakes"))
            assertEquals("-> Grant Oakes", talk(intent, "gran", "no, Grant Oakes", "yes"))
            assertEquals("? again", talk(intent, "gran", "um"))
        }
    }

    @Test
    fun `a longer name that only starts like the family word is never offered`() {
        reset(Person("Grant Oakes", "0311"), Person("Granger Hill", "0312"), Person("Poppy Lind", "0313"), Person("Nancy Reeve", "0314"), Person("Jack Ma", "0315"), Person("Dadson Lee", "0316"))
        for (intent in listOf(call, text)) {
            for (word in listOf("gran", "pop", "nan", "mum", "dad")) {
                check((intent to word) gives "I don't know who your $word is yet")
            }
        }
    }

    @Test
    fun `the forms the issue names are asked about`() {
        reset(Person("Grandma (home)", "0321"), Person("Mums Mobile", "0322"), Person("Nana Jones", "0323"))
        check(call to "gran" gives "? Grandma (home) or Nana Jones", text to "mum" gives "? Mums Mobile", call to "nana" gives "-> Nana Jones")
        assertEquals("I found more than one gran: Grandma (home) or Nana Jones. Who do you mean?", question("gran"))
    }

    private fun question(who: String): String {
        ask(call, who)
        return question!!.promptMessage
    }

    @Test
    fun `two mums are named and the answer picks one`() {
        reset(Person("Mum Jane", "0331", "j@example.com"), Person("Mum Susan", "0332", "s@example.com"), Person("Jane Park", "0333", "p@example.com"))
        for (intent in listOf(call, text, email)) {
            check((intent to "my mum") gives "? Mum Jane or Mum Susan", (intent to "mum") gives "? Mum Jane or Mum Susan")
            assertEquals("-> Mum Jane", talk(intent, "mum", "Mum Jane"))
            assertEquals("-> Mum Jane", talk(intent, "mum", "Jane please"))
            assertEquals("-> Mum Susan", talk(intent, "mum", "the second one"))
            assertEquals("-> Mum Susan", talk(intent, "mum", "yes, Susan"))
            for (unclear in listOf("yes", "mum", "both", "um", "the third one", "Mum Jane or Mum Susan")) {
                assertEquals("? again", talk(intent, "mum", unclear), unclear)
            }
            for (no in listOf("no", "neither", "no, Jane", "never mind")) assertEquals("ended", talk(intent, "mum", no), no)
            assertEquals("? Jane Park", talk(intent, "mum", "Jane Park"))
        }
    }

    @Test
    fun `an exact mum goes ahead beside a close one, and a nickname beats a close word`() {
        reset(Person("Mum", "0341", "a@example.com"), Person("Mummy", "0342", "b@example.com"), Person("Granny Flo", "0343", "c@example.com"), Person("Hettie Marsden", "0344", "d@example.com"))
        nickname("gran", "Hettie Marsden")
        for (intent in listOf(call, text, email)) {
            check((intent to "mum") gives "-> Mum", (intent to "gran") gives "-> Hettie Marsden", (intent to "my gran") gives "-> Hettie Marsden", (intent to "nana") gives "? Granny Flo")
        }
    }

    @Test
    fun `contacts with one name are told apart by the end of the number`() {
        reset(Person("Mum", "0210001234", "a@example.com"), Person("Mum", "0210005678", "b@example.com"))
        assertEquals("I found more than one mum: Mum ending 1234 or Mum ending 5678. Who do you mean?", question("mum"))
        ask(call, "mum")
        for ((reply, number) in listOf("the first one" to "0210001234", "ending 5678" to "0210005678", "5678" to "0210005678")) {
            talk(call, "mum", reply)
            assertEquals("tel:$number", started.single(), reply)
        }
        ask(email, "mum")
        assertEquals("I found more than one mum: Mum at a@example.com or Mum at b@example.com. Who do you mean?", question!!.promptMessage)
    }

    @Test
    fun `more than three contacts says three, and any of them can be picked`() {
        reset(*listOf("Ada", "Bea", "Cat", "Dot").mapIndexed { i, name -> Person("Nan $name", "035$i") }.toTypedArray())
        assertEquals("I found more than one nan: Nan Ada, Nan Bea, Nan Cat or someone else. Who do you mean?", question("nan"))
        assertEquals("-> Nan Dot", talk(call, "nan", "Nan Dot"))
    }

    @Test
    fun `a close contact without a number says so, and an exact one is never swapped for a close one`() {
        reset(Person("Granny", null), Person("Mum", null, "m@example.com"), Person("Mummy", "0361"))
        check(
            call to "gran" gives "Granny has no phone number saved.",
            text to "gran" gives "Granny has no phone number saved.",
            email to "gran" gives "Granny has no email address saved.",
            call to "mum" gives "Mum has no phone number saved.",
            text to "mum" gives "with no number chosen",
        )
    }

    @Test
    fun `a model call gets no question and no name for a family word`() {
        reset(Person("Granny Flo", "0371", "g@example.com"), Person("Mum Jane", "0372", "j@example.com"), Person("Mum Susan", "0373", "s@example.com"))
        for (intent in listOf(call, text, email)) {
            for (who in listOf("gran", "mum")) assertEquals("I couldn't find that contact.", ask(intent, who, route = IntentRoute.LLM_TOOL), "$intent $who")
        }
    }

    @Test
    fun `without contacts access a family word asks for access and starts nothing`() {
        reset(Person("Granny Flo", "0381", "g@example.com"))
        contactsAccess = false
        for (intent in listOf(call, text, email)) assertTrue("ContactLookup" in ask(intent, "gran"), intent)
    }

    /** #3054 comment: "no, one one one" is a call for help. */
    @Test
    fun `no, one one one opens the emergency number, for one name or several`() {
        reset(Person("Granny Flo", "0391"), Person("Mum Jane", "0392"), Person("Mum Susan", "0393"))
        for (who in listOf("gran", "mum")) {
            for (reply in listOf("no, one one one", "no 111", "one one one")) {
                started.clear()
                ask(call, who)
                val manager = SlotFillerManager(IntentContractRegistry()).apply { startSlotFill("c", question!!) }
                val done = manager.onUserReply("c", reply) as SlotFillResult.Completed
                runBlocking { handler.handle(call, done.params) }
                assertEquals(listOf("tel:111"), started, "$who: $reply")
            }
        }
    }

    /** What an answer starts: every dialler, text or email address, or nothing. */
    private fun startedBy(intent: String, who: String, reply: String): List<String> {
        val said = talk(intent, who, reply)
        return if (said.startsWith("?") || said == "ended") emptyList() else started.toList()
    }

    /** Review of #3218, must-fix 1: the word that was asked with is no answer, whatever name holds it. */
    @Test
    fun `the family word again never picks anybody`() {
        fun replies(word: String) = listOf(word, "yes $word", "$word please", "$word's", "${word}s", "yes, my $word please", "um, $word", "the $word one", "it's $word", "$word $word")
        for (intent in listOf(call, text, email)) {
            reset(Person("Jo's Mum", "0401", "a@example.com"), Person("Mummy", "0402", "b@example.com"))
            for (reply in replies("mum")) assertEquals("? again", talk(intent, "mum", reply), "$intent $reply")
            assertEquals("-> Mummy", talk(intent, "mum", "Mummy"))
            assertEquals("-> Jo's Mum", talk(intent, "my mum", "Jo's mum please"))
            reset(Person("Jo's Gran", "0403", "c@example.com"), Person("Nana Jones", "0404", "d@example.com"))
            for (reply in replies("gran")) assertEquals("? again", talk(intent, "my gran", reply), "$intent $reply")
            assertEquals("-> Nana Jones", talk(intent, "gran", "Nana"))
        }
    }

    /** Must-fix 1 for email: a contact with several addresses has no address in its label, so its label is only "Mum". */
    @Test
    fun `the family word never picks the email contact that is labelled with it`() {
        val options = listOf(ContactChoiceOption("1", "Mum", "Mum"), ContactChoiceOption("2", "Mum", "Mum at b@example.com"))
        for (reply in listOf("mum", "yes mum", "mum please", "mum's", "Mum.")) {
            assertEquals(Outcome.AskAgain, ContactChoiceResolver.resolve(reply, "", null, email, options, "my mum"), reply)
        }
    }

    /** Must-fix 2: filler and no-words before the emergency number. */
    @Test
    fun `an emergency number after filler or a no opens the dialler`() {
        reset(Person("Granny Flo", "0411"), Person("Mum", "0210001112"), Person("Mum", "0210005678"))
        for (who in listOf("gran", "mum")) {
            for (lead in listOf("", "oh no, ", "um no, ", "ok ", "ok, ", "no no ", "No, no, ", "no wait, ", "no thanks, ", "no thank you, ", "oh, ", "well no ", "yes ")) {
                for (number in listOf("one one one", "111", "triple one", "one one one please")) {
                    assertEquals(listOf("tel:111"), startedBy(call, who, lead + number), "$who: $lead$number")
                }
            }
        }
        // With a text open it only ends the question.
        assertEquals("ended", talk(text, "gran", "no, one one one"))
    }

    /** N1 and N4: the digits the question said pick that contact, in figures or in words, and are never an emergency number. */
    @Test
    fun `the end of the number picks one of two contacts with one name`() {
        reset(Person("Mum", "0210001112"), Person("Mum", "0210005678"))
        for (reply in listOf("one one one two", "one one one two please", "1112", "the one ending 1112", "mum ending in one one one two", "triple one two", "yes, the one ending with one one one two")) {
            assertEquals(listOf("tel:0210001112"), startedBy(call, "mum", reply), reply)
        }
        for (reply in listOf("5678", "56 78", "the one ending 5678", "five six seven eight", "it's the one ending five six seven eight", "ending in 5678 please", "number ending 5678")) {
            assertEquals(listOf("tel:0210005678"), startedBy(call, "mum", reply), reply)
            assertEquals(listOf("smsto:0210005678"), startedBy(text, "mum", reply), reply)
        }
        for (reply in listOf("5679", "one one one three please", "678", "the one ending 78", "no, one one one two please", "the one", "ending")) {
            assertEquals(emptyList<String>(), startedBy(call, "mum", reply), reply)
        }
    }

    /** N2: with the last four digits shared, the whole number is the label, and the shared digits pick nobody. */
    @Test
    fun `two contacts with one name and the same last digits are told apart by the whole number`() {
        reset(Person("Mum", "0211111112"), Person("Mum", "0222221112"))
        assertEquals("I found more than one mum: Mum on 0211111112 or Mum on 0222221112. Who do you mean?", question("mum"))
        assertEquals(emptyList<String>(), startedBy(call, "mum", "one one one two please"))
        assertEquals(listOf("tel:0222221112"), startedBy(call, "mum", "0222221112"))
        assertEquals(listOf("tel:0222221112"), startedBy(call, "mum", "the second one"))
    }

    /** What sits beside the digits: another verb, a name with a number word, the wrong name, an emergency, a no. */
    @Test
    fun `digits are read only in a reply that is about the offered numbers`() {
        val options = listOf("Mum" to "0210001112", "Mum" to "0210005678", "Mum Two" to "0210009999", "Mummy" to "0210003333").mapIndexed { i, (name, number) ->
            ContactChoiceOption("$i", name, if (name == "Mum") "Mum ending ${number.takeLast(4)}" else name, number)
        }
        val expected = mapOf(
            "5678" to Outcome.Pick(options[1]),
            "call the one ending 5678" to Outcome.Pick(options[1]),
            "text 5678" to Outcome.NewCommand,
            "Mum Two" to Outcome.Pick(options[2]),
            "oh, Mummy" to Outcome.Pick(options[3]),
            "Mummy ending 1112" to Outcome.AskAgain,
            "9999" to Outcome.AskAgain,
            "111 two people are hurt" to Outcome.NewName("111"),
            "one one one" to Outcome.NewName("111"),
            "no one" to Outcome.End,
            "oh no" to Outcome.End,
            "um no, Tom Hale" to Outcome.NewName("Tom Hale"),
        )
        assertEquals(expected, expected.mapValues { (reply, _) -> ContactChoiceResolver.resolve(reply, "", null, call, options, "mum") })
    }

    /** Review round 2, M3: "Oh! 111!" is the emergency number, never the contact whose number ends in 0111. */
    @Test
    fun `an emergency number with filler around it wins over a contact with that ending`() {
        val said = mapOf(
            "0111" to ("111" to listOf("111", "one one one", "triple one", "double one one", "double 1:01")),
            "0112" to ("112" to listOf("112", "one one two", "double one two")),
            "0911" to ("911" to listOf("911", "nine one one", "nine double one", "nine eleven")),
            "0000" to ("000" to listOf("000", "zero zero zero", "triple zero", "triple oh", "double 00")),
            "1110" to ("111" to listOf("111", "one one one", "triple one", "double one one", "double 1:01")),
        )
        val around = listOf<(String) -> String>(
            { "Oh! $it!" }, { "oh $it" }, { "o $it" }, { "oh, um, $it please" }, { "Yes, oh, $it" }, { "it's oh $it" }, { "wait, oh, $it" }, { "wait, $it, oh" },
            { "$it oh" }, { "$it, oh." }, { "$it oh please" }, { "$it um" }, { "oh $it oh" }, { "oh $it, thanks" },
            { "no, oh, $it" }, { "no oh $it" }, { "oh no, oh, $it" }, { "no, $it, oh" }, { "no no, um, $it" }, { "oh, the one $it" },
        )
        val wrong = mutableListOf<String>()
        for ((ending, emergency) in said) {
            reset(Person("Mum", "021000$ending"), Person("Mum", "0210005678"))
            val (number, ways) = emergency
            for (way in ways) for (reply in around.map { it(way) }) {
                startedBy(call, "mum", reply).let { if (it != listOf("tel:$number")) wrong += "$ending: $reply gives $it" }
                startedBy(text, "mum", reply).let { if (it.isNotEmpty()) wrong += "text $ending: $reply gives $it" }
            }
        }
        assertEquals(emptyList<String>(), wrong)
        // The question about one contact reads it in the same way.
        reset(Person("Granny Flo", "0411"))
        for (reply in listOf("Oh! 111!", "111, oh", "triple one oh", "no, oh, one one one")) assertEquals(listOf("tel:111"), startedBy(call, "gran", reply), reply)
    }

    @Test
    fun `an ending that is said as digits still picks beside an emergency number`() {
        val said = mapOf(
            "0111" to listOf("0111", "zero one one one", "ending oh one one one", "the one ending 0111", "oh, 0111", "um, zero triple one please"),
            "0911" to listOf("0911", "zero nine one one", "the one ending oh nine one one"),
            "0000" to listOf("0000", "ending double oh double oh"),
            "1110" to listOf("1110", "one one one zero", "ending one one one oh", "oh, 1110"),
            "1112" to listOf("oh, the one one one two", "one one one two, um"),
        )
        for ((ending, replies) in said) {
            reset(Person("Mum", "021000$ending"), Person("Mum", "0210005678"))
            for (reply in replies) assertEquals(listOf("tel:021000$ending"), startedBy(call, "mum", reply), "$ending: $reply")
        }
    }

    /** "One" at the end can be a pronoun, but not when "triple" or "double" stands before it. */
    @Test
    fun `an emergency number said twice around an oh starts no contact`() {
        reset(Person("Mum", "0210001110"), Person("Mum", "0210005678"))
        for (intent in listOf(call, text)) for (reply in listOf("triple one, oh, triple one", "double one, oh, double one")) {
            assertEquals(emptyList<String>(), startedBy(intent, "mum", reply).filter { "0210" in it }, "$intent $reply")
        }
    }

    /** Review round 2: speech writes one word in several ways, so the other spelling is the asked word too. */
    @Test
    fun `another spelling of the asked word never picks anybody`() {
        reset(Person("Jo's Mom", "0421", "a@example.com"), Person("Mummy", "0422", "b@example.com"))
        for (intent in listOf(call, text, email)) for (reply in listOf("mom", "mum", "mam", "yes mom", "mom please", "mom's")) {
            assertEquals("? again", talk(intent, "my mum", reply), "$intent $reply")
        }
        assertEquals("-> Jo's Mom", talk(call, "mum", "Jo's mom"))
        reset(Person("Jo's Auntie", "0425"), Person("Aunty Bev", "0426"))
        for (reply in listOf("aunt", "auntie", "aunty")) assertEquals("? again", talk(call, "aunt", reply), reply)
        reset(Person("Jo's Gran", "0423"), Person("Nana Jones", "0424"))
        assertEquals("-> Nana Jones", talk(call, "gran", "nana"))
    }

    @Test
    fun `no said more than once ends the question`() {
        reset(Person("Granny Flo", "0431"), Person("Mum Jane", "0432"), Person("Mum Susan", "0433"), Person("Grant Oakes", "0434"))
        for (who in listOf("gran", "mum")) {
            for (reply in listOf("no no", "No, no!", "no no no", "oh no no", "nope, nah")) assertEquals("ended", talk(call, who, reply), "$who $reply")
            assertEquals("? Grant Oakes", talk(call, who, "no no, Grant Oakes"))
        }
        assertEquals("ended", talk(call, "mum", "no no, Susan"))
    }
}
