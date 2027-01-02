package com.kernel.ai.core.skills.natives

import android.database.sqlite.SQLiteException
import android.app.NotificationManager
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.TelephonyManager
import android.annotation.SuppressLint
import android.util.Log
import android.view.KeyEvent

import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.diagnostics.JandalEvents
import com.kernel.ai.core.inference.diagnostics.IntentRoute
import com.kernel.ai.core.inference.diagnostics.DebugVerboseLog
import com.kernel.ai.core.memory.AliasLookup
import com.kernel.ai.core.memory.ContactAliasRepository
import com.kernel.ai.core.memory.ContactNameFolding
import com.kernel.ai.core.memory.entity.ContactAliasEntity
import com.kernel.ai.core.memory.ImportantDateRepository
import com.kernel.ai.core.memory.clock.AlarmDraft
import com.kernel.ai.core.memory.clock.AlarmRepeatRule
import com.kernel.ai.core.memory.clock.ClockAlarm
import com.kernel.ai.core.memory.clock.WorldClockCatalog
import com.kernel.ai.core.memory.clock.WorldClockResolution
import com.kernel.ai.core.memory.clock.ClockTimer
import com.kernel.ai.core.memory.clock.SchedulingResult
import com.kernel.ai.core.memory.clock.SchedulingWarning
import com.kernel.ai.core.memory.clock.ClockRepository
import com.kernel.ai.core.memory.dao.ListItemDao
import com.kernel.ai.core.memory.dao.ListNameDao
import com.kernel.ai.core.memory.entity.ImportantDateEntity
import com.kernel.ai.core.memory.entity.ListItemEntity
import com.kernel.ai.core.memory.lists.ListsDataChanged
import com.kernel.ai.core.memory.entity.ListNameEntity
import com.kernel.ai.core.memory.repository.ForgetProfileChangedException
import com.kernel.ai.core.memory.repository.ForgetState
import com.kernel.ai.core.memory.repository.ForgetUndoNote
import com.kernel.ai.core.memory.repository.ListMutationRepository
import com.kernel.ai.core.memory.repository.ListMutationBlockedException
import com.kernel.ai.core.memory.dao.NoteDao
import com.kernel.ai.core.memory.entity.NoteEntity
import com.kernel.ai.core.memory.notification.ListNotificationScheduler
import com.kernel.ai.core.memory.repository.MemoryRepository
import com.kernel.ai.core.memory.repository.UserProfileRepository
import com.kernel.ai.core.memory.usecase.NoteSmartTitleUseCase
import com.kernel.ai.core.skills.AddressedEmail
import com.kernel.ai.core.skills.AlarmChange
import com.kernel.ai.core.skills.PlainAllCancel
import com.kernel.ai.core.skills.DAY_CONFLICT_PARAM
import com.kernel.ai.core.skills.DAY_CUE_PARAM
import com.kernel.ai.core.skills.hasEveningCue
import com.kernel.ai.core.skills.joinSplitMeridiem
import com.kernel.ai.core.skills.EmergencyCall
import com.kernel.ai.core.skills.RepeatWords
import com.kernel.ai.core.skills.RequestedDay
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.ForgetWording
import com.kernel.ai.core.skills.StoreListCatalog
import com.kernel.ai.core.skills.ClockQuestion
import com.kernel.ai.core.skills.ClockRefusal
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.slot.PendingSlotRequest
import com.kernel.ai.core.skills.slot.SlotSpec
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_ASKED_AT
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_ASKED_NANOS
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_CONFIRM
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_KEYS
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_LIST
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_OPTIONS
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_SPOKEN
import com.kernel.ai.core.skills.slot.ContactChoiceOption
import com.kernel.ai.core.skills.slot.quietIfLocked
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_NUMBER
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_ID
import com.kernel.ai.core.skills.slot.ContactChoiceResolver
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_REFUSED
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_NAME
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_SLOT
import com.kernel.ai.core.skills.slot.WHICH_REMINDER_CANDIDATES
import com.kernel.ai.core.skills.slot.WHICH_REMINDER_LIST_ID
import com.kernel.ai.core.skills.slot.WHICH_REMINDER_SELECTION
import com.kernel.ai.core.skills.slot.WHICH_REMINDER_SLOT
import org.json.JSONArray
import org.json.JSONObject
import com.kernel.ai.core.skills.ContactLookupRecovery
import com.kernel.ai.core.skills.ImportantDateRecovery
import com.kernel.ai.core.skills.intent.SpokenDayOrdinals
import com.kernel.ai.core.skills.intent.CalendarHour
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.permissions.CapabilityKey
import com.kernel.ai.core.skills.ToolPresentation
import dagger.hilt.android.qualifiers.ApplicationContext
import com.kernel.ai.core.datetime.DateTimeDisplaySettings
import com.kernel.ai.core.datetime.JandalDateTimeFormat
import java.text.Normalizer
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.MonthDay
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import com.kernel.ai.core.inference.diagnostics.IntentOutcome
private const val TAG = "KernelAI"

interface ClockAlertController {
    fun dismissActiveTimerAlerts(): Boolean
}


/**
 * Central dispatcher for all native Android operations triggered via the [run_intent][RunIntentSkill] gateway.
 *
 * Mirrors Google AI Edge Gallery's IntentHandler pattern — a single class mapping
 * [intentName] strings to concrete Android APIs or system Intents.
 *
 * Supported intents:
 *   toggle_flashlight_on    — Camera2 torch on
 *   toggle_flashlight_off   — Camera2 torch off
 *   send_email              — ACTION_SENDTO mailto: URI (params: contact, subject, body)
 *   send_sms                — ACTION_SENDTO SMS composer (params: message)
 *   change_alarm            — Moves an alarm that is on (params: time|day, old_time?, label?); asks when several fit
 *   set_alarm               — App-owned alarm scheduling (params: hours, minutes, label)
 *   set_timer               — App-owned timer scheduling (params: duration_seconds, label)
 *   start_stopwatch         — Start a new app-owned stopwatch
 *   pause_stopwatch         — Pause the active app-owned stopwatch
 *   resume_stopwatch        — Resume the paused app-owned stopwatch
 *   get_time / get_date     — LocalDateTime formatted display
 *   toggle_dnd_on/off       — NotificationManager interruption filter (requests permission if needed)
 *   set_volume              — AudioManager STREAM_MUSIC (params: value, is_percent)
 *   toggle_wifi             — Opens Wi-Fi settings/panel (params: state)
 *   toggle_bluetooth        — Opens Bluetooth settings/panel (params: state)
 *   toggle_airplane_mode    — Opens Airplane mode settings
 *   toggle_hotspot          — Opens wireless settings
 *   play_media              — INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH (params: query, artist?)
 *   play_media_album        — INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH album focus (params: album, artist?)
 *   play_media_playlist     — INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH playlist focus (params: playlist)
 *   pause_media             — AudioManager KEYCODE_MEDIA_PAUSE
 *   stop_media              — AudioManager KEYCODE_MEDIA_STOP
 *   next_track              — AudioManager KEYCODE_MEDIA_NEXT
 *   previous_track          — AudioManager KEYCODE_MEDIA_PREVIOUS
 *   play_podcast            — Browser search for podcast (stub) (params: show)
 *   podcast_skip_forward    — AudioManager KEYCODE_MEDIA_FAST_FORWARD (params: seconds)
 *   podcast_skip_back       — AudioManager KEYCODE_MEDIA_REWIND (params: seconds)
 *   podcast_speed           — DirectReply (app-level support required) (params: rate)
 *   play_plex               — Plex deep link (params: title)
 *   navigate_to             — Google Maps / geo: URI (params: destination)
 *   find_nearby             — geo: URI nearby search (params: query)
 *   make_call               — ACTION_CALL with contact resolution; ACTION_DIAL for an emergency number (params: contact)
 *   add_to_list             — Insert item into list (params: item, list_name) — returns DirectReply
 *   bulk_add_to_list        — Insert multiple items at once (params: items (CSV or JSON array), list_name?) — returns DirectReply
 *   create_list             — Create a named list (params: list_name)
 *   get_list_items          — Retrieve unchecked items from a list (params: list_name?)
 *   remove_from_list        — Remove an item from a list (params: item, list_name?, fallback_list_name?)
 *   add_reminder            — Creates a reminder notification (params: item, day, time)
 *   smart_home_on/off       — Stub pending HA/Google Home (#311/#312) (params: device)
 *   cancel_alarm            — App-owned alarm cancellation (params: label?; all? and count? 2 for "all" and "both" alarms, see cancelAllAlarms)
 *   ask_to_cancel           — Asks whether to cancel the alarm or timer of "I don't need the alarm for 6am" (params: kind, and those of list_alarms or get_timer_remaining); cancels nothing
 *   get_weather             — Opens Google search for weather (params: location?)
 *   get_system_info         — Returns storage and RAM info — returns DirectReply
 *   get_date_diff           — Native date arithmetic: days/weeks until or since a date (params: target_date, from_date?) — returns DirectReply
 *   calculate_arithmetic    — Deterministic arithmetic/calculator evaluator (params: expression) — returns DirectReply
 *   convert_units           — Deterministic unit conversion (params: value, from_unit, to_unit) — returns DirectReply
 *   convert_cooking_measure — Deterministic ingredient-aware cooking conversion (params: amount, from_unit, ingredient, to_unit?) — returns DirectReply
 *   convert_currency        — Latest ECB-backed currency conversion (params: amount, from_currency, to_currency) — returns DirectReply
 *   save_important_date     — Stores a taught recurring personal date (params: label, date) — returns DirectReply
 *   create_calendar_event   — Inserts into the default writable calendar when WRITE_CALENDAR is granted (params: title, date, time?, duration_minutes?, description?, location?) — returns Success, or CapabilityRequired
 *   read_calendar_events    — Reads today/tomorrow/this_week/next_week/upcoming or the next keyword match (params: range?, keyword?) — returns DirectReply
 *   list_important_dates    — Lists taught recurring personal dates — returns DirectReply
 *   remove_important_date   — Deletes a taught recurring personal date (params: label) — returns DirectReply
 *   save_memory             — Saves content to long-term core memory (params: content)
 *   forget_memory           — Finds the saved memory that best matches the phrase and asks for a yes; deletes nothing (params: query)
 *   confirm_forget_memory   — Deletes the memories the last forget_memory question held, after a yes (params: memory_ids; chat only)
 *   undo_forget             — Brings back what the last forget removed, for a short time (params: reply_id, optional; chat only)
 *   set_brightness          — Sets screen brightness (params: value?, direction?, is_percent?)
 */
@Singleton

