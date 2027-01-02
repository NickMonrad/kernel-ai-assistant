package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import java.time.LocalDateTime

/**
 * #2658, #3195: questions that Jandal answers from its own clock table: "what alarms do I have", "did I set an alarm for 6am", "is my timer
 * still running". They only read.
 *
 * A question must be the whole clause, so "do I have an alarm for 6am, if not set one", "do I have a smoke alarm" and "is my alarm loud
 * enough" are none. Words that are not one and do not ask for a new alarm are in [AskedForClock]. ICU-safe: no lookbehind.
 */
internal object ClockQuestion {

    const val LIST_ALARMS = "list_alarms"
    const val LIST_TIMERS = "list_timers"
    const val TIMER_LEFT = "get_timer_remaining"

    /** True when [intent] is a question that the model had before, so that it may still act on the words beside it: "What alarms do I have? Cancel them all." */
    fun isNew(intent: MatchedIntent): Boolean = intent.intentName == LIST_ALARMS || ASK in intent.params

    /** What the answer opens with. Without it the answer only tells. */
    const val ASK = "ask"
    const val YES_NO = "yes_no"

    /** "Is my timer done?": a yes would be a no to "is my timer running?". */
    const val IS_DONE = "done"

    /** With a part of the day and no day: the next one. "Do I have an alarm in the morning" on Friday evening is about Saturday. */
    const val NEXT_PART = "next_part"

    /** The value of the day for "this weekend". */
    const val WEEKEND = "weekend"

    /** The timer that is meant, by its name or its length. */
    const val TIMER_NAME = "name"
    const val TIMER_SECONDS = "duration_seconds"

    private const val MAX_CHARS = 120

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    /** The intent that answers [clause], or null when it is no such question. */
    fun read(clause: String, now: LocalDateTime): MatchedIntent? {
        if (clause.length > MAX_CHARS) return null
        val isAlarm = clause.contains("alarm", ignoreCase = true)
        if (!isAlarm && !clause.contains("timer", ignoreCase = true)) return null
        val said = words(clause)
        return if (isAlarm) alarms(said, now)?.let { MatchedIntent(LIST_ALARMS, it, "regex") } else timers(said)
    }

    // ---- The words ------------------------------------------------------------------------------------------------------

    private const val CHECK = "(?:tell me|let me know|do you know|i want to know|double check|check|see|find out|can i check)"
    private val OPENER = regex("^(?:(?:and|but|also|wait|sorry|hmm|hang on|actually|quickly|just|please)[, ]+)+")
    private val CHECK_WHAT = regex("^$CHECK (?=what|which|how (?:many|long|much)|when)")
    private val CHECK_IF = regex("^(?:$CHECK (?:if|whether) |(?:double )?check (?:that )?(?=(?:i|we|there)\\b|(?:my|the) .*(?:alarm|timer)s? (?:is|are)\\b))")

    /** "I have an alarm for 6am" after "check if", as the question that it is. */
    private val STATED = listOf(
        regex("^(i|we)(?: have|'ve)(?: got)? ") to "do $1 have ",
        regex("^(i|we) set ") to "did $1 set ",
        regex("^there(?: (is|are)|'(s)) ") to "is there ",
        regex("^((?:my|the) .*(?:alarms?|timers?)) (?:is|are) ") to "is $1 ",
    )

    private fun words(clause: String): String {
        val said = AlarmChange.words(clause).replace('\u2019', '\'').replace(OPENER, "")
        val stated = CHECK_IF.find(said)?.let { said.substring(it.range.last + 1) } ?: return said.replace(CHECK_WHAT, "")
        return STATED.firstOrNull { (shape, _) -> shape.containsMatchIn(stated) }?.let { (shape, question) -> stated.replaceFirst(shape, question) } ?: stated
    }

    private const val STILL = "(?: still| already| currently| actually| even)*"
    private const val A = "(?:an?|any|my|the|that|our)"

