package com.w2018.vnt.android.data

import android.content.Context
import com.w2018.vnt.android.core.Fmt
import com.w2018.vnt.android.model.PeerItem
import com.w2018.vnt.android.model.VntSnapshot
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class DayBucket(var date: String, var rx: Long, var tx: Long)

class NodeBucket(val ip: String) {
    var rx: Long = 0
    var tx: Long = 0
    var name: String = ""
    var direct: Boolean = true
    var rtt: Int? = null
    var lossRate: Double = 0.0
    var online: Boolean = false
}

data class SeriesData(val rx: FloatArray, val tx: FloatArray)

data class SessionStats(
    val rx: Long,
    val tx: Long,
    val durationSec: Long,
    val samples: Int,
    val avgRx: Long,
    val avgTx: Long,
    val peakRx: Long,
    val peakTx: Long
)

data class LinkStats(
    val directRx: Long,
    val directTx: Long,
    val relayRx: Long,
    val relayTx: Long,
    val tcpRx: Long,
    val tcpTx: Long,
    val udpRx: Long,
    val udpTx: Long
)

/**
 * 增量流量统计（UI 进程，单线程访问）：
 * - 增量 = 本次快照中 peer 的累计字节数 − 上次快照值（回落视为重置，直接取当前值）
 * - 分桶：本次会话 / 今日 / 累计 / 近 7 天 / 近 1 小时环形采样（3600×1s，2s 采样回填）
 *   / 按节点 / 按链路（直连·中继、TCP·UDP）
 * - 今日 / 累计 / 近 7 天 / 按节点 / 按链路 持久化到 filesDir/traffic_stats.json（节流写盘）
 */
class TrafficStore private constructor(context: Context) {
    private val file = File(context.applicationContext.filesDir, "traffic_stats.json")

    // ---- 持久化分桶 ----
    var totalRx = 0L; private set
    var totalTx = 0L; private set
    var todayDate = ""; private set
    var todayRx = 0L; private set
    var todayTx = 0L; private set
    val days = ArrayList<DayBucket>()
    val byNode = LinkedHashMap<String, NodeBucket>()

    var directRx = 0L; private set
    var directTx = 0L; private set
    var relayRx = 0L; private set
    var relayTx = 0L; private set
    var tcpRx = 0L; private set
    var tcpTx = 0L; private set
    var udpRx = 0L; private set
    var udpTx = 0L; private set

    // ---- 本次会话（内存） ----
    var sessionKey = 0L; private set
    var sessionRx = 0L; private set
    var sessionTx = 0L; private set
    var sessionSamples = 0; private set
    var sessionPeakRx = 0L; private set
    var sessionPeakTx = 0L; private set
    var rateRx = 0L; private set
    var rateTx = 0L; private set

    private var pendingRx = 0L
    private var pendingTx = 0L
    private var lastSampleAt = 0L
    private val peerTotals = HashMap<String, LongArray>()

    // ---- 近 1 小时环形采样（1s 分辨率） ----
    private val ringRx = IntArray(RING)
    private val ringTx = IntArray(RING)
    private var ringHead = 0
    private var ringCount = 0

    private var dirty = false
    private var lastPersistAt = 0L

    init {
        load()
    }

    // ==================== 采样入口 ====================

    /** 收到一次状态快照（UI 主线程调用），固定按 2s 采样结算，不受省电模式影响 */
    fun onSnapshot(snap: VntSnapshot, now: Long) {
        if (snap.status == VntSnapshot.STATUS_RUNNING) {
            if (sessionKey != snap.startedAt) beginSession(snap.startedAt)

            var dRx = 0L
            var dTx = 0L
            for (p in snap.peers) {
                if (!p.hasTraffic) continue
                val prev = peerTotals[p.ip]
                val deltaTx = if (prev == null || p.txBytes < prev[0]) p.txBytes else p.txBytes - prev[0]
                val deltaRx = if (prev == null || p.rxBytes < prev[1]) p.rxBytes else p.rxBytes - prev[1]
                peerTotals[p.ip] = longArrayOf(p.txBytes, p.rxBytes)
                if (deltaTx != 0L || deltaRx != 0L) {
                    addToBuckets(p, deltaRx, deltaTx, now)
                    dRx += deltaRx
                    dTx += deltaTx
                }
            }

            pendingRx += dRx
            pendingTx += dTx
            sessionRx += dRx
            sessionTx += dTx

            if (lastSampleAt == 0L) {
                lastSampleAt = now
            } else {
                val elapsed = now - lastSampleAt
                // 固定 2s 结算；阈值放宽到 1500ms，避免 2000ms 轮询与结算边界抖动导致漏采
                if (elapsed >= SAMPLE_INTERVAL_MS * 3 / 4) {
                    val sec = (elapsed / 1000.0).coerceAtLeast(0.5)
                    val rxRate = (pendingRx / sec).toLong()
                    val txRate = (pendingTx / sec).toLong()
                    rateRx = rxRate
                    rateTx = txRate
                    val steps = Math.round(elapsed / 1000.0).toInt().coerceIn(1, 60)
                    pushRing(rxRate, txRate, steps)
                    pendingRx = 0
                    pendingTx = 0
                    lastSampleAt = now
                    sessionSamples += 1
                    if (rxRate > sessionPeakRx) sessionPeakRx = rxRate
                    if (txRate > sessionPeakTx) sessionPeakTx = txRate
                    maybePersist(now)
                }
            }
        } else {
            rateRx = 0
            rateTx = 0
            if (snap.status == VntSnapshot.STATUS_IDLE || snap.status == VntSnapshot.STATUS_ERROR) {
                if (dirty) persist()
            }
        }
    }

