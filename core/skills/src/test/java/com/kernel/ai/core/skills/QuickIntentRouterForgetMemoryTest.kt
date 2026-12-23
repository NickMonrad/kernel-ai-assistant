package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** #2581 — "forget that …" routes to forget_memory; "never mind" uses of forget fall through. Regex layer only. */
class QuickIntentRouterForgetMemoryTest {

    private val router = QuickIntentRouter()

    private fun forgetQuery(input: String): String {
        val result = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, router.route(input))
        assertEquals("forget_memory", result.intent.intentName, input)
        return result.intent.params.getValue("query")
    }

    private fun isNotForgetMemory(input: String) {
        val result = router.route(input)
        val routed = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName
        assertFalse(routed == "forget_memory", "\"$input\" must not route to forget_memory, was $result")
    }

    @Test
    fun forgetThatNamesTheMemory() {
        assertEquals("I'm allergic to nuts", forgetQuery("forget that I'm allergic to nuts"))
        assertEquals("I'm allergic to nuts", forgetQuery("Forget that I'm allergic to nuts."))
    }

    @Test
    fun genericObjectsFallThroughInsteadOfSearchingMemories() {
        listOf(
            "forget that song", "forget that event", "forget that list", "forget that thing",
            "forget that one", "forget that stuff", "forget that bit", "forget that part",
            "forget that question", "forget that idea", "forget that last one", "forget that first event",
            "forget that appointment", "forget that calendar event",
        ).forEach { isNotForgetMemory(it) }
    }

    @Test
    fun genericWordInsideAMemoryPhraseStillRoutes() {
        assertEquals("my song list is private", forgetQuery("forget that my song list is private"))
    }

    @Test
    fun firstPersonStatementsAndMemoryPhrasesWithCommandNounsRouteToMemory() {
        assertEquals("I play tennis", forgetQuery("forget that I play tennis"))
        assertEquals("my dog is called Max", forgetQuery("forget that my dog is called Max"))
        assertEquals("my favourite song is Bohemian Rhapsody", forgetQuery("forget that my favourite song is Bohemian Rhapsody"))
        assertEquals("I hate setting alarms", forgetQuery("forget that I hate setting alarms"))
        assertEquals("my reminder app is Todoist", forgetQuery("forget that my reminder app is Todoist"))
    }

    @Test
    fun clockAndReminderCancelRequestsFallThroughToTheCommand() {
        isNotForgetMemory("forget that alarm")
        isNotForgetMemory("forget that timer")
        isNotForgetMemory("forget that reminder")
        isNotForgetMemory("forget that alarm at 7")
        isNotForgetMemory("forget that my timer")
        isNotForgetMemory("forget that reminder about mum")
        isNotForgetMemory("forget that I want a timer for 5 minutes")
    }

    @Test
    fun explicitMemoryAboutAClockStillRoutesToMemory() {
        assertEquals("the alarm", forgetQuery("delete the memory about the alarm"))
        assertEquals("the timer", forgetQuery("delete the memory about the timer"))
    }

    @Test
    fun factsAboutThePhoneAndTheUserStayMemories() {
        assertEquals("I play tennis", forgetQuery("forget that I play tennis"))
        assertEquals("my dog is called Max", forgetQuery("forget that my dog is called Max"))
        assertEquals("my reminder app is Todoist", forgetQuery("forget that my reminder app is Todoist"))
        assertEquals("I hate setting alarms", forgetQuery("forget that I hate setting alarms"))
        assertEquals("my car is blue", forgetQuery("forget that my car is blue"))
    }

    @Test
    fun aRemainderThatIsItselfACommandIsNeverRun() {
        // #2636 (frame 8): the remainder is not routed, so a command-shaped remainder is a memory, not a command. A
        // timer phrase still falls through, because a command head is vetoed.
        val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, router.route("forget that weather in Auckland"))
        assertEquals("forget_memory", match.intent.intentName)
        isNotForgetMemory("forget that timer for 5 minutes")
    }

    @Test
    fun conversationalObjectsFallThrough() {
        isNotForgetMemory("forget that day")
        isNotForgetMemory("forget that I asked")
        isNotForgetMemory("forget that never mind")
    }

    @Test
    fun commaJoinedCommandAfterForgetIsNotAMemoryRequest() {
        isNotForgetMemory("forget that I wanted pizza, add sushi to the list")
    }

    @Test
    fun trailingPoliteWordsStillRouteToForgetMemory() {
        assertEquals("I like cats please", forgetQuery("forget that I like cats please"))
    }

    @Test
    fun forgetWhatISaidAboutNamesTheMemory() {
        assertEquals("my dentist", forgetQuery("forget what I said about my dentist"))
    }

    @Test
    fun deleteTheMemoryAboutNamesTheMemory() {
        assertEquals("Sarah's gift", forgetQuery("delete the memory about Sarah's gift"))
    }

    @Test
    fun onlyTheImportantDatesListKeepsItsOwnRule() {
        // #2958: a birthday or anniversary is forgotten in one question, with its memories and messages.
        assertEquals("Sarah's birthday is in March", forgetQuery("forget that Sarah's birthday is in March"))
        assertEquals("the anniversary is on Friday", forgetQuery("forget that the anniversary is on Friday"))
        isNotForgetMemory("forget Sarah's birthday from my important dates")
        isNotForgetMemory("forget that important date for the wedding")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "don't forget to buy milk",
            "do not forget that I'm allergic to nuts",
            "I forgot that I'm allergic to nuts",
            "forget it",
            "forget about it",
            "forget that",
        ],
    )
    fun neverMindUsesFallThroughInsteadOfForgetting(input: String) {
        isNotForgetMemory(input)
    }

    @Test
    fun forgottenReminderStillRoutesToAddReminder() {
        val result = router.route("don't forget to remind me to call mum at 5")
        val name = when (result) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }
        assertEquals("add_reminder", name, "was $result")
    }

    @Test
    fun letMeForgetNeverRoutesToForgetMemory() {
        isNotForgetMemory("don't let me forget to call mum at 5")
        isNotForgetMemory("don't let me forget that I'm allergic to nuts")
    }
}
