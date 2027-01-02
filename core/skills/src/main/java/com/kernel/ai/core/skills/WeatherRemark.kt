package com.kernel.ai.core.skills

/**
 * #2938: "The hills were green after the rain" mentions the weather and asks for none, so no weather card is shown (owner decision).
 *
 * A message is a remark only when EVERY part of it says so: a part tells about the weather now or before ([TOLD]), or tells what happened
 * ([HAPPENED]: "and the streams were running fast"). A weather word outside such a phrase, a part that says anything else ("any chance of
 * sun", "and Nelson"), a day without a past tense, or a word that may ask ([MAY_ASK]) makes it a possible request. When in doubt the
 * lookup runs: a card too many is better than a refused request.
 *
 * Regex is Android ICU-safe: no lookbehind and no inline flags, and the words of a repeated group never overlap.
 */
object WeatherRemark {

    private const val MAX_READ = 1_000

    private const val FALLS = """(?:rain|snow|hail|wind|fog|frost|sleet|drizzle|sunshine)"""
    private const val NOUN = """(?:weather|forecast|temperatures?|$FALLS|showers|winds|storms?|gales?|cyclone|thunder|lightning|sun|heat|cold|humidity|clouds|southerly|northerly|nor'?wester)"""
    private const val WORD =
        """(?:rainy|raining|pouring|snowy|snowing|hailing|stormy|windy|breezy|sunny|foggy|frosty|drizzly|drizzling|humid|muggy|cloudy|overcast)"""
    private const val FELT = """(?:hot|cold|warm|wet|dry|chilly|freezing|boiling|fine|\d{1,2}\s?(?:degrees|°))"""
    private const val KIND =
        """(?:(?:all|so|such|much|some|a|the|that|this|of|bit|lot|lots|really|very|pretty|quite|too|absolutely|great|good|nice|lovely|awesome|amazing|perfect|beautiful|gorgeous|stunning|bad|awful|""" +
            """terrible|horrible|shocking|rough|wild|fine|hot|cold|warm|wet|dry|heavy|strong|big|crazy|mixed|rotten|and) ){0,5}"""
    private const val TIME = """(?:days?|nights?|mornings?|afternoons?|evenings?|weeks?|weekends?|winters?|summers?|trip|walk|drive)"""
    private const val PLACE = """(?:(?:in|at|on|over|down|up) (?:[\p{L}'-]+ ){1,3}|here |there |outside )?"""

    /** "Good weather in Nelson" can be two sentences ("that was good, weather in Nelson"), so a place or a time after it keeps the route. */
    private const val NOT_ASKED_FOR = """(?! (?:in|for|at|on|near|forecast|tomorrow|now)\b)"""

    private const val DAY = """(?:mon|tues|wednes|thurs|fri|satur|sun)days?"""

    private val WEATHER = re("""\b(?:weather|forecast|temperatures?|$FALLS|showers|winds|storms?|gales?|cyclone|humidity|southerly|northerly|$WORD|rained|rains|snowed|snows|hailed|drizzled)\b""")

