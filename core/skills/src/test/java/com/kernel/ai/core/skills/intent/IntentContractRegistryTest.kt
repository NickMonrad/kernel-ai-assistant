package com.kernel.ai.core.skills.intent

import com.kernel.ai.core.skills.slot.SlotSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class IntentContractRegistryTest {

    private val registry = IntentContractRegistry()

    @Test
    fun `calendarContractIncludesRequiredTitleAndDate`() {
        val contract = registry.get("create_calendar_event")
        assertNotNull(contract)
        assertEquals(IntentRiskLevel.MEDIUM, contract!!.riskLevel)
        assertEquals(
            setOf("title", "date"),
            contract.requiredSlots.keys,
        )
    }

    @Test
    fun `smsContractRequiresContactAndMessage`() {
        val contract = registry.get("send_sms")
        assertNotNull(contract)
        assertEquals(IntentRiskLevel.HIGH, contract!!.riskLevel)
        assertEquals(
            setOf("contact", "message"),
            contract.requiredSlots.keys,
        )
    }

    @Test
    fun `highRiskIntentsRequireConfirmation`() {
        for (name in listOf("make_call", "send_sms", "send_email", "remove_important_date")) {
            val contract = registry.get(name)
            assertNotNull(contract, "Contract for $name should exist")
            assertEquals(
                IntentRiskLevel.HIGH,
                contract!!.riskLevel,
                "Expected HIGH risk for $name",
            )
        }
    }

    @Test
    fun `allQuickIntentSlotContractsHaveRegistryEquivalent`() {
        // These are the slot contracts that existed in QuickIntentRouter.slotContracts
        val expectedContracts = setOf(
            "make_call", "send_sms", "send_email",
            "create_calendar_event", "add_to_list", "create_list",
            "save_important_date", "remove_important_date",
            "save_memory", "add_reminder", "create_note",
        )
        for (name in expectedContracts) {
            val contract = registry.get(name)
            assertNotNull(contract, "Missing contract for $name")
        }
    }

    @Test
    fun `nextMissingSlotReturnsNullWhenAllRequiredPresent`() {
        val params = mapOf("contact" to "Nick", "message" to "Running late")
        val result = registry.nextMissingSlot("send_sms", params)
        assertNull(result)
    }

    @Test
    fun `nextMissingSlotReturnsFirstMissingSlot`() {
        val params = mapOf("contact" to "Nick")
        val result = registry.nextMissingSlot("send_sms", params)
        assertNotNull(result)
        assertEquals("message", result!!.name)
    }

    @Test
    fun `requiredSlotsReturnsEmptyForUnknownIntent`() {
        val result = registry.requiredSlots("nonexistent_intent")
        assertEquals(emptyMap<String, com.kernel.ai.core.skills.slot.SlotSpec>(), result)
    }

    @Test
    fun `riskLevelReturnsHighForUnknownIntent`() {
        assertEquals(IntentRiskLevel.HIGH, registry.riskLevel("nonexistent_intent"))
    }

    @Test
    fun `aliasesMapToSameContract`() {
        // IntentContractRegistry currently doesn't define aliases,
        // but verify intentName lookup works for all registered contracts
        val contract = registry.get("save_memory")
        assertNotNull(contract)
        assertEquals("content", contract!!.requiredSlots.keys.first())
    }

    @Test
    fun `SOFT_FALLBACK_THRESHOLD is 0_55`() {
        assertEquals(0.55f, IntentContractRegistry.SOFT_FALLBACK_THRESHOLD, 0.001f)
    }

    @Test
    fun `createNoteContractExists`() {
        val contract = registry.get("create_note")
        assertNotNull(contract)
        assertEquals(IntentRiskLevel.LOW, contract!!.riskLevel)
        assertEquals("content", contract.requiredSlots.keys.single())
    }

    @Test
    fun `addReminderContractRequiresItemAndTime`() {
        val contract = registry.get("add_reminder")
        assertNotNull(contract)
        assertEquals(IntentRiskLevel.MEDIUM, contract!!.riskLevel)
        assertEquals(setOf("item", "time"), contract.requiredSlots.keys)
    }

    @Test
    fun `reminder time question reads naturally for a verb item`() {
        val slot = registry.nextMissingSlot("add_reminder", mapOf("item" to "call mum"))
        assertNotNull(slot)
        assertEquals("time", slot!!.name)
        assertEquals("What time should I remind you to call mum?", slot.buildPrompt(mapOf("item" to "call mum")))
    }

    @Test
    fun `reminder time question reads naturally for a noun item`() {
        val slot = registry.nextMissingSlot("add_reminder", mapOf("item" to "the dentist"))
        assertNotNull(slot)
        assertEquals("time", slot!!.name)
        assertEquals("What time should I remind you about the dentist?", slot.buildPrompt(mapOf("item" to "the dentist")))
    }

    @Test
    fun `reminder time question reads naturally for an item that starts with that`() {
        val slot = registry.nextMissingSlot("add_reminder", mapOf("item" to "that I called the vet"))
        assertNotNull(slot)
        assertEquals("time", slot!!.name)
        assertEquals(
            "What time should I remind you about that I called the vet?",
            slot.buildPrompt(mapOf("item" to "that I called the vet")),
        )
    }

    @Test
    fun `reminder time question keeps to for a verb not on any list`() {
        // "stretch" is not in any noun list: the default "to" keeps the wording main has always used.
        val slot = registry.nextMissingSlot("add_reminder", mapOf("item" to "stretch"))
        assertNotNull(slot)
        assertEquals("What time should I remind you to stretch?", slot!!.buildPrompt(mapOf("item" to "stretch")))
    }

    @Test
    fun `reminder time question reads about for a noun phrase that is not a single word`() {
        val slot = registry.nextMissingSlot("add_reminder", mapOf("item" to "phone bill"))
        assertNotNull(slot)
        assertEquals("What time should I remind you about phone bill?", slot!!.buildPrompt(mapOf("item" to "phone bill")))
    }

    @Test
    fun `reminder time question reads about for an item opening with an article`() {
        val slot = registry.nextMissingSlot("add_reminder", mapOf("item" to "the vet"))
        assertNotNull(slot)
        assertEquals("What time should I remind you about the vet?", slot!!.buildPrompt(mapOf("item" to "the vet")))
    }

    @Test
    fun `reminder time question reads about for a single common reminder noun`() {
        val slot = registry.nextMissingSlot("add_reminder", mapOf("item" to "dentist"))
        assertNotNull(slot)
        assertEquals("What time should I remind you about dentist?", slot!!.buildPrompt(mapOf("item" to "dentist")))
    }

    @Test
    fun `reminder time question keeps to for verb phrases that end in a reminder noun`() {
        // The head-noun check must not catch verb phrases: "pay the phone bill", "call the dentist", "book the vet".
        for (item in listOf("pay the phone bill", "call the dentist", "book the vet")) {
            val slot = registry.nextMissingSlot("add_reminder", mapOf("item" to item))
            assertNotNull(slot)
            assertEquals(
                "What time should I remind you to $item?",
                slot!!.buildPrompt(mapOf("item" to item)),
                item,
            )
        }
    }

    @Test
    fun `reminder time question reads about for short noun phrases`() {
        for (item in listOf("the bins", "vet appointment")) {
            val slot = registry.nextMissingSlot("add_reminder", mapOf("item" to item))
            assertNotNull(slot)
            assertEquals(
                "What time should I remind you about $item?",
                slot!!.buildPrompt(mapOf("item" to item)),
                item,
            )
        }
    }
}
