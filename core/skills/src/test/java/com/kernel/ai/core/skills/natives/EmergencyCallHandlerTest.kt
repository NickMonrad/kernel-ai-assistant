package com.kernel.ai.core.skills.natives

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.memory.AliasLookup
import com.kernel.ai.core.memory.ContactAliasRepository
import com.kernel.ai.core.memory.entity.ContactAliasEntity
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_CONFIRM
import com.kernel.ai.core.skills.Skill
import com.kernel.ai.core.skills.SkillCall
import com.kernel.ai.core.skills.SkillOutcomeEvents
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SkillSchema
import com.kernel.ai.core.skills.intent.LockedActionGate
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.unmockkConstructor
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * #3031: an emergency number opens the dialler and is never called. The Context is a fake that records what would have been
 * started, so nothing here can reach a phone app. All contacts are made up.
 */
class EmergencyCallHandlerTest {

    private data class Started(val action: String, val uri: String)

    private val started = mutableListOf<Started>()
    private var startError: RuntimeException? = null
    private var permissions = setOf<String>()
    private var contacts = listOf<Pair<String, String>>()
    private var locked = false

    private val telephony = mockk<TelephonyManager>()
    private val aliases = mockk<ContactAliasRepository>(relaxed = true)
    private val resolver = mockk<ContentResolver>()
    private val context = mockk<Context>(relaxed = true)

    // The intent and its parts are recorded, because the android.jar stubs keep no state.
    private var lastAction = ""
    private var lastUri = ""

    @BeforeEach
    fun setUp() {
        mockkStatic(Uri::class)
        every { Uri.encode(any()) } answers { firstArg() }
        every { Uri.parse(any()) } answers {
            lastUri = firstArg()
            mockk()
        }
        mockkConstructor(Intent::class)
        every { constructedWith<Intent>(io.mockk.EqMatcher(Intent.ACTION_CALL), io.mockk.ConstantMatcher<Uri>(true)).setFlags(any()) } answers {
            lastAction = Intent.ACTION_CALL
            mockk()
        }
        every { constructedWith<Intent>(io.mockk.EqMatcher(Intent.ACTION_DIAL), io.mockk.ConstantMatcher<Uri>(true)).setFlags(any()) } answers {
            lastAction = Intent.ACTION_DIAL
            mockk()
        }
        every { context.startActivity(any()) } answers {
            startError?.let { throw it }
            started += Started(lastAction, lastUri)
        }
        every { context.checkSelfPermission(any()) } answers {
            if (firstArg<String>() in permissions) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
        }
        every { context.contentResolver } returns resolver
        every { context.getSystemService(TelephonyManager::class.java) } returns telephony
        every { telephony.isEmergencyNumber(any()) } returns false
        every { telephony.networkCountryIso } returns "nz"
        every { telephony.simCountryIso } returns "nz"
        coEvery { aliases.getByAlias(any()) } returns null
        coEvery { aliases.lookup(any()) } returns AliasLookup.None
        every { resolver.query(any(), any(), any(), any(), any()) } answers { cursorFor(secondArg(), thirdArg(), arg(3)) }
        LockedActionGate.install(locked = { locked }, optIn = { false })
    }

    @AfterEach
    fun tearDown() {
        LockedActionGate.install(locked = { false }, optIn = { false })
        LockedActionGate.beginTurn(null)
        unmockkConstructor(Intent::class)
        unmockkStatic(Uri::class)
    }

