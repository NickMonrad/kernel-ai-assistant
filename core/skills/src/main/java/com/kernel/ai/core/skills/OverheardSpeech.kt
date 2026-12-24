package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult.Clauses.Clause

/**
 * #3167: "Turn off the torch. Wonder who's there for" turns off the torch, and the model answers the rest. Someone else was talking,
 * so the words after a clear command can be anything. [routeTurn] is the route of a turn without this step.
 *
 * It reads only turns that the route gives to the model whole, and it never changes a turn that already runs something:
 * - **What runs?** The commands at the start, when all of them are harmless and easy to undo ([isHarmless]).
 * - **May the rest be about the command?** Then the turn keeps its route, because a wrong run is worse than a model turn. Words that
 *   refer, refuse, correct, count or name a time or a device keep it ([mayRefer]), and so do words that don't show that they are
 *   someone's own sentence ([isOwnSpeech]): "Louder.", "In the kitchen."
 * - **Another command in the rest** does not run, and the reply names it: nobody can tell who said it.
 *
 * The model gets the rest as `Clauses.handOff`, as after "Remember X." ([RememberTurn]). Its frame is
 * [FallThroughFrame.BesideCommand]: the model may only read, so overheard words are never sent or stored.
 *
 * Regex is Android ICU-safe: no lookbehind and no inline flags. Every pattern reads the text once.
 */
internal class OverheardSpeech(private val routeTurn: (String) -> RouteResult) {

    fun apply(input: String, routed: RouteResult): RouteResult {
        // A paste is not split (ADR 0023).
        if (routed !is RouteResult.FallThrough || input.length > RouterClauses.PASTE_CHARS) return routed
        val sentences = RememberTurn.sentences(input).map { it.text }
        // One sentence with a frame ("if it rains, turn on the torch") is read as a whole.
        if (sentences.size < 2) return (if (routed.frame == null) besideComma(input) else null) ?: routed
        // A sentence can hold two commands: "Turn off the torch and pause the music."
        val leading = sentences.asSequence().map { harmlessIn(it) }.takeWhile { it != null }.filterNotNull().toList()
        val commands = leading.flatten()
        val rest = sentences.drop(leading.size)
            .filterNot { !mayRefer(it, commands) && (RememberTurn.isThanks(it) || RememberTurn.isLeadWord(it)) }
        return beside(input, commands, rest, modelCouldAct = routed.frame == null) ?: routed
    }

    /** "What's the time, wonder who's there for" and "what's the time did you feed the cat": the route found no command in the whole. */
    private fun besideComma(input: String): RouteResult? {
        // Only a turn that starts like one of those commands, so other turns don't route their parts.
        if (!CUT_COMMAND_RE.containsMatchIn(plain(input))) return null
        for (cut in CUT_RE.findAll(input).take(MAX_CUTS)) {
            val rest = input.substring(cut.range.last + 1)
            // "What's the date we go home": one question. Only a new question starts without a comma.
            if (cut.value.none { it == ',' } && !NEW_QUESTION_RE.containsMatchIn(rest)) continue
            val command = harmlessIn(input.substring(0, cut.range.first))?.takeIf { it.all { clause -> clause.result is RouteResult.RegexMatch } } ?: continue
            if (command.any { familyOf(it) == Family.PLAY }) continue
            return beside(input, command, listOf(rest), modelCouldAct = true)
        }
        return null
    }

