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
    private const val S = 192
    private val cache = LruCache<String, Bitmap>(96)

    fun icon(ctx: Context, file: File): Bitmap {
        val ext = Util.extOf(file)
        val kind = kindOf(file, ext)
        val key = kind + ":" + ext
        cache.get(key)?.let { return it }
        val bmp = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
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
            else -> drawDoc(c, Color.parseColor("#9E9E9E"), labelOf(ext), "unknown")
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
        val body = Path().apply {
            moveTo(28f, 10f); lineTo(124f, 10f); lineTo(164f, 50f); lineTo(164f, 182f); lineTo(28f, 182f); close()
        }
        c.drawPath(body, paint(Color.parseColor("#40000000")).apply { alpha = 60 })
        val body2 = Path().apply {
            moveTo(28f, 8f); lineTo(124f, 8f); lineTo(164f, 48f); lineTo(164f, 180f); lineTo(28f, 180f); close()
        }
        c.drawPath(body2, paint(Color.WHITE))
        c.drawPath(body2, paint(Color.parseColor("#78909C"), Paint.Style.STROKE).apply { strokeWidth = 5f })
        val fold = Path().apply { moveTo(124f, 8f); lineTo(164f, 48f); lineTo(124f, 48f); close() }
        c.drawPath(fold, paint(Color.parseColor("#CFD8DC")))
        // 下部バンド＋ラベル（太く・大きく）
        c.save()
        c.clipPath(body2)
        c.drawRect(28f, 128f, 164f, 180f, paint(bandColor))
        c.restore()
        c.drawText(label, 96f, 170f, textPaint(Color.WHITE, if (label.length > 3) 34f else 40f))
    }

    private fun drawFolder(c: Canvas) {
        // 背面（タブ）
        val back = Path().apply {
            moveTo(6f, 162f); lineTo(6f, 44f); lineTo(80f, 44f); lineTo(98f, 64f); lineTo(186f, 64f); lineTo(186f, 162f); close()
        }
        c.drawPath(back, paint(Color.parseColor("#1565C0")))
        // 前面
        val front = Path().apply {
            moveTo(6f, 162f); lineTo(16f, 82f); lineTo(186f, 82f); lineTo(176f, 162f); close()
        }
        c.drawPath(front, paint(Color.parseColor("#42A5F5")))
        c.drawPath(front, paint(Color.parseColor("#0D47A1"), Paint.Style.STROKE).apply { strokeWidth = 5f })
        c.drawLine(16f, 82f, 186f, 82f, paint(Color.parseColor("#BBDEFB"), Paint.Style.STROKE).apply { strokeWidth = 6f })
    }

    private fun drawArchive(c: Canvas, label: String) {
        // 箱（段ボール風＋テープ）
        rr(c, 14f, 36f, 178f, 166f, 8f, paint(Color.parseColor("#F2B544")))
        rr(c, 14f, 36f, 178f, 166f, 8f, paint(Color.parseColor("#B26A00"), Paint.Style.STROKE).apply { strokeWidth = 6f })
        c.drawRect(84f, 36f, 108f, 166f, paint(Color.parseColor("#C97B1E")))
        c.drawRect(14f, 36f, 178f, 58f, paint(Color.parseColor("#E8A33D")))
        // ラベル（大きく）
        rr(c, 44f, 104f, 148f, 154f, 8f, paint(Color.WHITE))
        rr(c, 44f, 104f, 148f, 154f, 8f, paint(Color.parseColor("#B26A00"), Paint.Style.STROKE).apply { strokeWidth = 4f })
        c.drawText(label, 96f, 142f, textPaint(Color.parseColor("#6D4C00"), if (label.length > 3) 34f else 40f))
    }

    private fun drawDoc(c: Canvas, bandColor: Int, label: String, glyph: String) {
        docBase(c, bandColor, label)
        when (glyph) {
            "pdf" -> {
                c.drawText("PDF", 96f, 96f, textPaint(Color.parseColor("#C62828"), 42f))
                lines(c, 3, 104f)
            }
            "sheet" -> {
                c.drawText("X", 96f, 100f, textPaint(Color.parseColor("#2E7D32"), 58f))
                grid(c)
            }
            "word" -> {
                c.drawText("W", 96f, 100f, textPaint(Color.parseColor("#1565C0"), 58f))
                lines(c, 3, 104f)
            }
            "ppt" -> {
                c.drawText("P", 96f, 100f, textPaint(Color.parseColor("#E65100"), 58f))
                lines(c, 3, 104f)
            }
            "unknown" -> c.drawText("?", 96f, 116f, textPaint(Color.parseColor("#757575"), 84f))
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
        rr(c, 28f, 10f, 164f, 182f, 12f, paint(Color.parseColor("#263238")))
        c.drawText("</>", 96f, 110f, textPaint(Color.parseColor("#80DEEA"), 52f))
        c.drawRect(28f, 128f, 164f, 182f, paint(Color.parseColor("#00838F")))
        c.drawText(label, 96f, 170f, textPaint(Color.WHITE, if (label.length > 3) 34f else 40f))
    }

    private fun drawImage(c: Canvas, label: String) {
        rr(c, 14f, 26f, 178f, 146f, 12f, paint(Color.parseColor("#E1F5FE")))
        rr(c, 14f, 26f, 178f, 146f, 12f, paint(Color.parseColor("#0288D1"), Paint.Style.STROKE).apply { strokeWidth = 6f })
        c.drawCircle(58f, 64f, 17f, paint(Color.parseColor("#F7C948")))
        val m1 = Path().apply { moveTo(14f, 146f); lineTo(78f, 82f); lineTo(124f, 146f); close() }
        c.drawPath(m1, paint(Color.parseColor("#1565C0")))
        val m2 = Path().apply { moveTo(92f, 146f); lineTo(138f, 100f); lineTo(178f, 146f); close() }
        c.drawPath(m2, paint(Color.parseColor("#42A5F5")))
        rr(c, 14f, 146f, 178f, 180f, 10f, paint(Color.parseColor("#0288D1")))
        c.drawText(label, 96f, 172f, textPaint(Color.WHITE, if (label.length > 3) 30f else 34f))
    }

    private fun drawVideo(c: Canvas, label: String) {
        rr(c, 10f, 32f, 182f, 146f, 12f, paint(Color.parseColor("#212121")))
        val hole = paint(Color.WHITE)
        for (i in 0 until 4) {
            val y = 48f + i * 26f
            rr(c, 20f, y, 34f, y + 14f, 3f, hole)
            rr(c, 158f, y, 172f, y + 14f, 3f, hole)
        }
        val play = Path().apply { moveTo(80f, 64f); lineTo(126f, 89f); lineTo(80f, 114f); close() }
        c.drawPath(play, paint(Color.WHITE))
        rr(c, 10f, 146f, 182f, 180f, 10f, paint(Color.parseColor("#C62828")))
        c.drawText(label, 96f, 172f, textPaint(Color.WHITE, if (label.length > 3) 30f else 34f))
    }

    private fun drawDisc(c: Canvas) {
        c.drawCircle(96f, 96f, 88f, paint(Color.parseColor("#212121")))
        val groove = paint(Color.parseColor("#424242"), Paint.Style.STROKE).apply { strokeWidth = 3f }
        c.drawCircle(96f, 96f, 62f, groove)
        c.drawCircle(96f, 96f, 50f, groove)
        c.drawCircle(96f, 96f, 30f, paint(Color.parseColor("#E5534B")))
        c.drawCircle(96f, 96f, 8f, paint(Color.WHITE))
    }

    private fun drawPlaylist(c: Canvas, label: String) {
        rr(c, 18f, 18f, 174f, 174f, 20f, paint(Color.parseColor("#7C5CD6")))
        val p = paint(Color.WHITE)
        rr(c, 52f, 58f, 140f, 68f, 5f, p)
        rr(c, 52f, 82f, 140f, 92f, 5f, p)
        rr(c, 52f, 106f, 112f, 116f, 5f, p)
        c.drawCircle(126f, 124f, 12f, p)
        c.drawRect(134f, 92f, 140f, 124f, p)
        c.drawText(label, 96f, 152f, textPaint(Color.WHITE, 24f))
    }

    private fun drawApk(c: Canvas) {
        rr(c, 18f, 18f, 174f, 174f, 26f, paint(Color.parseColor("#1565C0")))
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
        rr(c, 18f, 28f, 174f, 164f, 10f, paint(Color.WHITE))
        rr(c, 18f, 28f, 174f, 164f, 10f, paint(Color.parseColor("#607D8B"), Paint.Style.STROKE).apply { strokeWidth = 6f })
        c.drawRect(18f, 28f, 174f, 60f, paint(Color.parseColor("#607D8B")))
        c.drawCircle(38f, 44f, 6f, paint(Color.WHITE))
        c.drawCircle(56f, 44f, 6f, paint(Color.WHITE))
        c.drawCircle(74f, 44f, 6f, paint(Color.WHITE))
        c.drawText(label, 96f, 124f, textPaint(Color.parseColor("#455A64"), 38f))
    }
}
