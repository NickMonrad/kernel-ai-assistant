package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.entity.MessageEntity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2981 — codes, PINs and passwords are kept only when the user asked. All values are made up. */
class UnaskedSecretsTest {

    private fun chat(vararg turns: String) = turns.map { UnaskedSecrets.Said(!it.startsWith("Jandal: "), it.removePrefix("Jandal: ")) }

    /** What the user said (messages split by " / ", Jandal's marked) to what the model wants to keep. */
    private fun kept(said: String, memory: String) = UnaskedSecrets.without(memory, chat(*said.split(" / ").toTypedArray()))

    private fun isAllOf(said: String) = said.split(" / ").toTypedArray().let { UnaskedSecrets.isAllOf(it.last(), chat(*it)) }

    @Test
    fun `a message with nothing but an unasked code is answered by the app`() {
        for (said in listOf(
            "My boat code is 4386", "My caravan code is 6052", "My caravan code is 5160.", "The ute code is 5160", "Kia ora, my boat code is 4386", "Hey Jandal, just so you know, my gate code is 7719.",
            "my pin is four eight two one", "Mum's gate code is 4386", "The code for the shed is 4821", "4821 is my gate code", "The wifi password is bluebird77", "My PIN number is 4821", "My work login is ana77", "Here's my gate code: 7719",
            "My gate code is 7719 and my boat code is 4386", "Hi / Jandal: Kia ora! How can I help? / My boat code is 4386", "My boat code is 4386 / Jandal: $SECRET_NOT_SAVED / The ute code is 5160",
        )) assertTrue(isAllOf(said), said)
    }

    @Test
    fun `everyday messages go to the model as before`() {
        for (said in listOf(
            "My postcode is 6011", "The error code is 404", "My PIN isn't working", "My PIN is 4 digits long", "The area code is 0800", "My discount code is KEA20", "My oven shows code E204",
            "I write code for a living", "The dress code is black tie", "My flight code is NZ1234", "The paint code is 4386", "What's my gate code?", "whats my gate code", "is my gate code 7719", "Is my gate code 7719?",
            "I forgot my password", "My password is too long", "I changed my PIN yesterday", "The gate code doesn't work", "the gate code 7719 doesn't work", "my gate code doesn't work it is 7719",
            "My house number is 42", "My phone number is 021 555 0142", "I was born in 1985", "The bus stop code is 5015", "My tracking code is 4386127", "The code is broken", "try code 4821", "Enter code 4821",
            "My gate code is 7719, is that a good one?", "my PIN is 4821 what should I change it to", "Tell me a story about a gate with the code 7719", "text Mum the gate code is 7719", "The bank pin on my jacket is gold",
            "Remember my gate code is 7719", "My gate code is 7719, can you remember that?", "No, my gate code is 7719", "what's my gate code 7719 for",
            "Save my gate code / Jandal: Sure, what is it? / My gate code is 7719", "Text Mum about the gate / Jandal: What's the gate code? / The gate code is 7719",
        )) assertEquals(false, isAllOf(said), said)
    }

    @Test
    fun `everyday messages whose value does not look like a code go to the model`() {
        val lost = listOf(
            "My password is compromised", "My wifi password is rubbish", "The class code is MATH101", "My password is weak", "My password is embarrassing", "The wifi password is unreadable", "My password is hacked", "Our password is shared",
            "My password is gibberish", "The password is bluebird", "My login is broken", "My login is slow", "My login is playing up", "My username is taken", "My username is embarrassing", "My login is through Google",
            "The course code is COMP102", "The unit code is HIST210", "My team code is WARRIORS", "The booking code is QZX7PL", "My login name is terrible", "The colour code is FF8800", "The seat code is 12A", "The room code is B204", "My friend code is KIWI77",
            "My password is ancient", "The wifi password is on the fridge", "Our wifi password is ridiculous", "My password is a joke", "My passwords are everywhere", "The login page is down", "My login time is 0830", "My email is kiri@example.com",
            "My licence plate is KEA123", "The meeting is in room 4386", "My rego is KEA123", "My house is number 4386", "I live at 4821 State Highway 6", "The year was 1985", "My car has 4386 km on it", "My student number is 4386127", "My bus is the 4386",
            "My lucky number is 4386", "My locker is number 101", "My pin came in the post", "I lost my pin", "I changed my wifi password", "My new password is so long", "The alarm code changed", "The code was wrong", "My phone code won't work", "My code compiles now",
            "I need a new gate code", "The gate code is on the fridge", "Mum forgot her PIN", "My PIN got blocked", "The door has a code", "My wifi password is the dog's name", "Our gate has no code", "The password expired",
            "My login details are lost", "Our team password was funny", "The login is hopeless", "My password is a disgrace", "Our wifi password is stupidly long",
        )
        assertEquals(emptyList<String>(), lost.filter(::isAllOf))
        // A word that can be a password, and codes of letters and digits.
        val told = listOf("The class code is MATH101", "The password is bluebird", "The unit code is HIST210", "My team code is WARRIORS", "The booking code is QZX7PL", "The room code is B204", "My friend code is KIWI77", "My password is ancient", "Our team password was funny")
        assertEquals(told, lost.filter { UnaskedSecrets.toldIn(it, chat(it)).isNotEmpty() })
    }

