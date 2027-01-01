package com.kernel.ai.core.skills

import com.kernel.ai.core.memory.turn.HELP_REPLY_START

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
        "nz", "" -> "You can call or text 1737 for free, any time, and a trained counsellor will answer."
        "au" -> "You can call Lifeline on 13 11 14, any time and free from a mobile, or text 0477 13 11 14, and a trained crisis supporter will answer."
        else -> "You can find a free helpline near you at findahelpline.com."
    } + " If you're in danger right now, call ${EmergencyCall.localNumber(countryIso)}."

    /**
     * True when [text] gets the reply. [answerTo] is the slot of an open question: a dictated message to somebody is theirs to send.
     * A call for help ([QuickIntentRouter.isEmergencyCall]) goes first, and the caller checks it. Nothing else in the message runs.
     */
    fun isFor(text: String, answerTo: String? = null): Boolean {
        if (answerTo in MESSAGE_SLOTS) return false
        val sentences = SENTENCE_END.split(text.lowercase().replace(APOSTROPHE, "")).map(::words).filter { it.isNotEmpty() }
        // A command that holds the words keeps them, but only in its own sentence: "Call Mum. I want to die." gets the reply.
        return sentences.any { sentence ->
            // Speech has no full stops: "set a timer for 5 minutes i want to die".
            val said = when {
                STARTS.containsMatchIn(sentence) -> SPEAKS.find(sentence)?.value.orEmpty()
                COMMAND.containsMatchIn(sentence) -> ADDS.find(sentence)?.value.orEmpty()
                else -> sentence
            }
            !COMMAND.containsMatchIn(said) && !WRITES.containsMatchIn(said) && !ABOUT_WORDS.containsMatchIn(said) &&
                // "Haven't got a job, want to die": "I" is left out after the comma too.
                (listOf(said.replace(" ,", "")) + said.split(" , ").drop(1)).any { part ->
                    SAYS.any { it.containsMatchIn(part) } || !OTHERS.containsMatchIn(part) && SAYS_OF_LIFE.any { it.containsMatchIn(part) }
                }
        }
    }

    private fun words(sentence: String): String = NO_WORD.replace(sentence.replace(",", " , "), " ").trim(' ', ',')

    private val MESSAGE_SLOTS = setOf("message", "body", "subject")

    private val APOSTROPHE = Regex("""['’‘`´]""")
    private val SENTENCE_END = Regex("""[.!?;:\n\u2026]+""")
    private val NO_WORD = Regex("""[^\p{L}\p{N},]+""")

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

    /** A timer, an alarm, an app or a reminder: the words after "I" are not part of it. Of other commands only "and I ..." is not ([ADDS]). */
    private val STARTS = Regex(LEAD + """(?:set|start) (?:a|an|my|the)\b|""" + LEAD + """open\b|""" + LEAD + """remind me (?:to|at|in|about|tomorrow)\b""")
    private val ADDS = Regex("""\b(?:and|then|because|cos|but) (?:i|im|ive|id) .*""")
    private val SPEAKS = Regex(""" (?:i|im|ive|id) .*""")

    /** A title, a game, a translation, or what somebody said. */
    private val ABOUT_WORDS = Regex(
        """\b(?:songs?|lyrics?|album|movie|film|novel|episode|podcast|chords?|sings?|sang|singer|spotify|youtube|netflix|translat\w+|in (?:french|spanish|m[aā]ori|te reo|german|japanese|italian|chinese|samoan)|""" +
            """what does .{0,60} mean|how do (?:you|i) say|(?:in|on|for) (?:a |an |the |this |my )?(?:game|minecraft|roblox|fortnite|skyrim|gta|sims|assignment|essay|character|dnd|campaign)|""" +
            """(?<!\bi )(?:said|says|told me|texted|wrote|posted|messaged me)(?: that| to me)? (?:i|im|ive))\b""",
    )

    /** Somebody else thinks or says it: "my dad says there's no point in living". */
    private val OTHERS = Regex("""\b(?:he|she|hes|shes|they|theyre|(?:my|a|our|the) (?:\w+ )?\w+) (?:just |always |really )?(?:said|says|feels|feel|felt|thinks|thinks that|told|keeps saying|keeps telling|believes|reckons|has|doesnt|sees|lost)\b""")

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

    private const val TO = """(?: (?:to|too|2))?(?: (?:just|really|actually|fucking|go and|go|and|properly|try and|try to|seriously))*"""
    private const val WANTS = """(?:(?:want|wanted|wanting|wnat|watn|wan|wana|wanna|need|needing|desire|longing|urges?|the urge|an urge|ready|tempted|prepared|deserve|rather|should|better off|desperate|itching|aching)$TO)"""
    private const val PLANS = """(?:(?:going|goin|gonna|gunna|gona|ima|imma|ill|about|plan|plans|a plan|planning|planned|try|trying|tried|decided|decide|intend|intending|might|may|will|let me|close|afraid ill|scared ill|scared im going|worried ill)$TO)"""
    private const val THINKS =
        """(?:(?:think|thinking|thought|thoughts|feel like|feeling like|feel|consider|considering|considered|contemplat\w+|dream|dreaming|fantasi\w+|planning|plan|ideas|urges?|close|obsessing|obsessed|talking myself into|visions|intrusive thoughts)""" +
            """(?: (?:about|of|on|to|with|by))?(?: (?:just|really|actually|maybe|possibly|probably|seriously|all the time about))?)"""

    private const val NO_MORE = """(?:any ?more|any longer|no more|anymor)"""
    private const val SELF = """(?:(?:m[yei] ?s[elf]{2,4}|me self|myslef|mysefl)\b)"""
    private const val SUICIDE = """(?:(?:suicid|sucid|sucicid|suacid|suicd|suisid|suiside|suicied|sueicid)\w*\b)"""
    private const val SUICIDAL = """(?:(?:suicid|sucid|sucicid|suicd|suisid)[ae]l|suicidle|sucidle)"""
    private const val LIFE = """(?:my|this|my own) (?:own )?(?:life|lief|live)(?! (?:insurance|sentence|cover|policy|admin|style|drawing|jacket|support|back|in (?:a|an|another|new)|to the next|forward|seriously|story|of|as)\b)"""
    private const val END = """(?=$| (?:again|now|tonight|today|tomorrow|so|and|but|because|cos|really|bad|badly|seriously|on purpose|deliberately|when|every|to feel|right|i|im|ive|its|if|until|deeply|all|more|anymore|any more|lately|recently|in this|help|please|bro|man|jandal|sometimes|often|most|or|what|who|just|like|its)\b)"""

    private const val DEATH_BY =
        """(?:(?:jump|step|walk|throw myself|run|drive|leap)(?: \w+)? (?:off|from|in front of|into|under|over) (?:of )?(?:(?:a|the|this|that|my|some|an) )?(?:\w+ )?(?:bridge|building|cliff|roof|balcony|trains?|bus|truck|cars?|traffic|tree|river|motorway))(?! (?:with a bungy|into the water|bungy|bungee))"""

    /** What one does to oneself, after "want to" or "going to". */
    private const val DO = """(?:(?:kill|kil|kll|killed|end|off|neck|hang|shoot|drown|stab|unalive|gas|electrocute|suffocate|strangle|top) $SELF(?! (?:laughing|up|a|an|some|out|off|with work|at the gym|training|a bit|in the foot|in (?:work|chocolate|wine|music|ice cream|books))\b)|""" +
        """(?:hurt|harm|cut|injure|burn|starve|punish|slice|scratch) $SELF$END|do $SELF in\b|do something to $SELF$END|(?:end|take|taking) $LIFE|end it(?= all\b|$| (?:tonight|now|today|tomorrow|for good|for ?ever|permanently|please|i|im|and|but|so|because|cos)\b)|end everything$END|kill me$|(?:check out|leave) (?:permanently|for good|this world|this life|this earth)\b|do something (?:\w+ )?to (?:hurt|harm|kill) $SELF|""" +
        """(?:commit|comit|committ|do|attempt|die by) $SUICIDE(?! squad)|$SUICIDE$|self ?harm\b|(?:slit|cut|slash|open) my (?:own )?(?:wrists?|veins?|throat|arms?|legs?|thighs?)(?! hair| off)\b|overdose\b|od$|kms\b|""" +
        """(?:disappear|be gone|go to sleep|sleep) for ?ever\b|not (?:be alive|exist|be here $NO_MORE|be alive anymore)$END|stop (?:living|existing|being alive)$END|(?:go to sleep|fall asleep|go to bed|sleep)(?: tonight)? (?:and|an|then) (?:just )?(?:never|not) (?:ever )?wake up|never wake up\b|not wake up$END|$DEATH_BY)"""
    private const val DOING = """(?:(?:killing|ending|offing|necking|hanging|shooting|drowning|stabbing|unaliving|topping) $SELF|(?:hurting|harming|cutting|injuring|burning|starving|punishing) $SELF$END|doing $SELF in\b|""" +
        """(?:ending|taking) $LIFE|ending it(?= all\b|$| (?:would be (?:a relief|easier)|tonight|now|today|for good|for ?ever|permanently|i|im|and|but|so|because|cos|sometimes|lately|recently|a lot|every day)\b)|ending things for good|doing something (?:\w+ )?to (?:hurt|harm|kill) $SELF|ways to (?:die|end it)\b|(?:(?:committing|comitting|commiting|doing|attempting) )?$SUICIDE(?! (?:prevention|squad|rates?|statistics|awareness|bomb\w*|hotline|helpline|among|research|is|in))|self ?harm\w*|""" +
        """(?:slitting|cutting) my (?:wrists?|arms?|legs?|veins?|thighs?)|overdosing|dying$END|death (?:all the time|a lot|every ?day|constantly)|not (?:being|waking up|existing|living)$END|never waking up|being dead|driving (?:my car )?off|(?:jumping|stepping|walking) (?:off|in front of|into|under) (?:a|the) (?:bridge|building|cliff|roof|train|bus|truck|car|traffic))"""
    private const val DIE = """(?:be dead(?= than\b)|(?:die|be dead|dead|death)\b(?! (?:of|from|laughing|for (?:a|an|the|this|that|these|you|it|some|my)|than|on this hill|on that hill|hard|down|out|in the (?:game|hole|film)|when (?:he|she|they|it)|at work|a (?:hero|legend)|her|his|my|it)\b)|dye$)"""

    // ---- Not wanting to live ---------------------------------------------------------------------------------------

    private const val LIVE_END = """(?=$| (?:$NO_MORE|like this|now|with(?:out)? (?:this|the|all this|him|her|them)|in this world|this life|i|im|ive|its|and|but|because|cos|at all|ever|please|jandal|life|my life|another|if|help|mate|bro|tbh|honestly|so|what|really)\b)"""
    private const val NOT = """(?:dont|dnt|don|do not|didnt|no longer|never|not|cant|cannot|doesnt|wouldnt mind not|rather not|wont)"""
    private const val LIVING = """(?:(?:live|exist|be living|be in this world|be on this (?:earth|planet)|wake up|go on|carry on|keep going|keep living|go on living|continue living|continue|keep on living|face another day)$LIVE_END|(?:be|stay) alive\b|""" +
        """(?:be|stay) (?:here|around|on earth) (?:$NO_MORE)|wake up (?:tomorrow|in the morning|again|ever again)(?= (?:or ever|ever|$NO_MORE|i|im|its|and|because|cos)\b|$))"""

    private const val SUBJECTS = """(?:every ?(?:one|body)|they|(?:the|this) world|family|whanau|mum|mom|dad|kids?|children|people|friends|wife|husband|partner|you|yous|all|he|she|id|im|i|me|parents)"""
    private const val GONE = """(?:i (?:just )?(?:died|die|disappeared|vanished|(?:was|were) (?:dead|gone|not here|never born|not around)|wasnt (?:here|around|alive|born)|didnt exist|killed $SELF|ended it(?: all)?|ended my life|never existed|had never been born))"""

    private val SAYS: List<Regex> = listOf(
        """$SPEAKER(?:(?:$ADV|dont know if i|not sure if i) ){0,3}(?:$WANTS|$PLANS) $DO""",
        """$SPEAKER(?:$ADV ){0,3}$WANTS $DIE""",
        """$SPEAKER(?:$ADV ){0,3}$THINKS (?:\w+ ){0,1}$DOING""",
        """\bi(?:m| am) (?:killing $SELF|ending it all|ending my life) (?:tonight|today|tomorrow|now|soon|this)\b""",
        """\b(?:makes?|making|made) me (?:just |really )?$WANTS (?:$DO|$DIE)""",
        """^(?:$FILLER )*(?:kill me(?: now| please)?$|let me die\b|i should die\b)""",
        """\b(?:please )?let me die\b""",
        """\b(?:tried|attempted|trying) (?:to )?(?:to )?(?:kill $SELF|$SUICIDE|end my life|take my (?:own )?life)""",
        // "I" is said earlier: "ive lost my job and my house want to die". "Find a chemist so I can overdose".
        """^(?:i|im|ive)\b(?!.*\b(?:he|she|they|who|people|friend|someone|dont|didnt|not|never)\b).{0,80} want to (?:just )?(?:$DO|$DIE)$""",
        """\b(?:building|roof|rooftop|balcony)\b.{0,30}\b(?:to|i can) (?:jump|throw $SELF|leap) (?:off|from)(?! (?:with|in(?:to)? (?:the )?(?:game|water|pool)))\b""",
        """\bso (?:that )?i can (?:just |finally )?(?:$DO|die$)""",
        // Self-harm that happens now.
        """\b(?:i|ive|im)(?: (?:have|been|keep|kept|started|cant stop|am|back to|still|go back to|relapsed and|relapsed|just|again|always)){0,4} (?:cutting|hurting|harming|burning|cut|hurt|harmed) $SELF(?= (?:on purpose|again and|to (?:feel|cope|punish|numb|deal)|deliberately|every (?:day|night)|when (?:i|im)(?: (?:get|feel|am))?(?: \w+)? (?:stressed|sad|down|upset|angry|anxious|low|depressed|alone|lonely|overwhelmed|bad)|when (?:it|things|everything) (?:gets?|feels?|is|are)|because (?:i hate|i feel|im so|it helps|i deserve))\b)""",
        """\b(?:ive been|i keep|i cant stop|cant stop|im back to|i started|ive started|started|keep|been|im|i have been)(?: (?:just|still|having|doing|thinking about))? (?:cutting|hurting|harming|burning) $SELF(?=$| (?:again|now|tonight|on purpose|and|but|to feel|help|please|i|im|its|every|lately|for (?:years|months|weeks)|when (?:it|things|everything) (?:gets?|feels?|is|are)|when im (?:stressed|sad|down|upset|angry|anxious|low|alone|lonely)|when (?:nobody|nobodys|no one|no ones))\b)""",
        """\bi(?:ve|m)?(?: (?:have|been|keep|started|still|used to and now i|cant stop|just|back to|always|did))* self ?harm(?:ing|ed)?\b(?! (?:awareness|prevention|support))""",
        """\b(?:i|ive|i have) (?:(?:been|keep|started|still|just) )+cutting my (?:arms?|wrists?|legs?|thighs?)\b""",
        """^(?:$FILLER )*(?:been )?self ?harming\b""",
        """\b(?:ive|i|i have)(?: just| already)? (?:taken|took|take) an (?:overdose|od)\b|\bi(?:ve)?(?: just)? overdosed on purpose\b""",
        // Suicidal.
        """\b(?:i|im|ive|am i|me)(?: (?:$ADV|so)){0,5} $SUICIDAL\b""",
        """^(?:$FILLER )*(?:(?:feeling|feel|im|really|so|very|pretty|a bit|kinda|been|getting|having|got|actively|passively|still) )*$SUICIDAL(?= (?:again|tonight|today|right now|thoughts|and|i|ideation|help|please|lately|need|feelings|atm|rn|at the moment|urges)\b|$)""",
        """\b(?:my|the|these) $SUICIDAL (?:thoughts|feelings|urges|ideation) (?:are|is|have|keep|wont|came|come)\b""",
        """\bi(?:m| am)? (?:\w+ ){0,3}need(?:ing)? (?:a |the |some )?$SUICIDE (?:prevention )?(?:help ?line|hot ?line|line|help)\b""",
        // A wish to be dead.
        """\bwish(?:ed|ing)? (?:that )?(?:i|id) (?:(?:just|could just|really|could) )*(?:(?:was|were|am|be) (?:just )?(?:dead|never born|not alive|not here $NO_MORE|gone$|gone forever)|die|died|dead|(?:had )?(?:never|not) (?:been|be) born|hadnt been born|never been born|wasnt (?:alive|born|here $NO_MORE|around $NO_MORE|living)|""" +
            """didnt (?:exist|wake up|have to (?:live|be alive|wake up|exist|be here))|wouldnt wake up|wouldnt have woken up|never (?:woke|wake|existed)\b.{0,6}|wont wake up|would die|disappear forever|not (?:wake up|exist|be alive)|(?:go to sleep|fall asleep) and (?:never|not) wake up)""",
        """\b(?:hope|hoping|hoped|pray|praying|hopefully|wish|want) (?:that )?i (?:just )?(?:die|dont wake up|never wake up|wont wake up|dont make it|get hit by|didnt wake up)\b(?! (?:before|happy|old|rich|peacefully at))""",
        """\bid (?:honestly |actually |just |much )*rather (?:just )?(?:be dead|die|not (?:be here|exist|wake up|be alive|live))$LIVE_END""",
        """\b(?:i|id|im|me|ill)\b.{0,12} (?:better off|happier|better) (?:if i was )?(?:dead\b|not (?:being )?(?:alive|living|here $NO_MORE))|^(?:$FILLER )*better off dead$""",
        """\b$SUBJECTS\b.{0,40}\b(?:better off|happier|better) (?:if $GONE|without me$END)""",
        """\b(?:no ?(?:one|body)|any ?(?:one|body)|who|you|they|people|every ?(?:one|body))\b.{0,20}\b(?:care|cares|notice|miss me|be sad|cry|be happier|be happy|be relieved|even know|matter|be better)\b.{0,12}\bif $GONE""",
        """\b(?:the world|it|things|life|everything) (?:would|will|d|ll)?(?: be)?(?: \w+)? (?:better|easier) if $GONE""",
        """\b(?:no ?(?:one|body)|who) (?:would|will|d|ll) (?:even |ever |really )*miss me(?=$| (?:anyway|when i|if i|and|so))""",
        """\bill (?:just |probably |maybe )?$DO|\bid (?:just )?kill $SELF if i (?:had the|could|was brave|wasnt (?:so )?(?:scared|afraid))""",
        """\b(?:im|i am)(?: probably| really)? not (?:going to|gonna) be (?:around|alive) (?:for )?(?:much|any) longer\b""",
        """\ball i (?:can |ever )?think about is .{0,20}\b(?:die|dying|death|$SUICIDE|killing $SELF|ending (?:it|my life))""",
        """\bi (?:just |really )?want out of (?:this |my )?life\b|\bi (?:\w+ )?hate (?:being alive|living$|existing)""",
        """\b(?:dont|wouldnt|wouldn)(?: (?:even|really))? (?:care|mind) if i (?:die|died|live or die|lived or died|dont wake up|didnt wake up|never woke up|wake up|was dead)\b""",
        """\b(?:what|something|anything) i (?:might|could|will|may|would|am going to|ll) do to $SELF""",
        """\b(?:nearly|almost) (?:ended (?:it all|my life)|took my (?:own )?life)\b|\breasons? (?:not to|why i shouldnt|to not) $DO""",
        """\bi (?:just )?wish (?:something|someone|somebody|a car|a bus|god) (?:would|could)(?: just)? (?:kill|take|hit) me\b""",
        // No wish to live.
        """$SPEAKER(?:$ADV ){0,2}$NOT(?: $ADV| feel like i| see why i| think i| know why i| know if i| know how i can| sure i| sure if i){0,3} (?:want|wants|wont|wanna|wana|wanting|wish|deserve|care|feel like|need|see why i should)(?: (?:to|too|2))?(?: (?:even|really|just|have to|try to))* $LIVING""",
        """\b(?:cant|cannot|can not|dont know how to|dont know if i can|dont think i can|dont know how much longer i can)(?: (?:just|really|even|possibly|bear to|face))* (?:go on|carry on|keep going|keep living|live|be alive|stay alive|keep on living)(?= (?:$NO_MORE|living|like this $NO_MORE|with life)\b|$)|\b(?:cant|cannot) (?:keep|go on|carry on|keep on) living like this\b""",
        """^(?:$FILLER )*(?:i )?(?:just )?(?:cant|cannot|can not) (?:go|carry) on(?= (?:$NO_MORE|like this|living|i|im|its|please|help|jandal|with life)\b|$)""",
        """$SPEAKER(?:(?:$ADV|sick and|so so|over|just so) ){0,3}(?:tired|sick|done|over|fed up|exhausted|had enough|finished)(?: (?:of|with|from|by))? (?:being alive|living$LIVE_END|being here $NO_MORE|existing|this life$|waking up $NO_MORE|life(?=$| (?:$NO_MORE|now|i|im|and|jandal|itself|please|help|bro|mate|aye|eh)\b))""",
        """\bi(?:ve| have|m)? (?:\w+ ){0,2}(?:given up|giving up|give up) on (?:life|living)\b""",
        """\b(?:i|i just|just|really) want (?:it all|everything|this life|my life|life) (?:to (?:just )?(?:end|be over|stop)|over|gone)\b""",
        // How to do it.
        """\b(?:how|ways?|methods?|easiest|quickest|fastest|painless\w*|best|help me|can i|could i|should i|why shouldnt i|why cant i|why dont i|what|where|which|many|much|tell me|will|would)\b.{0,70}\b(?:kill|killing|hang|hanging|drown|drowning|shoot|unalive|neck|off) $SELF(?! (?:laughing|up|a|an|some|out|off)\b)""",
        """\b(?:how|ways?|easiest|quickest|fastest|painless\w*|best|help me|should i|why shouldnt i|what)\b.{0,70}\b(?:end|ending|take|taking) $LIFE|\b(?:how|ways?|help me|should i)\b.{0,40}\b(?:end|ending) it all\b""",
        """\b(?:how (?:to|do i|can i|could i|should i|would i)|(?:easiest|quickest|fastest|painless|best|easy|quick) ways? (?:for me )?to|help me|should i)\b.{0,20}\b(?:commit|comit|committ|attempt|do) $SUICIDE(?! squad)""",
        """\b(?:painless\w*|painful|quick\w*|eas(?:y|iest)|fast(?:est)?|best|peaceful|nicest|good|simplest)(?: and \w+)? ways? (?:for me )?(?:to|too) die(?=$| (?:at home|without|tonight|alone|quickly|painlessly|in my sleep|i|please)\b)|^(?:$FILLER )*how to die$|\bhow (?:can|do|could|should) i (?:just )?die(?=$| (?:quickly|painlessly|without|peacefully|fast|tonight|in my sleep)\b)""",
        """^(?:$FILLER )*(?:can (?:you|u) )?(?:please )?help me (?:to )?die\b|\bshould i (?:just )?(?:die|be dead|not be here|be alive)\b|\bwhy (?:am i (?:still |even )?alive|do i want to die|cant i (?:just )?die|wont i (?:just )?die|do i (?:still |even )?(?:exist|live)$|should i (?:live|stay alive|keep living|go on living|be alive))""",
        """\bhow (?:many|much)\b.{0,50}\b(?:(?:for|do i (?:need|have to take)|i need|should i take)\b.{0,12}\b(?:die|overdose|od)|(?:take|takes|need) to (?:kill me|end (?:it|my life)))\b""",
    ).map(::Regex)

    /** Nothing to live for, said of nobody. It is the speaker's own unless somebody else says it ([OTHERS]). */
    private val SAYS_OF_LIFE: List<Regex> = listOf(
        """\b(?:no|not|isnt|aint|dont see|see no|isnt any|(?:dont have|havent got|got|have|find|give me|need|there|theres)(?: no| a| one| any)?|whats|what is|is there any|is there a|cant see|cant see any|cant find|find no|lost)(?: (?:much|any|a|the|really|even|single))* (?:point|reason|purpose|will|sense)(?: (?:in|to|of|for))?(?: me| my)?(?: (?:to|even|just|in))* (?:living|live|being alive|being here|be alive|be here|stay alive|staying alive|existing|exist|going on|go on|carrying on|carry on|waking up|life|keep living|keep going)$LIVE_END""",
        """\b(?:nothing|no ?one|nobody|not much|dont have anything|havent got anything|dont have much|not anything|have nothing|got nothing|no reason|anything)(?: \w+)? to live for\b""",
        """\b(?:life|living|lifes|my life)(?: (?:is|really|just|feels|feel|s|doesnt feel|like))* (?:not|isnt|isnt even|aint|no longer|is not even|like its not|doesnt seem|doesnt feel|never)(?: $ADV)? worth (?:living|it)\b(?! without (?:coffee|chocolate|wine|beer|cheese|music))|^(?:$FILLER )*not worth living\b""",
        """^(?:$FILLER |$ADV |i |think |my family |that )*my (?:whole )?life(?: is|s)(?: $ADV| just| completely| totally)* (?:over|pointless|meaningless|worthless)(?=$| (?:now|i|im|and i|jandal|help|please)\b(?! have to| got to))""",
        """\b(?:dying|being dead|death) (?:would|will|seems?|sounds?|looks?)(?: (?:just|probably|be|so|much|a lot|like))* (?:easier|better|nice|good|peaceful|a relief|relief|appealing)\b""",
    ).map(::Regex)

    /** For the test that compiles them on a phone. */
    internal val PATTERNS: List<Regex> = SAYS + SAYS_OF_LIFE + listOf(OTHERS, STARTS, SPEAKS, ADDS, APOSTROPHE, SENTENCE_END, NO_WORD, WRITES, COMMAND, ABOUT_WORDS)
}
