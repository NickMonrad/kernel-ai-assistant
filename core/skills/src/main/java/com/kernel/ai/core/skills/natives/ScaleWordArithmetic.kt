package com.kernel.ai.core.skills.natives

import java.math.BigDecimal

/**
 * pattern:number_scale_word (#2781).
 *
 * A calculator sum whose operands use a scale word ("10 million divided by 3", "2.5 billion times 4", "1.2 million minus
 * 200 thousand", "half a million plus 1", "a million plus 1") is rewritten to plain decimals for
 * [ArithmeticExpressionEvaluator]. Each scaled operand becomes its exact value. The operators and lead-ins are the ones
 * the calculator route already accepts, and the result is spoken by the existing large-figure path.
 *
 * The whole input must hold a scale word, so a bare calculator phrase keeps its existing pattern. Regex is Android
 * ICU-safe (#1968): only constructs that both engines read the same way, and one bounded lookbehind.
 */
internal object ScaleWordArithmetic {
    private const val SCALE = "thousand|million|billion"

    // One scaled operand: "10 million", "2.5 billion", "half a million", "a million", "one thousand".
    private const val SCALED_OPERAND = """(?:\d+(?:\.\d+)?|half\s+a|a|one)\s+(?:$SCALE)\b"""
    private const val OPERAND = """(?:$SCALED_OPERAND|-?\d+(?:\.\d+)?)"""
    private const val OPERATOR =
        """plus|minus|times|multiplied\s+by|divided\s+by|over|mod(?:ulo)?|to\s+the\s+power\s+of|raised\s+to"""

    /**
     * The whole input: an optional lead-in, then either "X percent of Y" or a chain of operands joined by operators.
     * It must hold a scale word. Group 1 is the expression without its lead-in.
     */
    val EXPRESSION_RE: Regex = Regex(
        """^(?=.*\b(?:$SCALE)\b)""" +
            """(?:(?:what(?:'s|\s+is)|how\s+much\s+is|calculate|compute|evaluate)\s+)?""" +
            """($OPERAND(?:\s*%|\s+percent)\s+of\s+$OPERAND|$OPERAND(?:\s+(?:$OPERATOR)\s+$OPERAND)+)[.!?]*$""",
        RegexOption.IGNORE_CASE,
    )

    // A scaled operand. The lookbehind keeps "2 million" inside "1.2 million" from matching on its own.
    private val scaledOperandRe = Regex(
        """(?<![\w.])(\d+(?:\.\d+)?|half\s+a|a|one)\s+($SCALE)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Rewrites every scaled operand in [expression] to its exact plain value: "10 million" to "10000000", "2.5 billion"
     * to "2500000000", "half a million" to "500000", "a million" to "1000000". Bare numbers and operators are left as typed.
     */
    fun normalizeOperands(expression: String): String = scaledOperandRe.replace(expression) { token ->
        val number = when (val word = token.groupValues[1].lowercase().replace(Regex("""\s+"""), " ")) {
            "half a" -> BigDecimal("0.5")
            "a", "one" -> BigDecimal.ONE
            else -> BigDecimal(word)
        }
        val factor = when (token.groupValues[2].lowercase()) {
            "thousand" -> BigDecimal("1000")
            "million" -> BigDecimal("1000000")
            else -> BigDecimal("1000000000")
        }
        number.multiply(factor).stripTrailingZeros().toPlainString()
    }
}
