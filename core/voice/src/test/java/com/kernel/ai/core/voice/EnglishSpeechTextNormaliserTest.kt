package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The Kokoro lane's text path: [SpeechCardText.speakable], then the shared number normaliser (#2115). Inflect's own
 * output for the same phrasings is pinned in [InflectMicroTextFrontendTest].
 */
class EnglishSpeechTextNormaliserTest {
    private fun kokoroText(input: String, twentyFourHour: Boolean = false): String =
        EnglishSpeechTextNormaliser.normalize(SpeechCardText.speakable(input), twentyFourHour)

    @Test
    fun years_after_a_year_cue_read_as_year_pairs() {
        assertEquals(
            "It happened in nineteen ninety nine.",
            kokoroText("It happened in 1999."),
        )
        assertEquals("Founded in twenty twenty six.", kokoroText("Founded in 2026."))
        assertEquals("Renamed in two thousand and five.", kokoroText("Renamed in 2005."))
        assertEquals("Built in nineteen hundred.", kokoroText("Built in 1900."))
        assertEquals("a band from the nineteen nineties.", kokoroText("a band from the 1990s."))
    }

    @Test
    fun both_ends_of_a_year_range_read_as_years() {
        assertEquals("from twenty twenty to twenty twenty six", kokoroText("from 2020 to 2026"))
        assertEquals("nineteen ninety nine to two thousand", kokoroText("1999-2000"))
        assertEquals("nineteen ninety to nineteen ninety five", kokoroText("1990–1995"))
    }

    @Test
    fun year_and_season_cues_before_the_number_and_10xx_years_read_as_years() {
        assertEquals("the year twenty twenty six", kokoroText("the year 2026"))
        assertEquals("the twenty twenty six season", kokoroText("the 2026 season"))
        assertEquals("in ten sixty six", kokoroText("in 1066"))
    }

    @Test
    fun bare_four_digit_quantities_stay_cardinals() {
        assertEquals("one thousand three hundred people", kokoroText("1300 people"))
        assertEquals("two thousand and twenty five", kokoroText("2025"))
    }

    @Test
    fun weather_readback_percent_and_celsius_become_words() {
        assertEquals(
            "High twenty seven degrees, sunrise four forty six",
            kokoroText("High 27°C • sunrise 04:46"),
        )
        assertEquals("Rain chance ninety two percent.", kokoroText("Rain chance 92%."))
        assertEquals("Rain: zero millimetres.", kokoroText("Rain: 0mm."))
    }

    @Test
    fun negative_numbers_read_minus_when_a_digit_follows_and_no_word_precedes() {
        assertEquals("minus five degrees", kokoroText("-5°C"))
        assertEquals("minus five degrees", kokoroText("−5 degrees"))
        assertEquals("Low of minus three degrees overnight.", kokoroText("Low of -3°C overnight."))
        assertEquals("minus five dollars", kokoroText("-\$5"))
    }

    @Test
    fun miles_after_a_number_read_as_miles_not_my() {
        assertEquals("Walk fourteen miles north.", kokoroText("Walk 14 mi north."))
        assertEquals("one mile", kokoroText("1 mi"))
        assertEquals("twenty three miles.", kokoroText("23mi."))
        assertEquals("Walk five miles.", kokoroText("Walk 5 mi."))
        assertEquals("Mi amigo is here.", kokoroText("Mi amigo is here."))
    }

    @Test
    fun imperial_units_read_as_words_after_a_number() {
        assertEquals("three feet", kokoroText("3 ft"))
        assertEquals("one foot", kokoroText("1 ft"))
        assertEquals("two pounds", kokoroText("2 lb"))
        assertEquals("eight ounces", kokoroText("8 oz"))
        assertEquals("one hundred yards", kokoroText("100 yd"))
        assertEquals("sixty miles per hour", kokoroText("60 mph"))
    }

    @Test
    fun inches_read_as_words_unless_glued() {
        assertEquals("twelve inches", kokoroText("12in"))
        assertEquals("They let four in.", kokoroText("They let 4 in."))
        assertEquals("The team won three in.", kokoroText("The team won 3 in."))
        assertEquals("Score: three in, two out.", kokoroText("Score: 3 in, 2 out."))
        assertEquals("Born in nineteen ninety in Auckland", kokoroText("Born in 1990 in Auckland"))
        assertEquals("Pick three in a row", kokoroText("Pick 3 in a row"))
        assertEquals("one in three chance", kokoroText("1 in 3 chance"))
    }

    @Test
    fun feet_and_inches_read_as_one_height() {
        assertEquals("five feet ten inches tall", kokoroText("5 ft 10 in tall"))
        assertEquals("five feet ten inches tall", kokoroText("5 feet 10 inches tall"))
        assertEquals("one foot one inch", kokoroText("1 ft 1 in"))
    }

    @Test
    fun bare_in_after_spelled_feet_is_a_word_not_inches() {
        assertEquals("She was five feet four in nineteen ninety.", kokoroText("She was 5 feet 4 in 1990."))
        assertEquals("He was six feet two in the photo.", kokoroText("He was 6 feet 2 in the photo."))
        assertEquals("five feet ten in tall", kokoroText("5 feet 10 in tall"))
    }

    @Test
    fun bare_in_after_ft_is_inches() {
        assertEquals("five feet four inches", kokoroText("5 ft 4 in"))
    }

