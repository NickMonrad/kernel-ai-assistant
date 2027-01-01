package com.kernel.ai.core.voice

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.kernel.ai.core.voice.kokoro.KokoroTts
import java.text.Normalizer
import java.util.regex.Pattern

/**
 * Whole-word respellings applied to text before the Piper, Inflect and Kokoro voices speak it (#1852, #2685), and to the
 * text the built-in Android TTS voice speaks (#2274, `"android"` entries only).
 *
 * Data: `core/voice/src/lexicon/assets/pronunciation_lexicon.json`. Format and how to add entries:
 * `docs/pronunciation-lexicon.md`.
 *
 * Matching is on NFC text with macrons folded and case ignored, so "Taupo", "Taupō" and a
 * decomposed "Tau\u0304po" all match the same entry. It is whole-word only (a letter or digit on
 * either side blocks a match) and leaves surrounding punctuation alone. All entries are matched in
 * one pass, longest word first. Entries with `verify: true` are applied too; the flag marks them
 * for owner review.
 *
 * An entry can name an engine (`"engine": "piper"`, `"inflect"` or `"kokoro"`) or a Kokoro accent (`"accent": "gb"`
 * or `"us"`); absent means both. Piper passes no accent, so accent-tagged entries never reach it, and a
 * `"piper"` entry with an accent is rejected. For the same word, an accent entry overrides an engine entry,
 * which overrides an untagged entry.
 *
 * `"phonemes"` (Kokoro only, #2226) is an optional IPA override for one word, or (#2498) for a phrase with one
 * space-separated token per word. Kokoro speaks the phonemes in place of the word or phrase and keeps the written
 * text, so phonemis still locates it. Piper and any scope the entry does
 * not cover use `say`. For Kokoro, an entry with `phonemes` ranks with the engine entries; for Piper it ranks as untagged.
 */
internal object PronunciationLexicon {
    private const val TAG = "KernelAI"
    const val ASSET_NAME = "pronunciation_lexicon.json"

    /**
     * In a phrase's `phonemes` (#2498), a token that keeps phonemis's own phonemes for that word. Kokoro then speaks
     * the word as it would without the entry; only the other words of the phrase take the override.
     */
    const val KEEP_PHONEME = "_"

    /**
     * Which voice reads the text. Piper and Kokoro keep separate respellings where they differ. Inflect (#2685) uses the
     * same eSpeak data as Piper, but its phonemizer is set to the en-us voice, not en-gb. It reads untagged and `"piper"`
     * entries, with an `"inflect"` entry winning over them. Kokoro-tagged entries and phoneme overrides never reach Inflect.
     */
    enum class Engine(val wire: String) { PIPER("piper"), KOKORO("kokoro"), INFLECT("inflect"), ANDROID("android") }

    // The built-in Android TTS voice (#2274) reads only `"android"`-tagged entries. Untagged entries do not reach it,
    // so a respelling meant for another voice never changes its speech.

    /** Kokoro voice accent, from the voice locale. Piper has none, so accent-tagged entries never reach it. */
    enum class Accent(val wire: String) { GB("gb"), US("us") }

    /**
     * One respelling. [engine] and [accent] are null for an entry that applies to every engine or accent.
     * [phonemes] is an optional Kokoro-only override (#2226); see [phonemesFor].
     */
    data class Entry(
        val word: String,
        val say: String,
        val verify: Boolean,
        val engine: Engine? = null,
        val accent: Accent? = null,
        val phonemes: String? = null,
    ) {
        fun appliesTo(engine: Engine, accent: Accent?): Boolean =
            if (engine == Engine.ANDROID) {
                this.engine == Engine.ANDROID
            } else {
                (this.engine == null || this.engine == engine || (engine == Engine.INFLECT && this.engine == Engine.PIPER)) &&
                    (this.accent == null || this.accent == accent)
            }
    }

    // Field names are read by Gson reflection. @SerializedName plus the keep rule in
    // core/voice/consumer-rules.pro stop R8 from renaming them in release builds.
    private data class RawFile(
        @SerializedName("entries") val entries: List<RawEntry>?,
    )

