package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.HelpReply
import com.kernel.ai.core.voice.HelpNumberSpeech

/** #3198: the help reply is always spoken in full, with its numbers digit by digit. Null for any other text. */
internal fun helpReplySpeech(text: String): String? = if (HelpReply.isReply(text)) HelpNumberSpeech.spell(text) else null
