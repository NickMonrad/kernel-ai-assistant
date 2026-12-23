package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.natives.KeepRequest.Target
import java.util.Locale

/**
 * The fact in a message that asks to keep it: "she's allergic to nuts, keep that in mind" (#3135). Used when the model did not
 * save it. It is the user's own statement, with "she" replaced by the one person or thing that was named just before.
 */
internal object AskedFact {

    sealed interface Reading {
        /** The message does not ask Jandal to keep anything. */
        data object NotAsked : Reading

        /** It asks, but the fact or who it is about is not clear. */
        data object Unclear : Reading

        /** "Save that" and nothing else: the fact is the message before. */
        data object Before : Reading
        data class Fact(val text: String) : Reading
    }

    /** What was said just before: the user's last message and Jandal's answer to it, or null when there is none that may be used. */
    class Context(val userMessage: String?, val answer: String?, val userName: String?)

    // Checked on the phone's ICU engine too: SavedMemoryGroundingDeviceTest.
    private val SENTENCE = Regex("(?<=[.!?])\\s+|\\n+")
    private val JOKE = Regex("\\b(?:lol|(?:ha){2,}h?|hehe|jk|lmao|rofl|(?:just|only) (?:kidding|joking))\\b|[😂🤣😜😉]", RegexOption.IGNORE_CASE)
    private val BEFORE_ASK = Regex(
        "(?:[\\s,;:\u2013\u2014-]|\\b(?:so|and|also|but|then|please|pls|plz|just|ok|okay|jandal|(?:can|could|will|would) you|i(?:'d like| want| need) you to|you (?:should|must)|to)$)+$",
        RegexOption.IGNORE_CASE,
    )
    private val AFTER_ASK = Regex("^(?:[\\s,;:\u2013\u2014-]|(?:that|the fact that|please|pls|for me)(?=[\\s,:]))+", RegexOption.IGNORE_CASE)
    private val POLITE_END = Regex("(?:[\\s,;:.!?\u2013\u2014-]|\\b(?:please|pls|thanks|thank you|cheers|ok|okay|eh|mate|jandal|for me|will you|would you)$)+$", RegexOption.IGNORE_CASE)
    private val OPENER = Regex(
        "^(?:(?:hey jandal|hi jandal|jandal|btw|by the way|fyi|just so you know|oh|ok|okay|so|well|actually|also|and|but|yeah|yes|no|sorry|thanks|because|cos)\\b\\s*[,:]?\\s*)+",
        RegexOption.IGNORE_CASE,
    )

    fun read(message: String, context: Context): Reading {
        val sentences = message.replace('\u2019', '\'').trim().split(SENTENCE).filter { it.isNotBlank() }
        val at = sentences.indexOfFirst { KeepRequest.find(it) != null }
        if (at < 0) return Reading.NotAsked
        val sentence = sentences[at]
        val ask = checkNotNull(KeepRequest.find(sentence))
        if (JOKE.containsMatchIn(message)) return Reading.Unclear
        val before = ask.before?.let { stripEnd(it, BEFORE_ASK) } ?: return Reading.Unclear
        val after = AFTER_ASK.replace(ask.after ?: return Reading.Unclear, "")
        val (fact, earlier, later) = when {
            ask.target == Target.OPEN -> {
                // "Remember the soup you made?" is a question about it.
                if (!isFact(clean(after)) && (sentence.trimEnd().endsWith("?") || YOU.containsMatchIn(after))) return Reading.NotAsked
                Triple(after, sentences.take(at) + before, sentences.drop(at + 1))
            }
            before.isNotBlank() -> Triple(before, sentences.take(at), listOf(after) + sentences.drop(at + 1))
            at > 0 -> Triple(sentences[at - 1], sentences.take(at - 1), listOf(after) + sentences.drop(at + 1))
            isFact(clean(after)) -> Triple(after, emptyList(), sentences.drop(1))
            else -> return Reading.Before
        }
        val text = clean(fact)
        if (!isFact(text)) return Reading.Unclear
        val named = resolve(text, earlier.joinToString(" "), later.joinToString(" "), context) ?: return Reading.Unclear
        return Reading.Fact(named.replaceFirstChar(Char::uppercase))
    }

