package com.kernel.ai.core.memory.profile

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Android's `org.json` gives the text "null" for a JSON null, the one in JVM tests does not (#3159). */
@RunWith(AndroidJUnit4::class)
class UserProfileNullValuesDeviceTest {

    @Test
    fun wordsForNoValueAreNoValue() {
        for (value in listOf("null", "\"\"", "\"null\"", "\"Unknown\"", "\"N/A\"", "\" none \"")) {
            assertEquals(
                value,
                UserProfileYaml(facts = listOf("I like jazz")),
                UserProfileYaml.fromJson("""{"name":$value,"role":$value,"location":$value,"facts":[$value,"I like jazz"],"rules":[$value]}"""),
            )
        }
    }

    @Test
    fun otherValuesStay() {
        val profile = UserProfileYaml(name = "Nonette", location = "Taupō", context = listOf("I like jazz"))
        assertEquals(profile, UserProfileYaml.fromJson(profile.toJson()))
    }
}
