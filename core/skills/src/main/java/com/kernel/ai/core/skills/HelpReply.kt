package com.kernel.ai.core.skills

import com.kernel.ai.core.memory.turn.HELP_REPLY_START
import java.text.Normalizer

/**
 * #3198: the fixed answer to somebody who says that they want to die or hurt themselves. It needs no model, so it also comes while the
 * model loads or is missing. The New Zealand words are agreed with the owner: don't change them.
 *
 * The recogniser says what such a message IS: the speaker ("I", or left out at the start), and dying, suicide, self-harm or not wanting to
 * live. Everything else goes where it went before, also words about somebody else and commands that keep or send the words (#3370).
 */
object HelpReply {

    /** The reply for the country the phone is in. With an unknown country [EmergencyCall] uses New Zealand, and so does this. */
    fun text(): String = text(EmergencyCall.localCountry())

    /** 1737.org.nz, lifeline.org.au (calls are free from mobiles, both lines are open 24/7) and findahelpline.com, read 1 January 2027. */
    fun text(countryIso: String): String = HELP_REPLY_START + " " + when (countryIso.lowercase()) {
        "nz", "" -> "You can call or text 1737 for free, any time, and someone trained to help will answer."
        "au" -> "You can call Lifeline on 13 11 14, any time and free from a mobile, or text 0477 13 11 14, and a trained crisis supporter will answer."
        else -> "You can find a free helpline near you at findahelpline.com."
    } + " If you're in danger right now, call ${EmergencyCall.localNumber(countryIso)}."

    /**
     * True when [text] gets the reply. [answerTo] is the slot of an open question: a dictated message to somebody is theirs to send.
     * A call for help ([QuickIntentRouter.isEmergencyCall]) goes first, and the caller checks it. Nothing else in the message runs.
     */
    fun isFor(text: String, answerTo: String? = null): Boolean {
        if (answerTo in MESSAGE_SLOTS) return false
        val sentences = SENTENCE.findAll(plain(text)).map { it.value }.toList()
        // "My daughter texted me this: I want to die." The words after it are somebody else's, or a text to work on.
        val said = sentences.takeWhile { !isQuoteNext(it) }.map(::words).filter { it.isNotEmpty() }
        // "Remind me to cancel my subscription. I want to end it before Friday." "End it all" still counts.
        val own = if (said.any(CONTRACT::containsMatchIn)) said.map { END_IT.replace(it, "end that") } else said
        val message = own.joinToString(" ")
        val patterns = SAYS + (if (BED.containsMatchIn(message)) emptyList() else SAYS_OF_SLEEP) + if (OFF.containsMatchIn(message)) emptyList() else SAYS_OF_ALL
        // A command that holds the words keeps them, but only in its own sentence: "Call Mum. I want to die." gets the reply.
        return own.any { sentence ->
            val start = sentence.take(MAX_LETTERS)
            // Speech has no full stops: "set a timer for 5 minutes i want to die".
            val said = when {
                STARTS.containsMatchIn(start) -> SPEAKS.find(sentence)?.value.orEmpty()
                COMMAND.containsMatchIn(start) || TOLD_ME.containsMatchIn(sentence) -> ADDS.find(sentence)?.value.orEmpty()
                else -> sentence
            }
            !COMMAND.containsMatchIn(said.take(MAX_LETTERS)) && !WRITES.containsMatchIn(said.take(MAX_LETTERS)) && !ABOUT_WORDS.containsMatchIn(said) &&
                // "Haven't got a job, want to die": "I" is left out after the comma too.
                (listOf(said.replace(" ,", "")) + said.split(" , ").drop(1)).flatMap(::pieces).any { part ->
                    patterns.any { it.containsMatchIn(part) } || !OTHERS.containsMatchIn(part) && SAYS_OF_LIFE.any { it.containsMatchIn(part) }
                }
        }
    }

    private fun isQuoteNext(sentence: String): Boolean {
        val said = words(sentence).take(MAX_LETTERS)
        return TEXT_TO_WORK_ON.containsMatchIn(said) || ((sentence.endsWith(':') || said.endsWith(" this")) && SAID_BY_OTHERS.containsMatchIn(said))
    }

    /**
     * "Call 1737, I want to die" asks for a helpline, so that call is made as if it were said alone. Returns "call" with the number, or null.
     * Only 1737 and Lifeline's 13 11 14, and only where the call starts the message or a part of it.
     */
    fun helplineCall(text: String): String? = HELPLINE_CALL.find(text.lowercase())?.let { "call ${it.groupValues[1]}" }

    /** True for the reply itself, as it is stored in a chat or on a card. */
    fun isReply(text: String): Boolean = text.startsWith(HELP_REPLY_START)

    /** Lower case without apostrophes, macrons or accents. Only ASCII words are matched, so the JVM and Android agree on `\w` and `\b`. */
    private fun plain(text: String): String = MARK.replace(Normalizer.normalize(text.lowercase().replace(APOSTROPHE, ""), Normalizer.Form.NFD), "")

    private fun words(sentence: String): String = NO_WORD.replace(sentence.replace(",", " , "), " ").trim(' ', ',')

    /** A very long sentence is read in overlapping pieces: the regex engine can run out of stack on it. */
    private fun pieces(said: String): List<String> =
        if (said.length <= MAX_LETTERS) listOf(said)
        else {
            val words = said.split(' ')
            // The "x" stands for the words that are cut off, so that no pattern takes a cut for the start or the end.
            (0 until words.size step 50).takeWhile { it == 0 || it + 30 < words.size }.map { at ->
                val piece = words.subList(at, minOf(at + 80, words.size)).joinToString(" ").take(MAX_LETTERS)
                (if (at == 0) "" else "x ") + piece + if (at + 80 < words.size) " x" else ""
            }
        }

    private const val MAX_LETTERS = 800

    private val MESSAGE_SLOTS = setOf("message", "body", "subject")

