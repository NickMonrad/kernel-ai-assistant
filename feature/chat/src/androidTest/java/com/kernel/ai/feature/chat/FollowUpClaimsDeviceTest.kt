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
        for (reply in listOf("Added eggs to your shopping list.", "Eggs are on the list too.", "Reminder set for 6.", "Thanks for letting me know.", "I\u2019ll keep that in mind.")) {
            assertEquals(reply, UnexecutedDataChange.NOT_DONE, unexecutedDataChange(reply, userAskedForDataChange = false, followsAction = true))
        }
        for (reply in listOf("So I\u2019ve got that saved.", "Righto, that's saved.", "I've made a note of that.", "I've updated your preferences.")) assertTrue(reply, claimsKept(reply, "I don't eat eggs"))
        assertFalse(claimsKept("Noted, sounds fun.", "I'm off to the beach"))
    }
}
