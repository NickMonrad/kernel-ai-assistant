package com.kernel.ai.core.inference.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.security.MessageDigest

class ModelFileTransferTest {

    @TempDir
    lateinit var dir: File

    private val url = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/b36a48015f01c40eb6f973fc4dd3b7e67d1f734e/gemma-4-E4B-it.litertlm"
    private val whole = ByteArray(10_000) { (it * 31 % 251).toByte() }
    private val wholeSha = sha256(whole)

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun tmp() = File(dir, "gemma-4-E4B-it.litertlm.tmp")
    private fun out() = File(dir, "gemma-4-E4B-it.litertlm")
    private fun request(sha: String? = wholeSha) = TransferRequest(
        url = url,
        tmpFile = tmp(),
        outputFile = out(),
        totalBytes = whole.size.toLong(),
        expectedSha256 = sha,
        displayName = "Gemma 4 E-4B",
    )

    /** [blockUntilClosed]: the read blocks like a stalled socket until the connection is disconnected. */
    private class Reply(
        val status: Int,
        val body: ByteArray,
        val beforeRead: ((readNumber: Int) -> Unit)? = null,
        val blockUntilClosed: Boolean = false,
    )

    /** Serves the scripted replies in order and records the headers of every request. */
    private class Script(vararg replies: Reply) {
        private val queue = ArrayDeque(replies.toList())
        val headers = mutableListOf<Map<String, String>>()

        val open: (String, Map<String, String>) -> HttpURLConnection = { _, requestHeaders ->
            headers += requestHeaders
            val reply = queue.removeFirst()
            Fake(URL("https://huggingface.co/x"), reply)
        }