    private data class RawEntry(
        @SerializedName("word") val word: String?,
        @SerializedName("say") val say: String?,
        @SerializedName("verify") val verify: Boolean?,
        @SerializedName("engine") val engine: String?,
        @SerializedName("accent") val accent: String?,
        @SerializedName("phonemes") val phonemes: String?,
    )

    /**
     * Combined pattern over folded words (longest first), folded word → say, and folded word → phonemes for the
     * entries that override Kokoro's phonemes (Kokoro tables only).
     */
    private data class Table(
        val pattern: Pattern?,
        val says: Map<String, String>,
        val phonemes: Map<String, String>,
        /** Inflect only (#3362): the entry's own spelling for a phoneme word, written in place of the text. */
        val spellings: Map<String, String> = emptyMap(),
    )

    private val EMPTY = Table(pattern = null, says = emptyMap(), phonemes = emptyMap())

    /** One table per engine and accent scope. */
    private data class Scope(val engine: Engine, val accent: Accent?)

    private val MACRON_BASE: Map<Char, Char> = mapOf(
        'ā' to 'a', 'ē' to 'e', 'ī' to 'i', 'ō' to 'o', 'ū' to 'u',
        'Ā' to 'a', 'Ē' to 'e', 'Ī' to 'i', 'Ō' to 'o', 'Ū' to 'u',
    )

    @Volatile private var tables: Map<Scope, Table> = emptyMap()
    @Volatile private var loaded = false
    @Volatile private var entries: List<Entry> = emptyList()

    /** Parses the JSON file. Throws [IllegalArgumentException] for a malformed entry. */
    fun parse(json: String, lenientPhonemes: Boolean = false): List<Entry> {
        val file = Gson().fromJson(json, RawFile::class.java)
            ?: throw IllegalArgumentException("empty lexicon file")
        return (file.entries ?: emptyList()).map { raw ->
            val word = raw.word?.trim().orEmpty()
            val say = raw.say?.trim().orEmpty()
            require(word.isNotEmpty() && say.isNotEmpty()) { "lexicon entry needs non-blank word and say" }
            val engine = parseEngine(raw.engine)
            val accent = parseAccent(raw.accent)
            require(engine == null || engine == Engine.KOKORO || accent == null) { "lexicon entry \"$word\": accent is Kokoro-only" }
            val phonemes = raw.phonemes?.let { wire ->
                try {
                    parsePhonemes(word, wire, engine)
                } catch (e: IllegalArgumentException) {
                    // The shipped file is parsed strictly by tests. At run time a bad phoneme override drops
                    // only its own phonemes: the word then speaks as its respelling, or as written (#3362).
                    if (!lenientPhonemes) throw e
                    null
                }
            }
            require(engine == null || engine == Engine.KOKORO || engine == Engine.INFLECT || phonemes == null) {
                "lexicon entry \"$word\": phonemes are for the kokoro or inflect engine"
            }
            Entry(
                word = word,
                say = say,
                verify = raw.verify ?: false,
                engine = engine,
                accent = accent,
                phonemes = phonemes,
            )
        }
    }

    private fun parseEngine(wire: String?): Engine? = wire?.let { w ->
        Engine.values().firstOrNull { it.wire == w } ?: throw IllegalArgumentException("unknown lexicon engine: $w")
    }

    private fun parseAccent(wire: String?): Accent? = wire?.let { w ->
        Accent.values().firstOrNull { it.wire == w } ?: throw IllegalArgumentException("unknown lexicon accent: $w")
    }