    private fun clean(text: String) = OPENER.replace(stripEnd(text.trim(), POLITE_END), "")

    /** Repeats, because each pattern ends at the end of the text. */
    private fun stripEnd(text: String, end: Regex): String {
        var left = text
        while (true) left = end.replace(left, "").also { if (it == left) return it }
    }

    // Is it a fact?

    private val YOU = Regex("\\b(?:you|your|please|let's)\\b", RegexOption.IGNORE_CASE)

    /** A first word that opens a question or a command. */
    private val NOT_A_SUBJECT = setOf(
        "what", "what's", "who", "who's", "how", "how's", "why", "when", "when's", "where", "where's", "which", "is", "are", "was", "do", "does", "did", "can", "could", "will", "would", "should", "have", "has",
        "if", "don't", "dont", "never", "that", "that's", "this", "these", "those", "set", "play", "call", "text", "send", "open", "turn", "add", "tell", "show", "give", "find", "make", "search", "remind",
        "start", "stop", "book", "order", "write", "cook", "keep", "put", "let", "get", "check", "read", "help", "try", "use", "go", "look", "buy", "take", "wake", "cancel", "delete", "create", "translate",
        "sing", "say", "speak", "message", "email", "ring", "answer", "explain", "avoid", "remember", "save", "note", "be", "good", "great", "nice", "cool",
    )
    private val HELPING = setOf(
        "is", "isn't", "are", "aren't", "was", "wasn't", "were", "am", "has", "hasn't", "have", "haven't", "had", "can", "can't", "cannot", "will", "won't", "does", "doesn't", "do", "don't", "didn't", "did", "would", "must", "might",
    )
    private val VERBS = HELPING + setOf(
        "like", "love", "hate", "prefer", "enjoy", "eat", "drink", "live", "work", "play", "own", "drive", "park", "take", "use", "keep", "store", "sleep", "study", "run", "speak", "wear", "collect", "grow", "go", "need", "want",
        "get", "got", "finish", "start", "leave", "left", "meet", "met", "teach", "coach", "volunteer", "walk", "came", "moved", "went", "ride", "swim", "sing", "cook", "bake", "take", "read", "cycle", "follow", "support",
    )
    private val DETERMINERS = SavedMemoryText.DETERMINERS + setOf("its", "both", "all", "every")
    private val CONTRACTED = Regex("\\S+(?:'m|'re|'ve|'ll|'d|'s|n't)")
    private val JOINS = setOf("and", "or", "with", "for", "of", "to")

    private fun words(text: String) = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    private fun lower(word: String) = word.lowercase(Locale.ROOT).trim(',', ';', ':', '.', '!', '"', '(', ')')

    /** A subject and a verb, in the words of a statement. In doubt it is not: the user is then told that nothing is saved. */
    private fun isFact(text: String): Boolean {
        if ('?' in text || YOU.containsMatchIn(text)) return false
        val words = words(text).map(::lower)
        val first = words.firstOrNull() ?: return false
        if (first in NOT_A_SUBJECT) return false
        if (words.last() in setOf("that", "this", "these", "those")) return false
        if (words.size >= 2 && first !in DETERMINERS && CONTRACTED.matches(first) && (first.substringBefore("'") in PRONOUNS || first == "there's" || words.size > 3)) return true
        val from = if (first in DETERMINERS) 2 else 1
        return (from..minOf(MAX_SUBJECT, words.size - 1)).any { i ->
            val isVerb = words[i] in VERBS || (CONTRACTED.matches(words[i]) && !words[i].endsWith("'s"))
            when {
                words[i - 1] in JOINS || (i == words.size - 1) -> false
                isVerb -> true
                else -> i <= from + 1 && SavedMemoryText.looksLikeVerb(words[i]) && words[i + 1] !in setOf("for", "of", "and")
            }
        }
    }

    // Who or what is it about?

