package com.kernel.ai.core.skills

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Derives the launching intents from the native handler source: an intent whose `when` branch calls a handler that starts
 * an activity leaves the app. [AppLaunchIntents.LEAVES_APP] must equal that set, so a new launching skill fails here.
 */
class AppLaunchIntentsTest {

    private val source = File("src/main/java/com/kernel/ai/core/skills/natives/NativeIntentHandler.kt").readText()

    /** Each function name mapped to its body text (up to the next function declaration). */
    private fun functionBodies(): Map<String, String> {
        val starts = Regex("""\n    (?:private |internal |suspend )*fun (\w+)\(""").findAll(source).toList()
        return starts.mapIndexed { i, m ->
            val end = if (i + 1 < starts.size) starts[i + 1].range.first else source.length
            m.groupValues[1] to source.substring(m.range.first, end)
        }.toMap()
    }

    @Test
    fun `the launching set equals the intents whose handler starts an activity`() {
        val bodies = functionBodies()
        val launching = bodies.filterValues { it.contains("startActivity(") }.keys
        assertTrue(launching.isNotEmpty(), "found no launching handlers; the source scan is broken")

        // A `when` branch: one or more quoted intent names, then `-> handler(`.
        val expected = Regex("""((?:"[a-z_0-9]+"\s*,?\s*)+)->\s*(\w+)\(""").findAll(source)
            .filter { it.groupValues[2] in launching }
            .flatMap { m -> Regex(""""([a-z_0-9]+)"""").findAll(m.groupValues[1]).map { it.groupValues[1] } }
            .toSet()

        assertEquals(expected, AppLaunchIntents.LEAVES_APP, "AppLaunchIntents.LEAVES_APP must list every launching intent")
    }
}
