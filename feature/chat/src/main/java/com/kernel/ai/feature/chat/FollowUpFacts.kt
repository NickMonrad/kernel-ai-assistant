package com.kernel.ai.feature.chat

import com.kernel.ai.core.memory.repository.MemorySearchResult

/**
 * What decides whether a found fact goes in front of [question], or null when every found fact does: on a first question,
 * for a question that does not point back, and for one about the user, food, medicine or safety (#3401). Without it, "When was she born?" after a question about a writer came
 * with a saved fact about the user's sister, and the smaller model answered about her or asked who was meant.
 * A fact too many is better than a lost one: "Can I eat it?" shares no word with "allergic to shellfish".
 */
internal fun followUpFactFilter(question: String, lastExchange: List<String>, userName: String?): ((MemorySearchResult) -> Boolean)? {
    if (lastExchange.isEmpty() || !pointsBack(question) || needsAllFacts(question)) return null
    val chatWords = contentWords((lastExchange + question).joinToString("\n"), userName)
    return { fact -> fitsFollowUp(fact, chatWords, userName) }
}

/**
 * True when a found [fact] shares a name or a content word with [chatWords], the words of the question and of the last
 * exchange (#3401). A user fact is compared by its whole text, an NZ entry by its title only: its long text shares an
 * everyday word with almost any chat. This only leaves facts out of one prompt. It does not decide who or what the
 * question is about, and nothing is removed from storage.
 */
internal fun fitsFollowUp(fact: MemorySearchResult, chatWords: Set<String>, userName: String?): Boolean =
    contentWords(fact.term.ifBlank { fact.content }, userName).any { it in chatWords }

/**
 * The words of [text] that say what it is about, in one form for comparing: lower case, no macrons, no possessive or
 * plural "s". Everyday words, numbers, single letters and the words of [userName] are left out, because most saved facts
 * start with the user's name.
 */
internal fun contentWords(text: String, userName: String?): Set<String> {
    val own = userName?.let(::plainWords).orEmpty().map(::singular).toSet()
    return plainWords(text).filter { it !in EVERYDAY_WORDS }.map(::singular).filterTo(mutableSetOf()) { it !in own && it !in EVERYDAY_WORDS }
}

private fun plainWords(text: String): List<String> =
    WORD_REGEX.findAll(stripMacrons(text).lowercase().replace('’', '\''))
        .map { it.value.removeSuffix("'").removeSuffix("'s") }
        .filter { word -> word.length > 1 && word.any(Char::isLetter) }
        .toList()

/** "dogs" and "dog" in one form. Only for comparing: "Paris" loses its "s" on both sides. */
private fun singular(word: String): String =
    if (word.length >= MIN_PLURAL_CHARS && word.endsWith('s') && !word.endsWith("ss")) word.dropLast(1) else word

private const val MIN_PLURAL_CHARS = 4
private val WORD_REGEX = Regex("""[\p{L}\p{N}]+(?:'[\p{L}]+)*'?""")

/** Words that say nothing about the subject. "Will" and "May" are not here, because they are names too. */
private val EVERYDAY_WORDS = (
    "a an the and or but so if of in on at to for from with without about by as into out up down off over under near after before " +
        "is are was were be been being am do does did done have has had can could would shall should might must " +
        "i me my mine we us our you your he him his she her it its they them their this that these those there here " +
        "what who whom whose when where which why how not no yes ok okay please thank sorry sure well also just only very really " +
        "too much many more most some any all both each every other another same such than then now still ever never again " +
        "i'm i've i'd i'll you're you've you'll he'd he'll she'd she'll we're we've they're they've don't doesn't didn't isn't aren't " +
        "wasn't weren't can't couldn't won't wouldn't haven't hasn't hadn't let " +
        "live lived living work worked working born die died go goe going went gone come came get got getting give gave take took make made " +
        "say said tell told ask asked know knew known think thought want wanted need needed like liked love loved see saw look looked " +
        "find found use used call called name named keep kept put help mean try " +
        "user people person man woman thing place time day week month year today tomorrow yesterday old new good great big small long first last " +
        "one two three lot bit kind way part fact info information memory question answer " +
        "kia ora morena hello hi hey jandal zealand"
    ).split(' ').toSet()

private val FOOD_OR_SAFETY_REGEX = Regex("""\b(?:eat|drink|safe|allergic|allergy|allergies)\b|\b(?:can|could)\b.*\b(?:have|take)\b""")
private val FIRST_PERSON_REGEX = Regex("""\b(?:i|me|my|mine|we|us|our|ours)\b""")

private val REFERENCE_REGEX = Regex("""\b(?:it|this|that|these|those|they|them|he|him|she|her)\b""")

/** Eating, drinking, medicine or safety, for anyone ("can she have it"): what a person may not have must reach the model. */
internal fun isAboutFoodOrSafety(text: String): Boolean = FOOD_OR_SAFETY_REGEX.containsMatchIn(text.lowercase())

/**
 * A short food, medicine or safety question about something said before: "can I eat it", "is this safe". It gets the found
 * facts and a copy of the last exchange: with the facts in front of it, the smaller model lost what "it" was (#3401).
 */
internal fun refersToFoodOrSafety(text: String): Boolean =
    text.length <= MAX_FOLLOW_UP_CHARS && isAboutFoodOrSafety(text) && REFERENCE_REGEX.containsMatchIn(text.lowercase())

private fun needsAllFacts(question: String): Boolean =
    isAboutFoodOrSafety(question) || FIRST_PERSON_REGEX.containsMatchIn(question.lowercase())

private const val MAX_FOLLOW_UP_CHARS = 80
private val QUESTION_OPENING_REGEX = Regex(
    """^(?:(?:and|so|but|ok|okay)\s+)?(?:what|who|how|why|when|where|which|is|are|was|were|do|does|did|has|have|had|can|could|will|would)(?:'s)?\b""",
)
private val PRONOUN_REGEX = Regex("""\b(?:he|she|him|her|his|hers|it|its|they|them|their)\b""")

/** "there" as a place: the last word, or before a time. */
private val PLACE_THERE_REGEX = Regex("""(?:^|\s)(\S+)\s+there(?:\s+(?:in|at|during|now|today|these\s+days)\b.*)?$""")

/** Words before "there" that make it "there is": "how many planets are there". */
private val EXISTS_WORDS = setOf("is", "are", "was", "were", "be", "been")

/** A short question that points at something said before: "how many people live there", "when was she born". */
internal fun pointsBack(text: String): Boolean {
    val lower = text.lowercase().replace('’', '\'').trim().trimEnd('?', '!', '.', ' ')
    if (lower.length > MAX_FOLLOW_UP_CHARS || !QUESTION_OPENING_REGEX.containsMatchIn(lower)) return false
    if (PRONOUN_REGEX.containsMatchIn(lower)) return true
    val before = PLACE_THERE_REGEX.find(lower)?.groupValues?.get(1) ?: return false
    return before !in EXISTS_WORDS
}
