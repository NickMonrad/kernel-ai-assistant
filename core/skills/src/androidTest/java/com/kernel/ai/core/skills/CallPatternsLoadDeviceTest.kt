package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.Modifier

/**
 * #3126 on device: every pattern of [EmergencyCall] compiled and run on the Android regex engine (ICU), see #1968.
 * Only harmless sentences: never add a call for help, a service or an emergency number here.
 */
@RunWith(AndroidJUnit4::class)
class CallPatternsLoadDeviceTest {

    private val harmless = listOf("call Mum", "what's the weather", "call Mum and then play some music", "I need milk, please", "get me the recipe")

    @Test
    fun everyPatternCompilesAndRuns() {
        // Reading the fields initialises the object, which compiles them all. A lazy pattern would need its own read here.
        val fields = EmergencyCall::class.java.declaredFields.onEach { it.isAccessible = true }
        assertTrue("lazy field", fields.none { Lazy::class.java.isAssignableFrom(it.type) })
        val patterns = fields.filter { it.type == Regex::class.java && Modifier.isStatic(it.modifiers) }.map { it.get(null) as Regex }
        assertTrue("only ${patterns.size} patterns", patterns.size >= 30)
        for (pattern in patterns) for (text in harmless) {
            pattern.matches(text)
            pattern.findAll(text).count()
        }
    }

    @Test
    fun harmlessSentencesAreNotCallsForHelp() = harmless.forEach(::assertOrdinary)

    @Test(timeout = 30_000)
    fun longTextIsRead() {
        val words = "the garden is green and we had tea with a friend at home, "
        assertOrdinary("call Mum " + words.repeat(20_000 / words.length + 1))
        assertOrdinary(words.repeat(20_000 / words.length + 1))
    }

    private fun assertOrdinary(text: String) {
        assertNull(EmergencyCall.target(text))
        assertNull(EmergencyCall.target(text.removePrefix("call ")))
        assertNull(EmergencyCall.commandIn(text, lost = false))
        assertNull(EmergencyCall.commandIn(text, lost = true))
        assertNull(EmergencyCall.commandAtStart(text))
        assertNull(EmergencyCall.requestAtEnd(text))
        assertNull(EmergencyCall.requestInPart(text))
        assertNull(EmergencyCall.wholeRequest(text))
        assertFalse(EmergencyCall.isOnlyCall(text))
        EmergencyCall.mayCall(text)
    }
}
