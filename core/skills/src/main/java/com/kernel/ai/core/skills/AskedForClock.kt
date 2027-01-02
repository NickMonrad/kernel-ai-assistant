package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.QuickIntentRouter.FallThroughFrame
import com.kernel.ai.core.skills.QuickIntentRouter.RouteResult

/**
 * #3416: the patterns find "alarm for 6am" anywhere in a sentence, so "I don't need an alarm for 6am" and "my alarm for 6am didn't go off" set
 * one. This knows the sentences that are plainly a question, a refusal or a report about an alarm or a timer: those set nothing.
 *
 * Every other sentence keeps what the patterns gave it. People ask in more ways than a list can hold, and an alarm that is missing is worse
 * than one too many. Beside a statement the check is stricter ([StatementBesideClock]). ICU-safe: no lookbehind.
 */
internal object AskedForClock {

    private enum class Kind {
        QUESTION, REFUSAL, REPORT,

        /** "Forget the alarm for 6am" can mean that it is to be cancelled, and "I forgot to set an alarm" can be a wish for one. */
        UNSURE,
    }

    /** [route], or a fall-through when it sets an alarm or a timer that [clause] is only about. */
    fun orNothing(clause: String, route: RouteResult): RouteResult =
        if (isOnlyAbout(clause, route)) RouteResult.FallThrough(input = clause.trim(), frame = frameOf(clause)) else route

    /** True when [route], which the patterns give [clause], sets an alarm or a timer that the clause is only about. */
    fun isOnlyAbout(clause: String, route: RouteResult): Boolean {
        val intent = when (route) {
            is RouteResult.RegexMatch -> route.intent
            is RouteResult.NeedsSlot -> route.intent
            is RouteResult.ClassifierMatch -> route.intent
            else -> return false
        }
        val things = THINGS[intent.intentName] ?: return false
        return clause.length <= RouterClauses.PASTE_CHARS && about(clause)?.let { things.containsMatchIn(it.thing) } == true
    }

    /**
     * The frame for a whole [message] that the router gives the model because it names no time: "my alarm didn't go off". Without one the model
     * set an alarm for it. Null unless the message is nothing but the question, the refusal or the report: "… call mum" still calls.
     */
    fun frameWithoutTime(message: String): FallThroughFrame? {
        if (message.length > RouterClauses.PASTE_CHARS || MAY_WANT_IT_OFF.containsMatchIn(message)) return null
        val about = about(message) ?: return null
        // "I don't need my alarm tomorrow" is about one that is set, which the model may have to cancel.
        if (about.kind == Kind.REFUSAL && !ANY_ONE.containsMatchIn(message)) return null
        val isAlone = BEFORE_IT.matches(about.lead.replace(OPENERS, "")) && AFTER_IT.matches(about.rest.replace(TAG, "").let { if (about.kind == Kind.QUESTION) it.replace(WAKE_ME, "") else it })
        return if (isAlone) frameOf(message) else null
    }

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    /** "I don't need an alarm I need a timer for 10 minutes" is about the alarm, and the timer is asked for. */
    private val THINGS = mapOf("set_alarm" to regex("alarm"), "set_timer" to regex("timer|countdown"))

    // ---- An alarm in words ----------------------------------------------------------------------------------------------

    private const val THING = "(?:alarms?|timers?|countdowns?)\\b"
    private const val NUMBER = "(?:$WRITTEN_TENS|$WRITTEN_TEENS|$WRITTEN_UNITS|ten|half|quarter|noon|midday|midnight)"
    private const val DAY = "(?:today|tonight|tomorrow|morning|afternoon|evening|night|(?:mon|tues|wednes|thurs|fri|satur|sun)day)(?:['\u2019]?s)?"
    private const val TIME_WORD = "(?:\\d[\\d:.]*(?:[ap]\\.?m\\.?)?|[ap]\\.?m\\b\\.?|$NUMBER\\b|$DAY\\b|o['\u2019]?clock|past|to|and|an?|this|next|(?:hour|minute|min|second|sec)s?\\b)"
    private const val KIND = "(?:gym|work|wake[- ]?up|egg|eggs|daily|weekday|weekend|usual|regular|normal|other|own|second|separate|backup|single|different|loud|whole|stupid|bloody|damn)"