        private class Fake(url: URL, private val reply: Reply) : HttpURLConnection(url) {
            @Volatile var closed = false
            override fun getResponseCode(): Int = reply.status
            override fun getInputStream(): InputStream = object : InputStream() {
                private val inner = ByteArrayInputStream(reply.body)
                private var reads = 0
                override fun read(): Int = inner.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    reads += 1
                    reply.beforeRead?.invoke(reads)
                    if (reply.blockUntilClosed) {
                        while (!closed) Thread.sleep(5)
                        throw IOException("Socket closed")
                    }
                    return inner.read(b, off, minOf(len, 4_096))
                }
            }
            override fun connect() = Unit
            override fun disconnect() {
                closed = true
            }
            override fun usingProxy(): Boolean = false
        }
    }

    private fun install(script: Script, request: TransferRequest = request()) = runBlocking {
        ModelFileTransfer.install(request, script.open)
    }

    @Test
    fun `a fresh download is verified, installed, and leaves no partial or record`() {
        val script = Script(Reply(200, whole))
        install(script)
        assertTrue(out().readBytes().contentEquals(whole))
        assertFalse(tmp().exists())
        assertFalse(PartialDownload.sourceFile(tmp()).exists())
        assertNull(script.headers.single()["Range"])
    }

    @Test
    fun `a 206 continues the partial and the whole file still hashes`() {
        PartialDownload.begin(tmp(), url)
        tmp().writeBytes(whole.copyOfRange(0, 4_000))
        val script = Script(Reply(206, whole.copyOfRange(4_000, whole.size)))
        install(script)
        assertEquals("bytes=4000-", script.headers.single()["Range"])
        assertTrue(out().readBytes().contentEquals(whole))
    }

    @Test
    fun `a 200 after a Range request rewrites the partial from zero and still verifies`() {
        PartialDownload.begin(tmp(), url)
        tmp().writeBytes(whole.copyOfRange(0, 4_000))
        val script = Script(Reply(200, whole))
        install(script)
        assertEquals("bytes=4000-", script.headers.single()["Range"])
        assertTrue(out().readBytes().contentEquals(whole))
    }

    @Test
    fun `a 416 on a complete good partial installs it without a second request`() {
        PartialDownload.begin(tmp(), url)
        tmp().writeBytes(whole)
        val script = Script(Reply(416, ByteArray(0)))
        install(script)
        assertEquals(1, script.headers.size)
        assertTrue(out().readBytes().contentEquals(whole))
    }

    @Test
    fun `a 416 on a bad partial discards it and restarts once from zero`() {
        PartialDownload.begin(tmp(), url)
        tmp().writeBytes(ByteArray(4_000) { 7 })
        val script = Script(Reply(416, ByteArray(0)), Reply(200, whole))
        install(script)
        assertEquals(2, script.headers.size)
        assertEquals("bytes=4000-", script.headers[0]["Range"])
        assertNull(script.headers[1]["Range"])
        assertTrue(out().readBytes().contentEquals(whole))
    }

    @Test
    fun `a second 416 after the restart fails instead of looping`() {
        PartialDownload.begin(tmp(), url)
        tmp().writeBytes(ByteArray(4_000) { 7 })
        val script = Script(Reply(416, ByteArray(0)), Reply(416, ByteArray(0)))
        assertThrows(IOException::class.java) { install(script) }
        assertEquals(2, script.headers.size)
        assertFalse(out().exists())
    }

    @Test
    fun `a hash mismatch deletes the partial, installs nothing, and names the model`() {
        val wrong = ByteArray(whole.size) { 1 }
        val script = Script(Reply(200, wrong))
        val error = assertThrows(IOException::class.java) { install(script) }
        assertTrue(error.message!!.contains("Gemma 4 E-4B"))
        assertTrue(error.message!!.contains("did not match"))
        assertFalse(out().exists())
        assertFalse(tmp().exists())
        assertFalse(PartialDownload.sourceFile(tmp()).exists())
    }

    @Test
    fun `a file changed under the writer fails the length check and is discarded`() {
        // The second read finds the partial deleted by another writer, so the bytes written no longer match the disk.
        val changed = Script(Reply(200, whole, beforeRead = { readNumber -> if (readNumber == 2) tmp().delete() }))
        PartialDownload.begin(tmp(), url)
        val error = assertThrows(IOException::class.java) { install(changed) }
        assertTrue(error.message!!.contains("incomplete"))
        assertFalse(out().exists())
        assertFalse(tmp().exists())
    }

    @Test
    fun `a failed rename keeps the address record, so the rename happens before the record is dropped`() {
        // A non-empty directory at the final path makes the rename fail after the checksum passed.
        out().mkdirs()
        File(out(), "blocker").writeText("x")
        val script = Script(Reply(200, whole))
        assertThrows(IOException::class.java) { install(script) }
        assertTrue(PartialDownload.sourceFile(tmp()).exists())
        assertEquals(url, PartialDownload.sourceFile(tmp()).readText())
    }

    @Test
    fun `an update replaces the older file`() {
        out().writeText("older model")
        install(Script(Reply(200, whole)))
        assertTrue(out().readBytes().contentEquals(whole))
        assertFalse(tmp().exists())
    }

    @Test
    fun `a failed rename keeps the older file and the finished download`() {
        out().writeText("older model")
        val request = TransferRequest(
            url = url,
            tmpFile = object : File(tmp().path) {
                override fun renameTo(dest: File): Boolean = false
            },
            outputFile = out(),
            totalBytes = whole.size.toLong(),
            expectedSha256 = wholeSha,
            displayName = "Gemma 4 E-4B",
        )
        assertThrows(IOException::class.java) {
            runBlocking { ModelFileTransfer.install(request, Script(Reply(200, whole)).open) }
        }
        assertEquals("older model", out().readText())
        assertTrue(tmp().readBytes().contentEquals(whole))
    }

    @Test
    fun `a second install for the same file waits for the first and a cancelled first releases the lock`() = runBlocking {
        val firstStarted = java.util.concurrent.CountDownLatch(1)
        var secondOpened = false
        val first = Script(Reply(200, whole, beforeRead = { _ ->
            firstStarted.countDown()
            Thread.sleep(400)
        }))
        val second = { u: String, h: Map<String, String> ->
            secondOpened = true
            Script(Reply(200, whole)).open(u, h)
        }
        val a = launch(Dispatchers.IO) { ModelFileTransfer.install(request(), first.open) }
        firstStarted.await()
        val b = launch(Dispatchers.IO) { ModelFileTransfer.install(request(), second) }
        delay(100)
        assertFalse(secondOpened, "second install must wait for the lock")
        a.cancel()
        withTimeout(10_000) { joinAll(a, b) }
        assertTrue(secondOpened)
        assertTrue(out().readBytes().contentEquals(whole))
    }

    @Test
    fun `the catalogue entry wins over an old queued job's address and checksum`() {
        val source = jobSource(
            catalogue = KernelModel.GEMMA_4_E4B,
            inputUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
            inputSha256 = null,
            inputTotalBytes = 3_654_467_584L,
        )!!
        assertEquals(KernelModel.GEMMA_4_E4B.downloadUrl, source.url)
        assertEquals(KernelModel.GEMMA_4_E4B.sha256, source.sha256)
        assertEquals(KernelModel.GEMMA_4_E4B.approxSizeBytes, source.totalBytes)
    }

    @Test
    fun `job data is used only when the file is not in the catalogue`() {
        val source = jobSource(catalogue = null, inputUrl = "https://example.com/a", inputSha256 = "ab", inputTotalBytes = 5L)!!
        assertEquals("https://example.com/a", source.url)
        assertEquals("ab", source.sha256)
        assertNull(jobSource(catalogue = null, inputUrl = null, inputSha256 = null, inputTotalBytes = 0L))
    }

    @Test
    fun `a nested file name in a folder that does not exist installs`() {
        val nestedOut = File(dir, "asr4all/m/config.json")
        val nestedTmp = File(dir, "asr4all/m/config.json.tmp")
        val req = TransferRequest(url, nestedTmp, nestedOut, whole.size.toLong(), wholeSha, "asr4all M config")
        install(Script(Reply(200, whole)), req)
        assertTrue(nestedOut.readBytes().contentEquals(whole))
    }

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `cancelling during a blocked read frees the lock so the next install finishes`() = runBlocking {
        val firstStarted = java.util.concurrent.CountDownLatch(1)
        val first = Script(Reply(200, whole, beforeRead = { firstStarted.countDown() }, blockUntilClosed = true))
        var secondDone = false
        val second = Script(Reply(200, whole))
        var cancelledNotFailed = false
        val a = launch(Dispatchers.IO) {
            try {
                ModelFileTransfer.install(request(), first.open)
            } catch (cancelled: CancellationException) {
                // the disconnect ends the blocked read, and the cancel is reported as a cancellation, not a failure
                cancelledNotFailed = true
                throw cancelled
            }
        }
        firstStarted.await()
        a.cancel()
        withTimeout(10_000) { a.join() }
        val b = launch(Dispatchers.IO) {
            ModelFileTransfer.install(request(), second.open)
            secondDone = true
        }
        withTimeout(10_000) { b.join() }
        assertTrue(cancelledNotFailed)
        assertTrue(secondDone)
        assertTrue(out().readBytes().contentEquals(whole))
    }

    @Test
    fun `a read timeout is a retryable failure that keeps the partial and its address record`() {
        val script = Script(Reply(200, whole, beforeRead = { n -> if (n == 2) throw SocketTimeoutException("read timed out") }))
        val error = assertThrows(IOException::class.java) { install(script) }
        assertEquals("The connection stalled. Try the download again.", error.message)
        assertTrue(tmp().exists())
        assertEquals(url, PartialDownload.sourceFile(tmp()).readText())
        assertFalse(out().exists())
    }
}