    @Test
    fun fractions_of_imperial_units_spell_the_unit() {
        assertEquals("half a mile", kokoroText("1/2 mi"))
        assertEquals("three quarters of a mile", kokoroText("3/4 mi"))
        assertEquals("one and a half miles", kokoroText("1 1/2 mi"))
        assertEquals("half a pound", kokoroText("1/2 lb"))
    }

    @Test
    fun plural_measure_words_after_a_fraction_take_the_singular() {
        assertEquals("three quarters of a foot", kokoroText("3/4 feet"))
        assertEquals("half a yard", kokoroText("1/2 yards"))
        assertEquals("half an ounce", kokoroText("1/2 ounces"))
        assertEquals("half a mile", kokoroText("1/2 miles"))
        assertEquals("three quarters of a mile", kokoroText("3/4 miles"))
        assertEquals("half a cup", kokoroText("1/2 cups"))
        assertEquals("half an hour", kokoroText("1/2 hours"))
        assertEquals("one and a half yards", kokoroText("1 1/2 yards"))
    }

    @Test
    fun bracketed_conversion_speaks_only_the_first_unit() {
        assertEquals("twenty three kilometres northeast of Ohakune.", kokoroText("23 km (14 mi) northeast of Ohakune."))
        assertEquals("six feet tall", kokoroText("6 ft (1.8 m) tall"))
        assertEquals("five kilometres", kokoroText("5 km (3.1 mi)"))
    }

    @Test
    fun ranges_read_to() {
        assertEquals("three to five days", kokoroText("3-5 days"))
        assertEquals("five to ten kilometres", kokoroText("5–10 km"))
    }

    @Test
    fun big_numbers_and_decimals_read_as_words() {
        assertEquals("fifteen thousand people", kokoroText("15,000 people"))
        assertEquals("one million people", kokoroText("1,000,000 people"))
        assertEquals("one thousand point five litres", kokoroText("1,000.50 litres"))
        assertEquals("twelve point three four five dollars", kokoroText("\$12.345"))
        assertEquals("twenty New Zealand dollars", kokoroText("NZ\$20"))
        assertEquals("one millionth", kokoroText("1,000,000th"))
    }

    @Test
    fun money_with_a_scale_word_reads_the_amount_then_the_scale() {
        assertEquals("one point five million dollars", kokoroText("\$1.5 million"))
        assertEquals("one point five million dollars", kokoroText("\$1.5m"))
        assertEquals("two billion dollars", kokoroText("\$2bn"))
        assertEquals("one hundred thousand dollars", kokoroText("\$100k"))
        assertEquals("forty nine dollars and ninety five cents", kokoroText("\$49.95"))
    }

    @Test
    fun decimals_glued_to_units_or_letters_keep_their_point() {
        assertEquals("one point five kilometres", kokoroText("1.5km"))
        assertEquals("two point five kilograms", kokoroText("2.5kg"))
        assertEquals("one point five litres", kokoroText("1.5L"))
        assertEquals("zero point seven five times", kokoroText("0.75x"))
        assertEquals("two point four gigahertz", kokoroText("2.4GHz"))
        assertEquals("Qwen two point five", kokoroText("Qwen2.5"))
        assertEquals("Llama three point one", kokoroText("Llama3.1"))
    }

    @Test
    fun glued_units_and_mixed_tokens_read_naturally() {
        assertEquals("It's five kilometres to gate five eh for flight en zed one two three, and the five gee signal is fine.",
            kokoroText("It's 5km to gate 5A for flight NZ123, and the 5G signal is fine."))
        assertEquals("Qwen three runs on ten eighty p.", kokoroText("Qwen3 runs on 1080p."))
        assertEquals("Watch in seven twenty p.", kokoroText("Watch in 720p."))
        assertEquals("em pee three files, four kay and three dee", kokoroText("mp3 files, 4K and 3D"))
        assertEquals("aitch two oh and bee twelve and four bee", kokoroText("H2O and B12 and 4B"))
    }

    @Test
    fun spelled_letters_use_names_both_engines_read_as_the_letter() {
        assertEquals("five eh", kokoroText("5A"))
        assertEquals("five e", kokoroText("5E"))
        assertEquals("five F", kokoroText("5F"))
        assertEquals("five are", kokoroText("5R"))
        assertEquals("five zed", kokoroText("5Z"))
    }

    @Test
    fun short_unit_suffixes_read_as_units_and_decades_read_as_decades() {
        assertEquals("two hours", kokoroText("2hrs"))
        assertEquals("five minutes", kokoroText("5mins"))
        assertEquals("five kilometres", kokoroText("5kms"))
        assertEquals("five hundred millilitres", kokoroText("500mL"))
        assertEquals("thirty seconds", kokoroText("30sec"))
        assertEquals("one hundred and twenty hertz", kokoroText("120Hz"))
        assertEquals("the nineties", kokoroText("the 90s"))
        assertEquals("the nineties", kokoroText("'90s"))
    }

    @Test
    fun seconds_after_a_number_are_seconds_and_decades_need_the_or_an_apostrophe_or_four_digits() {
        assertEquals("wait thirty seconds", kokoroText("wait 30s"))
        assertEquals("a forty five second clip", kokoroText("a 45s clip"))
        assertEquals("the nineties", kokoroText("the 90s"))
        assertEquals("the eighties", kokoroText("the '80s"))
        assertEquals("nineteen nineties", kokoroText("1990s"))
    }

