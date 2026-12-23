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
 * True when a reply to a place question is a command that runs instead of filling the question (#2979, round 4).
 *
 * The answer is the place, unless the reply clearly has the shape of one of these commands, and the router reads it as
 * that intent:
 * - a call, text or email to "the …" or "my …", or to "home" or "work", or any emergency service. A call or text to a
 *   saved name is a place: the router cannot tell a saved name from a place here, and a wrong place only opens Maps.
 * - a timer, alarm, reminder, weather, time or list command that starts with a command verb or a question word, and
 *   does not end in a place word.
 * - a smart-home or torch command: "turn/switch/shut" with "the" or "my" or a device, or a device with "on"/"off" at the
 *   end. "Turn Off Tap Bar" is a place.
 * - a cancel of something that exists: "delete …", "cancel …", "remove …" on a cancel intent.
 * - a save or note of more than three words that starts "remember" or "note", or starts "remember that" or "note to
 *   self". Never when a preposition comes before a place word at the end ("Remember Me at Takapuna Beach").
 * - open or play or pause of a known service only ("open Spotify").
 * A joined request (clauses), a classifier match, a fall-through and a same-intent answer fill the question as before,
 * except a same-intent weather command. A slot that is not a place never takes this rule.
 */
fun placeReplyRunsOtherCommand(
    reply: String,
    route: QuickIntentRouter.RouteResult,
    pendingIntent: String,
    slotName: String,
): Boolean {
    if (!isPlaceSlot(slotName)) return false
    val matched = when (route) {
        is QuickIntentRouter.RouteResult.RegexMatch -> route.intent
        is QuickIntentRouter.RouteResult.NeedsSlot -> route.intent
        else -> return false
    }
    val intent = matched.intentName
    if (intent == pendingIntent && intent != "get_weather") return false
    return isCommandShape(intent, withoutClosingPolite(reply), matched.params["contact"])
}

/** The shape check for one intent. Each intent group has its own shape, so a shape only counts for its own intent. */
private fun isCommandShape(intent: String, text: String, contact: String?): Boolean = when (intent) {
    "make_call", "send_sms", "send_email" -> contact != null && (isThe(contact) || contact.lowercase() in SELF_PLACES) ||
        EMERGENCY.containsMatchIn(text)
    "smart_home_on", "smart_home_off", "toggle_flashlight_on", "toggle_flashlight_off" -> TURN_SHAPE.containsMatchIn(text)
    "set_timer", "set_alarm", "add_reminder", "get_weather", "get_time", "add_to_list", "create_list", "get_list_items",
    "get_timer_remaining" -> COMMAND_LEAD.containsMatchIn(text) && !endsInPlaceWord(text)
    "cancel_timer", "cancel_timer_named", "cancel_alarm" -> CANCEL_LEAD.containsMatchIn(text)
    "save_memory", "create_note" ->
        (SAVE_THAT.containsMatchIn(text) || SAVE_LEAD.containsMatchIn(text) && text.split(Regex("\\s+")).size > 3) &&
            !preposesPlace(text)
    "open_app", "play_media", "pause_media" -> serviceAfterVerb(text)
    else -> false
}

/** "the" or "my" as the first word of a contact or a reply target: "the school", "my wife". */
private fun isThe(contact: String): Boolean {
    val first = contact.trim().lowercase().substringBefore(' ')
    return first == "the" || first == "my"
}

/** Self places a call or text may name: "call home", "phone work". */
private val SELF_PLACES = setOf("home", "work")

private val EMERGENCY = Regex(
    """\b(?:ambulance|police|fire\s+brigade|fire\s+department|fire\s+service|emergency|111|999)\b""",
    RegexOption.IGNORE_CASE,
)

/** A command verb or a question word at the start of a timer, alarm, reminder, weather, time or list reply. */
private val COMMAND_LEAD = Regex(
    """^(?:set|add|remind|wake|create|make|cancel|what|what's|whats|how|how's|hows|when|when's|whens|is|tell|give|check|get)\b""",
    RegexOption.IGNORE_CASE,
)

private val CANCEL_LEAD = Regex("""^(?:delete|cancel|remove)\b""", RegexOption.IGNORE_CASE)

/** Smart home and torch: "turn/switch/shut" with "the" or "my", or with a device; or a device with "on" or "off" last. */
private val TURN_SHAPE = Regex(
    """^(?:(?:turn|switch|shut)\s+(?:on\s+|off\s+)?(?:the|my)\b|""" +
        """(?:turn|switch|shut)\s+(?:on|off)\s+(?:$DEVICES)\b|""" +
        """(?:the\s+|my\s+)?(?:$DEVICES)\b.*\b(?:on|off)$)""",
    RegexOption.IGNORE_CASE,
)

private const val DEVICES =
    "lights?|lamp|heater|heating|fan|tv|television|torch|flashlight|blinds|aircon|air conditioner|speaker|plug|socket|fridge|radiator|hot water"

/** A save or note that starts "remember that" or "note to self". */
private val SAVE_THAT = Regex("""^(?:remember\s+that\b|note\s+to\s+self\b)""", RegexOption.IGNORE_CASE)

/** A save or note that starts "remember" or "note"; it runs only with more than three words. */
private val SAVE_LEAD = Regex("""^(?:remember|note)\b""", RegexOption.IGNORE_CASE)

/** A preposition with a place word at the end: "Remember Me at Takapuna Beach" stays the place. */
private fun preposesPlace(text: String): Boolean =
    PREPOSITION.containsMatchIn(" $text ") && endsInPlaceWord(text)

private val PREPOSITION = Regex("""\s(?:at|in|to|for|from|on|near)\s""", RegexOption.IGNORE_CASE)

/** "open Spotify", "play the music": the verb, then a known service. Any other object is a place. */
private fun serviceAfterVerb(text: String): Boolean {
    val match = Regex("""^(?:open|play|pause)\s+(?:the\s+|my\s+)?(.+)$""", RegexOption.IGNORE_CASE).find(text) ?: return false
    return match.groupValues[1].trim().lowercase() in KNOWN_SERVICES
}

private val KNOWN_SERVICES = setOf(
    "spotify", "youtube", "netflix", "maps", "camera", "calendar", "calculator", "clock", "gallery", "photos",
    "messages", "gmail", "email", "chrome", "whatsapp", "settings", "notes", "contacts", "music", "podcasts",
)

private fun withoutClosingPolite(text: String): String = text.trim().replace(TRAILING_POLITE, "").trim()
