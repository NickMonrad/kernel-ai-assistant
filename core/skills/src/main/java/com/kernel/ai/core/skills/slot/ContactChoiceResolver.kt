package com.kernel.ai.core.skills.slot

import com.kernel.ai.core.skills.EmergencyCall
import com.kernel.ai.core.skills.QuickIntentRouter
import com.kernel.ai.core.skills.intent.LockedActionGate
import com.kernel.ai.core.skills.intent.LockedActionPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.time.Duration
import java.time.LocalDateTime

/** The slot for "Did you mean Mary Smith?" after a close match (#2980). */
const val CONTACT_CHOICE_SLOT = "contact_choice"

/** Pending params: the bound contact id and the name the question said. A yes dials the id, if it still has that name. */
const val CONTACT_CHOICE_ID = "contact_choice_id"
const val CONTACT_CHOICE_NAME = "contact_choice_name"

/** When the question was asked (ISO local date-time, wall clock). Checked alongside the monotonic stamp (review r2 M1). */
const val CONTACT_CHOICE_ASKED_AT = "contact_choice_asked_at"

/** When the question was asked, on the monotonic clock (nanoseconds). */
const val CONTACT_CHOICE_ASKED_NANOS = "contact_choice_asked_nanos"

/**
 * The number the question matched, for the bound contact (review r3 item 9). A yes dials this number, not the contact's
 * primary one, so a nickname keeps its own saved number.
 */
const val CONTACT_CHOICE_NUMBER = "contact_choice_number"

/** Several contacts fit (#3054): all of them as JSON ([ContactChoiceOption]). No id is bound until the reply picks one. */
const val CONTACT_CHOICE_OPTIONS = "contact_choice_options"

/** The names the question says when several contacts fit: "Mum Jane or Mum Susan" (#3054). */
const val CONTACT_CHOICE_LIST = "contact_choice_list"

/** How many names one question says. A reply may still name a contact that was not said. */
const val CONTACT_CHOICE_SPOKEN = 3

/**
 * Every did-you-mean key. A model call never carries one, so the handler and the lock gate both strip this set from
 * a model call before anything reads it (review r4 item 2).
 */
val CONTACT_CHOICE_KEYS: Set<String> = setOf(
    CONTACT_CHOICE_ID,
    CONTACT_CHOICE_NAME,
    CONTACT_CHOICE_NUMBER,
    CONTACT_CHOICE_OPTIONS,
    CONTACT_CHOICE_LIST,
    CONTACT_CHOICE_CONFIRM,
    CONTACT_CHOICE_REFUSED,
    CONTACT_CHOICE_ASKED_AT,
    CONTACT_CHOICE_ASKED_NANOS,
)

/** The name the user refused. It is never suggested again (review r1 M2). */
const val CONTACT_CHOICE_REFUSED = "contact_choice_refused"

/**
 * Set on the params of a name the user gave instead of a suggestion. The contact skill then asks "Call Tom Hale?" for
 * any match and never acts on it at once (review r2, rule 4).
 */
const val CONTACT_CHOICE_CONFIRM = "contact_choice_confirm"

val CONTACT_CHOICE_EXPIRY: Duration = Duration.ofMinutes(2)

/** One contact of a question that names several (#3054). [label] is what the question says; [name] is the saved name. */
data class ContactChoiceOption(val id: String, val name: String, val label: String, val number: String? = null) {

    /** The params of a single did-you-mean choice, so a picked contact runs exactly as a yes to that contact does. */
    fun params(): Map<String, String> =
        mapOf(CONTACT_CHOICE_ID to id, CONTACT_CHOICE_NAME to name) +
            number?.takeIf { it.isNotBlank() }?.let { mapOf(CONTACT_CHOICE_NUMBER to it) }.orEmpty()

    companion object {
        fun toJson(options: List<ContactChoiceOption>): String = JSONArray(
            options.map { JSONObject().put("id", it.id).put("name", it.name).put("label", it.label).put("number", it.number.orEmpty()) },
        ).toString()

        fun fromJson(json: String?): List<ContactChoiceOption> {
            if (json.isNullOrBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(json)
                (0 until array.length()).map { i ->
                    val item = array.getJSONObject(i)
                    ContactChoiceOption(item.getString("id"), item.getString("name"), item.getString("label"), item.optString("number"))
                }
            }.getOrDefault(emptyList())
        }
    }
}

