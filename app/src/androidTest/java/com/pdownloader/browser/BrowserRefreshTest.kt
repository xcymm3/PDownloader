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
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** State/lifecycle calls and passive screenshots only, on the isolated validation AVD. */
@RunWith(AndroidJUnit4::class)
class BrowserRefreshTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun launch() = ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse("https://pdownloader.test/video")))

    @Test fun tabsHaveTwoColumnsRealPreviewAndCorrectSelectionAfterClose() {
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
                    java.io.File(context.cacheDir, "tab-previews").listFiles().orEmpty().any { file ->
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
    private fun records(a: MainActivity) = descendants(a.window.decorView).filterIsInstance<HistoryView>().single { it.table == "bookmarks" }
    private fun list(a: MainActivity) = descendants(records(a)).filterIsInstance<ListView>().single()
    private fun descendants(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(descendants(v.getChildAt(i))) }
    private fun await(check: () -> Boolean) { val end = System.currentTimeMillis() + 20000; while (System.currentTimeMillis() < end) { if (check()) return; Thread.sleep(100) }; fail("等待浏览器状态超时") }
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
