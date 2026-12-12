package com.kernel.ai.core.voice

enum class VoiceCaptureMode {
    Command,
    SlotReply,
    AlertCommand,
    Dictation,

    /**
     * True only for a whole command turn (wake word, push-to-talk, or an alert command). A slot reply is free text
     * (a message body, a name), so the timer-mishear rules in [TranscriptNormaliser] must not rewrite it (#2167).
     */
    ;

    val allowsTimerMishearRules: Boolean
        get() = this == Command || this == AlertCommand
}
