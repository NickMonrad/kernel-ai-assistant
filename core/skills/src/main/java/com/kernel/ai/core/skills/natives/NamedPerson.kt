package com.kernel.ai.core.skills.natives

/**
 * A person that a text names: a relation ("my sister"), a name, or both ("my sister Rosalind"). It finds whom "she" or "he" can be for
 * [AskedFact] (#3135). [isDoubtful]: a capitalised word that counts only when it is a known person.
 */
internal class NamedPerson private constructor(
    private val name: String?,
    private val relation: String?,
    private val phrase: String?,
    private val isPlural: Boolean,
    private val isDoubtful: Boolean = false,
) {

    private fun isSame(other: NamedPerson, known: String?): Boolean = when {
        name != null && other.name != null -> name.substringBefore(' ').equals(other.name.substringBefore(' '), ignoreCase = true)
        else -> known != null && other.relation != null && SavedMemoryText.relation(known) === SavedMemoryText.relation(other.relation) && !other.isPlural
    }

    companion object {
        private val WOMEN = setOf("mum", "mom", "mother", "mummy", "sister", "sis", "daughter", "wife", "girlfriend", "nan", "nana", "grandma", "grandmother", "granny", "aunt", "auntie", "aunty", "niece", "landlady", "girl")
        private val MEN = setOf("dad", "father", "daddy", "brother", "bro", "son", "husband", "hubby", "boyfriend", "grandad", "granddad", "grandpa", "grandfather", "uncle", "nephew", "boy")
        /** People without a name, who can be the "she" or "he" too: "my brother's builder". */
        private val ROLES = setOf(
            "man", "woman", "guy", "lady", "bloke", "someone", "somebody", "person", "guest", "visitor", "plumber", "builder", "electrician", "painter", "mechanic", "vet", "nurse", "driver", "nanny", "babysitter", "cleaner",
            "gardener", "client", "customer", "student", "player", "captain", "actor", "singer", "author", "president", "minister", "chef", "waiter", "therapist", "lawyer", "accountant", "agent", "ex", "stepmum", "stepdad", "horse",
            "rabbit", "bird", "parrot", "hamster", "stepson", "stepdaughter", "godson", "goddaughter", "coworker", "host", "principal", "carer", "midwife", "surgeon", "barber", "hairdresser",
        )
        /** What a dish or a place does in an answer too: "Soup is always good". */
        private val THING_VERBS = setOf("is", "was", "has", "had", "does", "can", "will", "would", "could", "works", "goes", "makes", "comes", "takes", "needs", "gives", "adds", "tastes", "pairs", "contains", "offers", "keeps")
        private val SHE_OR_HE = Regex("\\b(?:she|he|him|his|her)\\b", RegexOption.IGNORE_CASE)
        private val PAST = setOf("rang", "met", "came", "saw", "told", "said", "sent", "gave", "brought", "took", "made", "got", "left", "lost", "won", "bought", "drove", "flew", "ate", "might", "may", "should", "must")
        private val PLACE_BEFORE = setOf("in", "at", "near")
        private val PERSON_AFTER = setOf("with", "for", "and", "or", "from", "to", "by", "about", "ask", "tell", "see", "invite", "than", "like")

        /** Names of dishes in bold: "**Thai Green Curry**". */
        private val BOLD = Regex("\\*\\*[^*\\n ]{1,40} [^*\\n]{1,80}\\*\\*")

        /**
         * How to name the "she" or "he" of the user's words: the only person in them, when [lookUp] knows that person or the user said
         * "my sister". Null when anyone else is named there or in Jandal's [answer].
         */
        suspend fun only(pronoun: String, said: String, answer: String, own: Set<String>, lookUp: suspend (String) -> AskedFact.Known?): String? {
            suspend fun sure(people: List<NamedPerson>) = people.filter { !it.isDoubtful || lookUp(written(checkNotNull(it.name), said)) != null }
            val people = sure(named(said, own, isAnswer = false))
            val one = people.firstOrNull() ?: return null
            if (one.relation == "") return null
            val relation = one.relation ?: (lookUp(written(checkNotNull(one.name), said)) ?: return null).relation
            val inAnswer = named(BOLD.replace(answer, " "), own, isAnswer = true)
            // "Try Marcello, he runs the place" is about a person, whoever that is.
            val known = sure(inAnswer)
            if ((people + inAnswer.filter { it in known || SHE_OR_HE.containsMatchIn(answer) }).any { it !== one && !one.isSame(it, relation) }) return null
            val fits = relation !in (if (pronoun == "she") MEN else WOMEN) && !one.isPlural
            return (one.name?.let { written(it, said) } ?: one.phrase).takeIf { fits }
        }

        private val PETS = setOf("dog", "cat")
        private val PERSON_NEXT = setOf("with", "for", "by", "see", "ask", "tell", "gave", "told", "call", "belongs", "belong")

        /** True when a fact about a thing names a person other than the user. Its own subject may be "the doctor"; [from] is the word after it. */
        suspend fun isIn(fact: String, from: Int, own: Set<String>, lookUp: suspend (String) -> AskedFact.Known?): Boolean {
            val words = SavedMemoryText.words(fact)
            return words.indices.any { i ->
                val relation = SavedMemoryText.relation(words[i].norm)
                when {
                    relation != null -> i > from && relation.family !in PETS
                    // "The neighbour is a night nurse" names one person.
                    words[i].norm in ROLES -> i > from && !(words.getOrNull(from + 1)?.norm in setOf("a", "an") && (from + 2 until i).none { words[it].norm in SavedMemoryText.SMALL })
                    i == 0 || nameEnd(words, i, own) == i -> false
                    else -> words[i].possessive || words[i - 1].norm in PERSON_NEXT || (words[i - 1].norm == "to" && words.getOrNull(i - 2)?.norm in PERSON_NEXT) || lookUp(words[i].raw.removeSuffix("'s")) != null
                }
            }
        }

        /** Who [name] is in the saved memories: "Nick's sister is called Ana", "Ana is allergic to nuts". Null when they name no such person. */
        fun inMemories(name: String, memories: List<String>, own: Set<String>): AskedFact.Known? = memories.firstNotNullOfOrNull { memory ->
            val plain = SavedMemoryText.words(name).joinToString(" ") { it.raw }
            val people = named(memory, own, isAnswer = false)
            val at = people.indexOfFirst { person -> person.name?.let { "$it ".startsWith("$plain ", ignoreCase = true) } == true }
            when {
                at < 0 -> null
                people[at].relation != null -> AskedFact.Known(people[at].relation)
                PERSON_FACT.containsMatchIn(memory) && at == 0 && memory.startsWith(name, ignoreCase = true) -> AskedFact.Known(null)
                else -> null
            }
        }

        private val PERSON_FACT = Regex("\\b(?:birthday|allerg(?:y|ic)|vegetarian|vegan|coeliac|years old|married|pregnant|diabet(?:es|ic)|intolerant|can't eat|doesn't eat)\\b", RegexOption.IGNORE_CASE)

        private fun named(text: String, own: Set<String>, isAnswer: Boolean): List<NamedPerson> = SavedMemoryText.sentences(text).flatMap { words ->
            val out = mutableListOf<NamedPerson>()
            var i = 0
            while (i < words.size) {
                val at = i++
                if (SavedMemoryText.relation(words[at].norm) != null) {
                    val owner = (at - 1 downTo maxOf(0, at - 3)).firstOrNull { words[it].norm in SavedMemoryText.OWNERS || words[it].norm == "your" || words[it].possessive }
                    val isPlural = words[at].norm.let { it == "children" || SavedMemoryText.relation(it.removeSuffix("s")) != null && it.endsWith("s") }
                    // "Your guests' kids will love it" names nobody.
                    if (isAnswer && (owner == null || isPlural)) continue
                    // "Ana is my sister" is one person.
                    val subject = out.lastOrNull()?.takeIf { owner != null && owner >= 2 && !words[at].possessive && words[owner - 1].norm == "is" && it.name != null && it.name.endsWith(words[owner - 2].raw) }
                    if (subject != null) {
                        out[out.lastIndex] = NamedPerson(subject.name, words[at].norm, null, false)
                        continue
                    }
                    var next = at + 1
                    while (words.getOrNull(next)?.norm in setOf("is", "called", "named")) next++
                    val end = if (words[at].possessive || (next > at + 1 && words[next - 1].norm == "is")) next else nameEnd(words, next, own)
                    val phrase = owner?.takeIf { words[it].norm == "my" }?.let { words.subList(it, at).joinToString(" ") { w -> w.raw.lowercase() } + " " + words[at].raw.removeSuffix("'s") }
                    val name = if (end > next) text(words, next, end) else null
                    // "The doctor" and "a friend" are people too, but not clear ones: they have no phrase.
                    out += NamedPerson(name, words[at].norm.takeIf { phrase != null || name != null || isAnswer } ?: "", phrase, isPlural)
                    if (end > next) i = end
                    continue
                }
                if (!isAnswer && words[at].norm in ROLES) out += NamedPerson(null, "", null, false)
                val end = nameEnd(words, at, own)
                if (end == at) continue
                i = end
                if (words.getOrNull(at - 1)?.norm in PLACE_BEFORE) continue
                val isThing = isAnswer && !words[end - 1].possessive && words.getOrNull(end)?.norm in THING_VERBS
                out += NamedPerson(text(words, at, end), null, null, false, isDoubtful = isThing || !isPerson(words, at, end, isAnswer))
            }
            out
        }

        /** In the user's words every name inside a sentence counts. At its start, or in an answer full of dishes, the words around it must show a person. */
        private fun isPerson(words: List<SavedWord>, at: Int, end: Int, isAnswer: Boolean): Boolean {
            val next = words.getOrNull(end)
            val acts = words[end - 1].possessive || (next != null && !next.afterBreak && ((SavedMemoryText.looksLikeVerb(next.norm) && next.norm != "ideas") || next.norm in PAST || (next.norm == "and" && words.getOrNull(end + 1)?.capital == true)))
            if (at == 0) return acts
            if (!isAnswer) return true
            // "With Basmati rice" is no person, "with Corin on Friday" is.
            val isAlone = next == null || next.afterBreak || next.norm in SavedMemoryText.SMALL || next.norm in SavedMemoryText.DATES
            return end - at <= 2 && (acts || (end - at == 1 && isAlone && words[at - 1].norm in PERSON_AFTER))
        }

        private fun nameEnd(words: List<SavedWord>, at: Int, own: Set<String>): Int {
            fun isName(i: Int) = words.getOrNull(i)?.let { it.capital && it.norm !in SavedMemoryText.SMALL && it.norm !in SavedMemoryText.DATES && it.norm !in own && (i > 0 || it.norm !in AskedFact.NOT_A_NAME) && it.norm != "jandal" && it.norm.length > 1 && SavedMemoryText.relation(it.norm) == null && '\'' !in it.norm } == true
            var end = at
            while (isName(end) && (end == at || (!words[end].afterBreak && !words[end - 1].possessive))) end++
            return end
        }

        private fun text(words: List<SavedWord>, from: Int, to: Int) = words.subList(from, to).joinToString(" ") { it.raw.removeSuffix("'s") }

        /** [name] as the user wrote it, with its macrons and accents. */
        private fun written(name: String, said: String): String {
            val parts = said.replace('\u2019', '\'').split(Regex("[^\\p{L}\\p{M}\\p{N}']+")).map { it.removeSuffix("'s") }
            return name.split(' ').joinToString(" ") { part -> parts.firstOrNull { p -> SavedMemoryText.words(p).singleOrNull()?.raw == part } ?: part }
        }
    }
}
