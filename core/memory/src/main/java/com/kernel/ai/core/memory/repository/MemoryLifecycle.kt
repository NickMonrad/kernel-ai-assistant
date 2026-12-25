package com.kernel.ai.core.memory.repository

/** Whether a stored memory is in use (#1828). Only active memories are recalled. The others are kept as history. */
object MemoryStatus {
    const val ACTIVE = "active"

    /** A newer memory replaced it; `superseded_by` names that memory. */
    const val SUPERSEDED = "superseded"

    /** Old and unused, or beyond the limit. Kept until the user forgets it or deletes its chat, and never recalled. */
    const val ARCHIVED = "archived"
}

/** Whose words a stored memory is (#1828). Kept as text, so a later value needs no migration. */
object MemoryOrigin {
    /** Not recorded: every memory saved before Room 66. */
    const val UNKNOWN = "unknown"

    /** The user's own words: "remember that ...", or typed on the Memory screen. */
    const val USER_STATED = "user_stated"

    /** The user rewrote the saved text on the Memory screen. */
    const val USER_EDITED = "user_edited"

    /** Written by something else, then accepted unchanged by the user. */
    const val USER_CONFIRMED = "user_confirmed"

    /** Written by the model: its save_memory call, or a chat summary. */
    const val MODEL_EXTRACTED = "model_extracted"

    /** Built by the app from its own data, for example a meal plan summary. */
    const val APP_GENERATED = "app_generated"
}
