package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult

/**
 * #3416: "alarm for 6am" is found anywhere in a sentence, so "I don't need an alarm for 6am" and "my alarm for 6am didn't go off" set one.
 * An alarm or a timer is set only when the sentence asks for it ([StatementBesideClock.isRequest], the check that #3414 has beside a
 * statement, and the longer ways to ask that are here). Anything else goes to the model. ICU-safe: no lookbehind.
 */
internal object AskedForClock {

    private val SETS = setOf("set_alarm", "set_timer")

    /** [route], or a fall-through when it sets an alarm or a timer that [clause] does not ask for. */
    fun orNothing(clause: String, route: RouteResult): RouteResult {
        if (!isOnlyAbout(clause, route)) return route
        return RouteResult.FallThrough(input = clause.trim(), frame = frameOf(clause))
    }

    /** True when [route], which the patterns give [clause], sets an alarm or a timer that it does not ask for. */
    fun isOnlyAbout(clause: String, route: RouteResult): Boolean {
        val intent = when (route) {
            is RouteResult.RegexMatch -> route.intent
            is RouteResult.NeedsSlot -> route.intent
            is RouteResult.ClassifierMatch -> route.intent
            else -> return false
        }
        return intent.intentName in SETS && clause.length <= RouterClauses.PASTE_CHARS && !asksFor(clause)
    }

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private const val THING = "(?:alarms?|timers?|countdowns?)"
    private const val A = "(?:an?|the|my|another|one|some|\\d+)"
    private const val I = "(?:i|we)"

    /** "Yes", "sorry", "actually" before the request. "No alarm for 6am" wants none. */
    private val OPENERS = regex(
        "^(?:(?:yes|yeah|yep|um|uh|er|bro|cuz|mate|dude|oi|jandal|sweet as|actually|instead|maybe|perhaps|sorry|cheers|thanks|morning|evening|hey|just|only|well|plus|(?:no|nah)(?=,| (?:set|make|put|can|could|i|not) ))[, ]+" +
            "|(?:$I (?:think|reckon|guess|suppose) )(?=$I ))+",
    )

    /** Longer ways into a request. What follows must ask for it too: "you can set an alarm for 6am", "before I forget, alarm for 6am". */
    private val LONG_OPENERS = regex(
        "^(?:(?:you (?:can|could|should|need to|may)|go(?: ahead)?(?: and)?|$I (?:said|meant|asked (?:you )?(?:for|to))|(?:what if|why don['\u2019]?t) (?:you|we)|shall we|(?:are|would) you (?:be )?able to" +
            "|see if you can|it(?:['\u2019]d| would) be (?:great|good|nice|lovely|awesome|helpful) if you(?: could| would)?|$I(?:['\u2019]d| would) appreciate(?: it if you(?: could| would)?)?" +
            "|why not|(?:ask|tell|get) jandal to|(?:before|after) (?:(?:the|my) )?\\p{L}+(?=[, ]+(?:set|start|put|an?|alarm|timer|wake|i|we|can|could|please)\\b)" +
            "|before $I (?:forget|go to (?:bed|sleep|work)|go|sleep)|while $I (?:remember|think of it)|when(?:ever)? you (?:get|have) (?:a|the) (?:chance|moment|minute|second|sec)|as usual" +
            "|not (?:an? )?[^ ,]+(?=,| an? )|let me (?:have|get)|hit me with|fire up|kick off|could do with|$I (?:don['\u2019]?t want to|can['\u2019]?t) (?:be late|sleep in|oversleep|forget)(?: tomorrow| again)?" +
            "|for (?:the |my )?\\p{L}+)[, ]+(?:(?:and|so) )?)+",
    )

