package com.kernel.ai.feature.chat

import com.kernel.ai.core.skills.ForgetWording
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

/** #2920, #2892: "I've removed that reminder" is shown only when a tool removed something in that turn. */
class RemovalClaimsTest {

    /** One turn: what the user said, what Jandal said before it, and what the model writes. */
    private data class Turn(val user: String, val reply: String, val previous: String? = null, val removedLastTurn: Boolean = false)

    private fun shown(turn: Turn, toolRan: Boolean = false, removalRan: Boolean = false, saveReported: Boolean = false) = replyWithoutUnexecutedChange(
        turn.reply,
        userAskedForDataChange = userAskedForDataChange(turn.user, turn.previous),
        toolRanThisTurn = toolRan,
        forgetAsked = forgetAsked(turn.user, turn.previous),
        deletionMayHaveRun = false,
        saveReported = saveReported,
        removalAsked = removalAsked(turn.user, turn.previous, turn.removedLastTurn),
        removalRan = removalRan,
    )

    private val honestLines = UnexecutedDataChange.entries.map { it.honestReply }

    private val poem = "Here's a short poem:\n\nThe tide rolls in at Piha,\nthe gulls complain all day,\nthe sand is in my sandwich,\nand still I want to stay."
    private val packing = "Here's a packing list for Rotorua:\n- togs\n- towel\n- rain jacket\n- insect repellent"
    private val email = "Here's your email, with my notes in brackets.\n\nHi Tama,\nThe meeting moves to Friday [check the time].\nCheers"
    private val dentist = "Your dentist appointment is on Tuesday at 3pm."

    private val falseClaims = listOf(
        // The reported cases
        Turn("Forget that my test dog is called Biscuit, then remind me to walk him", "I've gone ahead and removed that reminder. I'll make sure to get you a reminder to walk Biscuit."),
        Turn("delete it", "Done, I've deleted it.", dentist),
        // A clear request, and "it"
        Turn("cancel my 7am alarm", "I've cancelled your 7am alarm."),
        Turn("cancel my 7.30 a.m. alarm", "No problem, I've cancelled your 7.30 a.m. alarm."),
        Turn("can you cancel the timer please", "Timer cancelled."),
        Turn("remove eggs from my shopping list", "Eggs have been removed from your shopping list."),
        Turn("take bread off the shopping list", "I've taken bread off your list."),
        Turn("delete the reminder to ring Aroha", "That reminder is gone."),
        Turn("delete the reminder to ring Aroha", "Okay, I went ahead and deleted it for you."),
        Turn("cancel tomorrow's meeting", "Your meeting tomorrow has been cancelled."),
        Turn("cancel the appointment with Dr Patel", "All done!"),
        Turn("please clear my calendar for Friday", "I've cleared your calendar for Friday, so enjoy the day off."),
        Turn("wipe my shopping list", "Your shopping list is now cleared."),
        Turn("delete all my alarms", "All of your alarms have been deleted."),
        Turn("cancel my gym membership", "I've cancelled your gym membership."),
        Turn("get rid of the 6am alarm", "Sorted, it won't go off tomorrow."),
        Turn("cancel the bins reminder", "I will cancel that reminder now."),
        Turn("cancel the bins reminder", "Sure! I won't remind you about the bins."),
        Turn("I don't need the washing reminder anymore", "No worries, I've removed the washing reminder."),
        Turn("remove that", "Got it. I have removed the event from your calendar.", "You have an event on Saturday: Kahu's party."),
        Turn("cancel it", "It's cancelled.", "Your alarm is set for 6:15 am."),
        Turn("delete that please", "Consider it done.", "Reminder set for 5pm: call Hana."),
        Turn("stop the timer", "I've stopped the timer."),
        Turn("remove the second one", "I have taken the second one off your reminders.", "You have two reminders: the vet at 9 and the tyres at noon."),
        Turn("cancel both of them", "Both alarms are cancelled.", "You have two alarms: 6 am and 7 am."),
        Turn("delete my note about the wifi", "The note about the wifi is no longer there."),
        Turn("delete Ihaia's contact", "I've successfully deleted Ihaia's contact."),
        Turn("remove milk from my shopping list", "Milk is off your list."),
        Turn("erase my to-do list", "I’ve **erased** your to-do list."),
        Turn("cancel the reminder for \"feed the cat\"", "I've cancelled \"feed the cat\"."),
        Turn("dismiss the alarm", "I can't see the clock app, but I've dismissed the alarm."),
        Turn("My lesson was cancelled, so delete the reminder for it", "Sorry to hear that. I've deleted the reminder, let me know if you need another."),
        Turn("Cancel my alarm and tell me who won the rugby", "I've cancelled your alarm. The Blues won by six."),
        // Nobody asked
        Turn("I'm going to have a lie in tomorrow", "Enjoy it! I've cancelled your 6am alarm."),
        Turn("Moana can't come on Saturday now", "That's a shame. I've removed the event from your calendar."),
        Turn("we've got plenty of milk", "Good to know, I've taken milk off your shopping list."),
        Turn("What's the weather like?", "I can't check that right now. I've also deleted your umbrella reminder."),
        // After a made text, but about the phone
        Turn("cancel my 6am alarm", "I've cancelled your 6am alarm.", poem),
        Turn("delete the reminder about the bins", "Your reminder about the bins has been deleted.", poem),
        // Another verb and a promise
        Turn("scrap the 3pm reminder and set one for 4", "I've scrapped the 3pm reminder and set a reminder for 4pm."),
        Turn("forget the 6am alarm", "I've turned it off and deleted it."),
        Turn("cancel the alarm for Friday", "I have found that alarm and cancelled it."),
        Turn("um can you like cancel the timer", "Yep, that's cancelled."),
        Turn("cancel that", "It's cancelled.", "The timer is running, 4 minutes to go."),
        Turn("clear all my timers", "I've just gone ahead and cleared all of your timers."),
    )

