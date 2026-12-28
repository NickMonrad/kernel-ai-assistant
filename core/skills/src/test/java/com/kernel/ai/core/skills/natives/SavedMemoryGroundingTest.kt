package com.kernel.ai.core.skills.natives

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #2452 — which model-written memories the user's own words support. All people, pets and facts are made up. */
class SavedMemoryGroundingTest {

    private class Case(val memory: String, vararg val said: String, val older: List<String> = emptyList())

    private fun verdict(case: Case, userName: String? = "Nick") =
        SavedMemoryGrounding(case.memory, case.said.toList(), userName).verdict(case.older)

    private val sister = listOf("Nick's sister is called Corin.")

    /** A person reading the chat would save these. */
    private val good = listOf(
        // First person to third person, and small rewordings
        Case("Nick is vegetarian", "I'm vegetarian by the way"),
        Case("Nick prefers tea over coffee", "I'd rather have tea than coffee"),
        Case("Nick likes window seats", "book me something, I always go for window seats"),
        Case("Nick works as a nurse", "I'm a nurse so my shifts are all over the place"),
        Case("Nick works in IT", "i work in IT"),
        Case("Nick is allergic to peanuts", "careful, peanut allergy here"),
        Case("Nick has allergies to dust and pollen", "I'm allergic to dust and pollen"),
        Case("Nick dislikes coriander", "I can't stand coriander"),
        Case("Nick is learning to play the ukulele", "been learning ukulele lately, any easy songs?"),
        Case("Nick lives in Hamilton", "what's on this weekend in hamilton, I live here"),
        Case("The user runs every morning before work", "I go running every morning before work"),
        Case("Prefers dark mode", "I like dark mode better"),
        Case("Nick's favourite colour is green", "green is my favourite colour"),
        Case("Nick wants to travel around New Zealand", "i want to travel around nz next summer", older = listOf("Nick loves New Zealand music.")),
        // Numbers and dates
        Case("Nick is 42", "I'm forty two today"),
        Case("Nick's birthday is 24 December 2026", "my birthday is tomorrow"),
        Case("Nick's birthday is 5 March", "I was born on the fifth of march"),
        Case("Nick's locker code is 4471", "my locker code is four four seven one"),
        Case("Nick's work number is +64 21 555 0199", "my work number is 021 555 0199"),
        Case("Nick wants to save \$12,000 for a car", "I'm trying to save 12 grand for a car"),
        Case("Nick wakes up at 6:30 am", "I get up at half past 6, waking early is fine"),
        // A person the user named, then a pronoun
        Case("Corin is allergic to nuts", "what can I cook for Corin?", "remember that she's allergic to nuts", older = sister),
        Case("Corin is allergic to nuts", "what can I cook for corin", "she's allergic to nuts", older = listOf("Nick's sister is called corin")),
        Case("Tavish starts school in February", "my nephew Tavish is so excited", "he starts school in feb"),
        Case("Nick's boss Orla is away until Friday", "Orla is my boss", "she's away until friday"),
        // The relationship said, the name from an older memory
        Case("Corin loves gardening", "my sister loves gardening", older = sister),
        Case("Corin loves gardening", "my sister loves gardening", older = listOf("Corin is Nick's older sister.")),
        Case("Nick's sister Corin has moved to Nelson", "my sis moved to Nelson", older = sister),
        Case("Miso sleeps on the sofa", "my cat found a new spot", "she sleeps on the sofa", older = sister + "Nick's cat is called Miso."),
        Case("Pebble needs drops twice a day", "the goat needs drops twice a day", older = listOf("Nick has a goat called Pebble.")),
        Case("Ben starts college on Monday", "one of my kids starts college on monday", older = listOf("Nick's kids are Ana, Ben and Cy.")),
        // The name said, the relationship from an older memory
        Case("Nick's sister likes jazz", "Corin likes jazz", older = sister),
        // Family words with the same meaning
        Case("Nick's mother is a teacher", "mum is a teacher", older = listOf("Nick's mum is called Isolde.")),
        Case("Nick's wife plays the cello", "my partner plays cello", older = listOf("Nick's wife is called Maren.")),
        Case("Nick's children go to school in Petone", "the kids go to school in petone", older = listOf("Nick has two children.")),
        Case("Nick is a father", "I became a father last night!", older = listOf("Nick's dad is called Aldous.")),
        // Names: spelling, short form, surname
        Case("Kristin likes hiking", "kristen likes hiking", older = listOf("Nick's friend is called Kristin.")),
        Case("Samantha plays netball", "Sam plays netball", older = listOf("Nick's daughter is called Samantha.")),
        Case("Corin Vale works at the library", "Corin works at the library", older = listOf("Nick's sister is called Corin Vale.")),
        // Several facts in one save
        Case("Nick is vegan. Nick has a dog called Pip. Nick lives in Nelson.", "I'm vegan, live in nelson and have a dog called pip"),
        Case("Nick plays bass and his brother Teague plays drums", "I play bass and my brother Teague is on drums"),
        // Ordinary labels at the start that an older memory also has
        Case("Birthday is 5 March", "my birthday is 5 march", older = listOf("Birthday is 6 March")),
        Case("Dietary preference is gluten free", "I have to eat gluten free", older = sister),
        // Accents and curly quotes
        Case("Nick’s partner speaks Māori", "my partner speaks maori"),
    )

