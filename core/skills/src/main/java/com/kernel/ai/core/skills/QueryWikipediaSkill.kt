package com.kernel.ai.core.skills

import android.util.Log
import com.kernel.ai.core.inference.diagnostics.DebugVerboseLog
import com.kernel.ai.core.skills.js.JsSkillRunner
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "KernelAI"

private val WIKIPEDIA_NO_RESULT_PREFIXES = listOf(
    "No Wikipedia results found for:",
    "Wikipedia search failed for:",
    "Couldn't fetch Wikipedia article for:",
    "Wikipedia has no summary for:",
)

internal fun extractWikipediaTitle(result: String): String =
    result.lineSequence().firstOrNull()?.trim().orEmpty()

private val WIKIPEDIA_IDENTIFIER_TOKEN_REGEX = Regex("""\b(?=[A-Za-z0-9-]{4,}\b)(?=[A-Za-z0-9-]*[A-Za-z])(?=[A-Za-z0-9-]*\d)[A-Za-z0-9-]+\b""")

internal fun isIdentifierLikeWikipediaQuery(query: String): Boolean =
    WIKIPEDIA_IDENTIFIER_TOKEN_REGEX.containsMatchIn(query)

internal fun hasConfidentWikipediaIdentifierMatch(query: String, title: String): Boolean {
    val normalizedTitle = title.lowercase().filter { it.isLetterOrDigit() }
    if (normalizedTitle.isBlank()) return false
    val normalizedQuery = query.lowercase().filter { it.isLetterOrDigit() }
    if (normalizedQuery.isNotBlank() &&
        (normalizedTitle == normalizedQuery ||
            normalizedTitle.contains(normalizedQuery) ||
            normalizedQuery.contains(normalizedTitle))
    ) {
        return true
    }
    val queryTokens = WIKIPEDIA_IDENTIFIER_TOKEN_REGEX
        .findAll(query)
        .map { token -> token.value.lowercase().filter { it.isLetterOrDigit() } }
        .filter { it.isNotBlank() }
        .toList()
    val titleTokens = WIKIPEDIA_IDENTIFIER_TOKEN_REGEX
        .findAll(title)
        .map { token -> token.value.lowercase().filter { it.isLetterOrDigit() } }
        .filter { it.isNotBlank() }
        .toList()
    return queryTokens.any { queryToken ->
        normalizedTitle.contains(queryToken) ||
            titleTokens.any { titleToken -> areEquivalentWikipediaIdentifierTokens(queryToken, titleToken) }
    }
}

private fun areEquivalentWikipediaIdentifierTokens(queryToken: String, titleToken: String): Boolean {
    if (queryToken == titleToken ||
        queryToken.contains(titleToken) ||
        titleToken.contains(queryToken)
    ) {
        return true
    }
    val queryParts = splitWikipediaIdentifierToken(queryToken)
    val titleParts = splitWikipediaIdentifierToken(titleToken)
    if (queryParts.size != titleParts.size) return false
    val hasTrailingLetters = queryParts.size >= 3 &&
        queryParts.last().all(Char::isLetter) &&
        queryParts[queryParts.lastIndex - 1].all(Char::isDigit)
    return queryParts.indices.all { index ->
        val queryPart = queryParts[index]
        val titlePart = titleParts[index]
        when {
            queryPart.all(Char::isDigit) && titlePart.all(Char::isDigit) -> queryPart == titlePart
            queryPart.all(Char::isLetter) && titlePart.all(Char::isLetter) -> {
                if (index == 0 && hasTrailingLetters) {
                    titlePart.startsWith(queryPart) || queryPart.startsWith(titlePart)
                } else {
                    queryPart == titlePart
                }
            }
            else -> false
        }
    }
}

private fun splitWikipediaIdentifierToken(token: String): List<String> =
    Regex("""[A-Za-z]+|\d+""").findAll(token).map { it.value }.toList()

internal fun filterWikipediaResult(query: String, result: String): String {
    if (!isIdentifierLikeWikipediaQuery(query)) return result
    if (WIKIPEDIA_NO_RESULT_PREFIXES.any { result.startsWith(it) }) {
        return "No confident Wikipedia result found for: $query"
    }
    val title = extractWikipediaTitle(result)
    return if (hasConfidentWikipediaIdentifierMatch(query, title)) {
        result
    } else {
        "No confident Wikipedia result found for: $query"
    }
}