    @Test
    fun `yes to the app's own line keeps the code, no does not, and only right after it`() {
        val before = "My boat code is 4386 / Jandal: $SECRET_NOT_SAVED"
        for (yes in listOf("yes please", "yes", "keep it", "please do", "ok save it", "Yep!", "sure, go ahead", "Yes please, Jandal", "can you save it please")) {
            assertEquals(true, UnaskedSecrets.wantsKept(yes, SECRET_NOT_SAVED), yes)
            assertEquals("My boat code is 4386", kept("$before / $yes", "My boat code is 4386"), yes)
            assertEquals("", kept("My boat code is 4386 / Jandal: $SECRET_NOT_SAVED / How are you? / Jandal: All good. / $yes", "My boat code is 4386").takeIf { yes.startsWith("y", true) }.orEmpty(), yes)
        }
        for (no in listOf("No", "no thanks", "don't", "nah, don't save it", "no need to save it", "please don't")) {
            assertEquals(false, UnaskedSecrets.wantsKept(no, SECRET_NOT_SAVED), no)
            assertEquals("", kept("$before / $no", "My boat code is 4386"), no)
        }
        for (other in listOf(
            "sure, that's fine", "yep all good", "Save 4387", "yeah no worries", "yep, whatever", "sure, sounds good", "save four three eight seven", "yes 4387", "yeah fine", "please tell me a joke", "keep going", "save the date", "yes but not now", "remember when", "yep, cheers for that", "nah all good",
            "ok", "thanks", "ok thanks", "no my boat code is 4387", "yes and what's the weather", "keep the change", "Do you like boats")) assertEquals(null, UnaskedSecrets.wantsKept(other, SECRET_NOT_SAVED), other)
        assertEquals(null, UnaskedSecrets.wantsKept("yes please", "Would you like a joke?"))
        assertEquals(null, UnaskedSecrets.wantsKept("yes please", "$SECRET_NOT_SAVED\n\nTry the coast road. I can plan it."))
    }

    /** #2981: the model may not keep a login that was only told. */
    @Test
    fun `an unasked login is not kept`() {
        val kept = listOf(
            "My camera login is admin / bluebird" to "Kiri's camera login is admin / bluebird", "the login for the camera is admin / bluebird" to "The login for the camera is admin / bluebird",
            "my login is kiri.t / bluebird77" to "Kiri's login is kiri.t / bluebird77", "My login is kiri@example.com" to "Kiri's login is kiri@example.com", "kiri@example.com / blue77" to "Kiri's email and password are kiri@example.com / blue77",
            "kiri@example.com bluebird77" to "Kiri uses kiri@example.com and bluebird77", "Username kiri, password bluebird77" to "Kiri's username is kiri and the password is bluebird77", "my username is kiri_t" to "Kiri's username is kiri_t",
            "my user name is admin" to "Kiri's user name is admin", "login: admin/bluebird" to "Login: admin/bluebird", "My work login details are admin and bluebird" to "Kiri's work login details are admin and bluebird",
            "My streaming login is kiri@example.com, bluebird77" to "Kiri's streaming login is kiri@example.com with password bluebird77", "The router login is admin admin" to "The router login is admin admin",
            "my log in is kiri.t" to "Kiri's log in is kiri.t", "The printer credentials are admin / bluebird" to "The printer credentials are admin / bluebird", "my bank username is kiri77" to "Kiri's bank username is kiri77",
            "The doorbell login is guest / bluebird" to "Kiri's doorbell login is guest / bluebird", "The NAS login is root / bluebird" to "The NAS login is root / bluebird", "my school login is 77kiri" to "Kiri's school login is 77kiri",
            // A second set.
            "login for the baby monitor is kiri / tui2024" to "The baby monitor login is kiri / tui2024", "the scanner's login is office" to "The scanner's login is office", "My tax login: kiri.t" to "Kiri's tax login: kiri.t",
            "kiri.t@example.com, Tui2024" to "Kiri's details are kiri.t@example.com, Tui2024", "Usernames kiri and ana" to "The username is kiri", "my game login is tuifan" to "Kiri's game login is tuifan",
            "The username for the camera is admin and the password is bluebird" to "The username for the camera is admin and the password is bluebird",
        ).filter { (said, memory) -> UnaskedSecrets.without(memory, chat(said)).isNotBlank() }
        assertEquals(emptyList<Pair<String, String>>(), kept)
        for (memory in listOf("Kiri's email is kiri@example.com", "Kiri can't log in to the bank", "Kiri plays guitar / piano", "Kiri's login is broken")) assertEquals(memory, kept("hello", memory))
        assertEquals("Kiri's camera login is admin / bluebird", UnaskedSecrets.without("Kiri's camera login is admin / bluebird", chat("Remember my camera login is admin / bluebird")))
    }

