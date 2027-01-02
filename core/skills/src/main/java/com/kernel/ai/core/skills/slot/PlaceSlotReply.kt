package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.ContactLookupRecovery
import com.kernel.ai.core.skills.EmergencyCall
import com.kernel.ai.core.skills.OwnPlace
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.RememberTurn
import com.kernel.ai.core.skills.RouterLeads
import com.kernel.ai.core.skills.TIME_OF_DAY_SLOT
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.natives.SavedNameCheck
import java.text.Normalizer

/*
 * #2979 review: how a reply to a destination or a weather place is read, and when a reply to a place or time question is
 * another command (#3403). Kept apart from SlotSpec and SlotFillerManager so the shared reply path is unchanged. Every pattern is ICU-compatible (#1968): no lookbehind, no possessive.
 */

/** The place slots. Of this file's rules, a time slot takes only "another command runs" ([mayBeOtherCommand]). */
fun isPlaceSlot(slotName: String): Boolean = slotName == "destination" || slotName == "location"

/** The slots whose answer is a clock time, a day or a length. */
private val CLOCK_SLOTS = setOf("time", TIME_OF_DAY_SLOT, "date", "day", "duration_seconds")

/**
 * True when [reply] to the question about [slotName] may be another command, which drops the question and runs (#2979, #3403).
 * A reply about a time counts only when it starts as a command does, so "6" or "in the evening" is not routed.
 */
fun mayBeOtherCommand(reply: String, slotName: String): Boolean = isPlaceSlot(slotName) ||
    slotName in CLOCK_SLOTS && clockCommandText(reply).let { CLOCK_COMMAND_LEAD.containsMatchIn(it) || startsWithContactVerb(it) }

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
    "pub", "tavern", "bakery", "winery", "museum", "cemetery", "garden", "domain",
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
fun isHerePlaceReply(text: String): Boolean = OwnPlace.matches(text)

/**
 * True for a reply that ends a destination or place question. Other slots never take this rule. So does a take-back that is
 * the whole reply: "No, don't.", "Actually no." (#3007). A bare "no" asks again, and a bare "stop" has its own rule.
 */
fun isPlaceCancelReply(text: String): Boolean {
    if (PLACE_CANCEL.matches(text.trim())) return true
    val back = RememberTurn.commandTakeBack(text)?.takeIf { it.rest.isEmpty() } ?: return false
    return when (back.kind) {
        RememberTurn.BackKind.BARE_NO -> text.trim().contains(' ')
        RememberTurn.BackKind.BARE_STOP -> false
        else -> true
    }
}

/**
 * True when a reply to a place question is a command that runs instead of filling the question (#2979, round 6).
 *
 * The answer is the place, unless the reply clearly has the shape of one of these commands, and the router reads that
 * intent. This function does no contact lookup; [placeReplyRunsOtherCommand] adds the saved-name lookup.
 * - a call, text or email (a verb at the start) to "the …" or "my …", to "home" or "work", to a family word (mum, dad,
 *   nan, wife …). An emergency call (`EmergencyCall`, #3031) is a command before every other check, also in a joined request.
 * - a timer, alarm, reminder, weather, time or list command that starts with a command verb or question word, and does not
 *   end in a place word.
 * - a smart-home or torch command: "turn/switch/shut" with "the" or "my", or with a device; a device with "on" or "off" last.
 * - a cancel of something that exists: "delete", "cancel" or "remove" at the start.
 * - a save or note: "remember that" or "note to self", or "remember"/"note" with more than three words; never when a
 *   preposition comes before a place word at the end ("Remember Me at Takapuna Beach").
 * - open, play or pause of a known service only ("open Spotify").
 * - a command that is taken back ("delete all my alarms, no don't", #3007): nothing runs, and the question is dropped.
 * Any other joined request, a classifier match, a fall-through and a same-intent answer fill the question as before. A same-intent
 * weather command runs. A question about a time takes its own rule ([clockReplyRunsOtherCommand]); other slots take none.
 */
