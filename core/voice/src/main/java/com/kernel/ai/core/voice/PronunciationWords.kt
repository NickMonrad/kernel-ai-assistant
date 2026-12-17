package com.kernel.ai.core.voice

import android.content.Context

/**
 * Read-only view of the pronunciation lexicon for text routing (#2575). It exposes only the lexicon's spelling of a
 * word, never the respellings or the engine tables.
 */
object PronunciationWords {

    /** Loads the bundled lexicon once. Safe to call repeatedly; a missing file leaves the lookup empty. */
    fun ensureLoaded(context: Context) {
        PronunciationLexicon.ensureLoaded(context)
        EnglishVocabulary.ensureLoaded(context)
    }

    /** The lexicon's spelling of [term] (case, macrons and spacing ignored), or null when no entry names it. */
    fun spokenWordFor(term: String): String? = PronunciationLexicon.spokenWordFor(term)

    /** Every spelling in the loaded lexicon, for sound-alike matching of recogniser mangles (#2587). */
    fun words(): List<String> = PronunciationLexicon.installed().map { it.word }

    /** True when [word] is a common English word in the bundled vocabulary (#2602). False until [ensureLoaded] runs. */
    fun isEnglishWord(word: String): Boolean = EnglishVocabulary.contains(word)
}
