package com.pdownloader.browser

import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class TranslationModelsTest {
    @Test fun downloadAndTranslate() {
        // Explicit opt-in: this integration check downloads three language models.
        assumeTrue(InstrumentationRegistry.getArguments().getString("downloadModels") == "true")
        val manager = RemoteModelManager.getInstance()
        val downloads = listOf("zh", "ja", "ko").map { code ->
            manager.download(TranslateRemoteModel.Builder(code).build(), DownloadConditions.Builder().build())
        }
        Tasks.await(Tasks.whenAll(downloads), 240, TimeUnit.SECONDS)
        for ((code, text) in mapOf("en" to "Welcome to our school.", "ja" to "学校へようこそ。", "ko" to "우리 학교에 오신 것을 환영합니다.")) {
            val options = TranslatorOptions.Builder().setSourceLanguage(code).setTargetLanguage("zh").build()
            Translation.getClient(options).use {
                val result = Tasks.await(it.translate(text), 30, TimeUnit.SECONDS)
                assertTrue(result, result.contains("学"))
            }
        }
    }
}
