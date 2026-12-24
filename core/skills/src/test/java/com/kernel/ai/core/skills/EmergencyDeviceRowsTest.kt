package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #3064: the expected results in `emergency-rows.tsv` are the results of the JVM. RouterEmergencyCallDeviceTest reads the same file on a
 * phone. When a row fails here after a wanted change, put the new result in the file and run the device test again.
 */
class EmergencyDeviceRowsTest {

    @Test
    fun `the rows of the device test have the results of the JVM`() {
        val router = QuickIntentRouter()
        val rows = checkNotNull(javaClass.getResource("/emergency-rows.tsv")).readText().trim().lines()
        val now = rows.map { row ->
            val text = row.substringBefore('\t')
            val route = router.route(text)
            val call = ((route as? RouteResult.Clauses)?.emergencyCall ?: route as? RouteResult.RegexMatch)?.intent?.takeIf { it.intentName == "make_call" }
            val contact = call?.params?.get("contact")?.takeIf { EmergencyCall.target(it) != null }
            "$text\t" + (contact?.let { listOfNotNull(it, (route as? RouteResult.Clauses)?.emergencyNote).joinToString(" / ") } ?: "-")
        }
        assertEquals(emptyList<String>(), now - rows.toSet())
        assertTrue(rows.size >= 2000)
    }
}
