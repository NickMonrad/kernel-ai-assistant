package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.QuickIntentRouter

/*
 * #2979 review: how a reply to a destination or a weather place is read. Kept apart from SlotSpec and SlotFillerManager so
 * other slots and the shared reply path are unchanged. Every pattern is ICU-compatible (#1968): no lookbehind, no possessive.
 */

/** The slots this file reads. A contact, time, list or other slot never takes these rules. */
fun isPlaceSlot(slotName: String): Boolean = slotName == "destination" || slotName == "location"

/** Words a destination reply may carry in front of the place, as one match: "navigate to", "take me to", "to". */
private val DESTINATION_LEAD = Regex(
    """^(?:(?:can|could|would)\s+you\s+)?(?:please\s+)?""" +
        """(?:(?:i\s+)?(?:want|would\s+like|need)\s+to\s+go\s+to|""" +
        """navigate(?:\s+(?:me|us))?(?:\s+to)?|drive(?:\s+(?:me|us))?\s+to|take\s+me(?:\s+to)?|get\s+me\s+to|""" +
        """go\s+to|directions?(?:\s+to)?|to)\s+""",
    RegexOption.IGNORE_CASE,
)

/** A closing "please" or "thanks", with any full stop or question mark after it. */
private val TRAILING_POLITE = Regex("""(?:[\s,]*(?:please|thanks|thank\s+you))+[\s.!?]*$""", RegexOption.IGNORE_CASE)

/** "in", "for" or "at" in front of a weather place: "in Taupo" is "Taupo". */
private val PLACE_LEAD = Regex("""^(?:in|for|at)\s+""", RegexOption.IGNORE_CASE)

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
 * The destination a reply names, with the words in front of it and a closing "please" taken off: "navigate to Taupo" is
 * "Taupo". A reply with nothing left after the words is kept as it was. "To Kauwhata" is "Kauwhata": a lead "to" cannot be
 * told apart from a place that starts with "To", so a typed "To Kauwhata" is read as "Kauwhata".
 */
fun normalizeDestinationReply(text: String): String {
    val trimmed = text.trim()
    val withoutPolite = trimmed.replace(TRAILING_POLITE, "").trim()
    val withoutLead = withoutPolite.replace(DESTINATION_LEAD, "").trim()
    return withoutLead.ifEmpty { trimmed }
}

/** The weather place a reply names: "in Taupo" is "Taupo", and a closing "please" is taken off. */
fun normalizeLocationReply(text: String): String {
    val trimmed = text.trim()
    val withoutPolite = trimmed.replace(TRAILING_POLITE, "").trim()
    val withoutLead = withoutPolite.replace(PLACE_LEAD, "").trim()
    return withoutLead.ifEmpty { trimmed }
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
 * True when a place reply is a regex match for a DIFFERENT intent than the one the question asks about ("set a timer for 5
 * minutes" while a destination is asked). That reply runs as a new command, and the question is dropped.
 */
fun placeReplyRunsOtherCommand(route: QuickIntentRouter.RouteResult, pendingIntent: String): Boolean {
    val regex = route as? QuickIntentRouter.RouteResult.RegexMatch ?: return false
    return regex.intent.intentName != pendingIntent
}

/**
 * The value of [slotName] when a place reply is a regex match for the same intent and carries it: "navigate to Taupo"
 * answering the destination question is "Taupo". Null otherwise, so the reply's own text is read.
 */
fun placeReplyValue(route: QuickIntentRouter.RouteResult, pendingIntent: String, slotName: String): String? {
    val regex = route as? QuickIntentRouter.RouteResult.RegexMatch ?: return null
    if (regex.intent.intentName != pendingIntent) return null
    return regex.intent.params[slotName]?.takeIf { it.isNotBlank() }
}
