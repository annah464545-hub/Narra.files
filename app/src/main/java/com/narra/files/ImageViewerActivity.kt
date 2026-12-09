package com.narra.files

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.AnimatedImageDrawable
import android.media.ExifInterface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.util.concurrent.Executors

class ImageViewerActivity : AppCompatActivity() {

    private lateinit var imageView: ZoomImageView
    private lateinit var titleView: TextView
    private lateinit var topBar: LinearLayout
    private var files: List<File> = emptyList()
    private var index = 0
    private var generation = 0
    private var animated: AnimatedImageDrawable? = null
    // 自分が所有する静止画Bitmap（差し替え時に解放する）
    private var currentBitmap: Bitmap? = null
    private lateinit var prevButton: Button
    private lateinit var nextButton: Button
    private lateinit var bottomBar: LinearLayout
    private val pool = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    // 最初の自動非表示。タップ操作があったら取り消す（出し直した直後に消えないように）
    private val hideBars = Runnable {
        topBar.visibility = View.GONE
        bottomBar.visibility = View.GONE
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        val start = File(path)
        files = ViewerUtil.siblingsOf(this, start) { Util.isImage(it) }
        index = savedInstanceState?.getInt("index")
            ?: files.indexOfFirst { it.absolutePath == start.absolutePath }.coerceAtLeast(0)
        if (index !in files.indices) index = 0

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        imageView = ZoomImageView(this)
        root.addView(imageView, FrameLayout.LayoutParams(-1, -1))

        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xCC000000.toInt())
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        titleView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        topBar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        topBar.addView(smallButton("共有") { ViewerUtil.share(this, files[index]) })
        topBar.addView(smallButton("他アプリ") { ViewerUtil.openWithOther(this, files[index]) })
        topBar.addView(smallButton("ゴミ箱") { confirmTrash() })
        root.addView(topBar, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.TOP })

        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xCC000000.toInt())
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        prevButton = Button(this).apply {
            text = "◀ 前へ"
            setOnClickListener { move(-1) }
        }
        nextButton = Button(this).apply {
            text = "次へ ▶"
            setOnClickListener { move(1) }
        }
        bottomBar.addView(prevButton)
        bottomBar.addView(nextButton)
        root.addView(bottomBar, FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.BOTTOM })

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            // カメラの穴（カットアウト）に文字やボタンが重ならないよう余白を入れる
            topBar.setPadding(dp(8) + maxOf(bars.left, cut.left), maxOf(bars.top, cut.top) + dp(6), dp(8) + maxOf(bars.right, cut.right), dp(6))
            bottomBar.setPadding(dp(8) + maxOf(bars.left, cut.left), dp(4), dp(8) + maxOf(bars.right, cut.right), maxOf(bars.bottom, cut.bottom) + dp(4))
            insets
        }

        imageView.onSwipeLeft = { move(1) }
        imageView.onSwipeRight = { move(-1) }
        imageView.onTap = {
            handler.removeCallbacks(hideBars)
            val v = if (topBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            topBar.visibility = v
            bottomBar.visibility = v
            // 出し直したら、3秒後にまた自動で消す
            if (v == View.VISIBLE) handler.postDelayed(hideBars, 3000)
        }

        setContentView(root)
        ViewerUtil.applyImmersive(this)
        showCurrent()
        // 最初だけバーを出し、3秒後に消す（以後はタップで出し入れ）
        handler.postDelayed(hideBars, 3000)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ViewerUtil.applyImmersive(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("index", index)
    }

    override fun onResume() {
        super.onResume()
        animated?.start()
    }

    override fun onPause() {
        animated?.stop()
        super.onPause()
    }

    private fun smallButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 12f
            setOnClickListener { action() }
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun move(delta: Int) {
        val next = index + delta
        if (next in files.indices) {
            index = next
            showCurrent()
            if (topBar.visibility == View.VISIBLE) {
                handler.removeCallbacks(hideBars)
                handler.postDelayed(hideBars, 3000)
            }
        }
    }

    private fun updateNavButtons() {
        prevButton.isEnabled = index > 0
        nextButton.isEnabled = index < files.size - 1
    }

    private fun showCurrent() {
        val file = files[index]
        val gen = ++generation
        animated?.stop()
        animated = null
        imageView.setImageDrawable(null)
        // 表示を外した後で、前の静止画Bitmapを解放する
        currentBitmap?.let { if (!it.isRecycled) it.recycle() }
        currentBitmap = null
        titleView.text = "${file.name}  (${index + 1}/${files.size})"
        updateNavButtons()
        val ext = Util.extOf(file)
        if (ext == "gif" || ext == "webp") {
            pool.execute {
                val drawable = try {
                    val source = android.graphics.ImageDecoder.createSource(file)
                    android.graphics.ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                        val w = info.size.width
                        val h = info.size.height
                        val longEdge = maxOf(w, h)
                        if (longEdge > 2048) {
                            val scale = 2048f / longEdge
                            decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                        }
                    }
                } catch (e: Exception) {
                    null
                } catch (e: OutOfMemoryError) {
                    null
                }
                // アニメーションとして読めなければ、静止画として表示を試みる
                val fallbackBmp = if (drawable == null) decodeStatic(file) else null
                runOnUiThread {
                    if (!isFinishing && gen == generation) {
                        if (drawable != null) {
                            imageView.setImageDrawable(drawable)
                            val anim = drawable as? AnimatedImageDrawable
                            // アニメーションでない静止画は、差し替え時に解放できるよう保持する
                            if (anim == null) currentBitmap = (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                            if (anim != null) {
                                anim.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                                animated = anim
                                anim.start()
                            }
                        } else if (fallbackBmp != null) {
                            currentBitmap = fallbackBmp
                            imageView.setImageBitmap(fallbackBmp)
                        } else {
                            titleView.text = "${file.name}（表示できませんでした）"
                        }
                    } else {
                        if (fallbackBmp != null && !fallbackBmp.isRecycled) fallbackBmp.recycle()
                    }
                }
            }
            return
        }
        pool.execute {
            val bmp = decodeStatic(file)
            runOnUiThread {
                if (!isFinishing && gen == generation) {
                    if (bmp != null) {
                        currentBitmap = bmp
                        imageView.setImageBitmap(bmp)
                    } else titleView.text = "${file.name}（表示できませんでした）"
                } else {
                    if (bmp != null && !bmp.isRecycled) bmp.recycle()
                }
            }
        }
    }

    // 静止画として読み込み、EXIF回転を反映する（失敗時は null）
    private fun decodeStatic(file: File): Bitmap? = try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        var sample = 1
        while (opts.outWidth / sample > 2048 || opts.outHeight / sample > 2048) sample *= 2
        val decoded = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        decoded?.let { applyExifRotation(it, file) }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    // カメラ写真のEXIF回転を反映する
    private fun applyExifRotation(bmp: Bitmap, file: File): Bitmap {
        val orientation = try {
            ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
            else -> return bmp
        }
        return try {
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
            if (rotated !== bmp) bmp.recycle()
            rotated
        } catch (e: Exception) {
            bmp
        } catch (e: OutOfMemoryError) {
            bmp
        }
    }

    private fun confirmTrash() {
        val file = files[index]
        AlertDialog.Builder(this)
            .setTitle("ゴミ箱へ移動")
            .setMessage("「${file.name}」をゴミ箱へ移動しますか？")
            .setPositiveButton("移動する") { _, _ ->
                if (ViewerUtil.moveToTrash(this, file)) {
                    files = files.filterIndexed { i, _ -> i != index }
                    if (files.isEmpty()) finish()
                    else {
                        index = index.coerceAtMost(files.size - 1)
                        showCurrent()
                    }
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    override fun onDestroy() {
        handler.removeCallbacks(hideBars)
        animated?.stop()
        pool.shutdownNow()
        currentBitmap?.let { if (!it.isRecycled) it.recycle() }
        currentBitmap = null
        super.onDestroy()
    }
}
