package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3329: an email to a typed address opens its draft without the model, and its words stay as they are. */
class AddressedEmailTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    /** "address | subject | text", with "-" for what is missing, or null when no email starts. */
    private fun email(said: String): String? = when (val route = router.route(said)) {
        is RouteResult.RegexMatch -> route.intent
        is RouteResult.NeedsSlot -> route.intent
        else -> null
    }?.takeIf { it.intentName == "send_email" }?.params?.let { listOf("contact", "subject", "body").joinToString(" | ") { key -> it[key] ?: "-" } }

    private fun opens(said: String): Boolean = (router.route(said) as? RouteResult.RegexMatch)?.intent?.intentName == "send_email"

    private fun check(vararg rows: Pair<String, String?>) =
        assertEquals(rows.joinToString("\n") { "${it.first} -> ${it.second}" }, rows.joinToString("\n") { "${it.first} -> ${email(it.first)}" })

    @Test
    fun `an address with a text opens the draft, and every character stays`() {
        val rows = arrayOf(
            "Email demo@example.com saying hello" to "demo@example.com | - | hello",
            "send an email to demo@example.com saying hello" to "demo@example.com | - | hello",
            "Send an email to demo+test@example.com saying fish & chips? 50% off #1" to "demo+test@example.com | - | fish & chips? 50% off #1",
            "Email Demo.Name@Example.co.nz saying HELLO There" to "Demo.Name@Example.co.nz | - | HELLO There",
            "Email demo@example.com saying Are you coming?" to "demo@example.com | - | Are you coming?",
            "Email demo@example.com saying see you at 5, thanks" to "demo@example.com | - | see you at 5, thanks",
            "Email demo@example.com saying a = b; c/d \"quoted\" it's 100%" to "demo@example.com | - | a = b; c/d \"quoted\" it's 100%",
            "Email demo@example.com saying first line\nsecond line" to "demo@example.com | - | first line\nsecond line",
            "Email demo@example.com and tell them I'll be late" to "demo@example.com | - | I'll be late",
            "Email demo@example.com and let them know that the bus is late" to "demo@example.com | - | the bus is late",
            "Email demo@example.com that we're on our way" to "demo@example.com | - | we're on our way",
            "Email demo@example.com to say kia ora" to "demo@example.com | - | kia ora",
            "Email demo@example.com: running late" to "demo@example.com | - | running late",
            "Send demo@example.com an email saying hello" to "demo@example.com | - | hello",
            "Hey Jandal, can you please email demo@example.com saying hello" to "demo@example.com | - | hello",
            "I'd like to send an email to demo@example.com saying hello" to "demo@example.com | - | hello",
        )
        check(*rows)
        assertTrue(rows.all { opens(it.first) })
    }

    @Test
    fun `the words of the text run nothing, and no day or time in them changes`() = check(
        "Email demo@example.com saying cancel the alarm" to "demo@example.com | - | cancel the alarm",
        "Email demo@example.com saying hello and turn on the torch" to "demo@example.com | - | hello and turn on the torch",
        "Email demo@example.com saying hello. Set a timer for 5 minutes." to "demo@example.com | - | hello. Set a timer for 5 minutes.",
        "Email demo@example.com saying see you the day after tomorrow at half 5" to "demo@example.com | - | see you the day after tomorrow at half 5",
        "Email demo@example.com saying remind me to call mum" to "demo@example.com | - | remind me to call mum",
    )

    @Test
    fun `a subject and a text are one request, in either order`() {
        val rows = arrayOf(
            "Send an email to demo@example.com with the subject Friday and tell them I'll be late" to "demo@example.com | Friday | I'll be late",
            "Send an email to demo@example.com with the subject Friday saying I'll be late" to "demo@example.com | Friday | I'll be late",
            "email demo@example.com with a subject of Friday and say i'll be late" to "demo@example.com | Friday | i'll be late",
            "Email demo@example.com with the subject Q1 & Q2? #3 and tell them it's up 50%" to "demo@example.com | Q1 & Q2? #3 | it's up 50%",
            "Email demo@example.com subject: Lunch, body: See you at 1" to "demo@example.com | Lunch | See you at 1",
            "Email demo@example.com about lunch saying see you at 1" to "demo@example.com | lunch | see you at 1",
            "Email demo@example.com about the message from Tom saying it's fine" to "demo@example.com | the message from Tom | it's fine",
            "Email demo@example.com saying I'll be late with the subject Friday" to "demo@example.com | Friday | I'll be late",
            "Email Hana with the subject Friday and tell her I'll be late" to "Hana | Friday | I'll be late",
            "email hana with the subject friday and tell her i'll be late" to "hana | friday | i'll be late",
            "Send an email to aunty Kiri about lunch saying see you at 1" to "aunty Kiri | lunch | see you at 1",
        )
        check(*rows)
        assertTrue(rows.all { opens(it.first) })
    }

    @Test
    fun `words about a subject in the text stay in the text`() = check(
        "Email demo@example.com saying I need help with the subject maths" to "demo@example.com | - | I need help with the subject maths",
        "Email demo@example.com saying I'm happy with the subject you picked" to "demo@example.com | - | I'm happy with the subject you picked",
    )

    @Test
    fun `a subject alone asks for the text`() {
        check(
            "Email demo@example.com with the subject Friday" to "demo@example.com | Friday | -",
            "Email Hana with the subject Friday" to "Hana | Friday | -",
            "Email demo@example.com about the meeting" to "demo@example.com | the meeting | -",
        )
        assertEquals("body", (router.route("Email demo@example.com with the subject Friday") as RouteResult.NeedsSlot).missingSlot.name)
        assertEquals("subject", (router.route("Email demo@example.com") as RouteResult.NeedsSlot).missingSlot.name)
    }

    @Test
    fun `a spoken address is written out`() = check(
        "email demo at example dot com saying hello" to "demo@example.com | - | hello",
        "send an email to demo at example.com saying hello" to "demo@example.com | - | hello",
        "email demo dot name at example dot co dot nz saying hello" to "demo.name@example.co.nz | - | hello",
        "email demo plus test at example dot com with the subject friday and tell them i'll be late" to "demo+test@example.com | friday | i'll be late",
        "email sam at work saying hello" to null,
        "email sam at 9.30 saying hello" to null,
    )

    @Test
    fun `an address in a note, a reminder, a memory or a question starts no email`() {
        listOf(
            "Remember Sam's email is demo@example.com", "Remember that Sam's email is demo@example.com", "My email is demo@example.com",
            "Sam's email is demo@example.com", "Remind me to email demo@example.com saying hello", "Remind me at 5pm to email demo@example.com",
            "Make a note: email demo@example.com saying hello", "Note that Sam's email is demo@example.com", "Take a note: demo@example.com",
            "Add email demo@example.com to my to-do list", "Don't forget to email demo@example.com saying hello",
            "Don't email demo@example.com saying hello", "Did you email demo@example.com saying hello?", "How do I email demo@example.com?",
            "Should I email demo@example.com saying hello?", "If Sam calls, email demo@example.com saying hello",
            "I got an email from demo@example.com saying hello", "I sent an email to demo@example.com saying hello",
        ).forEach { assertNull(email(it), it) }
    }

    @Test
    fun `a take-back starts no email and the model can't send it either`() {
        listOf(
            "Email demo@example.com saying hello. Actually don't", "Email demo@example.com saying hello, no wait, don't",
            "Email demo@example.com saying hello. Actually, never mind.",
            "Email demo@example.com, actually never mind", "Email Hana saying hello. Actually, don't.",
        ).forEach { assertEquals(FallThroughFrame.Message, (router.route(it) as? RouteResult.FallThrough)?.frame, it) }
        assertEquals(listOf(QuickIntentRouter.NOTHING_DONE_REPLY), (router.route("Email demo@example.com saying hello. No, don't send it.") as RouteResult.Clauses).skipped)
        check(
            "Email Hana saying I'll get the milk. Don't bother." to "Hana | - | I'll get the milk. Don't bother",
            "Email demo@example.com saying I'll get the milk. Don't bother." to "demo@example.com | - | I'll get the milk. Don't bother.",
            "Email demo@example.com saying the booking is off. Cancel it." to "demo@example.com | - | the booking is off. Cancel it.",
            "Email demo@example.com saying I found the keys. Never mind." to "demo@example.com | - | I found the keys. Never mind.",
            "Email demo@example.com saying never mind" to "demo@example.com | - | never mind",
            "Email demo@example.com saying I found it, never mind" to "demo@example.com | - | I found it, never mind",
            "Email demo@example.com saying no, don't worry" to "demo@example.com | - | no, don't worry",
        )
    }

    @Test
    fun `beside another request the email comes as it is`() {
        val route = router.route("Turn on the torch and email demo@example.com saying hello") as RouteResult.Clauses
        assertEquals(listOf("toggle_flashlight_on", "send_email"), route.clauses.map { (it.result as RouteResult.RegexMatch).intent.intentName })
        // A subject alone takes no other request in.
        val subject = router.route("Email demo@example.com with the subject Friday and turn on the torch") as RouteResult.Clauses
        assertEquals("Friday", (subject.clauses.last().result as RouteResult.NeedsSlot).intent.params["subject"])
    }

    /** Review of #3396: the subject ran to the first "saying" over another request, and that request was lost. */
    @Test
    fun `a subject never takes in another request`() {
        fun parts(said: String) = (router.route(said) as? RouteResult.Clauses)?.clauses?.map { clause ->
            when (val result = clause.result) {
                is RouteResult.RegexMatch -> result.intent
                is RouteResult.NeedsSlot -> result.intent
                else -> null
            }?.let { intent -> intent.intentName + listOf("contact", "subject", "body", "message").mapNotNull { intent.params[it] } }
        }
        val dinner = "send_email[demo@example.com, dinner]"
        mapOf(
            "Email demo@example.com about dinner and text Sam saying I'm late" to listOf(dinner, "send_sms[Sam, I'm late]"),
            "Email demo@example.com about dinner and message Sam saying hi" to listOf(dinner, "send_sms[Sam, hi]"),
            "Email demo@example.com and message Sam saying hi" to listOf("send_email[demo@example.com]", "send_sms[Sam, hi]"),
            "Email demo@example.com with the subject dinner and text Sam saying hi" to listOf(dinner, "send_sms[Sam, hi]"),
        ).forEach { (said, expected) -> assertEquals(expected, parts(said), said) }
        listOf(
            "Email demo@example.com about dinner and remind me to text Sam saying hi", "Email demo@example.com about dinner then make a note saying buy wine",
            "Email demo@example.com about dinner. Turn on the torch. Tell them I'm late",
        ).forEach {
            // The email still has a question, so what Jandal does itself runs before it (#3384).
            assertTrue(dinner in parts(it)!!, it)
            assertTrue(parts(it)!!.size > 1, it)
        }
        listOf(
            "Email Hana about dinner and text Sam saying I'm late", "Email demo@example.com about dinner, text Sam saying I'm late",
            "Email Hana and text Sam about dinner saying hi", "Email Hana and Sam about dinner saying hi", "Email demo@example.com saying hello with the subject dinner and text Sam saying hi",
            "Email demo@example.com about dinner and take a note saying buy wine", "Email demo@example.com about dinner and leave a note saying buy wine",
            "Email demo@example.com about dinner and reply to Sam saying hi", "Email demo@example.com about dinner and whatsapp Sam saying hi",
            "Email demo@example.com about dinner plus text Sam saying hi",
        ).forEach { assertNull(AddressedEmail.read(it), it) }
        check(
            "Email demo@example.com about dinner plus drinks saying see you at 7" to "demo@example.com | dinner plus drinks | see you at 7",
            "Email demo@example.com about the lease and a reply to Sam saying it's fine" to "demo@example.com | the lease and a reply to Sam | it's fine",
            "Email demo@example.com about rent and bills saying they are due" to "demo@example.com | rent and bills | they are due",
            "Email demo@example.com with the subject dinner and drinks and tell them I'll be late" to "demo@example.com | dinner and drinks | I'll be late",
            "Email Hana about dinner and drinks saying see you at 7" to "Hana | dinner and drinks | see you at 7",
            "Email demo@example.com about dinner and the text from Sam" to "demo@example.com | dinner and the text from Sam | -",
        )
    }

    @Test
    fun `words about a saying or a subject line cut nothing`() {
        listOf(
            "Email demo@example.com about what people are saying online", "Email Hana about what people are saying online",
            "Email demo@example.com about an error message that says disk full", "Email Hana about an error message that says disk full",
        ).forEach { assertNull(email(it), it) }
        check(
            "Email demo@example.com saying please reply with the subject line unchanged" to "demo@example.com | - | please reply with the subject line unchanged",
            "Email demo@example.com saying please email me with the subject line Invoice" to "demo@example.com | - | please email me with the subject line Invoice",
            "Email demo@example.com about what people are saying online and tell them I'm worried" to "demo@example.com | what people are saying online | I'm worried",
        )
    }

    @Test
    fun `him, her and them are nobody that an email can open for`() {
        listOf("Email him about the rent saying it's late", "Email them about the rent saying it's late", "Email her with the subject Friday saying I'll be late", "Email him saying I'll be late")
            .forEach { assertNull(email(it), it) }
    }

    @Test
    fun `only a clean address is the recipient`() {
        check(
            "Email demo@example.com I'm running late" to "demo@example.com | - | I'm running late",
            "Email demo@example.com we're on our way" to "demo@example.com | - | we're on our way",
            "Email demo@example.com hello there" to null,
            "Email demo@example.com and ask them to call me" to null,
            "Email demo@example.com and test@example.com about lunch" to null,
            "Email demo@example.com, test@example.com about lunch" to "demo@example.com, test@example.com | lunch | -",
        )
    }

    @Test
    fun `an email with its text needs no subject`() {
        assertTrue(opens("Email Hana saying hello"))
        val registry = IntentContractRegistry()
        assertNull(registry.nextMissingSlot("send_email", mapOf("contact" to "demo@example.com", "body" to "hello")))
        assertNull(router.pendingSlotFor("send_email", mapOf("contact" to "demo+test@example.com", "body" to "hello")))
        // Step by step, the subject is still asked for before the text.
        assertEquals("subject", registry.nextMissingSlot("send_email", mapOf("contact" to "demo@example.com"))?.name)
        assertEquals("contact", registry.nextMissingSlot("send_email", mapOf("body" to "hello"))?.name)
    }

    @Test
    fun `words this reader does not know keep their route`() {
        listOf("Email demo@example.com and ask them to call me", "Email demo@example.com and tell them about the party", "Email demo@example.com with the subject Friday and ask them to call me", "Email me the notes", "Email Sam the notes about lunch")
            .forEach { assertNull(AddressedEmail.read(it), it) }
    }

    @Test
    fun `a long text takes no long time`() {
        val words = List(3000) { "and tell them with the subject dot" }.joinToString(" ")
        val start = System.nanoTime()
        listOf("Email demo@example.com saying $words", "Email demo@example.com about $words", "email $words", "email demo dot $words", "Email demo@example.com${" ".repeat(20_000)}x").forEach(AddressedEmail::read)
        assertTrue(System.nanoTime() - start < 3_000_000_000)
    }
}
