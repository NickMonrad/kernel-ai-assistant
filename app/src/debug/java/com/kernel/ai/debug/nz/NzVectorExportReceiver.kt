package com.kernel.ai.debug.nz

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.kernel.ai.core.inference.EmbeddingEngine
import com.kernel.ai.core.inference.JandalPersona
import com.kernel.ai.core.inference.NzShippedVectors
import com.kernel.ai.core.inference.download.KernelModel
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/**
 * Debug-only (#3331): writes `nz_truth_vectors.bin`, the ready-made vectors for the NZ truth facts, from this phone's
 * real embedding engine. Explicit component only, and the manifest entry requires DUMP, so only `adb shell` can send it:
 *
 * `adb shell am broadcast -n ai.jandal.assistant.debug/com.kernel.ai.debug.nz.NzVectorExportReceiver -a ai.jandal.assistant.debug.EXPORT_NZ_VECTORS`
 *
 * The file lands in the app's external files directory. Pull it with `adb pull`, then copy it to
 * `core/inference/src/main/assets/nz_truth_vectors.bin` (regeneration steps: [NzShippedVectors]). Nothing is written
 * unless every fact gets a vector of the expected dimension. Logs `nz vectors wrote <n> facts` or a refusal reason.
 */
class NzVectorExportReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val entry = EntryPointAccessors.fromApplication(app, NzVectorExportEntryPoint::class.java)
                val persona = entry.jandalPersona()
                val engine = entry.embeddingEngine()
                if (intent.action == ACTION_COMPARE) {
                    compare(persona, engine, NzShippedVectors(app))
                } else {
                    export(app, persona, engine)
                }
            } catch (e: Exception) {
                Log.w(TAG, "nz vectors export failed: ${e.javaClass.simpleName}")
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun export(context: Context, persona: JandalPersona, engine: EmbeddingEngine) {
        val truths = persona.nzTruths
        if (truths.isEmpty()) {
            Log.w(TAG, "nz vectors refused: no facts loaded")
            return
        }
        val entries = ArrayList<NzShippedVectors.Entry>(truths.size)
        for (truth in truths) {
            val vector = engine.embedDocument(truth.vectorText)
            if (vector.size != NzShippedVectors.DIMENSIONS) {
                Log.w(TAG, "nz vectors refused: no vector for a fact (engine not ready?)")
                return
            }
            entries += NzShippedVectors.Entry(
                id = truth.id,
                textSha256 = NzShippedVectors.sha256Hex(truth.vectorText),
                vector = vector,
            )
        }
        val bytes = NzShippedVectors.encode(entries, KernelModel.ARCTIC_EMBED_M_V1_5.sha256.orEmpty())
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val target = File(dir, NzShippedVectors.ASSET_NAME)
        val temp = File(dir, "${NzShippedVectors.ASSET_NAME}.tmp")
        temp.writeBytes(bytes)
        check(temp.renameTo(target) || (target.delete() && temp.renameTo(target)))
        Log.i(TAG, "nz vectors wrote ${entries.size} facts, ${bytes.size} bytes")
    }

    /**
     * Compares the shipped vectors with vectors this phone embeds now (#3331): cosine per fact (both are unit length, so
     * the dot product is the cosine), then whether the top 3 facts match for each test query. Logs `nz compare ...`.
     */
    private suspend fun compare(persona: JandalPersona, engine: EmbeddingEngine, shipped: NzShippedVectors) {
        val truths = persona.nzTruths
        val fresh = truths.map { engine.embedDocument(it.vectorText) }
        val shippedDocs = truths.map { shipped.vectorFor(it.id, it.vectorText) }
        if (shippedDocs.any { it == null } || fresh.any { it.size != NzShippedVectors.DIMENSIONS }) {
            Log.w(TAG, "nz compare refused: missing shipped or fresh vector")
            return
        }
        val cosines = truths.indices.map { dot(shippedDocs[it]!!, fresh[it]) }
        Log.i(TAG, "nz compare facts=${cosines.size} cosine min=%.5f mean=%.5f".format(cosines.min(), cosines.average()))
        var sameTop3 = 0
        for (query in COMPARE_QUERIES) {
            val q = engine.embedQuery(query)
            val shippedTop = truths.indices.sortedByDescending { dot(q, shippedDocs[it]!!) }.take(3).map { truths[it].id }
            val freshTop = truths.indices.sortedByDescending { dot(q, fresh[it]) }.take(3).map { truths[it].id }
            if (shippedTop == freshTop) sameTop3++
            Log.i(TAG, "nz compare query=\"$query\" shipped=$shippedTop fresh=$freshTop same=${shippedTop == freshTop}")
        }
        Log.i(TAG, "nz compare top3 same for $sameTop3 of ${COMPARE_QUERIES.size} queries")
    }

    private fun dot(a: FloatArray, b: FloatArray): Double {
        var sum = 0.0
        for (i in a.indices) sum += a[i].toDouble() * b[i].toDouble()
        return sum
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface NzVectorExportEntryPoint {
        fun jandalPersona(): JandalPersona
        fun embeddingEngine(): EmbeddingEngine
    }

    private companion object {
        const val TAG = "NzVectorExport"
        const val ACTION_COMPARE = "ai.jandal.assistant.debug.COMPARE_NZ_VECTORS"
        val COMPARE_QUERIES = listOf(
            "what does sweet as mean",
            "what is a hangi",
            "what is a jandal",
            "tell me about kia ora",
            "what is a dairy",
            "what does chur mean",
            "what is a bach",
            "what is pavlova",
            "what is the haka",
            "what does yeah nah mean",
            "what is pohutukawa",
            "what is a flat white",
            "what does mate mean",
            "what is a pie cart",
            "what is a long weekend in new zealand",
        )
    }
}
