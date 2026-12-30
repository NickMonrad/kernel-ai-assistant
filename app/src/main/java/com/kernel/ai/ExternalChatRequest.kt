package com.kernel.ai

/**
 * A chat question delivered from outside the app (`chat_input`: widget voice, intent), #2959.
 * [serial] is new for every delivery, so the same text sent again is a different request and
 * changes the `LaunchedEffect` key in `KernelNavHost`.
 */
data class ExternalChatRequest(val query: String, val serial: Int)

/** The request for a new delivery of [text], one serial above the last request (or 1 for the first). */
fun ExternalChatRequest?.next(text: String): ExternalChatRequest =
    ExternalChatRequest(text, (this?.serial ?: 0) + 1)
