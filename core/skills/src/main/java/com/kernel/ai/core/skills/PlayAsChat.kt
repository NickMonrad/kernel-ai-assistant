package com.kernel.ai.core.skills

/**
 * #2938: "I play netball on Tuesdays" says what a person plays. The media patterns take everything after "play", so it opened the media apps.
 *
 * A "play" is chat only when a person is its subject AND a sport, a game or an instrument is the whole of what they play. Both are read
 * from closed lists, so everything else keeps its route: "play guitar music", "I'm tired play some jazz", "I love this band play their new
 * album", "can we play Crowded House". One "play" that may be a request, or any other word that asks for media, keeps the route of the
 * whole message.
 *
 * Regex is Android ICU-safe: no lookbehind and no inline flags, and the words of a repeated group never overlap.
 */
object PlayAsChat {

    private const val MAX_READ = 1_000

    private val PLAY = re("""\b(?:play|plays|played|playing)\b""")

    // ---- What is played --------------------------------------------------------------------------------------------

    private const val AMOUNT = """(?:(?:(?:a\s+(?:bit|lot|little\s+bit|game|round)|lots|heaps|games|rounds)\s+of|some|more|(?:too|so)\s+(?:many|much)|a\s+little|two|three|four|five|social|competitive|professional|indoor|beach|mixed)\s+)?"""

    /** No "the", and "touch" only before a day ("on Wednesdays"), as Touch is a song: "play the cricket" is the broadcast. */
    private const val SPORT =
        """(?:(?:mini\s+)?golf|(?:table\s+)?tennis|ping\s+pong|squash|padel|pickleball|badminton|cricket|netball|volleyball|basketball|baseball|softball|futsal|""" +
            """(?:touch|ripper|club)\s+(?:rugby|footy|football)|touch(?=\s+on\s+(?:(?:a|the)\s+)?(?:(?:mon|tues|wednes|thurs|fri|satur|sun)days?|weekends?)\b)|rugby(?:\s+(?:league|union|sevens))?|league|footy|football|soccer|(?:ice\s+|underwater\s+)?hockey|""" +
            """(?:lawn\s+|indoor\s+)?bowls|water\s+polo|lacrosse|ultimate\s+frisbee|frisbee|sports?)"""
    private const val GAME =
        """(?:(?:(?:board|card|video|computer|online)\s+)?games|cards|chess|draughts|checkers|scrabble|monopoly|poker|bridge|euchre|uno|snap|yahtzee|sudoku|solitaire|cluedo|catan|""" +
            """backgammon|dominoes|mah-?jong|bingo|housie|charades|darts|snooker|pool|tag|catch|hide\s+and\s+seek|minecraft|fortnite|roblox|mario\s+kart|dungeons\s+and\s+dragons)"""
    private const val INSTRUMENT =
        """(?:(?:the|an?|any|my|our|his|her|their)\s+)?(?:(?:second|first|musical|electric|acoustic|classical|bass|lead|rhythm|double|french|tenor|alto)\s+)?""" +
            """(?:guitar|piano|drums|drum\s+kit|violin|fiddle|viola|cello|bass|ukulele|uke|flute|recorder|clarinet|oboe|bassoon|saxophone|sax|trumpet|trombone|tuba|cornet|horn|""" +
            """keyboards?|harmonica|accordion|banjo|mandolin|bagpipes|harp|organ|xylophone|marimba|instruments?)"""

    /** What may follow it. In "guitar music", "football songs" and "piano man" something else is played, so those never match. */
    private const val END =
        """(?=\s*(?:$|[.,;:!?\u2026])|\s+(?:with|without|at|in|for|on|against|as|like|to|since|from|during|after|before|until|till|when|while|if|unless|because|cos|so|but|and|or|than|""" +
            """too|well|really|very|quite|pretty|better|best|badly|again|any\s?more|properly|together|professionally|competitively|regularly|often|sometimes|every|each|most|all|""" +
            """once|twice|three|now|this|next|last|today|tomorrow|tonight|yesterday|outside|online|there|here|instead|yet|still|later|(?:mon|tues|wednes|thurs|fri|satur|sun)days?|""" +
            """the|i|i'm|my|it|it's|we|our|he|she|they|his|her|someone|everyone|what|which|how|do|should|is|eh)\b)"""

