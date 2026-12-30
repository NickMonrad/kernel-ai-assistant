package com.kernel.ai.core.voice

import com.kernel.ai.core.voice.PronunciationLexicon.Entry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InflectMicroTextFrontendTest {
    @AfterEach
    fun clearLexicon() {
        PronunciationLexicon.install(emptyList())
    }

    @Test
    fun normalize_speaks_the_shipped_lexicon_respellings_on_inflect() {
        PronunciationLexicon.install(
            PronunciationLexicon.parse(java.io.File("src/lexicon/assets/${PronunciationLexicon.ASSET_NAME}").readText()),
        )
        // Cori respellings that Inflect now reads (#2685): untagged and "piper" entries, no "kokoro" entries.
        assertEquals("Meet at Jandle.", InflectMicroTextFrontend.normalize("Meet at Jandal.", false))
        assertEquals("Pih-toe-nee is home.", InflectMicroTextFrontend.normalize("Petone is home.", false))
        assertEquals("Ow-tee-a-ro-a is home.", InflectMicroTextFrontend.normalize("Aotearoa is home.", false))
        assertEquals("Fah-noe, all of you.", InflectMicroTextFrontend.normalize("whānau, all of you.", false))
    }

    @Test
    fun normalize_applies_the_inflect_lexicon_before_expansion() {
        PronunciationLexicon.install(listOf(Entry("Jandal", "Jan dahl", verify = false)))
        assertEquals("Meet at Jan dahl.", InflectMicroTextFrontend.normalize("Meet at Jandal.", false))
        PronunciationLexicon.install(listOf(Entry("Jandal", "Jan dahl", verify = false, engine = PronunciationLexicon.Engine.KOKORO)))
        assertEquals("Meet at Jandal.", InflectMicroTextFrontend.normalize("Meet at Jandal.", false))
    }

    @Test
    fun normalize_matches_runtime_expansion_contract() {
        val normalized = InflectMicroTextFrontend.normalize(
            "At 7:05 p.m., send \$1.50 to Dr. Qwen.",
            false,
        )

        assertEquals(
            "At seven oh five pm. , send one dollar and fifty cents to doctor Qwen.",
            normalized,
        )
    }

    @Test
    fun codes_read_digit_by_digit_on_inflect_as_on_kokoro() {
        assertEquals("Your locker one four seven five is free.", InflectMicroTextFrontend.normalize("Your locker 1475 is free.", false))
        assertEquals("one four seven five is my locker code.", InflectMicroTextFrontend.normalize("1475 is my locker code.", false))
        // "PIN" is read as the word "pin" (#2629); the digits are the code reading (#2621).
        assertEquals("My pin is two oh one nine.", InflectMicroTextFrontend.normalize("My PIN is 2019.", false))
        assertEquals("The extension is two oh four.", InflectMicroTextFrontend.normalize("The extension is 204.", false))
        assertEquals("The password is twelve characters long.", InflectMicroTextFrontend.normalize("The password is 12 characters long.", false))
        assertEquals("I took ten thousand steps.", InflectMicroTextFrontend.normalize("I took 10000 steps.", false))
    }

    @Test
    fun year_cues_and_amounts_are_unchanged_on_inflect() {
        assertEquals("She moved in twenty twenty seven.", InflectMicroTextFrontend.normalize("She moved in 2027.", false))
        assertEquals("one thousand four hundred and seventy five dollars", InflectMicroTextFrontend.normalize("\$1,475", false))
    }

    @Test
    fun normalize_expands_bare_hour_identifiers_and_street_numbers() {
        val normalized = InflectMicroTextFrontend.normalize(
            "Meet me at 8 pm in Apt 4B, on 101 North.",
            false,
        )

        assertTrue(normalized.contains("eight pm"))
        assertTrue(normalized.contains("Apt four bee"))
        assertTrue(normalized.contains("one oh one North"))
    }

    @Test
    fun feet_inches_and_fraction_miles_read_the_same_through_inflect() {
        assertEquals("He is five feet ten inches tall.", InflectMicroTextFrontend.normalize("He is 5 ft 10 in tall.", false))
        assertEquals("Walk half a mile.", InflectMicroTextFrontend.normalize("Walk 1/2 mi.", false))
        assertEquals("Walk one and a half miles.", InflectMicroTextFrontend.normalize("Walk 1 1/2 mi.", false))
    }

    @Test
    fun bare_in_after_spelled_feet_and_plural_fractions_read_the_same_through_inflect() {
        assertEquals("She was five feet four in nine teen ninety.", InflectMicroTextFrontend.normalize("She was 5 feet 4 in 1990.", false))
        assertEquals("He was six feet two in the photo.", InflectMicroTextFrontend.normalize("He was 6 feet 2 in the photo.", false))
        assertEquals("Cut three quarters of a foot.", InflectMicroTextFrontend.normalize("Cut 3/4 feet.", false))
        assertEquals("Buy half a yard.", InflectMicroTextFrontend.normalize("Buy 1/2 yards.", false))
        assertEquals("Add half an ounce.", InflectMicroTextFrontend.normalize("Add 1/2 ounces.", false))
    }

    @Test
    fun normalize_preserves_non_ascii_letters_and_translates_smart_punctuation() {
        assertEquals("It's, café, ready. . .", InflectMicroTextFrontend.normalize("It’s (café) ready…", false))
    }

    @Test
    fun applyPhonemeOverrides_keeps_reference_pronunciation_corrections() {
        val phonemes = "sˈæskɐtʃˌuːən flʊɹɹˈɛsənt"

        assertEquals(
            "sɐskˈætʃəwən flʊˈɹɛsənt",
            InflectMicroTextFrontend.applyPhonemeOverrides(phonemes),
        )
    }

    @Test
    fun applyPhonemeOverrides_respells_thousand_and_million() {
        assertEquals(
            "θˈaʊzˌænd pˈiːpəl mˈɪljən",
            InflectMicroTextFrontend.applyPhonemeOverrides("θˈaʊzənd pˈiːpəl mˈɪliən"),
        )
    }

    @Test
    fun normalize_splits_every_teen_number_word() {
        val teens = listOf("thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
        val split = listOf("thir teen", "four teen", "fif teen", "six teen", "seven teen", "eigh teen", "nine teen")
        teens.zip(split).forEach { (word, expected) ->
            assertEquals("$expected thousand people", InflectMicroTextFrontend.normalize("$word thousand people", false))
        }
    }

    @Test
    fun normalize_splits_teen_digits_and_keeps_capitalised_teen_and_fifteenth() {
        assertTrue(InflectMicroTextFrontend.normalize("The stadium holds 15,000 people.", false).contains("fif teen thousand people"))
        assertTrue(InflectMicroTextFrontend.normalize("Fifteen people came.", false).startsWith("Fif teen people"))
        assertFalse(InflectMicroTextFrontend.normalize("the fifteenth row", false).contains("fif teen"))
    }

    @Test
    fun normalize_matches_pinned_num2words_parity_vectors() {
        val vectors = mapOf(
            "105" to "one hundred and five",
            "1/21/2026" to "the twenty first of January, twenty twenty six",
            "21st" to "twenty first",
            "105th" to "one hundred and fifth",
            "\$105.05" to "one hundred and five dollars and five cents",
            "1,234" to "one thousand two hundred and thirty four",
        )

        vectors.forEach { (input, expected) ->
            assertEquals(expected, InflectMicroTextFrontend.normalize(input, false), input)
        }
    }

    /**
     * Before/after for the #2115 Inflect output changes. "before" is HEAD 5a4e2dd1 output for the same input
     * after [SpeechCardText.speakable]; "after" is what the shared English normaliser now produces.
     */
    @Test
    fun changed_outputs_before_and_after_table() {
        val cases = listOf(
            Triple("Low of -3°C overnight.", "Low of -three degrees overnight.", "Low of minus three degrees overnight."),
            Triple("-5°C", "-five degrees", "minus five degrees"),
            Triple("−5 degrees", "−five degrees", "minus five degrees"),
            Triple("-\$5", "-five dollars", "minus five dollars"),
            Triple(
                "Founded in 1999, renamed in 2005, updated in 2026, a band from the 1990s.",
                "Founded in one thousand nine hundred and ninety nine, renamed in two thousand and five, updated in two thousand and twenty six, a band from the 1990s.",
                "Founded in nine teen ninety nine, renamed in two thousand and five, updated in twenty twenty six, a band from the nine teen nineties.",
            ),
            Triple("It happened in 1999.", "It happened in one thousand nine hundred and ninety nine.", "It happened in nine teen ninety nine."),
            Triple("Founded in 2026.", "Founded in two thousand and twenty six.", "Founded in twenty twenty six."),
            Triple(
                "The stadium holds 15,000 people.",
                "The stadium holds one five oh oh oh people.",
                "The stadium holds fif teen thousand people.",
            ),
            Triple("1,000,000 people", "one oh oh oh oh oh oh people", "one million people"),
            Triple("1,000.50 litres", "onezero point five oh litres", "one thousand point five litres"),
            Triple("\$12.345", "twelve dollars and thirty four cents5", "twelve point three four five dollars"),
            Triple("NZ\$20", "NZtwenty dollars", "twenty New Zealand dollars"),
            Triple(
                "It's 5km to gate 5A for flight NZ123, and the 5G signal is fine.",
                "It's 5km to gate five eh for flight NZ123, and the 5G signal is fine.",
                "It's five kilometres to gate five eh for flight en zed one two three, and the five gee signal is fine.",
            ),
            Triple(
                "Booked for 2026-11-26, about 3-5 days away.",
                "Booked for two thousand and twenty six-eleven-twenty six, about three-five days away.",
                "Booked for the twenty sixth of November, twenty twenty six, about three to five days away.",
            ),
            Triple("3-5 days", "three-five days", "three to five days"),
            Triple("5–10 km", "five-ten km", "five to ten kilometres"),
            Triple("1/21/2026", "January twenty first two thousand and twenty six", "the twenty first of January, twenty twenty six"),
            Triple("Qwen3 runs on 1080p.", "Qwen three runs on 1080p.", "Qwen three runs on ten eighty p."),
            Triple("mp3 files, 4K and 3D", "mp3 files, 4K and 3D", "em pee three files, four kay and three dee"),
            Triple("H2O and B12 and 4B", "H2O and B12 and 4B", "aitch two oh and bee twelve and four bee"),
            Triple(
                "1.50 and 1.0 and 3.10",
                "one point five oh and one point zero and three point one oh",
                "one point five and one point oh and three point one",
            ),
            // Unchanged, kept as the boundary of the change.
            Triple("1300 people", "one thousand three hundred people", "one thousand three hundred people"),
            Triple("2025", "two thousand and twenty five", "two thousand and twenty five"),
            Triple("203-0678", "two oh three, zero six seven eight", "two oh three, oh six seven eight"),
            Triple("Use 2 500 ml bottles", "Use two five hundred ml bottles", "Use two five hundred millilitres bottles"),
            Triple("\$49.95", "forty nine dollars and ninety five cents", "forty nine dollars and ninety five cents"),
        )
        cases.forEach { (input, _, after) ->
            assertEquals(after, InflectMicroTextFrontend.normalize(SpeechCardText.speakable(input), false), input)
        }
    }

    @Test
    fun normalize_preserves_token_boundary_after_expanded_time() {
        assertEquals(
            "three thirty this afternoon",
            InflectMicroTextFrontend.normalize("3:30 this afternoon", false),
        )
        assertEquals(
            "nine ten the next morning",
            InflectMicroTextFrontend.normalize("9:10 the next morning", false),
        )
        assertEquals(
            "eight o clock your meeting",
            InflectMicroTextFrontend.normalize("8:00 your meeting", false),
        )
    }

    @Test
    fun normalize_preserves_time_boundary_before_apostrophe() {
        val normalized = InflectMicroTextFrontend.normalize("11:15 there's ...", false)
        assertTrue(normalized.contains("eleven fif teen there's"))
        assertFalse(normalized.contains("fifteenthere's"))
        assertFalse(normalized.contains("thirtythis"))
    }

    @Test
    fun normalize_keeps_punctuation_following_time() {
        assertEquals("four o clock,", InflectMicroTextFrontend.normalize("4:00,", false))
        assertEquals("seven o clock.", InflectMicroTextFrontend.normalize("7:00.", false))
    }

    @Test
    fun pin_is_read_as_the_word_and_other_acronyms_are_still_spelled() {
        val spoken = InflectMicroTextFrontend.normalize("Your PIN is 0042.", false)
        assertTrue(spoken.startsWith("Your pin is "), spoken)
        assertFalse(spoken.contains("pee"), spoken)
        assertEquals("Your pins are safe.", InflectMicroTextFrontend.normalize("Your PINs are safe.", false))
        assertEquals("Check the pin.", InflectMicroTextFrontend.normalize("Check the pin.", false))
        assertEquals("ess em ess", InflectMicroTextFrontend.normalize("SMS", false))
        assertEquals("tee vee", InflectMicroTextFrontend.normalize("TV", false))
        assertEquals("en zed", InflectMicroTextFrontend.normalize("NZ", false))
        assertEquals("gee pee ess", InflectMicroTextFrontend.normalize("GPS", false))
        assertEquals("eh tee em", InflectMicroTextFrontend.normalize("ATM", false))
    }

    @Test
    fun twelve_hour_setting_keeps_pm_through_the_inflect_acronym_step() {
        assertEquals("Meet at seven thirty pm.", InflectMicroTextFrontend.normalize("Meet at 19:30.", false))
    }

    @Test
    fun twenty_four_hour_setting_reads_clock_through_the_inflect_frontend() {
        // Inflect splits teens ("nineteen" becomes "nine teen") before eSpeak; applyPhonemeOverrides joins them back. See the phoneme test below.
        assertEquals("Meet at nine teen thirty.", InflectMicroTextFrontend.normalize("Meet at 19:30.", true))
    }

    @Test
    fun clock_ranges_read_through_the_inflect_frontend_in_both_settings() {
        // Inflect splits teens before eSpeak, so "nineteen" reads "nine teen" here (see the phoneme test below).
        assertEquals("Open seven pm to nine pm.", InflectMicroTextFrontend.normalize("Open 19:00-21:00.", false))
        assertEquals("Open nine teen hundred to twenty one hundred.", InflectMicroTextFrontend.normalize("Open 19:00-21:00.", true))
    }

    @Test
    fun normalize_expands_grouped_digit_sequence_digit_by_digit() {
        val normalized = InflectMicroTextFrontend.normalize("1300 555 019", false)
        assertEquals("one three oh oh, five five five, oh one nine", normalized)
        assertFalse(normalized.contains("one thousand"))
        assertFalse(normalized.contains("nineteen"))
        assertTrue(normalized.contains("oh one nine"))
    }

    @Test
    fun normalize_keeps_ordinary_cardinal_for_single_quantity() {
        assertEquals(
            "one thousand three hundred people",
            InflectMicroTextFrontend.normalize("1300 people", false),
        )
    }

    @Test
    fun normalize_does_not_group_two_adjacent_quantities() {
        // "3 20-minute" and "2 500" are ordinary quantities, not grouped identifiers.
        assertEquals(
            "I found three twenty-minute slots",
            InflectMicroTextFrontend.normalize("I found 3 20-minute slots", false),
        )
        assertEquals(
            "Use two five hundred millilitres bottles",
            InflectMicroTextFrontend.normalize("Use 2 500 ml bottles", false),
        )
    }

    @Test
    fun normalize_keeps_two_group_numeric_pair_cardinal() {
        assertEquals(
            "use four six volt batteries",
            InflectMicroTextFrontend.normalize("use 4 6 volt batteries", false),
        )
    }

    @Test
    fun normalize_preserves_currency_expansion_regression() {
        assertEquals(
            "forty nine dollars and ninety five cents",
            InflectMicroTextFrontend.normalize("$49.95", false),
        )
    }


    @Test
    fun normalize_preserves_boundary_for_am_pm_time_suffix_variants() {
        assertEquals(
            "six forty five pm tomorrow",
            InflectMicroTextFrontend.normalize("6:45 pm tomorrow", false),
        )
        // A "p.m." (with periods) between words keeps its final period attached to the am/pm
        // token (pre-existing behaviour, unchanged by the #1486 boundary fix). An end-of-input
        // "p.m." stays clean.
        assertEquals(
            "six forty five pm. tomorrow",
            InflectMicroTextFrontend.normalize("6:45 p.m. tomorrow", false),
        )
        assertEquals(
            "six forty five pm.",
            InflectMicroTextFrontend.normalize("6:45 p.m.", false),
        )
    }

    @Test
    fun normalize_leaves_non_target_number_paths_unchanged() {
        assertEquals(
            "two thousand and twenty five",
            InflectMicroTextFrontend.normalize("2025", false),
        )
        assertEquals(
            "two oh three, oh six seven eight",
            InflectMicroTextFrontend.normalize("203-0678", false),
        )
        assertEquals(
            "two hundred and fifty millilitres",
            InflectMicroTextFrontend.normalize("250 millilitres", false),
        )
        assertEquals(
            "three point seven five kilograms",
            InflectMicroTextFrontend.normalize("3.75 kilograms", false),
        )
    }


    @Test
    fun phonemizeChunks_keeps_short_multi_sentence_utterance_together() {
        val text = "Sure. I've set the reminder for tomorrow morning."
        val phonemizedInputs = mutableListOf<String>()

        val chunks = InflectMicroTextFrontend.phonemizeChunks(
            normalizedText = text,
            phonemize = { input ->
                phonemizedInputs += input
                input
            },
        )

        assertEquals(1, chunks.size)
        assertEquals(text, chunks.single().text)
        assertEquals(listOf(text), phonemizedInputs)
    }

    @Test
    fun phonemizeChunks_keeps_order_and_bounds_long_punctuation_text() {
        val normalized = (1..180).joinToString(" ") { "phoneme" }

        val chunks = InflectMicroTextFrontend.phonemizeChunks(
            normalizedText = normalized,
            maxPhonemeLength = InflectMicroOnnxRunner.MAX_PHONEME_TEXT_LENGTH,
            phonemize = { it },
        )

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.phonemes.length <= InflectMicroOnnxRunner.MAX_PHONEME_TEXT_LENGTH })
        assertEquals(normalized, chunks.joinToString(" ") { it.text })
    }

    @Test
    fun phonemizeChunks_splits_at_punctuation_before_words() {
        val chunks = InflectMicroTextFrontend.phonemizeChunks(
            normalizedText = "One two three. Four five six seven",
            maxPhonemeLength = 10,
            phonemize = { it },
        )

        assertEquals(
            listOf("One two", "three.", "Four five", "six seven"),
            chunks.map { it.text },
        )
    }

    @Test
    fun phonemizeChunks_splits_long_and_joined_sentence_at_clause_join() {
        val chunks = InflectMicroTextFrontend.phonemizeChunks(
            normalizedText = "The stadium holds fifteen thousand people and cost one million two hundred thousand dollars and fifty cents.",
            phonemize = { it },
        )
        assertEquals(
            listOf(
                "The stadium holds fifteen thousand people.",
                "and cost one million two hundred thousand dollars and fifty cents.",
            ),
            chunks.map { it.text },
        )
    }

    @Test
    fun phonemizeChunks_keeps_number_join_inside_clause() {
        val text = "The hall seats two thousand and five people in rows of twenty, and the aisles are wide enough for everyone."
        val chunks = InflectMicroTextFrontend.phonemizeChunks(normalizedText = text, phonemize = { it })
        assertTrue(chunks.any { it.text.contains("two thousand and five") })
        assertEquals(
            listOf(
                "The hall seats two thousand and five people in rows of twenty.",
                "and the aisles are wide enough for everyone.",
            ),
            chunks.map { it.text },
        )
    }

    @Test
    fun phonemizeChunks_adds_no_full_stop_after_a_closing_quote_before_and() {
        // #2177: a sentence ending in `."` already ends; splitting before " and " must not add a second full stop.
        val text = "He said it was not wings.\" and the whole crowd of twenty laughed loudly at the long story about the ground shaking under the tables until the lights went out."
        val chunks = InflectMicroTextFrontend.phonemizeChunks(normalizedText = text, phonemize = { it })
        assertEquals("He said it was not wings.\"", chunks.first().text)
        assertEquals(text, chunks.joinToString(" ") { it.text })
    }

    @Test
    fun phonemizeChunks_does_not_split_plain_and_join_without_number_word() {
        val text = "Fish and chips is a classic dish served across the United States and Britain for many generations of families."
        val chunks = InflectMicroTextFrontend.phonemizeChunks(
            normalizedText = text,
            clauseSplitPhonemeLength = 40,
            phonemize = { it },
        )
        assertEquals(listOf(text), chunks.map { it.text })
    }

    @Test
    fun phonemizeChunks_does_not_split_and_join_leaving_fragment_under_minimum_length() {
        val text = "Five thousand came and go in a single afternoon at the harbour and then leave."
        val chunks = InflectMicroTextFrontend.phonemizeChunks(
            normalizedText = text,
            clauseSplitPhonemeLength = 40,
            phonemize = { it },
        )
        assertEquals(listOf(text), chunks.map { it.text })
    }

    @Test
    fun normalize_respelled_teens_are_not_split_from_their_and_join_end_to_end() {
        val normalized = InflectMicroTextFrontend.normalize(
            "The club added 2,018 new members this spring, then 1,213 more after the fees were paid, and 115 others joined in autumn.",
            false,
        )
        assertTrue(normalized.length > 100)
        val chunks = InflectMicroTextFrontend.phonemizeChunks(normalizedText = normalized, phonemize = { it })
        assertTrue(chunks.any { it.text.contains("two thousand and eigh teen") })
        assertTrue(chunks.any { it.text.contains("two hundred and thir teen") })
        assertTrue(chunks.any { it.text.contains("and fif teen") })
        assertTrue(chunks.none { it.text.startsWith("and thir") || it.text.startsWith("and eigh") || it.text.startsWith("and fif") })
    }

    @Test
    fun normalize_splits_million_cents_clause_for_inflect() {
        assertEquals(
            "The stadium holds fif teen thousand people and cost one million, two hundred thousand dollars. And fifty cents.",
            InflectMicroTextFrontend.normalize("The stadium holds 15,000 people and cost \$1,200,000.50.", false),
        )
    }

    @Test
    fun normalize_does_not_split_money_clause_when_words_before_dollars_are_not_numbers() {
        assertEquals(
            "Five million people paid five dollars and ten cents each.",
            InflectMicroTextFrontend.normalize("Five million people paid \$5 and 10 cents each.", false),
        )
    }

    @Test
    fun normalize_splits_money_clause_with_and_and_teen_words_for_inflect() {
        assertEquals(
            "It cost one million, two hundred and fifty thousand dollars. And fifty cents.",
            InflectMicroTextFrontend.normalize("It cost \$1,250,000.50.", false),
        )
        assertEquals(
            "It cost one million, fif teen thousand dollars. And fifty cents.",
            InflectMicroTextFrontend.normalize("It cost \$1,015,000.50.", false),
        )
        assertEquals(
            "It cost three million, four hundred and twenty thousand dollars. And five cents.",
            InflectMicroTextFrontend.normalize("It cost \$3,420,000.05.", false),
        )
    }

    @Test
    fun normalize_does_not_split_people_sentence_with_decimal_dollars_and_cents() {
        assertEquals(
            "Five million people paid five dollars and ten cents each.",
            InflectMicroTextFrontend.normalize("Five million people paid \$5.10 each.", false),
        )
    }

    @Test
    fun phonemizeChunks_keeps_long_text_without_and_joins_as_one_chunk() {
        val text = "Tomorrow the wind is light from the north, with showers easing by midday, clearing late in the evening, then cooler air settles over the coast overnight."
        val chunks = InflectMicroTextFrontend.phonemizeChunks(normalizedText = text, phonemize = { it })
        assertEquals(listOf(text), chunks.map { it.text })
    }

    @Test
    fun phonemizeChunks_splits_repeated_and_joins_in_order_under_soft_length() {
        val text = "alpha bravo charlie delta echo one and foxtrot golf hotel india juliet and kilo lima mike november oscar and papa quebec romeo sierra tango"
        val chunks = InflectMicroTextFrontend.phonemizeChunks(
            normalizedText = text,
            clauseSplitPhonemeLength = 60,
            phonemize = { it },
        )
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.phonemes.length <= 60 })
        assertEquals(text.split(" "), chunks.flatMap { it.text.split(" ") }.map { it.trimEnd(',', '.') })
    }

    @Test
    fun speechChunks_keeps_short_multi_sentence_reply_in_one_chunk() {
        val text = "Sure. I've set the reminder for tomorrow morning."

        assertEquals(listOf(text), InflectMicroTextFrontend.speechChunks(text))
    }

    @Test
    fun speechChunks_is_lossless_bounded_and_breaks_at_sentence_ends() {
        val text = (1..40).joinToString(" ") { "Sentence number $it is here." }

        val chunks = InflectMicroTextFrontend.speechChunks(text, maxChunkChars = 120)

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 120 })
        assertTrue(chunks.all { it.endsWith('.') })
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun speechChunks_splits_overlong_sentence_by_word_without_dropping_words() {
        val text = (1..300).joinToString(" ") { "word$it" }

        val chunks = InflectMicroTextFrontend.speechChunks(text, maxChunkChars = 50)

        assertTrue(chunks.all { it.length <= 50 })
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun speechChunks_prefers_clause_boundaries_before_word_boundaries() {
        val chunks = InflectMicroTextFrontend.speechChunks(
            normalizedText = "one two three four five, six seven eight nine ten, eleven twelve",
            maxChunkChars = 25,
        )

        assertEquals(
            listOf("one two three four five,", "six seven eight nine ten,", "eleven twelve"),
            chunks,
        )
    }

    @Test
    fun phonemizeSpeechChunks_phonemizes_lazily_one_chunk_at_a_time() {
        val text = (1..5).joinToString(" ") { "Sentence $it ${"x".repeat(90)}." }
        var phonemizeCalls = 0

        val first = InflectMicroTextFrontend.phonemizeSpeechChunks(text) { input ->
            phonemizeCalls++
            input
        }.first()

        assertEquals(1, phonemizeCalls)
        assertTrue(first.text.startsWith("Sentence 1"))
    }

    @Test
    fun applyPhonemeOverrides_joins_nineteen_with_stress_on_teen() {
        assertEquals(
            "naɪntˈiːn θˈaʊzˌænd pˈiːpəl",
            InflectMicroTextFrontend.applyPhonemeOverrides("nˈaɪn tˈiːn θˈaʊzənd pˈiːpəl"),
        )
    }

    @Test
    fun applyPhonemeOverrides_joins_nineteen_in_year_reading() {
        assertEquals(
            "ɪn naɪntˈiːn nˈaɪnti nˈaɪn",
            InflectMicroTextFrontend.applyPhonemeOverrides("ɪn nˈaɪn tˈiːn nˈaɪnti nˈaɪn"),
        )
    }

    @Test
    fun applyPhonemeOverrides_leaves_other_split_teens_unchanged() {
        assertEquals(
            "fˈɪf tˈiːn sˈɛvən tˈiːn",
            InflectMicroTextFrontend.applyPhonemeOverrides("fˈɪf tˈiːn sˈɛvən tˈiːn"),
        )
    }

    @Test
    fun nineteen_reaches_joined_phonemes_through_normalize_speech_chunks_and_phonemize() {
        val fakeEspeak = mapOf(
            "nine teen thousand people" to "nˈaɪn tˈiːn θˈaʊzənd pˈiːpəl",
            "It happened in nine teen ninety nine." to "ɪt hˈæpənd ɪn nˈaɪn tˈiːn nˈaɪnti nˈaɪn.",
        )
        val people = InflectMicroTextFrontend.phonemizeChunks(
            InflectMicroTextFrontend.normalize("nineteen thousand people", false),
        ) { text -> InflectMicroTextFrontend.applyPhonemeOverrides(fakeEspeak.getValue(text)) }
        assertEquals(listOf("naɪntˈiːn θˈaʊzˌænd pˈiːpəl"), people.map { it.phonemes })

        val year = InflectMicroTextFrontend.phonemizeChunks(
            InflectMicroTextFrontend.normalize("It happened in 1999.", false),
        ) { text -> InflectMicroTextFrontend.applyPhonemeOverrides(fakeEspeak.getValue(text)) }
        assertEquals(listOf("ɪt hˈæpənd ɪn naɪntˈiːn nˈaɪnti nˈaɪn."), year.map { it.phonemes })
    }

    @Test
    fun nineteen_thirty_reaches_joined_phonemes_through_normalize_and_phonemize() {
        val fakeEspeak = mapOf("Meet at nine teen thirty." to "mˈiːt æt nˈaɪn tˈiːn θˈɜːɾi.")
        val spoken = InflectMicroTextFrontend.phonemizeChunks(
            InflectMicroTextFrontend.normalize("Meet at 19:30.", true),
        ) { text -> InflectMicroTextFrontend.applyPhonemeOverrides(fakeEspeak.getValue(text)) }
        assertEquals(listOf("mˈiːt æt naɪntˈiːn θˈɜːɾi."), spoken.map { it.phonemes })
    }

    @Test
    fun applyPhonemeOverrides_joins_nineteen_before_punctuation() {
        assertEquals(
            "twˈɛnti naɪntˈiːn.",
            InflectMicroTextFrontend.applyPhonemeOverrides("twˈɛnti nˈaɪn tˈiːn."),
        )
        assertEquals(
            "naɪntˈiːn, pˈiːpəl",
            InflectMicroTextFrontend.applyPhonemeOverrides("nˈaɪn tˈiːn, pˈiːpəl"),
        )
    }

    @Test
    fun applyPhonemeOverrides_leaves_nine_teenagers_and_nine_teens_unchanged() {
        assertEquals(
            "nˈaɪn tˈiːnɪdʒɚz",
            InflectMicroTextFrontend.applyPhonemeOverrides("nˈaɪn tˈiːnɪdʒɚz"),
        )
        assertEquals(
            "nˈaɪn tˈiːnz",
            InflectMicroTextFrontend.applyPhonemeOverrides("nˈaɪn tˈiːnz"),
        )
    }

    /**
     * #2124 forms through the production Inflect path (`speakable` → `normalize`). Inflect's own teen respelling
     * (`eigh teen`, `nine teen`) applies to every teen word, so those outputs differ from the Kokoro lane by design.
     */
    @Test
    fun issue_2124_forms_read_naturally_through_the_inflect_frontend() {
        val cases = listOf(
            "1/2 cup" to "half a cup",
            "3/4" to "three quarters",
            "24/7" to "twenty four seven",
            "16:9" to "six teen by nine",
            "4/5 stars" to "four out of five stars",
            "\$5/month" to "five dollars a month",
            "9am-5pm" to "nine eh em to five pm",
            "18 – 22°C" to "eigh teen to twenty two degrees",
            "5 km" to "five kilometres",
            "10 min" to "ten minutes",
            "#1" to "number one",
            "€30" to "thirty euros",
            "£4.20" to "four pounds and twenty pence",
            "¥1000" to "one thousand yen",
            "\$0.99" to "ninety nine cents",
            "\$1.5 billion dollars" to "one point five billion dollars",
            "\$-5" to "minus five dollars",
            "--5" to "minus five",
            "26/11" to "the twenty sixth of November",
            "1/2/26" to "the first of February, twenty twenty six",
            "+64-21-123-4567" to "plus six four, two one, one two three, four five six seven",
            "(09) 123 4567" to "oh nine, one two three, four five six seven",
            "v1.2.3" to "version one point two point three",
            "a 45s clip" to "a forty five second clip",
            "10:30–11:30" to "ten thirty to eleven thirty",
            "1:30:45" to "one hour, thirty minutes and forty five seconds",
            "Flat 3/45" to "flat three, forty five",
            "1999 was a great year" to "nine teen ninety nine was a great year",
            "2+2=4" to "two plus two equals four",
            "3+ people" to "three or more people",
            ">5" to "more than five",
            "+5%" to "plus five percent",
            "+3°C" to "plus three degrees",
        )
        cases.forEach { (input, expected) ->
            assertEquals(expected, InflectMicroTextFrontend.normalize(SpeechCardText.speakable(input), false), input)
        }
    }

    /**
     * The 23 phrases the owner approved from the S23U Inflect listening set (#2124): each input as rendered, with the
     * spoken chunk text the device produced. A change to any of these readings needs the owner to listen again.
     */
    @Test
    fun inflect_listening_set_2124_outputs_are_pinned() {
        val approved = listOf(
            "Use 1/2 cup of sugar, then 3/4 cup of milk." to "Use half a cup of sugar, then three quarters of a cup of milk.",
            "Rated 4/5 stars." to "Rated four out of five stars.",
            "Aspect ratio 16:9." to "Aspect ratio six teen by nine.",
            "Due 1/2/26." to "Due the first of February, twenty twenty six.",
            "Meet on 26/11." to "Meet on the twenty sixth of November.",
            "Pay \$5/month." to "Pay five dollars a month.",
            "It costs €30 and £4.20." to "It costs thirty euros and four pounds and twenty pence.",
            "Pay ¥1000 today." to "Pay one thousand yen today.",
            "It costs \$0.99." to "It costs ninety nine cents.",
            "Open 9am-5pm." to "Open nine eh em to five pm",
            "Meeting 10:30–11:30." to "Meeting ten thirty to eleven thirty.",
            "Run time 1:30:45." to "Run time one hour, thirty minutes and forty five seconds.",
            "Cool to 18 – 22°C." to "Cool to eigh teen to twenty two degrees.",
            "A 5–10 km ride." to "A five to ten kilometre ride.",
            "Wait 10 min for a 45s clip." to "Wait ten minutes for a forty five second clip.",
            "Use #1 setting." to "Use number one setting.",
            "Tax +5% today." to "Tax plus five percent today.",
            "Two plus two: 2+2=4." to "Two plus two: two plus two equals four.",
            "Call +64-21-123-4567." to "Call plus six four, two one, one two three, four five six seven.",
            "Call (09) 123 4567." to "Call oh nine, one two three, four five six seven.",
            "Install v1.2.3 now." to "Install version one point two point three now.",
            "Flat 3/45 is free." to "flat three, forty five is free.",
            "1999 was a great year." to "nine teen ninety nine was a great year.",
        )
        assertEquals(23, approved.size)
        approved.forEach { (input, expected) ->
            val chunks = InflectMicroTextFrontend.speechChunks(
                InflectMicroTextFrontend.normalize(SpeechCardText.speakable(input), false),
            )
            assertEquals(listOf(expected), chunks, input)
        }
    }

    @Test
    fun superscript_and_subscript_digits_never_silence_a_reply() {
        listOf("50 m²", "CO₂", "H₂O", "E=mc²", "x²").forEach { input ->
            var skipped = 0
            val pieces = InflectMicroTextFrontend.speechPieces(
                input,
                false,
                onSkip = { skipped++ },
                phonemize = { it },
            ).toList()
            assertEquals(0, skipped, input)
            assertEquals(false, pieces.isEmpty(), input)
        }
    }

    @Test
    fun followup_forms_read_naturally_through_the_inflect_frontend() {
        val cases = listOf(
            "3/4 done" to "three quarters done",
            "4/4 tests passed" to "four out of four tests passed",
            "1/2 hour" to "half an hour",
            "1/8 teaspoon" to "an eighth of a teaspoon",
            "50/50" to "fifty fifty",
            "9/11" to "nine eleven",
            "Step 2/4" to "Step two of four",
            "Score 10/10" to "Score ten of ten",
            "Appointment on 5/12" to "Appointment on the fifth of December",
            "from 3/4 to 10/4" to "from the third of April to the tenth of April",
            "3/45 Queen Street" to "three, forty five Queen Street",
            "Unit 3/45" to "unit three, forty five",
            "Apt 2/10" to "apt two, ten",
            "Apartment 4/12" to "apartment four, twelve",
            "2/10 Ponsonby Road" to "two, ten Ponsonby Road",
            "Japan 5 km away" to "Japan five kilometres away",
            "Logan 10 min drive" to "Logan ten minutes drive",
            "Starts at 14:30:00" to "Starts at two thirty pm",
            "18+ only" to "eigh teen plus only",
            "4x4 ute" to "four by four ute",
        )
        cases.forEach { (input, expected) ->
            assertEquals(
                expected,
                InflectMicroTextFrontend.normalize(SpeechCardText.speakable(input), false),
                input,
            )
        }
    }

    @Test
    fun review_round_2_regressions_read_naturally_through_the_inflect_frontend() {
        val cases = listOf(
            "Reduce the sauce by 1/2" to "Reduce the sauce by half",
            "Reduce by 1/3 before serving" to "Reduce by a third before serving",
            "after 1/2 hour add salt" to "after half an hour add salt",
            "Use from 1/2 to 3/4 cup of water" to "Use from half to three quarters of a cup of water",
            "Between 1/3 and 1/2 of users" to "Between a third and half of users",
            "Fill until 1/2 full" to "Fill until half full",
            "Microwave on 1/2 power" to "Microwave on half power",
            "After 1/4 of the year" to "After a quarter of the year",
            "after 1/2 an hour" to "after half an hour",
            "Set 1/2 cup aside" to "Set half a cup aside",
            "part 1/2 cup water" to "part half a cup water",
            "level 1/2 teaspoon" to "level half a teaspoon",
            "I ran the 10 km." to "I ran the ten kilometres.",
            "Add 1 1/2 cups flour" to "Add one and a half cups flour",
            "2 1/4 tsp yeast" to "two and a quarter tsp yeast",
            "1 1/2 hours" to "one and a half hours",
            "Rated 7/10" to "Rated seven out of ten",
            "I'd give it 8/10" to "I'd give it eight out of ten",
            "9/10 dentists agree" to "nine out of ten dentists agree",
            "Apt. 2/10" to "apt two, ten",
            "1920x1080" to "nine teen twenty by ten eighty",
            "€2bn" to "two billion euros",
            "£3k" to "three thousand pounds",
            "A 5–10 km ride." to "A five to ten kilometre ride.",
        )
        cases.forEach { (input, expected) ->
            assertEquals(expected, InflectMicroTextFrontend.normalize(SpeechCardText.speakable(input), false), input)
        }
    }
}
