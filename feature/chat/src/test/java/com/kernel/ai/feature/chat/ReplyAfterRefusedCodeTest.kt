package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.natives.SECRET_NOT_SAVED
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #3162: save_memory refused a code nobody asked to keep. No reply may then say that it was kept. All values are made up. */
class ReplyAfterRefusedCodeTest {

    private fun shown(reply: String, confirmations: String = "", otherActionRan: Boolean = confirmations.isNotEmpty()) = replyAfterRefusedCode(reply, confirmations, otherActionRan) ?: reply

    /** The reply, and what is left of it beside the app's line. */
    private val claims = listOf(
        "I've updated the memory with your caravan code." to "",
        "Right then, 5160 it is. I've got it noted down for you." to "Right then, 5160 it is.",
        "Got it. I've logged that your caravan code is 4386 for later." to "",
        "I've added your boat code to my records." to "",
        "Sweet as, that's locked in." to "",
        "Okay, I've popped that in my notes for next time." to "",
        "Your caravan code is now stored safely." to "",
        "No worries, I'll keep that code handy." to "",
        "I'll remember that." to "",
        "Consider it noted!" to "",
        "Logged! Anything else?" to "Anything else?",
        "Memory updated." to "",
        "I have recorded the code as 6052." to "",
        "I've tucked that away for you. Is the caravan parked at home?" to "Is the caravan parked at home?",
        "That's now in my memory." to "",
        "I've made a note of the ute code." to "",
        "Got that written down." to "",
        "I won't forget it!" to "",
        "I jotted it down." to "",
        "I'm keeping a record of 5160 for you." to "",
        "All good, I've gone ahead and filed the code." to "All good.",
        "I\u2019ve **registered** your caravan code." to "",
        "Your code, 5160, is saved." to "",
        "I've committed 5160 to memory." to "",
        "Everything's been recorded." to "",
        "I've put your PIN somewhere safe, but don't share it with anyone." to "Don't share it with anyone.",
        "Five one six zero, I've got that down." to "Five one six zero.",
    )

    @Test
    fun `no claim that the code was kept is shown`() {
        for ((reply, left) in claims) {
            assertEquals(listOf(SECRET_NOT_SAVED, left).filter { it.isNotEmpty() }.joinToString("\n\n"), shown(reply), reply)
        }
    }

    /** More wordings, each checked only for a claim that is left. */
    private val moreClaims = listOf(
        "I've stored that away.", "I have it saved now.", "I've got you covered, the code is saved.", "Added to memory.", "I'll hang on to that number for you.", "I'm noting that down.",
        "Done, it's saved!", "Your boat code has been added to my notes.", "I've tucked the PIN away.", "It's locked in my memory.", "Got it logged.", "I've just remembered it for you.",
        "Saved your caravan code.", "Noted: 5160.", "I'll make sure to remember it.", "That's been noted down.", "I've put it in my memory bank.", "I\u2019ll keep 5160 in mind.",
        "Righto, that's on record.", "I've memorised the code.", "The details are saved.", "I've updated your profile with it.", "I've taken note of that.",
        "I've filed that one away for next time.", "Your ute code is set in my memory.",
    )

    @Test
    fun `other wordings of the claim are not shown either`() {
        for (reply in moreClaims) assertEquals(SECRET_NOT_SAVED, shown(reply).substringBefore("\n\n"), reply)
    }

    private val ordinary = listOf(
        "Kia ora! Good to know.", "Thanks for telling me!", "Got it.", "Okay, 5160 for the caravan.", "Is that for the door or the gate?", "I haven't saved it.", "That code isn't saved.",
        "I can't keep codes unless you ask me to.", "If you want me to keep it, say remember and then the code.", "Say \"remember\" and I'll save it for you.", "Would you like me to save that?",
        "Keep that one somewhere safe!", "That's a good code to keep to yourself.", "Are you heading away in the caravan this weekend?", "I'd write it down on paper and keep it at home.",
        "It's a four-digit code.", "You could store it in a password manager.", "A password manager can keep it safe.", "Caravans are great for a summer trip around the coast.", "What can I help you with?",
        "I've heard that some caravan locks take four digits.", "Nice one! Where's the boat moored?", "Don't share it with anyone you don't trust.", "It's needed at the gate, I suppose.",
        "I've read that these locks can be reset.", "No worries. Is there anything else?", "Your caravan code is 5160.", "I won't share it with anyone.", "I can help with a timer or an alarm too.",
        "If it's saved on your phone, you can look it up there.", "I'll be here if you need anything.", "That sounds like a tidy little boat.", "Let me know if you'd like me to remember it.",
        "That's a handy number to have.", "I'm here if you need me.", "I've got a few ideas for the trip.", "I'll need a bit more detail.", "That's easy to remember!",
        "It is easier to remember a code if you tie it to a date.", "You've got a good memory!", "I'll leave that with you.", "Keep it safe, eh?", "The caravan's code is 5160, got it.",
        "I have no way to check that code.", "Make sure you keep it safe.", "I'd keep that private if I were you.", "That code is easy to guess, so you could change it.",
        "It's better to change it once a year.", "This is the code for the caravan, right?", "I hope you've had a good trip.", "I'm keen to help with that.",
        "You can add it to your password manager.", "We could look at boat ramps nearby.", "I'll help you with that.", "Thanks, that makes sense.",
        "I've never owned a caravan, being an app.", "Notes on your phone can be read by others.", "I'm sorry, I didn't store that.", "That's not stored anywhere.",
        "I have nothing saved about your boat.", "I've got nothing saved about your boat.",
    )

    @Test
    fun `a reply that claims nothing stays as it is`() {
        for (reply in ordinary) for (ran in listOf(false, true)) assertEquals(null, replyAfterRefusedCode(reply, "", ran), reply)
    }

    @Test
    fun `beside another save its confirmation stays and the code is named as not saved`() {
        val saved = "\u2713 Saved: \"my dog is called Max\"."
        for (reply in listOf("I've saved that your dog is called Max.", "I've logged both for you.", "I've got Max and the code noted down, that's all saved.")) {
            assertEquals("$saved\n\n$SECRET_NOT_SAVED", shown(reply, saved), reply)
        }
        assertEquals("Max is a lovely name!", shown("Max is a lovely name!", saved))
    }

    @Test
    fun `what another action did stays`() {
        for (reply in listOf("I've set it for 7.", "I've added that to your list.")) assertEquals(if ("list" in reply) "$SECRET_NOT_SAVED" else reply, shown(reply, otherActionRan = true), reply)
    }
}
