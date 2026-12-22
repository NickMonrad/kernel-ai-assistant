package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2957: a text or message request followed by a separate remember command. The second sentence is a command to Jandal,
 * so it does not end up in the message body. A two-sentence message keeps both sentences: a second sentence that is not
 * clearly a Jandal command (a pronoun, a conditional, a negation, a plain statement or a request to the recipient) stays
 * in the body, as before.
 */
class RouterMessageThenSaveTest {

    private val router = QuickIntentRouter()

    private fun param(result: RouteResult, name: String): String? =
        (result as? RouteResult.RegexMatch)?.intent?.params?.get(name)

    /** The message route, then the save, in that order: a joined request of two clauses. */
    private fun assertTextThenSave(input: String, message: String, content: String) {
        val result = router.route(input)
        assertInstanceOf(RouteResult.Clauses::class.java, result, input)
        val clauses = (result as RouteResult.Clauses).clauses
        assertEquals(2, clauses.size, input)
        val sms = clauses[0].result as RouteResult.RegexMatch
        assertEquals("send_sms", sms.intent.intentName, input)
        assertEquals(message, sms.intent.params["message"], input)
        val save = clauses[1].result as RouteResult.RegexMatch
        assertEquals("save_memory", save.intent.intentName, input)
        assertEquals(content, save.intent.params["content"], input)
    }

    /** One text route with its whole message body, as before this change. */
    private fun assertWholeBody(input: String, message: String) {
        val result = router.route(input)
        assertInstanceOf(RouteResult.RegexMatch::class.java, result, input)
        assertEquals("send_sms", (result as RouteResult.RegexMatch).intent.intentName, input)
        assertEquals(message, param(result, "message"), input)
    }

    @Test
    fun `a remember command after a text request runs and is not in the message body`() {
        assertTextThenSave(
            "Text Mum I'm running late. Remember my shed code is 4417.",
            "I'm running late",
            "my shed code is 4417",
        )
    }

    @Test
    fun `the same in lower case, as a voice transcript gives it`() {
        assertTextThenSave(
            "text mum i'm running late. remember my shed code is 4417.",
            "i'm running late",
            "my shed code is 4417",
        )
    }

    @Test
    fun `a saying or that message followed by a remember command runs the remember`() {
        assertTextThenSave(
            "Send a text to Mum saying I'm running late. Remember my shed code is 4417.",
            "I'm running late",
            "my shed code is 4417",
        )
        assertTextThenSave(
            "Message Aroha that I'm on the bus. Remember the gate code is 2290.",
            "I'm on the bus",
            "the gate code is 2290",
        )
    }

    @Test
    fun `a second body sentence before the remember command stays in the body`() {
        assertTextThenSave(
            "Text Mum I'm running late. Don't wait. Remember my shed code is 4417.",
            "I'm running late. Don't wait",
            "my shed code is 4417",
        )
    }

    @Test
    fun `a two-sentence message keeps both sentences`() {
        assertWholeBody("Text Mum I'm running late. Don't wait for me.", "I'm running late. Don't wait for me")
        assertWholeBody("Text Dad I'm on my way. See you soon.", "I'm on my way. See you soon")
        assertWholeBody("Text Aroha I'll be home at six. Love you.", "I'll be home at six. Love you")
        assertWholeBody("Text Sarah I'm sorry. It won't happen again.", "I'm sorry. It won't happen again")
        assertWholeBody("Text Mum I'm running late. The lounge is dark.", "I'm running late. The lounge is dark")
    }

    @Test
    fun `a second sentence to the recipient is not a command to Jandal`() {
        assertWholeBody("Text Mum I'm running late. Call me back.", "I'm running late. Call me back")
        assertWholeBody("Text Mum I'm running late. Remind me to bring the bins in.", "I'm running late. Remind me to bring the bins in")
        assertWholeBody("Text Mum I'm running late. Set off without me.", "I'm running late. Set off without me")
        assertWholeBody("Text Mum I'm running late. Call Dad when you get in.", "I'm running late. Call Dad when you get in")
        assertWholeBody("Text Mum I'm running late. Can you pick up milk?", "I'm running late. Can you pick up milk")
        assertWholeBody("Text Mum I'm running late. Turn the oven on when you get home.", "I'm running late. Turn the oven on when you get home")
    }

    @Test
    fun `a remember command joined by a comma or a connector is not split from the message`() {
        assertWholeBody("Text Mum I'm running late, remember my shed code is 4417.", "I'm running late, remember my shed code is 4417")
        assertWholeBody("Text Mum I'm running late and remember my shed code is 4417.", "I'm running late and remember my shed code is 4417")
    }

    @Test
    fun `a message with no remember command is unchanged`() {
        assertWholeBody("Text Mum I'm running late. Put the kettle on.", "I'm running late. Put the kettle on")
        assertFalse(router.route("Text Mum I'm running late. Lights off.").let { it is RouteResult.Clauses })
    }

    @Test
    fun `a remember command after a text is split off, so both clauses run`() {
        val result = router.route("Text Mum I'm running late. Remember my shed code is 4417.")
        assertTrue(result is RouteResult.Clauses, "the split runs both")
    }
}
