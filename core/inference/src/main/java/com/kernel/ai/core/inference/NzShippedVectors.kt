package com.kernel.ai.core.inference

import android.content.Context
import android.util.Log
import com.kernel.ai.core.inference.download.KernelModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "NzShippedVectors"

/**
 * Ready-made vectors for the NZ truth facts (#3331), shipped as `nz_truth_vectors.bin` in this module's assets.
 *
 * Every phone runs the same pinned embedding model file, so a vector computed here is the vector the phone would
 * compute for the same text. Seeding uses a shipped vector only when all three checks match: the model hash in the
 * header is the pinned [KernelModel.ARCTIC_EMBED_M_V1_5] hash, the dimension is the one the index expects, and the
 * SHA-256 of the fact's `vector_text` equals the hash stored with that fact's vector. The header also pins the
 * vocabulary file's SHA-256, because the tokenizer decides the vector. Anything else is embedded on the phone, as before.
 *
 * File layout (integers are little-endian):
 * ```
 * magic        4 bytes  "NZV1"
 * version      u32      2
 * model sha256 32 bytes raw
 * vocab sha256 32 bytes raw (the Arctic vocabulary file, KernelModel.ARCTIC_EMBED_V1_5_VOCAB)
 * dimensions   u32
 * count        u32
 * count × entry:
 *   id length  u16, then the id in UTF-8
 *   text sha256 32 bytes raw (SHA-256 of the fact's vector_text, UTF-8)
 *   dimensions × float32 (the L2-normalised vector)
 * trailer      32 bytes raw: SHA-256 of every byte before it
 * ```
 * The trailer catches a damaged file, which is then ignored as a whole.
 *
 * ## Regenerating the asset
 * Whenever a fact's `vector_text` (or the set of facts) changes, rebuild the file from a debug build on a phone that
 * has the Arctic model: install the debug APK, then `adb shell am broadcast -n ai.jandal.assistant.debug/com.kernel.ai.debug.nz.NzVectorExportReceiver
 * -a ai.jandal.assistant.debug.EXPORT_NZ_VECTORS`. The file is written to the app's external files directory as
 * `nz_truth_vectors.bin`; pull it with `adb pull`, copy it over `core/inference/src/main/assets/nz_truth_vectors.bin`
 * and run `:core:inference:testDebugUnitTest`. The coverage test names every fact still missing a matching vector.
 * If the vocabulary file changes, the header check rejects the old file as a whole, so regenerate it the same way.
 */