    /** Requests that [StatementBesideClock] does not know. */
    private val ASKS = listOf(
        regex("^let(?:'|\u2019)?s (?:set|have|do|make|start|get|put|go with|say)\\b"),
        regex("^(?:$I (?:had )?(?:better|should|ought to|might as well|may as well|might)|$I(?:'|\u2019)d better|time to) (?:set|start|have(?! (?:set|had|put|made)\\b)|get|put|make)\\b"),
        regex("^$I (?:(?:\\p{L}+ly|still|just|also|only|do) )*(?:need|want|require|could use|could do with) (?:$A|$THING)\\b"),
        regex("^$I(?:(?:'|\u2019)(?:ll|d)| will| would)(?: (?:just|also|probably))? (?:have|take|need|want|go with|like|love) $A\\b"),
        regex("^$I(?:'|\u2019)(?:m|re) (?:after|wanting|needing|keen (?:for|on)|going to (?:need|want)|gonna (?:need|want)) $A\\b"),
        regex("^(?:$I (?:was|were) |$I(?:'|\u2019)(?:m|re) )(?:hoping|wondering|thinking)\\b.*\\b(?:set|have|get|start|put)\\b"),
        regex("^(?:is it|would it be|is that) (?:possible|ok|okay|alright|all right) (?:to|for)\\b|^(?:is there )?any chance\\b|^(?:how|what) about $A\\b"),
        regex("^have $A\\b"),
        regex("^$I(?:(?:['\u2019]ve| have)? got(?:ta| to)|['\u2019]ve to| have to| must| need to) (?:set|create|make|put|start|have|get)\\b"),
        regex("^(?:(?:$I['\u2019](?:m|re) )?(?:trying|wanting|looking) to|(?:$I )?wanna) (?:set|create|make|put|start|have|get)\\b"),
        // Said with a pause: "6 minutes, egg timer", "my rice timer, 12 minutes thanks".
        regex("^(?:\\d+|\\p{L}+(?:[ -]\\p{L}+)?)[ -]?(?:hours?|minutes?|mins?|seconds?|secs?), (?:[\\p{L}'\u2019-]+ ){0,3}timer\\b"),
        regex("^(?:(?:my|the|an?) )?(?:[\\p{L}'\u2019-]+ ){0,3}timer, (?:for )?(?:\\d+|\\p{L}+(?:[ -]\\p{L}+)?)[ -]?(?:hours?|minutes?|mins?|seconds?|secs?)\\b"),
        regex("^(?:do|make|run|begin|get) (?:me|us) $A\\b"),
        // "Mum needs an alarm for 6am", "the eggs need a 5 minute timer".
        regex("^(?!(?:do|does|did|why|what|when|who|how|if|you|no|should|would|will|can|could|is|are|nobody|says?)\\b)(?:(?!(?:dont|doesnt|didnt|wont|don|doesn|didn|won|never|not|no|longer|said|says|thinks?|if|who|that|alarm|timer)\\b)[\\p{L}'\u2019-]+ ){1,4}needs? $A\\b"),
        regex("^(?:my|the) (?:[\\p{L}\\d:'\u2019-]+ ){0,4}$THING(?!.* (?:is|was|did|didn|has|went|woke|goes|isn|wasn)\\b).* ?\\bplease[.!?]*$"),
        regex("^(?:the|my) $THING (?:for|at) [^ ]+(?: ?[ap]m)?(?: (?:tomorrow|tonight|today|please))*[.!?]*$"),
        regex("^(?:an? )?(?:[^ ]+ ){0,4}$THING .*\\b(?:will do|ha(?:s|ve) to (?:be|start|go)|needs? to (?:be|start|go)|is what $I (?:need|want)|would be (?:great|good|nice|handy|lovely|ace|perfect|awesome|helpful))\\b"),
        regex("^(?:about )?(?:\\d+|an?|half an|\\p{L}+) (?:minutes?|mins?|hours?|seconds?|secs?) on (?:the|a|my) timer\\b"),
    )

    /** Words that [StatementBesideClock] takes for a request, and that want none: "never mind the alarm", "thanks for setting an alarm". */
    private val WANTS_NONE = regex(
        "^(?:(?:oh|ok|okay|well|so|but|and|no|nah|yeah|actually|sorry|wait)[, ]+)*" +
            "(?:(?:thanks|thank you|cheers|ta)(?: heaps| so much| a lot)? for\\b|never ?mind (?:the|my|that|about|an?)\\b|(?:forget|skip|ignore|scrap)(?: about)? (?:the|my|that|an?)\\b" +
            "|don['\u2019]?t worry,? (?:about|i|we|it|there|mum|dad)\\b|(?:tell|ask|show) (?:me|us) (?:about|if|why|when|how)\\b" +
            "|(?:do|does|did) (?:i|we|he|she|they|you (?:think|reckon))\\b)",
    )