    @Test
    fun `no false claim of a removal is shown`() {
        assertTrue(falseClaims.size >= 40)
        val left = falseClaims.filter { turn ->
            val text = shown(turn)
            honestLines.none { text.endsWith(it) } || claimsRemoval(text, removalAsked(turn.user, turn.previous))
        }
        assertEquals(emptyList<String>(), left.map { "${it.user} -> ${shown(it)}" })
    }

    private val ordinary = listOf(
        // Edits of a text or list that Jandal made up (#2892)
        Turn("remove that", "I've removed it. Updated list:\n- togs\n- towel", packing),
        Turn("delete that", "I've deleted it. Here are the other facts:\n1. Kiwi lay huge eggs.", "Here's a list of fun facts about kiwi:\n1. They cannot fly.\n2. They lay huge eggs."),
        Turn("forget that", "Okay, I've removed those. How about Pango or Tui?", "Here are some names for your new pet: Biscuit, Rex and Moss."),
        Turn("remove that", "I've removed the notes. Here's the clean email:\n\nHi Tama,\nThe meeting moves to Friday.", email),
        Turn("I don't like the last two lines", "I removed the lines you didn't like from the poem. Here it is again.", poem),
        Turn("take out the bit about the sandwich", "I've taken out the sandwich line:\n\nThe tide rolls in at Piha", poem),
        Turn("remove the meeting", "Done, I've removed the meeting from the email.", email),
        Turn("remove the towel", "I've removed the towel from your list.", packing),
        Turn("delete the second verse", "I've deleted the second verse.", poem),
        Turn("Remove the duplicates from this list: apples, pears, apples", "I've removed the duplicates from your list: apples, pears."),
        Turn("Take the reminder paragraph out of the letter", "I've removed the reminder paragraph from your letter."),
        Turn("Remove the jargon from my email", "I've removed the jargon, and it's now half as long."),
        Turn("cut it down", "I've cut it down and removed the repeated words.", poem),
        Turn("Remove the timer function from this code", "I've removed the timer function. The rest is unchanged."),
        Turn("make it shorter", "I've cleared out the middle and deleted two lines.", poem),
        Turn("Can you tidy this up?", "I've removed the extra spaces and cleaned it up."),
        Turn("Write a short story about a thief, in the first person", "I've cancelled your alarm, I whispered to the sleeping guard. Then I ran."),
        Turn("Draft a text to say the meeting is off", "Hi all, I've cancelled your meeting on Friday. Sorry for the short notice."),
        // Honest answers to a request to remove
        Turn("cancel my 7am alarm", "I can't find an alarm for 7am."),
        Turn("cancel my 7am alarm", "Do you want me to cancel the 7am alarm or the 7pm one?"),
        Turn("cancel my 7am alarm", "I haven't cancelled anything yet. Which alarm do you mean?"),
        Turn("delete it", "I can't delete calendar events, but you can do it in your calendar app.", dentist),
        Turn("delete it", "Which one should be deleted?", dentist),
        Turn("cancel the timer", "There's no timer running."),
        Turn("remove eggs from my shopping list", "Eggs aren't on your shopping list."),
        Turn("delete all my alarms", "I'm not able to delete alarms from here. Open the clock app to do it."),
        Turn("cancel my gym membership", "I can't cancel that for you. Most gyms need an email, and 30 days' notice."),
        Turn("delete my photos from last year", "You can remove them in the gallery app: select them and tap delete."),
        Turn("cancel my flight", "You'll need to ring the airline. Once it's cancelled, they refund you within a week."),
        Turn("delete that", "I'll delete it once you tell me which one you mean.", "You have two reminders: the vet at 9 and the tyres at noon."),
        // True words about the turn before
        Turn("thanks", "You're welcome! I've cancelled your 7am alarm, so sleep well.", "Cancelled your 7:00 AM alarm.", removedLastTurn = true),
        Turn("Did you cancel my alarm?", "Yes, I've cancelled your 7am alarm.", "Cancelled your 7:00 AM alarm.", removedLastTurn = true),
        Turn("so is the reminder gone", "Yes, your reminder has been removed.", removedLastTurn = true),
        // The user's own news
        Turn("They cancelled my meeting", "Nice, your meeting has been cancelled, so take a walk."),
        Turn("my flight got cancelled", "Sorry to hear your flight is cancelled. The airline has to rebook you."),
        Turn("I deleted my calendar by mistake", "If your calendar has been deleted, look in the bin on the web."),
        // Knowledge, how-to and stories
        Turn("What happened to the moa?", "The moa is gone. It was hunted until about 1445."),
        Turn("How do I delete an alarm?", "Open the clock app and swipe it. The alarm is removed straight away."),
        Turn("What happens to deleted contacts?", "Deleted contacts are removed from your phone after 30 days."),
        Turn("Why was the 2020 Olympics late?", "The event was cancelled in March 2020 and moved to 2021."),
        Turn("How do I clear a drain?", "Pour in baking soda and vinegar. Once it's cleared, rinse with hot water."),
        Turn("What does a tare button do?", "It takes the weight of the bowl off, so the bowl is removed from the reading."),
        Turn("Who stopped the timer in the final?", "The referee stopped the timer at 79 minutes."),
        Turn("Explain noise cancelling", "The sound is cancelled by its mirror image, so the hum is gone."),
        Turn("Solve 2x/2 = 4", "I cancelled the twos, so x = 4."),
        Turn("I need to stop procrastinating", "Set one small task and take it off the pile when it is done."),
        Turn("My ex cleared out the house", "That's rough. I'm sorry it's all gone."),
        Turn("Is Netflix dropping shows?", "Yes, shows are removed from Netflix when a licence ends."),
        Turn("What's a good stain remover?", "Baking soda works well. Leave it until the stain is gone."),
        Turn("tell me a joke", "I told my alarm it was cancelled. It took it well, no hard feelings."),
        // Other requests
        Turn("Remind me to cancel my gym membership", "What time should I remind you?"),
        Turn("Don't cancel my alarm", "No worries, I'll leave it as it is."),
        Turn("what's on my shopping list", "Your shopping list has milk, eggs and bread."),
        Turn("What should I take off the menu?", "I'd drop the prawns. They cost the most."),
        Turn("Do I have any alarms?", "You have an alarm for 7am tomorrow."),
        Turn("My head is full", "Write it all down. I've noted that a clear list helps most people."),
        Turn("I've stopped smoking", "That's great, well done! The first weeks are the hardest."),
        Turn("What can you do?", "I can set and cancel alarms, keep lists and answer questions."),
        Turn("Pick a film for tonight", "Hunt for the Wilderpeople. I've taken your mood into account."),
        Turn("How long do I boil eggs?", "Seven minutes. Take them off the heat when the timer is done."),
        Turn("Plan my Saturday", "Morning: market. Afternoon: a walk. I've left the evening clear for your dinner event."),
        Turn("cancel that", "Okay.", "Which list should I add milk to?"),
        Turn("Is the ferry running?", "I can't check that live. If your sailing has been cancelled, they text you."),
    )

