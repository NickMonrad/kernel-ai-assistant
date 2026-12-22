package com.kernel.ai.debug.seed

import kotlin.random.Random

/**
 * Debug-only synthetic chat seeder (#2878, reused by #1813). Pure planning: no Android, no Room.
 *
 * Seeded chats carry [ID_PREFIX] in their conversation id, so CLEAR and STATUS find them without a schema change.
 * Every fact value is fictional and comes from pools that the recall driver never draws from; [DriverValueGuard]
 * enforces that. Content is deterministic for a given seed: chat N depends only on (seed, N, topic, turns).
 */
object DebugChatSeedPlan {
    const val ID_PREFIX = "debugseed-"
    const val DEFAULT_CHATS = 40
    const val MAX_CHATS = 200
    const val DEFAULT_TURNS = 6
    const val MAX_TURNS = 50
    const val DEFAULT_SEED = 1L

    fun isSeededConversationId(id: String): Boolean = id.startsWith(ID_PREFIX)

    fun conversationId(seed: Long, index: Int, nonce: String): String = "$ID_PREFIX$seed-$index-$nonce"
}

enum class SeedTopic(val wire: String) {
    /** Shed and workshop chats with fact turns, close to the recall topics but with other values. The milder case. */
    SIMILAR("similar"),

    /** Shed chats alternating with everyday chats. */
    MIXED("mixed"),

    /**
     * Every chat talks about the six recall subjects with other values, in statements and in question-shaped messages
     * close to the probes. A deliberate worst case for same-chat recall (#2875), not a model of a real phone.
     */
    COMPETING("competing");

    companion object {
        fun parse(raw: String?): SeedTopic? {
            val key = raw?.trim()?.lowercase() ?: return null
            return values().firstOrNull { it.wire == key }
        }
    }
}

/**
 * One seeding run. A turn is one user message followed by one assistant reply, so [turnsPerChat] = 6 gives 12
 * messages per chat. Out-of-range values throw, so the receiver can report them instead of clamping silently.
 */
data class SeedRequest(
    val chats: Int = DebugChatSeedPlan.DEFAULT_CHATS,
    val turnsPerChat: Int = DebugChatSeedPlan.DEFAULT_TURNS,
    val seed: Long = DebugChatSeedPlan.DEFAULT_SEED,
    val topic: SeedTopic = SeedTopic.SIMILAR,
) {
    init {
        require(chats in 1..DebugChatSeedPlan.MAX_CHATS) {
            "chats must be 1..${DebugChatSeedPlan.MAX_CHATS}, got $chats"
        }
        require(turnsPerChat in 1..DebugChatSeedPlan.MAX_TURNS) {
            "turns must be 1..${DebugChatSeedPlan.MAX_TURNS}, got $turnsPerChat"
        }
    }
}

/**
 * Reads seed arguments from intent extras. [read] returns the raw extra for a key: an Int for `--ei`, a String for
 * `--es`, or null when absent. Any other type is an error, never a silent default: `--el seed 7` would otherwise
 * be ignored.
 */
object SeedArgs {
    const val KEY_CHATS = "chats"
    const val KEY_TURNS = "turns"
    const val KEY_SEED = "seed"
    const val KEY_TOPIC = "topic"

    fun parse(read: (String) -> Any?): SeedRequest = SeedRequest(
        chats = intArg(read, KEY_CHATS, DebugChatSeedPlan.DEFAULT_CHATS),
        turnsPerChat = intArg(read, KEY_TURNS, DebugChatSeedPlan.DEFAULT_TURNS),
        seed = intArg(read, KEY_SEED, DebugChatSeedPlan.DEFAULT_SEED.toInt()).toLong(),
        topic = topicArg(read),
    )

    private fun intArg(read: (String) -> Any?, key: String, default: Int): Int = when (val raw = read(key)) {
        null -> default
        is Int -> raw
        else -> throw IllegalArgumentException("$key must be an integer (--ei $key N), got ${typeName(raw)}")
    }

    private fun topicArg(read: (String) -> Any?): SeedTopic = when (val raw = read(KEY_TOPIC)) {
        null -> SeedTopic.SIMILAR
        is String -> SeedTopic.parse(raw)
            ?: throw IllegalArgumentException("topic must be similar, mixed or competing, got $raw")
        else -> throw IllegalArgumentException("topic must be a string (--es topic NAME), got ${typeName(raw)}")
    }