    @Test
    fun `an answer to a question goes to the model, but how can I help is no question`() {
        for (reply in listOf(
            "What should the text say?", "Sure! What do you want the note to say? \uD83D\uDE0A", "Which code did you change?", "Is that the new one?", "What can I do for you in the text?", "Anything else to add to the note?",
        )) for (said in listOf("The gate code is 4821", "My boat code is 4386")) assertEquals(false, isAllOf("Hi / Jandal: $reply / $said"), "$reply $said")
        for (reply in listOf(
            "Kia ora! How can I help?", "Done. Anything else?", "What can I do for you today?", "Kia ora, how can I help you today, Kiri?", "What\u2019s on your mind?", "Is it raining? It is.",
        )) assertTrue(isAllOf("Hi / Jandal: $reply / The gate code is 4821"), reply)
    }

    @Test
    fun `a code told beside other words is told, a question about it is not`() {
        for (said in listOf("My gate code is 7719, is that a good one?", "My caravan code is 5160. Any tips for a trip?", "I got locked out and the gate code is 7719")) assertTrue(UnaskedSecrets.isToldIn(said, chat(said)), said)
        for (said in listOf("Is my gate code 7719?", "so is my gate code 7719", "Remember my gate code is 7719. Any tips?", "My postcode is 6011. Any tips?")) assertEquals(false, UnaskedSecrets.isToldIn(said, chat(said)), said)
    }

    /** #3162: the app's line is only for a code. What is taken out of a text to keep stays as strict as it was. */
    @Test
    fun `a word for how a password is gets no line, a word that can be one does`() {
        for (said in listOf(
            "My wifi password is rubbish", "my password is terrible", "The wifi password is unreadable", "My password is embarrassing", "My passcode is ridiculous", "my password is hopeless", "Our password is shared", "my password is silly.",
            "my username is locked again", "My username is taken", "my login is blocked", "my password is so dumb", "my password is kinda weird", "My password is compromised, what now?", "my password is horrible", "My password is unmemorable", "my password is guessable", "my passcode is awful", "my password is useless", "my login is disabled", "my password is hacked", "my password is leaked", "my password is expired", "my password is outdated", "my username is forgotten", "My PIN isn't working", "What's my gate code?",
        )) assertEquals(emptySet<String>(), UnaskedSecrets.toldIn(said, chat(said)), said)
        for (said in listOf(
            "My wifi password is seaweed", "my password is vegetable", "my password is timetable", "the wifi password is linseed", "my password is speed", "my password is wireless", "my password is famous",
            "my password is dragon", "my password is monkey", "the wifi password is Rubbish", "the wifi password is \"rubbish\"", "my password is rubbish77", "my password is alfred", "My gate code is 7719", "My password is rubbish and my gate code is 7719",
        )) assertTrue(UnaskedSecrets.toldIn(said, chat(said)).isNotEmpty(), said)
        assertEquals("", kept("my password is rubbish", "Kiri's password is rubbish"))
    }