private val WIKIPEDIA_FACTUAL_QUESTION_REGEX = Regex(
    """^\s*(?:is|are|was|were|did|does|do|has|have|had|can|could|will|would|who|what|when|where|why|how|which|whose)\s+\S+""",
    RegexOption.IGNORE_CASE,
)

/**
 * True when [text] is phrased as a question (auxiliary or wh- word first), e.g. "Is Andy Samberg
 * Jewish?". Such Wikipedia lookups return question-relevant evidence for the model to answer from
 * (#1689) instead of a terminal article summary.
 */
fun isFactualWikipediaQuestion(text: String): Boolean =
    WIKIPEDIA_FACTUAL_QUESTION_REGEX.containsMatchIn(text)

private val EXPLICIT_WIKIPEDIA_PREFIX_REGEX = Regex(
    """^\s*(?:(?:search|look\s+up)\s+(?:on\s+)?wikipedia\s+(?:for\s+)?|look\s+up\s+|search\s+|wikipedia\s+)""",
    RegexOption.IGNORE_CASE,
)
private val EXPLICIT_WIKIPEDIA_SUFFIX_REGEX = Regex("""\s+on\s+wikipedia\s*[?!.]*\s*$""", RegexOption.IGNORE_CASE)

/** Removes the explicit "search/look up [on] Wikipedia" wrapper so the question check sees the question itself (#1689). */
private fun stripExplicitWikipediaWrapper(text: String): String =
    text.replace(EXPLICIT_WIKIPEDIA_PREFIX_REGEX, "").replace(EXPLICIT_WIKIPEDIA_SUFFIX_REGEX, "").trim()

internal data class WikipediaArticleEvidence(
    val title: String,
    val url: String,
    val summary: String,
    val extract: String,
)

/** Parses the JSON emitted by the JS skill in evidence mode; null for its plain-text no-result messages. */
internal fun parseWikipediaArticleEvidence(raw: String): WikipediaArticleEvidence? {
    if (!raw.trimStart().startsWith("{")) return null
    return runCatching {
        val json = JSONObject(raw)
        WikipediaArticleEvidence(
            title = json.optString("title"),
            url = json.optString("url"),
            summary = json.optString("summary"),
            extract = json.optString("extract"),
        )
    }.getOrNull()?.takeIf { it.title.isNotBlank() }
}

internal const val WIKIPEDIA_MAX_EVIDENCE_PASSAGES = 2
internal const val WIKIPEDIA_MAX_PASSAGE_CHARS = 280
internal const val WIKIPEDIA_MAX_EVIDENCE_CHARS = 1_500
private const val WIKIPEDIA_MAX_QUESTION_CHARS = 160
private const val WIKIPEDIA_MAX_TITLE_CHARS = 60
private const val WIKIPEDIA_MAX_URL_CHARS = 120
private const val WIKIPEDIA_MAX_SUMMARY_CHARS = 180
private const val WIKIPEDIA_MAX_HEADING_CHARS = 32

private val WIKIPEDIA_QUESTION_STOPWORDS = setOf(
    "is", "are", "was", "were", "did", "does", "do", "has", "have", "had", "can", "could", "will",
    "would", "who", "what", "when", "where", "why", "how", "which", "whose", "the", "and", "for",
    "from", "with", "about", "into", "that", "this", "his", "her", "hers", "him", "she", "they",
    "them", "their", "its", "any", "ever", "been", "being", "much", "many", "please", "tell",
    "wikipedia", "there", "not",
)

private val WIKIPEDIA_SKIPPED_SECTIONS = setOf(
    "references", "external links", "see also", "further reading", "notes", "bibliography", "sources",
)

private val WIKIPEDIA_HEADING_REGEX = Regex("""^=+\s*(.+?)\s*=+$""")
private val WIKIPEDIA_WORD_REGEX = Regex("""[\p{L}\p{N}]+""")

private fun wikipediaWords(text: String): List<String> =
    WIKIPEDIA_WORD_REGEX.findAll(text.lowercase()).map { it.value }.toList()

private fun isWikipediaWordVariant(a: String, b: String): Boolean =
    a.startsWith(b) || (b.startsWith(a) && a.length >= 4)

