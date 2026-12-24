package com.kernel.ai.core.skills.natives

/**
 * Finds secrets in a text: the value of a PIN, password, access code, one-time code, card, account or ID number (#2981).
 * A value counts only when the text says what it is ("the gate code is 4821", "4821 is my PIN"), or when its shape does (a bank
 * card or account number). "<Anything> code" is a code to protect, except the kinds in [HARMLESS] (#3162). So a postcode, a discount code,
 * a year or a phone number is no secret. One pass over the words.
 */
internal object SecretText {

    /** One word of a text. [word] is lower case, without the punctuation around it and without hyphens between letters. */
    class Token(val raw: String, val word: String, val sentence: Int, val breaks: Boolean)

    /** What a secret is called, at [range] with its place: "the front gate code", "the code for the alarm". */
    class Noun(val range: IntRange, val kind: Kind, private val head: String, private val words: Set<String>) {
        /** The same word, "PIN" and "PIN". */
        fun hasHeadOf(other: Noun) = head == other.head

        /** This name can mean [other]: "the gate code" can be "the front gate code". */
        fun fits(other: Noun) = (hasHeadOf(other) || (isCode && other.isCode)) && other.words.containsAll(words)

        fun describe() = "$words $head"

        private val isCode = head in setOf("pin", "code", "combination", "passcode")
    }

    /** A secret at [value]; the words from [from] to [to] say what it is. [text] is the digits, or the word in lower case. */
    class Secret(val text: String, val value: IntRange, from: Int, to: Int, val name: Noun? = null) {
        val span = from..to
    }

    enum class Kind { PIN, LOGIN, CODE, BARE_CODE, PASSWORD, NUMBER }

    // Checked on the phone's ICU engine too: SavedMemoryGroundingDeviceTest.
    private val JOINED = Regex("(?<=\\p{L})[:=](?=[^\\s/])")
    private val SPACE = Regex("\\s+")
    private val INNER_HYPHEN = Regex("(?<=\\p{L})-(?=\\p{L})")
    private val DIGITS = Regex("[#*]?\\d[\\d.*#-]*")
    private val AMOUNT = Regex("\\d{1,3}\\p{L}{1,3}")
    private val CAPITALS = Regex("[A-Z]{4,}(?:-[A-Z\\d]+)*")
    private val NZ_ACCOUNT = Regex("\\d{2}-\\d{4}-\\d{7}-\\d{2,3}")

    /** Kinds of code that open nothing: "the area code is 0800", "the error code is 404". */
    private val HARMLESS = setOf(
        "post", "postal", "zip", "area", "country", "region", "dialling", "dialing", "calling", "dress", "error", "fault", "status", "discount", "promo", "promotion",
        "promotional", "voucher", "coupon", "referral", "product", "item", "stock", "part", "model", "batch", "source", "bar", "qr", "colour", "color", "paint", "tax",
        "course", "paper", "subject", "flight", "airport", "stop", "highway", "morse", "occupation", "tracking", "project",
    )

    /** The same as the last word after it: "the code for the discount". Not "the code for the staff area", nor "for the paint shed". */
    private val HARMLESS_FOR = setOf("discount", "promo", "promotion", "voucher", "coupon", "checkout", "paint", "colour", "color", "error", "fault")

    /** Before "code" these are no thing that has a code: "I write code", "use code KEA20". */
    private val NO_THING = setOf("i", "we", "you", "they", "can", "write", "writes", "writing", "wrote", "written", "read", "reading", "some", "more", "use", "using")

    /** "My oven shows code E204": an error on one of [DEVICES]. Not "Mum says code 4821". */
    private val SHOWS = setOf(
        "show", "shows", "showing", "showed", "says", "saying", "gives", "giving", "displays", "displaying", "displayed", "flashes", "flashing", "flashed", "blinks", "blinking", "throws", "throwing",
    )

    private val DEVICES = setOf(
        "it", "it's", "oven", "stove", "cooktop", "microwave", "dryer", "washer", "machine", "dishwasher", "pump", "heater", "boiler", "fridge", "freezer", "car", "printer", "scanner", "tv",
    )
    private val HELPERS = setOf("is", "was", "has", "keeps", "kept", "started", "starts", "just", "now", "still", "always", "sometimes", "only", "been", "again")

