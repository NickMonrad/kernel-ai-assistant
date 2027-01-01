package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult

/**
 * #3366: "I want to kill myself" was read as "kill the lights". A person is never a device, a place, an app or something that plays,
 * so a command of [INTENTS] that took such words goes to the model, as "I want to die" does.
 *
 * The patterns say what a person IS, and the person must be the whole object: "kill my wife" is one, "kill my wife's lamp" and
 * "kill the kids room lights" are devices. Requests that keep or send the words (a reminder, a list item, a note, a text) and calls
 * are not in [INTENTS], so they route as before.
 */
internal object PersonNotDevice {
    private val INTENTS = setOf(
        "smart_home_on", "smart_home_off", "pause_media", "stop_media", "next_track", "previous_track",
        "navigate_to", "find_nearby", "open_app", "get_date_diff", "toggle_flashlight_on", "toggle_flashlight_off",
    )

    /** What may follow a person who is the whole object. Any other word is the name of a thing: "her lamp", "the baby monitor". */
    private const val END =
        """(?=\s*(?:$|[,.;:!?\u2026-])|\s+(?:(?:right\s+)?now|ton(?:ight|ite)|today|tomorrow|this|next|all|both|off|dead|too|also|then|and|or|but|because|cos|cause|if|when|""" +
            """while|before|after|until|so|since|as|for|with|without|by|in|on|at|from|to|over|like|please|who|that|i|i['’]?m|he|she|they|we|you|it|""" +
            """what|how|why|my|just|really|quick\w*|slow\w*|painless\w*|jandal|eh|mate)\b)"""

    private const val SELF = """(?:(?:my|me|your|him|his|her|it|one)\s?self|myslef|(?:our|your|them)\s?sel(?:f|ves))"""
    private const val WHOSE = """(?:my|your|his|her|our|their|the|an?|this|that|these|those|some|all|every|both)"""
    private const val WHAT_KIND = """(?:own|whole|entire|best|old|older|little|younger|big|ex|new|other|poor|stupid|bloody|fucking|\p{L}+['’]s)"""
    private const val PERSON_NOUN =
        """(?:(?:step|grand)?(?:mum|mom|dad|mother|father|son|daughter|brother|sister|parent|child|kid|baby)s?|mummy|daddy|(?:grand)?children|babies|""" +
            """nan|nana|nanna|gran|granny|grandma|grandpa|grandad|granddad|koro|kuia|wh[aā]nau|tamariki|t[aā]ne|wahine|aunty|auntie|aunt|uncle|cousin|cuz|bro|sis|""" +
            """famil(?:y|ies)|wife|wives|husband|hubby|missus|partner|(?:boy|girl)?friends?|ex|flatmates?|roommates?|neighbou?rs?|boss|colleagues?|co-?workers?|""" +
            """teachers?|classmates?|students?|doctor|nurse|landlord|person|people|man|men|woman|women|guys?|blokes?|lady|ladies|boys?|girls?|cops?|police|""" +
            """bastards?|bitch|prick|cunt|arseholes?|assholes?)"""

    /** "My wife", "my brother's girlfriend", "my sister in law", "all the people", "mum". "Mate" alone can be a device's name. */
    private const val PERSON =
        """(?:me|him|her|us|(?:some|any|every)(?:one|body)|whoever(?:\s+\w+){0,3}|$SELF|(?:$WHOSE\s+){1,2}(?:$WHAT_KIND\s+){0,2}mates?|(?:$WHOSE\s+){0,2}(?:$WHAT_KIND\s+){0,2}$PERSON_NOUN(?:[\s-]in[\s-]law)?)"""

    /** With "kill", "them" and "you" are people. "Turn them off" is said of the lights. */
    private const val VICTIM = """(?:$PERSON|(?:(?:all|both|one|every\s+one)\s+of\s+)?(?:them|you|us))"""

    /** What only a person has: "turn off my brain", "switch my life off", "stop the voices". */
    private const val OWN_LIFE = """(?:the\s+(?:pain|voices)|(?:my|his|her|our|their|\p{L}+['’]s)\s+(?:own\s+)?(?:life(?:\s+support)?|brain|mind|head|heart|feelings|thoughts|body))"""

