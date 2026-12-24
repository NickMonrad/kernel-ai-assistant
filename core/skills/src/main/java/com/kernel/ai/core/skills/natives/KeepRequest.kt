package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.RouterClauses

/**
 * Does a clause ask Jandal to keep a secret (#2981)? It reads lower-case text in which "that" stands for the secret and its name, so
 * "store my gate code 4821" is "store that". A clear request counts whatever follows it ("remember that for the weekend"); it does not
 * count when it names something else ("save that photo") or when someone else keeps it ("so she can save it").
 */
internal object KeepRequest {

    /** [SECRET]: keep that, or no object at all. [OPEN]: keep a fact of its own, which a list of facts can go on from. */
    enum class Target { SECRET, OPEN, OTHER }

    // Checked on the phone's ICU engine too: SavedMemoryGroundingDeviceTest.
    private const val OBJECT = "(that|this|it|them|these|those)(?: (?:both|all))?"
    private const val YOUR = "(?:(?:your|the|my|our) )?"

    /** Other words for "remember that". */
    private val KEEP_THAT = Regex(
        "\\b(?:keep|put|add|update|commit|log|stick|pop|file|write|jot|get|take|hold|bear|enter) $OBJECT " +
            "(?:down|away|safe|handy|somewhere|for (?:me|us|later|now|next|when|the|future|reference)\\b|" +
            "(?:safe |handy )?(?:on|in|to|into) $YOUR(?:files?|records?|mind|memory|memories|brain|notes?|head|books?|what you know)\\b)",
    )
    private val WANT_KEPT = Regex(
        "\\b(?:(?:i|we|i'd|we'd) )?(?:want|need|like|have|get) $OBJECT (?:saved|remembered|stored|kept|noted|recorded)\\b|\\b(?:learn|know) $OBJECT (?:off )?by heart\\b",
    )
    private val KEEP_PHRASE = Regex(
        "\\b(?:(?:(?:i|we|i'd|we'd) )?(?:want|need|like) (?:you|u) to (?:know|learn)|if you (?:remembered|saved|stored|kept|noted)|for (?:your|my|future|later) (?:reference|records?|memory|info)|(?:don't|dont) lose|(?:add|commit|save|store) to ${YOUR}memory|update ${YOUR}memory|(?:keep|bear|have) in mind|(?:jot|write|take) down|note to self|" +
            "(?:don't|dont|never|do not) let me forget|help me (?:to )?remember|(?:keep|make|take|have) (?:a )?(?:quick |mental )?(?:record|track|note|hold)(?: of)?|" +
            "h(?:ang|old) on ?to|(?:make|be) sure (?:you |to )?(?:remember|(?:don't|dont|never) forget))\\b",
    )
    private val VERB = Regex("\\b(?:remember(?:ing)?|sav(?:e|ing)|stor(?:e|ing)|not(?:e|ing)|memori[sz](?:e|ing)|record|log|stash|(?:don't|dont|do not|never|not to) (?:you |u )?(?:ever )?forget)\\b")
    private val OFFER_VERB = Regex("\\b(?:remember|save|store|note|record|log|keep)\\b")

