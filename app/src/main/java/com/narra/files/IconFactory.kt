package com.narra.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.LruCache
import java.io.File

/** 種類ごとに色と形と拡張子ラベルで見分けられるアイコンを描く */
object IconFactory {
    private const val S = 288
    private val cache = LruCache<String, Bitmap>(96)

    fun icon(ctx: Context, file: File): Bitmap {
        val ext = Util.extOf(file)
        val kind = kindOf(file, ext)
        val key = kind + ":" + ext
        cache.get(key)?.let { return it }
        val bmp = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(1.5f, 1.5f)
        when (kind) {
            "folder" -> drawFolder(c)
            "archive" -> drawArchive(c, labelOf(ext))
            "pdf" -> drawDoc(c, Color.parseColor("#C62828"), "PDF", "pdf")
            "sheet" -> drawDoc(c, Color.parseColor("#2E7D32"), labelOf(ext), "sheet")
            "word" -> drawDoc(c, Color.parseColor("#1565C0"), labelOf(ext), "word")
            "ppt" -> drawDoc(c, Color.parseColor("#E65100"), labelOf(ext), "ppt")
            "code" -> drawCode(c, labelOf(ext))
            "text" -> drawDoc(c, Color.parseColor("#607D8B"), labelOf(ext), "text")
            "image" -> drawImage(c, labelOf(ext))
            "video" -> drawVideo(c, labelOf(ext))
            "audio" -> drawDisc(c)
            "playlist" -> drawPlaylist(c, labelOf(ext))
            "apk" -> drawApk(c)
            "exe" -> drawExe(c, labelOf(ext))
            else -> {
                // その他ファイルのアイコンは他より少し小さく描く（大きく見えるため）
                c.save()
                c.scale(0.92f, 0.92f, 96f, 96f)
                drawDoc(c, Color.parseColor("#9E9E9E"), labelOf(ext), "unknown")
                c.restore()
            }
        }
        cache.put(key, bmp)
        return bmp
    }

    private fun kindOf(file: File, ext: String): String {
        if (file.isDirectory) return "folder"
        return when {
            Util.isArchive(file) -> "archive"
            ext == "pdf" -> "pdf"
            ext in setOf("xls", "xlsx", "csv", "ods") -> "sheet"
            ext in setOf("doc", "docx", "odt", "rtf") -> "word"
            ext in setOf("ppt", "pptx", "odp") -> "ppt"
            ext in setOf("json", "xml", "html", "htm", "css", "js", "ts", "kt", "java", "py", "sh", "yml", "yaml", "toml", "ini", "conf") -> "code"
            ext in setOf("m3u", "m3u8") -> "playlist"
            ext == "apk" -> "apk"
            ext in setOf("exe", "msi", "bat", "dll") -> "exe"
            Util.isImage(file) -> "image"
            Util.isVideo(file) -> "video"
            Util.isAudio(file) -> "audio"
            Util.isText(file) -> "text"
            else -> "unknown"
        }
    }

    private fun labelOf(ext: String): String {
        val e = ext.uppercase()
        return when {
            e.isEmpty() -> "FILE"
            e.length <= 4 -> e
            else -> e.take(4)
        }
    }

