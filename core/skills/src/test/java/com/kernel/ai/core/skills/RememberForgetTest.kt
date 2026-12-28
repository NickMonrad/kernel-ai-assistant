package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration

/** #3134: a request to remember beside a request to forget, and a question after a request to forget. All facts are made up. */
class RememberForgetTest {

    private val router = QuickIntentRouter()

    /** What the user gets: "line" is the fixed "one at a time" reply; a save or a search shows its text. */
    private fun outcome(message: String): String = when (val result = router.route(message)) {
        is RouteResult.RegexMatch -> result.intent.params.let { it["content"] ?: it["query"] }?.let { "${result.intent.intentName}: $it" } ?: result.intent.intentName
        is RouteResult.NeedsSlot -> "asks ${result.intent.intentName}"
        is RouteResult.Clauses -> result.clauses.joinToString(" + ") { (it.result as? RouteResult.RegexMatch)?.intent?.intentName ?: "model" }
        is RouteResult.FallThrough ->
            if (ForgetWording.isJoined(message, result.frame == FallThroughFrame.UnsafeClauses, router::isDeviceCommand)) "line" else "model"
        is RouteResult.ClassifierMatch -> "model"
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Remember my gate code is 7719. Forget my shed code.", "Forget my shed code. Remember my gate code is 7719.",
            "Remember my gate code is 7719 and forget my shed code", "Forget my shed code and remember my gate code is 7719",
            "Remember my gate code is 7719. Forget Bubbles.", "Can you remember my gate code is 7719 and forget my shed code",
            "Remember that my gate code is 7719, then forget my shed code", "Forget my shed code, then remember that my gate code is 7719",
            "remember that my gate code is 7719 then forget my shed code", "Remember that my gate code is 7719 and forget my shed code",
            "Remember that my gate code is 7719. Forget my shed code.", "Remember that my gate code is 7719, and forget what I told you about my shed",
            "Remember that I'm vegetarian, then forget that I eat fish", "Remember that I like tea, then forget my shoe size",
            "Save that my gate code is 7719 and forget my shed code", "Save that my gate code is 7719. Forget my shed code.",
            "Forget my shed code and save that my gate code is 7719", "Forget that my shed code is 3302 and remember that my gate code is 7719",
            "Don't forget that my gate code is 7719 and forget my shed code", "Save to memory that my gate code is 7719 and forget my shed code",
            "Save that and forget my shed code", "Save that, then forget my shed code",
            "Remember he's called Max and forget that he's called Biscuit", "Remember that my dog is called Max, then forget my shed code",
            "Forget that I drive a Mazda and remember that I drive a Toyota", "Forget that I cook and remember Ana likes green",
            "Remember I get up late, then forget my keys", "Remember that I drive to work, then forget my car", "Remember that I work nights and then forget my shoe size",
            "Remember that my gate code is 7719 but forget my shed code", "Remember my gate code is 7719, but forget my shed code",
            "Forget my shed code but remember my gate code is 7719", "Remember that I'm vegetarian and also forget my shoe size",
            "My gate code is 7719. Forget my shed code.", "My gate code is 7719 and forget my shed code", "Hey Jandal, my gate code is 7719, then forget my shed code",
            "Remember when we went to Taupo and forget my shed code", "Forget my shed code. Do you know my gate code?",
            "Set a timer for 5 minutes and remember that my gate code is 7719 and forget my shed code",
            "Forget my shed code. Set a timer for 5 minutes.", "Forget my shed code, and set a timer for 5 minutes", "Forget my shed code. Forget my gate code.",
            "Forget my shed code. What's the weather?", "forget my shed code. what's the weather", "Forget my shed code. What is the capital of France?",
            "Forget that my shed code is 3302. How old is the moon?", "Forget I'm vegan. Is cheese ok for dinner?", "Forget my birthday. When is Easter?",
            // #3135: the fact is asked for without "remember" in front of it.
            "I'm vegan, keep that in mind. Forget my shed code.", "I'm vegan, keep that in mind and forget my shed code", "Isla is allergic to nuts, don't forget that. Forget that I like tea.",
            "The bins go out on Tuesday. Remember that. Then forget my old address.", "My sister lives in Nelson, make a note of that. Please forget my shoe size.", "I work nights, keep that in mind. Forget Bubbles.",
            "Keep in mind that I'm vegan. Forget my shed code.", "Forget my shed code. I'm vegan, keep that in mind.", "She's vegan, remember that. Forget my shed code.",
        ],
    )
    fun `two requests with a forget run neither and get the fixed line`(message: String) = assertEquals("line", outcome(message))

    @ParameterizedTest
    @CsvSource(
        delimiter = '|', quoteCharacter = '`',
        value = [
            // A fact in which someone forgets, or a name with the word.
            "Remember that I always forget my keys | save_memory: I always forget my keys",
            "Remember that I never forget a face | save_memory: I never forget a face",
            "Remember that Mum forgets her glasses | save_memory: Mum forgets her glasses",
            "Remember that I get tired and forget my keys | save_memory: I get tired and forget my keys",
            "Remember I get tired and forget my keys | save_memory: I get tired and forget my keys",
            "Can you remember I get tired and forget my keys | save_memory: I get tired and forget my keys",
            "Remember that when I'm late I rush, then forget my keys | save_memory: when I'm late I rush, then forget my keys",
            "Remember that I get tired and also forget my keys | save_memory: I get tired and also forget my keys",
            "Remember that I'm organised but forget my keys sometimes | save_memory: I'm organised but forget my keys sometimes",
            "Remember that Mum wants me to relax and forget Dave | save_memory: Mum wants me to relax and forget Dave",
            "Remember that Mum wants me to relax, then forget Dave | save_memory: Mum wants me to relax, then forget Dave",
            "Remember Mum wants me to relax and forget Dave | model",
            "Mum wants me to relax and forget Dave | model",
            "Remember Mum is keen for me to relax and forget Dave | model",
            "Remember that Mum is keen for us to relax and forget Dave | save_memory: Mum is keen for us to relax and forget Dave",
            "My plan is to move on and forget my ex | save_memory: My plan is to move on and forget my ex",
            "My mum is old and forgets her keys | save_memory: My mum is old and forgets her keys",
            "Remember that I'm old and forget my glasses | save_memory: I'm old and forget my glasses",
            "Remember that Dad tends to panic and forget his pills | save_memory: Dad tends to panic and forget his pills",
            "Remember that my kids get distracted and forget their lunch | save_memory: my kids get distracted and forget their lunch",
            "Remember that if I'm stressed I drink coffee and forget my lunch | save_memory: if I'm stressed I drink coffee and forget my lunch",
            "Remember that Nana can't drive at night and might forget her glasses | save_memory: Nana can't drive at night and might forget her glasses",
            "Remember that Kiri said, forget my old number | save_memory: Kiri said, forget my old number",
            "Remember that the coach says no phones and forget my excuses | save_memory: the coach says no phones and forget my excuses",
            "Remember that my dog is called Forget Me Not | save_memory: my dog is called Forget Me Not",
            "Remember that my favourite film is Forget Paris | save_memory: my favourite film is Forget Paris",
            "Remember that my favourite band is Live, Laugh, Forget Paris | save_memory: my favourite band is Live, Laugh, Forget Paris",
            "Remember that Dr. Forget is my dentist | save_memory: Dr. Forget is my dentist",
            "I get tired and forget my keys, keep that in mind | model",
            "I always forget my keys. Keep that in mind. | model",
            "I'm vegan, keep that in mind. I forget things. | model",
            "Mum wants me to relax and forget Dave, keep that in mind | model",
            // One save, with words about that save.
            "Remember that my gate code is 7719 and don't forget it | save_memory: my gate code is 7719 and don't forget it",
            "Remember that my gate code is 7719. Don't forget it. | save_memory: my gate code is 7719. Don't forget it",
            "Remember my gate code is 7719. Don't forget it. | save_memory: my gate code is 7719",
            "Save that my gate code is 7719 and don't forget it | save_memory: my gate code is 7719 and don't forget it",
            "Save that and don't forget it | save_memory: and don't forget it",
            "Remember that my gate code is 7719, forget the old one | save_memory: my gate code is 7719, forget the old one",
            // One save.
            "Remember that my car is a Mazda and my bike is a Trek | save_memory: my car is a Mazda and my bike is a Trek",
            "Remember that Isla is allergic to nuts and dairy | save_memory: Isla is allergic to nuts and dairy",
            "Remember my gate code is 7719 | save_memory: my gate code is 7719",
            // Tasks and commands.
            "Remember to forget my ex | add_to_list",
            "Remember to forget about work on Saturday | asks add_reminder",
            "Don't forget to buy milk | add_to_list",
            "Don't forget my appointment at 3pm tomorrow | add_reminder",
            "Remind me to not forget my keys | asks add_reminder",
            "Remind me to call Mum and forget my worries | asks add_reminder",
            "Remember my gate code is 7719 and set a timer for 5 minutes | save_memory + set_timer",
            "Remember my gate code is 7719. Set a timer for 5 minutes. | save_memory + set_timer",
            "Call 111. Forget my shed code. | make_call",
            "Forget my shed code. Can you call 111? | make_call",
            // One forget, with words about it.
            "Forget my dog | forget_memory: my dog",
            "Forget that my dog is called Biscuit | forget_memory: my dog is called Biscuit",
            "Forget my shed code. Is that ok? | forget_memory: my shed code",
            "Forget my shed code. Can you do that for me? | forget_memory: my shed code",
            "Forget my shed code. Is that done? | forget_memory: my shed code",
            "Forget my shed code. Can I change it later? | forget_memory: my shed code",
            "Forget my shed code. Can I tell you again later? | forget_memory: my shed code",
            "Forget my shed code. Is it gone forever? | forget_memory: my shed code",
            "Forget my shed code. Thanks. | forget_memory: my shed code",
            "Forget my shed code, please | forget_memory: my shed code",
            "Forget Bubbles. She was my fish. | forget_memory: Bubbles. She was my fish",
            "Forget my address. What a day. | forget_memory: my address. What a day",
            // More talk stays with the model, and never gets the fixed line.
            "Forget Auckland. What about Hamilton? | model",
            "Forget my budget, how much is a trip to Fiji | model",
            "Forget it. What's the weather? | model",
            "Forget that. What's the weather? | model",
            "Did you forget my birthday? | model",
            "Don't let me forget my keys | model",
            "What did I ask you to remember? | model",
            "Forget to lock up and I'm toast | model",
            "Forget that I meet people and remember names | model",
            "Forget that I cook and remember every recipe | model",
            "Forget that I travel and remember when it was cheap | model",
        ],
    )
    fun `ordinary sentences with remember or forget keep their route`(message: String, expected: String) = assertEquals(expected, outcome(message))

    @Test
    fun `long input does not stall the patterns`() {
        val long = listOf(
            "is a ".repeat(2000) + "and forget my shed code", ", and ".repeat(2000), " and then ".repeat(1000) + "forget my shed code",
            "my code is 7. " + "forget my x and ".repeat(500), "x".repeat(8000) + "'s ", " ".repeat(8000) + "forget my shed code",
            // 20,000 characters: spaces inside, sign-offs, polite words and the same request again and again.
            " ".repeat(20_000) + "forget my shed code", "forget my dog" + " ".repeat(20_000) + "x", "I told you" + " ".repeat(20_000) + "x and forget my dog now", "forget my dog" + " ta".repeat(6500),
            "ok, ".repeat(5000) + "don't forget it", "don't forget it" + " please".repeat(2800), "can you ".repeat(2500) + "remember that", "I'm vegan, keep that in mind. ".repeat(660) + "Forget my shed code.",
        )
        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            long.forEach { ForgetWording.isHeldInSave(it); ForgetWording.isHabit("remember $it"); ForgetWording.questionBeside("Forget my dog. $it?") }
            long.forEach { ForgetWording.isBesideKeptFact(it); RememberTurn.isAgain(it) }
        }
    }

    @Test
    fun `a run of spaces reads as one space, and a line break stays one`() {
        for (gap in listOf(" ", "   ", " \t ")) {
            assertTrue(ForgetWording.isHeldInSave("my gate code is 7719,${gap}then${gap}forget${gap}my shed code"))
            assertTrue(ForgetWording.isHabit("remember${gap}I get tired${gap}and${gap}forget my keys"))
            assertTrue(ForgetWording.isBesideKeptFact("I'm vegan,${gap}keep that in mind.${gap}Forget my shed code."))
            assertEquals("my shed code", ForgetWording.read("forget${gap}my${gap}shed code${gap}mate")?.query)
        }
        for (gap in listOf("\n", "\n\n", " \n ")) assertEquals(ForgetWording.read("forget my shed code\nI like tea"), ForgetWording.read("forget my shed code${gap}I like tea"))
    }
}
