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

    var showOriginBadge: Boolean = true
    var items: List<File> = emptyList()
    var selected: Set<String> = emptySet()
    var gridMode: Boolean = false
    var titleOf: (File) -> String = { it.name }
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
        lateinit var badge: ImageView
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
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        val tileText = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 11f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundColor(0x99000000.toInt())
            setPadding(dp(1), dp(1), dp(1), dp(1))
        }
        val icon = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val check = TextView(ctx).apply {
            text = "✓"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            visibility = View.GONE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF1565C0.toInt())
            }
        }
        val badge = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        tile.addView(icon, FrameLayout.LayoutParams(-1, -1))
        tile.addView(thumb, FrameLayout.LayoutParams(-1, -1))
        val badgeLp = FrameLayout.LayoutParams(dp(20), dp(20))
        badgeLp.gravity = Gravity.TOP or Gravity.END
        tile.addView(badge, badgeLp)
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
                setPadding(dp(2), dp(8), dp(2), dp(8))
            }
            col.addView(tile, LinearLayout.LayoutParams(-1, dp(80)))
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
            row.addView(tile, LinearLayout.LayoutParams(dp(60), dp(60)))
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
        holder.badge = badge
        holder.name = name
        holder.sub = sub
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val file = items[position]
        val isSelected = selected.contains(file.absolutePath)
        holder.name.text = titleOf(file)
        holder.sub.text = subtitleOf(file)
        holder.check.visibility = if (isSelected) View.VISIBLE else View.GONE
        holder.root.setBackgroundColor(if (isSelected) 0x331565C0 else Color.TRANSPARENT)
        // 隠しファイル（名前が「.」始まり）は暗めに表示してひと目で分かるようにする
        val dimAlpha = if (file.name.startsWith(".")) 0.45f else 1f
        holder.icon.alpha = dimAlpha
        holder.thumb.alpha = dimAlpha
        holder.name.alpha = dimAlpha
        holder.sub.alpha = dimAlpha

        holder.tile.background = null
        holder.icon.setImageBitmap(IconFactory.icon(holder.itemView.context, file))
        holder.icon.setPadding(0, 0, 0, 0)
        holder.tileText.text = ""
        holder.tileText.visibility = View.GONE

        holder.icon.visibility = View.VISIBLE
        holder.thumb.visibility = View.GONE
        holder.thumb.setImageBitmap(null)
        // サムネイルの横幅を独自アイコン（正方形フィット）の幅に揃える
        val density = holder.itemView.context.resources.displayMetrics.density
        val thumbLp = holder.thumb.layoutParams as FrameLayout.LayoutParams
        if (gridMode) {
            val side = (80 * density).toInt()
            thumbLp.width = side; thumbLp.height = side
        } else {
            thumbLp.width = -1; thumbLp.height = -1
        }
        thumbLp.gravity = android.view.Gravity.CENTER
        holder.thumb.layoutParams = thumbLp
        val thumbPad = (4 * density).toInt()
        holder.thumb.setPadding(thumbPad, thumbPad, thumbPad, thumbPad)
        holder.thumb.tag = file.absolutePath
        if (file.isFile && (Util.isImage(file) || Util.isVideo(file) || Util.extOf(file) == "apk")) {
            loadThumb(file, holder)
        }
        // 由来SNSのバッジ（右上）。フォルダはパスの形だけで判定する（MediaStoreはファイル用）
        holder.badge.visibility = View.GONE
        holder.badge.setImageBitmap(null)
        if (showOriginBadge) {
            val ctx = holder.itemView.context
            thumbPool.execute {
                val pkg = if (file.isDirectory) OriginBadge.packageForPath(file.absolutePath)
                else OriginBadge.resolve(ctx, file)
                val bmp = pkg?.let { OriginBadge.badgeBitmap(ctx, it) }
                if (bmp != null) {
                    mainHandler.post {
                        if (holder.thumb.tag == file.absolutePath) {
                            holder.badge.setImageBitmap(bmp)
                            holder.badge.visibility = View.VISIBLE
                        }
                    }
                }
            }
        }

        holder.root.setOnClickListener { onClick(file) }
        holder.root.setOnLongClickListener { onLongClick(file); true }
    }

    // 画像・動画のサムネイルの下部に拡張子を表示する
    private fun showExtStrip(holder: Holder, file: File) {
        if (Util.isImage(file) || Util.isVideo(file)) {
            holder.tileText.text = Util.extOf(file).uppercase()
            holder.tileText.visibility = View.VISIBLE
        }
    }

    private fun loadThumb(file: File, holder: Holder) {
        val key = file.absolutePath + "@" + file.lastModified()
        val cached = thumbCache.get(key)
        if (cached != null) {
            holder.thumb.setImageBitmap(cached)
            holder.thumb.visibility = View.VISIBLE
            holder.icon.visibility = View.GONE
            showExtStrip(holder, file)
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
                } else if (Util.isVideo(file)) {
                    ThumbnailUtils.createVideoThumbnail(file, Size(256, 256), null)
                } else {
                    apkIcon(holder.itemView.context, file)
                }
            } catch (e: Exception) {
                null
            }
            val squared = bmp?.let { centerCropSquare(it) }
            if (squared != null) {
                thumbCache.put(key, squared)
                mainHandler.post {
                    if (holder.thumb.tag == file.absolutePath) {
                        holder.thumb.setImageBitmap(squared)
                        holder.thumb.visibility = View.VISIBLE
                        holder.icon.visibility = View.GONE
                        showExtStrip(holder, file)
                    }
                }
            }
        }
    }

    // 形式（png/gif等）によらず、独自アイコンと同じ正方形の幅で表示するため中央を正方形に切り取る
    private fun centerCropSquare(src: Bitmap): Bitmap {
        val side = minOf(src.width, src.height)
        if (side <= 0) return src
        val x = (src.width - side) / 2
        val y = (src.height - side) / 2
        return Bitmap.createBitmap(src, x, y, side, side)
    }

    private fun apkIcon(ctx: android.content.Context, file: File): Bitmap? {
        val pm = ctx.packageManager
        val info = pm.getPackageArchiveInfo(file.absolutePath, 0) ?: return null
        val appInfo = info.applicationInfo ?: return null
        appInfo.sourceDir = file.absolutePath
        appInfo.publicSourceDir = file.absolutePath
        val drawable = appInfo.loadIcon(pm)
        val size = 192
        // アダプティブアイコンのマスク余白を相殺しつつ、はみ出した分は余白付きで縮めて収める
        val inset = -28
        val render = size - inset * 2
        val rendered = Bitmap.createBitmap(render, render, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, render, render)
        drawable.draw(android.graphics.Canvas(rendered))
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val margin = 10
        val scaled = Bitmap.createScaledBitmap(rendered, size - margin * 2, size - margin * 2, true)
        android.graphics.Canvas(bmp).drawBitmap(scaled, margin.toFloat(), margin.toFloat(), null)
        return bmp
    }

    override fun getItemCount(): Int = items.size
}
