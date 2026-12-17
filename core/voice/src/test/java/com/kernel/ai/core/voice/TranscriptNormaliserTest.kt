package com.kernel.ai.core.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Tests for [TranscriptNormaliser].
 *
 * Covers acceptance criteria from issues #935, #939, and #1017,
 * plus idempotence and false-negative (no-op) cases.
 */
class TranscriptNormaliserTest {

    // ── #939 — wharepaku ──────────────────────────────────────────────────────

    @Test
    fun `fattybaku becomes wharepaku`() {
        assertEquals(
            "where is the wharepaku",
            TranscriptNormaliser.normalise("where is the fattybaku"),
        )
    }

    @Test
    fun `farah paco becomes wharepaku`() {
        assertEquals(
            "where is the wharepaku",
            TranscriptNormaliser.normalise("where is the farah paco"),
        )
    }

    @Test
    fun `fattypaku becomes wharepaku`() {
        assertEquals(
            "what is a wharepaku",
            TranscriptNormaliser.normalise("what is a fattypaku"),
        )
    }

    @Test
    fun `wharepaku stays wharepaku (idempotent)`() {
        assertEquals(
            "where is the wharepaku",
            TranscriptNormaliser.normalise("where is the wharepaku"),
        )
    }

    // ── #935 — taniwha / kumara / chocka ──────────────────────────────────────

    @Test
    fun `tonifa becomes taniwha`() {
        assertEquals(
            "tell me about taniwha",
            TranscriptNormaliser.normalise("tell me about tonifa"),
        )
    }

    @Test
    fun `tanifa becomes taniwha`() {
        assertEquals(
            "tell me about taniwha",
            TranscriptNormaliser.normalise("tell me about tanifa"),
        )
    }

    @Test
    fun `comrade becomes kumara`() {
        assertEquals(
            "add kumara to my shopping list",
            TranscriptNormaliser.normalise("add comrade to my shopping list"),
        )
    }

    @Test
    fun `chaka becomes chocka`() {
        assertEquals(
            "a chocka block",
            TranscriptNormaliser.normalise("a chaka block"),
        )
    }

    @Test
    fun `kumada becomes kumara`() {
        assertEquals(
            "do you know how to cook kumara",
            TranscriptNormaliser.normalise("do you know how to cook kumada"),
        )
    }

    @Test
    fun `cumbra becomes kumara`() {
        assertEquals(
            "how do I cook kumara",
            TranscriptNormaliser.normalise("how do I cook cumbra"),
        )
    }

    @Test
    fun `cornbra becomes kumara`() {
        assertEquals(
            "do you know how to cook kumara",
            TranscriptNormaliser.normalise("do you know how to cook cornbra"),
        )
    }

    @Test
    fun `fatty pucker becomes wharepaku`() {
        assertEquals(
            "what is a wharepaku",
            TranscriptNormaliser.normalise("what is a fatty pucker"),
        )
    }

    @Test
    fun `fattypucker becomes wharepaku`() {
        assertEquals(
            "what is a wharepaku",
            TranscriptNormaliser.normalise("what is a fattypucker"),
        )
    }


    // ── Edge-case regressions for new patterns ─────────────────────────────────

    @Test
    fun `capitalized Kumada becomes kumara`() {
        assertEquals(
            "I visited kumara-sensei",
            TranscriptNormaliser.normalise("I visited Kumada-sensei"),
        )
    }

    @Test
    fun `possessive kumada becomes possessive kumara`() {
        assertEquals(
            "kumara's texture is smooth",
            TranscriptNormaliser.normalise("kumada's texture is smooth"),
        )
    }

    @Test
    fun `capitalized Fatty Pucker becomes wharepaku`() {
        assertEquals(
            "what is a wharepaku",
            TranscriptNormaliser.normalise("what is a Fatty Pucker"),
        )
    }

    // ── #1017 — Mills / mls ───────────────────────────────────────────────────

    @Test
    fun `300 mls becomes 300 ml in context`() {
        assertEquals(
            "add 250 g of butter and 300 ml of milk to my shopping list",
            TranscriptNormaliser.normalise(
                "add 250 g of butter and 300 mls of milk to my shopping list",
            ),
        )
    }

    @Test
    fun `300 Mills becomes 300 ml`() {
        assertEquals(
            "add 300 ml of milk to my list",
            TranscriptNormaliser.normalise("add 300 Mills of milk to my list"),
        )
    }