/** On a locked phone without personal reads, the did-you-mean question says no name (review r1 L3). */
fun PendingSlotRequest.quietIfLocked(): PendingSlotRequest = when {
    missingSlot.name != CONTACT_CHOICE_SLOT || LockedActionGate.personalReadsAllowed() -> this
    CONTACT_CHOICE_OPTIONS in existingParams ->
        copy(missingSlot = SlotSpec(name = CONTACT_CHOICE_SLOT, promptTemplate = "Which contact do you mean?"))
    else -> copy(missingSlot = SlotSpec(name = CONTACT_CHOICE_SLOT, promptTemplate = "Did you mean that contact?"))
}

/**
 * Reads a reply to "Did you mean Mary Smith?" (#2980), and the one rule for every screen (review r2).
 *
 * In order: a clear yes (whole phrases only; accents folded) does the bound action. A clear no ends it. A command the
 * router recognises drops the question and runs (see [isCommandRoute]). Another action's verb ("text Tom Hale" with a
 * call open) ends the question and runs as a new command. A different name is never acted on at once: it is asked
 * again with the name found. Words of the suggested name without a yes ask again. Anything else asks again.
 *
 * When several contacts fit (#3054), the question says their names, and a reply that fits exactly one of them picks it.
 */
object ContactChoiceResolver {

    /** The monotonic clock for the expiry. Tests set it; the expiry never trusts the wall clock alone (review r2 M1). */
    internal var monotonicNanos: () -> Long = System::nanoTime

    sealed interface Outcome {
        /** A yes, for the bound contact by its id. */
        data object UseSuggested : Outcome

        /** A different name. It is asked again with the name found; nothing is called or sent yet. */
        data class NewName(val name: String) : Outcome

        /** One of the contacts the question offered (#3054). */
        data class Pick(val option: ContactChoiceOption) : Outcome

        /** A no: the question ends and nothing is called or sent. */
        data object End : Outcome

        /** Not an answer: ask again, and count a miss. */
        data object AskAgain : Outcome

        /** Another action's words: the question ends and the reply runs as a new command. */
        data object NewCommand : Outcome
    }

    private val VERBS_BY_INTENT = mapOf(
        "make_call" to setOf("call", "ring", "dial"),
        "send_sms" to setOf("text", "message"),
        "send_email" to setOf("email", "mail"),
    )
    private val ALL_VERBS: Set<String> = VERBS_BY_INTENT.values.flatten().toSet()

    private val NO_LEADS = setOf("no", "nope", "nah")
    private val YES_LEADS = setOf("yes", "yep", "yeah", "yup")
    private val FILLER = setOf("ok", "okay", "sure", "um", "uh", "hmm", "right", "fine", "alright", "all right", "maybe")

    /** Filler a reply may open with before its real answer: "ok yes", "oh yes", "um yes". */
    private val LEAD_FILLER = setOf("ok", "okay", "oh", "um", "uh", "hmm", "well")

    // The phrase sets hold text as [clean] leaves it: apostrophes become spaces, so "that's" is "that s".
    private val NO_PHRASES = setOf(
        "no", "nope", "nah", "no thanks", "no thank you", "never mind", "not her", "not him", "not them",
        "wrong", "that's wrong", "thats wrong",
    ).map { clean(it) }.toSet()
    private val YES_PHRASES = setOf(
        "that's right", "thats right", "correct", "that's her", "thats her", "that's him", "that's them",
        // Review r3 item 6: plain go-aheads.
        "go ahead", "do it", "yes yes", "yes thanks", "yes thank you",
    ).map { clean(it) }.toSet()

    /** Replies that are neither a name nor a command: they ask again (review r2, rule 6). */
    private val NOT_A_NAME = setOf(
        "not now", "wait", "wait a sec", "hang on", "go back", "no worries", "yeah right",
    ).map { clean(it) }.toSet()

    /** Words a yes or a no may carry about the person: "yes that's right", "no, her". */
    private val PERSON_WORDS = setOf("her", "him", "them", "that", "s", "is", "right", "correct", "it", "please", "one")

    /** #3054: replies to a question with several names. */
    private val NONE_PHRASES = setOf("neither", "neither one", "neither of them", "none", "none of them", "nobody")
    private val SEVERAL_WORDS = setOf("both", "either", "any", "all", "of", "them", "or", "and", "one")
    private val POSITIONS = listOf("first", "second", "third")

