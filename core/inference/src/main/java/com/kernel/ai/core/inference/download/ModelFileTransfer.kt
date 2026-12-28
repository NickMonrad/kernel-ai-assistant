package com.kernel.ai.core.inference.download

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Thrown when the server returns 401 or 403: the model licence must be accepted first. */
internal class LicenceRequiredException(val responseCode: Int) : IOException("HTTP $responseCode — licence required")

/** One download: where it comes from, where the partial and the final file live, and what it must hash to. */
internal class TransferRequest(
    val url: String,
    val tmpFile: File,
    val outputFile: File,
    val totalBytes: Long,
    val expectedSha256: String?,
    val displayName: String,
)

/** Progress for the UI. [downloadedBytes] includes any resumed prefix. */
internal class TransferProgress(val downloadedBytes: Long, val bytesPerSecond: Long, val remainingMs: Long)

private const val RANGE_NOT_SATISFIABLE = 416
private const val STALLED_MESSAGE = "The connection stalled. Try the download again."

/**
 * Downloads one model file into place. The worker calls this; tests call it with a fake connection.
 *
 * Order of work: take the per-file lock, tie the partial to its address, transfer, check the length,
 * check the SHA-256, rename into place, then drop the address record.
 */
internal object ModelFileTransfer {

    /**
     * One lock per final file path, process-wide. Two jobs for the same file (for example a REPLACE while the old job
     * still writes) must not write the same partial at once.
     */
    private val locks = ConcurrentHashMap<String, Mutex>()

    /**
     * Installs the file for [request]. The wait for the lock is cancellable, and the lock is released when the
     * caller is cancelled, because [Mutex.withLock] releases on any exit.
     */
    suspend fun install(
        request: TransferRequest,
        open: (String, Map<String, String>) -> HttpURLConnection = { url, headers -> openHttpsDownload(url, headers) },
        onProgress: suspend (TransferProgress) -> Unit = {},
    ) {
        // Nested files (asr4all/m/..., asr4all/l/...) need their folder; the folder is made here, not by the worker.
        request.tmpFile.parentFile?.mkdirs()
        request.outputFile.parentFile?.mkdirs()
        val mutex = locks.getOrPut(request.outputFile.absolutePath) { Mutex() }
        try {
            mutex.withLock {
                transfer(request, open, onProgress, allowRestart = true)
            }
        } catch (timeout: SocketTimeoutException) {
            // Keeps the partial and its address record: the next attempt resumes from it.
            throw IOException(STALLED_MESSAGE, timeout)
        }
    }

    private suspend fun transfer(
        request: TransferRequest,
        open: (String, Map<String, String>) -> HttpURLConnection,
        onProgress: suspend (TransferProgress) -> Unit,
        allowRestart: Boolean,
    ) {
        val tmp = request.tmpFile
        val job = currentCoroutineContext()[Job]
        val resumeFrom = PartialDownload.begin(tmp, request.url)
        if (resumeFrom > 0) onProgress(TransferProgress(resumeFrom, 0L, 0L))

        val headers = buildMap {
            if (resumeFrom > 0) {
                put("Range", "bytes=$resumeFrom-")
                // Disable compression so Range requests work correctly
                put("Accept-Encoding", "identity")
            }
        }
        val connection = open(request.url, headers)
        val code = connection.responseCode
        if (code == 401 || code == 403) throw LicenceRequiredException(code)

        if (code == RANGE_NOT_SATISFIABLE && resumeFrom > 0) {
            // The server has no bytes past our partial. The partial is complete, or it is bad.
            connection.disconnect()
            val expected = request.expectedSha256
            if (expected != null && digestOf(tmp, tmp.length(), job).equals(expected, ignoreCase = true)) {
                installFile(request)
                return
            }
            PartialDownload.discard(tmp)
            if (!allowRestart) throw IOException("The ${request.displayName} download could not be resumed. Try the download again.")
            transfer(request, open, onProgress, allowRestart = false)
            return
        }

        if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
            throw IOException("HTTP $code for ${request.url}")
        }

        // A 206 continues the partial. A 200 means the server sent the whole file, so the partial is rewritten.
        val resumed = code == HttpURLConnection.HTTP_PARTIAL
        var downloaded = if (resumed) resumeFrom else 0L