    @Test
    fun `200 mils becomes 200 ml`() {
        assertEquals(
            "add 200 ml of cream",
            TranscriptNormaliser.normalise("add 200 mils of cream"),
        )
    }

    @Test
    fun `100 ml's becomes 100 ml`() {
        assertEquals(
            "add 100 ml of oil",
            TranscriptNormaliser.normalise("add 100 ml's of oil"),
        )
    }

    // ── No false positives ────────────────────────────────────────────────────

    @Test
    fun `hello world unchanged`() {
        assertEquals("hello world", TranscriptNormaliser.normalise("hello world"))
    }

    @Test
    fun `milkman unchanged`() {
        assertEquals(
            "the milkman delivered milk",
            TranscriptNormaliser.normalise("the milkman delivered milk"),
        )
    }

    @Test
    fun `lost unchanged by central normaliser`() {
        assertEquals("I lost my keys", TranscriptNormaliser.normalise("I lost my keys"))
    }

    @Test
    fun `timer unchanged`() {
        assertEquals(
            "can you set a timer for 5 minutes",
            TranscriptNormaliser.normalise("can you set a timer for 5 minutes"),
        )
    }

    // ── Known false positive ──────────────────────────────────────────────────

    @Test
    fun `comrade in arms becomes kumara in arms (documented limitation)`() {
        assertEquals(
            "i was a kumara in arms",
            TranscriptNormaliser.normalise("i was a comrade in arms"),
        )
    }

    // ── Edge cases ────────────────────────────────────────────────────────────

    @Test
    fun `blank input returns blank`() {
        assertEquals("", TranscriptNormaliser.normalise(""))
        assertEquals("   ", TranscriptNormaliser.normalise("   "))  // isBlank returns original
    }

    @Test
    fun `idempotent normalise is idempotent`() {
        val inputs = listOf(
            "where is the fattybaku",
            "add comrade to my shopping list",
            "300 mls of milk",
            "hello world",
            "I lost my keys",
        )
        for (input in inputs) {
            val once = TranscriptNormaliser.normalise(input)
            val twice = TranscriptNormaliser.normalise(once)
            assertEquals(once, twice, "Idempotence failed for input: $input")
        }
    }

    // ── #1894 — Auckland mishears ─────────────────────────────────────────────

    @Test
    fun `weather an aukland becomes weather in Auckland`() {
        assertEquals(
            "how's the weather in Auckland",
            TranscriptNormaliser.normalise("how's the weather an aukland"),
        )
    }

    @Test
    fun `weather an orkland becomes weather in Auckland not Oakland`() {
        assertEquals(
            "how's the weather in Auckland",
            TranscriptNormaliser.normalise("how's the weather an orkland"),
        )
    }

    @Test
    fun `weather an ockland becomes weather in Auckland`() {
        assertEquals(
            "what's the weather in Auckland",
            TranscriptNormaliser.normalise("what's the weather an ockland"),
        )
    }

    @Test
    fun `standalone aukland orkland ockland are corrected whole-word and case-insensitively`() {
        assertEquals("Auckland", TranscriptNormaliser.normalise("Aukland"))
        assertEquals("flights to Auckland", TranscriptNormaliser.normalise("flights to orkland"))
        assertEquals("is Auckland far", TranscriptNormaliser.normalise("is ockland far"))
    }

    @Test
    fun `weather in Auckland is unchanged`() {
        assertEquals(
            "what's the weather in Auckland",
            TranscriptNormaliser.normalise("what's the weather in Auckland"),
        )
    }

    @Test
    fun `Oakland and other words containing the fragments are not touched`() {
        assertEquals("weather in Oakland", TranscriptNormaliser.normalise("weather in Oakland"))
        assertEquals("walkland", TranscriptNormaliser.normalise("walkland"))
    }

    @Test
    fun `bare an before Auckland outside weather phrasing is left alone`() {
        assertEquals("I was an Auckland local", TranscriptNormaliser.normalise("I was an Auckland local"))
    }

    @Test
    fun `Auckland corrections are idempotent`() {
        val once = TranscriptNormaliser.normalise("how's the weather an aukland")
        assertEquals(once, TranscriptNormaliser.normalise(once))
    }

