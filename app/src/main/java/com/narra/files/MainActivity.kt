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
import android.graphics.Bitmap
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.text.InputType
import android.view.Gravity
import android.view.inputmethod.EditorInfo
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
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.gms.auth.api.identity.Identity
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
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
    private lateinit var drawerScroll: ScrollView
    private lateinit var tabBar: LinearLayout
    private lateinit var tabScroll: HorizontalScrollView
    private val tabs = mutableListOf<String?>()
    private var activeTab: Int = 0

    companion object {
        private const val NETWORK_TAB = "@network"
        private const val CLOUD_TAB = "@cloud"
        private val CLOUD_TYPES = setOf("drive", "dropbox", "onedrive")

        // アプリ全体の前面/背面を数える監視（ビューアやエディタを開いても自動待機を止めないため）。
        // MainActivity単体のonStopで止めると、画像ビューア等を開いただけで受信待機が落ちていた。
        private var lifecycleRegistered = false
        // 数ではなく集合で持つ（監視登録より前に始まった画面の停止で数がずれないように）
        private val startedActivities = mutableSetOf<android.app.Activity>()
        private val lifecycleCallbacks = object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: android.app.Activity) {
                val wasEmpty = startedActivities.isEmpty()
                startedActivities.add(activity)
                if (wasEmpty) {
                    FileServerService.appForeground = true
                    FileServerService.ensureAutoStarted(activity)
                }
            }
            override fun onActivityStopped(activity: android.app.Activity) {
                startedActivities.remove(activity)
                if (startedActivities.isEmpty()) {
                    FileServerService.appForeground = false
                    FileServerService.stopAutoIfIdle(activity)
                }
            }
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: Bundle?) { }
            override fun onActivityResumed(activity: android.app.Activity) { }
            override fun onActivityPaused(activity: android.app.Activity) { }
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: Bundle) { }
            override fun onActivityDestroyed(activity: android.app.Activity) { startedActivities.remove(activity) }
        }

        private fun registerLifecycleWatcher(activity: android.app.Activity) {
            if (lifecycleRegistered) return
            lifecycleRegistered = true
            (activity.applicationContext as android.app.Application)
                .registerActivityLifecycleCallbacks(lifecycleCallbacks)
        }
    }
    private var appsFilterRender: ((String) -> Unit)? = null
    // Google Drive認可（同意画面が必要な場合に使う）
    private var pendingDriveAuth: ((String) -> Unit)? = null
    private val driveAuthLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val callback = pendingDriveAuth
        pendingDriveAuth = null
        if (result.resultCode == android.app.Activity.RESULT_OK && result.data != null) {
            try {
                val authResult = Identity.getAuthorizationClient(this)
                    .getAuthorizationResultFromIntent(result.data!!)
                val token = authResult.accessToken
                if (token != null) {
                    DriveSession.accessToken = token
                    callback?.invoke(token)
                } else {
                    toastLong("Google Driveの認可が完了しませんでした")
                }
            } catch (e: Exception) {
                toastLong("Google Driveの認可に失敗しました： ${e.message ?: e.javaClass.simpleName}")
            }
        } else {
            toastLong("Google Driveの認可がキャンセルされました")
        }
    }
    private var remoteClient: RemoteClient? = null
    private var remoteConn: Conn? = null
    private var remotePath: String = ""
    private var remoteEntries: List<RemoteEntry> = emptyList()
    // ネットワークタブを離れて戻ったときに、LAN検索結果を再表示するための保持
    private var lanFound: List<FoundService> = emptyList()
    private var lanScanned: Boolean = false
    // 最後にローカルで開いていたフォルダ（ネットワークからのダウンロード先などに使う）
    private var lastLocalDir: File? = null

    private var screen: Screen = Screen.HOME
    private var currentDir: File? = null
    private var searchQuery: String = ""
    private val selection = linkedSetOf<String>()
    private var clipboard: List<File> = emptyList()
    private var clipboardMove: Boolean = false
    private var categoryTitle: String = ""
    private var categoryExts: Set<String> = emptySet()
    private var categoryGen: Int = 0
    private var categoryCancel: AtomicBoolean? = null
    private var panelKind: String = ""
    private var panelGen: Int = 0
    private var panelLoading: Boolean = false
    private var panelDirty: Boolean = false
    // 特殊タブから「戻る」で帰る先（直前に使っていたフォルダ／ホームのタブ）
    private var prevLocalTab: Int = -1
    // タブへ戻ったときに即表示するための保持（表示後に裏で最新化する）
    private val categoryCache = mutableMapOf<String, Triple<List<File>, Int, Long>>()
    private var analyzerCache: List<Pair<File, Long>>? = null
    private var cleanerCache: Pair<List<File>, Long>? = null
    private var appsCache: List<AppRow>? = null
    private var appsFilter: String = ""

    private data class AppRow(
        val app: android.content.pm.ApplicationInfo,
        val label: String,
        val icon: android.graphics.drawable.Drawable?,
        val size: Long,
        val version: String
    )

    private val workPool = Executors.newSingleThreadExecutor()

    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif")
    private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "avi", "wmv", "flv", "3gp", "m4v", "ts")
    private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac")
    private val DOC_EXTS = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "csv", "odt")
    private val ARCHIVE_EXTS = setOf("zip", "7z", "rar", "tar", "gz", "bz2", "xz", "tgz")

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // タップしたことが分かる波紋（押しても反応しないように見えるのを防ぐ）
    private fun selectableBg(): android.graphics.drawable.Drawable? {
        val tv = android.util.TypedValue()
        return if (theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) {
            getDrawable(tv.resourceId)
        } else null
    }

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
        registerLifecycleWatcher(this)
        prefs = Prefs(this)
        CloudSession.appContext = applicationContext
        applyTheme()
        super.onCreate(savedInstanceState)
        buildUi()
        initTabs()
        val savedScreen = savedInstanceState?.getString("screen") ?: ""
        when (savedScreen) {
            "BROWSE" -> {
                val dir = File(savedInstanceState?.getString("dir") ?: "")
                if (dir.isDirectory) openDir(dir) else showHome()
            }
            "CATEGORY" -> {
                val exts = (savedInstanceState?.getString("catExts") ?: "").split(",").filter { it.isNotEmpty() }.toSet()
                val savedSns = savedInstanceState?.getString("snsPkg")
                when {
                    exts.isNotEmpty() -> openSpecialTab("@cat:" + (savedInstanceState?.getString("catTitle") ?: "カテゴリ"))
                    savedSns != null -> {
                        setSnsDetail(savedSns)
                        openSpecialTab("@sns")
                    }
                    else -> showHome()
                }
            }
            "PANEL" -> when (savedInstanceState?.getString("panelKind")) {
                "apps" -> openSpecialTab("@apps")
                "analyzer" -> openSpecialTab("@analyzer")
                "cleaner" -> openSpecialTab("@cleaner")
                "bookmarks" -> openSpecialTab("@bookmarks")
                "recents" -> openSpecialTab("@recents")
                "sns" -> openSpecialTab("@sns")
                "cloud" -> openSpecialTab(CLOUD_TAB)
                "remote" -> if (savedInstanceState?.getString("remoteType") == "cloud") openSpecialTab(CLOUD_TAB) else openNetworkTab()
                "network", "lan" -> openNetworkTab()
                else -> showHome()
            }
            "TRASH" -> openSpecialTab("@trash")
            else -> restoreActiveTab()
        }
        handleOAuthIntent(intent)
    }

    private fun startAutoReceive() {
        if (prefs.receiveMode == 2 || FileServerService.running) return
        if (prefs.receiveMode == 0 && FileServerService.autoSuppressed) return
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2001)
            }
        } catch (e: Exception) { }
        FileServerService.ensureAutoStarted(this)
    }

    private fun openDirInTab(dir: File) {
        val path = dir.absolutePath
        val idx = tabs.indexOf(path)
        if (idx >= 0) {
            switchTab(idx)
            return
        }
        if (isSpecialTab(tabs.getOrNull(activeTab))) {
            newTab(path)
        } else {
            openDir(dir)
        }
    }

    private fun handleOpenDirExtra(intent: Intent?) {
        val path = intent?.getStringExtra("open_dir") ?: return
        // 一度開いたら消す（消さないと、画面に戻るたびに保存先フォルダへ引き戻される）
        intent.removeExtra("open_dir")
        val dir = File(path)
        if (dir.isDirectory) openDirInTab(dir)
    }

    override fun onResume() {
        super.onResume()
        startAutoReceive()
        handleOpenDirExtra(intent)
        pendingWatchHandler.removeCallbacks(pendingWatch)
        pendingWatchHandler.post(pendingWatch)
        runTrashAutoDelete()
        when (screen) {
            Screen.BROWSE -> reload()
            Screen.HOME -> buildHome()
            Screen.CATEGORY, Screen.SEARCH -> refreshAfterListOp()
            Screen.PANEL -> {
                // 読み込み中は二重に走らせない。外部画面から戻って内容が古くなったときだけ読み直す
                if (!panelLoading && panelDirty) {
                    when (panelKind) {
                        "apps" -> showApps()
                        "analyzer" -> showAnalyzer()
                        "cleaner" -> showCleaner()
                        "bookmarks" -> showBookmarks()
                        "recents" -> showRecents()
                        else -> { }
                    }
                }
            }
            else -> { }
        }
    }

    override fun onPause() {
        pendingWatchHandler.removeCallbacks(pendingWatch)
        super.onPause()
    }

    // 自動待機の停止はアプリ全体の背面化で判断する（lifecycleCallbacks）。
    // ここで止めるとビューア等を開いただけで受信待機が落ちるため、onStopでは止めない。

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("show_receive", false) && FileServerService.running && !receiveDialogShowing) {
            dismissedPendingId = "" // 通知タップは明示的な再表示
            showServerQr()
        }
        handleOpenDirExtra(intent)
        handleOAuthIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("screen", screen.name)
        outState.putString("dir", currentDir?.absolutePath ?: "")
        outState.putString("catTitle", categoryTitle)
        outState.putString("snsPkg", snsDetailPkg)
        outState.putString("catExts", categoryExts.joinToString(","))
        outState.putString("panelKind", panelKind)
        outState.putString("remoteType", if (remoteConn?.isCloudConn() == true) "cloud" else "network")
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
            text = "Narra.Files"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val drawerBtn = Button(this).apply {
            text = "☰"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            textSize = 17f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(6), dp(2), dp(6), dp(2))
            setOnClickListener { openDrawer() }
        }
        topBar.addView(drawerBtn)
        topBar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        fun topIconBtn(type: String, desc: String, action: () -> Unit) {
            val b = FrameLayout(this).apply {
                contentDescription = desc
                background = selectableBg()
                isClickable = true
                isFocusable = true
                setOnClickListener { action() }
                addView(PictoView(context, type), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            }
            topBar.addView(b, LinearLayout.LayoutParams(dp(42), dp(40)))
        }
        topIconBtn("search", "検索") { showScopedSearch() }
        topIconBtn("apps", "表示切り替え") { showViewMenu() }
        root.addView(topBar, LinearLayout.LayoutParams(-1, -2))

        tabScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        tabScroll.addView(tabBar)
        root.addView(tabScroll, LinearLayout.LayoutParams(-1, -2))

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
        adapter.showOriginBadge = prefs.snsBadge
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
        fun selBtn(row: LinearLayout, glyph: String, label: String, action: () -> Unit) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(2), dp(6), dp(2), dp(6))
                background = selectableBg()
                isClickable = true
                isFocusable = true
                addView(PictoView(context, glyph), LinearLayout.LayoutParams(dp(26), dp(26)))
                addView(TextView(context).apply {
                    text = label
                    textSize = 11f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setPadding(0, dp(3), 0, 0)
                })
                setOnClickListener { action() }
            }
            row.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        selBtn(selRow1, "copy", "コピー") { setClipboard(move = false) }
        selBtn(selRow1, "cut", "切り取り") { setClipboard(move = true) }
        selBtn(selRow1, "trash", "削除") { deleteSelected() }
        selBtn(selRow1, "eyeoff", "隠す") { hideSelected() }
        selBtn(selRow1, "close", "閉じる") { clearSelection() }
        selBtn(selRow2, "pencil", "名前変更") { renameSelected() }
        selBtn(selRow2, "zip", "圧縮") { zipSelected() }
        selBtn(selRow2, "unzip", "解凍") { extractSelected() }
        selBtn(selRow2, "sns", "共有") { shareSelected() }
        selBtn(selRow2, "send", "送信") { sendSelectedToNearby() }
        selBtn(selRow2, "info", "詳細") { propertiesSelected() }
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
        drawerScroll = ScrollView(this).apply {
            addView(drawerPanel)
            visibility = View.GONE
            // パネルの余白部分をタップしたら閉じる
            setOnClickListener { closeDrawer() }
        }
        outer.addView(drawerScroll, FrameLayout.LayoutParams(dp(280), -1))
        ViewCompat.setOnApplyWindowInsetsListener(drawerScroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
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

    // ---------- タブ ----------

    private fun initTabs() {
        tabs.clear()
        prefs.tabPaths().forEach { tabs.add(it.ifEmpty { null }) }
        if (tabs.isEmpty()) tabs.add(null)
        activeTab = prefs.activeTab().coerceIn(0, tabs.size - 1)
        if (!isSpecialTab(tabs[activeTab])) prevLocalTab = activeTab
        // 再起動後もSNSタブは開いていたSNS（例：SNS › LINE）に戻る
        snsDetailPkg = prefs.snsDetail.ifEmpty { null }?.let { OriginBadge.canonicalSns(it) }
        renderTabs()
    }

    private fun isSpecialTab(path: String?): Boolean = path != null && path.startsWith("@")

    private fun tabLabel(path: String?): String = when {
        path == null -> "ホーム"
        path == NETWORK_TAB -> "ネットワーク"
        path == CLOUD_TAB -> "クラウド"
        path == "@trash" -> "ゴミ箱"
        path == "@apps" -> "アプリ"
        path == "@analyzer" -> "領域分析"
        path == "@cleaner" -> "クリーナー"
        path == "@bookmarks" -> "ブックマーク"
        path == "@recents" -> "最近のファイル"
        path == "@sns" -> "SNS"
        path.startsWith("@sns:") -> OriginBadge.snsName(path.removePrefix("@sns:"))
        path.startsWith("@cat:") -> path.removePrefix("@cat:")
        else -> File(path).name.ifEmpty { path }
    }

    private fun extsForCategory(title: String): Set<String> = when (title) {
        "画像", "写真" -> IMAGE_EXTS
        "映像", "映画" -> VIDEO_EXTS
        "ドキュメント" -> DOC_EXTS
        "音声", "音楽" -> AUDIO_EXTS
        "圧縮済み" -> ARCHIVE_EXTS
        else -> emptySet()
    }

    private fun openSpecialTab(sentinel: String) {
        val idx = tabs.indexOf(sentinel)
        if (idx >= 0) {
            switchTab(idx)
            return
        }
        tabs.add(sentinel)
        activeTab = tabs.size - 1
        persistTabs()
        renderTabs()
        showTabContent(sentinel)
    }

    private fun showTabContent(path: String?) {
        when {
            path == "@trash" -> { showTrash(); return }
            path == "@apps" -> { showApps(); return }
            path == "@analyzer" -> { showAnalyzer(); return }
            path == "@cleaner" -> { showCleaner(); return }
            path == "@bookmarks" -> { showBookmarks(); return }
            path == "@recents" -> { showRecents(); return }
            path == "@sns" -> {
                val detail = snsDetailPkg
                if (detail != null) openSnsFiles(detail) else showSnsList()
                return
            }
            path != null && path.startsWith("@sns:") -> {
                // 旧形式のSNS別タブは「SNS」タブ内の表示に寄せる
                setSnsDetail(OriginBadge.canonicalSns(path.removePrefix("@sns:")))
                if (activeTab in tabs.indices) {
                    tabs[activeTab] = "@sns"
                    var i = 0
                    while (i < tabs.size) {
                        if (i != activeTab && tabs[i] == "@sns") {
                            tabs.removeAt(i)
                            if (i < activeTab) activeTab--
                        } else i++
                    }
                    persistTabs()
                    renderTabs()
                }
                openSnsFiles(snsDetailPkg!!)
                return
            }
            path != null && path.startsWith("@cat:") -> {
                val title = path.removePrefix("@cat:")
                val exts = extsForCategory(title)
                if (exts.isNotEmpty()) openCategory(title, exts) else showHome()
                return
            }
        }
        if (path == CLOUD_TAB) {
            if (remoteClient != null && remoteConn?.isCloudConn() == true) {
                panelKind = "remote"
                showPanel(remoteConn?.name ?: "クラウド")
                renderRemote()
            } else showCloud()
            return
        }
        if (path == NETWORK_TAB) {
            // ネットワークタブに戻ったときは、離れる前の状態（リモート閲覧中／LAN検索結果）を復元する
            when {
                remoteClient != null && remoteConn?.isCloudConn() != true -> {
                    panelKind = "remote"
                    showPanel(remoteConn?.name ?: "ネットワーク")
                    renderRemote()
                }
                panelKind == "lan" && lanScanned -> {
                    showPanel("LAN検索の結果")
                    if (lanFound.isEmpty()) renderLanEmpty() else renderLanResults(lanFound)
                }
                else -> showNetwork()
            }
            return
        }
        val dir = path?.let { File(it) }
        if (dir != null && dir.isDirectory && hasStorageAccess()) openDir(dir) else showHome()
    }

    // そのタブの最上位の画面を表示しているか（戻るでタブを離れる判定に使う）
    private fun isTabTopScreen(path: String?): Boolean = when {
        path == NETWORK_TAB -> screen == Screen.PANEL && panelKind == "network"
        path == CLOUD_TAB -> screen == Screen.PANEL && panelKind == "cloud"
        path == "@trash" -> screen == Screen.TRASH
        path == "@apps" -> screen == Screen.PANEL && panelKind == "apps"
        path == "@analyzer" -> screen == Screen.PANEL && panelKind == "analyzer"
        path == "@cleaner" -> screen == Screen.PANEL && panelKind == "cleaner"
        path == "@bookmarks" -> screen == Screen.PANEL && panelKind == "bookmarks"
        path == "@recents" -> screen == Screen.PANEL && panelKind == "recents"
        path != null && path.startsWith("@cat:") -> screen == Screen.CATEGORY
        path == "@sns" -> (screen == Screen.PANEL && panelKind == "sns") ||
            (screen == Screen.CATEGORY && snsDetailPkg != null)
        path != null && path.startsWith("@sns:") -> (screen == Screen.PANEL && panelKind == "sns") ||
            (screen == Screen.CATEGORY && snsDetailPkg != null)
        else -> false
    }

    private fun restoreActiveTab(forBack: Boolean = false) {
        val path = tabs.getOrNull(activeTab)
        // SNS別の表示から戻るときは、同じタブ内のSNS一覧へ帰る（フォルダの親へ戻るのと同じ）
        if (forBack && (path == "@sns" || (path != null && path.startsWith("@sns:"))) && snsDetailPkg != null) {
            showSnsList()
            return
        }
        // そのタブの最上位の画面から戻るときだけ、別のタブへ移る（同じ表示に戻り続けないため）。
        // 検索など別の画面から戻るときは、アクティブなタブの表示に戻る。
        if (isSpecialTab(path) && forBack && isTabTopScreen(path)) {
            // 直前に使っていたフォルダ／ホームのタブへ帰る（無ければ先頭の通常タブ）
            val idx = if (prevLocalTab in tabs.indices && !isSpecialTab(tabs[prevLocalTab])) prevLocalTab
            else tabs.indexOfFirst { !isSpecialTab(it) }
            if (idx >= 0) {
                switchTab(idx)
                return
            }
            @Suppress("DEPRECATION")
            super.onBackPressed()
            return
        }
        showTabContent(path)
    }

    // ローカル側の作業フォルダ。ネットワークタブ表示中は「最後に開いていたフォルダ」を使う
    private fun localStartDir(): File {
        lastLocalDir?.takeIf { it.isDirectory }?.let { return it }
        tabs.firstOrNull { it != null && !isSpecialTab(it) }?.let { File(it) }?.takeIf { it.isDirectory }?.let { return it }
        return File(Environment.getExternalStorageDirectory(), "Download")
    }

    private fun openNetworkTab() = openSpecialTab(NETWORK_TAB)

    private fun persistTabs() {
        if (activeTab in tabs.indices && !isSpecialTab(tabs[activeTab])) prevLocalTab = activeTab
        prefs.saveTabs(tabs.map { it ?: "" }, activeTab)
    }

    private fun setActiveTabPath(path: String?) {
        if (tabs.isEmpty()) return
        if (isSpecialTab(tabs[activeTab]) && path != tabs[activeTab]) {
            // 特殊タブ（ネットワーク・ゴミ箱・カテゴリ等）はフォルダ表示に変えない。同じ場所のタブがあればそこへ移り、
            // なければ新しいタブで開く（既存のフォルダタブの場所を上書きしないため）
            val existing = tabs.indexOf(path)
            if (existing >= 0) {
                activeTab = existing
            } else {
                tabs.add(path)
                activeTab = tabs.size - 1
            }
            persistTabs()
            renderTabs()
            return
        }
        if (tabs[activeTab] != path) {
            tabs[activeTab] = path
            persistTabs()
            renderTabs()
        }
    }

    private fun renderTabs() {
        tabBar.removeAllViews()
        var activeChip: View? = null
        tabs.forEachIndexed { i, path ->
            val active = i == activeTab
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(if (active) 0xFF1565C0.toInt() else if (isDarkTheme()) 0xFF37474F.toInt() else 0xFFE3EAF2.toInt())
                }
                setPadding(dp(12), dp(5), dp(6), dp(5))
            }
            chip.addView(TextView(this).apply {
                text = tabLabel(path)
                textSize = 13f
                maxLines = 1
                maxWidth = dp(140)
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(if (active) Color.WHITE else if (isDarkTheme()) Color.WHITE else Color.BLACK)
            })
            if (tabs.size > 1) {
                chip.addView(TextView(this).apply {
                    text = "×"
                    textSize = 16f
                    gravity = Gravity.CENTER
                    minWidth = dp(36)
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                    setTextColor(if (active) Color.WHITE else if (isDarkTheme()) Color.WHITE else Color.BLACK)
                    setOnClickListener { closeTab(i) }
                })
            }
            chip.setOnClickListener { switchTab(i) }
            if (active) activeChip = chip
            tabBar.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6) })
        }
        // アクティブなタブが画面外に隠れないよう、タブバーをそこまでスクロールする
        val target = activeChip
        if (target != null) {
            tabScroll.post { tabScroll.smoothScrollTo(target.left - dp(12), 0) }
        }
        val addBtn = TextView(this).apply {
            text = "＋"
            textSize = 17f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(2), dp(10), dp(4))
            background = selectableBg()
            setOnClickListener { newTab(null) }
        }
        tabBar.addView(addBtn)
    }

    private fun switchTab(index: Int) {
        if (index !in tabs.indices) return
        // すでにそのタブの内容を表示しているなら読み直さない。
        // 表示中の画面とタブの内容が食い違うとき（画面回転直後など）は、必ず表示し直す
        if (index == activeTab) {
            val path = tabs[index]
            val showing = when {
                path == NETWORK_TAB -> screen == Screen.PANEL &&
                    (panelKind == "network" || panelKind == "lan" ||
                        (panelKind == "remote" && remoteConn?.isCloudConn() != true))
                path == CLOUD_TAB -> screen == Screen.PANEL &&
                    (panelKind == "cloud" ||
                        (panelKind == "remote" && remoteConn?.isCloudConn() == true))
                isSpecialTab(path) -> isTabTopScreen(path)
                path == null -> screen == Screen.HOME
                else -> screen == Screen.BROWSE && currentDir?.absolutePath == path
            }
            if (showing) return
        }
        activeTab = index
        persistTabs()
        renderTabs()
        showTabContent(tabs[index])
    }

    private fun newTab(path: String?) {
        tabs.add(path)
        activeTab = tabs.size - 1
        persistTabs()
        renderTabs()
        showTabContent(path)
    }

    private fun closeTab(index: Int) {
        if (tabs.size <= 1 || index !in tabs.indices) return
        val wasActive = index == activeTab
        // SNSタブを閉じたら、開いていたSNSの表示もリセットする（次に開くときは一覧から）
        if (tabs[index] == "@sns" || tabs[index]?.startsWith("@sns:") == true) setSnsDetail(null)
        // ネットワークタブを閉じたら、接続中のリモートも切断する
        if (tabs[index] == CLOUD_TAB && remoteConn?.isCloudConn() == true) {
            closeRemote()
            if (panelKind == "remote") panelKind = "cloud"
        }
        if (tabs[index] == NETWORK_TAB) {
            if (remoteConn?.isCloudConn() != true) closeRemote()
            lanFound = emptyList()
            lanScanned = false
            if ((panelKind == "remote" && remoteConn?.isCloudConn() != true) || panelKind == "lan") panelKind = "network"
        }
        tabs.removeAt(index)
        // 閉じたタブより後ろのタブは番号が1つずれるので、アクティブも合わせてずらす
        if (index < activeTab) activeTab--
        if (index == prevLocalTab) prevLocalTab = -1 else if (index < prevLocalTab) prevLocalTab--
        if (activeTab >= tabs.size) activeTab = tabs.size - 1
        persistTabs()
        renderTabs()
        // アクティブなタブを閉じたときだけ、残ったアクティブタブの表示に切り替える
        if (wasActive) {
            showTabContent(tabs[activeTab])
        }
    }

    private fun showViewMenu() {
        val gridLabel = if (prefs.gridMode) "リスト表示にする" else "グリッド表示にする"
        val hiddenLabel = if (prefs.showHidden) "隠しファイルを隠す" else "隠しファイルを表示する"
        AlertDialog.Builder(this)
            .setTitle("表示")
            .setItems(arrayOf(gridLabel, "並び替え", hiddenLabel)) { _, which ->
                when (which) {
                    0 -> {
                        toggleGrid()
                        toast(if (prefs.gridMode) "グリッド表示にしました" else "リスト表示にしました")
                    }
                    1 -> showSortDialog()
                    2 -> {
                        prefs.showHidden = !prefs.showHidden
                        // カテゴリの保持分は古い表示条件のままなので捨てる（次に開いたとき探し直す）
                        categoryCache.clear()
                        if (screen == Screen.BROWSE) reload()
                        toast(if (prefs.showHidden) "隠しファイルを表示します" else "隠しファイルを隠します")
                    }
                }
            }
            .show()
    }

    private fun showHome() {
        screen = Screen.HOME
        currentDir = null
        setActiveTabPath(null)
        clearSelectionInternal()
        titleView.text = "Narra.Files"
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

    private fun isDarkTheme(): Boolean =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    private fun cardBg(): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(if (isDarkTheme()) 0xFF2A2A2A.toInt() else 0xFFF0F3F8.toInt())
        }

    private class PictoView(context: android.content.Context, private val type: String) : View(context) {
        private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = android.graphics.Paint.Style.FILL
        }
        private val stroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = android.graphics.Paint.Style.STROKE
            strokeCap = android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val u = w / 100f
            stroke.strokeWidth = 7f * u
            fun path(block: android.graphics.Path.() -> Unit): android.graphics.Path =
                android.graphics.Path().apply(block)
            when (type) {
                "photo" -> {
                    canvas.drawCircle(68f * u, 32f * u, 11f * u, fill)
                    canvas.drawPath(path {
                        moveTo(12f * u, 82f * u); lineTo(42f * u, 46f * u); lineTo(60f * u, 66f * u)
                        lineTo(72f * u, 54f * u); lineTo(90f * u, 82f * u); close()
                    }, fill)
                }
                "film" -> {
                    canvas.drawRoundRect(android.graphics.RectF(14f * u, 20f * u, 86f * u, 80f * u), 10f * u, 10f * u, stroke)
                    canvas.drawPath(path {
                        moveTo(42f * u, 34f * u); lineTo(68f * u, 50f * u); lineTo(42f * u, 66f * u); close()
                    }, fill)
                }
                "doc" -> {
                    canvas.drawPath(path {
                        moveTo(28f * u, 14f * u); lineTo(58f * u, 14f * u); lineTo(74f * u, 30f * u)
                        lineTo(74f * u, 86f * u); lineTo(28f * u, 86f * u); close()
                    }, stroke)
                    canvas.drawLine(38f * u, 46f * u, 64f * u, 46f * u, stroke)
                    canvas.drawLine(38f * u, 60f * u, 64f * u, 60f * u, stroke)
                    canvas.drawLine(38f * u, 74f * u, 56f * u, 74f * u, stroke)
                }
                "music" -> {
                    canvas.drawOval(android.graphics.RectF(24f * u, 62f * u, 50f * u, 82f * u), fill)
                    canvas.drawRect(46f * u, 20f * u, 53f * u, 72f * u, fill)
                    canvas.drawPath(path {
                        moveTo(46f * u, 20f * u); lineTo(78f * u, 28f * u); lineTo(78f * u, 44f * u); lineTo(46f * u, 36f * u); close()
                    }, fill)
                }
                "apps" -> {
                    listOf(18f to 18f, 54f to 18f, 18f to 54f, 54f to 54f).forEach { (x, y) ->
                        canvas.drawRoundRect(android.graphics.RectF(x * u, y * u, (x + 28f) * u, (y + 28f) * u), 6f * u, 6f * u, fill)
                    }
                }
                "sparkle" -> {
                    canvas.drawPath(path {
                        moveTo(50f * u, 10f * u); lineTo(60f * u, 40f * u); lineTo(90f * u, 50f * u)
                        lineTo(60f * u, 60f * u); lineTo(50f * u, 90f * u); lineTo(40f * u, 60f * u)
                        lineTo(10f * u, 50f * u); lineTo(40f * u, 40f * u); close()
                    }, fill)
                }
                "zip" -> {
                    canvas.drawRoundRect(android.graphics.RectF(22f * u, 14f * u, 78f * u, 86f * u), 8f * u, 8f * u, stroke)
                    var y = 24f
                    while (y < 66f) {
                        canvas.drawRect(45f * u, y * u, 55f * u, (y + 6f) * u, fill)
                        y += 12f
                    }
                    canvas.drawRect(46f * u, 68f * u, 54f * u, 80f * u, fill)
                }
                "pencil" -> {
                    canvas.drawPath(path {
                        moveTo(64f * u, 14f * u); lineTo(86f * u, 36f * u); lineTo(36f * u, 86f * u)
                        lineTo(16f * u, 90f * u); lineTo(20f * u, 70f * u); close()
                    }, fill)
                }
                "trash" -> {
                    canvas.drawRect(16f * u, 24f * u, 84f * u, 32f * u, fill)
                    canvas.drawRect(40f * u, 14f * u, 60f * u, 24f * u, fill)
                    canvas.drawPath(path {
                        moveTo(24f * u, 36f * u); lineTo(76f * u, 36f * u); lineTo(70f * u, 86f * u); lineTo(30f * u, 86f * u); close()
                    }, fill)
                }
                "download" -> {
                    canvas.drawPath(path {
                        moveTo(42f * u, 14f * u); lineTo(58f * u, 14f * u); lineTo(58f * u, 52f * u)
                        lineTo(74f * u, 52f * u); lineTo(50f * u, 76f * u); lineTo(26f * u, 52f * u)
                        lineTo(42f * u, 52f * u); close()
                    }, fill)
                    canvas.drawRect(18f * u, 82f * u, 82f * u, 89f * u, fill)
                }
                "star" -> {
                    canvas.drawPath(path {
                        moveTo(50f * u, 12f * u); lineTo(62f * u, 40f * u); lineTo(92f * u, 42f * u)
                        lineTo(68f * u, 60f * u); lineTo(76f * u, 88f * u); lineTo(50f * u, 72f * u)
                        lineTo(24f * u, 88f * u); lineTo(32f * u, 60f * u); lineTo(8f * u, 42f * u)
                        lineTo(38f * u, 40f * u); close()
                    }, fill)
                }
                "clock" -> {
                    canvas.drawCircle(50f * u, 50f * u, 36f * u, stroke)
                    canvas.drawLine(50f * u, 50f * u, 50f * u, 28f * u, stroke)
                    canvas.drawLine(50f * u, 50f * u, 66f * u, 58f * u, stroke)
                }
                "search" -> {
                    canvas.drawCircle(42f * u, 42f * u, 26f * u, stroke)
                    canvas.drawLine(62f * u, 62f * u, 86f * u, 86f * u, stroke)
                }
                "pie" -> {
                    canvas.drawCircle(50f * u, 50f * u, 36f * u, stroke)
                    canvas.drawPath(path {
                        moveTo(50f * u, 50f * u); lineTo(50f * u, 14f * u)
                        arcTo(android.graphics.RectF(14f * u, 14f * u, 86f * u, 86f * u), -90f, 100f)
                        close()
                    }, fill)
                }
                "folder" -> {
                    canvas.drawPath(path {
                        moveTo(12f * u, 28f * u); lineTo(40f * u, 28f * u); lineTo(50f * u, 40f * u)
                        lineTo(88f * u, 40f * u); lineTo(88f * u, 78f * u); lineTo(12f * u, 78f * u); close()
                    }, fill)
                }
                "cloud" -> {
                    canvas.drawPath(path {
                        moveTo(28f * u, 74f * u)
                        arcTo(android.graphics.RectF(12f * u, 48f * u, 44f * u, 80f * u), 90f, 180f, false)
                        arcTo(android.graphics.RectF(30f * u, 22f * u, 74f * u, 62f * u), 180f, 180f, false)
                        arcTo(android.graphics.RectF(58f * u, 44f * u, 92f * u, 76f * u), 270f, 180f, false)
                        close()
                    }, stroke)
                }
                "network" -> {
                canvas.drawLine(50f * u, 28f * u, 24f * u, 72f * u, stroke)
                canvas.drawLine(50f * u, 28f * u, 76f * u, 72f * u, stroke)
                canvas.drawLine(24f * u, 72f * u, 76f * u, 72f * u, stroke)
                canvas.drawCircle(50f * u, 24f * u, 12f * u, fill)
                canvas.drawCircle(22f * u, 76f * u, 12f * u, fill)
                canvas.drawCircle(78f * u, 76f * u, 12f * u, fill)
            }
            "sns" -> {
                canvas.drawLine(36f * u, 50f * u, 70f * u, 28f * u, stroke)
                canvas.drawLine(36f * u, 50f * u, 70f * u, 72f * u, stroke)
                canvas.drawCircle(28f * u, 50f * u, 13f * u, fill)
                canvas.drawCircle(76f * u, 24f * u, 13f * u, fill)
                canvas.drawCircle(76f * u, 76f * u, 13f * u, fill)
            }
            "gear" -> {
                    canvas.saveLayer(null, null)
                    canvas.save()
                    for (i in 0 until 8) {
                        canvas.drawRoundRect(android.graphics.RectF(44f * u, 8f * u, 56f * u, 26f * u), 3f * u, 3f * u, fill)
                        canvas.rotate(45f, 50f * u, 50f * u)
                    }
                    canvas.restore()
                    canvas.drawCircle(50f * u, 50f * u, 26f * u, fill)
                    val hole = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        style = android.graphics.Paint.Style.FILL
                        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
                    }
                    canvas.drawCircle(50f * u, 50f * u, 11f * u, hole)
                    canvas.restore()
                }
            "sliders" -> {
                    canvas.drawLine(16f * u, 30f * u, 84f * u, 30f * u, stroke)
                    canvas.drawLine(16f * u, 50f * u, 84f * u, 50f * u, stroke)
                    canvas.drawLine(16f * u, 70f * u, 84f * u, 70f * u, stroke)
                    canvas.drawCircle(62f * u, 30f * u, 8f * u, fill)
                    canvas.drawCircle(34f * u, 50f * u, 8f * u, fill)
                    canvas.drawCircle(54f * u, 70f * u, 8f * u, fill)
                }
                "copy" -> {
                    canvas.drawRoundRect(android.graphics.RectF(34f * u, 34f * u, 82f * u, 86f * u), 6f * u, 6f * u, stroke)
                    canvas.drawPath(path {
                        moveTo(66f * u, 34f * u); lineTo(66f * u, 20f * u)
                        arcTo(android.graphics.RectF(18f * u, 14f * u, 66f * u, 34f * u), 0f, -180f)
                        lineTo(18f * u, 66f * u)
                    }, stroke)
                }
                "cut" -> {
                    canvas.drawCircle(26f * u, 74f * u, 12f * u, stroke)
                    canvas.drawCircle(26f * u, 26f * u, 12f * u, stroke)
                    canvas.drawLine(36f * u, 66f * u, 84f * u, 22f * u, stroke)
                    canvas.drawLine(36f * u, 34f * u, 84f * u, 78f * u, stroke)
                }
                "close" -> {
                    canvas.drawLine(24f * u, 24f * u, 76f * u, 76f * u, stroke)
                    canvas.drawLine(76f * u, 24f * u, 24f * u, 76f * u, stroke)
                }
                "unzip" -> {
                    canvas.drawPath(path {
                        moveTo(42f * u, 86f * u); lineTo(58f * u, 86f * u); lineTo(58f * u, 48f * u)
                        lineTo(74f * u, 48f * u); lineTo(50f * u, 24f * u); lineTo(26f * u, 48f * u)
                        lineTo(42f * u, 48f * u); close()
                    }, fill)
                    canvas.drawRect(18f * u, 90f * u, 82f * u, 96f * u, fill)
                }
                "send" -> {
                    canvas.drawPath(path {
                        moveTo(12f * u, 50f * u); lineTo(88f * u, 14f * u); lineTo(62f * u, 88f * u)
                        lineTo(48f * u, 60f * u); close()
                    }, fill)
                }
                "eyeoff" -> {
                    canvas.drawPath(path {
                        moveTo(10f * u, 50f * u)
                        quadTo(50f * u, 16f * u, 90f * u, 50f * u)
                        quadTo(50f * u, 84f * u, 10f * u, 50f * u)
                        close()
                    }, stroke)
                    canvas.drawCircle(50f * u, 50f * u, 12f * u, fill)
                    canvas.drawLine(18f * u, 84f * u, 82f * u, 16f * u, stroke)
                }
                "info" -> {
                    canvas.drawCircle(50f * u, 50f * u, 38f * u, stroke)
                    canvas.drawCircle(50f * u, 30f * u, 6f * u, fill)
                    canvas.drawLine(50f * u, 46f * u, 50f * u, 72f * u, stroke)
                }
                else -> canvas.drawCircle(50f * u, 50f * u, 30f * u, fill)
            }
        }
    }

    private fun circleIcon(type: String, color: Int, sizeDp: Int): FrameLayout = FrameLayout(this).apply {
        background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(color)
        }
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        val inner = (sizeDp * 0.62f).toInt()
        addView(PictoView(context, type), FrameLayout.LayoutParams(dp(inner), dp(inner), Gravity.CENTER))
    }

    private fun squareIcon(type: String, color: Int, sizeDp: Int): FrameLayout = FrameLayout(this).apply {
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(color)
        }
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        val inner = (sizeDp * 0.62f).toInt()
        addView(PictoView(context, type), FrameLayout.LayoutParams(dp(inner), dp(inner), Gravity.CENTER))
    }

    private fun iconCell(icon: View, label: String, action: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(6), dp(2), dp(6))
            background = selectableBg()
            isClickable = true
            isFocusable = true
            addView(icon)
            addView(TextView(context).apply {
                text = label
                textSize = 11f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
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
            Triple("photo", "画像", 0xFFF5A623.toInt()),
            Triple("film", "映像", 0xFFB04FD8.toInt()),
            Triple("doc", "ドキュメント", 0xFF3E8FE0.toInt()),
            Triple("music", "音声", 0xFFE0526E.toInt()),
            Triple("apps", "アプリ", 0xFF2BB3A3.toInt()),
            Triple("sns", "SNS", 0xFF26A69A.toInt())
        )
        cats.forEach { (glyph, label, color) ->
            val cell = iconCell(circleIcon(glyph, color, 52), label) {
                when (label) {
                    "画像" -> openSpecialTab("@cat:画像")
                    "映像" -> openSpecialTab("@cat:映像")
                    "ドキュメント" -> openSpecialTab("@cat:ドキュメント")
                    "音声" -> openSpecialTab("@cat:音声")
                    "SNS" -> openSpecialTab("@sns")
                    else -> openSpecialTab("@apps")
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
            setOnClickListener { openSpecialTab("@analyzer") }
        }
        analyzerCard.addView(circleIcon("pie", 0xFF3E8FE0.toInt(), 48))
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
            val info = if (stat != null) "空き ${Util.formatSize(stat.availableBytes)} / ${Util.formatSize(stat.totalBytes)}" else root.absolutePath
            homeContent.addView(folderRow(root, "SDカード等", info) { openDir(root) })
        }

        // ツール
        val toolCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val tools: List<Triple<String, String, () -> Unit>> = listOf(
            Triple("sparkle", "クリーナー") { openSpecialTab("@cleaner") },
            Triple("zip", "圧縮済み") { openSpecialTab("@cat:圧縮済み") },
            Triple("pencil", "テキストエディタ") { openTextEditorFromMenu() },
            Triple("trash", "ごみ箱") { openSpecialTab("@trash") },
            Triple("download", "ダウンロード") { openDir(File(Environment.getExternalStorageDirectory(), "Download")) },
            Triple("star", "ブックマーク") { openSpecialTab("@bookmarks") },
            Triple("clock", "最近のファイル") { openSpecialTab("@recents") },
            Triple("cloud", "クラウド") { openSpecialTab(CLOUD_TAB) },
            Triple("network", "ネットワーク") { openNetworkTab() },
            Triple("gear", "設定") { showSettings() }
        )
        val toolColors = listOf(0xFFB08968, 0xFF5B8DEF, 0xFF42A5F5, 0xFF78909C, 0xFF5B8DEF, 0xFFF5A623, 0xFF26A69A, 0xFF29B6F6, 0xFF42A5F5, 0xFF90A4AE)
        tools.chunked(5).forEachIndexed { rowIdx, rowTools ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowTools.forEachIndexed { colIdx, (glyph, label, action) ->
                val cell = iconCell(squareIcon(glyph, toolColors[rowIdx * 5 + colIdx].toInt(), 40), label, action)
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
            "Music" to "音声 (Music)",
            "Documents" to "ドキュメント"
        ).map { File(internal, it.first) to it.second }.filter { it.first.exists() }
        if (shortcuts.isNotEmpty()) {
            homeContent.addView(sectionTitle("よく使うフォルダ"))
            shortcuts.forEach { (dir, label) ->
                homeContent.addView(folderRow(dir, label, dir.absolutePath) { openDir(dir) })
            }
        }

        val bookmarks = prefs.bookmarks().map { File(it) }.filter { it.exists() }
        if (bookmarks.isNotEmpty()) {
            homeContent.addView(sectionTitle("ブックマーク"))
            bookmarks.forEach { dir ->
                homeContent.addView(folderRow(dir, "★ " + dir.name, dir.absolutePath) { openDir(dir) })
            }
        }
    }

    private fun folderRow(dir: File, label: String, sub: String, action: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(6), dp(4), dp(6))
            background = selectableBg()
            isClickable = true
            isFocusable = true
            addView(circleIcon("folder", 0xFF3E8FE0.toInt(), 44))
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, 0, 0)
            }
            texts.addView(TextView(context).apply {
                text = label
                textSize = 14f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            texts.addView(TextView(context).apply {
                text = sub
                textSize = 12f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            })
            addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            setOnClickListener { action() }
        }

    private fun recentRow(f: File, action: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(6), dp(4), dp(6))
            background = selectableBg()
            isClickable = true
            isFocusable = true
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
            text = "Narra.Files"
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
        fun drawerItem(label: String, type: String, color: Int, action: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(8))
                background = selectableBg()
                isClickable = true
                isFocusable = true
                setOnClickListener { closeDrawer(); action() }
            }
            row.addView(circleIcon(type, color, 32))
            row.addView(TextView(this).apply {
                text = label
                textSize = 15f
                setPadding(dp(12), 0, 0, 0)
            })
            drawerPanel.addView(row)
        }
        drawerSection("ローカル")
        storageRoots().forEach { root ->
            val label = if (root.absolutePath == Environment.getExternalStorageDirectory().absolutePath) "内部ストレージ" else "SDカード等"
            drawerItem(label, "folder", 0xFF3E8FE0.toInt()) { openDir(root) }
        }
        drawerItem("ダウンロード", "download", 0xFF5B8DEF.toInt()) { openDir(File(Environment.getExternalStorageDirectory(), "Download")) }
        drawerSection("ライブラリ")
        drawerItem("画像", "photo", 0xFFF5A623.toInt()) { openSpecialTab("@cat:画像") }
        drawerItem("音声", "music", 0xFFE0526E.toInt()) { openSpecialTab("@cat:音声") }
        drawerItem("映像", "film", 0xFFB04FD8.toInt()) { openSpecialTab("@cat:映像") }
        drawerItem("ドキュメント", "doc", 0xFF3E8FE0.toInt()) { openSpecialTab("@cat:ドキュメント") }
        drawerItem("アプリ", "apps", 0xFF2BB3A3.toInt()) { openSpecialTab("@apps") }
        drawerItem("SNS", "sns", 0xFF26A69A.toInt()) { openSpecialTab("@sns") }
        drawerItem("圧縮済み", "zip", 0xFF5B8DEF.toInt()) { openSpecialTab("@cat:圧縮済み") }
        if (screen == Screen.BROWSE || screen == Screen.TRASH) {
            drawerSection("操作")
            if (screen == Screen.BROWSE) {
                drawerItem("新規フォルダ", "folder", 0xFF3E8FE0.toInt()) { createNew(folder = true) }
                drawerItem("新規ファイル", "doc", 0xFF3E8FE0.toInt()) { createNew(folder = false) }
                drawerItem("並び替え", "sliders", 0xFF90A4AE.toInt()) { showSortDialog() }
                drawerItem("新しいタブで開く", "folder", 0xFF3E8FE0.toInt()) { currentDir?.let { newTab(it.absolutePath) } }
                val dir = currentDir
                if (dir != null) {
                    if (prefs.isBookmarked(dir.absolutePath)) {
                        drawerItem("ブックマークを外す", "star", 0xFFF5A623.toInt()) { prefs.removeBookmark(dir.absolutePath); toast("ブックマークを外しました") }
                    } else {
                        drawerItem("ブックマークに追加", "star", 0xFFF5A623.toInt()) { prefs.addBookmark(dir.absolutePath); toast("ブックマークに追加しました") }
                    }
                }
            }
            if (screen == Screen.TRASH) {
                drawerItem("ゴミ箱を空にする", "trash", 0xFF78909C.toInt()) { emptyTrashWithConfirm() }
            }
        }
        drawerSection("ツール")
        drawerItem("クリーナー", "sparkle", 0xFFB08968.toInt()) { openSpecialTab("@cleaner") }
        drawerItem("領域分析ツール", "pie", 0xFF66BB6A.toInt()) { openSpecialTab("@analyzer") }
        drawerItem("テキストエディタ", "pencil", 0xFF42A5F5.toInt()) { openTextEditorFromMenu() }
        drawerItem("ゴミ箱", "trash", 0xFF78909C.toInt()) { openSpecialTab("@trash") }
        drawerItem("クラウド", "cloud", 0xFF29B6F6.toInt()) { openSpecialTab(CLOUD_TAB) }
        drawerItem("ネットワーク", "network", 0xFF42A5F5.toInt()) { openNetworkTab() }
        drawerSection("その他")
        drawerItem("設定", "gear", 0xFF90A4AE.toInt()) { showSettings() }
    }

    private fun openDrawer() {
        buildDrawer()
        drawerScrim.visibility = View.VISIBLE
        drawerPanel.visibility = View.VISIBLE
        drawerScroll.visibility = View.VISIBLE
    }

    private fun closeDrawer() {
        drawerScrim.visibility = View.GONE
        drawerPanel.visibility = View.GONE
        drawerScroll.visibility = View.GONE
    }

    private fun openTextEditorFromMenu() {
        val intent = Intent(this, TextEditActivity::class.java)
        if (screen == Screen.BROWSE && currentDir != null) {
            intent.putExtra("dir", currentDir!!.absolutePath)
        }
        startActivity(intent)
    }

    // ---------- カテゴリ・アプリ・分析・クリーナー ----------

    private var snsCache: Pair<Map<String, List<File>>, Long>? = null
    // SNSタブ内で開いているSNS（nullならSNS一覧）。フォルダと同じく同一タブ内で展開する
    private var snsDetailPkg: String? = null

    private fun setSnsDetail(pkg: String?) {
        snsDetailPkg = pkg
        prefs.snsDetail = pkg ?: ""
    }

    // フォルダ表示と同じ階層バー（SNS › LINE のように現在地を示す）
    private fun buildSnsPathBar(pkg: String?) {
        pathBar.removeAllViews()
        pathBar.addView(Button(this).apply {
            text = "SNS"
            textSize = 12f
            setPadding(dp(6), dp(2), dp(6), dp(2))
            setOnClickListener { showSnsList() }
        })
        if (pkg != null) {
            pathBar.addView(TextView(this).apply { text = " › " })
            pathBar.addView(Button(this).apply {
                text = OriginBadge.snsName(pkg)
                textSize = 12f
                setPadding(dp(6), dp(2), dp(6), dp(2))
                setOnClickListener { openSnsFiles(pkg) }
            })
        }
        pathScroll.visibility = View.VISIBLE
        pathScroll.post { pathScroll.fullScroll(View.FOCUS_RIGHT) }
    }

    private fun showSnsList() {
        setSnsDetail(null)
        panelKind = "sns"
        showPanel("SNS")
        buildSnsPathBar(null)
        panelContent.removeAllViews()
        panelContent.addView(TextView(this).apply {
            text = "SNSごとに、保存されたファイルをまとめて見られます。"
            textSize = 13f
            setPadding(0, dp(8), 0, dp(8))
        })
        // 前回の結果があれば即表示し、古ければ裏で集め直して差し替える（タブ往復で毎回待たされないため）
        val cached = snsCache
        if (cached != null) {
            renderSnsList(cached.first)
            if (System.currentTimeMillis() - cached.second < 60_000) return
        }
        val gen = panelGen
        val dialog = if (cached == null) showProgress("SNSのファイルを集めています").first else null
        workPool.execute {
            val map = OriginBadge.collectSnsFiles(this)
            snsCache = map to System.currentTimeMillis()
            runOnUiThread {
                dialog?.dismiss()
                if (gen == panelGen && screen == Screen.PANEL && panelKind == "sns") renderSnsList(map)
            }
        }
    }

    private fun renderSnsList(map: Map<String, List<File>>) {
        while (panelContent.childCount > 1) panelContent.removeViewAt(1)
        if (map.isEmpty()) {
            panelContent.addView(TextView(this).apply {
                text = "SNSから保存されたファイルが見つかりませんでした。"
                textSize = 14f
                setPadding(0, dp(12), 0, 0)
            })
            return
        }
        map.entries.sortedByDescending { it.value.size }.forEach { (pkg, files) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(10), dp(8), dp(10))
                background = selectableBg()
                setOnClickListener { openSnsFiles(pkg) }
            }
            row.addView(ImageView(this).apply {
                OriginBadge.badgeBitmap(this@MainActivity, pkg)?.let { setImageBitmap(it) }
            }, LinearLayout.LayoutParams(dp(40), dp(40)))
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            texts.addView(TextView(this).apply {
                text = OriginBadge.snsName(pkg)
                textSize = 16f
            })
            texts.addView(TextView(this).apply {
                text = "${files.size} 件"
                textSize = 12f
                setTextColor(0xFF888888.toInt())
            })
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            panelContent.addView(row)
        }
    }

    private fun openSnsFiles(pkgIn: String) {
        val pkg = OriginBadge.canonicalSns(pkgIn)
        setSnsDetail(pkg)
        if (!hasStorageAccess()) {
            toastLong("先にファイルへのアクセス許可が必要です")
            requestStorageAccess()
            return
        }
        screen = Screen.CATEGORY
        currentDir = null
        categoryTitle = OriginBadge.snsName(pkg)
        categoryExts = emptySet()
        val gen = ++categoryGen
        clearSelectionInternal()
        titleView.text = categoryTitle
        homeView.visibility = View.GONE
        panelView.visibility = View.GONE
        recycler.visibility = View.VISIBLE
        buildSnsPathBar(pkg)
        fun render(filesIn: List<File>) {
            val files = sorted(filesIn.filter { it.exists() })
            titleView.text = "$categoryTitle（${files.size}件）"
            adapter.titleOf = { it.name }
            adapter.subtitleOf = { f -> "${f.parentFile?.name ?: ""}  ·  ${Util.formatSize(f.length())}" }
            adapter.items = files
            adapter.notifyDataSetChanged()
            emptyView.text = "見つかりませんでした"
            emptyView.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
            refreshBars()
        }
        // 前回の結果があれば即表示し、古ければ裏で集め直して差し替える
        val cached = snsCache
        if (cached != null) {
            render(cached.first[pkg] ?: emptyList())
            if (System.currentTimeMillis() - cached.second < 60_000) return
        }
        val dialog = if (cached == null) showProgress("探しています").first else null
        workPool.execute {
            val map = OriginBadge.collectSnsFiles(this)
            snsCache = map to System.currentTimeMillis()
            runOnUiThread {
                dialog?.dismiss()
                if (gen != categoryGen || screen != Screen.CATEGORY) return@runOnUiThread
                render(map[pkg] ?: emptyList())
            }
        }
    }

    private fun openCategory(title: String, exts: Set<String>) {
        if (!hasStorageAccess()) {
            toastLong("先にファイルへのアクセス許可が必要です")
            requestStorageAccess()
            return
        }
        screen = Screen.CATEGORY
        currentDir = null
        categoryTitle = title
        categoryExts = exts
        val gen = ++categoryGen
        clearSelectionInternal()
        titleView.text = title
        homeView.visibility = View.GONE
        panelView.visibility = View.GONE
        recycler.visibility = View.VISIBLE
        pathScroll.visibility = View.GONE
        categoryCancel?.set(true)
        val cancel = AtomicBoolean(false)
        categoryCancel = cancel
        fun renderCategory(total: Int, capped: List<File>) {
            titleView.text = if (total > capped.size) "$categoryTitle（${total}件中${capped.size}件）" else "$categoryTitle（${capped.size}件）"
            adapter.titleOf = { it.name }
            adapter.subtitleOf = { f -> "${f.parentFile?.name ?: ""}  ·  ${Util.formatSize(f.length())}" }
            adapter.items = sorted(capped)
            adapter.notifyDataSetChanged()
            emptyView.text = "見つかりませんでした"
            emptyView.visibility = if (capped.isEmpty()) View.VISIBLE else View.GONE
            refreshBars()
        }
        // 前回の結果があれば即表示し、裏で探し直して差し替える（タブ往復で毎回待たされないため）
        val cached = categoryCache[title]
        if (cached != null) {
            renderCategory(cached.second, cached.first)
            if (System.currentTimeMillis() - cached.third < 60_000) {
                refreshBars()
                return
            }
        }
        val dialog = if (cached == null) showProgress("探しています") { cancel.set(true) }.first else null
        workPool.execute {
            val results = mutableListOf<File>()
            storageRoots().forEach { root -> scanByExt(root, exts, results, 0, cancel) }
            results.sortByDescending { it.lastModified() }
            val capped = results.take(1000)
            runOnUiThread {
                dialog?.dismiss()
                // 途中で別のタブへ移っていても、探し終えた結果は保持しておく（次に戻ったときに即出せる）
                if (!cancel.get()) categoryCache[title] = Triple(capped, results.size, System.currentTimeMillis())
                if (gen != categoryGen || screen != Screen.CATEGORY) return@runOnUiThread
                if (cancel.get()) {
                    // タブは残したまま空表示にする（開き直すと再検索する）
                    toast("キャンセルしました")
                    adapter.items = emptyList()
                    adapter.notifyDataSetChanged()
                    emptyView.text = "キャンセルしました（タブを開き直すと再検索します）"
                    emptyView.visibility = View.VISIBLE
                    refreshBars()
                    return@runOnUiThread
                }
                renderCategory(results.size, capped)
            }
        }
        refreshBars()
    }

    private fun scanByExt(dir: File, exts: Set<String>, out: MutableList<File>, depth: Int, cancel: AtomicBoolean) {
        if (depth > 6 || out.size >= 5000 || cancel.get()) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (out.size >= 5000 || cancel.get()) return
            val name = child.name
            if (child.isDirectory) {
                if (name == ".NarraTrash") continue
                if (name.startsWith(".") && !prefs.showHidden) continue
                if (name == "Android") {
                    // WhatsApp等のメディアは Android/media にあるため、そこだけ探す
                    val media = File(child, "media")
                    if (media.isDirectory) scanByExt(media, exts, out, depth + 1, cancel)
                    continue
                }
                scanByExt(child, exts, out, depth + 1, cancel)
            } else if (Util.extOf(child) in exts && !name.startsWith(".trashed-") &&
                (prefs.showHidden || !name.startsWith("."))
            ) {
                // 隠しファイル表示がオフのときは、「隠す」で隠したファイルもカテゴリに出さない
                out.add(child)
            }
        }
    }

    /** 削除・名前変更などの後、いまの画面の一覧を正しく保つ */
    private fun refreshAfterListOp() {
        when (screen) {
            Screen.BROWSE -> reload()
            Screen.CATEGORY, Screen.SEARCH -> {
                adapter.items = adapter.items.filter { it.exists() }
                adapter.notifyDataSetChanged()
                emptyView.visibility = if (adapter.items.isEmpty()) View.VISIBLE else View.GONE
                // 削除・移動をカテゴリの保持分にも反映する（タブへ戻ったときに古い一覧を出さないため）
                if (screen == Screen.CATEGORY) {
                    val old = categoryCache[categoryTitle]
                    if (old != null) categoryCache[categoryTitle] = Triple(adapter.items, adapter.items.size, old.third)
                    // SNSタブは categoryCache でなく snsCache から描くため、そちらも追随させる
                    // （消したファイルがタブ往復で復活しないように）
                    val snsOld = snsCache
                    if (snsOld != null) {
                        snsCache = snsOld.first.mapValues { (_, files) -> files.filter { it.exists() } }
                            .filterValues { it.isNotEmpty() } to snsOld.second
                    }
                }
            }
            else -> { }
        }
    }

    private fun showPanel(title: String) {
        screen = Screen.PANEL
        panelGen++
        panelLoading = false
        panelDirty = false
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
        panelKind = "apps"
        showPanel("アプリ")
        val gen = panelGen
        // 前回の一覧があれば即表示し、裏で読み直して差し替える
        appsCache?.let { renderAppsPanel(it, appsFilter) }
        panelLoading = appsCache == null
        val cancel = AtomicBoolean(false)
        val dialog = if (appsCache == null) showProgress("読み込んでいます") { cancel.set(true) }.first else null
        workPool.execute {
            val pm = packageManager
            // 名前・アイコン・サイズ・バージョンは裏側で用意して、画面側は並べるだけにする
            val rows = pm.getInstalledApplications(0)
                .filter {
                    val isSystem = (it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                    val isUpdatedSystem = (it.flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                    !isSystem || isUpdatedSystem
                }
                .map { app ->
                    val label = pm.getApplicationLabel(app).toString()
                    val icon = try { pm.getApplicationIcon(app) } catch (e: Exception) { null }
                    var size = try { File(app.sourceDir).length() } catch (e: Exception) { 0L }
                    app.splitSourceDirs?.forEach { size += try { File(it).length() } catch (e: Exception) { 0L } }
                    val version = try { pm.getPackageInfo(app.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
                    AppRow(app, label, icon, size, version)
                }
                .sortedBy { it.label.lowercase() }
            runOnUiThread {
                dialog?.dismiss()
                if (!cancel.get()) appsCache = rows
                if (gen != panelGen || screen != Screen.PANEL || panelKind != "apps") return@runOnUiThread
                panelLoading = false
                if (cancel.get()) {
                    panelContent.removeAllViews()
                    panelContent.addView(TextView(this).apply {
                        text = "キャンセルしました"
                        textSize = 13f
                    })
                    panelContent.addView(Button(this).apply {
                        text = "もう一度読み込む"
                        setOnClickListener { showApps() }
                    })
                    return@runOnUiThread
                }
                renderAppsPanel(rows, appsFilter)
            }
        }
    }

    private fun renderAppsPanel(rows: List<AppRow>, filter: String) {
        appsFilter = filter
        appsFilterRender = { renderAppsPanel(rows, it) }
                panelContent.removeAllViews()
                val shown = if (filter.isEmpty()) rows else rows.filter {
                    it.label.contains(filter, ignoreCase = true) || it.app.packageName.contains(filter, ignoreCase = true)
                }
                panelContent.addView(TextView(this).apply {
                    text = if (filter.isEmpty()) "${shown.size} 個のアプリ" else "「$filter」の検索結果：${shown.size} 個のアプリ"
                    textSize = 13f
                    setPadding(0, 0, 0, dp(8))
                })
                if (filter.isNotEmpty()) {
                    panelContent.addView(Button(this).apply {
                        text = "検索を解除して全件表示"
                        setOnClickListener { renderAppsPanel(rows, "") }
                    })
                }
                shown.forEach { r ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(4), dp(6), dp(4), dp(6))
                    }
                    val iconView = ImageView(this).apply {
                        if (r.icon != null) setImageDrawable(r.icon)
                        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                    }
                    row.addView(iconView)
                    val texts = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(10), 0, 0, 0)
                    }
                    texts.addView(TextView(this).apply { text = r.label; textSize = 14f; maxLines = 1 })
                    texts.addView(TextView(this).apply {
                        text = "${r.app.packageName}  ·  ${Util.formatSize(r.size)}" + if (r.version.isNotEmpty()) "  ·  v${r.version}" else ""
                        textSize = 12f
                        maxLines = 1
                    })
                    row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
                    row.setOnClickListener { showAppMenu(r.app, r.label, r.version) }
                    panelContent.addView(row)
                }
                }

    private fun showAppSearchDialog() {
        val render = appsFilterRender
        if (render == null) {
            toast("アプリ一覧の読み込みが終わってから検索してください")
            return
        }
        searchDialog("アプリを検索", "アプリ名またはパッケージ名") { q -> render(q) }
    }

    private fun showAppMenu(app: android.content.pm.ApplicationInfo, label: String, version: String) {
        AlertDialog.Builder(this)
            .setTitle(label)
            .setItems(arrayOf("開く", "アプリ情報", "APKをバックアップ", "アンインストール")) { _, which ->
                when (which) {
                    0 -> {
                        panelDirty = true
                        val intent = packageManager.getLaunchIntentForPackage(app.packageName)
                        if (intent != null) startActivity(intent) else toast("起動できませんでした")
                    }
                    1 -> {
                        panelDirty = true
                        val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:${app.packageName}")
                        }
                        startActivity(intent)
                    }
                    2 -> backupApk(app, label, version)
                    3 -> {
                        panelDirty = true
                        val intent = Intent(Intent.ACTION_DELETE).apply {
                            data = Uri.parse("package:${app.packageName}")
                        }
                        startActivity(intent)
                    }
                }
            }
            .show()
    }

    private fun backupApk(app: android.content.pm.ApplicationInfo, label: String, version: String) {
        if (!hasStorageAccess()) {
            toastLong("先にファイルへのアクセス許可が必要です")
            requestStorageAccess()
            return
        }
        val (dialog, update) = showProgress("バックアップ中")
        workPool.execute {
            val dir = File(Environment.getExternalStorageDirectory(), "Download/NarraBackup")
            dir.mkdirs()
            val safeLabel = label.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_") +
                if (version.isNotEmpty()) "_v" + version.replace(Regex("[^\\p{L}\\p{N}._-]"), "_") else ""
            val splits = app.splitSourceDirs?.toList() ?: emptyList()
            var ok: Boolean
            var note: String
            if (splits.isEmpty()) {
                val dest = Util.uniqueName(dir, safeLabel + ".apk")
                ok = FileOps.copyRaw(File(app.sourceDir), dest, update, AtomicBoolean(false))
                note = "Download/NarraBackup に保存しました"
            } else {
                // 分割APKのアプリは本体だけではインストールできないため、全部をフォルダに保存する
                val folder = Util.uniqueName(dir, safeLabel)
                folder.mkdirs()
                ok = FileOps.copyRaw(File(app.sourceDir), File(folder, "base.apk"), update, AtomicBoolean(false))
                splits.forEach { splitPath ->
                    if (ok) ok = FileOps.copyRaw(File(splitPath), File(folder, File(splitPath).name), update, AtomicBoolean(false))
                }
                note = "Download/NarraBackup/${folder.name} フォルダに保存しました（分割APKのため全部入りです）"
            }
            runOnUiThread {
                dialog.dismiss()
                toastLong(if (ok) note else "バックアップに失敗しました")
            }
        }
    }

    private fun showAnalyzer() {
        if (!hasStorageAccess()) {
            toastLong("先にファイルへのアクセス許可が必要です")
            requestStorageAccess()
            return
        }
        panelKind = "analyzer"
        showPanel("領域分析ツール")
        val gen = panelGen
        // 前回の結果があれば即表示し、裏で計算し直して差し替える
        analyzerCache?.let { renderAnalyzer(it, false) }
        panelLoading = analyzerCache == null
        val cancel = AtomicBoolean(false)
        val dialog = if (analyzerCache == null) showProgress("計算しています") { cancel.set(true) }.first else null
        workPool.execute {
            val rows = mutableListOf<Pair<File, Long>>()
            storageRoots().forEach { root ->
                root.listFiles()?.forEach { child ->
                    if (!cancel.get() && !child.name.startsWith(".")) rows.add(child to FileOps.sizeOf(child))
                }
                // ゴミ箱の容量も見えるようにする
                val trash = File(root, ".NarraTrash")
                if (!cancel.get() && trash.exists()) rows.add(trash to FileOps.sizeOf(trash))
            }
            rows.sortByDescending { it.second }
            runOnUiThread {
                dialog?.dismiss()
                if (!cancel.get()) analyzerCache = rows
                if (gen != panelGen || screen != Screen.PANEL || panelKind != "analyzer") return@runOnUiThread
                panelLoading = false
                renderAnalyzer(rows, cancel.get())
            }
        }
    }

    private fun renderAnalyzer(rows: List<Pair<File, Long>>, cancelled: Boolean) {
        panelContent.removeAllViews()
        if (cancelled) {
            panelContent.addView(TextView(this).apply {
                text = "キャンセルしました"
                textSize = 13f
            })
            return
        }
        panelContent.addView(TextView(this).apply {
            text = "容量の大きい順（タップでフォルダを開きます）\n※ Android/data など他アプリの専用領域はAndroidの制限で正確に測れません。.NarraTrash はゴミ箱です。"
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

    private fun showCleaner() {
        if (!hasStorageAccess()) {
            toastLong("先にファイルへのアクセス許可が必要です")
            requestStorageAccess()
            return
        }
        panelKind = "cleaner"
        showPanel("クリーナー")
        val gen = panelGen
        // 前回の結果があれば即表示し、裏で調べ直して差し替える
        cleanerCache?.let { renderCleaner(it.first, it.second, false) }
        panelLoading = cleanerCache == null
        val cancel = AtomicBoolean(false)
        val dialog = if (cleanerCache == null) showProgress("調べています") { cancel.set(true) }.first else null
        workPool.execute {
            val junk = mutableListOf<File>()
            storageRoots().forEach { root -> scanJunk(root, junk, 0, cancel) }
            val totalSize = junk.sumOf { FileOps.sizeOf(it) }
            runOnUiThread {
                dialog?.dismiss()
                if (!cancel.get()) cleanerCache = junk.toList() to totalSize
                if (gen != panelGen || screen != Screen.PANEL || panelKind != "cleaner") return@runOnUiThread
                panelLoading = false
                renderCleaner(junk, totalSize, cancel.get())
            }
        }
    }

    private fun renderCleaner(junk: List<File>, totalSize: Long, cancelled: Boolean) {
        panelContent.removeAllViews()
        if (cancelled) {
            panelContent.addView(TextView(this).apply {
                text = "キャンセルしました"
                textSize = 13f
            })
            return
        }
        panelContent.addView(TextView(this).apply {
            text = "不要ファイル候補 ${junk.size} 件（合計 ${Util.formatSize(totalSize)}）\n一時ファイル・ログ・空フォルダ・サムネイルキャッシュが対象です。削除はゴミ箱へ移動します。"
            textSize = 13f
            setPadding(0, 0, 0, dp(10))
        })
                if (junk.isNotEmpty()) {
                    panelContent.addView(Button(this).apply {
                        text = "すべてゴミ箱へ移動"
                        setOnClickListener {
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("ゴミ箱へ移動")
                                .setMessage("候補 ${junk.size} 件（合計 ${Util.formatSize(totalSize)}）をすべてゴミ箱へ移動しますか？\n一覧には先頭100件だけ表示しています。ゴミ箱から復元できます。")
                                .setPositiveButton("移動する") { _, _ ->
                                    val (d2, u2) = showProgress("移動中")
                                    workPool.execute {
                                        var okCount = 0
                                        junk.forEach { f -> if (Trash.moveToTrash(this@MainActivity, f, u2)) okCount++ }
                                        runOnUiThread {
                                            d2.dismiss()
                                            toast("$okCount 件をゴミ箱へ移動しました")
                                            cleanerCache = null
                                            showCleaner()
                                        }
                                    }
                                }
                                .setNegativeButton("キャンセル", null)
                                .show()
                        }
                    })
                    junk.take(100).forEach { f ->
                        panelContent.addView(recentRow(f) { if (f.isDirectory) openDir(f) else openFile(f) })
                    }
                }
    }

    private fun scanJunk(dir: File, out: MutableList<File>, depth: Int, cancel: AtomicBoolean) {
        if (depth > 5 || out.size >= 500 || cancel.get()) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (out.size >= 500 || cancel.get()) return
            val name = child.name
            if (child.isDirectory) {
                if (name == ".thumbnails") {
                    child.listFiles()?.forEach { if (out.size < 500) out.add(it) }
                    continue
                }
                if (name.startsWith(".") || name == "Android") continue
                val inner = child.listFiles()
                if (inner != null && inner.isEmpty()) {
                    out.add(child)
                } else {
                    scanJunk(child, out, depth + 1, cancel)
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
        lastLocalDir = dir
        clearSelectionInternal()
        setActiveTabPath(dir.absolutePath)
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
        // パネルから開いたら、戻ったときに一覧を読み直す（最近のファイルやゴミ箱の変化を反映）
        if (screen == Screen.PANEL) panelDirty = true
        prefs.pushRecentFile(file.absolutePath)
        // カテゴリ・検索から開いたら、ビューアーの前後移動もその一覧の順序にする
        ViewerUtil.overrideSiblings =
            if (screen == Screen.CATEGORY || screen == Screen.SEARCH) adapter.items.toList() else null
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
                    refreshAfterListOp()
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

    /** 名前の先頭に「.」を付けて隠す／外して表示に戻す（複数選択可） */
    private fun hideSelected() {
        val files = selectedFiles()
        if (files.isEmpty()) return
        var hidden = 0
        var shown = 0
        var skipped = 0
        val renamed = mutableListOf<Pair<File, File>>()
        files.forEach { file ->
            val isHidden = file.name.startsWith(".")
            val newName = if (isHidden) file.name.drop(1) else "." + file.name
            if (newName.isEmpty() || newName == ".") {
                skipped++
                return@forEach
            }
            val dest = File(file.parentFile, newName)
            if (dest.exists() || !file.renameTo(dest)) {
                skipped++
            } else {
                prefs.replaceRecentFile(file.absolutePath, dest.absolutePath)
                renamed.add(file to dest)
                if (isHidden) shown++ else hidden++
            }
        }
        clearSelection()
        // 名前が変わったので、カテゴリの保持分（古いパスのまま）は捨てる
        if (renamed.isNotEmpty()) categoryCache.clear()
        if (screen == Screen.BROWSE) {
            reload()
        } else {
            // 隠しファイル表示がオフなら、隠したファイルは一覧からも外す（表示に戻したものは残す）
            fun applyRename(list: List<File>): List<File> = list.mapNotNull { item ->
                val dest = renamed.firstOrNull { it.first.absolutePath == item.absolutePath }?.second
                when {
                    dest == null -> item
                    !prefs.showHidden && dest.name.startsWith(".") -> null
                    else -> dest
                }
            }
            adapter.items = applyRename(adapter.items)
            adapter.notifyDataSetChanged()
            emptyView.visibility = if (adapter.items.isEmpty()) View.VISIBLE else View.GONE
            if (screen == Screen.CATEGORY) {
                categoryCache[categoryTitle] = Triple(adapter.items, adapter.items.size, System.currentTimeMillis())
            }
        }
        val parts = mutableListOf<String>()
        if (hidden > 0) parts.add("${hidden}件を隠しました")
        if (shown > 0) parts.add("${shown}件を表示に戻しました")
        if (skipped > 0) parts.add("${skipped}件はできませんでした")
        toast(parts.joinToString("、").ifEmpty { "変更できませんでした" })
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
                    prefs.replaceRecentFile(file.absolutePath, dest.absolutePath)
                    clearSelection()
                    if (screen == Screen.BROWSE) {
                        reload()
                    } else {
                        adapter.items = adapter.items.map { if (it.absolutePath == file.absolutePath) dest else it }
                        adapter.notifyDataSetChanged()
                    }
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
        if (files.isEmpty()) return
        // カテゴリ・検索画面では、選択ファイルのあるフォルダに保存する
        val dir = currentDir ?: files[0].parentFile
        if (dir == null) {
            toast("保存先が決められませんでした")
            return
        }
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
                                refreshAfterListOp()
                                toast(if (ok) "圧縮しました: ${zipFile.name}（${dir.name} フォルダ）" else "圧縮に失敗しました")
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
                refreshAfterListOp()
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

    private fun searchDialog(title: String, hint: String, action: (String) -> Unit) {
        val input = EditText(this).apply {
            this.hint = hint
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("検索") { _, _ -> action(input.text.toString().trim()) }
            .setNegativeButton("キャンセル", null)
            .create()
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                dialog.dismiss()
                action(input.text.toString().trim())
                true
            } else false
        }
        dialog.show()
    }

    private fun showGlobalSearchDialog() {
        if (!hasStorageAccess()) {
            toastLong("先にファイルへのアクセス許可が必要です")
            requestStorageAccess()
            return
        }
        searchDialog("すべてのストレージを検索", "ファイル名の一部") { q ->
            if (q.isNotEmpty()) runGlobalSearch(q)
        }
    }

    private fun runGlobalSearch(query: String) {
        searchQuery = query
        val cancel = AtomicBoolean(false)
        val (dialog, update) = showProgress("検索中") { cancel.set(true) }
        val results = mutableListOf<File>()
        workPool.execute {
            storageRoots().forEach { root ->
                if (!cancel.get()) {
                    FileOps.search(root, query, prefs.showHidden, cancel) { f ->
                        synchronized(results) { results.add(f) }
                        update("${results.size} 件見つかりました")
                    }
                }
            }
            runOnUiThread {
                dialog.dismiss()
                if (cancel.get()) {
                    toast("キャンセルしました")
                    return@runOnUiThread
                }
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

    private fun showBookmarks() {
        panelKind = "bookmarks"
        showPanel("ブックマーク")
        val bookmarks = prefs.bookmarks().map { File(it) }.filter { it.exists() }
        if (bookmarks.isEmpty()) {
            panelContent.addView(TextView(this).apply {
                text = "ブックマークはまだありません。フォルダを開いて、☰の「操作」から追加できます。"
                textSize = 13f
            })
        } else {
            panelContent.addView(TextView(this).apply {
                text = "右の×でブックマークを外せます。"
                textSize = 13f
            })
            bookmarks.forEach { dir ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.addView(recentRow(dir) { openDir(dir) }, LinearLayout.LayoutParams(0, -2, 1f))
                val removeBtn = FrameLayout(this).apply {
                    contentDescription = "ブックマークを外す"
                    background = selectableBg()
                    isClickable = true
                    setOnClickListener {
                        prefs.removeBookmark(dir.absolutePath)
                        toast("ブックマークを外しました")
                        showBookmarks()
                    }
                    addView(PictoView(context, "close"), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
                }
                row.addView(removeBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
                panelContent.addView(row)
            }
        }
    }

    private fun showRecents() {
        panelKind = "recents"
        showPanel("最近のファイル")
        val files = prefs.recentFiles().map { File(it) }.filter { it.exists() }
        val dirs = prefs.recentFolders().map { File(it) }.filter { it.exists() }
        if (files.isEmpty() && dirs.isEmpty()) {
            panelContent.addView(TextView(this).apply {
                text = "最近使ったファイルはまだありません。"
                textSize = 13f
            })
        } else {
            files.forEach { f -> panelContent.addView(recentRow(f) { openFile(f) }) }
            dirs.forEach { d -> panelContent.addView(recentRow(d) { openDir(d) }) }
        }
    }

    /** ホーム以外では、いま見ている場所（フォルダ以下／カテゴリ／一覧）の中だけを検索する */
    private fun showScopedSearch() {
        when {
            screen == Screen.BROWSE && currentDir != null -> showSearchDialog()
            screen == Screen.PANEL && panelKind == "apps" -> showAppSearchDialog()
            screen == Screen.CATEGORY -> filterListSearch("「$categoryTitle」の中を検索", adapter.items)
            screen == Screen.SEARCH -> filterListSearch("検索結果の中を検索", adapter.items)
            screen == Screen.TRASH -> filterListSearch("ゴミ箱の中を検索", adapter.items)
            screen == Screen.PANEL && panelKind == "sns" -> snsSearch()
            screen == Screen.PANEL && panelKind == "bookmarks" ->
                filterListSearch("ブックマークの中を検索", prefs.bookmarks().map { File(it) }.filter { it.exists() })
            screen == Screen.PANEL && panelKind == "recents" ->
                filterListSearch("最近のファイルの中を検索", prefs.recentFiles().map { File(it) }.filter { it.exists() })
            screen == Screen.PANEL && panelKind == "remote" -> remoteFilterSearch()
            screen == Screen.PANEL && panelKind == "cleaner" -> filterListSearch("クリーナーの候補の中を検索", cleanerCache?.first ?: emptyList())
            screen == Screen.HOME -> showGlobalSearchDialog()
            else -> showGlobalSearchDialog()
        }
    }

    private fun filterListSearch(title: String, base: List<File>) {
        searchDialog(title, "ファイル名の一部") { q ->
            if (q.isEmpty()) return@searchDialog
            val results = base.filter { it.name.contains(q, ignoreCase = true) }
            showSearchResults(results, q)
        }
    }

    private fun snsSearch() {
        searchDialog("SNSのファイルの中を検索", "ファイル名の一部") { q ->
            if (q.isEmpty()) return@searchDialog
            val (dialog, _) = showProgress("検索中") { }
            workPool.execute {
                val cached = snsCache
                val map = if (cached != null && System.currentTimeMillis() - cached.second < 60_000) cached.first
                else OriginBadge.collectSnsFiles(this).also { snsCache = it to System.currentTimeMillis() }
                val results = map.values.flatten().filter { it.name.contains(q, ignoreCase = true) }
                runOnUiThread {
                    dialog.dismiss()
                    showSearchResults(results, q)
                }
            }
        }
    }

    private fun remoteFilterSearch() {
        searchDialog("このフォルダの中を検索", "ファイル名の一部") { q ->
            if (q.isEmpty()) return@searchDialog
            val matched = remoteEntries.filter { it.name.contains(q, ignoreCase = true) }
            renderRemote(matched)
            toast("「$q」の検索結果：${matched.size}件（戻ると全件表示に戻ります）")
        }
    }

    private fun showSearchResults(results: List<File>, query: String) {
        searchQuery = query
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

    private fun showSearchDialog() {
        val dir = currentDir ?: return
        searchDialog("「${dir.name}」の中を検索", "ファイル名の一部") { q ->
            if (q.isNotEmpty()) runSearch(dir, q)
        }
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
                if (cancel.get()) {
                    toast("キャンセルしました")
                    return@runOnUiThread
                }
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

    private fun runTrashAutoDelete(force: Boolean = false) {
        val days = prefs.trashAutoDeleteDays
        if (days <= 0) return
        // 画面に戻るたびにゴミ箱を走査しないよう、1時間に1回まで（設定変更時はforceで即実行）
        val now = System.currentTimeMillis()
        if (!force && now - prefs.lastTrashPurgeAt < 60L * 60L * 1000L) return
        prefs.lastTrashPurgeAt = now
        workPool.execute {
            val count = Trash.purgeOlderThan(this, days)
            if (count > 0) {
                runOnUiThread {
                    toastLong("ゴミ箱の古い項目を $count 件、自動で完全に削除しました")
                    if (screen == Screen.TRASH) reloadTrash()
                }
            }
        }
    }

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

    private fun showAllTools() {
        val tools = listOf(
            "クリーナー" to { openSpecialTab("@cleaner") },
            "領域分析ツール" to { openSpecialTab("@analyzer") },
            "アプリ（APKバックアップ）" to { openSpecialTab("@apps") },
            "圧縮済み" to { openSpecialTab("@cat:圧縮済み") },
            "テキストエディタ" to { openTextEditorFromMenu() },
            "検索" to { showScopedSearch() },
            "ブックマーク" to { openSpecialTab("@bookmarks") },
            "最近のファイル" to { openSpecialTab("@recents") },
            "ダウンロード" to { openDir(File(Environment.getExternalStorageDirectory(), "Download")) },
            "ゴミ箱" to { openSpecialTab("@trash") },
            "クラウド" to { openSpecialTab(CLOUD_TAB) },
            "ネットワーク" to { openNetworkTab() },
            "設定" to { showSettings() }
        )
        AlertDialog.Builder(this)
            .setTitle("すべてのツール")
            .setItems(tools.map { it.first }.toTypedArray()) { _, which -> tools[which].second() }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun emptyTrashWithConfirm() {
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

    private fun showMainMenu() {
        val items = mutableListOf<String>()
        items.add("ホーム")
        if (screen == Screen.BROWSE) {
            items.add("新しいタブで開く")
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
                    "新しいタブで開く" -> {
                        currentDir?.let { newTab(it.absolutePath) }
                    }
                    "テキストエディタ" -> {
                        val intent = android.content.Intent(this, TextEditActivity::class.java)
                        currentDir?.let { intent.putExtra("dir", it.absolutePath) }
                        startActivity(intent)
                    }
                    "ゴミ箱" -> openSpecialTab("@trash")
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
                when (screen) {
                    Screen.BROWSE -> reload()
                    Screen.CATEGORY -> {
                        val detail = snsDetailPkg
                        // SNS詳細のタイトルはSNS名のみ（階層はパスバー表示）になったため、
                        // タイトル文字列ではなく snsDetailPkg の有無で判定する
                        if (detail != null) openSnsFiles(detail)
                        else if (categoryExts.isNotEmpty()) openCategory(categoryTitle, categoryExts)
                    }
                    else -> { }
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private var settingsDialog: AlertDialog? = null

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
        val receiveSoundCb = CheckBox(this).apply {
            text = "送受信が完了したときに通知音を鳴らす"
            isChecked = prefs.receiveSound
        }
        val snsBadgeCb = CheckBox(this).apply {
            text = "SNSから保存されたファイルに由来バッジを表示する"
            isChecked = prefs.snsBadge
        }
        layout.addView(hiddenCb)
        layout.addView(dirsFirstCb)
        layout.addView(confirmCb)
        layout.addView(autoAdvanceCb)
        layout.addView(receiveSoundCb)
        layout.addView(snsBadgeCb)

        fun settingsSpinner(labels: List<String>, selectedIndex: Int): android.widget.Spinner {
            val spinner = android.widget.Spinner(this)
            val adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            spinner.adapter = adapter
            spinner.setSelection(selectedIndex.coerceIn(0, labels.size - 1))
            return spinner
        }

        layout.addView(TextView(this).apply {
            text = "受信サーバー"
            setPadding(0, dp(12), 0, dp(4))
        })
        val receiveModeSpinner = settingsSpinner(
            listOf("自動待機（アプリを開いている間）", "常時待機（アプリを閉じても待機）", "手動起動（ネットワーク画面で起動／停止）"),
            prefs.receiveMode
        )
        layout.addView(receiveModeSpinner)

        layout.addView(TextView(this).apply {
            text = "ゴミ箱の自動削除"
            setPadding(0, dp(12), 0, dp(4))
        })
        val trashDayValues = listOf(0, 7, 30, 90)
        val trashSpinner = settingsSpinner(
            listOf("しない", "7日たったら", "30日たったら", "90日たったら"),
            trashDayValues.indexOf(prefs.trashAutoDeleteDays).coerceAtLeast(0)
        )
        layout.addView(trashSpinner)

        layout.addView(TextView(this).apply {
            text = "テーマ"
            setPadding(0, dp(12), 0, dp(4))
        })
        val themeSpinner = settingsSpinner(
            listOf("システムに合わせる", "ライト", "ダーク"),
            prefs.themeMode
        )
        layout.addView(themeSpinner)

        // クラウド連携（Google Drive等）の登録に使う署名SHA-1
        val sha1Text = try {
            val info = packageManager.getPackageInfo(packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
            val cert = info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
                ?: throw IllegalStateException("no signer")
            val digest = java.security.MessageDigest.getInstance("SHA-1").digest(cert)
            digest.joinToString(":") { "%02X".format(it) }
        } catch (e: Exception) {
            "取得できませんでした"
        }
        layout.addView(TextView(this).apply {
            text = "署名SHA-1（タップでコピー）"
            setPadding(0, dp(16), 0, dp(4))
        })
        layout.addView(TextView(this).apply {
            text = sha1Text
            textSize = 11f
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener {
                val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("SHA-1", sha1Text))
                toast("SHA-1をコピーしました")
            }
        })
        settingsDialog = AlertDialog.Builder(this)
            .setTitle("設定（Narra.Files v" + (try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }) + "）")
            .setView(layout)
            .setPositiveButton("閉じる", null)
            .setOnDismissListener {
                settingsDialog = null
                // 「閉じる」以外（戻る等）で閉じても変更を保存する
                if (prefs.showHidden != hiddenCb.isChecked) categoryCache.clear()
                prefs.showHidden = hiddenCb.isChecked
                prefs.dirsFirst = dirsFirstCb.isChecked
                prefs.confirmDelete = confirmCb.isChecked
                prefs.autoAdvance = autoAdvanceCb.isChecked
                prefs.receiveSound = receiveSoundCb.isChecked
                prefs.snsBadge = snsBadgeCb.isChecked
                adapter.showOriginBadge = prefs.snsBadge
                adapter.notifyDataSetChanged()
                val oldMode = prefs.receiveMode
                val newMode = receiveModeSpinner.selectedItemPosition
                prefs.receiveMode = newMode
                when (newMode) {
                    0 -> {
                        // 自動待機に切り替えたら手動停止の抑制を解除して開始する
                        if (oldMode != 0) {
                            FileServerService.autoSuppressed = false
                            prefs.autoReceiveSuppressed = false
                        }
                        startAutoReceive()
                    }
                    1 -> {
                        // 常時待機：手動起動として開始する（自動待機中なら切り替わる）
                        FileServerService.autoSuppressed = false
                        prefs.autoReceiveSuppressed = false
                        startAutoReceive()
                    }
                    else -> {
                        // 手動起動：自動待機分は止める（起動中のサーバーはネットワーク画面で止められる）
                        FileServerService.stopAutoIfIdle(this)
                    }
                }
                prefs.trashAutoDeleteDays = trashDayValues[trashSpinner.selectedItemPosition]
                runTrashAutoDelete(force = true) // 日数を変えた直後に反映する
                val newTheme = themeSpinner.selectedItemPosition
                if (newTheme != prefs.themeMode) {
                    prefs.themeMode = newTheme
                    applyTheme()
                    recreate()
                }
                if (screen == Screen.BROWSE) reload()
            }
            .show()
    }

    // ---------- 戻る ----------

    @Deprecated("Deprecated in Java")
    // ---------- ネットワーク ----------

    private fun showNetwork() {
        panelKind = "network"
        showPanel("ネットワーク")
        renderNetwork()
    }

    private fun showCloud() {
        panelKind = "cloud"
        showPanel("クラウド")
        renderCloud()
    }

    private fun renderCloud() {
        panelContent.removeAllViews()
        panelSectionTitle("クラウドストレージ")
        panelContent.addView(TextView(this).apply {
            text = "Google Drive、Dropbox、OneDrive、WebDAV対応クラウド、S3互換ストレージに接続します。接続をタップするとファイルの一覧・ダウンロード・アップロードができます（Drive・Dropbox・OneDriveは初回にアカウント認可画面が出ます）。"
            textSize = 13f
        })
        val conns = ConnStore.load(this).filter { it.isCloudConn() }
        if (conns.isEmpty()) {
            panelContent.addView(TextView(this).apply {
                text = "接続先がまだありません。下のボタンからクラウドストレージを追加してください。"
                textSize = 13f
                setPadding(0, dp(8), 0, 0)
            })
        }
        conns.forEach { conn ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(8), dp(4), dp(8))
                background = selectableBg()
                isClickable = true
                setOnClickListener { connectRemote(conn) }
                setOnLongClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle(conn.name)
                        .setItems(arrayOf("編集", "削除")) { _, which ->
                            when (which) {
                                0 -> editConnection(conn, cloudOnly = true)
                                1 -> {
                                    val list = ConnStore.load(this@MainActivity)
                                    list.removeAll { it.id == conn.id }
                                    ConnStore.save(this@MainActivity, list)
                                    CloudTokenStore.clear(this@MainActivity, conn.type, conn.id)
                                    renderCloud()
                                }
                            }
                        }
                        .show()
                    true
                }
            }
            val iconBg = FrameLayout(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(0xFF29B6F6.toInt())
                }
                addView(PictoView(context, "cloud"), FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
            }
            row.addView(iconBg, LinearLayout.LayoutParams(dp(44), dp(44)))
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, 0, 0)
            }
            texts.addView(TextView(this).apply { text = conn.name; textSize = 15f; maxLines = 1 })
            texts.addView(TextView(this).apply {
                text = when (conn.type) {
                    "dropbox" -> "Dropbox  ·  Dropboxアカウントで接続"
                    "onedrive" -> "OneDrive  ·  Microsoftアカウントで接続"
                    "dav" -> "WebDAV  ·  ${conn.host}"
                    "s3" -> "S3互換  ·  バケット ${conn.path}"
                    else -> "Google Drive  ·  Googleアカウントで接続"
                }
                textSize = 12f
                maxLines = 1
            })
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            panelContent.addView(row)
        }
        panelContent.addView(Button(this).apply {
            text = "Google Driveを追加"
            setOnClickListener { editConnection(null, cloudOnly = true, initialType = "drive") }
        })
        panelContent.addView(Button(this).apply {
            text = "Dropboxを追加"
            setOnClickListener { editConnection(null, cloudOnly = true, initialType = "dropbox") }
        })
        panelContent.addView(Button(this).apply {
            text = "OneDriveを追加"
            setOnClickListener { editConnection(null, cloudOnly = true, initialType = "onedrive") }
        })
        panelContent.addView(Button(this).apply {
            text = "WebDAVクラウドを追加"
            setOnClickListener { showWebDavPresetPicker() }
        })
        panelContent.addView(Button(this).apply {
            text = "S3互換ストレージを追加"
            setOnClickListener { editConnection(null, cloudOnly = true, initialType = "s3") }
        })
    }

    // WebDAV対応クラウドのプリセット。サーバーURLは公式情報で確認済みのものだけ入れる。
    // BoxはWebDAVが2023-04-28に終了しているため入れていない。
    private fun showWebDavPresetPicker() {
        // 名前 / ホスト / パス / 案内文
        val presets = listOf(
            listOf(
                "InfiniCLOUD", "", "dav",
                "InfiniCLOUDのマイページで「アプリ接続」を有効にし、表示される接続URLのホスト名（例: ○○.infini-cloud.net）をホスト欄に入力してください。パスは dav のままです。パスワードはアカウントのものではなく、WebDAV専用パスワードを使います。"
            ),
            listOf(
                "Koofr", "app.koofr.net", "dav/Koofr",
                "ユーザー名はKoofrのメールアドレスです。パスワードは、KoofrのWebアプリで発行するアプリ専用パスワードが必須です（通常のパスワードでは接続できません）。"
            ),
            listOf(
                "pCloud（US）", "webdav.pcloud.com", "",
                "ユーザー名はpCloudのメールアドレスです。WebDAVは有料プランのみ利用でき、2段階認証を有効にしていると接続できない場合があります。EUリージョンのアカウントは pCloud（EU）を選んでください。"
            ),
            listOf(
                "pCloud（EU）", "ewebdav.pcloud.com", "",
                "ユーザー名はpCloudのメールアドレスです。WebDAVは有料プランのみ利用でき、2段階認証を有効にしていると接続できない場合があります。USリージョンのアカウントは pCloud（US）を選んでください。"
            ),
            listOf(
                "Yandex Disk", "webdav.yandex.ru", "",
                "パスワードは通常のものではなく、Yandex IDの「アプリパスワード」でWebDAV用に作成したものを使います。WebDAVはYandex 360プランの対象です。"
            ),
            listOf(
                "Nextcloud", "", "remote.php/dav/files/",
                "ホスト欄に自分のNextcloudサーバー（例: cloud.example.com）を入力し、パスの末尾にユーザー名を追加してください（例: remote.php/dav/files/ユーザー名）。パスワードはアプリパスワードの利用が推奨されています。"
            ),
            listOf(
                "カスタムWebDAV", "", "",
                "任意のWebDAVサーバーに接続します。ホスト名とパスを入力してください。"
            )
        )
        AlertDialog.Builder(this)
            .setTitle("WebDAVクラウドを選ぶ")
            .setItems(presets.map { it[0] }.toTypedArray()) { _, which ->
                val p = presets[which]
                val prefill = Conn(
                    0, "dav", p[0].removeSuffix("（US）").removeSuffix("（EU）"),
                    p[1], 0, "", "", p[2], true, "cloud"
                )
                editConnection(null, prefill, cloudOnly = true, presetNote = p[3])
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun panelSectionTitle(text: String) {
        panelContent.addView(TextView(this).apply {
            this.text = text
            textSize = 15f
            setPadding(0, dp(14), 0, dp(6))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
    }

    private fun renderNetwork() {
        panelContent.removeAllViews()

        panelSectionTitle("ファイル送信・受信サーバー")
        val receiveMode = prefs.receiveMode
        panelContent.addView(TextView(this).apply {
            text = when (receiveMode) {
                1 -> "常時待機中です。アプリを閉じていても、近くのNarra.FilesやPCのブラウザからファイルを受け取れます。受信したファイルは Download/NarraShare に保存されます。待機の仕方は設定の「受信サーバー」で変えられます。"
                2 -> "手動起動です。下のボタンでサーバーを起動すると、近くのNarra.FilesやPCのブラウザからファイルを受け取れます。受信したファイルは Download/NarraShare に保存されます。待機の仕方は設定の「受信サーバー」で変えられます。"
                else -> "自動待機中です。アプリを開いている間、近くのNarra.FilesやPCのブラウザからファイルを受け取れます。受信したファイルは Download/NarraShare に保存されます。待機の仕方は設定の「受信サーバー」で変えられます。"
            }
            textSize = 13f
        })

        fun startServerManual() {
            if (!hasStorageAccess()) {
                toastLong("先にファイルへのアクセス許可が必要です")
                requestStorageAccess()
                return
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2001)
            }
            val intent = Intent(this@MainActivity, FileServerService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            panelContent.postDelayed({ if (panelKind == "network") renderNetwork() }, 600)
        }

        if (FileServerService.running) {
            panelContent.addView(TextView(this).apply {
                text = "稼働中： ${FileServerService.url}\nPIN： ${FileServerService.pin}"
                textSize = 15f
                setPadding(0, dp(8), 0, dp(4))
            })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Button(this).apply {
                text = "QRコードを表示"
                setOnClickListener { showServerQr() }
            })
            if (receiveMode == 2) {
                row.addView(Button(this).apply {
                    text = "サーバーを停止"
                    setOnClickListener {
                        startService(Intent(this@MainActivity, FileServerService::class.java).setAction("STOP"))
                        toastLong("サーバーを停止しました")
                        panelContent.postDelayed({ if (panelKind == "network") renderNetwork() }, 400)
                    }
                })
            }
            panelContent.addView(row)
            when (receiveMode) {
                0 -> {
                    panelContent.addView(Button(this).apply {
                        text = "常時待機に切り替える"
                        setOnClickListener {
                            prefs.receiveMode = 1
                            startServerManual()
                            toastLong("常時待機に切り替えました。アプリを閉じても受信できます")
                        }
                    })
                    panelContent.addView(TextView(this).apply {
                        text = "止めるときは通知の「停止」を押してください（設定で手動起動に変えることもできます）。"
                        textSize = 13f
                        setPadding(0, dp(4), 0, 0)
                    })
                }
                1 -> panelContent.addView(TextView(this).apply {
                    text = "常時待機中：アプリを閉じても受信できます。止めるときは通知の「停止」を押すか、設定の「受信サーバー」を変更してください。"
                    textSize = 13f
                    setPadding(0, dp(4), 0, 0)
                })
                else -> panelContent.addView(TextView(this).apply {
                    text = "手動起動中：アプリを閉じても受信できます。止めるときは「サーバーを停止」を押してください。"
                    textSize = 13f
                    setPadding(0, dp(4), 0, 0)
                })
            }
        } else {
            when (receiveMode) {
                0 -> {
                    panelContent.addView(TextView(this).apply {
                        text = "自動待機は停止中です（通知の「停止」で止めたため）。"
                        textSize = 13f
                        setPadding(0, dp(4), 0, dp(4))
                    })
                    panelContent.addView(Button(this).apply {
                        text = "自動待機を再開する"
                        setOnClickListener {
                            FileServerService.autoSuppressed = false
                            prefs.autoReceiveSuppressed = false
                            startAutoReceive()
                            panelContent.postDelayed({ if (panelKind == "network") renderNetwork() }, 600)
                        }
                    })
                }
                1 -> panelContent.addView(Button(this).apply {
                    text = "常時待機を開始する"
                    setOnClickListener { startServerManual() }
                })
                else -> panelContent.addView(Button(this).apply {
                    text = "サーバーを起動"
                    setOnClickListener { startServerManual() }
                })
            }
        }
        panelContent.addView(Button(this).apply {
            text = "ファイルを選んで近くの端末へ送信"
            setOnClickListener {
                pickLocalFile(localStartDir()) { file -> discoverAndSend(listOf(file)) }
            }
        })

        panelSectionTitle("LAN検索")
        panelContent.addView(TextView(this).apply {
            text = "同じWi-Fi（LAN）の中にある共有フォルダ（SMB）やFTP・WebDAVサーバーを探します。"
            textSize = 13f
        })
        panelContent.addView(Button(this).apply {
            text = "LANを検索"
            setOnClickListener { scanLan() }
        })

        panelSectionTitle("接続先（SMB / FTP / WebDAV）")
        val conns = ConnStore.load(this).filter { !it.isCloudConn() }
        if (conns.isEmpty()) {
            panelContent.addView(TextView(this).apply {
                text = "接続先がまだありません。下のボタンから追加してください。Google Drive・Dropbox・OneDrive・WebDAV対応クラウド・S3互換ストレージはホームの「クラウド」から接続できます。"
                textSize = 13f
            })
        }
        conns.forEach { conn ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(8), dp(4), dp(8))
                background = selectableBg()
                isClickable = true
                setOnClickListener { connectRemote(conn) }
                setOnLongClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle(conn.name)
                        .setItems(arrayOf("編集", "削除")) { _, which ->
                            when (which) {
                                0 -> editConnection(conn)
                                1 -> {
                                    val list = ConnStore.load(this@MainActivity)
                                    list.removeAll { it.id == conn.id }
                                    ConnStore.save(this@MainActivity, list)
                                    renderNetwork()
                                }
                            }
                        }
                        .show()
                    true
                }
            }
            val iconBg = FrameLayout(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(0xFF42A5F5.toInt())
                }
                addView(PictoView(context, "network"), FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
            }
            row.addView(iconBg, LinearLayout.LayoutParams(dp(44), dp(44)))
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, 0, 0)
            }
            texts.addView(TextView(this).apply { text = conn.name; textSize = 15f; maxLines = 1 })
            texts.addView(TextView(this).apply {
                text = "${conn.typeLabel()}  ·  ${conn.host}${if (conn.path.isNotEmpty()) "  ·  ${conn.path}" else ""}"
                textSize = 12f
                maxLines = 1
            })
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            panelContent.addView(row)
        }
        panelContent.addView(Button(this).apply {
            text = "接続を追加"
            setOnClickListener { editConnection(null) }
        })
    }

    private var receiveDialogShowing = false
    // ユーザーが受信画面を閉じたリクエストは、同じリクエストの間は自動で再表示しない
    // （通知をタップしたときだけ開き直す）。閉じても1秒ごとに開き直す不具合の修正。
    private var dismissedPendingId = ""
    private val pendingWatchHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val pendingWatch = object : Runnable {
        override fun run() {
            if (FileServerService.running && FileServerService.pendingState == "waiting" &&
                !receiveDialogShowing && FileServerService.pendingId != dismissedPendingId
            ) {
                showServerQr()
            }
            pendingWatchHandler.postDelayed(this, 1000)
        }
    }

    private fun showServerQr() {
        val url = FileServerService.url + "?pin=" + FileServerService.pin
        val bitmap = try {
            val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(url, com.google.zxing.BarcodeFormat.QR_CODE, 512, 512)
            val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.RGB_565)
            for (x in 0 until 512) for (y in 0 until 512) {
                bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            }
            bmp
        } catch (e: Exception) { null }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        if (bitmap != null) {
            layout.addView(ImageView(this).apply {
                setImageBitmap(bitmap)
                layoutParams = LinearLayout.LayoutParams(dp(240), dp(240))
            })
        }
        layout.addView(TextView(this).apply {
            text = "受信待機中： ${android.os.Build.MODEL}\n${FileServerService.url}\nPIN： ${FileServerService.pin}"
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        })
        val pendingText = TextView(this).apply {
            text = "近くのNarra.Filesから送信されると、ここに確認が表示されます。"
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        }
        layout.addView(pendingText)
        val pendingButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        pendingButtons.addView(Button(this).apply {
            text = "許可する"
            setOnClickListener { FileServerService.acceptPending() }
        })
        pendingButtons.addView(Button(this).apply {
            text = "拒否する"
            setOnClickListener { FileServerService.rejectPending() }
        })
        layout.addView(pendingButtons)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var lastShownState = ""
        val poll = object : Runnable {
            override fun run() {
                val state = FileServerService.pendingState
                if (state != lastShownState) {
                    lastShownState = state
                    when (state) {
                        "waiting" -> {
                            pendingText.text = "${FileServerService.pendingSender} から送信リクエスト\n" +
                                FileServerService.pendingFiles.joinToString("\n")
                            pendingButtons.visibility = View.VISIBLE
                        }
                        "accepted" -> {
                            pendingText.text = "受信中…"
                            pendingButtons.visibility = View.GONE
                        }
                        "rejected" -> {
                            pendingText.text = "拒否しました。"
                            pendingButtons.visibility = View.GONE
                        }
                        else -> {
                            pendingText.text = if (FileServerService.lastReceivedCount > 0) {
                                "${FileServerService.lastReceivedCount} 件を受け取りました（Download/NarraShare）"
                            } else {
                                "近くのNarra.Filesから送信されると、ここに確認が表示されます。"
                            }
                            pendingButtons.visibility = View.GONE
                        }
                    }
                }
                handler.postDelayed(this, 700)
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("ファイルを受信")
            .setView(layout)
            .setPositiveButton("閉じる", null)
            .create()
        dialog.setOnDismissListener {
            handler.removeCallbacks(poll)
            receiveDialogShowing = false
            if (FileServerService.pendingState == "waiting") {
                dismissedPendingId = FileServerService.pendingId
            }
        }
        receiveDialogShowing = true
        dialog.show()
        handler.post(poll)
    }

    private fun editConnection(existing: Conn?, prefill: Conn? = null, cloudOnly: Boolean = false, initialType: String? = null, presetNote: String? = null) {
        val types = if (cloudOnly) arrayOf("Google Drive", "Dropbox", "OneDrive", "WebDAV（クラウド）", "S3互換ストレージ")
            else arrayOf("SMB（Windows共有・NAS）", "FTP", "WebDAV（クラウド・NAS）")
        val typeKeys = if (cloudOnly) arrayOf("drive", "dropbox", "onedrive", "dav", "s3")
            else arrayOf("smb", "ftp", "dav")
        var typeIndex = (existing ?: prefill)?.let { typeKeys.indexOf(it.type).coerceAtLeast(0) }
            ?: initialType?.let { typeKeys.indexOf(it).coerceAtLeast(0) } ?: 0

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        // OAuth系（Drive/Dropbox/OneDrive）選択時はサーバー用の入力欄を隠すための控え
        val serverFieldViews = mutableListOf<View>()
        var updateFieldVisibility: () -> Unit = { }
        fun field(label: String, value: String, hint: String = "", password: Boolean = false, serverOnly: Boolean = false): Pair<TextView, EditText> {
            val labelView = TextView(this).apply { text = label; textSize = 13f; setPadding(0, dp(8), 0, 0) }
            layout.addView(labelView)
            val et = EditText(this).apply {
                setText(value)
                this.hint = hint
                isSingleLine = true
                if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            layout.addView(et)
            if (serverOnly) {
                serverFieldViews.add(labelView)
                serverFieldViews.add(et)
            }
            return labelView to et
        }
        val typeLabel = TextView(this).apply { text = "種類： ${types[typeIndex]}"; textSize = 14f }
        layout.addView(typeLabel)
        layout.addView(Button(this).apply {
            text = "種類を変更"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("接続の種類")
                    .setItems(types) { _, which ->
                        typeIndex = which
                        typeLabel.text = "種類： ${types[typeIndex]}"
                        updateFieldVisibility()
                    }
                    .show()
            }
        })
        val driveHint = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(8), 0, 0)
        }
        layout.addView(driveHint)
        val (_, nameEt) = field("名前", existing?.name ?: prefill?.name ?: "", "例: 自宅NAS")
        val (hostLabel, hostEt) = field("ホスト名 / IPアドレス", existing?.host ?: prefill?.host ?: "", "例: 192.168.1.10", serverOnly = true)
        val (portLabel, portEt) = field("ポート（空欄で標準）", (existing?.port ?: prefill?.port)?.takeIf { it > 0 }?.toString() ?: "", "SMB:445 FTP:21 WebDAV:80/443", serverOnly = true)
        val (userLabel, userEt) = field("ユーザー名（空欄でゲスト/匿名）", existing?.user ?: prefill?.user ?: "", serverOnly = true)
        val (passLabel, passEt) = field("パスワード", existing?.pass ?: prefill?.pass ?: "", password = true, serverOnly = true)
        val (pathLabel, pathEt) = field("共有名 / パス", existing?.path ?: prefill?.path ?: "", "SMBは共有フォルダ名、WebDAVは /dav/files/ のようなパス", serverOnly = true)
        val regionInitial = (existing ?: prefill)?.takeIf { it.type == "s3" }?.extra ?: ""
        val (regionLabel, regionEt) = field("リージョン", regionInitial, "例: us-west-004 / auto（R2）", serverOnly = true)
        val tlsCheck = CheckBox(this).apply {
            text = "HTTPSを使う（WebDAV）"
            isChecked = existing?.useTls ?: prefill?.useTls ?: false
        }
        layout.addView(tlsCheck)
        serverFieldViews.add(tlsCheck)
        // ダウンロード保存先は全接続タイプ共通（OAuth系でも表示する）
        val (_, dlDirEt) = field(
            "ダウンロード保存先（空欄でダウンロードフォルダ）",
            existing?.dlDir ?: prefill?.dlDir ?: "",
            "例: /storage/emulated/0/Download/Dropbox"
        )
        layout.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(Button(this@MainActivity).apply {
                text = "フォルダを選ぶ"
                setOnClickListener {
                    val start = File(dlDirEt.text.toString().trim()).takeIf { it.isDirectory }
                        ?: localStartDir()
                    pickFolder(start) { picked -> dlDirEt.setText(picked.absolutePath) }
                }
            })
            addView(Button(this@MainActivity).apply {
                text = "空欄に戻す"
                setOnClickListener { dlDirEt.setText("") }
            })
        })
        updateFieldVisibility = {
            val type = typeKeys[typeIndex]
            val isOAuth = type in CLOUD_TYPES
            serverFieldViews.forEach { it.visibility = if (isOAuth) View.GONE else View.VISIBLE }
            // ポートはS3では使わない（エンドポイントURLに含める）。リージョンはS3のみ。
            // HTTPSチェックはWebDAVのみ。
            val portVisibility = if (!isOAuth && type != "s3") View.VISIBLE else View.GONE
            portLabel.visibility = portVisibility
            portEt.visibility = portVisibility
            val regionVisibility = if (type == "s3") View.VISIBLE else View.GONE
            regionLabel.visibility = regionVisibility
            regionEt.visibility = regionVisibility
            tlsCheck.visibility = if (type == "dav") View.VISIBLE else View.GONE
            when (type) {
                "s3" -> {
                    hostLabel.text = "エンドポイントURL"
                    hostEt.hint = "例: https://s3.us-west-004.backblazeb2.com"
                    userLabel.text = "アクセスキーID"
                    passLabel.text = "シークレットアクセスキー"
                    pathLabel.text = "バケット名"
                    pathEt.hint = "例: my-bucket"
                }
                "dav" -> {
                    hostLabel.text = if (cloudOnly) "サーバー（ホスト名）" else "ホスト名 / IPアドレス"
                    hostEt.hint = "例: app.koofr.net"
                    userLabel.text = "ユーザー名 / ID"
                    passLabel.text = "パスワード（アプリ専用パスワードの場合があります）"
                    pathLabel.text = "パス"
                    pathEt.hint = "例: dav/Koofr"
                }
                else -> {
                    hostLabel.text = "ホスト名 / IPアドレス"
                    hostEt.hint = "例: 192.168.1.10"
                    userLabel.text = "ユーザー名（空欄でゲスト/匿名）"
                    passLabel.text = "パスワード"
                    pathLabel.text = "共有名 / パス"
                    pathEt.hint = "SMBは共有フォルダ名、WebDAVは /dav/files/ のようなパス"
                }
            }
            driveHint.text = when (type) {
                "dropbox" -> "Dropboxはホスト名などの入力は不要です。保存した後、接続をタップするとブラウザでDropboxの認可画面が出ます。"
                "onedrive" -> "OneDriveはホスト名などの入力は不要です。保存した後、接続をタップするとブラウザでMicrosoftアカウントの認可画面が出ます。"
                "drive" -> "Google Driveはホスト名などの入力は不要です。保存した後、接続をタップするとGoogleアカウントの認可画面が出ます。"
                "s3" -> "Backblaze B2 / Wasabi / Cloudflare R2 / MinIOなどのS3互換ストレージに接続します。エンドポイント例: B2は https://s3.us-west-004.backblazeb2.com（リージョン us-west-004）、Wasabiは https://s3.ap-northeast-1.wasabisys.com（リージョン ap-northeast-1）、R2は https://アカウントID.r2.cloudflarestorage.com（リージョン auto）。バケットは先に各サービス側で作成してください。シークレットアクセスキーは端末内にのみ保存されます。"
                "dav" -> presetNote ?: if (cloudOnly) "WebDAV対応のクラウドストレージに接続します。サービスによってはアプリ専用パスワードが必要です。" else ""
                else -> presetNote ?: ""
            }
            driveHint.visibility = if (driveHint.text.isEmpty()) View.GONE else View.VISIBLE
            if (!isOAuth && hostEt.text.toString() in CLOUD_TYPES) hostEt.setText("")
        }
        updateFieldVisibility()

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "接続を追加" else "接続を編集")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("保存") { _, _ ->
                val type = typeKeys[typeIndex]
                val isOAuth = type in CLOUD_TYPES
                val host = hostEt.text.toString().trim()
                if (host.isEmpty() && !isOAuth) {
                    toast(if (type == "s3") "エンドポイントURLを入力してください" else "ホスト名を入力してください")
                    return@setPositiveButton
                }
                val path = pathEt.text.toString().trim().trim('/')
                if (type == "s3" && path.isEmpty()) {
                    toast("バケット名を入力してください")
                    return@setPositiveButton
                }
                val extra = when {
                    type == "s3" -> regionEt.text.toString().trim().ifEmpty { "us-east-1" }
                    type == "dav" && cloudOnly -> "cloud"
                    type == "dav" -> existing?.extra ?: prefill?.extra ?: ""
                    else -> ""
                }
                val conn = Conn(
                    id = existing?.id ?: System.currentTimeMillis(),
                    type = type,
                    name = nameEt.text.toString().trim().ifEmpty {
                        when (type) {
                            "drive" -> "Google Drive"
                            "dropbox" -> "Dropbox"
                            "onedrive" -> "OneDrive"
                            "s3" -> "S3互換ストレージ"
                            else -> host
                        }
                    },
                    host = if (isOAuth) type else if (type == "s3") host.trimEnd('/') else host,
                    port = if (type == "s3") 0 else portEt.text.toString().trim().toIntOrNull() ?: 0,
                    user = userEt.text.toString().trim(),
                    pass = passEt.text.toString(),
                    path = path,
                    useTls = if (type == "dav") tlsCheck.isChecked else false,
                    extra = extra,
                    dlDir = dlDirEt.text.toString().trim()
                )
                val list = ConnStore.load(this)
                list.removeAll { it.id == conn.id }
                list.add(conn)
                ConnStore.save(this, list)
                if (panelKind == "cloud") renderCloud() else renderNetwork()
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun connectRemote(conn: Conn) {
        if (conn.type == "drive") {
            DriveSession.appContext = applicationContext
            authorizeDrive { doConnectRemote(conn) }
            return
        }
        if (conn.type == "dropbox" || conn.type == "onedrive") {
            CloudSession.appContext = applicationContext
            if (CloudTokenStore.load(this, conn.type, conn.id) != null) {
                doConnectRemote(conn)
            } else {
                startCloudOAuth(conn)
            }
            return
        }
        doConnectRemote(conn)
    }

    private fun startCloudOAuth(conn: Conn) {
        val registered = when (conn.type) {
            "dropbox" -> DropboxAuth.APP_KEY.isNotEmpty()
            "onedrive" -> OneDriveAuth.CLIENT_ID.isNotEmpty()
            else -> false
        }
        if (!registered) {
            toastLong("このクラウドサービスの登録がまだ完了していません")
            return
        }
        val verifier = Pkce.newVerifier()
        val state = Pkce.newState()
        CloudTokenStore.savePending(this, conn.type, conn.id, state, verifier)
        val url = when (conn.type) {
            "dropbox" -> DropboxAuth.authorizeUrl(state, verifier)
            else -> OneDriveAuth.authorizeUrl(state, verifier)
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            CloudTokenStore.clearPending(this)
            toastLong("認可画面を開けませんでした： ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun handleOAuthIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "narrafiles" || data.host != "oauth") return
        val provider = data.pathSegments.firstOrNull() ?: return
        if (provider != "dropbox" && provider != "onedrive") return
        val pending = CloudTokenStore.loadPending(this)
        CloudTokenStore.clearPending(this)
        val error = data.getQueryParameter("error")
        if (error != null) {
            toastLong("認可が完了しませんでした（$error）")
            return
        }
        val code = data.getQueryParameter("code")
        val state = data.getQueryParameter("state")
        if (code.isNullOrEmpty() || pending == null || pending.provider != provider || pending.state != state) {
            toastLong("認可の確認に失敗しました。もう一度接続をタップしてください")
            return
        }
        CloudSession.appContext = applicationContext
        workPool.execute {
            try {
                val tokens = when (provider) {
                    "dropbox" -> DropboxAuth.exchangeCode(code, pending.verifier)
                    else -> OneDriveAuth.exchangeCode(code, pending.verifier)
                }
                CloudTokenStore.save(this, provider, pending.connId, tokens)
                val conn = ConnStore.load(this).firstOrNull { it.id == pending.connId && it.type == provider }
                runOnUiThread {
                    if (conn != null) {
                        openSpecialTab(CLOUD_TAB)
                        doConnectRemote(conn)
                    } else {
                        toastLong("接続先が見つかりませんでした。クラウド画面から選び直してください")
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    toastLong("認可に失敗しました： ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun authorizeDrive(onToken: (String) -> Unit) {
        DriveSession.appContext = applicationContext
        val client = Identity.getAuthorizationClient(this)
        client.authorize(DriveSession.authorizationRequest())
            .addOnSuccessListener { result ->
                if (result.hasResolution()) {
                    val pending = result.pendingIntent
                    if (pending != null) {
                        pendingDriveAuth = onToken
                        driveAuthLauncher.launch(
                            IntentSenderRequest.Builder(pending.intentSender).build()
                        )
                    } else {
                        toastLong("Google Driveの認可画面を開けませんでした")
                    }
                } else {
                    val token = result.accessToken
                    if (token != null) {
                        DriveSession.accessToken = token
                        onToken(token)
                    } else {
                        toastLong("Google Driveの認可が完了しませんでした")
                    }
                }
            }
            .addOnFailureListener { e ->
                toastLong("Google Driveの認可に失敗しました： ${e.message ?: e.javaClass.simpleName}")
            }
    }

    private fun doConnectRemote(conn: Conn) {
        closeRemote()
        val (dialog, update) = showProgress("${conn.name} に接続中")
        workPool.execute {
            try {
                update("接続しています…")
                val client = createRemoteClient(conn)
                val entries = client.list("")
                runOnUiThread {
                    dialog.dismiss()
                    remoteClient = client
                    remoteConn = conn
                    remotePath = ""
                    remoteEntries = entries
                    panelKind = "remote"
                    showPanel(conn.name)
                    renderRemote()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    dialog.dismiss()
                    toastLong("接続に失敗しました： ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun closeRemote() {
        val client = remoteClient
        remoteClient = null
        remoteConn = null
        remotePath = ""
        remoteEntries = emptyList()
        if (client != null) workPool.execute { try { client.close() } catch (e: Exception) { } }
    }

    private fun loadRemote() {
        val client = remoteClient ?: return
        val path = remotePath
        val (dialog, update) = showProgress("読み込み中")
        workPool.execute {
            try {
                update("一覧を取得しています…")
                val entries = client.list(path)
                runOnUiThread {
                    dialog.dismiss()
                    // 一覧は保持しておき、表示中（ネットワークタブのリモート画面）のときだけ描き直す
                    remoteEntries = entries
                    if (panelKind == "remote" && screen == Screen.PANEL) {
                        renderRemote()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    dialog.dismiss()
                    toastLong("取得に失敗しました： ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun renderRemote(entries: List<RemoteEntry> = remoteEntries) {
        panelContent.removeAllViews()
        panelContent.addView(TextView(this).apply {
            text = "/$remotePath"
            textSize = 13f
            setPadding(0, dp(4), 0, dp(6))
        })
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(Button(this).apply {
            text = "アップロード"
            setOnClickListener { uploadToRemote() }
        })
        btnRow.addView(Button(this).apply {
            text = "新規フォルダ"
            setOnClickListener { remoteMkdir() }
        })
        btnRow.addView(Button(this).apply {
            text = "更新"
            setOnClickListener { loadRemote() }
        })
        panelContent.addView(btnRow)

        if (entries.isEmpty()) {
            panelContent.addView(TextView(this).apply {
                text = "（空のフォルダです）"
                textSize = 13f
                setPadding(0, dp(10), 0, 0)
            })
        }
        entries.forEach { entry ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(7), dp(4), dp(7))
                background = selectableBg()
                isClickable = true
                setOnClickListener {
                    if (entry.isDir) {
                        remotePath = entry.path
                        loadRemote()
                    } else {
                        remoteEntryMenu(entry)
                    }
                }
                setOnLongClickListener { remoteEntryMenu(entry); true }
            }
            val iconBg = FrameLayout(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(if (entry.isDir) 0xFF3E8FE0.toInt() else 0xFF90A4AE.toInt())
                }
                addView(PictoView(context, if (entry.isDir) "folder" else "doc"), FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
            }
            row.addView(iconBg, LinearLayout.LayoutParams(dp(44), dp(44)))
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, 0, 0)
            }
            texts.addView(TextView(this).apply { text = entry.name; textSize = 15f; maxLines = 1 })
            if (!entry.isDir) {
                texts.addView(TextView(this).apply {
                    text = Util.formatSize(entry.size)
                    textSize = 12f
                    maxLines = 1
                })
            }
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            panelContent.addView(row)
        }
    }

    private fun remoteEntryMenu(entry: RemoteEntry) {
        val items = if (entry.isDir) arrayOf("開く", "名前変更", "削除") else arrayOf("ダウンロード", "名前変更", "削除")
        AlertDialog.Builder(this)
            .setTitle(entry.name)
            .setItems(items) { _, which ->
                when {
                    entry.isDir && which == 0 -> { remotePath = entry.path; loadRemote() }
                    !entry.isDir && which == 0 -> downloadRemote(entry)
                    which == 1 -> remoteRename(entry)
                    which == 2 -> remoteDelete(entry)
                }
            }
            .show()
    }

    private fun downloadRemote(entry: RemoteEntry) {
        val client = remoteClient ?: return
        // 保存先は接続ごとに設定されたフォルダ。未設定なら最後に開いていた
        // ローカルフォルダ（ネットワークタブ表示中でもそこへ保存する）。
        // 設定先が作れない・書き込めない場合は従来の保存先にフォールバックする。
        var destDir = File(Environment.getExternalStorageDirectory(), "Download")
        var dlDirFallback = false
        val configuredDlDir = remoteConn?.dlDir?.trim().orEmpty()
        if (configuredDlDir.isNotEmpty()) {
            val dir = File(configuredDlDir)
            if ((dir.isDirectory || dir.mkdirs()) && dir.canWrite()) {
                destDir = dir
            } else {
                dlDirFallback = true
            }
        }
        val dest = Util.uniqueName(destDir, entry.name)
        val (dialog, update) = showProgress("ダウンロード中")
        workPool.execute {
            try {
                val ok = client.download(entry.path, dest, entry.size) { done, total ->
                    update("${entry.name}  ${Util.formatSize(done)}${if (total > 0) " / " + Util.formatSize(total) else ""}")
                }
                runOnUiThread {
                    dialog.dismiss()
                    if (ok) {
                        if (dlDirFallback) {
                            toastLong("設定した保存先を使えないため、${destDir.name} に保存しました： ${dest.name}")
                        } else {
                            toastLong("${destDir.name} に保存しました： ${dest.name}")
                        }
                        prefs.pushRecentFile(dest.absolutePath)
                    } else {
                        dest.delete()
                        toastLong("ダウンロードに失敗しました")
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    dialog.dismiss()
                    dest.delete()
                    toastLong("ダウンロードに失敗しました： ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun uploadToRemote() {
        val client = remoteClient ?: return
        pickLocalFile(localStartDir()) { file ->
            val remoteDest = joinRemote(remotePath, file.name)
            val (dialog, update) = showProgress("アップロード中")
            workPool.execute {
                try {
                    val ok = client.upload(file, remoteDest) { done, total ->
                        update("${file.name}  ${Util.formatSize(done)} / ${Util.formatSize(total)}")
                    }
                    runOnUiThread {
                        dialog.dismiss()
                        if (ok) {
                            toast("アップロードしました： ${file.name}")
                            loadRemote()
                        } else toastLong("アップロードに失敗しました")
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        dialog.dismiss()
                        toastLong("アップロードに失敗しました： ${e.message ?: e.javaClass.simpleName}")
                    }
                }
            }
        }
    }

    private fun remoteMkdir() {
        val client = remoteClient ?: return
        val input = EditText(this).apply { hint = "フォルダ名"; isSingleLine = true }
        AlertDialog.Builder(this)
            .setTitle("新規フォルダ")
            .setView(input)
            .setPositiveButton("作成") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                workPool.execute {
                    val ok = try { client.mkdir(joinRemote(remotePath, name)) } catch (e: Exception) { false }
                    runOnUiThread {
                        if (ok) loadRemote() else toastLong("フォルダの作成に失敗しました")
                    }
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun remoteRename(entry: RemoteEntry) {
        val client = remoteClient ?: return
        val input = EditText(this).apply { setText(entry.name); isSingleLine = true }
        AlertDialog.Builder(this)
            .setTitle("名前変更")
            .setView(input)
            .setPositiveButton("変更") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty() || name == entry.name) return@setPositiveButton
                workPool.execute {
                    val ok = try {
                        client.rename(entry.path, joinRemote(parentRemote(entry.path), name))
                    } catch (e: Exception) { false }
                    runOnUiThread {
                        if (ok) loadRemote() else toastLong("名前変更に失敗しました")
                    }
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun remoteDelete(entry: RemoteEntry) {
        val client = remoteClient ?: return
        AlertDialog.Builder(this)
            .setTitle("削除しますか？")
            .setMessage("「${entry.name}」を接続先から削除します。元に戻せません。")
            .setPositiveButton("削除") { _, _ ->
                workPool.execute {
                    val ok = try { client.delete(entry.path, entry.isDir) } catch (e: Exception) { false }
                    runOnUiThread {
                        if (ok) loadRemote() else toastLong("削除に失敗しました")
                    }
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun pickLocalFile(dir: File, onPick: (File) -> Unit) {
        val children = (dir.listFiles()?.toList() ?: emptyList())
            .filter { prefs.showHidden || !it.name.startsWith(".") }
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
        val labels = mutableListOf<String>()
        if (dir.parentFile != null) labels.add("⬆ 上のフォルダ")
        children.forEach { labels.add(if (it.isDirectory) "📁 ${it.name}" else it.name) }
        AlertDialog.Builder(this)
            .setTitle(dir.name.ifEmpty { dir.absolutePath })
            .setItems(labels.toTypedArray()) { _, which ->
                var idx = which
                if (dir.parentFile != null) {
                    if (which == 0) {
                        pickLocalFile(dir.parentFile!!, onPick)
                        return@setItems
                    }
                    idx = which - 1
                }
                val picked = children[idx]
                if (picked.isDirectory) pickLocalFile(picked, onPick) else onPick(picked)
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    // フォルダだけを辿って選ぶ簡易ダイアログ（ダウンロード保存先の選択用）。
    // 「このフォルダにする」で確定し、フォルダ名タップで中へ入る。
    private fun pickFolder(dir: File, onPick: (File) -> Unit) {
        val children = (dir.listFiles()?.toList() ?: emptyList())
            .filter { it.isDirectory && (prefs.showHidden || !it.name.startsWith(".")) }
            .sortedBy { it.name.lowercase() }
        val labels = mutableListOf<String>()
        if (dir.parentFile != null) labels.add("⬆ 上のフォルダ")
        children.forEach { labels.add("📁 ${it.name}") }
        AlertDialog.Builder(this)
            .setTitle(dir.absolutePath)
            .setItems(labels.toTypedArray()) { _, which ->
                var idx = which
                if (dir.parentFile != null) {
                    if (which == 0) {
                        pickFolder(dir.parentFile!!, onPick)
                        return@setItems
                    }
                    idx = which - 1
                }
                pickFolder(children[idx], onPick)
            }
            .setPositiveButton("このフォルダにする") { _, _ -> onPick(dir) }
            .setNeutralButton("新規フォルダ") { _, _ ->
                val input = EditText(this).apply { hint = "フォルダ名" }
                AlertDialog.Builder(this)
                    .setTitle("新しいフォルダを作成")
                    .setView(input)
                    .setPositiveButton("作成") { _, _ ->
                        val name = input.text.toString().trim()
                        if (name.isEmpty() || name.contains("/") || name.contains("\\")) {
                            toast("フォルダ名を入力してください")
                            pickFolder(dir, onPick)
                        } else {
                            val created = File(dir, name)
                            if (created.isDirectory || created.mkdirs()) {
                                pickFolder(created, onPick)
                            } else {
                                toastLong("フォルダを作成できませんでした")
                                pickFolder(dir, onPick)
                            }
                        }
                    }
                    .setNegativeButton("キャンセル") { _, _ -> pickFolder(dir, onPick) }
                    .show()
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun scanLan() {
        val (dialog, update) = showProgress("LANを検索中") { }
        workPool.execute {
            val found = try {
                LanDiscovery.scan { msg -> update(msg) }
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread {
                dialog.dismiss()
                // 結果は保持しておく。ネットワークタブを表示中のときだけ画面を切り替え、
                // 別のタブを見ているときは画面を奪わずに知らせるだけにする
                lanFound = found
                lanScanned = true
                val showingNetwork = tabs.getOrNull(activeTab) == NETWORK_TAB && screen == Screen.PANEL &&
                    (panelKind == "network" || panelKind == "lan")
                if (showingNetwork) {
                    panelKind = "lan"
                    showPanel("LAN検索の結果")
                    if (found.isEmpty()) renderLanEmpty() else renderLanResults(found)
                } else {
                    panelKind = "lan"
                    toastLong("LAN検索が終わりました。ネットワークタブで結果を確認できます")
                }
            }
        }
    }

    private fun renderLanEmpty() {
        panelContent.removeAllViews()
        panelContent.addView(TextView(this).apply {
            text = "端末が見つかりませんでした。同じWi-Fiに接続しているか、共有フォルダ側の電源や共有設定を確認してください。VPNが有効な場合は、VPNを切ってからもう一度検索すると見つかることがあります。"
            textSize = 13f
            setPadding(0, dp(8), 0, dp(8))
        })
        panelContent.addView(Button(this).apply {
            text = "IPアドレスを指定して接続先を追加"
            setOnClickListener {
                editConnection(null, Conn(0, "smb", "", "", 445, "", "", "", false))
            }
        })
        panelContent.addView(Button(this).apply {
            text = "もう一度検索"
            setOnClickListener { scanLan() }
        })
    }

    private fun renderLanResults(found: List<FoundService>) {
        panelContent.removeAllViews()
        val withService = found.count { it.hasFileService() }
        panelContent.addView(TextView(this).apply {
            text = "${found.size} 台の端末が見つかりました（ファイル共有が見つかったのは $withService 台）。接続したい項目をタップしてください。"
            textSize = 13f
            setPadding(0, dp(4), 0, dp(6))
        })
        found.forEach { host ->
            panelContent.addView(TextView(this).apply {
                text = if (host.hostname.isNotEmpty()) "${host.hostname}  (${host.ip})" else host.ip
                textSize = 15f
                setPadding(0, dp(12), 0, dp(4))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            if (host.smbFound) {
                if (host.smbShares.isNotEmpty()) {
                    host.smbShares.forEach { share ->
                        panelContent.addView(Button(this).apply {
                            text = "SMB共有： $share"
                            setOnClickListener { connectDiscoveredSmb(host.ip, share) }
                        })
                    }
                } else {
                    panelContent.addView(Button(this).apply {
                        text = if (host.smbNeedsAuth) "SMB共有（要ログイン）" else "SMB共有（共有名を入力）"
                        setOnClickListener { askSmbCredentials(host.ip) }
                    })
                }
            }
            if (host.ftp) {
                panelContent.addView(Button(this).apply {
                    text = "FTPサーバー"
                    setOnClickListener {
                        editConnection(null, Conn(0, "ftp", host.hostname.ifEmpty { host.ip }, host.ip, 21, "", "", "", false))
                    }
                })
            }
            if (host.webdav) {
                panelContent.addView(Button(this).apply {
                    text = "WebDAVサーバー"
                    setOnClickListener {
                        editConnection(null, Conn(0, "dav", host.hostname.ifEmpty { host.ip }, host.ip, host.webdavPort, "", "", "", host.webdavTls))
                    }
                })
            }
            if (!host.hasFileService()) {
                panelContent.addView(TextView(this).apply {
                    text = "ファイル共有（SMB/FTP/WebDAV）は見つかりませんでした。${if (host.httpOpen || host.httpsOpen) "Webページ（ルーターの管理画面など）だけが応答しています。" else ""}共有フォルダがあるはずの端末なら、共有が有効か、同じWi-Fiに接続しているか確認してください。"
                    textSize = 12f
                    setPadding(0, dp(2), 0, dp(4))
                })
                panelContent.addView(Button(this).apply {
                    text = "この端末への接続を手動で追加"
                    setOnClickListener {
                        editConnection(null, Conn(0, "smb", host.hostname.ifEmpty { host.ip }, host.ip, 445, "", "", "", false))
                    }
                })
            }
        }
        panelContent.addView(Button(this).apply {
            text = "IPアドレスを指定して接続先を追加"
            setOnClickListener {
                editConnection(null, Conn(0, "smb", "", "", 445, "", "", "", false))
            }
        })
        panelContent.addView(Button(this).apply {
            text = "もう一度検索"
            setOnClickListener { scanLan() }
        })
    }

    private fun connectDiscoveredSmb(ip: String, share: String) {
        closeRemote()
        val conn = Conn(System.currentTimeMillis(), "smb", "$ip/$share", ip, 445, "", "", share, false)
        val (dialog, update) = showProgress("接続中")
        workPool.execute {
            try {
                update("ゲストで接続しています…")
                val client = createRemoteClient(conn)
                val entries = client.list("")
                val list = ConnStore.load(this)
                // 既存の同じ接続があればダウンロード保存先を引き継ぐ
                val keptDlDir = list.firstOrNull {
                    it.type == "smb" && it.host == ip && it.path == share
                }?.dlDir ?: ""
                val savedConn = if (keptDlDir.isEmpty()) conn else conn.copy(dlDir = keptDlDir)
                list.removeAll { it.type == "smb" && it.host == ip && it.path == share }
                list.add(savedConn)
                ConnStore.save(this, list)
                runOnUiThread {
                    dialog.dismiss()
                    remoteClient = client
                    remoteConn = savedConn
                    remotePath = ""
                    remoteEntries = entries
                    panelKind = "remote"
                    showPanel(savedConn.name)
                    renderRemote()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    dialog.dismiss()
                    askSmbCredentials(ip, share)
                }
            }
        }
    }

    private fun askSmbCredentials(ip: String, share: String = "") {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        fun field(label: String, value: String, password: Boolean = false): EditText {
            layout.addView(TextView(this).apply { text = label; textSize = 13f; setPadding(0, dp(8), 0, 0) })
            val et = EditText(this).apply {
                setText(value)
                isSingleLine = true
                if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            layout.addView(et)
            return et
        }
        val userEt = field("ユーザー名", "")
        val passEt = field("パスワード", "", password = true)
        val shareEt = field("共有名", share)
        AlertDialog.Builder(this)
            .setTitle("$ip へ接続")
            .setView(layout)
            .setPositiveButton("接続") { _, _ ->
                val user = userEt.text.toString().trim()
                val pass = passEt.text.toString()
                val shareName = shareEt.text.toString().trim()
                if (shareName.isEmpty()) {
                    // 共有名が未入力なら、ログイン情報で共有一覧を取得する
                    val (dialog, update) = showProgress("共有フォルダを検索中")
                    workPool.execute {
                        update("共有フォルダの一覧を取得しています…")
                        val shares = LanDiscovery.enumerateSmbShares(ip, user, pass)
                        runOnUiThread {
                            dialog.dismiss()
                            if (shares.isNullOrEmpty()) {
                                toastLong("共有フォルダが見つかりませんでした。ユーザー名とパスワードを確認してください。")
                            } else {
                                AlertDialog.Builder(this@MainActivity)
                                    .setTitle("共有フォルダを選ぶ")
                                    .setItems(shares.toTypedArray()) { _, which ->
                                        saveAndConnectSmb(ip, shares[which], user, pass)
                                    }
                                    .show()
                            }
                        }
                    }
                } else {
                    saveAndConnectSmb(ip, shareName, user, pass)
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun saveAndConnectSmb(ip: String, share: String, user: String, pass: String) {
        val list = ConnStore.load(this)
        // 既存の同じ接続があればダウンロード保存先を引き継ぐ
        val keptDlDir = list.firstOrNull {
            it.type == "smb" && it.host == ip && it.path == share
        }?.dlDir ?: ""
        val conn = Conn(
            System.currentTimeMillis(), "smb", "$ip/$share", ip, 445, user, pass, share, false,
            dlDir = keptDlDir
        )
        list.removeAll { it.type == "smb" && it.host == ip && it.path == share }
        list.add(conn)
        ConnStore.save(this, list)
        connectRemote(conn)
    }

    private fun sendSelectedToNearby() {
        val files = selectedFiles().filter { it.isFile }
        if (files.isEmpty()) {
            toast("ファイルを選択してください（フォルダは送信できません）")
            return
        }
        discoverAndSend(files)
    }

    private fun discoverAndSend(files: List<File>) {
        val nsd = getSystemService(NsdManager::class.java)
        val found = mutableListOf<NsdServiceInfo>()
        val labels = mutableListOf<String>()
        val listView = android.widget.ListView(this)
        val adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        listView.adapter = adapter
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        layout.addView(TextView(this).apply {
            text = "送信先で Narra.Files のサーバーを起動しておいてください。見つかった端末をタップすると送信します。"
            textSize = 13f
        })
        layout.addView(listView)
        val dialog = AlertDialog.Builder(this)
            .setTitle("近くの端末へ送信")
            .setView(layout)
            .setNegativeButton("キャンセル", null)
            .create()
        // 自分自身の端末は送信先に出さない。IPは解決のたびに取り直し、
        // IPv6のゾーン表記（%wlan0等）やIPv4-mapped表記の違いでも自機と判定する
        fun normalizeAddr(addr: java.net.InetAddress?): String? {
            val raw = addr?.hostAddress ?: return null
            return raw.substringBefore('%').removePrefix("::ffff:").lowercase()
        }
        fun isOwnAddress(addr: java.net.InetAddress?): Boolean {
            val target = normalizeAddr(addr) ?: return false
            return try {
                val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
                var own = false
                while (interfaces.hasMoreElements() && !own) {
                    val addrs = interfaces.nextElement().inetAddresses
                    while (addrs.hasMoreElements()) {
                        if (normalizeAddr(addrs.nextElement()) == target) { own = true; break }
                    }
                }
                own
            } catch (e: Exception) { false }
        }
        // NSDの名前解決は同時に複数走らせると失敗することがあるため、1件ずつ順に解決する
        // （自機と相手が同時に見つかると、相手の解決が失敗して一覧に出ない場合があった）
        val resolveQueue = java.util.ArrayDeque<NsdServiceInfo>()
        val resolveRetried = mutableSetOf<String>()
        val resolveLock = Any()
        var resolving = false
        fun pumpResolve() {
            val next = synchronized(resolveLock) {
                if (resolving) return
                val n = resolveQueue.poll() ?: return
                resolving = true
                n
            }
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(si: NsdServiceInfo, code: Int) {
                    synchronized(resolveLock) {
                        resolving = false
                        // 別の解決と重なって失敗した場合は一度だけ並び直す
                        if (code == NsdManager.FAILURE_ALREADY_ACTIVE && resolveRetried.add(si.serviceName)) {
                            resolveQueue.addLast(si)
                        }
                    }
                    pumpResolve()
                }
                override fun onServiceResolved(si: NsdServiceInfo) {
                    synchronized(resolveLock) { resolving = false }
                    if (!isOwnAddress(si.host)) {
                        runOnUiThread {
                            // 同じ機種名の端末が複数あっても出るよう、名前ではなく接続先で重複判定する
                            val key = "${si.host?.hostAddress}:${si.port}"
                            if (found.none { "${it.host?.hostAddress}:${it.port}" == key }) {
                                found.add(si)
                                labels.add("${si.serviceName}  (${si.host?.hostAddress ?: ""})")
                                adapter.notifyDataSetChanged()
                            }
                        }
                    }
                    pumpResolve()
                }
            })
        }
        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) { }
            override fun onDiscoveryStopped(type: String) { }
            override fun onServiceFound(service: NsdServiceInfo) {
                synchronized(resolveLock) { resolveQueue.addLast(service) }
                pumpResolve()
            }
            override fun onServiceLost(service: NsdServiceInfo) {
                // 見つからなくなった端末は一覧からも消す（古い送信先をタップさせない）
                runOnUiThread {
                    val idx = found.indexOfFirst { it.serviceName == service.serviceName }
                    if (idx >= 0) {
                        found.removeAt(idx)
                        labels.removeAt(idx)
                        adapter.notifyDataSetChanged()
                    }
                }
            }
            override fun onStartDiscoveryFailed(type: String, code: Int) { }
            override fun onStopDiscoveryFailed(type: String, code: Int) { }
        }
        listView.setOnItemClickListener { _, _, position, _ ->
            val service = found.getOrNull(position) ?: return@setOnItemClickListener
            val host = service.host?.hostAddress ?: return@setOnItemClickListener
            dialog.dismiss()
            requestSendApproval(host, service.port, files)
        }
        dialog.setOnDismissListener {
            try { nsd.stopServiceDiscovery(discoveryListener) } catch (e: Exception) { }
        }
        dialog.show()
        try {
            nsd.discoverServices("_narra._tcp", NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        } catch (e: Exception) {
            toastLong("端末の検索を開始できませんでした")
        }
    }

    private fun requestSendApproval(host: String, port: Int, files: List<File>) {
        val (dialog, update) = showProgress("送信リクエスト中")
        update("相手の許可を待っています…")
        workPool.execute {
            try {
                val client = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val builder = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
                builder.addFormDataPart("sender", "Narra.Files (${android.os.Build.MODEL})")
                builder.addFormDataPart("count", files.size.toString())
                files.forEachIndexed { index, file ->
                    builder.addFormDataPart("name$index", java.net.URLEncoder.encode(file.name, "UTF-8"))
                    builder.addFormDataPart("size$index", file.length().toString())
                }
                val req = okhttp3.Request.Builder().url("http://$host:$port/send-request")
                    .post(builder.build()).build()
                val id = client.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) throw IllegalStateException("リクエストに失敗しました")
                    res.body?.string()?.trim() ?: ""
                }
                if (id.isEmpty() || id == "error") throw IllegalStateException("リクエストに失敗しました")
                if (id == "busy") {
                    // 相手は別の受信が進行中。許可待ちはせずPIN送信に切り替える
                    runOnUiThread {
                        dialog.dismiss()
                        toastLong("相手は受信中です。PINでの送信に切り替えます")
                        askPinAndSend(host, port, files)
                    }
                    return@execute
                }
                var state = "waiting"
                val deadline = System.currentTimeMillis() + 90_000
                while (System.currentTimeMillis() < deadline) {
                    Thread.sleep(1000)
                    val statusReq = okhttp3.Request.Builder().url("http://$host:$port/send-status?id=$id").build()
                    state = client.newCall(statusReq).execute().use { it.body?.string()?.trim() ?: "none" }
                    if (state != "waiting") break
                }
                runOnUiThread {
                    dialog.dismiss()
                    when (state) {
                        "accepted" -> sendFilesHttp(host, port, "", files, id)
                        "rejected" -> toastLong("相手に拒否されました")
                        else -> {
                            toastLong("許可されませんでした。PINでの送信に切り替えます")
                            askPinAndSend(host, port, files)
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    dialog.dismiss()
                    toastLong("リクエストに失敗しました。PINでの送信に切り替えます")
                    askPinAndSend(host, port, files)
                }
            }
        }
    }

    private fun askPinAndSend(host: String, port: Int, files: List<File>) {
        val input = EditText(this).apply {
            hint = "4桁のPIN"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(this)
            .setTitle("送信先のPIN")
            .setView(input)
            .setPositiveButton("送信") { _, _ ->
                val pin = input.text.toString().trim()
                if (pin.isEmpty()) return@setPositiveButton
                sendFilesHttp(host, port, pin, files)
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun notifySendDone(files: List<File>) {
        try {
            val manager = getSystemService(android.app.NotificationManager::class.java)
            val sound = prefs.receiveSound
            val channelId = if (sound) "narra_done_sound" else "narra_done_silent"
            val channel = android.app.NotificationChannel(
                channelId, "送受信の完了",
                if (sound) android.app.NotificationManager.IMPORTANCE_HIGH else android.app.NotificationManager.IMPORTANCE_DEFAULT
            )
            if (!sound) channel.setSound(null, null)
            manager.createNotificationChannel(channel)
            val namesText = files.joinToString("、") { it.name }
            val openIntent = android.app.PendingIntent.getActivity(
                this, 4,
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
            val notification = android.app.Notification.Builder(this, channelId)
                .setContentTitle("${files.size} 件を送信しました")
                .setContentText(namesText)
                .setStyle(android.app.Notification.BigTextStyle().bigText(namesText))
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .build()
            // 同じIDへの上書き通知では音が鳴らないことがあるため、一度消してから出す
            manager.cancel(2004)
            manager.notify(2004, notification)
        } catch (e: Exception) { }
    }

    private fun sendFilesHttp(host: String, port: Int, pin: String, files: List<File>, reqId: String = "") {
        val (dialog, update) = showProgress("送信中")
        workPool.execute {
            try {
                val client = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .writeTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val builder = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
                if (pin.isNotEmpty()) builder.addFormDataPart("pin", pin)
                if (reqId.isNotEmpty()) builder.addFormDataPart("req", reqId)
                files.forEachIndexed { index, file ->
                    update("送信中： ${file.name}")
                    builder.addFormDataPart(
                        "files$index", file.name,
                        file.asRequestBody("application/octet-stream".toMediaType())
                    )
                    builder.addFormDataPart(
                        "name$index",
                        java.net.URLEncoder.encode(file.name, "UTF-8")
                    )
                }
                val request = okhttp3.Request.Builder()
                    .url("http://$host:$port/upload")
                    .post(builder.build())
                    .build()
                client.newCall(request).execute().use { res ->
                    val body = res.body?.string() ?: ""
                    runOnUiThread {
                        dialog.dismiss()
                        if (res.isSuccessful && body.contains("受け取りました")) {
                            clearSelection()
                            notifySendDone(files)
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("送信が完了しました")
                                .setMessage(files.joinToString("\n") { it.name })
                                .setPositiveButton("OK", null)
                                .show()
                        } else {
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("送信に失敗しました")
                                .setMessage(if (reqId.isNotEmpty()) "相手に届きませんでした。" else "相手に届きませんでした。PINを確認してください。")
                                .setPositiveButton("OK", null)
                                .show()
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    dialog.dismiss()
                    toastLong("送信に失敗しました： ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    override fun onBackPressed() {
        when {
            drawerScroll.visibility == View.VISIBLE -> closeDrawer()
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
            screen == Screen.PANEL && panelKind == "lan" -> showNetwork()
            screen == Screen.PANEL && panelKind == "remote" -> {
                if (remotePath.isNotEmpty()) {
                    remotePath = parentRemote(remotePath)
                    loadRemote()
                } else {
                    val wasCloud = remoteConn?.isCloudConn() == true
                    closeRemote()
                    if (wasCloud) showCloud() else showNetwork()
                }
            }
            // 一覧系の画面から戻るときは、ホームで上書きせずアクティブなタブの場所に戻る
            screen == Screen.TRASH || screen == Screen.SEARCH || screen == Screen.CATEGORY || screen == Screen.PANEL -> restoreActiveTab(forBack = true)
            else -> {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            }
        }
    }
}
