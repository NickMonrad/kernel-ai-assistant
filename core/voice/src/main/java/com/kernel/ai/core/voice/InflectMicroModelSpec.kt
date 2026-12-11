package com.kernel.ai.core.voice

import android.content.Context
import android.os.Build
import java.io.File

/** Inflect Micro model pair managed from Voice settings on eligible devices. */
object InflectMicroModelSpec {
    data class RequiredModel(
        val fileName: String,
        val displayName: String,
    )

    val requiredModels: List<RequiredModel> = listOf(
        RequiredModel("duration.onnx", "Inflect Micro duration graph"),
        RequiredModel("decode.onnx", "Inflect Micro decode graph"),
    )

    /**
     * The pinned Inflect JNI extension is present only in the arm64-v8a AAR payload. Any arm64 phone is offered
     * Inflect; the speed and memory check (#2494) decides whether it is selected, not the RAM tier.
     */
    fun isReleaseEligible(
        supportedAbis: Array<String> = Build.SUPPORTED_ABIS ?: emptyArray(),
    ): Boolean = supportedAbis.any { it == "arm64-v8a" }

    /** Version label of the graph pair; a change to the required files changes it, so an old pass no longer matches (#2494). */
    val packVersion: String get() = requiredModels.joinToString("+") { it.fileName }

    fun modelDirectory(context: Context): File {
        val modelsDirectory = context.getExternalFilesDir("models")
            ?: File(context.filesDir, "models")
        modelsDirectory.mkdirs()
        return modelsDirectory
    }

    fun isDownloaded(context: Context): Boolean =
        requiredModels.all { model ->
            modelFile(context, model).let { it.isFile && it.length() > 0L }
        }

    fun modelFile(context: Context, model: RequiredModel): File =
        File(modelDirectory(context), model.fileName)
}