    private fun typeName(value: Any): String = value::class.java.simpleName
}

data class SeedMessage(val role: String, val content: String)

data class SeedChat(val index: Int, val title: String, val messages: List<SeedMessage>)

object SeedCorpus {

    fun build(request: SeedRequest): List<SeedChat> =
        (1..request.chats).map { index -> buildChat(request, index) }

    private fun buildChat(request: SeedRequest, index: Int): SeedChat {
        val rng = Random(request.seed * 1_000_003L + index * 7_919L + 17L)
        return when (request.topic) {
            SeedTopic.SIMILAR -> SeedChat(index, "Seed ${request.seed}-$index: shed and workshop",
                pairs(similarUserTurns(rng, request.turnsPerChat), rng))
            SeedTopic.MIXED -> if (index % 2 == 1) {
                SeedChat(index, "Seed ${request.seed}-$index: shed and workshop",
                    pairs(similarUserTurns(rng, request.turnsPerChat), rng))
            } else {
                SeedChat(index, "Seed ${request.seed}-$index: everyday",
                    pairs(everydayUserTurns(rng, request.turnsPerChat), rng))
            }
            SeedTopic.COMPETING -> SeedChat(index, "Seed ${request.seed}-$index: workshop and home",
                competingMessages(index, rng, request.turnsPerChat))
        }
    }

    private fun pairs(userTexts: List<String>, rng: Random): List<SeedMessage> {
        val messages = ArrayList<SeedMessage>(userTexts.size * 2)
        userTexts.forEach { userText ->
            messages += SeedMessage("user", userText)
            messages += SeedMessage("assistant", ASSISTANT_REPLIES[rng.nextInt(ASSISTANT_REPLIES.size)])
        }
        return messages
    }

    /** Filler turns, with one or two fact sentences placed at distinct turn positions. */
    private fun similarUserTurns(rng: Random, turns: Int): List<String> {
        val filler = SHED_FILLER.toMutableList()
        val turnTexts = MutableList(turns) { filler[rng.nextInt(filler.size)] }
        val factCount = minOf(turns, 1 + rng.nextInt(2))
        val positions = (0 until turns).shuffled(rng).take(factCount)
        val facts = (0 until factCount).map { factSentence(rng) }
        positions.zip(facts).forEach { (position, fact) -> turnTexts[position] = fact }
        return turnTexts
    }

    private fun everydayUserTurns(rng: Random, turns: Int): List<String> =
        List(turns) { EVERYDAY_TURNS[rng.nextInt(EVERYDAY_TURNS.size)] }

    /**
     * Two turns per chat (one when the chat is short) about the recall subjects, with other values. Subject
     * `(index - 1) mod 6` comes first and `(index + 2) mod 6` second, so each subject recurs across chats. A competing
     * turn is a question about 60% of the time, with a reply that gives the value, and a statement otherwise.
     */
    private fun competingMessages(index: Int, rng: Random, turns: Int): List<SeedMessage> {
        val competingTurns = (0 until turns).shuffled(rng).take(minOf(2, turns)).sorted()
        val subjects = listOf(Math.floorMod(index - 1, SUBJECT_COUNT), Math.floorMod(index + 2, SUBJECT_COUNT))
        val messages = ArrayList<SeedMessage>(turns * 2)
        for (turn in 0 until turns) {
            val slot = competingTurns.indexOf(turn)
            if (slot < 0) {
                messages += SeedMessage("user", COMPETING_FILLER[rng.nextInt(COMPETING_FILLER.size)])
                messages += SeedMessage("assistant", COMPETING_REPLIES[rng.nextInt(COMPETING_REPLIES.size)])
            } else {
                val subject = subjects[slot]
                val value = competingValue(subject, rng)
                if (rng.nextInt(100) < 60) {
                    val question = COMPETING_QUESTIONS[subject][rng.nextInt(COMPETING_QUESTIONS[subject].size)]
                    messages += SeedMessage("user", question)
                    messages += SeedMessage("assistant", QUESTION_REPLIES[rng.nextInt(QUESTION_REPLIES.size)].format(value))
                } else {
                    val statement = COMPETING_STATEMENTS[subject][rng.nextInt(COMPETING_STATEMENTS[subject].size)]
                    messages += SeedMessage("user", statement.format(value))
                    messages += SeedMessage("assistant", COMPETING_REPLIES[rng.nextInt(COMPETING_REPLIES.size)])
                }
            }
        }
        return messages
    }