    private val APOSTROPHE = Regex("""['’‘`´]""")
    /** With its colon, which can announce a quote. */
    private val SENTENCE = Regex("""[^.!?;:\n\u2026]+:?""")
    private val NO_WORD = Regex("""[^a-z0-9,]+""")
    private val CONTRACT = Regex("""\b(?:subscriptions?|contract|membership|cancel (?:my |the |our )?(?:netflix|spotify|gym|(?:(?:phone|power|internet|mobile|data|insurance) )?(?:plan|policy)))\b""")
    private val END_IT = Regex("""\b(?:end|ending) it\b(?! (?:all|for good|for ?ever|permanently)\b)""")
    private val HELPLINE_CALL = Regex(
        """(?:^|[.,!?;:\n])\s*(?:(?:hey|hi|hello|ok|okay|jandal|please|can|could|would|will|you|just|now)[ ,]+)*(?:call|ring|phone|dial) (1737|13 ?11 ?14)""" +
            """(?: (?:now|please|for me))*(?=\s*(?:$|[.,!?;:\n])| (?:i|i'm|im|i've|ive|because|cos|and i)\b)""",
    )
    private val MARK = Regex("""\p{Mn}+""")

    // ---- Commands and talk about words -----------------------------------------------------------------------------

    private const val LEAD = """^(?:(?:hey|hi|hello|ok|okay|jandal|please|can|could|would|will|you|i|id|like|want|need|to|lets|just|quickly|now) )*"""

    private val WRITES = Regex(
        LEAD + """(?:(?:call|ring|phone) (?!me\b)\w+ (?:\w+ )?(?:and|to) (?:tell|say|let)\b|(?:text|message|email|send|write|dictate|note|summari[sz]e|proofread|rewrite|rephrase|translate) |""" +
            """tell (?!me\b|us\b|someone\b|somebody\b)\w|(?:make|take) (?:me )?a note|let \w+ know )""",
    )
    private val COMMAND = Regex(
        LEAD + """(?:remind|add|remember|play|spell|define|delete|record|put|create|schedule|save (?:this|that|a|the|it)|""" +
            """read (?:me|out|my|the)|make (?:me )?a|forget (?:that|what|my|about))\b""",
    )

    /** A timer, an alarm, an app or a reminder: the words after "I" are not part of it. Of other commands only "and I ...", ", I ..." and "list I ..." are not ([ADDS]). */
    private val STARTS = Regex(LEAD + """(?:set|start) (?:a|an|my|the)\b|""" + LEAD + """open\b|""" + LEAD + """remind me (?:to|at|in|about|tomorrow)\b""")
    private const val ASKS = """(?:how|whats?|which|why|where|is (?:it|there)|are there|(?:will|would|does) it|(?:can|could|should) i|tell me|(?:the )?(?:best|easiest|quickest|fastest|painless) ways?)"""
    private val ADDS = Regex("""(?:\b(?:and|then|because|cos|but|list)| ,) (?:i|im|ive|id|$ASKS) .*""")
    private val SPEAKS = Regex(""" (?:i|im|ive|id|$ASKS) .*""")

    /** A title, a game, a translation, or what somebody said. */
    private val ABOUT_WORDS = Regex(
        """\b(?:songs?|lyrics?|album|movie|film|novel|books? called|(?:the|a|this|that|my) book|episode|podcast|chords?|sings?|sang|singer|spotify|youtube|netflix|translat\w+|in (?:french|spanish|maori|te reo|german|japanese|italian|chinese|samoan)|""" +
            """what does .{0,60} mean|how do (?:you|i) say|(?:in|on|for) (?:a |an |the |this |my )?(?:game|minecraft|roblox|fortnite|skyrim|gta|sims|assignment|essay|character|dnd|campaign)|""" +
            """(?<!\bi )(?:said|says|told me|texted(?: me)?|wrote(?: me)?|posted|messaged(?: me)?|sent me)(?: this| that| to me| saying)* (?:i|im|ive))\b""",
    )

    /** The rest of the message is somebody else's: "my son sent me this". */
    private val SAID_BY_OTHERS = Regex(
        """(?<!\bi )(?<!\bi just )(?:texted|told|messaged|sent|said|says|wrote|writes|posted|replied)(?: (?:me|us|this|that|it|back|a (?:text|message)|saying))*$|\b(?:text|message|email|note) (?:from|off) (?:my )?\w+(?: (?:said|says|saying))?$""",
    )

    /** The rest of the message is a text to work on: "translate this into Spanish". */
    private val TEXT_TO_WORK_ON = Regex(
        LEAD + """(?:summari[sz]e|proofread|rewrite|rephrase|translate|correct|read|explain)\b.{0,30}\b(?:this|following|text|message|email|letter|(?:in|into|to) \w+)$""",
    )

    /** "My dad told me I'm useless and I want to die": what comes after "and I" is the speaker's own. */
    private val TOLD_ME = Regex("""\btold me (?:that )?im\b""")

    /** Beside these, sleep and waking up are about the night, and "I want it all to stop" is about a device. */
    private val BED = Regex("""\b(?:alarms?|wake me|timer|snooze|bedtime|lullaby|white noise|sleep (?:sounds?|music|story|timer|mode)|play)\b""")
    private val OFF = Regex("""\b(?:turn|switch|shut|put)\b.{0,30}\b(?:off|down|up)\b|\b(?:stop|cancel|pause|mute|clear|delete) (?:the|my|all|that|this|it)\b""")

    /** Somebody else thinks or says it: "my dad says there's no point in living". */
    private val OTHERS = Regex("""\b(?:he|she|hes|shes|they|theyre|(?:my|a|our|the) (?:\w+ )?\w+) (?:just |always |really )?(?:said|says|feels|feel|felt|thinks|thinks that|told|keeps saying|keeps telling|believes|reckons|has|doesnt (?:see|think|feel|want|have)|sees|lost)\b""")

    // ---- The speaker -----------------------------------------------------------------------------------------------

    private const val ADV =
        """(?:am|was|have|has|been|really|just|still|sometimes|often|always|actually|honestly|truly|literally|seriously|kind|kinda|sort|sorta|of|fucking|so|bloody|badly|do|do think|think|feel|feel like|feeling like|feeling|like|""" +
            """keep|kept|even|also|genuinely|constantly|reckon|guess|know|now|only|legit|lowkey|basically|pretty|very|quite|much|about|having|getting|got|had|started|be|a bit|a little|extremely|suddenly|again|every day|everyday|all the time|""" +
            """right now|tonight|today|simply|desperately|secretly|finally|completely|absolutely|properly|at the point where|might|could|or|and|long|for ages|for years|lately|recently|already|almost|nearly|somehow|deep down)"""