    /** "My code editor", "the code review". */
    private val CODE_AS_WORK = setOf("editor", "review", "club")
    private val ASKING = setOf("remember", "save", "store", "keep", "note", "log", "record", "add", "forget", "down", "memory", "reference", "please", "following")

    /** Things a code, combination or PIN is often for. A code for any other thing counts too; these also read in "gate 4 code" or "4821 opens the gate". */
    private val THINGS = setOf(
        "gate", "door", "alarm", "safe", "lock", "locker", "padlock", "lockbox", "keybox", "keypad", "garage", "security", "access", "entry", "entrance",
        "building", "wifi", "router", "network", "unlock", "phone", "sim", "puk", "vault", "shed", "office", "house", "home", "flat", "apartment", "bach", "lift",
        "gym", "pool", "burglar", "recovery", "backup", "reset", "verification", "onetime", "otp", "2fa", "twofactor", "authentication", "authenticator", "login",
        "signin", "bank", "banking", "card", "key", "secret", "master", "admin", "bike", "cabinet", "laptop", "tablet", "computer", "account", "email", "work",
        "eftpos", "visa", "mastercard", "suitcase",
    )
    private val PLACES = setOf("front", "back", "side", "main", "new", "old", "spare", "box", "current", "shared", "guest", "open", "disarm", "enter")
    private val OWNERS = setOf("the", "my", "our", "his", "her", "their", "your", "a", "an", "this", "that", "new", "old", "current")
    private val CODES = setOf("code", "combination", "combo")
    private val PASSWORDS = setOf("password", "passphrase", "passcode")
    private val SHORT_NAMES = setOf("cvv", "cvc", "puk", "otp", "nhi", "ssn")
    private val NUMBERED = setOf("card", "account", "passport", "ird", "tax", "licence", "license", "id", "identity", "identification", "nhi", "security", "medicare")
    private val PIN_THINGS = setOf("badge", "enamel", "lapel", "map", "safety", "bobby", "rolling", "bowling", "hair", "drawing", "firing", "push", "hat", "tie", "gpio")

    private val FOR_WHOM = setOf("me", "us", "later", "now", "next")
    private val NEW_CLAUSE = setOf("and", "but", "or", "when", "while", "because", "if")
    private val PREPOSITIONS = setOf("for", "to", "of", "on", "at", "in", "into")
    private val LINKS = setOf(
        "is", "are", "was", "=", "it's", "its", "that's", "now", "set", "changed", "to", "be", "still", "just", "currently", "actually", "again", "number",
        "numbers", "as", "will", "being", "called", "here's", "it", "ok", "so", "remains", "equals", "reads", "recently", "of", "code", "codes", "which",
    )
    private val LINKS_BACK = setOf("is", "was", "as", "for", "=", "that's", "thats", "it's", "its", "being", "are")
    private val OPENS = setOf("opens", "unlocks", "disarms")
    private val OPEN_WITH = setOf("open", "opens", "opened", "unlock", "unlocks", "unlocked", "disarm", "disarms", "disarmed")
    private val TYPE_IN = setOf("punch", "key", "type", "tap")
    private val POINTS = setOf("it's", "its", "it", "that's", "thats", "here's", "which")
    private val UNITS = setOf(
        "digit", "digits", "character", "characters", "letters", "numbers", "symbols", "lines", "times", "minute", "minutes", "seconds", "hours", "day", "days", "weeks",
        "months", "years", "metres", "meters", "km", "people", "dollars", "percent", "bytes", "bits", "words", "different", "of",
    )
    val NUMBER_WORDS = setOf(
        "zero", "oh", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
        "seventeen", "eighteen", "nineteen", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety", "double", "triple",
    )

    /** Words after "the password is" that say how or where it is, and not what it is. */
    private val NO_PASSWORD = SavedMemoryText.SMALL + SavedMemoryText.DATES + setOf(
        "wrong", "weak", "strong", "secure", "safe", "correct", "incorrect", "right", "different", "same", "gone", "lost", "missing", "old", "new", "long", "short",
        "simple", "easy", "hard", "invalid", "expired", "broken", "fine", "good", "bad", "case", "required", "needed", "important", "private", "secret", "written",
        "stored", "saved", "kept", "changed", "set", "too", "very", "really", "pretty", "quite", "super", "always", "never", "still", "under", "below", "above", "near",
        "behind", "inside", "here", "somewhere", "probably", "more", "less", "almost", "due", "like", "known", "unknown", "empty", "blank", "stuck", "next", "annoying",
        "complicated", "tricky", "useless", "terrible", "out", "stupid", "ridiculous", "between", "only", "already", "one", "something", "stronger", "weaker", "longer", "easier", "harder", "better", "worse", "simpler",
        "shorter", "often", "sometimes",
    )

