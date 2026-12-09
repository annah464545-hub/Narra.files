package com.narra.files

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.widget.EditText

// 行番号表示つきの編集欄
class LineNumberEditText(context: Context) : EditText(context) {

    var showLineNumbers: Boolean = true
        set(value) {
            field = value
            updatePadding()
            invalidate()
        }

    private val numberPaint = Paint().apply {
        color = Color.GRAY
        textAlign = Paint.Align.RIGHT
        isAntiAlias = true
    }
    private val lineRect = Rect()
    private var gutterWidth = 0

    init {
        numberPaint.textSize = textSize
        updatePadding()
    }

    private fun updatePadding() {
        val density = resources.displayMetrics.density
        gutterWidth = if (showLineNumbers) (44 * density).toInt() else 0
        setPadding(gutterWidth + (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (showLineNumbers) {
            numberPaint.textSize = textSize * 0.85f
            val layout = layout
            if (layout != null) {
                val lineCount = layout.lineCount
                for (i in 0 until lineCount) {
                    val baseline = layout.getLineBaseline(i)
                    // 折り返しの続き行には番号を出さない
                    if (i == 0 || layout.getLineStart(i) > 0 && text?.getOrNull(layout.getLineStart(i) - 1) == '\n') {
                        val lineNo = text?.subSequence(0, layout.getLineStart(i))?.count { it == '\n' }?.plus(1) ?: (i + 1)
                        canvas.drawText(lineNo.toString(), gutterWidth - 6f, baseline.toFloat(), numberPaint)
                    }
                }
            }
        }
        super.onDraw(canvas)
    }
}
