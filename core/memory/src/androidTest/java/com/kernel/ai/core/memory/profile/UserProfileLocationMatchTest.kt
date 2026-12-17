package com.kernel.ai.core.memory.profile

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device check of the location matcher (#2540). Its regexes use \p{L}, \p{N}, \p{M} and
 * Unicode NFD folding, which JVM unit tests do not exercise the same way as Android ICU.
 */
@RunWith(AndroidJUnit4::class)
class UserProfileLocationMatchTest {

    @Test
    fun macronSpellingKeptInBothDirections() {
        assertEquals(
            "Taupō",
            UserProfileExtractionUseCase.keepLocationFromInput("Taupo", "I live in Taupō"),
        )
        assertEquals(
            "Taupo",
            UserProfileExtractionUseCase.keepLocationFromInput("Taupō", "I live in Taupo"),
        )
    }

    @Test
    fun whangareiKeepsUsersMacron() {
        assertEquals(
            "Whangārei",
            UserProfileExtractionUseCase.keepLocationFromInput("Whangarei", "I live in Whangārei"),
        )
    }

    @Test
    fun palmerstonDoubleSpaceCollapsed() {
        assertEquals(
            "Palmerston North",
            UserProfileExtractionUseCase.keepLocationFromInput(
                "Palmerston North",
                "I live in Palmerston  North",
            ),
        )
    }
}