    @Test
    fun times_and_timer_phrasings() {
        assertEquals("Sunrise seven oh five AM.", kokoroText("Sunrise 7:05 am."))
        assertEquals("Timer set for two minutes thirty seconds.", kokoroText("Timer set for 2 minutes 30 seconds."))
        assertEquals("Meet at eight o clock.", kokoroText("Meet at 8:00."))
        assertEquals("Ready at six forty five pm.", kokoroText("Ready at 6:45 pm."))
        assertEquals("Meeting at three pm.", kokoroText("Meeting at 15:00."))
        assertEquals("Opens at midnight.", kokoroText("Opens at 00:00."))
    }

    @Test
    fun clock_times_read_24_hour_words_when_the_setting_is_24_hour() {
        assertEquals("nineteen thirty", kokoroText("19:30", twentyFourHour = true))
        assertEquals("nineteen hundred", kokoroText("19:00", twentyFourHour = true))
        assertEquals("oh seven oh five", kokoroText("07:05", twentyFourHour = true))
        assertEquals("midnight", kokoroText("00:00", twentyFourHour = true))
        assertEquals("twelve hundred", kokoroText("12:00", twentyFourHour = true))
    }

    @Test
    fun clock_times_read_12_hour_words_when_the_setting_is_12_hour() {
        assertEquals("seven thirty pm", kokoroText("19:30", twentyFourHour = false))
        assertEquals("three pm", kokoroText("15:00", twentyFourHour = false))
        assertEquals("eight o clock", kokoroText("8:00", twentyFourHour = false))
        assertEquals("midnight", kokoroText("00:00", twentyFourHour = false))
    }

    @Test
    fun explicit_am_or_pm_stays_12_hour_in_both_settings() {
        assertEquals("seven oh five AM", kokoroText("7:05 am", twentyFourHour = true))
        assertEquals("seven oh five AM", kokoroText("7:05 am", twentyFourHour = false))
        assertEquals("nine AM", kokoroText("9am", twentyFourHour = true))
        assertEquals("nine AM", kokoroText("9am", twentyFourHour = false))
    }

    @Test
    fun am_is_upper_case_so_both_voices_spell_it_and_pm_stays_lower_case() {
        assertEquals("seven AM", kokoroText("7am", twentyFourHour = false))
        assertEquals("seven pm", kokoroText("7pm", twentyFourHour = false))
    }

    @Test
    fun oh_only_when_the_hour_has_a_written_leading_zero() {
        assertEquals("seven thirty", kokoroText("7:30", twentyFourHour = true))
        assertEquals("oh seven thirty", kokoroText("07:30", twentyFourHour = true))
        assertEquals("seven oh five", kokoroText("7:05", twentyFourHour = true))
    }

    @Test
    fun weekday_before_zero_padded_or_iso_date_is_expanded_to_its_full_name() {
        val slash = kokoroText("Alarm set for Thu 03/12/2026 at 7:30 pm.")
        val iso = kokoroText("Alarm set for Thu 2026-12-03 at 7:30 pm.")
        assertTrue(slash.startsWith("Alarm set for Thursday the third of December"), slash)
        assertTrue(iso.startsWith("Alarm set for Thursday the third of December"), iso)
    }

    @Test
    fun abbreviated_weekday_and_month_dates_are_spelled_out_then_ordinal_read() {
        assertEquals("Friday the fifth of December.", kokoroText("Fri 5 Dec."))
        assertEquals("Monday the twenty third of November:", kokoroText("Mon 23 Nov:"))
        assertEquals("November the twenty third", kokoroText("Nov 23"))
        assertEquals("the first of January", kokoroText("1 Jan"))
    }

    @Test
    fun day_first_dates_read_the_nth_of_month_form_with_the_year() {
        assertEquals("the twenty sixth of November, twenty twenty six", kokoroText("26/11/2026"))
        assertEquals("the thirty first of December, twenty twenty six", kokoroText("31/12/2026"))
        assertEquals("the twelfth of January, twenty twenty six", kokoroText("12/1/2026"))
        assertEquals("the fifth of June, twenty twenty six", kokoroText("05/06/2026"))
        assertEquals("the first of December, twenty twenty six", kokoroText("1/12/2026"))
    }

    @Test
    fun a_slash_date_falls_back_to_month_first_only_when_day_first_is_not_a_date() {
        assertEquals("the twenty first of January, twenty twenty six", kokoroText("1/21/2026"))
    }

    @Test
    fun written_dates_with_a_year_read_the_nth_of_month_form() {
        assertEquals("the twenty seventh of November, twenty twenty six", kokoroText("27 November 2026"))
        assertEquals("the twenty seventh of November, twenty twenty six", kokoroText("November 27, 2026"))
        assertEquals("the twenty seventh of November, twenty twenty six", kokoroText("27 Nov 2026"))
    }

    @Test
    fun money_and_decimals() {
        assertEquals("It costs twelve dollars and seventy five cents.", kokoroText("It costs \$12.75."))
        assertEquals("Wind three point seven five metres per second.", kokoroText("Wind 3.75 m/s."))
        assertEquals("one point five and one point oh", kokoroText("1.50 and 1.0"))
    }