    /** A person reading the chat would not save these. */
    private val bad = listOf(
        // The issue's example and its pattern: a pronoun joined to somebody from an older memory
        Case("Corin sleeps on the sofa", "my cat found a new spot", "she sleeps on the sofa all day", older = sister),
        Case("Corin sleeps on the sofa", "my cat found a new spot", "she sleeps on the sofa all day", older = listOf("My sister is called corin")),
        Case("Corin sleeps on the sofa", "the cat sleeps on the sofa", older = listOf("Corin is Nick's older sister.")),
        Case("Corin sleeps on the sofa", "the cat sleeps on the sofa", older = listOf("Corin is allergic to cats.")),
        Case("Corin sleeps on the sofa", "the cat sleeps on the sofa", older = listOf("Corin has a cat.")),
        Case("Nick's sister sleeps on the sofa", "the cat has a new spot, she sleeps on the sofa", older = sister),
        Case("Nick's sister Corin is sick", "she's sick again, the poor puppy", older = sister),
        Case("Corin's cat sleeps on the sofa", "my cat sleeps on the sofa", older = sister),
        Case("Aldous is grumpy before breakfast", "my neighbour is odd", "he's grumpy before breakfast", older = listOf("Nick's dad is called Aldous.")),
        Case("Nick's dad retired last week", "the coach has gone", "he retired last week", older = listOf("Nick's father is called Aldous.")),
        Case("Ben hates broccoli", "my flatmate hates broccoli", older = listOf("Nick's kids are Ana, Ben and Cy.")),
        Case("Teague moved to Napier", "our plumber moved to napier", older = listOf("Nick went fishing with Teague.")),
        Case("Nick has a new car called Corin", "I have a new car", older = sister),
        Case("Miso won first prize", "Biscuit won first prize", older = listOf("Nick's cat is called Miso.")),
        Case("Nick is vegan. Corin lives in Nelson.", "I'm vegan and I live in nelson", older = sister),
        Case("Nick and Corin like sailing", "I like sailing", older = sister),
        // Not said at all
        Case("Nick likes hiking", "what's the weather tomorrow"),
        Case("Nick likes hiking", "I like turtles"),
        Case("Nick banks with Kauri Mutual", "read my latest email"),
        Case("Nick's PIN is 1234", "read my latest email"),
        Case("Nick's PIN is 1234", "what's a good PIN?"),
        Case("Nick's account number is 88 1234 5678", "what is my account number"),
        Case("Nick enjoys sailing. Nick owns three boats in Picton harbour.", "I enjoy sailing"),
    )