    private val PRONOUNS = setOf("i", "we", "she", "he", "they", "it")
    private val I_SHORT = Regex("^I'(?:ve|ll)\\b", RegexOption.IGNORE_CASE)
    private val OWNED = mapOf("her" to "she", "his" to "he", "their" to "they", "its" to "it")
    private val POINTING = setOf("she", "he", "they", "it", "her", "him", "them", "hers", "his", "their", "its")
    private val WOMEN = setOf("mum", "mom", "mother", "mummy", "sister", "sis", "daughter", "wife", "girlfriend", "nan", "nana", "grandma", "grandmother", "granny", "aunt", "auntie", "aunty", "niece", "landlady", "girl")
    private val MEN = setOf("dad", "father", "daddy", "brother", "bro", "son", "husband", "hubby", "boyfriend", "grandad", "granddad", "grandpa", "grandfather", "uncle", "nephew", "boy")
    private val AFTER_HAS = setOf("got", "been", "had", "gone", "moved", "started", "stopped", "lost", "found", "changed", "finished", "left", "quit", "given", "become", "taken", "never", "just")
    private val ADVERBS = setOf("really", "always", "never", "also", "only", "just", "usually", "often")
    private val SINGULAR = mapOf("are" to "is", "aren't" to "isn't", "were" to "was", "weren't" to "wasn't", "have" to "has", "haven't" to "hasn't", "do" to "does", "don't" to "doesn't", "go" to "goes")

    private fun resolve(text: String, earlier: String, later: String, context: Context): String? {
        val words = words(text)
        val first = lower(words[0])
        val base = first.substringBefore("'")
        val pronoun = OWNED[first] ?: base.takeIf { it in PRONOUNS && it != "i" && it != "we" }
            // The name goes in for "I" later, but not for "I've".
            ?: return I_SHORT.replace(text) { "I " + if (it.value.endsWith("ve", ignoreCase = true)) "have" else "will" }.takeIf { hasOwnReferent(words) }
        val who = referent(pronoun, earlier, later, context) ?: return null
        val name = who.text ?: return null
        val rest = words.drop(1).toMutableList()
        if (first in OWNED) return "$name's ${rest.joinToString(" ")}"
        val single = !who.plural
        val next = rest.firstOrNull()?.let(::lower)
        val verb = when (first.substringAfter("'", "")) {
            "s" -> if (next in AFTER_HAS) "has" else "is"
            "re" -> if (single) "is" else "are"
            "ve" -> if (single) "has" else "have"
            "ll" -> "will"
            "d" -> "would"
            else -> null
        }
        if (verb == null && pronoun == "they" && single) {
            val at = rest.indexOfFirst { lower(it) !in ADVERBS }
            if (at >= 0) rest[at] = singular(rest[at])
        }
        return (listOfNotNull(name, verb) + rest).joinToString(" ")
    }

    /** "I owe her money" does not say who. "My cat hates her carrier" does. */
    private fun hasOwnReferent(words: List<String>): Boolean {
        val at = words.indexOfFirst { lower(it) in POINTING }
        if (at < 0) return true
        return (0 until at).any { i -> lower(words[i]) in SavedMemoryText.DETERMINERS || (words[i].first().isUpperCase() && lower(words[i]).substringBefore("'") !in SavedMemoryText.SMALL) }
    }

    private fun singular(verb: String): String {
        val word = lower(verb)
        return SINGULAR[word] ?: when {
            word in HELPING || word.endsWith("ed") || word in setOf("got", "left", "met", "came", "went") || SavedMemoryText.looksLikeVerb(word) -> verb
            word.endsWith("sh") || word.endsWith("ch") || word.endsWith("x") || word.endsWith("o") || word.endsWith("ss") -> word + "es"
            word.endsWith("y") && word.getOrNull(word.length - 2) !in setOf('a', 'e', 'o', 'u') -> word.dropLast(1) + "ies"
            else -> word + "s"
        }
    }

    /** Someone or something that was named. [text] is null when it has no name of its own: "a friend". */
    private class Named(val text: String?, val key: String, val relation: String?, val isThing: Boolean = false, val plural: Boolean = false) {
        fun fits(pronoun: String): Boolean {
            val isPet = relation != null && SavedMemoryText.relation(relation)?.family in setOf("dog", "cat")
            return when (pronoun) {
                "she" -> !isThing && !plural && relation !in MEN
                "he" -> !isThing && !plural && relation !in WOMEN
                "it" -> !plural && (isThing || isPet)
                else -> !isThing || plural
            }
        }
    }