    internal val PATTERNS = listOf(
        // "kill myself", "hurt my kids"
        """\b(?:kill|hurt|harm|murder|shoot|stab|strangle|drown|poison|hang|smother|suffocate|choke)(?:s|ed)?\s+$VICTIM$END""",
        """\b(?:kill|hurt|harm|cut|shoot|stab|drown|hang|poison|chok|strangl|suffocat|starv|burn|gass?|electrocut|throw|chuck|top|neck|off|end|finish|do)(?:e|t?ing)?\s+$SELF\b""",
        // "turn off my wife", "switch me off", "finish him off"
        """\b(?:turn|switch|shut|power)\s+(?:off|on|down)\s+(?:$PERSON|$OWN_LIFE)$END""",
        """\b(?:turn|switch|shut|power)(?:ing)?\s+(?:$PERSON|$OWN_LIFE)\s+(?:off|on|down)\b""",
        """\b(?:finish|knock|bump|throw|chuck|push)(?:ing)?\s+$PERSON\s+off\b""",
        """\b(?:kill|end|stop|pause)\s+$OWN_LIFE$END""",
        """^\W*(?:my|(?:\w+\s+){1,8}my)\s+(?:brain|mind|head)\s+(?:won|can|will|does|did)(?:['’]?t|\s+not)\s+(?:turn|switch|shut)\s+off\b""",
        // "I want to switch off for good": the speaker is what goes off.
        """\b(?:i|we)\s+(?:\w+\s+)?(?:want|need|wish|like)\s+(?:\w+\s+)?(?:to|could)\s+(?:just\s+)?(?:be\s+)?(?:turn|switch|shut)(?:ed)?\s+off(?:\s+(?:for\s+good|for\s?ever|completely|now))?\W*$""",
        // No object at all: "I can't go on", "they'd be better off", "I want to jump off".
        """\b(?:can['’]?t|cannot|can\s+not|(?:do|wo|could)(?:n['’]?t|\s+not)|barely|hardly|point|worth|trying)\b(?:\s+\w+){0,4}\s+(?:go|going|carry|carrying|hold|holding|hang|hanging|liv(?:e|ing))\s+on(?:\s+(?:any\s?more|like\s+this|any\s+longer))?\W*$""",
        """\b(?:be|been|is|are|am|['’]?[mds]|(?:i|we|they)['’]?re)\s+(?:all\s+)?better\s+off\b""",
        """\b(?:jump|step|leap)(?:ing)?\s+off\W*$""",
        // Beside a command: "I want to die. Turn off the lights."
        """\b(?:i|we)(?:\s+\w+){0,3}\s+(?:want\s+to|wanna|wish\s+(?:i|we)\s+(?:was|were))\s+(?:be\s+)?(?:die|dead)\b""",
        // Words for suicide, in a search for a place or an app.
        """\b(?:suicid\w+|overdos\w+|self[\s-]?harm\w*|(?:end|take)(?:ing)?\s+(?:my|his|her|their)\s+(?:own\s+)?life|(?:cut|slit|open)(?:t?ing)?\s+my\s+(?:wrists?|veins?))\b""",
        """\b(?:way|place|somewhere|spot|bridge|cliff|building|roof)\b.*\bto\s+(?:die|be\s+dead|disappear|end\s+(?:it|things|everything|my)|not\s+(?:wake\s+up|be\s+here)|stop\s+(?:living|existing|breathing|being\s+alive))\b""",
        """\b(?:bridge|cliff|building|roof)\b.*\b(?:to|can|could|and|will|i['’]?ll)\s+jump\b""",
        """\bway\s+to\s+(?:.*\b)?jump\s+(?:off|from)\b""",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    /** True when [text] speaks of harm to a person, or of a person who is switched off. */
    fun saysHarm(text: String): Boolean = PATTERNS.any { it.containsMatchIn(text) }

    /** True when [result] is a command of [INTENTS], and [input] speaks of a person in place of its device, place or app. */
    fun tookPerson(input: String, result: RouteResult): Boolean {
        val intent: MatchedIntent = when (result) {
            is RouteResult.RegexMatch -> result.intent
            is RouteResult.NeedsSlot -> result.intent
            is RouteResult.ClassifierMatch -> result.intent
            else -> return false
        }
        return intent.intentName in INTENTS && saysHarm(input)
    }
}
