package com.kernel.ai.core.skills

/**
 * Words for "where I am" (#3249). A weather question with one of these means the phone's current location. They are never
 * looked up as a place name: a map service does have a "My Location" and a "Home" somewhere in the world.
 */
internal object OwnPlace {
    /** "near me", "around here", "where I am": these follow "weather" with no "in" or "for". */
    const val AROUND_ME =
        """(?:(?:near|around|round)\s+(?:me|us|here)|nearby|where\s+(?:i|we)(?:\s*['’]\s*(?:m|re)|\s+am|\s+are)(?:\s+at)?)"""

    private const val AREA =
        """(?:location|position|area|town|city|suburb|region|district|village|neighbou?rhood)"""

    private const val WHOSE = """(?:my|our|your|this|the|(?:(?:the|my)\s+)?(?:user|phone|device|gps)(?:['’]?s)?)"""

    /** "where I" alone is what is left of "where I'm at?" after the weather patterns drop the apostrophe. */
    private val OWN_PLACE_RE = Regex(
        """(?:(?:in|at|for|near|around)\s+)?(?:$AROUND_ME|where\s+i|where\s+(?:i|we)\s+live|(?:right\s+|in\s+)?here|outside|""" +
            """(?:$WHOSE\s+)?(?:current|present)\s+$AREA|""" +
            """$WHOSE\s+(?:(?:exact|local|own)\s+)?$AREA|""" +
            """(?:(?:my|our)\s+)?(?:home|work|place|house)|town)(?:\s+(?:right\s+)?now)?[\s.!?]*""",
        RegexOption.IGNORE_CASE,
    )

    /** True when the whole of [place] means where the user is. A longer name ("Home Hill", "Near Mountain") is a place. */
    fun matches(place: String): Boolean = OWN_PLACE_RE.matches(place.trim())
}
