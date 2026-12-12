package com.kernel.ai.feature.chat

import com.kernel.ai.core.inference.JandalPersona
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * #2587 (review L1): the sound-alike routing against the REAL glossary and pronunciation lexicon assets, not fixtures.
 * Same loading style as NzTruthDefinitionInstructionTest: the module working directory is feature/chat.
 */
class SoundAlikeRealAssetsTest {

    private val glossary: List<JandalPersona.NzTruthEntry> by lazy { loadGlossary() }
    private val lexicon: List<String> by lazy { loadLexicon() }
    private val spokenWordFor: (String) -> String? = { term ->
        lexicon.firstOrNull { nzLookupKey(it) == nzLookupKey(term) }
    }

    private fun reply(text: String): String? = pronunciationReply(text, glossary, spokenWordFor) { lexicon }

    @Test
    fun `spelled te reo words outside the pool keep the pointer on the real assets`() {
        listOf("Waitangi", "wairua", "taurapa").forEach { word ->
            assertEquals(TE_AKA_PRONUNCIATION_POINTER, reply("how do you say $word"), word)
        }
        assertNull(reply("how do you say Te Rangi"))
    }

    @Test
    fun `english names and words get no curated sound-alike reply on the real assets`() {
        listOf(
            "Mallory", "Moreno", "Lorena", "cavity", "wapiti", "ketone",
            "torero", "Tanika", "Kumari", "turati", "Kourou", "porphyry",
        ).forEach { word ->
            val answer = reply("how do you say $word")
            assertFalse(answer?.startsWith("Here's how I say it") == true, "$word -> $answer")
        }
    }

    @Test
    fun `single english words one edit or two from a te reo word get no curated reply on the real assets`() {
        listOf("tamarillo", "maturity", "metadata", "makarrata", "talarico", "annemarie", "manga").forEach { word ->
            val answer = reply("how do you say $word")
            assertFalse(answer?.startsWith("Here's how I say it") == true, "$word -> $answer")
        }
    }

    @Test
    fun `the issue's mangles route to their te reo words on the real assets`() {
        assertEquals("Here's how I say it: Tangihanga. $TE_AKA_PRONUNCIATION_POINTER", reply("how do you say Tangy Hanger"))
        assertEquals("Here's how I say it: Whakatāne. $TE_AKA_PRONUNCIATION_POINTER", reply("how do you say Wakatane"))
    }

    private fun assetFile(relative: String): File =
        sequenceOf(File("../../$relative"), File(relative)).first(File::isFile)

    private fun loadGlossary(): List<JandalPersona.NzTruthEntry> {
        val entries = JSONArray(assetFile("core/inference/src/main/assets/nz_truth_memories.json").readText())
        return List(entries.length()) { index ->
            val obj = entries.getJSONObject(index)
            JandalPersona.NzTruthEntry(
                id = obj.getString("id"),
                term = obj.getString("term"),
                category = obj.getString("category"),
                definition = obj.getString("definition"),
                triggerContext = obj.optString("trigger_context"),
                vibeLevel = obj.optInt("vibe_level"),
                vectorText = obj.optString("vector_text"),
                metadataJson = obj.optJSONObject("metadata")?.toString() ?: "{}",
            )
        }
    }

    private fun loadLexicon(): List<String> {
        val root = JSONObject(assetFile("core/voice/src/lexicon/assets/pronunciation_lexicon.json").readText())
        val entries = root.getJSONArray("entries")
        return List(entries.length()) { entries.getJSONObject(it).getString("word") }
    }
}
