package com.kernel.ai.feature.chat

import com.google.ai.edge.litertlm.InternalJsonTool
import com.google.ai.edge.litertlm.tool
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.SkillRegistry
import io.mockk.mockk

/**
 * The native tool JSON serialised from the real [KernelAIToolSet] provider. The engine receives it as tool declarations,
 * not as prompt text, so only tests of that JSON itself need it. Cached: building it creates a provider and a mock per
 * call, which exhausted the default test heap when several test files called it (#2410).
 */
internal val productionNativeToolDeclarations: String by lazy {
    val provider = tool(KernelAIToolSet(dagger.Lazy { mockk<SkillRegistry>(relaxed = true) }))
    val provideTools = provider.javaClass.methods.single { it.name.startsWith("provideTools") }
    @Suppress("UNCHECKED_CAST")
    val tools = provideTools.invoke(provider) as Map<String, InternalJsonTool>
    tools.toSortedMap().values.joinToString("\n") { it.getToolDescription().toString() }
}

/**
 * The skill listing [SkillRegistry.buildNativeDeclarations] returns, which the prompt embeds: one line per skill,
 * `"  - name: description"` with the description cut to 80 characters. Eight skills, as on a production build.
 */
internal fun productionSkillListing(): String =
    listOf(
        "set_timer",
        "set_alarm",
        "cancel_timer",
        "cancel_alarm",
        "get_weather",
        "get_time",
        "get_battery",
        "get_date_diff",
    ).joinToString("\n") { "  - $it: " + "d".repeat(80) }
