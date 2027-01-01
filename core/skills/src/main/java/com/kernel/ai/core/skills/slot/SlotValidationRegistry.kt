package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.RouterFrames
import com.kernel.ai.core.skills.SpokenDates
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.natives.resolveCalendarDate
import com.kernel.ai.core.skills.natives.resolveTime
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Central registry of [SlotValidator]s, keyed by `(intentName, slotName)`.
 *
 * Validation rules are registered once at construction time and shared across
 * the slot-fill path ([SlotFillerManager]) and the dispatch path ([NativeIntentHandler]).
 *
 * Adding a new validator for an intent:
 * ```
 * registry.register("my_intent", "my_slot") { _, _, value ->
 *     if (isValid(value)) SlotValidationResult.valid()
 *     else SlotValidationResult.invalid("Please provide a valid value for my_slot.")
 * }
 * ```
 *
 * Extending the registry itself (preferred for launch-relevant families):
 * ```
 * class MyValidator : SlotValidator { ... }
 * // then add to the BUILDERS list in the companion object
 * ```
 */
@Singleton
class SlotValidationRegistry @Inject constructor() {

    private val validators = mutableMapOf<String, SlotValidator>()

    /**
     * Returns the validator registered for `(intentName, slotName)`, or null
     * when no specific validation rules exist (value passes through unchecked).
     */
    fun get(intentName: String, slotName: String): SlotValidator? = validators[key(intentName, slotName)]

    /**
     * Validates [value] against the registered validator for `(intentName, slotName)`.
     * Returns [SlotValidationResult.valid] when no validator is registered.
     */
    fun validate(intentName: String, slotName: String, value: String): SlotValidationResult {
        val validator = get(intentName, slotName) ?: return SlotValidationResult.valid()
        return validator.validate(intentName, slotName, value)
    }

    /**
     * Validates ALL params for [intentName] against registered validators.
     * Returns the first [SlotValidationResult.invalid] result found, or null
     * when every param passes (or has no registered validator).
     *
     * This is the shared entry point for the dispatch guard — used before any
     * [SkillCall.execute] in ChatViewModel to catch invalid already-populated
     * slot values from direct regex matches, recovery-origin intents, and
     * anaphoric references.
     */
    fun validateParams(intentName: String, params: Map<String, String>): SlotValidationResult? {
        for ((slotName, value) in params) {
            // Internal routing params that carry no slot value to validate
            if (slotName == "intent_name" || slotName == "raw_query") continue
            val result = validate(intentName, slotName, value)
            // The message is a question template ("What day is {title} for?"): fill it from the params, as a re-ask does (#2414).
            if (!result.isValid) {
                return result.copy(errorMessage = result.errorMessage?.let { SlotSpec(slotName, it).buildPrompt(params) })
            }
        }
        return null
    }

    /**
     * Register a [SlotValidator] for `(intentName, slotName)`.
     * Overwrites any previously registered validator for the same key.
     */
    fun register(intentName: String, slotName: String, validator: SlotValidator) {
        validators[key(intentName, slotName)] = validator
    }

    private fun key(intentName: String, slotName: String): String = "$intentName\u0000$slotName"

