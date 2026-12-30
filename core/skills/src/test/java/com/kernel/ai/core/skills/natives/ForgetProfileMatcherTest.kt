package com.kernel.ai.core.skills.natives

import com.kernel.ai.core.memory.profile.ProfileText
import com.kernel.ai.core.memory.profile.UserProfileYaml
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** #3009: which profile sentences a forget may remove, and what goes from the parsed profile. The facts are made up. */
class ForgetProfileMatcherTest {
    private val nick = ForgetUserName("Nick")

    private fun removes(fact: String, profile: String) = ForgetProfileMatcher.sentencesSaying(profile, listOf(fact), nick)

    @Test
    fun `a sentence that says just the fact goes, in the user's or the memory's words`() {
        val cases = listOf(
            "my dog is called Biscuit" to "I have a dog called Biscuit.",
            "Nick's dog is called Biscuit" to "My dog's name is Biscuit",
            "The user has a dog named Biscuit" to "I've got a dog called Biscuit!",
            "I live in Dunedin" to "I live in Dunedin",
            "User lives in Dunedin" to "I live in Dunedin.",
            "I live in Dunedin" to "Nick lives in Dunedin.",
            "Nick is allergic to peanuts" to "I’m allergic to peanuts.",
            "Nick doesn't eat pork" to "I don't eat pork",
            "that I'm a vegetarian" to "I am a vegetarian.",
            "Tama owes me money" to "Tama owes me money",
            "my boss's wife is Ana" to "My boss's wife is Ana.",
            "I'm diabetic" to "About me:\n- I'm diabetic",
            "I'm diabetic" to "My flatmate:\nI like tea.\n\nAbout me:\n\nI'm diabetic.",
            "I live in Dunedin" to "I live in Dunedin\nI like jazz",
            "I live in Dunedin" to "Allergic to nuts\nI live in Dunedin",
        )
        assertEquals(emptyList<Any>(), cases.filter { (fact, profile) -> removes(fact, profile).size != 1 })
    }

    @Test
    fun `anything else stays`() {
        val cases = listOf(
            // The rows of the third review of #2954.
            "I'm allergic to peanuts" to "My son is four. Allergic to peanuts.",
            "I'm allergic to peanuts" to "Allergic to peanuts (my son)",
            "I'm diabetic" to "My mum is 80. Is diabetic.",
            "I live in Dunedin" to "I live in Dunedin if the job comes through",
            "I live in Dunedin" to "Do I live in Dunedin? No",
            "I'm a vegetarian" to "I am about to be a vegetarian",
            "my boss's wife is Ana" to "My wife's boss is Ana",
            "Tama owes me money" to "I owe Tama money",
            "I like tea" to "You like tea",
            "I like tea" to "I like tea and coffee",
            // Someone else, the opposite, another time.
            "I live in Dunedin" to "My mum lives in Dunedin",
            "I live in Dunedin" to "She lives in Dunedin. I like that.",
            "I'm allergic to peanuts" to "I'm not allergic to peanuts",
            "I don't eat pork" to "I eat pork",
            "I like tea" to "I hate tea",
            "I live in Dunedin" to "I lived in Dunedin",
            "I live in Dunedin" to "I used to live in Dunedin",
            "I live in Dunedin" to "We live in Dunedin",
            "I'm a nurse" to "I have a nurse",
            "I live in Dunedin" to "I live in Dunedin, New Zealand",
            // Someone else's words.
            "I live in Dunedin" to "My flatmate's intro:\nI live in Dunedin.\nI like tea.",
            "I live in Dunedin" to "My flatmate says: hi. I live in Dunedin.",
            "I live in Dunedin" to "My flatmate says \"Hi. I live in Dunedin. Bye.\"",
            "I live in Dunedin" to "I live in Dunedin?",
            // Too little to be sure.
            "my dog" to "My dog.",
            "my dog is called Biscuit" to "",
            // The text goes on: the next line, or after a short form.
            "I live in Dunedin" to "I live in Dunedin\nbut I'm moving to Napier",
            "I work at Smith Co" to "I work at Smith Co. in Invercargill",
            "I start work at 6 a.m" to "I start work at 6 a.m. on Mondays",
            // A heading holds after an empty line, until the next one.
            "my dog is called Biscuit" to "My flatmate wrote this:\n\nI have a dog called Biscuit.",
            "my dog is called Biscuit" to "# My flatmate\n\nI like jazz.\n\nI have a dog called Biscuit.",
            "my dog is called Biscuit" to "**My flatmate**\nI have a dog called Biscuit.",
            "I like tea" to "Things my sister says\n\n- I like tea",
            "I like tea" to "Pretend that\nI like tea.",
            "I like tea" to "Brother\n- I like jazz\n- I like tea",
            "I like tea" to "My flatmate\n\nI like tea.",
            // The next sentence takes it back.
            "I have a cat" to "I have a cat. Had, I mean.",
            "I live in Dunedin" to "I live in Dunedin\n(mostly)",
            "my dog is called Biscuit" to "I have a dog called Biscuit. Not any more.",
            "I live in Dunedin" to "I live in Dunedin.\n\nThat was last year.",
            "I'm a vegetarian" to "I'm a vegetarian. Well, most days.",
            "I'm a vegetarian" to "I'm a vegetarian. I don't do that any more.",
        )
        assertEquals(emptyList<Any>(), cases.filter { (fact, profile) -> removes(fact, profile).isNotEmpty() })
    }

