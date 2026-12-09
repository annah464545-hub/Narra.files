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
            moveTo(38f, 18f); lineTo(122f, 18f); lineTo(154f, 50f); lineTo(154f, 174f); lineTo(38f, 174f); close()
        }
        c.drawPath(body, paint(Color.WHITE))
        c.drawPath(body, paint(Color.parseColor("#B0BEC5"), Paint.Style.STROKE).apply { strokeWidth = 3f })
        val fold = Path().apply { moveTo(122f, 18f); lineTo(154f, 50f); lineTo(122f, 50f); close() }
        c.drawPath(fold, paint(Color.parseColor("#ECEFF1")))
        // 下部バンド＋ラベル
        c.save()
        c.clipPath(body)
        c.drawRect(38f, 138f, 154f, 174f, paint(bandColor))
        c.restore()
        c.drawText(label, 96f, 166f, textPaint(Color.WHITE, if (label.length > 3) 24f else 28f))
    }

    private fun drawFolder(c: Canvas) {
        // 背面（タブ）
        val back = Path().apply {
            moveTo(14f, 150f); lineTo(14f, 52f); lineTo(78f, 52f); lineTo(94f, 70f); lineTo(178f, 70f); lineTo(178f, 150f); close()
        }
        c.drawPath(back, paint(Color.parseColor("#E8A33D")))
        // 前面
        val front = Path().apply {
            moveTo(14f, 150f); lineTo(22f, 84f); lineTo(178f, 84f); lineTo(170f, 150f); close()
        }
        c.drawPath(front, paint(Color.parseColor("#F7C948")))
        c.drawPath(front, paint(Color.parseColor("#D9930D"), Paint.Style.STROKE).apply { strokeWidth = 3f })
        c.drawLine(22f, 84f, 178f, 84f, paint(Color.parseColor("#FFE082"), Paint.Style.STROKE).apply { strokeWidth = 4f })
    }

    private fun drawArchive(c: Canvas, label: String) {
        // 箱（段ボール風＋テープ）
        rr(c, 26f, 44f, 166f, 158f, 8f, paint(Color.parseColor("#F2B544")))
        rr(c, 26f, 44f, 166f, 158f, 8f, paint(Color.parseColor("#C97B1E"), Paint.Style.STROKE).apply { strokeWidth = 4f })
        c.drawRect(86f, 44f, 106f, 158f, paint(Color.parseColor("#C97B1E")))
        c.drawRect(26f, 44f, 166f, 62f, paint(Color.parseColor("#E8A33D")))
        // ラベル
        rr(c, 52f, 108f, 140f, 146f, 6f, paint(Color.WHITE))
        c.drawText(label, 96f, 136f, textPaint(Color.parseColor("#6D4C00"), if (label.length > 3) 24f else 28f))
    }

    private fun drawDoc(c: Canvas, bandColor: Int, label: String, glyph: String) {
        docBase(c, bandColor, label)
        when (glyph) {
            "pdf" -> {
                c.drawText("PDF", 96f, 92f, textPaint(Color.parseColor("#C62828"), 34f))
                lines(c, 3, 104f)
            }
            "sheet" -> {
                c.drawText("X", 96f, 92f, textPaint(Color.parseColor("#2E7D32"), 44f))
                grid(c)
            }
            "word" -> {
                c.drawText("W", 96f, 92f, textPaint(Color.parseColor("#1565C0"), 44f))
                lines(c, 3, 104f)
            }
            "ppt" -> {
                c.drawText("P", 96f, 92f, textPaint(Color.parseColor("#E65100"), 44f))
                lines(c, 3, 104f)
            }
            "unknown" -> c.drawText("?", 96f, 108f, textPaint(Color.parseColor("#9E9E9E"), 64f))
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
        rr(c, 38f, 18f, 154f, 174f, 10f, paint(Color.parseColor("#263238")))
        c.drawText("</>", 96f, 104f, textPaint(Color.parseColor("#80DEEA"), 40f))
        c.drawRect(38f, 138f, 154f, 174f, paint(Color.parseColor("#00838F")))
        c.drawText(label, 96f, 166f, textPaint(Color.WHITE, if (label.length > 3) 24f else 28f))
    }

    private fun drawImage(c: Canvas, label: String) {
        rr(c, 24f, 34f, 168f, 150f, 10f, paint(Color.parseColor("#E1F5FE")))
        rr(c, 24f, 34f, 168f, 150f, 10f, paint(Color.parseColor("#81D4FA"), Paint.Style.STROKE).apply { strokeWidth = 4f })
        c.drawCircle(62f, 68f, 14f, paint(Color.parseColor("#F7C948")))
        val m1 = Path().apply { moveTo(24f, 150f); lineTo(78f, 88f); lineTo(120f, 150f); close() }
        c.drawPath(m1, paint(Color.parseColor("#2E7D5B")))
        val m2 = Path().apply { moveTo(92f, 150f); lineTo(134f, 104f); lineTo(168f, 150f); close() }
        c.drawPath(m2, paint(Color.parseColor("#66BB6A")))
        rr(c, 24f, 150f, 168f, 176f, 8f, paint(Color.parseColor("#0288D1")))
        c.drawText(label, 96f, 171f, textPaint(Color.WHITE, if (label.length > 3) 22f else 26f))
    }

    private fun drawVideo(c: Canvas, label: String) {
        rr(c, 20f, 40f, 172f, 152f, 10f, paint(Color.parseColor("#263238")))
        val hole = paint(Color.WHITE)
        for (i in 0 until 4) {
            val y = 56f + i * 24f
            rr(c, 30f, y, 42f, y + 12f, 3f, hole)
            rr(c, 150f, y, 162f, y + 12f, 3f, hole)
        }
        val play = Path().apply { moveTo(84f, 72f); lineTo(122f, 96f); lineTo(84f, 120f); close() }
        c.drawPath(play, paint(Color.WHITE))
        rr(c, 20f, 152f, 172f, 178f, 8f, paint(Color.parseColor("#C62828")))
        c.drawText(label, 96f, 173f, textPaint(Color.WHITE, if (label.length > 3) 22f else 26f))
    }

    private fun drawDisc(c: Canvas) {
        c.drawCircle(96f, 96f, 78f, paint(Color.parseColor("#212121")))
        val groove = paint(Color.parseColor("#424242"), Paint.Style.STROKE).apply { strokeWidth = 3f }
        c.drawCircle(96f, 96f, 62f, groove)
        c.drawCircle(96f, 96f, 50f, groove)
        c.drawCircle(96f, 96f, 30f, paint(Color.parseColor("#E5534B")))
        c.drawCircle(96f, 96f, 8f, paint(Color.WHITE))
    }

    private fun drawPlaylist(c: Canvas, label: String) {
        rr(c, 30f, 30f, 162f, 162f, 18f, paint(Color.parseColor("#7C5CD6")))
        val p = paint(Color.WHITE)
        rr(c, 52f, 58f, 140f, 68f, 5f, p)
        rr(c, 52f, 82f, 140f, 92f, 5f, p)
        rr(c, 52f, 106f, 112f, 116f, 5f, p)
        c.drawCircle(126f, 124f, 12f, p)
        c.drawRect(134f, 92f, 140f, 124f, p)
        c.drawText(label, 96f, 152f, textPaint(Color.WHITE, 24f))
    }

    private fun drawApk(c: Canvas) {
        rr(c, 30f, 30f, 162f, 162f, 24f, paint(Color.parseColor("#2E7D5B")))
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
        c.drawCircle(80f, 84f, 6f, paint(Color.parseColor("#2E7D5B")))
        c.drawCircle(112f, 84f, 6f, paint(Color.parseColor("#2E7D5B")))
        // 体
        rr(c, 64f, 102f, 128f, 140f, 8f, white)
    }

    private fun drawExe(c: Canvas, label: String) {
        rr(c, 30f, 36f, 162f, 156f, 8f, paint(Color.WHITE))
        rr(c, 30f, 36f, 162f, 156f, 8f, paint(Color.parseColor("#90A4AE"), Paint.Style.STROKE).apply { strokeWidth = 4f })
        c.drawRect(30f, 36f, 162f, 62f, paint(Color.parseColor("#90A4AE")))
        c.drawCircle(46f, 49f, 5f, paint(Color.WHITE))
        c.drawCircle(62f, 49f, 5f, paint(Color.WHITE))
        c.drawCircle(78f, 49f, 5f, paint(Color.WHITE))
        c.drawText(label, 96f, 118f, textPaint(Color.parseColor("#607D8B"), 30f))
    }
}
