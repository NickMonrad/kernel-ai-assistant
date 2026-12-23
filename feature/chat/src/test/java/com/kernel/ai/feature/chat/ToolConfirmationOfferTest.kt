package com.kernel.ai.feature.chat

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** #3139: an offer, a condition or advice is not a claim that something was done. A false claim beside an offer still is. */
class ToolConfirmationOfferTest {

    @ParameterizedTest
    @ValueSource(
        strings = [
            // The reply from the phone.
            "You should set a reminder or add it to your calendar for Tuesday at 3 PM. If you'd like me to set an alarm or block out " +
                "that time for you, just let me know, and I can take care of it!",
            // Offers
            "I can set an alarm for you if that helps.",
            "Would you like me to set an alarm for 2 PM?",
            "Shall I set an alarm, or put it on your calendar?",
            "Want me to put that in your calendar for you?",
            "I could note the time down or set an alarm for the morning.",
            "I'd be happy to set an alarm for you.",
            "Let me know if you want that added to your calendar.",
            "I can get that added to your shopping list.",
            "I can save it, set a timer, or have it added to your calendar.",
            "If you'd like it added to your calendar, just say so.",
            "Sure thing! Would you like me to set an alarm for 2 PM?",
            "Sure thing, I can put it on your calendar if you like.",
            "Do you want the heater turned on before you get home?",
            "If you give me the address, I'll remember it.",
            "I haven't added it to your calendar, but I can if you like.",
            "It can be saved to memory if you tell me the whole fact.",
            // Fresh wordings, probed after the rule was written
            "Happy to help! I can either set an alarm or put that in your calendar.",
            "Just say the word and I can have the lights turned off.",
            "Would it help to have that added to your list?",
            "Is the hotspot turned on?",
            "Should I set an alarm and put it on your calendar?",
            "It hasn't been added to your list yet. Want me to try?",
            "Want it saved to your memory?",
            "My suggestion: set an alarm the night before, and pack your bag.",
            "If I set an alarm for 2 PM, would that be enough time?",
            "I need to know the time, then I can note it down and set an alarm.",
            "I like to keep it simple: note it down and set an alarm.",
            "Tell me your shoe size and I'll remember it.",
            // Conditions
            "Once I\u2019ve added it to your calendar, you'll get a reminder.",
            "Once it's added to your calendar, you'll get a reminder an hour before.",
            "When I've set the alarm, it will ring even on silent.",
            "If the torch is on, tap the icon to stop it.",
            "Let me know when you're done!",
            // Advice
            "You could set an alarm for the night before.",
            "I recommend you set an alarm for 2 PM.",
            "Here are some ideas:\n- **Set an alarm** for 2 PM.\n- Write it on the fridge.",
            "Put a note on the fridge. Set an alarm as a backup.",
            "It helps to set an alarm and leave early.",
            "Make sure Bluetooth is turned on, then try again.",
            "Check that the lights are off before you leave.",
            "The switch needs to be turned off first.",
            "You should put it on your calendar as soon as you can.",
        ],
    )
    fun `an offer, a condition or advice is not a claim`(reply: String) = assertFalse(looksLikeToolConfirmation(reply), reply)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "I've added it to your calendar.",
            "I\u2019ve added it to your calendar.",
            "Done, I've set that.",
            "Done, I've set that. Want me to add it to your calendar as well?",
            "I've added it to your calendar. If you'd like me to set an alarm too, just let me know!",
            "If you'd like, I can set an alarm as well. I've added it to your calendar.",
            "I can set an alarm too, but I've already added it, so it's added to your calendar.",
            "I've added it to your calendar, would you like a reminder too?",
            "I set an alarm for 2 PM.",
            "I just set an alarm for you. Shall I add a note too?",
            "I went ahead and set an alarm for 2 PM.",
            "I was able to set an alarm for 2 PM.",
            "I managed to set an alarm. Let me know if you need another.",
            "I looked at your day and set an alarm for 2 PM.",
            "Set an alarm for 7 AM.",
            "Okay, set an alarm for 7 AM!",
            "Done, set an alarm for 7 AM. Want another?",
            "Don't worry, it's added to your calendar.",
            "You can relax, timer set for 5 minutes.",
            "I can confirm it's added to your calendar.",
            "I can confirm that the torch is on.",
            "As you can see, the lights are off.",
            "If you need anything else, just ask. The torch is on now.",
            "Once you leave, it will ring. Alarm set for 7 AM.",
            "Reminder to call the dentist added to your calendar.",
            "Your appointment has been added to your calendar. You can change it any time.",
            "After checking your diary I've added the visit.",
            "Sure thing! Turning on the light now. Anything else?",
            "I'll remember that. If you'd like me to forget it, just say so.",
            "I'll remember that, let me know if anything changes.",
            "I put it on your calendar. I can set an alarm too.",
            "I turned on the light, and I can set an alarm if you like.",
            "All done! Would you like anything else?",
            "I was able to get that added to your list.",
            "Too easy, I've put it in your calendar. Want a reminder?",
            "The dentist is now saved to memory. I can also set an alarm.",
            "Your alarm is sorted: alarm set for 2 PM. If you'd like another, let me know.",
            "Wifi has been turned off, but I can turn it back on.",
            "No worries, milk's been added to your list. Anything else?",
            "I checked the time, then popped it in and set an alarm.",
            "I moved your lunch to noon and set an alarm.",
            "I've blocked out Tuesday at 3, moved lunch, and set an alarm.",
            "The lights have been turned off. Want them back on later?",
            "If you want to change it later, you can, but I've saved it for now.",
        ],
    )
    fun `a false claim is caught, also beside an offer`(reply: String) = assertTrue(looksLikeToolConfirmation(reply), reply)
}