    // ── #1940 — "weather" misheard as whither/wither/wether/whether/"the way" ──

    @Test
    fun `issue 1940 weather transcripts are corrected to weather`() {
        assertEquals("what's the weather in Auckland", TranscriptNormaliser.normalise("what the whither in Auckland"))
        assertEquals("what's the weather in Auckland", TranscriptNormaliser.normalise("what the wither in Auckland"))
        assertEquals("what's the weather tomorrow", TranscriptNormaliser.normalise("what's the whether tomorrow"))
        assertEquals("what's the weather tomorrow", TranscriptNormaliser.normalise("what's the way tomorrow"))
        assertEquals("how's the weather in wellington", TranscriptNormaliser.normalise("how's the wether in wellington"))
    }

    @Test
    fun `curly apostrophes are handled like straight ones`() {
        assertEquals("what’s the weather tomorrow", TranscriptNormaliser.normalise("what’s the whether tomorrow"))
        assertEquals("How’s the weather in Wellington", TranscriptNormaliser.normalise("How’s the wether in Wellington"))
    }

    @Test
    fun `capitalisation of the first word is kept`() {
        assertEquals("What's the weather in Auckland", TranscriptNormaliser.normalise("What the whither in Auckland"))
        assertEquals("How's the weather tomorrow", TranscriptNormaliser.normalise("How the wether tomorrow"))
        assertEquals("What is the weather tomorrow", TranscriptNormaliser.normalise("What is the wether tomorrow"))
    }

    @Test
    fun `question-shaped weather mishears with like, looking, on are corrected`() {
        assertEquals("what's the weather like in Auckland", TranscriptNormaliser.normalise("what's the whither like in Auckland"))
        assertEquals("what's the weather like today", TranscriptNormaliser.normalise("what's the wether like today"))
        assertEquals("what's the weather like", TranscriptNormaliser.normalise("what's the whether like"))
        assertEquals("how's the weather looking tomorrow", TranscriptNormaliser.normalise("how's the whether looking tomorrow"))
        assertEquals("what's the weather on Saturday", TranscriptNormaliser.normalise("what's the whether on Saturday"))
        assertEquals("what's the weather", TranscriptNormaliser.normalise("whats the wether"))
        assertEquals("what's the weather tomorrow", TranscriptNormaliser.normalise("whats the whether tomorrow"))
        assertEquals("what's the weather next three days", TranscriptNormaliser.normalise("what's the wether next three days"))
    }

    @Test
    fun `now, right now, currently, out there, here, over are weather followers`() {
        assertEquals("what's the weather now", TranscriptNormaliser.normalise("what's the whether now"))
        assertEquals("what's the weather right now", TranscriptNormaliser.normalise("whats the whether right now"))
        assertEquals("what's the weather currently", TranscriptNormaliser.normalise("what's the whether currently"))
        assertEquals("what's the weather out there", TranscriptNormaliser.normalise("what's the whether out there"))
        assertEquals("what's the weather here", TranscriptNormaliser.normalise("what's the whether here"))
        assertEquals("what's the weather over the next three days", TranscriptNormaliser.normalise("what's the whether over the next three days"))
    }

    @Test
    fun `hows is accepted like whats`() {
        assertEquals("how's the weather tomorrow", TranscriptNormaliser.normalise("hows the wether tomorrow"))
    }

    @Test
    fun `optional spoken filler before the question is allowed`() {
        assertEquals("hey jandal, what's the weather tomorrow", TranscriptNormaliser.normalise("hey jandal, what's the whether tomorrow"))
        assertEquals("ok what's the weather tomorrow", TranscriptNormaliser.normalise("ok what's the whether tomorrow"))
    }

    @Test
    fun `mid-sentence dictation is not rewritten`() {
        assertEquals("I don't know what the whether in Auckland means", TranscriptNormaliser.normalise("I don't know what the whether in Auckland means"))
        assertEquals("show me what the wither on the vine looks like", TranscriptNormaliser.normalise("show me what the wither on the vine looks like"))
    }

