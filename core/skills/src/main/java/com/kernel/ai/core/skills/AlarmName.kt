package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import java.time.LocalDateTime

/**
 * #3393: what an alarm is called, when it is set ("set an alarm called Gym for 7am", "set a gym alarm for 7am", "set an alarm for work") and
 * when it is cancelled ("cancel my gym alarm"). Moving one reads the name in [AlarmChange].
 *
 * The name is taken out of the request and the rest is routed as it always was, so the name changes nothing about the time. ICU-safe: no
 * lookbehind, and no repeated group with overlapping alternatives.
 */
internal object AlarmName {

    private const val MAX_CHARS = 160
    private const val MAX_NAME_WORDS = 3

    /** Words that say what kind of alarm it is, or what somebody thinks of it. Alone they are no name; before one they can be part of it ("fresh bread"). */
    private val KIND = (
        "another new other extra more second third first next last single one early earlier late later quick short little small simple normal regular " +
            "usual same basic separate different additional spare good nice loud louder quiet soft gentle silent proper real urgent important final " +
            "repeating recurring repeated daily nightly weekly monthly weekday weekdays weekend weekends everyday every each once one-off one-time " +
            "old current active existing ringing snooze snoozed upcoming only scheduled pending latest recent most previous main entire whole remaining wrong beeping " +
            "noisy silly dumb app actual manual custom fresh vibrating bloody damn damned stupid annoying fucking freaking"
        ).split(' ').toSet()

    private val DAY_PARTS = setOf("morning", "afternoon", "evening", "night", "arvo")

    private val TIME_WORDS = DAY_PARTS + (
        "am pm a.m p.m o'clock oclock half past quarter to minute minutes min mins hour hours second seconds noon midday midnight today tonight tomorrow " +
            "monday tuesday wednesday thursday friday saturday sunday mondays tuesdays wednesdays thursdays fridays saturdays sundays week " +
            "one two three four five six seven eight nine ten eleven twelve fifteen twenty thirty forty fifty"
        ).split(' ')

    /** Small words and verbs. They are in no name that "called" does not introduce. */
    private val SMALL_WORDS = (
        "a an the my our your this that these those his her their i me us you it we him them and or but so if when for at on in of off up out with by from " +
            "is are be was no not don't never any some all both few couple now just please then also bit while hey hi hello jandal yes yeah ok okay " +
            "set make create add put schedule need want give start do have get use change move cancel delete turn stop can could will would"
        ).split(' ').toSet()

    /** Other things that are set, and alarms that are no alarm of the app. */
    private val OTHER_THINGS = (
        "alarm alarms clock timer timers reminder reminders holiday holidays break phone volume sound tone smoke fire car house security burglar water door false"
        ).split(' ').toSet()

    private val NAME_WORD = Regex("^[\\p{L}\\d'\u2019&-]+$")
    private val SPACES = Regex("\\s+")
    private val POSSESSIVE = Regex("['\u2019]s$")
    private val WAKE_UP = Regex("^wake[ -]?up$", RegexOption.IGNORE_CASE)
    private val ARTICLE = Regex("^(?:the|an?|my|our) +", RegexOption.IGNORE_CASE)

    private fun plain(word: String): String = word.lowercase().replace('\u2019', '\'').trim('.', ',', '"', '\u201C', '\u201D').replace(POSSESSIVE, "")

    private fun isTime(word: String): Boolean = plain(word) in TIME_WORDS || word.first().isDigit()

    private fun isFiller(word: String): Boolean = isTime(word) || plain(word) in KIND

    fun isWakeUp(name: String): Boolean = WAKE_UP.matches(name.trim())

    /** True when [name] can be what an alarm is called, so not "early", "7 am", "tomorrow morning" or "smoke". */
    fun isName(name: String): Boolean {
        val words = name.trim().split(SPACES).filter { it.isNotEmpty() }
        if (isWakeUp(name)) return true
        // "One time alarm", "every day alarm".
        if (name.trim().lowercase() in setOf("time", "day", "every day")) return false
        return words.size in 1..MAX_NAME_WORDS && !isFiller(words.last()) &&
            words.all { NAME_WORD.matches(it) && plain(it) !in SMALL_WORDS && plain(it) !in OTHER_THINGS && (!isTime(it) || plain(it) in DAY_PARTS) }
    }

    /** [name] without its ordinary words: "work" for "usual work", "bread" for "fresh bread". */
    fun withoutKind(name: String): String = name.split(SPACES).filterNot { plain(it) in KIND }.joinToString(" ")

