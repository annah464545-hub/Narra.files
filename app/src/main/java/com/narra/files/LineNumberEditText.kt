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
    private val clipRect = Rect()
    private var gutterWidth = 0
    private var gutterDigits = 0

    init {
        numberPaint.textSize = textSize
        updatePadding()
    }

    private fun updatePadding() {
        val density = resources.displayMetrics.density
        gutterWidth = if (showLineNumbers) {
            numberPaint.textSize = textSize * 0.85f
            val digits = gutterDigits.coerceAtLeast(3)
            (numberPaint.measureText("0".repeat(digits)) + 12 * density).toInt()
        } else 0
        setPadding(gutterWidth + (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        if (showLineNumbers) {
            val lines = (text?.count { it == '\n' } ?: 0) + 1
            val digits = lines.toString().length
            if (digits != gutterDigits) {
                gutterDigits = digits
                updatePadding()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!showLineNumbers) return
        val layout = layout ?: return
        val t = text ?: return
        numberPaint.textSize = textSize * 0.85f
        canvas.getClipBounds(clipRect)
        // 1回の走査で論理行番号を数え、見えている範囲だけ描く（行数²の走査を避ける）
        var logicalLine = 1
        val lineCount = layout.lineCount
        for (i in 0 until lineCount) {
            val lineStart = layout.getLineStart(i)
            val isLogicalStart = i == 0 || (lineStart > 0 && t.getOrNull(lineStart - 1) == '\n')
            if (isLogicalStart) {
                val baseline = getLineBounds(i, lineRect)
                if (lineRect.bottom >= clipRect.top && lineRect.top <= clipRect.bottom) {
                    canvas.drawText(logicalLine.toString(), gutterWidth - 6f, baseline.toFloat(), numberPaint)
                }
                logicalLine++
            }
        }
    }
}
