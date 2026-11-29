package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.datetime.AndroidDatePatternLookup
import com.kernel.ai.core.datetime.DatePatternLookup
import com.kernel.ai.core.datetime.JandalDateTimeFormat

/**
 * JVM stand-in for Android's getBestDateTimePattern, which is a stub under unit tests.
 * Values are CLDR's patterns for the skeletons Follow phone uses. Real platform data is not exercised here.
 */
internal object JvmDatePatterns {
    private val enUs = mapOf("dMMMy" to "MMM d, y", "dMMM" to "MMM d", "EEEdMMMy" to "EEE, MMM d, y", "EEEdMMM" to "EEE, MMM d")

    // Bare "en" is the JVM default locale here; CLDR's English uses the en-US form for these skeletons.
    private val cldrPatterns = mapOf(
        "en" to enUs,
        "en-NZ" to mapOf("dMMMy" to "d MMM y", "dMMM" to "d MMM", "EEEdMMMy" to "EEE d MMM y", "EEEdMMM" to "EEE d MMM"),
        "en-US" to enUs,
        "en-GB" to mapOf("dMMMy" to "d MMM y", "dMMM" to "d MMM", "EEEdMMMy" to "EEE d MMM y", "EEEdMMM" to "EEE d MMM"),
    )

    private val lookup = DatePatternLookup { locale, skeleton ->
        cldrPatterns.getValue(locale.toLanguageTag()).getValue(skeleton)
    }

    fun install() {
        JandalDateTimeFormat.datePatterns = lookup
    }

    fun restore() {
        JandalDateTimeFormat.datePatterns = AndroidDatePatternLookup
    }
}
