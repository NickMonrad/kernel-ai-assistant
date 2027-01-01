package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** #3198: the numbers of the fixed help reply, digit by digit in every voice. */
class HelpNumberSpeechTest {
    private val voices: Map<String, (String) -> String> = mapOf(
        "Android" to SpeechCardText::speakable,
        "Piper" to { SherpaSpeechText.prepareUnchecked(it, chunkEnd = true) },
        "Kokoro" to { EnglishSpeechTextNormaliser.normalize(SpeechCardText.speakable(it), false) },
        "Inflect" to { InflectMicroTextFrontend.normalize(SpeechCardText.speakable(it), false) },
    )

    @Test
    fun `every voice reads the help numbers digit by digit`() {
        val said = mapOf(
            "You can call or text 1737 for free, any time." to "call or text one seven three seven for free",
            "If you're in danger right now, call 111." to "call one one one.",
            "If you're in danger right now, call 000." to "call zero zero zero.",
            "You can call Lifeline on 13 11 14, any time and free from a mobile, or text 0477 13 11 14, and" to
                "on one three, one one, one four, any time and free from a mobile, or text zero four seven seven, one three, one one, one four, and",
            "a free helpline near you at findahelpline.com." to "at find a helpline dot com.",
        )
        for ((voice, read) in voices) for ((text, words) in said) assertTrue(words in read(text), "$voice: ${read(text)}")
    }

    @Test
    fun `years, amounts and longer numbers keep their reading`() {
        for (text in listOf("In 1737 it rained.", "It cost $1737.", "1737 people", "Call 1737 555.", "111 people", "text 11 people", "13 11 14 15")) {
            assertEquals(text, HelpNumberSpeech.spell(text))
        }
        assertFalse("one seven three seven" in voices.getValue("Kokoro")("It was founded in 1737."))
    }
}