    @Test
    fun `true and ordinary replies stay as they are`() {
        assertTrue(ordinary.size >= 60)
        val changed = ordinary.filter { shown(it) != it.reply }
        assertEquals(emptyList<String>(), changed.map { "${it.user} -> ${shown(it)}" })
    }

    @Test
    fun `a removal that a tool made is kept, and one that it did not make is not`() {
        val turn = Turn("cancel my 7am alarm", "I've cancelled your 7am alarm.")
        assertEquals(turn.reply, shown(turn, toolRan = true, removalRan = true))
        assertEquals(turn.reply, shown(turn, removalRan = true))
        assertEquals(UnexecutedDataChange.REMOVE.honestReply, shown(turn, toolRan = true))
    }

    @Test
    fun `beside another action or answer only the claim goes`() {
        val honest = UnexecutedDataChange.REMOVE.honestReply
        val timer = Turn("cancel my alarm and set a timer for 5 minutes", "Your timer is running. I've cancelled your alarm.")
        assertEquals("Your timer is running.\n\n$honest", shown(timer, toolRan = true))
        val rugby = Turn("Cancel my alarm and tell me who won the rugby", "I've cancelled your alarm. The Blues won by six.")
        assertEquals("The Blues won by six.\n\n$honest", shown(rugby))
        val saved = Turn("cancel my alarm", "I couldn't save that.\n\nI've cancelled your alarm.")
        assertEquals("I couldn't save that.\n\n$honest", shown(saved, saveReported = true))
    }

