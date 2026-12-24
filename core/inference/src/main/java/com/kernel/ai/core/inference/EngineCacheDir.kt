package com.kernel.ai.core.inference

import java.io.File

private const val ENGINE_CACHE_FOLDER = "litertlm"

/** LiteRT-LM's own value for "write and read no cache files". */
private const val NO_CACHE = ":nocache"

/**
 * The cache folder for an engine that is about to load [modelFile]. Each version of a model file (modified time and
 * size) has its own folder.
 *
 * LiteRT-LM puts the file's modified time and size in its cache names, but it reads them once per path and keeps them
 * until the process ends. After an update swaps the file under a running app, the new weights would get the old file's
 * GPU and CPU caches. A separate folder keeps them apart (#3100).
 *
 * Caches that an earlier app version wrote straight into [appCacheDir] stay in use while they belong to the present
 * file, so an app update costs no slow load.
 *
 * Also removes the caches of older versions of this model. Call it only behind the engine's initialization lock, with
 * the previous engine closed.
 */
internal fun engineCacheDir(appCacheDir: File, modelFile: File): String {
    val modified = modelFile.lastModified()
    val size = modelFile.length()
    val versions = File(File(appCacheDir, ENGINE_CACHE_FOLDER), modelFile.name)
    val current = File(versions, "${modified}_$size")

    // LiteRT-LM names its files <model>_<modified time in seconds>_<size><suffix>.
    val direct = appCacheDir.listFiles { file -> file.name.startsWith("${modelFile.name}_") }.orEmpty()
    val (present, old) = direct.partition { it.name.startsWith("${modelFile.name}_${modified / 1000}_$size") }
    old.forEach { it.deleteRecursively() }
    versions.listFiles().orEmpty().filter { it != current }.forEach { it.deleteRecursively() }
    if (present.isNotEmpty()) return appCacheDir.absolutePath

    // Without a folder of its own, a slow load without caches is better than another version's caches.
    return if (current.isDirectory || current.mkdirs()) current.absolutePath else NO_CACHE
}
