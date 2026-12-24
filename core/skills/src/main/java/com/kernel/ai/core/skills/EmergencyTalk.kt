package com.kernel.ai.core.skills

/** What the chat may ask about emergencies (#3187). The rules are in [EmergencyCall]. */
object EmergencyTalk {
    /** The number to ring where the phone is. `EmergencyDialler` sets the look-up. */
    @Volatile
    internal var lookUpNumber: () -> String = { EmergencyCall.localNumber("") }

    fun localNumber(): String = runCatching { lookUpNumber() }.getOrDefault(EmergencyCall.localNumber(""))

    /** [text] may tell of a danger. Wide: it only makes the check of a reply stricter. */
    fun mayBeDanger(text: String): Boolean = EmergencyCall.mayBeDanger(text)
}