    /** Spellings of one spoken word: speech can write "mom" when the user says "mum" again. */
    private val SAME_WORD = listOf(setOf("mum", "mom", "mam"), setOf("aunt", "auntie", "aunty"), setOf("grandad", "granddad"))
    private val ASKED_LEADS = setOf("my", "the", "i", "meant", "mean")

    /** How many digits of the number a label holds ("Mum ending 5678"). It holds the whole number when those are the same. */
    private const val LABEL_DIGITS = 4
    private val DIGIT_WORDS = mapOf(
        "zero" to "0", "oh" to "0", "o" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4",
        "five" to "5", "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9",
        "nought" to "0", "naught" to "0", "eleven" to "11", "twelve" to "12",
    )
    private val DOUBLE_TIME = Regex("\\b(double [0-9])(?: 0)?([0-9])\\b")
    private val REPEATS = mapOf("double" to 2, "triple" to 3, "treble" to 3)
    private val ENDING_WORDS = setOf("ending", "ends", "end")
    private val THANKS = setOf("thanks", "thank", "you")
    private val AROUND_DIGITS = ENDING_WORDS + setOf(
        "the", "that", "it", "s", "is", "in", "with", "on", "number", "please",
        "i", "meant", "mean",
    )
    private val THE_ONE = Regex("\\b(?:the|that) one\\b")

    /** What may come before an emergency number in a reply: filler, a no or a yes ("oh no, wait, one one one"). */
    private val ANSWER_LEAD = Regex(
        "(?i)^[\\s,.!?…-]*(?:(?:no thanks|no thank you|no|nope|nah|not (?:her|him|them)|wrong|ok|okay|oh|o|um|uh|hmm|well|wait|hang on|hold on|" +
            "sorry|actually|please|thanks|thank you|yes|yep|yeah|yup)\\b[\\s,.!?…-]*)+",
    )

    private val NAME_LEAD = Regex("(?i)^(i\\s+meant|i\\s+mean|call|ring|dial|text|message|email|mail)\\s+")

    /** Whether a router result is a command: it drops an open did-you-mean question and runs (review r2, rule 3). */
    fun isCommandRoute(route: QuickIntentRouter.RouteResult?): Boolean =
        route is QuickIntentRouter.RouteResult.RegexMatch ||
            route is QuickIntentRouter.RouteResult.NeedsSlot ||
            route is QuickIntentRouter.RouteResult.Clauses ||
            (route as? QuickIntentRouter.RouteResult.FallThrough)?.later != null

