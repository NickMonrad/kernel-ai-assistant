package com.kernel.ai.core.inference

import kotlin.random.Random

/**
 * Stand-in for the native token count in replay tests. Rules checked against the Gemma 3 SentencePiece model on eight
 * samples (chat prose, markdown, digits, JSON, code, hex, docs, instructions): this count is 0.94 to 1.19 times the real one.
 * A word and its leading space is one token per 8 letters. Digits, punctuation, line breaks and spaces before a digit
 * are one token each. Independent of the weights in ReplayTokenCost.kt.
 */
internal object GemmaLikeTokenizer {
    private val piece = Regex(" ?[A-Za-z]+|[^A-Za-z]")

    fun count(text: String): Int = piece.findAll(text).sumOf { match ->
        val letters = match.value.count { it.isLetter() }
        if (letters > 0) 1 + (letters - 1) / 8 else 1
    }
}

/** Made-up chat text of three kinds. */
internal class ReplayTestText(private val random: Random) {
    private val words = ("the a to and of in is it you that for on with as are be this have from or by one had not but what all " +
        "were when we there can your said which each about how time if will way many then them would like these her long make " +
        "thing see him two has look more day could go come did number sound no most people over know water than call first who " +
        "weather weekend decent sleeping recipe garden kitchen afternoon together because probably something different").split(' ')

    fun prose(chars: Int): String = fill(chars) {
        val word = words[random.nextInt(words.size)]
        if (random.nextInt(12) == 0) "$word. " else "$word "
    }

    fun digits(chars: Int): String = fill(chars) { List(5) { random.nextInt(10) }.joinToString("") + " " }

    fun json(chars: Int): String = fill(chars) { "{\"${words[random.nextInt(words.size)]}\": ${random.nextInt(100)}}, " }

    private fun fill(chars: Int, next: () -> String): String = buildString { while (length < chars) append(next()) }.take(chars)
}