class NativeIntentHandler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clockRepository: ClockRepository,
    private val clockAlertController: ClockAlertController,
    private val listItemDao: ListItemDao,
    private val listNameDao: ListNameDao,
    private val contactAliasRepository: ContactAliasRepository,
    private val importantDateRepository: ImportantDateRepository,
    private val calendarBirthdayLookup: CalendarBirthdayLookup,
    private val calendarEventStore: CalendarEventStore,
    private val memoryRepository: MemoryRepository,
    private val embeddingEngine: EmbeddingEngine,
    private val cookingConversionService: CookingConversionService,
    private val currencyConversionService: CurrencyConversionService,
    private val userProfileRepository: UserProfileRepository,
    private val noteDao: NoteDao,
    private val noteSmartTitleUseCase: NoteSmartTitleUseCase,
    private val listNotificationScheduler: ListNotificationScheduler,
    /** Clock for "today", "tomorrow" and the past-time check. Injected so tests fix the date and DST is instant-based. */
    private val clock: Clock = Clock.systemDefaultZone(),
    private val listMutations: ListMutationRepository? = null,
    /** #2581 — the memory a forget_memory question is waiting on; confirm_forget_memory deletes it. */
    private val forgetMemoryPending: ForgetMemoryPending = ForgetMemoryPending(),
) {


    /** [sourceMessageIds]: see [com.kernel.ai.core.skills.SkillCall.sourceMessageIds]. Only a saved memory uses them. */
    suspend fun handle(
        intentName: String,
        params: Map<String, String>,
        route: IntentRoute = IntentRoute.OTHER,
        sourceMessageIds: List<String> = emptyList(),
    ): SkillResult {
        val normalizedName = normalizeIntentName(intentName)
        if (normalizedName != intentName) {
            Log.w(TAG, "NativeIntentHandler: normalized intent '${UnknownIntentReplies.loggableName(intentName)}' -> '${UnknownIntentReplies.loggableName(normalizedName)}'")
        }
        Log.d(TAG, "NativeIntentHandler.handle: intent=${UnknownIntentReplies.loggableName(normalizedName)} paramKeys=${UnknownIntentReplies.loggableKeys(params.keys)}")
        if (DebugVerboseLog.active()) Log.d(TAG, "verbose_params: intent=$normalizedName params=$params")
        val result = try {
            when (normalizedName) {
                "toggle_flashlight_on" -> setTorch(true)
                "toggle_flashlight_off" -> setTorch(false)
                "send_email" -> sendEmail(sendParams("send_email", params, route), route)
                "send_sms" -> sendSms(sendParams("send_sms", params, route), route)
                "set_alarm" -> setAlarm(params)
                AlarmChange.INTENT -> alarmMover.move(params)
                "set_timer" -> setTimer(params)
                "cancel_timer" -> if (ClockCancelOffer.isAnswer(params)) runBlocking { clockCancelOffer.cancelTimer(params) } else cancelTimer(params)
                "list_timers" -> runBlocking { clockAnswers.timers(params) }?.takeIf { ClockQuestion.ASK in params } ?: listTimers()
                "list_alarms" -> runBlocking { clockAnswers.alarms(params) }
                "cancel_timer_named" -> cancelTimerNamed(params)
                "get_timer_remaining" -> runBlocking { clockAnswers.timers(params) } ?: getTimerRemaining(params)
                "start_stopwatch" -> startStopwatch()
                "pause_stopwatch" -> pauseStopwatch()
                "resume_stopwatch" -> resumeStopwatch()
                "lap_stopwatch" -> lapStopwatch()
                "reset_stopwatch" -> resetStopwatch()
                "get_stopwatch_status" -> getStopwatchStatus()
                "cancel_alarm" -> if (ClockCancelOffer.isAnswer(params)) runBlocking { clockCancelOffer.cancelAlarm(params) } else cancelAlarm(params)
                ClockRefusal.INTENT -> runBlocking { clockCancelOffer.offer(params) }
                "create_calendar_event" -> createCalendarEvent(params)
                "read_calendar_events" -> {
                    val zone = ZoneId.systemDefault()
                    val now = Instant.now()
                    readCalendarEvents(calendarEventStore, params, now.atZone(zone).toLocalDate(), zone, now)
                }
                "get_battery" -> getBattery()
                "get_time", "get_date" -> getTime(params)
                "toggle_dnd_on" -> setDoNotDisturb(true)
                "toggle_dnd_off" -> setDoNotDisturb(false)
                "set_volume" -> setVolume(params)
                "toggle_wifi" -> openWifiSettings(params["state"] ?: "on")
                "toggle_bluetooth" -> openBluetoothSettings(params["state"] ?: "on")
                "toggle_airplane_mode" -> openAirplaneModeSettings()
                "toggle_hotspot" -> openHotspotSettings()
                "play_media", "play_media_album", "play_media_playlist" -> playMedia(params)
                "play_youtube" -> playYoutube(params)
                "play_spotify" -> playSpotify(params)
                "play_plexamp" -> playPlexamp(params)
                "play_youtube_music" -> playYoutubeMusic(params)
                "play_netflix" -> playNetflix(params)
                "play_plex" -> playPlex(params)
                "play_podcast" -> playPodcast(params)
                "podcast_skip_forward" -> podcastSkip(params, forward = true)
                "podcast_skip_back" -> podcastSkip(params, forward = false)
                "podcast_speed" -> setPodcastSpeed(params)
                "pause_media" -> dispatchMediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
                "stop_media" -> dispatchMediaKey(android.view.KeyEvent.KEYCODE_MEDIA_STOP)
                "next_track" -> dispatchMediaKey(android.view.KeyEvent.KEYCODE_MEDIA_NEXT)
                "previous_track" -> dispatchMediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                "open_app" -> openApp(params)
                "navigate_to" -> navigateTo(params)
                "find_nearby" -> findNearby(params)
                "make_call" -> makeCall(contactChoiceParams(params, route), route)
                "add_to_list" -> addToList(params)
                "bulk_add_to_list" -> bulkAddToList(params)
                "create_list" -> createList(params)
                "get_list_items" -> getListItems(params)
                "remove_from_list" -> removeFromList(params)
                "add_reminder" -> addReminder(withReminderAliases(intentName, params).mapValues { it.value.orEmpty() })
                "smart_home_on", "smart_home_off" -> handleSmartHome()
                "get_weather" -> getWeather(params)
                "get_date_diff" -> getDateDiff(params)
                "calculate_arithmetic" -> calculateArithmetic(params)
                "convert_units" -> convertUnits(params)
                "convert_cooking_measure" -> convertCookingMeasure(params)
                "convert_currency" -> convertCurrency(params)
                "get_system_info" -> getSystemInfo()
                "save_important_date" -> saveImportantDate(params)
                "list_important_dates" -> listImportantDates()
                "remove_important_date" -> removeImportantDate(params)
                "save_memory" -> saveMemory(params, route, sourceMessageIds)
                "forget_memory" -> forgetMemory(params, route, sourceMessageIds)
                "confirm_forget_memory" -> ForgetState.whileForgetting { confirmForgetMemory(params) }
                "undo_forget" -> undoForget(params)
                "create_note" -> createNote(params)
                "list_notes" -> listNotes()
                "set_brightness" -> setBrightness(params)
                else -> {
                    // Never echo user text: log only the sanitized, LLM-chosen name.
                    Log.w(TAG, "NativeIntentHandler: unregistered intent '${UnknownIntentReplies.loggableName(intentName)}'")
                    SkillResult.Failure(
                        skillName = "run_intent",
                        error = UnknownIntentReplies.replyFor(intentName),
                        technicalDetail = "Unknown intent: $intentName",
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ListMutationBlockedException) {
            SkillResult.Failure(normalizedName, e.message ?: "This Nextcloud list is read-only.")
        } catch (e: Exception) {
            Log.e(TAG, "NativeIntentHandler.handle(${UnknownIntentReplies.loggableName(normalizedName)}) failed", e)
            SkillResult.Failure(
                skillName = "run_intent",
                error = GENERIC_INTENT_FAILURE_REPLY,
                technicalDetail = e.message ?: "Unknown error",
            )
        }
        recordIntentOutcome(normalizedName, route, result)
        return result
    }

    // Unexpected failures are logged above with the raw exception; the user hears only this sentence (#2176).
    private val GENERIC_INTENT_FAILURE_REPLY = "Sorry, that didn't work. Please try again."

    /** Outcome only: registered intent names, never params or result text (#1870). */
    private fun recordIntentOutcome(normalizedName: String, route: IntentRoute, result: SkillResult) {
        val name = if (normalizedName in HANDLED_INTENT_NAMES) normalizedName else "unknown_intent"
        val outcome = intentOutcomeOf(result)
        JandalEvents.record("intent", name, "route" to route, "success" to (outcome == IntentOutcome.SUCCESS), "outcome" to outcome)
    }


    /**
     * Normalizes LLM-generated intent names to their canonical form.
     *
     * Small models occasionally omit underscores (e.g. "toggle_flashlightoff" instead of
     * "toggle_flashlight_off"), add spaces, or wrap the name in quotes, backticks or invisible
     * characters (zero-width space, BOM). This function:
     *   1. Lowercases and keeps only `[a-z0-9_]`, dropping everything else
     *   2. Returns immediately on exact match
     *   3. Strips underscores and compares against the same normalization of every
     *      known intent name — handles any underscore insertion or omission
     */
    private fun normalizeIntentName(raw: String): String = normalizeRegisteredIntentName(raw)

    companion object {
        /** #3325: the keys a send's recipient may come under, in the order read. `contact` always wins; for a text, `phone` is read first, as on dev. */
        private val RECIPIENT_ALIAS_KEYS = mapOf(
            "send_email" to listOf("to", "recipient", "email", "to_address"),
            "send_sms" to listOf("phone", "to", "recipient", "number", "phone_number"),
        )

        /** #3325: a send_email body may come as message, then text, when body is blank. */
        private val BODY_ALIAS_KEYS = listOf("message", "text")

        /**
         * #3325: the send's recipient and body, read from the keys a model may use. A value is used only when it is plain text: a
         * blank value or a list or object (as JSON text) is not given. Returns [params] with `contact` (when `contact` is blank)
         * and `body` (send_email, when body is blank) added; nothing is removed or changed otherwise.
         */
        internal fun withSendAliases(intentName: String, params: Map<String, String?>): Map<String, String?> {
            val contact = if (params["contact"].isNullOrBlank()) {
                RECIPIENT_ALIAS_KEYS[intentName]?.firstNotNullOfOrNull { plainAliasValue(params[it]) }
            } else {
                null
            }
            val body = if (intentName == "send_email" && params["body"].isNullOrBlank()) {
                BODY_ALIAS_KEYS.firstNotNullOfOrNull { plainAliasValue(params[it]) }
            } else {
                null
            }
            if (contact == null && body == null) return params
            return params + listOfNotNull(contact?.let { "contact" to it }, body?.let { "body" to it })
        }

        /** #3330: the keys a reminder's task, day and time may come under. Canonical keys win when non-blank. */
        private val REMINDER_ALIAS_KEYS = mapOf(
            "item" to listOf("reminder_content", "title"),
            "day" to listOf("reminder_date", "date"),
            "time" to listOf("reminder_time"),
        )

        /**
         * #3330: the reminder's task, day and time, read from the keys a model may use. Uses the same plain-text check as
         * [withSendAliases] so blank values and JSON lists/objects are ignored. Returns [params] with canonical keys filled
         * only when blank; nothing is removed or changed otherwise.
         */
        internal fun withReminderAliases(intentName: String, params: Map<String, String?>): Map<String, String?> {
            if (intentName != "add_reminder") return params
            val additions = REMINDER_ALIAS_KEYS.mapNotNull { (canonical, aliases) ->
                if (!params[canonical].isNullOrBlank()) null
                else aliases.firstNotNullOfOrNull { plainAliasValue(params[it]) }?.let { canonical to it }
            }
            return if (additions.isEmpty()) params else params + additions
        }

        private fun plainAliasValue(value: String?): String? {
            val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val structured = (text.startsWith("[") || text.startsWith("{")) &&
                runCatching { if (text.startsWith("[")) org.json.JSONArray(text) else org.json.JSONObject(text) }.isSuccess
            return text.takeUnless { structured }
        }

        /** #2689: lowercase filler prefixes the label slot can capture ("called Gate test day"). Case-sensitive on
         * purpose so a capitalised label survives. ICU-compatible: no lookbehind, no JVM-only flags. */
        private val IMPORTANT_DATE_LABEL_FILLER_PREFIX = Regex(
            "^(?:(?:that|which|it)\\s+(?:is|was)\\s+)?(?:called|named|known\\s+as|dubbed)\\s+",
        )

        private val INTENT_ALIASES = mapOf(
            "get_list" to "get_list_items",
        )

        /** Maps a raw intent name to the name [handle] dispatches on. Unrecognised names come back cleaned, not mapped (#2424). */
        internal fun normalizeRegisteredIntentName(raw: String): String {
            val cleaned = raw.lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }
            INTENT_ALIASES[cleaned]?.let { return it }
            if (cleaned in KNOWN_INTENTS) return cleaned
            val stripped = cleaned.replace("_", "")
            return KNOWN_INTENTS.firstOrNull { it.replace("_", "") == stripped } ?: cleaned
        }
        private val INVALID_LIST_NAME_RE = Regex(
            """^\s*(?:it|that|this|them|these|those)\b|^\s*to\s+(?:my|the)\b|\s+to\s+my\b""",
            RegexOption.IGNORE_CASE,
        )

        /** Translates NZ/informal search terms to standard English for Maps queries. */
        private val NZ_SEARCH_TERMS = mapOf(
            "gas station" to "petrol station",
            "gas stations" to "petrol stations",
            "wharepaku" to "toilet",
            "wharepakus" to "toilets",
            "freeway" to "motorway",
            "freeways" to "motorways",
        )

        /** Every name the dispatch `when` handles. Logging gate for #1870; keep in sync with `execute`. */
        internal val HANDLED_INTENT_NAMES = setOf(
            "toggle_flashlight_on", "toggle_flashlight_off", "send_email", "send_sms", "set_alarm", "change_alarm", "set_timer",
            "cancel_timer", "list_timers", "list_alarms", "ask_to_cancel", "cancel_timer_named", "get_timer_remaining", "start_stopwatch",
            "pause_stopwatch", "resume_stopwatch", "lap_stopwatch", "reset_stopwatch", "get_stopwatch_status",
            "cancel_alarm", "create_calendar_event", "get_battery", "get_time", "get_date", "toggle_dnd_on",
            "toggle_dnd_off", "set_volume", "toggle_wifi", "toggle_bluetooth", "toggle_airplane_mode",
            "toggle_hotspot", "play_media", "play_media_album", "play_media_playlist", "play_youtube",
            "play_spotify", "play_plexamp", "play_youtube_music", "play_netflix", "play_plex", "play_podcast",
            "podcast_skip_forward", "podcast_skip_back", "podcast_speed", "pause_media", "stop_media",
            "next_track", "previous_track", "open_app", "navigate_to", "find_nearby", "make_call", "add_to_list",
            "bulk_add_to_list", "create_list", "get_list_items", "remove_from_list", "add_reminder",
            "smart_home_on", "smart_home_off", "get_weather", "get_date_diff", "calculate_arithmetic",
            "convert_units", "convert_cooking_measure", "convert_currency", "get_system_info",
            "save_important_date", "list_important_dates", "remove_important_date", "save_memory", "create_note",
            "list_notes", "set_brightness",
        )
        /** Outcome category for logging. DirectReply is a successful reply (e.g. add_to_list) (#1870). */
        internal fun intentOutcomeOf(result: SkillResult): IntentOutcome = when (result) {
            is SkillResult.Success, is SkillResult.DirectReply -> IntentOutcome.SUCCESS
            is SkillResult.Failure -> IntentOutcome.FAILURE
            is SkillResult.ParseError -> IntentOutcome.PARSE_ERROR
            is SkillResult.UnknownSkill -> IntentOutcome.UNKNOWN_SKILL
            is SkillResult.CapabilityRequired -> IntentOutcome.CAPABILITY_REQUIRED
            else -> IntentOutcome.OTHER
        }

        internal val KNOWN_INTENTS = setOf(
            "forget_memory", "confirm_forget_memory", "undo_forget",
            "toggle_flashlight_on", "toggle_flashlight_off",
            "send_email", "send_sms", "make_call",
            "set_alarm", "change_alarm", "cancel_alarm",
            "set_timer", "cancel_timer", "cancel_timer_named", "list_timers", "list_alarms", "ask_to_cancel", "get_timer_remaining",
            "start_stopwatch", "pause_stopwatch", "resume_stopwatch", "lap_stopwatch", "reset_stopwatch", "get_stopwatch_status",
            "create_calendar_event", "read_calendar_events",
            "get_battery", "get_time", "get_date",
            "toggle_dnd_on", "toggle_dnd_off",
            "set_volume", "set_brightness",
            "toggle_wifi", "toggle_bluetooth", "toggle_airplane_mode", "toggle_hotspot",
            "play_media", "play_media_album", "play_media_playlist",
            "play_youtube", "play_spotify", "play_plexamp", "play_youtube_music",
            "play_netflix", "play_plex", "play_podcast",
            "pause_media", "stop_media", "next_track", "previous_track",
            "podcast_skip_forward", "podcast_skip_back", "podcast_speed",
            "open_app", "navigate_to", "find_nearby",
            "add_to_list", "bulk_add_to_list", "create_list", "get_list_items", "remove_from_list", "add_reminder",
            "smart_home_on", "smart_home_off",
            "get_weather", "get_date_diff", "get_system_info", "calculate_arithmetic", "convert_units", "convert_cooking_measure", "convert_currency",
            "save_important_date", "list_important_dates", "remove_important_date",
            "save_memory",
            "create_note", "list_notes",
        )

        /** Requests that name no app; they match nothing (#3301). */
        private val GENERIC_APP_REQUEST_KEYS = setOf("it", "this", "that", "one", "app", "apps", "up", "me", "link")

        /**
         * Vendor word that may start an app request, mapped to the package prefixes that vendor's apps use. The
         * exact-label retry only accepts a package with one of these prefixes ("Google Maps" → "Maps").
         */
        private val LAUNCH_VENDOR_PACKAGE_PREFIXES = mapOf(
            "google" to listOf("com.google.", "com.android.chrome", "com.android.vending"),
            "samsung" to listOf("com.samsung.", "com.sec."),
        )

        private val GENERIC_MEDIA_QUERY_KEYS = setOf(
            "music",
            "somemusic",
            "songs",
            "asong",
            "some songs".replace(" ", ""),
        )
    }



    private fun setTorch(enabled: Boolean): SkillResult {
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return SkillResult.Failure("run_intent", "No flash unit found on this device.")
        cameraManager.setTorchMode(cameraId, enabled)
        val state = if (enabled) "on" else "off"
        Log.d(TAG, "NativeIntentHandler: torch=$state")
        return SkillResult.Success("Flashlight turned $state.")
    }

    // ── Email ─────────────────────────────────────────────────────────────────

    private suspend fun sendEmail(params: Map<String, String>, route: IntentRoute): SkillResult {
        // Use ACTION_SENDTO with mailto: URI so the system routes directly to an
        // email app instead of showing the generic share sheet (ACTION_SEND behaviour).
        val contact = params["contact"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return SkillResult.modelHint("send_email", "No contact specified")
        // #3325: a subject is optional. The model often sends none, and the user can add one in the composer.
        val subject = params["subject"]?.trim()?.takeIf { it.isNotBlank() }
        val body = params["body"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return SkillResult.modelHint("send_email", "No body specified")
        
        // If the user provided a named contact (not an email address), check READ_CONTACTS permission first.
        if (!looksLikeEmailAddress(contact) &&
                context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.ContactLookup,
                skillName = "send_email",
                contextParams = mapOf("contact" to (params[CONTACT_CHOICE_NAME] ?: contact)),
            )
        }
        
        // Self-references ("me", "my number") never name a contact, so they skip the contacts lookup entirely.
        // A named contact that exists but has no single address (ambiguous, no primary, no email) opens the
        // composer with no recipient, as before #1859, so the user can pick one there. Recovery is only for no match.
        val choiceId = pairedChoiceId(params)
        // Self-references and addresses never reach Contacts here, as before: only a named contact is looked up.
        val emailMatch = when {
            looksLikeEmailAddress(contact) || !isNamedContactLookup(contact) -> null
            choiceId != null -> resolveContactEmailById(choiceId, params[CONTACT_CHOICE_NAME])
                ?: return SkillResult.Failure("send_email", "I can't find that contact's email now. Say the name again.")
            else -> withContext(Dispatchers.IO) { resolveContactEmailMatch(contact) }
        }
        if (choiceId == null && !looksLikeEmailAddress(contact) && emailMatch?.strength != ContactMatchStrength.EXACT) {
            relativeQuestion("send_email", contact, params, route, email = true)?.let { return it }
        }
        // Review r3 H1: a confirmed name that is no contact (an address, a number) never reaches the composer.
        if (choiceId == null && params[CONTACT_CHOICE_CONFIRM] != null && emailMatch?.contactId.isNullOrEmpty()) {
            return SkillResult.Failure("send_email", unboundConfirmMessage(contact, "email", "address"))
        }
        if (choiceId == null && params[CONTACT_CHOICE_CONFIRM] != null && emailMatch != null) {
            return confirmedNameReply("send_email", contact, params, emailMatch.contactId, emailMatch.displayName, null)
        }
        if (choiceId == null && emailMatch?.strength == ContactMatchStrength.CLOSE && emailMatch.contactId.isNotEmpty()) {
            closeMatchRefusal("send_email", contact, route)?.let { return it }
            return contactChoiceQuestionFor("send_email", params, emailMatch.contactId, emailMatch.displayName, null)
        }
        val recipient = when {
            looksLikeEmailAddress(contact) -> contact
            !isNamedContactLookup(contact) -> return SkillResult.Failure(
                skillName = "send_email",
                error = "I can't find an email address for \"$contact\" yet. Give me the address to send to.",
                technicalDetail = "No email address resolved for: $contact",
            )
            else -> emailMatch?.address ?: when {
                nicknameUnconfirmed(contact) -> return SkillResult.Failure(
                    skillName = "send_email",
                    error = "I can't confirm who \"$contact\" is right now, so I won't open an email. Say their full name, or save \"$contact\" again.",
                    technicalDetail = "Saved nickname contact ID not confirmed; no composer opened",
                )
                else -> {
                    nicknameWithoutEmail(contact)?.let { return noDetailResult("send_email", it, "email address", route) }
                    if (!contactMatchExists(contact)) return contactNotFound("send_email", contact, route = route)
                    ""
                }
            }
        }

        val encodedBody = Uri.encode(body)
        // RFC 6068: the address stays as it is, "@" and "+" included. Only a character that would end it in the URI is encoded (#3329).
        val subjectQuery = subject?.let { "subject=${Uri.encode(it)}&" }.orEmpty()
        val mailtoUri = Uri.parse("mailto:${mailtoAddress(recipient)}?$subjectQuery" + "body=$encodedBody")
        val intent = Intent(Intent.ACTION_SENDTO, mailtoUri).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        return try {
            context.startActivity(intent)
            SkillResult.Success(
                // #3329: the user sends it, so the reply never says that it was sent. The model reads these words too.
                if (recipient.isEmpty()) {
                    "Your email to ${params[CONTACT_CHOICE_NAME] ?: contact} is ready, with no address yet. Add one, then press send."
                } else {
                    "Your email to $recipient is ready. Check it, then press send."
                },
            )
        } catch (e: ActivityNotFoundException) {
            SkillResult.Failure(
                "send_email",
                "I can't send email from this device yet. Set up an email app and account, then try again.",
            )
        }
    }

    private fun mailtoAddress(address: String): String =
        address.replace("%", "%25").replace("?", "%3F").replace("&", "%26").replace("#", "%23")

    // ── Close-match question (#2980) ─────────────────────────────────────────

    /** #3325: the send's params with its recipient and body read from the alias keys (see [withSendAliases]). */
    private fun sendParams(intentName: String, params: Map<String, String>, route: IntentRoute): Map<String, String> =
        withSendAliases(intentName, contactChoiceParams(params, route)).mapValues { it.value.orEmpty() }

    /**
     * A model-route call never supplies the choice params: they are only set by this handler's own question. Nor does it set
     * [QuickIntentRouter.DIALLER_ONLY], which is for half-heard calls for help (#3127).
     */
    private fun contactChoiceParams(params: Map<String, String>, route: IntentRoute): Map<String, String> =
        if (route == IntentRoute.LLM_TOOL) params - CONTACT_CHOICE_KEYS - QuickIntentRouter.DIALLER_ONLY else params

    /** The bound contact id, honoured only together with its name (review r1 H6): an id alone never dials. */
    private fun pairedChoiceId(params: Map<String, String>): String? =
        params[CONTACT_CHOICE_ID]?.takeIf { params[CONTACT_CHOICE_NAME] != null }

    /**
     * What a close match gets when it is not asked (review r1 H6). A model call never names a contact, so it gets the
     * plain "couldn't find" reply. Null means the question is asked. A refused name is handled by [confirmedNameReply],
     * because a refused name always rides with the confirm flag (review r3 item 12).
     */
    private fun closeMatchRefusal(skillName: String, said: String, route: IntentRoute): SkillResult.Failure? =
        if (route == IntentRoute.LLM_TOOL) SkillResult.Failure(skillName, "I couldn't find that contact.") else null

    /**
     * Asks "Did you mean X?" for a close match (#2980). The bound contact id and name are kept in the pending params;
     * a yes dials that id. A model-route question names no one, so the model never sees a contact name.
     */
    private fun contactChoiceQuestion(intentName: String, params: Map<String, String>, match: ContactMatch): SkillResult =
        contactChoiceQuestionFor(intentName, params, match.contactId, match.displayName, match.phoneNumber)

    /** Asks "Did you mean X?". The question always says "Did you mean", even for a name the user gave (review r3 H2). */
    private fun contactChoiceQuestionFor(
        intentName: String,
        params: Map<String, String>,
        contactId: String,
        displayName: String,
        number: String?,
    ): SkillResult.SlotQuestion = SkillResult.SlotQuestion(
        PendingSlotRequest(
            intentName = intentName,
            existingParams = params + mapOf(
                CONTACT_CHOICE_ID to contactId,
                CONTACT_CHOICE_NAME to displayName,
                CONTACT_CHOICE_ASKED_AT to LocalDateTime.now().toString(),
                CONTACT_CHOICE_ASKED_NANOS to ContactChoiceResolver.monotonicNanos().toString(),
            ) + (number?.takeIf { it.isNotBlank() }?.let { mapOf(CONTACT_CHOICE_NUMBER to it) }.orEmpty()),
            missingSlot = SlotSpec(name = CONTACT_CHOICE_SLOT, promptTemplate = "Did you mean {$CONTACT_CHOICE_NAME}?"),
        ).quietIfLocked(),
    )

    // ── Close family words (#3054) ───────────────────────────────────────────

    /** A contact that fits a family word. [target] is its phone number, or its email address (blank when none is preferred). */
    private data class Relative(val contactId: String, val name: String, val target: String)

    /** What a family word finds when no single contact has it exactly. */
    private sealed interface RelativeLookup {
        /** Nothing for this step: the caller goes on as before. */
        data object None : RelativeLookup

        data class Ask(val fits: List<Relative>) : RelativeLookup

        /** The one contact that fits has no number (or no email address). */
        data class NoDetail(val name: String) : RelativeLookup
    }

    /**
     * Asks who is meant by a family word ("gran") when only close words are saved ("Granny", "Nana Jones") or several contacts
     * fit (#3054). Null when this step has nothing to ask. The caller comes here only when no exact name was found; a saved
     * nickname always goes first. Nothing is started before the answer, and a model call gets no names.
     */
    private suspend fun relativeQuestion(
        skillName: String,
        said: String,
        params: Map<String, String>,
        route: IntentRoute,
        email: Boolean = false,
    ): SkillResult? {
        val word = ContactLookupRecovery.relationshipWordOf(said) ?: return null
        if (contactAliasRepository.lookup(aliasKey(said)) != AliasLookup.None) return null
        val found = withContext(Dispatchers.IO) { relativesFor(word, said, email) }
        if (found is RelativeLookup.NoDetail) {
            return noDetailResult(skillName, found.name, if (email) "email address" else "phone number", route)
        }
        val all = (found as? RelativeLookup.Ask)?.fits ?: return null
        if (route == IntentRoute.LLM_TOOL) return contactNotFound(skillName, said, route = route)
        val fits = all.filterNot { it.name.equals(params[CONTACT_CHOICE_REFUSED], ignoreCase = true) }
        val asked = params - CONTACT_CHOICE_CONFIRM
        return when (fits.size) {
            0 -> SkillResult.Failure(skillName, "I couldn't find $said.")
            1 -> contactChoiceQuestionFor(skillName, asked, fits[0].contactId, fits[0].name, fits[0].target.takeIf { !email })
            else -> severalContactsQuestion(skillName, asked, word, fits, email)
        }
    }

    /** "I found more than one mum: Mum Jane or Mum Susan. Who do you mean?" The reply picks one (ContactChoiceResolver). */
    private fun severalContactsQuestion(
        skillName: String,
        params: Map<String, String>,
        word: String,
        fits: List<Relative>,
        email: Boolean,
    ): SkillResult.SlotQuestion {
        val options = fits.map { ContactChoiceOption(it.contactId, it.name, relativeLabel(it, fits, email), it.target.takeIf { !email }) }
        val spoken = options.take(CONTACT_CHOICE_SPOKEN).map { it.label } +
            listOfNotNull("someone else".takeIf { options.size > CONTACT_CHOICE_SPOKEN })
        return SkillResult.SlotQuestion(
            PendingSlotRequest(
                intentName = skillName,
                existingParams = params + mapOf(
                    CONTACT_CHOICE_OPTIONS to ContactChoiceOption.toJson(options),
                    CONTACT_CHOICE_LIST to spoken.dropLast(1).joinToString(", ") + " or " + spoken.last(),
                    CONTACT_CHOICE_ASKED_AT to LocalDateTime.now().toString(),
                    CONTACT_CHOICE_ASKED_NANOS to ContactChoiceResolver.monotonicNanos().toString(),
                ),
                missingSlot = SlotSpec(
                    name = CONTACT_CHOICE_SLOT,
                    promptTemplate = "I found more than one $word: {$CONTACT_CHOICE_LIST}. Who do you mean?",
                ),
            ).quietIfLocked(),
        )
    }

    /** The name, with the end of the number (or the address) when another contact has the same name. */
    private fun relativeLabel(one: Relative, all: List<Relative>, email: Boolean): String {
        val namesakes = all.filter { ContactNameFolding.fold(it.name) == ContactNameFolding.fold(one.name) }
        if (namesakes.size == 1 || one.target.isBlank()) return one.name
        if (email) return "${one.name} at ${one.target}"
        // Four digits, so an answer never reads as an emergency number.
        val ending = phoneKey(one.target).takeLast(4)
        val clash = namesakes.count { phoneKey(it.target).endsWith(ending) } > 1
        return if (clash) "${one.name} on ${one.target}" else "${one.name} ending $ending"
    }

    /**
     * The contacts that fit [word], best first. Contacts that have the word itself as an exact match come alone; otherwise
     * every contact with the word or a close one ([ContactLookupRecovery.hasCloseFamilyWord]) is asked about.
     */
    private fun relativesFor(word: String, said: String, email: Boolean): RelativeLookup = try {
        val requestedKey = normalizeScoringKey(said)
        val words = ContactLookupRecovery.closeFamilyWords(word)
        fun scored(name: String): ScoredContactName? = scoreContactNameMatch(requestedKey, name)
            ?: ScoredContactName(0, ContactMatchStrength.CLOSE, wholeName = false)
                .takeIf { ContactLookupRecovery.hasCloseFamilyWord(word, name) }

        val people = if (email) {
            contactCandidates(
                tokens = words,
                column = ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY,
                read = { selection, args -> queryContactEmailCandidates(selection, args) },
                scores = { scored(it.displayName) != null },
            ).groupBy { it.contactId }.map { (id, rows) ->
                Relative(id, rows.first().displayName, selectPreferredEmailCandidate(rows)?.emailAddress.orEmpty())
            }
        } else {
            contactCandidates(
                tokens = words,
                column = ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                read = { selection, args -> queryContactPhoneCandidates(selection, args) },
                scores = { scored(it.displayName) != null },
            ).groupBy { it.contactId }.map { (id, rows) ->
                val phone = rows.sortedWith(preferredPhone).first()
                Relative(id, phone.displayName, phone.phoneNumber)
            }
        }
        val ranked = people.filter { it.contactId.isNotEmpty() }
            .mapNotNull { person -> scored(person.name)?.let { person to it } }
        val exact = ranked.filter { it.second.strength == ContactMatchStrength.EXACT }
        val best = exact.maxByOrNull { it.second.score }?.second
        val withoutIt = withoutDetail(said, best, ranked.map { it.first.name })
        val fits = (if (best == null) ranked else exact.filter { it.second.score == best.score })
            .sortedWith(compareByDescending<Pair<Relative, ScoredContactName>> { it.second.score }.thenBy { it.first.name })
            .map { it.first }
            // One person saved twice, with the same name and number, is one choice.
            .distinctBy { if (it.target.isBlank()) it.contactId else sameNameSpelling(it.name) to phoneOrAddressKey(it.target, email) }
        Log.d(TAG, "Family word lookup: ${fits.size} fit")
        when {
            // "Gran" is saved without a number: that contact is meant, not "Granny".
            withoutIt is WithoutDetail.Meant -> RelativeLookup.None
            fits.isEmpty() -> relativeWithoutDetail(word, words)
            // One exact contact is not this step's to ask about.
            best != null && fits.size == 1 -> RelativeLookup.None
            else -> RelativeLookup.Ask(fits)
        }
    } catch (e: SecurityException) {
        Log.w(TAG, "READ_CONTACTS permission not granted — cannot look for a family word")
        RelativeLookup.None
    } catch (e: Exception) {
        Log.w(TAG, "Family word lookup failed (${e::class.simpleName})")
        RelativeLookup.None
    }

    private fun phoneOrAddressKey(target: String, email: Boolean): String =
        if (email) target.trim().lowercase() else phoneKey(target)

    /** The only contact with a close word, when nobody that fits has a number (or an address). */
    private fun relativeWithoutDetail(word: String, words: List<String>): RelativeLookup {
        val fits: (String) -> Boolean = {
            ContactLookupRecovery.hasWholeWord(word, it) || ContactLookupRecovery.hasCloseFamilyWord(word, it)
        }
        val names = contactCandidates(
            tokens = words,
            column = ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
            read = { selection, args -> queryContactDisplayNames(selection, args) },
            scores = fits,
        ).filter(fits)
        val only = names.singleOrNull()?.takeIf { !ContactLookupRecovery.hasWholeWord(word, it) } ?: return RelativeLookup.None
        return RelativeLookup.NoDetail(only)
    }

    /** Which of a contact's numbers is used: the default one, then a mobile. */
    private val preferredPhone = compareByDescending<ContactPhoneCandidate> { it.isSuperPrimary }
        .thenByDescending { it.isPrimary }
        .thenByDescending { it.phoneType == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE }

    /**
     * A confirmed name that matches no single contact (review r3 H1). A name that matches several contacts says so, and
     * nothing is started; a number or an address says what to say instead.
     */
    private suspend fun unboundConfirmMessage(said: String, verb: String, target: String): String =
        if (said.isNotBlank() && withContext(Dispatchers.IO) { nameWithoutDetail(said, email = target == "address") } != null) {
            "$said has no ${if (target == "address") "email address" else "phone number"} saved."
        } else if (said.isNotBlank() && contactMatchExists(said)) {
            "I found more than one $said. Say which one."
        } else {
            "Say '$verb' and the $target."
        }

    /**
     * A name the user gave in a did-you-mean reply (review r2, rule 4): asked for with the action's own wording, never
     * dialled at once, even on an exact match. A name refused earlier is "couldn't find" (review r1 M2).
     */
    private fun confirmedNameReply(
        skillName: String,
        said: String,
        params: Map<String, String>,
        contactId: String,
        displayName: String,
        number: String?,
    ): SkillResult {
        if (params[CONTACT_CHOICE_REFUSED]?.equals(displayName, ignoreCase = true) == true) {
            return SkillResult.Failure(skillName, "I couldn't find $said.")
        }
        return contactChoiceQuestionFor(skillName, params - CONTACT_CHOICE_CONFIRM, contactId, displayName, number)
    }

    /** The contact a yes names, with the number its question matched (review r3 item 9). */
    internal fun boundContactMatch(contactId: String, expectedName: String?, storedNumber: String?): ContactMatch? =
        resolveContactById(contactId, expectedName)?.let { match ->
            if (storedNumber.isNullOrBlank()) match else match.copy(phoneNumber = storedNumber)
        }

    /**
     * The contact the user confirmed, re-read by id (#2980). Null when it is gone or its name has changed, so a yes
     * never calls someone other than the person the question named.
     */
    private fun resolveContactById(contactId: String, expectedName: String?): ContactMatch? = try {
        val phone = queryContactPhoneCandidates(
            selection = "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
            selectionArgs = arrayOf(contactId),
        )
            .filter { it.phoneNumber.isNotBlank() }
            .sortedWith(
                compareByDescending<ContactPhoneCandidate> { it.isSuperPrimary }
                    .thenByDescending { it.isPrimary }
                    .thenByDescending { it.phoneType == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE },
            )
            .firstOrNull()
        if (phone == null || (expectedName != null && phone.displayName != expectedName)) {
            null
        } else {
            ContactMatch(phone.phoneNumber, phone.displayName, contactId, ContactMatchStrength.EXACT)
        }
    } catch (e: SecurityException) {
        Log.w(TAG, "READ_CONTACTS permission not granted — cannot re-read the confirmed contact", e)
        null
    }

    /**
     * The email for the contact the user confirmed, re-read by id (#2980). Null when gone or renamed. The address is blank when
     * the contact has several and none is preferred, so the composer opens without one, as for an exact name (#3054).
     */
    private fun resolveContactEmailById(contactId: String, expectedName: String?): EmailMatch? = try {
        val emails = queryContactEmailCandidates(
            selection = "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} = ?",
            selectionArgs = arrayOf(contactId),
        )
        val name = emails.firstOrNull()?.displayName
        if (name == null || (expectedName != null && name != expectedName)) {
            null
        } else {
            EmailMatch(selectPreferredEmailCandidate(emails)?.emailAddress.orEmpty(), name, contactId, ContactMatchStrength.EXACT)
        }
    } catch (e: SecurityException) {
        Log.w(TAG, "READ_CONTACTS permission not granted — cannot re-read the confirmed contact's email", e)
        null
    }

    /**
     * True when the contact that now holds [alias]'s stored ID still has the stored display name (#3016), compared with
     * [ContactNameFolding] so accents and capitals don't matter. Read from Contacts by ID, so a contact whose number was
     * removed still counts. Email is the only path that reads a contact by its stored ID. A missing contact, a renamed
     * one, or no READ_CONTACTS all give false.
     */
    private fun aliasIdStillNamed(alias: ContactAliasEntity): Boolean {
        if (context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return try {
            contactNameById(alias.contactId)?.let { ContactNameFolding.fold(it) == ContactNameFolding.fold(alias.displayName) } == true
        } catch (e: SecurityException) {
            Log.w(TAG, "READ_CONTACTS permission not granted — cannot check a saved nickname's contact", e)
            false
        } catch (e: Exception) {
            Log.w(TAG, "Saved nickname contact check failed (${e::class.simpleName}); not using the stored ID")
            false
        }
    }

    /** The display name of the contact with [contactId] in Contacts, or null when there is no such contact (#3016). */
    @SuppressLint("MissingPermission")
    private fun contactNameById(contactId: String): String? =
        context.contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
            "${ContactsContract.Contacts._ID} = ?",
            arrayOf(contactId),
            null,
        )?.use { cursor -> if (cursor.moveToNext()) cursor.getString(0) else null }

    /** How many contacts have [name] as their name, folded, whether or not they have an email or a number (#3016). */
    @SuppressLint("MissingPermission")
    private fun contactsNamedCount(name: String): Int {
        val wanted = ContactNameFolding.fold(name)
        return context.contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
            null,
            null,
            null,
        )?.use { cursor ->
            var count = 0
            while (cursor.moveToNext()) {
                if (cursor.getString(0)?.let { ContactNameFolding.fold(it) } == wanted) count++
            }
            count
        } ?: 0
    }

    /**
     * The email fallback when a saved nickname's stored ID no longer names its person (#3016). Every contact with the
     * stored name is counted first, with or without an email: two or more give null. One namesake is used without a
     * question when its email is found. With no namesake, a similar name is asked about (CLOSE).
     */
    private fun aliasEmailNameFallback(alias: ContactAliasEntity): EmailMatch? {
        val namesakes = try {
            contactsNamedCount(alias.displayName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Counting contacts with a saved nickname's name failed (${e::class.simpleName}); not drafting")
            return null
        }
        if (namesakes > 1) return null
        val byName = (searchContactEmailResult(alias.displayName) as? EmailSearch.Found)?.match ?: return null
        val sameName = ContactNameFolding.fold(byName.displayName) == ContactNameFolding.fold(alias.displayName)
        return when {
            namesakes == 1 && sameName -> byName.copy(strength = ContactMatchStrength.EXACT)
            namesakes == 0 -> byName.copy(strength = ContactMatchStrength.CLOSE)
            else -> null
        }
    }

    /**
     * A saved nickname whose stored ID is not confirmed (#3016). The spoken name is searched first, as it is for any name:
     * one different person is asked about, several give nothing. Only when no contact has the spoken name does the
     * stored name decide.
     */
    private fun staleNicknameEmail(name: String, nickname: ContactAliasEntity): EmailMatch? =
        when (val bySpoken = searchContactEmailResult(name)) {
            is EmailSearch.Found -> bySpoken.match.copy(strength = ContactMatchStrength.CLOSE)
            EmailSearch.Several -> null
            EmailSearch.None, is EmailSearch.NoDetail -> aliasEmailNameFallback(nickname)
        }

    /** True when [contact] is a saved nickname whose stored contact ID is not confirmed now (#3016). */
    private suspend fun nicknameUnconfirmed(contact: String): Boolean {
        val alias = when (val lookup = contactAliasRepository.lookup(contact)) {
            is AliasLookup.Exact -> lookup.entity
            is AliasLookup.Folded -> lookup.entity
            else -> return false
        }
        return withContext(Dispatchers.IO) { !aliasIdStillNamed(alias) }
    }

    // ── SMS ───────────────────────────────────────────────────────────────────

    private suspend fun sendSms(params: Map<String, String>, route: IntentRoute): SkillResult {
        val contact = params["contact"] ?: params["phone"]
        
        // A self term or saved nickname resolves without Contacts; only an unmatched name needs READ_CONTACTS.
        if (contact != null && contact.any { it.isLetter() } && !resolvesWithoutContacts(contact) &&
                context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.ContactLookup,
                skillName = "send_sms",
                contextParams = mapOf("contact" to (params[CONTACT_CHOICE_NAME] ?: contact)),
            )
        }
        
        // A named contact that doesn't resolve gets an in-app recovery result, not a blank composer.
        // A contact that exists but has no single number opens the composer blank, as before #1859.
        // Self-terms may legitimately resolve to null when the own number is unknown.
        val choiceId = pairedChoiceId(params)
        val byChoice = choiceId?.let {
            boundContactMatch(it, params[CONTACT_CHOICE_NAME], params[CONTACT_CHOICE_NUMBER])
                ?: return SkillResult.Failure("send_sms", "I can't find that contact now. Say the name again.")
        }
        val match = byChoice ?: contact?.takeIf { choiceId == null }?.let { withContext(Dispatchers.IO) { resolveContactMatch(it) } }
        if (choiceId == null && contact != null && match?.strength != ContactMatchStrength.EXACT) {
            relativeQuestion("send_sms", contact, params, route)?.let { return it }
        }
        // Review r3 H1: a confirmed name that is no contact (a number, an address) never reaches the composer.
        if (choiceId == null && params[CONTACT_CHOICE_CONFIRM] != null && match?.contactId.isNullOrEmpty()) {
            return SkillResult.Failure("send_sms", unboundConfirmMessage(contact.orEmpty(), "text", "number"))
        }
        if (choiceId == null && params[CONTACT_CHOICE_CONFIRM] != null && match != null) {
            return confirmedNameReply("send_sms", contact.orEmpty(), params, match.contactId, match.displayName, match.phoneNumber)
        }
        if (choiceId == null && match?.strength == ContactMatchStrength.CLOSE && match.contactId.isNotEmpty()) {
            closeMatchRefusal("send_sms", contact.orEmpty(), route)?.let { return it }
            return contactChoiceQuestion("send_sms", params, match)
        }
        val resolved = match?.phoneNumber
        if (contact != null && resolved == null) {
            nicknameWithoutNumber(contact)?.let { return noDetailResult("send_sms", it, "phone number", route) }
        }
        if (contact != null && resolved == null && isNamedContactLookup(contact) && !contactMatchExists(contact)) {
            return contactNotFound("send_sms", contact, route = route)
        }
        val number = resolved ?: contact?.takeIf { it.none { c -> c.isLetter() } }  // keep raw numeric strings
        val smsUri = if (!number.isNullOrBlank()) "smsto:${Uri.encode(number)}" else "smsto:"
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse(smsUri)
            putExtra("sms_body", params["message"] ?: "")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        return try {
            context.startActivity(intent)
            // Say who the draft is for, as a call does. The model gets only the word it sent.
            val shown = byChoice?.displayName
                ?: match?.displayName?.takeIf { it.isNotBlank() && route != IntentRoute.LLM_TOOL }
                ?: contact
            val blank = if (number.isNullOrBlank() && contact != null) " with no number chosen" else ""
            SkillResult.Success("SMS composer opened${shown?.let { " for $it" } ?: ""}$blank.")
        } catch (e: ActivityNotFoundException) {
            SkillResult.Failure("send_sms", "No SMS app available")
        }
    }

    // ── Alarm ─────────────────────────────────────────────────────────────────

    private val alarmMover = AlarmMover(clockRepository, clock, ::setAlarm)
    private val clockAnswers = ClockAnswers(clockRepository, clock, alarmMover)
    private val clockCancelOffer = ClockCancelOffer(clockRepository, clock, clockAnswers, alarmMover)

    private fun setAlarm(params: Map<String, String>): SkillResult {
        // #3322: a weekday that contradicts the date is asked, as for a reminder.
        params[DAY_CONFLICT_PARAM]?.takeIf { it.isNotBlank() }?.let { return SkillResult.DirectReply(it) }
        val timeStr = params["time"]
            ?: return SkillResult.modelHint("run_intent", "No time specified for alarm.")
        val resolvedTime = resolveTime(timeStr)
            ?: return SkillResult.modelHint("run_intent", "Couldn't parse time: $timeStr")

        val label = params["label"]?.takeIf { it.isNotBlank() }
        val day = dayOf(params)
        val resolvedDate = day?.let { resolveDate(it) }
        if (day != null && resolvedDate == null) {
            if (day.any { it.isDigit() }) return unreadableDate(day)
            return SkillResult.modelHint("run_intent", "Couldn't parse day: $day")
        }

        val zone = ZoneId.systemDefault()
        // #3003 review: the handler clock, so a test can put the time at 23:30. Production uses the system clock.
        val now = clock.instant().atZone(zone)
        val targetDate = alarmDateFor(resolvedDate, resolvedTime, now)
        // #3003 review: "20 tonight" at a time already past is refused, not stored for an hour that has gone (the same
        // reply add_reminder gives for "tonight").
        if (params[DAY_CUE_PARAM] == "tonight" && (resolvedDate == null || resolvedDate == now.toLocalDate()) &&
            !now.toLocalDate().atTime(resolvedTime).atZone(zone).toInstant().isAfter(now.toInstant())
        ) {
            return SkillResult.Failure("run_intent", passedTonightMessage(resolvedTime))
        }

        // #3322: a date that has passed is said, and nothing is set.
        if (resolvedDate != null && resolvedDate.isBefore(now.toLocalDate())) {
            return SkillResult.Failure("run_intent", passedDayMessage(resolvedTime, isToday = false))
        }

        val draft = AlarmDraft(
            label = label,
            hour = resolvedTime.hour,
            minute = resolvedTime.minute,
            repeatRule = AlarmRepeatRule.OneOff(targetDate.toEpochDay()),
            timeZoneId = zone.id,
        )

        val result = runBlocking {
            clockRepository.createAlarm(draft)
        }

        return when (result) {
            is SchedulingResult.Success -> {
                val scheduled = result.data
                alarmMover.noteSet(scheduled.id)
                val formattedTime = JandalDateTimeFormat.formatWeekdayDateAtTime(
                    Instant.ofEpochMilli(scheduled.triggerAtMillis).atZone(ZoneId.systemDefault()).toLocalDateTime(),
                    DateTimeDisplaySettings.current(),
                )
                val warningText = result.warnings.mapNotNull { warning ->
                    when (warning) {
                        SchedulingWarning.EXACT_ALARM_UNAVAILABLE ->
                            "Exact-alarm access is off. This event is scheduled inexactly and may ring later; enable Alarms & reminders in Settings for more precise timing."
                        SchedulingWarning.FULL_SCREEN_INTENT_UNAVAILABLE -> null // full-screen access is off; never shown to the model
                        SchedulingWarning.BOOT_RESTORE_LIMITED ->
                            "The alarm may not persist across device restarts."
                    }
                }.joinToString(" ")
                val confirmation = "Alarm set for $formattedTime${if (label != null) " — $label" else ""}." + RepeatWords.alarmNote(params)
                val message = buildString {
                    append(confirmation)
                    if (warningText.isNotEmpty()) append(" $warningText")
                }
                SkillResult.Success(content = message, spokenSummary = confirmation)
            }
            is SchedulingResult.ExactAlarmBlocked ->
                SkillResult.Failure("run_intent", "Exact alarm scheduling is unavailable right now. Please grant exact alarm permission in system settings.")
            is SchedulingResult.NotificationBlocked ->
                SkillResult.Failure("run_intent", "Notifications are disabled. Jandal needs notification access to alert you. You can enable it in Settings.")
            is SchedulingResult.SchedulingFailed -> {
                Log.w(TAG, "alarm not scheduled: ${result.message}")
                SkillResult.Failure("run_intent", "Could not schedule the alarm.")
            }
        }
    }

    private fun setTimer(params: Map<String, String>): SkillResult {
        val seconds = params["duration_seconds"]?.toIntOrNull()
            ?: return SkillResult.modelHint("run_intent", "duration_seconds is required and must be an integer.")
        val durationMs = seconds * 1000L
        val label = params["label"]?.takeIf { it.isNotBlank() }

        val result = runBlocking {
            clockRepository.scheduleTimer(durationMs, label)
        }

        return when (result) {
            is SchedulingResult.Success -> {
                val scheduled = result.data
                val mins = (scheduled.durationMs / 1000) / 60
                val secs = (scheduled.durationMs / 1000) % 60
                val durationStr = when {
                    mins > 0 && secs > 0 -> "$mins min $secs sec"
                    mins > 0 -> "$mins minute${if (mins != 1L) "s" else ""}"
                    else -> "${scheduled.durationMs / 1000} seconds"
                }
                val warningText = result.warnings.mapNotNull { warning ->
                    when (warning) {
                        SchedulingWarning.EXACT_ALARM_UNAVAILABLE ->
                            "Exact-alarm access is off. This timer is scheduled inexactly and may ring later; enable Alarms & reminders in Settings for more precise timing."
                        SchedulingWarning.FULL_SCREEN_INTENT_UNAVAILABLE -> null // full-screen access is off; never shown to the model
                        SchedulingWarning.BOOT_RESTORE_LIMITED ->
                            "The timer may not persist across device restarts."
                    }
                }.joinToString(" ")
                // Two timers in one sentence are told apart by their names (#3379), as alarms are.
                val confirmation = "Timer set for $durationStr${label?.let { " \u2014 $it" }.orEmpty()}."
                val message = buildString {
                    append(confirmation)
                    if (warningText.isNotEmpty()) append(" $warningText")
                }
                SkillResult.Success(content = message, spokenSummary = confirmation)
            }
            is SchedulingResult.ExactAlarmBlocked ->
                SkillResult.Failure("run_intent", "Exact alarm scheduling is unavailable right now. Please grant exact alarm permission.")
            is SchedulingResult.NotificationBlocked ->
                SkillResult.Failure("run_intent", "Notifications are disabled. Jandal needs notification access to alert you.")
            is SchedulingResult.SchedulingFailed -> {
                Log.w(TAG, "timer not scheduled: ${result.message}")
                SkillResult.Failure("run_intent", "Could not schedule the timer.")
            }
        }
    }

    private fun cancelTimer(params: Map<String, String>): SkillResult {
        val timers = runBlocking { clockRepository.getAllTimers() }
        val explicitlyCancellingAll = params["all"]?.equals("true", ignoreCase = true) == true
        val requestedCount = params["count"]?.toIntOrNull()
        if ("count" in params && requestedCount != 2) {
            return timerCountClarification(timers, requestedCount)
        }
        if (requestedCount == 2 && timers.size != 2) {
            return timerCountClarification(timers, requestedCount)
        }
        if (!explicitlyCancellingAll && requestedCount == null && timers.size > 1) {
            return timerClarification(timers)
        }

        val cancelled = when {
            explicitlyCancellingAll || requestedCount == 2 ->
                runBlocking { clockRepository.cancelAllTimers() }
            timers.size == 1 -> {
                runBlocking { clockRepository.cancelTimer(timers.single().id) }
                1
            }
            else -> 0
        }
        val dismissedActiveAlert = clockAlertController.dismissActiveTimerAlerts()
        return when {
            cancelled > 0 && dismissedActiveAlert ->
                SkillResult.Success(
                    "Cancelled $cancelled timer${if (cancelled == 1) "" else "s"} and dismissed the active timer alert.",
                )
            cancelled > 0 ->
                SkillResult.Success("Cancelled $cancelled timer${if (cancelled == 1) "" else "s"}.")
            dismissedActiveAlert -> SkillResult.Success("Dismissed the active timer alert.")
            else -> SkillResult.DirectReply("No timers running.")
        }
    }

    // ── Timer Registry ────────────────────────────────────────────────────────

    private fun listTimers(): SkillResult {
        val timers = runBlocking { clockRepository.getAllTimers() }
        if (timers.isEmpty()) return SkillResult.DirectReply("No timers running.")
        val now = System.currentTimeMillis()
        val lines = timers.mapIndexed { i, t ->
            val label = t.label ?: "Timer ${i + 1}"
            val remMs = (t.startedAtMillis + t.durationMs) - now
            val remaining = if (remMs > 0) formatDuration(remMs / 1000) else "finished"
            "• $label — $remaining remaining"
        }
        return SkillResult.DirectReply(lines.joinToString("\n"))
    }

    private fun cancelTimerNamed(params: Map<String, String>): SkillResult {
        val name = params["name"]?.takeIf { it.isNotBlank() } ?: return cancelTimer(emptyMap())
        val timers = runBlocking { clockRepository.getAllTimers() }
        val durationMs = parseDurationToMs(name)
        val matches = timers.filter { timer ->
            timer.label?.equals(name, ignoreCase = true) == true ||
                (durationMs != null && timer.durationMs == durationMs)
        }
        val normalizedName = name.lowercase(Locale.ROOT)
        val ordinalIndex = when (normalizedName) {
            "first" -> 0
            "second" -> 1
            "third" -> 2
            "fourth" -> 3
            "last" -> timers.lastIndex
            else -> normalizedName
                .removeSuffix("st")
                .removeSuffix("nd")
                .removeSuffix("rd")
                .removeSuffix("th")
                .toIntOrNull()
                ?.minus(1)
        }
        val candidates = when {
            matches.isNotEmpty() -> matches
            ordinalIndex != null && ordinalIndex in timers.indices -> listOf(timers[ordinalIndex])
            else -> emptyList()
        }
        return when (candidates.size) {
            0 -> SkillResult.Failure("cancel_timer_named", "No timer matching '$name' found")
            1 -> {
                runBlocking { clockRepository.cancelTimer(candidates.single().id) }
                SkillResult.Success("Cancelled the $name timer")
            }
            else -> timerClarification(timers, candidates)
        }
    }

    private fun timerClarification(
        timers: List<ClockTimer>,
        choices: List<ClockTimer> = timers,
    ): SkillResult.DirectReply {
        val now = System.currentTimeMillis()
        val choiceDescriptions = choices.map { timer ->
            val position = timerOrdinalPosition(timers.indexOfFirst { it.id == timer.id })
            val label = timer.label?.takeIf { it.isNotBlank() } ?: "Timer"
            val remainingSeconds = ((timer.triggerAtMillis - now).coerceAtLeast(0L)) / 1_000L
            "$position $label — ${formatSpokenDuration(remainingSeconds)} remaining"
        }
        return SkillResult.DirectReply(
            "Which timer should I cancel? Say a complete command, such as \"cancel the second timer\" or \"cancel the Tea timer\". Active timers: ${choiceDescriptions.joinToString("; ")}.",
        )
    }

    private fun timerCountClarification(
        timers: List<ClockTimer>,
        requestedCount: Int?,
    ): SkillResult.DirectReply {
        if (timers.isEmpty()) return SkillResult.DirectReply("No timers running.")

        val countIssue = when (requestedCount) {
            2 -> "I found ${timers.size} active timers, so I didn't cancel any: \"both\" requires exactly two."
            null -> "I couldn't confirm how many timers you meant, so I didn't cancel any."
            else -> "I found ${timers.size} active timers, so I couldn't cancel exactly $requestedCount; I didn't cancel any."
        }
        val nextStep = if (requestedCount == 2) {
            "To cancel two, issue two complete commands, one at a time."
        } else {
            "To choose a timer, use a complete command."
        }
        val chooseOne = timerClarification(timers).content
        return SkillResult.DirectReply("$countIssue $nextStep $chooseOne")
    }

    private fun timerOrdinalPosition(index: Int): String {
        val number = index + 1
        val suffix = if (number % 100 in 11..13) {
            "th"
        } else {
            when (number % 10) {
                1 -> "st"
                2 -> "nd"
                3 -> "rd"
                else -> "th"
            }
        }
        return "$number$suffix."
    }

    private fun getTimerRemaining(params: Map<String, String>): SkillResult {
        val name = params["name"]
        val timers = runBlocking { clockRepository.getAllTimers() }
        if (timers.isEmpty()) return SkillResult.DirectReply("No timers running.")
        val timer = if (name != null) {
            timers.firstOrNull { it.label?.contains(name, ignoreCase = true) == true }
                ?: timers.first()
        } else timers.first()
        val now = System.currentTimeMillis()
        val remMs = (timer.startedAtMillis + timer.durationMs) - now
        return if (remMs > 0) {
            val label = timer.label ?: "Timer"
            SkillResult.DirectReply("$label — ${formatSpokenDuration(remMs / 1000)} remaining")
        } else {
            SkillResult.DirectReply("Timer has finished.")
        }
    }

    // ── Stopwatch ─────────────────────────────────────────────────────────────

    private fun startStopwatch(): SkillResult {
        val existing = currentStopwatch()
        if (existing.status == com.kernel.ai.core.memory.clock.StopwatchStatus.RUNNING) {
            return SkillResult.DirectReply(
                "Stopwatch is already running at ${formatStopwatchElapsed(existing.elapsedMs(SystemClock.elapsedRealtime(), System.currentTimeMillis()))}.",
            )
        }
        runBlocking {
            clockRepository.startStopwatch(
                nowWallClockMillis = System.currentTimeMillis(),
                nowElapsedRealtimeMs = SystemClock.elapsedRealtime(),
            )
        }
        return SkillResult.Success("Started the stopwatch.")
    }

    private fun pauseStopwatch(): SkillResult {
        val existing = currentStopwatch()
        if (existing.status != com.kernel.ai.core.memory.clock.StopwatchStatus.RUNNING) {
            return SkillResult.Failure("pause_stopwatch", "No running stopwatch to pause.")
        }
        val paused = runBlocking {
            clockRepository.pauseStopwatch(
                nowWallClockMillis = System.currentTimeMillis(),
                nowElapsedRealtimeMs = SystemClock.elapsedRealtime(),
            )
        }
        return SkillResult.Success("Paused the stopwatch at ${formatStopwatchElapsed(paused.accumulatedElapsedMs)}.")
    }

    private fun resumeStopwatch(): SkillResult {
        val existing = currentStopwatch()
        if (existing.status != com.kernel.ai.core.memory.clock.StopwatchStatus.PAUSED) {
            return SkillResult.Failure("resume_stopwatch", "No paused stopwatch to resume.")
        }
        runBlocking {
            clockRepository.resumeStopwatch(
                nowWallClockMillis = System.currentTimeMillis(),
                nowElapsedRealtimeMs = SystemClock.elapsedRealtime(),
            )
        }
        return SkillResult.Success("Resumed the stopwatch.")
    }

    private fun lapStopwatch(): SkillResult {
        val existing = currentStopwatch()
        if (existing.status != com.kernel.ai.core.memory.clock.StopwatchStatus.RUNNING) {
            return SkillResult.Failure("lap_stopwatch", "No running stopwatch to record a lap.")
        }
        val lap = runBlocking {
            clockRepository.recordStopwatchLap(
                nowWallClockMillis = System.currentTimeMillis(),
                nowElapsedRealtimeMs = SystemClock.elapsedRealtime(),
            )
        } ?: return SkillResult.Failure("lap_stopwatch", "Could not record a lap.")
        return SkillResult.Success(
            "Recorded lap ${lap.lapNumber} at ${formatStopwatchElapsed(lap.elapsedMs)}. Split ${formatStopwatchElapsed(lap.splitMs)}.",
        )
    }

    private fun resetStopwatch(): SkillResult {
        val existing = currentStopwatch()
        if (existing.status == com.kernel.ai.core.memory.clock.StopwatchStatus.IDLE) {
            return SkillResult.DirectReply("Stopwatch is already cleared.")
        }
        runBlocking { clockRepository.resetStopwatch() }
        return SkillResult.Success("Reset the stopwatch.")
    }

    private fun getStopwatchStatus(): SkillResult {
        val stopwatch = currentStopwatch()
        return when (stopwatch.status) {
            com.kernel.ai.core.memory.clock.StopwatchStatus.IDLE -> SkillResult.DirectReply("No active stopwatch.")
            com.kernel.ai.core.memory.clock.StopwatchStatus.RUNNING -> {
                val elapsed = stopwatch.elapsedMs(SystemClock.elapsedRealtime(), System.currentTimeMillis())
                SkillResult.DirectReply(
                    "Stopwatch running for ${formatStopwatchElapsed(elapsed)}${formatStopwatchLapSuffix(stopwatch.laps.size)}.",
                )
            }
            com.kernel.ai.core.memory.clock.StopwatchStatus.PAUSED -> SkillResult.DirectReply(
                "Stopwatch paused at ${formatStopwatchElapsed(stopwatch.accumulatedElapsedMs)}${formatStopwatchLapSuffix(stopwatch.laps.size)}.",
            )
        }
    }

    private fun currentStopwatch(): com.kernel.ai.core.memory.clock.ClockStopwatch =
        runBlocking { clockRepository.observeStopwatch().first() }

    private fun formatStopwatchLapSuffix(lapCount: Int): String = when (lapCount) {
        0 -> ""
        1 -> " with 1 lap recorded"
        else -> " with $lapCount laps recorded"
    }

    private fun formatStopwatchElapsed(elapsedMs: Long): String {
        val totalSeconds = elapsedMs.coerceAtLeast(0L) / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%02d:%02d".format(minutes, seconds)
        }
    }


    private fun formatDuration(seconds: Long): String {
        val hrs = seconds / 3600
        val mins = (seconds % 3600) / 60
        val secs = seconds % 60
        return when {
            hrs > 0 && mins > 0 -> "${hrs}h ${mins}m"
            hrs > 0 -> "${hrs} hour${if (hrs != 1L) "s" else ""}"
            mins > 0 && secs > 0 -> "${mins}m ${secs}s"
            mins > 0 -> "${mins} minute${if (mins != 1L) "s" else ""}"
            else -> "${secs} seconds"
        }
    }

    private fun formatSpokenDuration(seconds: Long): String {
        val hrs = seconds / 3600
        val mins = (seconds % 3600) / 60
        val secs = seconds % 60
        val parts = buildList {
            if (hrs > 0) add("$hrs hour${if (hrs != 1L) "s" else ""}")
            if (mins > 0) add("$mins minute${if (mins != 1L) "s" else ""}")
            if (secs > 0 || isEmpty()) add("$secs second${if (secs != 1L) "s" else ""}")
        }
        return parts.joinToString(" ")
    }

    private fun parseDurationToMs(text: String): Long? {
        val normalized = text.replace('-', ' ').trim()
        val match = Regex(
            """(\d+)\s*(hours?|hrs?|hr|minutes?|mins?|min|seconds?|secs?|sec)""",
            RegexOption.IGNORE_CASE,
        ).find(normalized) ?: return null
        val amount = match.groupValues[1].toLongOrNull() ?: return null
        return when (match.groupValues[2].lowercase()) {
            "hour", "hours", "hr", "hrs" -> amount * 3_600_000L
            "minute", "minutes", "min", "mins" -> amount * 60_000L
            else -> amount * 1_000L
        }
    }

    // ── Calendar ──────────────────────────────────────────────────────────────

    private fun createCalendarEvent(params: Map<String, String>): SkillResult {
        val title = params["title"]?.takeIf { it.isNotBlank() }
            ?: return SkillResult.modelHint("run_intent", "title is required for create_calendar_event.")
        val dateStr = params["date"]?.takeIf { it.isNotBlank() }
            ?: return SkillResult.modelHint("run_intent", "date is required (YYYY-MM-DD) for create_calendar_event.")
        // "tonight at 3" from the extractor: the hour is asked for, so nothing is inserted (#2510).
        if (params[CalendarSlotExtractor.AMBIGUOUS_TIME_KEY] == "true") {
            return SkillResult.Failure("run_intent", "Is that am or pm? Say the time with am or pm, or in 24-hour form.")
        }
        val (date, timeStr) = resolveCalendarSchedule(
            dateStr = dateStr,
            explicitTimeStr = calendarModelTime(params["time"], params["raw_query"]),
            clock = clock,
        ) ?: return if (isPastCalendarDateReply(dateStr, clock)) {
            SkillResult.Failure("run_intent", "$CALENDAR_DATE_PASSED.")
        } else if (isAmbiguousCalendarTime(dateStr, clock)) {
            SkillResult.Failure("run_intent", "Is that am or pm? Say the time with am or pm, or in 24-hour form.")
        } else {
            SkillResult.modelHint("run_intent", "Could not parse date '$dateStr' — use YYYY-MM-DD or a relative term like 'next wednesday'.")
        }
        val durationMinutes = params["duration_minutes"]?.toIntOrNull() ?: 60
        if (durationMinutes <= 0) {
            return SkillResult.modelHint("run_intent", "duration_minutes must be greater than 0 (received: $durationMinutes).")
        }
        // Reject clearly invalid timed-event durations (> 24 hours for an event with a time)
        if (durationMinutes > 1440) {
            return SkillResult.modelHint("run_intent", "duration_minutes seems too large for a timed event (received: $durationMinutes). Expected at most 1440 (24 hours).")
        }
        val zone = ZoneId.systemDefault()

        val (beginMillis, endMillis) = if (timeStr != null) {
            val time = resolveTime(timeStr)
                ?: return SkillResult.modelHint("run_intent", "Invalid time format '$timeStr' — expected HH:MM (24h).")
            val begin = LocalDateTime.of(date, time).atZone(zone).toInstant().toEpochMilli()
            // A time today that has already gone is refused, like a past date (#2510).
            if (begin < clock.millis()) return SkillResult.Failure("run_intent", "$CALENDAR_TIME_PASSED.")
            val end = begin + durationMinutes * 60_000L
            begin to end
        } else {
            // All-day event: pass midnight-to-midnight in UTC as CalendarContract expects
            val begin = date.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()
            val end = begin + 24 * 60 * 60_000L
            begin to end
        }

        // Invitees cannot be written yet. Refuse rather than insert an event that silently lacks them.
        if (params["attendees"]?.isNotBlank() == true) {
            return SkillResult.Failure(
                "run_intent",
                "I can't invite people to events yet, so I haven't added '$title'. Add it in your calendar app.",
            )
        }
        // Create needs READ too: the default calendar is chosen by querying the calendars table.
        if (!calendarEventStore.hasReadPermission() || !calendarEventStore.hasWritePermission()) {
            return SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.CalendarWrite,
                skillName = "create_calendar_event",
                contextParams = mapOf("title" to title),
            )
        }
        val calendar = calendarEventStore.findDefaultWritableCalendar()
            ?: return SkillResult.Failure("run_intent", "There's no calendar on this phone that I can add events to.")
        val allDay = timeStr == null
        val eventId = calendarEventStore.insertEvent(
            calendarId = calendar.id,
            event = NewCalendarEvent(
                title = title,
                beginMillis = beginMillis,
                endMillis = endMillis,
                allDay = allDay,
                timeZoneId = if (allDay) "UTC" else zone.id,
                description = params["description"]?.takeIf { it.isNotBlank() },
                location = params["location"]?.takeIf { it.isNotBlank() },
            ),
        ) ?: return SkillResult.Failure("run_intent", "I couldn't save '$title' to your calendar.")
        Log.d(TAG, "create_calendar_event: inserted event id=$eventId")
        val confirmation = CalendarEventReplies.formatCreated(
            title = title,
            beginMillis = beginMillis,
            endMillis = endMillis,
            allDay = allDay,
            calendarName = calendar.displayName,
            zone = zone,
        )
        return SkillResult.Success(confirmation)
    }

    // ── Battery ───────────────────────────────────────────────────────────────

    private fun getBattery(): SkillResult {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        val chargingSuffix = if (charging) " and charging" else ""
        // DirectReply: numeric sensor data — LLM rephrasing risks corrupting the percentage value.
        return SkillResult.DirectReply("Battery is at $pct%$chargingSuffix")
    }

    // ── Time / Date ───────────────────────────────────────────────────────────

    private fun formatRelativeDateReply(
        label: String,
        copula: String,
        value: String,
        embedded: Boolean = false,
    ): String =
        when {
            embedded && label.startsWith("In ", ignoreCase = true) ->
                "${label.substring(3)} from now $copula $value"
            embedded -> "${label.lowercase()} $copula $value"
            label.startsWith("In ", ignoreCase = true) ->
                "$label, it $copula $value"
            else -> "$label $copula $value"
        }

    private fun getTime(params: Map<String, String> = emptyMap()): SkillResult {
        val style = DateTimeDisplaySettings.current()
        val relativeDay = params["relative_day"]?.trim()?.lowercase()
        val offsetDays = params["offset_days"]?.trim()?.toLongOrNull()
        val dayOffset = offsetDays ?: when (relativeDay) {
            "tomorrow" -> 1L
            "yesterday" -> -1L
            else -> 0L
        }
        val offsetDayCount = kotlin.math.abs(dayOffset)
        val offsetDayUnit = if (offsetDayCount == 1L) "day" else "days"
        val relativeDayLabel = when {
            offsetDays != null && dayOffset > 0L -> "In $offsetDayCount $offsetDayUnit"
            offsetDays != null && dayOffset < 0L -> "$offsetDayCount $offsetDayUnit ago"
            relativeDay == "tomorrow" -> "Tomorrow"
            relativeDay == "yesterday" -> "Yesterday"
            else -> "Today"
        }
        val relativeDayCopula = when {
            dayOffset < 0L -> "was"
            offsetDays != null && dayOffset > 0L -> "will be"
            else -> "is"
        }
        val location = params["location"]?.trim()?.takeIf { it.isNotBlank() }
        if (location != null) {
            return when (val resolution = WorldClockCatalog.resolve(location)) {
                is WorldClockResolution.Resolved -> {
                    val zonedNow = Instant.ofEpochMilli(System.currentTimeMillis())
                        .atZone(ZoneId.of(resolution.candidate.zoneId))
                    val targetZoned = zonedNow.plusDays(dayOffset)
                    when (params["query_type"]) {
                        "date" -> SkillResult.DirectReply(
                            "In ${resolution.candidate.displayName}, ${formatRelativeDateReply(relativeDayLabel, relativeDayCopula, JandalDateTimeFormat.formatDateWithWeekday(targetZoned.toLocalDate(), style), embedded = true)}",
                        )
                        "day_of_week" -> SkillResult.DirectReply(
                            "In ${resolution.candidate.displayName}, ${formatRelativeDateReply(relativeDayLabel, relativeDayCopula, targetZoned.dayOfWeek.getDisplayName(TextStyle.FULL, style.locale), embedded = true)}",
                        )
                        else -> SkillResult.DirectReply(
                            "In ${resolution.candidate.displayName}, it's ${JandalDateTimeFormat.formatTime(zonedNow.toLocalTime(), style)} on ${JandalDateTimeFormat.formatDateWithWeekday(zonedNow.toLocalDate(), style)}",
                        )
                    }
                }

                is WorldClockResolution.Ambiguous -> SkillResult.Failure(
                    "run_intent",
                    "I found multiple matches for '$location': ${resolution.options.joinToString { it.displayName }}. Try a more specific timezone.",
                )

                WorldClockResolution.Unknown -> SkillResult.Failure(
                    "run_intent",
                    "I couldn't find a timezone for '$location'. Try a city like London or a timezone like Europe/Paris.",
                )
            }
        }

        val now = LocalDateTime.now()
        val targetDateTime = now.plusDays(dayOffset)
        // DirectReply: factual time/date data — LLM wrapping risks corrupting values
        // (e.g. "3:47 PM" → "nearly four o'clock") and adds no value for a simple query.
        return when (params["query_type"]) {
            "time" -> SkillResult.DirectReply(
                "It's ${JandalDateTimeFormat.formatTime(now.toLocalTime(), style)}",
            )
            "date" -> SkillResult.DirectReply(
                formatRelativeDateReply(relativeDayLabel, relativeDayCopula, JandalDateTimeFormat.formatDateWithWeekday(targetDateTime.toLocalDate(), style)),
            )
            "day_of_week" -> SkillResult.DirectReply(
                formatRelativeDateReply(relativeDayLabel, relativeDayCopula, targetDateTime.dayOfWeek.getDisplayName(TextStyle.FULL, style.locale)),
            )
            "year" -> SkillResult.DirectReply("It's ${now.year}")
            "month" -> SkillResult.DirectReply(
                "It's ${now.month.getDisplayName(TextStyle.FULL, style.locale)}",
            )
            "week" -> {
                val week = now.get(WeekFields.ISO.weekOfWeekBasedYear())
                SkillResult.DirectReply("It's week $week of ${now.year}")
            }
            else -> {
                val time = JandalDateTimeFormat.formatTime(now.toLocalTime(), style)
                val date = JandalDateTimeFormat.formatDateWithWeekday(now.toLocalDate(), style)
                SkillResult.DirectReply("It's $time on $date")
            }
        }
    }

    // ── Do Not Disturb ────────────────────────────────────────────────────────

    private fun setDoNotDisturb(enabled: Boolean): SkillResult {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val skillName = if (enabled) "toggle_dnd_on" else "toggle_dnd_off"
        if (!nm.isNotificationPolicyAccessGranted) {
            return SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.DoNotDisturbControl,
                skillName = skillName,
                contextParams = mapOf("enabled" to enabled.toString()),
            )
        }
        fun modeLabel(filter: Int): String = when (filter) {
            NotificationManager.INTERRUPTION_FILTER_NONE -> "total silence"
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "priority only"
            NotificationManager.INTERRUPTION_FILTER_ALARMS -> "alarms only"
            else -> "unknown mode"
        }
        val target = if (enabled) NotificationManager.INTERRUPTION_FILTER_NONE
                     else NotificationManager.INTERRUPTION_FILTER_ALL
        val before = nm.currentInterruptionFilter
        try {
            nm.setInterruptionFilter(target)
        } catch (e: SecurityException) {
            // Access was revoked between the check above and this call.
            return SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.DoNotDisturbControl,
                skillName = skillName,
                contextParams = mapOf("enabled" to enabled.toString()),
            )
        }
        // targetSdk 35+ changes only Jandal's own implicit zen rule. DND set from Quick Settings or by
        // another app is left as it was, so judge the state the system now holds, not the request.
        val after = nm.currentInterruptionFilter
        val detail = "interruptionFilter before=$before after=$after target=$target"
        if (enabled) {
            if (after == NotificationManager.INTERRUPTION_FILTER_NONE) return SkillResult.Success("Do Not Disturb is on")
            if (after == NotificationManager.INTERRUPTION_FILTER_PRIORITY || after == NotificationManager.INTERRUPTION_FILTER_ALARMS) {
                return SkillResult.Success("Do Not Disturb is on (${modeLabel(after)})")
            }
            Log.w(TAG, "NativeIntentHandler: Do Not Disturb on not applied: $detail")
            val error = if (after == before) {
                "Jandal could not turn Do Not Disturb on, so it is unchanged and still off. Open Do Not Disturb settings to change it."
            } else {
                "Jandal could not turn Do Not Disturb on. Open Do Not Disturb settings to change it."
            }
            return SkillResult.Failure(skillName, error, technicalDetail = detail)
        }
        if (after == NotificationManager.INTERRUPTION_FILTER_ALL) return SkillResult.Success("Do Not Disturb is off")
        Log.w(TAG, "NativeIntentHandler: Do Not Disturb off not applied: $detail")
        val error = if (after == before) {
            "Do Not Disturb is still on (${modeLabel(after)}). Jandal can only turn off Do Not Disturb that it turned on itself. Open Do Not Disturb settings to change it."
        } else {
            "Jandal turned off its own Do Not Disturb, but another mode or schedule is still keeping it on (${modeLabel(after)}). Open Do Not Disturb settings to change it."
        }
        return SkillResult.Failure(skillName, error, technicalDetail = detail)
    }

    // ── Volume ────────────────────────────────────────────────────────────────

    private fun setVolume(params: Map<String, String>): SkillResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val currentVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val direction = params["direction"]
        val raw = params["value"]?.toIntOrNull()
        val isPercent = params["is_percent"] == "true"

        val targetVol = when {
            direction == "up" -> (currentVol + (maxVol * 0.15).toInt()).coerceAtMost(maxVol)
            direction == "down" -> (currentVol - (maxVol * 0.15).toInt()).coerceAtLeast(0)
            direction == "max" -> maxVol
            direction == "min" || direction == "mute" -> 0
            raw != null && isPercent -> (raw.coerceIn(0, 100) * maxVol / 100.0).roundToInt()
            raw != null -> ((raw.coerceIn(1, 10) - 1) * maxVol / 9.0).roundToInt()
            else -> return SkillResult.modelHint("set_volume", "No volume value or direction provided")
        }
        am.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, AudioManager.FLAG_SHOW_UI)
        val pct = (targetVol * 100 / maxVol)
        return SkillResult.Success(when {
            direction == "mute" || targetVol == 0 -> "Volume muted"
            direction != null -> "Volume ${if (direction == "up") "increased" else "decreased"} to $pct%"
            else -> "Volume set to $pct%"
        })
    }

    // ── Wi-Fi ─────────────────────────────────────────────────────────────────

    private fun openWifiSettings(state: String): SkillResult {
        val intent = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_WIFI)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        context.startActivity(intent)
        return SkillResult.Success("Opening Wi-Fi settings")
    }

    // ── Bluetooth ─────────────────────────────────────────────────────────────

    private fun openBluetoothSettings(state: String): SkillResult {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
        return SkillResult.Success("Opening Bluetooth settings")
    }

    // ── Airplane Mode ─────────────────────────────────────────────────────────

    private fun openAirplaneModeSettings(): SkillResult {
        val intent = Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
        return SkillResult.Success("Opening Airplane mode settings")
    }

    // ── Hotspot ───────────────────────────────────────────────────────────────

    private fun openHotspotSettings(): SkillResult {
        val intent = Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
        return SkillResult.Success("Opening hotspot settings")
    }

    // ── Media Playback ────────────────────────────────────────────────────────

    private fun playMedia(params: Map<String, String>): SkillResult {
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
            when {
                params.containsKey("album") -> {
                    putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/audio_albums")
                    putExtra(MediaStore.EXTRA_MEDIA_ALBUM, params["album"])
                    params["artist"]?.let { putExtra(MediaStore.EXTRA_MEDIA_ARTIST, it) }
                    // Android's common-intents guide: QUERY is required for album search, for backward compatibility (#2292).
                    putExtra(SearchManager.QUERY, listOfNotNull(params["album"], params["artist"]).joinToString(" "))
                }
                params.containsKey("playlist") -> {
                    putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/playlist")
                    putExtra(MediaStore.EXTRA_MEDIA_PLAYLIST, params["playlist"])
                    putExtra(SearchManager.QUERY, params["playlist"])
                }
                else -> {
                    putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/audio")
                    putExtra(SearchManager.QUERY, params["query"] ?: "")
                    params["artist"]?.let { putExtra(MediaStore.EXTRA_MEDIA_ARTIST, it) }
                }
            }
        }
        return try {
            context.startActivity(intent)
            SkillResult.Success("Playing ${params["query"] ?: params["album"] ?: params["playlist"] ?: "media"}")
        } catch (e: ActivityNotFoundException) {
            SkillResult.Failure("play_media", "No music app found to handle this request")
        }
    }

    // ── Media Transport Controls ──────────────────────────────────────────

    private fun dispatchMediaKey(keyCode: Int): SkillResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val down = KeyEvent(KeyEvent.ACTION_DOWN, keyCode)
        val up   = KeyEvent(KeyEvent.ACTION_UP,   keyCode)
        am.dispatchMediaKeyEvent(down)
        am.dispatchMediaKeyEvent(up)
        val label = when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> "Started playback"
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "Paused"
            KeyEvent.KEYCODE_MEDIA_STOP -> "Stopped"
            KeyEvent.KEYCODE_MEDIA_NEXT -> "Skipped to next track"
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "Previous track"
            else -> "Done"
        }
        return SkillResult.Success(label)
    }

    // ── Plex ──────────────────────────────────────────────────────────────────

    private fun playPlex(params: Map<String, String>): SkillResult {
        val title = params["title"] ?: return SkillResult.modelHint("play_plex", "No title provided")
        return try {
            // plex:// deep links require a server-specific metadataKey we don't have at runtime.
            // Use ACTION_SEARCH with the Plex package as the best available fallback until the
            // full Plex API integration is implemented (see GitHub issue for native playback).
            val intent = Intent(Intent.ACTION_SEARCH).apply {
                `package` = "com.plexapp.android"
                putExtra(SearchManager.QUERY, title)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            SkillResult.Success("Searching Plex for: $title")
        } catch (e: ActivityNotFoundException) {
            SkillResult.Failure("play_plex", "Plex app not installed")
        }
    }

    // ── YouTube ──

    private fun playYoutube(params: Map<String, String>): SkillResult {
        val query = params["query"] ?: return SkillResult.modelHint("play_youtube", "No search query provided")
        return try {
            val intent = Intent(Intent.ACTION_SEARCH).apply {
                `package` = "com.google.android.youtube"
                putExtra(SearchManager.QUERY, query)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            SkillResult.Success("Searching YouTube for: $query")
        } catch (e: ActivityNotFoundException) {
            // Fall back to browser
            val webIntent = Intent(Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(webIntent)
            SkillResult.Success("Opening YouTube in browser for: $query")
        }
    }

    // ── Spotify ──

    private fun playSpotify(params: Map<String, String>): SkillResult {
        val query = params["query"] ?: return SkillResult.modelHint("play_spotify", "No search query provided")
        return try {
            val intent = Intent(Intent.ACTION_VIEW,
                Uri.parse("spotify:search:${Uri.encode(query)}")).apply {
                `package` = "com.spotify.music"
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            SkillResult.Success("Searching Spotify for: $query")
        } catch (e: ActivityNotFoundException) {
            val webIntent = Intent(Intent.ACTION_VIEW,
                Uri.parse("https://open.spotify.com/search/${Uri.encode(query)}")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(webIntent)
            SkillResult.Success("Opening Spotify in browser for: $query")
        }
    }

    // ── Plexamp ──

    private fun playPlexamp(params: Map<String, String>): SkillResult {
        val query = normalizeMediaAppQuery(params["query"])
        val launchIntent = findLaunchIntent(
            appName = "plexamp",
            preferredPackage = "tv.plex.labs.plexamp",
        )
        return if (launchIntent != null) {
            launchIntent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
            context.startActivity(launchIntent)
            if (query != null) {
                SkillResult.Success("Opening Plexamp for: $query")
            } else {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                SkillResult.Success("Opening Plexamp and starting playback")
            }
        } else {
            SkillResult.Failure("play_plexamp", "Plexamp app not installed")
        }
    }

    // ── YouTube Music ──

    private fun playYoutubeMusic(params: Map<String, String>): SkillResult {
        val query = normalizeMediaAppQuery(params["query"])
        if (query == null) {
            val launchIntent = findLaunchIntent(
                appName = "youtube music",
                preferredPackage = "com.google.android.apps.youtube.music",
            )
            return if (launchIntent != null) {
                launchIntent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
                context.startActivity(launchIntent)
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                SkillResult.Success("Opening YouTube Music and starting playback")
            } else {
                SkillResult.Failure("play_youtube_music", "YouTube Music app not installed")
            }
        }
        return try {
            // ACTION_VIEW with a music.youtube.com URL navigates directly to search results
            // in the app, which is a better UX than ACTION_SEARCH (which only opens the search bar).
            val intent = Intent(Intent.ACTION_VIEW,
                Uri.parse("https://music.youtube.com/search?q=${Uri.encode(query)}")).apply {
                `package` = "com.google.android.apps.youtube.music"
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            SkillResult.Success("Searching YouTube Music for: $query")
        } catch (e: ActivityNotFoundException) {
            val webIntent = Intent(Intent.ACTION_VIEW,
                Uri.parse("https://music.youtube.com/search?q=${Uri.encode(query)}")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(webIntent)
            SkillResult.Success("Opening YouTube Music in browser for: $query")
        }
    }

    // ── Netflix ──

    private fun playNetflix(params: Map<String, String>): SkillResult {
        val query = params["query"] ?: return SkillResult.modelHint("play_netflix", "No title provided")
        return try {
            val intent = Intent(Intent.ACTION_SEARCH).apply {
                `package` = "com.netflix.mediaclient"
                putExtra(SearchManager.QUERY, query)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            SkillResult.Success("Searching Netflix for: $query")
        } catch (e: ActivityNotFoundException) {
            val webIntent = Intent(Intent.ACTION_VIEW,
                Uri.parse("https://www.netflix.com/search?q=${Uri.encode(query)}")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(webIntent)
            SkillResult.Success("Opening Netflix in browser for: $query")
        }
    }

    // ── Podcast Controls ──────────────────────────────────────────────────

    private fun playPodcast(params: Map<String, String>): SkillResult {
        val show = params["show"]
        // Try to open a podcast app or fall back to search
        return try {
            val query = if (show != null) "$show podcast" else "podcast"
            val uri = Uri.parse("https://www.google.com/search?q=${Uri.encode(query)}")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            SkillResult.Success("Searching for${if (show != null) " $show" else ""} podcast")
        } catch (e: ActivityNotFoundException) {
            SkillResult.Failure("play_podcast", "No app available to play podcasts")
        }
    }

    private fun podcastSkip(params: Map<String, String>, forward: Boolean): SkillResult {
        val seconds = params["seconds"]?.toIntOrNull() ?: if (forward) 30 else 15
        // Dispatch media key — KEYCODE_MEDIA_FAST_FORWARD / REWIND
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val keyCode = if (forward) KeyEvent.KEYCODE_MEDIA_FAST_FORWARD else KeyEvent.KEYCODE_MEDIA_REWIND
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        val dir = if (forward) "forward" else "back"
        return SkillResult.Success("Skipped $dir ${seconds}s")
    }

    private fun setPodcastSpeed(params: Map<String, String>): SkillResult {
        val rate = params["rate"]?.toFloatOrNull() ?: 1.0f
        // Playback speed requires app-level support — return DirectReply to inform user
        return SkillResult.DirectReply("Playback speed control requires support from the active podcast app. Current request: ${rate}x")
    }

    // ── Open App ──

    private fun openApp(params: Map<String, String>): SkillResult {
        val appName = params["app_name"] ?: return SkillResult.modelHint("open_app", "No app name provided")
        // #3301: read the launcher list and its labels once, then use them for both tries. An exact full label
        // comes first (an app really called "My Notes" must still open); the lookup name (model-written "the "/"my "
        // and " app" removed) comes second.
        val apps = launcherApps()
        val launchApp = matchLaunchApp(apps, appName, exactLabelOnly = true)
            ?: matchLaunchApp(apps, appLookupName(appName), exactLabelOnly = false)
        return if (launchApp != null) {
            val launchIntent = launchIntentFor(launchApp)
            launchIntent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
            context.startActivity(launchIntent)
            SkillResult.Success("Opening $appName")
        } else {
            SkillResult.Failure("open_app", "Could not find app: $appName")
        }
    }

    /**
     * Intent for [appName] for the media callers (#3301). [preferredPackage] is tried first. Otherwise the match
     * ranks over the launcher list (see [matchLaunchApp]).
     */
    private fun findLaunchIntent(appName: String, preferredPackage: String? = null): Intent? {
        val pm = context.packageManager
        preferredPackage?.let { preferred ->
            pm.getLaunchIntentForPackage(preferred)?.let { return it }
        }
        return matchLaunchApp(launcherApps(), appName, exactLabelOnly = false)?.let { launchIntentFor(it) }
    }

    /**
     * The launcher activities, read once per request (#3301). The MAIN/LAUNCHER query in the manifest makes
     * this the app list, so a package outside that query is never a candidate.
     */
    private fun launcherApps(): List<LauncherApp> {
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN)
        launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0))
            .mapIndexedNotNull { index, info ->
                val activity = info.activityInfo ?: return@mapIndexedNotNull null
                val label = info.loadLabel(pm).toString()
                LauncherApp(
                    packageName = activity.packageName,
                    className = activity.name,
                    labelKey = normalizeAppLookupKey(label),
                    labelWords = appNameWords(label),
                    systemIndex = index,
                )
            }
    }

    /**
     * Ranks [apps] for [appName]. Best first: 0 exact label; 1 last package segment equals the key, or (key of 5+
     * characters) the package name ends with it; 2 the request's words are consecutive whole words in the label.
     * Ties: shorter label, then system order. With [exactLabelOnly], only rank 0 counts. Otherwise, if nothing
     * ranks and the request starts with a vendor word ("google", "samsung"), the rest must be an exact label from a
     * package with that vendor's prefix. Generic requests and an empty key match nothing.
     */
    private fun matchLaunchApp(apps: List<LauncherApp>, appName: String, exactLabelOnly: Boolean): LauncherApp? {
        val requestedKey = normalizeAppLookupKey(appName)
        if (requestedKey.isEmpty() || requestedKey in GENERIC_APP_REQUEST_KEYS) return null
        val requestedWords = appNameWords(appName)
        val best = apps
            .mapNotNull { app -> matchRank(app, requestedKey, requestedWords)?.let { app to it } }
            .filter { !exactLabelOnly || it.second == 0 }
            .minWithOrNull(compareBy({ it.second }, { it.first.labelKey.length }, { it.first.systemIndex }))
        if (best != null) return best.first
        if (exactLabelOnly) return null
        return vendorLabelFallback(apps, requestedWords)
    }

    private data class LauncherApp(
        val packageName: String,
        val className: String,
        val labelKey: String,
        val labelWords: List<String>,
        val systemIndex: Int,
    )

    private fun matchRank(app: LauncherApp, requestedKey: String, requestedWords: List<String>): Int? {
        val segment = normalizeAppLookupKey(app.packageName.substringAfterLast('.'))
        val packageKey = normalizeAppLookupKey(app.packageName)
        return when {
            app.labelKey == requestedKey -> 0
            segment == requestedKey || (requestedKey.length >= 5 && packageKey.endsWith(requestedKey)) -> 1
            containsWordSequence(app.labelWords, requestedWords) -> 2
            else -> null
        }
    }

    private fun vendorLabelFallback(apps: List<LauncherApp>, requestedWords: List<String>): LauncherApp? {
        val prefixes = requestedWords.firstOrNull()?.let { LAUNCH_VENDOR_PACKAGE_PREFIXES[it] } ?: return null
        val restKey = normalizeAppLookupKey(requestedWords.drop(1).joinToString(""))
        if (restKey.isEmpty() || restKey in GENERIC_APP_REQUEST_KEYS) return null
        return apps
            .filter { app -> app.labelKey == restKey && prefixes.any { app.packageName.startsWith(it) } }
            .minWithOrNull(compareBy({ it.labelKey.length }, { it.systemIndex }))
    }

    /** Opens the matched component itself, so the label that matched is the app that opens. */
    private fun launchIntentFor(app: LauncherApp): Intent {
        val intent = Intent(Intent.ACTION_MAIN)
        intent.addCategory(Intent.CATEGORY_LAUNCHER)
        intent.setClassName(app.packageName, app.className)
        return intent
    }

    /** Lower-case words of [raw], split on anything that is not a letter or digit. */
    private fun appNameWords(raw: String): List<String> =
        raw.lowercase().split(Regex("[^\\p{L}\\p{Nd}]+")).filter { it.isNotEmpty() }

    private fun containsWordSequence(words: List<String>, sequence: List<String>): Boolean {
        if (sequence.isEmpty() || sequence.size > words.size) return false
        return (0..words.size - sequence.size).any { start ->
            words.subList(start, start + sequence.size) == sequence
        }
    }

    /** Model-written names: "the camera", "my notes", "camera app" look up as "camera", "notes", "camera". */
    private fun appLookupName(raw: String): String =
        raw.trim()
            .replace(Regex("^(?i)(the|my)\\s+"), "")
            .replace(Regex("(?i)\\s+app$"), "")
            .trim()

    private fun normalizeAppLookupKey(raw: String): String {
        return raw.lowercase()
            .replace(Regex("[^a-z0-9]+"), "")
    }

    private fun normalizeMediaAppQuery(raw: String?): String? {
        val query = raw?.trim()?.trimEnd('.', ',', '!', '?')?.takeIf { it.isNotBlank() } ?: return null
        val normalizedKey = normalizeAppLookupKey(query)
        return if (normalizedKey in GENERIC_MEDIA_QUERY_KEYS) null else query
    }

    // ── Navigation ────────────────────────────────────────────────────────────

    private fun navigateTo(params: Map<String, String>): SkillResult {
        val destination = params["destination"]
            ?: return SkillResult.modelHint("navigate_to", "No destination provided")
        return try {
            val navIntent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(destination)}")).apply {
                setPackage("com.google.android.apps.maps")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(navIntent)
            SkillResult.Success("Navigating to $destination")
        } catch (e: ActivityNotFoundException) {
            // Fall back to generic geo intent (works with any maps app)
            val geoIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(destination)}")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(geoIntent)
            SkillResult.Success("Opening maps for $destination")
        }
    }

    // ── Find Nearby ───────────────────────────────────────────────────────────

    private fun findNearby(params: Map<String, String>): SkillResult {
        val rawQuery = params["query"] ?: return SkillResult.modelHint("find_nearby", "No search query provided")
        val query = NZ_SEARCH_TERMS[rawQuery.lowercase()] ?: rawQuery
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(query)}")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            SkillResult.Success("Searching for $query nearby")
        } catch (e: ActivityNotFoundException) {
            SkillResult.Failure("find_nearby", "No maps app available")
        }
    }

    // ── Phone Call ────────────────────────────────────────────────────────────

    private val emergencyDialler = EmergencyDialler(context)

    private suspend fun makeCall(params: Map<String, String>, route: IntentRoute): SkillResult {
        val said = params["contact"] ?: return SkillResult.modelHint("make_call", "No contact specified")
        // #3031: before any permission or contact lookup. Only a contact with the exact name of a service comes first.
        val service = EmergencyCall.serviceIn(said)
        val diallerOnly = params[QuickIntentRouter.DIALLER_ONLY] != null
        val savedService = if (diallerOnly) null else service?.let { contactNamedLikeService(it) }
        if (savedService == null) {
            val number = EmergencyCall.numberIn(said, emergencyDialler::isEmergencyNumber) ?: service?.let { emergencyDialler.localNumber() }
            if (number != null) return emergencyDialler.open(number)
        }
        // #3127: words that may be cut off never go on to a contact or a direct call.
        if (diallerOnly) return SkillResult.Failure("make_call", "I couldn't tell which number to ring. Ring it yourself.")
        val contact = savedService ?: said
        if (isVoicemailTarget(contact)) {
            return openVoicemail(contact)
        }

        // If the input looks like a phone number (digits, +, spaces, dashes), dial it directly.
        val looksLikeNumber = contact.replace(Regex("[\\s\\-().+]"), "").all { it.isDigit() } &&
            contact.replace(Regex("[\\s\\-().+]"), "").isNotEmpty()
        
        // A self term or saved nickname resolves without Contacts; only an unmatched name needs READ_CONTACTS.
        if (!looksLikeNumber && !resolvesWithoutContacts(contact) && context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.ContactLookup,
                skillName = "make_call",
                contextParams = mapOf("contact" to (params[CONTACT_CHOICE_NAME] ?: contact)),
            )
        }
        
        // A yes to "Did you mean ...?" carries the bound contact id: dial that contact, and only if it still has the name (#2980).
        val choiceId = pairedChoiceId(params)
        val match = if (choiceId != null) {
            boundContactMatch(choiceId, params[CONTACT_CHOICE_NAME], params[CONTACT_CHOICE_NUMBER])
                ?: return SkillResult.Failure("make_call", "I can't find that contact now. Say the name again.")
        } else {
            withContext(Dispatchers.IO) { resolveContactMatch(contact) }
        }
        if (choiceId == null && !looksLikeNumber && match?.strength != ContactMatchStrength.EXACT) {
            relativeQuestion("make_call", contact, params, route)?.let { return it }
        }
        // Review r3 H1: a confirmed number ("5", "111") is no contact: it never reaches the dialler.
        if (choiceId == null && params[CONTACT_CHOICE_CONFIRM] != null && match?.contactId.isNullOrEmpty()) {
            return SkillResult.Failure("make_call", unboundConfirmMessage(contact, "call", "number"))
        }
        if (choiceId == null && params[CONTACT_CHOICE_CONFIRM] != null && match != null) {
            return confirmedNameReply("make_call", contact, params, match.contactId, match.displayName, match.phoneNumber)
        }
        if (choiceId == null && !looksLikeNumber && match?.strength == ContactMatchStrength.CLOSE && match.contactId.isNotEmpty()) {
            closeMatchRefusal("make_call", contact, route)?.let { return it }
            return contactChoiceQuestion("make_call", params, match)
        }
        val phoneNumber = match?.phoneNumber
            ?: if (looksLikeNumber) contact
            else return if (isNamedContactLookup(contact)) {
                val unreachable = nicknameWithoutNumber(contact)
                    ?: withContext(Dispatchers.IO) { nameWithoutDetail(contact, email = false) }
                if (unreachable != null) noDetailResult("make_call", unreachable, "phone number", route) else contactNotFound("make_call", contact, callRequested = true, route = route)
            } else {
                SkillResult.Failure(
                    skillName = "make_call",
                    error = "I can't find your own number here yet. Tell me the number to call.",
                    technicalDetail = "Self-reference without own number: $contact",
                )
            }
        // #3031: a contact can be saved with an emergency number.
        EmergencyCall.numberIn(phoneNumber, emergencyDialler::isEmergencyNumber)?.let { return emergencyDialler.open(it) }
        return try {
            // Use ACTION_CALL to auto-dial (hands-free use case — e.g. driving).
            val canCall = context.checkSelfPermission(android.Manifest.permission.CALL_PHONE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!canCall) {
                return SkillResult.CapabilityRequired(
                    capabilityKey = CapabilityKey.HandsFreeCalling,
                    skillName = "make_call",
                    contextParams = mapOf("phoneNumber" to phoneNumber, "contact" to contact),
                )
            }
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(phoneNumber)}")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            // Say the name that was found, not the word the user typed ("Calling Annabel Reid", not "Calling Ann").
            SkillResult.Success("Calling ${match?.displayName?.takeIf { it.isNotBlank() } ?: contact}")
        } catch (e: ActivityNotFoundException) {
            SkillResult.Failure("make_call", "No phone app available")
        }
    }

    /**
     * The name of a saved contact or nickname called exactly [service] ("the police" or "police"), when it has one number to call.
     * Never on a locked phone: the lock gate lets an emergency request through, and only the dialler may follow from that.
     * A nickname that is like the service only without its accents, or a contact that would be asked about, does not count (#2980, #3004).
     * Nor does a contact that is saved more than once: which copy is meant is a doubt, and in doubt the call for help wins, as before #2994.
     */
    private suspend fun contactNamedLikeService(service: String): String? {
        if (LockedActionGate.isLockedNow()) return null
        val names = listOf(service, service.replace(Regex("^(?:the|an|a)\\s+", RegexOption.IGNORE_CASE), "")).distinct()
        val canRead = context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        return withContext(Dispatchers.IO) {
            names.firstOrNull { name ->
                val nickname = contactAliasRepository.lookup(aliasKey(name)) is AliasLookup.Exact
                val saved = nickname || canRead && runCatching {
                    queryContactDisplayNames("${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} = ? COLLATE NOCASE", arrayOf(name)).isNotEmpty()
                }.getOrDefault(false)
                saved && resolveContactMatch(name)?.let { it.strength == ContactMatchStrength.EXACT && !it.severalCopies } == true
            }
        }
    }

    private fun openVoicemail(label: String): SkillResult {
        return try {
            val canCall = context.checkSelfPermission(android.Manifest.permission.CALL_PHONE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!canCall) {
                return SkillResult.CapabilityRequired(
                    capabilityKey = CapabilityKey.HandsFreeCalling,
                    skillName = "make_call",
                    contextParams = mapOf("phoneNumber" to "voicemail", "contact" to label),
                )
            }
            val intent = Intent(Intent.ACTION_CALL, Uri.parse("voicemail:")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            SkillResult.Success("Calling $label")
        } catch (e: ActivityNotFoundException) {
            SkillResult.Failure("make_call", "No phone app available")
        }
    }

    private fun isVoicemailTarget(raw: String): Boolean {
        val normalized = raw.trim().lowercase()
            .replace(Regex("[^a-z0-9]+"), "")
        return normalized == "voicemail"
    }

    private data class ContactPhoneCandidate(
        val contactId: String,
        val displayName: String,
        val phoneNumber: String,
        val isPrimary: Boolean,
        val isSuperPrimary: Boolean,
        val phoneType: Int,
    )

    /** Own-number self references. These may resolve to null without being a missing contact. */
    private val selfContactTerms = setOf("myself", "me", "my number", "my phone", "my cell")

    /**
     * True when [contact] is a self term or a saved nickname, so it resolves from the app's own data
     * (own number or the stored alias row) and needs no READ_CONTACTS. Same normalisation as [resolveContactNumber].
     */
    private suspend fun resolvesWithoutContacts(contact: String): Boolean {
        if (contact.trim().lowercase() in selfContactTerms) return true
        val aliasKey = contact.trim().lowercase().removePrefix("my ").removePrefix("the ").trim()
        return aliasKey.isNotEmpty() && contactAliasRepository.lookup(aliasKey).let {
            it is AliasLookup.Exact || it is AliasLookup.Folded
        }
    }

    private fun isNamedContactLookup(contact: String): Boolean =
        contact.any { it.isLetter() } && contact.trim().lowercase() !in selfContactTerms

    /**
     * True when [name] matches an alias or a contact display name, even one with no phone number or email.
     * Uses the same query shape and scoring as the email lookup, so "exists" means the same thing everywhere.
     * Decides between "no such contact" recovery and an empty composer when no single address is chosen.
     * Runs the contacts query on [Dispatchers.IO].
     */
    private suspend fun contactMatchExists(name: String): Boolean {
        val aliasKey = name.trim().lowercase().removePrefix("my ").removePrefix("the ").trim()
        when (val lookup = contactAliasRepository.lookup(name)) {
            is AliasLookup.Exact, is AliasLookup.Folded -> return true
            is AliasLookup.Ambiguous -> return withContext(Dispatchers.IO) { exactContactCheck(name) == ExactContactCheck.FOUND }
            AliasLookup.None -> Unit
        }
        val requestedKey = normalizeScoringKey(name)
        val requestedTokens = contactSearchTerms(name)
        if (requestedTokens.isEmpty()) return false
        return withContext(Dispatchers.IO) {
            try {
                val names = contactCandidates(
                    tokens = requestedTokens,
                    column = ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                    read = { selection, args -> queryContactDisplayNames(selection, args) },
                    scores = { scoreContactNameMatch(requestedKey, it) != null },
                )
                names.any { scoreContactNameMatch(requestedKey, it) != null }
            } catch (e: SecurityException) {
                Log.w(TAG, "READ_CONTACTS not granted — cannot check contact existence", e)
                false
            } catch (e: Exception) {
                Log.w(TAG, "Contact existence lookup failed", e)
                false
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun queryContactDisplayNames(selection: String, selectionArgs: Array<String>): List<String> =
        context.contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
            selection,
            selectionArgs,
            null,
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) cursor.getString(0)?.let(::add)
            }
        }.orEmpty()

    /** Recovery result for a named contact that could not be resolved. */
    private suspend fun contactNotFound(
        skillName: String,
        contact: String,
        callRequested: Boolean = false,
        route: IntentRoute = IntentRoute.OTHER,
    ): SkillResult.Failure = if (route == IntentRoute.LLM_TOOL) {
        // Review r2 R2-H3: a model call gets no suggested names, and is told not to try the same lookup again.
        SkillResult.Failure(
            skillName,
            "I couldn't find that contact.",
            technicalDetail = "Ask the user for the name. Do not try again.",
        )
    } else {
        ContactLookupRecovery.notFoundResult(
            skillName = skillName,
            query = contact,
            nearMatches = if (ContactLookupRecovery.relationshipWordOf(contact) == null) {
                suggestContactNames(contact)
            } else {
                emptyList()
            },
            callRequested = callRequested,
        )
    }

    /**
     * Sound-alike contact names for [query]. Empty without READ_CONTACTS or when the query fails.
     * Runs the contacts query on [Dispatchers.IO] so callers on the main thread never block on it.
     */
    @SuppressLint("MissingPermission")
    private suspend fun suggestContactNames(query: String): List<String> {
        if (context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }
        return withContext(Dispatchers.IO) {
            try {
                val names = context.contentResolver.query(
                    ContactsContract.Contacts.CONTENT_URI,
                    arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
                    "${ContactsContract.Contacts.HAS_PHONE_NUMBER} = 1",
                    null,
                    null,
                )?.use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) cursor.getString(0)?.let(::add)
                    }
                }.orEmpty()
                ContactLookupRecovery.nearMatches(query, names)
            } catch (e: SecurityException) {
                Log.w(TAG, "Contact name lookup denied", e)
                emptyList()
            }
        }
    }

    /**
     * How sure a name match is (#2980). [EXACT] dials at once: a nickname, the whole name, the same words in another
     * order, or the start of the name before a real space. [CLOSE] asks "Did you mean ...?" first.
     */
    internal enum class ContactMatchStrength { EXACT, CLOSE }

    /** A resolved contact: the number, the name it was found under ("Calling Annabel Reid"), id and strength. */
    internal data class ContactMatch(
        val phoneNumber: String,
        val displayName: String,
        val contactId: String,
        val strength: ContactMatchStrength,
        /** The same name and number are saved in more than one contact. */
        val severalCopies: Boolean = false,
    )

    /** A resolved contact email, with the same strength rule as [ContactMatch]. */
    internal data class EmailMatch(
        val address: String,
        val displayName: String,
        val contactId: String,
        val strength: ContactMatchStrength,
    )

    /**
     * One scored candidate: [score] ranks it against the others, [strength] decides dial or ask. [wholeName]: the request is
     * the whole name, its words in any order.
     */
    private data class ScoredContactName(val score: Int, val strength: ContactMatchStrength, val wholeName: Boolean)

    // ── A contact without a number or an address ──
    // The phone and email tables hold no row for such a contact, so a search there finds the next best name instead.

    /** How a contact without the number or address stands beside the best one that has it. */
    private sealed interface WithoutDetail {
        /** [name] is what was said, so nobody else is meant. */
        data class Meant(val name: String) : WithoutDetail

        /** It fits what was said as well as the one that was found: ask. */
        data object FitsAsWell : WithoutDetail
    }

    /**
     * Looks for a contact that fits [name] at least as well as [best] and is not in [withDetail], the names that have a number
     * (or an address). A second copy of a name in [withDetail] is the same person.
     */
    private fun withoutDetail(name: String, best: ScoredContactName?, withDetail: List<String>): WithoutDetail? {
        val requestedKey = normalizeScoringKey(name)
        val known = withDetail.map(::sameNameSpelling).toSet()
        val (other, scored) = contactCandidates(
            tokens = contactSearchTerms(name),
            column = ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
            read = { selection, args -> queryContactDisplayNames(selection, args) },
            scores = { scoreContactNameMatch(requestedKey, it) != null },
        )
            .filter { sameNameSpelling(it) !in known }
            .mapNotNull { candidate -> scoreContactNameMatch(requestedKey, candidate)?.let { candidate to it } }
            .filter { it.second.strength == ContactMatchStrength.EXACT }
            .maxByOrNull { it.second.score } ?: return null
        val isBetter = best == null || best.strength == ContactMatchStrength.CLOSE || scored.score > best.score
        return when {
            isBetter && scored.wholeName -> WithoutDetail.Meant(other)
            best == null -> null
            // Said exactly as it is spelled: "Tāne" is clear beside "Tane".
            withDetail.any { ContactNameFolding.spelling(it) == ContactNameFolding.spelling(name) } -> null
            isBetter || scored.score == best.score -> WithoutDetail.FitsAsWell
            else -> null
        }
    }

    /** The contact called [name] when it has no number (or no email address) and nobody else is meant. */
    private fun nameWithoutDetail(name: String, email: Boolean): String? =
        if (email) {
            (searchContactEmailResult(name) as? EmailSearch.NoDetail)?.name
        } else {
            (searchContactByName(name) as? ContactSearch.NoDetail)?.name
        }

    /** The person a nickname points at, when the nickname has no number. It never stands for anybody else. */
    private suspend fun nicknameWithoutNumber(said: String): String? =
        pointedAt(said)?.takeIf { it.phoneNumber.isBlank() }?.displayName

    /** The person a nickname points at, when that contact is still the same person and has no email address. */
    private suspend fun nicknameWithoutEmail(said: String): String? {
        val alias = pointedAt(said) ?: return null
        return withContext(Dispatchers.IO) {
            alias.displayName.takeIf { aliasIdStillNamed(alias) && emailsOf(alias)?.isEmpty() == true }
        }
    }

    /** The nickname for [said]. One that is only like it without the accents does not count beside a contact with that name. */
    private suspend fun pointedAt(said: String): ContactAliasEntity? = when (val lookup = contactAliasRepository.lookup(aliasKey(said))) {
        is AliasLookup.Exact -> lookup.entity
        is AliasLookup.Folded ->
            lookup.entity.takeIf { withContext(Dispatchers.IO) { exactContactCheck(said) } == ExactContactCheck.NOT_FOUND }
        else -> null
    }

    /** "Helen Marsh has no email address saved." The model gets no name. */
    private fun noDetailResult(skillName: String, name: String, detail: String, route: IntentRoute): SkillResult.Failure =
        SkillResult.Failure(
            skillName,
            "${if (route == IntentRoute.LLM_TOOL) "That contact" else name} has no $detail saved.",
            technicalDetail = "Contact without the detail: $skillName",
        )

    @SuppressLint("MissingPermission")
    private fun resolveContactNumber(name: String): String? = resolveContactMatch(name)?.phoneNumber

    /** Only the EXACT candidates when there are any: a CLOSE one never outranks an exact name (review r1 L2). */
    private fun <T> List<Pair<T, ScoredContactName>>.preferExact(): List<Pair<T, ScoredContactName>> =
        if (any { it.second.strength == ContactMatchStrength.EXACT }) {
            filter { it.second.strength == ContactMatchStrength.EXACT }
        } else {
            this
        }

    @SuppressLint("MissingPermission")
    private fun resolveContactMatch(name: String): ContactMatch? {
        // 0. Self-referential aliases — resolve to device's own phone number
        val normalised0 = name.trim().lowercase()
        if (normalised0 in selfContactTerms) {
            val ownNumber = try {
                val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                tm?.line1Number?.takeIf { it.isNotBlank() }
            } catch (e: Exception) {
                Log.w(TAG, "Could not retrieve own phone number", e)
                null
            }
            Log.d(TAG, "Self-referential contact resolved to the own number")
            // Own number: not a contact, so it dials at once. Null means the SMS composer opens without a number.
            return ownNumber?.let { ContactMatch(it, name, contactId = "", strength = ContactMatchStrength.EXACT) }
        }

        // 1. Saved nicknames (#2980, #3004). A nickname that matches only after folding is weighed against the contacts.
        when (val lookup = runBlocking { contactAliasRepository.lookup(aliasKey(name)) }) {
            is AliasLookup.Exact -> {
                Log.d(TAG, "Alias resolved to a saved contact")
                // A saved nickname always dials at once (#2980).
                return lookup.entity.nicknameMatch()
            }
            is AliasLookup.Folded -> return resolveAccentOnlyNickname(name, lookup.entity)
            is AliasLookup.Ambiguous -> {
                // Two people share this folded nickname: nobody is picked unless a contact has exactly the spoken name.
                Log.d(TAG, "Nickname is shared by more than one person; not picked")
                return if (exactContactCheck(name) == ExactContactCheck.FOUND) spokenExactMatch(name) else null
            }
            AliasLookup.None -> Unit
        }

        return resolveContactByName(name)
    }

    /** The nickname's own contact, or null when no number is saved with it. */
    private fun ContactAliasEntity.nicknameMatch(strength: ContactMatchStrength = ContactMatchStrength.EXACT): ContactMatch? =
        if (phoneNumber.isBlank()) null else ContactMatch(phoneNumber, displayName, contactId, strength)

    /** Lowercase, trimmed, with the leading "my " or "the " removed: the nickname key the repository looks up. */
    private fun aliasKey(name: String): String =
        name.trim().lowercase().removePrefix("my ").removePrefix("the ").trim()

    private enum class ExactContactCheck { FOUND, NOT_FOUND, UNKNOWN }

    /**
     * #3004 / #3013: a contact whose name is exactly the spoken name, or the spoken name without "my" or "the".
     * Spelling must match after NFC, case, spacing and hyphens; accents still count. Without READ_CONTACTS the
     * answer is NOT_FOUND. Any other failure is UNKNOWN, and then an accent-only nickname is not used.
     */
    private fun exactContactCheck(name: String): ExactContactCheck {
        var result = ExactContactCheck.NOT_FOUND
        for (form in listOf(name.trim(), aliasKey(name)).filter { it.isNotEmpty() }.distinct()) {
            when (exactContactCheckFor(form)) {
                ExactContactCheck.FOUND -> return ExactContactCheck.FOUND
                ExactContactCheck.UNKNOWN -> result = ExactContactCheck.UNKNOWN
                ExactContactCheck.NOT_FOUND -> Unit
            }
        }
        return result
    }

    private fun exactContactCheckFor(form: String): ExactContactCheck {
        val wanted = ContactNameFolding.spelling(form)
        val tokens = tokenizeContactLookupTerms(ContactNameFolding.fold(form))
        if (tokens.isEmpty()) return ExactContactCheck.NOT_FOUND
        return try {
            val names = contactCandidates(
                tokens = tokens,
                column = ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                read = { selection, args -> queryContactDisplayNames(selection, args) },
                scores = { ContactNameFolding.spelling(it) == wanted },
            )
            if (names.any { ContactNameFolding.spelling(it) == wanted }) ExactContactCheck.FOUND else ExactContactCheck.NOT_FOUND
        } catch (e: SecurityException) {
            ExactContactCheck.NOT_FOUND
        } catch (e: Exception) {
            Log.w(TAG, "Exact contact check failed (${e::class.simpleName})")
            ExactContactCheck.UNKNOWN
        }
    }

    /**
     * #3004 / #3013: a nickname that matches only after folding. An exact contact wins. Several contacts found by name
     * pick nobody. A different single person found by name asks first (#2994), and nothing is dialled before the yes.
     * Otherwise the nickname dials.
     */
    private fun resolveAccentOnlyNickname(name: String, nickname: ContactAliasEntity): ContactMatch? =
        when (exactContactCheck(name)) {
            ExactContactCheck.FOUND, ExactContactCheck.UNKNOWN -> spokenExactMatch(name)
            ExactContactCheck.NOT_FOUND -> when (val byName = searchContactByName(name)) {
                is ContactSearch.Found ->
                    if (byName.match.contactId != nickname.contactId) {
                        byName.match.copy(strength = ContactMatchStrength.CLOSE)
                    } else {
                        nickname.nicknameMatch()
                    }
                ContactSearch.None -> nickname.nicknameMatch()
                // The spoken name without its accents is a contact with no number: the nickname is asked about.
                is ContactSearch.NoDetail -> nickname.nicknameMatch(ContactMatchStrength.CLOSE)
                ContactSearch.Several -> null
            }
        }

    /** The contact found by [name] only when its name is spelled the spoken way, with or without "my"/"the" (#3013 M2). */
    private fun spokenExactMatch(name: String): ContactMatch? =
        (searchContactByName(name) as? ContactSearch.Found)?.match?.takeIf { sameSpokenSpelling(it.displayName, name) }

    private fun sameSpokenSpelling(displayName: String, name: String): Boolean {
        val spelled = ContactNameFolding.spelling(displayName)
        return spelled == ContactNameFolding.spelling(name.trim()) || spelled == ContactNameFolding.spelling(aliasKey(name))
    }

    /** #3004: the contact lookup for [name] alone: the step after the nickname check. */
    private fun searchContactByName(name: String): ContactSearch {
        val requestedKey = normalizeScoringKey(name)
        val requestedTokens = contactSearchTerms(name)

        // 2. ContactsContract search — tokenize the request so direct contact names still
        // resolve even when spacing/punctuation differ, and only auto-select when the best
        // match points to a single contact.
        return try {
            val matches = contactCandidates(
                tokens = requestedTokens,
                column = ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                read = { selection, args -> queryContactPhoneCandidates(selection = selection, selectionArgs = args) },
                scores = { scoreContactPhoneCandidate(requestedKey = requestedKey, candidate = it) != null },
            )
            val rankedMatches = matches
                .distinctBy { "${it.contactId}:${it.phoneNumber}" }
                .mapNotNull { candidate ->
                    scoreContactPhoneCandidate(
                        requestedKey = requestedKey,
                        candidate = candidate,
                    )?.let { scored -> candidate to scored }
                }
            val noNumber = withoutDetail(
                name = name,
                best = rankedMatches.preferExact().maxByOrNull { it.second.score }?.second,
                withDetail = rankedMatches.map { it.first.displayName },
            )
            when {
                noNumber is WithoutDetail.Meant -> {
                    Log.d(TAG, "Contact found without a number")
                    ContactSearch.NoDetail(noNumber.name)
                }
                rankedMatches.isEmpty() -> {
                    Log.d(TAG, "Contact not found")
                    ContactSearch.None
                }
                else -> {
                    val preferred = rankedMatches.preferExact()
                    val bestScore = preferred.maxOf { it.second.score }
                    val topMatches = preferred.filter { it.second.score == bestScore }
                    val topContactIds = topMatches
                        .map { it.first.contactId }
                        .toSet()
                    // Review r7 H1: tied rows are one person only when they share a spelling and a number. Otherwise they are
                    // two people, and no number is picked: null, as before.
                    val onePerson = topMatches.map { sameNameSpelling(it.first.displayName) }.distinct().size == 1 &&
                        topMatches.map { phoneKey(it.first.phoneNumber) }.distinct().size == 1
                    if (topContactIds.size != 1 && !onePerson) {
                        Log.d(TAG, "Multiple contacts match at top score — not pre-populating")
                        ContactSearch.Several
                    } else {
                        val selected = topMatches
                            .map { it.first }
                            .sortedWith(
                                compareByDescending<ContactPhoneCandidate> { it.isSuperPrimary }
                                    .thenByDescending { it.isPrimary }
                                    .thenByDescending {
                                        it.phoneType == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                                    }
                            )
                            .first()
                        Log.d(TAG, "Contact resolved: 1 match")
                        ContactSearch.Found(ContactMatch(
                            phoneNumber = selected.phoneNumber,
                            displayName = selected.displayName,
                            contactId = selected.contactId,
                            strength = if (noNumber != null || hasAccentOnlyTwin(selected.displayName, name)) {
                                ContactMatchStrength.CLOSE
                            } else {
                                topMatches.first().second.strength
                            },
                            severalCopies = topContactIds.size != 1,
                        ))
                    }
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "READ_CONTACTS permission not granted — cannot resolve contact", e)
            ContactSearch.None
        } catch (e: Exception) {
            Log.w(TAG, "Contact lookup failed", e)
            ContactSearch.None
        }
    }

    /** What a search by name found (#3013): several is kept apart from none, so a nickname never stands in for it. */
    private sealed interface ContactSearch {
        data class Found(val match: ContactMatch) : ContactSearch
        data object None : ContactSearch

        /** The contact called [name] has no number. */
        data class NoDetail(val name: String) : ContactSearch
        data object Several : ContactSearch
    }

    /** The email counterpart of [ContactSearch] (#3013). */
    private sealed interface EmailSearch {
        data class Found(val match: EmailMatch) : EmailSearch
        data object None : EmailSearch

        /** The contact called [name] has no email address. */
        data class NoDetail(val name: String) : EmailSearch
        data object Several : EmailSearch
    }

    /** Plain contact lookup: a match, or null for none and for several alike (#3013 keeps them apart only in nickname branches). */
    private fun resolveContactByName(name: String): ContactMatch? = (searchContactByName(name) as? ContactSearch.Found)?.match

    /**
     * Candidates for [tokens] from the contacts provider (#2980 review r6 H1, L1). The AND query narrows the search,
     * and the OR query runs when no AND row scores, so a loose AND hit never hides a close name. A provider that rejects
     * GLOB gets one retry with LIKE; the name is not logged.
     */
    private fun <T> contactCandidates(
        tokens: List<String>,
        column: String,
        read: (String, Array<String>) -> List<T>,
        scores: (T) -> Boolean,
    ): List<T> {
        if (tokens.isEmpty()) return emptyList()
        return try {
            candidatesWithOperator("GLOB", tokens, column, read, scores)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Contact GLOB query rejected (${e.javaClass.simpleName}); retrying with LIKE")
            candidatesWithOperator("LIKE", tokens, column, read, scores)
        } catch (e: SQLiteException) {
            Log.w(TAG, "Contact GLOB query failed (${e.javaClass.simpleName}); retrying with LIKE")
            candidatesWithOperator("LIKE", tokens, column, read, scores)
        }
    }

    private fun <T> candidatesWithOperator(
        operator: String,
        tokens: List<String>,
        column: String,
        read: (String, Array<String>) -> List<T>,
        scores: (T) -> Boolean,
    ): List<T> {
        val args = tokens.map { if (operator == "GLOB") ContactNameGlob.pattern(it) else "%$it%" }.toTypedArray()
        val and = read(tokens.joinToString(" AND ") { "$column $operator ?" }, args)
        if (tokens.size <= 1 || and.any(scores)) return and
        return read(tokens.joinToString(" OR ") { "$column $operator ?" }, args)
    }

    /**
     * Review r6 M1a: another contact has the same folded spelling as [chosen] but a different one (an accent-only twin),
     * searched with the tokens of [chosen]. A request "Marama" for "Mārama Hill" searches "Mārama Hill" too. Copies
     * that differ only in Unicode form, case or spacing are one person (L5), so they are not twins.
     */
    private fun hasAccentOnlyTwin(chosen: String, name: String): Boolean {
        if (chosen.equals(name, ignoreCase = true)) return false
        val chosenKey = normalizeScoringKey(chosen)
        val chosenSpelling = sameNameSpelling(chosen)
        val names = contactCandidates(
            tokens = tokenizeContactLookupTerms(chosen),
            column = ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
            read = { selection, args -> queryContactDisplayNames(selection, args) },
            scores = { normalizeScoringKey(it) == chosenKey },
        )
        return names.any { normalizeScoringKey(it) == chosenKey && sameNameSpelling(it) != chosenSpelling }
    }

    /** Review r7 H1: a phone number without spaces and punctuation. A country code makes a different number. */
    private fun phoneKey(number: String): String = number.filter { it.isDigit() || it == '+' }

    /** Review r6 L5: the spelling two copies of one person's name share: Unicode form, case and spacing ignored. */
    private fun sameNameSpelling(name: String): String = java.text.Normalizer
        .normalize(name, java.text.Normalizer.Form.NFC)
        .lowercase()
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
        .joinToString(" ")

    private fun queryContactPhoneCandidates(
        selection: String,
        selectionArgs: Array<String>,
    ): List<ContactPhoneCandidate> {
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.IS_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.TYPE,
        )
        return context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
            val matches = mutableListOf<ContactPhoneCandidate>()
            while (cursor.moveToNext()) {
                val phoneNumber = cursor.getString(
                    cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                )
                if (phoneNumber.isNullOrBlank()) continue
                matches += ContactPhoneCandidate(
                    contactId = cursor.getString(
                        cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                    ) ?: "",
                    displayName = cursor.getString(
                        cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    ) ?: "",
                    phoneNumber = phoneNumber,
                    isPrimary = cursor.getInt(
                        cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.IS_PRIMARY)
                    ) == 1,
                    isSuperPrimary = cursor.getInt(
                        cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY)
                    ) == 1,
                    phoneType = cursor.getInt(
                        cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.TYPE)
                    ),
                )
            }
            matches
        }.orEmpty()
    }

    /**
     * Words of letters and digits, of any script. A letter is never dropped: "Søren" and "Særen" are two names. Letters like
     * the okina, and emoji variation signs, separate words as punctuation does.
     */
    private fun normalizeContactLookupKey(raw: String): String {
        return raw.lowercase()
            .replace(NOT_IN_A_NAME_WORD, " ")
            .trim()
    }

    /** Search terms, folded as the scorer folds them ([ContactNameGlob] finds the accented forms). NFC, as names are stored. */
    private fun tokenizeContactLookupTerms(raw: String): List<String> {
        return java.text.Normalizer.normalize(normalizeScoringKey(raw), java.text.Normalizer.Form.NFC)
            .split(" ")
            .filter { it.isNotBlank() }
            .ifEmpty { listOf(raw.trim()) }
    }

    /**
     * Prefilter terms for contacts before scoring. A relationship word (#3048) is searched as the whole word;
     * the GLOB in [contactCandidates] ignores accents, so "Grān" and "Āunt" still reach [scoreContactNameMatch],
     * which then applies the whole-word rule. Every name lookup (calls, texts, emails) builds its terms here.
     */
    private fun contactSearchTerms(raw: String): List<String> {
        ContactLookupRecovery.relationshipWordOf(raw)?.let { word -> return listOf(word) }
        return tokenizeContactLookupTerms(raw)
    }

    private fun scoreContactPhoneCandidate(
        requestedKey: String,
        candidate: ContactPhoneCandidate,
    ): ScoredContactName? = scoreContactNameMatch(requestedKey, candidate.displayName)

    private fun scoreFuzzyContactTokens(
        requestedTokens: List<String>,
        candidateTokens: List<String>,
    ): Int? {
        if (requestedTokens.isEmpty() || candidateTokens.isEmpty()) return null
        val unusedCandidateIndexes = candidateTokens.indices.toMutableSet()
        var exactMatches = 0
        var fuzzyMatches = 0
        var totalScore = 0

        for (requestedToken in requestedTokens) {
            val exactIndex = unusedCandidateIndexes.firstOrNull { candidateTokens[it] == requestedToken }
            if (exactIndex != null) {
                unusedCandidateIndexes.remove(exactIndex)
                exactMatches += 1
                totalScore += 80
                continue
            }

            val fuzzyMatch = unusedCandidateIndexes
                .mapNotNull { index ->
                    scoreSimilarContactToken(requestedToken, candidateTokens[index])?.let { score ->
                        index to score
                    }
                }
                .maxByOrNull { it.second }
                ?: return null

            unusedCandidateIndexes.remove(fuzzyMatch.first)
            fuzzyMatches += 1
            totalScore += fuzzyMatch.second
        }

        if (fuzzyMatches == 0) return null
        if (requestedTokens.size > 1 && exactMatches == 0) return null
        return 180 + totalScore
    }

    private fun scoreSimilarContactToken(requestedToken: String, candidateToken: String): Int? {
        if (requestedToken.length < 4 || candidateToken.length < 4) return null
        // #2975: a part found inside a longer word is a fragment, not a misheard word ("umbing" in "plumbing").
        if (candidateToken.length > requestedToken.length && candidateToken.contains(requestedToken)) return null
        val normalizedRequested = normalizePhoneticContactToken(requestedToken)
        val normalizedCandidate = normalizePhoneticContactToken(candidateToken)
        val maxLength = maxOf(normalizedRequested.length, normalizedCandidate.length)
        if (maxLength == 0 || kotlin.math.abs(normalizedRequested.length - normalizedCandidate.length) > 2) {
            return null
        }
        val distance = levenshteinDistance(normalizedRequested, normalizedCandidate)
        return when {
            distance == 0 -> 74
            distance == 1 -> 68
            distance == 2 && maxLength >= 6 -> 56
            else -> null
        }
    }

    private fun normalizePhoneticContactToken(raw: String): String {
        return raw.lowercase()
            .replace("ph", "f")
            .replace("ck", "k")
            .replace("qu", "kw")
            .replace('q', 'k')
            .replace('x', 's')
            .replace('z', 's')
            .replace('v', 'f')
            .replace('y', 'i')
    }

    private fun levenshteinDistance(left: String, right: String): Int {
        if (left == right) return 0
        if (left.isEmpty()) return right.length
        if (right.isEmpty()) return left.length

        val previous = IntArray(right.length + 1) { it }
        val current = IntArray(right.length + 1)

        left.forEachIndexed { leftIndex, leftChar ->
            current[0] = leftIndex + 1
            right.forEachIndexed { rightIndex, rightChar ->
                val substitutionCost = if (leftChar == rightChar) 0 else 1
                current[rightIndex + 1] = minOf(
                    current[rightIndex] + 1,
                    previous[rightIndex + 1] + 1,
                    previous[rightIndex] + substitutionCost,
                )
            }
            current.copyInto(previous)
        }
        return previous[right.length]
    }

    /** Not a letter, mark or digit. ICU-safe. The two ranges are modifier letters (okina) and variation signs, which \p{L} and \p{M} hold. */
    private val NOT_IN_A_NAME_WORD = Regex("(?:[^\\p{L}\\p{M}\\p{N}]|[\u02B0-\u02FF\uFE00-\uFE0F])+")

    private data class ContactEmailCandidate(
        val contactId: String,
        val displayName: String,
        val emailAddress: String,
        val isPrimary: Boolean,
        val isSuperPrimary: Boolean,
    )

    /** Resolves a contact name to an email address. Only pre-populates on deterministic match. */
    private fun resolveContactEmail(name: String): String? = resolveContactEmailMatch(name)?.address

    /** Resolves a name to an email with its strength (#2980, #3004). A nickname, or the name of a saved nickname, is EXACT. */
    private fun resolveContactEmailMatch(name: String): EmailMatch? =
        when (val lookup = runBlocking { contactAliasRepository.lookup(name) }) {
            is AliasLookup.Exact ->
                if (aliasIdStillNamed(lookup.entity)) {
                    // The nickname points at a person: with no address there, nobody else gets the email.
                    aliasEmail(lookup.entity)
                } else {
                    aliasEmailNameFallback(lookup.entity)
                }
            is AliasLookup.Folded -> resolveAccentOnlyEmail(name, lookup.entity)
            is AliasLookup.Ambiguous ->
                if (exactContactCheck(name) == ExactContactCheck.FOUND) spokenExactEmail(name) else null
            AliasLookup.None -> searchContactEmail(name)
        }

    /** #3004 / #3013: the accent-only nickname's email, with the same rules as the phone path. */
    private fun resolveAccentOnlyEmail(name: String, nickname: ContactAliasEntity): EmailMatch? {
        val stillNamed = aliasIdStillNamed(nickname)
        return when (exactContactCheck(name)) {
            ExactContactCheck.FOUND, ExactContactCheck.UNKNOWN -> spokenExactEmail(name)
            ExactContactCheck.NOT_FOUND -> when {
                !stillNamed -> staleNicknameEmail(name, nickname)
                else -> when (val byName = searchContactEmailResult(name)) {
                    is EmailSearch.Found ->
                        if (byName.match.contactId != nickname.contactId) {
                            byName.match.copy(strength = ContactMatchStrength.CLOSE)
                        } else {
                            aliasEmail(nickname)
                        }
                    EmailSearch.None -> aliasEmail(nickname)
                    is EmailSearch.NoDetail -> aliasEmail(nickname)?.copy(strength = ContactMatchStrength.CLOSE)
                    EmailSearch.Several -> null
                }
            }
        }
    }

    private fun spokenExactEmail(name: String): EmailMatch? =
        (searchContactEmailResult(name) as? EmailSearch.Found)?.match
            ?.takeIf { sameSpokenSpelling(it.displayName, name) }

    /** The single email of the nickname's own contact, EXACT, or null when it has none (#2980). */
    private fun aliasEmail(alias: ContactAliasEntity): EmailMatch? =
        selectPreferredEmailCandidate(emailsOf(alias).orEmpty())?.let { selected ->
            Log.d(TAG, "Email resolved via alias")
            EmailMatch(selected.emailAddress, alias.displayName, alias.contactId, ContactMatchStrength.EXACT)
        } ?: run {
            Log.d(TAG, "Alias found, no single email")
            null
        }

    /** All emails of the nickname's own contact, or null when they can't be read. */
    private fun emailsOf(alias: ContactAliasEntity): List<ContactEmailCandidate>? = try {
        queryContactEmailCandidates(
            selection = "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} = ?",
            selectionArgs = arrayOf(alias.contactId),
        )
    } catch (e: SecurityException) {
        null
    } catch (e: Exception) {
        Log.w(TAG, "Alias email lookup failed (${e::class.simpleName})")
        null
    }

    /** Contact-name email search. */
    private fun searchContactEmailResult(name: String): EmailSearch {
        return try {
            val requestedKey = normalizeScoringKey(name)
            val rankedMatches = contactCandidates(
                tokens = contactSearchTerms(name),
                column = ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY,
                read = { selection, args -> queryContactEmailCandidates(selection = selection, selectionArgs = args) },
                scores = { scoreContactEmailCandidate(requestedKey = requestedKey, candidate = it) != null },
            )
                .distinctBy { "${it.contactId}:${it.emailAddress}" }
                .mapNotNull { candidate ->
                    scoreContactEmailCandidate(requestedKey = requestedKey, candidate = candidate)?.let { candidate to it }
                }
            val noEmail = withoutDetail(
                name = name,
                best = rankedMatches.preferExact().maxByOrNull { it.second.score }?.second,
                withDetail = rankedMatches.map { it.first.displayName },
            )
            when {
                noEmail is WithoutDetail.Meant -> {
                    Log.d(TAG, "Contact found without an email address")
                    EmailSearch.NoDetail(noEmail.name)
                }
                rankedMatches.isEmpty() -> {
                    Log.d(TAG, "No email found")
                    EmailSearch.None
                }
                else -> {
                    val preferred = rankedMatches.preferExact()
                    val bestScore = preferred.maxOf { it.second.score }
                    val topMatches = preferred.filter { it.second.score == bestScore }
                    val topContactIds = topMatches
                        .map { it.first.contactId }
                        .toSet()
                    // Review r7 H1: tied rows are one person only when they share a spelling and an address (ignoring case).
                    val onePerson = topMatches.map { sameNameSpelling(it.first.displayName) }.distinct().size == 1 &&
                        topMatches.map { it.first.emailAddress.trim().lowercase() }.distinct().size == 1
                    if (topContactIds.size != 1 && !onePerson) {
                        Log.d(TAG, "Multiple contacts match at top score — not pre-populating email")
                        EmailSearch.Several
                    } else {
                        selectPreferredEmailCandidate(topMatches.map { it.first })?.let { selected ->
                            Log.d(TAG, "Email resolved: 1 address")
                            EmailSearch.Found(EmailMatch(
                                address = selected.emailAddress,
                                displayName = selected.displayName,
                                contactId = selected.contactId,
                                strength = if (noEmail != null || hasAccentOnlyTwin(selected.displayName, name)) {
                                    ContactMatchStrength.CLOSE
                                } else {
                                    topMatches.first().second.strength
                                },
                            ))
                        } ?: run {
                            Log.d(TAG, "Multiple emails match without a primary address — not pre-populating")
                            EmailSearch.Several
                        }
                    }
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "READ_CONTACTS permission not granted — cannot resolve email", e)
            EmailSearch.None
        } catch (e: Exception) {
            Log.w(TAG, "Email lookup failed", e)
            EmailSearch.None
        }
    }

    /** Plain email search: an address, or null for none and for several alike (#3013). */
    private fun searchContactEmail(name: String): EmailMatch? =
        (searchContactEmailResult(name) as? EmailSearch.Found)?.match

    private fun scoreContactEmailCandidate(
        requestedKey: String,
        candidate: ContactEmailCandidate,
    ): ScoredContactName? = scoreContactNameMatch(requestedKey, candidate.displayName)

    /**
     * Ranks one contact display name against a lookup key; null when it is not a match. Shared by all lookups.
     * [requestedKey] comes from [normalizeScoringKey]. Matches are whole words only (#2975). The strength decides
     * whether the match dials at once or asks first (#2980).
     */
    private fun scoreContactNameMatch(
        requestedKey: String,
        displayName: String,
    ): ScoredContactName? {
        // #3048: a relationship word ("gran", "my gran") matches only a whole word of the name, so "gran"
        // never picks "Grant Jones". Once it passes, it is scored on the bare word like any other name.
        val relationship = ContactLookupRecovery.relationshipWordOf(requestedKey)
        if (relationship != null && !ContactLookupRecovery.hasWholeWord(relationship, displayName)) return null
        val requestedTokens = (relationship ?: requestedKey).split(" ").filter { it.isNotBlank() }
        if (requestedTokens.isEmpty()) return null
        val candidateKey = normalizeScoringKey(displayName)
        if (candidateKey.isBlank()) return null
        val candidateTokens = candidateKey.split(" ").filter { it.isNotBlank() }
        val requestedPhrase = requestedTokens.joinToString(" ")
        val fuzzyTokenScore = scoreFuzzyContactTokens(requestedTokens, candidateTokens)
        // #2975: a request never matches inside a word. A part of 1-2 letters must be exactly a word.
        // A word start counts only for a one-word request. Several words match whole words or the joined start.
        // #3048: the name exactly as said ("my mum" for "My Mum") outranks a contact that only has the word.
        val score = when {
            candidateKey == requestedKey -> 600
            candidateKey == requestedPhrase -> 500
            candidateKey.startsWith("$requestedPhrase ") -> 420
            candidateTokens.any { it == requestedPhrase } -> 380
            requestedTokens.all { token -> candidateTokens.contains(token) } -> 320
            singleWordStartMatch(requestedTokens, candidateTokens) -> 260
            compactWordStartMatch(requestedTokens, candidateTokens) -> 220
            requestedTokens.size > 1 && fuzzyTokenScore != null -> fuzzyTokenScore
            else -> return null
        }
        return ScoredContactName(
            score = score,
            wholeName = candidateKey == requestedKey || candidateTokens.sorted() == requestedTokens.sorted(),
            // Pass the bare word, not the said key: "my mum" must not read as the close match "Did you mean Mum?".
            strength = if (candidateKey == requestedKey) {
                ContactMatchStrength.EXACT
            } else {
                contactNameStrength(requestedPhrase, candidateKey, displayName)
            },
        )
    }

    /**
     * EXACT (dial at once) only for: the whole name, the same words in another order, or the start of the name
     * when a real space follows it. Hyphens, apostrophes and other words do not count as a space ("Mary's Mum"
     * is not "Mary"). Everything else is CLOSE and asks first (#2980).
     */
    private fun contactNameStrength(
        requestedKey: String,
        candidateKey: String,
        displayName: String,
    ): ContactMatchStrength {
        if (candidateKey == requestedKey) return ContactMatchStrength.EXACT
        if (candidateKey.split(" ").sorted() == requestedKey.split(" ").sorted()) return ContactMatchStrength.EXACT
        val rawWords = displayName.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        // A real space follows the first k words of the name (k < word count).
        for (k in 1 until rawWords.size) {
            if (normalizeScoringKey(rawWords.take(k).joinToString(" ")) == requestedKey) {
                return ContactMatchStrength.EXACT
            }
        }
        return ContactMatchStrength.CLOSE
    }

    /** One-word request that starts a name word, with 3+ letters: "Nic" for "Nicola". Never for several words. */
    private fun singleWordStartMatch(requestedTokens: List<String>, candidateTokens: List<String>): Boolean {
        val token = requestedTokens.singleOrNull() ?: return false
        return token.length >= 3 && candidateTokens.any { it.startsWith(token) }
    }

    /**
     * Spacing-insensitive start: the request "Ann Marie" (joined "annmarie") matches the name word "Annmarie" in
     * "Annmarie Lee". The joined request must be the start of one name word, never run over into the next word
     * ("Joan Nash" does not match "Joanna Shaw"). Every part is 3+ letters.
     */
    private fun compactWordStartMatch(requestedTokens: List<String>, candidateTokens: List<String>): Boolean {
        if (requestedTokens.size < 2 || requestedTokens.any { it.length < 3 }) return false
        val compact = requestedTokens.joinToString("")
        return candidateTokens.any { it.startsWith(compact) }
    }

    /**
     * Lookup key used for scoring only. Accents and macrons are dropped first, so "Mārama" scores as "marama".
     * The SQL terms come from [tokenizeContactLookupTerms], which folds the same way.
     */
    private fun normalizeScoringKey(raw: String): String = normalizeContactLookupKey(ContactNameFolding.fold(raw))

    private fun selectPreferredEmailCandidate(candidates: List<ContactEmailCandidate>): ContactEmailCandidate? {
        val uniqueCandidates = candidates.distinctBy { "${it.contactId}:${it.emailAddress}" }
        return when {
            uniqueCandidates.isEmpty() -> null
            uniqueCandidates.size == 1 -> uniqueCandidates.first()
            else -> {
                uniqueCandidates.singleOrNull { it.isSuperPrimary }
                    ?: uniqueCandidates.singleOrNull { it.isPrimary }
            }
        }
    }

    private fun queryContactEmailCandidates(
        selection: String,
        selectionArgs: Array<String>,
    ): List<ContactEmailCandidate> {
        val uri = ContactsContract.CommonDataKinds.Email.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Email.ADDRESS,
            ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY,
            ContactsContract.CommonDataKinds.Email.CONTACT_ID,
            ContactsContract.CommonDataKinds.Email.IS_PRIMARY,
            ContactsContract.CommonDataKinds.Email.IS_SUPER_PRIMARY,
        )
        return context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val address = cursor.getString(
                        cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.ADDRESS),
                    )
                    if (address.isNullOrBlank()) continue
                    add(
                        ContactEmailCandidate(
                            contactId = cursor.getString(
                                cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.CONTACT_ID),
                            ) ?: "",
                            displayName = cursor.getString(
                                cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY),
                            ) ?: "",
                            emailAddress = address,
                            isPrimary = cursor.getInt(
                                cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.IS_PRIMARY),
                            ) == 1,
                            isSuperPrimary = cursor.getInt(
                                cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Email.IS_SUPER_PRIMARY),
                            ) == 1,
                        ),
                    )
                }
            }
        }.orEmpty()
    }

    private fun looksLikeEmailAddress(raw: String): Boolean = AddressedEmail.isCleanAddress(raw)

    // ── List Management (#315 / #476 / #477 / #887) ───────────────────────────

    private data class ListResolution(
        val match: ListNameEntity? = null,
        val ambiguous: List<ListNameEntity> = emptyList(),
    ) {
        val isAmbiguous: Boolean get() = ambiguous.isNotEmpty()
    }

    // Derive fallback names/candidates only; resolveActiveList checks the raw title first.
    private fun normalizeListName(raw: String): String {
        val trimmed = raw.lowercase().trim()
        val withoutPrompt = if (LIST_NAME_GENERIC_ALIAS.matches(trimmed)) {
            trimmed
        } else {
            LIST_NAME_PROMPT_PREFIX.replace(trimmed, "").trim()
        }
        val withoutPossessive = LIST_NAME_POSSESSIVE_PREFIX.replace(withoutPrompt, "").trim()
        val normalized = if (withoutPrompt != trimmed || LIST_NAME_GENERIC_ALIAS.matches(withoutPossessive)) {
            withoutPossessive
        } else {
            trimmed
        }
        val alias = normalized.removePrefix("my ").removePrefix("the ")
        return when (alias) {
            "shopping", "shopping list", "grocery list", "groceries", "grocery" -> "shopping list"
            "todo", "todo list", "to do", "todos", "to-do", "to-do list", "to do list" -> "to-do list"
            else -> normalized
        }
    }

    private val LIST_NAME_PROMPT_PREFIX =
        Regex("^(?:to|on|onto|in|into)\\s+(?=(?:my|the)\\b)", RegexOption.IGNORE_CASE)
    private val LIST_NAME_POSSESSIVE_PREFIX = Regex("^(?:my|the)\\s+", RegexOption.IGNORE_CASE)
    private val LIST_NAME_GENERIC_ALIAS = Regex(
        "^(shopping|grocery|groceries|todo|todos|to do|to-do)(?:\\s+list)?$",
        RegexOption.IGNORE_CASE,
    )

    private fun listLookupCandidates(raw: String): Set<String> = buildSet {
        val rawName = raw.trim()
        // Called only after raw exact and case-insensitive title checks. Strip bounded prompt
        // prefixes before deriving the optional "list" descriptor candidates.
        val withoutPrompt = LIST_NAME_PROMPT_PREFIX.replace(rawName, "").trim()
        val name = LIST_NAME_POSSESSIVE_PREFIX.replace(withoutPrompt, "").trim()
        val lastSpace = name.lastIndexOf(' ')
        if (lastSpace >= 0 && name.substring(lastSpace + 1).equals("list", ignoreCase = true)) {
            name.substring(0, lastSpace).trim().takeIf { it.isNotBlank() }?.let(::add)
        } else if (name.isNotBlank()) {
            add("$name List")
        }

        when (normalizeListName(name)) {
            "shopping list" -> addAll(listOf("shopping", "shopping list", "grocery", "grocery list", "groceries"))
            "to-do list" -> addAll(listOf("todo", "todos", "to do", "to-do", "to-do list", "to do list"))
        }
    }

    private fun resolveMatches(matches: List<ListNameEntity>): ListResolution {
        val unique = matches.distinctBy { it.id }
        return when (unique.size) {
            0 -> ListResolution()
            1 -> ListResolution(match = unique.single())
            else -> ListResolution(ambiguous = unique)
        }
    }

    private suspend fun resolveActiveList(rawName: String): ListResolution {
        val requestedName = rawName.trim()
        listNameDao.getByName(requestedName)?.let { return ListResolution(match = it) }

        val activeLists = listNameDao.getAll()
        val caseInsensitive = activeLists.filter { it.name.equals(requestedName, ignoreCase = true) }
        if (caseInsensitive.isNotEmpty()) return resolveMatches(caseInsensitive)

        val candidates = listLookupCandidates(requestedName)
        return resolveMatches(activeLists.filter { list ->
            candidates.any { candidate -> list.name.equals(candidate, ignoreCase = true) }
        })
    }

    private suspend fun resolveStoreList(rawName: String, mapping: StoreListCatalog.Mapping): ListResolution {
        val rawResolution = resolveActiveList(rawName)
        if (rawResolution.match != null || rawResolution.isAmbiguous) return rawResolution

        for (storeListName in mapping.storeListNames) {
            if (storeListName.equals(rawName.trim(), ignoreCase = true)) continue
            val resolution = resolveActiveList(storeListName)
            if (resolution.match != null || resolution.isAmbiguous) return resolution
        }
        for (categoryListName in mapping.category.listCandidates) {
            val resolution = resolveActiveList(categoryListName)
            if (resolution.match != null || resolution.isAmbiguous) return resolution
        }
        return ListResolution()
    }

    private suspend fun resolveAnyLifecycleList(rawName: String): ListResolution {
        val requestedName = rawName.trim()
        listNameDao.getByNameAnyLifecycle(requestedName)?.let { return ListResolution(match = it) }

        val lists = listNameDao.getAllAnyLifecycle()
        val caseInsensitive = lists.filter { it.name.equals(requestedName, ignoreCase = true) }
        if (caseInsensitive.isNotEmpty()) return resolveMatches(caseInsensitive)

        val candidates = listLookupCandidates(requestedName)
        return resolveMatches(lists.filter { list ->
            candidates.any { candidate -> list.name.equals(candidate, ignoreCase = true) }
        })
    }

    private fun ambiguousListReply(): SkillResult =
        SkillResult.DirectReply("I found more than one matching list. Which list did you mean?")

    /** #2756 — one reminder with that name but the requested time or day doesn't match: say when it is set for. */
    private fun reminderTimeMismatchReply(item: String, reminder: ListItemEntity): SkillResult {
        val style = DateTimeDisplaySettings.current()
        val setFor = reminder.notificationTime?.let { epochMs ->
            JandalDateTimeFormat.formatWeekdayDateAtTime(
                java.time.Instant.ofEpochMilli(epochMs).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime(),
                style,
            )
        } ?: "an unknown time"
        return SkillResult.DirectReply("Your reminder for \"$item\" is set for $setFor. I didn't remove it.")
    }

    /**
     * #2747 — several reminders share the text: ask rather than remove one of them. #2756 — when the dates differ,
     * each choice names its day too, so two reminders at the same clock time stay distinguishable. #2789 — the reply
     * opens a [PendingSlotRequest] listing the candidates, so "the one at 7", "the Friday one", "the second one" or
     * "both" is resolved against them instead of falling through to the model.
     */
    private fun ambiguousReminderReply(
        item: String,
        matches: List<ListItemEntity>,
        listId: Long,
        params: Map<String, String>,
    ): SkillResult {
        val style = DateTimeDisplaySettings.current()
        val dateTimes = matches.map { reminder ->
            reminder.notificationTime?.let { epochMs ->
                java.time.Instant.ofEpochMilli(epochMs).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()
            }
        }
        val choices = whichReminderChoices(dateTimes, style)
        val candidates = JSONArray()
        matches.forEach { reminder ->
            candidates.put(
                JSONObject().apply {
                    put("id", reminder.id)
                    reminder.notificationTime?.let { put("time", it) }
                },
            )
        }
        val existingParams = params + mapOf(
            "item" to item,
            "choices" to choices.joinToString(" or "),
            WHICH_REMINDER_CANDIDATES to candidates.toString(),
            WHICH_REMINDER_LIST_ID to listId.toString(),
        )
        return SkillResult.SlotQuestion(
            PendingSlotRequest(
                intentName = "remove_from_list",
                existingParams = existingParams,
                missingSlot = SlotSpec(
                    name = WHICH_REMINDER_SLOT,
                    promptTemplate = "I found more than one reminder for \"{item}\". Which one did you mean? {choices}",
                ),
            ),
        )
    }

    /**
     * The labels the which-one reply lists (#2747, #2756). When the dates differ each label names its weekday; when two
     * reminders on the same weekday in different weeks would label identically, the date is added too (#2789 review).
     */
    private fun whichReminderChoices(dateTimes: List<LocalDateTime?>, style: com.kernel.ai.core.datetime.DateTimeStyle): List<String> {
        fun time(dateTime: LocalDateTime?): String =
            dateTime?.let { JandalDateTimeFormat.formatTime(it.toLocalTime(), style) } ?: "unknown time"
        fun day(dateTime: LocalDateTime?): String? =
            dateTime?.let { JandalDateTimeFormat.formatWeekdayName(it.toLocalDate(), style) }
        val datesDiffer = dateTimes.map { it?.toLocalDate() }.distinct().size > 1
        if (!datesDiffer) return dateTimes.map { time(it) }
        fun dayAndTime(dateTime: LocalDateTime?): String {
            val weekday = day(dateTime)
            return if (weekday != null) "$weekday ${time(dateTime)}" else time(dateTime)
        }
        val labels = dateTimes.map { dayAndTime(it) }
        if (labels.distinct().size == labels.size) return labels
        return dateTimes.map { dateTime ->
            val date = dateTime?.let { JandalDateTimeFormat.formatDayMonth(it.toLocalDate(), style) }
            val label = dayAndTime(dateTime)
            if (date != null) "$label ($date)" else label
        }
    }

    /**
     * #2747 — the list a reminder removal searches second when the request names no fallback: "reminders" (or
     * "reminder list") means the to-do list, where add_reminder stores its reminders. Other lists get no fallback.
     */
    private fun reminderFallbackListName(listName: String): String? =
        "to-do list".takeIf { listName.trim().lowercase() in REMINDER_LIST_NAMES }

    private fun addToList(params: Map<String, String>): SkillResult {
        // #2488 — a dictated list sends every item in "items" and the joined text in "item". The bulk path is taken only
        // when "items" parses to at least one item; otherwise "item" is added as before.
        if (parseBulkItems(params["items"]).isNotEmpty()) {
            if (params["list_name"]?.isNotBlank() != true) {
                return SkillResult.modelHint("add_to_list", "No list name specified")
            }
            return bulkAddToList(params)
        }
        val item = params["item"]?.trim()?.takeIf { it.isNotBlank() }
        if (item == null) {
            if (params["items"]?.isNotBlank() != true) {
                return SkillResult.DirectReply("What would you like to add?")
            }
            if (params["list_name"]?.isNotBlank() != true) {
                return SkillResult.modelHint("add_to_list", "No list name specified")
            }
            return bulkAddToList(params)
        }

        // #2511 — "apples and eggs" / "milk, eggs and bread" in one item text are separate items, split as the dictated
        // list path splits them. Only with a list named: an unnamed list keeps the single-item path and its question.
        if (params["list_name"]?.isNotBlank() == true) {
            val split = com.kernel.ai.core.skills.AnaphoricListAddResolver.splitItems(item)
            if (split.size > 1) return bulkAddToList(params + ("items" to jsonStringArray(split)))
        }

        // Guard against filler phrases like "an item", "something", "it", etc. #2645: also after the article is
        // stripped, so "a something" still gets the follow-up question instead of being stored as "something".
        if (isFillerItem(item) || isFillerItem(stripLeadingArticle(item))) {
            val targetList = params["list_name_for_creation"]?.trim()
                ?.let { normalizeListName(it) }
                ?: params["list_name"]?.trim()?.let { normalizeListName(it) }
                ?: "the list"
            return SkillResult.DirectReply("What would you like to add to $targetList?")
        }
        val itemText = stripLeadingArticle(item)

        val raw = params["list_name"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return SkillResult.modelHint("add_to_list", "No list name specified")
        if (INVALID_LIST_NAME_RE.containsMatchIn(raw) ||
            params["list_name_for_creation"]?.let(INVALID_LIST_NAME_RE::containsMatchIn) == true
        ) {
            return SkillResult.DirectReply("Which list should I add that item to?")
        }
        val resolution = runBlocking { resolveActiveList(raw) }
        if (resolution.isAmbiguous) return ambiguousListReply()
        val existing = resolution.match
        val requestedName = existing?.name ?: normalizeListName(params["list_name_for_creation"] ?: raw)
        val now = System.currentTimeMillis()
        val (listName, items) = runBlocking {
            val resolvedName = existing?.name ?: requestedName
            val listId = existing?.id ?: listMutations?.createCollection(resolvedName) ?: run {
                listNameDao.insert(ListNameEntity(name = resolvedName, createdAt = now, updatedAt = now))
                listNameDao.getByName(resolvedName)?.id ?: return@runBlocking resolvedName to emptyList()
            }
            listMutations?.addItem(listId, itemText) ?: run {
                listItemDao.insert(ListItemEntity(listId = listId, text = itemText, createdAt = now, updatedAt = now))
            }
            resolvedName to listItemDao.getByList(listId)
        }
        ListsDataChanged.broadcast(context)
        return SkillResult.DirectReply(
            ListConfirmationText.added(listOf(itemText), listName),
            presentation = buildListPreview(listName, items),
            spokenSummary = ListConfirmationText.spokenAdded(listOf(itemText), listName),
        )
    }

    private fun jsonStringArray(items: List<String>): String = items.joinToString(",", "[", "]") { item ->
        "\"" + item.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }

    /** Items from a JSON array, or a comma-separated list when the text is not JSON (#2488). Empty when nothing usable. */
    private fun parseBulkItems(itemsParam: String?): List<String> {
        if (itemsParam.isNullOrBlank()) return emptyList()
        return try {
            val arr = org.json.JSONArray(itemsParam)
            (0 until arr.length()).filterNot(arr::isNull).map { arr.getString(it).trim() }.filter { it.isNotBlank() }
        } catch (_: Exception) {
            itemsParam.split(",").map { it.trim() }.filter { it.isNotBlank() }
        }
    }

    private fun bulkAddToList(params: Map<String, String>): SkillResult {
        val raw = params["list_name"] ?: "shopping list"
        val itemsParam = params["items"]
            ?: return SkillResult.modelHint("bulk_add_to_list", "No items specified")
        val parsedItems: List<String> = parseBulkItems(itemsParam)
        if (parsedItems.isEmpty()) return SkillResult.modelHint("bulk_add_to_list", "No valid items to add")
        // #2645: an item can be filler only after the leading article is stripped ("a something" → "something").
        val unresolvedItem = parsedItems.firstOrNull { isFillerItem(it) || isFillerItem(stripLeadingArticle(it)) }
        if (unresolvedItem != null) {
            return SkillResult.DirectReply("What would you like me to add instead of \"$unresolvedItem\"?")
        }
        val items = parsedItems.map(::stripLeadingArticle)
        if (INVALID_LIST_NAME_RE.containsMatchIn(raw) ||
            params["list_name_for_creation"]?.let(INVALID_LIST_NAME_RE::containsMatchIn) == true
        ) {
            return SkillResult.DirectReply("Which list should I add those items to?")
        }
        val resolution = runBlocking { resolveActiveList(raw) }
        if (resolution.isAmbiguous) return ambiguousListReply()
        val existing = resolution.match
        val requestedName = existing?.name ?: normalizeListName(params["list_name_for_creation"] ?: raw)
        val now = System.currentTimeMillis()
        val (listName, currentItems) = runBlocking {
            val resolvedName = existing?.name ?: requestedName
            val listId = existing?.id ?: listMutations?.createCollection(resolvedName) ?: run {
                listNameDao.insert(ListNameEntity(name = resolvedName, createdAt = now, updatedAt = now))
                listNameDao.getByName(resolvedName)?.id ?: return@runBlocking resolvedName to emptyList()
            }
            listMutations?.addItems(listId, items) ?: items.forEach {
                listItemDao.insert(ListItemEntity(listId = listId, text = it, createdAt = now, updatedAt = now))
            }
            resolvedName to listItemDao.getByList(listId)
        }
        ListsDataChanged.broadcast(context)
        return SkillResult.DirectReply(
            ListConfirmationText.added(items, listName),
            presentation = buildListPreview(listName, currentItems),
            spokenSummary = ListConfirmationText.spokenAdded(items, listName),
        )
    }

    private fun createList(params: Map<String, String>): SkillResult {
        val raw = params["list_name"] ?: return SkillResult.modelHint("create_list", "No list name specified")
        if (INVALID_LIST_NAME_RE.containsMatchIn(raw)) {
            return SkillResult.Failure("create_list", "That doesn't look like a list name.")
        }
        val activeResolution = runBlocking { resolveActiveList(raw) }
        if (activeResolution.isAmbiguous) return ambiguousListReply()
        val anyLifecycleResolution = if (activeResolution.match == null) {
            runBlocking { resolveAnyLifecycleList(raw) }
        } else {
            activeResolution
        }
        if (anyLifecycleResolution.isAmbiguous) return ambiguousListReply()
        val existing = anyLifecycleResolution.match
        val requestedName = existing?.name ?: normalizeListName(params["list_name_for_creation"] ?: raw)
        val (name, changed) = runBlocking {
            val resolvedName = existing?.name ?: requestedName
            val isActive = existing?.lifecycle == "ACTIVE"
            if (!isActive) {
                listMutations?.createCollection(resolvedName)
                if (listMutations == null) {
                    listNameDao.insert(
                        ListNameEntity(
                            name = resolvedName,
                            createdAt = System.currentTimeMillis(),
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
            }
            resolvedName to !isActive
        }
        if (changed) ListsDataChanged.broadcast(context)
        return SkillResult.DirectReply(
            "Created list \"$name\".",
            presentation = buildListPreview(name, emptyList(), "No items yet."),
        )
    }

    private fun getListItems(params: Map<String, String>): SkillResult {
        val raw = params["list_name"] ?: "shopping list"
        val storeMapping = StoreListCatalog.find(raw)
        val resolution = runBlocking {
            if (storeMapping == null) resolveActiveList(raw) else resolveStoreList(raw, storeMapping)
        }
        if (resolution.isAmbiguous) return ambiguousListReply()
        val activeList = resolution.match
        val requestedName = activeList?.name ?: normalizeListName(params["list_name_for_creation"] ?: raw)
        val items = activeList?.let { runBlocking { listItemDao.getByList(it.id) } } ?: emptyList()
        val list = activeList ?: when {
            storeMapping != null -> return SkillResult.DirectReply(StoreListCatalog.missingListReply(storeMapping))
            params["fallthrough_on_missing"].equals("true", ignoreCase = true) ->
                return SkillResult.Failure(
                    "get_list_items",
                    "I couldn't find a list called \"$requestedName\".",
                    fallThroughToModel = true,
                )
            else -> return SkillResult.Failure(
                "get_list_items",
                "I couldn't find a list called \"$requestedName\".",
            )
        }
        val listName = list.name
        return if (items.isEmpty()) {
            SkillResult.DirectReply(
                "Your $listName is empty.",
                presentation = buildListPreview(listName, emptyList(), "No items yet."),
            )
        } else {
            val bullets = items.mapNotNull { ListConfirmationText.speakableName(it.text)?.let { name -> "• $name" } }.joinToString("\n")
            SkillResult.DirectReply(
                "$listName (${items.size} item${if (items.size == 1) "" else "s"}):\n$bullets",
                presentation = buildListPreview(listName, items),
                spokenSummary = ListConfirmationText.spokenListed(listName, items.map { it.text }),
            )
        }
    }

    private fun removeFromList(params: Map<String, String>): SkillResult {
        // #2789 — a which-one slot answer resolved to specific reminder(s): remove exactly those, no re-matching.
        params[WHICH_REMINDER_SELECTION]?.let { selection ->
            return removeSelectedReminders(params, selection)
        }
        val item = params["item"] ?: return SkillResult.modelHint("remove_from_list", "No item specified")
        val raw = params["list_name"] ?: "shopping list"
        // #2645 — adds store items without a leading spoken article ("add a bottle brush" → "bottle brush"),
        // so a spoken "remove a bottle brush" must also try the article-stripped form.
        val strippedItem = stripLeadingArticle(item)
        val searchTerms = if (strippedItem != item.trim()) listOf(item, strippedItem) else listOf(item)
        val primary = runBlocking { resolveActiveList(raw) }
        if (primary.isAmbiguous) return ambiguousListReply()
        val list = primary.match
        val listItems = list?.let { runBlocking { listItemDao.getByList(it.id) } }.orEmpty()
        // 1. Exact match in the requested list.
        if (list != null) {
            for (term in searchTerms) {
                listItems.firstOrNull { it.text.equals(term, ignoreCase = true) }
                    ?.let { return removeListItem(list, it) }
            }
        }
        // 2. Exact match among reminders in the fallback list (to-do items made by "remind me to …").
        //    The fallback is resolved only here, so its ambiguity matters only when the search reaches it.
        //    Only items with a notification time are reminders; other to-do items are never removed by this path.
        // #2747 — "delete the reminder to X" names no fallback when the model picks remove_from_list, so a reminders
        // target searches the to-do list too. A leading "to" is not part of the item ("to call the vet" is "call the vet").
        val fallbackName = params["fallback_list_name"] ?: reminderFallbackListName(raw)
        val fallback = fallbackName?.let { runBlocking { resolveActiveList(it) } }
        if (fallback?.isAmbiguous == true) return ambiguousListReply()
        fallback?.match?.let { fallbackList ->
            val reminderTerms = searchTerms.flatMap { listOf(stripLeadingTo(it), it) }.distinct()
            val allReminders = runBlocking { listItemDao.getByList(fallbackList.id) }
                .filter { it.notificationTime != null }
            // #2756 — an exact full-text match wins before any trailing time or day is split off, so a reminder
            // genuinely named "meeting at 7" stays intact.
            val exactMatches = allReminders.filter { reminder ->
                reminderTerms.any { term -> reminder.text.equals(term, ignoreCase = true) }
            }
            // #2756 — replies name the reminder without the trailing time or day the request added.
            var displayName = stripLeadingTo(item)
            val reminderMatches = if (exactMatches.isNotEmpty()) {
                exactMatches
            } else {
                // #2756 — a trailing time or day on the item picks between reminders of the same name.
                val (nameTerms, trailingTimeOrDay) = splitTrailingTimeOrDay(reminderTerms)
                displayName = nameTerms.firstOrNull() ?: displayName
                val nameMatches = allReminders.filter { reminder ->
                    nameTerms.any { term -> reminder.text.equals(term, ignoreCase = true) }
                }
                when {
                    trailingTimeOrDay == null -> nameMatches
                    nameMatches.size > 1 -> {
                        val timeMatches = nameMatches.filter { reminder ->
                            reminderMatchesTime(reminder.notificationTime!!, trailingTimeOrDay, LocalDate.now(clock))
                        }
                        timeMatches.ifEmpty { nameMatches }
                    }
                    nameMatches.size == 1 -> {
                        // #2756 — one reminder with that name: a matching trailing time removes it; a non-matching
                        // one reports the time it is actually set for instead of deleting silently.
                        val only = nameMatches.single()
                        if (reminderMatchesTime(only.notificationTime!!, trailingTimeOrDay, LocalDate.now(clock))) {
                            nameMatches
                        } else {
                            return reminderTimeMismatchReply(displayName, only)
                        }
                    }
                    else -> nameMatches
                }
            }
            if (reminderMatches.size > 1) {
                return ambiguousReminderReply(displayName, reminderMatches, fallbackList.id, params)
            }
            reminderMatches.singleOrNull()?.let { return removeListItem(fallbackList, it) }
        }
        // 3. Substring match, requested list only. Substring matching never reaches the fallback list.
        if (list != null) {
            for (term in searchTerms) {
                listItems.firstOrNull { it.text.contains(term, ignoreCase = true) }
                    ?.let { return removeListItem(list, it) }
            }
        }
        val listName = list?.name ?: normalizeListName(params["list_name_for_creation"] ?: raw)
        return SkillResult.DirectReply(ListConfirmationText.notFound(item, listName))
    }

    private fun removeListItem(list: ListNameEntity, match: ListItemEntity): SkillResult {
        val remaining = runBlocking {
            listMutations?.deleteItem(match.id) ?: listItemDao.deleteItem(match.id)
            listNotificationScheduler.cancel(match.id)
            listItemDao.getByList(list.id)
        }
        ListsDataChanged.broadcast(context)
        return SkillResult.DirectReply(
            ListConfirmationText.removed(match.text, list.name),
            presentation = buildListPreview(list.name, remaining, "No items left."),
        )
    }

    /**
     * #2789 — removes the reminder(s) a which-one slot answer chose. [selection] is the JSON array of chosen reminder
     * ids and [params] carries the list they live in. Nothing is deleted unless the selection resolves to stored
     * reminders, so a stale or malformed selection fails instead of guessing.
     */
    private fun removeSelectedReminders(params: Map<String, String>, selection: String): SkillResult {
        val ids = selection.trim().removeSurrounding("[", "]")
            .split(",")
            .mapNotNull { it.trim().toLongOrNull() }
        val list = params[WHICH_REMINDER_LIST_ID]?.toLongOrNull()
            ?.let { listId -> runBlocking { listNameDao.getById(listId) } }
            ?: return SkillResult.Failure("remove_from_list", "I couldn't find those reminders.")
        if (ids.isEmpty()) {
            return SkillResult.Failure("remove_from_list", "I couldn't find those reminders.")
        }
        val items = runBlocking { ids.mapNotNull { listItemDao.getById(it) } }
        if (items.isEmpty()) {
            return SkillResult.Failure("remove_from_list", "I couldn't find those reminders.")
        }
        val remaining = runBlocking {
            items.forEach { item ->
                listMutations?.deleteItem(item.id) ?: listItemDao.deleteItem(item.id)
                listNotificationScheduler.cancel(item.id)
            }
            listItemDao.getByList(list.id)
        }
        ListsDataChanged.broadcast(context)
        val confirmation = when (items.size) {
            1 -> ListConfirmationText.removed(items.single().text, list.name)
            2 -> "Removed both from your ${list.name}."
            else -> "Removed ${items.size} reminders from your ${list.name}."
        }
        return SkillResult.DirectReply(
            confirmation,
            presentation = buildListPreview(list.name, remaining, "No items left."),
        )
    }


    // ── Smart Home (stub — pending #311 / #312) ───────────────────────────────

    private fun handleSmartHome(): SkillResult =
        SkillResult.Failure("smart_home", "I can't control smart home devices yet.")

    // ── Cancel Alarm ──────────────────────────────────────────────────────────

    private fun cancelAlarm(params: Map<String, String>): SkillResult {
        val all = params["all"]?.equals("true", ignoreCase = true) == true
        if (all || !params["count"].isNullOrBlank()) return cancelAllAlarms(params, all)
        val label = params["label"]?.takeIf { it.isNotBlank() }
        val time = params["time"]?.trim()?.takeIf { it.isNotBlank() }
        val isAmbiguous = params["time_ambiguous"] == "true"
        if (label != null && time == null) return cancelAlarmNamed(label)
        if (time != null) return cancelAlarmAtTime(time, isAmbiguous, label)
        val nextAlarm = runBlocking { clockRepository.cancelNextAlarm() }
            ?: return SkillResult.Failure("cancel_alarm", "No app alarms to cancel")
        return SkillResult.Success(
            "Cancelled next app alarm${nextAlarm.label?.let { value -> ": $value" } ?: ""}.",
        )
    }

    /** The one alarm called [label], found as a move finds it (#3393): "the gym alarm" is also "Gym class". Several are asked about, none is guessed. */
    private fun cancelAlarmNamed(label: String): SkillResult {
        val alarms = runBlocking { clockRepository.observeActiveAlarms().first() }.filter { it.enabled }
        val named = alarmMover.named(alarms, label)
        if (named.size > 1) return whichToCancel(named)
        val cancelled = runBlocking { clockRepository.cancelAlarmsByLabel(label) }
        return when {
            cancelled > 1 -> SkillResult.Success("Cancelled $cancelled app alarms matching $label.")
            cancelled == 1 -> SkillResult.Success("Cancelled app alarm: $label.")
            else -> {
                val alarm = named.singleOrNull() ?: return noAlarmCalled(label, at = "", alarms)
                cancelFound(alarm)
            }
        }
    }

    /**
     * #3157 — "all", "every" and "both" alarms. Only the alarms that are on count (a switched-off alarm stays). "all" must
     * stand alone: any other value refuses it, and cancels nothing. "both" needs exactly two alarms. Any other count asks, and
     * cancels nothing. The reply gives the number really cancelled.
     */
    private fun cancelAllAlarms(params: Map<String, String>, all: Boolean): SkillResult {
        val limited = params.any { (key, value) -> key !in setOf("all", "count") && value.isNotBlank() }
        if (limited) {
            return SkillResult.DirectReply(
                "I didn't cancel any alarms: \"all\" only works for every alarm, with no exception, day or name.",
            )
        }
        val alarms = runBlocking { clockRepository.observeActiveAlarms().first() }.filter { it.enabled }
        val count = params["count"]?.ifBlank { null }
        if (alarms.isEmpty()) {
            return if (count == null) SkillResult.Failure("cancel_alarm", "No app alarms to cancel")
            else SkillResult.DirectReply("You have no alarms on, so I haven't cancelled anything.")
        }
        if (count != null && (count.trim() != "2" || alarms.size != 2)) return alarmCountClarification(alarms.size)
        val cancelled = alarms.count { alarm ->
            runCatching { runBlocking { clockRepository.cancelAlarm(alarm.id) } }.isSuccess
        }
        val noun = if (alarms.size == 1) "alarm" else "alarms"
        return when {
            cancelled == 0 -> SkillResult.Failure("cancel_alarm", "Couldn't cancel the app alarms")
            cancelled == alarms.size -> SkillResult.Success("Cancelled $cancelled $noun.")
            else -> SkillResult.Success("Cancelled $cancelled of ${alarms.size} $noun.")
        }
    }

    /**
     * #3157: "both" with other than two alarms on cancels nothing and says how many there are. A chat that can take an answer asks
     * [SkillResult.DirectReply.CancelCountOffer.chatReply] and then cancels all of them on a yes.
     */
    private fun alarmCountClarification(found: Int): SkillResult.DirectReply {
        val noun = if (found == 1) "alarm" else "alarms"
        return SkillResult.DirectReply(
            content = "You have $found $noun on, so I haven't cancelled any. To cancel every alarm, say \"cancel all my alarms\".",
            cancelCountOffer = SkillResult.DirectReply.CancelCountOffer(
                if (found == 1) "You have 1 alarm on. Do you want me to cancel it?" else "You have $found alarms on. Do you want me to cancel all of them?",
            ),
        )
    }

    /**
     * #2217 — cancels the app alarm set for [time] (HH:mm). An [ambiguous] bare hour also matches the am and the pm
     * alarm. Several matches ask which one, rather than cancelling a guess. With a [label] the alarm has that name too (#3393).
     */
    private fun cancelAlarmAtTime(time: String, ambiguous: Boolean, label: String?): SkillResult {
        val target = runCatching { LocalTime.parse(time) }.getOrNull()
            ?: return SkillResult.modelHint("cancel_alarm", "Unrecognised alarm time $time")
        val hour12 = target.hour % 12
        val hours = if (ambiguous) setOf(hour12, hour12 + 12) else setOf(target.hour)
        val alarms = runBlocking { clockRepository.observeActiveAlarms().first() }
        val atTime = alarms.filter { it.hour in hours && it.minute == target.minute }
        // An alarm that was set before names were kept has none, so the time is enough for the one alarm without a name (#3393).
        val matches = if (label == null) atTime else alarmMover.named(atTime, label).ifEmpty { listOfNotNull(atTime.filter { it.enabled && it.label.isNullOrBlank() }.singleOrNull()) }
        val style = DateTimeDisplaySettings.current()
        return when (matches.size) {
            0 -> {
                val spokenTimes = hours.sorted().joinToString(" or ") { JandalDateTimeFormat.formatTime(LocalTime.of(it, target.minute), style) }
                if (label == null) SkillResult.Failure("cancel_alarm", "No app alarm at $spokenTimes found")
                else noAlarmCalled(label, " at $spokenTimes", alarms.filter { it.enabled })
            }
            1 -> cancelFound(matches.single())
            else -> whichToCancel(matches)
        }
    }

    private fun noAlarmCalled(label: String, at: String, alarms: List<ClockAlarm>): SkillResult = SkillResult.DirectReply(
        if (alarms.isEmpty()) "You have no alarms on, so I haven't cancelled anything."
        else "You have no alarm called $label$at, so I haven't cancelled anything. ${alarmMover.whatIsOn(alarms)}",
    )

    private fun cancelFound(alarm: ClockAlarm): SkillResult {
        runBlocking { clockRepository.cancelAlarm(alarm.id) }
        val alarmTime = JandalDateTimeFormat.formatTime(LocalTime.of(alarm.hour, alarm.minute), DateTimeDisplaySettings.current())
        return SkillResult.Success("Cancelled app alarm at $alarmTime${alarm.label?.let { ": $it" } ?: ""}.")
    }

    private fun whichToCancel(matches: List<ClockAlarm>): SkillResult {
        val style = DateTimeDisplaySettings.current()
        val choices = matches.joinToString("; ") { alarm -> describeAlarm(alarm) }
        val sameTime = matches.map { it.hour to it.minute }.distinct().size == 1
        val hint = when {
            !sameTime -> "Say the complete time, such as \"cancel the ${JandalDateTimeFormat.formatTime(LocalTime.of(matches[0].hour, matches[0].minute), style)} alarm\"."
            matches.size == 2 -> "Both are set for the same time, so cancel the one you mean from the Alarms screen."
            else -> "They are all set for the same time, so cancel the one you mean from the Alarms screen."
        }
        return SkillResult.DirectReply("Which alarm should I cancel? Matching alarms: $choices. $hint")
    }

    /** "7 pm today", "7 am tomorrow", "7 am on Mon 1 Dec", with the alarm's label in brackets when it has one. */
    private fun describeAlarm(alarm: ClockAlarm): String {
        val zone = runCatching { ZoneId.of(alarm.timeZoneId) }.getOrDefault(ZoneId.systemDefault())
        val today = LocalDate.now(clock.withZone(zone))
        val date = Instant.ofEpochMilli(alarm.triggerAtMillis).atZone(zone).toLocalDate()
        val style = DateTimeDisplaySettings.current()
        val day = when (date) {
            today -> "today"
            today.plusDays(1) -> "tomorrow"
            else -> "on ${JandalDateTimeFormat.formatWeekdayDayMonth(date, style)}"
        }
        val alarmTime = JandalDateTimeFormat.formatTime(LocalTime.of(alarm.hour, alarm.minute), style)
        val label = alarm.label?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
        return "$alarmTime $day$label"
    }

    /** The day of an alarm or a reminder. The model sometimes sends it as "date", and without it the day would be today or tomorrow (#3322). */
    private fun dayOf(params: Map<String, String>): String? =
        (params["day"]?.ifBlank { null } ?: params["date"])?.trim()?.takeIf { it.isNotBlank() }

    private fun unreadableDate(raw: String): SkillResult =
        SkillResult.DirectReply("I couldn't read \"$raw\" as a date. Say the day and month, such as \"20 January\".")

    private fun addReminder(params: Map<String, String>): SkillResult {
        // #2698: a weekday that contradicts the date is asked, and nothing is saved.
        params[DAY_CONFLICT_PARAM]?.takeIf { it.isNotBlank() }?.let { return SkillResult.DirectReply(it) }
        val item = params["item"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return SkillResult.modelHint("add_reminder", "No task specified for reminder")
        val rawListName = (params["list_name"] ?: "to-do list").trim()
        val dayRaw = dayOf(params)
        val timeRaw = params["time"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return SkillResult.modelHint("add_reminder", "No time specified for reminder")
        val targetTime = resolveTime(timeRaw)
            ?: return SkillResult.modelHint("add_reminder", "Could not parse time: $timeRaw")
        // A missing day defaults to the next occurrence of the time (see defaultReminderDate).
        val nowDateTime = LocalDateTime.now(clock)
        val targetDate = if (dayRaw == null) {
            defaultReminderDate(targetTime, nowDateTime)
        } else {
            resolveDate(dayRaw) ?: return unreadableDate(dayRaw)
        }
        val triggerAt = targetDate.atTime(targetTime).atZone(clock.zone).toInstant().toEpochMilli()
        val now = clock.millis()
        if (triggerAt <= now) {
            val message = when {
                params[DAY_CUE_PARAM] == "tonight" && targetDate == nowDateTime.toLocalDate() -> passedTonightMessage(targetTime)
                // #2698: a time that has passed on a day the user named is asked about, never moved on silently.
                dayRaw != null && isCalendarDateWord(dayRaw) && targetDate == nowDateTime.toLocalDate() ->
                    passedDateMessage(targetTime, dayRaw) ?: passedDayMessage(targetTime, isToday = true)
                dayRaw != null -> passedDayMessage(targetTime, isToday = targetDate == nowDateTime.toLocalDate())
                else -> "That time is in the past. Please specify a future date and time."
            }
            return SkillResult.Failure("add_reminder", message)
        }

        val result = runBlocking {
            val rawExistingList = listNameDao.getByName(rawListName)
                ?: listNameDao.getByNameIgnoreCase(rawListName)
            val requestedName = rawExistingList?.name ?: normalizeListName(rawListName)
            val existingList = rawExistingList ?: if (requestedName.equals(rawListName, ignoreCase = true)) {
                null
            } else {
                listNameDao.getByName(requestedName)
                    ?: listNameDao.getByNameIgnoreCase(requestedName)
            }
            val listName = existingList?.name ?: requestedName
            val createdList = existingList == null
            val listId = if (listMutations != null && createdList) {
                listMutations.createCollection(listName)
            } else {
                existingList?.id ?: run {
                    listNameDao.insert(ListNameEntity(name = listName, createdAt = now, updatedAt = now))
                    listNameDao.getByName(listName)?.id
                }
            } ?: return@runBlocking null
            val insertedItemId = if (listMutations != null) {
                listMutations.addItem(listId, item, triggerAt, triggerAt)
            } else {
                listItemDao.insert(ListItemEntity(listId = listId, text = item, createdAt = now, updatedAt = now, dueAt = triggerAt, notificationTime = triggerAt))
                listItemDao.getByList(listId).lastOrNull { it.text == item && it.dueAt == triggerAt }?.id
            } ?: return@runBlocking null
            val persistedItem = if (listMutations == null) {
                listItemDao.getByList(listId).lastOrNull { it.id == insertedItemId || (it.text == item && it.dueAt == triggerAt) }
            } else {
                listItemDao.getById(insertedItemId)
            }
            ReminderInsertResult(
                insertedItem = persistedItem,
                listId = listId,
                listName = listName,
                createdList = createdList,
            )
        } ?: return SkillResult.Failure("add_reminder", "Could not create reminder list")

        val (insertedItem, listId, persistedListName, createdList) = result
        var scheduleOk = false
        try {
            if (insertedItem != null) {
                listNotificationScheduler.schedule(
                    itemId = insertedItem.id,
                    itemText = item,
                    listId = listId,
                    listName = persistedListName,
                    triggerAtMs = triggerAt,
                )
                scheduleOk = true
            }
        } catch (_: Exception) {
            runBlocking {
                insertedItem?.let { if (listMutations != null) listMutations.deleteItem(it.id) else listItemDao.deleteItem(it.id) }
                if (createdList) {
                    if (listMutations != null) listMutations.deleteCollection(listId) else listNameDao.deleteById(listId)
                }
            }
        }
        if (!scheduleOk) {
            return SkillResult.Failure(
                "add_reminder",
                "Could not schedule the alarm. The reminder was not saved.",
            )
        }

        val dayPhrase = if (dayRaw == null) {
            if (targetDate == nowDateTime.toLocalDate()) "today" else "tomorrow"
        } else if (dayRaw.trim().lowercase() in setOf("today", "tomorrow")) {
            dayRaw.trim().lowercase()
        } else {
            "on ${dayRaw.replaceFirstChar { it.uppercase() }}"
        }
        val timeDisplay = JandalDateTimeFormat.formatTime(targetTime, DateTimeDisplaySettings.current())
        val listPhrase = if (persistedListName.endsWith("list", ignoreCase = true)) persistedListName else "$persistedListName list"
        ListsDataChanged.broadcast(context)
        return SkillResult.DirectReply(
            "Added \"$item\" to your $listPhrase, with a reminder $dayPhrase at $timeDisplay." + RepeatWords.reminderNote(params),
            presentation = ToolPresentation.Status(
                icon = "⏰",
                title = item,
                subtitle = "${dayPhrase.replaceFirstChar { it.uppercase() }} at $timeDisplay",
                detail = persistedListName.replaceFirstChar { it.uppercase() },
            ),
        )
    }

    private data class ReminderInsertResult(
        val insertedItem: ListItemEntity?,
        val listId: Long,
        val listName: String,
        val createdList: Boolean,
    )

    // ── Get Weather ───────────────────────────────────────────────────────────

    private fun getWeather(params: Map<String, String>): SkillResult {
        val location = params["location"]
        val query = if (location != null) "weather in $location" else "weather"
        return try {
            val uri = Uri.parse("https://www.google.com/search?q=${Uri.encode(query)}")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            SkillResult.Success("Opening weather${if (location != null) " for $location" else ""}")
        } catch (e: ActivityNotFoundException) {
            SkillResult.Failure("get_weather", "No browser available")
        }
    }

    // ── Important Dates ─────────────────────────────────────────────────────────

    private fun saveImportantDate(params: Map<String, String>): SkillResult {
        val label = params["label"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return SkillResult.modelHint("save_important_date", "No label specified")
        val rawDate = params["date"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return SkillResult.modelHint("save_important_date", "No date specified")
        val parsed = parseImportantDateInput(rawDate)
            ?: return SkillResult.Failure(
                "save_important_date",
                "Could not parse date '$rawDate' — use a date like '15 March' or '22 June 2018'.",
            )
        val userName = runBlocking { userProfileRepository.getName() }?.trim()?.takeIf { it.isNotBlank() }
        // #2684: the router's label slot can capture filler prefixes ("called Gate test day");
        // strip them so the stored label matches later removals.
        val cleanedLabel = stripImportantDateLabelFiller(label)
        val storedLabel = resolveStoredImportantDateLabel(cleanedLabel, userName)
        runBlocking {
            importantDateRepository.save(
                label = storedLabel,
                month = parsed.month,
                day = parsed.day,
                year = parsed.year,
            )
        }

        val displayDate = formatImportantDate(parsed.month, parsed.day, parsed.year)
        val confirmation = buildImportantDateConfirmation(cleanedLabel, storedLabel, displayDate)
        return SkillResult.DirectReply(
            confirmation,
            spokenSummary = confirmation,
        )
    }

    /**
     * Strips lowercase filler prefixes only (#2689 LOW-1): a capitalised "Called to the Bar anniversary"
     * is a real label and survives. ICU-compatible: no lookbehind, no JVM-only flags.
     */
    private fun stripImportantDateLabelFiller(label: String): String {
        val trimmed = label.trim()
        var cleaned = trimmed
        var previous: String
        do {
            previous = cleaned
            cleaned = IMPORTANT_DATE_LABEL_FILLER_PREFIX.replace(cleaned, "").trim()
        } while (cleaned != previous && cleaned.isNotBlank())
        return cleaned.ifBlank { trimmed }
    }

    private fun canonicalSelfImportantDateLabel(label: String): String? =
        when (label.trim().lowercase(Locale.ENGLISH)) {
            "birthday", "my birthday" -> "birthday"
            "anniversary", "my anniversary" -> "anniversary"
            "wedding anniversary", "my wedding anniversary" -> "wedding anniversary"
            else -> null
        }

    private fun resolveStoredImportantDateLabel(label: String, userName: String?): String {
        val trimmed = label.trim()
        val canonicalLabel = canonicalSelfImportantDateLabel(trimmed) ?: return trimmed
        if (userName.isNullOrBlank()) {
            return if (trimmed.equals(canonicalLabel, ignoreCase = true)) trimmed else canonicalLabel
        }
        return "$userName's $canonicalLabel"
    }

    private fun importantDateLabelCandidates(label: String, userName: String?): List<String> {
        val trimmed = label.trim()
        val canonicalLabel = canonicalSelfImportantDateLabel(trimmed) ?: trimmed
        return linkedSetOf(
            resolveStoredImportantDateLabel(trimmed, userName),
            canonicalLabel,
            trimmed,
        ).toList()
    }

    private fun buildImportantDateConfirmation(
        originalLabel: String,
        storedLabel: String,
        displayDate: String,
    ): String = when (canonicalSelfImportantDateLabel(originalLabel)) {
        "birthday" -> "I'll remember your birthday is $displayDate."
        "anniversary" -> "I'll remember your anniversary is $displayDate."
        "wedding anniversary" -> "I'll remember your wedding anniversary is $displayDate."
        else -> "I'll remember $storedLabel as $displayDate."
    }

    private fun listImportantDates(): SkillResult {
        val today = LocalDate.now()
        val dates = runBlocking { importantDateRepository.getAll() }
        if (dates.isEmpty()) {
            return SkillResult.DirectReply("You haven't taught me any important dates yet.")
        }

        val lines = dates
            .sortedBy { resolveRecurringDate(it.month, it.day, today) }
            .map { "• ${it.label} — ${formatImportantDate(it.month, it.day, it.year)}" }

        return SkillResult.DirectReply(
            "Important dates:\n" + lines.joinToString("\n"),
        )
    }

    /**
     * #2689: deletes only on an exact match (case-insensitive, after filler stripping and self-label
     * canonicalisation). Anything looser asks "Did you mean ...?" or names the candidates and never deletes.
     */
    private fun removeImportantDate(params: Map<String, String>): SkillResult {
        val label = params["label"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return SkillResult.modelHint("remove_important_date", "No label specified")
        val userName = runBlocking { userProfileRepository.getName() }?.trim()?.takeIf { it.isNotBlank() }
        val dates = runBlocking { importantDateRepository.getAll() }

        // Exact repository lookup first, so non-Latin labels and macrons delete exactly (MED-2).
        val repositoryMatch = runBlocking {
            importantDateLabelCandidates(label, userName).firstNotNullOfOrNull { importantDateRepository.findByLabel(it) }
        }
        val exactMatches = repositoryMatch?.let { listOf(it) } ?: matchExactImportantDates(label, userName, dates)
        if (exactMatches.isNotEmpty()) {
            return if (exactMatches.size == 1) {
                deleteImportantDate(label, exactMatches.single())
            } else {
                importantDateAmbiguousReply(exactMatches.map { it.label })
            }
        }

        // Approximate hits never delete. They ask.
        val approximate = matchImportantDates(label, dates).map { it.label }.distinct()
        return when (approximate.size) {
            0 -> importantDateNotFoundReply(label)
            1 -> importantDateDidYouMean(approximate.single())
            else -> importantDateAmbiguousReply(approximate)
        }
    }

    private fun importantDateDidYouMean(label: String): SkillResult =
        SkillResult.DirectReply("Did you mean $label? Say 'remove $label from important dates' to remove it.")

    private fun deleteImportantDate(requested: String, match: ImportantDateEntity): SkillResult {
        val deleted = runBlocking { importantDateRepository.deleteByLabel(match.label) }
        return if (deleted > 0) {
            SkillResult.DirectReply("Removed important date ${match.label}.")
        } else {
            importantDateNotFoundReply(requested)
        }
    }

    private fun importantDateNotFoundReply(label: String): SkillResult =
        SkillResult.DirectReply("I couldn't find a saved date called $label.")

    /** #2689 MED-1: names every candidate and gives a real, routable example phrase (no placeholder). */
    private fun importantDateAmbiguousReply(labels: List<String>): SkillResult {
        val names = if (labels.size == 2) {
            "${labels[0]} and ${labels[1]}"
        } else {
            labels.dropLast(1).joinToString(", ") + " and " + labels.last()
        }
        return SkillResult.DirectReply(
            "I found $names. Which one should I remove? Say, for example, 'remove ${labels.first()} from important dates'.",
        )
    }

    /** Exact: the requested label, its self-label canonical form, and the stored label all compare equal
     * after filler stripping and repository normalisation. Case-insensitive; no substrings. */
    private fun matchExactImportantDates(
        label: String,
        userName: String?,
        dates: List<ImportantDateEntity>,
    ): List<ImportantDateEntity> {
        val requestedKeys = importantDateLabelCandidates(label, userName).mapTo(mutableSetOf(), ::importantDateMatchKey)
        return dates.filter { importantDateMatchKey(it.label) in requestedKeys }
    }

    /** Repository normalisation keeps non-Latin letters and macrons, so it never blanks a label. #2689 MED-2: the
     * key also folds accents (NFD, combining marks dropped) and apostrophes on both sides, so "whanau day" equals
     * "Whānau day" and "mums birthday" equals "Mum's birthday". Still an exact key, never a substring. */
    private fun importantDateMatchKey(raw: String): String {
        // Apostrophes go first, so "Mum's" and "mums" share a key (normalizeLabel only drops "'s" when present).
        val withoutApostrophes = stripImportantDateLabelFiller(raw).replace(Regex("['\u2019]"), "")
        val decomposed = Normalizer.normalize(ImportantDateRepository.normalizeLabel(withoutApostrophes), Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{M}+"), "").replace(Regex("\\s+"), " ").trim()
    }

    /** Approximate candidates for the "Did you mean" reply. Never used to delete (#2689). */
    private fun matchImportantDates(label: String, dates: List<ImportantDateEntity>): List<ImportantDateEntity> {
        val requestedKey = importantDateMatchKey(label)
        if (requestedKey.isBlank()) return emptyList()
        val requestedTokens = requestedKey.split(" ").filter { it.isNotBlank() }
        return dates.filter { scoreImportantDateMatch(requestedKey, requestedTokens, it.label) != null }
    }

    /** Approximate score for one stored label, or null. Whole tokens only: "dan" never matches "jordan". */
    private fun scoreImportantDateMatch(
        requestedKey: String,
        requestedTokens: List<String>,
        storedLabel: String,
    ): Int? {
        val storedKey = importantDateMatchKey(storedLabel)
        if (storedKey.isBlank()) return null
        val storedTokens = storedKey.split(" ").filter { it.isNotBlank() }
        return when {
            requestedTokens.all { it in storedTokens } || storedTokens.all { it in requestedTokens } -> 300
            scoreFuzzyContactTokens(requestedTokens, storedTokens) != null -> 200
            isImportantDateTypoMatch(storedKey, requestedKey) -> 200
            else -> null
        }
    }

    /** Tolerates a single small typo in one token ("gate test days" vs "gate test day") without
     * conflating genuinely different labels ("mum's" vs "dad's"). */
    private fun isImportantDateTypoMatch(storedKey: String, requestedKey: String): Boolean {
        val storedTokens = storedKey.split(" ").filter { it.isNotBlank() }
        val requestedTokens = requestedKey.split(" ").filter { it.isNotBlank() }
        if (storedTokens.size != requestedTokens.size) return false
        var differences = 0
        for ((storedToken, requestedToken) in storedTokens.zip(requestedTokens)) {
            if (storedToken == requestedToken) continue
            differences += 1
            if (differences > 1 || !isImportantDateTypoPair(storedToken, requestedToken)) return false
        }
        return differences == 1
    }

    /** #2689: no prefix rule. A four-letter one-edit pair ("mark"/"mary") is only an approximate hit, never a delete. */
    private fun isImportantDateTypoPair(left: String, right: String): Boolean {
        if (left.length < 3 || right.length < 3) return false
        return left.take(2) == right.take(2) && levenshteinDistance(left, right) <= 2
    }

    // ── Date Diff ─────────────────────────────────────────────────────────────

    /** True for a day said as a calendar date ("20th", "3 January"), not a day word or a weekday (#2698). */
    private fun isCalendarDateWord(raw: String): Boolean {
        val lower = raw.trim().lowercase()
        if (lower in setOf("today", "tonight", "tomorrow", "this evening")) return false
        if (lower.startsWith("this ") || lower.startsWith("next ")) return false
        return DayOfWeek.entries.none { lower == it.name.lowercase() }
    }

    /**
     * The instruction for a dated reminder whose time has passed on that day (#2698): the next occurrence of the date,
     * as an instruction the user can say (there is no yes handler). Null when the date cannot be read.
     */
    private fun passedDateMessage(time: LocalTime, dateRaw: String): String? {
        val next = resolveCalendarDate(dateRaw, Clock.offset(clock, java.time.Duration.ofDays(1))) ?: return null
        val formatted = JandalDateTimeFormat.formatTime(time, DateTimeDisplaySettings.current())
        val dateText = next.format(java.time.format.DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH))
        return "$formatted on the ${dateRaw.trim()} has already passed. Say '$dateText at $formatted' to set it for the next one."
    }

    /**
     * The question for a reminder whose named day has passed (#2698). On today it asks whether tomorrow was meant, so a
     * "today at 9" said after 9 am is not moved on silently. On a later day, which the handler only reaches for a
     * date already past this year, it asks for a later time.
     */
    private fun passedDayMessage(time: LocalTime, isToday: Boolean): String {
        val formatted = JandalDateTimeFormat.formatTime(time, DateTimeDisplaySettings.current())
        return if (isToday) {
            "$formatted today has already passed. Did you mean tomorrow at $formatted?"
        } else {
            "That time has already passed. Did you mean a later time?"
        }
    }

    /** "11:00 pm tonight has passed" with the tomorrow suggestion (#2132). */
    private fun passedTonightMessage(time: LocalTime): String {
        val formatted = JandalDateTimeFormat.formatTime(time, DateTimeDisplaySettings.current())
        return "$formatted tonight has passed. Say 'tomorrow at $formatted' to set it for tomorrow."
    }

    private fun getDateDiff(params: Map<String, String>): SkillResult {
        val targetStr = params["target_date"]?.takeIf { it.isNotBlank() }
            ?: return SkillResult.modelHint("get_date_diff", "No target_date provided")
        val today = LocalDate.now(clock)
        val preferPast = params["direction"] == "since"
        val fromDate = params["from_date"]?.takeIf { it.isNotBlank() }
            ?.let { parseDateString(it) } ?: today
        // #2447: NZ public holidays (King's Birthday, Labour Day, Matariki) are answered offline, before any calendar lookup.
        val holidayAnswer = NzPublicHolidays.answer(targetStr, params["year"], today, preferPast)
        if (holidayAnswer is NzHolidayAnswer.NotSet) {
            val message = "The ${holidayAnswer.holiday.spokenName} date for ${holidayAnswer.year} isn't set yet."
            return SkillResult.DirectReply(message, spokenSummary = message)
        }
        val targetDate = (holidayAnswer as? NzHolidayAnswer.Date)?.date
            ?: parseDateString(targetStr, preferPast = preferPast)
            ?: run {
            val selfDateLabel = canonicalSelfImportantDateLabel(targetStr)
            if (selfDateLabel != null) {
                val message = "I don't know your $selfDateLabel yet. " +
                    "Say \"my $selfDateLabel is 3 June\" and I'll remember it."
                return SkillResult.DirectReply(message, spokenSummary = message)
            }
            val lower = targetStr.lowercase(Locale.ENGLISH)
            if (isLikelyCalendarDateLabel(lower) && !NzPublicHolidays.isRoyalBirthday(lower)) {
                // Only birthday queries read Android Calendar. Other labels get not-found plus Add.
                // A royal birthday (king's / queen's) is not a calendar birthday, so it never reads the calendar.
                if (lower.contains("birthday")) {
                    if (!calendarBirthdayLookup.hasPermission()) {
                        return SkillResult.CapabilityRequired(
                            capabilityKey = CapabilityKey.CalendarLookup,
                            skillName = "get_date_diff",
                            contextParams = mapOf("target_date" to targetStr),
                        )
                    }
                    if (calendarBirthdayLookup.getAllBirthdays().isEmpty()) {
                        return ImportantDateRecovery.calendarNoBirthdaysFailure("get_date_diff", targetStr)
                    }
                    return ImportantDateRecovery.notFoundFailure("get_date_diff", targetStr, searchedCalendar = true)
                }
                return ImportantDateRecovery.notFoundFailure("get_date_diff", targetStr)
            }
            // #2436: an unparseable target is a router miss, not a user-facing error. Hand the original request to
            // the model (as get_weather does for a place it cannot find). The developer string stays in technicalDetail.
            return SkillResult.Failure(
                skillName = "get_date_diff",
                error = "I couldn't work out which date you mean.",
                fallThroughToModel = true,
                technicalDetail = "get_date_diff: could not parse \"$targetStr\"",
            )
        }

        val days = ChronoUnit.DAYS.between(fromDate, targetDate)
        val absDays = Math.abs(days)
        val weeks = absDays / 7
        val remainderDays = absDays % 7
        val targetFormatted = JandalDateTimeFormat.formatDateWithWeekday(targetDate, DateTimeDisplaySettings.current())

        val reply = when {
            days == 0L -> "That's today — $targetFormatted."
            days > 0 -> buildString {
                append("$absDays day${if (absDays != 1L) "s" else ""} from now")
                if (weeks > 0) {
                    append(" ($weeks week${if (weeks != 1L) "s" else ""}")
                    if (remainderDays > 0) append(" and $remainderDays day${if (remainderDays != 1L) "s" else ""}")
                    append(")")
                }
                append(" — $targetFormatted.")
            }
            else -> buildString {
                append("$absDays day${if (absDays != 1L) "s" else ""} ago")
                if (weeks > 0) {
                    append(" ($weeks week${if (weeks != 1L) "s" else ""}")
                    if (remainderDays > 0) append(" and $remainderDays day${if (remainderDays != 1L) "s" else ""}")
                    append(")")
                }
                append(" — $targetFormatted.")
            }
        }
        val primaryText = when {
            days == 0L -> "Today"
            days > 0 -> "$absDays day${if (absDays != 1L) "s" else ""}"
            else -> "$absDays day${if (absDays != 1L) "s" else ""} ago"
        }
        val contextText = when {
            days == 0L -> targetFormatted
            days > 0 -> "Until $targetFormatted"
            else -> "Since $targetFormatted"
        }
        val breakdownText = if (weeks > 0) {
            buildString {
                append("$weeks week${if (weeks != 1L) "s" else ""}")
                if (remainderDays > 0) {
                    append(", $remainderDays day${if (remainderDays != 1L) "s" else ""}")
                }
            }
        } else null
        return SkillResult.DirectReply(
            reply,
            presentation = ToolPresentation.ComputedResult(
                primaryText = primaryText,
                contextText = contextText,
                breakdownText = breakdownText,
            ),
        )
    }

    private fun calculateArithmetic(params: Map<String, String>): SkillResult {
        val expression = params["expression"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return SkillResult.modelHint("calculate_arithmetic", "calculate_arithmetic needs an expression. If the user gave a sum, call again with expression. If they want an app, call run_intent with open_app and app_name. Otherwise ask what to work out.")

        return try {
            val result = ArithmeticExpressionEvaluator.evaluate(expression)
            // pattern:money_arithmetic (#2759): a money sum is written as money, exact to the cent.
            if (params[MoneyArithmetic.OUTPUT_PARAM] == MoneyArithmetic.OUTPUT_MONEY) {
                // A million or more keeps the written "$x.yy" and is spoken with scale words, as the plain path does.
                val spokenMoney = if (result.value.abs() >= ARITHMETIC_MILLION) {
                    val spokenLarge = formatSpokenLargeArithmetic(result.value)
                    val about = if (spokenLarge.rounded.compareTo(result.value) != 0) "about " else ""
                    // formatSpokenLargeArithmetic already keeps a leading "-"; speak it as "minus" once.
                    val spoken = spokenLarge.text.removePrefix("-").let { digits ->
                        if (spokenLarge.text.startsWith("-")) "minus $digits" else digits
                    }
                    "The result is $about$spoken dollars."
                } else {
                    null
                }
                return SkillResult.DirectReply(
                    MoneyArithmetic.reply(result.value, result.isApproximate),
                    spokenSummary = spokenMoney,
                )
            }
            val content = if (result.isApproximate) {
                // An explicit round(x, n) shows its own scale and is not re-rounded (#2761 review).
                val written = if (result.fixedScale != null) {
                    result.value.toPlainString()
                } else {
                    formatApproximateArithmetic(result.value)
                }
                "The result is approximately $written."
            } else {
                "The result is ${result.value.toPlainString()}."
            }
            val spokenSummary = when {
                result.isApproximate -> {
                    // An explicit round(x, n) speaks its own scale instead of re-rounding, but only
                    // between one millionth and one million: below that the speech normaliser hears
                    // a run of "oh"s (exponent style instead), and from one million up it reads 7+
                    // digit runs one digit at a time (scale-word path instead) (#2765 review).
                    val magnitude = result.value.abs()
                    val spoken = when {
                        result.fixedScale != null && magnitude < ARITHMETIC_TINY_LIMIT ->
                            formatSpokenTinyArithmetic(result.value)
                        result.fixedScale != null && magnitude < ARITHMETIC_MILLION ->
                            result.value.toPlainString()
                        else -> formatSpokenApproximateArithmetic(result.value)
                    }
                    "The result is approximately $spoken."
                }
                result.value.abs() >= ARITHMETIC_MILLION -> {
                    // Exact large figures get scale words so the digits are not read one by one (#2761 review).
                    val spokenLarge = formatSpokenLargeArithmetic(result.value)
                    val about = if (spokenLarge.rounded.compareTo(result.value) != 0) "about " else ""
                    "The result is $about${spokenLarge.text}."
                }
                else -> null
            }
            SkillResult.DirectReply(content, spokenSummary = spokenSummary)
        } catch (e: IllegalArgumentException) {
            friendlyFailure("calculate_arithmetic", e.message ?: "Could not evaluate expression", FriendlyFailureReplies::arithmetic)
        }
    }

    // Inexact arithmetic results (#2761). The evaluator's sqrt uses DECIMAL128, so an inexact value can carry
    // 33+ decimal places. Written text: |x| >= 1e9 is a whole number; 1 <= |x| < 1e9 has at most 4 decimal places;
    // |x| < 1 has 4 significant figures. Exact results never reach these functions.
    private fun formatApproximateArithmetic(value: BigDecimal): String {
        val magnitude = value.abs()
        val rounded = when {
            magnitude.signum() == 0 -> return "0"
            magnitude >= ARITHMETIC_WHOLE_NUMBER_LIMIT -> value.setScale(0, RoundingMode.HALF_UP)
            magnitude >= BigDecimal.ONE -> value.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros()
            else -> value.round(MathContext(4, RoundingMode.HALF_UP)).stripTrailingZeros()
        }
        return rounded.toPlainString()
    }

    // Spoken text for inexact results (#2761). Under 1 million: 2 decimal places for |x| >= 1, 3 significant
    // figures below 1. From 1 million up: a scale word with 3 significant figures, so the speech normaliser does not
    // read a long digit run one digit at a time (#2621 review).
    private fun formatSpokenApproximateArithmetic(value: BigDecimal): String {
        val magnitude = value.abs()
        return when {
            magnitude.signum() == 0 -> "0"
            magnitude >= ARITHMETIC_MILLION -> formatSpokenLargeArithmetic(value).text
            magnitude >= BigDecimal.ONE -> {
                val twoDp = value.setScale(2, RoundingMode.HALF_UP)
                if (twoDp.abs() >= ARITHMETIC_MILLION) {
                    formatSpokenLargeArithmetic(value).text
                } else {
                    twoDp.stripTrailingZeros().toPlainString()
                }
            }
            else -> if (magnitude < ARITHMETIC_TINY_LIMIT) {
                formatSpokenTinyArithmetic(value)
            } else {
                value.round(MathContext(3, RoundingMode.HALF_UP)).stripTrailingZeros().toPlainString()
            }
        }
    }

    // Below one millionth a plain string is a run of "oh"s; speak the exponent instead (#2765 review).
    private fun formatSpokenTinyArithmetic(value: BigDecimal): String {
        val rounded = value.round(MathContext(3, RoundingMode.HALF_UP)).stripTrailingZeros()
        val exponent = rounded.precision() - rounded.scale() - 1
        val mantissa = rounded.movePointRight(-exponent)
        return "${mantissa.toPlainString()} times ten to the minus ${-exponent}"
    }

    private data class SpokenLarge(val text: String, val rounded: BigDecimal)

    // 3 significant figures with a scale word: "3.33 billion", "2 million". Trailing zeros are dropped.
    private fun formatSpokenLargeArithmetic(value: BigDecimal): SpokenLarge {
        val rounded = value.round(MathContext(3, RoundingMode.HALF_UP))
        val magnitude = rounded.abs()
        val (exponent, word) = when {
            magnitude >= ARITHMETIC_QUINTILLION -> 18 to "quintillion"
            magnitude >= ARITHMETIC_QUADRILLION -> 15 to "quadrillion"
            magnitude >= ARITHMETIC_TRILLION -> 12 to "trillion"
            magnitude >= ARITHMETIC_BILLION -> 9 to "billion"
            else -> 6 to "million"
        }
        val number = rounded.movePointLeft(exponent).stripTrailingZeros()
        return if (number.abs().toPlainString().length > 6) {
            // A 7+ digit run above the largest scale word is read digit by digit; speak the
            // exponent instead (#2765 review).
            val fullExponent = rounded.precision() - rounded.scale() - 1
            val mantissa = rounded.movePointRight(-fullExponent)
            SpokenLarge("${mantissa.toPlainString()} times ten to the $fullExponent", rounded)
        } else {
            SpokenLarge("${number.toPlainString()} $word", rounded)
        }
    }

    private val ARITHMETIC_WHOLE_NUMBER_LIMIT = BigDecimal("1000000000")
    private val ARITHMETIC_MILLION = BigDecimal("1000000")
    private val ARITHMETIC_BILLION = BigDecimal("1000000000")
    private val ARITHMETIC_TRILLION = BigDecimal("1000000000000")
    private val ARITHMETIC_QUADRILLION = BigDecimal("1000000000000000")
    private val ARITHMETIC_QUINTILLION = BigDecimal("1000000000000000000")
    private val ARITHMETIC_TINY_LIMIT = BigDecimal("1E-6")

    // The model sends from_unit/to_unit as the tool describes, but has also sent from/to and
    // source/target keys (#2176). The first non-blank alias wins.
    private val CONVERT_UNITS_FROM_KEYS = listOf("from_unit", "from", "source_unit", "source", "unit_from")
    private val CONVERT_UNITS_TO_KEYS = listOf("to_unit", "to", "target_unit", "target", "unit_to")

    private fun firstNonBlankParam(params: Map<String, String>, keys: List<String>): String? =
        keys.firstNotNullOfOrNull { key -> params[key]?.trim()?.takeIf { it.isNotBlank() } }

    // The spoken reply is the friendly sentence from FriendlyFailureReplies. The raw message goes to the tool
    // chip and logs (SkillResult.Failure contract, #2176).
    private fun friendlyFailure(
        skillName: String,
        technicalDetail: String,
        friendly: (String) -> String,
    ): SkillResult.Failure = SkillResult.Failure(
        skillName = skillName,
        error = friendly(technicalDetail),
        technicalDetail = technicalDetail,
    )

    private fun convertUnitsFailure(technicalDetail: String): SkillResult.Failure =
        friendlyFailure("convert_units", technicalDetail, FriendlyFailureReplies::unitConversion)

    private fun convertUnits(params: Map<String, String>): SkillResult {
        val value = params["value"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return convertUnitsFailure("No conversion value provided")
        val fromUnit = firstNonBlankParam(params, CONVERT_UNITS_FROM_KEYS)
            ?: return convertUnitsFailure("No source unit provided")
        val toUnit = firstNonBlankParam(params, CONVERT_UNITS_TO_KEYS)
            ?: return convertUnitsFailure("No target unit provided")

        return try {
            val result = UnitConversionEvaluator.convert(value, fromUnit, toUnit)
            val sourceDisplay = result.fromUnit.displayName(result.inputValue)
            val mixedBreakdown = result.mixedUnitBreakdown
            val targetDisplay = result.toUnit.displayName(result.outputValue)
            val content = if (mixedBreakdown != null) {
                val primaryDisplay = mixedBreakdown.primaryUnit.displayName(mixedBreakdown.primaryValue)
                val secondaryDisplay = mixedBreakdown.secondaryUnit.displayName(mixedBreakdown.secondaryValue)
                "${result.inputValue.toPlainString()} $sourceDisplay is approximately ${mixedBreakdown.primaryValue.toPlainString()} $primaryDisplay and ${mixedBreakdown.secondaryValue.toPlainString()} $secondaryDisplay (${result.outputValue.toPlainString()} $targetDisplay)."
            } else if (result.isApproximate) {
                "${result.inputValue.toPlainString()} $sourceDisplay is approximately ${result.outputValue.toPlainString()} $targetDisplay."
            } else {
                "${result.inputValue.toPlainString()} $sourceDisplay is ${result.outputValue.toPlainString()} $targetDisplay."
            }
            val spokenSummary = if (mixedBreakdown != null) {
                val roundedInches = mixedBreakdown.secondaryValue.setScale(1, RoundingMode.HALF_UP).stripTrailingZeros()
                val primaryDisplay = mixedBreakdown.primaryUnit.displayName(mixedBreakdown.primaryValue)
                val secondaryDisplay = mixedBreakdown.secondaryUnit.displayName(roundedInches)
                "${result.inputValue.toPlainString()} $sourceDisplay is approximately ${mixedBreakdown.primaryValue.toPlainString()} $primaryDisplay and ${roundedInches.toPlainString()} $secondaryDisplay."
            } else {
                val rounded = result.outputValue.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros()
                if (result.isApproximate) {
                    "${result.inputValue.toPlainString()} $sourceDisplay is approximately ${rounded.toPlainString()} $targetDisplay."
                } else if (rounded.compareTo(result.outputValue) != 0) {
                    "${result.inputValue.toPlainString()} $sourceDisplay is ${rounded.toPlainString()} $targetDisplay."
                } else {
                    null
                }
            }
            SkillResult.DirectReply(content, spokenSummary = spokenSummary)
        } catch (e: IllegalArgumentException) {
            convertUnitsFailure(e.message ?: "Could not convert units")
        }
    }

    private fun convertCookingMeasure(params: Map<String, String>): SkillResult {
        val amount = params["amount"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return friendlyFailure("convert_cooking_measure", "No cooking conversion amount provided", FriendlyFailureReplies::cookingConversion)
        val fromUnit = params["from_unit"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return friendlyFailure("convert_cooking_measure", "No cooking source unit provided", FriendlyFailureReplies::cookingConversion)
        val ingredient = params["ingredient"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return friendlyFailure("convert_cooking_measure", "No cooking ingredient provided", FriendlyFailureReplies::cookingConversion)
        val toUnit = params["to_unit"]?.trim()?.takeIf { it.isNotBlank() } ?: "g"

        return try {
            val result = cookingConversionService.convert(
                amountRaw = amount,
                fromUnitRaw = fromUnit,
                ingredientRaw = ingredient,
                toUnitRaw = toUnit,
            )
            val roundedOutput = result.outputAmount.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros()
            val sourcePhrase = "${result.inputAmount.toPlainString()} ${result.fromUnit.contentName(result.inputAmount)} ${result.ingredientLabel}"
            val targetPhrase = "${roundedOutput.toPlainString()} ${result.toUnit.contentName(roundedOutput)}"
            val sourceSpoken = "${result.inputAmount.toPlainString()} ${result.fromUnit.spokenName(result.inputAmount)} ${result.ingredientLabel}"
            val targetSpoken = "${roundedOutput.toPlainString()} ${result.toUnit.spokenName(roundedOutput)}"
            val leadVerb = if (
                result.fromUnit.category == CookingConversionService.UnitCategory.VOLUME &&
                    result.toUnit.category == CookingConversionService.UnitCategory.MASS
            ) {
                "weighs"
            } else {
                "is"
            }
            val assumptionSentence = when {
                result.usedIngredientDensity -> buildString {
                    append("This uses the built-in ${result.ingredientLabel} cooking conversion.")
                    if (result.assumptionTexts.isNotEmpty()) {
                        append(' ')
                        append(
                            result.assumptionTexts.joinToString(" and ").replaceFirstChar { char ->
                                if (char.isLowerCase()) char.titlecase(Locale.ENGLISH) else char.toString()
                            },
                        )
                        append('.')
                    }
                    append(" Exact amounts can vary by brand and packing.")
                }
                result.assumptionTexts.isNotEmpty() -> buildString {
                    append("This uses the explicit kitchen-unit assumptions for cooking measures. ")
                    append(
                        result.assumptionTexts.joinToString(" and ").replaceFirstChar { char ->
                            if (char.isLowerCase()) char.titlecase(Locale.ENGLISH) else char.toString()
                        },
                    )
                    append('.')
                }
                else -> ""
            }
            val assumptionMade = result.usedIngredientDensity || result.assumptionTexts.isNotEmpty()
            val approxWord = if (assumptionMade) "approximately " else ""
            val spokenSummary = when {
                result.usedIngredientDensity ->
                    "$sourceSpoken $leadVerb ${approxWord}${targetSpoken} using the built-in ${result.ingredientLabel} cooking conversion."
                result.assumptionTexts.isNotEmpty() ->
                    "$sourceSpoken $leadVerb ${approxWord}${targetSpoken} using the cooking kitchen-unit assumptions."
                else -> "$sourceSpoken $leadVerb ${approxWord}${targetSpoken}."
            }
            val content = if (assumptionSentence.isNotBlank()) {
                "$sourcePhrase $leadVerb ${approxWord}${targetPhrase}. $assumptionSentence"
            } else {
                "$sourcePhrase $leadVerb ${approxWord}${targetPhrase}."
            }
            SkillResult.DirectReply(content, spokenSummary = spokenSummary)
        } catch (e: IllegalArgumentException) {
            friendlyFailure("convert_cooking_measure", e.message ?: "Could not convert cooking measure", FriendlyFailureReplies::cookingConversion)
        }
    }

    private suspend fun convertCurrency(params: Map<String, String>): SkillResult {
        val amount = params["amount"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return friendlyFailure("convert_currency", "No currency amount provided", FriendlyFailureReplies::currencyConversion)
        val fromCurrency = params["from_currency"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return friendlyFailure("convert_currency", "No source currency provided", FriendlyFailureReplies::currencyConversion)
        val toCurrency = params["to_currency"]?.trim()?.takeIf { it.isNotBlank() }
            ?: return friendlyFailure("convert_currency", "No target currency provided", FriendlyFailureReplies::currencyConversion)

        return try {
            val result = currencyConversionService.convert(
                amountRaw = amount,
                fromCurrencyRaw = fromCurrency,
                toCurrencyRaw = toCurrency,
            )
            if (result.fromCurrency.code == result.toCurrency.code) {
                return SkillResult.DirectReply(
                    "${result.inputAmount.toPlainString()} ${result.fromCurrency.code} is ${result.outputAmount.toPlainString()} ${result.toCurrency.code}.",
                )
            }

            val roundedAmount = result.outputAmount.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros()
            val roundedRate = result.rate.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros()
            val rateDate = JandalDateTimeFormat.formatDate(result.rateDate, DateTimeDisplaySettings.current())
            val content = "${result.inputAmount.toPlainString()} ${result.fromCurrency.code} converts to approximately ${roundedAmount.toPlainString()} ${result.toCurrency.code}. 1 ${result.fromCurrency.code} = ${roundedRate.toPlainString()} ${result.toCurrency.code}. This uses the latest ${result.sourceLabel} from $rateDate. Exchange rates are not real-time and may have moved since then."
            val spokenSummary = "${result.inputAmount.toPlainString()} ${result.fromCurrency.code} converts to approximately ${roundedAmount.toPlainString()} ${result.toCurrency.code} at the $rateDate ${result.sourceLabel}."
            SkillResult.DirectReply(content, spokenSummary = spokenSummary)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            friendlyFailure("convert_currency", e.message ?: "Could not convert currency", FriendlyFailureReplies::currencyConversion)
        } catch (e: Exception) {
            // Non-IAE failures are network or IO errors, so the rates really are unavailable.
            friendlyFailure("convert_currency", e.message ?: "Could not convert currency") { FriendlyFailureReplies.CURRENCY_UNAVAILABLE }
        }
    }
    private fun buildListPreview(
        listName: String,
        items: List<ListItemEntity>,
        emptyMessage: String? = null,
    ): ToolPresentation.ListPreview = ToolPresentation.ListPreview(
        title = listName,
        items = items.sortedByDescending { it.createdAt }.map { it.text },
        totalCount = items.size,
        emptyMessage = emptyMessage,
    )

    private fun formatImportantDate(month: Int, day: Int, year: Int?): String {
        if (year != null) return JandalDateTimeFormat.formatDate(LocalDate.of(year, month, day), DateTimeDisplaySettings.current())
        // Without a year, the day and month alone.
        return JandalDateTimeFormat.formatDayMonth(LocalDate.of(2000, month, day), DateTimeDisplaySettings.current())
    }


    /**
     * Parses a date string in various natural formats, including taught important dates and named NZ/common holidays.
     * For dates without a year, resolves either the next or most recent occurrence depending on `preferPast`.
     */
    private fun parseDateString(input: String): LocalDate? = parseDateString(input, preferPast = false)

    private fun parseDateString(input: String, preferPast: Boolean): LocalDate? {
        val s = input.trim()
        val today = LocalDate.now()

        val normalizedRelative = s.lowercase(Locale.ENGLISH)
        when (normalizedRelative) {
            "today" -> return today
            "tomorrow" -> return today.plusDays(1)
        }
        val isNextWeekday = normalizedRelative.startsWith("next ")
        val isThisWeekday = normalizedRelative.startsWith("this ")
        val weekdayName = normalizedRelative.removePrefix("next ").removePrefix("this ").trim()
        val targetWeekday = when (weekdayName) {
            "monday" -> DayOfWeek.MONDAY
            "tuesday" -> DayOfWeek.TUESDAY
            "wednesday" -> DayOfWeek.WEDNESDAY
            "thursday" -> DayOfWeek.THURSDAY
            "friday" -> DayOfWeek.FRIDAY
            "saturday" -> DayOfWeek.SATURDAY
            "sunday" -> DayOfWeek.SUNDAY
            else -> null
        }
        if (targetWeekday != null) {
            return when {
                preferPast && !isNextWeekday -> today.with(TemporalAdjusters.previousOrSame(targetWeekday))
                isThisWeekday && today.dayOfWeek == targetWeekday -> today
                else -> today.with(TemporalAdjusters.next(targetWeekday))
            }
        }

        if (canonicalSelfImportantDateLabel(s) != null) {
            val userName = runBlocking { userProfileRepository.getName() }?.trim()?.takeIf { it.isNotBlank() }
            val stored = runBlocking {
                importantDateLabelCandidates(s, userName)
                    .firstNotNullOfOrNull { candidate -> importantDateRepository.findByLabel(candidate) }
            } ?: return null
            return resolveRecurringDate(stored.month, stored.day, today, preferPast = preferPast)
        }
        runBlocking { importantDateRepository.findByLabel(s) }?.let { stored ->
            return resolveRecurringDate(stored.month, stored.day, today, preferPast = preferPast)
        }
        // Fuzzy fallback for all important dates (handles STT spelling variations, e.g. "Ruben" → "Reuben")
        val normalizedS = ImportantDateRepository.normalizeLabel(s)
        runBlocking { importantDateRepository.getAll() }
            .filter { CalendarBirthdayLookup.labelsPotentiallyMatch(it.label, normalizedS) }
            .maxByOrNull { importantDateMatchScore(it.label, normalizedS) }
            ?.let { stored ->
                return resolveRecurringDate(stored.month, stored.day, today, preferPast = preferPast)
            }
        // A royal birthday ("King's Birthday") is a holiday, not a calendar birthday (#2447).
        if (s.contains("birthday", ignoreCase = true) && !NzPublicHolidays.isRoyalBirthday(s)) {
            // Strip "birthday" / "'s birthday" suffix and try Room DB by name only.
            // Handles "Freya's birthday" when the stored label is "Freya".
            val namePart = ImportantDateRepository.normalizeLabel(
                s.replace(Regex("""\bbirthday\b""", RegexOption.IGNORE_CASE), "").trim(),
            )
            if (namePart.isNotBlank()) {
                runBlocking { importantDateRepository.findByLabel(namePart) }?.let { stored ->
                    return resolveRecurringDate(stored.month, stored.day, today, preferPast = preferPast)
                }
                // Fuzzy Room DB match: handles spelling variations (e.g. "Freya" query → "Freyja" stored label)
                runBlocking { importantDateRepository.getAll() }
                    .filter { CalendarBirthdayLookup.labelsPotentiallyMatch(it.label, namePart) }
                    .maxByOrNull { importantDateMatchScore(it.label, namePart) }
                    ?.let { stored ->
                        return resolveRecurringDate(stored.month, stored.day, today, preferPast = preferPast)
                    }
            }

            calendarBirthdayLookup.findBirthday(s)?.let { birthday ->
                return resolveRecurringDate(birthday.month, birthday.day, today, preferPast = preferPast)
            }

            if (namePart.isNotBlank()) {
                runBlocking { contactAliasRepository.lookup(namePart) }.let { lookup ->
                    (lookup as? AliasLookup.Exact)?.entity ?: (lookup as? AliasLookup.Folded)?.entity
                }?.let { alias ->
                    calendarBirthdayLookup.findBirthday(alias.displayName)?.let { birthday ->
                        return resolveRecurringDate(birthday.month, birthday.day, today, preferPast = preferPast)
                    }
                }
            }
        }

        resolveHolidayDate(s, today, preferPast)?.let { return it }

        parseImportantDateInput(s)?.let { parsed ->
            return if (parsed.year != null) {
                LocalDate.of(parsed.year, parsed.month, parsed.day)
            } else {
                resolveRecurringDate(parsed.month, parsed.day, today, preferPast = preferPast)
            }
        }
        return null
    }

    /** Counts shared tokens between two already-normalized labels for use as a tie-breaker in fuzzy date lookup. */
    private fun importantDateMatchScore(storedLabel: String, queryLabel: String): Int {
        val storedTokens = storedLabel.split(Regex("\\s+")).toSet()
        val queryTokens = queryLabel.split(Regex("\\s+")).toSet()
        return storedTokens.intersect(queryTokens).size
    }

    /**
     * Checks whether an already-unparseable date string looks like it refers to a
     * calendar-backed important date (birthday, anniversary, etc.) rather than a
     * normal parseable date. Only called when [parseDateString] already returned
     * null, so parseable-dates like "25 December" or "next Friday" never reach here.
     */
    private fun isLikelyCalendarDateLabel(lower: String): Boolean {
        return lower.contains("birthday") ||
            lower.contains("anniversary") ||
            lower.contains("important date") ||
            lower.contains("calendar")
    }

    // ── Get System Info ───────────────────────────────────────────────────────

    private fun getSystemInfo(): SkillResult {
        val sb = StringBuilder()
        // Storage
        val stat = android.os.StatFs(android.os.Environment.getDataDirectory().path)
        val totalBytes = stat.totalBytes
        val freeBytes = stat.availableBytes
        val totalGb = totalBytes / (1024.0 * 1024 * 1024)
        val freeGb = freeBytes / (1024.0 * 1024 * 1024)
        sb.append("Storage: %.1f GB free of %.1f GB".format(freeGb, totalGb))
        // RAM
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val memInfo = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val freeRamMb = memInfo.availMem / (1024 * 1024)
        val totalRamMb = memInfo.totalMem / (1024 * 1024)
        sb.append(" | RAM: ${freeRamMb}MB free of ${totalRamMb}MB")
        return SkillResult.DirectReply(sb.toString())
    }

    // ── Save Memory ───────────────────────────────────────────────────────────

    // ── Forget memory (#2581) ─────────────────────────────────────────────

    /**
     * Finds the saved user memories, the chat summaries and the chat messages that match the phrase, and holds them for a
     * yes. Deletes nothing (#2581, #2939, #2954).
     */
    private suspend fun forgetMemory(params: Map<String, String>, route: IntentRoute, sourceMessageIds: List<String>): SkillResult {
        val raw = params["query"].orEmpty()
        forgetMemoryPending.lastOutcome = ForgetOutcome.NOT_ACTED
        val replacement = ForgetReplacement.read(raw)
        if (replacement is ForgetReplacement.TakenBack) {
            forgetMemoryPending.clear()
            return SkillResult.DirectReply(ForgetMemoryReplies.TAKEN_BACK)
        }
        // Only the forget clause is matched: "Forget my old address. My new one is …" forgets the address (#2939).
        val query = ForgetMemoryMatcher.clause(raw)
        if (ForgetMemoryMatcher.tokens(query).isEmpty()) {
            forgetMemoryPending.clear()
            return SkillResult.DirectReply(ForgetMemoryReplies.NO_QUERY)
        }
        if (query.trim().lowercase() == ForgetWording.EVERYTHING) {
            forgetMemoryPending.clear()
            return SkillResult.DirectReply(ForgetMemoryReplies.EVERYTHING)
        }
        (ForgetDateRequest.read(query) as? ForgetDateRequest.Reading.Unclear)?.let {
            forgetMemoryPending.clear()
            return SkillResult.DirectReply(it.reply)
        }
        return try {
            // Without a new value that is really stored, this is a plain forget request (#3051).
            val new = (replacement as? ForgetReplacement.New)?.takeUnless { ForgetDateRequest.read(it.query) is ForgetDateRequest.Reading.Asked }
            val saved = new?.let { saveReplacement(it.memory, route, sourceMessageIds) }
            val savedNote = saved?.let { ForgetMemoryReplies.replaced(it.text) }.orEmpty()
            val newStatements = if (saved == null) ForgetMemoryMatcher.newStatements(raw) else emptyList()
            val plan = (if (saved == null) planForget(query) else planForget(new.query, new = ForgetReplacement.Saved(saved.id, new.value))).copy(newStatements = newStatements)
            if (plan.isEmpty) {
                forgetMemoryPending.clear()
                // The profile can say it in a sentence that says more, which only the user can change (#3009).
                val inProfile = if (plan.specific) ForgetMemoryReplies.inProfile(plan.profileRest(plan.deletion(null))) else ""
                // The request stays out of memory here too, so what else it said is not lost without a word (#3006).
                val notSaved = ForgetMemoryReplies.notSaved(newStatements)
                if (plan.aboutDate) return approximateDateReply(query) ?: SkillResult.DirectReply(ForgetMemoryReplies.NO_DATE + inProfile + notSaved)
                // A one-word phrase with no memory hides nothing: chat messages are not checked, and the reply says so (#2939).
                SkillResult.DirectReply(savedNote + (if (plan.specific) ForgetMemoryReplies.NO_MATCH + inProfile else ForgetMemoryReplies.NEEDS_WHOLE_FACT) + notSaved)
            } else {
                askForget(ForgetAsk(plan), savedNote = savedNote)
            }
        } catch (e: Exception) {
            forgetMemoryPending.clear()
            throw e
        }
    }

    /** Reads what is stored now and works out what [query] would forget (#2954). [before] is the plan last asked about. */
    private suspend fun planForget(query: String, before: ForgetPlan? = null, new: ForgetReplacement.Saved? = before?.replacement): ForgetPlan {
        // Only the user's own facts: the NZ truths and agent identity memories are not forgotten from chat.
        val core = memoryRepository.getAllCoreMemories()
            .filter { it.category == "user" && it.id != new?.id }
            .map { ForgetMemoryCandidate(id = it.id, text = it.content, isCore = true) }
        val episodic = memoryRepository.observeEpisodicMemories().first().map {
            ForgetMemoryCandidate(id = it.id, text = it.content, isCore = false, conversationId = it.conversationId)
        }
        // The request itself is left out by id, so a repeated request or another message cannot match it (#2939). At an
        // answer the pending id is the answer's own, so the request's id comes from the plan that was asked about.
        val answerId = forgetMemoryPending.requestMessageId
        val requestId = if (before == null) answerId else before.requestMessageId
        val messages = memoryRepository.messagesForForgetMatching(excludeMessageId = answerId).filter { it.id != requestId }
        val userName = userProfileRepository.getName()
        val savedDates = importantDateRepository.getAll()
        val dates = datesNamed(query, userName?.trim()?.takeIf { it.isNotBlank() }, savedDates).map(::forgetDate)
        val stored = ForgetStore(core, episodic, messages, ForgetUserName(userName), requestId, dates, savedDates.map(::forgetDate), userProfileRepository.get(), new)
        val plan = withContext(Dispatchers.Default) { ForgetPlanner.plan(query, stored, before) }
        // As on the Memory screen, only the links of a core memory count: a chat summary is linked to its whole chat (#3278).
        val links = plan.memories.filter { it.isCore }.associate { m ->
            m.id to memoryRepository.memoriesToForget(listOf(m.id), emptyList()).filter { it.isCore }.flatMap { it.messageIds }
        }
        return withContext(Dispatchers.Default) { plan.withSources(links, messages) }
    }

    /** The saved dates whose label is exactly what [query] names, with "our" as "my" (#2958). Looser hits are never deleted. */
    private fun datesNamed(query: String, userName: String?, all: List<ImportantDateEntity>): List<ImportantDateEntity> {
        val label = ForgetDateRequest.label(query)
        val mine = if (label.startsWith("our ", ignoreCase = true)) "my " + label.substring(4) else label
        return listOf(label, mine).distinct().flatMap { matchExactImportantDates(it, userName, all) }.distinctBy { it.id }
    }

    private fun forgetDate(date: ImportantDateEntity) =
        ForgetDate(date.id, date.label, formatImportantDate(date.month, date.day, date.year), date.month, date.day)

    /** "Did you mean Mum's birthday?" when only a similar saved date exists, as for "remove …" (#2689). Deletes nothing. */
    private suspend fun approximateDateReply(query: String): SkillResult? {
        val similar = matchImportantDates(ForgetDateRequest.label(query), importantDateRepository.getAll()).map { it.label }.distinct()
        return when (similar.size) {
            0 -> null
            1 -> importantDateDidYouMean(similar.single())
            else -> importantDateAmbiguousReply(similar)
        }
    }

    /** Asks [ask] and holds it for the answer. Deletes nothing. */
    private fun askForget(ask: ForgetAsk, changes: ForgetChanges = ForgetChanges.NONE, savedNote: String = ""): SkillResult {
        forgetMemoryPending.offer(ask)
        forgetMemoryPending.lastOutcome = ForgetOutcome.QUESTION
        memoryRepository.forgetAsked()
        val shown = savedNote + ForgetMemoryReplies.question(ask, changes)
        val spoken = savedNote + ForgetMemoryReplies.question(ask, changes, spoken = true)
        return SkillResult.DirectReply(shown, spokenSummary = spoken.takeIf { it != shown })
    }

    /**
     * Forgets what the last forget_memory question said, profile sentences included, in one Room transaction. Only when the ids given are exactly
     * those held and the hold is still live. The same plan is worked out again from what is stored now; when a yes would
     * take anything the question did not mention, it asks again and deletes nothing (#2954).
     * Reached only through the user's reply in chat, never from the model.
     */
    private suspend fun confirmForgetMemory(params: Map<String, String>): SkillResult {
        forgetMemoryPending.lastOutcome = ForgetOutcome.NOT_ACTED
        val requested = params[ForgetMemoryPending.PARAM_IDS].orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val asked = when (val peeked = forgetMemoryPending.peek(requested)) {
            is ForgetMemoryPending.Hold.Held -> peeked.ask
            ForgetMemoryPending.Hold.Expired -> return SkillResult.DirectReply(ForgetMemoryReplies.EXPIRED)
            ForgetMemoryPending.Hold.None -> return SkillResult.DirectReply(ForgetMemoryReplies.NOTHING_PENDING)
        }
        val choice = params[ForgetMemoryPending.PARAM_CHOICE]?.trim()?.lowercase()
        try {
            val now = planForget(asked.plan.query, before = asked.plan).copy(newStatements = asked.plan.newStatements)
            val notSaved = ForgetMemoryReplies.notSaved(now.newStatements)
            val answer = when (val a = asked.answer(choice, now)) {
                is ForgetAnswer.AskAgain -> return askForget(a.ask, a.changes)
                is ForgetAnswer.Delete -> a
            }
            val deletion = answer.deletion
            forgetMemoryPending.clear()
            if (deletion.isEmpty) {
                // The profile sentence the question quoted says something else now, so it stays (#3009).
                if (asked.deletion.profile.isNotEmpty() && now.profileRest(asked.deletion.copy(profile = emptyList())) != ForgetProfileRest.NONE) {
                    return SkillResult.DirectReply(ForgetMemoryReplies.PROFILE_CHANGED)
                }
                val changed = answer.changedMemories
                return SkillResult.DirectReply(
                    (if (changed == 0) ForgetMemoryReplies.ALREADY_GONE else ForgetMemoryReplies.changedMemories(changed)) + notSaved,
                )
            }
            val dates = deletion.dates.mapNotNull { importantDateRepository.findByLabel(it.label) }
            val (profileEdit, profileRest) = withContext(Dispatchers.Default) { now.profileEdit(deletion) to now.profileRest(deletion) }
            val sourceIds = deletion.memories.flatMap { now.sources[it.id].orEmpty() }.map { it.id }.toSet()
            // Only what was found by its words is offered for deleting. The rest is hidden (#3278).
            val foundByWords = deletion.copy(messages = deletion.messages.filterNot { it.isLinkOnly })
            val toDelete = withContext(Dispatchers.Default) { DeleteMemoriesUseCase.messagesToDelete(now, foundByWords, sourceIds) }
            try {
                memoryRepository.forgetMemoriesAndMessages(
                    coreIds = deletion.memories.filter { it.isCore }.map { it.id },
                    episodicIds = deletion.memories.filterNot { it.isCore }.map { it.id } + deletion.summaries.map { it.row.id },
                    messageIds = deletion.messages.map { it.id },
                    profile = profileEdit,
                    undo = ForgetUndoNote(
                        memoryIds = deletion.memories.map { it.id }.toSet(),
                        summaryIds = deletion.summaries.map { it.row.id }.toSet(),
                        dates = dates,
                        replacement = now.replacement?.let { new -> memoryRepository.getAllCoreMemories().find { it.id == new.id }?.content },
                        messagesToDelete = toDelete,
                    ),
                )
            } catch (e: ForgetProfileChangedException) {
                return SkillResult.DirectReply(ForgetMemoryReplies.PROFILE_CHANGED)
            }
            // The dates list is not in that transaction (it also cancels the date's notification), so a failure is said.
            val datesFailed = runCatching { deletion.dates.forEach { importantDateRepository.deleteByLabel(it.label) } }.isFailure
            forgetMemoryPending.lastOutcome = ForgetOutcome.FORGOTTEN
            return SkillResult.DirectReply(
                ForgetMemoryReplies.forgotten(
                    deletion.memories,
                    deletion.messages.size,
                    deletion.summaries.size,
                    profileRest,
                    unlisted = answer.unlisted,
                    changed = answer.changedMemories,
                    dates = deletion.dates,
                    datesFailed = datesFailed,
                    profileRemoved = deletion.profile,
                ) + notSaved + ForgetMemoryReplies.CAN_UNDO +
                    (if (LockedActionGate.isLockedNow()) "" else ForgetMemoryReplies.canDelete(toDelete.size, of = foundByWords.messages.size)),
            )
        } catch (e: Exception) {
            forgetMemoryPending.clear()
            throw e
        }
    }

    /**
     * Brings back what the last forget removed (#2960). `reply_id` is the message that a bare "undo" follows: only the forget
     * of that reply is undone. On a locked phone the reply says nothing of what is back. Leaving the chat does not stop it
     * halfway: the copy is used up by then, so a saved date that is not back would be lost.
     */
    private suspend fun undoForget(params: Map<String, String>): SkillResult = withContext(NonCancellable) {
        forgetMemoryPending.lastOutcome = ForgetOutcome.NOT_ACTED
        val done = try {
            memoryRepository.undoForget(params[ForgetMemoryPending.PARAM_REPLY_ID])
        } catch (e: Exception) {
            Log.e(TAG, "undoing a forget failed: ${e.javaClass.simpleName}")
            return@withContext SkillResult.DirectReply(ForgetMemoryReplies.UNDO_FAILED)
        } ?: return@withContext SkillResult.DirectReply(ForgetMemoryReplies.NOTHING_TO_UNDO)
        forgetMemoryPending.lastOutcome = ForgetOutcome.UNDONE
        val (datesBack, datesLost) = done.dates.partition { date ->
            try {
                importantDateRepository.restore(date)
            } catch (e: Exception) {
                Log.e(TAG, "saving a date again failed: ${e.javaClass.simpleName}")
                false
            }
        }
        SkillResult.DirectReply(
            ForgetMemoryReplies.undone(done, datesBack.map(::forgetDate), datesLost.map(::forgetDate), showsContent = !LockedActionGate.isLockedNow()),
        )
    }

    /**
     * Saves what takes the place of a forgotten thing (#3051), or returns null when it is not saved: a code nobody asked to keep, a text
     * that needs a question first, or a failure. The reply then says that it isn't saved. The same request twice saves it once.
     */
    private suspend fun saveReplacement(fact: String, route: IntentRoute, sourceMessageIds: List<String>): ForgetMemoryCandidate? {
        val userName = userProfileRepository.getName()
        if (UnaskedSecrets.isIn(fact) || clarificationPromptForSaveMemory(fact, userName) != null) return null
        val content = normaliseSaveContent(fact, userName)
        memoryRepository.getAllCoreMemories().firstOrNull { it.category == "user" && it.content.equals(content, ignoreCase = true) }
            ?.let { return ForgetMemoryCandidate(it.id, it.content, isCore = true) }
        return try {
            ForgetMemoryCandidate(storeMemory(content, route, sourceMessageIds, userName), content, isCore = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "saving the replacement failed", e)
            null
        }
    }

    private suspend fun storeMemory(content: String, route: IntentRoute, sourceMessageIds: List<String>, userName: String?): String {
        val vector = embeddingEngine.embedDocument(content).takeIf { it.isNotEmpty() }
        return memoryRepository.addCoreMemory(
            content = content,
            source = "agent",
            embeddingVector = vector ?: floatArrayOf(),
            origin = savedMemoryOrigin(route),
            sourceMessageIds = sourceMessageIds,
            statesFact = sourceCheck(route, content, userName),
        )
    }

    private fun saveMemory(params: Map<String, String>, route: IntentRoute, sourceMessageIds: List<String>): SkillResult {
        val raw = params["content"]?.takeIf { it.isNotBlank() }
            ?: return SkillResult.modelHint("save_memory", "No content to save")
        return try {
            runBlocking {
                val userName = userProfileRepository.getName()
                clarificationPromptForSaveMemory(raw, userName)?.let { prompt ->
                    return@runBlocking SkillResult.DirectReply(prompt)
                }
                val content = normaliseSaveContent(raw, userName)
                storeMemory(content, route, sourceMessageIds, userName)
                SkillResult.Success("✓ Saved: \"${content.take(100)}\".")
            }
        } catch (e: Exception) {
            Log.e(TAG, "save_memory failed", e)
            SkillResult.unexpected("save_memory")
        }
    }

    /**
     * Normalises first-person possessive pronouns in regex-captured save content.
     * When the QuickIntentRouter intercepts "remember that my X is Y", the LLM is bypassed
     * and has no chance to substitute the user's name. This function does it instead.
     *
     * Only safe transformations are applied:
     * - "my" → "Nick's" (possessive, no conjugation needed)
     * - "I'm" → "Nick is" (safe contraction expansion)
     *
     * Bare "I" is NOT replaced — verb conjugation requires LLM, and those inputs are
     * now excluded from regex routing via the negative lookahead on the remember pattern.
     */
    private fun normaliseSaveContent(raw: String, userName: String?): String =
        com.kernel.ai.core.skills.natives.normaliseSaveContent(raw, userName)

    // ── Set Brightness ────────────────────────────────────────────────────────

    private fun setBrightness(params: Map<String, String>): SkillResult {
        if (!Settings.System.canWrite(context)) {

            return SkillResult.CapabilityRequired(
                capabilityKey = CapabilityKey.ModifySystemSettings,
                skillName = "set_brightness",
                contextParams = params,
            )
        }
        val direction = params["direction"]
        val value = params["value"]?.toIntOrNull()
        val isPercent = params["is_percent"] == "true"
        val currentBrightness = Settings.System.getInt(
            context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128
        )
        val targetBrightness = when {
            value != null && isPercent -> (value.coerceIn(0, 100) * 255 / 100.0).toInt()
            value != null -> value.coerceIn(0, 255)
            direction == "up" -> (currentBrightness + 51).coerceAtMost(255)   // +20%
            direction == "down" -> (currentBrightness - 51).coerceAtLeast(0)  // -20%
            direction == "max" -> 255
            direction == "min" -> 0
            else -> return SkillResult.modelHint("set_brightness", "No brightness value or direction provided")
        }
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, targetBrightness)
        val pct = (targetBrightness * 100 / 255)
        return SkillResult.Success("Brightness set to $pct%")
    }

    private fun resolveDate(dateStr: String): LocalDate? = resolveCalendarDate(dateStr, clock)

    private suspend fun createNote(params: Map<String, String>): SkillResult {
        val rawContent = params["content"]?.trim() ?: params["note"]?.trim() ?: ""
        val title = params["title"]?.trim()?.takeIf { it.isNotBlank() }

        // Reject blank input
        if (rawContent.isBlank()) {
            return SkillResult.Failure("create_note", "Nothing to save")
        }

        val now = System.currentTimeMillis()
        val displayOrder = noteDao.getMaxActiveDisplayOrder() + 1.0
        val note = NoteEntity(
            title = title,
            content = rawContent,
            createdAt = now,
            updatedAt = now,
            displayOrder = displayOrder,
        )

        return try {
            val id = noteDao.insertNote(note)
            if (id == -1L) {
                SkillResult.Failure("create_note", "Failed to create note")
            } else {
                if (title == null) {
                    noteSmartTitleUseCase.schedule(id)
                }
                SkillResult.DirectReply("Note saved.")
            }
        } catch (e: Exception) {
            Log.e(TAG, "create_note failed", e)
            SkillResult.unexpected("create_note")
        }
    }

    private suspend fun listNotes(): SkillResult {
        return try {
            val notes = noteDao.getAllActiveNotes()
            if (notes.isEmpty()) {
                SkillResult.DirectReply("No notes found.")
            } else {
                val display = notes.take(20)
                val summary = display.joinToString("\n") { note ->
                    val snippet = note.content.replace(Regex("\\s+"), " ").trim().take(50)
                    val ellipsis = if (note.content.length > 50) "…" else ""
                    "• ${note.title ?: "Untitled"}: $snippet$ellipsis"
                }
                val footer = if (notes.size > 20) "\n+${notes.size - 20} more" else ""
                SkillResult.DirectReply("Your notes:\n$summary$footer")
            }
        } catch (e: Exception) {
            Log.e(TAG, "list_notes failed", e)
            SkillResult.unexpected("list_notes")
        }
    }
}

/**
 * Day for a reminder that names a time but no day: today while [time] is still ahead of [now],
 * otherwise tomorrow. A time equal to [now] counts as passed.
 */
internal fun defaultReminderDate(time: LocalTime, now: LocalDateTime): LocalDate =
    if (now.toLocalDate().atTime(time).isAfter(now)) now.toLocalDate() else now.toLocalDate().plusDays(1)

/**
 * Parses a time string from the model into a [LocalTime], trying multiple common formats so
 * minor model hallucinations (extra zeros, missing padding, no-colon AM/PM) don't hard-fail.
 *
 * Pre-processing (applied in order):
 *  1. Strip trailing extra digits after HH:mm prefix — "18:0000" → "18:00"
 *  2. Pad a single-digit minute — "09:0" → "09:00", "9:5" → "9:05"
 *  3. Insert ":00" into bare hour+meridiem — "10pm" → "10:00pm", "9am" → "9:00am"
 *
 * Tried in order:
 *   HH:mm        — 18:00  (canonical)
 *   H:mm         — 9:00   (no hour padding)
 *   HH:mm:ss     — 18:00:00
 *   h:mm a       — 6:00 PM
 *   h:mma        — 6:00PM  (no space)
 *   hh:mm a      — 06:00 PM
 *   hh:mma       — 06:00PM
 */
internal fun resolveTime(timeStr: String): LocalTime? {
    val raw = joinSplitMeridiem(timeStr.trim())

    // 0. Expand compact and dotted formats before any other normalisation.
    //    "630am" → "6:30am", "930am" → "9:30am", "9.30 pm" → "9:30pm", "630" → "6:30", "0630" → "06:30"
    // A dotted clock time before a meridiem ("7.30 p.m.") is read with a colon first, so "7:30 p.m." parses (#2536).
    val colonised = Regex("""^(\d{1,2})\.(\d{2})(?!\d)""").replace(raw) { m -> "${m.groupValues[1]}:${m.groupValues[2]}" }
    val expanded = Regex("""^(\d{1,2})[:.]?(\d{2})\s*(am|pm|AM|PM)?$""").replace(colonised) { m ->
        val meridiem = m.groupValues[3]
        "${m.groupValues[1]}:${m.groupValues[2]}${meridiem}"
    }

    // 0b. Recover malformed time strings produced by upstream number flattening.
    //     "36:00" -> "6:30", "37:00" -> "7:30", "80:00" -> "8:00"
    val recovered = recoverMalformedTime(expanded)

    // 1. Strip extra trailing digits after a valid HH:mm prefix (e.g. "18:0000" → "18:00").
    val stripped = Regex("""^(\d{1,2}:\d{2})\d+(.*)$""").replace(recovered) { m ->
        m.groupValues[1] + m.groupValues[2]
    }

    // 2. Pad a single-digit minute value (e.g. "09:0" → "09:00", "9:5" → "9:05").
    val padded = Regex("""^(\d{1,2}):(\d)(?!\d)(.*)$""").replace(stripped) { m ->
        "${m.groupValues[1]}:0${m.groupValues[2]}${m.groupValues[3]}"
    }

    // 3. Normalize dotted meridiem and insert ":00" for bare hour+meridiem — only for valid 12h range (1-12).
    //    Reject "13pm" / "0am" here so we don't produce a string that silently fails later.
    val input = padded
        .replace(Regex("""a\.m\.?|p\.m\.?""", RegexOption.IGNORE_CASE)) {
            it.value.replace(".", "")
        }
        .let { normalized ->
            // \b does not match between a digit and a letter ("9:30am"); text parsing below is case-sensitive.
            Regex("""(?<![A-Za-z])(am|pm)(?![A-Za-z])""", RegexOption.IGNORE_CASE).replace(normalized) {
                it.value.uppercase()
            }
        }
        .let { normalized ->
            Regex("""^(\d{1,2})\s*(AM|PM)$""", RegexOption.IGNORE_CASE).replace(normalized) { m ->
                val h = m.groupValues[1].toIntOrNull() ?: 0
                if (h in 1..12) "${m.groupValues[1]}:00${m.groupValues[2].uppercase()}" else m.value
            }
        }
        .trim()

    val formatters = listOf(
        DateTimeFormatter.ofPattern("HH:mm"),
        DateTimeFormatter.ofPattern("H:mm"),
        DateTimeFormatter.ofPattern("HH:mm:ss"),
        DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.ENGLISH),
        DateTimeFormatter.ofPattern("h:mma", java.util.Locale.ENGLISH),
        DateTimeFormatter.ofPattern("hh:mm a", java.util.Locale.ENGLISH),
        DateTimeFormatter.ofPattern("hh:mma", java.util.Locale.ENGLISH),
    )
    for (fmt in formatters) {
        try {
            return LocalTime.parse(input, fmt)
        } catch (_: DateTimeParseException) { /* try next */ }
    }
    Log.w(TAG, "resolveTime: could not parse (rawLen=${raw.length}, normalizedLen=${input.length})")
    return null
}

private fun recoverMalformedTime(input: String): String {
    val splitMinute = Regex("""^(\d{1,2}):(\d):(\d{2})(\s*(?:am|pm|AM|PM|a\.m\.|p\.m\.))?$""")
    splitMinute.matchEntire(input)?.let { match ->
        val hour = match.groupValues[1].toIntOrNull() ?: return@let
        val minutePrefix = match.groupValues[2].toIntOrNull() ?: return@let
        val trailingTens = match.groupValues[3].toIntOrNull() ?: return@let
        val minute = minutePrefix + trailingTens
        val meridiem = match.groupValues[4]
        if (hour in 1..12 && trailingTens % 10 == 0 && minute in 0..59) {
            return "$hour:${minute.toString().padStart(2, '0')}$meridiem"
        }
    }

    val flattenedThirty = Regex("""^(3[1-9]|4[0-2]):00(\s*(?:am|pm|AM|PM))?$""")
    flattenedThirty.matchEntire(input)?.let { match ->
        val rawHour = match.groupValues[1].toIntOrNull() ?: return@let
        val meridiem = match.groupValues[2]
        val hour = rawHour - 30
        if (hour in 1..12) {
            return "$hour:30$meridiem"
        }
    }

    val flattenedOclock = Regex("""^((?:[3-9]|1[0-2])0):00(\s*(?:am|pm|AM|PM))?$""")
    flattenedOclock.matchEntire(input)?.let { match ->
        val flattenedHour = match.groupValues[1].toIntOrNull() ?: return@let
        val hour = flattenedHour / 10
        val meridiem = match.groupValues[2]
        return "$hour:00$meridiem"
    }

    return input
}

internal fun resolveRecurringDate(month: Int, day: Int, today: LocalDate, preferPast: Boolean = false): LocalDate {
    // A past answer steps back to an earlier leap year, a future answer steps forward, so "since" never names a future date.
    val candidate = dateInYear(month, day, today.year, backward = preferPast)
    return if (preferPast) {
        if (!candidate.isAfter(today)) candidate else dateInYear(month, day, today.year - 1, backward = true)
    } else {
        if (!candidate.isBefore(today)) candidate else dateInYear(month, day, today.year + 1, backward = false)
    }
}

/**
 * [month]/[day] in [year]. 29 February in a year that is not a leap year is the nearest leap year's 29 February (#2698):
 * the next one when [backward] is false, the previous one when it is true. Other impossible dates ("31 April") still throw.
 */
private fun dateInYear(month: Int, day: Int, year: Int, backward: Boolean): LocalDate {
    if (month == 2 && day == 29 && !java.time.Year.isLeap(year.toLong())) {
        var leap = year + if (backward) -1 else 1
        while (!java.time.Year.isLeap(leap.toLong())) leap += if (backward) -1 else 1
        return LocalDate.of(leap, 2, 29)
    }
    return LocalDate.of(year, month, day)
}

/**
 * The next [day] of the month on or after [today], this month or a later one (#2453). Months too short for [day]
 * are skipped. Null only if no month within a year has it.
 */
internal fun nextDayOfMonth(day: Int, today: LocalDate): LocalDate? {
    for (offset in 0L..12L) {
        val month = java.time.YearMonth.from(today).plusMonths(offset)
        if (day > month.lengthOfMonth()) continue
        val date = month.atDay(day)
        if (!date.isBefore(today)) return date
    }
    return null
}

/**
 * The date a named holiday or day means, the next occurrence on or after [today] (the last one when [preferPast]).
 * Null when [s] names none. Shared by the get_date_diff resolver and the calendar date replies (#2453).
 */
internal fun resolveHolidayDate(s: String, today: LocalDate, preferPast: Boolean): LocalDate? {
    val year = today.year
    fun resolveFixedDate(month: Int, day: Int): LocalDate =
        resolveRecurringDate(month, day, today, preferPast = preferPast)

    // #2447: King's Birthday, Labour Day and Matariki. An unset Matariki year returns null.
    (NzPublicHolidays.answer(s, yearWord = null, today = today, preferPast = preferPast) as? NzHolidayAnswer.Date)
        ?.let { return it.date }

    fun nthWeekday(n: Int, dow: java.time.DayOfWeek, month: java.time.Month, y: Int): LocalDate {
        val first = LocalDate.of(y, month, 1)
        val firstMatch = first.with(java.time.temporal.TemporalAdjusters.nextOrSame(dow))
        return firstMatch.plusWeeks((n - 1).toLong())
    }

    fun resolveFloating(month: java.time.Month, nthSunday: Int): LocalDate {
        val candidate = nthWeekday(nthSunday, java.time.DayOfWeek.SUNDAY, month, year)
        return if (preferPast) {
            if (!candidate.isAfter(today)) candidate else nthWeekday(nthSunday, java.time.DayOfWeek.SUNDAY, month, year - 1)
        } else {
            if (!candidate.isBefore(today)) candidate else nthWeekday(nthSunday, java.time.DayOfWeek.SUNDAY, month, year + 1)
        }
    }

    fun resolveEaster(): LocalDate {
        fun easterDate(y: Int): LocalDate {
            val a = y % 19; val b = y / 100; val c = y % 100
            val d = b / 4; val e = b % 4; val f = (b + 8) / 25
            val g = (b - f + 1) / 3; val h = (19 * a + b - d - g + 15) % 30
            val i = c / 4; val k = c % 4; val l = (32 + 2 * e + 2 * i - h - k) % 7
            val m = (a + 11 * h + 22 * l) / 451
            val month = (h + l - 7 * m + 114) / 31
            val day = ((h + l - 7 * m + 114) % 31) + 1
            return LocalDate.of(y, month, day)
        }

        val candidate = easterDate(year)
        return if (preferPast) {
            if (!candidate.isAfter(today)) candidate else easterDate(year - 1)
        } else {
            if (!candidate.isBefore(today)) candidate else easterDate(year + 1)
        }
    }

    when (s.lowercase().replace(Regex("[''`]"), "").trim()) {
        "christmas", "christmas day", "xmas" -> return resolveFixedDate(12, 25)
        "new years day", "new years", "new year", "new year's day", "new year day" ->
            return if (preferPast) {
                if (!LocalDate.of(year, 1, 1).isAfter(today)) LocalDate.of(year, 1, 1) else LocalDate.of(year - 1, 1, 1)
            } else {
                if (!LocalDate.of(year, 1, 1).isBefore(today)) LocalDate.of(year, 1, 1) else LocalDate.of(year + 1, 1, 1)
            }
        "halloween" -> return resolveFixedDate(10, 31)
        "waitangi day", "waitangi" -> return resolveFixedDate(2, 6)
        "anzac day", "anzac" -> return resolveFixedDate(4, 25)
        "valentines day", "valentine's day", "valentines" -> return resolveFixedDate(2, 14)
        "mothers day", "mother's day", "mothers" -> return resolveFloating(java.time.Month.MAY, 2)
        "fathers day", "father's day", "fathers" -> return resolveFloating(java.time.Month.SEPTEMBER, 1)
        "easter" -> return resolveEaster()
    }
    return null
}

/**
 * Resolves a date string to a [LocalDate]. Accepts:
 * - ISO format: `YYYY-MM-DD` (and common variants like `YYYY-M-D`, `D-M-YYYY`, `D/M/YYYY`)
 * - Relative keywords: `today`, `tomorrow`
 * - Day names: `monday`…`sunday`, optionally prefixed with `next` (always skips to next occurrence), and the short forms (`Tues`, `Weds`, `Thur`)
 * - `tonight` (today), `this weekend` (the coming Saturday, or today on a weekend day)
 * - `the 5th` (the next 5th, this month or next), `25/12` (day/month, rolling to next year once past), named holidays (`Christmas`)
 *
 * Returns null if the string cannot be resolved to a valid date.
 */
internal fun resolveCalendarDate(dateStr: String, clock: Clock): LocalDate? {
    val input = dateStr.trim().replace(Regex("""\b(\d{1,2})(?:st|nd|rd|th)\b"""), "$1")
    val normalized = input.lowercase()
    val today = LocalDate.now(clock)

    // Relative keywords. "tonight", "this evening", "this afternoon" and "this morning" are today; the calendar handler
    // has no day-part time default, so
    // without a time it is the date only.
    when (normalized) {
        "today", "tonight", "this evening", "this afternoon", "this morning" -> return today
        "tomorrow" -> return today.plusDays(1)
    }

    // "this weekend" is the coming Saturday, or today on a weekend day (#2453).
    if (normalized == "this weekend") {
        return if (today.dayOfWeek == DayOfWeek.SATURDAY || today.dayOfWeek == DayOfWeek.SUNDAY) today
        else today.with(TemporalAdjusters.next(DayOfWeek.SATURDAY))
    }

    // Day-of-week names with optional "next"/"this" prefix, and the common short forms ("Tues", "Weds", "Thur(s)").
    // "this <day>" returns today if today matches (user means the current week's occurrence).
    // "next <day>" and bare day names always skip to the next future occurrence.
    val isThis = normalized.startsWith("this ")
    val dayName = normalized.removePrefix("next ").removePrefix("this ").trim()
    val targetDow: DayOfWeek? = when (dayName) {
        "monday", "mon" -> DayOfWeek.MONDAY
        "tuesday", "tue", "tues" -> DayOfWeek.TUESDAY
        "wednesday", "wed", "weds" -> DayOfWeek.WEDNESDAY
        "thursday", "thu", "thur", "thurs" -> DayOfWeek.THURSDAY
        "friday", "fri" -> DayOfWeek.FRIDAY
        "saturday", "sat" -> DayOfWeek.SATURDAY
        "sunday", "sun" -> DayOfWeek.SUNDAY
        else -> null
    }
    if (targetDow != null) {
        return if (isThis && today.dayOfWeek == targetDow) today
        else today.with(TemporalAdjusters.next(targetDow))
    }

    // Named holidays, shared with get_date_diff: "Christmas" is the next 25 December (#2453).
    resolveHolidayDate(input, today, preferPast = false)?.let { return it }
    // "Christmas 2027": the holiday in that year. Looked up from 1 January, so the in-year occurrence is returned (#2478).
    Regex("""^(.+?)\s+(\d{4})$""").matchEntire(input)?.let { m ->
        val year = m.groupValues[2].toInt()
        resolveHolidayDate(m.groupValues[1], LocalDate.of(year, 1, 1), preferPast = false)
            ?.takeIf { it.year == year }
            ?.let { return it }
    }

    // "the 5th": the next 5th, this month or next. The ordinal suffix is required, so a bare "5" stays unresolved.
    val ordinal = dateStr.trim().lowercase().removePrefix("the ").trim()
    val ordinalDigits = ordinal.removeSuffix("st").removeSuffix("nd").removeSuffix("rd").removeSuffix("th")
    if (ordinalDigits != ordinal && ordinalDigits.length in 1..2 && ordinalDigits.all { it in '0'..'9' }) {
        val day = ordinalDigits.toInt()
        if (day in 1..31) return nextDayOfMonth(day, today)
    }

    // "25/12": day then month, NZ order, with no year. A date already past this year rolls to next year.
    val slashParts = dateStr.trim().split("/")
    if (slashParts.size == 2 && slashParts.all { it.isNotEmpty() && it.length <= 2 && it.all { c -> c in '0'..'9' } }) {
        return try {
            resolveRecurringDate(month = slashParts[1].toInt(), day = slashParts[0].toInt(), today = today)
        } catch (_: java.time.DateTimeException) {
            null
        }
    }

    // Strict ISO first, then progressively more lenient formats.
    // Year-defaulting formats (no year in string) take the next occurrence, as resolveRecurringDate does (#2453).
    val formatters: List<Pair<DateTimeFormatter, ((java.time.temporal.TemporalAccessor) -> LocalDate)?>> = listOf(
        DateTimeFormatter.ISO_LOCAL_DATE to null,                           // 2026-04-16
        strictYearFormatter("yyyy-M-d") to null,                    // 2026-4-16
        strictYearFormatter("d-M-yyyy") to null,                    // 16-4-2026
        strictYearFormatter("dd-MM-yyyy") to null,                  // 16-04-2026
        strictYearFormatter("d/M/yyyy") to null,                    // 16/4/2026
        strictYearFormatter("M/d/yyyy") to null,                    // 4/16/2026
        strictYearFormatter("yyyy/MM/dd") to null,                  // 2026/04/16
        strictYearFormatter("d MMMM yyyy", java.util.Locale.ENGLISH) to null,  // 20 April 2026
        strictYearFormatter("d MMM yyyy", java.util.Locale.ENGLISH) to null,   // 20 Apr 2026
        strictYearFormatter("MMMM d, yyyy", java.util.Locale.ENGLISH) to null, // April 20, 2026
        strictYearFormatter("MMMM d yyyy", java.util.Locale.ENGLISH) to null,  // April 20 2026
        // No-year variants — this year's date, or next year's once it has passed
        DateTimeFormatter.ofPattern("d MMMM", java.util.Locale.ENGLISH) to
            { t: java.time.temporal.TemporalAccessor ->
                resolveRecurringDate(java.time.Month.from(t).value, java.time.MonthDay.from(t).dayOfMonth, today)
            },
        DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH) to
            { t: java.time.temporal.TemporalAccessor ->
                resolveRecurringDate(java.time.Month.from(t).value, java.time.MonthDay.from(t).dayOfMonth, today)
            },
        DateTimeFormatter.ofPattern("d 'of' MMMM", java.util.Locale.ENGLISH) to
            { t: java.time.temporal.TemporalAccessor ->
                resolveRecurringDate(java.time.Month.from(t).value, java.time.MonthDay.from(t).dayOfMonth, today)
            },
        DateTimeFormatter.ofPattern("MMMM d", java.util.Locale.ENGLISH) to
            { t: java.time.temporal.TemporalAccessor ->
                resolveRecurringDate(java.time.Month.from(t).value, java.time.MonthDay.from(t).dayOfMonth, today)
            },
    )
    // The formats know "March" only, and an answer or a model call can say "5 march" (#2826).
    val monthInCapitals = MONTH_WORD_RE.replace(normalized) { it.value.replaceFirstChar(Char::uppercase) }
    for ((fmt, resolver) in formatters) {
        try {
            val parsed = fmt.parse(monthInCapitals)
            return resolver?.invoke(parsed) ?: LocalDate.from(parsed)
        } catch (_: DateTimeParseException) { /* try next */ }
        catch (_: java.time.DateTimeException) { /* try next */ }
    }
    // "1st of March 2027", "Monday, march 1 2027": the reader of the router, for the whole text only (#3322).
    if (dateStr.none { it.isLetter() }) return null
    return CalendarSlotExtractor.datesWithYear(dateStr, today).singleOrNull()
        ?.takeIf { it.range.first == dateStr.indexOfFirst { c -> !c.isWhitespace() } && dateStr.substring(it.range.last + 1).trim(' ', '.', ',').isEmpty() }?.date
}

private val MONTH_WORD_RE = Regex("""\b[a-z]{3,}""")

/**
 * A date format that reads a year: `uuuu` rather than `yyyy`, in STRICT resolution, so "29 Feb 27" is refused rather
 * than moved to 28 February (#2478).
 */
private fun strictYearFormatter(
    pattern: String,
    locale: java.util.Locale = java.util.Locale.ROOT,
): DateTimeFormatter =
    DateTimeFormatter.ofPattern(pattern.replace("yyyy", "uuuu"), locale)
        .withResolverStyle(java.time.format.ResolverStyle.STRICT)

internal data class ParsedImportantDateInput(
    val month: Int,
    val day: Int,
    val year: Int?,
)

/**
 * Corrects common month name misspellings (e.g. "Jone" → "June", "Febuary" → "February").
 * Uses Levenshtein edit distance on each word-boundary token:
 *  - words < 4 chars: no fuzzy correction (too risky — "day", "of", "the" etc.); an exact month name is
 *    still canonicalised at any length, so a lower-case "may" reads as May (#2741)
 *  - words 4–5 chars: correct only at distance 1; blocklisted common words are excluded
 *  - words ≥ 6 chars: correct at distance ≤ 2
 * Also requires the word to start with the same letter as the matched month.
 *
 * Blocklist guards against the specific false positives identified for short j-words:
 * "junk"→June (dist 1) and "jane"→June (dist 1) are the main risk cases.
 */
internal fun correctMonthSpelling(input: String): String {
    val months = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )
    // Common English words within edit-distance 1 of a month name that must not be corrected.
    // J-initial words (june, july) have the most risk at length 4-5. M-initial words like
    // "marsh", "marco", "marcy" are within dist-1 of "March" but are not blocklisted here
    // because this function is only called on date slot values (e.g. "26th of Marsh"),
    // where those proper nouns would never appear in practice.
    val blocklist = setOf("junk", "jane", "jive", "jibe")

    fun levenshtein(a: String, b: String): Int {
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) dp[i][0] = i
        for (j in 0..b.length) dp[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            dp[i][j] = if (a[i - 1].equals(b[j - 1], ignoreCase = true)) {
                dp[i - 1][j - 1]
            } else {
                1 + minOf(dp[i - 1][j], dp[i][j - 1], dp[i - 1][j - 1])
            }
        }
        return dp[a.length][b.length]
    }

    return input.replace(Regex("""\b([A-Za-z]{3,})\b""")) { match ->
        val word = match.groupValues[1]
        months.firstOrNull { it.equals(word, ignoreCase = true) }?.let { canonicalMonth ->
            return@replace canonicalMonth
        }
        // Fuzzy correction stays at 4+ chars: "May" is the only 3-char month, and 3-char words within
        // distance 1 of it ("map", "man", "mat") are common words, not misspellings (#2741).
        if (word.length < 4) return@replace word
        if (word.lowercase() in blocklist) return@replace word
        val maxDist = if (word.length >= 6) 2 else 1
        val best = months
            .filter { it[0].equals(word[0], ignoreCase = true) }
            .minByOrNull { levenshtein(word, it) }
            ?: return@replace word
        val dist = levenshtein(word, best)
        if (dist in 1..maxDist) best else word
    }
}

/**
 * Canonicalises abbreviated month names to their full form (#2774). The router's important-date value pattern
 * accepts "jan fifth" and "sept 20th", but the MMMM formatters in [parseImportantDateInput] only read full month
 * names, so those dates routed and then failed with "Could not parse date". Each abbreviation is matched as a whole
 * word, with or without a trailing full stop ("Dec. 25"), and only inside [parseImportantDateInput] — a value
 * already routed as a date — so a "jan" or "mar" that is not a month is never rewritten anywhere else. Exact
 * matches only: short words are never fuzzy-corrected here.
 */
internal fun canonicaliseMonthAbbreviations(input: String): String =
    MONTH_ABBREVIATION_RE.replace(input) { match ->
        MONTH_ABBREVIATIONS[match.groupValues[1].lowercase()] ?: match.value
    }

private val MONTH_ABBREVIATIONS = mapOf(
    "jan" to "January",
    "feb" to "February",
    "mar" to "March",
    "apr" to "April",
    "jun" to "June",
    "jul" to "July",
    "aug" to "August",
    "sept" to "September",
    "sep" to "September",
    "oct" to "October",
    "nov" to "November",
    "dec" to "December",
)

/** Whole-word abbreviations only: the trailing `\b` keeps "january", "jane" and "march" out, and the optional full
 * stop reads "Dec. 25". "sept" precedes "sep" so the longer abbreviation wins. ICU-compatible: no lookaround. */
private val MONTH_ABBREVIATION_RE = Regex(
    """\b(jan|feb|mar|apr|jun|jul|aug|sept|sep|oct|nov|dec)\b\.?""",
    RegexOption.IGNORE_CASE,
)

/** The month words a spoken day is next to in a date (#2729). Matched case-insensitively. Shared with the router's
 * important-date value pattern (#2741) so a month-then-spoken-ordinal date routes and parses the same everywhere. */
internal const val DATE_MONTH_WORD =
    "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"

private val SPOKEN_DAY_AT_START = Regex("""(?i)^${SpokenDayOrdinals.PATTERN}(?=\s+(?:of\s+)?$DATE_MONTH_WORD\b|$)""")
private val SPOKEN_DAY_BEFORE_MONTH = Regex("""(?i)\b${SpokenDayOrdinals.PATTERN}(?=\s+(?:of\s+)?$DATE_MONTH_WORD\b)""")
private val SPOKEN_DAY_AFTER_MONTH = Regex("""(?i)\b($DATE_MONTH_WORD)\s+(?:the\s+)?(${SpokenDayOrdinals.PATTERN})(?=\s|$)""")

/**
 * A spoken day ordinal in a date, read as its day number (#2729): at the start ("twentieth of december", "twenty-fifth
 * december"), before a month ("the twentieth of december"), or after a month ("december twenty fifth", "may the
 * twentieth" #2741). Any other word is left as it is, so "first" elsewhere in a date string is not a day.
 */
internal fun normalizeOrdinalWordDatePrefix(input: String): String {
    val atStart = SPOKEN_DAY_AT_START.replace(input) { SpokenDayOrdinals.dayDigits(it.value) }
    val beforeMonth = SPOKEN_DAY_BEFORE_MONTH.replace(atStart) { SpokenDayOrdinals.dayDigits(it.value) }
    return SPOKEN_DAY_AFTER_MONTH.replace(beforeMonth) { "${it.groupValues[1]} ${SpokenDayOrdinals.dayDigits(it.groupValues[2])}" }
}

internal fun parseImportantDateInput(input: String): ParsedImportantDateInput? {
    val sanitized = normalizeOrdinalWordDatePrefix(
        correctMonthSpelling(canonicaliseMonthAbbreviations(input)).trim()
            .replace(Regex("""\b(\d{1,2})(st|nd|rd|th)\b""", RegexOption.IGNORE_CASE), "$1")
            .replace(",", "")
            .replace(Regex("""^(the|a|an)\s+""", RegexOption.IGNORE_CASE), ""),
    )
    val fullDateFormatters = listOf(
        DateTimeFormatter.ISO_LOCAL_DATE,
        DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("d 'of' MMMM yyyy", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("MMMM d yyyy", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("d/M/yyyy"),
        DateTimeFormatter.ofPattern("M/d/yyyy"),
        DateTimeFormatter.ofPattern("d-M-yyyy"),
        DateTimeFormatter.ofPattern("M-d-yyyy"),
    )
    for (formatter in fullDateFormatters) {
        try {
            val date = LocalDate.parse(sanitized, formatter)
            return ParsedImportantDateInput(date.monthValue, date.dayOfMonth, date.year)
        } catch (_: Exception) {
        }
    }

    val partialDateFormatters = listOf(
        DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("d 'of' MMMM", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("MMMM d", Locale.ENGLISH),
    )
    for (formatter in partialDateFormatters) {
        try {
            val monthDay = MonthDay.parse(sanitized, formatter)
            return ParsedImportantDateInput(monthDay.monthValue, monthDay.dayOfMonth, null)
        } catch (_: Exception) {
        }
    }
    return null
}

/**
 * The date a create_calendar_event date reply resolves to, read the way the handler reads it (#2414): the same hint
 * extraction, then the same date resolver. Null when the reply names no date the handler can resolve.
 */
internal fun resolveCalendarDateReply(dateStr: String, clock: Clock): LocalDate? = readCalendarDateReply(dateStr, clock)?.date

/**
 * The date a calendar date reply resolves to on the device clock, or null (#2478). Public only so the app's device
 * tests can reach the resolver, which the app module cannot see as internal.
 */
@androidx.annotation.VisibleForTesting
fun resolveCalendarDateReplyOnDevice(dateStr: String, clock: Clock = Clock.systemDefaultZone()): LocalDate? =
    resolveCalendarDateReply(dateStr, clock)

/**
 * The am or pm of a reply to the calendar am/pm question, as "HH:mm", or null when it is not an answer. Public only so the
 * app's device tests can reach the reader, which the app module cannot see as internal (#2510).
 */
@androidx.annotation.VisibleForTesting
fun calendarAmPmAnswerOnDevice(reply: String, hour: String): String? =
    CalendarSlotExtractor.calendarAmPmAnswer(reply, hour)

/**
 * Leading "a" / "an" / "some" spoken before a list item ("add a bottle brush" → "bottle brush"). Kept when it starts a
 * quantity ("a dozen eggs", "a few apples", "a hundred grams of flour") or when nothing would remain. Internal so the
 * module's androidTest can run the pattern on the Android regex engine (ICU) — see #1968.
 */
internal val ITEM_LEADING_ARTICLE_RE = Regex(
    """^(?:an?|some)\s+(?!(?:dozen|few|couple|lot|bit|little|half|pair|hundred|thousand|quarter|third)\b)(?=\S)""",
    RegexOption.IGNORE_CASE,
)

/** The item text as list adds store it: the leading spoken article removed (#2645). */
internal fun stripLeadingArticle(item: String): String = ITEM_LEADING_ARTICLE_RE.replace(item.trim(), "")

/** #2747 — "to call the vet" names the reminder "call the vet": the leading "to" is spoken framing, not the item. */
internal fun stripLeadingTo(item: String): String = ITEM_LEADING_TO_RE.replace(item.trim(), "")

private val ITEM_LEADING_TO_RE = Regex("""^to\s+(?=\S)""", RegexOption.IGNORE_CASE)

/** #2747 — list names that mean the reminders a removal searches, the to-do list among them. */
private val REMINDER_LIST_NAMES = setOf("reminders", "reminders list", "reminder", "reminder list")

/**
 * #2756 — splits a reminder item into the name and an optional trailing time or day.
 * Returns the name terms and the trailing time/day string (or null if none).
 */
internal fun splitTrailingTimeOrDay(terms: List<String>): Pair<List<String>, String?> {
    if (terms.isEmpty()) return emptyList<String>() to null
    
    // #2756 — split every candidate form, not just the first: the article-stripped form ("call at 7" from
    // "a call at 7") must survive as a name term too.
    val timeDayPattern = Regex(
        """\s+(?:at\s+\d+(?::\d+)?\s*(?:am|pm)?|tomorrow|today|tonight|on\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))\s*$""",
        RegexOption.IGNORE_CASE
    )
    
    var timeDay: String? = null
    val names = terms.map { term ->
        val match = timeDayPattern.find(term)
        if (match == null) {
            term
        } else {
            if (timeDay == null) timeDay = match.value.trim()
            term.substringBeforeLast(match.value).trim()
        }
    }.distinct()
    return if (timeDay == null) terms to null else names to timeDay
}

/**
 * #2756 — checks if a reminder's notification time matches the requested time or day.
 */
internal fun reminderMatchesTime(
    notificationTime: Long,
    requestedTimeOrDay: String,
    now: LocalDate = LocalDate.now(),
): Boolean {
    val reminderDateTime = java.time.Instant.ofEpochMilli(notificationTime)
        .atZone(java.time.ZoneId.systemDefault())
        .toLocalDateTime()
    
    val requested = requestedTimeOrDay.lowercase().trim()
    
    // Check for "at <time>" pattern
    val atTimePattern = Regex("""at\s+(\d+)(?::(\d+))?\s*(am|pm)?""", RegexOption.IGNORE_CASE)
    val timeMatch = atTimePattern.find(requested)
    if (timeMatch != null) {
        val hour = timeMatch.groupValues[1].toInt()
        val minute = timeMatch.groupValues[2].ifEmpty { "0" }.toInt()
        val meridiem = timeMatch.groupValues[3].lowercase()
        
        // #2756 — a bare hour with no am/pm matches the am and the pm hour, the way cancel_alarm does (#2217);
        // an explicit meridiem or a 24-hour hour stays exact.
        val targetHours = when {
            meridiem == "pm" && hour < 12 -> setOf(hour + 12)
            meridiem == "am" && hour == 12 -> setOf(0)
            meridiem.isEmpty() && hour < 13 -> setOf(hour, if (hour == 12) 0 else hour + 12)
            else -> setOf(hour)
        }
        
        return targetHours.contains(reminderDateTime.toLocalTime().hour) && reminderDateTime.toLocalTime().minute == minute
    }
    
    // #2756 — day words compare the reminder's date with the requested day relative to [now].
    if (requested.contains("tomorrow")) return reminderDateTime.toLocalDate() == now.plusDays(1)
    if (requested.contains("today") || requested.contains("tonight")) return reminderDateTime.toLocalDate() == now
    
    // Check for "on <day>" pattern
    val onDayPattern = Regex("""on\s+(monday|tuesday|wednesday|thursday|friday|saturday|sunday)""", RegexOption.IGNORE_CASE)
    val dayMatch = onDayPattern.find(requested)
    if (dayMatch != null) {
        val requestedDay = dayMatch.groupValues[1].lowercase()
        val reminderDay = java.time.Instant.ofEpochMilli(notificationTime)
            .atZone(java.time.ZoneId.systemDefault())
            .dayOfWeek
            .name
            .lowercase()
        return reminderDay == requestedDay
    }
    
    return false
}

/**
 * Bare placeholder phrases that should trigger slot-fill rather than being added verbatim. Includes the
 * post-strip forms "of them/these/those" and "more", so "some of them" and "some more" are caught after the
 * leading article is removed (#2645).
 */
private val ITEM_FILLER_RE = Regex(
    """^(an?\s+item|something|a\s+thing|it|that|this|them|these|those|one|some|of\s+(them|these|those)|more)$""",
    RegexOption.IGNORE_CASE,
)

/**
 * Returns true when the item text looks like a generic placeholder (e.g. "an item", "something") rather than a
 * real item the user wants to add. Length check is intentionally omitted — short real items ("egg", "tea",
 * "oil") must not be blocked. Internal so the module's androidTest can run the pattern on the Android regex
 * engine (ICU) — see #1968.
 */
internal fun isFillerItem(item: String): Boolean {
    val normalized = item.trim().lowercase()
    return ITEM_FILLER_RE.matches(normalized)
}

/** The date and the time of a create call. The time may be inside the date: "tomorrow at 3pm". */
internal fun resolveCalendarSchedule(dateStr: String, explicitTimeStr: String?, clock: Clock): Pair<LocalDate, String?>? {
    // If the model passed a combined ISO datetime as the date param
    // (e.g. "2026-06-06T09:00:00"), split it into date and time so
    // the time component isn't silently discarded.
    // Anchored on ISO date prefix to avoid false matches on natural
    // language like "Sunday at 3:00 p.m."
    val isoTimeMatch = Regex("""^\d{4}-\d{1,2}-\d{1,2}[T ](\d{1,2}:\d{2})""").find(dateStr)
    val cleanedDateStr = if (isoTimeMatch != null) {
        dateStr.replace(Regex("""[T ].*$"""), "")
    } else {
        dateStr
    }
    // The date is read by the same path the date validator uses (#2414), so the two cannot drift apart.
    val reply = readCalendarDateReply(dateStr, clock) ?: return null
    val extractedDateTime = QuickIntentRouter.extractCalendarHints(cleanedDateStr, clock)
    val timeStr = explicitTimeStr
        ?: isoTimeMatch?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
        ?: reply.time
        ?: extractedDateTime["time"]?.takeIf { it.isNotBlank() }
    return reply.date to timeStr
}

/** A create_calendar_event date reply read as a date, and as a time ("HH:mm") when the reply also names one (#2470). */
internal data class CalendarDateReply(val date: LocalDate, val time: String?)

/**
 * Reads a date reply as [resolveCalendarDateReply] does. When the whole reply is not a date ("Tues at 3pm",
 * "tonight 7pm", "25/12 at 3pm"), the time is split off at the first word where the words before it are a date and
 * the words after it are a time, and only the date part goes to [resolveCalendarDate].
 */
internal fun readCalendarDateReply(dateStr: String, clock: Clock): CalendarDateReply? {
    val reply = readCalendarDateReplyUnchecked(dateStr, clock) ?: return null
    // A date before today is refused, so a new event is never made in the past; the slot asks again (#2478).
    return reply.takeIf { !it.date.isBefore(LocalDate.now(clock)) }
}

/** The reply to a calendar event whose date is before today (#2483). Shown to the user and given to the model. */
internal const val CALENDAR_DATE_PASSED = "That date has already passed"

/**
 * The model's time param for a calendar event (#2510). An "H:MM" is 24-hour and is kept as given, so "7:00" stays 07:00
 * even after "breakfast at 7am". A bare hour with no colon ("3") follows the calendar rule: 1 to 7 is pm, 8 to 11 am, 12
 * noon, with a day part near the hour in the user's own text deciding it. An am or pm written straight after the number
 * in the user's text decides it instead: "at 3am" is 03:00, "at 3pm" is 15:00.
 */
internal fun calendarModelTime(raw: String?, userText: String?): String? {
    val r = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (':' in r || r.length > 2 || r.any { !it.isDigit() } || r[0] == '0') return r
    val hour = r.toInt()
    if (hour !in 1..12) return "%02d:00".format(hour)
    when (userText?.let { CalendarSlotExtractor.explicitMeridiemAfterHour(it) }) {
        "am" -> return "%02d:00".format(if (hour == 12) 0 else hour)
        "pm" -> return "%02d:00".format(if (hour == 12) 12 else hour + 12)
    }
    val dayPart = userText?.let { CalendarSlotExtractor.dayPartNearTime(it.lowercase(), r) }
    return (CalendarSlotExtractor.calendarBareHour(r, dayPart) as? CalendarHour.Time)?.hhmm ?: "%02d:00".format(hour)
}

/** The reply to a calendar event whose time is before now (#2510). Shown to the user and given to the model. */
internal const val CALENDAR_TIME_PASSED = "That time has already passed"

/** True when the reply's bare hour is asked for, not guessed: "tonight at 3" (#2510). */
internal fun isAmbiguousCalendarTime(dateStr: String, clock: Clock): Boolean =
    QuickIntentRouter.extractCalendarHints(dateStr.trim(), clock)[CalendarSlotExtractor.AMBIGUOUS_TIME_KEY] == "true"

/** True when the date reply reads as a date that is before today: the one case [readCalendarDateReply] refuses (#2483). */
internal fun isPastCalendarDateReply(dateStr: String, clock: Clock): Boolean =
    readCalendarDateReplyUnchecked(dateStr, clock)?.date?.isBefore(LocalDate.now(clock)) == true

private fun readCalendarDateReplyUnchecked(dateStr: String, clock: Clock): CalendarDateReply? {
    // #3240: read here, so Quick Actions, the chat and the model's own call agree. "In two days" is still asked again (#2982).
    if (dateStr.contains("tomorrow", ignoreCase = true)) RequestedDay.asWeekday(dateStr, clock)?.let { return readCalendarDateReplyUnchecked(it, clock) }
    // Trailing sentence punctuation ("Christmas at midnight.") is not part of the reply.
    val unpunctuated = dateStr.trim().trimEnd { it == '.' || it == ',' || it == '!' || it == '?' }
    val isoTimeMatch = Regex("""^\d{4}-\d{1,2}-\d{1,2}[T ](\d{1,2}:\d{2})""").find(unpunctuated)
    val cleaned = if (isoTimeMatch != null) unpunctuated.replace(Regex("""[T ].*$"""), "") else unpunctuated
    val extracted = QuickIntentRouter.extractCalendarHints(cleaned, clock)
    // "tonight at 3" is asked for the time, not guessed (#2510), so the reply is not read at all.
    if (extracted[CalendarSlotExtractor.AMBIGUOUS_TIME_KEY] == "true") return null
    // "tonight" is a day now, so "tonight at 7" must still read its time: an evening reply with words after the day is
    // split, and a time that is not read ("tonight at 12am") is not a date (#2510).
    val whole = cleaned.trim().lowercase()
    if (whole != "tonight" && whole != "this evening" && hasEveningCue(whole)) {
        splitCalendarDateTimeReply(cleaned, clock)?.let { return it }
        // "Friday this evening" is a day with an evening cue, and its day is read below. An evening word as the day
        // ("tonight at 12am") is not a date when its time is not read.
        if (extracted["date"].let { it == null || hasEveningCue(it) }) return null
    }
    val normalized = extracted["date"]?.takeIf { it.isNotBlank() } ?: cleaned
    resolveCalendarDate(normalized, clock)?.let { return CalendarDateReply(it, null) }
    return splitCalendarDateTimeReply(cleaned, clock)
}

private fun splitCalendarDateTimeReply(reply: String, clock: Clock): CalendarDateReply? {
    val words = reply.trim().split(" ").filter { it.isNotEmpty() }
    for (i in 1 until words.size) {
        val dateWords = words.subList(0, i).joinToString(" ")
        val date = resolveCalendarDate(dateWords, clock) ?: continue
        val time = calendarTimeOfDay(words.subList(i, words.size).joinToString(" "), eveningCue = hasEveningCue(dateWords))
            ?: continue
        return CalendarDateReply(date, time)
    }
    return null
}

/**
 * A time after a date reply as zero-padded "HH:mm", or null when the words are not a clock time or are not asked for.
 * A bare hour follows [CalendarSlotExtractor.calendarBareHour] (#2479, #2510): "tonight at 7" is 19:00, and "tonight at 3"
 * or "tonight at 12" is asked for, not guessed. "noon" and "midnight" are fixed times, but "tonight at noon" and
 * "tonight at midnight" are not guessed either.
 */
private fun calendarTimeOfDay(phrase: String, eveningCue: Boolean): String? {
    val timeText = phrase.trim().lowercase()
        .removePrefix("at ").removePrefix("by ").removePrefix("@").trim()
    if (timeText == "noon" || timeText == "midnight") {
        return when {
            eveningCue -> null
            timeText == "noon" -> "12:00"
            else -> "00:00"
        }
    }
    // A day part before the hour ("afternoon at 3") is read here as the extractor reads it (#2510).
    val words = CalendarSlotExtractor.wordsOf(timeText)
    val leadingPart = words.takeIf {
        it.size >= 3 && it[0] in setOf("morning", "afternoon", "evening", "night") && it[1] in setOf("at", "by")
    }?.get(0)
    val core = if (leadingPart != null) words.drop(2).joinToString(" ") else timeText
    // A year or other long number ("Christmas 2027") is not a clock time.
    if (core.isEmpty() || !core[0].isDigit() || core.takeWhile { it.isDigit() }.length > 2) return null
    // The day part is "tonight" with the evening cue, else the day part before or after the hour.
    val dayPart = if (eveningCue) "tonight" else (leadingPart ?: CalendarSlotExtractor.dayPartEndingTime(core))
    when (val bare = CalendarSlotExtractor.calendarBareHour(core, dayPart)) {
        is CalendarHour.Time -> return bare.hhmm
        CalendarHour.Ask -> return null
        null -> Unit
    }
    val parsed = QuickIntentRouter.parseClockTime(timeText).params
    val hours = parsed["hours"]?.toIntOrNull() ?: return null
    val minutes = parsed["minutes"]?.toIntOrNull() ?: return null
    // With the evening cue, an hour of 12 or 0 (after am/pm) is noon or midnight: "tonight at 12", "tonight at 12am"
    // are not guessed, like "tonight at midnight". Checking the converted hour means no scan for am/pm in the words.
    if (eveningCue && (hours == 0 || hours == 12)) return null
    return "%02d:%02d".format(hours, minutes)
}

/**
 * The date of an alarm (#3003 review): an explicit day is kept as it is. With no day, the time is today if it is still ahead
 * of [now], and tomorrow if it has passed. So "5pm" at 23:30 rings tomorrow at 17:00. Only an explicit "tonight" that has
 * passed is refused, by the caller.
 */
internal fun alarmDateFor(resolvedDate: LocalDate?, time: LocalTime, now: ZonedDateTime): LocalDate {
    resolvedDate?.let { return it }
    val todayAtTime = now.toLocalDate().atTime(time).atZone(now.zone).toInstant()
    return if (todayAtTime.isAfter(now.toInstant())) now.toLocalDate() else now.toLocalDate().plusDays(1)
}