    /** "An alarm", "my 6am alarm", "the ten minute egg timer". Nothing else stands in it, so "a flight at 9 alarm" is none. */
    private const val OBJECT = "(?:(?:an?|the|my|our|your|his|her|their|that|this|any|another|one|two) )?(?:(?:$TIME_WORD|$KIND)[ -]){0,5}$THING"
    /** With an article, or none of its own words: "I got work alarm for 6am" is work, and an alarm. */
    private const val ONE = "(?:(?:one|two) (?=$THING)|(?:an?|the|my|our|your|his|her|their|that|this|any|another) (?:(?:$TIME_WORD|$KIND)[ -]){0,5})?$THING"
    private const val OWNED = "(?:the|my|our|your|his|her|their|that|this|(?:my )?[\\p{L}]+['\u2019]s) (?:(?:$TIME_WORD|$KIND)[ -]){0,5}$THING"

    /** "For 6am", "at six thirty tomorrow", "for ten minutes". */
    private const val WHEN = "(?: (?:(?:for|at|on|in) )?(?:(?:the )?$TIME_WORD)){0,6}"

    private const val ADVERB = "(?: (?:really|just|actually|probably|definitely|already|still|even|ever|only|usually|normally|always|sometimes|never|honestly|also|once|recently|accidentally|now|then))*"
    private const val VERB = "(?:set up|set|have|had|has|get|got|make|made|create|created|add|added|start|started|put|use|used|need|needed|want|wanted|turn|turned|switch|switched|cancel|cancelled|delete|deleted|" +
        "stop|stopped|change|changed|setting|using|having|(?:need|have|want) to (?:set|have|make|start|put|use))(?: (?:up|on|off|to|out))?"
    private const val WHO = "(?:i|we|you|he|she|they|it|there|anyone|someone|somebody|mum|mom|dad|nana|(?:my|the) (?:wife|husband|partner|son|daughter|kids?|boys?|girls?|flatmate|brother|sister|friend|mate))"

    // ---- What is only about one -----------------------------------------------------------------------------------------

    private val QUESTIONS = listOf(
        // "How do I set an alarm", "why is there an alarm for 6am". Not "why don't you set one", and not "how do I cook rice set a timer".
        regex("^(?:why|when|how|where|what time|what) (?:do|did|does|have|has|had|will|would|should|can|could|didn['\u2019]?t|doesn['\u2019]?t|won['\u2019]?t|hasn['\u2019]?t) $WHO$ADVERB(?: (?:go about|$VERB))? ?$OBJECT"),
        // "What time is it set an alarm for 6am" asks for one.
        regex("^(?:why|when|how|where|what time|what)(?: (?:is|was|are|were|isn['\u2019]?t|wasn['\u2019]?t)|['\u2019]s) there$ADVERB $OBJECT"),
        regex("^(?:why|when|how|where|what time|what)(?: (?:is|was|are|were|did|does|do|will|would|has|have|isn['\u2019]?t|wasn['\u2019]?t|didn['\u2019]?t|doesn['\u2019]?t|won['\u2019]?t|hasn['\u2019]?t)|['\u2019]s) $OWNED"),
        regex("^what (?:does|did) $OBJECT"),
        regex("^how come (?:$WHO$ADVERB $VERB $OBJECT|there(?:['\u2019]s| is) $OBJECT|$OWNED)"),
        regex("^how (?:loud|long|early|late) (?:is|was|are|were) $OWNED"),
        regex("^am i (?:meant|supposed) to (?:have|set) $OBJECT"),
        regex("^how to (?:set|make|create|start|turn|stop|cancel) (?:(?:on|off|up) )?$OBJECT"),
        regex("^why don['\u2019]?t (?:i|we) have $OBJECT"),
        regex("^what (?:happened|happens) to $OBJECT"),
        regex("^who(?: (?:has|had)|['\u2019]s)?$ADVERB $VERB $OBJECT"),
        regex("^(?:do|does|did|don['\u2019]?t|didn['\u2019]?t|should|have|haven['\u2019]?t|had|has|hasn['\u2019]?t) (?:i|we|he|she|they|it|mum|mom|dad)$ADVERB (?!get\\b)$VERB $OBJECT"),
        regex("^(?:did|didn['\u2019]?t|have|haven['\u2019]?t|do) you$ADVERB (?:set|have|got|made|make|put on|put|start|started|create|created|add|added|turn off|turned off|turn on|turned on|cancel|cancelled|delete|deleted) $OBJECT"),
        regex("^do you (?:think|reckon) (?:i|we)$ADVERB (?:should|need|have|ought)(?: to)?(?: (?:set|have|put on|put|make|start|use|need))? $OBJECT"),
        regex("^are you (?:setting|going to set|gonna set) $OBJECT"),
        regex("^(?:is|are|was|were|isn['\u2019]?t|aren['\u2019]?t|wasn['\u2019]?t|does|did|didn['\u2019]?t|doesn['\u2019]?t|will|won['\u2019]?t|has|hasn['\u2019]?t) $OWNED"),
        regex("^(?:is|was|does|did) an? (?:(?:$TIME_WORD|$KIND)[ -]){0,5}$THING$WHEN (?:too|on|off|enough|set|sound(?! (?:good|ok|okay|fine|right|alright)\\b)|make|go|repeat)\\b"),
        regex("^(?:is|are|was|were|isn['\u2019]?t|aren['\u2019]?t|wasn['\u2019]?t) there$ADVERB $OBJECT"),
        regex("^is (?:it|\\d\\S*)(?: ?[ap]m)? too (?:late|early|long|short)(?: to (?:set|have)| for) $OBJECT"),
        regex("^(?:tell|ask|show) me (?:about|if|whether|why|when|how)\\b(?:(?! (?:alarms?|timers?|set|start)\\b) [^ ]+){0,4} $OBJECT"),
    )

