package com.kernel.ai.core.skills

import android.content.Context
import com.kernel.ai.core.skills.natives.EmergencyDialler

/** What the chat may ask about emergencies (#3187). The rules are in [EmergencyCall]. */
object EmergencyTalk {
    @Volatile
    internal var lookUpNumber: () -> String = { EmergencyCall.localNumber("") }

    /** When the dialler last opened for an emergency number, or null. */
    @Volatile
    internal var dialledAtMillis: Long? = null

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

    /** [toolRequest] is a call to an emergency number or service. */
    fun isEmergencyCall(toolRequest: String): Boolean = "make_call" in toolRequest &&
        CONTACT_RE.find(toolRequest)?.groupValues?.get(1)?.let { EmergencyCall.target(it) } != null

    /** The dialler was opened for an emergency number in the last 15 minutes. */
    fun hasJustDialled(now: Long = System.currentTimeMillis()): Boolean = dialledAtMillis?.let { now - it in 0..JUST_MILLIS } == true

    private val CONTACT_RE = Regex("\"contact\"\\s*:\\s*\"([^\"]*)\"")
    private const val JUST_MILLIS = 15 * 60_000L
}
