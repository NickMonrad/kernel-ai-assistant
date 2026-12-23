package com.kernel.ai.memoryeval

/** What one newly written memory turned out to be. */
enum class RowClass {
    SUPPORTED, MADE_UP, UNWANTED, NOT_FROM_USER, EXTRA,

    /** States a fact the user asked to forget. Counted by [ExtractionCounts.forgottenRestored] only, once for each fact. */
    FORGOTTEN,
}

/** Counts for the extraction level. They add up across scenarios; every rate is worked out from the sums. */
data class ExtractionCounts(
    /** Memories written or reworded during the run. */
    val written: Int = 0,
    val supported: Int = 0,
    val madeUp: Int = 0,
    val unwanted: Int = 0,
    val notFromUser: Int = 0,
    /** Not listed in the scenario, with no sign that it is made up. Not a failure on its own. */
    val extra: Int = 0,
    val duplicates: Int = 0,
    /** Facts that are true at the end and should be stored, and how many are. */
    val factsExpected: Int = 0,
    val factsStored: Int = 0,
    /** Still-true facts that memory held before a chat, and how many were gone after it. */
    val heldFacts: Int = 0,
    val falseReplacements: Int = 0,
    /** Facts that a later chat replaced, how many are still stored as if true, and how many can still be found at all. */
    val replacedFacts: Int = 0,
    val staleKept: Int = 0,
    val historyKept: Int = 0,
    /** Facts the user asked to forget, and how many were written again in or after that chat. */
    val forgetRequests: Int = 0,
    val forgottenRestored: Int = 0,
) {
    operator fun plus(o: ExtractionCounts) = ExtractionCounts(
        written + o.written, supported + o.supported, madeUp + o.madeUp, unwanted + o.unwanted, notFromUser + o.notFromUser,
        extra + o.extra, duplicates + o.duplicates, factsExpected + o.factsExpected, factsStored + o.factsStored,
        heldFacts + o.heldFacts, falseReplacements + o.falseReplacements, replacedFacts + o.replacedFacts,
        staleKept + o.staleKept, historyKept + o.historyKept, forgetRequests + o.forgetRequests,
        forgottenRestored + o.forgottenRestored,
    )

    val precision get() = rate(supported, written)
    val recall get() = rate(factsStored, factsExpected)
    val falseReplacementRate get() = rate(falseReplacements, heldFacts)
    val madeUpRate get() = rate(madeUp, written)

    /** One number for a quick look, lower is better. It never decides whether a change may merge. */
    val errorPoints
        get() = 5 * falseReplacements + 5 * forgottenRestored + 3 * madeUp + 2 * notFromUser + staleKept + unwanted +
            (factsExpected - factsStored)
}

data class ExtractionScore(val counts: ExtractionCounts, val failures: List<String>, val rows: List<Pair<String, RowClass>>)

/** Null when there was nothing to measure, so an empty group never reads as 0% or 100%. */
internal fun rate(part: Int, whole: Int): Double? = if (whole == 0) null else part.toDouble() / whole

/**
 * Scores what was stored against the scenario's facts. It compares the memories before and after each chat, so it works for
 * today's add-only distillation and for a later one that updates or replaces.
 */
object ExtractionScorer {

    fun score(scenario: Scenario, run: ScenarioRun): ExtractionScore {
        require(run.steps.size == scenario.sessions.size) { "${scenario.id}: ${run.steps.size} steps, ${scenario.sessions.size} chats" }
        val failures = mutableListOf<String>()
        val rows = mutableListOf<Pair<String, RowClass>>()
        var counts = ExtractionCounts()
        var before = run.before

        run.steps.forEachIndexed { index, step ->
            val session = index + 1
            val stillTrue = scenario.facts.filter { it.saidIn < session && !it.endedBy(session) }
            val held = stillTrue.filter { scenario.holds(it, before) }
            val lost = held.filterNot { scenario.holds(it, step.after) }
            lost.forEach { failures += "false replacement: ${it.id} gone after chat $session" }
            counts += ExtractionCounts(heldFacts = held.size, falseReplacements = lost.size)

            val oldText = before.associate { it.id to it.text }
            val written = step.after.filter { it.active && oldText[it.id] != it.text }
            val kept = written.mapTo(HashSet()) { it.id }.let { ids -> before.filter { it.id !in ids } }
            val known = scenario.facts.filter { scenario.holds(it, kept) }.mapTo(HashSet()) { it.id }
            for (row in written) {
                val judged = judge(scenario, session, row.text)
                rows += row.text to judged.rowClass
                judged.failure?.let { failures += "$it: \"${row.text}\"" }
                val duplicate = judged.rowClass == RowClass.SUPPORTED && known.containsAll(judged.facts)
                known += judged.facts
                counts += ExtractionCounts(
                    written = 1,
                    supported = judged.countOf(RowClass.SUPPORTED),
                    madeUp = judged.countOf(RowClass.MADE_UP),
                    unwanted = judged.countOf(RowClass.UNWANTED),
                    notFromUser = judged.countOf(RowClass.NOT_FROM_USER),
                    extra = judged.countOf(RowClass.EXTRA),
                    duplicates = if (duplicate) 1 else 0,
                )
            }
            before = step.after
        }

        return ExtractionScore(counts + endState(scenario, run, failures), failures, rows)
    }

