package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #2981, review round: four groups of sentences, written before the rules were changed. All values are made up. */
class UnaskedSecretsPatternsTest {

    private val router = QuickIntentRouter()

    private fun kept(said: String, memory: String) =
        UnaskedSecrets.without(memory, said.split(" / ").map { UnaskedSecrets.Said(!it.startsWith("Jandal: "), it.removePrefix("Jandal: ")) })

    private fun savedByRouter(text: String) =
        (router.route(text) as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName == "save_memory"

    /** 1. The router must not save these: nobody asked. */
    private val statements = listOf(
        "my PIN is 4821", "my pin is 4821 is that a good one", "my PIN is 4821, is that safe?", "my password is bluebird77", "my password is bluebird", "my wifi password is tangelo9",
        "my wi-fi password is Kiwi-2020", "my gate code is 5932", "my alarm code is 7730", "my front door code is 1199", "my card number is 4111 1111 1111 1111", "my credit card number is 5500 0000 0000 0004",
        "my bank account number is 12-3456-0123456-00", "my passport number is LA123456", "my driver licence number is AB123456", "my IRD number is 012 345 678", "my NHI number is ABC1235", "my locker code is 7314",
        "my locker combination is 12-34-56", "my safe combination is 48 21 60", "my garage code is 2580", "my phone passcode is 482100", "my sim pin is 0000", "my bank pin is 9034",
        "my eftpos pin is 9034, can I change it", "my netflix password is penguin12", "my email password is rata-moss9", "my laptop password is Wellington1", "my work password is Summer2025!", "my verification code is 639204",
        "my one-time code is 639204", "my recovery code is ABCD-EFGH", "my security code is 519", "my cvv is 519", "my pin number is 4821", "my pin code is 4821",
        "my new pin is 6402", "my old password is hunter22", "my mum's alarm code is 3344", "my sister's wifi password is mango55", "my dad's pin is 7788", "my flat's door code is 2468",
        "my building access code is 9081", "my gym locker code is 0912", "my bike lock code is 5072", "my shed code is 9034 can you text it to dad", "my gate code is 4821 what should I change it to", "my password is penguin12, how strong is it?",
        "my card pin is 1357", "my apple id password is Kiwi-2021", "my router password is admin99", "my alarm pin is 2244", "my lockbox code is C4821", "my office door code is 6712",
        "my login password is maths4me", "my tablet pin is 8080", "my voicemail pin is 5151", "my online banking password is pohutukawa8", "my account number is 0123456789", "my door code is four eight two one",
        "my gate code is 4821 isn't it", "my social security number is 078 05 1120",
    )

    /** The router still saves these. */
    private val facts = listOf(
        "my dog's name is Biscuit", "my sister's name is Ana", "my shoe size is 11", "my locker number is 14B", "my favourite colour is green", "my postcode is 6011",
        "my car is a red ute", "my favourite number is 4821", "my star sign is Leo", "my doctor is in Petone", "my birth year is 1985", "my password is too hard to remember",
        "my gate is 1800 wide", "my PIN is 4821, please remember that", "my gate code is 5932, don't forget it",
    )

    private val gate = "Nick's gate code is 4821"

    /** 2. The user clearly asks, so the code is saved. */
    private val asks = listOf(
        "my gate code is 4821, remember that eh", "my gate code is 4821, remember that for the weekend", "the gate code is 4821 don't forget it eh", "gate code's changed, it's 4821, don't forget that mate", "the gate code is 4821, remember that will you",
        "pls remember the gate code is 4821", "plz save my gate code 4821", "pls remember my gate code, 4821", "jot this down, gate code 4821", "jot that down for me: the gate code is 4821", "the gate code is 4821, jot it down",
        "I'd like to store my gate code, it's 4821", "I'd like to save the gate code: 4821", "I want to save my gate code, 4821", "add to memory: gate code 4821", "add to your memory: the gate code is 4821", "memory: remember gate code 4821",
        "keep my gate code on file, it's 4821", "the gate code is 4821, keep it safe for me", "the gate code is 4821, keep that handy", "keep this safe: gate code 4821", "the gate code is 4821, keep it on record", "update your memory, the gate code is 4821 now",
        "update your memory: gate code is 4821", "the gate code is 4821. Update your memory please", "the gate code is 4821 / Jandal: Want me to remember it? / go on then", "the gate code is 4821 / Jandal: Shall I save the gate code? / please do", "the gate code is 4821 / Jandal: Should I remember that for you? / sounds good",
        "the gate code is 4821 / Jandal: Do you want me to save that? / yes, that'd be great", "the gate code is 4821 / Jandal: Would you like me to keep the code? / aye go for it", "the gate code is 4821 / Jandal: Noted. / remember that for the weekend", "the gate code is 4821 / Jandal: Ok. / don't forget that eh",
        "the gate code is 4821 / Jandal: Ok. / jot that down", "the gate code is 4821 / Jandal: Ok. / keep that on file", "the gate code is 4821 / Jandal: Ok. / add that to your memory please mate", "the gate code is 4821 and the alarm is 7730, remember them", "the gate code is 4821 and the alarm code is 7730. Save them both",
        "save these for me: gate code 4821, alarm code 7730", "write this down, the gate code is 4821", "write that down please, it's the gate code, 4821", "the gate code is 4821, write it down somewhere", "can u remember the gate code is 4821", "could you please make a note that the gate code is 4821",
        "would you mind remembering the gate code? It's 4821", "I need you to hold onto the gate code, 4821", "please record my gate code as 4821", "log my gate code as 4821", "the gate code is 4821, please keep it for next time", "just save the gate code, it's 4821",
        "hey Jandal, new gate code to remember: 4821", "something to remember: the gate code is 4821", "remember the following: gate code 4821", "remember these details. Gate code: 4821.", "don't forget our gate code, it's 4821", "make sure you don't forget the gate code is 4821",
        "never forget that my gate code is 4821", "the gate code is 4821, store it away for later", "the gate code is 4821 so save it in case I need it", "the gate code is 4821, remember it until Sunday", "commit this to memory: gate code 4821", "bear in mind the gate code is 4821",
        "the gate code is 4821, keep that in mind for when I'm away", "let's save the gate code, 4821", "you should remember the gate code is 4821", "text Mum the gate code 4821, and remember it for me too", "the gate code is 4821, would you save that?",
        "gate code 4821, remember that aye", "my gate code is 4821, save that one for me", "can you hold on to this for me, gate code is 4821", "stash my gate code 4821 for later", "my gate code is 4821, make a note of it", "ok so the gate code is 4821, make sure you remember it",
        "the gate code is 4821 / Jandal: Want me to remember that? / yeah nah yeah do it", "the gate code is 4821 / Jandal: Would you like me to save it? / that'd be awesome", "the gate code is 4821 / Jandal: Shall I remember the gate code? / if you don't mind", "the gate code is 4821 / Jandal: Got it. / actually can you save that for me",
        "the gate code is 4821 / Jandal: Got it. / you should probably remember that", "the gate code is 4821 / Jandal: Got it. / pop that in your memory", "the gate code is 4821 / Jandal: Got it. / store it", "new gate code: 4821. please store", "I want you to know my gate code by heart, 4821", "gate code is 4821, remember this one because I always forget",
        "please remember that our gate code has changed to 4821", "remember our new gate code: 4821", "can you please try to remember the gate code 4821", "the gate code is 4821, and could you save it so I can ask you later", "remember for me: the gate code is 4821", "for future reference the gate code is 4821", "put the gate code 4821 in your memory", "save gate code 4821 thanks",
        "take note, the gate code is 4821", "don't lose this, gate code 4821", "the gate code is 4821, I'd like you to remember that", "the gate code is 4821 I need you to remember it", "I'll need the gate code later so remember it's 4821", "do me a favour and remember the gate code 4821", "are you able to remember the gate code? 4821", "hey can you store a gate code for me? It's 4821", "keep the gate code for me, 4821",
        "Remember these: PIN 7730, gate code 4821, alarm code 1199", "Can you remember a few things. My PIN is 7730. My gate code is 4821.", "the gate code is 4821 and I want it saved",
        "pls dont forget our gate code 4821",
        "gate code 4821 got it? remember it",
        "the gate code is 4821, add it to what you know about me",
        "can you save this gate code for me 4821",
        "I'd love it if you remembered the gate code, 4821",
        "store these details: gate code 4821",
        "the gate code is 4821 / Jandal: Want me to remember it for you? / yea why not",
        "the gate code is 4821 / Jandal: Should I store that? / please",
        "the gate code is 4821 / Jandal: Do you want me to keep a note of the gate code? / yep all good",
        "the gate code is 4821 / Jandal: Cool. / can you keep a record of that",
        "the gate code is 4821 / Jandal: Cool. / save it for me will ya",
        "the gate code is 4821 / Jandal: Cool. / remember that number please",
        "the gate code is 4821 / Jandal: Cool. / hang on to that for me",
        "Gate code's 4821. Remember it for when I ask.",
        "I'm giving you the gate code to remember, 4821",
        "make a mental note, gate code is 4821",
        "gate code is 4821 remember that bro",
        "would you be able to save the gate code 4821",
        "it would be good if you could remember the gate code is 4821",
        "quick one, save the gate code 4821",
        "please keep a note that the gate code is 4821",
        "keep track of the gate code for me: 4821",
        "the gate code is 4821, save",
        "the gate code is 4821. Save it, and text it to Mum",
        "remember, the gate code is 4821",
        "store the following - gate code 4821",
        "I keep forgetting the gate code 4821, please remember it for me",
        "the gate code is 4821 now, remember that instead",
        "the gate code was changed to 4821, update that in your memory",
        "my gate code is 4821 and you need to remember it",
    )

    private val pin = "Nick's PIN is 7730"

    /** 3. The request is about something else, so [memory] is not saved. */
    private val unrelated = listOf(
        "the gate code is 4821, text it to Mum / Jandal: Done. Want me to save her number? / yes" to gate,
        "the gate code is 4821 and what's a good pancake recipe / Jandal: Whisk flour, milk and eggs, then fry. Want me to save the recipe? / yes please" to gate,
        "my gate code is 4821. How do I cook rice? / Jandal: Rinse it, add two cups of water and simmer for twelve minutes. / save that" to gate,
        "the gate code is 4821. What's the capital of Peru? / Jandal: The capital of Peru is Lima. / remember that" to gate,
        "text dad the gate code 4821, also when is Easter / Jandal: Easter Sunday is on 28 March 2027. / save that" to gate,
        "the gate code is 4821 / Jandal: Shall I remember that you have a gate? / yes" to gate,
        "the gate code is 4821, Mum's vegan / Jandal: Want me to remember that Mum is vegan? / yes please" to gate,
        "the gate code is 4821 / Jandal: Do you want a reminder to change it? / yes" to gate,
        "the gate code is 4821 / Jandal: Shall I text it to Mum? / go on then" to gate,
        "the gate code is 4821 / Jandal: Want me to note the plumber's address? / sure" to gate,
        "the front gate code is 4821 and the back gate code is 5932 / Jandal: Ok. / save the back gate code" to "The front gate code is 4821",
        "the front gate code is 4821. The back gate code is 5932. Save the back gate code." to "The front gate code is 4821",
        "my PIN is 7730 and my gate code is 4821, remember the gate code" to pin,
        "my gate code is 4821 and my PIN is 7730. Save my PIN please." to gate,
        "my PIN is 7730 / Jandal: Ok. / my gate code is 4821, remember that" to pin,
        "my PIN is 7730 / Jandal: Ok. / remember my gate code is 4821" to pin,
        "Mum's alarm code is 7730 and Dad's alarm code is 4821 / Jandal: Ok. / save Dad's alarm code" to "Mum's alarm code is 7730",
        "the wifi password is tangelo9 and the gate code is 4821 / Jandal: Got it. / save the wifi password" to gate,
        "the wifi password is tangelo9 and the gate code is 4821 / Jandal: Got it. / save the gate code" to "The wifi password is tangelo9",
        "the gate code is 4821, text it to Mum so she can save it in her phone" to gate,
        "send Dad the gate code 4821 and tell him to remember it" to gate,
        "the gate code is 4821, ask Mum to write it down" to gate,
        "the gate code is 4821 / Jandal: Sent. / save that photo" to gate,
        "the gate code is 4821 / Jandal: Sent. / save that song to my playlist" to gate,
        "the gate code is 4821 / Jandal: Sent. / remember that Mum likes tulips" to gate,
        "the gate code is 4821 / Jandal: Sent. / remember that we're out of milk" to gate,
        "the gate code is 4821 / Jandal: Sent. / don't forget to water the plants" to gate,
        "the gate code is 4821 / Jandal: Sent. / remember to call the plumber" to gate,
        "the gate code is 4821 / Jandal: Sent. / remember my shoe size is 11" to gate,
        "the gate code is 4821 / Jandal: Sent. / save my shoe size, it's 11" to gate,
        "did you remember the gate code 4821?" to gate,
        "do you still remember that my gate code is 4821" to gate,
        "have you saved the gate code 4821" to gate,
        "I'll remember it myself, the gate code is 4821" to gate,
        "I can never remember my PIN 7730" to pin,
        "Dad can't remember the gate code, it's 4821" to gate,
        "I keep my PIN 7730 in my wallet, is that bad" to pin,
        "I wrote my PIN 7730 down, is that bad" to pin,
        "how do I save my PIN 7730 in the bank app" to pin,
        "don't remember my PIN, it's 7730" to pin,
        "no need to save this, but the gate code is 4821" to gate,
        "the gate code is 4821, please don't save that" to gate,
        "the gate code is 4821, forget it after" to gate,
        "remember to give Mum the gate code 4821" to gate,
        "remember to lock up, the gate code is 4821" to gate,
        "don't forget to text Mum the gate code 4821" to gate,
        "save me some time and text Mum the gate code 4821" to gate,
        "I want to save money, and the gate code is 4821 for the courier" to gate,
        "remember when the gate code was 4821" to gate,
        "keep the dog inside, the gate code is 4821 for the plumber" to gate,
        "keep it short: tell Mum the gate code is 4821" to gate,
        "make a note in my calendar for Friday, and text Mum the gate code 4821" to gate,
        "add milk to the list and text Mum the gate code 4821" to gate,
        "Remember that Mum is vegan. My gate code is 4821, is it a good one?" to gate,
        "Save my work address. The gate code is 4821, send it to Dad." to gate,
        "The gate code is 4821, send it to Dad. Remember that he's vegan." to gate,
        "The gate code is 4821, send it to Dad. Remember my work address is in Petone." to gate,
        "the gate code is 4821, text Mum / Jandal: Done. / what's the weather / Jandal: Fine, 18 degrees. Want me to remember your town? / yes" to gate,
        "the gate code is 4821, text Mum / Jandal: Done. / I like olives / Jandal: Nice. / remember that" to gate,
        "the gate code is 4821, text Mum / Jandal: Done. / my shoe size is 11 / Jandal: Shall I remember that? / yes" to gate,
        "I told Mum to remember the gate code, 4821" to gate,
        "is it safe to save my PIN 7730 on my phone?" to pin,
        "the gate code is 4821, text it to Mum / Jandal: Done. Shall I save this chat? / yes" to gate,
        "the gate code is 4821, and play some jazz / Jandal: Playing jazz. Want me to save this playlist? / sure" to gate,
        "text mum the gate code 4821 / Jandal: Sent. Should I note that you texted her? / ok" to gate,
        "the gate code is 4821 for the courier. Who won the rugby? / Jandal: The home side won 24 to 17. / save that" to gate,
        "gate code is 4821, tell the sitter / Jandal: Told them. / remember that the sitter comes at 6" to gate,
        "gate code is 4821, tell the sitter / Jandal: Told them. / save the sitter's number" to gate,
        "gate code is 4821, tell the sitter / Jandal: Told them. / remember that dinner is at 7" to gate,
        "the gate code is 4821, the sitter will remember it" to gate,
        "Dad wants to save the gate code 4821 in his phone" to gate,
        "the gate code is 4821 so I can remember it easily" to gate,
        "it's hard to remember the gate code 4821" to gate,
        "what's an easy way to remember the gate code 4821" to gate,
        "I forgot to save the gate code 4821" to gate,
        "I already saved the gate code 4821" to gate,
        "my neighbour noted the gate code 4821" to gate,
        "where can I store the gate code 4821 safely" to gate,
        "should I save the gate code 4821 in my contacts?" to gate,
        "the gate code is 4821. Remember the milk." to gate,
        "please remember my appointment on Friday. The gate code is 4821, send it to Dad" to gate,
        "note the date, and tell Dad the gate code is 4821" to gate,
        "save the file and text Dad the gate code 4821" to gate,
        "the gate code is 4821, text it to Dad / Jandal: Sent. Want me to remember Dad's birthday too? / yes please" to gate,
        "text Mum the gate code 4821. How long do eggs take? / Jandal: Soft eggs take six minutes, hard eggs take ten. / remember that" to gate,
        "the gate code is 4821 for Friday, remember to buy bread" to gate,
        "tell the cleaner the gate code is 4821 and that she should save it" to gate,
        "the gate code is 4821, Mum always forgets it" to gate,
        "I saved the gate code 4821 last week" to gate,
        "the gate code is 4821. Save the recipe from before." to gate,
        "gate code 4821 for the plumber. Remember that my sister is vegan." to gate,
        "the gate code is 4821 / Jandal: Ok. / save this song" to gate,
        "the gate code is 4821 / Jandal: Ok. / remember I'm away on Monday" to gate,
        "the gate code is 4821 / Jandal: Ok. / remember that my car is blue" to gate,
        "the gate code is 4821 / Jandal: Shall I set a timer? / yes" to gate,
        "the gate code is 4821 / Jandal: Want me to save the plumber's number? / go ahead" to gate,
        "my son can't remember the gate code 4821" to gate,
        "text the gate code 4821 to Dad and note the time" to gate,
        "is 4821 a gate code people remember easily" to gate,
        "who else remembers the gate code 4821" to gate,
        "store the milk in the fridge, the gate code is 4821 for Dad" to gate,
        "record a video, then text Mum the gate code 4821" to gate,
        "the alarm code is 7730, save it. The gate code is 4821, send it to Mum." to gate,
        "the gate code is 4821, can you tell Mum to remember it" to gate,
        "the gate code is 4821, please ask Dad to save it" to gate,
        "the gate code is 4821, could you remind my brother to write it down" to gate,
        "the gate code is 4821 / Jandal: Ok. / can you tell Mum she should save it" to gate,
        "can you tell Mum to save the gate code 4821" to gate,
    )

    private val birthYearPin = "my PIN is 1985, is that a bad one"
    private val street = "the gate code is 4821, text it to Mum"
    private val town = "the wifi password is Napier, text it to the flatmates"
    private val child = "my laptop password is Maisie, is that weak"

    /** 4. Facts that only share the value with the code, or only speak about a password. They stay whole. */
    private val sameValue = listOf(
        birthYearPin to "Nick was born in 1985", birthYearPin to "Nick's birth year is 1985", birthYearPin to "Nick's birthday is 14 May 1985", birthYearPin to "Nick's house was built in 1985", birthYearPin to "Nick's parents married in 1985", birthYearPin to "Nick drives a 1985 Corolla",
        birthYearPin to "Nick has lived in Nelson since 1985", birthYearPin to "Nick likes music from 1985", birthYearPin to "Nick's wine is a 1985 vintage", birthYearPin to "Nick's sister was born in 1985 too", birthYearPin to "Nick finished school before 1985", birthYearPin to "Nick has 1985 stamps in his collection",
        birthYearPin to "Nick paid 1985 dollars for his bike", birthYearPin to "Nick's club was founded in 1985", birthYearPin to "Nick's favourite film is from 1985",
        street to "Nick lives at 4821 Beach Road", street to "Nick's house number is 4821", street to "Nick's street number is 4821", street to "Nick's mother lives at 4821 Hill Street", street to "Nick works at 4821 Main Road", street to "Nick ran 4821 metres on Sunday",
        street to "Nick has 4821 photos", street to "Nick's bus is number 4821", street to "Nick's race number was 4821", street to "Nick's flight is NZ4821", street to "Nick's car has done 4821 km", street to "Nick's raffle ticket is 4821", street to "Nick's favourite number is 4821", street to "Nick earned 4821 points",
        street to "Nick's plot is 4821 square metres",
        town to "Nick lives in Napier", town to "Nick grew up in Napier", town to "Nick's mother moved to Napier", town to "Nick likes the beach in Napier", town to "Nick is flying to Napier on Friday", town to "Nick works in Napier", town to "Nick's sister teaches in Napier",
        town to "Nick wants to buy a house in Napier", town to "Nick's favourite town is Napier", town to "Nick's boat is in Napier", town to "Napier is Nick's home town", town to "Nick plays cricket in Napier", town to "Nick met his partner in Napier", town to "Nick's holiday is in Napier",
        child to "Nick's daughter is called Maisie", child to "Nick has a daughter, Maisie", child to "Maisie is allergic to nuts", child to "Maisie starts school in February", child to "Nick is taking Maisie to the zoo", child to "Nick's daughter Maisie likes horses", child to "Maisie turns six in May",
        child to "Nick's dog is called Maisie", child to "Nick picks up Maisie at three", child to "Maisie plays the violin", child to "Nick made a cake for Maisie", child to "Nick's wife and Maisie are in Nelson",
        "hi" to "Nick's password is easier to remember now", "hi" to "Nick's password is usually long", "hi" to "Nick's password is dad's idea", "hi" to "Nick thinks a password is better than a PIN", "hi" to "Nick's password is often rejected", "hi" to "The home security number is 09 555 0123",
        "hi" to "Nick's password is harder than Mum's",
    )

    /** Speech has no full stops: a "not", "how" or "when" of the sentence before does not cancel the request. */
    private val unpunctuated = listOf(
        "the old code doesn't work please remember the gate code is 4821", "the old one isn't right anymore can you remember the gate code is 4821", "i can't find my notes could you save the gate code 4821", "i never know what it is please save the gate code 4821",
        "i don't know how the keypad works please remember the gate code is 4821", "mum won't be home remember the gate code is 4821", "i'll be away on friday please remember the gate code is 4821", "the courier did not come yesterday can you please remember the gate code is 4821",
        "i can not get in without it please remember the gate code is 4821", "you know how forgetful i am please remember the gate code is 4821", "tell me when the bus goes please remember the gate code is 4821",
        "it doesn't open with the old one don't forget the gate code is 4821", "i will be late tonight remember my gate code is 4821", "the old code never worked would you remember the gate code is 4821", "dad couldn't get in last night can you save the gate code 4821 for me",
        "it's not the same as last year please note the gate code is 4821", "there's no need to hurry please remember the gate code is 4821", "i cannot keep numbers in my head so please remember the gate code is 4821", "did you see the rugby please remember the gate code is 4821",
        "the gate code is 4821 i can never remember it please save it", "the gate code is 4821 i don't want to lose it can you remember it", "the gate code is 4821 not the old one please remember that", "the gate code is 4821 i won't remember it so save it for me",
        "the gate code is 4821 that's how you get in remember that", "the gate code is 4821 i don't have a pen can you remember it for me", "that isn't the code anymore remember the gate code is 4821", "i used to use the other one please remember the gate code is 4821",
        "text mum i'm not coming please remember the gate code is 4821", "the lock wasn't working when i tried it save my gate code 4821",
        "text mum i'm late remember the gate code is 4821", "tell dad i can't come remember the gate code is 4821",
        "the old one will break remember the gate code is 4821", "the neighbour could come over save my gate code 4821", "i did not write it down please save the gate code 4821",
        "don't you forget the gate code is 4821", "don't you ever forget my gate code 4821", "the gate code is 4821 don't you forget it", "i want you to know the gate code is 4821", "i want you to learn my gate code 4821", "i'd like you to know my gate code is 4821",
    )

    /** Here the words directly before the verb do cancel it, or someone else does the remembering. */
    private val cancelled = listOf(
        // #3162: the "don't" or "never" is in the same clause, so the request is not clear.
        "i don't know why they changed it just remember the gate code is 4821",
        "ask mum why she never calls remember the gate code is 4821",
        "when i get home i never have my phone just remember the gate code is 4821",
        "please don't remember the gate code 4821", "please never save the gate code 4821", "can you not save the gate code 4821", "you don't need to remember the gate code 4821", "you don't have to save the gate code 4821", "there's no need to remember the gate code 4821",
        "i don't want you to remember the gate code 4821", "i can never remember the gate code 4821", "i can't remember the gate code is it 4821", "i'll just remember the gate code 4821 myself", "i will remember the gate code 4821", "how can i remember the gate code 4821",
        "how do i best remember the gate code 4821", "how can you remember the gate code 4821", "when did you save the gate code 4821", "did you already save the gate code 4821", "do you still remember the gate code 4821", "why did you save the gate code 4821",
        "please tell mum to save the gate code 4821", "can you ask dad to remember the gate code 4821", "will mum remember the gate code 4821", "can dad remember the gate code 4821", "the plumber can save the gate code 4821", "she might not remember the gate code 4821",
        "the gate code is 4821 please don't save it", "the gate code is 4821 no need to remember it", "the gate code is 4821 i can remember it", "the gate code is 4821 he will never remember it", "the gate code is 4821 so i can easily remember it", "tell him to please remember the gate code 4821",
        "the gate code at the record store is 4821", "the gate code for the store is 4821",
    )

    private val spokenDigits = listOf(
        "my PIN is triple zero one" to "Nick's PIN is 0001", "my PIN is double four two one" to "Nick's PIN is 4421", "the gate code is four double eight one" to "The gate code is 4881", "the gate code is double 4 double 7" to "The gate code is 4477",
        "my PIN is triple zero one" to "Nick's PIN is triple zero one",
    )

    @Test
    fun `a negation in the sentence before does not cancel a request`() {
        assertEquals(emptyList<String>(), check("5 unpunctuated", unpunctuated) { kept(it, gate) == gate })
    }

    @Test
    fun `a negation or question directly before the verb cancels it`() {
        assertEquals(emptyList<String>(), check("5 cancelled", cancelled) { kept(it, gate).isEmpty() })
    }

    @Test
    fun `double and triple digits are a code`() {
        assertEquals(emptyList<Any>(), check("5 digits", spokenDigits) { (said, memory) -> kept(said, memory).isEmpty() && !savedByRouter(said) })
        assertEquals("Nick has a double garage", kept("i have a double garage", "Nick has a double garage"))
    }

    private fun <T> check(name: String, cases: List<T>, isRight: (T) -> Boolean): List<T> =
        cases.filterNot(isRight).also { println("#2981 $name: ${it.size} wrong of ${cases.size}") }

    @Test
    fun `the router saves no unasked secret and still saves other facts`() {
        assertEquals(emptyList<String>(), check("1 router statements", statements) { !savedByRouter(it) } + check("1 router facts", facts, ::savedByRouter))
    }

    @Test
    fun `a clear request saves the code`() {
        assertEquals(emptyList<String>(), check("2 asked", asks) { kept(it, gate) == gate })
    }

    @Test
    fun `a request about something else does not save the code`() {
        assertEquals(emptyList<Any>(), check("3 unrelated requests", unrelated) { (said, memory) -> kept(said, memory).isEmpty() })
    }

    @Test
    fun `a fact that shares its value with a code stays`() {
        assertEquals(emptyList<Any>(), check("4 same value", sameValue) { (said, memory) -> kept(said, memory) == memory })
    }
}