    private val BEFORE_VERB = setOf(
        "please", "pls", "plz", "just", "u", "and", "also", "jandal", "ok", "okay", "yes", "yeah", "yep", "yup", "aye", "so", "then", "now", "hey", "hi", "quickly", "actually", "better",
        "gotta", "let's", "lets", "righto", "maybe", "kindly", "mind", "wanna", "sure", "cheers", "but", "or", "go", "mate", "eh", "thanks", "again",
    )
    private val BEFORE_TO = setOf("like", "love", "want", "need", "you", "got", "have", "that", "u", "going", "things", "thing", "one")
    // These read only the words directly before the verb: speech has no full stops, so a "not" or "how" further back is another sentence.
    private const val LINKS = "(?: (?:want|need|have|like|got|going|able|you|u|to|even|ever|really|actually|always|please|just|be))*$"
    private const val ADVERBS = "(?: (?:please|pls|plz|just|also|quickly|kindly|maybe|always|possibly|still|already|even|actually|really|easily|best|probably|ever|now|then|try to|be able to|have to|need to))*$"
    private val DIRECT_NOT = Regex("(?:n't|\\b(?:dont|not|cannot|never|no need|used))$LINKS")
    private val DIRECT_QUESTION = Regex("\\b(?:how|why|where|when|who|what)(?: (?:do|did|does|can|could|should|would|will|i|you|u|we|they|he|she|to|else))+$ADVERBS")
    private val PAST_QUESTION = Regex("\\b(?:do|did|have|had) (?:you|u)$ADVERBS")
    private val DIRECT_ASK = Regex("(?:(?<!\\bto )\\b(?:please|pls|plz|jandal)|\\b(?:can|could|will|would) (?:you|u))$ADVERBS")
    private val SOMEONE = Regex(
        "(?:\\b(?:i|we|he|she|they|who|people|everyone|everybody|someone|nobody)|(?<!\\byou )\\b(?:can|could|will|would|might|may|should|must|have|has|had)|(?:i|we|he|she|they|who)'(?:ll|d|ve)|" +
            "^(?:can|could|will|would|might|may|should|must|did|does) (?!you\\b)(?:my |our |the )?\\S+)$ADVERBS",
    )
    /** The most characters read on each side of the verb, so that a long message without full stops stays cheap. */
    private const val NEAR = 200
    private val REQUEST_AFTER = setOf("you", "should", "must", "that", "it")
    private val CLEAR_VERB = Regex("^(?:remember|save|memori)|forget$")
    private val NOT_AFTER = setOf("the", "a", "an", "my", "your", "our", "his", "her", "their")
    private val YOU_AT = Regex("\\b(?:you|u) (?:\\S+ ){0,3}(?:able|try|trying)$")

    private val SOMEONE_ELSE = Regex("\\b(?:tell|ask|text|remind|get|message|email)(?: \\S+){1,2} to$ADVERBS|\\b(?:let|make)(?!') (?!sure\\b)\\S+(?: \\S+)?$")

    private val POINTERS = setOf("that", "this", "it", "them", "these", "those", "both", "everything")
    private val SAME_THING = setOf("details", "detail", "following", "info", "information", "ones", "one", "bit", "lot", "facts", "fact", "code", "codes", "number", "numbers", "password", "passwords", "pin", "things")
    private val OTHER_THINGS = setOf(
        "recipe", "recipes", "photo", "photos", "picture", "pictures", "pic", "song", "songs", "link", "address", "date", "contact", "list", "message", "text", "email", "article", "video", "place",
        "location", "event", "playlist", "book", "movie", "film", "show", "idea", "answer", "money", "file", "page", "story", "joke", "restaurant", "cafe", "track", "album", "podcast", "timer", "alarm",
        "game", "time", "day", "name", "reminder", "appointment", "plan", "tip", "advice", "conversation", "image", "document", "website", "chat", "thread", "draft",
    )
    private val SUBJECTS = setOf("i", "he", "she", "they", "we", "you", "my", "our", "his", "her", "their", "your", "there's", "there")
    private val SOME = setOf("a", "some", "few", "two", "three", "couple")
    private val ARTICLES = setOf("the", "a", "an")
    private val CONTRACTION = Regex("(?:i|we|he|she|they|you)'(?:m|re|ve|s|d|ll)|\\p{L}+'s")
    private val QUESTION = setOf("when", "if", "who", "why", "what", "where", "how", "which")
    private val TALK = setOf(
        "please", "pls", "thanks", "thank", "you", "jandal", "eh", "mate", "ok", "cheers", "ta", "for", "me", "later", "now", "too", "will", "would", "bro", "aye", "yeah", "down", "away", "always",
        "to", "in", "on", "your", "memory", "mind", "again", "as", "well", "u", "could", "can", "tho", "though", "somewhere",
    )
    private val SPLIT = Regex("[,.;!?:]+\\s*|\\s+(?:and|but|so|then|because|cos|since|or)(?=\\s)")
    private val LEADING = Regex("^(?:(?:and|but|so|then|because|cos|since|or|also)\\s+)+")

