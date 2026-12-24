package com.kernel.ai.core.skills

/**
 * #2938: "The hills were green after the rain" tells about the weather that was. It asks for no weather, so neither the router nor
 * the model looks any up for it. Regex is Android ICU-safe: no lookbehind and no inline flags.
 */
internal object PastWeather {

    private const val MAX_READ = 1_000

    private val WEATHER = Regex(
        "\\b(?:weather|rain\\w*|snow\\w*|hail\\w*|storm\\w*|wind|winds|windy|gales?|sunny|sunshine|fog|foggy|frost\\w*|drizzl\\w*|humid|humidity|cloudy|clouds|temperatures?|southerly|northerly)\\b",
    )

    /** The sentence is about what was. */
    private val PAST = Regex(
        "\\b(?:was|were|wasn't|weren't|had|rained|snowed|hailed|drizzled|poured|blew|froze|got|went|came|felt|fell|turned|stayed|kept|made|yesterday|ago" +
            "|last (?:night|week|weekend|month|year|summer|winter|autumn|spring|monday|tuesday|wednesday|thursday|friday|saturday|sunday))\\b",
    )

    /** Anything that may ask, or that is about now or later. Then the weather may be wanted, so the sentence keeps its route. */
    private val MAY_ASK = Regex(
        "\\?|\\b(?:what|what's|whats|how|how's|hows|when's|where's|will|won't|should|shall|can|could|would|do|does|did|is|are|isn't|aren't|check|tell|show|give|look|find|need|want|wanted" +
            "|wonder\\w*|know|please|hope|hoping|forecast|today|tonight|tomorrow|now|currently|later|soon|next|this|outside|going to|gonna|still|jandal)\\b|\\b(?:it|that|there|he|she|they|we|you|i)'(?:s|ll|re)\\b",
    )

    /** True when [text] only tells about past weather. A question, a request or a word about now or later makes it false. */
    fun isOnlyTold(text: String): Boolean {
        if (text.length > MAX_READ) return false
        val lower = text.lowercase().replace('\u2019', '\'')
        return WEATHER.containsMatchIn(lower) && PAST.containsMatchIn(lower) && !MAY_ASK.containsMatchIn(lower)
    }
}
