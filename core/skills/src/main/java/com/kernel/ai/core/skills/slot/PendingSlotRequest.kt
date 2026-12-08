package com.kernel.ai.core.skills.slot

/**
 * Represents an in-flight slot-filling request — a matched intent whose execution
 * is paused pending a user reply that will fill [missingSlot].
 *
 * [misses] counts the attempts at [missingSlot] that did not answer it: silence, a reply that is not an answer, or
 * an invalid value. It is one count for the question, whatever the input mode, and it resets when a new slot is asked.
 */
data class PendingSlotRequest(
    val intentName: String,
    val existingParams: Map<String, String>,
    val missingSlot: SlotSpec,
    val isRecovery: Boolean = false,
    val misses: Int = 0,
) {
    val promptMessage: String get() = missingSlot.buildPrompt(existingParams)
}
