package com.kernel.ai.core.skills.natives

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * pattern:money_arithmetic (#2759).
 *
 * A worded calculator sum over money amounts ("$4.50 plus $1.25", "4 dollars 50 times 2", "99 cents plus 1 dollar") is
 * rewritten to plain decimals for [ArithmeticExpressionEvaluator], and its reply is written as money. Only the money
 * amounts change; the operators and lead-ins are the ones the calculator route already accepts.
 *
 * Regex is Android ICU-safe (#1968): only constructs that both engines read the same way.
 */
internal object MoneyArithmetic {
    /** Pattern param that tells [NativeIntentHandler] to write the result as money. */
    const val OUTPUT_PARAM = "output"
    const val OUTPUT_MONEY = "money"

    // One money amount: "$4.50", "NZ$4.50", "4 dollars", "4 dollars 50", "4 dollars and 50 cents", "99 cents".
    private val moneyAmount =
        """(?:NZ)?\$\d+(?:\.\d{1,2})?|\d+\s+dollars?(?:(?:\s+and)?\s+\d{1,2}(?:\s+cents?)?)?|\d{1,2}\s+cents?"""
    private val operand = """(?:$moneyAmount|-?\d+(?:\.\d+)?)"""
    private val operator =
        """plus|minus|times|multiplied\s+by|divided\s+by|over|mod(?:ulo)?|to\s+the\s+power\s+of|raised\s+to"""

    /**
     * The whole input: an optional lead-in, then either "X percent of Y" or a chain of operands joined by operators.
     * It must hold a money word ("$", "dollar", "cent"), so a bare calculator phrase keeps its existing pattern.
     */
    val EXPRESSION_RE: Regex = Regex(
        """^(?=.*(?:\$|\bdollars?\b|\bcents?\b))""" +
            """(?:(?:what(?:'s|\s+is)|how\s+much\s+is|calculate|compute|evaluate)\s+)?""" +
            """($operand(?:\s*%|\s+percent)\s+of\s+$operand|$operand(?:\s+(?:$operator)\s+$operand)+)[.!?]*$""",
        RegexOption.IGNORE_CASE,
    )

    private val moneyTokenRe = Regex(moneyAmount, RegexOption.IGNORE_CASE)

    // Operands and operators of an expression, in order. Operands are tried first so "4 dollars 50" stays one token.
    private val partRe = Regex("""($operand)|($operator)""", RegexOption.IGNORE_CASE)
    private val operatorRe = Regex(operator, RegexOption.IGNORE_CASE)
    private val percentOfRe = Regex("""%|\bpercent\s+of\b""", RegexOption.IGNORE_CASE)

    /**
     * Whether a money input gets a money reply (#2759 review). Money in and money out only for a sum or difference, a
     * product or a quotient by a plain number, and "X percent of Y". A mod, a power, or a money divisor or money
     * multiplier gives a plain ratio or product, so it keeps the normal arithmetic reply ("$2 over $3" is 0.6667).
     */
    fun isMoneyResult(expression: String): Boolean {
        if (percentOfRe.containsMatchIn(expression)) return true
        var left: String? = null
        var pendingOperator: String? = null
        for (part in partRe.findAll(expression).map { it.value.lowercase() }) {
            if (operatorRe.matches(part)) {
                pendingOperator = part.replace(Regex("""\s+"""), " ")
                continue
            }
            val right = part
            val op = pendingOperator
            if (left != null && op != null && !keepsMoney(op, left, right)) return false
            left = right
            pendingOperator = null
        }
        return true
    }

    private fun keepsMoney(operator: String, left: String, right: String): Boolean = when {
        operator == "plus" || operator == "minus" -> true
        // A product keeps money on either side (money times number, number times money); money times money does not.
        operator == "times" || operator == "multiplied by" -> !(isMoneyToken(left) && isMoneyToken(right))
        // A quotient keeps money only when the divisor is a plain number.
        operator == "divided by" || operator == "over" -> !isMoneyToken(right)
        else -> false // mod, modulo, to the power of, raised to
    }

    private fun isMoneyToken(token: String): Boolean =
        token.contains("\$") || token.contains("dollar") || token.contains("cent")

    // Parts of one money amount. Groups 1-2: "$" form (dollars, decimal part). Groups 3-4: "N dollars" form. Group 5: cents only.
    private val moneyPartsRe = Regex(
        """(?:NZ)?\$(\d+)(?:\.(\d{1,2}))?|(\d+)\s+dollars?(?:(?:\s+and)?\s+(\d{1,2})(?:\s+cents?)?)?|(\d{1,2})\s+cents?""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Rewrites every money amount in [expression] to a plain decimal: "$4.50" to "4.50", "$4.5" to "4.5",
     * "4 dollars and 50 cents" to "4.5", "99 cents" to "0.99". Bare numbers and operators are left as typed.
     */
    fun normalizeOperands(expression: String): String = moneyTokenRe.replace(expression) { token ->
        decimalOf(token.value)
    }

    private fun decimalOf(token: String): String {
        val parts = moneyPartsRe.matchEntire(token) ?: return token
        val groups = parts.groupValues
        val amount = when {
            groups[1].isNotEmpty() -> BigDecimal(if (groups[2].isEmpty()) groups[1] else "${groups[1]}.${groups[2]}")
            groups[3].isNotEmpty() -> BigDecimal(groups[3]).add(centsOf(groups[4]))
            else -> centsOf(groups[5])
        }
        return amount.toPlainString()
    }

    private fun centsOf(digits: String): BigDecimal =
        if (digits.isEmpty()) BigDecimal.ZERO else BigDecimal(digits).movePointLeft(2)

    /**
     * The reply for a money result. Under one dollar it is cents ("51 cents"); otherwise dollars ("$1.50", "-$1.50").
     * A result that is not exact to the cent is rounded half-up and marked "approximately".
     */
    fun reply(value: BigDecimal, isApproximate: Boolean): String {
        val cents = value.setScale(2, RoundingMode.HALF_UP)
        val approximate = if (isApproximate || cents.compareTo(value) != 0) "approximately " else ""
        val amount = if (cents.abs() < BigDecimal.ONE) {
            "${cents.movePointRight(2).toBigInteger()} cents"
        } else {
            val sign = if (cents.signum() < 0) "-" else ""
            "$sign\$${cents.abs().toPlainString()}"
        }
        return "The result is $approximate$amount."
    }
}
