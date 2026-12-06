package com.kernel.ai.core.memory.turn

import java.util.UUID

/**
 * Identifies this process. A reply marked pending under a different token was cut off by process death (#2389).
 * Created once per process; a restarted process gets a new value.
 */
object ProcessToken {
    val value: String = UUID.randomUUID().toString()
}

/** Saved as the reply to a turn that process death cut off. Not indexed, not spoken, not replayed to the model (#2389). */
const val INTERRUPTED_TURN_NOTICE = "Jandal was closed before it could answer. Ask again to retry."

/** True for the notice itself, so the embedding rebuild, distillation and history replay can skip it (#2389). */
fun isInterruptedTurnNotice(role: String, content: String): Boolean =
    role == "assistant" && content == INTERRUPTED_TURN_NOTICE
