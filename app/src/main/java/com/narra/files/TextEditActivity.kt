package com.narra.files

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

// 標準テキストエディタとして使える編集画面（新規作成・名前を付けて保存・検索置換・文字コード判定つき）
class TextEditActivity : AppCompatActivity() {

    private lateinit var editor: LineNumberEditText
    private lateinit var titleView: TextView
    private lateinit var infoView: TextView
    private lateinit var findBar: LinearLayout
    private lateinit var findInput: EditText
    private lateinit var replaceInput: EditText
    private lateinit var scrollWrap: ScrollView
    private lateinit var hScroll: HorizontalScrollView

    private var file: File? = null
    private var uri: Uri? = null
    private var displayName: String = "無題"
    private var original: String = ""
    private var charset: Charset = Charsets.UTF_8
    private var hasBom = false
    private var bomBytes: ByteArray = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private var wrap = true
    private var fontSize = 14f
    // キーストロークごとに全文比較しないための変更フラグ（Undo/Redo直後だけ正確に再計算する）
    private var dirtyFlag = false
    // 読み込み時にCRLFが優勢だったファイルは保存時もCRLFに戻す
    private var useCrlf = false

    // 差分ベースのUndo履歴（全文コピー方式は大ファイルでメモリを圧迫するため）
    private data class Edit(val start: Int, val removed: String, var inserted: String, val selBefore: Int, var time: Long, val firstTime: Long)
    private val undoStack = ArrayDeque<Edit>()
    private val redoStack = ArrayDeque<Edit>()
    private var applyingHistory = false
    private var pendingStart = -1
    private var pendingRemoved = ""
    private var pendingInserted = ""
    private var pendingSel = 0

    companion object {
        private const val MAX_BYTES = 5 * 1024 * 1024
        private const val HISTORY_CHAR_CAP = 2_000_000
        private const val COALESCE_MS = 1500L
        // 統合の上限: 先頭の編集から3秒、または統合後の変更文字数200を超えたら統合を止める
        private const val MERGE_SPAN_MS = 3000L
        private const val MERGE_CHAR_CAP = 200
        private const val DRAFT_MAGIC = 0x4E465244
        private const val DRAFT_NAME = "editor_draft.bin"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        titleView = TextView(this).apply {
            textSize = 15f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        bar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(barButton("保存") { save() })
        bar.addView(barButton("新規") { newFile() })
        bar.addView(barButton("開く") { openDialog() })
        bar.addView(barButton("検索") { toggleFind() })
        bar.addView(barButton("⋮") { menuDialog() })
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))

        findBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        val findRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        findInput = EditText(this).apply { hint = "検索する文字列"; textSize = 13f }
        findRow.addView(findInput, LinearLayout.LayoutParams(0, -2, 1f))
        findRow.addView(barButton("次へ") { findNext() })
        findRow.addView(barButton("閉じる") { findBar.visibility = View.GONE })
        findBar.addView(findRow)
        val replaceRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        replaceInput = EditText(this).apply { hint = "置換後の文字列"; textSize = 13f }
        replaceRow.addView(replaceInput, LinearLayout.LayoutParams(0, -2, 1f))
        replaceRow.addView(barButton("置換") { replaceOne() })
        replaceRow.addView(barButton("すべて置換") { replaceAll() })
        findBar.addView(replaceRow)
        root.addView(findBar, LinearLayout.LayoutParams(-1, -2))

        editor = LineNumberEditText(this).apply {
            gravity = Gravity.TOP or Gravity.START
            textSize = fontSize
            typeface = android.graphics.Typeface.MONOSPACE
            isVerticalScrollBarEnabled = true
        }
        scrollWrap = ScrollView(this)
        hScroll = HorizontalScrollView(this)
        scrollWrap.addView(editor, android.widget.FrameLayout.LayoutParams(-1, -2))
        root.addView(scrollWrap, LinearLayout.LayoutParams(-1, 0, 1f))
        // 空ファイルでも画面いっぱいをタップして入力できるようにする
        scrollWrap.post { editor.minimumHeight = scrollWrap.height }

