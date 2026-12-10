package com.kernel.ai.core.skills

import android.content.Context
import android.util.Log
import com.kernel.ai.core.inference.diagnostics.DebugVerboseLog
import android.telephony.TelephonyManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "KernelAI"

/**
 * The user's home country, resolved on-device: SIM country, then network country, then the first
 * app locale's region. No location is read and no network request is made (#1894). Used to bias
 * place lookups (weather geocoding, #1894; Wikipedia disambiguation, #2437).
 */
@Singleton
class HomeCountryProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /** Lower-case ISO 3166 alpha-2 code, or null when nothing on the device names a country. */
    fun countryCode(): String? {
        val telephony = telephonyManager()
        val network = runCatching { telephony?.networkCountryIso }.getOrNull()
        val sim = runCatching { telephony?.simCountryIso }.getOrNull()
        val locale = runCatching { context.resources.configuration.locales[0].country }.getOrNull()
        // SIM country first: it is the home country. Network country is where the phone is registered now and
        // changes when roaming (an NZ SIM on an Australian network is "au" here).
        val resolved = listOf(sim, network, locale).firstOrNull { !it.isNullOrBlank() }?.lowercase()
        if (DebugVerboseLog.active()) {
            Log.d(TAG, "HomeCountryProvider: network=$network sim=$sim locale=$locale resolved=$resolved")
        }
        return resolved
    }

    private fun telephonyManager(): TelephonyManager? =
        runCatching { context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager }.getOrNull()

    companion object {
        /** English country name for an ISO code, locale-independent (#1894). Null if unknown. */
        internal fun englishCountryName(countryCode: String): String? {
            val upper = countryCode.uppercase()
            return java.util.Locale("", upper).getDisplayCountry(java.util.Locale.ENGLISH)
                .takeIf { it.isNotBlank() && it != upper }
        }
    }
}