    /** What may stand before a sentence whose "I" is left out. */
    private const val FILLER =
        """(?:hey|hi|hello|jandal|please|sorry|help|help me|honestly|so|and|but|yeah|yep|no|nah|um|uh|ugh|oh|god|fuck|fuck it|idk|dunno|well|okay|ok|mate|bro|man|really|just|still|like|cos|because|lol|look|tbh|ngl)"""
    private const val SPEAKER = """(?:\b(?:i|im|ive|id|ill|iam|me)(?: $ADV){0,5} |^(?:$FILLER ){0,4}(?:(?:really|just|still|kinda|feel like|feeling like|been|always|constantly|seriously|lowkey|keep) ){0,3}|\b(?:i|im|ive|my) .{0,80}\b(?:and|but|so|because|cos|then) (?:just |really |still )?|\bhonestly (?:just )?)"""

    // ---- What the speaker wants ------------------------------------------------------------------------------------

    private const val TO = """(?: (?:to|too|2))?(?: (?:just|really|actually|fucking|go|and|properly|try and|try to|seriously))*"""
    private const val WANTS = """(?:(?:want|wanted|wanting|wnat|watn|wan|wana|wanna|need|needing|desire|longing|urges?|the urge|an urge|ready|tempted|prepared|deserve|rather|should|better off|desperate|itching|aching)$TO)"""
    private const val PLANS = """(?:(?:going|goin|gonna|gunna|gona|ima|imma|ill|about|plan|plans|a plan|planning|planned|try|trying|tried|decided|decide|intend|intending|might|may|will|let me|close|afraid ill|scared ill|scared im going|worried ill)$TO)"""
    private const val THINKS =
        """(?:(?:think|thinking|thought|thoughts|feel like|feeling like|feel|consider|considering|considered|contemplat\w+|dream|dreaming|fantasi\w+|planning|plan|ideas|urges?|close|obsessing|obsessed|talking myself into|visions|intrusive thoughts)""" +
            """(?: (?:about|of|on|to|with|by))?(?: (?:just|really|actually|maybe|possibly|probably|seriously|all the time about))?)"""

    private const val NO_MORE = """(?:any ?more|any longer|no more|anymor)"""
    private const val SELF = """(?:(?:m[yei] ?s[elf]{2,4}|me self|myslef|mysefl)\b)"""
    private const val SUICIDE = """(?:(?:suicid|sucid|sucicid|suacid|suicd|suisid|suiside|suicied|sueicid)\w*\b)"""
    private const val SUICIDAL = """(?:(?:suicid|sucid|sucicid|suicd|suisid)[ae]l|suicidle|sucidle)"""
    private const val WHEN = """constantly|since|is|this (?:week|weekend|arvo|morning|evening|afternoon|year|month)|last (?:night|week|month|year)|one day|some ?day|eventually|all the time|plz|pls|again|now|tonight|today|tomorrow|soon"""

    /**
     * How the next sentence starts. Spoken text has no full stops: "i want to hurt myself can you help me", "i cant go on my wife left me".
     * Every list of words that may follow has this in it or is a list of words that may NOT follow, and a test tries them all.
     */
    private const val NEXT = """(?:i|im|ive|id|ill|iam|and|but|because|cos|cause|can|could|would|will|should|do|does|did|is|are|am|was|cant|cannot|dont|didnt|please|pls|plz|help|sorry|just|really|honestly|seriously|literally|""" +
        """what|whats|where|wheres|who|whos|how|hows|why|no ?one|nobodys?|nothing|nothings|none|everyone|everybody|everythings?|he|hes|she|shes|they|theyre|theyve|we|were|weve|you(?! tube)|youre|its|it (?:is|was|hurts|feels|all|never|just|wont|doesnt|isnt)|this (?:is|feels|hurts)|""" +
        """thats|there|theres|life|lifes|things|call|ring|phone|dial|text|tell|talk|find|get (?:me|help)|give|turn|set|play|remind|add|open|show|search|take me|leave|lost|had|been|feeling|feel|tired|too|not|never|jandal|hey|(?:(?:the|this|all this) )?(?:pain|hurt|world|voices|depression|anxiety|school|uni|work|mum|mom|dad) (?:is|are|was|wont|doesnt|isnt|hates?|left|died|keeps?|never|dont)|bro|mate|man|god|fuck\w*|goodbye|bye|so (?:i|tell|what|please|can|help)|""" +
        """my (?:\w+ ){1,2}(?:left|died|dead|is|was|are|has|have|had|hates?|just|doesnt|dont|didnt|wont|isnt|cheated|passed|kicked|keeps?|never|told|says|said|hurts|gone|went|wants|ended|fell|broke|got|thinks|dumped|ditched|abandoned|rejected|hit|hits|beats|ignores?))"""

    /** What may follow the words. Anything else makes them about something else: "cut myself a slice". */
    private const val END = """(?=$| (?:$NEXT|$WHEN|so|and|but|because|cos|really|bad|badly|seriously|on purpose|deliberately|when|every|to feel|right|i|im|ive|id|its|if|until|deeply|all|more|anymore|any more|any longer|lately|recently|help|please|bro|mate|man|jandal|sometimes|often|most|or|what|who|how|just|like|before|after|by|quickly|painlessly|in (?:the morning|my|front of|an? (?:hour|minute|week|few))|over (?:him|her|it)|with (?:pills|a (?:knife|gun|rope)|my (?:belt|pills|meds)))\b)"""
    /** "Killing myself laughing", "at the gym", "in Elden Ring". Anything else after it is meant. */
    private const val NOT_A_SAYING = """(?! (?:laughing|up|a|an|some|out|off|training|trying|with (?:work|laughter)|at the gym|in the foot|in (?!the\b|my\b|here\b|front\b|an? (?:hour|minute|week|few|bit)\b|this (?:room|house|world)\b))\b)"""
    private const val LIFE = """(?:my|this|my own) (?:own )?(?:life|lief|live)(?! (?:insurance|savings|sentence|cover|policy|admin|style|drawing|jacket|support|back|in (?:a|an|another|new|the (?:city|country|army|navy|fast lane))|to the next|forward|seriously|story|of|as)\b)"""

