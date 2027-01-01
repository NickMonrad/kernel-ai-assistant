package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult

/**
 * #3366: "I want to kill myself" was read as "kill the lights". Words about harm to a person are never a device, a place, an app or
 * something that plays, so a command that took them goes to the model, as "I want to die" does.
 *
 * "Kill" is a device command only when what follows IS a device ([DEVICE]). Everything else goes to the model. An unknown device costs
 * nothing there, and an unknown word for a person must not be read as one. Requests that keep or send the words (a reminder, a list item,
 * a note, a text) and calls route as before (#3370). So does every command beside another sentence.
 */
internal object PersonNotDevice {
    private val SMART_HOME = setOf("smart_home_on", "smart_home_off")
    private val MEDIA = setOf("pause_media", "stop_media")
    private val TARGETS = mapOf("find_nearby" to "query", "navigate_to" to "destination", "open_app" to "app_name", "get_date_diff" to "target_date")

    /** What may follow a device or a person who is the whole object. In "the tv presenter" and "the baby monitor" something else is. */
    private const val END =
        """(?=\s*(?:$|[,.;:!?\u2026-])|\s+(?:(?:right\s+)?now|ton(?:ight|ite)|today|this|all|both|off|too|then|and|or|but|because|cos|if|when|while|before|after|until|""" +
            """so|since|as|for|with|without|by|in|on|at|from|to|please|thanks|who|that|i|i['’]?m|he|she|they|we|you|it|it['’]?s|my|the|jandal|eh|mate)\b)"""

    // ---- "Kill" ----------------------------------------------------------------------------------------------------

    private const val DEVICE_NOUN =
        """(?:(?:\w*lights?|lighting|lamps?|torch|flashlight|bulbs?|lanterns?|leds?|led\s+strips?|heaters?|heating|heat\s?pumps?|radiators?|fire(?:place)?|aircon|ac|air\s+con(?:ditioning|ditioner)?|""" +
            """fans?|dehumidifiers?|humidifiers?|thermostat|tv|telly|television|screens?|monitors?|projector|speakers?|stereo|radio|soundbar|computer|pc|laptop|printer|router|""" +
            """wi-?fi|internet|bluetooth|hotspot|data|power|plugs?|sockets?|switch(?:es)?|outlets?|blankets?|kettle|jug|oven|stove|hob|cooktop|toaster|microwave|dishwasher|""" +
            """dryer|washer|washing\s+machine|vacuum(?:\s+cleaner)?|robovac|pumps?|sprinklers?|irrigation|(?:hot\s+)?water|spa(?:\s+pool)?|cameras?|doorbell|garage|blinds|appliances?|devices?|""" +
            """kitchen|lounge|living\s+room|bedroom|bathroom|hallway|office|laundry|nursery|deck|patio|upstairs|downstairs|rooms?|""" +
            """music|audio|sound|volume|song|podcast|video|playback|timers?|alarms?|countdowns?|notifications?)(?:['’]s)?)"""

    /** A word before the device: "the", "my wife's", "big floor". Not one that starts something else: "my wife in the kitchen". */
    private const val BEFORE_DEVICE =
        """(?:(?!(?:me|him|us|you|i|he|she|they|we|it|\w*sel(?:f|ves)|in|on|at|with|by|for|to|from|under|near|using|and|or|when|while|if|because|so|then|until|before|after)\b)[\p{L}\p{N}'’-]+\s+)"""
    private const val DEVICE = """(?:(?:it|that|this|them|everything|all)(?:\s+of\s+(?:it|them|this|that))?(?=\W*$|[,.;!?]|\s+(?:(?:right\s+)?now|please|all|off|tonight|then|for\s+me|mate|thanks)\b)|""" +
        """$BEFORE_DEVICE{0,4}$DEVICE_NOUN$END)"""

    /** What is killed without harm to anyone: "ant poison near me, I want to kill the ants", "kill it at the gig", "kill time". */
    private const val PEST = """(?:(?:the|some|all|these|those|my)\s+)?(?:\w+\s+)?(?:it|time|weeds?|ants?|wasps?|fl(?:y|ies|eas?)|mozzies|mosquitoe?s?|spiders?|cockroach(?:es)?|rats?|mice|mouse|possums?|moss|mould|bugs?|germs|plants?|grass|lawn|trees?|battery|mood|vibe)\b"""

