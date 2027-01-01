package com.kernel.ai.core.skills

import android.content.Context
import android.content.pm.ApplicationInfo
import android.provider.Settings
import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * ADR-0023 frames 2 to 4 (#2634): negation, statement and question. A clause that a frame owns is talked about, not
 * asked for, so the router never runs a command from it. The frame hands the turn to the model. Frame 5 (remind,
 * #2635) is below: its task is never run either, and the reminder takes it as an item. Frames 6 to 7 (remember, don't
 * forget, #2636) hold their readers in the second half of this object; QuickIntentRouter applies them.
 *
 * Every check reads the lead-stripped clause. A leading adjunct (a time or a day: "tomorrow", "at 5pm", "on Friday",
 * "after lunch") may sit before the frame head, so the head is checked after it. The checks are regex only: a frame
 * never calls the classifier, and it never sees the text it frames.
 */
internal object RouterFrames {

    /** A leading time or day adjunct, with its separator. One match takes one adjunct; the caller strips in a loop. */
    private val ADJUNCT_RE = Regex(
        """^(?:tonight|today|tomorrow|this\s+(?:morning|afternoon|evening|arvo)|in\s+the\s+(?:morning|afternoon|evening|arvo)""" +
            """|on\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)""" +
            """|(?:next|this)\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|week|weekend)""" +
            """|after\s+(?:lunch|dinner|breakfast|work|school|tea|arvo)""" +
            """|at\s+(?:noon|midnight)|at\s+\d{1,2}(?::\d{2})?(?:\s*[ap]\.?m\b\.?)?|\d{1,2}(?::\d{2})?\s*[ap]\.?m\b\.?)(?:,\s*|\s+)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Frame 2. A negated command at the head of the clause. Moved from QuickIntentRouter (#2566). The subject may come
     * before the negation; a negation after a content verb is not a head. "don't forget" and "don't let me forget" are
     * not negations, because "forget" is not a command verb here.
     */
    private val NEGATED_COMMAND_HEAD_RE = Regex(
        """^(?:(?:so|but|oh|um|well|and|no|nah|ok|okay|hey|please)[,]?\s+)?(?:(?:why|how\s+come)\s+(?:you\s+)?(?:(?:didn|won|can|haven|hasn|wouldn|couldn)['’]?t|did\s+not|will\s+not|can\s+not|could\s+not|would\s+not|have\s+not|has\s+not)\s+(?:you\s+)?|(?:(?:i|you|it|we|he|she|they|jandal)\s+)?(?:(?:still|just)\s+)?(?:can['’]?t|can\s+not|cannot|won['’]?t|didn['’]?t|did\s+not|doesn['’]?t|does\s+not|don['’]?t|do\s+not|isn['’]?t|is\s+not|aren['’]?t|are\s+not|wasn['’]?t|was\s+not|shouldn['’]?t|wouldn['’]?t|couldn['’]?t|haven['’]?t|hasn['’]?t|have\s+not|has\s+not|never|no\s+need\s+to|not|(?:it|you|we|they)['’]?s\s+not|(?:you|we|they)['’]?re\s+not|i['’]?m\s+not|i['’]?ve\s+not|you['’]?ve\s+not)\s+(?:(?:just|also|even|really|actually|ever|yet|be|have|been)\s+|(?:want|wanted|need|needed)\s+(?:(?:you|me|us)\s+)?to\s+)*)""" +
            """(?:set|sets|setting|create|created|creating|add|added|adding|make|made|making|start|started|starting|schedule|scheduled|scheduling|book|booked|booking|remind|reminded|reminding|reminds|cancel|cancels|cancelled|canceled|cancelling|canceling|delete|deleted|deleting|remove|removed|removing|clear|cleared|clearing|dismiss|dismissed|dismissing|stop|stopped|stopping|turn|turned|turning|switch|switched|switching|enable|enabled|enabling|disable|disabled|disabling|text|texted|texting|send|sent|sending|call|called|calling|ring|ringing|dial|dialed|dialled|dialing|dialling|play|played|playing|open|opened|opening|save|saved|saving|note|noted|noting|log|logged|logging|remember|remembered|remembering)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Frame 3. A first-person statement that a clock command already happened ("I set an alarm for 7", "I already
     * stopped the timer") or a statement about a clock that is set ("my alarm is set for 7"). Only clock nouns count, so
     * a past-tense list or message request is left to the router.
     */
    private val PAST_CLOCK_STATEMENT_RE = Regex(
        """^(?:(?:i|we)(?:['’]ve|\s+have|\s+had)?\s+(?:(?:already|just|also|now|finally|did)\s+)*""" +
            """(?:set|cancell?ed|stopped|deleted|removed|dismissed|cleared|turned\s+off|switched\s+off|started|ended|paused|reset|silenced)""" +
            """\s+(?:\S+\s+){0,6}?(?:alarms?|timers?|countdowns?|reminders?)\b""" +
            """|(?:(?:already|just|also|now|finally)\s+)*(?:cancell?ed|deleted|removed|dismissed|cleared|stopped|turned\s+off|got\s+rid\s+of)""" +
            """\s+(?:(?!(?:set|add|create|make|start|schedule|book|remind)\b)\S+\s+){0,6}?(?:alarms?|timers?|countdowns?|reminders?)\b(?!.*\b(?:set|add|create|make|start|schedule|book|remind)\b)""" +
            """|my\s+(?:alarm|timer|reminder|countdown)s?\s+(?:is|are|was|were|has\s+been|have\s+been)\b)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Frame 3 (D7, owner 17 Dec 2026). The "need to" head: "I need to", "I have to", "I've got to", "I gotta", "I've gotta",
     * with an optional adverb ("I really need to", "I just gotta"). The clause after it is read by the frame. A cancel or stop
     * stays a Statement, and a HIGH intent never runs from here (rule A).
     */
    private val NEED_TO_HEAD_RE = Regex(
        """^(?:i\s+$ANY_ADVERB(?:need|have)\s+to|i(?:['’]ve\s+|\s+)$ANY_ADVERB(?:got\s+to|gotta))\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** Adverbs allowed before a "need to" head (frame 3, M2). */
    private const val ANY_ADVERB = "(?:(?:really|just|also|actually|still|now|definitely|seriously)\\s+)*"

    /** Adverbs and phrases allowed after "can I" before the command (frame 4, M1 and M2). */
    private const val CAN_I_ADVERB =
        "(?:(?:just|also|really|ever|now|still|even|actually|please|quickly|definitely|seriously)\\s+|go\\s+ahead\\s+and\\s+)*"

    /** Command verbs that start a command clause. Shared by the question head and the joined-command check (H2). */
    internal const val COMMAND_HEAD =
        "set|setting|cancel|cancelling|stop|stopping|delete|remove|clear|dismiss|add|create|make|start|book|schedule|" +
            "remind|text|send|call|play|turn|switch|enable|disable|save|note|write|reset|pause|end|ring|dial|message|" +
            "email|open|navigate|wake|lock|unlock|tell|find|check|show|get\\s+rid"

    /** Frame 4. A question about acting: "should I", "did I", "how do I", "what happens if I", "can I" before a command verb. */
    private val QUESTION_ABOUT_ACTING_RE = Regex(
        """^(?:should|did|can|how\s+(?:do|can)|what\s+happens\s+if|what\s+if)\s+i\s+""" +
            """$CAN_I_ADVERB""" +
            """(?:$COMMAND_HEAD)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Frame 4 (#2769): a question about a timer. An interrogative lead ("is", "are", "would", "could", "will", "why is",
     * "how long is", "what is", "what's"), then "a <duration> timer" or "a timer for <duration>". The tail after the
     * timer ("enough for rice", "too long") is not read. A command after it is a separator plus a command head, which the
     * joined check catches. The duration is digits or written-out words, read as the set_timer patterns read it.
     */
    private const val TIMER_QUESTION_LEAD =
        """^(?:(?:why\s+)?(?:is|are|would|could|will|was)|how\s+long\s+(?:is|would|will)|what\s+(?:is|would)|what['’]s)\s+(?:it\s+)?"""
    private const val TIMER_QUESTION_DURATION =
        """(?:\d+|half\s+an\s+hour|(?:$WRITTEN_TENS)(?:[\s-]+(?:$WRITTEN_UNITS))?|$WRITTEN_TEENS|ten|$WRITTEN_UNITS|an?)""" +
            """(?:\s*|-)(?:hours?|hrs?|minutes?|mins?|seconds?|secs?)\b"""
    private const val TIMER_QUESTION_NOUN = """(?:(?:a|an|the|my|this|that|one)\s+)(?:[a-z]+\s+)?timer\b"""

    /** A clock time or a short clock reading: "7am", "7:30 pm", "6:30". Used by the alarm and reminder question frames. */
    private const val QUESTION_CLOCK = """(?:\d{1,2}(?::\d{2})?\s*[ap]\.?m\b\.?|\d{1,2}:\d{2}\b)"""

    private val QUESTION_ABOUT_TIMER_RES = listOf(
        Regex(TIMER_QUESTION_LEAD + "(?:(?:a|an|the|my|this|that|one)\\s+)?" + TIMER_QUESTION_DURATION + "\\s+(?:[a-z]+\\s+)?timers?\\b", RegexOption.IGNORE_CASE),
        Regex(TIMER_QUESTION_LEAD + TIMER_QUESTION_NOUN + "\\s+for\\s+" + TIMER_QUESTION_DURATION, RegexOption.IGNORE_CASE),
    )

    /** ADR-0023 noun-phrase question frame (#2787, owner 19 Dec 2026). Not for polite passive requests (see [POLITE_PASSIVE_RE]). */
    private val NOUN_PHRASE_QUESTION_RES = listOf(
        // ADR-0023 noun-phrase question frame (#2787, owner 19 Dec 2026): an interrogative lead, a determiner, a clock
        // value, then an alarm or reminder noun: "is a 7am alarm too early", "would a 6am alarm be too early".
        Regex(TIMER_QUESTION_LEAD + "(?:a|an|the|my|this|that|one)\\s+" + QUESTION_CLOCK + "\\s+(?:[a-z]+\\s+)?(?:alarms?|reminders?)\\b", RegexOption.IGNORE_CASE),
        // The slot-then-tail shape: "is 6:30 too early for an alarm", "is 20 minutes too long for a timer".
        Regex(
            TIMER_QUESTION_LEAD + "(?:$QUESTION_CLOCK|$TIMER_QUESTION_DURATION)\\s+(?:too\\s+(?:early|late|long|short)|early|late)\\s+for\\s+" +
                "(?:an?|the|my)\\s+(?:alarms?|timers?|reminders?)\\b",
            RegexOption.IGNORE_CASE,
        ),
    )

    /**
     * A status question about one of the user's own timers, with its duration ("is my 20 minute timer finished", "how
     * long is my 20 minute timer", "what's the 20 minute timer at"). Its group 1 is the tail after the timer noun. It is
     * read by [timerStatusRead] and routes to get_timer_remaining. A tail that is anything else stays a framed question.
     */
    private val TIMER_STATUS_RE = Regex(
        TIMER_QUESTION_LEAD + "(?:my|the|this|that)\\s+" + TIMER_QUESTION_DURATION + "\\s+(?:[a-z]+\\s+)?timer\\b(.*)$",
        RegexOption.IGNORE_CASE,
    )

    private val STATUS_TAIL_RE = Regex(
        """^(?:(?:still\s+)?(?:running|going|left|remaining|finished|done|up|over|ready|at|off|gone\s+off))?(?:\s+(?:yet|now))?\s*[.?!]*$""",
        RegexOption.IGNORE_CASE,
    )

    /** True when [clause] is a timer status question (see [TIMER_STATUS_RE]): a read, not a command, and never a framed question. */
    fun timerStatusRead(clause: String): Boolean {
        val match = TIMER_STATUS_RE.matchEntire(withoutAdjunct(clause).trim()) ?: return false
        return STATUS_TAIL_RE.matches(match.groupValues[1].trim())
    }

    /**
     * A polite passive request ("could a 6am alarm be set for tomorrow", "can it be added to my list"): a request, not a
     * question. It never becomes a framed Question (#2634 review, LOW).
     */
    private val POLITE_PASSIVE_RE = Regex(
        """^(?:could|can|would|will)\s+.*\bbe\s+(?:set|added|made|created|scheduled|booked|moved|cancelled|canceled|deleted|removed|stopped|started)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Frame 5 head for "remind me that <statement>" (#2744): a memory or a fall-through, never a command. */
    private val REMIND_THAT_HEAD_RE = Regex(
        """^$REMIND_THAT_LEADS(?:remind\s+(?:me|us)\s*,?\s*that\b)""",
        RegexOption.IGNORE_CASE,
    )

    /** The remind-that clause anywhere in a text (after a separator, or inside a larger request). */
    private val REMIND_THAT_ANYWHERE_RE = Regex("""\bremind\s+(?:me|us)\s*,?\s*that\b""", RegexOption.IGNORE_CASE)

    /** True when [text] holds a "remind me that" clause anywhere (#2634 review round 2): its embedded command never routes. */
    fun containsRemindThat(text: String): Boolean = REMIND_THAT_ANYWHERE_RE.containsMatchIn(text)

    /** True when [clause] starts with "remind me that" (after an adjunct): a framed statement (#2744). */
    fun isRemindThat(clause: String): Boolean = REMIND_THAT_HEAD_RE.containsMatchIn(withoutAdjunct(clause).trim())

    /**
     * The lead words that may come before "remind me that" (#2634 review round 2): "don't forget to", "remember to",
     * "I need you to", "can / could / would you", "please", "Jandal", "hey" and the connectors. Each is optional and may
     * repeat, so a lead the router already strips and one it does not are both covered by one pattern.
     */
    private const val REMIND_THAT_LEADS =
        "(?:(?:(?:don['’]?t\\s+forget|remember|i\\s+need\\s+you|(?:can|could|would|will)\\s+you|please|jandal|hey|so|and|then|ok|okay|um|to)" +
            "(?:\\s+to)?\\s*,?\\s+)*)"

    /** The debug-only settings key that bypasses the frame steps (ADR-0023 migration). Set to 1 with adb to compare. */
    const val BYPASS_SETTING = "jandal_router_frames_bypass"

    /** True only in a debuggable build with [BYPASS_SETTING] = 1. Release builds ignore the setting (as #2641 does). */
    fun bypassEnabled(context: Context): Boolean {
        if (!BuildConfig.DEBUG || (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0) return false
        return try {
            Settings.Global.getInt(context.contentResolver, BYPASS_SETTING, 0) == 1
        } catch (_: Exception) {
            false
        }
    }

    /** The clause with its leading adjunct removed, up to three adjuncts ("tomorrow at 5 don't cancel the alarm"). */
    fun withoutAdjunct(clause: String): String {
        var text = clause.trim()
        repeat(3) {
            val match = ADJUNCT_RE.find(text) ?: return text
            text = text.substring(match.range.last + 1).trim()
        }
        return text
    }

    /** Frame 3 (D7): the payload's own first token is a clock verb, so its set_alarm or set_timer match starts at its start. */
    private val CLOCK_PAYLOAD_HEAD_RE = Regex(
        """^(?:set|sets|setting|create|make|add|book|schedule|start|wake)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when [payload] (frame 3, D7) starts with a clock verb, so a clock match begins at its first token. */
    fun startsWithClockVerb(payload: String): Boolean = CLOCK_PAYLOAD_HEAD_RE.containsMatchIn(payload.trim())

    /** #2815: a wh-question about acting ("what time should I turn on the heater", "what should I set"). A Question frame. */
    private val WH_QUESTION_ACTING_RE = Regex(
        """^(?:what|which|when|where|why|how)\s+(?:[a-z']+\s+){0,3}?(?:should|would|could|can|do|shall)\s+i\s+$CAN_I_ADVERB(?:$COMMAND_HEAD)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** #2815: a search or ask wrapped round a how/what question ("search for how to turn on the oven"). A Question frame. */
    private val SEARCH_HOW_RE = Regex(
        """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:search|look|google|find|ask)\s+(?:(?:for|up|out|on)\s+)*(?:how|what|when|where|why|whether|if)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** #2811: a reminder item that carries a set or start timer command after "and" ("... and set a timer for 10 minutes"). */
    private val JOINED_TIMER_ITEM_RE = Regex(
        """\band\s+(?:set|start)\s+(?:(?:a|an|the|my)\s+)?(?:[^\s,;.]+\s+){0,3}?(?:timers?|countdowns?)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when a reminder [text] joins a timer command to its item ("... and set a timer for 10 minutes"). Such a reminder falls through. */
    fun joinedTimerItem(text: String): Boolean = JOINED_TIMER_ITEM_RE.containsMatchIn(text)

    /** One reminder head read by [cleanReminderHead]: the item, and the clock time when the head gives one. */
    data class CleanHead(val item: String, val time: String?)

    private val BARE_HOUR_RANGE_HEAD_RE = Regex(
        """^(?:(?:can|could|would)\s+you\s+|please\s+)?remind\s+me\s+(?:at|by)\s+(\d{1,2})\s+to\s+\d{1,2}(?:\s*[ap]\.?m\b\.?)?\s+to\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val SPOKEN_MINUTE_HEAD_RE = Regex(
        """^(?:(?:can|could|would)\s+you\s+|please\s+)?remind\s+me\s+(?:at|by)\s+((?:quarter|fifteen|twenty(?:[\s-]five)?|twenty|ten|five)\s+to\s+\S+)\s+to\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val TASK_DATE_OR_JOIN_RE = Regex(
        """\b(?:on|by|at|next|this|today|tomorrow|tonight|and|or|then|but|so|also)\b|\d""",
        RegexOption.IGNORE_CASE,
    )
    /** A tail with a day, a time word, a minute phrase or a self-correction is not a plain dropped tail: the framed reader keeps it. */
    private val TAIL_UNSAFE_RE = Regex(
        """\b(?:tomorrow|today|tonight|morning|afternoon|evening|night|arvo|am|pm|monday|tuesday|wednesday|thursday|friday|saturday|""" +
            """sunday|past|to|half|quarter|cheers|thanks|mate|ta|i|actually|sorry|wait|scratch|no|not|on|at|by|every|each|""" +
            """one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty|fifty)\b|\d""",
        RegexOption.IGNORE_CASE,
    )
    private val CLOCK_TAIL_HEAD_RE = Regex(
        """^(?:(?:can|could|would)\s+you\s+|please\s+)?remind\s+me\s+(?:to|about)\s+(\S.*?)\s+(?:at|by)\s+(\d{1,2}(?::\d{2})?(?:\s*[ap]\.?m\b\.?)?)\s+(.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * #2811: a reminder head read whole. A bare-hour range ("remind me at 7 to 8 to call mum") gives the task with no time, so
     * the time is asked. A spoken minute to an hour ("remind me at twenty to 1 to call mum") gives its clock time. A clock
     * with a dropped tail ("remind me to call the plumber at 5 that he's late") keeps the tail in the item. Null for any other
     * head, which the framed reader handles as before.
     */
    /** A clock with a spoken-minute or sign-off tail ("at 5 thirty", "at 5 sharp", "at 5 o'clock"): the reader cannot place it, so the reminder falls through. */
    private val GARBLED_CLOCK_TAIL_RE = Regex(
        """^(?:(?:can|could|would)\s+you\s+|please\s+)?remind\s+me\s+(?:to|about)\s+\S.*?\s+(?:at|by)\s+\d{1,2}(?::\d{2})?(?:\s*[ap]\.?m\b\.?)?\s+""" +
            """(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty|fifty|quarter|half|""" +
            """cheers|thanks|mate|ta)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when a reminder head has a clock with a garbled tail; see [GARBLED_CLOCK_TAIL_RE]. */
    fun garbledClockTail(clause: String): Boolean =
        GARBLED_CLOCK_TAIL_RE.containsMatchIn(clause.trim()) || GARBLED_AT_HEAD_RE.containsMatchIn(clause.trim())

    /** A head "remind me at 5 thirty to call mum": the spoken minute after the clock is not read, so the reminder falls through. */
    private val GARBLED_AT_HEAD_RE = Regex(
        """^(?:(?:can|could|would)\s+you\s+|please\s+)?remind\s+me\s+(?:at|by)\s+\d{1,2}\s+""" +
            """(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty|fifty|quarter|half|sharp)\s+to\b""",
        RegexOption.IGNORE_CASE,
    )

    /** A clock read with a filler after it ("at 5 o'clock", "at 5 sharp", "at 5 sharp please"): the filler is part of the clock. */
    private val CLOCK_FILLER_TAIL_RE = Regex(
        """^(?:o['’]?clock|sharp)(?:\s+(?:please|thanks))?[\s.!?]*$""",
        RegexOption.IGNORE_CASE,
    )

    private val CLOCK_FILLER_LEAD_RE = Regex("""^(?:o['’]?clock|sharp)\s+""", RegexOption.IGNORE_CASE)

    fun cleanReminderHead(clause: String): CleanHead? {
        val text = clause.trim()
        // "10 to 6" and "5 to 6" are minute steps (ten to six, five to six), not an hour range: the framed reader keeps them.
        BARE_HOUR_RANGE_HEAD_RE.matchEntire(text)?.let { m ->
            val first = m.groupValues[1].toInt()
            if (first in 5..59 && (first % 5 == 0 || first >= 13)) return null
            return CleanHead(m.groupValues[2].trim(), null)
        }
        SPOKEN_MINUTE_HEAD_RE.matchEntire(text)?.let { m ->
            val phrase = minuteToHourPhrase(m.groupValues[1]) ?: return null
            // The framed reader's own clock for "N to H" (toHourClock, as remindTail reads it) first, so "quarter to 8" is pm; the
            // phrase itself when that reader has no clock for it ("quarter to 1" is pinned to the day, 12:45).
            val (minuteWord, hourDigits) = phrase.split(" to ")
            val time = toHourClock(minuteWord, hourDigits) ?: phrase
            return CleanHead(m.groupValues[2].trim(), time)
        }
        CLOCK_TAIL_HEAD_RE.matchEntire(text)?.let { m ->
            // A task with its own day ("call mum on the 20th at 7") or a joined clause is not a dropped tail: the framed reader keeps it.
            val task = m.groupValues[1].trim()
            if (TASK_DATE_OR_JOIN_RE.containsMatchIn(task)) return null
            val raw = m.groupValues[3].trim()
            if (CLOCK_FILLER_TAIL_RE.matchEntire(raw) != null) return CleanHead(task, m.groupValues[2])
            // #2819: "o'clock" or "sharp" right after the clock is part of the clock: "at 9 o'clock about the report" keeps
            // "about the report" as the item tail.
            val tail = raw.replace(CLOCK_FILLER_LEAD_RE, "").trim()
            if (tail.isEmpty()) return CleanHead(task, m.groupValues[2])
            if (TAIL_UNSAFE_RE.containsMatchIn(tail)) return null
            val (clock, dropped) = reminderClockTail("${m.groupValues[2]} $tail")
            if (dropped == null) return null
            return CleanHead("$task $dropped", clock)
        }
        return null
    }

    /**
     * #2811: a reminder time with a dropped tail ("at 5 that he's late", "at 9 about the report"). Returns the clock and the
     * tail, which belongs to the item. A day or time word after the clock is not a tail, and the time stays whole.
     */
    private val CLOCK_TAIL_RE = Regex(
        """^(\d{1,2}(?::\d{2})?(?:\s*[ap]\.?m\b\.?)?)\s+(?!(?:today|tomorrow|tonight|on|at|by|to|this|next|every|in|the|morning|afternoon|evening|night|am|pm|a\.m|p\.m|please|thanks|thank|mate|monday|tuesday|wednesday|thursday|friday|saturday|sunday|and|or|then|but|so|also|because|when|if)\b)([a-z].*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** The clock part and the dropped tail of a reminder time phrase; the tail is null when there is none. */
    fun reminderClockTail(time: String): Pair<String, String?> {
        val match = CLOCK_TAIL_RE.matchEntire(time.trim()) ?: return time to null
        return match.groupValues[1] to match.groupValues[2].trim()
    }

    private val SPOKEN_MINUTE_WORDS = mapOf(
        "quarter" to "quarter", "fifteen" to "15", "twenty five" to "25", "twenty-five" to "25", "twenty" to "20", "ten" to "10", "five" to "5",
    )
    private val SPOKEN_HOUR_WORDS = listOf(
        "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
    )
    private val MINUTE_TO_HOUR_RE = Regex(
        """^(quarter|fifteen|twenty(?:[\s-]five)?|twenty|ten|five)\s+to\s+(one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|\d{1,2})$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * #2811: a spoken minute step to an hour ("twenty to 1", "quarter to one") as a digit phrase the clock reads ("20 to 1",
     * "quarter to 1"). Null when the phrase is not one. A bare digit minute ("7 to 8") is an hour range, not this.
     */
    fun minuteToHourPhrase(raw: String): String? {
        val match = MINUTE_TO_HOUR_RE.matchEntire(raw.trim().lowercase()) ?: return null
        val minute = match.groupValues[1].replace(Regex("""[\s-]+"""), " ").let { SPOKEN_MINUTE_WORDS[it] } ?: return null
        val hourWord = match.groupValues[2]
        val hour = if (hourWord.all { it.isDigit() }) hourWord.toInt() else SPOKEN_HOUR_WORDS.indexOf(hourWord) + 1
        if (hour !in 1..12) return null
        return "$minute to $hour"
    }

    /**
     * A separator, then a command head ("don't call mum, call dad", "…so set an alarm"). When a frame head is joined to
     * a command this way, the clause is not framed and falls through unframed, as before this PR, until the PR 6 clause split.
     */
    private val JOINED_COMMAND_RE = Regex(
        """(?:[,;.?!]|\s(?:so|but|and|then)\s)\s*""" +
            """(?:(?:can|could|would|will|please|just|now|instead|also|then)\s+)*""" +
            """(?!make\s+sure|end\s+of|play\s+it\s+safe)(?:you\s+)?(?:$COMMAND_HEAD)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when [text] holds a separator followed by a command head (see [JOINED_COMMAND_RE]). */
    fun joinedToCommand(text: String): Boolean = JOINED_COMMAND_RE.containsMatchIn(text)

    /** #2900: a reminder task that joins an alarm, timer or on/off command ("call mum and set an alarm for 6") would drop that command. */
    private val JOINED_ALARM_RE = Regex(
        """(?:^|\s)(?:and|then|so|but)\s+(?:(?:can|could|would|will|please|just|now|also|then)\s+)*""" +
            """(?:(?:set|cancel|create|make|add|start|stop)\s+(?:an?\s+|the\s+|my\s+)?(?:alarm|timer|reminder)s?\b|wake\s+me(?:\s+up)?\b)""",
        RegexOption.IGNORE_CASE,
    )
    fun joinedAlarmOrTimer(text: String): Boolean = JOINED_ALARM_RE.containsMatchIn(text)

    /** What a clause with a frame head is: framed (no command runs), or joined to a command (unframed fall-through). */
    sealed interface Verdict {
        data class Framed(val frame: FallThroughFrame) : Verdict
        data object Joined : Verdict
    }

    /** The verdict for [clause] (frames 2 to 4), or null when no frame owns it. Regex only. */
    fun verdictOf(clause: String, politeQuestion: Boolean): Verdict? {
        val head = withoutAdjunct(clause)
        val (frame, end) = frameHead(head, politeQuestion) ?: return null
        return if (JOINED_COMMAND_RE.containsMatchIn(head.substring(end))) Verdict.Joined else Verdict.Framed(frame)
    }

    /** The frame whose head starts [head], with the index just past the head match. */
    private fun frameHead(head: String, politeQuestion: Boolean): Pair<FallThroughFrame, Int>? {
        if (!politeQuestion) {
            NEGATED_COMMAND_HEAD_RE.find(head)?.let { return FallThroughFrame.Negation to it.range.last + 1 }
        }
        PAST_CLOCK_STATEMENT_RE.find(head)?.let { return FallThroughFrame.Statement to it.range.last + 1 }
        QUESTION_ABOUT_ACTING_RE.find(head)?.let { return FallThroughFrame.Question to it.range.last + 1 }
        WH_QUESTION_ACTING_RE.find(head)?.let { return FallThroughFrame.Question to it.range.last + 1 }
        SEARCH_HOW_RE.find(head)?.let { return FallThroughFrame.Question to it.range.last + 1 }
        QUESTION_ABOUT_TIMER_RES.firstNotNullOfOrNull { it.find(head) }?.let { return FallThroughFrame.Question to it.range.last + 1 }
        if (!POLITE_PASSIVE_RE.containsMatchIn(head)) {
            NOUN_PHRASE_QUESTION_RES.firstNotNullOfOrNull { it.find(head) }?.let { return FallThroughFrame.Question to it.range.last + 1 }
        }
        return null
    }

    /**
     * The clause after "I need to" / "I have to" / "I've got to" (frame 3, D7), or null when [clause] has no such head.
     * The caller decides whether that clause is a direct request.
     */
    fun needToRemainder(clause: String): String? = NEED_TO_HEAD_RE.matchEntire(withoutAdjunct(clause))?.groupValues?.get(1)?.trim()

    /** The clause after a leading "I need to" with no adjunct removed. The debug bypass uses it, as the pre-PR lead did. */
    fun needToPayload(clause: String): String? = NEED_TO_HEAD_RE.matchEntire(clause.trim())?.groupValues?.get(1)?.trim()

    /**
     * Frame 4 (owner 17 Dec 2026): the payload after "can I" (adjunct removed), or null when [clause] is not a "can I"
     * question. Only the "can I" head is a candidate to run; "should I", "did I" and the rest stay framed.
     */
    fun canIPayload(clause: String): String? =
        CAN_I_PAYLOAD_RE.matchEntire(withoutAdjunct(clause).trim())?.groupValues?.get(1)?.trim()

    private val CAN_I_PAYLOAD_RE = Regex("""^can\s+i\s+$CAN_I_ADVERB(\S.*)$""", RegexOption.IGNORE_CASE)

    /**
     * Capability markers (owner 17 Dec 2026): a "can I" payload with one of these asks about a capability (here, at once,
     * while, without, through Jandal), not a plain command, so it stays a Question.
     */
    private val CAPABILITY_MARKER_RE = Regex(
        """\b(?:from\s+here|on\s+(?:this|here)|on\s+my\s+phone|(?:through|with|using)\s+(?:jandal|you|the\s+app)""" +
            """|from\s+the\s+lock\s+screen|while\s+(?:the|i|it|you|my|we|this|that|they|he|she|someone|there)\b""" +
            """|without|at\s+once|at\s+the\s+same\s+time|more\s+than\s+one)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when a "can I" payload holds a capability marker (frame 4, owner 17 Dec 2026). */
    fun hasCapabilityMarker(payload: String): Boolean = CAPABILITY_MARKER_RE.containsMatchIn(payload)

    /** True when [text] starts with a negated command head (frame 2). The bypass uses it for the pre-PR negation check. */
    fun negatedHead(text: String): Boolean = NEGATED_COMMAND_HEAD_RE.containsMatchIn(text)

    /**
     * The punctuation a frame head may carry after its verb (#2622 review): a comma, colon or semicolon, an ellipsis
     * character or three dots. "remember, cancel the alarm", "remember; cancel the alarm" and "remember... cancel the
     * alarm" are all the same head. ICU-safe: the ellipsis is written as a \u escape.
     */
    private const val HEAD_PUNCT = "(?:\\s*(?:[,:;]|\\u2026|\\.\\.\\.))?"

    // ── Frame 5: remind (ADR 0023, #2615, #2582) ────────────────────────────────────────────────────────────────

    private const val REMIND_DAY_FULL =
        "(?:today|tomorrow|tonight|this\\s+(?:morning|afternoon|evening|arvo)|" +
            "(?:this\\s+|next\\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))"
    private const val REMIND_DAY_ABBR = "(?:this\\s+|next\\s+)?(?:mon|tues?|wed|thurs?|fri|sat|sun)"
    private const val REMIND_DAY = "(?:$REMIND_DAY_FULL|$REMIND_DAY_ABBR)"
    /** Words that make the next word a noun in the task ("the sun", "in sat"), so an abbreviation after one is not a day. */
    private const val REMIND_NOUN_LEAD = "the|a|an|this|some|in|to|of|for|with|from|into|my|your|our|his|her|their"
    /**
     * A trailing day (ADR 0023, #2635): a full day word, "on" with any day, or a bare abbreviation that no noun lead
     * comes before. "sit in the sun" keeps "sun" in the task; "buy milk sat" and "call mum fri at 5pm" keep their day.
     * Group 2 of the trail regexes holds it, with any "on" in front.
     */
    private const val REMIND_TRAIL_DAY =
        "(?:on\\s+$REMIND_DAY|$REMIND_DAY_FULL|(?<!\\b(?:$REMIND_NOUN_LEAD)\\s)$REMIND_DAY_ABBR)"
    private const val REMIND_DAY_PART = "(?:morning|afternoon|evening|night|arvo)"
    private const val REMIND_CLOCK = "(?:noon|midnight|\\d{1,2}(?::\\d{2})?(?:\\s*[ap]\\.?m\\b\\.?)?)"

    /** A duration after "in": "10 minutes", "2 hours", "an hour", "half an hour", or a bare number (#2694). */
    private const val REMIND_DURATION =
        "(?:half\\s+an\\s+hour|an?\\s+hour|an?\\s+minute|\\d{1,3}\\s*(?:minutes?|mins?|hours?|hrs?)|\\d{1,3})"

    /** A reminder's own time or day, said before the task: "for 5pm", "for tomorrow at 9", "on friday", "tomorrow", "in 10 minutes", "later". */
    private const val REMIND_WHEN =
        "(?:in\\s+$REMIND_DURATION|later|(?:(?:at|by|for|on)\\s+)?(?:$REMIND_DAY(?:\\s+$REMIND_DAY_PART)?(?:\\s+(?:at|by|for)\\s+$REMIND_CLOCK(?:\\s+$REMIND_DAY_PART)?)?" +
            "|$REMIND_CLOCK(?:\\s+$REMIND_DAY_PART)?(?:\\s+(?:on\\s+)?$REMIND_DAY)?))"

    /**
     * The remind heads. Group 1 is the time or day said before "to" (empty when none); group 2 is the task X. The task
     * is never run: the frame reads it for its clock check and for its own time, then hands the reminder over.
     */
    private val REMIND_HEADS: List<Regex> = listOf(
        "^(?:please\\s+)?(?:(?:can|could|would)\\s+you\\s+)?remind\\s+(?:me|us)(?:\\s+($REMIND_WHEN))?\\s+(?:to|about)\\s+(\\S.*)$",
        "^(?:please\\s+)?(?:(?:can|could|would)\\s+you\\s+)?(?:set|add|make|create)\\s+(?:me\\s+)?(?:an?\\s+)?reminder" +
            "(?:\\s+($REMIND_WHEN))?\\s+(?:to|about)\\s+(\\S.*)$",
        "^reminder(?:\\s+($REMIND_WHEN))?\\s+(?:to|about)\\s+(\\S.*)$",
        "^(?:please\\s+)?(?:remember$HEAD_PUNCT|(?:don't|do\\s+not)\\s+forget$HEAD_PUNCT)\\s+to\\s+remind\\s+(?:me|us)" +
            "(?:\\s+($REMIND_WHEN))?\\s+(?:to|about)\\s+(\\S.*)$",
        "^(?:please\\s+)?(?:don't|do\\s+not)\\s+let\\s+me\\s+forget$HEAD_PUNCT\\s+(?:to|about)\\s+()(\\S.*)$",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    /**
     * Frame 5, "remind me <time or day> that S" (#2803): "remind me at 5 that the bins go out", "remind me tomorrow that …",
     * "remind me on Friday that …". Group 1 is the when, group 2 is S. S is the item verbatim, so the time never reads
     * as an alarm. Without a when, "remind me that S" stays a framed statement (#2744).
     */
    private val REMIND_WHEN_THAT_RE = Regex(
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\s+(.+?)\s*,?\s+that\b(?:\s+(\S.*))?$""",
        RegexOption.IGNORE_CASE,
    )

    /** One word a remind when may hold (#2803): a day, a day part, a clock, a number word, "half", "past", "am", "pm". */
    private val REMIND_WHEN_WORD_RE = Regex(
        """(?:at|by|for|on|around|about|this|next|in|the|a|an|tonight|today|tomorrow|later|morning|afternoon|evening|arvo|night""" +
            """|noon|midday|midnight|half|quarter|past|to|hours?|hrs?|minutes?|mins?|o['’]?clock|am|pm|[ap]\.?m\.?""" +
            """|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty|fifty|sixty""" +
            """|monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun""" +
            """|\d{1,3}(?:[:.]\d{2})?(?:[ap]\.?m\.?)?)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * "N to H" as a clock by the calendar rule (#2807 round 4): "10 to 6" is 5:50, "quarter to 1" is 0:45, so "at 10 to 6
     * to call mum" is 17:50. N counts minutes only when it is a multiple of 5 or 13 or more, as in the legacy rule. A bare
     * hour ("7 to 8") returns null and keeps the old reading.
     */
    private const val NUMBER_WORD_ALT =
        "one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty"

    private val NUMBER_WORDS = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty",
    )

    fun toHourClock(minute: String, hour: String): String? {
        val word = minute.lowercase()
        val before = word.toIntOrNull()
            ?: if (word == "quarter") 15 else NUMBER_WORDS.indexOf(word).takeIf { it > 0 }
            ?: return null
        if (before !in 5..59 || (before % 5 != 0 && before < 13)) return null
        // A spoken hour ("quarter to six", #2654) reads as its digit, as a digit hour does.
        val h = hour.toIntOrNull() ?: NUMBER_WORDS.indexOf(hour.lowercase()).takeIf { it > 0 }
            ?: when (hour.lowercase()) { "midnight" -> 0; "midday", "noon" -> 12; else -> null }
            ?: return null
        val mins = (60 - before).toString().padStart(2, '0')
        // #2900: "five to midnight" is 23:55 (the hour before midnight), "ten to midday" is 11:50.
        if (h == 0) return if (hour.lowercase() == "midnight") "23:$mins" else null
        // "to 1" is 00:45 or 12:45 by the day (pinned, legacy rules): only hours 2 to 23 are placed here.
        if (h !in 2..23) return null
        return "${h - 1}:$mins"
    }

    /** The head time of a remind when with a clock already read ([toHourClock]); the day still reads from the when. */
    fun withClock(whenText: String?, clock: String): RemindWhen =
        RemindWhen(dayWordIn(whenText.orEmpty().lowercase()), clock)

    /** True when every word of [text] is a remind when word (#2803): "at 5", "tomorrow morning", "half 5", "on Friday". */
    fun isThatWhen(text: String): Boolean {
        val words = text.trim().split(Regex("""\s+""")).map { it.trimEnd(',') }.filter { it.isNotEmpty() }
        return words.isNotEmpty() && words.all { REMIND_WHEN_WORD_RE.matches(it) }
    }

    /** True when [text] holds a day part ("morning", "evening", …) (#2803). */
    fun hasDayPart(text: String): Boolean = REMIND_DAY_PART_RE.containsMatchIn(text)

    private val THAT_CLOCK_RE = Regex("""\b(\d{1,2})(?:[:.](\d{2}))?\s*(?:([ap])\.?m\b\.?)?""", RegexOption.IGNORE_CASE)
    private val THAT_IDIOM_RE = Regex("""\b(?:half|quarter|past|to)\b""", RegexOption.IGNORE_CASE)
    private val THAT_NOON_RE = Regex("""\b(?:noon|midday)\b""", RegexOption.IGNORE_CASE)
    private val THAT_MIDNIGHT_RE = Regex("""\bmidnight\b""", RegexOption.IGNORE_CASE)

    private const val MINUTE_NUMBER =
        "one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty"

    /**
     * A number-word minute next to "past": "five past 5", "twenty past six". The digit alone would drop it, so the reminder asks
     * (#2807 round 3). "5 past 7", "half past", "quarter to" and "N to H" keep their calendar readings in the to-form.
     */
    private val PAST_MINUTE_RE = Regex(
        """\b(?:$MINUTE_NUMBER)\s+past\s+(?:\d{1,2}|$MINUTE_NUMBER)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when a remind when holds a number-word "past" idiom (see [PAST_MINUTE_RE]): its time is asked. */
    private val HEAD_TIME_IDIOM_RE = Regex("""\b(?:half\s+\d{1,2}(?!\d)|quarter\s+to\b)""", RegexOption.IGNORE_CASE)

    /**
     * True when a remind when holds a spoken-minute idiom: "five past 5" (see [PAST_MINUTE_RE]), "half 5", "quarter to 6"
     * (#2807 round 4). Its time is asked, never read as its digit.
     */
    fun hasTimeIdiom(whenText: String?): Boolean =
        whenText != null && (PAST_MINUTE_RE.containsMatchIn(whenText) || HEAD_TIME_IDIOM_RE.containsMatchIn(whenText))

    /**
     * True when a task holds a number-word minute "past" ("five past 5", "twenty past six") or "half N" (4:30 or 5:30): the digit
     * alone is not the time, so the reminder asks it (#2807 round 3). "5 past 7", "N to H" and "quarter to H" keep their calendar
     * readings, as the to-form tests pin them.
     */
    private val PAYLOAD_TIME_IDIOM_RE = Regex(
        """\b(?:$MINUTE_NUMBER)\s+past\s+(?:\d{1,2}|$MINUTE_NUMBER)\b|\bhalf\s+\d{1,2}\b""",
        RegexOption.IGNORE_CASE,
    )

    fun hasPayloadTimeIdiom(payload: String): Boolean = PAYLOAD_TIME_IDIOM_RE.containsMatchIn(payload)

    /**
     * The day and the time of a remind when on the statement heads (#2803). The time is null when the reminder must ask it:
     * "half 5" (4:30 or 5:30), two clocks, no clock, an hour out of range, or a day part with no clock. A day part sets am
     * (morning) or pm (afternoon, evening, night, arvo). "noon" and "midnight" pass as words, for the clock reading.
     */
    fun thatWhen(whenText: String?): RemindWhen {
        val text = whenText?.lowercase()?.replace(Regex("""\s+"""), " ")?.trim().orEmpty()
        if (text.isEmpty()) return RemindWhen(null, null)
        val day = dayWordIn(text)
        // Only a plain when reads its clock; any other words ("at half 5 o'clock sharp") ask the time (#2807 round 4).
        if (!isThatWhen(text)) return RemindWhen(day, null)
        // "half", "quarter", "five past 5", "ten to 6": a spoken minute the digit alone would drop (#2807 round 3).
        if (THAT_IDIOM_RE.containsMatchIn(text)) return RemindWhen(day, null)
        if (THAT_NOON_RE.containsMatchIn(text)) return RemindWhen(day, "noon")
        if (THAT_MIDNIGHT_RE.containsMatchIn(text)) return RemindWhen(day, "midnight")
        val clocks = THAT_CLOCK_RE.findAll(text).toList()
        if (clocks.size != 1) return RemindWhen(day, null)
        val clock = clocks[0]
        val hour = clock.groupValues[1].toInt()
        val minute = clock.groupValues[2]
        val suffix = clock.groupValues[3].lowercase()
        if (minute.isNotEmpty() && minute.toInt() > 59) return RemindWhen(day, null)
        if (suffix.isNotEmpty()) {
            return if (hour in 1..12) RemindWhen(day, "$hour${if (minute.isEmpty()) "" else ":$minute"}${suffix}m") else RemindWhen(day, null)
        }
        val part = REMIND_DAY_PART_RE.find(text)?.value?.lowercase()
        if (part == null) {
            if (hour > 23) return RemindWhen(day, null)
            return RemindWhen(day, if (minute.isEmpty()) "$hour" else "$hour:$minute")
        }
        if (hour !in 1..11) return RemindWhen(day, null)
        // "9 this arvo" is 9 pm or 9 am to a person: the afternoon band is not placeable past 8, so it asks (as the to-form does).
        if ((part == "arvo" || part == "afternoon") && hour >= 9) return RemindWhen(day, null)
        val meridiem = if (part == "morning") "am" else "pm"
        return RemindWhen(day, "$hour${if (minute.isEmpty()) "" else ":$minute"}$meridiem")
    }


    /** "remember to remind me" / "don't forget to remind me" with no task: the reminder asks for its item. */
    private val REMIND_BARE_FORGET_RE = Regex(
        """^(?:please\s+)?(?:remember$HEAD_PUNCT|(?:don't|do\s+not)\s+forget$HEAD_PUNCT)\s+to\s+remind\s+me[\s.!?]*$""",
        RegexOption.IGNORE_CASE,
    )

    private val REMIND_WHEN_WHOLE_RE = Regex("^$REMIND_WHEN$", RegexOption.IGNORE_CASE)
    private val REMIND_DAY_FIND_RE = Regex("\\b$REMIND_DAY\\b", RegexOption.IGNORE_CASE)

    /**
     * The date word of a remind when, never a day part (#2869): "this arvo", "this morning" and "this evening" are the
     * am or pm band of today, not a date. A day part is skipped, so the day is null and the time reads the band.
     */
    fun dayWordIn(text: String): String? =
        REMIND_DAY_FIND_RE.findAll(text).map { it.value.lowercase() }.firstOrNull { !REMIND_DAY_PART_RE.containsMatchIn(it) }

    private val REMIND_PREPOSITION_RE = Regex("""\b(?:at|by|for|on)\b""", RegexOption.IGNORE_CASE)

    /** A task that ends in a time and an optional day: "call mum at 5pm", "call mum on friday at 5". */
    private val REMIND_TRAIL_TIME_RE = Regex(
        "^(\\S.*?)\\s+(?:($REMIND_TRAIL_DAY)\\s+)?(?:at|by)\\s+($REMIND_CLOCK(?:\\s+$REMIND_DAY_PART)?)\\s*[.!?]*$",
        RegexOption.IGNORE_CASE,
    )
    /** A task that ends in a time and then a day: "the dentist at 3 tomorrow" (group 1 the task, 2 the time, 3 the day). */
    private val REMIND_TIME_THEN_DAY_RE = Regex(
        "^(\\S.*?)\\s+(?:at|by)\\s+($REMIND_CLOCK)\\s+($REMIND_DAY)\\s*[.!?]*$",
        RegexOption.IGNORE_CASE,
    )
    /** A task that ends in a day: "call mum tomorrow", "call mum on friday". */
    private val REMIND_TRAIL_DAY_RE = Regex("^(\\S.*?)\\s+($REMIND_TRAIL_DAY)\\s*[.!?]*$", RegexOption.IGNORE_CASE)
    private val REMIND_ON_PREFIX_RE = Regex("^on\\s+", RegexOption.IGNORE_CASE)
    private val REMIND_HOUR_TO_RE = Regex("""^\d{1,2}(?::\d{2})?\s+to\s+""", RegexOption.IGNORE_CASE)
    /** "10 to 12 to ring mum": group 1 the "N to H" time, group 2 the task (#2807 round 4). */
    private val REMIND_HOUR_TO_TASK_RE = Regex("""^(\d{1,2})\s+to\s+(\S.*)$""", RegexOption.IGNORE_CASE)
    /** A "to" that opens a task, not a clock: "in 10 minutes to text Aroha". "10 to 6" is not one (#2807 round 4). */
    private val THAT_TASK_TO_RE = Regex("""\bto\s+(?!\d)""", RegexOption.IGNORE_CASE)
    /**
     * "at ten to 6 to call mum", "tomorrow at 10 to 6 to call mum" (#2807 round 4): group 1 the when, group 2 the minute N, group 3
     * the hour H, group 4 the task. The clock is [toHourClock] of N and H, the calendar rule of the trailing form.
     */
    private val REMIND_TO_HEAD_RE = Regex(
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\s+""" +
            """((?:(?:tomorrow|tonight|today|this\s+\w+|next\s+\w+|on\s+\w+)\s+)?(?:at|by|around)\s+(\d{1,2}|quarter|$NUMBER_WORD_ALT))""" +
            """\s+to\s+(\d{1,2}|$NUMBER_WORD_ALT)\s+to\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** "at half 5 to call mum", "tomorrow at quarter to 6 to call mum" (#2807 round 4): group 1 the time span, group 2 the task. */
    private val REMIND_IDIOM_HEAD_RE = Regex(
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\s+""" +
            """((?:(?:tomorrow|tonight|today|this\s+\w+|next\s+\w+|on\s+\w+)\s+)?(?:(?:at|by|for|around)\s+)?""" +
            """(?:half\s+\d{1,2}(?!\d)|quarter\s+to\s+\d{1,2}(?!\d)))\s+to\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )
    /**
     * #2856: the same clock idiom with a spoken or digit hour and a day part BEFORE " to <task>" ("at quarter to five this arvo to
     * call mum"). The day part is required: without one, [REMIND_IDIOM_HEAD_RE] keeps the reading it always had. "night" stays on
     * that path too (it asks, as main does), and "half <hour> tonight" keeps main's reading (17:30 today). Group 1 is the time span,
     * group 2 the task.
     */
    private val REMIND_DAYPART_IDIOM_HEAD_RE = Regex(
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\s+""" +
            """((?:(?:tomorrow|tonight|today|this\s+\w+|next\s+\w+|on\s+\w+)\s+)?(?:(?:at|by|for|around)\s+)?""" +
            """(?:half\s+(?:\d{1,2}|$CLOCK_HOUR_WORD_ALT)(?!\d)\s+(?:this\s+)?(?:morning|afternoon|evening|arvo)""" +
            """|quarter\s+to\s+(?:\d{1,2}|$CLOCK_HOUR_WORD_ALT)(?!\d)\s+(?:this\s+)?(?:morning|afternoon|evening|arvo|tonight))""" +
            """)\s+to\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )
    /** "quarter to 12 tonight", "quarter to 9 this arvo": the quarter-to clock with a day part (tonight included), #2856. */
    private val QUARTER_DAY_PART_WHEN_RE = Regex(
        """\bquarter\s+to\s+\d{1,2}(?!\d)\s+(?:this\s+)?(?:morning|afternoon|evening|arvo|tonight)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when a remind when is a quarter-to clock with a day part, tonight included (#2856). */
    fun hasQuarterDayPart(whenText: String?): Boolean = whenText != null && QUARTER_DAY_PART_WHEN_RE.containsMatchIn(whenText)

    /** A spoken-hour clock idiom in a when, rewritten with its digit hour ("quarter to five" is "quarter to 5"), so the readers see digits (#2869). */
    fun digitIdiomWhen(whenText: String): String {
        // "half past four" is "half four", the same idiom the to-form reads (#2856 pins "half past five this arvo" as 17:30).
        val idiom = IDIOM_SPOKEN_HOUR_RE.replace(HALF_PAST_RE.replace(whenText, "half ")) { m ->
            "${m.groupValues[1]}${m.groupValues[2]}${NUMBER_WORDS.indexOf(m.groupValues[3].lowercase())}"
        }
        // A spoken hour before a day part ("five this arvo") is its digit: the day part sets am or pm (#2869).
        return SPOKEN_HOUR_BEFORE_PART_RE.replace(idiom) { m -> NUMBER_WORDS.indexOf(m.groupValues[1].lowercase()).toString() }
    }

    private val HALF_PAST_RE = Regex("""\bhalf\s+past\s+""", RegexOption.IGNORE_CASE)

    private val SPOKEN_HOUR_BEFORE_PART_RE = Regex(
        """\b($CLOCK_HOUR_WORD_ALT)(?=\s+(?:this\s+)?(?:morning|afternoon|evening|arvo|night|tonight)\b)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * #2863: "remind me at <time> [<day part>] <task>" with no "to" before the task ("remind me at 4:45pm call mum", "remind me at
     * 5 this arvo call mum"). The clock and its day part are the when; the task is the item, verbatim. A task that opens with
     * "to", "that", "on", a day word or a duration is not this head, and "remind me" with a clock never becomes an alarm.
     */
    private val REMIND_AT_TASK_RE = Regex(
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\s+""" +
            """(""" +
            """(?:(?:tomorrow|today|tonight|(?:this|next|on)\s+\w+)\s+)?(?:at|by)\s+""" +
            """(?:""" +
            """(?:\d{1,2}|$CLOCK_HOUR_WORD_ALT|quarter|fifteen|twenty(?:[\s-]five)?|twenty|ten|five)\s+to\s+(?:\d{1,2}|$NTM_HOUR_ALT)(?!\d)""" +
            """|(?:quarter|half)\s+(?:to|past)\s+(?:\d{1,2}|$CLOCK_HOUR_WORD_ALT)(?!\d)""" +
            """|half\s+(?:\d{1,2}|$CLOCK_HOUR_WORD_ALT)(?!\d)""" +
            """|\d{1,2}(?:[:.]\d{2}|\s\d{2}\b)?(?:\s*[ap]\.?m\b\.?)?(?:\s+o['’]?clock\b)?""" +
            """|(?:noon|midday|midnight|$CLOCK_HOUR_WORD_ALT)\b""" +
            """)""" +
            """(?:\s+(?:at\s+)?(?:this\s+)?(?:morning|afternoon|evening|arvo|night)\b|\s+tonight\b)?""" +
            """)""" +
            """\s+(?!(?:""" + REMIND_TASK_STOP_ALT + """)\b|\d)(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** Words that cannot open a no-"to" reminder task: a day, a date, a duration, a recurrence, a correction or a second clock (#2863 round 2). */
    private const val REMIND_TASK_STOP_ALT =
        "to|that|on|past|at|by|in|for|from|every|each|daily|weekly|monthly|actually|i\\s+mean|sorry|scratch|make|no|or|and|ish|" +
            "o['’]?clock|minutes?|mins?|hours?|hrs?|seconds?|secs?|days?|weeks?|months?|years?|today|tomorrow|tonight|christmas|weekend|" +
            "the|this|next|last|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|morning|afternoon|evening|arvo|night|midday|noon|midnight|" +
            "monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thurs?|fri|sat|sun|" +
            "am|pm|a\\.m|p\\.m|jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec|" +
            "january|february|march|april|june|july|august|september|october|november|december"

    /**
     * #2863: a task that joins a command ("and turn on the torch", "and set a timer") or holds a second clock ("at 6") is not read
     * as a reminder item: the router never guesses its split, so the clause falls through.
     */
    fun taskJoinsOrHoldsClock(task: String): Boolean =
        joinedToCommand(task) || joinedTimerItem(task) || REMIND_TRAIL_AT_CLOCK_RE.containsMatchIn(task)

    /** The when and the task of a "remind me at <time> <task>" head with no "to" (#2863), or null when the clause is not one. */
    fun remindAtTask(clause: String): RemindClause? {
        val text = clause.replace('’', '\'').replace('‘', '\'').trim()
        val m = REMIND_AT_TASK_RE.matchEntire(text) ?: return null
        val whenText = m.groupValues[1].trim()
        val task = m.groupValues[2].trim()
        // #2893: a task with an inner "to" is kept verbatim, except after a bare spoken hour ("at one point to call mum"): that
        // "to" reads as the old path reads it, so the spoken hour never takes the item.
        // #2898: "at ten to 5" is an "N to M" clock, read as the to form reads it (toHourClock). An unplaceable one is not read here.
        REMIND_N_TO_M_WHEN_RE.matchEntire(whenText)?.let { n ->
            val clock = toHourClock(minuteDigits(n.groupValues[2]) ?: return null, n.groupValues[3]) ?: return null
            val lead = n.groupValues[1].trim().replace(REMIND_LEAD_AT_RE, "").trim()
            return RemindClause(whenText = lead.ifEmpty { null }, payload = task, clock = clock)
        }
        // #2893 round 3: a task with an inner "to" is read here only after a plain clock ("at 5", "tomorrow at 9 pm", "at 5 this arvo").
        // Any other when ("half past five", "quarter past 5", "5 30", "half 5") keeps the old path, which places its time.
        if (THAT_TASK_TO_RE.containsMatchIn(task) && !REMIND_PLAIN_CLOCK_WHEN_RE.matches(whenText)) return null
        return RemindClause(whenText = whenText, payload = task)
    }

    /** #2898: an "N to M" clock head with no clock the router places (a minute the to form refuses, such as "7 to 8"). */
    fun isUnplacedNToMHead(clause: String): Boolean {
        val text = clause.replace('’', '\'').replace('‘', '\'').trim()
        if (NTM_DAY_AFTER_CLAUSE_RE.matches(text)) return true
        val whenText = REMIND_AT_TASK_RE.matchEntire(text)?.groupValues?.get(1)?.trim() ?: return false
        val n = REMIND_N_TO_M_WHEN_RE.matchEntire(whenText) ?: return false
        val minute = minuteDigits(n.groupValues[2]) ?: return true
        return toHourClock(minute, n.groupValues[3]) == null
    }

    /**
     * #2905: a spoken minute of a head "at <N> to <M>" clock is read as its digit, the same place the digit form is read
     * ("at ten to 8 tonight" reads as "at 10 to 8 tonight", 19:50). Only ten, fifteen and twenty (and twenty five) are
     * rewritten; the clock is then read as the digit form is. A clause without the head is returned as it is.
     */
    private fun spokenMinuteAsDigit(clause: String): String {
        val m = NTM_SPOKEN_MINUTE_HEAD_RE.find(clause) ?: return clause
        val digits = minuteDigits(m.groupValues[2]) ?: return clause
        return m.groupValues[1] + digits + clause.substring(m.range.last + 1)
    }

    /** #2905: the head of a remind clause with a spoken minute ("ten", "fifteen", "twenty", "twenty five") before "to": group 1 the head, 2 the minute. */
    private val NTM_SPOKEN_MINUTE_HEAD_RE = Regex(
        """^((?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\s+(?:(?:tomorrow|today|tonight|(?:this|next|on)\s+\w+)\s+)?(?:at|by)\s+)""" +
            """(ten|fifteen|twenty(?:[\s-]five)?|twenty)(?=\s+to\s+(?:\d{1,2}|$NTM_HOUR_ALT)(?!\d))""",
        RegexOption.IGNORE_CASE,
    )

    /** #2898: the minute of an "N to M" clock as digits ("quarter" 15, "twenty five" 25, "twenty" 20), or null. */
    private fun minuteDigits(word: String): String? {
        val w = word.lowercase().replace('-', ' ').replace(Regex("""\s+"""), " ")
        return when {
            w == "quarter" -> "15"
            w == "twenty" -> "20"
            w == "twenty five" -> "25"
            w.toIntOrNull() != null -> w
            else -> NUMBER_WORDS.indexOf(w).takeIf { it > 0 }?.toString()
        }
    }

    /** #2898: the minute of an "N to M" clock: a quarter, a spoken or digit minute, or "twenty five". */
    private val NTM_MINUTE_ALT = "quarter|fifteen|twenty(?:[\\s-]five)?|twenty|$CLOCK_HOUR_WORD_ALT|\\d{1,2}"

    /** #2898: "at <minute> to <hour>" with an optional day before it: group 1 the lead (day and "at"), 2 the minute, 3 the hour. */
    private val REMIND_N_TO_M_WHEN_RE = Regex(
        """^((?:(?:tomorrow|today|tonight|(?:this|next|on)\s+\w+)\s+)?(?:at|by)\s+)($NTM_MINUTE_ALT)\s+to\s+(\d{1,2}|$NTM_HOUR_ALT)$""",
        RegexOption.IGNORE_CASE,
    )
    /** #2898: a remind clause whose "N to M" clock is followed by a day or day part ("at 5 to 6 this arvo go to the shops"). */
    private val NTM_DAY_AFTER_CLAUSE_RE = Regex(
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\s+(?:(?:tomorrow|today|tonight|(?:this|next|on)\s+\w+)\s+)?""" +
            """(?:at|by)\s+($NTM_MINUTE_ALT)\s+to\s+(?:\d{1,2}|$NTM_HOUR_ALT)\s+(?:this\s+|next\s+|on\s+|in\s+the\s+|at\s+)?(?:morning|afternoon|evening|arvo|night)\b(?!\s+to\s+\S).*""",
        RegexOption.IGNORE_CASE,
    )
    private val REMIND_LEAD_AT_RE = Regex("""\s*\b(?:at|by)$""", RegexOption.IGNORE_CASE)
    /** #2893 round 3: a plain digit clock when, with an optional day, am or pm, or day part ("at 5", "tomorrow at 9 pm", "at 5 this arvo"). */
    private val REMIND_PLAIN_CLOCK_WHEN_RE = Regex(
        """^(?:(?:tomorrow|today|tonight|(?:this|next|on)\s+\w+)\s+)?(?:at|by)\s+\d{1,2}(?::\d{2})?(?:\s*[ap]\.?m\b\.?)?(?:\s+(?:this\s+)?(?:morning|afternoon|evening|arvo|night|tonight))?$""",
        RegexOption.IGNORE_CASE,
    )
    /** #2893: a bare spoken hour when, with no digit, minute or day part ("at one", "tomorrow at five"). */
    private val REMIND_BARE_SPOKEN_HOUR_WHEN_RE = Regex(
        """^(?:(?:tomorrow|today|tonight|(?:this|next|on)\s+\w+)\s+)?(?:at|by)\s+(?:$CLOCK_HOUR_WORD_ALT)$""",
        RegexOption.IGNORE_CASE,
    )

    private val REMIND_LEAD_RE = Regex(
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\s+(.+?)[\s.!?]*$""",
        RegexOption.IGNORE_CASE,
    )

    /** A "remind me <when>" with no task ("remind me at 9am"): the when, or null. The reminder asks for its item. */
    fun remindTimeOnly(clause: String): String? {
        val when_ = REMIND_LEAD_RE.matchEntire(clause.replace('’', '\'').trim())?.groupValues?.get(1)?.trim() ?: return null
        return when_.takeIf { REMIND_WHEN_WHOLE_RE.matches(it) }
    }

    /** A "remind me" turn that names a clock or a day ("at", "by", "on", a day, a number): never an alarm, so it falls through when unread. */
    private val REMIND_CLOCK_LEAD_RE = Regex(
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\b.*\b(?:at|by|on|tomorrow|today|tonight|noon|midday|midnight|lunch|\d+)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** A clock lead with no "to" head: a to-form is left to the router's existing reads, so only a bare task falls through. */
    fun isRemindClockLead(clause: String): Boolean {
        val text = clause.replace('’', '\'')
        return REMIND_CLOCK_LEAD_RE.containsMatchIn(text) && !THAT_TASK_TO_RE.containsMatchIn(text)
    }

    /** #2898: a "at N" or "tomorrow at N" when whose hour is group 2 (the minute of an "N to M" clock). */
    private val NTM_HOUR_WHEN_RE = Regex(
        """^((?:(?:tomorrow|today|tonight|(?:this|next|on)\s+\w+)\s+)?(?:at|by)\s+)(\d{1,2}|$CLOCK_HOUR_WORD_ALT)$""",
        RegexOption.IGNORE_CASE,
    )
    /** #2898: a day word right after the "N to M" clock, tomorrow / today / tonight: group 1 the day, group 2 the task. */
    private val NTM_DAY_AFTER_RE = Regex(
        """^((?:tomorrow|today|tonight)|(?:(?:on|next|this)\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)|(?:on|next|this)\s+(?:mon|tues|tue|wed|thurs|thur|thu|fri|sat|sun))\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )
    /** #2900: a day phrase the reader does not place ("on Tuesday next week", "this weekend"). */
    private val NTM_UNPLACED_DAY_RE = Regex(
        """^(?:(?:on|next|this|last|in|at|by|week|fortnight|after|and|or|the)\b|&|\d|""" +
            """(?:mon|tues|tue|wed|thurs|thur|thu|fri|sat|sun|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\s+(?:or|and|&)\b)""",
        RegexOption.IGNORE_CASE,
    )
    /** #2900 round 6: a day word anywhere in the task ("go for a run on Sunday", "call mum tomorrow"): the day is not placed here. */
    private val NTM_DAY_ANYWHERE_RE = Regex(
        """\b(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|weekend|tomorrow|tonight|today)\b|""" +
            """\b(?:on|next|this|last)\s+(?:mon|tues|tue|wed|thurs|thur|thu|fri|sat|sun|week)\b""",
        RegexOption.IGNORE_CASE,
    )
    /**
     * #2900 round 6: an "at <N> to midnight/midday/noon" clock with no task after it ("at 5 to midnight", "take the bins out at 5 to
     * midnight"), "at five to 12 midnight", and an "in the morning" clock: none is placed or read as a task; they fall through.
     */
    private val NTM_JUNK_CLOCK_RE = Regex(
        """\bat\s+(?:\S+\s+)?to\s+(?:midnight|midday|noon)\s*[.!?]*$""" +
            """|\bat\s+\S+\s+to\s+\d{1,2}\s+(?:midnight|midday|noon)\b""" +
            """|\bat\s+(?:$NTM_MINUTE_ALT)\s+to\s+(?:\d{1,2}|$NTM_HOUR_ALT)\s+in\s+the\s+(?:morning|afternoon|evening|night)\b""",
        RegexOption.IGNORE_CASE,
    )
    fun isNToMJunkClock(clause: String): Boolean = NTM_JUNK_CLOCK_RE.containsMatchIn(clause.replace('’', '\''))

    /** #2900 round 2: a bare day abbreviation at the start of the task (not a full name, so "sat nav" needs no day). */
    private val NTM_BARE_ABBR_DAY_RE = Regex("""^(?:mon|tues?|wed|thu(?:rs?)?|fri|sat|sun)\b""", RegexOption.IGNORE_CASE)
    private val NTM_BARE_DAYPART_TO_RE = Regex(
        """^(?:mon|tues?|wed|thu(?:rs?)?|fri|sat|sun)\s+(?:night|arvo|morning|afternoon|evening)\s+to\s+\S""", RegexOption.IGNORE_CASE)

    /** #2900: a task that starts with "morning to" (main reads it), and a pm day part before "to" that is dropped. */
    private val NTM_MORNING_TO_RE = Regex("""^morning\s+to\s+\S""", RegexOption.IGNORE_CASE)
    private val NTM_PARTTO_STRIP_RE = Regex("""^(?:afternoon|evening|arvo|night)\s+to\s+""", RegexOption.IGNORE_CASE)
    /** #2900 round 3: an evening or night part before "to" (its pm is not read here: main's split decides). */
    private val NTM_EVENING_NIGHT_TO_RE = Regex("""^(?:evening|night)\s+to\s+\S""", RegexOption.IGNORE_CASE)
    /** #2900 round 3: an afternoon part before "to": placed only when the clock is 12:xx to 6:xx (pm), else it falls through. */
    private val NTM_ARVO_TO_RE = Regex("""^(?:arvo|afternoon)\s+to\s+\S""", RegexOption.IGNORE_CASE)
    /** #2900 round 3: a bare day abbreviation then an afternoon part then "to" ("fri arvo to call mum"): never placed. */
    private val NTM_BARE_ARVO_TO_RE = Regex(
        """^(?:mon|tues?|wed|thu(?:rs?)?|fri|sat|sun)\s+(?:arvo|afternoon)\s+to\s+\S""", RegexOption.IGNORE_CASE)
    /** #2900 round 6: a day word in a task (see [NTM_DAY_ANYWHERE_RE]). */
    fun hasDayWord(text: String): Boolean = NTM_DAY_ANYWHERE_RE.containsMatchIn(text)
    private val THIS_DAY_RE = Regex("""^this\s+""", RegexOption.IGNORE_CASE)
    /**
     * #2900: an "at <minute> to <hour>" clock with a recurrence ("every day", "every weekday", "daily"). The reminder has no
     * recurrence slot, so such a clause falls through to the model instead of saving one time (never guessed).
     */
    private val NTM_RECURRING_CLAUSE_RE = Regex(
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\s+(?:(?:tomorrow|today|tonight|(?:this|next|on)\s+\w+)\s+)?""" +
            """(?:at|by)\s+($NTM_MINUTE_ALT)\s+to\s+(?:\d{1,2}|$NTM_HOUR_ALT)\b.*\b(?:every|daily|weekdays?|weekends?|(?:mon|tues|wednes|thurs|fri|satur|sun)days)\b.*""",
        RegexOption.IGNORE_CASE,
    )

    /** #2900: a remind clause with an "N to M" clock and a recurrence (see [NTM_RECURRING_CLAUSE_RE]). */
    fun isNToMRecurring(clause: String): Boolean = NTM_RECURRING_CLAUSE_RE.matches(clause.replace('’', '\'').trim())

    /**
     * #2907: a spoken or digit "N to M to <task>" to-form, with an optional lead ("at ten to 5 to call mum and set an alarm for 6").
     * Group 1 is the minute, 2 the hour, 3 the task. Its task joins an alarm or timer command, so the clause falls through.
     */
    private val NTM_TO_FORM_RE = Regex(
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\s+(?:(?:tomorrow|today|tonight|(?:this|next|on)\s+\w+)\s+)?""" +
            """(?:at|by)\s+($NTM_MINUTE_ALT)\s+to\s+(\d{1,2}|$NTM_HOUR_ALT)\s+to\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * #2907: a "remind me at <N> to <M> to <task>" whose task joins an alarm or timer command ("and set an alarm for 6", "and wake me
     * up at 6"). The joined-alarm guard (#2900) sat after the spoken-minute head reader, so this to-form dropped the command. Now it
     * falls through, so the command is never dropped.
     */
    fun nToMToFormJoinsAlarm(clause: String): Boolean {
        val m = NTM_TO_FORM_RE.matchEntire(clause.replace('’', '\'').trim()) ?: return false
        return joinedAlarmOrTimer(m.groupValues[3])
    }

    /**
     * #2907: "<lead> at <N> to <M> <this> evening|arvo|afternoon to <task>", with a lead of none, today or tomorrow. The
     * [canonical] text is the same reminder written with its pm clock ("remind me today at 6:50 pm to call mum"), which the router
     * already reads as a digit clock. Only a clock the day part places as pm is rewritten: evening 5 to 11 (pm), afternoon or arvo
     * 1 to 6 (pm). Any other clock, or a task that joins an alarm or timer command, falls through ([canonical] null).
     */
    class NToMDayPart(val canonical: String?)

    private val NTM_DAYPART_TO_FORM_RE = Regex(
        """^((?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\s+)((?:tomorrow|today)\s+)?(?:at|by)\s+""" +
            """($NTM_MINUTE_ALT)\s+to\s+(\d{1,2}|$NTM_HOUR_ALT)\s+(?:this\s+)?(evening|arvo|afternoon|morning)\s+to\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** Month names (full and short), as a regex alternation. */
    private const val NTM_MONTH_WORD =
        "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?"

    /** Weekday names and their abbreviations, as a regex alternation (see [NTM_DAY_CUE_TASK_RE]). */
    private const val NTM_WEEKDAY_WORD =
        "mon(?:day)?|tues?(?:day)?|wed(?:nesday)?|thu(?:rs?(?:day)?)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?"

    /** The named-day words of [NTM_DATE_TASK_RE]: months, holidays and relative spans (no digits). */
    private val NTM_DATE_WORD_ALT =
        """\b(?:jan|feb|mar|apr|may|jun|jul|aug|sept?|oct|nov|dec|january|february|march|april|june|july|august|september|october|november|december)\b|""" +
            """christmas|easter|new\s+year|\b(?:month|fortnight|weeks?|days?)\b"""

    /**
     * #2907 round 2: a date, month, holiday or relative span in a task ("on the 23rd", "on 23 December", "on Christmas Eve", "next month",
     * "in two days"). Any of these is a day the lead default would overwrite, so the clause falls through.
     */
    private val NTM_DATE_TASK_RE = Regex("""\d|""" + NTM_DATE_WORD_ALT, RegexOption.IGNORE_CASE)

    /**
     * #2911: a day cue in a task, on every route. Accepted: "tomorrow", "on Friday", "next week", "by Friday", "until Friday", "this
     * month", "in March", "for March", "in two days", "in a fortnight", "on the 23rd", "by 23", "on 23 December", "the 23rd" at the end,
     * and a holiday. A bare weekday or month ("about Friday", "the May rent") is a topic, not a day, so it keeps main's route. A weekday
     * in "in", "for" or "since" is not a cue ("in the sun"), and a bare week is not one ("pack for the week"). An ordinal in the middle of
     * a task is not one ("the 3rd floor"). A bare digit ("take 2 pills") is not a date either.
     */
    private val NTM_DAY_CUE_TASK_RE = Regex(
        """\b(?:tomorrow|tonight|today)\b|""" +
            """\b(?:on|next|this|last|by|until)\s+(?:the\s+)?(?:$NTM_WEEKDAY_WORD|weekend|week|month|fortnight|$NTM_MONTH_WORD)\b|""" +
            """\b(?:for|in|since)\s+(?:the\s+)?(?:$NTM_MONTH_WORD)\b|""" +
            """\bin\s+(?:a\s+|the\s+)?(?:fortnight|\S+\s+(?:days?|weeks?|months?))\b|""" +
            """\bon\s+(?:the\s+)?\d{1,2}(?:st|nd|rd|th)?\b|""" +
            """\b(?:by|until)\s+(?:the\s+\d{1,2}(?:st|nd|rd|th)?|\d{1,2}(?:st|nd|rd|th))\b|""" +
            """\bthe\s+\d{1,2}(?:st|nd|rd|th)\s*$|""" +
            """\b\d{1,2}\s+(?:$NTM_MONTH_WORD)\b|""" +
            """christmas|easter|new\s+year""",
        RegexOption.IGNORE_CASE,
    )

    /** #2911: a weekday that ends the task ("to call mum Friday"). "about Friday" is a topic, so it does not count ([endsWithWeekdayCue]). */
    private val NTM_END_WEEKDAY_RE = Regex("""\b(?:$NTM_WEEKDAY_WORD)\s*$""", RegexOption.IGNORE_CASE)

    /** #2911: the word before a task-end weekday that makes it a topic, not a day ("about Friday", "in the sun", "the Sun"). */
    private val WEEKDAY_TOPIC_PREFIX = setOf("about", "regarding", "in", "for", "since", "the", "a", "an", "re", "of", "is")

    /** #2911: true when the task ends with a bare weekday, unless the word before it makes it a topic ([WEEKDAY_TOPIC_PREFIX]). */
    fun endsWithWeekdayCue(task: String): Boolean {
        val m = NTM_END_WEEKDAY_RE.find(task) ?: return false
        val prev = task.substring(0, m.range.first).trim().lowercase().split(Regex("\\s+")).lastOrNull().orEmpty()
        return prev !in WEEKDAY_TOPIC_PREFIX
    }

    /** #2911: a trailing sign-off ("Friday please", "Friday thanks"). Stripped for the day-cue check only; the item keeps it. */
    private val TRAILING_SIGN_OFF_RE = Regex("""\s+(?:please|thanks|thank\s+you|cheers|ta)\s*[.!?]*$""", RegexOption.IGNORE_CASE)

    /** #2911: a day cue or an end-of-task weekday in the task, which every route falls through on. A sign-off is not part of the task's end. */
    fun hasDayCueInTask(task: String): Boolean {
        val core = task.trim().replace(TRAILING_SIGN_OFF_RE, "")
        return NTM_DAY_CUE_TASK_RE.containsMatchIn(core) || endsWithWeekdayCue(core)
    }

    fun nToMDayPartClock(clause: String): NToMDayPart? {
        val text = clause.replace('’', '\'').trim()
        val m = NTM_DAYPART_TO_FORM_RE.matchEntire(text) ?: return null
        val head = m.groupValues[1]
        val leadWord = m.groupValues[2].trim()
        val part = m.groupValues[5].lowercase()
        val task = m.groupValues[6].trim()
        if (joinedAlarmOrTimer(task)) return NToMDayPart(null)
        // #2911: a day cue in the task ("to call mum on Friday", "tomorrow", "on the 23rd", "next month") is a second day that main
        // would drop or replace with today. It falls through on every route, the quarter and no-lead routes included.
        if (hasDayCueInTask(task)) return NToMDayPart(null)
        // "quarter to 7 this evening" is main's route (with its day cue): it is not rewritten. An arvo clock with no lead is main's too.
        // A morning clock with no lead is rewritten below (today's am clock), so it is not handed back.
        if (m.groupValues[3].equals("quarter", ignoreCase = true)) return null
        if (leadWord.isEmpty() && part != "evening" && part != "morning") return null
        // The rewritten clock also falls through on a day word, a date, a month or a bare digit in the task (#2907 rounds 2 and 3).
        if (hasDayWord(task) || NTM_DATE_TASK_RE.containsMatchIn(task)) return NToMDayPart(null)
        val lead = leadWord.ifEmpty { "today" }
        val minute = minuteDigits(m.groupValues[3]) ?: return NToMDayPart(null)
        val hourDigits = m.groupValues[4].toIntOrNull()?.toString()
            ?: NUMBER_WORDS.indexOf(m.groupValues[4].lowercase()).takeIf { it > 0 }?.toString()
            ?: return NToMDayPart(null)
        // toHourClock reads "N to M" as the clock before M ("ten to 7" is 6:50), and has no clock for an hour it cannot place.
        val clock = toHourClock(minute, hourDigits) ?: return NToMDayPart(null)
        val hour12 = clock.substringBefore(':').toInt()
        val mins = clock.substringAfter(':')
        // #2911: a morning clock is am (5 to 11); evening is pm (5 to 11), afternoon or arvo pm (1 to 6). Any other clock falls through.
        val placed = if (part == "morning") hour12 in 5..11 else if (part == "evening") hour12 in 5..11 else hour12 in 1..6
        if (!placed) return NToMDayPart(null)
        val meridiem = if (part == "morning") "am" else "pm"
        return NToMDayPart("${head}$lead at $hour12:$mins $meridiem to $task")
    }

    /**
     * #2898 / #2900: "<when> at <N> to <M> <task>" with no second "to". [headWhen] is the when (with its "at <N>"), [payloadRaw] the
     * text after "to": "<M> <task>". Null when the shape is not this clock; a clock that cannot be placed falls through.
     */
    private fun ntmClause(headWhen: String, payloadRaw: String): RemindClause? {
        val w = NTM_HOUR_WHEN_RE.matchEntire(headWhen) ?: return null
        val pm = NTM_PAYLOAD_RE.matchEntire(payloadRaw.trim()) ?: return null
        val after = pm.groupValues[2].trim()
        // A day part before a "to" form is main's split (#2897 round 5): this clock is not read here.
        if (NTM_PART_TO_RE.containsMatchIn(after)) return null
        // #2900 round 2: a bare day abbreviation ("fri night to put the bins out", "Sun call mum") is never today. A day part
        // then "to" is main's split; anything else falls through.
        if (NTM_BARE_ABBR_DAY_RE.containsMatchIn(after)) {
            return if (NTM_BARE_DAYPART_TO_RE.containsMatchIn(after) && !NTM_BARE_ARVO_TO_RE.containsMatchIn(after)) null
            else RemindClause(whenText = headWhen, payload = after, fallThrough = true)
        }
        // An unplaceable clock ("7 to 8") is not guessed: it falls through (#2898).
        val clock = toHourClock(w.groupValues[2], pm.groupValues[1])
            ?: return RemindClause(whenText = headWhen, payload = after, fallThrough = true)
        NTM_DAY_AFTER_RE.matchEntire(after)?.let { d ->
            // #2905: a day named before the hour ("tomorrow at 5 to 6 on Friday call mum") and a day after it: two days, not placed.
            if (hasDayWord(headWhen)) return RemindClause(whenText = headWhen, payload = after, clock = clock, fallThrough = true)
            var task = d.groupValues[2].trim().replace(LEADING_TO_RE, "")
            // #2900 round 6: "Sunday morning to go for a walk" is main's split: this clock is not read here.
            if (NTM_MORNING_TO_RE.containsMatchIn(task)) return null
            // #2900 round 2: "Monday arvo to call the bank" is 14:50 Monday; the afternoon, evening or night part is the pm clock.
            // #2900 round 3: an evening or night part is main's split (the pm is not read here, so the clock is not placed).
            if (NTM_EVENING_NIGHT_TO_RE.containsMatchIn(task)) return null
            val arvoTo = NTM_ARVO_TO_RE.containsMatchIn(task)
            task = task.replace(NTM_PARTTO_STRIP_RE, "")
            // "this Friday" is read as "on Friday", the day main gives (#2898 round 4).
            val day = d.groupValues[1].replace(THIS_DAY_RE, "on ")
            // "tomorrow this arvo go…": a day part after the day is not placed either.
            // #2900 round 3: an afternoon clock is placed as pm only when its 12-hour reading is 1 to 6 ("ten to 3 arvo" is 2:50 pm,
            // "ten to 12 arvo" is 11:50 and falls through).
            val arvoOutOfRange = arvoTo && clock.substringBefore(':').toIntOrNull()?.let { it !in 1..6 } != false
            return RemindClause(whenText = "$headWhen $day", payload = task, clock = clock,
                fallThrough = arvoOutOfRange || NTM_DAYPART_AFTER_RE.containsMatchIn(task) ||
                    NTM_UNPLACED_DAY_RE.containsMatchIn(task) || NTM_DAY_ANYWHERE_RE.containsMatchIn(task))
        }
        // A day word left in the task ("go for a run on Sunday") is not set as today: it falls through.
        if (NTM_DAYPART_AFTER_RE.containsMatchIn(after) || NTM_UNPLACED_DAY_RE.containsMatchIn(after) ||
            NTM_DAY_ANYWHERE_RE.containsMatchIn(after)) {
            return RemindClause(whenText = headWhen, payload = after, clock = clock, fallThrough = true)
        }
        // A leading "to" before the task ("at 5 to 6 to call mum", "at 5 to midnight to call mum") is not the task.
        return RemindClause(whenText = headWhen, payload = after.replace(LEADING_TO_RE, ""), clock = clock)
    }

    /** #2900: a "<when> at <N> to <M> …" remind clause whose hour is a spoken word too ("at five to six on Monday call mum"). */
    private val NTM_WORD_CLAUSE_RE = Regex(
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\s+((?:(?:tomorrow|today|tonight|(?:this|next|on)\s+\w+)\s+)?(?:at|by)\s+(?:\d{1,2}|$CLOCK_HOUR_WORD_ALT))\s+to\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    /** #2900: the task part of a word-hour clock whose day follows the hour ("five to six on Monday call mum"). */
    private val NTM_WORD_DAY_PAYLOAD_RE = Regex(
        """^(?:(?:\d{1,2}|$CLOCK_HOUR_WORD_ALT)\s+(?:(?:(?:on|next|this)\s+)?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)|(?:on|next|this)\s+(?:mon|tues|tue|wed|thurs|thur|thu|fri|sat|sun)|mon|tues?|wed|thu(?:rs?)?|fri|sat|sun)\s|(?:midnight|midday|noon)\s+to\s)""",
        RegexOption.IGNORE_CASE,
    )

    /** #2898 round 3: a leading "to" after the day ("at 5 to 6 tomorrow to call mum"): the task is the rest. */
    private val LEADING_TO_RE = Regex("""^to\s+""", RegexOption.IGNORE_CASE)
    /** #2898: a day part right after the "N to M" clock: not placed (the clock is an afternoon reading), so the clause falls through. */
    /** #2897 round 5: a day part straight before a "to" form ("this arvo to call mum", "tomorrow morning to go running"): main's split reads it. */
    private val NTM_PART_TO_RE = Regex(
        """^(?:(?:this|next)\s+(?:(?!(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thu(?:rs?)?|fri|sat|sun)\b)\S+\s+)?)?(?:morning|afternoon|evening|arvo|night)\s+to\s+\S|^(?:tomorrow|today|tonight)\s+morning\s+to\s+\S""",
        RegexOption.IGNORE_CASE,
    )
    private val NTM_DAYPART_AFTER_RE = Regex(
        """^(?:(?:this|in\s+the|at)\s+)?(?:morning|afternoon|evening|arvo|night)\b""",
        RegexOption.IGNORE_CASE,
    )
    /** #2898: the task after "N to M": group 1 the hour M, group 2 the task. */
    private val NTM_PAYLOAD_RE = Regex("""^(\d{1,2}|$NTM_HOUR_ALT)\s+(\S.*)$""", RegexOption.IGNORE_CASE)

    /** The spoken hour of a clock idiom: one to twelve. "thirteen" and up are not clock hours (#2856). */
    private const val CLOCK_HOUR_WORD_ALT = "one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve"
    /** #2900: the hour of an "N to M" clock: a clock hour or midnight, midday, noon. */
    private const val NTM_HOUR_ALT = "one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|midnight|midday|noon"
    /** The spoken hour after "half" or "to" in a clock idiom, rewritten as its digit (#2856). Only the time span is rewritten. */
    private val IDIOM_SPOKEN_HOUR_RE = Regex("""\b(half|to)(\s+)($CLOCK_HOUR_WORD_ALT)\b""", RegexOption.IGNORE_CASE)
    private val REMIND_DAY_PART_RE = Regex("""\b(?:morning|afternoon|evening|night|arvo)\b""", RegexOption.IGNORE_CASE)
    /** A clock with am or pm, or noon or midnight: a time that needs no am or pm question. */
    private val REMIND_EXPLICIT_TIME_RE = Regex("""[ap]\.?m\b|noon|midnight""", RegexOption.IGNORE_CASE)
    private val REMIND_TRAIL_AT_CLOCK_RE = Regex("""\b(?:at|by)\s+\d""", RegexOption.IGNORE_CASE)
    private val REMIND_SCHEDULE_WORD_RE = Regex(
        """\b(?:today|tomorrow|tonight|morning|afternoon|evening|night|noon|midnight|at|by|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val GET_OR_WAKE_UP_RE = Regex("""^(?:get|wake)\s+up\b""", RegexOption.IGNORE_CASE)

    /**
     * A remind clause: the time or day said before the task (from a leading adjunct or the head), and the task X.
     * [verbatim] is a "remind me <when> that S" clause (#2803): S is the reminder's item as dictated, never read as a task.
     */
    class RemindClause(
        val whenText: String?,
        val payload: String,
        val verbatim: Boolean = false,
        val clock: String? = null,
        /** #2898: a read clock with a day part after it, which is not placed: the clause falls through. */
        val fallThrough: Boolean = false,
    )

    /** The schedule read from a task that is not a clock command: the item, and its day or time. */
    class RemindTail(val item: String, val day: String?, val time: String?)

    /** The day and the time of a remind "when" phrase, each null when absent. */
    class RemindWhen(val day: String?, val time: String?)

    /** The "remind me" that a lead when may stand before. */
    private val REMIND_MID_RE = Regex("""\bremind\s+(?:me|us)\b""", RegexOption.IGNORE_CASE)

    /** The remind clause of [clause] (frame 5), or null when no remind head starts it or the head's time is not a plain one. */
    fun remindClause(clause: String): RemindClause? {
        val text = spokenMinuteAsDigit(clause.replace('’', '\'').replace('‘', '\'').trim())
        // A when before "remind me" (#2745 round 2, round 3): "tomorrow at ten to 6 remind me to cancel the alarm" reads its when
        // as the reminder's, so a time before the head is never a command.
        REMIND_MID_RE.find(text)?.takeIf { it.range.first > 0 }?.let { mid ->
            val lead = text.substring(0, mid.range.first).trim().trimEnd(',').trim()
            if (isThatWhen(lead)) {
                remindClause(text.substring(mid.range.first))?.takeIf { it.whenText == null }?.let { inner ->
                    return RemindClause(whenText = lead, payload = inner.payload, verbatim = inner.verbatim)
                }
            }
        }
        // #2694: a leading relative time, "in 20 minutes remind me to X", is the reminder's time (not a clock adjunct).
        REMIND_LEADING_RELATIVE_RE.matchEntire(text)?.let { leading ->
            val relative = leading.groupValues[1]
            val rest = leading.groupValues[2].trim()
            val match = REMIND_HEADS.firstNotNullOfOrNull { it.matchEntire(rest) }
            if (match != null && match.groupValues[1].isEmpty() && !REMIND_HOUR_TO_RE.containsMatchIn(match.groupValues[2])) {
                return RemindClause(whenText = relative, payload = match.groupValues[2].trim())
            }
        }
        val adjunct = ADJUNCT_RE.find(text)?.takeIf { it.range.first == 0 }
        val adjunctText = adjunct?.value?.trim()?.trimEnd(',')?.trim()
        if (adjunct != null && (adjunctText == null || !REMIND_WHEN_WHOLE_RE.matches(adjunctText))) return null
        val rest = if (adjunct != null) text.substring(adjunct.range.last + 1).trim() else text
        // Only when words stand before "that". Anything else is not a remind-when statement, and the heads below read it.
        REMIND_WHEN_THAT_RE.matchEntire(rest)?.let { that ->
            val statementWhen = that.groupValues[1].trim()
            if (isThatWhen(statementWhen) && (adjunctText == null || isThatWhen(adjunctText))) {
                val whenText = listOfNotNull(adjunctText, statementWhen).joinToString(" ")
                return RemindClause(whenText = whenText, payload = that.groupValues[2].trim(), verbatim = true)
            }
        }
        // #2807 round 4: any other "remind me <when> that S" (a dotted time, "midday", a clock the when words do not parse) is still
        // a reminder: S is the item and the reminder asks its time. It never falls back to the old set_alarm path. A task
        // ("remind me to buy milk that …") is not a when, so it is not taken here.
        REMIND_WHEN_THAT_RE.matchEntire(rest)?.let { that ->
            val statementWhen = that.groupValues[1].trim()
            val lower = statementWhen.lowercase()
            if (adjunct == null && !lower.startsWith("to ") && !lower.startsWith("about ") && !THAT_TASK_TO_RE.containsMatchIn(lower)) {
                return RemindClause(whenText = statementWhen, payload = that.groupValues[2].trim(), verbatim = true)
            }
        }
        REMIND_TO_HEAD_RE.matchEntire(rest)?.let { to ->
            val clock = toHourClock(to.groupValues[2], to.groupValues[3])
            if (adjunct == null) {
                // A bare hour ("at 7 to 8 to x", "quarter to 1") has no calendar clock here: it keeps the existing rules.
                clock ?: return null
                return RemindClause(whenText = to.groupValues[1].trim(), payload = to.groupValues[4].trim(), clock = clock)
            }
        }
        // #2856: a day part after the idiom ("at quarter to five this arvo to call mum"): the hour is read as a digit in the time span.
        REMIND_DAYPART_IDIOM_HEAD_RE.matchEntire(rest)?.let { idiom ->
            if (adjunct == null) {
                val whenText = IDIOM_SPOKEN_HOUR_RE.replace(idiom.groupValues[1].trim()) { m ->
                    "${m.groupValues[1]}${m.groupValues[2]}${NUMBER_WORDS.indexOf(m.groupValues[3].lowercase())}"
                }
                return RemindClause(whenText = whenText, payload = idiom.groupValues[2].trim())
            }
        }
        // "at half 5 to call mum", "tomorrow at quarter to 6 to call mum": the time is asked, the task stays whole.
        REMIND_IDIOM_HEAD_RE.matchEntire(rest)?.let { idiom ->
            if (adjunct == null) return RemindClause(whenText = idiom.groupValues[1].trim(), payload = idiom.groupValues[2].trim())
        }
        // #2900: "five to six on Monday call mum" reads its day after the clock; other word-hour clocks keep the old reads.
        if (adjunct == null) NTM_WORD_CLAUSE_RE.matchEntire(rest)?.takeIf { NTM_WORD_DAY_PAYLOAD_RE.containsMatchIn(it.groupValues[2]) }
            ?.let { w -> ntmClause(w.groupValues[1], w.groupValues[2])?.let { return it } }
        val match = REMIND_HEADS.firstNotNullOfOrNull { it.matchEntire(rest) } ?: return null
        val headWhen = match.groupValues[1].takeIf { it.isNotBlank() }
        // #2898: "remind me at 5 to 6 go to the shops" (no second "to"): the "N to M" clock is the when, and the task starts after M.
        // An unplaceable minute ("7 to 8") is not read here, so the clause falls through.
        if (headWhen != null && adjunct == null) ntmClause(headWhen, match.groupValues[2])?.let { return it }
        // "10 to 12 to ring mum" (pinned): the "N to H" time reads like the trailing form, "ring mum at 10 to 12" (#2807 round 4).
        REMIND_HOUR_TO_TASK_RE.matchEntire(match.groupValues[2].trim())?.let { hour ->
            val minute = headWhen?.let { Regex("""(\S+)$""").find(it)?.groupValues?.get(1) }
            val clock = minute?.let { toHourClock(it, hour.groupValues[1]) }
            if (headWhen == null || adjunct != null || clock == null) return null
            return RemindClause(whenText = headWhen, payload = hour.groupValues[2], clock = clock)
        }
        if (REMIND_HOUR_TO_RE.containsMatchIn(match.groupValues[2])) return null
        if (adjunct != null && headWhen != null) return null
        return RemindClause(whenText = adjunctText ?: headWhen, payload = match.groupValues[2].trim())
    }

    /**
     * A relative reminder time (#2694). [Minutes] is a time now + n minutes: "in 10 minutes", "in an hour", "in half an
     * hour". [Unclear] has no time yet, so the reminder asks when: "later", or a bare number ("in 5", no unit).
     */
    sealed class RelativeWhen {
        class Minutes(val minutes: Int) : RelativeWhen()
        object Unclear : RelativeWhen()
    }

    /** A leading relative time before the remind head: "in 20 minutes, remind me to X" (group 1 the time, group 2 the rest). */
    private val REMIND_LEADING_RELATIVE_RE = Regex(
        """^(in\s+$REMIND_DURATION)(?:,\s*|\s+)(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val REMIND_BARE_RELATIVE_RE = Regex(
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?remind\s+(?:me|us)\s+(in\s+$REMIND_DURATION)[\s.!?]*$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The relative time of a "when" phrase, or null when [phrase] is not relative ("tomorrow", "for 5pm", "half past 8").
     * A relative time is "in <duration>" or "after <duration>", "<duration> from now", "<duration> or so", or a bare
     * duration with a unit or a fraction ("half an hour", "an hour and a half"). "in 5" and "in 0 minutes" are
     * [RelativeWhen.Unclear]: the reminder asks again (#2982). A length the parser cannot read is null here, and
     * [refusesTimeAnswer] catches it.
     */
    fun relativeWhen(phrase: String?): RelativeWhen? {
        val text = phrase?.trim()?.replace(Regex("\\s+"), " ")?.lowercase()
            ?.replace(RELATIVE_POLITE_ENDING, "")?.trim() ?: return null
        if (text == "later") return RelativeWhen.Unclear
        // "5 from now" is an "in" reading with no amount: the reminder asks when (#2982 review).
        val hasIn = text.startsWith("in ") || text.startsWith("after ") || text.endsWith(" from now")
        var body = if (text.startsWith("in ") || text.startsWith("after ")) text.substringAfter(' ').trim() else text
        body = body.removePrefix("about ").removePrefix("around ").trim()
        repeat(RELATIVE_SUFFIXES) { body = RELATIVE_SUFFIX.replace(body, "").trim() }
        val minutes = relativeMinutes(body)
        if (minutes == null) {
            // A bare number has no unit yet, so the reminder asks when: "in 5". Any other text is not relative.
            return if (hasIn && amountOf(body) != null) RelativeWhen.Unclear else null
        }
        // Zero, or a day or more, is not a relative reading after "in": the reminder asks when. Without "in" it is no time.
        if (minutes <= 0 || minutes > 24 * 60) return if (hasIn) RelativeWhen.Unclear else null
        return RelativeWhen.Minutes(minutes)
    }

    /** Words an answer may end with that do not change the time: "from now", "or so", "20 minutes' time" (#2982). */
    private val RELATIVE_SUFFIX = Regex("""(?:\s+from\s+now|\s+or\s+so|['’]s?\s+time)$""")
    private const val RELATIVE_SUFFIXES = 3

    /** A trailing "please" or "thanks" with its comma, and any final punctuation: "in 20 minutes, please." (#2982). */
    private val RELATIVE_POLITE_ENDING = Regex("""(?:[\s,]+(?:please|pls|thanks|thank you))?[\s,.!?]*$""")

    /** A count an answer may hold: up to four digits, or one written-out count (see [WRITTEN_AMOUNT]), never a sum of two. */
    private val AMOUNT = "(\\d{1,4}|$WRITTEN_AMOUNT)"
    private val RELATIVE_THREE_QUARTERS_RE = Regex("""^(?:three|3)\s+quarters?\s+(?:of\s+)?an?\s+hours?$""")
    private val RELATIVE_HOURS_AND_HALF_RE = Regex("""^$AMOUNT\s+(?:hours?|hrs?)\s+and\s+a\s+half$""")
    private val RELATIVE_AND_HALF_HOURS_RE = Regex("""^$AMOUNT\s+and\s+a\s+half\s+(?:hours?|hrs?)$""")
    private val RELATIVE_HOURS_MINUTES_RE = Regex("""^$AMOUNT\s+(?:hours?|hrs?)\s+(?:and\s+)?$AMOUNT\s+(?:minutes?|mins?)$""")
    private val RELATIVE_DECIMAL_HOURS_RE = Regex("""^(\d{1,3})\.(\d)\s*(?:hours?|hrs?)$""")
    private val RELATIVE_AMOUNT_UNIT_RE = Regex("""^$AMOUNT\s*(minutes?|mins?|min|hours?|hrs?|hr)$""")

    /**
     * The minutes a duration names, or null for any other text (#2982): "half an hour", "quarter of an hour", "three quarters
     * of an hour", "an hour and a half", "one and a half hours", "1 hour 20 minutes", "an hour and ten minutes", "2.5 hours",
     * "20 minutes", "twenty five minutes". A count is digits or one written count, read by [writtenQuantity].
     */
    private fun relativeMinutes(body: String): Int? {
        when (body) {
            "half an hour" -> return 30
            "quarter of an hour", "a quarter of an hour", "quarter hour", "a quarter hour" -> return 15
        }
        if (RELATIVE_THREE_QUARTERS_RE.matches(body)) return 45
        RELATIVE_HOURS_AND_HALF_RE.matchEntire(body)?.let { m -> return amountOf(m.groupValues[1])?.let { it * 60 + 30 } }
        RELATIVE_AND_HALF_HOURS_RE.matchEntire(body)?.let { m -> return amountOf(m.groupValues[1])?.let { it * 60 + 30 } }
        RELATIVE_HOURS_MINUTES_RE.matchEntire(body)?.let { m ->
            val hours = amountOf(m.groupValues[1]) ?: return null
            val minutes = amountOf(m.groupValues[2]) ?: return null
            return hours * 60 + minutes
        }
        RELATIVE_DECIMAL_HOURS_RE.matchEntire(body)?.let { m ->
            return (m.groupValues[1].toInt() * 10 + m.groupValues[2].toInt()) * 6
        }
        val match = RELATIVE_AMOUNT_UNIT_RE.matchEntire(body) ?: return null
        val amount = amountOf(match.groupValues[1]) ?: return null
        return amount * (if (match.groupValues[2].startsWith("h")) 60 else 1)
    }

    /** One count: up to four digits, or exactly one written-out count. Null for a sum of words ("ten fifteen") or any other text. */
    private fun amountOf(text: String): Int? {
        val t = text.trim()
        return when {
            DIGIT_AMOUNT_RE.matches(t) -> t.toInt()
            WRITTEN_COUNT_RE.matches(t) -> writtenQuantity(t)
            else -> null
        }
    }

    private val DIGIT_AMOUNT_RE = Regex("""\d{1,4}""")
    private val WRITTEN_COUNT_RE = Regex("^$WRITTEN_AMOUNT$")

    /** A length unit: "10 seconds", "20 minutes", "2 days", "20m", "2h", "1h30", "8h30". */
    private val LENGTH_UNIT_RE = Regex("""\d\s*[mh](?![a-z])|\b(?:seconds?|secs?|minutes?|mins?|hours?|hrs?|days?|weeks?)\b""")

    /**
     * A 24-hour time written with "hours" or "hrs", as "at 1900 hours", "1900 hrs", "0700 hrs", "19:00 hours": a clock, not a
     * length, as on dev (#2982 review). "20h" alone is not exempt, so it is asked again.
     */
    private val MILITARY_HOURS_RE = Regex("""^(?:at\s+)?(?:\d{4}|\d{1,2}:\d{2})\s*(?:hours?|hrs?)$""")

    /**
     * True when a reminder or alarm time reply must be refused and asked again, never read as a clock (#2982 review): a
     * relative time after "in" with no amount ("in 5", "in 0 minutes"), or a length with a unit that [relativeWhen] cannot
     * turn into minutes ("in 10 seconds", "in 2 days", "20 minutes before 5", "in 20m"). "1900 hours" is a clock.
     */
    fun refusesTimeAnswer(text: String): Boolean {
        val t = text.trim().replace(Regex("\\s+"), " ").lowercase().trimEnd('.', '!', '?')
        val relative = relativeWhen(t)
        if (relative is RelativeWhen.Unclear) return true
        if (MILITARY_HOURS_RE.matches(t)) return false
        return LENGTH_UNIT_RE.containsMatchIn(t) && relative !is RelativeWhen.Minutes
    }

    /** A day and am/pm clock: [RelativeClock]. "today" or "tomorrow" and "2:20 pm", as a typed reply gives them (#2982). */
    data class RelativeClock(val day: String, val clock: String)

    /** The clock of [relative] when it is a relative time read from [now], else null. */
    fun relativeClock(relative: RelativeWhen?, now: LocalDateTime): RelativeClock? =
        (relative as? RelativeWhen.Minutes)?.let { relativeClockOf(now, it.minutes) }

    /**
     * The day and clock that [minutes] after [now] reads in [zone] (#2982 review). The minutes are real elapsed time, so the
     * clock change at 3 am moves the clock as it does on the phone. A target with seconds rounds to the nearest whole minute. The one function for relative times: the reminder answer, the alarm answer and the
     * remind sentence all use it.
     */
    fun relativeClockOf(now: LocalDateTime, minutes: Int, zone: ZoneId = ZoneId.systemDefault()): RelativeClock {
        var target = now.atZone(zone).plusMinutes(minutes.toLong())
        // Nearest whole minute: 14:00:10 + 20 minutes is 14:20, 14:00:45 + 20 minutes is 14:21 (#2982 review).
        if (target.second != 0 || target.nano != 0) target = target.plusSeconds(30).truncatedTo(ChronoUnit.MINUTES)
        val local = target.toLocalDateTime()
        val date = local.toLocalDate()
        // A day past tomorrow is its real date, as an ISO date the reminder and alarm resolvers read.
        val day = when (date) {
            now.toLocalDate() -> "today"
            now.toLocalDate().plusDays(1) -> "tomorrow"
            else -> date.toString()
        }
        return RelativeClock(day, amPmClock(local.hour, local.minute))
    }

    /** A 24-hour clock as "7:05 am" or "12:05 pm", the form a typed reply gives. */
    fun amPmClock(hour: Int, minute: Int): String {
        val hour12 = if (hour % 12 == 0) 12 else hour % 12
        return "%d:%02d %s".format(hour12, minute, if (hour < 12) "am" else "pm")
    }

    /** "remind me in 10 minutes" with no task (#2694): the relative time of that clause, or null for any other clause. */
    fun relativeRemindBare(clause: String): RelativeWhen? =
        REMIND_BARE_RELATIVE_RE.matchEntire(normalisedApostrophes(clause))?.groupValues?.get(1)?.let(::relativeWhen)

    /** True when a remind task is a get-up or wake-up, which never becomes a reminder (it falls through as before). */
    fun isGetOrWakeUp(payload: String): Boolean = GET_OR_WAKE_UP_RE.containsMatchIn(payload)

    /** True when a remind clause has no task (the bare forget forms). */
    fun isBareForgetRemind(clause: String): Boolean = REMIND_BARE_FORGET_RE.matches(clause.trim())

    /**
     * The item and the schedule of a task that is not a clock command. Null when the task holds a time or day this
     * reading does not cover, so the caller leaves it to the router as before.
     */
    fun remindTail(payload: String): RemindTail? {
        // A part of the day, or a bare hour, is read by the existing reminder rules (day part and am/pm questions).
        if (REMIND_DAY_PART_RE.containsMatchIn(payload)) return null
        REMIND_TRAIL_TIME_RE.matchEntire(payload)?.let {
            val time = it.groupValues[3]
            if (!REMIND_EXPLICIT_TIME_RE.containsMatchIn(time)) return null
            return RemindTail(it.groupValues[1], trailDay(it.groupValues[2]), time)
        }
        // "the dentist at 3 tomorrow" (#2636 frame 6b): the time comes before the day, as in "at 3 tomorrow".
        REMIND_TIME_THEN_DAY_RE.matchEntire(payload)?.let {
            val time = it.groupValues[2]
            if (!REMIND_EXPLICIT_TIME_RE.containsMatchIn(time)) return null
            return RemindTail(it.groupValues[1], trailDay(it.groupValues[3]), time)
        }
        REMIND_TRAIL_DAY_RE.matchEntire(payload)?.let {
            val item = it.groupValues[1]
            return if (REMIND_TRAIL_AT_CLOCK_RE.containsMatchIn(item)) null
            else RemindTail(item, trailDay(it.groupValues[2]), null)
        }
        return if (REMIND_SCHEDULE_WORD_RE.containsMatchIn(payload)) null else RemindTail(payload, null, null)
    }

    /** The day word of a trailing day phrase, without its "on"; null when empty. */
    /** A task ending in a bare hour, "at 5" or "by 5:30" (no am or pm), with the hour as the time (#2745). */
    private val REMIND_TRAIL_BARE_HOUR_RE = Regex("""^(\S.*?)\s+(?:at|by)\s+(\d{1,2}(?::\d{2})?)\s*[.!?]*$""", RegexOption.IGNORE_CASE)

    /** The bare-hour reading of a task's trailing time, or null when the task does not end in a bare hour. */
    fun remindTailBareHour(payload: String): RemindTail? {
        val text = payload.trim()
        // A day part is read by the older rules, as before.
        if (REMIND_DAY_PART_RE.containsMatchIn(text)) return null
        val bare = REMIND_TRAIL_BARE_HOUR_RE.matchEntire(text) ?: return null
        val before = bare.groupValues[1]
        val time = bare.groupValues[2]
        // "book the dentist on Friday at 2": the day is split off the task, as the other trailing readings do.
        val item = REMIND_TRAIL_DAY_RE.matchEntire(before)?.let { RemindTail(it.groupValues[1], trailDay(it.groupValues[2]), time) }
            ?: RemindTail(before, null, time)
        // "the meeting that starts at 5": the "at 5" belongs to a that/which/when/where/who clause in the item, not to the task.
        // The task stays whole with no time, so the reminder asks its time (round 4 #2807).
        if (REMIND_BARE_HOUR_CLAUSE_RE.containsMatchIn(item.item)) return RemindTail(text, null, null)
        return item.takeIf { !REMIND_BARE_HOUR_DAY_WORD_RE.containsMatchIn(it.item) }
    }

    /** A relative clause in a bare-hour task's item ("the bus which leaves at 6"): its "at N" is not the task's time (round 4 #2807). */
    private val REMIND_BARE_HOUR_CLAUSE_RE = Regex("""\b(?:that|which|when|where|who)\b""", RegexOption.IGNORE_CASE)

    /** A "set / add / make / create / schedule a reminder" clause: its task keeps its own old reading, so the bare hour is not read (#2745). */
    private val REMINDER_SET_HEAD_RE = Regex(
        """^(?:please\s+)?(?:(?:can|could|would)\s+you\s+)?(?:set|add|make|create|schedule)\s+(?:me\s+)?(?:an?\s+)?reminder\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when [clause] is a "set / add a reminder" clause (see [REMINDER_SET_HEAD_RE]). */
    fun isReminderSetHead(clause: String): Boolean = REMINDER_SET_HEAD_RE.containsMatchIn(clause.trim())

    /** A day word inside a bare-hour task's item: such a task has a schedule the bare reading cannot place. */
    private val REMIND_BARE_HOUR_DAY_WORD_RE = Regex(
        """\b(?:today|tomorrow|tonight|morning|afternoon|evening|night|noon|midnight)\b""",
        RegexOption.IGNORE_CASE,
    )

    private fun trailDay(phrase: String): String? = phrase.replace(REMIND_ON_PREFIX_RE, "").lowercase().ifEmpty { null }

    /** The day (normalised: "this evening" is "tonight") and the time of a remind "when" phrase. */
    fun remindWhen(phrase: String?): RemindWhen {
        if (phrase.isNullOrBlank()) return RemindWhen(null, null)
        val dayText = REMIND_DAY_FIND_RE.find(phrase)?.value?.lowercase()
        val day = dayText?.let {
            when {
                it == "this morning" || it == "this afternoon" -> "today"
                it == "this evening" || it == "this arvo" -> "tonight"
                else -> it
            }
        }
        val time = phrase.replace(REMIND_DAY_FIND_RE, " ").replace(REMIND_PREPOSITION_RE, " ").trim().replace(Regex("\\s+"), " ")
        return RemindWhen(day, time.ifEmpty { null })
    }

    /** Cancel and stop intents that a "I need to …" or "can I …" clause never runs (D7 amendment, 17 Dec 2026). */
    val CANCEL_INTENTS: Set<String> = setOf("cancel_alarm", "cancel_timer", "cancel_timer_named")

    // ── Frames 6, 6b and 7: remember, don't forget (ADR 0023, #2636) ───────────────────────────────────────────

    /**
     * Frame 6: "remember (that) S", "don't forget that S", "note that S", "keep in mind (that) S". S is stored verbatim.
     * A lead that is not content ("this", "it", "to", "about", …) is not S: "remember this" and "remember to X" are
     * other frames.
     */
    private val REMEMBER_THAT_HEAD_RE = Regex(
        """^(?:please\s+)?(?:remember$HEAD_PUNCT(?:\s+that)?|(?:don't|do\s+not)\s+forget$HEAD_PUNCT\s+that|note$HEAD_PUNCT\s+that|keep\s+in\s+mind$HEAD_PUNCT(?:\s+that)?)""" +
            """\s+(?!(?:this|these|those|it|that|to|about|when|what|where|how|who|why|which|me|us|you|something|anything|everything|nothing)\b)(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Frame 6, memory form (#2752): "save a memory that S" and "save a memory: S". The word "memory" is whole, so "save a memo"
     * and "save a memory" never reach the note patterns. S is stored verbatim.
     */
    private val SAVE_MEMORY_HEAD_RE = Regex(
        """^(?:save|store)\s+(?:a\s+|an\s+|my\s+|the\s+)?memory(?:\s+that\s+|\s*[:,]\s*)(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    private val REMEMBER_QUESTION_RE = Regex(
        """^(?:please\s+)?(?:remember|don['’]t\s+forget|do\s+not\s+forget)\s+(?:who|why|which)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when [clause] is a question that starts with "remember who / why / which", not a memory or a task. */
    fun isRememberQuestion(clause: String): Boolean = REMEMBER_QUESTION_RE.containsMatchIn(clause.trim())

    /** Frame 6 content S, or null when [clause] is not a remember-that head. Verbatim, with its end punctuation removed. */
    fun rememberThatContent(clause: String): String? =
        (REMEMBER_THAT_HEAD_RE.matchEntire(normalisedApostrophes(clause)) ?: SAVE_MEMORY_HEAD_RE.matchEntire(normalisedApostrophes(clause)))
            ?.groupValues?.get(1)?.trim()?.trimEnd('.', '!', '?')
            ?.takeIf { it.isNotEmpty() }

    /**
     * Frame 6b: "don't forget <noun phrase>" with no "to", "that" or "about". Group 1 is the noun phrase. A noun phrase
     * that starts with "to" or "that" is frame 7 or 6, so it is not matched here.
     */
    private val DONT_FORGET_NOUN_HEAD_RE = Regex(
        """^(?:please\s+)?(?:don't|do\s+not)\s+forget$HEAD_PUNCT\s+(?!(?:to|that|about|me|us|you|i|it|this)\b)(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** Frame 6b: the noun phrase after "don't forget", or null when [clause] is not that head. */
    fun dontForgetNoun(clause: String): String? =
        DONT_FORGET_NOUN_HEAD_RE.matchEntire(normalisedApostrophes(clause))?.groupValues?.get(1)?.trim()?.trimEnd('.', '!', '?')
            ?.takeIf { it.isNotEmpty() }

    /** Frame 7: "remember to X" or "don't forget to X" (with a leading adjunct allowed). Group 1 is X. */
    private val REMEMBER_TO_HEAD_RE = Regex(
        """^(?:please\s+)?(?:remember$HEAD_PUNCT|(?:don't|do\s+not)\s+forget$HEAD_PUNCT)\s+to\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** A frame 7 clause: the time or day before the head (or null), and the task X. */
    class RememberTo(val whenText: String?, val payload: String)

    /** The frame 7 clause of [clause] (adjunct allowed), or null when no "remember to" / "don't forget to" head starts it. */
    fun rememberTo(clause: String): RememberTo? {
        val text = normalisedApostrophes(clause)
        val adjunct = ADJUNCT_RE.find(text)?.takeIf { it.range.first == 0 }
        val adjunctText = adjunct?.value?.trim()?.trimEnd(',')?.trim()
        if (adjunct != null && (adjunctText == null || !REMIND_WHEN_WHOLE_RE.matches(adjunctText))) return null
        val rest = if (adjunct != null) text.substring(adjunct.range.last + 1).trim() else text
        val payload = REMEMBER_TO_HEAD_RE.matchEntire(rest)?.groupValues?.get(1)?.trim()?.trimEnd('.', '!', '?') ?: return null
        if (payload.isEmpty()) return null
        return RememberTo(whenText = adjunctText, payload = payload)
    }

    /** A calendar task's first verb (frame 7 rule 1, owner ruling 17 Dec 2026): "put the dentist in my calendar", "add lunch…". */
    private val CALENDAR_PAYLOAD_HEAD_RE = Regex(
        """^(?:put|add|create|make|schedule|pop|block|set\s+up)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when [payload] starts with a calendar verb, so a calendar match begins at its first token. */
    fun startsWithCalendarVerb(payload: String): Boolean = CALENDAR_PAYLOAD_HEAD_RE.containsMatchIn(payload.trim())

    /** A "remind me …" task (frame 5's shape, or a remind form frame 5 leaves to the older path): not a to-do item. */
    private val REMIND_PAYLOAD_RE = Regex("""^remind\s+(?:me|us)\b""", RegexOption.IGNORE_CASE)

    /** True when [payload] starts with "remind me" or "remind us": frame 5's shape, which frame 7 never takes. */
    fun isRemindPayload(payload: String): Boolean = REMIND_PAYLOAD_RE.containsMatchIn(payload.trim())

    /**
     * A cancel, stop or dismiss of an alarm, timer or reminder, read from its shape (#2745): "cancel the alarm at 6", "stop the
     * timer at 5". Its trailing time belongs to it, so a remind task of this shape asks its own time, as a set does. The
     * route does not have to match: "cancel the alarm at 6" has no clock route with its time.
     */
    private val CANCEL_CLOCK_TASK_RE = Regex(
        """^(?:cancel|cancels|cancelled|canceled|cancelling|canceling|delete|deleted|remove|removed|clear|cleared|dismiss|dismissed|kill|stop|stopped|stopping|snooze|turn\s+off|switch\s+off)""" +
            """\s+(?:(?:the|my|that|this|a|an|our|your)\s+)?(?:[a-z0-9]+\s+)?(?:alarms?|timers?|reminders?)""" +
            """(?=\s*$|\s*[.!?,]|\s+(?:at|by|for|on|tomorrow|tonight|today|this|next|in|now|please|thanks|before|after|until)\b)""",
        RegexOption.IGNORE_CASE,
    )

    /** True when [payload] is a cancel or stop of an alarm, timer or reminder (see [CANCEL_CLOCK_TASK_RE]). */
    fun isCancelClockTask(payload: String): Boolean = CANCEL_CLOCK_TASK_RE.containsMatchIn(payload.trim())

    /** A cancel or stop task split from a trailing day (#2745): the task without the day (its time stays), and the day or null. */
    class CancelTaskDay(val item: String, val day: String?)

    /** The trailing day of a cancel or stop task (sign-offs stripped): "cancel the alarm on friday" is "cancel the alarm" on Friday. */
    fun cancelTaskDay(payload: String): CancelTaskDay {
        val text = RouterLeads.stripTrailingPolite(payload.trim()).trim()
        REMIND_TRAIL_DAY_RE.matchEntire(text)?.let { return CancelTaskDay(it.groupValues[1], trailDay(it.groupValues[2])) }
        return CancelTaskDay(text, null)
    }

    /** A message head in X ("tell Sarah to …", "text mum that …"): frame 9, not built yet, so the task never runs. */
    private val MESSAGE_PAYLOAD_RE = Regex(
        """^(?:tell|text|message|email|ask|sms)\s+(?!me\b|us\b|about\b)\S+(?:\s+\S+)?\s+(?:to|that|saying)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when [payload] is a message request (frame 9): a framed-but-unbuilt frame, so the caller does not run it. */
    fun isMessagePayload(payload: String): Boolean = MESSAGE_PAYLOAD_RE.containsMatchIn(payload.trim())

    /** True when [payload] has a day part ("morning", "afternoon", …) and no clock time. */
    fun hasDayPartOnly(payload: String): Boolean =
        REMIND_DAY_PART_RE.containsMatchIn(payload) && !hasClockTime(payload)

    /**
     * True when [payload] has a schedule of its own (a clock time, a day, a day part or an ordinal date), so it is a
     * reminder. "at the shops" and "sit in the sun" are not schedules: the day reading is the trailing-day reading, which
     * keeps a noun's "sun" as task text.
     */
    fun hasSchedule(payload: String): Boolean {
        val tail = remindTail(payload)
        return hasClockTime(payload) || tail?.day != null || tail?.time != null ||
            REMIND_DAY_PART_RE.containsMatchIn(payload) || REMIND_ORDINAL_DATE_RE.containsMatchIn(payload)
    }

    private const val MONTH_NAME =
        "(?:january|february|march|april|june|july|august|september|october|november|december)"

    /**
     * A named date or a birthday, anniversary or important date. These belong to the important-date rules, so frames 6 and 7
     * leave them to the older path ("remember that Emily's birthday is 19 November" is save_important_date).
     */
    private val NAMED_DATE_RE = Regex(
        """\b(?:birthdays?|anniversar(?:y|ies)|important\s+(?:dates?|days?))\b|\b$MONTH_NAME\b|\b\d{1,2}\s+may\b""" +
            """|\b\d{4}-\d{2}-\d{2}\b|\bon\s+\d{1,2}\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when [text] names a date or a birthday rule (see [NAMED_DATE_RE]). */
    fun isNamedDate(text: String): Boolean = NAMED_DATE_RE.containsMatchIn(text)

    /** A clock time in a noun phrase: "at 3", "at five", "by 5pm", "7:30 am", "noon". A day alone is not one (frame 6b). */
    private val CLOCK_TIME_RE = Regex(
        """\b(?:at|by)\s+(?:\d|one\b|two\b|three\b|four\b|five\b|six\b|seven\b|eight\b|nine\b|ten\b|eleven\b|twelve\b)""" +
            """|\b\d{1,2}(?::\d{2})?\s*[ap]\.?m\b|\b(?:noon|midnight)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** True when [text] names a clock time (frame 6b: a timed noun phrase is a reminder). */
    fun hasClockTime(text: String): Boolean = CLOCK_TIME_RE.containsMatchIn(text)

    private val REMIND_ORDINAL_DATE_RE = Regex("""\b(?:the\s+)?\d{1,2}(?:st|nd|rd|th)\b|\bon\s+\d{1,2}\b""", RegexOption.IGNORE_CASE)

    // Grocery check (ADR 0023 frame 7, #2613 and #2155): the exclusions are the #2613 lists, moved here unchanged except
    // for two pattern fixes (possessive names and holiday food). "Mum's chutney" and "Easter eggs" are groceries, while
    // "call mum", "with Sam" and "pick up the kids" are not.

    /** A person or event word that makes an item not a grocery (#2613). Possessive "Mum's" or "Dad's" is an item, not a person. */
    private val ITEM_NOT_LIST_RE = Regex(
        """\b(?:reminders?|alarms?|timers?|notes?|calendar|appointments?|meetings?|events?|birthdays?|anniversar(?:y|ies)|parties|party""" +
            """|christmas(?!\s+\S)|easter(?!\s+\S)""" +
            """|(?:christmas|easter)\s+(?:party|parties|day|dinner|lunch|holidays?|presents?|gifts?|trip|tree|break|weekend|sales?|events?|celebrations?)""" +
            """|today|tonight|tomorrow|yesterday|weekend|weeks?|days?|nights?|mornings?|afternoons?|evenings?|hours?|minutes?|mins?|seconds?|hrs?|months?|years?|trips?|mondays?|tuesdays?|wednesdays?|thursdays?|fridays?|saturdays?|sundays?""" +
            """|january|february|march|april|may|june|july|august|september|october|november|december|on|at|with|for|by|before|after|until|next|last|this|every|call|calls|ring|text|email|kids?|sam|am|pm)\b""" +
            """|\b(?:mum|mom|dad)\b(?!['’]s\b)""" +
            """|\d+\s*(?:am|pm|a\.m\.|p\.m\.|minutes?|mins?|hours?|hrs?|seconds?|days?|weeks?|months?|years?)\b|\d{1,2}:\d{2}|\b\d+(?:st|nd|rd|th)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** "to …" inside an item ("eggs to the carpool", "milk to jam"): a destination, so the item is not a grocery item. */
    private val ITEM_DESTINATION_RE = Regex("""\bto\s+\S""", RegexOption.IGNORE_CASE)

    /** A negation inside the item ("don't", "never", "no" …) is not a grocery (#2613). */
    private val ITEM_NEGATION_RE = Regex(
        """\b(?:don['’]t|do\s+not|never|no|not|can['’]?t|won['’]?t|didn['’]?t|isn['’]?t|shouldn['’]?t)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** The grocery verbs: "add", "buy", "get", "pick up" and "grab". Each needs the food signal (see [groceryPart]). Group 2 is the item. */
    private val GROCERY_TASK_RE = Regex("""^(add|buy|get|pick\s+up|grab)\s+(\S.*)$""", RegexOption.IGNORE_CASE)

    /** An articles or possessive lead that is not part of the grocery item ("the milk" is "milk"). */
    private val GROCERY_DETERMINER_RE = Regex("""^(?:the|a|an|some|my|your|our|of)\s+""", RegexOption.IGNORE_CASE)

    /** The grocery item of an "add / buy / pick up / grab X" task, or null when X is not grocery-shaped. */
    fun groceryItem(task: String): String? {
        val match = GROCERY_TASK_RE.matchEntire(withoutNamedList(task)) ?: return null
        // Every grocery verb (get, buy, add, pick up, grab) needs a food or household signal: "get Sarah from the airport",
        // "buy Tom lunch" and "get the bins out" are to-dos, not shopping (#2636 round 4).
        return groceryShape(match.groupValues[2].trim().trimEnd('.', '!', '?'))
    }

    /** The item of an "add / buy / pick up / grab X" task, with any named list removed; null when the task is not one. */
    fun addTaskItem(task: String): String? =
        GROCERY_TASK_RE.matchEntire(withoutNamedList(task))?.groupValues?.get(2)?.trim()?.trimEnd('.', '!', '?')?.ifEmpty { null }

    /** The grocery item of a bare noun phrase ("the milk"), or null when the phrase is not grocery-shaped (frame 6b). */
    fun groceryNoun(phrase: String): String? = groceryShape(phrase.trim())

    /**
     * Food and household words, the grocery catalogue. A catalogue word must be the head noun of its part (the last word
     * of it), so "water bill", "oil change" and "pick up litter" (rubbish) are not groceries (#2636 review, MED-1).
     */
    private val GROCERY_TERMS =
        "milk|eggs?|bread|buns?|rolls?|bagels?|croissants?|muffins?|tortillas?|wraps?|pita|cake|biscuits?|cookies?|crackers" +
            "|butter|margarine|cheese|yoghurt|yogurt|cream|ice\\s+cream|cottage\\s+cheese|bacon|ham|sausages?|mince|chicken|beef|lamb|fish|eggs" +
            "|bananas?|apples?|oranges?|grapes|lemons?|limes?|pears?|berries|strawberr(?:y|ies)|blueberr(?:y|ies)|mangoes?|mangos?" +
            "|avocados?|tomato(?:e?s)?|potato(?:e?s)?|onions?|carrots?|lettuce|spinach|cucumbers?|capsicums?|zucchini|courgettes?" +
            "|broccoli|cauliflower|cabbage|celery|mushrooms?|garlic|ginger|kumara|pumpkin|peas|corn|herbs|kiwifruit|kiwis?" +
            "|hummus|guacamole|salsa|dips?|pesto|peanut\\s+butter|vegemite|nutella|mayonnaise|mayo|ketchup|mustard|jam|honey" +
            "|rice|pasta|noodles?|flour|sugar|salt|pepper|oil|vinegar|sauce|chutney|cereal|oats|muesli|coffee|tea|beans?|juice" +
            "|water|soda|beer|wine|chips?|crisps|chocolate|lollies|nuts" +
            "|nappies|toilet\\s+paper|paper\\s+towels?|tissues|detergent|soap|shampoo|conditioner|toothpaste|deodorant" +
            "|sunscreen|body\\s+wash|razors?|batteries|printer\\s+ink|cling\\s+wrap|foil|bin\\s+bags?|garbage\\s+bags?" +
            "|sponges?|dishwasher\\s+tablets?|cat\\s+food|dog\\s+food|cat\\s+litter|zip\\s+lock|sandwich\\s+bags?"

    /** Cuts, forms and gaps added in round 4: "chicken breasts", "steak", "sourdough", "cheddar", "loo paper". */
    private const val GROCERY_TERMS_MORE =
        "breasts?|thighs?|fillets?|steaks?|chops?|drumsticks?|wings|ribs|prawns?|shrimp|salmon|tuna|pork|turkey|roast|schnitzel" +
            "|loins?|sourdough|cheddar|loo\\s+paper|wraps?|pies?|pastries|scones?|crumpets?|spaghetti|toothbrush|dishwashing\\s+liquid"

    private val GROCERY_HEAD_RE = Regex("""(?:^|\s)(?:$GROCERY_TERMS|$GROCERY_TERMS_MORE)(?:e?s)?$""", RegexOption.IGNORE_CASE)

    /** A measure or a count word before a grocery item ("2 litres of", "a dozen", "a bag of", "500 g"). */
    private val GROCERY_QUANTITY_RE = Regex(
        """\b\d+(?:\.\d+)?\s*(?:kgs?|g|grams?|ml|l|litres?|liters?|cans?|tins?|packets?|packs?|dozen)\b""" +
            """|\b(?:a|an|one|two|three|half\s+a)\s+dozen\b|\b(?:a|an|one|two|three)\s+(?:bags?|bottles?|packets?|tins?|boxes|cartons?|jars?|loaf|loaves|packs?|tubs?|bunch(?:es)?|punnets?|cans?)\s+of\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * A service, an object or a gift after a food-looking word: "water bill", "oil change", "fish tank", "chicken coop",
     * "a present". A part with one of these is not a grocery, even when it ends in a food word (#2636 MED-1, MED-2).
     */
    private val GROCERY_SERVICE_OBJECT_RE = Regex(
        """\b(?:bills?|changes?|tanks?|coops?|appointments?|orders?|repairs?|services?|fees?|fines?|tickets?|insurance|subscriptions?""" +
            """|contracts?|rates|tax|permits?|lessons?|gym|hutch|cages?|presents?|gifts?|cards?|outfits?|flowers?|haircuts?""" +
            """|serviced|repaired|fixed|checked|cut|done|sorted|collected|cleaned)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Grocery units that contain "and", kept whole so "mac and cheese" is one part (#2636 round 4). */
    private val GROCERY_UNITS_RE = Regex(
        """\b(?:mac\s+and\s+cheese|fish\s+and\s+chips|salt\s+and\s+pepper|bread\s+and\s+butter|peanut\s+butter\s+and\s+jam""" +
            """|bacon\s+and\s+eggs|rice\s+and\s+beans|sausage\s+and\s+mash)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val GROCERY_AND_RE = Regex("""\s+and\s+""", RegexOption.IGNORE_CASE)
    private const val GROCERY_UNIT_JOIN = "\u0001"

    /**
     * The parts of a list item: split on commas and "and". "salt and vinegar chips" is two parts, which both have to be
     * groceries, so "Tom and some milk" is not one (#2636 LOW-1). A known unit with "and" is one part (round 4).
     */
    private fun groceryParts(item: String): List<String> {
        val masked = GROCERY_UNITS_RE.replace(item) { it.value.replace(GROCERY_AND_RE, GROCERY_UNIT_JOIN) }
        return masked.split(Regex("""\s*,\s*|\s+and\s+""", RegexOption.IGNORE_CASE))
            .map { it.replace(GROCERY_UNIT_JOIN, " and ").trim().replace(GROCERY_DETERMINER_RE, "").trim() }
            .filter { it.isNotEmpty() }
    }

    /** "buy Ella a pie": a noun, then an inner determiner and a noun. That is a person and a thing, never a grocery (round 5). */
    private val GROCERY_PERSON_OBJECT_RE = Regex(
        """\S\s+(?:a|an|the|some|my|your|our|his|her|their|any)\s+\S""",
        RegexOption.IGNORE_CASE,
    )

    /** True when one part is a grocery: a head food word, or a quantity, and no service or object word. */
    private fun groceryPart(part: String): Boolean {
        if (GROCERY_SERVICE_OBJECT_RE.containsMatchIn(part)) return false
        // A word before an inner determiner ("Ella a pie", "Nikau some chips") is a person with an object, not a grocery.
        if (GROCERY_PERSON_OBJECT_RE.containsMatchIn(part)) return false
        return GROCERY_HEAD_RE.containsMatchIn(part) || GROCERY_QUANTITY_RE.containsMatchIn(part)
    }

    /** Courtesy words at the end of an item ("eggs please", "milk thanks") are not part of it (#2636 round 4). */
    private val GROCERY_TRAILING_POLITE_RE = Regex("""\s+(?:please|thanks|thank\s+you|too)\s*$""", RegexOption.IGNORE_CASE)

    /**
     * The item with its determiner removed, when no #2613 exclusion matches it and every list part is a grocery. Every
     * grocery verb and a bare frame 6b noun need the food or household signal.
     */
    private fun groceryShape(rawItem: String): String? {
        val item = rawItem.replace(GROCERY_TRAILING_POLITE_RE, "").trim()
        if (item.isEmpty() || item.split(Regex("\\s+")).size > GROCERY_MAX_WORDS) return null
        if (ITEM_NOT_LIST_RE.containsMatchIn(item) || ITEM_NEGATION_RE.containsMatchIn(item)) return null
        // A destination in the item ("eggs to the carpool") is not a grocery list: only a named list may follow "to".
        if (ITEM_DESTINATION_RE.containsMatchIn(item)) return null
        // A second verb in the item ("milk and stop the timer") is not a grocery list, however it reads.
        if (joinedToCommand(item)) return null
        val parts = groceryParts(item)
        if (parts.isEmpty() || parts.any { !groceryPart(it) }) return null
        return item.replace(GROCERY_DETERMINER_RE, "").trim().ifEmpty { null }
    }

    /** A grocery item is a short phrase ("2 litres of oat milk" is five words): a longer phrase is a task, not an item. */
    private const val GROCERY_MAX_WORDS = 5

    /** The "list" that a task names ("add milk to the party list"): the list words, without "my" or "the"; null when none. */
    private val NAMED_LIST_RE = Regex("""\s+to\s+(?:my|the)\s+((?:[\w'’-]+\s+)?list)$""", RegexOption.IGNORE_CASE)

    /** The list a grocery or to-do task names, or null when the task names none. */
    fun namedList(task: String): String? =
        NAMED_LIST_RE.find(task.trim())?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() && it != "list" }

    /** Removes the task's named-list phrase, so the item is what came before it. */
    fun withoutNamedList(task: String): String = task.trim().replace(NAMED_LIST_RE, "").trim()

    // ── Frame 9: message (ADR 0023, #2637) ──────────────────────────────────────────────────────────────────────

    /** Words that can never be a recipient's name. "tell me", "ask us" and "ask Jandal" are not message heads. */
    private const val MESSAGE_NOT_NAME =
        "to|that|saying|about|me|us|myself|you|jandal|it|this|a|an|the|some|someone|somebody|anyone|everyone|everybody|" +
            "nobody|him|her|them|and|or|not|if|when|for|on|at|with|from|is|are|be|in|of|by|now|later|what|how|why|where|" +
            "whether|who|my|your|our|their|his|i|we|he|she|they|there|just|also|please"

    /** One word of a recipient: a name or a role word, never a function word (see [MESSAGE_NOT_NAME]). */
    private const val MESSAGE_NAME = """(?!(?:$MESSAGE_NOT_NAME)\b)[a-z][a-z'’-]*"""

    /** A recipient in a keyword head: "Sarah", "Aunt Mary", "mum", "my boss", "the plumber". The check is in [isRecipientPhrase]. */
    private const val MESSAGE_CONTACT = """(?:(?:my|the)\s+)?$MESSAGE_NAME(?:\s+$MESSAGE_NAME){0,2}"""

    /** Family and role words: a recipient on their own, lowercase or capitalised ("mum", "the plumber", "my boss"). */
    private const val RECIPIENT_WORDS =
        "mum|mom|mother|mummy|mama|dad|dada|papa|father|nana|nan|nanna|grandma|grandad|grandpa|granny|gran|koro|kuia|" +
            "aunty|auntie|aunt|uncle|bro|brother|sis|sister|son|daughter|kids?|wife|husband|partner|cousin|boss|manager|" +
            "colleague|team|office|work|plumber|electrician|mechanic|doctor|dentist|vet|lawyer|accountant|landlord|" +
            "babysitter|nanny|school|teacher|coach|flatmate|housemate|neighbour|neighbor|mate|friend"

    /** Recipient words that name a place as often as a person: "I'm off to work", "I'm taking the dog to the vet". */
    private val PLACE_WORD_RE = Regex("""\b(?:work|school|office|doctor|dentist|vet|mechanic)$""", RegexOption.IGNORE_CASE)

    /** Assistant names: never a recipient (a body sent to one is never routed either). */
    private const val ASSISTANT_WORDS = "siri|alexa|google|cortana|bixby|gemini|chatgpt|copilot|assistant|jandal"

    /** Time nouns that open a clause ("after lunch", "after work"): not a condition's subject. */
    private const val TIME_NOUN_WORDS =
        "lunch|lunchtime|dinner|dinnertime|breakfast|tea|work|school|arvo|morning|afternoon|evening|night|tonight|" +
            "tomorrow|today|weekend|bedtime|christmas"

    private val RECIPIENT_WORD_RE = Regex("""^(?:$RECIPIENT_WORDS)$""", RegexOption.IGNORE_CASE)
    private val ASSISTANT_WORD_RE = Regex("""^(?:$ASSISTANT_WORDS)$""", RegexOption.IGNORE_CASE)
    private val TIME_NOUN_RE = Regex("""^(?:$TIME_NOUN_WORDS)$""", RegexOption.IGNORE_CASE)

    /** Words that can start a clause but never name a person, even capitalised ("Hey", "I'm", "Nobody"). */
    private val NOT_A_NAME_RE = Regex(
        """^(?:i|i['’]\w+|me|us|we|you|he|she|they|it|this|that|there|nobody|someone|somebody|everyone|everybody|anyone|""" +
            """hi|hey|hello|happy|good|thanks|thank|sorry|love|see|cheers|ok|okay|yes|no|just|if|when|once|the|a|an|my|your|our|their|his|her|""" +
            // Adverbs and settings nouns: "text now I'm late", "text reminders on", "message mode on" are not recipients.
            """now|again|later|back|quickly|soon|still|on|off|reminders|notifications|alerts|mode|messages|size|font|volume|brightness)$""",
        RegexOption.IGNORE_CASE,
    )

    /** Trailing punctuation that is not part of a word in a recipient or a clause. */
    private fun cleanWord(word: String): String = word.trimEnd(',', ';', ':', '.', '!', '?')

    /**
     * True when [word] (as typed, so case counts) can name a recipient on its own: a family or role word, or a capitalised
     * name. Assistant names, pronouns and greetings never do.
     */
    fun isRecipientWord(word: String): Boolean {
        val cleaned = cleanWord(word)
        if (cleaned.isEmpty() || !cleaned.all { it.isLetter() || it == '\'' || it == '’' || it == '-' }) return false
        val lower = cleaned.lowercase()
        if (ASSISTANT_WORD_RE.matches(lower) || NOT_A_NAME_RE.matches(lower)) return false
        if (RECIPIENT_WORD_RE.matches(lower)) return true
        return cleaned.first().isUpperCase()
    }

    /** A phone number as typed: digits with spaces, dashes or brackets, optionally with a leading plus. */
    private val PHONE_RE = Regex("""^\+?\d[\d\s()-]{5,}$""")

    /** A phone number at the start of a clause ("021 555 1234 saying hi"). */
    private val PHONE_LEAD_RE = Regex("""^\+?\d[\d\s()-]{5,}\b""")

    /** True when a keyword head's recipient parses: "my / the" + a family word, or one or two recipient words. */
    private fun isRecipientPhrase(contact: String): Boolean {
        // A phone number is a recipient ("text 021 555 1234 saying hi").
        if (PHONE_RE.matches(contact.trim())) return true
        val words = contact.trim().split(Regex("\\s+")).map { cleanWord(it) }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        if (words[0].lowercase() == "my" || words[0].lowercase() == "the") {
            return words.size == 2 && RECIPIENT_WORD_RE.matches(words[1])
        }
        if (words.size in 2..3) {
            return isRecipientWord(words[0]) && words.drop(1).all { isRecipientWord(it) && it.first().isUpperCase() }
        }
        return words.size == 1 && isRecipientWord(words[0])
    }

    /** A keyword head: "text / message / tell / ask / email <contact> (that / to / saying) BODY" (group 1 verb, 2 contact, 3 body). */
    private val MESSAGE_BODY_RE = Regex(
        """^(text|sms|message|tell|ask|email)\s+($MESSAGE_CONTACT)\s+(?:(?:a|an)\s+)?(?:(?:message|text|msg|note)\s+)?""" +
            """(?:to|that|saying)\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * "send a message / text / email to X saying|that …" and "send X a message / text saying|that …": the body is text in a
     * draft, never a command (coordinator decision, 18 Dec 2026, PR #2730). Groups: kind, contact, body (form 1); contact,
     * kind, body (form 2).
     */
    private val SEND_TO_BODY_RE = Regex(
        """^send\s+(?:(?:a|an)\s+)?(text\s+message|text\s+msg|message|text|sms|email)\s+to\s+((?:$MESSAGE_CONTACT(?:\s+and\s+$MESSAGE_CONTACT)?)|myself)\s+(?:saying|that)\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Self-send with a body keyword (#2740 review round 2): "email me saying …", "text me to say …". The recipient is "myself",
     * as main's self-send route names it, and the body after the keyword is the draft text, never a command. "that" is not a
     * keyword here: "text me that link" is a deictic object, so it falls through unframed (round 3), never cut.
     */
    private val MESSAGE_SELF_BODY_RE = Regex(
        """^(text|sms|message|email)\s+(?:me|myself)\s+(?:(?:a|an)\s+)?(?:(?:message|text|msg|note|email)\s+)?(?:saying|to\s+say)\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** "send a message saying BODY" with no recipient named: a draft whose recipient is asked for (contact null). */
    private val SEND_BARE_BODY_RE = Regex(
        """^send\s+(?:a|an)\s+(message|text|sms|email|msg)\s+(?:saying|that)\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** "text saying BODY" (#2806): "saying" is the keyword, never a recipient (group 1 verb, group 2 body). */
    private val SAYING_HEAD_RE = Regex("""^(text|sms|message|email)\s+saying(?:\s+(\S.*))?$""", RegexOption.IGNORE_CASE)

    private val TO_RE = Regex("""\sto\s""", RegexOption.IGNORE_CASE)

    /**
     * "email me the notes", "email me tomorrow about the rent" (#2806): words between "me" and the subject or the body belong to no slot,
     * so the older path would take them as the contact. The words that open a slot there ("about", "subject", "saying") are left to it.
     */
    private val EMAIL_ME_OTHER_RE = Regex(
        """^email\s+(?:me|myself|us)\s+(?!(?:about|regarding|re|subject|with|that|and|body|message|saying|containing)\b)\S""",
        RegexOption.IGNORE_CASE,
    )

    private val ME_OTHER_CONTACT_RE = Regex("""^(?:me|myself|us)\s+(?!and\b)\S""", RegexOption.IGNORE_CASE)

    /**
     * Pattern-level boundary for a message body (#2740). A send / text / message / email head with a body keyword
     * ("saying", "that", "to say") is a message even when no recipient parses ("send a message to aunt mary jane
     * saying …" in lower case). Such a clause is framed, so the body never runs as a command. "tell" and "ask" are
     * not here: "tell stories that …" is not a message.
     */
    private val MESSAGE_PAYLOAD_HEAD_RE = Regex(
        """^(?:send\s+(?:(?:a|an)\s+)?(?:message|text|sms|email|msg)\b|(?:text|sms|message|email)\b\s+(?!(?:that|saying)\s)).*?\s(?:saying|that|to\s+say)\s+\S""",
        RegexOption.IGNORE_CASE,
    )

    private val SEND_CONTACT_BODY_RE = Regex(
        """^send\s+($MESSAGE_CONTACT)\s+(?:a|an)\s+(message|text|sms|email)\s+(?:saying|that)\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** A keyword head with no recipient named ("text someone saying hello"): the draft asks who (group 1 verb, 2 body). */
    private val MESSAGE_NOBODY_RE = Regex(
        """^(text|sms|message|tell|ask)\s+(?:someone|somebody|anyone|everyone)\s+(?:(?:a|an)\s+)?(?:(?:message|text|msg)\s+)?""" +
            """(?:to|that|saying)\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** A message head with no keyword (group 1 verb, group 2 the rest). The recipient is read by [bareRecipient]. */
    private val BARE_HEAD_RE = Regex("""^(text|sms|message|tell|ask)\s+(\S.*)$""", RegexOption.IGNORE_CASE)

    /** A recipient with no keyword: the contact and the body. */
    class BareRecipient(val contact: String, val body: String)

    /** A phone number as the message keyword may follow ("021 555 1234 saying hi"): dropped from the body. */
    private val PHONE_KEYWORD_RE = Regex("""^(?:saying|that|to)\s+""", RegexOption.IGNORE_CASE)

    /**
     * A lowercase single word that may be a name: voice transcripts are lowercased, so capitals cannot be the only evidence.
     * Assistant names, pronouns, greetings and time nouns are never names. The body check is the other half of the rule.
     */
    private fun isLowercaseName(word: String): Boolean {
        val cleaned = cleanWord(word)
        if (cleaned.isEmpty() || !cleaned.all { it.isLetter() || it == '\'' || it == '’' || it == '-' }) return false
        val lower = cleaned.lowercase()
        return !ASSISTANT_WORD_RE.matches(lower) && !NOT_A_NAME_RE.matches(lower) && !TIME_NOUN_RE.matches(lower)
    }

    /** A bare recipient needs a body that starts like a clause or a command; a capital letter alone is not enough. */
    private fun bodyChecked(contact: String, body: String): BareRecipient? {
        // A one-word "on" or "off" is a setting, never a clause ("text reminders on").
        if (body.trim().lowercase().trimEnd('.', '!', '?') in setOf("on", "off")) return null
        return if (CLAUSE_START_RE.containsMatchIn(body) || ITEM_COMMAND_HEAD_RE.containsMatchIn(body)) BareRecipient(contact, body) else null
    }

    /**
     * The recipient of a head with no keyword, read as typed. A phone number is the recipient, with any keyword dropped. Otherwise:
     * "my / the" + a family word; one recipient word (a family word, or a capitalised or lowercase name) whose body starts
     * like a clause or a command; or two words with the second capitalised ("Aunt Mary"). A lowercase second word is the body,
     * so "text aunt mary I'm late" finds no recipient. Null when none parses, so the caller keeps the clause.
     */
    fun bareRecipient(rest: String): BareRecipient? {
        PHONE_LEAD_RE.find(rest)?.let { match ->
            val body = rest.substring(match.range.last + 1).trim().replace(PHONE_KEYWORD_RE, "").trim()
            return if (body.isEmpty()) null else BareRecipient(contact = match.value.trim(), body = body)
        }
        val tokens = Regex("""\S+""").findAll(rest).toList()
        if (tokens.size < 2) return null
        val first = cleanWord(tokens[0].value)
        if (first.lowercase() == "my" || first.lowercase() == "the") {
            if (tokens.size < 3 || !RECIPIENT_WORD_RE.matches(cleanWord(tokens[1].value))) return null
            val contactEnd = tokens[1].range.first + cleanWord(tokens[1].value).length
            return bodyChecked(rest.substring(0, contactEnd), rest.substring(tokens[2].range.first).trim())
        }
        if (!isRecipientWord(first) && !isLowercaseName(first)) return null
        if (tokens.size >= 3) {
            val second = cleanWord(tokens[1].value)
            if (second.isNotEmpty() && second.first().isUpperCase() && isRecipientWord(second)) {
                return bodyChecked(rest.substring(0, tokens[1].range.first + second.length), rest.substring(tokens[2].range.first).trim())
            }
        }
        return bodyChecked(rest.substring(0, first.length), rest.substring(tokens[1].range.first).trim())
    }

    /** True when a "tell / ask" body starts like a clause ("I'm running late", "if she wants pizza", "dinner's ready", "good morning"). */
    private val CLAUSE_START_RE = Regex(
        """^(?:(?:i|we|you|he|she|they|it|there|this|that|if|when|once|where|what|how|why|is|are|will|can|hi|hey|hello|happy|""" +
            """good|thanks|thank|congrats|love|sorry|see|cheers|ok|okay|yes|no|just|on|running|coming|outside|here|home|late|""" +
            """almost|ready|done)\b|[a-z]+['’]s\b)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Frame 9 verdict for a message head. [Draft] is a user-mediated send_sms or send_email: the recipient (null when none is
     * named) and the body, verbatim. [Framed] is a head whose recipient is named but whose body does not draft: nothing runs.
     */
    sealed interface MessageFrame {
        data class Draft(val email: Boolean, val contact: String?, val body: String) : MessageFrame
        data object Framed : MessageFrame

        /** A text head whose recipient does not parse ("text size bigger"): an unframed fall-through, so no send_sms slot is asked. */
        data object Unframed : MessageFrame
    }

    /**
     * A "send … to X saying|that" head names its recipient, so the draft takes the contact as written ("sam" included, as on
     * main). Only the body is framed: it is text in the draft and never runs.
     */
    private fun sendBodyFrame(kind: String, contact: String, body: String): MessageFrame =
        MessageFrame.Draft(email = kind.equals("email", ignoreCase = true), contact = contact, body = body)

    /**
     * "text saying BODY (to X)" (#2806). A family or role word at the end is the recipient. With no "to" the draft asks who. Any other
     * "to" ("I'm outside to Hana", "I'm heading to Hamilton") may or may not name one, so the model reads the turn.
     */
    private fun sayingFrame(text: String): MessageFrame? {
        val match = SAYING_HEAD_RE.matchEntire(text) ?: return null
        val email = match.groupValues[1].equals("email", ignoreCase = true)
        val said = match.groupValues[2].trim()
        if (said.isEmpty() || said.startsWith("to ", ignoreCase = true)) return MessageFrame.Unframed
        val to = TO_RE.findAll(said).lastOrNull() ?: return MessageFrame.Draft(email, contact = null, body = said)
        val contact = said.substring(to.range.last + 1).trim()
        val words = contact.split(' ')
        val isPerson = isRecipientPhrase(contact) && RECIPIENT_WORD_RE.matches(words.last()) && !PLACE_WORD_RE.containsMatchIn(contact)
        // "listen to mum" and "give the dog to mum" do not start like a clause, so that "to" may belong to the message: the
        // model reads them, as before. An email always asked for something, so it has no such rule.
        if (!isPerson || (!email && bodyChecked(contact, said) == null)) return MessageFrame.Unframed
        return MessageFrame.Draft(email, contact, body = said.substring(0, to.range.first).trimEnd(' ', ','))
    }

    /**
     * The frame 9 verdict of [clause], or null when the older path keeps it. Keyword heads draft when the recipient parses,
     * and are framed otherwise. A bare head drafts only when a recipient parses ("text mum I'm late", "tell Sam happy
     * birthday"); a "tell / ask" body must also start like a clause. "tell me", "ask Jandal", "tell stories about dogs",
     * "text size bigger" and "message notifications off" are not drafts.
     */
    fun messageFrame(clause: String): MessageFrame? {
        val text = normalisedApostrophes(clause).trimEnd('.', '!', '?').trim()
        sayingFrame(text)?.let { return it }
        MESSAGE_BODY_RE.matchEntire(text)?.let { match ->
            val contact = match.groupValues[2].trim()
            return if (isRecipientPhrase(contact)) {
                MessageFrame.Draft(email = match.groupValues[1].equals("email", ignoreCase = true), contact = contact, body = match.groupValues[3].trim())
            } else {
                MessageFrame.Framed
            }
        }
        MESSAGE_SELF_BODY_RE.matchEntire(text)?.let { match ->
            return MessageFrame.Draft(email = match.groupValues[1].equals("email", ignoreCase = true), contact = "myself", body = match.groupValues[2].trim())
        }
        MESSAGE_NOBODY_RE.matchEntire(text)?.let { match ->
            return MessageFrame.Draft(email = false, contact = null, body = match.groupValues[2].trim())
        }
        SEND_TO_BODY_RE.matchEntire(text)?.let { match ->
            return sendBodyFrame(kind = match.groupValues[1], contact = match.groupValues[2].trim(), body = match.groupValues[3].trim())
        }
        SEND_CONTACT_BODY_RE.matchEntire(text)?.let { match ->
            return sendBodyFrame(kind = match.groupValues[2], contact = match.groupValues[1].trim(), body = match.groupValues[3].trim())
        }
        SEND_BARE_BODY_RE.matchEntire(text)?.let { match ->
            return MessageFrame.Draft(email = match.groupValues[1].equals("email", ignoreCase = true), contact = null, body = match.groupValues[2].trim())
        }
        BARE_HEAD_RE.matchEntire(text)?.let { match ->
            val verb = match.groupValues[1].lowercase()
            val rest = match.groupValues[2].trim()
            val words = rest.split(Regex("\\s+")).map { cleanWord(it) }.filter { it.isNotEmpty() }
            val first = words.firstOrNull() ?: return null
            // "me", "myself", "us" and "Jandal" are never recipients: the older path keeps them ("tell me the time").
            // A body keyword after "me" ("text me that link") is undraftable: unframed, never cut or run (#2740 round 3).
            if (first.lowercase() in setOf("me", "myself", "us", "jandal")) {
                return if (MESSAGE_PAYLOAD_HEAD_RE.containsMatchIn(text)) MessageFrame.Unframed else null
            }
            // A named assistant is never a recipient, and its body must not run: framed.
            if (ASSISTANT_WORD_RE.matches(first)) return MessageFrame.Framed
            val recipient = bareRecipient(rest)
            if (recipient != null) {
                // "tell / ask" drafts only when the body is a clause; a command body is framed, so it never runs.
                if ((verb == "tell" || verb == "ask") && !CLAUSE_START_RE.containsMatchIn(recipient.body)) return MessageFrame.Framed
                return MessageFrame.Draft(email = false, contact = recipient.contact, body = recipient.body)
            }
            // No recipient parses. "text" heads go to the model unframed, so no send_sms slot is asked for a non-message.
            // "tell" and "ask" with no recipient stay on the older path.
            // "text my boss saying hi" with no recipient that parses: the body is framed, so no command in it runs.
            if (MESSAGE_PAYLOAD_HEAD_RE.containsMatchIn(text)) return MessageFrame.Unframed
            if (verb != "text" && verb != "sms" && verb != "message") return null
            if (words.size < 2 || PHONE_LEAD_RE.containsMatchIn(rest)) return null
            // "text my boss" and "text mum" name a recipient with no body: the older path asks for the message.
            if (first.lowercase() in setOf("my", "the") && RECIPIENT_WORD_RE.matches(words[1])) return null
            return MessageFrame.Unframed
        }
        // A message head with a body keyword that no rule drafted: the body is framed, so no command in it runs.
        if (MESSAGE_PAYLOAD_HEAD_RE.containsMatchIn(text)) return MessageFrame.Unframed
        return null
    }

    /**
     * True for a message request that only the model can read (#2806): "text me when it's done", "email me the notes", "text saying I'm
     * outside to Hana". Beside a command ("set a timer for 5 minutes and text me when it's done") the command still runs.
     */
    fun isMessageForModel(clause: String): Boolean {
        val text = RouterLeads.strip(normalisedApostrophes(clause)).text.trimEnd('.', '!', '?').trim()
        return TEXT_ME_WHEN_RE.matches(text) || EMAIL_ME_OTHER_RE.containsMatchIn(text) || sayingFrame(text) == MessageFrame.Unframed
    }

    /** "email me the notes" is no email to "me the notes". "email me the weather" still gives the weather. */
    fun isContactMeOther(intent: QuickIntentRouter.MatchedIntent?): Boolean =
        intent?.intentName == "send_email" && ME_OTHER_CONTACT_RE.containsMatchIn(intent.params["contact"].orEmpty())

    // ── Frames 10a and 10b: notes and list adds (ADR 0023, #2637) ───────────────────────────────────────────────

    /**
     * Frame 10a: "write down X", "save / make / take a note (to / that / about) X", "note to self X", and "note[,:] X" or
     * "make / take / save a note: X" with a comma or colon (#2746). Group 1 is X. A bare "note" with a space ("note buy
     * milk") is not a head here: it stays on the older path.
     */
    private val NOTE_HEAD_RE = Regex(
        """^(?:write\s+down\s+|note\s+to\s+self(?:\s+(?:that|to))?(?:\s*[,:]\s*|\s+)|""" +
            """(?:save|make|take)\s+(?:a|an)\s+note(?:\s+(?:to|that|about))?(?:\s*[,:]\s*|\s+)|note\s*[,:]\s*)(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** A placeholder note ("write down anything"): no content to save, so the older path asks what to write. */
    private val NOTE_PLACEHOLDER_RE = Regex(
        """^(?:something|anything|everything|stuff|things?|it|this|that|one)\b[.!?\s]*$""",
        RegexOption.IGNORE_CASE,
    )

    /** Frame 10a: the note text X, verbatim, or null when [clause] is not a note head. X's command never runs. */
    fun noteContent(clause: String): String? {
        val raw = NOTE_HEAD_RE.matchEntire(normalisedApostrophes(clause).trimEnd('.', '!', '?'))?.groupValues?.get(1)?.trim()
            ?: return null
        // Note content is dictation and keeps its words, sign-offs and politeness included (#2652 round 2). "note thank you" is "thank you".
        val content = raw.trim().ifEmpty { raw }
        return content.takeIf { it.isNotEmpty() && !NOTE_PLACEHOLDER_RE.matches(it) }
    }

    /** Frame 10b: "add / put X to / on <list>". Group 1 is X, group 2 the list name (one or two words and "list"). */
    private val ADD_TO_LIST_RE = Regex(
        """^(?:add|put)\s+(\S.*?)\s+(?:to|on)\s+(?:(?:my|the|our)\s+)?""" +
            """((?:(?!(?:my|the|our|a|an|this|that|these|those|your|some)\s)[\w'’-]+\s+){1,2}list)\s*[.!?]*$""",
        RegexOption.IGNORE_CASE,
    )

    /** Frame 10b with no list name: "put cancel the alarm on my list". Group 1 is the item. */
    private val ADD_TO_BARE_LIST_RE = Regex(
        """^(?:add|put)\s+(\S.*?)\s+(?:to|on)\s+(?:my|the|our)\s+list\s*[.!?]*$""",
        RegexOption.IGNORE_CASE,
    )

    /** An item that starts with a command head ("cancel the alarm", "stop the timer"): frame 10b keeps it verbatim. */
    private val ITEM_COMMAND_HEAD_RE = Regex("""^(?:$COMMAND_HEAD)\b""", RegexOption.IGNORE_CASE)

    /** True when [item] starts with a command verb, so a list add with it is the frame 10b case (the command never runs). */
    fun startsWithCommandHead(item: String): Boolean = ITEM_COMMAND_HEAD_RE.containsMatchIn(item.trim())

    /** Frame 10b: the item and the list of a closed "add X to <list>" shape, or null when [clause] is not one. */
    class ListAdd(val item: String, val list: String)

    fun listAdd(clause: String): ListAdd? {
        val match = ADD_TO_LIST_RE.matchEntire(normalisedApostrophes(clause)) ?: return null
        return ListAdd(item = match.groupValues[1].trim(), list = match.groupValues[2].trim())
    }

    /** Frame 10b with "my list" or "the list" and no name: the item, or null when [clause] is not that shape. */
    fun listAddBareItem(clause: String): String? =
        ADD_TO_BARE_LIST_RE.matchEntire(normalisedApostrophes(clause))?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

    // ── Frame 11: conditional (ADR 0023, #2637) ─────────────────────────────────────────────────────────────────

    /** Words that cannot open a condition ("when is my next alarm", "once a day"): a question, an auxiliary, a quantifier, a negation. */
    private val CONDITION_NOT_SUBJECT_RE = Regex(
        """^(?:is|are|was|were|do|does|did|can|could|will|would|should|has|have|what|which|who|where|how|why|a|an|just|also|""" +
            """now|still|only|even|all|any|every|not|never|don['’]t|doesn['’]t|isn['’]t|aren['’]t|wasn['’]t)$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Politeness, not a condition: "if you can", "if you don't mind", "when you're ready", "once you get a sec", "if you'd
     * like". These stay with the older path, as on main, so the command still runs.
     */
    private val POLITE_CONDITION_RE = Regex(
        """^(?:you|we|i)(?:\s+|['’](?:re|ve|d)\s+)(?:can\b|could\b|don['’]t\s+mind\b|do\s+not\s+mind\b|want\b|like\b|""" +
            """get\s+a\s+(?:sec|second|minute|moment|bit|chance)\b|have\s+(?:a\s+(?:sec|second|minute|moment|bit)|time)\b|""" +
            """are\s+(?:ready|free|around|available)\b|ready\b|free\b|around\b|would\b|please\b|(?:are\s+)?able\b|done\b)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Politeness as the whole condition: "if possible …", "if that's ok …", "if it's not too much trouble …". Anchored, so a
     * real condition that contains such a word ("if mum says that's ok") is still a condition. The politeness words that
     * follow a condition ("if Sarah calls please …") are taken by the head and tail regexes, not here.
     */
    private val POLITE_WHOLE_RE = Regex(
        """^(?:possible|it['’]s\s+possible|that['’]s\s+(?:ok|okay|alright|fine)|it['’]s\s+not\s+too\s+much\s+trouble|""" +
            """not\s+too\s+much\s+trouble)$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * True when [condition] has a subject of its own: any word followed by another, except a question word, an auxiliary, a
     * time noun or a politeness phrase. "liam rings", "no one's home" and "you get home" are conditions. A false positive costs
     * a model turn; a false negative would run the action.
     */
    fun isConditionSubject(condition: String): Boolean {
        val trimmed = condition.trim()
        if (POLITE_CONDITION_RE.containsMatchIn(trimmed) || POLITE_WHOLE_RE.matches(trimmed)) return false
        val words = trimmed.split(Regex("\\s+")).map { cleanWord(it) }.filter { it.isNotEmpty() }
        if (words.size < 2) return false
        val first = words[0]
        if (TIME_NOUN_RE.matches(first) || CONDITION_NOT_SUBJECT_RE.matches(first)) return false
        return true
    }

    /** Frame 11, head first: "if / when / once / as soon as / after C(,) (then) X", X starts with a command head. */
    private val CONDITIONAL_HEAD_RE = Regex(
        """^(?:if|when|once|as\s+soon\s+as|after)\s+(\S.*?)(?:,\s*|\s+)(?:then,?\s+)?(?:(?:please|could\s+you|can\s+you|would\s+you)\s+)*""" +
            """((?:$COMMAND_HEAD)\b.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * #3378: a condition inside a reason after a complete alarm or reminder request belongs to the reason, not the command
     * ("set an alarm for 6 am my boss will be annoyed if I'm late", "remind me at 5 to call the bank they close early if it's quiet").
     */
    private val REASON_BEFORE_IF_RE = Regex(
        """^(?:(?:set|create|make)\s+(?:an?\s+)?alarm\s+(?:for|at)\s+\d{1,2}(?::\d{2})?(?:\s*[ap]\.?m\.?)?|""" +
            """remind\s+me\s+(?:at|by)\s+\d{1,2}(?::\d{2})?(?:\s*[ap]\.?m\.?)?\s+to\s+(?:call|text|ring|email|message|buy|get|pick\s+up|take|visit|pay|cancel)\s+(?:\S+\s+){0,3}\S+)""" +
            """(?:\.\s+|\s+)(?:(?:my|our|his|her|their|the)\s+\S+\s+(?:will|would|might|may|is|are|was|were|gets?|closes?|opens?)|""" +
            """(?:they|he|she|we|i)(?:['’](?:m|s|re|ve|ll|d)|\s+(?:close|closes|open|opens|leave|leaves|get|gets|will|would|might|am|is|are|was|were)))\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Frame 11, tail: "X if C", X starts with a command head. "when" and "once" are not read here: "turn on DND when you can"
     * is an idiom for "as soon as", not a condition (the frame-4 and DND rows pin it).
     */
    private val CONDITIONAL_TAIL_RE = Regex(
        """^((?:$COMMAND_HEAD)\b.*?)\s+if\s+(\S.*?)(?:\s+please)*$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * "text me when the timer ends", "email me once it's done" (#2806): the words after "me" say when, they are not the message. "text me
     * if …" is read by [CONDITIONAL_TAIL_RE]. "message me when …" drafts nothing on the older path, so it stays there.
     */
    private val TEXT_ME_WHEN_RE = Regex(
        """^((?:text|sms|email)\s+(?:me|myself|us))\s+(?:when|once|as\s+soon\s+as)\s+(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** A frame 11 conditional: the condition C and the action X, kept apart. X is never run. */
    class Conditional(val condition: String, val action: String)

    /** The frame 11 conditional of [clause], or null when it is not one ("when is my next alarm", "after lunch", "if you can"). */
    fun conditional(clause: String): Conditional? {
        val text = normalisedApostrophes(clause).trimEnd('.', '!', '?').trim()
        CONDITIONAL_HEAD_RE.matchEntire(text)?.let { match ->
            val condition = match.groupValues[1].trim()
            if (isConditionSubject(condition)) return Conditional(condition, match.groupValues[2].trim())
        }
        CONDITIONAL_TAIL_RE.matchEntire(text)?.let { match ->
            val action = match.groupValues[1].trim()
            val condition = match.groupValues[2].trim()
            if (isConditionSubject(condition) && !REASON_BEFORE_IF_RE.containsMatchIn(action)) {
                return Conditional(condition, action)
            }
        }
        return TEXT_ME_WHEN_RE.matchEntire(text)?.let { Conditional(condition = it.groupValues[2].trim(), action = it.groupValues[1]) }
    }

    private fun normalisedApostrophes(text: String): String = text.replace('’', '\'').replace('‘', '\'').trim()
}
