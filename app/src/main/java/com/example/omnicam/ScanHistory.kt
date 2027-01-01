package com.example.omnicam

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class ScanHistoryEntry(val value: String, val time: Long)

/** 扫码历史保存在 SharedPreferences 的 JSON 里，最多保留最近 50 条。 */
object ScanHistory {

    private const val PREFS = "omnicam_scan_history"
    private const val KEY_ENTRIES = "entries"
    private const val MAX_ENTRIES = 50

    fun load(context: Context): List<ScanHistoryEntry> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ENTRIES, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            val result = ArrayList<ScanHistoryEntry>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val value = obj.optString("value", "")
                if (value.isBlank()) continue
                result.add(ScanHistoryEntry(value, obj.optLong("time", 0L)))
            }
            result
        } catch (t: Throwable) {
            emptyList()
        }
    }

    fun add(context: Context, value: String) {
        if (value.isBlank()) return
        val entries = load(context).toMutableList()
        val now = System.currentTimeMillis()
        if (entries.isNotEmpty() && entries[0].value == value) {
            // 连续扫到同一个码时只更新时间，避免历史里堆满重复项
            entries[0] = ScanHistoryEntry(value, now)
        } else {
            entries.add(0, ScanHistoryEntry(value, now))
        }
        while (entries.size > MAX_ENTRIES) {
            entries.removeAt(entries.size - 1)
        }
        val array = JSONArray()
        for (entry in entries) {
            array.put(
                JSONObject()
                    .put("value", entry.value)
                    .put("time", entry.time)
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ENTRIES, array.toString())
            .apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_ENTRIES)
            .apply()
    }
}
