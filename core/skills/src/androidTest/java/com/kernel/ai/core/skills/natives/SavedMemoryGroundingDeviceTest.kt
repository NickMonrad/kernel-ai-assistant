package com.kernel.ai.core.skills.natives

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.memory.entity.MessageEntity
import org.json.JSONObject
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
        assertEquals("", kept("Nick's caravan code is 5160", "my caravan code is 5160"))
        assertEquals("", kept("The gate code is 7719", "the gate code is 7719, don't go and save it"))
        assertEquals("The gate code is 7719", kept("The gate code is 7719", "I don't have a pen can you remember the gate code is 7719"))
        assertEquals("My gate code is 7719.", UnaskedSecrets.withoutAsk("My gate code is 7719. Remember that."))
        assertEquals(AskedFact.Reading.Unclear("she's allergic to nuts", needsName = true), AskedFact.read("btw she's allergic to nuts, so please keep that in mind"))
        assertEquals(AskedFact.Reading.Fact("I have got a cat"), AskedFact.read("Keep in mind that I've got a cat, thanks!"))
        assertEquals(AskedFact.Reading.Unclear(), AskedFact.read("she's a queen \uD83D\uDE02 keep that in mind"))
        assertEquals(AskedFact.Reading.Fact("The house has a leak"), AskedFact.read("Save this: this house has a leak"))
        assertEquals(AskedFact.Reading.NotAsked, AskedFact.read("Mum says keep that in mind"))
    }

    /** #3422: the patterns of [MoreOfTheSame] and [SavedMemoryTurn]. */
    @Test
    fun everyPatternForMoreOfAnActionRuns() {
        for (said in listOf("And eggs too", "oh and bread", "& two litres of milk, please", "and some rolled oats", "and another on Tuesday")) assertEquals(said, true, MoreOfTheSame.isMore(said))
        for (said in listOf("and mum hates coriander", "also vegan btw", "gluten free too", "and big on jazz", "and moved to Napier", "and I\u2019m allergic to eggs", "off sugar too")) assertEquals(said, false, MoreOfTheSame.isMore(said))
        assertEquals(true, MoreOfTheSame.isChange("can you cancel the pasta one please"))
        assertEquals("Any allergies?", MoreOfTheSame.question("Added milk. Anything else? Any allergies?"))
        assertEquals(null, MoreOfTheSame.question("Want eggs too?"))
        assertEquals(true, MoreOfTheSame.sharesWord("Your alarm\u2019s set for 7", "wake me at seven"))
        fun saved(turn: String, memory: String, ranAction: Boolean) =
            SavedMemoryTurn(turn, "Okay.", listOf(EarlierMessage("Add milk to my list", ranAction)), listOf("Add milk to my list", turn), false, "Nick").carries(memory, listOf("Nick is allergic to shellfish"))
        assertEquals(false, saved("And eggs too", "Nick is allergic to shellfish and eggs", ranAction = true))
        assertEquals(false, saved("And eggs too", "Nick is allergic to shellfish and eggs", ranAction = false))
        assertEquals(true, saved("mussels nearly killed me once", "Nick is allergic to shellfish and mussels", ranAction = false))
        assertEquals(true, saved("eggs make my throat swell up", "Nick is allergic to shellfish and eggs", ranAction = true))
        assertEquals(true, saved("I can\u2019t eat eggs either", "Nick is allergic to shellfish and eggs", ranAction = true))
    }

    /** #2922: the patterns of [StoredRequestTurns]. */
    @Test
    fun everyRequestTurnPatternRuns() {
        fun isLeftOut(text: String, request: String): Boolean {
            val call = JSONObject(mapOf("skillName" to "run_intent", "requestJson" to request, "resultText" to "", "isSuccess" to true)).toString()
            val turn = listOf(MessageEntity("u", "c", "user", text, null, 1L), MessageEntity("a", "c", "assistant", "Done.", null, 2L, toolCallJson = call))
            return StoredRequestTurns().find(turn).isNotEmpty()
        }
        assertEquals(true, isLeftOut("Hey Jandal, I'd like a timer for the pasta, 11 minutes", "{intent_name=set_timer}"))
        assertEquals(true, isLeftOut("Add milk, bread and eggs to my shopping list", "{intent_name=add_to_list, item=milk, bread and eggs}"))
        assertEquals(true, isLeftOut("Text Sam I’m late", "{\"intent_name\":\"send_sms\",\"message\":\"I'm late\"}"))
        assertEquals(false, isLeftOut("set an alarm for 7 my shift starts early", "{intent_name=set_alarm}"))
        assertEquals(false, isLeftOut("Set an alarm – torn hamstring", "{intent_name=set_alarm}"))
        assertEquals(false, isLeftOut("call centres make me anxious", "{intent_name=make_call}"))
    }
}
