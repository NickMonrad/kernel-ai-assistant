package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.Clauses.Clause

/**
 * #2990: "Note that the bins go out on Tuesday. I've fallen." was one memory, and nobody answered "I've fallen". A note keeps every
 * word after its head, as before. This step reads the other sentences of the message too, and changes the turn for two of them only:
 * - **A whole sentence that calls for help** ("I need an ambulance.") is the only thing that runs. [EmergencyFirst] then names the note
 *   that is not saved. Any other word in that sentence makes it part of the note: "Call 111 if the inhaler doesn't work."
 * - **A question, or words about a danger** ([EmergencyCall.mayBeDanger]): the note is saved with the same words, and the model answers
 *   too. It may only read, because a note never runs a command (owner, 18 Dec 2026, PR #2719).
 *
 * The model's answer beside "Remember X." has its own step ([RememberTurn]), so only the first rule applies there.
 */
internal class BesideSave(
    private val route: (String) -> RouteResult,
    private val routeTurn: (String) -> RouteResult,
    private val emergencyFirst: EmergencyFirst,
) {

    fun apply(input: String, routed: RouteResult): RouteResult {
        val sentences = RememberTurn.sentences(input).map { it.text }
        if (sentences.size < 2 || routed is RouteResult.Clauses && (routed.emergencyCall != null || routed.takenBack != null)) return routed
        // "Note that X, actually don't save that. I need an ambulance.": the router leaves the note out and reads the rest itself.
        if (sentences.any { SpokenTakeBack.withStop(it) != null }) return routed
        val (notes, others) = sentences.partition(::isNote)
        if (notes.isEmpty()) return routed
        callIn(sentences, others)?.let { return it }
        if (sentences.any { REMEMBER_RE.containsMatchIn(RouterLeads.strip(it).text) }) return routed

        val clauses = when {
            routed is RouteResult.RegexMatch -> listOf(Clause(notes.first(), routed))
            routed is RouteResult.Clauses && routed.handOff == null -> routed.clauses
            else -> return routed
        }
        // What another clause runs or answers is not answered twice.
        val (saves, rest) = clauses.partition { isSave(it.result) }
        val asked = others.filter { said -> (said.endsWith('?') || EmergencyCall.mayBeDanger(said)) && RememberTurn.needsAnswer(said) && rest.none { said.trimEnd('.', '!', '?') in it.text } }
        if (saves.isEmpty() || asked.isEmpty()) return routed
        val text = asked.joinToString(" ")
        val handOff = RouteResult.FallThrough(text, frame = FallThroughFrame.BesideCommand, handOff = text)
        return (routed as? RouteResult.Clauses)?.copy(handOff = handOff) ?: RouteResult.Clauses(input.trim(), clauses, handOff)
    }

    /** The call in [others], unless the note is about what to do, the call is taken back, or it is text to work on ("Translate this: Help! Call 111!"). */
    private fun callIn(sentences: List<String>, others: List<String>): RouteResult? {
        val call = others.lastOrNull(EmergencyCall::isWholeCall) ?: return null
        val isTakenBack = sentences.drop(sentences.lastIndexOf(call) + 1).any { RememberTurn.isClearTakeBack(it) || emergencyFirst.isNoCall(it) }
        val isTextWork = others.any { EmergencyCall.isTextWork(it) && !emergencyFirst.isKeepRequest(it) }
        if (isTakenBack || isTextWork || sentences.any(emergencyFirst::isInstructions)) return null
        return (route(call) as? RouteResult.RegexMatch)?.takeIf { QuickIntentRouter.isEmergencyCall(it.intent) }
    }

    /** A request to save, with its words in the same sentence. */
    private fun isNote(sentence: String): Boolean = emergencyFirst.isKeepRequest(RouterLeads.strip(sentence).text) && isSave(routeTurn(sentence.trimEnd('.', '!')))

    private fun isSave(result: RouteResult): Boolean = (result as? RouteResult.RegexMatch)?.intent?.intentName in SAVES

    private companion object {
        val SAVES = setOf("save_memory", "create_note", "save_important_date", "add_to_list")
        val REMEMBER_RE = Regex("""^remember\b""", RegexOption.IGNORE_CASE)
    }
}
