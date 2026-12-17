package com.kernel.ai.core.skills.intent

import com.kernel.ai.core.skills.RunIntentSkill
import com.kernel.ai.core.skills.natives.NativeIntentHandler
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
    fun `reads do not mutate and actions do`() {
        assertFalse(registry.mutates("get_timer_remaining"))
        assertFalse(registry.mutates("read_calendar_events"))
        assertTrue(registry.mutates("set_alarm"))
        assertTrue(registry.mutates("remove_from_list"))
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
    fun `an intent in neither the contracts nor the classification map fails closed as mutating, with no kind`() {
        assertTrue(registry.mutates("not_a_real_intent"))
        assertNull(registry.kindOf("not_a_real_intent"))
    }

    @Test
    fun `a mapped intent without a contract takes its flags from the classification map`() {
        assertTrue(registry.mutates("cancel_timer"))
        assertEquals(IntentKind.CLOCK, registry.kindOf("cancel_timer"))
        assertTrue(registry.mutates("get_weather"))  // not read-only: run_intent get_weather opens a browser (H-M-a)
        assertEquals(IntentKind.INFO, registry.kindOf("get_weather"))
        // #2673: cancel_timer now has its own contract, and it carries the same flags as the map.
        assertTrue(registry.knownIntentNames.contains("cancel_timer"))
    }

    @Test
    fun `the router source scan finds the router's intent names`() {
        // Guards the scan itself: if the pattern stops matching, the coverage test below would pass on nothing.
        assertTrue(routerIntentNames().size > 50, "the scan found only ${routerIntentNames().size} names")
    }

    @Test
    fun `every intent the router, the run_intent catalogue, native handling and the classifier name has a classification or a contract`() {
        val names = routerIntentNames() + RunIntentSkill.MODEL_CALLABLE_INTENTS + RunIntentSkill.CHAT_ONLY_INTENTS +
            RunIntentSkill.MODEL_EXCLUDED_INTENTS.keys + NativeIntentHandler.KNOWN_INTENTS + classifierIntentNames()
        assertTrue(names.size > 50, "the checked set has only ${names.size} names")
        val missing = names.filter { registry.get(it) == null && RouterIntentClassifications.map[it] == null }.sorted()
        assertEquals(emptyList<String>(), missing, "intents with no mutates/kind classification")
    }

    /** Intent names the router names in its source: `intentName = "x"`. Gradle runs tests in the module dir. */
    private fun routerIntentNames(): Set<String> {
        val source = java.io.File("src/main/java/com/kernel/ai/core/skills/QuickIntentRouter.kt").readText()
        return Regex("""intentName = "([a-z_0-9]+)"""").findAll(source).map { it.groupValues[1] }.toSet()
    }

    /** The labels the MiniLM classifier can emit: the `intents` keys of the shipped phrase file. */
    private fun classifierIntentNames(): Set<String> {
        val json = java.io.File("../../app/src/main/assets/intent_phrases.json").readText()
        val intents = org.json.JSONObject(json).getJSONObject("intents")
        return intents.keys().asSequence().toSet()
    }
}
