package com.kernel.ai.core.skills

import com.kernel.ai.core.skills.router.RouterGolden
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File

/**
 * #2695: hold-out golden rows must stay blind (router-patterns-blind-holdout). Fails if any string literal in
 * RouterFramesTest.kt equals the phrase of a hold-out row in golden.jsonl. The failure names only row ids;
 * no phrase is ever printed.
 */
@DisplayName("RouterFramesTest holds no hold-out golden phrase (#2695)")
class RouterFramesHoldoutGuardTest {

    @Test
    fun `no RouterFramesTest literal equals a hold-out golden phrase`() {
        val text = javaClass.classLoader?.getResourceAsStream(RouterGolden.RESOURCE)
            ?.bufferedReader()?.use { it.readText() }
            ?: error("missing test resource ${RouterGolden.RESOURCE}")
        val holdout = RouterGolden.parse(text).filter { "holdout" in it.tags }
        check(holdout.isNotEmpty()) { "golden table has no hold-out rows" }

        val source = File("src/test/java/com/kernel/ai/core/skills/RouterFramesTest.kt").readText()
        val literals = STRING_LITERAL.findAll(source).map { unescape(it.groupValues[1]) }.toSet()

        val leaked = holdout.filter { it.phrase in literals }.map { it.id }.sorted()
        assertTrue(leaked.isEmpty(), "RouterFramesTest literals match hold-out rows: $leaked")
    }

    private companion object {
        val STRING_LITERAL = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"")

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