    /**
     * [reply] is what the user said. [suggestedName] is the name in the question. [question] is the spoken question,
     * so an echo of it is not an answer. [intentName] is the open action, which decides its own verbs. [asked] is the contact
     * the request named ("my mum"), which is no answer to a question with several names.
     */
    fun resolve(
        reply: String,
        suggestedName: String,
        question: String? = null,
        intentName: String = "make_call",
        options: List<ContactChoiceOption> = emptyList(),
        asked: String = "",
    ): Outcome {
        val cleaned = clean(reply)
        if (cleaned.isEmpty() || cleaned in FILLER) return Outcome.AskAgain
        if (question != null && cleaned == clean(question)) return Outcome.AskAgain
        val words = cleaned.split(" ").dropWhile { it in LEAD_FILLER }
        if (words.isEmpty()) return Outcome.AskAgain
        val core = words.joinToString(" ")
        // Review r3 item 7: "don't" and "don't call Mary" are a no.
        if (words.first() == "dont" || words.take(2) == listOf("don", "t")) return Outcome.End
        if (core in NO_PHRASES || words.all { it in NO_LEADS }) return Outcome.End
        // #3054: the end of a number that the question said ("one one one two please") comes before an emergency number.
        // An emergency number with only filler around it ("Oh! 111!") comes before both, whoever has a number ending in 0111.
        if (intentName != "send_email") {
            val verbs = VERBS_BY_INTENT[intentName].orEmpty()
            val answer = ANSWER_LEAD.replaceFirst(reply, "")
            val emergency = emergencyInFiller(clean(answer).split(" "), options, verbs, leadGone = answer != reply)
                ?: emergencyInFiller(cleaned.split(" "), options, verbs, leadGone = false)
            if (emergency != null && intentName == "make_call") return Outcome.NewName(emergency)
            if (emergency == null) {
                digitsOutcome(cleaned, words, options, verbs)?.let { return it }
            } else if (options.isNotEmpty() && words.first() !in NO_LEADS) {
                return Outcome.AskAgain
            }
        }
        // "No, one one one" is the emergency number, not "no" and three person words. The call skill opens the dialler for it.
        if (intentName == "make_call") {
            EmergencyCall.numberIn(ANSWER_LEAD.replaceFirst(reply, ""))?.let { return Outcome.NewName(it) }
        }
        if (core in YES_PHRASES || (words.size == 1 && LockedActionPolicy.isYes(core))) {
            // A yes to several names picks nobody.
            return if (options.isEmpty()) Outcome.UseSuggested else Outcome.AskAgain
        }
        if (core in NOT_A_NAME) return Outcome.AskAgain

        val own = VERBS_BY_INTENT[intentName].orEmpty()
        // Review r3 item 7: a pronoun, or "call her" with a call open, is not a name: it asks again, never looks up.
        if (words.all { it in own || it in PERSON_WORDS }) return Outcome.AskAgain
        // Another action's verb never fills this contact: the question ends, and the reply runs as a new command.
        if (words.any { it in ALL_VERBS && it !in own }) return Outcome.NewCommand

        if (options.isNotEmpty()) return resolveSeveral(words, reply, options, own, asked)

        val suggestedWords = clean(suggestedName).split(" ").toSet()
        val first = words.first()
        val rest = (if (first in NO_LEADS) words.dropWhile { it in NO_LEADS } else words.drop(1)).filter { it !in own }
        return when {
            first in NO_LEADS -> {
                if (rest.all { it in suggestedWords || it in PERSON_WORDS }) {
                    Outcome.End
                } else {
                    Outcome.NewName(nameOnly(remainderAfterFirstWord(reply)))
                }
            }
            first in YES_LEADS -> {
                if (rest.all { it in suggestedWords || it in PERSON_WORDS }) {
                    Outcome.UseSuggested
                } else {
                    Outcome.NewName(nameOnly(remainderAfterFirstWord(reply)))
                }
            }
            // Only the suggested name's words, with no yes: an echo of the question, so it asks again (rule 5).
            words.all { it in suggestedWords } -> Outcome.AskAgain
            else -> Outcome.NewName(nameOnly(reply.trim().trimEnd('.', '!', '?', ',')))
        }
    }

    /**
     * A reply to a question with several names (#3054). It picks a contact only when it fits exactly one of [options]: its whole
     * name, words that only its name has ("Jane"), or its place among the names that were said ("the second one").
     */
    private fun resolveSeveral(
        words: List<String>,
        reply: String,
        options: List<ContactChoiceOption>,
        own: Set<String>,
        asked: String,
    ): Outcome {
        if (words.joinToString(" ") in NONE_PHRASES) return Outcome.End
        // The word that was asked with ("mum", "yes mum", "mum's") fits every name in the question, whatever the labels hold.
        val askedWords = clean(asked).split(" ").filter { it !in ASKED_LEADS }
            .flatMap { word -> SAME_WORD.firstOrNull { word in it } ?: setOf(word) }.toSet()
        val meant = words.filter { it !in YES_LEADS && it !in PERSON_WORDS && it !in LEAD_FILLER && it !in ASKED_LEADS && it !in own }
        if (meant.isNotEmpty() && meant.all { it in askedWords || it.removeSuffix("s") in askedWords }) return Outcome.AskAgain
        val named = options.map { nameWords(it.label) }
        if (words.first() in NO_LEADS) {
            val rest = words.dropWhile { it in NO_LEADS }.filter { it !in own }
            return if (rest.all { word -> word in PERSON_WORDS || named.any { word in it } }) {
                Outcome.End
            } else {
                Outcome.NewName(nameOnly(remainderAfterFirstWord(reply)))
            }
        }
        val name = nameOnly(if (words.first() in YES_LEADS) remainderAfterFirstWord(reply) else reply.replace(TRAILING_PLEASE, ""))
        val said = clean(name).split(" ").filter { it.isNotEmpty() && it !in LEAD_FILLER }
        val whole = options.filter { clean(it.label) == said.joinToString(" ") }
        val fits = whole.ifEmpty { options.filterIndexed { i, _ -> said.isNotEmpty() && named[i].containsAll(said) } }
        if (fits.size == 1) return Outcome.Pick(fits.single())
        if (fits.size > 1) return Outcome.AskAgain
        val position = POSITIONS.indexOf(said.filter { it != "the" && it != "one" }.singleOrNull())
        if (position >= 0) {
            return options.take(CONTACT_CHOICE_SPOKEN).getOrNull(position)?.let { Outcome.Pick(it) } ?: Outcome.AskAgain
        }
        if (said.all { word -> word in SEVERAL_WORDS || word in PERSON_WORDS || named.any { word in it } }) return Outcome.AskAgain
        return Outcome.NewName(name)
    }

