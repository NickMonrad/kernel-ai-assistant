package com.kernel.ai.core.voice

import java.text.Normalizer
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Kotlin port of the pinned Inflect v2 reference frontend's deterministic text preparation.
 *
 * This intentionally stops before eSpeak: the custom Sherpa JNI seam supplies the reference
 * Piper/eSpeak phonemes, while this class owns all runtime text expansion and Inflect-specific
 * pronunciation corrections. Language-level numbers, money, dates and times come from [EnglishSpeechTextNormaliser].
 */
object InflectMicroTextFrontend {
    private val whitespace = Regex("\\s+")
    private val sentenceBoundary = Regex("(?<=[.!?])\\s+")
    private val clauseBoundary = Regex("(?<=[,;:])\\s+")
    /** Sentences longer than this many phonemes, joined by " and ", are split at the join (see [phonemizeChunks]). */
    private const val CLAUSE_SPLIT_PHONEME_LENGTH = 100
    /** Minimum characters on each side of an " and " clause split, so a split never leaves a fragment. */
    private const val MIN_CLAUSE_SPLIT_CHARS = 20
    /** Number words, plus the respelled teen stems (`thir`, `fif`, `eigh`) that [splitTeens] produces. */
    private const val NUMBER_WORD_ALTERNATION = "zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|" +
        "thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|" +
        "ninety|hundred|thousand|million|billion|trillion|thir|fif|eigh"
    private val numberWordAfterAnd = Regex("^and (?:$NUMBER_WORD_ALTERNATION)\\b")
    private val numberWordInText = Regex("\\b(?:$NUMBER_WORD_ALTERNATION)\\b", RegexOption.IGNORE_CASE)
    private val numberWords = NUMBER_WORD_ALTERNATION.split('|').toSet()
    private val numberScaleWords = setOf("hundred", "thousand", "million", "billion", "trillion")
    /** Punctuation that ends a sentence or clause; a first-chunk cut may follow it (#2505). */
    private const val FIRST_CHUNK_PUNCTUATION = ".!?,;:"
    /** A number phrase: digit groups, number words (incl. respelled teens), "point", ordinals. */
    private const val NUMBER_TOKEN = "(?:\\d+(?:[.,:]\\d+)*|$NUMBER_WORD_ALTERNATION|teen|point|first|second|third|fourth|fifth|" +
        "sixth|seventh|eighth|ninth|tenth|eleventh|twelfth|twentieth|thirtieth|fortieth|fiftieth|hundredth|thousandth|millionth)"
    /**
     * A run of two or more number tokens joined by spaces, "and" or hyphens; a cut never falls inside one (H1). Word
     * boundaries are spelled as letter-or-digit classes, not `\\b` or `\\w`: ICU's `\\w` counts "ā" as a word character
     * and the JVM's does not, so the run would otherwise differ between device and unit tests (#2501 review).
     */
    private val numberRunRegex = Regex(
        "(?<![\\p{L}\\p{N}])$NUMBER_TOKEN(?:(?:\\s+(?:and\\s+)?|\\s*-\\s*)$NUMBER_TOKEN)+(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )

    /** Character ranges of the number runs in [text] (see [numberRunRegex]). Exposed for tests. */
    internal fun numberRunRanges(text: String): List<IntRange> = numberRunRegex.findAll(text).map { it.range }.toList()

    private val teenSplitPatterns = listOf(
        "thirteen" to "thir teen", "fourteen" to "four teen", "fifteen" to "fif teen", "sixteen" to "six teen",
        "seventeen" to "seven teen", "eighteen" to "eigh teen", "nineteen" to "nine teen",
    ).map { (word, split) -> Regex("\\b$word\\b", RegexOption.IGNORE_CASE) to split }

    /** Splits teen words so eSpeak keeps the unreduced "teen" (#2115 Inflect teen round). */
    private fun splitTeens(text: String): String = teenSplitPatterns.fold(text) { acc, (pattern, split) ->
        pattern.replace(acc) { match ->
            if (match.value[0].isUpperCase()) split.replaceFirstChar { it.uppercaseChar() } else split
        }
    }

    private val abbreviations = listOf(
        "Dr." to "doctor", "Mr." to "mister", "Mrs." to "missus", "Ms." to "miss",
        "Prof." to "professor", "St." to "saint", "vs." to "versus", "etc." to "et cetera",
        "e.g." to "for example", "i.e." to "that is",
    )

    private val wordOverrides = listOf(
        "Qwen3" to "Qwen three", "Qwen" to "Qwen", "PyTorch" to "pie torch",
        "SQLite" to "ess cue lite", "USB-C" to "you ess bee see",
        "RTX 3060" to "ar tee ex thirty sixty", "RTX 3090" to "ar tee ex thirty ninety",
        "RTX 4090" to "ar tee ex forty ninety", "RTX 5080" to "ar tee ex fifty eighty",
        "RTX 5090" to "ar tee ex fifty ninety",
    )

    /**
     * Inflect only: "one million two hundred thousand dollars and fifty cents" garbled when read as one run (the
     * amount came out as $1,232,050). A comma after the scale word and a sentence break before the cents read it
     * as 1,200,000.50 on the S23U (#2115). Kokoro reads the unchanged text correctly, so this stays out of the shared normaliser.
     * The number phrase may also contain "and" and respelled teens ("two hundred and fifty thousand", "fif teen thousand").
     */
    private val millionCentsClause = Regex("""\b(million|billion) ((?:(?:$NUMBER_WORD_ALTERNATION|and|teen) )+dollars) and ((?:[a-z]+ )*?[a-z]+) cents\b""")

    /** Identifier words whose digits are always read digit by digit (#2621): "locker 7" and "extension 204". */
    private val codeIdentifierWords = setOf("locker", "extension", "order")

    fun normalize(text: String, twentyFourHour: Boolean): String {
        // Owner-picked respellings first (#2685), as Piper does, so the shared normaliser sees the respelled word.
        val lexiconText = PronunciationLexicon.apply(text, PronunciationLexicon.Engine.INFLECT)
        // "(09) 123 4567" → "09 123 4567" before brackets become commas, so the shared normaliser reads grouped digits.
        var value = lexiconText.replace(Regex("""\((0\d{1,2})\)\s*""")) { match -> "${match.groupValues[1]} " }
            .replace('‘', '\'')
            .replace('’', '\'')
            .replace('“', '"')
            .replace('”', '"')
            .replace('–', '-')
            .replace("—", ", ")
            .replace("…", "...")
            .replace("(", ", ").replace(")", ", ")
            .replace("[", ", ").replace("]", ", ")
            .replace("{", ", ").replace("}", ", ")
            .replace(whitespace, " ")
            .trim()

        wordOverrides.forEach { (source, replacement) ->
            value = value.replace(Regex("\\b${Regex.escape(source)}\\b"), replacement)
        }
        abbreviations.forEach { (source, replacement) ->
            value = value.replace(Regex("\\b${Regex.escape(source)}", RegexOption.IGNORE_CASE), replacement)
        }

        value = value.replace(Regex("\\b([A-Z])(?:\\.([A-Z]))+\\.")) { match ->
            match.value.filter { it in 'A'..'Z' }.toCharArray().joinToString(" ")
        }
        value = value.replace(
            // "Unit 3/45" is a flat address read by EnglishSpeechTextNormaliser; a slash form is not spelled as an identifier.
            Regex("\\b(apartment|apt\\.?|suite|unit|room|flight|extension|order|invoice|locker|aisle|gate)\\s+([A-Za-z]?\\d{1,4}[A-Za-z]?)(?!/)\\b", RegexOption.IGNORE_CASE),
        ) { match ->
            // #2621: a digits-only code ("locker 1475", "extension 204", "order 12") is read digit by digit, as the shared
            // normaliser reads codes. Four or more digits after any of these words are read the same way.
            val keyword = match.groupValues[1]
            val token = match.groupValues[2]
            val digitsOnly = token.all { it in '0'..'9' }
            val digitByDigit = digitsOnly && (token.length >= 4 || keyword.lowercase() in codeIdentifierWords)
            "$keyword ${if (digitByDigit) EnglishSpeechTextNormaliser.expandDigits(token) else expandIdentifierToken(token)}"
        }
        value = value.replace(
            Regex("\\b(\\d{3})(?=\\s+(?:North|South|East|West)\\b)", RegexOption.IGNORE_CASE),
        ) { match -> EnglishSpeechTextNormaliser.expandDigits(match.groupValues[1]) }
        value = EnglishSpeechTextNormaliser.normalize(value, twentyFourHour)
        value = splitTeens(value)
        value = millionCentsClause.replace(value) { match ->
            "${match.groupValues[1]}, ${match.groupValues[2]}. And ${match.groupValues[3]} cents"
        }
        value = value.replace(Regex("\\b[A-Z]{2,}\\b")) { match ->
            match.value.map { EnglishSpeechTextNormaliser.letterName(it) }.joinToString(" ")
        }

        value = value.replace(Regex(",(?:\\s*,)+"), ",")
            .replace(Regex(",\\s*([.!?])"), "$1")
            .replace(Regex("\\s+([,;:.!?])"), "$1")
            .replace(Regex("([,;:.!?])(?=\\S)"), "$1 ")
        return value.replace(whitespace, " ").trim()
    }

    /** Upper bound on characters per speech chunk; keeps first-audio latency near one short sentence. */
    const val MAX_SPEECH_CHUNK_CHARS = 120

    /**
     * Upper bound on characters in a reply's first speech chunk (#2505). The first chunk is the first audio, so it is
     * cut at a short sentence or clause boundary instead of waiting for a paragraph-sized chunk.
     */
    const val MAX_FIRST_SPEECH_CHUNK_CHARS = 90

    /**
     * Lower bound on the first chunk (#2505 follow-up): a tiny first clause ("Sure.") gives the next chunk too little
     * time to synthesize, and the reply underruns. A cut shorter than this is not used.
     */
    const val MIN_FIRST_SPEECH_CHUNK_CHARS = 40

    /**
     * A punctuated first cut is used only from this many characters (#2501 review M2). A shorter sentence such as
     * "Sure, I can help you plan that trip today." (42) leaves the next chunk too little time, so the cut falls back
     * to a word boundary near the cap.
     */
    const val MIN_PUNCTUATED_FIRST_CHUNK_CHARS = 60

    /**
     * The character cap for this append's first chunk (#2505). Only the first text of a reply that has something
     * speakable consumes the flag; an append of only markup or whitespace does not, so the real first text still
     * gets the short first chunk (#2501 review L3).
     */
    internal fun firstSpeechChunkCap(firstTextPending: AtomicBoolean, text: String): Int? =
        if (SpeechCardText.speakable(text).isNotBlank() && firstTextPending.getAndSet(false)) {
            MAX_FIRST_SPEECH_CHUNK_CHARS
        } else {
            null
        }

    /**
     * Splits normalized text into speech chunks of at most [maxChunkChars] characters, greedily packing whole
     * sentences and falling back to clause, then word, boundaries only for pieces that are still too long.
     * Chunks are joined in order with single spaces, so no text is dropped or reordered.
     *
     * When [firstChunkMaxChars] is set, the first chunk is cut first at the longest sentence or clause boundary that
     * fits in it (see [splitFirstChunk]); the rest is chunked as usual.
     */
    fun speechChunks(
        normalizedText: String,
        maxChunkChars: Int = MAX_SPEECH_CHUNK_CHARS,
        firstChunkMaxChars: Int? = null,
    ): List<String> {
        require(maxChunkChars > 0) { "maxChunkChars must be positive" }
        require(firstChunkMaxChars == null || firstChunkMaxChars > 0) { "firstChunkMaxChars must be positive" }
        val text = normalizedText.trim()
        if (text.isEmpty()) return emptyList()
        if (firstChunkMaxChars != null && text.length > firstChunkMaxChars) {
            val maxChars = minOf(firstChunkMaxChars, maxChunkChars)
            splitFirstChunk(
                text,
                maxChars,
                minChars = minOf(MIN_FIRST_SPEECH_CHUNK_CHARS, maxChars),
                punctuatedMinChars = minOf(MIN_PUNCTUATED_FIRST_CHUNK_CHARS, maxChars),
            )?.let { (first, rest) ->
                return listOf(first) + speechChunks(rest, maxChunkChars)
            }
        }

        val chunks = mutableListOf<String>()
        var current = StringBuilder()
        fun pack(piece: String) {
            when {
                current.isEmpty() -> current.append(piece)
                current.length + 1 + piece.length <= maxChunkChars -> current.append(' ').append(piece)
                else -> {
                    chunks += current.toString()
                    current = StringBuilder(piece)
                }
            }
        }

        for (sentence in text.split(sentenceBoundary)) {
            val trimmed = sentence.trim()
            if (trimmed.isEmpty()) continue
            for (piece in boundedPieces(trimmed, maxChunkChars)) pack(piece)
        }
        if (current.isNotEmpty()) chunks += current.toString()
        return chunks
    }

    /**
     * Lazily phonemizes [speechChunks] one chunk at a time, so each chunk can be synthesized before the next is
     * phonemized. Phoneme length stays under the runner's cap; the phonemizer runs only when the sequence is consumed.
     */
    fun phonemizeSpeechChunks(
        normalizedText: String,
        maxChunkChars: Int = MAX_SPEECH_CHUNK_CHARS,
        maxPhonemeLength: Int = InflectMicroOnnxRunner.MAX_PHONEME_TEXT_LENGTH,
        phonemize: (String) -> String,
    ): Sequence<PhonemizedChunk> = speechChunks(normalizedText, maxChunkChars).asSequence().flatMap { chunk ->
        phonemizeChunks(
            normalizedText = chunk,
            maxPhonemeLength = maxPhonemeLength,
            phonemize = phonemize,
        ).asSequence()
    }

    /**
     * Lazy synthesis units for one raw reply: speakable text, normalized, speech chunks, then phonemized pieces in
     * order. A part that cannot be normalized or phonemized goes to [onSkip] and the rest of the text still yields
     * (the reply stream's failure contract).
     */
    fun speechPieces(
        rawText: String,
        twentyFourHour: Boolean,
        onSkip: (Exception) -> Unit,
        firstChunkMaxChars: Int? = null,
        phonemize: (String) -> String,
    ): Sequence<PhonemizedChunk> = sequence {
        val normalized = try {
            normalize(SpeechCardText.speakable(rawText), twentyFourHour)
        } catch (error: Exception) {
            onSkip(error)
            return@sequence
        }
        for (speechChunk in speechChunks(normalized, firstChunkMaxChars = firstChunkMaxChars)) {
            val pieces = try {
                phonemizeChunks(speechChunk, phonemize = phonemize)
            } catch (error: Exception) {
                onSkip(error)
                // A phonemizer call past its budget (#2257) ends the reply here, not one budget per later chunk.
                if (error is TimeoutException) return@sequence
                continue
            }
            yieldAll(pieces)
        }
    }

    /**
     * Cuts [text] (trimmed, longer than [maxChars]) into a first chunk of [minChars] to [maxChars] characters and the
     * rest (#2505). The cut goes at the longest sentence or clause boundary that fits; a word boundary is used only when
     * no punctuation fits. Cuts never fall inside a number ([splitsNumber]). Returns null when no allowed cut fits.
     */
    private fun splitFirstChunk(text: String, maxChars: Int, minChars: Int, punctuatedMinChars: Int): Pair<String, String>? {
        val numberRuns = numberRunRanges(text)
        // The loop ascends, so the last qualifying punctuated cut is the longest one that fits.
        var punctuatedCut: Int? = null
        var wordCut: Int? = null
        for (index in text.indices) {
            if (!text[index].isWhitespace()) continue
            val head = text.substring(0, index).trimEnd()
            if (head.isEmpty() || head.length < minChars) continue
            if (head.length > maxChars) break
            val rest = text.substring(index).trimStart()
            if (rest.isEmpty() || splitsNumber(head, rest)) continue
            if (numberRuns.any { index > it.first && index <= it.last }) continue
            if (head.last() in FIRST_CHUNK_PUNCTUATION) {
                if (head.length >= punctuatedMinChars) punctuatedCut = index
            } else {
                wordCut = index
            }
        }
        val cut = punctuatedCut ?: wordCut ?: return null
        return text.substring(0, cut).trimEnd() to text.substring(cut).trimStart()
    }

    /**
     * True when a cut between [head] and [rest] would split a number phrase: a scale word and a number word on either
     * side ("one million, two hundred", "one | million") or two digit groups ("3, 45"). Plain number words in a list
     * ("five, six") may be cut.
     */
    private fun splitsNumber(head: String, rest: String): Boolean {
        val lastToken = head.substringAfterLast(' ').trimEnd(*FIRST_CHUNK_PUNCTUATION.toCharArray()).lowercase()
        val firstToken = rest.substringBefore(' ').trimEnd(*FIRST_CHUNK_PUNCTUATION.toCharArray()).lowercase()
        val scaleBeforeNumber = lastToken in numberScaleWords && firstToken in numberWords
        val numberBeforeScale = lastToken in numberWords && firstToken in numberScaleWords
        val bothDigits = lastToken.lastOrNull()?.isDigit() == true && firstToken.firstOrNull()?.isDigit() == true
        return scaleBeforeNumber || numberBeforeScale || bothDigits
    }

    private fun boundedPieces(sentence: String, maxChunkChars: Int): List<String> {
        if (sentence.length <= maxChunkChars) return listOf(sentence)
        return sentence.split(clauseBoundary).flatMap { clause ->
            val trimmed = clause.trim()
            if (trimmed.length <= maxChunkChars) listOf(trimmed) else wordPieces(trimmed, maxChunkChars)
        }
    }

    /**
     * Packs words into pieces of at most [maxChunkChars]. A number run is one unit, so an ordinary split never cuts
     * inside it (#2501 review L-c). A run longer than the cap is kept whole as its own piece rather than cut.
     */
    private fun wordPieces(text: String, maxChunkChars: Int): List<String> {
        val runs = numberRunRanges(text)
        val words = Regex("\\S+").findAll(text).map { it.range.first to it.value }.toList()
        val units = mutableListOf<String>()
        var index = 0
        while (index < words.size) {
            val start = words[index].first
            var end = start + words[index].second.length
            index++
            // The whitespace before a word sits at first - 1; a cut there lands inside a run when it is strictly within one.
            while (index < words.size && runs.any { (words[index].first - 1) > it.first && (words[index].first - 1) <= it.last }) {
                end = words[index].first + words[index].second.length
                index++
            }
            units += text.substring(start, end)
        }
        val pieces = mutableListOf<String>()
        val current = StringBuilder()
        for (word in units) {
            when {
                current.isEmpty() -> current.append(word)
                current.length + 1 + word.length <= maxChunkChars -> current.append(' ').append(word)
                else -> {
                    pieces += current.toString()
                    current.setLength(0)
                    current.append(word)
                }
            }
        }
        if (current.isNotEmpty()) pieces += current.toString()
        return pieces
    }

    fun applyPhonemeOverrides(phonemes: String): String {
        var value = Normalizer.normalize(phonemes, Normalizer.Form.NFD)
        value = value.replace("sˈæskɐtʃˌuːən", "sɐskˈætʃəwən")
        value = value.replace("flʊɹɹˈɛsənt", "flʊˈɹɛsənt")
        value = value.replace("θˈaʊzənd", "θˈaʊzˌænd")
        value = value.replace("mˈɪliən", "mˈɪljən")
        // eSpeak reads the split "nine teen" with a stress on both halves; "nineteen" is naɪntˈiːn (#2118 owner pick).
        value = value.replace(Regex("(?<!\\S)nˈaɪn tˈiːn(?=[\\s.,;:!?]|$)"), "naɪntˈiːn")
        return value.replace(whitespace, " ").trim()
    }

    /**
     * Phonemes for [text] with each Inflect phoneme override (#3362) spoken in place of its written span. The text
     * between overrides is phonemized on its own by [phonemize] and the override's IPA goes in order. Text with no
     * override takes the same path as before: [phonemize] then [applyPhonemeOverrides].
     */
    fun phonemizeWithOverrides(text: String, phonemize: (String) -> String): String {
        val spans = PronunciationLexicon.inflectPhonemeSpans(text)
        if (spans.isEmpty()) return applyPhonemeOverrides(phonemize(text))
        val nfc = Normalizer.normalize(text, Normalizer.Form.NFC)
        val parts = mutableListOf<String>()
        var cursor = 0
        for (span in spans) {
            appendInflectLiteral(parts, nfc.substring(cursor, span.start), phonemize)
            parts += span.phonemes
            cursor = span.end
        }
        appendInflectLiteral(parts, nfc.substring(cursor), phonemize)
        return applyPhonemeOverrides(parts.joinToString(" "))
    }

    private fun appendInflectLiteral(parts: MutableList<String>, piece: String, phonemize: (String) -> String) {
        val trimmed = piece.trim()
        if (trimmed.isEmpty()) return
        if (trimmed.none { Character.isLetterOrDigit(it) }) {
            // Punctuation alone has no phonemes from the phonemizer. Keep the marks Inflect can speak as pauses.
            val marks = trimmed.filter { it in INFLECT_PAUSE_MARKS }
            if (marks.isNotEmpty()) parts += marks
            return
        }
        val phonemes = applyPhonemeOverrides(phonemize(trimmed))
        if (phonemes.isNotBlank()) parts += phonemes
    }

    private const val INFLECT_PAUSE_MARKS = ",.;:!?"

    data class PhonemizedChunk(
        val text: String,
        val phonemes: String,
    )

    /**
     * Keeps normalized text as one chunk when it fits, then splits at punctuation boundaries and
     * at words only when one punctuation-delimited segment still exceeds the ONNX frontend bound.
     *
     * A text longer than [clauseSplitPhonemeLength] that contains a number word is first split at " and " joins between
     * clauses, nearest the middle first. Inflect garbled "fifteen thousand" in "The stadium holds fifteen thousand people
     * and cost one million …" (#2115) while the same phrase alone rendered correctly. Joins before a number word ("two
     * thousand and five", "two thousand and eighteen") are kept, as are joins that would leave a side under
     * [MIN_CLAUSE_SPLIT_CHARS] characters.
     */
    fun phonemizeChunks(
        normalizedText: String,
        maxPhonemeLength: Int = InflectMicroOnnxRunner.MAX_PHONEME_TEXT_LENGTH,
        clauseSplitPhonemeLength: Int = CLAUSE_SPLIT_PHONEME_LENGTH,
        phonemize: (String) -> String,
    ): List<PhonemizedChunk> {
        require(maxPhonemeLength > 0) { "maxPhonemeLength must be positive" }
        val text = normalizedText.trim()
        if (text.isEmpty()) return emptyList()

        fun phonemizeChecked(value: String): String =
            phonemize(value).also { require(it.isNotBlank()) { "Phonemizer returned empty output." } }

        val completePhonemes = phonemizeChecked(text)
        val clauses = if (completePhonemes.length > clauseSplitPhonemeLength && numberWordInText.containsMatchIn(text)) {
            splitAtAndClauses(text, clauseSplitPhonemeLength, ::phonemizeChecked)
        } else {
            listOf(text)
        }
        if (clauses.size == 1 && completePhonemes.length <= maxPhonemeLength) {
            return listOf(PhonemizedChunk(text, completePhonemes))
        }
        return clauses.flatMap { clause ->
            chunkClause(
                text = clause,
                maxPhonemeLength = maxPhonemeLength,
                phonemize = ::phonemizeChecked,
                knownPhonemes = completePhonemes.takeIf { clauses.size == 1 },
            )
        }
    }

    /**
     * Splits at " and " joins that begin a clause, nearest the middle first, until each part fits or no join is left.
     * Each side keeps at least [MIN_CLAUSE_SPLIT_CHARS] characters, so a split never leaves a fragment like "Fish."
     */
    private fun splitAtAndClauses(text: String, softLength: Int, phonemize: (String) -> String): List<String> {
        if (phonemize(text).length <= softLength) return listOf(text)
        val middle = text.length / 2
        val join = Regex(" and ").findAll(text)
            .map { it.range.first }
            .filterNot { numberWordAfterAnd.containsMatchIn(text.substring(it + 1)) }
            .filter { it >= MIN_CLAUSE_SPLIT_CHARS && text.length - it - 1 >= MIN_CLAUSE_SPLIT_CHARS }
            .minByOrNull { abs(it - middle) }
            ?: return listOf(text)
        val before = text.substring(0, join).trimEnd(',').let { if (SpeechTerminalPunctuation.endsWith(it, ".!?;:")) it else "$it." }
        val after = text.substring(join + 1)
        return splitAtAndClauses(before, softLength, phonemize) + splitAtAndClauses(after, softLength, phonemize)
    }

    private fun chunkClause(
        text: String,
        maxPhonemeLength: Int,
        phonemize: (String) -> String,
        knownPhonemes: String?,
    ): List<PhonemizedChunk> {
        val segments = text.split(Regex("(?<=[.!?;,:])\\s+"))
        val initialSegmentPhonemes = knownPhonemes.takeIf { segments.size == 1 }
        return segments
            .asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .flatMap { segment ->
                phonemizeSegment(
                    text = segment,
                    maxPhonemeLength = maxPhonemeLength,
                    phonemize = phonemize,
                    initialPhonemes = initialSegmentPhonemes,
                ).asSequence()
            }
            .toList()
    }

    private fun phonemizeSegment(
        text: String,
        maxPhonemeLength: Int,
        phonemize: (String) -> String,
        initialPhonemes: String? = null,
    ): List<PhonemizedChunk> {
        val phonemes = initialPhonemes ?: phonemize(text)
        if (phonemes.length <= maxPhonemeLength) {
            return listOf(PhonemizedChunk(text, phonemes))
        }

        val chunks = mutableListOf<PhonemizedChunk>()
        var currentText: String? = null
        var currentPhonemes: String? = null
        for (word in text.split(whitespace).filter(String::isNotEmpty)) {
            val candidateText = currentText?.let { "$it $word" } ?: word
            val candidatePhonemes = phonemize(candidateText)
            if (candidatePhonemes.length <= maxPhonemeLength) {
                currentText = candidateText
                currentPhonemes = candidatePhonemes
                continue
            }
            val completedText = currentText
            val completedPhonemes = currentPhonemes
            if (completedText != null && completedPhonemes != null) {
                chunks += PhonemizedChunk(completedText, completedPhonemes)
            }
            val wordPhonemes = phonemize(word)
            require(wordPhonemes.length <= maxPhonemeLength) {
                "Inflect word exceeds $maxPhonemeLength phoneme characters."
            }
            currentText = word
            currentPhonemes = wordPhonemes
        }
        currentText?.let { chunks += PhonemizedChunk(it, currentPhonemes!!) }
        return chunks
    }

    private fun expandIdentifierToken(token: String): String {
        val match = Regex("^([A-Za-z]?)(\\d+)([A-Za-z]?)$").matchEntire(token) ?: return token
        val prefix = match.groupValues[1]
        val digits = match.groupValues[2]
        val suffix = match.groupValues[3]
        val pieces = buildList {
            if (prefix.isNotEmpty()) add(EnglishSpeechTextNormaliser.letterName(prefix[0]))
            add(if (digits.length == 3 || digits.startsWith('0')) EnglishSpeechTextNormaliser.expandDigits(digits) else EnglishSpeechTextNormaliser.numberToWords(digits.toLong()))
            if (suffix.isNotEmpty()) add(EnglishSpeechTextNormaliser.letterName(suffix[0]))
        }
        return pieces.joinToString(" ")
    }
}