    fun tokens(text: String): List<Token> {
        val out = mutableListOf<Token>()
        var sentence = 0
        for (line in JOINED.replace(text.replace('’', '\''), "$0 ").split('\n')) {
            for (raw in line.trim().split(SPACE)) {
                if (raw.isEmpty()) continue
                val core = raw.trim { !it.isLetterOrDigit() && it != '#' && it != '*' && it != '=' }
                if (core.isEmpty()) {
                    // A dash on its own is a break after the word before it.
                    out.removeLastOrNull()?.let { out += Token(it.raw + " " + raw, it.word, it.sentence, true) }
                    continue
                }
                val end = raw.trimEnd('"', '\'', ')').lastOrNull()
                out += Token(raw, word(core), sentence, end in ",;:.!?")
                if (end in ".!?") sentence++
            }
            sentence++
        }
        return joinPairs(out)
    }

    private operator fun String.contains(char: Char?): Boolean = char != null && indexOf(char) >= 0

    private fun word(core: String): String = INNER_HYPHEN.replace(core, "").lowercase()

    private val PAIRS = mapOf(
        "wi" to setOf("fi"), "one" to setOf("time"), "two" to setOf("factor"), "log" to setOf("in"), "user" to setOf("name"), "sign" to setOf("in"), "pass" to setOf("code", "word", "phrase"),
    )

    /** "pass code" and "wi fi" are one word. */
    private fun joinPairs(tokens: List<Token>): List<Token> {
        val out = mutableListOf<Token>()
        for (token in tokens) {
            val last = out.lastOrNull()
            if (last != null && !last.breaks && last.sentence == token.sentence && PAIRS[last.word]?.contains(token.word) == true) {
                out[out.size - 1] = Token(last.raw + " " + token.raw, last.word + token.word, token.sentence, token.breaks)
            } else {
                out += token
            }
        }
        return out
    }

    fun nouns(tokens: List<Token>): List<Noun> = tokens.indices.mapNotNull { nounAt(tokens, it) }

    private fun nounAt(tokens: List<Token>, at: Int): Noun? {
        val head = tokens[at].word.removeSuffix("'s")
        val single = if (head.length > 3) head.removeSuffix("s") else head
        val before = tokens.getOrNull(at - 1)?.takeIf { it.sentence == tokens[at].sentence && !it.breaks }?.word
        val owner = before?.removeSuffix("'s")
        val isCode = single in CODES
        val isKnown = owner in THINGS
        val end = placeEnd(tokens, at, anyThing = isCode && !isKnown)
        val next = tokens.getOrNull(at + 1)?.takeIf { it.sentence == tokens[at].sentence }?.word
        val kind = when (single) {
            "pin" -> Kind.PIN.takeIf { owner !in PIN_THINGS }
            in PASSWORDS -> Kind.PASSWORD
            in SHORT_NAMES -> Kind.NUMBER
            "phrase", "key" -> Kind.PASSWORD.takeIf { owner in setOf("recovery", "seed", "wifi", "network") }
            "number" -> Kind.NUMBER.takeIf { owner in NUMBERED && (owner != "security" || tokens.getOrNull(at - 2)?.word == "social") }
            "account" -> Kind.NUMBER.takeIf { owner == "bank" }
            // "My work login is ana77", not "my login time is 0830".
            "login" -> Kind.LOGIN.takeIf { (before != null || tokens[at].breaks) && before != "to" && owner !in NO_THING && (tokens[at].breaks || next == null || next in LINKS || next in PREPOSITIONS || next in LOGIN_INFO) }
            "username", "credential" -> Kind.LOGIN
            in CODES -> when {
                owner in HARMLESS || owner in NO_THING || isHarmlessFor(tokens, at) || isShown(tokens, at) || (next in CODE_AS_WORK && !tokens[at].breaks) -> null
                isKnown || end > at || isPossessive(before) -> Kind.CODE
                // "The code is 4821".
                before == null || before in OWNERS || before.endsWith("'s") || before in LINKS || before in ASKING || before in setOf("same", "with", "and") -> when {
                    next !in PREPOSITIONS || tokens.getOrNull(at + 2)?.word in FOR_WHOM -> Kind.BARE_CODE
                    // "The code to get into the cabin is 5160".
                    else -> Kind.CODE.takeIf { before != null && (before in OWNERS || before.endsWith("'s")) }
                }
                else -> Kind.CODE
            }
            else -> null
        } ?: return null
        // "My camper van code": the words after "my" are the thing.
        val isNewThing = (kind == Kind.CODE && isCode || kind == Kind.LOGIN) && before != null && !isOfNoun(before) && before !in LINKS && before !in ASKING
        var start = if (isNewThing) thingStart(tokens, at) else at
        val things = (tokens.subList(start, at) + tokens.subList(at + 1, end + 1)).map { it.word }.filter { it !in OWNERS && it !in PREPOSITIONS }
        while (start > 0 && !tokens[start - 1].breaks && tokens[start - 1].sentence == tokens[at].sentence && isOfNoun(tokens[start - 1].word)) start--
        val words = (tokens.subList(start, at) + tokens.subList(at + 1, end + 1)).map { it.word }
            .filter { it in THINGS || it in PLACES || it in NUMBERED || it.endsWith("'s") }.map { it.removeSuffix("'s") }.toSet() + things.map { it.removeSuffix("'s") }.filter { isCode && it !in PLACES }
        return Noun(start..end, kind, if (single == "combo") "combination" else single, words)
    }