    /**
     * A reply that says the digits a label holds ("5678", "the one ending five six seven eight"), or null when it is no such
     * reply. Only an exact match with one label picks; other digits of that length ask again.
     */
    private fun digitsOutcome(
        cleaned: String,
        words: List<String>,
        options: List<ContactChoiceOption>,
        own: Set<String>,
    ): Outcome? {
        val offered = offeredDigits(options)
        if (offered.isEmpty()) return null
        val names = options.map { nameWords(it.name) }
        val refused = words.first() in NO_LEADS
        val said = if (refused) words.dropWhile { it in NO_LEADS } else words
        // A name with a number word in it ("Mum Two") is a name.
        if (said.all { word -> names.any { word in it } }) return null
        val around = AROUND_DIGITS + own + names.flatten()
        // "One" can be a digit or a pronoun ("the one ending 5678"), so each way to read it is tried.
        fun read(text: String): List<String> = listOf(text, THE_ONE.replace(text, " "), text.removeSuffix(" one"))
            .mapNotNull { digitsIn(it.split(" ").filter(String::isNotEmpty), around) }.filter { it.isNotEmpty() }
        val readings = read(said.joinToString(" "))
        // "Oh" can be the digit too, but only a match says so, and never in front of an emergency number.
        val withOh = if (refused || readings.any { EmergencyCall.numberIn(it) != null }) emptyList() else read(cleaned)
        val fits = offered.filter { (_, digits) -> digits in readings || digits in withOh }.map { it.first }
        if (fits.isNotEmpty()) {
            val otherName = said.any { word -> names.any { word in it } && word !in nameWords(fits.first().name) }
            return if (fits.size == 1 && !refused && !otherName) Outcome.Pick(fits.single()) else Outcome.AskAgain
        }
        if (readings.any { EmergencyCall.numberIn(it) != null }) return null
        return Outcome.AskAgain.takeIf { readings.any { it.length == LABEL_DIGITS || (!refused && it.length < LABEL_DIGITS) } }
    }

    /** The options whose label says digits, with those digits. */
    private fun offeredDigits(options: List<ContactChoiceOption>): List<Pair<ContactChoiceOption, String>> = options.mapNotNull { option ->
        val digits = clean(option.label).removePrefix(clean(option.name)).filter { it in '0'..'9' }
        (option to digits).takeIf { digits.length >= LABEL_DIGITS }
    }

    /**
     * The emergency number that is left when filler is taken off the start or the end of [words]: "oh one one one", "111 oh". An
     * "oh" there is not the digit, so this number wins over a contact whose number ends in 0111. "Ending oh one one one" says
     * that it is an ending, so it is not read here. [leadGone] says that filler was already taken off the start.
     */
    private fun emergencyInFiller(words: List<String>, options: List<ContactChoiceOption>, own: Set<String>, leadGone: Boolean): String? {
        if (words.any { it in ENDING_WORDS }) return null
        val around = AROUND_DIGITS + own
        fun filler(word: String) = word == "o" || word in LEAD_FILLER || word in YES_LEADS || word in THANKS || word in around
        val lead = words.takeWhile(::filler).size
        val tail = words.takeLastWhile(::filler).size
        val offered = offeredDigits(options).map { it.second }
        for (from in 0..lead) for (cut in 0..tail) {
            if ((from + cut == 0 && !leadGone) || from + cut >= words.size) continue
            val rest = words.subList(from, words.size - cut)
            val digits = digitsIn(rest, around) ?: continue
            if (digits in offered) continue
            val short = digitsIn(THE_ONE.replace(rest.joinToString(" "), " ").split(" ").filter(String::isNotEmpty), around).orEmpty()
            (EmergencyCall.numberIn(digits) ?: EmergencyCall.numberIn(short))?.let { return it }
        }
        return null
    }

