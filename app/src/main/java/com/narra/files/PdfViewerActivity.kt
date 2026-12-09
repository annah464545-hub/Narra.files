package com.narra.files

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File

class PdfViewerActivity : AppCompatActivity() {

    private lateinit var imageView: ZoomImageView
    private lateinit var pageView: TextView
    private var renderer: PdfRenderer? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var pageIndex = 0
    private var pageCount = 0
    private lateinit var file: File

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        file = File(path)
        pageIndex = savedInstanceState?.getInt("pageIndex") ?: 0

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF424242.toInt()) }
        imageView = ZoomImageView(this)
        root.addView(imageView, FrameLayout.LayoutParams(-1, -1))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xCC000000.toInt())
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val prev = Button(this).apply { text = "◀ 前のページ" }
        pageView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
        }
        val next = Button(this).apply { text = "次のページ ▶" }
        bottom.addView(prev)
        bottom.addView(pageView, LinearLayout.LayoutParams(dp(110), -2))
        bottom.addView(next)
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.BOTTOM })
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            bottom.setPadding(dp(8), dp(4), dp(8), bars.bottom + dp(4))
            insets
        }
        setContentView(root)

        prev.setOnClickListener { move(-1) }
        next.setOnClickListener { move(1) }
        imageView.onSwipeLeft = { move(1) }
        imageView.onSwipeRight = { move(-1) }

        try {
            descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(descriptor!!)
            pageCount = renderer!!.pageCount
            if (pageIndex !in 0 until pageCount) pageIndex = 0
            showPage()
        } catch (e: Exception) {
            Toast.makeText(this, "PDFを開けませんでした", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("pageIndex", pageIndex)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun move(delta: Int) {
        val next = pageIndex + delta
        if (next in 0 until pageCount) {
            pageIndex = next
            showPage()
        }
    }

    private fun showPage() {
        val r = renderer ?: return
        var page: PdfRenderer.Page? = null
        try {
            page = r.openPage(pageIndex)
            // 長辺にも上限を設け、縦長ページで巨大なBitmapを確保しない
            val maxLongEdge = 2600
            val scale = minOf(1440f / page.width, maxLongEdge.toFloat() / maxOf(page.width, page.height))
            val targetW = (page.width * scale).toInt().coerceAtLeast(1)
            val targetH = (page.height * scale).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            imageView.setImageBitmap(bmp)
            pageView.text = "${pageIndex + 1} / $pageCount"
            title = file.name
        } catch (e: Exception) {
            Toast.makeText(this, "ページを表示できませんでした", Toast.LENGTH_SHORT).show()
        } catch (e: OutOfMemoryError) {
            Toast.makeText(this, "ページが大きすぎて表示できませんでした", Toast.LENGTH_SHORT).show()
        } finally {
            try { page?.close() } catch (e: Exception) { }
        }
    }

    override fun onDestroy() {
        try { renderer?.close() } catch (e: Exception) { }
        try { descriptor?.close() } catch (e: Exception) { }
        super.onDestroy()
    }
}