    /** Group 1 is a sport, group 2 a game, group 3 an instrument. */
    private val WHAT = re("""^\s+$AMOUNT(?:($SPORT)|($GAME)|($INSTRUMENT))$END""")

    /** A game or an instrument without "the" can start a title: "Piano in the Dark", "Games Without Frontiers". See [mayBeTitle]. */
    private val TITLE_GOES_ON = re("""^\s+(?:in|on|at|for|with|without|to|from|like|as|against|after|before|during|until|of|all|every|now|here|there|still|the|my|we|i)\b""")
    private val WISHED = re("""\b(?:can|could|will|would|may|might|shall|should|want|wants|wanted|likes?|loves?)\b""")

    // ---- Who plays -------------------------------------------------------------------------------------------------

    private const val OFTEN =
        """(?:always|usually|often|sometimes|mostly|mainly|only|also|still|both|all|never|already|just|really|normally|generally|currently|regularly|actually|even|rarely|hardly|occasionally)"""
    private const val MAY =
        """(?:don't|do|does|doesn't|didn't|did|can|can't|cannot|could|couldn't|will|won't|would|wouldn't|might|may|should|shouldn't|must|not)"""
    private const val BEFORE_PLAY = """(?:(?:$OFTEN|$MAY)\s+){0,4}$"""

    private const val PEOPLE =
        """(?:kids?|child|children|sons?|daughters?|boys?|girls?|brothers?|sisters?|siblings|mum|mom|dad|parents|wife|husband|partner|boyfriend|girlfriend|family|whānau|whanau|tamariki|""" +
            """mokopuna|moko|cousins?|nephews?|nieces?|uncles?|aunt(?:y|ie)?|nan|nana|grandma|grandad|granddad|grandkids|grandsons?|granddaughters?|grandparents|friends?|mates?|flatmates?|""" +
            """workmates?|colleagues?|neighbours?|neighbors?|students?|teacher|team|class|twins?|guys|lads|people)"""
    private const val WHOSE = """(?:(?:both|all|some|most|one|two|three)\s+(?:of\s+)?)?(?:my|our|his|her|their|your|the|[\p{L}]+'s)\s+"""
    /** "My kids", "Sarah's brother". Not "someone": in "someone play piano" it is who is asked. */
    private const val PERSON = """(?:$WHOSE(?:[\p{L}-]+\s+)?$PEOPLE|people)"""

    /** Where a sentence or a part of one starts. "I miss my kids play the piano" has none before "my kids", so it stays a request. */
    private const val START =
        """(?:^|[.,;:!?]\s*|\b(?:and|but|because|cos|so|if|when|whenever|while|since|unless|that|as|though|although|where|many|most|think|know|says?|said|guess|reckon|hope|""" +
            """hi|hey|well|yeah|yes|no|also|oh|do|does|did|can|could|will|would|should)\s+)"""

    /** "I play", "we always play", "who can play". A word before it can make it a question for Jandal, see [ASKS_IF_MAY]. */
    private val PRONOUN = re("""(?:^|[^\p{L}'])(?:(?:i|we|they|he|she)(?:'ll|'d)?|who)\s+$BEFORE_PLAY""")
    private val ASKS_IF_MAY = setOf("can", "can't", "could", "couldn't", "may", "might", "shall", "will", "would", "must")
    private val HOW = setOf("how", "why", "when", "where")

    /** "If you already play", "do you play". Never "can you play" or "I want you to play". */
    private val YOU = re("""\b(?:if|when|since|because|although|though|unless|while|do|did|where)\s+you\s+(?:$OFTEN\s+){0,2}$""")