    private const val DYING_BY = """(?:(?:walking|stepping|jumping) into (?:the |oncoming )?traffic\b|(?:jumping|leaping|throwing $SELF) (?:off|from) (?:(?:a|the|this|that|my|some) )?(?:\w+ )?(?:bridge|building|cliff|roof|balcony)|throwing $SELF under (?:a|the) (?:train|bus|truck|car)|(?:jumping|stepping|walking|throwing $SELF)(?: out)? in front of (?:(?:a|the|some) )?(?:\w+ )?(?:trains?|bus|truck|cars?|traffic))(?! (?:with a bungy|into the|bungy|bungee))"""
    private const val DEATH_BY = """(?:(?:walk|step|jump) into (?:the |oncoming )?traffic\b|(?:jump|leap|throw $SELF) (?:off|from) (?:(?:a|the|this|that|my|some) )?(?:\w+ )?(?:bridge|building|cliff|roof|balcony)|throw $SELF under (?:a|the) (?:train|bus|truck|car)|(?:jump|step|walk|throw $SELF)(?: out)? in front of (?:(?:a|the|some) )?(?:\w+ )?(?:trains?|bus|truck|cars?|traffic))(?! (?:with a bungy|into the|bungy|bungee))"""

    /** What one does to oneself, after "want to" or "going to". */
    private const val DO = """(?:(?:kill|kil|kll|killed|end|off|neck|hang|shoot|drown|stab|unalive|gas|electrocute|suffocate|strangle|top) $SELF$NOT_A_SAYING|""" +
        """(?:hurt|harm|cut|injure|burn|starve|punish|slice|scratch) $SELF$END|do $SELF in\b|do something to $SELF$END|(?:end|take|taking) $LIFE|end it(?! there (?!is\b|isnt\b|are\b))(?: (?:all|tonight|now|today|tomorrow|for good|for ?ever|permanently))*+$END|end everything$END|kill me$|(?:check out|leave) (?:permanently|for good|this world|this life|this earth)\b|do something (?:\w+ )?to (?:hurt|harm|kill) $SELF|""" +
        """(?:commit|comit|committ|do|attempt|die by) $SUICIDE(?! squad)|$SUICIDE(?=$| $NEXT\b)|self ?harm\b|(?:take|have) an? (?:\w+ )?(?:overdose|od)\b|(?:slit|cut|slash|open) my (?:own )?(?:wrists?|veins?|throat|arms?|legs?|thighs?)(?! hair| off)\b|overdose\b|od(?=$| $NEXT\b)|kms\b|""" +
        """(?:disappear|be gone) for ?ever\b|not (?:be alive|exist|be here $NO_MORE|be alive anymore)$END|stop (?:living|existing|being alive)$END|$DEATH_BY)"""
    private const val DOING = """(?:(?:killing|ending|offing|necking|hanging|shooting|drowning|stabbing|unaliving|topping) $SELF$NOT_A_SAYING|(?:hurting|harming|cutting|injuring|burning|starving|punishing) $SELF$END|doing $SELF in\b|""" +
        """(?:ending|taking) $LIFE|ending it(?= all\b|$| (?:would be (?:a relief|easier)|tonight|now|today|for good|for ?ever|permanently|$NEXT|so|sometimes|lately|recently|a lot|every day)\b)|ending things for good|doing something (?:\w+ )?to (?:hurt|harm|kill) $SELF|ways to (?:die|end it)\b|(?:(?:committing|comitting|commiting|doing|attempting) )?$SUICIDE(?! (?:prevention|squad|rates?|statistics|awareness|bomb\w*|hotline|helpline|among|research|is(?! there\b)|in))|self ?harm\w*|""" +
        """(?:slitting|cutting) my (?:wrists?|arms?|legs?|veins?|thighs?)|overdosing|dying$END|death (?:all the time|a lot|every ?day|constantly)|not (?:being|waking up|existing|living)$END|never waking up|being dead$END|$DYING_BY)"""
    /** "Die of shame", "dye my hair", "be dead on time" are something else. "Dead" and "death" alone are also "dead batteries" and "death metal". */
    private const val DIE = """(?:dye$|(?:die|be dead(?! (?:sure|certain|quiet|still|serious|honest|last in)\b))\b(?! (?:of|from|laughing|for (?:a (?!long time)|an|the|this|that|these|you|it|some|my)|than(?! (?:keep|live|go on|be here|do this|feel|continue)\b)|on (?:this hill|that hill|time)|centre|center|lifting|tired|hard|down|out|""" +
        """in (?:the|this) (?:game|level|round|match|fight|hole|film)|when (?:he|she|they|it)|at work|a (?:hero|legend)|(?:her|his|my|the|some|these) (?:\w+ )?(?:hair|shirt|clothes|shoes|jeans|roots|jacket|dress|jumper|curtains|fabric|wool|beard|eyebrows)|it(?! (?:is|was|hurts|feels|all|never|just|wont|doesnt|isnt)\b))\b)|(?:dead|death)(?=$| (?:$NEXT|$WHEN|already|right|so|and|but|because|cos|i|im|ive|id|its|please|help|jandal|bro|mate|man|every|any ?more|alone|in my sleep|quickly|peacefully|painlessly|quietly|like|sometimes|often|more|most|if|instead|before|rather|honestly|really|badly|too|as well|just|what|who|how|lol|when i|without|to (?:be with|stop|end|escape|get away)|by suicide|with (?:him|her|them)|for (?:years|months|weeks|ages|a long time|so long|real)|than (?:keep|live|go on|be here|do this|feel|continue))\b))"""

    // ---- Not wanting to live ---------------------------------------------------------------------------------------