    @Test
    fun iso_dates_and_phone_style_groups() {
        assertEquals("the twenty sixth of November, twenty twenty six", kokoroText("2026-11-26"))
        assertEquals("two oh three, oh six seven eight", kokoroText("203-0678"))
        assertEquals("one three oh oh, five five five, oh one nine", kokoroText("1300 555 019"))
    }

    @Test
    fun nz_phone_numbers_read_digit_by_digit_in_groups_with_oh() {
        assertEquals("oh two one, one two three, four five six seven", kokoroText("021-123-4567"))
        assertEquals("oh eight oh oh, five five five, oh one nine", kokoroText("0800 555 019"))
        assertEquals("oh eight oh oh, five five five, oh one nine", kokoroText("0800-555-019"))
        assertEquals(
            "plus six four, two one, one two three, four five six seven",
            kokoroText("+64 21 123 4567"),
        )
    }

    @Test
    fun emergency_111_reads_one_one_one_and_other_111s_stay_quantities() {
        assertEquals("Ring one one one in an emergency.", kokoroText("Ring 111 in an emergency."))
        assertEquals("Call one one one.", kokoroText("Call 111."))
        assertEquals("Emergency one one one", kokoroText("Emergency 111"))
        assertEquals("one hundred and eleven people", kokoroText("111 people"))
    }

    @Test
    fun every_emergency_number_is_read_digit_by_digit_after_a_call_word() {
        val spoken = mapOf("111" to "one one one", "000" to "zero zero zero", "911" to "nine one one", "112" to "one one two", "999" to "nine nine nine")
        for ((number, words) in spoken) {
            for (verb in listOf("Call", "Ring", "Dial")) assertEquals("$verb $words.", kokoroText("$verb $number."))
            assertEquals("Press call to ring $words.", kokoroText("Press call to ring $number."))
            assertEquals("I couldn't open the phone app. Ring $words yourself.", kokoroText("I couldn't open the phone app. Ring $number yourself."))
        }
    }

    @Test
    fun other_numbers_after_a_call_word_and_quantities_are_not_emergency_numbers() {
        for (text in listOf("Ring 1112.", "911 people", "It cost \$911.", "In 1999 it rained.", "It cost \$999.")) {
            val read = kokoroText(text)
            for (digits in listOf("one one one", "nine one one", "nine nine nine")) assertEquals(false, digits in read, "$text → $read")
        }
        assertEquals("nine hundred and eleven people", kokoroText("911 people"))
        assertEquals("In nineteen ninety nine it rained.", kokoroText("In 1999 it rained."))
    }

    @Test
    fun output_has_no_digits_or_phonemiser_symbols_for_the_covered_forms() {
        val inputs = listOf(
            "Mon 23 Nov: 27°C, 92% rain, 1999, 7:05 am, \$3.50, 2 500 ml",
            "Founded in 1999, renamed in 2005, a band from the 1990s, from 2020 to 2026.",
            "The stadium holds 15,000 people and cost \$1,200,000.50.",
            "1,000,000 people, 1,000.50 litres, \$12.345, NZ\$20, -\$5, −5 degrees",
            "Booked for 2026-11-26, about 3-5 days away, 5–10 km.",
            "Booked for 26/11/2026 and 12/1/2026, and 27 November 2026.",
            "It's 5km to gate 5A for flight NZ123, the 5G signal and 4K and 3D.",
            "Qwen3 runs on 1080p, 720p, mp3 files, H2O, B12, 4B, 2.4GHz, Qwen2.5.",
            "Version 1.2.3 and 10.0.1 and \$1.5 million and \$2bn and \$100k.",
            "Ring 111 or call 0800 555 019, or +64 21 123 4567, or 021-123-4567.",
            "Booked for 1300 555 019, 203-0678, 2hrs, 5mins, 120Hz and 1.5km.",
            "12345678901234567890123 and 99999999999999999999 people.",
        )
        val symbol = Regex("""[/+#€£]|\S[-–−:]\S""")
        inputs.forEach { input ->
            val spoken = kokoroText(input)
            assertEquals(false, spoken.any { it.isDigit() }, "$input → $spoken")
            assertEquals(false, symbol.containsMatchIn(spoken), "$input → $spoken")
        }
    }

    @Test
    fun numbers_next_to_a_code_word_read_digit_by_digit() {
        assertEquals("My pin is two oh one nine.", kokoroText("My PIN is 2019."))
        assertEquals("The code is four four one seven.", kokoroText("The code is 4417."))
        assertEquals("four four one seven is the code.", kokoroText("4417 is the code."))
        assertEquals("Your locker combination is oh oh four two.", kokoroText("Your locker combination is 0042."))
        assertEquals("order number four four one seven", kokoroText("order number 4417"))
        assertEquals("The password is nine nine oh oh.", kokoroText("The password is 9900."))
        assertEquals("Your booking reference is one two three four five six.", kokoroText("Your booking reference is 123456."))
        assertEquals("the extension is two oh four", kokoroText("the extension is 204"))
    }

    @Test
    fun mixed_tokens_read_digit_by_digit_only_with_a_code_word() {
        assertEquals("Kiwi-two thousand and twenty four!", kokoroText("Kiwi-2024!"))
        assertEquals("The code is Kiwi-two oh two four!", kokoroText("The code is Kiwi-2024!"))
    }