    /**
     * A phoneme override is Kokoro phoneme symbols, one space-separated token for each written word (#2498). A
     * one-word entry has one token. Punctuation, stand-alone combining marks and intonation arrows are not sounds of
     * a word: a punctuation symbol would insert a pause inside it. Each word must be one token, because phonemis
     * splits any other word and the override would never match it. A phrase's words are spliced in as one run
     * ([phonemeRuns]).
     */
    private fun parsePhonemes(word: String, wire: String, engine: Engine?): String {
        val phonemes = wire.trim()
        require(phonemes.isNotEmpty()) { "lexicon entry \"$word\": phonemes must not be blank" }
        if (engine == Engine.INFLECT) {
            // Inflect (#3362): one string for the whole written span, so a phrase such as "haere rā" is one token.
            // Validated after NFD, the form applyPhonemeOverrides passes on, so a precomposed "ç" is refused here.
            val nfd = Normalizer.normalize(phonemes, Normalizer.Form.NFD)
            require(nfd.none { it.isWhitespace() }) { "lexicon entry \"$word\": inflect phonemes are one string with no spaces" }
            require(nfd.codePoints().allMatch { InflectMicroOnnxRunner.isPhonemeSymbol(it) }) {
                "lexicon entry \"$word\": phonemes use a symbol Inflect cannot speak"
            }
            return nfd
        }
        val words = word.split(WHITESPACE)
        require(words.all { WORD_TOKEN.matches(it) }) {
            "lexicon entry \"$word\": phonemes need a word of letters, marks and digits only"
        }
        val tokens = phonemes.split(WHITESPACE)
        require(tokens.size == words.size) {
            "lexicon entry \"$word\": phonemes need one token for each of its ${words.size} words"
        }
        require(words.size > 1 || KEEP_PHONEME !in tokens) {
            "lexicon entry \"$word\": the keep token is for a word of a phrase"
        }
        require(tokens.all { token ->
            token == KEEP_PHONEME || token.codePoints().allMatch { KokoroTts.isPhonemeSymbol(it) }
        }) {
            "lexicon entry \"$word\": phonemes use a symbol that is not a sound"
        }
        return tokens.joinToString(" ")
    }

    /** True once [ensureLoaded] has run (or a test has installed entries). */
    fun isLoaded(): Boolean = loaded

