package com.kernel.ai.core.memory.turn

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Identifies this process. A reply marked pending under a different token was cut off by process death (#2389).
 * Created once per process; a restarted process gets a new value.
 */
object ProcessToken {
    val value: String = UUID.randomUUID().toString()

    /** User message ids of turns this process is still running. A marker whose turn is not here was cut off. */
    private val liveTurns: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun turnStarted(userMsgId: String) {
        liveTurns.add(userMsgId)
    }

    fun turnEnded(userMsgId: String) {
        liveTurns.remove(userMsgId)
    }

    fun isTurnLive(userMsgId: String): Boolean = userMsgId in liveTurns
}

/** Saved as the reply to a turn that process death cut off. Not indexed, not spoken, not replayed to the model (#2389). */
const val INTERRUPTED_TURN_NOTICE = "Jandal was closed before it could answer. Ask again to retry."

/** True for the notice itself, so the embedding rebuild, distillation and history replay can skip it (#2389). */
fun isInterruptedTurnNotice(role: String, content: String): Boolean =
    role == "assistant" && content == INTERRUPTED_TURN_NOTICE
