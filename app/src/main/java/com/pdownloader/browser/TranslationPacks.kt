package com.pdownloader.browser

import androidx.annotation.MainThread
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKitException
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions

internal object TranslationPacks {
    val sources = mapOf("en" to "英语", "ja" to "日语", "ko" to "韩语")
    // ML Kit translates via English. All three pairs share the Chinese model.
    fun required(source: String) = if (source == "en") listOf("zh") else listOf("zh", source)
    val all = sources.keys.flatMap(::required).toSet()

    private val loader = TranslationModelLoader { code, verify ->
        val manager = RemoteModelManager.getInstance()
        val model = TranslateRemoteModel.Builder(code).build()
        fun download() = manager.download(model, DownloadConditions.Builder().build())
        manager.isModelDownloaded(model).onSuccessTask { installed ->
            when {
                !installed -> download()
                !verify -> Tasks.forResult<Void>(null)
                else -> verifyModel(code).onSuccessTask { valid ->
                    if (valid) Tasks.forResult<Void>(null)
                    else manager.deleteDownloadedModel(model).onSuccessTask { download() }
                }
            }
        }
    }

    // A partial install may be reported as downloaded. Only after an engine failure,
    // probe each English pair separately so a bad source never evicts a working target.
    private fun verifyModel(code: String): Task<Boolean> {
        val (from, to, sample) = when (code) {
            "zh" -> Triple("en", "zh", "Hello")
            "ja" -> Triple("ja", "en", "こんにちは")
            "ko" -> Triple("ko", "en", "안녕하세요")
            else -> error("Unsupported translation model")
        }
        val client = Translation.getClient(TranslatorOptions.Builder()
            .setSourceLanguage(from).setTargetLanguage(to).build())
        return client.translate(sample).continueWith { check ->
            client.close()
            val error = check.exception
            when {
                check.isSuccessful -> true
                error is MlKitException && error.errorCode in listOf(MlKitException.INTERNAL, MlKitException.NOT_FOUND) -> false
                else -> throw error ?: IllegalStateException("Model check cancelled")
            }
        }
    }

    @MainThread fun prepareAll() = loader.prepare(all)
    @MainThread fun prepare(source: String, verify: Boolean) = loader.prepare(required(source), verify)
}

/** The startup check and open tabs share work per model, including the local check. */
internal class TranslationModelLoader(private val ensure: (String, Boolean) -> Task<Void>) {
    private val pending = mutableMapOf<String, Task<Void>>()

    @MainThread
    fun prepare(codes: Collection<String>, verify: Boolean = false): Task<Void> = Tasks.whenAll(codes.map { code ->
        pending.getOrPut(code) {
            val task = try {
                ensure(code, verify)
            } catch (error: Exception) {
                Tasks.forException<Void>(error)
            }
            task.addOnCompleteListener { pending.remove(code) }
        }
    })
}