    @Test
    fun long_digit_runs_without_separators_read_digit_by_digit_unless_an_amount() {
        assertEquals(
            "four oh oh oh one two three four five six seven eight nine oh one two",
            kokoroText("4000123456789012"),
        )
        assertEquals("twelve thousand three hundred and forty five people", kokoroText("12345 people"))
    }

    @Test
    fun years_amounts_decimals_minus_and_plain_quantities_keep_their_readings() {
        assertEquals("She moved in twenty twenty seven.", kokoroText("She moved in 2027."))
        assertEquals("born in nineteen ninety", kokoroText("born in 1990"))
        assertEquals("one thousand four hundred and seventy five dollars", kokoroText("\$1,475"))
        assertEquals("one thousand four hundred and seventy five people", kokoroText("1,475 people"))
        assertEquals("sixteen point six", kokoroText("16.6"))
        assertEquals("It is minus five today.", kokoroText("It is -5 today."))
        assertEquals("There are three people with an account.", kokoroText("There are 3 people with an account."))
    }

    @Test
    fun year_shaped_codes_read_digit_by_digit_next_to_a_code_word() {
        assertEquals("Your locker one four seven five is free.", kokoroText("Your locker 1475 is free."))
        assertEquals("one four seven five is my locker code.", kokoroText("1475 is my locker code."))
        assertEquals("a combination of one nine nine nine.", kokoroText("a combination of 1999."))
        assertEquals("My pin is two oh one nine.", kokoroText("My PIN is 2019."))
    }

    @Test
    fun year_shaped_words_after_a_code_word_or_a_year_cue_stay_years() {
        assertEquals("Your twenty twenty three account summary.", kokoroText("Your 2023 account summary."))
        assertEquals("booking for twenty twenty six has been confirmed.", kokoroText("booking for 2026 has been confirmed."))
        assertEquals("She moved in twenty twenty seven.", kokoroText("She moved in 2027."))
    }

    @Test
    fun quantities_after_a_code_word_stay_cardinal() {
        assertEquals("The password is twelve characters long.", kokoroText("The password is 12 characters long."))
        assertEquals("Your account is twelve months old.", kokoroText("Your account is 12 months old."))
        assertEquals("an extension of fourteen days", kokoroText("an extension of 14 days"))
        assertEquals("The account for twenty five people", kokoroText("The account for 25 people"))
    }

    @Test
    fun long_quantities_stay_cardinal_but_seven_digit_runs_read_digit_by_digit() {
        assertEquals("I took ten thousand steps.", kokoroText("I took 10000 steps."))
        assertEquals("There were fifty thousand fans.", kokoroText("There were 50000 fans."))
        assertEquals("It cost about twelve thousand three hundred and forty five.", kokoroText("It cost about 12345."))
        assertEquals("The number is one two three four five.", kokoroText("The number is 12345."))
        assertEquals("It is worth twelve thousand three hundred and forty five.", kokoroText("It is worth 12345."))
        assertEquals("It paid twelve thousand three hundred and forty five NZD.", kokoroText("It paid 12345 NZD."))
        assertEquals("There are fifteen thousand lines of code.", kokoroText("There are 15000 lines of code."))
        assertEquals("The number is one two three four five six seven.", kokoroText("The number is 1234567."))
    }

    @Test
    fun function_words_after_a_code_number_do_not_make_it_a_quantity() {
        assertEquals(
            "Your pin is four four one seven but you can change it.",
            kokoroText("Your PIN is 4417 but you can change it."),
        )
        assertEquals("The code is four four one seven for the gym.", kokoroText("The code is 4417 for the gym."))
        assertEquals("Your pin is four four one seven so keep it safe.", kokoroText("Your PIN is 4417 so keep it safe."))
    }

    @Test
    fun amount_nouns_between_a_code_word_and_its_verb_block_the_code_reading() {
        assertEquals("Your account balance is two hundred and fifty.", kokoroText("Your account balance is 250."))
        assertEquals("The booking total is four hundred and fifty.", kokoroText("The booking total is 450."))
        assertEquals("the price is one hundred and twenty", kokoroText("the price is 120"))
        assertEquals(
            "Your order number is ready and the total is eighty nine.",
            kokoroText("Your order number is ready and the total is 89."),
        )
    }

    @Test
    fun codes_do_not_cross_a_sentence_end() {
        assertEquals(
            "Check your account. two thousand and twenty five brings new rules.",
            kokoroText("Check your account. 2025 brings new rules."),
        )
    }

    @Test
    fun a_code_is_still_found_after_a_longer_phrase_before_its_number() {
        assertEquals("The test code for locker seven is one four seven five.", kokoroText("The test code for locker 7 is 1475."))
    }

    @Test
    fun two_linking_words_keep_the_code_context_and_a_hyphenated_run_stays_cardinal() {
        assertEquals("The code is my four four one seven.", kokoroText("The code is my 4417."))
        assertEquals("Kiwi-twenty thousand two hundred and forty five.", kokoroText("Kiwi-20245."))
    }

    @Test
    fun very_long_digit_runs_are_read_digit_by_digit_without_overflow() {
        assertEquals(
            "one two three four five six seven eight nine oh one two three four five six seven eight nine oh one two three",
            kokoroText("12345678901234567890123"),
        )
    }