    /** "My kids play", "my wife and my son play", "the kids at school play". */
    private val PEOPLE_PLAY =
        re("""$START(?:me\s+and\s+)?$PERSON(?:\s+and\s+(?:$PERSON|$PEOPLE))?(?:\s+(?:at|in|from|next)\s+(?:(?:the|my|our|his|her)\s+)?[\p{L}]+)?\s+$BEFORE_PLAY""")

    /** "Sarah will play", "does Sarah still play". A name needs "will", "can" or "does" beside it: "relax play the piano" is a request. */
    private const val NO_NAME = """(?!(?:i|we|they|he|she|who|jandal|please|just|now|then|you|it|that|this|what|which|music|something|hey|ok|okay)\b)"""
    private val NAME =
        re("""(?:(?:^|[.,;:!?]\s*|\b(?:and|but|because|so|if|when|that)\s+)$NO_NAME[\p{L}-]+\s+$MAY|\b(?:does|did)\s+$NO_NAME[\p{L}-]+)\s+(?:$OFTEN\s+){0,2}$""")

    /** "Tom and Ella play". With an instrument it can be a request ("sit and relax play piano"). */
    private val TWO_NAMES = re("""(?:^|[.,;:!?]\s*)$NO_NAME[\p{L}-]+\s+and\s+$NO_NAME[\p{L}-]+\s+(?:$OFTEN\s+){0,2}$""")

    /** Only a person learns to play, used to play or loves to play. */
    private val LEARNS = re(
        """\b(?:learning|learns?|learned|learnt|taught|teach|teaches|teaching|used|started|loves|wants|likes|hates|always\s+wanted|forgot)\s+""" +
            """(?:(?:me|him|her|them|us|myself|himself|herself|themselves|(?:my|our|his|her)\s+$PEOPLE)\s+)?(?:how\s+)?to\s+(?:$OFTEN\s+)?$""",
    )

    /** "I want to play golf", "we're going to play tennis". "I want to play guitar" and "I want to play a game" can be requests. */
    private val WANTS = re(
        """(?:^|[^\p{L}'])(?:(?:i|we|they|he|she)(?:'(?:m|re|s|d|ve))?|who|$PEOPLE)\s+(?:$OFTEN\s+|$MAY\s+|am\s+|are\s+|is\s+|was\s+|were\s+){0,2}""" +
            """(?:want|need|have|has|had|got|like|love|going|hoping|planning|wanted|needed|trying)\s+to\s+$""",
    )

    /** "I've been playing", "she loves playing". Never "start playing" or "keep playing". */
    private val PLAYING = re(
        """(?:\b(?:am|is|are|was|were|been|started|stopped|quit|enjoys?|enjoyed|loves?|loved|likes?|liked|hates?|hated|miss|missed|prefers?|of|about|at|from|after|before|while|when)|'(?:m|re|s))\s+""" +
            """(?:$OFTEN\s+)?$""",
    )

    // ---- What asks for media ---------------------------------------------------------------------------------------

    /** With one of these the message may want media after all, so nothing is held back. */
    private val MAY_ASK = re(
        """\b(?:please|pls|plz|for\s+(?:me|us)|spotify|youtube|plex|plexamp|netflix|chromecast|podcasts?|playlists?|albums?|soundtracks?|listen|queue|shuffle|stream|show\s+me)\b""" +
            """|\bon\s+(?:(?:the|my)\s+)?(?:tv|telly|television|radio|stereo|speakers?)\b|\bto\s+hear\b|\b(?:can|could|may)\s+(?:i|we)\s+hear\b""" +
            """|\b(?:how\s+about|what\s+about|what\s+if|why\s+don't|why\s+not|maybe)\s+(?:(?:i|we|you|they)\s+)?(?:just\s+)?play(?:ing)?\b""" +
            """|\b(?:nice|great|good|lovely|cool|it)\s+if\s+(?:you|we)\b|\b(?:the|that)\s+(?:one|song|track|video|version|clip|film|movie|show|episode|bit|part)\s+(?:where|when|with|that)\b""" +
            """|\bsome\s+(?:\p{L}+\s+)?$INSTRUMENT\b""" +
            """|\b(?:put|chuck|stick|whack|throw|pop)\s+(?:\S+\s+){0,5}on\b""" +
            // "jazz while we play cards", and an artist: "Games Without Frontiers by Peter Gabriel"
            """|\b(?:music|jazz|blues|songs?|tunes?)\b|\bplay\s.*\bby\s(?!(?:myself|ourselves|accident|the\s+way)\b)""" +
            """|\b(?:some|any|more|need|want|got|get|give|find|start|choose|pick)\s+(?:\S+\s+){0,3}tracks?\b""",
    )

