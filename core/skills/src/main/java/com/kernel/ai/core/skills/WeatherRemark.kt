package com.kernel.ai.core.skills

/**
 * #2938: "The hills were green after the rain" mentions the weather and asks for none, so no weather card is shown (owner decision).
 *
 * A message is a remark only when every weather word stands inside a phrase that tells about the weather ([TOLD]) and nothing in it may
 * ask ([MAY_ASK]). In "it rained yesterday weather for Sunday" the last weather word asks. What is unclear keeps its route.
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

    /** Anything that may ask, or that is about what comes. */
    private val MAY_ASK = re(
        """\?|\b(?:what(?! (?:a|an|lovely|great|awful|terrible|beautiful|horrible|crazy)\b)|what's|whats|how|how's|hows|which|when's|when will|when does|check|tell|show|give|look up|find out|google|let me|remind""" +
            """|notify|alert|warn|wonder\w*|wondering|know if|know whether|to know|hope|hoping|please|tonight|tomorrow|later|soon|next|going to (?:be|rain|snow|get|stay|clear|last|stop)|gonna|it'll|there'll|jandal""" +
            """|(?:do|does|did|can|could|should|shall|would) (?:i|we|you|it|they|there|he|she)|(?:is|are|was|were|will|has) (?:it|there|they)|(?:isn't|wasn't|didn't|doesn't|hasn't) it""" +
            """|(?:about|or|and|for) (?:today|now|this)|weather report)\b|^(?:is|are|was|were|will|has|did|does) |\b(?:will|won't) (?:be|rain|snow|clear|last|stop|the)\b""",
    )

    /** True when [text] only tells about the weather. */
    fun isRemark(text: String): Boolean {
        if (text.length > MAX_READ) return false
        val said = text.trim().replace('\u2019', '\'').replace(SPACES, " ")
        if (MAY_ASK.containsMatchIn(said)) return false
        val told = TOLD.findAll(said).map { it.range }.toList()
        return told.isNotEmpty() && WEATHER.findAll(said).all { word -> told.any { word.range.first >= it.first && word.range.last <= it.last } }
    }

    private val SPACES = Regex("""\s+""")

    private fun re(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    internal val PATTERNS: List<Regex> = listOf(WEATHER, TOLD, MAY_ASK, SPACES)
}