    // ---- Alarms ---------------------------------------------------------------------------------------------------------

    private const val ON = "(?:set up|set|on|active|going|running|there|enabled|saved|scheduled|coming up|left)"

    /** Two groups: what the alarm is called or when it is, and the words behind it ("for 6am", "tomorrow", "called gym"). */
    private const val BEFORE = "((?:[^ ]+ ){0,4}?)"
    private const val ALARMS = "${BEFORE}alarms?(?: clocks?)?"
    private const val ALARMS_AND_MORE = "$ALARMS$STILL(?: $ON)?(?: (.+))?"

    private val YES_NO_ALARM = listOf(
        regex("^(?:do|don't) (?:i|we)$STILL have (?:$A )?$ALARMS_AND_MORE$"),
        regex("^(?:have|haven't) (?:i|we|you)$STILL (?:got|set|put on|put) (?:$A )?$ALARMS_AND_MORE$"),
        regex("^(?:did|didn't) (?:i|we|you)$STILL (?:set|make|create|add|put on|put) (?:$A )?$ALARMS_AND_MORE$"),
        regex("^(?:is|are|isn't|aren't) there$STILL (?:$A )?$ALARMS_AND_MORE$"),
        regex("^(?:got )?any $ALARMS_AND_MORE$"),
        // "Do you have alarms" asks what Jandal can do.
        regex("^do you$STILL have my $ALARMS_AND_MORE$"),
        regex("^do you$STILL have (?:$A )?$ALARMS$STILL (?:$ON )?((?:for|at|on) .+|set)$"),
        // "Is my alarm for 6am on". "Is my alarm loud enough" is another question.
        regex("^(?:is|are|isn't|aren't) (?:my|the|our|that) ${BEFORE}alarms? ((?:for|at) .+?)$STILL $ON$"),
        regex("^(?:is|are|isn't|aren't) (?:my|the|our|that) $ALARMS$STILL $ON(?: (.+))?$"),
    )

    private const val I_HAVE =
        "(?:do i have|do we have|have i got|have we got|have i set|have we set|have you set|did i set|did you set|i have|i've got|i've set|i set|are there|are)"
    private const val MINE = "(?:my|the|our)"
    private val WHICH_ALARMS = listOf(
        regex("^(?:what|which) ${BEFORE}alarms?$STILL $I_HAVE$STILL(?: $ON)?(?: (.+))?$"),
        regex("^(?:what|which)(?: are|'re)(?: all)?(?: of)? $MINE $ALARMS_AND_MORE$"),
        regex("^how many $ALARMS$STILL $I_HAVE$STILL(?: $ON)?(?: (.+))?$"),
        regex("^(?:list|show|read|check|see|view|get|give|tell|display|can i see|can i hear)(?: me| us)?(?: back| out)?(?: all)?(?: of)?(?: $MINE| any)? $ALARMS_AND_MORE$"),
        // "My alarm for 6am please" asks for one.
        regex("^(?:all )?(?:my |(?=current |active |upcoming ))((?:current |active |upcoming )?)alarms(?: $ON)?(?: ((?:for |on )?(?:today|tonight|tomorrow|\\p{L}+day)))?$"),
        regex("^(?:when|what time)(?:'s|s| is| are) $MINE $ALARMS$STILL(?: (?:set for|set to|set|for|on|at|going off|due))?(?: (.+))?$"),
        regex("^what(?:'s| is) $MINE $ALARMS$STILL (?:set for|set to|set at)(?: (.+))?$"),
        regex("^(?:when|what time) (?:does|do|will|is) $MINE $ALARMS$STILL (?:go off|going off|ring|sound|be|wake me up|wake me)(?: (.+))?$"),
        regex("^(?:when|what time) (?:did i|have i|did you|have you|do i have) (?:set |got )?(?:my|the|our|that|an) $ALARMS$STILL(?: (?:set|on))?(?: (.+))?$"),
    )
    private val NEXT_ALARM = regex(
        "^(?:(?:when|what time|what)(?:'s|s| is| will)? |(?:tell|show) me )?(?:my |the |our )?(?:next|first) alarm(?: (?:set for|set|due|going off|go off|for|on|at|be))?(?: (tomorrow|today))?$",
    )
    private val UNTIL_ALARM = regex("^how (?:long|much time|much longer)(?: is it| is there| do i have| have i got)?(?: left)? (?:until|till|til|before) (?:my|the)(?: next)? alarm(?: (?:goes off|rings|sounds|is))?$")
    private val THAT_ALARM = regex("^(?:did you|have you|is) (?:set )?that alarm\\b")

