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
    private var initialized = false

    init {
        numberPaint.textSize = textSize
        updatePadding()
        initialized = true
    }

    // 文字サイズ変更時もガター幅を再計算する（桁数変化のときだけでは幅が古いままになる）
    override fun setTextSize(unit: Int, size: Float) {
        super.setTextSize(unit, size)
        if (initialized) {
            updatePadding()
            invalidate()
        }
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
        // 見えている範囲のレイアウト行だけを対象にする（全行ぶんgetLineBoundsを呼ばない）
        val padTop = totalPaddingTop
        val firstLine = layout.getLineForVertical(maxOf(0, clipRect.top - padTop))
        val lastLine = layout.getLineForVertical(maxOf(0, clipRect.bottom - padTop))
        // 可視範囲の先頭より前の論理行数を数える（全文コピーはしない）
        var logicalLine = 1
        val firstStart = layout.getLineStart(firstLine)
        var idx = 0
        while (idx < firstStart) {
            if (t[idx] == '\n') logicalLine++
            idx++
        }
        for (i in firstLine..lastLine) {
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
