package com.example.omnicam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.sin

/**
 * 取景辅助层：九宫格 + 水平仪。
 * rollDegrees 由 MainActivity 的加速度传感器更新；绘制时让水平线反向旋转，
 * 并在中心用气泡位置和颜色提示当前倾斜程度。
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

    private val levelRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.argb(125, 255, 255, 255)
    }

    private val levelLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = Color.argb(210, 255, 255, 255)
    }

    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    private var rollDegrees = 0f

    fun setRollDegrees(degrees: Float) {
        rollDegrees = degrees
        invalidate()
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

        // 水平仪放在画面中央
        val cx = w / 2f
        val cy = h / 2f
        val levelRadius = 52f * density
        canvas.drawCircle(cx, cy, levelRadius, levelRingPaint)

        // roll 是设备相对水平面的倾斜角，水平线按同样角度反向旋转
        canvas.save()
        canvas.rotate(rollDegrees, cx, cy)
        canvas.drawLine(cx - levelRadius, cy, cx + levelRadius, cy, levelLinePaint)
        canvas.restore()

        // 气泡朝较高的一侧移动；接近水平时变绿
        val offset = (sin(Math.toRadians(rollDegrees.toDouble())).toFloat() *
            levelRadius * 0.82f)
        val nearLevel = abs(rollDegrees) < 1.5f
        bubblePaint.color = if (nearLevel) Color.rgb(76, 175, 80) else Color.WHITE
        canvas.drawCircle(cx + offset, cy, 5f * density, bubblePaint)
    }
}
