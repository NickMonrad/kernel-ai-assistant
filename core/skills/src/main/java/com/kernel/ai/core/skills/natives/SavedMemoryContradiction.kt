package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.natives.SavedMemoryText.stem

/**
 * Finds a memory text that says the opposite of the user's words, or changes a number, a date or a place in them (#2452).
 * It needs a clash with something the user said. What the user did not say is the job of [SavedMemoryGrounding].
 */
internal class SavedMemoryContradiction(said: List<List<SavedWord>>, private val ownName: Set<String>) {

    private val clauses = said.flatMap(::clauses)
    private val sentences = said
    private val saidWords = said.flatten()

    fun isIn(sentence: List<SavedWord>): Boolean =
        losesNot(sentence) || changesCount(sentence) || changesDate(sentence) || changesPlace(sentence)

    private fun clauses(sentence: List<SavedWord>): List<List<SavedWord>> {
        val out = mutableListOf(mutableListOf<SavedWord>())
        for (word in sentence) {
            if (word.afterBreak || word.norm in CLAUSE_WORDS) out += mutableListOf<SavedWord>()
            out.last() += word
        }
        return out.filter { it.isNotEmpty() }
    }

    /** "I don't like olives" and "Nick likes olives": the word after the "not", and what it is about, are both in the memory. */
    private fun losesNot(memory: List<SavedWord>): Boolean {
        if (memory.any { it.norm in NOT || stem(it.norm) in SOFT_NOT }) return false
        // "Prefers tea to coffee" does not claim the coffee.
        val prefers = memory.indexOfFirst { stem(it.norm) == PREFER }
        val claimed = if (prefers < 0) memory else memory.take(prefers) + memory.drop(prefers).takeWhile { it.norm !in COMPARING }
        fun inMemory(word: String) = claimed.any { same(it.norm, word) }
        return clauses.withIndex().any { (n, clause) ->
            // A leading "no" is an order, not a fact: "no nuts for my son, he's allergic".
            val not = clause.indices.firstOrNull { clause[it].norm in NOT && (it > 0 || clause[it].norm != "no") } ?: -1
            if (not < 0) return@any false
            val after = clause.drop(not + 1).map { it.norm }.filter { it !in SavedMemoryText.SMALL && it !in ADVERBS }
            val verb = after.firstOrNull() ?: return@any false
            val objects = after.drop(1).filter { it !in TASTE && it !in SavedMemoryText.DATES }
            if (!inMemory(verb) || (objects.isNotEmpty() && objects.none(::inMemory))) return@any false
            // "My sister doesn't, but I do", or the same thing said without the "not".
            val answered = clauses.drop(n + 1).any { it.size <= 4 && it.last().norm in SHORT_VERBS }
            val stated = clauses.any { c ->
                c.none { it.norm in NOT } && c.any { same(it.norm, verb) } && (objects.isEmpty() || c.any { w -> objects.any { same(it, w.norm) } })
            }
            !answered && !stated
        }
    }

    private fun same(a: String, b: String) = (a in TASTE && b in TASTE) || SavedMemoryText.sameStem(stem(a), stem(b))

    /** "2 kids" and "3 kids". */
    private fun changesCount(memory: List<SavedWord>): Boolean {
        val saidCounts = sentences.flatMap(::counts)
        val saidNumbers = SavedMemoryText.numbers(saidWords).toSet()
        return counts(memory).any { (count, noun) ->
            count !in saidNumbers && saidCounts.any { it.second == noun }
        }
    }

    private fun counts(words: List<SavedWord>): List<Pair<String, String>> = words.indices.drop(1).mapNotNull { i ->
        val noun = words[i].norm
        if (words[i].afterBreak || noun in SavedMemoryText.SMALL || noun in MONTHS || SavedMemoryText.numbers(listOf(words[i])).isNotEmpty()) return@mapNotNull null
        SavedMemoryText.numbers(words.subList(maxOf(0, i - 2), i)).lastOrNull()
            ?.takeIf { SavedMemoryText.numbers(listOf(words[i - 1])).isNotEmpty() }?.let { it to stem(noun) }
    }

