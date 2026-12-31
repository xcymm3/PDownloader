package com.pdownloader.browser

import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.GridView
import android.widget.ListView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** State/lifecycle calls and passive screenshots only, on the isolated validation AVD. */
@RunWith(AndroidJUnit4::class)
class BrowserRefreshTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun launch() = ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse("https://pdownloader.test/video")))

    @Test fun tabsHaveTwoColumnsRealPreviewAndCorrectSelectionAfterClose() = withFreshTabs {
        FixtureServer(context).use { server -> launch().use { scenario ->
            val colors = mapOf("/nav-one" to "#2575bb", "/nav-two" to "#bb5425")
            server.customResponse = { path, _ ->
                colors[path]?.let { color ->
                    FixtureResponse("<title>$path</title><body style='background:$color'>$path</body>".toByteArray(), "text/html")
                }
            }
            val pages = colors.keys.map { server.base + it }
            for (url in pages) {
                scenario.onActivity { it.openNewTab(url) }
                await {
                    java.io.File(context.noBackupFilesDir, "tab-previews").listFiles().orEmpty().any { file ->
                        runCatching {
                            java.io.DataInputStream(file.inputStream()).use { it.readUTF() == url && android.graphics.BitmapFactory.decodeStream(it) != null }
                        }.getOrDefault(false)
                    }
                }
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                activity.showTabs()
            }
            await {
                var ready = false
                scenario.onActivity { activity ->
                    val grid = descendants(activity.window.decorView).filterIsInstance<TabOverviewView>().single().let { descendants(it).filterIsInstance<GridView>().single() }
                    val cards = (0 until grid.adapter.count).map { grid.adapter.getItem(it) as TabCard }
                    ready = pages.all { page ->
                        val bitmap = cards.firstOrNull { it.url == page }?.preview ?: return@all false
                        val pixel = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                        val expected = android.graphics.Color.parseColor(colors.getValue(Uri.parse(page).path!!))
                        kotlin.math.abs(android.graphics.Color.red(pixel) - android.graphics.Color.red(expected)) < 12 &&
                            kotlin.math.abs(android.graphics.Color.blue(pixel) - android.graphics.Color.blue(expected)) < 12
                    }
                }
                ready
            }
            scenario.onActivity { activity ->
                val grid = descendants(activity.window.decorView).filterIsInstance<TabOverviewView>().single().let { descendants(it).filterIsInstance<GridView>().single() }
                assertEquals(2, grid.numColumns)
                assertTrue(grid.adapter.count >= 2)
                val cards = (0 until grid.adapter.count).map { grid.adapter.getItem(it) as TabCard }
                assertEquals(1, cards.count { it.selected })
                assertNotNull(cards.single { it.selected }.preview)
                val selected = cards.single { it.selected }
                activity.closeTab(selected.id)
                assertEquals(cards.size - 1, grid.adapter.count)
                val next = grid.adapter.getItem(0) as TabCard
                activity.selectTab(next.id)
                assertTrue(descendants(activity.window.decorView).any { it.isShown && (if (next.url.isEmpty()) it is HomePageView else it is WebView) })
                activity.showTabs()
            }
            capture("tabs-grid")
        } }
    }

    @Test fun nineTabsKeepTheirOwnPreviewAfterHistoryChangesAndRecreation() = withFreshTabs {
        val colors = listOf("#315b91", "#a24440", "#307663", "#784b98", "#935324",
            "#137890", "#8b3f65", "#48662f", "#434878")
        FixtureServer(context).use { server ->
            server.customResponse = { path, _ ->
                path.removePrefix("/page/").toIntOrNull()?.let { index ->
                    val html = """
                        <!doctype html><meta name="viewport" content="width=device-width">
                        <title>Page ${index + 1}</title>
                        <body style="background:${colors[index]};color:white;padding:20px;font:22px sans-serif">
                        <h1>Page ${index + 1}</h1><hr>Preview test</body>
                    """.trimIndent()
                    FixtureResponse(html.toByteArray(), "text/html")
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun cards(activity: MainActivity): List<TabCard> {
                    val overview = descendants(activity.window.decorView).filterIsInstance<TabOverviewView>().single()
                    val adapter = descendants(overview).filterIsInstance<GridView>().single().adapter
                    return List(adapter.count) { adapter.getItem(it) as TabCard }
                }
                fun verify() {
                    var mismatches = emptyList<Int>()
                    try {
                        await {
                            scenario.onActivity { a ->
                                val tabs = cards(a)
                                assertEquals(colors.size, tabs.size)
                                mismatches = colors.indices.filter { index ->
                                    val card = tabs[index]
                                    val image = card.preview
                                    if (image == null || card.url != server.base + "/page/$index#read") true
                                    else {
                                        val rgb = image.getPixel(image.width / 2, image.height / 2)
                                        val expected = android.graphics.Color.parseColor(colors[index])
                                        listOf(0, 8, 16).any { shift ->
                                            kotlin.math.abs(((rgb shr shift) and 255) - ((expected shr shift) and 255)) > 12
                                        }
                                    }
                                }
                            }
                            mismatches.isEmpty()
                        }
                    } catch (e: AssertionError) {
                        throw AssertionError("Wrong or missing preview indices: $mismatches", e)
                    }
                }
                for (index in colors.indices) {
                    val url = server.base + "/page/$index"
                    scenario.onActivity { a ->
                        if (index == 0) {
                            val home = descendants(a.window.decorView).filterIsInstance<HomePageView>().single()
                            home.query = url
                            assertTrue(home.submit())
                        } else a.openNewTab(url)
                    }
                    val drawn = java.util.concurrent.CountDownLatch(1)
                    await {
                        var loaded = false
                        scenario.onActivity { a ->
                            val web = descendants(a.window.decorView).filterIsInstance<WebView>().single()
                            loaded = web.url == url && web.progress == 100 && web.title == "Page ${index + 1}"
                            if (loaded) web.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
                                override fun onComplete(requestId: Long) {
                                    web.evaluateJavascript("history.replaceState(null, '', '#read')") { drawn.countDown() }
                                }
                            })
                        }
                        loaded
                    }
                    assertTrue(drawn.await(10, TimeUnit.SECONDS))
                    // Switch as soon as the document changes its URL, without waiting for a preview.
                }
                scenario.onActivity { it.showTabs() }
                verify()
                scenario.recreate()
                scenario.onActivity { it.showTabs() }
                verify()
                capture("tabs-nine-restored")
            }
        }
    }

    @Test fun bookmarksAreIndependentAndDeletingThemKeepsHistory() {
        BrowserStore(context).use { store ->
            store.save("bookmarks", "收藏夹界面回归", "https://example.com/bookmarked")
            store.save("history", "需要保留的历史", "https://example.com/history-keep")
            launch().use { scenario ->
                scenario.onActivity { it.openBookmarks() }
                await { var ready = false; scenario.onActivity { a -> ready = records(a).isShown && list(a).adapter.count > 0 }; ready }
                scenario.onActivity { a ->
                    records(a).query = "收藏夹界面回归"
                    assertEquals(1, list(a).adapter.count)
                    val row = list(a).adapter.getView(0, null, list(a))
                    val texts = descendants(row).filterIsInstance<TextView>().map { it.text.toString() }.toList()
                    assertEquals(listOf("收藏夹界面回归", "https://example.com/bookmarked"),
                        texts.filterNot { it.length == 1 })
                }
                scenario.recreate()
                await { var ready = false; scenario.onActivity { a -> ready = records(a).isShown && list(a).adapter.count == 1 }; ready }
                capture("bookmarks-page")
                scenario.onActivity { a ->
                    assertEquals("收藏夹界面回归", records(a).query)
                    records(a).deleteRecord((list(a).adapter.getItem(0) as PageRecord).id)
                }
                await { store.list("bookmarks").none { it.url == "https://example.com/bookmarked" } }
                assertTrue(store.list("history").any { it.url == "https://example.com/history-keep" })
                scenario.onActivity { a -> a.closeBookmarks(); assertTrue(descendants(a.window.decorView).any { it is WebView && it.isShown }) }
            }
        }
    }

    @Test fun browserMenuOwnsNavigationAndHasNoResourceOrFixtureRows() {
        launch().use { scenario ->
            scenario.onActivity { a ->
                assertFalse(descendants(a.window.decorView).any { it.contentDescription == "刷新网页" && it.isShown })
                a.showMenu()
                val menu = a.menuContent!!
                val texts = descendants(menu).filterIsInstance<TextView>().map { it.text.toString() }.toList()
                assertFalse(texts.contains("收藏当前网页"))
                assertFalse(texts.any { it.contains("本页视频") || it.contains("重新检测") || it.contains("下载功能测试") })
                assertTrue(texts.contains("收藏夹"))
                assertTrue(texts.containsAll(listOf("设置", "关于")))
                assertTrue(texts.none { it in listOf("在网页中查找", "下载内容", "所有标签页", "帮助") })
                listOf("前进", "刷新网页", "收藏当前网页").forEach { label -> assertTrue(descendants(menu).any { it.contentDescription == label }) }
                val top = (menu as ViewGroup).getChildAt(0) as ViewGroup
                assertEquals(3, top.childCount)
                assertTrue(texts.contains("分享网页"))
                assertTrue(texts.contains("使用 Google 翻译"))
                assertFalse(descendants(menu).any { it.contentDescription == "后退" })
            }
            capture("browser-menu")
            scenario.onActivity { it.selectSection(0) }
        }
    }

    @Test fun switchingDownloadPagesKeepsSeparateTitlesAndDoesNotRebindUnchangedMedia() {
        launch().use { scenario ->
            scenario.onActivity { a -> a.selectSection(2) }
            instrumentation.waitForIdleSync()
            scenario.onActivity { a ->
                val pages = descendants(a.window.decorView).filterIsInstance<DownloadsView>().toList()
                assertEquals(2, pages.size)
                val done = pages.single { it.completedPage }
                val grid = descendants(done).filterIsInstance<GridView>().single()
                grid.measure(View.MeasureSpec.makeMeasureSpec(a.dp(360), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(a.dp(500), View.MeasureSpec.EXACTLY))
                grid.layout(0, 0, a.dp(360), a.dp(500))
                assertEquals(2, grid.numColumns)
                assertEquals(DownloadCategory.VIDEO, done.selectedCategory)
                var rebounds = 0
                grid.adapter.registerDataSetObserver(object : android.database.DataSetObserver() { override fun onChanged() { rebounds++ } })
                repeat(10) {
                    a.selectSection(1)
                    assertTrue(pages.single { !it.completedPage }.isShown)
                    assertFalse(done.isShown)
                    a.selectSection(2)
                    assertTrue(done.isShown)
                }
                assertEquals(0, rebounds)
                val categories = descendants(done).filter { it.contentDescription?.startsWith("筛选：") == true }.toList()
                val categoryNames = categories.map { category -> descendants(category).filterIsInstance<TextView>().single().text.toString() }
                assertEquals(listOf("视频", "图片", "其他"), categoryNames)
                assertTrue(categories.first().isSelected)
            }
        }
    }

    @Test fun settingsApplyAppThemeWhenRecreated() {
        val preferences = context.getSharedPreferences("appearance", 0)
        val previous = preferences.getString("theme", null)
        val mask = android.content.res.Configuration.UI_MODE_NIGHT_MASK
        try {
            preferences.edit().putString("theme", "DARK").apply()
            ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    assertEquals(android.content.res.Configuration.UI_MODE_NIGHT_YES, activity.resources.configuration.uiMode and mask)
                    val texts = descendants(activity.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }.toList()
                    assertTrue(texts.any { it.contains("公共下载目录") })
                    assertTrue(texts.any { it.contains("同时下载数") })
                    assertTrue(texts.any { it.contains("网站权限") })
                    assertTrue(texts.any { it.contains("清除 Cookie") })
                    val selector = descendants(activity.window.decorView).filterIsInstance<android.widget.Spinner>().single()
                    assertEquals((1..8).map(Int::toString), (0 until selector.adapter.count).map { selector.adapter.getItem(it).toString() })
                }
                capture("settings-dark")
                preferences.edit().putString("theme", "LIGHT").apply()
                scenario.recreate()
                scenario.onActivity { activity ->
                    assertEquals(android.content.res.Configuration.UI_MODE_NIGHT_NO, activity.resources.configuration.uiMode and mask)
                }
                capture("settings-light")
                lateinit var themes: android.app.AlertDialog
                scenario.onActivity { activity ->
                    themes = activity.chooseTheme()
                    assertEquals(1, themes.listView.checkedItemPosition)
                    assertEquals(3, themes.listView.count)
                }
                capture("theme-options-light")
                scenario.onActivity { themes.cancel() }
            }
        } finally {
            preferences.edit().putString("theme", previous).apply()
        }
    }
    // Repeated browser tests open multiple tabs. Keep them out of the saved session.
    private fun withFreshTabs(block: () -> Unit) {
        val session = context.getSharedPreferences("session", 0)
        val tabs = session.getString("tabs", null)
        val selected = session.getString("selected", null)
        session.edit().remove("tabs").remove("selected").commit()
        try {
            block()
        } finally {
            session.edit().putString("tabs", tabs).putString("selected", selected).commit()
        }
    }

    @Test fun offlineTranslationPreservesPageAndRestoresOriginal() = withFreshTabs {
        org.junit.Assume.assumeTrue("Requires installed models", installedModels().containsAll(TranslationPacks.all))
        val pages = mapOf(
            "en" to listOf("A walk by the lake", "The best time to visit the lake is early in the morning. The water is calm and the air is fresh.",
                "Getting there", "Take the train to the city centre. From the station, walk along the river for ten minutes.",
                "What to bring", "Bring a bottle of water and a camera. There are no shops near the lake."),
            "ja" to listOf("湖のほとりを歩く", "湖を訪れるなら早朝がおすすめです。水面は静かで、空気が澄んでいます。"),
            "ko" to listOf("호숫가 산책", "호수를 방문하기 가장 좋은 시간은 이른 아침입니다. 물은 잔잔하고 공기는 맑습니다.")
        )
        FixtureServer(context).use { server ->
            server.customResponse = { path, _ ->
                pages[path.removePrefix("/")]?.let { lines ->
                    val content = lines.chunked(2).joinToString("") { "<h2>${it[0]}</h2><p>${it[1]}</p>" }
                    FixtureResponse("""
                        <!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                        <title>Lake Journal</title>
                        <style>body{margin:0;font:17px/1.65 sans-serif;color:#203834;background:#fcfbf6}
                        header{background:#195748;color:white;padding:18px 24px;letter-spacing:3px;font:bold 13px sans-serif}
                        article{margin:24px}h2{font-size:20px;margin:22px 0 6px}h2:first-child{font: bold 32px serif}
                        p{margin:0}a{color:#216656}aside{margin-top:120vh}</style>
                        <header translate="no">LAKE JOURNAL　 /　 01</header>
                        <article>$content<br><a href="#map" translate="no">Map ↗</a></article>
                        <aside><input value="secret"><code>function hello()</code><span contenteditable>edit me</span>
                        <div hidden>invisible</div><b translate="no">keep me</b></aside>
                    """.trimIndent().toByteArray(), "text/html")
                }
            }
            val intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse(server.base + "/en"))
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                fun containsText(text: String): Boolean {
                    var found = false
                    scenario.onActivity { a -> found = descendants(a.window.decorView).filterIsInstance<TextView>()
                        .any { it.isShown && it.text.toString() == text } }
                    return found
                }
                fun query(js: String): String {
                    val answer = java.util.concurrent.CompletableFuture<String>()
                    scenario.onActivity { a ->
                        descendants(a.window.decorView).filterIsInstance<WebView>().first { it.isShown }
                            .evaluateJavascript(js) { answer.complete(it) }
                    }
                    return answer.get(10, java.util.concurrent.TimeUnit.SECONDS)
                }
                for ((language, lines) in pages) {
                    if (language != "en") scenario.onActivity { it.openNewTab(server.base + "/" + language) }
                    await { query("document.querySelector('h2') && document.querySelector('h2').textContent") == "\"${lines[0]}\"" }
                    val original = query("document.body.innerHTML")
                    if (language == "en") capture("translate-original")
                    scenario.onActivity { it.translatePage() }
                    await(180_000) {
                        if (containsText("重试") || containsText("选择语言")) {
                            scenario.onActivity { a ->
                                val labels = descendants(a.window.decorView).filterIsInstance<TextView>()
                                    .filter { it.isShown }.map { it.text }.joinToString()
                                fail("Translation failed for $language: $labels")
                            }
                        }
                        containsText("显示原文")
                    }
                    assertTrue(containsText(TranslationPacks.sources.getValue(language) + " ▾"))
                    val translated = query("document.querySelector('p').textContent")
                    assertNotEquals("\"${lines[1]}\"", translated)
                    assertTrue(translated, translated.any { it in '一'..'鿿' })
                    assertTrue(original.contains(query("document.querySelector('aside').outerHTML").removeSurrounding("\"")))
                    assertEquals("\"#map\"", query("document.querySelector('a').getAttribute('href')"))
                    if (language == "en") {
                        capture("translate-chinese")
                        val prefs = context.getSharedPreferences("session", 0)
                        val id = prefs.getString("selected", null)!!
                        scenario.onActivity { it.openNewTab() }
                        assertFalse(containsText("显示原文"))
                        scenario.onActivity { it.selectTab(id) }
                        assertTrue(containsText("显示原文"))
                    }
                    scenario.onActivity { it.translatePage() }
                    await { query("document.body.innerHTML") == original }
                }
                scenario.onActivity { it.showMenu() }
                capture("translate-menu")
            }
        }
    }

    private fun installedModels(): Set<String> {
        val check = RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java)
        return Tasks.await(check, 180, TimeUnit.SECONDS).map { it.language }.toSet()
    }

    @Test fun settingsHaveNoModelManagement() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val labels = descendants(activity.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
                assertFalse(labels.any { "语言包" in it || it == "网页翻译" })
            }
        }
    }

    @Test fun startupAndTabsShareModelsAndFailureCanRetryIndependently() {
        val requests = mutableListOf<String>()
        val tasks = mutableMapOf<String, TaskCompletionSource<Void>>()
        val loader = TranslationModelLoader { code, _ ->
            requests.add(code)
            TaskCompletionSource<Void>().also { tasks[code] = it }.task
        }
        instrumentation.runOnMainSync {
            val startup = loader.prepare(TranslationPacks.all)
            val english = loader.prepare(TranslationPacks.required("en"))
            val japanese = loader.prepare(TranslationPacks.required("ja"))
            val korean = loader.prepare(TranslationPacks.required("ko"))
            assertEquals(listOf("zh", "ja", "ko"), requests)
            tasks.getValue("zh").setResult(null)
            assertTrue(english.isSuccessful)
            assertFalse(japanese.isComplete)
            assertFalse(korean.isComplete)
            tasks.getValue("ja").setException(java.io.IOException("offline"))
            tasks.getValue("ko").setResult(null)
            assertTrue(korean.isSuccessful)
            assertFalse(japanese.isSuccessful)
            assertFalse(startup.isSuccessful)
        }
        instrumentation.runOnMainSync {
            val retry = loader.prepare(listOf("ja"))
            assertEquals(2, requests.count { it == "ja" })
            tasks.getValue("ja").setResult(null)
            assertTrue(retry.isSuccessful)
        }
    }

    @Test fun launchAutomaticallyPreparesAllModels() = withFreshTabs {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("checkModelDownloads") == "true")
        ActivityScenario.launch(MainActivity::class.java).use {
            val deadline = android.os.SystemClock.elapsedRealtime() + 180_000
            while (true) {
                val missing = TranslationPacks.all - installedModels()
                if (missing.isEmpty()) break
                assertTrue("Missing models: $missing", android.os.SystemClock.elapsedRealtime() < deadline)
                Thread.sleep(1000)
            }
        }
    }

    private fun records(a: MainActivity) = descendants(a.window.decorView).filterIsInstance<HistoryView>().single { it.table == "bookmarks" }
    private fun list(a: MainActivity) = descendants(records(a)).filterIsInstance<ListView>().single()
    private fun descendants(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(descendants(v.getChildAt(i))) }
    private fun await(timeoutMs: Long = 20000, check: () -> Boolean) { val end = System.currentTimeMillis() + timeoutMs; while (System.currentTimeMillis() < end) { if (check()) return; Thread.sleep(100) }; fail("等待浏览器状态超时") }
    private fun capture(name: String) {
        instrumentation.waitForIdleSync(); Thread.sleep(500)
        val bitmap = instrumentation.uiAutomation.takeScreenshot()!!
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "$name-${System.currentTimeMillis()}.png")
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PDownloader-030-qa")
        }
        val uri = context.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
        context.contentResolver.openOutputStream(uri)!!.use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
    }
}