    @Test
    fun fractions_and_ratios_read_as_words() {
        assertEquals("half a cup", kokoroText("1/2 cup"))
        assertEquals("three quarters", kokoroText("3/4"))
        assertEquals("three quarters of a cup", kokoroText("3/4 cup"))
        assertEquals("a quarter of a cup", kokoroText("1/4 cup"))
        assertEquals("twenty four seven", kokoroText("24/7"))
        assertEquals("sixteen by nine", kokoroText("16:9"))
        assertEquals("four out of five stars", kokoroText("4/5 stars"))
    }

    @Test
    fun money_symbols_and_scale_words_read_naturally() {
        assertEquals("five dollars a month", kokoroText("\$5/month"))
        assertEquals("thirty euros", kokoroText("€30"))
        assertEquals("four pounds and twenty pence", kokoroText("£4.20"))
        assertEquals("one thousand yen", kokoroText("¥1000"))
        assertEquals("ninety nine cents", kokoroText("\$0.99"))
        assertEquals("one point five billion dollars", kokoroText("\$1.5 billion dollars"))
        assertEquals("minus five dollars", kokoroText("\$-5"))
    }

    @Test
    fun durations_time_ranges_and_spaced_ranges() {
        assertEquals("one hour, thirty minutes and forty five seconds", kokoroText("1:30:45"))
        assertEquals("ten thirty to eleven thirty", kokoroText("10:30–11:30"))
        assertEquals("nine AM to five pm", kokoroText("9am-5pm"))
        assertEquals("eighteen to twenty two degrees", kokoroText("18 – 22°C"))
    }

    @Test
    fun clock_ranges_read_with_the_single_time_rules_for_each_setting() {
        assertEquals("nineteen hundred to twenty one hundred", kokoroText("19:00-21:00", twentyFourHour = true))
        assertEquals("nineteen thirty to twenty one fifteen", kokoroText("19:30-21:15", twentyFourHour = true))
        assertEquals("oh seven hundred to oh nine hundred", kokoroText("07:00-09:00", twentyFourHour = true))
        assertEquals("seven pm to nine pm", kokoroText("19:00-21:00", twentyFourHour = false))
        assertEquals("seven thirty pm to nine fifteen pm", kokoroText("19:30-21:15", twentyFourHour = false))
        assertEquals("nine AM to five pm", kokoroText("9:00-17:00", twentyFourHour = false))
        assertEquals("eleven AM to one pm", kokoroText("11:00-13:00", twentyFourHour = false))
    }

    @Test
    fun colonless_right_end_is_not_a_24_hour_cue_in_12_hour_mode() {
        assertEquals("John three sixteen to eighteen", kokoroText("John 3:16-18", twentyFourHour = false))
        assertEquals("eight thirty to fourteen", kokoroText("8:30-14", twentyFourHour = false))
        assertEquals("won three thirty to twenty one final", kokoroText("won 3:30-21 final", twentyFourHour = false))
    }

    @Test
    fun clock_ranges_with_am_or_pm_stay_12_hour_in_both_settings() {
        assertEquals("nine AM to five pm", kokoroText("9am-5pm", twentyFourHour = true))
        assertEquals("nine thirty AM to five fifteen pm", kokoroText("9:30am-5:15pm", twentyFourHour = true))
        assertEquals("nine thirty AM to five fifteen pm", kokoroText("9:30am-5:15pm", twentyFourHour = false))
    }

    @Test
    fun number_ranges_without_a_time_cue_are_not_read_as_times_in_either_setting() {
        assertEquals("five to ten kilometres", kokoroText("5-10 km", twentyFourHour = true))
        assertEquals("nineteen to twenty one people", kokoroText("19-21 people", twentyFourHour = true))
        assertEquals("nineteen to twenty one people", kokoroText("19-21 people", twentyFourHour = false))
        assertEquals("three to four a month", kokoroText("3-4 a month", twentyFourHour = true))
        assertEquals("three to four a month", kokoroText("3-4 a month", twentyFourHour = false))
        assertEquals("one to two a meal", kokoroText("1-2 a meal", twentyFourHour = true))
        assertEquals("one to two a meal", kokoroText("1-2 a meal", twentyFourHour = false))
        assertEquals("five to ten a minute", kokoroText("5-10 a minute", twentyFourHour = true))
        assertEquals("five to ten a minute", kokoroText("5-10 a minute", twentyFourHour = false))
    }

    @Test
    fun spaced_units_read_in_full_and_a_number_adjective_takes_the_singular() {
        assertEquals("five kilometres", kokoroText("5 km"))
        assertEquals("ten minutes", kokoroText("10 min"))
        assertEquals("five kilohertz", kokoroText("5 kHz"))
        assertEquals("one minute", kokoroText("1 min"))
        assertEquals("wait thirty seconds", kokoroText("wait 30s"))
    }

    @Test
    fun hash_plus_greater_than_and_equals_read_as_words() {
        assertEquals("number one", kokoroText("#1"))
        assertEquals("plus five percent", kokoroText("+5%"))
        assertEquals("plus three degrees", kokoroText("+3°C"))
        assertEquals("two plus two equals four", kokoroText("2+2=4"))
        assertEquals("three or more people", kokoroText("3+ people"))
        assertEquals("more than five", kokoroText(">5"))
        assertEquals("minus five", kokoroText("--5"))
    }

