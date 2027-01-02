package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.natives.ForgetReplacement
import com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED
import com.kernel.ai.core.skills.natives.SaveRequest
import com.kernel.ai.core.skills.natives.UnaskedSecrets
import com.kernel.ai.core.skills.natives.DATE_MONTH_WORD
import com.kernel.ai.core.skills.natives.ForgetMemoryMatcher
import com.kernel.ai.core.skills.natives.MoneyArithmetic
import com.kernel.ai.core.skills.natives.ScaleWordArithmetic
import com.kernel.ai.core.skills.natives.UNCLEAR_CALENDAR_DAY
import com.kernel.ai.core.skills.natives.parseImportantDateInput
import com.kernel.ai.core.skills.natives.resolveCalendarDate
import android.util.Log
import kotlinx.coroutines.delay
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

import com.kernel.ai.core.skills.natives.CookingConversionService
import com.kernel.ai.core.skills.natives.UnitConversionEvaluator
import com.kernel.ai.core.skills.intent.CalendarSlotExtractor
import com.kernel.ai.core.skills.intent.ExtractionResult
import com.kernel.ai.core.skills.intent.IntentContract
import com.kernel.ai.core.skills.intent.IntentKind
import com.kernel.ai.core.skills.intent.IntentRiskLevel
import com.kernel.ai.core.skills.intent.SpokenDayOrdinals
import com.kernel.ai.core.skills.natives.SaveThat
/** Written-out tens words and tens-plus-unit compounds ("sixty", "forty five", "forty-five") for set_timer. */
internal const val WRITTEN_TENS = "twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety"
internal const val WRITTEN_UNITS = "one|two|three|four|five|six|seven|eight|nine"
private const val WRITTEN_TENS_COMPOUND = """(?:$WRITTEN_TENS)(?:[\s-]+(?:$WRITTEN_UNITS))?"""
internal const val WRITTEN_TEENS = "eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen"

/** A written-out set_timer amount: compounds first, so "forty five" is not cut to "forty". */
internal const val WRITTEN_AMOUNT = """(?:$WRITTEN_TENS_COMPOUND|$WRITTEN_TEENS|ten|$WRITTEN_UNITS|an?)"""

/**
 * A listed room after "the light": "in/at/inside/outside the|my|our <room>". Only these rooms count, so "in the tent",
 * "in the car" and "in the dark" stay the flashlight. ICU-safe: lookahead and `\b` only.
 */
private const val LIGHT_ROOM = """(?:kitchen|bedroom|lounge|living\s+room|bathroom|hallway|hall|garage|office|study|dining\s+room|laundry|porch|garden)\b"""

/** A place: a listed room with an article, or a bare upstairs/downstairs/outside/inside (no article). */
private const val LIGHT_PLACE = """\s+(?:(?:in|at|inside|outside)\s+(?:the|my|our)\s+$LIGHT_ROOM|(?:upstairs|downstairs|outside|inside)\b(?!\s+(?:the|my|our)\b))"""

/** Not followed by a place. A phone is never a listed room, so "in my phone" stays the flashlight. */
private const val LIGHT_NOT_PLACE = """(?!$LIGHT_PLACE)"""

/**
 * #2436: a "when is/when's" target that is a general question, not a date or a stored date label: "the best time to
 * visit", "a good time to go", "it best to visit Japan". Only these shapes are blocked. Any other target still routes
 * to get_date_diff, and NativeIntentHandler falls through to the model when it cannot resolve it. ICU-safe: a
 * lookahead with `\b` only.
 */
private const val WHEN_GENERAL_QUESTION_START =
    """(?!(?:the\s+|a\s+)?(?:best|good|right|ideal|perfect|worst|optimal|nicest)\b|it\b)"""

/** Written-out quantity values for set_timer durations, including the tens words. */
private val WRITTEN_QUANTITY_VALUES: Map<String, Int> = mapOf(
    "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
    "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11,
    "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16,
    "seventeen" to 17, "eighteen" to 18, "nineteen" to 19,
    "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60,
    "seventy" to 70, "eighty" to 80, "ninety" to 90,
)

/** Sums written-out words: "six" → 6, "sixty" → 60, "forty five" / "forty-five" → 45. Null if any word is unknown. */
internal fun writtenQuantity(phrase: String): Int? {
    val words = phrase.split(Regex("[\\s-]+")).filter(String::isNotEmpty)
    if (words.isEmpty()) return null
    var total = 0
    for (word in words) total += WRITTEN_QUANTITY_VALUES[word.lowercase()] ?: return null
    return total
}

/** The "called X" / "named X" label of a written-out timer: the words after the keyword. */
private val WRITTEN_TIMER_LABEL_RE = Regex("""(?:called|named|label(?:l?)ed)\s+(.+)$""", RegexOption.IGNORE_CASE)

/**
 * Tier 2: Fast Intent Layer — pure Kotlin regex + future BERT-tiny zero-shot classifier.
 *
 * Intercepts simple device actions (<30ms) before they reach Gemma-4 E4B (~2s GPU).
 * Two-stage pipeline:
 *   1. Regex exact match (<1ms, 0 memory)
 *   2. BERT-tiny zero-shot similarity (future: ~30ms, ~15MB model)
 *
 * If neither stage matches with sufficient confidence, returns [RouteResult.FallThrough]
 * and the input continues to Tier 3 (E4B).
 */
class QuickIntentRouter(
    private val classifier: IntentClassifier? = null,
    private val similarityThreshold: Float = 0.85f,
    private val intentContractRegistry: com.kernel.ai.core.skills.intent.IntentContractRegistry? = null,
    private val clock: () -> LocalDateTime = { LocalDateTime.now() },
    /** Debug-only bypass of the frame steps (ADR-0023 migration; see [RouterFrames.bypassEnabled]). Default off. */
    private val frameBypass: () -> Boolean = { false },
) {

    /** The router's clock as a [java.time.Clock] for [extractCalendarHints] (#2623: no hidden system clock). */
    private fun calendarClock(): java.time.Clock {
        val zone = java.time.ZoneId.systemDefault()
        return java.time.Clock.fixed(clock().atZone(zone).toInstant(), zone)
    }

    /**
     * Day and time params for a reminder time phrase (#2132), resolved by [reminderScheduleParams].
     * [dayToken] is the day word in the utterance, if any; [input] is the whole utterance, read only
     * for "tonight at <time>" and "this evening by <time>" so "watch tonight's game at 7" is not a cue.
     */
    private fun reminderTimeParams(timePhrase: String, dayToken: String?, input: String): Map<String, String> {
        // The alarm's day-part and clock-idiom reader (#2653, #2654) reads a reminder time too (#2824): "half 3 this arvo" is
        // 15:30, and "arvo" is afternoon. An hour the afternoon cannot place sets no time, so the reminder asks for one.
        val phrase = normalizeAlarmDayPartWords(timePhrase)
        if (unplaceableAfternoonHour(phrase) != null) return emptyMap()
        val day = dayToken?.let(::normalizeDayName)
        val eveningCue = day == "tonight" || hasEveningCue(timePhrase) || eveningCueBeforeTime(input, timePhrase)
        return reminderScheduleParams(phrase, day, eveningCue, clock())
    }

    /**
     * [alarmClockParams] for an alarm or reminder time: [parseAlarmTime] with the midnight shift (#2164). Reminder
     * phrasing keeps this routing (#2142); set_alarm patterns use [alarmTimeParams] instead.
     */
    private fun alarmParams(raw: String): Map<String, String> = alarmClockParams(raw, clock())

    /**
     * [alarmParams] for a reminder-phrased time ("remind me at 7 tonight"): an evening cue reads as pm through
     * [alarmTimeParams] (19:00). Without a cue the legacy reading stays (#2142), except a bare hour, which
     * [isCalendarBareHour] sends to [reminderTimeParams] (owner 17 Dec).
     */
    private fun remindAlarmParams(raw: String): Map<String, String> =
        if (hasEveningCue(raw) || unplaceableAfternoonHour(normalizeAlarmDayPartWords(raw)) != null) {
            alarmTimeParams(raw, clock())
        } else {
            alarmParams(raw)
        }

    /**
     * True for a bare hour in reminder phrasing with no evening cue ("2", "4", "9 am" is not one). Such a time
     * reads by the calendar's rule, through [reminderTimeParams]: "remind me tomorrow at 2" is 14:00, and
     * "remind me at 4" said at 17:00 is 16:00 tomorrow, not 04:00. An afternoon hour it cannot place is not one: the alarm asks (#2824).
     */
    private fun isCalendarBareHour(timePhrase: String): Boolean =
        !hasEveningCue(timePhrase) &&
            unplaceableAfternoonHour(normalizeAlarmDayPartWords(timePhrase)) == null &&
            bareHourIn(timePhrase, evening = false) != null

    /** [reminderTimeParams] for a bare hour, with the hours and minutes keys the set_alarm params have always carried. */
    private fun calendarBareHourParams(timePhrase: String, dayToken: String?, input: String): Map<String, String> {
        val params = reminderTimeParams(timePhrase, dayToken, input)
        val clock = params["time"]?.split(":")?.map { it.toInt() } ?: return params
        return params + mapOf("hours" to clock[0].toString(), "minutes" to clock[1].toString())
    }

    // ── Result types ──────────────────────────────────────────────────────────

    sealed class RouteResult {
        /** Regex matched with certainty — execute directly. */
        data class RegexMatch(
            val intent: MatchedIntent,
        ) : RouteResult()

        /** BERT-tiny matched above threshold — execute (with optional confirmation). */
        data class ClassifierMatch(
            val intent: MatchedIntent,
            val confidence: Float,
            val needsConfirmation: Boolean,
        ) : RouteResult()

        /**
         * No match — fall through to E4B.
         *
         * A frame that hands the turn to the model sets [frame] (ADR 0023, PR 2a). A framed fall-through never has a
         * [bestGuess]. The caller then makes it a non-tool turn and refuses mutating tool calls (see FramedTurnGate).
         * [handOff] is the text the model receives in place of [input] (null means [input]). [handOffNote] says in plain
         * words what already ran or is waiting. [framedIntents] are the intents that the framed payloads read to; a tool
         * call to one of them is refused for the turn.
         */
        data class FallThrough(
            val input: String,
            val bestGuess: MatchedIntent? = null,
            val bestConfidence: Float = 0f,
            val frame: FallThroughFrame? = null,
            val handOff: String? = null,
            val handOffNote: String? = null,
            val framedIntents: Set<String> = emptySet(),
            /** #2703: a command with a condition that is not here yet. The chat asks [Later.question]; the model gets nothing. */
            val later: Later? = null,
            /** #3157: the whole reply to a request to cancel all alarms or timers that is not plain. Nothing runs and the model is not asked. */
            val refusedCancel: String? = null,
        ) : RouteResult() {
            init {
                require(frame == null || bestGuess == null) { "a framed fall-through has no best guess" }
            }
        }

        /** #2703: a yes to [question] routes [action], the user's command without its condition. [intent] is what it reads as. */
        data class Later(val action: String, val question: String, val intent: MatchedIntent)

        /**
         * Regex matched but a required parameter is absent — pause execution and ask the user
         * to supply the missing slot before the intent can be dispatched.
         */
        data class NeedsSlot(
            val intent: MatchedIntent,
            val missingSlot: com.kernel.ai.core.skills.slot.SlotSpec,
        ) : RouteResult()

        /**
         * ADR 0023 step 2 (owner decision D1: do both): a joined request, two or three clauses in the order said. Each
         * clause carries its own result, as if said alone. Clauses that fall through or classify are handed to the model
         * together as [handOff]. The chat runs the rest in order (ClauseTurnRunner). Clauses never nest.
         *
         * #2956, #3167: the router sets [handOff] for "remember X. <something else>" and for "turn off the torch. <something
         * else>": the model answers it beside the clauses. A
         * request that was taken back has no clause at all, only its [skipped] line.
         *
         * [skipped] holds the texts of the negated clauses that were dropped ("don't cancel the alarm"). They never run;
         * chat says so in the reply ("I won't cancel the alarm."). A single clause with a skipped part is still a Clauses
         * (coordinator decision, 18 Dec 2026, PR #2730), so that note reaches the reply; its one clause runs as it would alone.
         */
        data class Clauses(
            val input: String,
            val clauses: List<Clause>,
            val handOff: FallThrough?,
            val skipped: List<String> = emptyList(),
            /** The memory the user took back in this turn (#2956). It is not saved, and the model may not save it either. */
            val takenBack: String? = null,
        ) : RouteResult() {
            data class Clause(val text: String, val result: RouteResult)

            /** The whole reply, when nothing runs and the model has nothing to answer ("Cancel my alarm. No, don't.", #3007). */
            val replyOnly: String?
                get() = if (clauses.isEmpty() && handOff == null) skipped.joinToString(" ") { wontLine(it) } else null

            /** #3031: the part that calls an emergency number or service, or null. */
            val emergencyCall: RegexMatch?
                get() = clauses.firstNotNullOfOrNull { clause -> (clause.result as? RegexMatch)?.takeIf { isEmergencyCall(it.intent) } }

            /** #3064: what the reply to [emergencyCall] adds, because nothing else of the sentence ran. */
            val emergencyNote: String?
                get() = if (emergencyCall == null || skipped.isEmpty()) null else skipped.joinToString(" ") { wontLine(it) }

            init {
                require(clauses.size <= MAX_CLAUSES) { "a joined request has at most $MAX_CLAUSES clauses" }
                require(clauses.size >= 2 || skipped.isNotEmpty() || (clauses.size == 1 && handOff != null)) {
                    "fewer than two clauses are a joined request only with a skipped part or a hand-off"
                }
                require(clauses.none { it.result is Clauses }) { "clauses never nest" }
                require(handOff == null || handOff.bestGuess == null) { "a hand-off has no best guess" }
            }

            companion object {
                const val MAX_CLAUSES = 3
            }
        }
    }

    data class MatchedIntent(
        val intentName: String,
        val params: Map<String, String>,
        val source: String = "regex",
    )

    /**
     * The frame verdict of a framed fall-through (ADR 0023, "Framed fall-through"). The names match the golden table's
     * `frame` values.
     */
    /**
     * `BareListItem` (#2850): "add party pies" names no list. Nothing runs and the turn is not a tool turn, so the model
     * cannot open an app for it.
     *
     * `BesideCommand` (#3167): what was said after a clear command that runs. It may be someone else's words. Only the hand-off
     * of a [RouteResult.Clauses] has it.
     */
    enum class FallThroughFrame { Negation, Statement, Question, Message, Conditional, UnsafeClauses, BareListItem, BesideCommand }

    /** What a routed text is (ADR 0023, "Re-routing a payload"). */
    enum class PayloadKind { UserTurn, PreviousTurn, MemoryContent }


    interface IntentClassifier {
        data class Classification(val intentName: String, val confidence: Float)
        fun classify(input: String): Classification?
        /**
         * Returns true when the classifier is fully initialised and ready to classify.
         * Defaults to true for classifiers without async init requirements.
         */
        fun isReady(): Boolean = true
        /**
         * Returns true when the classifier has failed to initialise and will never become ready.
         * Guards against burning the full `awaitClassifierReady` timeout on permanently
         * unavailable classifiers (e.g. missing model assets).
         */
        fun isFailed(): Boolean = false
    }

    // ── Intent prefix normalisation ───────────────────────────────────────────

    /** #2551 — [input] without its leading app-name lead. Internal so the JVM tests can pin the rule directly. */
    internal fun stripWakeLead(input: String): String = stripAppNameLead(input)

    private val SMART_HOME_TIMER_DEVICE_RE = Regex("""\b(?:timers?|alarms?|countdowns?)\b""", RegexOption.IGNORE_CASE)
    private val SMART_HOME_VERB_DEVICE_RE = Regex("""^(?:shut|turn|switch)\s+(?:on|off|the|my|a)\b""", RegexOption.IGNORE_CASE)

    private val IMPORTANT_DATE_ALIAS_RE = Regex(
        """(?:favourite|favorite|special)\s+(?:date|day)(?=\s+for\b|\s+\d|\s+[A-Za-z]{3,}\s+\d|\s*$)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * NZ-accent STT mishearing correction — applied to [route] input before regex pattern
     * matching only. NOT fed to the classifier to avoid corrupting its input distribution.
     *
     * Root cause: the NZ short-front vowel /æ/ in "a" is heard by STT as a schwa or /ɛ/,
     * which Whisper/Google STT commonly encodes as "-er". So "save a note" → "saver note",
     * "make a note" → "maker note", etc. The regex matches verb+"er" immediately before a
     * common command noun and restores the elided article.
     *
     * Scope: only command-verb stems + immediately adjacent command nouns — avoids clobbering
     * legitimate words like "saver", "maker", "creator" in non-command contexts.
     */
    /**
     * NZ-accent STT mishearing correction — applied to [route] input before regex pattern
     * matching only. NOT fed to the classifier to avoid corrupting its input distribution.
     *
     * Root cause: the NZ short-front vowel /æ/ in "a" is heard by STT as a schwa, which
     * Whisper/Google STT encodes as an "-er" suffix on the preceding verb. The verb's trailing
     * "e" is elided before the suffix (English "-er" agentive morphology), giving:
     *   "save a note" → "saver note"
     *   "make a note" → "maker note"
     *   "take a note" → "taker note"
     *
     * The regex matches the mishearing forms (verb stem + "er") immediately before a command
     * noun and replaces them with "verb a ". Stems are enumerated explicitly to avoid matching
     * legitimate words ("writer", "adder", "starter") in non-command contexts.
     *
     * The lookahead covers common command nouns so the correction never fires mid-sentence.
     */
    private val STT_NZ_MISHEARING_RE = Regex(
        """\b(sav|mak|tak|creat|jot|writ|add|record)er\s+(?=(?:a\s+)?(?:note|list|memo|reminder|voice\s+memo)\b)""",
        RegexOption.IGNORE_CASE,
    )

    // #2374 — STT puts a pause comma after the command head: "Turn off, do not disturb.", "Set a timer, 10 minutes.".
    // Anchored to the start so commas inside lists or chat ("add apples, bananas") are untouched. The lookahead keeps
    // the comma when a second comma, semicolon, or sentence stop follows a correction or compound ("Turn off, actually,
    // never mind.", "Turn on, the torch. And set a timer."), so those keep their old routing. A trailing polite word
    // ("please", "thanks", "thank you") is allowed. Regex path only.
    private val STT_COMMAND_PAUSE_COMMA_RE = Regex(
        """^((?:turn|switch|put|shut)\s+(?:on|off)|set\s+(?:(?:a|an|the)\s+)?timer),\s*(?=[^,;.?!]*(?:,\s*(?:please|thanks|thank\s+you))?[.?!]*\s*$)""",
        RegexOption.IGNORE_CASE,
    )

    // #3177 — a clock's name and its length or time with a pause between them: "Egg timer, 6 minutes", "Alarm - 7am",
    // "10 minutes, pasta timer". The pause mark (comma, dash, colon, full stop) is read as a space, so the phrase routes as
    // it does without the mark. The whole input must be the name, the mark and the amount: a name holds no determiner,
    // pronoun or form of "be", so "I bought an egg timer, 6 minutes later it broke" is not one. An alarm with a day after
    // its time is not one either: the short alarm patterns would drop the day. Regex path only.
    private val CLOCK_PAUSE = """\s*(?:[,:;\u2026\u2013\u2014-]|\.{1,3})\s*"""
    private val CLOCK_PAUSE_NAME =
        """(?:(?:set|start|create|make)\s+)?(?:(?:an?|my|the)\s+)?(?:(?!(?:an?|the|my|our|your|his|her|their|its|this|that|i|we|you|he|she|it|they|is|was|are|were|be|no|not)\b)\p{L}[\p{L}'-]*\s+){0,3}"""
    private val CLOCK_PAUSE_LENGTH = """\d+(?:\s*|-)(?:hours?|hrs?|minutes?|mins?|seconds?|secs?|h|m|s)"""
    private val CLOCK_PAUSE_TIME = """\d{1,2}(?::\d{2})?\s*(?:am|pm)"""
    private val CLOCK_PAUSE_END = """(?:,?\s*(?:please|thanks|thank\s+you|cheers|ta))?[.!]*\s*$"""
    private val CLOCK_NAME_PAUSE_RE = Regex(
        """^($CLOCK_PAUSE_NAME(?:timer|countdown))$CLOCK_PAUSE(?=$CLOCK_PAUSE_LENGTH(?:\s+(?:and\s+)?$CLOCK_PAUSE_LENGTH)?$CLOCK_PAUSE_END)""" +
            """|^(${CLOCK_PAUSE_NAME}alarm)$CLOCK_PAUSE(?=$CLOCK_PAUSE_TIME$CLOCK_PAUSE_END)""" +
            """|^($CLOCK_PAUSE_LENGTH)$CLOCK_PAUSE(?=$CLOCK_PAUSE_NAME(?:timer|countdown)$CLOCK_PAUSE_END)""" +
            """|^($CLOCK_PAUSE_TIME)$CLOCK_PAUSE(?=${CLOCK_PAUSE_NAME}alarm$CLOCK_PAUSE_END)""",
        RegexOption.IGNORE_CASE,
    )

    // #2567 — "don't forget to remind me to X", "remember to remind me to X" and "don't let me forget to X" are reminders.
    // The regex path reads them as "remind me to X" so the reminder patterns take the task and the time. "don't forget
    // to buy milk" has no remind-me head, so it stays a memory. A forgotten wake-up or get-up reads as the plain form
    // does, so it falls through like "remind me to wake up at 6".
    private val FORGET_TO_REMIND_RE = Regex(
        """^((?:please\s+)?)(?:(?:don't|do not)\s+(?:let\s+me\s+)?forget|remember)\s+to\s+(remind\s+me\b.*)""",
        RegexOption.IGNORE_CASE,
    )
    private val LET_ME_FORGET_RE = Regex(
        """^((?:please\s+)?)(?:don't|do not)\s+let\s+me\s+forget\s+(?:to|about)\s+(.+)""",
        RegexOption.IGNORE_CASE,
    )
    private val REMIND_TASK_PREFIX_RE = Regex("""^remind\s+me\s+(?:to\s+|about\s+)?""", RegexOption.IGNORE_CASE)

    // #2567 — a cancel, remove, delete, stop or turn-off of an alarm or timer is never rewritten into a reminder.
    private val CANCEL_ALARM_OR_TIMER_TASK_RE = Regex(
        """^(?:cancel|remove|delete|stop|turn\s+off|switch\s+off|clear|dismiss)\b.*\b(?:alarms?|timers?)\b""",
        RegexOption.IGNORE_CASE,
    )

    // #2582 — a remind-me whose task stops, cancels, clears, dismisses, deletes or switches off an alarm or timer
    // ("remind me to cancel the alarm for 7", "remember to remind me to stop the timer"). The reminder patterns would
    // take the task as a reminder and the cancel patterns would stop a running timer, so the whole input falls through
    // to the model. Checked before every rule, so no alarm, timer or reminder pattern can claim it.
    private val REMIND_CANCEL_TASK_RE = Regex(
        """^(?:(?:remember|(?:don't|do\s+not)\s+forget)\s+to\s+)?remind\s+(?:me|us)\b.*\b(?:cancel|stop|clear|dismiss|delete|remove|turn\s+off|switch\s+off)\b.*\b(?:alarms?|timers?)\b""",
        RegexOption.IGNORE_CASE,
    )
    // #2607 — the same guard for the "set a reminder to", "remember to" and "remember that" leads: "set a reminder to
    // cancel the alarm for 7" and "remember to stop the timer" never run an alarm or timer command. "remember …" still
    // reaches its save_memory pattern, the same as any other "remember to X".
    private val REMEMBER_CANCEL_TASK_RE = Regex(
        // The stop verb must act directly on the alarm or timer: between the verb and the noun there is no comma, no
        // full stop, no semicolon and no "and" ("remember to clear the table and set a timer" is not a stop). A split
        // form ("switch the timer off", "turn the alarm off") puts the noun before "off", so it has its own branch.
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?(?:please\s+)?(?:(?:set|add|create|make)\s+(?:me\s+)?(?:an?\s+)?reminders?\b|remember\s+(?:to|that)\b).*?(?:(?:cancel|stop|clear|dismiss|delete|remove|turn\s+off|switch\s+off)\b(?:(?!\band\b)[^,;.])*?\b(?:alarms?|timers?)\b|(?:turn|switch)\b(?:(?!\band\b)[^,;.])*?\b(?:alarms?|timers?)\b(?:(?!\band\b)[^,;.])*?\boff\b|(?:turn|switch)\s+(?:[^\s,;.]+\s+){1,3}?off\b(?:(?!\band\b)[^,;.])*?\b(?:alarms?|timers?)\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val REMIND_CANCEL_BLOCKED_INTENTS =
        setOf("set_alarm", "cancel_alarm", "cancel_timer", "cancel_timer_named", "set_timer")

    /** #2567 — the regex-path rewrite of a forgotten reminder; any other text is returned unchanged. */
    private fun forgetToReminderRewrite(text: String): String {
        // #2582 — a remind-me cancel task is rewritten too: the remind-cancel guard keeps its cancel patterns from claiming it.
        FORGET_TO_REMIND_RE.matchEntire(text)?.let {
            return it.groupValues[1] + it.groupValues[2]
        }
        LET_ME_FORGET_RE.matchEntire(text)?.let {
            val task = it.groupValues[2]
            return if (isAlarmOrTimerCancel(task)) text else it.groupValues[1] + "remind me to " + task
        }
        return text
    }

    private fun isAlarmOrTimerCancel(task: String): Boolean =
        CANCEL_ALARM_OR_TIMER_TASK_RE.containsMatchIn(task.replace(REMIND_TASK_PREFIX_RE, ""))

    // #982 — "Add 111 over 70 to the blood pressure lost" -> "...list".
    // Scoped to the regex path only; classifier and LLM fall-through still see
    // the trimmed original, so chat copy ("I lost my keys") is untouched.
    private val LIST_NAME_TAIL_MISHEAR_RE = Regex(
        """\b(list|lust|lost|last)\b\s*$""",
        RegexOption.IGNORE_CASE,
    )

    // #1941 — STT mishears "add" as "ad" and "list" as "lest" in list commands. Both rewrites
    // need a list-shaped phrase ("… to … list|lest") so ordinary sentences such as "ad campaign to
    // run last" are never touched. Trailing "last" is left to LIST_NAME_TAIL_MISHEAR_RE (#982).
    private val STT_LIST_VERB_MISHEAR_RE = Regex(
        """^ad\s+(?=.+\bto\b.+\b(?:list|lest)[.!?]*\s*$)""",
        RegexOption.IGNORE_CASE,
    )
    private val STT_LIST_NOUN_MISHEAR_RE = Regex(
        """^(add\s+.+\bto\b.+?)\s+lest[.!?]*\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val ANAPHORIC_LIST_FOLLOW_UP_RE = Regex(
        """\b(?:add|put)\s+(?:it|that|this|them|these|those)\s+(?:to|in|on)\b.*\blist\b""",
        RegexOption.IGNORE_CASE,
    )
    // #2450 — "save/put/add/jot that (down) to/in my notes" (or a list). "that" is the previous answer, which the router
    // cannot read, so the save must not become save_memory with "to my notes" as content. Fall through to Gemma,
    // which has the chat context and can call create_note or the list skill with that answer as content.
    private val ANAPHORIC_NOTE_OR_LIST_SAVE_RE = Regex(
        """\b(?:save|store|keep|put|add|jot|write|record)\s+(?:it|that|this|them|these|those)(?:\s+down)?\s+(?:to|in|into|on)\s+(?:(?:my|the|our)\s+)?(?:[\w'-]+\s+)?(?:notes?|lists?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val INVALID_LIST_CREATE_PREFIX_RE = Regex(
        // #2455 — "make it faster" / "make this a bit slower" is a speed command, not a list create.
        """\b(?:create|make|start|new|add)\s+(?:(?:a|an|new|my)\s+)*(?:it|that|this|them)\b(?!\s+(?:(?:a\s+)?(?:bit|little|lot)\s+)?(?:faster|slower)\b)|\b(?:create|make|start|new|add)\s+(?:(?:a|an|new|my)\s+)+to\s+""",
        RegexOption.IGNORE_CASE,
    )
    // #2155 — a negated mention of a list noun in the same sentence ("no lists", "don't remove eggs
    // from my list", "I can't add it to the list"). Vetoes mutating list intents only; status reads
    // ("what's not done on my todo list") must still reach get_list_items.
    private val NEGATED_LIST_MENTION_RE = Regex(
        """\b(?:no\b(?!-)|without|never|not|don'?t|doesn'?t|do\s+not|does\s+not|can'?t|cannot|won'?t|will\s+not)\b[^.!?,;:]*\blists?\b""",
        RegexOption.IGNORE_CASE,
    )
    // #2155 — a list_name that spans a sentence or carries a negation is a mis-capture
    // ("What's on your mind today? No lists." → "your mind today? No list"). Such matches are skipped.
    private val UNSAFE_LIST_NAME_RE = Regex(
        """[.!?](?:\s|$)|\b(?:no\b(?!-)|not|never|without|don'?t|doesn'?t|do\s+not|does\s+not|can'?t|cannot|won'?t|will\s+not)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val MUTATING_LIST_INTENTS = setOf("add_to_list", "create_list", "remove_from_list")
    // #2488 — dictated-list shapes. The lead-in is optional ("ok, so here is my ..."); modifiers are dropped from a list name.
    private val DICTATED_LEAD =
        """$WAKE_NAME_LEAD(?:(?:ok|okay|so|right|alright)[,\s]++){0,3}(?:(?:here(?:'s|\s++is)|this\s++is|these\s++are)\s++)?my\s++"""
    private val DICTATED_ITEM_MAX_WORDS = 4
    private val DICTATED_CLAUSE_WORDS = setOf(
        "i", "i'm", "i've", "i'd", "i'll", "im", "ive", "but", "so", "because", "want", "need", "am", "is", "are",
        "was", "were", "you", "what", "do", "does", "think", "should", "could", "would", "we", "they",
    )
    private val DICTATED_LIST_MODIFIERS = setOf("new", "updated", "full", "complete", "final", "latest", "current", "whole", "revised")

    /** #2488 — "my <up to 3 words> list is ..." is a list sentence, whatever follows "is" (the memory pattern must not take it). */
    private val MY_LIST_IS_RE = Regex("""^my\s+(?:\S+\s+){0,3}list\s+(?:is|are)\b""", RegexOption.IGNORE_CASE)

    // #2455 — a long input is a pasted text, not a command. Above this length the regex stage keeps only the intents
    // whose payload is legitimately long (a reminder, SMS/email body, note, memory, list items), and only when one
    // pattern covers the whole input. The classifier and the catch-all fallbacks are skipped, so the LLM answers.
    // The longest router-test command is well under 200 characters.
    private val LONG_INPUT_CHARS = 200
    private val LONG_INPUT_INTENTS = setOf(
        "add_reminder", "send_sms", "send_email", "save_memory", "create_note",
        "add_to_list", "create_list", "remove_from_list",
    )
    // #2455 — shared shape for podcast_speed commands: optional "please" and "can you", then the command, then an optional
    // polite tail ("please", "thanks") and punctuation.
    private val PODCAST_CMD_HEAD = """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?"""
    private val PODCAST_TAIL = """(?:\s+(?:please|thanks|pls))*\s*[.!?]*$"""
    // #2455 review — a long paste that ends in a request to the assistant ("... summarise this") is for the LLM, whatever
    // the lead words are ("Remember that ...", "Note that ...", "Text from the meeting: ...").
    private val LONG_INPUT_REQUEST_TAIL_RE = Regex(
        """\b(?:(?:please|can\s+you|could\s+you|would\s+you)\s+)?(?:summari[sz]e|sum\s+(?:this|it)\s+up|explain|translate|rewrite|proofread|shorten|tl;?dr|what\s+do\s+you\s+think(?:\s+about)?|give\s+me\s+the\s+key\s+points|what\s+are\s+the\s+action\s+items)(?:\s+(?:this|that|it|the\s+above|these|those))?(?:\s+for\s+me)?(?:\s+(?:into|in|to)\s+[a-z][a-z\s-]*?)?(?:[\s,]*(?:please|pls|thanks|thank\s+you))*[^\p{L}]*$""",
        RegexOption.IGNORE_CASE,
    )
    // #2455 review — a play-at rate outside the range ("play at 4x", "play at .x") is not a play_media query.
    private val PLAY_AT_RATE_QUERY_RE = Regex("""^at\s+[\d.]*\s*x(?![a-z])""", RegexOption.IGNORE_CASE)
    // #2455 review — a podcast rate outside 0.5x to 3.0x is no match (the pattern falls through), never a clamp.
    private fun podcastRateInRange(raw: String): Boolean = raw.toFloatOrNull()?.let { it in 0.5f..3.0f } ?: false
    private val PODCAST_RATE_REJECT: (MatchResult) -> Boolean =
        { m -> m.groupValues[2].isNotEmpty() && !podcastRateInRange(m.groupValues[2]) }
    // Optional lead shared by the removal patterns: fillers ("um", "so", "okay"), "can you", "please".
    private val REMOVAL_LEAD = """^(?:(?:um|uh|erm|so|okay|ok),?\s++){0,3}(?:(?:can|could|would|will)\s++you\s++)?(?:please\s++)?"""
    // #2205 — a removal request ("remove walk the dog from my reminders") is never a timer, alarm or reminder create.
    private val REMOVAL_LEAD_RE = Regex("""${REMOVAL_LEAD}(?:remove|delete)\b""", RegexOption.IGNORE_CASE)
    private val REMOVAL_BLOCKED_INTENTS = setOf("set_timer", "set_alarm", "add_reminder")
    // #2205 — "remove it from my reminders" / "delete a from my reminders" name no reminder. Fall through
    // before any pattern runs, the same way ANAPHORIC_LIST_FOLLOW_UP_RE sends "add it to …" to the LLM.
    private val ANAPHORIC_REMINDER_REMOVAL_RE = Regex(
        """${REMOVAL_LEAD}(?:remove|delete)\s+(?:it|that|this|them|these|those|[a-z])\s+(?:from|off)\s+(?:(?:my|the|our)\s+)?reminders\b""",
        RegexOption.IGNORE_CASE,
    )
    private val TIMER_CANCEL_INTENTS = setOf("cancel_timer", "cancel_timer_named")
    private val TIMER_CANCEL_VERB_RE = Regex(
        """\b(?:cancel|stop|dismiss|delete|remove|clear|end|get\s+rid\s+of)\b""",
        RegexOption.IGNORE_CASE,
    )
    // #2155-style lead veto for timer cancels. A negation or question lead in the same clause, before the verb
    // ("don't remove the timer", "how do I cancel my timer", "should I get rid of the egg timer"), means the user
    // asks about cancelling, so the model answers. A verb elsewhere in the sentence still cancels.
    private val TIMER_CANCEL_VETO_LEAD_RE = Regex(
        """\b(?:no\b(?!-)|not|never|without|don'?t|doesn'?t|do\s+not|does\s+not|can'?t|cannot|won'?t|will\s+not|why|what|how\s+(?:do|can|should|would)\s+i|(?:should|can|could|would|do)\s+i)\b""",
        RegexOption.IGNORE_CASE,
    )
    // #2205 — a preposition followed by a determiner marks a timer name that is a different sentence: "batteries from
    // the kitchen", "calendar for the", "reminder for the 5 minute". "and set/start/make/create" opens a second clause:
    // "stop the music and set a timer" is not a cancel of "music and set a". "cup of tea", "time to go", "fish and chips"
    // are names.
    private val TIMER_NAME_UNSAFE_RE = Regex(
        """\b(?:from|off|with|into|onto|for|to|of)\s+(?:the|my|our|your|a|an)\b|\band\s+(?:set|start|make|create)\b""",
        RegexOption.IGNORE_CASE,
    )
    // #2205 — the classifier drop only applies when the sentence names a timer. Without one, a cancel verb after
    // "what" or "how do I" is not about a timer ("what time does the rain stop", "how do I end a call").
    private val TIMER_MENTION_RE = Regex("""\b(?:timers?|countdowns?)\b""", RegexOption.IGNORE_CASE)

    private fun timerCancelVetoed(text: String, verbStart: Int): Boolean {
        val clauseBefore = text.substring(0, verbStart).takeLastWhile { it !in ".!?,;:" }
        return TIMER_CANCEL_VETO_LEAD_RE.containsMatchIn(clauseBefore)
    }

    private fun timerCancelVetoed(text: String): Boolean {
        val verb = TIMER_CANCEL_VERB_RE.find(text) ?: return false
        return timerCancelVetoed(text, verb.range.first)
    }

    // #2217 — an alarm cancel names the alarm by its clock time: "cancel the alarm for 19:30", "delete the 7:30 alarm",
    // "remove my 6 am alarm", "cancel the alarm at half past six". The handler matches the alarm at that time. A cancel
    // with no time stays the next-alarm cancel.
    private val ALARM_CANCEL_VERB = """(?:cancel|delete|remove|dismiss|clear|turn\s+off|stop|get\s+rid\s+of)"""
    private val NAV_ME = """(?:(?:navigate|drive)(?:\s+(?:me|us))?|(?:take|get)\s+me)"""
    private val NAV_FROM_RE = Regex("""(?<!\bfar)\s+from\s.*$""", RegexOption.IGNORE_CASE)
    private val CLOCK_HOUR_WORD = """(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\b"""
    private val ALARM_CLOCK_TIME =
        """(?:\d{1,2}\.\d{2}(?:\s*[ap]\.?m\b\.?)?|\d{1,2}\s+\d{2}(?:\s*[ap]\.?m\b\.?)?|(?:$CLOCK_HOUR_WORD|\d{1,2})\s*o[’']?clock|\d{1,2}:\d{2}(?:\s*[ap]\.?m\b\.?)?|\d{1,2}\s*[ap]\.?m\b\.?|(?:half\s+past|quarter\s+(?:past|to))\s+(?:$CLOCK_HOUR_WORD|\d{1,2})(?:\s*[ap]\.?m\b\.?)?|$CLOCK_HOUR_WORD\s*[ap]\.?m\b\.?|(?:[01]\d|2[0-3])[0-5]\d|\d{1,2})"""
    private val ALARM_CANCEL_CLAUSE_RE = Regex(
        """\b$ALARM_CANCEL_VERB\b(?:(?!\b(?:set|create|make|add|wake|remind|start)\b)(?:[^.!?]|(?<=\d)\.(?=\d)))*?\balarms?\b""",
        RegexOption.IGNORE_CASE,
    )
    private val ALARM_CANCEL_TIME_RE = Regex(
        """${REMOVAL_LEAD}$ALARM_CANCEL_VERB\s+(?:(?:my|the|that|this|our|an?)\s+)?""" +
            """(?:alarms?\s+(?:for|at|set\s+for)\s+($ALARM_CLOCK_TIME)|($ALARM_CLOCK_TIME)\s+alarms?)""" +
            """[\s.!?]*(?:please[\s.!?]*)?$""",
        RegexOption.IGNORE_CASE,
    )
    // A time cue with no matching time phrase ("cancel the alarm for tomorrow", "cancel my alarm at seven-ish")
    // is not the next-alarm cancel either. It goes to the LLM rather than cancelling whichever alarm is next.
    private val ALARM_TIME_CUE_RE = Regex(
        """\b(?:for|at|by|set|tomorrow|tonight|today|morning|afternoon|evening|night|noon|midnight|half|quarter)\b|\b$CLOCK_HOUR_WORD|\d\s*:\s*\d|\d\s*[ap]\.?m\b|o[’']?clock|\d{1,2}\.\d{2}|\b\d{4}\b""",
        RegexOption.IGNORE_CASE,
    )
    private val MERIDIEM_RE = Regex("""(?<![a-z])[ap]\.?m(?![a-z])""", RegexOption.IGNORE_CASE)
    /** Clock intents (frame 3 D7, frame 4 "can I"): they run only with a clock verb at the payload's first token. */
    private val CLOCK_REQUEST_INTENTS = setOf("set_alarm", "set_timer")

    // #2566 moved to RouterFrames.NEGATED_COMMAND_HEAD_RE (frame 2, #2634).

    private val DOTTED_MERIDIEM_RE = Regex("""\b([ap])\.m\b\.?""", RegexOption.IGNORE_CASE)

    private val O_CLOCK_RE = Regex("""\s*o[’']?clock\b""", RegexOption.IGNORE_CASE)
    private val COMPACT_CLOCK_RE = Regex("""\d{4}""")
    private val SEPARATED_CLOCK_RE = Regex("""(\d{1,2})[.\s]+(\d{2})""")
    private val CLOCK_HOUR_VALUES: Map<String, Int> = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8,
        "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
    )
    // "remind me to stop the car alarm…" and "set an alarm … to turn off the alarm…" name a cancel verb only as the
    // thing to do. The create keeps them, so a cancel verb after these leads is not an alarm cancel.
    private val CREATE_LEAD_RE = Regex("""\bremind\s+(?:me|us)\s+to\b|\bset\b.*\bto\b""", RegexOption.IGNORE_CASE)
    /**
     * Routes an alarm cancel that names a clock time to cancel_alarm with that time. A bare hour from 1 to 12, with no
     * am or pm and no leading zero ("7:30", not "07:30"), sets `time_ambiguous`: the handler then matches the am and the
     * pm alarm, and asks which when both are set. A vetoed cancel ("don't cancel the alarm for 7") or a time cue with no
     * time phrase falls through.
     * Returns null when the text names no alarm cancel.
     */
    private fun alarmCancelByTime(text: String, routeInput: String): RouteResult? {
        val clause = alarmCancelClause(text) ?: return null
        if (timerCancelVetoed(text, clause.range.first)) return RouteResult.FallThrough(input = routeInput)
        val match = ALARM_CANCEL_TIME_RE.find(text)
            ?: return if (ALARM_TIME_CUE_RE.containsMatchIn(text)) RouteResult.FallThrough(input = routeInput) else null
        val spoken = match.groupValues[1].ifEmpty { match.groupValues[2] }
        val clock = parseClockTime(alarmClockForm(spoken)).params
        val hours = clock["hours"]?.toIntOrNull() ?: return RouteResult.FallThrough(input = routeInput)
        val minutes = clock["minutes"]?.toIntOrNull() ?: return RouteResult.FallThrough(input = routeInput)
        if (hours !in 0..23 || minutes !in 0..59) return RouteResult.FallThrough(input = routeInput)
        val time = "${hours.toString().padStart(2, '0')}:${minutes.toString().padStart(2, '0')}"
        // A 4-digit time is 24-hour ("1130" is 11:30, never the pm alarm), so only a 1-12 hour without a 0 or 4 digits is ambiguous.
        val ambiguous = hours in 1..12 && !MERIDIEM_RE.containsMatchIn(spoken) && !spoken.startsWith("0") &&
            !COMPACT_CLOCK_RE.matches(spoken)
        val params = if (ambiguous) mapOf("time" to time, "time_ambiguous" to "true") else mapOf("time" to time)
        return RouteResult.RegexMatch(MatchedIntent(intentName = "cancel_alarm", params = params, source = "regex"))
    }

    /** The alarm-cancel clause, unless its verb follows "remind me to" or "set … to" (a create names it as the task). */
    private fun alarmCancelClause(text: String): MatchResult? {
        val clause = ALARM_CANCEL_CLAUSE_RE.find(text) ?: return null
        return clause.takeUnless { CREATE_LEAD_RE.containsMatchIn(text.substring(0, it.range.first)) }
    }

    /** The spoken time as parseClockTime reads it: "seven o'clock" → "7", "7.30" or "7 30" → "7:30", "0730" → "07:30". */
    private fun alarmClockForm(spoken: String): String {
        val oClock = O_CLOCK_RE.containsMatchIn(spoken)
        val bare = spoken.replace(O_CLOCK_RE, "").trim()
        val numeric = if (oClock) CLOCK_HOUR_VALUES[bare.lowercase()]?.toString() ?: bare else bare
        return if (COMPACT_CLOCK_RE.matches(numeric)) {
            "${numeric.take(2)}:${numeric.drop(2)}"
        } else {
            SEPARATED_CLOCK_RE.replace(numeric, "$1:$2")
        }
    }
    private val LIST_INTENTS = MUTATING_LIST_INTENTS + "get_list_items"


    private val slotContracts: Map<String, Map<String, com.kernel.ai.core.skills.slot.SlotSpec>> = mapOf(
        "make_call" to mapOf(
            "contact" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "contact",
                promptTemplate = "Who would you like to call?",
            ),
        ),
        "send_sms" to mapOf(
            "contact" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "contact",
                promptTemplate = "Who do you want to send a message to?",
            ),
            "message" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "message",
                promptTemplate = "What would you like to say to {contact}?",
            ),
        ),
        "send_email" to mapOf(
            "contact" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "contact",
                promptTemplate = "Who would you like to email?",
            ),
            "subject" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "subject",
                promptTemplate = "What's the subject of your email to {contact}?",
            ),
            "body" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "body",
                promptTemplate = "What would you like the email to say?",
            ),
        ),
        "create_calendar_event" to mapOf(
            "title" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "title",
                promptTemplate = "What should I call the event?",
            ),
            "date" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "date",
                promptTemplate = "What day is {title} for?",
            ),
        ),
        "add_to_list" to mapOf(
            "item" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "item",
                promptTemplate = "What would you like to add?",
            ),
            "list_name" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "list_name",
                promptTemplate = "Which list should I add it to?",
            ),
        ),
        "create_list" to mapOf(
            "list_name" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "list_name",
                promptTemplate = "What would you like to call the list?",
            ),
        ),
        "save_important_date" to mapOf(
            "label" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "label",
                promptTemplate = "What important date should I save?",
            ),
            "date" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "date",
                promptTemplate = "What date is {label}?",
            ),
        ),
        "remove_important_date" to mapOf(
            "label" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "label",
                promptTemplate = "Which important date should I remove?",
            ),
        ),
        "save_memory" to mapOf(
            "content" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "content",
                promptTemplate = "What would you like me to remember?",
            ),
        ),
        // #2810: add_reminder's questions are read from the registry, not copied, so the wording lives in one place.
        "add_reminder" to mapOf(
            "item" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "item",
                promptTemplate = defaultContractRegistry.requiredSlots("add_reminder").getValue("item").promptTemplate,
            ),
            "time" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "time",
                promptTemplate = defaultContractRegistry.requiredSlots("add_reminder").getValue("time").promptTemplate,
            ),
        ),
        "create_note" to mapOf(
            "content" to com.kernel.ai.core.skills.slot.SlotSpec(
                name = "content",
                promptTemplate = "What would you like me to write down?",
            ),
        ),
    )
    private fun slotContract(intentName: String): Map<String, com.kernel.ai.core.skills.slot.SlotSpec> =
        intentContractRegistry?.requiredSlots(intentName)
            ?: slotContracts[intentName] ?: emptyMap()

    private val placeholderContacts = setOf(
        "someone",
        "somebody",
        "anyone",
        "anybody",
    )

    private val placeholderItems = setOf(
        "something",
        "anything",
    )

    private fun normalizeOptionalContact(raw: String): String? = raw.trim()
        .takeIf { it.isNotBlank() }
        ?.takeUnless { it.lowercase() in placeholderContacts }

    /** #3031: who to call. An emergency number or service loses the words said after it ("111. He's choking"). */
    private fun callContact(raw: String): String? = EmergencyCall.target(raw) ?: normalizeOptionalContact(raw)

    private fun normalizeOptionalItem(raw: String): String? = raw.trim()
        .takeIf { it.isNotBlank() }
        ?.takeUnless { it.lowercase() in placeholderItems }

    private fun normalizeReminderItem(raw: String): String = raw.trim().trimEnd('.', '!', '?')
        .replace(Regex("""^buying\b\s*""", RegexOption.IGNORE_CASE), "buy ")

    private fun normalizeImportantDateLabel(raw: String): String = raw.trim()
        .replace(Regex("""^it(?:['’]s|\s+is)\s+""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""^(?:my|the)\s+""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""^(?:an?\s+)?important\s+(?:date|day)(?:\s+for)?\s+""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""^(?:an?\s+)?important\s+(?:date|day)(?:\s+for)?$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s+(?:as|is)\s+(?:an?\s+)?important\s+(?:date|day)$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""^(?:on|for|at|the)(?:\s+the)?\s*$""", RegexOption.IGNORE_CASE), "")
        .trim()

    private fun normalizeImportantDateLabelOrNull(raw: String): String? =
        normalizeImportantDateLabel(raw).takeIf { it.isNotBlank() }

    // The month-then-spoken-ordinal alternative ("december twentieth", "may the twentieth") reuses DATE_MONTH_WORD and
    // SpokenDayOrdinals.PATTERN (#2741). The month is required, so "the first", "soup fifth" and "next first" are not dates.
    private val importantDateValuePattern =
        "(?:\\d{1,2}(?:st|nd|rd|th)?(?:\\s+of)?\\s+[a-zA-Z]+(?:\\s+\\d{4})?|[a-zA-Z]+\\s+\\d{1,2}(?:st|nd|rd|th)?(?:,?\\s+\\d{4})?|(?:first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|eleventh|twelfth|thirteenth|fourteenth|fifteenth|sixteenth|seventeenth|eighteenth|nineteenth|twentieth|twenty(?:-|\\s+)first|twenty(?:-|\\s+)second|twenty(?:-|\\s+)third|twenty(?:-|\\s+)fourth|twenty(?:-|\\s+)fifth|twenty(?:-|\\s+)sixth|twenty(?:-|\\s+)seventh|twenty(?:-|\\s+)eighth|twenty(?:-|\\s+)ninth|thirtieth|thirty(?:-|\\s+)first)(?:\\s+of)?\\s+[a-zA-Z]+(?:\\s+\\d{4})?|${DATE_MONTH_WORD}\\s+(?:the\\s+)?${SpokenDayOrdinals.PATTERN}(?:\\s+\\d{4})?|\\d{4}-\\d{2}-\\d{2}|\\d{1,2}[/-]\\d{1,2}[/-]\\d{4})"

    private val unitConversionValuePattern = "-?\\d+(?:\\.\\d+)?"
    private val unitConversionUnitPattern = UnitConversionEvaluator.supportedRouterRegexPattern()
    private val ingredientQualifiedMassUnitPattern = UnitConversionEvaluator.supportedMassRouterRegexPattern()
    private val ingredientQualifiedVolumeUnitPattern = UnitConversionEvaluator.supportedVolumeRouterRegexPattern()
    // STT renders "ml" as "mills", "mils", "mls" or "mill litres" (#2176). These are accepted only by the
    // convert_units patterns below; normalizeUnitConversionPhrase maps them to "ml".
    private val millilitreAsrPattern = """mills?|mils?|mls?|mill\s+(?:litres?|liters?)"""
    private val millilitreAsrRegex = Regex("""^(?:$millilitreAsrPattern)$""", RegexOption.IGNORE_CASE)
    private val convertUnitPattern = "(?:$unitConversionUnitPattern|$millilitreAsrPattern)"

    private val mixedUnitConversionTargetPattern = UnitConversionEvaluator.supportedMixedUnitRouterRegexPattern()
    private val feetAndInchesInputPattern = "(-?\\d+(?:\\.\\d+)?)\\s*(?:ft|foot|feet)\\s+(-?\\d+(?:\\.\\d+)?)\\s*(?:in|inch|inches)"
    private fun extractUnitConversionParams(value: String, fromUnit: String, toUnit: String): Map<String, String> = mapOf(
        "value" to value.trim(),
        "from_unit" to normalizeUnitConversionPhrase(fromUnit),
        "to_unit" to normalizeUnitConversionTarget(toUnit),
    )

    private fun extractFeetAndInchesConversionParams(feet: String, inches: String, toUnit: String): Map<String, String> {
        val totalInches = try {
            java.math.BigDecimal(feet.trim()).multiply(java.math.BigDecimal("12"))
                .add(java.math.BigDecimal(inches.trim()))
                .stripTrailingZeros()
                .toPlainString()
        } catch (_: NumberFormatException) {
            feet.trim()
        }
        return mapOf(
            "value" to totalInches,
            "from_unit" to "inches",
            "to_unit" to normalizeUnitConversionTarget(toUnit),
        )
    }

    private fun normalizeUnitConversionTarget(raw: String): String = normalizeUnitConversionPhrase(
        when (raw.trim().lowercase()) {
            "feet and inches", "foot and inches" -> "inches"
            else -> raw.trim()
        },
    )

    private fun normalizeUnitConversionPhrase(raw: String): String = raw.trim()
        .let { trimmed -> if (millilitreAsrRegex.matches(trimmed)) "ml" else trimmed }
        .replace(Regex("""\bkm\s+an\s+hour\b""", RegexOption.IGNORE_CASE), "kilometers per hour")
        .replace(Regex("""\bkm\s+a\s+hour\b""", RegexOption.IGNORE_CASE), "kilometers per hour")
        .replace(Regex("""\bkilometers?\s+an\s+hour\b""", RegexOption.IGNORE_CASE), "kilometers per hour")
        .replace(Regex("""\bkilometres?\s+an\s+hour\b""", RegexOption.IGNORE_CASE), "kilometres per hour")
        .replace(Regex("""\bmeters?\s+a\s+second\b""", RegexOption.IGNORE_CASE), "meters per second")
        .replace(Regex("""\bmeters?\s+an\s+second\b""", RegexOption.IGNORE_CASE), "meters per second")
        .replace(Regex("""\bmetres?\s+a\s+second\b""", RegexOption.IGNORE_CASE), "metres per second")
        .replace(Regex("""\bmetres?\s+an\s+second\b""", RegexOption.IGNORE_CASE), "metres per second")

    private val cookingConversionValuePattern = "(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?"
    private val cookingVolumeUnitPattern = CookingConversionService.supportedVolumeRouterRegexPattern()
    private val cookingMassUnitPattern = CookingConversionService.supportedMassRouterRegexPattern()
    private val cookingIngredientMassUnitPattern = CookingConversionService.supportedIngredientMassRouterRegexPattern()
    private val cookingIngredientVolumeUnitPattern = CookingConversionService.supportedIngredientVolumeRouterRegexPattern()
    private val cookingIngredientPattern = "[A-Za-z][A-Za-z'’\\-]*(?:\\s+[A-Za-z][A-Za-z'’\\-]*){0,5}"

    private fun extractCookingConversionParams(
        amount: String,
        fromUnit: String,
        ingredient: String,
        toUnit: String,
    ): Map<String, String> = mapOf(
        "amount" to amount.trim().replace(",", ""),
        "from_unit" to normalizeCookingPhrase(fromUnit),
        "ingredient" to normalizeCookingPhrase(ingredient),
        "to_unit" to normalizeCookingPhrase(toUnit),
    )

    private fun normalizeCookingPhrase(raw: String): String = raw.trim()
        .trim(',', '.', '?', '!')
        .replace(Regex("""\s+"""), " ")

    // Written-out fractional cooking quantities ("quarter of a cup", "half a cup",
    // "three quarters of a cup") never reach the numeric cooking-conversion patterns because
    // [cookingConversionValuePattern] only accepts digits. We rewrite them to a decimal value
    // ("0.25 cup") before regex matching so the existing convert_cooking_measure patterns fire
    // deterministically instead of falling through to the LLM (which has misrouted these to
    // query_wikipedia). Scoped via a unit lookahead so unrelated phrasings such as
    // "half an hour" are left untouched.
    private val cookingFractionUnitLookaheadPattern =
        "(?:$cookingIngredientVolumeUnitPattern|$cookingIngredientMassUnitPattern)"

    private val writtenFractionNumeratorWords = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3,
        "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
    )

    private val writtenFractionDenominatorWords = mapOf(
        "half" to 2, "halves" to 2,
        "quarter" to 4, "quarters" to 4,
        "third" to 3, "thirds" to 3,
        "fourth" to 4, "fourths" to 4,
        "fifth" to 5, "fifths" to 5,
        "sixth" to 6, "sixths" to 6,
        "eighth" to 8, "eighths" to 8,
    )

    private val cookingFractionRegex = Regex(
        """\b(?:(one|two|three|four|five|six|seven|eight|nine|an?)[\s-]+)?""" +
            """(halves|half|quarters|quarter|thirds|third|fourths|fourth|fifths|fifth|sixths|sixth|eighths|eighth)""" +
            """\s+(?:of\s+)?(?:an?\s+)?(?=$cookingFractionUnitLookaheadPattern\b)""",
        RegexOption.IGNORE_CASE,
    )

    private fun normalizeWrittenCookingFractions(input: String): String =
        cookingFractionRegex.replace(input) { match ->
            val numeratorWord = match.groupValues[1].lowercase()
            val denominatorWord = match.groupValues[2].lowercase()
            val numerator = if (numeratorWord.isEmpty()) 1 else writtenFractionNumeratorWords[numeratorWord]
            val denominator = writtenFractionDenominatorWords[denominatorWord]
            if (numerator == null || denominator == null) {
                match.value
            } else {
                val decimal = BigDecimal(numerator)
                    .divide(BigDecimal(denominator), 6, RoundingMode.HALF_UP)
                    .stripTrailingZeros()
                "${decimal.toPlainString()} "
            }
        }

    // Numeric slash fractions ("2/3 of a cup", "1/2 cup") and mixed numbers ("1 1/2 cups") arrive
    // when STT transcribes spoken fractions as glyphs (e.g. "two thirds" → "2/3"). The digit-only
    // [cookingConversionValuePattern] and the written-fraction normaliser above both reject these,
    // so they fall through to the LLM. We rewrite them to a decimal value before regex matching,
    // consuming the whole "<fraction> of a " bridge so the result is "0.666667 cup" (a value the
    // cooking-conversion patterns accept). Scoped by the same cooking-unit lookahead so unrelated
    // phrases ("2/3 of the class") are left untouched. Mixed numbers are normalised first so the
    // leading whole number is not mistaken for a standalone simple fraction.
    private val cookingMixedFractionRegex = Regex(
        """\b(\d+)\s+(\d+)\s*/\s*(\d+)\s+(?:of\s+)?(?:an?\s+)?(?=$cookingFractionUnitLookaheadPattern\b)""",
        RegexOption.IGNORE_CASE,
    )

    private val cookingSimpleFractionRegex = Regex(
        """(?<!\d)(\d+)\s*/\s*(\d+)\s+(?:of\s+)?(?:an?\s+)?(?=$cookingFractionUnitLookaheadPattern\b)""",
        RegexOption.IGNORE_CASE,
    )

    private fun fractionToDecimalString(numerator: Int, denominator: Int, whole: Int = 0): String? {
        if (denominator == 0) return null
        val decimal = BigDecimal(whole)
            .add(BigDecimal(numerator).divide(BigDecimal(denominator), 6, RoundingMode.HALF_UP))
            .stripTrailingZeros()
        return decimal.toPlainString()
    }

    private fun normalizeNumericCookingFractions(input: String): String {
        val mixedNormalized = cookingMixedFractionRegex.replace(input) { match ->
            val whole = match.groupValues[1].toIntOrNull()
            val numerator = match.groupValues[2].toIntOrNull()
            val denominator = match.groupValues[3].toIntOrNull()
            if (whole == null || numerator == null || denominator == null) {
                match.value
            } else {
                fractionToDecimalString(numerator, denominator, whole)?.let { "$it " } ?: match.value
            }
        }
        return cookingSimpleFractionRegex.replace(mixedNormalized) { match ->
            val numerator = match.groupValues[1].toIntOrNull()
            val denominator = match.groupValues[2].toIntOrNull()
            if (numerator == null || denominator == null) {
                match.value
            } else {
                fractionToDecimalString(numerator, denominator)?.let { "$it " } ?: match.value
            }
        }
    }

    // "N and <fraction> of a <unit>" is a mixed number only when a number directly precedes "and":
    // "3 and three quarters of a cup" → "3.75 cup" (#2176). After a conversion lead ("how many ml and
    // three quarters of a cup") the STT "and" means "in", so the phrase reads "in three quarters of a cup".
    private val cookingFractionWordPattern =
        """(?:(?:one|two|three|four|five|six|seven|eight|nine|an?)[\s-]+)?(?:halves|half|quarters|quarter|thirds|third|fourths|fourth|fifths|fifth|sixths|sixth|eighths|eighth)"""
    private val cookingNumericFractionPattern = """\d+\s*/\s*\d+"""
    private val mixedAndWrittenFractionRegex = Regex(
        """\b(\d+)\s+and\s+(?:(one|two|three|four|five|six|seven|eight|nine|an?)[\s-]+)?""" +
            """(halves|half|quarters|quarter|thirds|third|fourths|fourth|fifths|fifth|sixths|sixth|eighths|eighth)""" +
            """\s+(?:of\s+)?(?:an?\s+)?(?=$cookingFractionUnitLookaheadPattern\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val mixedAndNumericFractionRegex = Regex(
        """\b(\d+)\s+and\s+(\d+)\s*/\s*(\d+)\s+(?:of\s+)?(?:an?\s+)?(?=$cookingFractionUnitLookaheadPattern\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val andBeforeFractionRegex = Regex(
        """(\D)\s+and\s+(?=(?:$cookingFractionWordPattern|$cookingNumericFractionPattern)\s+(?:of\s+)?(?:an?\s+)?$cookingFractionUnitLookaheadPattern\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val conversionLeadRegex = Regex("""^(?:how\s+many|convert|what(?:'s|\s+is))\b""", RegexOption.IGNORE_CASE)

    private fun normalizeAndFractions(input: String): String {
        val mixedNormalized = normalizeMixedAndFractions(input)
        if (!conversionLeadRegex.containsMatchIn(input.trim())) return mixedNormalized
        return andBeforeFractionRegex.replace(mixedNormalized) { match -> "${match.groupValues[1]} in " }
    }

    private fun normalizeMixedAndFractions(input: String): String {
        val writtenNormalized = mixedAndWrittenFractionRegex.replace(input) { match ->
            val whole = match.groupValues[1].toIntOrNull()
            val numerator = match.groupValues[2].lowercase().let { word ->
                if (word.isEmpty()) 1 else writtenFractionNumeratorWords[word]
            }
            val denominator = writtenFractionDenominatorWords[match.groupValues[3].lowercase()]
            if (whole == null || numerator == null || denominator == null) {
                match.value
            } else {
                fractionToDecimalString(numerator, denominator, whole)?.let { "$it " } ?: match.value
            }
        }
        return mixedAndNumericFractionRegex.replace(writtenNormalized) { match ->
            val whole = match.groupValues[1].toIntOrNull()
            val numerator = match.groupValues[2].toIntOrNull()
            val denominator = match.groupValues[3].toIntOrNull()
            if (whole == null || numerator == null || denominator == null) {
                match.value
            } else {
                fractionToDecimalString(numerator, denominator, whole)?.let { "$it " } ?: match.value
            }
        }
    }

    private val currencyConversionValuePattern = "(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?"
    private val currencyConversionNounPattern = "(?:dollars?|euros?|pounds?|yen|yuan|francs?|rupees?|pesos?|rand(?:s)?|won|dirhams?|riyals?|ringgit|krona|krone|lira|shekels?|baht|forint|zloty|koruna|leu|lei|real|reais|taka)"
    private val currencyConversionTermPattern = "(?:[A-Za-z]{3}|$currencyConversionNounPattern|[A-Za-z][A-Za-z.'’-]*(?:\\s+[A-Za-z][A-Za-z.'’-]*){0,4}\\s+$currencyConversionNounPattern)"

    private fun extractCurrencyConversionParams(amount: String, fromCurrency: String, toCurrency: String): Map<String, String> = mapOf(
        "amount" to amount.trim().replace(",", ""),
        "from_currency" to normalizeCurrencyPhrase(fromCurrency),
        "to_currency" to normalizeCurrencyPhrase(toCurrency),
    )

    private fun normalizeCurrencyPhrase(raw: String): String = raw.trim()
        .trim(',', '.', '?', '!')
        .replace(Regex("""\s+"""), " ")

    private fun extractImportantDateParams(label: String, date: String): Map<String, String> {
        val params = mutableMapOf<String, String>()
        normalizeImportantDateLabelOrNull(label)?.let { params["label"] = it }
        date.trim().takeIf { it.isNotBlank() }?.let { params["date"] = it }
        return params
    }



    // ── Regex patterns ────────────────────────────────────────────────────────

    private data class IntentPattern(
        val intentName: String,
        val regex: Regex,
        val paramExtractor: (MatchResult, String) -> Map<String, String>,
        /**
         * Required slots that must be present in the extracted params before the intent can be
         * executed. If a key is absent or blank, [route] returns [RouteResult.NeedsSlot] so
         * the caller can ask the user to supply the missing value before proceeding.
         */
        val requiredSlots: Map<String, com.kernel.ai.core.skills.slot.SlotSpec> = emptyMap(),
        /**
         * When true, this pattern is a catch-all / last-resort match. It is only tried in
         * Pass 2 of [route], after all non-fallback patterns have failed to match. This
         * eliminates first-match-wins ordering fragility for broad patterns like generic
         * `play_media` and the terse smart-home `(.+?)\s+on/off` catch-alls.
         */
        val isFallback: Boolean = false,
        /**
         * #1455 — when true, this get_weather pattern is exempt from the central daypart
         * veto in [route]. Exemption is only for today-anchored value queries (sunrise/sunset
         * times, UV index, air quality) whose answer is consistent with a "this
         * afternoon/evening/morning" qualifier — they report today's value, not a future
         * daypart forecast the skill cannot represent.
         */
        val exemptFromDaypartVeto: Boolean = false,
        /**
         * #2233 — when this returns true for a match, the match is skipped and the next pattern is tried, as for a
         * non-match. The "weather on <date>" pattern uses it so "on Christmas Day" never becomes a place.
         */
        val reject: (MatchResult) -> Boolean = { false },
        /**
         * #3295 — the pattern is a whole request that ends at its last word ("set an alarm", "skip"). It is also read without the
         * closing punctuation of the sentence, because speech recognition adds a full stop. See [tryMatchPatterns].
         */
        val bareRequest: Boolean = false,
        /** #3295 — skipped beside other words, as a bare request with a full stop is. See [routeNow]. */
        val onlyAlone: Boolean = false,
    )

    private val patterns: List<IntentPattern> = listOf(
        // #2698: a dated reminder keeps its date. Each form reads a strict clock, so a compound request ("... at 7 and set an
        // alarm for 6") is not one of these, and the remind frame reads it as before. A weekday that contradicts the date
        // asks (DAY_CONFLICT_PARAM) and saves nothing.
        IntentPattern(
            intentName = "add_reminder",
            regex = DATED_ON_RE,
            paramExtractor = { match, input ->
                datedRemindParams(match.groupValues[1], match.groupValues[2], match.groupValues[3], input)
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        IntentPattern(
            intentName = "add_reminder",
            regex = DATED_TO_RE,
            paramExtractor = { match, input ->
                datedRemindParams(match.groupValues[3], match.groupValues[1], match.groupValues[2], input)
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        IntentPattern(
            intentName = "add_reminder",
            regex = DATED_SET_RE,
            paramExtractor = { match, input ->
                datedRemindParams(match.groupValues[3].takeIf { it.isNotBlank() }, match.groupValues[1], match.groupValues[2], input)
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        IntentPattern(
            intentName = "add_reminder",
            regex = DATED_AT_ON_RE,
            paramExtractor = { match, input ->
                datedRemindParams(match.groupValues[1], match.groupValues[3], match.groupValues[2], input)
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        IntentPattern(
            intentName = "add_reminder",
            regex = DATED_AT_TO_RE,
            paramExtractor = { match, input ->
                datedRemindParams(match.groupValues[3], match.groupValues[2], match.groupValues[1], input)
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        IntentPattern(
            intentName = "add_reminder",
            regex = DATED_NO_ON_RE,
            paramExtractor = { match, input ->
                datedRemindParams(match.groupValues[1], match.groupValues[2], match.groupValues[3], input)
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        IntentPattern(
            intentName = "add_reminder",
            regex = DATED_TWO_DAYS_RE,
            paramExtractor = { match, input ->
                val dayWord = match.groupValues[4]
                buildMap {
                    put("item", normalizeReminderItem(match.groupValues[1]))
                    put("day", reminderDateToken(match.groupValues[2]))
                    putAll(reminderTimeParams(match.groupValues[3], reminderDateToken(match.groupValues[2]), input))
                    put(DAY_CONFLICT_PARAM, "You named two days, ${match.groupValues[2].trim()} and $dayWord. Which day did you mean?")
                }
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        IntentPattern(
            intentName = "add_reminder",
            regex = DATED_TO_TASK_ON_RE,
            paramExtractor = { match, input ->
                datedRemindParams(match.groupValues[2], match.groupValues[3], match.groupValues[1], input)
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        IntentPattern(
            intentName = "add_reminder",
            regex = DATED_ADD_RE,
            paramExtractor = { match, input ->
                datedRemindParams(match.groupValues[1], match.groupValues[3], match.groupValues[2], input)
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        // ── Flashlight ──
        // Pattern: "turn/switch on the torch" — verb + on + object
        IntentPattern(
            intentName = "toggle_flashlight_on",
            regex = Regex(
                """(?:turn|switch|put)\s+on\s+(?:(?:the|my|that|this)\s+)?(?:torch|flashlight|flash\s*light|flash(?!\s+(?:drives?|notifications?|cards?|photos?|photography|memory|sales?|settings|screens?|alerts?|storage|player|back)\b)\b|light(?!s)\b$LIGHT_NOT_PLACE|illumination)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // Pattern: "turn the torch on" — verb + object + on
        IntentPattern(
            intentName = "toggle_flashlight_on",
            regex = Regex(
                """(?:turn|switch|put)\s+(?:(?:the|my|that|this)\s+)?(?:(?:torch|flashlight|flash\s*light|flash(?!\s+(?:drives?|notifications?|cards?|photos?|photography|memory|sales?|settings|screens?|alerts?|storage|player|back)\b)\b|illumination)\s+on|light\s+on$LIGHT_NOT_PLACE)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // Pattern: "flashlight on" / "torch on" / "light on" / "illumination on" — object + on
        IntentPattern(
            intentName = "toggle_flashlight_on",
            regex = Regex(
                """^(?:torch|flashlight|flash\s*light|illumination)\s+on\b|^light\s+on\b$LIGHT_NOT_PLACE""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // Pattern: terse ON command like "torch", "flashlight", or "torch please"
        IntentPattern(
            intentName = "toggle_flashlight_on",
            regex = Regex(
                """^(?:torch|flashlight|flash\s*light|illuminate)(?:\s+please)?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            bareRequest = true,
        ),
        // Pattern: "turn/switch off the torch" — verb + off + object
        IntentPattern(
            intentName = "toggle_flashlight_off",
            regex = Regex(
                """(?:turn|switch|put|shut)\s+off\s+(?:(?:the|my|that|this)\s+)?(?:torch|flashlight|flash\s*light|flash(?!\s+(?:drives?|notifications?|cards?|photos?|photography|memory|sales?|settings|screens?|alerts?|storage|player|back)\b)\b|light(?!s)\b$LIGHT_NOT_PLACE|illumination)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // Pattern: "turn the torch off" — verb + object + off
        IntentPattern(
            intentName = "toggle_flashlight_off",
            regex = Regex(
                """(?:turn|switch|put|shut)\s+(?:(?:the|my|that|this)\s+)?(?:(?:torch|flashlight|flash\s*light|flash(?!\s+(?:drives?|notifications?|cards?|photos?|photography|memory|sales?|settings|screens?|alerts?|storage|player|back)\b)\b|illumination)\s+off|light\s+off$LIGHT_NOT_PLACE)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // Pattern: "flashlight off" / "torch off" / "light off" / "illumination off" — object + off
        IntentPattern(
            intentName = "toggle_flashlight_off",
            regex = Regex(
                """^(?:torch|flashlight|flash\s*light|illumination)\s+off\b|^light\s+off\b$LIGHT_NOT_PLACE""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // "phone light on/off", "turn on my phone torch" — the phone's flashlight, not a call or a smart-home device (#2292).
        IntentPattern(
            intentName = "toggle_flashlight_on",
            regex = Regex(
                """^(?:my\s+|the\s+)?phone\s+(?:light\b|flash\s*light|torch)\s+on\b|(?:turn|switch)\s+(?:on\s+)?(?:my\s+|the\s+)?phone\s+(?:light\b|flash\s*light|torch)(?!\s+off\b)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "toggle_flashlight_off",
            regex = Regex(
                """^(?:my\s+|the\s+)?phone\s+(?:light\b|flash\s*light|torch)\s+off\b|(?:turn|switch|shut)\s+off\s+(?:my\s+|the\s+)?phone\s+(?:light\b|flash\s*light|torch)\b|(?:turn|switch|shut)\s+(?:my\s+|the\s+)?phone\s+(?:light\b|flash\s*light|torch)\s+off\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),

        // ── Alarm ──
        IntentPattern(
            intentName = "set_alarm",
            regex = Regex(
                """(?:set|create|make)\s+(?:an?\s+)?alarm\s+(today|tomorrow|(?:next\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun))\s+(?:for|at|by)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                alarmTimeParams("${match.groupValues[1]} ${match.groupValues[2]}", clock())
            },
            requiredSlots = slotContract("set_alarm"),
        ),
        IntentPattern(
            intentName = "set_alarm",
            regex = Regex(
                """(?:set|create|make)\s+(?:an?\s+)?alarm\s+(?:for|at)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> alarmTimeParams(match.groupValues[1].trim(), clock()) },
            reject = { alarmNamesDayOfMonth(it) },
            requiredSlots = slotContract("set_alarm"),
        ),
        IntentPattern(
            intentName = "set_alarm",
            regex = Regex(
                """(?:wake|get)\s+me\s+up\s+(?:at|by)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> alarmTimeParams(match.groupValues[1].trim(), clock(), wake = true) },
            reject = { alarmNamesDayOfMonth(it) },
            requiredSlots = slotContract("set_alarm"),
        ),
        // "wake me up <day> at <time>" — day-anchored wake alarm
        IntentPattern(
            intentName = "set_alarm",
            regex = Regex(
                """(?:wake|get)\s+me\s+up\s+(today|tomorrow|(?:next\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun))\s+(?:at|by)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                alarmTimeParams("${match.groupValues[1]} ${match.groupValues[2]}", clock(), wake = true)
            },
            requiredSlots = slotContract("set_alarm"),
        ),
        IntentPattern(
            intentName = "set_alarm",
            regex = Regex(
                """alarm\s+(?:for|at)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> alarmTimeParams(match.groupValues[1].trim(), clock()) },
            reject = { alarmNamesDayOfMonth(it) },
            requiredSlots = slotContract("set_alarm"),
        ),
        // ── Reminder (task + date → list item with notification) ──
        // "remind me to <task> on <day> at <time>" or "remind me about <task> on <day> at <time>" — complete
        IntentPattern(
            intentName = "add_reminder",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?remind\s+me\s+(?:to|about)\s+(?!(?:get|wake)\s+up\b)(.+?)\s+(?:on\s+)?(today|tomorrow|tonight|this\s+evening|(?:this\s+|next\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)|(?<!\b(?:the|a|an|this|some|in|to|of|for|with|from|into|my|your|our|his|her|their)\s)(?:next\s+)?(?:mon|tues?|wed|thurs?|fri|sat|sun))(?:\s+(morning|afternoon|evening|night))?\s+(?:at|by)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input ->
                val dayToken = reminderDayToken(match.groupValues[2])
                buildMap {
                    put("item", normalizeReminderItem(match.groupValues[1]))
                    put("day", normalizeDayName(dayToken))
                    putAll(reminderTimeParams(timeWithDayPart(match.groupValues[4].trim(), match.groupValues[3]), dayToken, input))
                }
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        // "remind me to <task> at <time>" — time without explicit day (dispatches directly)
        IntentPattern(
            intentName = "add_reminder",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?remind\s+me\s+to\s+(?!(?:get|wake)\s+up\b)(.+?)\s+(?:at|by)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input ->
                mapOf("item" to match.groupValues[1].trim()) + reminderTimeParams(match.groupValues[2].trim(), null, input)
            },
            // A time the reader sets nothing for ("10 arvo" said in a reminder with no afternoon window) asks for the time (#2824).
            requiredSlots = slotContract("add_reminder"),
        ),
        // "remind me at <time> [on] <day> to <task>" — task-bearing reminder must be routed as
        // add_reminder, NOT set_alarm. Must be before the bare "remind me at/by <time>" set_alarm
        // pattern to prevent task-bearing phrases like "remind me at 9am Monday" from matching
        // set_alarm when a task follows (e.g. "remind me at 9am Monday to call the dentist").
        IntentPattern(
            intentName = "add_reminder",
            regex = Regex(
                """remind\s+me\s+(?:at|by)\s+(.+?)\s+(?:on\s+)?(today|tomorrow|(?:next\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun))(?:\s+(morning|afternoon|evening|night))?\s+to\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input ->
                val dayToken = match.groupValues[2].trim().lowercase()
                buildMap {
                    put("item", match.groupValues[4].trim())
                    put("day", normalizeDayName(dayToken))
                    putAll(reminderTimeParams(timeWithDayPart(match.groupValues[1].trim(), match.groupValues[3]), dayToken, input))
                }
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        // "remind me this arvo at half four to <task>" (#2849): a day part before "at <time>" is read as the day part of the
        // time, so it reads as "half four this arvo", the same as "remind me at half four this arvo to <task>". The task stays verbatim.
        IntentPattern(
            intentName = "add_reminder",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?remind\s+me\s+(this\s+(?:arvo|afternoon|morning|evening)|arvo|afternoon|morning|evening)\s+(?:at|by)\s+(.+?(?:\s+to\s+(?:\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)(?:\s+(?:this\s+)?(?:arvo|afternoon))?)?)\s+to\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input ->
                mapOf("item" to match.groupValues[3].trim()) +
                    reminderTimeParams("${match.groupValues[2].trim()} ${match.groupValues[1].trim()}", null, input)
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        // "remind me at <time> to <task>" — task-bearing without explicit day (dispatches directly; handler handles missing day).
        // "quarter to 5 this arvo" keeps its clock idiom whole (#2824). A time the reader sets nothing for asks for the time.
        IntentPattern(
            intentName = "add_reminder",
            regex = Regex(
                """remind\s+me\s+(?:at|by)\s+(.+?(?:\s+to\s+\d{1,2}(?:\s+(?:this\s+)?(?:arvo|afternoon))?)?)\s+to\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input ->
                mapOf("item" to match.groupValues[2].trim()) + reminderTimeParams(match.groupValues[1].trim(), null, input)
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        // "remind me <day> at <time> to <task>" — task-bearing reminder before time
        IntentPattern(
            intentName = "add_reminder",
            regex = Regex(
                """^remind\s+me\s+(?:on\s+)?(today|tomorrow|tonight|this\s+evening|(?:next\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun))(?:\s+(morning|afternoon|evening|night))?\s+(?:at|by)\s+(.+?(?:\s+to\s+\d{1,2})?)\s+to\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input ->
                val dayToken = match.groupValues[1].trim().lowercase().let { if (it.startsWith("this")) "tonight" else it }
                buildMap {
                    put("item", normalizeReminderItem(match.groupValues[4].trim()))
                    put("day", normalizeDayName(dayToken))
                    putAll(reminderTimeParams(timeWithDayPart(match.groupValues[3].trim(), match.groupValues[2]), dayToken, input))
                }
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        // "set a reminder for <time> <day> to <task>" — task-bearing reminder
        IntentPattern(
            intentName = "add_reminder",
            regex = Regex(
                """^(?:set|create|make)\s+(?:an?\s+)?reminder\s+(?:for|at)\s+(.+?)\s+(today|tomorrow|tonight|(?:next\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun))\s+to\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input ->
                val dayToken = match.groupValues[2].trim().lowercase()
                buildMap {
                    put("item", normalizeReminderItem(match.groupValues[3].trim()))
                    put("day", normalizeDayName(dayToken))
                    putAll(reminderTimeParams(match.groupValues[1].trim(), dayToken, input))
                }
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        // "remind me to/about <task> on <day>" — needs time slot-fill
        IntentPattern(
            intentName = "add_reminder",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?remind\s+me\s+(?:to|about)\s+(.+?)\s+on\s+(today|tomorrow|(?:next\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun))\s*[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                mapOf(
                    "item" to normalizeReminderItem(match.groupValues[1]),
                    "day" to normalizeDayName(match.groupValues[2].trim().lowercase()),
                )
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        // "remind me to <task> <day> <day part>": the time is asked next and the day part is kept for that question (#2164).
        // "wake up" and "get up" stay out so they fall through to the model.
        IntentPattern(
            intentName = "add_reminder",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?remind\s+me\s+to\s+(?!(?:get|wake)\s+up\b)(.+?)\s+(?:on\s+)?(today|tomorrow|(?:next\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun))\s+(morning|afternoon|evening|night)\s*[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                mapOf(
                    "item" to normalizeReminderItem(match.groupValues[1].replace(Regex("""\s+(?:for|on|at|by)$"""), "")),
                    "day" to normalizeDayName(match.groupValues[2].trim().lowercase()),
                    DAY_PART_PARAM to match.groupValues[3].lowercase(),
                )
            },
            requiredSlots = slotContract("add_reminder"),
        ),

        // "remind me to <task> <day>" (day without 'on') — dispatches directly
        IntentPattern(
            intentName = "add_reminder",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?remind\s+me\s+to\s+(.+?)\s+(today|tomorrow|(?:next\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun))\s*[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                mapOf(
                    "item" to normalizeReminderItem(match.groupValues[1]),
                    "day" to normalizeDayName(match.groupValues[2].trim().lowercase()),
                )
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        // Bare reminder requests with no task or schedule: ask for the item, then the time.
        IntentPattern(
            intentName = "add_reminder",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:remind\s+me|(?:set|create|make|add)\s+(?:an?\s+)?rem(?:in|ain)der)\s*[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = slotContract("add_reminder"),
            bareRequest = true,
        ),
        // Imperative reminder requests without a schedule — retain the task and start slot-filling.
        IntentPattern(
            intentName = "add_reminder",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?remind\s+me\s+(?:to\s+(?!(?:get|wake)\s+up\b)|about\s+)(?!(?:.+\s+)?(?:today|tomorrow|(?:next\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun))\s*[.!?]*$)(.+?)\s*[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input ->
                buildMap {
                    put("item", normalizeReminderItem(match.groupValues[1]))
                    // "tonight" stays as the cue, so the time answer means PM today (#2132).
                    if (endsWithEveningCue(input)) put("day", "tonight")
                }
            },
            requiredSlots = slotContract("add_reminder"),
        ),
        IntentPattern(
            intentName = "add_reminder",
            regex = Regex(
                """^(?:set|create|make)\s+(?:an?\s+)?reminder\s+(?:to|about)\s+(.+?)\s*[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("item" to normalizeReminderItem(match.groupValues[1])) },
            requiredSlots = slotContract("add_reminder"),
        ),
        IntentPattern(
            intentName = "add_reminder",
            regex = Regex(
                """^(?:don't|do not)\s+let\s+me\s+forget\s+(?:to|about)\s+(.+?)\s*[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("item" to normalizeReminderItem(match.groupValues[1])) },
            requiredSlots = slotContract("add_reminder"),
        ),
        IntentPattern(
            intentName = "set_alarm",
            regex = Regex(
                """remind\s+me\s+(?:on\s+)?(tomorrow|today|tonight|(?:next\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun))\s+(?:at|by)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input ->
                val day = match.groupValues[1]
                val time = match.groupValues[2]
                if (day.lowercase() != "tonight" && isCalendarBareHour(time)) {
                    calendarBareHourParams(time, day.lowercase(), input)
                } else {
                    remindAlarmParams("$day $time")
                }
            },
        ),
        // "remind me at/by <time>" → set_alarm
        IntentPattern(
            intentName = "set_alarm",
            regex = Regex(
                """remind\s+me\s+(?:at|by)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input ->
                val time = match.groupValues[1].trim()
                if (isCalendarBareHour(time)) calendarBareHourParams(time, null, input) else remindAlarmParams(time)
            },
            reject = { alarmNamesDayOfMonth(it) },
        ),
        // "wake me at/by <time>" (without "up") → set_alarm
        IntentPattern(
            intentName = "set_alarm",
            regex = Regex(
                """wake\s+me\s+(?:at|by)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> alarmTimeParams(match.groupValues[1].trim(), clock(), wake = true) },
            reject = { alarmNamesDayOfMonth(it) },
            requiredSlots = slotContract("set_alarm"),
        ),
        // "alarm <time>" without preposition → set_alarm
        IntentPattern(
            intentName = "set_alarm",
            regex = Regex(
                """^alarm\s+(\d{1,2}(?::\d{2})?\s*(?:am|pm))""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> alarmParams(match.groupValues[1].trim()) },
        ),
        // "<time> alarm" order → set_alarm
        IntentPattern(
            intentName = "set_alarm",
            regex = Regex(
                """^(\d{1,2}(?::\d{2})?\s*(?:am|pm))\s+alarm\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> alarmParams(match.groupValues[1].trim()) },
        ),
        // "set an alarm" / "create an alarm" (no time given) → ask for time
        IntentPattern(
            intentName = "set_alarm",
            regex = Regex(
                """^(?:set|create|make)\s+(?:an?\s+)?alarm$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = mapOf(
                "time" to com.kernel.ai.core.skills.slot.SlotSpec(
                    name = "time",
                    promptTemplate = "What time would you like the alarm set for?",
                ),
            ),
            bareRequest = true,
        ),
        // "set me an alarm" / "set up an alarm" / "set another alarm" → the same question
        IntentPattern(
            intentName = "set_alarm",
            regex = Regex(
                """^(?:set\s+up|(?:set|create|make)(?:\s+me)?)\s+(?:an?\s+|another\s+)?(?:new\s+)?alarm$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = mapOf(
                "time" to com.kernel.ai.core.skills.slot.SlotSpec(
                    name = "time",
                    promptTemplate = "What time would you like the alarm set for?",
                ),
            ),
            bareRequest = true,
            onlyAlone = true,
        ),

        // ── Cancel Alarm ──
        IntentPattern(
            intentName = "cancel_alarm",
            regex = Regex(
                """(?:cancel|delete|remove|dismiss|clear|turn\s+off|stop|get\s+rid\s+of)\s+(?:(?:all\s+)?my\s+|the\s+|an?\s+|all\s+)?(?:\S+\s+)*alarms?(?!\s+ringing\b)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> PlainAllCancel.paramsOf(match.value) },
        ),

        // ── Cancel Timer ──
        // These must appear before set_timer — "cancel the 10 minute timer" substring-matches set_timer
        // patterns unless cancel intents take priority in the list.
        // Explicit "turn off" pattern first — long alternation groups can misbehave on Android's regex engine
        IntentPattern(
            intentName = "cancel_timer",
            regex = Regex(
                """turn\s+off\s+(?:(all|both|my|our|the|that|a)\s+)?(timers?|countdowns?)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val quantifier = match.groupValues[1]
                val noun = match.groupValues[2]
                when {
                    quantifier.equals("both", ignoreCase = true) -> mapOf("count" to "2")
                    quantifier.equals("all", ignoreCase = true) ||
                        noun.endsWith("s", ignoreCase = true) -> mapOf("all" to "true")
                    else -> emptyMap()
                }
            },
        ),
        // "switch the timer off" — verb-object-off order, which the "turn off" rule above does not cover (#2292).
        IntentPattern(
            intentName = "cancel_timer",
            regex = Regex(
                """(?:turn|switch)\s+(?:(all|both|my|our|the|that|a)\s+)?(timers?|countdowns?)\s+off\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val quantifier = match.groupValues[1]
                val noun = match.groupValues[2]
                when {
                    quantifier.equals("both", ignoreCase = true) -> mapOf("count" to "2")
                    quantifier.equals("all", ignoreCase = true) ||
                        noun.endsWith("s", ignoreCase = true) -> mapOf("all" to "true")
                    else -> emptyMap()
                }
            },
        ),
        // cancel_timer_named must come before the generic cancel_timer patterns
        IntentPattern(
            intentName = "cancel_timer_named",
            regex = Regex(
                """(?:cancel|stop|dismiss|delete|remove|clear|get\s+rid\s+of)\s+the\s+(?!timer\b)([^,.;:!?]+?)\s+timer\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val name = match.groupValues.getOrNull(1)?.trim() ?: ""
                if (name.isNotBlank()) mapOf("name" to name) else emptyMap()
            },
        ),
        IntentPattern(
            intentName = "cancel_timer_named",
            regex = Regex(
                """(?:cancel|stop|dismiss|delete|remove|clear|get\s+rid\s+of)\s+(?:my\s+)?(?!(?:my|the|our|that)\s+timer\b)(\w[\w\s]+?)\s+timer\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val name = match.groupValues.getOrNull(1)?.trim() ?: ""
                if (name.isNotBlank()) mapOf("name" to name) else emptyMap()
            },
        ),
        IntentPattern(
            intentName = "cancel_timer",
            regex = Regex(
                """(?:cancel|stop|clear|delete|end|dismiss|remove|get\s+rid\s+of)\s+(?:(all|both|my|our|the|that|a)\s+)?(timers?|countdowns?)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val quantifier = match.groupValues[1]
                val noun = match.groupValues[2]
                when {
                    quantifier.equals("both", ignoreCase = true) -> mapOf("count" to "2")
                    quantifier.equals("all", ignoreCase = true) ||
                        noun.endsWith("s", ignoreCase = true) -> mapOf("all" to "true")
                    else -> emptyMap()
                }
            },
        ),

        // ── List Timers ──
        IntentPattern(
            intentName = "list_timers",
            regex = Regex(
                """(?:list|show|what|how\s+many)\b.{0,20}\btimers?\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "list_timers",
            regex = Regex(
                """timers?\s+(?:do\s+I\s+have|are\s+running|running)\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),

        // ── Timer Remaining ──
        IntentPattern(
            intentName = "get_timer_remaining",
            regex = Regex(
                """how\s+(?:long|much\s+time)\s+(?:is\s+)?(?:left|remaining)\b.{0,30}\btimer\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, raw ->
                val nameMatch = Regex("""(?:the\s+)?(\w+)\s+timer""", RegexOption.IGNORE_CASE).find(raw)
                val name = nameMatch?.groupValues?.getOrNull(1)
                    ?.takeIf { it !in setOf("the", "my", "a", "an", "timer") }
                if (name != null) mapOf("name" to name) else emptyMap()
            },
        ),
        IntentPattern(
            intentName = "get_timer_remaining",
            regex = Regex(
                """how\s+long\s+until\s+(?:the\s+)?timer\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "get_timer_remaining",
            regex = Regex(
                """timer\s+(?:time\s+)?remaining\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "get_timer_remaining",
            regex = Regex(
                """(?:get|show|what(?:'s|\s+is))\s+(?:the\s+)?time\s+remaining\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "get_timer_remaining",
            regex = Regex(
                """how\s+much\s+time\s+(?:is|as)\s+remaining\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),

        // ── Timer (set) ──
        IntentPattern(
            intentName = "set_timer",
            regex = Regex(
                """(?:set|start|create)\s+(?:a\s+)?(?:timer|countdown)\s+(?:for\s+)?(\d+)(?:\s*|-)(hours?|hrs?|minutes?|mins?|seconds?|secs?|h|m|s)(?:\s+(?:and\s+)?(\d+)(?:\s*|-)(minutes?|mins?|seconds?|secs?|m|s))?""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input -> parseTimerDuration(match, input) },
        ),
        IntentPattern(
            intentName = "set_timer",
            regex = Regex(
                """(?:timer|countdown)\s+(?:for\s+)?(\d+)(?:\s*|-)(hours?|hrs?|minutes?|mins?|seconds?|secs?|h|m|s)(?:\s+(?:and\s+)?(\d+)(?:\s*|-)(minutes?|mins?|seconds?|secs?|m|s)\b)?""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input -> parseTimerDuration(match, input) },
        ),
        // "5 minute timer" / "5 minute egg timer" / "3 minute pasta timer"
        IntentPattern(
            intentName = "set_timer",
            regex = Regex(
                """(\d+)(?:\s*|-)(hours?|hrs?|minutes?|mins?|seconds?|secs?|h|m|s)\s+.*?timer""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input -> parseTimerDuration(match, input) },
        ),

        // STT drops the "r" from "timer" ("set of 30 second time", #2176). Only a duration directly before
        // "time" after set/start/create counts, so "set a time for 5pm" and "what time is it" stay out.
        IntentPattern(
            intentName = "set_timer",
            regex = Regex(
                """^(?:set|start|create)\s+(?:(?:a|an|of|the)\s+)?(\d+)(?:\s*|-)(hours?|hrs?|minutes?|mins?|seconds?|secs?|h|m|s)\s+time[\s.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input -> parseTimerDuration(match, input) },
        ),
        // "remind me in <N> <unit>" → set_timer
        IntentPattern(
            intentName = "set_timer",
            regex = Regex(
                """remind\s+me\s+in\s+(\d+)(?:\s*|-)(hours?|minutes?|mins?|seconds?|secs?|h|m|s)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input -> parseTimerDuration(match, input) },
        ),
        // "time me for <N> <unit>" → set_timer
        IntentPattern(
            intentName = "set_timer",
            regex = Regex(
                """time\s+me\s+(?:for\s+)?(\d+)(?:\s*|-)(hours?|minutes?|mins?|seconds?|secs?|h|m|s)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input -> parseTimerDuration(match, input) },
        ),
        // "start a one hour timer" / "set a half hour timer" — written-out durations before open_app
        IntentPattern(
            intentName = "set_timer",
            regex = Regex(
                """(?:set|start|create)\s+(?:a\s+)?(?:$WRITTEN_TENS_COMPOUND|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|an?\s+|half\s+an?\s+)\s*(?:and\s+a\s+half\s+)?(?:hours?|hrs?|minutes?|mins?|seconds?|secs?)\s+(?:\w+\s+)*timer""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val lower = input.lowercase()
                val numMatch = Regex("""($WRITTEN_TENS_COMPOUND|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|an?)\s+(?:and\s+a\s+half\s+)?(hours?|hrs?|minutes?|mins?|seconds?|secs?)""").find(lower)
                val qty = numMatch?.let { writtenQuantity(it.groupValues[1]) }
                if (numMatch != null && qty != null) {
                    val unit = numMatch.groupValues[2]
                    val half = lower.contains("and a half") || lower.contains("and-a-half")
                    val seconds = when {
                        unit.startsWith("h") -> qty * 3600 + (if (half) 1800 else 0)
                        unit.startsWith("m") -> qty * 60 + (if (half) 30 else 0)
                        else -> qty + (if (half) 0 else 0)
                    }
                    mapOf("duration_seconds" to seconds.toString())
                } else {
                    emptyMap()
                }
            },
        ),
        // "set a timer for ten minutes" / "set a timer for forty five seconds" / "set a timer for half an hour":
        // asr4all writes durations as words. Amount through writtenQuantity; "half an hour" is 1800 s with no unit word.
        IntentPattern(
            intentName = "set_timer",
            regex = Regex(
                """(?:set|start|create)\s+(?:a\s+)?timer\s+for\s+(?:(half\s+an\s+hour)|($WRITTEN_AMOUNT)\s+(hours?|hrs?|minutes?|mins?|seconds?|secs?)\b(\s+and\s+a\s+half\b)?(?:\s+(?:and\s+)?($WRITTEN_AMOUNT)\s+(minutes?|mins?|seconds?|secs?)\b)?)(?!\s+and\b)""",
                RegexOption.IGNORE_CASE,
            ),
            reject = { match -> match.groupValues[1].isEmpty() && (writtenQuantity(match.groupValues[2]) == null || (match.groupValues[5].isNotEmpty() && writtenQuantity(match.groupValues[5]) == null)) },
            paramExtractor = { match, input ->
                val g = match.groupValues
                val seconds = if (g[1].isNotEmpty()) {
                    1800
                } else {
                    val unit = normalizeTimeUnit(g[3])
                    val first = writtenQuantity(g[2])?.let { toSeconds(it, unit) }
                    val half = if (g[4].isNotEmpty()) toSeconds(1, unit) / 2 else 0
                    val second = if (g[5].isNotEmpty()) writtenQuantity(g[5])?.let { toSeconds(it, normalizeTimeUnit(g[6])) } else 0
                    if (first == null || second == null) null else first + half + second
                }
                if (seconds == null) {
                    emptyMap()
                } else {
                    buildMap {
                        put("duration_seconds", seconds.toString())
                        WRITTEN_TIMER_LABEL_RE.find(input)?.let { put("label", it.groupValues[1].trim()) }
                    }
                }
            },
        ),
        // "set a timer" / "start a timer" (no duration given) → ask how long. The misheard forms are limited to
        // the three device-observed transcripts: "set a time", "set a tim" and "see a timer". The whole utterance must match.
        IntentPattern(
            intentName = "set_timer",
            regex = Regex(
                """^(?:(?:set|start|create)\s+(?:a\s+|the\s+)?(?:timer|countdown)|set\s+a\s+(?:time|tim)|see\s+a\s+timer)[\s.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = mapOf(
                "duration_seconds" to com.kernel.ai.core.skills.slot.SlotSpec(
                    name = "duration_seconds",
                    promptTemplate = "How long would you like the timer for?",
                ),
            ),
            bareRequest = true,
        ),


        // ── Stopwatch ──
        IntentPattern(
            intentName = "start_stopwatch",
            regex = Regex(
                """(?:start|begin|create|launch)\s+(?:the\s+)?stopwatch\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "pause_stopwatch",
            regex = Regex(
                """(?:pause|stop)\s+(?:the\s+)?stopwatch\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "resume_stopwatch",
            regex = Regex(
                """(?:resume|continue)\s+(?:the\s+)?stopwatch\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "lap_stopwatch",
            regex = Regex(
                """(?:(?:record|take|capture)\s+(?:a\s+)?)?(?:lap|split)\s+(?:the\s+)?stopwatch\b|(?:record|take|capture)\s+(?:a\s+)?(?:lap|split)\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "reset_stopwatch",
            regex = Regex(
                """(?:reset|clear)\s+(?:the\s+)?stopwatch\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "get_stopwatch_status",
            regex = Regex(
                """(?:what(?:'s|\s+is)\s+(?:my\s+|the\s+)stopwatch(?:\s+status)?|stopwatch\s+status|how\s+long\s+has\s+(?:my\s+|the\s+)?stopwatch\s+been\s+running|elapsed\s+time\s+(?:on|for)\s+(?:my\s+|the\s+)?stopwatch)\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),

        // "add something to the calendar for June 9th" / "put lunch in my calendar tomorrow"
        IntentPattern(
            intentName = "create_calendar_event",
            regex = Regex(
                """(?:add|create|schedule|put|book)\s+(?!(?:calendar\s+)?voice\s+memo\b)(?!note\b)(.{3,60}?)\s+(?:to|in|on|into)\s+(?:the\s+|my\s+)?calendar\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, raw -> extractCalendarHints(raw, calendarClock()) },
            requiredSlots = slotContract("create_calendar_event"),
        ),


        // "add dentist tonight at 3" / "add dentist this evening at 3", without "to my calendar" (#2521). The same
        // calendar handling asks "3am or 3pm?" for the bare hour. List, reminder, alarm, timer and note phrasing is
        // excluded, and so is anything that does not end on the time.
        IntentPattern(
            intentName = "create_calendar_event",
            regex = Regex(
                """^(?:add|create|schedule|book)\s+(?!.*\b(?:list|lists|to[\s-]*dos?|tasks?|playlist|memos?|reminders?|alarms?|timers?|notes?|important\s+date)\b)(?!(?:an?\s+)?(?:calendar\s+)?voice\s+memo\b)[^\d]{3,60}?(?:\s+for\s+\d{1,2})?\s+(?:tonight|this\s+evening)\s+at\s+\d{1,2}(?::\d{2})?(?:\s*(?:am|pm|a\.m\.|p\.m\.))?\s*[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, raw -> extractCalendarHints(raw, calendarClock()) },
            requiredSlots = slotContract("create_calendar_event"),
        ),

        // ── Calendar read ──
        // "what's on my calendar [today/tomorrow/this week]", "what do I have next week", "when is my next dentist appointment"
        IntentPattern(
            intentName = "read_calendar_events",
            regex = Regex(
                """^(?:what(?:'s|\s+is)|whats|anything)\s+(?:on|in)\s+my\s+(?:calendar|schedule|agenda)\b.*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, raw -> calendarReadParams(raw) },
        ),
        IntentPattern(
            intentName = "read_calendar_events",
            regex = Regex(
                """^(?!.*\blist\b)(?:what\s+do\s+i\s+have|what\s+have\s+i\s+got|do\s+i\s+have\s+(?:anything|something))\b.*\b(?:today|tomorrow|this\s+week|next\s+week|coming\s+up|upcoming)\b.*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, raw -> calendarReadParams(raw) },
        ),
        IntentPattern(
            intentName = "read_calendar_events",
            regex = Regex(
                """^when(?:[’']s|\s+is)\s+my\s+(?:next\s+)?(?!.*\b(?:birthday|anniversary)\b)(.{2,40}?)\s+(?:appointments?|meetings?|events?|class|booking|session|call)\s*\??$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { m, raw -> calendarReadParams(raw, keyword = m.groupValues[1].trim()) },
        ),

        // ── Calendar ──
        // "add/create/schedule/set up a [dentist/gym/meeting/event] [for/on] [date] [at time]"
        IntentPattern(
            intentName = "create_calendar_event",
            regex = Regex(
                """^(?:a\s+|an\s+)?(?:calendar\s+)?(?:appointment|meeting|event|session|booking)\b(?=.*\b(?:today|tomorrow|next\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)|this\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)|monday|tuesday|wednesday|thursday|friday|saturday|sunday|noon|midnight|\d{1,2}(?::\d{2})?\s*(?:am|pm|a\.?m\.?|p\.?m\.?))\b).*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, raw -> extractCalendarHints(raw, calendarClock()) },
            requiredSlots = slotContract("create_calendar_event"),
        ),
        IntentPattern(
            intentName = "create_calendar_event",
            regex = Regex(
                """(?:add|create|schedule|put|book|set(?:\s+up)?)\s+(?:a\s+|an\s+)?(?!(?:calendar\s+)?voice\s+memo\b)(?:calendar\s+)?(?:event|appointment|meeting|entry|invite|session|booking|class|lesson|training|assembly|gathering|get.?together)\b|(?:add|create|schedule|put|book|set(?:\s+up)?)\s+(?:a|an)\s+(?:calendar\s+)?(?:party|celebration)\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, raw -> extractCalendarHints(raw, calendarClock()) },
            requiredSlots = slotContract("create_calendar_event"),
        ),
        IntentPattern(
            intentName = "create_calendar_event",
            regex = Regex(
                """(?:set\s+up|schedule)\s+(?:a\s+|an\s+)?(?:meeting|appointment|event|session|booking)\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, raw -> extractCalendarHints(raw, calendarClock()) },
            requiredSlots = slotContract("create_calendar_event"),
        ),
        IntentPattern(
            intentName = "create_calendar_event",
            regex = Regex(
                """block\s+(?:out\s+)?(?:time\s+)?(?:on\s+(?:my\s+)?calendar\b|(?:this|next)\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|week|morning|afternoon|evening)\b|tomorrow\b)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, raw -> extractCalendarHints(raw, calendarClock()) },
            requiredSlots = slotContract("create_calendar_event"),
        ),
        IntentPattern(
            intentName = "create_calendar_event",
            regex = Regex(
                """put\s+.{3,40}\s+(?:in|on|into)\s+(?:my\s+)?calendar\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, raw -> extractCalendarHints(raw, calendarClock()) },
            requiredSlots = slotContract("create_calendar_event"),
        ),
        // "invite Sarah to my Friday dinner" / "invite John and Sarah to the team meeting"
        IntentPattern(
            intentName = "create_calendar_event",
            regex = Regex(
                """^invite\s+.+\s+to\s+(?:my\s+|the\s+|a\s+|an\s+)?.{3,}""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, raw -> extractCalendarHints(raw, calendarClock()) },
            requiredSlots = slotContract("create_calendar_event"),
        ),

        // "add dentist appointment next Tuesday" / "add gym session tomorrow"
        // Bare-noun calendar events with a day/date reference (no article required)
        IntentPattern(
            intentName = "create_calendar_event",
            regex = Regex(
                """(?:add|create|schedule|book|put)\s+(?:a\s+|an\s+)?(?:(?:appointment|meeting|event|session|booking|class|lesson|training|checkup|assembly|gathering|get\.?together)(?:s|es)?|(?:birthday|celebration)(?:s|es)?(?=\s+(?:party|celebration)s?\b|.*(?:\b(?:today|tomorrow|tonight|next|this|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b|\d))|(?:dentist|gym|school|dental|hair|haircut|massage|doctor|eye|therapy|soccer|football|basketball|cricket|tennis|swim|swimming|physical|surgery|consultation|interview|wedding|party|date|playdate|play\s+date|movie|film|concert|show|dinner|lunch|breakfast|brunch|coffee|drinks)\s+(?:(?:appointment|meeting|event|session|booking|class|lesson|training|checkup|assembly|gathering|get\.?together|birthday|celebration)(?:s|es)?(?:\s+(?:next\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|tomorrow|this\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|week|morning|afternoon)|on\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)))?|(?:next\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|tomorrow|this\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|week|morning|afternoon)|on\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))))""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, raw -> extractCalendarHints(raw, calendarClock()) },
            requiredSlots = slotContract("create_calendar_event"),
        ),
        // "set a dental appointment" / "book a hair appointment" — requires article "a/an" so
        // bare-noun forms like "add dentist appointment to my calendar" fall through to LLM.
        IntentPattern(
            intentName = "create_calendar_event",
            regex = Regex(
                """(?:add|create|schedule|put|book|set(?:\s+up)?)\s+(?:a|an)\s+(?!(?:calendar\s+)?voice\s+memo\b)(?!note\b)(?:\S+\s+){1,4}?(?:appointment|meeting|event|session|booking)\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, raw -> extractCalendarHints(raw, calendarClock()) },
            requiredSlots = slotContract("create_calendar_event"),
        ),

        // "set do not disturb on" / "set dnd mode on" (#1317). The unanchored verb rules below
        // don't include "set", so it fell through to the smart_home fallback. They also match
        // "turn do not disturb off" as ON, so the anchored OFF form must come first.
        IntentPattern(
            intentName = "toggle_dnd_off",
            regex = Regex(
                """^(?:set|turn)\s+(?:do\s+not\s+disturb|dnd)(?:\s+mode)?\s+off$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            bareRequest = true,
        ),
        IntentPattern(
            intentName = "toggle_dnd_on",
            regex = Regex(
                """^(?:set|turn)\s+(?:do\s+not\s+disturb|dnd)(?:\s+mode)?\s+on$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            bareRequest = true,
        ),
        // Verbless "quiet mode off" / "silent mode on" (#2279 review). The verb rules below need turn/switch/enable/put,
        // so these wordings fell through or matched the ON rule. Anchored so they cannot match inside a longer utterance.
        IntentPattern(
            intentName = "toggle_dnd_off",
            regex = Regex(
                """^(?:(?:the|my)\s+)?(?:do\s+not\s+disturb|dnd|silent\s+mode|quiet\s+mode)\s+off(?:[\s,]+(?:please|now|right\s+now|thanks|thank\s+you|cheers|mate|for\s+now|again))*[\s.!]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "toggle_dnd_on",
            regex = Regex(
                """^(?:(?:the|my)\s+)?(?:do\s+not\s+disturb|dnd|silent\s+mode|quiet\s+mode)\s+on(?:[\s,]+(?:please|now|right\s+now|thanks|thank\s+you|cheers|mate|for\s+now|again))*[\s.!]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // ── Do Not Disturb ──
        IntentPattern(
            intentName = "toggle_dnd_on",
            regex = Regex(
                """(?:turn|switch|enable|put)\s+(?:on\s+)?(?:do\s+not\s+disturb|dnd|silent\s+mode|quiet\s+mode)(?:\s+on)?(?!(?:(?!\b(?:until|till|for|when|while|at|and|then|but)\b)[^.?!])*\boff\b)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // "unmute/unsilence my phone/notifications" → toggle_dnd_off. Must come before the ON rules below, which match
        // the "mute"/"silence" substring of these phrases (#2279 review).
        IntentPattern(
            intentName = "toggle_dnd_off",
            regex = Regex(
                """\bun(?:mute|silence)\s+(?:my\s+)?(?:phone|notifications?|ringer|sounds?)\b(?![^.?!]*\b(?:calls?|mics?|microphones?)\b)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // "silence/mute my phone/notifications" → toggle_dnd_on
        IntentPattern(
            intentName = "toggle_dnd_on",
            regex = Regex(
                """\b(?:silence|mute|hush)\s+(?:my\s+)?(?:phone|notifications?)(?![^.?!]*\b(?:calls?|mics?|microphones?)\b)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "toggle_dnd_on",
            regex = Regex(
                """\b(?:silence|quieten?|mute)\s+(?:my\s+)?(?:phone|notifications?|ringer|sounds?)(?![^.?!]*\b(?:calls?|mics?|microphones?)\b)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "toggle_dnd_off",
            regex = Regex(
                """(?:turn|switch|disable|deactivate|put)\s+(?:off\s+)?(?:do\s+not\s+disturb|dnd|silent\s+mode|quiet\s+mode)(?:\s+off)?""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // Focus mode is the DND toggle (#2292): "turn on focus", "start focus mode", "turn off focus mode".
        IntentPattern(
            intentName = "toggle_dnd_on",
            regex = Regex(
                """\b(?:turn|switch|start|enable|activate|put)\s+(?:on\s+)?(?:the\s+|my\s+)?focus\s+mode\b(?!\s+off\b)|\b(?:(?:turn|switch|put)\s+on|enable|activate)\s+(?:the\s+|my\s+)?focus(?=(?:\s+(?:please|now))?[\s.!?]*$)|\b(?:turn|switch|put)\s+(?:the\s+|my\s+)?focus\s+on\b(?=[\s.!?]*$)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "toggle_dnd_off",
            regex = Regex(
                """\b(?:(?:turn|switch|shut|put)\s+off|disable|deactivate)\s+(?:the\s+|my\s+)?focus(?:\s+mode\b|(?=(?:\s+(?:please|now))?[\s.!?]*$))|\b(?:turn|switch|shut|put)\s+(?:the\s+|my\s+)?focus(?:\s+mode)?\s+off\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // "turn off silent" / "turn quiet on" — without "mode". "quiet hours" is the same DND toggle (#2292).
        IntentPattern(
            intentName = "toggle_dnd_off",
            regex = Regex(
                """(?:turn|switch)\s+(?:off\s+(?:silent|quiet)|(?:silent|quiet)\s+off)\b(?!\s+hours\s+(?:(?:on|in)\s+(?!(?:my|the)\s+(?:phone|mobile)\b)|for\b))""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "toggle_dnd_on",
            regex = Regex(
                """(?:turn|switch)\s+(?:on\s+(?:silent|quiet)|(?:silent|quiet)\s+on)\b(?!\s+hours\s+(?:(?:on|in)\s+(?!(?:my|the)\s+(?:phone|mobile)\b)|for\b))""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // "turn the ringer back on" is the unmute direction, matching the toggle_dnd_off label (#2292).
        IntentPattern(
            intentName = "toggle_dnd_off",
            regex = Regex(
                """(?:turn|switch)\s+(?:the\s+|my\s+)?ringer\s+(?:back\s+)?on\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // "quiet mode, switch it on" / "quiet mode, turn it off" (#2292).
        IntentPattern(
            intentName = "toggle_dnd_on",
            regex = Regex(
                """^(?:(?:the|my)\s+)?(?:do\s+not\s+disturb|dnd|silent\s+mode|quiet\s+mode)[\s,]+(?:switch|turn|put)\s+it\s+on[\s.!]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "toggle_dnd_off",
            regex = Regex(
                """^(?:(?:the|my)\s+)?(?:do\s+not\s+disturb|dnd|silent\s+mode|quiet\s+mode)[\s,]+(?:switch|turn|put)\s+it\s+off[\s.!]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // Terse: "DND on" / "DND off"
        IntentPattern(
            intentName = "toggle_dnd_on",
            regex = Regex(
                """^(?:dnd|do\s+not\s+disturb)\s+on$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "toggle_dnd_off",
            regex = Regex(
                """^(?:dnd|do\s+not\s+disturb)\s+off$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "toggle_dnd_on",
            regex = Regex(
                """^toggle\s+(?:dnd|do\s+not\s+disturb)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            bareRequest = true,
        ),

        // ── Battery ──
        IntentPattern(
            intentName = "get_battery",
            regex = Regex(
                """(?:battery|charge|power)\s+(?:level|status|percentage|left|remaining)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "get_battery",
            regex = Regex(
                """how\s+much\s+(?:battery|charge|power)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "get_battery",
            regex = Regex(
                """(?:check|show|get|what(?:'s| is))\s+(?:my\s+|the\s+)?(?:battery|charge|power)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // "am I / is my phone charging?" → get_battery
        IntentPattern(
            intentName = "get_battery",
            regex = Regex(
                """(?:am\s+i|is\s+(?:my\s+)?(?:phone|device))\s+charging""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // "how's my battery?" → get_battery
        IntentPattern(
            intentName = "get_battery",
            regex = Regex(
                """how(?:'?s|\s+is)\s+my\s+(?:battery|charge|power)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // "battery" — bare single-word query
        IntentPattern(
            intentName = "get_battery",
            regex = Regex(
                """^(?:battery|charge\s+level|power\s+level)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            bareRequest = true,
        ),
        // "running low on battery" — bare form; conversational "am I running low?" → fallthrough to classifier
        IntentPattern(
            intentName = "get_battery",
            regex = Regex(
                """^(?:running|run)\s+low\s+on\s+(?:battery|charge|power)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),

        // ── Time / Date ──
        // query_type drives the response format in NativeIntentHandler.getTime():
        //   "time"        → just the time (e.g. "It's 7:27 PM")
        //   "date"        → just the date (e.g. "Today is Thursday, 16 April 2026")
        //   "day_of_week" → just the weekday name
        //   "year"        → just the year
        //   "month"       → just the month name
        //   "week"        → week number
        //   (absent)      → full datetime (fallback)
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what\s+time\s+is\s+it\s+in\s+(.+?)\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                parseWorldTimeLocation(match.groupValues[1])?.let { location ->
                    mapOf("query_type" to "time", "location" to location)
                } ?: mapOf("query_type" to "time")
            },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s| is)\s+(?:the\s+)?(?:current\s+)?time\s+in\s+(.+?)\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                parseWorldTimeLocation(match.groupValues[1])?.let { location ->
                    mapOf("query_type" to "time", "location" to location)
                } ?: mapOf("query_type" to "time")
            },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """(?:current\s+)?time\s+in\s+(.+?)\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                parseWorldTimeLocation(match.groupValues[1])?.let { location ->
                    mapOf("query_type" to "time", "location" to location)
                } ?: mapOf("query_type" to "time")
            },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s| is)\s+the\s+day\s+of\s+the\s+week\s+tomorrow\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "day_of_week", "relative_day" to "tomorrow") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what\s+day\s+of\s+the\s+week\s+is\s+tomorrow\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "day_of_week", "relative_day" to "tomorrow") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what\s+day\s+is(?:\s+it)?\s+tomorrow\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "day_of_week", "relative_day" to "tomorrow") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s| is)\s+tomorrow'?s\s+date\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "date", "relative_day" to "tomorrow") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what\s+date\s+is\s+tomorrow\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "date", "relative_day" to "tomorrow") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s|\s+is|\s+was)\s+the\s+date\s+tomorrow\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "date", "relative_day" to "tomorrow") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s| was| is)\s+the\s+day\s+of\s+the\s+week\s+yesterday\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "day_of_week", "relative_day" to "yesterday") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what\s+day\s+of\s+the\s+week\s+was\s+yesterday\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "day_of_week", "relative_day" to "yesterday") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what\s+(?:was\s+the\s+day|day\s+was(?:\s+it)?)\s+yesterday\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "day_of_week", "relative_day" to "yesterday") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s| was| is)\s+yesterday'?s\s+date\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "date", "relative_day" to "yesterday") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what\s+date\s+was\s+yesterday\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "date", "relative_day" to "yesterday") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s|\s+was|\s+is)\s+the\s+date\s+yesterday\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "date", "relative_day" to "yesterday") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s|\s+is)\s+the\s+date\s+in\s+(\d+)\s+days\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query_type" to "date", "offset_days" to match.groupValues[1]) },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s|\s+is)\s+the\s+day(?:\s+of\s+the\s+week)?\s+in\s+(\d+)\s+days\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query_type" to "day_of_week", "offset_days" to match.groupValues[1]) },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s|\s+was|\s+is)\s+the\s+date\s+(\d+)\s+days\s+ago\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query_type" to "date", "offset_days" to "-${match.groupValues[1]}") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:\s+day\s+was(?:\s+it)?|\s+was\s+the\s+day)(?:\s+of\s+the\s+week)?\s+(\d+)\s+days\s+ago\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query_type" to "day_of_week", "offset_days" to "-${match.groupValues[1]}") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s| is)\s+(?:the\s+)?(?:current\s+)?(time|date|day)\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                when (match.groupValues[1].lowercase()) {
                    "time" -> mapOf("query_type" to "time")
                    "date" -> mapOf("query_type" to "date")
                    "day" -> mapOf("query_type" to "day_of_week")
                    else -> emptyMap()
                }
            },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what\s+time\s+is\s+it""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "time") },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """(?:tell|give)\s+me\s+(?:the\s+)?(time|date)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                when (match.groupValues[1].lowercase()) {
                    "time" -> mapOf("query_type" to "time")
                    "date" -> mapOf("query_type" to "date")
                    else -> emptyMap()
                }
            },
        ),
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what\s+(day|date)\s+is\s+(?:it(?:\s+today)?|today)\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                when (match.groupValues[1].lowercase()) {
                    "day" -> mapOf("query_type" to "day_of_week")
                    "date" -> mapOf("query_type" to "date")
                    else -> emptyMap()
                }
            },
        ),
        // "what day of the week is it" — explicit pattern so it doesn't fall to LLM
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what\s+day\s+of\s+the\s+week\s+(?:is\s+it|it\s+is|are\s+we\s+in)\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "day_of_week") },
        ),
        // Pattern: "what's today's date" / "what is today's date" (must be before broader "what is today")
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s| is)\s+today'?s\s+(?:date|day)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "date") },
        ),
        // Pattern: "what is today" / "what's today"
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s| is)\s+today""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "date") },
        ),
        // Pattern: "what year is it" / "what year are we in"
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what\s+year\s+(?:is\s+it|are\s+we\s+in|is\s+this)\s*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "year") },
        ),
        // Pattern: "what year is it currently" / "what's the year"
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s| is)\s+(?:the\s+)?(?:current\s+)?year\s*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "year") },
        ),
        // Pattern: "is it still Monday" / "is it Monday today" / "is today Monday" / "is it Friday today"
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """(?:is\s+it\s+(?:still\s+)?|is\s+today\s+)(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)(?:\s+today)?\s*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("query_type" to "day_of_week") },
        ),
        // Pattern: "what month is it" / "what week is it" / "what month are we in"
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what\s+(month|week)\b\s+(?:is\s+it|are\s+we\s+in|is\s+this)\s*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                when (match.groupValues[1].lowercase()) {
                    "month" -> mapOf("query_type" to "month")
                    "week" -> mapOf("query_type" to "week")
                    else -> emptyMap()
                }
            },
        ),
        // Pattern: "what's the month" / "what's the week"
        IntentPattern(
            intentName = "get_time",
            regex = Regex(
                """what(?:'s| is)\s+(?:the\s+)?(?:current\s+)?(month|week)\s*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                when (match.groupValues[1].lowercase()) {
                    "month" -> mapOf("query_type" to "month")
                    "week" -> mapOf("query_type" to "week")
                    else -> emptyMap()
                }
            },
        ),

        // ── Weather ──
        // Multi-day forecast (digit): "what's the forecast for the next 7 days" /
        // "what's the weather forecast for the next 7 days"

        // "What's the forecast for Bundaberg this weekend?" — the period is emitted
        // explicitly here; other weekend phrasings are covered centrally by the
        // weather normaliser (period=weekend) so none of them degrade to current
        // conditions or the 3-day unspecified-forecast default (#1455).
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what(?:'s| is)\s+)?(?:the\s+)?forecast\s+for\s+([\w\s,]+)\s+this\s+weekend\s*[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val params = mutableMapOf<String, String>()
                val location = match.groupValues[1].trim()
                if (location.isNotBlank()) params["location"] = location
                params["period"] = "weekend"
                params
            },
            requiredSlots = emptyMap(),
        ),

        // "What's the 5 day forecast?" / "What's the 5-day forecast?" — exact Learn wording + hyphen variant
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what(?:'s| is)\s+)?(?:the\s+)?(\d+)\s*[ -]?\s*day\s+(?:weather\s+)?forecast\s*[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val params = mutableMapOf("forecast_days" to match.groupValues[1])
                params
            },
            requiredSlots = emptyMap(),
        ),
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what(?:'s| is)\s+)?(?:the\s+)?(?:weather\s+)?forecast\s+for\s+the\s+next\s+(\d+)\s+days[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[1].takeIf { it != "1" }
                buildMap<String, String> {
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // "what's the weather forecast for the next N days in <city>"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what(?:'s| is)\s+)?(?:the\s+)?(?:weather\s+)?forecast\s+for\s+the\s+next\s+(\d+)\s+days\s+(?:in|for|at)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[1].takeIf { it != "1" }
                val location = match.groupValues[2].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // Multi-day forecast (digit): "how's the weather looking for the next 5 days"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """how(?:'s|\s+is)\s+(?:the\s+)?weather\s+looking\s+(?:for|over)\s+the\s+next\s+(\d+)\s+days[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[1].takeIf { it != "1" }
                buildMap<String, String> {
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // "how's the weather over the next N days"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """how(?:'s|\s+is)\s+(?:the\s+)?weather\s+(?:for|over)\s+the\s+next\s+(\d+)\s+days[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[1].takeIf { it != "1" }
                buildMap<String, String> {
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // "what's the weather looking like over the next N days"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """what(?:'s|\s+is)\s+the\s+weather\s+looking\s+like\s+(?:for|over)\s+the\s+next\s+(\d+)\s+days[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[1].takeIf { it != "1" }
                buildMap<String, String> {
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // ── Location-aware over variants ──
        // "how's the weather over the next N days in <city>"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """how(?:'s| is)\s+(?:the\s+)?weather\s+(?:for|over)\s+the\s+next\s+(\d+)\s+days\s+(?:in|for|at)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[1].takeIf { it != "1" }
                val location = match.groupValues[2].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // "what's the weather looking like over the next N days in <city>"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """what(?:'s| is)\s+the\s+weather\s+looking\s+like\s+(?:for|over)\s+the\s+next\s+(\d+)\s+days\s+(?:in|for|at)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[1].takeIf { it != "1" }
                val location = match.groupValues[2].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // "how's the weather looking over the next N days in <city>"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """how(?:'s| is)\s+(?:the\s+)?weather\s+looking\s+(?:for|over)\s+the\s+next\s+(\d+)\s+days\s+(?:in|for|at)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[1].takeIf { it != "1" }
                val location = match.groupValues[2].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // Multi-day forecast (digit): "7 day weather forecast for Brisbane" / "7-day weather forecast for Brisbane"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(\d+)\s*[ -]?\s*day\s+(?:weather\s+)?forecast\s+(?:in|for|at)\s+([\p{L}\p{M}\p{Nd}_\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[1].takeIf { it != "1" }
                val location = match.groupValues[2].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // Multi-day forecast (digit): "what's the weather forecast for Paris next 4 days"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """what(?:'s| is)\s+the\s+weather\s+forecast\s+(?:for|over)\s+([\w\s,]+?)(?:\s+(?:for|over)\s+the)?\s+next\s+(\d+)\s+days""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[2].takeIf { it != "1" }
                val location = match.groupValues[1].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // ── Location-aware multi-day forecast patterns (must precede generic ones) ──
        // Digit, location before "next N days": "what's the weather for Brisbane next 3 days"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """what(?:'s| is)\s+the\s+weather\s+(?:for|over)\s+(?!the\s+next|a\s+next|an\s+next)([\w\s,]+?)(?:\s+(?:for|over)\s+the)?\s+next\s+(\d+)\s+days""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[2].takeIf { it != "1" }
                val location = match.groupValues[1].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // Digit, location after "next N days in <city>": "what's the weather for the next 3 days in Paris"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """what(?:'s| is)\s+the\s+weather\s+(?:for|over)\s+the\s+next\s+(\d+)\s+days\s+(?:in|for|at)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[1].takeIf { it != "1" }
                val location = match.groupValues[2].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // Word, location before "next N days": "what's the weather for Brisbane next seven days"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """what(?:'s| is)\s+the\s+weather\s+(?:for|over)\s+(?!the\s+next|a\s+next|an\s+next)([\w\s,]+?)(?:\s+(?:for|over)\s+the)?\s+next\s+(one|two|three|four|five|six|seven|eight|nine|ten)\s+days""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val wordToNum = mapOf(
                    "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
                    "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
                )
                val daysWord = match.groupValues[2].takeIf { it != "one" }
                val location = match.groupValues[1].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    if (daysWord != null) put("forecast_days", wordToNum[daysWord.lowercase()] ?: daysWord)
                }
            },
        ),
        // Word, location after "next N days in <city>": "what's the weather for the next seven days in Paris"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """what(?:'s|\s+is)\s+the\s+weather\s+(?:for|over|looking\s+like)\s+the\s+next\s+(few|one|two|three|four|five|six|seven|eight|nine|ten)\s+days\s+(?:in|for|at)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val wordToNum = mapOf(
                    "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
                    "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
                )
                val daysWord = match.groupValues[1].takeIf { it != "one" }
                val location = match.groupValues[2].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    if (daysWord != null) put("forecast_days", when (daysWord.lowercase()) { "few" -> "3"; else -> wordToNum[daysWord.lowercase()] ?: daysWord })
                }
            },
        ),
        // Multi-day forecast (word): "what's the forecast for the next seven days" /
        // "what's the weather forecast for the next seven days"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what(?:'s| is)\s+)?(?:the\s+)?(?:weather\s+)?forecast\s+(?:for|over)\s+the\s+next\s+(one|two|three|four|five|six|seven|eight|nine|ten)\s+days""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val wordToNum = mapOf(
                    "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
                    "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
                )
                val daysWord = match.groupValues[1].takeIf { it != "one" }
                buildMap<String, String> {
                    if (daysWord != null) put("forecast_days", wordToNum[daysWord.lowercase()] ?: daysWord)
                }
            },
        ),
        // Multi-day forecast (word): "how's the weather looking for the next five days"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """how(?:'s|\s+is)\s+(?:the\s+)?weather\s+looking\s+(?:for|over)\s+the\s+next\s+(few|one|two|three|four|five|six|seven|eight|nine|ten)\s+days""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val wordToNum = mapOf(
                    "few" to "3",
                    "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
                    "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
                )
                val daysWord = match.groupValues[1].takeIf { it != "one" }
                buildMap<String, String> {
                    if (daysWord != null) put("forecast_days", wordToNum[daysWord.lowercase()] ?: daysWord)
                }
            },
        ),
        // Multi-day forecast (word): "three day weather forecast for Auckland"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(one|two|three|four|five|six|seven|eight|nine|ten)\s+day\s+(?:weather\s+)?forecast\s+(?:in|for|at|over)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val wordToNum = mapOf(
                    "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
                    "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
                )
                val daysWord = match.groupValues[1].takeIf { it != "one" }
                val location = match.groupValues[2].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    if (daysWord != null) put("forecast_days", wordToNum[daysWord.lowercase()] ?: daysWord)
                }
            },
        ),
        // Multi-day forecast (digit): "what's the weather for the next N days" (no "forecast" word)
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what|how)(?:'s| is)\s+the\s+weather\s+(?:for|over|like(?:\s+(?:for|over))?|looking\s+like(?:\s+(?:for|over))?)\s+the\s+next\s+(\d+)\s+days[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[1].takeIf { it != "1" }
                buildMap<String, String> {
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // Multi-day forecast (word): "what's the weather for the next seven days" (no "forecast" word)
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what|how)(?:'s|\s+is)\s+the\s+weather\s+(?:for|over|like(?:\s+(?:for|over))?|looking\s+like(?:\s+(?:for|over))?)\s+the\s+next\s+(few|one|two|three|four|five|six|seven|eight|nine|ten)\s+days[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val wordToNum = mapOf(
                    "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
                    "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
                )
                val daysWord = match.groupValues[1].takeIf { it != "one" }
                buildMap<String, String> {
                    if (daysWord != null) put("forecast_days", when (daysWord.lowercase()) { "few" -> "3"; else -> wordToNum[daysWord.lowercase()] ?: daysWord })
                }
            },
        ),
        // ── Location-aware next-N-days variants ──
        // "what's the weather for the next N days in <city>"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what|how)(?:'s| is)\s+the\s+weather\s+(?:for|over|like(?:\s+(?:for|over))?|looking\s+like(?:\s+(?:for|over))?)\s+the\s+next\s+(\d+)\s+days\s+(?:in|for|at)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[1].takeIf { it != "1" }
                val location = match.groupValues[2].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // "what's the weather for the next N days in <city>" (word form)
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what|how)(?:'s|\s+is)\s+the\s+weather\s+(?:for|over|like(?:\s+(?:for|over))?|looking\s+like(?:\s+(?:for|over))?)\s+the\s+next\s+(few|one|two|three|four|five|six|seven|eight|nine|ten)\s+days\s+(?:in|for|at)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val wordToNum = mapOf(
                    "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
                    "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
                )
                val daysWord = match.groupValues[1].takeIf { it != "one" }
                val location = match.groupValues[2].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    if (daysWord != null) put("forecast_days", when (daysWord.lowercase()) { "few" -> "3"; else -> wordToNum[daysWord.lowercase()] ?: daysWord })
                }
            },
        ),
        // Tomorrow weather: "is it going to rain tomorrow", "will it rain tomorrow"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:will\s+it\s+rain\s+tomorrow\s*[.!?]*$|is\s+it\s+(?:going\s+to|gonna)\s+rain\s+tomorrow\s*[.!?]*$)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("day" to "tomorrow") },
        ),
        // Tomorrow weather with location: "what's the weather in Brisbane tomorrow" / "tomorrow weather in Auckland"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what(?:'s| is)\s+(?:the\s+)?weather\s+in\s+([\w\s,]+?)\s+tomorrow\s*[.!?]*$|tomorrow(?:'s)?\s+(?:weather|temperature)\s+in\s+([\w\s,]+?)\s*[.!?]*$)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val location = match.groupValues[1].takeIf { it.isNotEmpty() }
                    ?: match.groupValues[2].takeIf { it.isNotEmpty() }
                if (location != null) mapOf("location" to location.trim(), "day" to "tomorrow")
                else mapOf("day" to "tomorrow")
            },
        ),
        // Tomorrow weather: "what's the weather tomorrow", "tomorrow weather", "how's the weather looking tomorrow"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what(?:'s| is)\s+(?:the\s+)?weather\s+(?:looking\s+)?tomorrow\s*[.!?]*$|tomorrow(?:'s)?\s+(?:weather|temperature)\s*[.!?]*$|how(?:'s|\s+is)\s+(?:the\s+)?weather\s+(?:looking\s+)?tomorrow\s*[.!?]*$)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("day" to "tomorrow") },
        ),
        // ── Location-aware tomorrow variants ──
        // "what's the weather looking like tomorrow in <city>"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """what(?:'s| is)\s+the\s+weather\s+looking\s+like\s+tomorrow\s+(?:in|for|at)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val location = match.groupValues[1].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    put("day", "tomorrow")
                }
            },
        ),
        // "how's the weather looking tomorrow in <city>"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """how(?:'s| is)\s+(?:the\s+)?weather\s+looking\s+tomorrow\s+(?:in|for|at)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val location = match.groupValues[1].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    put("day", "tomorrow")
                }
            },
        ),
        // "how's the weather tomorrow in <city>"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """how(?:'s| is)\s+(?:the\s+)?weather\s+tomorrow\s+(?:in|for|at)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val location = match.groupValues[1].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    put("day", "tomorrow")
                }
            },
        ),
        // "is it going to rain tomorrow in <city>"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """is\s+it\s+(?:going\s+to|gonna)\s+rain\s+tomorrow\s+(?:in|for|at)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val location = match.groupValues[1].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    put("day", "tomorrow")
                }
            },
        ),
        // "what's the weather looking like tomorrow" — not covered by the generic
        // "what's the weather looking like tomorrow"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """what(?:'s| is)\s+the\s+weather\s+looking\s+like\s+tomorrow[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("day" to "tomorrow") },
        ),
        // Tomorrow weather with condition: "will it be sunny tomorrow", "is it going to be cloudy tomorrow"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:will\s+it\s+be\s+(?:sunny|cloudy|rainy|snowy|stormy|foggy|windy|clear|overcast|dry)\s+tomorrow\s*$|is\s+it\s+(?:going\s+to\s+(?:be\s+)?)?(?:sunny|cloudy|rainy|snowy|stormy|foggy|windy|clear|overcast|dry)\s+tomorrow\s*$)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("day" to "tomorrow") },
        ),
        // "What's the weather like this week in <city>" — historical #255 contract:
        // "this week" means a 7-day horizon. The normaliser adds forecast_days=7.
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what|how)(?:'s| is)\s+the\s+weather\s+(?:like\s+)?this\s+week\s+in\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val location = match.groupValues[1].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                }
            },
        ),
        // City-named weather: "weather in Auckland" / "what's the weather in London" /
        // "weather forecast for Paris" — captures city into `location` param.
        // #2233: "on <place>" is its own pattern so a date ("on Christmas Day", "on Friday") can be rejected without
        // touching "in"/"for"/"at". The "on" place drops a leading "the", so "on the West Coast" is "West Coast".
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(WEATHER_CITY_PREFIX + """(?:in|for|at)\s+""" + WEATHER_CITY_TAIL, RegexOption.IGNORE_CASE),
            paramExtractor = { match, _ -> mapOf("location" to match.groupValues[1].trim()) },
        ),
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                WEATHER_CITY_PREFIX + """on\s++(?!(?:the\s+)?\d)(?:the\s+)?""" + WEATHER_CITY_TAIL,
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("location" to match.groupValues[1].trim()) },
            reject = { match -> WEATHER_TIME_WORD_RE.containsMatchIn(match.groupValues[1]) },
        ),
        // GPS weather: current location queries with no city mentioned.
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what(?:'s| is)\s+(?:the\s+)?weather(?:\s+(?:looking\s+like|looking|like|out\s+there|today|tonight|now|outside|currently))?|how(?:'s|\s+is)\s+(?:the\s+)?weather(?:\s+(?:looking\s+like|looking|like|out\s+there|today|tonight|now|outside))?|weather\s+(?:today|tonight|now|outside|forecast|this\s+week))[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // Expanded bare/local weather: "whats the weather", "weather here", "local weather",
        // "what's the weather here" (no-apostrophe, "here", and "local" forms not covered by GPS pattern)
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what(?:'s|s| is)\s+(?:the\s+)?weather(?:\s+(?:here|like|today|tonight|now|outside|currently))?|weather(?:\s+here)?|local\s+weather)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // #3249: "what's the weather near me", "weather where I am": the current location, with no "in" before it.
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """^(?:what(?:'s|s| is)\s+the\s+weather(?:\s+like)?|how(?:'s|\s+is)\s+the\s+weather|weather(?:\s+forecast)?)\s+""" +
                    OwnPlace.AROUND_ME + """(?:\s+(?:today|tonight|(?:right\s+)?now))?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // #2033/#2056 — tomorrow-vs-today comparisons, with or without a place and in any usual word order. The
        // tool speaks the computed sentence, so the model never restates these numbers. Sets compare=true.
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """^(?:(?:is|will)\s+it\s+(?:be\s+|going\s+to\s+be\s+|gonna\s+be\s+)?(?:hotter|warmer|colder|cooler)(?:\s+(?:in|at|for)\s+(.+?))?\s+tomorrow|(?:is|will)\s+tomorrow\s+(?:be\s+|going\s+to\s+be\s+|gonna\s+be\s+)?(?:hotter|warmer|colder|cooler))\s+(?:than\s+(?:it\s+(?:is|was)\s+)?today|compared\s+to\s+today)(?:\s+(?:in|at|for)\s+(.+?))?(?:\s*,?\s*and\s+(?:why|by\s+how\s+much))?\s*,?\s*(?:please\s*)?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val location = listOf(match.groupValues[1], match.groupValues[2])
                    .map { it.trim().trimEnd('.') }
                    .firstOrNull { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    put("forecast_days", "2")
                    put("compare", "true")
                }
            },
        ),
        // "What's the weather today and tomorrow", "is it going to rain today and tomorrow", with an optional place (#2066)
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """^(?:what(?:'s| is)\s+(?:the\s+)?weather|how(?:'s| is)\s+(?:the\s+)?weather|(?:is|will)\s+it\s+(?:going\s+to\s+|gonna\s+)?rain(?:ing)?)(?:\s+(?:in|for|at)\s+(.+?))?\s+(?:today\s+(?:and|or)\s+tomorrow|tomorrow\s+(?:and|or)\s+today)(?:\s+please)?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val location = match.groupValues[1].trim().trimEnd('.').takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                }
            },
        ),
        // "What's the weather over the weekend" with no place (#2066); the normaliser sets period=weekend
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """^(?:what(?:'s| is)\s+(?:the\s+)?weather|how(?:'s| is)\s+(?:the\s+)?weather)(?:\s+(?:in|for|at)\s+(.+?))?\s+(?:over|for|this)\s+(?:the\s+)?weekend(?:\s+(?:in|for|at)\s+(.+?))?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val location = listOf(match.groupValues[1], match.groupValues[2])
                    .map { it.trim().trimEnd('.') }
                    .firstOrNull { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                }
            },
        ),
        // "forecast tomorrow" / "forecast for tomorrow" — day-anchored, no explicit horizon (#2066)
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """^(?:what(?:'s|s| is)\s+(?:the\s+)?)?forecast\s+(?:for\s+)?tomorrow[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("day" to "tomorrow") },
        ),
        // Bare/local forecast: "forecast", "what's the forecast", "what is the forecast", "whats the forecast"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """^(?:what(?:'s|s| is)\s+(?:the\s+)?)?forecast[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // "What's the forecast for Sydney?" — plain forecast with a named location and no
        // explicit horizon. The normaliser applies the 3-day explicit-forecast default and
        // strips any temporal tail from the captured location.
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what(?:'s| is)\s+)?(?:the\s+)?forecast\s+for\s+(?!the\s+next\b|a\s+(?:few|couple)\b|\d+\s+days\b)([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val location = match.groupValues[1].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                }
            },
        ),
        // Word-form bare forecast: "five day forecast", "five-day forecast"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what(?:'s|s| is)\s+)?(?:the\s+)?(one|two|three|four|five|six|seven|eight|nine|ten)\s*[ -]?\s*day\s+forecast[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val daysWord = match.groupValues[1].lowercase()
                val wordToNum = mapOf(
                    "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
                    "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
                )
                mapOf("forecast_days" to (wordToNum[daysWord] ?: daysWord))
            },
        ),
        // Named-place conditions: "is it windy in Wellington", "will it be windy in Wellington tomorrow",
        // "is it snowing in Queenstown". Placed before the precipitation pattern so "raining in <place>"
        // keeps its place. The normaliser strips any temporal tail from the place (#2066).
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """^(?:is|will|was|would)\s+it\s+(?:going\s+to\s+|gonna\s+)?(?:be\s+)?(?:windy|snowing|snowy|sunny|cloudy|foggy|stormy|humid|muggy|overcast|raining)\s+(?:in|at|for)\s+(?!(?:here|there|my|your|the|this|that|night|tonight|morning|afternoon|evening)\b)(\p{L}[\p{L}\p{M}\d'\-]*\.?(?:\s+(?!(?:in|on|at|for|this|the|over|today|tonight|tomorrow|weekend|night|morning|afternoon|evening|now|later)\b)\p{L}[\p{L}\p{M}\d'\-]*\.?){0,3})(?:\s+(?:(?:this|the|over|for)\s+)*(?:today|tonight|tomorrow|weekend))?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val location = match.groupValues[1].trim().trimEnd('.').takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                }
            },
        ),
        // "is it going to rain this weekend", "will it rain in Sydney over the weekend" (#2066)
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """^(?:will|is)\s+it\s+(?:going\s+to\s+|gonna\s+)?rain(?:\s+(?:in|for|at)\s+(.+?))?\s+(?:(?:for|over|this|the)\s+)+weekend[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val location = match.groupValues[1].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                }
            },
        ),
        // Precipitation: current state only — "will it rain", "is it raining", "do I need an umbrella",
        // with optional named location: "will it rain in Sydney today" (location preserved by #1453)
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:will\s+it\s+rain|is\s+it\s+(?:going\s+to|gonna)\s+rain)(?:\s+(?:in|for|at)\s+([\w\s,]+?))?(?:\s+today|\s+tonight)?\s*[.!?]*$|is\s+it\s+raining|do\s+i\s+need\s+(?:an?\s+)?umbrella|chance\s+of\s+rain(?:\s+today|\s+tonight)?""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val location = match.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                }
            },
        ),
        // ── Rain over the next N days ──
        // "is it going to rain over the next N days"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """is\s+it\s+(?:going\s+to|gonna)\s+rain\s+(?:over|in)\s+the\s+next\s+(\d+)\s+days[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[1].takeIf { it != "1" }
                buildMap<String, String> {
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // "is it going to rain over the next few days"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """is\s+it\s+(?:going\s+to|gonna)\s+rain\s+(?:over|in)\s+the\s+next\s+few\s+days[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("forecast_days" to "3") },
        ),
        // ── Location-aware rain-over variants ──
        // "is it going to rain over the next N days in <city>"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """is\s+it\s+(?:going\s+to|gonna)\s+rain\s+(?:over|in)\s+the\s+next\s+(\d+)\s+days\s+(?:in|for|at)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val days = match.groupValues[1].takeIf { it != "1" }
                val location = match.groupValues[2].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    if (days != null) put("forecast_days", days)
                }
            },
        ),
        // "is it going to rain over the next few days in <city>"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """is\s+it\s+(?:going\s+to|gonna)\s+rain\s+(?:over|in)\s+the\s+next\s+few\s+days\s+(?:in|for|at)\s+([\w\s,]+?)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val location = match.groupValues[1].trim().takeIf { it.isNotEmpty() }
                buildMap<String, String> {
                    if (location != null) put("location", location)
                    put("forecast_days", "3")
                }
            },
        ),
        // Temperature queries: "how hot/cold is it", "what's the temperature outside", "temperature in Wellington"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:how\s+(?:hot|cold|warm)\s+is\s+it|what(?:'s| is)\s+(?:the\s+)?temperature(?:\s+(?:outside|today|now|currently))?|temperature\s+(?:outside|today|now|currently))""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),

        // "How hot will it be tomorrow?" / "How cold will it be this weekend?" /
        // "How hot will it be in Sydney tomorrow?" — emits raw_query; the weather
        // normaliser turns "tomorrow" into day=tomorrow, "this weekend" into
        // period=weekend, and keeps any named location.
        // (this afternoon/evening/morning have no hourly contract in the weather
        // skill — they are centrally vetoed from all get_weather patterns in route()
        // and fall through to the free-form path instead, #1455.)
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:how\s+(?:hot|cold|warm)\s+will\s+it\s+be\s+(?:(?:in|for|at)\s+([\w\s,]+?)\s+)?(?:tomorrow|today)\s*[.!?]*$|how\s+(?:hot|cold|warm)\s+will\s+it\s+be\s+this\s+weekend\s*[.!?]*$|what(?:'s| is)\s+(?:the\s+)?(?:temperature|forecast)\s+(?:going\s+to\s+be|gonna\s+be)\s+(?:tomorrow|today|this\s+weekend))""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, raw ->
                val params = mutableMapOf("raw_query" to raw)
                val location = match.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
                if (location != null) params["location"] = location
                params
            },
            requiredSlots = emptyMap(),
        ),
        // "temperature in Wellington" — city-specific temperature query
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """temperature\s+in\s+([\w\s]+?)(?:\s+today|\s+now|\s+tonight)?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("location" to match.groupValues[1].trim()) },
        ),
        // "what's it like outside" / "what's it like out there"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """what(?:'s|\s+is)\s+it\s+like\s+(?:outside|out\s+there|out)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // UV index queries: "what's the UV index", "is the UV high today"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what(?:'s| is)\s+(?:the\s+)?uv\s+index|is\s+(?:the\s+)?uv\s+(?:high|low|bad|strong)|uv\s+index(?:\s+(?:today|now|currently))?|how\s+(?:high|bad|strong)\s+is\s+(?:the\s+)?uv)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            // Today-anchored value query: "is the UV high this morning?" answers today's UV.
            exemptFromDaypartVeto = true,
        ),
        // Air quality queries: "what's the air quality", "what's the AQI"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what(?:'s| is)\s+(?:the\s+)?(?:air\s+quality|aqi)|how(?:'s|\s+is)\s+(?:the\s+)?air\s+quality|air\s+quality(?:\s+(?:today|now|index))?|is\s+(?:the\s+)?air\s+(?:clean|dirty|polluted|bad|good))""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            // Today-anchored value query: "is the air quality good this morning?" answers today's AQI.
            exemptFromDaypartVeto = true,
        ),
        // Sunrise/sunset queries: "what time is sunrise", "when does the sun set"
        IntentPattern(
            intentName = "get_weather",
            regex = Regex(
                """(?:what\s+time\s+is\s+(?:sunrise|sunset)|when\s+(?:does\s+(?:the\s+)?sun\s+(?:rise|set)|is\s+(?:sunrise|sunset))|sunrise\s+(?:time|today)?|sunset\s+(?:time|today)?)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            // Today-anchored value query: "what time is sunset this evening?" answers today's sunset.
            exemptFromDaypartVeto = true,
        ),
        // ── Volume ──
        // Numeric-level forms must come BEFORE direction-only patterns to win the match
        // "turn the volume up to 8" / "volume up to 5" / "volume down to 3"
        IntentPattern(
            intentName = "set_volume",
            regex = Regex(
                """(?:turn\s+)?(?:(?:the|my)\s+)?volume\s+(?:up|down)\s+to\s+(\d+)\s*(?:%|percent)?""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input ->
                mapOf(
                    "value" to match.groupValues[1],
                    "is_percent" to if (input.contains(Regex("""\d+\s*(?:%|percent)""", RegexOption.IGNORE_CASE))) "true" else "false",
                )
            },
        ),
        // set_volume explicit splits (Android long-alternation workaround)
        IntentPattern(
            intentName = "set_volume",
            regex = Regex("""turn\s+(?:(?:the|my)\s+)?volume\s+(?:up|down)""", RegexOption.IGNORE_CASE),
            paramExtractor = { _, input ->
                val isUp = input.contains(Regex("\\bup\\b", RegexOption.IGNORE_CASE))
                mapOf("direction" to if (isUp) "up" else "down")
            },
        ),
        IntentPattern(
            intentName = "set_volume",
            regex = Regex("""(?:raise|increase)\s+(?:(?:the|my)\s+)?volume""", RegexOption.IGNORE_CASE),
            paramExtractor = { _, _ -> mapOf("direction" to "up") },
        ),
        IntentPattern(
            intentName = "set_volume",
            regex = Regex("""(?:lower|decrease|crank\s+down)\s+(?:(?:the|my)\s+)?volume""", RegexOption.IGNORE_CASE),
            paramExtractor = { _, _ -> mapOf("direction" to "down") },
        ),
        // "turn the volume up/down" / "raise/lower the volume" — no numeric value
        IntentPattern(
            intentName = "set_volume",
            regex = Regex(
                """turn\s+(?:the\s+|my\s+)?volume\s+(?:up|down)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val isUp = input.contains(Regex("up", RegexOption.IGNORE_CASE))
                mapOf("direction" to if (isUp) "up" else "down")
            },
        ),
        // "raise/lower/increase/decrease/crank the volume up/down" — remaining verb forms
        IntentPattern(
            intentName = "set_volume",
            regex = Regex(
                """(?:raise|lower|increase|decrease|crank)\s+(?:(?:the|my)\s+)?volume(?:\s+(?:up|down))?""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val isUp = input.contains(Regex("(?:raise|increase|up)", RegexOption.IGNORE_CASE))
                mapOf("direction" to if (isUp) "up" else "down")
            },
        ),
        // "volume up/down/higher/lower" — noun-first terse form
        IntentPattern(
            intentName = "set_volume",
            regex = Regex(
                """volume\s+(?:up|down|higher|lower)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val isUp = input.contains(Regex("(?:up|higher)", RegexOption.IGNORE_CASE))
                mapOf("direction" to if (isUp) "up" else "down")
            },
        ),
        // "mute/unmute the phone/device/sound/volume"
        IntentPattern(
            intentName = "set_volume",
            regex = Regex(
                """(?:mute|unmute)\s+(?:the\s+)?(?:phone|device|sound|volume)(?![^.?!]*\b(?:calls?|mics?|microphones?)\b)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val isUp = input.contains(Regex("unmute", RegexOption.IGNORE_CASE))
                mapOf("direction" to if (isUp) "up" else "down")
            },
        ),
        // "turn the sound off" / "turn off the sound" — a mute, same direction as the rule above (#2292).
        IntentPattern(
            intentName = "set_volume",
            regex = Regex(
                """(?:turn|switch)\s+(?:the\s+|my\s+)?(?:sound(?!\s*bar\b)|volume)\s+off\b|(?:turn|switch)\s+off\s+(?:the\s+|my\s+)?(?:sound(?!\s*bar\b)|volume)\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("direction" to "down") },
        ),
        // Terse: "louder" / "quieter" / "softer" / "mute"
        IntentPattern(
            intentName = "set_volume",
            regex = Regex(
                """^(?:louder|quieter|softer|mute|unmute)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val isUp = input.contains(Regex("(?:louder|unmute)", RegexOption.IGNORE_CASE))
                mapOf("direction" to if (isUp) "up" else "down")
            },
            bareRequest = true,
        ),
        // "set volume to 50%" / "volume at 80" / "set volume to 50 percent"
        IntentPattern(
            intentName = "set_volume",
            regex = Regex(
                """(?:set\s+)?(?:the\s+)?volume\s+(?:to\s+|at\s+)?(\d+)\s*(?:%|percent)?""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, input ->
                mapOf(
                    "value" to match.groupValues[1],
                    "is_percent" to if (input.contains(Regex("""\d+\s*(?:%|percent)""", RegexOption.IGNORE_CASE))) "true" else "false",
                )
            },
        ),

        // ── WiFi ──
        // Explicit Android-compat: "turn off/on wifi" — split out from long alternation
        IntentPattern(
            intentName = "toggle_wifi",
            regex = Regex(
                """turn\s+(?:off|on)\s+(?:the\s+)?(?:wi-?fi|wireless)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val state = if (input.contains(Regex("""\bon\b""", RegexOption.IGNORE_CASE))) "on" else "off"
                mapOf("state" to state)
            },
        ),
        IntentPattern(
            intentName = "toggle_wifi",
            regex = Regex(
                """(?:on|off|enable|disable|switch\s+(?:on|off))\s+(?:wi-?fi|wireless)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val state = if (input.lowercase().contains(Regex("""\b(on|enable)\b"""))) "on" else "off"
                mapOf("state" to state)
            },
        ),
        IntentPattern(
            intentName = "toggle_wifi",
            regex = Regex(
                """(?:switch\s+)?(?:wi-?fi|wireless)\s+(?:on|off)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val state = if (input.lowercase().contains(Regex("""\b(on|enable)\b"""))) "on" else "off"
                mapOf("state" to state)
            },
        ),

        // ── Bluetooth ──
        IntentPattern(
            intentName = "toggle_bluetooth",
            regex = Regex(
                """(?:turn\s+)?(?:on|off|enable|disable)\s+(?:bluetooth|bt)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val state = if (input.lowercase().contains(Regex("""\b(on|enable)\b"""))) "on" else "off"
                mapOf("state" to state)
            },
        ),
        IntentPattern(
            intentName = "toggle_bluetooth",
            regex = Regex(
                """(?:bluetooth|bt)\s+(?:on|off)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val state = if (input.lowercase().contains(Regex("""\b(on|enable)\b"""))) "on" else "off"
                mapOf("state" to state)
            },
        ),
        IntentPattern(
            intentName = "toggle_bluetooth",
            regex = Regex(
                """toggle\s+(?:bluetooth|bt)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "toggle_wifi",
            regex = Regex(
                """toggle\s+(?:wi-?fi|wireless)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),

        // ── Airplane Mode ──
        // Explicit Android-compat: "enable/disable airplane/flight mode" — split from optional-prefix form
        IntentPattern(
            intentName = "toggle_airplane_mode",
            regex = Regex(
                """(?:enable|disable)\s+(?:airplane|aeroplane|flight)\s+mode""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val state = if (input.contains(Regex("""\benable\b""", RegexOption.IGNORE_CASE))) "on" else "off"
                mapOf("state" to state)
            },
        ),
        IntentPattern(
            intentName = "toggle_airplane_mode",
            regex = Regex(
                """(?:turn\s+)?(?:on|off)\s+(?:airplane|aeroplane|flight)\s+mode""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val state = if (input.lowercase().contains(Regex("""\b(on|enable)\b"""))) "on" else "off"
                mapOf("state" to state)
            },
        ),
        IntentPattern(
            intentName = "toggle_airplane_mode",
            regex = Regex(
                """(?:airplane|aeroplane|flight)\s+mode\s+(?:on|off)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val state = if (input.lowercase().contains(Regex("""\b(on|enable)\b"""))) "on" else "off"
                mapOf("state" to state)
            },
        ),

        // ── Hotspot ──
        IntentPattern(
            intentName = "toggle_hotspot",
            regex = Regex(
                """(?:turn\s+)?(?:on|off|enable|disable)\s+(?:hot\s*spot|tethering|mobile\s+hotspot)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val state = if (input.lowercase().contains(Regex("""\b(on|enable)\b"""))) "on" else "off"
                mapOf("state" to state)
            },
        ),
        IntentPattern(
            intentName = "toggle_hotspot",
            regex = Regex(
                """(?:mobile\s+)?(?:hot\s*spot|tethering)\s+(?:on|off)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, input ->
                val state = if (input.lowercase().contains(Regex("""\b(on|enable)\b"""))) "on" else "off"
                mapOf("state" to state)
            },
        ),
        // "start the hotspot" / "activate hotspot" — ON only; the generic rules above need an on/off word (#2292).
        IntentPattern(
            intentName = "toggle_hotspot",
            regex = Regex(
                """^(?:start|activate)\s+(?:the\s+|my\s+)?(?:mobile\s+)?(?:hot\s*spot|tethering)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("state" to "on") },
            bareRequest = true,
        ),

        // ── Media (most specific first) ──
        // Plexamp — MUST come before play_plex (Plexamp contains "Plex")
        // Explicit Android-compat: "play X on Plexamp" — split from listen-to alternation
        IntentPattern(
            intentName = "play_plexamp",
            regex = Regex(
                """play\s+(.+?)\s+on\s+plexamp""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        IntentPattern(
            intentName = "play_plexamp",
            regex = Regex(
                """(?:play|listen\s+to)\s+(.+?)\s+(?:on|in)\s+plexamp""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        // YouTube Music — MUST come before play_youtube ("YouTube Music" contains "YouTube")
        // Explicit Android-compat: "play X on YouTube Music" — split from listen-to alternation
        IntentPattern(
            intentName = "play_youtube_music",
            regex = Regex(
                """play\s+(.+?)\s+on\s+youtube\s+music""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        IntentPattern(
            intentName = "play_youtube_music",
            regex = Regex(
                """(?:play|listen\s+to)\s+(.+?)\s+on\s+youtube\s+music""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        IntentPattern(
            intentName = "play_youtube_music",
            regex = Regex(
                """(?:play|open|launch|start)\s+youtube\s+music\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "play_plexamp",
            regex = Regex(
                """(?:play|open|launch|start)\s+plexamp\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // Plex — word boundary ensures "on plex" doesn't match "on Plexamp"
        IntentPattern(
            intentName = "play_plex",
            regex = Regex(
                """(?:play|watch)\s+(.+?)\s+on\s+plex\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("title" to match.groupValues[1].trim()) },
        ),
        // YouTube — word boundary ensures "on youtube" doesn't match "on YouTube Music"
        // Explicit Android-compat: "search YouTube for X" — split from nested two-alternative form
        IntentPattern(
            intentName = "play_youtube",
            regex = Regex(
                """search\s+(?:youtube|yt)\s+for\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        IntentPattern(
            intentName = "play_youtube",
            regex = Regex(
                """(?:(?:play|watch|search)\s+(.+?)\s+on\s+youtube\b|search\s+(?:youtube|yt)(?:\s+for)?\s+(.+))""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                mapOf("query" to (match.groupValues[1].trim().ifEmpty { match.groupValues[2].trim() }))
            },
        ),
        // Spotify — "play X on spotify" / "put on X on spotify"
        IntentPattern(
            intentName = "play_spotify",
            regex = Regex(
                """(?:play|listen\s+to|put\s+on)\s+(.+?)\s+on\s+spotify""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        // Netflix — "play X on netflix" / "watch X on netflix"
        IntentPattern(
            intentName = "play_netflix",
            regex = Regex(
                """(?:play|watch)\s+(.+?)\s+on\s+netflix""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        // Open app — "open an app" / "launch an app" (no specific app named) → ask which app
        // Must come BEFORE the generic open_app pattern below to prevent "an" being captured as app_name
        IntentPattern(
            intentName = "open_app",
            regex = Regex(
                """^(?:open|launch|start)\s+an?\s+app$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = mapOf(
                "app_name" to com.kernel.ai.core.skills.slot.SlotSpec(
                    name = "app_name",
                    promptTemplate = "Which app would you like to open?",
                ),
            ),
            bareRequest = true,
        ),
        // "start my X playlist" / "play the X album [by Y]" — media, not an app launch (#2292).
        // Declared before the generic open_app rule below, which would otherwise capture "start ...".
        IntentPattern(
            intentName = "play_media_playlist",
            regex = Regex(
                """^start\s+(?:(?:my|the|a|an|our)\s+)?(.+?)\s+playlist$""",
                RegexOption.IGNORE_CASE,
            ),
            reject = { match ->
                val c = match.groupValues[1].trim().lowercase()
                c in setOf("a", "an", "my", "the", "our") || PLAYLIST_NON_NAME_RE.containsMatchIn(c)
            },
            paramExtractor = { match, _ -> mapOf("playlist" to match.groupValues[1].trim()) },
            bareRequest = true,
        ),
        // "play the White Album": the album title is "White Album", not "White" (#2292).
        IntentPattern(
            intentName = "play_media_album",
            regex = Regex(
                """^(?:play|start)\s+(?:the\s+)?(white\s+album)(?:\s+by\s+(.+?))?(?:,?\s+please)?\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val params = mutableMapOf("album" to match.groupValues[1].trim())
                if (match.groupValues[2].isNotBlank()) params["artist"] = match.groupValues[2].trim()
                params
            },
        ),
        IntentPattern(
            intentName = "play_media_album",
            regex = Regex(
                """^(?:play|start)\s+(?:the\s+)?(?!(?:(?:the|that|this|an?|any|some|my|our)\s+)?(?:photo|wedding|picture|scrap)?\s*album\b)(?!(?:the|new|latest|last|next|previous|same|whole|entire|full|first|current|my|our|that|this|an?|any|some)\s+)(.+?)\s+album(?:\s+by\s+(.+?))?\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            reject = { match ->
                val c = match.groupValues[1].trim()
                TRACK_WORD_RE.containsMatchIn(c) || ALBUM_NON_TITLE_RE.containsMatchIn(c)
            },
            paramExtractor = { match, _ ->
                val raw = match.groupValues[1].trim()
                val possessive = POSSESSIVE_ARTIST_RE.matchEntire(raw)
                val params = mutableMapOf<String, String>()
                if (possessive != null) {
                    params["artist"] = possessive.groupValues[1].trim()
                    params["album"] = possessive.groupValues[2].trim()
                } else {
                    params["album"] = raw
                }
                if (match.groupValues[2].isNotBlank()) params["artist"] = match.groupValues[2].trim()
                params
            },
        ),
        // Open app — "open YouTube" / "launch Spotify"
        // Excludes timer/countdown/alarm phrases and phrases that contain "timer" anywhere.
        // Also excludes list, meal-planner, new-conversation/chat, and note phrases to prevent
        // false matches on deterministic skills ("start a note" → create_note, not open_app).
        IntentPattern(
            intentName = "open_app",
            regex = Regex(
                """^(?:open|launch|start)\s+(?:the\s+)?(?!(?:a\s+)?(?:count(?:down|ing)|timer|alarm|(?:my\s+)?list|meal\s+planning|meal\s+plan|meal\s+prep|meals?|dinners?|menu|new\s+conversation|new\s+chat|conversation|chat|note)\b)(?!.*\btimer\b)(.+?)(?:\s+app)?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("app_name" to match.groupValues[1].trim()) },
        ),
        // ── Podcast Controls ──
        // play_podcast — MUST require "podcast" or "episode" keyword to avoid collision with play_media/play_spotify
        IntentPattern(
            intentName = "play_podcast",
            regex = Regex(
                """\bplay\s+(?:the\s+)?(?:latest\s+)?(?:episode\s+of\s+|podcast\s+)?(.+?)\s+podcast\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val show = match.groupValues[1].trim()
                if (show.isNotBlank()) mapOf("show" to show) else emptyMap()
            },
        ),
        IntentPattern(
            intentName = "play_podcast",
            regex = Regex(
                """\bplay\s+(?:the\s+)?latest\s+episode\s+of\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val show = match.groupValues[1].trim()
                if (show.isNotBlank()) mapOf("show" to show) else emptyMap()
            },
        ),
        IntentPattern(
            intentName = "play_podcast",
            regex = Regex(
                """\bput\s+on\s+(?:the\s+)?(.+?)\s+podcast\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val show = match.groupValues[1].trim()
                if (show.isNotBlank()) mapOf("show" to show) else emptyMap()
            },
        ),
        IntentPattern(
            intentName = "play_podcast",
            regex = Regex(
                """\b(?:listen\s+to|subscribe\s+to)\s+(?:the\s+)?(.+?)\s+(?:podcast|episode)\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val show = match.groupValues[1].trim()
                if (show.isNotBlank()) mapOf("show" to show) else emptyMap()
            },
        ),
        // podcast_skip_forward — skip forward N seconds
        IntentPattern(
            intentName = "podcast_skip_forward",
            regex = Regex(
                """\bskip\s+(?:forward|ahead)\s+(\d+)\s*(second|sec|minute|min)s?\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val amount = match.groupValues[1].toIntOrNull() ?: 30
                val unit = match.groupValues[2].lowercase()
                val seconds = if (unit.startsWith("min")) amount * 60 else amount
                mapOf("seconds" to seconds.toString())
            },
        ),
        IntentPattern(
            intentName = "podcast_skip_forward",
            regex = Regex(
                """\bforward\s+(\d+)\s*(second|sec|minute|min)s?\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val amount = match.groupValues[1].toIntOrNull() ?: 30
                val unit = match.groupValues[2].lowercase()
                val seconds = if (unit.startsWith("min")) amount * 60 else amount
                mapOf("seconds" to seconds.toString())
            },
        ),
        IntentPattern(
            intentName = "podcast_skip_forward",
            regex = Regex(
                """\bskip\s+ahead\s+(\d+)\s*(second|sec|minute|min)s?\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val amount = match.groupValues[1].toIntOrNull() ?: 30
                val unit = match.groupValues[2].lowercase()
                val seconds = if (unit.startsWith("min")) amount * 60 else amount
                mapOf("seconds" to seconds.toString())
            },
        ),
        // "rewind to the song before" is a track change, not a 15-second podcast rewind (#2292).
        // Must precede podcast_skip_back below, whose "rewind" pattern would otherwise match.
        IntentPattern(
            intentName = "previous_track",
            regex = Regex(
                """\b(?:rewind|go\s+back)\s+to\s+(?:the\s+)?(?:song|track|one)\s+before\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // podcast_skip_back — rewind / back N seconds
        IntentPattern(
            intentName = "podcast_skip_back",
            regex = Regex(
                """\b(?:go\s+)?back\s+(\d+)\s*(second|sec|minute|min)s?\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val amount = match.groupValues[1].toIntOrNull() ?: 15
                val unit = match.groupValues[2].lowercase()
                val seconds = if (unit.startsWith("min")) amount * 60 else amount
                mapOf("seconds" to seconds.toString())
            },
        ),
        IntentPattern(
            intentName = "podcast_skip_back",
            regex = Regex(
                """\brewind\s+(?:(\d+)\s*(second|sec|minute|min)s?)?\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val amount = match.groupValues[1].toIntOrNull()
                val unit = match.groupValues.getOrNull(2)?.lowercase() ?: "second"
                val seconds = when {
                    amount == null -> 15  // default rewind
                    unit.startsWith("min") -> amount * 60
                    else -> amount
                }
                mapOf("seconds" to seconds.toString())
            },
        ),
        IntentPattern(
            intentName = "podcast_skip_back",
            regex = Regex(
                """\bback\s+(\d+)\s*(second|sec|minute|min)s?\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val amount = match.groupValues[1].toIntOrNull() ?: 15
                val unit = match.groupValues[2].lowercase()
                val seconds = if (unit.startsWith("min")) amount * 60 else amount
                mapOf("seconds" to seconds.toString())
            },
        ),
        // podcast_speed — set playback rate. #2455: every pattern is anchored at the start, needs a command shape and
        // takes an optional polite tail, so a word such as "faster" in prose never routes here.
        IntentPattern(
            intentName = "podcast_speed",
            regex = Regex(
                PODCAST_CMD_HEAD + """play\s+(?:it\s+|this\s+|the\s+podcast\s+)?at\s+(?:(normal|regular)\s+speed|([\d.]+)\s*x)(?:\s+speed)?""" + PODCAST_TAIL,
                RegexOption.IGNORE_CASE,
            ),
            reject = PODCAST_RATE_REJECT,
            paramExtractor = { match, _ ->
                val rate = if (match.groupValues[1].isNotEmpty()) 1.0f else match.groupValues[2].toFloatOrNull() ?: 1.0f
                mapOf("rate" to rate.toString())
            },
        ),
        IntentPattern(
            intentName = "podcast_speed",
            regex = Regex(
                PODCAST_CMD_HEAD + """set\s+(?:(?:the\s+)?(?:podcast\s+)?(?:playback(?:\s+speed)?|speed)\s+to|it\s+to(?=\s+(?:normal|regular)\s+speed|\s*[\d.]+\s*x))\s+(?:(normal|regular)\s+speed|([\d.]+)\s*x?)""" + PODCAST_TAIL,
                RegexOption.IGNORE_CASE,
            ),
            reject = PODCAST_RATE_REJECT,
            paramExtractor = { match, _ ->
                val rate = if (match.groupValues[1].isNotEmpty()) 1.0f else match.groupValues[2].toFloatOrNull() ?: 1.0f
                mapOf("rate" to rate.toString())
            },
        ),
        IntentPattern(
            intentName = "podcast_speed",
            regex = Regex(
                PODCAST_CMD_HEAD + """(?:(?:go\s+)?back\s+to\s+|set\s+(?:it\s+)?to\s+)?(?:normal|regular)\s+speed""" + PODCAST_TAIL,
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ ->
                mapOf("rate" to "1.0")
            },
        ),
        IntentPattern(
            intentName = "podcast_speed",
            regex = Regex(
                PODCAST_CMD_HEAD + """(?:(?:play|set|go)\s+(?:it\s+|this\s+)?(?:at\s+|to\s+)?)?(double|half)\s+speed""" + PODCAST_TAIL,
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                mapOf("rate" to if (match.groupValues[1].equals("double", ignoreCase = true)) "2.0" else "0.5")
            },
        ),
        IntentPattern(
            intentName = "podcast_speed",
            regex = Regex(
                PODCAST_CMD_HEAD + """slow\s+(?:down\s+(?:the\s+|this\s+)?(?:podcast|playback|audio|episode)|it\s+down)""" + PODCAST_TAIL,
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ ->
                mapOf("rate" to "0.75")
            },
        ),
        IntentPattern(
            intentName = "podcast_speed",
            regex = Regex(
                PODCAST_CMD_HEAD + """speed\s+(?:up\s+(?:the\s+|this\s+)?(?:podcast|playback|audio|episode)|it\s+up)""" + PODCAST_TAIL,
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ ->
                mapOf("rate" to "1.5")
            },
        ),
        IntentPattern(
            intentName = "podcast_speed",
            regex = Regex(
                PODCAST_CMD_HEAD + """(?:play|go|speed|make\s+(?:it|this))\s+(?:(?:it|this)\s+)?(?:(?:a\s+)?(?:bit|little|lot)\s+|much\s+)?(faster|slower)(?:\s+(?:playback|speed|podcast))?""" + PODCAST_TAIL,
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val rate = if (match.groupValues[1].equals("slower", ignoreCase = true)) 0.75f else 1.5f
                mapOf("rate" to rate.toString())
            },
        ),
        // Album — matches before generic play
        // Explicit Android-compat: "play album X" without trailing $ anchor that can cause
        // lazy-quantifier backtracking issues on Android's regex engine
        IntentPattern(
            intentName = "play_media_album",
            regex = Regex(
                """play\s+(?:the\s+)?album\s+(.+?)(?:\s+(?:by|from)\s+(.+?))?(?:\s+on\s+\w+)?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val params = mutableMapOf("album" to match.groupValues[1].trim())
                if (match.groupValues[2].isNotBlank()) params["artist"] = match.groupValues[2].trim()
                params
            },
        ),
        IntentPattern(
            intentName = "play_media_album",
            regex = Regex(
                """play\s+(?:the\s+)?album\s+(.+?)(?:\s+(?:by|from)\s+(.+))?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val params = mutableMapOf("album" to match.groupValues[1].trim())
                if (match.groupValues[2].isNotBlank()) params["artist"] = match.groupValues[2].trim()
                params
            },
        ),
        // Playlist — matches before generic play; also handles "put on"
        IntentPattern(
            intentName = "play_media_playlist",
            regex = Regex(
                """(?:play|put\s+on)\s+(?:(?:my|the)\s+)?(?:(.+?)\s+)?playlist(?:\s+(.+))?""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val name = match.groupValues[1].trim().takeIf { it.isNotEmpty() }
                    ?: match.groupValues[2].trim()
                mapOf("playlist" to name)
            },
        ),
        // "play the next one/song/track" — must be before generic play_media
        IntentPattern(
            intentName = "next_track",
            regex = Regex(
                """(?i)\bplay\s+(?:the\s+)?(?:next|following)\s+(?:one|song|track|video|episode)\b|^play\s+next$""",
            ),
            paramExtractor = { _, _ -> emptyMap() },
            bareRequest = true,
        ),
        // "play the previous one/track/song" — must be before generic play_media
        IntentPattern(
            intentName = "previous_track",
            regex = Regex(
                """(?i)\bplay\s+(?:the\s+)?(?:previous|last|prior)\s+(?:one|song|track|video|episode)\b|\bplay\s+(?:the\s+)?(?:song|track|one)\s+before(?:\s+(?:this|that|it|one))?\s*[?!.]*$""",
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // Generic play — catch-all fallback; only fires if no more-specific play_* pattern matched.
        IntentPattern(
            intentName = "play_media",
            regex = Regex(
                """play\s+(.+?)(?:\s+(?:by|from)\s+(.+))?$""",
                RegexOption.IGNORE_CASE,
            ),
            reject = { m -> PLAY_AT_RATE_QUERY_RE.containsMatchIn(m.groupValues[1]) },
            paramExtractor = { match, _ ->
                val params = mutableMapOf("query" to match.groupValues[1].trim())
                if (match.groupValues[2].isNotBlank()) params["artist"] = match.groupValues[2].trim()
                params
            },
            isFallback = true,
        ),

        // ── Media Transport Controls ──
        // pause_media — pause [music/audio/etc] + colloquial "hold on"
        IntentPattern(
            intentName = "pause_media",
            regex = Regex(
                """\b(?:pause)\b(?!\s+(?:the\s+|my\s+)?(?:timer|alarm|reminder|countdown)s?\b)(?:\s+(?:the\s+)?(?:music|song|audio|playback|podcast|video))?""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "pause_media",
            regex = Regex(
                """(?i)^hold\s+on$""",
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // stop_media — stop/end playing [music/audio/etc]
        IntentPattern(
            intentName = "stop_media",
            regex = Regex(
                """\b(?:stop|end)\s+(?:the\s+)?(?:music|song|audio|playback|podcast|video|playing)\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "stop_media",
            regex = Regex(
                """\bstop\s+playing\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "stop_media",
            regex = Regex(
                """^(?:kill|shut(?:\s+off)?|turn\s+off|switch\s+off)\s+(?:the\s+)?(?:music|audio|playback)(?:\s+off)?$|^(?:the\s+)?(?:music|audio|playback)\s+off$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            bareRequest = true,
        ),
        // next_track — skip/next [song/track/one]
        IntentPattern(
            intentName = "next_track",
            regex = Regex(
                """\b(?:next|skip)\s+(?:(?:the\s+)?(?:song|track|one|video|episode))\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "next_track",
            regex = Regex(
                """\bskip\s+this\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "next_track",
            regex = Regex(
                """^(?:next\s+(?:song|track)|skip)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            bareRequest = true,
        ),
        // previous_track — previous/back [song/track/one], last [song/track].
        // Bare "last one" is a list ordinal ("And the last one?" after a list, #2406), not a track change.
        IntentPattern(
            intentName = "previous_track",
            regex = Regex(
                """\b(?:(?:previous|back)\s+(?:a\s+)?(?:song|track|one)|last\s+(?:a\s+)?(?:song|track))\b(?!\s+(?:hours?|minutes?|days?|weeks?|seconds?)\b)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // "skip back", "skip backwards", "skip back one" (#2279 review). Anchored: a bare "skip" means next track.
        IntentPattern(
            intentName = "previous_track",
            regex = Regex(
                """^skip\s+back(?:wards?)?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            bareRequest = true,
        ),
        IntentPattern(
            intentName = "previous_track",
            regex = Regex(
                """\bgo\s+back\s+(?:a\s+)?(?:song|track)\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "previous_track",
            regex = Regex(
                """\bplay\s+(?:the\s+)?previous\s+(?:song|track)\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),

        // ── Navigation ──
        // #3024: only with "to", or with a word or an address that is a place by itself. "Get me a coffee", "take me through the
        // recipe" and "drive carefully" are for the model. "From …" is left out, because Maps starts where the user is.
        // "Get me an ambulance" stays one here: the emergency step turns it into the call and names the rest, as beside "Remember X." (#3220).
        *listOf(
            """(?!get\s+me\s+(?:down|over|up|out|round|around|along|across)\b)(?:$NAV_ME|(?:get\s+me\s+)?directions?)(?:\s+from\s+.+?)?(?:\s+(?:back|straight|down|over|up|out|round|around|along|across))?\s+to\s+(.+?)""",
            """(?:navigate|directions?)\s+(?!(?:me|us|to|from|on|for|about|in|how|back|straight)\b)(.+?)""",
            """(?!get\s+me\s+\d)(?:$NAV_ME|(?:get\s+(?:me\s+)?)?directions?)\s+(?:(?:back|straight)\s+)?(home|there|downtown|into\s+(?:town|the\s+city)|\d[\d/]*\w?\s+\p{L}+\s+\p{L}.*?)""",
            """get\s+me\s+((?:an?|the)\s+(?:ambulance|paramedics?|police|cops|fire\s+(?:brigade|service|department)))(?:\s+please)?""",
        ).map { place ->
            IntentPattern(
                intentName = "navigate_to",
                regex = Regex("""^$place(?:\s+(?:right\s+)?now)?\s*[?!.]*$""", RegexOption.IGNORE_CASE),
                paramExtractor = { match, _ -> mapOf("destination" to match.groupValues[1].replaceFirst(NAV_FROM_RE, "").trim()) },
            )
        }.toTypedArray(),
        // "navigate" / "get directions" (no destination) → ask where
        IntentPattern(
            intentName = "navigate_to",
            regex = Regex(
                """^(?:(?:navigate|(?:get\s+(?:me\s+)?)?directions?)(?:\s+to)?|$NAV_ME\s+to)\s*[?!.]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = mapOf(
                "destination" to com.kernel.ai.core.skills.slot.SlotSpec(
                    name = "destination",
                    promptTemplate = "Where would you like to go?",
                ),
            ),
        ),
        // "find a route/way/path/shortcut to X" / "find my way home" — navigation phrases
        // blocked from the find_nearby catch-all by negative lookahead; routed here instead.
        IntentPattern(
            intentName = "navigate_to",
            regex = Regex(
                """^find\s+(?!(?:a\s+)?way\s+to\s+(?!the\b)\p{L}+\s+(?:my|the|it|this|that|an?)\b)(?:(?:a|my)\s+)?(?:route|way|path|shortcut|directions?)\s+(?:to\s+)?(.+)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("destination" to match.groupValues[1].trim()) },
        ),
        // ── Find Nearby (most specific first to avoid greedy mis-capture) ──
        // "find me the nearest cafe" — verb + me + the nearest + query
        IntentPattern(
            intentName = "find_nearby",
            regex = Regex(
                """(?:find|show|get)\s+me\s+the\s+nearest\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        // "find me nearby cafes" — verb + me + nearby + query
        IntentPattern(
            intentName = "find_nearby",
            regex = Regex(
                """(?:find|show|get)\s+me\s+nearby\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        // "find me cafes nearby" — verb + me + query + location marker
        IntentPattern(
            intentName = "find_nearby",
            regex = Regex(
                """(?:find|show|get)\s+me\s+(.+?)\s+(?:near(?:by|\s+me)|close\s+by|around\s+(?:here|me))""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        // "locate nearest pharmacy" — verb + (the)? + nearest + query
        IntentPattern(
            intentName = "find_nearby",
            regex = Regex(
                """(?:find|show\s+me|search\s+for|look\s+for|locate)\s+(?:the\s+)?(?:nearest|closest)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        // "find nearby restaurants" — verb + nearby + query (no "me")
        IntentPattern(
            intentName = "find_nearby",
            regex = Regex(
                """(?:find|search\s+for|look\s+for|locate|show)\s+nearby\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        // "find a nearby pharmacy" / "find the nearest cafe" (article before nearby/nearest)
        // Must precede the lazy "find X nearby" catch-all to avoid capturing "a" as the query.
        IntentPattern(
            intentName = "find_nearby",
            regex = Regex(
                """(?:find|show|locate|search\s+for|look\s+for)\s+(?:a|an|the)\s+near(?:by|est)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        // "find cafes nearby" / "show me petrol stations close by" — general pattern
        IntentPattern(
            intentName = "find_nearby",
            regex = Regex(
                """(?:find|show\s+me|look\s+for|search\s+for|locate)\s+(.+?)\s+(?:near(?:by|\s+me)|close\s+by|around\s+(?:here|me))""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                // Strip leading article (a/an/the) that the lazy match can capture as the whole query
                // e.g. "find a chemist nearby" → lazy captures "a chemist" → strip "a " → "chemist"
                val raw = match.groupValues[1].trim()
                val stripped = raw.replace(Regex("""^(?:a|an|the)\s+""", RegexOption.IGNORE_CASE), "")
                mapOf("query" to stripped.ifBlank { raw })
            },
        ),
        // "show me dog parks on the map" / "find cafes on the map"
        IntentPattern(
            intentName = "find_nearby",
            regex = Regex(
                """(?:find|show\s+me|look\s+for|search\s+for|locate)\s+(.+?)\s+on\s+(?:the\s+)?map""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        // "what restaurants are nearby" / "what's nearby"
        IntentPattern(
            intentName = "find_nearby",
            regex = Regex(
                """what\s+(.+?)\s+(?:are|is)\s+(?:near(?:by|\s+me)|close\s+by|around\s+here)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        // "where's the nearest ATM" / "where is the nearest X"
        IntentPattern(
            intentName = "find_nearby",
            regex = Regex(
                """where(?:'s|\s+is)\s+(?:the\s+)?nearest\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        // "is there a petrol station nearby" / "is there an ATM near me"
        IntentPattern(
            intentName = "find_nearby",
            regex = Regex(
                """is\s+there\s+(?:a\s+|an\s+)?(.+?)\s+(?:near(?:by|\s+me)|close\s+by|around\s+here)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
        ),
        // "what's nearby" / "find nearby" (no query) → ask what they're looking for
        IntentPattern(
            intentName = "find_nearby",
            regex = Regex(
                """^(?:what(?:'s|\s+is)\s+nearby|find\s+nearby|show\s+(?:me\s+)?what(?:'s|\s+is)\s+nearby)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = mapOf(
                "query" to com.kernel.ai.core.skills.slot.SlotSpec(
                    name = "query",
                    promptTemplate = "What are you looking for?",
                ),
            ),
            bareRequest = true,
        ),
        // "I'm looking for a cafe" — assumed nearby. Marked isFallback so non-location queries
        // like "I'm looking for my car keys" can fall through to the classifier / E4B first.
        // Note: "I need to" is stripped by RouterLeads before pattern matching, so
        // "I need to find a gas station" arrives as "find a gas station" — caught by the
        // isFallback catch-all below. "I'm looking for" is NOT stripped.
        IntentPattern(
            intentName = "find_nearby",
            regex = Regex(
                """I(?:'m|\s+am)\s+looking\s+for\s+(?:a|an)\s+(?!(?:route|way|path|shortcut|directions?)\b)(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
            isFallback = true,
        ),
        // "find a gas station" / "find an ATM" — catch-all after prefix strip (e.g. "I need to
        // find a gas station" → "find a gas station" after RouterLeads strips "I need to").
        // Requires article "a/an" to avoid stealing bare "find my way to X" phrases.
        // Negative lookahead blocks navigation nouns so "find a route/way/path to X" can
        // fall through to the navigate_to classifier.
        IntentPattern(
            intentName = "find_nearby",
            regex = Regex(
                """^find\s+(?:a|an)\s+(?!(?:route|way|path|shortcut|directions?)\b)(.+)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("query" to match.groupValues[1].trim()) },
            isFallback = true,
        ),

        // ── Communication ──
        // "make a call" / "call someone" / "ring anybody" (no concrete contact) → ask who
        IntentPattern(
            intentName = "make_call",
            regex = Regex(
                """^(?:make\s+(?:a\s+)?call|(?:call|ring|dial|phone)\s+(?:someone|somebody|anyone|anybody))$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = slotContract("make_call"),
            bareRequest = true,
        ),
        IntentPattern(
            intentName = "make_call",
            regex = Regex(
                """^(?:call|ring|dial|phone)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                callContact(match.groupValues[1])?.let { mapOf("contact" to it) } ?: emptyMap()
            },
            requiredSlots = slotContract("make_call"),
        ),
        // "give Sarah a call" / "give mum a ring"
        IntentPattern(
            intentName = "make_call",
            regex = Regex(
                """^give\s+(.+?)\s+a\s+(?:call|ring|buzz)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                callContact(match.groupValues[1])?.let { mapOf("contact" to it) } ?: emptyMap()
            },
            requiredSlots = slotContract("make_call"),
        ),
        // Self-send: "text myself [message]" / "text me [message]" — contact resolved to own number
        IntentPattern(
            intentName = "send_sms",
            regex = Regex(
                """^(?:text|sms)\s+(?:myself|me)\s+(.+)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                mapOf("contact" to "myself", "message" to match.groupValues[1].trim())
            },
            requiredSlots = slotContract("send_sms"),
        ),
        // "send a message" / "send a text" (no contact) → ask who to send to
        // Must come BEFORE the generic send_sms pattern below (which would capture "a" as contact)
        IntentPattern(
            intentName = "send_sms",
            regex = Regex(
                """^(?:send\s+(?:a\s+)?(?:text|sms|message)|text\s+someone)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = slotContract("send_sms"),
            bareRequest = true,
        ),
        // "send a text to John saying hello" / "text John hey" / "sms John meet at 5"
        IntentPattern(
            intentName = "send_sms",
            regex = Regex(
                """^(?:send\s+(?:a\s+)?(?:text|sms|message)|text|sms)\s+(?:(?:message\s+)?to\s+)?(.+?)(?:\s+(?:saying|that|with\s+message)\s+(.+))?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val params = mutableMapOf<String, String>()
                normalizeOptionalContact(match.groupValues[1])?.let { params["contact"] = it }
                val msg = match.groupValues[2].trim()
                if (msg.isNotBlank()) params["message"] = msg
                params
            },
            requiredSlots = slotContract("send_sms"),
        ),
        // "message mum that I'm on my way" / "message John saying..."
        IntentPattern(
            intentName = "send_sms",
            regex = Regex(
                """^message\s+(.+?)\s+(?:that|saying|to\s+say)\s+(.+)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val params = mutableMapOf<String, String>()
                normalizeOptionalContact(match.groupValues[1])?.let { params["contact"] = it }
                params["message"] = match.groupValues[2].trim()
                params
            },
            requiredSlots = slotContract("send_sms"),
        ),
        // "send an email" / "email someone" (no concrete contact) → ask who
        // Must come BEFORE the contact-extraction pattern below
        IntentPattern(
            intentName = "send_email",
            regex = Regex(
                """^(?:send\s+(?:an?\s+)?email|email(?:\s+someone)?)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = slotContract("send_email"),
            bareRequest = true,
        ),
        // "send an email to John about meeting" / "email John with body Please review"
        IntentPattern(
            intentName = "send_email",
            regex = Regex(
                """^(?:send\s+(?:an?\s+)?email|email)\s+(?:to\s+)?(.+?)""" +
                    """(?:\s+(?:about|regarding|re|subject:?|with\s+subject:?)\s+(.+?))?""" +
                    """(?:\s+(?:that)\s+(.+?))?""" +
                    """(?:\s+(?:and\s+)?(?:body|message|saying|containing)\s+(.+))?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val params = mutableMapOf<String, String>()
                normalizeOptionalContact(match.groupValues[1])?.let { params["contact"] = it }
                val subject = match.groupValues[2].trim()
                val thatClause = match.groupValues[3].trim()
                val body = match.groupValues[4].trim()
                if (subject.isNotBlank()) params["subject"] = subject
                if (thatClause.isNotBlank()) params["subject"] = thatClause
                if (body.isNotBlank()) params["body"] = body
                params
            },
            requiredSlots = slotContract("send_email"),
        ),


        // ── System Info ──
        // "show my device info" / "what are my device specs" / "show system info"
        IntentPattern(
            intentName = "get_system_info",
            regex = Regex(
                """(?:show|get|what(?:'s|\s+are)?)\s+(?:my\s+)?(?:device\s+(?:info|specs|details)|system\s+info(?:rmation)?)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // "how much storage/space/RAM do I have" / "what's my RAM usage"
        IntentPattern(
            intentName = "get_system_info",
            regex = Regex(
                """(?:how\s+much\s+(?:storage|space|memory|ram|disk\s+space)|what(?:'s|\s+is)\s+(?:my\s+)?(?:ram|memory|storage|cpu|disk)\s*(?:usage|left|remaining|level|status)?)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),

        // ── Date Diff ──
        // "how long's it until Easter" / "how long is it until Easter"
        IntentPattern(
            intentName = "get_date_diff",
            regex = Regex(
                """how\s+long(?:'s|’s|\s+is)\s+it\s+(?:until|till|to|before)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                mapOf("target_date" to cleanTargetDate(match.groupValues[1]), "direction" to "until")
            },
        ),
        // "how many days until Christmas" / "how long until my birthday on August 22"
        IntentPattern(
            intentName = "get_date_diff",
            regex = Regex(
                """(?:how\s+(?!to\s)(?:many\s+(?:days?|weeks?|waits?|months?)\s+)?(?:long\s+)?(?:until|till|to|before))\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("target_date" to cleanTargetDate(match.groupValues[1]), "direction" to "until") }
        ),
        // "how many days since March 1" / "how long since Easter"
        IntentPattern(
            intentName = "get_date_diff",
            regex = Regex(
                """(?:how\s+(?:many\s+(?:days?|weeks?|months?)\s+)?(?:long\s+)?since)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("target_date" to cleanTargetDate(match.groupValues[1]), "direction" to "since") }
        ),
        // "days until Christmas" / "weeks until New Year"
        IntentPattern(
            intentName = "get_date_diff",
            regex = Regex(
                """(?:days?|weeks?)\s+(?:until|till|to)\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("target_date" to cleanTargetDate(match.groupValues[1]), "direction" to "until") }
        ),
        // "what day of the week is 22 August" / "what day is Christmas"  (not "what day is X this year")
        IntentPattern(
            intentName = "get_date_diff",
            regex = Regex(
                """what\s+day(?:\s+of\s+the\s+week)?\s+is\s+(?!.*\bthis\s+year\b)(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("target_date" to cleanTargetDate(match.groupValues[1])) }
        ),
        // #2447: "when's King's Birthday this year" / "when is Matariki next year". Only the NZ public holidays with
        // an offline date rule route here; other "this year" questions still fall to the model.
        IntentPattern(
            intentName = "get_date_diff",
            regex = Regex(
                """when(?:\s+is|'s|’s)\s+(?:the\s+)?(king['’]?s\s+birthday|queen['’]?s\s+birthday|labou?r\s+day|matariki)\s+(this|next)\s+year\b""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                mapOf(
                    "target_date" to cleanTargetDate(match.groupValues[1]),
                    "year" to match.groupValues[2].lowercase(),
                )
            },
        ),
        // "when is ANZAC Day" / "when is Easter"  (not "when is X this year" — that falls to E4B)
        // #2436: general questions ("when's the best time to visit") are blocked by WHEN_GENERAL_QUESTION_START.
        IntentPattern(
            intentName = "get_date_diff",
            regex = Regex(
                """when(?:\s+is|'s|’s)\s+(?!.*\bthis\s+year\b)$WHEN_GENERAL_QUESTION_START(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("target_date" to cleanTargetDate(match.groupValues[1])) }
        ),

        // ── Calculator / Conversion ──
        // Symbolic expressions and helper functions: "245 * 17", "what is round(sqrt(25^2), 2)"
        // Minus-only input needs a binary minus that is spaced ("50 - 12") or the only hyphen
        // ("50-12"), so dates ("2026-11-01"), hyphenated phone numbers and a bare "-5" do not route.
        IntentPattern(
            intentName = "calculate_arithmetic",
            regex = Regex(
                """^(?:(?:what(?:'s|\s+is)|calculate|compute|evaluate)\s+)?((?=.*(?:[+*/^%()]|\b(?:sqrt|abs|floor|ceil|round)\b)|.*\d\s+-\s*\d|.*\d\s*-\s+\d|[^-]*\d-\d[^-]*$)(?:(?:sqrt|abs|floor|ceil|round)|[-+*/%^().,\d\s])+)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("expression" to match.groupValues[1].trim()) },
        ),
        // pattern:money_arithmetic (#2759): a worded calculator sum over money amounts ("$4.50 plus $1.25", "4 dollars 50
        // times 2"). The money amounts become decimals here, and the reply is written as money (see NativeIntentHandler).
        IntentPattern(
            intentName = "calculate_arithmetic",
            regex = MoneyArithmetic.EXPRESSION_RE,
            paramExtractor = { match, _ ->
                val raw = match.groupValues[1]
                val params = mutableMapOf("expression" to MoneyArithmetic.normalizeOperands(raw).trim())
                // Only a sum, a product or quotient by a plain number, or "X percent of Y", is written as money (#2759).
                if (MoneyArithmetic.isMoneyResult(raw)) params[MoneyArithmetic.OUTPUT_PARAM] = MoneyArithmetic.OUTPUT_MONEY
                params
            },
        ),
        // pattern:number_scale_word (#2781): a calculator sum with a scale word ("10 million divided by 3", "half a
        // million plus 1"). The scaled operands become exact plain numbers, and the large result is spoken with scale words.
        IntentPattern(
            intentName = "calculate_arithmetic",
            regex = ScaleWordArithmetic.EXPRESSION_RE,
            paramExtractor = { match, _ ->
                mapOf("expression" to ScaleWordArithmetic.normalizeOperands(match.groupValues[1]).trim())
            },
        ),
        // Worded calculator phrases: "what is 18.5 percent of 240", "12 divided by 3", "5 plus 7"
        IntentPattern(
            intentName = "calculate_arithmetic",
            regex = Regex(
                """^(?:(?:what(?:'s|\s+is)|calculate|compute|evaluate)\s+)?((?:-?\d+(?:\.\d+)?\s*(?:%|percent)\s+of\s+-?\d+(?:\.\d+)?|-?\d+(?:\.\d+)?(?:\s+(?:plus|minus|times|multiplied\s+by|divided\s+by|over|mod(?:ulo)?|to\s+the\s+power\s+of|raised\s+to)\s+-?\d+(?:\.\d+)?)+))\s*[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("expression" to match.groupValues[1].trim()) },
        ),
        // Worded root phrases: "square root of 144", "square root 144", "what's the cube root of 27"
        IntentPattern(
            intentName = "calculate_arithmetic",
            regex = Regex(
                """^(?:(?:what(?:'s|\s+is)|calculate|compute)\s+)?(?:the\s+)?(square|cube)\s+root\s+(?:of\s+)?(-?\d+(?:\.\d+)?)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val kind = match.groupValues[1].lowercase()
                val n = match.groupValues[2]
                val expression = if (kind == "cube") "($n)^(1/3)" else "sqrt($n)"
                mapOf("expression" to expression)
            },
        ),
        // Unit conversion phrases: "convert 5 miles to km", "what is 60 mph in km/h", "100m to yards"
        IntentPattern(
            intentName = "convert_units",
            regex = Regex(
                """^(?:(?:convert|what(?:'s|\s+is))\s+)?($unitConversionValuePattern)\s*($convertUnitPattern)\s+(?:to|in|into)\s+($convertUnitPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractUnitConversionParams(
                    value = match.groupValues[1],
                    fromUnit = match.groupValues[2],
                    toUnit = match.groupValues[3],
                )
            },
        ),
        // Reversed conversion phrasing: "how many kilometers are 5 miles", "how many cups are in 2 liters"
        IntentPattern(
            intentName = "convert_units",
            regex = Regex(
                """^how\s+many\s+($convertUnitPattern)\s+(?:(?:is|are)(?:\s+in)?|in)\s+($unitConversionValuePattern)\s*($convertUnitPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractUnitConversionParams(
                    value = match.groupValues[2],
                    fromUnit = match.groupValues[3],
                    toUnit = match.groupValues[1],
                )
            },
        ),
        IntentPattern(
            intentName = "convert_units",
            regex = Regex(
                """^(?:(?:convert|what(?:'s|\s+is))\s+)?($unitConversionValuePattern)\s*($convertUnitPattern)\s+(?:to|in|into)\s+($mixedUnitConversionTargetPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractUnitConversionParams(
                    value = match.groupValues[1],
                    fromUnit = match.groupValues[2],
                    toUnit = match.groupValues[3],
                )
            },
        ),
        IntentPattern(
            intentName = "convert_units",
            regex = Regex(
                """^(?:(?:convert|what(?:'s|\s+is))\s+)?$feetAndInchesInputPattern\s+(?:to|in|into)\s+($unitConversionUnitPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractFeetAndInchesConversionParams(
                    feet = match.groupValues[1],
                    inches = match.groupValues[2],
                    toUnit = match.groupValues[3],
                )
            },
        ),
        // Ingredient-aware cooking conversion phrases: "convert 3 tbsp of butter to grams"
        IntentPattern(
            intentName = "convert_cooking_measure",
            regex = Regex(
                """^(?:(?:convert|what(?:'s|\s+is)|how\s+much\s+is)\s+)?($cookingConversionValuePattern)\s+($cookingIngredientVolumeUnitPattern)\s+(?:of\s+)?($cookingIngredientPattern)\s+(?:to|in|into)\s+($cookingIngredientMassUnitPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractCookingConversionParams(
                    amount = match.groupValues[1],
                    fromUnit = match.groupValues[2],
                    ingredient = match.groupValues[3],
                    toUnit = match.groupValues[4],
                )
            },
        ),
        IntentPattern(
            intentName = "convert_cooking_measure",
            regex = Regex(
                """^how\s+many\s+($cookingIngredientMassUnitPattern)\s+(?:(?:is|are)(?:\s+in)?|in)\s+($cookingConversionValuePattern)\s+($cookingIngredientVolumeUnitPattern)\s+(?:of\s+)?($cookingIngredientPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractCookingConversionParams(
                    amount = match.groupValues[2],
                    fromUnit = match.groupValues[3],
                    ingredient = match.groupValues[4],
                    toUnit = match.groupValues[1],
                )
            },
        ),
        IntentPattern(
            intentName = "convert_cooking_measure",
            regex = Regex(
                """^how\s+many\s+($cookingIngredientMassUnitPattern)\s+does\s+($cookingConversionValuePattern)\s+($cookingIngredientVolumeUnitPattern)\s+(?:of\s+)?($cookingIngredientPattern)\s+weigh$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractCookingConversionParams(
                    amount = match.groupValues[2],
                    fromUnit = match.groupValues[3],
                    ingredient = match.groupValues[4],
                    toUnit = match.groupValues[1],
                )
            },
        ),
        IntentPattern(
            intentName = "convert_cooking_measure",
            regex = Regex(
                """^how\s+much\s+does\s+($cookingConversionValuePattern)\s+($cookingIngredientVolumeUnitPattern)\s+(?:of\s+)?($cookingIngredientPattern)\s+weigh(?:\s+in\s+($cookingIngredientMassUnitPattern))?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractCookingConversionParams(
                    amount = match.groupValues[1],
                    fromUnit = match.groupValues[2],
                    ingredient = match.groupValues[3],
                    toUnit = match.groupValues[4].ifBlank { "g" },
                )
            },
        ),
        IntentPattern(
            intentName = "convert_cooking_measure",
            regex = Regex(
                """^(?:(?:convert|what(?:'s|\s+is)|how\s+much\s+is)\s+)?($cookingConversionValuePattern)\s+($cookingIngredientMassUnitPattern)\s+(?:of\s+)?($cookingIngredientPattern)\s+(?:to|in|into)\s+($cookingIngredientVolumeUnitPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractCookingConversionParams(
                    amount = match.groupValues[1],
                    fromUnit = match.groupValues[2],
                    ingredient = match.groupValues[3],
                    toUnit = match.groupValues[4],
                )
            },
        ),
        IntentPattern(
            intentName = "convert_cooking_measure",
            regex = Regex(
                """^how\s+many\s+($cookingIngredientVolumeUnitPattern)\s+(?:(?:is|are)(?:\s+in)?|in)\s+($cookingConversionValuePattern)\s+($cookingIngredientMassUnitPattern)\s+(?:of\s+)?($cookingIngredientPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractCookingConversionParams(
                    amount = match.groupValues[2],
                    fromUnit = match.groupValues[3],
                    ingredient = match.groupValues[4],
                    toUnit = match.groupValues[1],
                )
            },
        ),
        // Ingredient-qualified same-category kitchen-unit conversions use the cooking path so the kitchen assumptions stay consistent.
        IntentPattern(
            intentName = "convert_cooking_measure",
            regex = Regex(
                """^(?:(?:convert|what(?:'s|\s+is)|how\s+much\s+is)\s+)?($cookingConversionValuePattern)\s+($cookingVolumeUnitPattern)\s+(?:of\s+)?($cookingIngredientPattern)\s+(?:to|in|into)\s+($cookingVolumeUnitPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractCookingConversionParams(
                    amount = match.groupValues[1],
                    fromUnit = match.groupValues[2],
                    ingredient = match.groupValues[3],
                    toUnit = match.groupValues[4],
                )
            },
        ),
        IntentPattern(
            intentName = "convert_cooking_measure",
            regex = Regex(
                """^how\s+many\s+($cookingVolumeUnitPattern)\s+(?:(?:is|are)(?:\s+in)?|in)\s+($cookingConversionValuePattern)\s+($cookingVolumeUnitPattern)\s+(?:of\s+)?($cookingIngredientPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractCookingConversionParams(
                    amount = match.groupValues[2],
                    fromUnit = match.groupValues[3],
                    ingredient = match.groupValues[4],
                    toUnit = match.groupValues[1],
                )
            },
        ),
        IntentPattern(
            intentName = "convert_cooking_measure",
            regex = Regex(
                """^(?:(?:convert|what(?:'s|\s+is)|how\s+much\s+is)\s+)?($cookingConversionValuePattern)\s+($cookingMassUnitPattern)\s+(?:of\s+)?($cookingIngredientPattern)\s+(?:to|in|into)\s+($cookingMassUnitPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractCookingConversionParams(
                    amount = match.groupValues[1],
                    fromUnit = match.groupValues[2],
                    ingredient = match.groupValues[3],
                    toUnit = match.groupValues[4],
                )
            },
        ),
        IntentPattern(
            intentName = "convert_cooking_measure",
            regex = Regex(
                """^how\s+many\s+($cookingMassUnitPattern)\s+(?:(?:is|are)(?:\s+in)?|in)\s+($cookingConversionValuePattern)\s+($cookingMassUnitPattern)\s+(?:of\s+)?($cookingIngredientPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractCookingConversionParams(
                    amount = match.groupValues[2],
                    fromUnit = match.groupValues[3],
                    ingredient = match.groupValues[4],
                    toUnit = match.groupValues[1],
                )
            },
        ),
        // Ingredient-qualified same-category non-cooking conversions still use deterministic unit math.
        IntentPattern(
            intentName = "convert_units",
            regex = Regex(
                """^(?:(?:convert|what(?:'s|\s+is)|how\s+much\s+is)\s+)?($unitConversionValuePattern)\s*($ingredientQualifiedMassUnitPattern)\s+(?:of\s+)?($cookingIngredientPattern)\s+(?:to|in|into)\s+($ingredientQualifiedMassUnitPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractUnitConversionParams(
                    value = match.groupValues[1],
                    fromUnit = match.groupValues[2],
                    toUnit = match.groupValues[4],
                )
            },
        ),
        IntentPattern(
            intentName = "convert_units",
            regex = Regex(
                """^how\s+many\s+($ingredientQualifiedMassUnitPattern)\s+(?:(?:is|are)(?:\s+in)?|in)\s+($unitConversionValuePattern)\s*($ingredientQualifiedMassUnitPattern)\s+(?:of\s+)?($cookingIngredientPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractUnitConversionParams(
                    value = match.groupValues[2],
                    fromUnit = match.groupValues[3],
                    toUnit = match.groupValues[1],
                )
            },
        ),
        IntentPattern(
            intentName = "convert_units",
            regex = Regex(
                """^(?:(?:convert|what(?:'s|\s+is)|how\s+much\s+is)\s+)?($unitConversionValuePattern)\s*($ingredientQualifiedVolumeUnitPattern)\s+(?:of\s+)?($cookingIngredientPattern)\s+(?:to|in|into)\s+($ingredientQualifiedVolumeUnitPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractUnitConversionParams(
                    value = match.groupValues[1],
                    fromUnit = match.groupValues[2],
                    toUnit = match.groupValues[4],
                )
            },
        ),
        IntentPattern(
            intentName = "convert_units",
            regex = Regex(
                """^how\s+many\s+($ingredientQualifiedVolumeUnitPattern)\s+(?:(?:is|are)(?:\s+in)?|in)\s+($unitConversionValuePattern)\s*($ingredientQualifiedVolumeUnitPattern)\s+(?:of\s+)?($cookingIngredientPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractUnitConversionParams(
                    value = match.groupValues[2],
                    fromUnit = match.groupValues[3],
                    toUnit = match.groupValues[1],
                )
            },
        ),
        // Currency conversion phrases: "convert 100 Australian dollars to New Zealand dollars", "100 aud in nzd"
        IntentPattern(
            intentName = "convert_currency",
            regex = Regex(
                """^(?:(?:convert|exchange|what(?:'s|\s+is)|how\s+much\s+is)\s+)?($currencyConversionValuePattern)\s+($currencyConversionTermPattern)\s+(?:to|in|into|for)\s+($currencyConversionTermPattern)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractCurrencyConversionParams(
                    amount = match.groupValues[1],
                    fromCurrency = match.groupValues[2],
                    toCurrency = match.groupValues[3],
                )
            },
        ),
        // Reversed currency phrasing: "how many euros are in 100 usd"
        IntentPattern(
            intentName = "convert_currency",
            regex = Regex(
                """^how\s+many\s+($currencyConversionTermPattern)\s+(?:(?:is|are)(?:\s+in)?|in)\s+($currencyConversionValuePattern)\s+($currencyConversionTermPattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractCurrencyConversionParams(
                    amount = match.groupValues[2],
                    fromCurrency = match.groupValues[3],
                    toCurrency = match.groupValues[1],
                )
            },
        ),
        // ── Lists ──
        // "add milk to my list" / "put eggs on the list" (item present, list missing) → ask which list
        IntentPattern(
            intentName = "add_to_list",
            regex = Regex(
                """^(?:add\s+((?:(?![.?!](?:\s|$)).)+?)\s+to|put\s+((?:(?![.?!](?:\s|$)).)+?)\s+on)\s+(?:(?:my|the)\s+)?list$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val item = normalizeOptionalItem(match.groupValues[1].ifBlank { match.groupValues[2] })
                if (item != null) mapOf("item" to item) else emptyMap()
            },
            requiredSlots = slotContract("add_to_list"),
            bareRequest = true,
        ),
        // "add milk to the list named shopping" / "add eggs to my list called groceries"
        // The explicit name marker distinguishes the target list from the item text.
        IntentPattern(
            intentName = "add_to_list",
            regex = Regex(
                """^add\s+((?:(?![.?!](?:\s|$)).)+?)\s+to\s+(?:(?:my|the)\s+)?list\s+(?:named|called)\s+((?:(?![.?!](?:\s|$)).)+?)(?:\s*,?\s*(?:please|pls))?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                mapOf(
                    "item" to match.groupValues[1].trim(),
                    "list_name" to match.groupValues[2].trim(),
                )
            },
            requiredSlots = slotContract("add_to_list"),
        ),

        IntentPattern(
            intentName = "add_to_list",
            regex = Regex(
                """^add\s+((?:(?![.?!](?:\s|$)).)+?)\s+to\s+(?:(?:my|the)\s+)?(?!(?:my|the)\b)((?:(?![.?!](?:\s|$)).)+?)\s+(list)(?:\s*,?\s*(?:please|pls))?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val params = mutableMapOf<String, String>()
                normalizeOptionalItem(match.groupValues[1])?.let { params["item"] = it }
                params.putAll(listNameWithDescriptor(match.groupValues[2], match.groupValues[3]))
                params
            },
            requiredSlots = slotContract("add_to_list"),
        ),
        // "put milk on my shopping list" / "put eggs on the grocery list"
        IntentPattern(
            intentName = "add_to_list",
            regex = Regex(
                """^put\s+((?:(?![.?!](?:\s|$)).)+?)\s+on\s+(?:(?:my|the)\s+)?(?!(?:my|the)\b)((?:(?![.?!](?:\s|$)).)+?)\s+(list)(?:\s*,?\s*(?:please|pls))?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val params = mutableMapOf<String, String>()
                normalizeOptionalItem(match.groupValues[1])?.let { params["item"] = it }
                params.putAll(listNameWithDescriptor(match.groupValues[2], match.groupValues[3]))
                params
            },
            requiredSlots = slotContract("add_to_list"),
        ),
        // "chuck milk on my list" / "stick eggs on the list" (item present, list missing) → ask which list
        IntentPattern(
            intentName = "add_to_list",
            regex = Regex(
                """^(?:chuck|stick|bung|pop|toss)\s+((?:(?![.?!](?:\s|$)).)+?)\s+on\s+(?:(?:my|the)\s+)?list$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val item = normalizeOptionalItem(match.groupValues[1])
                if (item != null) mapOf("item" to item) else emptyMap()
            },
            requiredSlots = slotContract("add_to_list"),
            bareRequest = true,
        ),
        // "chuck milk on the shopping list" / "stick eggs on my grocery list" — NZ/AU/UK informal verbs
        IntentPattern(
            intentName = "add_to_list",
            regex = Regex(
                """^(?:chuck|stick|bung|pop|toss)\s+((?:(?![.?!](?:\s|$)).)+?)\s+on\s+(?:(?:my|the)\s+)?(?!(?:my|the)\b)((?:(?![.?!](?:\s|$)).)+?)\s+(list)(?:\s*,?\s*(?:please|pls))?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val params = mutableMapOf<String, String>()
                normalizeOptionalItem(match.groupValues[1])?.let { params["item"] = it }
                val listName = match.groupValues[2].trim()
                if (listName.isNotBlank()) params.putAll(listNameWithDescriptor(listName, match.groupValues[3]))
                params
            },
            requiredSlots = slotContract("add_to_list"),
        ),
        // "add to my list" / "add something to my list" / "add to the shopping list" (no item) → ask what
        IntentPattern(
            intentName = "add_to_list",
            regex = Regex(
                """^(?:add|put)\s+(?:something\s+)?to\s+(?:(?:my|the)\s+)?(?:((?:(?![.?!](?:\s|$)).)+?)\s+)?(list)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val listName = match.groupValues[1].trim()
                if (listName.isNotBlank()) listNameWithDescriptor(listName, match.groupValues[2]) else emptyMap()
            },
            requiredSlots = slotContract("add_to_list"),
            bareRequest = true,
        ),
        // #2488 — "here is my list: apples, bread, eggs" / "here is my shopping list: milk, eggs" / "my grocery list is milk, eggs
        // and bread" are dictated items for a list, never a memory. No list named → ask which list (list_name slot).
        // Every part must look like an item (DICTATED_ITEM_MAX_WORDS, no clause words), or the input falls through.
        // Captures are linear: the items run to the end and are trimmed in Kotlin (no lazy-then-anchor backtracking).
        IntentPattern(
            intentName = "add_to_list",
            regex = Regex(
                """^$DICTATED_LEAD(?:([^\s:,.?!][^:,.?!]{0,39}?)\s++)?list\s*+[:,]\s*+([^?\s][^?]*)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> dictatedListParams(match.groupValues[1], match.groupValues[2]) },
            requiredSlots = slotContract("add_to_list"),
            reject = { match -> !dictatedItemsLookLikeItems(dictatedItems(match.groupValues[2])) },
        ),
        // The "is" form needs a comma, so "my list is on the fridge" or "my list is long and boring" fall through.
        IntentPattern(
            intentName = "add_to_list",
            regex = Regex(
                """^$DICTATED_LEAD(?:([^\s:,.?!][^:,.?!]{0,39}?)\s++)?list\s++(?:is|are)(?::|\s)\s*+([^?\s][^?]*)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> dictatedListParams(match.groupValues[1], match.groupValues[2]) },
            requiredSlots = slotContract("add_to_list"),
            reject = { match ->
                !match.groupValues[2].contains(',') || !dictatedItemsLookLikeItems(dictatedItems(match.groupValues[2]))
            },
        ),
        // "create a list" / "make a new list" / "start my list" / "add a list" → ask for the list name
        IntentPattern(
            intentName = "create_list",
            regex = Regex(
                """^(?:create|make|start|new|add)\s+(?:a\s+|an\s+)?(?:new\s+)?(?:my\s+)?list$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = slotContract("create_list"),
            bareRequest = true,
        ),
        // "create a list called groceries" / "make a new list called holiday packing" / "add a list called shopping"
        // Must come BEFORE generic create_list to prevent lazy (.+?) capturing "a" or "new"
        IntentPattern(
            intentName = "create_list",
            regex = Regex(
                """(?:create|make|start|add)\s+(?:a\s+|an\s+)?(?:new\s+)?list\s+called\s+((?:(?![.?!](?:\s|$)).)+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("list_name" to match.groupValues[1].trim()) },
            requiredSlots = slotContract("create_list"),
        ),
        // #2536: "add eggs to the list tonight at 3" is an add with no list name, not a list called "eggs to the". The
        // guard looks only at the text before the first "list", so "packing list for the trip to the beach" still matches.
        // "create a groceries list" / "make a new shopping list" / "add a shopping list"
        // "make a new list called holiday packing" / "create a list called groceries"
        IntentPattern(
            intentName = "create_list",
            regex = Regex(
                """(?:create|make|start|add)\s+(?:a\s+|an\s+|my\s+)?(?:new\s+)?list\s+called\s+((?:(?![.?!](?:\s|$)).)+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("list_name" to match.groupValues[1].trim()) },
            requiredSlots = slotContract("create_list"),
        ),
        IntentPattern(
            intentName = "create_list",
            regex = Regex(
                """(?:create|make|start|new|add)\s+(?:a\s+|an\s+)?(?:new\s+)?(?:my\s+)?(?!(?:it|that|this|them|to)\b)(?!(?:(?!\blist\b).)*\s+to\s+(?:my|the)\b)(?!list\b)((?:(?![.?!](?:\s|$)).)+?)\s+(list)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> listNameWithDescriptor(match.groupValues[1], match.groupValues[2]) },
            requiredSlots = slotContract("create_list"),
        ),

        // "Make a shopping list for my meal plan" / "Create a grocery list from my meal plan"
        // Handles trailing prepositional phrases after "list"
        IntentPattern(
            intentName = "create_list",
            regex = Regex(
                """(?:create|make|start|add)\s+(?:a\s+|an\s+|my\s+)?(?!(?:it|that|this|them|to)\b)(?!(?:(?!\blist\b).)*\s+to\s+(?:my|the)\b)((?:(?![.?!](?:\s|$)).)+?)\s+(list)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> listNameWithDescriptor(match.groupValues[1], match.groupValues[2]) },
            requiredSlots = slotContract("create_list"),
        ),
        // ── Meal Planner ──
        IntentPattern(
            intentName = "start_meal_planner",
            regex = Regex(
                """^(?:(?:let'?s|lets|can\s+you|could\s+you|help\s+me|i\s+(?:want|need)\s+to|i\s+would\s+like\s+to|i(?:['’])?d\s+like\s+to)\s+)?(?:plan|make|create)(?:\s+me)?\s+(?:(?:some|my)\s+)?meals?(?:\s+for\s+me)?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "start_meal_planner",
            regex = Regex(
                """^(?:(?:let'?s|lets|can\s+you|could\s+you|help\s+me|i\s+(?:want|need)\s+to|i\s+would\s+like\s+to|i(?:['’])?d\s+like\s+to)\s+)?(?:plan|make|create)(?:\s+me)?\s+(?:a\s+)?meal\s+plan(?:\s+for\s+me)?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "start_meal_planner",
            regex = Regex(
                """^(?:(?:let'?s|lets|can\s+you|could\s+you|help\s+me|i\s+(?:want|need)\s+to|i\s+would\s+like\s+to|i(?:['’])?d\s+like\s+to)\s+)?(?:meal\s+planning|plan\s+my\s+meals|help\s+me\s+plan\s+meals)[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "start_meal_planner",
            regex = Regex(
                """^(?:(?:please\s+)?(?:can\s+you|could\s+you)|i\s+(?:want|need)|i\s+would\s+like|i(?:['’])?d\s+like|give\s+me)?\s*(?:a\s+)?(?:meal\s+plan|meal\s+planning|weekly\s+menu)(?:\s+(?:for\s+the\s+week|this\s+week|weekly))?(?:\s+please)?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        IntentPattern(
            intentName = "start_meal_planner",
            regex = Regex(
                """^(?:(?:let'?s|lets|can\s+you|could\s+you|please|help\s+me)\s+)?(?:plan|start|set\s+up|organi[sz]e|map\s+out|figure\s+out|sort\s+out|prep)\s+(?:(?:(?:my|our|the|a)\s+)?(?:weekly\s+)?)?(?:meal\s+planning|meal\s+plan|meals?|dinners?|menu|meal\s+prep)(?:\s+(?:for\s+the\s+week|for\s+this\s+week|this\s+week|weekly))?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // ── Parking / location memories ──
        // Pattern: "remember that I parked on level 3" / "remember that I left the car near the entrance"
        // Must route to save_memory BEFORE save_important_date. The importantDateValuePattern
        // matches "level 3", "row C", "basement level 2" etc. via [a-zA-Z]+\s+\d{1,2}, causing
        // parking/location memories to be misrouted as important dates.
        // The "left"/"put" branch requires a vehicle noun (car/bike/scooter/vehicle) to avoid
        // stealing important-date inputs like "I left my job on 3 March".
        IntentPattern(
            intentName = "save_memory",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:remember|save|store|note|don't\s+forget)(?:\s+that)?\s+(I\s+(?:parked\s+.*|(?:left|put)\s+(?:my|the)\s+(?:car|bike|scooter|vehicle)\s+.*))$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("content" to match.groupValues[1].trim()) },
            requiredSlots = slotContract("save_memory"),
        ),
        // ── Important Dates ──
        IntentPattern(
            intentName = "list_important_dates",
            regex = Regex(
                """^(?:list|show(?:\s+me)?|what(?:'s|\s+are))\s+(?:my\s+)?important (?:dates|days)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            bareRequest = true,
        ),
        IntentPattern(
            intentName = "save_important_date",
            regex = Regex(
                """^(?:remember|save|store|note|don't\s+forget|add|create)(?:\s+that)?\s+(?:(?:an?\s+)?important\s+(?:date|day)(?:\s+for)?\s+)?(.+?)\s+(?:is|as|on)(?:\s+the)?\s+($importantDateValuePattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractImportantDateParams(
                    label = match.groupValues[1],
                    date = match.groupValues[2],
                )
            },
            requiredSlots = slotContract("save_important_date"),
        ),
        IntentPattern(
            intentName = "save_important_date",
            regex = Regex(
                """^my\s+(.+?)\s+is(?:\s+on)?(?:\s+the)?\s+($importantDateValuePattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractImportantDateParams(
                    label = match.groupValues[1],
                    date = match.groupValues[2],
                )
            },
            requiredSlots = slotContract("save_important_date"),
        ),
        IntentPattern(
            intentName = "save_important_date",
            regex = Regex(
                """^(?:add|create|save|store)(?:\s+an?)?\s+important\s+(?:date|day)(?:\s+for)?\s+($importantDateValuePattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                // Date only, no label — NeedsSlot(label) will fire
                mapOf("date" to match.groupValues[1].trim())
            },
            requiredSlots = slotContract("save_important_date"),
        ),
        IntentPattern(
            intentName = "save_important_date",
            regex = Regex(
                """^(?:remember|save|store|note|don't\s+forget|add|create)(?:\s+that)?\s+(?:the\s+)?($importantDateValuePattern)\s+(?:as|is)\s+(?:an?\s+)?important\s+(?:date|day)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                // "Save the 26th of June as an important date" — date given, label unknown
                mapOf("date" to match.groupValues[1].trim())
            },
            requiredSlots = slotContract("save_important_date"),
        ),
        IntentPattern(
            intentName = "save_important_date",
            regex = Regex(
                """^(?:add|create|save|store)(?:\s+an?)?\s+important\s+(?:date|day)(?:\s+for)?\s+(.+?)\s+(?:on\s+)?(?:the\s+)?($importantDateValuePattern)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                extractImportantDateParams(
                    label = match.groupValues[1],
                    date = match.groupValues[2],
                )
            },
            requiredSlots = slotContract("save_important_date"),
        ),
        IntentPattern(
            intentName = "save_important_date",
            regex = Regex(
                """^(?:remember|save|store|add|create)(?:\s+that)?\s+(?:(?:an?\s+)?important\s+(?:date|day)(?:\s+for)?\s+)?(.+?\b(?:birthday|anniversary)\b.*)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                normalizeImportantDateLabelOrNull(match.groupValues[1])?.let { mapOf("label" to it) } ?: emptyMap()
            },
            requiredSlots = slotContract("save_important_date"),
        ),
        IntentPattern(
            intentName = "remove_important_date",
            regex = Regex(
                """^(?:remove|delete|forget)\s+(.+?)\s+from\s+(?:my\s+)?important (?:dates|days)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                normalizeImportantDateLabelOrNull(match.groupValues[1])?.let { mapOf("label" to it) } ?: emptyMap()
            },
            requiredSlots = slotContract("remove_important_date"),
        ),
        IntentPattern(
            intentName = "remove_important_date",
            regex = Regex(
                // "forget <a birthday>" asks first and takes memories and messages too: ForgetWording (#2958).
                """^(?:remove|delete)\s+(.+?\b(?:birthday|anniversary)\b.*)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                normalizeImportantDateLabelOrNull(match.groupValues[1])?.let { mapOf("label" to it) } ?: emptyMap()
            },
            requiredSlots = slotContract("remove_important_date"),
        ),
        // "remove milk from my shopping list" / "take eggs off the grocery list"
        IntentPattern(
            intentName = "remove_from_list",
            regex = Regex(
                """(?:remove|delete|take(?!\s+me\b)|cross off)\s+((?:(?![.?!](?:\s|$)).)+?)\s+(?:from|off)\s+(?:(?:my|the)\s+)?((?:(?![.?!](?:\s|$)).)+?)\s+(list)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val params = mutableMapOf(
                    "item" to match.groupValues[1].trim(),
                )
                params.putAll(listNameWithDescriptor(match.groupValues[2], match.groupValues[3]))
                params
            },
        ),
        // "remove walk the dog from my reminders" (#2205) — reminders are a list container without the word "list".
        // Reminders made with "remind me to … at <time>" land in the to-do list, so that list is searched second.
        IntentPattern(
            intentName = "remove_from_list",
            regex = Regex(
                """${REMOVAL_LEAD}(?:remove|delete)\s+(.+?)\s+(?:from|off)\s+(?:(?:my|the|our)\s+)?(reminders)(?:\s+please)?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                mapOf("item" to match.groupValues[1].trim()) +
                    listNameWithDescriptor(match.groupValues[2], "list") +
                    mapOf("fallback_list_name" to "to-do list")
            },
        ),
        // "delete the reminder to call the vet" (#2747) — a reminder from "remind me to … at <time>" is a to-do item
        // with a notification, so the removal searches the to-do list for it. Only reminders are removed this way.
        IntentPattern(
            intentName = "remove_from_list",
            regex = Regex(
                """${REMOVAL_LEAD}(?:remove|delete|cancel)\s+(?:the|my|that|this)\s+reminder\s+to\s+(.+?)(?:\s+please)?[.!?]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                mapOf("item" to match.groupValues[1].trim()) +
                    listNameWithDescriptor("reminders", "list") +
                    mapOf("fallback_list_name" to "to-do list")
            },
        ),
        // "display list called shopping" / "show list called groceries"
        IntentPattern(
            intentName = "get_list_items",
            regex = Regex(
                """\b(?:display|show|read|get(?:\s+me(?=\s+the\b))?)\s+(?:the\s+)?list\s+called\s+((?:(?![.?!](?:\s|$)).)+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("list_name" to match.groupValues[1].trim()) },
        ),
        // "what's on my shopping list" / "what's in my shopping list" / "show me my grocery list"
        IntentPattern(
            intentName = "get_list_items",
            regex = Regex(
                """\b(?:what(?:'s|\s+is)\s+(?:on|in)|show(?:\s+me)?|read(?:\s+(?:out|me))?|get(?!\s+me\s)|get\s+me(?=\s+(?:my|the)\s+(?!list\b))|list)\s+(?:(?:my|the)\s+)?((?:(?![.?!](?:\s|$)).)+?)\s+(list)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> listNameWithDescriptor(match.groupValues[1], match.groupValues[2]) },
        ),
        // "what do I need to get from the shops" / "what do I need from Bunnings"
        // Captures any place; NativeIntentHandler resolves known store categories and named lists.
        // Leading my/our/the/a and trailing time qualifiers (today, tomorrow, this week, later, ...) are stripped.
        IntentPattern(
            intentName = "get_list_items",
            regex = Regex(
                """^what\s+do\s+(?:i|we)\s+need(?:\s+to\s+(?:get|buy))?\s+(?:from|at)\s+(?:(?:the|a|my|our)\s+)?((?:(?![.?!](?:\s|$)).)+?)(?:\s+(?:today|tonight|tomorrow|this\s+(?:week|weekend)|later|on\s+the\s+way\s+home))?[?.!]*$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                mapOf(
                    "list_name" to match.groupValues[1].trim(),
                    "fallthrough_on_missing" to "true",
                )
            },
        ),


        // ── Save Memory ──
        // Pattern: "remember something" / "save something to memory" → ask what to remember
        IntentPattern(
            intentName = "save_memory",
            regex = Regex(
                """^(?:remember\s+something|(?:save|store|keep)\s+something\s+(?:to|in)\s+memory)$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = slotContract("save_memory"),
            bareRequest = true,
        ),
        // Pattern: "save to memory that X" / "save to memory: X" / "save that X"
        // NOTE: "save this/it to memory" is intentionally excluded — "this" and "it" are
        // anaphoric references that require LLM context to resolve (see #937).
        IntentPattern(
            intentName = "save_memory",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:save|store|keep)\s+(?:(?:to|in)\s+memory(?:\s+that)?|that(?!\s+(?:to|in|into|on|as|for|down)\b|\s+(?:notes?|lists?|ones?|answers?|recipes?)\b))\s*[:\-–]?\s*(?=.*[\p{L}\p{N}])(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                // Strip trailing "to/in memory" that can appear when "that" is used as a
                // demonstrative (e.g. "save that to memory") rather than a conjunction.
                // Use a regex replace (IGNORE_CASE) because removeSuffix is case-sensitive.
                val stripped = match.groupValues[1].trim()
                    .replace(Regex("(?:^|\\s+)(?:to|in)\\s+memory$", RegexOption.IGNORE_CASE), "")
                    .trim()
                // Reject single anaphoric tokens that survived stripping (e.g. "save that it to memory").
                val ANAPHORIC = setOf("it", "this", "that")
                if (stripped.isBlank() || stripped.lowercase() in ANAPHORIC) emptyMap()
                else mapOf("content" to stripped)
            },
            requiredSlots = slotContract("save_memory"),
        ),
        // Pattern: "remember that X" / "remember: X"
        // Excludes first-person + context-reference openers (I, I'm, this, that, it) —
        // those need LLM to resolve conjugation and anaphora.
        IntentPattern(
            intentName = "save_memory",
            regex = Regex(
                """^$WAKE_NAME_LEAD(?:(?:can|could|would)\s+you\s+|please\s+)?remember\s+(?:that\s+)?[:\-–]?\s*(?!(?:this|that|it)\b)(\S.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("content" to match.groupValues[1].trim()) },
            requiredSlots = slotContract("save_memory"),
        ),
        // Pattern: "note that X" / "make a note that X" / "don't forget that X"
        // First-person ("I prefer X") is now handled by normaliseSaveContent so no longer falls
        // through to E4B. Only true anaphoric tokens (this/that/it) still fall through.
        IntentPattern(
            intentName = "save_memory",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:note|don't\s+forget)\s+(?:that\s+)?[:\-–]?\s*(?!(?:this|that|it|to\s+(?:my)?self)\b)(\S.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("content" to match.groupValues[1].trim()) },
            requiredSlots = slotContract("save_memory"),
        ),
        // Pattern: "my X is Y" — captures personal facts like "my dog's name is Biscuit"
        // Anchored to start of message and requires "my" to reduce false positives.
        IntentPattern(
            intentName = "save_memory",
            regex = Regex(
                """^my\s+(.{3,60})\s+is\s+(.{1,100})$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, raw ->
                mapOf("content" to UnaskedSecrets.withoutAsk(raw))
            },
            requiredSlots = slotContract("save_memory"),
            // #2488 — "my (X )?list is a, b" is a list, never a memory. Falls through so it is not saved as a memory.
            // #2981 — nor is a PIN, password or card number that the user only mentions. It is an ordinary message for the model.
            reject = { match ->
                (codesAreFacts.get() != true && UnaskedSecrets.isIn(match.value).also { if (it) codeRefused.set(true) }) ||
                match.groupValues[1].trim().endsWith("list", ignoreCase = true) || MY_LIST_IS_RE.containsMatchIn(match.value)
            },
        ),
        // ── Notes ──
        // Pattern: bare "make a note" / "take a note" / "save a note" — no content → create_note slot-fill.
        // NOTE: must sit before the content-bearing make/take/save pattern to short-circuit it.
        // (Previously routed to save_memory, which was semantically wrong.)
        IntentPattern(
            intentName = "create_note",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:make|take|save)\s+(?:a\s+)?note\b(?:\s*[.!?])?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = slotContract("create_note"),
            bareRequest = true,
        ),
        // Pattern: "make a note that X" / "take a note that X" / "save a note that X" / "make a note X"
        IntentPattern(
            intentName = "create_note",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:make|take|save)\s+(?:a\s+)?note(?:\s+(?:that|about|for|on))?[:\-–]?\s*(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val content = normalizeOptionalItem(match.groupValues[1])
                mapOf("content" to (content ?: ""))
            },
            requiredSlots = slotContract("create_note"),
        ),
        // Pattern: bare "create a note" / "add a note" / "new note" — no content → slot-fill
        IntentPattern(
            intentName = "create_note",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:create|add|start)\s+(?:a\s+)?(?:new\s+)?note\b(?:\s*[.!?])?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = slotContract("create_note"),
            bareRequest = true,
        ),
        // Pattern: "create a note about/for/: X" / "add a note about X" / "new note: X"
        IntentPattern(
            intentName = "create_note",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:create|add|start)\s+(?:a\s+)?(?:new\s+)?note(?:\s+(?:about|for|on|:))?[:\-–]?\s*(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val content = normalizeOptionalItem(match.groupValues[1])
                mapOf("content" to (content ?: ""))
            },
            requiredSlots = slotContract("create_note"),
        ),
        // Pattern: "note: X" / "new note X" — terse shorthand
        IntentPattern(
            intentName = "create_note",
            regex = Regex(
                """^(?:new\s+)?note[:\-–]\s*(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val content = normalizeOptionalItem(match.groupValues[1])
                mapOf("content" to (content ?: ""))
            },
            requiredSlots = slotContract("create_note"),
        ),
        // Pattern: "write down X" / "jot down X" / "put down X"
        IntentPattern(
            intentName = "create_note",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:write|jot|put)\s+down\s+(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val content = normalizeOptionalItem(match.groupValues[1])
                mapOf("content" to (content ?: ""))
            },
            requiredSlots = slotContract("create_note"),
        ),
        // Pattern: bare "write/jot/put something down" — no clear content → slot-fill
        IntentPattern(
            intentName = "create_note",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:write|jot|put)\s+(?:something\s+)?down\b(?:\s*[.!?])?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = slotContract("create_note"),
            bareRequest = true,
        ),
        // Bare "voice memo" / "add a voice memo" / "create a voice memo" — no content → slot-fill
        IntentPattern(
            intentName = "create_note",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:create\s+(?:a\s+)?|add\s+(?:a\s+)?|record\s+(?:a\s+)?)?voice\s+memo\b(?:\s*[.!?])?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = slotContract("create_note"),
            bareRequest = true,
        ),
        // Bare "save/make/take/add a voice memo" — no content → slot-fill
        IntentPattern(
            intentName = "create_note",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:save|make|take|add|create|record|start)\s+(?:a\s+)?(?:new\s+)?voice\s+memo\b(?:\s*[.!?])?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = slotContract("create_note"),
            bareRequest = true,
        ),
        // Pattern: "voice memo: X" / "save a voice memo about X" (with content)
        IntentPattern(
            intentName = "create_note",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:(?:save|make|take|add|create|record|start|write)\s+(?:a\s+)?(?:new\s+)?)?voice\s+memo(?:\s+(?:about|that|for|on))?\s*[:\-–]?\s*(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val raw = match.groupValues[1].trim().trimStart('-', ':', '–')
                val content = normalizeOptionalItem(raw)
                mapOf("content" to (content ?: ""))
            },
            requiredSlots = slotContract("create_note"),
        ),
        // Bare "save/make/take/add a memo" / "note to self" — no content → slot-fill
        // "memo" and "note to self" are common voice synonyms for "note".
        IntentPattern(
            intentName = "create_note",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:(?:save|make|take|add|create|record|start)\s+(?:a\s+)?(?:new\s+)?memo|note\s+to\s+(?:my)?self)\b(?:\s*[.!?])?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
            requiredSlots = slotContract("create_note"),
            bareRequest = true,
        ),
        // Pattern: "save/make a memo: X" / "take a memo about X" / "note to self: X"
        IntentPattern(
            intentName = "create_note",
            regex = Regex(
                """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:(?:save|make|take|add|create|record|write)\s+(?:a\s+)?(?:new\s+)?memo\b|note\s+to\s+(?:my)?self)(?:\s+(?:that|about|for|on))?[:\-–]?\s*(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                val content = normalizeOptionalItem(match.groupValues[1])
                mapOf("content" to (content ?: ""))
            },
            requiredSlots = slotContract("create_note"),
        ),
        // Pattern: "show/list/display/check/read [my] notes"
        IntentPattern(
            intentName = "list_notes",
            regex = Regex(
                """^(?:show|list|display|show\s+me|list\s+for\s+me|check|read(?:\s+me)?|pull\s+up)\s+(?:my\s+)?notes\b(?:\s*[.!?])?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),
        // Pattern: "what notes [do I have]" / "have I written/jotted down" / "my notes"
        IntentPattern(
            intentName = "list_notes",
            regex = Regex(
                """^(?:what\s+notes(?:\s+do\s+(?:I|you)\s+have(?:\s+saved)?)?\b|what\s+(?:have|did)\s+I\s+(?:(?:write|wrote|written)(?:\s+down)?|(?:jot|jotted)(?:\s+down)?)|(?:do\s+(?:I|you)\s+have\s+)?(?:any\s+)?(?:my\s+)?notes(?:\s+(?:saved|stored))?)(?:\s*[.!?])?$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> emptyMap() },
        ),

        // ── Brightness ──
        // Explicit Android-compat: "increase brightness" — split from complex alternation
        IntentPattern(
            intentName = "set_brightness",
            regex = Regex(
                """increase\s+(?:the\s+)?(?:screen\s+)?brightness""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("direction" to "up") },
        ),
        IntentPattern(
            intentName = "set_brightness",
            regex = Regex(
                """(?:raise|turn\s+up|brighten|max(?:imize)?)\s+(?:the\s+)?(?:screen\s+)?brightness""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("direction" to "up") },
        ),
        IntentPattern(
            intentName = "set_brightness",
            regex = Regex(
                """(?:decrease|reduce|lower|turn\s+down|dim|min(?:imize)?)\s+(?:the\s+)?(?:screen\s+)?brightness""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("direction" to "down") },
        ),
        // "dim the screen" / "dim the display" — no "brightness" keyword
        IntentPattern(
            intentName = "set_brightness",
            regex = Regex(
                """dim\s+(?:the\s+)?(?:screen|display)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, _ -> mapOf("direction" to "down") },
        ),
        IntentPattern(
            intentName = "set_brightness",
            regex = Regex(
                """brightness\s+(?:up|down|max|min|full|half|low)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { _, raw ->
                val direction = if (raw.lowercase().contains(Regex("up|max|full"))) "up" else "down"
                mapOf("direction" to direction)
            },
        ),
        IntentPattern(
            intentName = "set_brightness",
            regex = Regex(
                """(?:set|change)\s+(?:the\s+)?(?:screen\s+)?brightness\s+(?:to\s+)?(\d+)\s*%?""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ ->
                mapOf("value" to match.groupValues[1], "is_percent" to "true")
            },
        ),

        // ── Smart Home (MUST BE LAST — most generic) ──
        // Exclude media/computing devices and alarm/timer keywords that have dedicated intents.
        IntentPattern(
            intentName = "smart_home_on",
            regex = Regex(
                """(?:turn|switch)\s+on\s+(?!(?:the\s+|my\s+)?(?:phone|screen)\s*[.?!]*$)(?!.*\b(?:tv|television|music|tunes|spotify|netflix|youtube|plex|alarm|alarms|timer|notifications?|sound(?!\s*bar\b)|volume|dark\s+mode|quiet\s+hours|do\s+not\s+disturb|dnd|focus|silent|quiet\s+mode)\b)(?:the\s+)?(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("device" to match.groupValues[1].trim()) },
        ),
        // Terse: "lights on" / "heater on" — object + on, no verb.
        // isFallback = true: only fires if no more-specific non-fallback pattern matched,
        // preventing ambiguous inputs like "hold on" from landing here.
        IntentPattern(
            intentName = "smart_home_on",
            regex = Regex(
                """^(?!(?:wifi|wi-fi|bluetooth|bt|hotspot|airplane|flight|dnd|torch|flashlight|hold|what|is|are|how|when|where|who|why|which|does|do|did|can|could|would|should|will|am|was|were)\b)(?!get\s+me\s+(?!(?:the|my)\s))(?:get\s+(?:me\s+)?(?=(?:the|my)\s))?(?:the\s+)?(.+?)\s+on$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("device" to match.groupValues[1].trim()) },
            isFallback = true,
        ),
        IntentPattern(
            intentName = "smart_home_off",
            regex = Regex(
                """(?:turn|switch)\s+off\s+(?!(?:the\s+|my\s+)?(?:phone|screen)\s*[.?!]*$)(?!.*\b(?:tv|television|music|tunes|spotify|netflix|youtube|plex|alarm|alarms|timer|notifications?|sound(?!\s*bar\b)|volume|dark\s+mode|quiet\s+hours|do\s+not\s+disturb|dnd|focus|silent|quiet\s+mode)\b)(?:the\s+)?(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("device" to match.groupValues[1].trim()) },
        ),
        // Terse: "lights off" / "heater off" — object + off, no verb.
        // isFallback = true: only fires if no more-specific non-fallback pattern matched.
        IntentPattern(
            intentName = "smart_home_off",
            regex = Regex(
                """^(?!(?:wifi|wi-fi|bluetooth|bt|hotspot|airplane|flight|dnd|torch|flashlight)\b)(?!get\s+me\s+(?!(?:the|my)\s))(?:get\s+(?:me\s+)?(?=(?:the|my)\s))?(?:the\s+)?(.+?)\s+off$""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("device" to match.groupValues[1].trim()) },
            isFallback = true,
        ),
        // Colloquial: "kill the lights" / "kill the heater" — exclude flashlight/torch words (send to classifier)
        IntentPattern(
            intentName = "smart_home_off",
            regex = Regex(
                """kill\s+(?!(?:the\s+)?(?:flashlight|torch)\b)(?:the\s+)?(.+)""",
                RegexOption.IGNORE_CASE,
            ),
            paramExtractor = { match, _ -> mapOf("device" to match.groupValues[1].trim()) },
        ),
    )

    // ── Main routing ──────────────────────────────────────────────────────────

    /**
     * Attempts to match [trimmed] against [candidates] in order.
     * Returns the first [RouteResult.RegexMatch] or [RouteResult.NeedsSlot] found, or null if
     * no pattern matches.
     */
    private fun missingRequiredSlot(
        requiredSlots: Map<String, com.kernel.ai.core.skills.slot.SlotSpec>,
        params: Map<String, String>,
    ): com.kernel.ai.core.skills.slot.SlotSpec? =
        com.kernel.ai.core.skills.slot.firstMissingSlot(requiredSlots, params)

    fun nextMissingSlot(
        intentName: String,
        params: Map<String, String>,
    ): com.kernel.ai.core.skills.slot.SlotSpec? = missingRequiredSlot(slotContract(intentName), params)

    /**
     * #2979: the question for an optional slot a validator rejected (weather place, alarm day, timer label). An optional
     * slot is never required, so [nextMissingSlot] does not ask for it; only a rejected value opens its question.
     */
    private fun optionalSlotSpec(intentName: String, slotName: String): com.kernel.ai.core.skills.slot.SlotSpec? =
        intentContractRegistry?.get(intentName)?.optionalSlots?.get(slotName)

    private val slotValidationRegistry by lazy { com.kernel.ai.core.skills.slot.SlotValidationRegistry() }

    /**
     * Deterministic slot question for an in-place match (#2082). Returns the first missing required
     * slot, or re-asks a present value that fails its validator with that slot dropped. Null when the
     * intent can run as it is. Only contract and validator rules may ask a slot, never model text.
     */
    fun pendingSlotFor(
        intentName: String,
        params: Map<String, String>,
    ): com.kernel.ai.core.skills.slot.PendingSlotRequest? {
        nextMissingSlot(intentName, params)?.let { missing ->
            return com.kernel.ai.core.skills.slot.PendingSlotRequest(intentName, params, missing)
        }
        for ((slotName, value) in params) {
            if (slotName == "intent_name" || slotName == "raw_query") continue
            if (slotValidationRegistry.validate(intentName, slotName, value).isValid) continue
            val spec = slotContract(intentName)[slotName] ?: optionalSlotSpec(intentName, slotName) ?: return null
            // #2965: a rejected list name takes its creation name with it, so a list with that name is not made.
            val kept = if (slotName == "list_name") params - slotName - "list_name_for_creation" else params - slotName
            return com.kernel.ai.core.skills.slot.PendingSlotRequest(intentName, kept, spec)
        }
        return null
    }

    /**
     * #2488 — params for a dictated list. "item" carries the joined items so the add_to_list contract is met; "items" is the
     * JSON array the native handler adds in one go. The list name is absent when the user did not name one, or named only
     * with modifiers ("new", "updated", "full", ...).
     */
    private fun dictatedListParams(name: String, rawItems: String): Map<String, String> {
        val items = dictatedItems(rawItems)
        if (items.isEmpty()) return emptyMap()
        val params = mutableMapOf(
            "item" to items.joinToString(", "),
            "items" to items.joinToString(",", "[", "]") { item ->
                "\"" + item.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            },
        )
        dictatedListName(name)?.let { params.putAll(listNameWithDescriptor(it, "list")) }
        return params
    }

    private fun dictatedItems(raw: String): List<String> = AnaphoricListAddResolver.splitItems(raw.trim())

    /** Every comma part is a short item: at most [DICTATED_ITEM_MAX_WORDS] words and no clause word ("I'm stressed", "so much"). */
    private fun dictatedItemsLookLikeItems(items: List<String>): Boolean = items.isNotEmpty() && items.all { item ->
        val words = item.split(Regex("\\s+")).map { it.lowercase().trim(' ', '.', ',', '!', '?') }.filter { it.isNotEmpty() }
        words.size in 1..DICTATED_ITEM_MAX_WORDS && words.none { it in DICTATED_CLAUSE_WORDS }
    }

    private fun dictatedListName(raw: String): String? = raw.split(Regex("\\s+"))
        .filter { it.isNotBlank() && it.lowercase() !in DICTATED_LIST_MODIFIERS }
        .joinToString(" ")
        .takeIf { it.isNotEmpty() }

    private fun listNameWithDescriptor(name: String, descriptor: String): Map<String, String> {
        val base = name.trim()
        return mapOf(
            "list_name" to "$base $descriptor",
            "list_name_for_creation" to base,
        )
    }

    /** Range/keyword params for calendar read phrasings; no range means the skill's default (today). */
    private fun calendarReadParams(raw: String, keyword: String? = null): Map<String, String> {
        val lower = raw.lowercase()
        // #3240: the weekday two days from now. Null when the question names tomorrow too.
        val inTwoDays = clock().plusDays(2).dayOfWeek.name
        val range = when {
            RequestedDay.asWeekday(raw, calendarClock())?.contains(inTwoDays, ignoreCase = true) == true -> "day_after_tomorrow"
            Regex("""\bnext\s+week\b""").containsMatchIn(lower) -> "next_week"
            Regex("""\b(?:this|rest\s+of\s+the)\s+week\b""").containsMatchIn(lower) -> "this_week"
            Regex("""\b(?:this|the)\s+weekend\b""").containsMatchIn(lower) -> "this_weekend"
            Regex("""\btomorrow\b""").containsMatchIn(lower) -> "tomorrow"
            Regex("""\btoday\b""").containsMatchIn(lower) -> "today"
            Regex("""\b(?:coming\s+up|upcoming|next\s+(?:7|seven)\s+days)\b""").containsMatchIn(lower) -> "upcoming"
            keyword != null -> null
            // #3242: any other day. The reader says so when it is not clear which one, and never shows today instead.
            else -> when (val day = RequestedDay.inQuestion(raw, calendarClock())) {
                RequestedDay.None -> null
                RequestedDay.Unclear -> UNCLEAR_CALENDAR_DAY
                is RequestedDay.One -> if (day.date == clock().toLocalDate()) "today" else day.date.toString()
            }
        }
        return buildMap {
            range?.let { put("range", it) }
            keyword?.takeIf { it.isNotBlank() }?.let { put("keyword", it) }
        }
    }

    private fun tryMatchPatterns(
        typed: String,
        candidates: List<IntentPattern>,
        routeInput: String,
        wholeInputOnly: Boolean = false,
        politeQuestion: Boolean = false,
    ): RouteResult? {
        val isAlone = besideOtherWords.get() != true
        val unpunctuated = if (!isAlone) null else RouterLeads.withoutClosingPunctuation(typed, politeQuestion)
        for (pattern in candidates) {
            if (pattern.onlyAlone && !isAlone) continue
            val asTyped = pattern.regex.find(typed)
            // #3295 — in the pattern's own turn, so "Make a list." asks for the name before a later pattern takes "a" as the name.
            val match = asTyped ?: unpunctuated?.takeIf { pattern.bareRequest }?.let { pattern.regex.matchEntire(it) } ?: continue
            val trimmed = if (asTyped != null) typed else unpunctuated.orEmpty()
            // #2455 — on a long input the match must be the whole command: it starts at the first character and ends at
            // the last, so a command word inside pasted prose cannot claim the input.
            if (wholeInputOnly && (match.range.first != 0 || match.range.last != trimmed.length - 1)) continue
            if (pattern.reject(match)) continue
            // #2292 — a DND toggle never runs on a negation or a schedule. Keep trying so the input can fall through.
            if (pattern.intentName in DND_TOGGLE_INTENTS && DND_NEGATION_OR_SCHEDULE_RE.containsMatchIn(trimmed)) continue
            // #2475 — a track change is never a question or a list follow-up ("what's the next one", "previous one in
            // the list"). Keep trying so the input falls through to the model. Plain skip commands are not affected.
            if (pattern.intentName in TRACK_CHANGE_INTENTS && TRACK_QUESTION_OR_LIST_RE.containsMatchIn(trimmed)) continue
            val extracted = pattern.paramExtractor(match, trimmed)
            // #2155 — a list_name that spans a sentence or carries a negation is a mis-capture; keep trying.
            if (pattern.intentName in LIST_INTENTS && extracted["list_name"]?.let { UNSAFE_LIST_NAME_RE.containsMatchIn(it) } == true) continue
            // #2205 — a vetoed timer cancel ends the whole route. Skipping to the next pattern let the set_timer duration
            // rule create a timer for "don't cancel the 5 minute timer". Lead veto: negation or question before the verb.
            // Name veto: a preposition followed by a determiner inside the name.
            if (pattern.intentName in TIMER_CANCEL_INTENTS &&
                (timerCancelVetoed(trimmed, match.range.first) ||
                    extracted["name"]?.let { TIMER_NAME_UNSAFE_RE.containsMatchIn(it) } == true)
            ) {
                return RouteResult.FallThrough(input = routeInput)
            }
            // #1453 — weather parameter-semantic normalisation: every deterministic
            // get_weather match shares one conservative normaliser so forecast
            // horizons, "tomorrow", "this week", and named locations survive
            // regardless of which pattern matched.
            val params =
                if (pattern.intentName == "get_weather") normalizeWeatherParams(trimmed, extracted) else extracted
            val missingSlot = missingRequiredSlot(pattern.requiredSlots, params)?.let { slot ->
                // #2488 — several dictated items: ask "them", not "it".
                if (slot.name == "list_name" && params.containsKey("items") && params["item"]?.contains(", ") == true) {
                    slot.copy(promptTemplate = "Which list should I add them to?")
                } else {
                    slot
                }
            }
            val intent = MatchedIntent(
                intentName = pattern.intentName,
                params = params,
                source = "regex",
            )
            return if (missingSlot != null) {
                RouteResult.NeedsSlot(intent, missingSlot)
            } else {
                RouteResult.RegexMatch(intent)
            }
        }
        return null
    }

    /**
     * Suspends until the classifier is ready, or until [timeoutMs] elapses, or until
     * the classifier permanently fails. Classifier-not-ready is a transient race on
     * first message after app start (MiniLMIntentClassifier async init).
     *
     * This is a **suspend-friendly** replacement for an older blocking `runBlocking`
     * inside `MiniLMIntentClassifier.classify()`. Callers inside `viewModelScope`
     * (or any coroutine context) should invoke this before `route()` to prevent
     * the classifier from returning null on the first user message.
     *
     * If the classifier is null, already ready, or has permanently failed, this
     * returns immediately. Otherwise it polls [isReady] until the timeout.
     */
    suspend fun awaitClassifierReady(timeoutMs: Long = 2000L) {
        val cls = classifier ?: return
        if (cls.isReady() || cls.isFailed()) return
        Log.d("QuickIntentRouter", "awaitClassifierReady: classifier not ready, waiting up to ${timeoutMs}ms")
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (cls.isFailed()) {
                Log.i("QuickIntentRouter", "awaitClassifierReady: classifier failed to initialise")
                return
            }
            if (cls.isReady()) {
                Log.d("QuickIntentRouter", "awaitClassifierReady: classifier became ready")
                return
            }
            delay(50)
        }
        Log.i("QuickIntentRouter", "awaitClassifierReady: timed out after ${timeoutMs}ms, classifier not ready")
    }


    private val arithmeticUnitWords = "(?:one|two|three|four|five|six|seven|eight|nine)"
    private val arithmeticWordSeparator = Regex("""[\s-]+""")
    private val arithmeticSmallWords = "(?:zero|$arithmeticUnitWords|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen)"
    private val arithmeticTensWords = "(?:twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)"
    private val arithmeticSpokenOperand = "(?:$arithmeticSmallWords|$arithmeticTensWords(?:[- ]$arithmeticUnitWords)?|$arithmeticUnitWords\\s+hundred)"
    private val imperativeArithmeticOperand = "(?:-?\\d+(?:\\.\\d+)?|$arithmeticSpokenOperand)"
    private val imperativeMultiply = Regex(
        """^multiply\s+($imperativeArithmeticOperand)\s+by\s+($imperativeArithmeticOperand)[.!?]*$""",
        RegexOption.IGNORE_CASE,
    )
    private val imperativeDivide = Regex(
        """^divide\s+($imperativeArithmeticOperand)\s+by\s+($imperativeArithmeticOperand)[.!?]*$""",
        RegexOption.IGNORE_CASE,
    )
    private val imperativeAdd = Regex(
        """^add\s+($imperativeArithmeticOperand)\s+(?:and|to)\s+($imperativeArithmeticOperand)[.!?]*$""",
        RegexOption.IGNORE_CASE,
    )
    private val imperativeSubtract = Regex(
        """^subtract\s+($imperativeArithmeticOperand)\s+from\s+($imperativeArithmeticOperand)[.!?]*$""",
        RegexOption.IGNORE_CASE,
    )

    // #1695 — bounded percentage-change phrasing, normalised to "base * (1 ± (pct / 100))".
    // Only non-negative percents are accepted; a signed percent stays ambiguous and falls through.
    private val percentOperand = "($imperativeArithmeticOperand)(?:\\s*%|\\s+percent)"
    private val baseOperand = "($imperativeArithmeticOperand)"
    private data class PercentChangeForm(val regex: Regex, val baseGroup: Int, val percentGroup: Int, val sign: String)
    private val percentChangeForms = listOf(
        PercentChangeForm(Regex("""^add\s+$percentOperand\s+to\s+$baseOperand[.!?]*$""", RegexOption.IGNORE_CASE), 2, 1, "+"),
        PercentChangeForm(Regex("""^take\s+$percentOperand\s+off\s+$baseOperand[.!?]*$""", RegexOption.IGNORE_CASE), 2, 1, "-"),
        PercentChangeForm(Regex("""^subtract\s+$percentOperand\s+from\s+$baseOperand[.!?]*$""", RegexOption.IGNORE_CASE), 2, 1, "-"),
        PercentChangeForm(Regex("""^increase\s+$baseOperand\s+by\s+$percentOperand[.!?]*$""", RegexOption.IGNORE_CASE), 1, 2, "+"),
        PercentChangeForm(Regex("""^(?:decrease|reduce)\s+$baseOperand\s+by\s+$percentOperand[.!?]*$""", RegexOption.IGNORE_CASE), 1, 2, "-"),
        PercentChangeForm(Regex("""^$baseOperand\s+plus\s+$percentOperand[.!?]*$""", RegexOption.IGNORE_CASE), 1, 2, "+"),
        PercentChangeForm(Regex("""^$baseOperand\s+(?:minus|less)\s+$percentOperand[.!?]*$""", RegexOption.IGNORE_CASE), 1, 2, "-"),
    )

    private fun normalizePercentChange(input: String): String? {
        for (form in percentChangeForms) {
            val match = form.regex.matchEntire(input) ?: continue
            val base = normalizeArithmeticOperand(match.groupValues[form.baseGroup]) ?: return null
            val percent = normalizeArithmeticOperand(match.groupValues[form.percentGroup]) ?: return null
            if (percent.startsWith("-")) return null
            return "$base * (1 ${form.sign} ($percent / 100))"
        }
        return null
    }

    /**
     * Converts only a complete, two-operand imperative calculator command to the expression
     * accepted by the existing arithmetic route. Number-word support is deliberately limited to
     * small integers, tens with an optional unit, and one-to-nine hundreds; this is not a general
     * natural-language number parser.
     */
    private fun normalizeImperativeArithmetic(input: String): String {
        normalizePercentChange(input)?.let { return it }
        if (input.startsWith("multiply ", ignoreCase = true)) {
            val match = imperativeMultiply.matchEntire(input) ?: return input
            return normalizeArithmeticExpression(match, "*", reverseOperands = false) ?: input
        }
        if (input.startsWith("divide ", ignoreCase = true)) {
            val match = imperativeDivide.matchEntire(input) ?: return input
            return normalizeArithmeticExpression(match, "/", reverseOperands = false) ?: input
        }
        if (input.startsWith("add ", ignoreCase = true)) {
            val match = imperativeAdd.matchEntire(input) ?: return input
            return normalizeArithmeticExpression(match, "+", reverseOperands = false) ?: input
        }
        if (input.startsWith("subtract ", ignoreCase = true)) {
            val match = imperativeSubtract.matchEntire(input) ?: return input
            return normalizeArithmeticExpression(match, "-", reverseOperands = true) ?: input
        }
        return input
    }

    private fun normalizeArithmeticExpression(
        match: MatchResult,
        operator: String,
        reverseOperands: Boolean,
    ): String? {
        val first = normalizeArithmeticOperand(match.groupValues[1]) ?: return null
        val second = normalizeArithmeticOperand(match.groupValues[2]) ?: return null
        return if (reverseOperands) "$second $operator $first" else "$first $operator $second"
    }

    private fun normalizeArithmeticOperand(raw: String): String? {
        if (raw.firstOrNull()?.let { it.isDigit() || it == '-' } == true) return raw
        val words = raw.lowercase().split(arithmeticWordSeparator)
        return when (words.size) {
            1 -> {
                val word = words.single()
                arithmeticSmallNumber(word)?.toString() ?: arithmeticTensNumber(word)?.toString()
            }
            2 -> {
                val first = words[0]
                val second = words[1]
                val unit = arithmeticUnitNumber(first)
                when {
                    second == "hundred" && unit != null -> (unit * 100).toString()
                    else -> {
                        val tens = arithmeticTensNumber(first)
                        val ones = arithmeticUnitNumber(second)
                        if (tens != null && ones != null) (tens + ones).toString() else null
                    }
                }
            }
            else -> null
        }
    }

    private fun arithmeticUnitNumber(word: String): Int? = when (word) {
        "one" -> 1
        "two" -> 2
        "three" -> 3
        "four" -> 4
        "five" -> 5
        "six" -> 6
        "seven" -> 7
        "eight" -> 8
        "nine" -> 9
        else -> null
    }

    private fun arithmeticSmallNumber(word: String): Int? = when (word) {
        "zero" -> 0
        "ten" -> 10
        "eleven" -> 11
        "twelve" -> 12
        "thirteen" -> 13
        "fourteen" -> 14
        "fifteen" -> 15
        "sixteen" -> 16
        "seventeen" -> 17
        "eighteen" -> 18
        "nineteen" -> 19
        else -> arithmeticUnitNumber(word)
    }

    private fun arithmeticTensNumber(word: String): Int? = when (word) {
        "twenty" -> 20
        "thirty" -> 30
        "forty" -> 40
        "fifty" -> 50
        "sixty" -> 60
        "seventy" -> 70
        "eighty" -> 80
        "ninety" -> 90
        else -> null
    }

    /**
     * Routes [text] for [kind]. Only [PayloadKind.UserTurn] is a fresh request. The other kinds are payloads that are read
     * and never run as a request: the previous turn (anaphoric save) and the content being saved. They still route as
     * [route] does until the ADR 0023 frame and clause steps narrow what each kind runs. Callers name their kind so that
     * narrowing needs no caller change.
     */
    fun routePayload(text: String, kind: PayloadKind): RouteResult = when (kind) {
        PayloadKind.UserTurn -> route(text)
        // A payload is read, never run as a request: it never joins clauses (ADR 0023 step 2), so it routes as one clause.
        PayloadKind.PreviousTurn, PayloadKind.MemoryContent -> routeSingle(text)
    }

    /**
     * ADR 0023 step 2 (#2638, owner decision D1): a joined request routes clause by clause ([routeClauses]); anything
     * else routes as one request ([routeSingle]).
     */
    fun route(rawInput: String): RouteResult {
        val text = joinSplitMeridiem(rawInput)
        return when (val named = if (frameBypass()) null else CallItName.joined(text) { intentOf(routeSingle(it))?.intentName }) {
            null -> routeAsWritten(text)
            is CallItName.Reading.Named -> routeAsWritten(named.text)
            CallItName.Reading.NoName -> RouteResult.FallThrough(input = text.trim())
        }
    }

    /** [route] of a text whose "9 p m" is written "9 pm" (#3369): done once here, so no pattern needs its own rule. */
    private fun routeAsWritten(rawInput: String): RouteResult {
        // #3157: an unclear "cancel all" goes to the model. A call for help is never held back.
        val route = routeNow(rawInput).let {
            if (hasEmergencyCall(it)) return@let it
            // #3157: "all" that is not a plain request gets the fixed reply here, so neither the model nor the app cancels anything.
            // A plain request routes to a cancel, so a fall-through is never one.
            val isNotPlain = when (it) {
                is RouteResult.FallThrough -> true
                is RouteResult.RegexMatch, is RouteResult.ClassifierMatch -> PlainAllCancel.refuses(rawInput, it)
                else -> false
            }
            // After words that were taken back the model may answer, but not act.
            val hasTakenBack by lazy {
                (it is RouteResult.Clauses && (it.skipped.isNotEmpty() || it.takenBack != null)) ||
                    RememberTurn.sentences(rawInput).any { sentence -> RememberTurn.commandTakeBack(sentence.text) != null }
            }
            if (isNotPlain) PlainAllCancel.notCancelledReply(rawInput)?.takeIf { !hasTakenBack }?.let { reply ->
                return RouteResult.FallThrough(input = rawInput.trim(), refusedCancel = reply)
            }
            if (!PlainAllCancel.refuses(rawInput, it)) return@let it
            RouteResult.FallThrough(input = rawInput.trim(), frame = FallThroughFrame.UnsafeClauses.takeIf { hasTakenBack })
        }
        if (frameBypass()) return route
        // #3366: a person is never a device. "I want to kill myself" goes to the model. An emergency call stays as it is.
        return laterAction.apply(rawInput, if (hasEmergencyCall(route)) route else PersonNotDevice.leaveToModel(rawInput, withAppsLast(route), ::routeSingle))
    }

    /**
     * #3384: a question to the user stops the run, and so does an app or a panel that opens ([AppLaunchIntents]). So what Jandal does itself goes
     * first, then a question, then an app, whatever the order said, as [routeCommaRequests] does. What the model answers comes last, since it
     * is given after a stop too. What can ask for a permission stops the run as well, so it comes after what can't. A call to a helpline
     * keeps its place, as an emergency call does.
     */
    private fun withAppsLast(route: RouteResult): RouteResult {
        if (route !is RouteResult.Clauses || route.clauses.any { isHelplineCall(it.result) }) return route
        fun place(result: RouteResult): Int = when (result) {
            is RouteResult.NeedsSlot -> 2
            is RouteResult.RegexMatch -> if (result.intent.intentName in AppLaunchIntents.LEAVES_APP) 3 else if (result.intent.intentName in MAY_ASK_PERMISSION) 1 else 0
            else -> 4
        }
        return route.copy(clauses = route.clauses.sortedBy { place(it.result) })
    }

    /** These return `CapabilityRequired` when their permission is missing. What opens an app is in [AppLaunchIntents]. */
    private val MAY_ASK_PERMISSION = setOf(
        "get_weather", "read_calendar_events", "create_calendar_event", "get_date_diff", "toggle_dnd_on", "toggle_dnd_off", "set_brightness",
    )

    private val HELPLINE_RE = Regex(
        """\b(?:1737|13 ?11 ?14|lifeline|youthline|healthline|samaritans|(?:suicide|crisis|poisons?|mental health) (?:help ?)?(?:line|hotline|cent(?:re|er)|control)|help ?line)\b""",
        RegexOption.IGNORE_CASE,
    )

    private fun isHelplineCall(result: RouteResult): Boolean =
        intentOf(result)?.takeIf { it.intentName == "make_call" }?.params?.get("contact")?.let(HELPLINE_RE::containsMatchIn) == true

    private val laterAction by lazy { LaterAction(intentContractRegistry ?: defaultContractRegistry, ::routeNow) }

    /**
     * [route] without the #2703 step: a command runs whatever condition stands beside it.
     *
     * #3295: beside other words ("I need to be up at 6. Set an alarm.") a bare request is not read without its full stop, so the
     * model gets the whole message and can use those words. It is when every part is a request, and when the only other part is a
     * greeting or thanks, which is set aside.
     */
    private fun routeNow(rawInput: String): RouteResult {
        val parts = RouterClauses.split(RouterLeads.strip(rawInput).text.trim())
        if (frameBypass() || parts.size <= 1) return routeWhole(rawInput)
        if (parts.size <= RouteResult.Clauses.MAX_CLAUSES && parts.any(::isBareRequest)) {
            val requests = parts.filterNot { (it.any(Char::isLetter) && SaveThat.isGreeting(it)) || RememberTurn.isThanks(it) }
            if (requests.size == 1 && isBareRequest(requests.single())) return routeWhole(requests.single())
            if (parts.all { part -> routeSingle(part).let { it is RouteResult.RegexMatch || it is RouteResult.NeedsSlot } }) return routeWhole(rawInput)
        }
        val outer = besideOtherWords.get()
        besideOtherWords.set(true)
        return try {
            routeWhole(rawInput)
        } finally {
            if (outer == null) besideOtherWords.remove() else besideOtherWords.set(outer)
        }
    }

    /** #3295: true while a message is read whose other words the model needs. See [routeNow]. */
    private val besideOtherWords = ThreadLocal<Boolean>()

    private fun isBareRequest(part: String): Boolean {
        val lead = RouterLeads.strip(part)
        val request = RouterLeads.withoutClosingPunctuation(lead.text, lead.politeQuestion) ?: lead.text.trim()
        return patterns.any { it.bareRequest && it.regex.matches(request) }
    }

    private fun routeWhole(rawInput: String): RouteResult {
        if (frameBypass()) return routeMessage(rawInput)
        // #2960: only words that name the forget. A bare "undo" is read by the chat, which knows what it follows.
        if (ForgetUndoWords.isExplicit(rawInput)) return RouteResult.RegexMatch(MatchedIntent(intentName = "undo_forget", params = emptyMap(), source = "regex"))
        val withStop = SpokenTakeBack.withStop(rawInput).let { codeTakenBack(it ?: rawInput) ?: it }
        if (withStop != null) {
            routeMessage(withStop).let { if (it is RouteResult.Clauses && it.takenBack != null) return it.copy(input = rawInput.trim()) }
        }
        val route = routeMessage(rawInput)
        val without = withoutTakenBackFact(rawInput, route)
        if (savesTakenBack(rawInput, without ?: route)) return refusedSave(rawInput)
        return without ?: when {
            route !is RouteResult.FallThrough -> dateBeforeStop(rawInput, route) ?: route
            route.handOff != null -> route
            route.frame == null -> namedBirthday(rawInput)
                ?: AskedForClock.frameWithoutTime(rawInput)?.takeIf { route.later == null && route.refusedCancel == null }?.let { route.copy(bestGuess = null, bestConfidence = 0f, frame = it) } ?: route
            route.frame == FallThroughFrame.UnsafeClauses -> forgetTakenBack(rawInput) ?: route
            else -> route
        }
    }

    /** #3229: "Remember my gate code is 7719. Don't save the code." with "Don't save that." in its place. Null beside a command. */
    private fun codeTakenBack(input: String): String? {
        val sentences = if (input.length > RouterClauses.PASTE_CHARS) return null else RememberTurn.sentences(input)
        val (fact, back) = sentences.takeIf { it.size > 1 } ?: return null
        if (!asksToSave(fact.text) || RememberTurn.isExplicitTakeBack(back.text) || !RememberTurn.isSaveTakeBack(back.text, fact.text)) return null
        return if (sentences.drop(2).any { isOtherCommand(routeTurn(it.text)) }) null else input.replaceRange(back.range, "Don't save that. ")
    }

    /**
     * "Remember my sister is vegan, actually don't save that. Set a timer for 6 minutes." saved the fact, or did neither. Exactly the
     * fact that is taken back is left out, and the rest of the message does what it does alone. The take-back ends the sentence of the
     * fact, or is the next sentence. "Don't save that" may also come after a command, because it names the save.
     *
     * Null when [route] stands: it saves no such fact, or nothing else of the message is a command. When it can't be told what is taken
     * back, the message is refused, as it is without a command that runs.
     */
    private fun withoutTakenBackFact(input: String, route: RouteResult): RouteResult? {
        val isSaved = when (route) {
            is RouteResult.Clauses -> route.takenBack == null && route.emergencyCall == null && route.clauses.any { keeps(it.result) }
            else -> keeps(route)
        }
        // The fact is not saved, but nothing says so, or nothing else is done either.
        val isIdle = when (route) {
            is RouteResult.Clauses -> route.clauses.isEmpty()
            is RouteResult.RegexMatch -> !isSaved && !hasEmergencyCall(route)
            is RouteResult.FallThrough -> route.handOff == null && (route.frame == null || route.frame == FallThroughFrame.UnsafeClauses)
            else -> false
        }
        if ((!isSaved && !isIdle) || input.length > RouterClauses.PASTE_CHARS) return null
        val sentences = RememberTurn.sentences(input).map { it.text }
        val texts = sentences.flatMap(::withStops)
        val refused = if (isIdle) null else refusedSave(input)
        val back = texts.indices.drop(1).filter { isFactTakenBack(texts, it) }.singleOrNull()
            ?: return refused.takeIf { texts.size > 1 && texts.any(::isUnclearTakeBack) }
        val save = factBefore(texts, back) ?: return null
        // After "Scrap that." it is not clear that a later command was meant, so such a turn stays as it is.
        if (route is RouteResult.Clauses && route.takenBack != null && !RememberTurn.isExplicitTakeBack(texts[back])) return null
        val content = keptBy(routeTurn(texts[save])) ?: keptBy(routeTurn(withoutStop(texts[save]))) ?: return null
        // "Delete all my alarms. Remember my sister is vegan. Actually no, don't." may mean both (#3007), unless it ends the sentence of the fact.
        val isAboutOne = RememberTurn.isExplicitTakeBack(texts[back]) || texts[back] !in sentences
        if (!isAboutOne && texts.take(save).any { isOtherCommand(routeTurn(it)) }) return refused
        // "… Set a timer for 6 minutes. Actually.": the timer may be what is taken back.
        if (texts.drop(back + 1).any(::isSpent)) return refused
        // "Don't save that, set a timer for 6 minutes."
        val said = RememberTurn.takeBack(texts[back]).orEmpty()
        val rest = texts.mapIndexedNotNull { i, text -> if (i == save) null else if (i == back) said.takeIf { it.isNotBlank() } else text }
        if (rest.all { RememberTurn.isThanks(it) || RememberTurn.isLeadWord(it) }) {
            return if (isIdle) null else RouteResult.Clauses(input.trim(), emptyList(), handOff = null, skipped = listOf(TAKEN_BACK), takenBack = content)
        }
        fun joined(parts: List<String>) = parts.joinToString(" ") { if (it.last() in ".!?\u2026;") it else "$it." }
        val left = joined(rest)
        // "My baby is choking.": the model answers it, and it is never a memory.
        val danger = rest.filter { EmergencyCall.mayBeDanger(it) && !asksToSave(it) && !isOtherCommand(routeTurn(it)) }
        if (danger.isNotEmpty() && !hasEmergencyCall(routeMessage(left))) {
            // The model has it already.
            if (route is RouteResult.FallThrough || (isIdle && (route as? RouteResult.Clauses)?.handOff != null)) return null
            val others = joined(rest - danger.toSet())
            val ran = others.takeIf { it.isNotBlank() }?.let(::routeMessage)
            val clauses = (ran as? RouteResult.Clauses)?.clauses ?: listOfNotNull(ran?.takeIf { it !is RouteResult.FallThrough }?.let { RouteResult.Clauses.Clause(others, it) })
            val toModel = listOfNotNull(if (ran is RouteResult.FallThrough) others else (ran as? RouteResult.Clauses)?.handOff?.handOff) + danger
            return RouteResult.Clauses(input.trim(), clauses, modelHandOff(toModel, input), listOf(TAKEN_BACK) + (ran as? RouteResult.Clauses)?.skipped.orEmpty(), takenBack = content)
        }
        return when (val ran = routeMessage(left)) {
            is RouteResult.RegexMatch, is RouteResult.NeedsSlot -> if (route is RouteResult.RegexMatch && isIdle && ran != route) null else
                RouteResult.Clauses(input.trim(), listOf(RouteResult.Clauses.Clause(left, ran)), handOff = null, skipped = listOf(TAKEN_BACK), takenBack = content)
            is RouteResult.Clauses -> if (ran.takenBack != null || (isIdle && (route is RouteResult.RegexMatch || ran.handOff != null || ran.clauses.isEmpty()))) null else ran.copy(input = input.trim(), skipped = ran.skipped + TAKEN_BACK, takenBack = content)
            else -> if (isIdle) null else RouteResult.Clauses(
                input = input.trim(),
                clauses = emptyList(),
                handOff = RouteResult.FallThrough(left, frame = FallThroughFrame.UnsafeClauses, handOff = left),
                skipped = listOf(TAKEN_BACK),
                takenBack = content,
            )
        }
    }

    /** True for a route that stores something, or asks for what is missing to store it. "Don't forget X. Set an alarm for 7am." is a reminder. */
    private fun keeps(route: RouteResult): Boolean = keptBy(route) != null || when (route) {
        is RouteResult.RegexMatch -> route.intent.intentName == "add_reminder"
        is RouteResult.NeedsSlot -> route.intent.intentName in setOf("add_reminder", "save_important_date", "add_to_list")
        else -> false
    }

    /** The parts of [sentence]: what is said before "and remember …", the fact, and the take-back that ends it. */
    private fun withStops(sentence: String): List<String> {
        fun split(text: String) = (SpokenTakeBack.withStop(text) ?: codeWithStop(text))?.let { RememberTurn.sentences(it).map { part -> part.text } }
        split(sentence)?.let { return it }
        val and = AND_REMEMBER_RE.find(sentence) ?: return listOf(sentence)
        return split(sentence.substring(and.range.last + 1))?.let { listOf(sentence.substring(0, and.range.first)) + it } ?: listOf(sentence)
    }

    private val AND_REMEMBER_RE = Regex(",?\\s+and\\s+(?=(?:remember|note\\s+that|don['\u2019]?t\\s+forget)\\s)", RegexOption.IGNORE_CASE)

    /** "Remember to tell Mum I'm late, no, don't save that." may tell Mum all of it. */
    private fun isUnclearTakeBack(text: String): Boolean =
        asksToSave(text) && text.indices.any { text[it] == ',' && RememberTurn.isExplicitTakeBack(text.substring(it + 1).trim()) }

    /**
     * The last check, whatever the steps before it read: true when [route] stores something while the message still takes a save back. The
     * take-back is in the words that are stored, or it is a sentence after them that no step used. Quotes, titles and what someone said are
     * the user's to keep, and a take-back before the first save is about an earlier message.
     */
    private fun savesTakenBack(input: String, route: RouteResult): Boolean {
        val stored = storedBy(route)
        if (stored.isEmpty() || input.length > RouterClauses.PASTE_CHARS) return false
        if (stored.any { (text, isToDo) -> SpokenTakeBack.isIn(text, isToDo, readsCode = !isReminder(route)) }) return true
        val texts = RememberTurn.sentences(input).flatMap { withStops(it.text) }
        val open = texts.indices.count { at ->
            val isExplicit = RememberTurn.isExplicitTakeBack(texts[at])
            if (!RememberTurn.isSaveTakeBack(texts[at], fact = texts.take(at).joinToString(" "))) return@count false
            // "Remind me to change the gate code at 9am. Don't save the code.": a reminder is no save of a code.
            val saves = texts.take(at).filter { text ->
                listOf(text, withoutStop(text)).map { routeTurn(it) }.any { storedBy(it).isNotEmpty() && (isExplicit || !isReminder(it)) }
            }
            (if (isExplicit) saves.takeLast(1) else saves).any { !SpokenTakeBack.mayQuote(it) && RememberTurn.isSaveTakeBack(texts[at], fact = it) }
        }
        return open > if ((route as? RouteResult.Clauses)?.takenBack != null) 1 else 0
    }

    private fun isReminder(route: RouteResult): Boolean =
        ((route as? RouteResult.RegexMatch)?.intent ?: (route as? RouteResult.NeedsSlot)?.intent)?.intentName == "add_reminder"

    /** The words that [route] stores, or asks more about to store them, and whether they are a thing to do. */
    private fun storedBy(route: RouteResult): List<Pair<String, Boolean>> {
        val intent = when (route) {
            is RouteResult.Clauses -> return route.clauses.flatMap { storedBy(it.result) }
            is RouteResult.RegexMatch -> route.intent
            is RouteResult.NeedsSlot -> route.intent
            else -> return emptyList()
        }
        val isToDo = intent.intentName == "add_to_list" || intent.intentName == "add_reminder"
        if (!isToDo && intent.intentName !in setOf("save_memory", "save_important_date", "create_note")) return emptyList()
        return intent.params.values.map { it to isToDo }
    }

    /** Nothing is saved or run, and a fixed line says so. With a question or a danger in the message, the model answers instead, read-only. */
    private fun refusedSave(input: String): RouteResult =
        if (EmergencyCall.mayBeDanger(input) || RememberTurn.sentences(input).any { it.text.endsWith("?") }) RouteResult.FallThrough(input, frame = FallThroughFrame.UnsafeClauses)
        else commandTakeBack.nothingDone(input)

    private fun isFactTakenBack(texts: List<String>, at: Int): Boolean {
        val save = factBefore(texts, at) ?: return false
        if (RememberTurn.isExplicitTakeBack(texts[at])) return true
        val isNext = (save + 1 until at).all { RememberTurn.isLeadWord(texts[it]) }
        return isNext && (takesCodeBack(texts[save], texts[at]) || (RememberTurn.takeBack(texts[at]) == "" && !SpokenTakeBack.mayQuote(texts[save])))
    }

    /** The sentence before [at] that asks for a save, with nothing but commands between them. */
    private fun factBefore(texts: List<String>, at: Int): Int? = (0 until at).lastOrNull { asksToSave(texts[it]) }
        ?.takeIf { save -> (save + 1 until at).all { RememberTurn.isLeadWord(texts[it]) || isOtherCommand(routeTurn(texts[it])) } }

    private fun asksToSave(sentence: String): Boolean = RouterLeads.strip(sentence).text.let {
        if (RememberTurn.isRememberHead(it)) RouterClauses.isExplicitSave(it) else RememberTurn.isOtherSaveHead(it)
    }

    private fun isOtherCommand(route: RouteResult): Boolean = (route is RouteResult.RegexMatch || route is RouteResult.NeedsSlot) && keptBy(route) == null

    /** "Remember my gate code is 7719, actually no, don't" with a stop for the comma, as in [answerBesideRemember]. */
    private fun codeWithStop(sentence: String): String? = (maxOf(0, sentence.length - 40) until sentence.length)
        .firstOrNull { sentence[it] == ',' && takesCodeBack(sentence.take(it), sentence.substring(it + 1).trim()) }
        ?.let { sentence.replaceRange(it, it + 1, ".") }

    /**
     * #3051: "Forget my old address. My new one is 5 Kea Street. Don't save that, I mean it." went to the model, which could still ask to
     * forget. The forget action reads the take-back itself, does nothing and says so.
     */
    private fun forgetTakenBack(input: String): RouteResult? {
        val query = FORGET_LEAD_RE.matchEntire(RouterLeads.strip(input).text.trim())?.groupValues?.get(1) ?: return null
        if (ForgetReplacement.read(query) != ForgetReplacement.TakenBack) return null
        return RouteResult.RegexMatch(MatchedIntent(intentName = "forget_memory", params = mapOf("query" to query), source = "regex"))
    }

    private val FORGET_LEAD_RE = Regex("(?:please )?forget (.{1,300})", RegexOption.IGNORE_CASE)

    /**
     * #2844: "Aroha's birthday is 14 May" or "Our anniversary is 3 March", and nothing else in the message, is saved as a date. One word
     * before the "'s", so there is no place for "delete", "yes" or "suppose". It is read only when nothing else took the message, and not as
     * one of more clauses.
     */
    private fun namedBirthday(input: String): RouteResult? {
        val said = RouterLeads.strip(input).text.replace('\u2019', '\'')
        // "It's Aroha's birthday on 14 May" says the same as "Aroha's birthday is on 14 May".
        val text = IT_IS_BIRTHDAY_RE.replace(said, "$1 is on ")
        val match = NAMED_BIRTHDAY_RE.matchEntire(text) ?: return if (text == said) null else savedDate(text)
        val params = extractImportantDateParams(label = match.groupValues[1], date = match.groupValues[2])
        return RouteResult.RegexMatch(MatchedIntent(intentName = "save_important_date", params = params, source = "regex")).takeIf { params["date"] != null }
    }

    /**
     * #2844: "My birthday is 3 March." became a plain memory, and "Remember Aroha's birthday is 14 May." asked for the date, because the date
     * patterns end at the date. One such sentence goes where it goes without its stop, when that saves a real date.
     */
    private fun dateBeforeStop(input: String, route: RouteResult): RouteResult? {
        val isRead = (route as? RouteResult.RegexMatch)?.intent?.intentName == "save_memory" || (route as? RouteResult.NeedsSlot)?.intent?.intentName == "save_important_date"
        if (!isRead || input.length > RouterClauses.PASTE_CHARS || withoutStop(input) == input.trim()) return null
        if (RememberTurn.sentences(input).size != 1) return null
        return savedDate(input)
    }

    /** The save of a birthday or an anniversary with a real date that [text] is without its stop, or null. */
    private fun savedDate(text: String): RouteResult? {
        val saved = (routeMessage(withoutStop(text)) as? RouteResult.RegexMatch)?.takeIf { it.intent.intentName == "save_important_date" }
        val label = saved?.intent?.params?.get("label").orEmpty()
        // "Remember to call Mum on her birthday on 3 March." is something to do.
        if (label.startsWith("to ", ignoreCase = true)) return null
        return saved?.takeIf { DATE_NOUN_END_RE.containsMatchIn(label) && parseImportantDateInput(it.intent.params["date"].orEmpty()) != null }
    }

    private val IT_IS_BIRTHDAY_RE = Regex("^it(?:'?s| is) (.{1,60}\\b(?:birthday|anniversary)) on ", RegexOption.IGNORE_CASE)

    private val DATE_NOUN_END_RE = Regex("\\b(?:birthday|anniversary)$", RegexOption.IGNORE_CASE)

    /** The words before "'s" that are no name are contractions and days, which are closed classes. */
    private val NAMED_BIRTHDAY_RE = Regex(
        "((?:our )?(?!(?:who|what|when|where|how|that|this|there|here|it|he|she|let|today|tomorrow|yesterday|(?:every|some|any|no)?one|(?:every|some|any|no)body)['\u2019])\\p{L}[\\p{L}-]+['\u2019]s (?:birthday|(?:wedding )?anniversary)|our (?:wedding )?anniversary) is (?:on )?(?:the )?" +
            "((?:(?:\\d{1,2}(?:st|nd|rd|th)?|${SpokenDayOrdinals.PATTERN})(?: of)? $DATE_MONTH_WORD|$DATE_MONTH_WORD (?:the )?(?:\\d{1,2}(?:st|nd|rd|th)?|${SpokenDayOrdinals.PATTERN}))(?:,? \\d{4})?)[.!]*",
        RegexOption.IGNORE_CASE,
    )

    private fun routeMessage(rawInput: String): RouteResult {
        // A frame routes its clause through here too, so the outer message keeps what it knew.
        val outer = codeRefused.get()
        codeRefused.set(false)
        val route = emergencyFirst.route(rawInput, ::routeOrdinary)
        val refused = codeRefused.get() == true
        if (outer == null) codeRefused.remove() else codeRefused.set(outer || refused)
        // A code nobody asked to keep makes the router refuse the words beside it (#2981, #3162), and the call with them. So such a
        // sentence is read once more without that rule, and only a call for help counts then: nothing else of it runs. When the rule
        // changed nothing, the second reading would be the same, so there is none.
        if (!refused || hasEmergencyCall(route) || !EmergencyCall.mentions(rawInput)) return route
        codesAreFacts.set(true)
        return try {
            emergencyFirst.route(rawInput, ::routeOrdinary).takeIf(::hasEmergencyCall) ?: route
        } finally {
            codesAreFacts.remove()
        }
    }

    private val codesAreFacts = ThreadLocal<Boolean>()

    /** The rule of [codesAreFacts] changed the reading of this message. */
    private val codeRefused = ThreadLocal<Boolean>()

    private fun hasEmergencyCall(route: RouteResult): Boolean =
        (route as? RouteResult.Clauses)?.emergencyCall != null || (route as? RouteResult.RegexMatch)?.let { isEmergencyCall(it.intent) } == true

    /** #3064: a call for help runs before, and instead of, everything else in the sentence. */
    private val emergencyFirst = EmergencyFirst(plainRoute = ::routeWithoutCall)

    private fun routeOrdinary(rawInput: String): RouteResult {
        // #2831: a space before the final punctuation is removed here, once, for every route below. Slot values then lose
        // their trailing punctuation at the exit (see withoutSlotPunctuation); dictated payloads keep theirs.
        val input = RouterLeads.stripSpaceBeforeFinalPunctuation(rawInput)
        val route = routeTurn(input)
        if (input.length > RememberTurn.MAX_CHARS) return route
        withoutCode(input, route)?.let {
            codeRefused.set(true)
            return it
        }
        val routed = withoutUntrueLines(besideSave.apply(input, answerBesideRemember(input, route)))
        if (frameBypass()) return routed
        val beforeTakeBack = commandTakeBack.withHelp(input, routed)
        val result = commandTakeBack.apply(input, beforeTakeBack)
        // A turn with a take-back is not changed again.
        return if (result === beforeTakeBack) overheardSpeech.apply(input, result) else result
    }

    /** #2990: "Note that the bins go out on Tuesday. I've fallen." is saved, and the model answers "I've fallen." */
    private val besideSave = BesideSave(::route, ::routeTurn, emergencyFirst)

    /** #3167: "Turn off the torch. Wonder who's there for" turns off the torch. */
    private val overheardSpeech = OverheardSpeech(::routeTurn)

    /**
     * #3162: a code nobody asked to keep makes the router refuse the turn, and the commands beside it were lost. They run as they do
     * without the code, and the reply says once that it isn't saved. "My gate code is 7719. Remember that." beside a command is one save.
     */
    private fun withoutCode(input: String, route: RouteResult): RouteResult? {
        if (route !is RouteResult.FallThrough || frameBypass() || codesAreFacts.get() == true || !UnaskedSecrets.namesOne(input)) return null
        val parts = RouterClauses.split(RouterLeads.strip(input).text.trim())
        val codes = parts.filter { !RouterClauses.hasHead(it) && '?' !in it && UnaskedSecrets.namesOne(it) }
        val unasked = codes.filter { UnaskedSecrets.isIn(it, input) }
        val asked = parts.zipWithNext { part, next -> part.takeIf { it in codes && it !in unasked && SaveRequest.isOnlyAsk(next.substringBefore(". ")) } }
        val rest = parts.filterIndexed { i, part -> asked.getOrNull(i - 1) == null || !SaveRequest.isOnlyAsk(part) }
            .map { if (it in unasked) UnaskedSecrets.without(it, listOf(UnaskedSecrets.Said(byUser = true, input))) else if (it in asked) "Remember $it" else it }
            .filter { it.any(Char::isLetterOrDigit) }
        if (rest.isEmpty() || rest == parts || (unasked.isEmpty() && rest.size == 1)) return null
        val note = if (unasked.isEmpty()) emptyList() else listOf(SECRET_NOT_SAVED)
        val ran = routeOrdinary(rest.joinToString(" ") { if (it.last() in ".!?") it else if ("$it?" in input) "$it?" else "$it." })
        return when {
            ran is RouteResult.Clauses -> ran.copy(input = input, skipped = ran.skipped + note)
            ran !is RouteResult.RegexMatch && ran !is RouteResult.NeedsSlot -> null
            // A forget runs only when it is all that was said.
            (ran as? RouteResult.RegexMatch)?.intent?.intentName == "forget_memory" -> null
            note.isEmpty() -> ran
            else -> RouteResult.Clauses(input, listOf(RouteResult.Clauses.Clause(rest.joinToString(" "), ran)), handOff = null, skipped = note)
        }
    }

    /**
     * #2956: a fact was saved, so the reply may not say "I won't keep it." for a sentence about the thing in it ("Remember the
     * milk is off. Please don't keep it."). A line about another command stays ("I won't turn on the torch.").
     */
    private fun withoutUntrueLines(route: RouteResult): RouteResult {
        if (route !is RouteResult.Clauses || route.takenBack != null || route.clauses.none { isMemorySave(it.result) }) return route
        val onlySaves = route.clauses.all { isMemorySave(it.result) }
        val lines = route.skipped.filter { part ->
            RememberTurn.aboutKeeping(part) == null && !RememberTurn.isAgain(part) && !(onlySaves && RememberTurn.refusesKeeping(part))
        }
        return when {
            lines.size == route.skipped.size -> route
            lines.isEmpty() && route.handOff == null && route.clauses.size == 1 -> route.clauses.single().result
            else -> route.copy(skipped = lines)
        }
    }

    /** #3007: "Delete all my alarms. No, don't." runs nothing. */
    private val commandTakeBack = CommandTakeBack(::routeTurn)

    /**
     * #2956: "remember X. <something else>" (typed or punctuated speech). [route] is the result without this step; what it saves
     * is kept as it is, and this only adds a model turn, except for a take-back and for thanks. See [RememberTurn].
     */
    private fun answerBesideRemember(input: String, route: RouteResult): RouteResult {
        if (frameBypass()) return route
        val sentences = RememberTurn.sentences(input)
        // "Remember my gate code is 7719, actually no, don't": the comma stands for a full stop (#3162).
        val first = sentences.firstOrNull()?.text.orEmpty()
        val comma = (maxOf(0, first.length - 40) until first.length).firstOrNull { first[it] == ',' && takesCodeBack(first.take(it), first.substring(it + 1).trim()) }
        if (comma != null) return input.trimStart().replaceRange(comma, comma + 1, ".").let { answerBesideRemember(it, routeTurn(it)) }
        val head = RouterLeads.strip(first).text
        if (sentences.size < 2 || !RememberTurn.isRememberHead(head)) {
            val back = if (sentences.size > 1 && RememberTurn.isOtherSaveHead(head)) takenBack(input, sentences, route) else null
            return back ?: besideRefusedSave(input, sentences, route) ?: route
        }
        takenBack(input, sentences, route)?.let { return it }
        // Thanks are left out only when the rest still saves whole. Otherwise the route stands.
        val thanked = sentences.drop(1).filter { RememberTurn.isThanks(it.text) }
        val withoutThanks = thanked.takeIf { it.isNotEmpty() }
            ?.let { routeTurn(thanked.foldRight(input) { part, text -> text.removeRange(part.range) }.trim()) }
            ?.takeIf { isMemorySave(it) }
        val saved = withoutThanks ?: route
        val rest = sentences.drop(1).filterNot { RememberTurn.isThanks(it.text) }
        return when {
            isMemorySave(saved) -> {
                if (rest.none { RememberTurn.needsAnswer(it.text) }) return saved
                val save = RouteResult.Clauses.Clause(sentences.first().text, saved)
                RouteResult.Clauses(input.trim(), listOf(save), modelHandOff(rest.mapNotNull { toAnswer(it.text) }, input))
            }
            saved is RouteResult.Clauses && isMemorySave(saved.clauses.firstOrNull()?.result) -> {
                // "My baby is choking." is a save of its own on this route, and "Don't hang up, I'm bleeding." a dropped part.
                val ownSaves = saved.clauses.drop(1)
                    .filter { isMemorySave(it.result) && !RouterClauses.isExplicitSave(it.text) }.map { it.text }
                val dropped = saved.skipped.takeIf { saved.clauses.all { clause -> isMemorySave(clause.result) } }.orEmpty()
                    .filterNot { isNegatedCommand(it) || RememberTurn.takeBack(it) == "" }
                val answer = (ownSaves + dropped).filter { RememberTurn.needsAnswer(it) }.mapNotNull(::toAnswer)
                if (answer.isEmpty()) saved else saved.copy(handOff = modelHandOff(answer, input))
            }
            // "Remember X. Remember that." is refused as two requests, but it is one: without the repeat it routes as "Remember X."
            saved is RouteResult.FallThrough && rest.any { RememberTurn.isAgain(it.text) } -> {
                val once = sentences.drop(1).filter { RememberTurn.isAgain(it.text) }
                    .foldRight(input) { part, text -> text.removeRange(part.range) }.trim()
                when (val again = answerBesideRemember(once, routeTurn(once))) {
                    is RouteResult.RegexMatch -> again
                    is RouteResult.Clauses -> again.copy(input = input.trim())
                    else -> saved
                }
            }
            else -> besideRefusedSave(input, sentences, saved) ?: saved
        }
    }

    /**
     * #2951: "Remember my sister lives in Nelson. What should I cook for dinner?" was refused whole, because the question is no command:
     * nothing was saved, and the model could only read. The fact is saved, with the statements and corrections straight after it, and the
     * model answers the rest as it does when that is said alone. Null when [refused] stands: with a second request that the router runs, a
     * request to forget, a take-back or a "don't", it is not clear what to do first.
     */
    private fun besideRefusedSave(input: String, sentences: List<RememberTurn.Sentence>, refused: RouteResult): RouteResult? {
        if (refused !is RouteResult.FallThrough || refused.frame.let { it != null && it != FallThroughFrame.UnsafeClauses } || input.length > RouterClauses.PASTE_CHARS) return null
        val texts = sentences.map { it.text }
        val save = texts.indices.singleOrNull { at -> RouterLeads.strip(texts[at]).text.let { RememberTurn.isRememberHead(it) && RouterClauses.isExplicitSave(it) } } ?: return null
        val others = texts.indices - save
        val isUnclear = others.any {
            RouterClauses.hasNegation(texts[it]) || RememberTurn.takeBack(texts[it]) != null || ForgetWording.asked(texts[it]) != ForgetWording.Asked.NO ||
                RememberTurn.commandTakeBack(texts[it]) != null || SAVE_WORD_RE.containsMatchIn(texts[it]) || routeTurn(texts[it]) !is RouteResult.FallThrough
        }
        if (isUnclear) return helpBeside(input, texts, others)
        val more = (save + 1..texts.lastIndex).takeWhile { addsToFact(texts[it]) || RememberTurn.isCorrection(texts[it]) || RememberTurn.isPlain(texts[it]) }
        // Words that are neither kept nor clearly asked would be lost without a word about it.
        if ((others - more.toSet()).any { (RememberTurn.needsAnswer(texts[it]) || RememberTurn.isPlain(texts[it])) && !asks(texts[it]) }) return null
        // A code beside a fact is not what the user asked to keep.
        if (!UnaskedSecrets.namesOne(texts[save]) && others.any { UnaskedSecrets.namesOne(texts[it]) }) return null
        val alone = routeTurn(withoutStop(texts[save])) as? RouteResult.RegexMatch ?: return null
        // "Remember Mum's birthday is 3 March. What should I get her?": the date has no place for more words.
        val isDate = alone.intent.intentName == "save_important_date"
        if (if (isDate) more.isNotEmpty() else !isMemorySave(alone)) return null
        val content = (listOf(alone.intent.params["content"].orEmpty()) + more.map { texts[it] }).joinToString(". ") { it.trimEnd('.', '!', ' ') }
        val saved = if (isDate) alone else alone.copy(intent = alone.intent.copy(params = alone.intent.params + ("content" to content)))
        val answer = others.map { texts[it] }.filter { RememberTurn.needsAnswer(it) }
        return if (answer.isEmpty()) saved else RouteResult.Clauses(input.trim(), listOf(RouteResult.Clauses.Clause(if (isDate) withoutStop(texts[save]) else texts[save], saved)), modelHandOff(answer, input))
    }

    /** A statement that is kept with the fact beside it. One that tells a code was no part of the request, so the old rules read it. */
    private fun addsToFact(text: String): Boolean = RouterClauses.isStatement(text) || (RouterClauses.isStatementBesideSave(text) && !UnaskedSecrets.namesOne(text))

    /** A question, a request or words about a danger: the model answers it, and nobody expects to find it in the memory. */
    private fun asks(text: String): Boolean =
        text.trimEnd().endsWith("?") || (RouterClauses.hasHead(text) && !RememberTurn.startsLikeCorrection(text)) || EmergencyCall.mayBeDanger(text) ||
            GET_ME_RE.containsMatchIn(RouterLeads.strip(text).text)

    /** #3024: "Remember I like tea. Get me a recipe for pancakes.": the fact is still saved, now that the second sentence is no trip. */
    private val GET_ME_RE = Regex("""^(?:get|take)\s+me\s""", RegexOption.IGNORE_CASE)

    /** "And remember she hates mushrooms." asks for a second save, which the model beside the first one can't make. */
    private val SAVE_WORD_RE = Regex("\\b(?:remember|save|store|note|memori[sz]e|keep)\\b", RegexOption.IGNORE_CASE)

    private fun withoutStop(text: String) = text.trimEnd('.', '!', ' ')

    /**
     * "Remember my gate code is 7719. I need an ambulance.": the call comes first and the reply names the rest, as for "Call 111." (#3064).
     * Only when the call is a whole sentence of its own, and nothing is negated, taken back or held as text ("translate this: …").
     */
    private fun helpBeside(input: String, texts: List<String>, others: List<Int>): RouteResult? {
        if (':' in input || others.any { RouterClauses.hasNegation(texts[it]) || RememberTurn.takeBack(texts[it]) != null }) return null
        // "Never mind, call 111.": the call is what follows the take-back.
        fun own(text: String) = text.substringAfterLast(',').trim().takeIf { ',' in text && RememberTurn.commandTakeBack(text.substringBeforeLast(',')) != null } ?: text
        val at = others.firstOrNull { ',' !in own(texts[it]) && !JOINING_WORD_RE.containsMatchIn(texts[it]) && !OTHER_PERSON_RE.containsMatchIn(texts[it]) && hasEmergencyCall(routeTurn(own(texts[it]))) } ?: return null
        val call = routeTurn(own(texts[at])) as? RouteResult.RegexMatch ?: return null
        val rest = texts.filterIndexed { i, text -> i != at && !RememberTurn.isThanks(text) && !RememberTurn.isAgain(text) }.map { it.trimEnd('.', '!', '?', ' ') }
        return RouteResult.Clauses(input.trim(), listOf(RouteResult.Clauses.Clause(texts[at], call)), handOff = null, skipped = listOf(notDoneLine(rest)))
    }

    /** [sentence] for the model, without the words about the thing in the saved fact: it could say that the save is gone. */
    private fun toAnswer(sentence: String): String? = when (val left = RememberTurn.aboutKeeping(sentence)) {
        null -> sentence.takeUnless(RememberTurn::isAgain)
        else -> left.takeIf { it.isNotBlank() }
    }

    /**
     * "remember X. Don't save that.": X is not saved and the reply says so. What is said after it:
     * - A command that [route] already ran beside the save ("Don't save that. Call 111.") still runs. See [besideTakeBack].
     * - Anything else goes to the model, read-only: that is the frame [route] gives these turns too.
     * - After a second take-back or a lead word nothing runs, because it may mean the command.
     * Thanks are left out, and take-backs alone need no model.
     */
    private fun takenBack(input: String, sentences: List<RememberTurn.Sentence>, route: RouteResult): RouteResult? {
        // A lead word ("Actually.") says nothing, so it is not a sentence in between.
        val firstOther = sentences.indices.drop(1).firstOrNull { !RememberTurn.isLeadWord(sentences[it].text) } ?: return null
        val at = if (takesCodeBack(sentences.first().text, sentences[firstOther].text)) firstOther else (firstOther..sentences.lastIndex).firstOrNull {
            // With a sentence in between, "Never mind." may be about that one. Only "don't save that" is clearly about the save.
            RememberTurn.takeBack(sentences[it].text) != null && (it == firstOther || RememberTurn.isExplicitTakeBack(sentences[it].text))
        } ?: return null
        val head = routeTurn(sentences.first().text).let { if (isMemorySave(it)) it else routeTurn(withoutStop(sentences.first().text)) }
        val content = keptBy(head) ?: return null
        // A birthday or a thing to do is no memory: only "X. Don't save that." is clear, and with more beside it the route stands.
        // "Note that the song is Hello. Never mind.": those words may be part of the title.
        val isClear = at == 1 && isLastAndAlone(sentences, at) &&
            (RememberTurn.isExplicitTakeBack(sentences[at].text) || !SpokenTakeBack.mayQuote(sentences.first().text))
        if (!isClear && (!isMemorySave(head) || !RememberTurn.isRememberHead(RouterLeads.strip(sentences.first().text).text))) return null
        withoutLastSave(input, sentences, at)?.let { return it }
        besideSavedAndTakenBack(input, sentences, at, content)?.let { return it }
        // A command or a second remember request in between may be what is taken back, so the route stands.
        val between = sentences.subList(1, at).map { it.text }
        if (between.any { RouterClauses.isExplicitSave(it) || routeSingle(it).let { r -> r !is RouteResult.FallThrough && !isMemorySave(r) } }) return null
        val sameSentence = RememberTurn.takeBack(sentences[at].text)?.takeIf { it.isNotBlank() }
        val later = sentences.drop(at + 1).map { it.text }.filterNot { RememberTurn.isThanks(it) }
        val left = between.filter { RememberTurn.needsAnswer(it) } + listOfNotNull(sameSentence) + later
        val beside = if (at == 1 && later.none(::isSpent)) besideTakeBack(input, sentences, route) else null
        if (beside != null) {
            val clause = beside.clauses.last()
            // "My baby is choking." is a save of its own on this route, and the model answers it too.
            val ownSave = clause.text.takeIf { isMemorySave(clause.result) && !RouterClauses.isExplicitSave(it) && RememberTurn.needsAnswer(it) }
            val answer = listOfNotNull(sameSentence, ownSave)
            return RouteResult.Clauses(
                input = input.trim(),
                clauses = listOf(clause),
                handOff = if (answer.isEmpty()) null else modelHandOff(answer, input),
                skipped = listOf(TAKEN_BACK) + beside.skipped.drop(1),
                takenBack = content,
            )
        }
        val text = left.joinToString(" ")
        return RouteResult.Clauses(
            input = input.trim(),
            clauses = emptyList(),
            handOff = if (left.all(::isSpent)) null else RouteResult.FallThrough(text, frame = FallThroughFrame.UnsafeClauses, handOff = text),
            skipped = listOf(TAKEN_BACK),
            takenBack = content,
        )
    }

    /** "My neighbour can call an ambulance." asks for no call. */
    private val OTHER_PERSON_RE = Regex("^(?:(?:my|our|his|her|their|the)\\s|(?:he|she|they|you)\\b)", RegexOption.IGNORE_CASE)

    private val JOINING_WORD_RE = Regex("\\b(?:and|then|but|so|or)\\b", RegexOption.IGNORE_CASE)

    /** What a remember request would keep: a memory, a birthday or a thing to do. Null when [head] keeps nothing. */
    private fun keptBy(head: RouteResult): String? {
        val intent = (head as? RouteResult.RegexMatch)?.intent ?: return null
        return when (intent.intentName) {
            "save_memory" -> intent.params["content"].orEmpty()
            "save_important_date" -> "${intent.params["label"]} is ${intent.params["date"]}"
            "add_to_list" -> intent.params["item"].orEmpty()
            else -> null
        }
    }

    /**
     * "Remember my dog is called Max. Remember my cat is called Tom. Actually, don't save that.": "that" is the last one, as for commands
     * (#3007). The first is saved, and the reply says that the last is not. It was one memory with the take-back inside.
     */
    private fun withoutLastSave(input: String, sentences: List<RememberTurn.Sentence>, at: Int): RouteResult? {
        val last = sentences.getOrNull(at - 1)?.takeIf { at >= 2 } ?: return null
        if (!RememberTurn.isRememberHead(RouterLeads.strip(last.text).text) || !RememberTurn.isExplicitTakeBack(sentences[at].text)) return null
        val content = keptBy(routeTurn(last.text)) ?: return null
        if (!isLastAndAlone(sentences, at)) return null
        val first = input.substring(0, last.range.first).trim()
        return when (val kept = answerBesideRemember(first, routeTurn(first))) {
            is RouteResult.Clauses -> if (kept.takenBack != null) null else kept.copy(input = input.trim(), skipped = kept.skipped + TAKEN_BACK, takenBack = content)
            is RouteResult.RegexMatch -> RouteResult.Clauses(input.trim(), listOf(RouteResult.Clauses.Clause(first, kept)), handOff = null, skipped = listOf(TAKEN_BACK), takenBack = content)
            else -> null
        }
    }

    /** "Remember my dog is called Max. Turn on the torch. Actually, don't save that.": the torch goes on, and "save" names the fact. */
    private fun besideSavedAndTakenBack(input: String, sentences: List<RememberTurn.Sentence>, at: Int, content: String): RouteResult? {
        if (at != 2 || !isLastAndAlone(sentences, at) || !RememberTurn.isExplicitTakeBack(sentences[at].text)) return null
        val command = routeTurn(sentences[1].text)
        if ((command !is RouteResult.RegexMatch && command !is RouteResult.NeedsSlot) || isMemorySave(command)) return null
        return RouteResult.Clauses(input.trim(), listOf(RouteResult.Clauses.Clause(sentences[1].text, command)), handOff = null, skipped = listOf(TAKEN_BACK), takenBack = content)
    }

    private fun isLastAndAlone(sentences: List<RememberTurn.Sentence>, at: Int): Boolean =
        at == sentences.lastIndex && RememberTurn.takeBack(sentences[at].text) == ""

    private val WAIT_DONT_RE = Regex("(?:oh,? )?wait,? (?:don['\u2019]?t|do not)[.!]*", RegexOption.IGNORE_CASE)

    /** "Actually no, don't." takes a command back (#3007), and a remembered code too (#3162). So does "Oh wait, don't." */
    private fun takesCodeBack(save: String, said: String): Boolean = (WAIT_DONT_RE.matches(said) ||
        RememberTurn.commandTakeBack(said)?.kind == RememberTurn.BackKind.PLAIN && RememberTurn.isClearTakeBack(said) && !RememberTurn.isBareDont(said)) &&
        RememberTurn.isRememberHead(RouterLeads.strip(save).text) && UnaskedSecrets.namesOne(save)

    /** The turn without this step, when it is the save and exactly one more clause that acts. Thanks at the end do not change that. */
    private fun besideTakeBack(input: String, sentences: List<RememberTurn.Sentence>, route: RouteResult): RouteResult.Clauses? {
        fun RouteResult.saveAndOne() = (this as? RouteResult.Clauses)?.takeIf {
            it.clauses.size == 2 && isMemorySave(it.clauses.first().result) && it.clauses.last().result !is RouteResult.FallThrough
        }
        route.saveAndOne()?.let { return it }
        val end = sentences.indexOfLast { !RememberTurn.isThanks(it.text) }
        return if (end == sentences.lastIndex) null else routeTurn(input.substring(0, sentences[end].range.last + 1).trim()).saveAndOne()
    }

    /** True for a sentence that may take back the one before it, or that says nothing yet ("Never mind.", "Actually."). */
    private fun isSpent(sentence: String): Boolean =
        RememberTurn.takeBack(sentence) == "" || RememberTurn.isBareDont(sentence) || RememberTurn.isLeadWord(sentence)

    private fun isMemorySave(result: RouteResult?): Boolean =
        (result as? RouteResult.RegexMatch)?.intent?.intentName == "save_memory"

    /** "Don't cancel my alarm." is a command that must not run, as before. With a comma it may hold something else too. */
    private fun isNegatedCommand(part: String): Boolean {
        val rest = RouterClauses.negatedRest(part) ?: return false
        return !rest.contains(',') && routeSingle(rest) !is RouteResult.FallThrough
    }

    /**
     * The text for the model. A frame on any of its [sentences] ("If Sarah calls, cancel the alarm") keeps the whole turn
     * read-only, as it does alone. So does a paste, whose text may not be the user's own.
     */
    private fun modelHandOff(sentences: List<String>, input: String): RouteResult.FallThrough {
        val routed = sentences.map { if (RouterClauses.hasNegation(it)) null else routeTurn(it) as? RouteResult.FallThrough }
        val frame = when {
            sentences.any { RouterClauses.hasNegation(it) } -> FallThroughFrame.Negation
            input.length > RouterClauses.PASTE_CHARS -> FallThroughFrame.Statement
            else -> routed.firstNotNullOfOrNull { it?.frame }
        }
        val text = sentences.joinToString(" ")
        return RouteResult.FallThrough(
            input = text,
            frame = frame,
            handOff = text,
            framedIntents = routed.flatMap { it?.framedIntents.orEmpty() }.toSet(),
        )
    }

    /** The route of a whole turn, before the #2956 step. Internal for the test that compares the two. */
    internal fun routeTurn(input: String): RouteResult = emergencyCallFirst(input, routeWithoutCall(input))

    private fun routeWithoutCall(original: String): RouteResult = ClockWords.placed(original, routeAsHalfHour(original), ::routeAsHalfHour)

    private fun routeAsHalfHour(original: String): RouteResult {
        val own = routeStripped(original)
        // #2999: "half 5" in the time position of a reminder or alarm routes as "5:30". The user's own sentence routes first.
        // The rewrite is used only when the own sentence is a fall-through, or a reminder or alarm still missing its time
        // (same intent), and the rewrite gives that reminder or alarm with its time. Otherwise the own sentence routes as before.
        val input = ReminderHalfHour.asClock(original)
        if (input == original) return own
        val rewritten = routeStripped(input) as? RouteResult.RegexMatch ?: return own
        if (rewritten.intent.intentName !in REMINDER_INTENTS || "time" !in rewritten.intent.params) return own
        return when (own) {
            is RouteResult.NeedsSlot ->
                if (own.intent.intentName == rewritten.intent.intentName) rewritten else own
            // The own sentence already has a time. A leading rewrite with the same intent and the same time keeps the user's
            // words ("remind me at half 5 go to the gym": the own route drops "go to").
            is RouteResult.RegexMatch -> {
                val sameTimedReminder = own.intent.intentName == rewritten.intent.intentName &&
                    own.intent.params["time"] == rewritten.intent.params["time"]
                if (sameTimedReminder) rewritten else own
            }
            is RouteResult.ClassifierMatch -> own
            else -> rewritten
        }
    }

    private val REMINDER_INTENTS = DatedRequest.INTENTS

    private fun routeStripped(input: String): RouteResult = routeFullDate(input, ::routeTurnText) ?: routeTurnText(input)

    private fun routeTurnText(input: String): RouteResult {
        // #2736 round 3: a turn with a dated alarm in any clause falls through whole. Only some clauses are never run.
        if (alarmWithDateFallsThrough(input) || RouterClauses.split(input).any { alarmWithDateFallsThrough(it) }) {
            return RouteResult.FallThrough(input = input)
        }
        // #2819: a play request joined to a command ("play music and turn on the lights") falls through whole. The media part
        // is not split off, so no part of the request runs alone.
        if (playJoinedToCommand(input)) return RouteResult.FallThrough(input = input.trim())
        // #3421: "I don't need the alarm for 6am" asks whether to cancel it. Only when nothing else is asked for.
        ClockRefusal.read(input, clock())?.let { return RouteResult.RegexMatch(it) }
        return ChatNotRequest.leaveToModel(input, besideForget(input, withoutSlotPunctuation(routeClauses(input) ?: routeSingle(input), input)))
    }

    /**
     * #3134: a request to forget that a save or the search query took in. "Remember that X, then forget Y" saves nothing and
     * "Forget X. What's the weather?" searches for nothing: the chat asks for one request at a time ([ForgetWording.isJoined]).
     */
    private fun besideForget(input: String, routed: RouteResult): RouteResult {
        if (input.length > RouterClauses.PASTE_CHARS) return routed
        val joined = RouteResult.FallThrough(input = input.trim(), frame = FallThroughFrame.UnsafeClauses)
        val intents = when (routed) {
            is RouteResult.RegexMatch -> listOf(routed.intent)
            is RouteResult.Clauses -> routed.clauses.mapNotNull { (it.result as? RouteResult.RegexMatch)?.intent }
            is RouteResult.FallThrough -> emptyList()
            else -> return routed
        }
        if (intents.any { it.intentName == "save_memory" && ForgetWording.isHeldInSave(it.params["content"].orEmpty()) }) {
            return if (ForgetWording.isJoined(input, isRefused = true, ::isDeviceCommand)) joined else routed
        }
        val isRefused = (routed as? RouteResult.FallThrough)?.frame == FallThroughFrame.UnsafeClauses
        if (!isRefused && (routed !is RouteResult.RegexMatch || routed.intent.intentName != "forget_memory")) return routed
        // "Forget X. Y, keep that in mind." searched for all of it and dropped Y.
        if (!isRefused && ForgetWording.isBesideKeptFact(input)) return joined
        val beside = ForgetWording.questionBeside(input) ?: return routed
        return when {
            // "Forget my shed code. Is that ok?" asks about the request itself.
            !beside.isOther -> routeSingle(beside.request).takeIf { (it as? RouteResult.RegexMatch)?.intent?.intentName == "forget_memory" } ?: routed
            isRefused -> routed
            // "Forget Paris. How much is Rome?" goes on talking: a bare name beside a question is left to the model, as after a comma.
            beside.kind == ForgetWording.Kind.NAME -> RouteResult.FallThrough(input = input.trim())
            else -> joined
        }
    }

    /**
     * #3031: true when [text] asks for an emergency call. An open question or an active meal plan lets such a turn go. [answerTo] is
     * the slot that is being asked for: words dictated into a message, a note or an item are a call only when they are nothing else.
     */
    fun isEmergencyCall(text: String, answerTo: String? = null): Boolean {
        if (answerTo != null && !EmergencyCall.mayCall(text)) return false
        if (answerTo in RouterLeads.PAYLOAD_SLOTS || answerTo in DICTATED_NAME_SLOTS) return EmergencyCall.isOnlyCall(text)
        return when (val routed = route(text)) {
            is RouteResult.Clauses -> routed.emergencyCall != null
            is RouteResult.RegexMatch -> isEmergencyCall(routed.intent)
            else -> false
        }
    }

    /**
     * #3127: the call to run when speech recognition failed after [text], so the words may be cut off. Stricter than
     * [isEmergencyCall]: a call verb must stand before the number or service. A bare "111" or "emergency" can be the start of an
     * ordinary sentence. The call carries [DIALLER_ONLY], so it opens the dialler and never reaches a saved contact.
     */
    fun emergencyCallInCutWords(text: String, answerTo: String? = null): MatchedIntent? {
        val target = EmergencyCall.calledTarget(text) ?: return null
        if (!isEmergencyCall(text, answerTo)) return null
        return MatchedIntent(intentName = "make_call", params = mapOf("contact" to target, DIALLER_ONLY to "true"), source = "regex")
    }

    /**
     * #2877: [emergencyCallInCutWords] as a command, for the wake word and the voice pop-up: they hand on text, not a [MatchedIntent].
     * It names the number and nothing else, and a call to an emergency number only opens the dialler. "Call the police" as text could
     * reach a contact who is saved with that name.
     */
    fun cutCallCommand(text: String): String? = emergencyCallInCutWords(text)?.params?.get("contact")?.let {
        "call ${EmergencyCall.numberIn(it) ?: EmergencyCall.localNumber()}"
    }

    private val DICTATED_NAME_SLOTS = setOf("item", "title", "label")

    /**
     * #3031: a request to call an emergency number is never lost to the words around it. [routed] stands when it makes that call
     * itself, or holds the words as text (a reminder, a list item, a message). A joined request keeps its other parts, unless one
     * before the call would stop the turn there.
     */
    private fun emergencyCallFirst(input: String, routed: RouteResult): RouteResult {
        EmergencyCall.wholeRequest(input)?.let {
            return RouteResult.RegexMatch(MatchedIntent(intentName = "make_call", params = mapOf("contact" to it), source = "regex"))
        }
        val intent = (routed as? RouteResult.RegexMatch)?.intent ?: (routed as? RouteResult.NeedsSlot)?.intent
        val target = when {
            routed is RouteResult.Clauses && routed.clauses.size > 1 -> {
                val at = routed.clauses.indexOfFirst { EmergencyCall.commandAtStart(it.text) != null }
                val stopped = at > 0 && routed.clauses.take(at).any { clause ->
                    (clause.result as? RouteResult.RegexMatch)?.intent?.intentName.let { it == null || it in AppLaunchIntents.LEAVES_APP }
                }
                when {
                    // #3064: the part starts with the call but was read as something else ("call 111 and what's the weather").
                    stopped || at >= 0 && routed.emergencyCall == null -> EmergencyCall.commandAtStart(routed.clauses[at].text)
                    at >= 0 -> return routed
                    else -> null
                }
            }
            routed is RouteResult.FallThrough && routed.frame == FallThroughFrame.Conditional -> null
            // Words kept in a slot are dictated ("remind me tomorrow, call 111"), except in the contact of another call.
            intent != null && holdsCallWords(intent, input) -> EmergencyCall.commandAtStart(input)
            else -> EmergencyCall.commandIn(input, lost = intent != null)
        } ?: EmergencyCall.requestAtEnd(input).takeIf { !holdsWords(routed, input) }
            ?: EmergencyCall.requestInPart(input).takeIf { !dictates(routed, input) } ?: return routed
        return RouteResult.RegexMatch(MatchedIntent(intentName = "make_call", params = mapOf("contact" to target), source = "regex"))
    }

    private fun holdsCallWords(intent: MatchedIntent, input: String): Boolean = intent.intentName != "make_call" &&
        // "My dad is unconscious call 111" reads as a fact to save, but nobody asked to save it.
        !(intent.intentName == "save_memory" && OWN_FACT_RE.containsMatchIn(input)) && intent.params.values.any { CALL_WORD_RE.containsMatchIn(it) }

    /** #3064: true when [routed] keeps the call words in a message, a note or an item, or waits for a condition. */
    private fun dictates(routed: RouteResult, input: String): Boolean {
        val frame = (routed as? RouteResult.FallThrough)?.frame
        if (frame == FallThroughFrame.Conditional || frame == FallThroughFrame.Message) return true
        val intent = (routed as? RouteResult.RegexMatch)?.intent ?: (routed as? RouteResult.NeedsSlot)?.intent
            ?: return false
        val dictated = intent.params.filterKeys { it in RouterLeads.PAYLOAD_SLOTS || it in DICTATED_NAME_SLOTS }
        return holdsCallWords(intent.copy(params = dictated), input)
    }

    /** True when [routed] negates, asks about, conditions or dictates the words, so a call at their end is not a request. */
    private fun holdsWords(routed: RouteResult, input: String): Boolean = when (routed) {
        is RouteResult.FallThrough -> routed.frame in FRAMES_WITHOUT_CALL
        is RouteResult.Clauses -> routed.clauses.any { holdsWords(it.result, it.text) }
        is RouteResult.RegexMatch -> holdsCallWords(routed.intent, input)
        is RouteResult.NeedsSlot -> holdsCallWords(routed.intent, input)
        is RouteResult.ClassifierMatch -> false
    }

    private val FRAMES_WITHOUT_CALL =
        setOf(FallThroughFrame.Negation, FallThroughFrame.Question, FallThroughFrame.Conditional, FallThroughFrame.Message)

    private val OWN_FACT_RE = Regex("""^\s*(?:my|our)\b""", RegexOption.IGNORE_CASE)
    private val CALL_WORD_RE = Regex("""\b(?:call|ring|dial|phone|need|get|send)\b""", RegexOption.IGNORE_CASE)

    /**
     * #2831: a slot value the user spoke loses its trailing sentence punctuation ("mum." is "mum"). Only a value that appears
     * in the input is changed, so generated text (a prompt such as "Did you mean ...?") keeps its wording. A dictated payload
     * slot ([RouterLeads.PAYLOAD_SLOTS]) keeps its punctuation.
     */
    private fun withoutSlotPunctuation(result: RouteResult, input: String): RouteResult = when (result) {
        is RouteResult.RegexMatch -> result.copy(intent = withoutSlotPunctuation(result.intent, input))
        is RouteResult.NeedsSlot -> result.copy(intent = withoutSlotPunctuation(result.intent, input))
        else -> result
    }

    private fun withoutSlotPunctuation(intent: MatchedIntent, input: String): MatchedIntent = intent.copy(
        params = intent.params.mapValues { (key, value) ->
            if (key in RouterLeads.PAYLOAD_SLOTS || !input.contains(value, ignoreCase = true)) value else RouterLeads.stripSlotPunctuation(value)
        },
    )

    /**
     * Today's single-request route: the lead step, the value-aware regex route, the smart-home guard and the payload
     * command block. A clause routes through here too, so each clause gets the result it would get said alone.
     */
    internal fun routeSingle(input: String): RouteResult =
        // #2658, #3195: a question about the alarms and timers that are set. #3416: words about one that do not ask for it set nothing.
        ClockQuestion.read(input, clock())?.let { RouteResult.RegexMatch(it) } ?: AskedForClock.orNothing(input, routeRequest(input))

    private fun routeRequest(input: String): RouteResult =
        AlarmChange.read(input, clock())?.let { RouteResult.RegexMatch(MatchedIntent(intentName = AlarmChange.INTENT, params = it, source = "regex")) } ?:
        if (TimerWording.isChange(input)) RouteResult.FallThrough(input = input.trim()) else AddressedEmail.read(input)?.let { emailRoute(input, it) } ?:
        // #3347: "set us 17 mine timer" and "a timer for an hour thirty" in the words that the patterns read.
        TimerWording.plain(input)?.let(::routeOne)?.takeIf { intentOf(it)?.intentName == "set_timer" }
            // #3393: the alarm that is cancelled or set by its name.
            ?: AlarmName.ofCancel(input, clock())?.let { RouteResult.RegexMatch(MatchedIntent(intentName = "cancel_alarm", params = it, source = "regex")) }
            ?: AlarmName.notTheNextOne(input, AlarmName.route(input, ::routeAlarm), clock()).takeUnless { intentOf(it)?.let(AddressedEmail::hasWordsBehindAddress) == true }?.let { namedTimer(input, it) } ?: RouteResult.FallThrough(input = input.trim())

    /** #3408: "set a timer called rice" asks how long and keeps the name, as an alarm does. */
    private fun namedTimer(input: String, route: RouteResult): RouteResult {
        if (route !is RouteResult.FallThrough || route.frame != null) return route
        val (request, name) = CallItName.timerWithoutLength(input) ?: return route
        val asked = (routeOne(request) as? RouteResult.NeedsSlot)?.takeIf { it.intent.intentName == "set_timer" && it.missingSlot.name == "duration_seconds" } ?: return route
        return asked.copy(intent = asked.intent.copy(params = asked.intent.params + ("label" to name)))
    }

    /** #3329: an email to a typed address, or one with a subject and a text. Its words stay as they are, so no later step reads them. */
    private fun emailRoute(input: String, email: AddressedEmail.Reading): RouteResult {
        if (email !is AddressedEmail.Reading.Draft) return RouteResult.FallThrough(input = input.trim(), frame = FallThroughFrame.Message)
        val intent = MatchedIntent(intentName = "send_email", params = email.params)
        val missing = missingRequiredSlot(slotContract(intent.intentName), intent.params) ?: return RouteResult.RegexMatch(intent)
        return RouteResult.NeedsSlot(intent, missing)
    }

    /** #3403: [routeOne], with the time of "an alarm for noon" and "a 6am alarm for tomorrow". */
    private fun routeAlarm(input: String): RouteResult = ClockWords.alarmAtItsTime(input, routeOne(input), ::routeOne)

    private fun routeOne(input: String): RouteResult =
        with(ClockWords.withPartBesideDay(RepeatWords.withOneDay(input))) {
            RepeatWords.marked(input, routeFullDate(this, ::routeSingleText) ?: routeSingleText(this))
        }

    private fun routeSingleText(input: String): RouteResult =
        routeDaysAhead(input) ?: correctedTimeRoute(input) ?: routeSingleUncorrected(input)

    /** #3322, #2826: a reminder or an alarm for a date is set for that date, see [DatedRequest]. Null when [input] has none. */
    private fun routeFullDate(input: String, route: (String) -> RouteResult): RouteResult? =
        DatedRequest(clock().toLocalDate(), route, ::weekdayConflict).route(input)

    private fun intentOf(result: RouteResult): MatchedIntent? =
        (result as? RouteResult.RegexMatch)?.intent ?: (result as? RouteResult.NeedsSlot)?.intent

    /**
     * #3240: "the day after tomorrow" was read as "tomorrow". Only what is set on a day takes the weekday. A text, a memory or a
     * question keeps the user's words.
     */
    private fun routeDaysAhead(input: String): RouteResult? {
        val weekday = RequestedDay.asWeekday(input, calendarClock())
        // Only a reminder has an item. In "I want to add dentist to my calendar the day after tomorrow", "I" is who asks.
        val hasItem = RequestedDay.SET_WITH.containsMatchIn(input) || input.contains("forget", ignoreCase = true)
        val hidden = weekday?.takeIf { hasItem && RequestedDay.isInItem(input) }?.let { RequestedDay.hidden(input) }
        // "Tomorrow, at 5pm" is "tomorrow at 5pm": the comma kept the day in the item, and the reminder was set for today.
        val text = (hidden?.first ?: weekday ?: input).replace(DAY_COMMA_RE, "$1 ")
        if (text == input) return null
        val routed = correctedTimeRoute(text) ?: routeSingleUncorrected(text)
        val intent = (routed as? RouteResult.RegexMatch)?.intent ?: (routed as? RouteResult.NeedsSlot)?.intent ?: return null
        val day = when (intent.intentName) {
            "add_reminder", "set_alarm" -> intent.params["day"]
            "create_calendar_event" -> intent.params["date"]
            else -> null
        }
        if (hidden == null) return routed.takeIf { day != null }
        // The day belongs to the item ("to text Sam that we fly out the day after tomorrow"), so its words stay there.
        val params = intent.params.mapValues { (_, value) -> value.replace(RequestedDay.HIDDEN, hidden.second) }
        return when {
            intent.intentName != "add_reminder" -> null
            routed is RouteResult.NeedsSlot -> routed.copy(intent = intent.copy(params = params))
            else -> RouteResult.RegexMatch(intent.copy(params = params))
        }
    }

    private val DAY_COMMA_RE =
        Regex("""\b(today|tonight|tomorrow|(?:mon|tues|wednes|thurs|fri|satur|sun)day),\s+(?=at\s+\d)""", RegexOption.IGNORE_CASE)

    /**
     * The single-request route without the self-correction step (#2659). The payload command block and the smart-home guard
     * apply here as well. Tests compare [routeSingle] against it to show that a non-time clause routes unchanged.
     */
    internal fun routeSingleUncorrected(input: String): RouteResult {
        val said = RouterLeads.strip(input).text.trim()
        val bare = said.replaceFirst(ME_OR_UP_RE, "$1 ")
        if (bare == said) return routeAsSaid(input)
        return routeAsSaid(bare).takeIf { it !is RouteResult.FallThrough } ?: RouteResult.FallThrough(input = input.trim())
    }

    /** #3024: "play me some music" is "play some music" and "open up Spotify" is "open Spotify". "Play Me Too" and "open Up" are names. */
    private val ME_OR_UP_RE =
        Regex("""^([Pp]lay(?=\s+me\s)|(?:[Oo]pen|[Ss]tart)(?=\s+up\s))\s+(?:me|up)\s+(?!(?:and|too|myself|time|against|out|by|on|at|in|with)\b)(?=\S)""")

    private fun isCallMe(text: String): Boolean = CALL_ME_RE.containsMatchIn(RouterLeads.strip(text).text.trim())

    private val CALL_ME_RE = Regex("""^(?:call|ring|dial|phone)\s+me\s+(?!\d)""", RegexOption.IGNORE_CASE)

    private fun routeAsSaid(input: String): RouteResult = try {
        val main = guardReminderItem(input, guardSmartHomeTarget(input, playDeviceTitle(input, playJoinedQuery(input, routeWithValues(input)))))
        // #2742: a joined object list ("turn on the torch and the lights") names two devices and only one would run. The
        // whole turn goes to the model, so no part of the request is dropped. Only a device or toggle route is checked.
        val intent = (main as? RouteResult.NeedsSlot)?.intent ?: (main as? RouteResult.RegexMatch)?.intent
        // #3024: "call me a cab" and "call me later" are no call to "me …". "Call me an ambulance" has its contact read already.
        val callsMe = intent?.intentName == "make_call" && intent.params["contact"].orEmpty().startsWith("me ", ignoreCase = true) && isCallMe(input)
        if (isJoinedDeviceList(input, main) || RouterFrames.isContactMeOther(intent) || callsMe) {
            RouteResult.FallThrough(input = input.trim())
        } else {
            payloadCommandBlock(input, main) ?: main
        }
    } catch (_: StackOverflowError) {
        // A pathological input can overflow a regex engine's stack (#2488 review: "ok " repeated). Such input is not a
        // command; it falls through to the model rather than crashing the caller. Log the length only, never the text.
        Log.w("QuickIntentRouter", "route: StackOverflowError, falling through (len=${input.length})")
        RouteResult.FallThrough(input = input.trim())
    }

    /**
     * pattern:self_correction (#2659): a clause whose time slot is corrected ("set an alarm for 6 no sorry 7") routes with
     * the corrected time, but only when the corrected clause routes to an alarm, timer or reminder. Any other intent
     * (text, email, memory, note, call, media, list) keeps the user's words and the plain route, so this returns null and
     * [routeSingle] routes the input as typed. Nothing here changes the input text the model or a hand-off receives.
     */
    private fun correctedTimeRoute(input: String): RouteResult? {
        val corrected = RouterCorrections.resolve(input)
        // #2749 review: a time correction whose rest is ambiguous ("6 actually 7 at 8 pm", "7 for work") is not applied, and the
        // uncorrected value must not run either. Only an alarm, timer or reminder falls through; other intents keep their route.
        if (RouterCorrections.declines(corrected)) {
            val plain = routeSingleUncorrected(input)
            val plainName = (plain as? RouteResult.RegexMatch)?.intent?.intentName
                ?: (plain as? RouteResult.NeedsSlot)?.intent?.intentName
            return if (plainName in SELF_CORRECTED_TIME_INTENTS) RouteResult.FallThrough(input = input.trim()) else null
        }
        if (corrected == input.trim()) return null
        val routed = routeSingleUncorrected(corrected)
        // #2749: a corrected relative reminder that still needs its item ("remind me in 15 minutes") is a question, not a run,
        // so it is the corrected route. The plain route would run the wrong duration ("remind me in 10 minutes actually 15").
        if (routed is RouteResult.NeedsSlot && routed.intent.intentName == "add_reminder" && routed.missingSlot.name == "item") {
            return routed
        }
        // Only a valid time counts: a complete match with a time, or a bare hour that asks am/pm (NeedsSlot time_of_day with
        // bare_time set, as the app's registry gives). Any other NeedsSlot, such as an invalid time, keeps the plain route.
        val intent = when (routed) {
            is RouteResult.RegexMatch ->
                routed.intent.takeIf { m -> m.params.keys.any { it in SELF_CORRECTED_TIME_KEYS } }
            is RouteResult.NeedsSlot ->
                routed.intent.takeIf { routed.missingSlot.name == TIME_OF_DAY_SLOT && it.params.containsKey(BARE_TIME_PARAM) }
            else -> null
        } ?: return null
        if (intent.intentName !in SELF_CORRECTED_TIME_INTENTS) return null
        val plain = routeSingleUncorrected(input)
        val plainIntent = (plain as? RouteResult.RegexMatch)?.intent ?: (plain as? RouteResult.NeedsSlot)?.intent
            // No plain match: an alarm or timer time may be corrected, but a reminder's item text is never rebuilt.
            ?: return routed.takeIf { intent.intentName != "add_reminder" }
        if (plainIntent.intentName != intent.intentName) return null
        // Every param other than the time must match the plain route, so the item or any other text stays as typed.
        val plainOther = plainIntent.params.filterKeys { it !in SELF_CORRECTED_TIME_KEYS }
        val routedOther = intent.params.filterKeys { it !in SELF_CORRECTED_TIME_KEYS }
        return routed.takeIf { plainOther == routedOther }
    }

    private val SELF_CORRECTED_TIME_INTENTS = setOf("set_alarm", "set_timer", "add_reminder")

    /** The params that carry a time or duration; the only params a self-correction may change (#2659). */
    private val SELF_CORRECTED_TIME_KEYS = setOf(
        "time", "hours", "minutes", "time_ambiguous", "duration_seconds", "day",
        BARE_TIME_PARAM, BARE_SPOKEN_PARAM, DAY_PART_PARAM,
    )

    /**
     * ADR 0023 step 2 (#2638, PR a2.2): splits a joined request into clauses and routes each one as it would be said
     * alone. Returns null when the input is one clause (or a framed bypass), so the single route runs as before.
     *
     * Only these produce [FallThroughFrame.UnsafeClauses]: more than [RouteResult.Clauses.MAX_CLAUSES] clauses or command
     * heads (coordinator decision, 18 Dec 2026, PR #2730); and a payload clause whose command would run (its own single
     * route is UnsafeClauses). A part that does not route as a command keeps the whole input on the main route, as on
     * main: there is no fragment rule (coordinator decision, 18 Dec 2026, PR #2730). A clause with a negation anywhere is
     * dropped, never run. "forget_memory" is never joined (#2581). High-risk clauses are not limited: they run in order,
     * each with its own confirmation.
     */
    private fun routeClauses(input: String): RouteResult? = try {
        routeClausesUnchecked(input, allowStatementJoin = true)
    } catch (_: StackOverflowError) {
        null
    }

    /** #3379: a request for each alarm and timer of "an alarm for 7am and a timer for 10 minutes", or null when one of them does not route as read. */
    private fun clockRequestsFor(clause: String): List<String>? = ClockParts.split(clause)?.takeIf { requests ->
        requests.all { request ->
            val route = routeSingle(request.text)
            val intent = intentOf(route)
            val isTimed = when (request.kind) {
                ClockParts.Kind.ALARM -> intent != null && ("time" in intent.params || BARE_TIME_PARAM in intent.params)
                ClockParts.Kind.TIMER -> request.seconds != null && intent?.params?.get("duration_seconds") == request.seconds.toString()
                ClockParts.Kind.REMINDER -> true
            }
            intent?.intentName == request.kind.intentName && (isTimed || request.asks) &&
                (request.label == null || request.label.equals(intent.params["label"], ignoreCase = true))
        }
    }?.map { it.text }

    /**
     * #3384: "I need a good pancake recipe and wake me at 7": the alarm was set, and the recipe was lost without a word. Both parts, or null
     * when [part] is not a request beside something to answer. Words that a list, a note or a message takes stay in it: there, only what
     * was lost is cut off.
     */
    private fun withAnswer(part: String): List<String>? {
        // "Find me a recipe and email it to mum": the command needs the answer, so it can't run beside it.
        val pairs = RouterClauses.besideAnswer(part).filterNot { (first, second) -> RouterClauses.asksForAnswer(first) && RouterClauses.pointsBack(second) }.ifEmpty { return null }
        val before = intentOf(routeSingle(part))
        return pairs.firstOrNull { (first, second) ->
            val isAnswerFirst = RouterClauses.asksForAnswer(first)
            val names = listOf(first, second).map { words -> (clockRequestsFor(words) ?: alarmsFor(words))?.let { intentOf(routeSingle(it[0])) } ?: intentOf(routeSingle(words)) }
            val requested = names[if (isAnswerFirst) 1 else 0]
            val request = requested?.intentName
            val answer = names[if (isAnswerFirst) 0 else 1]?.intentName
            // Two questions: both are in the app, as the time and the weather, or the model has both.
            (answer == null || answer in ANSWERED_IN_APP) && request != null && request != answer && when {
                isAnswerFirst -> before?.intentName == request || before != null && before.intentName == answer
                request in TAKES_NO_WORDS -> before == null || before.intentName == request || before.intentName == answer
                else -> before != null && (before.intentName == answer || before.intentName == request && before.params == requested.params)
            }
        }?.let { (first, second) ->
            if (RouterClauses.asksForAnswer(second)) requestsIn(first)?.plus(second) else requestsIn(second)?.let { listOf(first) + it }
        }
    }

    /** The requests of [words], or null when one of them would be lost: "set an alarm for 7am, turn on the torch". */
    private fun requestsIn(words: String): List<String>? {
        val parts = RouterClauses.split(words)
        if (parts.size > 1 || RouterClauses.headCount(words) <= 1) return parts
        return (routeCommaRequests(words) as? RouteResult.Clauses)?.takeIf { it.skipped.isEmpty() }?.clauses?.map { it.text }
    }

    private val ANSWERED_IN_APP = setOf("get_weather", "get_time", "get_date_diff", "get_battery", "list_timers", "list_alarms", "get_timer_remaining", "get_list_items",
        "read_calendar_events", "list_notes", "list_important_dates", "calculate_arithmetic", "convert_units", "convert_currency", "convert_cooking_measure")
    private val TAKES_NO_WORDS = ANSWERED_IN_APP + setOf(
        "set_alarm", "set_timer", "cancel_alarm", "cancel_timer", "change_alarm", "toggle_flashlight_on", "toggle_flashlight_off", "toggle_dnd_on", "toggle_dnd_off",
        "set_volume", "set_brightness", "open_app", "pause_media", "stop_media", "next_track", "previous_track",
    )

    /** #2726: a request for each alarm of "set an alarm for 7am and 8pm", or null when [clause] is not that or a part has no time. */
    private fun alarmsFor(clause: String): List<String>? = AlarmTimes.split(clause)?.takeIf { requests ->
        requests.all { request ->
            val route = routeSingle(request)
            val intent = (route as? RouteResult.RegexMatch)?.intent ?: (route as? RouteResult.NeedsSlot)?.intent
            intent?.intentName == "set_alarm" && ("time" in intent.params || BARE_TIME_PARAM in intent.params)
        }
    }

    private fun routeClausesUnchecked(input: String, allowStatementJoin: Boolean): RouteResult? {
        if (frameBypass()) return null
        val text = RouterLeads.strip(input).text.trim()
        val said = withPurposes(text, RouterClauses.split(text))
        val asked = said.flatMap { withAnswer(it) ?: listOf(it) }.takeIf { it.size <= RouteResult.Clauses.MAX_CLAUSES } ?: said
        val all = asked.flatMap { alarmsFor(it) ?: clockRequestsFor(it) ?: listOf(it) }
        // "Set timers for 5, 10, 15 and 20 minutes": the first three run, and the reply names the rest.
        val each = if (asked.size > RouteResult.Clauses.MAX_CLAUSES) asked else all.take(RouteResult.Clauses.MAX_CLAUSES)
        val tooMany = if (asked.size > RouteResult.Clauses.MAX_CLAUSES) emptyList() else all.drop(RouteResult.Clauses.MAX_CLAUSES)
        val parts = withSwaps(text, each)
        if (parts.size == 1 && AlarmChange.isSwap(parts[0], clock())) return routeSingle(parts[0])
        if (parts.size <= 1) {
            if (StatementBesideClock.refusesInOneSentence(text)) return RouteResult.FallThrough(input = text, frame = FallThroughFrame.Negation)
            return dayOfOneSentence(text) ?: routeCommaRequests(text)
        }
        besideStatement(text, parts, input)?.let { return it }
        // More than three clauses, or more than three command heads (a bare comma is not a separator, so
        // "turn on the torch, set a timer, stop the music and open the camera" would otherwise lose two commands): the
        // model handles it.
        if (parts.size > RouteResult.Clauses.MAX_CLAUSES || RouterClauses.headCount(text) > RouteResult.Clauses.MAX_CLAUSES) {
            return RouteResult.FallThrough(input = text, frame = FallThroughFrame.UnsafeClauses)
        }
        // A clause that still holds more than one command head ("turn on the torch, set a timer for 5 minutes and open the
        // camera") would lose a command: the model handles it (coordinator decision, 18 Dec 2026, PR #2730). A negated
        // clause is dropped, so its heads do not count.
        if (parts.any { !RouterClauses.hasNegation(it) && RouterClauses.headCount(it) > 1 && !AlarmChange.isSwap(it, clock()) }) {
            return RouteResult.FallThrough(input = text, frame = FallThroughFrame.UnsafeClauses)
        }
        // A clause with a negation anywhere ("stop, don't cancel the alarm") never runs: it is dropped, never routed.
        val alone = parts.map { part ->
            if (RouterClauses.hasNegation(part)) {
                RouteResult.FallThrough(input = part, frame = FallThroughFrame.Negation)
            } else {
                routeSingle(part)
            }
        }
        // #2951: one direct save with a statement in the same message. Only when dev refuses the turn (devRefusesTurn): the save
        // has an explicit "remember" or "save" head, and every other clause is a statement ([addsToFact]). A statement
        // before or after the save is kept in the saved text. Two saves, and any turn dev does not refuse, keep the rules below.
        if (allowStatementJoin && parts.none { RouterClauses.hasNegation(it) }) {
            val saves = parts.indices.filter {
                RouterClauses.isExplicitSave(parts[it]) && (alone[it] as? RouteResult.RegexMatch)?.intent?.intentName == "save_memory"
            }
            val statementJoin = saves.size == 1 && parts.indices.any { it !in saves } && parts.indices.all {
                it in saves || (alone[it] is RouteResult.FallThrough && addsToFact(parts[it]))
            }
            if (statementJoin && devRefusesTurn(input)) {
                val firstSave = saves.first()
                if (firstSave == 0) {
                    val whole = routeSingle(input)
                    if (whole is RouteResult.RegexMatch && whole.intent.intentName == "save_memory") return whole
                } else {
                    // The statements before the save are kept in the saved text, so the save is routed from its head.
                    var cursor = 0
                    val starts = parts.map { part -> text.indexOf(part, cursor).coerceAtLeast(0).also { cursor = it + part.length } }
                    val head = text.substring(0, starts[firstSave]).trim()
                    val tail = routeSingle(text.substring(starts[firstSave]))
                    val content = (tail as? RouteResult.RegexMatch)?.takeIf { it.intent.intentName == "save_memory" }
                        ?.intent?.params?.get("content")
                    if (tail is RouteResult.RegexMatch && content != null) {
                        // A code said before "remember" is kept only when the request points back to it (#3162).
                        val kept = UnaskedSecrets.without(head, listOf(UnaskedSecrets.Said(byUser = true, input)))
                        val joined = if (kept.isBlank()) content else joinStatement(kept, content)
                        return RouteResult.RegexMatch(tail.intent.copy(params = tail.intent.params + ("content" to joined)))
                    }
                }
            }
        }
        val results = if (allowStatementJoin) withAskedCodes(parts, alone) else alone
        // The model answers these beside the commands that run. After a full stop the older rules decide (#2815, #3167).
        val answers = if (SENTENCE_STOP_RE.containsMatchIn(text)) emptySet() else parts.indices.filter { i ->
            // "How do I set an alarm and turn on the torch" asks about both, so a question about a command is not one of these.
            (results[i] as? RouteResult.FallThrough)?.let { it.frame == null && it.handOff == null } == true && RouterClauses.asksForAnswer(parts[i]) &&
                // "Find me a curry recipe and add the ingredients to my list": the list would get "the ingredients" before there are any.
                parts.drop(i + 1).none(RouterClauses::pointsBack)
        }.toSet()
        // #2815 (Opus round 1): a clause that falls through makes the whole turn fall through, so no part of the request is run
        // alone ("dim the lights and turn on the fan" must not run the fan). A remind-that clause is kept as before.
        // A self-correction fragment ("Actually 7") and a one-word interjection ("What? Turn on the light") are read by the
        // correction and lead steps, not as a clause that falls through.
        // A memory forget keeps its own veto (#2581): it is never joined. With only statements beside it ("Forget Bubbles. She was
        // my fish.") the whole request routes as one. Beside another command it is framed, so that no single route can take the
        // other command and drop the forget (#3040).
        val forgets = parts.indices.filter { (results[it] as? RouteResult.RegexMatch)?.intent?.intentName == "forget_memory" }
        if (forgets.isNotEmpty()) {
            // "Remember I get tired and forget my keys" is one fact (#3134): it routes as one save.
            if (parts.size == 2 && forgets == listOf(1) && ForgetWording.isHabit(text)) return null
            return if (parts.indices.none { it !in forgets && RouterClauses.hasHead(parts[it]) }) null
            else RouteResult.FallThrough(input = text, frame = FallThroughFrame.UnsafeClauses)
        }
        val commandKept = parts.indices.any { results[it] is RouteResult.RegexMatch || results[it] is RouteResult.NeedsSlot }
        if (commandKept && parts.indices.any { !RouterClauses.hasNegation(parts[it]) && results[it] is RouteResult.FallThrough &&
                it !in answers && !leftToModel(parts[it]) && !SELF_CORRECTION_CLAUSE_RE.containsMatchIn(parts[it]) &&
                parts[it].trim().split(Regex("""\s+""")).count { w -> w.any { c -> c.isLetterOrDigit() } } > 1 &&
                !(!RouterClauses.hasHead(parts[it]) && STATEMENT_CLAUSE_RE.containsMatchIn(parts[it])) }
        ) {
            // "Setus 17 mine timer. What's the capital of France?": the model sets that timer and answers, as before #3347. A refused turn
            // would do neither.
            // "What alarms do I have? Cancel them all." (#2658): the model had all of it, and may act on it.
            if (results.mapNotNull(::intentOf).all(ClockQuestion::isNew) && parts.none(RouterClauses::isPlainStatement)) return RouteResult.FallThrough(input = text)
            val onlyNewTimers = parts.indices.none { intentOf(results[it]) != null && !isNewTimer(parts[it]) }
            return if (onlyNewTimers) null else RouteResult.FallThrough(input = text, frame = FallThroughFrame.UnsafeClauses)
        }
        // "I have work tomorrow. Don't set an alarm for 6am.": as one request it would set the alarm.
        if (!commandKept && parts.any(StatementBesideClock::refuses)) {
            return RouteResult.FallThrough(input = text, frame = FallThroughFrame.Negation)
        }
        // "I have work tomorrow. My alarm for 6am didn't go off." (#3416): only told.
        if (!commandKept && parts.any(RouterClauses::isPlainStatement) && parts.any { AskedForClock.isOnlyAbout(it, routeRequest(it)) }) {
            return RouteResult.FallThrough(input = text, frame = FallThroughFrame.UnsafeClauses)
        }
        // "Don't set an alarm for 6am, set one for 9am instead.": as one request it would set the one for 6.
        if (!commandKept && parts.any(StatementBesideClock::asksInstead)) return RouteResult.FallThrough(input = text)
        // A clause with no head that falls through is a fragment, a sign-off or a statement ("thanks", "can't sleep"):
        // the whole request routes as one request, as on main.
        if (parts.indices.any { it !in answers && !RouterClauses.hasHead(parts[it]) && results[it] is RouteResult.FallThrough }) return null
        if (parts.indices.any { (results[it] as? RouteResult.FallThrough)?.frame == FallThroughFrame.UnsafeClauses }) {
            return RouteResult.FallThrough(input = text, frame = FallThroughFrame.UnsafeClauses)
        }
        // A negated clause ("don't cancel it") never runs and is not handed to the model: it is dropped.
        // A "remind me that <statement>" clause (#2744) is not run and not dropped (#2634 review round 2): it stays as a
        // fall-through clause, so ClauseTurnRunner hands its text to the model, as it hands any clause the router cannot
        // route. Its embedded command never routes (the clause result is a fall-through with no intent).
        // "Set a timer and text me when it's done" (#2806) does the same: the timer runs, and the model answers the rest.
        val forModel = parts.indices.filter { leftToModel(parts[it]) }.toSet() + answers
        val kept = parts.indices.filter { (results[it] as? RouteResult.FallThrough)?.frame != FallThroughFrame.Negation }
        // A part that is not a command (a statement, a conditional, a question) keeps main's routing: the request routes as
        // one request, exactly as before. Only joined commands join.
        if (kept.any { it !in forModel && results[it] is RouteResult.FallThrough }) return null
        if (kept.none { results[it] is RouteResult.RegexMatch || results[it] is RouteResult.NeedsSlot }) return null
        // A single kept clause routes as it would alone, unless a negated part was dropped: then it is a Clauses, so the
        // skipped part is said in the reply.
        val skipped = parts.indices.filter { results[it].let { r -> r is RouteResult.FallThrough && r.frame == FallThroughFrame.Negation } }
            .map { parts[it] } + if (tooMany.isEmpty()) emptyList() else listOf(notDoneLine(tooMany))
        if (kept.size == 1 && skipped.isEmpty()) return results[kept.single()]
        val clauses = kept.map { RouteResult.Clauses.Clause(parts[it], withoutSaves(parts[it], results[it])) }
        // handOff stays null here: the chat hands the fall-through clauses to the model itself (ClauseTurnRunner). Only
        // answerBesideRemember sets it, for words that are in no fall-through clause (#2956).
        return RouteResult.Clauses(input = text, clauses = clauses, handOff = null, skipped = skipped)
    }

    /**
     * #3298: alarms, timers and reminders with nothing but plain statements beside them are done as if they were said alone, on the day that
     * the statement gives ([StatementBesideClock]). Null when the message is not that, so the older rules read it, and also when they ran it
     * already and no day is lost.
     */
    private fun besideStatement(text: String, parts: List<String>, input: String): RouteResult? {
        if (!StatementBesideClock.mayRead(text) || StatementBesideClock.asksOtherwise(input)) return null
        val results = parts.map { if (RouterClauses.hasNegation(it)) return null else routeSingle(it) }
        val requests = parts.indices.filter { intentOf(results[it])?.intentName in StatementBesideClock.INTENTS }
        val others = parts.indices - requests.toSet()
        if (requests.isEmpty() || others.isEmpty() || requests.size > RouteResult.Clauses.MAX_CLAUSES || parts.size > MAX_WITH_STATEMENTS) return null
        // "I had an alarm for 6am" reads as an alarm.
        if (requests.any { !StatementBesideClock.isRequest(parts[it]) || RouterClauses.isStatement(parts[it]) || RouterClauses.headCount(parts[it]) > 1 }) return null
        if (others.any { at ->
                // "I need to be up early" has the statement frame.
                val isUnread = (results[at] as? RouteResult.FallThrough)?.let { (it.frame == null || it.frame == FallThroughFrame.Statement) && it.handOff == null } == true
                val isAfter = at > requests.first()
                // "Remind me to ring the bank at 5pm. The number is 0800 …": the reminder may need it.
                val isDetail = isAfter && StatementBesideClock.hasNumber(parts[at]) && intentOf(results[requests.last { it < at }])?.intentName == "add_reminder"
                !isUnread || isDetail || !StatementBesideClock.isBeside(text, parts[at], isAfter)
            }
        ) return null
        val toModel = RouteResult.FallThrough(input = text)
        // "Set an alarm. I need to be up at 6.": the statement has what the app would ask for.
        val asksForMore = requests.any { (results[it] as? RouteResult.NeedsSlot)?.missingSlot?.name.let { slot -> slot != null && slot != TIME_OF_DAY_SLOT } }
        if (asksForMore && others.any { StatementBesideClock.tellsWhen(parts[it], calendarClock()) }) return toModel
        val beside = others.joinToString(". ") { parts[it] }
        val said = StatementBesideClock.dayIn(others.map { parts[it] }.filterNot(StatementBesideClock::isOver).joinToString(". "), calendarClock())
        val days = requests.map { StatementBesideClock.dayFor(said, parts[it], intentOf(results[it])!!, calendarClock()) }
        if (others.all { STATEMENT_CLAUSE_RE.containsMatchIn(parts[it]) }) {
            val before = intentOf(routeSingle(text))
            // "Set an alarm for 5am. I've got a flight tomorrow." took its day from the statement already.
            val hasDay = before?.params?.get("day")?.let { resolveCalendarDate(it, calendarClock()) }?.let { said == RequestedDay.One(it) } == true
            if (before != null && requests.size == 1 && (hasDay || days.single() == StatementBesideClock.Day.FITS || StatementBesideClock.keepsOlderDay(beside, before, said, calendarClock()))) return null
        }
        if (StatementBesideClock.Day.UNCLEAR in days) return toModel
        val clauses = requests.mapIndexed { i, at ->
            RouteResult.Clauses.Clause(parts[at], if (days[i] == StatementBesideClock.Day.TOMORROW) forTomorrow(results[at]) else results[at])
        }
        return clauses.singleOrNull()?.result ?: RouteResult.Clauses(input = text, clauses = clauses, handOff = null, skipped = emptyList())
    }

    private val MAX_WITH_STATEMENTS = RouteResult.Clauses.MAX_CLAUSES + 2

    /** #3298: "I've got a flight tomorrow so set an alarm for 5am" set the next 5 am, whatever day that was. Null when no day is lost. */
    private fun dayOfOneSentence(text: String): RouteResult? {
        if (!StatementBesideClock.mayRead(text)) return null
        val (statement, request) = StatementBesideClock.inOneSentence(text) ?: return null
        val whole = routeSingle(text)
        val intent = intentOf(whole)?.takeIf { it.intentName in StatementBesideClock.INTENTS && "day" !in it.params } ?: return null
        if (intentOf(routeSingle(request))?.intentName != intent.intentName) return null
        val said = StatementBesideClock.dayIn(statement, calendarClock())
        if (StatementBesideClock.keepsOlderDay(statement, intent, said, calendarClock())) return null
        return when (StatementBesideClock.dayFor(said, request, intent, calendarClock())) {
            StatementBesideClock.Day.FITS -> null
            StatementBesideClock.Day.TOMORROW -> forTomorrow(whole)
            StatementBesideClock.Day.UNCLEAR -> RouteResult.FallThrough(input = text)
        }
    }

    private fun forTomorrow(result: RouteResult): RouteResult = when (result) {
        is RouteResult.RegexMatch -> result.copy(intent = result.intent.copy(params = result.intent.params + ("day" to "tomorrow")))
        is RouteResult.NeedsSlot -> result.copy(intent = result.intent.copy(params = result.intent.params + ("day" to "tomorrow")))
        else -> result
    }

    /** #3199: "cancel my 6am alarm and set one for 8" is one request, so that the old alarm is never given up without the new one. */
    private fun withSwaps(text: String, parts: List<String>): List<String> {
        if (parts.size < 2 || !text.contains("alarm", ignoreCase = true)) return parts
        val kept = mutableListOf<String>()
        var start = 0
        var end = 0
        for (part in parts) {
            val at = text.indexOf(part, end)
            if (at < 0) return parts
            end = at + part.length
            val both = text.substring(start, end)
            if (kept.isNotEmpty() && AlarmChange.isSwap(both, clock())) {
                kept[kept.lastIndex] = both
            } else {
                kept += part
                start = at
            }
        }
        return kept
    }

    /** A timer request that only [TimerWording] reads. */
    private fun isNewTimer(part: String): Boolean = TimerWording.plain(part) != null && intentOf(routeOne(part)) == null

    /** What is saved can have a comma of its own, and a forget is never joined (#2581). */
    private val KEEPS_ITS_COMMAS = setOf("save_memory", "create_note", "forget_memory")

    /**
     * #3368: "set a timer for 5 minutes, turn on the torch" does both, in the order said. A request that needs an answer or opens an app comes last. A call, a text or an email is not started on a comma
     * alone ("set an alarm for 6am, call mum" can name the alarm): the reply says that it was not done. Null when a part is not a complete
     * request, so the message routes as one request, as before.
     */
    private fun routeCommaRequests(text: String): RouteResult? {
        val parts = RouterClauses.commaRequests(text) ?: return null
        val results = parts.map(::routeSingle)
        val intents = results.map(::intentOf)
        val unread = parts.indices.filter { intents[it] == null }
        // A question or a message that only the model can read is named, but only when it was dropped before: never when the model had it all.
        if (unread.isNotEmpty()) {
            if (unread.any { !RouterClauses.isAskOrMessage(parts[it]) || EmergencyCall.mayBeDanger(parts[it]) } || intentOf(routeOne(text)) == null) return null
        }
        val known = intents.filterNotNull()
        if (known.any { isEmergencyCall(it) || it.intentName in KEEPS_ITS_COMMAS }) return null
        // "Cancel all my alarms, set an alarm for 8am" can take back its first half, so nothing is cancelled.
        if (known.any { it.params["all"] == "true" }) return null
        // "Set an alarm for 6am, wake me up" and "set a timer for 5 minutes, remind me to turn the eggs" are one request.
        if (results.indices.any { i -> results[i] is RouteResult.NeedsSlot && (intents[i]?.intentName == "add_reminder" || known.count { it.intentName == intents[i]?.intentName } > 1) }) return null
        // "Remove oat biscuits from my grocery list, turn on the torch" removed them before, so it still does.
        val before by lazy { intentOf(routeOne(text))?.intentName }
        // "What's the weather like, is it going to rain" is one weather answer.
        val repeats = parts.indices.filter { i ->
            intents[i]?.intentName == "get_weather" && (0 until i).any { intents[it]?.intentName == "get_weather" && intents[it]!!.params.entries.containsAll(intents[i]!!.params.entries) }
        }.toSet()
        val (asks, complete) = parts.indices.filter { i -> intents[i]?.let { riskOf(it.intentName) != IntentRiskLevel.HIGH || it.intentName == before } == true }
            .partition { results[it] is RouteResult.NeedsSlot }
        // A question to the user stops the run, and so does an app or a panel that opens ([AppLaunchIntents]). So the requests inside Jandal go
        // first, and one of the two comes last: the question, or else the app, and then the one that opened before.
        val (apps, inside) = complete.filter { it !in repeats }.partition { intents[it]?.intentName in AppLaunchIntents.LEAVES_APP }
        val last = asks.firstOrNull() ?: apps.firstOrNull { intents[it]?.intentName == before } ?: apps.firstOrNull()
        val run = (inside.take(RouteResult.Clauses.MAX_CLAUSES) + listOfNotNull(last)).take(RouteResult.Clauses.MAX_CLAUSES)
        val held = parts.indices - run.toSet() - repeats
        if (run.size == 1 && held.isEmpty()) return null
        if (run.isEmpty()) return null
        return RouteResult.Clauses(
            input = text,
            clauses = run.map { RouteResult.Clauses.Clause(parts[it], withoutSaves(parts[it], results[it])) },
            handOff = null,
            skipped = if (held.isEmpty()) emptyList() else listOf(notDoneLine(held.map { parts[it].trimEnd('.', '!', '?', ' ') })),
        )
    }

    /** A clause that the router reads but can't run, so the model answers it beside the commands that run. */
    private fun leftToModel(part: String): Boolean = RouterFrames.isRemindThat(part) || RouterFrames.isMessageForModel(part) || isCallMe(part)

    /**
     * #2918: "Remember my shed code is 4417. That is set to cancel the alarm." says what the code is for: the second sentence belongs to
     * the save before it, and the command in it does not run. [parts] are the clauses of [text].
     */
    private fun withPurposes(text: String, parts: List<String>): List<String> {
        if (parts.size < 2 || parts.none { RouterClauses.isPurposeStatement(it) }) return parts
        val kept = mutableListOf<String>()
        var start = 0
        var end = 0
        for (part in parts) {
            val at = text.indexOf(part, end)
            end = at + part.length
            val whole = text.substring(start, end)
            if (kept.isNotEmpty() && RouterClauses.isPurposeStatement(part) && isMemorySave(routeSingle(kept.last())) && isMemorySave(routeSingle(whole))) {
                kept[kept.lastIndex] = whole
            } else {
                kept += part
                start = at
            }
        }
        return kept
    }

    /**
     * #2918: "Forget about the reminder and set an alarm for 7am": only the classifier knows the first clause, so the model gets it after
     * the alarm. It must not save what the user asks to forget. Everything else it may do stays as it was.
     */
    private fun withoutSaves(part: String, result: RouteResult): RouteResult =
        if (result !is RouteResult.ClassifierMatch || !ForgetWording.opensRequest(part)) result
        else RouteResult.FallThrough(input = part, framedIntents = setOf(FramedTurnGate.SAVE_MEMORY_SKILL))

    /**
     * "Remember my gate code is 7719. My shed code is 3302. My dog is called Max.": alone, "My shed code is 3302." is no request to save
     * (#2981), and one such clause made the router refuse the whole turn. After an explicit save it is asked for, unless a save is taken back.
     */
    private fun withAskedCodes(parts: List<String>, results: List<RouteResult>): List<RouteResult> {
        val save = parts.indices.firstOrNull { RouterClauses.isExplicitSave(parts[it]) && isMemorySave(results[it]) } ?: return results
        if (parts.any { RememberTurn.takeBack(it) != null }) return results
        return parts.zip(results).mapIndexed { at, (part, result) ->
            val isCode = at > save && result is RouteResult.FallThrough && RouterClauses.isStatement(part) && UnaskedSecrets.isIn(part)
            if (isCode) routeSingle("remember $part").takeIf(::isMemorySave) ?: result else result
        }
    }

    // #2581 — "forget that …", "forget what I said about …" and "delete the memory about …" name a saved memory. The
    // forget_memory intent finds it and asks for a yes before anything is deleted. A lead of "don't", "I" or "it" never
    // matches: these phrases need "that", "what I said about" or "the memory about" right after the verb. Other wordings are
    // read by ForgetWording (#3040). The important dates list keeps its removal rule.
    // #2582 — "forget what I said about the timer" is explicit memory phrasing too.
    private val EXPLICIT_MEMORY_ABOUT_RE = Regex("""\b(?:the\s+memory\s+about|what\s+i\s+said\s+about)\b""", RegexOption.IGNORE_CASE)
    private val FORGET_MEMORY_RE = Regex(
        """^(?:kia\s+ora[,]?\s+)?(?:jandal[,]?\s+)?(?:forget\s+(?:that|what\s+i\s+said\s+about|everything\s+i\s+(?:told|said)\s+(?:you\s+)?about)|(?:forget|remove|delete|erase)\s+the\s+memory\s+about)\s+(\S.*?)\s*[.!?]*$""",
        RegexOption.IGNORE_CASE,
    )

    // #2850 — "add <item>" with one to four plain words and no list named. See the hook in routeUnguarded.
    private val BARE_LIST_ITEM_ADD_RE = Regex(
        """^add\s+(?!.*\b(?:as\s+(?:a\s+|an\s+|the\s+)?(?:contacts?|friends?|people|person)|""" +
            """minutes?|mins?|hours?|hrs?|seconds?|secs?|days?|weeks?|""" +
            """spotify|wi-?fi|bluetooth|volume|home\s+screen|shortcuts?|photos?|camera|torch|flashlight|brightness|hotspot|""" +
            """airplane|dnd|notifications?|settings?|ringtone|wallpaper|keyboard|youtube|netflix|maps|gallery|calculator|""" +
            """apps?|widgets?|contacts?|location|gps|nfc|vpn|mobile\s+data|data|alarms?|timers?)\b)""" +
        """(?!(?:a|an|the|my|some|another|it|that|this|them|these|those|me|us|you|to|on|in|up|together|note|notes|memory|contact|""" +
            """event|events|meeting|appointment|calendar|alarm|alarms|timer|timers|reminder|reminders|task|app|apps|number|numbers|""" +
            """item|items|list|lists|time|today|tomorrow|tonight)\b)[a-z][a-z'’-]*(?:\s+(?!(?:to|on|in|for|at|from|with|and|or|then|up|please)\b)[a-z][a-z'’-]*){0,3}\s*[.!?]*$""",
        RegexOption.IGNORE_CASE,
    )

    // #2838 — "forget my test pet's name", "forget my dog" and "forget what my test pet is called" name a saved memory by a
    // possessive noun phrase. The phrase's own name words ("'s name", "is called", "is") are not part of the memory's query.
    // "maiden name" keeps its "name": it is the memory itself.
    private val FORGET_POSSESSIVE_RE = Regex(
        """^(?:kia\s+ora[,]?\s+)?(?:jandal[,]?\s+)?forget\s+(?:what\s+)?(my\s+\S.*?)\s*[.!?]*$""",
        RegexOption.IGNORE_CASE,
    )
    private val FORGET_POSSESSIVE_TAIL_RE = Regex(
        """\s+(?:(?:is|are|was|were)\s+)?called$|\s+(?:is|are|was|were)$|['’]s\s+(?:name|nickname)$""",
        RegexOption.IGNORE_CASE,
    )
    private val FORGET_POSSESSIVE_NAMED_RE = Regex("""^my\s+\S""", RegexOption.IGNORE_CASE)
    // A joiner that takes a command verb next ("and set", ", then cancel"): a joined request, never a memory. "mum and dad's
    // anniversary" has no verb after its "and", so it is a name.
    private val FORGET_POSSESSIVE_JOINED_COMMAND_RE by lazy {
        Regex("""(?:[,;]|\b(?:and|then|but|or))\s+(?:$FORGET_COMMAND_VERBS)\b""", RegexOption.IGNORE_CASE)
    }
    // A command verb that starts the noun phrase and takes its object ("my set an alarm", "my cancel the timer"). A verb with
    // no object after it is a noun: "my lock code", "my book club day", "my switch password".
    private val FORGET_POSSESSIVE_COMMAND_START_RE by lazy {
        Regex("""^my\s+(?:$FORGET_COMMAND_VERBS)\s+(?:a|an|the|my|some|to|me|\d)\b""", RegexOption.IGNORE_CASE)
    }
    // Objects that are not a saved memory: a clock item ("my 7 am alarm"), a list or calendar, a schedule, task or plan that is
    // the whole phrase ("my tasks", "my plans for tomorrow"), and a conversational item ("my last message", "my request").
    private val FORGET_POSSESSIVE_OBJECT_RES = listOf(
        Regex("""\b(?:alarms?|timers?|reminders?|countdowns?)$""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:lists?|calendars?|appointments?|events?|meetings?)\b""", RegexOption.IGNORE_CASE),
        Regex(
            """^my\s+(?:tasks?|todos?|to-dos?|notes|schedules?|plans?|agendas?)(?:\s+(?:for|today|tomorrow|this|next|on)\b.*)?$""",
            RegexOption.IGNORE_CASE,
        ),
        Regex("""\b(?:messages?|msgs?|questions?|requests?|repl(?:y|ies))\b""", RegexOption.IGNORE_CASE),
    )

    /** True when a possessive phrase is a conversational or schedule object, not a saved memory (#2838 review). */
    private fun possessiveObjectVetoed(phrase: String): Boolean = FORGET_POSSESSIVE_OBJECT_RES.any { it.containsMatchIn(phrase) }

    /** The memory query of a possessive forget ("my test pet"), or null when [phrase] names no possession (#2838). */
    private fun possessiveForgetQuery(phrase: String): String? {
        val query = ForgetWording.withoutTail(phrase.trim()).replace(FORGET_POSSESSIVE_TAIL_RE, "").trim()
        return query.takeIf { FORGET_POSSESSIVE_NAMED_RE.containsMatchIn(it) }
    }

    // #2581 — a forget phrase whose remainder is a command, a conversational object or a date-list/timer rule is not a
    // memory request: it falls through to the normal routing, as before. Verbs and connectors are checked at the start
    // and after "and"/"then", so "I live in Auckland and set an alarm" is vetoed too.
    private val FORGET_COMMAND_VERBS =
        "set|setting|play|add|remind|call|text|send|open|turn|start|stop|cancel|create|book|schedule|navigate|take|show|tell|" +
            "what|whats|how|when|where|why|who|remember|note|save|delete|remove|find|check|read|dial|message|launch|" +
            "switch|enable|disable|toggle|convert|calculate|translate|search|unlock|lock"
    private val FORGET_CONNECTOR_START_RE = Regex("""^(?:and|or|then|but)\b""", RegexOption.IGNORE_CASE)
    private val FORGET_COMMAND_START_RE = Regex("""^(?:$FORGET_COMMAND_VERBS)\b""", RegexOption.IGNORE_CASE)
    private val FORGET_AND_COMMAND_RE = Regex("""(?:\b(?:and|then|but)|[,;])\s+(?:$FORGET_COMMAND_VERBS)\b""", RegexOption.IGNORE_CASE)
    private val FORGET_CONVERSATIONAL_RE = Regex(
        """^(?:one|ones|idea|question|answer|day|thing|that|this|it|last|never\s*mind|i\s+asked|i\s+said|i\s+told)\b""",
        RegexOption.IGNORE_CASE,
    )
    // "forget that song / list / event …" names a thing, not a saved memory: it falls through as before.
    private val FORGET_GENERIC_OBJECT_RE = Regex(
        """^(?:(?:last|first)\s+)?(?:songs?|events?|lists?|things?|ones?|stuff|bits?|parts?|questions?|ideas?|appointments?|calendar\s+events?)$""",
        RegexOption.IGNORE_CASE,
    )
    private val FORGET_RULE_OBJECT_RE = Regex(
        """\bimportant\s+(?:dates?|days?)\b""",
        RegexOption.IGNORE_CASE,
    )
    // "forget that alarm at 7", "forget that my timer", "forget that reminder about mum" name a clock or reminder, not a
    // memory. A remainder that states a fact ("my reminder app is Todoist") is a memory and is not vetoed.
    private val FORGET_RULE_START_RE = Regex(
        """^(?:(?:my|the|that|this)\s+)?(?:alarms?|timers?|reminders?)\b(?!.*\b(?:is|are|was|were|called|named)\b)""",
        RegexOption.IGNORE_CASE,
    )
    // "I want a timer for 5 minutes" is a request that falls through to the timer command, not a memory.
    private val FORGET_FIRST_PERSON_REQUEST_RE = Regex(
        """^(?:i\s+(?:want|need)|i(?:\s+would|'?d|’d)\s+like)\s+(?:(?:a|an|to\s+set\s+(?:a|an)|to)\s+)?(?:alarms?|timers?|reminders?)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** A command after a full stop, which [FORGET_AND_COMMAND_RE] does not read. */
    private val FORGET_THEN_COMMAND_RE = Regex("""[.!?]\s+(?:please\s+)?(?:$FORGET_COMMAND_VERBS)\b""", RegexOption.IGNORE_CASE)

    /** True when [clause] is a command that this router runs on the phone: a timer, a call, a text, a list item, a memory to save. Not a question. */
    fun isDeviceCommand(clause: String): Boolean {
        if (SAVE_FACT_RE.containsMatchIn(clause)) return true
        if (!RouterClauses.hasHead(clause)) return false
        return when (val result = route(clause)) {
            is RouteResult.RegexMatch -> !result.intent.intentName.startsWith("get_") && result.intent.intentName != "forget_memory"
            is RouteResult.NeedsSlot -> true
            else -> false
        }
    }

    /**
     * A fact to save (#3006): "save that …", "note that it's a Toyota", "remember he's called Max", "remember Ana likes green",
     * "remember the green one". Not "I work hard and save every week" or "… and remember names".
     */
    private val SAVE_FACT_RE = Regex(
        """^(?:please\s+)?(?:(?:remember|save|note|make\s+a\s+note|don['’]?t\s+forget|do\s+not\s+forget)\s+that\s+\S""" +
            """|remember\s++(?!(?:when|how|what|where|who|whom|whose|if|whether|why|to)\b)""" +
            """(?:(?:i|he|she|it|they|we)(?:['’]\p{L}+)?\s+\S|(?:(?!(?:i|he|she|it|they|we|you|that|and|or|but|to)\b)[^\s,]+\s+){1,5}?${ForgetMemoryMatcher.STATEMENT_VERB}\s+\S""" +
            """|the\s+(?:[^\s,]+\s+){1,2}one[.!]*$))""",
        RegexOption.IGNORE_CASE,
    )

    /** Two requests to forget in one: "forget Bubbles and forget Rex". */
    private val AND_FORGET_RE = Regex("""(?:\b(?:and|then|also)|[,;.!?])\s+(?:please\s+)?forget\s+\S""", RegexOption.IGNORE_CASE)

    /** "our plans for tomorrow" is as little a memory as "my plans for tomorrow". */
    private val OTHER_OWNER_RE = Regex("""^(?:our|his|her|their)\s+""", RegexOption.IGNORE_CASE)

    /** "I want to forget my ex": the user speaks of their own forgetting. [lead] is [input] without its leads. */
    private fun isOwnForgetting(input: String, lead: String): Boolean =
        lead.startsWith("forget", ignoreCase = true) && input.trim().removeSuffix(lead).trim().endsWith(" to", ignoreCase = true)

    /**
     * #3040, #2958 — a forget request in any other wording ([ForgetWording]), with the same vetoes as "forget that …". A
     * command joined to it is framed, so nothing runs. Null leaves the text to the patterns after it, as before.
     */
    private fun anyWordingForgetRoute(trimmed: String): RouteResult? {
        val request = ForgetWording.read(trimmed) ?: return null
        val query = request.query
        if (request.kind == ForgetWording.Kind.EVERYTHING) {
            return RouteResult.RegexMatch(MatchedIntent(intentName = "forget_memory", params = mapOf("query" to query), source = "regex"))
        }
        if (AND_FORGET_RE.containsMatchIn(query)) return RouteResult.FallThrough(input = trimmed, frame = FallThroughFrame.UnsafeClauses)
        if (FORGET_AND_COMMAND_RE.containsMatchIn(query) || FORGET_THEN_COMMAND_RE.containsMatchIn(query)) {
            // "Forget Spotify, play it on YouTube" is no forget request: a name with a command keeps its route.
            return if (request.kind == ForgetWording.Kind.NAME) null else RouteResult.FallThrough(input = trimmed, frame = FallThroughFrame.UnsafeClauses)
        }
        if (request.kind == ForgetWording.Kind.POSSESSION && !request.explicit &&
            possessiveObjectVetoed(OTHER_OWNER_RE.replace(query, "my "))
        ) return null
        if (forgetMemoryQueryVetoed(query, request.explicit)) return null
        return RouteResult.RegexMatch(MatchedIntent(intentName = "forget_memory", params = mapOf("query" to query), source = "regex"))
    }

    /** True when [query] (the phrase after "forget that …") must not become a forget_memory request. */
    private fun forgetMemoryQueryVetoed(query: String, explicitMemory: Boolean): Boolean {
        if (ForgetMemoryMatcher.tokens(query).isEmpty()) return true
        if (FORGET_CONNECTOR_START_RE.containsMatchIn(query)) return true
        if (FORGET_COMMAND_START_RE.containsMatchIn(query)) return true
        if (FORGET_AND_COMMAND_RE.containsMatchIn(query)) return true
        if (FORGET_CONVERSATIONAL_RE.containsMatchIn(query)) return true
        if (FORGET_RULE_OBJECT_RE.containsMatchIn(query)) return true
        // "delete the memory about the alarm" names a memory outright, so the clock and reminder checks do not apply.
        if (!explicitMemory && FORGET_RULE_START_RE.containsMatchIn(query.trim())) return true
        if (!explicitMemory && FORGET_FIRST_PERSON_REQUEST_RE.containsMatchIn(query.trim())) return true
        if (FORGET_GENERIC_OBJECT_RE.containsMatchIn(query.trim())) return true
        // The remainder is not routed here (#2636, frame 8): a command head is vetoed above, and the rest is a memory.
        return false
    }

    /**
     * Coordinator ruling (#2632): smart_home_on/off never takes a device that names a timer, alarm or countdown, and
     * the device never begins with a command verb ("shut the timer off" would otherwise turn off a device called
     * "the timer"). Such a match falls through, as it did before the lead step.
     */
    private fun guardSmartHomeTarget(input: String, result: RouteResult): RouteResult {
        if (result !is RouteResult.RegexMatch) return result
        val name = result.intent.intentName
        if (name != "smart_home_off" && name != "smart_home_on") return result
        val rawDevice = result.intent.params["device"]?.trim().orEmpty()
        // #2742: "make sure the lights are off" gives the device "lights". Any other "make sure" shape goes to the model.
        if (rawDevice.startsWith("make sure", ignoreCase = true)) {
            val device = MAKE_SURE_DEVICE_RE.matchEntire(rawDevice)?.groupValues?.get(1)?.trim().orEmpty()
            if (device.isEmpty() || SMART_HOME_JOINED_DEVICE_RE.containsMatchIn(device)) return RouteResult.FallThrough(input = input.trim())
            return RouteResult.RegexMatch(result.intent.copy(params = result.intent.params + ("device" to device)))
        }
        // #2815: a device name that joins two devices with "and" ("kitchen and lounge lights", "lights in the living and dining room")
        // falls through everywhere. The router keeps no configured device list, so such a name is never read as one device.
        if (SMART_HOME_JOINED_DEVICE_RE.containsMatchIn(rawDevice)) return RouteResult.FallThrough(input = input.trim())
        if (SMART_HOME_TIMER_DEVICE_RE.containsMatchIn(rawDevice) || SMART_HOME_VERB_DEVICE_RE.containsMatchIn(rawDevice)) {
            return RouteResult.FallThrough(input = input.trim())
        }
        return result
    }

    /**
     * #2815: a media title that starts with a device verb ("play turn on the lights and the fan by someone") is a title, not a
     * device action. It plays as play_media with the title as the query, and no device intent runs. Other "play ... by ..."
     * titles (call me maybe, set fire to the rain) route as they did before.
     */
    private fun playDeviceTitle(input: String, result: RouteResult): RouteResult {
        val match = PLAY_DEVICE_TITLE_RE.matchEntire(input.trim()) ?: return result
        val device = (result as? RouteResult.RegexMatch)?.intent?.intentName?.startsWith("smart_home") == true
        if (!device && result !is RouteResult.FallThrough) return result
        val params = linkedMapOf("query" to match.groupValues[1].trim(), "artist" to match.groupValues[2].trim())
        return RouteResult.RegexMatch(MatchedIntent(intentName = "play_media", params = params))
    }

    /** #2951: true when the dev route (no statement join) refuses [input] with an unsafe-clauses fall-through. */
    private fun devRefusesTurn(input: String): Boolean {
        val dev = runCatching { routeClausesUnchecked(input, allowStatementJoin = false) }.getOrNull() ?: routeSingle(input)
        return dev is RouteResult.FallThrough && dev.frame == FallThroughFrame.UnsafeClauses
    }

    /**
     * #2951: the saved text for a save with [head] (the statement before it, as typed) and [content] (the save's own text).
     * A head that opens with it / this / that / these / those / them is put after the fact, so the saved text does not start
     * with a pronoun. Otherwise the head comes first. A capital after a sentence stop is kept ("iPads" is not changed).
     */
    private fun joinStatement(head: String, content: String): String {
        val pronounHead = Regex("^(?:it|this|that|these|those|them)\\b", RegexOption.IGNORE_CASE).containsMatchIn(head)
        if (pronounHead) {
            return "${startSentence(content)}. ${head.trimEnd { it in ".!?;," }}"
        }
        val sentenceEnd = head.last() in ".!?"
        return "$head ${if (sentenceEnd) startSentence(content) else content}"
    }

    private fun startSentence(text: String): String =
        if (text.length > 1 && text[1].isUpperCase()) text else text.replaceFirstChar { it.uppercaseChar() }

    /** A statement clause with no command head ("can't sleep", "I'm tired"): main routes it with the rest, so it is not a fall-through clause. */
    private val STATEMENT_CLAUSE_RE = Regex(
        """\b(?:can['’]?t|cannot|won['’]?t|don['’]?t|isn['’]?t|i['’]?m|i\s+am|i['’]?ve|it['’]?s)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Not the stop of "7 a.m. and". */
    private val SENTENCE_STOP_RE = Regex("""(?:[?!]|[^m]\.|[^.]m\.)\s+\S""", RegexOption.IGNORE_CASE)

    private val SELF_CORRECTION_CLAUSE_RE = Regex("""^\s*(?:actually|i\s+mean|sorry|scratch\s+that|make\s+that)\b""", RegexOption.IGNORE_CASE)

    /**
     * #2815 (Opus round 2): a play query that joins a device or dim command ("play music and dim the lights") is not one
     * title. The whole turn falls through, as for any clause that cannot run, so the query is not garbled.
     */
    private fun playJoinedQuery(input: String, result: RouteResult): RouteResult {
        val query = (result as? RouteResult.RegexMatch)?.intent?.takeIf { it.intentName == "play_media" }
            ?.params?.get("query") ?: return result
        return if (PLAY_JOINED_COMMAND_RE.containsMatchIn(query)) RouteResult.FallThrough(input = input.trim()) else result
    }

    /**
     * #2819: the command words that join a play request. "tell" and "show" are common title words ("kiss and tell", "show and
     * tell"), so they never join a play request. Every other command head does.
     */
    private val PLAY_JOIN_HEAD =
        "dim|set|setting|cancel|cancelling|stop|stopping|delete|remove|clear|dismiss|add|create|make|start|book|schedule|" +
            "remind|text|send|call|play|turn|switch|enable|disable|save|note|write|reset|pause|end|ring|dial|message|" +
            "email|open|navigate|wake|lock|unlock|find|check|get\\s+rid|${RouterClauses.TRIP_HEAD}"

    private val PLAY_JOINED_COMMAND_RE = Regex("""\b(?:and|then)\s+(?:then\s+)?(?:$PLAY_JOIN_HEAD)\b""", RegexOption.IGNORE_CASE)

    private val PLAY_START_RE = Regex("""^play\b""", RegexOption.IGNORE_CASE)

    /** #2819: true when the request starts with "play" and a command word joins it ("play music and turn on the lights"). */
    private fun playJoinedToCommand(input: String): Boolean {
        val text = RouterLeads.strip(input).text.trim()
        return PLAY_START_RE.containsMatchIn(text) && PLAY_JOINED_COMMAND_RE.containsMatchIn(text)
    }

    private val PLAY_DEVICE_TITLE_RE = Regex(
        """^play\s+((?:turn|switch)\s+(?:on|off)\b.*?)\s+by\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** #2811: an add_reminder whose item carries a timer command ("... and set a timer for 10 minutes") falls through, never runs garbled. */
    private fun guardReminderItem(input: String, result: RouteResult): RouteResult {
        val intent = when (result) {
            is RouteResult.RegexMatch -> result.intent
            is RouteResult.NeedsSlot -> result.intent
            else -> return result
        }
        if (intent.intentName != "add_reminder") return result
        if (RouterFrames.joinedTimerItem(intent.params["item"].orEmpty())) return RouteResult.FallThrough(input = input.trim())
        // #3035: "call mum before the shop shuts at 5:30": the time is the shop's. The reminder keeps every word and asks for its own.
        if ("time" !in intent.params) return result
        val whole = ReminderItemTime.wholeItem(input, intent.params["item"].orEmpty()) ?: return result
        val day = intent.params.filterKeys { it == "day" || it == "day_cue" }.takeIf { ReminderItemTime.isDaySaid(input, it["day"]) }.orEmpty()
        val params = mapOf("item" to whole) + day
        val timeSlot = missingRequiredSlot(slotContract("add_reminder"), params) ?: return result
        return RouteResult.NeedsSlot(MatchedIntent(intentName = "add_reminder", params = params), timeSlot)
    }

    private val SMART_HOME_JOINED_DEVICE_RE = Regex("""\band\b""", RegexOption.IGNORE_CASE)

    /** #2742: a "make sure <thing> is/are" device, with the lead and the state word stripped. */
    private val MAKE_SURE_DEVICE_RE = Regex("""^make\s+sure\s+(?:(?:the|my|that|this)\s+)?(.+?)\s+(?:is|are)$""", RegexOption.IGNORE_CASE)

    /**
     * #2742 (round 3): a device clause with a joined object list, anchored to the START of a clause after any leads:
     * "turn on the torch and the lights", "switch off the tv and the lights", "put the heater and fan on", "make sure the
     * lights and the fan are off". A verb inside a label or purpose ("set a timer to turn off the oven and the hob") is not
     * a device clause. An alarm or timer object is not a device ("turn off the alarm and go back to sleep"). A tail that
     * opens with a command verb ("turn on the fan and call mum") is not an object either. ICU-safe: no lookbehind, no
     * inline flags, no possessive quantifiers.
     */
    private val JOINED_DEVICE_CLAUSE_RE = Regex(
        """^(?:(?:please|can\s+you|could\s+you|would\s+you|will\s+you|hey|ok|okay|jandal|just|and|then|also)\s*,?\s+)*""" +
            """(?:""" +
            """(?:turn|switch|put|shut)\s+(?:on\s+|off\s+)?""" +
            """(?!(?:(?:the|my|that|this)\s+)?(?:alarms?|timers?|reminders?)\b)""" +
            """(?:(?:the|my|that|this)\s+)?\w+(?:\s+\w+)?\s+and\s+""" +
            """(?!(?:call|text|message|remind|set|add|open|play|send|take|tell|ring|check|start|stop|cancel|find|search|book|""" +
            """dial|note|remember|navigate|show|read|write|email|buy|get|wake|snooze|delete|create|convert|calculate|""" +
            """translate|pay|order|remove|save|forget|mute|unmute|lock|unlock|turn)\b)""" +
            """(?:(?:the|my|that|this|a|an)\s+)?\w+""" +
            """|make\s+sure\s+(?:(?:the|my)\s+\w+(?:\s+\w+)?\s+and\s+(?:the|my)\s+\w+""" +
            """|(?:the|my)\s+[\w ]+?\s+(?:is|are)\s+(?:on|off)\s+and\s+(?:the|my)\s)""" +
            """)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * #2742 review (round 2, narrowed in round 3): a joined device list never half-runs. When a clause of the turn is a device
     * clause with a joined object list, and the route the turn would take is not a payload intent, the whole turn falls
     * through, so a device clause followed by another command ("... then set a timer") drops nothing. The check runs on each
     * clause from the splitter, not on the whole turn. A payload keeps its route.
     */
    private fun isJoinedDeviceList(input: String, result: RouteResult): Boolean {
        val name = when (result) {
            is RouteResult.RegexMatch -> result.intent.intentName
            is RouteResult.NeedsSlot -> result.intent.intentName
            else -> return false
        }
        // A payload intent (a text, note, memory, reminder, list item or email) keeps the dictated words.
        if (name in PAYLOAD_OUTPUT_INTENTS || name == "send_email") return false
        // The whole turn is anchored too: the splitter cuts "turn on the light and close the blinds" at "and close".
        if (JOINED_DEVICE_CLAUSE_RE.containsMatchIn(input.trim())) return true
        return RouterClauses.split(input.trim()).any { JOINED_DEVICE_CLAUSE_RE.containsMatchIn(it.trim()) }
    }

    /** Intents that a payload frame itself produces (a reminder, a list or memory entry, a draft). They never count as a run. */
    private val PAYLOAD_OUTPUT_INTENTS = setOf("add_reminder", "add_to_list", "save_memory", "save_important_date", "create_note", "send_sms", "forget_memory")

    /**
     * ADR 0023 PR (a), #2638. Owner decision, 18 Dec 2026 (PR #2719 review): the only change to routing is this block. A
     * command inside a payload clause never runs. When main would run (or open a slot for) an intent that a payload
     * clause's embedded text also routes to, the whole input falls through with UnsafeClauses. Every other input keeps
     * main's routing. A clock or calendar request inside a remember or remind payload still runs (owner ruling D3).
     */
    private fun payloadCommandBlock(input: String, main: RouteResult): RouteResult? {
        if (frameBypass()) return null
        val intent = (main as? RouteResult.RegexMatch)?.intent ?: (main as? RouteResult.NeedsSlot)?.intent ?: return null
        val name = intent.intentName
        if (name in PAYLOAD_OUTPUT_INTENTS) return null
        val text = RouterLeads.strip(input).text.trim()
        val blocked = RouterClauses.split(text).any { clause ->
            payloadTails(clause).any { tail ->
                val read = guardSmartHomeTarget(tail, routeUnguarded(tail, regexOnly = true))
                val embedded = (read as? RouteResult.RegexMatch)?.intent ?: (read as? RouteResult.NeedsSlot)?.intent
                embedded?.intentName == name && !isDirectRequest(tail, name)
            }
        }
        return if (blocked) RouteResult.FallThrough(input = text, frame = FallThroughFrame.UnsafeClauses) else null
    }

    /** The text a payload clause holds for a frame: the remind task, the remember or don't-forget task, a note, a message body. */
    private fun payloadTails(clause: String): List<String> {
        val text = clause.trim()
        return buildList {
            // "make sure we cancel the alarm": the task after "make sure I/we/you" is a payload, never a command (PR #2730).
            MAKE_SURE_TAIL_RE.matchEntire(text)?.let { add(it.groupValues[1].trim()) }
            RouterFrames.remindClause(text)?.let { add(it.payload) }
            RouterFrames.rememberTo(text)?.let { add(it.payload) }
            RouterFrames.noteContent(text)?.let { add(it) }
            RouterFrames.rememberThatContent(text)?.let { add(it) }
            (RouterFrames.messageFrame(text) as? RouterFrames.MessageFrame.Draft)?.let { add(it.body) }
        }
    }

    private val MAKE_SURE_TAIL_RE = Regex("^make\\s+sure\\s+(?:i|we|you)\\s+(.+)$", RegexOption.IGNORE_CASE)

    /** D3: a remember or remind task that starts with a clock or calendar verb is a direct request, and it runs. */
    private fun isDirectRequest(tail: String, name: String): Boolean =
        (name in CLOCK_REQUEST_INTENTS && RouterFrames.startsWithClockVerb(tail)) ||
            (name == "create_calendar_event" && RouterFrames.startsWithCalendarVerb(tail))

    private val BARE_NOTE_HEAD_RE = Regex(
        """(?:(?:take|make|write|save|add|create)\s+(?:a\s+|an\s+)?)?(?:note|memory)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Routes the lead-stripped copy first, sign-offs kept, so a trailing word that is content ("play the album Sorry")
     * keeps its intent and values. Only when that copy gives no command (fall-through, or a non-slot result) is the
     * sign-off-stripped copy routed, so "turn the lamp on ta" still runs.
     */
    private fun keepsPayloadWords(lead: String): Boolean =
        FORGET_MEMORY_RE.matchEntire(lead.trim()) != null || NOTE_OR_MEMORY_HEAD_RE.containsMatchIn(lead.trim()) ||
            RouterClauses.split(lead).any { payloadTails(it).isNotEmpty() }

    /** A note or memory is dictation (#2652 round 2): its words, sign-offs included, are kept as said. */
    private val NOTE_OR_MEMORY_HEAD_RE = Regex(
        """^(?:note(?:\s+to\s+self)?\s*[:,]?\s+|make\s+a\s+note\s|remember\s+that\s|save\s+a\s+memory\s|note\s+that\s)""",
        RegexOption.IGNORE_CASE,
    )

    private fun routeWithValues(input: String): RouteResult {
        val lead = RouterLeads.strip(input).text
        if (isOwnForgetting(input, lead)) return RouteResult.FallThrough(input = input.trim())
        // ADR-0023 step 1 (#2788): trailing politeness ("thanks", "thank you", "please") is not part of a value. A payload
        // (a message body, a note, a reminder task, a forgotten memory) keeps its words, so the politeness strip skips it.
        val stripped = RouterLeads.stripTrailingPolite(lead)
        // A note or memory whose whole content is the polite phrase keeps it: "note thank you" is the content "thank you".
        val body = if (keepsPayloadWords(lead) || BARE_NOTE_HEAD_RE.matches(stripped.trim())) stripReminderSignOff(lead) else stripped
        val valued = routeUnguarded(body, stripTrailing = false)
        if (valued is RouteResult.RegexMatch || valued is RouteResult.NeedsSlot) {
            return endSlotsAtBoundary(valued, endsWithSignOff = RouterLeads.stripTrailingSignOffs(lead) != lead)
        }
        return routeUnguarded(input)
    }

    /**
     * Slot params that name a thing, and their values end where the content ends (`pattern:slot_boundary`, #2657):
     * - `device`: the smart-home device (smart_home_on / smart_home_off).
     * - `location`: the place of a weather or time question.
     * - `label`: an alarm or timer label, and an important-date label (save_important_date / remove_important_date).
     * Dictated text (message bodies, memory and note text, call contacts, media queries, list and reminder items) is not
     * listed, so it keeps the user's words. A label that really ends in a sign-off word loses it (accepted trade-off).
     */
    private val SLOT_BOUNDARY_PARAMS = setOf("device", "location", "label")

    /**
     * pattern:signoff (#2652): a reminder item keeps its words, but a trailing sign-off is not
     * content. "remind me to call mum cheers" is the item "call mum", and "save a memory that I like jazz mate" is "I like jazz".
     * Only the trailing sign-off token goes ([RouterLeads.stripTrailingSignOffs] with its binding guard). A message body is
     * not listed, so "tell Sam thanks" keeps its words.
     */
    private val SIGN_OFF_PARAMS = setOf("item")

    /** A true sign-off at the end of a reminder item (#2652, round 2): cheers, ta, thanks, thank you, eh or mate. */
    private val ITEM_SIGN_OFF_RE = Regex("""(?:^|\s)(?:thank\s+you|thanks|cheers|mate|eh|ta)\s*[.!?]*$""", RegexOption.IGNORE_CASE)

    /** A messaging or speech verb anywhere in the payload: the words after it are its object, so a sign-off there is content. call and ring are not speech verbs (owner ruling, round 2). */
    private val ITEM_SIGN_OFF_VERB_RE = Regex(
        """\b(?:text|message|tell|say|wish|thank|email)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** "so", "I'm" or "I am" before the token: a sentence, not a sign-off ("I'm so sorry"). */
    private val ITEM_SIGN_OFF_BEFORE_RE = Regex("""(?:\bso|\bi['’]m|\bi\s+am)\s*$""", RegexOption.IGNORE_CASE)

    /** Words that bind the token to what comes before it ("for my mate", "the ta"). */
    private val ITEM_SIGN_OFF_BINDING = setOf("my", "for", "the", "a", "an", "of", "with", "to", "and", "your", "his", "her", "our", "their", "is", "was")

    /** A reminder head, with its optional "to", before the task (#2652 round 2). */
    private val REMIND_HEAD_PREFIX_RE = Regex(
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\s+(?:to\s+)?""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The reminder's sign-off is removed before the valued route reads the task, so a day after the task still reads as a day
     * ("remind me to ring Dave tomorrow cheers" is the item "ring Dave" on tomorrow). The same guards as [stripItemSignOff] run
     * on the task after the head; other text is returned unchanged.
     */
    private fun stripReminderSignOff(lead: String): String {
        val head = REMIND_HEAD_PREFIX_RE.find(lead) ?: return lead
        val tail = lead.substring(head.range.last + 1)
        val stripped = stripItemSignOff(tail)
        return if (stripped == tail) lead else lead.substring(0, head.range.last + 1) + stripped
    }

    /**
     * The conservative item strip (#2652, round 2). It removes one true sign-off at the end of a reminder item, and only when
     * the item has no messaging or speech verb, no "so" / "I'm" / "I am" before it, no binding word before it, and at least
     * two words before it. "call mum cheers" keeps "cheers" (a verb is present). "visit mate" keeps "mate" (its only object).
     */
    private fun stripItemSignOff(item: String): String {
        if (ITEM_SIGN_OFF_VERB_RE.containsMatchIn(item)) return item
        val match = ITEM_SIGN_OFF_RE.find(item) ?: return item
        val before = item.substring(0, match.range.first).trim()
        val words = before.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (words.size < 2) return item
        if (ITEM_SIGN_OFF_BEFORE_RE.containsMatchIn(before)) return item
        if (words.last().lowercase().trimEnd(',') in ITEM_SIGN_OFF_BINDING) return item
        return before.ifEmpty { item }
    }

    /**
     * pattern:slot_boundary (ADR-0023 step 4, slot, #2657): a trailing sign-off or filler is not part of a named slot value.
     * The valued copy keeps sign-offs so content words stay (see [routeWithValues]), so this drops only a trailing
     * sign-off from the listed params, with the [RouterLeads] word list and binding guard. "turn on the garage lights cheers"
     * gives device "garage lights". The text the user said, and every other param, is unchanged.
     */
    private fun endSlotsAtBoundary(result: RouteResult, endsWithSignOff: Boolean): RouteResult {
        val intent = when (result) {
            is RouteResult.RegexMatch -> result.intent
            is RouteResult.NeedsSlot -> result.intent
            else -> return result
        }
        if (intent.params.keys.none { it in SLOT_BOUNDARY_PARAMS || (endsWithSignOff && it in SIGN_OFF_PARAMS) }) return result
        val ended = intent.params.mapValues { (key, value) ->
            // Only when the utterance itself ends in a sign-off: "add big cheers to the shopping list" keeps its item.
            if (key in SIGN_OFF_PARAMS) return@mapValues if (endsWithSignOff) stripItemSignOff(value) else value
            if (key !in SLOT_BOUNDARY_PARAMS) return@mapValues value
            val stripped = RouterLeads.stripSlotBoundarySignOffs(value)
            // The weather location was cleaned of its time words before the sign-off was removed ("Auckland tomorrow cheers").
            // Clean it again, and keep the value if that would leave nothing.
            val retimed = if (intent.intentName == "get_weather" && stripped != value) {
                stripWeatherTemporal(stripped).takeIf { it.isNotBlank() } ?: stripped
            } else {
                stripped
            }
            retimed
        }
        if (ended == intent.params) return result
        val endedIntent = intent.copy(params = ended)
        return when (result) {
            is RouteResult.RegexMatch -> result.copy(intent = endedIntent)
            is RouteResult.NeedsSlot -> result.copy(intent = endedIntent)
            else -> result
        }
    }

    /** The contracted risk of [intentName] (LOW when unknown), from the injected registry or the default one. */
    private fun riskOf(intentName: String): IntentRiskLevel =
        (intentContractRegistry ?: defaultContractRegistry).riskLevel(intentName)


    /**
     * Frame 4 "can I X" (owner amendment 17 Dec 2026): the regex read of [payload] when it runs. Null when a capability
     * marker is present, the intent is HIGH or cancel/stop of an alarm or timer, or a clock intent lacks a leading clock verb.
     */
    private fun canIRun(payload: String): RouteResult? {
        if (RouterFrames.hasCapabilityMarker(payload)) return null
        // L1: guarded as route() guards it, so a smart-home target stays a fall-through here and the frame keeps it.
        val read = guardSmartHomeTarget(payload, routeUnguarded(payload, regexOnly = true))
        val intent = (read as? RouteResult.RegexMatch)?.intent ?: (read as? RouteResult.NeedsSlot)?.intent ?: return null
        // Owner ruling 17 Dec 2026: "can I cancel / stop my alarm or timer" runs like the bare command, so cancel intents are
        // not excluded here. HIGH risk still is.
        if (riskOf(intent.intentName) == IntentRiskLevel.HIGH) return null
        if (intent.intentName in CLOCK_REQUEST_INTENTS && !RouterFrames.startsWithClockVerb(payload)) return null
        return read
    }

    /**
     * Clock intents whose task keeps its own time (frame 5): "set an alarm for 7" and "set a timer for 5" name a time
     * that belongs to the task, so the reminder asks its own. Cancel and stop tasks keep their time the same way (see
     * [REMIND_CANCEL_CLOCK_INTENTS], #2745).
     */
    private val REMIND_OWN_TIME_INTENTS = setOf("set_alarm", "set_timer", "add_reminder")


    /** Clock intents that cancel or stop an alarm or timer. They are clock commands too: a trailing "at T" belongs to them (#2745). */
    private val REMIND_CANCEL_CLOCK_INTENTS = setOf("cancel_alarm", "cancel_timer", "cancel_timer_named")


    /**
     * True when an alarm phrase names a day of the month ("the 20th", "on the twentieth", "December 20"). An alarm takes no
     * date, so the set_alarm patterns skip it and the turn falls through to the model (#2736).
     */
    private fun alarmNamesDayOfMonth(match: MatchResult): Boolean = ALARM_DAY_OF_MONTH_RE.containsMatchIn(match.value)

    /** True for an alarm, wake or remind-at phrase that names a day of the month (#2736). */
    private fun alarmWithDateFallsThrough(text: String): Boolean = ALARM_FALLTHROUGH_RE.containsMatchIn(text)

    /**
     * The params of a dated reminder (#2698): the day is the date (its weekday word dropped), the time reads by the
     * bare-hour rule for that day, and a weekday that contradicts the date sets [DAY_CONFLICT_PARAM] with a question.
     */
    private fun datedRemindParams(item: String?, dateRaw: String, timePhrase: String, input: String): Map<String, String> {
        val dateToken = reminderDateToken(dateRaw)
        // "noon" and "midnight" are the clock 12:00 pm and 12:00 am, which the time reader takes as am/pm.
        // A word clock ("seven", "half past seven") reads as its digits, so it takes the same calendar rule as "at 7" (#2737).
        val time = when (timePhrase.trim().lowercase()) {
            "noon" -> "12:00 pm"
            "midnight" -> "12:00 am"
            else -> normalizeClockPhrases(
                DATED_CLOCK_WORD_RE.replace(timePhrase.trim()) { DATED_WORD_DIGITS.getValue(it.value.lowercase()).toString() },
            )
        }
        // "half 5" (#2807) has no time the reminder can read: it asks the time, and keeps the day.
        if (HALF_N_CLOCK_RE.containsMatchIn(time)) {
            return buildMap {
                item?.let { put("item", normalizeReminderItem(it)) }
                put("day", dateToken)
                weekdayConflict(dateRaw)?.let { put(DAY_CONFLICT_PARAM, it) }
            }
        }
        return buildMap {
            item?.let { put("item", normalizeReminderItem(it)) }
            put("day", dateToken)
            putAll(reminderTimeParams(time, dateToken, input))
            weekdayConflict(dateRaw)?.let { put(DAY_CONFLICT_PARAM, it) }
        }
    }

    /**
     * The question when the weekday said with a date is not that date's weekday ("on monday the 5th" in a year where the
     * 5th is a Tuesday), naming the date and the nearest date that the weekday does fall on. Null when they agree, or when
     * the date cannot be read (the handler asks for the date then).
     */
    private fun weekdayConflict(
        dateRaw: String,
        date: LocalDate? = resolveCalendarDate(reminderDateToken(dateRaw), calendarClock()),
    ): String? {
        val lower = dateRaw.lowercase()
        val given = DayOfWeek.entries.firstOrNull { lower.split(Regex("""\s+""")).contains(it.name.lowercase()) } ?: return null
        if (date == null || date.dayOfWeek == given) return null
        val before = date.with(TemporalAdjusters.previous(given))
        val after = date.with(TemporalAdjusters.next(given))
        val alt = if (ChronoUnit.DAYS.between(before, date) <= ChronoUnit.DAYS.between(date, after)) before else after
        val actualName = date.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }
        val givenName = given.name.lowercase().replaceFirstChar { it.uppercase() }
        val dayNo = ordinalOf(date.dayOfMonth)
        // A month said with the date is named in the question, so "the 13th" and "the 13th of February" both read in full.
        val hasMonth = Regex("""\b$REMIND_MONTH\b""", RegexOption.IGNORE_CASE).containsMatchIn(dateRaw)
        fun monthOf(d: LocalDate) = if (hasMonth) " of " + d.month.name.lowercase().replaceFirstChar { it.uppercase() } else ""
        return "The $dayNo${monthOf(date)} is a $actualName. Did you mean $actualName the $dayNo${monthOf(date)}, or " +
            "$givenName the ${ordinalOf(alt.dayOfMonth)}${monthOf(alt)}?"
    }

    /**
     * Frame 5 (ADR 0023, #2615, #2582): a reminder clause, "remind me (at T) to X", "set a reminder (for T) to X",
     * "remember to remind me to X", "don't let me forget to X", with a leading adjunct allowed ("tomorrow remind me to
     * X"). X is never run. A time inside X stays in X when X is a clock command, and the reminder then asks its own time.
     * Null when no remind head starts the clause, or when the task is empty (the older forget rewrites handle that).
     */
    /**
     * #2863: a "remind me" turn with no "to" head (remindClause read nothing). A time and a task are a reminder with the task kept
     * verbatim; a time alone asks the task; a clock or day the router cannot place falls through. Never an alarm.
     */
    private fun remindNoToRoute(clause: String): RouteResult? {
        RouterFrames.remindAtTask(clause)?.let { return remindAtTaskRoute(it, clause) }
        // #2898: an "N to M" clock the router cannot place (a minute the to form refuses) asks the model, never a guessed hour.
        if (RouterFrames.isUnplacedNToMHead(clause)) return RouteResult.FallThrough(input = clause)
        RouterFrames.remindTimeOnly(clause)?.let { return whenItemRoute(it, "", clause) }
        return if (RouterFrames.isRemindClockLead(clause)) RouteResult.FallThrough(input = clause) else null
    }

    private fun remindFrameRoute(clause: String): RouteResult? {
        // #2900: a recurring "N to M" clock has no recurrence slot: it is not guessed as one time.
        if (RouterFrames.isNToMRecurring(clause)) return RouteResult.FallThrough(input = clause)
        // #2900 round 6: a midnight, midday or "in the morning" clock with no task is not read as one (it falls through).
        if (RouterFrames.isNToMJunkClock(clause)) return RouteResult.FallThrough(input = clause)
        // #2907: an "N to M to <task>" to-form whose task joins an alarm or timer command falls through. The guard runs before the
        // spoken-minute head reader, which otherwise takes the clock and drops the command.
        if (RouterFrames.nToMToFormJoinsAlarm(clause)) return RouteResult.FallThrough(input = clause)
        // #2907: "ten to 7 this evening to call mum" is read as its pm clock ("today at 6:50 pm"), the same reminder the digit form gives.
        // A clock the day part does not place, or a task that joins a command, falls through.
        RouterFrames.nToMDayPartClock(clause)?.let { dayPart ->
            return dayPart.canonical?.let { remindFrameRoute(it) } ?: RouteResult.FallThrough(input = clause)
        }
        if (RouterFrames.isBareForgetRemind(clause)) {
            val itemSlot = slotContract("add_reminder")["item"] ?: return null
            return RouteResult.NeedsSlot(MatchedIntent(intentName = "add_reminder", params = emptyMap()), itemSlot)
        }
        // #2737 round 3: "remind me at 5 on the 20th that the bins go out" is a dated reminder, the statement kept verbatim.
        DATED_DATE_THAT_RE.find(clause)?.let { m ->
            val params = datedRemindParams(null, m.groupValues[2], m.groupValues[1], clause).toMutableMap()
            params["item"] = m.groupValues[3].trim().trimEnd('.', '!', '?')
            val intent = MatchedIntent(intentName = "add_reminder", params = params)
            val missing = missingRequiredSlot(slotContract("add_reminder"), params)
            return if (missing != null) RouteResult.NeedsSlot(intent, missing) else RouteResult.RegexMatch(intent)
        }
        // #2694: "remind me in 10 minutes" with no task asks what to remind.
        RouterFrames.relativeRemindBare(clause)?.let { return relativeReminderRoute(null, it, clause) }
        // #2811: a bare-hour range, a spoken minute step to an hour, or a dropped tail after the clock is read here, so the
        // task is never cut at the wrong "to" and the time is never garbled. A head it cannot place falls through.
        if (RouterFrames.garbledClockTail(clause)) return RouteResult.FallThrough(input = clause)
        RouterFrames.cleanReminderHead(clause)?.let { head ->
            val params = linkedMapOf("item" to normalizeReminderItem(head.item))
            head.time?.let { params.putAll(reminderTimeParams(it, null, clause)) }
            val intent = MatchedIntent(intentName = "add_reminder", params = params)
            val missing = missingRequiredSlot(slotContract("add_reminder"), params)
            return if (missing != null) RouteResult.NeedsSlot(intent, missing) else RouteResult.RegexMatch(intent)
        }
        val parts = RouterFrames.remindClause(clause) ?: return remindNoToRoute(clause)
        // #2900: a reminder task that joins an alarm or timer command ("call mum and set an alarm for 6") would drop it: it falls through.
        if (parts.whenText != null && RouterFrames.joinedAlarmOrTimer(parts.payload)) return RouteResult.FallThrough(input = clause)
        // #2900 round 2: a timed reminder whose task still holds a day word ("at 5 to 6 to call mum on Thursday") falls through.
        if (parts.clock != null && RouterFrames.hasDayWord(parts.payload)) return RouteResult.FallThrough(input = clause)
        // #2898: an "N to M" clock followed by a day part is not placed here: the clause falls through.
        if (parts.fallThrough) return RouteResult.FallThrough(input = clause)
        // #2803: "remind me <when> that S" is always a reminder, never a command: S is the item, and the when gives the time.
        if (parts.verbatim) return thatRemindRoute(parts, clause)
        if (parts.payload.isEmpty()) return null
        // A get-up or wake-up task never becomes a reminder: the old path reads it, as on main.
        if (RouterFrames.isGetOrWakeUp(parts.payload)) return null
        // #2694: a relative time ("in 10 minutes", "later") is the reminder's time, and the task is kept as the item.
        RouterFrames.relativeWhen(parts.whenText)?.let { return relativeReminderRoute(parts.payload, it, clause) }
        // #2698: a task with a dated time ("pay rent on the 20th at 7") is read by the dated patterns, which keep the date.
        if (DATED_REMIND_RES.any { it.containsMatchIn(clause) }) return null
        val payloadIntent = clockIntentOf(parts.payload)
        // A cancel or stop is a clock command by its shape (#2745), not by a loose route: "stop by the shop for timer batteries".
        val clockTask = payloadIntent in REMIND_OWN_TIME_INTENTS || RouterFrames.isCancelClockTask(parts.payload)
        // A day part ("tomorrow morning") is read by the older rules, except for a clock command: that never runs, and the
        // reminder asks its time (#2745 round 2, ADR 0023 frame 5).
        val dayPart = parts.whenText?.let { RouterFrames.hasDayPart(it) } == true
        // #2856: a spoken-minute clock with a day part ("at quarter to five this arvo to call mum") is read whole, as its time phrase.
        val quarterDayPart = RouterFrames.hasQuarterDayPart(parts.whenText)
        if ((quarterDayPart || (dayPart && !clockTask)) && parts.clock == null && RouterFrames.hasTimeIdiom(parts.whenText)) {
            return spokenMinuteDayPartRoute(parts, normalizeReminderItem(parts.payload), clause, clockTask)
        }
        if (dayPart && !clockTask) return null
        // A set or add task keeps its own time in the item. A cancel or stop task (#2745) keeps its time too, verbatim, and
        // the reminder asks its own time (ADR 0023 frame 5); its day still reads. Any other task may carry its own time or
        // day, read here. A schedule this reading cannot place is left to the router as before.
        val tail = when {
            payloadIntent in REMIND_OWN_TIME_INTENTS -> RouterFrames.RemindTail(parts.payload, null, null)
            RouterFrames.isCancelClockTask(parts.payload) -> {
                val split = RouterFrames.cancelTaskDay(parts.payload)
                RouterFrames.RemindTail(split.item, split.day, null)
            }
            // A spoken minute in the task ("call mum at ten to 6") is not a plain time: the reminder asks, the task stays whole.
            RouterFrames.hasPayloadTimeIdiom(parts.payload) -> RouterFrames.RemindTail(parts.payload, null, null)
            // "at 10 to 6 to call mum": the clock is read from the when (#2807 round 4), so the task is the whole item.
            parts.clock != null -> RouterFrames.RemindTail(parts.payload, null, null)
            else -> RouterFrames.remindTail(parts.payload)
                ?: RouterFrames.remindTailBareHour(parts.payload).takeIf { !RouterFrames.isReminderSetHead(clause) }
                // A spoken-minute head ("at half 5 to call mum") has no task time: the reminder asks it (#2807 round 4).
                ?: if (RouterFrames.hasTimeIdiom(parts.whenText)) RouterFrames.RemindTail(parts.payload, null, null) else return null
        }
        // A day part or a spoken minute in the when is read by thatWhen, which asks the time rather than read a digit (#2807).
        val head = when {
            parts.clock != null -> RouterFrames.withClock(parts.whenText, parts.clock)
            dayPart || RouterFrames.hasTimeIdiom(parts.whenText) -> RouterFrames.thatWhen(parts.whenText)
            else -> RouterFrames.remindWhen(parts.whenText)
        }
        if (head.time != null && tail.time != null) return null
        val day = head.day ?: tail.day
        val time = head.time ?: tail.time
        val params = linkedMapOf("item" to normalizeReminderItem(tail.item))
        day?.let { params["day"] = normalizeDayName(it) }
        if (time != null) params.putAll(reminderTimeParams(clockWord(time), day, clause))
        val intent = MatchedIntent(intentName = "add_reminder", params = params)
        val missing = missingRequiredSlot(slotContract("add_reminder"), params)
        return if (missing != null) RouteResult.NeedsSlot(intent, missing) else RouteResult.RegexMatch(intent)
    }

    /**
     * #2856: "at quarter to five this arvo to call mum". The when is a spoken or digit clock idiom with a day part, read whole
     * as a reminder time. The day is set only when the handler can resolve it. A time the reader cannot place asks.
     */
    private fun spokenMinuteDayPartRoute(parts: RouterFrames.RemindClause, item: String, clause: String, clockTask: Boolean): RouteResult? {
        val whenText = RouterFrames.digitIdiomWhen(parts.whenText ?: return null)
        val clock = calendarClock()
        // Structural rule (#2856 round 4): a leading day cue is either read as the day or the route falls through. The cue is
        // stripped from the span only when it was consumed as the day, so no cue is dropped silently.
        // "on " is not part of the day ("on christmas" is "christmas"); a day part ("this arvo") is not a cue.
        val cue = LEADING_DAY_WORDS_RE.find(whenText)?.value?.trim()
            ?.takeUnless { DAY_PART_DAY_RE.containsMatchIn(it) }
            ?.removePrefix("on ")?.trim()
        if (cue != null && resolveCalendarDate(cue, clock) == null) return null
        val leadingDay = RouterFrames.thatWhen(whenText).day?.takeUnless { DAY_PART_DAY_RE.containsMatchIn(it) }
        if (leadingDay != null && resolveCalendarDate(leadingDay, clock) == null) return null
        val params = linkedMapOf<String, String>()
        if (item.isNotEmpty()) params["item"] = item
        // The day is the reader's day when it has one, else the cue (never "tonight": the time reader carries it as day_cue).
        val day = (leadingDay ?: cue?.takeUnless { it == "tonight" })?.takeIf { resolveCalendarDate(it, clock) != null }
        // A readable cue other than "tonight" must become the day, or the route falls through.
        if (cue != null && cue != "tonight" && day == null) return null
        day?.let { params["day"] = normalizeDayName(it) }
        // A clock the day part cannot place asks for the time: the reminder never reads its span as a calendar time (#2856).
        // A clock-command task ("to stop the timer") keeps its task and asks its own time (ADR 0023 frame 5).
        val clockSpan = quarterToClockSpan(whenText)
        // "tonight" is already in the span (and day_cue), so the day is not passed again: a second "tonight" makes the reader ask.
        // The consumed day words are passed as the day, not left in the span: a word in the span reads as a label (#2856).
        if (clockSpan != null && !clockTask) {
            params.putAll(reminderTimeParams(clockSpan.replace(LEADING_DAY_WORDS_RE, ""), day?.takeUnless { it == "tonight" }, clause))
        }
        val intent = MatchedIntent(intentName = "add_reminder", params = params)
        val missing = missingRequiredSlot(slotContract("add_reminder"), params)
        return if (missing != null) RouteResult.NeedsSlot(intent, missing) else RouteResult.RegexMatch(intent)
    }

    private val QUARTER_TO_HOUR_SPAN_RE = Regex("""\bquarter\s+to\s+(\d{1,2})(?!\d)""", RegexOption.IGNORE_CASE)
    private val LEADING_DAY_WORDS_RE = Regex("""^(?:tomorrow|tonight|today|(?:this|next)\s+\w+|on\s+\w+)\s+""", RegexOption.IGNORE_CASE)
    private val SPAN_DAY_PART_RE = Regex("""\b(morning|afternoon|evening|arvo|tonight)\b""", RegexOption.IGNORE_CASE)
    /** A day part word in a day param: the day-part text is never a date (#2856 review). */
    private val DAY_PART_DAY_RE = Regex("""\b(morning|afternoon|evening|arvo|night)\b""", RegexOption.IGNORE_CASE)

    /**
     * #2856: "quarter to H" in the time span as an explicit clock with am or pm, so the day part sets the reading. "quarter to H"
     * is (H-1):45, and 1 is 12. In the morning the hour is am (quarter to 1 is 00:45). In the afternoon the clock must fall in
     * 12:00 to 18:59 (quarter to 1 to 7), and in the evening and tonight in 18:00 to 23:59 (quarter to 7 to 12). Any other
     * reading is null, so the reminder asks for the time.
     */
    private fun quarterToClockSpan(whenText: String): String? {
        val part = SPAN_DAY_PART_RE.find(whenText)?.value?.lowercase()
        var placed = true
        val span = QUARTER_TO_HOUR_SPAN_RE.replace(whenText) { m ->
            val hour = m.groupValues[1].toInt()
            val clock = when {
                hour !in 1..12 -> null
                part == "morning" -> if (hour == 1) "12:45am" else "${hour - 1}:45am"
                part == "arvo" || part == "afternoon" -> when (hour) {
                    1 -> "12:45pm"
                    in 2..7 -> "${hour - 1}:45pm"
                    else -> null
                }
                part == "evening" || part == "tonight" -> if (hour in 7..12) "${hour - 1}:45pm" else null
                else -> null
            }
            if (clock == null) placed = false
            clock ?: m.value
        }
        return if (placed) span else null
    }

    /**
     * Frame 5, "remind me <when> that S" (#2803). S is the item, verbatim, apart from its sign-off and end punctuation. The
     * when gives the day and the time. A when with no clock ("half 5", "tomorrow morning") asks the time. A bare "remind me at
     * 5 that" asks what to remind. Every outcome is an add_reminder, a question or a relative reminder, so no alarm is set.
     */
    private fun thatRemindRoute(parts: RouterFrames.RemindClause, clause: String): RouteResult {
        val item = RouterLeads.stripTrailingPolite(parts.payload).trim().trimEnd('.', '!', '?')
        RouterFrames.relativeWhen(parts.whenText)?.let { return relativeReminderRoute(item.ifEmpty { null }, it, clause, verbatimItem = true) }
        return whenItemRoute(parts.whenText, item, clause)
    }

    /**
     * #2863, #2869: a remind when with a task that is kept verbatim. A spoken or digit clock idiom with a day part is read
     * whole as the time span (#2856). Otherwise [RouterFrames.thatWhen] reads the day and the time. A day part is never the
     * day (it sets am or pm), so no route puts "this arvo" in `day`.
     */
    private fun whenItemRoute(whenText: String?, item: String, clause: String, clockTask: Boolean = false): RouteResult {
        val digits = RouterFrames.digitIdiomWhen(whenText.orEmpty())
        if ((RouterFrames.hasQuarterDayPart(digits) || RouterFrames.hasDayPart(digits)) && RouterFrames.hasTimeIdiom(digits)) {
            return spokenMinuteDayPartRoute(RouterFrames.RemindClause(whenText, item), item, clause, clockTask)
                ?: RouteResult.FallThrough(input = clause)
        }
        return timedItemRoute(RouterFrames.thatWhen(digits), item, clause)
    }

    /** The add_reminder result of a read when [head] (day and time) and the verbatim [item]: asks the time when none is placed. */
    private fun timedItemRoute(head: RouterFrames.RemindWhen, item: String, clause: String): RouteResult {
        val params = linkedMapOf<String, String>()
        if (item.isNotEmpty()) params["item"] = item
        head.day?.let { params["day"] = normalizeDayName(it) }
        head.time?.let { params.putAll(reminderTimeParams(clockWord(it), head.day, clause)) }
        val intent = MatchedIntent(intentName = "add_reminder", params = params)
        val missing = missingRequiredSlot(slotContract("add_reminder"), params)
        return if (missing != null) RouteResult.NeedsSlot(intent, missing) else RouteResult.RegexMatch(intent)
    }

    /**
     * #2863: "remind me at 4:45pm call mum", "remind me at 5 this arvo call mum". The task is kept verbatim as the item. A task
     * with its own time or a trailing day is not read here (it falls through), so no alarm and no split item.
     */
    private fun remindAtTaskRoute(parts: RouterFrames.RemindClause, clause: String): RouteResult {
        val tail = RouterFrames.remindTail(parts.payload)
        if (tail != null && (tail.time != null || tail.day != null)) return RouteResult.FallThrough(input = clause)
        val item = RouterLeads.stripTrailingPolite(parts.payload).trim().trimEnd('.', '!', '?')
        // A cancel or stop task never runs, and its reminder is not guessed here: it falls through, as before (#2745).
        if (RouterFrames.isCancelClockTask(item) || RouterFrames.taskJoinsOrHoldsClock(item)) return RouteResult.FallThrough(input = clause)
        // #2898: an "N to M" clock was read by remindAtTask: its day (if any) comes from the when, its time is the clock.
        parts.clock?.let { return timedItemRoute(RouterFrames.withClock(parts.whenText, it), item, clause) }
        return whenItemRoute(parts.whenText, item, clause)
    }

    /**
     * Frame 5 with a relative time (#2694). "remind me in 10 minutes to X" is a reminder at now plus 10 minutes, with X kept
     * verbatim as the item (X is never run, even a clock command such as "set an alarm for 7"). The time is written as
     * an am or pm clock, so the bare-hour reading never moves it: 06:55 plus 10 minutes is 7:05 am. A day after midnight
     * is "tomorrow". "later" and a bare "in 5" have no time, so the reminder asks when. A null [payload] (no task) asks
     * what to remind.
     */
    private fun relativeReminderRoute(
        payload: String?,
        relative: RouterFrames.RelativeWhen,
        clause: String,
        verbatimItem: Boolean = false,
    ): RouteResult {
        val params = linkedMapOf<String, String>()
        payload?.let { params["item"] = if (verbatimItem) it else normalizeReminderItem(it) }
        if (relative is RouterFrames.RelativeWhen.Minutes) {
            // The shared reading (#2982): real elapsed time in the phone's zone, rounded to the nearest minute (#2982 review).
            val at = RouterFrames.relativeClockOf(clock(), relative.minutes)
            val day = at.day.takeIf { it != "today" }
            day?.let { params["day"] = it }
            params.putAll(reminderTimeParams(at.clock, day, clause))
        }
        val intent = MatchedIntent(intentName = "add_reminder", params = params)
        val missing = missingRequiredSlot(slotContract("add_reminder"), params)
        return if (missing != null) RouteResult.NeedsSlot(intent, missing) else RouteResult.RegexMatch(intent)
    }


    /**
     * Frames 6, 6b and 7 (ADR 0023, #2636). Frame 6 stores S verbatim. Frame 6b ("don't forget <noun phrase>") is a
     * reminder when it has a time, a shopping item when it is grocery-shaped, and otherwise the memory pattern. Frame 7
     * ("remember to X" / "don't forget to X") never runs X, except a direct set_alarm, set_timer or calendar request
     * (D3, and the owner ruling of 17 Dec). The rules run in the order 1, 2, 4, 5; rule 3 ("remind me to Y") is frame 5,
     * which runs first. Null when no frame here owns the clause, or when the frame leaves it to the older path.
     */
    private fun memoryFrameRoute(clause: String): RouteResult? {
        // "remember who called" and "remember why …" ask a question: a framed fall-through, never a memory (#2636 review).
        if (RouterFrames.isRememberQuestion(clause)) return RouteResult.FallThrough(input = clause.trim())
        RouterFrames.rememberThatContent(clause)?.let { content ->
            if (RouterFrames.isNamedDate(content)) return null
            return RouteResult.RegexMatch(MatchedIntent(intentName = "save_memory", params = mapOf("content" to content)))
        }
        RouterFrames.dontForgetNoun(clause)?.let { phrase ->
            if (RouterFrames.hasClockTime(phrase)) reminderRoute(phrase, null)?.let { return it }
            RouterFrames.groceryNoun(phrase)?.let { return listAdd(it, "shopping list") }
            // A named date or birthday keeps the important-date rules (the older path).
            if (RouterFrames.isNamedDate(phrase)) return null
            // Not a grocery and not timed: the memory pattern (D8), with the phrase as the content.
            return RouteResult.RegexMatch(MatchedIntent(intentName = "save_memory", params = mapOf("content" to phrase), source = "regex"))
        }
        val parts = RouterFrames.rememberTo(clause) ?: return null
        val payload = parts.payload
        // Frame 5 owns "remind me …" tasks: when it left one to the older path, that path reads it (forget-to-remind rewrite).
        if (RouterFrames.isRemindPayload(payload)) return null
        if (RouterFrames.isMessagePayload(payload)) return RouteResult.FallThrough(input = clause.trim())
        if (RouterFrames.joinedToCommand(payload)) return null
        val read = guardSmartHomeTarget(payload, routeUnguarded(payload, regexOnly = true))
        val name = (read as? RouteResult.RegexMatch)?.intent?.intentName ?: (read as? RouteResult.NeedsSlot)?.intent?.intentName
        if (parts.whenText == null) {
            // Rule 1: a set_alarm or set_timer that starts X runs (asking am or pm), and so does a calendar event (owner, 17 Dec).
            if (name in CLOCK_REQUEST_INTENTS && RouterFrames.startsWithClockVerb(payload)) return read
            if (name == "create_calendar_event" && RouterFrames.startsWithCalendarVerb(payload)) return read
            // Rule 2: any other mutating clock or device intent. X never runs: it becomes a to-do item, verbatim.
            if (name != null && isMutatingClockOrDevice(name)) return listAdd(payload, "to-do list")
        }
        // A named date or a birthday belongs to the important-date rules, which the older path keeps.
        if (RouterFrames.isNamedDate(payload)) return null
        // Rule 4: X has a time or day (or the frame does), so it is a reminder, read by the reminder rules.
        // A day part alone ("Friday afternoon") is not a time the reminder keeps: the whole task is the item (to-do).
        val dayPartOnly = parts.whenText == null && RouterFrames.hasDayPartOnly(payload)
        if (!dayPartOnly && (parts.whenText != null || RouterFrames.hasSchedule(payload))) {
            reminderRoute(payload, parts.whenText)?.let { return it }
        }
        // Rule 5: no time. A named list takes the item, a grocery-shaped task goes to the shopping list, and anything else
        // is a to-do item.
        RouterFrames.namedList(payload)?.let { list ->
            val item = RouterFrames.addTaskItem(payload) ?: return null
            return if (UNSAFE_LIST_NAME_RE.containsMatchIn(list)) null else listAdd(item, list)
        }
        RouterFrames.groceryItem(payload)?.let { return listAdd(it, "shopping list") }
        return listAdd(payload, "to-do list")
    }

    /**
     * Frame 9 (ADR 0023, #2637): "text / message / tell / ask / email <contact> (that / to / saying) BODY" drafts a message.
     * The draft is user-mediated (ACTION_SENDTO, the user presses send), and BODY is never routed, so "text mum that I'll
     * cancel the alarm" never cancels an alarm. A head with no draft is a framed Message fall-through.
     */
    private fun messageFrameRoute(clause: String): RouteResult? {
        return when (val frame = RouterFrames.messageFrame(clause) ?: return null) {
            is RouterFrames.MessageFrame.Framed -> RouteResult.FallThrough(input = clause.trim(), frame = FallThroughFrame.Message)
            is RouterFrames.MessageFrame.Unframed -> RouteResult.FallThrough(input = clause.trim())
            is RouterFrames.MessageFrame.Draft -> {
                // #3329: an email opens as soon as it has its text, so "… saying hello. Actually, don't." must not start one.
                if (frame.email && AddressedEmail.isTakenBack(frame.body)) return RouteResult.FallThrough(input = clause.trim(), frame = FallThroughFrame.Message)
                val intentName = if (frame.email) "send_email" else "send_sms"
                val params = linkedMapOf<String, String>()
                frame.contact?.let { params["contact"] = it }
                params[if (frame.email) "body" else "message"] = frame.body
                val intent = MatchedIntent(intentName = intentName, params = params)
                val missing = missingRequiredSlot(slotContract(intentName), params)
                if (missing != null) RouteResult.NeedsSlot(intent, missing) else RouteResult.RegexMatch(intent)
            }
        }
    }

    /**
     * Frames 10a and 10b (ADR 0023, #2637). 10a: "write down X", "save a note (to / that) X" and "note to self X" create a
     * note with X verbatim. 10b: "add / put X to / on <list>" adds X to that list. Neither runs X, so "save a note to cancel
     * the alarm" is a note. A joined command in X falls through unframed, as before the clause split (PR 6).
     */
    private fun noteOrListFrameRoute(clause: String): RouteResult? {
        RouterFrames.noteContent(clause)?.let { content ->
            return RouteResult.RegexMatch(MatchedIntent(intentName = "create_note", params = mapOf("content" to content)))
        }
        // "put cancel the alarm on my list": no list name, so the item is held and the list is asked for (NeedsSlot).
        RouterFrames.listAddBareItem(clause)?.let { item ->
            if (!RouterFrames.startsWithCommandHead(item)) return null
            val slot = slotContract("add_to_list")["list_name"] ?: return null
            return RouteResult.NeedsSlot(MatchedIntent(intentName = "add_to_list", params = mapOf("item" to item)), slot)
        }
        val parts = RouterFrames.listAdd(clause) ?: return null
        // Only an item that starts with a command is framed here. Any other item (quantities, pronouns, "milk and play dough")
        // keeps the older path.
        if (!RouterFrames.startsWithCommandHead(parts.item)) return null
        if (UNSAFE_LIST_NAME_RE.containsMatchIn(parts.list)) return null
        // The list name is normalised as the older path does: "to-do list" also gives list_name_for_creation "to-do".
        val base = parts.list.removeSuffix(" list").trim()
        return RouteResult.RegexMatch(
            MatchedIntent(intentName = "add_to_list", params = mapOf("item" to parts.item) + listNameWithDescriptor(base, "list")),
        )
    }

    /**
     * Frame 11 (ADR 0023, #2637): a conditional ("if it rains tomorrow set an alarm for 6") is a framed Conditional fall-through.
     * Neither C nor X runs, and the model answers with no command attached (D4).
     */
    private fun conditionalFrameRoute(clause: String): RouteResult? {
        RouterFrames.conditional(clause) ?: return null
        // #3378: the "if" of a reason after the request is no condition on it.
        RequestReason.requestIn(clause)?.let(::routeSingle)?.takeIf(::isCompleteClockRequest)?.let { return it }
        return RouteResult.FallThrough(input = clause.trim(), frame = FallThroughFrame.Conditional)
    }

    /** An alarm, a timer or a reminder that runs as it is, or only has to ask morning or evening. */
    private fun isCompleteClockRequest(routed: RouteResult): Boolean =
        intentOf(routed)?.intentName in SELF_CORRECTED_TIME_INTENTS &&
            (routed is RouteResult.RegexMatch || (routed as? RouteResult.NeedsSlot)?.missingSlot?.name == TIME_OF_DAY_SLOT)

    /** A reminder route for [payload] by the existing reminder rules ("remind me to …", frame 5 and the reminder patterns). */
    private fun reminderRoute(payload: String, whenText: String?): RouteResult? {
        val clause = listOfNotNull(whenText, "remind me to $payload").joinToString(" ")
        val read = routeUnguarded(clause, regexOnly = true)
        val name = (read as? RouteResult.RegexMatch)?.intent?.intentName ?: (read as? RouteResult.NeedsSlot)?.intent?.intentName
        return read.takeIf { name == "add_reminder" }
    }

    /** An add_to_list route with [item] and [list] (a shopping list, a to-do list or a named list). */
    private fun listAdd(item: String, list: String): RouteResult =
        RouteResult.RegexMatch(MatchedIntent(intentName = "add_to_list", params = mapOf("item" to item, "list_name" to list)))

    /** True when [intentName] is a mutating clock or device intent, which a remember-to task never runs (frame 7, rule 2). */
    private fun isMutatingClockOrDevice(intentName: String): Boolean {
        val registry = intentContractRegistry ?: defaultContractRegistry
        val kind = registry.kindOf(intentName)
        return (kind == IntentKind.CLOCK || kind == IntentKind.DEVICE) && registry.mutates(intentName)
    }

    /** The clock intent a remind task reads as (frame 5), or null when the task is not a clock command. */
    private fun clockIntentOf(payload: String): String? {
        val read = guardSmartHomeTarget(payload, routeUnguarded(payload, regexOnly = true))
        val name = when (read) {
            is RouteResult.RegexMatch -> read.intent.intentName
            is RouteResult.NeedsSlot -> read.intent.intentName
            else -> return null
        }
        return name.takeIf { it in REMIND_OWN_TIME_INTENTS || it in REMIND_CANCEL_CLOCK_INTENTS }
    }

    /** A remind time word as a clock reading (frame 5): "noon" is 12:00, and "midnight" is 0:00 as "12am" reads. */
    private fun clockWord(time: String): String = when (time.lowercase()) {
        "noon" -> "12:00"
        "midnight" -> "0:00"
        else -> time
    }

    private fun routeUnguarded(
        input: String,
        stripTrailing: Boolean = true,
        regexOnly: Boolean = false,
        politeTail: Boolean = false,
    ): RouteResult {
        // ADR-0023 step 1 (#2632): the lead step goes first, so every pattern, guard and the classifier see the same
        // stripped text. Trailing sign-offs and fillers (#2652) are stripped from the same text.
        val leadStripped = RouterLeads.strip(input)
        val trimmed = if (stripTrailing) RouterLeads.stripTrailingSignOffs(leadStripped.text) else leadStripped.text
        // #2455 review — a long input that ends in a request to the assistant skips all routing: the LLM answers it.
        if (trimmed.length > LONG_INPUT_CHARS && LONG_INPUT_REQUEST_TAIL_RE.containsMatchIn(trimmed)) {
            return RouteResult.FallThrough(input = trimmed)
        }
        // #2736: an alarm phrase with a date falls through before any pattern runs, so no later pattern (a save of an
        // important date, say) can take the dated alarm.
        if (alarmWithDateFallsThrough(trimmed)) return RouteResult.FallThrough(input = trimmed)
        // ADR-0023 frames 2 to 4 (#2634). A clause that a frame owns is talked about, so it never runs a command and the
        // classifier never sees it. Checked on the lead-stripped text, so "kia ora Jandal, don't cancel the alarm" is a
        // negation too. A polite "can / could / would you" lead is exempt from negation, as before.
        // Frame 3 (D7): "I need to set an alarm for 7" is a direct request when the clause after it is a set_alarm or
        // set_timer payload. The clause is read regex only, so the payload never reaches the classifier.
        if (frameBypass()) {
            // Debug bypass (#2671 F3): the pre-PR path. Main's negation check, then "I need to" is stripped and the payload
            // is routed as main routed it (lead, then the full pipeline, classifier included). A payload after "I need to"
            // is polite (politeTail), so main's negation check is skipped for it, as main skipped it.
            if (!politeTail && !leadStripped.politeQuestion && RouterFrames.negatedHead(leadStripped.text)) {
                return RouteResult.FallThrough(input = trimmed)
            }
            RouterFrames.needToPayload(leadStripped.text)?.let { payload ->
                return routeUnguarded(payload, stripTrailing = stripTrailing, politeTail = true)
            }
        } else {
            RouterFrames.needToRemainder(leadStripped.text)?.let { payload ->
                // H2: a joined command after "I need to" runs nothing framed; it falls through unframed (pre-PR).
                if (RouterFrames.joinedToCommand(payload)) return RouteResult.FallThrough(input = trimmed)
                // L1: the frame read goes through the same device guard as route(), so "I need to turn the alarm off" is
                // guarded to a fall-through and stays framed (Statement) instead of escaping the frame.
                val read = guardSmartHomeTarget(payload, routeUnguarded(payload, regexOnly = true))
                val clockRequest = RouterFrames.startsWithClockVerb(payload) &&
                    ((read is RouteResult.RegexMatch && read.intent.intentName in CLOCK_REQUEST_INTENTS) ||
                        (read is RouteResult.NeedsSlot && read.intent.intentName in CLOCK_REQUEST_INTENTS))
                // D7 (owner ruling 17 Dec 2026): "I need to / have to / got to X" runs a plain command; only cancelling or
                // stopping an alarm or timer stays a Statement (RouterFrames.CANCEL_INTENTS). Owner amendment, 17 Dec 2026:
                // a HIGH-risk intent never runs from this frame (the model answers and offers).
                val other = (read as? RouteResult.RegexMatch)?.intent ?: (read as? RouteResult.NeedsSlot)?.intent
                // A clock intent runs only with a clock verb at the payload's start (clockRequest); it is not a plain command.
                val plainCommand = other != null && other.intentName !in RouterFrames.CANCEL_INTENTS &&
                    other.intentName !in CLOCK_REQUEST_INTENTS && riskOf(other.intentName) != IntentRiskLevel.HIGH
                return if (clockRequest || plainCommand) read else RouteResult.FallThrough(input = trimmed, frame = FallThroughFrame.Statement)
            }
            when (val verdict = RouterFrames.verdictOf(leadStripped.text, leadStripped.politeQuestion)) {
                is RouterFrames.Verdict.Framed -> {
                    // Frame 4, owner amendment 17 Dec 2026: "can I X" runs X when X is a plain, non-HIGH command with no
                    // capability marker. Otherwise it stays a framed Question.
                    if (verdict.frame == FallThroughFrame.Question) {
                        RouterFrames.canIPayload(leadStripped.text)?.let { payload -> canIRun(payload)?.let { return it } }
                        // ADR-0023 noun-phrase question frame (#2787): a status question about the user's own timer with its
                        // duration ("is my 20 minute timer finished") reads the timer. It is a read, so it never sets or cancels.
                        if (RouterFrames.timerStatusRead(leadStripped.text)) {
                            return RouteResult.RegexMatch(MatchedIntent(intentName = "get_timer_remaining", params = emptyMap(), source = "regex"))
                        }
                    }
                    return RouteResult.FallThrough(input = trimmed, frame = verdict.frame)
                }
                RouterFrames.Verdict.Joined -> return RouteResult.FallThrough(input = trimmed)
                null -> {
                    // "remind me that <statement>" (#2744): no frame, so the model keeps its tools (save_memory, add_reminder), as
                    // on main. The embedded command is never routed: this returns before any pattern or the classifier runs.
                    if (RouterFrames.isRemindThat(leadStripped.text)) return RouteResult.FallThrough(input = trimmed)
                    remindFrameRoute(trimmed)?.let { return it }
                    memoryFrameRoute(trimmed)?.let { return it }
                    messageFrameRoute(trimmed)?.let { return it }
                    noteOrListFrameRoute(trimmed)?.let { return it }
                    conditionalFrameRoute(trimmed)?.let { return it }
                    // #2634 review round 2: a larger request with a "remind me that" clause that no clause split took falls
                    // through whole. The embedded command is never matched by the sentence-wide patterns.
                    if (RouterFrames.containsRemindThat(trimmed)) return RouteResult.FallThrough(input = trimmed)
                }
            }
        }
        // #2581 — checked before the timer and alarm rules, which would read "delete the memory about the alarm" as a cancel.
        FORGET_MEMORY_RE.matchEntire(trimmed)?.let { match ->
            val query = ForgetWording.withoutTail(match.groupValues[1].trim())
            val explicitMemory = EXPLICIT_MEMORY_ABOUT_RE.containsMatchIn(trimmed)
            if (!forgetMemoryQueryVetoed(query, explicitMemory)) {
                return RouteResult.RegexMatch(MatchedIntent(intentName = "forget_memory", params = mapOf("query" to query), source = "regex"))
            }
            // #2636 review (M1, LOW-2): a vetoed forget is not a command. Its remainder is a statement, so the turn is a
            // framed Statement fall-through: no tool call is made for the remainder.
            return RouteResult.FallThrough(input = trimmed, frame = FallThroughFrame.Statement)
        }
        // #2838 — a possessive forget routes to forget_memory with the same confirmation. A joined command, a command that starts
        // the phrase, or a conversational or schedule object never runs or saves: it falls through framed. "… from my important
        // dates" keeps its own route, so the possessive route stands aside for it.
        FORGET_POSSESSIVE_RE.matchEntire(trimmed)?.let { match ->
            val phrase = match.groupValues[1].trim()
            if (FORGET_POSSESSIVE_NAMED_RE.containsMatchIn(phrase.replace(FORGET_POSSESSIVE_TAIL_RE, "").trim())) {
                val stripped = phrase.replace(FORGET_POSSESSIVE_TAIL_RE, "").trim()
                if (AND_FORGET_RE.containsMatchIn(stripped) || FORGET_POSSESSIVE_JOINED_COMMAND_RE.containsMatchIn(stripped) || FORGET_POSSESSIVE_COMMAND_START_RE.containsMatchIn(stripped)) {
                    return RouteResult.FallThrough(input = trimmed, frame = FallThroughFrame.UnsafeClauses)
                }
                if (possessiveObjectVetoed(stripped)) return RouteResult.FallThrough(input = trimmed, frame = FallThroughFrame.Statement)
                possessiveForgetQuery(phrase)
                    ?.takeIf { !FORGET_RULE_OBJECT_RE.containsMatchIn(it) && !forgetMemoryQueryVetoed(it, explicitMemory = false) }
                    ?.let { query ->
                        return RouteResult.RegexMatch(MatchedIntent(intentName = "forget_memory", params = mapOf("query" to query), source = "regex"))
                    }
            }
        }
        // Not for a frame's payload ("I need to forget Bubbles"): that is the user's own forgetting.
        if (!regexOnly) anyWordingForgetRoute(trimmed)?.let { return it }
        if (ANAPHORIC_LIST_FOLLOW_UP_RE.containsMatchIn(trimmed) ||
            INVALID_LIST_CREATE_PREFIX_RE.containsMatchIn(trimmed) ||
            ANAPHORIC_REMINDER_REMOVAL_RE.containsMatchIn(trimmed) ||
            ANAPHORIC_NOTE_OR_LIST_SAVE_RE.containsMatchIn(trimmed)
        ) {
            return RouteResult.FallThrough(input = trimmed)
        }
        // Normalize curly apostrophes and the STT command-head pause comma for regex matching only. This covers
        // STT and typed text, including contraction tokens and possessive apostrophes in captured slots. The
        // classifier and fall-through continue to receive the original trimmed input.
        val pauseNormalized = STT_COMMAND_PAUSE_COMMA_RE.replace(
            trimmed.replace('‘', '\'').replace('’', '\''),
            "$1 ",
        )
        val regexNormalized = CLOCK_NAME_PAUSE_RE.replace(pauseNormalized) { m -> m.groupValues.drop(1).first { it.isNotEmpty() } + " " }
        // Alias + mishearing normalisation scoped to regex pattern matching only — NOT fed to the
        // classifier. Applying globally would corrupt labels and distort the classifier input
        // distribution (see IMPORTANT_DATE_ALIAS_RE comment for full rationale).
        val aliasNormalized = STT_NZ_MISHEARING_RE.replace(
            IMPORTANT_DATE_ALIAS_RE.replace(regexNormalized, "important date"),
            // Restore the elided terminal 'e' on the verb stem and inject the article:
            // "saver note" → stem "sav" → "save a note"
            // Stems ending in vowel (add, record, jot) get just " a "; stems missing 'e'
            // (sav, mak, tak, creat, writ) get "e a ".
            { mr ->
                val stem = mr.groupValues[1]
                val verb = if (stem.last().lowercaseChar() in "aeiouy") stem else "${stem}e"
                "$verb a "
            },
        )

        // #1941 — STT list-command correction ("ad … lest" → "add … list"), regex path only.
        val listCommandFixed = STT_LIST_NOUN_MISHEAR_RE.replace(
            STT_LIST_VERB_MISHEAR_RE.replace(aliasNormalized, "add "),
            "\$1 list",
        )
        // The guards above ran on the raw text. Run them again on the corrected text so
        // "ad it to my shopping lest" and "ad that to the list" fall through like "add it to …".
        if (ANAPHORIC_LIST_FOLLOW_UP_RE.containsMatchIn(listCommandFixed) ||
            INVALID_LIST_CREATE_PREFIX_RE.containsMatchIn(listCommandFixed)
        ) {
            return RouteResult.FallThrough(input = trimmed)
        }
        // #1688 — rewrite only complete verb-first arithmetic commands on the regex path.
        // The classifier and fall-through continue to receive the original trimmed input.
        val arithmeticNormalized = normalizeImperativeArithmetic(listCommandFixed)
        // #982 — trailing "lost"/"lust"/"last" → "list" for list-command detection.
        // Scoped to regex path only; classifier/FallThrough still see the trimmed original.
        val listTailFixed = LIST_NAME_TAIL_MISHEAR_RE.replace(arithmeticNormalized) { match ->
            match.groupValues[1].takeIf { it.equals("list", ignoreCase = true) } ?: "list"
        }

        // Written-out fractional cooking quantities are rewritten to decimals (regex-only, like
        // the alias normalisation above) so they reach the deterministic cooking-conversion path.
        // Numeric slash fractions ("2/3 of a cup", "1 1/2 cups") are handled too, since STT often
        // transcribes spoken fractions as glyphs.
        val fractionNormalized = normalizeNumericCookingFractions(
            normalizeWrittenCookingFractions(normalizeAndFractions(forgetToReminderRewrite(listTailFixed))),
        )

        PlainAllCancel.intentOf(trimmed)?.let { return RouteResult.RegexMatch(it) }

        // Stage 1: Regex — two-pass to prevent catch-all patterns from stealing matches.
        //   Pass 1: specific patterns (isFallback = false) — tried in declaration order.
        //   Pass 2: fallback/catch-all patterns (isFallback = true) — only if Pass 1 misses.
        // This eliminates first-match-wins fragility without requiring manual ordering of every
        // pattern relative to every catch-all.
        // #1455 — unsupported dayparts ("this afternoon/evening/morning") have no hourly
        // weather contract: drop every deterministic get_weather pattern for them so they
        // fall through to the free-form path rather than silently returning current conditions.
        // Today-anchored value patterns (sunrise/sunset, UV, AQI) are exempt — their answer
        // is consistent with the daypart qualifier, see IntentPattern.exemptFromDaypartVeto.
        val longInput = trimmed.length > LONG_INPUT_CHARS
        val daypartWeatherBlocked = weatherUnsupportedDaypart.containsMatchIn(trimmed)
        val negatedListMention = NEGATED_LIST_MENTION_RE.containsMatchIn(regexNormalized)
        // #2205 — a removal request is never a timer, alarm or reminder create. Its list-removal patterns run
        // first, so a list name such as "alarms" or "10 minute timer" cannot be claimed by cancel or set intents.
        val removalRequest = REMOVAL_LEAD_RE.containsMatchIn(regexNormalized)
        // #2217 — an alarm cancel that names a time is matched by the handler, before any list or set pattern can claim it.
        val alarmText = DOTTED_MERIDIEM_RE.replace(fractionNormalized) { it.groupValues[1] + "m" }
        // #2582 — a remind-me about stopping an alarm or timer keeps only its reminder patterns: no cancel or set claims it.
        // Checked on the normalised text so a curly apostrophe ("Don’t forget to …") matches the same as a straight one.
        val remindCancel = REMIND_CANCEL_TASK_RE.containsMatchIn(regexNormalized) ||
            REMEMBER_CANCEL_TASK_RE.containsMatchIn(regexNormalized)
        if (!longInput && !remindCancel) alarmCancelByTime(alarmText, trimmed)?.let { return it }
        // A cancel of an alarm or timer is never a timer, alarm or reminder create (#2205, #2217).
        val alarmCancelWord = alarmCancelClause(alarmText) != null
        val cancelRequest = removalRequest || alarmCancelWord
        if (removalRequest && !negatedListMention) {
            tryMatchPatterns(
                fractionNormalized,
                patterns.filter { it.intentName == "remove_from_list" },
                trimmed,
                wholeInputOnly = longInput,
            )?.let { return it }
        }
        val specificPatterns = patterns.filter {
            !it.isFallback && !(daypartWeatherBlocked && it.intentName == "get_weather" && !it.exemptFromDaypartVeto) &&
                !(negatedListMention && it.intentName in MUTATING_LIST_INTENTS) &&
                !(cancelRequest && it.intentName in REMOVAL_BLOCKED_INTENTS) &&
                !(remindCancel && it.intentName in REMIND_CANCEL_BLOCKED_INTENTS) &&
                (!longInput || it.intentName in LONG_INPUT_INTENTS)
        }
        // #2455 — catch-all fallbacks never claim a long input: they are the patterns that matched prose.
        val fallbackPatterns = if (longInput) emptyList() else patterns.filter {
            it.isFallback && !(daypartWeatherBlocked && it.intentName == "get_weather" && !it.exemptFromDaypartVeto) &&
                !(negatedListMention && it.intentName in MUTATING_LIST_INTENTS) &&
                !(remindCancel && it.intentName in REMIND_CANCEL_BLOCKED_INTENTS)
        }

        tryMatchPatterns(fractionNormalized, specificPatterns, trimmed, wholeInputOnly = longInput, politeQuestion = leadStripped.politeQuestion)?.let { return it }
        tryMatchPatterns(fractionNormalized, fallbackPatterns, trimmed, politeQuestion = leadStripped.politeQuestion)?.let { return it }
        // #2582 — a remind-me about stopping an alarm or timer that no reminder pattern took goes to the model, unclassified.
        if (remindCancel) return RouteResult.FallThrough(input = trimmed)
        // #2850 — a bare "add <item>" that names no list is held as a framed fall-through, before the classifier: the classifier
        // guessed open_app for "add party pies" (0.51). A which-list question as a NeedsSlot would change the #2619 bare-list
        // rows (add_to_list is forbidden there), so that is a separate decision. A determiner, a command noun or a
        // list-joining word is not an item, and keeps its route.
        if (!longInput && BARE_LIST_ITEM_ADD_RE.matches(trimmed)) {
            return RouteResult.FallThrough(input = trimmed, frame = FallThroughFrame.BareListItem)
        }


        // Stage 2: BERT-tiny classifier (if available). #2455 — skipped for a long input, see LONG_INPUT_CHARS.
        (if (longInput || regexOnly) null else classifier)?.let { cls ->
            val result = cls.classify(trimmed)
            // #1455 — same daypart guard as Stage 1: never let the classifier claim a
            // get_weather answer for wording the weather skill cannot represent.
            if (daypartWeatherBlocked && result?.intentName == "get_weather") {
                return RouteResult.FallThrough(input = trimmed)
            }
            // #2155 — a negated list mention ("No lists.", "don't remove eggs from my list") is not a list
            // write. Drop the classifier's mutating list claim so the LLM answers the prompt.
            if (result != null && result.intentName in MUTATING_LIST_INTENTS &&
                NEGATED_LIST_MENTION_RE.containsMatchIn(regexNormalized)
            ) {
                return RouteResult.FallThrough(input = trimmed)
            }
            // #2205, #2217 — a removal or alarm cancel never becomes a timer, alarm or reminder create, even when the
            // classifier says so.
            if (cancelRequest && result != null && result.intentName in REMOVAL_BLOCKED_INTENTS) {
                return RouteResult.FallThrough(input = trimmed)
            }
            // #2205 — a vetoed timer cancel in a sentence that names a timer ("don't cancel the 5 minute timer") sends the
            // whole route to the LLM. The classifier's answer is dropped whatever it is: set_timer, set_alarm, add_reminder
            // or a cancel. Without a timer mention the answer stands ("what time does the rain stop" → get_weather).
            if (result != null && TIMER_MENTION_RE.containsMatchIn(regexNormalized) &&
                timerCancelVetoed(regexNormalized)
            ) {
                return RouteResult.FallThrough(input = trimmed)
            }
            // #2256 round 3 — a DND toggle never runs on a call or mic request. "unmute phone call" reaches DND-off through
            // the classifier at 0.879; the regex stage now falls through for it too.
            if (result != null && result.intentName in DND_TOGGLE_INTENTS && CALL_OR_MIC_RE.containsMatchIn(regexNormalized)) {
                return RouteResult.FallThrough(input = trimmed)
            }
            // #2292 — a DND toggle is never a negation or a schedule (see DND_NEGATION_OR_SCHEDULE_RE).
            if (result != null && result.intentName in DND_TOGGLE_INTENTS && DND_NEGATION_OR_SCHEDULE_RE.containsMatchIn(regexNormalized)) {
                return RouteResult.FallThrough(input = trimmed)
            }
            // #2475 — a track change classifier guess is never a question or a list follow-up, same as the regex stage.
            if (result != null && result.intentName in TRACK_CHANGE_INTENTS && TRACK_QUESTION_OR_LIST_RE.containsMatchIn(regexNormalized)) {
                return RouteResult.FallThrough(input = trimmed)
            }
            if (result != null && result.confidence >= similarityThreshold) {
                val isFastPath = result.intentName in FAST_PATH_INTENTS
                return RouteResult.ClassifierMatch(
                    intent = MatchedIntent(
                        intentName = result.intentName,
                        params = emptyMap(), // Classifier doesn't extract params — E4B does
                        source = "classifier",
                    ),
                    confidence = result.confidence,
                    needsConfirmation = result.intentName in DIRECTIONAL_CLASSIFIER_INTENTS ||
                        (result.intentName in FLASHLIGHT_INTENTS && !FLASHLIGHT_WORD_RE.containsMatchIn(regexNormalized)) ||
                        (!isFastPath && result.confidence < 0.90f),
                )
            }
            // Below threshold — report as fallthrough with best guess
            if (result != null) {
                return RouteResult.FallThrough(
                    input = trimmed,
                    bestGuess = MatchedIntent(result.intentName, emptyMap(), "classifier"),
                    bestConfidence = result.confidence,
                )
            }
        }

        // Stage 3: Fall through to E4B
        return RouteResult.FallThrough(input = trimmed)
    }

    /** Strip leading "the " and fix STT ordinal split in target_date string captured by date-diff patterns. */
    private fun cleanTargetDate(raw: String): String {
        val stripped = raw.trim().replace(Regex("^the\\s+", RegexOption.IGNORE_CASE), "").trim()
        // #1227 — STT mishearing: "30 first" → "31st" (thirty-first split into "30 first").
        // Only correct the specific observed artifact; general ordinal handling is not needed.
        return stripped.replace(Regex("""\b30\s+first\b""", RegexOption.IGNORE_CASE), "31st")
    }

    // ── Weather semantic normalisation (#1453) ─────────────────────────────────
    // Every deterministic get_weather match passes through this helper so that
    // temporal semantics (forecast horizon, "tomorrow", "this week") and named
    // locations survive regardless of which pattern matched. Conservative by
    // design: explicit params are never overwritten, temporal wording is never
    // passed to geocoding, and ordinary current-weather queries gain no
    // forecast semantics.

    private val weatherNextNDays = Regex(
        """\b(?:the\s+)?next\s+(few|one|two|three|four|five|six|seven|eight|nine|ten|\d{1,2})\s+days\b""",
        RegexOption.IGNORE_CASE,
    )

    private val weatherNDayForecast = Regex(
        """\b(few|one|two|three|four|five|six|seven|eight|nine|ten|\d{1,2})\s*[ -]?\s*day\s+(?:weather\s+)?forecast\b""",
        RegexOption.IGNORE_CASE,
    )

    /** #3024: an hour is not a place. Three or four digits can be a postcode. */
    private val weatherHour =
        """(?:(?:half\s+past\s+|quarter\s+(?:past|to)\s+)?(?:\d{1,2}(?:[:.]\d{2})?|$CLOCK_HOUR_WORD)(?:\s*o[’']?clock)?(?:\s*[ap]\.?m\b\.?)?(?:\s+in\s+the\s+(?:morning|afternoon|evening))?|noon|midday|midnight|the\s+(?:moment|morning|afternoon|evening))"""
    private val weatherHourFirst = Regex("""^at\s+$weatherHour\s+in\s+(?!the\s+(?:morning|afternoon|evening)\b)""", RegexOption.IGNORE_CASE)

    private val weatherTemporalTail = Regex(
        """(?i)(?:(?:^|\s+)(?:at|in(?=\s+the\b))\s+$weatherHour|(?:^|\s+)(?:for|over|in|on|at)?\s*(?:the\s+)?next\s+(?:few|one|two|three|four|five|six|seven|eight|nine|ten|\d{1,2})\s+days|(?:^|\s+)(?:for|over|in|on|at)?\s*(?:tomorrow|today|tonight|(?:right\s+)?now|right)|(?:^|\s+)this\s+(?:week|weekend|afternoon|evening|morning)|(?:^|\s+)(?:(?:for|over|this|in)\s+)?(?:the\s+)?next\s+weekend|(?:^|\s+)(?:(?:for|over|this|in)\s+)?(?:the\s+)?weekend|(?:^|\s+)(?:and\s+)?(?:the\s+)?day\s+after(?:\s+tomorrow)?|(?:^|\s+)(?:for|over)\s+the|(?:^|\s+)(?:and|or)|(?:^|\s+)please)$""",
    )

    private val weatherLocationPrefix = Regex(
        """\b(?:in|for|at)\s+(?!the\s+next\b|a\s+(?:few|couple)\b|tomorrow\b|today\b|tonight\b|now\b|this\s+(?:week|weekend|afternoon|evening|morning)\b|\d+\s+days\b)([A-Za-z][\w\s,]*)""",
        RegexOption.IGNORE_CASE,
    )

    /** #1455 — explicit weekend wording. Takes precedence over the unspecified-forecast default. */
    private val weatherWeekendPeriod = Regex(
        """\b(?:this|the|next)\s+weekend\b""",
        RegexOption.IGNORE_CASE,
    )

    /** #2066 — "today and tomorrow" / "tomorrow and today" / "today or tomorrow": a two-day window starting today. */
    private val weatherTodayAndTomorrow = Regex(
        """\btoday\s+(?:and|or)\s+tomorrow\b|\btomorrow\s+(?:and|or)\s+today\b""",
        RegexOption.IGNORE_CASE,
    )

    /** #2066 — "tomorrow and the day after": a two-day window starting tomorrow. */
    private val weatherTomorrowAndDayAfter = Regex(
        """\btomorrow\s+(?:and|or)\s+(?:the\s+)?day\s+after\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * #1455 — daypart periods the weather skill has no hourly contract for. Any
     * deterministic get_weather pattern (and the classifier) is skipped for wording
     * like "this afternoon/evening/morning" so these queries fall through to the
     * free-form path instead of silently returning current conditions.
     */
    private val weatherUnsupportedDaypart = Regex(
        """\bthis\s+(?:afternoon|evening|morning)\b""",
        RegexOption.IGNORE_CASE,
    )

    private fun normalizeWeatherParams(raw: String, params: Map<String, String>): Map<String, String> {
        val normalized = LinkedHashMap(params)

        // Clean temporal wording out of an extracted location before geocoding —
        // e.g. "Sydney for the next 5 days" → "Sydney".
        normalized["location"]?.let { location ->
            val cleaned = stripWeatherTemporal(location, raw)
            if (cleaned.isBlank()) normalized.remove("location") else normalized["location"] = cleaned
        }

        // Recover a named location from the raw utterance when the matched pattern
        // emitted none (e.g. UV/AQI/sunset patterns match only their prefix).
        if (normalized["location"].isNullOrBlank()) {
            recoverWeatherLocation(raw)?.let { normalized["location"] = it }
        }

        // "tomorrow" → day=tomorrow (never overwrite an explicit day).
        if (normalized["day"].isNullOrBlank() &&
            Regex("""\btomorrow\b""", RegexOption.IGNORE_CASE).containsMatchIn(raw)
        ) {
            normalized["day"] = "tomorrow"
        }

        // #2066 — "today and tomorrow" spans today, so the day=tomorrow set above must not stand.
        // "tomorrow and the day after" keeps day=tomorrow and spans two days from there.
        // Both get forecast_days=2 unless an explicit horizon was given.
        val todayAndTomorrow = weatherTodayAndTomorrow.containsMatchIn(raw)
        if (todayAndTomorrow) normalized.remove("day")
        if ((todayAndTomorrow || weatherTomorrowAndDayAfter.containsMatchIn(raw)) &&
            normalized["forecast_days"].isNullOrBlank()
        ) {
            normalized["forecast_days"] = "2"
        }
        // #2033/#2056 — the comparison pattern sets compare: two days, no day filter.
        if (normalized["compare"] == "true") {
            normalized.remove("day")
            normalized["forecast_days"] = "2"
        }

        // "this weekend" → period=weekend (#1455): the weekend period is explicit
        // weather-skill semantics and takes precedence over the unspecified-forecast
        // 3-day default below (never overwrite an explicit period).
        if (normalized["period"].isNullOrBlank() && weatherWeekendPeriod.containsMatchIn(raw)) {
            normalized["period"] = "weekend"
        }

        // Forecast horizon when none was extracted (never overwrite explicit).
        if (normalized["forecast_days"].isNullOrBlank()) {
            weatherForecastDays(raw)?.let { normalized["forecast_days"] = it }
        }
        return normalized
    }

    /** Remove trailing temporal phrases from a captured location before geocoding. */
    private fun stripWeatherTemporal(location: String, raw: String = ""): String {
        // The hour needs its "at": "will it rain at 5" names no place, and "weather in 1" is still asked about.
        val word = listOf("at", "in").firstOrNull { raw.contains(" $it ${location.trim()}", ignoreCase = true) }.orEmpty()
        var current = weatherHourFirst.replaceFirst("$word ${location.trim()}".trim(), "")
        while (true) {
            val stripped = weatherTemporalTail.replaceFirst(current, "").trim().trimEnd(',')
            if (stripped == current) return "$current ".removePrefix("$word ").trim()
            current = stripped
        }
    }

    /**
     * Recover a named location from raw weather text when the matched pattern did not
     * extract one. Narrowly weather-specific: temporal prepositions such as
     * "for the next 5 days" are never treated as locations.
     */
    private fun recoverWeatherLocation(raw: String): String? {
        val match = weatherLocationPrefix.find(raw) ?: return null
        val cleaned = stripWeatherTemporal(match.groupValues[1], raw)
        return cleaned.takeIf { it.isNotBlank() }
    }

    /**
     * Determine the forecast horizon from the utterance, or null when the user asked
     * for current conditions. Explicit "forecast" without any horizon/day anchor gets
     * the established 3-day default; "this week" → 7 days (historical #255 contract).
     */
    private fun weatherForecastDays(raw: String): String? {
        // #1455 — an explicit weekend request is a period, not an unspecified
        // forecast: it must never gain the 3-day default (or any other horizon).
        if (weatherWeekendPeriod.containsMatchIn(raw)) return null
        weatherNextNDays.find(raw)?.let { m ->
            return wordToForecastDays(m.groupValues[1].lowercase())
        }
        weatherNDayForecast.find(raw)?.let { m ->
            return wordToForecastDays(m.groupValues[1].lowercase())
        }
        if (Regex("""\bthis\s+week\b""", RegexOption.IGNORE_CASE).containsMatchIn(raw)) return "7"
        if (Regex("""\bforecast\b""", RegexOption.IGNORE_CASE).containsMatchIn(raw)) {
            val dayAnchored = Regex(
                """\b(?:tomorrow|today|tonight|weekend|this\s+(?:week|weekend|afternoon|evening|morning))\b""",
                RegexOption.IGNORE_CASE,
            ).containsMatchIn(raw)
            if (!dayAnchored) return "3"
        }
        return null
    }

    private fun wordToForecastDays(word: String): String? = when (word) {
        "few", "couple" -> "3"
        "one" -> "1"
        "two" -> "2"
        "three" -> "3"
        "four" -> "4"
        "five" -> "5"
        "six" -> "6"
        "seven" -> "7"
        "eight" -> "8"
        "nine" -> "9"
        "ten" -> "10"
        else -> word.toIntOrNull()?.toString()
    }

    // ── Parameter parsing helpers ─────────────────────────────────────────────

    companion object {
        /** make_call parameter: open the dialler for an emergency number, or fail. No contact lookup and no direct call (#3127). */
        const val DIALLER_ONLY = "dialler_only"

        internal fun isEmergencyCall(intent: MatchedIntent): Boolean =
            intent.intentName == "make_call" && intent.params["contact"]?.let { EmergencyCall.target(it) } != null

        /** The default contract registry, shared by every router instance and safe to read during construction. */
        private val defaultContractRegistry: com.kernel.ai.core.skills.intent.IntentContractRegistry by lazy {
            com.kernel.ai.core.skills.intent.IntentContractRegistry()
        }

        /**
         * The chat line for a negated part a joined request dropped: "don't cancel the alarm" → "I won't cancel the alarm."
         * (owner, 18 Dec 2026, PR #2730 review.)
         */
        fun wontLine(skippedClause: String): String {
            if (skippedClause == NOTHING_DONE_REPLY || skippedClause == SECRET_NOT_SAVED || skippedClause.startsWith(NOT_DONE_START)) return skippedClause
            val rest = RouterClauses.negatedRest(skippedClause)?.replaceFirst(YOU_DARE_RE, "")?.trim()
            // Only a plain verb can follow "I won't"; "the …", "it" and the like fall back to a fixed line.
            val first = rest?.split(Regex("\\s+"))?.firstOrNull()?.lowercase()
            if (rest.isNullOrBlank() || first == null || !PLAIN_WORD_RE.matches(first) || first in NOT_A_VERB) {
                return "I won't do that."
            }
            return "I won't ${rest.replace(MY_RE, "your").replace(MYSELF_RE, "yourself").replace(ME_RE, "you")}."
        }

        private val YOU_DARE_RE = Regex("^you\\s+dare\\s+", RegexOption.IGNORE_CASE)
        private val PLAIN_WORD_RE = Regex("^[a-z]+$")
        private val MY_RE = Regex("\\bmy\\b", RegexOption.IGNORE_CASE)
        private val MYSELF_RE = Regex("\\bmyself\\b", RegexOption.IGNORE_CASE)
        private val ME_RE = Regex("\\bme\\b", RegexOption.IGNORE_CASE)
        private val NOT_A_VERB = setOf("the", "a", "an", "it", "that", "this", "to", "my", "your", "me", "you", "him", "her", "them", "us", "everything", "anything", "something", "any", "some", "all", "one", "i", "we", "he", "she")
        /**
         * #2574 — [input] without its leading app-name lead. Public so feature:chat strips the same lead before its
         * deterministic replies (pronunciation, NZ terms) that the router never sees. The rule lives in [RouterLeads].
         */
        fun stripAppNameLead(input: String): String = RouterLeads.stripWake(input)

        /** The dropped part of a turn that took its save back (#2956). [wontLine] makes it "I won't save that." */
        private const val TAKEN_BACK = "don't save that"

        /** The reply when every command of the turn was taken back (#3007). */
        const val NOTHING_DONE_REPLY = "OK, I haven't done anything."
        private const val NOT_DONE_START = "I haven't done the rest yet: "
        private const val NOT_DONE_END = ". Ask me again."

        internal fun isNotDoneLine(line: String): Boolean = line.startsWith(NOT_DONE_START)

        /** The commands that a [notDoneLine] names. */
        internal fun notDoneIn(line: String): String = line.removePrefix(NOT_DONE_START).removeSuffix(NOT_DONE_END)

        /** The line for commands said after a take-back (#3007) or beside a call for help (#3064), which did not run. [wontLine] keeps it as it is. */
        internal fun notDoneLine(commands: List<String>): String = "$NOT_DONE_START${commands.joinToString(", ")}$NOT_DONE_END"

        /** #2543 — an optional app-name lead before a command: "Jandal, ", "Hey Jandal, ", "Hey, Jandal, ". */
        private const val WAKE_NAME_LEAD = """(?:(?:hey[,\s]++)?jandal[,\s]++)?"""

        private val REMEMBER_COMMAND_RE = Regex(
            """^$WAKE_NAME_LEAD(?:(?:can|could|would)\s+you\s+|please\s+)?remember\b""",
            RegexOption.IGNORE_CASE,
        )

        /**
         * #2543 — true when [input] is a "remember ..." command, with or without a wake word or name in front. Such a message
         * is a new save_memory command, never the answer to an open "Which list?" question.
         */
        fun isRememberCommand(input: String): Boolean = REMEMBER_COMMAND_RE.containsMatchIn(input.trim())

        private val CLAUSE_VERB_RE = Regex("""\s(?:is|are)\s""", RegexOption.IGNORE_CASE)

        /**
         * #2543 — a remember command that is a save_memory sentence: it has a clause ("is" or "are") or more than three words
         * after "remember". "Remember the milk" is short, so it is read as a list name when a list question is open.
         */
        fun isRememberSaveClause(input: String): Boolean {
            val text = input.trim()
            if (!isRememberCommand(text)) return false
            val words = text.split(Regex("\\s+")).map { it.lowercase().trim(',', '.', '!', '?', ':') }
            val rememberAt = words.indexOfFirst { it == "remember" }
            val wordsAfter = if (rememberAt < 0) 0 else words.size - rememberAt - 1
            return CLAUSE_VERB_RE.containsMatchIn(text) || wordsAfter > 3
        }

        private val TRAILING_ALARM_LABEL_REGEX = Regex(
            """\bfor\s+(.+?)(?=\s+(?:at|on|by|from|for|tomorrow|today|tonight|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b|$)""",
            RegexOption.IGNORE_CASE,
        )
        private val ALARM_LABEL_TEMPORAL_QUALIFIER_REGEX = Regex(
            """^(?:(?:the|this|next|a|an|each|every(?:\s+other)?)(?:\s+|$))+""",
            RegexOption.IGNORE_CASE,
        )
        private val ALARM_LABEL_ARTICLE_REGEX = Regex(
            """^(?:the|an?)\s+""",
            RegexOption.IGNORE_CASE,
        )
        private val ALARM_LABEL_TEMPORAL_ONLY_REGEX = Regex(
            """^(?:today|tomorrow|tonight|monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun|(?:mon|tues|wednes|thurs|fri|satur|sun)days|morning|afternoon|evening|nights?|weeknight|weeknights|weekend|weekends|weekdays?|week|weeks|day|days|daily|everyday|noon|midnight|now|later|\d+\s+(?:minutes?|hours?|days?|weeks?)|\d{1,2}(?:st|nd|rd|th)|\d{1,2}(?::\d{2})?\s*(?:am|pm)?)(?:\s+(?:morning|afternoon|evening|night))?$""",
            RegexOption.IGNORE_CASE,
        )
        private fun isTemporalAlarmLabelCandidate(candidate: String): Boolean {
            val temporalCandidate = candidate
                .replace(ALARM_LABEL_TEMPORAL_QUALIFIER_REGEX, "")
                .trim()
            return temporalCandidate.isEmpty() || ALARM_LABEL_TEMPORAL_ONLY_REGEX.matches(temporalCandidate)
        }

        /**
         * Track and DND direction are classifier guesses: "skip a track", "skip forward a track" and "skip back" sit close
         * together in MiniLM space, and "quiet mode off" sits near "quiet mode on". A classifier match for these intents
         * always confirms. The unambiguous phrasings ("previous track", "skip back", "quiet mode off please") are caught by
         * regexes and run without confirmation.
         */
        private val DIRECTIONAL_CLASSIFIER_INTENTS = setOf("next_track", "previous_track", "toggle_dnd_on", "toggle_dnd_off")
        private val TRACK_CHANGE_INTENTS = setOf("next_track", "previous_track")
        // #2475 — question or list-context wording on a track change: "what's the next one", "and the previous one",
        // "previous one in the list", "next one on my list", "next one from the list", "last song I added", "back one
        // page", "go back one step". No media-playing signal reaches the router, so this text rule is the only guard.
        // A trailing "?" is not a signal: typed "next song?" and voice input are skip commands.
        private val TRACK_QUESTION_OR_LIST_RE = Regex(
            """^(?:and\s+)?(?:what|which)\b|^and\s+the\b|\b(?:on|in|from)\s+(?:the|my)\s+list\b|\bI\s+added\b|\b(?:page|step)s?\b""",
            RegexOption.IGNORE_CASE,
        )
        private val DND_TOGGLE_INTENTS = setOf("toggle_dnd_on", "toggle_dnd_off")
        private val CALL_OR_MIC_RE = Regex("""\b(?:calls?|mics?|microphones?)\b""", RegexOption.IGNORE_CASE)
        // #2292 — a DND toggle is an immediate affirmative command. A negation or a schedule ("don't turn on DND",
        // "turn on DND when I get home", "DND at 10pm") is not, so it falls through. "do not disturb" is not a negation.
        private val DND_NEGATION_OR_SCHEDULE_RE = Regex(
            """\b(?:don[\u2019']?t|does\s+not|do\s+not|never(?!\s+mind\b)|not(?!\s+sure\b))(?!\s+disturb\b)\s+(?:\w+\s+){0,2}?(?:turn|switch|put|enable|activate|start|silence|mute|hush|quieten?)\b|\b(?:whenever|once|after|before|tonight|tomorrow)\b|\bwhen\b(?!\s+you\s+can(?:[\s,]+(?:please|thanks|thank\s+you|cheers))*[\s.!?]*$)|\bif\b(?!\s+possible\b)|\bat\s+(?:\d|noon|midnight)|\bfrom\s+\d|\b(?:until|till)\s+(?:\d|noon|midnight|morning|evening|night|tonight|tomorrow|\w+day\b)|\bin\s+(?:an?|\d+)\s+(?:hours?|minutes?)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val TRACK_WORD_RE = Regex("""\b(?:song|track)s?\b""", RegexOption.IGNORE_CASE)
        private val PLAYLIST_NON_NAME_RE = Regex("""^(?:new|making|building|creating|editing)\b""", RegexOption.IGNORE_CASE)
        private val ALBUM_NON_TITLE_RE = Regex(
            """\b(?:new|newest|latest|last|next|previous|same|whole|entire|full|first|current)\s*$|^rest\s+of\b""",
            RegexOption.IGNORE_CASE,
        )
        private val POSSESSIVE_ARTIST_RE = Regex("""^(.+?)['\u2019]s\s+(.+)$""")

        /**
         * "light" alone is ambiguous between a flashlight and smart home lights. A classifier flashlight match that does
         * not name a torch or flashlight confirms before it runs.
         */
        private val FLASHLIGHT_INTENTS = setOf("toggle_flashlight_on", "toggle_flashlight_off")
        private val FLASHLIGHT_WORD_RE = Regex("""\b(?:torch|flash\s*light|flashlight|flash)\b""", RegexOption.IGNORE_CASE)

        /**
         * Intent names that carry no user-supplied parameters and are safe to execute
         * without confirmation once the classifier clears the 0.85 similarity gate (#2248).
         * These are the intents that RegexMatch handles with needsConfirmation = false —
         * the classifier path should behave the same way.
         *
         * Only include intents whose paramExtractor always returns emptyMap(). Intents that
         * require a user-supplied value (level, name, destination, etc.) must NOT appear here
         * — the LLM round-trip is needed to extract those params.
         *
         * Intentionally excluded (take required params):
         *   get_date_diff (date), get_list_items (list_name), cancel_timer_named (name),
         *   set_brightness (level), set_volume (level), podcast_speed (rate),
         *   smart_home_on/off (device name)
         *
         * See issue #620 for full rationale.
         */
        val FAST_PATH_INTENTS = setOf(
            // Forget memory: the yes to a forget_memory question; the skill holds the memory it deletes (#2581)
            "confirm_forget_memory",
            // Flashlight
            "toggle_flashlight_on", "toggle_flashlight_off",
            // Do Not Disturb
            "toggle_dnd_on", "toggle_dnd_off",
            // Connectivity
            "toggle_wifi", "toggle_bluetooth", "toggle_airplane_mode", "toggle_hotspot",
            // Battery / System info
            "get_battery", "get_system_info",
            // Time
            "get_time",
            // Weather (uses device location — no user-supplied param)
            "get_weather",
            // Media transport (no query/title param)
            "pause_media", "stop_media", "next_track", "previous_track",
            // Podcast transport (skip only — podcast_speed takes a rate param)
            "podcast_skip_forward", "podcast_skip_back",
            // Timer / Alarm — query and cancel (no required params)
            "list_timers", "list_alarms", "ask_to_cancel", "get_timer_remaining",
            "cancel_alarm", "cancel_timer",
            // Stopwatch
            "start_stopwatch", "pause_stopwatch", "resume_stopwatch",
            "lap_stopwatch", "reset_stopwatch", "get_stopwatch_status",
            // Notes — query only (create_note requires content param)
            "list_notes",
        )

        /**
         * Simple affirmations that confirm a pending intent without triggering a new QIR route
         * or LLM round-trip. Matched case-insensitively against the trimmed user input.
         *
         * See issue #621 for the multi-turn confirmation fast-path design.
         */
        val AFFIRMATIONS = setOf(
            "yes", "yeah", "yep", "yup", "sure", "ok", "okay", "yes please",
            "go ahead", "go for it", "do it", "please", "please do",
            "aye", "absolutely", "definitely", "go on", "sounds good",
            "correct", "that's right", "thats right",
        )

        /** Simple negations: an answer to a pending yes/no question that is not a yes. */
        val NEGATIONS = setOf(
            "no", "nope", "nah", "negative", "wrong", "incorrect", "not that",
            "no that's wrong", "no thats wrong",
            "no thanks", "no thank you", "nah thanks", "yeah nah",
        )

        /** #2233: the start and place tail of the city-named weather pattern, shared by its "in" and "on" forms. */
        private const val WEATHER_CITY_PREFIX =
            """(?:what(?:'s| is)\s+(?:the\s+)?weather(?:\s+(?:like|today|tonight|now))?\s+|how(?:'s|\s+is)\s+(?:the\s+)?weather\s+|weather(?:\s+forecast)?\s+)"""
        private const val WEATHER_CITY_TAIL =
            """([\p{L}\p{M}\p{Nd}_\s,]+?)(?:\s+today|\s+tonight|\s+now|\s+forecast|\s+this\s+week)?[.!?]*$"""

        /**
         * #2233: a time word anywhere in a captured "on" place makes it a date, not a place ("Christmas Day", "the long
         * weekend", "Friday in Taupō"). Whole words only, Unicode-aware, so "Mons" and "Dayton" are not matched.
         */
        private val WEATHER_TIME_WORD_RE = Regex(
            """(?<![\p{L}\p{M}\p{Nd}])(?:days?|eve|weekends?|holidays?|birthday|christmas|xmas|boxing|easter|anzac|waitangi|matariki|labou?r|today|tonight|tomorrow|now|next|this|morning|afternoon|evening|nights?|weeks?|mon(?:days?)?|tues?(?:days?)?|wed(?:nesdays?)?|thu(?:rs?(?:days?)?)?|fri(?:days?)?|sat(?:urdays?)?|sun(?:days?)?|jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)(?![\p{L}\p{M}\p{Nd}])""",
            RegexOption.IGNORE_CASE,
        )

        /** Returns true if [input] is a simple affirmation (case-insensitive, trims whitespace). */
        fun isAffirmation(input: String): Boolean = input.trim().lowercase() in AFFIRMATIONS
        /**
         * Extracts calendar event parameters from a raw user query.
         *
         * Delegates to [CalendarSlotExtractor] for canonical extraction logic.
         * Always includes `raw_query`. Conditionally includes `title`, `date`, `time`
         * when the extractor finds corresponding evidence in the input.
         *
         * Title precedence (#1100): verb-title wins over for-title when both match.
 */
        fun extractCalendarHints(
            raw: String,
            clock: java.time.Clock = java.time.Clock.systemDefaultZone(),
        ): Map<String, String> {
            val params = mutableMapOf("raw_query" to raw)
            // Delegate to CalendarSlotExtractor for consistent extraction (#1100).
            // The legacy inline extraction previously duplicated this logic and had
            // different title-precedence behavior (for-title won over verb-title).
            val extractor = CalendarSlotExtractor()
            // Contract is passed for interface compliance; CalendarSlotExtractor
            // doesn't reference it (it's a single-intent extractor with its own
            // embedded contract knowledge).
            val dummyContract = IntentContract(
                intentName = "create_calendar_event",
                capability = "",
                requiredSlots = emptyMap(),
                riskLevel = IntentRiskLevel.LOW,
                mutates = true,
                kind = IntentKind.CLOCK,
            )
            when (val result = extractor.extract(raw, dummyContract, clock)) {
                is ExtractionResult.Extracted -> params.putAll(result.params)
                is ExtractionResult.NotActionable -> { /* keep raw_query only */ }
            }
            return params
        }

        private val HALF_PAST_PHRASE = Regex("""\bhalf\s+past\s+(\d{1,2})\b""")
        private val QUARTER_PAST_PHRASE = Regex("""\bquarter\s+past\s+(\d{1,2})\b""")
        private val TO_PHRASE = Regex("""\b(quarter|\d{1,2})\s+to\s+(\d{1,2})(?:\s*(a\.?m\.?|p\.?m\.?))?(?!\w)""")
        private val N_PAST_PHRASE = Regex("""\b(\d{1,2})\s+past\s+(\d{1,2})\b""")
        private val DOT_TIME_PHRASE = Regex("""(?<![\d.])(\d{1,2})\.(\d{2})(?!\d)""")
        private val PM_DAY_PART_AFTER_HOUR = Regex("""^\s*(?:(?:(?:on\s+|next\s+)?(?:today|tomorrow|tonight|monday|tuesday|wednesday|thursday|friday|saturday|sunday)|this)\s+)?(?:in\s+the\s+(?:evening|afternoon)|evening|afternoon)\b""")
        private val AT_NIGHT_AFTER_HOUR = Regex("""^\s*(?:(?:today|tomorrow|tonight|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\s+)?at\s+night\b""")
        private val NIGHT_DAY_AFTER_HOUR = Regex("""^\s*(?:(?:on\s+|next\s+)?(?:today|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\s+|this\s+)night\b""")
        private val PM_DAY_PART_BEFORE_HOUR = Regex("""\b(?:evening|afternoon)\s+(?:at\s+)?$""")
        private val NIGHT_BEFORE_HOUR = Regex("""\bnight\s+(?:at\s+)?$""")
        private val EVENING_CUE_BEFORE_HOUR = Regex("""\b(?:tonight|this\s+evening)\s+(?:at\s+|by\s+)?$""")
        private val DAY_PART_AFTER_HOUR = Regex("""^\s*(?:(?:(?:on\s+|next\s+)?(?:today|tomorrow|tonight|monday|tuesday|wednesday|thursday|friday|saturday|sunday)|this)\s+)?(?:at\s+|in\s+the\s+)?(morning|afternoon|evening|night)\b""")
        /** A day part said before the hour ("this morning at 7") is the time of day, not an alarm label (#2653). */
        private val DAY_PART_ONLY_LABEL_RE = Regex("""(?:this\s+|in\s+the\s+)?(?:morning|afternoon|evening|night|tonight)""", RegexOption.IGNORE_CASE)
        private val DAY_PART_BEFORE_HOUR = Regex("""\b(morning|afternoon|evening|night)\s+(?:at\s+)?$""")

        /**
         * Spoken and dotted clock phrases to "H:MM" (#2146): "half past 7", "quarter past 7", "quarter to 8",
         * "5 past 7", "7.30". Invalid phrases are left as written for the parser to reject.
         */
        private fun normalizeClockPhrases(raw: String): String {
            var text = HALF_PAST_PHRASE.replace(raw) { "${it.groupValues[1]}:30" }
            text = QUARTER_PAST_PHRASE.replace(text) { "${it.groupValues[1]}:15" }
            text = TO_PHRASE.replace(text) { toPhrase(it) }
            text = N_PAST_PHRASE.replace(text) { m ->
                val minute = m.groupValues[1].toInt()
                if (minute in 1..59) "${m.groupValues[2]}:${minute.toString().padStart(2, '0')}" else m.value
            }
            return DOT_TIME_PHRASE.replace(text) { "${it.groupValues[1]}:${it.groupValues[2]}" }
        }

        /**
         * Whether N in "N to H" counts minutes before the hour: 5 to 59 in fives, "quarter" (15), or any of 13 to 59
         * ("twenty one to eight" is 7:39). Smaller numbers ("7 to 8") are hours, so "at 7 to 8" is a bare hour.
         */
        internal fun isToMinuteCount(n: Int): Boolean = n in 5..59 && (n % 5 == 0 || n >= 13)

        /**
         * "quarter to H" and "N to H" (N per [isToMinuteCount]) are (H-1):(60-N). Without am/pm the
         * result is the 24-hour clock: "quarter to 1" is 00:45. With am/pm the hour 12 flips it:
         * "quarter to 12 pm" is 11:45 am.
         */
        private fun toPhrase(m: MatchResult): String {
            val before = if (m.groupValues[1] == "quarter") 15 else m.groupValues[1].toInt()
            if (!isToMinuteCount(before)) return m.value
            val hour = m.groupValues[2].toInt()
            val meridiem = m.groupValues[3].replace(".", "").lowercase()
            if (if (meridiem.isBlank()) hour !in 1..23 else hour !in 1..12) return m.value
            val minute = (60 - before).toString().padStart(2, '0')
            if (meridiem.isBlank()) return "${if (hour == 1) 0 else hour - 1}:$minute"
            val previous = if (hour == 1) 12 else hour - 1
            val flipped = when {
                hour != 12 -> meridiem
                meridiem == "am" -> "pm"
                else -> "am"
            }
            return "$previous:$minute $flipped"
        }

        fun parseAlarmTime(raw: String): Map<String, String> = parseClockTime(raw).params

        /**
         * A parsed time. [midnightOfNight] is set only when a bare "12" became 00:xx because a night phrase is adjacent
         * ("tomorrow night at 12", "12 at night"): that midnight ends the night, so its day is the day after (#2164).
         * An am/pm time never sets it, so "12am tomorrow for night shift" keeps its named day.
         * [nightNextToHour] is the same night adjacency with no am/pm, for any hour: the bare-hour question asks on it.
         * [dayPartNextToHour] is the day part word (morning, afternoon, evening or night) next to the hour, or null.
         */
        internal data class ClockTime(
            val params: Map<String, String>,
            val midnightOfNight: Boolean,
            val nightNextToHour: Boolean = false,
            val dayPartNextToHour: String? = null,
        )

        private val ALARM_DAY_WORD_RE = Regex(
            """\b(today|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun)\b""",
            RegexOption.IGNORE_CASE,
        )

        internal fun parseClockTime(raw: String): ClockTime {
            val params = mutableMapOf<String, String>()
            val cleaned = normalizeCompactAlarmText(normalizeClockPhrases(normalizeSpokenClock(ClockWords.withFourDigitClock(raw.lowercase().trim()))))
                .replace(Regex("""\s*(o'clock|oclock)"""), "")
                .trim()

            // Try patterns: "10pm", "10:30pm", "22:00", "9:05 am", "7"
            val timeRegex = Regex("""(\d{1,2})(?::(\d{2}))?\s*(am|pm|a\.?m\.?|p\.?m\.?)?""")
            val match = timeRegex.find(cleaned) ?: return ClockTime(params, false)
            // #2826: "2575" and "130" are no clock, and "8pm or 9pm" is two. The hour is not guessed: the time is asked, and the day is kept.
            if (cleaned.getOrNull(match.range.first + match.groupValues[1].length)?.isDigit() == true) return ClockTime(params, false)
            if (ClockWords.isOneOfTwo(cleaned, match.range)) {
                return ClockTime(ALARM_DAY_WORD_RE.find(cleaned)?.let { mapOf("day" to normalizeDayName(it.value)) }.orEmpty(), false)
            }

            val rawHours = match.groupValues[1].toIntOrNull() ?: return ClockTime(params, false)
            val minutes = match.groupValues[2].toIntOrNull() ?: 0
            val meridiem = match.groupValues[3].replace(".", "").lowercase()
            if (minutes !in 0..59) return ClockTime(params, false)
            if (meridiem.isNotBlank() && rawHours !in 1..12) return ClockTime(params, false)
            if (meridiem.isBlank() && rawHours !in 0..23) return ClockTime(params, false)

            var hours = rawHours

            // Convert to 24h
            if (meridiem == "pm" && hours < 12) hours += 12
            if (meridiem == "am" && hours == 12) hours = 0
            // "7 in the evening", "evening at 7", "night at 9" and "7 at night" are pm (#2146). "at night" is pm only for hours 5 to 11:
            // "at 2 at night" stays 02:00 and "tonight at 2 at night" is asked which. "this evening at 2" is pm only
            // for hours 5 to 11; 1 to 4 are asked by bareHourIn.
            val afterHour = cleaned.substring(match.range.last + 1)
            val beforeHour = cleaned.substring(0, match.range.first)
            if (meridiem.isBlank() && hours in 1..11 && (
                    PM_DAY_PART_AFTER_HOUR.containsMatchIn(afterHour) ||
                        (hours in 5..11 && (AT_NIGHT_AFTER_HOUR.containsMatchIn(afterHour) || NIGHT_BEFORE_HOUR.containsMatchIn(beforeHour) || NIGHT_DAY_AFTER_HOUR.containsMatchIn(afterHour))) ||
                        (PM_DAY_PART_BEFORE_HOUR.containsMatchIn(beforeHour) &&
                            (hours in 5..11 || !EVENING_CUE_BEFORE_HOUR.containsMatchIn(beforeHour))))
            ) {
                hours += 12
            }
            if (hours !in 0..23) return ClockTime(params, false)
            // A night phrase next to the hour, with no am/pm: "tomorrow night at 2", "2 tomorrow night", "2 at night".
            // Night further along ("2 for the night shift") is the task or label, not the hour's day part.
            val nightNextToHour = meridiem.isBlank() && (
                    AT_NIGHT_AFTER_HOUR.containsMatchIn(afterHour) ||
                        NIGHT_DAY_AFTER_HOUR.containsMatchIn(afterHour) ||
                        NIGHT_BEFORE_HOUR.containsMatchIn(beforeHour)
                    )
            val dayPartNextToHour = DAY_PART_AFTER_HOUR.find(afterHour)?.groupValues?.get(1)
                ?: DAY_PART_BEFORE_HOUR.find(beforeHour)?.groupValues?.get(1)
            // "tomorrow night at 12" and "12 at night" are midnight, the end of that night (#2164).
            var midnightOfNight = false
            if (nightNextToHour && hours == 12) {
                hours = 0
                midnightOfNight = true
            }

            params["hours"] = hours.toString()
            params["minutes"] = minutes.toString()
            // Also emit a "time" key in HH:mm format so setAlarm() can use resolveTime()
            params["time"] = "${hours}:${minutes.toString().padStart(2, '0')}"

            // Extract day name (today, tomorrow, weekday names including abbreviations)
            val trailingForLabelMatch = TRAILING_ALARM_LABEL_REGEX
                .findAll(cleaned)
                .firstOrNull { it.range.first > match.range.last }
            val trailingForLabelCandidate = trailingForLabelMatch?.groups?.get(1)?.value?.trim()
            val trailingForLabelRange = trailingForLabelMatch?.groups?.get(1)?.range
            val dayMatch = ALARM_DAY_WORD_RE.findAll(cleaned).firstOrNull { candidateDay ->
                val isInsidePurpose = trailingForLabelRange?.contains(candidateDay.range.first) == true
                !isInsidePurpose ||
                    trailingForLabelCandidate?.let { isTemporalAlarmLabelCandidate(it) } == true
            }
            if (dayMatch != null) {
                params["day"] = normalizeDayName(dayMatch.groupValues[1].lowercase())
            }


            // Extract label from "called X", "named X", "labeled X", "labelled X" — mirrors parseTimerDuration.
            // Non-greedy capture with lookahead to stop before time/date keywords so
            // "alarm called wake up at 7am" extracts "wake up", not "wake up at 7am".
            val labelRegex = Regex(
                """(?:called|named|label(?:l?)ed)\s+(.+?)(?=\s+(?:at|on|for|by|from|tomorrow|today|tonight|morning|afternoon|evening|monday|tuesday|wednesday|thursday|friday|saturday|sunday|\d{1,2}(?::\d{2})?\s*(?:am|pm))(?:\s|$)|$)""",
                RegexOption.IGNORE_CASE,
            )
            val labelMatch = labelRegex.find(cleaned)
            val trailingForLabel = trailingForLabelCandidate
                ?.takeUnless { isTemporalAlarmLabelCandidate(it) }
                ?.replace(ALARM_LABEL_ARTICLE_REGEX, "")
                ?.trim()
            val namedLabel = labelMatch?.groupValues?.get(1)?.trim()
            when {
                !namedLabel.isNullOrBlank() -> params["label"] = namedLabel
                !trailingForLabel.isNullOrBlank() -> params["label"] = trailingForLabel
                match.range.first > 0 -> {
                    val earliestStructuredIndex = listOfNotNull(
                        dayMatch?.range?.first,
                        match.range.first,
                    ).minOrNull()
                    val implicitLabel = earliestStructuredIndex
                        ?.let { cleaned.substring(0, it).trim() }
                        ?.replace(Regex("""^(?:for|on|at|by)(?:\s+|$)"""), "")
                        ?.replace(Regex("""\s+(?:for|on|at|by)$"""), "")
                        ?.replace(Regex("""^(?:the|an?)\s+"""), "")
                        ?.trim()
                        ?.takeIf { it.isNotBlank() && !DAY_PART_ONLY_LABEL_RE.matches(it) }
                    if (implicitLabel != null) {
                        params["label"] = implicitLabel
                    }
                }
            }

            return ClockTime(params, midnightOfNight, nightNextToHour, dayPartNextToHour)
        }

        private fun normalizeCompactAlarmText(raw: String): String {
            var normalized = raw
            normalized = Regex(
                """\b(\d{1,2}):(\d):(\d{2})\s*(am|pm|a\.?m\.?|p\.?m\.?)(?=\s|$)""",
                RegexOption.IGNORE_CASE,
            ).replace(normalized) { match ->
                val hour = match.groupValues[1].toIntOrNull() ?: return@replace match.value
                val minutePrefix = match.groupValues[2].toIntOrNull() ?: return@replace match.value
                val trailingTens = match.groupValues[3].toIntOrNull() ?: return@replace match.value
                val meridiem = match.groupValues[4].lowercase()
                val minute = minutePrefix + trailingTens
                if (hour !in 1..12 || trailingTens % 10 != 0 || minute !in 0..59) return@replace match.value
                "$hour:${minute.toString().padStart(2, '0')} $meridiem"
            }
            normalized = Regex(
                """\b(\d{1,2})\s+(\d{2})\b""",
                RegexOption.IGNORE_CASE,
            ).replace(normalized) { match ->
                val hour = match.groupValues[1].toIntOrNull() ?: return@replace match.value
                val minute = match.groupValues[2].toIntOrNull() ?: return@replace match.value
                if (hour !in 0..23 || minute !in 0..59) return@replace match.value
                "$hour:${minute.toString().padStart(2, '0')}"
            }
            normalized = Regex(
                """\b(?:to|too)\s+30\b""",
                RegexOption.IGNORE_CASE,
            ).replace(normalized, "2:30")
            normalized = Regex(
                """\b(\d{1,2})\s+(\d{2})\s*(am|pm|a\.?m\.?|p\.?m\.?)\b""",
                RegexOption.IGNORE_CASE,
            ).replace(normalized) { match ->
                val hour = match.groupValues[1].toIntOrNull() ?: return@replace match.value
                val minute = match.groupValues[2].toIntOrNull() ?: return@replace match.value
                val meridiem = match.groupValues[3].lowercase()
                if (hour !in 1..12 || minute !in 0..59) return@replace match.value
                "$hour:${minute.toString().padStart(2, '0')} $meridiem"
            }
            normalized = Regex(
                """\b(\d{3,4})\s*(am|pm|a\.?m\.?|p\.?m\.?)\b""",
                RegexOption.IGNORE_CASE,
            ).replace(normalized) { match ->
                val digits = match.groupValues[1]
                val meridiem = match.groupValues[2].lowercase()
                val (hour, minute) = when (digits.length) {
                    3 -> digits.take(1).toInt() to digits.drop(1).toInt()
                    4 -> digits.take(2).toInt() to digits.drop(2).toInt()
                    else -> return@replace match.value
                }
                if (hour !in 1..12 || minute !in 0..59) return@replace match.value
                "$hour:${minute.toString().padStart(2, '0')} $meridiem"
            }
            normalized = Regex(
                """(?<![:\w])(3[1-9]|4[0-2])\s*(am|pm|a\.?m\.?|p\.?m\.?)\b""",
                RegexOption.IGNORE_CASE,
            ).replace(normalized) { match ->
                val flattened = match.groupValues[1].toIntOrNull() ?: return@replace match.value
                val hour = flattened - 30
                val meridiem = match.groupValues[2].lowercase()
                if (hour !in 1..12) return@replace match.value
                "$hour:30 $meridiem"
            }
            normalized = Regex(
                """\b([1-9]|1[0-2])0(?:'clock|o'clock|oclock)\b""",
                RegexOption.IGNORE_CASE,
            ).replace(normalized) { match ->
                match.groupValues[1]
            }
            return normalized
        }

        fun parseTimerDuration(match: MatchResult, input: String = ""): Map<String, String> {
            val amount1 = match.groupValues[1].toIntOrNull() ?: 0
            val unit1 = normalizeTimeUnit(match.groupValues[2])

            var totalSeconds = toSeconds(amount1, unit1)

            // Optional second component (e.g., "5 minutes and 30 seconds")
            if (match.groupValues.size > 4 && match.groupValues[3].isNotEmpty()) {
                val amount2 = match.groupValues[3].toIntOrNull() ?: 0
                val unit2 = normalizeTimeUnit(match.groupValues[4])
                totalSeconds += toSeconds(amount2, unit2)
            }

            val params = mutableMapOf("duration_seconds" to totalSeconds.toString())

            // Extract label from "called X", "named X", "labeled X", "labelled X"
            val labelRegex = Regex("""(?:called|named|label(?:l?)ed)\s+(.+)$""", RegexOption.IGNORE_CASE)
            val labelMatch = labelRegex.find(input)
            if (labelMatch != null) {
                params["label"] = labelMatch.groupValues[1].trim()
            }

            // Also handle "N unit timer for X" where "for" is a label keyword after "timer"
            if (!params.containsKey("label")) {
                val timerForRegex = Regex("""timer\s+for\s+([a-zA-Z].+)$""", RegexOption.IGNORE_CASE)
                val timerForMatch = timerForRegex.find(input)
                if (timerForMatch != null) {
                    params["label"] = timerForMatch.groupValues[1].trim()
                }
            }

            return params
        }

        private fun normalizeTimeUnit(unit: String): String = when {
            unit.startsWith("h", ignoreCase = true) -> "hours"
            unit.startsWith("m", ignoreCase = true) -> "minutes"
            unit.startsWith("s", ignoreCase = true) -> "seconds"
            else -> "minutes"
        }

        private fun toSeconds(amount: Int, unit: String): Int = when (unit) {
            "hours" -> amount * 3600
            "minutes" -> amount * 60
            "seconds" -> amount
            else -> amount * 60
        }

        private const val REMIND_MONTH =
            "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"

        /**
         * A calendar date said in a reminder (#2698): an ordinal with its suffix ("the 20th"), a day and month ("3rd of
         * January", "3 January"), a month and day ("January 3"), or "christmas day". Ordinal suffixes are required, so
         * "the 20 dollars" is not a date. Each form is one group, read by [reminderDateToken].
         */
        /** A spoken day ordinal, "first" to "thirty-first" (#2729). See [SpokenDayOrdinals]. */
        private const val DAY_WORD = SpokenDayOrdinals.PATTERN

        /** A day of the month as a digit ordinal ("20th", "20") or a spoken ordinal (#2729). */
        private const val REMIND_DAY = "(?:\\d{1,2}(?:st|nd|rd|th)?|$DAY_WORD)"

        /** A day of the month that needs its ordinal suffix, or a spoken ordinal (#2729). */
        private const val DAY_ORD = "(?:\\d{1,2}(?:st|nd|rd|th)|$DAY_WORD)"

        private const val REMIND_DATE =
            "(?:(?:(?:this|next)\\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\s+(?:the\\s+)?$REMIND_DAY(?:\\s+(?:of\\s+)?$REMIND_MONTH)?|the\\s+$REMIND_DAY|$DAY_ORD\\s+(?:of\\s+)?$REMIND_MONTH|(?:the\\s+)?$REMIND_DAY\\s+(?:of\\s+)?$REMIND_MONTH|" +
                "$REMIND_MONTH\\s+(?:the\\s+)?$REMIND_DAY|christmas(?:\\s+day)?)"

        /** A spoken clock hour, "one" to "twelve", with a word boundary (#2737). */
        private const val WORD_CLOCK_HOUR = """(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\b"""

        /** Spoken numbers a dated clock reads as digits: the hours, and the minute words of "ten to eight" (#2737, #2813). */
        private val DATED_CLOCK_WORD_RE = Regex(
            """\b(one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val DATED_WORD_DIGITS: Map<String, Int> = mapOf(
            "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8,
            "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "fifteen" to 15, "twenty" to 20,
        )

        /** A polite word after a dated reminder, which the dated forms accept and ignore (#2813). */
        private const val DATED_POLITE_TAIL = """(?:\s+(?:please|pls|thanks|thank\s+you|cheers|ta)\b)?"""

        /**
         * A clock the dated reminder forms accept: noon, midnight, or a digit or word hour, with an optional am/pm. A minute
         * phrase may lead it ("half past seven", "quarter to 8", "ten to eight", "7:45" is a digit clock) (#2813).
         */
        private const val TIME_STRICT = """(?:noon|midnight|half\s+(?:$WORD_CLOCK_HOUR|\d{1,2})|(?:(?:half\s+past|quarter\s+(?:past|to)|(?:\d{1,2}|five|ten|fifteen|twenty)\s+(?:past|to))\s+)?(?:$WORD_CLOCK_HOUR|\d{1,2}(?:[:.]\d{2})?)(?:\s*[ap]\.?m\.?)?)"""

        /** A date that needs no "on": an ordinal with its suffix, a day and month, a month and day, or christmas (#2698). */
        private const val DATE_STRICT =
            "(?:(?:(?:this|next)\\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\s+(?:the\\s+)?$DAY_ORD(?:\\s+(?:of\\s+)?$REMIND_MONTH)?|" +
                "the\\s+$DAY_ORD|$REMIND_DAY\\s+(?:of\\s+)?$REMIND_MONTH|" +
                "(?:the\\s+)?$REMIND_DAY\\s+(?:of\\s+)?$REMIND_MONTH|$REMIND_MONTH\\s+(?:the\\s+)?$DAY_ORD|christmas(?:\\s+day)?)"

        private const val REMIND_PREFIX = """^(?:(?:can|could|would)\s+you\s+|please\s+)?remind\s+me\s+"""
        private const val REMIND_TASK = """(?!(?:get|wake)\s+up\b)(.+?)"""

        /** "remind me to <task> on <date> at <time>" (#2698). */
        private val DATED_ON_RE = Regex(
            """${REMIND_PREFIX}(?:to|about)\s+$REMIND_TASK\s+on\s+($REMIND_DATE)\s+(?:at|by)\s+($TIME_STRICT)$DATED_POLITE_TAIL[\s.!?]*$""",
            RegexOption.IGNORE_CASE,
        )

        /** "remind me [on] <date> at <time> to <task>" (#2698). */
        private val DATED_TO_RE = Regex(
            """${REMIND_PREFIX}(?:on\s+)?($REMIND_DATE)\s+(?:at|by)\s+($TIME_STRICT)\s+to\s+(\S.*)""",
            RegexOption.IGNORE_CASE,
        )

        /** "set a reminder for <date> at <time> [to <task>]" (#2698). Without a task the item is asked. */
        private val DATED_SET_RE = Regex(
            """^(?:set|create|make)\s+(?:an?\s+)?reminder\s+(?:for|on)\s+($REMIND_DATE)\s+(?:at|by)\s+($TIME_STRICT)$DATED_POLITE_TAIL(?:\s+to\s+(\S.*?))?[\s.!?]*$""",
            RegexOption.IGNORE_CASE,
        )

        /** "remind me to <task> at <time> on <date>" (#2698). */
        private val DATED_AT_ON_RE = Regex(
            """${REMIND_PREFIX}(?:to|about)\s+$REMIND_TASK\s+(?:at|by)\s+($TIME_STRICT)\s+on\s+($REMIND_DATE)$DATED_POLITE_TAIL[\s.!?]*$""",
            RegexOption.IGNORE_CASE,
        )

        /** "remind me at <time> [on] <date> to <task>" (#2698). */
        private val DATED_AT_TO_RE = Regex(
            """${REMIND_PREFIX}(?:at|by)\s+($TIME_STRICT)\s+(?:on\s+)?($REMIND_DATE)\s+to\s+(\S.*)""",
            RegexOption.IGNORE_CASE,
        )

        /** "remind me to <task> <date> at <time>", with the date after the task and no "on" (#2698). */
        private val DATED_NO_ON_RE = Regex(
            """${REMIND_PREFIX}(?:to|about)\s+$REMIND_TASK\s+($DATE_STRICT)\s+(?:at|by)\s+($TIME_STRICT)$DATED_POLITE_TAIL[\s.!?]*$""",
            RegexOption.IGNORE_CASE,
        )

        /** "remind me to <task> on <date> at <time> today|tomorrow|tonight": two days, asked (#2698). */
        private val DATED_TWO_DAYS_RE = Regex(
            """${REMIND_PREFIX}(?:to|about)\s+$REMIND_TASK\s+on\s+($REMIND_DATE)\s+(?:at|by)\s+($TIME_STRICT)\s+(today|tomorrow|tonight)[\s.!?]*$""",
            RegexOption.IGNORE_CASE,
        )


        /** What must follow a date in an alarm phrase: the end, a close punctuation mark, or a word that closes the phrase (#2736 round 3: and, then). */
        private const val ALARM_DATE_END = """(?=\s*(?:\z|[.!?,;]|(?:at|by|please|pls|thanks|cheers|for|on|and|then)\b))"""

        /** The alarm heads. "remind me at/by" is a reminder, so it is not one (#2736 round 3). */
        private const val ALARM_HEADS = """(?:(?:set|create|make)\s+(?:an?\s+)?alarm|alarm|(?:wake|get)\s+me\s+up|wake\s+me)"""

        /**
         * A date an alarm phrase must not carry (#2736, #2814, round 3). The date is the alarm's only when it follows the alarm
         * time directly ("set an alarm for 7 on the 20th", "alarm 7am the 20th", "set an alarm for the 20th at 7"), with the
         * date and closing words only. A reason clause in between ("so I can call mum on the 20th", "for the trip on the
         * 20th") is not the alarm's date. Date forms: "the Nth" with a suffix or a spoken ordinal, "on the N", a day and
         * month. An ordinal followed by a noun ("first day", "second time", "7th inning") is not a date. ICU-safe.
         */
        private const val ALARM_DATE_SHAPE =
            "(?:(?:(?:the\\s+)?(?:\\d{1,2}(?:st|nd|rd|th)|$DAY_WORD\\b)(?:\\s+(?:of\\s+)?$REMIND_MONTH\\b)?|" +
                "(?:the\\s+)?\\d{1,2}\\s+$REMIND_MONTH\\b|$REMIND_MONTH\\b\\s+(?:the\\s+)?(?:\\d{1,2}(?:st|nd|rd|th)?|$DAY_WORD\\b))(?:,?\\s+20\\d{2}\\b)?)"

        private const val ALARM_CLOCK_SHAPE = """\d{1,2}(?:[:.]\d{2})?(?:\s*[ap]\.?m\b)?"""

        private fun alarmDatedRegex(heads: String): Regex {
            // A: "set an alarm for the 20th at 7", "set an alarm on the 20th". B: "set an alarm for 7 on the 20th", "alarm 7am the 20th".
            val a = "\\b$heads\\s+(?:for|at|by|on)\\s+(?:the\\s+\\d{1,2}\\b|$ALARM_DATE_SHAPE)$ALARM_DATE_END"
            val b = "\\b$heads\\s+(?:(?:for|at|by)\\s+)?$ALARM_CLOCK_SHAPE\\s+(?:(?:on|for)\\s+)?(?:the\\s+\\d{1,2}\\b|$ALARM_DATE_SHAPE)$ALARM_DATE_END"
            // Anchored at the clause start: an alarm phrase inside a reminder task ("remind me to set an alarm for 6 on the 20th") is not one.
            return Regex("^\\s*(?:(?:$a)|(?:$b))", RegexOption.IGNORE_CASE)
        }

        /** An alarm phrase that names a date, for the whole-turn fall-through (#2736). Only alarm heads. */
        private val ALARM_FALLTHROUGH_RE = alarmDatedRegex(ALARM_HEADS)

        /** The reject for the set_alarm patterns: an alarm head, or a "remind me at/by" head that would become an alarm (#2736). */
        private val ALARM_DAY_OF_MONTH_RE = alarmDatedRegex("(?:$ALARM_HEADS|remind\\s+me\\s+(?:at|by))")

        /** "remind me at/by <time> to <task> on <date>" (#2737 round 3): the date after the task. */
        private val DATED_TO_TASK_ON_RE = Regex(
            """${REMIND_PREFIX}(?:at|by)\s+($TIME_STRICT)\s+(?:to|about)\s+$REMIND_TASK\s+on\s+($REMIND_DATE)$DATED_POLITE_TAIL[\s.!?]*$""",
            RegexOption.IGNORE_CASE,
        )

        /** "add a reminder to <task> at <time> on <date>" (#2737 round 3). */
        private val DATED_ADD_RE = Regex(
            """^(?:add|create|make|put)\s+(?:an?\s+)?reminder\s+(?:to|about)\s+$REMIND_TASK\s+(?:at|by)\s+($TIME_STRICT)\s+on\s+($REMIND_DATE)$DATED_POLITE_TAIL[\s.!?]*$""",
            RegexOption.IGNORE_CASE,
        )

        /** "remind me at/by <time> [on] <date> that <statement>": the statement is the item, verbatim (#2737 round 3). */
        private val DATED_DATE_THAT_RE = Regex(
            """${REMIND_PREFIX}(?:at|by)\s+($TIME_STRICT)\s+(?:on\s+)?($REMIND_DATE)\s+that\s+(\S.*?)[\s.!?]*$""",
            RegexOption.IGNORE_CASE,
        )

        /** "half 5" or "half five", not "half past": a clock the reminder cannot read (#2807). */
        private val HALF_N_CLOCK_RE = Regex("""^half\s+(?!past\b)""", RegexOption.IGNORE_CASE)

        /** The dated forms above, as the remind frame checks them: a clause one of these reads is not the frame's (#2698). */
        private val DATED_REMIND_RES = listOf(DATED_ON_RE, DATED_TO_RE, DATED_SET_RE, DATED_AT_ON_RE, DATED_AT_TO_RE, DATED_NO_ON_RE, DATED_TWO_DAYS_RE, DATED_TO_TASK_ON_RE)

        /**
         * The day word of a reminder pattern: whitespace collapsed, "this evening" as the evening cue ("tonight"), and
         * "this <weekday>" kept as said, so the handler reads "this thursday" as today on a Thursday (#2698).
         */
        private fun reminderDayToken(raw: String): String {
            val day = raw.trim().lowercase().replace(Regex("""\s+"""), " ")
            return if (day == "this evening") "tonight" else day
        }

        /**
         * A dated reminder's day ("the 20th", "the 20", "3rd of January", "January 3", "christmas day") as the handler
         * reads it: the calendar date form, a bare day number given its ordinal suffix, the month capitalised, and "the"
         * dropped (#2698).
         */
        private fun reminderDateToken(raw: String): String {
            // "next tuesday the 5th": the date is the 5th; the weekday and "this"/"next" are not part of the date (#2698).
            // A spoken ordinal ("the twentieth") reads as its digit ordinal ("the 20th"), so both forms give one reply (#2729).
            val spoken = raw.trim().lowercase().replace(Regex("""\s+"""), " ")
            val words = SpokenDayOrdinals.withDayDigits(spoken).split(" ")
                .filter { it != "the" && it != "this" && it != "next" && it !in WEEKDAY_WORDS_FOR_DATE }
            if (words == listOf("christmas", "day")) return "Christmas"
            return words.joinToString(" ") { word ->
                when {
                    word == "of" -> word
                    word.all { it.isDigit() } -> ordinalOf(word.toInt())
                    word[0].isDigit() -> word
                    else -> word.replaceFirstChar { it.uppercase() }
                }
            }
        }

        internal val WEEKDAY_WORDS_FOR_DATE = setOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")

        /** The English ordinal of [day] (1 to 31): "1st", "2nd", "3rd", "11th", "20th". */
        internal fun ordinalOf(day: Int): String = when {
            day in 11..13 -> "${day}th"
            day % 10 == 1 -> "${day}st"
            day % 10 == 2 -> "${day}nd"
            day % 10 == 3 -> "${day}rd"
            else -> "${day}th"
        }

        private fun normalizeDayName(day: String): String = when (day) {
            "mon" -> "monday"
            "tue", "tues" -> "tuesday"
            "wed" -> "wednesday"
            "thu", "thur", "thurs" -> "thursday"
            "fri" -> "friday"
            "sat" -> "saturday"
            "sun" -> "sunday"
            else -> day
        }

        private fun parseWorldTimeLocation(raw: String): String? =
            raw
                .replace(Regex("""\b(right\s+now|currently|now)\b""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""[?!.]+$"""), "")
                .trim()
                .takeIf { it.isNotBlank() }

        // ── Public surface for tests and callers ─────────────────────────────

        /** Lightweight result type returned by [matchQuickIntent]. */
        data class QuickIntent(
            val action: String,
            val params: Map<String, String> = emptyMap(),
        )

        /**
         * Regex-only intent match — no classifier, no fallthrough.
         * Returns [QuickIntent] when a regex pattern matches, or null otherwise.
         */
        fun matchQuickIntent(input: String): QuickIntent? {
            return when (val result = QuickIntentRouter().routeSingle(input)) {
                is RouteResult.RegexMatch -> QuickIntent(result.intent.intentName, result.intent.params)
                // NeedsSlot is still a successful regex match — intent is known, slot fill pending.
                is RouteResult.NeedsSlot -> QuickIntent(result.intent.intentName, result.intent.params)
                else -> null
            }
        }

        /**
         * Parses a human-readable time string into "HH:mm" 24-hour format.
         * Handles: "5pm", "9:30am", "14:00", "9 o'clock".
         * Returns null if the string cannot be parsed.
         */
        internal fun resolveTime(input: String): String? {
            val cleaned = input.lowercase().trim()
                .replace(Regex("""\s*(o'clock|oclock)\s*"""), "")
                .trim()
            val timeRegex = Regex("""(\d{1,2})(?::(\d{2}))?\s*(am|pm|a\.?m\.?|p\.?m\.?)?""")
            val match = timeRegex.find(cleaned) ?: return null
            var hours = match.groupValues[1].toIntOrNull() ?: return null
            val minutes = match.groupValues[2].toIntOrNull() ?: 0
            val meridiem = match.groupValues[3].replace(".", "").lowercase()
            if (meridiem == "pm" && hours < 12) hours += 12
            if (meridiem == "am" && hours == 12) hours = 0
            if (hours !in 0..23 || minutes !in 0..59) return null
            return "${hours.toString().padStart(2, '0')}:${minutes.toString().padStart(2, '0')}"
        }

        /**
         * Resolves a relative or day-name date string into an ISO-8601 "YYYY-MM-DD" string.
         * Handles: "today", "tomorrow", "next monday" … "next sunday".
         * Returns null if the string cannot be resolved.
         */
        internal fun resolveDate(input: String, today: LocalDate = LocalDate.now()): String? {
            val normalized = input.lowercase().trim()
            return when (normalized) {
                "today" -> today.format(DateTimeFormatter.ISO_LOCAL_DATE)
                "tomorrow" -> today.plusDays(1).format(DateTimeFormatter.ISO_LOCAL_DATE)
                else -> {
                    val isThis = normalized.startsWith("this ")
                    val dayName = normalized.removePrefix("next ").removePrefix("this ").trim()
                    val dow: DayOfWeek = when (dayName) {
                        "monday" -> DayOfWeek.MONDAY
                        "tuesday" -> DayOfWeek.TUESDAY
                        "wednesday" -> DayOfWeek.WEDNESDAY
                        "thursday" -> DayOfWeek.THURSDAY
                        "friday" -> DayOfWeek.FRIDAY
                        "saturday" -> DayOfWeek.SATURDAY
                        "sunday" -> DayOfWeek.SUNDAY
                        else -> return null
                    }
                    val date = if (isThis && today.dayOfWeek == dow) today
                               else today.with(TemporalAdjusters.next(dow))
                    date.format(DateTimeFormatter.ISO_LOCAL_DATE)
                }
            }
        }

        /**
         * String-based overload of [parseTimerDuration] for direct testing.
         * Returns total duration in seconds, or null if no duration pattern is found.
         */
        fun parseTimerDuration(input: String): Int? {
            val regex = Regex(
                """(\d+)\s*(hours?|hrs?|minutes?|mins?|seconds?|secs?|h|m|s)(?:\s+(?:and\s+)?(\d+)\s*(minutes?|mins?|seconds?|secs?|m|s))?""",
                RegexOption.IGNORE_CASE,
            )
            val match = regex.find(input) ?: return null
            val amount1 = match.groupValues[1].toIntOrNull() ?: 0
            val unit1 = normalizeTimeUnit(match.groupValues[2])
            var total = toSeconds(amount1, unit1)
            if (match.groupValues[3].isNotEmpty()) {
                val amount2 = match.groupValues[3].toIntOrNull() ?: 0
                val unit2 = normalizeTimeUnit(match.groupValues[4])
                total += toSeconds(amount2, unit2)
            }
            return total
        }
    }
}
