package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.MatchedIntent
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.Clauses.Clause

/**
 * #2990: "Note that the bins go out on Tuesday. I've fallen." was one memory, and nobody answered "I've fallen". A note keeps every
 * word after its head, so this step looks at the sentences after the first one that a save took in. Each is read as if said alone:
 * - **A call for help** ("I need an ambulance.") is the only thing that runs. [EmergencyFirst] then names what is not done.
 * - **A sentence for the model** ("I've fallen.") stays in the saved text, as before, and the model answers it too. There is no list
 *   of emergencies here: every such sentence is answered, unless [RememberTurn] knows that it needs no answer.
 * - **A command** ("Turn off the water main first.") belongs to the note, as before, and never runs from it (owner, 18 Dec 2026, PR
 *   #2719). A question, or a command that reaches for someone, may be a call for help, so the model answers it, read-only.
 *
 * "Remember X. I've fallen." has its own step, which comes first ([RememberTurn]). What is saved never changes here.
 *
 * [route] is the route of a whole message and [routeTurn] the one before the steps after it. [handOff] makes the turn for the model.
 */
internal class BesideSave(
    private val route: (String) -> RouteResult,
    private val routeTurn: (String) -> RouteResult,
    private val handOff: (List<String>, String) -> RouteResult.FallThrough,
    private val isNegatedCommand: (String) -> Boolean,
    private val emergencyFirst: EmergencyFirst,
) {

    fun apply(input: String, routed: RouteResult): RouteResult {
        val clauses = when (routed) {
            is RouteResult.RegexMatch, is RouteResult.NeedsSlot -> listOf(Clause(input.trim(), routed))
            is RouteResult.Clauses -> if (routed.handOff == null && routed.takenBack == null && routed.emergencyCall == null) routed.clauses else return routed
            is RouteResult.FallThrough -> return besideRefusedNote(input, routed) ?: routed
            else -> return routed
        }
        val saves = clauses.filter { intentOf(it.result)?.intentName in SAVES }
        val held = saves.flatMap { heldIn(it.text) } + ownFacts(clauses) + droppedBeside(routed, saves.size == clauses.size)
        if (held.isEmpty()) return saves.firstNotNullOfOrNull(::callAfterFact) ?: routed
        // "Note what to do in a fire. Get out. Call 111.": the call is a step of the note. The model may still answer it.
        if (saves.none { emergencyFirst.isInstructions(it.text) }) {
            // Only a call after the last "No, don't." stands.
            val stands = held.drop(held.indexOfLast(::isCallBack) + 1).mapNotNull(::withoutTakeBack)
            (stands.firstNotNullOfOrNull(::callIn) ?: saves.firstNotNullOfOrNull(::callAfterFact))?.let { return it }
        }
        // "Call 111. No, don't.": the model reads both.
        val answer = held.mapIndexedNotNull { at, said ->
            if (isCallBack(said) && held.take(at).any(EmergencyCall::mentions)) said else withoutTakeBack(said)?.takeIf(::isForModel)
        }
        if (answer.isEmpty()) return routed
        val rest = handOff(answer, input).let { if (it.frame == null && answer.any(::isCommand)) it.copy(frame = FallThroughFrame.Statement) else it }
        return if (routed is RouteResult.Clauses) routed.copy(handOff = rest)
        else RouteResult.Clauses(input.trim(), listOf(Clause(RememberTurn.sentences(input).first().text, routed)), rest)
    }

    /** The sentences that [text] keeps after its first one. "Take a note." has no words yet, so the next sentence is the note itself. */
    private fun heldIn(text: String): List<String> {
        val sentences = RememberTurn.sentences(text).map { it.text }
        if (sentences.size < 2) return emptyList()
        val own = if (NO_WORDS_YET_RE.matches(RouterLeads.strip(sentences.first()).text.trim())) 2 else 1
        return sentences.drop(own)
    }

    /** "Don't save that, I've fallen." is "I've fallen.", and "Don't save that." is null. */
    private fun withoutTakeBack(sentence: String): String? = (RememberTurn.takeBack(sentence) ?: sentence).takeIf { it.isNotBlank() }

    /**
     * "Keep in mind the bins go out on Tuesday. My baby is choking.": two saves, and nobody asked for the second. The first clause counts
     * only when a request to save comes after it: "My bin day is Tuesday." alone needs no answer.
     */
    private fun ownFacts(clauses: List<Clause>): List<String> = clauses.filterIndexed { at, clause ->
        isOwnFact(clause.text, clause.result) && (at > 0 || clauses.drop(1).any { intentOf(it.result)?.intentName in SAVES && !isOwnFact(it.text, it.result) })
    }.map { it.text }

    /** "Don't hang up, I'm bleeding." beside a save was only dropped. "Don't cancel my alarm." is a command that must not run. */
    private fun droppedBeside(routed: RouteResult, isOnlySaves: Boolean): List<String> = (routed as? RouteResult.Clauses)?.skipped.orEmpty()
        .filter { isOnlySaves && !QuickIntentRouter.isNotDoneLine(it) && !isNegatedCommand(it) }

    /**
     * "Keep in mind the bins go out on Tuesday. Help me.": the route refuses all of it, so the model could only read and the note was not
     * saved. The note is saved with every word, as for "note that", and the model answers. A command, a take-back or a "don't" keeps the
     * refusal. "Remember X." has its own rules (#2951).
     */
    private fun besideRefusedNote(input: String, refused: RouteResult.FallThrough): RouteResult? {
        if (refused.frame != FallThroughFrame.UnsafeClauses || input.length > RouterClauses.PASTE_CHARS) return null
        val sentences = RememberTurn.sentences(input).map { it.text }
        val rest = sentences.drop(1).filterNot(RememberTurn::isThanks)
        if (rest.isEmpty() || !NOTE_HEAD_RE.containsMatchIn(RouterLeads.strip(sentences.first()).text)) return null
        val note = (routeTurn(sentences.first()) as? RouteResult.RegexMatch)?.takeIf { it.intent.intentName in SAVES } ?: return null
        val isUnclear = rest.any {
            RouterClauses.hasNegation(it) || RememberTurn.takeBack(it) != null || ForgetWording.asked(it) != ForgetWording.Asked.NO || EmergencyCall.mentions(it) || routeTurn(it) !is RouteResult.FallThrough
        }
        val answer = rest.filter(::isForModel)
        if (isUnclear || answer.isEmpty()) return null
        val content = note.intent.params["content"]
        val kept = if (content == null) note else {
            val whole = (listOf(content) + rest).joinToString(". ") { it.trimEnd('.', '!', ' ') }
            note.copy(intent = note.intent.copy(params = note.intent.params + ("content" to whole)))
        }
        return RouteResult.Clauses(input.trim(), listOf(Clause(sentences.first(), kept)), handOff(answer, input))
    }

    /** "No, don't." and "Don't call them." after a call. */
    private fun isCallBack(sentence: String): Boolean = RememberTurn.isClearTakeBack(sentence) || emergencyFirst.isNoCall(sentence)

    private fun callIn(sentence: String): RouteResult? {
        if (!EmergencyCall.mentions(sentence)) return null
        val alone = route(sentence)
        val call = (alone as? RouteResult.Clauses)?.emergencyCall ?: alone as? RouteResult.RegexMatch
        return call?.takeIf { QuickIntentRouter.isEmergencyCall(it.intent) }
    }

    /**
     * "Note that the bins go out on Tuesday, call 111.": a whole fact, a comma and a whole call. "Note that in a fire, call 111" and "Note
     * that we get out and call 111" are one fact each.
     */
    private fun callAfterFact(save: Clause): RouteResult? {
        if (!EmergencyCall.mentions(save.text) || emergencyFirst.isInstructions(save.text)) return null
        val content = intentOf(save.result)?.params?.get("content") ?: return null
        val said = RememberTurn.sentences(content).firstOrNull()?.text ?: return null
        val fact = said.substringBeforeLast(',', missingDelimiterValue = "")
        if (!FACT_RE.containsMatchIn(fact) && !RouterClauses.isStatement(fact) || EmergencyCall.askedIn(said.substringAfterLast(',').trim()) == null) return null
        return callIn(said)
    }

    private fun isForModel(sentence: String): Boolean =
        RememberTurn.needsAnswer(sentence) && !RememberTurn.isSchedule(sentence) && (!isCommand(sentence) || mayAskForHelp(sentence))

    private fun isCommand(sentence: String): Boolean {
        val alone = routeTurn(sentence)
        return alone !is RouteResult.FallThrough && !isOwnFact(sentence, alone)
    }

    /** "My baby is choking." reads as a fact to save, but nobody asked to save it. */
    private fun isOwnFact(text: String, result: RouteResult): Boolean = intentOf(result)?.intentName == "save_memory" && OWN_FACT_RE.containsMatchIn(text)

    /** "Where's the nearest hospital?", "Call Mum.", "Open the door, he's stuck.": a question, a person or a place, or words of its own. */
    private fun mayAskForHelp(sentence: String): Boolean = sentence.trimEnd('"', '\'', ' ').endsWith('?') ||
        intentOf(routeTurn(sentence))?.intentName in REACHES_OUT ||
        sentence.substringAfter(',', missingDelimiterValue = "").trim().let { RouterClauses.isStatement(it) }

    private fun intentOf(result: RouteResult): MatchedIntent? =
        (result as? RouteResult.RegexMatch)?.intent ?: (result as? RouteResult.NeedsSlot)?.intent

    private companion object {
        /** What keeps the words of the message. A text or an email holds words for someone else, and a reminder has its own rules. */
        val SAVES = setOf("save_memory", "create_note", "save_important_date", "add_to_list")
        val REACHES_OUT = setOf("make_call", "send_sms", "send_email", "navigate_to", "find_nearby")

        val OWN_FACT_RE = Regex("""^\s*(?:my|our)\b""", RegexOption.IGNORE_CASE)

        /** "Take a note.", "Make a note:", "Note to self.", and "don't forget;", where the note comes after the semicolon. */
        val NO_WORDS_YET_RE = Regex("""^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:(?:make|take|save|create|add|start|write)\s+)?(?:an?\s+)?(?:new\s+)?(?:note|memo)(?:\s+to\s+(?:my)?self)?\s*[.:;!?]*$|^(?:remember|keep\s+in\s+mind|(?:don['’]?t|do\s+not)\s+forget)(?:\s+that)?\s*[:;]$""", RegexOption.IGNORE_CASE)

        /** "Remember" is not here: see [RememberTurn]. */
        val NOTE_HEAD_RE = Regex(
            """^(?:(?:can|could|would)\s+you\s+|please\s+)?(?:note|keep\s+in\s+mind|(?:make|take)\s+a\s+note|save\s+that|(?:don['’]?t|do\s+not)\s+forget)\b""",
            RegexOption.IGNORE_CASE,
        )

        /** Its own subject and at least two more words. Not "the day he comes back" or "in a fire", which say when. Or a name with its verb: "Ana likes trucks". */
        val FACT_RE = Regex(
            """^(?:(?:the|my|our|his|her|a|an)\s+(?!(?:day|night|time|moment|minute|second|first|next|last|best)\b)|(?:i|he|she|it|there)(?:['’]\w+)?\s+)\S+(?:\s+\S+){2}|^[a-z'’-]+\s+[a-z]{2,}s\s+\S""",
            RegexOption.IGNORE_CASE,
        )
    }
}
