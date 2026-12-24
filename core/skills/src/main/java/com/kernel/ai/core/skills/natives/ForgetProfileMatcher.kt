package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.profile.ProfileSentence
import com.kernel.ai.core.memory.profile.ProfileText
import com.kernel.ai.core.memory.profile.UserProfileParser
import com.kernel.ai.core.memory.profile.UserProfileYaml
import com.kernel.ai.core.memory.repository.ForgetProfileEdit

/**
 * Finds the profile sentences that a forget may remove (#3009): only one that says just the forgotten fact, about the user or
 * theirs. When in doubt the sentence stays, and the reply says that the profile still mentions it.
 */
object ForgetProfileMatcher {

    /** The sentences of [profile] that say one of [facts] and nothing else. */
    fun sentencesSaying(profile: String, facts: List<String>, name: ForgetUserName): List<ProfileSentence> {
        if (profile.isBlank()) return emptyList()
        val wanted = facts.map { statement(it, name) }.filter { it.size >= MIN_WORDS }
        return ProfileText.sentences(profile).filter { s ->
            isUsersOwn(s) && statement(s.text, name).let { said -> said.any { it in SELF } && said.none { it in OTHERS } && wanted.any { isSame(it, said) } }
        }
    }

    /**
     * "I have a dog called Biscuit" for "I'm Nick, I live in Dunedin and have a dog called Biscuit": the later verbs of an "I"
     * sentence, each with its subject. Only to say that the profile still mentions a fact, never to remove one.
     */
    fun sharedSubjectClauses(profile: String): List<String> = ForgetMemoryMatcher.sentenceParts(profile).flatMap { sentence ->
        var isAboutMe = false
        sentence.split(JOINT).mapNotNull { part ->
            val first = part.trim().substringBefore(' ').lowercase().replace('\u2019', '\'')
            if (first in LATER_VERBS) return@mapNotNull if (isAboutMe) "I ${part.trim()}" else null
            isAboutMe = first.substringBefore('\'') == "i"
            null
        }
    }

    /** A plain sentence: no question, quote or bracket, not under a label such as "My flatmate:", and not taken back by the next one. */
    private fun isUsersOwn(sentence: ProfileSentence): Boolean =
        !sentence.isEnclosed && !sentence.isTakenBack && PLAIN.matches(sentence.text) &&
            sentence.label.orEmpty().lowercase().split(' ').all { it.isEmpty() || it in ABOUT_ME }

    /**
     * [text] as a list of words to compare one by one, in order. The user is "i" and "my" whatever they are called, "am",
     * "are" and "is" are one word, and "I have a dog called", "my dog's name is" and "my dog is called" are the same.
     * Everything else stays, so "about to be a vegetarian", "used to live" and "you like tea" are other statements.
     */
    private fun statement(text: String, name: ForgetUserName): List<String> {
        val spoken = name.shorten(text).replace('\u2019', '\'').lowercase().split(SPACES)
            .map { w -> w.trim { !it.isLetterOrDigit() } }.filter { it.isNotEmpty() }
        val words = (if (spoken.firstOrNull() == "that") spoken.drop(1) else spoken).flatMap { expand(it, name) }.filter { it !in SMALL }
        val joined = words.filterIndexed { i, w ->
            !(w == BE && (words.getOrNull(i - 1) == CALLED || words.getOrNull(i + 1) == CALLED)) && !(w == "got" && words.getOrNull(i - 1) == HAVE)
        }
        return if (joined.take(2) == listOf("i", HAVE) && CALLED in joined) listOf("my") + joined.drop(2) else joined
    }

    private fun expand(word: String, name: ForgetUserName): List<String> {
        fun isUser(w: String) = w == "user" || w == "me" || ForgetText.stem(w) in name.stems
        NO_APOSTROPHE[word]?.let { return it }
        val base = word.substringBefore('\'')
        return when {
            isUser(word) -> listOf("i")
            word == "our" -> listOf("my")
            word in setOf("am", "is", "are") -> listOf(BE)
            word == "has" -> listOf(HAVE)
            word == "named" || word == "name" -> listOf(CALLED)
            word.endsWith("n't") -> listOf(word.dropLast(3), "not")
            word.endsWith("'m") || word.endsWith("'re") -> listOf(base, BE)
            word.endsWith("'ve") -> listOf(base, HAVE)
            word.endsWith("'s") -> listOf(if (isUser(base)) "my" else base)
            else -> listOf(word)
        }
    }

    private fun isSame(a: List<String>, b: List<String>) = a.size == b.size && a.indices.all { isSame(a[it], b[it]) }

    /** The same word, or "live" and "lives", "teach" and "teaches". Not "lived": that is another statement. */
    private fun isSame(a: String, b: String) = a == b || a == b + "s" || b == a + "s" || a == b + "es" || b == a + "es"

    fun edit(profile: String, sentences: List<ProfileSentence>, name: ForgetUserName): ForgetProfileEdit {
        val newText = ProfileText.without(profile, sentences)
        return ForgetProfileEdit(profile, sentences) { without(it, sentences.map { s -> s.text }, newText, name) }
    }

