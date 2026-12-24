package com.pdownloader.browser

import android.app.Activity
import android.app.AlertDialog
import android.view.View
import android.webkit.WebView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentifier
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A translation belongs to one WebView document. Navigation retires its callbacks. */
internal class PageTranslation(
    private val activity: Activity,
    private val web: WebView,
    private val onClose: () -> Unit
) {
    private val source = activity.action("") { chooseLanguage() }.apply {
        background = null
        setPadding(0, 0, activity.dp(6), 0)
        setTextColor(activity.color(R.color.accent))
    }
    private val target = activity.label("→  简体中文", 14f)
    private val note = activity.label("", 12f, true)
    private val action = activity.action("") {}.apply {
        setTextColor(activity.color(R.color.dialog_action))
        background = activity.shape(R.color.dialog_action_surface, 12)
        setPadding(activity.dp(12), 0, activity.dp(12), 0)
    }
    private val badge = ImageView(activity).apply {
        contentDescription = "由 Google Translate 提供"
        setImageResource(R.drawable.translation_attribution)
        adjustViewBounds = true
        visibility = View.GONE
    }
    val bar = with(activity) {
        row().apply {
            setBackgroundColor(color(R.color.surface))
            setPadding(dp(16), dp(6), dp(2), dp(6))
            elevation = dp(3).toFloat()
            val words = column()
            val pair = row()
            pair.addView(source, LinearLayout.LayoutParams(-2, dp(32)))
            pair.addView(target)
            words.addView(pair)
            words.addView(note)
            words.addView(badge, LinearLayout.LayoutParams(-2, dp(16)))
            addView(words, LinearLayout.LayoutParams(0, -2, 1f))
            addView(action)
            addView(BrowserIcon(activity, "close", "关闭翻译并显示原文") { onClose() },
                LinearLayout.LayoutParams(dp(48), dp(48)))
        }
    }

    private var key = ""
    private var language = ""
    private var detector: LanguageIdentifier? = null
    private var translator: Translator? = null
    private var prompt: AlertDialog? = null
    private val cache = mutableMapOf<String, String>()
    private var truncated = false
    var translated = false
        private set

    private fun show(status: String, button: String = "", run: () -> Unit = {}) {
        source.text = TranslationPacks.sources[language]?.plus(" ▾") ?: "自动识别 ▾"
        note.text = status
        note.visibility = if (status.isEmpty()) View.GONE else View.VISIBLE
        action.text = button
        action.visibility = if (button.isEmpty()) View.GONE else View.VISIBLE
        action.setOnClickListener { run() }
    }

    private fun chooseLanguage() {
        val options = TranslationPacks.sources
        prompt = activity.showOptions("网页语言", options.values.toList(), options.keys.indexOf(language)) {
            start(options.keys.elementAt(it))
        }
    }

    fun start(manual: String = "") {
        close()
        val request = "pdt_" + UUID.randomUUID().toString().replace("-", "")
        key = request
        language = manual
        badge.visibility = View.GONE
        show("正在识别网页语言…")
        val script = activity.assets.open("page-translation.js").bufferedReader().use { it.readText() }
        web.evaluateJavascript("$script('$request')") { raw ->
            if (key != request) return@evaluateJavascript
            val data = runCatching { JSONObject(raw) }.getOrNull()
            val sample = data?.optString("sample").orEmpty().take(1200)
            if (sample.isBlank()) {
                Toast.makeText(activity, "未找到可翻译的网页文字", Toast.LENGTH_SHORT).show()
                onClose()
                return@evaluateJavascript
            }
            truncated = data?.optBoolean("truncated") == true
            if (manual.isNotEmpty()) checkModels(request)
            else {
                val hint = data?.optString("lang").orEmpty().substringBefore('-').lowercase()
                val identifier = LanguageIdentification.getClient()
                detector = identifier
                identifier.identifyLanguage(sample).addOnCompleteListener { task ->
                    if (request != key) return@addOnCompleteListener
                    identifier.close()
                    detector = null
                    val detected = if (task.isSuccessful) task.result else "und"
                    val code = if (detected == "und" || sample.length < 12 && hint in TranslationPacks.sources) hint else detected
                    if (code in TranslationPacks.sources) {
                        language = code
                        checkModels(request)
                    } else {
                        show(if (code.startsWith("zh")) "当前网页为中文" else "支持英语、日语和韩语", "选择语言", ::chooseLanguage)
                    }
                }
            }
        }
    }

    private fun checkModels(request: String) {
        show("正在检查语言包…")
        TranslationPacks.installed().addOnCompleteListener { result ->
            if (key != request) return@addOnCompleteListener
            if (!result.isSuccessful) {
                show("无法读取语言包", "重试") { checkModels(request) }
                return@addOnCompleteListener
            }
            val missing = TranslationPacks.required(language) - result.result
            if (missing.isEmpty()) {
                translate(request)
            } else {
                show("首次翻译需下载约 ${30 * missing.size} MB", "下载并翻译") {
                    prompt = activity.confirmPackDownload(missing) {
                        if (request == key) download(request, missing)
                    }
                }
            }
        }
    }

    private fun download(request: String, missing: List<String>) {
        show("正在下载语言包…")
        TranslationPacks.download(missing).addOnCompleteListener { result ->
            if (key != request) return@addOnCompleteListener
            if (result.isSuccessful) translate(request)
            else show("语言包下载失败，请检查网络", "重试") { checkModels(request) }
        }
    }

    private fun translate(request: String) {
        val options = TranslatorOptions.Builder().setSourceLanguage(language).setTargetLanguage("zh").build()
        translator = Translation.getClient(options)
        show("正在翻译…")
        web.evaluateJavascript("window.$request && window.$request.prepare('$language')") { raw ->
            if (key != request) return@evaluateJavascript
            val count = raw?.toIntOrNull() ?: 0
            if (count <= 0) {
                releaseEngine()
                show("没有找到对应语言的文字", "选择语言", ::chooseLanguage)
            } else readBatch(request, 0, count)
        }
    }

    private fun readBatch(request: String, start: Int, count: Int) {
        if (start == count) {
            releaseEngine()
            show(if (truncated) "网页较长，仅翻译了部分内容" else "", "显示原文", onClose)
            return
        }
        val size = minOf(10, count - start)
        web.evaluateJavascript("window.$request && window.$request.read($start,$size)") { raw ->
            if (key != request) return@evaluateJavascript
            val batch = runCatching { JSONArray(raw) }.getOrNull()
            if (batch == null || batch.length() != size || raw.length > 65536) {
                fail()
                return@evaluateJavascript
            }
            val values = JSONArray()
            fun next() {
                if (key != request) return
                if (values.length() == size) {
                    val json = values.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
                    web.evaluateJavascript("window.$request && window.$request.write($start,$json)") written@{ ok ->
                        if (key != request) return@written
                        if (ok != "true") return@written fail()
                        translated = true
                        badge.visibility = View.VISIBLE
                        if (start + size < count) show("", "取消 · ${(start + size) * 100 / count}%", onClose)
                        readBatch(request, start + size, count)
                    }
                    return
                }
                val text = batch.optString(values.length())
                if (text.isBlank() || text.length > 800) return fail()
                val cached = cache[text]
                if (cached != null) {
                    values.put(cached)
                    next()
                    return
                }
                translator!!.translate(text).addOnCompleteListener { result ->
                    if (key != request) return@addOnCompleteListener
                    if (!result.isSuccessful) return@addOnCompleteListener fail()
                    val value = result.result.ifBlank { text }
                    cache[text] = value
                    values.put(value)
                    next()
                }
            }
            next()
        }
    }

    private fun fail() {
        releaseEngine()
        show("翻译失败，请重试", "重试") { start(language) }
    }

    private fun releaseEngine() {
        translator?.close()
        translator = null
        detector?.close()
        detector = null
        cache.clear()
    }

    fun close(restore: Boolean = true) {
        val previous = key
        key = ""
        translated = false
        prompt?.dismiss()
        prompt = null
        releaseEngine()
        if (restore && previous.isNotEmpty()) {
            web.evaluateJavascript("window.$previous && window.$previous.restore()", null)
        }
    }
}
