package com.kernel.ai.core.voice

import android.content.Context
import android.util.Log

/**
 * Whole-word English check for text routing (#2602). The bundled WordPiece vocabulary (app assets `vocab.txt`) lists
 * common English words as whole entries ("tomato", "karate", "necessary"), while most te reo words are absent.
 * Empty until [ensureLoaded] runs, so [contains] is false and callers keep the pre-#2602 behaviour.
 */
internal object EnglishVocabulary {
    // A core:voice copy of the BERT vocabulary: the app's own vocab.txt is not in the test APK's assets, and
    // core:voice's assets are merged into both, so the device test and the app read the same file.
    private const val ASSET_NAME = "english_vocab.txt"
    private const val TAG = "KernelAI"

    // "kiwi" is an English word of Māori origin that the vocabulary omits; it must not get the te reo pointer.
    private val EXTRA_ENGLISH = setOf("kiwi")

    @Volatile
    private var words: Set<String> = emptySet()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            try {
                val parsed = context.assets.open(ASSET_NAME).bufferedReader().useLines { lines ->
                    lines.map { it.trim() }.filter { w -> w.length >= 2 && w.all { it in 'a'..'z' } }.toHashSet()
                }
                words = parsed
                Log.i(TAG, "EnglishVocabulary: loaded ${parsed.size} whole words from $ASSET_NAME")
            } catch (e: Exception) {
                Log.w(TAG, "EnglishVocabulary: could not load $ASSET_NAME", e)
            }
            loaded = true
        }
    }

    fun contains(word: String): Boolean {
        val key = word.lowercase()
        return key in EXTRA_ENGLISH || key in words
    }
}
