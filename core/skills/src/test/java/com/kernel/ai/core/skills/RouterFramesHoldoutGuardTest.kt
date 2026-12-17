package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.router.RouterGolden
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File

/**
 * #2695: hold-out golden rows must stay blind (router-patterns-blind-holdout). Scans every
 * `core/skills/src/test/**/*Router*Test.kt` file and fails if any string literal equals, or — for a hold-out phrase
 * of at least [MIN_CONTAINMENT_WORDS] words — contains, the phrase of a hold-out row in golden.jsonl. Comparison is
 * normalised: lowercase, punctuation stripped, whitespace collapsed. The failure names only row ids; no phrase is
 * ever printed.
 */
@DisplayName("Router tests hold no hold-out golden phrase (#2695)")
class RouterFramesHoldoutGuardTest {

    /** Row ids that may legitimately quote a hold-out phrase, each with a one-line reason. Empty: every copy is rephrased. */
    private val allowlist: Map<String, String> = emptyMap()

    @Test
    fun `no Router test literal equals or contains a hold-out golden phrase`() {
        val text = javaClass.classLoader?.getResourceAsStream(RouterGolden.RESOURCE)
            ?.bufferedReader()?.use { it.readText() }
            ?: error("missing test resource ${RouterGolden.RESOURCE}")
        val holdout = RouterGolden.parse(text).filter { "holdout" in it.tags }
        check(holdout.isNotEmpty()) { "golden table has no hold-out rows" }

        val sources = routerTestSources()
        var literalCount = 0
        val leaked = mutableSetOf<String>()
        for (source in sources) {
            val literals = STRING_LITERAL.findAll(source.readText())
                .map { normalise(unescape(it.groupValues[1])) }
                .toList()
            literalCount += literals.size
            for (row in holdout) {
                if (row.id in allowlist) continue
                val phrase = normalise(row.phrase)
                val contains = phrase.wordCount() >= MIN_CONTAINMENT_WORDS && literals.any { it.contains(phrase) }
                if (literals.contains(phrase) || contains) leaked += row.id
            }
        }

        // The scan must have seen a real body of literals; a misresolved path would otherwise pass vacuously.
        check(literalCount > 100) { "parsed only $literalCount literals from ${sources.size} files; test source path is wrong" }
        assertTrue(leaked.isEmpty(), "Router test literals match hold-out rows: ${leaked.sorted()}")
    }

    /** Every `*Router*Test.kt` under the test source root, resolved from the module dir or the repo root. */
    private fun routerTestSources(): List<File> {
        val root = listOf("src/test/java", "core/skills/src/test/java")
            .map(::File)
            .firstOrNull { it.isDirectory }
            ?: error("test source root not found; run from the module dir or the repo root")
        return root.walkTopDown()
            .filter { it.isFile && it.name.endsWith("Test.kt") && it.name.contains("Router") }
            .toList()
    }

    private companion object {
        /**
         * A hold-out phrase this short is a generic fragment that occurs inside unrelated test sentences; only
         * phrases of at least this many words count for the containment check. Exact equality is always a leak
         * regardless of length.
         */
        const val MIN_CONTAINMENT_WORDS = 4

        val STRING_LITERAL = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"")

        fun normalise(s: String): String = s.lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        fun String.wordCount(): Int = if (isEmpty()) 0 else split(' ').size

        /** Kotlin escape sequences resolved, so a literal compares equal to the golden phrase it was written from. */
        fun unescape(raw: String): String {
            val sb = StringBuilder(raw.length)
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c == '\\' && i + 1 < raw.length) {
                    when (val n = raw[i + 1]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        'b' -> sb.append('\b')
                        else -> sb.append(n) // covers \" \\ \$ \' and any other escaped character
                    }
                    i += 2
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }
    }
}