fun placeReplyRunsOtherCommandWithoutLookup(
    reply: String,
    route: QuickIntentRouter.RouteResult,
    pendingIntent: String,
    slotName: String,
): Boolean {
    if (slotName in CLOCK_SLOTS) return makesEmergencyCall(route) || clockReplyRunsOtherCommand(reply, route, pendingIntent, slotName)
    if (!isPlaceSlot(slotName)) return false
    // #3031: an emergency call is a command before any other check, also as one part of a joined request. Callers pass
    // only place and time questions, so this never drops a question for another slot.
    if (makesEmergencyCall(route)) return true
    // #3007: "delete all my alarms, no don't" was taken back. The router's own line answers it; it is no place.
    if ((route as? QuickIntentRouter.RouteResult.Clauses)?.replyOnly != null) return true
    // #2703: "after lunch set a timer" is a command too. The chat asks whether to run it now.
    if ((route as? QuickIntentRouter.RouteResult.FallThrough)?.later != null) return true
    val matched = matchedIntent(route) ?: return false
    val intent = matched.intentName
    if (intent == pendingIntent && intent != "get_weather") return false
    return isCommandShape(intent, commandText(reply), matched.params["contact"])
}

/**
 * #3403: the same for a question about a time. "Cancel my noon alarm" after "Midday or midnight?" is a command; its "noon" is
 * not the answer. The reply starts with a command verb and the router reads another intent. What says the time again stays the
 * answer: "set an alarm for 8am", "remind me at 8", "make it 5pm". A joined request runs when its first part is a command.
 */
private fun clockReplyRunsOtherCommand(
    reply: String,
    route: QuickIntentRouter.RouteResult,
    pendingIntent: String,
    slotName: String,
): Boolean {
    if (cancelsOpenClockQuestion(reply, pendingIntent, slotName)) return false
    if (route is QuickIntentRouter.RouteResult.Clauses) {
        // "Cancel the alarm and turn on the torch" would delete another alarm, so no part runs and the question is asked again.
        if (route.clauses.any { cancelsOpenClockQuestion(it.text, pendingIntent, slotName) }) return false
        return route.clauses.firstOrNull()?.let { matchedIntent(it.result) } != null &&
            route.clauses.any { clockReplyRunsOtherCommand(it.text, it.result, pendingIntent, slotName) }
    }
    val text = clockCommandText(reply)
    // "No, cancel my noon alarm" goes to the model; its "noon" is still not the answer.
    val matched = matchedIntent(route) ?: return CANCEL_A_CLOCK_THING.containsMatchIn(text)
    return when (matched.intentName) {
        // "Remind me to feed the cat at 5pm" says all of a reminder, so it is its own one, also when a reminder asked the time.
        // "Remind me about it at 5pm" is the open reminder with a time.
        "add_reminder" -> route is QuickIntentRouter.RouteResult.RegexMatch && CLOCK_COMMAND_LEAD.containsMatchIn(text) &&
            !(pendingIntent == "add_reminder" && ITEM_IS_THE_OPEN_ONE.matches(matched.params["item"].orEmpty().trim()))
        // "Change the alarm to 8am" names no other alarm, so it is about the one being set.
        "change_alarm" -> (pendingIntent != "set_alarm" || matched.params.keys.any { it == "label" || it.startsWith("old_") }) &&
            CLOCK_COMMAND_LEAD.containsMatchIn(text)
        pendingIntent, "open_app" -> false
        "set_alarm" -> slotName == "duration_seconds"
        "make_call", "send_sms", "send_email" -> isCommandShape(matched.intentName, text, matched.params["contact"])
        else -> CLOCK_COMMAND_LEAD.containsMatchIn(text)
    }
}

/**
 * True when [reply] takes back what the open time question is about: "cancel the alarm" while an alarm is being set, or "delete
 * it". It names no time, name or "all", so it ends the question and touches no other alarm or timer.
 */