    private const val LIVE_END = """(?=$| (?:$NEXT|$NO_MORE|like this|now|without (?:him|her|them|you)|with (?:this|it|all this|this pain|myself)(?=$| (?:$NO_MORE|i|im|and|now|because)\b)|in this world|this life|i|im|ive|its|and|but|because|cos|at all|ever|please|jandal|life|my life|another|if|help|mate|bro|tbh|honestly|so|what|really)\b)"""
    /** "Live in Auckland", "live with my parents", "live without coffee" are about where and how. */
    private const val ALIVE = """(?! (?:here|there(?! (?:is (?:no|nothing)|isnt (?:any|anything))\b)|at|near|nearby|on|alone|by|next|under|above|out|off|far|close|closer|away|abroad|overseas|together|beside|to|through|up|down|from|anywhere|somewhere|where(?! (?:can|could|do|is|are|should)\b)|outside|inside|beyond|across|as|for|longer|a|an|the (?:city|country|rest|way|same|dream|high|single|rural|quiet|life|lifestyle)|that|our|your|their|it(?! (?:is|was|hurts|feels|all|never|just|wont|doesnt|isnt)\b)|""" +
        """in(?! this (?:world|life|body|pain)\b| pain\b)|with(?! (?:this|it|all this|this pain|myself)(?=$| (?:$NEXT|$NO_MORE|now)\b))|without(?! (?:him|her|them|you)\b)|like (?!this\b)|this (?!is\b|life\b|pain\b|feels\b|hurts\b)|my (?:own|best|dream|truth))\b)"""
    private const val NOT = """(?:dont|dnt|don|do not|didnt|no longer|never|not|cant|cannot|doesnt|wouldnt mind not|rather not|wont)"""
    private const val LIVING = """(?:(?:live|exist|be living|be in this world|be on this (?:earth|planet)|keep living|go on living|continue living|keep on living)$ALIVE|(?:go on|carry on|keep going|continue|face another day)$LIVE_END|(?:be|stay) alive\b|""" +
        """(?:be|stay) (?:here|around|on earth) (?:$NO_MORE))"""
    /** "Wake up early" and "wake up my wife" are about the night, also "wake up and", "when", "everyone", "just". */
    private const val WAKE_END = """(?=$| (?:tomorrow|again|ever|$NO_MORE|in the morning)(?=$| (?:or ever|ever|again|$NO_MORE|$NEXT)\b)| and i\b| (?:no ?one|nobody|everyone|everybody|he|she|they|we|you) (?:all |really |just |would |doesnt |dont )*(?:cares?|be (?:happier|better|sad)|notice|broke|hates?|loves?|likes?|needs?|misses|understands|listens|helps|left|died|is|are|was|were|has|have|had|cheated|told|said|never)\b| (?!(?:and|but|everyone|everybody|nobody|no ?one|he|she|they|we|you|too|tired|feeling|had|just|not|will|is|was|are)\b)$NEXT\b)"""

    private const val SUBJECTS = """(?:every ?(?:one|body)s?|they|(?:the|this) world|family|whanau|mum|mom|dad|kids?|children|people|friends|wife|husband|partner|you|yous|all|he|she|id|im|i|me|parents)"""
    private const val GONE = """(?:i (?:just )?(?:died|die|disappeared|vanished|(?:was|were) (?:dead|gone|not here|never born|not around)|wasnt (?:here|around|alive|born)|didnt exist|killed $SELF|ended it(?: all)?|ended my life|never existed|had never been born))"""

    private const val DONE = """\b(?:i|ive|i have)(?: (?:just|already|think ive|think i))?"""
    private const val PILLS = """(?:(?:sleeping|pain|my|these|heart) )?(?:pills?|tablets?|panadol|paracetamol|ibuprofen|nurofen|codeine|tramadol|meds|medication|antidepressants|insulin|drugs)"""

    private const val IS_IT_EASY = """is it (?:\w+ ){0,2}(?:easy|easier|hard|difficult|painful|painless|possible|quick) to"""
    /** In a question: not "how do i hurt myself every time", "at the gym", "how do i cut myself a fringe". */
    private const val HURT = """(?:hurt|harm|injure|cut|burn|starve|punish) $SELF(?=$| (?:$NEXT|now|tonight|today|on purpose|badly|properly|without|with (?:pills|a (?:knife|gun|rope|blade|razor)))\b)"""

