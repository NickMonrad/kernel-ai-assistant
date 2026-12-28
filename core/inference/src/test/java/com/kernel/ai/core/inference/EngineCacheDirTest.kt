package com.kernel.ai.core.inference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class EngineCacheDirTest {
    @TempDir
    lateinit var dir: File

    private lateinit var cache: File
    private lateinit var model: File

    @BeforeEach
    fun setUp() {
        cache = File(dir, "cache").also { it.mkdirs() }
        model = File(dir, "gemma-4-E4B-it.litertlm")
        putModel("old", 1_000_000_000_000L)
    }

    private fun putModel(text: String, modified: Long) {
        model.writeText(text)
        assertTrue(model.setLastModified(modified))
    }

    private fun load() = engineCacheDir(cache, model)

    @Test
    fun `the same file keeps its folder and what is in it`() {
        val first = load()
        File(first, "weights.bin").writeText("w")

        assertEquals(first, load())
        assertEquals("w", File(first, "weights.bin").readText())
    }

    @Test
    fun `a changed file gets another folder and the old one goes`() {
        val old = load()
        File(old, "weights.bin").writeText("old")
        putModel("new model", 1_100_000_000_000L)

        val new = load()

        assertNotEquals(old, new)
        assertTrue(File(new).isDirectory)
        assertTrue(File(new).list().orEmpty().isEmpty())
        assertFalse(File(old).exists())
    }

    @Test
    fun `a file with the same size and another time, or the same time and another size, is a changed file`() {
        val first = load()
        putModel("new", 1_100_000_000_000L)
        val otherTime = load()
        putModel("longer", 1_100_000_000_000L)
        val otherSize = load()

        assertEquals(3, setOf(first, otherTime, otherSize).size)
    }

    @Test
    fun `the caches of another model and other files in the app cache stay`() {
        val other = File(dir, "gemma-4-E2B-it.litertlm").also { it.writeText("e2b") }
        val otherFolder = engineCacheDir(cache, other)
        val otherDirect = File(cache, "gemma-4-E2B-it.litertlm_1_3.xnnpack_cache").also { it.writeText("x") }
        val log = File(cache, "kernel_debug_log_1.txt").also { it.writeText("log") }

        load()
        putModel("new model", 1_100_000_000_000L)
        load()

        assertTrue(File(otherFolder).isDirectory)
        assertTrue(otherDirect.exists())
        assertTrue(log.exists())
    }

    @Test
    fun `caches written by an earlier app version stay in use until the file changes`() {
        val present = File(cache, "${model.name}_1000000000_3_mldrift_weight_cache.bin").also { it.writeText("p") }
        val stale = File(cache, "${model.name}_900000000_3.xnnpack_cache").also { it.writeText("s") }

        assertEquals(cache.absolutePath, load())
        assertTrue(present.exists())
        assertFalse(stale.exists())

        putModel("new model", 1_100_000_000_000L)

        assertNotEquals(cache.absolutePath, load())
        assertFalse(present.exists())
    }

    @Test
    fun `without a folder of its own the engine uses no cache`() {
        File(cache, "litertlm").writeText("not a folder")

        assertEquals(":nocache", load())
    }
}
