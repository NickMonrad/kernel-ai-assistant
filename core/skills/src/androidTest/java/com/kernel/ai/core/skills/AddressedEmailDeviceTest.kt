package com.kernel.ai.core.skills

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** #3329: the patterns of [AddressedEmail] on Android's own regex engine (ICU), one row or more for each, and none of them slow. */
@RunWith(AndroidJUnit4::class)
class AddressedEmailDeviceTest {

    private fun read(said: String): String? = when (val email = AddressedEmail.read(said)) {
        is AddressedEmail.Reading.Draft -> "${email.contact} | ${email.subject ?: "-"} | ${email.body ?: "-"}"
        AddressedEmail.Reading.TakenBack -> "taken back"
        null -> null
    }

    @Test
    fun readsAsOnTheJvm() {
        listOf(
            "Email demo@example.com saying hello" to "demo@example.com | - | hello",
            "Send an email to demo+test@example.com saying fish & chips? 50% off #1" to "demo+test@example.com | - | fish & chips? 50% off #1",
            "Send demo@example.com an email saying hello" to "demo@example.com | - | hello",
            "Email demo@example.com: running late" to "demo@example.com | - | running late",
            "Email demo@example.com that we're late" to "demo@example.com | - | we're late",
            "Email demo@example.com and let them know that the bus is late" to "demo@example.com | - | the bus is late",
            "Send an email to demo@example.com with the subject Friday and tell them I'll be late" to "demo@example.com | Friday | I'll be late",
            "Email demo@example.com about the message from Tom saying it's fine" to "demo@example.com | the message from Tom | it's fine",
            "Email demo@example.com saying I'll be late with the subject Friday" to "demo@example.com | Friday | I'll be late",
            "Email demo@example.com saying I need help with the subject maths" to "demo@example.com | - | I need help with the subject maths",
            "Email demo@example.com with the subject Friday" to "demo@example.com | Friday | -",
            "email demo dot name plus test at example dot co dot nz saying hello" to "demo.name+test@example.co.nz | - | hello",
            "Email Hana M\u0101ia with the subject Friday and tell her I'll be late" to "Hana M\u0101ia | Friday | I'll be late",
            "Email demo@example.com I'm running late" to "demo@example.com | - | I'm running late",
            "Email demo@example.com about rent and bills saying they are due" to "demo@example.com | rent and bills | they are due",
            "Email demo@example.com saying please reply with the subject line unchanged" to "demo@example.com | - | please reply with the subject line unchanged",
            "Email demo@example.com saying I'll get the milk. Don't bother." to "demo@example.com | - | I'll get the milk. Don't bother.",
            "Email demo@example.com saying hello. Actually, don't." to "taken back",
        ).forEach { (said, expected) -> assertEquals(said, expected, read(said)) }
        listOf(
            "Email demo@example.com and ask them to call me", "Email demo@example.com and tell them about the party", "email sam at 9.30 saying hello",
            "Remember Sam's email is demo@example.com", "Remind me to email demo@example.com saying hello", "Email me the notes",
            "Email demo@example.com about dinner and text Sam saying I'm late", "Email demo@example.com about what people are saying online", "Email demo@example.com about dinner and take a note saying buy wine", "Email him about the rent saying it's late",
        ).forEach { assertNull(it, read(it)) }
        assertEquals(listOf(true, true, false, false), listOf("demo@example.com", "demo@example.com, test@example.com", "demo@example.com I'm late", "demo").map(AddressedEmail::isCleanAddress))
    }

    @Test
    fun longTextsAreReadQuickly() {
        val words = List(600) { "and tell them with the subject dot" }.joinToString(" ")
        listOf(
            "Email demo@example.com saying $words", "Email demo@example.com about $words", "email $words", "email demo " + "dot a ".repeat(2000),
            "Email demo@example.com" + " ".repeat(5000) + "x", "Email demo@example.com about a" + " ".repeat(5000) + "x", "Email demo@example.com saying a" + " , ".repeat(3000) + "x",
            "email " + "a".repeat(8000), "Email demo@" + "a.".repeat(3000),
        ).forEach {
            val start = System.nanoTime()
            AddressedEmail.read(it)
            assertTrue(it.take(60), System.nanoTime() - start < 1_000_000_000)
        }
    }
}
