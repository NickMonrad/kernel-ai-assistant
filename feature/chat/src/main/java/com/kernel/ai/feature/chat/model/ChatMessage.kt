package com.kernel.ai.feature.chat.model

import com.kernel.ai.core.skills.StartedContact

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
    /**
     * The text the engine replays for this user message, when it differs from [content]. A framed turn stores its
     * hand-off text and note here, not the full message (ADR 0023, PR 2a). Not persisted: a restored chat replays [content].
     */
    val engineContent: String? = null,
    /** #2939: the stored forget state ("forgotten", "command") or null. A marked message stays visible but is not replayed. */
    val forgetState: String? = null,
    /** #2880: on a reply, the native tokens a replay of this exchange takes. Null when it is not known. */
    val exchangeTokens: Int? = null,
    /** #3187: the calls, texts and emails started in the turn of this reply. Stored with it, never shown. */
    val started: List<StartedContact> = emptyList(),
) {
    enum class Role { USER, ASSISTANT }
}
