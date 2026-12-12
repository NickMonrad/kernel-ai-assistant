package com.kernel.ai.core.skills

import com.google.ai.edge.litertlm.Tool
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("RawToolCallNames")
class RawToolCallNamesTest {

    @Test
    fun `every LiteRT tool method on KernelAIToolSet is listed`() {
        val toolNames = KernelAIToolSet::class.java.methods
            .filter { it.isAnnotationPresent(Tool::class.java) }
            .map { it.name }

        // Guards against a vacuous pass if the annotation were ever not visible at runtime.
        assertTrue(toolNames.size >= 5, "expected @Tool methods, found $toolNames")

        val missing = toolNames.map { camelToSnake(it) }.filterNot { it in RawToolCallNames.snakeCase }
        assertTrue(missing.isEmpty(), "@Tool methods missing from RawToolCallNames: $missing")
    }

    @Test
    fun `camelCase forms are derived for every snake_case name`() {
        assertTrue("queryWikipedia" in RawToolCallNames.all)
        assertTrue("getWeatherGps" in RawToolCallNames.all)
        assertTrue("convertCurrency" in RawToolCallNames.all)
    }

    private fun camelToSnake(name: String): String =
        name.replace(Regex("([a-z0-9])([A-Z])")) { "${it.groupValues[1]}_${it.groupValues[2].lowercase()}" }
}
