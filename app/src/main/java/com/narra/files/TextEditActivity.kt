package com.narra.files

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.os.Environment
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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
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
    private var wrap = true
    private var fontSize = 14f

    private val undoStack = ArrayDeque<String>()
    private val redoStack = ArrayDeque<String>()
    private var applyingHistory = false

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

        infoView = TextView(this).apply {
            textSize = 12f
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }
        root.addView(infoView, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                if (!applyingHistory && s != null) {
                    undoStack.addLast(s.toString())
                    if (undoStack.size > 100) undoStack.removeFirst()
                    redoStack.clear()
                }
            }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { updateInfo() }
        })

        loadInitial()
        updateInfo()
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
            else -> {
                displayName = "無題.txt"
                titleView.text = displayName
                editor.setText("")
                original = ""
            }
        }
    }

    private fun loadFile(f: File) {
        if (f.length() > 5 * 1024 * 1024) {
            Toast.makeText(this, "ファイルが大きいため開けません（5MBまで）", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        file = f
        uri = null
        displayName = f.name
        val bytes = try { f.readBytes() } catch (e: Exception) { ByteArray(0) }
        applyBytes(bytes)
        titleView.text = displayName
    }

    private fun loadUri(u: Uri) {
        uri = u
        file = null
        displayName = queryName(u) ?: "テキスト"
        val bytes = try {
            contentResolver.openInputStream(u)?.readBytes() ?: ByteArray(0)
        } catch (e: Exception) {
            ByteArray(0)
        }
        if (bytes.size > 5 * 1024 * 1024) {
            Toast.makeText(this, "ファイルが大きいため開けません（5MBまで）", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        applyBytes(bytes)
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

    private fun applyBytes(bytes: ByteArray) {
        hasBom = bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        val body = if (hasBom) bytes.copyOfRange(3, bytes.size) else bytes
        val decoded = decode(body)
        charset = decoded.second
        original = decoded.first
        applyingHistory = true
        editor.setText(original)
        applyingHistory = false
        undoStack.clear()
        redoStack.clear()
    }

    // UTF-8として厳密に読めればUTF-8、読めなければShift_JISとして扱う
    private fun decode(bytes: ByteArray): Pair<String, Charset> {
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            Pair(decoder.decode(ByteBuffer.wrap(bytes)).toString(), Charsets.UTF_8)
        } catch (e: Exception) {
            val sjis = Charset.forName("Shift_JIS")
            Pair(String(bytes, sjis), sjis)
        }
    }

    private fun encode(text: String): ByteArray {
        val body = text.toByteArray(charset)
        return if (hasBom && charset == Charsets.UTF_8) {
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + body
        } else body
    }

    // ---------- 保存 ----------

    private fun save() {
        val text = editor.text.toString()
        when {
            file != null -> {
                try {
                    file!!.writeBytes(encode(text))
                    original = text
                    Toast.makeText(this, "保存しました", Toast.LENGTH_SHORT).show()
                    updateInfo()
                } catch (e: Exception) {
                    Toast.makeText(this, "保存に失敗しました: " + e.message, Toast.LENGTH_LONG).show()
                }
            }
            uri != null -> {
                try {
                    contentResolver.openOutputStream(uri!!, "wt")?.use { it.write(encode(text)) }
                    original = text
                    Toast.makeText(this, "保存しました", Toast.LENGTH_SHORT).show()
                    updateInfo()
                } catch (e: Exception) {
                    Toast.makeText(this, "保存に失敗しました: " + e.message, Toast.LENGTH_LONG).show()
                }
            }
            else -> saveAsDialog()
        }
    }

    private fun saveAsDialog() {
        val input = EditText(this).apply {
            setText(if (displayName == "無題.txt") "新規テキスト.txt" else displayName)
            setSelection(text.length)
        }
        val startDir = intent.getStringExtra("dir")?.let { File(it) }
        val folders = if (startDir != null) {
            arrayOf("現在のフォルダ（${startDir.name}）", "Downloadフォルダ", "ストレージ直下", "Documentsフォルダ")
        } else {
            arrayOf("Downloadフォルダ", "ストレージ直下", "Documentsフォルダ")
        }
        var folderIndex = 0
        AlertDialog.Builder(this)
            .setTitle("名前を付けて保存")
            .setView(input)
            .setSingleChoiceItems(folders, 0) { _, which -> folderIndex = which }
            .setPositiveButton("保存") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(this, "ファイル名を入力してください", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val dir = if (startDir != null) {
                    when (folderIndex) {
                        0 -> startDir
                        2 -> Environment.getExternalStorageDirectory()
                        3 -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
                        else -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    }
                } else {
                    when (folderIndex) {
                        1 -> Environment.getExternalStorageDirectory()
                        2 -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
                        else -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    }
                }
                val target = File(dir, name)
                if (target.exists()) {
                    AlertDialog.Builder(this)
                        .setTitle("上書きしますか？")
                        .setMessage("「${target.name}」は既に存在します。上書きしますか？")
                        .setPositiveButton("上書きする") { _, _ -> writeTo(target) }
                        .setNegativeButton("キャンセル", null)
                        .show()
                } else {
                    writeTo(target)
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun writeTo(target: File) {
        try {
            target.parentFile?.mkdirs()
            target.writeBytes(encode(editor.text.toString()))
            file = target
            uri = null
            displayName = target.name
            original = editor.text.toString()
            titleView.text = displayName
            Toast.makeText(this, "保存しました: ${target.absolutePath}", Toast.LENGTH_LONG).show()
            updateInfo()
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
                .setPositiveButton("保存する") { _, _ -> save(); resetNew() }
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
        original = ""
        applyingHistory = true
        editor.setText("")
        applyingHistory = false
        undoStack.clear()
        redoStack.clear()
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
                        .setPositiveButton("保存する") { _, _ -> save(); loadFile(texts[which]) }
                        .setNegativeButton("保存しない") { _, _ -> loadFile(texts[which]) }
                        .setNeutralButton("キャンセル", null)
                        .show()
                } else {
                    loadFile(texts[which])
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
        editor.setText(text.replace(query, replaceInput.text.toString()))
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
                    7 -> file?.let { ViewerUtil.share(this, it) } ?: Toast.makeText(this, "先に保存してください", Toast.LENGTH_SHORT).show()
                    8 -> file?.let { ViewerUtil.openWithOther(this, it) } ?: Toast.makeText(this, "先に保存してください", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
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
    }

    private fun undo() {
        if (undoStack.isEmpty()) return
        redoStack.addLast(editor.text.toString())
        applyingHistory = true
        editor.setText(undoStack.removeLast())
        applyingHistory = false
        editor.setSelection(editor.text.length)
    }

    private fun redo() {
        if (redoStack.isEmpty()) return
        undoStack.addLast(editor.text.toString())
        applyingHistory = true
        editor.setText(redoStack.removeLast())
        applyingHistory = false
        editor.setSelection(editor.text.length)
    }

    // ---------- その他 ----------

    private fun isDirty(): Boolean = editor.text.toString() != original

    private fun updateInfo() {
        val text = editor.text.toString()
        val lines = if (text.isEmpty()) 1 else text.count { it == '\n' } + 1
        val enc = if (charset == Charsets.UTF_8) "UTF-8" else "Shift_JIS"
        infoView.text = "${if (isDirty()) "● 変更あり　" else ""}${text.length}文字 / ${lines}行 / $enc"
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (isDirty()) {
            AlertDialog.Builder(this)
                .setTitle("保存していない変更があります")
                .setMessage("変更を保存しますか？")
                .setPositiveButton("保存する") { _, _ -> save(); if (!isDirty()) finish() }
                .setNegativeButton("保存しない") { _, _ -> finish() }
                .setNeutralButton("キャンセル", null)
                .show()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }
}