    /** Loads the bundled asset once. A missing or malformed file leaves the lexicon empty. */
    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            try {
                val json = context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
                install(parse(json, lenientPhonemes = true))
            } catch (e: Exception) {
                Log.w(TAG, "PronunciationLexicon: could not load $ASSET_NAME; speaking words as written", e)
                install(emptyList())
            }
        }
    }

    /**
     * Replaces the active entries. Used by [ensureLoaded] and tests. Builds one table for each engine and
     * accent scope (Piper and Kokoro, each with no accent, GB or US) up front.
     */
    internal fun install(entries: List<Entry>) {
        this.entries = entries
        tables = buildMap<Scope, Table> {
            for (engine in Engine.values()) {
                for (accent in listOf<Accent?>(null) + Accent.values()) {
                    put(Scope(engine, accent), buildTable(entries.filter { it.appliesTo(engine, accent) }, engine))
                }
            }
        }
        loaded = true
    }

    /** The entries [install] last set, so a debug render can add to them and restore them. */
    internal fun installed(): List<Entry> = entries

    /**
     * The lexicon's own spelling of [term] (case, macrons and spacing ignored), or null when no entry names it.
     * Read-only; used by text routing to answer "how do you pronounce X" for a lexicon word.
     */
    /** Test hook: forgets the loaded lexicon so the next [ensureLoaded] reads the asset again. */
    internal fun unloadForTest() = synchronized(this) {
        loaded = false
        entries = emptyList()
        tables = emptyMap()
    }

    internal fun spokenWordFor(term: String): String? {
        val wanted = key(fold(term))
        if (wanted.isEmpty()) return null
        return entries.firstOrNull { key(fold(it.word)) == wanted }?.word
    }

    /**
     * Ranks entries by [rank]. Within one rank, file order is
     * kept. The first [putIfAbsent] wins, so the most specific entry for a word overrides the others.
     */
    private fun buildTable(entries: List<Entry>, engine: Engine): Table {
        if (entries.isEmpty()) return EMPTY
        val winners = LinkedHashMap<String, Entry>()
        for (entry in entries.sortedBy { rank(it, engine) }) {
            winners.putIfAbsent(key(fold(entry.word)), entry)
        }
        val says = winners.mapValues { (_, entry) -> entry.say }
        // Phoneme overrides are Kokoro's and Inflect's (#3362); Piper speaks the say.
        // An untagged phoneme entry is Kokoro's only: Inflect takes phonemes from its own "inflect" entries (#3362).
        val phonemes = when (engine) {
            Engine.KOKORO -> winners.mapNotNull { (k, entry) -> entry.phonemes?.let { k to it } }.toMap()
            Engine.INFLECT -> winners.mapNotNull { (k, entry) -> entry.phonemes?.takeIf { entry.engine == Engine.INFLECT }?.let { k to it } }.toMap()
            Engine.PIPER, Engine.ANDROID -> emptyMap()
        }
        // Words of a multi-word entry ("Kia ora", "Te Awamutu") match across any run of whitespace.
        val alternation = says.keys
            .sortedByDescending { it.length }
            .joinToString("|") { k -> k.split(' ').joinToString(WHITESPACE_PATTERN) { Pattern.quote(it) } }
        val pattern = Pattern.compile("(?<![\\p{L}\\p{N}])(?:$alternation)(?![\\p{L}\\p{N}])")
        val spellings = if (engine == Engine.INFLECT) {
            winners.filter { (_, entry) -> entry.phonemes != null && entry.engine == Engine.INFLECT }
                .mapValues { (_, entry) -> entry.word }
        } else {
            emptyMap()
        }
        return Table(pattern, says, phonemes, spellings)
    }

    /**
     * Lower ranks come first: accent-tagged, then the engine's own tag, then (Inflect only) a Piper tag, then untagged.
     * A phoneme override counts as engine-tagged only for Kokoro; for Piper it ranks as untagged, so its `say` competes
     * like any other entry. For Inflect a `"piper"` entry ranks below its own `"inflect"` entry but above untagged ones.
     */
    private fun rank(entry: Entry, engine: Engine): Int = when {
        entry.accent != null -> 0
        entry.engine == engine || (engine == Engine.KOKORO && entry.phonemes != null) -> 1
        engine == Engine.INFLECT && entry.engine == Engine.PIPER -> 2
        else -> 3
    }

    /** Lookup key: folded words joined by one space, so any whitespace between words finds the entry. */
    private fun key(folded: String): String = folded.trim().split(WHITESPACE).joinToString(" ")

    /**
     * Any Unicode whitespace, including no-break spaces. Written as an explicit class: the JVM-only
     * `(?U:...)` inline flag is rejected by Android's ICU regex engine (#1968).
     */
    private const val WHITESPACE_PATTERN = "[\\s\\p{Z}]+"
    private val WHITESPACE = Regex(WHITESPACE_PATTERN)
    private val WORD_TOKEN = Regex("[\\p{L}\\p{M}\\p{N}]+")

    /**
     * NFC-normalises, then folds macrons and case one char at a time. The result has the same
     * length and indices as the NFC input, so matches on folded text map straight back onto it.
     */
    internal fun fold(s: String): String {
        val nfc = Normalizer.normalize(s, Normalizer.Form.NFC)
        val out = CharArray(nfc.length)
        for (i in nfc.indices) {
            out[i] = Character.toLowerCase(MACRON_BASE[nfc[i]] ?: nfc[i])
        }
        return String(out)
    }

    /**
     * A short all-capitals token ("MA", "PO", "RA", "ATA") reads as an acronym, not a te reo word, so no entry
     * applies to it for any engine (#2274). Two or three letters only: longer all-capitals words keep their
     * respelling (for example PETONE, TAUPO). A match with a space in it is never an acronym.
     */
    private fun isAcronym(text: String, start: Int, end: Int): Boolean {
        val token = text.substring(start, end)
        val letters = token.filter { it.isLetter() }
        return token.none { it.isWhitespace() } && letters.length in 2..3 && letters.all { it.isUpperCase() }
    }

    /**
     * Applies the entries for [engine] and [accent]. Pass an accent only for a Kokoro voice; Piper passes none.
     * A phoneme override keeps the written word, so Kokoro can splice its phonemes in (see KokoroOovFallback).
     */
    fun apply(text: String, engine: Engine, accent: Accent? = null): String {
        val current = tables[Scope(engine, accent)] ?: return text
        val pattern = current.pattern ?: return text
        val nfc = Normalizer.normalize(text, Normalizer.Form.NFC)
        val matcher = pattern.matcher(fold(nfc))
        val out = StringBuilder()
        var last = 0
        while (matcher.find()) {
            out.append(nfc, last, matcher.start())
            val folded = key(matcher.group())
            if (isAcronym(nfc, matcher.start(), matcher.end())) {
                out.append(nfc, matcher.start(), matcher.end())
            } else if (folded in current.phonemes) {
                // Kokoro keeps the written word. Inflect writes the entry's own spelling, so AOTEAROA and Aotearoa match (#3362).
                val spelling = current.spellings[folded]
                if (spelling != null) out.append(spelling) else out.append(nfc, matcher.start(), matcher.end())
            } else {
                out.append(current.says.getValue(folded))
            }
            last = matcher.end()
        }
        out.append(nfc, last, nfc.length)
        return out.toString()
    }

    /**
     * The Kokoro phoneme override for [word] in this voice's scope (#2226), or null when the entry that wins for
     * the word has none. Whole words, case and macrons fold as in [apply]. A short all-capitals acronym has none (#2274).
     */
    fun phonemesFor(word: String, engine: Engine, accent: Accent?): String? =
        if (isAcronym(word, 0, word.length) || WHITESPACE.containsMatchIn(word)) null
        else tables[Scope(engine, accent)]?.phonemes?.get(key(fold(word)))

    /** One Inflect phoneme override in a text: [start] and [end] are char indices into the NFC text. */
    data class InflectPhonemeSpan(val start: Int, val end: Int, val phonemes: String)

    /**
     * The Inflect phoneme overrides (#3362) in [text], in order, found by the same whole-word, case and macron rules
     * as [apply]. An acronym never matches. [text] is read as NFC, the form the phonemiser sees.
     */
    fun inflectPhonemeSpans(text: String): List<InflectPhonemeSpan> {
        val current = tables[Scope(Engine.INFLECT, null)] ?: return emptyList()
        if (current.phonemes.isEmpty()) return emptyList()
        val pattern = current.pattern ?: return emptyList()
        val nfc = Normalizer.normalize(text, Normalizer.Form.NFC)
        val matcher = pattern.matcher(fold(nfc))
        val spans = mutableListOf<InflectPhonemeSpan>()
        while (matcher.find()) {
            val phonemes = current.phonemes[key(matcher.group())] ?: continue
            if (isAcronym(nfc, matcher.start(), matcher.end())) continue
            spans += InflectPhonemeSpan(matcher.start(), matcher.end(), phonemes)
        }
        return spans
    }

    /**
     * A multi-word phrase whose Kokoro phonemes replace the phrase's words (#2498). [start] and [end] are code point
     * indices into the text; [phonemes] has one token for each word of the phrase.
     */
    data class PhonemeRun(val start: Int, val end: Int, val phonemes: List<String>)

    /**
     * The phrase phoneme overrides in [text] for this scope, in order. Only multi-word entries are returned: a
     * single word is spliced in by [phonemesFor]. [text] is read as NFC, the form the phonemiser sees.
     */
    fun phonemeRuns(text: String, engine: Engine, accent: Accent?): List<PhonemeRun> {
        val current = tables[Scope(engine, accent)] ?: return emptyList()
        val pattern = current.pattern ?: return emptyList()
        val nfc = Normalizer.normalize(text, Normalizer.Form.NFC)
        val matcher = pattern.matcher(fold(nfc))
        val runs = mutableListOf<PhonemeRun>()
        while (matcher.find()) {
            val folded = key(matcher.group())
            if (!folded.contains(' ')) continue
            val phonemes = current.phonemes[folded] ?: continue
            runs += PhonemeRun(
                start = nfc.codePointCount(0, matcher.start()),
                end = nfc.codePointCount(0, matcher.end()),
                phonemes = phonemes.split(' '),
            )
        }
        return runs
    }
}
