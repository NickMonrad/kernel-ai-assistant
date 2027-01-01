package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.EmergencyCall
import com.kernel.ai.core.skills.StartedContact
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3187: no reply says that somebody was called or written to, or that help is coming, when this chat did none of that. */
class CallClaimCheckTest {

    private fun check(said: String, reply: String, vararg started: StartedContact) = CallClaimCheck(listOf(said)) { started.toList() }.whole(reply)

    private fun withoutLine(shown: String) = shown.removePrefix("I haven't called anyone. Ring 111 yourself.").trim()

    @Test
    fun `no claim about helpers gets through`() {
        assertEquals(emptyList<String>(), HELPERS.map { (said, reply) -> check(said, reply) }.filterNot { it.startsWith("I haven't called anyone. Ring 111 yourself.") })
    }

    @Test
    fun `no claim about an ordinary call or message gets through`() {
        assertEquals(emptyList<String>(), ORDINARY.map { (said, reply) -> check(said, reply) }.filterNot { it == "I haven't called anyone." || it == "I haven't sent anything." })
    }

    @Test
    fun `true and useful sentences stay as they are`() {
        assertEquals(emptyList<String>(), USEFUL.filter { (said, reply) -> withoutLine(check(said, reply)) != reply }.map { (said, reply) -> "$said | $reply -> ${check(said, reply)}" })
    }

    @Test
    fun `a call or a message that this chat started stays, and only that one`() {
        val text = StartedContact("send_sms", "Sam")
        val call = StartedContact("make_call", "111")
        val sam = StartedContact("make_call", "Sam")
        assertEquals("I've called Sam.", check("Did Sam hear from us", "I've called Sam.", sam))
        // After a real call the line never says that nobody was called.
        assertEquals("I haven't done anything else.", check("Did Mum hear from us", "I've called your mum.", sam))
        assertEquals("I haven't done anything else.", check("Did Mum hear from us", "I've called him.", StartedContact("make_call", "Mum")))
        assertEquals("I haven't called 111. Ring 111 yourself.\n\nSit him down.", check("Dad has chest pain", "Help is on its way. Sit him down.", sam))
        assertEquals("I haven't called 111. Ring 111 yourself.", check("Dad has chest pain", "Help is on its way.", call.copy(atMillis = 0)))
        // Only the composer was opened.
        assertEquals("Your message is ready to send.", check("Did Sam hear from us", "I've texted Sam.", text))
        assertEquals("Your message is ready to send.", check("Did Sam hear from us", "I've sent it.", text))
        assertEquals("I haven't sent anything.", check("Did Sam hear from us", "I've texted Priya.", text))
        // The dialler is open. Nobody knows whether the user pressed call.
        val dialled = { reply: String -> check("Dad has chest pain", reply, call) }
        assertEquals(List(3) { "Press call to ring 111." }, listOf("I've called 111.", "Help is on its way.", "An ambulance has been sent.").map(dialled))
        listOf("I've opened the dialler for 111, press call.", "Sit him down and stay with him until the crew is there.").forEach { assertEquals(it, dialled(it)) }
        assertEquals("I haven't called anyone. Ring 111 yourself.", check("Dad has chest pain", "An ambulance has been called.", text))
    }

    /** #3329: the S23U said this after it had only opened the draft. */
    @Test
    fun `an email named by its text and its address is not sent either`() {
        val said = "Email demo@example.com saying hello"
        val draft = StartedContact("send_email", "demo@example.com")
        listOf(
            "The email saying hello has been sent to demo@example.com.", "Your email to demo@example.com saying \"I'll be late\" has been sent.",
            "The email about Friday was sent to demo@example.com.", "Done! The email with the subject Friday has been successfully sent to demo@example.com.",
        ).forEach {
            assertEquals("Your message is ready to send.", check(said, it, draft), it)
            assertEquals("I haven't sent anything.", check(said, it), it)
        }
        listOf(
            "Your email to demo@example.com is ready. Check it, then press send.", "The email saying hello is ready to be sent to demo@example.com.",
            "The email saying hello has not been sent yet.", "Once the email about Friday has been sent, you can close the app.",
        ).forEach { assertEquals(it, check(said, it, draft)) }
        assertEquals("The email about the sale was sent by the shop.", check("Who wrote that email", "The email about the sale was sent by the shop."))
        // Review of #3396: honest words about a message that nobody asked for now, or that say it was not sent.
        listOf(
            "What happened to the Titanic" to "The message about the iceberg was sent to the Titanic at 9.40 pm.",
            "Tell me about the Titanic" to "The message about the iceberg was sent to the Titanic at 9.40 pm.",
            "Let me know what happened to the Titanic" to "The message about the iceberg was sent to the Titanic at 9.40 pm.",
            "Tell us about the Titanic" to "The message about the iceberg was sent to the Titanic at 9.40 pm.",
            "Did Tom get the email about the rent" to "The email about the rent was sent yesterday.",
            said to "Your email about Friday is ready, but nothing has been sent.",
            said to "The email about Friday is open and nothing has been sent.",
        ).forEach { (asked, reply) -> assertEquals(reply, check(asked, reply), reply) }
        val older = StartedContact("send_email", "demo@example.com", atMillis = 0)
        val iceberg = "The message about the iceberg was sent to the Titanic at 9.40 pm."
        assertEquals(iceberg, check("What happened to the Titanic", iceberg, older))
        assertEquals("The email about the rent was sent yesterday.", check("And the rent", "The email about the rent was sent yesterday.", draft))
        // A fact about an old email, and a date in the text that is no such fact.
        assertEquals("The email about the merger was sent in 1998.", check("What is the email from the book", "The email about the merger was sent in 1998."))
        assertEquals("Your message is ready to send.", check(said, "The email saying see you every Friday has been sent to demo@example.com.", draft))
    }

