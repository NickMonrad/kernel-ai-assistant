package com.kernel.ai.core.memory.profile

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** #3159. `org.json` differs on Android: UserProfileNullValuesDeviceTest has the same cases. */
class UserProfileYamlTest {

    @ParameterizedTest
    @ValueSource(strings = ["null", "\"\"", "\" \"", "\"null\"", "\"Unknown\"", "\"N/A\"", "\" none \""])
    fun `a word for no value is no value`(value: String) {
        val profile = UserProfileYaml.fromJson("""{"name":$value,"role":$value,"location":$value,"facts":[$value,"I like jazz"],"rules":[$value]}""")
        assertEquals(UserProfileYaml(facts = listOf("I like jazz")), profile)
    }

    @Test
    fun `a value that only contains such a word stays`() {
        val profile = UserProfileYaml(name = "Nonette", role = "null-safety engineer", rules = listOf("None of my meals have nuts"))
        assertEquals(profile, UserProfileYaml.fromJson(profile.toJson()))
    }

    @Test
    fun `a structure with no value left is empty`() {
        assertTrue(UserProfileYaml.fromJson("""{"name":"null","context":[null]}""")!!.isEmpty())
    }
}
