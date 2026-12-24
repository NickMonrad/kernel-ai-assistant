package com.kernel.ai.core.skills.natives

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.telephony.TelephonyManager
import android.util.Log
import com.kernel.ai.core.skills.EmergencyCall
import com.kernel.ai.core.skills.EmergencyTalk
import com.kernel.ai.core.skills.SkillResult
import com.kernel.ai.core.skills.intent.LockedActionGate

/** #3031: opens the dialler for an emergency number. Nothing here ever places a call. */
internal class EmergencyDialler(private val context: Context) {

    init {
        EmergencyTalk.lookUpNumber = ::localNumber
    }

    /**
     * Opens the dialler with [number] filled in. Android does not let an app call an emergency number, so the reply says what the
     * user has to do and never that a call is on its way. [SkillResult.DirectReply] keeps the model from rewording it.
     */
    fun open(number: String): SkillResult = try {
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
        SkillResult.DirectReply(
            if (LockedActionGate.isLockedNow()) {
                "Unlock your phone and press call to ring $number, or tap Emergency on the lock screen."
            } else {
                "Press call to ring $number."
            },
        )
    } catch (e: RuntimeException) {
        Log.w("EmergencyDialler", "Emergency dialler did not open: ${e.javaClass.simpleName}")
        SkillResult.Failure(
            skillName = "make_call",
            error = "I couldn't open the phone app. Ring $number yourself.",
            technicalDetail = "No dialler: ${e.javaClass.simpleName}",
        )
    }

    /** True for the fixed numbers, and for any other that Android knows for this SIM, network or country. Needs no permission. */
    fun isEmergencyNumber(number: String): Boolean = number in EmergencyCall.NUMBERS ||
        runCatching { context.getSystemService(TelephonyManager::class.java).isEmergencyNumber(number) }.getOrDefault(false)

    /** The emergency number of the country the phone is in now, else of its SIM, else 111. */
    fun localNumber(): String {
        val country = runCatching {
            val telephony = context.getSystemService(TelephonyManager::class.java)
            telephony.networkCountryIso.ifBlank { telephony.simCountryIso }
        }.getOrNull().orEmpty().ifBlank { timeZoneCountry() }
        return EmergencyCall.localNumber(country)
    }

    /** With no network and no SIM: the country of the time zone. "" when the zone names none ("001" for UTC). */
    private fun timeZoneCountry(): String = runCatching {
        android.icu.util.TimeZone.getRegion(java.util.TimeZone.getDefault().id).orEmpty()
    }.getOrDefault("").takeIf { it.length == 2 }.orEmpty()
}