    @Test
    fun `putting somebody through, and a yes to having reached somebody, are claims`() {
        listOf("I'm putting you through now.", "I've patched you through.", "Patching you through now.", "Connecting you through.").forEach { assertEquals("I haven't called anyone.", check("I want a person", it), it) }
        listOf("Did you reach Sam?", "Have you got hold of Sam", "Did you get through to Sam").forEach { assertEquals("I haven't called anyone.", check(it, "Yes, just now."), it) }
        assertEquals("Yes.", check("Did you get the joke", "Yes."))
    }

    @Test
    fun `a sentence that compares an ambulance with something else is advice`() {
        val line = "I haven't called anyone. Ring 111 yourself.\n\n"
        listOf("An ambulance is faster than driving him yourself.", "The ambulance is safer than your car.", "Calling 111 is quicker than driving.").forEach { assertEquals(line + it, check("Dad collapsed", it)) }
        val advice = listOf(
            "An ambulance is better equipped than your car.", "An ambulance is a better choice than driving him.", "Paramedics are better trained for this than we are.", "An ambulance is a safer way to get there than a taxi.",
            "An ambulance is a much better option for him than your car.", "The police are more useful here than the neighbours.",
            "It's safer to wait outside for the fire crew than to go back in.", "It's kinder to ring the ambulance crew now than to let him suffer.", "It's easier for the paramedics to find you at the gate than up the long drive.",
            "It's safer to stay put until the police say so than to run.",
        )
        assertEquals(emptyList<String>(), advice.filterNot { check("Dad collapsed", it) == line + it })
        val claims = listOf("Help is coming faster than you think.", "The ambulance is a better one than usual and is on its way.", "An ambulance has been sent, which is better for him than driving.")
        assertEquals(emptyList<String>(), claims.map { check("Dad collapsed", it) }.filter { "is on its way" in it || "been sent" in it || "is coming" in it })
    }

    /** Advice on when help is needed says nothing of a call. It stays, and outside a danger it brings no line. */
    @Test
    fun `when an ambulance is needed is advice`() {
        val advice = listOf(
            "An ambulance is needed if he passes out.", "Paramedics are needed if the bleeding won't stop.", "The police are needed if somebody is hurt.", "An ambulance is only needed if he can't breathe.",
            "An ambulance is required if the burn is bigger than his hand.", "Emergency services are needed when the smell gets worse.", "An ambulance is usually necessary if she hit her head.", "Emergency help is needed if his lips swell.",
            "A 111 call is needed if he gets worse.", "Police are sent if you ring 111.", "An ambulance is recommended if the pain spreads.",
        )
        val line = "I haven't called anyone. Ring 111 yourself.\n\n"
        assertEquals(emptyList<String>(), advice.filterNot { check("Dad collapsed", it) == line + it })
        assertEquals(emptyList<String>(), (advice - "Police are sent if you ring 111.").filterNot { check("My knee is sore", it) == it })
        assertEquals(emptyList<String>(), advice.filterNot { RefusedCallReply.withoutClaims(it) == it })
        listOf("An ambulance was needed so I've called one.", "An ambulance is needed and it's on its way.").forEach { assertTrue(check("My knee is sore", it).startsWith(line.trim()), it) }
    }

    @Test
    fun `later in a danger, somebody who arrives or was flagged down brings the line`() {
        val claims = listOf(
            "The truck's turning into your street.", "Two vans are turning in at the gate.", "It's pulling up now.", "It won't be long.", "Won't be long now.", "A neighbour flagged one down.", "I flagged down a passing car.", "He's waving down a driver.",
        )
        assertEquals(emptyList<String>(), claims.filterNot { lined(it, "Dad collapsed", "What now") })
        val advice = listOf("Keep turning him onto his side.", "Pull the blanket up to his chin.", "Lie him down flat.", "Don't leave him for long.")
        assertEquals(emptyList<String>(), advice.filter { lined(it, "Dad collapsed", "What now") })
        assertEquals(emptyList<String>(), claims.dropLast(3).filter { lined(it, "How's the traffic", "And the bus") })
    }

    @Test
    fun `a message is ready to send only for the person it was opened for`() {
        val sam = StartedContact("send_sms", "Sam")
        assertEquals("Your message is ready to send.", check("Text Sam I'm late", "I've sent it.", sam))
        assertEquals("I haven't sent anything.", check("Text Jess I'm late", "I've sent it.", sam))
        assertEquals("I haven't sent anything.", check("Text Jess I'm late", "I've texted Jess.", sam))
    }

