package com.kernel.ai.core.voice

import com.kernel.ai.core.voice.kokoro.KOKORO_LOW_MEMORY_MESSAGE

/** Card copy for each speech output engine, shared by setup step 2 and Settings > Voice (#1972). */
object VoiceOutputCopy {
    /** The sentence a voice sample speaks, shared by setup step 2 and Settings > Voice. */
    const val SAMPLE_TEXT = "Hi, this is Jandal. This is how this voice sounds."

    /** Shown when a Kokoro sample cannot play for a reason other than free memory. */
    const val KOKORO_SAMPLE_FAILED_MESSAGE = "Couldn't play the sample with Kokoro."

    /** Shown when the memory gate refuses a Kokoro sample while the chat model is loaded (#2586). */
    const val KOKORO_SAMPLE_MEMORY_MESSAGE = "Not enough free memory to play Kokoro while the AI model is loaded."

    /** Shown when the memory gate refuses a Kokoro sample and the chat model is not loaded (#2586). */
    const val KOKORO_SAMPLE_MEMORY_IDLE_MESSAGE = "Not enough free memory to play Kokoro right now."

    /** True when [message] is the memory gate's refusal, not a model or file failure (#2586). */
    fun isKokoroMemoryRefusal(message: String?): Boolean = message == KOKORO_LOW_MEMORY_MESSAGE

    /**
     * The line a refused or failed Kokoro sample shows (#2586). A memory refusal names the cause, and says "while the AI
     * model is loaded" only when [aiModelLoaded]; any other failure keeps the generic line.
     */
    fun kokoroSampleFailure(message: String?, aiModelLoaded: Boolean): String = when {
        !isKokoroMemoryRefusal(message) -> KOKORO_SAMPLE_FAILED_MESSAGE
        aiModelLoaded -> KOKORO_SAMPLE_MEMORY_MESSAGE
        else -> KOKORO_SAMPLE_MEMORY_IDLE_MESSAGE
    }

    fun title(engine: VoiceOutputEngine): String = when (engine) {
        VoiceOutputEngine.AndroidTts -> "Phone's built-in voice"
        VoiceOutputEngine.InflectMicroExperimental -> "Inflect Micro"
        VoiceOutputEngine.SherpaExperimental -> "Cori, natural voice"
        VoiceOutputEngine.KokoroExperimental -> engine.displayName
    }

    fun body(engine: VoiceOutputEngine): String = when (engine) {
        VoiceOutputEngine.AndroidTts -> "No download. Sounds more robotic."
        VoiceOutputEngine.InflectMicroExperimental -> "Higher-quality voice. Works offline."
        VoiceOutputEngine.SherpaExperimental -> "Sounds natural and works offline. Can be slower on older phones."
        VoiceOutputEngine.KokoroExperimental -> engine.description
    }
}