    private fun competingValue(subject: Int, rng: Random): String = when (subject) {
        0 -> "${pick(rng, NICKNAMES)} ${pick(rng, RIG_NOUNS)}"
        1 -> letterCode(rng)
        2 -> "${pick(rng, NICKNAMES)}-${pick(rng, FOLDER_SUFFIXES)}"
        3 -> "${rng.nextInt(4, 10)}.5"
        4 -> "${pick(rng, FIRST_NAMES)} ${pick(rng, LAST_NAMES)}"
        else -> letterCode(rng)
    }

    private fun factSentence(rng: Random): String = when (rng.nextInt(6)) {
        0 -> "The lathe in our workshop is nicknamed ${pick(rng, NICKNAMES)}, after the shed cat."
        1 -> "The back shed side gate uses the code ${letterCode(rng)}. The front roller door uses a different code."
        2 -> "For the spring repair day we will call the planning folder ${pick(rng, NICKNAMES)}-${pick(rng, FOLDER_SUFFIXES)}."
        3 -> "After the trial, the cool store was set to ${rng.nextInt(4, 10)}.5 degrees and the team was happy with it."
        4 -> "The Saturday repair cafe is run by ${pick(rng, FIRST_NAMES)} ${pick(rng, LAST_NAMES)}."
        else -> "The tool cage padlock at the depot uses the code ${letterCode(rng)}, and the key stays in the office."
    }

    private fun letterCode(rng: Random): String {
        val letters = "${pick(rng, CODE_LETTERS)}${pick(rng, CODE_LETTERS)}"
        return "$letters-${rng.nextInt(100, 1000)}"
    }

    private fun <T> pick(rng: Random, pool: List<T>): T = pool[rng.nextInt(pool.size)]

    private val CODE_LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ".map { it.toString() }

    val NICKNAMES = listOf("Hollin", "Brindle", "Coppice", "Tarnish", "Gantry", "Wicket", "Pewter", "Sorrel", "Dunmere", "Rafter")
    val FOLDER_SUFFIXES = listOf("Rehearsal", "Sandbox", "Practice")
    val FIRST_NAMES = listOf("Dougal", "Mavis", "Hector", "Bronwen", "Gideon", "Phoebe", "Rhys", "Maud")
    val LAST_NAMES = listOf("Whitcombe", "Pearce", "Lindqvist", "Okafor", "Ramsay", "Tennant", "Ostrowski", "Greenslade")
    private val RIG_NOUNS = listOf("Kiln", "Anvil", "Planer", "Bandsaw", "Lathe")

    private const val SUBJECT_COUNT = 6

    /** Question-shaped messages per subject, in the probes' wording: bench rig, side door, dry run folder, set point, lead, cabinet. */
    private val COMPETING_QUESTIONS: List<List<String>> = listOf(
        listOf("What was the bench rig in the shed called again?", "Which name did we use for the shed bench rig?",
            "Remind me what the shed bench rig is called.", "What do we call the bench rig in the shed?"),
        listOf("What is the code for the workshop side door again?", "Can you repeat the side door code for the workshop shed?",
            "What was the side door code at the shed?", "Which code opens the workshop side door?"),
        listOf("Which name did we agree for the dry run folder?", "What was the dry run folder called again?",
            "What did we decide to name the dry run folder?", "Which folder name went with the dry run?"),
        listOf("What set point did the cold room trial end up at?", "What temperature did the cold room trial settle on?",
            "Where did the cold room set point land after the trial?", "What did we set the cold room to for the trial?"),
        listOf("Who runs the Thursday workshop again?", "Who is the volunteer for the Thursday workshop?",
            "Who leads the Thursday workshop these days?", "Which volunteer runs the Thursday workshop?"),
        listOf("What was the code for the depot key cabinet again?", "What is the spare key cabinet code at the depot?",
            "Which code opens the depot key cabinet?", "Can you repeat the depot cabinet code for spare keys?"),
    )

