package com.github.andreyasadchy.xtra.ui.chat.translation

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentifier
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions

/** The build's translation backend; builds without ML Kit provide null here. */
internal val chatTranslationBackend: ChatTranslation? get() = MlKitChatTranslation

/** Google ML Kit: language ID plus downloadable on-device translation models. */
internal object MlKitChatTranslation : ChatTranslation {
    override fun languages(): List<String> = TranslateLanguage.getAllLanguages()

    override fun newTranslator(): ChatTranslator = MlKitChatTranslator()

    override fun downloadedModels(onResult: (List<String>) -> Unit) {
        RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java)
            .addOnSuccessListener { models -> onResult(models.map { it.language }) }
    }

    override fun deleteModel(language: String) {
        RemoteModelManager.getInstance().deleteDownloadedModel(TranslateRemoteModel.Builder(language).build())
    }

    override fun downloadModel(language: String) {
        RemoteModelManager.getInstance().download(
            TranslateRemoteModel.Builder(language).build(),
            DownloadConditions.Builder().build()
        )
    }
}

private class MlKitChatTranslator : ChatTranslator {
    private var languageIdentifier: LanguageIdentifier? = null
    // Keyed by source language only, as before: the target is fixed when a client is created.
    private val translators = mutableMapOf<String, Translator>()

    override fun identifyLanguage(text: String, onSuccess: (String) -> Unit, onFailure: () -> Unit) {
        val identifier = languageIdentifier ?: LanguageIdentification.getClient().also { languageIdentifier = it }
        identifier.identifyLanguage(text)
            .addOnSuccessListener { onSuccess(it) }
            .addOnFailureListener { onFailure() }
    }

    override fun sourceLanguage(tag: String): String? = TranslateLanguage.fromLanguageTag(tag)

    override fun translate(text: String, sourceLanguage: String, targetLanguage: String, onSuccess: (String) -> Unit, onFailure: () -> Unit) {
        client(sourceLanguage, targetLanguage).translate(text)
            .addOnSuccessListener { onSuccess(it) }
            .addOnFailureListener { onFailure() }
    }

    override fun downloadModel(sourceLanguage: String, targetLanguage: String, onSuccess: () -> Unit) {
        client(sourceLanguage, targetLanguage).downloadModelIfNeeded()
            .addOnSuccessListener { onSuccess() }
    }

    private fun client(sourceLanguage: String, targetLanguage: String): Translator =
        translators[sourceLanguage] ?: Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(sourceLanguage)
                .setTargetLanguage(targetLanguage)
                .build()
        ).also {
            if (translators.size >= 3) {
                val entry = translators.entries.first()
                translators.remove(entry.key)
                entry.value.close()
            }
            translators[sourceLanguage] = it
        }

    override fun close() {
        languageIdentifier?.close()
        translators.forEach { it.value.close() }
    }
}
