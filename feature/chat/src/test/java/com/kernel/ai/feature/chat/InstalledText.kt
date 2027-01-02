package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.HistoryTurn
import io.mockk.MockKAnswerScope

/** What one `updateSystemPrompt(prompt, history)` call gives the model, as one text: the prompt, then the turns (#3419). */
internal fun MockKAnswerScope<*, *>.installedText(): String {
    val history = secondArg<List<HistoryTurn>>()
    if (history.isEmpty()) return firstArg()
    return firstArg<String>() + "\n\n[History]" + history.joinToString("") { "\nUser: ${it.user}\nAssistant: ${it.reply}" }
}