    /** The clauses of [text], with every way to say "remember" as that word. */
    fun clauses(text: String): List<String> {
        return asRemember(text).split(SPLIT).map { LEADING.replace(it.trim(), "") }.filter { it.isNotEmpty() }
    }

    private fun asRemember(text: String) = KEEP_PHRASE.replace(WANT_KEPT.replace(KEEP_THAT.replace(text, "remember $1"), "remember that"), "remember")

    /** A request in a sentence, with the user's own words before and after it. Null words could not be told from the request (#3135). */
    class Found(val target: Target, val before: String?, val after: String?)

    private val REPORTED = Regex("(?:\\b(?:says?|said|saying|goes|reads|wrote|(?:told|tell(?:s|ing)?|asked|remind(?:s|ed|ing)) (?:me|us|him|her|them))[\\s,:]*|[\"\u201c]\\s*)$")
    private val LABEL = Regex("^(?: (?:this|that|it|these))?(?: (?:down|please|for (?:me|later)|(?:in|to) (?:your )?memory))?\\s?:")
    private val BREAK = Regex("[,;:\u2013\u2014]\\s*")

    /** The first request in [sentence] to keep a fact. Unlike [of] it does not count one that is only reported: "Mum says keep that in mind". */
    fun find(sentence: String): Found? {
        val lower = sentence.lowercase(java.util.Locale.ROOT).replace('\u2019', '\'')
        val same = asRemember(lower)
        for (verb in VERB.findAll(same)) {
            val lead = same.substring(0, verb.range.first)
            val from = BREAK.findAll(lead).lastOrNull()?.let { it.range.last + 1 } ?: 0
            if (REPORTED.containsMatchIn(lead) || !isRequest(lead.substring(from), verb.value)) continue
            val rest = same.substring(verb.range.last + 1)
            val isLabel = LABEL.containsMatchIn(rest)
            val target = if (isLabel) Target.OPEN else target(rest.trim(' ', ',').substringBefore(',').trimEnd('.', '!', '?').take(NEAR), verb.value)
            if (target == Target.OTHER) continue
            val isSame = lower.length == sentence.length
            return Found(target, sentence.take(lead.length).takeIf { isSame && lower.startsWith(lead) }, after(rest, lower, sentence).takeIf { isSame })
        }
        return null
    }

    /** The words after the request. "Keep that in mind" was read as "remember that", so its "that" is not where [rest] has it. */
    private fun after(rest: String, lower: String, sentence: String): String? =
        listOf(LABEL.replace(rest, ""), rest, THAT_FIRST.replace(rest, "")).firstOrNull(lower::endsWith)?.let { sentence.takeLast(it.length) }

    private val THAT_FIRST = Regex("^ $OBJECT\\b")

    fun mayAsk(text: String): Boolean = clauses(text).any { of(it) != Target.OTHER }

    /** What the user asks Jandal to keep in [clause]. */
    fun of(clause: String): Target = VERB.findAll(clause).filter { isRequest(clause.substring(0, it.range.first), it.value) }
        .map { target(clause.substring(it.range.last + 1).take(NEAR), it.value) }.firstOrNull { it != Target.OTHER } ?: Target.OTHER

    /** What Jandal offers to keep in [clause], a clause of a question. */
    fun ofOffer(clause: String): Target = OFFER_VERB.find(clause)?.let { target(clause.substring(it.range.last + 1), it.value) } ?: Target.OTHER

