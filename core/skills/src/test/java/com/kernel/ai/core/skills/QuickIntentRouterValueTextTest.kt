package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #2652 review (H1, M2): a trailing sign-off word that is content must survive in the matched copy and in the
 * values, and a greeting or filler in front of "don't <command>" must not run the command.
 */
class QuickIntentRouterValueTextTest {

    private val router = QuickIntentRouter()

    private fun params(result: QuickIntentRouter.RouteResult): Map<String, String>? = when (result) {
        is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.params
        is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.params
        else -> null
    }

    private fun intentName(result: QuickIntentRouter.RouteResult): String? = when (result) {
        is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
        is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
        else -> null
    }

    @Test
    fun `a message saying thanks keeps thanks as the body`() {
        val result = router.route("send a message to Priya saying thanks")
        assertEquals("send_sms", intentName(result))
        assertEquals("Priya", params(result)?.get("contact"))
        assertEquals("thanks", params(result)?.get("message"))
    }

    @Test
    fun `a memory whose name is Mate keeps Mate`() {
        val result = router.route("remember my budgie is called Mate")
        assertTrue(params(result)?.get("content")?.endsWith("called Mate") == true, params(result).toString())
    }

    @Test
    fun `a note that says sorry keeps sorry`() {
        val result = router.route("note that I already said sorry")
        assertTrue(params(result)?.get("content")?.endsWith("said sorry") == true, params(result).toString())
    }

    @Test
    fun `a reminder to phone Mate keeps Mate in the item`() {
        val result = router.route("remind me to phone Mate")
        assertTrue(params(result)?.get("item")?.endsWith("Mate") == true, params(result).toString())
    }

    @Test
    fun `call Mate with a trailing please still routes`() {
        assertFalse(router.route("call Mate please") is QuickIntentRouter.RouteResult.FallThrough)
    }

    @Test
    fun `play eh is not stripped to play and still routes`() {
        assertFalse(router.route("play eh") is QuickIntentRouter.RouteResult.FallThrough)
    }

    @Test
    fun `turn off Mate keeps Mate and still routes`() {
        assertFalse(router.route("turn off Mate") is QuickIntentRouter.RouteResult.FallThrough)
    }

    @Test
    fun `a greeting in front of don't cancel is still a negation`() {
        assertTrue(router.route("kia ora Jandal, don't cancel the alarm") is QuickIntentRouter.RouteResult.FallThrough)
    }

    @Test
    fun `a filler in front of don't set is still a negation`() {
        assertTrue(router.route("um, don't set a timer for 5 minutes") is QuickIntentRouter.RouteResult.FallThrough)
    }
}