    /** The digits in [words], as figures or as words, or null when a word is neither a digit nor said around one. */
    private fun digitsIn(words: List<String>, around: Set<String>): String? {
        val out = StringBuilder()
        var times = 1
        // The voice normaliser writes "double one one" as "double 1:01" and "double zero zero" as "double 00".
        for (word in DOUBLE_TIME.replace(words.joinToString(" "), "$1 $2").split(" ")) {
            val digits = DIGIT_WORDS[word] ?: word.takeIf { w -> w.all { it in '0'..'9' } }
            when {
                digits != null -> {
                    out.append(digits.repeat(times))
                    times = 1
                }
                word in REPEATS -> times = REPEATS.getValue(word)
                word !in around && word !in YES_LEADS && word !in LEAD_FILLER -> return null
            }
        }
        // An unfinished "triple" is no reading: its "one" was taken as a pronoun.
        return if (times == 1) out.toString() else null
    }

    /** The words of [name], and "jos" beside "jo s" for a name with an apostrophe: speech writes "Jos mum" for "Jo's Mum". */
    private fun nameWords(name: String): Set<String> =
        (clean(name).split(" ") + clean(name.replace(Regex("['’]"), "")).split(" ")).toSet()

    private val FILLER_LEAD = Regex("(?i)^(?:(?:${LEAD_FILLER.joinToString("|")})\\b[\\s,.!?…-]*)+")
    private val FIRST_WORD = Regex("(?i)^(?:(?:${NO_LEADS.joinToString("|")})\\b[\\s,.!?…-]*)+|^\\S+")
    private val TRAILING_PLEASE = Regex("(?i)\\bplease\\b[\\s,.!?]*$")

    /** The spoken name without a lead such as "call" or "I meant": "call Tom Hale" gives "Tom Hale". */
    private fun nameOnly(text: String): String {
        var out = text.trim()
        while (NAME_LEAD.containsMatchIn(out)) out = out.replaceFirst(NAME_LEAD, "")
        return out.trim(' ', ',', '.', '!', '?')
    }

    /** The reply without its opening filler, its first real word (or each "no" of "no no"), its trailing "please", and the punctuation around them. */
    private fun remainderAfterFirstWord(reply: String): String =
        reply.trim()
            .replaceFirst(FILLER_LEAD, "")
            .replaceFirst(FIRST_WORD, "")
            .replace(TRAILING_PLEASE, "")
            .trim(' ', ',', '.', '!', '?')

    /**
     * Accents removed (review r2: "Mārama" and "Marama" are one name), lower case, letters and digits only, single
     * spaces. Apostrophes become spaces, so "that's" is "that s".
     */
    private fun clean(text: String): String {
        val folded = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        return folded.lowercase().replace(Regex("[^\\p{L}\\p{Nd} ]+"), " ").trim().replace(Regex("\\s+"), " ")
    }

