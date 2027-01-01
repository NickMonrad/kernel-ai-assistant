package com.kernel.ai.core.inference

import com.kernel.ai.core.inference.download.KernelModel
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class NzShippedVectorsTest {

    private val model = KernelModel.ARCTIC_EMBED_M_V1_5.sha256.orEmpty()
    private val dim = NzShippedVectors.DIMENSIONS

    private fun vector(seed: Int) = FloatArray(dim) { (it + seed) * 0.001f }

    private fun entry(id: String, text: String, seed: Int) =
        NzShippedVectors.Entry(id, NzShippedVectors.sha256Hex(text), vector(seed))

    private fun bytes(vararg entries: NzShippedVectors.Entry, modelSha: String = model) =
        NzShippedVectors.encode(entries.toList(), modelSha)

    @Test
    fun `round trip returns the stored vector when the text hash matches`() {
        val shipped = NzShippedVectors.fromBytes(bytes(entry("nz_001", "hangi", 1)))

        assertArrayEquals(vector(1), shipped.vectorFor("nz_001", "hangi"))
        assertArrayEquals(vector(1), shipped.vectorForText("hangi"))
    }

    @Test
    fun `a changed fact text gets no shipped vector`() {
        val shipped = NzShippedVectors.fromBytes(bytes(entry("nz_001", "hangi", 1)))

        assertNull(shipped.vectorFor("nz_001", "hangi, the earth oven"))
        assertNull(shipped.vectorForText("hangi, the earth oven"))
    }

    @Test
    fun `an unknown id gets no shipped vector`() {
        val shipped = NzShippedVectors.fromBytes(bytes(entry("nz_001", "hangi", 1)))

        assertNull(shipped.vectorFor("nz_999", "hangi"))
    }

    @Test
    fun `a file made for another model is rejected as a whole`() {
        val shipped = NzShippedVectors.fromBytes(bytes(entry("nz_001", "hangi", 1), modelSha = "0".repeat(64)))

        assertNull(shipped.vectorFor("nz_001", "hangi"))
    }

    @Test
    fun `a file with another dimension is rejected as a whole`() {
        val file = NzShippedVectors.encode(
            listOf(NzShippedVectors.Entry("nz_001", NzShippedVectors.sha256Hex("hangi"), FloatArray(4) { 1f })),
            model,
            dimensions = 4,
        )
        val shipped = NzShippedVectors.fromBytes(file)

        assertNull(shipped.vectorFor("nz_001", "hangi"))
    }

    @Test
    fun `a damaged file is ignored as a whole`() {
        val good = bytes(entry("nz_001", "hangi", 1), entry("nz_002", "kai", 2))
        val damaged = good.copyOf().also { it[200] = (it[200] + 1).toByte() }
        val shipped = NzShippedVectors.fromBytes(damaged)

        assertNull(shipped.vectorFor("nz_001", "hangi"))
        assertNull(shipped.vectorFor("nz_002", "kai"))
    }

    @Test
    fun `a truncated file is ignored`() {
        val good = bytes(entry("nz_001", "hangi", 1))
        val shipped = NzShippedVectors.fromBytes(good.copyOf(good.size - 100))

        assertNull(shipped.vectorFor("nz_001", "hangi"))
    }

    @Test
    fun `a missing asset means no shipped vectors`() {
        val shipped = NzShippedVectors.fromBytes(null)

        assertNull(shipped.vectorFor("nz_001", "hangi"))
    }

    @Test
    fun `the file is the size the ticket expects for 170 facts`() {
        val entries = (1..170).map { entry("nz_%03d".format(it), "fact $it", it) }
        val size = NzShippedVectors.encode(entries, model).size

        assertNotNull(size)
        assertEquals(true, size in 500_000..600_000, "size was $size")
    }

    @Test
    fun `a file made for another vocabulary is rejected as a whole`() {
        val file = NzShippedVectors.encode(
            listOf(entry("nz_001", "hangi", 1)),
            model,
            vocabSha256 = "1".repeat(64),
        )
        val shipped = NzShippedVectors.fromBytes(file)

        assertNull(shipped.vectorFor("nz_001", "hangi"))
    }
}