    /** True when [text] has the word "play" and only says what somebody plays. */
    fun isChat(text: String): Boolean {
        if (text.length > MAX_READ) return false
        val said = text.trim().replace('\u2019', '\'')
        val plays = PLAY.findAll(said).toList()
        return plays.isNotEmpty() && !MAY_ASK.containsMatchIn(said) && plays.all { isChat(said, it.range) }
    }

    /** [text] with "do" for a "play" that is chat, so that the words that are left say if the message needs a tool. */
    fun withoutPlayWords(text: String): String = if (isChat(text)) PLAY.replace(text, "do") else text

    private fun isChat(said: String, play: IntRange): Boolean {
        val what = WHAT.find(said.substring(play.last + 1)) ?: return false
        val isSport = what.groups[1] != null
        val before = said.substring(0, play.first)
        if (!isSport && mayBeTitle(what.value, said.substring(play.last + 1 + what.value.length), before)) return false
        return when (said.substring(play).lowercase()) {
            "plays", "played" -> before.isNotBlank()
            "playing" -> PLAYING.containsMatchIn(before)
            else ->
                PRONOUN.find(before)?.let { isSport || !(mayAskJandal(before.substring(0, it.range.first + 1)) || WE_MAY.containsMatchIn(it.value)) } == true ||
                    YOU.containsMatchIn(before) || PEOPLE_PLAY.containsMatchIn(before) || NAME.containsMatchIn(before) || LEARNS.containsMatchIn(before) ||
                    (isSport && WANTS.containsMatchIn(before)) || (what.groups[3] == null && TWO_NAMES.containsMatchIn(before))
        }
    }

    /** "We could play piano" suggests it, as "can we play piano" asks it. */
    private val WE_MAY = re("""^[^\p{L}]?we(?:'ll|'d|\s+(?:$OFTEN\s+)?(?:can|could|might|may|will|would|should|must))\s""")

    /** "My wife wants to play Piano in the Dark": [what] has no "the", more words follow, and [before] is a wish and no habit. */
    private fun mayBeTitle(what: String, after: String, before: String): Boolean {
        if (what.trim().substringBefore(' ').lowercase() in setOf("the", "a", "an", "any", "my", "our", "his", "her", "their")) return false
        return after.trimStart().startsWith("without ", ignoreCase = true) || (TITLE_GOES_ON.containsMatchIn(after) && WISHED.containsMatchIn(before))
    }

    /** "Can we play", "what if we could play": [before] ends with a word that makes "I play" or "we play" a question. "How can I play" is about playing. */
    private fun mayAskJandal(before: String): Boolean {
        val words = before.lowercase().trimEnd().split(' ')
        return words.last() in ASKS_IF_MAY && words.getOrNull(words.size - 2) !in HOW
    }

    private fun re(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    internal val PATTERNS: List<Regex> = listOf(PLAY, WHAT, TITLE_GOES_ON, WISHED, PRONOUN, YOU, PEOPLE_PLAY, NAME, TWO_NAMES, WE_MAY, LEARNS, WANTS, PLAYING, MAY_ASK)
}
