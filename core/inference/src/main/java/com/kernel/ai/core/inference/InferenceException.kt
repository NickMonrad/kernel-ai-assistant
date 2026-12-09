package com.kernel.ai.core.inference

open class InferenceException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The native conversation has no room left for the prefill (LiteRT status 8). The caller can reset the
 * conversation, replay a shorter history and retry once.
 */
class ContextOverflowException(message: String, cause: Throwable? = null) : InferenceException(message, cause)

/**
 * A reply could not start its foreground service: the OS refused a background start and no other foreground service
 * holds the process (#2000, #2293). The reply produced no model output, so the chat tells the user.
 */
class BackgroundStartRefusedException : InferenceException("Reply could not start in the background")
