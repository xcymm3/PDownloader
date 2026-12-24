package com.pdownloader.browser

import android.app.Activity
import android.app.AlertDialog
import android.net.ConnectivityManager
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel

internal object TranslationPacks {
    val sources = mapOf("en" to "英语", "ja" to "日语", "ko" to "韩语")
    val names = mapOf("zh" to "简体中文", "ja" to "日语", "ko" to "韩语")
    private val manager get() = RemoteModelManager.getInstance()
    private fun model(code: String) = TranslateRemoteModel.Builder(code).build()
    fun required(source: String) = if (source == "en") listOf("zh") else listOf("zh", source)
    fun installed() = manager.getDownloadedModels(TranslateRemoteModel::class.java)
        .continueWith { task -> task.result.map { it.language }.toSet() }

    // Model downloads can outlive a tab or the settings dialog.
    private val downloads = mutableMapOf<String, Task<Void>>()
    private val removals = mutableMapOf<String, Task<Void>>()
    fun pending(code: String) = downloads[code] ?: removals[code]

    fun change(code: String, remove: Boolean): Task<Void> {
        val changes = if (remove) removals else downloads
        changes[code]?.let { return it }
        if (pending(code) != null) return Tasks.forException(IllegalStateException("语言包正在处理中"))
        val task = if (remove) manager.deleteDownloadedModel(model(code)) else
            manager.download(model(code), DownloadConditions.Builder().build())
        changes[code] = task
        return task.addOnCompleteListener { changes.remove(code) }
    }

    fun download(codes: List<String>) = Tasks.whenAll(codes.map { change(it, false) })
}

internal fun Activity.confirmPackDownload(codes: List<String>, start: () -> Unit): AlertDialog {
    val labels = codes.joinToString("、") { TranslationPacks.names.getValue(it) }
    val metered = getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true
    val notice = if (metered) "当前网络可能消耗移动流量。" else "下载后即可离线使用。"
    return browserDialog("下载离线语言包？")
        .setMessage("$labels，约 ${30 * codes.size} MB。\n$notice")
        .setNegativeButton("取消", null).setPositiveButton("下载") { _, _ -> start() }.showStyled()
}

internal fun Activity.showTranslationPacks(): AlertDialog {
    val box = column().apply { setPadding(dp(20), dp(4), dp(20), 0) }
    val scroll = ScrollView(this).apply { addView(box) }
    val dialog = browserDialog("离线语言包").setView(scroll).setNegativeButton("关闭", null).showStyled()
    val buttons = mutableMapOf<String, TextView>()
    val watched = mutableSetOf<Task<Void>>()
    fun refresh() {
        TranslationPacks.installed().addOnCompleteListener { check ->
            if (!dialog.isShowing) return@addOnCompleteListener
            val installed = if (check.isSuccessful) check.result else emptySet()
            for ((code, button) in buttons) {
                val pending = TranslationPacks.pending(code)
                val ready = code in installed
                button.isEnabled = pending == null
                button.text = when {
                    pending != null -> "处理中…"
                    !check.isSuccessful -> "重试"
                    ready -> "删除"
                    else -> "下载"
                }
                button.setTextColor(color(if (ready) R.color.muted else R.color.accent))
                button.background = shape(if (ready) R.color.home_search else R.color.dialog_action_surface, 12)
                if (pending != null && watched.add(pending)) {
                    pending.addOnCompleteListener { if (dialog.isShowing) refresh() }
                }
                button.setOnClickListener {
                    if (!check.isSuccessful) {
                        refresh()
                        return@setOnClickListener
                    }
                    fun change() {
                        if (!dialog.isShowing) return
                        button.isEnabled = false
                        button.text = if (ready) "删除中" else "下载中"
                        TranslationPacks.change(code, ready).addOnCompleteListener { result ->
                            if (dialog.isShowing) {
                                if (!result.isSuccessful) Toast.makeText(this, if (ready) "删除失败，请重试" else
                                    "下载失败，请检查网络后重试", Toast.LENGTH_LONG).show()
                                refresh()
                            }
                        }
                    }
                    if (!ready) confirmPackDownload(listOf(code), ::change)
                    else browserDialog("删除${TranslationPacks.names[code]}语言包？")
                        .setMessage(if (code == "zh") "三种语言都需要此包。删除后需要重新下载才能翻译。" else "下次翻译该语言时需要重新下载。")
                        .setNegativeButton("取消", null).setPositiveButton("删除") { _, _ -> change() }.showStyled()
                }
            }
        }
    }
    for ((code, name) in TranslationPacks.names) {
        val row = row().apply { minimumHeight = dp(68) }
        val labels = column()
        labels.addView(label(name, 16f))
        labels.addView(label(when (code) {
            "zh" -> "共用 · 英语只需此包"
            "ja" -> "日本語"
            else -> "한국어"
        }, 13f, true))
        row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        val button = action("检查中") {}.apply { isEnabled = false }
        buttons[code] = button
        row.addView(button)
        box.addView(row)
    }
    box.addView(label("每个语言包约 30 MB，翻译在设备上完成。\n由 Google Translate 提供，机器翻译仅供参考。", 13f, true).apply {
        gravity = Gravity.CENTER
        setPadding(0, dp(14), 0, 0)
    })
    refresh()
    return dialog
}