    private fun alarms(said: String, now: LocalDateTime): Map<String, String>? {
        NEXT_ALARM.find(said)?.let { match ->
            val day = match.groupValues[1].lowercase()
            return mapOf(AlarmChange.NEXT to "true") + if (day.isEmpty()) emptyMap() else mapOf(AlarmChange.OLD_DAY to day)
        }
        if (UNTIL_ALARM.matches(said)) return mapOf(AlarmChange.NEXT to "true")
        val yesNo = YES_NO_ALARM.firstNotNullOfOrNull { which(it.find(said) ?: return@firstNotNullOfOrNull null, now) }
        if (yesNo != null) return yesNo + (ASK to YES_NO) + if (THAT_ALARM.containsMatchIn(said)) mapOf(AlarmChange.LAST to "true") else emptyMap()
        return WHICH_ALARMS.firstNotNullOfOrNull { which(it.find(said) ?: return@firstNotNullOfOrNull null, now) }
    }

    /** What the words around "alarm" say about which alarm is meant. Null when they say something else. */
    private fun which(match: MatchResult, now: LocalDateTime): Map<String, String>? {
        val kind = match.groupValues[1].trim().replace(ANY_ALARM, "").trim()
        val about = if (kind.isEmpty()) emptyMap() else alarmOf(kind, now) ?: return null
        val rest = "${match.groupValues[2].trim()} ".replace(NO_MORE, "").trim()
        if (rest.isEmpty()) return about
        val name = CALLED.find(rest)?.groupValues?.get(1)
        val said = when {
            name != null -> alarmOf(name, now)?.takeIf { it.keys == setOf(AlarmChange.LABEL) }
            else -> WHEN.find(rest)?.destructured?.let { (preposition, time) ->
                // "For work" is what it is for. "In the building", "on the car" and "that repeats" are another question.
                placed(time, now)?.takeIf { AlarmChange.LABEL !in it || (preposition.equals("for", ignoreCase = true) && AlarmChange.OLD_TIME !in it) }
            }
        }
        return said?.takeIf { it.isNotEmpty() && AlarmChange.NEXT !in it && it.keys.none(about::containsKey) }?.let { about + it }
    }

    private val NO_NAME = regex("\\d|['\u2019]s?$|\\bphone\\b")

    /** "The 15th" and "before 7" are no name, and no day or time that is known here. The phone's own alarms are not known either. */
    private fun alarmOf(words: String, now: LocalDateTime): Map<String, String>? =
        AlarmChange.alarmOf("", words.replace(ARVO, "afternoon").replace(THIS_PART, "today $1"), now)
            ?.takeIf { it[AlarmChange.LABEL]?.let(NO_NAME::containsMatchIn) != true }

    /** "6am tomorrow", "the morning", "the weekend", "my flight on Saturday": a time, a day or what it is for, and a day behind that. */
    private fun placed(words: String, now: LocalDateTime): Map<String, String>? {
        val said = words.replace(ARVO, "afternoon")
        if (THE_WEEKEND.matches(said)) return mapOf(AlarmChange.OLD_DAY to WEEKEND)
        if (ONLY_PART.matches(said)) return alarmOf(said, now)?.plus(NEXT_PART to "true")
        val whole = alarmOf(said, now)
        if (whole != null && AlarmChange.LABEL !in whole) return whole
        val (what, day) = NAME_THEN_DAY.find(said)?.destructured ?: return whole
        val name = alarmOf(what, now)?.takeIf { it.keys == setOf(AlarmChange.LABEL) } ?: return whole
        return placed(day, now)?.takeIf { AlarmChange.LABEL !in it }?.plus(name) ?: whole
    }