    /** The only one that fits [pronoun], or null when there is none or more than one. */
    private fun referent(pronoun: String, earlier: String, later: String, context: Context): Named? {
        val own = context.userName?.let { SavedMemoryText.words(it).map { w -> w.norm } }.orEmpty().toSet()
        fun fitting(text: String?) = text?.let { named(it, own) }.orEmpty().filter { it.fits(pronoun) }
        // Another person after the fact makes it unclear, unless only that one is named.
        val here = fitting(earlier).ifEmpty { fitting(context.userMessage) + if (pronoun == "it") emptyList() else fitting(later) }
        val answered = if (pronoun == "it") emptyList() else inAnswer(context.answer.orEmpty(), own).filter { it.fits(pronoun) }
        val all = here + answered.filter { here.isEmpty() || it.relation == null }
        return all.distinctBy { it.key }.singleOrNull()?.let { one -> all.first { it.key == one.key } }
    }

    private val NOT_PEOPLE = setOf(
        "jandal", "christmas", "xmas", "easter", "halloween", "matariki", "diwali", "google", "wikipedia", "spotify", "netflix", "youtube", "english", "maori", "thai", "indian", "italian", "chinese", "mexican", "french",
        "japanese", "kiwi", "korean", "greek", "new", "zealand", "nz", "ok", "tv",
    )
    private val PLACE_BEFORE = setOf("in", "at", "near", "around", "from")

    /** After a first word, these show that it is a person: "Rosalind loves", not "Dinner is". */
    private val PERSON_DOES = setOf("loves", "likes", "hates", "said", "says", "told", "lives", "works", "wants", "called", "rang", "texted", "came", "visited", "moved", "asked", "eats", "enjoys", "prefers", "wrote", "plays", "teaches")
    private val PERSON_IS = setOf("coming", "visiting", "staying", "turning", "allergic", "vegetarian", "vegan", "my", "our", "joining", "sick", "pregnant", "bringing")
    private val NAMED_BY = setOf("is", "was", "called", "named", "name", "are")

    private fun isPersonBefore(words: List<SavedWord>, at: Int): Boolean {
        val next = words.getOrNull(at + 1)?.norm
        return next in PERSON_DOES || ((next == "is" || words[at].possessive) && words.getOrNull(at + if (next == "is") 2 else 1)?.norm in PERSON_IS)
    }

    private fun canBeName(word: SavedWord, own: Set<String>) = word.capital && word.norm !in SavedMemoryText.SMALL && word.norm !in SavedMemoryText.DATES && word.norm !in own &&
        word.norm !in NOT_PEOPLE && SavedMemoryText.relation(word.norm) == null && !word.norm.contains('\'')