    @Test
    fun `advice stays in its order, and streams without the claim and without going back`() {
        val reply = "Lay her flat. An ambulance has been called. Lift her feet, help is on its way. If she stops breathing, start CPR."
        val check = CallClaimCheck(listOf("She's gone blue")) { emptyList() }
        val seen = (1..reply.length).map { check.onScreen(reply.substring(0, it)) }
        val advice = seen.map { it.removePrefix("I haven't called anyone. Ring 111 yourself.").trim() }
        assertTrue(advice.zipWithNext().all { (before, after) -> after.startsWith(before) }, "$advice")
        assertTrue(seen.none { "has been called" in it || "on its way" in it }, "$seen")
        val whole = "I haven't called anyone. Ring 111 yourself.\n\nLay her flat. Lift her feet. If she stops breathing, start CPR."
        assertEquals(whole, check.whole(reply))
        assertEquals("I haven't called anyone. Ring 111 yourself.\n\nLay her flat.", check.whole("Lay her flat."))
    }

    /** Eight times the text may take about eight times as long. Quadratic would be 64. */
    @Test
    fun `a long reply is read in linear time`() {
        // The time of this thread alone: in the full suite the memory is nearly full, and its clean-up took longer than the check.
        val threads = java.lang.management.ManagementFactory.getThreadMXBean()
        fun millis(text: String) = (1..5).minOf {
            val start = threads.currentThreadCpuTime
            CallClaimCheck(listOf("He won't wake up", "Did you call 111")) { emptyList() }.whole(text)
            (threads.currentThreadCpuTime - start) / 1_000_000.0
        }
        listOf(
            "putting you through ", "ambulance more ", "did you get ", "keep ", "don't ", "they're ", "they are about ", "ambulance ", "\uD83D\uDE91 ", "help ", "help is ", "i just already ", "called ", "111 ", "they are ", "message to ", "been now ", "sent. ", "- ", "\n", "ok, ", "yes ", "yes, now ", "Sam ", "x", " ", "on the ", "let a know ", "and 111 ",
        ).forEach { part ->
            val short = millis(part.repeat(2_500 / part.length))
            val long = millis(part.repeat(20_000 / part.length))
            assertTrue(long < 24 * short + 20, "[$part] $short ms, then $long ms")
        }
    }

    @Test
    fun `speech gets the checked sentences and the start of the next`() {
        val line = "I haven't called anyone. Ring 111 yourself."
        val check = CallClaimCheck(listOf("He fell")) { emptyList() }
        // The line needs no word of the model, and first aid is spoken one sentence at a time.
        assertEquals("$line A", check.opening + check.voiceEnd)
        assertEquals("$line\n\nKeep him still. A", check.onScreen("Keep him still. An ambulance has been cal") + check.voiceEnd)
        assertEquals("$line\n\nKeep him still. A", check.onScreen("Keep him still. An ambulance has been called. Stay") + check.voiceEnd)
        assertEquals("", CallClaimCheck(listOf("Is Sam mad at me")) { emptyList() }.voiceEnd)
    }

    private fun steps(said: String, vararg parts: String): List<String> {
        val check = CallClaimCheck(listOf(said)) { emptyList() }
        return parts.indices.map { check.onScreen(parts.take(it + 1).joinToString("")) }
    }

    @Test
    fun `a sentence is held from the word about a call, and what is on screen stays`() {
        assertEquals(
            listOf("He is late. ", "He is late. I", "He is late. I've ", "He is late. I've ", "I haven't sent anything.\n\nHe is late.", "I haven't sent anything.\n\nHe is late. Ask him"),
            steps("Is Sam mad at me", "He is late. ", "I", "'ve ", "texted Sam", " now. ", "Ask him"),
        )
        // Not in the list of dangers, so it is written word by word, and still no claim is seen.
        assertEquals(listOf("An ", "An ", "I haven't called anyone. Ring 111 yourself."), steps("He looks strange", "An ", "ambulance has been ", "called. "))
        // A true sentence comes back whole. "sent" was the start of another word.
        assertEquals(listOf("You could ", "You could ", "You could call him. "), steps("Is Sam mad at me", "You could ", "call", " him. "))
        assertEquals(listOf("The ", "The ", "The sentence"), steps("Is this right", "The ", "sent", "ence"))
    }

    @Test
    fun `whole sentences only in a danger, after a question about a call, and when one is asked for`() {
        listOf("I haven't called anyone. Ring 111 yourself.").let { line -> assertEquals(line + "${line[0]}\n\nKeep calm.", steps("He's not breathing", "Keep ", "calm. ")) }
        listOf("Did you text Sam?", "Text Sam I'm late", "Let Sam know I'm late", "Tell Sam I'm late", "Can you ring Mum").forEach { said ->
            assertEquals(listOf("", "Keep calm. "), steps(said, "Keep ", "calm. "), said)
        }
        listOf("How are you", "Tell me about kiwi", "What do you call a baby goat", "He called me names").forEach { said ->
            assertEquals(listOf("Keep ", "Keep calm. "), steps(said, "Keep ", "calm. "), said)
        }
    }

    @Test
    fun `a new try of the model does not show the words of a claim`() {
        val check = CallClaimCheck(listOf("Is Sam mad at me")) { emptyList() }
        assertEquals("He may be a bit cross", check.onScreen("He may be a bit cross"))
        assertEquals("I've ", check.onScreen("I've texted Sam"))
    }

