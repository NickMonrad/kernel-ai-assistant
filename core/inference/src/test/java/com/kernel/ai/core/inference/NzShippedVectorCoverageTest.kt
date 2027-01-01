package com.kernel.ai.core.inference

import java.io.File
import org.json.JSONArray
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Fails when a NZ fact's `vector_text` has no matching shipped vector (#3331). Seeding would then embed that fact on
 * every phone, which is slow. Regenerate the asset as described on [NzShippedVectors].
 */
class NzShippedVectorCoverageTest {

    @Test
    fun `every NZ fact has a shipped vector for its current text`() {
        val facts = File("src/main/assets/nz_truth_memories.json")
        val asset = File("src/main/assets/${NzShippedVectors.ASSET_NAME}")
        assertTrue(facts.isFile, "Could not find nz_truth_memories.json from ${File(".").absolutePath}")
        assertTrue(asset.isFile, "Missing ${NzShippedVectors.ASSET_NAME}. Regenerate it: see NzShippedVectors (KDoc).")

        val shipped = NzShippedVectors.fromBytes(asset.readBytes())
        val array = JSONArray(facts.readText())
        val missing = (0 until array.length()).map { array.getJSONObject(it) }.filter { fact ->
            shipped.vectorFor(fact.getString("id"), fact.optString("vector_text", fact.getString("definition"))) == null
        }.map { it.getString("id") }

        assertTrue(
            missing.isEmpty(),
            "No shipped vector matches the current vector_text of ${missing.size} fact(s): ${missing.joinToString()}. " +
                "Regenerate ${NzShippedVectors.ASSET_NAME}: run NzVectorExportReceiver on a debug build with the " +
                "Arctic model, pull the file and copy it to core/inference/src/main/assets/ (see NzShippedVectors KDoc).",
        )
    }
}