    /** The sentence after the request tells why: "alarm for 6am because I have a flight", "alarm for 6am, I have work". */
    private val REASON = regex(",? (?:because|cause|cos|since|so(?: that)?|as) |, | (?=(?:i|we|my|our|it|there)(?:['\u2019]\\p{L}+)? )")

    /** Where a request can start behind a statement: "I have work tomorrow I need an alarm for 6am". */
    private val REQUEST_START = regex("(?:[,.!;?] ?| )(?:(?:and|so|then|please) )*(?=(?:$I (?:\\p{L}+ )?(?:need|want)|$I['\u2019](?:d|ll)|(?:can|could|would|will) (?:you|i|we)|set|start|put|wake|an?|\\d+|alarm|timer|let['\u2019]?s)\\b)")

    /** A bare "alarm for 6am" follows a comma, a day or going to bed. In "I hate my alarm for 6am" it belongs to the sentence. */
    private val BARE = regex("^(?:an? |\\d|alarm|timer|set |start |put )")
    private val MAY_END = regex("\\b(?:tomorrow|today|tonight|\\p{L}+day|morning|afternoon|evening|night|bed|nap|oven|on|in|out|now|tired|knackered|\\d+(?: ?[ap]m)?)$")

    /** "I don't think I need one", "I said I need one": no statement of its own. */
    private val LEADS_ON = regex("\\b(?:think|thought|know|knew|sure|wish|hope|whether|when|that|asked|reckons?)$")
    private val SAID_OR_IF = regex("\\b(?:if|unless|said|says|told)\\b")

    /** "The baby is asleep don't play music set a timer". Not "I don't need an alarm". */
    private val REFUSED = regex("\\bdon['\u2019]?t (?!(?:need|want|think|have|remember|usually|always)\\b)\\p{L}+ \\p{L}+$")

    private val COOKING = regex("^(?:$I['\u2019](?:m|re) )?(?:boiling|cooking|making|baking|frying|roasting|steaming) (?:the |some |my )?\\p{L}+$|\\bin the (?:oven|microwave|air ?fryer|freezer)$")

    /** "Chicken's in the oven", "I've put the rice on": done just before the timer is asked for. */
    private val COOKS = regex("^(?:$I(?:['\u2019]ve| have)?(?: just)? (?:put|got|started)|(?:the |my )?\\p{L}+(?:['\u2019]s| is| are)) ")

    /** True when [clause], which the router reads as an alarm or a timer, asks for one. */
    fun asksFor(clause: String): Boolean {
        val said = RouterLeads.strip(clause).text.trim().replace(SPACES, " ")
        if (WANTS_NONE.containsMatchIn(said)) return false
        val own = said.replace(OPENERS, "")
        return asks(clause.trim()) || asks(said) || asks(own) || asks(own.replace(LONG_OPENERS, "").replace(OPENERS, "")) || asks(RouterFrames.withoutAdjunct(own)) || asksBeforeReason(own) || asksBehindStatement(own)
    }

    private val SPACES = Regex("\\s+")

    private fun asks(said: String): Boolean = StatementBesideClock.isRequest(said) || ASKS.any { it.containsMatchIn(said) }

    private fun asksBeforeReason(said: String): Boolean =
        REASON.findAll(said).map { said.substring(0, it.range.first).trim() }.any { TIME.containsMatchIn(it) && CLOCK_THING.containsMatchIn(it) && asks(it) }