@Singleton
class NzShippedVectors private constructor(
    private val loadBytes: () -> ByteArray?,
    private val expectedModelSha256: String,
    private val expectedVocabSha256: String,
    private val expectedDimensions: Int,
    /** Receives the one-line warnings; the app passes Log.w, tests pass nothing so the JVM never touches Log. */
    private val warn: (String) -> Unit,
) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        loadBytes = {
            try {
                context.assets.open(ASSET_NAME).use { it.readBytes() }
            } catch (e: Exception) {
                Log.w(TAG, "Shipped NZ vectors are not available: ${e.javaClass.simpleName}")
                null
            }
        },
        expectedModelSha256 = KernelModel.ARCTIC_EMBED_M_V1_5.sha256.orEmpty(),
        expectedVocabSha256 = KernelModel.ARCTIC_EMBED_V1_5_VOCAB.sha256.orEmpty(),
        expectedDimensions = DIMENSIONS,
        warn = { Log.w(TAG, it) },
    )

    /** Parsed on first use. Null when the asset is missing, damaged or was made for another model or dimension. */
    private val index: Index? by lazy {
        val bytes = loadBytes()
        if (bytes == null) {
            warn("No shipped NZ vectors; facts will be embedded on the phone")
            null
        } else {
            parse(bytes, expectedModelSha256, expectedVocabSha256, expectedDimensions).also {
                if (it == null) warn("Shipped NZ vectors rejected (damaged or other model); embedding on the phone")
            }
        }
    }

    /** The shipped vector for fact [id] when its stored text hash matches [vectorText]; null otherwise. */
    fun vectorFor(id: String, vectorText: String): FloatArray? {
        val entry = index?.byId?.get(id) ?: return null
        if (entry.textSha256 != sha256Hex(vectorText)) return null
        return entry.vector.copyOf()
    }

    /** The shipped vector whose stored text hash is the hash of [text]; used when a kiwi row is re-indexed. */
    fun vectorForText(text: String): FloatArray? {
        val entry = index?.byTextSha?.get(sha256Hex(text)) ?: return null
        return entry.vector.copyOf()
    }

    /** One fact's record: its text hash and its vector. */
    class Entry(val id: String, val textSha256: String, val vector: FloatArray)

    internal class Index(val byId: Map<String, Entry>, val byTextSha: Map<String, Entry>)

    companion object {
        const val ASSET_NAME = "nz_truth_vectors.bin"
        const val DIMENSIONS = 768
        private const val VERSION = 2
        /** magic + version + model hash + vocabulary hash + dimensions + count. */
        private const val HEADER_BYTES = 4 + 4 + 32 + 32 + 4 + 4
        private val MAGIC = "NZV1".toByteArray(Charsets.US_ASCII)
        private const val HASH_BYTES = 32

        /** Builds a shipped-vector source from raw file bytes. For tests and tools; the app uses the asset. */
        fun fromBytes(
            bytes: ByteArray?,
            modelSha256: String = KernelModel.ARCTIC_EMBED_M_V1_5.sha256.orEmpty(),
            vocabSha256: String = KernelModel.ARCTIC_EMBED_V1_5_VOCAB.sha256.orEmpty(),
        ): NzShippedVectors = NzShippedVectors({ bytes }, modelSha256, vocabSha256, DIMENSIONS, warn = {})

        /** Serialises [entries] into the file layout above. Every vector must have [dimensions] values. */
        fun encode(
            entries: List<Entry>,
            modelSha256: String,
            vocabSha256: String = KernelModel.ARCTIC_EMBED_V1_5_VOCAB.sha256.orEmpty(),
            dimensions: Int = DIMENSIONS,
        ): ByteArray {
            val body = ByteArrayOutputStream()
            val header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            header.put(MAGIC).putInt(VERSION).put(hexToBytes(modelSha256)).put(hexToBytes(vocabSha256))
                .putInt(dimensions).putInt(entries.size)
            body.write(header.array())
            for (entry in entries) {
                require(entry.vector.size == dimensions) { "Vector for ${entry.id} has ${entry.vector.size} values, expected $dimensions" }
                val idBytes = entry.id.toByteArray(Charsets.UTF_8)
                require(idBytes.size <= 0xFFFF) { "Fact id too long: ${entry.id}" }
                val record = ByteBuffer.allocate(2 + idBytes.size + HASH_BYTES + dimensions * 4).order(ByteOrder.LITTLE_ENDIAN)
                record.putShort(idBytes.size.toShort()).put(idBytes).put(hexToBytes(entry.textSha256))
                entry.vector.forEach { record.putFloat(it) }
                body.write(record.array())
            }
            val bytes = body.toByteArray()
            return bytes + sha256Bytes(bytes)
        }

        /** Parses and verifies [bytes]. Returns null for any damage, a different model hash or a different dimension. */
        internal fun parse(
            bytes: ByteArray,
            expectedModelSha256: String,
            expectedVocabSha256: String,
            expectedDimensions: Int,
        ): Index? = try {
            if (bytes.size < HEADER_BYTES + HASH_BYTES) return null
            val bodyLength = bytes.size - HASH_BYTES
            val body = bytes.copyOfRange(0, bodyLength)
            if (!sha256Bytes(body).contentEquals(bytes.copyOfRange(bodyLength, bytes.size))) return null
            val buf = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4).also { buf.get(it) }
            if (!magic.contentEquals(MAGIC)) return null
            if (buf.int != VERSION) return null
            val modelSha = ByteArray(HASH_BYTES).also { buf.get(it) }
            if (bytesToHex(modelSha) != expectedModelSha256.lowercase()) return null
            val vocabSha = ByteArray(HASH_BYTES).also { buf.get(it) }
            if (bytesToHex(vocabSha) != expectedVocabSha256.lowercase()) return null
            val dimensions = buf.int
            if (dimensions != expectedDimensions) return null
            val count = buf.int
            val entries = ArrayList<Entry>(count)
            repeat(count) {
                val idLength = buf.short.toInt() and 0xFFFF
                val id = ByteArray(idLength).also { buf.get(it) }.toString(Charsets.UTF_8)
                val textSha = ByteArray(HASH_BYTES).also { buf.get(it) }
                val vector = FloatArray(dimensions) { buf.float }
                entries += Entry(id, bytesToHex(textSha), vector)
            }
            if (buf.remaining() != 0) return null
            Index(
                byId = entries.associateBy { it.id },
                byTextSha = entries.associateBy { it.textSha256 },
            )
        } catch (e: RuntimeException) {
            null
        }

        /** SHA-256 of [text] as lower-case hex, the form stored in the file. */
        fun sha256Hex(text: String): String = bytesToHex(sha256Bytes(text.toByteArray(Charsets.UTF_8)))

        private fun sha256Bytes(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

        private fun bytesToHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

        private fun hexToBytes(hex: String): ByteArray {
            require(hex.length == HASH_BYTES * 2) { "Expected a SHA-256 hex digest" }
            return ByteArray(HASH_BYTES) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
    }
}
