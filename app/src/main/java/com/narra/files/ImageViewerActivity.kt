package com.narra.files

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.AnimatedImageDrawable
import android.media.ExifInterface
import android.os.Bundle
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
    private val pool = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        val start = File(path)
        files = ViewerUtil.siblingsOf(start) { Util.isImage(it) }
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
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topBar.setPadding(dp(8), bars.top + dp(6), dp(8), dp(6))
            insets
        }

        imageView.onSwipeLeft = { move(1) }
        imageView.onSwipeRight = { move(-1) }
        imageView.onTap = { topBar.visibility = if (topBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE }

        setContentView(root)
        showCurrent()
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
        }
    }

    private fun showCurrent() {
        val file = files[index]
        val gen = ++generation
        animated?.stop()
        animated = null
        imageView.setImageDrawable(null)
        titleView.text = "${file.name}  (${index + 1}/${files.size})"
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
                runOnUiThread {
                    if (!isFinishing && gen == generation) {
                        if (drawable != null) {
                            imageView.setImageDrawable(drawable)
                            val anim = drawable as? AnimatedImageDrawable
                            if (anim != null) {
                                anim.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                                animated = anim
                                anim.start()
                            }
                        } else {
                            titleView.text = "${file.name}（表示できませんでした）"
                        }
                    }
                }
            }
            return
        }
        pool.execute {
            val bmp = try {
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
            runOnUiThread {
                if (!isFinishing && gen == generation) {
                    if (bmp != null) imageView.setImageBitmap(bmp)
                    else titleView.text = "${file.name}（表示できませんでした）"
                }
            }
        }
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
        animated?.stop()
        pool.shutdownNow()
        super.onDestroy()
    }
}
