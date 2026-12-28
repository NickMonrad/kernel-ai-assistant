package com.kernel.ai.core.memory.usecase

import java.math.BigDecimal

/**
 * The numbers in a text, by value, to check a summary against what the user wrote (#3299): "4,827" is "4827", "two" is "2",
 * "twenty-five" is "25", "3rd" and "third" are "3". A text it cannot read as one value ("7:30", "nineteen eighty") stands
 * for itself, so another spelling of it does not match and the sentence is dropped.
 */
internal object SummaryNumbers {
    private const val SCALE = "hundred|thousand|million|billion"

    /** "first" and "second" are left out: they are mostly no numbers ("at first", "a second-hand car"). */
    private val WORDS: Map<String, BigDecimal> = buildMap {
        listOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
            "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
        ).forEachIndexed { n, word -> put(word, n.toBigDecimal()) }
        listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
            .forEachIndexed { n, word -> put(word, (20 + n * 10).toBigDecimal()) }
        listOf("third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth")
            .forEachIndexed { n, word -> put(word, (3 + n).toBigDecimal()) }
        put("dozen", 12.toBigDecimal())
        SCALE.split('|').zip(listOf(2, 3, 6, 9)).forEach { (word, zeros) -> put(word, BigDecimal.TEN.pow(zeros)) }
    }
    private val HUNDRED = 100.toBigDecimal()
    private val THOUSAND = 1000.toBigDecimal()

    private val WORD = "(?:${WORDS.keys.joinToString("|")})\\b"
    private const val DIGITS = "[0-9]+(?:,[0-9]{3}(?![0-9]))*(?:[.:/][0-9]+)*"
    private val NUMBER = Regex("(?:$DIGITS|\\b$WORD)(?:(?:[\\s-]+|(?<=$SCALE)\\s+and\\s+)$WORD)*")
    private val PART = Regex("$DIGITS|[a-z]+")
    private val DECIMAL = Regex("[0-9]+\\.[0-9]+")

    fun inText(text: String): Set<String> = NUMBER.findAll(text.lowercase()).map { keyOf(it.value) }.toSet()

    private fun keyOf(number: String): String {
        val parts = PART.findAll(number).map { it.value.replace(",", "") }.filter { it != "and" }.toList()
        // Digits alone keep a leading zero: "021" is not "21".
        parts.singleOrNull()?.takeIf { it[0].isDigit() && !DECIMAL.matches(it) }?.let { return it }
        return valueOf(parts)?.let { if (it.signum() == 0) "0" else it.stripTrailingZeros().toPlainString() } ?: parts.joinToString(" ")
    }

    /** Null when the parts are no single number, as in "nineteen eighty". */
    private fun valueOf(parts: List<String>): BigDecimal? {
        var total = BigDecimal.ZERO
        var current: BigDecimal? = null
        for (part in parts) {
            val value = WORDS[part] ?: part.toBigDecimalOrNull() ?: return null
            val before = current
            when {
                value == HUNDRED -> current = (before ?: BigDecimal.ONE) * value
                value >= THOUSAND && part in WORDS -> {
                    total += (before ?: BigDecimal.ONE) * value
                    current = null
                }
                before == null -> current = value
                // "two hundred" + "five", "twenty" + "five"
                (before >= HUNDRED && before % HUNDRED == BigDecimal.ZERO && value < HUNDRED) ||
                    (before % HUNDRED >= 20.toBigDecimal() && before % BigDecimal.TEN == BigDecimal.ZERO && value.signum() > 0 && value < BigDecimal.TEN) ->
                    current = before + value
                else -> return null
            }
        }
        return total + (current ?: BigDecimal.ZERO)
    }
}
