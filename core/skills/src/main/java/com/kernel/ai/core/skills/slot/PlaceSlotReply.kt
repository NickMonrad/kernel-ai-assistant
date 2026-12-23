package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.QuickIntentRouter

/*
 * #2979 review: how a reply to a destination or a weather place is read. Kept apart from SlotSpec and SlotFillerManager so
 * other slots and the shared reply path are unchanged. Every pattern is ICU-compatible (#1968): no lookbehind, no possessive.
 */

/** The slots this file reads. A contact, time, list or other slot never takes these rules. */
fun isPlaceSlot(slotName: String): Boolean = slotName == "destination" || slotName == "location"

/**
 * Words a destination reply may carry in front of the place, as one match. "navigate" and "directions" count only with a
 * "to" after them, so "Navigate Cafe" and "Directions Health Centre" stay whole. "Go to" is not a lead: "Go To Market" is a
 * place. A bare "to" is a lead: "To Kauwhata" is "Kauwhata". The lead must end at a space or at the end of the reply.
 */
private val DESTINATION_LEAD = Regex(
    """^(?:(?:can|could|would)\s+you\s+)?(?:please\s+)?""" +
        """(?:(?:i'?d\s+like|i\s+(?:would\s+like|want|need)|want|would\s+like|need)\s+to\s+go\s+to|""" +
        """let'?s\s+go\s+to|""" +
        """navigate(?:\s+(?:me|us))?\s+to|drive(?:\s+(?:me|us))?\s+to|take\s+(?:me|us)\s+to|""" +
        """(?:get|give)\s+me\s+directions\s+to|directions?\s+to|get\s+me\s+to|to)(?:\s+|$)""",
    RegexOption.IGNORE_CASE,
)

/** A reply that is only a command word, with nothing after it: "navigate", "directions", "take me". Asks again. */
private val BARE_DESTINATION_COMMAND = Regex(
    """^(?:(?:can|could|would)\s+you\s+)?(?:please\s+)?(?:navigate|directions?|drive|take\s+(?:me|us)|get\s+me|give\s+me|let'?s\s+go)(?:\s+(?:me|us))?(?:\s+to)?$""",
    RegexOption.IGNORE_CASE,
)

/**
 * Place words (#2979 review). One shared list: a reply whose last word is one of these is a place, and a command does not
 * run. Matched on the last word, singular or plural. No place name is listed here.
 */
private val PLACE_WORDS = setOf(
    "road", "rd", "street", "st", "lane", "ln", "avenue", "ave", "drive", "bay", "island", "hill", "beach", "cafe",
    "restaurant", "station", "school", "centre", "center", "mall", "park", "home", "work", "place", "terrace", "tce",
    "crescent", "highway", "hwy", "reserve", "falls", "lake", "river", "marae", "hospital", "airport", "wharf", "grove",
    "court", "parade", "quay", "cove", "valley", "ridge", "bridge", "hotel", "motel", "marina", "plaza", "square",
    "pub", "tavern", "bakery", "winery", "museum", "cemetery",
)

/** True when the last word of [text] is a place word, singular or plural. */
fun endsInPlaceWord(text: String): Boolean {
    val last = text.trim().trimEnd('.', '!', '?', ',').substringAfterLast(' ').lowercase()
    return last in PLACE_WORDS || last.removeSuffix("s") in PLACE_WORDS
}

/** A closing "please" or "thanks", with any full stop or question mark after it. */
private val TRAILING_POLITE = Regex("""(?:[\s,]*(?:please|thanks|thank\s+you))+[\s.!?]*$""", RegexOption.IGNORE_CASE)

/**
 * A weather place's lead: "in", "for" or "at", or a whole weather question's lead: "what's the weather in", "forecast for".
 * "weather in Torch Bay" is "Torch Bay".
 */
private val PLACE_LEAD = Regex(
    """^(?:(?:what'?s|what\s+is|how'?s|how\s+is)\s+)?(?:the\s+)?(?:(?:weather|forecast)(?:\s+|$))?(?:(?:in|for|at)(?:\s+|$))?""",
    RegexOption.IGNORE_CASE,
)

/** A weather reply that means the phone's own place: "here", "my location", "where I am". */
private val HERE_PLACE = Regex(
    """(?:here|my\s+(?:current\s+)?location|where\s+i\s*(?:am|'m))[\s.!?]*""",
    RegexOption.IGNORE_CASE,
)

/** A reply that ends a destination or place question: "cancel navigation", "I changed my mind", "nowhere". */
private val PLACE_CANCEL = Regex(
    """(?:(?:ok\s+)?(?:cancel|stop|forget|drop)\s+(?:the\s+|that\s+|it\s+)?(?:navigation|navigating|directions|route|weather|trip)""" +
        """|(?:i\s+)?(?:changed|change)\s+my\s+mind|nowhere)(?:[\s,]*(?:please|thanks))?[\s.!?]*""",
    RegexOption.IGNORE_CASE,
)

