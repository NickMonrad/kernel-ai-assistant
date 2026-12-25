package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.slot.CONTACT_CHOICE_SLOT
import com.kernel.ai.core.skills.slot.ContactChoiceResolver
import com.kernel.ai.core.skills.slot.placeReplyRunsOtherCommandWithoutLookup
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

    /** Batch 15-4: each new question lets go of a call for help, so it reaches the dialler and never a contact or a place. */
    @Test
    fun `every call of the rows ends a did-you-mean, destination or weather question`() {
        val router = QuickIntentRouter()
        val calls = checkNotNull(javaClass.getResource("/emergency-rows.tsv")).readText().trim().lines()
            .filterNot { it.endsWith("\t-") }.map { it.substringBefore('\t') }
        val kept = calls.flatMap { text ->
            val route = router.route(text)
            listOfNotNull(
                "did you mean".takeIf { !router.isEmergencyCall(text, answerTo = CONTACT_CHOICE_SLOT) && !ContactChoiceResolver.isCommandRoute(route) },
                "destination".takeIf { !placeReplyRunsOtherCommandWithoutLookup(text, route, "navigate_to", "destination") },
                "weather".takeIf { !placeReplyRunsOtherCommandWithoutLookup(text, route, "get_weather", "location") },
            ).map { "$it: $text" }
        }
        assertEquals(emptyList<String>(), kept)
        assertTrue(calls.size >= 1000, "${calls.size}")
    }
}
