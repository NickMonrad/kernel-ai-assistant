package com.kernel.ai.feature.chat.model

import com.kernel.ai.core.skills.ToolPresentation

data class ToolCallInfo(
    val skillName: String,
    val requestJson: String,   // the raw JSON Gemma-4 output
    val resultText: String,    // the skill result (success message or error)
    val isSuccess: Boolean,
    val presentation: ToolPresentation? = null,
    val spokenSummary: String? = null,
    /** Every tool of the turn, in order ("query_wikipedia>run_intent"), when there was more than this one (#2452). */
    val turnTools: String? = null,
)