    private fun beginSession(startedAt: Long) {
        sessionKey = startedAt
        sessionRx = 0
        sessionTx = 0
        sessionSamples = 0
        sessionPeakRx = 0
        sessionPeakTx = 0
        rateRx = 0
        rateTx = 0
        pendingRx = 0
        pendingTx = 0
        lastSampleAt = 0
        peerTotals.clear()
        ringHead = 0
        ringCount = 0
        ringRx.fill(0)
        ringTx.fill(0)
    }

    private fun addToBuckets(p: PeerItem, dRx: Long, dTx: Long, now: Long) {
        rollDay(now)
        todayRx += dRx
        todayTx += dTx
        totalRx += dRx
        totalTx += dTx
        val todayBucket = days.firstOrNull { it.date == todayDate }
            ?: DayBucket(todayDate, 0, 0).also { days.add(it) }
        todayBucket.rx += dRx
        todayBucket.tx += dTx

        val node = byNode.getOrPut(p.ip) { NodeBucket(p.ip) }
        node.rx += dRx
        node.tx += dTx
        node.name = p.name
        node.direct = p.direct
        node.rtt = p.rtt
        node.lossRate = p.lossRate
        node.online = p.online

        if (p.direct) {
            directRx += dRx; directTx += dTx
        } else {
            relayRx += dRx; relayTx += dTx
        }
        val proto = p.routeProtocol?.lowercase() ?: ""
        if (proto.startsWith("udp")) {
            udpRx += dRx; udpTx += dTx
        } else {
            tcpRx += dRx; tcpTx += dTx
        }
        dirty = true
    }

    private fun rollDay(now: Long) {
        val date = Fmt.dateKey(now)
        if (todayDate == date) return
        todayDate = date
        todayRx = 0
        todayTx = 0
        val minDate = Fmt.dateKey(now - 6L * 86_400_000L)
        days.removeAll { it.date < minDate }
        if (days.none { it.date == date }) days.add(DayBucket(date, 0, 0))
        days.sortBy { it.date }
        dirty = true
    }

    private fun pushRing(rxRate: Long, txRate: Long, steps: Int) {
        val rx = rxRate.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val tx = txRate.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        repeat(steps) {
            ringRx[ringHead] = rx
            ringTx[ringHead] = tx
            ringHead = (ringHead + 1) % RING
            if (ringCount < RING) ringCount++
        }
    }

    // ==================== 查询接口（供 UI） ====================

    /** 近 7 天（含今日，按日期升序） */
    fun week(now: Long): List<DayBucket> {
        val map = days.associateBy { it.date }
        val out = ArrayList<DayBucket>(7)
        for (i in 6 downTo 0) {
            val key = Fmt.dateKey(now - i * 86_400_000L)
            val b = map[key]
            out.add(if (b != null) DayBucket(key, b.rx, b.tx) else DayBucket(key, 0, 0))
        }
        return out
    }

    /**
     * 实时网速曲线数据（单位：字节/秒）。
     * 1m：60 个 1s 点；15m：15 个 1min 均值；1h：60 个 1min 均值。无数据处左补 0。
     * 采样间隔为 2s 时按实际耗时回填对应数量的 1s 槽位，保证 1h 环形窗口不变。
     */
    fun series(range: String): SeriesData {
        val size = when (range) {
            "15m" -> 900
            "1h" -> 3600
            else -> 60
        }
        val outCount = when (range) {
            "15m" -> 15
            "1h" -> 60
            else -> 60
        }
        val sliceRx = FloatArray(size)
        val sliceTx = FloatArray(size)
        val count = ringCount.coerceAtMost(size)
        if (count > 0) {
            val start = ((ringHead - count) % RING + RING) % RING
            val offset = size - count
            for (i in 0 until count) {
                val idx = (start + i) % RING
                sliceRx[offset + i] = ringRx[idx].toFloat()
                sliceTx[offset + i] = ringTx[idx].toFloat()
            }
        }
        if (outCount == size) return SeriesData(sliceRx, sliceTx)
        val per = size / outCount
        val outRx = FloatArray(outCount)
        val outTx = FloatArray(outCount)
        for (b in 0 until outCount) {
            var sx = 0f
            var st = 0f
            for (j in b * per until (b + 1) * per) {
                sx += sliceRx[j]
                st += sliceTx[j]
            }
            outRx[b] = sx / per
            outTx[b] = st / per
        }
        return SeriesData(outRx, outTx)
    }