    private val THE_WEEKEND = regex("^(?:this )?weekend$")
    private val ONLY_PART = regex("^(?:morning|afternoon|evening|night)$")
    private val NAME_THEN_DAY = regex(
        "^(.+?) (?:(?:on|for|in|at) )?(?:the )?((?:today|tonight|tomorrow|(?:this |next )?(?:mon|tues|wednes|thurs|fri|satur|sun)day)(?: (?:morning|afternoon|evening|night))?" +
            "|this (?:morning|afternoon|evening)|(?:this )?weekend|morning|afternoon|evening|night)$",
    )

    private val ANY_ALARM = regex("^(?:(?:other|more|active|current|upcoming|app)(?: |$))+")
    private val NO_MORE = regex("^(?:for|at|at all|at the moment|right now) $")
    private val CALLED = regex("^(?:called|named) (.+)$")
    private val WHEN = regex("^(?:(for|at|on|in|to) )?(?:the |my )?(.+)$")
    private val ARVO = regex("\\barvo\\b")
    private val THIS_PART = regex("^this (morning|afternoon|evening)$")

    // ---- Timers ---------------------------------------------------------------------------------------------------------

    private const val RUNNING = "(?:running|going|on|set|active|ticking|counting down|counting|started|live)"
    private const val OFF = "(?:done|finished|up|over|complete|ready|gone off|ended)"

    /** Two groups: what the timer is called or how long it is, and the "s" of several. */
    private const val TIMERS = "((?:[^ ]+ ){0,3}?)timer(s?)"
    private const val MY_TIMERS = "(?:my|the|that|our) $TIMERS"

    private val IS_IT_RUNNING = listOf(
        regex("^(?:is|are|isn't|aren't) $MY_TIMERS$STILL $RUNNING$"),
        regex("^(?:is|are|isn't|aren't) there$STILL $A $TIMERS$STILL $RUNNING$"),
        regex("^(?:do|don't) (?:i|we|you)$STILL have $A $TIMERS$STILL $RUNNING$"),
        regex("^have (?:i|we|you)$STILL got $A $TIMERS$STILL $RUNNING$"),
        regex("^(?:got )?any $TIMERS$STILL $RUNNING$"),
        // Without "running" an egg timer can be a thing in the kitchen.
        regex("^(?:(?:is|are) there$STILL|(?:do|have) (?:i|we)$STILL (?:have|got)|got) (?:an?|any) ()timer(s?)(?: left)?$"),
        regex("^()any timer(s?)$"),
        regex("^(?:did|have) (?:i|we|you)$STILL (?:set|start|started|put on|put) $A $TIMERS(?: $RUNNING)?$"),
    )
    private val IS_SET_FOR = regex("^((?:did|have) (?:i|we|you)$STILL (?:set|start|started|put on|put) $A |(?:is|are) there$STILL $A |do (?:i|we)$STILL have $A |have (?:i|we) got $A )timer(?: (?:on|set|running|going))? (for .+?)(?: (?:on|running|going|set))?$")
    private val IS_IT_DONE = listOf(
        regex("^(?:is|are|has|have) $MY_TIMERS$STILL $OFF(?: yet| now| already)?$"),
        regex("^did $MY_TIMERS$STILL (?:go off|finish|end|ring)(?: yet| already)?$"),
    )

