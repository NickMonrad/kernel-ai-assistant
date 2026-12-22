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
    SIMILAR("similar"),
    MIXED("mixed");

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

data class SeedMessage(val role: String, val content: String)

data class SeedChat(val index: Int, val title: String, val messages: List<SeedMessage>)

object SeedCorpus {

    fun build(request: SeedRequest): List<SeedChat> =
        (1..request.chats).map { index -> buildChat(request, index) }

    private fun buildChat(request: SeedRequest, index: Int): SeedChat {
        val rng = Random(request.seed * 1_000_003L + index * 7_919L + 17L)
        val similar = when (request.topic) {
            SeedTopic.SIMILAR -> true
            SeedTopic.MIXED -> index % 2 == 1
        }
        val userTurns: List<String>
        val label: String
        if (similar) {
            label = "shed and workshop"
            userTurns = similarUserTurns(rng, request.turnsPerChat)
        } else {
            label = "everyday"
            userTurns = everydayUserTurns(rng, request.turnsPerChat)
        }
        val messages = ArrayList<SeedMessage>(userTurns.size * 2)
        userTurns.forEach { userText ->
            messages += SeedMessage("user", userText)
            messages += SeedMessage("assistant", ASSISTANT_REPLIES[rng.nextInt(ASSISTANT_REPLIES.size)])
        }
        return SeedChat(index = index, title = "Seed ${request.seed}-$index: $label", messages = messages)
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
 * Keeps seeded values away from the recall driver's value space. Mirrors the pools in
 * `scripts/device/long_chat_thinking_driver.py` (branch `test/2878-long-chat-recall`, `build_facts`): WORD_POOL,
 * NUMBER_WORDS, FIRST_NAMES, LAST_NAMES, DRY_SUFFIXES. Update this mirror if those pools change.
 * The driver's shapes are a two-word codename, a 4-digit gate code, a Word-Suffix folder, a 2.dd set point,
 * a first and last name, and a 5-digit cabinet code. Any text that matches one of them is a collision.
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
        (DRIVER_WORDS + DRIVER_FIRST_NAMES + DRIVER_LAST_NAMES).toSet()
    private val rigShape = Regex(
        "\\b(${DRIVER_WORDS.joinToString("|")})\\s+(${DRIVER_NUMBER_WORDS.joinToString("|")})\\b",
    )
    private val folderShape = Regex(
        "\\b(${DRIVER_WORDS.joinToString("|")})-(${DRIVER_DRY_SUFFIXES.joinToString("|")})\\b",
    )
    private val fourDigitRun = Regex("\\d{4}")
    private val setPointShape = Regex("\\b2\\.\\d{2}\\b")
    private val tokenSplit = Regex("[^A-Za-z]+")

    /** True when [text] holds any value shape the recall driver can generate, or one of its named pools. */
    fun collides(text: String): Boolean {
        if (text.split(tokenSplit).any { it in namedTokens }) return true
        return rigShape.containsMatchIn(text) ||
            folderShape.containsMatchIn(text) ||
            fourDigitRun.containsMatchIn(text) ||
            setPointShape.containsMatchIn(text)
    }
}