    fun sessionStats(now: Long): SessionStats {
        val dur = if (sessionKey > 0) ((now - sessionKey) / 1000L).coerceAtLeast(0) else 0
        val den = if (dur > 0) dur else 1
        return SessionStats(
            rx = sessionRx,
            tx = sessionTx,
            durationSec = dur,
            samples = sessionSamples,
            avgRx = sessionRx / den,
            avgTx = sessionTx / den,
            peakRx = sessionPeakRx,
            peakTx = sessionPeakTx
        )
    }

    fun nodeList(): List<NodeBucket> = byNode.values.sortedByDescending { it.rx + it.tx }

    fun linkStats(): LinkStats = LinkStats(directRx, directTx, relayRx, relayTx, tcpRx, tcpTx, udpRx, udpTx)

    /** 清空 累计 / 今日 / 近 7 天 / 按节点 / 按链路；不影响本次连接与实时网速 */
    fun resetStats() {
        totalRx = 0
        totalTx = 0
        todayRx = 0
        todayTx = 0
        days.clear()
        byNode.clear()
        directRx = 0; directTx = 0
        relayRx = 0; relayTx = 0
        tcpRx = 0; tcpTx = 0
        udpRx = 0; udpTx = 0
        if (todayDate.isNotEmpty()) days.add(DayBucket(todayDate, 0, 0))
        persist()
    }

    // ==================== 持久化 ====================

    private fun maybePersist(now: Long) {
        if (dirty && now - lastPersistAt >= PERSIST_INTERVAL_MS) persist()
    }

    fun flush() {
        if (dirty) persist()
    }

    private fun persist() {
        try {
            val o = JSONObject()
            o.put("totalRx", totalRx)
            o.put("totalTx", totalTx)
            o.put("todayDate", todayDate)
            o.put("todayRx", todayRx)
            o.put("todayTx", todayTx)
            val dayArr = JSONArray()
            days.forEach { d ->
                dayArr.put(JSONObject().put("date", d.date).put("rx", d.rx).put("tx", d.tx))
            }
            o.put("days", dayArr)
            val nodeObj = JSONObject()
            byNode.values.forEach { b ->
                nodeObj.put(b.ip, JSONObject().apply {
                    put("rx", b.rx)
                    put("tx", b.tx)
                    put("name", b.name)
                    put("direct", b.direct)
                    put("rtt", b.rtt ?: JSONObject.NULL)
                    put("lossRate", b.lossRate)
                    put("online", b.online)
                })
            }
            o.put("byNode", nodeObj)
            o.put("links", JSONObject().apply {
                put("directRx", directRx); put("directTx", directTx)
                put("relayRx", relayRx); put("relayTx", relayTx)
                put("tcpRx", tcpRx); put("tcpTx", tcpTx)
                put("udpRx", udpRx); put("udpTx", udpTx)
            })
            file.writeText(o.toString())
            dirty = false
            lastPersistAt = System.currentTimeMillis()
        } catch (_: Exception) {
        }
    }

    private fun load() {
        try {
            if (!file.exists()) return
            val o = JSONObject(file.readText())
            totalRx = o.optLong("totalRx")
            totalTx = o.optLong("totalTx")
            todayDate = o.optString("todayDate", "")
            todayRx = o.optLong("todayRx")
            todayTx = o.optLong("todayTx")
            o.optJSONArray("days")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val d = arr.optJSONObject(i) ?: continue
                    days.add(DayBucket(d.optString("date"), d.optLong("rx"), d.optLong("tx")))
                }
            }
            o.optJSONObject("byNode")?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val ip = keys.next()
                    val n = obj.optJSONObject(ip) ?: continue
                    val b = NodeBucket(ip)
                    b.rx = n.optLong("rx")
                    b.tx = n.optLong("tx")
                    b.name = n.optString("name")
                    b.direct = n.optBoolean("direct", true)
                    b.rtt = if (n.isNull("rtt")) null else n.optInt("rtt")
                    b.lossRate = n.optDouble("lossRate", 0.0)
                    b.online = n.optBoolean("online", false)
                    byNode[ip] = b
                }
            }
            o.optJSONObject("links")?.let { l ->
                directRx = l.optLong("directRx"); directTx = l.optLong("directTx")
                relayRx = l.optLong("relayRx"); relayTx = l.optLong("relayTx")
                tcpRx = l.optLong("tcpRx"); tcpTx = l.optLong("tcpTx")
                udpRx = l.optLong("udpRx"); udpTx = l.optLong("udpTx")
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        const val RING = 3600
        private const val SAMPLE_INTERVAL_MS = 2000L
        private const val PERSIST_INTERVAL_MS = 30_000L

        @Volatile
        private var instance: TrafficStore? = null

        fun get(context: Context): TrafficStore {
            return instance ?: synchronized(this) {
                instance ?: TrafficStore(context).also { instance = it }
            }
        }
    }
}