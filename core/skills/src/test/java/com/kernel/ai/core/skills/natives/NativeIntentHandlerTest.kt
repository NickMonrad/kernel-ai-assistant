package com.kernel.ai.core.skills.natives

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.app.NotificationManager
import android.app.SearchManager
import com.kernel.ai.core.permissions.CapabilityKey
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.database.Cursor
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.memory.AliasLookup
import com.kernel.ai.core.memory.ContactAliasRepository
import com.kernel.ai.core.memory.ImportantDateRepository
import com.kernel.ai.core.memory.clock.AlarmDraft
import com.kernel.ai.core.memory.clock.AlarmRepeatRule
import com.kernel.ai.core.memory.clock.ClockAlarm
import com.kernel.ai.core.memory.clock.ClockTimer
import com.kernel.ai.core.memory.clock.ClockRepository
import com.kernel.ai.core.memory.clock.SchedulingResult
import com.kernel.ai.core.memory.clock.SchedulingWarning
import com.kernel.ai.core.memory.clock.ClockStopwatch
import com.kernel.ai.core.memory.clock.StopwatchLap
import com.kernel.ai.core.memory.clock.StopwatchStatus
import com.kernel.ai.core.memory.dao.ListItemDao
import com.kernel.ai.core.memory.dao.NoteDao
import com.kernel.ai.core.memory.dao.ListNameDao
import com.kernel.ai.core.memory.lists.ListsDataChanged
import com.kernel.ai.core.memory.entity.ContactAliasEntity
import com.kernel.ai.core.memory.entity.ImportantDateEntity
import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.notification.ListNotificationScheduler
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.repository.ListMutationRepository
import com.kernel.ai.core.memory.repository.ListMutationBlockedException
import com.google.ai.edge.litertlm.ToolParam
import com.kernel.ai.core.memory.usecase.NoteSmartTitleUseCase
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
import com.kernel.ai.core.skills.SkillRegistry
import com.kernel.ai.core.skills.MealPlannerSkill
import com.kernel.ai.core.skills.RunIntentSkill
import com.kernel.ai.core.memory.profile.UserProfileYaml
import com.kernel.ai.core.skills.ContactLookupRecovery
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.SettingsAction
import com.kernel.ai.core.skills.SettingsDeepLink
import com.kernel.ai.core.skills.ToolPresentation
import com.kernel.ai.core.datetime.DateTimeDisplaySettings
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkConstructor
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import java.time.format.DateTimeFormatter

class NativeIntentHandlerTest {
    @BeforeEach
    fun installJvmDatePatterns() = JvmDatePatterns.install()

    @AfterEach
    fun restoreAndroidDatePatterns() = JvmDatePatterns.restore()

    private val context = mockk<Context>(relaxed = true)
    private val contentResolver = mockk<ContentResolver>(relaxed = true)
    private val contactAliasRepository = mockk<ContactAliasRepository>(relaxed = true)
    private val importantDateRepository = mockk<ImportantDateRepository>(relaxed = true)
    private val calendarBirthdayLookup = mockk<CalendarBirthdayLookup>(relaxed = true)
    private val calendarEventStore = mockk<CalendarEventStore>(relaxed = true)
    private val clockRepository = mockk<ClockRepository>(relaxed = true)
    private val clockAlertController = mockk<ClockAlertController>(relaxed = true)
    private val listItemDao = mockk<ListItemDao>(relaxed = true)
    private val noteDao = mockk<NoteDao>(relaxed = true)
    private val noteSmartTitleUseCase = mockk<NoteSmartTitleUseCase>(relaxed = true)
    private val listNameDao = mockk<ListNameDao>(relaxed = true)
    private val cookingConversionService = mockk<CookingConversionService>(relaxed = true)
    private val currencyConversionService = mockk<CurrencyConversionService>(relaxed = true)
    private val listNotificationScheduler = mockk<ListNotificationScheduler>(relaxed = true)
    private val handler = NativeIntentHandler(
        context = context,
        clockRepository = clockRepository,
        clockAlertController = clockAlertController,
        listItemDao = listItemDao,
        listNameDao = listNameDao,
        contactAliasRepository = contactAliasRepository,
        importantDateRepository = importantDateRepository,
        calendarBirthdayLookup = calendarBirthdayLookup,
        calendarEventStore = calendarEventStore,
        memoryRepository = mockk<MemoryRepository>(relaxed = true),
        embeddingEngine = mockk<EmbeddingEngine>(relaxed = true),
        cookingConversionService = cookingConversionService,
        currencyConversionService = currencyConversionService,
        userProfileRepository = mockk<UserProfileRepository>(relaxed = true),
        noteDao = noteDao,
        noteSmartTitleUseCase = noteSmartTitleUseCase,
        listNotificationScheduler = listNotificationScheduler,
    )

    private fun handleIntent(intentName: String, params: Map<String, String>): SkillResult =
        runBlocking { handler.handle(intentName, params) }
    private fun handleIntent(
        handler: NativeIntentHandler,
        intentName: String,
        params: Map<String, String>,
    ): SkillResult = runBlocking { handler.handle(intentName, params) }
    private fun storeQuestionParams(query: String): Map<String, String> {
        val route = com.kernel.ai.core.skills.QuickIntentRouter().route(query)
            as com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.RegexMatch
        assertEquals("get_list_items", route.intent.intentName)
        return route.intent.params
    }

    private fun activeTimer(id: String, label: String?, durationMs: Long): ClockTimer {
        val startedAtMillis = System.currentTimeMillis()
        return ClockTimer(
            id = id,
            triggerAtMillis = startedAtMillis + durationMs,
            label = label,
            createdAtMillis = startedAtMillis,
            durationMs = durationMs,
            startedAtMillis = startedAtMillis,
        )
    }

    private fun handlerWithListMutations(
        mutations: ListMutationRepository,
        clock: java.time.Clock = java.time.Clock.systemDefaultZone(),
    ) = NativeIntentHandler(
        context = context,
        clock = clock,
        clockRepository = clockRepository,
        clockAlertController = clockAlertController,
        listItemDao = listItemDao,
        listNameDao = listNameDao,
        contactAliasRepository = contactAliasRepository,
        importantDateRepository = importantDateRepository,
        calendarBirthdayLookup = calendarBirthdayLookup,
        calendarEventStore = calendarEventStore,
        memoryRepository = mockk<MemoryRepository>(relaxed = true),
        embeddingEngine = mockk<EmbeddingEngine>(relaxed = true),
        cookingConversionService = cookingConversionService,
        currencyConversionService = currencyConversionService,
        userProfileRepository = mockk<UserProfileRepository>(relaxed = true),
        noteDao = noteDao,
        noteSmartTitleUseCase = noteSmartTitleUseCase,
        listNotificationScheduler = listNotificationScheduler,
        listMutations = mutations,
    )

    private fun handlerWithUserName(userName: String?): NativeIntentHandler {
        val profileRepository = mockk<UserProfileRepository>(relaxed = true)
        coEvery { profileRepository.getName() } returns userName
        return NativeIntentHandler(
            context = context,
            clockRepository = clockRepository,
            clockAlertController = clockAlertController,
            listItemDao = listItemDao,
            listNameDao = listNameDao,
            contactAliasRepository = contactAliasRepository,
            importantDateRepository = importantDateRepository,
            calendarBirthdayLookup = calendarBirthdayLookup,
            calendarEventStore = calendarEventStore,
            memoryRepository = mockk<MemoryRepository>(relaxed = true),
            embeddingEngine = mockk<EmbeddingEngine>(relaxed = true),
            cookingConversionService = cookingConversionService,
            currencyConversionService = currencyConversionService,
            userProfileRepository = profileRepository,
            noteDao = noteDao,
            noteSmartTitleUseCase = noteSmartTitleUseCase,
            listNotificationScheduler = listNotificationScheduler,
        )
    }

    private fun stubInMemoryImportantDates(): MutableMap<String, ImportantDateEntity> {
        val dates = linkedMapOf<String, ImportantDateEntity>()
        coEvery { importantDateRepository.save(any(), any(), any(), any()) } answers {
            val label = firstArg<String>()
            val month = secondArg<Int>()
            val day = thirdArg<Int>()
            val year = invocation.args[3] as Int?
            dates[ImportantDateRepository.normalizeLabel(label)] = ImportantDateEntity(
                label = label,
                normalizedLabel = ImportantDateRepository.normalizeLabel(label),
                month = month,
                day = day,
                year = year,
            )
        }
        coEvery { importantDateRepository.findByLabel(any()) } answers {
            dates[ImportantDateRepository.normalizeLabel(firstArg())]
        }
        coEvery { importantDateRepository.getAll() } answers { dates.values.toList() }
        coEvery { importantDateRepository.deleteByLabel(any()) } answers {
            if (dates.remove(ImportantDateRepository.normalizeLabel(firstArg())) != null) 1 else 0
        }
        return dates
    }

    @BeforeEach
    fun setUp() {
        // #2689: a relaxed mock would hand back a non-null entity; default to "no exact repository row".
        coEvery { importantDateRepository.findByLabel(any()) } returns null
        mockkStatic(Log::class)
        mockkStatic(Uri::class)
        mockkStatic(SystemClock::class)
        every { Uri.encode(any()) } answers {
            java.net.URLEncoder.encode(firstArg<String>(), java.nio.charset.StandardCharsets.UTF_8)
                .replace("+", "%20")
        }
        every { Uri.parse(any()) } answers {
            val raw = firstArg<String>()
            mockk<Uri>(relaxed = true).also { uri ->
                every { uri.toString() } returns raw
            }
        }
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any()) } returns 0
        every { Log.e(any<String>(), any<String>(), any()) } returns 0
        every { context.contentResolver } returns contentResolver
        coEvery { listNameDao.getByName(any()) } returns null
        coEvery { listNameDao.getByNameIgnoreCase(any()) } returns null
        coEvery { listNameDao.getByNameAnyLifecycleIgnoreCase(any()) } returns null
        coEvery { listNameDao.getByNameAnyLifecycle(any()) } returns null
        every { context.startActivity(any()) } just Runs
        every { SystemClock.elapsedRealtime() } returns 12_000L

        every { clockRepository.observeStopwatch() } returns flowOf(
            ClockStopwatch(
                id = "primary",
                status = StopwatchStatus.IDLE,
                accumulatedElapsedMs = 0L,
                updatedAtMillis = 0L,
            ),
        )

    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(SystemClock::class)
        unmockkStatic(Uri::class)
        unmockkStatic(Log::class)
    }

    @Test
    fun `create_note schedules title generation for untitled native notes`() {
        coEvery { noteDao.getMaxActiveDisplayOrder() } returns 0.0
        coEvery { noteDao.insertNote(any()) } returns NOTE_ID

        val result = handleIntent("create_note", mapOf("content" to NOTE_CONTENT))

        assertEquals(SkillResult.DirectReply("Note saved."), result)
        coVerify(exactly = 1) {
            noteDao.insertNote(match { it.title == null && it.content == NOTE_CONTENT })
        }
        verify(exactly = 1) { noteSmartTitleUseCase.schedule(NOTE_ID) }
    }

    @Test
    fun `create_note preserves explicit native title without scheduling generation`() {
        coEvery { noteDao.getMaxActiveDisplayOrder() } returns 0.0
        coEvery { noteDao.insertNote(any()) } returns EXPLICIT_TITLE_NOTE_ID

        val result = handleIntent(
            "create_note",
            mapOf("content" to NOTE_CONTENT, "title" to EXPLICIT_TITLE),
        )

        assertEquals(SkillResult.DirectReply("Note saved."), result)
        coVerify(exactly = 1) {
            noteDao.insertNote(match { it.title == EXPLICIT_TITLE && it.content == NOTE_CONTENT })
        }
        verify(exactly = 0) { noteSmartTitleUseCase.schedule(any()) }
    }

    private companion object {
        const val NOTE_ID = 1638L
        const val EXPLICIT_TITLE_NOTE_ID = 1639L
        const val NOTE_CONTENT = "Remember the garden renovation measurements"
        const val EXPLICIT_TITLE = "Garden Renovation"
    }

    @Test
    fun `get_list alias normalizes to get_list_items`() {
        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "normalizeIntentName",
            String::class.java,
        ).apply { isAccessible = true }

        val normalized = method.invoke(handler, "get_list") as String

        assertEquals("get_list_items", normalized)
    }

    @Test
    fun `resolveTime recovers flattened thirty format`() {
        val resolved = resolveTime("36:00")

        assertNotNull(resolved)
        assertEquals(LocalTime.of(6, 30), resolved)
    }

    @Test
    fun `resolveTime preserves valid dotted meridiem times`() {
        val resolved = resolveTime("10:00 a.m.")

        assertNotNull(resolved)
        assertEquals(LocalTime.of(10, 0), resolved)
    }

    @Test
    fun `resolveTime reads p m with no final dot, any case, as pm (#2536)`() {
        assertEquals(LocalTime.of(15, 0), resolveTime("3 p.m"))
        assertEquals(LocalTime.of(15, 0), resolveTime("3 P.M"))
        assertEquals(LocalTime.of(15, 0), resolveTime("3 p.m."))
        assertEquals(LocalTime.of(3, 0), resolveTime("3 a.m"))
    }

    @Test
    fun `dotted clock times with a meridiem resolve end to end from the calendar router (#2536)`() {
        val router = com.kernel.ai.core.skills.QuickIntentRouter(
            clock = { java.time.LocalDateTime.of(2026, 12, 11, 14, 0) },
        )
        for (phrase in listOf("7.30 p.m.", "7.30 p.m", "7.30pm", "7.30 PM")) {
            val intent = (router.route("add dentist at $phrase tomorrow to my calendar") as
                com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.RegexMatch).intent
            val time = intent.params["time"]
            assertNotNull(time, "time for '$phrase'")
            assertEquals(LocalTime.of(19, 30), resolveTime(time!!), "resolve '$phrase'")
        }
    }

    @Test
    fun `a p m time from the calendar extractor resolves end to end (#2536)`() {
        val router = com.kernel.ai.core.skills.QuickIntentRouter(
            clock = { java.time.LocalDateTime.of(2026, 12, 11, 14, 0) },
        )
        val intent = (router.route("add dentist on June 5 at 3 p.m to my calendar") as
            com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.RegexMatch).intent
        val time = intent.params["time"]
        assertNotNull(time)
        assertEquals(LocalTime.of(15, 0), resolveTime(time!!))
    }

    @Test
    fun `resolveTime recovers split minute voice transcript format`() {
        val resolved = resolveTime("8:6:30 p.m.")

        assertNotNull(resolved)
        assertEquals(LocalTime.of(20, 36), resolved)
    }

    @Test
    fun `resolveCalendarSchedule extracts dotted meridiem time from date slot reply`() {
        val resolved = resolveCalendarSchedule("Sunday at 3:00 p.m.", null, java.time.Clock.systemDefaultZone())!!

        assertEquals(LocalDate.now().with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.SUNDAY)), resolved.first)
        assertEquals("3:00 p.m.", resolved.second)
    }

    @Test
    fun `resolveTime recovers flattened seven oclock format`() {
        val resolved = resolveTime("70:00")

        assertNotNull(resolved)
        assertEquals(LocalTime.of(7, 0), resolved)
    }

    @Test
    fun `resolveTime parses bare lowercase am meridiem from slot reply`() {
        assertEquals(LocalTime.of(9, 0), resolveTime("9am"))
        assertEquals(LocalTime.of(21, 0), resolveTime("9pm"))
        assertEquals(LocalTime.of(0, 0), resolveTime("12am"))
        assertEquals(LocalTime.of(12, 0), resolveTime("12pm"))
        assertEquals(LocalTime.of(9, 0), resolveTime("9 am"))
    }

    @Test
    fun `resolveTime rejects invalid bare meridiem hours`() {
        assertNull(resolveTime("13pm"))
        assertNull(resolveTime("0am"))
    }

    @ParameterizedTest
    @CsvSource(
        "9:30am, 09:30",
        "9:30 am, 09:30",
        "9:30AM, 09:30",
        "9:30Am, 09:30",
        "9.30am, 09:30",
        "9.30 am, 09:30",
        "9.30, 09:30",
        "930am, 09:30",
        "930 am, 09:30",
        "9:30 pm, 21:30",
        "9:30pm, 21:30",
        "9.30 pm, 21:30",
        "930 pm, 21:30",
        "10:15p.m., 22:15",
    )
    fun `resolveTime parses a half-past time typed without a space or with a dot`(input: String, expected: String) {
        assertEquals(expected, resolveTime(input)?.toString())
    }

    @ParameterizedTest
    @CsvSource(
        "18:00, 18:00",
        "9:00, 09:00",
        "9:5, 09:05",
        "09:0, 09:00",
        "18:0000, 18:00",
        "18:00:00, 18:00",
        "6:30 PM, 18:30",
        "6:30PM, 18:30",
        "6:30 p.m., 18:30",
        "10:00 a.m., 10:00",
        "9am, 09:00",
        "9 am, 09:00",
        "9 pm, 21:00",
        "5pm, 17:00",
        "12am, 00:00",
        "12pm, 12:00",
        "630am, 06:30",
        "630, 06:30",
        "0630, 06:30",
        "1245pm, 12:45",
        "36:00, 06:30",
        "70:00, 07:00",
        "8:6:30 p.m., 20:36",
    )
    fun `resolveTime still parses every time form it parsed before`(input: String, expected: String) {
        assertEquals(expected, resolveTime(input)?.toString())
    }

    @ParameterizedTest
    @ValueSource(strings = ["13pm", "0am", "13:00am", "Tell me a joke", "banana", "what's the weather"])
    fun `resolveTime rejects input it cannot read`(input: String) {
        assertNull(resolveTime(input))
    }

    @Test
    fun `resolveTime recovers flattened three oclock format`() {
        val resolved = resolveTime("30:00")

        assertNotNull(resolved)
        assertEquals(LocalTime.of(3, 0), resolved)
    }

    @Test
    fun `resolveTime recovers flattened oclock format`() {
        val resolved = resolveTime("80:00")

        assertNotNull(resolved)
        assertEquals(LocalTime.of(8, 0), resolved)
    }

    @Test
    fun `get_time resolves world clock city queries`() {
        val result = handleIntent("get_time", mapOf("query_type" to "time", "location" to "London"))

        assertTrue(result is SkillResult.DirectReply)
        assertTrue((result as SkillResult.DirectReply).content.contains("In London"))
    }

    @Test
    fun `get_time reports unknown world clock locations truthfully`() {
        val result = handleIntent("get_time", mapOf("query_type" to "time", "location" to "Middle Earth"))

        assertTrue(result is SkillResult.Failure)
        assertTrue((result as SkillResult.Failure).error.contains("couldn't find a timezone", ignoreCase = true))
    }

    @Test
    fun `get_time returns tomorrow weekday when relative day is requested`() {
        val result = handleIntent("get_time", mapOf("query_type" to "day_of_week", "relative_day" to "tomorrow"))
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        val expectedDay = LocalDate.now().plusDays(1).format(DateTimeFormatter.ofPattern("EEEE"))
        assertEquals("Tomorrow is $expectedDay", reply.content)
    }

    @Test
    fun `get_time returns tomorrow date when relative day date query is requested`() {
        val result = handleIntent("get_time", mapOf("query_type" to "date", "relative_day" to "tomorrow"))
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        val expectedDate = JandalDateTimeFormat.formatDateWithWeekday(LocalDate.now().plusDays(1), DateTimeDisplaySettings.current())
        assertEquals("Tomorrow is $expectedDate", reply.content)
    }

    @Test
    fun `get_time returns yesterday weekday when relative day is requested`() {
        val result = handleIntent("get_time", mapOf("query_type" to "day_of_week", "relative_day" to "yesterday"))
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        val expectedDay = LocalDate.now().minusDays(1).format(DateTimeFormatter.ofPattern("EEEE"))
        assertEquals("Yesterday was $expectedDay", reply.content)
    }

    @Test
    fun `get_time returns yesterday date when relative day date query is requested`() {
        val result = handleIntent("get_time", mapOf("query_type" to "date", "relative_day" to "yesterday"))
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        val expectedDate = JandalDateTimeFormat.formatDateWithWeekday(LocalDate.now().minusDays(1), DateTimeDisplaySettings.current())
        assertEquals("Yesterday was $expectedDate", reply.content)
    }

    @Test
    fun `get_time returns future offset date when offset days are requested`() {
        val result = handleIntent("get_time", mapOf("query_type" to "date", "offset_days" to "2"))
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        val expectedDate = JandalDateTimeFormat.formatDateWithWeekday(LocalDate.now().plusDays(2), DateTimeDisplaySettings.current())
        assertEquals("In 2 days, it will be $expectedDate", reply.content)
    }

    @Test
    fun `get_time returns past offset date when offset days are requested`() {
        val result = handleIntent("get_time", mapOf("query_type" to "date", "offset_days" to "-2"))
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        val expectedDate = JandalDateTimeFormat.formatDateWithWeekday(LocalDate.now().minusDays(2), DateTimeDisplaySettings.current())
        assertEquals("2 days ago was $expectedDate", reply.content)
    }

    @Test
    fun `get_time uses singular day wording for future offset one`() {
        val result = handleIntent("get_time", mapOf("query_type" to "date", "offset_days" to "1"))
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        val expectedDate = JandalDateTimeFormat.formatDateWithWeekday(LocalDate.now().plusDays(1), DateTimeDisplaySettings.current())
        assertEquals("In 1 day, it will be $expectedDate", reply.content)
    }

    @Test
    fun `get_time uses singular day wording for past offset one`() {
        val result = handleIntent("get_time", mapOf("query_type" to "date", "offset_days" to "-1"))
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        val expectedDate = JandalDateTimeFormat.formatDateWithWeekday(LocalDate.now().minusDays(1), DateTimeDisplaySettings.current())
        assertEquals("1 day ago was $expectedDate", reply.content)
    }

    @Test
    fun `get_time world clock future offset avoids duplicated in phrasing`() {
        val result = handleIntent("get_time", mapOf("query_type" to "date", "location" to "London", "offset_days" to "2"))
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        val expectedDate = JandalDateTimeFormat.formatDateWithWeekday(
            java.time.Instant.ofEpochMilli(System.currentTimeMillis())
                .atZone(java.time.ZoneId.of("Europe/London"))
                .plusDays(2)
                .toLocalDate(),
            DateTimeDisplaySettings.current(),
        )
        assertEquals("In London, 2 days from now will be $expectedDate", reply.content)
    }

    @Test
    fun `save_memory asks for clarification instead of saving short recipe labels`() {
        val result = handleIntent("save_memory", mapOf("content" to "the pancakes recipe"))
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        assertEquals(
            "Do you want me to remember the full recipe, or a specific fact about it?",
            reply.content,
        )
    }

    @Test
    fun `make_call resolves direct contact names with punctuation-insensitive matching`() {
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                any(),
                any(),
                any(),
                null,
            )
        } returns phoneCursor(
            PhoneRow(
                contactId = "7",
                displayName = "Mary-Jane Watson",
                phoneNumber = "021111222",
            )
        )
        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "resolveContactNumber",
            String::class.java,
        ).apply { isAccessible = true }

        val resolved = method.invoke(handler, "Mary Jane Watson") as String?

        assertEquals("021111222", resolved)
    }

    @Test
    fun `make_call resolves a single contact even when they have multiple numbers`() {
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                any(),
                any(),
                any(),
                null,
            )
        } returns phoneCursor(
            PhoneRow(
                contactId = "42",
                displayName = "Alice Smith",
                phoneNumber = "020000000",
                isPrimary = false,
                isSuperPrimary = false,
                phoneType = ContactsContract.CommonDataKinds.Phone.TYPE_HOME,
            ),
            PhoneRow(
                contactId = "42",
                displayName = "Alice Smith",
                phoneNumber = "021999888",
                isPrimary = true,
                isSuperPrimary = true,
                phoneType = ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
            ),
        )
        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "resolveContactNumber",
            String::class.java,
        ).apply { isAccessible = true }

        val resolved = method.invoke(handler, "Alice Smith") as String?

        assertEquals("021999888", resolved)
    }

    @Test
    fun `make_call resolves conservative fuzzy surname matches`() {
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                any(),
                any(),
                any(),
                null,
            )
        } answers {
            phoneCursor(
                PhoneRow(
                    contactId = "77",
                    displayName = "Michael Sofoclis",
                    phoneNumber = "0271234567",
                ),
            )
        }
        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "resolveContactNumber",
            String::class.java,
        ).apply { isAccessible = true }

        val resolved = method.invoke(handler, "Michael Sophocles") as String?

        assertEquals("0271234567", resolved)
    }

    @Test
    fun `formatSpokenDuration uses full words for timer speech`() {
        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "formatSpokenDuration",
            Long::class.javaPrimitiveType,
        ).apply { isAccessible = true }

        val resolved = method.invoke(handler, 293L) as String

        assertEquals("4 minutes 53 seconds", resolved)
    }

    @Test
    fun `normalizeMediaAppQuery drops generic filler requests`() {
        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "normalizeMediaAppQuery",
            String::class.java,
        ).apply { isAccessible = true }

        val generic = method.invoke(handler, "music") as String?
        val meaningful = method.invoke(handler, "Daft Punk") as String?

        assertEquals(null, generic)
        assertEquals("Daft Punk", meaningful)
    }

    @Test
    fun `send email fails fast when contact is missing`() {
        val result = handleIntent("send_email", mapOf(
            "subject" to "Hello",
            "body" to "World",
        ))

        assertEquals(
            SkillResult.modelHint("send_email", "No contact specified"),
            result,
        )
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `make_call named contact requires contacts permission when denied`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_DENIED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None

        val result = handleIntent("make_call", mapOf("contact" to "Susan Monrad"))

        val required = assertCapabilityRequired(result, CapabilityKey.ContactLookup, "make_call")
        assertEquals(mapOf("contact" to "Susan Monrad"), required.contextParams)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `make_call My wife with no saved nickname gives the relationship help and never dials`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        every { context.checkSelfPermission(android.Manifest.permission.CALL_PHONE) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every { contentResolver.query(any(), any(), any(), any(), any()) } returns null

        val result = handleIntent("make_call", mapOf("contact" to "My wife"))

        val failure = result as SkillResult.Failure
        assertEquals("I don't know who your wife is yet. Add them in Tools, People and Contacts.", failure.error)
        assertEquals("Unresolved contact: make_call", failure.technicalDetail)
        assertEquals(ContactLookupRecovery.PEOPLE_DESTINATION, failure.actions.first().deepLink.destination)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `make_call unresolved contact returns recovery actions and never dials`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every { contentResolver.query(any(), any(), any(), any(), any()) } returns null

        val result = handleIntent("make_call", mapOf("contact" to "Zephyrine Test"))

        val failure = result as SkillResult.Failure
        assertEquals("make_call", failure.skillName)
        assertEquals(
            "I couldn't find Zephyrine Test in your contacts. Add them in Tools, People and Contacts.",
            failure.error,
        )
        assertEquals("Unresolved contact: make_call", failure.technicalDetail)
        assertEquals(ContactLookupRecovery.PEOPLE_DESTINATION, failure.actions.first().deepLink.destination)
        assertEquals("true", failure.actions.first().deepLink.args[ContactLookupRecovery.ARG_CALL])
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `unresolved contact suggestion query runs off the caller thread`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        val suggestionThreads = mutableListOf<Thread>()
        // CONTACTS URI is null in JVM tests, so identify the suggestion query by its projection.
        every { contentResolver.query(any(), any(), any(), any(), any()) } answers {
            val projection = secondArg<Array<out String>?>()
            if (projection?.contentEquals(arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)) == true) {
                suggestionThreads += Thread.currentThread()
            }
            null
        }
        val callerThread = Thread.currentThread()

        handleIntent("make_call", mapOf("contact" to "Zephyrine Test"))

        assertTrue(suggestionThreads.isNotEmpty())
        assertTrue(suggestionThreads.all { it !== callerThread }, "caller=${callerThread.name} query=${suggestionThreads.map { it.name }}")
    }

    @Test
    fun `make_call literal phone number does not require contacts permission`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_DENIED
        every { context.checkSelfPermission(android.Manifest.permission.CALL_PHONE) } returns
            PackageManager.PERMISSION_GRANTED

        val result = handleIntent("make_call", mapOf("contact" to "+64123456789"))

        assertEquals(SkillResult.Success("Calling +64123456789"), result)
        verify(exactly = 0) { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) }
    }

    @Test
    fun `send_sms named contact requires contacts permission when denied`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_DENIED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None

        val result = handleIntent(
            "send_sms",
            mapOf("contact" to "Susan Monrad", "message" to "On my way"),
        )

        val required = assertCapabilityRequired(result, CapabilityKey.ContactLookup, "send_sms")
        assertEquals(mapOf("contact" to "Susan Monrad"), required.contextParams)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `send_sms and make_call resolve a saved nickname with contacts permission denied`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_DENIED
        every { context.checkSelfPermission(android.Manifest.permission.CALL_PHONE) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup("wife") } returns AliasLookup.Exact(ContactAliasEntity(
            alias = "wife",
            displayName = "Alice Smith",
            contactId = "42",
            phoneNumber = "021111222",
        ))

        for (name in listOf("my wife", "My wife", "wife")) {
            val sms = handleIntent("send_sms", mapOf("contact" to name, "message" to "hi"))
            assertInstanceOf(SkillResult.Success::class.java, sms, "send_sms $name")

            val call = handleIntent("make_call", mapOf("contact" to name))
            assertInstanceOf(SkillResult.Success::class.java, call, "make_call $name")
        }

        verify(exactly = 6) { context.startActivity(any()) }
        verify(exactly = 0) { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) }
    }

    @Test
    fun `send_sms and make_call still require contacts permission for an unknown name`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_DENIED
        every { context.checkSelfPermission(android.Manifest.permission.CALL_PHONE) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None

        val sms = handleIntent("send_sms", mapOf("contact" to "my wife", "message" to "hi"))
        assertCapabilityRequired(sms, CapabilityKey.ContactLookup, "send_sms")

        val call = handleIntent("make_call", mapOf("contact" to "my wife"))
        assertCapabilityRequired(call, CapabilityKey.ContactLookup, "make_call")

        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `send_sms literal phone number does not require contacts permission`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_DENIED

        val result = handleIntent(
            "send_sms",
            mapOf("contact" to "+64123456789", "message" to "On my way"),
        )

        assertEquals(SkillResult.Success("SMS composer opened for +64123456789."), result)
        verify(exactly = 0) { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) }
    }

    @Test
    fun `send_email unresolved contact returns recovery actions and opens no composer`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every { contentResolver.query(any(), any(), any(), any(), any()) } returns null

        val failure = handleIntent(
            "send_email",
            mapOf("contact" to "Zephyrine Test", "subject" to "Hello", "body" to "World"),
        ) as SkillResult.Failure

        assertEquals("send_email", failure.skillName)
        assertEquals(
            "I couldn't find Zephyrine Test in your contacts. Add them in Tools, People and Contacts.",
            failure.error,
        )
        assertTrue(failure.actions.isNotEmpty())
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `send_email found contact opens the composer to their address`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every { contentResolver.query(any(), any(), any(), any(), any()) } returns emailCursor(
            EmailRow(address = "mary@example.com", displayName = "Mary Jane Watson", contactId = "7", isPrimary = true),
        )

        val result = handleIntent(
            "send_email",
            mapOf("contact" to "Mary Jane Watson", "subject" to "Hello", "body" to "World"),
        )

        assertEquals(SkillResult.Success("Your email to mary@example.com is ready. Check it, then press send."), result)
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `send_sms unresolved named contact returns recovery actions and opens no composer`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every { contentResolver.query(any(), any(), any(), any(), any()) } returns null

        val failure = handleIntent(
            "send_sms",
            mapOf("contact" to "Zephyrine Test", "message" to "On my way"),
        ) as SkillResult.Failure

        assertEquals("send_sms", failure.skillName)
        assertEquals(
            "I couldn't find Zephyrine Test in your contacts. Add them in Tools, People and Contacts.",
            failure.error,
        )
        assertTrue(failure.actions.isNotEmpty())
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `send_sms found contact opens the composer to their number`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                any(),
                any(),
                any(),
                null,
            )
        } returns phoneCursor(
            PhoneRow(contactId = "7", displayName = "Mary Jane Watson", phoneNumber = "021111222"),
        )

        val result = handleIntent(
            "send_sms",
            mapOf("contact" to "Mary Jane Watson", "message" to "hi"),
        )

        assertEquals(SkillResult.Success("SMS composer opened for Mary Jane Watson."), result)
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `make_call found contact dials through the call intent`() {
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                any(),
                any(),
                any(),
                null,
            )
        } returns phoneCursor(
            PhoneRow(contactId = "7", displayName = "Mary Jane Watson", phoneNumber = "021111222"),
        )

        val result = handleIntent("make_call", mapOf("contact" to "Mary Jane Watson"))

        assertEquals(SkillResult.Success("Calling Mary Jane Watson"), result)
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `send_sms found contact opens the composer with an smsto URI`() {
        stubFoundPhone("Mary Jane Watson", "021111222")
        val parsed = mutableListOf<String>()
        every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
        mockkConstructor(Intent::class)
        stubBuiltIntent()
        try {
            val result = handleIntent("send_sms", mapOf("contact" to "Mary Jane Watson", "message" to "hi"))

            assertEquals(SkillResult.Success("SMS composer opened for Mary Jane Watson."), result)
            assertEquals(listOf("smsto:021111222"), parsed)
        } finally {
            unmockkConstructor(Intent::class)
        }
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `send_email found contact opens the composer with a mailto URI`() {
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every { contentResolver.query(any(), any(), any(), any(), any()) } returns emailCursor(
            EmailRow(address = "mary@example.com", displayName = "Mary Jane Watson", contactId = "7", isPrimary = true),
        )
        val parsed = mutableListOf<String>()
        every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
        mockkConstructor(Intent::class)
        stubBuiltIntent()
        try {
            val result = handleIntent(
                "send_email",
                mapOf("contact" to "Mary Jane Watson", "subject" to "Hello", "body" to "World"),
            )

            assertEquals(SkillResult.Success("Your email to mary@example.com is ready. Check it, then press send."), result)
            assertEquals(1, parsed.size)
            assertTrue(parsed.single().startsWith("mailto:mary@example.com?"))
        } finally {
            unmockkConstructor(Intent::class)
        }
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `make_call found contact launches a tel URI through the mocked startActivity`() {
        stubFoundPhone("Mary Jane Watson", "021111222")
        val parsed = mutableListOf<String>()
        every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
        mockkConstructor(Intent::class)
        stubBuiltIntent()
        try {
            val result = handleIntent("make_call", mapOf("contact" to "Mary Jane Watson"))

            assertEquals(SkillResult.Success("Calling Mary Jane Watson"), result)
            assertEquals(listOf("tel:021111222"), parsed)
        } finally {
            unmockkConstructor(Intent::class)
        }
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `send_email ambiguous contact opens composer without a recipient instead of recovery`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every {
            contentResolver.query(any(), match<Array<String>> { it.size == 1 }, any(), any(), any())
        } answers { contactNameCursor("Alex One") }
        every {
            contentResolver.query(any(), match<Array<String>> { it.size > 1 }, any(), any(), any())
        } returns emailCursor(
            EmailRow("alex.one@example.com", "Alex One", contactId = "1"),
            EmailRow("alex.two@example.com", "Alex Two", contactId = "2"),
        )

        val result = handleIntent("send_email", mapOf("contact" to "Alex", "subject" to "Hello", "body" to "World"))

        assertTrue(result is SkillResult.Success)
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `send_email contact without any email opens composer without a recipient`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every {
            contentResolver.query(any(), match<Array<String>> { it.size == 1 }, any(), any(), any())
        } answers { contactNameCursor("Alex One") }
        every {
            contentResolver.query(any(), match<Array<String>> { it.size > 1 }, any(), any(), any())
        } returns emailCursor()

        val result = handleIntent("send_email", mapOf("contact" to "Alex", "subject" to "Hello", "body" to "World"))

        assertTrue(result is SkillResult.Success)
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `send_sms ambiguous contact opens composer without a number instead of recovery`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every {
            contentResolver.query(any(), match<Array<String>> { it.size == 1 }, any(), any(), any())
        } answers { contactNameCursor("Sam Lee") }
        every {
            contentResolver.query(any(), match<Array<String>> { it.size > 1 }, any(), any(), any())
        } returns phoneCursor(
            PhoneRow(contactId = "1", displayName = "Sam Lee", phoneNumber = "021000001"),
            PhoneRow(contactId = "2", displayName = "Sam Park", phoneNumber = "021000002"),
        )

        val result = handleIntent("send_sms", mapOf("contact" to "Sam", "message" to "On my way"))

        assertTrue(result is SkillResult.Success)
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `send_email contact with several addresses and no default opens composer without a recipient`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every {
            contentResolver.query(any(), match<Array<String>> { it.size == 1 }, any(), any(), any())
        } answers { contactNameCursor("Alex One") }
        every {
            contentResolver.query(any(), match<Array<String>> { it.size > 1 }, any(), any(), any())
        } returns emailCursor(
            EmailRow("alex.one@example.com", "Alex One", contactId = "1"),
            EmailRow("alex.home@example.com", "Alex One", contactId = "1"),
        )

        val result = handleIntent("send_email", mapOf("contact" to "Alex", "subject" to "Hello", "body" to "World"))

        assertTrue(result is SkillResult.Success)
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `send_sms contact with no phone number opens composer without a number`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every {
            contentResolver.query(any(), match<Array<String>> { it.size == 1 }, any(), any(), any())
        } answers { contactNameCursor("Sam Lee") }
        every {
            contentResolver.query(any(), match<Array<String>> { it.size > 1 }, any(), any(), any())
        } returns phoneCursor()

        val result = handleIntent("send_sms", mapOf("contact" to "Sam", "message" to "On my way"))

        assertTrue(result is SkillResult.Success)
        verify(exactly = 1) { context.startActivity(any()) }
    }

    /** Stubs the Intent setters the handler calls on a constructed intent, so builder chains return it. */
    private fun stubBuiltIntent() {
        every { anyConstructed<Intent>().setFlags(any()) } answers { self as Intent }
        every { anyConstructed<Intent>().setData(any()) } answers { self as Intent }
        every { anyConstructed<Intent>().putExtra(any<String>(), any<String>()) } answers { self as Intent }
    }

    /** Stubs READ_CONTACTS as granted and one phone row for [name], so a named lookup resolves to [number]. */
    private fun stubFoundPhone(name: String, number: String) {
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                any(),
                any(),
                any(),
                null,
            )
        } returns phoneCursor(PhoneRow(contactId = "7", displayName = name, phoneNumber = number))
    }

    /** Cursor for the contacts name query: one row per [names] entry, read through column 0. */
    private fun contactNameCursor(vararg names: String): Cursor {
        var index = -1
        return mockk<Cursor>(relaxed = true) {
            every { moveToNext() } answers { ++index < names.size }
            every { getString(0) } answers { names[index] }
        }
    }

    @Test
    fun `send_email me never matches an unrelated contact containing me`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every {
            contentResolver.query(any(), any(), any(), any(), any())
        } returns emailCursor(EmailRow("james@example.com", "James Mee", contactId = "9"))

        val failure = handleIntent("send_email", mapOf("contact" to "me", "subject" to "Hello", "body" to "World"))

        assertTrue(failure is SkillResult.Failure)
        verify(exactly = 0) { context.startActivity(any()) }
        verify(exactly = 0) { contentResolver.query(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `text me still opens the SMS composer`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None

        val result = handleIntent("send_sms", mapOf("contact" to "me", "message" to "On my way"))

        assertTrue(result is SkillResult.Success)
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `self references without an own number never offer to add a contact`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        every { context.checkSelfPermission(android.Manifest.permission.CALL_PHONE) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every { contentResolver.query(any(), any(), any(), any(), any()) } returns null

        for (self in listOf("me", "myself")) {
            val call = handleIntent("make_call", mapOf("contact" to self)) as SkillResult.Failure
            assertTrue(call.actions.isEmpty(), "make_call $self")
            assertTrue(call.error.contains("your own number"), "make_call $self")

            val email = handleIntent(
                "send_email",
                mapOf("contact" to self, "subject" to "Hello", "body" to "World"),
            ) as SkillResult.Failure
            assertTrue(email.actions.isEmpty(), "send_email $self")
        }
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `send_email named contact requires contacts permission when denied`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_DENIED

        val result = handleIntent(
            "send_email",
            mapOf("contact" to "Susan Monrad", "subject" to "Hello", "body" to "World"),
        )

        val required = assertCapabilityRequired(result, CapabilityKey.ContactLookup, "send_email")
        assertEquals(mapOf("contact" to "Susan Monrad"), required.contextParams)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `send_email literal email address does not require contacts permission`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_DENIED

        val result = handleIntent(
            "send_email",
            mapOf("contact" to "susan@example.com", "subject" to "Hello", "body" to "World"),
        )

        assertEquals(SkillResult.Success("Your email to susan@example.com is ready. Check it, then press send."), result)
        verify(exactly = 0) { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) }
    }

    /** #3329: the address and the text reach the email app as they were written, and nothing says that the email was sent. */
    @Test
    fun `send_email keeps every character of the address and the text`() {
        fun composed(contact: String, subject: String?, body: String): String {
            val parsed = mutableListOf<String>()
            every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
            val result = handleIntent("send_email", listOfNotNull("contact" to contact, subject?.let { "subject" to it }, "body" to body).toMap())
            assertEquals(SkillResult.Success("Your email to $contact is ready. Check it, then press send."), result)
            return parsed.single()
        }
        assertEquals(
            "mailto:demo+test@example.com?body=fish%20%26%20chips%3F%2050%25%20off%20%231",
            composed("demo+test@example.com", null, "fish & chips? 50% off #1"),
        )
        assertEquals("mailto:Demo@example.com?subject=Q1%20%26%20Q2%3F%20%233&body=A%20%2B%20b", composed("Demo@example.com", "Q1 & Q2? #3", "A + b"))
        assertEquals("mailto:a%26b%23c%25d@example.com?body=hi", composed("a&b#c%d@example.com", null, "hi"))
    }

    /** Review of #3396: "Email demo@example.com I'm running late" opened a draft to the whole phrase. */
    @Test
    fun `send_email opens nothing for words behind an address`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every { contentResolver.query(any(), any(), any(), any(), any()) } returns null
        listOf("demo@example.com I'm running late", "demo@example.com and test@example.com").forEach {
            assertTrue(handleIntent("send_email", mapOf("contact" to it, "body" to "hello")) is SkillResult.Failure, it)
        }
        verify(exactly = 0) { context.startActivity(any()) }
        assertTrue(handleIntent("send_email", mapOf("contact" to "demo@example.com, test@example.com", "body" to "hello")) is SkillResult.Success)
    }

    /** #3329: a name that is in no contact is said first, and no subject is asked for. */
    @Test
    fun `send_email to an unknown name without a subject says so`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every { contentResolver.query(any(), any(), any(), any(), any()) } returns null
        val failure = handleIntent("send_email", mapOf("contact" to "Zephyrine Test", "body" to "hello")) as SkillResult.Failure
        assertEquals("I couldn't find Zephyrine Test in your contacts. Add them in Tools, People and Contacts.", failure.error)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    // #3325: the model may give the recipient under another key than `contact`.
    @Test
    fun `send_email plain address under each alias key opens a mailto compose`() {
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_DENIED
        listOf("to", "recipient", "email", "to_address").forEach { key ->
            val parsed = mutableListOf<String>()
            every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
            mockkConstructor(Intent::class)
            stubBuiltIntent()
            try {
                val result = handleIntent("send_email", mapOf(key to "demo@example.com", "subject" to "Hello", "body" to "saying hello"))

                assertEquals(SkillResult.Success("Your email to demo@example.com is ready. Check it, then press send."), result, key)
                assertTrue(parsed.single().startsWith("mailto:demo@example.com?"), key)
            } finally {
                unmockkConstructor(Intent::class)
            }
        }
        verify(exactly = 4) { context.startActivity(any()) }
    }

    @Test
    fun `send_email contact wins over an alias key`() {
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_DENIED
        val parsed = mutableListOf<String>()
        every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
        mockkConstructor(Intent::class)
        stubBuiltIntent()
        try {
            val result = handleIntent(
                "send_email",
                mapOf("contact" to "susan@example.com", "to" to "other@example.com", "subject" to "Hello", "body" to "World"),
            )

            assertEquals(SkillResult.Success("Your email to susan@example.com is ready. Check it, then press send."), result)
            assertTrue(parsed.single().startsWith("mailto:susan@example.com?"))
        } finally {
            unmockkConstructor(Intent::class)
        }
    }

    @Test
    fun `send_email alias naming a contact finds the contact's address`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every { contentResolver.query(any(), any(), any(), any(), any()) } returns emailCursor(
            EmailRow(address = "mary@example.com", displayName = "Mary Jane Watson", contactId = "7", isPrimary = true),
        )

        val result = handleIntent(
            "send_email",
            mapOf("recipient" to "Mary Jane Watson", "subject" to "Hello", "body" to "World"),
        )

        assertEquals(SkillResult.Success("Your email to mary@example.com is ready. Check it, then press send."), result)
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `send_email alias with a similar name asks the same as contact does`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every { contentResolver.query(any(), any(), any(), any(), any()) } answers {
            emailCursor(EmailRow(address = "mary@example.com", displayName = "Mary Jane Watson", contactId = "7", isPrimary = true))
        }

        val viaContact = handleIntent(
            "send_email",
            mapOf("contact" to "Mary Jane Watsen", "subject" to "Hello", "body" to "World"),
        )
        val viaAlias = handleIntent(
            "send_email",
            mapOf("to_address" to "Mary Jane Watsen", "subject" to "Hello", "body" to "World"),
        )

        // The same question as for `contact`: the pending request names the same person and slot.
        val askedByContact = (viaContact as SkillResult.SlotQuestion).request
        val askedByAlias = (viaAlias as SkillResult.SlotQuestion).request
        assertEquals(askedByContact.missingSlot, askedByAlias.missingSlot)
        assertEquals("Mary Jane Watson", askedByAlias.existingParams["contact_choice_name"])
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `send_email alias with an unknown name fails the same as contact`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns
            PackageManager.PERMISSION_GRANTED
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every { contentResolver.query(any(), any(), any(), any(), any()) } returns null

        val viaContact = handleIntent(
            "send_email",
            mapOf("contact" to "Zephyrine Test", "subject" to "Hello", "body" to "World"),
        ) as SkillResult.Failure
        val viaAlias = handleIntent(
            "send_email",
            mapOf("to" to "Zephyrine Test", "subject" to "Hello", "body" to "World"),
        ) as SkillResult.Failure

        assertEquals(viaContact.error, viaAlias.error)
        assertEquals("send_email", viaAlias.skillName)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `send_email blank contact and blank aliases keep the no contact message`() {
        val result = handleIntent("send_email", mapOf(
            "contact" to " ",
            "to" to "",
            "recipient" to "   ",
            "subject" to "Hello",
            "body" to "World",
        ))

        assertEquals(SkillResult.modelHint("send_email", "No contact specified"), result)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `send_email alias address and body without a subject opens the composer without one`() {
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_DENIED
        val parsed = mutableListOf<String>()
        every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
        mockkConstructor(Intent::class)
        stubBuiltIntent()
        try {
            val result = handleIntent("send_email", mapOf("to" to "demo@example.com", "body" to "saying hello"))

            assertEquals(SkillResult.Success("Your email to demo@example.com is ready. Check it, then press send."), result)
            assertEquals(listOf("mailto:demo@example.com?body=saying%20hello"), parsed)
        } finally {
            unmockkConstructor(Intent::class)
        }
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `send_email alias address with a subject keeps the subject`() {
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_DENIED
        val parsed = mutableListOf<String>()
        every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
        mockkConstructor(Intent::class)
        stubBuiltIntent()
        try {
            handleIntent("send_email", mapOf("email" to "demo@example.com", "subject" to "Hello", "body" to "saying hello"))

            assertEquals(listOf("mailto:demo@example.com?subject=Hello&body=saying%20hello"), parsed)
        } finally {
            unmockkConstructor(Intent::class)
        }
        verify(exactly = 1) { context.startActivity(any()) }
    }

    // #3325 review: phone is read first for a text, as on dev; list or object values are not a recipient; body falls back to message, then text.
    @Test
    fun `send_sms phone with a recipient name still goes to the number`() {
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_DENIED
        val parsed = mutableListOf<String>()
        every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
        mockkConstructor(Intent::class)
        stubBuiltIntent()
        try {
            val result = handleIntent("send_sms", mapOf("phone" to "0215550000", "recipient" to "Zeph Test", "message" to "hi"))

            assertInstanceOf(SkillResult.Success::class.java, result)
            assertEquals(listOf("smsto:0215550000"), parsed)
        } finally {
            unmockkConstructor(Intent::class)
        }
        verify(exactly = 1) { context.startActivity(any()) }
    }

    @Test
    fun `send_sms contact and phone together read the contact, as on dev`() {
        stubFoundPhone("Mary Jane Watson", "021111222")
        val parsed = mutableListOf<String>()
        every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
        mockkConstructor(Intent::class)
        stubBuiltIntent()
        try {
            val result = handleIntent(
                "send_sms",
                mapOf("contact" to "Mary Jane Watson", "phone" to "0215550000", "message" to "hi"),
            )

            assertEquals(SkillResult.Success("SMS composer opened for Mary Jane Watson."), result)
            assertEquals(listOf("smsto:021111222"), parsed)
        } finally {
            unmockkConstructor(Intent::class)
        }
    }

    @Test
    fun `send_sms phone alone opens an smsto composer to that number`() {
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_DENIED
        val parsed = mutableListOf<String>()
        every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
        mockkConstructor(Intent::class)
        stubBuiltIntent()
        try {
            val result = handleIntent("send_sms", mapOf("phone" to "0215550000", "message" to "hi"))

            assertInstanceOf(SkillResult.Success::class.java, result)
            assertEquals(listOf("smsto:0215550000"), parsed)
        } finally {
            unmockkConstructor(Intent::class)
        }
    }

    @Test
    fun `send_email list or object alias values are not a recipient`() {
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_DENIED
        val parsed = mutableListOf<String>()
        every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
        mockkConstructor(Intent::class)
        stubBuiltIntent()
        try {
            handleIntent(
                "send_email",
                mapOf("to" to "[\"x@example.com\"]", "email" to "demo@example.com", "subject" to "Hello", "body" to "World"),
            )
            assertEquals(listOf("mailto:demo@example.com?subject=Hello&body=World"), parsed)
        } finally {
            unmockkConstructor(Intent::class)
        }

        val onlyObject = handleIntent(
            "send_email",
            mapOf("to" to "{\"address\":\"x@example.com\"}", "subject" to "Hello", "body" to "World"),
        )
        assertEquals(SkillResult.modelHint("send_email", "No contact specified"), onlyObject)
    }

    @Test
    fun `send_email body falls back to message, then text, and an own body wins`() {
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_DENIED
        val parsed = mutableListOf<String>()
        every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
        mockkConstructor(Intent::class)
        stubBuiltIntent()
        try {
            handleIntent("send_email", mapOf("to" to "demo@example.com", "message" to "saying hi"))
            handleIntent("send_email", mapOf("to" to "demo@example.com", "body" to " ", "message" to " ", "text" to "from text"))
            handleIntent("send_email", mapOf("to" to "demo@example.com", "body" to "real", "message" to "other"))

            assertEquals(
                listOf(
                    "mailto:demo@example.com?body=saying%20hi",
                    "mailto:demo@example.com?body=from%20text",
                    "mailto:demo@example.com?body=real",
                ),
                parsed,
            )
        } finally {
            unmockkConstructor(Intent::class)
        }
    }

    @Test
    fun `send_email with no body under any key keeps the no body message`() {
        val result = handleIntent("send_email", mapOf("to" to "demo@example.com", "subject" to "Hello"))

        assertEquals(SkillResult.modelHint("send_email", "No body specified"), result)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `send_sms phone number under an alias key opens an smsto composer`() {
        every { context.checkSelfPermission(any()) } returns PackageManager.PERMISSION_DENIED
        val parsed = mutableListOf<String>()
        every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
        mockkConstructor(Intent::class)
        stubBuiltIntent()
        try {
            listOf("to", "recipient", "number", "phone_number").forEach { key ->
                val result = handleIntent("send_sms", mapOf(key to "021111222", "message" to "hi"))
                assertInstanceOf(SkillResult.Success::class.java, result, key)
            }
            assertEquals(listOf("smsto:021111222", "smsto:021111222", "smsto:021111222", "smsto:021111222"), parsed)
        } finally {
            unmockkConstructor(Intent::class)
        }
        verify(exactly = 4) { context.startActivity(any()) }
    }

    @Test
    fun `send_sms alias naming a contact opens the composer to their number`() {
        stubFoundPhone("Mary Jane Watson", "021111222")
        val parsed = mutableListOf<String>()
        every { Uri.parse(capture(parsed)) } returns mockk<Uri>(relaxed = true)
        mockkConstructor(Intent::class)
        stubBuiltIntent()
        try {
            val result = handleIntent("send_sms", mapOf("to" to "Mary Jane Watson", "message" to "hi"))

            assertEquals(SkillResult.Success("SMS composer opened for Mary Jane Watson."), result)
            assertEquals(listOf("smsto:021111222"), parsed)
        } finally {
            unmockkConstructor(Intent::class)
        }
    }

    @Test
    fun `send_email explains unavailable email app`() {
        every { context.startActivity(any()) } throws ActivityNotFoundException()

        val result = handleIntent(
            "send_email",
            mapOf("contact" to "susan@example.com", "subject" to "Hello", "body" to "World"),
        )

        assertEquals(
            SkillResult.Failure(
                "send_email",
                "I can't send email from this device yet. Set up an email app and account, then try again.",
            ),
            result,
        )
    }

    @Test
    fun `resolveContactEmail uses alias contact id when available`() {
        coEvery { contactAliasRepository.lookup("My wife") } returns
            AliasLookup.Exact(ContactAliasEntity(
                alias = "wife",
                displayName = "Alice Smith",
                contactId = "42",
                phoneNumber = "021111222",
            ))
        every {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                any(),
                "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} = ?",
                match<Array<String>> { it.contentEquals(arrayOf("42")) },
                null,
            )
        } returns emailCursor(
            EmailRow(
                address = "alice@example.com",
                displayName = "Alice Smith",
            ),
        )

        stubLiveContactName("42", "Alice Smith") // #3016: the stored ID still names Alice Smith
        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "resolveContactEmail",
            String::class.java,
        ).apply { isAccessible = true }
        val resolved = method.invoke(handler, "My wife") as String?

        assertEquals("alice@example.com", resolved)
    }

    @Test
    fun `a nickname whose contact has no email never uses another contact with its name`() {
        coEvery { contactAliasRepository.lookup("My wife") } returns
            AliasLookup.Exact(ContactAliasEntity(
                alias = "wife",
                displayName = "Alice Smith",
                contactId = "42",
                phoneNumber = "021111222",
            ))
        every {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                any(),
                "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} = ?",
                match<Array<String>> { it.contentEquals(arrayOf("42")) },
                null,
            )
        } returns emailCursor()
        every {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                any(),
                any(),
                match<Array<String>> { it.contentEquals(arrayOf(ContactNameGlob.pattern("alice"), ContactNameGlob.pattern("smith"))) },
                null,
            )
        } returns emailCursor(
            EmailRow(
                address = "alice@example.com",
                displayName = "Alice Smith",
            ),
        )

        stubLiveContactName("42", "Alice Smith") // #3016: the stored ID still names Alice Smith
        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "resolveContactEmail",
            String::class.java,
        ).apply { isAccessible = true }
        val resolved = method.invoke(handler, "My wife") as String?

        assertNull(resolved)
    }

    @Test
    fun `resolveContactEmail prefers primary email for mapped alias contact`() {
        coEvery { contactAliasRepository.lookup("My wife") } returns
            AliasLookup.Exact(ContactAliasEntity(
                alias = "wife",
                displayName = "Alice Smith",
                contactId = "42",
                phoneNumber = "021111222",
            ))
        every {
            contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                any(),
                "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} = ?",
                match<Array<String>> { it.contentEquals(arrayOf("42")) },
                null,
            )
        } returns emailCursor(
            EmailRow(
                address = "alice.work@example.com",
                displayName = "Alice Smith",
                contactId = "42",
            ),
            EmailRow(
                address = "alice.home@example.com",
                displayName = "Alice Smith",
                contactId = "42",
                isPrimary = true,
                isSuperPrimary = true,
            ),
        )

        stubLiveContactName("42", "Alice Smith") // #3016: the stored ID still names Alice Smith
        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "resolveContactEmail",
            String::class.java,
        ).apply { isAccessible = true }
        val resolved = method.invoke(handler, "My wife") as String?

        assertEquals("alice.home@example.com", resolved)
    }



    private fun syncedMealPlan() = com.kernel.ai.core.memory.entity.ListNameEntity(
        id = 42L,
        name = "Meal Plan",
        canonicalTitle = "Meal Plan",
        collectionId = "nextcloud-meal-plan",
    )

    private fun stubMixedCaseMealPlan() {
        coEvery { listNameDao.getByName("meal plan") } returns null
        coEvery { listNameDao.getAll() } returns listOf(syncedMealPlan())
    }

    @Test
    fun `add to list fails fast when list name is missing`() {
        val result = handleIntent("add_to_list", mapOf("item" to "milk"))

        assertEquals(
            SkillResult.modelHint("add_to_list", "No list name specified"),
            result,
        )
        coVerify(exactly = 0) { listNameDao.insert(any()) }
        coVerify(exactly = 0) { listItemDao.insert(any()) }
    }

    @Test
    fun `add to list asks for an item when item field is absent`() {
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        val result = handleIntent(
            handlerWithListMutations(mutations),
            "add_to_list",
            mapOf("list_name" to "shopping list"),
        )

        assertEquals(
            SkillResult.DirectReply("What would you like to add?"),
            result,
        )
        coVerify(exactly = 0) { mutations.createCollection(any()) }
        coVerify(exactly = 0) { mutations.addItem(any(), any(), any(), any()) }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
        coVerify(exactly = 0) { listItemDao.insert(any()) }
    }

    @Test
    fun `add to list asks clarification for filler item text without mutation`() {
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        val fillerCases = listOf(
            "an item", "something", "a thing", "it", "that", "this",
            "them", "these", "those", "one", "some",
        )
        fillerCases.forEach { filler ->
            val result = handleIntent(
                handlerWithListMutations(mutations),
                "add_to_list",
                mapOf("item" to filler, "list_name" to "shopping list"),
            )
            val clarification = assertInstanceOf(SkillResult.DirectReply::class.java, result, filler)
            assertTrue(clarification.content.trim().endsWith("?"))
        }

        coVerify(exactly = 0) { mutations.createCollection(any()) }
        coVerify(exactly = 0) { mutations.addItem(any(), any(), any(), any()) }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
        coVerify(exactly = 0) { listItemDao.insert(any()) }
    }

    @Test
    fun `add to existing named list keeps target list and item`() {
        val existingList = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 7L, name = "widget test", createdAt = 0L, updatedAt = 0L,
        )
        val insertedItem = slot<ListItemEntity>()
        coEvery { listNameDao.getByName("widget test") } returns existingList
        coEvery { listItemDao.getByList(7L) } returns listOf(
            ListItemEntity(listId = 7L, text = "golden journey item", createdAt = 0L, updatedAt = 0L),
        )
        coEvery { listItemDao.insert(capture(insertedItem)) } just Runs

        val result = handleIntent(
            "add_to_list",
            mapOf("item" to "golden journey item", "list_name" to "Widget test"),
        )

        assertEquals(
            "Added golden journey item to your widget test.",
            (result as SkillResult.DirectReply).content,
        )
        assertEquals(7L, insertedItem.captured.listId)
        assertEquals("golden journey item", insertedItem.captured.text)
        coVerify(exactly = 0) {
            listNameDao.insert(match { it.name == "golden journey item to the" })
        }
    }

    @Test
    fun `add to list drops a spoken leading article but keeps quantities`() {
        val existingList = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 7L, name = "shopping", createdAt = 0L, updatedAt = 0L,
        )
        val inserted = mutableListOf<ListItemEntity>()
        coEvery { listNameDao.getByName("shopping") } returns existingList
        coEvery { listItemDao.getByList(7L) } returns emptyList()
        coEvery { listItemDao.insert(capture(inserted)) } just Runs

        val single = handleIntent("add_to_list", mapOf("item" to "a bottle brush", "list_name" to "shopping"))
        assertEquals("Added bottle brush to your shopping.", (single as SkillResult.DirectReply).content)
        handleIntent("add_to_list", mapOf("item" to "a dozen eggs", "list_name" to "shopping"))
        handleIntent("add_to_list", mapOf("item" to "a hundred grams of flour", "list_name" to "shopping"))
        handleIntent("add_to_list", mapOf("item" to "a quarter pound of mince", "list_name" to "shopping"))
        handleIntent(
            "bulk_add_to_list",
            mapOf("items" to """["an apple",null,"some milk","bread"]""", "list_name" to "shopping"),
        )

        assertEquals(
            listOf(
                "bottle brush", "a dozen eggs", "a hundred grams of flour", "a quarter pound of mince",
                "apple", "milk", "bread",
            ),
            inserted.map { it.text },
        )
    }

    @Test
    fun `remove_from_list removes an item added with a spoken leading article`() {
        val existingList = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 7L, name = "shopping", createdAt = 0L, updatedAt = 0L,
        )
        val inserted = mutableListOf<ListItemEntity>()
        coEvery { listNameDao.getByName("shopping") } returns existingList
        coEvery { listItemDao.insert(capture(inserted)) } just Runs
        coEvery { listItemDao.getByList(7L) } answers { inserted.toList() }

        handleIntent("add_to_list", mapOf("item" to "a bottle brush", "list_name" to "shopping"))
        assertEquals(listOf("bottle brush"), inserted.map { it.text })

        val result = handleIntent(
            "remove_from_list",
            mapOf("item" to "a bottle brush", "list_name" to "shopping"),
        )

        assertEquals("Removed bottle brush from your shopping.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { listItemDao.deleteItem(any()) }
    }

    @Test
    fun `remove_from_list prefers an exact match over a substring decoy`() {
        val existingList = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 7L, name = "shopping", createdAt = 0L, updatedAt = 0L,
        )
        val pear = ListItemEntity(id = 3L, listId = 7L, text = "pear", createdAt = 0L, updatedAt = 0L)
        val pearDrops = ListItemEntity(id = 4L, listId = 7L, text = "pear drops", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getByName("shopping") } returns existingList
        coEvery { listItemDao.getByList(7L) } returnsMany listOf(listOf(pearDrops, pear), emptyList())
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(3L) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "a pear", "list_name" to "shopping"),
        )

        assertEquals("Removed pear from your shopping.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { mutations.deleteItem(3L) }
        coVerify(exactly = 0) { mutations.deleteItem(4L) }
    }

    @Test
    fun `add to list asks clarification when the item is filler only after the article is stripped`() {
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        // "some of them" strips to "of them" and "some more" to "more"; both are filler after stripping.
        val fillerCases = listOf("a something", "some of them", "some of these", "some of those", "some more")
        fillerCases.forEach { filler ->
            val single = handleIntent(
                handlerWithListMutations(mutations),
                "add_to_list",
                mapOf("item" to filler, "list_name" to "shopping list"),
            )
            val clarification = assertInstanceOf(SkillResult.DirectReply::class.java, single, filler)
            assertTrue(clarification.content.trim().endsWith("?"), filler)
        }

        val bulk = handleIntent(
            handlerWithListMutations(mutations),
            "bulk_add_to_list",
            mapOf("items" to """["a something"]""", "list_name" to "shopping list"),
        )
        assertEquals(
            "What would you like me to add instead of \"a something\"?",
            (bulk as SkillResult.DirectReply).content,
        )

        coVerify(exactly = 0) { mutations.createCollection(any()) }
        coVerify(exactly = 0) { mutations.addItem(any(), any()); mutations.addItems(any(), any()) }
        coVerify(exactly = 0) { listItemDao.insert(any()) }
    }

    @Test
    fun `get_list_items resolves mixed-case custom list and returns active unchecked items`() {
        stubMixedCaseMealPlan()
        coEvery { listItemDao.getByList(42L) } returns listOf(
            ListItemEntity(id = 7L, listId = 42L, text = "Dinner", createdAt = 0L, updatedAt = 0L),
        )

        val result = handleIntent("get_list_items", mapOf("list_name" to "meal plan"))

        assertEquals(
            "Meal Plan (1 item):\n• Dinner",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { listNameDao.getAll() }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
    }

    @Test
    fun `show my todo list resolves active To do through QIR and native DAO seam`() {
        val activeList = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 43L,
            name = "To do",
            canonicalTitle = "To do",
            collectionId = "synthetic-todo",
            lifecycle = "ACTIVE",
        )
        coEvery { listNameDao.getAll() } returns listOf(activeList)
        coEvery { listItemDao.getByList(43L) } returns emptyList()

        val route = com.kernel.ai.core.skills.QuickIntentRouter().route("show my todo list")
            as com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.RegexMatch
        assertEquals("get_list_items", route.intent.intentName)
        assertEquals("todo list", route.intent.params["list_name"])
        assertEquals("todo", route.intent.params["list_name_for_creation"])

        val result = handleIntent(route.intent.intentName, route.intent.params)

        assertEquals("Your To do is empty.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { listNameDao.getByName("todo list") }
        coVerify(exactly = 1) { listNameDao.getAll() }
        coVerify(exactly = 1) { listItemDao.getByList(43L) }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
    }

    @Test
    fun `show my grocery list resolves active Shopping through QIR and native DAO seam`() {
        val activeList = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 44L,
            name = "Shopping",
            canonicalTitle = "Shopping",
            collectionId = "synthetic-shopping",
            lifecycle = "ACTIVE",
        )
        coEvery { listNameDao.getAll() } returns listOf(activeList)
        coEvery { listItemDao.getByList(44L) } returns emptyList()

        val route = com.kernel.ai.core.skills.QuickIntentRouter().route("show my grocery list")
            as com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.RegexMatch
        assertEquals("get_list_items", route.intent.intentName)
        assertEquals("grocery list", route.intent.params["list_name"])
        assertEquals("grocery", route.intent.params["list_name_for_creation"])

        val result = handleIntent(route.intent.intentName, route.intent.params)

        assertEquals("Your Shopping is empty.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { listNameDao.getByName("grocery list") }
        coVerify(exactly = 1) { listNameDao.getAll() }
        coVerify(exactly = 1) { listItemDao.getByList(44L) }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
    }

    @Test
    fun `Bunnings list takes precedence over category and shopping lists`() {
        val bunnings = com.kernel.ai.core.memory.entity.ListNameEntity(id = 70L, name = "Bunnings", createdAt = 0L, updatedAt = 0L)
        val hardware = com.kernel.ai.core.memory.entity.ListNameEntity(id = 71L, name = "hardware", createdAt = 0L, updatedAt = 0L)
        val shopping = com.kernel.ai.core.memory.entity.ListNameEntity(id = 72L, name = "shopping list", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getByName("Bunnings") } returns bunnings
        coEvery { listNameDao.getAll() } returns listOf(bunnings, hardware, shopping)
        coEvery { listItemDao.getByList(70L) } returns listOf(
            ListItemEntity(id = 1L, listId = 70L, text = "screws", createdAt = 0L, updatedAt = 0L),
        )

        val result = handleIntent("get_list_items", storeQuestionParams("what do I need from Bunnings"))

        assertEquals("Bunnings (1 item):\n• screws", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { listItemDao.getByList(70L) }
        coVerify(exactly = 0) { listItemDao.getByList(72L) }
    }

    @Test
    fun `hardware store falls back to hardware list before shopping list`() {
        val hardware = com.kernel.ai.core.memory.entity.ListNameEntity(id = 73L, name = "hardware", createdAt = 0L, updatedAt = 0L)
        val shopping = com.kernel.ai.core.memory.entity.ListNameEntity(id = 74L, name = "shopping list", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getAll() } returns listOf(hardware, shopping)
        coEvery { listItemDao.getByList(73L) } returns listOf(
            ListItemEntity(id = 2L, listId = 73L, text = "drill bits", createdAt = 0L, updatedAt = 0L),
        )

        val result = handleIntent("get_list_items", storeQuestionParams("what do I need from Mitre 10"))

        assertEquals("hardware (1 item):\n• drill bits", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { listItemDao.getByList(73L) }
        coVerify(exactly = 0) { listItemDao.getByList(74L) }
    }

    @Test
    fun `hardware question with only shopping list gives friendly category reply`() {
        val shopping = com.kernel.ai.core.memory.entity.ListNameEntity(id = 75L, name = "shopping list", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getAll() } returns listOf(shopping)

        val result = handleIntent("get_list_items", storeQuestionParams("what do I need from Bunnings"))

        assertEquals(
            "You don't have a Bunnings or hardware list yet. Say \"add screws to my Bunnings list\" to start one.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 0) { listItemDao.getByList(any()) }
    }

    @Test
    fun `pharmacy query uses chemist list before pharmacy and never shopping`() {
        val chemist = com.kernel.ai.core.memory.entity.ListNameEntity(id = 76L, name = "chemist", createdAt = 0L, updatedAt = 0L)
        val pharmacy = com.kernel.ai.core.memory.entity.ListNameEntity(id = 77L, name = "pharmacy", createdAt = 0L, updatedAt = 0L)
        val shopping = com.kernel.ai.core.memory.entity.ListNameEntity(id = 78L, name = "shopping list", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getAll() } returns listOf(chemist, pharmacy, shopping)
        coEvery { listItemDao.getByList(76L) } returns listOf(
            ListItemEntity(id = 3L, listId = 76L, text = "prescription", createdAt = 0L, updatedAt = 0L),
        )

        val result = handleIntent("get_list_items", storeQuestionParams("what do I need from Unichem"))

        assertEquals("chemist (1 item):\n• prescription", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { listItemDao.getByList(76L) }
        coVerify(exactly = 0) { listItemDao.getByList(78L) }
    }

    @Test
    fun `pharmacy question with only shopping list gives friendly category reply`() {
        val shopping = com.kernel.ai.core.memory.entity.ListNameEntity(id = 79L, name = "shopping list", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getAll() } returns listOf(shopping)

        val result = handleIntent("get_list_items", storeQuestionParams("what do I need from the chemist"))

        assertEquals(
            "You don't have a chemist or pharmacy list yet. Say \"add prescriptions to my chemist list\" to start one.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 0) { listItemDao.getByList(any()) }
    }

    @Test
    fun `same-name Costco list wins over shopping list`() {
        val costco = com.kernel.ai.core.memory.entity.ListNameEntity(id = 80L, name = "Costco", createdAt = 0L, updatedAt = 0L)
        val shopping = com.kernel.ai.core.memory.entity.ListNameEntity(id = 81L, name = "shopping list", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getByName("Costco") } returns costco
        coEvery { listNameDao.getAll() } returns listOf(costco, shopping)
        coEvery { listItemDao.getByList(80L) } returns emptyList()

        val result = handleIntent("get_list_items", storeQuestionParams("what do I need from Costco"))

        assertEquals("Your Costco is empty.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { listItemDao.getByList(80L) }
        coVerify(exactly = 0) { listItemDao.getByList(81L) }
    }

    @Test
    fun `unknown place reads its named list when it exists`() {
        val garden = com.kernel.ai.core.memory.entity.ListNameEntity(id = 82L, name = "garden centre", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getByName("garden centre") } returns garden
        coEvery { listItemDao.getByList(82L) } returns emptyList()

        val result = handleIntent("get_list_items", storeQuestionParams("what do I need from the garden centre"))

        assertEquals("Your garden centre is empty.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { listItemDao.getByList(82L) }
    }

    @Test
    fun `all grocery aliases resolve through the shopping list category`() {
        val shopping = com.kernel.ai.core.memory.entity.ListNameEntity(id = 83L, name = "shopping list", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getByName("shopping list") } returns shopping
        coEvery { listNameDao.getAll() } returns listOf(shopping)
        coEvery { listItemDao.getByList(83L) } returns emptyList()
        val aliases = listOf(
            "shop", "shops", "supermarket", "grocery store", "store", "grocer",
            "Woolworths", "Woolies", "Wollies", "Countdown", "New World", "Pak'nSave",
            "Pak n Save", "PakNSave", "Pack and Save", "Pack n Save", "Pak and Save",
            "Pak 'n Save", "Pak n' Save", "Pak'n Save",
            "Four Square", "FreshChoice", "SuperValue", "Coles", "Aldi", "IGA",
            "Harris Farm", "Foodland", "Drakes", "Costco",
        )

        aliases.forEach { alias ->
            val result = handleIntent(
                "get_list_items",
                mapOf("list_name" to alias, "fallthrough_on_missing" to "true"),
            )
            assertEquals("Your shopping list is empty.", (result as SkillResult.DirectReply).content, alias)
        }
    }

    @Test
    fun `all hardware aliases resolve through the hardware list`() {
        val hardware = com.kernel.ai.core.memory.entity.ListNameEntity(id = 84L, name = "hardware", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getByName("hardware") } returns hardware
        coEvery { listNameDao.getAll() } returns listOf(hardware)
        coEvery { listItemDao.getByList(84L) } returns emptyList()

        listOf("Bunnings", "Mitre 10", "Placemakers", "Hammer Hardware", "Total Tools").forEach { alias ->
            val result = handleIntent(
                "get_list_items",
                mapOf("list_name" to alias, "fallthrough_on_missing" to "true"),
            )
            assertEquals("Your hardware is empty.", (result as SkillResult.DirectReply).content, alias)
        }
    }

    @Test
    fun `all pharmacy aliases resolve through the chemist list`() {
        val chemist = com.kernel.ai.core.memory.entity.ListNameEntity(id = 85L, name = "chemist", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getByName("chemist") } returns chemist
        coEvery { listNameDao.getAll() } returns listOf(chemist)
        coEvery { listItemDao.getByList(85L) } returns emptyList()

        listOf(
            "chemist", "the chemist", "pharmacy", "the pharmacy", "Chemist Warehouse",
            "Unichem", "Life Pharmacy", "Priceline", "Amcal", "TerryWhite Chemmart",
            "Terry White Chemmart",
        ).forEach { alias ->
            val result = handleIntent(
                "get_list_items",
                mapOf("list_name" to alias, "fallthrough_on_missing" to "true"),
            )
            assertEquals("Your chemist is empty.", (result as SkillResult.DirectReply).content, alias)
        }
    }

    @Test
    fun `unknown unlisted place marks native miss for model fallthrough`() {
        val result = handleIntent(
            "get_list_items",
            storeQuestionParams("what do I need from the garden centre"),
        )

        assertEquals(true, (result as SkillResult.Failure).fallThroughToModel)
        coVerify(exactly = 0) { listItemDao.getByList(any()) }
    }

    @Test
    fun `slot-filled exact titles win and conversational Shopping still resolves`() {
        val cases = listOf(
            Triple("On My Radar", 51L, "On My Radar"),
            Triple("In The Loop", 52L, "In The Loop"),
            Triple("In Progress", 53L, "In Progress"),
            Triple("To Buy", 54L, "To Buy"),
            Triple("Shopping", 55L, "on my shopping list"),
        )
        val activeLists = cases.map { (title, id, _) ->
            com.kernel.ai.core.memory.entity.ListNameEntity(
                id = id,
                name = title,
                canonicalTitle = title,
                collectionId = "synthetic-$id",
                lifecycle = "ACTIVE",
            )
        }
        coEvery { listNameDao.getAll() } returns activeLists
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        cases.forEach { (title, id, _) ->
            val activeList = activeLists.single { it.id == id }
            coEvery { listNameDao.getByName(title) } returns activeList
            coEvery { listItemDao.getByList(id) } returns emptyList()
            coEvery { mutations.addItem(id, "Milk", any(), any()) } returns id + 100
        }
        val nativeHandler = handlerWithListMutations(mutations)
        val router = com.kernel.ai.core.skills.QuickIntentRouter()
        val route = assertInstanceOf(
            com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.NeedsSlot::class.java,
            router.route("add Milk to my list"),
        )
        val slotFiller = com.kernel.ai.core.skills.slot.SlotFillerManager(
            com.kernel.ai.core.skills.intent.IntentContractRegistry(),
        )

        cases.forEachIndexed { index, (title, id, reply) ->
            val conversationId = "list-title-$index"
            slotFiller.startSlotFill(
                conversationId,
                com.kernel.ai.core.skills.slot.PendingSlotRequest(
                    intentName = route.intent.intentName,
                    existingParams = route.intent.params,
                    missingSlot = route.missingSlot,
                ),
            )
            val completed = assertInstanceOf(
                com.kernel.ai.core.skills.slot.SlotFillResult.Completed::class.java,
                slotFiller.onUserReply(conversationId, reply),
            )
            assertEquals(reply, completed.params["list_name"])

            val result = handleIntent(nativeHandler, completed.intentName, completed.params)

            assertInstanceOf(SkillResult.DirectReply::class.java, result)
            coVerify(exactly = 1) { mutations.addItem(id, "Milk", any(), any()) }
        }
        coVerify(exactly = 0) { mutations.createCollection(any()) }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
    }

    @Test
    fun `slot-filled conversational prefixes resolve existing Meal Plan without creating a collection`() {
        val mealPlan = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 56L,
            name = "Meal Plan",
            canonicalTitle = "Meal Plan",
            collectionId = "synthetic-56",
            lifecycle = "ACTIVE",
        )
        coEvery { listNameDao.getAll() } returns listOf(mealPlan)
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItem(56L, "Milk", any(), any()) } returns 57L
        coEvery { listItemDao.getByList(56L) } returns emptyList()
        val router = com.kernel.ai.core.skills.QuickIntentRouter()
        val route = assertInstanceOf(
            com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.NeedsSlot::class.java,
            router.route("add Milk to my list"),
        )
        val slotFiller = com.kernel.ai.core.skills.slot.SlotFillerManager(
            com.kernel.ai.core.skills.intent.IntentContractRegistry(),
        )
        val nativeHandler = handlerWithListMutations(mutations)

        listOf("my Meal Plan list", "on my Meal Plan list").forEachIndexed { index, reply ->
            val conversationId = "meal-plan-prefix-$index"
            slotFiller.startSlotFill(
                conversationId,
                com.kernel.ai.core.skills.slot.PendingSlotRequest(
                    intentName = route.intent.intentName,
                    existingParams = route.intent.params,
                    missingSlot = route.missingSlot,
                ),
            )
            val completed = assertInstanceOf(
                com.kernel.ai.core.skills.slot.SlotFillResult.Completed::class.java,
                slotFiller.onUserReply(conversationId, reply),
            )
            assertEquals(reply, completed.params["list_name"])
            assertInstanceOf(
                SkillResult.DirectReply::class.java,
                handleIntent(nativeHandler, completed.intentName, completed.params),
            )
        }

        coVerify(exactly = 2) { mutations.addItem(56L, "Milk", any(), any()) }
        coVerify(exactly = 0) { mutations.createCollection(any()) }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
    }


    @Test
    fun `slot-filled conversational list creation keeps its prior canonical name`() {
        coEvery { listNameDao.getAll() } returns emptyList()
        coEvery { listNameDao.getAllAnyLifecycle() } returns emptyList()
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.createCollection("shopping list") } returns 70L
        coEvery { mutations.createCollection("test hierarchy list") } returns 71L
        coEvery { mutations.createCollection("to buy") } returns 72L
        val router = com.kernel.ai.core.skills.QuickIntentRouter()
        val route = assertInstanceOf(
            com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.NeedsSlot::class.java,
            router.route("create a list"),
        )
        val slotFiller = com.kernel.ai.core.skills.slot.SlotFillerManager(
            com.kernel.ai.core.skills.intent.IntentContractRegistry(),
        )
        val nativeHandler = handlerWithListMutations(mutations)
        val cases = listOf(
            "on my shopping list" to "shopping list",
            "on my Test hierarchy list" to "test hierarchy list",
            "To Buy" to "to buy",
        )

        cases.forEachIndexed { index, (reply, expectedName) ->
            val conversationId = "create-list-$index"
            slotFiller.startSlotFill(
                conversationId,
                com.kernel.ai.core.skills.slot.PendingSlotRequest(
                    intentName = route.intent.intentName,
                    existingParams = route.intent.params,
                    missingSlot = route.missingSlot,
                ),
            )
            val completed = assertInstanceOf(
                com.kernel.ai.core.skills.slot.SlotFillResult.Completed::class.java,
                slotFiller.onUserReply(conversationId, reply),
            )
            assertEquals(reply, completed.params["list_name"])

            val result = handleIntent(nativeHandler, completed.intentName, completed.params)

            assertEquals(
                "Created list \"$expectedName\".",
                (result as SkillResult.DirectReply).content,
            )
            coVerify(exactly = 1) { mutations.createCollection(expectedName) }
        }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
    }

    @Test
    fun `get_list_items reports an unresolved list as not-found instead of an empty list`() {
        coEvery { listNameDao.getByName("nonexistent list") } returns null
        coEvery { listNameDao.getByNameIgnoreCase("nonexistent list") } returns null

        val result = handleIntent("get_list_items", mapOf("list_name" to "nonexistent list"))

        assertEquals(
            SkillResult.Failure(
                "get_list_items",
                "I couldn't find a list called \"nonexistent list\".",
            ),
            result,
        )
        assertFalse(
            result is SkillResult.DirectReply,
            "a list that does not resolve must not produce the successful empty-list reply",
        )
        coVerify(exactly = 0) { listItemDao.getByList(any()) }
    }

    @Test
    fun `get_list_items reports an unresolved alias using its canonical name`() {
        coEvery { listNameDao.getByName("shopping list") } returns null
        coEvery { listNameDao.getByNameIgnoreCase("shopping list") } returns null

        val result = handleIntent("get_list_items", mapOf("list_name" to "grocery"))

        assertEquals(
            SkillResult.Failure(
                "get_list_items",
                "I couldn't find a list called \"shopping list\".",
            ),
            result,
        )
    }

    @Test
    fun `get_list_items keeps the empty-list reply for an existing active list with no items`() {
        val shoppingList = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 11L, name = "shopping list", createdAt = 0L, updatedAt = 0L,
        )
        coEvery { listNameDao.getByName("shopping list") } returns shoppingList
        coEvery { listNameDao.getAll() } returns listOf(shoppingList)
        coEvery { listItemDao.getByList(11L) } returns emptyList()

        val result = handleIntent("get_list_items", mapOf("list_name" to "shopping"))

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        assertEquals("Your shopping list is empty.", reply.content)
        val preview = assertInstanceOf(ToolPresentation.ListPreview::class.java, reply.presentation)
        assertEquals("shopping list", preview.title)
        assertEquals(0, preview.totalCount)
        assertEquals(emptyList<String>(), preview.items)
        assertEquals("No items yet.", preview.emptyMessage)
    }

    @Test
    fun `get_list_items keeps returning items for an existing populated list`() {
        coEvery { listNameDao.getByName("meal plan") } returns
            com.kernel.ai.core.memory.entity.ListNameEntity(
                id = 12L, name = "Meal Plan", createdAt = 0L, updatedAt = 0L,
            )
        coEvery { listItemDao.getByList(12L) } returns listOf(
            ListItemEntity(id = 1L, listId = 12L, text = "Dinner", createdAt = 10L, updatedAt = 0L),
            ListItemEntity(id = 2L, listId = 12L, text = "Lunch", createdAt = 20L, updatedAt = 0L),
        )

        val result = handleIntent("get_list_items", mapOf("list_name" to "meal plan"))

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        assertEquals("Meal Plan (2 items):\n• Dinner\n• Lunch", reply.content)
        val preview = assertInstanceOf(ToolPresentation.ListPreview::class.java, reply.presentation)
        assertEquals("Meal Plan", preview.title)
        assertEquals(2, preview.totalCount)
        assertEquals(listOf("Lunch", "Dinner"), preview.items)
    }

    @Test
    fun `get_list_items resolves a differently-cased existing list instead of reporting it missing`() {
        stubMixedCaseMealPlan()
        coEvery { listItemDao.getByList(42L) } returns listOf(
            ListItemEntity(id = 7L, listId = 42L, text = "Dinner", createdAt = 0L, updatedAt = 0L),
        )

        val result = handleIntent("get_list_items", mapOf("list_name" to "meal plan"))

        assertFalse(
            result is SkillResult.Failure,
            "a list that resolves case-insensitively must not be reported as missing",
        )
        assertEquals("Meal Plan (1 item):\n• Dinner", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { listNameDao.getAll() }
    }

    @Test
    fun `get_list_items keeps a differently-cased existing empty list empty rather than missing`() {
        stubMixedCaseMealPlan()
        coEvery { listItemDao.getByList(42L) } returns emptyList()

        val result = handleIntent("get_list_items", mapOf("list_name" to "meal plan"))

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        assertEquals("Your Meal Plan is empty.", reply.content)
        coVerify(exactly = 1) { listNameDao.getAll() }
    }

    @Test
    fun `add_to_list targets existing mixed-case custom list without creating a collection`() {
        stubMixedCaseMealPlan()
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItem(42L, "Dessert", any(), any()) } returns 8L
        coEvery { listItemDao.getByList(42L) } returns emptyList()

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "add_to_list",
            mapOf("item" to "Dessert", "list_name" to "meal plan"),
        )

        assertEquals(
            "Added Dessert to your Meal Plan.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { mutations.addItem(42L, "Dessert", any(), any()) }
        coVerify(exactly = 0) { mutations.createCollection(any()) }
    }

    @Test
    fun `add_to_list accepts the run_intent items array shape`() {
        stubMixedCaseMealPlan()
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItems(42L, listOf("kiwi")) } returns listOf(8L)
        coEvery { listItemDao.getByList(42L) } returns emptyList()

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "add_to_list",
            mapOf("items" to """["kiwi"]""", "list_name" to "meal plan"),
        )

        assertEquals(
            "Added kiwi to your Meal Plan.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { mutations.addItems(42L, listOf("kiwi")) }
    }

    @Test
    fun `add_to_list with dictated items adds each item rather than the joined text`() {
        stubMixedCaseMealPlan()
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItems(42L, listOf("apples", "bread")) } returns listOf(8L, 9L)
        coEvery { listItemDao.getByList(42L) } returns emptyList()

        handleIntent(
            handlerWithListMutations(mutations),
            "add_to_list",
            mapOf("item" to "apples, bread", "items" to """["apples","bread"]""", "list_name" to "meal plan"),
        )

        coVerify(exactly = 1) { mutations.addItems(42L, listOf("apples", "bread")) }
        coVerify(exactly = 0) { mutations.addItems(42L, listOf("apples, bread")) }
    }

    @Test
    fun `add_to_list uses item when items parses to no items`() {
        stubMixedCaseMealPlan()
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { listItemDao.getByList(42L) } returns emptyList()

        handleIntent(
            handlerWithListMutations(mutations),
            "add_to_list",
            mapOf("item" to "milk", "items" to "[]", "list_name" to "meal plan"),
        )

        coVerify(exactly = 0) { mutations.addItems(any(), any()) }
        coVerify(exactly = 1) { mutations.addItem(42L, any(), any(), any()) }
    }

    @Test
    fun `add_to_list with one item text splits and or commas into separate items (#2511)`() {
        stubMixedCaseMealPlan()
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItems(42L, listOf("apples", "eggs")) } returns listOf(8L, 9L)
        coEvery { mutations.addItems(42L, listOf("milk", "eggs", "bread")) } returns listOf(8L, 9L, 10L)
        coEvery { listItemDao.getByList(42L) } returns emptyList()

        handleIntent(handlerWithListMutations(mutations), "add_to_list", mapOf("item" to "apples and eggs", "list_name" to "meal plan"))
        handleIntent(handlerWithListMutations(mutations), "add_to_list", mapOf("item" to "milk, eggs and bread", "list_name" to "meal plan"))

        coVerify(exactly = 1) { mutations.addItems(42L, listOf("apples", "eggs")) }
        coVerify(exactly = 1) { mutations.addItems(42L, listOf("milk", "eggs", "bread")) }
    }

    @Test
    fun `add_to_list keeps kept-together pairs as one item (#2511)`() {
        stubMixedCaseMealPlan()
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItems(42L, listOf("salt and pepper", "milk")) } returns listOf(8L, 9L)
        coEvery { listItemDao.getByList(42L) } returns emptyList()

        handleIntent(handlerWithListMutations(mutations), "add_to_list", mapOf("item" to "mac and cheese", "list_name" to "meal plan"))
        handleIntent(handlerWithListMutations(mutations), "add_to_list", mapOf("item" to "salt and pepper and milk", "list_name" to "meal plan"))

        coVerify(exactly = 1) { mutations.addItem(42L, any(), any(), any()) }
        coVerify(exactly = 1) { mutations.addItems(42L, listOf("salt and pepper", "milk")) }
    }

    @Test
    fun `every handled intent name reaches a dispatch branch`() {
        val unhandled = NativeIntentHandler.HANDLED_INTENT_NAMES.filter { name ->
            val result = handleIntent(name, emptyMap())
            result is SkillResult.Failure && result.technicalDetail?.startsWith("Unknown intent") == true
        }
        assertEquals(emptyList<String>(), unhandled)
    }

    @Test
    fun `add_to_list success is logged as a successful intent outcome`() {
        stubMixedCaseMealPlan()
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItem(42L, "Dessert", any(), any()) } returns 8L
        coEvery { listItemDao.getByList(42L) } returns emptyList()
        JandalEvents.install(java.io.File.createTempFile("jandal-intent-outcome", ".log"))

        val mark = System.nanoTime() % 999_999_999L
        JandalEvents.record("test", "mark", "id" to mark)
        val result = handleIntent(
            handlerWithListMutations(mutations),
            "add_to_list",
            mapOf("item" to "Dessert", "list_name" to "meal plan"),
        )
        JandalEvents.awaitWritesForTest()

        assertInstanceOf(SkillResult.DirectReply::class.java, result)
        JandalEvents.awaitWritesForTest()
        val exported = JandalEvents.exportLines()
        val line = exported.drop(exported.indexOfLast { " test mark " in it && "id=$mark" in it } + 1).last { " intent add_to_list " in it }
        assertTrue(line.contains("success=true"), line)
        assertTrue(line.contains("outcome=SUCCESS"), line)
    }

    @Test
    fun `add_to_list reports read-only Nextcloud mutation failure instead of success`() {
        stubMixedCaseMealPlan()
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItem(42L, "Dessert", any(), any()) } throws ListMutationBlockedException()

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "add_to_list",
            mapOf("item" to "Dessert", "list_name" to "meal plan"),
        )

        val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
        assertEquals("add_to_list", failure.skillName)
        assertEquals("This Nextcloud list is read-only; content changes are unavailable.", failure.error)
    }

    @Test
    fun `bulk add rejects unresolved pronouns without creating a list`() {
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        val unresolved = listOf("it", "that", "this", "them", "these", "those")

        unresolved.forEach { pronoun ->
            val result = handleIntent(
                handlerWithListMutations(mutations),
                "bulk_add_to_list",
                mapOf(
                    "items" to """["$pronoun"]""",
                    "list_name" to "unresolved pronoun test list",
                ),
            )

            val clarification = assertInstanceOf(SkillResult.DirectReply::class.java, result, pronoun)
            assertTrue(clarification.content.trim().endsWith("?"))
        }

        unresolved.forEach { pronoun ->
            val result = handleIntent(
                handlerWithListMutations(mutations),
                "bulk_add_to_list",
                mapOf("items" to """["coffee"]""", "list_name" to pronoun),
            )

            val clarification = assertInstanceOf(SkillResult.DirectReply::class.java, result, pronoun)
            assertTrue(clarification.content.trim().endsWith("?"))
        }

        coVerify(exactly = 0) { mutations.createCollection(any()) }
        coVerify(exactly = 0) { mutations.addItems(any(), any()) }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
        coVerify(exactly = 0) { listItemDao.insert(any()) }
    }

    @Test
    fun `add to list rejects unresolved pronoun list names without creating a list`() {
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        val unresolved = listOf("it", "that", "this", "them", "these", "those")

        unresolved.forEach { pronoun ->
            val result = handleIntent(
                handlerWithListMutations(mutations),
                "add_to_list",
                mapOf("item" to "coffee", "list_name" to pronoun),
            )

            val clarification = assertInstanceOf(SkillResult.DirectReply::class.java, result, pronoun)
            assertTrue(clarification.content.trim().endsWith("?"))
        }

        unresolved.forEach { pronoun ->
            val result = handleIntent(
                handlerWithListMutations(mutations),
                "add_to_list",
                mapOf(
                    "item" to "coffee",
                    "list_name" to "shopping list",
                    "list_name_for_creation" to pronoun,
                ),
            )

            val clarification = assertInstanceOf(SkillResult.DirectReply::class.java, result, pronoun)
            assertTrue(clarification.content.trim().endsWith("?"))
        }

        coVerify(exactly = 0) { mutations.createCollection(any()) }
        coVerify(exactly = 0) { mutations.addItem(any(), any(), any(), any()) }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
        coVerify(exactly = 0) { listItemDao.insert(any()) }
    }

    @Test
    fun `bulk_add_to_list targets existing mixed-case custom list without creating a collection`() {
        stubMixedCaseMealPlan()
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItems(42L, listOf("Dessert", "Coffee")) } returns listOf(8L, 9L)
        coEvery { listItemDao.getByList(42L) } returns emptyList()

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "bulk_add_to_list",
            mapOf("items" to """["Dessert","Coffee"]""", "list_name" to "meal plan"),
        )

        assertEquals(
            "Added Dessert and Coffee to your Meal Plan.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { mutations.addItems(42L, listOf("Dessert", "Coffee")) }
        coVerify(exactly = 0) { mutations.createCollection(any()) }
    }

    @Test
    fun `remove_from_list cancels the removed item's reminder`() {
        stubMixedCaseMealPlan()
        val item = ListItemEntity(id = 8L, listId = 42L, text = "Dessert", createdAt = 0L, updatedAt = 0L)
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(8L) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()
        coEvery { listItemDao.getByList(42L) } returnsMany listOf(listOf(item), emptyList())

        handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "dessert", "list_name" to "meal plan"),
        )

        verify(exactly = 1) { listNotificationScheduler.cancel(8L) }
    }

    @Test
    fun `remove_from_list targets existing mixed-case custom list`() {
        stubMixedCaseMealPlan()
        val item = ListItemEntity(id = 8L, listId = 42L, text = "Dessert", createdAt = 0L, updatedAt = 0L)
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(8L) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()
        coEvery { listItemDao.getByList(42L) } returnsMany listOf(listOf(item), emptyList())

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "dessert", "list_name" to "meal plan"),
        )

        assertEquals(
            "Removed Dessert from your Meal Plan.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { mutations.deleteItem(8L) }
        coVerify(exactly = 0) { mutations.createCollection(any()) }
    }

    @Test
    fun `create_list does not create case-variant duplicate for existing custom list`() {
        stubMixedCaseMealPlan()
        val mutations = mockk<ListMutationRepository>(relaxed = true)

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "create_list",
            mapOf("list_name" to "meal plan"),
        )

        assertEquals(
            "Created list \"Meal Plan\".",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 0) { mutations.createCollection(any()) }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
    }

    @Test
    fun `create_list rejects anaphoric and prepositional list names`() {
        val mutations = mockk<ListMutationRepository>(relaxed = true)

        listOf("it to my shopping", "that groceries", "them", "to my shopping").forEach { name ->
            val result = handleIntent(
                handlerWithListMutations(mutations),
                "create_list",
                mapOf("list_name" to name),
            )

            assertInstanceOf(SkillResult.Failure::class.java, result, name)
        }

        coVerify(exactly = 0) { mutations.createCollection(any()) }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
    }

    @Test
    fun `create_list prefers active case-insensitive list over exact tombstone`() {
        val activeList = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 42L,
            name = "Meal Plan",
            canonicalTitle = "Meal Plan",
            collectionId = "nextcloud-meal-plan",
        )
        val deletedTombstone = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 99L,
            name = "meal plan",
            canonicalTitle = "meal plan",
            archivedAt = 1L,
            collectionId = "deleted-meal-plan",
            lifecycle = "DELETED",
        )
        coEvery { listNameDao.getByName("meal plan") } returns null
        coEvery { listNameDao.getAll() } returns listOf(activeList)
        coEvery { listNameDao.getByNameAnyLifecycle("meal plan") } returns deletedTombstone

        val mutations = mockk<ListMutationRepository>(relaxed = true)
        val result = handleIntent(
            handlerWithListMutations(mutations),
            "create_list",
            mapOf("list_name" to "meal plan"),
        )

        assertEquals(
            "Created list \"Meal Plan\".",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { listNameDao.getAll() }
        coVerify(exactly = 0) { listNameDao.getByNameAnyLifecycle("meal plan") }
        coVerify(exactly = 0) { listNameDao.getByNameAnyLifecycleIgnoreCase("meal plan") }
        coVerify(exactly = 0) { mutations.createCollection(any()) }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
    }

    @Test
    fun `shopping and todo aliases keep their canonical list names`() {
        val shoppingList = com.kernel.ai.core.memory.entity.ListNameEntity(id = 1L, name = "shopping list")
        val todoList = com.kernel.ai.core.memory.entity.ListNameEntity(id = 2L, name = "to-do list")
        coEvery { listNameDao.getByName("shopping list") } returns shoppingList
        coEvery { listNameDao.getByName("to-do list") } returns todoList
        coEvery { listNameDao.getAll() } returns listOf(shoppingList, todoList)
        coEvery { listItemDao.getByList(1L) } returns emptyList()
        coEvery { listItemDao.getByList(2L) } returns emptyList()

        val shopping = handleIntent("get_list_items", mapOf("list_name" to "grocery"))
        val todo = handleIntent("get_list_items", mapOf("list_name" to "todo"))

        assertEquals("Your shopping list is empty.", (shopping as SkillResult.DirectReply).content)
        assertEquals("Your to-do list is empty.", (todo as SkillResult.DirectReply).content)
    }

    @Test
    fun `bulk_add_to_list adds every item when the tool call arrives as JSON`() {
        coEvery { listNameDao.getByName("shopping list") } returns com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 1L, name = "shopping list", createdAt = 0L, updatedAt = 0L,
        )
        coEvery { listItemDao.getByList(1L) } returns emptyList()
        val registry = mockk<SkillRegistry>()
        every { registry.get("run_intent") } returns RunIntentSkill(handler)
        val toolSet = KernelAIToolSet(object : dagger.Lazy<SkillRegistry> {
            override fun get(): SkillRegistry = registry
        })

        val reply = toolSet.runIntent(
            "bulk_add_to_list",
            """{"items":["milk","eggs"],"list_name":"shopping"}""",
        )

        assertFalse(reply["status"] == "error", "tool call rejected: $reply")
        coVerify(exactly = 1) { listItemDao.insert(match { it.listId == 1L && it.text == "milk" }) }
        coVerify(exactly = 1) { listItemDao.insert(match { it.listId == 1L && it.text == "eggs" }) }
    }

    @Test
    fun `intent names wrapped in quotes, backticks or invisible characters still dispatch`() {
        coEvery { listNameDao.getByName("shopping list") } returns com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 1L, name = "shopping list", createdAt = 0L, updatedAt = 0L,
        )
        coEvery { listItemDao.getByList(1L) } returns emptyList()
        listOf(
            "\"bulk_add_to_list\"",
            "`bulk_add_to_list`",
            "\u200Bbulk_add_to_list\u200B",
            "bulk_add_to_list\uFEFF",
        ).forEach { raw ->
            assertEquals("bulk_add_to_list", KernelAIToolSet.resolveRunIntentName(raw), raw)
            val result = handleIntent(raw, mapOf("items" to "[\"milk\",\"eggs\"]", "list_name" to "shopping"))
            assertInstanceOf(SkillResult.DirectReply::class.java, result, raw)
        }
    }

    @Test
    fun `every intent name advertised to the model is registered and dispatchable`() {
        val advertised = mutableMapOf<String, String>()
        fun collect(source: String, names: List<String>) {
            assertTrue(names.isNotEmpty(), "$source advertises no intent names: extractor broken or source moved")
            names.forEach { advertised.putIfAbsent(it, source) }
        }
        fun namesIn(vararg texts: String): List<String> =
            texts.flatMap { text ->
                INTENT_IDENTIFIER_RE.findAll(text).map { it.value }.filterNot { it in NON_INTENT_IDENTIFIERS }
            }

        val runIntent = RunIntentSkill(handler)
        collect(
            "RunIntentSkill.schema",
            runIntent.schema.parameters.getValue("intent_name").enum.orEmpty(),
        )
        collect(
            "RunIntentSkill",
            namesIn(
                runIntent.description,
                runIntent.fullInstructions,
                runIntent.compactInstructions,
                runIntent.examples.joinToString("\n"),
            ),
        )
        val mealPlanner = MealPlannerSkill()
        collect(
            "MealPlannerSkill",
            namesIn(mealPlanner.description, mealPlanner.fullInstructions, mealPlanner.examples.joinToString("\n")),
        )
        val saveMemory = SaveMemorySkill(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        collect("SaveMemorySkill", namesIn(saveMemory.description, saveMemory.fullInstructions))
        val toolTexts = KernelAIToolSet::class.java.declaredMethods
            .filter { it.isAnnotationPresent(com.google.ai.edge.litertlm.Tool::class.java) }
            .flatMap { method ->
                listOf(method.getAnnotation(com.google.ai.edge.litertlm.Tool::class.java).description) +
                    method.parameterAnnotations.flatMap { annotations ->
                        annotations.filterIsInstance<ToolParam>().map { it.description }
                    }
            }
        collect("KernelAIToolSet", namesIn(*toolTexts.toTypedArray()))

        assertTrue(advertised.keys.containsAll(listOf("bulk_add_to_list", "add_to_list")))
        val unregistered = advertised.keys.filter { it !in NativeIntentHandler.KNOWN_INTENTS }
        assertEquals(emptyList<String>(), unregistered, "Advertised but not registered, by source: $advertised")
        val notDispatchable = advertised.keys.filter { name ->
            val result = handleIntent(name, emptyMap())
            result is SkillResult.Failure && result.technicalDetail?.startsWith("Unknown intent:") == true
        }
        assertEquals(emptyList<String>(), notDispatchable, "Advertised but not dispatchable, by source: $advertised")
    }

    private val INTENT_IDENTIFIER_RE = Regex("""[a-z]+(?:_[a-z0-9]+)+""")
    private val NON_INTENT_IDENTIFIERS = setOf(
        // Skill and tool names, not run_intent intents.
        "load_skill", "run_intent", "run_js", "search_memory", "save_memory", "get_weather_gps",
        "get_system_info", "query_wikipedia", "meal_planner",
        // Tool and skill parameter names, and parameter values quoted in descriptions.
        "intent_name", "list_name", "list_name_for_creation", "duration_seconds", "duration_minutes",
        "this_week", "next_week", "is_percent", "app_name", "target_date", "from_date", "from_unit",
        "to_unit", "skill_name", "old_time",
    )

    @Test
    fun `shopping list aliases resolve to the same stored list`() {
        val shoppingList = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 1L, name = "shopping list", createdAt = 0L, updatedAt = 0L,
        )
        coEvery { listNameDao.getByName("shopping list") } returns shoppingList
        coEvery { listNameDao.getAll() } returns listOf(shoppingList)
        coEvery { listItemDao.getByList(1L) } returnsMany
            listOf(
                emptyList(),
                listOf(ListItemEntity(listId = 1L, text = "milk", createdAt = 0L, updatedAt = 0L)),
            )

        val addResult = handleIntent("add_to_list", mapOf(
            "item" to "milk",
            "list_name" to "shopping list",
        ))
        val readResult = handleIntent("get_list_items", mapOf("list_name" to "shopping"))

        assertEquals(
            SkillResult.DirectReply(
                "Added milk to your shopping list.",
                presentation = addResult.let { (it as SkillResult.DirectReply).presentation },
                spokenSummary = "Added milk to your shopping list.",
            ),
            addResult,
        )
        assertEquals(
            SkillResult.DirectReply(
                "shopping list (1 item):\n• milk",
                presentation = readResult.let { (it as SkillResult.DirectReply).presentation },
                spokenSummary = "Your shopping list has 1 item: milk.",
            ),
            readResult,
        )
        coVerify(exactly = 2) { listItemDao.getByList(1L) }
    }

    @Test
    fun `shopping list descriptor resolves the existing Shopping collection`() {
        val shopping = com.kernel.ai.core.memory.entity.ListNameEntity(id = 7L, name = "Shopping")
        coEvery { listNameDao.getAll() } returns listOf(shopping)
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItem(7L, "lactose-free yoghurt", any(), any()) } returns 31L
        coEvery { listItemDao.getByList(7L) } returns emptyList()

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "add_to_list",
            mapOf("item" to "lactose-free yoghurt", "list_name" to "shopping list"),
        )
        val groceryAlias = handleIntent("get_list_items", mapOf("list_name" to "grocery list"))

        assertEquals("Added lactose-free yoghurt to your Shopping.", (result as SkillResult.DirectReply).content)
        assertEquals("Your Shopping is empty.", (groceryAlias as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { mutations.addItem(7L, "lactose-free yoghurt", any(), any()) }
        coVerify(exactly = 0) { mutations.createCollection(any()) }
    }

    @Test
    fun `Meal Plan list descriptor targets the bound collection for add read and remove`() {
        val mealPlan = syncedMealPlan()
        val item = ListItemEntity(id = 8L, listId = 42L, text = "Dessert", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getAll() } returns listOf(mealPlan)
        coEvery { listItemDao.getByList(42L) } returnsMany listOf(
            listOf(item),
            listOf(item),
            listOf(item),
            emptyList(),
        )
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItem(42L, "Dessert", any(), any()) } returns 8L
        coEvery { mutations.deleteItem(8L) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()

        val add = handleIntent(
            handlerWithListMutations(mutations),
            "add_to_list",
            mapOf("item" to "Dessert", "list_name" to "Meal Plan list"),
        )
        val read = handleIntent("get_list_items", mapOf("list_name" to "meal plan list"))
        val remove = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "dessert", "list_name" to "Meal Plan list"),
        )

        assertEquals("Added Dessert to your Meal Plan.", (add as SkillResult.DirectReply).content)
        assertEquals("Meal Plan (1 item):\n• Dessert", (read as SkillResult.DirectReply).content)
        assertEquals("Removed Dessert from your Meal Plan.", (remove as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { mutations.addItem(42L, "Dessert", any(), any()) }
        coVerify(exactly = 1) { mutations.deleteItem(8L) }
        coVerify(exactly = 0) { mutations.createCollection(any()) }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
    }

    @Test
    fun `bulk add resolves arbitrary list descriptor to the existing collection`() {
        val hierarchy = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 73L,
            name = "Test hierarchy",
            collectionId = "nextcloud-test-hierarchy",
        )
        coEvery { listNameDao.getAll() } returns listOf(hierarchy)
        coEvery { listItemDao.getByList(73L) } returns emptyList()
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItems(73L, listOf("Pens", "Paper")) } returns listOf(18L, 19L)

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "bulk_add_to_list",
            mapOf("items" to """["Pens","Paper"]""", "list_name" to "Test hierarchy list"),
        )

        assertEquals(
            "Added Pens and Paper to your Test hierarchy.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { mutations.addItems(73L, listOf("Pens", "Paper")) }
        coVerify(exactly = 0) { mutations.createCollection(any()) }
    }

    @Test
    fun `bulk add of six items keeps the full sentence on screen and when spoken`() {
        val hierarchy = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 73L,
            name = "Test hierarchy",
            collectionId = "nextcloud-test-hierarchy",
        )
        coEvery { listNameDao.getAll() } returns listOf(hierarchy)
        coEvery { listItemDao.getByList(73L) } returns emptyList()
        val items = listOf("Pens", "Paper", "Glue", "Tape", "Scissors", "Stapler")
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItems(73L, items) } returns items.indices.map { it.toLong() + 18L }

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "bulk_add_to_list",
            mapOf("items" to """["Pens","Paper","Glue","Tape","Scissors","Stapler"]""", "list_name" to "Test hierarchy list"),
        ) as SkillResult.DirectReply

        assertEquals("Added Pens, Paper, Glue, Tape, Scissors and Stapler to your Test hierarchy.", result.content)
        assertEquals("Added Pens, Paper, Glue, Tape, Scissors and Stapler to your Test hierarchy.", result.spokenSummary)
    }

    @Test
    fun `remove of an item not on the list replies with a natural not-found sentence`() {
        val hierarchy = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 73L,
            name = "Test hierarchy",
            collectionId = "nextcloud-test-hierarchy",
        )
        coEvery { listNameDao.getAll() } returns listOf(hierarchy)
        coEvery { listItemDao.getByList(73L) } returns emptyList()
        val mutations = mockk<ListMutationRepository>(relaxed = true)

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "eggs", "list_name" to "Test hierarchy list"),
        )

        assertEquals(
            "I couldn't find eggs in your Test hierarchy.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 0) { mutations.deleteItem(any()) }
    }

    @Test
    fun `add_reminder keeps the wall-clock hour across the NZ DST start`() {
        // Sat 26 Sep 2026 is NZST (+12). Mon 28 Sep is NZDT (+13), after the 27 Sep change. 09:00 must stay 09:00 on the wall clock.
        val auckland = java.time.ZoneId.of("Pacific/Auckland")
        val fixed = java.time.Clock.fixed(java.time.ZonedDateTime.of(2026, 9, 26, 10, 0, 0, 0, auckland).toInstant(), auckland)
        val mutations = mockk<ListMutationRepository>()
        coEvery { listNameDao.getByName(any()) } returns null
        coEvery { listNameDao.getByNameIgnoreCase(any()) } returns null
        coEvery { mutations.createCollection(any()) } returns 1L
        coEvery { mutations.addItem(any(), any(), any(), any()) } returns 5L

        handleIntent(
            handlerWithListMutations(mutations, fixed),
            "add_reminder",
            mapOf("item" to "call mum", "day" to "monday", "time" to "09:00"),
        )

        val monday9am = java.time.ZonedDateTime.of(2026, 9, 28, 9, 0, 0, 0, auckland).toInstant().toEpochMilli()
        coVerify(exactly = 1) { mutations.addItem(1L, "call mum", monday9am, monday9am) }
    }

    @Test
    fun `remove_from_list falls back to the to-do list when the reminders list has no match`() {
        val reminders = com.kernel.ai.core.memory.entity.ListNameEntity(id = 1L, name = "reminders", createdAt = 0L, updatedAt = 0L)
        val todo = com.kernel.ai.core.memory.entity.ListNameEntity(id = 2L, name = "to-do list", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getByName(any()) } returns null
        coEvery { listNameDao.getAll() } returns listOf(reminders, todo)
        val reminder = ListItemEntity(id = 9L, listId = 2L, text = "Walk the dog", createdAt = 0L, updatedAt = 0L, notificationTime = 1_700_000_000_000L)
        coEvery { listItemDao.getByList(1L) } returns emptyList()
        coEvery { listItemDao.getByList(2L) } returnsMany listOf(listOf(reminder), emptyList())
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(9L) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "walk the dog", "list_name" to "reminders list", "fallback_list_name" to "to-do list"),
        )

        assertEquals(
            "Removed Walk the dog from your to-do list.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { mutations.deleteItem(9L) }
    }

    @Test
    fun `remove_from_list prefers the reminders list over the to-do list for the same item`() {
        val reminders = com.kernel.ai.core.memory.entity.ListNameEntity(id = 1L, name = "reminders", createdAt = 0L, updatedAt = 0L)
        val todo = com.kernel.ai.core.memory.entity.ListNameEntity(id = 2L, name = "to-do list", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getByName(any()) } returns null
        coEvery { listNameDao.getAll() } returns listOf(reminders, todo)
        val reminderItem = ListItemEntity(id = 7L, listId = 1L, text = "Walk the dog", createdAt = 0L, updatedAt = 0L)
        val todoItem = ListItemEntity(id = 9L, listId = 2L, text = "Walk the dog", createdAt = 0L, updatedAt = 0L)
        coEvery { listItemDao.getByList(1L) } returnsMany listOf(listOf(reminderItem), emptyList())
        coEvery { listItemDao.getByList(2L) } returns listOf(todoItem)
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(7L) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "walk the dog", "list_name" to "reminders list", "fallback_list_name" to "to-do list"),
        )

        assertEquals(
            "Removed Walk the dog from your reminders.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { mutations.deleteItem(7L) }
        coVerify(exactly = 0) { mutations.deleteItem(9L) }
    }

    @Test
    fun `remove_from_list never removes a to-do item that is not a reminder for it, a or dog`() {
        val reminders = com.kernel.ai.core.memory.entity.ListNameEntity(id = 1L, name = "reminders", createdAt = 0L, updatedAt = 0L)
        val todo = com.kernel.ai.core.memory.entity.ListNameEntity(id = 2L, name = "to-do list", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getByName(any()) } returns null
        coEvery { listNameDao.getAll() } returns listOf(reminders, todo)
        coEvery { listItemDao.getByList(1L) } returns emptyList()
        coEvery { listItemDao.getByList(2L) } returns listOf(
            ListItemEntity(id = 4L, listId = 2L, text = "Buy a dog", createdAt = 0L, updatedAt = 0L),
            ListItemEntity(id = 5L, listId = 2L, text = "Visit the vet", createdAt = 0L, updatedAt = 0L),
        )
        val mutations = mockk<ListMutationRepository>(relaxed = true)

        for (item in listOf("it", "a", "dog")) {
            val result = handleIntent(
                handlerWithListMutations(mutations),
                "remove_from_list",
                mapOf("item" to item, "list_name" to "reminders list", "fallback_list_name" to "to-do list"),
            )
            assertEquals(
                "I couldn't find $item in your reminders.",
                (result as SkillResult.DirectReply).content,
            )
        }
        coVerify(exactly = 0) { mutations.deleteItem(any()) }
    }

    @Test
    fun `remove_from_list takes an exact to-do reminder before a substring match in the reminders list`() {
        val reminders = com.kernel.ai.core.memory.entity.ListNameEntity(id = 1L, name = "reminders", createdAt = 0L, updatedAt = 0L)
        val todo = com.kernel.ai.core.memory.entity.ListNameEntity(id = 2L, name = "to-do list", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getByName(any()) } returns null
        coEvery { listNameDao.getAll() } returns listOf(reminders, todo)
        val substringMatch = ListItemEntity(id = 7L, listId = 1L, text = "Walk the dog and feed the cat", createdAt = 0L, updatedAt = 0L)
        val exactReminder = ListItemEntity(
            id = 9L,
            listId = 2L,
            text = "Walk the dog",
            createdAt = 0L,
            updatedAt = 0L,
            notificationTime = 1_700_000_000_000L,
        )
        coEvery { listItemDao.getByList(1L) } returns listOf(substringMatch)
        coEvery { listItemDao.getByList(2L) } returnsMany listOf(listOf(exactReminder), emptyList())
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(9L) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "walk the dog", "list_name" to "reminders list", "fallback_list_name" to "to-do list"),
        )

        assertEquals(
            "Removed Walk the dog from your to-do list.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { mutations.deleteItem(9L) }
        coVerify(exactly = 0) { mutations.deleteItem(7L) }
    }

    @Test
    fun `remove_from_list does not resolve the fallback list when the reminders list has an exact match`() {
        val reminders = com.kernel.ai.core.memory.entity.ListNameEntity(id = 1L, name = "reminders", createdAt = 0L, updatedAt = 0L)
        val todoA = com.kernel.ai.core.memory.entity.ListNameEntity(id = 2L, name = "to-do list", createdAt = 0L, updatedAt = 0L)
        val todoB = com.kernel.ai.core.memory.entity.ListNameEntity(id = 3L, name = "To-Do List", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getByName(any()) } returns null
        coEvery { listNameDao.getAll() } returns listOf(reminders, todoA, todoB)
        val reminderItem = ListItemEntity(id = 7L, listId = 1L, text = "Walk the dog", createdAt = 0L, updatedAt = 0L)
        coEvery { listItemDao.getByList(1L) } returnsMany listOf(listOf(reminderItem), emptyList())
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(7L) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "walk the dog", "list_name" to "reminders list", "fallback_list_name" to "to-do list"),
        )

        assertEquals(
            "Removed Walk the dog from your reminders.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { mutations.deleteItem(7L) }
    }

    // #2747 — "delete the reminder to call the vet" after add_reminder made the reminder as a to-do item with a time.

    private fun reminderFixtures(vararg todoItems: ListItemEntity) {
        val todo = com.kernel.ai.core.memory.entity.ListNameEntity(id = 2L, name = "to-do list", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getByName(any()) } returns null
        coEvery { listNameDao.getAll() } returns listOf(todo)
        coEvery { listItemDao.getByList(2L) } returnsMany listOf(todoItems.toList(), emptyList())
    }

    @Test
    fun `remove_from_list finds an add_reminder reminder by name with no fallback list and cancels its notification`() {
        val reminder = ListItemEntity(id = 11L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = 1_700_000_000_000L)
        reminderFixtures(reminder)
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(11L) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "call the vet", "list_name" to "reminders"),
        )

        assertEquals("Removed call the vet from your to-do list.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { mutations.deleteItem(11L) }
        verify(exactly = 1) { listNotificationScheduler.cancel(11L) }
    }

    @Test
    fun `remove_from_list matches a reminder case-insensitively and ignores a leading to`() {
        val reminder = ListItemEntity(id = 12L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = 1_700_000_000_000L)
        reminderFixtures(reminder)
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(12L) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()

        handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "To Call The Vet", "list_name" to "reminders list", "fallback_list_name" to "to-do list"),
        )

        coVerify(exactly = 1) { mutations.deleteItem(12L) }
    }

    @Test
    fun `remove_from_list asks which reminder when two reminders share the text`() {
        val first = ListItemEntity(id = 13L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 17, 9, 0)))
        val second = ListItemEntity(id = 14L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 18, 9, 0)))
        reminderFixtures(first, second)
        val mutations = mockk<ListMutationRepository>(relaxed = true)

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "call the vet", "list_name" to "reminders"),
        )

        // #2789 — the which-one reply opens a slot listing the candidates; #2756 — the dates differ, so each choice names its day.
        val question = result as SkillResult.SlotQuestion
        assertEquals(
            "I found more than one reminder for \"call the vet\". Which one did you mean? Thursday 9:00 am or Friday 9:00 am",
            question.request.promptMessage,
        )
        coVerify(exactly = 0) { mutations.deleteItem(any()) }
        verify(exactly = 0) { listNotificationScheduler.cancel(any()) }
    }

    @Test
    fun `remove_from_list says not found when no reminder matches, as before`() {
        reminderFixtures(ListItemEntity(id = 15L, listId = 2L, text = "Walk the dog", createdAt = 0L, updatedAt = 0L, notificationTime = 1_700_000_000_000L))
        val mutations = mockk<ListMutationRepository>(relaxed = true)

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "call the vet", "list_name" to "reminders"),
        )

        assertEquals("I couldn't find call the vet in your reminders.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 0) { mutations.deleteItem(any()) }
    }

    @Test
    fun `remove_from_list never removes an ordinary to-do item without a reminder time for a reminder removal`() {
        reminderFixtures(ListItemEntity(id = 16L, listId = 2L, text = "Call the vet", createdAt = 0L, updatedAt = 0L))
        val mutations = mockk<ListMutationRepository>(relaxed = true)

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "call the vet", "list_name" to "reminders"),
        )

        assertEquals("I couldn't find call the vet in your reminders.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 0) { mutations.deleteItem(any()) }
    }

    // #2756 — a trailing time or day on the removal item picks between reminders of the same name.

    private fun epochOf(dateTime: LocalDateTime): Long =
        dateTime.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun vetRemindersFixture(vararg reminders: ListItemEntity) {
        val todo = com.kernel.ai.core.memory.entity.ListNameEntity(id = 2L, name = "to-do list", createdAt = 0L, updatedAt = 0L)
        coEvery { listNameDao.getByName(any()) } returns null
        coEvery { listNameDao.getAll() } returns listOf(todo)
        coEvery { listItemDao.getByList(2L) } returns reminders.toList()
    }

    @Test
    fun `remove_from_list picks the 7am vet reminder for at 7 and the 5pm one for at 5pm or 24-hour time`() {
        val morning = ListItemEntity(id = 21L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 16, 7, 0)))
        val evening = ListItemEntity(id = 22L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 16, 17, 0)))
        vetRemindersFixture(morning, evening)
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(any()) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()

        for (item in listOf("call the vet at 7", "call the vet at 5pm", "call the vet at 17:00")) {
            handleIntent(
                handlerWithListMutations(mutations),
                "remove_from_list",
                mapOf("item" to item, "list_name" to "reminders"),
            )
        }

        coVerify(exactly = 1) { mutations.deleteItem(21L) }
        coVerify(exactly = 2) { mutations.deleteItem(22L) }
    }

    @Test
    fun `remove_from_list picks a vet reminder by trailing tomorrow or on Friday when the days differ`() {
        val clock = java.time.Clock.fixed(
            java.time.Instant.ofEpochMilli(epochOf(LocalDateTime.of(2026, 12, 16, 12, 0))),
            java.time.ZoneId.systemDefault(),
        )
        val tomorrow = ListItemEntity(id = 23L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 17, 9, 0)))
        val friday = ListItemEntity(id = 24L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 18, 9, 0)))
        vetRemindersFixture(tomorrow, friday)
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(any()) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()

        handleIntent(
            handlerWithListMutations(mutations, clock),
            "remove_from_list",
            mapOf("item" to "call the vet tomorrow", "list_name" to "reminders"),
        )
        handleIntent(
            handlerWithListMutations(mutations, clock),
            "remove_from_list",
            mapOf("item" to "call the vet on Friday", "list_name" to "reminders"),
        )

        coVerify(exactly = 1) { mutations.deleteItem(23L) }
        coVerify(exactly = 1) { mutations.deleteItem(24L) }
    }

    @Test
    fun `remove_from_list reports the actual time when a single vet reminder does not match the requested time`() {
        val reminder = ListItemEntity(id = 25L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 16, 7, 0)))
        vetRemindersFixture(reminder)
        val mutations = mockk<ListMutationRepository>(relaxed = true)

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "call the vet at 5pm", "list_name" to "reminders"),
        )

        val content = (result as SkillResult.DirectReply).content
        val actualTime = JandalDateTimeFormat.formatTime(LocalTime.of(7, 0), DateTimeDisplaySettings.current())
        assertTrue(content.contains(actualTime), "reply must state the reminder's actual time: $content")
        assertFalse(content.contains("couldn't find"))
        coVerify(exactly = 0) { mutations.deleteItem(any()) }
    }

    @Test
    fun `remove_from_list says not found for a trailing time with no matching name and deletes nothing`() {
        vetRemindersFixture(ListItemEntity(id = 26L, listId = 2L, text = "Walk the dog", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 16, 7, 0))))
        val mutations = mockk<ListMutationRepository>(relaxed = true)

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "call the vet at 9", "list_name" to "reminders"),
        )

        assertEquals("I couldn't find call the vet at 9 in your reminders.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 0) { mutations.deleteItem(any()) }
    }

    @Test
    fun `remove_from_list asks which reminder when a bare hour matches both the am and the pm one`() {
        val morning = ListItemEntity(id = 28L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 16, 7, 0)))
        val evening = ListItemEntity(id = 29L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 16, 19, 0)))
        vetRemindersFixture(morning, evening)
        val mutations = mockk<ListMutationRepository>(relaxed = true)

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "call the vet at 7", "list_name" to "reminders"),
        )

        // #2789 — the which-one reply opens a slot; #2756 review — a bare hour matches the am and the pm hour, so both remain.
        val question = result as SkillResult.SlotQuestion
        assertEquals(
            "I found more than one reminder for \"call the vet\". Which one did you mean? 7:00 am or 7:00 pm",
            question.request.promptMessage,
        )
        coVerify(exactly = 0) { mutations.deleteItem(any()) }
    }

    @Test
    fun `remove_from_list removes the reminder a which-one answer selected`() {
        val first = ListItemEntity(id = 13L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 17, 9, 0)))
        val second = ListItemEntity(id = 14L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 18, 9, 0)))
        vetRemindersFixture(first, second)
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(13L) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()
        coEvery { listNameDao.getById(2L) } returns com.kernel.ai.core.memory.entity.ListNameEntity(id = 2L, name = "to-do list", createdAt = 0L, updatedAt = 0L)
        coEvery { listItemDao.getById(13L) } returns first

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf(
                "item" to "call the vet",
                "list_name" to "reminders",
                "which_reminder_selection" to "[13]",
                "which_reminder_list_id" to "2",
            ),
        )

        // #2789 — the slot answer resolved to one reminder: remove exactly it, no re-matching.
        assertEquals("Removed call the vet from your to-do list.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { mutations.deleteItem(13L) }
        coVerify(exactly = 0) { mutations.deleteItem(14L) }
    }

    @Test
    fun `remove_from_list removes both reminders when the which-one answer is both`() {
        val first = ListItemEntity(id = 13L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 17, 9, 0)))
        val second = ListItemEntity(id = 14L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 18, 9, 0)))
        vetRemindersFixture(first, second)
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(any()) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()
        coEvery { listNameDao.getById(2L) } returns com.kernel.ai.core.memory.entity.ListNameEntity(id = 2L, name = "to-do list", createdAt = 0L, updatedAt = 0L)
        coEvery { listItemDao.getById(13L) } returns first
        coEvery { listItemDao.getById(14L) } returns second

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf(
                "item" to "call the vet",
                "list_name" to "reminders",
                "which_reminder_selection" to "[13,14]",
                "which_reminder_list_id" to "2",
            ),
        )

        // #2789 — "both" removes every candidate.
        assertEquals("Removed both from your to-do list.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { mutations.deleteItem(13L) }
        coVerify(exactly = 1) { mutations.deleteItem(14L) }
    }

    @Test
    fun `remove_from_list adds the date when two reminders share a weekday in different weeks`() {
        val first = ListItemEntity(id = 31L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 17, 9, 0)))
        val second = ListItemEntity(id = 32L, listId = 2L, text = "call the vet", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 24, 9, 0)))
        vetRemindersFixture(first, second)
        val mutations = mockk<ListMutationRepository>(relaxed = true)

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "call the vet", "list_name" to "reminders"),
        )

        // #2789 review — the same weekday in different weeks gets identical labels, so the date is added.
        val style = DateTimeDisplaySettings.current()
        val firstDate = JandalDateTimeFormat.formatDayMonth(LocalDate.of(2026, 12, 17), style)
        val secondDate = JandalDateTimeFormat.formatDayMonth(LocalDate.of(2026, 12, 24), style)
        val question = result as SkillResult.SlotQuestion
        assertEquals(
            "I found more than one reminder for \"call the vet\". Which one did you mean? " +
                "Thursday 9:00 am ($firstDate) or Thursday 9:00 am ($secondDate)",
            question.request.promptMessage,
        )
    }

    @Test
    fun `remove_from_list splits every candidate form so an article-stripped name still matches`() {
        val reminder = ListItemEntity(id = 30L, listId = 2L, text = "call", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 16, 7, 0)))
        vetRemindersFixture(reminder)
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(30L) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "a call at 7", "list_name" to "reminders"),
        )

        // #2756 review — the article-stripped form "call at 7" must survive the split as a name term.
        assertEquals("Removed call from your to-do list.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { mutations.deleteItem(30L) }
    }

    @Test
    fun `remove_from_list keeps a reminder genuinely named meeting at 7 intact`() {
        val reminder = ListItemEntity(id = 27L, listId = 2L, text = "meeting at 7", createdAt = 0L, updatedAt = 0L, notificationTime = epochOf(LocalDateTime.of(2026, 12, 16, 7, 0)))
        vetRemindersFixture(reminder)
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.deleteItem(27L) } returns com.kernel.ai.core.memory.lists.CheckedStateMutation()

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "remove_from_list",
            mapOf("item" to "meeting at 7", "list_name" to "reminders"),
        )

        assertEquals("Removed meeting at 7 from your to-do list.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { mutations.deleteItem(27L) }
    }

    @Test
    fun `reading a long list speaks a summary instead of every bullet`() {
        val hierarchy = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 73L,
            name = "Test hierarchy",
            collectionId = "nextcloud-test-hierarchy",
        )
        coEvery { listNameDao.getAll() } returns listOf(hierarchy)
        val rows = listOf("Pens", "Paper", "Glue", "Tape", "Scissors", "Stapler", "Ruler", "Chalk", "Paint", "Brush")
            .mapIndexed { index, text ->
                ListItemEntity(id = index.toLong(), listId = 73L, text = text, createdAt = 0L, updatedAt = 0L)
            }
        coEvery { listItemDao.getByList(73L) } returns rows

        val result = handleIntent("get_list_items", mapOf("list_name" to "Test hierarchy list")) as SkillResult.DirectReply

        assertEquals(
            "Your Test hierarchy has 10 items: Pens, Paper, Glue, Tape, Scissors, Stapler, Ruler, Chalk, Paint and Brush.",
            result.spokenSummary,
        )
        assertTrue(result.content.contains("• Brush"), "on-screen reply must keep every item")
    }

    @Test
    fun `add_to_list with a very long item speaks a short count that keeps the list name`() {
        val hierarchy = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 73L,
            name = "Test hierarchy",
            collectionId = "nextcloud-test-hierarchy",
        )
        coEvery { listNameDao.getAll() } returns listOf(hierarchy)
        coEvery { listItemDao.getByList(73L) } returns emptyList()
        val longItem = "very long item ".repeat(20).trim()
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItem(73L, longItem) } returns 18L

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "add_to_list",
            mapOf("item" to longItem, "list_name" to "Test hierarchy list"),
        ) as SkillResult.DirectReply

        assertEquals("Added $longItem to your Test hierarchy.", result.content)
        assertEquals("Added 1 item to your Test hierarchy.", result.spokenSummary)
    }

    @Test
    fun `inverse descriptor lookup and create_list preserve existing collection identity`() {
        val mealPlanList = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 84L,
            name = "Meal Plan List",
            collectionId = "nextcloud-meal-plan-list",
        )
        coEvery { listNameDao.getAll() } returns listOf(mealPlanList)
        val mutations = mockk<ListMutationRepository>(relaxed = true)

        val read = handleIntent("get_list_items", mapOf("list_name" to "Meal Plan"))
        val create = handleIntent(
            handlerWithListMutations(mutations),
            "create_list",
            mapOf("list_name" to "Meal Plan"),
        )

        assertEquals("Your Meal Plan List is empty.", (read as SkillResult.DirectReply).content)
        assertEquals("Created list \"Meal Plan List\".", (create as SkillResult.DirectReply).content)
        coVerify(exactly = 0) { mutations.createCollection(any()) }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
    }

    @Test
    fun `exact collection names stay distinct when both descriptor variants exist`() {
        val mealPlan = com.kernel.ai.core.memory.entity.ListNameEntity(id = 41L, name = "Meal Plan")
        val mealPlanList = com.kernel.ai.core.memory.entity.ListNameEntity(id = 42L, name = "Meal Plan List")
        coEvery { listNameDao.getByName("Meal Plan") } returns mealPlan
        coEvery { listNameDao.getByName("Meal Plan List") } returns mealPlanList
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.addItem(41L, "Dinner", any(), any()) } returns 1L
        coEvery { mutations.addItem(42L, "Lunch", any(), any()) } returns 2L
        coEvery { listItemDao.getByList(any()) } returns emptyList()

        handleIntent(
            handlerWithListMutations(mutations),
            "add_to_list",
            mapOf("item" to "Dinner", "list_name" to "Meal Plan"),
        )
        handleIntent(
            handlerWithListMutations(mutations),
            "add_to_list",
            mapOf("item" to "Lunch", "list_name" to "Meal Plan List"),
        )

        coVerify(exactly = 1) { listNameDao.getByName("Meal Plan") }
        coVerify(exactly = 1) { listNameDao.getByName("Meal Plan List") }
        coVerify(exactly = 1) { mutations.addItem(41L, "Dinner", any(), any()) }
        coVerify(exactly = 1) { mutations.addItem(42L, "Lunch", any(), any()) }
        coVerify(exactly = 0) { mutations.createCollection(any()) }
    }

    @Test
    fun `ambiguous shopping aliases ask for clarification without mutation`() {
        val shopping = com.kernel.ai.core.memory.entity.ListNameEntity(id = 10L, name = "Shopping")
        val grocery = com.kernel.ai.core.memory.entity.ListNameEntity(id = 11L, name = "Grocery List")
        coEvery { listNameDao.getAll() } returns listOf(shopping, grocery)
        val mutations = mockk<ListMutationRepository>(relaxed = true)

        val result = handleIntent(
            handlerWithListMutations(mutations),
            "add_to_list",
            mapOf("item" to "Milk", "list_name" to "groceries"),
        )

        val clarification = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        assertEquals("I found more than one matching list. Which list did you mean?", clarification.content)
        coVerify(exactly = 0) { mutations.addItem(any(), any(), any(), any()) }
        coVerify(exactly = 0) { mutations.createCollection(any()) }
        coVerify(exactly = 0) { listNameDao.insert(any()) }
        verify(exactly = 0) { context.sendBroadcast(any()) }
    }

    @Test
    fun `QIR descriptor lookup still uses the existing base name for unmatched creation`() {
        val routed = com.kernel.ai.core.skills.QuickIntentRouter()
            .route("add lactose-free yoghurt to my Test hierarchy list")
        val match = assertInstanceOf(
            com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.RegexMatch::class.java,
            routed,
        )
        coEvery { listNameDao.getAll() } returns emptyList()
        val mutations = mockk<ListMutationRepository>(relaxed = true)
        coEvery { mutations.createCollection("test hierarchy") } returns 91L
        coEvery { mutations.addItem(91L, "lactose-free yoghurt", any(), any()) } returns 92L
        coEvery { listItemDao.getByList(91L) } returns emptyList()

        val result = handleIntent(
            handlerWithListMutations(mutations),
            match.intent.intentName,
            match.intent.params,
        )

        assertEquals("Test hierarchy list", match.intent.params["list_name"])
        assertEquals("Test hierarchy", match.intent.params["list_name_for_creation"])
        assertEquals("Added lactose-free yoghurt to your test hierarchy.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { mutations.createCollection("test hierarchy") }
        coVerify(exactly = 1) { mutations.addItem(91L, "lactose-free yoghurt", any(), any()) }
    }
    @Test
    fun `add_to_list broadcasts lists data changed after a successful insertion`() {
        val shoppingList = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 1L, name = "shopping list", createdAt = 0L, updatedAt = 0L,
        )
        coEvery { listNameDao.getByName("shopping list") } returns shoppingList
        coEvery { listItemDao.getByList(1L) } returns emptyList()
        coEvery { listItemDao.insert(any()) } just Runs

        handleIntent("add_to_list", mapOf("item" to "milk", "list_name" to "shopping list"))

        verify(exactly = 1) { context.sendBroadcast(any()) }
    }

    @Test
    fun `add_to_list does not broadcast when it fails fast before any write`() {
        // No list_name -> addToList returns Failure at the guard, before touching the DAOs.
        handleIntent("add_to_list", mapOf("item" to "milk"))

        verify(exactly = 0) {
            context.sendBroadcast(any())
        }
    }

    @Test
    fun `create list shares canonical shopping alias with add and get`() {
        val shoppingList = com.kernel.ai.core.memory.entity.ListNameEntity(
            id = 1L, name = "shopping list", createdAt = 0L, updatedAt = 0L,
        )
        coEvery { listNameDao.getByName("shopping list") } returns shoppingList
        coEvery { listNameDao.getAll() } returns listOf(shoppingList)
        coEvery { listItemDao.getByList(1L) } returnsMany
            listOf(
                emptyList(),
                listOf(ListItemEntity(listId = 1L, text = "milk", createdAt = 0L, updatedAt = 0L)),
            )

        val createResult = handleIntent("create_list", mapOf("list_name" to "shopping"))
        handleIntent("add_to_list", mapOf(
            "item" to "milk",
            "list_name" to "shopping list",
        ))
        val readResult = handleIntent("get_list_items", mapOf("list_name" to "shopping"))

        assertEquals(
            SkillResult.DirectReply(
                "Created list \"shopping list\".",
                presentation = createResult.let { (it as SkillResult.DirectReply).presentation },
            ),
            createResult,
        )
        assertEquals(
            SkillResult.DirectReply(
                "shopping list (1 item):\n• milk",
                presentation = readResult.let { (it as SkillResult.DirectReply).presentation },
                spokenSummary = "Your shopping list has 1 item: milk.",
            ),
            readResult,
        )
        coVerify(exactly = 0) { listNameDao.insert(match { it.name == "shopping list" }) }
        coVerify(exactly = 2) { listItemDao.getByList(1L) }
    }

    @Test
    fun `create_list broadcasts after creating a new list`() {
        coEvery { listNameDao.getByNameAnyLifecycle("new list") } returns null

        handleIntent("create_list", mapOf("list_name" to "new list"))

        verify(exactly = 1) { context.sendBroadcast(any()) }
    }

    @Test
    fun `create_list does not broadcast for an existing active list`() {
        coEvery { listNameDao.getByName("existing list") } returns
            com.kernel.ai.core.memory.entity.ListNameEntity(
                id = 9L,
                name = "existing list",
                createdAt = 0L,
                updatedAt = 0L,
            )

        handleIntent("create_list", mapOf("list_name" to "existing list"))

        verify(exactly = 0) { context.sendBroadcast(any()) }
    }

    @Test
    fun `playYoutubeMusic launches app and sends play key for generic music query`() {
        val packageManager = mockk<PackageManager>(relaxed = true)
        val audioManager = mockk<AudioManager>(relaxed = true)
        val launchIntent = mockk<Intent>(relaxed = true)
        every { context.packageManager } returns packageManager
        every { packageManager.getLaunchIntentForPackage("com.google.android.apps.youtube.music") } returns launchIntent
        every { context.getSystemService(Context.AUDIO_SERVICE) } returns audioManager

        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "playYoutubeMusic",
            Map::class.java,
        ).apply { isAccessible = true }

        val result = method.invoke(handler, mapOf("query" to "music")) as com.kernel.ai.core.skills.SkillResult

        assertEquals(
            com.kernel.ai.core.skills.SkillResult.Success("Opening YouTube Music and starting playback"),
            result,
        )
        verify(exactly = 2) { audioManager.dispatchMediaKeyEvent(any()) }
    }

    @Test
    fun `set_alarm without explicit date uses internal clock repository`() {
        coEvery { clockRepository.createAlarm(any()) } returns SchedulingResult.Success(ClockAlarm(
            id = "alarm-1",
            label = "Wake",
            createdAtMillis = 1_699_000_000_000L,
            enabled = true,
            hour = 7,
            minute = 0,
            repeatRule = com.kernel.ai.core.memory.clock.AlarmRepeatRule.OneOff(19_000L),
            timeZoneId = java.time.ZoneId.systemDefault().id,
            triggerAtMillis = 1_700_000_000_000L,
        ))

        val result = handleIntent("set_alarm", mapOf("time" to "07:00", "label" to "Wake"))

        assertTrue(result is SkillResult.Success)
        val success = result as SkillResult.Success
        assertTrue(success.content.contains("Alarm set for"))
        assertTrue(success.content.contains("Wake"))
        assertEquals(success.content, success.spokenSummary)
        coVerify(exactly = 1) { clockRepository.createAlarm(any()) }
        verify(exactly = 0) { context.startActivity(any()) }

        // #3012: "every friday" rings once, and the reply says so.
        assertTrue("rings once" !in success.content)
        val repeat = handleIntent("set_alarm", mapOf("time" to "07:00", "repeat_said" to "every friday")) as SkillResult.Success
        assertTrue(repeat.content.endsWith(" It rings once. You can make it repeat on the Alarms screen."), repeat.content)
        assertEquals(repeat.content, repeat.spokenSummary)
    }

    @Test
    fun `set_alarm returns exact alarm unavailable failure when platform scheduling is off`() {
        coEvery { clockRepository.createAlarm(any()) } returns SchedulingResult.ExactAlarmBlocked
        every { clockRepository.getPlatformState() } returns com.kernel.ai.core.memory.clock.ClockPlatformState(
            canScheduleExactAlarms = false,
            notificationsEnabled = true,
            canUseFullScreenIntent = false,
        )

        val result = handleIntent("set_alarm", mapOf("time" to "07:00", "label" to "Wake"))

        assertEquals(SkillResult.Failure("run_intent", "Exact alarm scheduling is unavailable right now. Please grant exact alarm permission in system settings."), result)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `set_alarm returns failure when repository rejects alarm despite exact alarm availability`() {
        coEvery { clockRepository.createAlarm(any()) } returns SchedulingResult.SchedulingFailed()
        every { clockRepository.getPlatformState() } returns com.kernel.ai.core.memory.clock.ClockPlatformState(
            canScheduleExactAlarms = true,
            notificationsEnabled = true,
            canUseFullScreenIntent = false,
        )

        val result = handleIntent("set_alarm", mapOf("time" to "07:00", "label" to "Wake"))

        assertEquals(SkillResult.Failure("run_intent", "Could not schedule the alarm."), result)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `start_stopwatch starts a new stopwatch when idle`() {
        coEvery { clockRepository.startStopwatch(any(), any()) } returns ClockStopwatch(
            id = "primary",
            status = StopwatchStatus.RUNNING,
            accumulatedElapsedMs = 0L,
            runningSinceElapsedRealtimeMs = 10_000L,
            runningSinceWallClockMs = 20_000L,
            updatedAtMillis = 20_000L,
        )

        val result = handleIntent("start_stopwatch", emptyMap())

        assertEquals(SkillResult.Success("Started the stopwatch."), result)
        coVerify(exactly = 1) { clockRepository.startStopwatch(any(), any()) }
    }

    @Test
    fun `lap_stopwatch records a lap when stopwatch is running`() {
        every { clockRepository.observeStopwatch() } returns flowOf(
            ClockStopwatch(
                id = "primary",
                status = StopwatchStatus.RUNNING,
                accumulatedElapsedMs = 3_000L,
                runningSinceElapsedRealtimeMs = 10_000L,
                runningSinceWallClockMs = 20_000L,
                updatedAtMillis = 20_000L,
            ),
        )
        coEvery { clockRepository.recordStopwatchLap(any(), any()) } returns StopwatchLap(
            id = 1L,
            lapNumber = 1,
            elapsedMs = 7_500L,
            splitMs = 7_500L,
            createdAtMillis = 27_500L,
        )

        val result = handleIntent("lap_stopwatch", emptyMap())

        assertEquals(SkillResult.Success("Recorded lap 1 at 00:07. Split 00:07."), result)
        coVerify(exactly = 1) { clockRepository.recordStopwatchLap(any(), any()) }
    }

    @Test
    fun `unexpected handler failure speaks a friendly reply and keeps the raw detail`() {
        every { clockRepository.observeStopwatch() } returns kotlinx.coroutines.flow.flow<ClockStopwatch> {
            throw IllegalStateException("clock store closed")
        }

        val result = handleIntent("get_stopwatch_status", emptyMap())

        assertEquals(
            SkillResult.Failure(
                "run_intent",
                "Sorry, that didn't work. Please try again.",
                technicalDetail = "clock store closed",
            ),
            result,
        )
    }

    @Test
    fun `lap_stopwatch fails truthfully when stopwatch is not running`() {
        every { clockRepository.observeStopwatch() } returns flowOf(
            ClockStopwatch(
                id = "primary",
                status = StopwatchStatus.PAUSED,
                accumulatedElapsedMs = 7_500L,
                updatedAtMillis = 27_500L,
            ),
        )

        val result = handleIntent("lap_stopwatch", emptyMap())

        assertEquals(SkillResult.Failure("lap_stopwatch", "No running stopwatch to record a lap."), result)
        coVerify(exactly = 0) { clockRepository.recordStopwatchLap(any(), any()) }
    }

    @Test
    fun `get_stopwatch_status reports paused stopwatch with lap count`() {
        every { clockRepository.observeStopwatch() } returns flowOf(
            ClockStopwatch(
                id = "primary",
                status = StopwatchStatus.PAUSED,
                accumulatedElapsedMs = 12_000L,
                updatedAtMillis = 12_000L,
                laps = listOf(
                    StopwatchLap(id = 1L, lapNumber = 1, elapsedMs = 12_000L, splitMs = 12_000L, createdAtMillis = 12_000L),
                ),
            ),
        )

        val result = handleIntent("get_stopwatch_status", emptyMap())

        assertEquals(SkillResult.DirectReply("Stopwatch paused at 00:12 with 1 lap recorded."), result)
    }


    @Test
    fun `set_timer returns generic failure when repository rejects despite exact alarm availability`() {
        coEvery { clockRepository.scheduleTimer(any(), any()) } returns SchedulingResult.SchedulingFailed()
        every { clockRepository.getPlatformState() } returns com.kernel.ai.core.memory.clock.ClockPlatformState(
            canScheduleExactAlarms = true,
            notificationsEnabled = true,
            canUseFullScreenIntent = false,
        )

        val result = handleIntent("set_timer", mapOf("duration_seconds" to "60"))

        assertEquals(SkillResult.Failure("run_intent", "Could not schedule the timer."), result)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `set_timer mixed duration formats minutes and seconds correctly`() {
        every { clockRepository.getPlatformState() } returns com.kernel.ai.core.memory.clock.ClockPlatformState(
            canScheduleExactAlarms = true,
            notificationsEnabled = true,
            canUseFullScreenIntent = false,
        )
        coEvery { clockRepository.scheduleTimer(90_000L, "Tea") } returns SchedulingResult.Success(
            com.kernel.ai.core.memory.clock.ClockTimer(
                id = "timer-1",
                triggerAtMillis = 5_000L,
                label = "Tea",
                createdAtMillis = 1_000L,
                durationMs = 90_000L,
                startedAtMillis = 2_000L,
            )
        )

        val result = handleIntent("set_timer", mapOf("duration_seconds" to "90", "label" to "Tea"))

        assertTrue(result is SkillResult.Success)
        val success = result as SkillResult.Success
        assertEquals("Timer set for 1 min 30 sec — Tea.", success.content)
        assertEquals("Timer set for 1 min 30 sec — Tea.", success.spokenSummary)
    }

    @Test
    fun `set_alarm omits the full-screen warning from model text and spoken summary`() {
        val alarm = ClockAlarm(
            id = "alarm-1",
            label = "Wake",
            createdAtMillis = 1_699_000_000_000L,
            enabled = true,
            hour = 7,
            minute = 0,
            repeatRule = com.kernel.ai.core.memory.clock.AlarmRepeatRule.OneOff(19_000L),
            timeZoneId = java.time.ZoneId.systemDefault().id,
            triggerAtMillis = 1_700_000_000_000L,
        )
        coEvery { clockRepository.createAlarm(any()) } returns SchedulingResult.Success(
            alarm,
            warnings = listOf(SchedulingWarning.FULL_SCREEN_INTENT_UNAVAILABLE),
        )

        val result = handleIntent("set_alarm", mapOf("time" to "07:00", "label" to "Wake"))

        assertTrue(result is SkillResult.Success)
        val success = result as SkillResult.Success
        val spoken = requireNotNull(success.spokenSummary) { "spokenSummary must be populated" }
        assertTrue(success.content.contains("Alarm set for"))
        assertEquals(spoken, success.content)
        assertFalse(spoken.contains("notification"))
        assertTrue(success.content.startsWith(spoken))
    }

    @Test
    fun `set_alarm keeps boot-restore warning visible but excludes it from spoken summary`() {
        val alarm = ClockAlarm(
            id = "alarm-1",
            label = "Wake",
            createdAtMillis = 1_699_000_000_000L,
            enabled = true,
            hour = 7,
            minute = 0,
            repeatRule = com.kernel.ai.core.memory.clock.AlarmRepeatRule.OneOff(19_000L),
            timeZoneId = java.time.ZoneId.systemDefault().id,
            triggerAtMillis = 1_700_000_000_000L,
        )
        coEvery { clockRepository.createAlarm(any()) } returns SchedulingResult.Success(
            alarm,
            warnings = listOf(SchedulingWarning.BOOT_RESTORE_LIMITED),
        )

        val result = handleIntent("set_alarm", mapOf("time" to "07:00", "label" to "Wake"))

        val success = result as SkillResult.Success
        val spoken = requireNotNull(success.spokenSummary) { "spokenSummary must be populated" }
        assertTrue(success.content.contains("Alarm set for"))
        assertTrue(success.content.contains("The alarm may not persist across device restarts."))
        assertFalse(spoken.contains("The alarm may not persist across device restarts."))
        assertEquals(
            success.content.replace(" The alarm may not persist across device restarts.", ""),
            spoken,
        )
    }

    @Test
    fun `set_alarm keeps the boot-restore warning and omits the full-screen one`() {
        val alarm = ClockAlarm(
            id = "alarm-1",
            label = "Wake",
            createdAtMillis = 1_699_000_000_000L,
            enabled = true,
            hour = 7,
            minute = 0,
            repeatRule = com.kernel.ai.core.memory.clock.AlarmRepeatRule.OneOff(19_000L),
            timeZoneId = java.time.ZoneId.systemDefault().id,
            triggerAtMillis = 1_700_000_000_000L,
        )
        coEvery { clockRepository.createAlarm(any()) } returns SchedulingResult.Success(
            alarm,
            warnings = listOf(
                SchedulingWarning.FULL_SCREEN_INTENT_UNAVAILABLE,
                SchedulingWarning.BOOT_RESTORE_LIMITED,
            ),
        )

        val result = handleIntent("set_alarm", mapOf("time" to "07:00", "label" to "Wake"))
        val success = result as SkillResult.Success
        val spoken = requireNotNull(success.spokenSummary) { "spokenSummary must be populated" }
        assertFalse(success.content.contains("notification"))
        assertTrue(success.content.contains("may not persist across device restarts"))
        assertFalse(spoken.contains("notification"))
        assertFalse(spoken.contains("may not persist across device restarts"))

    }

    @Test
    fun `set_timer omits the full-screen warning from model text and spoken summary`() {
        coEvery { clockRepository.scheduleTimer(90_000L, "Tea") } returns SchedulingResult.Success(
            com.kernel.ai.core.memory.clock.ClockTimer(
                id = "timer-1",
                triggerAtMillis = 5_000L,
                label = "Tea",
                createdAtMillis = 1_000L,
                durationMs = 90_000L,
                startedAtMillis = 2_000L,
            ),
            warnings = listOf(SchedulingWarning.FULL_SCREEN_INTENT_UNAVAILABLE),
        )

        val result = handleIntent("set_timer", mapOf("duration_seconds" to "90", "label" to "Tea"))

        assertTrue(result is SkillResult.Success)
        val success = result as SkillResult.Success
        val spoken = requireNotNull(success.spokenSummary) { "spokenSummary must be populated" }
        assertEquals("Timer set for 1 min 30 sec — Tea.", success.content)
        assertFalse(spoken.contains("notification"))
        assertEquals("Timer set for 1 min 30 sec — Tea.", spoken)
        assertTrue(success.content.startsWith(spoken))
    }

    @Test
    fun `set_timer keeps boot-restore warning visible but excludes it from spoken summary`() {
        coEvery { clockRepository.scheduleTimer(60_000L, null) } returns SchedulingResult.Success(
            com.kernel.ai.core.memory.clock.ClockTimer(
                id = "timer-1",
                triggerAtMillis = 5_000L,
                label = null,
                createdAtMillis = 1_000L,
                durationMs = 60_000L,
                startedAtMillis = 2_000L,
            ),
            warnings = listOf(SchedulingWarning.BOOT_RESTORE_LIMITED),
        )

        val result = handleIntent("set_timer", mapOf("duration_seconds" to "60"))
        assertTrue(result is SkillResult.Success)
        val success = result as SkillResult.Success
        val spoken = requireNotNull(success.spokenSummary) { "spokenSummary must be populated" }
        assertTrue(success.content.contains("The timer may not persist across device restarts."))
        assertFalse(spoken.contains("The timer may not persist across device restarts."))
        assertEquals("Timer set for 1 minute.", spoken)
        assertEquals("Timer set for 1 minute. The timer may not persist across device restarts.", success.content)
    }

    @Test
    fun `set_timer keeps the boot-restore warning and omits the full-screen one`() {
        coEvery { clockRepository.scheduleTimer(90_000L, "Tea") } returns SchedulingResult.Success(
            com.kernel.ai.core.memory.clock.ClockTimer(
                id = "timer-1",
                triggerAtMillis = 5_000L,
                label = "Tea",
                createdAtMillis = 1_000L,
                durationMs = 90_000L,
                startedAtMillis = 2_000L,
            ),
            warnings = listOf(
                SchedulingWarning.FULL_SCREEN_INTENT_UNAVAILABLE,
                SchedulingWarning.BOOT_RESTORE_LIMITED,
            ),
        )

        val result = handleIntent("set_timer", mapOf("duration_seconds" to "90", "label" to "Tea"))

        assertTrue(result is SkillResult.Success)
        val success = result as SkillResult.Success
        val spoken = requireNotNull(success.spokenSummary) { "spokenSummary must be populated" }
        assertFalse(success.content.contains("notification"))
        assertTrue(success.content.contains("may not persist across device restarts"))
        assertFalse(spoken.contains("notification"))
        assertFalse(spoken.contains("may not persist across device restarts"))
        assertEquals("Timer set for 1 min 30 sec — Tea.", spoken)
    }

    @Test
    fun `cancel_timer dismisses active timer alert when no running timers remain`() {
        every { clockAlertController.dismissActiveTimerAlerts() } returns true

        val result = handleIntent("cancel_timer", emptyMap())

        assertEquals(SkillResult.Success("Dismissed the active timer alert."), result)
        coVerify(exactly = 0) { clockRepository.cancelAllTimers() }
        coVerify(exactly = 0) { clockRepository.cancelTimer(any()) }
        verify(exactly = 1) { clockAlertController.dismissActiveTimerAlerts() }
    }

    @Test
    fun `cancel_timer reports cancelling one timer and dismissing active alert`() {
        coEvery { clockRepository.getAllTimers() } returns listOf(activeTimer("tea", "Tea", 600_000L))
        every { clockAlertController.dismissActiveTimerAlerts() } returns true

        val result = handleIntent("cancel_timer", emptyMap())

        assertEquals(
            SkillResult.Success("Cancelled 1 timer and dismissed the active timer alert."),
            result,
        )
        coVerify(exactly = 1) { clockRepository.cancelTimer("tea") }
        coVerify(exactly = 0) { clockRepository.cancelAllTimers() }
        verify(exactly = 1) { clockAlertController.dismissActiveTimerAlerts() }
    }

    @Test
    fun `cancel_timer asks which timer when multiple are active`() {
        coEvery { clockRepository.getAllTimers() } returns listOf(
            activeTimer("tea", "Tea", 600_000L),
            activeTimer("laundry", "Laundry", 1_200_000L),
        )

        val result = handleIntent("cancel_timer", emptyMap())

        assertTrue(result is SkillResult.DirectReply)
        val prompt = (result as SkillResult.DirectReply).content
        assertTrue(prompt.contains("1st. Tea"))
        assertTrue(prompt.contains("2nd. Laundry"))
        assertTrue(prompt.contains("cancel the second timer"))
        assertTrue(prompt.contains("cancel the Tea timer"))
        coVerify(exactly = 0) { clockRepository.cancelTimer(any()) }
        coVerify(exactly = 0) { clockRepository.cancelAllTimers() }
        verify(exactly = 0) { clockAlertController.dismissActiveTimerAlerts() }
    }

    @Test
    fun `cancel_timer cancels the only active timer`() {
        coEvery { clockRepository.getAllTimers() } returns listOf(activeTimer("tea", "Tea", 600_000L))

        val result = handleIntent("cancel_timer", emptyMap())

        assertEquals(SkillResult.Success("Cancelled 1 timer."), result)
        coVerify(exactly = 1) { clockRepository.cancelTimer("tea") }
        coVerify(exactly = 0) { clockRepository.cancelAllTimers() }
    }

    @Test
    fun `explicit cancel all still cancels every active timer`() {
        coEvery { clockRepository.getAllTimers() } returns listOf(
            activeTimer("tea", "Tea", 600_000L),
            activeTimer("laundry", "Laundry", 1_200_000L),
        )
        coEvery { clockRepository.cancelAllTimers() } returns 2

        val result = handleIntent("cancel_timer", mapOf("all" to "true"))

        assertEquals(SkillResult.Success("Cancelled 2 timers."), result)
        coVerify(exactly = 1) { clockRepository.cancelAllTimers() }
        coVerify(exactly = 0) { clockRepository.cancelTimer(any()) }
    }

    @Test
    fun `model routed both count cancels exactly two active timers`() {
        coEvery { clockRepository.getAllTimers() } returns listOf(
            activeTimer("tea", "Tea", 600_000L),
            activeTimer("laundry", "Laundry", 1_200_000L),
        )
        coEvery { clockRepository.cancelAllTimers() } returns 2

        val result = handleIntent("cancel_timer", mapOf("count" to "2"))

        assertEquals(SkillResult.Success("Cancelled 2 timers."), result)
        coVerify(exactly = 1) { clockRepository.cancelAllTimers() }
        coVerify(exactly = 0) { clockRepository.cancelTimer(any()) }
    }

    @Test
    fun `model routed both count with three active timers clarifies and cancels none`() {
        coEvery { clockRepository.getAllTimers() } returns listOf(
            activeTimer("tea", "Tea", 600_000L),
            activeTimer("laundry", "Laundry", 1_200_000L),
            activeTimer("pasta", "Pasta", 1_800_000L),
        )

        val result = handleIntent("cancel_timer", mapOf("all" to "true", "count" to "2"))

        assertTrue(result is SkillResult.DirectReply)
        val prompt = (result as SkillResult.DirectReply).content
        assertTrue(prompt.contains("I found 3 active timers"))
        assertTrue(prompt.contains("cancel the second timer"))
        assertTrue(prompt.contains("complete commands"))
        coVerify(exactly = 0) { clockRepository.cancelTimer(any()) }
        coVerify(exactly = 0) { clockRepository.cancelAllTimers() }
        verify(exactly = 0) { clockAlertController.dismissActiveTimerAlerts() }
    }

    @Test
    fun `cancel_timer_named asks when the identifier matches multiple timers`() {
        coEvery { clockRepository.getAllTimers() } returns listOf(
            activeTimer("pasta", "Pasta", 300_000L),
            activeTimer("tea-1", "Tea", 600_000L),
            activeTimer("tea-2", "Tea", 1_200_000L),
        )

        val result = handleIntent("cancel_timer_named", mapOf("name" to "Tea"))

        assertTrue(result is SkillResult.DirectReply)
        val prompt = (result as SkillResult.DirectReply).content
        assertTrue(prompt.contains("2nd. Tea"))
        assertTrue(prompt.contains("3rd. Tea"))
        coVerify(exactly = 0) { clockRepository.cancelTimer(any()) }
        coVerify(exactly = 0) { clockRepository.cancelAllTimers() }
    }

    @Test
    fun `cancel_timer_named can select a numbered clarification choice`() {
        coEvery { clockRepository.getAllTimers() } returns listOf(
            activeTimer("pasta", "Pasta", 300_000L),
            activeTimer("tea", "Tea", 600_000L),
            activeTimer("laundry", "Laundry", 1_200_000L),
        )

        val result = handleIntent("cancel_timer_named", mapOf("name" to "third"))

        assertEquals(SkillResult.Success("Cancelled the third timer"), result)
        coVerify(exactly = 1) { clockRepository.cancelTimer("laundry") }
        coVerify(exactly = 0) { clockRepository.cancelAllTimers() }
    }

    @Test
    fun `cancel_timer_named cancels one unlabeled timer by hyphenated duration`() {
        coEvery { clockRepository.getAllTimers() } returns listOf(activeTimer("timer-10", null, 600_000L))
        val result = handleIntent("cancel_timer_named", mapOf("name" to "10-minute"))
        assertEquals(SkillResult.Success("Cancelled the 10-minute timer"), result)
        coVerify(exactly = 1) { clockRepository.cancelTimer("timer-10") }
    }

    @Test
    fun `cancel_timer_named uses truthful failure when no duration match exists`() {
        coEvery { clockRepository.getAllTimers() } returns emptyList()
        val result = handleIntent("cancel_timer_named", mapOf("name" to "10-minute"))
        assertEquals(SkillResult.Failure("cancel_timer_named", "No timer matching '10-minute' found"), result)
        coVerify(exactly = 0) { clockRepository.cancelTimer(any()) }
        coVerify(exactly = 0) { clockRepository.cancelTimersMatching(any(), any()) }
    }



    @Test
    fun `set_alarm with unparseable explicit day fails instead of shifting dates`() {
        val result = handleIntent("set_alarm", mapOf("time" to "07:00", "day" to "blursday"))

        assertEquals(SkillResult.modelHint("run_intent", "Couldn't parse day: blursday"), result)
        coVerify(exactly = 0) { clockRepository.createAlarm(any()) }
        verify(exactly = 0) { context.startActivity(any()) }
    }


    @Test
    fun `cancel_alarm without label cancels next app alarm only`() {
        coEvery { clockRepository.cancelNextAlarm() } returns ClockAlarm(
            id = "alarm-1",
            label = "Wake",
            createdAtMillis = 1_699_000_000_000L,
            enabled = true,
            hour = 7,
            minute = 0,
            repeatRule = com.kernel.ai.core.memory.clock.AlarmRepeatRule.OneOff(19_000L),
            timeZoneId = java.time.ZoneId.systemDefault().id,
            triggerAtMillis = 1_700_000_000_000L,
        )

        val result = handleIntent("cancel_alarm", emptyMap())

        assertEquals(
            SkillResult.Success("Cancelled next app alarm: Wake."),
            result,
        )
        coVerify(exactly = 1) { clockRepository.cancelNextAlarm() }
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `cancel_alarm with label cancels internal alarm only`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { clockRepository.cancelAlarmsByLabel("Wake") } returns 1

        val result = handleIntent("cancel_alarm", mapOf("label" to "Wake"))

        assertEquals(
            SkillResult.Success("Cancelled app alarm: Wake."),
            result,
        )
        coVerify(exactly = 1) { clockRepository.cancelAlarmsByLabel("Wake") }
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `cancel_alarm with label reports missing internal alarm`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(emptyList())
        coEvery { clockRepository.cancelAlarmsByLabel("Wake") } returns 0

        val result = handleIntent("cancel_alarm", mapOf("label" to "Wake"))

        assertEquals(
            SkillResult.DirectReply("You have no alarms on, so I haven't cancelled anything."),
            result,
        )
        coVerify(exactly = 1) { clockRepository.cancelAlarmsByLabel("Wake") }
        verify(exactly = 0) { context.startActivity(any()) }
    }

    private fun cancelAmong(vararg alarms: ClockAlarm, params: Map<String, String>): SkillResult {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(alarms.toList())
        coEvery { clockRepository.cancelAlarmsByLabel(any()) } answers { alarms.count { it.label.equals(firstArg<String>(), ignoreCase = true) } }
        return handleIntent("cancel_alarm", params)
    }

    @Test
    fun `issue3393 an alarm is cancelled by its name, and no other one`() {
        val alarms = arrayOf(cancelTestAlarm("gym", "Gym class", 19, 30), cancelTestAlarm("next", null, 7, 0), cancelTestAlarm("work", "Work", 8, 0))

        assertEquals(SkillResult.Success("Cancelled app alarm at 7:30 pm: Gym class."), cancelAmong(*alarms, params = mapOf("label" to "gym")))
        coVerify(exactly = 1) { clockRepository.cancelAlarm("gym") }
        assertEquals(SkillResult.Success("Cancelled app alarm: work."), cancelAmong(*alarms, params = mapOf("label" to "work")))
        assertEquals(SkillResult.Success("Cancelled app alarm at 8:00 am: Work."), cancelAmong(*alarms, params = mapOf("label" to "work", "time" to "08:00")))
        cancelAmong(*alarms, params = mapOf("label" to "pasta"))
        cancelAmong(*alarms, params = mapOf("label" to "work", "time" to "19:30"))
        coVerify(exactly = 0) { clockRepository.cancelAlarm("next") }
        coVerify(exactly = 0) { clockRepository.cancelNextAlarm() }
    }

    @Test
    fun `issue3393 without an alarm of that name the reply says which are on`() {
        fun reply(label: String, vararg alarms: ClockAlarm, time: String? = null) =
            (cancelAmong(*alarms, params = mapOf("label" to label) + (time?.let { mapOf("time" to it) } ?: emptyMap())) as SkillResult.DirectReply).content
        val six = cancelTestAlarm("six", null, 6, 0)
        val gym = cancelTestAlarm("gym", "Gym", 19, 30)
        assertEquals("You have no alarm called work, so I haven't cancelled anything. You have one at 6:00 am.", reply("work", six))
        assertEquals("You have no alarm called work, so I haven't cancelled anything. You have alarms at 6:00 am and 7:30 pm (Gym).", reply("work", six, gym))
        val many = arrayOf(six, cancelTestAlarm("a", null, 7, 0), cancelTestAlarm("b", null, 8, 0), cancelTestAlarm("c", null, 9, 0))
        assertEquals("You have no alarm called work, so I haven't cancelled anything. You have 4 alarms on. The next 3 are at 6:00 am, 7:00 am and 8:00 am.", reply("work", *many))
        assertEquals("You have no alarm called work at 7:30 pm, so I haven't cancelled anything. You have alarms at 6:00 am and 7:30 pm (Gym).", reply("work", six, gym, time = "19:30"))
        LockedActionGate.install(locked = { true }, optIn = { false })
        try {
            assertEquals("You have no alarm called work, so I haven't cancelled anything. You have alarms at 6:00 am and 7:30 pm.", reply("work", six, gym))
        } finally {
            LockedActionGate.install(locked = { false }, optIn = { false })
        }
        coVerify(exactly = 0) { clockRepository.cancelAlarm(any()) }
        coVerify(exactly = 0) { clockRepository.cancelNextAlarm() }
    }

    @Test
    fun `issue3393 the full name comes first, then the name without its ordinary words`() {
        val six = cancelTestAlarm("six", null, 6, 0)
        val work = cancelTestAlarm("work", "Work", 8, 0)
        for (label in listOf("daily work", "weekday work", "usual work", "old work", "main work", "upcoming work")) {
            assertEquals(SkillResult.Success("Cancelled app alarm at 8:00 am: Work."), cancelAmong(six, work, params = mapOf("label" to label)), label)
            assertTrue((cancelAmong(six, params = mapOf("label" to label)) as SkillResult.DirectReply).content.startsWith("You have no alarm called $label,"), label)
        }
        cancelAmong(cancelTestAlarm("bread", "Bread", 7, 0), cancelTestAlarm("fresh", "Fresh bread", 9, 0), params = mapOf("label" to "fresh bread", "time" to "09:00"))
        assertEquals(SkillResult.Success("Cancelled app alarm at 9:00 am: Old work."), cancelAmong(work, cancelTestAlarm("old", "Old work", 9, 0), params = mapOf("label" to "old work", "time" to "09:00")))
        coVerify(exactly = 6) { clockRepository.cancelAlarm("work") }
        coVerify(exactly = 0) { clockRepository.cancelAlarm("six") }
        coVerify(exactly = 0) { clockRepository.cancelAlarm("bread") }
        coVerify(exactly = 0) { clockRepository.cancelNextAlarm() }
    }

    @Test
    fun `issue3393 the time finds the one alarm without a name`() {
        val params = mapOf("label" to "gym", "time" to "06:00")
        assertEquals(SkillResult.Success("Cancelled app alarm at 6:00 am."), cancelAmong(cancelTestAlarm("six", null, 6, 0), cancelTestAlarm("seven", null, 7, 0), params = params))
        coVerify(exactly = 1) { clockRepository.cancelAlarm("six") }
        assertTrue(cancelAmong(cancelTestAlarm("x", null, 6, 0), cancelTestAlarm("y", null, 6, 0), params = params) is SkillResult.DirectReply)
        assertTrue(cancelAmong(cancelTestAlarm("z", "Work", 6, 0), params = params) is SkillResult.DirectReply)
        coVerify(exactly = 1) { clockRepository.cancelAlarm(any()) }
    }

    @Test
    fun `issue3393 two alarms with the name are asked about, and none is cancelled`() {
        val reply = cancelAmong(cancelTestAlarm("a", "Gym", 7, 0), cancelTestAlarm("b", "gym", 19, 30), params = mapOf("label" to "gym"))

        assertTrue((reply as SkillResult.DirectReply).content.startsWith("Which alarm should I cancel?"), reply.content)
        coVerify(exactly = 0) { clockRepository.cancelAlarm(any()) }
        coVerify(exactly = 0) { clockRepository.cancelAlarmsByLabel(any()) }
    }

    @Test
    fun `issue3393 an alarm at midnight is cancelled by its time`() {
        assertEquals(SkillResult.Success("Cancelled app alarm at 12:00 am."), cancelAmong(cancelTestAlarm("m", null, 0, 0), cancelTestAlarm("n", null, 12, 0), params = mapOf("time" to "00:00")))
        coVerify(exactly = 1) { clockRepository.cancelAlarm("m") }
    }

    @Test
    fun `cancel_alarm all cancels every alarm that is on and counts them`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(
                cancelTestAlarm("alarm-gym", "Gym", 19, 30),
                cancelTestAlarm("alarm-wake", "Wake", 7, 0),
                cancelTestAlarm("alarm-repeat", null, 6, 15, repeating = true),
            ),
        )

        val result = handleIntent("cancel_alarm", mapOf("all" to "true"))

        assertEquals(SkillResult.Success("Cancelled 3 alarms."), result)
        coVerify(exactly = 1) { clockRepository.cancelAlarm("alarm-gym") }
        coVerify(exactly = 1) { clockRepository.cancelAlarm("alarm-wake") }
        coVerify(exactly = 1) { clockRepository.cancelAlarm("alarm-repeat") }
        coVerify(exactly = 0) { clockRepository.cancelNextAlarm() }
    }

    @Test
    fun `cancel_alarm all leaves a switched-off alarm alone`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(
                cancelTestAlarm("alarm-wake", "Wake", 7, 0),
                cancelTestAlarm("alarm-off", "Off", 8, 0).copy(enabled = false),
            ),
        )

        val result = handleIntent("cancel_alarm", mapOf("all" to "true"))

        assertEquals(SkillResult.Success("Cancelled 1 alarm."), result)
        coVerify(exactly = 1) { clockRepository.cancelAlarm("alarm-wake") }
        coVerify(exactly = 0) { clockRepository.cancelAlarm("alarm-off") }
    }

    @Test
    fun `cancel_alarm all with no alarms on reports nothing to cancel`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(emptyList())

        val result = handleIntent("cancel_alarm", mapOf("all" to "true"))

        assertEquals(SkillResult.Failure("cancel_alarm", "No app alarms to cancel"), result)
        coVerify(exactly = 0) { clockRepository.cancelAlarm(any()) }
        coVerify(exactly = 0) { clockRepository.cancelNextAlarm() }
    }

    @Test
    fun `cancel_alarm all reports only the alarms really cancelled when one fails`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(cancelTestAlarm("alarm-gym", "Gym", 19, 30), cancelTestAlarm("alarm-wake", "Wake", 7, 0)),
        )
        coEvery { clockRepository.cancelAlarm("alarm-gym") } throws IllegalStateException("boom")

        val result = handleIntent("cancel_alarm", mapOf("all" to "true"))

        assertEquals(SkillResult.Success("Cancelled 1 of 2 alarms."), result)
    }

    @Test
    fun `cancel_alarm all with another value refuses and cancels nothing`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(cancelTestAlarm("alarm-gym", "Gym", 19, 30), cancelTestAlarm("alarm-wake", "Wake", 7, 0)),
        )

        val result = handleIntent("cancel_alarm", mapOf("all" to "true", "label" to "Gym"))

        assertTrue(result is SkillResult.DirectReply)
        assertTrue((result as SkillResult.DirectReply).content.startsWith("I didn't cancel any alarms"))
        coVerify(exactly = 0) { clockRepository.cancelAlarm(any()) }
        coVerify(exactly = 0) { clockRepository.cancelAlarmsByLabel(any()) }
    }

    @Test
    fun `cancel_alarm both cancels exactly two alarms`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(cancelTestAlarm("alarm-gym", "Gym", 19, 30), cancelTestAlarm("alarm-wake", "Wake", 7, 0)),
        )

        val result = handleIntent("cancel_alarm", mapOf("count" to "2"))

        assertEquals(SkillResult.Success("Cancelled 2 alarms."), result)
        coVerify(exactly = 1) { clockRepository.cancelAlarm("alarm-gym") }
        coVerify(exactly = 1) { clockRepository.cancelAlarm("alarm-wake") }
    }

    @Test
    fun `cancel_alarm both with three alarms asks and cancels nothing`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(
                cancelTestAlarm("alarm-gym", "Gym", 19, 30),
                cancelTestAlarm("alarm-wake", "Wake", 7, 0),
                cancelTestAlarm("alarm-dinner", "Dinner", 18, 0),
            ),
        )

        val result = handleIntent("cancel_alarm", mapOf("count" to "2"))

        assertEquals(
            SkillResult.DirectReply(
                "You have 3 alarms on, so I haven't cancelled any. To cancel every alarm, say \"cancel all my alarms\".",
                cancelCountOffer = SkillResult.DirectReply.CancelCountOffer("You have 3 alarms on. Do you want me to cancel all of them?"),
            ),
            result,
        )
        coVerify(exactly = 0) { clockRepository.cancelAlarm(any()) }
    }

    @Test
    fun `cancel_alarm both with one alarm asks and cancels nothing`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(cancelTestAlarm("alarm-gym", "Gym", 19, 30)),
        )

        val result = handleIntent("cancel_alarm", mapOf("count" to "2"))

        assertEquals(
            SkillResult.DirectReply(
                "You have 1 alarm on, so I haven't cancelled any. To cancel every alarm, say \"cancel all my alarms\".",
                cancelCountOffer = SkillResult.DirectReply.CancelCountOffer("You have 1 alarm on. Do you want me to cancel it?"),
            ),
            result,
        )
        coVerify(exactly = 0) { clockRepository.cancelAlarm(any()) }
    }

    @Test
    fun `cancel_alarm both with no alarms on says so and cancels nothing`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(emptyList())

        val result = handleIntent("cancel_alarm", mapOf("count" to "2"))

        assertEquals(SkillResult.DirectReply("You have no alarms on, so I haven't cancelled anything."), result)
        coVerify(exactly = 0) { clockRepository.cancelAlarm(any()) }
    }

    @Test
    fun `cancel_alarm with any other count asks and cancels nothing`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(cancelTestAlarm("alarm-gym", "Gym", 19, 30), cancelTestAlarm("alarm-wake", "Wake", 7, 0)),
        )

        for (count in listOf("3", "1", "two or three")) {
            val result = handleIntent("cancel_alarm", mapOf("count" to count))
            assertEquals(
                SkillResult.DirectReply(
                    "You have 2 alarms on, so I haven't cancelled any. To cancel every alarm, say \"cancel all my alarms\".",
                    cancelCountOffer = SkillResult.DirectReply.CancelCountOffer("You have 2 alarms on. Do you want me to cancel all of them?"),
                ),
                result,
            )
        }
        coVerify(exactly = 0) { clockRepository.cancelAlarm(any()) }
        coVerify(exactly = 0) { clockRepository.cancelNextAlarm() }
    }

    @Test
    fun `cancel_alarm without all still cancels only the next alarm`() {
        coEvery { clockRepository.cancelNextAlarm() } returns null

        handleIntent("cancel_alarm", emptyMap())

        coVerify(exactly = 1) { clockRepository.cancelNextAlarm() }
        coVerify(exactly = 0) { clockRepository.cancelAlarms(any()) }
    }

    @Test
    fun `cancel_alarm at a spoken time cancels the alarm set for that time`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(cancelTestAlarm("alarm-gym", "Gym", 19, 30), cancelTestAlarm("alarm-wake", "Wake", 7, 0)),
        )

        val result = handleIntent("cancel_alarm", mapOf("time" to "19:30"))

        assertEquals(SkillResult.Success("Cancelled app alarm at 7:30 pm: Gym."), result)
        coVerify(exactly = 1) { clockRepository.cancelAlarm("alarm-gym") }
        coVerify(exactly = 0) { clockRepository.cancelNextAlarm() }
    }

    @Test
    fun `cancel_alarm at a spoken time reports when no alarm is set for it`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(cancelTestAlarm("alarm-gym", "Gym", 19, 30)),
        )

        val result = handleIntent("cancel_alarm", mapOf("time" to "18:00"))

        assertEquals(SkillResult.Failure("cancel_alarm", "No app alarm at 6:00 pm found"), result)
        coVerify(exactly = 0) { clockRepository.cancelAlarm(any()) }
        coVerify(exactly = 0) { clockRepository.cancelNextAlarm() }
    }

    @Test
    fun `cancel_alarm ambiguous bare hour cancels the one alarm that is set`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(cancelTestAlarm("alarm-dinner", "Dinner", 18, 0)),
        )

        val result = handleIntent("cancel_alarm", mapOf("time" to "06:00", "time_ambiguous" to "true"))

        assertEquals(SkillResult.Success("Cancelled app alarm at 6:00 pm: Dinner."), result)
        coVerify(exactly = 1) { clockRepository.cancelAlarm("alarm-dinner") }
    }

    @Test
    fun `cancel_alarm ambiguous bare hour asks which when both am and pm alarms are set`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(cancelTestAlarm("alarm-am", null, 6, 0), cancelTestAlarm("alarm-pm", null, 18, 0)),
        )

        val result = handleIntent("cancel_alarm", mapOf("time" to "06:00", "time_ambiguous" to "true"))

        assertTrue(result is SkillResult.DirectReply)
        val content = (result as SkillResult.DirectReply).content
        assertTrue(content.startsWith("Which alarm should I cancel?"))
        assertTrue(content.contains("6:00 am") && content.contains("6:00 pm"))
        assertTrue(content.contains("Say the complete time"))
        coVerify(exactly = 0) { clockRepository.cancelAlarm(any()) }
    }

    @Test
    fun `cancel_alarm at a time with two alarms that share it lists each day and points to the Alarms screen`() {
        val zone = java.time.ZoneId.systemDefault()
        val tomorrow = java.time.LocalDate.now(zone).plusDays(1)
        val later = java.time.LocalDate.now(zone).plusDays(3)
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(
                cancelTestAlarm("alarm-tomorrow", null, 7, 0, triggerDate = tomorrow),
                cancelTestAlarm("alarm-later", null, 7, 0, triggerDate = later),
            ),
        )

        val result = handleIntent("cancel_alarm", mapOf("time" to "07:00"))

        val laterLabel = JandalDateTimeFormat.formatWeekdayDayMonth(later, DateTimeDisplaySettings.current())
        assertEquals(
            SkillResult.DirectReply(
                "Which alarm should I cancel? Matching alarms: 7:00 am tomorrow; 7:00 am on $laterLabel. " +
                    "Both are set for the same time, so cancel the one you mean from the Alarms screen.",
            ),
            result,
        )
        coVerify(exactly = 0) { clockRepository.cancelAlarm(any()) }
    }

    @Test
    fun `cancel_alarm ambiguous bare hour with no match names both the am and pm times`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(cancelTestAlarm("alarm-gym", "Gym", 19, 30)),
        )

        val result = handleIntent("cancel_alarm", mapOf("time" to "07:00", "time_ambiguous" to "true"))

        assertEquals(SkillResult.Failure("cancel_alarm", "No app alarm at 7:00 am or 7:00 pm found"), result)
        coVerify(exactly = 0) { clockRepository.cancelAlarm(any()) }
    }

    @Test
    fun `cancel_alarm at a time with three alarms that share it does not say both`() {
        val zone = java.time.ZoneId.systemDefault()
        val tomorrow = java.time.LocalDate.now(zone).plusDays(1)
        val later = java.time.LocalDate.now(zone).plusDays(3)
        val latest = java.time.LocalDate.now(zone).plusDays(4)
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(
                cancelTestAlarm("alarm-tomorrow", null, 7, 0, triggerDate = tomorrow),
                cancelTestAlarm("alarm-later", null, 7, 0, triggerDate = later),
                cancelTestAlarm("alarm-latest", null, 7, 0, triggerDate = latest),
            ),
        )

        val result = handleIntent("cancel_alarm", mapOf("time" to "07:00"))

        val style = DateTimeDisplaySettings.current()
        val laterLabel = "on ${JandalDateTimeFormat.formatWeekdayDayMonth(later, style)}"
        val latestLabel = "on ${JandalDateTimeFormat.formatWeekdayDayMonth(latest, style)}"
        assertEquals(
            SkillResult.DirectReply(
                "Which alarm should I cancel? Matching alarms: 7:00 am tomorrow; 7:00 am $laterLabel; 7:00 am $latestLabel. " +
                    "They are all set for the same time, so cancel the one you mean from the Alarms screen.",
            ),
            result,
        )
        coVerify(exactly = 0) { clockRepository.cancelAlarm(any()) }
    }

    @Test
    fun `cancel_alarm at a 24-hour time does not cancel the pm alarm with the same clock digits`() {
        every { clockRepository.observeActiveAlarms() } returns kotlinx.coroutines.flow.flowOf(
            listOf(cancelTestAlarm("alarm-late", "Late", 23, 30)),
        )

        val result = handleIntent("cancel_alarm", mapOf("time" to "11:30"))

        assertEquals(SkillResult.Failure("cancel_alarm", "No app alarm at 11:30 am found"), result)
        coVerify(exactly = 0) { clockRepository.cancelAlarm(any()) }
    }

    private fun cancelTestAlarm(
        id: String,
        label: String?,
        hour: Int,
        minute: Int,
        triggerDate: java.time.LocalDate? = null,
        repeating: Boolean = false,
    ) = ClockAlarm(
        id = id,
        label = label,
        createdAtMillis = 1_699_000_000_000L,
        enabled = true,
        hour = hour,
        minute = minute,
        repeatRule = if (repeating) {
            com.kernel.ai.core.memory.clock.AlarmRepeatRule.Daily
        } else {
            com.kernel.ai.core.memory.clock.AlarmRepeatRule.OneOff(19_000L)
        },
        timeZoneId = java.time.ZoneId.systemDefault().id,
        triggerAtMillis = triggerDate?.atTime(hour, minute)?.atZone(java.time.ZoneId.systemDefault())
            ?.toInstant()?.toEpochMilli() ?: 1_700_000_000_000L,
    )

    @Test
    fun `isVoicemailTarget normalizes spaced voicemail phrase`() {
        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "isVoicemailTarget",
            String::class.java,
        ).apply { isAccessible = true }

        val spaced = method.invoke(handler, "voice mail") as Boolean
        val compact = method.invoke(handler, "voicemail") as Boolean
        val contact = method.invoke(handler, "voice mail at work") as Boolean

        assertEquals(true, spaced)
        assertEquals(true, compact)
        assertEquals(false, contact)
    }

    @Test
    fun `save important date stores parsed recurring date`() {
        every { Log.d(any<String>(), any<String>()) } returns 0
        coEvery { importantDateRepository.save("mum's birthday", 3, 15, null) } just Runs

        val result = handleIntent("save_important_date", mapOf("label" to "mum's birthday", "date" to "15 March"))

        assertTrue(result is SkillResult.DirectReply)
        assertEquals(
            "I'll remember mum's birthday as ${dayMonth(3, 15)}.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { importantDateRepository.save("mum's birthday", 3, 15, null) }
    }

    @Test
    fun `save important date accepts ordinal of month phrasing`() {
        every { Log.d(any<String>(), any<String>()) } returns 0
        coEvery { importantDateRepository.save("Emily's birthday", 11, 19, null) } just Runs

        val result = handleIntent("save_important_date", mapOf("label" to "Emily's birthday", "date" to "19th of November"))

        assertTrue(result is SkillResult.DirectReply)
        assertEquals(
            "I'll remember Emily's birthday as ${dayMonth(11, 19)}.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { importantDateRepository.save("Emily's birthday", 11, 19, null) }
    }

    @Test
    fun `save important date accepts ordinal word of month phrasing`() {
        every { Log.d(any<String>(), any<String>()) } returns 0
        coEvery { importantDateRepository.save("Emily's birthday", 4, 3, null) } just Runs

        val result = handleIntent("save_important_date", mapOf("label" to "Emily's birthday", "date" to "Third of April"))

        assertTrue(result is SkillResult.DirectReply)
        assertEquals(
            "I'll remember Emily's birthday as ${dayMonth(4, 3)}.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { importantDateRepository.save("Emily's birthday", 4, 3, null) }
    }

    @Test
    fun `save important date accepts lowercase ordinal word month phrasing`() {
        every { Log.d(any<String>(), any<String>()) } returns 0
        coEvery { importantDateRepository.save("Emily's birthday", 4, 3, null) } just Runs

        val result = handleIntent("save_important_date", mapOf("label" to "Emily's birthday", "date" to "third april"))

        assertTrue(result is SkillResult.DirectReply)
        assertEquals(
            "I'll remember Emily's birthday as ${dayMonth(4, 3)}.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { importantDateRepository.save("Emily's birthday", 4, 3, null) }
    }

    @Test
    fun `save important date stores self birthday with profile name and replies in second person`() {
        val profileRepository = mockk<UserProfileRepository>(relaxed = true)
        val namedHandler = NativeIntentHandler(
            context = context,
            clockRepository = clockRepository,
            clockAlertController = clockAlertController,
            listItemDao = listItemDao,
            listNameDao = listNameDao,
            contactAliasRepository = contactAliasRepository,
            importantDateRepository = importantDateRepository,
            calendarBirthdayLookup = calendarBirthdayLookup,
            calendarEventStore = calendarEventStore,
            memoryRepository = mockk<MemoryRepository>(relaxed = true),
            embeddingEngine = mockk<EmbeddingEngine>(relaxed = true),
            cookingConversionService = cookingConversionService,
            currencyConversionService = currencyConversionService,
            userProfileRepository = profileRepository,
            noteDao = noteDao,
            noteSmartTitleUseCase = noteSmartTitleUseCase,
            listNotificationScheduler = listNotificationScheduler,
        )
        coEvery { profileRepository.getName() } returns "Nick"
        every { Log.d(any<String>(), any<String>()) } returns 0
        coEvery { importantDateRepository.save("Nick's birthday", 4, 3, null) } just Runs

        val result = runBlocking {
            namedHandler.handle("save_important_date", mapOf("label" to "birthday", "date" to "3rd of April"))
        }

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        assertEquals("I'll remember your birthday is ${dayMonth(4, 3)}.", reply.content)
        assertEquals("I'll remember your birthday is ${dayMonth(4, 3)}.", reply.spokenSummary)
        coVerify(exactly = 1) { importantDateRepository.save("Nick's birthday", 4, 3, null) }
    }

    @Test
    fun `self important dates resolve through profile labels after saving`() {
        val namedHandler = handlerWithUserName("Nick")
        val dates = stubInMemoryImportantDates()
        val selfDates = listOf(
            "my birthday",
            "my anniversary",
            "my wedding anniversary",
        )

        for (query in selfDates) {
            val label = query.removePrefix("my ")
            handleIntent(namedHandler, "save_important_date", mapOf("label" to query, "date" to "3 April"))
            assertTrue(dates.containsKey(ImportantDateRepository.normalizeLabel("Nick's $label")))

            val result = handleIntent(namedHandler, "get_date_diff", mapOf("target_date" to query))
            val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
            assertTrue(reply.content.contains(nextDateText(4, 3)), reply.content)

            val listed = handleIntent(namedHandler, "list_important_dates", emptyMap())
            val listedContent = assertInstanceOf(SkillResult.DirectReply::class.java, listed).content
            assertTrue(listedContent.contains("Nick's $label"), listedContent)
        }
    }

    @Test
    fun `self important date resolves without profile name after saving`() {
        val unnamedHandler = handlerWithUserName(null)
        val dates = stubInMemoryImportantDates()

        handleIntent(unnamedHandler, "save_important_date", mapOf("label" to "my birthday", "date" to "3 April"))

        assertTrue(dates.containsKey(ImportantDateRepository.normalizeLabel("birthday")))
        val result = handleIntent(unnamedHandler, "get_date_diff", mapOf("target_date" to "my birthday"))
        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        assertTrue(reply.content.contains(nextDateText(4, 3)), reply.content)
    }

    @Test
    fun `self birthday does not fuzzy match someone else's birthday`() {
        val namedHandler = handlerWithUserName("Nick")
        coEvery { importantDateRepository.findByLabel(any()) } returns null
        coEvery { importantDateRepository.getAll() } returns listOf(
            ImportantDateEntity(label = "Sam's birthday", normalizedLabel = "sam birthday", month = 4, day = 3),
            ImportantDateEntity(label = "mum's birthday", normalizedLabel = "mum birthday", month = 5, day = 4),
        )
        every { calendarBirthdayLookup.hasPermission() } returns true
        every { calendarBirthdayLookup.findBirthday(any()) } returns null

        val result = handleIntent(namedHandler, "get_date_diff", mapOf("target_date" to "my birthday"))

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        assertEquals(
            "I don't know your birthday yet. Say \"my birthday is 3 June\" and I'll remember it.",
            reply.content,
        )
        assertEquals(reply.content, reply.spokenSummary)
        verify(exactly = 0) { calendarBirthdayLookup.findBirthday(any()) }
        verify(exactly = 0) { calendarBirthdayLookup.hasPermission() }
    }

    @Test
    fun `Sam birthday still resolves as someone else's important date`() {
        val dates = stubInMemoryImportantDates()
        dates[ImportantDateRepository.normalizeLabel("Sam's birthday")] = ImportantDateEntity(
            label = "Sam's birthday",
            normalizedLabel = "sam birthday",
            month = 4,
            day = 3,
        )

        val result = handleIntent("get_date_diff", mapOf("target_date" to "Sam's birthday"))

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        assertTrue(reply.content.contains(nextDateText(4, 3)), reply.content)
    }

    @Test
    fun `self birthday lookup falls back to legacy plain label`() {
        val namedHandler = handlerWithUserName("Nick")
        val dates = stubInMemoryImportantDates()
        dates[ImportantDateRepository.normalizeLabel("birthday")] = ImportantDateEntity(
            label = "birthday",
            normalizedLabel = "birthday",
            month = 4,
            day = 3,
        )

        val result = handleIntent(namedHandler, "get_date_diff", mapOf("target_date" to "my birthday"))

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        assertTrue(reply.content.contains(nextDateText(4, 3)), reply.content)
    }

    @Test
    fun `unknown self anniversaries suggest teaching the matching date`() {
        val namedHandler = handlerWithUserName("Nick")
        coEvery { importantDateRepository.findByLabel(any()) } returns null
        coEvery { importantDateRepository.getAll() } returns emptyList()
        every { calendarBirthdayLookup.hasPermission() } returns true

        val unknownSelfDates = listOf(
            "my anniversary" to "I don't know your anniversary yet. Say \"my anniversary is 3 June\" and I'll remember it.",
            "my wedding anniversary" to "I don't know your wedding anniversary yet. Say \"my wedding anniversary is 3 June\" and I'll remember it.",
        )
        for ((query, expected) in unknownSelfDates) {
            val result = handleIntent(namedHandler, "get_date_diff", mapOf("target_date" to query))
            val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
            assertEquals(expected, reply.content)
            assertEquals(expected, reply.spokenSummary)
        }
    }

    @Test
    fun `remove important date resolves self birthday label through profile name`() {
        val profileRepository = mockk<UserProfileRepository>(relaxed = true)
        val namedHandler = NativeIntentHandler(
            context = context,
            clockRepository = clockRepository,
            clockAlertController = clockAlertController,
            listItemDao = listItemDao,
            listNameDao = listNameDao,
            contactAliasRepository = contactAliasRepository,
            importantDateRepository = importantDateRepository,
            calendarBirthdayLookup = calendarBirthdayLookup,
            calendarEventStore = calendarEventStore,
            memoryRepository = mockk<MemoryRepository>(relaxed = true),
            embeddingEngine = mockk<EmbeddingEngine>(relaxed = true),
            cookingConversionService = cookingConversionService,
            currencyConversionService = currencyConversionService,
            userProfileRepository = profileRepository,
            noteDao = noteDao,
            noteSmartTitleUseCase = noteSmartTitleUseCase,
            listNotificationScheduler = listNotificationScheduler,
        )
        val stored = ImportantDateEntity(label = "Nick's birthday", normalizedLabel = "nick birthday", month = 4, day = 3)
        coEvery { profileRepository.getName() } returns "Nick"
        coEvery { importantDateRepository.getAll() } returns listOf(stored)
        coEvery { importantDateRepository.deleteByLabel("Nick's birthday") } returns 1

        val result = runBlocking {
            namedHandler.handle("remove_important_date", mapOf("label" to "my birthday"))
        }

        val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
        assertEquals("Removed important date Nick's birthday.", reply.content)
        coVerify(exactly = 1) { importantDateRepository.deleteByLabel("Nick's birthday") }
    }

    @Test
    fun `list important dates returns stored entries`() {
        coEvery { importantDateRepository.getAll() } returns listOf(
            ImportantDateEntity(label = "mum's birthday", normalizedLabel = "mum birthday", month = 3, day = 15),
            ImportantDateEntity(label = "our anniversary", normalizedLabel = "our anniversary", month = 6, day = 22, year = 2018),
        )

        val result = handleIntent("list_important_dates", emptyMap())

        assertTrue(result is SkillResult.DirectReply)
        val reply = (result as SkillResult.DirectReply).content
        assertTrue(reply.contains("Important dates:"))
        assertTrue(reply.contains("mum's birthday — ${dayMonth(3, 15)}"))
        assertTrue(reply.contains("our anniversary — ${JandalDateTimeFormat.formatDate(java.time.LocalDate.of(2018, 6, 22), DateTimeDisplaySettings.current())}"))
    }

    @Test
    fun `remove important date deletes by label`() {
        val stored = ImportantDateEntity(label = "mum's birthday", normalizedLabel = "mum birthday", month = 3, day = 15)
        seedInMemoryImportantDates(stored)

        val result = handleIntent("remove_important_date", mapOf("label" to "mum's birthday"))

        assertTrue(result is SkillResult.DirectReply)
        assertEquals("Removed important date mum's birthday.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { importantDateRepository.deleteByLabel("mum's birthday") }
    }

    @Test
    fun `remove important date matches case-insensitively`() {
        val stored = ImportantDateEntity(label = "Gate test day", normalizedLabel = "gate test day", month = 5, day = 17)
        seedInMemoryImportantDates(stored)

        val result = handleIntent("remove_important_date", mapOf("label" to "gate TEST day"))

        assertEquals("Removed important date Gate test day.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { importantDateRepository.deleteByLabel("Gate test day") }
    }

    @Test
    fun `remove important date asks instead of deleting on a small label difference`() {
        val stored = ImportantDateEntity(label = "Gate test day", normalizedLabel = "gate test day", month = 5, day = 17)
        seedInMemoryImportantDates(stored)

        val result = handleIntent("remove_important_date", mapOf("label" to "Gate test days"))

        assertEquals(
            SkillResult.DirectReply("Did you mean Gate test day? Say 'remove Gate test day from important dates' to remove it."),
            result,
        )
        coVerify(exactly = 0) { importantDateRepository.deleteByLabel(any()) }
    }

    @Test
    fun `remove important date matches legacy label stored with called filler`() {
        val stored = ImportantDateEntity(label = "called Gate test day", normalizedLabel = "called gate test day", month = 5, day = 17)
        seedInMemoryImportantDates(stored)

        val result = handleIntent("remove_important_date", mapOf("label" to "Gate test day"))

        assertEquals("Removed important date called Gate test day.", (result as SkillResult.DirectReply).content)
    }

    @Test
    fun `remove important date asks which when more than one date matches`() {
        seedInMemoryImportantDates(
            ImportantDateEntity(label = "mum's birthday", normalizedLabel = "mum birthday", month = 3, day = 15),
            ImportantDateEntity(label = "dad's birthday", normalizedLabel = "dad birthday", month = 6, day = 2),
        )

        val result = handleIntent("remove_important_date", mapOf("label" to "birthday"))

        assertEquals(
            SkillResult.DirectReply(
                "I found mum's birthday and dad's birthday. Which one should I remove? Say, for example, 'remove mum's birthday from important dates'.",
            ),
            result,
        )
        coVerify(exactly = 0) { importantDateRepository.deleteByLabel(any()) }
    }

    private fun importantDateRow(label: String, month: Int = 6, day: Int = 3) = ImportantDateEntity(
        label = label,
        normalizedLabel = ImportantDateRepository.normalizeLabel(label),
        month = month,
        day = day,
    )

    /** LOW-2: seeds the in-memory repository stub, so remove tests go through the production lookup order. */
    private fun seedInMemoryImportantDates(vararg rows: ImportantDateEntity): MutableMap<String, ImportantDateEntity> {
        val dates = stubInMemoryImportantDates()
        rows.forEach { dates[ImportantDateRepository.normalizeLabel(it.label)] = it }
        return dates
    }

    private fun assertRemovalDoesNotDelete(stored: List<ImportantDateEntity>, requested: String): SkillResult {
        val dates = seedInMemoryImportantDates(*stored.toTypedArray())
        val result = handleIntent("remove_important_date", mapOf("label" to requested))
        coVerify(exactly = 0) { importantDateRepository.deleteByLabel(any()) }
        assertEquals(stored.size, dates.size, "No stored date may be removed for '$requested'")
        assertFalse(
            (result as SkillResult.DirectReply).content.startsWith("Removed important date"),
            "Removal of '$requested' must not confirm a delete",
        )
        return result
    }

    @Test
    fun `remove important date does not delete Dan's birthday when only Jordan's is saved`() {
        assertRemovalDoesNotDelete(listOf(importantDateRow("Jordan's birthday")), "Dan's birthday")
    }

    @Test
    fun `remove important date does not delete Jordan's birthday when only Dan's is saved`() {
        assertRemovalDoesNotDelete(listOf(importantDateRow("Dan's birthday")), "Jordan's birthday")
    }

    @Test
    fun `remove important date does not delete Mark's birthday when only Mary's is saved`() {
        assertRemovalDoesNotDelete(listOf(importantDateRow("Mary's birthday")), "Mark's birthday")
    }

    @Test
    fun `remove important date does not delete Dan's birthday when only Danielle's is saved`() {
        assertRemovalDoesNotDelete(listOf(importantDateRow("Danielle's birthday")), "Dan's birthday")
    }

    @Test
    fun `remove important date does not delete the birthday when only Mum's is saved`() {
        assertRemovalDoesNotDelete(listOf(importantDateRow("Mum's birthday")), "the birthday")
    }

    @Test
    fun `remove important date does not delete day when only a birthday is saved`() {
        assertRemovalDoesNotDelete(listOf(importantDateRow("Mum's birthday")), "day")
    }

    @Test
    fun `remove important date deletes a Whanau day exact match`() {
        val stored = importantDateRow("Whānau day", month = 2, day = 6)
        seedInMemoryImportantDates(stored)

        val result = handleIntent("remove_important_date", mapOf("label" to "Whānau day"))

        assertEquals("Removed important date Whānau day.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { importantDateRepository.deleteByLabel("Whānau day") }
    }

    @Test
    fun `remove important date deletes a non-Latin exact match`() {
        val stored = importantDateRow("誕生日")
        seedInMemoryImportantDates(stored)

        val result = handleIntent("remove_important_date", mapOf("label" to "誕生日"))

        assertEquals("Removed important date 誕生日.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { importantDateRepository.deleteByLabel("誕生日") }
    }

    @Test
    fun `remove important date does not delete a fuzzy match and asks instead`() {
        val result = assertRemovalDoesNotDelete(listOf(importantDateRow("Gate test day", month = 5, day = 17)), "Gate test days")

        assertEquals(
            SkillResult.DirectReply("Did you mean Gate test day? Say 'remove Gate test day from important dates' to remove it."),
            result,
        )
    }

    @Test
    fun `remove important date suggested phrase routes back to remove`() {
        seedInMemoryImportantDates(importantDateRow("Gate test day", month = 5, day = 17))

        val reply = handleIntent("remove_important_date", mapOf("label" to "Gate test days"))
        assertEquals(
            SkillResult.DirectReply("Did you mean Gate test day? Say 'remove Gate test day from important dates' to remove it."),
            reply,
        )

        val route = com.kernel.ai.core.skills.QuickIntentRouter().route("remove Gate test day from important dates")
        val match = assertInstanceOf(
            com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.RegexMatch::class.java,
            route,
        )
        assertEquals("remove_important_date", match.intent.intentName)
        assertEquals("Gate test day", match.intent.params["label"])
    }

    @Test
    fun `remove important date accent-folded label deletes whanau day exactly`() {
        val dates = seedInMemoryImportantDates(importantDateRow("Whānau day", month = 2, day = 6))

        val result = handleIntent("remove_important_date", mapOf("label" to "whanau day"))

        assertEquals("Removed important date Whānau day.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { importantDateRepository.deleteByLabel("Whānau day") }
        assertTrue(dates.isEmpty())
    }

    @Test
    fun `remove important date apostrophe-free label deletes possessive birthday exactly`() {
        val dates = seedInMemoryImportantDates(importantDateRow("Mum's birthday", month = 3, day = 15))

        val result = handleIntent("remove_important_date", mapOf("label" to "mums birthday"))

        assertEquals("Removed important date Mum's birthday.", (result as SkillResult.DirectReply).content)
        coVerify(exactly = 1) { importantDateRepository.deleteByLabel("Mum's birthday") }
        assertTrue(dates.isEmpty())
    }

    @Test
    fun `remove important date does not delete dans birthday when only Jordan's is saved after folding`() {
        assertRemovalDoesNotDelete(listOf(importantDateRow("Jordan's birthday")), "dans birthday")
    }

    @Test
    fun `remove important date does not delete Mum's birthday when only Mums' anniversary is saved`() {
        assertRemovalDoesNotDelete(listOf(importantDateRow("Mums' anniversary")), "Mum's birthday")
    }

    @Test
    fun `save important date keeps a capitalised Called label`() {
        coEvery { importantDateRepository.save("Called to the Bar anniversary", 6, 3, null) } just Runs

        handleIntent("save_important_date", mapOf("label" to "Called to the Bar anniversary", "date" to "3 June"))

        coVerify(exactly = 1) { importantDateRepository.save("Called to the Bar anniversary", 6, 3, null) }
    }

    @Test
    fun `remove important date does not claim success when delete fails`() {
        val stored = ImportantDateEntity(label = "mum's birthday", normalizedLabel = "mum birthday", month = 3, day = 15)
        coEvery { importantDateRepository.getAll() } returns listOf(stored)
        coEvery { importantDateRepository.deleteByLabel("mum's birthday") } returns 0

        val result = handleIntent("remove_important_date", mapOf("label" to "mum's birthday"))

        assertEquals(
            SkillResult.DirectReply("I couldn't find a saved date called mum's birthday."),
            result,
        )
    }

    @Test
    fun `remove important date reports no match without deleting`() {
        seedInMemoryImportantDates(
            ImportantDateEntity(label = "Gate test day", normalizedLabel = "gate test day", month = 5, day = 17),
        )

        val result = handleIntent("remove_important_date", mapOf("label" to "car registration"))

        assertEquals(
            SkillResult.DirectReply("I couldn't find a saved date called car registration."),
            result,
        )
        coVerify(exactly = 0) { importantDateRepository.deleteByLabel(any()) }
    }

    @Test
    fun `save important date strips called filler from the label`() {
        coEvery { importantDateRepository.save("Gate test day", 5, 17, null) } just Runs

        val result = handleIntent("save_important_date", mapOf("label" to "called Gate test day", "date" to "17 May"))

        assertTrue(result is SkillResult.DirectReply)
        assertEquals(
            "I'll remember Gate test day as ${dayMonth(5, 17)}.",
            (result as SkillResult.DirectReply).content,
        )
        coVerify(exactly = 1) { importantDateRepository.save("Gate test day", 5, 17, null) }
    }

    @Test
    fun `save important date strips named filler from the label`() {
        coEvery { importantDateRepository.save("Gate test day", 5, 17, null) } just Runs

        val result = handleIntent("save_important_date", mapOf("label" to "named Gate test day", "date" to "17 May"))

        coVerify(exactly = 1) { importantDateRepository.save("Gate test day", 5, 17, null) }
    }

    @Test
    fun `save important date strips that-is-called filler from the label`() {
        coEvery { importantDateRepository.save("Gate test day", 5, 17, null) } just Runs

        val result = handleIntent("save_important_date", mapOf("label" to "that is called Gate test day", "date" to "17 May"))

        coVerify(exactly = 1) { importantDateRepository.save("Gate test day", 5, 17, null) }
    }

    @Test
    fun `parseDateString resolves taught important dates before holiday lookup`() {
        val today = LocalDate.now()
        val expected = LocalDate.of(today.year, 3, 15).let {
            if (!it.isBefore(today)) it else LocalDate.of(today.year + 1, 3, 15)
        }
        coEvery { importantDateRepository.findByLabel("mum's birthday") } returns ImportantDateEntity(
            label = "mum's birthday",
            normalizedLabel = "mum birthday",
            month = 3,
            day = 15,
        )

        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "parseDateString",
            String::class.java,
        ).apply { isAccessible = true }

        val resolved = method.invoke(handler, "mum's birthday") as LocalDate?

        assertEquals(expected, resolved)
    }

    @Test
    fun `parseDateString resolves calendar birthdays when taught date missing`() {
        val today = LocalDate.now()
        val expected = LocalDate.of(today.year, 4, 5).let {
            if (!it.isBefore(today)) it else LocalDate.of(today.year + 1, 4, 5)
        }
        coEvery { importantDateRepository.findByLabel("jane's birthday") } returns null
        coEvery { importantDateRepository.findByLabel("jane") } returns null
        coEvery { importantDateRepository.getAll() } returns emptyList()
        every { calendarBirthdayLookup.findBirthday("jane's birthday") } returns CalendarBirthdayLookup.BirthdayEntry(
            label = "Jane Smith",
            normalizedLabel = "jane smith",
            month = 4,
            day = 5,
        )

        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "parseDateString",
            String::class.java,
        ).apply { isAccessible = true }

        val resolved = method.invoke(handler, "jane's birthday") as LocalDate?

        assertEquals(expected, resolved)
    }

    @Test
    fun `parseDateString resolves mapped birthday aliases through contact names`() {
        val today = LocalDate.now()
        val expected = LocalDate.of(today.year, 4, 5).let {
            if (!it.isBefore(today)) it else LocalDate.of(today.year + 1, 4, 5)
        }
        coEvery { importantDateRepository.findByLabel("my wife's birthday") } returns null
        coEvery { importantDateRepository.findByLabel("wife") } returns null
        coEvery { importantDateRepository.getAll() } returns emptyList()
        every { calendarBirthdayLookup.findBirthday("my wife's birthday") } returns null
        coEvery { contactAliasRepository.lookup("wife") } returns AliasLookup.Exact(ContactAliasEntity(
            alias = "wife",
            displayName = "Alice Smith",
            contactId = "42",
            phoneNumber = "021111222",
        ))
        every { calendarBirthdayLookup.findBirthday("Alice Smith") } returns CalendarBirthdayLookup.BirthdayEntry(
            label = "Alice Smith",
            normalizedLabel = "alice smith",
            month = 4,
            day = 5,
        )

        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "parseDateString",
            String::class.java,
        ).apply { isAccessible = true }

        val resolved = method.invoke(handler, "my wife's birthday") as LocalDate?

        assertEquals(expected, resolved)
        coVerify(exactly = 1) { contactAliasRepository.lookup("wife") }
        verify(exactly = 1) { calendarBirthdayLookup.findBirthday("Alice Smith") }
    }

    @Test
    fun `parseDateString prefers taught dates over calendar birthdays`() {
        val today = LocalDate.now()
        val expected = LocalDate.of(today.year, 3, 15).let {
            if (!it.isBefore(today)) it else LocalDate.of(today.year + 1, 3, 15)
        }
        coEvery { importantDateRepository.findByLabel("mum's birthday") } returns ImportantDateEntity(
            label = "mum's birthday",
            normalizedLabel = "mum birthday",
            month = 3,
            day = 15,
        )

        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "parseDateString",
            String::class.java,
        ).apply { isAccessible = true }

        val resolved = method.invoke(handler, "mum's birthday") as LocalDate?

        assertEquals(expected, resolved)
        verify(exactly = 0) { calendarBirthdayLookup.findBirthday(any()) }
    }

    @Test
    fun `parseDateString resolves taught important date when query includes birthday suffix`() {
        // Stored as "Freya" (name-only label), query is "Freya's birthday"
        val today = LocalDate.now()
        val expected = LocalDate.of(today.year, 8, 22).let {
            if (!it.isBefore(today)) it else LocalDate.of(today.year + 1, 8, 22)
        }
        coEvery { importantDateRepository.findByLabel("Freya's birthday") } returns null
        coEvery { importantDateRepository.findByLabel("freya") } returns ImportantDateEntity(
            label = "Freya",
            normalizedLabel = "freya",
            month = 8,
            day = 22,
        )

        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "parseDateString",
            String::class.java,
        ).apply { isAccessible = true }

        val resolved = method.invoke(handler, "Freya's birthday") as LocalDate?

        assertEquals(expected, resolved)
        verify(exactly = 0) { calendarBirthdayLookup.findBirthday(any()) }
    }

    @Test
    fun `parseDateString resolves taught important date via fuzzy Room DB match when spelling differs`() {
        // Stored as "Emilie", query uses STT spelling "Emily"
        val today = LocalDate.now()
        val expected = LocalDate.of(today.year, 11, 19).let {
            if (!it.isBefore(today)) it else LocalDate.of(today.year + 1, 11, 19)
        }
        val emilieEntity = ImportantDateEntity(
            label = "Emilie",
            normalizedLabel = "emilie",
            month = 11,
            day = 19,
        )
        coEvery { importantDateRepository.findByLabel("Emily's birthday") } returns null
        coEvery { importantDateRepository.findByLabel("emily") } returns null
        coEvery { importantDateRepository.getAll() } returns listOf(emilieEntity)
        every { calendarBirthdayLookup.findBirthday(any()) } returns null

        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "parseDateString",
            String::class.java,
        ).apply { isAccessible = true }

        val resolved = method.invoke(handler, "Emily's birthday") as LocalDate?

        assertEquals(expected, resolved)
    }


    @Test
    fun `parseDateString resolves non-birthday important date via fuzzy match when STT spelling differs`() {
        // Stored as "Reuben moving out", STT produces "Ruben moving out" (one letter diff)
        val today = LocalDate.now()
        val expected = LocalDate.of(today.year, 8, 15).let {
            if (!it.isBefore(today)) it else LocalDate.of(today.year + 1, 8, 15)
        }
        val entity = ImportantDateEntity(
            label = "Reuben moving out",
            normalizedLabel = "reuben moving out",
            month = 8,
            day = 15,
        )
        coEvery { importantDateRepository.findByLabel("Ruben moving out") } returns null
        coEvery { importantDateRepository.getAll() } returns listOf(entity)

        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "parseDateString",
            String::class.java,
        ).apply { isAccessible = true }

        val resolved = method.invoke(handler, "Ruben moving out") as LocalDate?

        assertEquals(expected, resolved)
    }

    @Test
    fun `get_date_diff answers King's Birthday offline even when calendar permission is denied`() {
        // #2447: a holiday is not a calendar birthday, so no CalendarLookup prompt.
        stubNoStoredOrCalendarDates(hasCalendarPermission = false)

        val result = handleIntent("get_date_diff", mapOf("target_date" to "King's Birthday"))

        assertInstanceOf(SkillResult.DirectReply::class.java, result, "result=$result")
        assertTrue((result as SkillResult.DirectReply).content.contains("Jun"), "result=$result")
    }

    @Test
    fun `get_date_diff answers Matariki for an explicit year in the table`() {
        stubNoStoredOrCalendarDates(hasCalendarPermission = false)

        val result = handleIntent("get_date_diff", mapOf("target_date" to "Matariki 2027"))

        assertInstanceOf(SkillResult.DirectReply::class.java, result, "result=$result")
        assertTrue((result as SkillResult.DirectReply).content.contains("Jun"), "result=$result")
    }

    @Test
    fun `get_date_diff says Matariki is not set for a year outside the table`() {
        stubNoStoredOrCalendarDates(hasCalendarPermission = false)

        val result = handleIntent("get_date_diff", mapOf("target_date" to "Matariki 2060"))

        assertInstanceOf(SkillResult.DirectReply::class.java, result, "result=$result")
        assertEquals(
            "The Matariki date for 2060 isn't set yet.",
            (result as SkillResult.DirectReply).spokenSummary,
        )
    }

    @Test
    fun `get_date_diff a named person's King birthday still uses the calendar`() {
        // #2447 review: only a royal birthday phrase is excluded. "Mike King's birthday" is a calendar birthday.
        stubNoStoredOrCalendarDates(hasCalendarPermission = true)
        every { calendarBirthdayLookup.findBirthday("Mike King's birthday") } returns
            CalendarBirthdayLookup.BirthdayEntry("Mike King", "mike king", 3, 14)

        val result = handleIntent("get_date_diff", mapOf("target_date" to "Mike King's birthday"))

        assertInstanceOf(SkillResult.DirectReply::class.java, result, "result=$result")
        assertTrue((result as SkillResult.DirectReply).content.contains("Mar"), "result=$result")
    }

    @Test
    fun `get_date_diff a named person's King birthday asks for calendar permission when denied`() {
        stubNoStoredOrCalendarDates(hasCalendarPermission = false)

        val result = handleIntent("get_date_diff", mapOf("target_date" to "Mike King's birthday"))

        assertCapabilityRequired(result, CapabilityKey.CalendarLookup, "get_date_diff")
    }

    @Test
    fun `get_date_diff queen's birthday never requests calendar permission`() {
        stubNoStoredOrCalendarDates(hasCalendarPermission = false)

        val result = handleIntent("get_date_diff", mapOf("target_date" to "Queen's birthday"))

        assertFalse(result is SkillResult.CapabilityRequired, "result=$result")
    }

    @Test
    fun `get_date_diff resolves Christmas with no stored dates`() {
        coEvery { importantDateRepository.findByLabel(any()) } returns null
        coEvery { importantDateRepository.getAll() } returns emptyList()

        val result = handleIntent("get_date_diff", mapOf("target_date" to "Christmas"))

        assertInstanceOf(SkillResult.DirectReply::class.java, result, "result=$result")
    }

    @Test
    fun `get_date_diff with an unparseable target falls through to the model without the developer string`() {
        // #2436: "When's the best time to visit" reached get_date_diff with a non-date target. Hand it to Gemma.
        // No stored important dates: the relaxed mock would return a blank date (month 0) for these lookups.
        coEvery { importantDateRepository.findByLabel(any()) } returns null
        coEvery { importantDateRepository.getAll() } returns emptyList()
        val result = handleIntent("get_date_diff", mapOf("target_date" to "best time to visit"))

        assertTrue(result is SkillResult.Failure, "result=$result")
        val failure = result as SkillResult.Failure
        assertEquals("get_date_diff", failure.skillName, "result=$failure")
        assertTrue(failure.fallThroughToModel, "result=$failure")
        assertFalse(failure.error.contains("Could not parse"), "error=${failure.error}")
        assertEquals("get_date_diff: could not parse \"best time to visit\"", failure.technicalDetail)
    }

    @Test
    fun `get_date_diff resolves a stored custom label and a next weekday for when-questions`() {
        // #2436: the "when is" route keeps custom labels and weekday targets; they resolve, not fall through.
        coEvery { importantDateRepository.findByLabel(any()) } returns null
        coEvery { importantDateRepository.getAll() } returns emptyList()
        coEvery { importantDateRepository.findByLabel("payday") } returns
            ImportantDateEntity(label = "payday", normalizedLabel = "payday", month = 12, day = 25)

        val payday = handleIntent("get_date_diff", mapOf("target_date" to "payday"))
        val nextFriday = handleIntent("get_date_diff", mapOf("target_date" to "next Friday"))

        assertInstanceOf(SkillResult.DirectReply::class.java, payday, "payday=$payday")
        assertInstanceOf(SkillResult.DirectReply::class.java, nextFriday, "nextFriday=$nextFriday")
    }

    @Test
    fun `get_date_diff since uses the most recent recurring important date`() {
        val today = LocalDate.now()
        val expected = LocalDate.of(today.year, 3, 1).let {
            if (!it.isAfter(today)) it else LocalDate.of(today.year - 1, 3, 1)
        }
        coEvery { importantDateRepository.findByLabel("wedding anniversary") } returns null
        coEvery { importantDateRepository.findByLabel("my wedding anniversary") } returns ImportantDateEntity(
            label = "my wedding anniversary",
            normalizedLabel = "wedding anniversary",
            month = 3,
            day = 1,
            year = 2018,
        )

        val result = handleIntent("get_date_diff", mapOf("target_date" to "my wedding anniversary", "direction" to "since"))

        assertTrue(result is SkillResult.DirectReply, result.toString())
        val content = (result as SkillResult.DirectReply).content
        assertTrue(content.contains("ago"), content)
        assertTrue(content.contains(JandalDateTimeFormat.formatDateWithWeekday(expected, DateTimeDisplaySettings.current())), content)
    }

    @Test
    fun `get_date_diff mum birthday requires calendar permission when lookup denied`() {
        stubNoStoredOrCalendarDates(hasCalendarPermission = false)

        val result = handleIntent("get_date_diff", mapOf("target_date" to "mum's birthday"))

        val required = assertCapabilityRequired(result, CapabilityKey.CalendarLookup, "get_date_diff")
        assertEquals(mapOf("target_date" to "mum's birthday"), required.contextParams)
    }

    @Test
    fun `get_date_diff anniversary does not ask for calendar permission and offers add when nothing matches`() {
        stubNoStoredOrCalendarDates(hasCalendarPermission = false)

        val result = handleIntent("get_date_diff", mapOf("target_date" to "our anniversary"))

        val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
        assertEquals(
            "Couldn't find our anniversary in your important dates, no dramas. " +
                "Say \"our anniversary is 3 June\" to teach me.",
            failure.error,
        )
        assertEquals(
            listOf(
                SettingsAction(
                    label = "Add an important date",
                    deepLink = SettingsDeepLink("important_dates", mapOf("add" to "true", "label" to "our anniversary")),
                ),
            ),
            failure.actions,
        )
        verify(exactly = 0) { calendarBirthdayLookup.hasPermission() }
    }

    @Test
    fun `get_date_diff birthday with permission and empty calendar says calendar has no birthdays`() {
        stubNoStoredOrCalendarDates(hasCalendarPermission = true)

        val result = handleIntent("get_date_diff", mapOf("target_date" to "mum's birthday"))

        val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
        assertEquals(
            "Couldn't find mum's birthday. Android Calendar has no birthdays yet, and contact accounts need to " +
                "sync them first. Say \"mum's birthday is 3 June\" to teach me.",
            failure.error,
        )
        assertEquals(
            listOf(
                SettingsAction(
                    label = "Add an important date",
                    deepLink = SettingsDeepLink("important_dates", mapOf("add" to "true", "label" to "mum's birthday")),
                ),
                SettingsAction(
                    label = "Open Important dates",
                    deepLink = SettingsDeepLink("important_dates"),
                ),
            ),
            failure.actions,
        )
    }

    @Test
    fun `get_date_diff birthday with permission and calendar birthdays that do not match returns not-found with add`() {
        stubNoStoredOrCalendarDates(hasCalendarPermission = true)
        every { calendarBirthdayLookup.getAllBirthdays() } returns listOf(
            CalendarBirthdayLookup.BirthdayEntry(label = "Freya", normalizedLabel = "freya", month = 6, day = 22),
        )

        val result = handleIntent("get_date_diff", mapOf("target_date" to "Sam's birthday"))

        val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
        assertEquals(
            "Couldn't find Sam's birthday in your important dates or Android Calendar, no dramas. " +
                "Say \"Sam's birthday is 3 June\" to teach me.",
            failure.error,
        )
        assertEquals(
            listOf(
                SettingsAction(
                    label = "Add an important date",
                    deepLink = SettingsDeepLink("important_dates", mapOf("add" to "true", "label" to "Sam's birthday")),
                ),
            ),
            failure.actions,
        )
    }

    @Test
    fun `get_date_diff birthday with saved dates and empty calendar still says calendar has no birthdays`() {
        stubNoStoredOrCalendarDates(hasCalendarPermission = true)
        coEvery { importantDateRepository.getAll() } returns listOf(
            ImportantDateEntity(label = "Freya", normalizedLabel = "freya", month = 6, day = 22, year = null),
        )

        val result = handleIntent("get_date_diff", mapOf("target_date" to "Sam's birthday"))

        val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
        assertEquals(
            "Couldn't find Sam's birthday. Android Calendar has no birthdays yet, and contact accounts need to " +
                "sync them first. Say \"Sam's birthday is 3 June\" to teach me.",
            failure.error,
        )
        assertEquals(2, failure.actions.size)
    }


    @Test
    fun `get_date_diff parseable month day does not require calendar permission`() {
        stubNoStoredOrCalendarDates(hasCalendarPermission = false)

        val result = handleIntent("get_date_diff", mapOf("target_date" to "25 December"))

        assertInstanceOf(SkillResult.DirectReply::class.java, result)
        verify(exactly = 0) { calendarBirthdayLookup.hasPermission() }
    }

    @Test
    fun `get_date_diff relative weekday does not require calendar permission`() {
        stubNoStoredOrCalendarDates(hasCalendarPermission = false)

        val result = handleIntent("get_date_diff", mapOf("target_date" to "next Friday"))

        assertInstanceOf(SkillResult.DirectReply::class.java, result)
        verify(exactly = 0) { calendarBirthdayLookup.hasPermission() }
    }

    @Test
    fun `a part of the day without a time leaves the event without one, so the declaration has the model choose it`() {
        // 2026-12-28 is a Monday.
        val clock = java.time.Clock.fixed(java.time.Instant.parse("2026-12-28T00:00:00Z"), java.time.ZoneOffset.UTC)
        assertEquals(java.time.LocalDate.of(2026, 12, 29) to null, resolveCalendarSchedule("Tuesday morning", null, clock))
        assertEquals(java.time.LocalDate.of(2026, 12, 29) to "09:00", resolveCalendarSchedule("Tuesday morning", "09:00", clock))
        assertTrue(com.kernel.ai.core.skills.KernelAIToolSet.nativeDeclarationText().contains("A day and a part of the day are enough: choose time and duration, don't ask."))
    }

    @Test
    fun `calculate_arithmetic without an expression sends the model a repair hint`() {
        listOf(emptyMap(), mapOf("expression" to " ")).forEach { params ->
            val result = handleIntent("calculate_arithmetic", params) as SkillResult.Failure

            assertTrue(result.modelHint.orEmpty().contains("open_app"), "$params: $result")
            assertTrue(result.modelHint.orEmpty().contains("If the user gave a sum, call again with expression"), "$params: $result")
            assertFalse(result.error.contains("open_app"), "The hint must not be the user's text: $result")
        }
    }

    @Test
    fun `calculate_arithmetic returns deterministic direct reply`() {
        val result = handleIntent("calculate_arithmetic", mapOf("expression" to "18.5% of 240"))

        assertEquals(SkillResult.DirectReply("The result is 44.4."), result)
    }

    @Test
    fun `calculate_arithmetic with money output writes cents under one dollar (#2759)`() {
        val result = handleIntent(
            "calculate_arithmetic",
            mapOf("expression" to "4.50 minus 3.99", "output" to "money"),
        )

        assertEquals(SkillResult.DirectReply("The result is 51 cents."), result)
    }

    @Test
    fun `calculate_arithmetic with money output writes dollars at one dollar or more (#2759)`() {
        val result = handleIntent(
            "calculate_arithmetic",
            mapOf("expression" to "1.50 plus 2.25", "output" to "money"),
        )

        assertEquals(SkillResult.DirectReply("The result is \$3.75."), result)
    }

    @Test
    fun `calculate_arithmetic with money output marks an inexact result approximate (#2759)`() {
        val result = handleIntent(
            "calculate_arithmetic",
            mapOf("expression" to "10 / 3", "output" to "money"),
        )

        assertEquals(SkillResult.DirectReply("The result is approximately \$3.33."), result)
    }

    @Test
    fun `calculate_arithmetic with money output speaks a million or more in scale words (#2759 review)`() {
        val result = handleIntent(
            "calculate_arithmetic",
            mapOf("expression" to "1234567.89 plus 0", "output" to "money"),
        )

        assertEquals(
            SkillResult.DirectReply(
                "The result is \$1234567.89.",
                spokenSummary = "The result is about 1.23 million dollars.",
            ),
            result,
        )
    }

    @Test
    fun `calculate_arithmetic with negative money output speaks minus once at a million or more (#2759 review)`() {
        val result = handleIntent(
            "calculate_arithmetic",
            mapOf("expression" to "-1234567.89 plus 0", "output" to "money"),
        )

        assertEquals(
            SkillResult.DirectReply(
                "The result is -\$1234567.89.",
                spokenSummary = "The result is about minus 1.23 million dollars.",
            ),
            result,
        )
    }

    @Test
    fun `calculate_arithmetic rounds spoken summary for approximate replies`() {
        val result = handleIntent("calculate_arithmetic", mapOf("expression" to "1 / 3"))

        assertEquals(
            SkillResult.DirectReply(
                "The result is approximately 0.3333.",
                spokenSummary = "The result is approximately 0.333.",
            ),
            result,
        )
    }

    @Test
    fun `calculate_arithmetic rounds written approximate result to four decimal places`() {
        val result = handleIntent("calculate_arithmetic", mapOf("expression" to "sqrt(21)"))

        assertEquals(
            SkillResult.DirectReply(
                "The result is approximately 4.5826.",
                spokenSummary = "The result is approximately 4.58.",
            ),
            result,
        )
    }

    @Test
    fun `calculate_arithmetic rounds HALF_UP in written approximate results`() {
        assertEquals("The result is approximately 3.3333.", arithmeticContent("10 / 3"))
        assertEquals("The result is approximately 0.6667.", arithmeticContent("2 / 3"))
    }

    @Test
    fun `calculate_arithmetic shows exact results in full without approximately`() {
        assertEquals("The result is 4.", arithmeticContent("12 / 3"))
        assertEquals("The result is 4165.", arithmeticContent("245 * 17"))
        assertEquals("The result is 0.3.", arithmeticContent("0.1 + 0.2"))
    }

    @Test
    fun `calculate_arithmetic keeps tiny approximate results readable with six significant figures`() {
        assertEquals("The result is approximately 0.00003333.", arithmeticContent("1 / 30000"))
    }

    @Test
    fun `calculate_arithmetic keeps large approximate results readable with six significant figures`() {
        assertEquals("The result is approximately 14142135624.", arithmeticContent("sqrt(2) * 10000000000"))
    }

    @Test
    fun `calculate_arithmetic shows large exact product in full`() {
        assertEquals("The result is 123456789000.", arithmeticContent("123456789 * 1000"))
    }

    @Test
    fun `calculate_arithmetic speaks tiny approximate result with three significant figures`() {
        assertEquals("The result is approximately 0.0000333.", arithmeticSpoken("1 / 30000"))
    }

    @Test
    fun `calculate_arithmetic speaks tiny negative approximate result without negative zero`() {
        assertEquals("The result is approximately -0.0000333.", arithmeticSpoken("-1 / 30000"))
    }

    @Test
    fun `calculate_arithmetic uses four significant figures below one in written text`() {
        assertEquals("The result is approximately 0.0001429.", arithmeticContent("1 / 7000"))
        assertEquals("The result is approximately 0.0001.", arithmeticContent("1 / 9999"))
        assertEquals("The result is approximately 0.00009999.", arithmeticContent("1 / 10001"))
    }

    @Test
    fun `calculate_arithmetic uses three significant figures below one in spoken text`() {
        assertEquals("The result is approximately 0.000143.", arithmeticSpoken("1 / 7000"))
        assertEquals("The result is approximately 0.667.", arithmeticSpoken("2 / 3"))
        assertEquals("The result is approximately -0.143.", arithmeticSpoken("-1 / 7"))
    }

    @Test
    fun `calculate_arithmetic switches to whole numbers at one billion`() {
        assertEquals("The result is approximately 999999999.6667.", arithmeticContent("999999999 + 2 / 3"))
        assertEquals("The result is approximately 1 billion.", arithmeticSpoken("999999999 + 2 / 3"))
        assertEquals("The result is approximately 1000000001.", arithmeticContent("1000000000 + 2 / 3"))
        assertEquals("The result is approximately 1 billion.", arithmeticSpoken("1000000000 + 2 / 3"))
    }

    @Test
    fun `calculate_arithmetic speaks millions and billions with scale words`() {
        assertEquals("The result is approximately 3.33 million.", arithmeticSpoken("10000000 / 3"))
        assertEquals("The result is approximately 1 million.", arithmeticSpoken("1000000 + 1 / 3"))
        assertEquals("The result is approximately 14.1 billion.", arithmeticSpoken("sqrt(2) * 10000000000"))
        assertEquals("The result is approximately 1 million.", arithmeticSpoken("999999.999 + 2 / 3"))
    }

    @Test
    fun `calculate_arithmetic speaks exact large results with scale words`() {
        assertEquals("The result is 2000000.", arithmeticContent("2 * 1000000"))
        assertEquals("The result is 2 million.", arithmeticSpoken("2 * 1000000"))
        assertEquals("The result is about 123 billion.", arithmeticSpoken("123456789 * 1000"))
        assertEquals("The result is 1.5 trillion.", arithmeticSpoken("1.5 * 1000000000000"))
    }

    @Test
    fun `calculate_arithmetic keeps explicit round scale through unary minus and abs`() {
        assertEquals("The result is approximately -3.333333.", arithmeticContent("-round(10/3, 6)"))
        assertEquals("The result is approximately 3.333333.", arithmeticContent("abs(round(-10/3, 6))"))
    }

    @Test
    fun `calculate_arithmetic keeps trailing zeros of explicit round scale`() {
        assertEquals("The result is 1.0000.", arithmeticContent("round(0.99999, 4)"))
    }

    @Test
    fun `calculate_arithmetic shows explicit round scale without re-rounding`() {
        assertEquals("The result is approximately 3.333333.", arithmeticContent("round(10/3, 6)"))
        assertEquals("The result is approximately 3.333333.", arithmeticSpoken("round(10/3, 6)"))
    }

    @Test
    fun `calculate_arithmetic speaks exact results above trillion with scale words`() {
        assertEquals("The result is 10 quadrillion.", arithmeticSpoken("10000000000000000"))
        assertEquals("The result is 1 quintillion.", arithmeticSpoken("1000000000000000000"))
    }

    @Test
    fun `calculate_arithmetic floors inexact products without dropping whole numbers`() {
        assertEquals("The result is approximately 10.", arithmeticContent("floor(10/3*3)"))
    }

    @Test
    fun `calculate_arithmetic keeps tiny quotients readable instead of rounding to zero`() {
        assertEquals(
            "The result is approximately 0.000000000000000000003333.",
            arithmeticContent("1 / (3 * 10^20)"),
        )
    }

    @Test
    fun `calculate_arithmetic speaks large explicit rounds readably`() {
        assertEquals("The result is approximately 33.3 million.", arithmeticSpoken("round(10^8/3, 0)"))
        assertEquals("The result is approximately 3.33 times ten to the 24.", arithmeticSpoken("round(10^25/3, 1)"))
    }

    @Test
    fun `calculate_arithmetic speaks tiny results with an exponent instead of a run of ohs`() {
        assertEquals(
            "The result is approximately 3.33 times ten to the minus 21.",
            arithmeticSpoken("1 / (3 * 10^20)"),
        )
        assertEquals(
            "The result is approximately 8.88 times ten to the minus 16.",
            arithmeticSpoken("2^-50"),
        )
        assertEquals(
            "The result is approximately 3.3 times ten to the minus 9.",
            arithmeticSpoken("round(1/(3*10^8), 10)"),
        )
    }

    @Test
    fun `calculate_arithmetic keeps two-decimal spoken summary for normal approximate results`() {
        assertEquals("The result is approximately 4.58.", arithmeticSpoken("sqrt(21)"))
    }

    private fun arithmeticContent(expression: String): String =
        (handleIntent("calculate_arithmetic", mapOf("expression" to expression)) as SkillResult.DirectReply).content

    private fun arithmeticSpoken(expression: String): String? =
        (handleIntent("calculate_arithmetic", mapOf("expression" to expression)) as SkillResult.DirectReply).spokenSummary

    @Test
    fun `calculate_arithmetic reports malformed expressions cleanly`() {
        val result = handleIntent("calculate_arithmetic", mapOf("expression" to "2 + )"))

        assertEquals(
            SkillResult.Failure(
                "calculate_arithmetic",
                "I didn't expect ')' in that calculation.",
                technicalDetail = "Unexpected token ')'",
            ),
            result,
        )
    }

    @Test
    fun `convert_units returns deterministic direct reply`() {
        val result = handleIntent("convert_units", mapOf("value" to "5", "from_unit" to "miles", "to_unit" to "km"))

        assertEquals(
            SkillResult.DirectReply(
                "5 miles is 8.04672 kilometers.",
                spokenSummary = "5 miles is 8.05 kilometers.",
            ),
            result,
        )
    }

    @Test
    fun `convert_units rounds spoken summary for approximate replies`() {
        val result = handleIntent("convert_units", mapOf("value" to "100", "from_unit" to "m", "to_unit" to "yards"))

        assertEquals(
            SkillResult.DirectReply(
                "100 meters is approximately 109.36132983 yards.",
                spokenSummary = "100 meters is approximately 109.36 yards.",
            ),
            result,
        )
    }

    @Test
    fun `convert_units supports kitchen volume replies`() {
        val result = handleIntent("convert_units", mapOf("value" to "2", "from_unit" to "liters", "to_unit" to "cups"))

        assertEquals(
            SkillResult.DirectReply(
                "2 liters is 8 cups.",
                spokenSummary = null,
            ),
            result,
        )
    }

    @Test
    fun `convert_units supports temperature replies`() {
        val result = handleIntent("convert_units", mapOf("value" to "32", "from_unit" to "fahrenheit", "to_unit" to "celsius"))

        assertEquals(
            SkillResult.DirectReply("32 degrees Fahrenheit is 0 degrees Celsius."),
            result,
        )
    }

    @Test
    fun `convert_units formats mixed feet and inches replies`() {
        val result = handleIntent("convert_units", mapOf("value" to "189", "from_unit" to "cm", "to_unit" to "inches"))

        assertEquals(
            SkillResult.DirectReply(
                "189 centimeters is approximately 6 feet and 2.40944882 inches (74.40944882 inches).",
                spokenSummary = "189 centimeters is approximately 6 feet and 2.4 inches.",
            ),
            result,
        )
    }

    @Test
    fun `convert_units supports normalized mixed feet and inches input`() {
        val result = handleIntent("convert_units", mapOf("value" to "74", "from_unit" to "inches", "to_unit" to "cm"))

        assertEquals(
            SkillResult.DirectReply(
                "74 inches is 187.96 centimeters.",
                spokenSummary = null,
            ),
            result,
        )
    }

    @Test
    fun `convert_units supports spoken speed aliases normalized from voice`() {
        val result = handleIntent("convert_units", mapOf("value" to "100", "from_unit" to "kilometers per hour", "to_unit" to "metres per second"))

        assertEquals(
            SkillResult.DirectReply(
                "100 kilometers per hour is approximately 27.77777778 meters per second.",
                spokenSummary = "100 kilometers per hour is approximately 27.78 meters per second.",
            ),
            result,
        )
    }

    @Test
    fun `convert_units rounds spoken exact gallon to liter reply`() {
        val result = handleIntent("convert_units", mapOf("value" to "1", "from_unit" to "gallon", "to_unit" to "litres"))

        assertEquals(
            SkillResult.DirectReply(
                "1 gallon is 3.785411784 liters.",
                spokenSummary = "1 gallon is 3.79 liters.",
            ),
            result,
        )
    }

    @Test
    fun `convert_units reports unsupported units cleanly`() {
        val result = handleIntent("convert_units", mapOf("value" to "5", "from_unit" to "miles", "to_unit" to "parsecs"))

        assertEquals(
            SkillResult.Failure(
                "convert_units",
                "I don't know the unit 'parsecs'.",
                technicalDetail = "Unsupported unit 'parsecs'",
            ),
            result,
        )
    }

    @Test
    fun `convert_units explains units that measure different things`() {
        val result = handleIntent("convert_units", mapOf("value" to "5", "from_unit" to "kg", "to_unit" to "km"))

        assertEquals(
            SkillResult.Failure(
                "convert_units",
                "I can't convert kilograms to kilometers; they measure different things.",
                technicalDetail = "Cannot convert kilograms to kilometers",
            ),
            result,
        )
    }

    @Test
    fun `convert_units explains temperatures below absolute zero`() {
        val result = handleIntent(
            "convert_units",
            mapOf("value" to "-500", "from_unit" to "celsius", "to_unit" to "fahrenheit"),
        )

        assertEquals(
            SkillResult.Failure(
                "convert_units",
                "That temperature is below absolute zero, the lowest possible temperature.",
                technicalDetail = "Temperature cannot be below absolute zero",
            ),
            result,
        )
    }

    @Test
    fun `convert_units explains negative values`() {
        val result = handleIntent("convert_units", mapOf("value" to "-5", "from_unit" to "miles", "to_unit" to "km"))

        assertEquals(
            SkillResult.Failure(
                "convert_units",
                "I can't convert a negative value.",
                technicalDetail = "Conversion value must be non-negative",
            ),
            result,
        )
    }

    @Test
    fun `calculate_arithmetic explains division by zero`() {
        val result = handleIntent("calculate_arithmetic", mapOf("expression" to "5 / 0"))

        assertEquals(
            SkillResult.Failure(
                "calculate_arithmetic",
                "I can't divide by zero.",
                technicalDetail = "Division by zero is undefined",
            ),
            result,
        )
    }

    @Test
    fun `convert_units accepts from-to, source-target and unit_from-unit_to aliases`() {
        val canonical = handleIntent("convert_units", mapOf("value" to "5", "from_unit" to "miles", "to_unit" to "km"))
        for ((fromKey, toKey) in listOf("from" to "to", "source" to "target", "source_unit" to "target_unit", "unit_from" to "unit_to")) {
            val result = handleIntent("convert_units", mapOf("value" to "5", fromKey to "miles", toKey to "km"))
            assertEquals(canonical, result, "aliases $fromKey/$toKey")
        }
    }

    @Test
    fun `convert_units missing source unit gives a friendly reply and keeps the raw detail`() {
        val result = handleIntent("convert_units", mapOf("value" to "3.75", "to_unit" to "ml"))

        assertEquals(
            SkillResult.Failure(
                "convert_units",
                "Sorry, I couldn't work out that conversion. Try 'convert 3/4 cup to ml'.",
                technicalDetail = "No source unit provided",
            ),
            result,
        )
    }

    @Test
    fun `convert_cooking_measure returns truthful direct reply with assumptions`() {
        every {
            cookingConversionService.convert("3", "tbsp", "butter", "g")
        } returns CookingConversionService.Result(
            inputAmount = java.math.BigDecimal("3"),
            fromUnit = CookingConversionService.SupportedUnit(
                category = CookingConversionService.UnitCategory.VOLUME,
                canonicalName = "tbsp",
                contentLabel = "tbsp",
                spokenSingularName = "tablespoon",
                spokenPluralName = "tablespoons",
                millilitersPerUnit = java.math.BigDecimal("15"),
                aliases = setOf("tbsp"),
                assumptionText = "tablespoons are treated as 15 mL",
            ),
            toUnit = CookingConversionService.SupportedUnit(
                category = CookingConversionService.UnitCategory.MASS,
                canonicalName = "g",
                contentLabel = "g",
                spokenSingularName = "gram",
                spokenPluralName = "grams",
                gramsPerUnit = java.math.BigDecimal.ONE,
                aliases = setOf("g"),
            ),
            ingredientLabel = "butter",
            outputAmount = java.math.BigDecimal("42"),
            assumptionTexts = listOf("tablespoons are treated as 15 mL"),
            usedIngredientDensity = true,
        )

        val result = handleIntent(
            "convert_cooking_measure",
            mapOf("amount" to "3", "from_unit" to "tbsp", "ingredient" to "butter", "to_unit" to "g"),
        )

        assertEquals(
            SkillResult.DirectReply(
                "3 tbsp butter weighs approximately 42 g. This uses the built-in butter cooking conversion. Tablespoons are treated as 15 mL. Exact amounts can vary by brand and packing.",
                spokenSummary = "3 tablespoons butter weighs approximately 42 grams using the built-in butter cooking conversion.",
            ),
            result,
        )
    }

    @Test
    fun `convert_cooking_measure defaults missing target unit to grams`() {
        every {
            cookingConversionService.convert("3", "tbsp", "butter", "g")
        } returns CookingConversionService.Result(
            inputAmount = java.math.BigDecimal("3"),
            fromUnit = CookingConversionService.SupportedUnit(
                category = CookingConversionService.UnitCategory.VOLUME,
                canonicalName = "tbsp",
                contentLabel = "tbsp",
                spokenSingularName = "tablespoon",
                spokenPluralName = "tablespoons",
                millilitersPerUnit = java.math.BigDecimal("15"),
                aliases = setOf("tbsp"),
            ),
            toUnit = CookingConversionService.SupportedUnit(
                category = CookingConversionService.UnitCategory.MASS,
                canonicalName = "g",
                contentLabel = "g",
                spokenSingularName = "gram",
                spokenPluralName = "grams",
                gramsPerUnit = java.math.BigDecimal.ONE,
                aliases = setOf("g"),
            ),
            ingredientLabel = "butter",
            outputAmount = java.math.BigDecimal("42"),
            assumptionTexts = emptyList(),
            usedIngredientDensity = true,
        )

        handleIntent(
            "convert_cooking_measure",
            mapOf("amount" to "3", "from_unit" to "tbsp", "ingredient" to "butter"),
        )

        verify { cookingConversionService.convert("3", "tbsp", "butter", "g") }
    }

    @Test
    fun `convert_cooking_measure mass to volume uses is phrasing`() {
        every {
            cookingConversionService.convert("400", "g", "plain flour", "cups")
        } returns CookingConversionService.Result(
            inputAmount = java.math.BigDecimal("400"),
            fromUnit = CookingConversionService.SupportedUnit(
                category = CookingConversionService.UnitCategory.MASS,
                canonicalName = "g",
                contentLabel = "g",
                spokenSingularName = "gram",
                spokenPluralName = "grams",
                gramsPerUnit = java.math.BigDecimal.ONE,
                aliases = setOf("g"),
            ),
            toUnit = CookingConversionService.SupportedUnit(
                category = CookingConversionService.UnitCategory.VOLUME,
                canonicalName = "cup",
                contentLabel = "cup",
                spokenSingularName = "cup",
                spokenPluralName = "cups",
                millilitersPerUnit = java.math.BigDecimal("250"),
                aliases = setOf("cup"),
                assumptionText = "cups are treated as 250 mL",
            ),
            ingredientLabel = "plain flour",
            outputAmount = java.math.BigDecimal("2.6666666667"),
            assumptionTexts = listOf("cups are treated as 250 mL"),
            usedIngredientDensity = true,
        )

        val result = handleIntent(
            "convert_cooking_measure",
            mapOf("amount" to "400", "from_unit" to "g", "ingredient" to "plain flour", "to_unit" to "cups"),
        )

        assertEquals(
            SkillResult.DirectReply(
                "400 g plain flour is approximately 2.67 cups. This uses the built-in plain flour cooking conversion. Cups are treated as 250 mL. Exact amounts can vary by brand and packing.",
                spokenSummary = "400 grams plain flour is approximately 2.67 cups using the built-in plain flour cooking conversion.",
            ),
            result,
        )
    }

    @Test
    fun `convert_cooking_measure weigh phrasing supports larger physical mass targets`() {
        every {
            cookingConversionService.convert("2", "gallons", "milk", "pounds")
        } returns CookingConversionService.Result(
            inputAmount = java.math.BigDecimal("2"),
            fromUnit = CookingConversionService.SupportedUnit(
                category = CookingConversionService.UnitCategory.VOLUME,
                canonicalName = "gal",
                contentLabel = "gal",
                spokenSingularName = "gallon",
                spokenPluralName = "gallons",
                millilitersPerUnit = java.math.BigDecimal("3785.411784"),
                aliases = setOf("gallons"),
            ),
            toUnit = CookingConversionService.SupportedUnit(
                category = CookingConversionService.UnitCategory.MASS,
                canonicalName = "lb",
                contentLabel = "lb",
                spokenSingularName = "pound",
                spokenPluralName = "pounds",
                gramsPerUnit = java.math.BigDecimal("453.59237"),
                aliases = setOf("pounds"),
            ),
            ingredientLabel = "milk",
            outputAmount = java.math.BigDecimal("17.1915331712"),
            assumptionTexts = emptyList(),
            usedIngredientDensity = true,
        )

        val result = handleIntent(
            "convert_cooking_measure",
            mapOf("amount" to "2", "from_unit" to "gallons", "ingredient" to "milk", "to_unit" to "pounds"),
        )

        assertEquals(
            SkillResult.DirectReply(
                "2 gal milk weighs approximately 17.19 lb. This uses the built-in milk cooking conversion. Exact amounts can vary by brand and packing.",
                spokenSummary = "2 gallons milk weighs approximately 17.19 pounds using the built-in milk cooking conversion.",
            ),
            result,
        )
    }

    @Test
    fun `convert_cooking_measure same category uses kitchen assumption wording`() {
        every {
            cookingConversionService.convert("3", "tbsp", "butter", "ml")
        } returns CookingConversionService.Result(
            inputAmount = java.math.BigDecimal("3"),
            fromUnit = CookingConversionService.SupportedUnit(
                category = CookingConversionService.UnitCategory.VOLUME,
                canonicalName = "tbsp",
                contentLabel = "tbsp",
                spokenSingularName = "tablespoon",
                spokenPluralName = "tablespoons",
                millilitersPerUnit = java.math.BigDecimal("15"),
                aliases = setOf("tbsp"),
                assumptionText = "tablespoons are treated as 15 mL",
            ),
            toUnit = CookingConversionService.SupportedUnit(
                category = CookingConversionService.UnitCategory.VOLUME,
                canonicalName = "mL",
                contentLabel = "mL",
                spokenSingularName = "milliliter",
                spokenPluralName = "milliliters",
                millilitersPerUnit = java.math.BigDecimal.ONE,
                aliases = setOf("mL"),
            ),
            ingredientLabel = "butter",
            outputAmount = java.math.BigDecimal("45"),
            assumptionTexts = listOf("tablespoons are treated as 15 mL"),
            usedIngredientDensity = false,
        )

        val result = handleIntent(
            "convert_cooking_measure",
            mapOf("amount" to "3", "from_unit" to "tbsp", "ingredient" to "butter", "to_unit" to "ml"),
        )

        assertEquals(
            SkillResult.DirectReply(
                "3 tbsp butter is approximately 45 mL. This uses the explicit kitchen-unit assumptions for cooking measures. Tablespoons are treated as 15 mL.",
                spokenSummary = "3 tablespoons butter is approximately 45 milliliters using the cooking kitchen-unit assumptions.",
            ),
            result,
        )
    }

    @Test
    fun `convert_cooking_measure same category without assumptions avoids fake caveats`() {
        every {
            cookingConversionService.convert("500", "g", "butter", "kg")
        } returns CookingConversionService.Result(
            inputAmount = java.math.BigDecimal("500"),
            fromUnit = CookingConversionService.SupportedUnit(
                category = CookingConversionService.UnitCategory.MASS,
                canonicalName = "g",
                contentLabel = "g",
                spokenSingularName = "gram",
                spokenPluralName = "grams",
                gramsPerUnit = java.math.BigDecimal.ONE,
                aliases = setOf("g"),
            ),
            toUnit = CookingConversionService.SupportedUnit(
                category = CookingConversionService.UnitCategory.MASS,
                canonicalName = "kg",
                contentLabel = "kg",
                spokenSingularName = "kilogram",
                spokenPluralName = "kilograms",
                gramsPerUnit = java.math.BigDecimal("1000"),
                aliases = setOf("kg"),
            ),
            ingredientLabel = "butter",
            outputAmount = java.math.BigDecimal("0.5"),
            assumptionTexts = emptyList(),
            usedIngredientDensity = false,
        )

        val result = handleIntent(
            "convert_cooking_measure",
            mapOf("amount" to "500", "from_unit" to "g", "ingredient" to "butter", "to_unit" to "kg"),
        )

        assertEquals(
            SkillResult.DirectReply(
                "500 g butter is 0.5 kg.",
                spokenSummary = "500 grams butter is 0.5 kilograms.",
            ),
            result,
        )
    }

    @Test
    fun `convert_cooking_measure validates required params`() {
        assertEquals(
            SkillResult.Failure(
                "convert_cooking_measure",
                FriendlyFailureReplies.COOKING_GENERIC,
                technicalDetail = "No cooking conversion amount provided",
            ),
            handleIntent("convert_cooking_measure", emptyMap()),
        )
        assertEquals(
            SkillResult.Failure(
                "convert_cooking_measure",
                FriendlyFailureReplies.COOKING_GENERIC,
                technicalDetail = "No cooking source unit provided",
            ),
            handleIntent("convert_cooking_measure", mapOf("amount" to "3", "ingredient" to "butter")),
        )
        assertEquals(
            SkillResult.Failure(
                "convert_cooking_measure",
                FriendlyFailureReplies.COOKING_GENERIC,
                technicalDetail = "No cooking ingredient provided",
            ),
            handleIntent("convert_cooking_measure", mapOf("amount" to "3", "from_unit" to "tbsp")),
        )
    }

    @Test
    fun `convert_cooking_measure surfaces service failures cleanly`() {
        every {
            cookingConversionService.convert("3", "tbsp", "unicorn dust", "g")
        } throws IllegalArgumentException("Unsupported cooking ingredient 'unicorn dust'.")

        val result = handleIntent(
            "convert_cooking_measure",
            mapOf("amount" to "3", "from_unit" to "tbsp", "ingredient" to "unicorn dust"),
        )

        assertEquals(
            SkillResult.Failure(
                "convert_cooking_measure",
                "I don't have a built-in cooking conversion for 'unicorn dust'.",
                technicalDetail = "Unsupported cooking ingredient 'unicorn dust'.",
            ),
            result,
        )
    }


    @Test
    fun `convert_currency returns truthful direct reply with provenance`() {
        coEvery {
            currencyConversionService.convert("100", "AUD", "NZD", any())
        } returns CurrencyConversionService.Result(
            inputAmount = java.math.BigDecimal("100"),
            fromCurrency = CurrencyConversionService.ResolvedCurrency("AUD", "Australian Dollar"),
            toCurrency = CurrencyConversionService.ResolvedCurrency("NZD", "New Zealand Dollar"),
            outputAmount = java.math.BigDecimal("121.38"),
            rate = java.math.BigDecimal("1.2138"),
            rateDate = LocalDate.of(2026, 5, 8),
            sourceLabel = "ECB reference rate via Frankfurter",
        )

        val result = handleIntent("convert_currency", mapOf("amount" to "100", "from_currency" to "AUD", "to_currency" to "NZD"))

        val rateDate = JandalDateTimeFormat.formatDate(LocalDate.of(2026, 5, 8), DateTimeDisplaySettings.current())
        assertEquals(
            SkillResult.DirectReply(
                "100 AUD converts to approximately 121.38 NZD. 1 AUD = 1.2138 NZD. This uses the latest ECB reference rate via Frankfurter from $rateDate. Exchange rates are not real-time and may have moved since then.",
                spokenSummary = "100 AUD converts to approximately 121.38 NZD at the $rateDate ECB reference rate via Frankfurter.",
            ),
            result,
        )
    }

    @Test
    fun `convert_currency reports stale or unavailable rates cleanly`() {
        coEvery {
            currencyConversionService.convert("100", "AUD", "NZD", any())
        } throws IllegalArgumentException("Latest available AUD to NZD rate is from 2026-05-01, which is too stale to use.")

        val result = handleIntent("convert_currency", mapOf("amount" to "100", "from_currency" to "AUD", "to_currency" to "NZD"))

        assertEquals(
            SkillResult.Failure(
                "convert_currency",
                "The latest AUD to NZD rate I can get is from 2026-05-01, which is too old to use.",
                technicalDetail = "Latest available AUD to NZD rate is from 2026-05-01, which is too stale to use.",
            ),
            result,
        )
    }

    @Test
    fun `convert_currency maps unexpected exceptions to unavailable message`() {
        coEvery {
            currencyConversionService.convert("100", "AUD", "NZD", any())
        } throws RuntimeException("socket timeout")

        val result = handleIntent(
            "convert_currency",
            mapOf("amount" to "100", "from_currency" to "AUD", "to_currency" to "NZD"),
        )

        assertEquals(
            SkillResult.Failure(
                "convert_currency",
                "Currency rates are unavailable right now. I can't do a truthful conversion offline.",
                technicalDetail = "socket timeout",
            ),
            result,
        )
    }

    @Test
    fun `convert_currency explains a rate it could not get for the pair`() {
        coEvery {
            currencyConversionService.convert("100", "AUD", "NZD", any())
        } throws IllegalArgumentException("Could not find a AUD to NZD exchange rate.")

        val result = handleIntent("convert_currency", mapOf("amount" to "100", "from_currency" to "AUD", "to_currency" to "NZD"))

        assertEquals(
            SkillResult.Failure(
                "convert_currency",
                "I couldn't get a AUD to NZD rate right now.",
                technicalDetail = "Could not find a AUD to NZD exchange rate.",
            ),
            result,
        )
    }

    @Test
    fun `convert_currency propagates CancellationException`() {
        coEvery {
            currencyConversionService.convert("100", "AUD", "NZD", any())
        } throws CancellationException("job cancelled")

        assertThrows(CancellationException::class.java) {
            runBlocking {
                handler.handle(
                    "convert_currency",
                    mapOf("amount" to "100", "from_currency" to "AUD", "to_currency" to "NZD"),
                )
            }
        }
    }

    @Test
    fun `convert_currency validates required params`() {
        assertEquals(
            SkillResult.Failure(
                "convert_currency",
                FriendlyFailureReplies.CURRENCY_GENERIC,
                technicalDetail = "No currency amount provided",
            ),
            handleIntent("convert_currency", emptyMap()),
        )
        assertEquals(
            SkillResult.Failure(
                "convert_currency",
                FriendlyFailureReplies.CURRENCY_GENERIC,
                technicalDetail = "No source currency provided",
            ),
            handleIntent("convert_currency", mapOf("amount" to "100", "to_currency" to "NZD")),
        )
        assertEquals(
            SkillResult.Failure(
                "convert_currency",
                FriendlyFailureReplies.CURRENCY_GENERIC,
                technicalDetail = "No target currency provided",
            ),
            handleIntent("convert_currency", mapOf("amount" to "100", "from_currency" to "AUD")),
        )
    }

    @Test
    fun `convert_currency short circuits same currency replies`() {
        coEvery {
            currencyConversionService.convert("100", "USD", "USD", any())
        } returns CurrencyConversionService.Result(
            inputAmount = java.math.BigDecimal("100"),
            fromCurrency = CurrencyConversionService.ResolvedCurrency("USD", "United States Dollar"),
            toCurrency = CurrencyConversionService.ResolvedCurrency("USD", "United States Dollar"),
            outputAmount = java.math.BigDecimal("100"),
            rate = java.math.BigDecimal.ONE,
            rateDate = LocalDate.of(2026, 5, 11),
            sourceLabel = "identity conversion",
        )

        val result = handleIntent(
            "convert_currency",
            mapOf("amount" to "100", "from_currency" to "USD", "to_currency" to "USD"),
        )

        assertEquals(
            SkillResult.DirectReply("100 USD is 100 USD."),
            result,
        )
    }

    @Test
    fun `parseImportantDateInput parses ordinal date with leading the`() {
        // "the 13th of June" → strip "the ", strip ordinal → "13 of June" → match "d 'of' MMMM"
        val method = Class.forName("com.kernel.ai.core.skills.natives.NativeIntentHandlerKt").getDeclaredMethod(
            "parseImportantDateInput",
            String::class.java,
        ).also { it.isAccessible = true }

        val cases = listOf(
            Triple("the 13th of June", 6, 13),
            Triple("the 1st of January", 1, 1),
            Triple("the 22nd of March", 3, 22),
            Triple("the 3rd of September 2025", 9, 3),
            Triple("a 3rd of March", 3, 3),
            Triple("an 8th of November", 11, 8),
            Triple("Third of April", 4, 3),
            Triple("third april", 4, 3),
            Triple("twenty second of March", 3, 22),
        )
        for ((input, expectedMonth, expectedDay) in cases) {
            val result = method.invoke(null, input)
            assertNotNull(result, "Expected non-null for '$input'")
            val monthField = result!!.javaClass.getDeclaredField("month").also { it.isAccessible = true }
            val dayField = result.javaClass.getDeclaredField("day").also { it.isAccessible = true }
            assertEquals(expectedMonth, monthField.get(result), "month for '$input'")
            assertEquals(expectedDay, dayField.get(result), "day for '$input'")
        }
    }

    @Test
    fun `parseImportantDateInput corrects misspelled month names via fuzzy matching`() {
        val method = Class.forName("com.kernel.ai.core.skills.natives.NativeIntentHandlerKt").getDeclaredMethod(
            "parseImportantDateInput",
            String::class.java,
        ).also { it.isAccessible = true }

        // Triple(input, expectedMonth, expectedDay)
        val cases = listOf(
            Triple("26th of Jone", 6, 26),      // "Jone" → "June"
            Triple("22 Febuary", 2, 22),         // "Febuary" → "February"
            Triple("15th Janury", 1, 15),        // "Janury" → "January"
            Triple("3 Augest", 8, 3),            // "Augest" → "August"
            Triple("10 Septembar", 9, 10),       // "Septembar" → "September"
            Triple("26 June", 6, 26),            // Correct spelling unchanged
        )

        for ((input, expectedMonth, expectedDay) in cases) {
            val result = method.invoke(null, input)
            assertNotNull(result, "Expected non-null for '$input'")
            val monthField = result!!.javaClass.getDeclaredField("month").also { it.isAccessible = true }
            val dayField = result.javaClass.getDeclaredField("day").also { it.isAccessible = true }
            assertEquals(expectedMonth, monthField.get(result), "month for '$input'")
            assertEquals(expectedDay, dayField.get(result), "day for '$input'")
        }
    }

    @Test
    fun `parseImportantDateInput does not correct blocklisted common English words`() {
        val method = Class.forName("com.kernel.ai.core.skills.natives.NativeIntentHandlerKt").getDeclaredMethod(
            "parseImportantDateInput",
            String::class.java,
        ).also { it.isAccessible = true }

        // "junk 15" and "jane 15" are within edit-distance 1 of "June" but must NOT be corrected.
        // They should return null (unparseable date) rather than silently becoming "June 15".
        listOf("junk 15", "jane 15", "jive 10", "jibe 20").forEach { input ->
            val result = method.invoke(null, input)
            assertNull(result, "Expected null (no correction) for blocklisted word in '$input'")
        }
    }

    private fun assertCapabilityRequired(
        result: SkillResult,
        capabilityKey: CapabilityKey,
        skillName: String,
    ): SkillResult.CapabilityRequired {
        val required = assertInstanceOf(SkillResult.CapabilityRequired::class.java, result)
        assertEquals(capabilityKey, required.capabilityKey)
        assertEquals(skillName, required.skillName)
        return required
    }

    private fun stubNoStoredOrCalendarDates(hasCalendarPermission: Boolean) {
        coEvery { importantDateRepository.findByLabel(any()) } returns null
        coEvery { importantDateRepository.getAll() } returns emptyList()
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.None
        every { calendarBirthdayLookup.findBirthday(any()) } returns null
        every { calendarBirthdayLookup.hasPermission() } returns hasCalendarPermission
    }

    // ── #3016: a saved nickname's stored contact ID is checked before email uses it ──
    //
    // Call and text read the stored phone number from the alias row and never query Contacts by ID, so they keep the
    // #2980/#3013 behaviour, including dialling without READ_CONTACTS. Email reads the contact by its stored ID, so it
    // needs the check below and READ_CONTACTS.

    private data class DeviceContact(val id: String, val name: String, val phone: String?, val email: String? = null)

    /**
     * A small device contacts table behind the mocked resolver. An ID query (selection on the CONTACT_ID column) returns
     * that contact's rows; any other query returns every row and lets the normal scoring pick. Phone projections have
     * six columns, email projections five.
     */
    private fun stubDeviceContacts(vararg contacts: DeviceContact) {
        every { contentResolver.query(any(), any(), any(), any(), any()) } answers {
            val projection = secondArg<Array<String>?>().orEmpty()
            val selection = thirdArg<String?>().orEmpty()
            val args = arg<Array<String>?>(3).orEmpty()
            val byId = "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?"
            val byContactsId = "${ContactsContract.Contacts._ID} = ?"
            when {
                projection.size == 1 && selection == byContactsId ->
                    rowsCursor(contacts.filter { it.id == args.firstOrNull() }.map { listOf(it.name) })
                projection.size == 1 -> rowsCursor(contacts.map { listOf(it.name) })
                projection.size == 2 -> rowsCursor(contacts.map { listOf(it.id, it.name) })
                projection.size == 6 -> {
                    val rows = if (selection.contains(byId)) contacts.filter { it.id == args.firstOrNull() } else contacts.toList()
                    phoneCursor(*rows.mapNotNull { c -> c.phone?.let { PhoneRow(c.id, c.name, it) } }.toTypedArray())
                }
                else -> {
                    val rows = if (selection.contains(byId)) contacts.filter { it.id == args.firstOrNull() } else contacts.toList()
                    emailCursor(*rows.mapNotNull { c -> c.email?.let { EmailRow(it, c.name, c.id) } }.toTypedArray())
                }
            }
        }
    }

    /** A cursor over [rows]; column i is row[i]. */
    private fun rowsCursor(rows: List<List<String?>>): Cursor {
        val cursor = mockk<Cursor>()
        var index = -1
        every { cursor.moveToNext() } answers {
            index += 1
            index < rows.size
        }
        every { cursor.getString(any()) } answers { rows[index][firstArg()] }
        every { cursor.close() } just Runs
        return cursor
    }

    /** An accent-only spelling of a saved nickname, as the repository returns it: Folded, not Exact. */
    private fun savedFoldedNickname(alias: String, displayName: String, contactId: String, phone: String) {
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.Folded(ContactAliasEntity(
            alias = alias,
            displayName = displayName,
            contactId = contactId,
            phoneNumber = phone,
        ))
    }

    /** The saved nickname the repository returns for [alias]: stored name, stored ID and cached number. */
    private fun savedNickname(alias: String, displayName: String, contactId: String, phone: String) {
        coEvery { contactAliasRepository.lookup(any()) } returns AliasLookup.Exact(ContactAliasEntity(
            alias = alias,
            displayName = displayName,
            contactId = contactId,
            phoneNumber = phone,
        ))
    }

    private fun resolveContactMatchFor(name: String): NativeIntentHandler.ContactMatch? {
        val method = NativeIntentHandler::class.java.getDeclaredMethod("resolveContactMatch", String::class.java)
            .apply { isAccessible = true }
        return method.invoke(handler, name) as NativeIntentHandler.ContactMatch?
    }

    private fun resolveContactEmailMatchFor(name: String): NativeIntentHandler.EmailMatch? {
        val method = NativeIntentHandler::class.java.getDeclaredMethod("resolveContactEmailMatch", String::class.java)
            .apply { isAccessible = true }
        return method.invoke(handler, name) as NativeIntentHandler.EmailMatch?
    }

    @Test
    fun `call and text by nickname use the stored number even when its ID now belongs to someone else (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedNickname(alias = "mum", displayName = "Helen Marsh", contactId = "9", phone = "0215550101")
        stubDeviceContacts(DeviceContact("9", "Gordon Pike", "0215550102"))

        val match = resolveContactMatchFor("mum")

        assertEquals("0215550101", match?.phoneNumber)
        assertEquals(NativeIntentHandler.ContactMatchStrength.EXACT, match?.strength)
    }

    @Test
    fun `call and text by nickname work with no contacts permission, from the stored number (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_DENIED
        savedNickname(alias = "mum", displayName = "Helen Marsh", contactId = "9", phone = "0215550101")
        every { contentResolver.query(any(), any(), any(), any(), any()) } throws SecurityException("denied")

        assertEquals("0215550101", resolveContactMatchFor("mum")?.phoneNumber)
    }

    @Test
    fun `email by nickname whose ID now belongs to someone else goes to the stored name, never that person (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedNickname(alias = "mum", displayName = "Helen Marsh", contactId = "9", phone = "0215550101")
        stubDeviceContacts(
            DeviceContact("9", "Gordon Pike", phone = null, email = "gordon@example.com"),
            DeviceContact("77", "Helen Marsh", phone = null, email = "helen@example.com"),
        )

        val match = resolveContactEmailMatchFor("mum")

        assertEquals("helen@example.com", match?.address)
        assertEquals("77", match?.contactId)
        assertEquals(NativeIntentHandler.ContactMatchStrength.EXACT, match?.strength)
    }

    @Test
    fun `email by nickname whose ID is gone and whose stored name is only similar asks first (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedNickname(alias = "mum", displayName = "Helen Marsh", contactId = "9", phone = "0215550101")
        stubDeviceContacts(DeviceContact("77", "Helen Marsh-Jones", phone = null, email = "helen@example.com"))

        val match = resolveContactEmailMatchFor("mum")

        assertEquals("helen@example.com", match?.address)
        assertEquals(NativeIntentHandler.ContactMatchStrength.CLOSE, match?.strength)
    }

    @Test
    fun `email by nickname whose ID is gone and whose stored name is not found opens nothing (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedNickname(alias = "mum", displayName = "Helen Marsh", contactId = "9", phone = "0215550101")
        stubDeviceContacts(DeviceContact("12", "Ruth Ashby", phone = null, email = "ruth@example.com"))

        assertNull(resolveContactEmailMatchFor("mum"))
    }

    @Test
    fun `email by a renamed contact's nickname opens nothing when the stored name is gone (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedNickname(alias = "mum", displayName = "Mary Smith", contactId = "9", phone = "0215550101")
        stubDeviceContacts(DeviceContact("9", "Mary Jones", phone = null, email = "mary@example.com"))

        assertNull(resolveContactEmailMatchFor("mum"))
    }

    @Test
    fun `email by nickname with two contacts named as stored picks nobody (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedNickname(alias = "mum", displayName = "Helen Marsh", contactId = "9", phone = "0215550101")
        stubDeviceContacts(
            DeviceContact("77", "Helen Marsh", phone = null, email = "helen1@example.com"),
            DeviceContact("78", "Helen Marsh", phone = null, email = "helen2@example.com"),
        )

        assertNull(resolveContactEmailMatchFor("mum"))
    }

    @Test
    fun `email by nickname with accents and capitals still matches its own contact (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedNickname(alias = "mum", displayName = "Renée Ostrow", contactId = "9", phone = "0215550104")
        stubDeviceContacts(DeviceContact("9", "RENEE OSTROW", phone = "0215550104", email = "renee@example.com"))

        val match = resolveContactEmailMatchFor("mum")

        assertEquals("renee@example.com", match?.address)
        assertEquals("9", match?.contactId)
        assertEquals(NativeIntentHandler.ContactMatchStrength.EXACT, match?.strength)
    }

    @Test
    fun `email by nickname with no contacts permission opens nothing from the stored ID (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_DENIED
        savedNickname(alias = "mum", displayName = "Helen Marsh", contactId = "9", phone = "0215550101")
        every { contentResolver.query(any(), any(), any(), any(), any()) } throws SecurityException("denied")

        assertNull(resolveContactEmailMatchFor("mum"))
    }

    @Test
    fun `email for a nickname whose ID is gone asks about the one different person with the spoken name (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedFoldedNickname(alias = "jose", displayName = "Ann Ray", contactId = "9", phone = "0299000009")
        stubDeviceContacts(
            DeviceContact("1", "Ann Ray", phone = null, email = "ann@example.com"),
            DeviceContact("2", "José Ruiz", phone = null, email = "jose@example.com"),
        )

        val match = resolveContactEmailMatchFor("José")

        assertEquals("jose@example.com", match?.address)
        assertEquals("2", match?.contactId)
        assertEquals(NativeIntentHandler.ContactMatchStrength.CLOSE, match?.strength)
    }

    @Test
    fun `email for a nickname whose ID is gone picks nobody when the spoken name is several people (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedFoldedNickname(alias = "jose", displayName = "Ann Ray", contactId = "9", phone = "0299000009")
        stubDeviceContacts(
            DeviceContact("1", "Ann Ray", phone = null, email = "ann@example.com"),
            DeviceContact("2", "José Ruiz", phone = null, email = "jose1@example.com"),
            DeviceContact("3", "José Ruiz", phone = null, email = "jose2@example.com"),
        )

        assertNull(resolveContactEmailMatchFor("José"))
    }

    @Test
    fun `email for a stored name shared by two contacts picks nobody even when only one has an email (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedNickname(alias = "mum", displayName = "Helen Marsh", contactId = "9", phone = "0215550101")
        stubDeviceContacts(
            DeviceContact("77", "Helen Marsh", phone = null, email = "helen1@example.com"),
            DeviceContact("78", "Helen Marsh", phone = "0215550105", email = null),
        )

        assertNull(resolveContactEmailMatchFor("mum"))
    }

    @Test
    fun `a valid ID whose number was removed is still confirmed by its name in Contacts (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedNickname(alias = "mum", displayName = "Helen Marsh", contactId = "9", phone = "0215550101")
        stubDeviceContacts(
            DeviceContact("9", "Helen Marsh", phone = null, email = "helen9@example.com"),
            DeviceContact("78", "Helen Marsh", phone = "0215550105", email = "helen78@example.com"),
        )

        val match = resolveContactEmailMatchFor("mum")

        assertEquals("helen9@example.com", match?.address)
        assertEquals("9", match?.contactId)
        assertEquals(NativeIntentHandler.ContactMatchStrength.EXACT, match?.strength)
    }

    @Test
    fun `send_email to a stale nickname with two people of the stored name opens no composer (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        every { context.checkSelfPermission(android.Manifest.permission.CALL_PHONE) } returns PackageManager.PERMISSION_GRANTED
        savedNickname(alias = "mum", displayName = "Helen Marsh", contactId = "9", phone = "0215550101")
        stubDeviceContacts(
            DeviceContact("77", "Helen Marsh", phone = null, email = "helen1@example.com"),
            DeviceContact("78", "Helen Marsh", phone = null, email = "helen2@example.com"),
        )

        val result = handleIntent("send_email", mapOf("contact" to "mum", "subject" to "Hi", "body" to "Hello"))

        assertInstanceOf(SkillResult.Failure::class.java, result)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun `email for an exact nickname whose ID is gone uses the stored name, not a similar spoken name (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedNickname(alias = "mum", displayName = "Helen Marsh", contactId = "9", phone = "0215550101")
        stubDeviceContacts(
            DeviceContact("31", "Mum's Plumber", phone = null, email = "plumber@example.com"),
            DeviceContact("77", "Helen Marsh", phone = null, email = "helen@example.com"),
        )

        val match = resolveContactEmailMatchFor("mum")

        assertEquals("helen@example.com", match?.address)
        assertEquals("77", match?.contactId)
        assertEquals(NativeIntentHandler.ContactMatchStrength.EXACT, match?.strength)
    }

    @Test
    fun `email for an exact nickname whose ID is gone ignores several people matching the spoken word (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedNickname(alias = "mum", displayName = "Helen Marsh", contactId = "9", phone = "0215550101")
        stubDeviceContacts(
            DeviceContact("21", "Mum Jane", phone = null, email = "jane@example.com"),
            DeviceContact("22", "Mum Susan", phone = null, email = "susan@example.com"),
            DeviceContact("77", "Helen Marsh", phone = null, email = "helen@example.com"),
        )

        val match = resolveContactEmailMatchFor("mum")

        assertEquals("helen@example.com", match?.address)
        assertEquals(NativeIntentHandler.ContactMatchStrength.EXACT, match?.strength)
    }

    @Test
    fun `email for a stale nickname whose stored-name lookup fails opens nothing and does not throw (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedNickname(alias = "mum", displayName = "Helen Marsh", contactId = "9", phone = "0215550101")
        stubDeviceContacts(DeviceContact("77", "Helen Marsh", phone = null, email = "helen@example.com"))
        every { contentResolver.query(any(), match<Array<String>> { it.size == 1 }, any(), any(), any()) } throws
            IllegalStateException("boom")

        assertNull(resolveContactEmailMatchFor("mum"))
    }

    @Test
    fun `send_email to a stale nickname says what helps and opens no composer (#3016)`() {
        every { context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) } returns PackageManager.PERMISSION_GRANTED
        savedNickname(alias = "mum", displayName = "Helen Marsh", contactId = "9", phone = "0215550101")
        stubDeviceContacts(
            DeviceContact("77", "Helen Marsh", phone = null, email = "helen1@example.com"),
            DeviceContact("78", "Helen Marsh", phone = null, email = "helen2@example.com"),
        )

        val result = handleIntent("send_email", mapOf("contact" to "mum", "subject" to "Hi", "body" to "Hello"))

        val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
        assertTrue(failure.error.contains("full name"), failure.error)
        assertFalse(failure.error.contains("Say the name again"), failure.error)
        verify(exactly = 0) { context.startActivity(any()) }
    }

    /** A live contact with [id] still named [name], so a stored nickname's ID passes the #3016 check. */
    private fun stubLiveContactName(id: String, name: String) {
        // Only the Contacts-by-ID query (one column) and phone-projection queries (six columns), so the email stubs of a
        // test are not overridden.
        every { contentResolver.query(any(), match<Array<String>> { it.size == 1 }, any(), any(), any()) } returns
            rowsCursor(listOf(listOf(name)))
        every { contentResolver.query(any(), match<Array<String>> { it.size == 6 }, any(), any(), any()) } returns
            phoneCursor(PhoneRow(id, name, "021999888"))
    }

    private data class PhoneRow(
        val contactId: String,
        val displayName: String,
        val phoneNumber: String,
        val isPrimary: Boolean = false,
        val isSuperPrimary: Boolean = false,
        val phoneType: Int = ContactsContract.CommonDataKinds.Phone.TYPE_OTHER,
    )

    private data class EmailRow(
        val address: String,
        val displayName: String,
        val contactId: String = "",
        val isPrimary: Boolean = false,
        val isSuperPrimary: Boolean = false,
    )

    private fun phoneCursor(vararg rows: PhoneRow): Cursor {
        val cursor = mockk<Cursor>()
        val columns = mapOf(
            ContactsContract.CommonDataKinds.Phone.NUMBER to 0,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME to 1,
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID to 2,
            ContactsContract.CommonDataKinds.Phone.IS_PRIMARY to 3,
            ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY to 4,
            ContactsContract.CommonDataKinds.Phone.TYPE to 5,
        )
        var index = -1

        every { cursor.moveToNext() } answers {
            index += 1
            index < rows.size
        }
        every { cursor.getColumnIndexOrThrow(any()) } answers {
            columns[firstArg<String>()] ?: error("Unknown column ${firstArg<String>()}")
        }
        every { cursor.getString(0) } answers { rows[index].phoneNumber }
        every { cursor.getString(1) } answers { rows[index].displayName }
        every { cursor.getString(2) } answers { rows[index].contactId }
        every { cursor.getInt(3) } answers { if (rows[index].isPrimary) 1 else 0 }
        every { cursor.getInt(4) } answers { if (rows[index].isSuperPrimary) 1 else 0 }
        every { cursor.getInt(5) } answers { rows[index].phoneType }
        every { cursor.close() } just Runs

        return cursor
    }

    // ── Save Memory ───────────────────────────────────────────────────────────

    @Nested
    @DisplayName("Save Memory — pronoun normalisation")
    inner class SaveMemoryPronounNormalisation {

        private val memoryRepository = mockk<MemoryRepository>(relaxed = true)
        private val embeddingEngine = mockk<EmbeddingEngine>(relaxed = true)
        private val profileRepository = mockk<UserProfileRepository>(relaxed = true)

        private fun handlerWithName(name: String?) = NativeIntentHandler(
            context = context,
            clockRepository = clockRepository,
            clockAlertController = clockAlertController,
            listItemDao = listItemDao,
            listNameDao = listNameDao,
            contactAliasRepository = contactAliasRepository,
            importantDateRepository = importantDateRepository,
            calendarBirthdayLookup = calendarBirthdayLookup,
            calendarEventStore = calendarEventStore,
            memoryRepository = memoryRepository,
            embeddingEngine = embeddingEngine,
            cookingConversionService = cookingConversionService,
            currencyConversionService = currencyConversionService,
            userProfileRepository = profileRepository,
            noteDao = noteDao,
            noteSmartTitleUseCase = noteSmartTitleUseCase,
            listNotificationScheduler = mockk<ListNotificationScheduler>(relaxed = true),
        ).also {
            coEvery { profileRepository.getStructured() } returns
                if (name != null) UserProfileYaml(name = name) else null
            coEvery { profileRepository.getName() } returns name
            coEvery { embeddingEngine.embedDocument(any()) } returns floatArrayOf()
        }

        @Test
        fun `my is replaced with name possessive`() {
            val h = handlerWithName("Nick")
            val contentSlot = slot<String>()
            coEvery { memoryRepository.addCoreMemory(capture(contentSlot), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns "row1"
            runBlocking { h.handle("save_memory", mapOf("content" to "my wifi password is 12345")) }
            assertEquals("Nick's wifi password is 12345", contentSlot.captured)
        }

        @Test
        fun `I'm is replaced with name is`() {
            val h = handlerWithName("Nick")
            val contentSlot = slot<String>()
            coEvery { memoryRepository.addCoreMemory(capture(contentSlot), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns "row1"
            runBlocking { h.handle("save_memory", mapOf("content" to "I'm allergic to peanuts")) }
            assertEquals("Nick is allergic to peanuts", contentSlot.captured)
        }

        @Test
        fun `name with dollar sign does not crash`() {
            val h = handlerWithName("A\$B")
            val contentSlot = slot<String>()
            coEvery { memoryRepository.addCoreMemory(capture(contentSlot), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns "row1"
            val result = runBlocking { h.handle("save_memory", mapOf("content" to "my name is unusual")) }
            assertInstanceOf(SkillResult.Success::class.java, result)
            // Stored content must contain the dollar sign literally, not crash
            assertTrue(contentSlot.captured.contains("A\$B's"))
        }

        @Test
        fun `no profile — content stored verbatim`() {
            val h = handlerWithName(null)
            val contentSlot = slot<String>()
            coEvery { memoryRepository.addCoreMemory(capture(contentSlot), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns "row1"
            runBlocking { h.handle("save_memory", mapOf("content" to "my favourite colour is blue")) }
            assertEquals("my favourite colour is blue", contentSlot.captured)
        }
    }

    @Nested
    @DisplayName("Find Nearby — NZ term translation")
    inner class FindNearbyNzTranslation {

        @Test
        fun `gas station is translated to petrol station`() {
            every { context.startActivity(any()) } just Runs
            val result = handleIntent("find_nearby", mapOf("query" to "gas station"))
            assertInstanceOf(SkillResult.Success::class.java, result)
            assertTrue((result as SkillResult.Success).content.contains("petrol station"), "Expected 'petrol station' in: ${result.content}")
        }

        @Test
        fun `wharepaku is translated to toilet`() {
            every { context.startActivity(any()) } just Runs
            val result = handleIntent("find_nearby", mapOf("query" to "wharepaku"))
            assertInstanceOf(SkillResult.Success::class.java, result)
            assertTrue((result as SkillResult.Success).content.contains("toilet"), "Expected 'toilet' in: ${result.content}")
        }

        @Test
        fun `unrecognised term is passed through unchanged`() {
            every { context.startActivity(any()) } just Runs
            val result = handleIntent("find_nearby", mapOf("query" to "cafe"))
            assertInstanceOf(SkillResult.Success::class.java, result)
            assertTrue((result as SkillResult.Success).content.contains("cafe"), "Expected 'cafe' in: ${result.content}")
        }
    }
    @Nested
    @DisplayName("add_reminder")
    inner class AddReminderTests {

        private val fakeList = mockk<com.kernel.ai.core.memory.entity.ListNameEntity>(relaxed = true).also {
            every { it.id } returns 1L
            every { it.name } returns "to-do list"
        }
        private val fakeItem = ListItemEntity(
            id = 42L,
            listId = 1L,
            text = "call the blinds people",
            createdAt = 0L,
            updatedAt = 0L,
            dueAt = 0L,
            notificationTime = 0L,
        )

        @BeforeEach
        fun setUpReminder() {
            coEvery { listNameDao.insert(any()) } just Runs
            coEvery { listNameDao.getByName(any()) } returns fakeList
            coEvery { listItemDao.insert(any()) } just Runs
            coEvery { listItemDao.getByList(1L) } returns emptyList()
            every { listNotificationScheduler.schedule(any(), any(), any(), any(), any()) } just Runs
        }

        @Test
        fun `add_reminder with valid params persists notification time and schedules notification`() {
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            val result = handleIntent(
                "add_reminder",
                mapOf("item" to "call the blinds people", "day" to "monday", "time" to "9:00"),
            )
            assertInstanceOf(SkillResult.DirectReply::class.java, result)
            assertTrue(insertedItemSlot.isCaptured)
            val notificationTime = insertedItemSlot.captured.notificationTime
            assertNotNull(notificationTime)
            assertEquals(insertedItemSlot.captured.dueAt, notificationTime)
            verify {
                listNotificationScheduler.schedule(
                    eq(42L),
                    eq("call the blinds people"),
                    eq(1L),
                    eq("to-do list"),
                    eq(notificationTime!!),
                )
            }
        }

        @Test
        fun `add_reminder preserves existing On My Radar collection before fallback normalization`() {
            val onMyRadar = com.kernel.ai.core.memory.entity.ListNameEntity(
                id = 81L,
                name = "On My Radar",
                createdAt = 0L,
                updatedAt = 0L,
            )
            val insertedItem = slot<ListItemEntity>()
            coEvery { listNameDao.getByName("On My Radar") } returns onMyRadar
            coEvery { listNameDao.getByName("radar") } returns null
            coEvery { listItemDao.insert(capture(insertedItem)) } just Runs
            coEvery { listItemDao.getByList(81L) } answers {
                if (insertedItem.isCaptured) listOf(insertedItem.captured.copy(id = 82L)) else emptyList()
            }

            val result = handleIntent(
                "add_reminder",
                mapOf(
                    "item" to "call the dentist",
                    "list_name" to "On My Radar",
                    "day" to "tomorrow",
                    "time" to "9:00",
                ),
            )

            assertInstanceOf(SkillResult.DirectReply::class.java, result)
            assertEquals(81L, insertedItem.captured.listId)
            assertEquals("call the dentist", insertedItem.captured.text)
            coVerify(exactly = 1) { listNameDao.getByName("On My Radar") }
            coVerify(exactly = 0) { listNameDao.insert(any()) }
            verify {
                listNotificationScheduler.schedule(
                    82L,
                    "call the dentist",
                    81L,
                    "On My Radar",
                    insertedItem.captured.notificationTime!!,
                )
            }
        }

        @Test
        fun `add_reminder rolls back inserted item when scheduling fails`() {
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            every { listNotificationScheduler.schedule(any(), any(), any(), any(), any()) } throws RuntimeException("boom")

            val result = handleIntent(
                "add_reminder",
                mapOf("item" to "call the blinds people", "day" to "monday", "time" to "9:00"),
            )

            assertEquals(
                SkillResult.Failure("add_reminder", "Could not schedule the alarm. The reminder was not saved."),
                result,
            )
            coVerify { listItemDao.deleteItem(42L) }
        }

        @Test
        fun `add_reminder removes newly created list when scheduling fails`() {
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listNameDao.getByName("to-do list") } returnsMany listOf(null, fakeList)
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            every { listNotificationScheduler.schedule(any(), any(), any(), any(), any()) } throws RuntimeException("boom")

            val result = handleIntent(
                "add_reminder",
                mapOf("item" to "call the blinds people", "day" to "monday", "time" to "9:00"),
            )

            assertEquals(
                SkillResult.Failure("add_reminder", "Could not schedule the alarm. The reminder was not saved."),
                result,
            )
            coVerify { listNameDao.deleteById(1L) }
        }

        @Test
        fun `add_reminder with missing item returns Failure`() {
            val result = handleIntent("add_reminder", mapOf("day" to "monday", "time" to "9:00"))
            assertInstanceOf(SkillResult.Failure::class.java, result)
        }

        @Test
        fun `add_reminder without a day schedules the next occurrence of the time`() {
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            val result = handleIntent("add_reminder", mapOf("item" to "dentist", "time" to "11:59 pm"))
            assertInstanceOf(SkillResult.DirectReply::class.java, result)
            assertTrue(requireNotNull(insertedItemSlot.captured.dueAt) > System.currentTimeMillis())
        }

        @Test
        fun `add_reminder with missing time returns Failure`() {
            val result = handleIntent("add_reminder", mapOf("item" to "dentist", "day" to "monday"))
            assertInstanceOf(SkillResult.Failure::class.java, result)
        }

        // #3330: the model may send reminder_content/title, reminder_date/date and reminder_time instead of item, day and time.
        @Test
        fun `add_reminder reads alias keys and ignores structured or blank aliases`() {
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            val result = handleIntent(
                "add_reminder",
                mapOf("reminder_content" to "call Mum", "reminder_date" to "1 March 2027", "reminder_time" to "09:00"),
            )
            assertInstanceOf(SkillResult.DirectReply::class.java, result)
            assertEquals("call Mum", insertedItemSlot.captured.text)

            val mapped = NativeIntentHandler.withReminderAliases(
                "add_reminder",
                mapOf("item" to "keep", "reminder_content" to "drop", "reminder_date" to """["bad"]""", "date" to "2027-03-01", "time" to " ", "reminder_time" to "09:00"),
            )
            assertEquals("keep", mapped["item"])
            assertEquals("2027-03-01", mapped["day"])
            assertEquals("09:00", mapped["time"])
        }

        @Test
        fun `add_reminder confirmation names an explicit tomorrow in lowercase`() {
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            val result = handleIntent("add_reminder", mapOf("item" to "dentist", "day" to "tomorrow", "time" to "9:00"))
            assertEquals(
                "Added \"dentist\" to your to-do list, with a reminder tomorrow at 9:00 am.",
                assertInstanceOf(SkillResult.DirectReply::class.java, result).content,
            )
        }

        /** #2826: router, answer, handler, stored date. The answer path lower-cases the day. */
        @ParameterizedTest
        @CsvSource(
            "remind me to renew my licence on 5 March,9am,2027-03-05",
            "remind me to renew my licence on march 5,at 9am,2027-03-05",
            "remind me to renew my licence on the fifth of march,nine am,2027-03-05",
            "remind me to renew my licence on 5 march please,9 in the morning,2027-03-05",
            "remind me to renew my licence on 1/3,9am,2027-03-01",
            "remind me to renew my licence on 5 march in the morning,9,2027-03-05",
            "remind me to renew my licence on sept 20,9am,2027-09-20",
            "remind me to renew my licence on 5 March 2028,9am,2028-03-05",
            "remind me to renew my licence on the 20th,9am,2027-01-20",
            "remind me to renew my licence on the twentieth,nine am,2027-01-20",
            "remind me to renew my licence on the 1st of every month,9am,2027-01-01",
            "don't forget to renew my licence on 5 march,9am,2027-03-05",
            "remind me on 5 march 2027 that my licence is due,9am,2027-03-05",
            "remind me on the 20th that my licence is due,9am,2027-01-20",
            "remind me on 5 march that my licence expires,9am,2027-03-05",
            "remind me to renew my licence on tuesdays,9am,2027-01-05",
            "remind me to renew my licence on 5 march in the morning at 9,,2027-03-05",
            "remind me to renew my licence on friday in the morning at 9,,2027-01-01",
            "remind me to renew my licence on tuesdays at 9am,,2027-01-05",
            "remind me on 5 march 2027 at 9am that my licence is due,,2027-03-05",
            "remind me at 9am on tuesdays to renew my licence,,2027-01-05",
            "remind me to renew my licence on tuesdays in the morning at 9,,2027-01-05",
            "remind me on fridays in the morning at 9 to renew my licence,,2027-01-01",
            "remind me at 9am to ask about a licence for working on fridays,,2026-12-30",
            "remind me at 9am to ask if licence tests are on fridays,,2026-12-30",
            "remind me to change my licence class to tuesdays at 9am,,2026-12-30",
            "remind me to email hemi about swapping licence tests to fridays at 9am,,2026-12-30",
            "remind me to renew my licence from 5 march at 8am,tomorrow at 9am,2026-12-30",
            "remind me to move my licence test to 5 march at 8am,friday at 9am,2027-01-01",
            "remind me to renew my licence,5 march at 9am,2027-03-05",
            "remind me to renew my licence,the 5th at 9,2027-01-05",
            "remind me to renew my licence,friday 9am,2027-01-01",
            "remind me to renew my licence,9 on friday,2027-01-01",
            "remind me to renew my licence,1/3 at 9am,2027-03-01",
            "remind me to renew my licence from 5 march at 8am,march 5 at 9am,2027-03-05",
            "remind me to renew my licence on friday,5 march at 9am,2027-03-05",
            "remind me to renew my licence on 5 march in the morning,9,2027-03-05",
            "set a reminder,renew my licence on 5 march at 9am,2027-03-05",
        )
        fun `a date without a time is stored for that date after the answer`(phrase: String, answer: String?, date: String) {
            val now = LocalDateTime.of(2026, 12, 29, 20, 0)
            val routed = QuickIntentRouter(clock = { now }).route(phrase)
            val params = if (answer == null) assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, routed).intent.params else answered(routed, answer, now)
            val stored = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(stored)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers { if (stored.isCaptured) listOf(stored.captured.copy(id = 42L)) else emptyList() }
            handleIntent(handlerAt(now), "add_reminder", params)
            assertTrue(stored.isCaptured, "$phrase: $params")
            assertEquals(params["item"], stored.captured.text)
            assertTrue(stored.captured.text.contains("licence") && !stored.captured.text.contains("9"), stored.captured.text)
            assertEquals(
                java.time.LocalDate.parse(date).atTime(9, 0),
                java.time.Instant.ofEpochMilli(requireNotNull(stored.captured.dueAt)).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime(),
            )
        }

        private fun answered(routed: QuickIntentRouter.RouteResult, answer: String, now: LocalDateTime): Map<String, String> {
            val need = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, routed)
            val slots = com.kernel.ai.core.skills.slot.SlotFillerManager(com.kernel.ai.core.skills.intent.IntentContractRegistry())
            slots.startSlotFill("r", com.kernel.ai.core.skills.slot.PendingSlotRequest(need.intent.intentName, need.intent.params, need.missingSlot))
            return assertInstanceOf(com.kernel.ai.core.skills.slot.SlotFillResult.Completed::class.java, slots.onUserReply("r", answer, now = now)).params
        }

        @Test
        fun `a month in any case is a date`() {
            val clock = java.time.Clock.fixed(java.time.Instant.parse("2026-12-29T00:00:00Z"), java.time.ZoneOffset.UTC)
            for (said in listOf("5 March", "5 march", "5 MARCH", "march 5", "5 mar", "5 of march", "5th march")) {
                assertEquals(java.time.LocalDate.of(2027, 3, 5), resolveCalendarDate(said, clock), said)
            }
            assertEquals(java.time.LocalDate.of(2028, 3, 5), resolveCalendarDate("5 march 2028", clock))
            assertEquals(null, resolveCalendarDate("31 june", clock))
        }

        @Test
        fun `add_reminder says that it cannot repeat (#3012)`() {
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            val result = handleIntent("add_reminder", mapOf("item" to "dentist", "day" to "tomorrow", "time" to "9:00", "repeat_said" to "every day"))
            assertEquals(
                "Added \"dentist\" to your to-do list, with a reminder tomorrow at 9:00 am. It's just the once: I can't repeat reminders yet.",
                assertInstanceOf(SkillResult.DirectReply::class.java, result).content,
            )
        }

        @Test
        fun `add_reminder card shows the reminder and its time, not a list preview`() {
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            val result = handleIntent("add_reminder", mapOf("item" to "call mum", "day" to "tomorrow", "time" to "19:00"))
            val reply = assertInstanceOf(SkillResult.DirectReply::class.java, result)
            val card = assertInstanceOf(ToolPresentation.Status::class.java, reply.presentation)
            assertEquals("call mum", card.title)
            assertEquals("Tomorrow at 7:00 pm", card.subtitle)
            assertEquals("To-do list", card.detail)
        }

        @Test
        fun `add_reminder confirmation names the list it was added to`() {
            val shoppingList = com.kernel.ai.core.memory.entity.ListNameEntity(
                id = 7L,
                name = "shopping list",
                createdAt = 0L,
                updatedAt = 0L,
            )
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listNameDao.getByName("shopping list") } returns shoppingList
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(7L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            val result = handleIntent(
                "add_reminder",
                mapOf("item" to "milk", "list_name" to "shopping list", "day" to "tomorrow", "time" to "9:00"),
            )
            assertEquals(
                "Added \"milk\" to your shopping list, with a reminder tomorrow at 9:00 am.",
                assertInstanceOf(SkillResult.DirectReply::class.java, result).content,
            )
        }

        @Test
        fun `add_reminder confirmation names an explicit weekday with on and a capital`() {
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            val result = handleIntent("add_reminder", mapOf("item" to "dentist", "day" to "monday", "time" to "9:00"))
            assertEquals(
                "Added \"dentist\" to your to-do list, with a reminder on Monday at 9:00 am.",
                assertInstanceOf(SkillResult.DirectReply::class.java, result).content,
            )
        }

        @Test
        fun `add_reminder reads a day reply the calendar parser resolves, like the 5th, to the next 5th (#2453)`() {
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            val zone = java.time.ZoneId.systemDefault()
            val result = handleIntent(
                handlerAt(LocalDateTime.of(2026, 12, 11, 10, 0), zone),
                "add_reminder",
                mapOf("item" to "dentist", "day" to "the 5th", "time" to "9:00"),
            )
            assertInstanceOf(SkillResult.DirectReply::class.java, result)
            assertEquals(
                LocalDate.of(2027, 1, 5).atTime(9, 0).atZone(zone).toInstant().toEpochMilli(),
                insertedItemSlot.captured.notificationTime,
            )
        }

        @Test
        fun `add_reminder confirmation says today or tomorrow when the day is defaulted`() {
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            val result = handleIntent("add_reminder", mapOf("item" to "dentist", "time" to "9:00"))
            val expectedDay = if (defaultReminderDate(LocalTime.of(9, 0), LocalDateTime.now()) == LocalDate.now()) "today" else "tomorrow"
            assertEquals(
                "Added \"dentist\" to your to-do list, with a reminder $expectedDay at 9:00 am.",
                assertInstanceOf(SkillResult.DirectReply::class.java, result).content,
            )
        }

        @Test
        fun `add_reminder tonight at a passed time fails visibly instead of rolling to tomorrow`() {
            val now = LocalDateTime.of(2026, 11, 27, 20, 0)
            val result = handleIntent(handlerAt(now), "add_reminder", mapOf("item" to "bins", "day" to "today", "time" to "19:00"))
            assertEquals(
                SkillResult.Failure("add_reminder", "7:00 pm today has already passed. Did you mean tomorrow at 7:00 pm?"),
                result,
            )
        }

        @Test
        fun `add_reminder tonight at a passed late time names the tomorrow alternative`() {
            val now = LocalDateTime.of(2026, 11, 27, 23, 50)
            val result = handleIntent(
                handlerAt(now),
                "add_reminder",
                mapOf("item" to "bins", "day" to "today", "time" to "23:00", "day_cue" to "tonight"),
            )
            assertEquals(
                SkillResult.Failure(
                    "add_reminder",
                    "11:00 pm tonight has passed. Say 'tomorrow at 11:00 pm' to set it for tomorrow.",
                ),
                result,
            )
        }

        /** #3003 round 2: an answer through the slot filler into set_alarm, and the alarm the handler creates. */
        @Test
        fun `round 2 alarm answers through the filler into set_alarm pick the right day and time`() {
            val drafts = mutableListOf<AlarmDraft>()
            val cases = listOf(
                // answer, clock, expected hour, minute, expected date (epoch day of 2026-11-27 or 2026-11-28)
                Triple("1am tonight", LocalDateTime.of(2026, 11, 27, 0, 30), Triple(1, 0, 27)),
                Triple("1am tonight", LocalDateTime.of(2026, 11, 27, 23, 30), Triple(1, 0, 28)),
                Triple("tonight at 12:30", LocalDateTime.of(2026, 11, 27, 0, 10), Triple(0, 30, 27)),
                Triple("tonight at 12:30", LocalDateTime.of(2026, 11, 27, 14, 0), Triple(0, 30, 28)),
                Triple("this friday at 8pm", LocalDateTime.of(2026, 11, 27, 14, 0), Triple(20, 0, 27)),
                Triple("12 in the morning", LocalDateTime.of(2026, 11, 27, 14, 0), Triple(0, 0, 28)),
                Triple("7am tomorrow for the midnight run", LocalDateTime.of(2026, 11, 27, 14, 0), Triple(7, 0, 28)),
            )
            for ((answer, now, want) in cases) {
                val manager = com.kernel.ai.core.skills.slot.SlotFillerManager(
                    com.kernel.ai.core.skills.intent.IntentContractRegistry(),
                )
                manager.startSlotFill(
                    "round2",
                    com.kernel.ai.core.skills.slot.PendingSlotRequest(
                        "set_alarm", emptyMap(), com.kernel.ai.core.skills.slot.SlotSpec("time", "What time?"),
                    ),
                )
                val completed = manager.onUserReply("round2", answer, now = now)
                    as com.kernel.ai.core.skills.slot.SlotFillResult.Completed
                drafts.clear()
                coEvery { clockRepository.createAlarm(capture(drafts)) } returns SchedulingResult.Success(
                    ClockAlarm(
                        id = "a", label = "x", createdAtMillis = 0L, enabled = true, hour = 0, minute = 0,
                        repeatRule = AlarmRepeatRule.OneOff(0L),
                        timeZoneId = java.time.ZoneId.systemDefault().id, triggerAtMillis = 0L,
                    ),
                )
                val result = runBlocking { handlerAt(now).handle("set_alarm", completed.params) }
                assertTrue(result is SkillResult.Success, "'$answer' at $now: $result ${completed.params}")
                val draft = drafts.single()
                val date = java.time.LocalDate.ofEpochDay((draft.repeatRule as AlarmRepeatRule.OneOff).dateEpochDay)
                assertEquals(
                    listOf(want.first, want.second, want.third),
                    listOf(draft.hour, draft.minute, date.dayOfMonth),
                    "'$answer' at $now",
                )
            }
        }

        /** #3003 round 4: "12 in the morning" with a day asks midday or midnight, never noon, through the filler into set_alarm. */
        @Test
        fun `twelve in the morning with a day asks midday or midnight, through the filler into set_alarm (#3003 round 4)`() {
            val now = LocalDateTime.of(2026, 11, 27, 14, 0)
            fun manager() = com.kernel.ai.core.skills.slot.SlotFillerManager(com.kernel.ai.core.skills.intent.IntentContractRegistry())
            fun start(m: com.kernel.ai.core.skills.slot.SlotFillerManager, conv: String) = m.startSlotFill(
                conv,
                com.kernel.ai.core.skills.slot.PendingSlotRequest(
                    "set_alarm", emptyMap(), com.kernel.ai.core.skills.slot.SlotSpec("time", "What time?"),
                ),
            )
            // Answers that settle the question: (replies, expected hour, minute, expected day of month)
            val settled = listOf(
                Pair(listOf("tomorrow at 12:30 in the morning", "midnight"), Triple(0, 30, 28)),
                Pair(listOf("tomorrow at 12:30 in the morning", "noon"), Triple(12, 30, 28)),
                Pair(listOf("monday at 12 in the morning", "midnight"), Triple(0, 0, 30)),
            )
            val drafts = mutableListOf<AlarmDraft>()
            for ((replies, want) in settled) {
                val m = manager()
                start(m, "r4")
                val first = m.onUserReply("r4", replies[0], now = now)
                assertTrue(first is com.kernel.ai.core.skills.slot.SlotFillResult.NeedsMore, "'${replies[0]}' asks: $first")
                val completed = m.onUserReply("r4", replies[1], now = now)
                    as com.kernel.ai.core.skills.slot.SlotFillResult.Completed
                drafts.clear()
                coEvery { clockRepository.createAlarm(capture(drafts)) } returns SchedulingResult.Success(
                    ClockAlarm(
                        id = "a", label = "x", createdAtMillis = 0L, enabled = true, hour = 0, minute = 0,
                        repeatRule = AlarmRepeatRule.OneOff(0L),
                        timeZoneId = java.time.ZoneId.systemDefault().id, triggerAtMillis = 0L,
                    ),
                )
                val result = runBlocking { handlerAt(now).handle("set_alarm", completed.params) }
                assertTrue(result is SkillResult.Success, "${replies}: $result ${completed.params}")
                val draft = drafts.single()
                val date = java.time.LocalDate.ofEpochDay((draft.repeatRule as AlarmRepeatRule.OneOff).dateEpochDay)
                assertEquals(
                    listOf(want.first, want.second, want.third),
                    listOf(draft.hour, draft.minute, date.dayOfMonth),
                    "$replies at $now",
                )
            }
        }

        /** #3003 round 4: the question is not settled by "morning" or "evening"; it asks again, and never sets noon or 24:30. */
        @Test
        fun `twelve in the morning answered with morning or evening asks again and never sets noon (#3003 round 4)`() {
            val now = LocalDateTime.of(2026, 11, 27, 14, 0)
            for (again in listOf("morning", "evening", "12 this morning")) {
                val m = com.kernel.ai.core.skills.slot.SlotFillerManager(com.kernel.ai.core.skills.intent.IntentContractRegistry())
                m.startSlotFill(
                    "r4again",
                    com.kernel.ai.core.skills.slot.PendingSlotRequest(
                        "set_alarm", emptyMap(), com.kernel.ai.core.skills.slot.SlotSpec("time", "What time?"),
                    ),
                )
                val first = m.onUserReply("r4again", "tomorrow at 12:30 in the morning", now = now)
                assertTrue(first is com.kernel.ai.core.skills.slot.SlotFillResult.NeedsMore, "asks midday or midnight: $first")
                val second = m.onUserReply("r4again", again, now = now)
                assertTrue(
                    second !is com.kernel.ai.core.skills.slot.SlotFillResult.Completed,
                    "'$again' must ask again, not set a time: $second",
                )
            }
        }

        /** #3003 round 4: a label on the 12 in the morning question is kept through the router and the filler. */
        @Test
        fun `twelve in the morning keeps its label through the router, the filler and set_alarm (#3003 round 4)`() {
            val now = LocalDateTime.of(2026, 11, 27, 14, 0)
            for (sentence in listOf(
                "set an alarm for 12 in the morning called pills",
                "set an alarm for tomorrow at 12:30 in the morning called pills",
            )) {
                val routed = QuickIntentRouter(clock = { now }).route(sentence)
                val need = routed as? QuickIntentRouter.RouteResult.NeedsSlot
                assertTrue(need != null, "'$sentence' asks the time: $routed")
                assertEquals("pills", need!!.intent.params["label"], "'$sentence': ${need.intent.params}")
                val m = com.kernel.ai.core.skills.slot.SlotFillerManager(com.kernel.ai.core.skills.intent.IntentContractRegistry())
                m.startSlotFill(
                    "r4label",
                    com.kernel.ai.core.skills.slot.PendingSlotRequest(need.intent.intentName, need.intent.params, need.missingSlot),
                )
                val completed = m.onUserReply("r4label", "midnight", now = now)
                    as com.kernel.ai.core.skills.slot.SlotFillResult.Completed
                assertEquals("pills", completed.params["label"], "'$sentence': ${completed.params}")
            }
        }

        /**
         * #3003 round 5: after "tomorrow at 12:30" (or "... in the morning") the question is midday or midnight. A full time
         * ("6 in the evening", "7 in the morning", "tomorrow morning at 8") is read; a reply with hour 12 and a day part, or a
         * bare day part, asks again; "midnight" and "noon" are unchanged. Through the filler into set_alarm.
         */
        @Test
        fun `midday or midnight question after tomorrow at 12 30 reads full times and asks again for twelve with a day part (#3003 round 5)`() {
            val now = LocalDateTime.of(2026, 11, 27, 14, 0)
            fun answer(prefix: String, reply: String): com.kernel.ai.core.skills.slot.SlotFillResult {
                val m = com.kernel.ai.core.skills.slot.SlotFillerManager(com.kernel.ai.core.skills.intent.IntentContractRegistry())
                m.startSlotFill(
                    "r5",
                    com.kernel.ai.core.skills.slot.PendingSlotRequest(
                        "set_alarm", emptyMap(), com.kernel.ai.core.skills.slot.SlotSpec("time", "What time?"),
                    ),
                )
                val first = m.onUserReply("r5", prefix, now = now)
                assertTrue(first is com.kernel.ai.core.skills.slot.SlotFillResult.NeedsMore, "'$prefix' asks midday or midnight: $first")
                return m.onUserReply("r5", reply, now = now)
            }
            val drafts = mutableListOf<AlarmDraft>()
            // Settled answers: (prefix, reply, expected hour, minute, expected day of month)
            val settled = listOf(
                Triple("tomorrow at 12:30", "6 in the evening", Triple(18, 0, 28)),
                Triple("tomorrow at 12:30 in the morning", "6 in the evening", Triple(18, 0, 28)),
                Triple("tomorrow at 12:30", "7 in the morning", Triple(7, 0, 28)),
                Triple("tomorrow at 12:30 in the morning", "7 in the morning", Triple(7, 0, 28)),
                Triple("tomorrow at 12:30", "tomorrow morning at 8", Triple(8, 0, 28)),
                Triple("tomorrow at 12:30", "midnight", Triple(0, 30, 28)),
                Triple("tomorrow at 12:30 in the morning", "midnight", Triple(0, 30, 28)),
                Triple("tomorrow at 12:30", "noon", Triple(12, 30, 28)),
                Triple("tomorrow at 12:30 in the morning", "noon", Triple(12, 30, 28)),
            )
            for ((prefix, reply, want) in settled) {
                val completed = answer(prefix, reply) as com.kernel.ai.core.skills.slot.SlotFillResult.Completed
                drafts.clear()
                coEvery { clockRepository.createAlarm(capture(drafts)) } returns SchedulingResult.Success(
                    ClockAlarm(
                        id = "a", label = "x", createdAtMillis = 0L, enabled = true, hour = 0, minute = 0,
                        repeatRule = AlarmRepeatRule.OneOff(0L),
                        timeZoneId = java.time.ZoneId.systemDefault().id, triggerAtMillis = 0L,
                    ),
                )
                val result = runBlocking { handlerAt(now).handle("set_alarm", completed.params) }
                assertTrue(result is SkillResult.Success, "'$prefix' then '$reply': $result ${completed.params}")
                val draft = drafts.single()
                val date = java.time.LocalDate.ofEpochDay((draft.repeatRule as AlarmRepeatRule.OneOff).dateEpochDay)
                assertEquals(
                    listOf(want.first, want.second, want.third),
                    listOf(draft.hour, draft.minute, date.dayOfMonth),
                    "'$prefix' then '$reply'",
                )
            }
            // Asks again, never noon (and never a time at all).
            for (prefix in listOf("tomorrow at 12:30", "tomorrow at 12:30 in the morning")) {
                for (reply in listOf("12 this morning", "12:30 in the morning", "twelve in the evening", "morning", "evening")) {
                    val second = answer(prefix, reply)
                    assertTrue(
                        second !is com.kernel.ai.core.skills.slot.SlotFillResult.Completed,
                        "'$prefix' then '$reply' must ask again, not set a time: $second",
                    )
                }
            }
        }

        /** #3003 review: the answer, through the slot filler, into set_alarm, with the clock at 23:30. */
        @Test
        fun `a tonight answer at 23 30 that has passed fails in set_alarm, from the answer through to the handler (#3003)`() {
            val now = LocalDateTime.of(2026, 11, 27, 23, 30)
            for (answer in listOf("20 tonight", "9pm tonight", "tonight 9pm", "7 p.m. tonight")) {
                val manager = com.kernel.ai.core.skills.slot.SlotFillerManager(com.kernel.ai.core.skills.intent.IntentContractRegistry())
                manager.startSlotFill(
                    "alarm",
                    com.kernel.ai.core.skills.slot.PendingSlotRequest(
                        "set_alarm", emptyMap(), com.kernel.ai.core.skills.slot.SlotSpec("time", "What time?"),
                    ),
                )
                val completed = manager.onUserReply("alarm", answer, now = now) as com.kernel.ai.core.skills.slot.SlotFillResult.Completed
                val result = handleIntent(handlerAt(now), "set_alarm", completed.params)
                val failure = result as SkillResult.Failure
                assertTrue(failure.error.contains("has passed"), "'$answer' ${completed.params}: ${failure.error}")
            }
        }

        /** 1am tonight means the coming night, so it is not refused as passed. */
        @Test
        fun `1am tonight at 23 30 is the coming night, not a passed time (#3003)`() {
            val now = LocalDateTime.of(2026, 11, 27, 23, 30)
            val manager = com.kernel.ai.core.skills.slot.SlotFillerManager(com.kernel.ai.core.skills.intent.IntentContractRegistry())
            manager.startSlotFill(
                "alarm",
                com.kernel.ai.core.skills.slot.PendingSlotRequest(
                    "set_alarm", emptyMap(), com.kernel.ai.core.skills.slot.SlotSpec("time", "What time?"),
                ),
            )
            val completed = manager.onUserReply("alarm", "1am tonight", now = now) as com.kernel.ai.core.skills.slot.SlotFillResult.Completed
            val result = handleIntent(handlerAt(now), "set_alarm", completed.params)
            assertTrue(result !is SkillResult.Failure || !result.error.contains("has passed"), "${completed.params}: $result")
        }

        @Test
        fun `set_alarm tonight at a passed time fails visibly and sets nothing (#3003)`() {
            // set_alarm reads the system clock, so a time that has passed today on any run is 00:01 tonight.
            val result = handleIntent(
                handlerAt(LocalDateTime.of(2026, 11, 27, 23, 50)),
                "set_alarm",
                mapOf("time" to "00:01", "day_cue" to "tonight"),
            )
            val failure = result as SkillResult.Failure
            assertEquals("run_intent", failure.skillName)
            assertTrue(failure.error.contains("has passed"), failure.error)
        }

        @Test
        fun `add_reminder with a weekday that contradicts its date asks and saves nothing`() {
            val now = LocalDateTime.of(2026, 12, 21, 10, 0)
            val result = handleIntent(
                handlerAt(now),
                "add_reminder",
                mapOf(
                    "item" to "call mum",
                    "day" to "5th",
                    "time" to "08:00",
                    "day_conflict" to "The 5th is a Tuesday. Did you mean Tuesday the 5th, or Monday the 4th?",
                ),
            )
            assertEquals(
                SkillResult.DirectReply("The 5th is a Tuesday. Did you mean Tuesday the 5th, or Monday the 4th?"),
                result,
            )
            coVerify(exactly = 0) { listItemDao.insert(any()) }
        }

        /** #3322: every form of a date with its year that the model or the router sends, as "day" or as "date". */
        @Test
        fun `set_alarm and add_reminder read a date with its year`() {
            val now = LocalDateTime.of(2026, 12, 29, 20, 0)
            val want = java.time.LocalDate.of(2027, 3, 1)
            val drafts = mutableListOf<AlarmDraft>()
            val said = listOf(
                "1 March 2027", "1 march 2027", "1st of March 2027", "the 1st of March 2027", "March 1 2027", "March 1st, 2027",
                "Monday 1 March 2027", "Monday, March 1, 2027", "1 Mar 2027", "2027-03-01", "1/3/2027",
            )
            for (key in listOf("day", "date")) for (day in said) {
                drafts.clear()
                coEvery { clockRepository.createAlarm(capture(drafts)) } returns SchedulingResult.SchedulingFailed()
                handleIntent(handlerAt(now), "set_alarm", mapOf("time" to "6:45", key to day))
                assertEquals(AlarmRepeatRule.OneOff(want.toEpochDay()), drafts.single().repeatRule, "$key=$day")

                val inserted = mutableListOf<ListItemEntity>()
                coEvery { listItemDao.insert(capture(inserted)) } returns Unit
                handleIntent(handlerAt(now), "add_reminder", mapOf("item" to "renew my licence", "time" to "9am", key to day))
                val zone = java.time.ZoneId.systemDefault()
                assertEquals(want.atTime(9, 0), java.time.Instant.ofEpochMilli(inserted.single().notificationTime!!).atZone(zone).toLocalDateTime(), "$key=$day")
            }
        }

        /** #3322: a date that has passed, or that does not exist, is said, and nothing is set. */
        @Test
        fun `set_alarm and add_reminder say that a date has passed or can't be read`() {
            val now = LocalDateTime.of(2026, 12, 29, 20, 0)
            fun set(intent: String, day: String) = handleIntent(handlerAt(now), intent, mapOf("item" to "call mum", "time" to "9am", "day" to day))
            val passed = "That time has already passed. Did you mean a later time?"
            assertEquals(SkillResult.Failure("run_intent", passed), set("set_alarm", "1 March 2025"))
            assertEquals(SkillResult.Failure("add_reminder", passed), set("add_reminder", "1 March 2025"))
            for (day in listOf("31 June 2027", "1/3/27")) {
                val unread = SkillResult.DirectReply("I couldn't read \"$day\" as a date. Say the day and month, such as \"20 January\".")
                assertEquals(unread, set("set_alarm", day))
                assertEquals(unread, set("add_reminder", day))
            }
            coVerify(exactly = 0) { clockRepository.createAlarm(any()) }
            coVerify(exactly = 0) { listItemDao.insert(any()) }
        }

        @Test
        fun `add_reminder on the 20th at 7 said at 21 00 on the 20th suggests 20 January, not tomorrow`() {
            val now = LocalDateTime.of(2026, 12, 20, 21, 0)
            val result = handleIntent(
                handlerAt(now),
                "add_reminder",
                mapOf("item" to "pay rent", "day" to "20th", "time" to "19:00"),
            )
            assertEquals(
                SkillResult.Failure(
                    "add_reminder",
                    "7:00 pm on the 20th has already passed. Say '20 January at 7:00 pm' to set it for the next one.",
                ),
                result,
            )
        }

        @Test
        fun `add_reminder with an unreadable date asks for the date and saves nothing`() {
            val now = LocalDateTime.of(2026, 12, 21, 10, 0)
            val result = handleIntent(
                handlerAt(now),
                "add_reminder",
                mapOf("item" to "pay rent", "day" to "31st April", "time" to "09:00"),
            )
            assertInstanceOf(SkillResult.DirectReply::class.java, result)
            assertTrue((result as SkillResult.DirectReply).content.contains("31st April"))
            coVerify(exactly = 0) { listItemDao.insert(any()) }
        }

        /** The reminder's due time for a dated handler call on the fixed clock [now] (#2698). */
        private fun dueAtFor(now: LocalDateTime, day: String, time: String): Long? {
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            handleIntent(handlerAt(now), "add_reminder", mapOf("item" to "call mum", "day" to day, "time" to time))
            return if (insertedItemSlot.isCaptured) insertedItemSlot.captured.dueAt else null
        }

        private fun zoned(date: LocalDate, time: LocalTime): Long =
            date.atTime(time).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

        @Test
        fun `add_reminder this thursday at a passed time on that Thursday asks, and does not move to next week`() {
            val now = LocalDateTime.of(2026, 12, 17, 10, 0)
            val result = handleIntent(
                handlerAt(now),
                "add_reminder",
                mapOf("item" to "call mum", "day" to "this thursday", "time" to "09:00"),
            )
            assertEquals(
                SkillResult.Failure("add_reminder", "9:00 am today has already passed. Did you mean tomorrow at 9:00 am?"),
                result,
            )
        }

        @Test
        fun `add_reminder this thursday said on a Monday is the Thursday of this week`() {
            val now = LocalDateTime.of(2026, 12, 21, 10, 0)
            assertEquals(
                zoned(LocalDate.of(2026, 12, 24), LocalTime.of(9, 0)),
                dueAtFor(now, "this thursday", "09:00"),
            )
        }

        @Test
        fun `add_reminder today at 9 said at 21 30 asks rather than moving to tomorrow`() {
            val now = LocalDateTime.of(2026, 12, 18, 21, 30)
            val result = handleIntent(
                handlerAt(now),
                "add_reminder",
                mapOf("item" to "take the bins out", "day" to "today", "time" to "09:00"),
            )
            assertEquals(
                SkillResult.Failure("add_reminder", "9:00 am today has already passed. Did you mean tomorrow at 9:00 am?"),
                result,
            )
        }

        @Test
        fun `add_reminder on the 20th at 7 said on the 25th rolls to next month`() {
            val now = LocalDateTime.of(2026, 12, 25, 10, 0)
            assertEquals(
                zoned(LocalDate.of(2027, 1, 20), LocalTime.of(19, 0)),
                dueAtFor(now, "20th", "19:00"),
            )
        }

        @Test
        fun `add_reminder on the 20th at 7 said on the 18th keeps December`() {
            val now = LocalDateTime.of(2026, 12, 18, 10, 0)
            assertEquals(
                zoned(LocalDate.of(2026, 12, 20), LocalTime.of(19, 0)),
                dueAtFor(now, "20th", "19:00"),
            )
        }

        @Test
        fun `add_reminder 3rd of January at 10 said in December is January of next year`() {
            val now = LocalDateTime.of(2026, 12, 21, 10, 0)
            assertEquals(
                zoned(LocalDate.of(2027, 1, 3), LocalTime.of(10, 0)),
                dueAtFor(now, "3rd of January", "10:00"),
            )
        }

        @Test
        fun `add_reminder evening time today confirms today at 7 PM`() {
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            val now = LocalDateTime.of(2026, 11, 27, 14, 0)
            val result = handleIntent(handlerAt(now), "add_reminder", mapOf("item" to "bins", "day" to "today", "time" to "19:00"))
            assertEquals(
                "Added \"bins\" to your to-do list, with a reminder today at 7:00 pm.",
                assertInstanceOf(SkillResult.DirectReply::class.java, result).content,
            )
        }

        @Test
        fun `add_reminder later today across the DST fall-back is accepted in the device zone`() {
            val zone = java.time.ZoneId.of("Australia/Sydney")
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            // 01:30 AEDT on 2026-04-05; 02:30 that day is still ahead on the real timeline.
            val now = LocalDateTime.of(2026, 4, 5, 1, 30)
            val result = handleIntent(handlerAt(now, zone), "add_reminder", mapOf("item" to "bins", "day" to "today", "time" to "02:30"))
            assertTrue(assertInstanceOf(SkillResult.DirectReply::class.java, result).content.startsWith("Added \"bins\""))
        }

        @Test
        fun `add_reminder defaulted morning time after 7 pm confirms tomorrow at 6 AM`() {
            val insertedItemSlot = slot<ListItemEntity>()
            coEvery { listItemDao.insert(capture(insertedItemSlot)) } just Runs
            coEvery { listItemDao.getByList(1L) } answers {
                if (insertedItemSlot.isCaptured) listOf(insertedItemSlot.captured.copy(id = 42L)) else emptyList()
            }
            val now = LocalDateTime.of(2026, 11, 27, 19, 0)
            val result = handleIntent(handlerAt(now), "add_reminder", mapOf("item" to "bins", "time" to "06:00"))
            assertEquals(
                "Added \"bins\" to your to-do list, with a reminder tomorrow at 6:00 am.",
                assertInstanceOf(SkillResult.DirectReply::class.java, result).content,
            )
        }
    }
    private fun emailCursor(vararg rows: EmailRow): Cursor {
        val cursor = mockk<Cursor>()
        val columns = mapOf(
            ContactsContract.CommonDataKinds.Email.ADDRESS to 0,
            ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY to 1,
            ContactsContract.CommonDataKinds.Email.CONTACT_ID to 2,
            ContactsContract.CommonDataKinds.Email.IS_PRIMARY to 3,
            ContactsContract.CommonDataKinds.Email.IS_SUPER_PRIMARY to 4,
        )
        var index = -1

        every { cursor.moveToNext() } answers {
            index += 1
            index < rows.size
        }
        every { cursor.getColumnIndexOrThrow(any()) } answers {
            columns[firstArg<String>()] ?: error("Unknown column ${firstArg<String>()}")
        }

        every { cursor.getString(0) } answers { rows[index].address }
        every { cursor.getString(1) } answers { rows[index].displayName }
        every { cursor.getString(2) } answers { rows[index].contactId }
        every { cursor.getInt(3) } answers { if (rows[index].isPrimary) 1 else 0 }
        every { cursor.getInt(4) } answers { if (rows[index].isSuperPrimary) 1 else 0 }
        every { cursor.close() } just Runs

        return cursor
    }

    @Test
    fun `resolveDate strips ordinal suffixes from date strings`() {
        val method = NativeIntentHandler::class.java.getDeclaredMethod(
            "resolveDate",
            String::class.java,
        ).also { it.isAccessible = true }

        val today = java.time.LocalDate.now()

        // "9th June" → resolveDate should strip "th" and parse "9 June"
        val result = method.invoke(handler, "9th June")
        assertNotNull(result, "Expected non-null for '9th June'")
        val localDate = result as java.time.LocalDate
        // No year: this year's 9 June, or next year's once it has passed (#2453).
        val expectedYear = if (java.time.LocalDate.of(today.year, 6, 9).isBefore(today)) today.year + 1 else today.year
        assertEquals(expectedYear, localDate.year, "Year is this year until 9 June has passed")
        assertEquals(6, localDate.monthValue, "Month should be June (6)")
        assertEquals(9, localDate.dayOfMonth, "Day should be 9")
    }

    private fun handlerAt(now: LocalDateTime, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): NativeIntentHandler = NativeIntentHandler(
        context = context,
        clockRepository = clockRepository,
        clockAlertController = clockAlertController,
        listItemDao = listItemDao,
        listNameDao = listNameDao,
        contactAliasRepository = contactAliasRepository,
        importantDateRepository = importantDateRepository,
        calendarBirthdayLookup = calendarBirthdayLookup,
        calendarEventStore = calendarEventStore,
        memoryRepository = mockk<MemoryRepository>(relaxed = true),
        embeddingEngine = mockk<EmbeddingEngine>(relaxed = true),
        cookingConversionService = cookingConversionService,
        currencyConversionService = currencyConversionService,
        userProfileRepository = mockk<UserProfileRepository>(relaxed = true),
        noteDao = noteDao,
        noteSmartTitleUseCase = noteSmartTitleUseCase,
        listNotificationScheduler = listNotificationScheduler,
        clock = java.time.Clock.fixed(now.atZone(zone).toInstant(), zone),
    )

    @Test
    fun `resolveCalendarSchedule splits ISO datetime into date and time`() {
        // Fixed clock, so the 2027 fixtures are never in the past (the real clock would move past them).
        val fixed = java.time.Clock.fixed(LocalDateTime.of(2027, 6, 1, 12, 0).toInstant(java.time.ZoneOffset.UTC), java.time.ZoneOffset.UTC)
        // E4B may pass "2027-06-06T09:00:00" as date with no separate time param.
        // resolveCalendarSchedule should split it: date=2027-06-06, time="09:00". (A past date is refused, #2478;
        // it runs on the fixed clock above, so the 2027 fixture stays in the future.)
        val resolved = resolveCalendarSchedule("2027-06-06T09:00:00", null, fixed)!!
        val date = resolved.first
        assertEquals(2027, date.year)
        assertEquals(6, date.monthValue)
        assertEquals(6, date.dayOfMonth)
        assertEquals("09:00", resolved.second)

        // Space-separated variant: "2027-12-25 14:30" with no separate time
        val resolved2 = resolveCalendarSchedule("2027-12-25 14:30", null, fixed)!!
        val date2 = resolved2.first
        assertEquals(2027, date2.year)
        assertEquals(12, date2.monthValue)
        assertEquals(25, date2.dayOfMonth)
        assertEquals("14:30", resolved2.second)

        // Explicit time param takes priority over extracted time
        val resolved3 = resolveCalendarSchedule("2027-06-06T09:00:00", "11:00", fixed)!!
        assertEquals("11:00", resolved3.second)

        // Natural language like "Sunday at 3:00 p.m." must NOT be treated as ISO datetime
        val resolved4 = resolveCalendarSchedule("Sunday at 3:00 p.m.", null, fixed)!!
        val date4 = resolved4.first
        assertEquals(
            java.time.LocalDate.of(2027, 6, 1).with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.SUNDAY)),
            date4,
        )
        assertEquals("3:00 p.m.", resolved4.second)
    }

    @Nested
    @DisplayName("Do Not Disturb")
    inner class DoNotDisturbRow {

        @Test
        fun `toggle_dnd_on with granted access returns success`() {
            val nm = mockk<NotificationManager>(relaxed = true)
            every { nm.isNotificationPolicyAccessGranted } returns true
            every { nm.currentInterruptionFilter } returns NotificationManager.INTERRUPTION_FILTER_NONE
            every {
                context.getSystemService(Context.NOTIFICATION_SERVICE)
            } returns nm

            val result = handleIntent("toggle_dnd_on", emptyMap())

            assertInstanceOf(SkillResult.Success::class.java, result)
            assertEquals("Do Not Disturb is on", (result as SkillResult.Success).content)
            verify { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE) }
        }

        @Test
        fun `toggle_dnd_off with granted access returns success`() {
            val nm = mockk<NotificationManager>(relaxed = true)
            every { nm.isNotificationPolicyAccessGranted } returns true
            every { nm.currentInterruptionFilter } returns NotificationManager.INTERRUPTION_FILTER_ALL
            every {
                context.getSystemService(Context.NOTIFICATION_SERVICE)
            } returns nm

            val result = handleIntent("toggle_dnd_off", emptyMap())

            assertInstanceOf(SkillResult.Success::class.java, result)
            assertEquals("Do Not Disturb is off", (result as SkillResult.Success).content)
            verify { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL) }
        }

        private fun dndManager(before: Int, after: Int = before): NotificationManager {
            val nm = mockk<NotificationManager>(relaxed = true)
            every { nm.isNotificationPolicyAccessGranted } returns true
            every { nm.currentInterruptionFilter } returnsMany listOf(before, after)
            every { context.getSystemService(Context.NOTIFICATION_SERVICE) } returns nm
            return nm
        }

        @Test
        fun `toggle_dnd_on reads back priority only and reports on with the mode`() {
            dndManager(
                before = NotificationManager.INTERRUPTION_FILTER_ALL,
                after = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            )

            val result = handleIntent("toggle_dnd_on", emptyMap())

            assertInstanceOf(SkillResult.Success::class.java, result)
            assertEquals("Do Not Disturb is on (priority only)", (result as SkillResult.Success).content)
        }

        @Test
        fun `toggle_dnd_on reads back alarms only and reports on with the mode`() {
            dndManager(
                before = NotificationManager.INTERRUPTION_FILTER_ALL,
                after = NotificationManager.INTERRUPTION_FILTER_ALARMS,
            )

            val result = handleIntent("toggle_dnd_on", emptyMap())

            assertInstanceOf(SkillResult.Success::class.java, result)
            assertEquals("Do Not Disturb is on (alarms only)", (result as SkillResult.Success).content)
        }

        @Test
        fun `toggle_dnd_on the system does not apply returns unchanged failure with detail`() {
            dndManager(before = NotificationManager.INTERRUPTION_FILTER_ALL)

            val result = handleIntent("toggle_dnd_on", emptyMap())

            assertInstanceOf(SkillResult.Failure::class.java, result)
            val failure = result as SkillResult.Failure
            assertTrue(failure.error.contains("so it is unchanged and still off"))
            assertTrue(failure.error.contains("Open Do Not Disturb settings"))
            assertFalse(failure.error.contains("is on"))
            assertEquals(
                "interruptionFilter before=${NotificationManager.INTERRUPTION_FILTER_ALL} " +
                    "after=${NotificationManager.INTERRUPTION_FILTER_ALL} " +
                    "target=${NotificationManager.INTERRUPTION_FILTER_NONE}",
                failure.technicalDetail,
            )
        }

        @Test
        fun `toggle_dnd_on changed but ends at all returns failure without unchanged wording`() {
            dndManager(
                before = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                after = NotificationManager.INTERRUPTION_FILTER_ALL,
            )

            val result = handleIntent("toggle_dnd_on", emptyMap())

            assertInstanceOf(SkillResult.Failure::class.java, result)
            val error = (result as SkillResult.Failure).error
            assertTrue(error.startsWith("Jandal could not turn Do Not Disturb on."))
            assertFalse(error.contains("unchanged"))
        }

        @Test
        fun `toggle_dnd_off with another mode still on returns failure naming that mode`() {
            dndManager(
                before = NotificationManager.INTERRUPTION_FILTER_NONE,
                after = NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            )

            val result = handleIntent("toggle_dnd_off", emptyMap())

            assertInstanceOf(SkillResult.Failure::class.java, result)
            val error = (result as SkillResult.Failure).error
            assertTrue(error.contains("Jandal turned off its own Do Not Disturb"))
            assertTrue(error.contains("another mode or schedule is still keeping it on (priority only)"))
            assertFalse(error.contains("unchanged"))
        }

        @Test
        fun `toggle_dnd_off the system does not apply says unchanged and still on`() {
            dndManager(before = NotificationManager.INTERRUPTION_FILTER_NONE)

            val result = handleIntent("toggle_dnd_off", emptyMap())

            assertInstanceOf(SkillResult.Failure::class.java, result)
            val error = (result as SkillResult.Failure).error
            assertTrue(error.contains("is still on (total silence)"))
            assertTrue(error.contains("Open Do Not Disturb settings"))
            assertFalse(error.contains("is off"))
        }

        @Test
        fun `toggle_dnd_on access revoked during the call returns CapabilityRequired`() {
            val nm = dndManager(before = NotificationManager.INTERRUPTION_FILTER_ALL)
            every { nm.setInterruptionFilter(any()) } throws SecurityException("Not allowed to change Do Not Disturb")

            val result = handleIntent("toggle_dnd_on", emptyMap())
            assertInstanceOf(SkillResult.CapabilityRequired::class.java, result)
            val capResult = result as SkillResult.CapabilityRequired
            assertEquals("toggle_dnd_on", capResult.skillName)
            assertEquals("true", capResult.contextParams["enabled"])
        }

        @Test
        fun `toggle_dnd_on with missing access returns CapabilityRequired`() {
            val nm = mockk<NotificationManager>(relaxed = true)
            every { nm.isNotificationPolicyAccessGranted } returns false
            every {
                context.getSystemService(Context.NOTIFICATION_SERVICE)
            } returns nm

            val result = handleIntent("toggle_dnd_on", emptyMap())

            assertInstanceOf(SkillResult.CapabilityRequired::class.java, result)
            val capResult = result as SkillResult.CapabilityRequired
            assertEquals(CapabilityKey.DoNotDisturbControl, capResult.capabilityKey)
            assertEquals("toggle_dnd_on", capResult.skillName)
            assertEquals("true", capResult.contextParams["enabled"])
            // Must NOT directly launch settings
            verify(exactly = 0) { context.startActivity(any()) }
        }

        @Test
        fun `toggle_dnd_off with missing access returns CapabilityRequired`() {
            val nm = mockk<NotificationManager>(relaxed = true)
            every { nm.isNotificationPolicyAccessGranted } returns false
            every {
                context.getSystemService(Context.NOTIFICATION_SERVICE)
            } returns nm

            val result = handleIntent("toggle_dnd_off", emptyMap())

            assertInstanceOf(SkillResult.CapabilityRequired::class.java, result)
            val capResult = result as SkillResult.CapabilityRequired
            assertEquals(CapabilityKey.DoNotDisturbControl, capResult.capabilityKey)
            assertEquals("toggle_dnd_off", capResult.skillName)
            assertEquals("false", capResult.contextParams["enabled"])
            // Must NOT directly launch settings
            verify(exactly = 0) { context.startActivity(any()) }
        }

        @Test
        fun `missing access does not produce misleading success result`() {
            val nm = mockk<NotificationManager>(relaxed = true)
            every { nm.isNotificationPolicyAccessGranted } returns false
            every {
                context.getSystemService(Context.NOTIFICATION_SERVICE)
            } returns nm

            val result = handleIntent("toggle_dnd_on", emptyMap())

            // Must NOT be Success
            assertInstanceOf(SkillResult.CapabilityRequired::class.java, result)
        }
    }

    @Nested
    inner class UnknownIntentFallback {
        private val calendarReply = UnknownIntentReplies.CALENDAR_READ_REPLY

        @Test
        fun `get_calendar gives calendar capability reply and keeps detail for the chip`() {
            val result = handleIntent("get_calendar", mapOf("date" to "next week"))

            val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
            assertEquals(calendarReply, failure.error)
            assertFalse(failure.fallThroughToModel)
            assertEquals("Unknown intent: get_calendar", failure.technicalDetail)
            verify(exactly = 0) { context.startActivity(any()) }
            coVerify(exactly = 0) { clockRepository.createAlarm(any()) }
        }

        @Test
        fun `read_calendar gives calendar capability reply`() {
            val result = handleIntent("read_calendar", emptyMap())

            val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
            assertEquals(calendarReply, failure.error)
            verify(exactly = 0) { context.startActivity(any()) }
        }

        @Test
        fun `write-style calendar name gets generic reply, not the read offer`() {
            val failure = assertInstanceOf(
                SkillResult.Failure::class.java,
                handleIntent("add_calendar_event", emptyMap()),
            )

            assertEquals(UnknownIntentReplies.GENERIC_REPLY, failure.error)
            verify(exactly = 0) { context.startActivity(any()) }
        }

        @Test
        fun `nonsense intent gives generic reply and does not echo the name to the user`() {
            val result = handleIntent("frobnicate_widgets", emptyMap())

            val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
            assertEquals(UnknownIntentReplies.GENERIC_REPLY, failure.error)
            assertEquals("Unknown intent: frobnicate_widgets", failure.technicalDetail)
            verify(exactly = 0) { context.startActivity(any()) }
        }
    }

    @Nested
    @DisplayName("create_calendar_event")
    inner class CreateCalendarEvent {
        private val params = mapOf("title" to "Dentist", "date" to "2099-01-10")

        @Test
        @DisplayName("READ missing: asks for calendar capability instead of inserting")
        fun readMissingRequestsCapability() = runBlocking {
            every { calendarEventStore.hasReadPermission() } returns false
            every { calendarEventStore.hasWritePermission() } returns true

            val result = handler.handle("create_calendar_event", params)

            assertTrue(result is SkillResult.CapabilityRequired)
            assertEquals(
                com.kernel.ai.core.permissions.CapabilityKey.CalendarWrite,
                (result as SkillResult.CapabilityRequired).capabilityKey,
            )
            verify(exactly = 0) { calendarEventStore.insertEvent(any(), any()) }
        }

        @Test
        @DisplayName("WRITE missing: asks for calendar capability instead of reporting no calendar")
        fun writeMissingRequestsCapability() = runBlocking {
            every { calendarEventStore.hasReadPermission() } returns true
            every { calendarEventStore.hasWritePermission() } returns false

            val result = handler.handle("create_calendar_event", params)

            assertTrue(result is SkillResult.CapabilityRequired)
            verify(exactly = 0) { calendarEventStore.insertEvent(any(), any()) }
        }

        @Test
        @DisplayName("invitees: refuses so no event is inserted without them")
        fun inviteesAreRefused() = runBlocking {
            every { calendarEventStore.hasReadPermission() } returns true
            every { calendarEventStore.hasWritePermission() } returns true
            every { calendarEventStore.findDefaultWritableCalendar() } returns WritableCalendar(7L, "Home")

            val result = handler.handle("create_calendar_event", params + ("attendees" to "Sarah"))

            assertTrue(result is SkillResult.Failure)
            verify(exactly = 0) { calendarEventStore.insertEvent(any(), any()) }
        }

        @Test
        @DisplayName("past date: says the date has already passed, not that it could not be parsed (#2483)")
        fun pastDateSaysAlreadyPassed() = runBlocking {
            every { calendarEventStore.hasReadPermission() } returns true
            every { calendarEventStore.hasWritePermission() } returns true
            every { calendarEventStore.findDefaultWritableCalendar() } returns WritableCalendar(7L, "Home")

            val result = handler.handle("create_calendar_event", params + ("date" to "2001-01-10"))

            val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
            assertEquals("That date has already passed.", failure.error)
            verify(exactly = 0) { calendarEventStore.insertEvent(any(), any()) }
        }

        @Test
        @DisplayName("ambiguous bare hour (tonight at 3): asks am or pm and inserts nothing (#2510)")
        fun ambiguousBareHourAsksAmPm() = runBlocking {
            every { calendarEventStore.hasReadPermission() } returns true
            every { calendarEventStore.hasWritePermission() } returns true
            every { calendarEventStore.findDefaultWritableCalendar() } returns WritableCalendar(7L, "Home")

            val result = handler.handle(
                "create_calendar_event",
                params + ("date" to "tomorrow") + (CalendarSlotExtractor.AMBIGUOUS_TIME_KEY to "true"),
            )

            val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
            assertEquals("Is that am or pm? Say the time with am or pm, or in 24-hour form.", failure.error)
            verify(exactly = 0) { calendarEventStore.insertEvent(any(), any()) }
        }

        @Test
        @DisplayName("a time today that has already passed: says so and inserts nothing (#2510)")
        fun timeTodayAlreadyPassed() = runBlocking {
            every { calendarEventStore.hasReadPermission() } returns true
            every { calendarEventStore.hasWritePermission() } returns true
            every { calendarEventStore.findDefaultWritableCalendar() } returns WritableCalendar(7L, "Home")

            // Pinned to 2pm on 11 Dec 2026, so 00:00 that day has already passed. The date is fixed, not today (#2510).
            val pinned = handlerAt(LocalDateTime.of(2026, 12, 11, 14, 0))
            val result = pinned.handle("create_calendar_event", params + ("date" to "2026-12-11") + ("time" to "00:00"))

            val failure = assertInstanceOf(SkillResult.Failure::class.java, result)
            assertEquals("That time has already passed.", failure.error)
            verify(exactly = 0) { calendarEventStore.insertEvent(any(), any()) }
        }

        @Test
        @DisplayName("no writable calendar: fails without inserting")
        fun noWritableCalendarFails() = runBlocking {
            every { calendarEventStore.hasReadPermission() } returns true
            every { calendarEventStore.hasWritePermission() } returns true
            every { calendarEventStore.findDefaultWritableCalendar() } returns null

            val result = handler.handle("create_calendar_event", params)

            assertTrue(result is SkillResult.Failure)
            verify(exactly = 0) { calendarEventStore.insertEvent(any(), any()) }
        }

        @Test
        @DisplayName("all-day: inserts into the default calendar at UTC midnight with UTC zone")
        fun allDayInsertsAtUtcMidnight() = runBlocking {
            every { calendarEventStore.hasReadPermission() } returns true
            every { calendarEventStore.hasWritePermission() } returns true
            every { calendarEventStore.findDefaultWritableCalendar() } returns WritableCalendar(7L, "Home")
            every { calendarEventStore.insertEvent(any(), any()) } returns 42L
            val expectedBegin = LocalDate.of(2099, 1, 10).atStartOfDay(java.time.ZoneId.of("UTC"))
                .toInstant().toEpochMilli()

            val result = handler.handle("create_calendar_event", params)

            assertTrue(result is SkillResult.Success)
            verify(exactly = 1) {
                calendarEventStore.insertEvent(
                    calendarId = 7L,
                    event = match {
                        it.allDay && it.beginMillis == expectedBegin && it.timeZoneId == "UTC"
                    },
                )
            }
        }
    }

    @Test
    fun `play_media_album sets the SearchManager QUERY to album and artist`() {
        val extras = captureMediaExtras("play_media_album", mapOf("album" to "Abbey Road", "artist" to "The Beatles"))
        assertEquals("Abbey Road", extras[MediaStore.EXTRA_MEDIA_ALBUM])
        assertEquals("Abbey Road The Beatles", extras[SearchManager.QUERY])
    }

    @Test
    fun `play_media_playlist sets the SearchManager QUERY to the playlist name`() {
        val extras = captureMediaExtras("play_media_playlist", mapOf("playlist" to "running"))
        assertEquals("running", extras[SearchManager.QUERY])
    }

    private fun captureMediaExtras(intentName: String, params: Map<String, String>): Map<String, String?> {
        val extras = mutableMapOf<String, String?>()
        mockkConstructor(Intent::class)
        try {
            every { anyConstructed<Intent>().setFlags(any()) } answers { self as Intent }
            every { anyConstructed<Intent>().putExtra(any<String>(), any<String>()) } answers {
                extras[firstArg<String>()] = secondArg<String>()
                self as Intent
            }
            handleIntent(intentName, params)
            return extras
        } finally {
            unmockkConstructor(Intent::class)
        }
    }

    /** #3301: open_app matches launchable apps (queryIntentActivities), not only packages listed in <queries>. */
    @Nested
    inner class OpenAppLookup {
        private val pm = mockk<PackageManager>(relaxed = true)
        private val launchedPackage = slot<String>()
        private val launchedClass = slot<String>()

        /** Every app on the test phone. The must-not-match rows run against all of them. */
        private val installedApps = listOf(
            app("com.reddit.frontpage", "Reddit"),
            app("com.fitbit.FitbitMobile", "Fitbit"),
            app("com.overdrive.mobile.android.libby", "Libby"),
            app("com.dd.doordash", "DoorDash"),
            app("com.whatsapp", "WhatsApp"),
            app("com.linkedin.android", "LinkedIn"),
            app("com.facebook.orca", "Messenger"),
            app("com.microsoft.office.outlook", "Microsoft Outlook"),
            app("com.samsung.android.dialer", "Phone"),
            app("com.google.android.googlequicksearchbox", "Google"),
            app("com.sec.android.app.popupcalculator", "Calculator"),
            app("com.sec.android.app.camera", "Camera"),
            app("com.sec.android.app.myfiles", "My Files"),
            app("com.samsung.android.app.notes", "Samsung Notes"),
            app("com.sec.android.app.sbrowser", "Samsung Internet"),
            app("com.google.android.apps.youtube.music", "YouTube Music"),
            app("com.android.settings", "Settings"),
            app("com.google.android.gm", "Gmail"),
            app("com.google.android.apps.maps", "Maps"),
            app("com.google.android.calculator", "Calculator"),
            app("com.microsoft.appmanager", "Link to Windows"),
            app("com.android.chrome", "Chrome"),
            app("com.android.vending", "Play Store"),
        )

        @BeforeEach
        fun wirePackageManager() {
            every { context.packageManager } returns pm
            installed(*installedApps.toTypedArray())
            mockkConstructor(Intent::class)
            every { anyConstructed<Intent>().addCategory(any()) } answers { self as Intent }
            every { anyConstructed<Intent>().setFlags(any()) } answers { self as Intent }
            every {
                anyConstructed<Intent>().setClassName(capture(launchedPackage), capture(launchedClass))
            } answers { self as Intent }
        }

        @AfterEach
        fun unwirePackageManager() = unmockkConstructor(Intent::class)

        /** A launcher entry as queryIntentActivities returns it. */
        private fun app(pkg: String, label: String, className: String = "$pkg.MainActivity"): ResolveInfo {
            val activity = mockk<ActivityInfo>(relaxed = true)
            activity.packageName = pkg
            activity.name = className
            val info = mockk<ResolveInfo>(relaxed = true)
            info.activityInfo = activity
            every { info.loadLabel(pm) } returns label
            return info
        }

        private fun installed(vararg apps: ResolveInfo) {
            every {
                pm.queryIntentActivities(any<Intent>(), any<PackageManager.ResolveInfoFlags>())
            } returns apps.toList()
        }

        private fun findLaunchIntent(appName: String, preferredPackage: String? = null): Intent? {
            val method = NativeIntentHandler::class.java.getDeclaredMethod(
                "findLaunchIntent",
                String::class.java,
                String::class.java,
            ).apply { isAccessible = true }
            return method.invoke(handler, appName, preferredPackage) as Intent?
        }

        @ParameterizedTest(name = "\"{0}\" does not open any installed app")
        @ValueSource(strings = [
            "it", "this", "that", "one", "app", "apps", "up", "me",
            "over", "door", "link", "the link", "page", "Facebook", "mic", "X", "start over",
        ])
        fun `requests that name no app match nothing`(request: String) {
            val result = handleIntent("open_app", mapOf("app_name" to request))

            assertEquals(SkillResult.Failure("open_app", "Could not find app: $request"), result)
            assertFalse(launchedClass.isCaptured)
            verify(exactly = 0) { context.startActivity(any()) }
        }

        @ParameterizedTest(name = "\"{0}\" opens {1}")
        @CsvSource(
            "camera, com.sec.android.app.camera",
            "the camera, com.sec.android.app.camera",
            "camera app, com.sec.android.app.camera",
            "files, com.sec.android.app.myfiles",
            "notes, com.samsung.android.app.notes",
            "browser, com.sec.android.app.sbrowser",
            "music, com.google.android.apps.youtube.music",
            "settings, com.android.settings",
            "Gmail, com.google.android.gm",
            "Google Maps, com.google.android.apps.maps",
            "Link to Windows, com.microsoft.appmanager",
            "Google Chrome, com.android.chrome",
            "Samsung Camera, com.sec.android.app.camera",
            "Samsung Internet, com.sec.android.app.sbrowser",
        )
        fun `natural requests open the matching app`(request: String, expectedPackage: String) {
            handleIntent("open_app", mapOf("app_name" to request))

            assertEquals(expectedPackage, launchedPackage.captured)
        }

        @Test
        fun `Google Play Store opens by its package when labelled Play Store`() {
            handleIntent("open_app", mapOf("app_name" to "Google Play Store"))

            assertEquals("com.android.vending", launchedPackage.captured)
        }

        @Test
        fun `Google Play Store opens when the label already says Google Play Store`() {
            installed(app("com.android.vending", "Google Play Store"))

            handleIntent("open_app", mapOf("app_name" to "Google Play Store"))

            assertEquals("com.android.vending", launchedPackage.captured)
        }

        @Test
        fun `a vendor word does not open an app from another vendor`() {
            installed(app("com.example.maps", "Maps"))

            assertNull(findLaunchIntent("google maps"))
        }

        @Test
        fun `a miss reads the launcher list and each label once`() {
            val camera = app("com.example.cam", "Camera")
            installed(camera)

            handleIntent("open_app", mapOf("app_name" to "the camera app zzz"))

            verify(exactly = 1) { pm.queryIntentActivities(any<Intent>(), any<PackageManager.ResolveInfoFlags>()) }
            verify(exactly = 1) { camera.loadLabel(pm) }
        }

        @Test
        fun `calculator opens the Samsung calculator when only it is installed`() {
            installed(app("com.sec.android.app.popupcalculator", "Calculator"))

            handleIntent("open_app", mapOf("app_name" to "calculator"))

            assertEquals("com.sec.android.app.popupcalculator", launchedPackage.captured)
        }

        @Test
        fun `calculator opens the Google calculator when only it is installed`() {
            installed(app("com.google.android.calculator", "Calculator"))

            handleIntent("open_app", mapOf("app_name" to "calculator"))

            assertEquals("com.google.android.calculator", launchedPackage.captured)
        }

        @Test
        fun `exact label beats a partial label match`() {
            installed(
                app("com.example.campro", "Camera Pro"),
                app("com.android.camera2", "Camera"),
            )

            findLaunchIntent("camera")

            assertEquals("com.android.camera2", launchedPackage.captured)
        }

        @Test
        fun `a package absent from the launcher query is never chosen`() {
            // com.android.camera is installed but not in the launcher query, so it is not in the list at all.
            installed(app("com.example.cam", "Camera Lite"))

            findLaunchIntent("camera")

            assertEquals("com.example.cam", launchedPackage.captured)
        }

        @Test
        fun `equal rank prefers the shorter label`() {
            installed(
                app("com.example.long", "Camera Studio Plus"),
                app("com.example.short", "Camera Go"),
            )

            findLaunchIntent("camera")

            assertEquals("com.example.short", launchedPackage.captured)
        }

        @Test
        fun `an exact full label beats a stripped lookup`() {
            installed(
                app("com.samsung.notes", "Notes"),
                app("com.example.mynotes", "My Notes"),
            )

            handleIntent("open_app", mapOf("app_name" to "My Notes"))

            assertEquals("com.example.mynotes", launchedPackage.captured)
        }

        @Test
        fun `package end with a long key matches, a short key does not`() {
            installed(app("com.sec.android.app.sbrowser", "Samsung Internet"))
            assertNull(findLaunchIntent("net"))
            assertNotNull(findLaunchIntent("browser"))
        }

        @Test
        fun `no match gives Could not find app`() {
            installed()

            val result = handleIntent("open_app", mapOf("app_name" to "Camera"))

            assertEquals(SkillResult.Failure("open_app", "Could not find app: Camera"), result)
            verify(exactly = 0) { context.startActivity(any()) }
        }

        @Test
        fun `empty key after normalising matches nothing`() {
            assertNull(findLaunchIntent("!!!"))
            assertFalse(launchedClass.isCaptured)
        }

        @Test
        fun `preferred package still wins over a label match`() {
            val launchIntent = mockk<Intent>(relaxed = true)
            every { pm.getLaunchIntentForPackage("tv.plex.labs.plexamp") } returns launchIntent

            assertEquals(launchIntent, findLaunchIntent("plexamp", "tv.plex.labs.plexamp"))
            verify(exactly = 0) { pm.queryIntentActivities(any<Intent>(), any<PackageManager.ResolveInfoFlags>()) }
        }
    }
}

/** Year-less date text from the same formatter the app uses, so expectations follow the device locale. */
private fun dayMonth(month: Int, day: Int): String =
    JandalDateTimeFormat.formatDayMonth(java.time.LocalDate.of(2000, month, day), DateTimeDisplaySettings.current())

/** The date-diff reply formats the next occurrence with the weekday and year, so expectations follow the same rule. */
private fun nextDateText(month: Int, day: Int): String {
    val today = java.time.LocalDate.now()
    val thisYear = java.time.LocalDate.of(today.year, month, day)
    val next = if (thisYear.isBefore(today)) thisYear.plusYears(1) else thisYear
    return JandalDateTimeFormat.formatDateWithWeekday(next, DateTimeDisplaySettings.current())
}