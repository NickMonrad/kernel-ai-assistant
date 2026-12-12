package com.kernel.ai.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the #2583 raw tool-call detector on a device. Android's `java.util.regex` is ICU-backed while JVM unit
 * tests use the JDK engine, so a construct that compiles or matches differently on Android passes JVM tests and
 * fails only here. BARE_TOOL_CALL_SHAPE_REGEX is a file-level val, so a compile failure would break every chat
 * turn. Cases match the JVM tests in ChatTextUtilsTest (RawToolCallTests).
 */
@RunWith(AndroidJUnit4::class)
class LooksLikeRawToolCallDeviceTest {

    @Test
    fun existing_wrapper_and_json_shapes_are_detected_on_android_regex() {
        assertTrue(looksLikeRawToolCall("<|tool_call>call:run_intent{intent_name:<|\"|>meal_planner<|\"|>}"))
        assertTrue(looksLikeRawToolCall("""{"name":"load_skill","arguments":{"skill_name":"meal_planner"}}"""))
    }

    @Test
    fun bare_call_shapes_are_detected_on_android_regex() {
        assertTrue(looksLikeRawToolCall("call:query_wikipedia{query:<|\"|>Wellington weather<|\"|>}"))
        assertTrue(looksLikeRawToolCall("query_wikipedia(query=\"Wellington weather\")"))
        assertTrue(looksLikeRawToolCall("query_wikipedia..."))
        assertTrue(looksLikeRawToolCall("Let me check that for you. query_wikipedia(query=\"Wellington weather\")"))
        assertTrue(looksLikeRawToolCall("<tool_call>query_wikipedia(query=\"Wellington weather\")"))
    }

    @Test
    fun json_tool_call_shapes_are_detected_on_android_regex() {
        assertTrue(looksLikeRawToolCall("{\"name\":\"query_wikipedia\"}"))
        assertTrue(looksLikeRawToolCall("{\n\"name\": \"query_wikipedia\"}"))
        assertTrue(looksLikeRawToolCall("{\"name\": \"queryWikipedia\"}"))
        assertTrue(looksLikeRawToolCall("```json\n{\"name\": \"query_wikipedia\", \"arguments\": {}}\n```"))
    }

    @Test
    fun json_names_that_are_not_tools_are_not_detected_on_android_regex() {
        assertFalse(looksLikeRawToolCall("{\"name\": \"run_jsx\"}"))
        assertFalse(looksLikeRawToolCall("{\"name\": \"load_skills\"}"))
        assertFalse(looksLikeRawToolCall("The \"name\": \"get_weather\" field is set."))
    }

    @Test
    fun tool_code_and_plain_single_call_fences_are_detected_on_android_regex() {
        assertTrue(looksLikeRawToolCall("```tool_code\nquery_wikipedia(query=\"Wellington weather\")\n```"))
        assertTrue(looksLikeRawToolCall("```\nquery_wikipedia(query=\"Wellington weather\")\n```"))
    }

    @Test
    fun code_samples_and_prose_with_tool_names_are_not_detected_on_android_regex() {
        assertFalse(looksLikeRawToolCall("Example:\n```\nx = 1\nquery_wikipedia(query=\"Wellington weather\")\n```\nRun it."))
        assertFalse(looksLikeToolCallShape("Wellington is the capital of New Zealand.\n\nSource: Wikipedia"))
        assertFalse(looksLikeRawToolCall("myquery_wikipedia(query=\"x\") is a variable in my notes."))
        assertFalse(looksLikeRawToolCall("Type `query_wikipedia(query=\"x\")` to look it up."))
        assertFalse(looksLikeRawToolCall("The <function_call> tag is only used in developer docs."))
        assertFalse(looksLikeRawToolCall("Search_memory (notes) is where I keep your notes."))
        assertFalse(looksLikeRawToolCall("I tried get_weather… but it did not answer."))
        assertFalse(looksLikeRawToolCall("Ask query_wikipedia: it can look things up."))
    }

    @Test
    fun normal_and_prose_replies_are_not_detected_on_android_regex() {
        assertFalse(looksLikeRawToolCall("Here are the three meals I came up with."))
        assertFalse(looksLikeRawToolCall("On Wikipedia: the week is a unit of time equal to seven days."))
        assertFalse(looksLikeRawToolCall("You can ask me to use the \"query_wikipedia\" skill for facts."))
        assertFalse(looksLikeRawToolCall("Jandal uses `query_wikipedia` for factual lookups."))
    }

    /** #2609: the non-tool-turn check adds a line-anchored regex, so it is run on the device regex too. */
    @Test
    fun unambiguous_tool_call_shapes_are_detected_on_android_regex() {
        assertTrue(looksLikeUnambiguousToolCall("query_wikipedia(query=\"Wellington\")"))
        assertTrue(looksLikeUnambiguousToolCall("Here you go.\nquery_wikipedia(query=\"Wellington\")"))
        assertTrue(looksLikeUnambiguousToolCall("query_wikipedia{\"query\": \"x\"}"))
        assertTrue(looksLikeUnambiguousToolCall("query_wikipedia..."))
        assertTrue(looksLikeUnambiguousToolCall("Sure. <tool_call>query_wikipedia(query=\"x\")"))
        assertTrue(looksLikeUnambiguousToolCall("call:query_wikipedia{query:<|\"|>Wellington<|\"|>}"))
    }

    @Test
    fun unambiguous_check_ignores_prose_and_code_on_android_regex() {
        assertFalse(looksLikeUnambiguousToolCall("You can call getWeather(city) from your component."))
        assertFalse(looksLikeUnambiguousToolCall("The method saveMemory() stores the note."))
        assertFalse(looksLikeUnambiguousToolCall("search_memory: nothing found."))
        assertFalse(looksLikeUnambiguousToolCall("search_memory(query) is a function that looks up notes."))
        assertFalse(looksLikeUnambiguousToolCall("getWeather(city) returns the forecast for a city."))
        assertFalse(looksLikeUnambiguousToolCall("```kotlin\nfun main() {\n    navigateTo(\"home\")\n}\n```"))
    }
}
