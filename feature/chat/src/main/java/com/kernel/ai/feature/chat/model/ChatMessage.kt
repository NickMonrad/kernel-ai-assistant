package com.kernel.ai.feature.chat.model

data class ChatMessage(
    val id: String,
    val role: Role,
    val content: String,
    val thinkingText: String? = null,
    val isStreaming: Boolean = false,
    val toolCall: ToolCallInfo? = null,
    /** Set on a reply cut at the context window. UI only: never persisted, indexed or spoken (#1703). */
    val contextLimitNotice: Boolean = false,
) {
    enum class Role { USER, ASSISTANT }
}
