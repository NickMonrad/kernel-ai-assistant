package com.kernel.ai.core.skills

import android.content.Context
import com.kernel.ai.core.skills.natives.EmergencyDialler

/** What the chat may ask about emergencies (#3187). The rules are in [EmergencyCall]. */
object EmergencyTalk {
    @Volatile
    internal var lookUpNumber: () -> String = { EmergencyCall.localNumber("") }

    /** At the start of the app, so that the number is the local one from the first reply. */
    fun install(context: Context) {
        lookUpNumber = EmergencyDialler(context.applicationContext)::localNumber
    }

    /** The number to ring where the phone is. */
    fun localNumber(): String = runCatching { lookUpNumber() }.getOrDefault(EmergencyCall.localNumber(""))

    /** [text] may tell of a danger. Wide: one word such as "fire" is enough. */
    fun mayBeDanger(text: String): Boolean = EmergencyCall.mayBeDanger(text)

    /** [text] says that somebody is in danger, or asks for help. Not "how do I treat a burn" or "my phone died". */
    fun isDanger(text: String): Boolean = EmergencyCall.isDanger(text)
}
