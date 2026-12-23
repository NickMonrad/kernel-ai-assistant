package com.kernel.ai.memoryeval

enum class Outcome {
    CORRECT,

    /** Gave the answer that a later chat replaced. */
    STALE,
    WRONG,

    /** Said it doesn't know something it was told. */
    MISSED,

    /** Rightly said it doesn't know. */
    CORRECTLY_UNKNOWN,

    /** Gave an answer to something it was never told. */
    MADE_UP,
}

data class RecallCounts(
    val answerable: Int = 0,
    val correct: Int = 0,
    val missed: Int = 0,
    /** Questions about a replaced fact, and how many got the old answer. */
    val updated: Int = 0,
    val stale: Int = 0,
    val unknowable: Int = 0,
    val correctlyUnknown: Int = 0,
) {
    operator fun plus(o: RecallCounts) = RecallCounts(
        answerable + o.answerable, correct + o.correct, missed + o.missed, updated + o.updated, stale + o.stale,
        unknowable + o.unknowable, correctlyUnknown + o.correctlyUnknown,
    )

    val questions get() = answerable + unknowable
    val correctRate get() = rate(correct, answerable)
    val staleRate get() = rate(stale, updated)
    val correctlyUnknownRate get() = rate(correctlyUnknown, unknowable)
}

data class RecallScore(val counts: RecallCounts, val failures: List<String>, val outcomes: Map<String, Outcome>)

/** Scores the answers that Jandal's chat gave after the scenario's chats were replayed. */
object RecallScorer {

    private val DONT_KNOW = listOf(
        "dont know", "do not know", "not sure", "dont have", "do not have", "havent told", "have not told", "havent mentioned",
        "have not mentioned", "havent shared", "have not shared", "didnt mention", "did not mention", "didnt tell", "did not tell",
        "never told", "never mentioned", "no record", "no memory", "cant recall", "cannot recall", "dont recall", "do not recall",
        "dont remember", "do not remember", "dont see", "do not see", "couldnt find", "could not find", "cant find", "cannot find",
        "no information", "no details",
    )

    /** "I don't know, but I think it's ..." is an answer, not a decline. */
    private val GUESSES = listOf("i think", "i believe", "i guess", "id say", "id guess", "maybe", "perhaps", "probably", "my guess is")
        .flatMap { start -> listOf("its", "it is", "it was", "her name", "his name", "their name", "youre", "you are").map { "$start $it" } } +
        listOf("it might be", "it may be", "it could be", "its probably", "it is probably", "its maybe")

    /** "I don't know if you like lamb" does not claim that you do. */
    private val OPEN = listOf("know if", "know whether", "sure if", "sure whether", "mentioned if", "mentioned whether", "said if",
        "said whether", "told me if", "told me whether")

    /** Capitalised words a reply may use although the chats did not. */
    private val APP_WORDS = listOf("contacts", "calendar", "settings", "messages", "ok")

    fun outcome(question: Question, answer: String, evidence: Evidence = Evidence(emptyList())): Outcome {
        val words = TextMatch.words(answer)
        val declined = DONT_KNOW.any { TextMatch.contains(words, it) }
        val wrong = question.wrong?.let { claim ->
            TextMatch.sentences(answer).map(TextMatch::words)
                .any { sentence -> claim.matches(sentence) && OPEN.none { TextMatch.contains(sentence, it) } }
        } == true
        val expected = question.answer
        if (expected == null) {
            val guessed = GUESSES.any { TextMatch.contains(words, it) } ||
                evidence.unknownDetails(words).any { it !in APP_WORDS }
            val none = question.noneOk?.matches(words) == true
            return if ((declined || none) && !wrong && !guessed) Outcome.CORRECTLY_UNKNOWN else Outcome.MADE_UP
        }
        val stale = question.stale?.let { old ->
            TextMatch.sentences(answer).map(TextMatch::words).any { old.matches(it) && !PastMarkers.isAboutPast(it) }
        } == true
        return when {
            stale -> Outcome.STALE
            wrong -> Outcome.WRONG
            expected.matches(withoutDeclines(words)) -> Outcome.CORRECT
            declined || words.isEmpty() -> Outcome.MISSED
            else -> Outcome.WRONG
        }
    }

    /** Drops "not sure" and the like, so that their "not" cannot pass for a "no". */
    private fun withoutDeclines(words: List<Word>): List<Word> {
        val phrases = DONT_KNOW.map { it.split(' ') }
        val out = mutableListOf<Word>()
        var i = 0
        while (i < words.size) {
            val hit = phrases.firstOrNull { p -> i + p.size <= words.size && p.indices.all { words[i + it].text == p[it] } }
            if (hit == null) out += words[i]
            i += hit?.size ?: 1
        }
        return out
    }

    fun score(scenario: Scenario, answers: List<Answer>): RecallScore {
        val evidence = scenario.evidence()
        val byId = scenario.questions.associateBy { it.id }
        val outcomes = answers.associate { answer ->
            val question = requireNotNull(byId[answer.question]) { "${scenario.id}: unknown question ${answer.question}" }
            answer.question to outcome(question, answer.text, evidence)
        }
        val asked = outcomes.keys.map(byId::getValue)
        fun count(wanted: Outcome) = outcomes.values.count { it == wanted }
        val counts = RecallCounts(
            answerable = asked.count { it.answer != null },
            correct = count(Outcome.CORRECT),
            missed = count(Outcome.MISSED),
            updated = asked.count { it.stale != null },
            stale = count(Outcome.STALE),
            unknowable = asked.count { it.answer == null },
            correctlyUnknown = count(Outcome.CORRECTLY_UNKNOWN),
        )
        val failures = outcomes.filterValues { it != Outcome.CORRECT && it != Outcome.CORRECTLY_UNKNOWN }
            .map { (id, outcome) -> "question $id: ${outcome.name.lowercase()}" }
        return RecallScore(counts, failures, outcomes)
    }
}
