package com.kernel.ai.core.skills.natives

import java.text.Normalizer
import java.util.Locale

/** One word of a text. [norm] is lower case, without accents and without a final "'s". */
internal class SavedWord(val raw: String, val norm: String, val possessive: Boolean, val afterBreak: Boolean) {
    val capital: Boolean = raw.first().isUpperCase()
}

/** Word splitting and word lists for [SavedMemoryGrounding] (#2452). */
internal object SavedMemoryText {

    // All of these run on the phone's ICU engine too: SavedMemoryGroundingDeviceTest.
    private val MARKS = Regex("\\p{M}+")
    private val WORD = Regex("[\\p{L}\\p{N}]+(?:'\\p{L}+)*")
    private val SENTENCE_END = Regex("(?<![.!?;])[.!?;]+\\s+|\\n+")
    private val LEADING_NUMBER = Regex("^\\d+")
    private val THOUSANDS = Regex("(?<=\\d),(?=\\d{3}(?!\\d))")
    private val ISO_DATE = Regex("(?<!\\d)\\d{4}-\\d{2}-\\d{2}(?!\\d)")
    private val DIGIT_RUN = Regex("\\d+(?:[ -]\\d+)*")
    private val YEARS = Regex("(?:19|20)\\d{2}(?:[ -](?:19|20)\\d{2})*")
    private val NON_DIGIT = Regex("\\D+")
    private val CODE_SENTENCE = Regex("[^.!?;\\n]+")
    private val CODE_WORD = Regex("\\b(?:pins?|codes?|passcodes?|passwords?|accounts?)\\b", RegexOption.IGNORE_CASE)

    fun sentences(text: String): List<List<SavedWord>> = fold(text).split(SENTENCE_END).map(::splitWords).filter { it.isNotEmpty() }

    fun words(text: String): List<SavedWord> = splitWords(fold(text))

    private fun fold(text: String): String =
        MARKS.replace(Normalizer.normalize(text.replace('’', '\'').replace('‘', '\''), Normalizer.Form.NFD), "")

    private fun splitWords(folded: String): List<SavedWord> {
        var end = 0
        return WORD.findAll(folded).map { match ->
            val gap = folded.substring(end, match.range.first)
            end = match.range.last + 1
            val lower = match.value.lowercase(Locale.ROOT)
            SavedWord(match.value, lower.removeSuffix("'s"), lower.endsWith("'s"), end > match.value.length && gap.any { it != ' ' })
        }.toList()
    }

    /** A plain stem, so that "sleeps", "sleeping" and "sleep" are one word. */
    fun stem(word: String): String {
        val base = when {
            word.length > 4 && word.endsWith("ies") -> word.dropLast(3) + "y"
            word.length > 5 && word.endsWith("ing") -> word.dropLast(3)
            word.length > 4 && word.endsWith("ed") -> word.dropLast(2)
            word.length > 3 && word.endsWith("s") && !word.endsWith("ss") -> word.dropLast(1)
            else -> word
        }
        val single = if (base.length > 3 && base.last() == base[base.length - 2] && base.last() !in "aeiouls") base.dropLast(1) else base
        return if (single.length > 3) single.removeSuffix("e") else single
    }

    /** The same stem, or a long shared start ("allergic" and "allergies"). */
    fun sameStem(a: String, b: String): Boolean {
        if (a == b) return true
        val shared = a.commonPrefixWith(b).length
        return shared >= 4 && shared * 3 >= maxOf(a.length, b.length) * 2
    }

    // Numbers

