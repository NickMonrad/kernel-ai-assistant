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
    /** Set on a reply cut after its text went silent (#2595). UI only: never persisted, indexed, replayed or spoken. */
    val interruptedNotice: Boolean = false,
    /** UI only (#2530): shows "View profile" under the intro chat's saved confirmation. Never persisted. */
    val profileAction: Boolean = false,
) {
    enum class Role { USER, ASSISTANT }
}