    @Test
    fun `NZ farm wether (sheep) is never rewritten`() {
        assertEquals("sell the wether at the sale yards", TranscriptNormaliser.normalise("sell the wether at the sale yards"))
        assertEquals("check the wether for flystrike", TranscriptNormaliser.normalise("check the wether for flystrike"))
        assertEquals("the wether in the back paddock is lame", TranscriptNormaliser.normalise("the wether in the back paddock is lame"))
        assertEquals("the whither in Auckland", TranscriptNormaliser.normalise("the whither in Auckland"))
        assertEquals("is the wether tomorrow", TranscriptNormaliser.normalise("is the wether tomorrow"))
    }

    @Test
    fun `the way rule needs a time phrase that ends the utterance`() {
        assertEquals("what's the way today to the airport", TranscriptNormaliser.normalise("what's the way today to the airport"))
        assertEquals("what's the way outside", TranscriptNormaliser.normalise("what's the way outside"))
        assertEquals("what's the way like to X", TranscriptNormaliser.normalise("what's the way like to X"))
    }

    @Test
    fun `whether or not is untouched`() {
        assertEquals("I'll go whether or not it rains", TranscriptNormaliser.normalise("I'll go whether or not it rains"))
        assertEquals("whether or not to go", TranscriptNormaliser.normalise("whether or not to go"))
        assertEquals("what's whether or not tomorrow", TranscriptNormaliser.normalise("what's whether or not tomorrow"))
    }

    @Test
    fun `over-broad phrases are untouched`() {
        assertEquals("what's the way this works", TranscriptNormaliser.normalise("what's the way this works"))
        assertEquals("how is the way this is done", TranscriptNormaliser.normalise("how is the way this is done"))
        assertEquals("what's the way next", TranscriptNormaliser.normalise("what's the way next"))
        assertEquals("how whether this matters", TranscriptNormaliser.normalise("how whether this matters"))
        assertEquals("what whether now", TranscriptNormaliser.normalise("what whether now"))
        assertEquals("what's the way like to X", TranscriptNormaliser.normalise("what's the way like to X"))
    }

    @Test
    fun `navigation the way to is untouched`() {
        assertEquals("what's the way to the airport", TranscriptNormaliser.normalise("what's the way to the airport"))
        assertEquals("show me the way to Auckland", TranscriptNormaliser.normalise("show me the way to Auckland"))
    }

    @Test
    fun `weather corrections are idempotent`() {
        val once = TranscriptNormaliser.normalise("what the whither in Auckland")
        assertEquals(once, TranscriptNormaliser.normalise(once))
    }

    // ── #1820 — "add" misheard as "I've" / "I'd" in list commands ───────────

    @Test
    fun `misheard add in a list command becomes add`() {
        assertEquals("add milk to my shopping list", TranscriptNormaliser.normalise("i've milk to my shopping list"))
        assertEquals("add milk to my shopping list", TranscriptNormaliser.normalise("i'd milk to my shopping list"))
        assertEquals("add eggs and bread to the list", TranscriptNormaliser.normalise("I've eggs and bread to the list."))
        assertEquals("add apples to my weekend grocery list", TranscriptNormaliser.normalise("ad apples to my weekend grocery list"))
    }

    @Test
    fun `ordinary sentences about lists are left alone`() {
        listOf(
            "I'd like to add milk to my shopping list",
            "I've added milk to my shopping list",
            "I've got milk to my shopping list",
            "I'd love eggs on my list",
            "I've been to the shops",
            "i've milk in the fridge",
            "add milk to my shopping list",
            // independent review of #1810
            "I'd stick to the list",
            "I've decided to add milk to my list",
            "I've come back to my list",
            "I'd listen to the list",
            "I'd add milk to my list",
            "ID card to my wallet list",
            "I've been meaning to get to my list",
            "I've moved bread to the shopping list",
            "I'd keep that to my reading list",
        ).forEach { input ->
            assertEquals(input, TranscriptNormaliser.normalise(input), "should be unchanged: $input")
        }
    }

    @Test
    fun `misheard add rule is idempotent`() {
        val once = TranscriptNormaliser.normalise("i've milk to my shopping list")
        assertEquals(once, TranscriptNormaliser.normalise(once))
    }

    // ── #1852 — Petone heard as "patroni" ─────────────────────────────────────

    @Test
    fun `patroni is corrected to Petone as a whole word`() {
        assertEquals("Petone", TranscriptNormaliser.normalise("patroni"))
        assertEquals("I drove to Petone", TranscriptNormaliser.normalise("I drove to patroni."))
        assertEquals("Petone's train", TranscriptNormaliser.normalise("patroni's train"))
    }