    companion object {
        /**
         * Intents and slots that have registered validators.
         * Called once at construction time to populate the registry.
         */
        private val CONTRACTS = IntentContractRegistry()

        /**
         * The question a structured slot asks: the contract's own prompt, so a re-ask reads the same as the first ask
         * (#2414). [fallback] is for a slot that has no contract (navigate_to is asked from the router).
         */
        private fun question(intentName: String, slotName: String, fallback: String? = null): String =
            CONTRACTS.requiredSlots(intentName)[slotName]?.promptTemplate
                ?: fallback
                ?: error("No question for $intentName.$slotName")

        private fun nameSlot(
            intentName: String,
            slotName: String,
            maxWords: Int = NAME_MAX_WORDS,
            fallback: String? = null,
            acceptsPhoneNumber: Boolean = false,
        ): Triple<String, String, SlotValidator> =
            Triple(
                intentName,
                slotName,
                // A closing full stop or question mark is stripped from a contact only: "Party!" or "Mum." as a list name is kept.
                NameSlotValidator(
                    maxWords = maxWords,
                    question = question(intentName, slotName, fallback),
                    acceptsPhoneNumber = acceptsPhoneNumber,
                    stripClosingPunctuation = slotName == "contact",
                ),
            )

        private const val NAME_MAX_WORDS = 6

        private val REGISTRATIONS: List<Triple<String, String, SlotValidator>> = listOf(
            Triple("set_timer", "duration_seconds", TimerDurationValidator),
            Triple("set_timer", "label", NonEmptyStringValidator("What should I call this timer?")),
            Triple("set_alarm", "time", AlarmTimeValidator),
            Triple("change_alarm", "time", AlarmTimeValidator),
            Triple("add_reminder", "time", ReminderTimeValidator),
            Triple("set_alarm", "day", AlarmDayValidator),
            Triple("get_weather", "location", WeatherLocationValidator),
            // Structured slots with no validator before #2414: a reply the skill cannot use re-asks.
            nameSlot("make_call", "contact", acceptsPhoneNumber = true),
            nameSlot("send_sms", "contact", acceptsPhoneNumber = true),
            nameSlot("send_email", "contact"),
            Triple("create_calendar_event", "date", CalendarDateValidator(question("create_calendar_event", "date"))),
            Triple("save_important_date", "date", ImportantDateValidator(question("save_important_date", "date"))),
            nameSlot("add_to_list", "list_name"),
            nameSlot("create_list", "list_name"),
            nameSlot("open_app", "app_name"),
            nameSlot("navigate_to", "destination", maxWords = 12),
        )
    }

    init {
        REGISTRATIONS.forEach { (intent, slot, validator) ->
            register(intent, slot, validator)
        }
    }
}

// ═══════════════════════════════════════════════════════════════════════════════
// Built-in validators
// ═══════════════════════════════════════════════════════════════════════════════

/**
 * Validates timer duration values.
 *
 * Accepts: positive integers only (already normalised by [SlotSpec.normalizeDurationSlotReply]
 * which parses human-readable forms like "5 minutes", "30 seconds" into total seconds).
 */
object TimerDurationValidator : SlotValidator {
    override fun validate(intentName: String, slotName: String, value: String): SlotValidationResult {
        val trimmed = value.trim()
        if (trimmed.isBlank()) {
            return SlotValidationResult.invalid("How long would you like the timer for?")
        }
        val seconds = trimmed.toIntOrNull()
        if (seconds == null || seconds <= 0) {
            return SlotValidationResult.invalid("Sorry, I didn't understand that duration. How long should the timer be?")
        }
        // Reject obviously impossible durations (e.g. > 24 hours in seconds)
        if (seconds > 24 * 3600) {
            return SlotValidationResult.invalid("Timers can be at most 24 hours. How long should the timer be?")
        }
        return SlotValidationResult.valid()
    }
}

/**
 * Validates non-empty string slots (labels, names, etc.).
 */
class NonEmptyStringValidator(
    private val errorMessage: String,
) : SlotValidator {
    override fun validate(intentName: String, slotName: String, value: String): SlotValidationResult {
        if (value.isBlank()) {
            return SlotValidationResult.invalid(errorMessage)
        }
        return SlotValidationResult.valid()
    }
}

/**
 * Validates the add_reminder time slot (#2413). A reply is valid when [resolveTime] reads it: the same parser the
 * reminder handler uses at dispatch, so a time accepted here is accepted there. A reply it cannot read, such as
 * "Tell me a joke", is an invalid value that counts against the slot's retry cap.
 */
object ReminderTimeValidator : SlotValidator {
    override fun validate(intentName: String, slotName: String, value: String): SlotValidationResult =
        // "20 percent" is not 20:00 (#3012).
        if (resolveTime(value.trim()) != null && ReminderAnswer.isClock(value)) {
            SlotValidationResult.valid()
        } else {
            SlotValidationResult.invalid(ReminderAnswer.question(value))
        }
}

/**
 * Validates alarm time values.
 *
 * Accepts: any string that [QuickIntentRouter.resolveTime] can parse into a valid
 * [LocalTime] — supports "5pm", "7:30", "14:00", "9 o'clock", etc.
 */
object AlarmTimeValidator : SlotValidator {
    // Reuse the same resolution logic as the alarm dispatch path
    private val timeRegex = Regex("""(\d{1,2})(?::(\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?""", RegexOption.IGNORE_CASE)