    private fun isRequest(before: String, verb: String): Boolean {
        val lead = before.takeLast(NEAR).trim()
        if (lead.isEmpty()) return true
        if (DIRECT_NOT.containsMatchIn(lead) || DIRECT_QUESTION.containsMatchIn(lead) || PAST_QUESTION.containsMatchIn(lead)) return false
        if (DIRECT_ASK.containsMatchIn(lead)) return true
        // "Can you tell Mum to save it": Mum keeps it, not Jandal.
        if (SOMEONE_ELSE.containsMatchIn(lead) || SOMEONE.containsMatchIn(lead)) return false
        val words = lead.split(' ')
        val last = words.last()
        if (last == "to") return words.getOrNull(words.size - 2) in BEFORE_TO || YOU_AT.containsMatchIn(lead.removeSuffix(" to"))
        // "Mum won't be home remember the gate code": any other word ends the sentence before. "The record store" does not.
        return last in BEFORE_VERB || last in REQUEST_AFTER || (CLEAR_VERB.containsMatchIn(verb) && last !in NOT_AFTER)
    }

    private fun target(after: String, verb: String): Target {
        val words = after.trim().split(' ').filter { it.isNotEmpty() }.dropWhile { it in setOf("down", "me", "please", "also", "the", "of") && it != after.trim() }
        val first = words.firstOrNull() ?: return Target.SECRET
        if (words.all { it in TALK }) return Target.SECRET
        if (first == "to" || first in QUESTION) return Target.OTHER
        if (first in POINTERS) {
            val rest = words.drop(1)
            val next = rest.firstOrNull()
            return when {
                next == null || next in POINTERS || next in SAME_THING || next == "is" -> Target.SECRET
                first in setOf("it", "them", "both") -> Target.SECRET
                next in OTHER_THINGS -> Target.OTHER
                isFact(rest.joinToString(" ")) || next in ARTICLES && rest.size > 2 || (next in SUBJECTS && rest.size > 1 && !(next == "you" && "please" in rest)) || CONTRACTION.matches(next) -> Target.OPEN
                else -> Target.SECRET
            }
        }
        if (first in SAME_THING || "that" in words || (first in SOME && words.take(4).any { it in SAME_THING })) return Target.SECRET
        return if (verb.startsWith("remember") || verb.endsWith("forget")) Target.OPEN else Target.OTHER
    }

    /** A fact of its own, which a later "remember that" is about. "It's important" is still about the secret. */
    fun isFact(clause: String): Boolean {
        if (of(clause) == Target.SECRET) return false
        if (SaveThat.statement(clause) != null) return true
        val words = SavedMemoryText.words(clause).map { it.norm }
        if (words.size < 2 || words[0] in setOf("it", "it's", "that", "that's", "this")) return false
        return RouterClauses.isStatement(clause.trim()) || (words.size > 2 && (words[0] in SUBJECTS || SavedMemoryText.looksLikeVerb(words[1])))
    }

    private val ACCEPT = Regex(
        "^(?:oh |ok |okay |hey )?(?:yes|yeah|yep|yup|ya|yea|aye|sure|ok|okay|please|absolutely|definitely|course|of course|go on|go ahead|go for it|do it|do that|do so|sounds good|sounds great|good idea|great|perfect|" +
            "if you don't mind|that'd be|that would be|that works|why not|if you (?:can|could|would|want|like)|might as well|cheers|ta|thanks|sweet|righto|choice|both|all of (?:it|them))\\b",
    )
    private val DECLINE = Regex("\\b(?:no|nope|nah|not|don't|dont|never|stop|cancel)\\b")

    private val DO_IT = Regex("(?<!don't |dont |not )\\b(?:do it|go for it)\\b|\\bwhy not\\b|\\bdon't mind\\b")

    /** "Yes please", "go on then". */
    fun accepts(text: String): Boolean = ACCEPT.containsMatchIn(text.trim()) && (DO_IT.containsMatchIn(text) || !DECLINE.containsMatchIn(text))
}
