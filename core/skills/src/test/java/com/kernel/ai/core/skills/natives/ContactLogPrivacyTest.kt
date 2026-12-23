package com.kernel.ai.core.skills.natives

import java.io.File
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * #3000 review L1: a log line about a contact, alias or email may interpolate only a count, a size, a state or an
 * exception class. It may never interpolate a name, number, address or exception message. Source scan, so a new
 * line that breaks the rule fails here rather than in a phone check.
 */
class ContactLogPrivacyTest {

    private val source = File("src/main/java/com/kernel/ai/core/skills/natives/NativeIntentHandler.kt").readText()

    private val contactWords = Regex("contact|alias|email", RegexOption.IGNORE_CASE)
    private val logCall = Regex("""Log\.[dviwe]\((?:[^()]|\((?:[^()]|\([^()]*\))*\))*\)""")
    private val interpolation = Regex("""\$\{([^}]*)\}|\$([A-Za-z_][A-Za-z0-9_]*)""")
    private val allowedExpressions = listOf("size", "length", "Count", "count", "Len", "simpleName")

    @Test
    fun `contact alias and email log lines interpolate only counts, sizes or exception classes`() {
        val offenders = logCall.findAll(source).map { it.value }.filter { call ->
            contactWords.containsMatchIn(call) && interpolation.findAll(call).any { match ->
                val expression = match.groupValues[1] + match.groupValues[2]
                allowedExpressions.none { expression.contains(it) }
            }
        }.toList()
        assertTrue(offenders.isEmpty(), "log lines that may carry personal details:\n" + offenders.joinToString("\n"))
    }

    /**
     * Search text and classifier input are the user's own words, often a personal fact. A log line may give their
     * length, never the words: no `$query` or `${query.take(..)}` in SearchMemorySkill, and no `$input` in the classifier.
     */
    @Test
    fun `search and classifier log lines give lengths, not the words`() {
        val offenders = listOf(
            "src/main/java/com/kernel/ai/core/skills/natives/SearchMemorySkill.kt" to Regex("""\$\{?query\b(?!\.length)"""),
            "src/main/java/com/kernel/ai/core/skills/MiniLMIntentClassifier.kt" to Regex("""\$\{?input\b(?!\.length)"""),
        ).flatMap { (path, words) ->
            logCall.findAll(File(path).readText()).map { it.value }.filter { words.containsMatchIn(it) }.toList()
        }
        assertTrue(offenders.isEmpty(), "log lines that carry search text or classifier input:\n" + offenders.joinToString("\n"))

        // Log.w(TAG, msg, e) prints the exception message, which can echo the input. Log the class name instead (#3093).
        val withThrowable = logCall.findAll(File("src/main/java/com/kernel/ai/core/skills/natives/SearchMemorySkill.kt").readText())
            .map { it.value }.filter { Regex(",\\s*e\\)$").containsMatchIn(it) }.toList()
        assertTrue(withThrowable.isEmpty(), "search log lines that pass the exception:\n" + withThrowable.joinToString("\n"))
    }

    @Test
    fun `the scan finds the contact log lines it is meant to check`() {
        val contactLines = logCall.findAll(source).count { contactWords.containsMatchIn(it.value) }
        assertTrue(contactLines >= 10, "expected at least 10 contact log lines, found $contactLines")
    }
}