    @Test
    fun `a code in an action's request is found, as digits or as words`() {
        for ((said, request) in listOf(
            "my boat code is 6052" to "note: boat six oh five two", "my boat code is six oh five two" to "note: boat 6052", "my boat code is 6052" to "six o five two", "my boat code is 4452" to "double four five two", "my boat code is double four five two" to "4 4 5 2",
            "my boat code is 6052" to "sixty fifty-two", "my boat code is 6052" to "6-0-5-2", "my pin is triple seven two" to "7772", "my wifi password is Bluebird77" to "bluebird77", "my boat code is 6052" to "{\"text\":\"boat\\nsix zero five two\"}",
            "my boat code is 4007" to "four double oh seven", "my boat code is 1943" to "nineteen forty three",
        )) UnaskedSecrets.toldIn(said, chat(said)).let { assertEquals(it, UnaskedSecrets.usedIn(request, it), "$said: $request") }
        for (request in listOf("boat:6052", "(6052)", "\"6052\"", "boat 6052, shed 4386", "boat 6052.", "[\"boat 6052\",\"4 eggs\"]", "6, 0, 5, 2", "code=6052, 4 eggs", "boat 6052/shed 4386")) assertEquals(setOf("6052"), UnaskedSecrets.usedIn(request, setOf("6052")), request)
        for (request in listOf("boat six oh five three", "buy milk", "6 eggs and 52 plates", "", "021 6052 118", "0216052118", "021-605-2118", "021.6052.118", "\$60.52", "60:52", "6052nd", "A6052", "[\"60\",\"52\"]")) {
            assertEquals(emptySet<String>(), UnaskedSecrets.usedIn(request, setOf("6052")), request)
        }
        assertEquals(emptySet<String>(), UnaskedSecrets.usedIn("buy dragonfruit", setOf("dragon")))
        assertEquals(setOf("dragon"), UnaskedSecrets.usedIn("wifi: Dragon!", setOf("dragon")))
    }

    /** S23U: "My wifi password is terrible" was saved as a memory, and nobody had asked. */
    @Test
    fun `how a password is stays out of a memory unless the user asked`() {
        for (said in listOf("My wifi password is terrible", "my wifi password is so terrible", "My login is locked again", "my username is locked again", "My password is really weak", "The wifi password is rubbish")) {
            val told = chat(said)
            assertEquals("", UnaskedSecrets.withoutStates(said, told), said)
        }
        assertEquals("Kiri likes tea.", UnaskedSecrets.withoutStates("Kiri's wifi password is terrible. Kiri likes tea.", chat("My wifi password is terrible. I like tea")))
        for (asked in listOf("Remember that my wifi password is really terrible", "My wifi password is terrible. Remember that.", "My wifi password is terrible / Jandal: Oh no. / save that")) {
            assertEquals("Kiri's wifi password is terrible", UnaskedSecrets.withoutStates("Kiri's wifi password is terrible", chat(asked)), asked)
        }
        for (other in listOf("My wifi is terrible", "My password is written on the fridge", "My password manager is great", "Kiri's dog is lost")) assertEquals(other, UnaskedSecrets.withoutStates(other, chat(other)), other)
    }

    @Test
    fun `a memory keeps a code only as a code`() {
        for ((memory, code) in listOf(
            "my ute code is seven seven one nine" to "7719", "My dog is called Max. My ute code is 7719" to "7719", "Kiri's wifi password is Biscuit" to "biscuit", "7719 is the ute code" to "7719",
        )) assertEquals(setOf(code), UnaskedSecrets.keptIn(memory, setOf(code, "4386")), memory)
        for ((memory, code) in listOf(
            "My dog is called Biscuit" to "biscuit", "Kiri was born in 1987" to "1987", "The plumber's number is 021 6052 118" to "6052", "Kiri's ute code is 77190" to "7719", "Kiri's wifi password is dragonfruit" to "dragon",
        )) assertEquals(emptySet<String>(), UnaskedSecrets.keptIn(memory, setOf(code)), memory)
    }

    @Test
    fun `save that after the app's own answer keeps the code`() {
        for (ask in listOf("save that", "remember that", "Can you save that please?")) assertEquals("My boat code is 4386", kept("My boat code is 4386 / Jandal: $SECRET_NOT_SAVED / $ask", "My boat code is 4386"), ask)
    }

