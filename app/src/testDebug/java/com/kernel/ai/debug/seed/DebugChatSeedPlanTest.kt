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

    private companion object {
        val FACT_KEYWORDS = listOf("nicknamed", "code", "planning folder", "cool store", "repair cafe", "padlock")
    }
}
