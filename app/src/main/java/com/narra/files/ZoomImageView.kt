package com.narra.files

import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

// ピンチ拡大・ダブルタップ拡大・パン・スワイプ（未拡大時）に対応する画像表示
class ZoomImageView(context: Context) : AppCompatImageView(context) {

    var onSwipeLeft: (() -> Unit)? = null
    var onSwipeRight: (() -> Unit)? = null
    var onTap: (() -> Unit)? = null

    private val matrix = Matrix()
    private var baseScale = 1f
    private var scale = 1f
    private var transX = 0f
    private var transY = 0f
    private var imgW = 0f
    private var imgH = 0f

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val newScale = (scale * detector.scaleFactor).coerceIn(1f, 5f)
            val factor = newScale / scale
            // 焦点を中心に拡大
            transX = detector.focusX - (detector.focusX - transX) * factor
            transY = detector.focusY - (detector.focusY - transY) * factor
            scale = newScale
            clamp()
            applyMatrix()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            onTap?.invoke()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (scale > 1.01f) {
                resetZoom()
            } else {
                val target = 2.5f
                transX = e.x - (e.x - transX) * target
                transY = e.y - (e.y - transY) * target
                scale = target
                clamp()
                applyMatrix()
            }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (scale > 1.01f) {
                transX -= distanceX
                transY -= distanceY
                clamp()
                applyMatrix()
                return true
            }
            return false
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (scale <= 1.01f && e1 != null) {
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (kotlin.math.abs(dx) > 80 && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f) {
                    if (dx < 0) onSwipeLeft?.invoke() else onSwipeRight?.invoke()
                    return true
                }
            }
            return false
        }
    })

    init {
        scaleType = ScaleType.MATRIX
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        if (drawable != null) {
            imgW = drawable.intrinsicWidth.toFloat()
            imgH = drawable.intrinsicHeight.toFloat()
            post { resetZoom() }
        }
    }

    fun resetZoom() {
        if (imgW <= 0 || width == 0) return
        baseScale = minOf(width / imgW, height / imgH)
        scale = 1f
        transX = (width - imgW * baseScale) / 2f
        transY = (height - imgH * baseScale) / 2f
        applyMatrix()
    }

    private fun clamp() {
        val dispW = imgW * baseScale * scale
        val dispH = imgH * baseScale * scale
        transX = if (dispW <= width) (width - dispW) / 2f else transX.coerceIn(width - dispW, 0f)
        transY = if (dispH <= height) (height - dispH) / 2f else transY.coerceIn(height - dispH, 0f)
    }

    private fun applyMatrix() {
        matrix.reset()
        matrix.postScale(baseScale * scale, baseScale * scale)
        matrix.postTranslate(transX, transY)
        imageMatrix = matrix
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        resetZoom()
    }
}
