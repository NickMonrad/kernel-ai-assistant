package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.slot.SLOT_MAX_RETRIES

/**
 * Silence re-prompts per voice turn, shared by Actions and chat so the surfaces stay in step (#2070).
 * A pending slot or place question shares its miss cap with typed non-answers (#2413): [SLOT_MAX_RETRIES] re-asks,
 * then the question ends quietly. A plain command gets [COMMAND_MAX_VOICE_RETRIES] silent re-prompt.
 */
internal const val SLOT_REPLY_MAX_VOICE_RETRIES = SLOT_MAX_RETRIES
internal const val COMMAND_MAX_VOICE_RETRIES = 1

/** Shown when a place question ends without acting on anything (#2079). */
internal const val PLACE_QUESTION_DROPPED_REPLY = "Okay, I didn't act on that."