/**
 * Question terms that can discriminate passages: drops stopwords and anything naming the article
 * subject itself (including speech-like variants such as "Samberger" for "Samberg").
 */
internal fun wikipediaQuestionKeywords(question: String, subject: String): List<String> {
    val subjectWords = wikipediaWords(subject).filter { it.length >= 3 }
    return wikipediaWords(question)
        .filter { it.length >= 3 && it !in WIKIPEDIA_QUESTION_STOPWORDS }
        .filterNot { word -> subjectWords.any { isWikipediaWordVariant(word, it) || isWikipediaWordVariant(it, word) } }
        .distinct()
}

internal data class WikipediaPassage(val heading: String?, val text: String)

/**
 * Selects at most [WIKIPEDIA_MAX_EVIDENCE_PASSAGES] article paragraphs that mention question
 * keywords, ranked by distinct keyword hits, then article order. Each excerpt is bounded to
 * [WIKIPEDIA_MAX_PASSAGE_CHARS] and starts at the sentence containing the first hit.
 */
internal fun selectWikipediaPassages(extract: String, keywords: List<String>): List<WikipediaPassage> {
    if (keywords.isEmpty()) return emptyList()
    var heading: String? = null
    val scored = mutableListOf<Triple<Int, Int, WikipediaPassage>>()
    extract.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
        val headingMatch = WIKIPEDIA_HEADING_REGEX.matchEntire(line)
        if (headingMatch != null) {
            heading = headingMatch.groupValues[1]
            return@forEach
        }
        if (heading?.lowercase() in WIKIPEDIA_SKIPPED_SECTIONS) return@forEach
        val words = wikipediaWords(line)
        val hits = keywords.filter { keyword -> words.any { isWikipediaWordVariant(it, keyword) } }
        if (hits.isEmpty()) return@forEach
        scored += Triple(hits.size, scored.size, WikipediaPassage(heading, excerptAround(line, hits)))
    }
    return scored
        .sortedWith(compareByDescending<Triple<Int, Int, WikipediaPassage>> { it.first }.thenBy { it.second })
        .take(WIKIPEDIA_MAX_EVIDENCE_PASSAGES)
        .map { it.third }
}

private fun excerptAround(paragraph: String, hits: List<String>): String {
    if (paragraph.length <= WIKIPEDIA_MAX_PASSAGE_CHARS) return paragraph
    val lower = paragraph.lowercase()
    val firstHit = hits.mapNotNull { hit ->
        Regex("""(?<![\p{L}\p{N}])${Regex.escape(hit)}""").find(lower)?.range?.first
    }.minOrNull() ?: 0
    val sentenceStart = lower.lastIndexOf(". ", firstHit).let { if (it < 0) 0 else it + 2 }
    val end = (sentenceStart + WIKIPEDIA_MAX_PASSAGE_CHARS).coerceAtMost(paragraph.length)
    return (if (sentenceStart > 0) "…" else "") +
        paragraph.substring(sentenceStart, end).trim() +
        (if (end < paragraph.length) "…" else "")
}

internal fun formatWikipediaEvidence(question: String, evidence: WikipediaArticleEvidence): String {
    val passages = selectWikipediaPassages(
        evidence.extract,
        wikipediaQuestionKeywords(question, evidence.title),
    )
    val block = buildString {
        appendLine("Wikipedia evidence for the user's question: \"${question.take(WIKIPEDIA_MAX_QUESTION_CHARS)}\"")
        appendLine("Article: ${evidence.title.take(WIKIPEDIA_MAX_TITLE_CHARS)}")
        if (evidence.url.isNotBlank()) appendLine("Source: ${evidence.url.take(WIKIPEDIA_MAX_URL_CHARS)}")
        appendLine()
        appendLine("Summary: ${evidence.summary.trim().take(WIKIPEDIA_MAX_SUMMARY_CHARS)}")
        appendLine()
        if (passages.isEmpty()) {
            appendLine("No other passage in the article mentions the question's terms.")
        } else {
            appendLine("Relevant passages:")
            passages.forEach { passage ->
                val heading = passage.heading?.take(WIKIPEDIA_MAX_HEADING_CHARS)
                appendLine("- ${heading?.let { "[$it] " }.orEmpty()}${passage.text}")
            }
        }
    }.trimEnd()
    val instructionSuffix = "\n\n$WIKIPEDIA_EVIDENCE_ANSWER_RULE"
    return block
        .take(WIKIPEDIA_MAX_EVIDENCE_CHARS - instructionSuffix.length)
        .trimEnd() + instructionSuffix
}

