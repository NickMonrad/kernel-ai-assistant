package com.kernel.ai.core.inference.download

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.security.MessageDigest

class PartialDownloadTest {

    @TempDir
    lateinit var dir: File

    private val oldUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm"
    private val newUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/b36a48015f01c40eb6f973fc4dd3b7e67d1f734e/gemma-4-E4B-it.litertlm"

    private fun tmp() = File(dir, "gemma-4-E4B-it.litertlm.tmp")

    @Test
    fun `a partial from the same address resumes from its length`() {
        PartialDownload.begin(tmp(), newUrl)
        tmp().writeBytes(ByteArray(100))
        val offset = PartialDownload.begin(tmp(), newUrl)
        assertEquals(100L, offset)
        assertEquals(100L, tmp().length())
    }

    @Test
    fun `a partial from the old address is never joined to the new file`() {
        PartialDownload.begin(tmp(), oldUrl)
        tmp().writeBytes(ByteArray(100))
        val offset = PartialDownload.begin(tmp(), newUrl)
        assertEquals(0L, offset)
        assertFalse(tmp().exists())
        assertEquals(newUrl, PartialDownload.sourceFile(tmp()).readText())
    }

    @Test
    fun `a partial with no record of its address is discarded`() {
        tmp().writeBytes(ByteArray(100))
        val offset = PartialDownload.begin(tmp(), newUrl)
        assertEquals(0L, offset)
        assertFalse(tmp().exists())
    }

    @Test
    fun `finish removes the address record and keeps nothing`() {
        PartialDownload.begin(tmp(), newUrl)
        tmp().writeBytes(ByteArray(10))
        PartialDownload.finish(tmp())
        assertFalse(PartialDownload.sourceFile(tmp()).exists())
    }

    @Test
    fun `discard removes the partial and its record`() {
        PartialDownload.begin(tmp(), newUrl)
        tmp().writeBytes(ByteArray(10))
        PartialDownload.discard(tmp())
        assertFalse(tmp().exists())
        assertFalse(PartialDownload.sourceFile(tmp()).exists())
    }

    @Test
    fun `hashing a resumed prefix and then the rest equals hashing the whole file`() {
        val whole = ByteArray(10_000) { (it * 31 % 251).toByte() }
        tmp().writeBytes(whole.copyOfRange(0, 4_096))
        val digest = MessageDigest.getInstance("SHA-256")
        digest.feedFile(tmp(), tmp().length())
        digest.update(whole, 4_096, whole.size - 4_096)
        val expected = MessageDigest.getInstance("SHA-256").digest(whole).toHex()
        assertEquals(expected, digest.digest().toHex())
    }

    @Test
    fun `feedFile reads only the requested prefix`() {
        tmp().writeBytes(byteArrayOf(1, 2, 3, 4))
        val digest = MessageDigest.getInstance("SHA-256")
        digest.feedFile(tmp(), 2)
        assertEquals(
            MessageDigest.getInstance("SHA-256").digest(byteArrayOf(1, 2)).toHex(),
            digest.digest().toHex(),
        )
    }

    @Test
    fun `the address record is written only when the address changes`() {
        PartialDownload.begin(tmp(), newUrl)
        tmp().writeBytes(ByteArray(10))
        val source = PartialDownload.sourceFile(tmp())
        source.setLastModified(1_000_000L)
        PartialDownload.begin(tmp(), newUrl)
        assertEquals(1_000_000L, source.lastModified())
    }
}