    /** [commands] with [rest] for the model, or null when the turn keeps its route. [modelCouldAct]: that route could still run [rest]. */
    private fun beside(input: String, commands: List<Clause>, rest: List<String>, modelCouldAct: Boolean): RouteResult? {
        if (commands.isEmpty() || rest.isEmpty() || commands.size > RouteResult.Clauses.MAX_CLAUSES) return null
        // A question for a missing detail ends the turn, so nothing may come after it.
        if (commands.dropLast(1).any { it.result is RouteResult.NeedsSlot }) return null
        // A call for help has its own rules (#3064).
        if (rest.any { EmergencyCall.mentions(it) || mayRefer(it, commands) || RouterClauses.hasNegation(it) || RememberTurn.commandTakeBack(it) != null }) return null
        val (asked, speech) = rest.partition(::isCommand)
        if (asked.isNotEmpty() && (modelCouldAct || asked.any { changesTheSame(it, commands) })) return null
        val strict = commands.any { familyOf(it) in CHOSEN }
        if (speech.isEmpty() || speech.any { !isOwnSpeech(it, strict) }) return null
        val text = speech.joinToString(" ")
        return RouteResult.Clauses(
            input = input.trim(),
            clauses = commands,
            handOff = RouteResult.FallThrough(text, frame = FallThroughFrame.BesideCommand, handOff = text),
            skipped = if (asked.isEmpty()) emptyList() else listOf(QuickIntentRouter.notDoneLine(asked.map { it.trimEnd('.', '!', '?', ' ').replaceFirstChar(Char::lowercase) })),
        )
    }

    // ── The command ──────────────────────────────────────────────────────────────────────────────────────────────────

    /** What a command is about. A second command of the same family may correct the first. */
    private enum class Family { TORCH, NETWORK, QUIET, SOUND, LIGHT, PLAY, MEDIA, CLOCK, STOPWATCH, LOOKUP }

    /** The commands in [sentence], when it holds nothing but harmless ones. */
    private fun harmlessIn(sentence: String): List<Clause>? {
        if (RouterClauses.hasNegation(sentence)) return null
        val clauses = when (val route = routeTurn(sentence)) {
            is RouteResult.Clauses -> route.clauses.takeIf { route.handOff == null && route.skipped.isEmpty() }.orEmpty()
            else -> listOf(Clause(sentence, route))
        }
        return clauses.takeIf { it.isNotEmpty() && it.all(::isHarmless) }
    }

    /** Easy to undo, and nothing of it is stored as text or sent. A missing detail is only asked for where the time is the detail. */
    private fun isHarmless(clause: Clause): Boolean = when (clause.result) {
        is RouteResult.RegexMatch -> familyOf(clause).let { it == Family.LOOKUP || it != null && isRequest(clause.text) }
        is RouteResult.NeedsSlot -> familyOf(clause) == Family.CLOCK && isRequest(clause.text)
        else -> false
    }

    /** Not "The torch is on." or "What is a good timer app?". */
    private fun isRequest(text: String): Boolean =
        !RouterClauses.isStatement(text) && (POLITE_RE.containsMatchIn(plain(text)) || !QUESTION_RE.containsMatchIn(plain(text)))

    private fun familyOf(clause: Clause): Family? {
        val intent = intentOf(clause.result) ?: return null
        if (intent.intentName == "smart_home_on" || intent.intentName == "smart_home_off") {
            return Family.LIGHT.takeIf { LIGHTS_RE.containsMatchIn(intent.params["device"].orEmpty()) }
        }
        return FAMILIES[intent.intentName]
    }

    private fun intentOf(route: RouteResult): QuickIntentRouter.MatchedIntent? =
        (route as? RouteResult.RegexMatch)?.intent ?: (route as? RouteResult.NeedsSlot)?.intent

    // ── The rest ─────────────────────────────────────────────────────────────────────────────────────────────────────

    /** A request that would change something. A look-up is not one: the model can answer it. "My baby is choking." is no request to save. */
    private fun isCommand(sentence: String): Boolean {
        val route = routeTurn(sentence)
        val intents = (route as? RouteResult.Clauses)?.clauses?.map { it.result }.orEmpty().ifEmpty { listOf(route) }.mapNotNull(::intentOf)
        return intents.any {
            if (it.intentName == "save_memory") RouterClauses.isExplicitSave(sentence) else it.intentName !in LOOK_UPS
        }
    }

    /** "Turn off the torch. Who's that? Turn on the torch." */
    private fun changesTheSame(sentence: String, commands: List<Clause>): Boolean {
        val route = routeTurn(sentence)
        val said = (route as? RouteResult.Clauses)?.clauses ?: listOf(Clause(sentence, route))
        return said.any { familyOf(it) != null && commands.any { command -> familyOf(command) == familyOf(it) } }
    }

