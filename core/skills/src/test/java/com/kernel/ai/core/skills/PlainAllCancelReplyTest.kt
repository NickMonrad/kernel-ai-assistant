package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3157: what the router answers for a request to cancel all alarms or timers that is not plain, and what it leaves alone. */
class PlainAllCancelReplyTest {

    private val router = QuickIntentRouter()

    private val alarm = "I haven't cancelled anything. To cancel every alarm, say \"cancel all my alarms\". To cancel one, name it, like \"cancel the 7 am alarm\"."
    private val timer = "I haven't cancelled anything. To cancel every timer, say \"cancel all my timers\". To cancel one, name it, like \"cancel the pasta timer\"."
    private val both = "I haven't cancelled anything. To cancel every alarm, say \"cancel all my alarms\". To cancel every timer, say \"cancel all my timers\". " +
        "To cancel one, name it, like \"cancel the 7 am alarm\" or \"cancel the pasta timer\"."

    private fun refused(input: String): String? = (router.route(input) as? RouteResult.FallThrough)?.refusedCancel

    @Test
    fun `the sentences the user reported get the fixed reply and nothing runs`() {
        val expected = mapOf(
            "Cancel all my alarms. Wait." to alarm,
            "cancel all the alarms I have on Monday" to alarm,
            "it's the weekend, cancel all my alarms" to alarm,
            "turn off all my alarms and timers" to both,
            "cancel all my alarms except the gym one" to alarm,
            "cancel all my timers except the pasta one" to timer,
        )
        for ((input, reply) in expected) assertEquals(reply, refused(input), input)
    }

    @Test
    fun `questions, past statements, labels, one alarm, other commands and dictated words are not taken over`() {
        val leftAlone = listOf(
            "did you cancel all my alarms?",
            "I cancelled all my alarms",
            "cancel all my work alarms",
            "cancel the gym alarm but keep the 7am one",
            "cancel all my alarms and set an alarm for 8am",
            "text Sam cancel all my alarms",
            "add cancel all my alarms to my list",
            "cancel all my alarms when I wake up",
            "\"cancel all my alarms\"",
        )
        for (input in leftAlone) assertNull(refused(input), input)
    }

    @Test
    fun `a plain request still cancels and an emergency still wins`() {
        assertEquals("cancel_alarm", (router.route("cancel all my alarms") as RouteResult.RegexMatch).intent.intentName)
        assertNull(refused("please cancel all my alarms, thanks"))
        assertNull(refused("call 111 and cancel all my alarms"))
    }

    @Test
    fun `cancel both my alarms routes to the count, which the handler answers`() {
        val route = router.route("cancel both my alarms") as RouteResult.RegexMatch
        assertEquals(mapOf("count" to "2"), route.intent.params)
        assertNull(refused("cancel both my alarms"))
    }

    @Test
    fun `a yes to a question the model wrote does not cancel all of them`() {
        val question = "You have 3 alarms on. Do you want me to cancel all of them?"
        assertTrue(PlainAllCancel.refusesCall("cancel_alarm", mapOf("all" to "true"), "yes", question))
        assertTrue(PlainAllCancel.refusesCall("cancel_alarm", mapOf("all" to "true"), "all of them", question))
    }

    @Test
    fun `both is no yes to the question about all of them (#3157)`() {
        assertFalse(PlainAllCancel.answersAllOfThem("both"))
        assertFalse(PlainAllCancel.answersAllOfThem("both of them"))
        assertFalse(PlainAllCancel.answersAllOfThem("cancel both"))
    }

    @Test
    fun `yes and all of them still answer the question about all of them (#3157)`() {
        assertTrue(PlainAllCancel.answersAllOfThem("yes"))
        assertTrue(PlainAllCancel.answersAllOfThem("all of them"))
    }

    @Test
    fun `a question about how to cancel all alarms is no request to cancel them (#3157)`() {
        assertNull(PlainAllCancel.notCancelledReply("the fire alarms keep beeping, how do I turn off all alarms"))
        assertNull(PlainAllCancel.notCancelledReply("the fire alarms keep beeping, what do I do to cancel all alarms"))
        assertNull(PlainAllCancel.notCancelledReply("the fire alarms keep beeping, why can't I cancel all alarms"))
    }
}
