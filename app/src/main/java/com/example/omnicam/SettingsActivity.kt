package com.example.omnicam

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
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
 * 独立设置页：滤镜与强度、水印、定时拍照、九宫格与网格样式、画幅比例、滤镜显示管理、
 * 专业模式（ISO / 快门 / 对焦）、底部布局、恢复默认设置。
 * 读写与主界面相同的 SharedPreferences（见 [AppPrefs]），返回取景页时主界面会自动重新读取。
 */
class SettingsActivity : AppCompatActivity() {

    private var currentFilter = Filter.NONE
    private var filterStrength = 100
    private var watermarkEnabled = false
    private var watermarkText = ""
    private var watermarkPosition = 0
    private var watermarkSize = 100
    private var watermarkAlpha = 100
    private var gridEnabled = false
    private var gridStyle = GridLevelOverlay.STYLE_THIRDS
    private var timerSeconds = 0
    private var controlLayout: ControlLayout = ControlLayout.DEFAULT
    private var lastNonNoneFilter: Filter = Filter.VINTAGE
    private var hiddenFilters: MutableSet<Filter> = HashSet()
    private var aspectRatio = "4:3"
    private var proEnabled = false
    private var proIso = 400
    private var proExposureNs = 10_000_000L
    private var proFocusDistance = 0f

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

        addRow(getString(R.string.settings_grid_style), gridStyleLabel(gridStyle)) { showGridStyleDialog() }

        addRow(getString(R.string.settings_aspect), aspectRatio) { showAspectDialog() }

        addRow(
            getString(R.string.settings_filter_hidden),
            getString(R.string.value_on) + " " + visibleFilterCount() + "/" + Filter.values().size
        ) { showFilterVisibilityDialog() }

