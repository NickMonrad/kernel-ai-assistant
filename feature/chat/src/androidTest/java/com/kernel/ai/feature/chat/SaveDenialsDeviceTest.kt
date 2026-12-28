package com.kernel.ai.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2956: the save-denial patterns under Android's ICU regex engine. A repeat inside a repeat backtracks without end there,
 * and the JVM hides it, so only this run on a phone shows it.
 */
@RunWith(AndroidJUnit4::class)
class SaveDenialsDeviceTest {

    @Test
    fun aDenialIsRemovedOnAndroidRegex() {
        assertEquals("Call the vet now.", withoutSaveDenials("It's not saved, so call the vet now.", "the milk is off"))
        assertEquals(SAVE_STANDS_REPLY, withoutSaveDenials("Sorry, it's not saved.", "the milk is off"))
    }

    @Test(timeout = 10_000)
    fun aLongRunOfSymbolsBesideADenialIsFast() {
        for (symbol in listOf("-", "=", "*-", "\u2014", "- ")) for (count in listOf(32, 64, 900)) {
            val run = symbol.repeat(count).trim() + "x."
            assertEquals(run, withoutSaveDenials("It's not saved, $run", "the milk is off"))
        }
    }
}