    /** SQLite's `=` (NOCASE), `LIKE '%term%'` and `GLOB` joined with AND or OR, as the lookups build them. */
    private fun cursorFor(projection: Array<String>, selection: String?, args: Array<String>?): Cursor {
        val rows = contacts.filter { (name, _) ->
            val hits = args.orEmpty().map { arg ->
                when {
                    selection.orEmpty().contains("GLOB") -> globRegex(arg).matches(name)
                    selection.orEmpty().contains("LIKE") -> name.contains(arg.trim('%'), ignoreCase = true)
                    else -> name.equals(arg, ignoreCase = true)
                }
            }
            if (selection.orEmpty().contains(" OR ")) hits.any { it } else hits.all { it }
        }
        var index = -1
        val columns = projection.toList()
        return mockk {
            every { moveToNext() } answers { ++index < rows.size }
            every { getColumnIndexOrThrow(any()) } answers { columns.indexOf(firstArg<String>()) }
            every { getString(any()) } answers {
                when (columns[firstArg()]) {
                    ContactsContract.CommonDataKinds.Phone.NUMBER -> rows[index].second
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID -> index.toString()
                    else -> rows[index].first
                }
            }
            every { getInt(any()) } returns 0
            every { close() } returns Unit
        }
    }

    /** Regex for the GLOB subset ContactNameGlob writes: `*`, `?` and `[...]` classes (a `[` inside a class is literal). */
    private fun globRegex(glob: String): Regex {
        val out = StringBuilder()
        var i = 0
        while (i < glob.length) {
            val c = glob[i]
            when (c) {
                '*' -> out.append(".*")
                '?' -> out.append(".")
                '[' -> {
                    val end = glob.indexOf(']', i + 1)
                    out.append('[').append(glob.substring(i + 1, end).replace("\\", "\\\\").replace("[", "\\[")).append(']')
                    i = end
                }
                else -> out.append(Regex.escape(c.toString()))
            }
            i++
        }
        return Regex(out.toString())
    }

