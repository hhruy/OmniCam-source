package com.example.omnicam

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatRadioButton

/**
 * 独立设置页：滤镜与强度、水印、定时拍照、九宫格、底部布局、恢复默认设置。
 * 读写与主界面相同的 SharedPreferences（见 [AppPrefs]），返回取景页时主界面会自动重新读取。
 */
class SettingsActivity : AppCompatActivity() {

    private var currentFilter = Filter.NONE
    private var filterStrength = 100
    private var watermarkEnabled = false
    private var watermarkText = ""
    private var gridEnabled = false
    private var timerSeconds = 0
    private var controlLayout: ControlLayout = ControlLayout.DEFAULT
    private var lastNonNoneFilter: Filter = Filter.VINTAGE

    private lateinit var listRoot: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadSettings()
        setContentView(R.layout.activity_settings)
        listRoot = findViewById(R.id.settingsList)
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        rebuildRows()
    }

    // ---------------------------------------------------------------- 设置列表

    private fun rebuildRows() {
        listRoot.removeAllViews()

        val filterValue = when {
            currentFilter == Filter.NONE -> getString(R.string.value_original)
            filterStrength < 100 -> getString(R.string.value_filter_strength, currentFilter.label, filterStrength)
            else -> currentFilter.label
        }
        addRow(getString(R.string.settings_filter), filterValue) { showFilterDialog() }

        addRow(
            getString(R.string.settings_watermark),
            getString(if (watermarkEnabled) R.string.value_on else R.string.value_off)
        ) { showWatermarkDialog() }

        addRow(
            getString(R.string.settings_timer),
            if (timerSeconds == 0) getString(R.string.value_off) else getString(R.string.value_seconds, timerSeconds)
        ) { showTimerDialog() }

        addRow(
            getString(R.string.settings_grid),
            getString(if (gridEnabled) R.string.value_on else R.string.value_off)
        ) {
            gridEnabled = !gridEnabled
            persistSettings()
            rebuildRows()
        }

        addRow(
            getString(R.string.edit_layout_title),
            getString(if (controlLayout == ControlLayout.DEFAULT) R.string.settings_default else R.string.settings_custom)
        ) { showEditLayoutDialog() }

        addRow(
            getString(R.string.settings_reset),
            getString(R.string.settings_reset_confirm),
            titleColor = Color.parseColor("#FFE53935")
        ) { confirmResetSettings() }
    }

    private fun addRow(
        title: String,
        subtitle: String,
        titleColor: Int = Color.WHITE,
        onClick: () -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(20.dp, 14.dp, 20.dp, 14.dp)
            val out = TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
            setBackgroundResource(out.resourceId)
            isClickable = true
            isFocusable = true
            contentDescription = title
        }
        row.addView(TextView(this).apply {
            text = title
            setTextColor(titleColor)
            textSize = 15f
        })
        row.addView(TextView(this).apply {
            text = subtitle
            setTextColor(Color.parseColor("#B3FFFFFF"))
            textSize = 12f
            setPadding(0, 3.dp, 0, 0)
        })
        row.setOnClickListener { onClick() }
        listRoot.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        listRoot.addView(View(this).apply { setBackgroundColor(Color.parseColor("#26FFFFFF")) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (0.5f * resources.displayMetrics.density).toInt().coerceAtLeast(1)))
    }

    // ---------------------------------------------------------------- 滤镜与强度

    private fun showFilterDialog() {
        val filters = Filter.values()
        val pad = 20.dp

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val radioGroup = RadioGroup(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val buttons = ArrayList<AppCompatRadioButton>(filters.size)
        filters.forEach { filter ->
            val button = AppCompatRadioButton(this).apply {
                id = View.generateViewId()
                text = filter.label
                isChecked = filter == currentFilter
            }
            buttons.add(button)
            radioGroup.addView(button)
        }

        val strengthLabel = TextView(this).apply {
            text = getString(R.string.filter_strength, filterStrength)
        }
        val seekBar = SeekBar(this).apply {
            max = 100
            progress = filterStrength
            isEnabled = currentFilter != Filter.NONE
        }
        val hint = TextView(this).apply {
            text = getString(R.string.filter_strength_hint)
            textSize = 12f
        }
        container.addView(radioGroup)
        container.addView(strengthLabel)
        container.addView(
            seekBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        container.addView(hint)
        // 滤镜较多，放在 ScrollView 里，小屏手机上滑杆也能完整显示
        val scroll = ScrollView(this).apply {
            addView(container)
        }

        var selected = currentFilter
        var workingStrength = filterStrength
        radioGroup.setOnCheckedChangeListener { _, checkedId ->
            val index = buttons.indexOfFirst { it.id == checkedId }
            if (index >= 0) {
                selected = filters[index]
                seekBar.isEnabled = selected != Filter.NONE
            }
        }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                workingStrength = progress
                strengthLabel.text = getString(R.string.filter_strength, progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        AlertDialog.Builder(this)
            .setTitle(R.string.choose_filter)
            .setView(scroll)
            .setPositiveButton(R.string.ok) { _, _ ->
                currentFilter = selected
                filterStrength = workingStrength
                if (currentFilter != Filter.NONE) {
                    lastNonNoneFilter = currentFilter
                    if (filterStrength == 0) filterStrength = 100
                }
                persistSettings()
                rebuildRows()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------------------------------------------------------------- 水印

    private fun showWatermarkDialog() {
        val pad = 20.dp

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
        }
        val enableSwitch = Switch(this).apply {
            text = getString(R.string.watermark_switch)
            isChecked = watermarkEnabled
        }
        val editText = EditText(this).apply {
            hint = getString(R.string.watermark_hint)
            setText(watermarkText)
        }
        container.addView(enableSwitch)
        container.addView(
            editText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        AlertDialog.Builder(this)
            .setTitle(R.string.watermark_title)
            .setView(container)
            .setPositiveButton(R.string.ok) { _, _ ->
                watermarkEnabled = enableSwitch.isChecked
                watermarkText = editText.text.toString().trim()
                persistSettings()
                rebuildRows()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------------------------------------------------------------- 定时

    private fun showTimerDialog() {
        val labels = TIMER_OPTIONS.map {
            if (it == 0) getString(R.string.timer_disabled) else getString(R.string.timer_seconds_option, it)
        }.toTypedArray()
        val checked = TIMER_OPTIONS.indexOf(timerSeconds).let { if (it >= 0) it else 0 }
        AlertDialog.Builder(this)
            .setTitle(R.string.choose_timer)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                timerSeconds = TIMER_OPTIONS[which]
                persistSettings()
                rebuildRows()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------------------------------------------------------------- 编辑底部布局

    private fun showEditLayoutDialog() {
        var primary = controlLayout.primary.toMutableList()
        var more = controlLayout.more.toMutableList()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12.dp, 8.dp, 12.dp, 0)
        }
        val editRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply {
            addView(editRoot)
        }
        container.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (360 * resources.displayMetrics.density).toInt()
            )
        )

        fun rebuild() {
            editRoot.removeAllViews()
            editRoot.addView(sectionLabel(R.string.edit_layout_section_primary))
            if (primary.isEmpty()) editRoot.addView(emptyHint())
            primary.forEachIndexed { i, kind -> editRoot.addView(itemRow(kind, i, primary, more, isPrimary = true) { rebuild() }) }
            editRoot.addView(sectionLabel(R.string.edit_layout_section_more))
            if (more.isEmpty()) editRoot.addView(emptyHint())
            more.forEachIndexed { i, kind -> editRoot.addView(itemRow(kind, i, primary, more, isPrimary = false) { rebuild() }) }
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.edit_layout_title)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.edit_layout_reset) { _, _ ->
                controlLayout = ControlLayout.DEFAULT
                persistLayout()
                rebuildRows()
            }
            .setPositiveButton(R.string.ok) { _, _ ->
                controlLayout = ControlLayout.sanitize(primary, more)
                persistLayout()
                rebuildRows()
            }
        rebuild()
        builder.show()
    }

    private fun sectionLabel(resId: Int): TextView = TextView(this).apply {
        text = getString(resId)
        setTextColor(Color.parseColor("#FFE53935"))
        textSize = 12f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(4.dp, 14.dp, 4.dp, 4.dp)
    }

    private fun emptyHint(): TextView = TextView(this).apply {
        text = getString(R.string.edit_layout_empty_hint)
        setTextColor(Color.parseColor("#80FFFFFF"))
        textSize = 12f
        setPadding(4.dp, 4.dp, 4.dp, 4.dp)
    }

    private fun itemRow(
        kind: ControlKind,
        index: Int,
        primary: MutableList<ControlKind>,
        more: MutableList<ControlKind>,
        isPrimary: Boolean,
        onChange: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 2.dp, 0, 2.dp)
        }
        val icon = android.widget.ImageView(this).apply {
            setImageResource(kind.icon)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(28.dp, 28.dp).apply { marginEnd = 10.dp }
        }
        val label = TextView(this).apply {
            text = getString(kind.labelRes)
            setTextColor(Color.WHITE)
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(icon)
        row.addView(label)
        row.addView(smallButton("↑") {
            val list = if (isPrimary) primary else more
            if (index > 0) {
                val k = list.removeAt(index)
                list.add(index - 1, k)
                onChange()
            }
        })
        row.addView(smallButton("↓") {
            val list = if (isPrimary) primary else more
            if (index < list.size - 1) {
                val k = list.removeAt(index)
                list.add(index + 1, k)
                onChange()
            }
        })
        row.addView(smallButton(if (isPrimary) "»" else "«") {
            val from = if (isPrimary) primary else more
            val to = if (isPrimary) more else primary
            val k = from.removeAt(index)
            to.add(k)
            onChange()
        })
        return row
    }

    private fun smallButton(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 16f
        gravity = Gravity.CENTER
        val out = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, out, true)
        setBackgroundResource(out.resourceId)
        layoutParams = LinearLayout.LayoutParams(40.dp, 40.dp)
        setOnClickListener { onClick() }
        contentDescription = text
    }

    // ---------------------------------------------------------------- 恢复默认

    private fun confirmResetSettings() {
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_reset)
            .setMessage(R.string.settings_reset_confirm)
            .setPositiveButton(R.string.settings_reset) { _, _ -> resetSettings() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** 只恢复拍摄与布局的自定义设置，不清除最近照片、扫码历史和相机权限。 */
    private fun resetSettings() {
        currentFilter = Filter.NONE
        filterStrength = 100
        watermarkEnabled = false
        watermarkText = ""
        gridEnabled = false
        timerSeconds = 0
        lastNonNoneFilter = Filter.VINTAGE
        controlLayout = ControlLayout.DEFAULT
        persistSettings()
        persistLayout()
        rebuildRows()
        Toast.makeText(this, R.string.settings_reset_done, Toast.LENGTH_SHORT).show()
    }

    // ---------------------------------------------------------------- 本地设置

    private fun loadSettings() {
        val prefs = getSharedPreferences(AppPrefs.NAME, MODE_PRIVATE)
        val savedFilter = prefs.getString(AppPrefs.FILTER, null)
        if (savedFilter != null) {
            currentFilter = try {
                Filter.valueOf(savedFilter)
            } catch (t: Throwable) {
                Filter.NONE
            }
        }
        filterStrength = prefs.getInt(AppPrefs.FILTER_STRENGTH, 100).coerceIn(0, 100)
        watermarkEnabled = prefs.getBoolean(AppPrefs.WATERMARK_ENABLED, false)
        watermarkText = prefs.getString(AppPrefs.WATERMARK_TEXT, "") ?: ""
        gridEnabled = prefs.getBoolean(AppPrefs.GRID, false)
        val savedTimer = prefs.getInt(AppPrefs.TIMER, 0)
        timerSeconds = if (TIMER_OPTIONS.contains(savedTimer)) savedTimer else 0
        controlLayout = ControlLayout.deserialize(prefs.getString(AppPrefs.CONTROL_LAYOUT, null))
        val savedLastFilter = prefs.getString(AppPrefs.LAST_FILTER, null)
        lastNonNoneFilter = savedLastFilter?.let { n ->
            try { Filter.valueOf(n) } catch (t: Throwable) { null }
        }?.takeIf { it != Filter.NONE } ?: Filter.VINTAGE
    }

    private fun persistSettings() {
        getSharedPreferences(AppPrefs.NAME, MODE_PRIVATE).edit()
            .putString(AppPrefs.FILTER, currentFilter.name)
            .putInt(AppPrefs.FILTER_STRENGTH, filterStrength)
            .putBoolean(AppPrefs.WATERMARK_ENABLED, watermarkEnabled)
            .putString(AppPrefs.WATERMARK_TEXT, watermarkText)
            .putBoolean(AppPrefs.GRID, gridEnabled)
            .putInt(AppPrefs.TIMER, timerSeconds)
            .putString(AppPrefs.LAST_FILTER, lastNonNoneFilter.name)
            .apply()
    }

    private fun persistLayout() {
        getSharedPreferences(AppPrefs.NAME, MODE_PRIVATE).edit()
            .putString(AppPrefs.CONTROL_LAYOUT, controlLayout.serialize())
            .apply()
    }

    private val Int.dp: Int
        get() = (this * resources.displayMetrics.density).toInt()

    private companion object {
        val TIMER_OPTIONS = intArrayOf(0, 3, 5, 10)
    }
}
