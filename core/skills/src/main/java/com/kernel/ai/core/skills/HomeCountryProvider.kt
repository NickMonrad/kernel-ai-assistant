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
 * Country signals on the device, read without location or network requests (#1894).
 *
 * Two orders, on purpose:
 * - [homeCountryCode]: SIM, then network, then locale. The SIM country is the user's home, so a roaming
 *   NZ SIM on an Australian network is "nz". Used to bias Wikipedia disambiguation (#2437).
 * - [currentCountryCode]: network, then SIM, then locale. The order weather geocoding used before this
 *   change (#1894). Kept unchanged so weather behaviour does not move.
 */
@Singleton
class HomeCountryProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /** Lower-case ISO 3166 alpha-2 code for the home country, or null when nothing names one. */
    fun homeCountryCode(): String? {
        val (network, sim, locale) = signals()
        val resolved = listOf(sim, network, locale).firstOrNull { !it.isNullOrBlank() }?.lowercase()
        logResolved("home", network, sim, locale, resolved)
        return resolved
    }

    /** Lower-case ISO 3166 alpha-2 code for the country the phone is on now, or null. */
    fun currentCountryCode(): String? {
        val (network, sim, locale) = signals()
        val resolved = listOf(network, sim, locale).firstOrNull { !it.isNullOrBlank() }?.lowercase()
        logResolved("current", network, sim, locale, resolved)
        return resolved
    }

    private data class Signals(val network: String?, val sim: String?, val locale: String?)

    private fun signals(): Signals {
        val telephony = telephonyManager()
        val network = runCatching { telephony?.networkCountryIso }.getOrNull()
        val sim = runCatching { telephony?.simCountryIso }.getOrNull()
        val locale = runCatching { context.resources.configuration.locales[0].country }.getOrNull()
        return Signals(network, sim, locale)
    }

    private fun logResolved(purpose: String, network: String?, sim: String?, locale: String?, resolved: String?) {
        if (DebugVerboseLog.active()) {
            Log.d(TAG, "HomeCountryProvider($purpose): network=$network sim=$sim locale=$locale resolved=$resolved")
        }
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
