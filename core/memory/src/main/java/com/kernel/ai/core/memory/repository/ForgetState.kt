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

    private val forgets = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * Counts the forgets that ran in this process (#3050), not the marks of forget commands. A reply whose turn began at
     * another count was written from what the model knew before the forget: see ConversationRepository.markIfForgotSince.
     */
    fun forgets(): Long = forgets.get()

    private val running = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * Runs a confirmed forget, from before it reads the messages until after its transaction (#3050). A reply saved in
     * between is not in what the forget read, and [forgets] counts only in the transaction, so [forgotSince] is also
     * true while [block] runs. A forget that ends without forgetting anything counts nothing.
     */
    suspend fun <T> whileForgetting(block: suspend () -> T): T {
        running.incrementAndGet()
        try {
            return block()
        } finally {
            running.decrementAndGet()
        }
    }

    /**
     * True when a reply whose turn began at [count], and which is saved by now, may have been missed by a forget. The
     * running forget is read first: when it ends in between, its count is already there.
     */
    fun forgotSince(count: Long): Boolean = running.get() > 0 || forgets.get() != count

    /** A confirmed forget runs now. What it has read is not to be added to: no chat summary is stored meanwhile (#3116). */
    fun isForgetting(): Boolean = running.get() > 0

    /** Called inside the forget's transaction. */
    internal fun forgetRan() {
        forgets.incrementAndGet()
    }

    private val removed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** The ids of the messages deleted after a forget (#2939), so that every open chat drops them. */
    internal fun remove(messageIds: Collection<String>) {
        removed += messageIds
        changed()
    }

    fun isRemoved(messageId: String): Boolean = messageId in removed

    /** Called after a forget state is written, in the same process. */
    fun changed() {
        version.incrementAndGet()
    }
}
