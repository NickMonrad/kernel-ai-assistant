package com.kernel.ai.core.skills

import com.ibm.icu.text.UnicodeSet
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.reflect.Modifier
import java.util.regex.Pattern

/**
 * #2706 item 5 and #1968: router regexes must be safe on Android. JVM-only syntax passes JVM unit tests and crashes on
 * device.
 *
 * This is NOT a full ICU regex compile: ICU4J (79.1) ships no regex engine. It checks what can be checked on the JVM:
 * 1. every `Regex("...")` literal in [RouterFrames], [RouterLeads], [QuickIntentRouter] and [PlainAllCancel] (source), and every
 *    Regex-typed field of those classes (reflection), compiles with the JVM engine;
 * 2. no pattern has a `(?U` inline flag, nor an inline group whose flags include U (Unicode character class);
 * 3. no reflected Regex has UNICODE_CHARACTER_CLASS or CANON_EQ set (the flags behind the #1968 crash class);
 * 4. each `\p{Name}` / `\pL` is known to ICU4J's UnicodeSet or to the JVM engine. A name neither knows is a typo.
 * Calls whose pattern is composed inline (variables, `$` templates) are printed, not checked. An on-device compile of
 * the real patterns is a follow-up.
 */
class RouterRegexAndroidSafetyTest {

    private val sourceDir = File("src/main/java/com/kernel/ai/core/skills")
    private val files = listOf(
        "RouterFrames.kt", "RouterLeads.kt", "QuickIntentRouter.kt", "RouterClauses.kt", "RequestedDay.kt", "PlainAllCancel.kt",
        "StatementBesideClock.kt", "CallItName.kt", "EmergencyCall.kt", "ClockQuestion.kt", "AskedForClock.kt",
    )

    // Group 1 is the opening quote(s), or empty when the argument is not a string literal.
    private val regexCall = Regex("""Regex\(\s*""")

    /** A `$NAME` or `${...}` template: the literal is only part of the pattern, so the call is composed. */
    private val templateRe = Regex("""\$[A-Za-z_{]""")
    private val propertyRe = Regex("""\\[pP](?:\{([A-Za-z_=]+)\}|([A-Za-z]))""")

    /** Inline flag groups that include U, such as `(?U)`, `(?iU)` or `(?U:`. */
    private val unicodeFlagRe = Regex("""\(\?[A-Za-z-]*U[A-Za-z-]*[):]""")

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
                    val body = text.substring(i + 3, close)
                    if (templateRe.containsMatchIn(body)) return null
                    out.append(body)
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

    private data class Checked(val where: String, val pattern: String, val flags: Int?)

    private fun fromSource(): List<Checked> = files.flatMap { name ->
        val text = File(sourceDir, name).readText()
        regexCall.findAll(text).mapNotNull { m ->
            val line = text.substring(0, m.range.first).count { it == '\n' } + 1
            patternAt(text, m.range.last + 1)?.let { Checked("$name:$line", it, null) }
        }.toList()
    }

    /** Regex-typed fields of [cls]: instance fields on [owner] when given, statics always, and nested classes' statics. */
    private fun regexFields(owner: Any?, cls: Class<*>): List<Checked> {
        val own = cls.declaredFields
            .filter { Regex::class.java.isAssignableFrom(it.type) }
            .filter { owner != null || Modifier.isStatic(it.modifiers) }
            .mapNotNull { f ->
                f.isAccessible = true
                val regex = f.get(if (Modifier.isStatic(f.modifiers)) null else owner) as? Regex ?: return@mapNotNull null
                Checked("${cls.simpleName}.${f.name}", regex.pattern, regex.toPattern().flags())
            }
        return own + cls.declaredClasses.flatMap { regexFields(null, it) }
    }

    private fun fromReflection(): List<Checked> =
        regexFields(RouterFrames, RouterFrames::class.java) +
            regexFields(RouterLeads, RouterLeads::class.java) +
            regexFields(QuickIntentRouter(), QuickIntentRouter::class.java) +
            regexFields(PlainAllCancel, PlainAllCancel::class.java)

    /** The problems with one pattern: a compile failure, a U flag, or a property neither engine knows. */
    private fun problems(where: String, pattern: String, flags: Int?): List<String> {
        val out = mutableListOf<String>()
        try {
            Pattern.compile(pattern)
        } catch (e: Exception) {
            return listOf("$where does not compile on the JVM: ${e.message}")
        }
        if (unicodeFlagRe.containsMatchIn(pattern)) out += "$where has an inline U flag (#1968): $pattern"
        if (flags != null && flags and (Pattern.UNICODE_CHARACTER_CLASS or Pattern.CANON_EQ) != 0) {
            out += "$where has UNICODE_CHARACTER_CLASS or CANON_EQ set (#1968)"
        }
        for (m in propertyRe.findAll(pattern)) {
            val name = m.groupValues[1].ifEmpty { m.groupValues[2] }
            val icuKnows = try {
                UnicodeSet("[\\p{$name}]")
                true
            } catch (e: Exception) {
                false
            }
            val jvmKnows = try {
                Pattern.compile("\\p{$name}")
                true
            } catch (e: Exception) {
                false
            }
            if (!icuKnows && !jvmKnows) out += "$where property \\p{$name} is unknown to both ICU4J and the JVM"
        }
        return out
    }

    @Test
    fun `router regexes compile on the JVM and avoid the Unicode-class flags behind #1968`() {
        assertTrue(sourceDir.isDirectory, "run from core/skills: ${sourceDir.absolutePath}")
        val source = fromSource()
        assertTrue(source.size > 100, "expected the router's regex calls, found ${source.size}: the scanner is broken")
        val composed = regexCall.findAll(files.joinToString("\n") { File(sourceDir, it).readText() }).count() - source.size
        println("RouterRegexAndroidSafetyTest: $composed Regex( calls compose their pattern, not checked")

        val reflected = fromReflection() + PersonNotDevice.PATTERNS.mapIndexed { i, it -> Checked("PersonNotDevice:$i", it.pattern, it.toPattern().flags()) }
        assertTrue(reflected.size > 20, "expected the reflected router fields, found ${reflected.size}")
        val all = source + reflected
        println("RouterRegexAndroidSafetyTest: checking ${all.size} patterns (${reflected.size} reflected)")

        val found = all.flatMap { problems(it.where, it.pattern, it.flags) }
        assertTrue(found.isEmpty(), "Android safety problems:\n" + found.joinToString("\n"))
    }

    @Test
    fun `seeded U-flag and Unicode-class patterns are caught`() {
        assertTrue(problems("seed", "(?U)\\w+", null).any { "inline U flag" in it }, "(?U) must fail")
        assertTrue(problems("seed", "(?iU:abc)", null).any { "inline U flag" in it }, "(?iU:) must fail")
        assertTrue(problems("seed", "abc", Pattern.UNICODE_CHARACTER_CLASS).isNotEmpty(), "flag must fail")
        assertTrue(problems("seed", "abc", Pattern.CANON_EQ).isNotEmpty(), "CANON_EQ must fail")
        assertTrue(problems("seed", "\\p{javaLowerCase}+", null).isEmpty(), "JVM-only property is accepted by both checks")
        assertTrue(problems("seed", "\\p{NotAProperty}", null).isNotEmpty(), "unknown property must fail")
    }
}
