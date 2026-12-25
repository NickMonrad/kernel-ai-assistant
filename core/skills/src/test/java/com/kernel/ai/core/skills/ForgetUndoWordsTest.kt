package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** #2960: which words undo a forget anywhere, and which only straight after one. */
class ForgetUndoWordsTest {
    private val router = QuickIntentRouter()
    private fun intentOf(text: String) = (router.route(text) as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName

    @ParameterizedTest
    @ValueSource(
        strings = [
            "undo the forget", "undo the forget, thanks", "Undo the last forget.", "undo forgetting that", "please undo that forget", "Unforget that", "un-forget it please",
            "bring back what you forgot", "bring back what you just forgot", "Can you bring back the memory you just forgot?",
            "hey Jandal, bring back the memories you forgot", "bring back what I just asked you to forget", "put the memory you forgot back",
            "bring back the forgotten memory", "could you please get back what I told you to forget?",
            "undo what you forgot", "restore what you forgot", "Restore the memory you just forgot, ta",
        ],
    )
    fun `words that name the forget undo it anywhere`(text: String) {
        assertTrue(ForgetUndoWords.isExplicit(text), text)
        assertEquals("undo_forget", intentOf(text), text)
    }

    @ParameterizedTest
    @ValueSource(strings = ["undo", "Undo.", "undo that", "UNDO IT please", "Undo that, please", "undo, please", "bring it back thanks mate", "please undo that", "bring it back", "Can you bring that back?", "I want it back", "reverse that", "restore it", "restore that ta", "no, undo that", "Oops, undo", "actually bring it back", "wait, undo", "sorry, undo that", "Yes. Undo it", "oh no, undo", "undo ta"])
    fun `bare words count only for the chat, and the router leaves them alone`(text: String) {
        assertTrue(ForgetUndoWords.isBare(text), text)
        assertTrue(ForgetUndoWords.countsAfterForget(text), text)
        assertFalse(ForgetUndoWords.isExplicit(text), text)
        assertFalse(intentOf(text) == "undo_forget", text)
    }

    @ParameterizedTest
    @ValueSource(strings = ["no, undo the forget", "oops, bring back what you forgot"])
    fun `after a forget the explicit words may have a lead too`(text: String) = assertTrue(ForgetUndoWords.countsAfterForget(text), text)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "no", "yes", "oops", "actually, never mind", "restore my backup", "no, undo the timer", "how do I undo the forget", "undo the timer", "undo my last message", "undo the forget and set a timer for five minutes",
            "remind me to undo the forget", "add undo to my list", "what does undo the forget do", "bring back milk", "bring back my shopping list",
            "don't undo the forget", "Dave said undo the forget", "undo that alarm", "bring that book back tomorrow", "forget that",
            "I want it back by Friday", "did you undo the forget", "what did you just forget",
        ],
    )
    fun `other sentences are neither`(text: String) {
        assertFalse(ForgetUndoWords.isExplicit(text), text)
        assertFalse(ForgetUndoWords.countsAfterForget(text), text)
        assertFalse(intentOf(text) == "undo_forget", text)
    }
}