    @Test
    fun slash_dates_without_a_year_or_with_a_two_digit_year_read_as_dates() {
        assertEquals("the twenty sixth of November", kokoroText("26/11"))
        assertEquals("the first of February, twenty twenty six", kokoroText("1/2/26"))
        assertEquals("Due the first of February, twenty twenty six", kokoroText("Due 1/2/26"))
    }

    @Test
    fun a_year_before_was_or_is_reads_as_a_year() {
        assertEquals("nineteen ninety nine was a great year", kokoroText("1999 was a great year"))
        assertEquals("one thousand three hundred people were there", kokoroText("1300 people were there"))
    }

    @Test
    fun nz_phone_forms_with_hyphens_and_a_bracketed_area_code() {
        assertEquals("plus six four, two one, one two three, four five six seven", kokoroText("+64-21-123-4567"))
        assertEquals("oh nine, one two three, four five six seven", kokoroText("(09) 123 4567"))
    }

    @Test
    fun dotted_versions_read_with_version_and_point() {
        assertEquals("version one point two point three", kokoroText("v1.2.3"))
    }

    @Test
    fun flat_numbers_with_a_slash_read_as_flat_and_number() {
        assertEquals("flat three, forty five", kokoroText("Flat 3/45"))
    }

    @Test
    fun new_forms_leave_no_digits_or_symbols() {
        val inputs = listOf(
            "1/2 cup, 3/4, 24/7, 16:9, 4/5 stars, Flat 3/45.",
            "\$5/month, €30, £4.20, ¥1000, \$0.99, \$1.5 billion dollars, \$-5, --5.",
            "1:30:45, 10:30–11:30, 9am-5pm, 18 – 22°C, 5 km, 10 min, 5 kHz, 5–10 km.",
            "a 45s clip, #1, +5%, +3°C, 2+2=4, 3+ people, >5, 26/11, 1/2/26, v1.2.3.",
            "+64-21-123-4567, (09) 123 4567, 1999 was a great year.",
        )
        val symbol = Regex("""[/+#€£¥<>=]|\S[-–−:]\S""")
        inputs.forEach { input ->
            val spoken = kokoroText(input)
            assertEquals(false, spoken.any { it.isDigit() }, "$input → $spoken")
            assertEquals(false, symbol.containsMatchIn(spoken), "$input → $spoken")
        }
    }

    @Test
    fun superscript_and_subscript_digits_pass_through_without_throwing() {
        assertEquals("fifty m²", kokoroText("50 m²"))
        assertEquals("CO₂", kokoroText("CO₂"))
        assertEquals("H₂O", kokoroText("H₂O"))
        assertEquals("E=mc²", kokoroText("E=mc²"))
        assertEquals("x²", kokoroText("x²"))
    }

    @Test
    fun expand_digits_skips_non_ascii_digits_instead_of_indexing_them() {
        assertEquals("one", EnglishSpeechTextNormaliser.expandDigits("1²"))
        assertEquals("oh", EnglishSpeechTextNormaliser.expandDigits("0₁"))
    }

    @Test
    fun fractions_read_as_fractions_or_out_of_never_as_misreads() {
        assertEquals("three quarters done", kokoroText("3/4 done"))
        assertEquals("four out of four tests passed", kokoroText("4/4 tests passed"))
        assertEquals("ten out of ten", kokoroText("10/10"))
        assertEquals("Do half now", kokoroText("Do 1/2 now"))
        assertEquals("half an hour", kokoroText("1/2 hour"))
        assertEquals("half an hour", kokoroText("1/2 an hour"))
        assertEquals("an eighth of a teaspoon", kokoroText("1/8 teaspoon"))
        assertEquals("fifty fifty", kokoroText("50/50"))
        assertEquals("nine eleven", kokoroText("9/11"))
    }

    @Test
    fun sequence_positions_read_as_n_of_m() {
        assertEquals("Step two of four", kokoroText("Step 2/4"))
        assertEquals("page one of three", kokoroText("page 1/3"))
        assertEquals("Score seven of ten", kokoroText("Score 7/10"))
        assertEquals("Score ten of ten", kokoroText("Score 10/10"))
    }

    @Test
    fun day_first_dates_after_a_date_cue_read_as_dates_not_fractions() {
        assertEquals("Appointment on the fifth of December", kokoroText("Appointment on 5/12"))
        assertEquals("Due the fifth of December", kokoroText("Due 5/12"))
        assertEquals("from the third of April to the tenth of April", kokoroText("from 3/4 to 10/4"))
        assertEquals("Monday the third of April", kokoroText("Monday 3/4"))
    }

    @Test
    fun nz_street_and_flat_addresses_read_as_house_numbers() {
        assertEquals("three, forty five Queen Street", kokoroText("3/45 Queen Street"))
        assertEquals("two, ten Ponsonby Road", kokoroText("2/10 Ponsonby Road"))
        assertEquals("unit three, forty five", kokoroText("Unit 3/45"))
        assertEquals("apt two, ten", kokoroText("Apt 2/10"))
    }

    @Test
    fun article_check_matches_whole_words_only() {
        assertEquals("Japan five kilometres away", kokoroText("Japan 5 km away"))
        assertEquals("Logan ten minutes drive", kokoroText("Logan 10 min drive"))
        assertEquals("the five kilometre walk", kokoroText("the 5 km walk"))
    }