        infoView = TextView(this).apply {
            textSize = 12f
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }
        root.addView(infoView, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        // ジェスチャー戻るでも未保存確認を確実に出す（onBackPressed上書きに頼らない）
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBack()
            }
        })
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            // 横向きでカメラの穴に文字が重ならないよう、左右はカットアウト分も空ける
            v.setPadding(
                maxOf(bars.left, cut.left),
                maxOf(bars.top, cut.top),
                maxOf(bars.right, cut.right),
                bars.bottom
            )
            insets
        }

        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                if (!applyingHistory && s != null) {
                    pendingStart = start
                    pendingRemoved = s.subSequence(start, start + count).toString()
                    pendingSel = editor.selectionStart.coerceAtLeast(0)
                }
            }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!applyingHistory && s != null && pendingStart >= 0) {
                    pendingInserted = s.subSequence(start, start + count).toString()
                }
            }
            override fun afterTextChanged(s: Editable?) {
                if (!applyingHistory && s != null && pendingStart >= 0) {
                    if (pendingRemoved.isNotEmpty() || pendingInserted.isNotEmpty()) dirtyFlag = true
                    val now = System.currentTimeMillis()
                    pushEdit(Edit(pendingStart, pendingRemoved, pendingInserted, pendingSel, now, now))
                    pendingStart = -1
                    pendingRemoved = ""
                    pendingInserted = ""
                }
                updateInfo()
            }
        })

        if (savedInstanceState != null && restoreState(savedInstanceState)) {
            // 再生成時は未保存の編集を復元する
        } else {
            loadInitial()
        }
        updateInfo()
    }

    // 直前の編集とまとめられるもの（連続入力・IME変換中の更新）は1件に統合する。
    // ただし先頭の編集から3秒を超えた場合と、統合後の変更文字数が200を超える場合は統合を止める
    // （無制限に統合するとUndo1回で数分ぶんの入力が消えてしまうため）
    private fun pushEdit(e: Edit) {
        if (e.removed.isEmpty() && e.inserted.isEmpty()) return
        redoStack.clear()
        val last = undoStack.lastOrNull()
        if (last != null && e.time - last.time <= COALESCE_MS && e.time - last.firstTime <= MERGE_SPAN_MS) {
            val lastEnd = last.start + last.inserted.length
            when {
                // 末尾への連続挿入
                e.removed.isEmpty() && e.start == lastEnd -> {
                    if (last.removed.length + last.inserted.length + e.inserted.length <= MERGE_CHAR_CAP) {
                        last.inserted += e.inserted
                        last.time = e.time
                        trimHistory()
                        return
                    }
                }
                // IME変換中など、直前の挿入範囲内での書き換え
                e.start >= last.start && e.start + e.removed.length <= lastEnd -> {
                    val rel = e.start - last.start
                    val merged = last.inserted.substring(0, rel) + e.inserted +
                        last.inserted.substring(rel + e.removed.length)
                    if (last.removed.length + merged.length <= MERGE_CHAR_CAP) {
                        last.inserted = merged
                        last.time = e.time
                        trimHistory()
                        return
                    }
                }
            }
        }
        undoStack.addLast(e)
        trimHistory()
    }

    // 履歴の合計文字数が上限を超えたら古いものから捨てる（統合後の編集にも適用する）
    private fun trimHistory() {
        var total = undoStack.sumOf { it.removed.length + it.inserted.length }
        while (total > HISTORY_CHAR_CAP && undoStack.size > 1) {
            val dropped = undoStack.removeFirst()
            total -= dropped.removed.length + dropped.inserted.length
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // 本文はBundleに入れず下書きファイルへ書く（大きい本文でTransactionTooLargeExceptionになるため）。
        // Bundleには小さな目印だけを入れる
        val ok = try {
            writeDraft()
            true
        } catch (e: Exception) {
            false
        }
        outState.putBoolean("hasDraft", ok)
    }

    // 下書きファイル形式: magic(int), version(int), 各文字列は「長さ(int)+UTF-8バイト列」
    private fun writeDraft() {
        val text = editor.text.toString()
        val tmp = File(filesDir, DRAFT_NAME + ".tmp")
        DataOutputStream(FileOutputStream(tmp)).use { out ->
            out.writeInt(DRAFT_MAGIC)
            out.writeInt(1)
            out.writeBoolean(file != null)
            if (file != null) writeDraftStr(out, file!!.absolutePath)
            out.writeBoolean(uri != null)
            if (uri != null) writeDraftStr(out, uri!!.toString())
            writeDraftStr(out, displayName)
            writeDraftStr(out, charset.name())
            out.writeBoolean(hasBom)
            out.writeBoolean(useCrlf)
            out.writeInt(editor.selectionStart.coerceAtLeast(0))
            out.writeInt(editor.selectionEnd.coerceAtLeast(0))
            writeDraftStr(out, original)
            writeDraftStr(out, text)
        }
        val dest = File(filesDir, DRAFT_NAME)
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
    }

    private fun writeDraftStr(out: DataOutputStream, s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        out.writeInt(b.size)
        out.write(b)
    }

    private fun readDraftStr(input: DataInputStream): String {
        val len = input.readInt()
        if (len < 0 || len > 64 * 1024 * 1024) throw IllegalStateException("下書きが壊れています")
        val b = ByteArray(len)
        input.readFully(b)
        return String(b, Charsets.UTF_8)
    }

    private fun deleteDraft() {
        try { File(filesDir, DRAFT_NAME).delete() } catch (e: Exception) { }
        try { File(filesDir, DRAFT_NAME + ".tmp").delete() } catch (e: Exception) { }
    }

    private fun restoreState(state: Bundle): Boolean {
        if (!state.getBoolean("hasDraft")) return false
        val draft = File(filesDir, DRAFT_NAME)
        if (!draft.exists()) return false
        return try {
            DataInputStream(FileInputStream(draft)).use { input ->
                if (input.readInt() != DRAFT_MAGIC) return false
                input.readInt() // version
                file = if (input.readBoolean()) File(readDraftStr(input)) else null
                uri = if (input.readBoolean()) Uri.parse(readDraftStr(input)) else null
                displayName = readDraftStr(input)
                charset = try { Charset.forName(readDraftStr(input)) } catch (e: Exception) { Charsets.UTF_8 }
                hasBom = input.readBoolean()
                useCrlf = input.readBoolean()
                val selStart = input.readInt()
                input.readInt() // selEnd（復元時は開始位置のみ使う）
                original = readDraftStr(input)
                val text = readDraftStr(input)
                bomBytes = bomFor(charset)
                applyingHistory = true
                editor.setText(text)
                applyingHistory = false
                undoStack.clear()
                redoStack.clear()
                dirtyFlag = text != original
                titleView.text = displayName
                editor.setSelection(selStart.coerceIn(0, text.length))
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun barButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 12f
            setPadding(dp(4), dp(2), dp(4), dp(2))
            setOnClickListener { action() }
        }

    // ---------- 読み込み ----------

    private fun loadInitial() {
        val path = intent.getStringExtra("path")
        val data = intent.data
        when {
            path != null -> loadFile(File(path))
            data != null -> loadUri(data)
            intent.action == Intent.ACTION_SEND -> {
                val shared = intent.getStringExtra(Intent.EXTRA_TEXT) ?: ""
                displayName = "無題.txt"
                titleView.text = displayName
                applyingHistory = true
                editor.setText(shared)
                applyingHistory = false
                original = ""
                dirtyFlag = shared.isNotEmpty()
                if (shared.isNotEmpty()) {
                    undoStack.clear()
                    redoStack.clear()
                }
            }
            else -> {
                displayName = "無題.txt"
                titleView.text = displayName
                editor.setText("")
                original = ""
            }
        }
    }

    // finishOnFail=false のときは失敗しても画面を閉じず、現在の文書をそのまま残す（「開く」から呼ぶ場合）
    private fun loadFile(f: File, finishOnFail: Boolean = true) {
        if (!f.exists()) {
            Toast.makeText(this, "ファイルが見つかりません", Toast.LENGTH_LONG).show()
            if (finishOnFail) finish()
            return
        }
        if (f.length() > MAX_BYTES) {
            Toast.makeText(this, "ファイルが大きいため開けません（5MBまで）", Toast.LENGTH_LONG).show()
            if (finishOnFail) finish()
            return
        }
        val bytes = try {
            f.readBytes()
        } catch (e: Exception) {
            Toast.makeText(this, "ファイルを読み込めませんでした: " + e.message, Toast.LENGTH_LONG).show()
            if (finishOnFail) finish()
            return
        }
        if (!applyBytes(bytes)) {
            if (finishOnFail) finish()
            return
        }
        file = f
        uri = null
        displayName = f.name
        titleView.text = displayName
    }

    private fun loadUri(u: Uri, finishOnFail: Boolean = true) {
        val bytes = try {
            val stream = contentResolver.openInputStream(u)
                ?: throw IllegalStateException("読み込めませんでした")
            stream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_BYTES) break
                    out.write(buf, 0, n)
                }
                if (total > MAX_BYTES) null else out.toByteArray()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "ファイルを読み込めませんでした: " + e.message, Toast.LENGTH_LONG).show()
            if (finishOnFail) finish()
            return
        }
        if (bytes == null) {
            Toast.makeText(this, "ファイルが大きいため開けません（5MBまで）", Toast.LENGTH_LONG).show()
            if (finishOnFail) finish()
            return
        }
        if (!applyBytes(bytes)) {
            if (finishOnFail) finish()
            return
        }
        uri = u
        file = null
        displayName = queryName(u) ?: "テキスト"
        titleView.text = displayName
    }

    private fun queryName(u: Uri): String? {
        return try {
            contentResolver.query(u, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun bomFor(cs: Charset): ByteArray = when (cs.name()) {
        "UTF-16LE" -> byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        "UTF-16BE" -> byteArrayOf(0xFE.toByte(), 0xFF.toByte())
        "UTF-32LE" -> byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0, 0)
        "UTF-32BE" -> byteArrayOf(0, 0, 0xFE.toByte(), 0xFF.toByte())
        else -> byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    }

    // 文字コードを判定して本文を反映する。未対応の文字コードなら false を返し、現在の文書には触れない
    private fun applyBytes(bytes: ByteArray): Boolean {
        var decodedText: String
        var decodedCharset: Charset
        var decodedBom: Boolean
        when {
            // UTF-32のBOMはUTF-16LEのBOM（FF FE）で始まるため、UTF-16より先に判定する
            bytes.size >= 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() && bytes[2] == 0.toByte() && bytes[3] == 0.toByte() -> {
                val cs = try { Charset.forName("UTF-32LE") } catch (e: Exception) { null }
                if (cs == null) {
                    Toast.makeText(this, "未対応の文字コードです", Toast.LENGTH_LONG).show()
                    return false
                }
                decodedBom = true
                decodedCharset = cs
                decodedText = String(bytes.copyOfRange(4, bytes.size), cs)
            }
            bytes.size >= 4 && bytes[0] == 0.toByte() && bytes[1] == 0.toByte() && bytes[2] == 0xFE.toByte() && bytes[3] == 0xFF.toByte() -> {
                val cs = try { Charset.forName("UTF-32BE") } catch (e: Exception) { null }
                if (cs == null) {
                    Toast.makeText(this, "未対応の文字コードです", Toast.LENGTH_LONG).show()
                    return false
                }
                decodedBom = true
                decodedCharset = cs
                decodedText = String(bytes.copyOfRange(4, bytes.size), cs)
            }
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> {
                decodedBom = true
                decodedCharset = Charset.forName("UTF-16LE")
                decodedText = String(bytes.copyOfRange(2, bytes.size), decodedCharset)
            }
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> {
                decodedBom = true
                decodedCharset = Charset.forName("UTF-16BE")
                decodedText = String(bytes.copyOfRange(2, bytes.size), decodedCharset)
            }
            bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> {
                decodedBom = true
                decodedCharset = Charsets.UTF_8
                decodedText = String(bytes.copyOfRange(3, bytes.size), Charsets.UTF_8)
            }
            else -> {
                decodedBom = false
                val decoded = decode(bytes)
                decodedCharset = decoded.second
                decodedText = decoded.first
            }
        }
        // 改行コード: CRLFが優勢なら保存時にCRLFへ戻す（編集中はLFにそろえる）
        var crlfCount = 0
        var lfOnlyCount = 0
        var i = 0
        while (i < decodedText.length) {
            if (decodedText[i] == '\n') {
                if (i > 0 && decodedText[i - 1] == '\r') crlfCount++ else lfOnlyCount++
            }
            i++
        }
        useCrlf = crlfCount > 0 && crlfCount >= lfOnlyCount
        if (useCrlf) decodedText = decodedText.replace("\r\n", "\n")
        hasBom = decodedBom
        charset = decodedCharset
        bomBytes = bomFor(charset)
        original = decodedText
        applyingHistory = true
        editor.setText(original)
        applyingHistory = false
        undoStack.clear()
        redoStack.clear()
        dirtyFlag = false
        deleteDraft()
        return true
    }

    // BOMなしUTF-16の推定: 先頭約2KBでNULバイトが奇数位置／偶数位置のどちらかに強く偏っていればUTF-16とみなす
    private fun guessUtf16(bytes: ByteArray): Charset? {
        val sample = minOf(bytes.size, 2048)
        val pairs = sample / 2
        if (pairs < 8) return null
        var evenNul = 0
        var oddNul = 0
        for (p in 0 until pairs) {
            if (bytes[p * 2] == 0.toByte()) evenNul++
            if (bytes[p * 2 + 1] == 0.toByte()) oddNul++
        }
        val evenRatio = evenNul.toFloat() / pairs
        val oddRatio = oddNul.toFloat() / pairs
        return when {
            oddRatio > 0.30f && evenRatio < 0.05f -> Charset.forName("UTF-16LE")
            evenRatio > 0.30f && oddRatio < 0.05f -> Charset.forName("UTF-16BE")
            else -> null
        }
    }

    // BOMなしUTF-16らしいものはUTF-16として読み、UTF-8として厳密に読めればUTF-8、
    // 読めなければShift_JIS（Windows-31J）として扱う
    private fun decode(bytes: ByteArray): Pair<String, Charset> {
        guessUtf16(bytes)?.let { cs ->
            return Pair(String(bytes, cs), cs)
        }
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            Pair(decoder.decode(ByteBuffer.wrap(bytes)).toString(), Charsets.UTF_8)
        } catch (e: Exception) {
            val sjis = sjisCharset()
            Pair(String(bytes, sjis), sjis)
        }
    }

    private fun sjisCharset(): Charset =
        try { Charset.forName("windows-31j") } catch (e: Exception) { Charset.forName("Shift_JIS") }

    // 変換できない文字がある場合はnullを返し、保存を中止する（無言で「?」に潰さない）
    private fun encode(text: String): ByteArray? {
        val outText = if (useCrlf) text.replace("\r\n", "\n").replace("\n", "\r\n") else text
        val encoder = charset.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val body = try {
            val bb = encoder.encode(java.nio.CharBuffer.wrap(outText))
            ByteArray(bb.remaining()).also { bb.get(it) }
        } catch (e: Exception) {
            return null
        }
        return if (hasBom) bomBytes + body else body
    }

    // 変換できない文字があるときの逃げ道: UTF-8に切り替えて保存するか選ばせる（無言で置換しない）
    private fun onEncodeFailed(retry: () -> Unit) {
        if (charset == Charsets.UTF_8) {
            Toast.makeText(this, "この文字コード（${charsetLabel()}）では保存できない文字が含まれています", Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("保存できません")
            .setMessage("この文字コード（${charsetLabel()}）では保存できない文字が含まれています。UTF-8で保存しますか？")
            .setPositiveButton("UTF-8で保存する") { _, _ ->
                charset = Charsets.UTF_8
                hasBom = false
                bomBytes = bomFor(charset)
                retry()
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    // 一時ファイルに書いてから置き換える（途中で失敗しても元のファイルが壊れない）
    private fun writeBytesAtomic(target: File, bytes: ByteArray) {
        val dir = target.parentFile
        val tmp = if (dir != null) File(dir, target.name + ".tmp") else File(target.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    // ---------- 保存 ----------

    // 保存が完了したときだけ onSaved を呼ぶ（名前を付けて保存のダイアログ経由でも本文を失わない）
    private fun save(onSaved: (() -> Unit)? = null) {
        val text = editor.text.toString()
        val bytes = encode(text)
        if (bytes == null) {
            onEncodeFailed { save(onSaved) }
            return
        }
        when {
            file != null -> {
                try {
                    writeBytesAtomic(file!!, bytes)
                    original = text
                    dirtyFlag = false
                    deleteDraft()
                    Toast.makeText(this, "保存しました", Toast.LENGTH_SHORT).show()
                    updateInfo()
                    onSaved?.invoke()
                } catch (e: Exception) {
                    Toast.makeText(this, "保存に失敗しました: " + e.message, Toast.LENGTH_LONG).show()
                }
            }
            uri != null -> {
                try {
                    try {
                        contentResolver.openOutputStream(uri!!, "wt")?.use { it.write(bytes) }
                            ?: throw IllegalStateException("保存先を開けませんでした")
                    } catch (e: Exception) {
                        // "w" では古い末尾が残ることがあるため、書いた長さまで切り詰める
                        val pfd = contentResolver.openFileDescriptor(uri!!, "w")
                            ?: throw IllegalStateException("保存先を開けませんでした")
                        ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
                            out.write(bytes)
                            out.channel.truncate(bytes.size.toLong())
                        }
                    }
                    original = text
                    dirtyFlag = false
                    deleteDraft()
                    Toast.makeText(this, "保存しました", Toast.LENGTH_SHORT).show()
                    updateInfo()
                    onSaved?.invoke()
                } catch (e: Exception) {
                    Toast.makeText(this, "保存に失敗しました: " + e.message, Toast.LENGTH_LONG).show()
                }
            }
            else -> saveAsDialog(onSaved)
        }
    }

    private fun saveAsDialog(onSaved: (() -> Unit)? = null) {
        val input = EditText(this).apply {
            setText(if (displayName == "無題.txt") "新規テキスト.txt" else displayName)
            setSelection(text.length)
        }
        val startDir = intent.getStringExtra("dir")?.let { File(it) }
        val folderLabels = mutableListOf<String>()
        val folderDirs = mutableListOf<File>()
        // 編集中ファイルのフォルダも選べるようにする
        file?.parentFile?.let {
            folderLabels.add("現在のファイルのフォルダ（${it.name}）")
            folderDirs.add(it)
        }
        if (startDir != null && folderDirs.none { it.absolutePath == startDir.absolutePath }) {
            folderLabels.add("現在のフォルダ（${startDir.name}）")
            folderDirs.add(startDir)
        }
        folderLabels.add("Downloadフォルダ")
        folderDirs.add(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS))
        folderLabels.add("ストレージ直下")
        folderDirs.add(Environment.getExternalStorageDirectory())
        folderLabels.add("Documentsフォルダ")
        folderDirs.add(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS))
        var folderIndex = 0
        AlertDialog.Builder(this)
            .setTitle("名前を付けて保存")
            .setView(input)
            .setSingleChoiceItems(folderLabels.toTypedArray(), 0) { _, which -> folderIndex = which }
            .setPositiveButton("保存") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty() || name.contains('/') || name.contains('\\') || name == "." || name == "..") {
                    Toast.makeText(this, "ファイル名を確認してください", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val dir = folderDirs[folderIndex]
                val target = File(dir, name)
                if (target.exists()) {
                    AlertDialog.Builder(this)
                        .setTitle("上書きしますか？")
                        .setMessage("「${target.name}」は既に存在します。上書きしますか？")
                        .setPositiveButton("上書きする") { _, _ -> writeTo(target, onSaved) }
                        .setNegativeButton("キャンセル", null)
                        .show()
                } else {
                    writeTo(target, onSaved)
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun writeTo(target: File, onSaved: (() -> Unit)? = null) {
        val text = editor.text.toString()
        val bytes = encode(text)
        if (bytes == null) {
            onEncodeFailed { writeTo(target, onSaved) }
            return
        }
        try {
            target.parentFile?.mkdirs()
            writeBytesAtomic(target, bytes)
            file = target
            uri = null
            displayName = target.name
            original = text
            dirtyFlag = false
            deleteDraft()
            titleView.text = displayName
            Toast.makeText(this, "保存しました: ${target.absolutePath}", Toast.LENGTH_LONG).show()
            updateInfo()
            onSaved?.invoke()
        } catch (e: Exception) {
            Toast.makeText(this, "保存に失敗しました: " + e.message, Toast.LENGTH_LONG).show()
        }
    }

    // ---------- 新規・開く ----------

    private fun newFile() {
        if (isDirty()) {
            AlertDialog.Builder(this)
                .setTitle("保存していない変更があります")
                .setMessage("新規作成する前に保存しますか？")
                .setPositiveButton("保存する") { _, _ -> save { resetNew() } }
                .setNegativeButton("保存しない") { _, _ -> resetNew() }
                .setNeutralButton("キャンセル", null)
                .show()
        } else {
            resetNew()
        }
    }

    private fun resetNew() {
        file = null
        uri = null
        displayName = "無題.txt"
        charset = Charsets.UTF_8
        hasBom = false
        bomBytes = bomFor(charset)
        useCrlf = false
        original = ""
        applyingHistory = true
        editor.setText("")
        applyingHistory = false
        undoStack.clear()
        redoStack.clear()
        dirtyFlag = false
        deleteDraft()
        titleView.text = displayName
        updateInfo()
    }

    private fun openDialog() {
        val dir = file?.parentFile
            ?: intent.getStringExtra("dir")?.let { File(it) }
            ?: Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val texts = dir.listFiles()?.filter { it.isFile && Util.isText(it) }?.sortedBy { it.name.lowercase() }
        if (texts.isNullOrEmpty()) {
            Toast.makeText(this, "このフォルダに開けるテキストファイルがありません", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("ファイルを開く（${dir.name}）")
            .setItems(texts.map { it.name }.toTypedArray()) { _, which ->
                if (isDirty()) {
                    AlertDialog.Builder(this)
                        .setTitle("保存していない変更があります")
                        .setMessage("開く前に保存しますか？")
                        .setPositiveButton("保存する") { _, _ -> save { loadFile(texts[which], finishOnFail = false) } }
                        .setNegativeButton("保存しない") { _, _ -> loadFile(texts[which], finishOnFail = false) }
                        .setNeutralButton("キャンセル", null)
                        .show()
                } else {
                    loadFile(texts[which], finishOnFail = false)
                }
            }
            .show()
    }

    // ---------- 検索・置換 ----------

    private fun toggleFind() {
        findBar.visibility = if (findBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        if (findBar.visibility == View.VISIBLE) findInput.requestFocus()
    }

    private fun findNext() {
        val query = findInput.text.toString()
        if (query.isEmpty()) return
        val text = editor.text.toString()
        val from = editor.selectionEnd.coerceAtLeast(0)
        var idx = text.indexOf(query, from)
        if (idx < 0) idx = text.indexOf(query)
        if (idx < 0) {
            Toast.makeText(this, "見つかりませんでした", Toast.LENGTH_SHORT).show()
            return
        }
        editor.setSelection(idx, idx + query.length)
        editor.requestFocus()
    }

    private fun replaceOne() {
        val query = findInput.text.toString()
        if (query.isEmpty()) return
        val start = editor.selectionStart
        val end = editor.selectionEnd
        val text = editor.text.toString()
        if (start >= 0 && end > start && text.substring(start, end) == query) {
            editor.text.replace(start, end, replaceInput.text.toString())
            findNext()
        } else {
            findNext()
        }
    }

    private fun replaceAll() {
        val query = findInput.text.toString()
        if (query.isEmpty()) return
        val text = editor.text.toString()
        val count = text.split(query).size - 1
        if (count == 0) {
            Toast.makeText(this, "見つかりませんでした", Toast.LENGTH_SHORT).show()
            return
        }
        val sel = editor.selectionStart.coerceAtLeast(0)
        val newText = text.replace(query, replaceInput.text.toString())
        editor.text.replace(0, text.length, newText)
        editor.setSelection(sel.coerceAtMost(newText.length))
        Toast.makeText(this, "${count}件置換しました", Toast.LENGTH_SHORT).show()
    }

    // ---------- メニュー ----------

    private fun menuDialog() {
        val items = arrayOf(
            "名前を付けて保存",
            "元に戻す",
            "やり直し",
            "文字を大きく",
            "文字を小さく",
            if (wrap) "折り返し：オン（タップでオフ）" else "折り返し：オフ（タップでオン）",
            if (editor.showLineNumbers) "行番号：オン（タップでオフ）" else "行番号：オフ（タップでオン）",
            "共有",
            "他のアプリで開く"
        )
        AlertDialog.Builder(this)
            .setTitle("メニュー")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> saveAsDialog()
                    1 -> undo()
                    2 -> redo()
                    3 -> { fontSize = (fontSize + 2f).coerceAtMost(32f); editor.textSize = fontSize }
                    4 -> { fontSize = (fontSize - 2f).coerceAtLeast(10f); editor.textSize = fontSize }
                    5 -> toggleWrap()
                    6 -> editor.showLineNumbers = !editor.showLineNumbers
                    7 -> shareCurrent()
                    8 -> openWithOtherCurrent()
                }
            }
            .show()
    }

    // 未保存の変更があるまま共有・他アプリで開くと古い内容が渡ってしまうため、先に確認する
    private fun confirmDirtyBefore(message: String, saveLabel: String, anywayLabel: String, proceed: () -> Unit) {
        if (!isDirty()) {
            proceed()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("保存していない変更があります")
            .setMessage(message)
            .setPositiveButton(saveLabel) { _, _ -> save { proceed() } }
            .setNegativeButton(anywayLabel) { _, _ -> proceed() }
            .setNeutralButton("キャンセル", null)
            .show()
    }

    private fun shareCurrent() {
        confirmDirtyBefore("未保存の変更があります。保存してから共有しますか？", "保存して共有", "そのまま共有") {
            val f = file
            val u = uri
            when {
                f != null -> ViewerUtil.share(this, f)
                u != null -> {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, u)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "共有"))
                }
                else -> Toast.makeText(this, "先に保存してください", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openWithOtherCurrent() {
        confirmDirtyBefore("未保存の変更があります。保存してから開きますか？", "保存して開く", "そのまま開く") {
            val f = file
            val u = uri
            when {
                f != null -> ViewerUtil.openWithOther(this, f)
                u != null -> {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(u, "text/plain")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "他のアプリで開く"))
                }
                else -> Toast.makeText(this, "先に保存してください", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun toggleWrap() {
        wrap = !wrap
        val parent = editor.parent as? android.view.ViewGroup
        parent?.removeView(editor)
        if (wrap) {
            if (hScroll.parent != null) (hScroll.parent as? android.view.ViewGroup)?.removeView(hScroll)
            scrollWrap.addView(editor, android.widget.FrameLayout.LayoutParams(-1, -2))
        } else {
            hScroll.addView(editor, android.widget.FrameLayout.LayoutParams(-2, -1))
            scrollWrap.addView(hScroll, android.widget.FrameLayout.LayoutParams(-1, -2))
        }
        editor.requestFocus()
    }

    // Undo/Redoで保存時点に戻ることがあるため、そのときだけ正確に変更有無を再計算する（長さ→内容の順）
    private fun recomputeDirty() {
        dirtyFlag = editor.text.length != original.length || editor.text.toString() != original
    }

    private fun undo() {
        if (undoStack.isEmpty()) return
        val e = undoStack.removeLast()
        applyingHistory = true
        editor.text.replace(e.start, e.start + e.inserted.length, e.removed)
        applyingHistory = false
        redoStack.addLast(e)
        recomputeDirty()
        updateInfo()
        editor.setSelection(e.selBefore.coerceIn(0, editor.text.length))
    }

    private fun redo() {
        if (redoStack.isEmpty()) return
        val e = redoStack.removeLast()
        applyingHistory = true
        editor.text.replace(e.start, e.start + e.removed.length, e.inserted)
        applyingHistory = false
        undoStack.addLast(e)
        recomputeDirty()
        updateInfo()
        editor.setSelection((e.start + e.inserted.length).coerceIn(0, editor.text.length))
    }

    // ---------- その他 ----------

    private fun isDirty(): Boolean = dirtyFlag

    private fun charsetLabel(): String = when (charset.name()) {
        "UTF-8" -> "UTF-8"
        "UTF-16LE", "UTF-16BE" -> "UTF-16"
        "UTF-32LE", "UTF-32BE" -> "UTF-32"
        else -> "Shift_JIS"
    }

    private fun updateInfo() {
        // 全文コピーを避け、Editableを直接数える
        val t = editor.text
        var lines = 1
        for (idx in 0 until t.length) {
            if (t[idx] == '\n') lines++
        }
        infoView.text = "${if (isDirty()) "● 変更あり　" else ""}${t.length}文字 / ${lines}行 / ${charsetLabel()}"
    }

    private fun handleBack() {
        if (isDirty()) {
            AlertDialog.Builder(this)
                .setTitle("保存していない変更があります")
                .setMessage("変更を保存しますか？")
                .setPositiveButton("保存する") { _, _ -> save { finish() } }
                .setNegativeButton("保存しない") { _, _ -> deleteDraft(); finish() }
                .setNeutralButton("キャンセル", null)
                .show()
        } else {
            finish()
        }
    }
}