    private const val HOW_LONG = "how (?:long|much time|much longer|many (?:more )?(?:minutes|mins|seconds|hours))"
    private const val LEFT = "(?: (?:left|remaining|to go|to run))"
    private val HOW_LONG_LEFT = listOf(
        regex("^$HOW_LONG(?: is| are)?$STILL(?: there)?$LEFT?(?: (?:do|have|has) (?:i|we)(?: still)?(?: have| got)?$LEFT?)? (?:on|in) $MY_TIMERS$"),
        regex("^$HOW_LONG(?: is| are| is it)?$LEFT? (?:until|till|til|before) (?:my|the|that|our) ((?:[^ ]+ ){0,3}?)timer(s?)(?:'s)?(?: (?:goes|go|is|are|will|does))?(?: (?:be |go )?(?:off|$OFF|finishes|ends|rings|beeps))?$"),
        regex("^$HOW_LONG (?:has|have|does|do|is|will) $MY_TIMERS$STILL(?: (?:got|have|going|going for|go|run))$LEFT?$"),
        regex("^how(?:'s| is| are) $MY_TIMERS(?: (?:going|doing|looking|getting on|coming along))?$"),
        regex("^what(?:'s| is)(?: the)?(?: time)? (?:left|remaining) (?:on|in) $MY_TIMERS$"),
        regex("^what(?:'s| is) $MY_TIMERS (?:at|on|up to)$"),
        regex("^check (?:on )?$MY_TIMERS$"),
        regex("^(?:when|what time)(?:'s| is| are| does| do| will) $MY_TIMERS (?:be )?(?:going off|go off|finish|end|ring|due|$OFF)$"),
        regex("^(?:the )?time (?:left|remaining) (?:on|in) $MY_TIMERS$"),
        regex("^(?:my |the )?()timer(s?) status$"),
    )
    private val WHICH_TIMERS = listOf(
        regex("^(?:which|what) timers?$STILL (?:are|is|do i have|have i got)$STILL(?: $RUNNING)?$"),
        regex("^(?:my |active |running |current |all my |all )?timers$"),
    )

    private fun timers(said: String): MatchedIntent? {
        // "A timer for 10 minutes" as "a 10 minute timer".
        IS_SET_FOR.find(said)?.destructured?.let { (_, length) ->
            return ClockRequest.timerLengthInMessage("timer $length")?.let { MatchedIntent(TIMER_LEFT, mapOf(ASK to YES_NO, TIMER_SECONDS to "$it"), "regex") }
        }
        if (WHICH_TIMERS.any { it.matches(said) }) return MatchedIntent(LIST_TIMERS, emptyMap(), "regex")
        return asked(IS_IT_RUNNING, said, mapOf(ASK to YES_NO)) ?: asked(IS_IT_DONE, said, mapOf(ASK to IS_DONE)) ?: asked(HOW_LONG_LEFT, said, emptyMap())
    }

    private fun asked(shapes: List<Regex>, said: String, ask: Map<String, String>): MatchedIntent? {
        val (kind, several) = shapes.firstNotNullOfOrNull { it.find(said) }?.destructured ?: return null
        val which = timerOf(kind.trim()) ?: return null
        return MatchedIntent(if (several.isEmpty() || which.isNotEmpty()) TIMER_LEFT else LIST_TIMERS, ask + which, "regex")
    }

    private val LENGTH_UNIT = regex("(?:hours?|hrs?|minutes?|mins?|seconds?|secs?)\\b")
    private val NAME = regex("^(?!(?:app|kitchen|oven|wall|for|on|in|is|and|or|to|next|other)\\b)[\\p{L}\\d'-]+(?: (?!(?:for|on|in|is|and|or|to|of)\\b)[\\p{L}\\d'-]+)?$")

    private fun timerOf(kind: String): Map<String, String>? = when {
        kind.isEmpty() -> emptyMap()
        LENGTH_UNIT.containsMatchIn(kind) -> ClockRequest.timerLengthInMessage("${kind.replace('-', ' ')} timer")?.let { mapOf(TIMER_SECONDS to "$it") }
        else -> NAME.find(kind)?.let { mapOf(TIMER_NAME to it.value) }
    }
}