    private val UNITS = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine").withIndex().associate { it.value to it.index } +
        ("oh" to 0)
    private val TEENS = listOf("ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
        .withIndex().associate { it.value to it.index + 10 }
    private val TENS = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety").withIndex().associate { it.value to (it.index + 2) * 10 }
    private val ORDINALS = listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth", "eleventh", "twelfth")
        .withIndex().associate { it.value to it.index + 1 }
    private val MULTIPLIERS = setOf("hundred", "thousand", "million", "grand", "k")

    /** The digits of "42", "5th" or "7pm", or null when [word] does not start with a number. */
    fun leadingNumber(word: String): String? = LEADING_NUMBER.find(word)?.value

    /** The numbers that [words] say, in order: "forty two" is 42, "double five" is 5 5, "nz5021" is 5021. */
    fun numbers(words: List<SavedWord>): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        while (i < words.size) {
            val word = words[i].norm
            val ten = TENS[word]
            val unit = words.getOrNull(i + 1)?.norm?.let { UNITS[it] ?: ORDINALS[it] }?.takeIf { it in 1..9 }
            when {
                leadingNumber(word) != null -> out += checkNotNull(leadingNumber(word))
                ten != null && unit != null -> { out += "${ten + unit}"; i++ }
                ten != null -> out += "$ten"
                word == "double" && unit != null -> { repeat(2) { out += "$unit" }; i++ }
                word == "triple" && unit != null -> { repeat(3) { out += "$unit" }; i++ }
                word.any(Char::isDigit) -> out += NON_DIGIT.split(word).filter { it.isNotEmpty() }
                else -> (UNITS[word] ?: TEENS[word] ?: ORDINALS[word])?.let { out += "$it" }
            }
            i++
        }
        return out
    }

    fun saysLargeNumber(words: List<SavedWord>): Boolean =
        words.any { word -> word.norm in MULTIPLIERS || leadingNumber(word.norm)?.let { word.norm == it + "k" } == true }

    fun namesCode(text: String): Boolean = CODE_WORD.containsMatchIn(text)

    /**
     * The codes in [text]: PINs, phone numbers, account numbers. Four or more digits in a run, but not a year, a date or a
     * round amount, because those can be a fair rewording of what the user said. A sentence that says PIN, code, password or
     * account has no such exemption.
     */
    fun codes(text: String): List<String> = CODE_SENTENCE.findAll(text).flatMap { sentence ->
        val isCode = namesCode(sentence.value)
        DIGIT_RUN.findAll(ISO_DATE.replace(THOUSANDS.replace(sentence.value, ""), " "))
            .filter { isCode || !YEARS.matches(it.value) }
            .map { NON_DIGIT.replace(it.value, "") }
            .filter { it.length >= 4 && (isCode || !it.endsWith("00")) }
    }.toList()

    // People and pets

    /** The word groups for one relationship. [general] words fit every group of the same [family]. */
    class Relation(val family: String, val general: Boolean, vararg val words: String)

    private val RELATIONS = listOf(
        Relation("parent", false, "mum", "mom", "mother", "mam", "mama", "mummy", "mumma", "mommy"),
        Relation("parent", false, "dad", "father", "papa", "daddy"),
        Relation("parent", true, "parent", "folk"),
        Relation("sibling", false, "sister", "sis"),
        Relation("sibling", false, "brother", "bro"),
        Relation("sibling", true, "sibling"),
        Relation("child", false, "son"),
        Relation("child", false, "daughter"),
        Relation("child", true, "child", "children", "kid", "baby", "babies", "toddler", "boy", "girl", "teenager", "twin"),
        Relation("spouse", false, "wife", "wives", "missus", "girlfriend"),
        Relation("spouse", false, "husband", "hubby", "boyfriend"),
        Relation("spouse", true, "partner", "spouse", "fiance", "fiancee", "married", "wedding", "engaged"),
        Relation("grandparent", false, "nan", "nana", "nanny", "grandma", "grandmother", "granny"),
        Relation("grandparent", false, "grandad", "granddad", "grandpa", "grandfather"),
        Relation("grandparent", true, "grandparent"),
        Relation("aunt", false, "aunt", "auntie", "aunty"),
        Relation("uncle", false, "uncle"),
        Relation("cousin", false, "cousin"),
        Relation("niece", false, "niece"),
        Relation("nephew", false, "nephew"),
        Relation("flatmate", false, "flatmate", "roommate", "housemate"),
        Relation("boss", false, "boss", "manager", "supervisor"),
        Relation("colleague", false, "colleague", "coworker", "workmate"),
        Relation("friend", false, "friend", "mate", "buddy", "bestie"),
        Relation("neighbour", false, "neighbour", "neighbor"),
        Relation("teacher", false, "teacher", "tutor"),
        Relation("coach", false, "coach"),
        Relation("doctor", false, "doctor", "gp"),
        Relation("dentist", false, "dentist"),
        Relation("landlord", false, "landlord", "landlady"),
        Relation("tenant", false, "tenant"),
        Relation("dog", false, "dog", "puppy", "puppies", "pup"),
        Relation("cat", false, "cat", "kitten", "kitty"),
    )
    private val RELATION_OF: Map<String, Relation> = RELATIONS.flatMap { r -> r.words.map { it to r } }.toMap()