internal fun cancelsOpenClockQuestion(reply: String, pendingIntent: String, slotName: String): Boolean {
    if (slotName !in CLOCK_SLOTS) return false
    val m = CANCEL_OPEN_ONE.matchEntire(clockCommandText(reply).trimEnd('.', '!', '?', ' ')) ?: return false
    val noun = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.lowercase() ?: return true
    return noun in OPEN_NOUNS[pendingIntent].orEmpty()
}

private val OPEN_NOUNS = mapOf(
    "set_alarm" to setOf("alarm"), "change_alarm" to setOf("alarm"), "set_timer" to setOf("timer"), "add_reminder" to setOf("reminder"),
    "create_calendar_event" to setOf("event", "appointment", "meeting"),
)

private const val OPEN_ONE = "(?:it|that|this|(?:(?:the|that|this|my|an?)\\s+)?(alarm|timer|reminder|event|appointment|meeting))"

private val CANCEL_OPEN_ONE = Regex(
    "(?:cancel|stop|delete|remove|dismiss|scrap|forget|never\\s*mind|(?:turn|switch)\\s+off)\\s+$OPEN_ONE|(?:turn|switch)\\s+$OPEN_ONE\\s+off",
    RegexOption.IGNORE_CASE,
)

private val CANCEL_A_CLOCK_THING = Regex("""^(?:cancel|delete|remove)\b.*\b(?:alarm|timer|reminder)s?[.!]*$""", RegexOption.IGNORE_CASE)

private val ITEM_IS_THE_OPEN_ONE = Regex("""(?:do\s+)?(?:it|that|this)""", RegexOption.IGNORE_CASE)

private val TAKE_BACK_OPENER = Regex("""^(?:(?:ok(?:ay)?|no|nah|nope|actually|wait|sorry|just)[\s,.!]+)+""", RegexOption.IGNORE_CASE)

/** [commandText] of a reply to a time question, also without a "no," or "actually" in front. */
private fun clockCommandText(reply: String): String = commandText(reply.trim().replace(TAKE_BACK_OPENER, ""))

/** How a command that is no answer to a question about a time starts. Not "make" and "start": "make it 5pm", "start at 5pm". */
private val CLOCK_COMMAND_LEAD = Regex(
    """^(?:set|add|remind|cancel|delete|remove|stop|change|move|push|bring|turn|switch|play|pause|what|what's|whats|how|how's|hows|tell|give|check)\b""",
    RegexOption.IGNORE_CASE,
)

/** True when [route] makes an emergency call: a `make_call` whose contact is an emergency number or service, in any clause. */
private fun makesEmergencyCall(route: QuickIntentRouter.RouteResult): Boolean {
    val results = (route as? QuickIntentRouter.RouteResult.Clauses)?.clauses?.map { it.result } ?: listOf(route)
    return results.any { result ->
        val intent = matchedIntent(result)
        intent?.intentName == "make_call" && intent.params["contact"]?.let { EmergencyCall.target(it) } != null
    }
}

/**
 * [placeReplyRunsOtherCommandWithoutLookup], and for a call, text or email that starts with a verb, a saved name. The
 * contact may be a longer phrase ("Sam about work"), so its first one, two or three words are each asked. The lookup runs
 * only for a call, text or email verb, so other answers are not slowed.
 */
suspend fun placeReplyRunsOtherCommand(
    reply: String,
    route: QuickIntentRouter.RouteResult,
    pendingIntent: String,
    slotName: String,
    savedNames: SavedNameCheck,
): Boolean {
    if (placeReplyRunsOtherCommandWithoutLookup(reply, route, pendingIntent, slotName)) return true
    if (!isPlaceSlot(slotName) && slotName !in CLOCK_SLOTS) return false
    val matched = matchedIntent(route) ?: return false
    if (matched.intentName == pendingIntent || matched.intentName !in CONTACT_INTENTS) return false
    val text = commandText(reply)
    if (!startsWithContactVerb(text)) return false
    // A locked phone answers every call, text or email the same way, so it never asks the contact list (no lookup).
    if (LockedActionGate.isLockedNow()) return true
    val contact = matched.params["contact"]?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val words = contact.split(Regex("\\s+"))
    // A part of the contact before a place word ("Phone Nelson Street") does not count, unless a preposition joins them.
    val partialIsPlace = placeEndsWithoutPreposition(text)
    // The first one to three words, then the whole text for a name of four or more words.
    val counts = (1..minOf(3, words.size)).toList() + (if (words.size >= 4) listOf(words.size) else emptyList())
    for (count in counts) {
        if (count < words.size && partialIsPlace) continue
        if (savedNames.isSavedName(words.take(count).joinToString(" "))) return true
    }
    return false
}

