package com.w2018.vnt.android.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.w2018.vnt.android.model.PeerItem
import com.w2018.vnt.android.model.VntSnapshot
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * App 侧节点延迟测速：
 * - 对在线且非本机的节点虚拟 IPv4 发 ICMP Echo（走当前 VNT 直连/中继路径）
 * - 仅在前台收到快照或用户主动刷新时触发，不常驻定时器、不依赖核心路由 RTT
 * - 结果供节点列表、节点详情、路由表、流量统计节点明细展示
 */
class PeerPingStore private constructor(context: Context) {

    interface Listener {
        fun onPingChanged()
    }

    data class Entry(val rttMs: Int? = null, val timeout: Boolean = false)

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val executor: ExecutorService = Executors.newFixedThreadPool(6) { r ->
        Thread(r, "vnt-peer-ping").apply { isDaemon = true }
    }

    /** 以下状态只在主线程读写 */
    private val results = HashMap<String, Entry>()
    private val pendingGen = HashMap<String, Int>()
    private var generation = 0
    private var activeProbes = 0
    private var lastAutoBatchAt = 0L
    private var lastManualBatchAt = 0L

    fun addListener(listener: Listener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    /** 服务端快照更新：运行中按节奏测速；停止/离线立即清理对应结果 */
    fun onSnapshot(snap: VntSnapshot) {
        onMain {
            if (snap.status != VntSnapshot.STATUS_RUNNING) {
                clearAll()
                return@onMain
            }
            val ips = onlineIps(snap)
            val keep = ips.toSet()
            val changed = results.keys.retainAll(keep) or pendingGen.keys.retainAll(keep)
            if (changed) notifyListeners()
            maybeAutoBatch(ips)
        }
    }

    /** 用户主动刷新：立即对所有在线节点重测一轮 */
    fun refreshNow(snap: VntSnapshot) {
        onMain {
            if (snap.status != VntSnapshot.STATUS_RUNNING) return@onMain
            val ips = onlineIps(snap)
            if (ips.isEmpty()) return@onMain
            val now = SystemClock.elapsedRealtime()
            // 页面 onStart/resume 与 selectTab 可能在同一帧重复请求，做极短去抖避免重复发包
            if (lastManualBatchAt != 0L && now - lastManualBatchAt < 200L) return@onMain
            lastAutoBatchAt = now
            lastManualBatchAt = now
            launch(ips)
        }
    }

    fun latencyText(peer: PeerItem): String {
        if (!peer.online || peer.isSelf) return "—"
        return latencyTextForIp(peer.ip, peer.rtt)
    }

    fun latencyTextForIp(ip: String, coreRtt: Int?): String {
        val e = results[ip]
        val core = validCoreRtt(coreRtt)
        if (e?.rttMs != null) return "${e.rttMs} ms"
        if (e?.timeout == true) {
            return if (core != null) "$core ms" else "超时"
        }
        if (core != null) return "$core ms"
        return if (pendingGen.containsKey(ip)) "测速中…" else "—"
    }

    fun signature(ip: String): String {
        val e = results[ip]
        val pending = e == null && pendingGen.containsKey(ip)
        return "${e?.rttMs ?: -1}:${e?.timeout ?: false}:$pending"
    }

    private fun maybeAutoBatch(ips: List<String>) {
        if (ips.isEmpty() || activeProbes > 0) return
        val now = SystemClock.elapsedRealtime()
        if (lastAutoBatchAt != 0L && now - lastAutoBatchAt < AUTO_INTERVAL_MS) return
        lastAutoBatchAt = now
        launch(ips)
    }

    private fun launch(ips: List<String>) {
        if (ips.isEmpty()) return
        val gen = ++generation
        var started = 0
        var newPending = false
        for (ip in ips) {
            if (!results.containsKey(ip)) newPending = true
            pendingGen[ip] = gen
            activeProbes++
            started++
            executor.execute {
                val res = try {
                    IcmpPinger.ping(ip, TIMEOUT_MS)
                } catch (_: Throwable) {
                    IcmpPinger.Result(null, false)
                }
                main.post { onProbeDone(ip, gen, res) }
            }
        }
        if (started > 0 && newPending) notifyListeners()
    }

    private fun onProbeDone(ip: String, gen: Int, res: IcmpPinger.Result) {
        activeProbes = (activeProbes - 1).coerceAtLeast(0)
        if (pendingGen[ip] != gen) return
        pendingGen.remove(ip)
        if (res.rttMs != null) {
            results[ip] = Entry(rttMs = res.rttMs, timeout = false)
        } else {
            results[ip] = Entry(rttMs = null, timeout = true)
        }
        notifyListeners()
    }

    private fun clearAll() {
        if (results.isEmpty() && pendingGen.isEmpty()) return
        results.clear()
        pendingGen.clear()
        generation++
        lastAutoBatchAt = 0L
        lastManualBatchAt = 0L
        notifyListeners()
    }

    private fun onlineIps(snap: VntSnapshot): List<String> {
        return snap.remoteOnlinePeers.map { it.ip }.filter { isIpv4(it) }.distinct()
    }

    private fun isIpv4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        for (p in parts) {
            val n = p.toIntOrNull() ?: return false
            if (n !in 0..255) return false
        }
        return true
    }

    private fun validCoreRtt(rtt: Int?): Int? {
        if (rtt == null || rtt <= 0 || rtt >= 9999) return null
        return rtt
    }

    private fun notifyListeners() {
        for (l in listeners) {
            try {
                l.onPingChanged()
            } catch (_: Throwable) {
            }
        }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    companion object {
        private const val TIMEOUT_MS = 1000
        private const val AUTO_INTERVAL_MS = 1500L

        @Volatile
        private var instance: PeerPingStore? = null
        private val appContextLock = Any()

        fun get(context: Context): PeerPingStore {
            return instance ?: synchronized(appContextLock) {
                instance ?: PeerPingStore(context.applicationContext).also { instance = it }
            }
        }
    }
}