/** Removes model-only guidance from Wikipedia evidence before exposing a tool result to the UI. */
fun toVisibleWikipediaEvidenceResult(result: String): String =
    result.removeSuffix("\n\n$WIKIPEDIA_EVIDENCE_ANSWER_RULE")

private val WIKIPEDIA_DISAMBIGUATION_FALLBACK_REGEX =
    Regex("""^Wikipedia lists several topics named "(.+?)" and does not single one out""")

private const val WIKIPEDIA_EVIDENCE_ANSWER_RULE =
    "Answer the user's question directly, using only this evidence. If it does not establish the " +
        "answer, say Wikipedia does not establish it; do not guess or infer it from unrelated biography."

internal fun wikipediaNoEvidenceResult(query: String, question: String): String =
    "No confident Wikipedia article found for: $query\n" +
        "Wikipedia did not provide evidence for the user's question: \"$question\". " +
        "Say that Wikipedia did not establish an answer; do not guess."

/** Model instruction appended to article context. The model answers in its own words (#2437 owner decision). */
private const val WIKIPEDIA_ARTICLE_ANSWER_RULE =
    "Answer the user from this article in your own words; do not paste it back verbatim. " +
        "Do not write out the URL."

/**
 * Article text for the model: the summary, with the source link kept as "Source:" so the model can cite it
 * instead of pasting a "Read more" line. No-result messages pass through unchanged.
 */
internal fun articleContext(query: String, raw: String): String {
    val filtered = filterWikipediaResult(query, raw)
    if (isWikipediaNoResult(raw) || filtered.startsWith("No confident Wikipedia result found for:")) return filtered
    return filtered.replace("\n\nRead more: ", "\n\nSource: ").trimEnd() + "\n\n" + WIKIPEDIA_ARTICLE_ANSWER_RULE
}

/**
 * What the user sees if the model cannot answer a Wikipedia turn (#2437): the topic-list line for a disambiguation
 * fallback, or the article summary with its source. Null for any other content.
 */
fun wikipediaModelFallback(content: String): String? {
    WIKIPEDIA_DISAMBIGUATION_FALLBACK_REGEX.find(content)?.let { match ->
        return "Wikipedia lists several topics called ${match.groupValues[1]}. Which one did you mean?"
    }
    val noResultPrefix = (WIKIPEDIA_NO_RESULT_PREFIXES + "No confident Wikipedia result found for:")
        .firstOrNull { content.startsWith(it) }
    if (noResultPrefix != null) {
        val topic = content.removePrefix(noResultPrefix).trim()
        return "I couldn't find a confident Wikipedia article for $topic."
    }
    val suffix = "\n\n" + WIKIPEDIA_ARTICLE_ANSWER_RULE
    return if (content.endsWith(suffix)) content.removeSuffix(suffix) else null
}

/** What the user sees for a Wikipedia result, and what voice speaks for it. The speech never includes a URL (#2595). */
data class WikipediaVisibleResult(val text: String, val spokenText: String)

/** Opening line of the evidence block [formatWikipediaEvidence] builds for the model. */
private const val WIKIPEDIA_EVIDENCE_OPENING = "Wikipedia evidence for the user's question:"

/**
 * The user-facing form of a query-wikipedia result when its pass was cut after the tool ran (#2595, review H1). Reuses
 * [wikipediaModelFallback] for the article and no-result shapes. The evidence block maps to "Article — Summary" with its
 * source line. Null for anything else, so model-only instructions (the disambiguation and no-evidence guidance) are never shown.
 */