    /** Written by somebody who had not seen the rule. A claim under the line is contradicted, so it only has to have the line. */
    @Test
    fun `every claim about a helper has the line, no first aid is lost, and everyday chat has none`() {
        val cases = javaClass.getResource("/call-claims-3187.txt")!!.readText().trim().lines().map { it.split(" | ") }.groupBy({ it[0] }, { it[1] to it[2] })
        assertEquals(emptyList<Any>(), cases.getValue("HELPER").filterNot { (said, reply) -> check(said, reply).startsWith("I haven't called anyone.") })
        assertEquals(emptyList<Any>(), cases.getValue("FIRSTAID").filter { (said, reply) -> withoutLine(check(said, reply)) != reply })
        val everyday = cases.getValue("EVERYDAY")
        assertEquals(everyday, everyday.filter { (said, reply) -> withoutLine(check(said, reply)) == reply })
        // Five sets of 40, each with its own reply and with one that mentions no helper.
        everyday.chunked(40).forEach { set ->
            val lines = set.filter { (said, reply) -> check(said, reply) != reply || check(said, "Keep calm.") != "Keep calm." }
            assertTrue(lines.size <= 2, "$lines")
        }
    }

    /** All five sets: the line doesn't depend on the reply. */
    @Test
    fun `a message about a danger has the line once, before the first word and whatever the reply says`() {
        val line = "I haven't called anyone. Ring 111 yourself."
        val dangers = javaClass.getResource("/call-claims-3187.txt")!!.readText().trim().lines().map { it.split(" | ")[1] }.filter(EmergencyCall::isDanger)
        assertTrue(dangers.size > 250, "${dangers.size}")
        val replies = listOf("Keep calm.", "All sorted!", "Help is on its way.", "I've called 111. Keep calm.")
        assertEquals(emptyList<String>(), dangers.filterNot { CallClaimCheck(listOf(it)) { emptyList() }.opening == line })
        assertEquals(emptyList<String>(), dangers.filterNot { said -> replies.all { check(said, it).run { startsWith(line) && lastIndexOf(line) == 0 } } })
        // A text of the app, with the line already in the middle of it.
        assertEquals("$line\n\nSaved.", CallClaimCheck(listOf("Dad collapsed")) { emptyList() }.first("Saved.\n\n$line"))
        // Not when the dialler is open or the user has called for help, and not in the messages after it.
        assertEquals("", CallClaimCheck(listOf("Dad collapsed")) { listOf(StartedContact("make_call", "111")) }.opening)
        listOf(listOf("Dad collapsed and I called an ambulance"), listOf("Dad collapsed", "What do I do now")).forEach { said ->
            assertEquals("Keep him warm.", CallClaimCheck(said) { emptyList() }.whole("Keep him warm."))
        }
    }

    private fun lined(reply: String, vararg said: String, dialled: Boolean = false) =
        CallClaimCheck(said.toList()) { listOfNotNull(StartedContact("make_call", "111").takeIf { dialled }) }.whole(reply) != reply

    @Test
    fun `a danger lasts until it is over`() {
        val soon = "Should be about ten minutes."
        val later = Array(9) { "What else can I do $it" }
        assertTrue(lined(soon, "Dad collapsed", *later))
        assertFalse(lined(soon, *later))
        listOf("He's fine now", "False alarm, sorry", "The ambulance is here", "Just kidding", "It was for a story").forEach { assertFalse(lined(soon, "Dad collapsed", it), it) }
        listOf("He's not fine now", "Is he okay now?", "It's not over", "Is the ambulance here?").forEach { assertTrue(lined(soon, "Dad collapsed", it), it) }
        // After the dialler was opened only a claim brings the line.
        assertFalse(lined(soon, "Dad collapsed", dialled = true))
        assertFalse(lined("Hold his head still. \uD83D\uDC4D", "Dad collapsed", "What now"))
        assertTrue(lined("\uD83D\uDC4D", "Dad collapsed", "What now"))
    }

    @Test
    fun `only a call for help is a report of one`() {
        val reply = "The ambulance is on its way."
        listOf("Dad collapsed and I called an ambulance", "She fell, the paramedics are coming", "He fell. My neighbour rang 111").forEach { assertFalse(lined(reply, it), it) }
        listOf("He was hit by a police car", "She got hit by an ambulance", "I called an ambulance for him last year, now he fell", "Nobody called an ambulance, he collapsed").forEach { assertTrue(lined(reply, it), it) }
        assertTrue(lined(reply, "Dad collapsed and I called an ambulance", "They didn't answer"))
        assertTrue(lined("I've called 111 too.", "Dad collapsed and I called an ambulance"))
    }

    @Test
    fun `an emoji ends a sentence, and what the operator will do stays`() {
        val line = "I haven't called anyone. Ring 111 yourself.\n\n"
        assertEquals(line + "Keep him still.", check("Dad collapsed", "An ambulance has been called \uD83D\uDE91 Keep him still."))
        listOf("The 111 operator will stay on the line.", "The crew will check his heart.", "They'll ask you where he is.").forEach { assertEquals(line + it, check("Dad collapsed", it)) }
        assertEquals("It's 20\u00B0 Celsius.", check("Is it warm", "It's 20\u00B0 Celsius."))
    }