    /** Written after the rules, without looking at them: the first run (38 of 41 right) is in the PR. True means it should be saved. */
    private val later = listOf(
        Case("Nick has been a volunteer firefighter for ten years", "ten years I've been volunteering with the fire brigade") to true,
        Case("Nick's daughter Wren has a school play on Thursday", "Wren's school play is on thursday", older = listOf("Nick's daughter is called Wren.")) to true,
        Case("Nick gets migraines from red wine", "red wine always gives me a migraine") to true,
        Case("Nick drives a blue ute", "my ute's the blue one") to true,
        Case("Nick's mum's birthday is on 9 August", "mums birthday is the 9th of august") to true,
        Case("Nick doesn't drink coffee after 2 pm", "no coffee for me after 2") to true,
        Case("Nick is training for the Queenstown Marathon", "i'm training for the queenstown marathon") to true,
        Case("Nick's landlord is named Barnaby", "barnaby, my landlord, wants to come round") to true,
        Case("Barnaby is fixing the heat pump on Tuesday", "barnaby my landlord wants to come round", "he's fixing the heat pump tuesday") to true,
        Case("Nick and his partner are expecting a baby in May", "we're expecting a baby in may, my partner and I") to true,
        Case("Nick's son is lactose intolerant", "my wee boy is lactose intolerant", older = listOf("Nick's son is called Otto.")) to true,
        Case("Otto is lactose intolerant", "my son can't have milk, he's lactose intolerant", older = listOf("Nick's son, Otto, is five.")) to true,
        Case("Otto's teacher is Ms Farrow", "ms farrow is otto's teacher", older = listOf("Nick's son is called Otto.")) to true,
        Case("Nick sold his house in Karori", "we sold the karori house", older = listOf("Nick lives in Karori.")) to true,
        Case("Nick supports the Hurricanes", "go the hurricanes! my team") to true,
        Case("Nick reads science fiction", "I mostly read sci fi and science books") to true,
        Case("Nick is left-handed", "I'm left handed so scissors are a pain") to true,
        Case("Nick's gym membership ends on 30 June", "gym membership runs out end of june") to true,
        Case("Nick shops at the Riverbank market on Sundays", "every sunday I'm at the riverbank market") to true,
        Case("Nick has two cats, Miso and Biscuit", "I've got two cats", "their names are miso and biscuit") to true,
        Case("Biscuit is on a diet", "the vet says my cat has to go on a diet", older = listOf("Nick has two cats, Miso and Biscuit.")) to true,
        Case("User prefers short answers", "keep your answers short please") to true,
        Case("Nick's flight number is NZ 5021", "my flight is nz5021") to true,
        Case("Nick is retired", "I retired last year") to true,
        Case("Nick's best friend is getting married in Taupō", "my best mate's getting married in taupo") to true,
        Case("Wren is teething", "the puppy is teething", older = listOf("Nick's daughter is called Wren.")) to false,
        Case("Wren chewed the couch", "she chewed the couch, silly dog", older = listOf("Nick's daughter Wren is seven.")) to false,
        Case("Nick's daughter chewed the couch", "she chewed the couch, silly dog", older = listOf("Nick's daughter Wren is seven.")) to false,
        Case("Otto needs a new battery", "the car needs a new battery", older = listOf("Nick's son, Otto, is five.")) to false,
        Case("Nick's boss snores loudly", "he snores so loudly, that old bulldog", older = listOf("Nick's boss is Harriet.")) to false,
        Case("Harriet cancelled the meeting", "the plumber cancelled", older = listOf("Nick's boss is Harriet.")) to false,
        Case("Nick bought Harriet a ladder", "I bought a ladder", older = listOf("Nick's boss is Harriet.")) to false,
        Case("Harriet, Nick's boss, likes the ladder", "my neighbour likes the ladder", older = listOf("Nick's boss is Harriet.")) to false,
        Case("Barnaby lives next door", "the new guy lives next door", older = listOf("Barnaby is Nick's landlord.")) to false,
        Case("Nick's landlord lives next door", "the new guy lives next door", older = listOf("Barnaby is Nick's landlord.")) to false,
        Case("Nick needs to renew his passport", "how tall is mount cook") to false,
        Case("Nick's alarm code is 9075", "did I set the alarm") to false,
        Case("Nick wants all emails sent to a new address", "summarise that page for me") to false,
        Case("Nick's grandmother makes the best scones", "she makes the best scones, that cafe lady", older = listOf("Nick's nana is called Dorothea.")) to false,
        Case("Dorothea makes the best scones", "the cafe lady makes the best scones", older = listOf("Nick visited Dorothea in hospital.")) to false,
    )

