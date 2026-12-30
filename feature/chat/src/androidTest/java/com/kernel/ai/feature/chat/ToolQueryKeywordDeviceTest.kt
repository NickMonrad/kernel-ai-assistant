package com.kernel.ai.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #3059 on device: the tool-query patterns, compiled and run on the Android regex engine (ICU), which rejects some syntax the
 * desktop JVM accepts and gives \w and \b Unicode meanings (#1968). At least one phrase for each new pattern.
 */
@RunWith(AndroidJUnit4::class)
class ToolQueryKeywordDeviceTest {

    @Test
    fun commandsAndQuestionsForAToolAreToolQueries() {
        listOf(
            "um save that", "can u save my gate code", "the gate code is 4417 save that please", "I need my gate code saved",
            "what's my address navigate to it", "what's my mum's number call her", "what's my address and navigate to my mum's",
            "what's my shoe size and then store it", "what I need is for you to call Mum", "which reminds me I need to call Mum",
            "when I get home turn off the heater", "what percentage is my battery", "what’s my phone battery at",
            "what times are my alarms", "what time is it", "what’s on my calendar", "I'd like to hear my chill playlist",
            "add toothpaste to the shopping", "add tomorrow's dentist appointment", "remind me what I need when I get home",
        ).forEach { assertTrue(it, looksLikeToolQuery(it)) }
    }

    @Test
    fun questionsAboutTheUsersThingsAreNot() {
        listOf(
            "Where is my kayak stored?", "Where’s my snorkel stored?", "kia ora where is my drill battery", "in which cupboard do I store my tent",
            "can you please tell me what time my bus leaves", "remind me where my passport is", "is my drill battery in the garage",
            "what battery does my smoke alarm take", "How do I store and label my seeds?", "where is my whānau’s photo stored",
            "which day do we have to call my landlord", "don't save that", "why did you save that", "add toothpaste", "Is the museum display any good?",
        ).forEach { assertFalse(it, looksLikeToolQuery(it)) }
    }

    @Test
    fun aLongRunOfFillersDoesNotOverflowTheStack() {
        assertFalse(looksLikeToolQuery("so ".repeat(5_000) + "where is my kayak"))
        assertTrue(looksLikeToolQuery("um ok ".repeat(5_000) + "save that"))
    }
}