        // The digest is built while the bytes are written, so the file is not read a second time.
        // A resumed prefix is hashed first.
        val digest = request.expectedSha256?.let { MessageDigest.getInstance("SHA-256") }
        if (digest != null && resumed) digest.feedFile(tmp, resumeFrom) { job?.ensureActive() }

        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        val sizeWindow = ArrayDeque<Long>(5)
        val latencyWindow = ArrayDeque<Long>(5)
        var lastProgressTs = 0L
        var deltaBytes = 0L

        // Cancelling the job closes the connection, so a read blocked on the socket ends and the lock is freed.
        coroutineScope {
            val watcher = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    connection.disconnect()
                }
            }
            try {
                try {
                    connection.inputStream.use { input ->
                        FileOutputStream(tmp, /* append */ resumed).use { output ->
                            var bytesRead: Int
                            while (input.read(buffer).also { bytesRead = it } != -1) {
                                currentCoroutineContext().ensureActive()
                                output.write(buffer, 0, bytesRead)
                                digest?.update(buffer, 0, bytesRead)
                                downloaded += bytesRead
                                deltaBytes += bytesRead

                                val now = System.currentTimeMillis()
                                if (lastProgressTs == 0L || now - lastProgressTs >= 200) {
                                    var bps = 0L
                                    if (lastProgressTs != 0L) {
                                        if (sizeWindow.size == 5) sizeWindow.removeFirst()
                                        if (latencyWindow.size == 5) latencyWindow.removeFirst()
                                        sizeWindow.addLast(deltaBytes)
                                        latencyWindow.addLast(now - lastProgressTs)
                                        deltaBytes = 0L
                                        val totalMs = latencyWindow.sum()
                                        if (totalMs > 0) bps = sizeWindow.sum() * 1000L / totalMs
                                    }
                                    val remainingMs = if (bps > 0 && request.totalBytes > 0) {
                                        (request.totalBytes - downloaded) * 1000L / bps
                                    } else 0L
                                    onProgress(TransferProgress(downloaded, bps, remainingMs))
                                    lastProgressTs = now
                                }
                            }
                        }
                    }
                } catch (e: IOException) {
                    // A cancel closes the socket, and the read then fails. That is a cancellation, not a download failure.
                    currentCoroutineContext().ensureActive()
                    throw e
                }
            } finally {
                watcher.cancel()
            }
        }

        // The bytes written must be the bytes on disk. A file changed under us (another writer) fails here.
        val onDisk = tmp.length()
        if (onDisk != downloaded) {
            PartialDownload.discard(tmp)
            throw IOException(
                "The ${request.displayName} download was incomplete ($onDisk of $downloaded bytes on disk). Try the download again.",
            )
        }

        val expected = request.expectedSha256
        if (digest != null && expected != null) {
            val actual = digest.digest().toHex()
            if (!actual.equals(expected, ignoreCase = true)) {
                PartialDownload.discard(tmp)
                throw IOException(
                    "The ${request.displayName} download did not match the expected file, so it was deleted. Try the download again.",
                )
            }
        }

        installFile(request)
    }

    /**
     * Renames the partial into place first. The address record is dropped only after the rename succeeds.
     * The rename replaces an older file in one step. Don't delete that file first: if the rename then failed, the
     * user would have no model (#3100).
     */
    private fun installFile(request: TransferRequest) {
        if (!request.tmpFile.renameTo(request.outputFile)) {
            throw IOException("Failed to rename temp file to ${request.outputFile.name}")
        }
        PartialDownload.finish(request.tmpFile)
    }

    private fun digestOf(file: File, bytes: Long, job: Job?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.feedFile(file, bytes) { job?.ensureActive() }
        return digest.digest().toHex()
    }
}

/**
 * Where a queued job fetches from. The catalogue entry wins, so a job queued before an update does not keep an old
 * address or lose its checksum. The job's own data is used only when the file is not in the catalogue.
 */
internal data class JobSource(val url: String, val sha256: String?, val totalBytes: Long)

internal fun jobSource(
    catalogue: KernelModel?,
    inputUrl: String?,
    inputSha256: String?,
    inputTotalBytes: Long,
): JobSource? {
    if (catalogue != null && catalogue.downloadUrl.isNotBlank()) {
        return JobSource(catalogue.downloadUrl, catalogue.sha256, catalogue.approxSizeBytes)
    }
    val url = inputUrl ?: return null
    return JobSource(url, inputSha256, inputTotalBytes)
}