    /** The name at the end of [words], after a time and words such as "another" and "new". Null when there is none. */
    private fun nameIn(words: List<String>): String? =
        (0 until words.size).firstNotNullOfOrNull { skipped ->
            words.drop(skipped).joinToString(" ").takeIf { words.take(skipped).all(::isFiller) && plain(words[skipped]) !in AlarmChange.ANOTHER && isName(it) }
        }

    // ---- Setting ----------------------------------------------------------------------------------------------------

    private const val SET = "(?:set|make|create|add|schedule|put|need|want|give|start)"

    /** "Set a gym alarm". Groups: up to the article, the article, the words before "alarm". */
    private val BEFORE_ALARM = Regex(
        "\\b($SET(?: (?:me|us|up|on))?) (?:(an?|another|my|the|our) )?((?:[^ ,;!?]+ ){1,5}?)alarm\\b(?! clock)",
        RegexOption.IGNORE_CASE,
    )

    /** "Gym alarm for 7am". The same groups, without a verb. */
    private val STARTS_WITH_IT = Regex("^()(?:(an?|another|my|the|our) )?((?:[^ ,;!?]+ ){1,3}?)alarm\\b(?! clock)", RegexOption.IGNORE_CASE)

    private const val HOUR = "(?:half|quarter|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\\b"

    /** What ends a name. An hour in words only after "for" or "at", or before "am": "called day one" has none. */
    private const val TIME_AHEAD = "(?:(?:(?:for|at|on|from) )?(?:\\d|(?:noon|midday|midnight|today|tonight|tomorrow|every|each|(?:this |next )?(?:mon|tues|wednes|thurs|fri|satur|sun)day|" +
        "(?:the |this )?(?:morning|afternoon|evening))\\b)|on (?:weekdays|weekends|(?:mon|tues|wednes|thurs|fri|satur|sun)days)\\b|(?:for|at) $HOUR|$HOUR [ap]\\.?m\\b)"

    /** "An alarm called Gym". Groups: what stays, the name. It ends before a time, a day or the next sentence. */
    private val CALLED = Regex(
        "^(.*\\balarm\\b.*?),? (?:and )?(?:called|named|labelled|labeled|titled) ((?:[^ ,.;!?]+ ){0,4}?[^ ,.;!?]+)(?= $TIME_AHEAD| please\\b|[,.;!?]|$)",
        RegexOption.IGNORE_CASE,
    )

    /** "Set an alarm for work", with no time. The group is the name. */
    private val FOR_WHAT = Regex("\\b$SET (?:me )?(?:an?|another|my) alarm for ([^,.;!?]+)[.! ]*$", RegexOption.IGNORE_CASE)

    /** "For 20 minutes" is no clock time. */
    private val A_LENGTH = Regex("\\b(?:minutes?|mins?|hours?|seconds?|secs?)\\b", RegexOption.IGNORE_CASE)

    /** "A 6am alarm for tomorrow" is "an alarm for 6am tomorrow", which the patterns read. */
    private val TIME_BEFORE_ALARM = Regex("\\ban? (\\d{1,2}(?:[:.]\\d{2})?(?: ?[ap]\\.?m\\b\\.?)?) alarm\\b(?: for(?= (?:today|tonight|tomorrow|(?:mon|tues|wednes|thurs|fri|satur|sun)day)\\b))?", RegexOption.IGNORE_CASE)

    private const val CLOCK = "(?:\\d{1,2}(?:[:.]\\d{2})?(?: ?[ap]\\.?m)?\\b|(?:for|at) $HOUR|$HOUR [ap]\\.?m\\b|(?:noon|midday|midnight)\\b)"

    /** "… for 7am and an alarm called work for 8am", "… for 7am and one called work", "… for 7am and 8am". One route sets one alarm. */
    private val TWO_ALARMS = Regex("\\balarm\\b.*\\band\\b.*\\b(?:alarm|one (?:called|named|for|at))\\b|\\b$CLOCK.*\\band\\b.*\\b$CLOCK", RegexOption.IGNORE_CASE)

    /** [rest] is the request without the name. [isPlain] when it asks for an alarm also where the router knew none. */
    private class Named(val name: String, val rest: String, val isPlain: Boolean)

