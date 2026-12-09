package com.narra.files

import android.app.AlertDialog
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.concurrent.Executors

class ImageViewerActivity : AppCompatActivity() {

    private lateinit var imageView: ZoomImageView
    private lateinit var titleView: TextView
    private lateinit var topBar: LinearLayout
    private var files: List<File> = emptyList()
    private var index = 0
    private val pool = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("path") ?: run { finish(); return }
        val start = File(path)
        files = ViewerUtil.siblingsOf(start) { Util.isImage(it) }
        index = files.indexOfFirst { it.absolutePath == start.absolutePath }.coerceAtLeast(0)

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

        imageView.onSwipeLeft = { move(1) }
        imageView.onSwipeRight = { move(-1) }
        imageView.onTap = { topBar.visibility = if (topBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE }

        setContentView(root)
        showCurrent()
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
        titleView.text = "${file.name}  (${index + 1}/${files.size})"
        val ext = Util.extOf(file)
        if (ext == "gif" || ext == "webp") {
            pool.execute {
                val drawable = try {
                    val source = android.graphics.ImageDecoder.createSource(file)
                    android.graphics.ImageDecoder.decodeDrawable(source)
                } catch (e: Exception) {
                    null
                }
                runOnUiThread {
                    if (!isFinishing) {
                        if (drawable != null) {
                            imageView.setImageDrawable(drawable)
                            (drawable as? android.graphics.drawable.AnimatedImageDrawable)?.start()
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
                BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (!isFinishing) {
                    if (bmp != null) imageView.setImageBitmap(bmp)
                    else titleView.text = "${file.name}（表示できませんでした）"
                }
            }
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
        pool.shutdownNow()
        super.onDestroy()
    }
}