    private val TOLD = re(
        """\b(?:rained|snowed|hailed|drizzled)\b|\bit (?:always |never |often |usually )?(?:rains|snows)\b""" +
            // "after the rain", "scared of the wind", "needed the rain", "in a storm"
            """|\b(?:after|during|before|through|despite|because of|from|with|in|by|of|needed|love|loves|hate|hates|enjoyed|missed) (?:all )?(?:the|that|those|this|a) (?:good |big |heavy |strong |bad |cold |awful )?(?:$FALLS|showers|winds|storms?|gales?|cyclone|southerly|northerly)\b""" +
            // "we had great weather". "They got wet weather in Napier" can be two sentences.
            """|\b(?:i|we|they|you|he|she|it)(?:'ve|'s|'re)? (?:have had|been having|having|are having|had|got(?! (?:wet|cold|hot|warm|dry)\b)) $KIND(?:$WORD|$NOUN)\b""" +
            // "it was so windy", "it's raining", "it's been freezing"
            """|\b(?:(?:it|there|that)(?:'s been|'s)|(?:it|there|that|yesterday|today)(?: was| were| is| has been| looks| looked| feels| felt| got)) $KIND(?:$WORD|$FELT|$FALLS$NOT_ASKED_FOR|storms?\b$NOT_ASKED_FOR|weather$NOT_ASKED_FOR)""" +
            // "the weather in Dunedin was freezing", "the wind blew"
            """|(?:^|[.,;!] ?|\b(?:and|but|because|so|when|then|hope|think) )(?:the|that|our|this) $KIND$NOUN $PLACE(?:was|were|is|has been|got|blew|came|fell|ruined|made|kept|turned|stayed|stopped|woke|knocked|took|looks) \p{L}""" +
            // "the rain stopped just as we got there" needs no more than that, and "what a storm", "lovely weather today" are no questions
            """|\bwhat (?:a |an )?$KIND(?:$NOUN|$WORD $TIME)$NOT_ASKED_FOR""" +
            """|^(?:lovely|great|nice|awful|terrible|horrible|beautiful|gorgeous|crazy|shocking|perfect|amazing) weather(?: (?:today|here|outside|lately|we're having|eh))*[.!]*$""" +
            """|\b(?:on|after|during|such|was|for) (?:a|the|that|one) $KIND$WORD $TIME\b""",
    )

    /** Anything that may ask, correct a place, or is about what comes. It is needed beside the parts, as speech has no comma before a question. */
    private val MAY_ASK = re(
        """\?|\b(?:what(?! (?:a|an|lovely|great|awful|terrible|beautiful|horrible|crazy)\b)|what's|whats|how|how's|hows|which|when's|when will|when does|why|who|any|check|tell|show|give|look up|find|google|let|remind""" +
            """|notify|alert|warn|wonder\w*|know|hope|hoping|please|try|compare|want|wanted|wanna|need|needs|tonight|tomorrow|later|soon|next|will|won't|shall|should|can|could|gonna|going to|planning|jandal|instead""" +
            """|wrong|maybe|perhaps|supposed|meant to|(?:i|you) said|(?:weather|forecast) (?:was|is) in|(?:was|is) (?:for|old)|i meant|i mean|i asked|(?:get|do|say) (?:it|that) again|idea|chance|sure|report|(?:it|there|we|they|i|you|he|she)'ll|(?:'m|'re|am|are) (?:off|going|heading|flying|driving|leaving|thinking)|heading""" +
            """|(?:do|does|did|would) (?:i|we|you|it|they|there|he|she|the|this|that)|(?:is|are|was|were|has) (?:it|there|they|we|you|that|this|the|$DAY)|is (?:today|now|my)|(?:isn't|wasn't|didn't|doesn't|hasn't) it""" +
            """|is (?:\S+ ){0,4}(?:better|worse|the same|needed|right|true|ok|okay)|(?:about|or|and|for) (?:today|now|this))\b|^(?:is|are|was|were|has|did|does) """,
    )

    /** A day or a time that can be still to come. With a past tense in the same part it is over: "it was cold on Saturday". */
    private val COMING = re("""\b(?:$DAY|(?:this|the|on) (?:weekend|week|afternoon|arvo|evening|night)|in the (?:morning|afternoon|evening))\b""")
    private val PAST =
        re("""\b(?:was|were|had|went|got|came|felt|made|took|left|lost|saw|ran|broke|fell|blew|drove|rode|sat|slept|ate|kept|knew|woke|stood|swam|caught|did|been|(?!need|want|speed|ask)\p{L}{2,}ed)\b""")

    /** A part that tells what happened: somebody or something, and then a past tense. */
    private val HAPPENED = re("""^(?:[\p{L}'-]+ ){1,8}?(?:was|were|had|went|got|came|felt|made|took|left|lost|saw|ran|broke|fell|blew|drove|rode|sat|slept|ate|kept|woke|stood|swam|caught|(?!need|want|speed|ask)\p{L}{2,}ed)\b|^(?:lost|had|went|got|stayed)\b""")

