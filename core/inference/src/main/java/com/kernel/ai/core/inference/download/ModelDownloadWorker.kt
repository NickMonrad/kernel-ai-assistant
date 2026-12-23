package com.kernel.ai.core.inference.download

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.kernel.ai.core.inference.terms.TERMS_NOT_ACCEPTED_MESSAGE
import com.kernel.ai.core.inference.terms.TermsAcceptancePreferences
import com.kernel.ai.core.inference.terms.termsAllowDownload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.security.MessageDigest

private const val TAG = "ModelDownloadWorker"
private const val NOTIFICATION_CHANNEL_ID = "kernel_model_download"
private const val TMP_SUFFIX = ".tmp"

// WorkManager Data keys (used by ModelDownloadManager as well)
const val KEY_DOWNLOAD_URL = "download_url"
const val KEY_FILE_NAME = "file_name"
const val KEY_MODEL_DISPLAY_NAME = "model_display_name"
const val KEY_TOTAL_BYTES = "total_bytes"
const val KEY_PROGRESS_BYTES = "progress_bytes"
const val KEY_DOWNLOAD_RATE = "download_rate_bps"
const val KEY_REMAINING_MS = "remaining_ms"
const val KEY_ERROR_MESSAGE = "error_message"
const val KEY_ERROR = "error"
const val KEY_ERROR_CODE = "error_code"
/** Optional pinned SHA-256 (lowercase or uppercase hex) of the finished file; a mismatch fails the download. */
const val KEY_SHA256 = "sha256"

/**
 * WorkManager [CoroutineWorker] that downloads one model or tokenizer asset.
 *
 * Features:
 * - Foreground service with a progress notification (required for long-running downloads)
 * - HTTP Range requests to resume interrupted downloads from a `.tmp` file
 * - Progress reporting every 200ms via [setProgress] for UI consumption
 *
 * Input data keys: [KEY_DOWNLOAD_URL], [KEY_FILE_NAME], [KEY_MODEL_DISPLAY_NAME], [KEY_TOTAL_BYTES]
 * Output on failure: [KEY_ERROR_MESSAGE]
 * Progress keys: [KEY_PROGRESS_BYTES], [KEY_DOWNLOAD_RATE], [KEY_REMAINING_MS]
 */
class ModelDownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val notificationId = params.id.hashCode()

    init {
        ensureNotificationChannel()
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val downloadUrl = inputData.getString(KEY_DOWNLOAD_URL)
            ?: return@withContext Result.failure(errorData("Missing download URL"))
        val fileName = inputData.getString(KEY_FILE_NAME)
            ?: return@withContext Result.failure(errorData("Missing file name"))
        // asr4all weights are refused until the Terms are accepted (#1998). Checked here as well as when a download
        // is queued, so a job queued before the acceptance cannot fetch the model.
        val termsRecord = TermsAcceptancePreferences(applicationContext).record.first()
        val termsModel = KernelModel.entries.firstOrNull { it.fileName == fileName }
        if (termsModel != null && !termsAllowDownload(termsModel, termsRecord)) {
            Log.w(TAG, "Terms not accepted: refusing ${termsModel.displayName}")
            return@withContext Result.failure(errorData(TERMS_NOT_ACCEPTED_MESSAGE))
        }
        val displayName = inputData.getString(KEY_MODEL_DISPLAY_NAME) ?: fileName
        val totalBytes = inputData.getLong(KEY_TOTAL_BYTES, 0L)

        val modelsDir = (applicationContext.getExternalFilesDir("models")
            ?: File(applicationContext.filesDir, "models")).also { it.mkdirs() }
        val outputFile = File(modelsDir, fileName)
        outputFile.parentFile?.mkdirs()
        val tmpFile = File(modelsDir, "$fileName$TMP_SUFFIX")

        // Show initial foreground notification (best-effort — may fail if app is backgrounded
        // before notification permission is granted; download continues regardless)
        trySetForeground(buildForegroundInfo(displayName, 0))

        try {
            downloadFile(
                url = downloadUrl,
                tmpFile = tmpFile,
                outputFile = outputFile,
                totalBytes = totalBytes,
                displayName = displayName,
                expectedSha256 = inputData.getString(KEY_SHA256),
            )
            Log.i(TAG, "Download complete: ${outputFile.absolutePath}")
            Result.success()
        } catch (e: LicenceRequiredException) {
            Log.w(TAG, "Licence required (HTTP ${e.responseCode}) for $downloadUrl")
            Result.failure(workDataOf(KEY_ERROR to "LICENCE_REQUIRED", KEY_ERROR_CODE to e.responseCode))
        } catch (e: IOException) {
            Log.e(TAG, "Download failed: ${e.message}", e)
            Result.failure(errorData(e.message ?: "Unknown I/O error"))
        }
    }

    private suspend fun downloadFile(
        url: String,
        tmpFile: File,
        outputFile: File,
        totalBytes: Long,
        displayName: String,
        expectedSha256: String? = null,
    ) {
        // Resume only a partial started from this same address. A partial from another address (e.g. the old
        // resolve/main file) is discarded, so its bytes are never joined to this file (see PartialDownload).
        val resumeFrom = PartialDownload.begin(tmpFile, url)
        val headers = buildMap {
            if (resumeFrom > 0) {
                Log.i(TAG, "Resuming from byte $resumeFrom for $displayName")
                put("Range", "bytes=$resumeFrom-")
                // Disable compression so Range requests work correctly
                put("Accept-Encoding", "identity")
            }
        }
        // HTTPS only, including every redirect hop (#1678).
        val connection = openHttpsDownload(url, headers)

        val responseCode = connection.responseCode
        if (responseCode == 401 || responseCode == 403) {
            throw LicenceRequiredException(responseCode)
        }
        if (responseCode != HttpURLConnection.HTTP_OK && responseCode != HttpURLConnection.HTTP_PARTIAL) {
            throw IOException("HTTP $responseCode for $url")
        }

        val resumed = responseCode == HttpURLConnection.HTTP_PARTIAL
        val startedAt = if (resumed) resumeFrom else 0L
        var downloadedBytes = startedAt

        // The pinned digest is built while the bytes are written, so a big file is not read a second time.
        // A resumed prefix is hashed first. A full (200) response rewrites the file, so the digest starts empty.
        val digest = expectedSha256?.let { MessageDigest.getInstance("SHA-256") }
        if (digest != null && resumed) digest.feedFile(tmpFile, resumeFrom)

        // Sliding window for rate calculation (last 5 intervals of ~200ms each)
        val sizeWindow = ArrayDeque<Long>(5)
        val latencyWindow = ArrayDeque<Long>(5)

        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var lastProgressTs = 0L
        var deltaBytes = 0L

        connection.inputStream.use { input ->
            FileOutputStream(tmpFile, /* append */ resumed).use { output ->
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    output.write(buffer, 0, bytesRead)
                    digest?.update(buffer, 0, bytesRead)
                    downloadedBytes += bytesRead
                    deltaBytes += bytesRead

                    val now = System.currentTimeMillis()
                    if (lastProgressTs == 0L || now - lastProgressTs >= 200) {
                        // Update sliding window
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

                        val remainingMs = if (bps > 0 && totalBytes > 0) {
                            (totalBytes - downloadedBytes) * 1000L / bps
                        } else 0L

                        val progressFraction = if (totalBytes > 0) downloadedBytes.toFloat() / totalBytes else 0f
                        val progressPct = (progressFraction * 100).toInt()

                        setProgress(
                            Data.Builder()
                                .putLong(KEY_PROGRESS_BYTES, downloadedBytes)
                                .putLong(KEY_DOWNLOAD_RATE, bps)
                                .putLong(KEY_REMAINING_MS, remainingMs)
                                .build()
                        )
                        trySetForeground(buildForegroundInfo(displayName, progressPct))
                        lastProgressTs = now
                    }
                }
            }
        }


        // Verify the pinned digest before the file becomes visible under its final name. A wrong file is deleted
        // so the next attempt starts clean; the user is told and can download again.
        if (digest != null && expectedSha256 != null) {
            val actual = digest.digest().toHex()
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                PartialDownload.discard(tmpFile)
                throw IOException(
                    "The ${outputFile.name} download did not match the expected file, so it was deleted. Try the download again.",
                )
            }
        }

        // Rename tmp → final file atomically
        PartialDownload.finish(tmpFile)
        if (outputFile.exists()) outputFile.delete()
        if (!tmpFile.renameTo(outputFile)) {
            throw IOException("Failed to rename temp file to ${outputFile.name}")
        }
    }

    private suspend fun trySetForeground(info: ForegroundInfo) {
        try {
            setForeground(info)
        } catch (e: Exception) {
            Log.w(TAG, "Could not promote to foreground service (notification permission may be missing): ${e.message}")
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = buildForegroundInfo("Model", 0)

    @SuppressLint("SpecifyForegroundServiceType")
    private fun buildForegroundInfo(displayName: String, progressPct: Int): ForegroundInfo {
        val title = "Downloading $displayName"
        val text = if (progressPct > 0) "$progressPct% complete" else "Starting download…"

        // Deep-link back to app when tapping the notification
        val launchIntent = applicationContext.packageManager
            .getLaunchIntentForPackage(applicationContext.packageName)
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val notification = NotificationCompat
            .Builder(applicationContext, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setProgress(100, progressPct, progressPct == 0)
            .setContentIntent(pendingIntent)
            .build()

        return ForegroundInfo(
            notificationId,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    private fun ensureNotificationChannel() {
        if (notificationManager.getNotificationChannel(NOTIFICATION_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            "Model Downloads",
            NotificationManager.IMPORTANCE_LOW,
        ).apply { description = "Progress notifications for on-device model downloads" }
        notificationManager.createNotificationChannel(channel)
    }

    private fun errorData(message: String): Data =
        Data.Builder().putString(KEY_ERROR_MESSAGE, message).build()
}


/** Thrown when the server returns 401 or 403 — model licence must be accepted first. */
private class LicenceRequiredException(val responseCode: Int) : IOException("HTTP $responseCode — licence required")