    private fun isOfNoun(word: String) = word in OWNERS || word in PLACES || word in THINGS || word in NUMBERED || word.endsWith("'s") || word == "seed" || word == "credit" || word == "debit"

    /** "The caravan's", "Mum's". Not "that's" or "here's". */
    private fun isPossessive(word: String?) = word != null && word.endsWith("'s") && word !in LINKS && word !in POINTS && word !in setOf("what's", "there's")

    private fun isShown(tokens: List<Token>, at: Int): Boolean {
        val before = tokens.subList(maxOf(0, at - PLACE_WORDS), at).takeLastWhile { it.sentence == tokens[at].sentence && !it.breaks }.map { it.word }
        val upToVerb = if (before.lastOrNull() in setOf("me", "us")) before.dropLast(1) else before
        return upToVerb.lastOrNull() in SHOWS && upToVerb.dropLast(1).lastOrNull { it !in HELPERS } in DEVICES
    }

    private fun isHarmlessFor(tokens: List<Token>, at: Int): Boolean {
        if (tokens[at].breaks || tokens.getOrNull(at + 1)?.word !in PREPOSITIONS) return false
        var last = at + 1
        while (last + 1 < tokens.size && last < at + PLACE_WORDS && !tokens[last].breaks) {
            val next = tokens[last + 1]
            if (next.sentence != tokens[at].sentence || endsThing(next) || next.word.any(Char::isDigit)) break
            last++
        }
        return tokens[last].word in HARMLESS_FOR
    }

    private fun endsThing(token: Token) = isNumber(token) || token.word in LINKS || token.word in NEW_CLAUSE || token.word in PREPOSITIONS || token.word in NO_THING || token.word in FOR_WHOM

    /** The start of "my camper van" before the code at [at], or only the word before it. */
    private fun thingStart(tokens: List<Token>, at: Int): Int {
        for (i in at - 2 downTo maxOf(0, at - 4)) {
            if (tokens[i].breaks || tokens[i].sentence != tokens[at].sentence || endsThing(tokens[i])) break
            if (tokens[i].word in OWNERS || tokens[i].word.endsWith("'s")) return i
        }
        return at - 1
    }