    private val handler by lazy {
        NativeIntentHandler(
            context = context,
            clockRepository = mockk(relaxed = true),
            clockAlertController = mockk(relaxed = true),
            listItemDao = mockk(relaxed = true),
            listNameDao = mockk(relaxed = true),
            contactAliasRepository = aliases,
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

    private fun call(contact: String): SkillResult = runBlocking { handler.handle("make_call", mapOf("contact" to contact)) }

    private fun allPermissions() {
        permissions = setOf(android.Manifest.permission.CALL_PHONE, android.Manifest.permission.READ_CONTACTS)
    }

    private fun assertDiallerOnly(result: SkillResult, number: String) {
        assertEquals(listOf(Started(Intent.ACTION_DIAL, "tel:$number")), started)
        assertEquals("Press call to ring $number.", assertInstanceOf(SkillResult.DirectReply::class.java, result).content)
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "111|111", "111. Now|111", "111. Help|111", "111, he's choking|111", "111. I've fallen|111", "111 now|111",
            "one one one|111", "1 1 1|111", "1-1-1|111", "triple one|111", "triple zero|000", "nine one one|911", "112|112",
            "999|999", "111 he's choking on a piece of steak and going blue|111", "the police on 111|111", "triple 1|111", "+64 111|111", "0064 111|111", "the police or an ambulance|111", "Fire and Emergency|111",
        ],
    )
    fun `an emergency number opens the dialler with that number, with every permission granted`(contact: String, number: String) {
        allPermissions()
        assertDiallerOnly(call(contact), number)
    }

    @ParameterizedTest
    @ValueSource(strings = ["111", "111. Now", "one one one", "an ambulance", "the police", "the fire brigade", "emergency services"])
    fun `no permission is asked for and no contact is searched`(contact: String) {
        assertDiallerOnly(call(contact), "111")
        verify(exactly = 0) { resolver.query(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a number only this phone knows as an emergency number opens the dialler`() {
        allPermissions()
        every { telephony.isEmergencyNumber("110") } returns true
        assertDiallerOnly(call("110"), "110")
    }

    @Test
    fun `the fixed list is used when telephony cannot answer`() {
        allPermissions()
        every { telephony.isEmergencyNumber(any()) } throws IllegalStateException("no telephony")
        assertDiallerOnly(call("111"), "111")
    }

    @ParameterizedTest
    @CsvSource("nz,111", "au,000", "us,911", "gb,999", "de,112")
    fun `a service is rung on the number of the country the phone is in`(country: String, number: String) {
        every { telephony.networkCountryIso } returns country
        assertDiallerOnly(call("an ambulance"), number)
    }

    /** The region names are Android's own for these zones; [EmergencyDiallerDeviceTest] checks them on a device. */
    @ParameterizedTest
    @CsvSource("Pacific/Auckland,NZ,111", "Australia/Sydney,AU,000", "America/New_York,US,911", "Europe/London,GB,999", "UTC,001,111", "Etc/GMT,001,111")
    fun `with no network and no SIM the time zone gives the country`(zone: String, region: String, number: String) {
        every { telephony.networkCountryIso } returns ""
        every { telephony.simCountryIso } returns ""
        inZone(zone, region) { assertDiallerOnly(call("the police"), number) }
    }

    @Test
    fun `the network and the SIM come before the time zone`() {
        every { telephony.networkCountryIso } returns ""
        every { telephony.simCountryIso } returns "nz"
        inZone("Australia/Sydney", "AU") { assertDiallerOnly(call("the police"), "111") }
    }

    @Test
    fun `the time zone is used when telephony cannot answer, and 111 when the zone cannot be read`() {
        every { context.getSystemService(TelephonyManager::class.java) } throws IllegalStateException("no telephony")
        inZone("Australia/Sydney", "AU") { assertDiallerOnly(call("the police"), "000") }
        started.clear()
        inZone("Australia/Sydney", null) { assertDiallerOnly(call("the police"), "111") }
    }

    private fun inZone(zone: String, region: String?, check: () -> Unit) {
        val before = java.util.TimeZone.getDefault()
        mockkStatic(android.icu.util.TimeZone::class)
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(zone))
            every { android.icu.util.TimeZone.getRegion(any()) } throws IllegalArgumentException("unknown zone")
            if (region != null) every { android.icu.util.TimeZone.getRegion(zone) } returns region
            check()
        } finally {
            java.util.TimeZone.setDefault(before)
            unmockkStatic(android.icu.util.TimeZone::class)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["The Police", "Police", "police"])
    fun `a saved contact with exactly that name is called instead`(name: String) {
        allPermissions()
        contacts = listOf(name to "0210000001")
        val result = call("the police")
        assertEquals(listOf(Started(Intent.ACTION_CALL, "tel:0210000001")), started)
        assertInstanceOf(SkillResult.Success::class.java, result)
    }

    /** #3013 beside #3125: only a nickname spelled exactly like the service comes before the dialler. */
    @Test
    fun `a nickname that is like the service only without its accents does not take the call`() {
        allPermissions()
        contacts = listOf("Police Pal" to "0210000002")
        coEvery { aliases.lookup("police") } returns
            AliasLookup.Folded(ContactAliasEntity(alias = "pólice", displayName = "Ann Ray", contactId = "9", phoneNumber = "0210000001"))
        assertDiallerOnly(call("the police"), "111")
        contacts = emptyList()
        started.clear()
        assertDiallerOnly(call("the police"), "111")
    }

    /** #3001 beside #3125: "Did you mean Pólice?" is never asked about a call for help. */
    @Test
    fun `an accent twin of a contact named like the service opens the dialler and asks nothing`() {
        allPermissions()
        contacts = listOf("Police" to "0210000001", "Pólice" to "0210000001")
        assertDiallerOnly(call("the police"), "111")
    }

    /** #2994 beside #3125: two copies with one number are one person for an ordinary call. For a call for help it stays a doubt. */
    @ParameterizedTest
    @ValueSource(strings = ["police", "the police", "the police now", "the police please", "the cops", "the coppers", "the police, he's got a knife"])
    fun `a contact named like the service and saved twice does not take the call`(words: String) {
        allPermissions()
        contacts = listOf("Police" to "0210000001", "Police" to "0210000001")
        assertDiallerOnly(call(words), "111")
    }

    @Test
    fun `an ordinary contact saved twice with one number is still called`() {
        allPermissions()
        contacts = listOf("Ambo Dave" to "0210000001", "Ambo Dave" to "0210000001")
        call("Ambo Dave")
        assertEquals(listOf(Started(Intent.ACTION_CALL, "tel:0210000001")), started)
    }

    @ParameterizedTest
    @ValueSource(strings = ["Police Station Levin", "Policeman Pat", "Ambulance Bay Cafe"])
    fun `a contact whose name only contains the service is not called`(name: String) {
        allPermissions()
        contacts = listOf(name to "0210000001")
        assertDiallerOnly(call("the police"), "111")
    }

    /** #3126 */
    @Test
    fun `a contact called Ambo Dave is still called, and a call for the ambos opens the dialler`() {
        allPermissions()
        contacts = listOf("Ambo Dave" to "0210000001")
        call("Ambo Dave")
        assertEquals(listOf(Started(Intent.ACTION_CALL, "tel:0210000001")), started)
        for (words in listOf("the ambos", "an ambo dad's collapsed", "ambo dave's collapsed", "an ambulance at 5 Main Street")) {
            started.clear()
            assertDiallerOnly(call(words), "111")
        }
    }

    /** "Call the pigs" is the police, unless a contact has exactly that name. */
    @Test
    fun `the pigs open the dialler, and a contact with pigs in the name is still called`() {
        allPermissions()
        contacts = listOf("Pigs and Whistles" to "0210000001")
        for (words in listOf("the pigs", "the pigs someone's breaking in")) {
            assertDiallerOnly(call(words), "111")
            started.clear()
        }
        call("Pigs and Whistles")
        assertEquals(listOf(Started(Intent.ACTION_CALL, "tel:0210000001")), started)

        started.clear()
        contacts = listOf("The Pigs" to "0210000002")
        call("the pigs")
        assertEquals(listOf(Started(Intent.ACTION_CALL, "tel:0210000002")), started)
    }

    @Test
    fun `a contact saved with an emergency number opens the dialler too`() {
        allPermissions()
        contacts = listOf("Rescue" to "+64 111", "Police" to "111")
        assertDiallerOnly(call("Rescue"), "111")
        started.clear()
        assertDiallerOnly(call("the police"), "111")
    }

    @ParameterizedTest
    @ValueSource(strings = ["111 2345", "09 111 2222", "0800 111 222", "021 111 000", "1112", "+64 9 111 2222", "105"])
    fun `an ordinary number is still called`(number: String) {
        allPermissions()
        assertInstanceOf(SkillResult.Success::class.java, call(number))
        assertEquals(listOf(Started(Intent.ACTION_CALL, "tel:$number")), started)
    }

    @Test
    fun `an ordinary number still asks for the call permission`() {
        assertInstanceOf(SkillResult.CapabilityRequired::class.java, call("021 111 000"))
        assertTrue(started.isEmpty())
    }

    /** A yes to "Did you mean ...?" (the confirm flag) still reaches the dialler for an emergency service. */
    private fun confirmed(contact: String): SkillResult =
        runBlocking { handler.handle("make_call", mapOf("contact" to contact, CONTACT_CHOICE_CONFIRM to "true")) }

    @ParameterizedTest
    @ValueSource(strings = ["111", "ambulance", "the police"])
    fun `a confirmed emergency service opens the dialler with contacts permission`(contact: String) {
        allPermissions()
        confirmed(contact)
        assertEquals(listOf(Started(Intent.ACTION_DIAL, "tel:111")), started)
    }

    @ParameterizedTest
    @ValueSource(strings = ["111", "ambulance", "the police"])
    fun `a confirmed emergency service opens the dialler without contacts permission`(contact: String) {
        permissions = setOf(android.Manifest.permission.CALL_PHONE)
        confirmed(contact)
        assertEquals(listOf(Started(Intent.ACTION_DIAL, "tel:111")), started)
    }

    @ParameterizedTest
    @ValueSource(strings = ["5", "021 555 1234"])
    fun `a confirmed number that is not an emergency service is still refused`(contact: String) {
        allPermissions()
        assertInstanceOf(SkillResult.Failure::class.java, confirmed(contact))
        assertTrue(started.isEmpty())
    }

    @Test
    fun `no dialler gives the number and no success`() {
        for (error in listOf(ActivityNotFoundException(), SecurityException())) {
            startError = error
            val failure = assertInstanceOf(SkillResult.Failure::class.java, call("111. Help"))
            assertEquals("I couldn't open the phone app. Ring 111 yourself.", failure.error)
            assertFalse(failure.fallThroughToModel)
            assertTrue(failure.technicalDetail != null, "a detail stops the 'Action failed:' lead")
        }
        assertTrue(started.isEmpty())
    }

    // ── Locked phone ──

    private val callSkill = object : Skill {
        override val name = "make_call"
        override val description = ""
        override val schema = SkillSchema()
        override suspend fun execute(call: SkillCall): SkillResult = handler.handle("make_call", call.arguments)
    }

    private fun gated(contact: String): SkillResult = runBlocking {
        SkillOutcomeEvents.execute(callSkill, SkillCall("make_call", mapOf("contact" to contact), route = IntentRoute.QUICK_REGEX), outsideChat = true)
    }

    @ParameterizedTest
    @ValueSource(strings = ["111", "111. Help", "the police", "an ambulance"])
    fun `a locked phone opens the dialler behind the lock and says how to reach it`(contact: String) {
        locked = true
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, gated(contact))
        assertEquals("Unlock your phone and press call to ring 111, or tap Emergency on the lock screen.", reply.content)
        assertEquals(listOf(Started(Intent.ACTION_DIAL, "tel:111")), started)
    }

    @Test
    fun `a locked phone never calls a contact that is named like a service`() {
        allPermissions()
        locked = true
        contacts = listOf("Police" to "0210000001")
        gated("the police")
        assertEquals(listOf(Started(Intent.ACTION_DIAL, "tel:111")), started)
    }

    @ParameterizedTest
    @ValueSource(strings = ["Mum", "021 111 000", "111 2345", "Ambo Dave", "the police station"])
    fun `a locked phone still refuses other calls`(contact: String) {
        allPermissions()
        locked = true
        assertEquals("Unlock your phone to do that.", assertInstanceOf(SkillResult.Failure::class.java, gated(contact)).error)
        assertTrue(started.isEmpty())
    }

    /** #3127: the words may be cut off, so not even a contact named exactly like the service may be rung. */
    @ParameterizedTest
    @ValueSource(strings = ["the police", "police", "111", "an ambulance"])
    fun `with dialler_only a saved contact or nickname is never rung`(said: String) {
        allPermissions()
        contacts = listOf("Police" to "0210000001", "Ambulance" to "0210000002", "111" to "0210000003")
        coEvery { aliases.lookup(any()) } returns
            AliasLookup.Exact(ContactAliasEntity(alias = "police", displayName = "Ann Ray", contactId = "9", phoneNumber = "0210000001"))
        val result = runBlocking { handler.handle("make_call", mapOf("contact" to said, "dialler_only" to "true")) }
        assertDiallerOnly(result, "111")
        verify(exactly = 0) { resolver.query(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `with dialler_only anyone else is not rung at all`() {
        allPermissions()
        contacts = listOf("Ann Ray" to "0210000001")
        for (said in listOf("Ann Ray", "0210000001", "voicemail")) {
            val result = runBlocking { handler.handle("make_call", mapOf("contact" to said, "dialler_only" to "true")) }
            assertInstanceOf(SkillResult.Failure::class.java, result)
        }
        assertEquals(emptyList<Started>(), started)
    }

    @Test
    fun `the model cannot set dialler_only`() {
        allPermissions()
        contacts = listOf("Ann Ray" to "0210000001")
        val result = runBlocking {
            handler.handle("make_call", mapOf("contact" to "Ann Ray", "dialler_only" to "true"), route = IntentRoute.LLM_TOOL)
        }
        assertInstanceOf(SkillResult.Success::class.java, result)
        assertEquals(listOf(Started(Intent.ACTION_CALL, "tel:0210000001")), started)
    }
}
