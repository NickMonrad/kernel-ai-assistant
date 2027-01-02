package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.slot.ClockChoice
import java.time.LocalDateTime

/**
 * #3421: "I don't need the alarm for 6am", "don't worry about the pasta timer". People say it to cancel, but a misheard sentence could make
 * someone oversleep, so it asks: [INTENT] says which alarm or timer is meant, and only a yes to the question cancels it.
 *
 * It must be the whole message, or stand beside plain statements ("I'm on holiday, I don't need my 6am alarm"). With another request beside
 * it, it is none. Which one is meant is read by [ClockQuestion], as in "do I have an alarm for 6am". ICU-safe: no lookbehind.
 */
internal object ClockRefusal {

    const val INTENT = "ask_to_cancel"
    const val KIND = "kind"
    const val ALARM = "alarm"
    const val TIMER = "timer"

    private const val MAX_CHARS = 160

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private const val DONT = "(?:don't|do not|won't|will not)"
    private const val ADVERB = "(?: (?:really|actually|even|just|probably|(?:think|reckon) (?:i|we)(?:'ll)?))*"
    private const val SETTING = "(?:(?:setting|having) |to (?:set|have) )?"
    private val LEAD = regex("^(?:(?:oh|ok|okay|no|nah|nope|yeah|well|actually|sorry|thanks|no thanks|jandal|i'm good|i'm fine|all good|it's fine|it's ok|it's okay)[ ,.!]+(?:but )?)+")
    private val REFUSES = listOf(
        regex("^(?:(?:i|we)$ADVERB )?$DONT$ADVERB (?:need|want|be needing|be wanting) $SETTING(.+)$"),
        regex("^(?:i|we)(?:'ll)? no longer (?:need|want) $SETTING(.+)$"),
        regex("^(?:don't|do not) (?:worry|bother) (?:about|with) $SETTING(.+)$"),
        regex("^(?:don't|do not) bother (?:setting|having) (.+)$"),
        // "No need to set an alarm" is about a new one.
        regex("^(?:there's )?no need for (.+)$"),
    )
    private val TAIL = regex("(?:[ ,]+(?:any ?more|now|after all|again|though|then|thanks|thank you|cheers|please|at all|jandal|mate))+$")

    /** "My alarm to go off tomorrow" is the alarm of tomorrow. */
    private val GOES_OFF = regex(" (?:to (?:go off|ring|wake me(?: up)?)|going off|ringing)(?= |$)")
    private val THAT_WAS_SET = regex("(alarm|timer) (?:that )?(?:i|you|we)(?:'ve)? set(?= |$)")
    private val THOSE = regex("^(?:(?:any|all)(?: of)? )?(?:my|the|these|those) (?=(?:[^ ]+ ){0,2}(?:alarms|timers)\\b)")
    private val THING = regex("\\b(?:alarms?(?! (?:clock|app|system)s?\\b)|timers?)\\b")

    /** One more, or one that is not the one they have. */
    private val OTHER = regex("^(?:an?|any|my|the|that)? ?(?:another|other|new|more|extra|second|different|better|loud|louder|early|earlier|late|later|long|longer|short|shorter)\\b")
    private val FOR_THING = regex("^(?:an?|the|my|that) timer for (?:the |my )?(?!this\\b|that\\b|it\\b|now\\b|today\\b)(\\p{L}+)$")
    private val PARTS = regex("[,;.!]+ +| (?=(?:because|cause|cos|since|so|as) (?:i|i'm|i've|i'll|we|we're|we've|my|the|it's|there's|don't)\\b)" +
        // Speech has no commas.
        "| (?=(?:i|we) (?:don't|won't|no longer) (?:need|want)\\b|don't (?:worry about|bother with)\\b|(?:it's|i'm|i've|we're|we've|there's|tomorrow's) )")
    private val JOINER = regex("^(?:because|cause|cos|since|so|as|and)(?: |$)")

    fun read(message: String, now: LocalDateTime): MatchedIntent? {
        if (message.length > MAX_CHARS || !THING.containsMatchIn(message)) return null
        val text = ClockChoice.withApostrophes(message.trim()).replace(SPACES, " ").trimEnd('.', '!', ',', ' ')
        ofWhole(text, now)?.let { return it }
        val parts = text.split(PARTS).map { it.replace(JOINER, "").trim() }.filter { it.isNotEmpty() && !ONLY_LEAD.matches(it) }
        val refusals = parts.mapNotNull { ofWhole(it, now) }
        return refusals.singleOrNull()?.takeIf { parts.size in 2..3 && parts.count(RouterClauses::isPlainStatement) == parts.size - 1 }
    }

    private val SPACES = regex("\\s+")
    private val ONLY_LEAD = regex("^(?:oh|ok|okay|no|nah|nope|yeah|well|actually|sorry|thanks|no thanks|jandal|hey jandal|i'm good|i'm fine|all good)$")

    private fun ofWhole(text: String, now: LocalDateTime): MatchedIntent? {
        val plain = RouterLeads.strip(text).text
        // "No need for the alarm" begins with a word that is also an opener.
        val what = listOf(plain, plain.replace(LEAD, "")).firstNotNullOfOrNull { said -> REFUSES.firstNotNullOfOrNull { it.find(said) } }?.groupValues?.get(1)?.replace(TAIL, "")?.trim() ?: return null
        if (OTHER.containsMatchIn(what)) return null
        val item = what.replace(GOES_OFF, "").replace(THAT_WAS_SET, "$1").replace(THOSE, "my ")
        return if (item.contains("alarm", ignoreCase = true)) alarm(item, now) else timer(item, now)
    }

    private fun alarm(item: String, now: LocalDateTime): MatchedIntent? =
        ClockQuestion.read("do i have $item", now)?.takeIf { it.intentName == ClockQuestion.LIST_ALARMS }?.let { asking(ALARM, it.params) }

    private fun timer(item: String, now: LocalDateTime): MatchedIntent? {
        val named = item.replace(FOR_THING, "the $1 timer")
        return sequenceOf("do i have $named running", "do i have $named").firstNotNullOfOrNull { question ->
            ClockQuestion.read(question, now)?.takeIf { it.intentName == ClockQuestion.TIMER_LEFT || it.intentName == ClockQuestion.LIST_TIMERS }
        }?.let { asking(TIMER, it.params) }
    }

    private fun asking(kind: String, params: Map<String, String>) = MatchedIntent(INTENT, params - ClockQuestion.ASK - NAMES.filter { params[it]?.lowercase() in NO_NAME }.toSet() + (KIND to kind), "regex")

    /** "This alarm", "either timer", "the last one": no names. Which one is meant is then asked. */
    private val NAMES = listOf(AlarmChange.LABEL, ClockQuestion.TIMER_NAME)
    private val NO_NAME = setOf("this", "that", "these", "those", "either", "any", "one", "single", "first", "second", "third", "last", "latest", "current", "same")
}