    private val NOT_PAST = re("""\b(?:is|are|am|i'm|we're|i'd|we'd|not|more|until|when will)\b""")
    private val DAMAGE = re("""^(?:the|that|a) (?:\S+ )?(?:wind|winds|storm|storms|gale|rain|hail|snow|lightning) (?:blew|knocked|took|brought|broke|ripped|washed|ruined|flooded|cut) (?:the|our|my|a|some|down|out|over|away|off)\b""")
    private val REST_OF_WORD = re("""^[\p{L}'-]+""")
    private val WHERE = re("""(?:^| )(?:at|in|on|over|near|around|down|up) (?:(?:the|my|our|your) )?[\p{L}'-]+(?= |$)(?: (?:road|street|beach|park|coast|valley|north|south|island|house|place|end|city))?""")
    private val WHEN = (
        "here there outside inside again lately today yesterday all whole the day days night nights morning afternoon evening week weeks weekend month year winter summer autumn spring last this " +
            "earlier still now just then ago for ever since and but so too very really pretty quite as well hot cold warm wet dry chilly freezing windy rainy sunny cloudy humid stormy foggy lovely great " +
            "good nice awful terrible horrible beautiful gorgeous bad a bit lot eh though mate home"
        ).split(' ').toSet()

    private val PART_END = re("""[.,;:!\u2026]+ ?| (?:and|but) | so (?=(?:i|i'm|we|it|it's|they|he|she|the|my|our)\b)""")

    /** True when [text] only tells about the weather. */
    fun isRemark(text: String): Boolean {
        if (text.length > MAX_READ) return false
        val said = text.trim().replace('\u2019', '\'').replace(SPACES, " ")
        if (MAY_ASK.containsMatchIn(said)) return false
        val told = TOLD.findAll(said).map { it.range }.toList()
        return told.isNotEmpty() && parts(said, told).all { isTold(said, it, told) } && WEATHER.findAll(said).all { word -> told.any { word.range.first >= it.first && word.range.last <= it.last } }
    }

    /** The parts of [said]. "Cold and wet" inside a phrase that tells is no end of a part. */
    private fun parts(said: String, told: List<IntRange>): List<IntRange> {
        var start = 0
        val ends = PART_END.findAll(said).map { it.range }.filter { end -> told.none { end.first > it.first && end.last < it.last } }.toList()
        return (ends.map { end -> (start until end.first).also { start = end.last + 1 } } + listOf(start until said.length)).filter { !it.isEmpty() && said.substring(it).isNotBlank() }
    }

    private fun isTold(said: String, part: IntRange, told: List<IntRange>): Boolean {
        val text = said.substring(part).trim()
        if (COMING.containsMatchIn(text) && !PAST.containsMatchIn(text)) return false
        val last = told.lastOrNull { it.first <= part.last && it.last >= part.first } ?: return HAPPENED.containsMatchIn(text)
        return last.last >= part.last || isRestTold(said.substring(last.last + 1, part.last + 1).replace(REST_OF_WORD, "")) ||
            (DAMAGE.containsMatchIn(text) && !NOT_PAST.containsMatchIn(text))
    }

    /** What follows the weather in the same part: when and where it was, or what happened then. In "it's raining in Nelson is Blenheim dry" it is neither. */
    private fun isRestTold(rest: String): Boolean {
        if (PAST.containsMatchIn(rest) && !NOT_PAST.containsMatchIn(rest)) return true
        return rest.replace(WHERE, " ").lowercase().split(' ').all { it.isEmpty() || it in WHEN }
    }

    private val SPACES = Regex("""\s+""")

    private fun re(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    internal val PATTERNS: List<Regex> = listOf(WEATHER, TOLD, MAY_ASK, COMING, PAST, HAPPENED, NOT_PAST, DAMAGE, REST_OF_WORD, WHERE, PART_END, SPACES)
}
