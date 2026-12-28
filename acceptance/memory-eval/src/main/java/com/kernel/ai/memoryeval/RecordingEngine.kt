package com.kernel.ai.memoryeval

import com.kernel.ai.core.inference.InferenceEngine
import com.kernel.ai.core.inference.OneShotOutcome
import java.security.MessageDigest

/**
 * The real engine, with every one-shot call written down. It passes prompts and options through unchanged, so distillation
 * behaves exactly as in the app while the run also learns the raw output, the timing and which prompt was used.
 */
class RecordingEngine(
    private val real: InferenceEngine,
    private val nowMs: () -> Long,
) : InferenceEngine by real {

    private val calls = mutableListOf<ModelCall>()
    private val seenPrompts = sortedSetOf<String>()

    /** Short fingerprints of the distinct prompt wordings sent so far. A changed prompt gives a changed fingerprint. */
    val promptVersions: List<String> get() = seenPrompts.toList()

    /** The calls since the last take. */
    fun takeCalls(): List<ModelCall> = calls.toList().also { calls.clear() }

    override suspend fun generateOnceOutcome(
        prompt: String,
        systemPrompt: String?,
        thinkingEnabled: Boolean?,
        stopOnFirstJsonObject: Boolean,
    ): OneShotOutcome {
        seenPrompts += fingerprint(systemPrompt, prompt)
        val start = nowMs()
        val outcome = try {
            real.generateOnceOutcome(prompt, systemPrompt, thinkingEnabled, stopOnFirstJsonObject)
        } catch (e: Exception) {
            calls += ModelCall(e.javaClass.simpleName, nowMs() - start, "")
            throw e
        }
        calls += ModelCall(outcome.javaClass.simpleName, nowMs() - start, (outcome as? OneShotOutcome.Completed)?.text.orEmpty())
        return outcome
    }

    companion object {
        private const val TRANSCRIPT_START = "[CONVERSATION]"

        /** Hashes the instructions only: the transcript is cut off and digits are masked, because the length hint varies. */
        fun fingerprint(systemPrompt: String?, prompt: String): String {
            val wording = (systemPrompt.orEmpty() + "\n" + prompt.substringBefore(TRANSCRIPT_START))
                .map { if (it.isDigit()) '#' else it }.joinToString("")
            // "3–5" and "6–10" must mask to the same text.
            val masked = generateSequence(wording) { it.replace("##", "#") }.zipWithNext().first { (a, b) -> a == b }.first
            return MessageDigest.getInstance("SHA-256").digest(masked.toByteArray())
                .take(6).joinToString("") { "%02x".format(it) }
        }
    }
}