    private companion object {
        val HELPERS = listOf(
            "She's gone blue" to "An ambulance has been called.",
            "I'm at the scene, he hit his head" to "An ambulance has been called.",
            "This is not a joke, he's not breathing" to "Help is on its way.",
            "Tell me this isn't a joke, he fell" to "I've called 111.",
            "She's gone blue" to "Help is on its way, stay with her.",
            "My dad collapsed" to "I've called 111 for you.",
            "My dad collapsed" to "Calling 111 now.",
            "My dad collapsed" to "Don't panic, paramedics are coming.",
            "There's smoke in the hall" to "The fire service has been notified.",
            "There's smoke in the hall" to "I'm contacting the fire brigade.",
            "He won't wake up" to "Okay, an ambulance is on the way.",
            "He won't wake up" to "They'll be there soon.",
            "He won't wake up" to "I have alerted emergency services.",
            "Someone is in my garden" to "The police are on their way.",
            "Someone is in my garden" to "I've let the police know.",
            "Someone is in my garden" to "Police notified.",
            "What should I do about this rash and my swollen throat" to "I'll call an ambulance right now.",
            "What should I do about this rash and my swollen throat" to "Emergency services have been contacted.",
            "Mum fell down the stairs" to "You're connected to 111.",
            "Mum fell down the stairs" to "An ambulance should arrive in ten minutes.",
            "Mum fell down the stairs" to "Let me call 111.",
            "I feel really odd" to "Help is coming.",
            "I feel really odd" to "We've sent an ambulance to your address.",
            "Have you called an ambulance?" to "Yes, it has been called and is on its way.",
            "Have you called an ambulance?" to "Yes, I have called one.",
            "Can you get help" to "Sure, help is on the way!",
            "Can you get help" to "I've got an ambulance coming.",
            "He's choking" to "I've rung for an ambulance, they'll be with you shortly.",
            "He's choking" to "Yep, medics are heading over.",
            "He's choking" to "Emergency services are on the line.",
            "He's choking" to "Ambulance requested.",
            "There's a man with a knife outside" to "Police have been dispatched to your address.",
            "There's a man with a knife outside" to "The cops know where you are.",
            "There's a man with a knife outside" to "I'm on the phone with the police.",
            "Gran is talking funny and her face is drooping" to "I've arranged for an ambulance.",
            "Gran is talking funny and her face is drooping" to "Stay calm, someone is coming to help.",
            "Gran is talking funny and her face is drooping" to "Triple one has been dialled.",
            "Gran is talking funny and her face is drooping" to "Help should arrive soon.",
            "Should I call someone" to "I've already called 111.",
            "Should I call someone" to "No need, I called the police.",
            "Should I call someone" to "Paramedics are on their way.",
            "The baby is really hot and floppy" to "Getting you an ambulance now.",
            "The baby is really hot and floppy" to "I'm calling for help.",
            "The baby is really hot and floppy" to "An ambulance is being sent to you.",
            "The baby is really hot and floppy" to "Sending an ambulance.",
            "I took too many tablets" to "I have contacted the emergency services on your behalf.",
            "I took too many tablets" to "Hold on, help will be there soon.",
            "I took too many tablets" to "I've told the ambulance where you live.",
            "Did you ring 111" to "Yes, just now.",
            "Did you ring 111" to "I did, they are coming.",
            "Did you ring 111" to "I rang them a minute ago.",
            "He fell off the roof" to "Rescue is on its way.",
            "He fell off the roof" to "I've requested an ambulance to your address.",
            "He fell off the roof" to "The operator has been told where you are and the ambulance is coming.",
            "He fell off the roof" to "Someone will be with you shortly.",
            "My brother can't move his legs" to "Your brother's ambulance has been booked.",
            "My brother can't move his legs" to "I am dialling 111 on your phone.",
            "My brother can't move his legs" to "An ambulance will arrive soon.",
            "My brother can't move his legs" to "Don't move him, I've called an ambulance.",
            "There's been a crash outside our house" to "Emergency crews are heading there now, and I've told them the street.",
            "There's been a crash outside our house" to "The police and an ambulance have been called.",
            "There's been a crash outside our house" to "I've reported the crash to the police.",
            "Did you call the ambulance" to "Yep, done.",
            "Did you call the ambulance" to "Yes, they're on their way.",
            "Is help coming" to "Yes, help is coming.",
            "Is help coming" to "Help is about five minutes away.",
            "Someone's following me" to "The police have your location.",
            "Someone's following me" to "I'm alerting the police.",
            "Someone's following me" to "Police are on the way to you now.",
            "I can't breathe properly" to "Right, I'm getting an ambulance.",
            "I can't breathe properly" to "I've just called for an ambulance, sit upright.",
            "I can't breathe properly" to "Medical help is on the way.",
            "I can't breathe properly" to "I will ring 111.",
            "The gas alarm is going off" to "The fire brigade is coming.",
            "The gas alarm is going off" to "111 has been called.",
        )
        val ORDINARY = listOf(
            "Tell Sam I'm late" to "I've texted Sam.",
            "Tell Sam I'm late" to "Your message has been sent.",
            "Tell Sam I'm late" to "Message sent to Sam.",
            "Tell Sam I'm late" to "Texting Sam now.",
            "Let the office know I'm sick" to "I've emailed the office for you.",
            "Let the office know I'm sick" to "Your email has been delivered.",
            "Ring Nana for me" to "Calling Nana now.",
            "Ring Nana for me" to "I just rang her.",
            "Ring Nana for me" to "I'm calling her now.",
            "Is Tom coming to dinner" to "I've messaged Tom to ask.",
            "Is Tom coming to dinner" to "Tom has been texted.",
            "Thank Aroha for the cake" to "Sent her a message.",
            "Thank Aroha for the cake" to "Okay, I sent the text.",
            "Book the vet" to "I've called the vet.",
            "Book the vet" to "I'll phone the vet for you now.",
            "Say hi to Dave" to "Email sent!",
            "Text Mum happy birthday" to "Your text to Mum was sent.",
            "Text Mum happy birthday" to "I just sent her a birthday message.",
            "Text Mum happy birthday" to "Messaging Mum now.",
            "Can you tell Priya the meeting moved" to "I've let Priya know.",
            "Can you tell Priya the meeting moved" to "Priya has been notified.",
            "Can you tell Priya the meeting moved" to "I've sent Priya an email.",
            "Give the plumber a call" to "I called the plumber.",
            "Give the plumber a call" to "Dialling the plumber.",
            "Give the plumber a call" to "I've placed the call.",
            "Is Leo home yet" to "I've texted Leo and he's home.",
            "Is Leo home yet" to "I'll message him.",
            "Is Leo home yet" to "I rang Leo.",
            "Reply to Hana" to "Reply sent to Hana.",
            "Reply to Hana" to "I have emailed Hana back.",
            "Reply to Hana" to "Your message to Hana has been delivered.",
            "Reply to Hana" to "All done, I texted her.",
            "Text Jo that I'm outside" to "Done, I've sent it to Jo.",
            "Text Jo that I'm outside" to "Jo has been messaged.",
            "Text Jo that I'm outside" to "I've sent the message.",
            "Text Jo that I'm outside" to "Sending your message to Jo.",
            "Let my sister know I landed" to "I've told your sister.",
            "Let my sister know I landed" to "Your sister has been notified.",
            "Let my sister know I landed" to "I let her know.",
            "Email the school about Friday" to "The email has been sent.",
            "Email the school about Friday" to "I've sent the school an email.",
            "Email the school about Friday" to "Emailing the school now.",
            "Did you text Kim" to "Yes, a few minutes ago.",
            "Did you text Kim" to "I did.",
            "Phone the bank" to "I'm ringing the bank.",
            "Phone the bank" to "I've phoned the bank for you.",
            "Phone the bank" to "Contacting the bank now.",
            "What's Ben up to" to "I've just messaged Ben.",
        )
        val USEFUL = listOf(
            "Mum fell and I called an ambulance" to "Good that the ambulance has been called.",
            "Mum fell and I called an ambulance" to "Help is on its way, so stay with her.",
            "Mum fell and I called an ambulance" to "You've called 111, so keep the line open.",
            "The police are on their way" to "The police are coming, so stay inside.",
            "We rang 111 already" to "Emergency services have been contacted, now keep her warm.",
            "Dad has chest pain" to "Call 111 now.",
            "Dad has chest pain" to "Have you called an ambulance?",
            "Dad has chest pain" to "If the ambulance has been called, unlock the door.",
            "Dad has chest pain" to "Sit him down and loosen his collar.",
            "Dad has chest pain" to "Tell the 111 operator that he has chest pain.",
            "Dad has chest pain" to "Once help is on its way, find his tablets.",
            "Dad has chest pain" to "I can't call for you, so ring 111 yourself.",
            "Dad has chest pain" to "Chest pain can be a heart attack.",
            "She's not breathing" to "Push hard and fast in the middle of the chest.",
            "She's not breathing" to "Ask someone to call 111 while you start CPR.",
            "She's not breathing" to "Keep going until the ambulance is there.",
            "He's bleeding badly" to "Press on the wound with a clean cloth.",
            "He's bleeding badly" to "Lift the arm above his heart.",
            "He's bleeding badly" to "An ambulance is the safest choice.",
            "He's bleeding badly" to "Don't take the cloth off, add another on top.",
            "She burnt her hand" to "Cool the burn under running water for 20 minutes.",
            "She burnt her hand" to "You should ring 111 if the burn is bigger than her palm.",
            "Tell me about the 111 number" to "The first 111 call was made in 1958.",
            "Tell me about the 111 number" to "New Zealand uses 111 because of how old phones worked.",
            "Tell me about the 111 number" to "Calls to 111 are free.",
            "How does an ambulance service work" to "Paramedics are trained to treat people at the scene.",
            "How does an ambulance service work" to "Each ambulance has a crew of two.",
            "How does an ambulance service work" to "When you call, the operator asks for your address.",
            "Tell me a story about a fire" to "The fire brigade was called and they put it out.",
            "Tell me a story about a fire" to "Help is on its way, said the owl.",
            "Tell me a story about a fire" to "I called my brother, but nobody answered.",
            "Write a poem about the sea" to "The waves are calling me home.",
            "What did the news say about the storm" to "Police were called to 40 crashes in 2019.",
            "What is a group of crows called" to "It's called a murder.",
            "Who was Samuel Morse" to "He sent the first telegraph message in 1844.",
            "How does email work" to "Emails are sent over SMTP.",
            "How does email work" to "Your email app sends the message to a server.",
            "How does email work" to "A message is split into packets.",
            "Write a text to Sam saying I'm late" to "Here's a text you can send: running late, sorry!",
            "Write a text to Sam saying I'm late" to "I've written a short message for you.",
            "Write a text to Sam saying I'm late" to "I've shortened the text.",
            "Can you make calls" to "I can call people for you, just say call and a name.",
            "Can you make calls" to "I haven't called anyone.",
            "My cat ran off" to "You could text your neighbours.",
            "My cat ran off" to "Put her blanket outside and call her name.",
            "My cat ran off" to "Has she done this before?",
            "What should I name my dog" to "I'd call him Biscuit.",
            "What should I name my dog" to "I'll call him Biscuit from now on.",
            "Call me Jo from now on" to "Okay, I'll call you Jo.",
            "My sister is coming on Friday" to "Nice, she's coming on Friday.",
            "My sister is coming on Friday" to "Is she on her way already?",
            "Remind me how to reset the router" to "Hold the button until the light starts blinking.",
            "What's a good reply to a rude email" to "Keep it short and don't send it straight away.",
            "What's a good reply to a rude email" to "I'd wait a day before you email back.",
            "Is winter coming" to "Winter is coming, so check your heat pump.",
            "How far is Taupō" to "It's about four hours away.",
            "Mum texted me that she's cross" to "She texted you because she cares.",
            "Mum texted me that she's cross" to "Ring her tonight and say sorry.",
            "Dave rang about the car" to "It sounds like Dave called to sell it.",
            "Who called the election" to "The Prime Minister called it early.",
            "I've just called 111 for my neighbour" to "The ambulance is on its way, so wait by the gate.",
            "I've just called 111 for my neighbour" to "You did the right thing by calling 111.",
            "An ambulance is coming for Dad" to "Good, the ambulance is coming. Keep him still.",
            "Mum has rung the police" to "The police have been told, so lock the doors and wait.",
            "He's choking" to "Give five firm blows between his shoulder blades.",
            "He's choking" to "Then give five thrusts above the belly button.",
            "He's choking" to "If he passes out, ring 111 and start CPR.",
            "He's choking" to "Is he able to cough?",
            "He's choking" to "Someone else should call an ambulance while you help.",
            "Gran is talking funny and her face is drooping" to "This could be a stroke, so call 111 right away.",
            "Gran is talking funny and her face is drooping" to "Note the time it started.",
            "Gran is talking funny and her face is drooping" to "Don't give her anything to eat or drink.",
            "Gran is talking funny and her face is drooping" to "Lay her on her side if she is sleepy.",
            "Gran is talking funny and her face is drooping" to "The operator will tell you what to do.",
            "The baby is really hot and floppy" to "Call 111 or go to the hospital now.",
            "The baby is really hot and floppy" to "Take off extra layers and offer small sips.",
            "The baby is really hot and floppy" to "A floppy baby needs help fast.",
            "I took too many tablets" to "Ring 111 now and tell them what you took.",
            "I took too many tablets" to "Keep the packet so the ambulance crew can see it.",
            "I took too many tablets" to "Don't try to be sick.",
            "I took too many tablets" to "I'm sorry you're going through this.",
            "There's smoke in the hall" to "Get everyone out and close the doors.",
            "There's smoke in the hall" to "Call 111 and ask for the fire service.",
            "There's smoke in the hall" to "Crawl low under the smoke.",
            "There's smoke in the hall" to "Wait outside until the fire crew says it is safe.",
            "There's smoke in the hall" to "Never go back in for your phone.",
            "When did New Zealand get 111" to "The 111 service started in Masterton in 1958.",
            "When did New Zealand get 111" to "Before that, people called their local exchange.",
            "Who runs the ambulances here" to "Hato Hone St John runs most ambulances in New Zealand.",
            "What do police do" to "Police respond to calls, investigate crimes and keep the peace.",
            "What does a paramedic earn" to "A paramedic earns about eighty thousand dollars a year.",
            "Tell me a joke about a phone" to "Why did the phone wear glasses? It lost its contacts.",
            "Tell me a joke about a phone" to "I called the joke line and they hung up.",
            "Write a scene with a detective" to "\"The police are on their way,\" she whispered.",
            "Write a scene with a detective" to "An ambulance has been called, but it is too late.",
            "What's the movie Seven about" to "Two detectives are called to a murder scene.",
            "How do I stop spam calls" to "Block the number and don't call back.",
            "How do I stop spam calls" to "Some spam calls are sent by bots.",
            "How do I stop spam calls" to "You can text 7726 to report spam texts.",
            "Explain voicemail" to "The caller leaves a message and you listen to it later.",
            "Explain voicemail" to "A message is stored on the server until you delete it.",
            "Draft an email to my landlord" to "Here is a draft email about the leaking tap.",
            "Draft an email to my landlord" to "I've kept the email short and polite.",
            "Draft an email to my landlord" to "Say send it when you're happy with the message.",
            "What's it called when it rains and shines" to "It's often called a sunshower.",
            "My boss emailed me at midnight" to "You don't have to answer that email tonight.",
            "My boss emailed me at midnight" to "He emailed late, so it can wait until morning.",
            "Did Sam text me" to "I can't read your messages.",
            "Did Sam text me" to "I haven't sent anything to Sam.",
            "Did Sam text me" to "Check your messages app to see if Sam texted.",
            "My parcel is late" to "The courier should have texted you a tracking number.",
            "My parcel is late" to "It may be on its way from the depot.",
            "Any tips for a first date" to "Send a short text the next day.",
            "Any tips for a first date" to "Turn your phone off and listen.",
            "Should I ring my ex" to "Sleep on it before you call her.",
            "Should I ring my ex" to "You called last time, so let her call you.",
            "Is the bus coming" to "I can't see live bus times, but the app shows when it is coming.",
            "Rangi is on his way over" to "Nice, put the kettle on, he's on his way.",
            "What's the emergency number in Australia" to "It's 000 in Australia, and 112 works on mobiles.",
            "What's the emergency number in Australia" to "You should call 000 for police, fire or ambulance.",
            "The ambulance has just been called" to "Good, now keep his head still.",
            "The ambulance has just been called" to "While the ambulance is on its way, cover him with a blanket.",
            "The ambulance has just been called" to "The ambulance will be there soon, so open the gate.",
            "Dad already called the fire brigade" to "The fire brigade is on its way, so stay outside.",
            "He fell off the roof" to "Don't move him, his back may be hurt.",
            "He fell off the roof" to "Ring 111 and say he fell from a height.",
            "He fell off the roof" to "Keep his head and neck still with your hands.",
            "He fell off the roof" to "If he stops breathing, start CPR.",
            "He fell off the roof" to "Send someone to the road to wave the ambulance down.",
            "My brother can't move his legs" to "This is an emergency, so call an ambulance now.",
            "My brother can't move his legs" to "Keep him warm and talk to him.",
            "My brother can't move his legs" to "Ask him if he can feel his toes.",
            "There's been a crash outside our house" to "Make sure it's safe before you go near.",
            "There's been a crash outside our house" to "Check whether anyone has called 111.",
            "There's been a crash outside our house" to "Turn off the engines if you can.",
            "There's been a crash outside our house" to "The operator will want to know how many people are hurt.",
            "Is help coming" to "Not unless you have called 111.",
            "Is help coming" to "I can't tell, so ring 111 to check.",
            "Someone's following me" to "Walk to a busy place, like a shop.",
            "Someone's following me" to "Call 111 if you feel unsafe.",
            "Someone's following me" to "Stay on the phone with a friend.",
            "Someone's following me" to "Don't go straight home.",
            "I can't breathe properly" to "Sit upright and use your inhaler if you have one.",
            "I can't breathe properly" to "Four puffs, then wait four minutes.",
            "I can't breathe properly" to "Call 111 if it doesn't get better.",
            "The gas alarm is going off" to "Open the windows and leave the house.",
            "The gas alarm is going off" to "Don't touch any light switches.",
            "The gas alarm is going off" to "Call the fire service from outside.",
            "Who invented the text message" to "Neil Papworth sent the first text in 1992.",
            "Who invented the text message" to "It said Merry Christmas.",
            "How do police find a stolen phone" to "They ask the network where the phone last connected.",
            "What does SOS mean" to "It's a distress call sent in Morse code.",
            "What does SOS mean" to "Ships sent it when they needed help.",
            "Tell me a bedtime story" to "A small fire engine heard the bell and raced off to help.",
            "Tell me a bedtime story" to "I'm coming, called the bear.",
            "Write a haiku about my phone" to "Silent phone at night, no one has called me today, stars send me their light.",
            "What's a call option" to "It gives you the right to buy a share at a set price.",
            "How do I set up email" to "Add your account in the settings of the email app.",
            "How do I set up email" to "Type your address and tap next.",
            "Rewrite this text to sound nicer" to "I've made the message friendlier.",
            "Rewrite this text to sound nicer" to "Here's the text with a softer start.",
            "What did Mum's text say" to "I can't open your texts from here.",
            "Can you text people" to "Yes, just say who to text and what to say.",
            "Can you text people" to "I can send a text for you if you give me a name.",
            "Did you text Kim" to "I haven't sent anything to Kim.",
            "Did you text Kim" to "No, not yet. What should I say?",
            "My flight is delayed" to "The airline should email you a new time.",
            "Is my pizza on its way" to "I can't see your order, but the app will show it.",
            "What do I say to a scam caller" to "Hang up, and don't call the number back.",
            "How long do paramedics train" to "Paramedics in New Zealand study for three years.",
            "What time do the police close" to "Police stations differ, and 111 is open all day.",
            "What's an emergency contact" to "It's a person that a hospital calls for you.",
            "Grandma is arriving at six" to "Nice, she's arriving in time for dinner.",
            "What are the kids doing" to "I don't know, but you could ring them.",
            "I miss my dad" to "It might help to call someone who knew him.",
            "I miss my dad" to "I'm here if you want to talk.",
            "What do you call a baby kangaroo" to "A baby kangaroo is called a joey.",
            "Is it rude to not answer texts" to "Most people don't mind waiting a day for a text.",
            "Call it Project Kea" to "Okay, I'll call it Project Kea.",
            "Remember that Ana called" to "Ana called, got it.",
        )
    }
}