    /** "3 April" and "4 March". A date worked out from "tomorrow" or "in two weeks" is fine. */
    private fun changesDate(memory: List<SavedWord>): Boolean {
        if (saidWords.any { it.norm in RELATIVE }) return false
        val said = sentences.flatMap(::dates)
        if (said.isEmpty()) return false
        return dates(memory).any { (month, days) ->
            val sameMonth = said.filter { it.first == month }
            sameMonth.isEmpty() || (days.isNotEmpty() && sameMonth.all { it.second.isNotEmpty() } && sameMonth.none { it.second.any(days::contains) })
        }
    }

    /** Each month with the numbers beside it. "May" and "march" count only where they can be months. */
    private fun dates(words: List<SavedWord>): List<Pair<Int, Set<String>>> = words.indices.mapNotNull { i ->
        val month = MONTHS[words[i].norm] ?: return@mapNotNull null
        val before = words.subList(maxOf(0, i - 3), i).filter { it.norm !in setOf("of", "the") }
        val after = words.subList(i + 1, minOf(words.size, i + 3)).filter { it.norm != "the" }
        val days = SavedMemoryText.numbers(before.takeLast(2)).takeLast(1) + SavedMemoryText.numbers(after).take(1)
        val near = days.filter { it.length <= 2 }.toSet()
        if (words[i].norm in setOf("may", "march") && near.isEmpty() && words.getOrNull(i - 1)?.norm !in setOf("in", "of", "on", "last", "since", "until")) return@mapNotNull null
        month to near
    }

    /** "I live in Wellington" and "lives in Auckland". The same first letter may be a short form ("chch", "welly"). */
    private fun changesPlace(memory: List<SavedWord>): Boolean = memory.indices.drop(1).any { i ->
        val place = memory[i]
        val before = memory[i - 1].norm
        if (!place.capital || before !in PLACE_BEFORE || place.norm in ownName || place.norm in SavedMemoryText.DATES || place.norm in SavedMemoryText.SMALL) return@any false
        if (saidWords.any { it.norm == place.norm }) return@any false
        val verb = memory.getOrNull(i - 2)?.norm ?: return@any false
        clauses.any { clause ->
            clause.indices.drop(1).any { j ->
                val other = clause[j].norm
                val otherVerb = clause.getOrNull(j - 2)?.norm.orEmpty()
                clause[j - 1].norm == before && other !in SavedMemoryText.SMALL && other !in SavedMemoryText.DATES && other.first().isLetter() &&
                    other.first() != place.norm.first() && (same(verb, otherVerb) || (before == "from" && verb in SavedMemoryText.SMALL && otherVerb in SavedMemoryText.SMALL))
            }
        }
    }

    private companion object {
        val CLAUSE_WORDS = setOf("and", "but", "so", "because", "although", "though")
        val NOT = setOf(
            "not", "no", "never", "don't", "dont", "doesn't", "doesnt", "didn't", "didnt", "isn't", "isnt", "aren't", "arent", "wasn't", "can't", "cant", "cannot",
            "won't", "wont", "haven't", "hasn't", "without",
        )
        val SOFT_NOT = listOf("avoid", "dislike", "hate", "detest", "stop", "quit", "free", "only", "before", "until", "unless", "except", "former", "longer", "used", "refuse", "non")
            .map(SavedMemoryText::stem).toSet()
        val PREFER = stem("prefer")
        val COMPARING = setOf("to", "over", "than", "instead", "rather")
        val ADVERBS = setOf("really", "actually", "even", "ever", "much", "particularly", "usually", "always", "exactly", "big")
        val TASTE = setOf("like", "likes", "love", "loves", "enjoy", "enjoys", "prefer", "prefers", "fan", "keen", "favourite", "favorite")
        val SHORT_VERBS = setOf("do", "does", "did", "am", "is", "are", "can", "have", "has")
        val MONTHS: Map<String, Int> = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")
            .flatMapIndexed { i, month -> listOf(month to i, month.take(3) to i) }.toMap() + ("sept" to 8)
        val RELATIVE = setOf("today", "tomorrow", "yesterday", "tonight", "next", "last", "ago", "week", "weeks", "fortnight", "month", "months", "days", "christmas", "easter")
        val PLACE_BEFORE = setOf("in", "at", "to", "from", "near")
    }
}
