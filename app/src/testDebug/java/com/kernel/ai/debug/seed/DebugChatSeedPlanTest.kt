package com.kernel.ai.debug.seed

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DebugChatSeedPlanTest {

    @Test
    fun `same seed and request give identical corpus`() {
        val request = SeedRequest(chats = 12, turnsPerChat = 6, seed = 7L, topic = SeedTopic.MIXED)
        assertEquals(SeedCorpus.build(request), SeedCorpus.build(request))
    }

    @Test
    fun `different seeds give different corpus`() {
        val a = SeedCorpus.build(SeedRequest(chats = 10, seed = 7L))
        val b = SeedCorpus.build(SeedRequest(chats = 10, seed = 8L))
        assertTrue(a != b)
    }

    @Test
    fun `chat content does not depend on how many chats are requested`() {
        val small = SeedCorpus.build(SeedRequest(chats = 3, seed = 11L, topic = SeedTopic.SIMILAR))
        val large = SeedCorpus.build(SeedRequest(chats = 9, seed = 11L, topic = SeedTopic.SIMILAR))
        assertEquals(small, large.take(3))
    }

    @Test
    fun `each chat has turns times two messages, user then assistant`() {
        val chats = SeedCorpus.build(SeedRequest(chats = 5, turnsPerChat = 4, seed = 3L))
        chats.forEach { chat ->
            assertEquals(8, chat.messages.size)
            chat.messages.chunked(2).forEach { (user, assistant) ->
                assertEquals("user", user.role)
                assertEquals("assistant", assistant.role)
            }
            assertTrue(chat.messages.all { it.content.isNotBlank() })
        }
    }

    @Test
    fun `cap accepts 200 chats and rejects 201, zero and negative counts`() {
        assertEquals(200, SeedRequest(chats = 200).chats)
        assertThrows(IllegalArgumentException::class.java) { SeedRequest(chats = 201) }
        assertThrows(IllegalArgumentException::class.java) { SeedRequest(chats = 0) }
        assertThrows(IllegalArgumentException::class.java) { SeedRequest(chats = -1) }
    }

    @Test
    fun `turns are capped at 50 and must be at least one`() {
        assertEquals(50, SeedRequest(turnsPerChat = 50).turnsPerChat)
        assertThrows(IllegalArgumentException::class.java) { SeedRequest(turnsPerChat = 51) }
        assertThrows(IllegalArgumentException::class.java) { SeedRequest(turnsPerChat = 0) }
    }

    @Test
    fun `defaults are 40 chats, 6 turns, seed 1, similar`() {
        val request = SeedRequest()
        assertEquals(40, request.chats)
        assertEquals(6, request.turnsPerChat)
        assertEquals(1L, request.seed)
        assertEquals(SeedTopic.SIMILAR, request.topic)
    }

    @Test
    fun `topic parsing accepts the two wire names and rejects anything else`() {
        assertEquals(SeedTopic.SIMILAR, SeedTopic.parse("similar"))
        assertEquals(SeedTopic.MIXED, SeedTopic.parse(" Mixed "))
        assertEquals(SeedTopic.COMPETING, SeedTopic.parse("competing"))
        assertNull(SeedTopic.parse("garage"))
        assertNull(SeedTopic.parse(null))
    }

    @Test
    fun `mixed topic alternates shed chats with everyday chats`() {
        val chats = SeedCorpus.build(SeedRequest(chats = 6, seed = 5L, topic = SeedTopic.MIXED))
        val shedChats = chats.filter { it.title.endsWith("shed and workshop") }
        val everyday = chats.filter { it.title.endsWith("everyday") }
        assertEquals(3, shedChats.size)
        assertEquals(3, everyday.size)
    }

    @Test
    fun `similar topic places one or two fact turns in every chat`() {
        val chats = SeedCorpus.build(SeedRequest(chats = 20, seed = 9L, topic = SeedTopic.SIMILAR))
        chats.forEach { chat ->
            val facts = chat.messages.count { m -> m.role == "user" && FACT_KEYWORDS.any { m.content.contains(it) } }
            assertTrue(facts in 1..2, "chat ${chat.index} had $facts fact turns")
        }
    }

    @Test
    fun `driver value shapes are flagged by the guard`() {
        val driverValues = buildList {
            DriverValueGuard.DRIVER_WORDS.forEach { w ->
                DriverValueGuard.DRIVER_NUMBER_WORDS.forEach { n -> add("The bench rig is called $w $n.") }
                DriverValueGuard.DRIVER_DRY_SUFFIXES.forEach { s -> add("The folder is $w-$s.") }
            }
            add("The side door code is 1000.")
            add("The side door code is 9999.")
            add("The cabinet code is 10000.")
            add("The cabinet code is 99999.")
            add("The set point was 2.10 degrees.")
            add("The set point was 2.99 degrees.")
            add("Tobias Quillfeather runs it.")
            add("Greta Morrow runs it.")
        }
        driverValues.forEach { assertTrue(DriverValueGuard.collides(it), "not flagged: $it") }
    }

    @Test
    fun `seeded corpus never reuses a driver value shape, for every topic and many seeds`() {
        for (seed in 1L..40L) {
            SeedTopic.values().forEach { topic ->
                SeedCorpus.build(SeedRequest(chats = 40, turnsPerChat = 6, seed = seed, topic = topic)).forEach { chat ->
                    chat.messages.forEach { message ->
                        assertFalse(DriverValueGuard.collides(message.content), "seed $seed collides: ${message.content}")
                    }
                    assertFalse(DriverValueGuard.collides(chat.title), "title collides: ${chat.title}")
                }
            }
        }
    }

    @Test
    fun `seeded value pools are disjoint from the driver pools`() {
        val driverNamed = (DriverValueGuard.DRIVER_WORDS + DriverValueGuard.DRIVER_FIRST_NAMES +
            DriverValueGuard.DRIVER_LAST_NAMES + DriverValueGuard.DRIVER_DRY_SUFFIXES).toSet()
        val seeded = SeedCorpus.NICKNAMES + SeedCorpus.FOLDER_SUFFIXES + SeedCorpus.FIRST_NAMES + SeedCorpus.LAST_NAMES
        assertTrue(seeded.none { it in driverNamed }, "shared values: ${seeded.filter { it in driverNamed }}")
    }

    @Test
    fun `only seeded ids carry the prefix`() {
        val id = DebugChatSeedPlan.conversationId(seed = 7L, index = 2, nonce = "abc")
        assertTrue(DebugChatSeedPlan.isSeededConversationId(id))
        assertFalse(DebugChatSeedPlan.isSeededConversationId("3f2a0c1e-9b7d-4c55-8f0e-1a2b3c4d5e6f"))
        assertFalse(DebugChatSeedPlan.isSeededConversationId("my-debugseed-chat"))
    }

    @Test
    fun `competing topic mentions each recall subject at least ten times in 40 chats`() {
        val userTexts = SeedCorpus.build(SeedRequest(chats = 40, turnsPerChat = 6, seed = 1L, topic = SeedTopic.COMPETING))
            .flatMap { chat -> chat.messages.filter { it.role == "user" }.map { it.content } }
        COMPETING_KEYWORDS.forEach { keyword ->
            val hits = userTexts.count { it.contains(keyword, ignoreCase = true) }
            assertTrue(hits >= 10, "subject '$keyword' only in $hits user messages")
        }
    }

    @Test
    fun `competing topic has question-shaped messages for each subject`() {
        val userTexts = SeedCorpus.build(SeedRequest(chats = 40, turnsPerChat = 6, seed = 1L, topic = SeedTopic.COMPETING))
            .flatMap { chat -> chat.messages.filter { it.role == "user" }.map { it.content } }
        COMPETING_KEYWORDS.forEach { keyword ->
            assertTrue(userTexts.any { it.endsWith("?") && it.contains(keyword, ignoreCase = true) }, "no question for '$keyword'")
        }
    }

    @Test
    fun `competing topic has many distinct texts`() {
        val messages = SeedCorpus.build(SeedRequest(chats = 40, turnsPerChat = 6, seed = 1L, topic = SeedTopic.COMPETING))
            .flatMap { it.messages }
        val distinctUser = messages.filter { it.role == "user" }.map { it.content }.toSet().size
        assertTrue(distinctUser >= 150, "only $distinctUser distinct user texts")
    }

    @Test
    fun `competing replies to questions give a value that is not a driver value`() {
        SeedCorpus.build(SeedRequest(chats = 40, seed = 3L, topic = SeedTopic.COMPETING)).forEach { chat ->
            chat.messages.forEach { assertFalse(DriverValueGuard.collides(it.content), it.content) }
        }
    }

    @Test
    fun `seed args default when absent and read typed values`() {
        val request = SeedArgs.parse { null }
        assertEquals(SeedRequest(), request)
        val typed = SeedArgs.parse(mapOf("chats" to 12, "turns" to 4, "seed" to 7, "topic" to "competing")::get)
        assertEquals(SeedRequest(chats = 12, turnsPerChat = 4, seed = 7L, topic = SeedTopic.COMPETING), typed)
    }

    @Test
    fun `seed arg given as a long is an error, not the default`() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            SeedArgs.parse(mapOf("seed" to 7L)::get)
        }
        assertTrue(error.message!!.contains("seed must be an integer"), error.message)
    }

    @Test
    fun `chats or turns given as strings are errors`() {
        assertThrows(IllegalArgumentException::class.java) { SeedArgs.parse(mapOf("chats" to "40")::get) }
        assertThrows(IllegalArgumentException::class.java) { SeedArgs.parse(mapOf("turns" to "6")::get) }
    }

    @Test
    fun `topic given as a non-string or an unknown name is an error`() {
        assertThrows(IllegalArgumentException::class.java) { SeedArgs.parse(mapOf("topic" to 3)::get) }
        assertThrows(IllegalArgumentException::class.java) { SeedArgs.parse(mapOf("topic" to "garage")::get) }
    }

    @Test
    fun `out of range values from args still throw`() {
        assertThrows(IllegalArgumentException::class.java) { SeedArgs.parse(mapOf("chats" to 201)::get) }
        assertThrows(IllegalArgumentException::class.java) { SeedArgs.parse(mapOf("turns" to 0)::get) }
    }

    @Test
    fun `driver value guard ignores case`() {
        assertTrue(DriverValueGuard.collides("the codename is larkspur seven"))
        assertTrue(DriverValueGuard.collides("folder LARKSPUR-DRY"))
        assertTrue(DriverValueGuard.collides("a name: tobias QUILLFEATHER"))
    }

    @Test
    fun `guard mirrors the driver's value pools (drift fails)`() {
        val driver = java.io.File("../scripts/device/long_chat_thinking_driver.py")
        org.junit.jupiter.api.Assumptions.assumeTrue(driver.isFile, "driver not in this checkout")
        val text = driver.readText()
        fun pool(name: String): List<String> {
            val match = Regex("(?m)^$name\\s*=\\s*\\((.*?)\\)", RegexOption.DOT_MATCHES_ALL).find(text)
            org.junit.jupiter.api.Assumptions.assumeTrue(match != null, "driver has no $name (recall mode not on this branch)")
            return Regex("\"([^\"]*)\"").findAll(match!!.groupValues[1]).map { it.groupValues[1] }.toList()
        }
        assertEquals(DriverValueGuard.DRIVER_WORDS, pool("WORD_POOL"))
        assertEquals(DriverValueGuard.DRIVER_NUMBER_WORDS, pool("NUMBER_WORDS"))
        assertEquals(DriverValueGuard.DRIVER_FIRST_NAMES, pool("FIRST_NAMES"))
        assertEquals(DriverValueGuard.DRIVER_LAST_NAMES, pool("LAST_NAMES"))
        assertEquals(DriverValueGuard.DRIVER_DRY_SUFFIXES, pool("DRY_SUFFIXES"))
    }

    private companion object {
        val COMPETING_KEYWORDS = listOf("rig", "side door", "dry run", "cold room", "Thursday workshop", "cabinet")
        val FACT_KEYWORDS = listOf("nicknamed", "code", "planning folder", "cool store", "repair cafe", "padlock")
    }
}
