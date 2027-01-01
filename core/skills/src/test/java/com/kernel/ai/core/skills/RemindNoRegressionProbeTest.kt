package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate

/**
 * #2893, #2898 round 3: the no-regression probe for the remind routes. Each row of `router/remind_no_regression.tsv` pins the
 * route main gives, unless the row is intended (column 2 is 1): an intended row pins this branch's route, which is a fix or a
 * fall-through (a known wrong main answer, 2, is a snapshot too: it is not an expectation). Hold-out golden phrases are not in the file (they stay blind). The clock is Friday 27 Nov 2026 14:00.
 */
class RemindNoRegressionProbeTest {

    private val router = QuickIntentRouter(
        intentContractRegistry = IntentContractRegistry(),
        clock = { LocalDate.of(2026, 11, 27).atTime(14, 0) },
    )

    @Test
    fun `each remind phrase routes as main does, or as the intended fix does`() {
        val text = javaClass.classLoader?.getResourceAsStream("router/remind_no_regression.tsv")
            ?.bufferedReader()?.use { it.readText() }
        checkNotNull(text) { "missing router/remind_no_regression.tsv" }
        val failures = mutableListOf<String>()
        var rows = 0
        for (line in text.lines()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val cols = line.split("\t")
            check(cols.size == 5) { "row has ${cols.size} columns, expected 5: ${cols[0]}" }
            val (phrase, intended, mainRoute, _, branchRoute) = cols
            // 1: an intended change; 2: a known wrong main answer, a snapshot of this branch's route. Both pin the branch route.
            val expected = if (intended == "1" || intended == "2") branchRoute else mainRoute
            rows++
            // The rows were recorded before Clauses had takenBack (#2956) and FallThrough had later (#2703). Only an empty one is dropped.
            val actual = router.route(phrase).toString().replace(", takenBack=null)", ")").replace(", refusedCancel=null)", ")").replace(", later=null)", ")")
                // Nor did a reminder say that it can't repeat (#3012). The rest of the route is still compared.
                .replace(Regex(", ${RepeatWords.PARAM}=[a-z ]+"), "")
            if (actual != expected) failures += "$phrase\n  expected: $expected\n  actual:   $actual"
        }
        assertEquals(emptyList<String>(), failures, "$rows rows; regressions or changes:\n" + failures.joinToString("\n"))
    }
}