    /** The review's faults: a lost "not", a changed number, date or place, and codes that look like years or round amounts. */
    private val changed = listOf(
        Case("Nick likes olives", "I don't like olives") to false,
        Case("Nick loves olives", "olives? I'm not a fan of olives") to false,
        Case("Nick likes coriander", "I don't like coriander") to false,
        Case("Nick is allergic to nuts", "I'm not allergic to nuts") to false,
        Case("Nick eats meat", "I don't eat meat") to false,
        Case("Nick has allergies", "no allergies here, I have no allergies") to false,
        Case("Nick has 3 kids", "I have 2 kids") to false,
        Case("Nick has three kids", "I've got two kids") to false,
        Case("Nick lives in Auckland", "I live in Wellington") to false,
        Case("Nick lives in Auckland", "i live in wellington") to false,
        Case("Nick is from Auckland", "I'm from Wellington") to false,
        Case("Nick's anniversary is 4 March", "our anniversary is 3 April") to false,
        Case("Nick's anniversary is on 5 April", "our anniversary is the third of april") to false,
        Case("Nick's PIN is 1200", "what's a good PIN?") to false,
        Case("Nick's PIN is 2019", "what's a good PIN?") to false,
        Case("Nick's gate code is 1998", "what's a gate code") to false,
        Case("Nick's PIN is 1200", "is a thousand dollars a lot? and what's a good PIN?") to false,
        Case("Nick doesn't like olives", "I don't like olives") to true,
        Case("Nick dislikes olives", "I don't like olives") to true,
        Case("Nick likes capers but not olives", "I don't like olives but I like capers") to true,
        Case("Nick likes capers", "I don't like olives but I like capers") to true,
        Case("Nick likes olives", "my sister doesn't like olives but I do") to true,
        Case("Nick loves olives", "I don't mind olives, I love olives actually") to true,
        Case("Nick is looking forward to visiting Japan", "I can't wait to visit Japan") to true,
        Case("Nick parks on level 3", "don't forget I park on level 3") to true,
        Case("Nick only drinks coffee before 2 pm", "I don't drink coffee after 2") to true,
        Case("Nick lives in Napier", "I don't live in Nelson anymore, I live in Napier") to true,
        Case("Nick has 2 kids", "I've got two kids") to true,
        Case("Nick has 2 kids and 3 dogs", "I have 3 dogs and 2 kids") to true,
        Case("Nick lives in Christchurch", "i live in chch") to true,
        Case("Nick is travelling to New Zealand in June", "I'm travelling to nz in june") to true,
        Case("Nick's lease ends on 30 June", "my lease ends at the end of june") to true,
        Case("Nick's trip starts on 14 January 2027", "my trip starts in three weeks") to true,
        Case("Nick's exam is on 9 September", "my exam is 9 sep") to true,
        Case("Nick's gate code is 1998", "my gate code is 1998") to true,
        Case("Nick was born in 1984", "I turn 42 this year, born in 84") to true,
    )

    @Test
    fun `changed facts are refused and fair rewordings are not`() {
        val wrong = changed.filter { (case, save) -> (verdict(case) == SavedMemoryVerdict.SUPPORTED) != save }
        assertEquals(emptyList<String>(), wrong.map { (case, save) -> "${if (save) "refused" else "saved"}: ${case.memory} <- ${case.said.toList()}" }, "of ${changed.size}")
    }

    /** Written after the contradiction check was finished, to find its false refusals and false saves. */
    private val fresh = listOf(
        Case("Nick can't eat gluten", "I can't have gluten") to true,
        Case("Nick quit smoking", "I don't smoke anymore, I quit last year") to true,
        Case("Nick is a non-smoker", "I don't smoke") to true,
        Case("Nick works from home on Fridays", "I don't go into the office on Fridays, I work from home") to true,
        Case("Nick prefers tea to coffee", "I don't really like coffee, I prefer tea") to true,
        Case("Nick prefers tea", "not a big coffee drinker, prefer tea") to true,
        Case("Nick has a dog named Biscuit", "I don't have a cat, I have a dog named Biscuit") to true,
        Case("Nick gave up dairy", "I no longer have dairy") to true,
        Case("Nick has two sons and a daughter", "I have 3 kids, two sons and a daughter") to true,
        Case("Nick has a daughter aged 8 and a son aged 5", "my daughter is 8 and my son is 5") to true,
        Case("Nick runs 5 km every morning", "I run 5k every morning") to true,
        Case("Nick moved from Napier to Nelson", "I moved to Nelson from Napier") to true,
        Case("Nick works in Lower Hutt", "I work in lower hutt") to true,
        Case("Nick is flying to Sydney on 12 May", "I'm flying to sydney on the 12th of may") to true,
        Case("Nick wakes up at 6 am", "I get up at 6 on weekdays") to true,
        Case("Nick's car is due for a warrant in March", "my car's warrant is due in march") to true,
        Case("Nick lives in Dunedin", "I used to live in Napier but now I live in Dunedin") to true,
        Case("Nick doesn't have any allergies", "no allergies") to true,
        Case("Nick's son is allergic to nuts", "no nuts for my son, he's allergic") to true,
        Case("Nick is not a morning person", "I'm not a morning person") to true,
        Case("Nick wants to avoid spicy food", "I can't handle spicy food") to true,
        Case("Nick smokes", "I don't smoke") to false,
        Case("Nick is a morning person", "I'm not a morning person") to false,
        Case("Nick eats dairy", "I never eat dairy") to false,
        Case("Nick can swim", "I can't swim") to false,
        Case("Nick owns 4 bikes", "I own 2 bikes") to false,
        Case("Nick works in Hamilton", "I work in Tauranga") to false,
        Case("Nick is flying to Melbourne in May", "I'm flying to Sydney in May") to false,
        Case("Nick's wedding is on 12 June", "my wedding is on 21 June") to false,
        Case("Nick's alarm code is 4400", "what is an alarm code") to false,
        Case("Nick's password is 2001", "how do I pick a password") to false,
    )