/**
 * The destination a reply names, with its lead words and a closing "please" taken off: "navigate to Taupo" is "Taupo".
 * Returns "" when nothing is left (a bare command word, or "navigate to"), so the validator asks again.
 */
fun normalizeDestinationReply(text: String): String {
    val trimmed = text.trim()
    val withoutPolite = trimmed.replace(TRAILING_POLITE, "").trim()
    if (BARE_DESTINATION_COMMAND.matches(withoutPolite)) return ""
    return withoutPolite.replace(DESTINATION_LEAD, "").trim()
}

/** The weather place a reply names: "in Taupo" is "Taupo", and a closing "please" is taken off. "" when nothing is left. */
fun normalizeLocationReply(text: String): String {
    val withoutPolite = text.trim().replace(TRAILING_POLITE, "").trim()
    return withoutPolite.replace(PLACE_LEAD, "").trim()
}

/** The value a place reply carries for its slot, or the text as it was when the slot is not a place. */
fun normalizePlaceReply(text: String, slotName: String): String = when (slotName) {
    "destination" -> normalizeDestinationReply(text)
    "location" -> normalizeLocationReply(text)
    else -> text.trim()
}

/** True for a weather reply that means the phone's own place. The weather then runs without a place, as "what's the weather" does. */
fun isHerePlaceReply(text: String): Boolean = HERE_PLACE.matches(text.trim())

/** True for a reply that ends a destination or place question. Other slots never take this rule. */
fun isPlaceCancelReply(text: String): Boolean = PLACE_CANCEL.matches(text.trim())

/**
 * True when a reply to a place question is a command that runs instead of filling the question (#2979 review).
 *
 * Order: (1) a reply that ends in a place word is a place, unless a preposition (at, in, to, for, from, on, near) comes
 * before its last phrase and the router reads the reply as a command ("remind me at work" runs; "Road to Nowhere Cafe"
 * stays a place); (2) a same-intent weather command runs with its own place and day; (3) a `smart_home_*` match is a place
 * unless the reply starts with turn, switch or shut; (4) another intent's regex match, slot-needing match or joined request
 * runs. Everything else fills the question. A slot that is not a place never takes this rule.
 */
fun placeReplyRunsOtherCommand(
    reply: String,
    route: QuickIntentRouter.RouteResult,
    pendingIntent: String,
    slotName: String,
): Boolean {
    if (!isPlaceSlot(slotName)) return false
    val text = withoutClosingPolite(reply)
    // A short save or note ("Remember Me Florist", "Note Taker") is a name the owner said, not a note: it stays the place.
    if (text.split(Regex("\\s+")).size <= SHORT_SAVE_WORDS && route.isSaveOrNote()) return false
    val intent = when (route) {
        is QuickIntentRouter.RouteResult.RegexMatch -> route.intent.intentName
        is QuickIntentRouter.RouteResult.NeedsSlot -> route.intent.intentName
        is QuickIntentRouter.RouteResult.Clauses -> return !endsInPlaceWord(text) || PREPOSITION_BEFORE.containsMatchIn(" $text ")
        else -> return false
    }
    val isCommand = intent != pendingIntent || intent == "get_weather" && route is QuickIntentRouter.RouteResult.RegexMatch
    if (endsInPlaceWord(text) && !(isCommand && PREPOSITION_BEFORE.containsMatchIn(" $text "))) return false
    if (intent == pendingIntent) return intent == "get_weather" && route is QuickIntentRouter.RouteResult.RegexMatch
    if (intent.startsWith("smart_home_") && !SMART_HOME_VERB.containsMatchIn(text)) return false
    return true
}

/** A save or note reply of this many words or fewer stays the place (#2979 round 3). */
private const val SHORT_SAVE_WORDS = 3

private fun QuickIntentRouter.RouteResult.isSaveOrNote(): Boolean {
    val name = when (this) {
        is QuickIntentRouter.RouteResult.RegexMatch -> intent.intentName
        is QuickIntentRouter.RouteResult.NeedsSlot -> intent.intentName
        else -> return false
    }
    return name == "save_memory" || name == "create_note"
}

/** A preposition with a word before and after it, as in "remind me at work" or "Road to Nowhere Cafe". */
private val PREPOSITION_BEFORE = Regex("""\s(?:at|in|to|for|from|on|near)\s""", RegexOption.IGNORE_CASE)

private val SMART_HOME_VERB = Regex("""^(?:turn|switch|shut)\b""", RegexOption.IGNORE_CASE)

private fun withoutClosingPolite(text: String): String = text.trim().replace(TRAILING_POLITE, "").trim()
