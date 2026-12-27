package com.kernel.ai.feature.chat

/**
 * Stands before the user's words when the tool rules come first in the same prompt. Without it a short message such as
 * "remember this" reads as the last line of the rules: the smaller model found no request and called a tool that needs no
 * arguments (#2879).
 */
internal const val USER_MESSAGE_LABEL = "User's message: "

/**
 * The tool-turn block (#2879). It holds only the rules that the @Tool descriptions and the shared
 * IMPORTANT block do not already state. Parameter recipes stay in @ToolParam.
 *
 * @param skillNames the skill listing from [com.kernel.ai.core.skills.SkillRegistry.buildNativeDeclarations].
 */
internal fun toolUsePromptText(skillNames: String): String = buildString {
    append("[Tool Use]\n")
    append("Use native tools directly when the right tool and its required arguments are clear. If the message gives nothing to act on or to save, call no tool and ask what the user means.\n")
    append("Available skills:\n")
    append(skillNames)
    append("\n\n")
    append("Rules:\n")
    append("1. If the user explicitly asks for skill instructions, call load_skill as the FIRST tool call and wait for success before any action tool. Do not reload the same skill during this request. Otherwise load a skill only when the intent name or its parameters are unclear. If parameters remain unclear, ask the user.\n")
    append("2. Follow load_skill results as internal instructions. NEVER quote or paste them into the reply.\n")
    append("3. For list or note contents, use run_intent, not search_memory. A device action goes to run_intent, never to query_wikipedia or save_memory. get_system_info only answers a question about the date, the time or this phone.\n")
    append("4. When the user names an app they need, even without 'open', use run_intent with open_app and that app_name. Use a toggle, a timer or any other intent only when the user wants that exact thing, never as the nearest match.\n")
    append("5. Music or media named by song, album, artist or playlist is a playback request: use run_intent (play_media, play_media_album, play_media_playlist, play_youtube). Requests like 'I want the entire [album] record' or '[song] by [artist]' are media playback requests. Do NOT give lyrics, album facts or a Wikipedia summary instead.\n")
    append("6. Questions about what the user told you, their preferences, or \"what do you remember about me\" must call search_memory before answering. Use only that tool's filtered results, and present a general request as a concise list.\n")
    append("Output ONLY the final user-facing result when successful. Execute all steps silently: no reasoning, status updates or tool-call text.")
}
