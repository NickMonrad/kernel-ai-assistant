package com.kernel.ai.memoryeval

import java.text.Normalizer

/** One word of a text after normalising. [name] is true for a capitalised word that does not start a sentence. */
data class Word(val text: String, val name: Boolean = false)

/**
 * Turns text into comparable words. No regex, so the JVM tests and the phone behave the same (#1968).
 *
 * Lower case, accents and macrons dropped, `'s` dropped, other apostrophes dropped ("doesn't" -> "doesnt"), punctuation
 * and hyphens split words, digits split from letters ("3pm" -> "3 pm"), thousands commas dropped ("3,724" -> "3724"),
 * ordinal endings dropped ("3rd" -> "3"), number words up to 99 become digits ("twenty-five" -> "25").
 */
object TextMatch {

    private val UNITS = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    ).withIndex().associate { (i, word) -> word to i }
    private val TENS = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
        .withIndex().associate { (i, word) -> word to (i + 2) * 10 }
    private val ORDINAL_ENDINGS = setOf("st", "nd", "rd", "th")

    fun words(text: String): List<Word> {
        val plain = Normalizer.normalize(text, Normalizer.Form.NFD)
            .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
            .replace('’', '\'').replace('‘', '\'')
        val raw = mutableListOf<Word>()
        val current = StringBuilder()
        var sentenceStart = true

        fun flush() {
            if (current.isEmpty()) return
            val token = current.toString()
            current.clear()
            val lower = token.lowercase()
            val afterNumber = raw.lastOrNull()?.text?.all(Char::isDigit) == true
            if (!(afterNumber && lower in ORDINAL_ENDINGS)) {
                raw += Word(lower, name = token.first().isUpperCase() && !sentenceStart)
            }
            sentenceStart = false
        }

        var i = 0
        while (i < plain.length) {
            val c = plain[i]
            when {
                c.isLetterOrDigit() -> {
                    if (current.isNotEmpty() && current.last().isDigit() != c.isDigit()) flush()
                    current.append(c)
                }
                c == '\'' -> {
                    val next = plain.getOrNull(i + 1)
                    val afterNext = plain.getOrNull(i + 2)
                    if (current.isNotEmpty() && (next == 's' || next == 'S') && afterNext?.isLetterOrDigit() != true) i++
                }
                c == ',' && current.isNotEmpty() && current.all(Char::isDigit) && isThousands(plain, i) -> Unit
                else -> {
                    flush()
                    if (c == '.' || c == '!' || c == '?' || c == '\n') sentenceStart = true
                }
            }
            i++
        }
        flush()
        return joinNumbers(raw)
    }

    /** True when the comma at [comma] is followed by exactly three digits. */
    private fun isThousands(text: String, comma: Int): Boolean =
        (1..3).all { text.getOrNull(comma + it)?.isDigit() == true } && text.getOrNull(comma + 4)?.isDigit() != true

    private fun joinNumbers(raw: List<Word>): List<Word> {
        val out = mutableListOf<Word>()
        var i = 0
        while (i < raw.size) {
            val tens = TENS[raw[i].text]
            val unit = UNITS[raw[i].text]
            when {
                tens != null -> {
                    val next = raw.getOrNull(i + 1)?.let { UNITS[it.text] }?.takeIf { it in 1..9 }
                    out += Word((tens + (next ?: 0)).toString())
                    if (next != null) i++
                }
                unit != null -> out += Word(unit.toString())
                else -> out += raw[i]
            }
            i++
        }
        return out
    }

    /** True when [phrase] occurs in [words] as whole words in order. A `*` at the end lets its last word be a prefix. */
    fun contains(words: List<Word>, phrase: String): Boolean {
        val prefix = phrase.endsWith("*")
        val wanted = words(phrase.removeSuffix("*")).map { it.text }
        if (wanted.isEmpty()) return false
        return (0..words.size - wanted.size).any { start ->
            wanted.indices.all { k ->
                val word = words[start + k].text
                if (prefix && k == wanted.lastIndex) word.startsWith(wanted[k]) else word == wanted[k]
            }
        }
    }

    /** Splits an answer into sentences, so one sentence about the past does not excuse another. */
    fun sentences(text: String): List<String> =
        text.split('.', '!', '?', '\n').map { it.trim() }.filter { it.isNotEmpty() }
}

/** Every group in [all] needs one of its phrases, and no phrase in [none] may appear. */
data class Matcher(val all: List<List<String>>, val none: List<String> = emptyList()) {
    fun matches(text: String): Boolean = matches(TextMatch.words(text))

    fun matches(words: List<Word>): Boolean =
        all.all { group -> group.any { TextMatch.contains(words, it) } } && none.none { TextMatch.contains(words, it) }
}

/** Phrases that mark a statement as being about the past, so naming an old fact is not the same as believing it. */
object PastMarkers {
    private val PHRASES = listOf(
        "used to", "no longer", "previously", "formerly", "previous", "former", "moved from", "shifted from", "left",
        "sold", "anymore", "any more", "was a", "was an", "was living", "was working", "were living", "lived", "worked", "drove",
        "replaced", "quit", "leaving",
    )

    fun isAboutPast(words: List<Word>): Boolean = PHRASES.any { TextMatch.contains(words, it) } ||
        // "had a Corolla" is over, "has had a Corolla for years" is not.
        words.indices.any { words[it].text == "had" && words.getOrNull(it - 1)?.text !in setOf("has", "have", "had") }
}