    /**
     * [profile] has every word that tells one of [facts], or the name it gives, in one sentence: "Location: Gore", "tea/coffee".
     * It may be about something else, so the reply only says that the profile may still mention the fact.
     */
    fun mayMention(profile: String, facts: List<String>, name: ForgetUserName): Boolean {
        val sentences = ProfileText.sentences(profile).map { ForgetText(name.shorten(it.text)) }
        return facts.map { ForgetText(name.shorten(it)) }.any { fact ->
            val told = (fact.bare - name.stems).let { all -> (all - ForgetSummaryMatcher.GENERIC).ifEmpty { all } }
            sentences.any { s ->
                fun has(word: String) = s.content.any { ForgetText.sameWord(it, word) }
                (told.isNotEmpty() && told.all(::has)) || (fact.givenName.isNotEmpty() && fact.givenName.all(::has))
            }
        }
    }

    /**
     * [structure] without what the [removed] sentences put in it. The values may be reworded by the model that parsed the
     * profile, so they are not matched as sentences. A value goes when:
     * - it has a word that only the removed sentences had: it can have come from nowhere else;
     * - or all its words are in the removed sentences, and no sentence that stays has them all.
     * All other values stay as they are. When a value that goes has a word of its own, it may hold another fact ("lives in
     * Dunedin with a dog called Biscuit"). Then the lines of [newText] become the facts, so the prompt has all that is left, and only
     * the name stays apart: the regex parser cannot read every name again ("I'm Māia", "I'm Zoë").
     */
    internal fun without(structure: UserProfileYaml, removed: List<String>, newText: String, name: ForgetUserName): UserProfileYaml {
        fun wordsOf(text: String) = ForgetText(name.shorten(text)).bare - name.stems
        fun Set<String>.hasWord(word: String) = any { ForgetText.sameWord(it, word) }
        val gone = removed.flatMapTo(HashSet(), ::wordsOf)
        val left = ProfileText.sentences(newText).map { wordsOf(it.text) }
        val onlyThere = (gone - ForgetSummaryMatcher.GENERIC).filterTo(HashSet()) { w -> left.none { it.hasWord(w) } }
        var losesMore = false
        fun goes(value: String, isStillSaid: (Set<String>) -> Boolean): Boolean {
            val words = wordsOf(value)
            val goes = words.any { onlyThere.hasWord(it) } || (words.isNotEmpty() && words.all { gone.hasWord(it) } && !isStillSaid(words))
            if (goes && (words - ForgetSummaryMatcher.GENERIC).any { !gone.hasWord(it) }) losesMore = true
            return goes
        }
        fun List<String>.kept() = filterNot { v -> goes(v) { words -> left.any { l -> words.all { l.hasWord(it) } } } }
        // One field says what the value is: "location: Dunedin" is not backed by "I work in Dunedin", so the text is read again.
        val parsed = UserProfileParser.parse(newText)
        fun String?.keptAs(field: String?) = this?.takeUnless { v -> goes(v) { field != null && wordsOf(field).let { f -> it.all { w -> f.hasWord(w) } } } }
        fun givesName(sentence: String) = ForgetText(name.shorten(sentence)).let { it.givesUserName(name.stems, name.stems) || it.introduces(name.stems) }
        val isNameGone = removed.any(::givesName) && ProfileText.sentences(newText).none { givesName(it.text) }
        val kept = structure.copy(
            name = structure.name?.takeUnless { isNameGone },
            role = structure.role.keptAs(parsed.role),
            location = structure.location.keptAs(parsed.location),
            environment = structure.environment.kept(),
            context = structure.context.kept(),
            rules = structure.rules.kept(),
            facts = structure.facts.kept(),
        )
        if (!losesMore) return kept
        return UserProfileYaml(name = kept.name, facts = newText.lines().map { it.trim() }.filter { it.isNotEmpty() })
    }

    private const val BE = "be"
    private const val HAVE = "have"
    private const val CALLED = "called"

    /** "I like tea": a subject, a verb and what it is about. */
    private const val MIN_WORDS = 3
    private val JOINT = Regex(",\\s*(?:and\\s+|but\\s+)?|\\s+(?:and|but)\\s+", RegexOption.IGNORE_CASE)
    private val LATER_VERBS = setOf(
        "am", "have", "live", "work", "like", "love", "enjoy", "hate", "prefer", "own", "drive", "play", "eat", "take", "study", "teach",
        "speak", "use", "don't", "can't",
    )
    private val SPACES = Regex("\\s+")
    private val PLAIN = Regex("[\\p{L}\\p{M}\\p{N}\\s,.!'\u2019-]+")
    private val SMALL = setOf("a", "an", "the", "do", "does")
    private val SELF = setOf("i", "my", "we")
    private val OTHERS = setOf(
        "he", "she", "they", "it", "him", "her", "them", "his", "their", "its", "you", "your", "this", "that", "these", "those",
    )
    private val ABOUT_ME = setOf("about", "me", "myself", "my", "profile", "bio", "facts", "personal", "general", "info", "details")
    private val NO_APOSTROPHE = mapOf(
        "im" to listOf("i", BE), "ive" to listOf("i", HAVE), "dont" to listOf("do", "not"), "doesnt" to listOf("does", "not"),
        "cant" to listOf("can", "not"), "can't" to listOf("can", "not"), "cannot" to listOf("can", "not"), "isnt" to listOf(BE, "not"),
        "isn't" to listOf(BE, "not"), "aren't" to listOf(BE, "not"), "won't" to listOf("will", "not"),
    )
}