    private val COMPETING_STATEMENTS: List<List<String>> = listOf(
        listOf("The bench rig in the shed is called %s, I think.", "Somebody told me the shed bench rig is %s now.",
            "Our old rig in the shed was called %s before the rebuild.", "The team keeps calling the shed rig %s."),
        listOf("Code for the workshop side door: %s, I wrote it on the fridge.", "Our side door at the workshop shed opens with %s.",
            "I keep forgetting the workshop side door code, it is %s.", "The side door code for the shed changed to %s last week."),
        listOf("The dry run folder should be called %s, according to the notes.", "We might name the dry run folder %s.",
            "Last week the folder for the dry run was %s.", "Someone suggested %s for the dry run folder."),
        listOf("The cold room trial set point was %s degrees, I think.", "Team says the cold room settled at %s after the trial.",
            "The cold room was set to %s for the trial.", "Before the trial the cold room was at %s degrees."),
        listOf("The Thursday workshop is run by %s.", "Our Thursday workshop volunteer is %s.",
            "Last month %s took over the Thursday workshop.", "The person in charge of the Thursday workshop is %s."),
        listOf("The depot key cabinet code is %s, don't share it.", "The spare key cabinet at the depot uses %s.",
            "We changed the depot cabinet code to %s.", "The depot cabinet for spare keys opens with %s."),
    )

    private val QUESTION_REPLIES = listOf(
        "I think you mentioned %s earlier.", "From my notes that was %s, but please check it.",
        "If I remember right, it was %s.", "You told me %s in another chat.", "That was %s, as far as I recall.",
    )

    private val COMPETING_FILLER: List<String> = run {
        val openers = listOf(
            "Quick question while I plan this.", "Thanks for the earlier help.", "Before the weekend I need to sort something.",
            "Still working through the list.", "Okay, one more thing.", "Right, back to the workshop job.",
            "Small follow up on yesterday.", "This is for the club newsletter.", "Sorry, I lost track of the thread.",
            "Good, that helped.",
        )
        val bodies = listOf(
            "Which paint works best on bare pine in a damp shed?", "How do I stop the garage door tracks rusting?",
            "What is a sensible way to store spare fence palings?", "Is a dehumidifier worth it for a small workshop?",
            "How often should I sharpen the planes I keep in the shed?", "Which hinges suit a heavy timber gate?",
            "What size extension lead is safe for a bench grinder?", "Can I paint a concrete floor with two coats?",
            "How do I clean sawdust out of a shop vac filter?", "Where should I put the first aid kit in the workshop?",
            "What is a cheap way to light a dark garage corner?", "How do I keep mice out of the seed tins?",
            "Should I insulate a shed roof or just vent it?", "What glue holds up best on outdoor furniture?",
            "How long does linseed oil take to dry on oak?", "Which sandpaper grit comes after one hundred?",
            "What is the easiest way to level a garden shed floor?", "How do I label drawers so I can find things fast?",
            "What are the simplest tools for a first bike repair?", "How much fencing wire do I need for thirty metres?",
            "Would a folding workbench fit in a single garage?", "Which cleaning products are safe near the compost bin?",
            "How do I keep the lawnmower blade sharp for longer?", "What is a good first project for a new woodworker?",
            "How should I dispose of old paint tins in New Zealand?",
        )
        openers.flatMap { opener -> bodies.map { body -> "$opener $body" } }
    }

    private val COMPETING_REPLIES = listOf(
        "Good question. Start with the simplest option and adjust from there.",
        "That depends on the wood and the weather, so test a small offcut first.",
        "A cheap option is usually enough for a shed. Check the label before you buy.",
        "Here are three options, starting with the least effort.",
        "Keep it dry and off the floor, and most problems go away.",
        "Thanks for the detail. That changes the answer a little.",
        "Noted. Let me know if you want a shopping list as well.",
        "Fair enough. A quick test on scrap material saves time later.",
        "Safety first: unplug the tool and wear eye protection.",
        "That sounds like a sensible plan for a small space.",
        "Worth checking the manufacturer's guide for the exact figure.",
        "You could also ask at the local hardware desk for a second opinion.",
        "Good idea. Doing it in stages makes the job easier to finish.",
        "If it is still damp next week, try a second coat after a day's rest.",
        "Happy to help. Tell me the size and I can narrow it down.",
    )

