package com.kernel.ai.core.voice

/**
 * #3198: the numbers in the fixed help reply are read digit by digit, in every voice. Part of [SpeechCardText.speakable], because only
 * Kokoro and Inflect use [EnglishSpeechTextNormaliser]: Piper read "111" as "one hundred and eleven", and "1737" was a year or a quantity.
 */
internal object HelpNumberSpeech {
    /** "call 1737", "call or text 1737". Elsewhere 1737 is a year or an amount. */
    private val shortNumber = Regex("""\b(call|ring|dial|phone|text)\s+(1737|111|000|911|112|999)(?![\p{L}\p{N}]|[.,:/-]\p{N}|\s+\p{N})""", RegexOption.IGNORE_CASE)

    /** Lifeline in Australia, by phone and by text message. */
    private val lifeline = Regex("""(?<![\p{L}\p{N}.,:/-])(?:(0477)\s)?13\s11\s14(?![\p{L}\p{N}]|[.,:/-]\p{N}|\s+\p{N})""")
    private val website = Regex("""\bfindahelpline\.com\b""", RegexOption.IGNORE_CASE)
    private val digits = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")

    fun spell(text: String): String {
        var value = shortNumber.replace(text) { "${it.groupValues[1]} ${read(it.groupValues[2])}" }
        value = lifeline.replace(value) { (if (it.groupValues[1].isEmpty()) "" else "${read("0477")}, ") + "one three, one one, one four" }
        return website.replace(value, "find a helpline dot com")
    }

    private fun read(number: String): String = number.map { digits[it - '0'] }.joinToString(" ")
}
