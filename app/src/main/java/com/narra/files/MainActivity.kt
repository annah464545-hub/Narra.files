package com.narra.files

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity() {

    private enum class Screen { HOME, BROWSE, TRASH, SEARCH, CATEGORY, PANEL }

    private lateinit var prefs: Prefs
    private lateinit var titleView: TextView
    private lateinit var pathBar: LinearLayout
    private lateinit var pathScroll: HorizontalScrollView
    private lateinit var homeView: ScrollView
    private lateinit var homeContent: LinearLayout
    private lateinit var recycler: RecyclerView
    private lateinit var emptyView: TextView
    private lateinit var selectionBar: LinearLayout
    private lateinit var selectionLabel: TextView
    private lateinit var pasteBar: LinearLayout
    private lateinit var adapter: FileAdapter
    private lateinit var panelView: ScrollView
    private lateinit var panelContent: LinearLayout
    private lateinit var drawerScrim: View
    private lateinit var drawerPanel: LinearLayout

    private var screen: Screen = Screen.HOME
    private var currentDir: File? = null
    private var searchQuery: String = ""
    private val selection = linkedSetOf<String>()
    private var clipboard: List<File> = emptyList()
    private var clipboardMove: Boolean = false

    private val workPool = Executors.newSingleThreadExecutor()

    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif")
    private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "avi", "wmv", "flv", "3gp", "m4v", "ts")
    private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac")
    private val DOC_EXTS = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "csv", "odt")
    private val ARCHIVE_EXTS = setOf("zip", "7z", "rar", "tar", "gz", "bz2", "xz", "tgz")

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private class RingView(context: android.content.Context, private val percent: Int) : View(context) {
        private val bgPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            color = 0xFFB0BEC5.toInt()
        }
        private val fgPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            color = 0xFF1565C0.toInt()
            strokeCap = android.graphics.Paint.Cap.ROUND
        }
        private val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
            color = 0xFF1565C0.toInt()
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            val stroke = width / 9f
            bgPaint.strokeWidth = stroke
            fgPaint.strokeWidth = stroke
            val pad = stroke / 2 + 2f
            val rect = android.graphics.RectF(pad, pad, width - pad, height - pad)
            canvas.drawArc(rect, 0f, 360f, false, bgPaint)
            canvas.drawArc(rect, -90f, percent * 3.6f, false, fgPaint)
            textPaint.textSize = width / 3.4f
            canvas.drawText("$percent%", width / 2f, height / 2f + textPaint.textSize / 3f, textPaint)
        }
    }
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    private fun toastLong(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = Prefs(this)
        applyTheme()
        super.onCreate(savedInstanceState)
        buildUi()
        showHome()
    }

    override fun onResume() {
        super.onResume()
        if (screen == Screen.BROWSE) reload()
        if (screen == Screen.HOME) buildHome()
    }

    private fun applyTheme() {
        val mode = when (prefs.themeMode) {
            1 -> AppCompatDelegate.MODE_NIGHT_NO
            2 -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    // ---------- UI 構築 ----------

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setBackgroundColor(0xFF1565C0.toInt())
        }
        titleView = TextView(this).apply {
            text = "Narra Files"
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val drawerBtn = Button(this).apply {
            text = "☰"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            textSize = 18f
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setOnClickListener { openDrawer() }
        }
        topBar.addView(drawerBtn)
        topBar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        fun topBtn(label: String, action: () -> Unit): Button {
            val b = Button(this).apply {
                text = label
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.TRANSPARENT)
                textSize = 13f
                setPadding(dp(6), dp(6), dp(6), dp(6))
                setOnClickListener { action() }
            }
            topBar.addView(b)
            return b
        }
        topBtn("検索") { if (screen == Screen.BROWSE) showSearchDialog() else toast("フォルダを開いてから検索してください") }
        topBtn("表示") { toggleGrid() }
        topBtn("メニュー") { showMainMenu() }
        root.addView(topBar, LinearLayout.LayoutParams(-1, -2))

        pathScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        pathBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        pathScroll.addView(pathBar)
        root.addView(pathScroll, LinearLayout.LayoutParams(-1, -2))

        val content = FrameLayout(this)
        homeContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }
        homeView = ScrollView(this).apply { addView(homeContent) }
        content.addView(homeView, FrameLayout.LayoutParams(-1, -1))

        recycler = RecyclerView(this)
        adapter = FileAdapter(
            onClick = { onItemClick(it) },
            onLongClick = { onItemLongClick(it) }
        )
        recycler.adapter = adapter
        applyLayoutManager()
        content.addView(recycler, FrameLayout.LayoutParams(-1, -1))

        panelContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }
        panelView = ScrollView(this).apply {
            addView(panelContent)
            visibility = View.GONE
        }
        content.addView(panelView, FrameLayout.LayoutParams(-1, -1))

        emptyView = TextView(this).apply {
            text = "項目がありません"
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        content.addView(emptyView, FrameLayout.LayoutParams(-1, -1))
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        selectionBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setBackgroundColor(0xFF37474F.toInt())
            visibility = View.GONE
        }
        selectionLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(dp(6), dp(2), dp(6), dp(4))
        }
        selectionBar.addView(selectionLabel)
        val selRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val selRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun selBtn(row: LinearLayout, label: String, action: () -> Unit) {
            val b = Button(this).apply {
                text = label
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.TRANSPARENT)
                textSize = 13f
                setOnClickListener { action() }
            }
            row.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        }
        selBtn(selRow1, "コピー") { setClipboard(move = false) }
        selBtn(selRow1, "切り取り") { setClipboard(move = true) }
        selBtn(selRow1, "削除") { deleteSelected() }
        selBtn(selRow1, "閉じる") { clearSelection() }
        selBtn(selRow2, "名前変更") { renameSelected() }
        selBtn(selRow2, "圧縮") { zipSelected() }
        selBtn(selRow2, "解凍") { extractSelected() }
        selBtn(selRow2, "共有") { shareSelected() }
        selBtn(selRow2, "詳細") { propertiesSelected() }
        selectionBar.addView(selRow1)
        selectionBar.addView(selRow2)
        root.addView(selectionBar, LinearLayout.LayoutParams(-1, -2))

        pasteBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setBackgroundColor(0xFF1565C0.toInt())
            visibility = View.GONE
        }
        val pasteLabel = TextView(this).apply {
            text = "貼り付け先のフォルダで「貼り付け」を押してください"
            setTextColor(Color.WHITE)
            textSize = 13f
        }
        pasteBar.addView(pasteLabel, LinearLayout.LayoutParams(0, -2, 1f))
        val pasteBtn = Button(this).apply {
            text = "貼り付け"
            setOnClickListener { pasteClipboard() }
        }
        val pasteCancel = Button(this).apply {
            text = "取消"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { clipboard = emptyList(); refreshBars() }
        }
        pasteBar.addView(pasteBtn)
        pasteBar.addView(pasteCancel)
        root.addView(pasteBar, LinearLayout.LayoutParams(-1, -2))

        val outer = FrameLayout(this)
        outer.addView(root, FrameLayout.LayoutParams(-1, -1))
        drawerScrim = View(this).apply {
            setBackgroundColor(0x66000000)
            visibility = View.GONE
            setOnClickListener { closeDrawer() }
        }
        outer.addView(drawerScrim, FrameLayout.LayoutParams(-1, -1))
        drawerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(if (isDarkTheme()) 0xFF1E1E1E.toInt() else Color.WHITE)
            visibility = View.GONE
        }
        val drawerScroll = ScrollView(this).apply { addView(drawerPanel) }
        outer.addView(drawerScroll, FrameLayout.LayoutParams(dp(280), -1))
        buildDrawer()
        setContentView(outer)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun applyLayoutManager() {
        adapter.gridMode = prefs.gridMode
        recycler.layoutManager = if (prefs.gridMode) GridLayoutManager(this, 4) else LinearLayoutManager(this)
    }

    private fun toggleGrid() {
        prefs.gridMode = !prefs.gridMode
        applyLayoutManager()
        adapter.notifyDataSetChanged()
    }

    // ---------- 権限 ----------

    private fun hasStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                intent.data = Uri.parse("package:$packageName")
                startActivity(intent)
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            requestPermissions(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 100
            )
        }
    }

    // ---------- ホーム ----------

    private fun storageRoots(): List<File> {
        val roots = linkedSetOf<File>()
        roots.add(Environment.getExternalStorageDirectory())
        getExternalFilesDirs(null).forEach { dir ->
            if (dir != null) roots.add(File(Util.volumeRootOf(dir.absolutePath)))
        }
        return roots.filter { it.exists() }
    }

    private fun showHome() {
        screen = Screen.HOME
        currentDir = null
        clearSelectionInternal()
        titleView.text = "Narra Files"
        pathScroll.visibility = View.GONE
        homeView.visibility = View.VISIBLE
        recycler.visibility = View.GONE
        panelView.visibility = View.GONE
        emptyView.visibility = View.GONE
        buildHome()
        refreshBars()
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        setPadding(0, dp(14), 0, dp(6))
    }

    private fun homeButton(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setOnClickListener { action() }
    }

    private fun isDarkTheme(): Boolean =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    private fun cardBg(): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(if (isDarkTheme()) 0xFF2A2A2A.toInt() else 0xFFF0F3F8.toInt())
        }

    private fun circleIcon(glyph: String, color: Int, sizeDp: Int): TextView = TextView(this).apply {
        text = glyph
        textSize = (sizeDp / 2.6f)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(color)
        }
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    private fun squareIcon(glyph: String, color: Int, sizeDp: Int): TextView = TextView(this).apply {
        text = glyph
        textSize = (sizeDp / 2.6f)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(color)
        }
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    private fun iconCell(icon: View, label: String, action: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(6), dp(2), dp(6))
            addView(icon)
            addView(TextView(context).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(0, dp(4), 0, 0)
            })
            setOnClickListener { action() }
        }

    private fun buildHome() {
        homeContent.removeAllViews()
        if (!hasStorageAccess()) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(14), dp(14), dp(14))
                setBackgroundColor(0x33FF9800)
            }
            card.addView(TextView(this).apply {
                text = "ファイルへのアクセス許可が必要です"
                textSize = 16f
            })
            card.addView(TextView(this).apply {
                text = "すべてのファイルを表示・操作するために「全ファイルアクセス」の許可が必要です。許可はこのアプリの中だけで使われ、外部へ送信されることはありません。"
                textSize = 13f
                setPadding(0, dp(6), 0, dp(10))
            })
            card.addView(Button(this).apply {
                text = "許可の設定を開く"
                setOnClickListener { requestStorageAccess() }
            })
            homeContent.addView(card)
        }

        // カテゴリ（写真・映画・ドキュメント・音楽・アプリ）
        val catRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cats = listOf(
            Triple("写", "写真", 0xFFF5A623.toInt()),
            Triple("映", "映画", 0xFFB04FD8.toInt()),
            Triple("文", "ドキュメント", 0xFF3E8FE0.toInt()),
            Triple("音", "音楽", 0xFFE0526E.toInt()),
            Triple("ア", "アプリ", 0xFF2BB3A3.toInt())
        )
        cats.forEach { (glyph, label, color) ->
            val cell = iconCell(circleIcon(glyph, color, 52), label) {
                when (label) {
                    "写真" -> openCategory("写真", IMAGE_EXTS)
                    "映画" -> openCategory("映画", VIDEO_EXTS)
                    "ドキュメント" -> openCategory("ドキュメント", DOC_EXTS)
                    "音楽" -> openCategory("音楽", AUDIO_EXTS)
                    else -> showApps()
                }
            }
            catRow.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        homeContent.addView(catRow)

        // ストレージ＋領域分析
        val storageRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        val roots = storageRoots()
        roots.firstOrNull()?.let { root ->
            val stat = try { StatFs(root.absolutePath) } catch (e: Exception) { null }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = cardBg()
                setPadding(dp(12), dp(12), dp(12), dp(12))
                setOnClickListener { openDir(root) }
            }
            if (stat != null) {
                val total = stat.totalBytes
                val free = stat.availableBytes
                val usedPct = if (total > 0) ((total - free) * 100 / total).toInt() else 0
                card.addView(RingView(this, usedPct), LinearLayout.LayoutParams(dp(54), dp(54)))
                val texts = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), 0, 0, 0)
                }
                texts.addView(TextView(this).apply { text = "内部ストレージ"; textSize = 15f })
                texts.addView(TextView(this).apply {
                    text = "${Util.formatSize(total - free)} / ${Util.formatSize(total)}"
                    textSize = 12f
                })
                card.addView(texts)
            }
            storageRow.addView(card, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
        }
        val analyzerCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cardBg()
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { showAnalyzer() }
        }
        analyzerCard.addView(circleIcon("析", 0xFF3E8FE0.toInt(), 48))
        val aTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, 0, 0)
        }
        aTexts.addView(TextView(this).apply { text = "領域分析ツール"; textSize = 15f })
        aTexts.addView(TextView(this).apply { text = "容量の大きいフォルダを確認"; textSize = 12f })
        analyzerCard.addView(aTexts)
        storageRow.addView(analyzerCard, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(6) })
        homeContent.addView(storageRow)

        // SDカード等（2つ目以降のストレージ）
        roots.drop(1).forEach { root ->
            val stat = try { StatFs(root.absolutePath) } catch (e: Exception) { null }
            val info = if (stat != null) "空き ${Util.formatSize(stat.availableBytes)} / ${Util.formatSize(stat.totalBytes)}" else ""
            homeContent.addView(homeButton("SDカード等\n$info") { openDir(root) })
        }

        // ツール
        val toolCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val tools: List<Triple<String, String, () -> Unit>> = listOf(
            Triple("掃", "クリーナー") { showCleaner() },
            Triple("雲", "クラウド") { toast("クラウド連携は今後対応予定です") },
            Triple("圧", "圧縮済み") { openCategory("圧縮済み", ARCHIVE_EXTS) },
            Triple("送", "センダー") { toast("センダー（Wi-Fi送信）は今後対応予定です") },
            Triple("編", "テキストエディタ") { openTextEditorFromMenu() },
            Triple("網", "ネットワーク") { toast("ネットワーク（LAN/FTP）は今後対応予定です") },
            Triple("箱", "ごみ箱") { showTrash() },
            Triple("下", "ダウンロード") { openDir(File(Environment.getExternalStorageDirectory(), "Download")) },
            Triple("P", "PCのファイル") { toast("PC連携は今後対応予定です") },
            Triple("全", "すべてのツール") { showMainMenu() }
        )
        val toolColors = listOf(0xFFB08968, 0xFF2BB3A3, 0xFF5B8DEF, 0xFF66BB6A, 0xFF42A5F5, 0xFF26A69A, 0xFF78909C, 0xFF5B8DEF, 0xFF26A69A, 0xFF90A4AE)
        tools.chunked(5).forEachIndexed { rowIdx, rowTools ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowTools.forEachIndexed { colIdx, (glyph, label, action) ->
                val cell = iconCell(squareIcon(glyph, toolColors[rowIdx * 5 + colIdx].toInt(), 44), label, action)
                row.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
            }
            toolCard.addView(row)
        }
        homeContent.addView(toolCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        // 最近のファイル
        val recentFiles = prefs.recentFiles().map { File(it) }.filter { it.exists() }
        val recentDirs = prefs.recentFolders().map { File(it) }.filter { it.exists() }
        if (recentFiles.isNotEmpty() || recentDirs.isNotEmpty()) {
            homeContent.addView(sectionTitle("最近のファイル"))
            recentFiles.take(6).forEach { f -> homeContent.addView(recentRow(f) { openFile(f) }) }
            recentDirs.take(3).forEach { d -> homeContent.addView(recentRow(d) { openDir(d) }) }
        }

        // よく使うフォルダ
        val internal = Environment.getExternalStorageDirectory()
        val shortcuts = listOf(
            "Download" to "ダウンロード",
            "DCIM" to "カメラ・画像 (DCIM)",
            "Pictures" to "画像 (Pictures)",
            "Movies" to "動画 (Movies)",
            "Music" to "音楽 (Music)",
            "Documents" to "ドキュメント"
        ).map { File(internal, it.first) to it.second }.filter { it.first.exists() }
        if (shortcuts.isNotEmpty()) {
            homeContent.addView(sectionTitle("よく使うフォルダ"))
            shortcuts.forEach { (dir, label) ->
                homeContent.addView(homeButton(label) { openDir(dir) })
            }
        }

        val bookmarks = prefs.bookmarks().map { File(it) }.filter { it.exists() }
        if (bookmarks.isNotEmpty()) {
            homeContent.addView(sectionTitle("ブックマーク"))
            bookmarks.forEach { dir ->
                homeContent.addView(homeButton("★ " + dir.name + "  (" + dir.absolutePath + ")") { openDir(dir) })
            }
        }
    }

    private fun recentRow(f: File, action: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(6), dp(4), dp(6))
            val icon = ImageView(context).apply {
                setImageBitmap(IconFactory.icon(context, f))
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            }
            addView(icon)
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, 0, 0)
            }
            texts.addView(TextView(context).apply {
                text = f.name
                textSize = 14f
                maxLines = 1
            })
            texts.addView(TextView(context).apply {
                text = (f.parentFile?.name ?: "") + "  ·  " + relativeTime(f.lastModified())
                textSize = 12f
            })
            addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            setOnClickListener { action() }
        }

    private fun relativeTime(ts: Long): String {
        val diff = System.currentTimeMillis() - ts
        val min = diff / 60000
        return when {
            min < 1 -> "たった今"
            min < 60 -> "${min}分前"
            min < 60 * 24 -> "${min / 60}時間前"
            else -> "${min / (60 * 24)}日前"
        }
    }

    // ---------- ドロワー（サイドメニュー） ----------

    private fun buildDrawer() {
        drawerPanel.removeAllViews()
        drawerPanel.addView(TextView(this).apply {
            text = "Narra Files"
            textSize = 20f
            setPadding(dp(16), dp(18), dp(16), dp(10))
        })
        fun drawerSection(title: String) {
            drawerPanel.addView(TextView(this).apply {
                text = title
                textSize = 13f
                setPadding(dp(16), dp(14), dp(16), dp(4))
            })
        }
        fun drawerItem(label: String, action: () -> Unit) {
            drawerPanel.addView(TextView(this).apply {
                text = label
                textSize = 15f
                setPadding(dp(20), dp(10), dp(16), dp(10))
                setOnClickListener { closeDrawer(); action() }
            })
        }
        drawerSection("ローカル")
        storageRoots().forEach { root ->
            val label = if (root.absolutePath == Environment.getExternalStorageDirectory().absolutePath) "内部ストレージ" else "SDカード等"
            drawerItem(label) { openDir(root) }
        }
        drawerItem("ダウンロード") { openDir(File(Environment.getExternalStorageDirectory(), "Download")) }
        drawerSection("ライブラリ")
        drawerItem("写真") { openCategory("写真", IMAGE_EXTS) }
        drawerItem("音楽") { openCategory("音楽", AUDIO_EXTS) }
        drawerItem("映画") { openCategory("映画", VIDEO_EXTS) }
        drawerItem("ドキュメント") { openCategory("ドキュメント", DOC_EXTS) }
        drawerItem("アプリ") { showApps() }
        drawerItem("圧縮済み") { openCategory("圧縮済み", ARCHIVE_EXTS) }
        drawerSection("ツール")
        drawerItem("クリーナー") { showCleaner() }
        drawerItem("領域分析ツール") { showAnalyzer() }
        drawerItem("テキストエディタ") { openTextEditorFromMenu() }
        drawerItem("ゴミ箱") { showTrash() }
        drawerSection("その他")
        drawerItem("設定") { showSettings() }
    }

    private fun openDrawer() {
        buildDrawer()
        drawerScrim.visibility = View.VISIBLE
        drawerPanel.visibility = View.VISIBLE
    }

    private fun closeDrawer() {
        drawerScrim.visibility = View.GONE
        drawerPanel.visibility = View.GONE
    }

    private fun openTextEditorFromMenu() {
        val intent = Intent(this, TextEditActivity::class.java)
        if (screen == Screen.BROWSE && currentDir != null) {
            intent.putExtra("dir", currentDir!!.absolutePath)
        }
        startActivity(intent)
    }

    // ---------- カテゴリ・アプリ・分析・クリーナー ----------

    private fun openCategory(title: String, exts: Set<String>) {
        if (!hasStorageAccess()) {
            toastLong("先にファイルへのアクセス許可が必要です")
            requestStorageAccess()
            return
        }
        screen = Screen.CATEGORY
        currentDir = null
        clearSelectionInternal()
        titleView.text = title
        homeView.visibility = View.GONE
        panelView.visibility = View.GONE
        recycler.visibility = View.VISIBLE
        pathScroll.visibility = View.GONE
        val (dialog, update) = showProgress("探しています")
        workPool.execute {
            val results = mutableListOf<File>()
            storageRoots().forEach { root -> scanByExt(root, exts, results, 0) }
            results.sortByDescending { it.lastModified() }
            val capped = results.take(1000)
            runOnUiThread {
                dialog.dismiss()
                adapter.subtitleOf = { f -> "${f.parentFile?.name ?: ""}  ·  ${Util.formatSize(f.length())}" }
                adapter.items = capped
                adapter.notifyDataSetChanged()
                emptyView.text = "見つかりませんでした"
                emptyView.visibility = if (capped.isEmpty()) View.VISIBLE else View.GONE
                refreshBars()
            }
        }
        refreshBars()
    }

    private fun scanByExt(dir: File, exts: Set<String>, out: MutableList<File>, depth: Int) {
        if (depth > 6 || out.size >= 2000) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (out.size >= 2000) return
            val name = child.name
            if (child.isDirectory) {
                if (name.startsWith(".") || name == "Android") continue
                scanByExt(child, exts, out, depth + 1)
            } else if (Util.extOf(child) in exts) {
                out.add(child)
            }
        }
    }

    private fun showPanel(title: String) {
        screen = Screen.PANEL
        currentDir = null
        clearSelectionInternal()
        titleView.text = title
        homeView.visibility = View.GONE
        recycler.visibility = View.GONE
        emptyView.visibility = View.GONE
        pathScroll.visibility = View.GONE
        panelContent.removeAllViews()
        panelView.visibility = View.VISIBLE
        refreshBars()
    }

    private fun showApps() {
        if (!hasStorageAccess()) {
            toastLong("先にファイルへのアクセス許可が必要です")
            requestStorageAccess()
            return
        }
        showPanel("アプリ")
        val (dialog, update) = showProgress("読み込んでいます")
        workPool.execute {
            val pm = packageManager
            val apps = pm.getInstalledApplications(0)
                .filter { (it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0 }
                .sortedBy { pm.getApplicationLabel(it).toString().lowercase() }
            runOnUiThread {
                dialog.dismiss()
                panelContent.addView(TextView(this).apply {
                    text = "${apps.size} 個のアプリ"
                    textSize = 13f
                    setPadding(0, 0, 0, dp(8))
                })
                apps.forEach { app ->
                    val label = pm.getApplicationLabel(app).toString()
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(4), dp(6), dp(4), dp(6))
                    }
                    val iconView = ImageView(this).apply {
                        try { setImageDrawable(pm.getApplicationIcon(app)) } catch (e: Exception) { }
                        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                    }
                    row.addView(iconView)
                    val texts = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(10), 0, 0, 0)
                    }
                    texts.addView(TextView(this).apply { text = label; textSize = 14f; maxLines = 1 })
                    val apkSize = try { File(app.sourceDir).length() } catch (e: Exception) { 0L }
                    texts.addView(TextView(this).apply {
                        text = "${app.packageName}  ·  ${Util.formatSize(apkSize)}"
                        textSize = 12f
                        maxLines = 1
                    })
                    row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
                    row.setOnClickListener { showAppMenu(app, label) }
                    panelContent.addView(row)
                }
            }
        }
    }

    private fun showAppMenu(app: android.content.pm.ApplicationInfo, label: String) {
        AlertDialog.Builder(this)
            .setTitle(label)
            .setItems(arrayOf("開く", "アプリ情報", "APKをバックアップ", "アンインストール")) { _, which ->
                when (which) {
                    0 -> {
                        val intent = packageManager.getLaunchIntentForPackage(app.packageName)
                        if (intent != null) startActivity(intent) else toast("起動できませんでした")
                    }
                    1 -> {
                        val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:${app.packageName}")
                        }
                        startActivity(intent)
                    }
                    2 -> backupApk(app, label)
                    3 -> {
                        val intent = Intent(Intent.ACTION_DELETE).apply {
                            data = Uri.parse("package:${app.packageName}")
                        }
                        startActivity(intent)
                    }
                }
            }
            .show()
    }

    private fun backupApk(app: android.content.pm.ApplicationInfo, label: String) {
        val (dialog, update) = showProgress("バックアップ中")
        workPool.execute {
            val dir = File(Environment.getExternalStorageDirectory(), "Download/NarraBackup")
            dir.mkdirs()
            val dest = Util.uniqueName(dir, label.replace(Regex("[^\w\- ]"), "_") + ".apk")
            val ok = FileOps.copyRaw(File(app.sourceDir), dest, update, java.util.concurrent.atomic.AtomicBoolean(false))
            runOnUiThread {
                dialog.dismiss()
                toastLong(if (ok) "Download/NarraBackup に保存しました" else "バックアップに失敗しました")
            }
        }
    }

    private fun showAnalyzer() {
        if (!hasStorageAccess()) {
            toastLong("先にファイルへのアクセス許可が必要です")
            requestStorageAccess()
            return
        }
        showPanel("領域分析ツール")
        val (dialog, update) = showProgress("計算しています")
        workPool.execute {
            val rows = mutableListOf<Pair<File, Long>>()
            storageRoots().forEach { root ->
                root.listFiles()?.forEach { child ->
                    if (!child.name.startsWith(".")) rows.add(child to FileOps.sizeOf(child))
                }
            }
            rows.sortByDescending { it.second }
            runOnUiThread {
                dialog.dismiss()
                panelContent.addView(TextView(this).apply {
                    text = "容量の大きい順（タップでフォルダを開きます）"
                    textSize = 13f
                    setPadding(0, 0, 0, dp(8))
                })
                rows.take(50).forEach { (f, size) ->
                    val row = recentRow(f) { if (f.isDirectory) openDir(f) else openFile(f) }
                    (row.getChildAt(1) as LinearLayout).addView(TextView(this).apply {
                        text = Util.formatSize(size)
                        textSize = 12f
                    })
                    panelContent.addView(row)
                }
            }
        }
    }

    private fun showCleaner() {
        if (!hasStorageAccess()) {
            toastLong("先にファイルへのアクセス許可が必要です")
            requestStorageAccess()
            return
        }
        showPanel("クリーナー")
        val (dialog, update) = showProgress("調べています")
        workPool.execute {
            val junk = mutableListOf<File>()
            storageRoots().forEach { root -> scanJunk(root, junk, 0) }
            val totalSize = junk.sumOf { FileOps.sizeOf(it) }
            runOnUiThread {
                dialog.dismiss()
                panelContent.addView(TextView(this).apply {
                    text = "不要ファイル候補 ${junk.size} 件（合計 ${Util.formatSize(totalSize)}）\n一時ファイル・ログ・空フォルダ・サムネイルキャッシュが対象です。削除はゴミ箱へ移動します。"
                    textSize = 13f
                    setPadding(0, 0, 0, dp(10))
                })
                if (junk.isNotEmpty()) {
                    panelContent.addView(Button(this).apply {
                        text = "すべてゴミ箱へ移動"
                        setOnClickListener {
                            val (d2, u2) = showProgress("移動中")
                            workPool.execute {
                                var okCount = 0
                                junk.forEach { f -> if (Trash.moveToTrash(this@MainActivity, f, u2)) okCount++ }
                                runOnUiThread {
                                    d2.dismiss()
                                    toast("$okCount 件をゴミ箱へ移動しました")
                                    showCleaner()
                                }
                            }
                        }
                    })
                    junk.take(100).forEach { f ->
                        panelContent.addView(recentRow(f) { if (f.isDirectory) openDir(f) else openFile(f) })
                    }
                }
            }
        }
    }

    private fun scanJunk(dir: File, out: MutableList<File>, depth: Int) {
        if (depth > 5 || out.size >= 500) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (out.size >= 500) return
            val name = child.name
            if (child.isDirectory) {
                if (name == ".thumbnails") {
                    child.listFiles()?.forEach { out.add(it) }
                    continue
                }
                if (name.startsWith(".") || name == "Android") continue
                val inner = child.listFiles()
                if (inner != null && inner.isEmpty()) {
                    out.add(child)
                } else {
                    scanJunk(child, out, depth + 1)
                }
            } else {
                val ext = Util.extOf(child)
                if (ext in setOf("tmp", "log", "bak", "old", "temp") || name.endsWith("~")) out.add(child)
            }
        }
    }

    // ---------- 閲覧 ----------

    private fun openDir(dir: File) {
        if (!hasStorageAccess()) {
            toastLong("先にファイルへのアクセス許可が必要です")
            requestStorageAccess()
            return
        }
        if (!dir.exists() || !dir.isDirectory) {
            toast("フォルダを開けませんでした")
            return
        }
        screen = Screen.BROWSE
        currentDir = dir
        clearSelectionInternal()
        prefs.pushRecent(dir.absolutePath)
        homeView.visibility = View.GONE
        panelView.visibility = View.GONE
        recycler.visibility = View.VISIBLE
        pathScroll.visibility = View.VISIBLE
        reload()
        refreshBars()
    }

    private fun sorted(files: List<File>): List<File> {
        val comparator = when (prefs.sortMode) {
            1 -> compareByDescending<File> { it.lastModified() }
            2 -> compareByDescending<File> { if (it.isDirectory) -1L else it.length() }
            3 -> compareBy<File> { Util.extOf(it) }.thenBy { it.name.lowercase() }
            else -> compareBy<File> { it.name.lowercase() }
        }
        return if (prefs.dirsFirst) {
            files.sortedWith(compareByDescending<File> { it.isDirectory }.then(comparator))
        } else {
            files.sortedWith(comparator)
        }
    }

    private fun reload() {
        val dir = currentDir ?: return
        adapter.titleOf = { it.name }
        adapter.subtitleOf = { f ->
            if (f.isDirectory) {
                val n = f.list()?.size ?: 0
                "$n 項目"
            } else {
                Util.formatSize(f.length())
            } + "  ·  " + Util.formatDate(f.lastModified())
        }
        titleView.text = dir.name.ifEmpty { dir.absolutePath }
        buildPathBar(dir)
        val children = dir.listFiles()
        if (children == null) {
            adapter.items = emptyList()
            adapter.notifyDataSetChanged()
            emptyView.text = "このフォルダは開けませんでした（権限を確認してください）"
            emptyView.visibility = View.VISIBLE
            return
        }
        var list = children.toList()
        if (!prefs.showHidden) list = list.filter { !it.name.startsWith(".") }
        adapter.items = sorted(list)
        adapter.selected = selection.toSet()
        adapter.notifyDataSetChanged()
        emptyView.text = "項目がありません"
        emptyView.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun buildPathBar(dir: File) {
        pathBar.removeAllViews()
        val segments = mutableListOf<File>()
        var cur: File? = dir
        while (cur != null) {
            segments.add(0, cur)
            if (cur.absolutePath == Util.volumeRootOf(cur.absolutePath)) break
            cur = cur.parentFile
        }
        segments.forEachIndexed { index, seg ->
            if (index > 0) {
                pathBar.addView(TextView(this).apply { text = " › " })
            }
            val label = if (seg.absolutePath == Util.volumeRootOf(seg.absolutePath)) "ストレージ" else seg.name
            val b = Button(this).apply {
                text = label
                textSize = 12f
                setPadding(dp(6), dp(2), dp(6), dp(2))
                setOnClickListener { openDir(seg) }
            }
            pathBar.addView(b)
        }
        pathScroll.post { pathScroll.fullScroll(View.FOCUS_RIGHT) }
    }

    private fun onItemClick(file: File) {
        if (selection.isNotEmpty()) {
            toggleSelection(file)
            return
        }
        when (screen) {
            Screen.TRASH -> showTrashItemMenu(file)
            else -> {
                if (file.isDirectory) openDir(file) else openFile(file)
            }
        }
    }

    private fun onItemLongClick(file: File) {
        if (screen == Screen.TRASH) {
            showTrashItemMenu(file)
            return
        }
        toggleSelection(file)
    }

    private fun toggleSelection(file: File) {
        val path = file.absolutePath
        if (selection.contains(path)) selection.remove(path) else selection.add(path)
        adapter.selected = selection.toSet()
        adapter.notifyDataSetChanged()
        refreshBars()
    }

    private fun clearSelectionInternal() {
        selection.clear()
        adapter.selected = emptySet()
    }

    private fun clearSelection() {
        clearSelectionInternal()
        adapter.notifyDataSetChanged()
        refreshBars()
    }

    private fun selectedFiles(): List<File> = selection.map { File(it) }.filter { it.exists() }

    private fun refreshBars() {
        if (selection.isNotEmpty()) {
            selectionBar.visibility = View.VISIBLE
            selectionLabel.text = "${selection.size} 件を選択中"
            pasteBar.visibility = View.GONE
        } else {
            selectionBar.visibility = View.GONE
            pasteBar.visibility = if (clipboard.isNotEmpty() && screen == Screen.BROWSE) View.VISIBLE else View.GONE
        }
    }

    // ---------- ファイルを開く ----------

    private fun uriFor(file: File): Uri =
        FileProvider.getUriForFile(this, "com.narra.files.provider", file)

    private fun openFile(file: File) {
        prefs.pushRecentFile(file.absolutePath)
        when {
            Util.isImage(file) -> {
                val intent = Intent(this, ImageViewerActivity::class.java)
                intent.putExtra("path", file.absolutePath)
                startActivity(intent)
            }
            // 内蔵プレイヤー（ExoPlayer）が再生できない形式は他のアプリに渡す
            Util.extOf(file) in setOf("avi", "wmv", "flv") -> {
                toastLong("この形式は内蔵プレイヤーで再生できないため、他のアプリで開きます")
                openWithOther(file)
            }
            Util.isVideo(file) -> {
                val intent = Intent(this, VideoPlayerActivity::class.java)
                intent.putExtra("path", file.absolutePath)
                startActivity(intent)
            }
            Util.isAudio(file) -> {
                val intent = Intent(this, AudioPlayerActivity::class.java)
                intent.putExtra("path", file.absolutePath)
                startActivity(intent)
            }
            Util.extOf(file) == "pdf" -> {
                val intent = Intent(this, PdfViewerActivity::class.java)
                intent.putExtra("path", file.absolutePath)
                startActivity(intent)
            }
            Util.isText(file) -> {
                AlertDialog.Builder(this)
                    .setTitle(file.name)
                    .setItems(arrayOf("このアプリで編集", "他のアプリで開く")) { _, which ->
                        if (which == 0) {
                            val intent = Intent(this, TextEditActivity::class.java)
                            intent.putExtra("path", file.absolutePath)
                            startActivity(intent)
                        } else {
                            openWithOther(file)
                        }
                    }
                    .show()
            }
            Util.isExtractable(file) -> {
                AlertDialog.Builder(this)
                    .setTitle(file.name)
                    .setItems(arrayOf("ここに解凍する", "他のアプリで開く")) { _, which ->
                        if (which == 0) extractHere(file) else openWithOther(file)
                    }
                    .show()
            }
            else -> openWithOther(file)
        }
    }

    private fun openWithOther(file: File) {
        try {
            val intent = Intent(Intent.ACTION_VIEW)
            intent.setDataAndType(uriFor(file), Util.mimeOf(file))
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(intent, "開くアプリを選択"))
        } catch (e: Exception) {
            toastLong("開けるアプリが見つかりませんでした")
        }
    }

    private fun shareSelected() {
        val files = selectedFiles().filter { it.isFile }
        if (files.isEmpty()) {
            toast("共有できるファイルがありません（フォルダは共有できません）")
            return
        }
        try {
            val uris = ArrayList(files.map { uriFor(it) })
            val intent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply {
                    type = Util.mimeOf(files[0])
                    putExtra(Intent.EXTRA_STREAM, uris[0])
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                }
            }
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(intent, "共有"))
        } catch (e: Exception) {
            toastLong("共有できませんでした")
        }
    }

    // ---------- 操作 ----------

    private fun setClipboard(move: Boolean) {
        val files = selectedFiles()
        if (files.isEmpty()) return
        clipboard = files
        clipboardMove = move
        clearSelection()
        toast(if (move) "切り取りました。貼り付け先で「貼り付け」を押してください" else "コピーしました。貼り付け先で「貼り付け」を押してください")
        refreshBars()
    }

    private fun showProgress(title: String, onCancel: (() -> Unit)? = null): Pair<AlertDialog, (String) -> Unit> {
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
        val msg = TextView(this).apply { text = "準備中…" }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
            addView(msg)
            addView(bar)
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(layout)
            .setCancelable(false)
        if (onCancel != null) {
            builder.setNegativeButton("キャンセル") { _, _ -> onCancel() }
        }
        val dialog = builder.create()
        dialog.show()
        val update: (String) -> Unit = { name -> runOnUiThread { msg.text = name } }
        return dialog to update
    }

    private fun askConflict(dest: File): ConflictAction {
        val latch = CountDownLatch(1)
        var result = ConflictAction.SKIP
        runOnUiThread {
            AlertDialog.Builder(this)
                .setTitle("同じ名前があります")
                .setMessage("「${dest.name}」はすでに存在します。どうしますか？")
                .setPositiveButton("上書き") { _, _ -> result = ConflictAction.OVERWRITE; latch.countDown() }
                .setNegativeButton("スキップ") { _, _ -> result = ConflictAction.SKIP; latch.countDown() }
                .setNeutralButton("別名で保存") { _, _ -> result = ConflictAction.RENAME; latch.countDown() }
                .setCancelable(false)
                .show()
        }
        latch.await()
        return result
    }

    private fun pasteClipboard() {
        val destDir = currentDir ?: return
        if (clipboard.isEmpty()) return
        val sources = clipboard
        val move = clipboardMove
        val cancel = AtomicBoolean(false)
        val (dialog, update) = showProgress(if (move) "移動中" else "コピー中") { cancel.set(true) }
        workPool.execute {
            val failures = FileOps.paste(sources, destDir, move, cancel, update) { dest -> askConflict(dest) }
            runOnUiThread {
                dialog.dismiss()
                clipboard = emptyList()
                reload()
                refreshBars()
                when {
                    cancel.get() -> toast("キャンセルしました")
                    failures.isEmpty() -> toast(if (move) "移動しました" else "コピーしました")
                    else -> toastLong("一部失敗しました: " + failures.take(3).joinToString(", "))
                }
            }
        }
    }

    private fun deleteSelected() {
        val files = selectedFiles()
        if (files.isEmpty()) return
        val doDelete = {
            val cancel = AtomicBoolean(false)
            val (dialog, update) = showProgress("ゴミ箱へ移動中")
            workPool.execute {
                var okCount = 0
                files.forEach { f ->
                    if (!cancel.get() && Trash.moveToTrash(this, f, update)) okCount++
                }
                runOnUiThread {
                    dialog.dismiss()
                    clearSelection()
                    reload()
                    toast("${okCount} 件をゴミ箱へ移動しました")
                }
            }
        }
        if (prefs.confirmDelete) {
            AlertDialog.Builder(this)
                .setTitle("ゴミ箱へ移動")
                .setMessage("${files.size} 件をゴミ箱へ移動しますか？（あとで復元できます）")
                .setPositiveButton("移動する") { _, _ -> doDelete() }
                .setNegativeButton("キャンセル", null)
                .show()
        } else {
            doDelete()
        }
    }

    private fun renameSelected() {
        val files = selectedFiles()
        if (files.size != 1) {
            toast("名前変更は1件だけ選択してください")
            return
        }
        val file = files[0]
        val input = EditText(this).apply {
            setText(file.name)
            setSelection(0, file.name.substringBeforeLast('.', file.name).length)
        }
        AlertDialog.Builder(this)
            .setTitle("名前変更")
            .setView(input)
            .setPositiveButton("変更") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isEmpty() || newName.contains("/")) {
                    toast("使えない名前です")
                    return@setPositiveButton
                }
                val dest = File(file.parentFile, newName)
                if (dest.exists()) {
                    toast("同じ名前がすでにあります")
                    return@setPositiveButton
                }
                if (file.renameTo(dest)) {
                    clearSelection()
                    reload()
                    toast("名前を変更しました")
                } else {
                    toastLong("名前変更に失敗しました")
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun zipSelected() {
        val files = selectedFiles()
        val dir = currentDir ?: return
        if (files.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("圧縮形式")
            .setItems(arrayOf("zip", "7z")) { _, which ->
                val use7z = which == 1
                val ext = if (use7z) ".7z" else ".zip"
                val defaultName = if (files.size == 1) files[0].name.substringBeforeLast('.', files[0].name) + ext else "archive" + ext
                val input = EditText(this).apply { setText(defaultName) }
                AlertDialog.Builder(this)
                    .setTitle(if (use7z) "7z圧縮" else "zip圧縮")
                    .setView(input)
                    .setPositiveButton("圧縮") { _, _ ->
                        var name = input.text.toString().trim()
                        if (name.isEmpty()) name = defaultName
                        if (!name.lowercase().endsWith(ext)) name += ext
                        val zipFile = Util.uniqueName(dir, name)
                        val cancel = AtomicBoolean(false)
                        val (dialog, update) = showProgress("圧縮中") { cancel.set(true) }
                        workPool.execute {
                            val ok = if (use7z) FileOps.zip7z(files, zipFile, cancel, update) else FileOps.zip(files, zipFile, cancel, update)
                            runOnUiThread {
                                dialog.dismiss()
                                clearSelection()
                                reload()
                                toast(if (ok) "圧縮しました: ${zipFile.name}" else "圧縮に失敗しました")
                            }
                        }
                    }
                    .setNegativeButton("キャンセル", null)
                    .show()
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun extractSelected() {
        val files = selectedFiles()
        if (files.size != 1) {
            toast("解凍は1件だけ選択してください")
            return
        }
        val file = files[0]
        if (!Util.isExtractable(file)) {
            toast("この形式は解凍できません（zip / 7z / rar / tar 系に対応）")
            return
        }
        extractHere(file)
    }

    private fun extractHere(file: File) {
        val dir = currentDir ?: file.parentFile ?: return
        var baseName = file.name
        for (suffix in listOf(".tar.gz", ".tar.bz2", ".tar.xz", ".tgz")) {
            if (baseName.lowercase().endsWith(suffix)) {
                baseName = baseName.dropLast(suffix.length)
                break
            }
        }
        if (baseName == file.name) baseName = file.name.substringBeforeLast('.', file.name)
        val destDir = Util.uniqueName(dir, baseName)
        val cancel = AtomicBoolean(false)
        val (dialog, update) = showProgress("解凍中") { cancel.set(true) }
        workPool.execute {
            val ok = FileOps.extract(file, destDir, cancel, update)
            runOnUiThread {
                dialog.dismiss()
                clearSelection()
                reload()
                toast(if (ok) "解凍しました: ${destDir.name}" else "解凍に失敗しました")
            }
        }
    }

    private fun propertiesSelected() {
        val files = selectedFiles()
        if (files.size != 1) {
            toast("プロパティは1件だけ選択してください")
            return
        }
        val file = files[0]
        val (dialog, update) = showProgress("計算中")
        workPool.execute {
            val size = FileOps.sizeOf(file)
            val (fc, dc) = FileOps.countOf(file)
            runOnUiThread {
                dialog.dismiss()
                val sb = StringBuilder()
                sb.append("名前: ").append(file.name).append("\n")
                sb.append("種類: ").append(Util.typeLabel(file)).append("\n")
                sb.append("場所: ").append(file.absolutePath).append("\n")
                sb.append("サイズ: ").append(Util.formatSize(size)).append("\n")
                if (file.isDirectory) sb.append("内容: ファイル $fc 件 / フォルダ $dc 件\n")
                sb.append("更新日時: ").append(Util.formatDate(file.lastModified())).append("\n")
                sb.append("読み取り: ").append(if (file.canRead()) "可" else "不可")
                    .append(" / 書き込み: ").append(if (file.canWrite()) "可" else "不可")
                AlertDialog.Builder(this)
                    .setTitle("プロパティ")
                    .setMessage(sb.toString())
                    .setPositiveButton("閉じる", null)
                    .show()
            }
        }
    }

    // ---------- 検索 ----------

    private fun showSearchDialog() {
        val dir = currentDir ?: return
        val input = EditText(this).apply { hint = "ファイル名の一部" }
        AlertDialog.Builder(this)
            .setTitle("「${dir.name}」の中を検索")
            .setView(input)
            .setPositiveButton("検索") { _, _ ->
                val q = input.text.toString().trim()
                if (q.isNotEmpty()) runSearch(dir, q)
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun runSearch(root: File, query: String) {
        searchQuery = query
        val cancel = AtomicBoolean(false)
        val (dialog, update) = showProgress("検索中") { cancel.set(true) }
        val results = mutableListOf<File>()
        workPool.execute {
            FileOps.search(root, query, prefs.showHidden, cancel) { f ->
                synchronized(results) { results.add(f) }
                update("${results.size} 件見つかりました")
            }
            runOnUiThread {
                dialog.dismiss()
                screen = Screen.SEARCH
                panelView.visibility = View.GONE
                clearSelectionInternal()
                titleView.text = "検索: $query"
                homeView.visibility = View.GONE
                recycler.visibility = View.VISIBLE
                pathScroll.visibility = View.GONE
                adapter.titleOf = { it.name }
                adapter.subtitleOf = { f -> f.absolutePath }
                adapter.items = results.sortedBy { it.name.lowercase() }
                adapter.notifyDataSetChanged()
                emptyView.text = "見つかりませんでした"
                emptyView.visibility = if (results.isEmpty()) View.VISIBLE else View.GONE
                refreshBars()
            }
        }
    }

    // ---------- ゴミ箱 ----------

    private fun showTrash() {
        screen = Screen.TRASH
        currentDir = null
        clearSelectionInternal()
        titleView.text = "ゴミ箱"
        homeView.visibility = View.GONE
        panelView.visibility = View.GONE
        recycler.visibility = View.VISIBLE
        pathScroll.visibility = View.GONE
        reloadTrash()
        refreshBars()
    }

    private fun reloadTrash() {
        val entries = Trash.entries(this)
        val byPath = entries.associateBy { it.trashPath }
        adapter.titleOf = { f -> byPath[f.absolutePath]?.name ?: f.name }
        adapter.subtitleOf = { f ->
            val e = byPath[f.absolutePath]
            when {
                e == null -> Util.formatSize(f.length())
                e.originalPath.isNotEmpty() -> "元の場所: ${e.originalPath}  ·  ${Util.formatSize(e.size)}"
                e.size >= 0 -> "元の場所の記録なし（Downloadへ復元）  ·  ${Util.formatSize(e.size)}"
                else -> "元の場所の記録なし（Downloadへ復元）  ·  フォルダ"
            }
        }
        adapter.items = entries.map { File(it.trashPath) }
        adapter.notifyDataSetChanged()
        emptyView.text = "ゴミ箱は空です"
        emptyView.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showTrashItemMenu(file: File) {
        val entry = Trash.entries(this).firstOrNull { it.trashPath == file.absolutePath } ?: return
        // メッセージと選択肢を併用すると端末によって選択肢が出ないため、ボタンで表示する
        val restoreLabel = if (entry.originalPath.isNotEmpty()) "元の場所に復元" else "Downloadに復元"
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(TextView(context).apply {
                text = if (entry.originalPath.isNotEmpty()) "元の場所: ${entry.originalPath}" else "元の場所の記録がないため、Downloadフォルダに復元します"
                textSize = 14f
            })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(entry.name)
            .setView(layout)
            .setPositiveButton(restoreLabel) { _, _ -> restoreTrashEntry(entry) }
            .setNegativeButton("完全に削除") { _, _ -> confirmDeleteTrashEntry(entry) }
            .setNeutralButton("キャンセル", null)
            .create()
        dialog.show()
    }

    private fun restoreTrashEntry(entry: TrashEntry) {
        val (dialog, update) = showProgress("復元中")
        workPool.execute {
            val result = Trash.restore(this, entry, update)
            runOnUiThread {
                dialog.dismiss()
                reloadTrash()
                toast(
                    when (result) {
                        1 -> "元の場所に復元しました"
                        2 -> "元の場所に戻せなかったため、Downloadフォルダに復元しました"
                        else -> "復元に失敗しました（ファイルが見つからないか、移動できませんでした）"
                    }
                )
            }
        }
    }

    private fun confirmDeleteTrashEntry(entry: TrashEntry) {
        AlertDialog.Builder(this)
            .setTitle("完全に削除")
            .setMessage("「${entry.name}」を完全に削除しますか？この操作は取り消せません。")
            .setPositiveButton("削除する") { _, _ ->
                workPool.execute {
                    val ok = Trash.deletePermanently(this, entry)
                    runOnUiThread {
                        reloadTrash()
                        toast(if (ok) "削除しました" else "削除に失敗しました")
                    }
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    // ---------- メニュー・設定 ----------

    private fun showMainMenu() {
        val items = mutableListOf<String>()
        items.add("ホーム")
        if (screen == Screen.BROWSE) {
            items.add("新規フォルダ")
            items.add("新規ファイル")
            items.add("並び替え")
            val dir = currentDir
            if (dir != null) {
                items.add(if (prefs.isBookmarked(dir.absolutePath)) "ブックマークを外す" else "ブックマークに追加")
            }
        }
        items.add("テキストエディタ")
        items.add("ゴミ箱")
        if (screen == Screen.TRASH) items.add("ゴミ箱を空にする")
        items.add("設定")
        AlertDialog.Builder(this)
            .setTitle("メニュー")
            .setItems(items.toTypedArray()) { _, which ->
                when (items[which]) {
                    "ホーム" -> showHome()
                    "新規フォルダ" -> createNew(folder = true)
                    "新規ファイル" -> createNew(folder = false)
                    "並び替え" -> showSortDialog()
                    "ブックマークに追加" -> {
                        currentDir?.let { prefs.addBookmark(it.absolutePath); toast("ブックマークに追加しました") }
                    }
                    "ブックマークを外す" -> {
                        currentDir?.let { prefs.removeBookmark(it.absolutePath); toast("ブックマークを外しました") }
                    }
                    "テキストエディタ" -> {
                        val intent = android.content.Intent(this, TextEditActivity::class.java)
                        currentDir?.let { intent.putExtra("dir", it.absolutePath) }
                        startActivity(intent)
                    }
                    "ゴミ箱" -> showTrash()
                    "ゴミ箱を空にする" -> {
                        AlertDialog.Builder(this)
                            .setTitle("ゴミ箱を空にする")
                            .setMessage("ゴミ箱の中身をすべて完全に削除しますか？")
                            .setPositiveButton("空にする") { _, _ ->
                                workPool.execute {
                                    val n = Trash.emptyTrash(this)
                                    runOnUiThread { reloadTrash(); toast("${n} 件を削除しました") }
                                }
                            }
                            .setNegativeButton("キャンセル", null)
                            .show()
                    }
                    "設定" -> showSettings()
                }
            }
            .show()
    }

    private fun createNew(folder: Boolean) {
        val dir = currentDir ?: return
        val input = EditText(this).apply { hint = if (folder) "フォルダ名" else "ファイル名（例: memo.txt）" }
        AlertDialog.Builder(this)
            .setTitle(if (folder) "新規フォルダ" else "新規ファイル")
            .setView(input)
            .setPositiveButton("作成") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty() || name.contains("/")) {
                    toast("使えない名前です")
                    return@setPositiveButton
                }
                val target = File(dir, name)
                if (target.exists()) {
                    toast("同じ名前がすでにあります")
                    return@setPositiveButton
                }
                val ok = try {
                    if (folder) target.mkdirs() else target.createNewFile()
                } catch (e: Exception) { false }
                if (ok) {
                    reload()
                    toast("作成しました")
                    if (!folder && Util.isText(target)) openFile(target)
                } else {
                    toastLong("作成に失敗しました")
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun showSortDialog() {
        val labels = arrayOf("名前順", "日付順（新しい順）", "サイズ順（大きい順）", "種類順")
        AlertDialog.Builder(this)
            .setTitle("並び替え")
            .setSingleChoiceItems(labels, prefs.sortMode) { dialog, which ->
                prefs.sortMode = which
                dialog.dismiss()
                if (screen == Screen.BROWSE) reload()
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun showSettings() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val hiddenCb = CheckBox(this).apply {
            text = "隠しファイルを表示する"
            isChecked = prefs.showHidden
        }
        val dirsFirstCb = CheckBox(this).apply {
            text = "フォルダを先に表示する"
            isChecked = prefs.dirsFirst
        }
        val confirmCb = CheckBox(this).apply {
            text = "削除（ゴミ箱へ移動）の前に確認する"
            isChecked = prefs.confirmDelete
        }
        val autoAdvanceCb = CheckBox(this).apply {
            text = "再生が終わったら自動で次のファイルへ進む（動画・音声）"
            isChecked = prefs.autoAdvance
        }
        layout.addView(hiddenCb)
        layout.addView(dirsFirstCb)
        layout.addView(confirmCb)
        layout.addView(autoAdvanceCb)
        layout.addView(TextView(this).apply {
            text = "テーマ"
            setPadding(0, dp(12), 0, dp(4))
        })
        val themeLabels = arrayOf("システムに合わせる", "ライト", "ダーク")
        themeLabels.forEachIndexed { index, label ->
            val b = Button(this).apply {
                text = (if (prefs.themeMode == index) "● " else "○ ") + label
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setOnClickListener {
                    prefs.themeMode = index
                    applyTheme()
                    recreate()
                }
            }
            layout.addView(b)
        }
        AlertDialog.Builder(this)
            .setTitle("設定")
            .setView(layout)
            .setPositiveButton("閉じる") { _, _ ->
                prefs.showHidden = hiddenCb.isChecked
                prefs.dirsFirst = dirsFirstCb.isChecked
                prefs.confirmDelete = confirmCb.isChecked
                prefs.autoAdvance = autoAdvanceCb.isChecked
                if (screen == Screen.BROWSE) reload()
            }
            .show()
    }

    // ---------- 戻る ----------

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            selection.isNotEmpty() -> clearSelection()
            screen == Screen.BROWSE -> {
                val dir = currentDir
                val rootPath = dir?.let { Util.volumeRootOf(it.absolutePath) }
                if (dir != null && dir.absolutePath != rootPath && dir.parentFile != null) {
                    openDir(dir.parentFile!!)
                } else {
                    showHome()
                }
            }
            drawerPanel.visibility == View.VISIBLE -> closeDrawer()
            screen == Screen.TRASH || screen == Screen.SEARCH || screen == Screen.CATEGORY || screen == Screen.PANEL -> showHome()
            else -> {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            }
        }
    }
}