    private fun named(text: String): Named? {
        CALLED.find(text)?.let { match ->
            val name = RouterLeads.stripSlotBoundarySignOffs(match.groupValues[2].trim('"', '\u201C', '\u201D')).replace(ARTICLE, "")
            if (plain(name.substringBefore(' ')) in SMALL_WORDS) return null
            return Named(name, match.groupValues[1] + text.substring(match.range.last + 1), isPlain = true)
        }
        val match = BEFORE_ALARM.find(text) ?: STARTS_WITH_IT.find(text) ?: return null
        val (start, article, before) = match.destructured
        val words = before.trim().split(' ')
        val name = nameIn(words) ?: return null
        // "A daily work alarm" still says that it repeats.
        val nameWords = name.split(' ').size
        val kept = (words.dropLast(nameWords) + words.takeLast(nameWords).filter { plain(it) in KIND }).joinToString("") { "$it " }
        val newArticle = if (kept.isEmpty() && (article.isEmpty() || article.equals("a", ignoreCase = true))) "an" else article
        val rest = listOf(start, newArticle, "${kept}alarm").filter { it.isNotEmpty() }.joinToString(" ")
        return Named(name, text.replaceRange(match.range, rest), isPlain = start.isNotEmpty() && article.isNotEmpty() && !article.equals("the", ignoreCase = true))
    }

    /**
     * [input] routed with the name of the alarm that it sets, in the words it was said in. [route] is the route without it. What sets no
     * alarm keeps its own route, and a word such as "early" is no name.
     */
    fun route(input: String, route: (String) -> RouteResult): RouteResult {
        val plain = route(input)
        if (input.length > MAX_CHARS || !input.contains("alarm", ignoreCase = true)) return plain
        val text = input.trim().replace(SPACES, " ")
        val set = alarmOf(plain)
        named(text)?.takeIf { set != null || (it.isPlain && !A_LENGTH.containsMatchIn(it.rest)) }?.let { named ->
            // The second alarm would be lost without a word.
            if (TWO_ALARMS.containsMatchIn(text)) return RouteResult.FallThrough(input = input.trim())
            // The route knew this name already: only its capitals are kept. "Called gym on weekdays" hid the repeat from it.
            val hidRepeat = set != null && RepeatWords.PARAM !in set.params && RepeatWords.isSaid(named.rest)
            if (!hidRepeat && named.name.equals(set?.params?.get("label"), ignoreCase = true) && named.name.split(' ').none(::isTime)) return withLabel(plain, named.name)
            val routed = route(named.rest.replace(TIME_BEFORE_ALARM, "an alarm for $1"))
            if (alarmOf(routed) != null) return withLabel(routed, named.name)
        }
        if (set == null) return plain
        val label = set.params["label"]
        if (label != null) return if (isAllFiller(label)) withLabel(plain, null) else plain
        if (plain !is RouteResult.NeedsSlot || plain.missingSlot.name != "time") return plain
        val name = FOR_WHAT.find(text)?.groupValues?.get(1)?.removeSuffix(" please")?.trim()?.replace(ARTICLE, "")
        return if (name != null && isName(name) && name == withoutKind(name)) withLabel(plain, name) else plain
    }

    private fun isAllFiller(label: String): Boolean = label.split(SPACES).all { it.isEmpty() || isFiller(it) || plain(it) in SMALL_WORDS }

    private fun alarmOf(result: RouteResult): MatchedIntent? =
        ((result as? RouteResult.RegexMatch)?.intent ?: (result as? RouteResult.NeedsSlot)?.intent)?.takeIf { it.intentName == "set_alarm" }

    private fun withLabel(result: RouteResult, name: String?): RouteResult {
        fun MatchedIntent.labelled() = copy(params = if (name == null) params - "label" else params + ("label" to name))
        return when (result) {
            is RouteResult.RegexMatch -> result.copy(intent = result.intent.labelled())
            is RouteResult.NeedsSlot -> result.copy(intent = result.intent.labelled())
            else -> result
        }
    }

    // ---- Cancelling -------------------------------------------------------------------------------------------------

    private const val CANCEL = "(?:cancel|delete|remove|dismiss|clear|stop|disable|scrap|get rid of|turn off|switch off)"

    /** Groups: article, the words before "alarm", what it is called, when or what it is for. */
    private val CANCEL_ONE = Regex(
        "^$CANCEL (?:(my|the|our|that) )?((?:[^ ]+ ){0,5}?)alarm(?: (?:that(?:['\u2019]s| is) )?(?:(?:called|named|labelled|labeled) (.+)|(?:set )?(?:for|at) (.+)))?$",
        RegexOption.IGNORE_CASE,
    )
    private val TURN_IT_OFF = Regex("^(?:turn|switch) ((?:[^ ]+ ){1,7}?alarm) off$", RegexOption.IGNORE_CASE)
    private val TWELVE = Regex("\\b(?:noon|midday|midnight)\\b", RegexOption.IGNORE_CASE)