    @Test
    fun clock_times_with_seconds_after_at_read_as_clock_times() {
        assertEquals("Starts at two thirty pm", kokoroText("Starts at 14:30:00"))
        assertEquals("Run time one hour and thirty minutes", kokoroText("Run time 1:30:00"))
    }

    @Test
    fun plus_and_times_forms_read_in_nz_English() {
        assertEquals("eighteen plus only", kokoroText("18+ only"))
        assertEquals("eighteen plus", kokoroText("18+"))
        assertEquals("three or more people", kokoroText("3+ people"))
        assertEquals("four by four ute", kokoroText("4x4 ute"))
    }

    @Test
    fun slash_numbers_after_a_cue_or_before_a_measure_word_read_as_fractions_not_dates() {
        assertEquals("Reduce the sauce by half", kokoroText("Reduce the sauce by 1/2"))
        assertEquals("Reduce by a third before serving", kokoroText("Reduce by 1/3 before serving"))
        assertEquals("after half an hour add salt", kokoroText("after 1/2 hour add salt"))
        assertEquals("after half an hour", kokoroText("after 1/2 an hour"))
        assertEquals("Use from half to three quarters of a cup of water", kokoroText("Use from 1/2 to 3/4 cup of water"))
        assertEquals("Between a third and half of users", kokoroText("Between 1/3 and 1/2 of users"))
        assertEquals("Fill until half full", kokoroText("Fill until 1/2 full"))
        assertEquals("Microwave on half power", kokoroText("Microwave on 1/2 power"))
        assertEquals("After a quarter of the year", kokoroText("After 1/4 of the year"))
        assertEquals("Set half a cup aside", kokoroText("Set 1/2 cup aside"))
        assertEquals("part half a cup water", kokoroText("part 1/2 cup water"))
        assertEquals("level half a teaspoon", kokoroText("level 1/2 teaspoon"))
    }

    @Test
    fun slash_numbers_after_a_cue_followed_by_the_or_a_read_as_dates() {
        assertEquals("On the fifth of December the team meets", kokoroText("On 5/12 the team meets"))
        assertEquals("Monday the third of April the shop opens late", kokoroText("Monday 3/4 the shop opens late"))
        assertEquals("Friday the sixth of August a new store opens", kokoroText("Friday 6/8 a new store opens"))
    }

    @Test
    fun mixed_numbers_read_as_a_whole_and_a_fraction() {
        assertEquals("Add one and a half cups flour", kokoroText("Add 1 1/2 cups flour"))
        assertEquals("two and a quarter tsp yeast", kokoroText("2 1/4 tsp yeast"))
        assertEquals("one and a half hours", kokoroText("1 1/2 hours"))
    }

    @Test
    fun tenths_for_ratings_read_out_of_ten() {
        assertEquals("Rated seven out of ten", kokoroText("Rated 7/10"))
        assertEquals("I'd give it eight out of ten", kokoroText("I'd give it 8/10"))
        assertEquals("nine out of ten dentists agree", kokoroText("9/10 dentists agree"))
    }

    @Test
    fun apt_with_a_dot_reads_as_a_flat_address() {
        assertEquals("apt two, ten", kokoroText("Apt. 2/10"))
    }

    @Test
    fun pixel_sizes_read_as_two_dimensions_joined_by_by() {
        assertEquals("nineteen twenty by ten eighty", kokoroText("1920x1080"))
    }

    @Test
    fun euro_and_pound_amounts_with_a_scale_suffix_read_the_scale() {
        assertEquals("two billion euros", kokoroText("€2bn"))
        assertEquals("three thousand pounds", kokoroText("£3k"))
        assertEquals("one point five million euros", kokoroText("€1.5m"))
    }

    @Test
    fun unit_after_an_article_stays_singular_across_a_range_and_the_needs_a_following_word() {
        assertEquals("A five to ten kilometre ride.", kokoroText("A 5–10 km ride."))
        assertEquals("five to ten kilometres", kokoroText("5–10 km"))
        assertEquals("I ran the ten kilometres.", kokoroText("I ran the 10 km."))
        assertEquals("the five kilometre walk", kokoroText("the 5 km walk"))
        assertEquals("the ten kilometres of road", kokoroText("the 10 km of road"))
        assertEquals("the ten kilometres to Wellington", kokoroText("the 10 km to Wellington"))
        assertEquals("Did you do the five kilometres and the ten kilometres?", kokoroText("Did you do the 5 km and the 10 km?"))
    }

    @Test
    fun integer_words_returns_non_ascii_digits_unchanged_instead_of_dropping_them() {
        assertEquals("\u0663", EnglishSpeechTextNormaliser.integerWords("\u0663"))
        assertEquals("\uFF13", EnglishSpeechTextNormaliser.integerWords("\uFF13"))
        assertEquals("", EnglishSpeechTextNormaliser.integerWords(""))
    }

    @Test
    fun pin_is_read_as_the_word_on_the_kokoro_lane() {
        val spoken = kokoroText("Your PIN is 0042.")
        assertTrue(spoken.startsWith("Your pin is "), spoken)
        assertFalse(spoken.contains("pee"), spoken)
        assertEquals("Your pins are safe.", kokoroText("Your PINs are safe."))
        assertEquals("Enter your pin.", kokoroText("Enter your pin."))
        assertEquals("Pin codes are set.", kokoroText("Pin codes are set."))
    }
}
