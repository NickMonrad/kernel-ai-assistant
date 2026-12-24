package com.kernel.ai.core.skills

/**
 * #2938: "The hills were green after the rain" tells about the weather that was. It asks for no weather, so neither the router nor
 * the model looks any up for it. Every weather word must stand inside such a telling: in "it rained yesterday weather for Sunday"
 * the last one asks. Regex is Android ICU-safe: no lookbehind and no inline flags.
 */
internal object PastWeather {

    private const val MAX_READ = 1_000
    private const val NOUN = "(?:weather|forecast|temperatures?|rain|snow|hail|storms?|winds?|gales?|sunshine|fog|frosts?|drizzle|humidity|clouds|southerly|northerly)"
    private const val ADJECTIVE = "(?:rainy|raining|snowy|snowing|hailing|stormy|windy|sunny|foggy|frosty|drizzly|drizzling|humid|cloudy)"
    private const val KIND =
        "(?:(?:all|so|such|much|some|a|the|that|this|of|bit|lot|lots|really|very|pretty|quite|too|great|good|nice|lovely|awesome|amazing|perfect|beautiful|gorgeous|bad|awful|terrible" +
            "|horrible|shocking|rough|wild|fine|hot|cold|warm|wet|dry|heavy|strong|crazy|mixed|rotten) ){0,4}"

    private val WEATHER = Regex("\\b(?:$NOUN|$ADJECTIVE|rained|snowed|hailed|drizzled)\\b")

    /** The ways to tell about weather that was. */
    private val TOLD = Regex(
        "\\b(?:rained|snowed|hailed|drizzled)\\b" +
            // "after the rain", "because of all that wind"
            "|\\b(?:after|during|before|through|despite|because of|from|with|in) (?:all )?(?:the|that|those) $KIND$NOUN\\b" +
            // "we had great weather", "it was so windy". "They got wet weather in Napier" can be two sentences.
            "|\\b(?:i|we|they|you|he|she|it) (?:had|got(?! (?:wet|cold|hot|warm|dry)\\b)) $KIND(?:$ADJECTIVE|$NOUN)\\b" +
            "|\\b(?:it|there|that|yesterday) (?:was|were|got) $KIND(?:$ADJECTIVE|rain|snow|hail|wind|fog|frost)\\b" +
            // "the weather in Dunedin was freezing", "the wind blew"
            "|(?:^|[.,;!?] ?|\\b(?:and|but|because|so|when) )(?:the|that|our) $KIND$NOUN (?:(?:in|at|on|over|down) (?:[a-z'-]+ ){1,3})?(?:was|were|got|blew|came|fell|ruined|made|kept|turned|stayed)\\b",
    )

    /** Anything that may ask, or that is about now or later. Then the weather may be wanted, so the sentence keeps its route. */
    private val MAY_ASK = Regex(
        "\\?|\\b(?:what|what's|whats|how|how's|hows|when's|where's|will|won't|should|shall|can|could|would|do|does|did|is|are|isn't|aren't|check|tell|show|give|look|find|need|want|wanted" +
            "|wonder\\w*|know|please|hope|hoping|today|tonight|tomorrow|now|currently|later|soon|next|this|outside|going to|gonna|still|jandal)\\b|\\b(?:it|that|there|he|she|they|we|you|i)'(?:s|ll|re)\\b" +
            // "weather for Sunday", "rain on the weekend"
            "|\\b$NOUN (?:for|on)\\b",
    )

    /** True when [text] only tells about past weather. A question, a request or a word about now or later makes it false. */
    fun isOnlyTold(text: String): Boolean {
        if (text.length > MAX_READ) return false
        val lower = text.lowercase().replace('\u2019', '\'')
        val words = WEATHER.findAll(lower).map { it.range }.toList()
        if (words.isEmpty() || MAY_ASK.containsMatchIn(lower)) return false
        val told = TOLD.findAll(lower).map { it.range }.toList()
        return words.all { word -> told.any { word.first >= it.first && word.last <= it.last } }
    }
}