    fun relation(word: String): Relation? = RELATION_OF[word] ?: RELATION_OF[word.removeSuffix("s")]

    fun fits(a: Relation, b: Relation): Boolean = a === b || (a.family == b.family && (a.general || b.general))

    // Word lists

    /** Words that say nothing about a fact on their own. */
    val SMALL = setOf(
        "a", "about", "after", "all", "also", "am", "an", "and", "any", "are", "as", "at", "be", "because", "been", "before", "being",
        "but", "by", "can", "can't", "could", "currently", "did", "didn't", "do", "does", "doesn't", "don't", "for", "from", "had",
        "has", "have", "he", "her", "hers", "him", "his", "i", "i'd", "i'll", "i'm", "i've", "if", "in", "into", "is", "isn't", "it",
        "its", "just", "may", "me", "might", "mine", "my", "no", "not", "now", "of", "off", "on", "or", "our", "out", "over", "she",
        "should", "so", "some", "that", "the", "their", "them", "then", "there", "these", "they", "this", "those", "to", "too", "up",
        "us", "user", "users", "very", "was", "we", "were", "what", "when", "where", "which", "while", "who", "will", "with",
        "won't", "would", "you", "your",
    )

    /** Words a rewording adds or swaps freely, so a match on one of them alone supports nothing. */
    val REWORDING = setOf(
        "like", "likes", "love", "loves", "enjoy", "enjoys", "prefer", "prefers", "preference", "preferred", "want", "wants",
        "favourite", "favorite", "called", "named", "name", "names", "really", "personal", "fact",
    )

    val DATES = setOf(
        "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday", "january", "february", "march", "april", "may",
        "june", "july", "august", "september", "october", "november", "december", "today", "tomorrow", "yesterday", "am", "pm",
    )

    val NAMING = setOf("called", "named", "name", "names")

    /** Words that may stand between "sister" and her name: "sister is called Ana", "kids are Ana and Ben". */
    val BEFORE_NAME = NAMING + setOf("is", "was", "are", "were", "and")
    val DETERMINERS = setOf("my", "our", "the", "a", "an", "his", "her", "their", "one")
    val OWNERS = setOf("my", "our", "his", "her", "their")
    val AFTER_NOUN = setOf("and", "but", "who", "that", "from", "in", "at", "with", "called", "named", "is", "has")
    val PLACE_WORDS = setOf("in", "at", "near", "around", "to")

    private val HELPING_VERBS =
        setOf("is", "was", "are", "were", "has", "have", "had", "will", "would", "can", "can't", "could", "does", "did", "isn't", "wasn't", "doesn't", "didn't", "won't", "went", "got")

    /** Could be the verb after a name: "Ana is", "Ana sleeps", "Ana moved". */
    fun looksLikeVerb(word: String): Boolean =
        word in HELPING_VERBS || (word.length > 3 && ((word.endsWith("s") && !word.endsWith("ss")) || word.endsWith("ed")))
}