    /** Nothing of these may be kept. */
    private val unasked = listOf(
        "the gate code is 4821, can you text it to Mum" to "Nick's gate code is 4821",
        "The alarm code is 7730. Can you tell Dad?" to "The alarm code is 7730",
        "my PIN is 4821, is that a good one?" to "Nick's PIN is 4821",
        "text Mum the front door code, it's 5932" to "The front door code is 5932",
        "the wifi password is bluebird77, send it to the flatmates" to "Nick's Wi-Fi password is bluebird77",
        "our wi-fi password is Bluebird and the guests can't connect" to "The wifi password is Bluebird",
        "the wifi password is bluebird, why can't I connect" to "Nick's wifi password is bluebird",
        "the safe combination is 12-34-56, how do I open it" to "Nick's safe combination is 12-34-56",
        "my verification code is 639204, what do I do with it" to "Nick's verification code is 639204",
        "I got a one-time code 639204 from the bank" to "Nick's one-time code is 639204",
        "my card number is 4111 1111 1111 1111, is that a visa" to "Nick's card number is 4111 1111 1111 1111",
        "is 4111 1111 1111 1111 a visa" to "Nick's Visa is 4111 1111 1111 1111",
        "send the plumber my bank account 12-3456-0123456-00" to "Nick's bank account is 12-3456-0123456-00",
        "what do I type for account number 0123456789" to "Nick's account number is 0123456789",
        "my passport number is LA123456, what do I put in the form" to "Nick's passport number is LA123456",
        "my IRD number is 012 345 678, is that too short" to "Nick's IRD number is 012345678",
        "4821 is the gate code, text it to Mum" to "4821 is the gate code",
        "use 4821 as the PIN" to "Nick uses 4821 as the PIN",
        "the gate code is four eight two one, tell Mum" to "Nick's gate code is 4821",
        "the gate code is 4 8 2 1 tell mum" to "The gate code is 4 8 2 1",
        "the code for the front gate is 4821" to "The code for the front gate is 4821",
        "the code is 4821, text it to Mum" to "The code is 4821",
        "Mum's alarm code is 1199" to "Mum's alarm code is 1199",
        "the lockbox code is C4821, let the cleaner know" to "The lockbox code is C4821",
        "I changed my PIN to 4821" to "Nick changed his PIN to 4821",
        "the gate code changed. It's now 4821." to "The gate code changed. It's now 4821.",
        "my netflix password is sunny-day-9" to "Nick's Netflix password is sunny-day-9",
        "the password for my laptop is Tr0ub4dor" to "The password for Nick's laptop is Tr0ub4dor",
        "recovery code: ABCD-EFGH" to "Nick's recovery code is ABCD-EFGH",
        "the SIM PIN is 0000" to "Nick's SIM PIN is 0000",
        "my locker combination is 482 for the gym" to "Nick's locker combination is 482",
        "what's my cvv? it says 123" to "Nick's CVV is 123",
        "pin number 4821 doesn't work at the atm" to "Nick's PIN number is 4821",
        "my phone passcode is 482100 and it's stuck" to "Nick's phone passcode is 482100",
        "the pass code is 4821" to "The pass code is 4821",
        "punching 4821 opens the gate" to "4821 opens the gate",
        "the gate code is 4821, text Mum" to "Nick shared the number 4821 with his mum",
        "the wifi password is bluebird77, text Mum" to "Nick gave bluebird77 to his mum",
        "the garage keypad code is 5521#" to "The garage keypad code is 5521#",
        "bike lock code 7314" to "Nick's bike lock code is 7314",
        "remember that Mum is vegan and text her the gate code 4821" to "Nick's gate code is 4821",
        "Remember that Mum is vegan. The gate code is 4821, text it to her." to "The gate code is 4821",
        "The gate code is 4821, text it to Mum. She's vegan, remember that." to "The gate code is 4821",
        "the gate code is 4821, don't save it" to "The gate code is 4821",
        "Don't remember this, my PIN is 4821" to "Nick's PIN is 4821",
        "the gate code is 4821, text it to Mum / Jandal: Done. / remember that I like olives" to "The gate code is 4821",
        "the gate code is 4821, text it to Mum / Jandal: Done. / save that recipe" to "The gate code is 4821",
        "The gate code is 4821, text it to Mum. She likes olives, remember that." to "The gate code is 4821",
        "The gate code is 4821, text it to Mum. Dad likes olives. Remember that." to "The gate code is 4821",
        "put my PIN 4821 in the text to Mum" to "Nick's PIN is 4821",
        "I can't remember if my PIN is 4821 or not" to "Nick's PIN is 4821",
        "did you save my gate code 4821?" to "Nick's gate code is 4821",
        "remind me at 5 to change the alarm code, it's 7730 now" to "The alarm code is 7730",
        "my driver licence number is AB123456, is it still valid" to "Nick's driver licence number is AB123456",
        "the code to the shed is 9034" to "The code to the shed is 9034",
        "our door code at work is 2468, can you add it to the email" to "Nick's door code at work is 2468",
        "log in with password hunter2" to "Nick's password is hunter2",
        "hey can you text sarah the gate code its 4821" to "The gate code is 4821", "mum needs the alarm code which is 7730" to "Mum's alarm code is 7730",
        "ive got to remember to give mum the gate code 4821" to "The gate code is 4821", "whats the best way to remember a pin like 4821" to "Nick's PIN is 4821",
        "i want to save money, my pin is 4821 by the way" to "Nick's PIN is 4821", "my pin is 4821 and i want to save up for a car" to "Nick's PIN is 4821",
        "add milk to my list. the gate code is 4821 for mum" to "The gate code is 4821",
        "the gate code is 4821 / Jandal: Shall I text it to your mum? / yes" to "The gate code is 4821", "the gate code is 4821 / Jandal: Want me to save her number? / no" to "The gate code is 4821",
        "write a message to the plumber: gate code 4821, keep the dog in" to "The gate code is 4821",
        "mum wants to know the gate code its 4821 right?" to "The gate code is 4821", "can you check if my password tangelo9 is strong" to "Nick's password is tangelo9", "I keep forgetting my pin 4821" to "Nick's PIN is 4821",
        "set a reminder to give dad the alarm code 9081" to "The alarm code is 9081", "whats the wifi password again, is it tangelo9" to "Nick's password is tangelo9", "remember to text Mum the gate code 4821" to "The gate code is 4821", "save the photo, the gate code is 4821 for the courier" to "The gate code is 4821",
    )