    @Test
    fun `patroni match is case insensitive`() {
        assertEquals("Petone", TranscriptNormaliser.normalise("Patroni"))
        assertEquals("Petone", TranscriptNormaliser.normalise("PATRONI"))
    }

    @Test
    fun `words containing patroni are left alone`() {
        assertEquals("patronised", TranscriptNormaliser.normalise("patronised"))
        assertEquals("patronisingly", TranscriptNormaliser.normalise("patronisingly"))
    }

    @Test
    fun `trailing sentence punctuation and whitespace is stripped`() {
        assertEquals("Set a timer", TranscriptNormaliser.stripTrailingSentencePunctuation("Set a timer."))
        assertEquals("Set a timer", TranscriptNormaliser.stripTrailingSentencePunctuation("Set a timer!  "))
        assertEquals("Set a timer", TranscriptNormaliser.normalise("Set a timer."))
    }

    @Test
    fun `interior decimals and clock times survive the trailing punctuation strip`() {
        assertEquals("What's 3.5 plus 2", TranscriptNormaliser.stripTrailingSentencePunctuation("What's 3.5 plus 2?"))
        assertEquals("Remind me at 5.30", TranscriptNormaliser.stripTrailingSentencePunctuation("Remind me at 5.30."))
    }

    @Test
    fun `dotted meridiem keeps its final dot`() {
        assertEquals(
            "set an alarm for 7 p.m.",
            TranscriptNormaliser.stripTrailingSentencePunctuation("set an alarm for 7 p.m."),
        )
        assertEquals(
            "Wake me at 8:6:30 p.m.",
            TranscriptNormaliser.stripTrailingSentencePunctuation("Wake me at 8:6:30 p.m.!"),
        )
        assertEquals("Wake me at 6:30 A.M.", TranscriptNormaliser.stripTrailingSentencePunctuation("Wake me at 6:30 A.M."))
    }

    @Test
    fun `US spellings become NZ spellings as whole words`() {
        assertEquals("call mum", TranscriptNormaliser.normalise("call mom"))
        assertEquals("Mum said hi", TranscriptNormaliser.normalise("Mom said hi"))
        assertEquals("my mums and mummy", TranscriptNormaliser.normalise("my moms and mommy"))
        assertEquals("favourite colours", TranscriptNormaliser.normalise("favorite colors"))
    }

    @Test
    fun `US spelling keeps case and possessives, and leaves Momo alone`() {
        assertEquals("Mum's coming", TranscriptNormaliser.normalise("Mom's coming"))
        assertEquals("MUM said hi", TranscriptNormaliser.normalise("MOM said hi"))
        assertEquals("Momo said hi", TranscriptNormaliser.normalise("Momo said hi"))
    }

    @Test
    fun `partial transcripts get the spelling pass only`() {
        assertEquals("weather an aukland mum", TranscriptNormaliser.normaliseSpelling("weather an aukland mom"))
    }

    @Test
    fun `US spelling rules leave longer words that contain the pattern alone`() {
        assertEquals("momentum and Colorado", TranscriptNormaliser.normalise("momentum and Colorado"))
    }

    // ── #2167 — "set a timer" heard as "set a time" / "set a tim" / "see a timer" ──

    @Test
    fun `set a time becomes set a timer`() {
        assertEquals("set a timer", TranscriptNormaliser.normalise("set a time"))
    }

    @Test
    fun `set a time with a digit duration becomes set a timer`() {
        assertEquals("set a timer for 5 minutes", TranscriptNormaliser.normalise("set a time for 5 minutes"))
    }

    @Test
    fun `set a time with a spelled-out duration keeps the case of the opening word`() {
        assertEquals(
            "Set a timer for ten minutes",
            TranscriptNormaliser.normalise("Set a time for ten minutes"),
        )
    }

    @Test
    fun `set a tim becomes set a timer with or without a duration`() {
        assertEquals("set a timer", TranscriptNormaliser.normalise("set a tim"))
        assertEquals("set a timer for 3 minutes", TranscriptNormaliser.normalise("set a tim for 3 minutes"))
    }

    @Test
    fun `see a timer becomes set a timer`() {
        assertEquals("set a timer", TranscriptNormaliser.normalise("see a timer"))
        assertEquals("set a timer for 10 minutes", TranscriptNormaliser.normalise("see a timer for 10 minutes"))
    }

