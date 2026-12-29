package com.w2018.vnt.android.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 展示格式化工具（与 UI 原型口径一致） */
object Fmt {
    fun bytes(v: Long): String {
        if (v < 0) return "—"
        if (v < 1024) return "$v B"
        val kb = v / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    fun speed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0) return "0 B/s"
        return bytes(bytesPerSec) + "/s"
    }

    fun dur(totalSec: Long): String {
        val s = totalSec.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%02d:%02d", m, sec)
    }

    fun dateKey(ms: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))

    fun shortDate(dateKey: String): String = if (dateKey.length >= 10) dateKey.substring(5) else dateKey

    /** 周一=1 ... 周日=7 */
    fun weekdayIndex(dateKey: String): Int {
        return try {
            val cal = java.util.Calendar.getInstance()
            cal.time = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(dateKey) ?: Date()
            // Calendar.DAY_OF_WEEK: 1=Sunday..7=Saturday → 转为 1=周一..7=周日
            val dow = cal.get(java.util.Calendar.DAY_OF_WEEK)
            if (dow == java.util.Calendar.SUNDAY) 7 else dow - 1
        } catch (e: Exception) {
            1
        }
    }

    private val WEEKDAYS = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    fun weekday(dateKey: String): String = WEEKDAYS[(weekdayIndex(dateKey) - 1).coerceIn(0, 6)]

    fun percent(n: Long, total: Long): Int = if (total <= 0) 0 else ((n * 100.0) / total).toInt().coerceIn(0, 100)

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}