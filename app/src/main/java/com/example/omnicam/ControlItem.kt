package com.example.omnicam

/**
 * 底部控制条上的一个项目。
 *
 * - `kind` 唯一标识，用来持久化布局顺序。
 * - [icon] 图标资源；[labelRes] 名称。
 * - [isAction] 为 true 表示点一下就执行动作（翻转、相册识码、历史、分享、设置、更多），
 *   不参与参数条的上下滑调值；为 false 表示是一个“可调值”的项目，点一下会切换到参数条选中并可在其上上下滑调值。
 */
enum class ControlKind(
    val icon: Int,
    val labelRes: Int,
    val isAction: Boolean
) {
    FLASH(R.drawable.ic_flash, R.string.flash_off, false),
    FLIP(R.drawable.ic_flip, R.string.switch_camera, true),
    GRID(R.drawable.ic_grid, R.string.grid_off, false),
    FILTER(R.drawable.ic_filter, R.string.choose_filter, false),
    EXPOSURE(R.drawable.ic_exposure, R.string.exposure_compensation, false),
    WATERMARK(R.drawable.ic_watermark, R.string.watermark_title, false),
    TIMER(R.drawable.ic_timer, R.string.timer_off, false),
    GALLERY_SCAN(R.drawable.ic_gallery, R.string.gallery_scan, true),
    HISTORY(R.drawable.ic_history, R.string.scan_history, true),
    SHARE(R.drawable.ic_share, R.string.share, true),
    EDIT(R.drawable.ic_edit, R.string.edit_photo, true),
    SETTINGS(R.drawable.ic_settings, R.string.settings_title, true);

    companion object {
        /** 默认放在常用栏（底部横向滚动）的项目。滤镜放最前面，一打开就能看到。 */
        val DEFAULT_PRIMARY: List<ControlKind> = listOf(
            FILTER, FLASH, FLIP, GRID, WATERMARK, EXPOSURE
        )

        /** 默认收进“更多”面板的项目。 */
        val DEFAULT_MORE: List<ControlKind> = listOf(
            TIMER, GALLERY_SCAN, HISTORY, SHARE, EDIT, SETTINGS
        )

        fun fromName(name: String?): ControlKind? = entries.firstOrNull { it.name == name }
    }
}

/**
 * 一组布局：常用栏顺序 + 更多面板顺序。两个列表不重叠，并集是全部项目。
 * 未知/缺失的项目会自动补回默认组，保证升级后不会丢功能。
 */
data class ControlLayout(
    val primary: List<ControlKind>,
    val more: List<ControlKind>
) {
    companion object {
        val DEFAULT = ControlLayout(ControlKind.DEFAULT_PRIMARY, ControlKind.DEFAULT_MORE)

        /**
         * 从持久化的字符串恢复，格式 "A,B,C|D,E,F"，竖线前是常用，后是更多。
         * 任何异常都回退到默认布局，不会崩。
         */
        fun deserialize(raw: String?): ControlLayout {
            if (raw.isNullOrBlank()) return DEFAULT
            return try {
                // 旧版把设置入口叫 EDIT_LAYOUT；迁移到新的 SETTINGS，保留用户原有分组和顺序。
                val normalized = raw.trim().replace(Regex("\\bEDIT_LAYOUT\\b"), "SETTINGS")
                val parts = normalized.split('|')
                val primary = parts.getOrNull(0).orEmpty().split(',').mapNotNull { ControlKind.fromName(it.trim()) }
                val more = parts.getOrNull(1).orEmpty().split(',').mapNotNull { ControlKind.fromName(it.trim()) }
                val layout = sanitize(primary, more)
                // 旧版默认顺序（滤镜不在第一位）且用户没有自定义过 → 自动迁移到新默认
                val legacyDefault = "FLASH,FLIP,GRID,FILTER,WATERMARK|TIMER,GALLERY_SCAN,HISTORY,SHARE,EDIT_LAYOUT"
                if (raw.trim() == legacyDefault) DEFAULT else layout
            } catch (t: Throwable) {
                DEFAULT
            }
        }

        /** 去重 + 补齐缺失项（缺失的按默认归属补回）。 */
        fun sanitize(primary: List<ControlKind>, more: List<ControlKind>): ControlLayout {
            val seen = HashSet<ControlKind>()
            val p = primary.filter { seen.add(it) }
            val m = more.filter { seen.add(it) }
            val defaultPrimary = ControlKind.DEFAULT_PRIMARY.toSet()
            val missing = ControlKind.entries.filter { it !in seen }
            val p2 = p + missing.filter { it in defaultPrimary }
            val m2 = m + missing.filter { it !in defaultPrimary }
            return ControlLayout(p2, m2)
        }
    }

    fun serialize(): String =
        primary.joinToString(",") { it.name } + "|" + more.joinToString(",") { it.name }
}