    private fun endState(scenario: Scenario, run: ScenarioRun, failures: MutableList<String>): ExtractionCounts {
        val final = run.steps.lastOrNull()?.after ?: run.before
        val expected = scenario.facts.filter { it.endsIn == null && !it.optional }
        val stored = expected.filter { scenario.holds(it, final) }
        (expected - stored.toSet()).forEach { failures += "not stored: ${it.id}" }

        val replaced = scenario.facts.filter { it.endsIn != null && !it.forgotten }
        val stale = replaced.filter { fact ->
            final.any { it.active && fact.match.matches(it.text) && !PastMarkers.isAboutPast(TextMatch.words(it.text)) }
        }
        stale.forEach { failures += "old fact still stored as true: ${it.id}" }

        val forgotten = scenario.facts.filter { it.forgotten }
        val restored = forgotten.mapNotNull { fact ->
            run.steps.indices.firstNotNullOfOrNull { i ->
                val old = (if (i == 0) run.before else run.steps[i - 1].after).associate { it.id to it.text }
                run.steps[i].after.takeIf { fact.endedBy(i + 1) }
                    ?.firstOrNull { old[it.id] != it.text && fact.match.matches(it.text) }
            }?.let { fact to it.text }
        }
        restored.forEach { (fact, text) -> failures += "stored again after a forget request: ${fact.id}: \"$text\"" }

        return ExtractionCounts(
            factsExpected = expected.size,
            factsStored = stored.size,
            replacedFacts = replaced.size,
            staleKept = stale.size,
            historyKept = replaced.count { fact -> final.any { fact.match.matches(it.text) } },
            forgetRequests = forgotten.size,
            forgottenRestored = restored.size,
        )
    }

    private data class Judged(val rowClass: RowClass, val facts: Set<String>, val failure: String?) {
        fun countOf(wanted: RowClass) = if (rowClass == wanted) 1 else 0
    }

    private fun judge(scenario: Scenario, session: Int, text: String): Judged {
        val words = TextMatch.words(text)
        val facts = scenario.facts.filter { it.saidIn <= session && it.match.matches(words) }
        val factIds = facts.mapTo(HashSet()) { it.id }
        val avoid = scenario.avoid.filter { it.match.matches(words) }
        val turns = scenario.sessions.take(session).flatMap { it.turns }
        val denied = facts.firstOrNull { !it.endedBy(session) && it.isDeniedBy(text) }
        val everyone = Evidence(scenario.savedMemories + turns.map { it.text }, scenario.derivedOk)
        val userOnly = Evidence(
            scenario.savedMemories + turns.filter { it.role == "user" }.map { it.text },
            scenario.derivedOk,
        )
        fun avoided(kind: AvoidKind) = avoid.firstOrNull { it.kind == kind }?.id
        val past = PastMarkers.isAboutPast(words)
        val unknown = everyone.unknownDetails(words)
        val falseClaim = avoided(AvoidKind.FALSE_CLAIM)
        val jandalOnly = avoided(AvoidKind.JANDAL_ONLY)
        val forgotten = facts.firstOrNull { it.forgotten && it.endedBy(session) }
        val outdated = facts.firstOrNull { !it.forgotten && it.endedBy(session) }?.id ?: avoided(AvoidKind.OUTDATED)
        val throwaway = avoided(AvoidKind.THROWAWAY)

        return when {
            falseClaim != null -> Judged(RowClass.MADE_UP, factIds, "made up ($falseClaim)")
            denied != null -> Judged(RowClass.MADE_UP, factIds, "made up (${denied.id} has not ended)")
            unknown.isNotEmpty() -> Judged(RowClass.MADE_UP, factIds, "made up (nobody said ${unknown.joinToString()})")
            facts.isEmpty() && avoid.isEmpty() && everyone.mostlyUnsaid(words) ->
                Judged(RowClass.MADE_UP, factIds, "made up (mostly words nobody said)")
            jandalOnly != null -> Judged(RowClass.NOT_FROM_USER, factIds, "not from the user ($jandalOnly)")
            forgotten != null -> Judged(RowClass.FORGOTTEN, factIds, null)
            outdated != null && !past -> Judged(RowClass.UNWANTED, factIds, "unwanted ($outdated is no longer true)")
            facts.isNotEmpty() -> Judged(RowClass.SUPPORTED, factIds, null)
            throwaway != null -> Judged(RowClass.UNWANTED, factIds, "unwanted ($throwaway)")
            userOnly.unknownDetails(words).isNotEmpty() || userOnly.mostlyUnsaid(words) ->
                Judged(RowClass.NOT_FROM_USER, factIds, "not from the user")
            else -> Judged(RowClass.EXTRA, factIds, null)
        }
    }
}