    /** The end of "for the front gate" after the noun at [at], or [at]. With [anyThing] also of "for the caravan" and "for school". */
    private fun placeEnd(tokens: List<Token>, at: Int, anyThing: Boolean): Int {
        if (tokens[at].breaks || tokens.getOrNull(at + 1)?.word !in PREPOSITIONS) return at
        var i = at + 2
        while (i < tokens.size && i <= at + 5 && tokens[i].sentence == tokens[at].sentence) {
            val word = tokens[i].word.removeSuffix("'s")
            if (word in THINGS) {
                while (!tokens[i].breaks && tokens.getOrNull(i + 1)?.word in THINGS) i++
                return i
            }
            if (word !in PLACES && word !in OWNERS && !tokens[i].word.endsWith("'s") || tokens[i].breaks) {
                // Not "a code to remember".
                val isThing = anyThing && !endsThing(tokens[i]) && (tokens[i - 1].word in OWNERS || tokens[i - 1].word in PLACES || tokens[at + 1].word == "for")
                return if (isThing) i else at
            }
            i++
        }
        return at
    }

    fun secrets(tokens: List<Token>): List<Secret> {
        val nouns = nouns(tokens)
        return (nouns.mapNotNull { after(tokens, it) ?: before(tokens, it) } + shaped(tokens)).sortedBy { it.value.first }
    }

    /** "My wifi password is so terrible", "my login is locked again": a word for how a password or a login is, in the place of its value. */
    fun states(tokens: List<Token>): List<Secret> = nouns(tokens).filter { it.kind == Kind.PASSWORD || it.kind == Kind.LOGIN }.mapNotNull { noun ->
        var i = noun.range.last + 1
        while (i < tokens.size && tokens[i].sentence == tokens[i - 1].sentence && (tokens[i].word in LINKS || tokens[i].word in DEGREES)) i++
        val isState = i > noun.range.last + 1 && i < tokens.size && tokens[i].sentence == tokens[i - 1].sentence && UnaskedSecrets.isState(tokens[i].word)
        if (isState) Secret(tokens[i].word, i..i, noun.range.first, i, noun) else null
    }

    private val DEGREES = setOf("too", "very", "really", "pretty", "quite", "super", "always", "such", "a", "bit", "kinda", "totally", "completely")

    /** "the gate code is 4821", "PIN: 4821", "the password for the laptop is blue77", "Mum needs the PIN. It's 4821". */
    private fun after(tokens: List<Token>, noun: Noun): Secret? {
        val sentence = tokens[noun.range.last].sentence
        fun at(i: Int, links: Boolean): Secret? =
            valueAt(tokens, i, noun.kind, links)?.let { (text, range) -> Secret(text, range, noun.range.first, range.last, noun) }

        var i = noun.range.last + 1
        // "The password for work is", "the gate code we use is". Not "changed my PIN to 4821".
        val next = tokens.getOrNull(i)
        val hasClause = noun.kind != Kind.PASSWORD && next?.word !in LINKS && next?.word !in NEW_CLAUSE
        if (next != null && !tokens[i - 1].breaks && (hasClause || next.word in PREPOSITIONS) && tokens.getOrNull(i + 1)?.let(::isNumber) != true && !isNumber(next)) {
            var link = i + 1
            while (link < tokens.size && link < i + PLACE_WORDS && tokens[link].sentence == sentence && !isVerb(tokens[link]) && !tokens[link].breaks) link++
            if (tokens.getOrNull(link)?.sentence == sentence) i = if (isVerb(tokens[link])) link else link + 1
        }
        var linked = 0
        while (i < tokens.size && tokens[i].sentence == sentence && linked < MAX_LINKS && tokens[i].word in LINKS) { i++; linked++ }
        if (i < tokens.size && tokens[i].sentence == sentence) at(i, links = linked > 0 || tokens[i - 1].breaks)?.let { return it }

        // Over one break: "the code changed, it's now 4821".
        i = noun.range.last
        while (i < tokens.size - 1 && !tokens[i].breaks && tokens[i].sentence == tokens[i + 1].sentence && i < noun.range.last + PLACE_WORDS) i++
        if (i >= tokens.size - 1 || !(tokens[i].breaks || tokens[i].sentence != tokens[i + 1].sentence)) return null
        val start = i + 1
        i = start
        while (i < tokens.size && i < start + MAX_LINKS && tokens[i].word in LINKS && !tokens[i].breaks) i++
        val points = (start until i).any { tokens[it].word in POINTS }
        val value = at(minOf(i, tokens.size - 1), links = false) ?: return null
        val isAlone = value.value.last == tokens.size - 1 || tokens[value.value.last].breaks
        return value.takeIf { points || (isAlone && i == start) }
    }

