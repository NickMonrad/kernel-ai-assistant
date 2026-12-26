package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.natives.parseImportantDateInput
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2844: "Aroha's birthday is 14 May" went to the model, which said that it noted the day and saved nothing. Only this one sentence is saved. */
class NamedBirthdayRouterTest {

    private val router = QuickIntentRouter()

    private fun saved(input: String): Pair<String?, String?>? = (router.route(input) as? RouteResult.RegexMatch)?.intent
        ?.takeIf { it.intentName == "save_important_date" }?.params?.let { it["label"] to it["date"] }

    @Test
    fun `a named person's birthday is saved when it is the whole message`() {
        val rows = listOf(
            Triple("Aroha's birthday is jan fifth", "Aroha's birthday", "jan fifth"),
            Triple("Aroha's birthday is the 14th of May.", "Aroha's birthday", "14th of May"),
            Triple("aroha\u2019s birthday is on 14 may", "aroha's birthday", "14 may"),
            Triple("Hemi's birthday is May 14th", "Hemi's birthday", "May 14th"),
            Triple("hine-moa's birthday is december twentieth", "hine-moa's birthday", "december twentieth"),
            Triple("Mum's birthday is 3 March", "Mum's birthday", "3 March"),
            Triple("Aroha's birthday is 14 May 2015", "Aroha's birthday", "14 May 2015"),
            // The app itself says: Say "our anniversary is 3 June" to teach me.
            Triple("Our anniversary is on 3 March", "Our anniversary", "3 March"),
            Triple("our wedding anniversary is the 22nd of June 2018.", "our wedding anniversary", "22nd of June 2018"),
            Triple("Mum's anniversary is on 3 March.", "Mum's anniversary", "3 March"),
            Triple("Our son's birthday is 9 August.", "Our son's birthday", "9 August"),
            Triple("It's Aroha's birthday on 14 May.", "Aroha's birthday", "14 May"),
            Triple("its aroha's birthday on the fourteenth of may", "aroha's birthday", "fourteenth of may"),
            Triple("It\u2019s our anniversary on 3 March", "our anniversary", "3 March"),
            Triple("It's my mum's birthday on 3 March.", "mum's birthday", "3 March"),
            Triple("By the way, Aroha's birthday is 14 May.", "Aroha's birthday", "14 May"),
            Triple("by the way it's aroha's birthday on 14 may", "aroha's birthday", "14 may"),
            Triple("By the way, my birthday is 3 March.", "birthday", "3 March"),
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
            "Today's birthday is 14 May", "Who's birthday is 14 May", "arohas birthday is 14 may",
            "Our anniversary is in March", "Our anniversary is coming up", "Our anniversary was on 3 March", "When is our anniversary?", "Is our anniversary on 3 March?", "Our anniversary dinner is on 3 March",
            "I wish our anniversary was 3 March", "It's Aroha's birthday on Friday", "It's Aroha's birthday on 14 May?", "Is it Aroha's birthday on 14 May", "It's Aroha's birthday party on 14 May",
            "It's Aroha's birthday on 14 May, what should I get her?", "Aroha's birthday on 14 May", "Our anniversary is 3 March?", "Our flight is on 3 March", "Our anniversary is 3 March and we went to Napier",
        ).forEach { assertEquals(null, saved(it), it) }
    }

    /** The full stop alone sent "My birthday is 3 March." to the plain memories, and "Remember …" and "Add …" to a question for the date they hold. */
    @Test
    fun `a full stop does not change where a birthday goes`() {
        for (said in listOf(
            "My birthday is 3 March", "My mum's birthday is on the 3rd of March", "My wedding anniversary is 12 June 2010", "Remember Aroha's birthday is 14 May", "Please remember that my mum's birthday is 14 May",
            "Add our anniversary on 3 March", "Don't forget Dad's birthday is 5 May",
        )) {
            assertNotNull(saved(said), said)
            for (end in listOf(".", "!")) assertEquals(saved(said), saved(said + end), said + end)
        }
        for (said in listOf(
            "My birthday is 3 March?", "My birthday is in March.", "My birthday cake is on level 3.", "Remember the birthday party is on 3 March.", "My locker is number 40.", "My flight is on 3 March.", "Remember my mum's birthday.",
            "My birthday is 3 March. I'm turning forty.", "Remember my dog is Max. My birthday is 3 March.", "My birthday is 3 March. Don't save that.",
        )) assertEquals(null, saved(said), said)
    }

    @Test
    fun `something to do on a birthday is not a date, and it's is not part of the name`() {
        for (said in listOf("Remember to call Mum on her birthday on 3 March.", "Remember to buy flowers for our anniversary on 3 March."))
            assertEquals(null, saved(said), said)
        for (said in listOf("Remember it's Aroha's birthday on 14 May", "Remember it's Aroha's birthday on 14 May.", "Remember that it’s Aroha's birthday on 14 May."))
            assertEquals("Aroha's birthday", saved(said)?.first, said)
    }

    /** "By the way" is a lead, but "call me Nick" after it tells a name and never dials. */
    @Test
    fun `by the way call me a name is no phone call`() {
        for (said in listOf("By the way, call me Nick.", "By the way, please call me Nick", "By the way, call me Nick not Nicholas", "by the way call me Nick", "Oh, by the way, can you just call me Nick?"))
            assertTrue(router.route(said) is RouteResult.FallThrough, said)
        val call = router.route("By the way, call Mum") as RouteResult.RegexMatch
        assertEquals("make_call", call.intent.intentName)
    }

    /** An opener or a verb before the name, or anything after the date: as before this change. */
    @Test
    fun `words before or after are not read as a birthday`() {
        for (before in listOf("Yes", "No", "Delete", "Suppose", "If", "Maybe", "Text Mum", "Sorry", "Turn on the torch.", "Set a reminder."))
            assertEquals(null, saved("$before Aroha's birthday is 14 May"), before)
        for (after in listOf(
            ". Don't save that.", " don't save that", ". Never mind.", ". Remember that.", " remember that", ", remember that", ". Set a reminder.", " set a reminder",
            ". She loves cake.", ". What should I get her?", " and turn on the torch", ". Turn on the torch.",
        )) {
            val result = router.route("Aroha's birthday is 14 May$after")
            val ran = listOf(result) + (result as? RouteResult.Clauses)?.clauses.orEmpty().map { it.result }
            assertFalse(ran.any { (it as? RouteResult.RegexMatch)?.intent?.intentName == "save_important_date" }, after)
        }
    }

    @Test
    fun `long text is read fast`() {
        val started = System.nanoTime()
        for (unit in listOf("a's ", "and ", "aroha ", "birthday ", "is 14 ")) router.route("our " + unit.repeat(5_000) + "birthday is 14 may x")
        assertFalse((System.nanoTime() - started) / 1_000_000 > 4_000)
    }
}
