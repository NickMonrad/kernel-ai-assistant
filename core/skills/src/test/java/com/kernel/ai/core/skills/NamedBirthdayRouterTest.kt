package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.natives.parseImportantDateInput
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

/** #2844: "Aroha's birthday is 14 May" went to the model, which said that it noted the day and saved nothing. */
class NamedBirthdayRouterTest {

    private val router = QuickIntentRouter()

    private fun saved(input: String): Pair<String?, String?>? = (router.route(input) as? RouteResult.RegexMatch)?.intent
        ?.takeIf { it.intentName == "save_important_date" }?.params?.let { it["label"] to it["date"] }

    @Test
    fun `a named person's birthday or anniversary is saved`() {
        val rows = listOf(
            Triple("Aroha's birthday is jan fifth", "Aroha's birthday", "jan fifth"),
            Triple("Aroha's birthday is the 14th of May.", "Aroha's birthday", "14th of May"),
            Triple("aroha\u2019s birthday is on 14 may", "aroha's birthday", "14 may"),
            Triple("arohas birthday is on the 14th of may", "arohas birthday", "14th of may"),
            Triple("Hemi Smith's birthday is May 14th", "Hemi Smith's birthday", "May 14th"),
            Triple("Mum and Dad's wedding anniversary is on 3 March", "Mum and Dad's wedding anniversary", "3 March"),
            Triple("Our anniversary is 3 March 2015", "Our anniversary", "3 March 2015"),
            Triple("the boss's birthday is the third of march", "boss's birthday", "third of march"),
            Triple("James' birthday is december twentieth", "James' birthday", "december twentieth"),
            Triple("Mum's birthday is 3 March", "Mum's birthday", "3 March"),
        )
        for ((said, label, date) in rows) {
            assertEquals(label to date, saved(said), said)
            assertNotNull(parseImportantDateInput(date), date)
        }
    }

    @Test
    fun `anything else about a birthday is not saved as a date`() {
        listOf(
            "Aroha's birthday is in 2 weeks", "Aroha's birthday is 2 weeks away", "Aroha's birthday is on Friday", "Aroha's birthday is tomorrow", "Aroha's birthday is in May",
            "Aroha's birthday was amazing", "Is Aroha's birthday on 14 May", "Aroha's birthday is 14 May?", "When is Aroha's birthday", "Her birthday is 14 May",
            "I think Aroha's birthday is 14 May", "Jo said Aroha's birthday is 14 May", "If Aroha's birthday is 14 May I'll be away", "Aroha's birthday isn't 14 May",
            "Aroha's birthday party is 14 May", "What's planned if Aroha's birthday is 14 May", "Whose birthday is 14 May", "Maybe Aroha's birthday is 14 May", "Next year's birthday is 14 May",
        ).forEach { assertEquals(null, saved(it), it) }
    }

    @Test
    fun `long text is read fast`() {
        val started = System.nanoTime()
        for (unit in listOf("a's ", "and ", "aroha ", "birthday ", "is 14 ")) router.route("our " + unit.repeat(5_000) + "birthday is 14 may x")
        assertFalse((System.nanoTime() - started) / 1_000_000 > 4_000)
    }
}