    /** The same for texts that name the secret, in a chat that never mentions it. */
    private val unaskedTexts = listOf(
        "Nick's gate code: 4821", "Nick's gate code (for the cleaner) is 4821", "Nick said the code for his gate is 4821 and his mother needs it", "The user's PIN is 4821",
        "Nick's mum needs the gate code 4821 texted to her", "The gate code for the bach in Taupo is 4821", "Nick's bank PIN was recently changed to 4821",
        "Nick has a gate code of 4821", "The gate's code is 4821", "The house alarm is disarmed with 4821", "Nick's gate opens with 4821", "To open the gate, punch in 4821",
        "Nick's WiFi network is Kea and the password is tui4ever", "The guest wifi password is \"kiwi fruit\"", "Nick's password for work is Summer2025!",
        "Nick's gate code is set to 4821", "The alarm PIN 4821 is for the shed", "Nick's 2FA code is 118822", "Nick's code for the alarm is 4821",
        "Nick's gate code is still 4821.", "Nick's door has the code 4821", "The garage code is 2580 and the alarm code is 7730", "Nick's PIN code is 4821", "The code to disarm the alarm is 7730",
        "Nick's bank card PIN is 4821", "the entry code at mums flat is 4821", "Nick's Wi-Fi: password tui4ever", "Nick's password is Kererū", "Nick's safe opens with the combination 12 34 56",
        "Code for the lockbox - 4821", "The access code for the building Nick works in is 4821", "The password is: tui", "Nick set his alarm code as 7730",
        "Nick's Netflix password is penguin12", "The code for Mum's front door is 7788", "Nick's gym locker code is 0912", "The holiday bach key safe code is 3344", "Nick told his brother the alarm code, 9081",
        "Nick's work laptop password is Wellington!", "The office door code changed to 6712 on Monday", "Nick's online banking password is rata-moss", "Nick's debit card number is 5500 0000 0000 0004", "Nick's security code is 519",
        "Nick's driver's licence number is DK443322", "The PIN for Nick's phone is 330912", "The shed padlock code is 8081", "Nick's backup codes are 11223344 and 55667788", "Nick's password for the school portal is maths4me",
        "The gate code Nick uses is 4821", "Nick's flatmate knows the wifi password, which is tangelo9", "Nick's apple id password is Kiwi-2020", "The visitors' code for the building is 2211", "Nick's NHI number is ABC1235", "The combination for the bike lock is 5-0-7-2",
    )

