package com.kernel.ai.core.skills

import android.content.Context
import android.telephony.TelephonyManager
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HomeCountryProviderTest {

    private fun provider(sim: String?, network: String?): HomeCountryProvider {
        val telephony = mockk<TelephonyManager> {
            every { simCountryIso } returns sim
            every { networkCountryIso } returns network
        }
        val context = mockk<Context> {
            every { getSystemService(Context.TELEPHONY_SERVICE) } returns telephony
            // Locale fallback is not under test here: no resources means no locale country.
            every { resources } throws RuntimeException("no resources in unit test")
        }
        return HomeCountryProvider(context)
    }

    @Test
    fun `SIM country wins over network country when roaming`() {
        // An NZ SIM registered on an Australian network reports network "au" and SIM "nz": home is NZ.
        assertEquals("nz", provider(sim = "nz", network = "au").countryCode())
    }

    @Test
    fun `network country is used when no SIM country is available`() {
        assertEquals("au", provider(sim = "", network = "au").countryCode())
    }

    @Test
    fun `no country when nothing on the device names one`() {
        assertNull(provider(sim = null, network = "").countryCode())
    }

    @Test
    fun `englishCountryName resolves ISO codes locale-independently`() {
        assertEquals("New Zealand", HomeCountryProvider.englishCountryName("nz"))
        assertEquals("Australia", HomeCountryProvider.englishCountryName("AU"))
    }
}
