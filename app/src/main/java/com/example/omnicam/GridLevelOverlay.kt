package com.example.omnicam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * 取景辅助层，样式见 [STYLE_*]：
 * - [STYLE_THIRDS]：九宫格（三分构图）
 * - [STYLE_GOLDEN]：黄金分割线
 * - [STYLE_DIAGONAL]：九宫格 + 两条对角线
 */
class GridLevelOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.argb(75, 255, 255, 255)
    }

    var style: Int = STYLE_THIRDS
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        when (style) {
            STYLE_GOLDEN -> {
                val g = 0.381966f
                canvas.drawLine(w * g, 0f, w * g, h, gridPaint)
                canvas.drawLine(w * (1f - g), 0f, w * (1f - g), h, gridPaint)
                canvas.drawLine(0f, h * g, w, h * g, gridPaint)
                canvas.drawLine(0f, h * (1f - g), w, h * (1f - g), gridPaint)
            }
            STYLE_DIAGONAL -> {
                drawThirds(canvas, w, h)
                canvas.drawLine(0f, 0f, w, h, gridPaint)
                canvas.drawLine(w, 0f, 0f, h, gridPaint)
            }
            else -> drawThirds(canvas, w, h)
        }
    }

    private fun drawThirds(canvas: Canvas, w: Float, h: Float) {
        val thirdW = w / 3f
        val thirdH = h / 3f
        canvas.drawLine(thirdW, 0f, thirdW, h, gridPaint)
        canvas.drawLine(thirdW * 2f, 0f, thirdW * 2f, h, gridPaint)
        canvas.drawLine(0f, thirdH, w, thirdH, gridPaint)
        canvas.drawLine(0f, thirdH * 2f, w, thirdH * 2f, gridPaint)
    }

    companion object {
        const val STYLE_THIRDS = 0
        const val STYLE_GOLDEN = 1
        const val STYLE_DIAGONAL = 2
    }
}