    override fun validate(intentName: String, slotName: String, value: String): SlotValidationResult {
        val trimmed = value.trim()
        if (trimmed.isBlank()) {
            return SlotValidationResult.invalid("What time should I set the alarm for?")
        }
        // A relative time or a length is never a clock: "in 20 minutes" must not read as 20:00 (#2982 review).
        if (RouterFrames.refusesTimeAnswer(trimmed) || RouterFrames.relativeWhen(trimmed) is RouterFrames.RelativeWhen.Minutes) {
            return SlotValidationResult.invalid("Sorry, I didn't understand that time. What time should the alarm be?")
        }
        val cleaned = trimmed.lowercase()
            .replace(Regex("""\s*(o'clock|oclock)\s*"""), "")
            .trim()
        val match = timeRegex.find(cleaned)
        if (match == null) {
            return SlotValidationResult.invalid("Sorry, I didn't understand that time. What time should the alarm be?")
        }
        val hours = match.groupValues[1].toIntOrNull() ?: return SlotValidationResult.invalid(
            "Sorry, I didn't understand that time. What time should the alarm be?",
        )
        val minutes = match.groupValues[2].toIntOrNull() ?: 0
        val meridiem = match.groupValues[3].replace(".", "").lowercase()
        val computedHours = when {
            meridiem == "pm" && hours < 12 -> hours + 12
            meridiem == "am" && hours == 12 -> 0
            else -> hours
        }
        if (computedHours !in 0..23 || minutes !in 0..59) {
            return SlotValidationResult.invalid("Sorry, I didn't understand that time. What time should the alarm be?")
        }
        return SlotValidationResult.valid()
    }
}

/**
 * Validates alarm day values.
 *
 * Accepts: day names (monday, tuesday, ...) or "today", "tomorrow", a date the alarm handler reads ("2 March 2027", "2 March"),
 * or empty (no day specified). A date that has passed is accepted here: the handler says that it has passed (#3322).
 */
object AlarmDayValidator : SlotValidator {
    private val VALID_DAYS = setOf(
        "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        "mon", "tue", "tues", "wed", "thu", "thur", "thurs", "fri", "sat", "sun",
        "today", "tomorrow",
    )
    private val ISO_DATE = Regex("\\d{4}-\\d{2}-\\d{2}")

    override fun validate(intentName: String, slotName: String, value: String): SlotValidationResult {
        val trimmed = value.trim().lowercase()
        if (trimmed.isBlank()) return SlotValidationResult.valid() // day is optional
        val dayName = trimmed.removePrefix("next ").removePrefix("this ").trim()
        // A held alarm carries its exact date (#3141).
        if (dayName in VALID_DAYS || ISO_DATE.matches(dayName)) return SlotValidationResult.valid()
        val clock = Clock.systemDefaultZone()
        if (SpokenDates.find("on $value", LocalDate.now(clock)).singleOrNull()?.date != null && resolveCalendarDate(value.trim(), clock) != null) {
            return SlotValidationResult.valid()
        }
        return SlotValidationResult.invalid(
            "Sorry, I didn't understand that day. Which day should the alarm be for?",
        )
    }
}

/**
 * Lightweight guard for weather location values.
 *
 * Only rejects clearly unusable input (blank, single non-alpha characters, digits-only
 * postal codes that are unlikely to be valid location names). Most free-text values
 * are passed through — the weather API is better at rejecting bad locations than we are.
 */
object WeatherLocationValidator : SlotValidator {
    override fun validate(intentName: String, slotName: String, value: String): SlotValidationResult {
        val trimmed = value.trim()
        // A courtesy word ("no", "ok", "um") answers nothing, as it does for a name (#2979).
        if (trimmed.isBlank() || COURTESY_REPLY.matches(trimmed)) {
            return SlotValidationResult.invalid("Which city or area would you like the weather for?")
        }
        // Reject single non-letter characters ("?", ".", ",", "1")
        if (trimmed.length <= 1 && !trimmed[0].isLetter()) {
            return SlotValidationResult.invalid("Which city or area would you like the weather for?")
        }
        // Digits-only that look like postal codes are passed through
        // (geocoding APIs handle them). Only reject clearly unusable noise.
        return SlotValidationResult.valid()
    }
}