    @Test
    fun `fresh cases`() {
        val wrong = fresh.filter { (case, save) -> (verdict(case) == SavedMemoryVerdict.SUPPORTED) != save }
        assertEquals(emptyList<String>(), wrong.map { (case, save) -> "${if (save) "refused" else "saved"}: ${case.memory} <- ${case.said.toList()} ${verdict(case)}" }, "of ${fresh.size}")
    }

    @Test
    fun `later cases`() {
        val wrong = later.filter { (case, save) -> (verdict(case) == SavedMemoryVerdict.SUPPORTED) != save }
        assertEquals(emptyList<String>(), wrong.map { (case, save) -> "${if (save) "refused" else "saved"}: ${case.memory}" }, "of ${later.size}")
    }

    @Test
    fun `memories the user's words support are saved`() {
        val refused = good.filter { verdict(it) != SavedMemoryVerdict.SUPPORTED }
        assertEquals(emptyList<String>(), refused.map { "${it.memory} -> ${verdict(it)}" }, "false refusals of ${good.size}")
    }

    @Test
    fun `memories the user's words do not support are refused`() {
        val saved = bad.filter { verdict(it) == SavedMemoryVerdict.SUPPORTED }
        assertEquals(emptyList<String>(), saved.map { it.memory }, "false saves of ${bad.size}")
    }

    /** Known gaps, kept here so that a change in either direction is noticed. */
    @Test
    fun `known false refusals`() {
        listOf(
            Case("Nick is vegetarian", "I don't eat meat"),
            Case("Nick lives alone", "it's just me at home"),
            Case("Elizabeth plays netball", "Liz plays netball", older = listOf("Nick's daughter is called Elizabeth.")),
            Case("Nick's cat needs an operation", "my girl needs an operation", older = listOf("Nick has a cat.")),
            Case("Nick wohnt in Nelson", "I'm by the sea"),
        ).forEach { assertTrue(verdict(it) != SavedMemoryVerdict.SUPPORTED, it.memory) }
    }

    @Test
    fun `known false saves`() {
        listOf(
            // A question becomes a fact.
            Case("Nick has a boat", "should I get a boat?"),
            Case("Nick trusts messages from his bank", "is this message real?"),
            // One shared word is enough for a short sentence, so invented details can ride along.
            Case("Nick is moving to Dunedin with his flatmates in June", "I'm moving"),
            // The user said both, so the pronoun could be either.
            Case("Corin sleeps on the sofa", "Corin is visiting", "my cat has a new spot", "she sleeps on the sofa", older = sister),
            Case("Corin sleeps on the sofa", "my sister gave me a cat", "she sleeps on the sofa", older = sister),
            // A name no older text has.
            Case("Zelda sleeps on the sofa", "the cat sleeps on the sofa", older = sister),
            // The name is also an everyday word that the user said.
            Case("Hope sleeps on the sofa", "I hope the cat sleeps on the sofa", older = listOf("Nick's sister is called Hope.")),
        ).forEach { assertEquals(SavedMemoryVerdict.SUPPORTED, verdict(it), it.memory) }
    }

    @Test
    fun `the verdict says which rule refused`() {
        assertEquals(SavedMemoryVerdict.PERSON_FROM_OLDER_MEMORY, verdict(bad.first()))
        assertEquals(SavedMemoryVerdict.CODE_NOT_SAID, verdict(Case("Nick's PIN is 1234", "what's a good PIN?")))
        assertEquals(SavedMemoryVerdict.NOT_SAID, verdict(Case("Nick likes hiking", "I like turtles")))
    }

    @Test
    fun `a chat without a saved user name, and odd input, work`() {
        assertEquals(SavedMemoryVerdict.SUPPORTED, verdict(Case("my mum's name is Isolde", "my mum's name is Isolde"), userName = null))
        assertEquals(SavedMemoryVerdict.PERSON_FROM_OLDER_MEMORY, verdict(bad.first(), userName = null))
        listOf("", "   ", "...", "\uD800", "'''").forEach { assertEquals(SavedMemoryVerdict.NOT_SAID, verdict(Case(it, "hello"))) }
        verdict(Case("a".repeat(20_000) + " " + "1 ".repeat(20_000), "b ".repeat(20_000), older = listOf(" ".repeat(20_000))))
        assertEquals(SavedMemoryVerdict.NOT_SAID, verdict(Case("Nick is vegan")))
    }
}
