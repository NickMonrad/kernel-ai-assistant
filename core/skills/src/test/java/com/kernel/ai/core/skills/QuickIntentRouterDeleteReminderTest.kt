package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * #2747 — "delete the reminder to call the vet" names a reminder that add_reminder stored as a to-do item.
 * The regex layer sends the removal to remove_from_list, searching the reminders list and then the to-do list
 * for an item with a notification time. The router is built as the app builds it.
 */
class QuickIntentRouterDeleteReminderTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    @ParameterizedTest(name = "[{index}] \"{0}\" removes the named reminder")
    @ValueSource(
        strings = [
            "delete the reminder to call the vet",
            "Remove the reminder to call the vet",
            "cancel the reminder to call the vet",
            "um can you delete my reminder to call the vet please",
        ],
    )
    fun `delete, remove or cancel the reminder to X routes to remove_from_list with the to-do fallback`(input: String) {
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, router.route(input))

        assertEquals("remove_from_list", match.intent.intentName)
        assertEquals("call the vet", match.intent.params["item"])
        assertEquals("reminders list", match.intent.params["list_name"])
        assertEquals("to-do list", match.intent.params["fallback_list_name"])
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" does not remove a reminder by name")
    @ValueSource(strings = ["remove the reminder for 5 minutes", "delete the reminder at 5pm", "remind me to call the vet"])
    fun `phrasings without a reminder to X are not routed by this pattern`(input: String) {
        val intentName = (router.route(input) as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName

        assertNotEquals("remove_from_list", intentName, "\"$input\" routed to a list removal")
    }
}