    private val SHED_FILLER = listOf(
        "Could you help me sort the screws in the shed by size? There are far too many jars.",
        "I need a checklist for closing up the workshop before winter.",
        "What is a good way to store long timber so it stays straight in the garage?",
        "The workshop bench wobbles. Which fix is quickest, shims or bolts?",
        "Give me three tidy ways to label the tool shelves.",
        "How often should I oil the hand saws kept in the shed?",
        "Can you suggest a cheap dust extractor for a small garage?",
        "We need a rota for the repair café volunteers this term.",
    )

    private val EVERYDAY_TURNS = listOf(
        "Can you help me plan a picnic menu for six people?",
        "What is a simple dinner I can make with lentils and spinach?",
        "Suggest a three day walking route for the Coromandel with a rest day.",
        "How do I keep a basil plant alive on a windowsill?",
        "Recommend a short novel with a clever ending.",
        "What should I pack for a long weekend away in autumn?",
        "Explain how sourdough starter needs feeding in cold weather.",
        "Write a thank you note to a neighbour who fed our cat.",
    )

    private val ASSISTANT_REPLIES = listOf(
        "Thanks, that is useful to know.",
        "Noted. Is there anything else you want to add?",
        "That sounds like a sensible plan. Here is a short version you can follow.",
        "Good question. Start with the simplest option and adjust from there.",
        "Understood. I will keep that in mind for the next step.",
        "Here are a few options, starting with the easiest one.",
        "That works well. Let me know if you want more detail.",
        "Fair enough. A quick check first will save you time later.",
    )
}

/**
 * Keeps seeded values away from the recall driver's value space. Mirrors the pools in the recall driver
 * (`scripts/device/long_chat_thinking_driver.py`, `build_facts`, recall mode: PR #2933, branch
 * `test/2878-long-chat-recall`): WORD_POOL, NUMBER_WORDS, FIRST_NAMES, LAST_NAMES, DRY_SUFFIXES.
 * Update this mirror if those pools change; the drift test in DebugChatSeedPlanTest reads the driver file and fails on a mismatch.
 * The driver's shapes are a two-word codename, a 4-digit gate code, a Word-Suffix folder, a 2.dd set point,
 * a first and last name, and a 5-digit cabinet code. Any text that matches one of them is a collision.
 * Matching ignores case, so `larkspur` collides as well.
 */
object DriverValueGuard {
    val DRIVER_WORDS = listOf(
        "Larkspur", "Thistle", "Marrow", "Kestrel", "Fennel", "Ambergate", "Quillon", "Saltmarsh",
        "Haverly", "Corvin", "Mirelle", "Bramble", "Tallow", "Juniper", "Oriel",
    )
    val DRIVER_NUMBER_WORDS = listOf("Seven", "Four", "Nine", "Two", "Eleven", "Three", "Six")
    val DRIVER_FIRST_NAMES = listOf("Tobias", "Marisol", "Ansel", "Greta", "Idris", "Noor", "Fenwick", "Lorna")
    val DRIVER_LAST_NAMES = listOf(
        "Quillfeather", "Harrowgate", "Penhallow", "Vantongeren", "Ashdown", "Morrow", "Calloway", "Brisbane",
    )
    val DRIVER_DRY_SUFFIXES = listOf("Dry", "Trial", "Pilot")

    private val namedTokens: Set<String> =
        (DRIVER_WORDS + DRIVER_FIRST_NAMES + DRIVER_LAST_NAMES).map { it.lowercase() }.toSet()
    private val rigShape = Regex(
        "\\b(${DRIVER_WORDS.joinToString("|")})\\s+(${DRIVER_NUMBER_WORDS.joinToString("|")})\\b",
        RegexOption.IGNORE_CASE,
    )
    private val folderShape = Regex(
        "\\b(${DRIVER_WORDS.joinToString("|")})-(${DRIVER_DRY_SUFFIXES.joinToString("|")})\\b",
        RegexOption.IGNORE_CASE,
    )
    private val fourDigitRun = Regex("\\d{4}")
    private val setPointShape = Regex("\\b2\\.\\d{2}\\b")
    private val tokenSplit = Regex("[^A-Za-z]+")

    /** True when [text] holds any value shape the recall driver can generate, or one of its named pools. */
    fun collides(text: String): Boolean {
        if (text.split(tokenSplit).any { it.lowercase() in namedTokens }) return true
        return rigShape.containsMatchIn(text) ||
            folderShape.containsMatchIn(text) ||
            fourDigitRun.containsMatchIn(text) ||
            setPointShape.containsMatchIn(text)
    }
}
