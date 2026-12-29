package com.w2018.vnt.android.data

import android.content.Context
import com.w2018.vnt.android.model.LogItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** 持久化日志记录（带完整时间戳，跨天仍能区分日期） */
data class LogRecord(val ts: Long, val level: String, val message: String) {
    fun displayTime(now: Long): String {
        val today = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date(now))
        val day = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date(ts))
        val pattern = if (today == day) "HH:mm:ss" else "MM-dd HH:mm:ss"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(ts))
    }
}

/**
 * 日志持久化存储（UI 进程）：
 * - 每次状态快照里的实例日志与上一次做「后缀/前缀」重叠比对，只把新增条目追加落盘到 filesDir/vnt_logs.json
 * - 最多保留 MAX_RECORDS 条，超出丢弃最旧；写盘在单线程异步执行
 * - App 重启后仍可回看历史日志；日志页「清空」调用 clear() 同时清空内存与磁盘
 */
class LogStore private constructor(context: Context) {

    companion object {
        private const val MAX_RECORDS = 800
        private const val FILE_NAME = "vnt_logs.json"

        @Volatile
        private var instance: LogStore? = null

        fun get(context: Context): LogStore {
            return instance ?: synchronized(this) {
                instance ?: LogStore(context.applicationContext).also { instance = it }
            }
        }
    }

    private val file = File(context.filesDir, FILE_NAME)
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "vnt-log-store").apply { isDaemon = true } }
    private val records = ArrayList<LogRecord>()
    private var prevSession: List<LogItem> = emptyList()

    init {
        load()
    }

    /** 接收一次快照中的日志列表（主线程调用） */
    @Synchronized
    fun onSnapshot(logs: List<LogItem>) {
        if (logs == prevSession) return
        val prev = prevSession
        val cur = logs
        prevSession = cur
        if (cur.isEmpty()) return
        // 重叠部分 = 上次已记录过的条目；其余视为本次新增
        var overlap = 0
        val max = minOf(prev.size, cur.size)
        for (k in max downTo 1) {
            if (suffixEqualsPrefix(prev, cur, k)) {
                overlap = k
                break
            }
        }
        val fresh = cur.drop(overlap)
        if (fresh.isEmpty()) return
        var ts = System.currentTimeMillis() - fresh.size
        for (l in fresh) {
            ts += 1
            records.add(LogRecord(ts, l.level, l.message))
        }
        while (records.size > MAX_RECORDS) records.removeAt(0)
        persist()
    }

    private fun suffixEqualsPrefix(prev: List<LogItem>, cur: List<LogItem>, k: Int): Boolean {
        val p0 = prev.size - k
        for (i in 0 until k) {
            if (prev[p0 + i] != cur[i]) return false
        }
        return true
    }

    @Synchronized
    fun all(): List<LogRecord> = ArrayList(records)

    @Synchronized
    fun clear() {
        records.clear()
        prevSession = emptyList()
        persist()
    }

    private fun persist() {
        val arr = JSONArray()
        for (r in records) {
            arr.put(JSONObject().apply {
                put("ts", r.ts)
                put("level", r.level)
                put("message", r.message)
            })
        }
        val text = arr.toString()
        io.execute {
            try {
                file.writeText(text)
            } catch (_: Exception) {
            }
        }
    }

    private fun load() {
        try {
            if (!file.exists()) return
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                records.add(LogRecord(o.optLong("ts"), o.optString("level", "info"), o.optString("message", "")))
            }
            while (records.size > MAX_RECORDS) records.removeAt(0)
        } catch (_: Exception) {
        }
    }
}