    private const val DONT = "(?:don['\u2019]?t|do not|doesn['\u2019]?t|does not|won['\u2019]?t|will not|didn['\u2019]?t|did not|no longer|never)"
    private val REFUSALS = listOf(
        regex("^(?:(?:$WHO|\\p{L}+)$ADVERB )?$DONT$ADVERB (?:think (?:i|we|you) )?(?:need|want|needed|wanted|have(?= to\\b)|require|be needing|be wanting|be using)" +
            "(?:(?: (?:you|me|us))? to (?:set|have|make|start|put|use|put on|turn on))? $OBJECT"),
        regex("^(?:(?:$WHO)$ADVERB )(?:no longer) (?:needs?|wants?) $OBJECT"),
        regex("^(?:don['\u2019]?t|do not) (?:worry about|bother(?: with| about)?) (?:(?:setting|having|making|starting) )?$OBJECT"),
        regex("^$WHO (?:said|told you) (?:$DONT|not to) (?:set|make|start|put on) $OBJECT"),
        // Not "no gym tomorrow alarm for 7am".
        regex("^no(?!.*\\b(?:instead|not)\\b)(?: more)? (?!work\\b)(?:$TIME_WORD[ -]){0,4}(?:$KIND[ -])?$THING"),
        regex("^(?:i|we) (?:never|didn['\u2019]?t|did not) ask(?:ed)? for $OBJECT"),
        regex("^(?:there(?:['\u2019]s| is) )?no need (?:for|to (?:set|have|put|start)) $OBJECT"),
    )

    private const val STATE = "(?:on|off|set|early|late|loud|quiet|annoying|running|going|broken|wrong|done|finished|working|over|gone|enough|silent)"
    private val HAPPENED = regex(
        "$THING$WHEN$ADVERB (?:went|goes off|rang|rings|woke|wakes|beeped|buzzed|vibrated|sounded|failed|stopped|finished|ended|expired|(?:didn|doesn|won|hasn|hadn|couldn|wouldn)['\u2019]?t(?! (?:i|you|we)\\b)(?: wake (?:me|us)(?: up)?)?|did not|keeps|kept" +
            "|(?:is|was|isn['\u2019]?t|wasn['\u2019]?t|are|were|['\u2019]s)(?: (?:already|still|too|so|really|not|always|just|way|very))* $STATE(?! you\\b)|has (?:already |just )?(?:gone|finished|ended|stopped|been))\\b",
    )