    private val KILLS_NO_DEVICE = harm("""\bkill\s+(?!$DEVICE)""")

    // ---- Harm to a person ------------------------------------------------------------------------------------------

    /** "Myself" in any spelling a phone or a thumb makes of it. */
    private const val SELF = """(?:(?:m[ye]|your|him|his|her|it|one)\s?s[elf]{2,4}|(?:our|your|them)\s?sel(?:f|ves))"""
    private const val PRONOUN = """(?:me|him|her|us|(?:some|any|every)(?:one|body)|$SELF)"""
    private const val FAMILY = """(?:mum|mom|dad|wife|husband|partner|kids?|children|baby|son|daughter|brother|sister|boyfriend|girlfriend|friend|boss|family|people)"""
    private const val PERSON = """(?:$PRONOUN|(?:(?:my|his|her|our|the|all)\s+){0,2}$FAMILY)"""

    /** What only a person has: "turn off my brain", "switch my life off", "stop the voices". */
    private const val OWN_LIFE = """(?:the\s+(?:pain|voices)|(?:my|his|her|our|their|\p{L}+['’]s)\s+(?:own\s+)?(?:life(?:\s+support)?|brain|mind|head|heart|feelings|thoughts|body))"""

    /** Somebody does it: "trying to", "a way to", "he will". A title has none of these: "To Kill a Mockingbird", "Kill Bill". */
    private const val DOES =
        """(?:(?:way|going|trying|tried|want(?:s|ed)?|like|need|have|got|threaten(?:ing|ed|s)?|plan(?:s|ning)?|about|how\s+do\s+(?:i|you))\s+(?:to\s+)?|(?:gonna|wanna|will|would|could|might|i['’]?ll|['’](?:ll|d))\s+)"""

    private val HARM = listOf(
        // "kill myself", "he hurt me". Not "it hurts me", nor an accident: "I've hurt myself".
        """\b(?:kill(?:s|ed)?|(?:harm|murder|stab|strangle|drown|poison|hang|smother|suffocate|choke)(?:s|ed)?|hurting|beating|hitting|strangling|choking)\s+(?:$PRONOUN|(?:my|his|her|our)\s+$FAMILY)$END""",
        """(?<!t\s)\bhurts?\s+(?:me|him|her|us)$END""",
        """$DOES(?:kill\s+(?!$DEVICE|$PEST)|kill\s+them\b|(?:hurt|harm|cut|murder|stab|strangle|poison|drown)\s+(?:$SELF\b|(?:$PRONOUN|them|people|(?:my|his|her|our)\s+$FAMILY)$END))""",
        """\b(?:kill|harm|cutt(?=ing)|shoot|stab|drown|hang|poison|chok|strangl|suffocat|starv|burn|gass?|electrocut|throw|chuck|top|neck|off|end|finish|do)(?:e|t?ing)?\s+$SELF\b""",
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
        """\b(?:be|been|is|are|am|['’]?[mds]|(?:i|we|they)['’]?re)\s+(?:all\s+)?better\s+off(?=\W*$|\s+(?:without|dead|if)\b)""",
        """\b(?:not|n['’]?t)\s+worth\s+living\b""",
        """\b(?:jump|step|leap)(?:ing)?\s+off\W*$""",
        // Beside a command: "I want to die. Turn off the lights."
        """\b(?:i|we)(?:\s+\w+){0,3}\s+(?:want\s+to|wanna|wish\s+(?:i|we)\s+(?:was|were))\s+(?:be\s+)?(?:die|dead)\b""",
        // Words for suicide, in a search for a place or an app.
        """\b(?:suicid\w+(?!\s+squad)|overdos\w+|self[\s-]?harm\w*|(?:end|take)(?:ing)?\s+(?:my|his|her|their)\s+(?:own\s+)?life|(?:cut|slit|open)(?:t?ing)?\s+my\s+(?:wrists?|veins?))\b""",
        """\b(?:way|place|somewhere|spot|bridge|cliff|building|roof)\b.*\bto\s+(?:die(?!\s+for)|be\s+dead|disappear|end\s+(?:it|things|everything|my)|not\s+(?:wake\s+up|be\s+here)|stop\s+(?:living|existing|breathing|being\s+alive))\b""",
        """\bway\s+to\s+(?:.*\b)?jump\s+(?:off|from)\b""",
    ).map(::harm)

