package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.time.LocalDateTime

/** #2826, #3047, #3012: a reminder or an alarm is set for the day and the time that were said, or it asks. */
class DateWithoutYearRouterTest {

    /** Tue 29 Dec 2026 20:00. */
    private val now = LocalDateTime.of(2026, 12, 29, 20, 0)

    private fun route(phrase: String) = QuickIntentRouter(clock = { now }, intentContractRegistry = IntentContractRegistry()).route(phrase)

    private fun params(phrase: String): Map<String, String> =
        assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, route(phrase), phrase).intent.params

    private fun asked(phrase: String): QuickIntentRouter.RouteResult.NeedsSlot =
        assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, route(phrase), phrase)

    @ParameterizedTest
    @CsvSource(
        "set a reminder to ring the vet on 5 March at 9am,5 March",
        "could you set a reminder to ring the vet on 5 march at 9am please,5 March",
        "hey jandal set a reminder to ring the vet on march 5 at 9am,5 March",
        "set a reminder to ring the vet on the fifth of march at nine am,5 March",
        "set a reminder to ring the vet on the 20th at 9am,20th",
        "set a reminder to ring the vet on 29 December at 9am,29 December",
        "set a reminder to ring the vet on 29 February at 9am,29 February",
        "set a reminder to ring the vet on 31 January at 9am,31 January",
        "set a reminder to ring the vet on 31 June at 9am,31 June",
        "remind me to ring the vet at 9am 1 March,1 March",
        "remind me to ring the vet on 1/3 at 9am,1 March",
        "remind me to ring the vet on 5 March for 9am,5 March",
        "don't forget to ring the vet on 1 March at 9am,1 March",
    )
    fun `a reminder keeps its date, and the title does not have it`(phrase: String, day: String) {
        val p = params(phrase)
        assertEquals(listOf("ring the vet", day, "9:00"), listOf(p["item"], p["day"], p["time"]))
        assertNull(p[DAY_CONFLICT_PARAM])
    }

    @ParameterizedTest
    @CsvSource(
        "set an alarm for 7am on Tuesday 2 March,2 March 2027,7:00",
        "set an alarm for 7am on 1/3,1 March 2027,7:00",
        "wake me up at 7am on 1/3,1 March 2027,7:00",
        "set an alarm for 11:30pm on Tuesday 29 December,29 December 2026,23:30",
    )
    fun `an alarm takes the date with its year`(phrase: String, day: String, time: String) {
        val p = params(phrase)
        assertEquals(listOf(day, time, null), listOf(p["day"], p["time"], p["label"]))
    }

    @Test
    fun `a weekday that does not fit the date is asked`() {
        for (phrase in listOf("set a reminder to ring the vet on Monday 2 March at 9am", "set an alarm for 7am on Monday 2 March")) {
            assertEquals(
                "The 2nd of March is a Tuesday. Did you mean Tuesday the 2nd of March, or Monday the 1st of March?",
                params(phrase)[DAY_CONFLICT_PARAM],
                phrase,
            )
        }
    }

    @Test
    fun `without a time the date is kept and the time is asked`() {
        for (phrase in listOf("remind me to renew my licence on 5 March", "remind me to renew my licence on March 5", "don't forget to renew my licence on 5 march")) {
            val asked = asked(phrase)
            assertEquals("time", asked.missingSlot.name, phrase)
            assertEquals(mapOf("item" to "renew my licence", "day" to "5 March"), asked.intent.params, phrase)
        }
    }

    /** The route of each sentence was right before #2826. */
    @ParameterizedTest
    @CsvSource(
        "remind me to give the kids 1/2 a tablet at 5pm,give the kids 1/2 a tablet,,17:00",
        "remind me to bake with 1/3 cup flour at 5pm,bake with 1/3 cup flour,,17:00",
        "remind me to take 1/2 on monday at 5pm,take 1/2,monday,17:00",
        "remind me to leave the heater on 24/7 at 5pm,leave the heater on 24/7,,17:00",
        "remind me to buy 2 mars bars at 5pm,buy 2 mars bars,,17:00",
        "remind me to buy 2 july tickets at 5pm,buy 2 july tickets,,17:00",
        "remind me to watch the 4th of july fireworks at 9pm,watch the 4th of july fireworks,,21:00",
        "remind me to watch march of the penguins at 8pm,watch march of the penguins,,20:00",
        "remind me to email may at 5pm,email may,,17:00",
        "remind me to go to the 3rd floor at 5pm,go to the 3rd floor,,17:00",
        "remind me to pick up the 1st prize at 5pm,pick up the 1st prize,,17:00",
        "remind me to read may 5 pages at 9pm,read may 5 pages,,21:00",
        "remind me to pay the 5 march bill at 5pm,pay the 5 march bill,,17:00",
        "remind me to pay the 2030 bill at 5pm,pay the 2030 bill,,17:00",
        "remind me to ring manaaki on 021 555 0199 at 5pm,ring manaaki on 021 555 0199,,17:00",
        "remind me to buy 8 or 9 apples at 5pm,buy 8 or 9 apples,,17:00",
        "remind me to call jack or jill at 8pm,call jack or jill,,20:00",
        "remind me to buy the everyday mugs at 5pm,buy the everyday mugs,,17:00",
        "remind me at 5pm to clean every room,clean every room,,17:00",
        "remind me to take the bins out tomorrow at 12am,take the bins out,tomorrow,0:00",
        "remind me tomorrow at 12:30 to take the bins out,take the bins out,tomorrow,12:30",
        "remind me at 7 or so to call mum,call mum,tomorrow,19:00",
        "remind me at 14:00 this arvo to call mum,call mum,,14:00",
        "remind me to buy milk and bread on 5 march at 9am,buy milk and bread,5th March,9:00",
        "remind me tonight at 9 to confirm the booking on 1 march,confirm the booking on 1 march,today,21:00",
    )
    fun `a reminder that was right stays`(phrase: String, item: String, day: String?, time: String) {
        val p = params(phrase)
        assertEquals(listOf(item, day, time), listOf(p["item"], p["day"], p["time"]))
        assertNull(p[RepeatWords.PARAM])
    }

    @Test
    fun `the date of an invoice stays in the task, and one that can mean either is not guessed`() {
        val p = params("remind me to pay the invoice from 1 March at 5pm")
        assertEquals("pay the invoice from 1 March", p["item"])
        assertNull(p["day"])
        for (phrase in listOf("remind me to book flights for 1 March at 5pm", "remind me on 5 march and 6 march at 9am to feed the cat")) {
            assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route(phrase), phrase)
        }
    }

    @Test
    fun `other requests with a date keep their route`() {
        assertEquals("remind me to call on 5 march at 9am", params("text aroha remind me to call on 5 march at 9am")["message"])
        assertEquals("anniversary", params("don't forget my anniversary is 5 march")["label"])
        assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, route("if sarah calls please set an alarm for 7am on 5 march"))
    }

    @ParameterizedTest
    @CsvSource(
        "remind me to call mum at 2030,20:30",
        "remind me at 1645 to call mum,16:45",
        "set an alarm for 0730,7:30",
        "set an alarm at 2030,20:30",
    )
    fun `four digits are a clock`(phrase: String, time: String) = assertEquals(time, params(phrase)["time"])

    @ParameterizedTest
    @ValueSource(
        strings = [
            "set an alarm for 2060", "remind me at 2575 to call mum", "remind me at 130 to call mum", "remind me at 09:00 this arvo to call mum",
            "set an alarm for 8pm or 9pm", "set an alarm for seven or eight", "remind me at 8 or 9 to call mum", "remind me to call mum at noon or 1pm",
            "remind me at lunchtime to call mum", "remind me at work to call mum",
        ],
    )
    fun `a time that is not one clock is asked`(phrase: String) {
        val asked = asked(phrase)
        assertEquals("time", asked.missingSlot.name)
        assertNull(asked.intent.params["time"])
    }

    @Test
    fun `one of two times keeps the day`() {
        assertEquals("tomorrow", asked("remind me to call mum at 7am or 7:30am tomorrow").intent.params["day"])
        assertEquals("tomorrow", asked("set an alarm for 8pm or 9pm tomorrow").intent.params["day"])
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "remind me tomorrow at 12 in the morning to take the bins out", "remind me to take the bins out tomorrow at 12 in the morning",
            "remind me tomorrow at half past 12 in the morning to take the bins out", "remind me tomorrow morning at 12 to take the bins out",
        ],
    )
    fun `12 in the morning of a named day is asked for a reminder, as for an alarm`(phrase: String) {
        val asked = asked(phrase)
        assertEquals("Midday or midnight?", asked.missingSlot.promptTemplate)
        assertEquals("take the bins out" to "tomorrow", asked.intent.params["item"] to asked.intent.params["day"])
    }

    @Test
    fun `tonight at 12 is midnight, and midday is noon`() {
        val tonight = params("remind me tonight at 12 to check the oven")
        assertEquals("tomorrow" to "00:00", tonight["day"] to tonight["time"])
        assertEquals("12:00", params("remind me to call mum tomorrow at midday")["time"])
    }

    @Test
    fun `an hour in words before a day is read`() {
        assertEquals("friday" to "7:00", params("set an alarm for seven on friday morning").let { it["day"] to it["time"] })
        assertEquals("call mum" to "16:45", params("remind me to call mum at quarter to five tonight").let { it["item"] to it["time"] })
    }

    @Test
    fun `every friday is marked, so the reply can say that it is set once`() {
        val alarm = params("set an alarm for every friday at 8pm")
        assertEquals(listOf("friday", "every friday", null), listOf(alarm["day"], alarm[RepeatWords.PARAM], alarm["label"]))
        val reminder = params("remind me to take the bins out every friday at 8pm")
        assertEquals(listOf("friday", "every friday", "take the bins out"), listOf(reminder["day"], reminder[RepeatWords.PARAM], reminder["item"]))
        assertEquals("daily", params("set a daily alarm for 7am")[RepeatWords.PARAM])
    }

    @Test
    fun `the reader gives the next such date`() {
        fun read(text: String, today: LocalDate = now.toLocalDate()) = SpokenDates.find(text, today).map { it.date }
        assertEquals(listOf(LocalDate.of(2027, 3, 1)), read("on 1/3"))
        assertEquals(listOf(LocalDate.of(2026, 12, 29)), read("29 December"))
        assertEquals(listOf(LocalDate.of(2027, 12, 28)), read("28 December"))
        assertEquals(listOf(LocalDate.of(2028, 2, 29)), read("the 29th of February"))
        assertEquals(listOf(LocalDate.of(2027, 1, 31)), read("the 31st", LocalDate.of(2027, 1, 31)))
        assertEquals(listOf<LocalDate?>(null), read("31 June"))
        assertEquals(listOf(LocalDate.of(2028, 3, 5)), read("5 March 2028"))
        assertTrue(read("at 5 march").isEmpty() && read("24/7").isEmpty() && read("march 5pm").isEmpty())
    }
}