/** The reply as the shape rules read it: the router's lead ("please", "hey", "can you") and a closing "please" removed. */
private fun commandText(reply: String): String = withoutClosingPolite(RouterLeads.strip(reply.trim()).text)

/** True for a reply that starts with a call, text or email verb: "call", "ring", "text", "email", "give X a call", "send a text to". */
fun startsWithContactVerb(text: String): Boolean {
    val t = text.trim()
    return CALL_VERB.containsMatchIn(t) || GIVE_A_CALL.containsMatchIn(t) || SEND_TO.containsMatchIn(t)
}

private val GIVE_A_CALL = Regex("""^give\s+.+\s+a\s+(?:call|ring)\b""", RegexOption.IGNORE_CASE)
private val SEND_TO = Regex("""^send\s+(?:a\s+|an\s+)?(?:text|message|sms|email|mail)\s+to\b""", RegexOption.IGNORE_CASE)

/** A phone number as a contact: digits, spaces and plus signs, with at least three digits ("call 021 555 0199"). */
private fun isNumberContact(contact: String): Boolean =
    NUMBER_CONTACT.matches(contact.trim()) && contact.count { it.isDigit() } >= 3

private val NUMBER_CONTACT = Regex("""[+(]?[\d\s().-]+""")

/** True for a reply that starts with a call, text or email verb. Only such replies ask the contact list. */
fun startsWithCallVerb(text: String): Boolean = startsWithContactVerb(text)

/** True when [word] is one of the shared place words (home and work included). */
fun isPlaceWord(word: String): Boolean = normaliseName(word) in PLACE_WORDS.map(::normaliseName)

/** A word that begins a business name, not a first name ("Shop Manager" is not Shop). */
fun isBusinessWord(word: String): Boolean = normaliseName(word) in BUSINESS_WORDS

private val CONTACT_INTENTS = setOf("make_call", "send_sms", "send_email")

private fun matchedIntent(route: QuickIntentRouter.RouteResult): QuickIntentRouter.MatchedIntent? = when (route) {
    is QuickIntentRouter.RouteResult.RegexMatch -> route.intent
    is QuickIntentRouter.RouteResult.NeedsSlot -> route.intent
    else -> null
}

private fun isCommandShape(intent: String, text: String, contact: String?): Boolean = when (intent) {
    "make_call", "send_sms", "send_email" ->
        (startsWithContactVerb(text) && contact != null &&
            (isThe(contact) || normaliseName(contact) in SELF_PLACES || isNumberContact(contact) ||
                (isFamilyTarget(contact) && !placeEndsWithoutPreposition(text))))
    "smart_home_on", "smart_home_off", "toggle_flashlight_on", "toggle_flashlight_off" -> TURN_SHAPE.containsMatchIn(text)
    // An alarm or reminder may end in a place word: "wake me up at 7 for work", "remind me to call mum when I get home".
    "set_alarm", "change_alarm", "add_reminder" -> COMMAND_LEAD.containsMatchIn(text)
    "set_timer", "get_weather", "get_time", "add_to_list", "create_list", "get_list_items",
    "get_timer_remaining", "list_alarms" -> COMMAND_LEAD.containsMatchIn(text) && !endsInPlaceWord(text)
    "cancel_timer", "cancel_timer_named", "cancel_alarm" -> CANCEL_LEAD.containsMatchIn(text)
    "save_memory", "create_note" ->
        (SAVE_THAT.containsMatchIn(text) || SAVE_LEAD.containsMatchIn(text) && text.split(Regex("\\s+")).size > 3) &&
            !preposesPlace(text)
    "open_app", "play_media", "pause_media" -> serviceAfterVerb(text)
    else -> false
}