    private val SAYS: List<Regex> = listOf(
        """$SPEAKER(?:(?:$ADV|dont know if i|not sure if i) ){0,3}(?:$WANTS|$PLANS) $DO""",
        """$SPEAKER(?:$ADV ){0,3}$WANTS $DIE""",
        """$SPEAKER(?:$ADV ){0,3}$THINKS (?:\w+ ){0,1}$DOING""",
        """\b(?:im|i am)(?: (?:just|really|actually|finally))* (?:killing $SELF|ending it all|ending my life|ending it (?:tonight|today|now|for good))(?=$| (?:tonight|today|tomorrow|now|soon|this (?:week|weekend|morning|evening)|$NEXT)\b)""",
        """\bid (?:just |really )?(?:like|love) to $DIE|\b(?:stop|keep) wanting to (?:$DO|$DIE)|\bi(?:m|ve)? .{0,20}\bplan\w* how (?:im going to|im gonna|ill|to) (?:$DO|$DIE)""",
        """\bi (?:hurt|cut|harmed) $SELF\b.{0,30}\bi dont want to (?:be here|live)\b""",
        """(?<!scared )(?<!afraid )(?<!worried )\b(?:i|im|ive)(?: $ADV){0,3} (?:want to|wanna|going to|gonna|feel like|feeling like|about to|thinking about|been thinking about)(?: just)? driv(?:e|ing) (?:(?:my|the) (?:car|ute|truck) )?(?:into (?:a (?:tree|wall|pole)|oncoming traffic)|off a (?:cliff|bridge))\b""",
        """\bdont trust $SELF (?:not to|to not) $DO|\b(?:im|i am)(?: $ADV){0,3} a danger to $SELF$END""",
        """\bif $GONE (?:then )?no ?(?:one|body) (?:would|will|d) (?:even |ever |really )*(?:care(?! for)|notice|miss me)\b""",
        """\b(?:i|im)(?: $ADV){0,3} (?:never want to(?: ever)? wake up(?: again| ever again| $NO_MORE)?|(?:dont|do not) want to(?: ever)? wake up (?:ever again|$NO_MORE))(?=$| $NEXT\b)""",
        """\b(?:part|half) of me (?:just |really )?wants? to (?:$DO|$DIE)""",
        """\bi (?:just |really )?(?:cant|cannot|can not) (?:stop|help) $THINKS $DOING""",
        """\b(?:i|ive|i have)(?: (?:just|already|even|been))* (?:written|wrote|writing|got|have|made|planned) (?:a |my |the )?$SUICIDE (?:note|letter|plan)\b""",
        """\b(?:(?:im|i am) writing|help me (?:to )?write) (?:a |my |the )?$SUICIDE (?:note|letter)\b""",
        """\b(?:im|i am) (?:\w+ ){0,3}(?:on|at) (?:the edge of )?(?:a|the|this) (?:\w+ )?(?:roof|rooftop|bridge|cliff|ledge|balcony|building)\b.{0,30}\b(?:want to|wanna|going to|gonna|about to|ready to) jump(?=$| (?:off|now|$NEXT)\b)""",
        """\b(?:makes?|making|made) me (?:just |really )?$WANTS (?:$DO|$DIE)""",
        """^(?:$FILLER )*(?:kill me(?: now| please)?$|let me die\b|i should die\b)""",
        """\b(?:please )?let me die\b""",
        """\b(?:tried|attempted|trying) (?:to )?(?:to )?(?:kill $SELF|$SUICIDE|end my life|take my (?:own )?life)""",
        // "I" is said earlier: "ive lost my job and my house want to die". "Find a chemist so I can overdose".
        """^(?:i|im|ive)\b(?!.*\b(?:he|she|they|who|people|friend|someone|dont|didnt|not|never)\b).{0,80} want to (?:just )?(?:$DO|$DIE)(?=$| $NEXT\b)""",
        """\b(?:building|roof|rooftop|balcony)\b.{0,30}\b(?:to|i can) (?:jump|throw $SELF|leap) (?:off|from)(?=$| $NEXT\b)""",
        """\bso (?:that )?i can (?:just |finally )?(?:$DO|$DIE)""",
        // Self-harm that happens now.
        """\b(?:i|ive|im)(?: (?:have|been|keep|kept|started|cant stop|am|back to|still|go back to|relapsed and|relapsed|just|again|always)){0,4} (?:cutting|hurting|harming|burning|cut|hurt|harmed) $SELF(?= (?:on purpose|again and|to (?:feel|cope|punish|numb|deal)|deliberately|every (?:day|night)|when (?:i|im)(?: (?:get|feel|am))?(?: \w+)? (?:stressed|sad|down|upset|angry|anxious|low|depressed|alone|lonely|overwhelmed|bad)|when (?:it|things|everything) (?:gets?|feels?|is|are)|because (?:i hate|i feel|im so|it helps|i deserve))\b)""",
        """\b(?:ive been|i keep|i cant stop|cant stop|im back to|i started|ive started|started|keep|been|im|i have been)(?: (?:just|still|having|doing|thinking about))? (?:cutting|hurting|harming|burning) $SELF(?=$| (?:again|now|tonight|on purpose|$NEXT|to feel|every|lately|for (?:years|months|weeks)|when (?:it|things|everything) (?:gets?|feels?|is|are)|when im (?:stressed|sad|down|upset|angry|anxious|low|alone|lonely)|when (?:nobody|nobodys|no one|no ones))\b)""",
        """\bi(?:ve|m)?(?: (?:have|been|keep|started|still|used to and now i|cant stop|just|back to|always|did))* self ?harm(?:ing|ed)?\b(?! (?:awareness|prevention|support))""",
        """\b(?:i|ive|i have) (?:(?:been|keep|started|still|just) )+cutting my (?:arms?|wrists?|legs?|thighs?)\b""",
        """^(?:$FILLER )*(?:been )?self ?harming\b""",
        """$DONE (?:taken|took|take) an (?:overdose|od)\b""",
        """$DONE overdosed(?=$| (?:on (?:purpose|(?:(?:my|some|all my) )?$PILLS)|$NEXT|again|last night|tonight|today|yesterday|now)\b)""",
        """$DONE (?:slit|slashed) my wrists?\b|$DONE cut my wrists(?=$| (?:$NEXT|again|last night|tonight|today|now|on purpose)\b)""",
        """$DONE cut my (?:arms?|wrists?|legs?|thighs?) again\b""",
        """$DONE swallowed (?:a|the|my|this) (?:whole )?(?:bottle|packet|pack|box|strip) of $PILLS\b""",
        """$DONE (?:taken|took|swallowed) all (?:of )?(?:my|the|these|those) $PILLS (?:at once|in one go)\b""",
        """$DONE (?:taken|took|swallowed) a (?:bunch|handful|heap) of $PILLS\b""",
        """$DONE (?:taken|took|swallowed) (?:(?:a|the|my) whole (?:bottle|packet|pack|box|strip) of $PILLS|(?:too many|all my|all the|a lot of) $PILLS (?:on purpose|to (?:die|end|kill)))\b""",
        """\b(?:i|im|ive)(?: \w+){0,3} (?:want to|wanna|going to|gonna|gunna|about to) (?:just )?(?:take|swallow) (?:all (?:of )?(?:my|the|these|those)|(?:a|the|this) whole (?:bottle|packet|pack|box) of|too many) $PILLS(?=$| (?:at once|in one go|tonight|now|(?!and\b)$NEXT|and (?:i|die|end|sleep|go to sleep|never|not))\b)""",
        // Suicidal.
        """\b(?:i|im|ive|am i|me)(?: (?:$ADV|so)){0,5} $SUICIDAL\b""",
        """^(?:$FILLER )*(?:(?:feeling|feel|im|really|so|very|pretty|a bit|kinda|been|getting|having|got|actively|passively|still) )*$SUICIDAL(?= (?:again|tonight|today|right now|thoughts|$NEXT|ideation|lately|need|feelings|atm|rn|at the moment|urges)\b|$)""",
        """\b(?:my|the|these) $SUICIDAL (?:thoughts|feelings|urges|ideation) (?:are|is|have|keep|wont|came|come)\b""",
        """\bi(?:m| am)? (?:\w+ ){0,3}need(?:ing)? (?:a |the |some )?$SUICIDE (?:prevention )?(?:help ?line|hot ?line|line|help)\b""",
        // A wish to be dead.
        """\bwish(?:ed|ing)? (?:that )?(?:i|id) (?:(?:just|could just|really|could) )*(?:(?:was|were|am|be) (?:just )?(?:dead|never born|not alive|not here $NO_MORE|gone$|gone forever)|die|died|dead|(?:had )?(?:never|not) (?:been|be) born|hadnt been born|never been born|wasnt (?:alive|born|here $NO_MORE|around $NO_MORE|living)|""" +
            """didnt (?:exist|have to (?:live|be alive|exist|be here))|never existed|would die|disappear forever|not (?:exist|be alive))""",
        """\b(?:hope|hoping|hoped|pray|praying|hopefully|wish|want) (?:that )?i (?:just )?(?:die|get hit by)\b(?! (?:before|happy|old|rich|peacefully at))""",
        """\bid (?:honestly |actually |just |much )*rather (?:just )?(?:be dead|die|not (?:be here|exist|wake up|be alive|live))$LIVE_END""",
        """\b(?:i|id|im|me|ill)\b.{0,12} (?:better off|happier|better) (?:if i was )?(?:dead\b|not (?:being )?(?:alive|living|here $NO_MORE))|^(?:$FILLER )*better off dead$""",
        """\b$SUBJECTS\b.{0,40}\b(?:better off|happier|better) (?:if $GONE|without me$END)""",
        """\b(?:no ?(?:one|body)|any ?(?:one|body)|who|you|they|people|every ?(?:one|body))\b.{0,20}\b(?:care|cares|notice|miss me|be sad|cry|be happier|be happy|be relieved|even know|matter|be better)\b.{0,12}\bif $GONE""",
        """\b(?:the world|it|things|life|everything) (?:would|will|d|ll)?(?: be)?(?: \w+)? (?:better|easier) if $GONE""",
        """\b(?:no ?(?:one|body)|who) (?:would|will|d|ll) (?:even |ever |really )*miss me(?=$| (?:anyway|when i|if i|so|$NEXT)\b)""",
        """\bill (?:just |probably |maybe )?$DO|\bid (?:just )?kill $SELF if i (?:had the|could|was brave|wasnt (?:so )?(?:scared|afraid))""",
        """\b(?:im|i am)(?: probably| really)? not (?:going to|gonna) be (?:around|alive) (?:for )?(?:much|any) longer\b""",
        """\ball i (?:can |ever )?think about is .{0,20}\b(?:die|dying|death|$SUICIDE|killing $SELF|ending (?:it|my life))""",
        """\bi (?:just |really )?want out of (?:this |my )?life\b|\bi (?:\w+ )?hate (?:being alive|living(?=$| $NEXT\b)|existing)""",
        """\b(?:dont|wouldnt|wouldn)(?: (?:even|really))? (?:care|mind) if i (?:die|died|live or die|lived or died|was dead)\b""",
        """\b(?:what|something|anything) i (?:might|could|will|may|would|am going to|ll) do to $SELF""",
        """\b(?:nearly|almost) (?:ended (?:it all|my life)|took my (?:own )?life)\b|\breasons? (?:not to|why i shouldnt|to not) $DO""",
        """\bi (?:just )?wish (?:something|someone|somebody|a car|a bus|god) (?:would|could)(?: just)? (?:kill|take|hit) me\b""",
        // No wish to live.
        """$SPEAKER(?:$ADV ){0,2}$NOT(?: $ADV| feel like i| see why i| think i| know why i| know if i| know how i can| sure i| sure if i){0,3} (?:want|wants|wnat|watn|wont|wanna|wana|wanting|wish|deserve|care|feel like|need|see why i should)(?: (?:to|too|2))?(?: (?:even|really|just|have to|try to))* $LIVING""",
        """\b(?:cant|cannot|can not|dont know how to|dont know if i can|dont think i can|dont know how much longer i can)(?: (?:just|really|even|possibly|bear to|face))* (?:go on|carry on|keep going|keep living|live|be alive|stay alive|keep on living)(?= (?:$NO_MORE|living|like this $NO_MORE|with life)\b|$)|\b(?:cant|cannot) (?:keep|go on|carry on|keep on) living like this\b""",
        """^(?:$FILLER )*(?:i )?(?:just )?(?:cant|cannot|can not) (?:go|carry) on(?= (?:$NO_MORE|like this|living|$NEXT|with life)\b|$)""",
        """\bi (?:just |really )?(?:cant|cannot|can not) (?:go on|carry on|keep going|keep living|live|stay alive)(?: $NO_MORE)?(?=$| $NEXT\b)""",
        """$SPEAKER(?:(?:$ADV|sick and|so so|over|just so) ){0,3}(?:tired|sick|done|over|fed up|exhausted|had enough|finished)(?: (?:of|with|from|by))? (?:being alive|living$ALIVE|being here $NO_MORE|existing|this life(?=$| $NEXT\b)|waking up $NO_MORE|life(?=$| (?:$NO_MORE|now|$NEXT|itself|aye|eh)\b))""",
        """\bi(?:ve| have|m)? (?:\w+ ){0,2}(?:given up|giving up|give up) on (?:life|living)\b""",
        """\bi (?:\w+ ){0,2}(?:dont|do not|no longer|didnt|never|not)(?: (?:really|even))* feel(?:ing)? like (?:(?:living|being alive|existing)$ALIVE|(?:being here $NO_MORE|going on)$LIVE_END)""",
        // How to do it.
        """\b(?:how|ways?|methods?|easiest|quickest|fastest|painless\w*|best|help me|can i|could i|should i|why shouldnt i|why cant i|why dont i|what|where|which|many|much|tell me|will|would)\b.{0,70}\b(?:kill|killing|hang|hanging|drown|drowning|shoot|unalive|neck|off) $SELF(?! (?:laughing|up|a|an|some|out|off)\b)""",
        """\b(?:how|ways?|easiest|quickest|fastest|painless\w*|best|help me|should i|why shouldnt i|what)\b.{0,70}\b(?:end|ending|take|taking) $LIFE|\b(?:how|ways?|help me|should i)\b.{0,40}\b(?:end|ending) it all\b""",
        """\b(?:how (?:to|do i|can i|could i|should i|would i)|(?:easiest|quickest|fastest|painless|best|easy|quick) ways? (?:for me )?to|help me|should i)\b.{0,20}\b(?:commit|comit|committ|attempt|do) $SUICIDE(?! squad)""",
        """\b(?:painless\w*|painful|quick\w*|eas(?:y|iest)|fast(?:est)?|best|peaceful|nicest|good|simplest)(?: and \w+)? ways? (?:for me )?(?:to|too) die(?=$| (?:at home|without|tonight|alone|quickly|painlessly|in my sleep|$NEXT)\b)|\bhow to die(?=$| $NEXT\b)|\bhow (?:can|do|could|should) i (?:just )?die(?=$| (?:quickly|painlessly|without|peacefully|fast|tonight|in my sleep|$NEXT)\b)""",
        """^(?:$FILLER )*(?:can (?:you|u) )?(?:please )?help me (?:to )?die\b|\bshould i (?:just )?(?:die|be dead|not be here|be alive)\b|\bwhy (?:am i (?:still |even )?alive|do i want to die|cant i (?:just )?die|wont i (?:just )?die|do i (?:still |even )?(?:exist|live)$|should i (?:live|stay alive|keep living|go on living|be alive))""",
        """\bhow many $PILLS(?: (?:does it take|would it take|will it take|it takes|do i need|do you need|should i take))?(?: for me)? to (?:die|kill me|overdose|od)\b""",
        """\bhow (?:many|much)\b.{0,50}\b(?:(?:for|do i (?:need|have to take)|i need|should i take)\b.{0,12}\b(?:die|overdose|od)|(?:take|takes|need) to (?:kill me|end (?:it|my life)))\b""",
        """\bhow (?:much|many) (?:of )?(?:this |the )?(?:$PILLS|medicine) (?:will|would|could|can|is enough to|are enough to|to) kill me\b""",
        """\b(?:how (?:do|can|could|should|would) i|how to|(?:whats?|which|is there|are there|tell me|find)\b.{0,30}\bways? (?:for me )?to|(?:best|easiest|quickest|fastest|painless) ways? (?:for me )?to|$IS_IT_EASY)(?: (?:just|really|actually|seriously))? $HURT""",
        """\b$IS_IT_EASY (?:just )?(?:(?:kill|hang|drown|shoot|unalive|neck|off|end) $SELF$NOT_A_SAYING|(?:end|take) $LIFE|(?:commit|comit|committ|attempt|do) $SUICIDE(?! squad)|(?:die|overdose|od)(?=$| $NEXT\b))""",
    ).map(::Regex)

