package com.kernel.ai.core.memory.turn

import com.kernel.ai.core.memory.entity.MessageEntity
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Identifies this process for the in-flight marker written with each pending turn (#2389). Created once per process.
 * Whether a marker was cut off is decided by [LiveTurnRegistry]; the token only tells a close in this process from a kill.
 */
object ProcessToken {
    val value: String = UUID.randomUUID().toString()
}

/**
 * User message ids of the turns this process is still running (#2389). A turn leaves the registry when it ends, and
 * when its owning ViewModel is cleared, because a cleared turn is cancelled and can no longer save a reply. A marker
 * whose turn is not here was cut off, whichever process wrote it.
 */
object LiveTurnRegistry {
    private val liveTurns: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun turnStarted(userMsgId: String) {
        liveTurns.add(userMsgId)
    }

    fun turnEnded(userMsgId: String) {
        liveTurns.remove(userMsgId)
    }

    fun isTurnLive(userMsgId: String): Boolean = userMsgId in liveTurns
}

/**
 * #3384: the marker of a turn whose first parts are done and whose answer is still to come ("a pancake recipe and wake me at
 * 7:45"): the process token, then the id of the last message those parts showed.
 */
fun markerAfterParts(processToken: String, lastMessageId: String): String = "$processToken|$lastMessageId"

/** The process that wrote [marker]. */
fun markerProcess(marker: String?): String? = marker?.substringBefore('|')

/**
 * True when the turn of [userMsgId] was cut off before its answer: [last], the newest message, is still the user's own, or
 * the last one its finished parts showed ([markerAfterParts]).
 */
fun isCutOff(userMsgId: String, marker: String?, last: MessageEntity): Boolean =
    (last.id == userMsgId && last.role == "user") || last.id == marker?.substringAfter('|', "")

/** Saved as the reply to a turn that process death cut off. Not indexed, not spoken, not replayed to the model (#2389). */
const val INTERRUPTED_TURN_NOTICE = "Jandal was closed before it could answer. Ask again to retry."

/** True for the notice itself, so the embedding rebuild, distillation and history replay can skip it (#2389). */
fun isInterruptedTurnNotice(role: String, content: String): Boolean =
    role == "assistant" && content == INTERRUPTED_TURN_NOTICE
