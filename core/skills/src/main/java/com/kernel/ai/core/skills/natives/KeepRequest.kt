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
        "\\b(?:if you (?:remembered|saved|stored|kept|noted)|for (?:your|my|future|later) (?:reference|records?|memory|info)|(?:don't|dont) lose|(?:add|commit|save|store) to ${YOUR}memory|update ${YOUR}memory|(?:keep|bear|have) in mind|(?:jot|write|take) down|note to self|" +
            "(?:don't|dont|never|do not) let me forget|help me (?:to )?remember|(?:keep|make|take|have) (?:a )?(?:quick |mental )?(?:record|track|note|hold)(?: of)?|" +
            "h(?:ang|old) on ?to|(?:make|be) sure (?:you |to )?(?:remember|(?:don't|dont|never) forget))\\b",
    )
    private val VERB = Regex("\\b(?:remember(?:ing)?|sav(?:e|ing)|stor(?:e|ing)|not(?:e|ing)|memori[sz](?:e|ing)|record|log|stash|(?:don't|dont|do not|never|not to) forget)\\b")
    private val OFFER_VERB = Regex("\\b(?:remember|save|store|note|record|log|keep)\\b")

    private val BEFORE_VERB = setOf(
        "please", "pls", "plz", "just", "u", "and", "also", "jandal", "ok", "okay", "yes", "yeah", "yep", "yup", "aye", "so", "then", "now", "hey", "hi", "quickly", "actually", "better",
        "gotta", "let's", "lets", "righto", "maybe", "kindly", "mind", "wanna", "sure", "cheers", "but", "or", "go", "mate", "eh", "thanks", "again",
    )
    private val ASKED = setOf("you", "u", "please", "pls", "jandal")
    private val BEFORE_TO = setOf("like", "love", "want", "need", "you", "got", "have", "that", "u", "going", "things", "thing", "one")
    private val NOT_JANDAL = Regex("\\b(?:no need|(?:do|did|have) (?:you|u)|how|why|when|i can|i'll|i will|never|not|cannot|dont|you could have|used)\\b|n't\\b")

    private val SOMEONE_ELSE = Regex("\\b(?:tell|ask|text|remind|let|get|message|email|make)(?!') (?!sure\\b)\\S+(?: \\S+){0,4}$")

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
        val same = KEEP_PHRASE.replace(WANT_KEPT.replace(KEEP_THAT.replace(text, "remember $1"), "remember that"), "remember")
        return same.split(SPLIT).map { LEADING.replace(it.trim(), "") }.filter { it.isNotEmpty() }
    }

    fun mayAsk(text: String): Boolean = clauses(text).any { of(it) != Target.OTHER }

    /** What the user asks Jandal to keep in [clause]. */
    fun of(clause: String): Target = VERB.findAll(clause).filter { isRequest(clause, it) }
        .map { target(clause.substring(it.range.last + 1), it.value) }.firstOrNull { it != Target.OTHER } ?: Target.OTHER

    /** What Jandal offers to keep in [clause], a clause of a question. */
    fun ofOffer(clause: String): Target = OFFER_VERB.find(clause)?.let { target(clause.substring(it.range.last + 1), it.value) } ?: Target.OTHER

    private fun isRequest(clause: String, verb: MatchResult): Boolean {
        val lead = clause.substring(0, verb.range.first).trim()
        if (lead.isEmpty()) return true
        if (NOT_JANDAL.containsMatchIn(lead)) return false
        val words = lead.split(' ')
        // "Can you tell Mum to save it": Mum keeps it, not Jandal.
        if (SOMEONE_ELSE.containsMatchIn(lead)) return false
        // "Can you please try to remember", "are you able to remember".
        if (words.any { it in ASKED }) return true
        val before = words.getOrNull(words.size - 2)
        return when (val last = words.last()) {
            "to" -> before in BEFORE_TO
            // "The gate code is 4821 remember it": "that" is the value, so the request starts here.
            "that", "it" -> true
            else -> last in BEFORE_VERB
        }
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
