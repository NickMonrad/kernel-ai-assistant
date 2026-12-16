package com.kernel.ai.core.skills.intent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** ADR 0023 PR 2a: every contract declares `mutates` and `kind`, and an intent with no contract fails closed. */
class IntentContractCoverageTest {

    private val registry = IntentContractRegistry()

    @Test
    fun `every registered intent declares a kind and a mutates flag`() {
        assertTrue(registry.knownIntentNames.isNotEmpty())
        for (name in registry.knownIntentNames) {
            val contract = registry.get(name)
            assertNotNull(contract, name)
            assertNotNull(contract!!.kind, "kind for $name")
            // mutates is a required Boolean on the contract; the registry must answer it for every name, aliases included.
            assertEquals(contract.mutates, registry.mutates(name), name)
            assertEquals(contract.kind, registry.kindOf(name), name)
        }
    }

    @Test
    fun `every contract mutates, because each one sets, adds, sends, calls or opens something`() {
        for (name in registry.knownIntentNames) {
            assertTrue(registry.mutates(name), name)
        }
    }

    @Test
    fun `kinds follow the domain each intent acts on`() {
        assertEquals(IntentKind.PEOPLE, registry.kindOf("make_call"))
        assertEquals(IntentKind.PEOPLE, registry.kindOf("send_sms"))
        assertEquals(IntentKind.CLOCK, registry.kindOf("set_alarm"))
        assertEquals(IntentKind.CLOCK, registry.kindOf("set_timer"))
        assertEquals(IntentKind.DEVICE, registry.kindOf("open_app"))
        assertEquals(IntentKind.CONTENT, registry.kindOf("add_to_list"))
        assertEquals(IntentKind.CONTENT, registry.kindOf("save_memory"))
    }

    @Test
    fun `an alias shares its canonical contract's kind`() {
        assertEquals(registry.kindOf("create_calendar_event"), registry.kindOf("create_event"))
    }

    @Test
    fun `an intent with no contract fails closed as mutating, with no kind`() {
        assertTrue(registry.mutates("cancel_timer"))
        assertTrue(registry.mutates("get_weather"))
        assertNull(registry.kindOf("cancel_timer"))
        assertFalse(registry.knownIntentNames.contains("cancel_timer"))
    }
}