    /**
     * What a reply does to the open question (#2980). Chat and Quick Actions both call this, so the expiry, the
     * contact validator and the miss count are the same in both. The caller only maps the step to its own state.
     */
    fun step(
        pending: PendingSlotRequest,
        message: String,
        validationRegistry: SlotValidationRegistry,
        now: LocalDateTime,
    ): ContactChoiceStep {
        val suggested = pending.existingParams[CONTACT_CHOICE_NAME].orEmpty()
        val options = ContactChoiceOption.fromJson(pending.existingParams[CONTACT_CHOICE_OPTIONS])
        val outcome = resolve(message, suggested, pending.promptMessage, pending.intentName, options, pending.existingParams["contact"].orEmpty())
        // Review r3 item 5: an expired question takes a reply other than a yes as a new message, not as an answer.
        val accepts = outcome == Outcome.UseSuggested || outcome is Outcome.Pick
        if (!accepts && expired(pending, now)) return ContactChoiceStep.NewCommand
        return when (outcome) {
            // #3054: a picked contact is bound as a yes binds it. After the expiry the question is asked again, as for a yes.
            is Outcome.Pick -> if (expired(pending, now)) {
                ContactChoiceStep.Reask(restamped(pending.existingParams, now))
            } else {
                ContactChoiceStep.Dial(
                    pending.existingParams - CONTACT_CHOICE_OPTIONS - CONTACT_CHOICE_LIST + outcome.option.params(),
                )
            }
            // A yes after the expiry asks the same question again, stamped now; nothing is dialled on the old yes.
            Outcome.UseSuggested -> if (expired(pending, now)) {
                ContactChoiceStep.Reask(restamped(pending.existingParams, now))
            } else {
                // The bound contact id stays in the params: the intent re-reads that contact before it dials.
                ContactChoiceStep.Dial(pending.existingParams)
            }
            // A different name goes through the contact validator, then is asked for, never dialled (rule 4).
            is Outcome.NewName -> {
                val base = pending.existingParams - CONTACT_CHOICE_ID - CONTACT_CHOICE_NAME - CONTACT_CHOICE_NUMBER -
                    CONTACT_CHOICE_OPTIONS - CONTACT_CHOICE_LIST - CONTACT_CHOICE_ASKED_AT - CONTACT_CHOICE_ASKED_NANOS
                val validation = validationRegistry.validate(
                    intentName = pending.intentName,
                    slotName = "contact",
                    value = outcome.name,
                )
                // The name refused now is kept, so it is never suggested again (review r1 M2). The confirm flag stays
                // on a rejected name too, so the next name, asked for after "Who would you like to call?", still asks (r3 M1).
                val refused = if (suggested.isBlank()) emptyMap() else mapOf(CONTACT_CHOICE_REFUSED to suggested)
                if (validation.isValid) {
                    ContactChoiceStep.NewContact(
                        base + ("contact" to (validation.correctedValue ?: outcome.name)) + refused +
                            (CONTACT_CHOICE_CONFIRM to "true"),
                    )
                } else {
                    ContactChoiceStep.Invalid(
                        base + refused + (CONTACT_CHOICE_CONFIRM to "true"),
                        validation.errorMessage ?: "Please try again.",
                    )
                }
            }
            Outcome.End -> ContactChoiceStep.End
            Outcome.AskAgain -> ContactChoiceStep.Miss
            Outcome.NewCommand -> ContactChoiceStep.NewCommand
        }
    }

    private fun restamped(params: Map<String, String>, now: LocalDateTime): Map<String, String> =
        params + (CONTACT_CHOICE_ASKED_AT to now.toString()) + (CONTACT_CHOICE_ASKED_NANOS to monotonicNanos().toString())

    /**
     * True when the question is older than [CONTACT_CHOICE_EXPIRY] on either clock, or when either age is negative
     * (review r2 M1). The wall clock can jump, and the monotonic clock can pause in deep sleep, so either one is enough.
     */
    fun expired(pending: PendingSlotRequest, now: LocalDateTime): Boolean {
        val limitNanos = CONTACT_CHOICE_EXPIRY.toNanos()
        pending.existingParams[CONTACT_CHOICE_ASKED_NANOS]?.toLongOrNull()?.let { askedNanos ->
            val age = monotonicNanos() - askedNanos
            if (age < 0 || age >= limitNanos) return true
        }
        val askedAt = pending.existingParams[CONTACT_CHOICE_ASKED_AT]
            ?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
        if (askedAt != null) {
            val age = Duration.between(askedAt, now)
            if (age.isNegative || age >= CONTACT_CHOICE_EXPIRY) return true
        }
        return false
    }
}

/** The result of one reply to the did-you-mean question, mapped by the caller to its own state (#2980). */
sealed interface ContactChoiceStep {
    /** Yes, or one of several names picked: dial the bound contact by id. [params] keep the id and name. */
    data class Dial(val params: Map<String, String>) : ContactChoiceStep

    /** Yes after the expiry: ask the same question again. [params] carry the new stamps. */
    data class Reask(val params: Map<String, String>) : ContactChoiceStep

    /** A different name that passed the contact validator. [params] hold it as `contact`, with the confirm flag. */
    data class NewContact(val params: Map<String, String>) : ContactChoiceStep

    /** A new name the validator rejects. [base] has no choice params; [message] is the validator's reason. */
    data class Invalid(val base: Map<String, String>, val message: String) : ContactChoiceStep

    /** A no: the question ends, and nothing is called or sent. */
    data object End : ContactChoiceStep

    /** Not an answer: it counts as a miss. */
    data object Miss : ContactChoiceStep

    /** Another action's words: the question ends, and the reply runs as a new command. */
    data object NewCommand : ContactChoiceStep
}
