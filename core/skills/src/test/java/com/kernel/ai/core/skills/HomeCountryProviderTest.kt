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
            // No resources: the locale fallback is not under test here.
            every { resources } throws RuntimeException("no resources in unit test")
        }
        return HomeCountryProvider(context)
    }

    @Test
    fun `home country prefers SIM over network when roaming`() {
        // NZ SIM registered on an Australian network: home is NZ.
        assertEquals("nz", provider(sim = "nz", network = "au").homeCountryCode())
    }

    @Test
    fun `current country prefers network over SIM when roaming`() {
        // Same phone: weather keeps the order it used before, so the current country is AU.
        assertEquals("au", provider(sim = "nz", network = "au").currentCountryCode())
    }

    @Test
    fun `home country falls back to network when no SIM country`() {
        assertEquals("au", provider(sim = "", network = "au").homeCountryCode())
    }

    @Test
    fun `current country falls back to SIM when no network country`() {
        assertEquals("nz", provider(sim = "nz", network = "").currentCountryCode())
    }

    @Test
    fun `no country when nothing on the device names one`() {
        val p = provider(sim = null, network = "")
        assertNull(p.homeCountryCode())
        assertNull(p.currentCountryCode())
    }

    @Test
    fun `englishCountryName resolves ISO codes locale-independently`() {
        assertEquals("New Zealand", HomeCountryProvider.englishCountryName("nz"))
        assertEquals("Australia", HomeCountryProvider.englishCountryName("AU"))
    }
}