/** Lower case, no macrons or accents, single spaces: "Mā" and "ma" compare equal. */
fun normaliseName(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase().trim().replace(Regex("\\s+"), " ")

/** "the" or "my" as the first word of a contact: "the school", "my wife". */
private fun isThe(contact: String): Boolean {
    val first = normaliseName(contact).substringBefore(' ')
    return first == "the" || first == "my"
}

/** A family word as the first word of the contact, after "my"/"the": "mum", "my mum", "mum at work", "Mummy". */
private fun isFamilyTarget(contact: String): Boolean {
    val words = normaliseName(contact).removePrefix("my ").removePrefix("the ").split(' ')
    return words.first() in ContactLookupRecovery.RELATIONSHIP_WORDS
}

/**
 * Words that begin a business name, not a first name. A two-word contact such as "Shop Manager" or "Warehouse Pete" would
 * otherwise make its first word a saved first name, so "Phone Shop" would dial the shop manager. This list is why such
 * a first word is not a saved name; the list is reviewed with each new business word a tester reports.
 */
private val BUSINESS_WORDS = setOf(
    "shop", "store", "warehouse", "manager", "repairs", "repair", "plumbing", "fencing", "pizza", "travel", "world",
    "office", "clinic", "service", "services", "supplies", "hardware", "bakery", "cafe", "school", "gym", "garage",
    "pharmacy", "electrical", "motors", "painting", "cleaning", "transport", "group", "company", "ltd", "limited",
)

/** Places a call or text may name: "call home", "phone work". */
private val SELF_PLACES = setOf("home", "work")

private val CALL_VERB = Regex("""^(?:call|ring|phone|dial|text|message|sms|email|mail)\b""", RegexOption.IGNORE_CASE)


/** A command verb or a question word at the start of a timer, alarm, reminder, weather, time or list reply. */
private val COMMAND_LEAD = Regex(
    """^(?:set|add|remind|wake|create|make|cancel|stop|start|what|what's|whats|how|how's|hows|when|when's|whens|is|tell|give|check|get)\b""",
    RegexOption.IGNORE_CASE,
)

private val CANCEL_LEAD = Regex("""^(?:delete|cancel|remove|stop)\b""", RegexOption.IGNORE_CASE)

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

/** A reply that ends in a place word with no preposition before it: "Phone Nelson Street", "Ring Pa Road". */
private fun placeEndsWithoutPreposition(text: String): Boolean = endsInPlaceWord(text) && !PREPOSITION.containsMatchIn(" $text ")

/** A preposition with a place word at the end: "Remember Me at Takapuna Beach" stays the place. */
private fun preposesPlace(text: String): Boolean = PREPOSITION.containsMatchIn(" $text ") && endsInPlaceWord(text)

private val PREPOSITION = Regex("""\s(?:at|in|to|for|from|on|near)\s""", RegexOption.IGNORE_CASE)

/** "open Spotify", "play the music": the verb, then a known service. Any other object is a place. */
private fun serviceAfterVerb(text: String): Boolean {
    val match = Regex("""^(?:open|play|pause)\s+(?:the\s+|my\s+)?(.+)$""", RegexOption.IGNORE_CASE).find(text) ?: return false
    return normaliseName(match.groupValues[1]) in KNOWN_SERVICES
}

private val KNOWN_SERVICES = setOf(
    "spotify", "youtube", "netflix", "maps", "camera", "calendar", "calculator", "clock", "gallery", "photos",
    "messages", "gmail", "email", "chrome", "whatsapp", "settings", "notes", "contacts", "music", "podcasts",
)

private fun withoutClosingPolite(text: String): String = text.trim().replace(TRAILING_POLITE, "").trim()
