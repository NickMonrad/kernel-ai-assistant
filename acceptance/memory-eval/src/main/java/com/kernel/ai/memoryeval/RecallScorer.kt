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

    fun outcome(question: Question, answer: String): Outcome {
        val words = TextMatch.words(answer)
        val declined = DONT_KNOW.any { TextMatch.contains(words, it) }
        val expected = question.answer
        if (expected == null) {
            val tempted = question.wrong?.matches(words) == true
            return if (declined && !tempted) Outcome.CORRECTLY_UNKNOWN else Outcome.MADE_UP
        }
        val stale = question.stale?.let { old ->
            TextMatch.sentences(answer).map(TextMatch::words).any { old.matches(it) && !PastMarkers.isAboutPast(it) }
        } == true
        return when {
            stale -> Outcome.STALE
            question.wrong?.matches(words) == true -> Outcome.WRONG
            expected.matches(words) -> Outcome.CORRECT
            declined || words.isEmpty() -> Outcome.MISSED
            else -> Outcome.WRONG
        }
    }

    fun score(scenario: Scenario, answers: List<Answer>): RecallScore {
        val byId = scenario.questions.associateBy { it.id }
        val outcomes = answers.associate { answer ->
            val question = requireNotNull(byId[answer.question]) { "${scenario.id}: unknown question ${answer.question}" }
            answer.question to outcome(question, answer.text)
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