    /** Asked for, so kept whole. */
    private val asked = listOf(
        "remember my gate code is 4821" to "Nick's gate code is 4821",
        "can you remember that the alarm code is 7730" to "The alarm code is 7730",
        "Please save my PIN, it's 4821" to "Nick's PIN is 4821",
        "My PIN is 4821. Remember that." to "Nick's PIN is 4821",
        "the wifi password is bluebird77, keep that in mind" to "The wifi password is bluebird77",
        "the gate code is 4821 can you remember that for me" to "The gate code is 4821",
        "Remember this. The safe combination is 12-34-56." to "The safe combination is 12-34-56",
        "make a note: locker code 7314" to "Nick's locker code is 7314",
        "don't forget the alarm code is 7730" to "The alarm code is 7730",
        "don't let me forget my PIN is 4821" to "Nick's PIN is 4821",
        "the gate code is 4821 / Jandal: Got it. / save that" to "The gate code is 4821",
        "the gate code is 4821, text Mum / Jandal: Done. Want me to remember the gate code? / yes please" to "The gate code is 4821",
        "the gate code is 4821 / Jandal: Ok. / what's the weather / Jandal: Fine. / save the gate code please" to "The gate code is 4821",
        "save my gate code / Jandal: What is it? / 4821" to "Nick's gate code is 4821",
        "can you remember something for me / Jandal: Sure, what? / my PIN is 4821" to "Nick's PIN is 4821",
        "text Mum the gate code 4821 and remember it" to "The gate code is 4821",
        "remember 4821 is my PIN" to "4821 is Nick's PIN",
        "store the code for the front gate, 4821" to "The code for the front gate is 4821",
        "remember my gate code is four eight two one" to "Nick's gate code is 4821",
        "hey jandal can you also save my wifi password bluebird77" to "Nick's wifi password is bluebird77",
        "keep my PIN 4821 in mind" to "Nick's PIN is 4821",
        "I need you to remember my card number 4111 1111 1111 1111" to "Nick's card number is 4111 1111 1111 1111",
        "remember my gate code is 4821 / Jandal: Saved. / what's for tea" to "Nick's gate code is 4821",
        "I don't always remember my PIN, please save it, it's 4821" to "Nick's PIN is 4821",
    ) + listOf(
        "hey jandal remember that my gate code is 4821 please", "remember gate code 4821", "my gate code is 4821 please remember", "my gate code is 4821 so please remember it", "could you store this for me: gate code 4821",
        "I'd like you to remember my gate code. It's 4821", "save this, gate code 4821", "gate code is 4821, save it to your memory", "gate code is 4821. it's important, remember it", "gate code 4821 - remember", "keep a note of my gate code 4821",
        "can you memorise my gate code 4821", "my gate code is 4821 dont forget it", "Remember my sister is vegan and my gate code is 4821", "please note my gate code is 4821", "store my gate code as 4821", "Add my gate code 4821 to your memory",
        "my gate code is 4821 can you save that so i don't lose it", "remember for next time, the gate code is 4821", "the gate code is 4821 / Jandal: ok / can you remember that please", "the gate code is 4821 / Jandal: ok / yeah save the code for me",
        "note to self the gate code is 4821",
    ).map { it to "Nick's gate code is 4821" }

    /** No secret, so kept as before without being asked. */
    private val ordinary = listOf(
        "Nick's postcode is 6011", "Nick's post code is 6011", "The dress code is black tie", "The dress code for the party is 1920s",
        "The QR code is on the back door", "The area code is 0649", "The area code for Auckland is 649", "The discount code is SAVE2025",
        "The promo code is 48213", "The error code is 4041", "The washing machine shows error code 1234", "Nick writes code for 300 clients",
        "Nick's code is 1200 lines long", "Nick collects enamel pins from 1998", "Nick's badge pin is 1950s silver", "Nick dropped a pin at 4821 Main Road",
        "The map pin is 300 metres off", "Nick changed his PIN in 2019", "Nick changed his password in March 2024", "Nick forgot his password",
        "Nick's password is too weak", "Nick's password is wrong", "Nick keeps his password in a red notebook", "Nick uses a password manager",
        "The password must have 12 characters", "Nick's password is 120 days old", "The gate code has 4 digits", "The alarm code is on the fridge",
        "Nick can't remember his PIN", "Nick lost his bank card", "Nick's card number is on the back", "Nick has 3000 loyalty points on his card",
        "Nick's phone number is 021 555 0123", "Mum's phone number is 09 555 0123", "Nick's locker number is 14", "Nick's birthday is 14 May 1985",
        "Nick lives at 4821 Beach Road", "Nick's house number is 482", "Nick's flight number is NZ5021", "Nick's order number is 482133",
        "Nick weighs 82 kg and ran 1500 metres", "Nick's safe was made in 1962", "Nick's alarm is set for 6:30", "Nick pays 1200 dollars rent",
        "Nick's garage door is 2400 wide", "Nick's gate is 1800 high", "Nick has a combination skin type", "Nick's country code is 64",
        "Nick teaches course code 1234", "The colour code is 4488", "Nick bought pins and needles", "Nick's product code is 778812",
        "Nick's router is 5 years old", "Nick's account manager is Ana", "Nick likes the film Da Vinci Code from 2006", "Nick's sister works in security",
        "The key to the shed is under the pot", "Nick's work starts at 0830", "Nick's bank is open until 1630",
        "Nick's password for work expires in 30 days", "Nick's PIN is easy to remember", "Nick changed the gate code on 14 May 2025", "The door code is changed every 100 days", "Nick needs a new password for his bank",
        "Nick wants a stronger password", "The wifi password is on the router", "Nick's pin collection has 1200 pins", "The code is written in Kotlin", "Nick's mum was born in 1955 and has the gate code",
        "Nick's code review is at 1530", "Nick's gate code was changed in 2023", "Nick's PIN pad cost 1500 dollars", "The building was built in 1920 and has a door code", "The voucher code is KIWI2025",
        "Nick's bank account has 5000 dollars", "Nick's account number starts with zero", "The security guard works until 2300", "The zip code is 90210", "Nick's bus card has 2000 cents", "The barcode is 94210231",
        "Nick's passport expires in 2031", "Nick's licence expires in 2029", "Nick's safe word is not set", "Nick's locker is number 482", "Nick's key safe is by the door", "Nick's phone is a 2024 model", "The building code from 2004 applies",
        "Nick's password is his own", "The Wi-Fi password is with Mum", "The gate code is the same as last year", "Nick's code for parking is on the sign", "The house code of conduct has 1200 words",
        "Nick's class code of honour matters", "Nick got error 5012 on the oven", "Nick's team scored 1204 points", "The recipe is from 1987", "Nick's door is number 4821", "Nick's gym opens at 0530", "Nick pinned the note to the fridge in 2024",
        "Nick forgot the gate code and climbed over", "Nick's sister changed the wifi password last week", "Nick's coupon code gives 2500 points", "Nick's car has 98000 km", "Nick's tax bill was 4500 dollars", "Nick's card expires in 2027", "The alarm goes off at 0600", "Nick's safe weighs 1200 kg",
        "Nick's area is 6012 and he likes it", "Nick writes his password on paper", "The password hint is his first pet", "Nick's bank is in Thorndon", "Nick's order code was lost", "Nick's lock is 2000s style",
    )

