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

    /**
     * This question after one more miss (#2413), or null when the cap ends it. Chat and Quick Actions both count a miss
     * through this step, so the re-ask carries the count. [missingSlot] is what the re-ask asks.
     */
    fun withMiss(missingSlot: SlotSpec = this.missingSlot): PendingSlotRequest? {
        val count = nextMissCount(misses) ?: return null
        return copy(missingSlot = missingSlot, misses = count)
    }
}