    /** "Make sure my alarm is on", "I need it so that my alarm goes off": words before the alarm that ask. */
    private val ASKS_BEFORE = regex("\\b(?:make|made|sure|ensure|see|set|need|want|have|get|can|could|would|please|so|like|that|put|start)\\b")

    private const val IF_I = "(?:if|whether) (?:$WHO|$OWNED)(?! (?:can|could|would|should)\\b)"
    private val REPORTS = listOf(
        regex("^(?:(?:i|we) )?(?:didn['\u2019]?t|did not|never|can['\u2019]?t|cannot|couldn['\u2019]?t|could not) hear $OBJECT"),
        regex("^(?:slept through|missed|(?:(?:i|we) )?(?:woke|got|was|were) up (?:to|before)) $ONE"),
        regex("^there (?:was|were) no (?:(?:$TIME_WORD|$KIND)[ -]){0,5}$THING"),
        regex("^(?!you got\\b)(?:i|we|you|they)(?:['\u2019]ve| have| had)?(?:$ADVERB) (?:have got|have|had|got|set up|set|made|created|started|put on|put|missed|snoozed|ignored|heard|dismissed|cancelled|deleted|changed|used|kept|stopped|know about|turned (?:on|off)|switched (?:on|off)|slept through|woke up (?:to|before)|(?:hate|love|like)(?= (?:my|the|that)\\b)|forgot(?: about)?) $ONE"),
        regex("^(?:i|we|you|they)['\u2019]ve(?: (?:already|just|still|only))* $ONE"),
        regex("^(?:he|she|it|mum|mom|dad|nana|my \\p{L}+|(?!(?:you|can|could|please|sure|first|then|now|just|also|great|cool|bro|mate|jandal)\\b)\\p{L}+)(?:['\u2019]s)?(?: (?:already|just|still|always|usually|also))* (?:has|had|got) $ONE"),
        regex("^(?:he|she|they|mum|mom|dad|nana|my (?:wife|husband|partner|son|daughter|flatmate|brother|sister|mum|dad))(?:['\u2019]s| has)?(?: (?:already|just|always|usually))* (?:set|sets|put on|turned (?:on|off)|cancelled|deleted) $OBJECT"),
        regex("^\\p{L}+(?:['\u2019]s)? already (?:set|has|got|had) $OBJECT"),
        regex("^there(?:['\u2019]s| is| are| was| were|['\u2019]re| wasn['\u2019]?t)(?: (?:already|still))* $OBJECT"),
        regex("^(?:(?:i|we)(?:['\u2019]m| am| was|['\u2019]re| were)? )?(?:wonder|wondering|can['\u2019]?t remember|cannot remember|don['\u2019]?t remember|don['\u2019]?t know|not sure|unsure|forget|forgot) $IF_I$ADVERB(?: $VERB)?(?: $OBJECT)?"),
        regex("^(?:i|we) (?:can['\u2019]?t|cannot|don['\u2019]?t|do|didn['\u2019]?t)? ?remember (?:setting|having|making) $OBJECT"),
        regex("^(?:i['\u2019]?m (?:(?:pretty|quite|fairly) )?sure|(?:i|we) (?:think|thought|guess|reckon|swear|believe|bet|know|knew))(?: that)? (?:i|you|we)(?:['\u2019]ve|['\u2019]d)?$ADVERB (?:set|have set|had set|have got|have|had|got|put on) $OBJECT"),
        regex("^(?:i|we|you) (?:should|could|would)(?:['\u2019]ve| have) (?:set|had|put on|put|made) $OBJECT"),
        regex("^(?:i|we|you)$ADVERB (?:usually|always|normally|sometimes|never|used to) (?:set|have|use|put on) $OBJECT"),
        regex("^(?:thanks|thank you|cheers|ta)(?: heaps| so much| a lot| very much)? for (?:(?:setting|making|putting on|starting|turning on) )?(?!that\\b)$OBJECT"),
    )

