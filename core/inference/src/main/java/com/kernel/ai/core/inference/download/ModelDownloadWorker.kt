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
import java.io.IOException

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
        val inputUrl = inputData.getString(KEY_DOWNLOAD_URL)
        val fileName = inputData.getString(KEY_FILE_NAME)
            ?: return@withContext Result.failure(errorData("Missing file name"))
        // The catalogue entry is the source of truth for the URL, checksum and size. A job queued before an update
        // still uses the current address and checksum (see jobSource).
        val catalogueModel = KernelModel.entries.firstOrNull { it.fileName == fileName }
        // asr4all weights are refused until the Terms are accepted (#1998). Checked here as well as when a download
        // is queued, so a job queued before the acceptance cannot fetch the model.
        val termsRecord = TermsAcceptancePreferences(applicationContext).record.first()
        if (catalogueModel != null && !termsAllowDownload(catalogueModel, termsRecord)) {
            Log.w(TAG, "Terms not accepted: refusing ${catalogueModel.displayName}")
            return@withContext Result.failure(errorData(TERMS_NOT_ACCEPTED_MESSAGE))
        }
        val source = jobSource(
            catalogue = catalogueModel,
            inputUrl = inputUrl,
            inputSha256 = inputData.getString(KEY_SHA256),
            inputTotalBytes = inputData.getLong(KEY_TOTAL_BYTES, 0L),
        ) ?: return@withContext Result.failure(errorData("Missing download URL"))
        val displayName = inputData.getString(KEY_MODEL_DISPLAY_NAME) ?: fileName

        val modelsDir = (applicationContext.getExternalFilesDir("models")
            ?: File(applicationContext.filesDir, "models")).also { it.mkdirs() }
        val outputFile = File(modelsDir, fileName)
        val tmpFile = File(modelsDir, "$fileName$TMP_SUFFIX")

        // Show initial foreground notification (best-effort — may fail if app is backgrounded
        // before notification permission is granted; download continues regardless)
        trySetForeground(buildForegroundInfo(displayName, 0))

        try {
            ModelFileTransfer.install(
                request = TransferRequest(
                    url = source.url,
                    tmpFile = tmpFile,
                    outputFile = outputFile,
                    totalBytes = source.totalBytes,
                    expectedSha256 = source.sha256,
                    displayName = displayName,
                ),
                onProgress = { progress ->
                    val progressPct = if (source.totalBytes > 0) {
                        (progress.downloadedBytes.toFloat() / source.totalBytes * 100).toInt()
                    } else 0
                    setProgress(
                        Data.Builder()
                            .putLong(KEY_PROGRESS_BYTES, progress.downloadedBytes)
                            .putLong(KEY_DOWNLOAD_RATE, progress.bytesPerSecond)
                            .putLong(KEY_REMAINING_MS, progress.remainingMs)
                            .build(),
                    )
                    trySetForeground(buildForegroundInfo(displayName, progressPct))
                },
            )
            Log.i(TAG, "Download complete: ${outputFile.absolutePath}")
            Result.success()
        } catch (e: LicenceRequiredException) {
            Log.w(TAG, "Licence required (HTTP ${e.responseCode}) for ${source.url}")
            Result.failure(workDataOf(KEY_ERROR to "LICENCE_REQUIRED", KEY_ERROR_CODE to e.responseCode))
        } catch (e: IOException) {
            Log.e(TAG, "Download failed: ${e.message}", e)
            Result.failure(errorData(e.message ?: "Unknown I/O error"))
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

