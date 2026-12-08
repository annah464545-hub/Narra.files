package com.narra.files

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.ThumbnailUtils
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors

class FileAdapter(
    private val onClick: (File) -> Unit,
    private val onLongClick: (File) -> Unit
) : RecyclerView.Adapter<FileAdapter.Holder>() {

    var items: List<File> = emptyList()
    var selected: Set<String> = emptySet()
    var gridMode: Boolean = false
    var subtitleOf: (File) -> String = { f ->
        if (f.isDirectory) {
            val n = f.list()?.size ?: 0
            "$n 項目"
        } else {
            Util.formatSize(f.length())
        } + "  ·  " + Util.formatDate(f.lastModified())
    }

    private val thumbPool = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val thumbCache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    class Holder(val root: View) : RecyclerView.ViewHolder(root) {
        lateinit var tile: FrameLayout
        lateinit var icon: ImageView
        lateinit var tileText: TextView
        lateinit var thumb: ImageView
        lateinit var check: TextView
        lateinit var name: TextView
        lateinit var sub: TextView
    }

    override fun getItemViewType(position: Int): Int = if (gridMode) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val ctx = parent.context
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val tile = FrameLayout(ctx)
        val thumb = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        val tileText = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 9f
            gravity = Gravity.CENTER
            setPadding(dp(1), dp(1), dp(1), dp(1))
        }
        val icon = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        val check = TextView(ctx).apply {
            text = "✓"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            visibility = View.GONE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF2E7D5B.toInt())
            }
        }
        tile.addView(icon, FrameLayout.LayoutParams(-1, -1))
        tile.addView(thumb, FrameLayout.LayoutParams(-1, -1))
        val textLp = FrameLayout.LayoutParams(-1, -2)
        textLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        tile.addView(tileText, textLp)
        val checkLp = FrameLayout.LayoutParams(dp(20), dp(20))
        checkLp.gravity = Gravity.BOTTOM or Gravity.END
        tile.addView(check, checkLp)

        val name = TextView(ctx).apply {
            textSize = 15f
            maxLines = if (viewType == 1) 2 else 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val sub = TextView(ctx).apply {
            textSize = 12f
            setTextColor(0xFF888888.toInt())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }

        val root: View
        if (viewType == 1) {
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(6), dp(10), dp(6), dp(10))
            }
            col.addView(tile, LinearLayout.LayoutParams(dp(72), dp(72)))
            name.gravity = Gravity.CENTER
            name.setPadding(0, dp(6), 0, 0)
            col.addView(name, LinearLayout.LayoutParams(-1, -2))
            sub.visibility = View.GONE
            col.addView(sub, LinearLayout.LayoutParams(-1, -2))
            root = col
        } else {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }
            row.addView(tile, LinearLayout.LayoutParams(dp(48), dp(48)))
            val texts = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            texts.addView(name, LinearLayout.LayoutParams(-1, -2))
            texts.addView(sub, LinearLayout.LayoutParams(-1, -2))
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            root = row
        }
        root.layoutParams = RecyclerView.LayoutParams(-1, -2)
        val holder = Holder(root)
        holder.tile = tile
        holder.icon = icon
        holder.tileText = tileText
        holder.thumb = thumb
        holder.check = check
        holder.name = name
        holder.sub = sub
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val file = items[position]
        val isSelected = selected.contains(file.absolutePath)
        holder.name.text = file.name
        holder.sub.text = subtitleOf(file)
        holder.check.visibility = if (isSelected) View.VISIBLE else View.GONE
        holder.root.setBackgroundColor(if (isSelected) 0x332E7D5B else Color.TRANSPARENT)

        val density = holder.root.context.resources.displayMetrics.density
        holder.tile.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10f * density
            setColor(Util.tileColor(file))
        }
        holder.icon.setImageResource(iconResOf(file))
        val pad = if (file.isDirectory) (4 * density).toInt() else (7 * density).toInt()
        holder.icon.setPadding(pad, pad, pad, pad)
        holder.tileText.text = if (file.isDirectory) "" else Util.tileText(file)

        holder.thumb.visibility = View.GONE
        holder.thumb.setImageBitmap(null)
        holder.thumb.tag = file.absolutePath
        if (file.isFile && (Util.isImage(file) || Util.isVideo(file))) {
            loadThumb(file, holder)
        }

        holder.root.setOnClickListener { onClick(file) }
        holder.root.setOnLongClickListener { onLongClick(file); true }
    }

    private fun iconResOf(file: File): Int {
        if (file.isDirectory) return R.drawable.ic_folder
        return when {
            Util.isImage(file) -> R.drawable.ic_image
            Util.isVideo(file) -> R.drawable.ic_video
            Util.isAudio(file) -> R.drawable.ic_audio
            Util.extOf(file) == "apk" -> R.drawable.ic_apk
            Util.isArchive(file) -> R.drawable.ic_archive
            Util.extOf(file) == "pdf" -> R.drawable.ic_pdf
            Util.isText(file) -> R.drawable.ic_text
            else -> R.drawable.ic_file
        }
    }

    private fun loadThumb(file: File, holder: Holder) {
        val key = file.absolutePath + "@" + file.lastModified()
        val cached = thumbCache.get(key)
        if (cached != null) {
            holder.thumb.setImageBitmap(cached)
            holder.thumb.visibility = View.VISIBLE
            return
        }
        thumbPool.execute {
            val bmp = try {
                if (Util.isImage(file)) {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.absolutePath, opts)
                    var sample = 1
                    while (opts.outWidth / sample > 256 || opts.outHeight / sample > 256) sample *= 2
                    BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                } else {
                    ThumbnailUtils.createVideoThumbnail(file, Size(256, 256), null)
                }
            } catch (e: Exception) {
                null
            }
            if (bmp != null) {
                thumbCache.put(key, bmp)
                mainHandler.post {
                    if (holder.thumb.tag == file.absolutePath) {
                        holder.thumb.setImageBitmap(bmp)
                        holder.thumb.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    override fun getItemCount(): Int = items.size
}