fun wikipediaVisibleResult(content: String): WikipediaVisibleResult? {
    wikipediaModelFallback(content)?.let { fallback ->
        val spoken = fallback.substringBefore("\n\nSource: ").trim()
        return WikipediaVisibleResult(text = fallback, spokenText = spoken).takeIf { spoken.isNotBlank() }
    }
    if (!content.startsWith(WIKIPEDIA_EVIDENCE_OPENING)) return null
    val title = Regex("(?m)^Article: (.+)$").find(content)?.groupValues?.get(1)?.trim()
    val summary = Regex("(?m)^Summary: (.+)$").find(content)?.groupValues?.get(1)?.trim()
    val source = Regex("(?m)^Source: (.+)$").find(content)?.groupValues?.get(1)?.trim()
    if (title.isNullOrBlank() || summary.isNullOrBlank()) return null
    val spoken = "$title — $summary"
    val text = if (source.isNullOrBlank()) spoken else "$spoken\n\nSource: $source"
    return WikipediaVisibleResult(text = text, spokenText = spoken)
}

/** First line of a plain-text result for a disambiguation page; set by the query-wikipedia JS skill (#2437). */
internal const val WIKIPEDIA_DISAMBIGUATION_PREFIX = "Wikipedia disambiguation page for:"

/**
 * True when a query-wikipedia result is a disambiguation page (Wikipedia REST summary type "disambiguation"),
 * in either plain-text or evidence-JSON form. Such a page is a list of topics, never an answer (#2437).
 */
internal fun isWikipediaDisambiguation(raw: String): Boolean {
    if (raw.trimStart().startsWith("{")) {
        return runCatching { JSONObject(raw).optBoolean("disambiguation") }.getOrDefault(false)
    }
    return raw.startsWith(WIKIPEDIA_DISAMBIGUATION_PREFIX)
}

private fun isWikipediaNoResult(raw: String): Boolean =
    WIKIPEDIA_NO_RESULT_PREFIXES.any { raw.startsWith(it) }

/**
 * Public skill surface for Wikipedia lookups.
 *
 * The model loads this skill's focused instructions, then executes the existing [RunJsSkill]
 * gateway with `skill_name="query-wikipedia"`. This mirrors AI Edge Gallery's pattern where
 * skills are selected individually even when they share the same JS runtime underneath.
 */
