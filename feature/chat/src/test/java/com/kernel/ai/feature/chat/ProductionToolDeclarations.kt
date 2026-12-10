package com.kernel.ai.feature.chat

import com.google.ai.edge.litertlm.InternalJsonTool
import com.google.ai.edge.litertlm.tool
import com.kernel.ai.core.skills.KernelAIToolSet
import com.kernel.ai.core.skills.SkillRegistry
import io.mockk.mockk

/**
 * The native tool declarations the app sends, serialised from the real [KernelAIToolSet] provider. Prompt-budget tests
 * need this production size (#1961, #2410): a stub with a few short names under-counts the tool rules.
 */
internal fun productionNativeToolDeclarations(): String {
    val provider = tool(KernelAIToolSet(dagger.Lazy { mockk<SkillRegistry>(relaxed = true) }))
    val provideTools = provider.javaClass.methods.single { it.name.startsWith("provideTools") }
    @Suppress("UNCHECKED_CAST")
    val tools = provideTools.invoke(provider) as Map<String, InternalJsonTool>
    return tools.toSortedMap().values.joinToString("\n") { it.getToolDescription().toString() }
}
