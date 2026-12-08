package com.narra.files

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File

class TextEditActivity : AppCompatActivity() {

    private lateinit var editor: EditText
    private lateinit var file: File
    private var original: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        file = File(path)

        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val title = TextView(this).apply {
            text = file.name
            textSize = 16f
            setPadding(dp(6), dp(8), dp(6), dp(8))
        }
        val saveBtn = Button(this).apply { text = "保存" }
        bar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(saveBtn)
        editor = EditText(this).apply {
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            textSize = 14f
            setPadding(dp(12), dp(12), dp(12), dp(12))
            isVerticalScrollBarEnabled = true
        }
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
        root.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        if (file.length() > 2 * 1024 * 1024) {
            Toast.makeText(this, "ファイルが大きいため開けません（2MBまで）", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        original = try { file.readText() } catch (e: Exception) { "" }
        editor.setText(original)

        saveBtn.setOnClickListener { save() }
    }

    private fun save() {
        try {
            file.writeText(editor.text.toString())
            original = editor.text.toString()
            Toast.makeText(this, "保存しました", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "保存に失敗しました: " + e.message, Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (editor.text.toString() != original) {
            AlertDialog.Builder(this)
                .setTitle("保存していない変更があります")
                .setMessage("変更を保存しますか？")
                .setPositiveButton("保存する") { _, _ -> save(); finish() }
                .setNegativeButton("保存しない") { _, _ -> finish() }
                .setNeutralButton("キャンセル", null)
                .show()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }
}