    private val UNSURE = listOf(
        // "Never mind an alarm for 6am" and "scrap that alarm for 6am" can be two sentences.
        regex("^(?:never ?mind(?! an?\\b)|forget|skip|ignore|scrap)(?: about)? (?!that\\b|this\\b)(?:(?:setting|having) )?$OBJECT"),
        regex("^(?:$WHO )?$DONT$ADVERB have $OBJECT"),
        regex("^there(?:['\u2019]s| is| are)(?: still)? no(?:t an?)? (?:(?:$TIME_WORD|$KIND)[ -]){0,5}$THING|^there isn['\u2019]?t $OBJECT"),
        regex("^(?:i|we) wish (?:i|we)(?:['\u2019]d)?$ADVERB (?:had set|had|set) $OBJECT"),
        regex("^(?:i|we|you|he|she|mum|dad)(?:['\u2019]ve| have| had| was| were)?$ADVERB (?:forgot|forgotten|meant|going) to (?:set|put on|put|make|start) $OBJECT"),
    )

    private val THING_RE = regex("\\b$THING")

    /** [lead] is what stands before the words about [thing], and [rest] what follows them. */
    private class About(val kind: Kind, val thing: String, val lead: String, val rest: String)

    /** Where a sentence or a part of it starts. */
    private val STARTS = regex("^|[,.!;?]+ ?| (?:and|so|but|because|cause|cos) ")
    private val OPENERS = regex(
        "^(?:(?:and|so|but|oh|ah|ok|okay|well|hey|hi|jandal|um|uh|er|like|look|listen|yes|yeah|yep|no(?=,| (?!you\\b)(?:$WHO|$DONT)\\b)|no thanks|nah|sorry|actually|honestly|anyway|don['\u2019]?t worry(?! about\\b)|i['\u2019]?m (?:good|fine|ok|okay|all good)|all good|it['\u2019]?s (?:ok|okay|fine|all good)" +
            "|this (?:morning|afternoon|evening)|last night|yesterday|today|tomorrow)[, ]+)+",
    )

    /** What [clause] says about the first alarm or timer in it. Null when it may ask for one. */
    private fun about(clause: String): About? = firstSaid(clause)?.takeIf { about ->
        // "There is no alarm for 6am so set one", "I have a 10 minute timer to set". With another time in it the request is for another one.
        val asked = ASKED_BEHIND.find(about.rest)
        if (asked != null && !TIME.containsMatchIn(about.rest.substring(asked.range.first))) return@takeIf false
        // "My alarm didn't go off today set an alarm for 6am": the time is not in what was told, so it belongs to the request.
        val request = ANOTHER_ASKED.find(about.rest) ?: return@takeIf true
        val told = plain(clause).removeSuffix(about.rest) + about.rest.substring(0, request.range.first)
        TIME.containsMatchIn(told.replace(COUNTED, ""))
    }

    private val ANOTHER_ASKED = regex("\\b(?:set|start|put|need|want|make|create|get|can|could)\\b[^,.;!?]*\\b$THING|\\b$THING|\\bwake (?:me|us)(?: up)? (?:at|in)\\b")
    private val ASKED_BEHIND = regex("\\bto (?:set|put on|make|start)$|\\b(?:set|make|put|start|do) (?:one|it|that)\\b|\\bplease \\p{L}|\\bor (?:not|can you|will you)\\b|\\bsame again\\b|\\b(?:want|need) (?:it|one)\\b")
    private val COUNTED = regex("\\b(?:one|two) (?=alarms?\\b|timers?\\b|$)")
    private val TIME = regex("\\d|\\b$NUMBER\\b")

    private fun plain(clause: String) = clause.trim().replace(SPACES, " ").trimEnd('.', '!', '?', ' ')