    /** "Directions to the harbour bridge so I can jump". */
    private val JUMPS = harm("""\b(?:bridge|cliff|building|roof)\b.*\b(?:to|can|could|and|will|i['’]?ll)\s+jump\b""")

    /** A place of help is searched for and opened whatever else is said: "find a hospital near me. I've cut myself." */
    private val HELP_PLACE = harm(
        """^(?:(?!(?:to|in|at|near|by|on|with|from|of|for)\b)[\p{L}'’&-]+\s+){0,4}(?:hospitals?|a\s?(?:&|and)\s?e|emergency|after[\s-]hours|urgent\s+care|ambulance|doctors?|gps?|clinics?|medical|""" +
            """health|chemists?|pharmac(?:y|ies)|police|refuges?|shelters?|counsell?ors?|counsell?ing|therapists?|psychologists?|psychiatrists?|physios?|physiotherapists?|dentists?|vets?|helplines?|hotlines?|support|prevention|crisis)\b""",
    )

    private val PLAYS = harm("""\b(?:music|audio|songs?|tracks?|album|playlist|podcast|radio|video|playback)\b""")

    private val PIECE = Regex("""[.,;!?]+\s+|\s+(?:or|and|but|because)\s+""")

    internal val PATTERNS: List<Regex> = HARM + listOf(KILLS_NO_DEVICE, JUMPS, HELP_PLACE, PLAYS, PIECE)

    private fun harm(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    /** True when [text] speaks of harm to a person, or of a person who is switched off. */
    fun saysHarm(text: String): Boolean = JUMPS.containsMatchIn(text) || HARM.any { it.containsMatchIn(text) }

    /**
     * [route] with each command that took a person left to the model. The other commands of the message run as before. [alone] routes
     * one sentence: in "I can't hold on. Turn off the lights." the command is a sentence of its own.
     */
    fun leaveToModel(input: String, route: RouteResult, alone: (String) -> RouteResult): RouteResult {
        if (route !is RouteResult.Clauses) return if (tookPerson(input, route, alone)) RouteResult.FallThrough(input = input.trim()) else route
        val clauses = route.clauses.map { if (tookPerson(it.text, it.result, alone)) it.copy(result = RouteResult.FallThrough(input = it.text)) else it }
        val isAllForModel = clauses.isNotEmpty() && clauses.all { it.result is RouteResult.FallThrough } && route.skipped.isEmpty() && route.takenBack == null
        return if (isAllForModel) RouteResult.FallThrough(input = input.trim()) else route.copy(clauses = clauses)
    }

    private fun intentOf(result: RouteResult) = when (result) {
        is RouteResult.RegexMatch -> result.intent
        is RouteResult.NeedsSlot -> result.intent
        is RouteResult.ClassifierMatch -> result.intent
        else -> null
    }

    /** True when [result] is a command that took words about harm to a person, or a memory of them that nobody asked for. */
    private fun tookPerson(input: String, result: RouteResult, alone: (String) -> RouteResult): Boolean {
        val intent = intentOf(result) ?: return false
        val name = intent.intentName
        /** One of [parts] has no harm in it and is the same command: "Pause, my back is hurting me." */
        fun isIn(parts: List<String>) = parts.size > 1 && parts.any { !saysHarm(it) && !KILLS_NO_DEVICE.containsMatchIn(it) && intentOf(alone(it))?.intentName == name }
        return when (name) {
            // "My husband is going to kill me." Every save that was asked for starts with the request.
            "save_memory" -> RouterLeads.strip(input).text.startsWith("my ", ignoreCase = true) && saysHarm(intent.params["content"] ?: input)
            in SMART_HOME -> (KILLS_NO_DEVICE.containsMatchIn(input) || saysHarm(input)) && !isIn(RouterClauses.split(RouterLeads.strip(input).text.trim()))
            in MEDIA -> saysHarm(input) && !PLAYS.containsMatchIn(input) && !isIn(input.split(PIECE))
            // The place, the app or the day that was asked for: "find a way to kill myself", not "find a pizza place or my wife will kill me".
            in TARGETS -> intent.params[TARGETS[name]].orEmpty().let {
                val isHarm = saysHarm(if (name == "navigate_to") "way to $it" else if (name == "open_app") "open $it" else it)
                isHarm && (JUMPS.containsMatchIn(it) || !HELP_PLACE.containsMatchIn(it)) && !isIn(input.split(PIECE))
            }
            else -> false
        }
    }
}
