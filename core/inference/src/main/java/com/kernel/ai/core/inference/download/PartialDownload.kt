package com.kernel.ai.core.inference.download

import java.io.File
import java.security.MessageDigest

/**
 * Keeps a `.tmp` partial download tied to the address it was started from.
 *
 * Resuming joins new bytes onto the partial file. Without this, a partial from an old address (for example the
 * `resolve/main` file a user started before the pin) would be joined to the new revision's bytes. Each partial
 * therefore has a `.source` record holding its URL. A partial resumes only when the record matches the URL being
 * fetched. Otherwise it is discarded and the download starts again.
 */
object PartialDownload {
    private const val SOURCE_SUFFIX = ".source"

    fun sourceFile(tmp: File): File = File(tmp.path + SOURCE_SUFFIX)

    /**
     * Records [url] as the address of [tmp] and returns the byte offset to resume from.
     * Returns 0 when the partial came from another address, or has no record, and removes it.
     */
    fun begin(tmp: File, url: String): Long {
        val source = sourceFile(tmp)
        val sameAddress = tmp.isFile && source.isFile && runCatching { source.readText() }.getOrNull() == url
        if (sameAddress) return tmp.length()
        // A new address: drop the partial and record the address it now belongs to.
        tmp.delete()
        source.writeText(url)
        return 0L
    }

    /** Removes the address record once the partial has become the final file. */
    fun finish(tmp: File) {
        sourceFile(tmp).delete()
    }

    /** Removes a partial that must not be resumed (checksum mismatch) together with its record. */
    fun discard(tmp: File) {
        tmp.delete()
        sourceFile(tmp).delete()
    }
}

/** Feeds the first [bytes] bytes of [file] into this digest. Used to hash a resumed prefix without a second pass. */
internal fun MessageDigest.feedFile(file: File, bytes: Long, checkCancelled: () -> Unit = {}) {
    file.inputStream().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var remaining = bytes
        while (remaining > 0) {
            checkCancelled()
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read == -1) break
            update(buffer, 0, read)
            remaining -= read
        }
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
