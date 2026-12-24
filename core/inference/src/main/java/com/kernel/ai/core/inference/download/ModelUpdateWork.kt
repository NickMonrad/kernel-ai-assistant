package com.kernel.ai.core.inference.download

import java.io.File

private const val REPLACES_TAG_PREFIX = "replaces_file:"

/**
 * Tag for an update job. It names the file on disk that the user asked to replace, by size and modified time.
 * WorkManager stores tags with the job, so the tag is still there after the app is closed and opened (#3100).
 */
internal fun replacesFileTag(file: File): String = "$REPLACES_TAG_PREFIX${file.length()}:${file.lastModified()}"

/**
 * True while a job with these [tags] still has to replace [file]: the file it was started for is still in place.
 * False for a job without the tag, and false once the file has changed (the new model was swapped in, or somebody
 * copied one there by hand). A job that is false here while [file] exists is a leftover.
 */
internal fun isPendingUpdate(tags: Set<String>, file: File): Boolean =
    file.exists() && file.length() > 0 && replacesFileTag(file) in tags