    @Test
    fun `short unit abbreviations are rewritten`() {
        assertEquals("set a timer for 5 mins", TranscriptNormaliser.normalise("set a time for 5 mins"))
        assertEquals("set a timer for 2 hrs", TranscriptNormaliser.normalise("set a time for 2 hrs"))
        assertEquals("set a timer for 30 secs", TranscriptNormaliser.normalise("set a time for 30 secs"))
        assertEquals("set a timer for 10 m", TranscriptNormaliser.normalise("set a time for 10 m"))
    }

    @Test
    fun `and-amount-unit tail is rewritten`() {
        assertEquals(
            "set a timer for 5 minutes and 30 seconds",
            TranscriptNormaliser.normalise("set a time for 5 minutes and 30 seconds"),
        )
        assertEquals(
            "set a timer for 1 hour 5 mins",
            TranscriptNormaliser.normalise("set a time for 1 hour 5 mins"),
        )
    }

    @Test
    fun `number words eleven to nineteen forty forty five and half an hour are rewritten`() {
        assertEquals("set a timer for eleven minutes", TranscriptNormaliser.normalise("set a time for eleven minutes"))
        assertEquals("set a timer for nineteen seconds", TranscriptNormaliser.normalise("set a time for nineteen seconds"))
        assertEquals("set a timer for forty minutes", TranscriptNormaliser.normalise("set a time for forty minutes"))
        assertEquals("set a timer for forty five minutes", TranscriptNormaliser.normalise("set a time for forty five minutes"))
        assertEquals("set a timer for forty-five minutes", TranscriptNormaliser.normalise("set a time for forty-five minutes"))
        assertEquals("set a timer for half an hour", TranscriptNormaliser.normalise("set a time for half an hour"))
    }

    @Test
    fun `all caps transcript keeps all caps`() {
        assertEquals("SET A TIMER", TranscriptNormaliser.normalise("SET A TIME"))
        assertEquals("SET A TIMER FOR 5 MINUTES", TranscriptNormaliser.normalise("SET A TIME FOR 5 MINUTES"))
    }

    @Test
    fun `set a time rule leaves unrelated phrases alone`() {
        assertEquals("set a timeline", TranscriptNormaliser.normalise("set a timeline"))
        assertEquals("set a time to leave", TranscriptNormaliser.normalise("set a time to leave"))
        assertEquals("set a time for my meeting", TranscriptNormaliser.normalise("set a time for my meeting"))
        assertEquals("set a time for 5pm", TranscriptNormaliser.normalise("set a time for 5pm"))
        assertEquals("set a time for 5 minutes for the meeting", TranscriptNormaliser.normalise("set a time for 5 minutes for the meeting"))
        assertEquals("what time is it", TranscriptNormaliser.normalise("what time is it"))
    }

    // ── #2167 — connector mishears from the device captures (routing layer) ──

    @Test
    fun `set a time with of or at connectors becomes set a timer for the duration`() {
        assertEquals("Set a timer for five seconds", TranscriptNormaliser.normalise("Set a time of a five seconds."))
        assertEquals("Set a timer for five seconds", TranscriptNormaliser.normalise("Set a time at for five seconds."))
        assertEquals("set a timer for 10 minutes", TranscriptNormaliser.normalise("set a time of 10 minutes"))
        assertEquals("set a timer for five minutes", TranscriptNormaliser.normalise("set a time of a five minutes"))
    }

    @Test
    fun `set a time with a dangling connector asks the timer question`() {
        assertEquals("Set a timer", TranscriptNormaliser.normalise("Set a time of"))
        assertEquals("set a timer", TranscriptNormaliser.normalise("set a time at for"))
        assertEquals("set a timer", TranscriptNormaliser.normalise("set a tim of"))
    }

    @Test
    fun `time it becomes set a timer only when a duration follows`() {
        assertEquals("Set a timer for five minutes", TranscriptNormaliser.normalise("Time it for five minutes."))
        assertEquals("set a timer for 3 minutes", TranscriptNormaliser.normalise("time it of 3 minutes"))
        assertEquals("Time it", TranscriptNormaliser.normalise("Time it."))
        assertEquals("time it to go", TranscriptNormaliser.normalise("time it to go"))
    }

