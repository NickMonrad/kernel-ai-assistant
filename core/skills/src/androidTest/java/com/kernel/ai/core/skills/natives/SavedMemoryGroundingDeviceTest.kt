package com.kernel.ai.core.skills.natives

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.memory.entity.MessageEntity
import com.kernel.ai.core.memory.usecase.SummarySource.Statement
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** #2452 on device: the memory check's patterns, compiled and run on the Android regex engine (ICU), see #1968. */
@RunWith(AndroidJUnit4::class)
class SavedMemoryGroundingDeviceTest {

    private fun verdict(memory: String, vararg said: String) =
        SavedMemoryGrounding(memory, said.toList(), "Nick").verdict(listOf("Nick's sister is called Corin."))

    private fun kept(memory: String, said: String) = UnaskedSecrets.without(memory, listOf(UnaskedSecrets.Said(byUser = true, said)))

    @Test
    fun everyPatternRuns() {
        assertEquals(SavedMemoryVerdict.PERSON_FROM_OLDER_MEMORY, verdict("Corin sleeps on the sofa", "my cat is odd", "she sleeps on the sofa"))
        assertEquals(SavedMemoryVerdict.SUPPORTED, verdict("Corin loves gardening. Nick loves cooking.", "my sister loves gardening, I love cooking"))
        assertEquals(SavedMemoryVerdict.SUPPORTED, verdict("Nick’s partner speaks Māori", "my partner speaks maori"))
        assertEquals(SavedMemoryVerdict.CODE_NOT_SAID, verdict("Nick's PIN is 1234", "what's a good PIN?"))
        assertEquals(SavedMemoryVerdict.CODE_NOT_SAID, verdict("Nick's PIN is 2019", "what's a good PIN?"))
        assertEquals(SavedMemoryVerdict.CONTRADICTS_USER, verdict("Nick likes olives", "I don't like olives"))
        assertEquals(true, SaveRequest.isAsked("I don't eat meat, keep that in mind. What can I cook?", null))
        assertEquals(
            "The green tarp is in the garage",
            SaveThat.read("The user wants to save the information that the green tarp is in the garage.", "Nick").text,
        )
        assertEquals("The spare key is in the blue box", SaveThat.read("The user wants to save information about the spare key being in the blue box.", "Nick").text)
        assertEquals("the green tarp is in the garage", SaveThat.statement("btw the green tarp is in the garage"))
        assertEquals(true, SaveRequest.isSaveThat("righto save that"))
        assertEquals(true, SaveThat.holdsNoFact("How old is the oldest tree?"))
        assertEquals(false, SaveThat.holdsNoFact("Give me a recipe, I'm vegan"))
        assertEquals(false, SaveRequest.isForTheApp("yes, save that", "I can do that if you'd like."))
        assertEquals("You live in Nelson. Is that right?", SaveRequest.confirmed("yes", "Hi. You live in Nelson. Is that right?")?.text)
        assertEquals(SavedMemoryVerdict.SUPPORTED, verdict("Nick's trip is on 2026-12-24 and costs 1,500", "my trip is tomorrow"))
        assertEquals("", kept("Wi-Fi password: bluebird77", "the wi-fi password is bluebird77, text it to Mum"))
        assertEquals("", kept("Nick's recovery code is ABCD-EFGH", "don't save my recovery code:ABCD-EFGH"))
        assertEquals("", kept("Nick's bank account is 12-3456-0123456-00", "remember Mum is vegan and text her 12-3456-0123456-00"))
        assertEquals("The gate code is 4821", kept("The gate code is 4821", "don't let me forget the gate code is 4821"))
        assertEquals("The gate code is 4821", kept("The gate code is 4821", "the gate code is 4821, please remember"))
        assertEquals("The gate code is 4821", kept("The gate code is 4821", "the gate code is 4821, keep it on file for later"))
        assertEquals("The gate code is 4821", kept("The gate code is 4821", "the gate code is 4821 and I want it saved"))
        assertEquals("", kept("The gate code is 4821", "the gate code is 4821, can you tell Mum to save it"))
        assertEquals(true, KeepRequest.accepts("yea why not"))
        assertEquals("The gate code is 4821", kept("The gate code is 4821", "the old code doesn't work please remember the gate code is 4821"))
        assertEquals("", kept("The gate code is 4821", "you don't need to remember the gate code 4821"))
        assertEquals("", kept("Nick's PIN is 0001", "my PIN is triple zero one"))
        assertEquals(AskedFact.Reading.Unclear("she's allergic to nuts", needsName = true), AskedFact.read("btw she's allergic to nuts, so please keep that in mind"))
        assertEquals(AskedFact.Reading.Fact("I have got a cat"), AskedFact.read("Keep in mind that I've got a cat, thanks!"))
        assertEquals(AskedFact.Reading.Unclear(), AskedFact.read("she's a queen \uD83D\uDE02 keep that in mind"))
        assertEquals(AskedFact.Reading.Fact("The house has a leak"), AskedFact.read("Save this: this house has a leak"))
        assertEquals(AskedFact.Reading.NotAsked, AskedFact.read("Mum says keep that in mind"))
        // #2922
        fun said(text: String) = RequestTurns().statements(listOf(MessageEntity("m", "c", "user", text, null, 1L)))
        assertEquals(listOf(Statement("she's vegan", "add my sister to the list")), said("add my sister to the list she's vegan"))
        assertEquals(listOf(Statement("i start my new job tomorrow")), said("set an alarm for 5pm i start my new job tomorrow"))
        assertEquals(listOf(Statement("Play rehearsals start in May")), said("Turn on the lights. Play rehearsals start in May"))
        assertEquals(emptyList<Statement>(), said("I need you to text Sam I'm late"))
        assertEquals(false, RequestTurns.isOnlyRequest("Create a memory that I'm vegan"))
    }
}
