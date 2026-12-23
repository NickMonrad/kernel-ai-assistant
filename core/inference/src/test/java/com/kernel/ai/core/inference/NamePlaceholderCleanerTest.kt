package com.kernel.ai.core.inference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NamePlaceholderCleanerTest {

    /** Prose placeholders: removed, with the comma or space that joined them to the sentence. */
    private val removed: List<Pair<String, String>> = listOf(
        "That sounds like a proper way to clear your head, [User's Name]." to "That sounds like a proper way to clear your head.",
        "[User's Name], how are you?" to "How are you?",
        "Kia ora, [User's Name], how's it going?" to "Kia ora, how's it going?",
        "Hi [User's Name]!" to "Hi!",
        "Good on you, [Name]." to "Good on you.",
        "Hello [User]." to "Hello.",
        "Hello [Your Name]." to "Hello.",
        "Hello [user\u2019s name], nice to see you." to "Hello, nice to see you.",
        "Good morning, [USER NAME]." to "Good morning.",
        "Thanks, [Name]" to "Thanks",
        "Nice one [User's Name]\nHow are you" to "Nice one\nHow are you",
        "First line.\n[User's Name], second line." to "First line.\nSecond line.",
        "Ka pai, [User's Name]. Nice work." to "Ka pai. Nice work.",
        "Well done, [User's Name]!" to "Well done!",
        "[User's Name]. Nice to meet you." to "Nice to meet you.",
        "That is great, [User\u2019s Name], and thanks." to "That is great, and thanks.",
        "Sounds good, [name]." to "Sounds good.",
        "Morning [User's Name], the sun is up." to "Morning, the sun is up.",
        "Kia ora [User's Name]" to "Kia ora",
        "[Name], welcome back." to "Welcome back.",
        "Cheers, [User's Name]" to "Cheers",
        "[Your name]" to "",
    )

    /** Field placeholders and text the user asked for: unchanged. */
    private val kept: List<String> = listOf(
        "Kind regards,\n[Your name]",
        "Dear [Name],\n\nThank you for your letter.",
        "Sincerely, [Your name]",
        "Yours sincerely,\n[Your name]\n[Date]",
        "Dear [Your name],\n[Address]",
        "Yours faithfully,\n[Your name]",
        "[Date]\n[Your name]",
        "Best regards,\n\n[Your name]\n",
        "Sincerely,\n[User's Name]",
        "Regards,\n[Name]",
        "Dear [Name],",
        "Dear [Your Name],",
        "Date: [Date]",
        "Use [Date] and [Address] in the template.",
        "See [link](https://example.com)",
        "Hi [Name",
        "Plain reply with no brackets at all.",
        "Dear [Name]\n\nI am writing about [Date].",
        "Best,\n[User's Name]",
        "Kind regards,\n[USER NAME]",
    )

    @Test
    fun `prose name placeholders are removed with their comma or space`() {
        removed.forEach { (input, expected) ->
            assertEquals(expected, NamePlaceholderCleaner.strip(input), "input: $input")
        }
    }

    @Test
    fun `field placeholders and other template text stay as written`() {
        kept.forEach { input ->
            assertEquals(input, NamePlaceholderCleaner.strip(input), "input: $input")
        }
    }

    @Test
    fun `streamed pieces give the same text as the whole reply at every split point`() {
        (removed.map { it.first } + kept).forEach { input ->
            val expected = NamePlaceholderCleaner.strip(input)
            for (split in 0..input.length) {
                val filter = NamePlaceholderStreamFilter()
                val streamed = filter.push(input.substring(0, split)) +
                    filter.push(input.substring(split)) +
                    filter.flush()
                assertEquals(expected, streamed, "input: $input split at $split")
            }
        }
    }

    @Test
    fun `streamed one character at a time gives the same text as the whole reply`() {
        (removed.map { it.first } + kept).forEach { input ->
            val filter = NamePlaceholderStreamFilter()
            val streamed = input.map { filter.push(it.toString()) }.joinToString("") + filter.flush()
            assertEquals(NamePlaceholderCleaner.strip(input), streamed, "input: $input")
        }
    }

    @Test
    fun `reply without brackets streams through and keeps a held trailing comma until the end`() {
        val filter = NamePlaceholderStreamFilter()
        val first = filter.push("Sounds good,")
        val second = filter.push(" yes")
        assertEquals("Sounds good", first)
        assertEquals(", yes", second)
        assertEquals("", filter.flush())
    }
}
