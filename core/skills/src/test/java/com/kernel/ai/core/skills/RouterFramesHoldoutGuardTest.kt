package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.router.RouterGolden
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File

/**
 * #2695: hold-out golden rows must stay blind (router-patterns-blind-holdout). Walks the repo root and scans every
 * `.kt` file under any module's `src/test`, `src/androidTest` or `src/sharedTest` whose path or file name contains
 * `Router` or `QuickIntent`, or whose source calls the router (mentions `QuickIntentRouter` or `route(`), failing if
 * any string literal equals, or —
 * for a hold-out phrase of at least [MIN_CONTAINMENT_WORDS] words — contains, the phrase of a hold-out row in
 * golden.jsonl. Comparison is normalised: lowercase, punctuation stripped, whitespace collapsed. The failure names
 * only row ids; no phrase is ever printed.
 */
@DisplayName("Router tests hold no hold-out golden phrase (#2695)")
class RouterFramesHoldoutGuardTest {

    /** Row ids that may legitimately quote a hold-out phrase, each with a one-line reason. Empty: every copy is rephrased. */
    private val allowlist: Map<String, String> = emptyMap()

    @Test
    fun `no router-calling test literal equals or contains a hold-out golden phrase`() {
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

    /**
     * Walks the repo root and collects every `.kt` file under a module's `src/test`, `src/androidTest` or
     * `src/sharedTest` whose path or file name contains `Router` or `QuickIntent`, or whose source calls the router.
     * Build and VCS directories are skipped. Resolving the root from a marker removes any dependency on the working
     * directory.
     */
    private fun routerTestSources(): List<File> {
        val root = repoRoot()
        val out = mutableListOf<File>()
        fun walk(dir: File) {
            for (child in dir.listFiles() ?: return) {
                if (child.isDirectory) {
                    if (child.name !in SKIP_DIRS) walk(child)
                } else if (child.name.endsWith(".kt")) {
                    val rel = child.relativeTo(root).invariantSeparatorsPath
                    val inTestSource = rel.contains("/src/test/") ||
                        rel.contains("/src/androidTest/") ||
                        rel.contains("/src/sharedTest/")
                    val named = rel.contains("Router") || rel.contains("QuickIntent")
                    if (inTestSource && (named || callsRouter(child))) out += child
                }
            }
        }
        walk(root)
        check(out.isNotEmpty()) { "no router-calling test sources found under $root" }
        return out
    }

    /** True when the file's source calls the router: mentions `QuickIntentRouter` or a `route(` call. */
    private fun callsRouter(file: File): Boolean {
        val text = file.readText()
        return text.contains("QuickIntentRouter") || text.contains("route(")
    }

    /** Nearest ancestor directory containing `settings.gradle.kts`; the repo root regardless of the working dir. */
    private fun repoRoot(): File {
        var dir = File("").absoluteFile
        while (!File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile ?: break
        }
        check(File(dir, "settings.gradle.kts").exists()) {
            "repo root not found (no settings.gradle.kts above ${File("").absoluteFile})"
        }
        return dir
    }

    private companion object {
        /** Directories never scanned for test sources. */
        val SKIP_DIRS = setOf("build", ".git", ".gradle", ".idea")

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
