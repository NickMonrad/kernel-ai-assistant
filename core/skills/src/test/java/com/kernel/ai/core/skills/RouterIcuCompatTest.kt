package com.kernel.ai.core.skills

import com.ibm.icu.text.UnicodeSet
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * #2706 item 5 and #1968: router regexes must be Android ICU-compatible. JVM-only syntax passes JVM unit tests and
 * crashes on device.
 *
 * ICU4J (79.1) ships no regex engine, so a full ICU compile is not possible here. This test does what ICU4J can do:
 * 1. collects every `Regex("...")` string literal in [RouterFrames], [RouterLeads] and [QuickIntentRouter] from the
 *    source (inline ones too, which reflection misses), and every Regex-typed field of those classes by reflection
 *    (which covers patterns built from constants);
 * 2. compiles each pattern with the JVM engine, so a malformed one fails here;
 * 3. checks each `\p{Name}` / `\pL` property with ICU4J's [UnicodeSet]: a Java-only property name such as
 *    `javaLowerCase` is rejected by ICU and fails the test.
 * Calls whose pattern is composed inline are printed, not checked. A full ICU compile needs an on-device check.
 */
class RouterIcuCompatTest {

    private val sourceDir = File("src/main/java/com/kernel/ai/core/skills")
    private val files = listOf("RouterFrames.kt", "RouterLeads.kt", "QuickIntentRouter.kt")

    private val regexCall = Regex("""Regex\(\s*""")
    /** A string template (`$NAME` or `${...}`): the literal is only part of the pattern, so the call is composed. */
    private val TEMPLATE_RE = Regex("""\$[A-Za-z_{]""")
    private val propertyRe = Regex("""\\[pP](?:\{([A-Za-z_=]+)\}|([A-Za-z]))""")

    /**
     * The pattern of the `Regex(` argument starting at [start]: string literals (raw or normal) joined by `+`, then a
     * `,` or `)`. Null when the argument holds anything else (a name, a call, a template): such a call is composed.
     */
    private fun patternAt(text: String, start: Int): String? {
        val out = StringBuilder()
        var i = start
        while (true) {
            while (i < text.length && text[i].isWhitespace()) i++
            when {
                text.startsWith("\"\"\"", i) -> {
                    val close = text.indexOf("\"\"\"", i + 3)
                    if (close < 0) return null
                    if (TEMPLATE_RE.containsMatchIn(text.substring(i + 3, close))) return null
                    out.append(text, i + 3, close)
                    i = close + 3
                }
                i < text.length && text[i] == '"' -> {
                    val (decoded, next) = normalLiteral(text, i + 1) ?: return null
                    out.append(decoded)
                    i = next
                }
                else -> return null
            }
            while (i < text.length && text[i].isWhitespace()) i++
            if (i >= text.length) return null
            when (text[i]) {
                '+' -> i++
                ',', ')' -> return out.toString()
                else -> return null
            }
        }
    }

    /** A normal (non-raw) literal body from [start]: its decoded text and the index after the closing quote. */
    private fun normalLiteral(text: String, start: Int): Pair<String, Int>? {
        val sb = StringBuilder()
        var i = start
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> return sb.toString() to i + 1
                c == '\n' -> return null
                c == '$' && i + 1 < text.length && (text[i + 1].isLetter() || text[i + 1] == '_' || text[i + 1] == '{') -> return null
                c == '\\' && i + 1 < text.length -> {
                    sb.append(
                        when (text[i + 1]) {
                            'n' -> '\n'
                            't' -> '\t'
                            '"' -> '"'
                            '\\' -> '\\'
                            '$' -> '$'
                            else -> return null
                        },
                    )
                    i += 2
                    continue
                }
                else -> sb.append(c)
            }
            i++
        }
        return null
    }

    private data class Found(val where: String, val pattern: String?)

    private fun fromSource(): List<Found> = files.flatMap { name ->
        val text = File(sourceDir, name).readText()
        regexCall.findAll(text).map { m ->
            val line = text.substring(0, m.range.first).count { it == '\n' } + 1
            Found("$name:$line", patternAt(text, m.range.last + 1))
        }.toList()
    }

    /** Regex-typed fields of [cls]: instance fields on [owner] when given, statics always, and nested classes' statics. */
    private fun regexFields(owner: Any?, cls: Class<*>): List<String> {
        val own = cls.declaredFields
            .filter { Regex::class.java.isAssignableFrom(it.type) }
            .filter { owner != null || Modifier.isStatic(it.modifiers) }
            .mapNotNull { f ->
                f.isAccessible = true
                (f.get(if (Modifier.isStatic(f.modifiers)) null else owner) as? Regex)?.pattern
            }
        return own + cls.declaredClasses.flatMap { regexFields(null, it) }
    }

    private fun fromReflection(): List<String> =
        regexFields(RouterFrames, RouterFrames::class.java) +
            regexFields(RouterLeads, RouterLeads::class.java) +
            regexFields(QuickIntentRouter(), QuickIntentRouter::class.java)

    @Test
    fun `every router regex compiles on the JVM and uses ICU-known properties`() {
        assertTrue(sourceDir.isDirectory, "run from core/skills: ${sourceDir.absolutePath}")
        val source = fromSource()
        assertTrue(source.size > 100, "expected the router's regex calls, found ${source.size}: the scanner is broken")
        val composed = source.filter { it.pattern == null }.map { it.where }
        println("RouterIcuCompatTest: ${composed.size} Regex( calls compose their pattern, not checked here: $composed")

        val reflected = fromReflection()
        assertTrue(reflected.size > 20, "expected the reflected router fields, found ${reflected.size}")
        val patterns = source.mapNotNull { f -> f.pattern?.let { it to f.where } } +
            reflected.map { it to "reflected field" }
        println("RouterIcuCompatTest: checking ${patterns.size} patterns (${reflected.size} reflected)")

        val problems = mutableListOf<String>()
        for ((p, where) in patterns) {
            try {
                Regex(p)
            } catch (e: Exception) {
                problems += "$where does not compile on the JVM: ${e.message}"
                continue
            }
            for (m in propertyRe.findAll(p)) {
                val name = m.groupValues[1].ifEmpty { m.groupValues[2] }
                val known = try {
                    UnicodeSet("[\\p{$name}]")
                    true
                } catch (e: Exception) {
                    false
                }
                if (!known) problems += "$where property \\p{$name} is not known to ICU"
            }
        }
        assertTrue(problems.isEmpty(), "ICU/Android incompatibilities (#1968):\n" + problems.joinToString("\n"))
    }
}