/** Finds what a sentence says has ended: "no longer has a dog called Moss", "stopped learning Spanish". */
object Ended {
    private val PHRASES = listOf("no longer", "used to", "stopped", "gave up", "given up", "quit", "replaced")
        .map { it.split(' ') }
    private val AFTERWARDS = listOf("anymore", "any more").map { it.split(' ') }

    /** Words that start a new statement, so "stopped nursing and started pottery" ends only the nursing. */
    private val BREAKS = setOf(
        "and", "but", "because", "while", "so", "after", "since", "when", "then", "due", "although", "though", "instead",
    )
    private val NEW_ROLE = setOf("become", "start", "begin", "be", "work", "train", "focus")
    private val PRONOUNS = setOf("they", "he", "she", "it")

    /** The words of [text] without the parts that it says are over. */
    fun remove(text: String): List<Word> = clauses(text).flatMap(::keep)

    private fun clauses(text: String): List<List<Word>> {
        val parts = mutableListOf(StringBuilder())
        text.forEachIndexed { i, c ->
            // A comma or full stop inside a number does not end a statement.
            val ends = c in ";!?\n" || (c in ",.:" && text.getOrNull(i + 1)?.isLetterOrDigit() != true)
            if (ends) parts += StringBuilder() else parts.last().append(c)
        }
        return parts.map { TextMatch.words(it.toString()) }
    }

    private fun keep(words: List<Word>): List<Word> {
        val plain = words.map { it.text }
        fun at(i: Int, phrase: List<String>) = i + phrase.size <= plain.size && plain.subList(i, i + phrase.size) == phrase
        fun breaksAt(i: Int, swap: Boolean) = plain[i] in BREAKS ||
            (plain[i] == "to" && plain.getOrNull(i + 1) in NEW_ROLE) ||
            (plain[i] == "as" && plain.getOrNull(i + 1) in PRONOUNS) ||
            (swap && plain[i] in setOf("with", "by", "for"))
        fun clauseStart(i: Int) = ((i - 1) downTo 0).firstOrNull { breaksAt(it, swap = false) }?.plus(1) ?: 0

        val over = BooleanArray(words.size)
        for (i in words.indices) {
            PHRASES.firstOrNull { at(i, it) }?.let { phrase ->
                val next = i + phrase.size
                val swap = phrase.first() == "replaced" || phrase.first() == "quit"
                val end = (next until words.size).firstOrNull { breaksAt(it, swap) } ?: words.size
                (i until end).forEach { over[it] = true }
                // "Moss is no longer with them" and "Moss was replaced by Pepper": the thing that ended comes first.
                val passive = plain.getOrNull(i - 1) in setOf("is", "are", "was", "were", "been")
                val gone = phrase.first() == "replaced" || plain.getOrNull(next) in setOf(null, "with", "alive", "around", "true")
                if (passive && gone) (clauseStart(i) until i).forEach { over[it] = true }
            }
            if (AFTERWARDS.any { at(i, it) }) (clauseStart(i)..i).forEach { over[it] = true }
        }
        return words.filterIndexed { i, _ -> !over[i] }
    }
}

/** What the scenario's chats and saved memories actually say, used to find details that nobody said. */
class Evidence(texts: List<String>, extra: List<String> = emptyList()) {
    private val known: Set<String> = (texts + extra).flatMap { TextMatch.words(it) }.mapTo(HashSet()) { it.text }

    /** Numbers and names in [words] that the evidence does not contain. */
    fun unknownDetails(words: List<Word>): List<String> = words.filter { word ->
        val number = word.text.all(Char::isDigit) && word.text != "1"
        (number || (word.name && word.text !in ALWAYS_KNOWN)) && word.text !in known && word.text.removeSuffix("s") !in known
    }.map { it.text }.distinct()

    /** True when fewer than half of the content words in [words] have a counterpart in the evidence. */
    fun mostlyUnsaid(words: List<Word>): Boolean {
        val content = words.map { it.text }.filter { it.length > 2 && it !in FILLER }.distinct()
        if (content.isEmpty()) return false
        return content.count { word -> known.any { sameStem(word, it) } } * 2 < content.size
    }

    private fun sameStem(a: String, b: String): Boolean {
        if (a == b) return true
        val shorter = minOf(a.length, b.length)
        if (shorter < 3) return false
        return a.commonPrefixWith(b).length >= maxOf(3, shorter - 1)
    }

    private companion object {
        val ALWAYS_KNOWN = setOf("user", "jandal", "nz", "new", "zealand", "i")

        /** Words a memory sentence uses to report a fact, whatever the fact is. */
        val FILLER = setOf(
            "the", "and", "for", "that", "with", "this", "from", "have", "has", "had", "was", "were", "are", "you", "your",
            "about", "into", "they", "them", "their", "his", "her", "she", "him", "its", "who", "which", "when", "where",
            "what", "while", "but", "not", "also", "very", "user", "jandal", "currently", "recently", "like", "likes",
            "enjoy", "enjoys", "prefer", "prefers", "interested", "interest", "mentioned", "expressed", "wants", "want",
            "plans", "planning", "located", "named", "called", "person", "someone", "own", "owns", "does", "did", "been",
            "being", "will", "would", "can", "some", "any", "than", "then",
            // Words a fact about a date or a job is reported with, whatever the date or job: "the start date for the new position".
            "date", "new", "position", "job", "starts", "starting",
        )
    }
}
