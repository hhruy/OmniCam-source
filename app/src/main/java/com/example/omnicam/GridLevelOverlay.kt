package com.example.omnicam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * 取景辅助层：九宫格（两条竖线 + 两条横线，三分构图）。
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

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 九宫格：两条竖线 + 两条横线
        val thirdW = w / 3f
        val thirdH = h / 3f
        canvas.drawLine(thirdW, 0f, thirdW, h, gridPaint)
        canvas.drawLine(thirdW * 2f, 0f, thirdW * 2f, h, gridPaint)
        canvas.drawLine(0f, thirdH, w, thirdH, gridPaint)
        canvas.drawLine(0f, thirdH * 2f, w, thirdH * 2f, gridPaint)
    }
}
