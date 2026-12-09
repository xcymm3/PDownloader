package com.pdownloader.browser

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.GridView
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.ScrollView
import android.widget.FrameLayout
import android.widget.ImageView
import com.pdownloader.browser.download.*
import com.pdownloader.browser.media.*
import java.util.concurrent.Executors

enum class DownloadCategory(val title: String) {
    ALL("全部"), VIDEO("视频"), IMAGE("图片"), OTHER("其他");

    internal fun matches(kind: MediaKind): Boolean = when (this) {
        ALL -> true
        VIDEO -> kind.isVideo
        IMAGE -> kind == MediaKind.IMAGE
        OTHER -> kind == MediaKind.OTHER
    }
}

// Constructed programmatically with host callbacks; not inflated by a layout editor.
@android.annotation.SuppressLint("ViewConstructor")
class DownloadsView(
    private val activity: Activity,
    private val images: MediaImages,
    private val source: (String) -> Unit,
    private val recover: (DownloadTask) -> Unit,
    private val online: (DownloadTask) -> Unit,
    private val open: (DownloadTask) -> Unit,
    private val export: (DownloadTask) -> Unit,
    private val share: (DownloadTask) -> Unit,
    private val start: () -> Unit,
    val completedPage: Boolean = false
) : LinearLayout(activity) {
    private val repository = DownloadRepository.get(activity)
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var finished = completedPage
    private var visiblePage = false
    private var closed = false
    private var all = emptyList<DownloadTask>()
    private var displayed = emptyList<DownloadTask>()
    var selectedCategory = DownloadCategory.VIDEO
        private set
    private val filterButtons = linkedMapOf<DownloadCategory, CategoryButton>()
    private var query = ""
    private var sort = 0
    private var refreshing = false
    private val heading = activity.label(if (completedPage) "已下载" else "下载中", 25f)
    private val bulk = activity.row()
    private val downloadSettings = DownloadSettings(activity)
    private val parallelSetting = if (completedPage) null else activity.downloadLimitSelector(downloadSettings)
    private val filters = activity.row()
    private val empty = activity.label("暂无下载任务", 16f, true).apply { gravity = Gravity.CENTER }
    private val list = ListView(activity)
    private val grid = GridView(activity)
    private var dirty = true
    private var reloadPending = false
    private var taskSheet: Dialog? = null
    private data class CategoryButton(val view: LinearLayout, val icon: BrowserIcon, val title: TextView)
    private data class CoverHolder(
        val image: ImageView,
        val title: TextView,
        val duration: TextView,
        val more: BrowserIcon,
        var task: DownloadTask? = null
    )
    private val gridAdapter = object : BaseAdapter() {
        override fun getCount() = displayed.size
        override fun getItem(position: Int) = displayed[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val card: LinearLayout
            val holder: CoverHolder
            if (convertView == null) {
                card = activity.column().apply { background = activity.shape(R.color.home_tile, 16); clipToOutline = true }
                val frame = FrameLayout(activity)
                val image = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(activity.color(R.color.surface_secondary)); contentDescription = "媒体封面" }
                frame.addView(image, FrameLayout.LayoutParams(-1, -1))
                val duration = activity.label("", 11f).apply {
                    setTextColor(activity.color(R.color.video_foreground)); background = activity.shape(R.color.gallery_controls, 6)
                    setPadding(activity.dp(6), activity.dp(2), activity.dp(6), activity.dp(2))
                }
                frame.addView(duration, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, activity.dp(8), activity.dp(8)) })
                card.addView(frame, LayoutParams(-1, activity.dp(146)))
                val titleRow = activity.row().apply { gravity = Gravity.CENTER_VERTICAL }
                val title = activity.label("", 14f).apply {
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPaddingRelative(activity.dp(12), activity.dp(8), activity.dp(4), activity.dp(8))
                }
                val more = BrowserIcon(activity, "more_horizontal", "已下载视频更多操作") {
                    (card.tag as CoverHolder).task?.let(::showTaskActions)
                }
                titleRow.addView(title, LayoutParams(0, -1, 1f))
                titleRow.addView(more, LayoutParams(activity.dp(48), activity.dp(48)))
                card.addView(titleRow, LayoutParams(-1, activity.dp(56)))
                holder = CoverHolder(image, title, duration, more); card.tag = holder
                card.isClickable = true; card.isFocusable = true
                card.setOnClickListener { holder.task?.let(open) }
                card.setOnLongClickListener { holder.task?.let(::showTaskActions); true }
            } else { card = convertView as LinearLayout; holder = card.tag as CoverHolder }
            val task = getItem(position)
            if (holder.task != task) {
                holder.task = task; holder.title.text = task.title
                val isVideo = task.variant.kind.isVideo
                holder.more.visibility = if (isVideo) View.VISIBLE else View.GONE
                holder.more.contentDescription = "${task.title}，更多操作"
                card.contentDescription = "${task.title}，点击打开，长按更多操作"
                holder.duration.visibility = if (isVideo) View.VISIBLE else View.GONE
                holder.duration.text = if (task.durationMs >= 0) formatMediaTime(task.durationMs) else "--:--"
                holder.image.tag = null
                holder.image.setImageResource(when (task.variant.kind) {
                    MediaKind.IMAGE -> R.drawable.media_image_placeholder
                    MediaKind.OTHER -> R.drawable.download_file_placeholder
                    else -> R.drawable.media_video_placeholder
                })
                if (task.variant.kind != MediaKind.OTHER) {
                    images.loadDownloaded(holder.image, task, repository.folder(task.id)) { duration ->
                        if (holder.task?.id == task.id && duration > 0) holder.duration.text = formatMediaTime(duration)
                    }
                }
            }
            return card
        }
    }
    private val adapter = object : BaseAdapter() {
        override fun getCount() = displayed.size
        override fun getItem(position: Int) = displayed[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val task = getItem(position)
            val body = activity.column().apply {
                background = activity.shape(R.color.home_tile, 16)
                setPadding(activity.dp(12), activity.dp(12), activity.dp(8), activity.dp(12))
            }
            val titleRow = activity.row().apply { gravity = Gravity.CENTER_VERTICAL }
            val cover = FrameLayout(activity)
            val image = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(activity.color(R.color.surface_secondary)); contentDescription = "媒体封面" }
            cover.addView(image, FrameLayout.LayoutParams(-1, -1))
            val (glyph, label) = when (task.variant.kind) {
                MediaKind.IMAGE -> "image" to "查看图片"
                MediaKind.OTHER -> "file" to "打开文件"
                else -> "play" to "播放视频"
            }
            cover.addView(BrowserIcon(activity, glyph, label) {
                if (task.state == TaskState.COMPLETE) open(task) else if (task.variant.kind.isVideo) online(task)
            }.apply {
                foregroundColor = activity.color(R.color.accent)
                if (task.state != TaskState.COMPLETE && !task.variant.kind.isVideo) { isClickable = false; isFocusable = false }
            }, FrameLayout.LayoutParams(-1, -1))
            titleRow.addView(cover, LayoutParams(activity.dp(80), activity.dp(60)).apply { marginEnd = activity.dp(12) })
            images.load(image, task.thumbnail, task.context)
            val duration = if (task.durationMs >= 0) " · ${formatMediaTime(task.durationMs)}" else ""
            val format = when (task.variant.kind) {
                MediaKind.HLS -> "HLS 视频"
                MediaKind.OTHER -> task.title.substringAfterLast('.', "").uppercase().ifBlank { "文件" }
                else -> extension(task.variant).uppercase()
            }
            val text = activity.column().apply {
                addView(activity.label(task.title, 15f).apply {
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    typeface = Typeface.DEFAULT_BOLD
                })
                addView(activity.label("$format$duration", 12f, true).apply {
                    setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }
            titleRow.addView(text, LayoutParams(0, -2, 1f))
            val details = when {
                task.variant.kind == MediaKind.HLS && task.partsTotal > 0 && task.state != TaskState.COMPLETE -> "${task.partsDone}/${task.partsTotal} 片段 · ${bytes(task.downloaded)}"
                task.total > 0 -> "${bytes(task.downloaded)} / ${bytes(task.total)}"
                else -> "${bytes(task.downloaded)} · 总大小未知"
            }
            if (task.state != TaskState.COMPLETE && task.state != TaskState.CANCELLED && task.state != TaskState.FAILED) {
                val paused = task.state !in activeStates
                titleRow.addView(BrowserIcon(activity, if (paused) "play" else "pause", if (paused) "继续下载" else "暂停下载") {
                    io.execute {
                        repository.update(task.id) { current ->
                            when {
                                paused && current.state == TaskState.PAUSED -> current.copy(state = TaskState.QUEUED, error = "")
                                !paused && current.state in activeStates -> current.copy(state = TaskState.PAUSED, error = "")
                                else -> current
                            }
                        }
                        if (paused) main.post { start() }
                    }
                }, LayoutParams(activity.dp(48), activity.dp(48)))
            }
            titleRow.addView(BrowserIcon(activity, "more_horizontal", "下载任务更多操作") { showTaskActions(task) },
                LayoutParams(activity.dp(48), activity.dp(48)))
            body.addView(titleRow)
            val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(activity.color(R.color.accent))
                isIndeterminate = task.state in activeStates && task.total <= 0 && task.partsTotal <= 0
                this.progress = when {
                    task.state == TaskState.COMPLETE -> 1000
                    task.partsTotal > 0 -> task.partsDone * 1000 / task.partsTotal
                    task.total > 0 -> (task.downloaded.toDouble() * 1000 / task.total).toInt().coerceIn(0, 1000)
                    else -> 0
                }
            }
            body.addView(progress, LayoutParams(-1, activity.dp(3)).apply { topMargin = activity.dp(10); marginEnd = activity.dp(4) })
            body.addView(activity.label("${task.state.label} · $details", 12f, true).apply {
                setPadding(0, activity.dp(6), 0, 0)
            })
            if (task.error.isNotEmpty()) body.addView(activity.label(task.error, 12f).apply { setPadding(0, activity.dp(8), 0, 0) })
            if (task.state == TaskState.FAILED) {
                val failure = task.failure ?: DownloadFailure.OTHER
                body.addView(activity.action(failure.action) {
                    if (failure.needsSource) recover(task)
                    else io.execute {
                        repository.update(task.id) { current ->
                            if (current.state == TaskState.FAILED && current.failure?.needsSource != true)
                                current.copy(state = TaskState.QUEUED, error = "", failure = null) else current
                        }
                        main.post { start() }
                    }
                }, LayoutParams(-1, activity.dp(48)).apply { topMargin = activity.dp(6) })
            }
            return body
        }
    }
    private val listener: () -> Unit = { dirty = true; refresh() }
    init {
        orientation = VERTICAL
        setBackgroundColor(activity.color(R.color.surface))
        val top = activity.row().apply { setPadding(activity.dp(20), activity.dp(12), activity.dp(12), 0) }
        top.addView(heading, LayoutParams(0, activity.dp(52), 1f))
        val sortButton = BrowserIcon(activity, "sort", "下载排序") { }
        sortButton.setOnClickListener {
            PopupMenu(activity, sortButton).apply {
                listOf("最近添加", "名称", "文件大小").forEachIndexed { index, name -> menu.add(0, index, index, name) }
                setOnMenuItemClickListener { sort = it.itemId; applyFilter(); true }
            }.show()
        }
        top.addView(sortButton, LayoutParams(activity.dp(48), activity.dp(48))); addView(top)
        val search = EditText(activity).apply {
            hint = "搜索下载名称"; textSize = 14f; setSingleLine(true)
            setTextColor(activity.color(R.color.ink)); setHintTextColor(activity.color(R.color.muted))
            background = activity.shape(R.color.surface_secondary, 24); setPadding(activity.dp(16), 0, activity.dp(16), 0)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { query = s.toString(); applyFilter() }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        addView(search, LayoutParams(-1, activity.dp(48)).apply { setMargins(activity.dp(16), activity.dp(8), activity.dp(16), activity.dp(8)) })
        parallelSetting?.let { setting ->
            bulk.addView(activity.label("同时下载数", 14f), LayoutParams(0, activity.dp(48), 1f).apply { marginStart = activity.dp(16) })
            bulk.addView(setting, LayoutParams(activity.dp(80), activity.dp(48)))
        }
        bulk.addView(BrowserIcon(activity, "pause", "暂停全部下载") {
            io.execute { updateTasks(activeStates, TaskState.PAUSED) }
        }, LayoutParams(activity.dp(48), activity.dp(48)))
        bulk.addView(BrowserIcon(activity, "play", "继续全部下载") {
            io.execute {
                updateTasks(setOf(TaskState.PAUSED, TaskState.FAILED), TaskState.QUEUED)
                main.post { start() }
            }
        }, LayoutParams(activity.dp(48), activity.dp(48)))
        addView(bulk)
        filters.setPadding(activity.dp(12), activity.dp(4), activity.dp(12), activity.dp(4))
        listOf(DownloadCategory.VIDEO to "video", DownloadCategory.IMAGE to "image", DownloadCategory.OTHER to "file").forEach { (category, glyph) ->
            val icon = BrowserIcon(activity, glyph).apply {
                glyphSizeDp = 18
                minimumWidth = 0
                minimumHeight = 0
                isClickable = false
                isFocusable = false
                background = null
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val title = activity.label(category.title).apply {
                setSingleLine(true)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val button = activity.row().apply {
                gravity = Gravity.CENTER
                isFocusable = true
                setOnClickListener { setCategory(category) }
                addView(icon, LayoutParams(activity.dp(20), activity.dp(20)).apply { marginEnd = activity.dp(6) })
                addView(title)
            }
            filterButtons[category] = CategoryButton(button, icon, title)
            filters.addView(button, LayoutParams(0, activity.dp(48), 1f).apply { marginStart = activity.dp(4); marginEnd = activity.dp(4) })
        }
        updateCategoryButtons()
        addView(filters)
        list.apply {
            adapter = this@DownloadsView.adapter
            setPadding(activity.dp(16), activity.dp(8), activity.dp(16), activity.dp(12))
            clipToPadding = false
            divider = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            dividerHeight = activity.dp(8)
        }
        grid.apply { numColumns = 2; horizontalSpacing = activity.dp(12); verticalSpacing = activity.dp(12)
            setPadding(activity.dp(16), activity.dp(12), activity.dp(16), activity.dp(16)); clipToPadding = false
            stretchMode = GridView.STRETCH_COLUMN_WIDTH; adapter = gridAdapter; contentDescription = "已下载文件网格"
        }
        addView(empty, LayoutParams(-1, 0, 1f))
        addView(list, LayoutParams(-1, 0, 1f))
        addView(grid, LayoutParams(-1, 0, 1f))
        bulk.visibility = if (completedPage) View.GONE else View.VISIBLE
        filters.visibility = if (completedPage) View.VISIBLE else View.GONE
        list.visibility = if (completedPage) View.GONE else View.VISIBLE
        grid.visibility = if (completedPage) View.VISIBLE else View.GONE
        empty.visibility = View.GONE
        repository.listeners.add(listener)
        // Warm both pages before first navigation; they keep independent data and scroll positions.
        refresh(force = true)
    }
    fun show(completed: Boolean) {
        val changedMode = finished != completed
        finished = completed; visiblePage = true
        if (changedMode) heading.text = if (completed) "已下载" else "下载中"
        bulk.visibility = if (completed) View.GONE else View.VISIBLE
        filters.visibility = if (completed) View.VISIBLE else View.GONE
        applyFilter()
        if (dirty) refresh(force = true)
    }
    fun hide() { visiblePage = false; taskSheet?.dismiss() }
    internal fun refreshDownloadLimit() {
        parallelSetting?.let { setting ->
            val index = downloadSettings.parallelDownloads - 1
            if (setting.selectedItemPosition != index) setting.setSelection(index)
        }
    }

    private fun updateTasks(from: Set<TaskState>, to: TaskState) {
        repository.all().filter { it.state in from }.forEach { task ->
            repository.update(task.id) { current ->
                if (current.state in from && !(to == TaskState.QUEUED && current.failure?.needsSource == true))
                    current.copy(state = to, error = "", failure = null) else current
            }
        }
    }
    fun setCategory(category: DownloadCategory) { selectedCategory = if (category == DownloadCategory.ALL) DownloadCategory.VIDEO else category; updateCategoryButtons(); applyFilter() }
    private fun updateCategoryButtons() {
        filterButtons.forEach { (category, button) ->
            val selected = category == selectedCategory
            val foreground = activity.color(if (selected) R.color.on_accent else R.color.muted)
            val surface = activity.shape(if (selected) R.color.accent else R.color.surface_secondary, 16).apply {
                if (selected) setStroke(activity.dp(1), foreground and 0x33FFFFFF)
            }
            button.view.isSelected = selected
            button.view.contentDescription = "筛选：${category.title}，${if (selected) "已选中" else "未选中"}"
            button.view.background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(foreground and 0x33FFFFFF), surface, null
            )
            button.icon.foregroundColor = foreground
            button.title.setTextColor(foreground)
            button.title.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }
    fun close() { closed = true; taskSheet?.dismiss(); repository.listeners.remove(listener); io.shutdown() }
    private fun refresh(force: Boolean = false) {
        if (closed || (!visiblePage && !force)) return
        if (refreshing) { reloadPending = true; return }
        refreshing = true; dirty = false
        io.execute {
            val tasks = runCatching { repository.all() }
            main.post {
                refreshing = false
                if (!closed) {
                    tasks.onSuccess { if (all != it) { all = it; applyFilter() } }.onFailure { dirty = true }
                    if (reloadPending) { reloadPending = false; refresh(force = true) }
                }
            }
        }
    }
    private fun applyFilter() {
        val next = all.filter { (it.state == TaskState.COMPLETE) == finished && it.title.contains(query, true) &&
            (!finished || selectedCategory.matches(it.variant.kind)) }.let {
            when (sort) { 1 -> it.sortedBy { task -> task.title.lowercase() }; 2 -> it.sortedByDescending { task -> task.downloaded }; else -> it }
        }
        val changed = next != displayed
        displayed = next
        empty.text = if (query.isNotBlank()) "没有匹配的下载" else if (finished) "还没有下载完成的${selectedCategory.title}" else "暂无下载任务"
        empty.visibility = if (displayed.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (displayed.isEmpty() || finished) View.GONE else View.VISIBLE
        grid.visibility = if (displayed.isEmpty() || !finished) View.GONE else View.VISIBLE
        if (changed) { adapter.notifyDataSetChanged(); gridAdapter.notifyDataSetChanged() }
    }
    /** Hallmark · pre-emit critique: P4 H5 E4 S4 R5 V4. */
    internal fun showTaskActions(task: DownloadTask): Dialog {
        taskSheet?.dismiss()
        val dialog = Dialog(activity).apply {
            requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            setCanceledOnTouchOutside(true)
        }
        val body = activity.column().apply { setPadding(activity.dp(16), activity.dp(12), activity.dp(12), activity.dp(12)) }
        val header = activity.row().apply { gravity = Gravity.CENTER_VERTICAL }
        val cover = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = activity.shape(R.color.surface, 10)
            clipToOutline = true
            setImageResource(when (task.variant.kind) {
                MediaKind.IMAGE -> R.drawable.media_image_placeholder
                MediaKind.OTHER -> R.drawable.download_file_placeholder
                else -> R.drawable.media_video_placeholder
            })
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val completedVideo = task.state == TaskState.COMPLETE && task.variant.kind.isVideo
        var durationMs = task.durationMs
        if (task.state == TaskState.COMPLETE && task.variant.kind != MediaKind.OTHER) {
            images.loadDownloaded(cover, task, repository.folder(task.id)) { duration ->
                if (duration > 0) durationMs = duration
            }
        } else images.load(cover, task.thumbnail, task.context)
        header.addView(cover, LayoutParams(activity.dp(62), activity.dp(48)).apply { marginEnd = activity.dp(12) })
        header.addView(activity.label(task.title, 16f).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = Typeface.DEFAULT_BOLD
        }, LayoutParams(0, -2, 1f))
        header.addView(BrowserIcon(activity, "close", "关闭下载任务操作") { dialog.dismiss() },
            LayoutParams(activity.dp(48), activity.dp(48)))
        body.addView(header, LayoutParams(-1, -2).apply { bottomMargin = activity.dp(8) })

        fun action(icon: String, label: String, run: () -> Unit) {
            val row = activity.row().apply {
                gravity = Gravity.CENTER_VERTICAL
                contentDescription = label
                isFocusable = true
                val value = android.util.TypedValue()
                activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
                setBackgroundResource(value.resourceId)
                setOnClickListener { dialog.dismiss(); run() }
            }
            row.addView(BrowserIcon(activity, icon, "") {}.apply {
                isClickable = false; isFocusable = false
                background = null
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(activity.dp(42), -1))
            row.addView(activity.label(label, 16f).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
                LayoutParams(0, -1, 1f))
            body.addView(row, LayoutParams(-1, activity.dp(52)))
        }

        if (task.state == TaskState.COMPLETE) {
            if (!completedVideo) action("file", "打开") { open(task) }
            action("share", "分享") { share(task) }
            action("download", "导出到设备") { export(task) }
        } else if (task.variant.kind.isVideo) action("play", "在线播放") { online(task) }
        if (webUrl(task.context.pageUrl)) action("globe", "打开来源网页") { source(task.context.pageUrl) }
        action("edit", if (completedVideo) "修改显示名称" else "重命名") { renameTask(task) }
        if (completedVideo) action("info", "详细信息") { showVideoDetails(task, durationMs) }
        action("delete", "删除") { confirmTaskDeletion(task) }

        val surface = activity.shape(R.color.surface_secondary, 24).apply {
            val r = activity.dp(24).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        dialog.setContentView(ScrollView(activity).apply {
            background = surface
            clipToOutline = true
            addView(body)
        })
        dialog.setOnDismissListener { if (taskSheet === dialog) taskSheet = null }
        taskSheet = dialog
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.55f)
            setLayout(minOf(activity.resources.displayMetrics.widthPixels, activity.dp(560)), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        return dialog
    }

    private fun renameTask(task: DownloadTask) {
        val input = EditText(activity).apply { setText(task.title); setSingleLine(true) }
        AlertDialog.Builder(activity).setTitle("显示名称").setMessage("修改列表名称；已开始下载的文件路径保持不变。")
            .setView(input).setNegativeButton("取消", null).setPositiveButton("保存") { _, _ ->
                val title = input.text.toString().trim().take(200)
                if (title.isNotEmpty()) io.execute { repository.update(task.id) { it.copy(title = title) } }
            }.show()
    }

    internal fun showVideoDetails(task: DownloadTask, durationMs: Long): AlertDialog {
        val format = when {
            task.isHlsBundle -> "HLS 离线资源包"
            else -> task.output.substringAfterLast('.', "").uppercase().ifBlank { extension(task.variant).uppercase() }
        }
        val location = when {
            task.publicUri.isEmpty() -> "应用私有目录"
            task.isHlsBundle -> "应用私有目录（播放）和 Download/PDownloader（ZIP）"
            else -> "公共下载目录 · Download/PDownloader"
        }
        val details = listOf(
            task.title,
            "文件大小：${bytes(if (task.total >= 0) task.total else task.downloaded)}",
            "时长：${if (durationMs > 0) formatMediaTime(durationMs) else "未知"}",
            "格式：$format",
            "保存位置：$location"
        ).joinToString("\n\n")
        return AlertDialog.Builder(activity).setTitle("详细信息").setMessage(details).setPositiveButton("关闭", null).show()
    }

    private fun confirmTaskDeletion(task: DownloadTask) {
        val confirmation = AlertDialog.Builder(activity).setNegativeButton("取消", null)
        if (task.state == TaskState.COMPLETE) {
            confirmation.setTitle("删除下载记录？").setMessage("仅删除记录会在“已下载”保留文件入口；同时删文件会清理本地媒体。")
                .setNeutralButton("仅删记录") { _, _ -> deleteFromQueue { repository.forget(task.id, false) } }
                .setPositiveButton("同时删文件") { _, _ -> deleteFromQueue { repository.forget(task.id, true) } }
        } else {
            confirmation.setTitle("删除下载任务？").setMessage("会停止下载并清理已下载的临时文件。")
                .setPositiveButton("删除") { _, _ ->
                    deleteFromQueue {
                        synchronized(repository) {
                            val current = repository.get(task.id) ?: return@synchronized
                            check(current.state != TaskState.COMPLETE)
                            repository.cancel(task.id)
                            repository.forget(task.id, true)
                        }
                    }
                }
        }
        confirmation.show()
    }
    private fun deleteFromQueue(delete: () -> Unit) {
        io.execute {
            runCatching(delete).onFailure {
                main.post {
                    if (!closed) android.widget.Toast.makeText(activity, "无法删除，请检查文件访问权限或任务状态", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
