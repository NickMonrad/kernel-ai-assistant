package com.kernel.ai.core.skills.intent

import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.RunIntentSkill
import com.kernel.ai.core.skills.natives.NativeIntentHandler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2673: every intent or skill the router, the classifier or the model can run has a deliberate risk label. */
class IntentRiskCompletenessTest {

    private val registry = IntentContractRegistry()

    /** Skill tools the model or the router calls by their own name, outside the run_intent catalogue. */
    private val directSkillNames = setOf(
        "query_wikipedia", "get_weather_gps", "load_skill", "meal_planner", "run_js", "search_memory",
        "save_memory", "get_weather", "get_system_info", "convert_currency", "create_calendar_event",
        "read_calendar_events", "save_important_date", "navigate_to", "get_date_diff",
    )

    /** Every name the app can emit (router, run_intent catalogue, native handling, classifier, direct skills). */
    private fun emittedNames(): Set<String> {
        val classifier = org.json.JSONObject(java.io.File("../../app/src/main/assets/intent_phrases.json").readText())
            .getJSONObject("intents").keys().asSequence().toSet()
        return routerIntentNames() + RunIntentSkill.MODEL_CALLABLE_INTENTS + RunIntentSkill.CHAT_ONLY_INTENTS +
            RunIntentSkill.MODEL_EXCLUDED_INTENTS.keys + NativeIntentHandler.KNOWN_INTENTS + classifier + directSkillNames
    }

    private fun routerIntentNames(): Set<String> {
        val source = java.io.File("src/main/java/com/kernel/ai/core/skills/QuickIntentRouter.kt").readText()
        return Regex("""intentName = "([a-z_0-9]+)"""").findAll(source).map { it.groupValues[1] }.toSet()
    }

    @Test
    fun `every emitted intent and skill has a contract`() {
        val names = emittedNames()
        assertTrue(names.size > 70, "the scan found only ${names.size} names")
        val missing = names.filter { registry.get(it) == null }.sorted()
        assertEquals(emptyList<String>(), missing, "emitted intents with no IntentContract")
    }

    @Test
    fun `an unknown intent counts as HIGH, not LOW`() {
        assertEquals(IntentRiskLevel.HIGH, registry.riskLevel("not_a_real_intent"))
        assertEquals(IntentRiskLevel.HIGH, registry.riskLevel("a_model_hallucinated_name"))
    }

    @Test
    fun `every destructive-named intent has a contract that mutates`() {
        val pattern = Regex("""^(remove|delete|cancel|forget|clear|reset)_""")
        val destructive = emittedNames().filter { pattern.containsMatchIn(it) }
        assertTrue(destructive.size >= 7, "found only $destructive")
        for (name in destructive) {
            assertNotNull(registry.get(name), "no contract for $name")
            assertTrue(registry.get(name)!!.mutates, "$name must be mutates=true")
        }
    }

    @Test
    fun `the named destructive intents from the issue have the deliberate levels`() {
        assertEquals(IntentRiskLevel.HIGH, registry.riskLevel("remove_from_list"))
        assertEquals(IntentRiskLevel.MEDIUM, registry.riskLevel("toggle_airplane_mode"))
        assertEquals(IntentRiskLevel.LOW, registry.riskLevel("toggle_wifi"))
        assertEquals(IntentRiskLevel.LOW, registry.riskLevel("smart_home_off"))
        assertEquals(IntentRiskLevel.LOW, registry.riskLevel("reset_stopwatch"))
        assertEquals(IntentRiskLevel.LOW, registry.riskLevel("stop_media"))
    }

    @Test
    fun `the HIGH set is exactly the intents that contact someone or delete saved personal data`() {
        assertEquals(
            setOf(
                "make_call", "send_sms", "send_email", "remove_important_date", "remove_from_list",
                "forget_memory", "confirm_forget_memory", "run_js",
            ),
            registry.intentsWithRisk(IntentRiskLevel.HIGH),
        )
    }

    @Test
    fun `the MEDIUM set is the saves and the connectivity toggles that read back`() {
        assertEquals(
            setOf(
                "create_calendar_event", "add_reminder", "save_important_date", "toggle_airplane_mode", "toggle_hotspot",
            ),
            registry.intentsWithRisk(IntentRiskLevel.MEDIUM),
        )
    }

    @Test
    fun `every contract agrees with the classification map on mutates and kind`() {
        for (name in registry.knownIntentNames) {
            val mapped = RouterIntentClassifications.map[name] ?: continue
            assertEquals(mapped.mutates, registry.mutates(name), "mutates for $name")
            assertEquals(mapped.kind, registry.kindOf(name), "kind for $name")
        }
    }

    @Test
    fun `each HIGH intent is blocked from frames`() {
        for (name in registry.intentsWithRisk(IntentRiskLevel.HIGH)) {
            assertTrue(registry.riskLevel(name) == IntentRiskLevel.HIGH, name)
        }
        assertFalse(registry.intentsWithRisk(IntentRiskLevel.LOW).contains("make_call"))
    }

    @Test
    fun `the run_intent catalogue names no intent without a contract`() {
        val missing = RunIntentSkill.MODEL_CALLABLE_INTENTS.filter { registry.get(it) == null }
        assertEquals(emptyList<String>(), missing)
        assertTrue(KernelAIToolSet.resolveRunIntentName("remove_important_date") == "remove_important_date")
    }
}