        val supported = cameraCharacteristics() != null
        addRow(
            getString(R.string.settings_pro),
            if (!supported) getString(R.string.pro_auto) else getString(if (proEnabled) R.string.pro_manual else R.string.pro_auto)
        ) {
            if (!supported) {
                toast(R.string.pro_unsupported)
            } else {
                proEnabled = !proEnabled
                persistSettings()
                rebuildRows()
            }
        }
        if (proEnabled && supported) {
            addRow(getString(R.string.settings_pro_iso), "ISO $proIso") { showProIsoDialog() }
            addRow(
                getString(R.string.settings_pro_shutter),
                getString(R.string.pro_value_ms, proExposureNs / 1_000_000f)
            ) { showProShutterDialog() }
            addRow(
                getString(R.string.settings_pro_focus),
                getString(R.string.pro_value_diopter, proFocusDistance)
            ) { showProFocusDialog() }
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

    private fun gridStyleLabel(style: Int): String = when (style) {
        GridLevelOverlay.STYLE_GOLDEN -> getString(R.string.grid_style_golden)
        GridLevelOverlay.STYLE_DIAGONAL -> getString(R.string.grid_style_diagonal)
        else -> getString(R.string.grid_style_thirds)
    }

    private fun visibleFilterCount(): Int {
        val shown = Filter.values().count { it !in hiddenFilters }
        return if (shown == 0) Filter.values().size else shown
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

    /** 哪些滤镜在滤镜面板里显示（勾选=显示）。 */
    private fun showFilterVisibilityDialog() {
        val filters = Filter.values()
        val visible = BooleanArray(filters.size) { filters[it] !in hiddenFilters }
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_filter_hidden)
            .setMessage(R.string.settings_filter_hidden_hint)
            .setMultiChoiceItems(filters.map { it.label }.toTypedArray(), visible) { _, which, isChecked ->
                visible[which] = isChecked
            }
            .setPositiveButton(R.string.ok) { _, _ ->
                val next = HashSet<Filter>()
                filters.forEachIndexed { index, f ->
                    if (!visible[index] && f != Filter.NONE) next.add(f)
                }
                hiddenFilters = next
                if (currentFilter in hiddenFilters) currentFilter = Filter.NONE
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
            setPadding(pad, pad / 2, pad, 0)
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

        container.addView(TextView(this).apply {
            text = getString(R.string.watermark_position)
            textSize = 13f
            setPadding(0, 10.dp, 0, 0)
        })
        var position = watermarkPosition
        val posLabels = arrayOf(
            getString(R.string.wm_pos_bottom_left),
            getString(R.string.wm_pos_bottom_right),
            getString(R.string.wm_pos_top_left),
            getString(R.string.wm_pos_top_right)
        )
        val posGroup = RadioGroup(this).apply { orientation = LinearLayout.VERTICAL }
        val posButtons = ArrayList<AppCompatRadioButton>()
        posLabels.forEachIndexed { index, label ->
            val rb = AppCompatRadioButton(this).apply {
                id = View.generateViewId()
                text = label
                textSize = 13f
                isChecked = index == position
            }
            posButtons.add(rb)
            posGroup.addView(rb)
        }
        posGroup.setOnCheckedChangeListener { _, checkedId ->
            val index = posButtons.indexOfFirst { it.id == checkedId }
            if (index >= 0) position = index
        }
        container.addView(posGroup)

        var sizePercent = watermarkSize
        val sizeLabel = TextView(this).apply { text = getString(R.string.watermark_size, sizePercent) }
        val sizeSeek = SeekBar(this).apply {
            max = 150
            progress = (watermarkSize - 50).coerceIn(0, 150)
        }
        sizeSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                sizePercent = progress + 50
                sizeLabel.text = getString(R.string.watermark_size, sizePercent)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        container.addView(sizeLabel)
        container.addView(sizeSeek, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        var alphaPercent = watermarkAlpha
        val alphaLabel = TextView(this).apply { text = getString(R.string.watermark_alpha, alphaPercent) }
        val alphaSeek = SeekBar(this).apply {
            max = 80
            progress = (watermarkAlpha - 20).coerceIn(0, 80)
        }
        alphaSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                alphaPercent = progress + 20
                alphaLabel.text = getString(R.string.watermark_alpha, alphaPercent)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        container.addView(alphaLabel)
        container.addView(alphaSeek, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(this).apply { addView(container) }

        AlertDialog.Builder(this)
            .setTitle(R.string.watermark_title)
            .setView(scroll)
            .setPositiveButton(R.string.ok) { _, _ ->
                watermarkEnabled = enableSwitch.isChecked
                watermarkText = editText.text.toString().trim()
                watermarkPosition = position
                watermarkSize = sizePercent
                watermarkAlpha = alphaPercent
                persistSettings()
                rebuildRows()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------------------------------------------------------------- 定时与网格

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

    private fun showGridStyleDialog() {
        val labels = arrayOf(
            getString(R.string.grid_style_thirds),
            getString(R.string.grid_style_golden),
            getString(R.string.grid_style_diagonal)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_grid_style)
            .setSingleChoiceItems(labels, gridStyle.coerceIn(0, 2)) { dialog, which ->
                gridStyle = which
                persistSettings()
                rebuildRows()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showAspectDialog() {
        val values = arrayOf("4:3", "16:9", "1:1")
        val labels = arrayOf(
            getString(R.string.aspect_43),
            getString(R.string.aspect_169),
            getString(R.string.aspect_11)
        )
        val checked = values.indexOf(aspectRatio).let { if (it >= 0) it else 0 }
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_aspect)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                aspectRatio = values[which]
                persistSettings()
                rebuildRows()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------------------------------------------------------------- 专业模式

    private fun cameraCharacteristics(): CameraCharacteristics? {
        return try {
            val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val ids = manager.cameraIdList
            if (ids.isEmpty()) return null
            var chosen = ids[0]
            for (id in ids) {
                val facing = manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    chosen = id
                    break
                }
            }
            val chars = manager.getCameraCharacteristics(chosen)
            val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            val expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            if (isoRange == null || expRange == null) null else chars
        } catch (t: Throwable) {
            null
        }
    }

    private fun isoForProgress(progress: Int, min: Int, max: Int): Int {
        if (max <= min) return min
        val value = min * Math.pow(max.toDouble() / min.toDouble(), progress / 100.0)
        return kotlin.math.round(value).toInt().coerceIn(min, max)
    }

    private fun progressForIso(iso: Int, min: Int, max: Int): Int {
        if (max <= min || iso <= min) return 0
        val p = 100.0 * Math.log(iso.toDouble() / min.toDouble()) / Math.log(max.toDouble() / min.toDouble())
        return p.toInt().coerceIn(0, 100)
    }

    private fun nsForProgress(progress: Int, min: Long, max: Long): Long {
        if (max <= min) return min
        val value = min.toDouble() * Math.pow(max.toDouble() / min.toDouble(), progress / 100.0)
        return value.toLong().coerceIn(min, max)
    }

    private fun progressForNs(ns: Long, min: Long, max: Long): Int {
        if (max <= min || ns <= min) return 0
        val p = 100.0 * Math.log(ns.toDouble() / min.toDouble()) / Math.log(max.toDouble() / min.toDouble())
        return p.toInt().coerceIn(0, 100)
    }

    private fun showProIsoDialog() {
        val range = cameraCharacteristics()?.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        if (range == null) {
            toast(R.string.pro_unsupported)
            return
        }
        val isoMin = range.lower.coerceAtLeast(1)
        val isoMax = range.upper.coerceAtLeast(isoMin + 1)
        val label = TextView(this).apply { text = "ISO $proIso" }
        val seek = SeekBar(this).apply {
            max = 100
            progress = progressForIso(proIso, isoMin, isoMax)
        }
        var iso = proIso
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                iso = isoForProgress(progress, isoMin, isoMax)
                label.text = "ISO $iso"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp, 10.dp, 20.dp, 0)
            addView(label)
            addView(seek, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_pro_iso)
            .setView(container)
            .setPositiveButton(R.string.ok) { _, _ ->
                proIso = iso
                persistPro()
                rebuildRows()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showProShutterDialog() {
        val range = cameraCharacteristics()?.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        if (range == null) {
            toast(R.string.pro_unsupported)
            return
        }
        val isoMin = range.lower.coerceAtLeast(1L)
        val isoMax = range.upper.coerceAtLeast(isoMin + 1L)
        val label = TextView(this).apply { text = getString(R.string.pro_value_ms, proExposureNs / 1_000_000f) }
        val seek = SeekBar(this).apply {
            max = 100
            progress = progressForNs(proExposureNs, isoMin, isoMax)
        }
        var ns = proExposureNs
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                ns = nsForProgress(progress, isoMin, isoMax)
                label.text = getString(R.string.pro_value_ms, ns / 1_000_000f)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp, 10.dp, 20.dp, 0)
            addView(label)
            addView(seek, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_pro_shutter)
            .setView(container)
            .setPositiveButton(R.string.ok) { _, _ ->
                proExposureNs = ns
                persistPro()
                rebuildRows()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showProFocusDialog() {
        val maxDiopter = cameraCharacteristics()?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val label = TextView(this).apply { text = getString(R.string.pro_value_diopter, proFocusDistance) }
        val seek = SeekBar(this).apply {
            max = 100
            progress = if (maxDiopter > 0f) (100f * proFocusDistance / maxDiopter).toInt().coerceIn(0, 100) else 0
        }
        var distance = proFocusDistance
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                distance = maxDiopter * progress / 100f
                label.text = getString(R.string.pro_value_diopter, distance)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp, 10.dp, 20.dp, 0)
            addView(label)
            addView(seek, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_pro_focus)
            .setView(container)
            .setPositiveButton(R.string.ok) { _, _ ->
                proFocusDistance = distance
                persistPro()
                rebuildRows()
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
        watermarkPosition = 0
        watermarkSize = 100
        watermarkAlpha = 100
        gridEnabled = false
        gridStyle = GridLevelOverlay.STYLE_THIRDS
        timerSeconds = 0
        lastNonNoneFilter = Filter.VINTAGE
        controlLayout = ControlLayout.DEFAULT
        hiddenFilters = HashSet()
        aspectRatio = "4:3"
        proEnabled = false
        proIso = 400
        proExposureNs = 10_000_000L
        proFocusDistance = 0f
        persistSettings()
        persistLayout()
        persistPro()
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
        watermarkPosition = prefs.getInt(AppPrefs.WATERMARK_POSITION, 0).coerceIn(0, 3)
        watermarkSize = prefs.getInt(AppPrefs.WATERMARK_SIZE, 100).coerceIn(50, 200)
        watermarkAlpha = prefs.getInt(AppPrefs.WATERMARK_ALPHA, 100).coerceIn(20, 100)
        gridEnabled = prefs.getBoolean(AppPrefs.GRID, false)
        gridStyle = prefs.getInt(AppPrefs.GRID_STYLE, GridLevelOverlay.STYLE_THIRDS).coerceIn(0, 2)
        val savedTimer = prefs.getInt(AppPrefs.TIMER, 0)
        timerSeconds = if (TIMER_OPTIONS.contains(savedTimer)) savedTimer else 0
        controlLayout = ControlLayout.deserialize(prefs.getString(AppPrefs.CONTROL_LAYOUT, null))
        val savedLastFilter = prefs.getString(AppPrefs.LAST_FILTER, null)
        lastNonNoneFilter = savedLastFilter?.let { n ->
            try { Filter.valueOf(n) } catch (t: Throwable) { null }
        }?.takeIf { it != Filter.NONE } ?: Filter.VINTAGE
        hiddenFilters = (prefs.getString(AppPrefs.HIDDEN_FILTERS, "") ?: "")
            .split(',')
            .mapNotNull { n -> try { Filter.valueOf(n.trim()) } catch (t: Throwable) { null } }
            .toMutableSet()
        aspectRatio = prefs.getString(AppPrefs.ASPECT_RATIO, "4:3") ?: "4:3"
        proEnabled = prefs.getBoolean(AppPrefs.PRO_ENABLED, false)
        proIso = prefs.getInt(AppPrefs.PRO_ISO, 400)
        proExposureNs = prefs.getLong(AppPrefs.PRO_EXPOSURE, 10_000_000L)
        proFocusDistance = prefs.getFloat(AppPrefs.PRO_FOCUS, 0f)
    }

    private fun persistSettings() {
        getSharedPreferences(AppPrefs.NAME, MODE_PRIVATE).edit()
            .putString(AppPrefs.FILTER, currentFilter.name)
            .putInt(AppPrefs.FILTER_STRENGTH, filterStrength)
            .putBoolean(AppPrefs.WATERMARK_ENABLED, watermarkEnabled)
            .putString(AppPrefs.WATERMARK_TEXT, watermarkText)
            .putInt(AppPrefs.WATERMARK_POSITION, watermarkPosition)
            .putInt(AppPrefs.WATERMARK_SIZE, watermarkSize)
            .putInt(AppPrefs.WATERMARK_ALPHA, watermarkAlpha)
            .putBoolean(AppPrefs.GRID, gridEnabled)
            .putInt(AppPrefs.GRID_STYLE, gridStyle)
            .putInt(AppPrefs.TIMER, timerSeconds)
            .putString(AppPrefs.LAST_FILTER, lastNonNoneFilter.name)
            .putString(AppPrefs.HIDDEN_FILTERS, hiddenFilters.joinToString(",") { it.name })
            .putString(AppPrefs.ASPECT_RATIO, aspectRatio)
            .putBoolean(AppPrefs.PRO_ENABLED, proEnabled)
            .apply()
    }

    private fun persistPro() {
        getSharedPreferences(AppPrefs.NAME, MODE_PRIVATE).edit()
            .putBoolean(AppPrefs.PRO_ENABLED, proEnabled)
            .putInt(AppPrefs.PRO_ISO, proIso)
            .putLong(AppPrefs.PRO_EXPOSURE, proExposureNs)
            .putFloat(AppPrefs.PRO_FOCUS, proFocusDistance)
            .apply()
    }

    private fun persistLayout() {
        getSharedPreferences(AppPrefs.NAME, MODE_PRIVATE).edit()
            .putString(AppPrefs.CONTROL_LAYOUT, controlLayout.serialize())
            .apply()
    }

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }

    private val Int.dp: Int
        get() = (this * resources.displayMetrics.density).toInt()

    private companion object {
        val TIMER_OPTIONS = intArrayOf(0, 3, 5, 10)
    }
}
