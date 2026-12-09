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

    private enum class Screen { HOME, BROWSE, TRASH, SEARCH }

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

    private var screen: Screen = Screen.HOME
    private var currentDir: File? = null
    private var searchQuery: String = ""
    private val selection = linkedSetOf<String>()
    private var clipboard: List<File> = emptyList()
    private var clipboardMove: Boolean = false

    private val workPool = Executors.newSingleThreadExecutor()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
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

        setContentView(root)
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

        homeContent.addView(sectionTitle("ストレージ"))
        storageRoots().forEach { root ->
            val stat = try { StatFs(root.absolutePath) } catch (e: Exception) { null }
            val info = if (stat != null) {
                val total = stat.totalBytes
                val free = stat.availableBytes
                val usedPct = if (total > 0) ((total - free) * 100 / total) else 0
                "空き ${Util.formatSize(free)} / ${Util.formatSize(total)}（使用 $usedPct%）"
            } else ""
            val label = if (root.absolutePath == Environment.getExternalStorageDirectory().absolutePath) "内部ストレージ" else "SDカード等"
            homeContent.addView(homeButton("$label\n$info") { openDir(root) })
        }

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

        val recent = prefs.recentFolders().map { File(it) }.filter { it.exists() }
        if (recent.isNotEmpty()) {
            homeContent.addView(sectionTitle("最近使ったフォルダ"))
            recent.forEach { dir ->
                homeContent.addView(homeButton(dir.name + "  (" + dir.absolutePath + ")") { openDir(dir) })
            }
        }

        homeContent.addView(sectionTitle("その他"))
        val trashCount = Trash.entries(this).size
        homeContent.addView(homeButton("ゴミ箱（$trashCount 件）") { showTrash() })
        homeContent.addView(homeButton("設定") { showSettings() })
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
            screen == Screen.TRASH || screen == Screen.SEARCH -> showHome()
            else -> {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            }
        }
    }
}