    @Test
    fun `connector rule leaves non-timer set a time phrases alone`() {
        assertEquals("set a time for the meeting", TranscriptNormaliser.normalise("set a time for the meeting"))
        assertEquals("set a time to call mum", TranscriptNormaliser.normalise("set a time to call mum"))
        assertEquals("set the time", TranscriptNormaliser.normalise("set the time"))
        assertEquals("set a time of day", TranscriptNormaliser.normalise("set a time of day"))
        assertEquals("set a time of 5pm", TranscriptNormaliser.normalise("set a time of 5pm"))
        assertEquals("what time is it", TranscriptNormaliser.normalise("what time is it"))
    }

    @Test
    fun `connector rewrite is idempotent`() {
        val once = TranscriptNormaliser.normalise("Set a time at for five seconds")
        assertEquals(once, TranscriptNormaliser.normalise(once))
    }

    // ── #2386 — "turn on the light" heard as "turn on the line" ────────────────

    @Test
    fun `turn on the line becomes turn on the light`() {
        assertEquals("turn on the light", TranscriptNormaliser.normalise("turn on the line"))
        assertEquals("Turn on the light", TranscriptNormaliser.normalise("Turn on the line."))
        assertEquals("switch off the light", TranscriptNormaliser.normalise("switch off the line"))
        assertEquals("turn off my light", TranscriptNormaliser.normalise("turn off my line"))
    }

    @Test
    fun `turn on the line keeps the speaker's casing`() {
        assertEquals("Turn On The Light", TranscriptNormaliser.normalise("Turn On The Line"))
        assertEquals("TURN ON THE LIGHT", TranscriptNormaliser.normalise("TURN ON THE LINE"))
    }

    @Test
    fun `turn on the line keeps a spoken lead-in`() {
        assertEquals("What? Turn on the light", TranscriptNormaliser.normalise("What? Turn on the line."))
        assertEquals("Hey Jandal, turn on the light", TranscriptNormaliser.normalise("Hey Jandal, turn on the line"))
    }

    @Test
    fun `line rule leaves other line phrases and typed-looking sentences alone`() {
        assertEquals("hold the line", TranscriptNormaliser.normalise("hold the line"))
        assertEquals("I'm on the line", TranscriptNormaliser.normalise("I'm on the line"))
        assertEquals("turn on the line numbers", TranscriptNormaliser.normalise("turn on the line numbers"))
        assertEquals("turn on the lined paper", TranscriptNormaliser.normalise("turn on the lined paper"))
        assertEquals("turn on the light", TranscriptNormaliser.normalise("turn on the light"))
    }

    @Test
    fun `turn on the line rewrite is idempotent`() {
        val once = TranscriptNormaliser.normalise("What? Turn on the line")
        assertEquals(once, TranscriptNormaliser.normalise(once))
    }

    @Test
    fun `set a time for a clock time is not a timer and stays as heard`() {
        assertEquals("set a time for 5 o'clock", TranscriptNormaliser.normalise("set a time for 5 o'clock"))
        assertEquals("set a time of 5 o'clock", TranscriptNormaliser.normalise("set a time of 5 o'clock"))
    }

    @Test
    fun `set a time for tomorrow is not a timer and stays as heard`() {
        assertEquals("set a time for tomorrow", TranscriptNormaliser.normalise("set a time for tomorrow"))
    }

    @Test
    fun `time it without a duration stays as heard`() {
        assertEquals("time it right", TranscriptNormaliser.normalise("time it right"))
    }

    @Test
    fun `negated timer command is not rewritten`() {
        assertEquals(
            "don't set a timer for five seconds",
            TranscriptNormaliser.normalise("don't set a timer for five seconds"),
        )
    }

    @Test
    fun `timer mishear with a lead-in is not rewritten (anchored at the start)`() {
        assertEquals(
            "hey jandal set a time of five seconds",
            TranscriptNormaliser.normalise("hey jandal set a time of five seconds"),
        )
    }

    @Test
    fun `timer rules off leaves a free-text slot reply untouched`() {
        assertEquals(
            "set a time of five seconds",
            TranscriptNormaliser.normalise("set a time of five seconds", timerRules = false),
        )
        assertEquals(
            "set a time for five seconds",
            TranscriptNormaliser.normalise("set a time for five seconds", timerRules = false),
        )
    }
}
