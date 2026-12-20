package com.kernel.ai.core.skills

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDateTime
import java.util.stream.Stream

/**
 * Tier 2 Fast Intent Pipeline — comprehensive intent routing test suite.
 *
 * Tests three tiers:
 *   1. Regex match (instant, deterministic)
 *   2. Classifier match (BERT-tiny mock, fuzzy)
 *   3. E4B fallthrough (complex/ambiguous)
 *
 * Run with: ./gradlew :core:skills:test --tests "*.QuickIntentRouterTest"
 *
 * The test report at the end summarizes coverage across all phrasings,
 * showing where each input was routed and flagging gaps.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class QuickIntentRouterTest {

    private lateinit var regexOnlyRouter: QuickIntentRouter
    private lateinit var hybridRouter: QuickIntentRouter

    // ── Mock classifier simulating BERT-tiny via keyword similarity ───────────

    /**
     * Keyword-overlap classifier that simulates BERT-tiny zero-shot behaviour.
     * Each intent has canonical phrases; we compute Jaccard similarity on word sets.
     * This is NOT production code — it's a stand-in until real BERT-tiny is integrated.
     */
    class KeywordClassifier : QuickIntentRouter.IntentClassifier {
        private val intentPhrases = mapOf(
            "toggle_flashlight_on" to listOf(
                "turn on the torch", "flashlight on", "switch on the light",
                "can you turn the flashlight on", "i need light", "light up",
                "torch please", "flash on", "illuminate",
            ),
            "toggle_flashlight_off" to listOf(
                "turn off the torch", "flashlight off", "switch off the light",
                "kill the light", "torch off", "lights out", "dark mode",
            ),
            "set_alarm" to listOf(
                "create an alarm", "wake me up", "alarm for", "set alarm",
                "reminder to wake up", "morning alarm", "alarm at",
            ),
            "set_timer" to listOf(
                "set a timer", "start a countdown", "timer for", "countdown",
                "start timer", "time me for", "count down",
            ),
            "start_stopwatch" to listOf(
                "start the stopwatch", "begin stopwatch", "launch stopwatch",
            ),
            "pause_stopwatch" to listOf(
                "pause the stopwatch", "stop the stopwatch",
            ),
            "resume_stopwatch" to listOf(
                "resume the stopwatch", "continue stopwatch",
            ),
            "lap_stopwatch" to listOf(
                "record lap", "lap stopwatch", "split the stopwatch",
            ),
            "reset_stopwatch" to listOf(
                "reset stopwatch", "clear the stopwatch",
            ),
            "get_stopwatch_status" to listOf(
                "stopwatch status", "what's my stopwatch status", "how long has the stopwatch been running",
            ),

            "toggle_dnd_on" to listOf(
                "do not disturb", "silent mode", "quiet mode", "mute notifications",
                "dnd on", "silence my phone", "go quiet", "no notifications",
            ),
            "toggle_dnd_off" to listOf(
                "turn off do not disturb", "disable silent mode", "unmute",
                "dnd off", "notifications back on", "stop quiet mode",
            ),
            "get_battery" to listOf(
                "battery level", "how much battery", "battery percentage",
                "charge level", "power remaining", "battery status", "how much charge",
            ),
            "get_time" to listOf(
                "what time is it", "current time", "what's the time",
                "what date is it", "what day is it", "tell me the time",
            ),
            "set_volume" to listOf(
                "set volume to 50", "volume 7", "turn volume up", "volume at 60",
                "increase volume", "lower the volume",
            ),
            "toggle_wifi" to listOf(
                "turn on wifi", "wifi off", "enable wireless", "disable wifi", "switch wifi on",
            ),
            "toggle_bluetooth" to listOf(
                "turn on bluetooth", "bluetooth off", "enable bt", "disable bt",
            ),
            "toggle_airplane_mode" to listOf(
                "airplane mode on", "turn on flight mode", "turn on airplane mode",
                "airplane mode off",
            ),
            "toggle_hotspot" to listOf(
                "start the hotspot", "enable hotspot", "mobile hotspot on", "hotspot off",
                "tethering on",
            ),
            "play_plex" to listOf(
                "play on plex", "watch on plex", "plex breaking bad", "stream plex",
            ),
            "play_media_album" to listOf(
                "play album", "play the album", "album by artist", "play dark side of the moon",
            ),
            "play_media_playlist" to listOf(
                "play playlist", "my workout playlist", "play chill vibes playlist",
            ),
            "play_media" to listOf(
                "play music", "play a song", "play thriller", "play bohemian rhapsody",
            ),
            "navigate_to" to listOf(
                "navigate to", "directions to", "take me to", "drive to work",
                "get me to the airport",
            ),
            "find_nearby" to listOf(
                "find cafes nearby", "near me", "close by", "find something near me",
            ),
            "make_call" to listOf(
                "call mum", "ring dad", "phone the office", "dial sarah", "call john",
            ),
            "add_to_list" to listOf(
                "add to shopping list", "add milk to list", "shopping list", "add to my list",
            ),
            "smart_home_on" to listOf(
                "turn on bedroom light", "switch on the fan", "turn on the TV",
                "turn on living room lights",
            ),
            "smart_home_off" to listOf(
                "turn off bedroom TV", "switch off the fan", "turn off all lights",
            ),
        )

        override fun classify(input: String): QuickIntentRouter.IntentClassifier.Classification? {
            val inputWords = input.lowercase().split(Regex("""\W+""")).filter { it.length > 1 }.toSet()
            var bestIntent: String? = null
            var bestScore = 0f

            for ((intent, phrases) in intentPhrases) {
                for (phrase in phrases) {
                    val phraseWords = phrase.lowercase().split(Regex("""\W+""")).filter { it.length > 1 }.toSet()
                    val intersection = inputWords.intersect(phraseWords).size.toFloat()
                    val union = inputWords.union(phraseWords).size.toFloat()
                    val jaccard = if (union > 0) intersection / union else 0f

                    // Boost exact substring matches
                    val containsBoost = if (input.lowercase().contains(phrase)) 0.3f else 0f
                    val score = (jaccard + containsBoost).coerceAtMost(1.0f)

                    if (score > bestScore) {
                        bestScore = score
                        bestIntent = intent
                    }
                }
            }

            return if (bestIntent != null && bestScore > 0.2f) {
                QuickIntentRouter.IntentClassifier.Classification(bestIntent, bestScore)
            } else null
        }
    }

    @BeforeEach
    fun setup() {
        regexOnlyRouter = QuickIntentRouter()
        hybridRouter = QuickIntentRouter(
            classifier = KeywordClassifier(),
            similarityThreshold = 0.5f, // Lower for keyword mock (real BERT would use 0.85)
        )
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // FLASHLIGHT TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Flashlight ON")
    inner class FlashlightOn {

        @ParameterizedTest(name = "Regex: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#flashlightOnRegexPhrases")
        fun `should match via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "toggle_flashlight_on", input)
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#flashlightOnClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val regexResult = regexOnlyRouter.route(input)
            val hybridResult = hybridRouter.route(input)

            // Should NOT match regex
            assertFallThrough(regexResult, input)
            // SHOULD match classifier
            assertClassifierOrFallthrough(hybridResult, "toggle_flashlight_on", input)
        }
    }

    @Nested
    @DisplayName("Flashlight OFF")
    inner class FlashlightOff {

        @ParameterizedTest(name = "Regex: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#flashlightOffRegexPhrases")
        fun `should match via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "toggle_flashlight_off", input)
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#flashlightOffClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val regexResult = regexOnlyRouter.route(input)
            val hybridResult = hybridRouter.route(input)
            assertFallThrough(regexResult, input)
            assertClassifierOrFallthrough(hybridResult, "toggle_flashlight_off", input)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // ALARM TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Set Alarm")
    inner class SetAlarm {

        @ParameterizedTest(name = "Regex: \"{0}\" → hours={1}, minutes={2}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#alarmRegexPhrases")
        fun `should match via regex with correct params`(
            input: String,
            expectedHours: String,
            expectedMinutes: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "set_alarm", input)

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedHours, intent.params["hours"], "hours for '$input'")
            assertEquals(expectedMinutes, intent.params["minutes"], "minutes for '$input'")
        }

        @ParameterizedTest(name = "Regex+day: \"{0}\" → hours={1}, minutes={2}, day={3}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#alarmWithDayRegexPhrases")
        fun `should match via regex with correct params and day`(
            input: String,
            expectedHours: String,
            expectedMinutes: String,
            expectedDay: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "set_alarm", input)

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedHours, intent.params["hours"], "hours for '$input'")
            assertEquals(expectedMinutes, intent.params["minutes"], "minutes for '$input'")
            assertEquals(expectedDay, intent.params["day"], "day for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#alarmClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val regexResult = regexOnlyRouter.route(input)
            val hybridResult = hybridRouter.route(input)
            assertFallThrough(regexResult, input)
            assertClassifierOrFallthrough(hybridResult, "set_alarm", input)
        }

        @ParameterizedTest(name = "NeedsSlot: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#setAlarmNeedsSlotPhrases")
        fun `should return NeedsSlot for bare alarm phrases missing time`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("set_alarm", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals("time", needsSlot.missingSlot.name, "missing slot for '$input'")
        }

        @Test
        fun `should recover flattened thirty alarm times`() {
            val result = regexOnlyRouter.route("set an alarm for 37am")
            assertRegexMatch(result, "set_alarm", "set an alarm for 37am")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("7", intent.params["hours"])
            assertEquals("30", intent.params["minutes"])
            assertEquals("7:30", intent.params["time"])
        }

        @Test
        fun `should parse dotted meridiem alarm times`() {
            val result = regexOnlyRouter.route("set an alarm for 10:00 a.m.")
            assertRegexMatch(result, "set_alarm", "set an alarm for 10:00 a.m.")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("10", intent.params["hours"])
            assertEquals("0", intent.params["minutes"])
            assertEquals("10:00", intent.params["time"])
        }

        @Test
        fun `should recover split minute alarm times`() {
            val result = regexOnlyRouter.route("set an alarm for 8:6:30 p.m.")
            assertRegexMatch(result, "set_alarm", "set an alarm for 8:6:30 p.m.")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("20", intent.params["hours"])
            assertEquals("36", intent.params["minutes"])
            assertEquals("20:36", intent.params["time"])
        }

        @Test
        fun `should parse dotted meridiem alarm times without the final dot`() {
            val result = regexOnlyRouter.route("set an alarm for 7 p.m")
            assertRegexMatch(result, "set_alarm", "set an alarm for 7 p.m")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("19", intent.params["hours"])
            assertEquals("0", intent.params["minutes"])
            assertEquals("19:00", intent.params["time"])
        }

        @Test
        fun `should recover split minute alarm times without the final dot`() {
            val result = regexOnlyRouter.route("set an alarm for 8:6:30 p.m")
            assertRegexMatch(result, "set_alarm", "set an alarm for 8:6:30 p.m")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("20", intent.params["hours"])
            assertEquals("36", intent.params["minutes"])
            assertEquals("20:36", intent.params["time"])
        }

        @Test
        fun `should match alarm phrases with day before preposition`() {
            val result = regexOnlyRouter.route("set an alarm tomorrow for 7:30 a.m. called rugby")
            assertRegexMatch(result, "set_alarm", "set an alarm tomorrow for 7:30 a.m. called rugby")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("7", intent.params["hours"])
            assertEquals("30", intent.params["minutes"])
            assertEquals("tomorrow", intent.params["day"])
            assertEquals("rugby", intent.params["label"])
        }

        @Test
        fun `should infer alarm label before tomorrow time phrase`() {
            val result = regexOnlyRouter.route("set an alarm for the gym tomorrow at 5:00 a.m.")
            assertRegexMatch(result, "set_alarm", "set an alarm for the gym tomorrow at 5:00 a.m.")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("5", intent.params["hours"])
            assertEquals("0", intent.params["minutes"])
            assertEquals("5:00", intent.params["time"])
            assertEquals("tomorrow", intent.params["day"])
            assertEquals("gym", intent.params["label"])
        }

        @ParameterizedTest(name = "No inferred label: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#alarmPhrasesWithoutLabels")
        fun `should not infer alarm labels from time or date phrases`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "set_alarm", input)
            assertFalse(
                (result as QuickIntentRouter.RouteResult.RegexMatch).intent.params.containsKey("label"),
                "Expected no alarm label for '$input'",
            )
        }

        @ParameterizedTest(name = "Alarm label: \"{0}\" → {1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#alarmPhrasesWithLabels")
        fun `should preserve named and purpose alarm labels`(input: String, expectedLabel: String) {
            val result = regexOnlyRouter.route(input)
            val intent = when (result) {
                is QuickIntentRouter.RouteResult.RegexMatch -> result.intent
                is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent
                else -> error("Expected set_alarm for '$input', got $result")
            }
            assertEquals("set_alarm", intent.intentName)
            assertEquals(expectedLabel, intent.params["label"], "label for '$input'")
        }

        @ParameterizedTest(name = "Weekday in purpose is not a date: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#alarmPhrasesWithWeekdayLabels")
        fun `should not extract weekdays from purpose labels`(input: String, expectedLabel: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "set_alarm", input)

            val params = (result as QuickIntentRouter.RouteResult.RegexMatch).intent.params
            assertEquals(expectedLabel, params["label"])
            assertFalse(params.containsKey("day"), "Expected no alarm day from purpose '$input'")
        }

        @Test
        fun `should recover compact alarm times`() {
            val result = regexOnlyRouter.route("set an alarm for 730am")
            assertRegexMatch(result, "set_alarm", "set an alarm for 730am")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("7", intent.params["hours"])
            assertEquals("30", intent.params["minutes"])
            assertEquals("7:30", intent.params["time"])
        }

        @Test
        fun `should recover flattened oclock alarm times`() {
            val result = regexOnlyRouter.route("set an alarm for 80'clock")
            val needs = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("set_alarm", needs.intent.intentName)
            assertEquals("08:00", needs.intent.params["bare_time"])
        }

        @Test
        fun `should parse named alarm with recovered to 30 time`() {
            val result = regexOnlyRouter.route("set an alarm for to 30 called dentist")
            val needs = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("set_alarm", needs.intent.intentName)
            assertEquals("02:30", needs.intent.params["bare_time"])
            assertEquals("dentist", needs.intent.params["label"])
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // TIMER TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Set Timer")
    inner class SetTimer {

        @ParameterizedTest(name = "Regex: \"{0}\" → {1}s")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#timerRegexPhrases")
        fun `should match via regex with correct duration`(
            input: String,
            expectedSeconds: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "set_timer", input)

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedSeconds, intent.params["duration_seconds"], "seconds for '$input'")
        }

        @ParameterizedTest(name = "Regex+label: \"{0}\" → {1}s, label={2}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#timerWithLabelRegexPhrases")
        fun `should match via regex with correct duration and label`(
            input: String,
            expectedSeconds: String,
            expectedLabel: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "set_timer", input)

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedSeconds, intent.params["duration_seconds"], "seconds for '$input'")
            assertEquals(expectedLabel, intent.params["label"], "label for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#timerClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val regexResult = regexOnlyRouter.route(input)
            val hybridResult = hybridRouter.route(input)
            assertFallThrough(regexResult, input)
            assertClassifierOrFallthrough(hybridResult, "set_timer", input)
        }

        @ParameterizedTest(name = "NeedsSlot: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#setTimerNeedsSlotPhrases")
        fun `should return NeedsSlot for bare timer phrases missing duration`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("set_timer", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals("duration_seconds", needsSlot.missingSlot.name, "missing slot for '$input'")
        }

        @ParameterizedTest(name = "Not set_timer: \"{0}\"")
        @ValueSource(strings = [
            "set a time for 5pm", "set a time to meet", "set the time on the oven",
            "set the time", "set time", "see the time", "see the timer", "start time", "Start time.",
            "create a time", "See Tim.", "can you set the time", "what time is it",
        ])
        fun `whole-utterance timer rule does not claim non-timer phrases`(input: String) {
            val result = regexOnlyRouter.route(input)
            val routed = when (result) {
                is QuickIntentRouter.RouteResult.NeedsSlot -> result.intent.intentName
                is QuickIntentRouter.RouteResult.RegexMatch -> result.intent.intentName
                else -> null
            }
            assertNotEquals("set_timer", routed, "set_timer must not claim '$input'")
        }

        @Test
        fun `set a timer for 5 minutes still routes to set_timer with its duration`() {
            val result = regexOnlyRouter.route("set a timer for 5 minutes")
            assertRegexMatch(result, "set_timer", "set a timer for 5 minutes")
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("300", intent.params["duration_seconds"])
        }

        @Test
        fun `written-out timer durations route by regex with no label`() {
            for ((input, seconds) in listOf("set a timer for ten minutes" to "600", "set a timer for half an hour" to "1800")) {
                val result = regexOnlyRouter.route(input)
                assertRegexMatch(result, "set_timer", input)
                val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
                assertEquals(seconds, intent.params["duration_seconds"], input)
                assertEquals(null, intent.params["label"], "'$input' must not take the duration words as a label")
            }
        }

        @Test
        fun `written-out timer with a trailing and-clause falls through instead of setting a shortened timer`() {
            val result = regexOnlyRouter.route("set a timer for half an hour and ten minutes")
            assertFalse(result is QuickIntentRouter.RouteResult.RegexMatch && result.intent.intentName == "set_timer", result.toString())
        }

        @Test
        fun `eleven as a bare hour routes alarm and reminder phrases to the 11 o'clock time`() {
            val morning = QuickIntentRouter(clock = { LocalDateTime.of(2026, 1, 5, 10, 0) })
            val afternoon = QuickIntentRouter(clock = { LocalDateTime.of(2026, 1, 5, 15, 0) })

            val reminder = morning.route("remind me at eleven to call mum")
            assertRegexMatch(reminder, "add_reminder", "remind me at eleven to call mum")
            assertEquals("11:00", (reminder as QuickIntentRouter.RouteResult.RegexMatch).intent.params["time"])
            val afternoonReminder = afternoon.route("remind me at eleven to call mum") as QuickIntentRouter.RouteResult.RegexMatch
            assertEquals("11:00", afternoonReminder.intent.params["time"])
            assertEquals("tomorrow", afternoonReminder.intent.params["day"])

            val slottedReminder = morning.route("remind me tomorrow at eleven to call mum")
            assertEquals("11:00", (slottedReminder as QuickIntentRouter.RouteResult.RegexMatch).intent.params["time"])

            val alarm = morning.route("wake me at eleven")
            assertRegexMatch(alarm, "set_alarm", "wake me at eleven")
            assertEquals("11:00", (alarm as QuickIntentRouter.RouteResult.RegexMatch).intent.params["time"])

            val bareAlarm = morning.route("set an alarm for eleven")
            val needsSlot = bareAlarm as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("set_alarm", needsSlot.intent.intentName)
            assertEquals("11:00", needsSlot.intent.params["bare_time"])
        }

        @Test
        fun `tonight and this evening at eleven set 23 00 directly with the tonight cue`() {
            val morning = QuickIntentRouter(clock = { LocalDateTime.of(2026, 1, 5, 10, 0) })
            for (phrase in listOf("remind me tonight at eleven to call mum", "remind me this evening at eleven to call mum")) {
                val params = (morning.route(phrase) as QuickIntentRouter.RouteResult.RegexMatch).intent.params
                assertEquals("23:00", params["time"], phrase)
                assertEquals("tonight", params["day_cue"], phrase)
            }
        }

        @Test
        fun `every written amount word the set_timer regex can capture parses in lower and upper case`() {
            val units = WRITTEN_UNITS.split("|")
            val tens = WRITTEN_TENS.split("|")
            val words = listOf("a", "an", "ten") + units + WRITTEN_TEENS.split("|") + tens +
                tens.flatMap { t -> units.flatMap { u -> listOf("$t $u", "$t-$u") } }
            for (word in words) {
                for (cased in listOf(word.lowercase(), word.uppercase())) {
                    assertNotNull(writtenQuantity(cased), "'$cased' is matched by the set_timer regex but writtenQuantity rejects it")
                }
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // CANCEL TIMER TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Cancel Timer")
    inner class CancelTimer {

        @Test
        fun `cancel the 10 minute timer should route to cancel_timer_named not set_timer`() {
            // Regression: "10 minute timer" substring matched set_timer before cancel_timer_named
            // Fix: cancel patterns moved before set_timer in the pattern list
            val result = regexOnlyRouter.route("cancel the 10 minute timer")
            assertRegexMatch(result, "cancel_timer_named", "cancel the 10 minute timer")
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("10 minute", intent.params["name"], "name param should be '10 minute'")
        }

        @Test
        fun `cancel the 10-minute timer should keep the hyphenated duration name`() {
            val result = regexOnlyRouter.route("cancel the 10-minute timer")
            assertRegexMatch(result, "cancel_timer_named", "cancel the 10-minute timer")
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("10-minute", intent.params["name"], "name param should preserve the spoken duration token")
        }

        @ParameterizedTest
        @ValueSource(strings = ["cancel my timer", "stop my timer", "cancel our timer", "cancel that timer"])
        fun `possessive and demonstrative timer requests route generically`(input: String) {
            assertRegexMatch(regexOnlyRouter.route(input), "cancel_timer", input)
        }

        @Test
        fun `cancel my pasta timer should route to cancel_timer_named with pasta name`() {
            val result = regexOnlyRouter.route("cancel my pasta timer")
            assertRegexMatch(result, "cancel_timer_named", "cancel my pasta timer")
            assertEquals(
                "pasta",
                (result as QuickIntentRouter.RouteResult.RegexMatch).intent.params["name"],
            )
        }

        @Test
        fun `cancel the egg timer should route to cancel_timer_named with egg name`() {
            val result = regexOnlyRouter.route("cancel the egg timer")
            assertRegexMatch(result, "cancel_timer_named", "cancel the egg timer")
            assertEquals(
                "egg",
                (result as QuickIntentRouter.RouteResult.RegexMatch).intent.params["name"],
            )
        }

        @Test
        fun `stop the pasta timer should route to cancel_timer_named`() {
            val result = regexOnlyRouter.route("stop the pasta timer")
            assertRegexMatch(result, "cancel_timer_named", "stop the pasta timer")
        }

        @Test
        fun `cancel my egg timer should route to cancel_timer_named`() {
            val result = regexOnlyRouter.route("cancel my egg timer")
            assertRegexMatch(result, "cancel_timer_named", "cancel my egg timer")
        }

        @Test
        fun `cancel the timer should route to cancel_timer not cancel_timer_named`() {
            val result = regexOnlyRouter.route("cancel the timer")
            assertRegexMatch(result, "cancel_timer", "cancel the timer")
        }

        @Test
        fun `only explicit all wording sets the all flag and both preserves its count`() {
            val singular = regexOnlyRouter.route("cancel timer") as QuickIntentRouter.RouteResult.RegexMatch
            assertNull(singular.intent.params["all"])

            val cancelAll = regexOnlyRouter.route("cancel all timers") as QuickIntentRouter.RouteResult.RegexMatch
            assertEquals("true", cancelAll.intent.params["all"])
            assertNull(cancelAll.intent.params["count"])

            val cancelBoth = regexOnlyRouter.route("cancel both timers") as QuickIntentRouter.RouteResult.RegexMatch
            assertEquals("2", cancelBoth.intent.params["count"])
            assertNull(cancelBoth.intent.params["all"])

            val turnOffBoth = regexOnlyRouter.route("turn off both timers") as QuickIntentRouter.RouteResult.RegexMatch
            assertEquals("2", turnOffBoth.intent.params["count"])
            assertNull(turnOffBoth.intent.params["all"])

            val turnOffAll = regexOnlyRouter.route("turn off all timers") as QuickIntentRouter.RouteResult.RegexMatch
            assertEquals("true", turnOffAll.intent.params["all"])

            val cancelSecond = regexOnlyRouter.route("cancel the second timer") as QuickIntentRouter.RouteResult.RegexMatch
            assertEquals("cancel_timer_named", cancelSecond.intent.intentName)
            assertEquals("second", cancelSecond.intent.params["name"])
        }

        @ParameterizedTest(name = "\"{0}\" should route to cancel_timer")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#pluralCancelTimerPhrases")
        fun `plural and all timer cancellation phrases should route to cancel_timer`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "cancel_timer", input)
        }

        @Test
        fun `5 minute timer should still route to set_timer`() {
            val result = regexOnlyRouter.route("5 minute timer")
            assertRegexMatch(result, "set_timer", "5 minute timer")
        }

        @Test
        fun `10 minute tea timer should still route to set_timer`() {
            val result = regexOnlyRouter.route("10 minute tea timer")
            assertRegexMatch(result, "set_timer", "10 minute tea timer")
        }
    }


    // ═══════════════════════════════════════════════════════════════════════════
    // CALENDAR TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Calendar read")
    inner class CalendarRead {

        @ParameterizedTest(name = "Regex: \"{0}\" → range={1}")
        @CsvSource(
            "what's on my calendar today, today",
            "what do I have tomorrow, tomorrow",
            "what do I have this week, this_week",
            "what's on my schedule next week, next_week",
            "what do I have coming up, upcoming",
        )
        fun `should route calendar read phrases to read_calendar_events with range`(input: String, expectedRange: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "read_calendar_events", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedRange, intent.params["range"], "range for '$input'")
        }

        @Test
        fun `should route when is my next keyword appointment to read_calendar_events with keyword`() {
            val result = regexOnlyRouter.route("when's my next dentist appointment")
            assertRegexMatch(result, "read_calendar_events", "when's my next dentist appointment")
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("dentist", intent.params["keyword"])
        }

        @Test
        fun `should not route birthday questions to calendar read`() {
            val result = regexOnlyRouter.route("when is my wife's birthday")
            assertFalse(result is QuickIntentRouter.RouteResult.RegexMatch &&
                result.intent.intentName == "read_calendar_events")
        }
    }

    @Nested
    @DisplayName("Calendar")
    inner class Calendar {

        @ParameterizedTest(name = "Regex: \"{0}\" → title={1}, date={2}, time={3}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#calendarRegexPhrases")
        fun `should match calendar phrases with extracted hints`(
            input: String,
            expectedTitle: String,
            expectedDate: String,
            expectedTime: String?,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "create_calendar_event", input)

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedTitle, intent.params["title"], "title for '$input'")
            assertEquals(expectedDate, intent.params["date"], "date for '$input'")
            assertEquals(expectedTime, intent.params["time"], "time for '$input'")
        }

        @ParameterizedTest(name = "NeedsSlot title: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#calendarNeedsTitlePhrases")
        fun `should return NeedsSlot for bare calendar phrases missing title`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("create_calendar_event", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals("title", needsSlot.missingSlot.name, "missing slot for '$input'")
        }

        @ParameterizedTest(name = "NeedsSlot date: \"{0}\" → title={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#calendarNeedsDatePhrases")
        fun `should return NeedsSlot for calendar phrases missing date`(input: String, expectedTitle: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("create_calendar_event", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals(expectedTitle, needsSlot.intent.params["title"], "title for '$input'")
            assertEquals("date", needsSlot.missingSlot.name, "missing slot for '$input'")
        }

        @Test
        fun `verb title wins over for title in router level`() {
            // #1100 regression: "set up a meeting for marketing at 3pm"
            // Verb-title (meeting) must win over for-title (marketing) through
            // the full router path (regex match → extractCalendarHints delegation).
            val result = regexOnlyRouter.route("set up a meeting for marketing at 3pm")
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("create_calendar_event", needsSlot.intent.intentName)
            assertEquals("Meeting", needsSlot.intent.params["title"])
            assertEquals("3pm", needsSlot.intent.params["time"])
            assertEquals("date", needsSlot.missingSlot.name)
        }
        @Test
        fun `should preserve schedule hints when verb calendar phrase needs title`() {
            val result = regexOnlyRouter.route("set an appointment for 3:00 p.m. Sunday")
            val needsSlot = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)

            assertEquals("create_calendar_event", needsSlot.intent.intentName)
            assertEquals("title", needsSlot.missingSlot.name)
            assertEquals("sunday", needsSlot.intent.params["date"])
            assertEquals("3:00 p.m.", needsSlot.intent.params["time"])
        }

        @Test
        fun `should ignore filler up when appointment phrase still lacks title`() {
            val result = regexOnlyRouter.route("Set an appointment up for 3:00 p.m. On Monday")
            val needsSlot = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)

            assertEquals("create_calendar_event", needsSlot.intent.intentName)
            assertEquals("title", needsSlot.missingSlot.name)
            assertEquals("monday", needsSlot.intent.params["date"])
            assertEquals("3:00 p.m.", needsSlot.intent.params["time"])
            assertNull(needsSlot.intent.params["title"])
        }

        @Test
        fun `should match bare appointment phrases with schedule and ask for title`() {
            val result = regexOnlyRouter.route("Appointment for 3:00 p.m. Sunday")
            val needsSlot = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)

            assertEquals("create_calendar_event", needsSlot.intent.intentName)
            assertEquals("title", needsSlot.missingSlot.name)
            assertEquals("sunday", needsSlot.intent.params["date"])
            assertEquals("3:00 p.m.", needsSlot.intent.params["time"])
        }
    }


    // ═══════════════════════════════════════════════════════════════════════════
    // STOPWATCH TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Stopwatch")
    inner class Stopwatch {

        @Test
        fun `start stopwatch routes via regex`() {
            assertRegexMatch(regexOnlyRouter.route("start the stopwatch"), "start_stopwatch", "start the stopwatch")
        }

        @Test
        fun `pause stopwatch routes via regex before media pause fallback`() {
            assertRegexMatch(regexOnlyRouter.route("pause the stopwatch"), "pause_stopwatch", "pause the stopwatch")
        }

        @Test
        fun `record lap routes to stopwatch lap intent`() {
            assertRegexMatch(regexOnlyRouter.route("record lap"), "lap_stopwatch", "record lap")
        }

        @Test
        fun `stopwatch status routes via regex`() {
            assertRegexMatch(regexOnlyRouter.route("what's my stopwatch status"), "get_stopwatch_status", "what's my stopwatch status")
        }
    }


    // ═══════════════════════════════════════════════════════════════════════════
    // VOICE REGRESSION TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Voice Regression Coverage")
    inner class VoiceRegressions {

        @Test
        fun `should match timer remaining aliases without explicit timer noun`() {
            assertRegexMatch(regexOnlyRouter.route("get time remaining"), "get_timer_remaining", "get time remaining")
            assertRegexMatch(
                regexOnlyRouter.route("how much time is remaining"),
                "get_timer_remaining",
                "how much time is remaining",
            )
        }

        @Test
        fun `should match bare toggle bluetooth and wifi phrases`() {
            assertRegexMatch(regexOnlyRouter.route("toggle bluetooth"), "toggle_bluetooth", "toggle bluetooth")
            assertRegexMatch(regexOnlyRouter.route("toggle wifi"), "toggle_wifi", "toggle wifi")
        }

        @Test
        fun `should match bare toggle dnd phrase`() {
            assertRegexMatch(regexOnlyRouter.route("toggle dnd"), "toggle_dnd_on", "toggle dnd")
        }

        @Test
        fun `should match bare media app launch phrases`() {
            assertRegexMatch(regexOnlyRouter.route("play youtube music"), "play_youtube_music", "play youtube music")
            assertRegexMatch(regexOnlyRouter.route("play plexamp"), "play_plexamp", "play plexamp")
            assertRegexMatch(regexOnlyRouter.route("open youtube music"), "play_youtube_music", "open youtube music")
            assertRegexMatch(regexOnlyRouter.route("open plexamp"), "play_plexamp", "open plexamp")
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // DND TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Do Not Disturb")
    inner class DoNotDisturb {

        @ParameterizedTest(name = "Regex ON: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#dndOnRegexPhrases")
        fun `should match DND on via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "toggle_dnd_on", input)
        }

        @ParameterizedTest(name = "Regex OFF: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#dndOffRegexPhrases")
        fun `should match DND off via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "toggle_dnd_off", input)
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#dndClassifierPhrases")
        fun `should match DND via classifier`(input: String, expectedIntent: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, expectedIntent, input)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // BATTERY TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Battery")
    inner class Battery {

        @ParameterizedTest(name = "Regex: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#batteryRegexPhrases")
        fun `should match via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "get_battery", input)
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#batteryClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val regexResult = regexOnlyRouter.route(input)
            val hybridResult = hybridRouter.route(input)
            assertFallThrough(regexResult, input)
            assertClassifierOrFallthrough(hybridResult, "get_battery", input)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // TIME / DATE TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Time / Date")
    inner class TimeDate {

        @ParameterizedTest(name = "Regex: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#timeRegexPhrases")
        fun `should match via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "get_time", input)
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#timeClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val regexResult = regexOnlyRouter.route(input)
            val hybridResult = hybridRouter.route(input)
            assertFallThrough(regexResult, input)
            assertClassifierOrFallthrough(hybridResult, "get_time", input)
        }
    }

        @Test
        fun `should extract tomorrow weekday query without treating it as today`() {
            val result = regexOnlyRouter.route("What's the day of the week tomorrow")
            assertRegexMatch(result, "get_time", "What's the day of the week tomorrow")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("day_of_week", intent.params["query_type"])
            assertEquals("tomorrow", intent.params["relative_day"])
        }

        @Test
        fun `should route short tomorrow weekday query to get_time`() {
            val result = regexOnlyRouter.route("What day is tomorrow")
            assertRegexMatch(result, "get_time", "What day is tomorrow")

            val withPronoun = regexOnlyRouter.route("What day is it tomorrow")
            assertRegexMatch(withPronoun, "get_time", "What day is it tomorrow")

            val intent = (withPronoun as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("day_of_week", intent.params["query_type"])
            assertEquals("tomorrow", intent.params["relative_day"])
        }

        @Test
        fun `should route tomorrow date queries to get_time`() {
            val result = regexOnlyRouter.route("What's tomorrow's date")
            assertRegexMatch(result, "get_time", "What's tomorrow's date")

            val withArticle = regexOnlyRouter.route("What's the date tomorrow")
            assertRegexMatch(withArticle, "get_time", "What's the date tomorrow")

            val intent = (withArticle as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("date", intent.params["query_type"])
            assertEquals("tomorrow", intent.params["relative_day"])
        }

        @Test
        fun `should route yesterday weekday phrasing to get_time`() {
            val result = regexOnlyRouter.route("What was the day yesterday")
            assertRegexMatch(result, "get_time", "What was the day yesterday")

            val withPronoun = regexOnlyRouter.route("What day was it yesterday")
            assertRegexMatch(withPronoun, "get_time", "What day was it yesterday")

            val intent = (withPronoun as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("day_of_week", intent.params["query_type"])
            assertEquals("yesterday", intent.params["relative_day"])
        }

        @Test
        fun `should route yesterday date queries to get_time`() {
            val result = regexOnlyRouter.route("What's yesterday's date")
            assertRegexMatch(result, "get_time", "What's yesterday's date")

            val withArticle = regexOnlyRouter.route("What's the date yesterday")
            assertRegexMatch(withArticle, "get_time", "What's the date yesterday")

            val intent = (withArticle as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("date", intent.params["query_type"])
            assertEquals("yesterday", intent.params["relative_day"])
        }

        @Test
        fun `should route numeric future date queries to get_time`() {
            val result = regexOnlyRouter.route("What's the date in 2 days")
            assertRegexMatch(result, "get_time", "What's the date in 2 days")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("date", intent.params["query_type"])
            assertEquals("2", intent.params["offset_days"])
        }

        @Test
        fun `should route numeric past date queries to get_time`() {
            val result = regexOnlyRouter.route("What was the date 2 days ago")
            assertRegexMatch(result, "get_time", "What was the date 2 days ago")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("date", intent.params["query_type"])
            assertEquals("-2", intent.params["offset_days"])
        }

        @Test
        fun `should extract location for world time query`() {
            val result = regexOnlyRouter.route("what time is it in London right now")
            assertRegexMatch(result, "get_time", "what time is it in London right now")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("time", intent.params["query_type"])
            assertEquals("London", intent.params["location"])
        }

    @ParameterizedTest(name = "Date diff: \"{0}\" → target_date={1}")
    @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#dateDiffTargetPhrases")
    fun `date contractions preserve target date text`(input: String, expectedTargetDate: String) {
        val result = regexOnlyRouter.route(input)
        assertRegexMatch(result, "get_date_diff", input)

        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals(expectedTargetDate, intent.params["target_date"], "target_date for '$input'")
    }

    @Test
    fun `date diff until phrases tag direction as until`() {
        val result = regexOnlyRouter.route("how long until Christmas")
        assertRegexMatch(result, "get_date_diff", "how long until Christmas")

        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("until", intent.params["direction"])
        assertEquals("Christmas", intent.params["target_date"])
    }

    @Test
    fun `date diff since phrases tag direction as since`() {
        val result = regexOnlyRouter.route("how long since Easter")
        assertRegexMatch(result, "get_date_diff", "how long since Easter")

        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("since", intent.params["direction"])
        assertEquals("Easter", intent.params["target_date"])
    }

    @Test
    fun `date diff many weeks to phrases tag direction as until`() {
        val result = regexOnlyRouter.route("how many weeks to Easter")
        assertRegexMatch(result, "get_date_diff", "how many weeks to Easter")

        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("until", intent.params["direction"])
        assertEquals("Easter", intent.params["target_date"])
    }

    @Test
    fun `date diff many months before phrases tag direction as until`() {
        val result = regexOnlyRouter.route("how many months before July")
        assertRegexMatch(result, "get_date_diff", "how many months before July")

        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("until", intent.params["direction"])
        assertEquals("July", intent.params["target_date"])
    }

    @Test
    fun `date diff many days long to phrases tag direction as until`() {
        val result = regexOnlyRouter.route("how many days long to Christmas")
        assertRegexMatch(result, "get_date_diff", "how many days long to Christmas")

        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("until", intent.params["direction"])
        assertEquals("Christmas", intent.params["target_date"])
    }

    @Test
    fun `date diff stt waits mishearing is corrected to weeks`() {
        // "how many waits until 31 October" → "how many weeks until 31 October"
        val result = regexOnlyRouter.route("how many waits until 31 October")
        assertRegexMatch(result, "get_date_diff", "how many waits until 31 October")

        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("until", intent.params["direction"])
        assertEquals("31 October", intent.params["target_date"])
    }

    @Test
    fun `date diff stt ordinal split mishearing is corrected`() {
        // "how many weeks until the 30 first of october" → ordinal correction → "31st of october"
        val result = regexOnlyRouter.route("how many weeks until the 30 first of october")
        assertRegexMatch(result, "get_date_diff", "how many weeks until the 30 first of october")

        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("until", intent.params["direction"])
        assertEquals("31st of october", intent.params["target_date"])
    }

    @Test
    fun `date diff strips leading the from target date`() {
        val result = regexOnlyRouter.route("how many weeks until the 31 October")
        assertRegexMatch(result, "get_date_diff", "how many weeks until the 31 October")

        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("31 October", intent.params["target_date"])
    }

    @Test
    fun `how to cook kumara falls through to llm not date diff`() {
        assertFallThrough(
            regexOnlyRouter.route("how to cook kumara"),
            "how to cook kumara",
        )
    }

    @Test
    fun `do you know how to cook kumara falls through to llm not date diff`() {
        assertFallThrough(
            regexOnlyRouter.route("do you know how to cook kumara"),
            "do you know how to cook kumara",
        )
    }

    @Test
    fun `non date input containing waits is not mutated by date diff stt normalisation`() {
        // "waits" in a non-date context must not trigger date-diff matching.
        assertFallThrough(
            regexOnlyRouter.route("how many times should I wait"),
            "how many times should I wait",
        )
    }

    @Test
    fun `non date input containing ordinal split is not mutated by date diff stt normalisation`() {
        // "first" in a non-date ordinal context must not trigger date-diff matching.
        assertFallThrough(
            regexOnlyRouter.route("I came first in the race"),
            "I came first in the race",
        )
    }

    @Test
    fun `non date input with waiter related phrase is not mutated`() {
        assertFallThrough(
            regexOnlyRouter.route("how long is the wait for a table"),
            "how long is the wait for a table",
        )
    }

    @Test
    fun `date diff how many waits mishearing still routes to get_date_diff`() {
        // "how many waits until ..." must still route to get_date_diff via pattern 1.
        val result = regexOnlyRouter.route("how many waits until the 30 first of october")
        assertRegexMatch(result, "get_date_diff", "how many waits until the 30 first of october")

        val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
        assertEquals("31st of october", intent.params["target_date"])
    }

    @ParameterizedTest(name = "#2436: \"{0}\" does not route to get_date_diff")
    @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#whenNotDateDiffPhrases")
    fun `when questions without a date or event target do not route to date diff`(input: String) {
        val result = regexOnlyRouter.route(input)
        assertFallThrough(result, input)
    }

    @Test
    fun `wait until without how many prefix does not route to date diff`() {
        // bare "wait until 7am" must NOT route to get_date_diff — it's a wait command.
        assertFallThrough(
            regexOnlyRouter.route("wait until 7am"),
            "wait until 7am",
        )
    }

    @Test
    fun `don't wait until does not route to date diff`() {
        assertFallThrough(
            regexOnlyRouter.route("don't wait until Friday"),
            "don't wait until Friday",
        )
    }

    @Nested
    @DisplayName("Calculator")
    inner class Calculator {
        @ParameterizedTest(name = "Regex: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#calculatorRegexPhrases")
        fun `should match calculator phrases with expression param`(input: String, expectedExpression: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "calculate_arithmetic", input)

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedExpression, intent.params["expression"])
        }

        @Test
        fun `imperative arithmetic routes only complete numeric commands`() {
            val cases = listOf(
                "Multiply 142 by 1.1" to ("142 * 1.1" to "156.2"),
                "Please multiply -2.5 by 4" to ("-2.5 * 4" to "-10"),
                "Divide one hundred by ten" to ("100 / 10" to "10"),
                "Add twenty-five and fifteen" to ("25 + 15" to "40"),
                "Add twenty-five to fifteen" to ("25 + 15" to "40"),
                "Subtract twelve from fifty" to ("50 - 12" to "38"),
            )

            for ((input, expected) in cases) {
                val result = regexOnlyRouter.route(input)
                assertRegexMatch(result, "calculate_arithmetic", input)
                val expression = (result as QuickIntentRouter.RouteResult.RegexMatch)
                    .intent.params.getValue("expression")
                assertEquals(expected.first, expression)
                assertEquals(
                    expected.second,
                    com.kernel.ai.core.skills.natives.ArithmeticExpressionEvaluator
                        .evaluate(expression).value.toPlainString(),
                )
            }
        }

        @Test
        fun `percent change phrasing routes to an exact expression and value`() {
            val cases = listOf(
                "Add 5% to 105" to ("105 * (1 + (5 / 100))" to "110.25"),
                "add 5 percent to 105" to ("105 * (1 + (5 / 100))" to "110.25"),
                "105 plus 5%" to ("105 * (1 + (5 / 100))" to "110.25"),
                "Increase 105 by 5%" to ("105 * (1 + (5 / 100))" to "110.25"),
                "105 minus 5%" to ("105 * (1 - (5 / 100))" to "99.75"),
                "105 less 5%" to ("105 * (1 - (5 / 100))" to "99.75"),
                "Take 10% off 80" to ("80 * (1 - (10 / 100))" to "72"),
                "take 10 percent off 80" to ("80 * (1 - (10 / 100))" to "72"),
                "Take ten percent off eighty" to ("80 * (1 - (10 / 100))" to "72"),
                "Subtract 10% from 80" to ("80 * (1 - (10 / 100))" to "72"),
                "Decrease 80 by 10%" to ("80 * (1 - (10 / 100))" to "72"),
                "Reduce 80 by 10%" to ("80 * (1 - (10 / 100))" to "72"),
                "Add five percent to one hundred" to ("100 * (1 + (5 / 100))" to "105"),
            )
            for ((input, expected) in cases) {
                val result = regexOnlyRouter.route(input)
                assertRegexMatch(result, "calculate_arithmetic", input)
                val expression = (result as QuickIntentRouter.RouteResult.RegexMatch)
                    .intent.params.getValue("expression")
                assertEquals(expected.first, expression, input)
                assertEquals(
                    expected.second,
                    com.kernel.ai.core.skills.natives.ArithmeticExpressionEvaluator
                        .evaluate(expression).value.toPlainString(),
                    input,
                )
            }
        }

        @Test
        fun `ambiguous or signed percent change phrasing falls through to the model`() {
            for (input in listOf(
                "Multiply 105 / 5%",
                "Divide 105 by 5%",
                "Add 5% and 105",
                "Add 5% to 105 and 3",
                "Add -5% to 105",
                "105 plus 5% plus 3",
            )) {
                assertFallThrough(regexOnlyRouter.route(input), input)
            }
        }

        @Test
        fun `existing percent-of arithmetic and verb-first commands keep their expressions and values`() {
            val cases = listOf(
                "5% of 105" to ("5% of 105" to "5.25"),
                "what is 5 percent of 105" to ("5 percent of 105" to "5.25"),
                "105 * 1.05" to ("105 * 1.05" to "110.25"),
                "Add twenty-five to fifteen" to ("25 + 15" to "40"),
                "Subtract twelve from fifty" to ("50 - 12" to "38"),
                "Multiply 142 by 1.1" to ("142 * 1.1" to "156.2"),
            )
            for ((input, expected) in cases) {
                val result = regexOnlyRouter.route(input)
                assertRegexMatch(result, "calculate_arithmetic", input)
                val expression = (result as QuickIntentRouter.RouteResult.RegexMatch)
                    .intent.params.getValue("expression")
                assertEquals(expected.first, expression, input)
                assertEquals(
                    expected.second,
                    com.kernel.ai.core.skills.natives.ArithmeticExpressionEvaluator
                        .evaluate(expression).value.toPlainString(),
                    input,
                )
            }
        }

        @Test
        fun `percent change forms do not steal volume commands`() {
            for (input in listOf("increase volume by 10%", "increase the volume by 10%", "set volume to 50%")) {
                assertRegexMatch(regexOnlyRouter.route(input), "set_volume", input)
            }
        }

        @Test
        fun `imperative arithmetic does not steal unrelated commands`() {
            assertRegexMatch(
                regexOnlyRouter.route("Add milk to shopping list"),
                "add_to_list",
                "Add milk to shopping list",
            )
            assertFallThrough(regexOnlyRouter.route("divide and conquer"), "divide and conquer")
        }

        @Test
        fun `imperative division by zero keeps native evaluator error`() {
            val result = regexOnlyRouter.route("Divide 10 by 0")
            assertRegexMatch(result, "calculate_arithmetic", "Divide 10 by 0")
            val expression = (result as QuickIntentRouter.RouteResult.RegexMatch)
                .intent.params.getValue("expression")

            val error = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException::class.java,
            ) {
                com.kernel.ai.core.skills.natives.ArithmeticExpressionEvaluator.evaluate(expression)
            }
            assertEquals("Division by zero is undefined", error.message)
        }

        @Test
        fun `plain binary subtraction routes to calculator`() {
            for (input in listOf("50 - 12", "50-12")) {
                val result = regexOnlyRouter.route(input)
                assertRegexMatch(result, "calculate_arithmetic", input)
                val expression = (result as QuickIntentRouter.RouteResult.RegexMatch)
                    .intent.params.getValue("expression")
                assertEquals(input, expression)
                assertEquals(
                    "38",
                    com.kernel.ai.core.skills.natives.ArithmeticExpressionEvaluator
                        .evaluate(expression).value.toPlainString(),
                )
            }
        }

        @Test
        fun `hyphenated dates phone numbers and a bare negative do not route to calculator`() {
            for (input in listOf("2026-11-01", "1-800-555-1234", "-5")) {
                assertFallThrough(regexOnlyRouter.route(input), input)
            }
        }

        @Test
        fun `single unspaced hyphen between numbers stays arithmetic`() {
            // A local phone number such as 555-1234 is indistinguishable from 50-12 and still
            // routes; pinned so any future narrowing is a deliberate decision.
            assertRegexMatch(regexOnlyRouter.route("555-1234"), "calculate_arithmetic", "555-1234")
        }
    }

    @Nested
    @DisplayName("Unit conversion")
    inner class UnitConversion {
        @ParameterizedTest(name = "Regex: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#unitConversionRegexPhrases")
        fun `should match conversion phrases with extracted params`(
            input: String,
            expectedValue: String,
            expectedFromUnit: String,
            expectedToUnit: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "convert_units", input)

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedValue, intent.params["value"])
            assertEquals(expectedFromUnit, intent.params["from_unit"])
            assertEquals(expectedToUnit, intent.params["to_unit"])
        }

        @ParameterizedTest(name = "No-ingredient kitchen-unit stays on convert_units: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#noIngredientKitchenUnitPhrases")
        fun `should keep no-ingredient kitchen-unit queries on convert_units`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "convert_units", input)
        }

        @ParameterizedTest(name = "Ingredient-qualified same-category physical conversion stays on convert_units: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#ingredientQualifiedPhysicalUnitPhrases")
        fun `should keep ingredient-qualified same-category physical conversions on convert_units`(
            input: String,
            expectedValue: String,
            expectedFromUnit: String,
            expectedToUnit: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "convert_units", input)

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedValue, intent.params["value"])
            assertEquals(expectedFromUnit, intent.params["from_unit"])
            assertEquals(expectedToUnit, intent.params["to_unit"])
        }
    }

    @Nested
    @DisplayName("Cooking conversion")
    inner class CookingConversion {
        @ParameterizedTest(name = "Regex: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#cookingConversionRegexPhrases")
        fun `should match cooking conversion phrases with extracted params`(
            input: String,
            expectedAmount: String,
            expectedFromUnit: String,
            expectedIngredient: String,
            expectedToUnit: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "convert_cooking_measure", input)

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedAmount, intent.params["amount"])
            assertEquals(expectedFromUnit, intent.params["from_unit"])
            assertEquals(expectedIngredient, intent.params["ingredient"])
            assertEquals(expectedToUnit, intent.params["to_unit"])
        }

        @ParameterizedTest(name = "Same-category ingredient query: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#ingredientQualifiedUnitConversionPhrases")
        fun `should keep same category ingredient queries on cooking conversion`(
            input: String,
            expectedAmount: String,
            expectedFromUnit: String,
            expectedIngredient: String,
            expectedToUnit: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "convert_cooking_measure", input)

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedAmount, intent.params["amount"])
            assertEquals(expectedFromUnit, intent.params["from_unit"])
            assertEquals(expectedIngredient, intent.params["ingredient"])
            assertEquals(expectedToUnit, intent.params["to_unit"])
        }

        @Test
        fun `routes the issue 1018 phrase deterministically instead of falling through`() {
            val result = regexOnlyRouter.route("How much is quarter of a cup of butter in grams")
            assertRegexMatch(result, "convert_cooking_measure", "issue #1018 phrase")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("0.25", intent.params["amount"])
            assertEquals("cup", intent.params["from_unit"])
            assertEquals("butter", intent.params["ingredient"])
            assertEquals("grams", intent.params["to_unit"])
        }

        @Test
        fun `routes numeric slash-fraction cooking phrase deterministically`() {
            val result = regexOnlyRouter.route("Convert 2/3 of a cup of flour to grams")
            assertRegexMatch(result, "convert_cooking_measure", "numeric slash fraction")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("0.666667", intent.params["amount"])
            assertEquals("cup", intent.params["from_unit"])
            assertEquals("flour", intent.params["ingredient"])
            assertEquals("grams", intent.params["to_unit"])
        }

        @Test
        fun `routes half slash-fraction without of-a bridge`() {
            val result = regexOnlyRouter.route("Convert 1/2 cup of butter to grams")
            assertRegexMatch(result, "convert_cooking_measure", "1/2 cup")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("0.5", intent.params["amount"])
            assertEquals("cup", intent.params["from_unit"])
            assertEquals("butter", intent.params["ingredient"])
            assertEquals("grams", intent.params["to_unit"])
        }

        @Test
        fun `routes mixed-number slash fraction cooking phrase`() {
            val result = regexOnlyRouter.route("Convert 1 1/2 cups of flour to grams")
            assertRegexMatch(result, "convert_cooking_measure", "mixed number 1 1/2")

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("1.5", intent.params["amount"])
            assertEquals("cups", intent.params["from_unit"])
            assertEquals("flour", intent.params["ingredient"])
            assertEquals("grams", intent.params["to_unit"])
        }

        @ParameterizedTest(name = "Non-cooking numeric fraction left untouched: \"{0}\"")
        @ValueSource(
            strings = [
                "what is 2/3 of the class",
                "I got 2/3 of the questions right",
                "1/0 of a cup of flour to grams",
            ],
        )
        fun `does not misroute non-cooking numeric fractions to cooking conversion`(input: String) {
            val result = regexOnlyRouter.route(input)
            val routedIntent = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName
            assertNotEquals("convert_cooking_measure", routedIntent)
        }

        @ParameterizedTest(name = "Non-cooking fraction left untouched: \"{0}\"")
        @ValueSource(
            strings = [
                "remind me to call mum in half an hour",
                "what is a quarter of 80",
                "set a quarter hour timer",
            ],
        )
        fun `does not misroute non-cooking fraction phrases to cooking conversion`(input: String) {
            val result = regexOnlyRouter.route(input)
            val routedIntent = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName
            assertNotEquals("convert_cooking_measure", routedIntent)
        }
    }

    @Nested
    @DisplayName("Currency conversion")
    inner class CurrencyConversion {
        @ParameterizedTest(name = "Regex: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#currencyConversionRegexPhrases")
        fun `should match currency conversion phrases with extracted params`(
            input: String,
            expectedAmount: String,
            expectedFromCurrency: String,
            expectedToCurrency: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "convert_currency", input)

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedAmount, intent.params["amount"])
            assertEquals(expectedFromCurrency, intent.params["from_currency"])
            assertEquals(expectedToCurrency, intent.params["to_currency"])
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // E4B FALLTHROUGH — these should NEVER match Tier 2
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("E4B Fallthrough (complex queries)")
    inner class E4BFallthrough {

        @ParameterizedTest(name = "Falls through: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#e4bFallthroughPhrases")
        fun `should fall through to E4B`(input: String) {
            val regexResult = regexOnlyRouter.route(input)
            assertFallThrough(regexResult, input)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // VOLUME TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Set Volume")
    inner class SetVolume {

        @ParameterizedTest(name = "Regex: \"{0}\" → value={1}, is_percent={2}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#volumeRegexPhrases")
        fun `should match via regex with correct params`(
            input: String,
            expectedValue: String,
            expectedIsPercent: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "set_volume", input)

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedValue, intent.params["value"], "value for '$input'")
            assertEquals(expectedIsPercent, intent.params["is_percent"], "is_percent for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#volumeClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val regexResult = regexOnlyRouter.route(input)
            val hybridResult = hybridRouter.route(input)
            assertFallThrough(regexResult, input)
            assertClassifierOrFallthrough(hybridResult, "set_volume", input)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // WIFI TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Toggle WiFi")
    inner class ToggleWifi {

        @ParameterizedTest(name = "Regex ON: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#wifiOnRegexPhrases")
        fun `should match wifi on via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "toggle_wifi", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("on", intent.params["state"], "state for '$input'")
        }

        @ParameterizedTest(name = "Regex OFF: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#wifiOffRegexPhrases")
        fun `should match wifi off via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "toggle_wifi", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("off", intent.params["state"], "state for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#wifiClassifierPhrases")
        fun `should match wifi via classifier`(input: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, "toggle_wifi", input)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // BLUETOOTH TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Toggle Bluetooth")
    inner class ToggleBluetooth {

        @ParameterizedTest(name = "Regex ON: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#bluetoothOnRegexPhrases")
        fun `should match bluetooth on via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "toggle_bluetooth", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("on", intent.params["state"], "state for '$input'")
        }

        @ParameterizedTest(name = "Regex OFF: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#bluetoothOffRegexPhrases")
        fun `should match bluetooth off via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "toggle_bluetooth", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("off", intent.params["state"], "state for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#bluetoothClassifierPhrases")
        fun `should match bluetooth via classifier`(input: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, "toggle_bluetooth", input)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // AIRPLANE MODE TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Toggle Airplane Mode")
    inner class ToggleAirplaneMode {

        @ParameterizedTest(name = "Regex ON: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#airplaneModeOnRegexPhrases")
        fun `should match airplane mode on via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "toggle_airplane_mode", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("on", intent.params["state"], "state for '$input'")
        }

        @ParameterizedTest(name = "Regex OFF: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#airplaneModeOffRegexPhrases")
        fun `should match airplane mode off via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "toggle_airplane_mode", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("off", intent.params["state"], "state for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#airplaneModeClassifierPhrases")
        fun `should match airplane mode via classifier`(input: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, "toggle_airplane_mode", input)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // HOTSPOT TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Toggle Hotspot")
    inner class ToggleHotspot {

        @ParameterizedTest(name = "Regex ON: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#hotspotOnRegexPhrases")
        fun `should match hotspot on via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "toggle_hotspot", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("on", intent.params["state"], "state for '$input'")
        }

        @ParameterizedTest(name = "Regex OFF: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#hotspotOffRegexPhrases")
        fun `should match hotspot off via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "toggle_hotspot", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("off", intent.params["state"], "state for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#hotspotClassifierPhrases")
        fun `should match hotspot via classifier`(input: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, "toggle_hotspot", input)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // MEDIA TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Play Plex")
    inner class PlayPlex {

        @ParameterizedTest(name = "Regex: \"{0}\" → title={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#playPlexRegexPhrases")
        fun `should match via regex with correct title`(input: String, expectedTitle: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "play_plex", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedTitle, intent.params["title"], "title for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#playPlexClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, "play_plex", input)
        }
    }

    @Nested
    @DisplayName("Play YouTube")
    inner class PlayYoutube {

        @ParameterizedTest(name = "Regex: \"{0}\" → query={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#playYoutubeRegexPhrases")
        fun `should match via regex with correct query`(input: String, expectedQuery: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "play_youtube", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedQuery, intent.params["query"], "query for '$input'")
        }
    }

    @Nested
    @DisplayName("Play Spotify")
    inner class PlaySpotify {

        @ParameterizedTest(name = "Regex: \"{0}\" → query={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#playSpotifyRegexPhrases")
        fun `should match via regex with correct query`(input: String, expectedQuery: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "play_spotify", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedQuery, intent.params["query"], "query for '$input'")
        }
    }

    @Nested
    @DisplayName("Play Netflix")
    inner class PlayNetflix {

        @ParameterizedTest(name = "Regex: \"{0}\" → query={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#playNetflixRegexPhrases")
        fun `should match via regex with correct query`(input: String, expectedQuery: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "play_netflix", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedQuery, intent.params["query"], "query for '$input'")
        }
    }

    @Nested
    @DisplayName("Open App")
    inner class OpenApp {

        @ParameterizedTest(name = "Regex: \"{0}\" → app_name={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#openAppRegexPhrases")
        fun `should match via regex with correct app_name`(input: String, expectedApp: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "open_app", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedApp, intent.params["app_name"], "app_name for '$input'")
        }

        @ParameterizedTest(name = "NeedsSlot: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#openAppNeedsSlotPhrases")
        fun `should return NeedsSlot for bare open-app phrases missing app name`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("open_app", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals("app_name", needsSlot.missingSlot.name, "missing slot for '$input'")
        }
    }

    @Nested
    @DisplayName("Play Media Album")
    inner class PlayMediaAlbum {

        @ParameterizedTest(name = "Regex: \"{0}\" → album={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#playAlbumRegexPhrases")
        fun `should match via regex with correct album`(input: String, expectedAlbum: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "play_media_album", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedAlbum, intent.params["album"], "album for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#playAlbumClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, "play_media_album", input)
        }
    }

    @Nested
    @DisplayName("Play Media Playlist")
    inner class PlayMediaPlaylist {

        @ParameterizedTest(name = "Regex: \"{0}\" → playlist={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#playPlaylistRegexPhrases")
        fun `should match via regex with correct playlist`(input: String, expectedPlaylist: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "play_media_playlist", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedPlaylist, intent.params["playlist"], "playlist for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#playPlaylistClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, "play_media_playlist", input)
        }
    }

    @Nested
    @DisplayName("Play Media")
    inner class PlayMedia {

        @ParameterizedTest(name = "Regex: \"{0}\" → query={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#playMediaRegexPhrases")
        fun `should match via regex with correct query`(input: String, expectedQuery: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "play_media", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedQuery, intent.params["query"], "query for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#playMediaClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, "play_media", input)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // TWO-PASS FALLBACK REGRESSION TESTS (#555)
    // Verify that specific patterns always beat catch-all fallback patterns
    // (play_media, terse smart_home_on/off), regardless of declaration order.
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Two-Pass Fallback Regression (#555)")
    inner class TwoPassFallbackRegression {

        // Test #131: "play the next one" must route to next_track, not play_media.
        @Test
        fun `play the next one routes to next_track not play_media`() {
            val result = regexOnlyRouter.route("play the next one")
            assertRegexMatch(result, "next_track", "play the next one")
        }

        // Test #131 variant
        @Test
        fun `play next song routes to next_track not play_media`() {
            val result = regexOnlyRouter.route("play next song")
            assertRegexMatch(result, "next_track", "play next song")
        }

        // Test #137: "play the previous track" must route to previous_track, not play_media.
        @Test
        fun `play the previous track routes to previous_track not play_media`() {
            val result = regexOnlyRouter.route("play the previous track")
            assertRegexMatch(result, "previous_track", "play the previous track")
        }

        // Test #137 variant
        @Test
        fun `play previous song routes to previous_track not play_media`() {
            val result = regexOnlyRouter.route("play previous song")
            assertRegexMatch(result, "previous_track", "play previous song")
        }

        // Test #125: "hold on" must NOT route to smart_home_on.
        // Expected: FallThrough or ClassifierMatch (never RegexMatch smart_home_on).
        @Test
        fun `hold on does not route to smart_home_on`() {
            val result = regexOnlyRouter.route("hold on")
            assertNotEquals(
                "smart_home_on",
                (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.intentName,
                "\"hold on\" must not match smart_home_on",
            )
        }

        // Smart home catch-all still fires for unambiguous device inputs.
        @Test
        fun `lights on still routes to smart_home_on via fallback`() {
            val result = regexOnlyRouter.route("lights on")
            assertRegexMatch(result, "smart_home_on", "lights on")
        }

        @Test
        fun `heater off still routes to smart_home_off via fallback`() {
            val result = regexOnlyRouter.route("heater off")
            assertRegexMatch(result, "smart_home_off", "heater off")
        }

        // #1317: "set ... on/off" DND forms fell through the terse smart_home fallback
        // (`^(?!…)(.+?)\s+on$`) and routed to smart_home_on with device "set do not disturb".
        @ParameterizedTest(name = "DND set-verb ON: \"{0}\"")
        @ValueSource(
            strings = [
                "Set do not disturb on",
                "set do not disturb mode on",
                "set dnd on",
                "turn do not disturb on",
            ],
        )
        fun `set do not disturb on routes to toggle_dnd_on not smart home`(input: String) {
            assertRegexMatch(regexOnlyRouter.route(input), "toggle_dnd_on", input)
        }

        @ParameterizedTest(name = "DND set-verb OFF: \"{0}\"")
        @ValueSource(
            strings = [
                "Set do not disturb off",
                "set do not disturb mode off",
                "set dnd off",
                "turn do not disturb off",
            ],
        )
        fun `set do not disturb off routes to toggle_dnd_off not smart home`(input: String) {
            assertRegexMatch(regexOnlyRouter.route(input), "toggle_dnd_off", input)
        }

        // Shared-path guard: the new DND rule must not capture ordinary device "set ... on/off".
        @ParameterizedTest(name = "smart home set-verb: \"{0}\"")
        @ValueSource(strings = ["set the lamp on", "set the kitchen light on", "turn on bedroom light", "switch on the fan", "turn off bedroom light"])
        fun `smart home commands still route to smart home after DND set-verb fix`(input: String) {
            val expected = if (input.contains("off")) "smart_home_off" else "smart_home_on"
            assertRegexMatch(regexOnlyRouter.route(input), expected, input)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // NAVIGATION TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Navigate To")
    inner class NavigateTo {

        @ParameterizedTest(name = "Regex: \"{0}\" → destination={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#navigateToRegexPhrases")
        fun `should match via regex with correct destination`(
            input: String,
            expectedDestination: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "navigate_to", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedDestination, intent.params["destination"], "destination for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#navigateToClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, "navigate_to", input)
        }

        @ParameterizedTest(name = "NeedsSlot: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#navigateToNeedsSlotPhrases")
        fun `should return NeedsSlot for bare navigate phrases missing destination`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("navigate_to", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals("destination", needsSlot.missingSlot.name, "missing slot for '$input'")
        }

        @ParameterizedTest(name = "Must not steal: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#navigateToMustNotStealPhrases")
        fun `regex navigation must not steal conversational drive phrasing`(input: String) {
            val result = regexOnlyRouter.route(input)
            val isStolen = result is QuickIntentRouter.RouteResult.RegexMatch &&
                (result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName == "navigate_to"
            assertFalse(isStolen, "'$input' must not route to navigate_to via regex")
        }
    }

    @Nested
    @DisplayName("Find Nearby")
    inner class FindNearby {

        @ParameterizedTest(name = "Regex: \"{0}\" → query={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#findNearbyRegexPhrases")
        fun `should match via regex with correct query`(input: String, expectedQuery: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "find_nearby", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedQuery, intent.params["query"], "query for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#findNearbyClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, "find_nearby", input)
        }

        @ParameterizedTest(name = "NeedsSlot: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#findNearbyNeedsSlotPhrases")
        fun `should return NeedsSlot for bare find-nearby phrases missing query`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("find_nearby", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals("query", needsSlot.missingSlot.name, "missing slot for '$input'")
        }

        @ParameterizedTest(name = "Must not steal: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#findNearbyMustNotStealPhrases")
        fun `catch-all must not steal navigation phrases`(input: String) {
            val result = regexOnlyRouter.route(input)
            val isStolen = result is QuickIntentRouter.RouteResult.RegexMatch &&
                (result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName == "find_nearby"
            assertFalse(isStolen, "'$input' must not route to find_nearby via regex")
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // COMMUNICATION TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Make Call")
    inner class MakeCall {

        @ParameterizedTest(name = "Regex: \"{0}\" → contact={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#makeCallRegexPhrases")
        fun `should match via regex with correct contact`(input: String, expectedContact: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "make_call", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedContact, intent.params["contact"], "contact for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#makeCallClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, "make_call", input)
        }

        @ParameterizedTest(name = "NeedsSlot no-contact: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#makeCallNeedsSlotPhrases")
        fun `should return NeedsSlot for bare call phrases missing contact`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("make_call", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals("contact", needsSlot.missingSlot.name, "missing slot for '$input'")
        }
    }

    @Nested
    @DisplayName("Send SMS")
    inner class SendSms {

        @ParameterizedTest(name = "Regex: \"{0}\" → contact={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#sendSmsRegexPhrases")
        fun `should match via regex with correct contact`(input: String, expectedContact: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "send_sms", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedContact, intent.params["contact"], "contact for '$input'")
        }

        @ParameterizedTest(name = "NeedsSlot: \"{0}\" → contact={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#sendSmsNeedsSlotPhrases")
        fun `should return NeedsSlot for contact-only phrases`(input: String, expectedContact: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("send_sms", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals(expectedContact, needsSlot.intent.params["contact"], "contact for '$input'")
            assertEquals("message", needsSlot.missingSlot.name, "missing slot name for '$input'")
        }

        @ParameterizedTest(name = "NeedsSlot no-contact: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#sendSmsNoContactNeedsSlotPhrases")
        fun `should return NeedsSlot for bare send-message phrases missing contact`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("send_sms", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals("contact", needsSlot.missingSlot.name, "missing slot for '$input'")
        }

        @ParameterizedTest(name = "NeedsSlot placeholder-contact: \"{0}\" → message={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#sendSmsPlaceholderContactNeedsSlotPhrases")
        fun `should return NeedsSlot for sms phrases with placeholder recipient`(input: String, expectedMessage: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("send_sms", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals(expectedMessage, needsSlot.intent.params["message"], "message for '$input'")
            assertEquals("contact", needsSlot.missingSlot.name, "missing slot for '$input'")
        }
    }

    @Nested
    @DisplayName("Send Email")
    inner class SendEmail {

        @ParameterizedTest(name = "Regex: \"{0}\" → contact={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#sendEmailRegexPhrases")
        fun `should match via regex with correct contact`(input: String, expectedContact: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "send_email", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedContact, intent.params["contact"], "contact for '$input'")
        }

        @ParameterizedTest(name = "NeedsSlot no-contact: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#sendEmailNoContactNeedsSlotPhrases")
        fun `should return NeedsSlot for bare send-email phrases missing contact`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("send_email", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals("contact", needsSlot.missingSlot.name, "missing slot for '$input'")
        }

        @ParameterizedTest(name = "NeedsSlot placeholder-contact: \"{0}\" → subject={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#sendEmailPlaceholderContactNeedsSlotPhrases")
        fun `should return NeedsSlot for email phrases with placeholder recipient`(input: String, expectedSubject: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("send_email", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals(expectedSubject, needsSlot.intent.params["subject"], "subject for '$input'")
            assertEquals("contact", needsSlot.missingSlot.name, "missing slot for '$input'")
        }

        @ParameterizedTest(name = "NeedsSlot contact/no-subject: \"{0}\" → contact={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#sendEmailContactNoSubjectNeedsSlotPhrases")
        fun `should return NeedsSlot for email phrases with contact but missing subject`(
            input: String, expectedContact: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("send_email", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals(expectedContact, needsSlot.intent.params["contact"], "contact for '$input'")
            assertEquals("subject", needsSlot.missingSlot.name, "missing slot for '$input'")
        }

        @ParameterizedTest(name = "NeedsSlot subject/no-body: \"{0}\" → contact={1}, subject={2}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#sendEmailContactSubjectNoBodyNeedsSlotPhrases")
        fun `should return NeedsSlot for email phrases with contact and subject but missing body`(
            input: String, expectedContact: String, expectedSubject: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("send_email", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals(expectedContact, needsSlot.intent.params["contact"], "contact for '$input'")
            assertEquals(expectedSubject, needsSlot.intent.params["subject"], "subject for '$input'")
            assertEquals("body", needsSlot.missingSlot.name, "missing slot for '$input'")
        }

        @Test
        fun `should exclude body delimiter from explicit email subject`() {
            val result = regexOnlyRouter.route(
                "send an email to Nick with subject Test and body Hello",
            )

            assertRegexMatch(result, "send_email", "explicit subject and body")
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("Nick", intent.params["contact"])
            assertEquals("Test", intent.params["subject"])
            assertEquals("Hello", intent.params["body"])
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // LIST TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Add to List")
    inner class AddToList {

        @ParameterizedTest(name = "Regex: \"{0}\" → item={1}, list={2}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#addToListRegexPhrases")
        fun `should match via regex with correct item and list`(
            input: String,
            expectedItem: String,
            expectedList: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "add_to_list", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedItem, intent.params["item"], "item for '$input'")
            assertEquals(expectedList, intent.params["list_name"], "list_name for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#addToListClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, "add_to_list", input)
        }

        @ParameterizedTest(name = "NeedsSlot: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#addToListNeedsSlotPhrases")
        fun `should return NeedsSlot for bare add-to-list phrases missing item`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("add_to_list", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals("item", needsSlot.missingSlot.name, "missing slot for '$input'")
        }
    }

        @ParameterizedTest(name = "NeedsSlot no-list: \"{0}\" → item={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#addToListMissingListNeedsSlotPhrases")
        fun `should return NeedsSlot for add-to-list phrases missing list name`(input: String, expectedItem: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("add_to_list", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals(expectedItem, needsSlot.intent.params["item"], "item for '$input'")
            assertEquals("list_name", needsSlot.missingSlot.name, "missing slot for '$input'")
        }

    @Nested
    @DisplayName("Create List")
    inner class CreateList {

        @ParameterizedTest(name = "Regex: \"{0}\" → list_name={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#createListRegexPhrases")
        fun `should match via regex with correct list name`(input: String, expectedList: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "create_list", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedList, intent.params["list_name"], "list_name for '$input'")
        }
    }

        @ParameterizedTest(name = "NeedsSlot: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#createListNeedsSlotPhrases")
        fun `should return NeedsSlot for bare create-list phrases missing list name`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("create_list", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals("list_name", needsSlot.missingSlot.name, "missing slot for '$input'")
        }

    @Nested
    @DisplayName("Get List Items")
    inner class GetListItems {

        @ParameterizedTest(name = "Regex: \"{0}\" → list_name={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#getListItemsRegexPhrases")
        fun `should match via regex with correct list name`(input: String, expectedList: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "get_list_items", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedList, intent.params["list_name"], "list_name for '$input'")
        }
        @ParameterizedTest(name = "Store question: \"{0}\" → list_name={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#storeQuestionPhrases")
        fun `routes store questions to list lookup`(input: String, expectedList: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "get_list_items", input)
            val params = (result as QuickIntentRouter.RouteResult.RegexMatch).intent.params
            assertEquals(expectedList, params["list_name"], "list_name for '$input'")
            assertEquals("true", params["fallthrough_on_missing"])
        }

        @ParameterizedTest(name = "Unrelated need question falls through: \"{0}\"")
        @ValueSource(strings = [
            "what do I need to bring to the meeting",
            "what do I need to know about the new store",
            "what should I bring to the shops",
            "what do I need to know about the shops today",
        ])
        fun `does not route unrelated need questions`(input: String) {
            assertInstanceOf(QuickIntentRouter.RouteResult.FallThrough::class.java, regexOnlyRouter.route(input))
        }

    }

    // ═══════════════════════════════════════════════════════════════════════════
    // WEATHER TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Get Weather")
    inner class GetWeather {

        @ParameterizedTest(name = "Regex (city): \"{0}\" → location={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#weatherCityRegexPhrases")
        fun `should match city weather via regex`(input: String, expectedLocation: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "get_weather", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedLocation, intent.params["location"], "location for '$input'")
        }

        @ParameterizedTest(name = "Regex (forecast): \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#weatherForecastRegexPhrases")
        fun `should match multi-day forecast queries via regex`(
            input: String,
            expectedForecastDays: String,
            expectedLocation: String?,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "get_weather", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedForecastDays, intent.params["forecast_days"], "forecast_days for '$input'")
            if (expectedLocation != null) assertEquals(expectedLocation, intent.params["location"], "location for '$input'")
        }


        @ParameterizedTest(name = "Regex (rain): \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#weatherRainRegexPhrases")
        fun `should match rain queries via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "get_weather", input)
        }

        @ParameterizedTest(name = "Regex (tomorrow): \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#weatherTomorrowRegexPhrases")
        fun `should match tomorrow weather queries via regex`(input: String, expectedDay: String?, expectedLocation: String?) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "get_weather", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            if (expectedDay != null) assertEquals(expectedDay, intent.params["day"], "day for '$input'")
            if (expectedLocation != null) assertEquals(expectedLocation, intent.params["location"], "location for '$input'")
        }

        @ParameterizedTest(name = "Regex (temp): \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#weatherTemperatureRegexPhrases")
        fun `should match temperature queries via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "get_weather", input)
        }

        @ParameterizedTest(name = "Regex (UV): \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#weatherUvRegexPhrases")
        fun `should match UV index queries via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "get_weather", input)
        }

        @ParameterizedTest(name = "Regex (AQI): \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#weatherAqiRegexPhrases")
        fun `should match air quality queries via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "get_weather", input)
        }

        @ParameterizedTest(name = "Regex (sunrise/sunset): \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#weatherSunriseRegexPhrases")
        fun `should match sunrise and sunset queries via regex`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "get_weather", input)
        }

        @ParameterizedTest(name = "Semantics (#1453): \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#weatherSemanticMatrix")
        fun `should preserve weather parameter semantics`(
            input: String,
            expectedLocation: String?,
            expectedForecastDays: String?,
            expectedDay: String?,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "get_weather", input)
            val params = (result as QuickIntentRouter.RouteResult.RegexMatch).intent.params
            assertEquals(expectedLocation, params["location"], "location for '$input' (params=$params)")
            assertEquals(expectedForecastDays, params["forecast_days"], "forecast_days for '$input' (params=$params)")
            assertEquals(expectedDay, params["day"], "day for '$input' (params=$params)")
        }

        @Test
        fun `should not add forecast semantics to plain current weather queries`() {
            for (input in listOf("What's the weather?", "What's the weather in Sydney?", "What's the weather today?")) {
                val result = regexOnlyRouter.route(input)
                assertRegexMatch(result, "get_weather", input)
                val params = (result as QuickIntentRouter.RouteResult.RegexMatch).intent.params
                assertNull(params["forecast_days"], "forecast_days for '$input': ${params["forecast_days"]}")
                assertNull(params["day"], "day for '$input': ${params["day"]}")
            }
        }

        @Test
        fun `should set compare only for tomorrow-vs-today comparisons`() {
            for (input in listOf("Will it be hotter in Apia tomorrow than today", "Is tomorrow going to be colder than today in Wellington?")) {
                val result = regexOnlyRouter.route(input)
                assertRegexMatch(result, "get_weather", input)
                assertEquals("true", (result as QuickIntentRouter.RouteResult.RegexMatch).intent.params["compare"], "compare for '$input'")
            }
            for (input in listOf("What's the weather in Apia today and tomorrow", "Is it going to rain today and tomorrow")) {
                val result = regexOnlyRouter.route(input)
                assertRegexMatch(result, "get_weather", input)
                assertNull((result as QuickIntentRouter.RouteResult.RegexMatch).intent.params["compare"], "compare for '$input'")
            }
        }

        @Test
        fun `conditions questions with a non-place tail do not capture a location`() {
            for (input in listOf("Will it be cloudy at night", "Is it humid in here", "Is it sunny in my calendar tomorrow", "Would it be sunny in Spain in July")) {
                val result = regexOnlyRouter.route(input)
                val location = (result as? QuickIntentRouter.RouteResult.RegexMatch)?.intent?.params?.get("location")
                assertNull(location, "location for '$input'")
            }
        }

        @Test
        fun `should never include temporal phrases in the location`() {
            val inputs = listOf(
                "What's the weather in Sydney for the next 5 days",
                "What's the weather in Sydney over the next five days",
                "What's the weather like this week in Auckland",
                "What's the weather in Sydney this week",
                "What's the forecast for Sydney over the next 5 days",
                "What's the weather forecast for Auckland for the next 3 days",
                "What's the weather for Auckland for the next seven days",
                "What's the weather in Apia today and tomorrow",
                "What's the weather in Apia tomorrow and the day after",
                "What's the forecast for Auckland over the weekend",
            )
            for (input in inputs) {
                val result = regexOnlyRouter.route(input)
                assertRegexMatch(result, "get_weather", input)
                val location = (result as QuickIntentRouter.RouteResult.RegexMatch).intent.params["location"]
                assertNotNull(location, "location missing for '$input'")
                val lower = location!!.lowercase()
                for (temporal in listOf("next", "week", "day", "tomorrow")) {
                    assertFalse(lower.contains(temporal), "temporal '$temporal' leaked into location for '$input': $location")
                }
            }
        }

        @Test
        fun `weekend phrases carry explicit weekend semantics not 3-day or day semantics`() {
            // #1455 — the advertised Learn phrase must produce the explicit weekend
            // contract between QIR and the weather skill: period=weekend, location
            // preserved, and never the unspecified-forecast 3-day default or day=tomorrow.
            val weekend = regexOnlyRouter.route("What's the forecast for Bundaberg this weekend?")
            assertRegexMatch(weekend, "get_weather", "What's the forecast for Bundaberg this weekend?")
            val weekendParams = (weekend as QuickIntentRouter.RouteResult.RegexMatch).intent.params
            assertEquals("Bundaberg", weekendParams["location"])
            assertEquals("weekend", weekendParams["period"])
            assertNull(weekendParams["forecast_days"], "weekend must not become a 3-day forecast")
            assertNull(weekendParams["day"], "weekend must not become day=tomorrow")
        }

        @Test
        fun `unsupported dayparts do not deterministically claim current weather`() {
            // #1455 — "this afternoon/evening/morning" have no hourly forecast contract;
            // they must fall through to the free-form path instead of routing to
            // get_weather and silently returning current conditions.
            for (input in listOf(
                "How hot will it be this afternoon?",
                "How cold will it be this evening?",
                "How warm will it be this morning?",
            )) {
                val result = regexOnlyRouter.route(input)
                assertFallThrough(result, input)
            }
        }

        @Test
        fun `daypart wording never routes to get_weather even through location patterns`() {
            // #1455 — the veto is central: daypart wording must not sneak into
            // get_weather through the city/temperature patterns either, where it would
            // be stripped from the location and answered with current conditions.
            for (input in listOf(
                "What's the weather in Sydney this afternoon?",
                "What's the weather forecast for Sydney this evening?",
                "What's the temperature going to be this evening?",
                "temperature in Wellington this morning",
            )) {
                val result = regexOnlyRouter.route(input)
                assertFallThrough(result, input)
            }
        }

        @Test
        fun `today-anchored daypart queries still route deterministically`() {
            // #1455 — the veto must not regress today-anchored value queries whose answer
            // is consistent with the daypart qualifier (sunset this evening = today's
            // sunset, UV/AQI this morning/evening = today's reading).
            for (input in listOf(
                "What time is sunset this evening?",
                "Is the UV high this morning?",
                "Is the air quality good this evening?",
            )) {
                val result = regexOnlyRouter.route(input)
                assertRegexMatch(result, "get_weather", input)
            }
        }

        @Test
        fun `weekend wording works across patterns and never contaminates the location`() {
            // #1455 — every deterministic weekend phrasing must converge on the same
            // explicit weekend contract with a clean location.
            data class Case(val input: String, val expectedLocation: String?)
            val cases = listOf(
                Case("What's the weather in Sydney this weekend?", "Sydney"),
                Case("What's the weather forecast for Sydney this weekend?", "Sydney"),
                Case("What's the forecast for Bundaberg this weekend?", "Bundaberg"),
                Case("How hot will it be this weekend?", null),
            )
            for (case in cases) {
                val result = regexOnlyRouter.route(case.input)
                assertRegexMatch(result, "get_weather", case.input)
                val params = (result as QuickIntentRouter.RouteResult.RegexMatch).intent.params
                assertEquals(case.expectedLocation, params["location"], "location for '${case.input}' (params=$params)")
                assertEquals("weekend", params["period"], "period for '${case.input}' (params=$params)")
                assertNull(params["forecast_days"], "forecast_days for '${case.input}' (params=$params)")
                assertNull(params["day"], "day for '${case.input}' (params=$params)")
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // IMPORTANT DATES TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Important Dates")
    inner class ImportantDates {

        @ParameterizedTest(name = "Save important date: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#importantDateSaveRegexPhrases")
        fun `should match save important date phrases with extracted params`(
            input: String,
            expectedLabel: String,
            expectedDate: String,
        ) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "save_important_date", input)

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedLabel, intent.params["label"], "label for '$input'")
            assertEquals(expectedDate, intent.params["date"], "date for '$input'")
        }

        @ParameterizedTest(name = "NeedsSlot save important date: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#importantDateSaveNeedsSlotPhrases")
        fun `should return NeedsSlot for important date phrases missing date`(input: String, expectedLabel: String) {
            val result = regexOnlyRouter.route(input)
            val needsSlot = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)

            assertEquals("save_important_date", needsSlot.intent.intentName)
            assertEquals("date", needsSlot.missingSlot.name)
            assertEquals(expectedLabel, needsSlot.intent.params["label"])
        }

        @ParameterizedTest(name = "NeedsSlot save important date (no label): \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#importantDateSaveNeedsLabelPhrases")
        fun `should return NeedsSlot for important date phrases where preposition is mistaken for label`(
            input: String,
            expectedDate: String,
        ) {
            val result = regexOnlyRouter.route(input)
            val needsSlot = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)

            assertEquals("save_important_date", needsSlot.intent.intentName)
            assertEquals("label", needsSlot.missingSlot.name)
            assertNull(needsSlot.intent.params["label"], "label should be absent for '$input'")
            assertEquals(expectedDate, needsSlot.intent.params["date"], "date for '$input'")
        }

        @ParameterizedTest(name = "alias normalisation \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#importantDateAliasPhrases")
        fun `should route favourite and special date aliases to save_important_date`(
            input: String,
            expectedLabel: String?,
            expectedDate: String?,
        ) {
            val result = regexOnlyRouter.route(input)
            if (expectedLabel != null && expectedDate != null) {
                val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
                assertEquals("save_important_date", match.intent.intentName)
                assertEquals(expectedLabel, match.intent.params["label"], "label for '$input'")
                assertEquals(expectedDate, match.intent.params["date"], "date for '$input'")
            } else {
                val needsSlot = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result)
                assertEquals("save_important_date", needsSlot.intent.intentName)
            }
        }

        @Test
        fun `alias normalisation does not corrupt labels that contain the aliased phrase`() {
            // "favourite date movie" in the label must route to save_important_date with
            // label="favourite date movie" — alias must NOT apply mid-sentence, so normalizer
            // never sees "important date" and can't strip it to "movie".
            val result = regexOnlyRouter.route("remember my favourite date movie is 25 December")
            val match = assertInstanceOf(QuickIntentRouter.RouteResult.RegexMatch::class.java, result)
            assertEquals("save_important_date", match.intent.intentName, "should still route to save_important_date")
            assertEquals("favourite date movie", match.intent.params["label"], "label must not be corrupted to 'movie'")
            assertEquals("25 December", match.intent.params["date"], "date extracted correctly")
        }

        @Test
        fun `should match list important dates phrase`() {
            assertRegexMatch(regexOnlyRouter.route("list my important dates"), "list_important_dates", "list my important dates")
        }

        @ParameterizedTest(name = "Remove important date: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#importantDateRemoveRegexPhrases")
        fun `should match remove important date phrases`(input: String, expectedLabel: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "remove_important_date", input)

            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedLabel, intent.params["label"], "label for '$input'")
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // SAVE MEMORY TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Save Memory")
    inner class SaveMemory {

        @ParameterizedTest(name = "Regex: \"{0}\" → content={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#saveMemoryRegexPhrases")
        fun `should match via regex with correct content`(input: String, expectedContent: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "save_memory", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedContent, intent.params["content"], "content for '$input'")
        }
    }

        @ParameterizedTest(name = "NeedsSlot: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#saveMemoryNeedsSlotPhrases")
        fun `should return NeedsSlot for bare save-memory phrases missing content`(input: String) {
            val result = regexOnlyRouter.route(input)
            assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result,
                "Expected NeedsSlot for '$input'")
            val needsSlot = result as QuickIntentRouter.RouteResult.NeedsSlot
            assertEquals("save_memory", needsSlot.intent.intentName, "intent for '$input'")
            assertEquals("content", needsSlot.missingSlot.name, "missing slot for '$input'")
        }

        @Test
        fun `should not route remember about me query to save memory`() {
            val result = regexOnlyRouter.route("What do you remember about me")
            assertFallThrough(result, "What do you remember about me")
        }

        @Test
        fun `sequential route calls are independent — memory then time returns get_time, not save_memory`() {
            val router = regexOnlyRouter
            // First call: "remember that I prefer dark mode" → save_memory
            val firstResult = router.route("remember that I prefer dark mode")
            assertRegexMatch(firstResult, "save_memory", "remember that I prefer dark mode")
            val firstIntent = (firstResult as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals("I prefer dark mode", firstIntent.params["content"],
                "content for first call")

            // Second call: "what time is it" → must be get_time, NOT save_memory
            val secondResult = router.route("what time is it")
            assertRegexMatch(secondResult, "get_time", "what time is it")

            // Third call: "what's my battery level" → must be get_battery, NOT save_memory or get_time
            val thirdResult = router.route("what's my battery level")
            assertRegexMatch(thirdResult, "get_battery", "what's my battery level")
        }

    // ═══════════════════════════════════════════════════════════════════════════
    // BRIGHTNESS TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Brightness")
    inner class Brightness {

        @ParameterizedTest(name = "Regex: \"{0}\" → direction={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#brightnessRegexPhrases")
        fun `should match via regex with correct direction`(input: String, expectedDirection: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "set_brightness", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedDirection, intent.params["direction"], "direction for '$input'")
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // SMART HOME TESTS
    // ═══════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Smart Home ON")
    inner class SmartHomeOn {

        @ParameterizedTest(name = "Regex: \"{0}\" → device={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#smartHomeOnRegexPhrases")
        fun `should match via regex with correct device`(input: String, expectedDevice: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "smart_home_on", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedDevice, intent.params["device"], "device for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#smartHomeOnClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, "smart_home_on", input)
        }
    }

    @Nested
    @DisplayName("Smart Home OFF")
    inner class SmartHomeOff {

        @ParameterizedTest(name = "Regex: \"{0}\" → device={1}")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#smartHomeOffRegexPhrases")
        fun `should match via regex with correct device`(input: String, expectedDevice: String) {
            val result = regexOnlyRouter.route(input)
            assertRegexMatch(result, "smart_home_off", input)
            val intent = (result as QuickIntentRouter.RouteResult.RegexMatch).intent
            assertEquals(expectedDevice, intent.params["device"], "device for '$input'")
        }

        @ParameterizedTest(name = "Classifier: \"{0}\"")
        @MethodSource("com.kernel.ai.core.skills.QuickIntentRouterTest#smartHomeOffClassifierPhrases")
        fun `should match via classifier`(input: String) {
            val hybridResult = hybridRouter.route(input)
            assertClassifierOrFallthrough(hybridResult, "smart_home_off", input)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // COVERAGE REPORT — runs all phrasings and prints a summary
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("📊 Full Pipeline Coverage Report")
    fun `coverage report`() {
        data class TestCase(
            val input: String,
            val expectedIntent: String?,
            val category: String,
        )

        val allCases = mutableListOf<TestCase>()

        // Collect all test phrases into one list
        fun addCases(phrases: Stream<Arguments>, intent: String, cat: String) {
            phrases.forEach { allCases.add(TestCase(it.get()[0] as String, intent, cat)) }
        }
        fun addFallthrough(phrases: Stream<Arguments>) {
            phrases.forEach { allCases.add(TestCase(it.get()[0] as String, null, "E4B Fallthrough")) }
        }

        addCases(flashlightOnRegexPhrases(), "toggle_flashlight_on", "Flashlight ON (regex)")
        addCases(flashlightOnClassifierPhrases(), "toggle_flashlight_on", "Flashlight ON (classifier)")
        addCases(flashlightOffRegexPhrases(), "toggle_flashlight_off", "Flashlight OFF (regex)")
        addCases(flashlightOffClassifierPhrases(), "toggle_flashlight_off", "Flashlight OFF (classifier)")
        addCases(alarmRegexPhrases(), "set_alarm", "Alarm (regex)")
        addCases(alarmClassifierPhrases(), "set_alarm", "Alarm (classifier)")
        addCases(timerRegexPhrases(), "set_timer", "Timer (regex)")
        addCases(calendarRegexPhrases(), "create_calendar_event", "Calendar (regex)")
        addCases(timerClassifierPhrases(), "set_timer", "Timer (classifier)")
        addCases(dndOnRegexPhrases(), "toggle_dnd_on", "DND ON (regex)")
        addCases(dndOffRegexPhrases(), "toggle_dnd_off", "DND OFF (regex)")
        // DND classifier has per-row expected intent
        dndClassifierPhrases().forEach {
            val input = it.get()[0] as String
            val intent = it.get()[1] as String
            allCases.add(TestCase(input, intent, "DND (classifier)"))
        }
        addCases(batteryRegexPhrases(), "get_battery", "Battery (regex)")
        addCases(batteryClassifierPhrases(), "get_battery", "Battery (classifier)")
        addCases(dateDiffRegexPhrases(), "get_date_diff", "Date Diff (regex)")
        addCases(calculatorRegexPhrases(), "calculate_arithmetic", "Calculator (regex)")
        addCases(unitConversionCoveragePhrases(), "convert_units", "Unit conversion (regex)")
        addCases(cookingConversionCoveragePhrases(), "convert_cooking_measure", "Cooking conversion (regex)")
        addCases(currencyConversionCoveragePhrases(), "convert_currency", "Currency conversion (regex)")
        addCases(timeRegexPhrases(), "get_time", "Time (regex)")
        addCases(timeClassifierPhrases(), "get_time", "Time (classifier)")
        addCases(volumeRegexPhrases(), "set_volume", "Volume (regex)")
        addCases(volumeClassifierPhrases(), "set_volume", "Volume (classifier)")
        addCases(wifiOnRegexPhrases(), "toggle_wifi", "WiFi ON (regex)")
        addCases(wifiOffRegexPhrases(), "toggle_wifi", "WiFi OFF (regex)")
        addCases(wifiClassifierPhrases(), "toggle_wifi", "WiFi (classifier)")
        addCases(bluetoothOnRegexPhrases(), "toggle_bluetooth", "Bluetooth ON (regex)")
        addCases(bluetoothOffRegexPhrases(), "toggle_bluetooth", "Bluetooth OFF (regex)")
        addCases(bluetoothClassifierPhrases(), "toggle_bluetooth", "Bluetooth (classifier)")
        addCases(airplaneModeOnRegexPhrases(), "toggle_airplane_mode", "Airplane Mode ON (regex)")
        addCases(airplaneModeOffRegexPhrases(), "toggle_airplane_mode", "Airplane Mode OFF (regex)")
        addCases(airplaneModeClassifierPhrases(), "toggle_airplane_mode", "Airplane Mode (classifier)")
        addCases(hotspotOnRegexPhrases(), "toggle_hotspot", "Hotspot ON (regex)")
        addCases(hotspotOffRegexPhrases(), "toggle_hotspot", "Hotspot OFF (regex)")
        addCases(hotspotClassifierPhrases(), "toggle_hotspot", "Hotspot (classifier)")
        addCases(playPlexRegexPhrases(), "play_plex", "Play Plex (regex)")
        addCases(playPlexClassifierPhrases(), "play_plex", "Play Plex (classifier)")
        addCases(playYoutubeRegexPhrases(), "play_youtube", "Play YouTube (regex)")
        addCases(playSpotifyRegexPhrases(), "play_spotify", "Play Spotify (regex)")
        addCases(playNetflixRegexPhrases(), "play_netflix", "Play Netflix (regex)")
        addCases(openAppRegexPhrases(), "open_app", "Open App (regex)")
        addCases(playAlbumRegexPhrases(), "play_media_album", "Play Album (regex)")
        addCases(playAlbumClassifierPhrases(), "play_media_album", "Play Album (classifier)")
        addCases(playPlaylistRegexPhrases(), "play_media_playlist", "Play Playlist (regex)")
        addCases(playPlaylistClassifierPhrases(), "play_media_playlist", "Play Playlist (classifier)")
        addCases(playMediaRegexPhrases(), "play_media", "Play Media (regex)")
        addCases(playMediaClassifierPhrases(), "play_media", "Play Media (classifier)")
        addCases(navigateToRegexPhrases(), "navigate_to", "Navigate To (regex)")
        addCases(navigateToClassifierPhrases(), "navigate_to", "Navigate To (classifier)")
        addCases(findNearbyRegexPhrases(), "find_nearby", "Find Nearby (regex)")
        addCases(findNearbyClassifierPhrases(), "find_nearby", "Find Nearby (classifier)")
        addCases(makeCallRegexPhrases(), "make_call", "Make Call (regex)")
        addCases(makeCallNeedsSlotPhrases(), "make_call", "Make Call (needs slot)")
        addCases(makeCallClassifierPhrases(), "make_call", "Make Call (classifier)")
        addCases(sendSmsRegexPhrases(), "send_sms", "Send SMS (regex)")
        addCases(sendSmsNeedsSlotPhrases(), "send_sms", "Send SMS (needs slot)")
        addCases(sendEmailRegexPhrases(), "send_email", "Send Email (regex)")
        addCases(sendEmailNoContactNeedsSlotPhrases(), "send_email", "Send Email (needs slot: contact)")
        addCases(sendEmailContactNoSubjectNeedsSlotPhrases(), "send_email", "Send Email (needs slot: subject)")
        addCases(sendEmailContactSubjectNoBodyNeedsSlotPhrases(), "send_email", "Send Email (needs slot: body)")
        addCases(calendarNeedsTitlePhrases(), "create_calendar_event", "Calendar (needs slot: title)")
        addCases(calendarNeedsDatePhrases(), "create_calendar_event", "Calendar (needs slot: date)")
        addCases(addToListRegexPhrases(), "add_to_list", "Add to List (regex)")
        addCases(addToListNeedsSlotPhrases(), "add_to_list", "Add to List (needs slot: item)")
        addCases(addToListMissingListNeedsSlotPhrases(), "add_to_list", "Add to List (needs slot: list)")
        addCases(addToListClassifierPhrases(), "add_to_list", "Add to List (classifier)")
        addCases(createListRegexPhrases(), "create_list", "Create List (regex)")
        addCases(createListNeedsSlotPhrases(), "create_list", "Create List (needs slot)")
        addCases(getListItemsRegexPhrases(), "get_list_items", "Get List Items (regex)")
        addCases(weatherCityRegexPhrases(), "get_weather", "Weather City (regex)")
        addCases(weatherGpsRegexPhrases(), "get_weather", "Weather GPS (regex)")
        addCases(weatherRainRegexPhrases(), "get_weather", "Weather Rain (regex)")
        addCases(weatherTemperatureRegexPhrases(), "get_weather", "Weather Temperature (regex)")
        addCases(weatherUvRegexPhrases(), "get_weather", "Weather UV (regex)")
        addCases(weatherAqiRegexPhrases(), "get_weather", "Weather AQI (regex)")
        addCases(weatherSunriseRegexPhrases(), "get_weather", "Weather Sunrise/Sunset (regex)")
        addCases(importantDateSaveRegexPhrases(), "save_important_date", "Important Dates Save (regex)")
        addCases(importantDateSaveNeedsSlotPhrases(), "save_important_date", "Important Dates Save (needs slot)")
        addCases(importantDateRemoveRegexPhrases(), "remove_important_date", "Important Dates Remove (regex)")
        addCases(listImportantDatesRegexPhrases(), "list_important_dates", "Important Dates List (regex)")
        addCases(saveMemoryRegexPhrases(), "save_memory", "Save Memory (regex)")
        addCases(saveMemoryNeedsSlotPhrases(), "save_memory", "Save Memory (needs slot)")
        addCases(brightnessRegexPhrases(), "set_brightness", "Brightness (regex)")
        addCases(smartHomeOnRegexPhrases(), "smart_home_on", "Smart Home ON (regex)")
        addCases(smartHomeOnClassifierPhrases(), "smart_home_on", "Smart Home ON (classifier)")
        addCases(smartHomeOffRegexPhrases(), "smart_home_off", "Smart Home OFF (regex)")
        addCases(smartHomeOffClassifierPhrases(), "smart_home_off", "Smart Home OFF (classifier)")
        addFallthrough(e4bFallthroughPhrases())

        val report = StringBuilder()
        report.appendLine()
        report.appendLine("═══════════════════════════════════════════════════════════════════")
        report.appendLine("  TIER 2 INTENT PIPELINE — COVERAGE REPORT")
        report.appendLine("═══════════════════════════════════════════════════════════════════")
        report.appendLine()

        var regexHits = 0
        var classifierHits = 0
        var fallthroughs = 0
        var correctRoute = 0
        var incorrectRoute = 0
        val gaps = mutableListOf<String>()

        for (tc in allCases) {
            val regexResult = regexOnlyRouter.route(tc.input)
            val hybridResult = hybridRouter.route(tc.input)

            val regexMatched = regexResult is QuickIntentRouter.RouteResult.RegexMatch ||
                regexResult is QuickIntentRouter.RouteResult.NeedsSlot
            val hybridMatched = hybridResult is QuickIntentRouter.RouteResult.RegexMatch ||
                hybridResult is QuickIntentRouter.RouteResult.ClassifierMatch ||
                hybridResult is QuickIntentRouter.RouteResult.NeedsSlot

            val routedIntent = when (hybridResult) {
                is QuickIntentRouter.RouteResult.RegexMatch -> hybridResult.intent.intentName
                is QuickIntentRouter.RouteResult.ClassifierMatch -> hybridResult.intent.intentName
                is QuickIntentRouter.RouteResult.FallThrough -> null
                is QuickIntentRouter.RouteResult.NeedsSlot -> hybridResult.intent.intentName
                is QuickIntentRouter.RouteResult.Clauses -> null
            }

            val tier = when {
                regexMatched -> { regexHits++; "REGEX" }
                hybridMatched -> { classifierHits++; "CLASSIFIER" }
                else -> { fallthroughs++; "→ E4B" }
            }

            val correct = if (tc.expectedIntent == null) {
                !hybridMatched // Expected fallthrough, got fallthrough
            } else {
                routedIntent == tc.expectedIntent
            }

            if (correct) correctRoute++ else {
                incorrectRoute++
                gaps.add("  ✗ \"${tc.input}\" — expected ${tc.expectedIntent ?: "E4B"}, got ${routedIntent ?: "E4B"} ($tier)")
            }

            val icon = if (correct) "✓" else "✗"
            val conf = if (hybridResult is QuickIntentRouter.RouteResult.ClassifierMatch) {
                " (%.0f%%)".format(hybridResult.confidence * 100)
            } else ""

            report.appendLine("  $icon [$tier$conf] \"${tc.input}\" → ${routedIntent ?: "E4B fallthrough"}")
        }

        report.appendLine()
        report.appendLine("───────────────────────────────────────────────────────────────────")
        report.appendLine("  SUMMARY")
        report.appendLine("───────────────────────────────────────────────────────────────────")
        report.appendLine("  Total test cases:    ${allCases.size}")
        report.appendLine("  Regex matches:       $regexHits")
        report.appendLine("  Classifier matches:  $classifierHits")
        report.appendLine("  E4B fallthroughs:    $fallthroughs")
        report.appendLine("  Correct routing:     $correctRoute / ${allCases.size} (${100 * correctRoute / allCases.size}%)")
        report.appendLine()

        if (gaps.isNotEmpty()) {
            report.appendLine("  ⚠ GAPS (routed to wrong tier or intent):")
            gaps.forEach { report.appendLine(it) }
            report.appendLine()
        }

        report.appendLine("  Regex coverage:      ${regexHits * 100 / allCases.size}% of inputs")
        report.appendLine("  Regex+Classifier:    ${(regexHits + classifierHits) * 100 / allCases.size}% of inputs")
        report.appendLine("  E4B only:            ${fallthroughs * 100 / allCases.size}% of inputs")
        report.appendLine("═══════════════════════════════════════════════════════════════════")

        println(report.toString())

        // Don't fail the test — this is a diagnostic report
        // But DO warn about incorrect routes
        if (incorrectRoute > 0) {
            System.err.println("⚠ $incorrectRoute inputs routed incorrectly — see report above")
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // TEST DATA — all phrasings
    // ═══════════════════════════════════════════════════════════════════════════

    companion object {

        @JvmStatic
        fun pluralCancelTimerPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("cancel all timers"),
            Arguments.of("stop all timers"),
            Arguments.of("clear all timers"),
            Arguments.of("delete all timers"),
            Arguments.of("cancel my timers"),
            Arguments.of("stop my timers"),
            Arguments.of("cancel both timers"),
            Arguments.of("cancel timers"),
        )

        // ── Flashlight ON ─────────────────────────────────────────────────────

        @JvmStatic
        fun flashlightOnRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("turn on the torch"),
            Arguments.of("turn on the flashlight"),
            Arguments.of("turn the torch on"),
            Arguments.of("turn the flashlight on"),
            Arguments.of("switch on the torch"),
            Arguments.of("switch the flashlight on"),
            Arguments.of("put the torch on"),
            Arguments.of("flashlight on"),
            Arguments.of("torch on"),
            Arguments.of("torch please"),
            Arguments.of("can you turn the flashlight on please"),
            Arguments.of("hey can you switch the light on for me"),
        )

        @JvmStatic
        fun flashlightOnClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("I need some light"),
            Arguments.of("illuminate the room"),
            Arguments.of("light up my phone"),
            Arguments.of("enable the torch"),
            Arguments.of("it's too dark in here"),
            Arguments.of("I can't see anything"),
        )

        // ── Flashlight OFF ────────────────────────────────────────────────────

        @JvmStatic
        fun flashlightOffRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("turn off the torch"),
            Arguments.of("turn off the flashlight"),
            Arguments.of("turn the torch off"),
            Arguments.of("turn the flashlight off"),
            Arguments.of("switch off the flashlight"),
            Arguments.of("flashlight off"),
            Arguments.of("torch off"),
            Arguments.of("can you turn the torch off please"),
        )

        @JvmStatic
        fun flashlightOffClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("lights out"),
            Arguments.of("disable the flashlight"),
            Arguments.of("stop the light"),
            Arguments.of("no more light please"),
        )

        // ── Alarm ─────────────────────────────────────────────────────────────

        @JvmStatic
        fun alarmRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("set an alarm for 7am", "7", "0"),
            Arguments.of("set alarm for 10pm", "22", "0"),
            Arguments.of("set an alarm for 6:30am", "6", "30"),
            Arguments.of("set alarm at 22:00", "22", "0"),
            Arguments.of("set an alarm for 9:05 am", "9", "5"),
            Arguments.of("create an alarm for 5pm", "17", "0"),
            Arguments.of("set alarm for 12pm", "12", "0"),
            Arguments.of("set alarm for 12am", "0", "0"),
            Arguments.of("wake me up at 6am", "6", "0"),
            Arguments.of("wake me up at 7:30pm", "19", "30"),
            Arguments.of("get me up at 5:45am", "5", "45"),
            Arguments.of("alarm for 8pm", "20", "0"),
            Arguments.of("alarm at 3:15pm", "15", "15"),
        )

        @JvmStatic
        fun alarmClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("I need to wake up early tomorrow"),
            Arguments.of("remind me to get up at dawn"),
            Arguments.of("morning alarm please"),
            Arguments.of("can you make sure I'm up by 7"),
            Arguments.of("alarm me for the morning"),
        )

        @JvmStatic
        fun alarmWithDayRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("set an alarm for 10pm thursday", "22", "0", "thursday"),
            Arguments.of("set alarm for 7am monday", "7", "0", "monday"),
            Arguments.of("wake me up at 6am tomorrow", "6", "0", "tomorrow"),
            Arguments.of("alarm for 8pm friday", "20", "0", "friday"),
            Arguments.of("set alarm for 9am sat", "9", "0", "saturday"),
            Arguments.of("set an alarm for 7:30am wed", "7", "30", "wednesday"),
            Arguments.of("set an alarm at 19:00 friday", "19", "0", "friday"),
            Arguments.of("wake me up at 6:30 tomorrow", "6", "30", "tomorrow"),
        )

        @JvmStatic
        fun alarmPhrasesWithoutLabels(): Stream<Arguments> = Stream.of(
            Arguments.of("Set an alarm for 7am tomorrow"),
            Arguments.of("wake me up at 6:30"),
            Arguments.of("wake me up at 6:30 tomorrow"),
            Arguments.of("set an alarm at 7 for the morning"),
            Arguments.of("set an alarm at 7 for tonight"),
            Arguments.of("set an alarm at 7am for the weekend"),
            Arguments.of("set an alarm at 7am for next week"),
            Arguments.of("set an alarm at 7am for weekdays"),
            Arguments.of("set an alarm at 7am for next monday"),
            Arguments.of("set an alarm at 7am for this friday"),
            Arguments.of("set an alarm at 7am for every day"),
            Arguments.of("set an alarm at 7am for daily"),
            Arguments.of("set an alarm at 7am for everyday"),
            Arguments.of("set an alarm at 7am for weekends"),
            Arguments.of("set an alarm at 7am for nights"),
            Arguments.of("set an alarm at 7am for the day"),
            Arguments.of("set an alarm at 7am for the next day"),
            Arguments.of("set an alarm at 7am for a week"),
            Arguments.of("set an alarm at 7am for mondays"),
            Arguments.of("set an alarm at 7am for weeknights"),
            Arguments.of("set an alarm at 7am for each day"),
            Arguments.of("set an alarm at 7am for every other day"),
            Arguments.of("set an alarm at 7am for 2 days"),
            Arguments.of("set an alarm at 7am for 6 hours"),
            Arguments.of("set an alarm at 7am for now"),
            Arguments.of("set an alarm at 7am for later"),
            Arguments.of("set an alarm at 19:00 friday"),
        )

        @JvmStatic
        fun alarmPhrasesWithLabels(): Stream<Arguments> = Stream.of(
            Arguments.of("Set an alarm for 7am called gym", "gym"),
            Arguments.of("set an alarm for 7am tomorrow called gym", "gym"),
            Arguments.of("set an alarm at 7 named gym", "gym"),
            Arguments.of("set an alarm at 7 labelled school run", "school run"),
            Arguments.of("alarm at 7 tomorrow labelled school run", "school run"),
            Arguments.of("set an alarm for 6:30am for work", "work"),
            Arguments.of("set an alarm at 8 for the school run", "school run"),
            Arguments.of("wake me at 5 for the airport", "airport"),
            Arguments.of("set an alarm at 7am for my flight", "my flight"),
            Arguments.of("set an alarm at 7am for work for the team", "work"),
            Arguments.of("set an alarm at 7am for the morning run", "morning run"),
            Arguments.of("set an alarm at 7am for morning run", "morning run"),
            Arguments.of("set an alarm at 7am for night shift", "night shift"),
            Arguments.of("set an alarm at 7am for weekend brunch", "weekend brunch"),
            Arguments.of("set an alarm at 7am for the noon meeting", "noon meeting"),
            Arguments.of("set an alarm at 7am for the evening flight", "evening flight"),
            Arguments.of("set an alarm at 7am for midnight feed", "midnight feed"),
            Arguments.of("set an alarm at 7am for the 8am train", "8am train"),
            Arguments.of("set an alarm at 7am for Sunday school", "sunday school"),
            Arguments.of("set an alarm at 7am for wednesday yoga", "wednesday yoga"),
            Arguments.of("set an alarm at 7am for Monday's meeting", "monday's meeting"),
            Arguments.of("set an alarm at 7am for my birthday", "my birthday"),
        )

        @JvmStatic
        fun alarmPhrasesWithWeekdayLabels(): Stream<Arguments> = Stream.of(
            Arguments.of("set an alarm at 7am for Sunday school", "sunday school"),
            Arguments.of("set an alarm at 7am for wednesday yoga", "wednesday yoga"),
            Arguments.of("set an alarm at 7am for Monday's meeting", "monday's meeting"),
        )


        // ── Timer ─────────────────────────────────────────────────────────────

        @JvmStatic
        fun timerRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("set a timer for 5 minutes", "300"),
            Arguments.of("set timer for 10 mins", "600"),
            Arguments.of("start a timer for 30 seconds", "30"),
            Arguments.of("set a timer for 1 hour", "3600"),
            Arguments.of("set timer for 2 hours", "7200"),
            Arguments.of("start countdown for 90 seconds", "90"),
            Arguments.of("timer for 15 minutes", "900"),
            Arguments.of("5 minute timer", "300"),
            Arguments.of("10 second timer", "10"),
            Arguments.of("set a 2-minute timer", "120"),
            Arguments.of("start a 45-second timer", "45"),
            Arguments.of("set a timer for 1 hour and 30 minutes", "5400"),
            Arguments.of("set timer for 2 hours and 15 minutes", "8100"),
            Arguments.of("set a sixty minute timer", "3600"),
            Arguments.of("Set a sixty minute timer", "3600"),
            Arguments.of("set a seventy minute timer", "4200"),
            Arguments.of("set a six minute timer", "360"),
            Arguments.of("set a twenty minute timer", "1200"),
            Arguments.of("set a forty five minute timer", "2700"),
            Arguments.of("set a forty-five minute timer", "2700"),
            Arguments.of("set of 30 second time", "30"),
            Arguments.of("set a 30 second time", "30"),
            Arguments.of("set a 5 minute time", "300"),
            Arguments.of("set a timer for ten minutes", "600"),
            Arguments.of("set a timer for forty five seconds", "45"),
            Arguments.of("set a timer for half an hour", "1800"),
            Arguments.of("set a timer for eleven minutes", "660"),
            Arguments.of("set a timer for nineteen seconds", "19"),
            Arguments.of("set a timer for twelve minutes", "720"),
            Arguments.of("start a timer for fifty minutes", "3000"),
            Arguments.of("create a timer for thirty-five seconds", "35"),
            Arguments.of("set a timer for ninety minutes", "5400"),
            Arguments.of("set a timer for a minute", "60"),
            Arguments.of("set a timer for two hours", "7200"),
            Arguments.of("set a timer for ten minutes and thirty seconds", "630"),
            Arguments.of("set a timer for one hour and thirty minutes", "5400"),
            Arguments.of("set a timer for an hour and a half", "5400"),
            Arguments.of("set a timer for five hours thirty minutes", "19800"),
            Arguments.of("SET A TIMER FOR TEN MINUTES", "600"),
            Arguments.of("Set a timer for Ten minutes", "600"),
        )

        @JvmStatic
        fun timerClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("time me for a few minutes"),
            Arguments.of("start counting down"),
            Arguments.of("I need a countdown"),
            Arguments.of("count down from 10"),
        )

        @JvmStatic
        fun timerWithLabelRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("set a 2 minute timer called egg", "120", "egg"),
            Arguments.of("5 minute timer called pasta", "300", "pasta"),
            Arguments.of("set timer for 10 minutes named study", "600", "study"),
            Arguments.of("set a timer for 30 seconds labeled workout", "30", "workout"),
            Arguments.of("set a timer for ten minutes called pasta", "600", "pasta"),
            Arguments.of("start a timer for 3 minutes labelled tea", "180", "tea"),
            Arguments.of("5 minute timer for eggs", "300", "eggs"),
        )

        // ── Calendar ───────────────────────────────────────────────────────────

        @JvmStatic
        fun calendarRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("set up a dentist appointment tomorrow at 5pm", "Dentist Appointment", "tomorrow", "5pm"),
            Arguments.of("schedule a team meeting on friday at 2pm", "Team Meeting", "friday", "2pm"),
            Arguments.of("set up a dentist appointment sunday at 3:00 p.m.", "Dentist Appointment", "sunday", "3:00 p.m."),
            Arguments.of("add dentist to my calendar on Friday at 2pm", "Dentist", "friday", "2pm"),
            Arguments.of("put lunch in my calendar tomorrow", "Lunch", "tomorrow", null),
            Arguments.of("add lunch to my calendar on June 9th at 2pm", "Lunch", "9 June", "2pm"),
            Arguments.of("add lunch to my calendar on 9th of June", "Lunch", "9 June", null),
        )

        @JvmStatic
        fun calendarNeedsTitlePhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("set up an appointment"),
            Arguments.of("schedule a meeting"),
            Arguments.of("create an event"),
            Arguments.of("set an appointment for 3:00 p.m. Sunday"),
            Arguments.of("Appointment for 3:00 p.m. Sunday"),
            Arguments.of("Set an appointment up for 3:00 p.m. On Monday"),
            Arguments.of("add something to my calendar"),
        )

        @JvmStatic
        fun calendarNeedsDatePhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("set up a dentist appointment", "Dentist Appointment"),
            Arguments.of("schedule a budget meeting", "Budget Meeting"),
            Arguments.of("add dentist appointment to my calendar", "Dentist Appointment"),
        )

        // ── DND ───────────────────────────────────────────────────────────────

        @JvmStatic
        fun dndOnRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("turn on do not disturb"),
            Arguments.of("enable do not disturb"),
            Arguments.of("turn on dnd"),
            Arguments.of("enable silent mode"),
            Arguments.of("put on quiet mode"),
            Arguments.of("switch on do not disturb"),
        )

        @JvmStatic
        fun dndOffRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("turn off do not disturb"),
            Arguments.of("switch off do not disturb"),
            Arguments.of("turn off dnd"),
            Arguments.of("disable silent mode"),
            Arguments.of("switch off quiet mode"),
        )

        @JvmStatic
        fun dndClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("silence my phone", "toggle_dnd_on"),
            Arguments.of("mute all notifications", "toggle_dnd_on"),
            Arguments.of("go quiet", "toggle_dnd_on"),
            Arguments.of("no notifications please", "toggle_dnd_on"),
            Arguments.of("bring back notifications", "toggle_dnd_off"),
        )

        // ── Battery ───────────────────────────────────────────────────────────

        @JvmStatic
        fun batteryRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("battery level"),
            Arguments.of("battery percentage"),
            Arguments.of("battery status"),
            Arguments.of("what's my battery level"),
            Arguments.of("what is my battery"),
            Arguments.of("how much battery"),
            Arguments.of("how much charge"),
            Arguments.of("charge level"),
            Arguments.of("power remaining"),
            Arguments.of("what's my power at"),
            Arguments.of("check my battery"),
        )

        @JvmStatic
        fun batteryClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("is my battery running low"),
            Arguments.of("do I need to charge"),
            Arguments.of("how much juice do I have left"),
            Arguments.of("is my phone dying"),
            Arguments.of("should I plug in"),
        )

        // ── Time / Date ───────────────────────────────────────────────────────

        @JvmStatic
        fun dateDiffRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("how many days until Christmas"),
            Arguments.of("how long until Christmas"),
            Arguments.of("how many weeks until New Year"),
            Arguments.of("how many days since Easter"),
            Arguments.of("how long since ANZAC Day"),
            Arguments.of("days until anzac"),
            Arguments.of("days until mothers day"),
            Arguments.of("days until father's day"),
            Arguments.of("days until Christmas"),
            Arguments.of("weeks until New Year"),
            Arguments.of("what day of the week is 22 August"),
            Arguments.of("what day is Christmas"),
            Arguments.of("when is ANZAC Day"),
            Arguments.of("when is anzac"),
            Arguments.of("when is mothers day"),
            Arguments.of("when is Easter"),
            // #2436 — "when is" with a date or a known event still routes
            Arguments.of("when is August 22"),
            Arguments.of("when is 22 August"),
            Arguments.of("when is May 5"),
            Arguments.of("when is the 31st of October"),
            Arguments.of("when is 2026-08-22"),
            Arguments.of("when's New Year's Day"),
            Arguments.of("when is Mother's Day"),
            Arguments.of("when is Valentine's Day"),
            Arguments.of("when is Halloween"),
            Arguments.of("when's Christmas"),
            Arguments.of("when is next Friday"),
            Arguments.of("when is mums birthday"),
            Arguments.of("when's payday"),
            Arguments.of("when is My wife’s birthday"),
            Arguments.of("how many days until 2026-08-22"),
            Arguments.of("how long until August 22 2026"),
            // #1227 — date-countdown routing
            Arguments.of("how many weeks until 31 October"),
            Arguments.of("how many weeks until the 31 October"),
            // STT variant: "waits" → "weeks" normalised, ordinal split fixed
            Arguments.of("how many waits until the 30 first of october"),
        )

        /** #2436: "when is/when's" questions with no date or known event target; they are general questions for the model. */
        @JvmStatic
        fun whenNotDateDiffPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("When's the best time to visit"),
            Arguments.of("when's a good time to go"),
            Arguments.of("when is it best to visit Japan"),
            Arguments.of("when's the best time to plant tomatoes"),
        )

        @JvmStatic
        fun dateDiffTargetPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("When's my wife's birthday", "my wife's birthday"),
            Arguments.of("When’s my wife’s birthday", "my wife's birthday"),
            Arguments.of("When’s Easter", "Easter"),
            Arguments.of("when's ANZAC Day", "ANZAC Day"),
            Arguments.of("when is my wife's birthday", "my wife's birthday"),
            Arguments.of("how long's it until Easter", "Easter"),
            Arguments.of("how long is it until Easter", "Easter"),
        )

        @JvmStatic
        fun calculatorRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("245 * 17", "245 * 17"),
            Arguments.of("what is 18.5% of 240", "18.5% of 240"),
            Arguments.of("12 divided by 3", "12 divided by 3"),
            Arguments.of("calculate round(sqrt((25^2)) + abs(-2.6) + (10 % 3), 2)", "round(sqrt((25^2)) + abs(-2.6) + (10 % 3), 2)"),
        )

        @JvmStatic
        fun timeRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("what time is it"),
            Arguments.of("what's the time"),
            Arguments.of("what is the time"),
            Arguments.of("what time is it in London"),
            Arguments.of("what time is it in New York right now"),
            Arguments.of("current time in Auckland"),
            Arguments.of("what's the date"),
            Arguments.of("what is the date"),
            Arguments.of("what's the current time"),
            Arguments.of("what day is it"),
            Arguments.of("what date is it today"),
            Arguments.of("tell me the time"),
            Arguments.of("give me the time"),
            Arguments.of("what is today"),
            Arguments.of("what's today"),
            Arguments.of("what's today's date"),
            Arguments.of("what is today's date"),
            Arguments.of("what's today's day"),
            // year queries
            Arguments.of("what year is it"),
            Arguments.of("what year are we in"),
            Arguments.of("what year is this"),
            Arguments.of("what's the year"),
            Arguments.of("what's the current year"),
            Arguments.of("what is the current year"),
            // "is it still [day]" / "is today [day]"
            Arguments.of("is it still Tuesday"),
            Arguments.of("is it still monday"),
            Arguments.of("is today Friday"),
            Arguments.of("is it Friday today"),
            Arguments.of("is it Monday today"),
            // month / week queries
            Arguments.of("what month is it"),
            Arguments.of("what month are we in"),
            Arguments.of("what week is it"),
            Arguments.of("what week are we in"),
            Arguments.of("what's the month"),
            Arguments.of("what is the current month"),

        )

        @JvmStatic
        fun timeClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("do you know the time"),
            Arguments.of("how late is it"),
            Arguments.of("current date and time"),
        )

        // ── Volume ───────────────────────────────────────────────────────────────

        @JvmStatic
        fun volumeRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("set volume to 50%", "50", "true"),
            Arguments.of("volume 7", "7", "false"),
            Arguments.of("set volume to 7", "7", "false"),
            Arguments.of("turn the volume up to 8", "8", "false"),
            Arguments.of("volume at 60%", "60", "true"),
            Arguments.of("volume to 10", "10", "false"),
            Arguments.of("set volume to 0%", "0", "true"),
            Arguments.of("set volume to 100%", "100", "true"),
            Arguments.of("volume 0", "0", "false"),
            Arguments.of("volume 10", "10", "false"),
            Arguments.of("volume up to 5", "5", "false"),
            Arguments.of("volume down to 3", "3", "false"),
            Arguments.of("turn volume to 9", "9", "false"),
            Arguments.of("volume at 25%", "25", "true"),
            Arguments.of("set volume at 80%", "80", "true"),
        )

        @JvmStatic
        fun volumeClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("can you make it louder"),
            Arguments.of("increase the sound level"),
            Arguments.of("I can't hear anything"),
            Arguments.of("make the music quieter"),
        )

        // ── WiFi ─────────────────────────────────────────────────────────────────

        @JvmStatic
        fun wifiOnRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("turn on wifi"),
            Arguments.of("enable wifi"),
            Arguments.of("enable wi-fi"),
            Arguments.of("switch on wifi"),
            Arguments.of("wifi on"),
            Arguments.of("switch wifi on"),
            Arguments.of("turn on wireless"),
            Arguments.of("enable wireless"),
            Arguments.of("wireless on"),
            Arguments.of("on wifi"),
        )

        @JvmStatic
        fun wifiOffRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("wifi off"),
            Arguments.of("disable wifi"),
            Arguments.of("turn off wifi"),
            Arguments.of("wi-fi off"),
            Arguments.of("disable wi-fi"),
            Arguments.of("off wifi"),
            Arguments.of("turn off wireless"),
            Arguments.of("disable wireless"),
            Arguments.of("wireless off"),
        )

        @JvmStatic
        fun wifiClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("connect to the internet"),
            Arguments.of("I need wireless access"),
            Arguments.of("my wifi isn't working"),
        )

        // ── Bluetooth ─────────────────────────────────────────────────────────────

        @JvmStatic
        fun bluetoothOnRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("turn on bluetooth"),
            Arguments.of("turn on bt"),
            Arguments.of("enable BT"),
            Arguments.of("bluetooth on"),
            Arguments.of("on bluetooth"),
            Arguments.of("turn on BT"),
            Arguments.of("bt on"),
            Arguments.of("on BT"),
        )

        @JvmStatic
        fun bluetoothOffRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("bluetooth off"),
            Arguments.of("disable bluetooth"),
            Arguments.of("turn off bluetooth"),
            Arguments.of("bt off"),
            Arguments.of("off bluetooth"),
            Arguments.of("turn off BT"),
            Arguments.of("off BT"),
            Arguments.of("disable BT"),
        )

        @JvmStatic
        fun bluetoothClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("connect to my headphones"),
            Arguments.of("pair with speaker"),
            Arguments.of("I need to connect wirelessly"),
        )

        // ── Airplane Mode ─────────────────────────────────────────────────────────

        @JvmStatic
        fun airplaneModeOnRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("airplane mode on"),
            Arguments.of("turn on airplane mode"),
            Arguments.of("turn on aeroplane mode"),
            Arguments.of("turn on flight mode"),
            Arguments.of("flight mode on"),
            Arguments.of("enable flight mode"),
            Arguments.of("on airplane mode"),
            Arguments.of("on flight mode"),
        )

        @JvmStatic
        fun airplaneModeOffRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("airplane mode off"),
            Arguments.of("turn off airplane mode"),
            Arguments.of("disable airplane mode"),
            Arguments.of("flight mode off"),
            Arguments.of("turn off flight mode"),
            Arguments.of("disable flight mode"),
            Arguments.of("off airplane mode"),
            Arguments.of("off flight mode"),
        )

        @JvmStatic
        fun airplaneModeClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("I'm boarding a plane"),
            Arguments.of("going offline for a flight"),
        )

        // ── Hotspot ───────────────────────────────────────────────────────────────

        @JvmStatic
        fun hotspotOnRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("activate hotspot"),
            Arguments.of("enable hotspot"),
            Arguments.of("mobile hotspot on"),
            Arguments.of("tethering on"),
            Arguments.of("enable tethering"),
            Arguments.of("hotspot on"),
            Arguments.of("on hotspot"),
            Arguments.of("turn on mobile hotspot"),
            Arguments.of("enable mobile hotspot"),
            Arguments.of("on tethering"),
        )

        @JvmStatic
        fun hotspotOffRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("hotspot off"),
            Arguments.of("disable hotspot"),
            Arguments.of("turn off hotspot"),
            Arguments.of("tethering off"),
            Arguments.of("off hotspot"),
            Arguments.of("turn off mobile hotspot"),
            Arguments.of("disable mobile hotspot"),
            Arguments.of("mobile hotspot off"),
            Arguments.of("off tethering"),
        )

        @JvmStatic
        fun hotspotClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("share my internet connection"),
            Arguments.of("I want to give others wifi"),
            Arguments.of("let my laptop use my data"),
        )

        // ── Media ─────────────────────────────────────────────────────────────────

        @JvmStatic
        fun playPlexRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("play Breaking Bad on Plex", "Breaking Bad"),
            Arguments.of("watch The Office on plex", "The Office"),
            Arguments.of("play Interstellar on Plex", "Interstellar"),
            Arguments.of("watch Stranger Things on Plex", "Stranger Things"),
            Arguments.of("play The Mandalorian on plex", "The Mandalorian"),
            Arguments.of("watch Game of Thrones on Plex", "Game of Thrones"),
        )

        @JvmStatic
        fun playPlexClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("stream something from plex"),
        )

        @JvmStatic
        fun playYoutubeRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("play cat videos on youtube", "cat videos"),
            Arguments.of("watch NZ highlights on YouTube", "NZ highlights"),
            Arguments.of("search cooking tutorials on youtube", "cooking tutorials"),
            Arguments.of("play funny compilations on YouTube", "funny compilations"),
            Arguments.of("watch gaming videos on youtube", "gaming videos"),
            Arguments.of("play music videos on YouTube", "music videos"),
            Arguments.of("search tech reviews on youtube", "tech reviews"),
        )

        @JvmStatic
        fun playSpotifyRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("play Six60 on Spotify", "Six60"),
            Arguments.of("listen to jazz on spotify", "jazz"),
            Arguments.of("play Discover Weekly on Spotify", "Discover Weekly"),
            Arguments.of("listen to rock music on Spotify", "rock music"),
            Arguments.of("play The Weeknd on spotify", "The Weeknd"),
            Arguments.of("listen to chill music on Spotify", "chill music"),
        )

        @JvmStatic
        fun playNetflixRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("play Stranger Things on Netflix", "Stranger Things"),
            Arguments.of("watch The Crown on netflix", "The Crown"),
            Arguments.of("play Squid Game on Netflix", "Squid Game"),
            Arguments.of("watch Breaking Bad on netflix", "Breaking Bad"),
            Arguments.of("play Wednesday on Netflix", "Wednesday"),
            Arguments.of("watch action movies on Netflix", "action movies"),
        )

        @JvmStatic
        fun openAppRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("open YouTube", "YouTube"),
            Arguments.of("launch Spotify", "Spotify"),
            Arguments.of("open the camera app", "camera"),
            Arguments.of("start Chrome", "Chrome"),
            Arguments.of("open Settings", "Settings"),
            Arguments.of("launch Maps", "Maps"),
            Arguments.of("open Gmail", "Gmail"),
            Arguments.of("start Messages", "Messages"),
            Arguments.of("launch Calendar", "Calendar"),
            Arguments.of("open the Photos app", "Photos"),
        )

        @JvmStatic
        fun playAlbumRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("play the album Dark Side of the Moon", "Dark Side of the Moon"),
            Arguments.of("play album Rumours by Fleetwood Mac", "Rumours"),
            Arguments.of("play album Abbey Road", "Abbey Road"),
            Arguments.of("play the album Thriller", "Thriller"),
            Arguments.of("play album Back in Black by AC/DC", "Back in Black"),
            Arguments.of("play the album Hotel California", "Hotel California"),
            Arguments.of("play album Nevermind", "Nevermind"),
        )

        @JvmStatic
        fun playAlbumClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("I want to hear a full album"),
            Arguments.of("put on the whole record"),
        )

        @JvmStatic
        fun playPlaylistRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("play my workout playlist", "workout"),
            Arguments.of("play playlist Chill Vibes", "Chill Vibes"),
            Arguments.of("play the running playlist", "running"),
            Arguments.of("play my sleep playlist", "sleep"),
            Arguments.of("play playlist Morning Jams", "Morning Jams"),
            Arguments.of("play the study playlist", "study"),
            Arguments.of("play my party playlist", "party"),
        )

        @JvmStatic
        fun playPlaylistClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("put on some music for working out"),
        )

        @JvmStatic
        fun playMediaRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("play Bohemian Rhapsody by Queen", "Bohemian Rhapsody"),
            Arguments.of("play Thriller", "Thriller"),
            Arguments.of("play something by Taylor Swift", "something"),
            Arguments.of("play Stairway to Heaven by Led Zeppelin", "Stairway to Heaven"),
            Arguments.of("play Imagine", "Imagine"),
            Arguments.of("play Hotel California by Eagles", "Hotel California"),
            Arguments.of("play Sweet Child O' Mine", "Sweet Child O' Mine"),
            Arguments.of("play Billie Jean by Michael Jackson", "Billie Jean"),
        )

        @JvmStatic
        fun playMediaClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("I want to listen to some music"),
            Arguments.of("put on a song"),
        )

        // ── Navigation ────────────────────────────────────────────────────────────

        @JvmStatic
        fun navigateToRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("navigate to Auckland Airport", "Auckland Airport"),
            Arguments.of("directions to the mall", "the mall"),
            Arguments.of("take me to Countdown", "Countdown"),
            Arguments.of("drive to work", "work"),
            Arguments.of("get me to the hospital", "the hospital"),
            Arguments.of("navigate to the nearest petrol station", "the nearest petrol station"),
            Arguments.of("navigate home", "home"),
            Arguments.of("drive home", "home"),
            Arguments.of("take me home", "home"),
            Arguments.of("directions home", "home"),
            Arguments.of("navigate to 123 Main Street", "123 Main Street"),
            Arguments.of("take me to Brisbane CBD", "Brisbane CBD"),
            Arguments.of("directions to the airport", "the airport"),
            Arguments.of("navigate to the beach", "the beach"),
            Arguments.of("drive to the city", "the city"),
            // E1/E2: "find a route/way/path to X" must route to navigate_to
            Arguments.of("find a route to the airport", "the airport"),
            Arguments.of("find a way home", "home"),
            Arguments.of("find a path to the station", "the station"),
            Arguments.of("find a shortcut to work", "work"),
            Arguments.of("find directions to the museum", "the museum"),
            Arguments.of("find my way home", "home"),
            Arguments.of("find my way to the airport", "the airport"),
        )

        @JvmStatic
        fun navigateToClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("how do I get to the airport"),
            Arguments.of("I need to find my way to downtown"),
        )

        @JvmStatic
        fun navigateToMustNotStealPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("The car wash is 500m from my home. Should I walk or drive there to wash my car"),
            Arguments.of("Should I drive to work tomorrow or take the train?"),
            Arguments.of("If I drive to Auckland tomorrow, will traffic be bad?"),
            Arguments.of("Would it be faster to get directions to the stadium online first?"),
            Arguments.of("Do I need directions to succeed in this job?"),
        )

        @JvmStatic
        fun findNearbyRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("find cafes nearby", "cafes"),
            Arguments.of("find dog parks near me", "dog parks"),
            Arguments.of("show me dog parks on the map", "dog parks"),
            Arguments.of("show me petrol stations close by", "petrol stations"),
            Arguments.of("search for restaurants nearby", "restaurants"),
            Arguments.of("find cafes on the map", "cafes"),
            Arguments.of("look for pharmacies near me", "pharmacies"),
            Arguments.of("find me nearby cafes", "cafes"),
            Arguments.of("find me nearby mcdonalds", "mcdonalds"),
            Arguments.of("show me nearby gas stations", "gas stations"),
            Arguments.of("find nearby restaurants", "restaurants"),
            Arguments.of("locate nearest pharmacy", "pharmacy"),
            Arguments.of("find me cafes nearby", "cafes"),
            Arguments.of("find gyms near me", "gyms"),
            Arguments.of("find banks nearby", "banks"),
            Arguments.of("locate nearest hospital", "hospital"),
            Arguments.of("find coffee shops close by", "coffee shops"),
            Arguments.of("search for supermarkets nearby", "supermarkets"),
            Arguments.of("find ATMs near me", "ATMs"),
            Arguments.of("show nearby supermarkets", "supermarkets"),
            Arguments.of("show nearby cafes", "cafes"),
            // "find me the nearest X" — new pattern
            Arguments.of("find me the nearest wharepaku", "wharepaku"),
            Arguments.of("find me the nearest cafe", "cafe"),
            Arguments.of("find me the nearest petrol station", "petrol station"),
            // D3: "get me the nearest X" must route to find_nearby (not navigate_to)
            Arguments.of("get me the nearest chemist", "chemist"),
            Arguments.of("get me the nearest pharmacy", "pharmacy"),
            Arguments.of("get me the nearest cafe", "cafe"),
            // "I need to find a X" runs find_nearby (ADR-0023 D7, owner ruling 17 Dec 2026): see RouterFramesTest.
            Arguments.of("I need to find a pharmacy", "pharmacy"),
            Arguments.of("I'm looking for a cafe", "cafe"),
            Arguments.of("I am looking for an ATM", "ATM"),
            // Article-capture regression fixes — "find a nearby X" must not capture "a" as query
            Arguments.of("Find a nearby Pharmacy", "Pharmacy"),
            Arguments.of("find a nearby cafe", "cafe"),
            Arguments.of("find the nearby supermarket", "supermarket"),
            Arguments.of("find an nearby ATM", "ATM"),
            // Leading article stripped from lazy "find X nearby" pattern
            Arguments.of("find a chemist nearby", "chemist"),
            Arguments.of("find a pharmacy near me", "pharmacy"),
            Arguments.of("find an ATM nearby", "ATM"),
        )

        @JvmStatic
        fun findNearbyClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("where's the closest supermarket"),
            Arguments.of("is there a cafe around here"),
        )

        @JvmStatic
        fun findNearbyMustNotStealPhrases(): Stream<Arguments> = Stream.of(
            // Navigation phrases must not be claimed by the find_nearby catch-all
            Arguments.of("find a route to the airport"),
            Arguments.of("find a way home"),
            Arguments.of("find a path to the station"),
            Arguments.of("find a shortcut to work"),
            Arguments.of("find directions to the museum"),
            Arguments.of("I need to find a route to Auckland"),
            // D1/D2: "I'm looking for" without article must NOT route to find_nearby
            Arguments.of("I'm looking for my car keys"),
            Arguments.of("I'm looking for information about taniwha"),
            Arguments.of("I am looking for help"),
            Arguments.of("I'm looking for something to do"),
            // "I'm looking for a route/way to X" must NOT route to find_nearby (nav phrase)
            Arguments.of("I'm looking for a route to Auckland"),
            Arguments.of("I'm looking for a way home"),
        )

        // ── Communication ─────────────────────────────────────────────────────────

        @JvmStatic
        fun makeCallRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("call Mum", "Mum"),
            Arguments.of("call John Smith", "John Smith"),
            Arguments.of("ring Dad", "Dad"),
            Arguments.of("dial Sarah", "Sarah"),
            Arguments.of("phone the office", "the office"),
            Arguments.of("call Nick", "Nick"),
            Arguments.of("ring Sarah Jones", "Sarah Jones"),
            Arguments.of("dial emergency services", "emergency services"),
            Arguments.of("phone my boss", "my boss"),
            Arguments.of("call the doctor", "the doctor"),
        )

        @JvmStatic
        fun makeCallClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("get my mum on the line"),
            Arguments.of("I need to speak to John"),
        )

        @JvmStatic
        fun makeCallNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("make a call"),
            Arguments.of("call someone"),
            Arguments.of("ring someone"),
            Arguments.of("dial somebody"),
            Arguments.of("phone anyone"),
            Arguments.of("call anybody"),
            Arguments.of("give somebody a call"),
        )

        @JvmStatic
        fun sendSmsRegexPhrases(): Stream<Arguments> = Stream.of(
            // Phrases that include a message body → full RegexMatch
            Arguments.of("text John saying hello", "John"),
            Arguments.of("send a text to Mum saying I'll be late", "Mum"),
            Arguments.of("sms Sarah saying meet at 5", "Sarah"),
            Arguments.of("text Sarah that I'll be late", "Sarah"),
            Arguments.of("text Nick saying on my way", "Nick"),
            Arguments.of("sms Mike saying call me", "Mike"),
        )

        @JvmStatic
        fun sendSmsNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            // Phrases with only a contact — message body missing → NeedsSlot
            Arguments.of("send message to Dad", "Dad"),
            Arguments.of("send sms to the office", "the office"),
            Arguments.of("send a text to Emily", "Emily"),
            Arguments.of("text my boss", "my boss"),
        )

        @JvmStatic
        fun sendSmsNoContactNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            // Bare send-message phrases — no contact, no body → NeedsSlot(contact)
            Arguments.of("send a message"),
            Arguments.of("send a text"),
            Arguments.of("send a sms"),
        )

        @JvmStatic
        fun sendSmsPlaceholderContactNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("text someone saying hello", "hello"),
            Arguments.of("message somebody that I'll be late", "I'll be late"),
        )

        @JvmStatic
        fun sendEmailNoContactNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            // Bare send-email phrases — no concrete contact → NeedsSlot(contact)
            Arguments.of("send an email"),
            Arguments.of("email someone"),
        )

        @JvmStatic
        fun sendEmailPlaceholderContactNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("email someone about the meeting", "the meeting"),
            Arguments.of("send an email to anybody regarding dinner plans", "dinner plans"),
        )

        @JvmStatic
        fun sendEmailContactNoSubjectNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            // Contact present but no subject → NeedsSlot(subject)
            Arguments.of("send email to Dad", "Dad"),
            Arguments.of("send an email to the team", "the team"),
            Arguments.of("send email to HR", "HR"),
        )

        @JvmStatic
        fun sendEmailContactSubjectNoBodyNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            // Contact + subject present but body missing → NeedsSlot(body)
            Arguments.of("email John about the meeting", "John", "the meeting"),
            Arguments.of("send an email to Sarah regarding project update", "Sarah", "project update"),
            Arguments.of("send an email to my boss about the project", "my boss", "the project"),
        )

        @JvmStatic
        fun sendEmailRegexPhrases(): Stream<Arguments> = Stream.of(
            // Cases with contact, subject, and body → full RegexMatch
            Arguments.of("email John about the meeting body Please review the agenda", "John"),
            Arguments.of("send an email to Sarah about project update body Can we talk tomorrow?", "Sarah"),
            Arguments.of("send an email to my boss about the project body Draft is ready for review", "my boss"),
            Arguments.of("email Nick about dinner plans body Want to eat at seven?", "Nick"),
            Arguments.of("email Sarah regarding the report body I attached the latest version", "Sarah"),
        )

        // ── Lists ─────────────────────────────────────────────────────────────────

        @JvmStatic
        fun addToListRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("add toothpaste to shopping list", "toothpaste", "shopping list"),
            Arguments.of("add milk to the shopping list", "milk", "shopping list"),
            Arguments.of("add eggs to my grocery list", "eggs", "grocery list"),
            Arguments.of("add bread to the to-do list", "bread", "to-do list"),
            Arguments.of("add bananas to shopping list", "bananas", "shopping list"),
            Arguments.of("add butter to the grocery list", "butter", "grocery list"),
            Arguments.of("add cheese to my shopping list", "cheese", "shopping list"),
            Arguments.of("add eggs to my shopping list", "eggs", "shopping list"),
            Arguments.of(
                "Please add golden journey item to the list named Widget test",
                "golden journey item",
                "Widget test",
            ),
            Arguments.of("add milk to the list called Shopping", "milk", "Shopping"),
            Arguments.of("Add milk to Nonexistent List", "milk", "Nonexistent List"),
        )

        @JvmStatic
        fun addToListClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("add eggs to my groceries"),
            Arguments.of("put butter on the shopping list"),
        )

        @JvmStatic
        fun setAlarmNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("create an alarm"),
            Arguments.of("set alarm"),
        )

        @JvmStatic
        fun setTimerNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("set a timer"),
            Arguments.of("start a timer"),
            Arguments.of("set a time"),
            Arguments.of("set a tim"),
            Arguments.of("see a timer"),
            Arguments.of("set timer"),
            Arguments.of("Set a time."),
            Arguments.of("SET A TIMER!"),
        )

        @JvmStatic
        fun openAppNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("start an app"),
            Arguments.of("launch an app"),
        )

        @JvmStatic
        fun navigateToNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("navigate"),
            Arguments.of("get directions"),
        )

        @JvmStatic
        fun findNearbyNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("what's nearby"),
            Arguments.of("find nearby"),
        )

        @JvmStatic
        fun addToListNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("add to my list"),
            Arguments.of("add something to my list"),
            Arguments.of("add something to shopping list"),
            Arguments.of("put something on the list"),
            Arguments.of("put something on my shopping list"),
        )

        @JvmStatic
        fun addToListMissingListNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("add milk to my list", "milk"),
            Arguments.of("add an item to my list", "an item"),
            Arguments.of("add milk to list", "milk"),
            Arguments.of("put eggs on the list", "eggs"),
            Arguments.of("chuck bread on my list", "bread"),
        )

        @JvmStatic
        fun createListRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("create a groceries list", "groceries list"),
            Arguments.of("make a shopping list", "shopping list"),
            Arguments.of("create a todo list", "todo list"),
            Arguments.of("make my chores list", "chores list"),
            Arguments.of("create a meal plan list", "meal plan list"),
            Arguments.of("new packing list", "packing list"),
            Arguments.of("create a list called Camping", "Camping"),
        )

        @JvmStatic
        fun createListNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("create a list"),
            Arguments.of("make a new list"),
            Arguments.of("start my list"),
            Arguments.of("new list"),
        )

        @JvmStatic
        fun getListItemsRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("show my todo list", "todo list"),
            Arguments.of("what's on my shopping list", "shopping list"),
            Arguments.of("what's in my shopping list", "shopping list"),
            Arguments.of("what’s on my shopping list", "shopping list"),
            Arguments.of("display list called shopping", "shopping"),
            Arguments.of("show me my grocery list", "grocery list"),
            Arguments.of("show my grocery list", "grocery list"),
            Arguments.of("read my shopping list", "shopping list"),
            Arguments.of("get my to-do list", "to-do list"),
        )

        @JvmStatic
        fun storeQuestionPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("What do I need to get from the shops", "shops"),
            Arguments.of("what do we need from the shop", "shop"),
            Arguments.of("what do we need from the supermarket", "supermarket"),
            Arguments.of("what do I need to get at the supermarket", "supermarket"),
            Arguments.of("what do I need from the grocery store", "grocery store"),
            Arguments.of("what do I need from the store", "store"),
            Arguments.of("what do I need from the grocer", "grocer"),
            Arguments.of("what do I need to buy at Woolies", "Woolies"),
            Arguments.of("what do I need from Woolworths", "Woolworths"),
            Arguments.of("what do we need from Countdown", "Countdown"),
            Arguments.of("what do I need from New World", "New World"),
            Arguments.of("what do I need from Pak'nSave", "Pak'nSave"),
            Arguments.of("what do I need from Pak n Save", "Pak n Save"),
            Arguments.of("what do I need from PakNSave", "PakNSave"),
            Arguments.of("what do I need from Pack and Save", "Pack and Save"),
            Arguments.of("what do I need from Wollies", "Wollies"),
            Arguments.of("what do we need from Four Square", "Four Square"),
            Arguments.of("what do I need from FreshChoice", "FreshChoice"),
            Arguments.of("what do I need from SuperValue", "SuperValue"),
            Arguments.of("what do we need from Coles", "Coles"),
            Arguments.of("what do I need from Aldi", "Aldi"),
            Arguments.of("what do I need from IGA", "IGA"),
            Arguments.of("what do we need from Harris Farm", "Harris Farm"),
            Arguments.of("what do I need from Foodland", "Foodland"),
            Arguments.of("what do I need from Drakes", "Drakes"),
            Arguments.of("what do I need from Costco", "Costco"),
            Arguments.of("what do I need from Bunnings", "Bunnings"),
            Arguments.of("what do I need from Mitre 10", "Mitre 10"),
            Arguments.of("what do I need from Placemakers", "Placemakers"),
            Arguments.of("what do I need from Hammer Hardware", "Hammer Hardware"),
            Arguments.of("what do I need from Total Tools", "Total Tools"),
            Arguments.of("what do I need from the chemist", "chemist"),
            Arguments.of("what do I need from the pharmacy", "pharmacy"),
            Arguments.of("what do I need from Chemist Warehouse", "Chemist Warehouse"),
            Arguments.of("what do we need from Unichem", "Unichem"),
            Arguments.of("what do I need from Life Pharmacy", "Life Pharmacy"),
            Arguments.of("what do I need from Priceline", "Priceline"),
            Arguments.of("what do I need from Amcal", "Amcal"),
            Arguments.of("what do I need from TerryWhite Chemmart", "TerryWhite Chemmart"),
            Arguments.of("what do I need from the shops today", "shops"),
            Arguments.of("what do I need from the shops tomorrow", "shops"),
            Arguments.of("what do we need from the shops this week", "shops"),
            Arguments.of("what do I need from the shops later", "shops"),
            Arguments.of("what do I need from the shops tonight", "shops"),
            Arguments.of("what do I need from the shops on the way home", "shops"),
            Arguments.of("what do we need from Woolies this weekend", "Woolies"),
            Arguments.of("what do I need from my chemist", "chemist"),
            Arguments.of("what do we need from our chemist", "chemist"),
            Arguments.of("what do I need from our shops tomorrow?", "shops"),
            Arguments.of("what do I need from Pak 'n Save", "Pak 'n Save"),
            Arguments.of("what do I need from Pak n' Save", "Pak n' Save"),
            Arguments.of("what do I need from Pak'n Save", "Pak'n Save"),
            Arguments.of("what do I need from the garden centre", "garden centre"),
        )

        // ── Weather ───────────────────────────────────────────────────────────────

        @JvmStatic
        fun weatherCityRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("what's the weather in Auckland", "Auckland"),
            Arguments.of("what's the weather in London", "London"),
            Arguments.of("weather in Wellington", "Wellington"),
            Arguments.of("weather forecast for Paris", "Paris"),
            Arguments.of("how's the weather in Sydney", "Sydney"),
            Arguments.of("What's the weather in Brisbane?", "Brisbane"),
        )

        @JvmStatic
        fun weatherGpsRegexPhrases(): Stream<Arguments> = Stream.of(
            // Existing GPS weather patterns
            Arguments.of("what's the weather"),
            Arguments.of("what is the weather"),
            Arguments.of("weather today"),
            Arguments.of("weather tonight"),
            Arguments.of("how's the weather outside"),
            Arguments.of("weather forecast"),
            // Colloquial variants (#608)
            Arguments.of("how's the weather looking"),
            Arguments.of("what's the weather looking like"),
            Arguments.of("how's the weather out there"),
            Arguments.of("how is the weather looking"),
            Arguments.of("what is the weather looking like"),
            Arguments.of("what's the weather like"),
            Arguments.of("how's the weather like"),
            Arguments.of("What's the weather?"),
            // #1318 — expanded bare/local weather coverage
            Arguments.of("whats the weather"),
            Arguments.of("weather"),
            Arguments.of("weather here"),
            Arguments.of("local weather"),
            Arguments.of("what's the weather here"),
            // #1318 — bare forecast coverage
            Arguments.of("forecast"),
            Arguments.of("what's the forecast"),
            Arguments.of("what is the forecast"),
            Arguments.of("whats the forecast"),
        )

        @JvmStatic
        fun weatherForecastRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("what's the forecast for the next seven days", "7", null),
            Arguments.of("what's the weather forecast for the next seven days", "7", null),
            Arguments.of("how's the weather looking for the next 5 days", "5", null),
            Arguments.of("how is the weather looking for the next five days", "5", null),
            Arguments.of("7 day weather forecast for Brisbane", "7", "Brisbane"),
            Arguments.of("what's the weather forecast for Paris next 4 days", "4", "Paris"),
            // #929: "what's the weather for the next N days" — no "forecast" word (was falling through to LLM)
            Arguments.of("what's the weather for the next 3 days", "3", null),
            Arguments.of("What's the weather for the next 3 days", "3", null),
            Arguments.of("what's the weather for the next seven days", "7", null),
            // Location-aware variants (oracle review #972): city before "next N days"
            Arguments.of("what's the weather for Brisbane next 3 days", "3", "Brisbane"),
            Arguments.of("what's the weather for Paris next 7 days", "7", "Paris"),
            // Location-aware variants: city after "next N days in <city>"
            // Location-aware forecast: "what's the weather forecast for the next N days in <city>"
            Arguments.of("what's the weather forecast for the next 3 days in Paris", "3", "Paris"),
            Arguments.of("what's the weather forecast for the next 5 days in Auckland", "5", "Auckland"),
            Arguments.of("what's the weather for the next 3 days in Paris", "3", "Paris"),
            Arguments.of("what's the weather for the next seven days in Auckland", "7", "Auckland"),
            // Capitalized word variant (lowercase() fix)
            Arguments.of("What's the weather for the next Seven days", "7", null),
            Arguments.of("what's the weather for Brisbane next Seven days", "7", "Brisbane"),
            // "over" preposition variants
            Arguments.of("how's the weather over the next 3 days", "3", null),
            Arguments.of("how is the weather over the next 5 days", "5", null),
            Arguments.of("what's the weather looking like over the next 3 days", "3", null),
            Arguments.of("what's the weather looking like over the next 5 days", "5", null),
            // "over" preposition word-form: "what's the weather over the next few days" (#972)
            Arguments.of("what's the weather over the next few days", "3", null),
            Arguments.of("what's the weather over the next seven days", "7", null),
            // "how's" word-form: "how's the weather for/over the next few/seven days" (Nick bug report)
            Arguments.of("how's the weather for the next few days", "3", null),
            Arguments.of("how's the weather over the next few days", "3", null),
            Arguments.of("how's the weather for the next seven days", "7", null),
            Arguments.of("how is the weather over the next few days", "3", null),
            // "how's" location-aware word-form
            Arguments.of("how's the weather for the next few days in Auckland", "3", "Auckland"),
            Arguments.of("how's the weather over the next seven days in Melbourne", "7", "Melbourne"),
            // Location-aware "over" variants
            Arguments.of("how's the weather over the next 3 days in Paris", "3", "Paris"),
            Arguments.of("what's the weather looking like over the next 5 days in Auckland", "5", "Auckland"),
            Arguments.of("how's the weather looking over the next 3 days in Melbourne", "3", "Melbourne"),
            // Location-aware "over" word-form: "what's the weather over the next few days in <city>" (#972)
            Arguments.of("what's the weather over the next few days in Auckland", "3", "Auckland"),
            Arguments.of("what's the weather over the next seven days in Melbourne", "7", "Melbourne"),
            // "like" preposition variants: "what's the weather like for the next N days" (#974 follow-up)
            Arguments.of("what's the weather like for the next 3 days", "3", null),
            Arguments.of("What's the weather like for the next few days", "3", null),
            Arguments.of("what's the weather like for the next seven days", "7", null),
            // "looking like for" variant: "what's the weather looking like for the next N days" (#974 follow-up)
            Arguments.of("what's the weather looking like for the next 3 days", "3", null),
            Arguments.of("What's the weather looking like for the next few days", "3", null),
            Arguments.of("what's the weather looking like for the next seven days", "7", null),
            // "looking like over" variant (symmetry with "looking like for")
            Arguments.of("what's the weather looking like over the next 3 days", "3", null),
            // Location-aware "like" and "looking like for" variants
            Arguments.of("what's the weather like for the next 3 days in Auckland", "3", "Auckland"),
            Arguments.of("what's the weather looking like for the next few days in Wellington", "3", "Wellington"),
            // Issue #1280 — explicit exact prompt coverage
            Arguments.of("What's the 5 day forecast?", "5", null),
            // #1318 — hyphenated and word-form forecast coverage
            Arguments.of("what's the 5-day forecast", "5", null),
            Arguments.of("5-day forecast", "5", null),
            Arguments.of("five day forecast", "5", null),
            Arguments.of("what's the five day forecast", "5", null),
            Arguments.of("five-day forecast", "5", null),
        )

        @JvmStatic
        fun weatherRainRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("will it rain today"),
            Arguments.of("will it rain"),
            Arguments.of("is it raining"),
            Arguments.of("do I need an umbrella"),
            Arguments.of("chance of rain"),
            // "over" preposition rain variants
            Arguments.of("is it going to rain over the next 5 days"),
            Arguments.of("is it going to rain over the next 3 days"),
            Arguments.of("is it going to rain over the next few days"),
            // Location-aware rain-over variants
            Arguments.of("is it going to rain over the next 5 days in Brisbane"),
            Arguments.of("is it going to rain over the next few days in Auckland"),
            Arguments.of("is it going to rain over the next 3 days in Perth"),
            // "in" preposition rain variants: "is it going to rain in the next N days" (#974 follow-up)
            Arguments.of("is it going to rain in the next 3 days"),
            Arguments.of("is it going to rain in the next few days"),
            Arguments.of("is it going to rain in the next 5 days in Brisbane"),
            Arguments.of("is it going to rain in the next few days in Auckland"),
        )
        @JvmStatic
        fun weatherTomorrowRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("is it going to rain tomorrow", "tomorrow", null),
            Arguments.of("will it rain tomorrow", "tomorrow", null),
            Arguments.of("what's the weather tomorrow", "tomorrow", null),
            Arguments.of("what is the weather tomorrow", "tomorrow", null),
            Arguments.of("tomorrow weather", "tomorrow", null),
            Arguments.of("how's the weather tomorrow", "tomorrow", null),
            Arguments.of("will it be sunny tomorrow", "tomorrow", null),
            Arguments.of("is it going to be cloudy tomorrow", "tomorrow", null),
            Arguments.of("what's the weather in Brisbane tomorrow", "tomorrow", "Brisbane"),
            Arguments.of("tomorrow weather in Auckland", "tomorrow", "Auckland"),
            // New tomorrow patterns (missing from existing set)
            Arguments.of("what's the weather looking like tomorrow", "tomorrow", null),
            Arguments.of("how's the weather looking tomorrow", "tomorrow", null),
            // Location-aware tomorrow variants
            Arguments.of("what's the weather looking like tomorrow in Wellington", "tomorrow", "Wellington"),
            Arguments.of("how's the weather looking tomorrow in Melbourne", "tomorrow", "Melbourne"),
            Arguments.of("how's the weather tomorrow in Sydney", "tomorrow", "Sydney"),
            Arguments.of("is it going to rain tomorrow in Perth", "tomorrow", "Perth"),
        )

        @JvmStatic
        fun weatherTemperatureRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("how hot is it outside"),
            Arguments.of("how cold is it"),
            Arguments.of("what's the temperature"),
            Arguments.of("what's the temperature outside"),
            Arguments.of("how warm is it"),
        )

        @JvmStatic
        fun weatherUvRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("what's the UV index"),
            Arguments.of("what is the UV index"),
            Arguments.of("is the UV high today"),
            Arguments.of("is the UV bad"),
            Arguments.of("UV index today"),
            Arguments.of("how high is the UV"),
        )

        @JvmStatic
        fun weatherAqiRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("what's the air quality"),
            Arguments.of("what is the AQI"),
            Arguments.of("how's the air quality"),
            Arguments.of("air quality today"),
            Arguments.of("is the air clean"),
            Arguments.of("is the air polluted"),
        )

        @JvmStatic
        fun weatherSunriseRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("what time is sunrise"),
            Arguments.of("what time is sunset"),
            Arguments.of("when does the sun rise"),
            Arguments.of("when does the sun set"),
            Arguments.of("sunrise time"),
            Arguments.of("sunset time"),
            Arguments.of("when is sunrise"),
            Arguments.of("when is sunset"),
        )

        /**
         * #1453 — parameter-level weather semantic matrix: (input, expectedLocation,
         * expectedForecastDays, expectedDay). A route to get_weather alone is not
         * enough — the skill contract makes missing params mean "current conditions"
         * or "device GPS", so every row asserts the exact relevant params.
         */
        @JvmStatic
        fun weatherSemanticMatrix(): Stream<Arguments> = Stream.of(
            // CURRENT — no forecast semantics
            Arguments.of("What's the weather?", null, null, null),
            Arguments.of("What's the weather in Sydney?", "Sydney", null, null),
            Arguments.of("What's the weather in Sydney today", "Sydney", null, null),
            // UNSPECIFIED FORECAST — explicit "forecast" without a horizon → 3-day default
            Arguments.of("What's the forecast?", null, "3", null),
            Arguments.of("What's the weather forecast?", null, "3", null),
            Arguments.of("What's the weather forecast for Sydney?", "Sydney", "3", null),
            Arguments.of("What's the forecast for Sydney?", "Sydney", "3", null),
            Arguments.of("Weather forecast for Sydney", "Sydney", "3", null),
            // EXPLICIT N-DAY — location and horizon preserved regardless of ordering
            Arguments.of("What's the forecast for the next 5 days?", null, "5", null),
            Arguments.of("What's the weather in Sydney for the next 5 days?", "Sydney", "5", null),
            Arguments.of("What's the weather for the next 5 days in Sydney?", "Sydney", "5", null),
            Arguments.of("What's the weather in Sydney over the next five days?", "Sydney", "5", null),
            Arguments.of("What's the weather for Sydney next 5 days", "Sydney", "5", null),
            Arguments.of("What's the forecast for Sydney over the next 5 days?", "Sydney", "5", null),
            // FEW DAYS — "next few days" → 3
            Arguments.of("What's the weather over the next few days?", null, "3", null),
            Arguments.of("What's the weather over the next few days in Sydney?", "Sydney", "3", null),
            // TOMORROW — including wording that previously emitted only raw_query
            Arguments.of("What's the weather tomorrow?", null, null, "tomorrow"),
            Arguments.of("What's the weather in Sydney tomorrow?", "Sydney", null, "tomorrow"),
            Arguments.of("How hot will it be tomorrow?", null, null, "tomorrow"),
            Arguments.of("How hot will it be in Sydney tomorrow?", "Sydney", null, "tomorrow"),
            Arguments.of("What's the forecast for tomorrow?", null, null, "tomorrow"),
            // THIS WEEK — historical #255 contract → 7-day horizon
            Arguments.of("What's the weather this week?", null, "7", null),
            Arguments.of("What's the weather like this week in Auckland?", "Auckland", "7", null),
            Arguments.of("What's the weather in Sydney this week?", "Sydney", "7", null),
            // #1471 — "how's/how is the weather this week [in <city>]" must reach get_weather
            // with the same this-week → 7-day contract as the "what's" forms.
            Arguments.of("How's the weather this week in Sydney", "Sydney", "7", null),
            Arguments.of("How is the weather this week in Sydney", "Sydney", "7", null),
            Arguments.of("How's the weather this week?", null, "7", null),
            // Regression: existing weather phrasings on the same seam must stay unchanged.
            Arguments.of("What's the weather this week in Sydney", "Sydney", "7", null),
            Arguments.of("How's the weather", null, null, null),
            Arguments.of("How's the weather today", null, null, null),
            Arguments.of("How's the weather in Sydney", "Sydney", null, null),
            // NAMED METRICS — explicit location must not silently fall back to GPS
            Arguments.of("What's the UV index in Sydney?", "Sydney", null, null),
            Arguments.of("What's the air quality in Sydney?", "Sydney", null, null),
            Arguments.of("When is sunset in Sydney?", "Sydney", null, null),
            Arguments.of("Will it rain in Sydney today?", "Sydney", null, null),
            // #2079 glossary spellings — the conditions place capture accepts macrons, umlauts and ring letters
            Arguments.of("Is it raining in Taupō", "Taupō", null, null),
            Arguments.of("Is it raining in Taupo\u0304", "Taupo\u0304", null, null),
            Arguments.of("Is it raining in Whakatāne today", "Whakatāne", null, null),
            Arguments.of("Is it raining in Ōamaru tomorrow", "Ōamaru", null, "tomorrow"),
            Arguments.of("Is it sunny in Ōtaki", "Ōtaki", null, null),
            Arguments.of("Is it windy in Pūkekohe", "Pūkekohe", null, null),
            Arguments.of("Is it raining in Zürich", "Zürich", null, null),
            Arguments.of("Is it snowing in Åre", "Åre", null, null),
            // Comparison and weekend tails: comma before "please", place after "over the weekend"
            Arguments.of("Will it be hotter in Apia tomorrow than today, please?", "Apia", "2", null),
            Arguments.of("How's the weather over the weekend in Auckland", "Auckland", null, null),
            // #2057 — trailing "for the"/"over the"/"today"/"tomorrow"/"and" never leak into the place
            Arguments.of("What's the weather forecast for Auckland for the next 3 days", "Auckland", "3", null),
            Arguments.of("What is the weather forecast for Auckland over the next 3 days", "Auckland", "3", null),
            Arguments.of("What's the weather for Auckland for the next seven days", "Auckland", "7", null),
            Arguments.of("Forecast for Auckland for the next 3 days", "Auckland", "3", null),
            // #2066 — "today and tomorrow" is a two-day window that starts today (day must not be tomorrow)
            Arguments.of("What's the weather in Apia today and tomorrow", "Apia", "2", null),
            Arguments.of("What's the weather in Apia tomorrow and today", "Apia", "2", null),
            Arguments.of("weather in Apia today and tomorrow", "Apia", "2", null),
            Arguments.of("Will it rain in Apia today and tomorrow?", "Apia", "2", null),
            Arguments.of("What's the weather in Apia today or tomorrow", "Apia", "2", null),
            // #2066 — "tomorrow and the day after" is two days starting tomorrow
            Arguments.of("What's the weather in Apia tomorrow and the day after", "Apia", "2", "tomorrow"),
            // #2066 — day-anchored and conditions phrasings from the issue
            Arguments.of("forecast tomorrow", null, null, "tomorrow"),
            Arguments.of("Is it windy in Wellington", "Wellington", null, null),
            Arguments.of("Is it snowing in Queenstown", "Queenstown", null, null),
            Arguments.of("Will it be windy in Wellington tomorrow", "Wellington", null, "tomorrow"),
            Arguments.of("Is it going to rain this weekend", null, null, null),
            Arguments.of("Will it rain in Sydney over the weekend", "Sydney", null, null),
            // #2066 — bare weekend wording must not capture "the weekend" as a place
            Arguments.of("weather forecast for the weekend", null, null, null),
            // #2033/#2056 — tomorrow-vs-today comparisons: two days, day omitted, answered by the tool's sentence
            Arguments.of("Will it be hotter in Apia tomorrow than today and why", "Apia", "2", null),
            Arguments.of("Will it be hotter in Apia tomorrow than today and why.", "Apia", "2", null),
            Arguments.of("Will it be hotter in Wellington tomorrow than today", "Wellington", "2", null),
            Arguments.of("Will it be colder in Wellington tomorrow than today", "Wellington", "2", null),
            Arguments.of("Will it be hotter tomorrow than today", null, "2", null),
            Arguments.of("Is tomorrow going to be hotter than today", null, "2", null),
            Arguments.of("Will tomorrow be colder than today in Apia", "Apia", "2", null),
            Arguments.of("Will it be hotter in Apia tomorrow than it is today", "Apia", "2", null),
            Arguments.of("Will it be hotter in Apia tomorrow compared to today", "Apia", "2", null),
            Arguments.of("Will it be hotter in Apia tomorrow than today, and why?", "Apia", "2", null),
            Arguments.of("Will it be hotter in Apia tomorrow than today and by how much please", "Apia", "2", null),
            // #2066 — today-and-tomorrow and weekend phrasings with and without a place
            Arguments.of("What's the weather in Apia today and tomorrow please", "Apia", "2", null),
            Arguments.of("What's the weather today and tomorrow", null, "2", null),
            Arguments.of("Is it going to rain today and tomorrow", null, "2", null),
            Arguments.of("What's the weather over the weekend", null, null, null),
            Arguments.of("What's the weather in Auckland next weekend", "Auckland", null, null),
            Arguments.of("What's the weather for Auckland over the next seven days", "Auckland", "7", null),
        )

        // ── Save Memory ──────────────────────────────────────────────────────────

        @JvmStatic
        fun saveMemoryRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("save that we're meeting Tuesday", "we're meeting Tuesday"),
            Arguments.of("remember that my wifi password is 12345", "my wifi password is 12345"),
            Arguments.of("remember my favourite colour is blue", "my favourite colour is blue"),
            Arguments.of("save to memory: important note", "important note"),
            Arguments.of("can you save to memory that my dog is named Xena", "my dog is named Xena"),
            Arguments.of("note that the gate code is 4567", "the gate code is 4567"),
            Arguments.of("store that my doctor is Dr Smith", "my doctor is Dr Smith"),
            // First-person "I" patterns — now routed via regex (lookahead no longer excludes I/I'm)
            Arguments.of("remember that I like dark mode", "I like dark mode"),
            Arguments.of("remember that I prefer dark mode", "I prefer dark mode"),
            Arguments.of("remember that I have a dog named Xena", "I have a dog named Xena"),
            Arguments.of("can you remember that I have a dog named Xena", "I have a dog named Xena"),
            Arguments.of("note that I prefer email", "I prefer email"),
            Arguments.of("don't forget that I like dark mode", "I like dark mode"),
        )
        @JvmStatic
        fun saveMemoryNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("remember something"),
            Arguments.of("save something to memory"),
        )


        @JvmStatic
        fun importantDateAliasPhrases(): Stream<Arguments> = Stream.of(
            // With label + date → RegexMatch
            Arguments.of("save a favourite date for mum's birthday on 15 March", "mum's birthday", "15 March"),
            Arguments.of("save my favorite date for our anniversary on 22 June 2018", "our anniversary", "22 June 2018"),
            Arguments.of("add a special date for freya's birthday 22 August", "freya's birthday", "22 August"),
            // Alias with no label → NeedsSlot(label)
            Arguments.of("save a favourite date for 26th of June", null, null),
            Arguments.of("save a favorite date for 15 March", null, null),
            Arguments.of("add a special date for 22 August", null, null),
            // Alias with date value directly (no "for") → NeedsSlot(label)
            Arguments.of("save favourite date 22 August", null, null),
            Arguments.of("add a special date 15 March", null, null),
            // "day" synonym — full label+date (RegexMatch)
            Arguments.of("save a favourite day for mum's birthday on 15 March", "mum's birthday", "15 March"),
            Arguments.of("add a special day for freya's birthday 22 August", "freya's birthday", "22 August"),
            // "day" synonym — date only (NeedsSlot)
            Arguments.of("save favourite day 22 August", null, null),
            Arguments.of("add a special day for 15 March", null, null),
        )

        @JvmStatic
        fun importantDateSaveRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("remember my mum's birthday is 15 March", "mum's birthday", "15 March"),
            Arguments.of("save our anniversary as 22 June 2018", "our anniversary", "22 June 2018"),
            Arguments.of("don't forget that dad's birthday is March 3", "dad's birthday", "March 3"),
            Arguments.of("my wedding anniversary is 2018-06-22", "wedding anniversary", "2018-06-22"),
            Arguments.of("add important date freya's birthday 22 August", "freya's birthday", "22 August"),
            Arguments.of("add an important date for freya's birthday on 22 August", "freya's birthday", "22 August"),
            Arguments.of("can you remember that Emily's birthday is 19 November", "Emily's birthday", "19 November"),
            Arguments.of("add Emily's birthday as an important date on 19th of November", "Emily's birthday", "19th of November"),
            Arguments.of("remember my birthday is Third of April", "birthday", "Third of April"),
            Arguments.of("my birthday is on the third of april", "birthday", "third of april"),
            // Non-regression: these must still route to save_important_date (not stolen by parking regex)
            Arguments.of("remember that my passport expires on 2027-05-12", "passport expires", "2027-05-12"),
            Arguments.of("remember that Mum's birthday is 3 March", "Mum's birthday", "3 March"),
            Arguments.of("remember that i left my job on 3 March", "i left my job", "3 March"),
        )

        @JvmStatic
        fun importantDateSaveNeedsSlotPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("remember my mum's birthday", "mum's birthday"),
            Arguments.of("save our anniversary", "our anniversary"),
            Arguments.of("add important date freya's birthday", "freya's birthday"),
        )

        @JvmStatic
        fun importantDateSaveNeedsLabelPhrases(): Stream<Arguments> = Stream.of(
            // Preposition-only "label" should be stripped → NeedsSlot for label
            Arguments.of("add important date on 26th of June", "26th of June"),
            Arguments.of("add important date on the 26th of June", "26th of June"),
            Arguments.of("add important date for 22 August", "22 August"),
            Arguments.of("add important date for the 22 August", "22 August"),
            Arguments.of("add an important date on 15 March", "15 March"),
            // "on the" preposition after verb+date phrase
            Arguments.of("save an important date on the 26th of June", "26th of June"),
            // Reverse-order: <date> as important date — no label
            Arguments.of("Save the 26th of June as an important date", "26th of June"),
            Arguments.of("save 22 August as an important date", "22 August"),
            Arguments.of("remember the 15th of March as an important date", "15th of March"),
            // STT mishearing: "as" → "is"
            Arguments.of("Save the 15th of March is an important date", "15th of March"),
            Arguments.of("save 22 August is an important day", "22 August"),
            // "special/favourite day" alias (day synonym)
            Arguments.of("Save the 3rd of April as a special day", "3rd of April"),
            Arguments.of("save 22 August as a favourite day", "22 August"),
            Arguments.of("save 22 August as an important day", "22 August"),
            // STT "is" combined with special/favourite day alias
            Arguments.of("Save the 3rd of April is a special day", "3rd of April"),
            Arguments.of("save 22 August is a favourite day", "22 August"),
        )

        @JvmStatic
        fun unitConversionRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("convert 5 miles to km", "5", "miles", "km"),
            Arguments.of("what is 500 grams in ounces", "500", "grams", "ounces"),
            Arguments.of("60 mph in km/h", "60", "mph", "km/h"),
            Arguments.of("100m to yards", "100", "m", "yards"),
            Arguments.of("convert 2 liters to cups", "2", "liters", "cups"),
            Arguments.of("32 fahrenheit to celsius", "32", "fahrenheit", "celsius"),
            Arguments.of("how many kilometers are 5 miles", "5", "miles", "kilometers"),
            Arguments.of("how many cups are in 2 liters", "2", "liters", "cups"),
            Arguments.of("how many cups in 2 L", "2", "L", "cups"),
            Arguments.of("how many yards in 350 m", "350", "m", "yards"),
            Arguments.of("convert 189 cm to feet and inches", "189", "cm", "inches"),
            Arguments.of("convert 6 feet 2 inches to cm", "74", "inches", "cm"),
            Arguments.of("convert 100 km an hour to metres a second", "100", "kilometers per hour", "metres per second"),
            Arguments.of("How many mills and three quarters of a cup", "0.75", "cup", "ml"),
            Arguments.of("how many mls in 3/4 of a cup", "0.75", "cup", "ml"),
            Arguments.of("how many mill litres are in 2 cups", "2", "cups", "ml"),
            Arguments.of("convert 250 mils to cups", "250", "ml", "cups"),
            Arguments.of("3 and three quarters of a cup to ml", "3.75", "cup", "ml"),
            Arguments.of("2 and 3/4 of a cup to ml", "2.75", "cup", "ml"),
            Arguments.of("how many ml and 3/4 of a cup", "0.75", "cup", "ml"),
        )

        @JvmStatic
        fun noIngredientKitchenUnitPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("convert 3 tbsp to ml"),
            Arguments.of("how many cups are in 2 liters"),
            Arguments.of("convert 500 g to kg"),
            Arguments.of("convert 3 tbsp to cups"),
        )


        @JvmStatic
        fun ingredientQualifiedPhysicalUnitPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("convert 3 lb of flour to grams", "3", "lb", "grams"),
            Arguments.of("how many grams are in 3 lb of flour", "3", "lb", "grams"),
            Arguments.of("convert 8 oz of flour to grams", "8", "oz", "grams"),
            Arguments.of("how many grams are in 8 oz of flour", "8", "oz", "grams"),
            Arguments.of("convert 2 gallons of milk to liters", "2", "gallons", "liters"),
            Arguments.of("how many liters are in 2 gallons of milk", "2", "gallons", "liters"),
        )
        @JvmStatic
        fun unitConversionCoveragePhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("convert 5 miles to km"),
            Arguments.of("what is 500 grams in ounces"),
            Arguments.of("60 mph in km/h"),
            Arguments.of("100m to yards"),
            Arguments.of("convert 2 liters to cups"),
            Arguments.of("32 fahrenheit to celsius"),
            Arguments.of("how many kilometers are 5 miles"),
            Arguments.of("how many cups are in 2 liters"),
            Arguments.of("how many cups in 2 L"),
            Arguments.of("how many yards in 350 m"),
            Arguments.of("convert 189 cm to feet and inches"),
            Arguments.of("convert 6 feet 2 inches to cm"),
            Arguments.of("convert 100 km an hour to metres a second"),
            Arguments.of("convert 3 lb of flour to grams"),
            Arguments.of("convert 8 oz of flour to grams"),
            Arguments.of("how many liters are in 2 gallons of milk"),
        )

        @JvmStatic
        fun cookingConversionRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("how much does 3 tbsp of butter weigh", "3", "tbsp", "butter", "g"),
            Arguments.of("convert 2 cups flour to grams", "2", "cups", "flour", "grams"),
            Arguments.of("how many grams is 250 ml milk", "250", "ml", "milk", "grams"),
            Arguments.of("convert 2 gallons of milk to kilogrammes", "2", "gallons", "milk", "kilogrammes"),
            Arguments.of("how many kilogrammes are in 2 gallons of milk", "2", "gallons", "milk", "kilogrammes"),
            Arguments.of("convert 2 gallons of milk to pounds", "2", "gallons", "milk", "pounds"),
            Arguments.of("how much does 2 gallons of milk weigh", "2", "gallons", "milk", "g"),
            Arguments.of("how much does 2 gallons of milk weigh in pounds", "2", "gallons", "milk", "pounds"),
            Arguments.of("how many pounds does 2 gallons of milk weigh", "2", "gallons", "milk", "pounds"),
            Arguments.of("how many ounces does 3 tbsp of milk weigh", "3", "tbsp", "milk", "ounces"),
            Arguments.of("convert 400 g of milk to gallons", "400", "g", "milk", "gallons"),
            Arguments.of("how many gallons are in 400 g of milk", "400", "g", "milk", "gallons"),
            Arguments.of("convert 2 pounds of milk to gallons", "2", "pounds", "milk", "gallons"),
            Arguments.of("how many gallons are in 2 pounds of milk", "2", "pounds", "milk", "gallons"),
            Arguments.of("convert 400 g plain flour to cups", "400", "g", "plain flour", "cups"),
            Arguments.of("how many cups are in 400 g plain flour", "400", "g", "plain flour", "cups"),
            Arguments.of("convert 1 Australian tablespoon honey to grams", "1", "Australian tablespoon", "honey", "grams"),
            Arguments.of("how many kilograms are in 500 g of butter", "500", "g", "butter", "kilograms"),
            Arguments.of("how many grams are in 1 kg of butter", "1", "kg", "butter", "grams"),
            // Written-out fractional quantities (issue #1018) — normalised to decimals before routing.
            Arguments.of("How much is quarter of a cup of butter in grams", "0.25", "cup", "butter", "grams"),
            Arguments.of("how much is a quarter of a cup of butter in grams", "0.25", "cup", "butter", "grams"),
            Arguments.of("how much is half a cup of butter in grams", "0.5", "cup", "butter", "grams"),
            Arguments.of("convert three quarters of a cup of plain flour to grams", "0.75", "cup", "plain flour", "grams"),
            Arguments.of("how many grams is a quarter of a cup of sugar", "0.25", "cup", "sugar", "grams"),
            Arguments.of("convert two thirds of a cup of milk to grams", "0.666667", "cup", "milk", "grams"),
            Arguments.of("convert an eighth of a cup of butter to grams", "0.125", "cup", "butter", "grams"),
        )

        @JvmStatic
        fun cookingConversionCoveragePhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("how much does 3 tbsp of butter weigh"),
            Arguments.of("convert 2 cups flour to grams"),
            Arguments.of("how many grams is 250 ml milk"),
            Arguments.of("convert 2 gallons of milk to kilogrammes"),
            Arguments.of("how many kilogrammes are in 2 gallons of milk"),
            Arguments.of("convert 2 gallons of milk to pounds"),
            Arguments.of("how much does 2 gallons of milk weigh"),
            Arguments.of("how much does 2 gallons of milk weigh in pounds"),
            Arguments.of("how many pounds does 2 gallons of milk weigh"),
            Arguments.of("how many ounces does 3 tbsp of milk weigh"),
            Arguments.of("convert 400 g of milk to gallons"),
            Arguments.of("how many gallons are in 400 g of milk"),
            Arguments.of("convert 2 pounds of milk to gallons"),
            Arguments.of("how many gallons are in 2 pounds of milk"),
            Arguments.of("convert 400 g plain flour to cups"),
            Arguments.of("how many cups are in 400 g plain flour"),
            Arguments.of("convert 1 Australian tablespoon honey to grams"),
            Arguments.of("convert 3 tbsp of butter to ml"),
            Arguments.of("how many cups are in 500 ml of milk"),
            Arguments.of("convert 500 g of butter to kg"),
            Arguments.of("convert 1 kg of butter to grams"),
        )

        @JvmStatic
        fun ingredientQualifiedUnitConversionPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("convert 3 tbsp of butter to ml", "3", "tbsp", "butter", "ml"),
            Arguments.of("convert 3 tbsp of butter to cups", "3", "tbsp", "butter", "cups"),
            Arguments.of("how many cups are in 500 ml of milk", "500", "ml", "milk", "cups"),
            Arguments.of("convert 500 g of butter to kg", "500", "g", "butter", "kg"),
            Arguments.of("convert 1 kg of butter to grams", "1", "kg", "butter", "grams"),
        )

        @JvmStatic
        fun currencyConversionRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("convert 100 Australian dollars to New Zealand dollars", "100", "Australian dollars", "New Zealand dollars"),
            Arguments.of("100 aud in nzd", "100", "aud", "nzd"),
            Arguments.of("how much is 100 usd in eur", "100", "usd", "eur"),
            Arguments.of("how many euros are in 100 usd", "100", "usd", "euros"),
        )

        @JvmStatic
        fun currencyConversionCoveragePhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("convert 100 Australian dollars to New Zealand dollars"),
            Arguments.of("100 aud in nzd"),
            Arguments.of("how much is 100 usd in eur"),
            Arguments.of("how many euros are in 100 usd"),
        )
        @JvmStatic
        fun listImportantDatesRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("list my important dates"),
            Arguments.of("show me important dates"),
        )

        @JvmStatic
        fun importantDateRemoveRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("remove mum's birthday", "mum's birthday"),
            Arguments.of("forget our anniversary", "our anniversary"),
            Arguments.of("delete dad's birthday from my important dates", "dad's birthday"),
        )

        // ── Brightness ───────────────────────────────────────────────────────────

        @JvmStatic
        fun brightnessRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("increase brightness", "up"),
            Arguments.of("decrease brightness", "down"),
            Arguments.of("turn up the brightness", "up"),
            Arguments.of("turn down the brightness", "down"),
            Arguments.of("dim the brightness", "down"),
            Arguments.of("brighten the screen brightness", "up"),
            Arguments.of("brightness up", "up"),
            Arguments.of("brightness down", "down"),
            Arguments.of("brightness max", "up"),
            Arguments.of("brightness low", "down"),
            Arguments.of("lower the brightness", "down"),
            Arguments.of("raise the brightness", "up"),
        )

        // ── Smart Home ────────────────────────────────────────────────────────────

        @JvmStatic
        fun smartHomeOnRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("turn on bedroom light", "bedroom light"),
            Arguments.of("switch on the fan", "fan"),
            Arguments.of("switch on the air conditioning", "air conditioning"),
            Arguments.of("turn on living room lights", "living room lights"),
            Arguments.of("switch on the heater", "heater"),
            Arguments.of("turn on kitchen light", "kitchen light"),
            Arguments.of("turn on the coffee maker", "coffee maker"),
        )

        @JvmStatic
        fun smartHomeOnClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("I need the lights on"),
            Arguments.of("it's too hot, start the AC"),
        )

        @JvmStatic
        fun smartHomeOffRegexPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("switch off the fan", "fan"),
            Arguments.of("turn off all lights", "all lights"),
            Arguments.of("switch off the heater", "heater"),
            Arguments.of("turn off kitchen light", "kitchen light"),
            Arguments.of("turn off the air conditioning", "air conditioning"),
            Arguments.of("switch off living room lights", "living room lights"),
        )

        @JvmStatic
        fun smartHomeOffClassifierPhrases(): Stream<Arguments> = Stream.of(
            Arguments.of("I'm leaving, turn everything off"),
            Arguments.of("kill all the lights"),
        )

        // ── E4B Fallthrough (complex / conversational) ────────────────────────

        @JvmStatic
        fun e4bFallthroughPhrases(): Stream<Arguments> = Stream.of(
            // Calendar (needs NLU for date/time/title extraction)
            // Wikipedia / knowledge
            Arguments.of("tell me about the history of New Zealand"),
            Arguments.of("who invented the internet"),
            Arguments.of("what is quantum computing"),
            Arguments.of("explain photosynthesis"),
            // Memory
            Arguments.of("what did I tell you about my car"),
            // Navigation
            Arguments.of("how do I get to the airport"),
            // General conversation
            Arguments.of("how are you doing today"),
            // #2436: "when is" questions that are not about a date or event
            Arguments.of("When's the best time to visit"),
            Arguments.of("when's a good time to go"),
            Arguments.of("when is it best to visit Japan"),
            Arguments.of("when's the best time to plant tomatoes"),
            Arguments.of("tell me a joke"),
            Arguments.of("what can you do"),
            Arguments.of("what's the meaning of life"),
            Arguments.of("how do I cook pasta"),
            Arguments.of("explain quantum physics"),
            Arguments.of("write me a poem"),
            Arguments.of("I lost my keys"),
            // Ambiguous — could be many things
            Arguments.of("help me with something"),
            Arguments.of("I'm bored"),
            Arguments.of("what should I do today"),
            Arguments.of("can you help me"),
            // Edge cases — empty / whitespace / single character
            Arguments.of(""),
            Arguments.of("   "),
            Arguments.of("a"),
            // Holiday / recurring date queries — should fall through to E4B (QIR cannot resolve these)
            Arguments.of("what day does Christmas fall on"),
            Arguments.of("what day does New Year fall on this year"),
            Arguments.of("what day does Easter fall on this year"),
            Arguments.of("when is Christmas this year"),
            Arguments.of("what date is Easter this year"),
            Arguments.of("what date is Thanksgiving this year"),
            Arguments.of("what day is New Year's Day this year"),
            // Boundary false-positives — must NOT match QIR date/time patterns
            Arguments.of("what is the monthly cost"),
            Arguments.of("what is the weekly schedule"),
            Arguments.of("what is the year 1984 about"),
            Arguments.of("what is the week's schedule"),
            Arguments.of("what is the month's budget"),
            Arguments.of("is it Friday's episode tonight"),
            Arguments.of("is it Saturday's game on"),
            Arguments.of("what year is this movie set in"),
            Arguments.of("what year is it set in"),
            Arguments.of("what year are we in the sequence"),
            Arguments.of("what month is this charge for"),
            Arguments.of("what month is this invoice for"),
            Arguments.of("what week is this training on"),
            // save_memory — anaphoric references must fall to LLM (#937)
            Arguments.of("save this to memory"),
            Arguments.of("save it to memory"),
            Arguments.of("save that to memory"),
            Arguments.of("save this recipe to memory"),
            Arguments.of("remember that this is important"),
        )
    }
    @Nested
    @DisplayName("add_reminder")
    inner class AddReminderTests {
        @Test
        fun `remind me to buy milk tomorrow at 9am routes to add_reminder`() {
            val result = hybridRouter.route("remind me to buy milk tomorrow at 9am")
            assertRegexMatch(result, "add_reminder", "remind me to buy milk tomorrow at 9am")
        }
        @Test
        fun `remind me about call mom on friday at 5pm routes to add_reminder`() {
            val result = hybridRouter.route("remind me about call mom on friday at 5pm")
            assertRegexMatch(result, "add_reminder", "remind me about call mom on friday at 5pm")
        }
        @Test
        fun `please remind me to water plants tomorrow at 12pm routes to add_reminder`() {
            val result = regexOnlyRouter.route("please remind me to water plants tomorrow at 12pm")
            assertRegexMatch(result, "add_reminder", "please remind me to water plants tomorrow at 12pm")
        }
        @Test
        fun `remind me to call dentist tomorrow asks for the time and keeps the day`() {
            assertNeedsReminderTime(
                regexOnlyRouter.route("remind me to call dentist tomorrow"),
                item = "call dentist",
                day = "tomorrow",
            )
        }

        @Test
        fun `remind me to take out trash monday asks for the time and keeps the day`() {
            assertNeedsReminderTime(
                regexOnlyRouter.route("remind me to take out trash monday"),
                item = "take out trash",
                day = "monday",
            )
        }

        @Test
        fun `remind me to buy milk with a weekday asks for the time and keeps the day`() {
            mapOf(
                "Remind me to buy milk Saturday" to "saturday",
                "Remind me to buy milk Sunday" to "sunday",
                "Remind me to buy milk Fri" to "friday",
                "Remind me to buy milk sat" to "saturday",
                "Remind me to buy milk Sun" to "sunday",
                "Remind me to buy milk next Saturday" to "next saturday",
            ).forEach { (request, day) ->
                assertNeedsReminderTime(regexOnlyRouter.route(request), item = "buy milk", day = day, request = request)
            }
        }

        @Test
        fun `bare reminder requests ask for the item first`() {
            listOf(
                "Set a reminder",
                "Set a reminder.",
                "set reminder",
                "Add a reminder",
                "Make a reminder",
                "Set a remainder",
                "Remind me",
                "Remind me.",
                "Please remind me",
                "Can you remind me?",
            ).forEach { request ->
                val needsSlot = assertInstanceOf(
                    QuickIntentRouter.RouteResult.NeedsSlot::class.java,
                    regexOnlyRouter.route(request),
                    "Expected item slot for '$request'",
                )
                assertEquals("add_reminder", needsSlot.intent.intentName)
                assertEquals("item", needsSlot.missingSlot.name)
                assertEquals(emptyMap<String, String>(), needsSlot.intent.params)
            }
        }

        private fun assertNeedsReminderTime(
            result: QuickIntentRouter.RouteResult,
            item: String,
            day: String,
            request: String = "",
        ) {
            val needsSlot = assertInstanceOf(
                QuickIntentRouter.RouteResult.NeedsSlot::class.java,
                result,
                "Expected time slot for '$request', got $result",
            )
            assertEquals("add_reminder", needsSlot.intent.intentName)
            assertEquals(item, needsSlot.intent.params["item"])
            assertEquals(day, needsSlot.intent.params["day"])
            assertEquals("time", needsSlot.missingSlot.name)
        }
        @Test
        fun `incomplete imperative reminder forms retain item and ask for time`() {
            val requests = listOf(
                "Remind me to buy milk",
                "Please remind me to buy milk",
                "Can you remind me to buy milk?",
                "Set a reminder to buy milk",
                "Remind me about buying milk",
                "Don't let me forget to buy milk",
            )

            requests.forEach { request ->
                val result = regexOnlyRouter.route(request)
                val needsSlot = assertInstanceOf(
                    QuickIntentRouter.RouteResult.NeedsSlot::class.java,
                    result,
                    "Expected slot fill for '$request', got $result",
                )
                assertEquals("add_reminder", needsSlot.intent.intentName)
                assertEquals("buy milk", needsSlot.intent.params["item"])
                assertEquals("time", needsSlot.missingSlot.name)
            }
        }

        @Test
        fun `task-bearing reminder with time first routes to add_reminder`() {
            val result = regexOnlyRouter.route("Remind me tomorrow at 5 pm to buy milk")
            val match = assertInstanceOf(
                QuickIntentRouter.RouteResult.RegexMatch::class.java,
                result,
            )

            assertEquals("add_reminder", match.intent.intentName)
            assertEquals("buy milk", match.intent.params["item"])
            assertEquals("tomorrow", match.intent.params["day"])
            assertEquals("17:00", match.intent.params["time"])
        }

        @Test
        fun `set reminder with time first routes to add_reminder`() {
            val result = regexOnlyRouter.route("Set a reminder for 5 pm tomorrow to buy milk")
            val match = assertInstanceOf(
                QuickIntentRouter.RouteResult.RegexMatch::class.java,
                result,
            )

            assertEquals("add_reminder", match.intent.intentName)
            assertEquals("buy milk", match.intent.params["item"])
            assertEquals("tomorrow", match.intent.params["day"])
            assertEquals("17:00", match.intent.params["time"])
        }

        @Test
        fun `time-only reminder remains a direct add_reminder match`() {
            val result = regexOnlyRouter.route("Remind me to buy milk at 5 pm")
            val match = assertInstanceOf(
                QuickIntentRouter.RouteResult.RegexMatch::class.java,
                result,
            )

            assertEquals("add_reminder", match.intent.intentName)
            assertEquals("buy milk", match.intent.params["item"])
            assertEquals("17:00", match.intent.params["time"])
        }


        @Test
        fun `remind me at 9am asks what to remind, never an alarm`() {
            val result = hybridRouter.route("remind me at 9am")
            val slot = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result, "remind me at 9am")
            assertEquals("add_reminder", slot.intent.intentName)
            assertEquals("item", slot.missingSlot.name)
        }
        @Test
        fun `remind me tomorrow at 7 asks what to remind, never an alarm`() {
            val result = hybridRouter.route("remind me tomorrow at 7")
            val slot = assertInstanceOf(QuickIntentRouter.RouteResult.NeedsSlot::class.java, result, "remind me tomorrow at 7")
            assertEquals("add_reminder", slot.intent.intentName)
            assertEquals("tomorrow", slot.intent.params["day"])
        }
        @Test
        fun `abbreviated weekday fri normalizes to full name`() {
            val result = hybridRouter.route("remind me to call mum fri at 5pm")
            assertRegexMatch(result, "add_reminder", "remind me to call mum fri at 5pm")
            val match = result as QuickIntentRouter.RouteResult.RegexMatch
            assertEquals("friday", match.intent.params["day"])
        }

        @Test
        fun `abbreviated weekday sat normalizes to full name`() {
            val result = hybridRouter.route("remind me to water plants sat at 10am")
            assertRegexMatch(result, "add_reminder", "remind me to water plants sat at 10am")
            val match = result as QuickIntentRouter.RouteResult.RegexMatch
            assertEquals("saturday", match.intent.params["day"])
        }

        @Test
        fun `remind me to call dentist mon asks for the time and keeps the day`() {
            assertNeedsReminderTime(
                hybridRouter.route("remind me to call dentist mon"),
                item = "call dentist",
                day = "monday",
            )
        }

        @Test
        fun `non-reminder phrases fall through to ordinary conversation`() {
            val phrases = listOf(
                "I need to buy milk",
                "Why do I always forget to buy milk?",
                "What is the best time to buy milk?",
            )
            phrases.forEach { phrase ->
                val result = regexOnlyRouter.route(phrase)
                assertFallThrough(result, phrase)
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // ASSERTION HELPERS
    // ═══════════════════════════════════════════════════════════════════════════

    private fun assertRegexMatch(result: QuickIntentRouter.RouteResult, expectedIntent: String, input: String) {
        assertInstanceOf(
            QuickIntentRouter.RouteResult.RegexMatch::class.java,
            result,
            "Expected regex match for '$input', got $result",
        )
        assertEquals(
            expectedIntent,
            (result as QuickIntentRouter.RouteResult.RegexMatch).intent.intentName,
            "Wrong intent for '$input'",
        )
    }

    private fun assertFallThrough(result: QuickIntentRouter.RouteResult, input: String) {
        assertInstanceOf(
            QuickIntentRouter.RouteResult.FallThrough::class.java,
            result,
            "Expected fallthrough for '$input', got $result",
        )
    }

    private fun assertClassifierOrFallthrough(
        result: QuickIntentRouter.RouteResult,
        expectedIntent: String,
        input: String,
    ) {
        // Classifier match with correct intent is ideal
        // Fallthrough is acceptable (gap for real BERT to fill)
        // Wrong intent is a failure
        when (result) {
            is QuickIntentRouter.RouteResult.ClassifierMatch -> {
                assertEquals(expectedIntent, result.intent.intentName, "Classifier wrong intent for '$input'")
            }
            is QuickIntentRouter.RouteResult.FallThrough -> {
                // Acceptable — keyword mock can't handle everything
                // Real BERT-tiny should catch these
            }
            is QuickIntentRouter.RouteResult.RegexMatch -> {
                // Also acceptable if regex catches it
                assertEquals(expectedIntent, result.intent.intentName, "Regex wrong intent for '$input'")
            }
            is QuickIntentRouter.RouteResult.NeedsSlot -> {
                // Regex matched but needs a slot — still counts as routing to the correct intent
                assertEquals(expectedIntent, result.intent.intentName, "NeedsSlot wrong intent for '$input'")
            }
            is QuickIntentRouter.RouteResult.Clauses -> error("a single-intent row must not give Clauses: '$input'")
        }
    }
}
