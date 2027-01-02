package com.kernel.ai.navigation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class KernelNavHostRouteTest {
    @Test
    fun `buildChatRoute returns base route when no extras requested`() {
        assertEquals("chat", buildChatRoute())
    }

    @Test
    fun `Lists Nextcloud entry targets existing settings destination`() {
        assertEquals("settings/nextcloud", ROUTE_NEXTCLOUD_SETTINGS)
    }
    @Test
    fun `buildChatRoute encodes initial query and flags`() {
        assertEquals(
            "chat?initialQuery=plan%20meals%20%26%20snacks&minimalContext=true&speakResponse=true",
            buildChatRoute(
                initialQuery = "plan meals & snacks",
                minimalContext = true,
                speakResponse = true,
            ),
        )
    }

    @Test
    fun `buildExistingChatRoute sends a spoken answer into the conversation that asked (#2673)`() {
        assertEquals(
            "chat/3f1c-a9?initialQuery=no%20thanks&speakResponse=true&queryHoldSeq=4",
            buildExistingChatRoute("3f1c-a9", "no thanks", speakResponse = true, queryHoldSeq = 4),
        )
    }

    @Test
    fun `buildExistingChatRoute marks a follow-up that goes on in the chat (#3389)`() {
        assertEquals(
            "chat/3f1c-a9?initialQuery=make%20it%20vegan&speakResponse=true&queryHoldSeq=4&carryOn=true",
            buildExistingChatRoute("3f1c-a9", "make it vegan", speakResponse = true, queryHoldSeq = 4, carryOn = true),
        )
    }

    @Test
    fun `buildNewMealPlanChatRoute starts fresh planner handoff`() {
        assertEquals(
            "chat?initialQuery=plan%20meals&minimalContext=true",
            buildNewMealPlanChatRoute(),
        )
    }

    @Test
    fun `buildActionsDraftRoute contains openSheet and draftQuery`() {
        val route = buildActionsDraftRoute("test query")
        assertEquals("actions?openSheet=true&draftQuery=test%20query", route)
    }

    @Test
    fun `buildActionsDraftRoute does not contain widgetQuery`() {
        val route = buildActionsDraftRoute("anything")
        assertEquals(false, route.contains("widgetQuery"))
    }

    @Test
    fun `buildActionsDraftRoute encodes special characters`() {
        val route = buildActionsDraftRoute("add milk & eggs")
        assertEquals("actions?openSheet=true&draftQuery=add%20milk%20%26%20eggs", route)
    }

    @Test
    fun `buildActionsDraftRoute encodes question mark`() {
        val route = buildActionsDraftRoute("What's the weather?")
        assertEquals(
            "actions?openSheet=true&draftQuery=What%27s%20the%20weather%3F",
            route,
        )
    }

    @Test
    fun `encodeRouteQueryValue encodes spaces as percent-20`() {
        assertEquals("hello%20world", encodeRouteQueryValue("hello world"))
    }

    @Test
    fun `encodeRouteQueryValue encodes ampersand`() {
        assertEquals("a%20%26%20b", encodeRouteQueryValue("a & b"))
    }

    @Test
    fun `external chat draft is carried as draftQuery, never as the auto-sent initialQuery`() {
        assertEquals(
            "chat?draftQuery=delete%20all%20my%20alarms%20%26%20text%20Bob",
            buildChatRoute(externalDraft = "delete all my alarms & text Bob"),
        )
    }

    @Test
    fun `blank external chat draft yields the plain chat route`() {
        assertEquals("chat", buildChatRoute(externalDraft = "   "))
    }

    @Test
    fun `external actions draft opens the sheet labelled external and carries no widgetQuery`() {
        assertEquals(
            "actions?openSheet=true&draftQuery=call%20Mum&draftExternal=true",
            buildActionsDraftRoute("call Mum", fromExternalApp = true),
        )
    }

    @Test
    fun `consumed route draft is not redelivered after recreation`() {
        assertEquals("external text", routeDraftForDelivery("external text", consumed = false))
        assertNull(routeDraftForDelivery("external text", consumed = true))
        assertNull(routeDraftForDelivery("  ", consumed = false))
    }

    @Test
    fun `primary navigation to Chats does not restore a saved tab back stack`() {
        assertEquals(false, shouldRestorePrimaryRouteState("tools", "conversation_list"))
    }

    @Test
    fun `primary navigation between other tabs restores saved state`() {
        assertEquals(true, shouldRestorePrimaryRouteState("conversation_list", "tools"))
    }

    @Test
    fun `primary navigation from a transient route does not restore saved state`() {
        assertEquals(false, shouldRestorePrimaryRouteState("actions?openSheet=true", "tools"))
    }

    @Test
    fun `widget handoff from chat with a query uses no enter transition`() {
        assertEquals(true, isChatToWidgetActionsHandoff("chat?initialQuery={initialQuery}", "turn on torch"))
        assertEquals(true, isChatToWidgetActionsHandoff("chat/{conversationId}", "add milk"))
    }

    @Test
    fun `handoff predicate ignores other origins and empty widget queries`() {
        assertEquals(false, isChatToWidgetActionsHandoff("chat", ""))
        assertEquals(false, isChatToWidgetActionsHandoff("chat", null))
        assertEquals(false, isChatToWidgetActionsHandoff("conversation_list", "add milk"))
        assertEquals(false, isChatToWidgetActionsHandoff("actions?openSheet={openSheet}", "add milk"))
        assertEquals(false, isChatToWidgetActionsHandoff(null, "add milk"))
    }
}