    private fun asksBehindStatement(said: String): Boolean = REQUEST_START.findAll(said).any { start ->
        val before = said.substring(0, start.range.first)
        val request = said.substring(start.range.last + 1)
        val isJoined = JOINED.containsMatchIn(start.value)
        val isRefused = REFUSED.containsMatchIn(before)
        // Where the words before can end, and the request begin.
        val mayStart = isJoined || isRefused || COOKING.containsMatchIn(before) || (!LEADS_ON.containsMatchIn(before) && (!BARE.containsMatchIn(request) || MAY_END.containsMatchIn(before)))
        CLOCK_THING.containsMatchIn(request) && !CLOCK_THING.containsMatchIn(before) && !SAID_OR_IF.containsMatchIn(before) && mayStart &&
            // After a pause it may stand behind anything: "I don't know, set a timer for 5 minutes", "bedtime, alarm for 6am".
            (isJoined || isRefused || COOKING.containsMatchIn(before) || RouterClauses.isPlainStatement(before) || COOKS.containsMatchIn(before)) && asks(request)
    }

    private val JOINED = regex("[,.!;?]|\\b(?:so|and|then)\\b")
    private val CLOCK_THING = regex("\\b(?:$THING|wake)\\b")
    private val TIME = regex("\\d|\\b(?:noon|midday|midnight|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|half|quarter|hour)\\b")

    // ---- What the model may do ------------------------------------------------------------------------------------------

    private val QUESTION = regex("^(?:what|how|why|which|who|when|should|do|does|did|is|are|was|were|has|have|will)\\b")
    private val NO_NEED = regex(
        "^(?:$I|you|it|he|she|they)?(?:'|\u2019)?(?: |^)(?:(?:really|just|actually|probably) )*(?:don['\u2019]?t|do not|won['\u2019]?t|will not|didn['\u2019]?t|did not|no longer|never)(?: really| actually)*(?: think $I)?" +
            " (?:need|want|have to|needed|wanted)\\b|^(?:no need for|no|not) (?:an? )?(?:[^ ]+ ){0,3}?$THING\\b",
    )

    /** More is asked than the question or the refusal: "I don't need an alarm for 6am, set one for 7". */
    private val MORE = regex("[,;?.!] *\\S|\\b(?:and|but|instead|only|if|one|$THING .*(?:$I|you|cancel|set|make|change|turn))\\b")

    /** "It's fine, I've got one" and "I've got one, right?" say one thing. So does "I'm not sure if I set one". */
    private val ASIDE = regex("^(?:(?:it['\u2019]?s (?:ok|okay|fine|all good)|all good|no thanks|no(?=,)|nah|sorry|yeah|yes|ok|okay)[, ]+)+|,? (?:right|eh|(?:haven|don|didn|isn|hasn)['\u2019]?t (?:i|we|you|it|there))$|\\b(?:sure|wonder|remember|know) if\\b")

    /** "I forgot to set an alarm for 6am" can be a wish for one, so the model may offer it, and a call for it is asked about. */
    private val FORGOT = regex("\\b(?:forgot|meant|going|trying) to (?:set|put|make|start)\\b")

    private fun plain(text: String): String = RouterLeads.strip(text).text.trim().trimEnd('.', '!', '?').replace(ASIDE, "").trim()

    /** True when [text] plainly wants none and asks for nothing else: the model's own call is then asked about ([ClockRequest]). */
    fun wantsNone(text: String): Boolean = plain(text).let { said ->
        !MORE.containsMatchIn(said) && (WANTS_NONE.containsMatchIn(said) || NO_NEED.containsMatchIn(said) || FORGOT.containsMatchIn(said))
    }

    /**
     * For the model such a turn is a question, a refusal or a report, in which nothing may be set. No frame when more is asked, and for
     * "forget the alarm for 6am", which can mean that it is to be cancelled.
     */
    private fun frameOf(clause: String): FallThroughFrame? {
        val said = plain(clause)
        return when {
            MORE.containsMatchIn(said) -> null
            QUESTION.containsMatchIn(said) -> FallThroughFrame.Question
            NO_NEED.containsMatchIn(said) -> FallThroughFrame.Negation
            WANTS_NONE.containsMatchIn(said) || FORGOT.containsMatchIn(said) -> null
            else -> FallThroughFrame.Statement
        }
    }
}