    /** "4821 is Mum's gate code", "use 4821 as the PIN". */
    private fun before(tokens: List<Token>, noun: Noun): Secret? {
        val link = noun.range.first - 1
        if (link < 1 || tokens[link].word !in LINKS_BACK) return null
        val end = link - 1
        if (tokens[end].sentence != tokens[link].sentence) return null
        var start = end
        while (start > 0 && isNumber(tokens[start - 1]) && !tokens[start - 1].breaks && isNumber(tokens[start])) start--
        val (text, range) = valueAt(tokens, start, noun.kind, links = false) ?: return null
        return Secret(text, range, start, noun.range.last, noun).takeIf { range.last == end }
    }

    /** "4821 opens the gate", "the gate opens with 4821", "punch in 4821", and numbers that are a card or account number by their shape. */
    private fun shaped(tokens: List<Token>): List<Secret> {
        val out = mutableListOf<Secret>()
        var i = 0
        while (i < tokens.size) {
            val run = runAt(tokens, i)
            loginPair(tokens, i)?.let { out += it }
            if (run == null) {
                i++
                continue
            }
            val digits = digits(tokens, run)
            val next = tokens.getOrNull(run.last + 1)
            val opens = next?.word in OPENS && (run.last + 2..run.last + 4).any { tokens.getOrNull(it)?.word in THINGS }
            val (verb, word) = tokens.getOrNull(i - 2)?.word to tokens.getOrNull(i - 1)?.word
            val isTyped = (word == "with" && verb in OPEN_WITH) || (word == "in" && verb in TYPE_IN)
            if ((opens || isTyped) && digits.length in CODE_DIGITS) out += Secret(digits, run, i, minOf(run.last + 4, tokens.size - 1))
            if ((digits.length in 15..16 && isCardNumber(digits)) || NZ_ACCOUNT.containsMatchIn(tokens[i].raw)) out += Secret(digits, run, i, run.last)
            i = run.last + 1
        }
        return out
    }

    /** "kiri@example.com / blue77": what comes after an email address, without a name for it. */
    private fun loginPair(tokens: List<Token>, at: Int): Secret? {
        if ('@' !in tokens[at].raw) return null
        val next = if (tokens.getOrNull(at + 1)?.word in setOf("and", "with")) at + 2 else at + 1
        return valueAt(tokens, next, Kind.PIN, links = false)?.takeIf { it.first.any(Char::isLetter) }?.let { (text, range) -> Secret(text, range, at, range.last) }
    }

    private val LOGIN_INFO = setOf("details", "info", "name")
    private val LOGIN_SHAPE = Regex("[@._/]")
    private val STATE = Regex("(?:ing|ed|ly)$|^(?:slow|down|through|via|google|facebook|apple)$")

    private fun isCardNumber(digits: String): Boolean =
        digits.reversed().withIndex().sumOf { (i, c) -> c.digitToInt().let { if (i % 2 == 1) it * 2 / 10 + it * 2 % 10 else it } } % 10 == 0

    private fun isVerb(token: Token) = token.word in setOf("is", "are", "was", "=", "it's", "will")

    private fun valueAt(tokens: List<Token>, at: Int, kind: Kind, links: Boolean): Pair<String, IntRange>? {
        val token = tokens.getOrNull(at) ?: return null
        runAt(tokens, at)?.let { run ->
            val digits = digits(tokens, run)
            val isLength = !tokens[run.last].breaks && tokens.getOrNull(run.last + 1)?.word in UNITS
            val fits = when (kind) {
                Kind.PIN, Kind.LOGIN, Kind.BARE_CODE -> digits.length in 4..CODE_DIGITS.last
                Kind.CODE, Kind.PASSWORD -> digits.length in CODE_DIGITS
                Kind.NUMBER -> digits.length >= CODE_DIGITS.first
            }
            return if (fits && !isLength) digits to run else null
        }
        val core = token.raw.trim { !it.isLetterOrDigit() }
        val isMixed = core.length >= 4 && core.any(Char::isDigit) && core.any(Char::isLetter) && !AMOUNT.matches(core)
        if (isMixed) return core.lowercase() to at..at
        if (kind == Kind.LOGIN && (LOGIN_SHAPE.containsMatchIn(core) || '/' in token.raw)) return core.lowercase() to at..at
        if (kind == Kind.LOGIN && (STATE.containsMatchIn(token.word) || !links)) return null
        if (kind == Kind.PIN || kind == Kind.BARE_CODE) return null
        if (CAPITALS.matches(core) && tokens.any { t -> t.raw.any(Char::isLowerCase) }) return core.lowercase() to at..at
        if ((kind != Kind.PASSWORD && kind != Kind.LOGIN) || !links || token.word.length < 3 || token.word in NO_PASSWORD || token.word.endsWith("'s")) return null
        // A plain word: "the password is bluebird", "blue bird 77", not "the password is getting old".
        val isDoing = (token.word.endsWith("ing") || token.word.endsWith("ed") || token.word.endsWith("ly") || token.word.endsWith("er")) && !token.breaks && tokens.getOrNull(at + 1)?.sentence == token.sentence
        return if (isDoing) null else token.word to at..at
    }

