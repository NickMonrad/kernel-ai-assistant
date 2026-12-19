package com.kernel.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kernel.ai.core.skills.intent.IntentContractRegistry
import com.kernel.ai.core.skills.QuickIntentRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #2740, #2746, #2752 on device: a dictated message body, note or memory is payload text and never runs as a command. The
 * payload-boundary regexes of [QuickIntentRouter] and [com.kernel.ai.core.skills.RouterFrames] run on the Android regex
 * engine (ICU). A null classifier means every RegexMatch comes from a pattern or a frame.
 */
@RunWith(AndroidJUnit4::class)
class QuickIntentPayloadBoundaryDeviceTest {

    private val router = QuickIntentRouter(intentContractRegistry = IntentContractRegistry())

    private fun assertRegexIntent(input: String, expectedIntent: String) {
        val result = router.route(input)
        assertTrue("\"$input\" did not match a regex: $result", result is QuickIntentRouter.RouteResult.RegexMatch)
        assertEquals(input, expectedIntent, (result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName)
    }

    private fun assertMessageDraft(input: String) {
        assertRegexIntent(input, "send_sms")
    }

    private fun assertNoCommandRuns(input: String) {
        val result = router.route(input)
        val name = when (result) {
            is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
            is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
            else -> null
        }
        assertTrue("\"$input\" ran a command: $result", name == null || name in setOf("send_sms", "create_note", "save_memory"))
    }

    // #2740: a message body after "saying / that / to say" is draft text, and no command in it runs.
    @Test
    fun messageBodyIsDraftTextNeverACommand() {
        assertMessageDraft("send a message to Aroha saying I'll cancel the alarm")
        assertMessageDraft("send a message to Aroha saying I’ll cancel the alarm")
        assertMessageDraft("send a message to Aunt Mary Jane saying cancel the alarm")
        assertMessageDraft("send Aroha a message saying I'll cancel the alarm")
        assertMessageDraft("text my boss saying cancel the alarm")
        assertMessageDraft("text Sam I'll cancel the alarm")
        assertMessageDraft("text mum that I'll pick up the kids then call the dentist")
        assertMessageDraft("send a message to Aroha saying I'll cancel the alarm, and turn on the torch")
    }

    @Test
    fun messageWithNoRecipientAsksWhoAndNeverRunsTheBody() {
        val result = router.route("send a message saying cancel the alarm")
        assertTrue("draft with no recipient should ask for the contact: $result", result is QuickIntentRouter.RouteResult.NeedsSlot)
        assertEquals("send_sms", (result as QuickIntentRouter.RouteResult.NeedsSlot).intent.intentName)
    }

    // #2746: "note[,:] X" and "make / take a note: X" own the rest, as verbatim note content.
    @Test
    fun noteColonOrCommaOwnsItsContent() {
        assertRegexIntent("note: cancel the alarm", "create_note")
        assertRegexIntent("note, the lights are on", "create_note")
        assertRegexIntent("note to self: cancel the alarm", "create_note")
        assertRegexIntent("make a note: cancel the alarm", "create_note")
        assertRegexIntent("take a note stop the timer", "create_note")
        assertRegexIntent("note: call mum and turn on the torch", "create_note")
    }

    // #2752: "save a memory that S" is the memory intent with S intact, and "memo" never matches inside "memory".
    @Test
    fun saveMemoryKeepsContentAndMemoIsWholeWord() {
        assertRegexIntent("save a memory that I like jazz", "save_memory")
        assertRegexIntent("save a memory: I like jazz", "save_memory")
        assertRegexIntent("save a memory that I'll cancel the alarm", "save_memory")
        assertRegexIntent("save a memo that I like jazz", "create_note")
    }

    // #2740 review: a body the router cannot draft falls through unframed, so the model keeps its tools; it never routes.
    @Test
    fun undraftableMessageFallsThroughUnframedNeverRoutes() {
        for (input in listOf("text her that I'll cancel the alarm", "text mum, saying cancel the alarm", "send a msg to mum saying cancel the alarm")) {
            val result = router.route(input)
            assertTrue("\"$input\" should fall through unframed: $result", result is QuickIntentRouter.RouteResult.FallThrough)
        }
    }

    // #2740 review: a recipient joined with "and" still drafts.
    @Test
    fun joinedRecipientDrafts() {
        assertMessageDraft("send a message to mum and dad saying dinner is ready")
    }

    @Test
    fun payloadsNeverRunTheEmbeddedCommand() {
        assertNoCommandRuns("send a message to Aroha saying I'll cancel the alarm")
        assertNoCommandRuns("note: cancel the alarm")
        assertNoCommandRuns("save a memory that I'll cancel the alarm")
    }
}