    /** The people, pets and things that the user's [text] names. */
    private fun named(text: String, own: Set<String>): List<Named> = SavedMemoryText.sentences(text).flatMap { words ->
        val out = mutableListOf<Named>()
        var i = 0
        while (i < words.size) {
            val word = words[i]
            val end = nameEnd(words, i, own)
            val relation = word.norm.takeIf { SavedMemoryText.relation(it) != null }
            when {
                end != null && (i > 0 || isPersonBefore(words, end - 1)) && words.getOrNull(i - 1)?.norm !in PLACE_BEFORE -> {
                    val name = words.subList(i, end).joinToString(" ") { it.raw.removeSuffix("'s") }
                    // "Rosalind is my sister", "my sister Rosalind", "my sister is called Rosalind".
                    val after = (end..minOf(end + 3, words.size - 1)).takeIf { words.getOrNull(end)?.let { w -> w.norm == "is" || w.afterBreak } == true && !words[end - 1].possessive }
                        ?.firstOrNull { SavedMemoryText.relation(words[it].norm) != null && (end..it).any { k -> words[k].norm in SavedMemoryText.OWNERS } }
                    val before = out.lastOrNull()?.takeIf { it.relation != null && isLinked(words, i) }
                    if (before != null) out.removeAt(out.lastIndex)
                    out += Named(name, name.lowercase(), before?.relation ?: after?.let { words[it].norm })
                    i = (after ?: (end - 1)) + 1
                }
                relation != null -> {
                    val start = (i downTo maxOf(0, i - 3)).firstOrNull { words[it].norm in SavedMemoryText.DETERMINERS || words[it].possessive && it < i }
                    val phrase = words.subList(start ?: i, i + 1).joinToString(" ") { it.raw }.removeSuffix("'s")
                    val isKnown = start == null || words[start].norm in setOf("my", "our", "the") || words[start].possessive
                    val plural = SavedMemoryText.relation(word.norm) != null && (word.norm.endsWith("s") && !word.norm.endsWith("ss") && word.norm != "sis" && word.norm != "missus" || word.norm == "children")
                    out += Named(phrase.takeIf { isKnown }, phrase.lowercase(), relation, plural = plural)
                    i++
                }
                word.norm in setOf("my", "our", "the") -> {
                    val thing = thingAt(words, i + 1)
                    if (thing != null) {
                        val phrase = words.subList(i, thing).joinToString(" ") { it.raw }.removeSuffix("'s")
                        out += Named(phrase, phrase.lowercase(), null, isThing = true, plural = words[thing - 1].norm.let { it.endsWith("s") && !it.endsWith("ss") } && !words[thing - 1].possessive)
                        i = thing
                    } else {
                        i++
                    }
                }
                else -> i++
            }
        }
        out
    }

    private fun nameEnd(words: List<SavedWord>, at: Int, own: Set<String>): Int? {
        if (!canBeName(words[at], own)) return null
        var end = at + 1
        while (end < words.size && canBeName(words[end], own) && !words[end].afterBreak && !words[end - 1].possessive) end++
        return end
    }

    /** Only naming words stand between the relation before and the name at [at]. */
    private fun isLinked(words: List<SavedWord>, at: Int): Boolean {
        var i = at - 1
        while (i >= 0 && words[i].norm in NAMED_BY) i--
        return i >= 0 && SavedMemoryText.relation(words[i].norm) != null && !(words[i].possessive && i == at - 1)
    }

    /** The end of a thing's name after "my", at most three words: "car", "front door". Null when it is a person. */
    private fun thingAt(words: List<SavedWord>, from: Int): Int? {
        var end = from
        while (end < words.size && end < from + 3 && !(end > from && words[end].afterBreak)) {
            val word = words[end].norm
            if (word in SavedMemoryText.SMALL || word in VERBS && end > from || word.endsWith("n't") || words[end].capital) break
            val next = words.getOrNull(end + 1)
            // "My car takes diesel" is not about "car takes"; "my car keys are" is about keys.
            if (end > from && SavedMemoryText.looksLikeVerb(word) && next != null && !next.afterBreak && next.norm !in SavedMemoryText.SMALL) break
            if (SavedMemoryText.relation(word) != null) return null
            end++
            if (words[end - 1].possessive) break
        }
        return end.takeIf { it > from }
    }

    /** People in Jandal's answer, only where the words around them show that they are people: recipes are full of capitals. */
    private fun inAnswer(answer: String, own: Set<String>): List<Named> = SavedMemoryText.sentences(answer).flatMap { words ->
        words.indices.mapNotNull { i ->
            val end = nameEnd(words, i, own)
            when {
                end == i + 1 && isPersonBefore(words, i) && (i == 0 || !canBeName(words[i - 1], own)) -> Named(words[i].raw.removeSuffix("'s"), words[i].norm, null)
                words[i].norm == "your" && words.getOrNull(i + 1)?.let { SavedMemoryText.relation(it.norm) } != null -> {
                    val relation = words[i + 1]
                    Named("my ${relation.raw.removeSuffix("'s")}", "my ${relation.norm}", relation.norm, plural = relation.norm.endsWith("s"))
                }
                else -> null
            }
        }
    }

    private const val MAX_SUBJECT = 6
}
