package com.narra.files

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import java.util.concurrent.Executors
import kotlin.math.sqrt

class PdfViewerActivity : AppCompatActivity() {

    private lateinit var imageView: ZoomImageView
    private lateinit var pageView: TextView
    private lateinit var bottomBar: LinearLayout
    private lateinit var prevButton: Button
    private lateinit var nextButton: Button
    private val hideControls = Runnable { bottomBar.visibility = android.view.View.GONE }
    private var renderer: PdfRenderer? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var pageIndex = 0
    private var requestedIndex = 0
    private var pageCount = 0
    private lateinit var file: File
    // 描画はUIスレッドを塞がないようバックグラウンドで行う
    private val renderExecutor = Executors.newSingleThreadExecutor()
    private var renderGeneration = 0
    private var currentBitmap: Bitmap? = null
    private var renderedWidth = 0
    private val handler = Handler(Looper.getMainLooper())
    private val zoomRerender = Runnable { renderZoomedPage() }

    private class RenderResult(val bitmap: Bitmap?, val outOfMemory: Boolean)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        file = File(path)
        pageIndex = savedInstanceState?.getInt("pageIndex") ?: 0
        requestedIndex = pageIndex

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF424242.toInt()) }
        imageView = ZoomImageView(this)
        root.addView(imageView, FrameLayout.LayoutParams(-1, -1))

        val bottom = LinearLayout(this).apply {
            // 下部が隠れないよう、操作バーはタップで出し入れ＋自動で消える
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xCC000000.toInt())
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        prevButton = Button(this).apply { text = "◀ 前のページ" }
        pageView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
        }
        nextButton = Button(this).apply { text = "次のページ ▶" }
        bottom.addView(prevButton)
        bottom.addView(pageView, LinearLayout.LayoutParams(dp(110), -2))
        bottom.addView(nextButton)
        bottomBar = bottom
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.BOTTOM })
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            bottom.setPadding(dp(8) + maxOf(bars.left, cut.left), dp(4), dp(8) + maxOf(bars.right, cut.right), maxOf(bars.bottom, cut.bottom) + dp(4))
            insets
        }
        setContentView(root)
        ViewerUtil.applyImmersive(this)
        showControls()

        prevButton.setOnClickListener { move(-1); showControls() }
        nextButton.setOnClickListener { move(1); showControls() }
        // 画面タップで操作バーを出し入れする
        imageView.onTap = {
            if (bottomBar.visibility == android.view.View.VISIBLE) {
                handler.removeCallbacks(hideControls)
                bottomBar.visibility = android.view.View.GONE
            } else {
                showControls()
            }
        }
        imageView.onSwipeLeft = { move(1) }
        imageView.onSwipeRight = { move(-1) }
        // 拡大が落ち着いたら、その倍率に見合う解像度で描き直す
        imageView.onScaleChanged = { s ->
            handler.removeCallbacks(zoomRerender)
            if (s > 1.01f) handler.postDelayed(zoomRerender, 300)
        }

        try {
            descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(descriptor!!)
            pageCount = renderer!!.pageCount
            if (pageCount == 0) {
                Toast.makeText(this, "ページがありません", Toast.LENGTH_LONG).show()
                finish()
                return
            }
            if (pageIndex !in 0 until pageCount) pageIndex = 0
            requestedIndex = pageIndex
            showPage()
        } catch (e: Exception) {
            Toast.makeText(this, "PDFを開けませんでした", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    // 操作バーを表示し、3秒後に自動で消す
    private fun showControls() {
        bottomBar.visibility = android.view.View.VISIBLE
        handler.removeCallbacks(hideControls)
        handler.postDelayed(hideControls, 3000)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ViewerUtil.applyImmersive(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("pageIndex", pageIndex)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun move(delta: Int) {
        val next = requestedIndex + delta
        if (next in 0 until pageCount) {
            requestedIndex = next
            renderPage(next, zoomScale = 1f)
        }
    }

    private fun showPage() {
        renderPage(pageIndex, zoomScale = 1f)
    }

    // 拡大率が落ち着いたときに、現在のページを高解像度で描き直す
    private fun renderZoomedPage() {
        if (renderer == null || pageCount == 0) return
        val s = imageView.currentScale
        if (s <= 1.01f) return
        // 目標幅 1440 * 倍率 に対して、既に十分な解像度なら描き直さない
        if (renderedWidth >= (1440f * s * 0.95f).toInt()) return
        renderPage(pageIndex, zoomScale = s)
    }

    private fun renderPage(target: Int, zoomScale: Float) {
        val r = renderer ?: return
        val gen = ++renderGeneration
        handler.removeCallbacks(zoomRerender)
        val isZoomRerender = zoomScale > 1.01f
        renderExecutor.execute {
            val result = try {
                RenderResult(renderBitmap(r, target, zoomScale), false)
            } catch (e: OutOfMemoryError) {
                RenderResult(null, true)
            } catch (e: Exception) {
                RenderResult(null, false)
            }
            runOnUiThread {
                val bmp = result.bitmap
                if (isFinishing || isDestroyed || gen != renderGeneration) {
                    // 古い描画結果は捨てる
                    if (bmp != null && !bmp.isRecycled) bmp.recycle()
                    return@runOnUiThread
                }
                if (bmp != null) {
                    // 描画に成功してからページ番号を確定する
                    pageIndex = target
                    requestedIndex = target
                    val old = currentBitmap
                    currentBitmap = bmp
                    renderedWidth = bmp.width
                    if (isZoomRerender) imageView.setImageDrawablePreservingZoom(android.graphics.drawable.BitmapDrawable(resources, bmp))
                    else imageView.setImageBitmap(bmp)
                    if (old != null && old !== bmp && !old.isRecycled) old.recycle()
                    pageView.text = "${pageIndex + 1} / $pageCount"
                    // 端のページでは押しても進めないので、ボタンを無効にして分かるようにする
                    prevButton.isEnabled = pageIndex > 0
                    nextButton.isEnabled = pageIndex < pageCount - 1
                    title = file.name
                } else {
                    // 失敗時は元のページのままにする
                    requestedIndex = pageIndex
                    if (!isZoomRerender) {
                        Toast.makeText(
                            this,
                            if (result.outOfMemory) "ページが大きすぎて表示できませんでした" else "ページを表示できませんでした",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    // バックグラウンドスレッドで1ページを描画する
    private fun renderBitmap(r: PdfRenderer, target: Int, zoomScale: Float): Bitmap {
        var page: PdfRenderer.Page? = null
        try {
            page = r.openPage(target)
            // 長辺にも上限を設け、縦長ページで巨大なBitmapを確保しない
            val maxLongEdge = 2600
            var scale = minOf(1440f / page.width, maxLongEdge.toFloat() / maxOf(page.width, page.height))
            if (zoomScale > 1.01f) {
                // 拡大時は 1440 * 倍率 を目標にしつつ、長辺と総画素数に上限を設ける
                var s = (1440f * zoomScale) / page.width
                val longEdge = maxOf(page.width, page.height) * s
                if (longEdge > 5200f) s *= 5200f / longEdge
                val pixels = page.width * s * (page.height * s)
                if (pixels > 12_000_000f) s *= sqrt(12_000_000f / pixels)
                if (s > scale) scale = s
            }
            val targetW = (page.width * scale).toInt().coerceAtLeast(1)
            val targetH = (page.height * scale).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bmp
        } finally {
            try { page?.close() } catch (e: Exception) { }
        }
    }

    override fun onDestroy() {
        renderGeneration++
        handler.removeCallbacks(zoomRerender)
        handler.removeCallbacks(hideControls)
        renderExecutor.shutdownNow()
        try { renderer?.close() } catch (e: Exception) { }
        try { descriptor?.close() } catch (e: Exception) { }
        currentBitmap?.let { if (!it.isRecycled) it.recycle() }
        currentBitmap = null
        super.onDestroy()
    }
}