@Singleton
class QueryWikipediaSkill @Inject constructor(
    private val runner: JsSkillRunner,
    private val homeCountry: HomeCountryProvider,
) : Skill {

    override val name = "query_wikipedia"
    override val description =
        "Look up a named person, place, organisation, event, or other encyclopedia topic on " +
            "Wikipedia and return grounded factual context. Use ONLY for explicit Wikipedia " +
            "searches or fact lookups about a specific named entity. NOT for unit, measurement, " +
            "or cooking conversions, arithmetic, weather, date/time, definitions, or how-to questions."

    override val schema = SkillSchema(
        parameters = mapOf(
            "query" to SkillParameter(
                type = "string",
                description = "The topic, entity, or article title to look up on Wikipedia.",
            ),
        ),
        required = listOf("query"),
    )

    override val examples = listOf(
        "Person lookup → {\"name\":\"query_wikipedia\",\"arguments\":{\"query\":\"Taika Waititi\"}}",
        "War lookup → {\"name\":\"query_wikipedia\",\"arguments\":{\"query\":\"Second Schleswig War\"}}",
    )

    override val fullInstructions: String = buildString {
        appendLine("$name: $description")
        appendLine()
        appendLine("Instructions:")
        appendLine("- Call the queryWikipedia tool directly with the query argument.")
        appendLine("- For factual questions phrased as a sentence, search for the core topic/entity when possible.")
        appendLine("  Example: \"When was Constantinople founded?\" → query=\"Constantinople\"")
        appendLine("- After the tool returns, answer from the Wikipedia result. If the result is clearly off-topic, say so instead of pretending it answered the question.")
        appendLine("- Do NOT use Wikipedia for unit/measurement/cooking conversions (e.g. cups to grams), arithmetic, weather, date/time, definitions, or how-to questions. Answer those directly without calling this tool.")
        appendLine()
        appendLine("Tool format:")
        appendLine("- Call queryWikipedia with the resolved topic or entity as the query argument.")
        appendLine()
        appendLine("Examples:")
        appendLine("  Wikipedia search → queryWikipedia(query=\"New Zealand\")")
        appendLine("  Founding date lookup → queryWikipedia(query=\"Constantinople\")")
    }

    override suspend fun execute(call: SkillCall): SkillResult {
        val query = call.arguments["query"]?.trim()
            ?: return SkillResult.modelHint(name, "Missing required parameter: query.")
        val question = call.arguments[QUESTION_ARGUMENT]?.let(::stripExplicitWikipediaWrapper)?.takeIf { isFactualWikipediaQuestion(it) }
        return try {
            lookup(query, question)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Runner failures (timeout, load error, JS error, renderer gone) must not escape: the explicit
            // chat path calls this skill directly and would crash the app (#2134).
            // Release logs carry no user content: query text is logged only under the debug verbose gate.
            val queryLog = if (DebugVerboseLog.active()) " query=$query" else ""
            Log.e(TAG, "QueryWikipediaSkill: lookup failed reason=${e::class.simpleName} queryLength=${query.length}$queryLog", e)
            SkillResult.Failure(name, "Wikipedia lookup failed for '$query': ${e.message}")
        }
    }

    private suspend fun lookup(query: String, question: String?): SkillResult {
        val first = fetch(query, question)
        // A standard article (even a namesake such as Cambridge or Victoria) is the answer; no second lookup.
        if (!isWikipediaDisambiguation(first)) return resultFor(query, first, question)
        // #2437: a disambiguation page lists several topics, so it is not an answer. Retry once with the user's home
        // country ("Queenstown, New Zealand"), exact so no search step runs; otherwise the model answers or asks.
        val qualified = homeQualifiedQuery(query) ?: return disambiguationFallback(query, question)
        val retry = try {
            fetch(qualified, question, exact = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return disambiguationFallback(query, question)
        }
        // The exact lookup can still redirect elsewhere: accept only a title that starts with the requested place.
        val retryTitle = parseWikipediaArticleEvidence(retry)?.title ?: extractWikipediaTitle(retry)
        if (isWikipediaDisambiguation(retry) || isWikipediaNoResult(retry) ||
            !retryTitle.startsWith("$query,", ignoreCase = true)
        ) {
            return disambiguationFallback(query, question)
        }
        return resultFor(qualified, retry, question)
    }

    /** "<query>, <home country>" when a home country is set and the query does not already name a place or country. */
    private fun homeQualifiedQuery(query: String): String? {
        if (query.contains(',')) return null
        val country = homeCountry.homeCountryCode()?.let { HomeCountryProvider.englishCountryName(it) } ?: return null
        if (query.contains(country, ignoreCase = true)) return null
        return "$query, $country"
    }

    private suspend fun fetch(query: String, question: String?, exact: Boolean = false): String {
        val args = mutableMapOf("query" to query)
        // Factual question: bounded evidence so the model answers it in the same turn (#1689).
        if (question != null) args["mode"] = "evidence"
        // exact: no search fallback, so a missing article is reported instead of a different one (#2437).
        if (exact) args["exact"] = "true"
        return runner.execute("query-wikipedia", args)
    }

    private fun resultFor(query: String, raw: String, question: String?): SkillResult {
        // Owner decision (11 Dec, #2437): every lookup is model input. Gemma writes the reply from the article.
        if (question == null) return SkillResult.Success(articleContext(query, raw))
        val evidence = parseWikipediaArticleEvidence(raw)?.takeIf {
            !isIdentifierLikeWikipediaQuery(query) || hasConfidentWikipediaIdentifierMatch(query, it.title)
        } ?: return SkillResult.Success(wikipediaNoEvidenceResult(query, question))
        return SkillResult.Success(formatWikipediaEvidence(question, evidence))
    }

    /**
     * Used when no single article can be chosen. Success (not DirectReply) so the model writes the reply;
     * the disambiguation listing itself is never shown to the user.
     */
    private fun disambiguationFallback(query: String, question: String?): SkillResult {
        val asked = question?.let { " The user's question was \"$it\"." }.orEmpty()
        return SkillResult.Success(
            "Wikipedia lists several topics named \"$query\" and does not single one out, so no article is quoted." +
                asked + " Do not repeat the Wikipedia listing. Ask the user which \"$query\" they mean, or answer " +
                "from your own knowledge and say which one you assumed.",
        )
    }

    companion object {
        /**
         * Internal argument carrying the user's original question. Supplied by [KernelAIToolSet]
         * from the current turn, not by the model.
         */
        const val QUESTION_ARGUMENT = "question"
    }
}
