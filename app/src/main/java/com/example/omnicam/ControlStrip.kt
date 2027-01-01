package com.example.omnicam

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Blackmagic Camera 风格的“参数条”：
 *
 * - 横向一排项目，左右滑动时最接近正中的项目自动成为选中项并放大、变红；其余缩小、变暗。
 * - 在选中项上**上下滑动**直接改变它的值（每滑过一个阈值步进一格），不需要弹窗。
 * - 点某个项目：未选中则先选中；已选中再点一下触发 [onTap]。
 *
 * 没有档位（steps 为空）的项目不能上下滑调值，只能点击。
 */
class ControlStrip @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    /** 一个可调档位。[value] 是实际值，[label] 是显示文本。 */
    data class Step(val value: Int, val label: String)

    /** 参数条中的一个项目。 */
    data class Item(
        val id: String,
        val title: String,
        val valueText: String,
        val steps: List<Step>,
        val currentStepIndex: Int
    )

    /** 用户在选中项上上下滑动，步进到了 [newIndex]（按 steps 顺序）。 */
    var onStep: ((item: Item, newIndex: Int) -> Unit)? = null

    /** 用户在选中项上**横向**滑动，步进到了 [newIndex]（按 steps 顺序，向左滑 = 下一档）。 */
    var onHorizontalStep: ((item: Item, newIndex: Int) -> Unit)? = null

    /** 选中项是否有“强度”这个额外维度（例如滤镜强度 0~100%）。有则上下滑调强度，否则上下滑换档位。 */
    var hasStrength: ((item: Item) -> Boolean)? = null

    /** 用户在选中项上上下滑动调节强度，[delta] 为增减的百分点。 */
    var onStrengthDelta: ((item: Item, delta: Int) -> Unit)? = null

    /** 用户点了一下已选中的项目。 */
    var onTap: ((item: Item) -> Unit)? = null

    /** 选中项变化（滑动或点击引起）。 */
    var onSelected: ((item: Item) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val scrollView = HorizontalScrollView(context)
    private val row = LinearLayout(context)
    private val cells = HashMap<String, Cell>()

    private var items: List<Item> = emptyList()
    private var selectedIndex = -1
    private var programmaticScroll = false

    // 拖动换档状态
    private var downX = 0f
    private var downY = 0f
    private var onSelectedCell = false
    private var gestureMode = 0 // 0=未定 1=纵向 2=横向(换档)
    private var dragDistance = 0f   // 横向拖动的原始像素距离
    private var previewSteps = 0    // 拖动过程中按 round(距离/步长) 算出的档数
    private var committedSteps = 0  // 已经实际应用到回调的档数

    private class Cell(val root: LinearLayout, val title: TextView, val value: TextView)

    init {
        clipToPadding = false

        scrollView.apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        row.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        scrollView.addView(row)
        addView(scrollView)

        scrollView.viewTreeObserver.addOnScrollChangedListener {
            if (!programmaticScroll) updateSelectionFromScroll()
        }
    }

    /** 设置数据并重建视图。[selectId] 指定初始选中项。 */
    fun setItems(newItems: List<Item>, selectId: String? = null) {
        items = newItems
        row.removeAllViews()
        cells.clear()
        for (item in newItems) {
            val cell = buildCell(item)
            cells[item.id] = cell
            row.addView(cell.root)
        }
        // 左右各留出"半屏 - 半格"的占位，让首尾项也能停到正中；格子少时也不会显得空旷
        val half = (resources.displayMetrics.widthPixels / 2f).toInt()
        val pad = (half - 31.dp).coerceAtLeast(0)
        row.setPadding(pad, 0, pad, 0)
        selectedIndex = -1
        val idx = selectId?.let { id -> newItems.indexOfFirst { it.id == id } } ?: -1
        val target = if (idx >= 0) idx else 0
        row.post { select(target, animate = false) }
    }

    /** 只更新某个项目的显示值（调值后调用），不重建视图。 */
    fun updateItem(item: Item) {
        val i = items.indexOfFirst { it.id == item.id }
        if (i < 0) return
        items = items.toMutableList().also { it[i] = item }
        cells[item.id]?.let { c ->
            c.value.text = item.valueText
            c.title.text = item.title
        }
    }

    /** 当前选中项 id。 */
    fun selectedId(): String? = items.getOrNull(selectedIndex)?.id

    private fun buildCell(item: Item): Cell {
        val title = TextView(context).apply {
            text = item.title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            gravity = Gravity.CENTER
        }
        val value = TextView(context).apply {
            text = item.valueText
            setTextColor(Color.parseColor("#B3FFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(62.dp, LayoutParams.MATCH_PARENT)
            setPadding(0, 4.dp, 0, 4.dp)
            addView(title)
            addView(value)
            isClickable = true
            isFocusable = true
            contentDescription = item.title
        }
        root.setOnClickListener { onCellClicked(item.id) }
        return Cell(root, title, value)
    }

    private fun onCellClicked(id: String) {
        val i = items.indexOfFirst { it.id == id }
        if (i < 0) return
        if (i != selectedIndex) {
            select(i, animate = true)
        } else {
            onTap?.invoke(items[i])
        }
    }

    /** 选中第 [index] 项，把它滚到正中并应用放大/高亮。 */
    fun select(index: Int, animate: Boolean = true) {
        if (index !in items.indices) return
        selectedIndex = index
        val cell = cells[items[index].id] ?: return
        val target = cell.root.left - scrollView.width / 2 + cell.root.width / 2
        programmaticScroll = true
        if (animate) scrollView.smoothScrollTo(target, 0) else scrollView.scrollTo(target, 0)
        programmaticScroll = false
        applyVisuals(animate)
        onSelected?.invoke(items[index])
    }

    /** 用户左右滑动时：找出最接近正中的项并选中。 */
    private fun updateSelectionFromScroll() {
        if (items.isEmpty()) return
        val center = scrollView.scrollX + scrollView.width / 2
        var best = 0
        var bestDist = Int.MAX_VALUE
        for ((i, item) in items.withIndex()) {
            val c = cells[item.id]?.root ?: continue
            val d = abs(c.left + c.width / 2 - center)
            if (d < bestDist) {
                bestDist = d
                best = i
            }
        }
        if (best != selectedIndex) select(best, animate = false)
    }

    private fun applyVisuals(animate: Boolean) {
        for ((i, item) in items.withIndex()) {
            val c = cells[item.id] ?: continue
            val isSel = i == selectedIndex
            c.title.setTextColor(
                if (isSel) Color.parseColor("#FFE53935") else Color.WHITE
            )
            c.value.setTextColor(
                if (isSel) Color.WHITE else Color.parseColor("#B3FFFFFF")
            )
            val scale = if (isSel) 1.15f else 0.95f
            val alpha = if (isSel) 1f else 0.8f
            if (animate) {
                c.root.animate().scaleX(scale).scaleY(scale).alpha(alpha).setDuration(160L).start()
            } else {
                c.root.scaleX = scale
                c.root.scaleY = scale
                c.root.alpha = alpha
            }
        }
    }

    // ------------------------------------------------------------------ 触摸：选中格上滑动调值
    //
    // 在“选中格”范围内按下后：
    //   - 横向滑 → 换档位（原图 → 黑白 → 复古 …），向左滑 = 下一档
    //   - 纵向滑 → 若该项目有强度（滤镜）则调强度；否则换档位
    // 在选中格之外按下：横向滑交给内部 HorizontalScrollView 滚动切换项目。

    @SuppressLint("ClickableViewAccessibility")
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                onSelectedCell = isInsideSelectedCell(ev.x, ev.y)
                gestureMode = 0
                dragDistance = 0f
                previewSteps = 0
                committedSteps = 0
            }
            MotionEvent.ACTION_MOVE -> {
                if (onSelectedCell && gestureMode == 0) {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    val adx = abs(dx)
                    val ady = abs(dy)
                    if (ady > touchSlop && ady > adx) {
                        gestureMode = 1
                        downY = ev.y
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                    if (adx > touchSlop) {
                        gestureMode = 2
                        downX = ev.x
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
            }
        }
        return gestureMode != 0
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (gestureMode == 0) return super.onTouchEvent(event)
        val item = items.getOrNull(selectedIndex)
        val cell = items.getOrNull(selectedIndex)?.let { cells[it.id]?.root }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val stepPx = STEP_PX_DP * density
                if (gestureMode == 2) {
                    // 横向拖动：格子跟手偏移，并按距离实时预览档位
                    dragDistance = event.x - downX
                    cell?.translationX = dragDistance * 0.55f
                    val steps = (-dragDistance / stepPx).roundToInt()
                    if (steps != previewSteps && item != null) {
                        previewSteps = steps
                        applyStep(item, steps - committedSteps, horizontal = true)
                        committedSteps = steps
                    }
                } else {
                    // 纵向：有强度则调强度，否则换档位
                    val dy = event.y - downY
                    val steps = (-dy / stepPx).roundToInt()
                    if (steps != previewSteps && item != null) {
                        val delta = steps - committedSteps
                        previewSteps = steps
                        committedSteps = steps
                        if (hasStrength?.invoke(item) == true) {
                            onStrengthDelta?.invoke(item, delta * 10)
                        } else {
                            applyStep(item, delta, horizontal = false)
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                // 松手吸附：按拖动距离换算成档数，不足一档的 SNAPSHOT_RATIO 部分弹回（撤销预览）
                val stepPx = STEP_PX_DP * density
                val raw = if (gestureMode == 2) -dragDistance / stepPx else previewSteps.toFloat()
                val whole = raw.toInt()
                val frac = abs(raw - whole)
                var final = whole
                if (frac >= SNAPSHOT_RATIO) final = if (raw > 0) whole + 1 else whole - 1
                // 预览已经走过了 committedSteps 档，这里补齐或撤销到 final
                if (item != null && final != committedSteps) {
                    applyStep(item, final - committedSteps, horizontal = gestureMode == 2)
                }
                cell?.animate()?.translationX(0f)?.setDuration(140L)?.start()
                gestureMode = 0
                onSelectedCell = false
                dragDistance = 0f
                previewSteps = 0
                committedSteps = 0
            }
            MotionEvent.ACTION_CANCEL -> {
                cell?.animate()?.translationX(0f)?.setDuration(140L)?.start()
                gestureMode = 0
                onSelectedCell = false
                dragDistance = 0f
                previewSteps = 0
                committedSteps = 0
            }
        }
        return true
    }

    private companion object {
        /** 换一档需要拖动的距离（dp），越大越“重”。 */
        const val STEP_PX_DP = 64f
        /** 松手时拖动超过一档的这个比例才吸附到下一档，否则弹回。 */
        const val SNAPSHOT_RATIO = 0.6f
    }

    private fun isInsideSelectedCell(x: Float, y: Float): Boolean {
        if (selectedIndex !in items.indices) return false
        val c = cells[items[selectedIndex].id]?.root ?: return false
        // 用屏幕坐标做命中，避免 row padding / scrollX 换算出错。
        // 不放宽判定范围：手指必须真的落在格子里才接管为“换档”手势，
        // 否则一律交给内部 HorizontalScrollView 滚动整条，避免在格子旁边按住拖不动。
        val cellLoc = IntArray(2)
        c.getLocationOnScreen(cellLoc)
        val selfLoc = IntArray(2)
        getLocationOnScreen(selfLoc)
        val left = cellLoc[0] - selfLoc[0]
        val right = left + c.width
        val top = cellLoc[1] - selfLoc[1]
        val bottom = top + c.height
        return x >= left && x <= right && y >= top && y <= bottom
    }

    /** 在 steps 顺序上步进 [delta] 格并回调。 */
    private fun applyStep(item: Item, delta: Int, horizontal: Boolean) {
        if (item.steps.isEmpty()) return
        val newIndex = (item.currentStepIndex + delta).coerceIn(0, item.steps.lastIndex)
        if (newIndex == item.currentStepIndex) return
        if (horizontal) onHorizontalStep?.invoke(item, newIndex) else onStep?.invoke(item, newIndex)
    }

    private val Int.dp: Int
        get() = (this * density).toInt()
}
