package com.github.andreyasadchy.xtra.ui.chat.translation

/**
 * On-device chat translation. Builds without a translation library have no instance:
 * see [com.github.andreyasadchy.xtra.util.BuildFeatures.chatTranslation].
 * Callbacks run on the main thread.
 */
internal interface ChatTranslation {
    /** Every language tag that can be a source or the target. */
    fun languages(): List<String>
    fun newTranslator(): ChatTranslator
    fun downloadedModels(onResult: (List<String>) -> Unit)
    fun deleteModel(language: String)
    fun downloadModel(language: String)
}

/** One screen's translators. [close] releases them. */
internal interface ChatTranslator {
    /** Reports a language tag, or "und" when the language is unknown. */
    fun identifyLanguage(text: String, onSuccess: (String) -> Unit, onFailure: () -> Unit)
    /** The source language for a detected [tag], or null when it cannot be translated from. */
    fun sourceLanguage(tag: String): String?
    fun translate(text: String, sourceLanguage: String, targetLanguage: String, onSuccess: (String) -> Unit, onFailure: () -> Unit)
    fun downloadModel(sourceLanguage: String, targetLanguage: String, onSuccess: () -> Unit)
    fun close()
}
