package com.kernel.ai.core.skills.natives

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2645 on device: the filler pattern that list adds check before and after the leading article is
 * stripped, compiled and run on the Android regex engine (ICU). Android's engine rejects some
 * constructs the desktop JVM accepts and gives \s, \b and friends Unicode meanings (#1968), so JVM
 * unit tests alone cannot prove this pattern is device-safe.
 */
@RunWith(AndroidJUnit4::class)
class ListFillerItemDeviceTest {

    @Test
    fun placeholderPhrasesMatch() {
        assertTrue(isFillerItem("of them"))
        assertTrue(isFillerItem("of these"))
        assertTrue(isFillerItem("more"))
        assertTrue(isFillerItem("something"))
    }

    @Test
    fun realItemsDoNotMatch() {
        assertFalse(isFillerItem("more milk"))
        assertFalse(isFillerItem("some oregano"))
        assertFalse(isFillerItem("oregano"))
    }
}