    private fun firstSaid(clause: String): About? {
        val said = plain(clause)
        val first = THING_RE.find(said) ?: return null
        // "I have a 10 minute timer please" is heard for "I'll have".
        val isPolite = PLEASE.containsMatchIn(said)
        val starts = STARTS.findAll(said).map { it.range.last + 1 }.filter { it <= first.range.first }.toList()
        for (start in starts) {
            val part = said.substring(start).replace(OPENERS, "")
            for ((kind, shapes) in SHAPES) if (kind != Kind.REPORT || !isPolite) for (shape in shapes) {
                val match = shape.find(part) ?: continue
                // Only the first one is looked at: in "alarm for 6am, my alarm didn't go off today" it is asked for.
                val end = said.length - part.length + match.range.last + 1
                if (THING_RE.findAll(said.substring(0, end)).count() <= 1) return About(kind, first.value, said.substring(0, start), said.substring(maxOf(end, first.range.last + 1)))
            }
        }
        val happened = HAPPENED.find(said)?.takeIf { !isPolite && it.range.first == first.range.first } ?: return null
        val before = said.substring(starts.last(), first.range.first).replace(OPENERS, "")
        return if (ASKS_BEFORE.containsMatchIn(before)) null else About(Kind.REPORT, first.value, said.substring(0, first.range.first), said.substring(happened.range.last + 1))
    }

    /** One that still rings may have to stop, "no more alarms" can mean those that are set, and "I forgot my alarm" can be a wish for one. */
    private val MAY_WANT_IT_OFF = regex("\\b(?:keeps?|kept|still|forgot|no more|won['\u2019]?t (?:stop|turn off|shut up)|is\\b.*\\bgoing off)\\b|['\u2019]s going off\\b")
    private val ANY_ONE = regex("\\b(?:an?|any|another) (?:(?:$TIME_WORD|$KIND)[ -]){0,5}$THING")
    private val BEFORE_IT = regex("(?:(?:oh|no|ugh|argh|damn|hey|hi|jandal|so|and|but)[, ]+)*(?:(?:the|my|our|your|his|her|their|that|this|(?:my )?[\\p{L}]+['\u2019]?s) (?:(?:$TIME_WORD|$KIND)[ -]){0,5})?")
    private val WAKE_ME = regex("^ (?:not )?wake (?:me|us)\\b")
    private val AFTER_IT = regex(
        "(?:,? (?:$TIME_WORD|me|us|him|her|them|up|off|again|too|either|anymore|any more|at|on|in|for|yet|once|twice|properly|loud|loudly|quiet|silent|annoying|broken|enough|early|late|so|much|all|now|then|lately|recently" +
            "|yesterday|last|week|weekend|every|day|time|work|school|phone|my|the|(?:not )?go off|to wake(?: me)? up|to get up|going off|sound|noise|at the moment|right))*",
    )

    private val SHAPES = listOf(Kind.UNSURE to UNSURE, Kind.REFUSAL to REFUSALS, Kind.QUESTION to QUESTIONS, Kind.REPORT to REPORTS)
    private val SPACES = Regex("\\s+")
    private val PLEASE = regex("\\bplease$")

    // ---- What the model may do ------------------------------------------------------------------------------------------

    /** "I've got one, right?" says one thing. */
    private val TAG = regex(",? (?:right|eh|(?:haven|don|didn|isn|hasn)['\u2019]?t (?:i|we|you|it|there))$")

    /** More is said than the question or the refusal: "I don't need an alarm for 6am, set one for 7". */
    private val MORE = regex("[,;?.!] *\\S|\\b(?:and|but|instead|only|if|one|i|we|you|cancel|set (?!for\\b)|make|change|turn|can|could)\\b")

    /** True when [text] plainly wants none and asks for nothing else: the model's own call is then asked about ([ClockRequest]). */
    fun wantsNone(text: String): Boolean = about(text)?.let { it.kind != Kind.QUESTION && !hasMore(it) } == true

    private fun hasMore(about: About): Boolean = MORE.containsMatchIn(about.rest.replace(TAG, ""))

    /** For the model such a turn is a question, a refusal or a report, in which nothing may be set. No frame when more is said, or when it is not clear what is wanted. */
    private fun frameOf(clause: String): FallThroughFrame? {
        val about = about(clause)?.takeIf { !hasMore(it) } ?: return null
        return when (about.kind) {
            Kind.QUESTION -> FallThroughFrame.Question
            Kind.REFUSAL -> FallThroughFrame.Negation
            Kind.REPORT -> FallThroughFrame.Statement
            Kind.UNSURE -> null
        }
    }
}