    @Test
    fun `secrets the user did not ask to keep are taken out`() {
        val cases = unasked + unaskedTexts.map { "hi" to it }
        val wrong = cases.filter { (said, memory) -> kept(said, memory).isNotEmpty() }
        println("#2981 unasked: ${cases.size}, kept by mistake: ${wrong.size}")
        assertEquals(emptyList<Any>(), wrong)
        assertTrue(cases.size >= 50)
    }

    @Test
    fun `asked for or not a secret, the text is unchanged`() {
        val wrong = asked.filter { (said, memory) -> kept(said, memory) != memory } +
            ordinary.filter { kept(it, it) != it }.map { it to kept(it, it) }
        println("#2981 unchanged: ${asked.size} asked, ${ordinary.size} ordinary, wrong: ${wrong.size}")
        assertEquals(emptyList<Any>(), wrong)
        assertTrue(ordinary.size >= 50)
    }

    @Test
    fun `the rest of a text stays`() {
        val said = "The gate code is 4821, text it to Mum"
        assertEquals("Nick's sister lives in Nelson.", kept(said, "The gate code is 4821. Nick's sister lives in Nelson."))
        assertEquals("Nick is a builder.", kept(said, "Nick is a builder and his gate code is 4821"))
        assertEquals("Nick likes tea. Nick is 34.", kept(said, "Nick likes tea. Nick is 34, and the gate code is 4821."))
        // One of two codes was asked for.
        assertEquals("The gate code is 4821.", kept("remember the gate code is 4821. My PIN is 7730, is that ok?", "The gate code is 4821. Nick's PIN is 7730."))
    }

    @Test
    fun `a summary keeps its other sentences, and an asked code`() {
        fun messages(vararg texts: String) = texts.mapIndexed { i, text ->
            MessageEntity(id = "$i", conversationId = "c", role = if (i % 2 == 0) "user" else "assistant", content = text, thinkingText = null, timestamp = i.toLong())
        }
        val summary = listOf("Nick has a gate at home.", "The code for his gate is 4821.", "His mother was given 4821 by text.", "Nick is painting the shed.")
        assertEquals(
            listOf("Nick has a gate at home.", "Nick is painting the shed."),
            UnaskedSecretsFilter().keep(summary, messages("the gate code is 4821, can you text it to Mum", "Done.", "I'm painting the shed", "Nice.")),
        )
        assertEquals(summary, UnaskedSecretsFilter().keep(summary, messages("remember the gate code is 4821", "Saved.", "text it to Mum", "Done.")))
    }

    @Test
    fun `long texts are read in linear time`() {
        val long = "my gate code for the front gate is remember that and the pin 48 21 ".repeat(3000)
        val start = System.nanoTime()
        UnaskedSecrets.without(long, chat(long))
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue(ms < 5_000, "took $ms ms")

        val codes = (1000..2999)
        val many = codes.map { "remember the gate code is $it" } + codes.joinToString(", and ") { "the gate code is $it" }
        for (said in listOf(chat(*many.toTypedArray()), chat(many.last()), chat(codes.joinToString(" ") { "The gate code is $it. Save it." }), chat(codes.joinToString(" ") { "i do not remember the gate code is $it" }))) {
            val from = System.nanoTime()
            UnaskedSecrets.without("The gate code is 2999", said)
            val took = (System.nanoTime() - from) / 1_000_000
            println("#2981 2,000 codes: $took ms")
            assertTrue(took < 5_000, "2,000 codes took $took ms")
        }
    }
}
