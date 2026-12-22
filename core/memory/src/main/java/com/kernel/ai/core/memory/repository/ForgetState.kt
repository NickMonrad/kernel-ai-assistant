package com.kernel.ai.core.memory.repository

/**
 * The forget state of a stored message (#2939). A message with a state stays visible in the chat but is never indexed,
 * distilled or replayed. Set only when a turn was handled by the forget flow, never by the words in it.
 */
object ForgetState {
    /** The fact was forgotten: the message stated it. */
    const val FORGOTTEN = "forgotten"

    /** A forget request, its yes or choice, or the reply to one. Quotes or asks about a fact, so it is not memory. */
    const val COMMAND = "command"

    private val version = java.util.concurrent.atomic.AtomicLong(0L)

    /** Counts every change to a message's forget state in this process (#2939). A chat screen copies the marks when it changes. */
    fun version(): Long = version.get()

    /** Called after a forget state is written, in the same process. */
    fun changed() {
        version.incrementAndGet()
    }
}