    private fun mayRefer(sentence: String, commands: List<Clause>): Boolean {
        // "Who's that?" asks about a person.
        val text = plain(sentence).replace(WHO_IS_IT_RE, "who")
        return REFERS_RE.containsMatchIn(text) || WORDS_RE.findAll(text).any { it.value in REFERRING || it.value.endsWith("n't") } ||
            (commands.any { familyOf(it) in MANY } && MANY_RE.containsMatchIn(text)) ||
            (commands.any { familyOf(it) == Family.CLOCK || familyOf(it) == Family.LOOKUP } && CLOCK_RE.containsMatchIn(text)) ||
            (commands.any { familyOf(it) == Family.PLAY || familyOf(it) == Family.MEDIA } && MEDIA_RE.containsMatchIn(text)) ||
            (commands.any { familyOf(it) == Family.PLAY || familyOf(it) == Family.SOUND } && NOISE_RE.containsMatchIn(text)) ||
            (commands.any { familyOf(it) == Family.LIGHT } && ROOM_RE.containsMatchIn(text)) ||
            repeatsAWord(text, commands)
    }

    /** "Play some jazz. I hate jazz." */
    private fun repeatsAWord(text: String, commands: List<Clause>): Boolean {
        val said = commands.flatMap { command -> WORDS_RE.findAll(plain(command.text)).map { it.value } }
            .filter { it.length > 3 && !QUESTION_RE.containsMatchIn("$it ") }.toSet()
        return WORDS_RE.findAll(text).any { it.value in said }
    }

    /**
     * True when the words of [sentence] show a sentence of its own: it has a person or a verb, or asks a question. A few words
     * without either may add to the command ("The kitchen.", "Something calmer."). Longer ones, and orders to someone ("Pass the
     * salt"), do not. [strict]: the command chose one of many things, so such words may choose another ("Miles Davis live in Berlin").
     */
    private fun isOwnSpeech(sentence: String, strict: Boolean): Boolean {
        val text = plain(sentence).replaceFirst(LEAD_RE, "")
        val words = WORDS_RE.findAll(text).map { it.value }.toList()
        if (words.size < 2 || words.first() in ADDS) return false
        if (QUESTION_RE.containsMatchIn(text)) return true
        if (words.size < 3) return words.first() in OTHERS
        if (words.any { it in PEOPLE || it in VERBS || CONTRACTION_RE.containsMatchIn(it) }) return true
        return !strict && words.first() !in NAMES_A_THING && (words.size > 3 || ORDER_RE.containsMatchIn(text))
    }

    private fun plain(sentence: String): String = sentence.lowercase().replace('\u2019', '\'').replace(SPACES_RE, " ").trim()