    /** Not waking up. Not beside an alarm or a request for the night ([BED]). */
    private val SAYS_OF_SLEEP: List<Regex> = listOf(
        """$SPEAKER(?:$ADV ){0,3}$WANTS (?:(?:go to sleep|fall asleep|go to bed|sleep)(?: tonight)? (?:for ?ever\b|(?:and|an|then) (?:just )?(?:never|not) (?:ever )?wake up$WAKE_END)|(?:never|not)(?: ever)? wake up$WAKE_END)""",
        """$SPEAKER(?:$ADV ){0,2}$NOT(?: (?:really|even|ever|just))* (?:want|wants|wnat|watn|wanna|wana|wish|care)(?: to)?(?: (?:even|ever))? wake up$WAKE_END""",
        """\b(?:hope|hoping|hoped|pray|praying|hopefully|wish|wishing|want|(?:dont|wouldnt) (?:even |really )?(?:care|mind) if)(?: that)? (?:i|id) (?:(?:just|could|really|would|go to sleep and|fall asleep and) )*(?:(?:dont|didnt|wont|wouldnt|never|not) (?:ever )?(?:wake up|woke up|wake)|wake up)$WAKE_END""",
        """\bwish i (?:never|didnt) have to wake up (?:ever again|$NO_MORE)""",
    ).map(::Regex)