    /**
     * The alarm that [clause] cancels by its name, or by "noon", "midday" or "midnight": the parameters of cancel_alarm. Null for every
     * other cancel, which keeps its route, and for a day, which cancel_alarm does not know.
     */
    fun ofCancel(clause: String, now: LocalDateTime): Map<String, String>? {
        if (clause.length > MAX_CHARS || !clause.contains("alarm", ignoreCase = true)) return null
        // "I need to cancel my alarm" stays with the model, as without a name.
        if (RouterFrames.needToPayload(RouterLeads.strip(clause).text.trim()) != null) return null
        val said = AlarmChange.words(clause).replace(TURN_IT_OFF, "turn off $1")
        val (article, described, called, whatFor) = CANCEL_ONE.find(said)?.destructured ?: return null
        val which = AlarmChange.alarmOf(article, described, now) ?: return null
        val more = when {
            called.isNotEmpty() -> mapOf(AlarmChange.LABEL to called.trim('"', '\u201C', '\u201D').replace(ARTICLE, ""))
            whatFor.isNotEmpty() -> AlarmChange.oldTimeOf(whatFor, now)
                ?: whatFor.replace(ARTICLE, "").takeIf(::isName)?.let { mapOf(AlarmChange.LABEL to it) } ?: return null
            else -> emptyMap()
        }
        val alarm = which + more
        val label = alarm[AlarmChange.LABEL]
        if (label == null && !TWELVE.containsMatchIn(said)) return null
        if (label != null && called.isEmpty() && !isName(label)) return null
        if (alarm.keys.any { it !in CANCELLED_BY }) return null
        return buildMap {
            label?.let { put("label", it) }
            alarm[AlarmChange.OLD_TIME]?.let { put("time", it.padStart("00:00".length, '0')) }
            alarm[AlarmChange.OLD_TIME_AMBIGUOUS]?.let { put("time_ambiguous", it) }
        }
    }

    /** Groups: the words before "alarm", what comes after it. */
    private val CANCEL_IN_TEXT = Regex("\\b$CANCEL (?:(?:my|the|our|that) )?((?:[^ ,.;!?]+ ){1,5}?)alarms?\\b(.*)$", RegexOption.IGNORE_CASE)
    private val OTHER_TO_CANCEL = Regex("\\b(?:alarms?|timers?|reminders?)\\b", RegexOption.IGNORE_CASE)

    /**
     * [routed], unless it cancels the next alarm although [input] names one: "I'm sick cancel my work alarm" cancels that one, and "cancel my
     * gym alarm and my work alarm" goes to the model, because cancel_alarm takes one name.
     */
    fun notTheNextOne(input: String, routed: RouteResult, now: LocalDateTime): RouteResult {
        val cancel = (routed as? RouteResult.RegexMatch)?.intent?.takeIf { it.intentName == "cancel_alarm" && it.params.isEmpty() } ?: return routed
        if (input.length > MAX_CHARS) return routed
        val match = CANCEL_IN_TEXT.find(input.trim().replace(SPACES, " ")) ?: return routed
        val (before, after) = match.destructured
        val words = before.trim().split(' ')
        val name = nameIn(words)
        val isSeveral = words.any { it.equals("and", ignoreCase = true) } && nameIn(words.takeLastWhile { !it.equals("and", ignoreCase = true) }) != null
        if (name == null && !isSeveral) return routed
        if (isSeveral || OTHER_TO_CANCEL.containsMatchIn(after)) return RouteResult.FallThrough(input = input.trim())
        val params = ofCancel("cancel my ${before}alarm", now)
            // A day is unknown to cancel_alarm: "my monday work alarm".
            ?: name?.takeIf { words.dropLast(it.split(' ').size).none(::isTime) }?.let { mapOf("label" to it) }
            ?: return RouteResult.FallThrough(input = input.trim())
        return RouteResult.RegexMatch(cancel.copy(params = params))
    }

    private val CANCELLED_BY = setOf(AlarmChange.LABEL, AlarmChange.OLD_TIME, AlarmChange.OLD_TIME_AMBIGUOUS)
}
