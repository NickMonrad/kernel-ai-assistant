package com.kernel.ai.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** #3422 on device: the patterns for a follow-up and its claims, compiled and run on the Android regex engine (ICU), see #1968. */
@RunWith(AndroidJUnit4::class)
class FollowUpClaimsDeviceTest {

    @Test
    fun everyPatternRuns() {
        for (said in listOf("And eggs too", "can you put butter on there too?", "Cancel the pasta one")) assertTrue(said, asksForMoreOfAction(said))
        for (said in listOf("and how are you?", "cheers mate", "I\u2019m allergic to eggs too")) assertFalse(said, asksForMoreOfAction(said))
        val eggs = TurnTalk("And eggs too", before = "Add milk to my shopping list", followsAction = true)
        for (reply in listOf("Added eggs to your shopping list.", "Eggs are on the list too.", "Thanks for letting me know.", "I\u2019ll keep that in mind.", "So I\u2019ve got that saved.")) {
            assertEquals(reply, UnexecutedDataChange.NOT_DONE, unexecutedDataChange(reply, userAskedForDataChange = false, talk = eggs))
        }
        for (reply in listOf("Milk is on your shopping list. Want eggs too?", "I\u2019ve got your peanut allergy noted.", "I've made a note of the chords for you.", "I've updated your profile text.")) {
            assertEquals(reply, null, unexecutedDataChange(reply, userAskedForDataChange = false, talk = eggs))
        }
        val told = TurnTalk("I don't eat eggs")
        for (reply in listOf("So I\u2019ve got that saved.", "Righto, that's saved.", "I've made a note of that.", "I've updated your preferences.")) assertTrue(reply, told.claimsKept(reply))
        assertFalse(told.claimsKept("Noted, sounds fun."))
        for (said in listOf("cheers", "sweet as, bye!")) assertFalse(said, TurnTalk(said).claimsKept("I've got that saved."))
        assertEquals("Try a curry.", replyAfterUnsaved("I've updated your preferences. Try a curry.", ""))
    }
}
