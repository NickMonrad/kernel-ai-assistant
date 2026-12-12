package com.kernel.ai.core.voice

import android.content.Context

/**
 * Whole-word English check for text routing (#2602). The bundled WordPiece vocabulary (app assets `vocab.txt`) lists
 * common English words as whole entries ("tomato", "karate", "necessary"), while most te reo words are absent.
 * Empty until [ensureLoaded] runs, so [contains] is false and callers keep the pre-#2602 behaviour.
 */
internal object EnglishVocabulary {
    private const val ASSET_NAME = "vocab.txt"

    // "kiwi" is an English word of Māori origin that the vocabulary omits; it must not get the te reo pointer.
    private val EXTRA_ENGLISH = setOf("kiwi")

    @Volatile
    private var words: Set<String> = emptySet()

    fun ensureLoaded(context: Context) {
        if (words.isNotEmpty()) return
        words = runCatching {
            context.assets.open(ASSET_NAME).bufferedReader().useLines { lines ->
                lines.map { it.trim() }.filter { w -> w.length >= 2 && w.all { it in 'a'..'z' } }.toHashSet()
            }
        }.getOrDefault(emptySet())
    }

    fun contains(word: String): Boolean {
        val key = word.lowercase()
        return key in EXTRA_ENGLISH || key in words
    }
}
