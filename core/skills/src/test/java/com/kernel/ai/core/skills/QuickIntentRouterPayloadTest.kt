package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.PayloadKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** ADR 0023 PR 2a: `routePayload(text, kind)` is the seam for re-routed payloads; the kinds route as `route` does for now. */
class QuickIntentRouterPayloadTest {

    private val router = QuickIntentRouter()

    @Test
    fun `routePayload for a user turn matches route`() {
        for (phrase in listOf("set an alarm for 7", "tell me a joke", "remember to buy milk")) {
            assertEquals(router.route(phrase).toString(), router.routePayload(phrase, PayloadKind.UserTurn).toString(), phrase)
        }
    }

    @Test
    fun `routePayload for previous-turn and memory payloads matches route until the frame steps narrow them`() {
        for (kind in listOf(PayloadKind.PreviousTurn, PayloadKind.MemoryContent)) {
            val phrase = "save a note to cancel the alarm"
            assertEquals(router.route(phrase).toString(), router.routePayload(phrase, kind).toString(), kind.name)
        }
    }

    @Test
    fun `a plain fall-through has no frame, no hand-off and no framed intents`() {
        val result = router.route("tell me a joke") as QuickIntentRouter.RouteResult.FallThrough
        assertNull(result.frame)
        assertNull(result.handOff)
        assertNull(result.handOffNote)
        assertEquals(emptySet<String>(), result.framedIntents)
    }
}