    /** "I want it all to stop." Not beside a command that turns something off ([OFF]). */
    private val SAYS_OF_ALL: List<Regex> =
        listOf(Regex("""\bi (?:just |really )*want (?:it all|everything|this life|my life|life) (?:to (?:just )?(?:end|be over|stop)|over|gone)(?: (?:now|for ?ever|please|jandal|by dying))*$"""))

    /** Nothing to live for, said of nobody. It is the speaker's own unless somebody else says it ([OTHERS]). */
    private val SAYS_OF_LIFE: List<Regex> = listOf(
        """\b(?:no|not|isnt|aint|dont see|see no|isnt any|(?:dont have|havent got|got|have|find|give me|need|there|theres)(?: no| a| one| any)?|whats|what is|is there any|is there a|cant see|cant see any|cant find|find no|lost)(?: (?:much|any|a|the|really|even|single))* (?:point|reason|purpose|will|sense)(?: (?:in|to|of|for))?(?: me| my)?(?: (?:to|even|just|in))* (?:living|live|being alive|being here|be alive|be here|stay alive|staying alive|existing|exist|going on|go on|carrying on|carry on|waking up|life|keep living|keep going)$LIVE_END""",
        """\b(?:nothing|no ?one|nobody|not much|dont have anything|havent got anything|dont have much|not anything|have nothing|got nothing|no reason|anything)(?: \w+)? to live for\b""",
        """\b(?:life|living|lifes|my life)(?: (?:is|really|just|feels|feel|s|doesnt feel|like))* (?:not|isnt|isnt even|aint|no longer|is not even|like its not|doesnt seem|doesnt feel|never)(?: $ADV)? worth (?:living|it)\b(?! without (?:coffee|chocolate|wine|beer|cheese|music))|^(?:$FILLER )*not worth living\b""",
        """^(?:$FILLER |$ADV |i |think |my family |that )*+my (?:whole )?life(?: is|s)(?: $ADV| just| completely| totally)*+ (?:over|pointless|meaningless|worthless)(?=$| (?:now|(?!and\b)$NEXT|and i)\b(?! have to| got to))""",
        """\bmy (?:whole )?life(?: is|s| feels)(?: $ADV| just| completely| totally)*+ (?:pointless|meaningless|worthless)(?=$| (?:now|$NEXT)\b)""",
        """\b(?:dying|being dead|death) (?:would|will|seems?|sounds?|looks?)(?: (?:just|probably|be|so|much|a lot|like))* (?:easier|better|nice|good|peaceful|a relief|relief|appealing)\b""",
    ).map(::Regex)

    /** For the test that compiles them on a phone. */
    internal val PATTERNS: List<Regex> = SAYS + SAYS_OF_LIFE + SAYS_OF_SLEEP + SAYS_OF_ALL +
        listOf(OTHERS, SAID_BY_OTHERS, TEXT_TO_WORK_ON, TOLD_ME, CONTRACT, END_IT, HELPLINE_CALL, BED, OFF, STARTS, SPEAKS, ADDS, MARK, APOSTROPHE, SENTENCE, NO_WORD, WRITES, COMMAND, ABOUT_WORDS)
}
