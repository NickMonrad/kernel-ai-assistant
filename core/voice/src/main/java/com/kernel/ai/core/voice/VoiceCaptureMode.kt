package com.kernel.ai.core.voice

enum class VoiceCaptureMode {
    Command,
    SlotReply,
    AlertCommand,
    Dictation,

    /**
     * True for a command turn (wake word, push-to-talk, alert command) and an ordinary dictation. False for a
     * [SlotReply]: a slot reply is free text (a message body, a name) and the timer-mishear rules in
     * [TranscriptNormaliser] must not rewrite it (#2167). A chat slot that is a time or duration is started as Command.
     */
    ;

    val allowsTimerMishearRules: Boolean
        get() = this != SlotReply
}