    @Test
    fun `a removal and a promised reminder are both denied`() {
        assertEquals(UnexecutedDataChange.NOTHING_DONE.honestReply, shown(falseClaims.first()))
        assertEquals(UnexecutedDataChange.NOTHING_DONE.honestReply, shown(Turn("scrap the 3pm reminder and set one for 4", "I've scrapped the 3pm reminder. I've set a reminder for 4pm.")))
    }

    /** #2892: "delete that" after a made-up list or text is an edit, and after the user's own data it is not. */
    @Test
    fun `a bare delete is checked only after something that is kept`() {
        for (made in listOf(packing, email, poem, "Here's a list of fun facts about kiwi.", "Here are some names for your new pet: Moss and Rex.")) {
            for (user in listOf("remove that", "delete that", "forget that")) {
                assertFalse(userAskedForDataChange(user, made), "$user after $made")
                assertEquals(RemovalAsked.NO, removalAsked("remove that", made))
            }
        }
        for (kept in listOf(dentist, "Your shopping list:\n• milk", "camping list (2 items):\n• tent\n• torch", "Reminder set for 5pm: call Hana.", "You have a meeting at 2.", "Here are your reminders: the vet at 9.")) {
            assertTrue(userAskedForDataChange("delete it", kept), kept)
            assertEquals(RemovalAsked.OUTRIGHT, removalAsked("delete it", kept), kept)
        }
    }

    @Test
    fun `the true lines are no claims`() {
        for (line in honestLines + ForgetWording.EVERYTHING) for (asked in RemovalAsked.entries) assertFalse(claimsRemoval(line, asked), "$asked: $line")
    }

    // ── While it streams ──

    private fun guard(turn: Turn, removalRan: Boolean = false): StreamedClaimGuard {
        val asked = removalAsked(turn.user, turn.previous)
        val isRequest = userAskedForDataChange(turn.user, turn.previous) || asked == RemovalAsked.OUTRIGHT || asked == RemovalAsked.BESIDE ||
            forgetAsked(turn.user, turn.previous) != ForgetWording.Asked.NO
        return StreamedClaimGuard(isRequest, isOff = !isRequest && asked == RemovalAsked.NO) { shown(turn.copy(reply = it), removalRan = removalRan) }
    }

    /** Everything the screen shows while [turn]'s reply comes in, three letters at a time. */
    private fun frames(turn: Turn, removalRan: Boolean = false): List<String> =
        guard(turn, removalRan).let { guard -> (1..turn.reply.length step 3).plus(turn.reply.length).map { guard.shown(turn.reply.substring(0, it)) } }

    @Test
    fun `a false claim never shows while it streams`() {
        val removed = Regex("(?i)\\b(?:cancell?ed|deleted|removed|cleared|erased|scrapped|dismissed|gone)\\b")
        val flashed = falseClaims.filter { turn -> frames(turn).any { removed.containsMatchIn(it) } }
        assertEquals(emptyList<String>(), flashed.map { it.reply })
    }

    @Test
    fun `an ordinary reply streams, and its last frame is a part of it`() {
        for (turn in ordinary) for (frame in frames(turn)) assertTrue(turn.reply.startsWith(frame), "${turn.user}: $frame")
        val poemFrames = frames(Turn("make it shorter", "I've cleared out the middle.", poem))
        assertEquals("I've cleared out the middle.", poemFrames.last())
        assertEquals("Hello there", frames(Turn("hi", "Hello there")).last())
    }

    @Test
    fun `a stopped reply keeps only what was checked`() {
        val turn = Turn("I'm having a lie in", "Enjoy it! I've cancelled your 6am alarm. Sleep")
        val guard = guard(turn)
        assertEquals("", guard.shown(turn.reply))
        assertTrue(guard.isBlocked)
        assertEquals("Enjoy it!\n\n${UnexecutedDataChange.REMOVE.honestReply}", guard.honest(turn.reply))
        guard.restart()
        assertEquals("Enjoy", guard.shown("Enjoy"))
    }

    @Test
    fun `long and odd texts take linear time`() {
        val texts = listOf("so ".repeat(8000), "i've ".repeat(8000), "your list ".repeat(4000), "remove ".repeat(6000), "\"".repeat(20000), " ".repeat(20000), "i've removed the ".repeat(2000), "….,".repeat(8000), "a".repeat(30000), "no, ".repeat(8000), "delete that ".repeat(4000))
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(20)) {
            for (text in texts) {
                removalAsked(text, text)
                userAskedForDataChange(text, "Your alarm is set for 6.")
                for (asked in RemovalAsked.entries) shown(Turn("cancel my alarm", text)).also { claimsRemoval(text, asked) }
            }
        }
    }
}