    private fun paint(color: Int, style: Paint.Style = Paint.Style.FILL): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; this.style = style }

    private fun textPaint(color: Int, size: Float): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }

    private fun rr(c: Canvas, l: Float, t: Float, r: Float, b: Float, rad: Float, p: Paint) {
        c.drawRoundRect(RectF(l, t, r, b), rad, rad, p)
    }

    private fun docBase(c: Canvas, bandColor: Int, label: String) {
        val body2 = Path().apply {
            moveTo(10f, 4f); lineTo(136f, 4f); lineTo(182f, 50f); lineTo(182f, 188f); lineTo(10f, 188f); close()
        }
        c.drawPath(body2, paint(Color.WHITE))
        c.drawPath(body2, paint(Color.parseColor("#78909C"), Paint.Style.STROKE).apply { strokeWidth = 6f })
        val fold = Path().apply { moveTo(136f, 4f); lineTo(182f, 50f); lineTo(136f, 50f); close() }
        c.drawPath(fold, paint(Color.parseColor("#CFD8DC")))
        // 下部バンド＋ラベル（太く・大きく）
        c.save()
        c.clipPath(body2)
        c.drawRect(10f, 132f, 182f, 188f, paint(bandColor))
        c.restore()
        c.drawText(label, 96f, 176f, textPaint(Color.WHITE, if (label.length > 3) 38f else 46f))
    }

    private fun drawFolder(c: Canvas) {
        // 背面（タブ）
        val back = Path().apply {
            moveTo(2f, 186f); lineTo(2f, 22f); lineTo(84f, 22f); lineTo(104f, 46f); lineTo(190f, 46f); lineTo(190f, 186f); close()
        }
        c.drawPath(back, paint(Color.parseColor("#1565C0")))
        // 前面
        val front = Path().apply {
            moveTo(2f, 186f); lineTo(14f, 66f); lineTo(190f, 66f); lineTo(178f, 186f); close()
        }
        c.drawPath(front, paint(Color.parseColor("#42A5F5")))
        c.drawPath(front, paint(Color.parseColor("#0D47A1"), Paint.Style.STROKE).apply { strokeWidth = 6f })
        c.drawLine(14f, 66f, 190f, 66f, paint(Color.parseColor("#BBDEFB"), Paint.Style.STROKE).apply { strokeWidth = 7f })
    }

    private fun drawArchive(c: Canvas, label: String) {
        // 箱（段ボール風＋テープ）
        rr(c, 4f, 8f, 188f, 186f, 10f, paint(Color.parseColor("#F2B544")))
        rr(c, 4f, 8f, 188f, 186f, 10f, paint(Color.parseColor("#B26A00"), Paint.Style.STROKE).apply { strokeWidth = 7f })
        c.drawRect(82f, 8f, 110f, 186f, paint(Color.parseColor("#C97B1E")))
        c.drawRect(4f, 8f, 188f, 38f, paint(Color.parseColor("#E8A33D")))
        // ラベル（大きく）
        rr(c, 36f, 116f, 156f, 174f, 10f, paint(Color.WHITE))
        rr(c, 36f, 116f, 156f, 174f, 10f, paint(Color.parseColor("#B26A00"), Paint.Style.STROKE).apply { strokeWidth = 5f })
        c.drawText(label, 96f, 160f, textPaint(Color.parseColor("#6D4C00"), if (label.length > 3) 40f else 48f))
    }

    private fun drawDoc(c: Canvas, bandColor: Int, label: String, glyph: String) {
        docBase(c, bandColor, label)
        when (glyph) {
            "pdf" -> {
                c.drawText("PDF", 96f, 100f, textPaint(Color.parseColor("#C62828"), 48f))
                lines(c, 3, 104f)
            }
            "sheet" -> {
                c.drawText("X", 96f, 104f, textPaint(Color.parseColor("#2E7D32"), 66f))
                grid(c)
            }
            "word" -> {
                c.drawText("W", 96f, 104f, textPaint(Color.parseColor("#1565C0"), 66f))
                lines(c, 3, 104f)
            }
            "ppt" -> {
                c.drawText("P", 96f, 104f, textPaint(Color.parseColor("#E65100"), 66f))
                lines(c, 3, 104f)
            }
            "unknown" -> c.drawText("?", 96f, 122f, textPaint(Color.parseColor("#757575"), 96f))
            else -> lines(c, 5, 52f)
        }
    }

    private fun lines(c: Canvas, count: Int, startY: Float) {
        val p = paint(Color.parseColor("#CFD8DC"))
        for (i in 0 until count) {
            val y = startY + i * 16f
            val w = if (i == count - 1) 64f else 84f
            rr(c, 54f, y, 54f + w, y + 8f, 4f, p)
        }
    }

    private fun grid(c: Canvas) {
        val p = paint(Color.parseColor("#A5D6A7"), Paint.Style.STROKE).apply { strokeWidth = 3f }
        c.drawRect(54f, 100f, 138f, 132f, p)
        c.drawLine(82f, 100f, 82f, 132f, p)
        c.drawLine(110f, 100f, 110f, 132f, p)
        c.drawLine(54f, 116f, 138f, 116f, p)
    }

    private fun drawCode(c: Canvas, label: String) {
        rr(c, 10f, 4f, 182f, 188f, 14f, paint(Color.parseColor("#263238")))
        c.drawText("</>", 96f, 112f, textPaint(Color.parseColor("#80DEEA"), 60f))
        c.drawRect(10f, 132f, 182f, 188f, paint(Color.parseColor("#00838F")))
        c.drawText(label, 96f, 176f, textPaint(Color.WHITE, if (label.length > 3) 38f else 46f))
    }

    private fun drawImage(c: Canvas, label: String) {
        rr(c, 4f, 16f, 188f, 148f, 14f, paint(Color.parseColor("#E1F5FE")))
        rr(c, 4f, 16f, 188f, 148f, 14f, paint(Color.parseColor("#0288D1"), Paint.Style.STROKE).apply { strokeWidth = 7f })
        c.drawCircle(56f, 58f, 20f, paint(Color.parseColor("#F7C948")))
        val m1 = Path().apply { moveTo(4f, 148f); lineTo(80f, 78f); lineTo(130f, 148f); close() }
        c.drawPath(m1, paint(Color.parseColor("#1565C0")))
        val m2 = Path().apply { moveTo(94f, 148f); lineTo(144f, 96f); lineTo(188f, 148f); close() }
        c.drawPath(m2, paint(Color.parseColor("#42A5F5")))
        rr(c, 4f, 148f, 188f, 186f, 12f, paint(Color.parseColor("#0288D1")))
        c.drawText(label, 96f, 178f, textPaint(Color.WHITE, if (label.length > 3) 34f else 40f))
    }

    private fun drawVideo(c: Canvas, label: String) {
        rr(c, 2f, 22f, 190f, 148f, 14f, paint(Color.parseColor("#212121")))
        val hole = paint(Color.WHITE)
        for (i in 0 until 4) {
            val y = 40f + i * 28f
            rr(c, 12f, y, 28f, y + 16f, 3f, hole)
            rr(c, 164f, y, 180f, y + 16f, 3f, hole)
        }
        val play = Path().apply { moveTo(78f, 58f); lineTo(130f, 85f); lineTo(78f, 112f); close() }
        c.drawPath(play, paint(Color.WHITE))
        rr(c, 2f, 148f, 190f, 186f, 12f, paint(Color.parseColor("#C62828")))
        c.drawText(label, 96f, 178f, textPaint(Color.WHITE, if (label.length > 3) 34f else 40f))
    }

    private fun drawDisc(c: Canvas) {
        c.drawCircle(96f, 96f, 94f, paint(Color.parseColor("#212121")))
        val groove = paint(Color.parseColor("#424242"), Paint.Style.STROKE).apply { strokeWidth = 3f }
        c.drawCircle(96f, 96f, 62f, groove)
        c.drawCircle(96f, 96f, 50f, groove)
        c.drawCircle(96f, 96f, 30f, paint(Color.parseColor("#E5534B")))
        c.drawCircle(96f, 96f, 8f, paint(Color.WHITE))
    }

    private fun drawPlaylist(c: Canvas, label: String) {
        rr(c, 6f, 6f, 186f, 186f, 22f, paint(Color.parseColor("#7C5CD6")))
        val p = paint(Color.WHITE)
        rr(c, 36f, 44f, 156f, 56f, 6f, p)
        rr(c, 36f, 72f, 156f, 84f, 6f, p)
        rr(c, 36f, 100f, 116f, 112f, 6f, p)
        c.drawCircle(134f, 122f, 14f, p)
        c.drawRect(143f, 84f, 150f, 122f, p)
        c.drawText(label, 96f, 164f, textPaint(Color.WHITE, 34f))
    }

    private fun drawApk(c: Canvas) {
        rr(c, 6f, 6f, 186f, 186f, 28f, paint(Color.parseColor("#1565C0")))
        val white = paint(Color.WHITE)
        // 触角
        val ant = paint(Color.WHITE, Paint.Style.STROKE).apply { strokeWidth = 7f; strokeCap = Paint.Cap.ROUND }
        c.drawLine(74f, 62f, 62f, 44f, ant)
        c.drawLine(118f, 62f, 130f, 44f, ant)
        // 頭
        val head = Path().apply {
            moveTo(58f, 96f); arcTo(RectF(58f, 58f, 134f, 110f), 180f, 180f); lineTo(134f, 96f); close()
        }
        c.drawPath(head, white)
        // 目
        c.drawCircle(80f, 84f, 6f, paint(Color.parseColor("#1565C0")))
        c.drawCircle(112f, 84f, 6f, paint(Color.parseColor("#1565C0")))
        // 体
        rr(c, 64f, 102f, 128f, 140f, 8f, white)
    }

    private fun drawExe(c: Canvas, label: String) {
        rr(c, 6f, 18f, 186f, 174f, 12f, paint(Color.WHITE))
        rr(c, 6f, 18f, 186f, 174f, 12f, paint(Color.parseColor("#607D8B"), Paint.Style.STROKE).apply { strokeWidth = 7f })
        c.drawRect(6f, 18f, 186f, 56f, paint(Color.parseColor("#607D8B")))
        c.drawCircle(30f, 37f, 7f, paint(Color.WHITE))
        c.drawCircle(52f, 37f, 7f, paint(Color.WHITE))
        c.drawCircle(74f, 37f, 7f, paint(Color.WHITE))
        c.drawText(label, 96f, 130f, textPaint(Color.parseColor("#455A64"), 46f))
    }
}
