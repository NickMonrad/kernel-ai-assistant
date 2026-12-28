package com.kernel.ai.core.inference

/** The user's stored "Hey Jandal" switch, not whether its service runs now (#3299). core:voice, which owns the setting, binds it. */
fun interface HeyJandalSwitch {
    suspend fun isOn(): Boolean
}