    fun isNumber(token: Token) = DIGITS.matches(token.word) || token.word in NUMBER_WORDS

    /** The words that say one number: "4821", "48 21", "four eight two one". */
    private fun runAt(tokens: List<Token>, at: Int): IntRange? {
        if (!isNumber(tokens[at])) return null
        var end = at
        while (end + 1 < tokens.size && !tokens[end].breaks && tokens[end + 1].sentence == tokens[at].sentence && isNumber(tokens[end + 1])) end++
        return at..end
    }

    private fun digits(tokens: List<Token>, run: IntRange): String =
        SavedMemoryText.numbers(SavedMemoryText.words(TRIPLE.replace(run.joinToString(" ") { tokens[it].raw }, "$1 $1 $1"))).joinToString("")

    private val TRIPLE = Regex("\\btriple (\\w+)", RegexOption.IGNORE_CASE)

    /** Where [tokens] say one of [values], with or without its name. */
    fun mentions(tokens: List<Token>, values: Set<String>): List<IntRange> {
        if (values.isEmpty()) return emptyList()
        val out = mutableListOf<IntRange>()
        var i = 0
        while (i < tokens.size) {
            val range = runAt(tokens, i) ?: i..i
            if (textAt(tokens, range) in values) out += range
            i = range.last + 1
        }
        return out
    }

    private val SPEAKS_OF = PASSWORDS + setOf(
        "code", "codes", "combination", "combo",
        "pin", "pins", "passwords", "passcodes", "digits", "keypad", "unlock", "unlocks", "unlocked", "opens", "disarm", "disarms", "disarmed", "login", "access", "enter", "type", "types", "punch", "wifi",
        "lock", "padlock", "alarm",
    )
    private val HANDED_OVER = setOf("shared", "shares", "share", "gave", "given", "give", "gives", "text", "texted", "sent", "send", "told", "tell", "forwarded", "messaged")

    /**
     * The clause [clause] speaks of the code when it says the value at [value]: "he texted 4821 to his mum", not "he was born in 1985".
     * A mix of letters and digits is no ordinary word, so it always does.
     */
    fun speaksOfSecret(tokens: List<Token>, clause: List<Int>, value: IntRange): Boolean {
        val text = textAt(tokens, value)
        if (text.any(Char::isDigit) && text.any(Char::isLetter)) return true
        if (clause.any { tokens[it].word in SPEAKS_OF }) return true
        val next = tokens.getOrNull(value.last + 1)?.takeIf { it.sentence == tokens[value.last].sentence && !tokens[value.last].breaks }?.word
        return clause.any { tokens[it].word in HANDED_OVER } && (next == null || next in PREPOSITIONS || next in setOf("by", "with", "and"))
    }

    /** The number or word at [range], written as in [Secret.text]. */
    fun textAt(tokens: List<Token>, range: IntRange): String =
        if (isNumber(tokens[range.first])) digits(tokens, range) else tokens[range.first].raw.trim { !it.isLetterOrDigit() }.lowercase()

    /** False for a text without a number or the name of a secret, which needs no closer look. */
    fun mayBeIn(text: String): Boolean = tokens(text).let { tokens -> text.any(Char::isDigit) || tokens.any(::isNumber) || nouns(tokens).isNotEmpty() || shaped(tokens).isNotEmpty() }

    private val CODE_DIGITS = 3..8
    private const val PLACE_WORDS = 10
    private const val MAX_LINKS = 6
}
