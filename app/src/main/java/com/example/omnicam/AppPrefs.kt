package com.example.omnicam

/** SharedPreferences 名称与设置键，主界面和设置界面共用。 */
object AppPrefs {
    const val NAME = "omnicam_prefs"
    const val LAST_PHOTO = "last_photo_uri"
    const val FILTER = "filter_name"
    const val FILTER_STRENGTH = "filter_strength"
    const val WATERMARK_ENABLED = "watermark_enabled"
    const val WATERMARK_TEXT = "watermark_text"
    const val WATERMARK_POSITION = "watermark_position"
    const val WATERMARK_SIZE = "watermark_size"
    const val WATERMARK_ALPHA = "watermark_alpha"
    const val GRID = "grid_enabled"
    const val GRID_STYLE = "grid_style"
    const val TIMER = "timer_seconds"
    const val CONTROL_LAYOUT = "control_layout"
    const val LAST_FILTER = "last_non_none_filter"
    const val HIDDEN_FILTERS = "hidden_filters"
    const val ASPECT_RATIO = "aspect_ratio"
    const val PRO_ENABLED = "pro_enabled"
    const val PRO_ISO = "pro_iso"
    const val PRO_EXPOSURE = "pro_exposure_ns"
    const val PRO_FOCUS = "pro_focus_distance"
}
