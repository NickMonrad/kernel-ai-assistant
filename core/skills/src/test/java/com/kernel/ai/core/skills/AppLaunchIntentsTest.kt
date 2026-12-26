package com.kernel.ai.core.skills

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Derives the launching intents from the source. An intent leaves the app when a native handler starts an activity for it
 * AND no registered skill of the same name answers it in app. A shadowed handler never counts (ADR 0023 step 2).
 * [AppLaunchIntents.LEAVES_APP] must equal that set, so a new launching skill fails here.
 */
class AppLaunchIntentsTest {

    private val nativeSource = File("src/main/java/com/kernel/ai/core/skills/natives/NativeIntentHandler.kt").readText()
    private val skillsModule = File("src/main/java/com/kernel/ai/core/skills/SkillsModule.kt").readText()

    /** Each function name mapped to its body text (up to the next function declaration). */
    private fun functionBodies(): Map<String, String> {
        val starts = Regex("""\n    (?:private |internal |suspend )*fun (\w+)\(""").findAll(nativeSource).toList()
        return starts.mapIndexed { i, m ->
            val end = if (i + 1 < starts.size) starts[i + 1].range.first else nativeSource.length
            m.groupValues[1] to nativeSource.substring(m.range.first, end)
        }.toMap()
    }

    /** The names of the skills bound into the registry: each `@Binds @IntoSet` class's `override val name`. */
    private fun registeredSkillNames(): Set<String> {
        val classes = Regex("""fun bind\w+\(skill: (\w+)\): Skill""").findAll(skillsModule).map { it.groupValues[1] }.toList()
        assertTrue(classes.size > 10, "found too few bound skills; the source scan is broken")
        val files = File("src/main/java/com/kernel/ai/core/skills").walkTopDown().filter { it.extension == "kt" }.toList()
        return classes.map { cls ->
            val file = files.first { Regex("""class $cls\b""").containsMatchIn(it.readText()) }
            Regex("""override val name\s*=\s*"([a-z_0-9]+)"""").find(file.readText())?.groupValues?.get(1)
                ?: error("no name for $cls")
        }.toSet()
    }

    @Test
    fun `the launching set is the launching handlers minus the intents a registered skill answers in app`() {
        val bodies = functionBodies()
        val launching = bodies.filterValues { it.contains("startActivity(") }.keys
        assertTrue(launching.isNotEmpty(), "found no launching handlers; the source scan is broken")

        // A `when` branch: one or more quoted intent names, then `-> handler(`.
        val intentsByHandler = Regex("""((?:"[a-z_0-9]+"\s*,?\s*)+)->\s*(\w+)\(""").findAll(nativeSource)
            .filter { it.groupValues[2] in launching }
            .flatMap { m -> Regex(""""([a-z_0-9]+)"""").findAll(m.groupValues[1]).map { it.groupValues[1] } }
            .toSet()
        val expected = intentsByHandler - registeredSkillNames()

        assertTrue("get_weather" in intentsByHandler, "the weather handler must be seen as launching, so the shadow rule is tested")
        assertEquals(expected, AppLaunchIntents.LEAVES_APP, "AppLaunchIntents.LEAVES_APP must list every launching intent")
    }
}