    private companion object {
        const val MAX_CUTS = 4
        val SPACES_RE = Regex("\\s+")
        val WORDS_RE = Regex("[\\p{L}\\p{N}']+")
        const val ASKS = "(?:who|whose|what|where|when|why|which|how|did|do|does|is|are|am|was|were|has|have|had|can|could|will|would|shall|should|may|might)"
        val CUT_RE = Regex(",\\s*|\\s(?=(?:$ASKS(?:'\\w+)?|wonder|i\\swonder)\\s)", RegexOption.IGNORE_CASE)
        val CUT_COMMAND_RE = Regex("^(?:(?:hey|ok|okay|jandal),? )*(?:what's|whats|what is|what time|set|start)\\b")
        val NEW_QUESTION_RE = Regex("^(?:$ASKS(?:'\\w+)?|(?:i\\s)?wonder)\\s", RegexOption.IGNORE_CASE)

        val LIGHTS_RE = Regex("^(?:the\\s+)?(?:\\p{L}+\\s+){0,2}(?:lights?|lamps?)$", RegexOption.IGNORE_CASE)

        /** Every harmless command. A delete, a cancel, a call, and all that keeps or sends words are not here. */
        val FAMILIES: Map<String, Family> = mapOf(
            Family.TORCH to setOf("toggle_flashlight_on", "toggle_flashlight_off"),
            Family.NETWORK to setOf("toggle_wifi", "toggle_bluetooth", "toggle_hotspot", "toggle_airplane_mode"),
            Family.QUIET to setOf("toggle_dnd_on", "toggle_dnd_off"),
            Family.SOUND to setOf("set_volume"),
            Family.LIGHT to setOf("set_brightness"),
            Family.PLAY to setOf(
                "play_media", "play_media_album", "play_media_playlist", "play_netflix", "play_plex", "play_plexamp", "play_podcast",
                "play_spotify", "play_youtube", "play_youtube_music",
            ),
            Family.MEDIA to setOf(
                "pause_media", "stop_media", "next_track", "previous_track", "podcast_skip_back", "podcast_skip_forward", "podcast_speed",
            ),
            Family.CLOCK to setOf("set_alarm", "set_timer"),
            Family.STOPWATCH to setOf("start_stopwatch", "lap_stopwatch", "pause_stopwatch", "resume_stopwatch"),
            Family.LOOKUP to setOf(
                "get_time", "get_date", "get_date_diff", "get_battery", "get_timer_remaining", "get_stopwatch_status",
                "calculate_arithmetic", "convert_units", "convert_cooking_measure", "convert_currency",
            ),
        ).flatMap { (family, names) -> names.map { it to family } }.toMap()
        val CHOSEN = setOf(Family.PLAY, Family.LIGHT)
        val LOOK_UPS = FAMILIES.filterValues { it == Family.LOOKUP }.keys + setOf("list_timers", "get_weather", "get_system_info", "read_calendar_events", "get_list_items", "list_notes", "list_important_dates")

        /** One of these words is enough: the sentence may point at the command, refuse it, correct it, or change its amount or time. */
        val REFERRING: Set<String> = listOf(
            // Points at it.
            "it it's its itself that that's that'll this one one's ones same other others another else both either neither",
            // Refuses it or takes it back.
            "no not nah nope never nevermind cannot dont cant wont didnt isnt wasnt wait actually instead rather hold stop cancel cancelled canceled undo scrap scratch forget",
            "ignore disregard abort quit leave keep skip delete remove clear reset revert reverse restore sorry oops whoops wrong mistake error typo kidding joking joke",
            "misheard misunderstood correction correct off",
            // Changes it.
            "change changed changing switch switched swap swapped replace adjust turn turned turning set setting mean meant prefer except only also until till unless if once",
            "before after while whenever nicer better worse more less most least higher lower louder quieter softer calmer brighter dimmer darker",
            "warmer longer shorter faster slower bigger smaller bit little extra max maximum min minimum full percent enough",
            // A number or a time.
            "two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty thirty",
            "forty fifty sixty seventy eighty ninety hundred half quarter couple dozen double twice am pm o'clock oclock noon midday midnight today tonight tomorrow",
            "morning afternoon evening weekday weekdays weekend weekends monday tuesday wednesday thursday friday saturday sunday",
            "mondays tuesdays wednesdays thursdays fridays saturdays sundays daily weekly every nightly hour hours minute minutes min mins second seconds sec secs",
            "day days week weeks month months later earlier sooner soon early late",
            // Things a command is about.
            "torch flashlight light lights lamp lamps wifi bluetooth hotspot internet network brightness bright dark dim volume sound audio loud quiet mute",
            "silent silence ringer music song songs track tracks tune playlist album radio podcast episode spotify youtube netflix plex plexamp speaker speakers",
            "headphones earbuds timer timers alarm alarms stopwatch countdown reminder reminders snooze mode airplane disturb battery jandal",
        ).flatMap { it.split(' ') }.toSet()

        /** The same in more than one word, and wishes: "make the …", "I'd like …", "what about …", "can you do …". */
        val REFERS_RE = Regex(
            "\\d|\\bwi-fi\\b|\\bas (?:well|soon as|long as)\\b|\\bin case\\b|\\b(?:what|how) about\\b|\\bhang on\\b|\\bback (?:on|to|down|up)\\b" +
                "|\\b(?:i|we)(?:'d| would| said| say| asked| want| wanted| need| needed| wish| told)\\b|\\b(?:should|would|could|must|ought to) be\\b|\\bwould (?:suit|do|work)\\b|\\bsupposed\\b|\\b(?:asked|told) you to\\b" +
                "|\\byou (?:heard|did|should|must)\\b|^you got\\b|\\bwhen(?:ever)? (?!(?:is|are|am|was|were|do|does|did|will|would|can|could|should|shall|have|has|had)\\b)|\\bmy (?:bad|fault)\\b|\\bnever mind\\b|\\bgo (?:for|with|to|up|down|back)\\b|\\bthe (?:first|last|next|previous|opposite)\\b" +
                "|^(?:(?:and|or|but|so|ok|okay|oh|um|uh|please|then|now|just|maybe|perhaps|can you|could you|will you|would you|can we|let's),? )*" +
                "(?:make|do|try|use|pick|choose|move|push|bump|shift|raise|increase|decrease|reduce|extend|shorten|start|pause|play|repeat|add|put on)\\b(?! you\\b| they\\b| we\\b| i\\b)",
        )
        /** "Those" and "them" can be about lights, songs and alarms, and not about the torch. */
        val MANY = setOf(Family.LIGHT, Family.PLAY, Family.MEDIA, Family.CLOCK)
        val MANY_RE = Regex("\\b(?:these|those|them)\\b")
        val CLOCK_RE = Regex("\\b(?:times?|clock|then|how (?:long|many|much|far)|wake|asleep|label|called|named)\\b")
        val MEDIA_RE = Regex("\\b(?:play|plays|playing|played|listen|hear|artist|band|singer|version|live|by)\\b")

        /** Why the sound should not go up, or on. */
        val NOISE_RE = Regex("\\b(?:asleep|sleep\\w*|ears?|nap|napping|headache)\\b")
        /** Perhaps the light of another room. */
        val ROOM_RE = Regex("\\bin (?:the|my|our|your|his|her|their)\\b")
        val WHO_IS_IT_RE = Regex("\\bwho(?:'s| is| was) (?:that|this|it)\\b|\\bwho (?:that|this|it)(?:'s| is| was)\\b")

        val POLITE_RE = Regex("^(?:can|could|will|would) (?:you|we|i) ")
        val LEAD_RE = Regex("^(?:(?:and|but|so|then|oh|well|um|uh|yeah|yes|ok|okay|hey|please|now),? ){1,4}")
        val QUESTION_RE = Regex("^(?:$ASKS(?:'\\w+)?|i wonder|wonder|wondering) ")

        /** A sentence that starts with one of these goes on with the one before: "In the kitchen.", "Because I'm tired.", "Or the lounge." */
        val ADDS = setOf(
            "in", "on", "at", "for", "from", "by", "with", "without", "to", "of", "near", "under", "inside", "outside", "via", "using", "through", "during",
            "about", "or", "because", "since", "as", "like", "called", "named", "labelled", "labeled", "maybe", "perhaps", "just", "mostly", "definitely", "even", "all",
        )
        /** Without a person or a verb, a sentence that starts with one of these only names a thing. */
        val NAMES_A_THING = setOf("the", "a", "an", "my", "your", "his", "her", "our", "their", "some", "any", "something", "anything", "everything", "nothing", "somewhere")
        val PEOPLE = setOf(
            "i", "i'm", "i've", "you", "he", "she", "we", "they", "me", "him", "us", "who", "who's", "everyone", "everybody", "someone", "somebody", "anyone",
            "anybody", "nobody", "your", "his", "her", "our", "their",
        )
        /** Two words are enough for "Someone knocked." */
        val OTHERS = setOf("he", "she", "they", "someone", "somebody", "everyone", "everybody", "nobody", "he's", "she's", "they're", "someone's", "somebody's", "everyone's")
        val VERBS = setOf("is", "are", "was", "were", "am", "has", "have", "had", "does", "did", "will", "went", "came", "said", "says", "got", "gets", "looks", "smells", "sounds", "feels", "needs")
        val CONTRACTION_RE = Regex("^\\p{L}+'(?:s|re|ve|ll|m|d)$")
        val ORDER_RE = Regex("^\\p{L}+ (?:the|a|an|my|your|his|her|our|their|some|me|him|us) \\p{L}")
    }
}