    private fun structureAfter(structure: UserProfileYaml, text: String, vararg removed: String) =
        ForgetProfileMatcher.edit(text, ProfileText.sentences(text).filter { it.text in removed }, nick).structure(structure)

    @Test
    fun `the same sentence under another heading stays`() {
        val profile = "I have a dog called Biscuit.\n\nMy flatmate:\nI have a dog called Biscuit."
        val found = ForgetProfileMatcher.sentencesSaying(profile, listOf("my dog is called Biscuit"), nick)
        assertEquals(1, found.size)
        assertEquals("\nMy flatmate:\nI have a dog called Biscuit.", ForgetProfileMatcher.edit(profile, found, nick).newText)
    }

    @Test
    fun `the reply says that the profile may still mention it when only the words are there`() {
        fun may(fact: String, profile: String) = ForgetProfileMatcher.mayMention(profile, listOf(fact), nick)
        val mentions = listOf(
            "I live in Gore" to "Location: Gore", "I like tea" to "I like tea & biscuits", "I like tea" to "Drinks: tea/coffee",
            "I like tea" to "I like tea I like jazz", "my dog is called Biscuit" to "Biscuit needs insulin at 6.",
            "my dog is called Biscuit" to "Pets: dog (Biscuit)",
        )
        assertEquals(emptyList<Any>(), mentions.filterNot { may(it.first, it.second) })
        val not = listOf("I live in Gore" to "I live in Napier.", "I like tea" to "I like jazz.", "my dog is called Biscuit" to "I have a dog.")
        assertEquals(emptyList<Any>(), not.filter { may(it.first, it.second) })
    }

    @Test
    fun `the structure loses the fact however it was reworded, and nothing else`() {
        val text = "I'm Nick. I have a dog called Biscuit. I live in Dunedin. I like jazz. My sister has a cat."
        val before = UserProfileYaml(
            name = "Nick", location = "Dunedin", environment = listOf("Pixel phone"),
            context = listOf("Has a dog named Biscuit", "dog: Biscuit", "sister has a cat"), rules = listOf("I like jazz"),
        )
        assertEquals(
            before.copy(context = listOf("sister has a cat")),
            structureAfter(before, text, "I have a dog called Biscuit."),
        )
        assertEquals(before.copy(location = null), structureAfter(before, text, "I live in Dunedin."))
        assertEquals(before.copy(rules = emptyList()), structureAfter(before, text, "I like jazz."))
    }

    @Test
    fun `a value that another sentence also gives stays, but not a field that only the fact filled`() {
        val structure = UserProfileYaml(location = "Dunedin", facts = listOf("works in Dunedin", "lives in Dunedin"))
        assertEquals(
            UserProfileYaml(facts = listOf("works in Dunedin")),
            structureAfter(structure, "I live in Dunedin. I work in Dunedin.", "I live in Dunedin."),
        )
        val twice = UserProfileYaml(location = "Dunedin")
        assertEquals(twice, structureAfter(twice, "I love Dunedin. I live in Dunedin with Ana.", "I love Dunedin."))
    }

    @Test
    fun `when a value joined two facts, the lines of the text become the facts and the name stays`() {
        for (who in listOf("Māia", "Zoë", "Hēmi", "sam")) {
            val text = "i'm $who. I have a dog called Biscuit.\n\n- I live in Dunedin. I'm Catholic.\nI like jazz."
            val structure = UserProfileYaml(name = who, facts = listOf("Lives in Dunedin with a dog called Biscuit", "likes jazz"))
            val edit = ForgetProfileMatcher.edit(text, ProfileText.sentences(text).filter { "Biscuit" in it.text }, ForgetUserName(who))
            assertEquals(
                UserProfileYaml(name = who, facts = listOf("i'm $who.", "- I live in Dunedin. I'm Catholic.", "I like jazz.")),
                edit.structure(structure),
            )
        }
    }

    @Test
    fun `a forgotten name does not stay when the text becomes the facts`() {
        val text = "I'm Catholic. My name is Māia. I live in Gore."
        val structure = UserProfileYaml(name = "Māia", facts = listOf("Māia is her name and she lives in Gore", "name and home: Gore"))
        val removed = ProfileText.sentences(text).filter { "Māia" in it.text }
        assertEquals(null, ForgetProfileMatcher.edit(text, removed, ForgetUserName("Māia")).structure(structure).name)
        val twice = "My name is Māia. I'm Māia."
        val one = ProfileText.sentences(twice).take(1)
        assertEquals("Māia", ForgetProfileMatcher.edit(twice, one, ForgetUserName("Māia")).structure(structure).name)
    }

    @Test
    fun `a joined value keeps every other fact of the text`() {
        val joined = UserProfileYaml(facts = listOf("Lives in Dunedin with a dog called Biscuit", "likes jazz"))
        assertEquals(
            UserProfileYaml(facts = listOf("I live in Dunedin. I like jazz.")),
            structureAfter(joined, "I have a dog called Biscuit. I live in Dunedin. I like jazz.", "I have a dog called Biscuit."),
        )
    }

    @Test
    fun `the name goes only when the sentence that gives it goes`() {
        val structure = UserProfileYaml(name = "Nick", facts = listOf("likes jazz"))
        assertEquals(structure.copy(name = null), structureAfter(structure, "My name is Nick. I like jazz.", "My name is Nick."))
        assertEquals(structure.copy(facts = emptyList()), structureAfter(structure, "My name is Nick. I like jazz.", "I like jazz."))
    }
}
