package com.kernel.ai.core.skills

import android.content.Context
import android.telephony.TelephonyManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The user's home country, resolved on-device: network country, then SIM country, then the first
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
        return listOf(network, sim, locale).firstOrNull { !it.isNullOrBlank() }?.lowercase()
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
