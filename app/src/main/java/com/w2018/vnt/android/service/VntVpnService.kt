package com.w2018.vnt.android.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.RemoteCallbackList
import android.util.Log
import androidx.core.app.NotificationCompat
import com.vnt.ChangeApplyResult
import com.vnt.RuntimeChange
import com.vnt.VirtualIpv6
import com.vnt.VntApi
import com.vnt.VntException
import com.vnt.VntManager
import com.vnt.VntNetwork
import com.w2018.vnt.android.MainActivity
import com.w2018.vnt.android.R
import com.w2018.vnt.android.core.Fmt
import com.w2018.vnt.android.model.LogItem
import com.w2018.vnt.android.model.PeerItem
import com.w2018.vnt.android.model.RouteDetailItem
import com.w2018.vnt.android.model.RouteItem
import com.w2018.vnt.android.model.ServerItem
import com.w2018.vnt.android.model.VntProfile
import com.w2018.vnt.android.model.VntSnapshot
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * VNT VPN 服务（固定运行在 :vpn 进程，双进程架构）
 *
 * 流程与上游 AndroidVpnExample 一致：
 * init → createNetwork（阻塞）→ getNetwork → VpnService.Builder.establish → startTun(fd)
 * → nextEvent 阻塞循环 / applyRuntimeChange（按 isVpnRebuild / isInstanceRebuild 重建接口）
 * → stop。
 * 状态快照通过 AIDL 回调推送给 UI 进程；UI 进程退出不影响组网。
 */
class VntVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.w2018.vnt.android.action.START"
        const val ACTION_STOP = "com.w2018.vnt.android.action.STOP"
        const val ACTION_RECONNECT = "com.w2018.vnt.android.action.RECONNECT"
        const val EXTRA_PROFILE = "profile_json"
        const val EXTRA_KEEP_ALIVE = "keep_alive"
        const val EXTRA_POWER_SAVING = "power_saving"
        private const val CHANNEL_ID = "vnt_service"
        private const val NOTIF_ID = 1001
        private const val DEFAULT_MTU = 1380
        private const val TAG = "VntVpnService"
    }

    private val callbacks = RemoteCallbackList<IVntCallback>()

    /** 控制流锁：启动 / 停止 / 重启串行执行，避免重启线程与 worker 清理线程交叉覆盖状态 */
    private val controlLock = Any()

    /** 唤醒锁状态锁：与 controlLock 独立，worker 清理路径可自由获取而不会被控制流阻塞 */
    private val wakeLockSync = Any()

    /** 轮询线程唤醒锁：UI 切入页面时可立即打断等待并发布最新快照 */
    private val pollSync = Object()
    @Volatile private var snapshotRefreshPending = false

    @Volatile private var status: String = VntSnapshot.STATUS_IDLE
    @Volatile private var errorMsg: String? = null
    @Volatile private var profileName: String = ""
    @Volatile private var startedAt: Long = 0L
    @Volatile private var api: VntApi? = null
    @Volatile private var network: VntNetwork? = null
    @Volatile private var establishedCidr: String = ""
    @Volatile private var currentMtu: Int = DEFAULT_MTU
    @Volatile private var pollIntervalMs: Long = 1000L
    @Volatile private var running: Boolean = false
    @Volatile private var worker: Thread? = null
    @Volatile private var pollThread: Thread? = null
    @Volatile private var lastSnapshotJson: String = VntSnapshot().toJson().toString()
    @Volatile private var pendingStartJson: String? = null
    @Volatile private var keepAlive: Boolean = true
    @Volatile private var powerSaving: Boolean = false
    @Volatile private var interactive: Boolean = true
    @Volatile private var charging: Boolean = false
    @Volatile private var currentProfileJson: String? = null
    @Volatile private var watchdogThread: Thread? = null
    @Volatile private var wdDownSince: Long = 0L
    @Volatile private var wdAttempts: Int = 0
    private var receiverRegistered = false

    // 通知栏实时网速（基于 peer 累计字节差）
    private var lastRateAt: Long = 0L
    private var lastBytesTx: Long = 0L
    private var lastBytesRx: Long = 0L
    @Volatile private var rateTx: Long = 0L
    @Volatile private var rateRx: Long = 0L

    /** 服务自身写入的日志（看门狗事件），与核心实例日志合并后推给日志页 */
    private val serviceLogs = java.util.ArrayDeque<LogItem>()

    /** 连接保活唤醒锁：CPU 不休眠，保持与服务端的连接（5s 心跳 + 掉线自动重连） */
    private val keepAliveLock: PowerManager.WakeLock by lazy {
        (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vnt:server-keepalive")
            .apply { setReferenceCounted(false) }
    }

    /** 亮屏/熄屏、充电/断电：省电模式下按此释放/恢复唤醒锁 */
    private val systemStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshSystemState()
            applyKeepAliveLock()
        }
    }

    private val binder = object : IVntService.Stub() {
        override fun start(profileJson: String?) {
            if (profileJson != null) requestStart(profileJson)
        }

        override fun restart(profileJson: String?) {
            if (profileJson != null) requestRestart(profileJson)
        }

        override fun stop() {
            requestStop()
        }

        override fun getSnapshot(): String = lastSnapshotJson

        override fun refreshSnapshot() {
            snapshotRefreshPending = true
            val t = pollThread
            if (t != null) {
                synchronized(pollSync) { pollSync.notifyAll() }
            } else if (!running) {
                snapshotRefreshPending = false
                try {
                    publish()
                } catch (_: Exception) {
                }
            }
        }

        override fun setPollInterval(intervalMs: Int) {
            pollIntervalMs = intervalMs.toLong().coerceIn(500L, 10_000L)
        }

        override fun setKeepAlive(enabled: Boolean) {
            keepAlive = enabled
            applyKeepAliveLock()
        }

        override fun setPowerSaving(enabled: Boolean) {
            powerSaving = enabled
            applyKeepAliveLock()
        }

        override fun getPeerNatInfo(ip: String?): String {
            val a = api ?: return "null"
            if (ip.isNullOrBlank()) return "null"
            return try {
                val n = a.getPeerNatInfo(ip) ?: return "null"
                JSONObject()
                    .put("natType", n.natType)
                    .put("publicIps", JSONArray(n.publicIps))
                    .put("ipv6", n.ipv6 ?: JSONObject.NULL)
                    .toString()
            } catch (e: Exception) {
                "null"
            }
        }

        override fun registerCallback(callback: IVntCallback?) {
            if (callback != null) callbacks.register(callback)
        }

        override fun unregisterCallback(callback: IVntCallback?) {
            if (callback != null) callbacks.unregister(callback)
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        // 系统以 android.net.VpnService action 绑定时需要拿到 VpnService 自身的 Binder
        if (intent?.action == SERVICE_INTERFACE) return super.onBind(intent)
        return binder
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        refreshSystemState()
        registerSystemStateReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (intent.hasExtra(EXTRA_KEEP_ALIVE)) {
                    keepAlive = intent.getBooleanExtra(EXTRA_KEEP_ALIVE, true)
                }
                if (intent.hasExtra(EXTRA_POWER_SAVING)) {
                    powerSaving = intent.getBooleanExtra(EXTRA_POWER_SAVING, false)
                }
                val json = intent.getStringExtra(EXTRA_PROFILE)
                if (json != null) {
                    synchronized(serviceLogs) { serviceLogs.clear() }
                    wdDownSince = 0L
                    wdAttempts = 0
                    requestStart(json)
                } else stopSelf()
            }
            ACTION_STOP -> requestStop()
            ACTION_RECONNECT -> {
                if (running) {
                    Thread({
                        appendServiceLog("info", "手动重连：重建网络实例")
                        watchdogRebuild()
                    }, "vnt-reconnect").start()
                }
            }
            else -> {
                // 仅被 bind 拉起（UI 进程绑定获取快照）
            }
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        requestStop()
        super.onRevoke()
    }

    override fun onDestroy() {
        running = false
        stopWatchdog()
        unregisterSystemStateReceiver()
        applyKeepAliveLock()
        try {
            network?.stop()
        } catch (_: Exception) {
        }
        stopPollThread()
        VntManager.destroy()
        callbacks.kill()
        super.onDestroy()
    }

    // ==================== 启动 / 停止 / 重启（统一串行控制入口） ====================

    private fun requestStart(profileJson: String) {
        synchronized(controlLock) {
            if (running || status == VntSnapshot.STATUS_RUNNING || status == VntSnapshot.STATUS_STARTING || status == VntSnapshot.STATUS_STOPPING) {
                // 运行中再次收到启动意图：仅当配置不同才按新配置重启
                if (currentProfileJson != profileJson) requestRestartLocked(profileJson)
            } else {
                startVpn(profileJson)
            }
        }
    }

    private fun requestRestart(profileJson: String) {
        synchronized(controlLock) {
            requestRestartLocked(profileJson)
        }
    }

    /** 调用方必须已持有 controlLock：先完整停止旧实例（等待 worker 退出清理），再以新配置启动 */
    private fun requestRestartLocked(profileJson: String) {
        if (running || status == VntSnapshot.STATUS_RUNNING || status == VntSnapshot.STATUS_STARTING || status == VntSnapshot.STATUS_STOPPING) {
            pendingStartJson = profileJson
            stopVpn()
            val j = pendingStartJson
            if (j != null) {
                pendingStartJson = null
                startVpn(j)
            }
        } else {
            startVpn(profileJson)
        }
    }

    private fun requestStop() {
        synchronized(controlLock) {
            stopVpn()
        }
    }

    private fun startVpn(profileJson: String) {
        if (running) return
        val profile = try {
            VntProfile.fromJson(JSONObject(profileJson))
        } catch (e: Exception) {
            status = VntSnapshot.STATUS_ERROR
            errorMsg = "配置解析失败：${e.message}"
            publish()
            stopSelf()
            return
        }
        profileName = profile.displayName()
        currentProfileJson = profileJson
        if (powerSaving) pollIntervalMs = 5000L
        errorMsg = null
        status = VntSnapshot.STATUS_STARTING
        startedAt = 0L
        api = null
        establishedCidr = ""
        lastRateAt = 0L
        lastBytesTx = 0L
        lastBytesRx = 0L
        rateTx = 0L
        rateRx = 0L
        currentMtu = (profile.mtu ?: DEFAULT_MTU).coerceIn(576, 65535)
        running = true
        applyKeepAliveLock()
        startForegroundCompat(buildNotification("正在启动组网…"))
        publish()
        startPollThread()
        startWatchdog()
        worker = Thread({ runNetworkLoop(profile) }, "vnt-network").also { it.start() }
    }

    private fun stopVpn() {
        if (status == VntSnapshot.STATUS_STARTING) {
            // 取消阻塞中的 createNetwork（VntManager.destroy 可唤醒并停止启动）
            VntManager.destroy()
        }
        if (status == VntSnapshot.STATUS_RUNNING || status == VntSnapshot.STATUS_STARTING) {
            status = VntSnapshot.STATUS_STOPPING
            publish()
        }
        running = false
        stopWatchdog()
        applyKeepAliveLock()
        try {
            network?.stop()
        } catch (_: Exception) {
        }
        val w = worker
        if (w != null && w !== Thread.currentThread()) {
            try {
                w.join(1500)
            } catch (_: InterruptedException) {
            }
        }
        // 有待重启配置时由控制流继续启动新实例，此时不能 stopSelf
        if (status == VntSnapshot.STATUS_IDLE && pendingStartJson == null) stopSelf()
    }

    /** 组网主流程（worker 线程） */
    private fun runNetworkLoop(profile: VntProfile) {
        var net: VntNetwork? = null
        var failure: String? = null
        try {
            if (!VntManager.init()) throw VntException("VNT 核心初始化失败")
            val config = profile.toVntConfig()
            net = VntManager.createNetwork(config) ?: throw VntException("创建网络失败（已取消或参数错误）")
            network = net

            val registered = net.getNetwork()
            establishedCidr = registered.toCidr()
            val tunFd = establishVpnInterface(establishedCidr, currentMtu, registered.routes)
            net.startTun(tunFd)
            api = net.getApi()

            if (!running) {
                // 启动过程中被停止
                return
            }
            startedAt = System.currentTimeMillis()
            status = VntSnapshot.STATUS_RUNNING
            publish()
            refreshStatusNotification()

            // 运行期变更循环
            while (running) {
                val event = net.nextEvent()
                if (event.isInstanceStopped) break
                val change = event.change ?: continue
                try {
                    applyRuntimeSnapshot(net, change)
                } catch (_: Exception) {
                    // 坏快照/应用失败不视为订阅断开，等待下一份快照
                }
            }
        } catch (e: Exception) {
            if (running) failure = e.message ?: e.javaClass.simpleName
        } finally {
            try {
                net?.stop()
            } catch (_: Exception) {
            }
            api = null
            network = null
            val wasStopping = status == VntSnapshot.STATUS_STOPPING
            running = false
            applyKeepAliveLock()
            status = if (failure != null && !wasStopping) VntSnapshot.STATUS_ERROR else VntSnapshot.STATUS_IDLE
            errorMsg = failure
            if (status != VntSnapshot.STATUS_ERROR) startedAt = 0L
            publish()
            stopPollThread()
            // 重启流程由控制流在 stopVpn 返回后统一拉起新实例；此处只做普通停止的收尾
            if (pendingStartJson == null) {
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    private fun applyRuntimeSnapshot(net: VntNetwork, change: RuntimeChange) {
        val result: ChangeApplyResult
        var cidr = establishedCidr
        if (change.isVpnRebuild || change.isInstanceRebuild) {
            if (change.ip != null) cidr = change.ip!!
            val mtu = change.mtu ?: DEFAULT_MTU
            val fd = establishVpnInterface(cidr, mtu, change.routes)
            if (change.isInstanceRebuild) api = null
            result = net.applyRuntimeChange(fd)
        } else {
            result = net.applyRuntimeChange()
        }
        if (!result.isApplied) return
        establishedCidr = cidr
        api = net.getApi()
        publish()
    }

    /** 按参数建立 VPN 接口并返回 detached fd（与 AndroidVpnExample 一致，不添加 0.0.0.0/0） */
    private fun establishVpnInterface(cidr: String, mtu: Int, routes: List<String>): Int {
        val parts = cidr.split("/", limit = 2)
        val ip = parts[0]
        val prefixLen = if (parts.size == 2) parts[1].toInt() else 24

        val builder = Builder()
        builder.setMtu(mtu)
        builder.addAddress(ip, prefixLen)
        builder.addAddress(VirtualIpv6.address(ip), VirtualIpv6.PREFIX_LEN)
        builder.addRoute("fd76:6e74::", VirtualIpv6.PREFIX_LEN)
        builder.addRoute("ff00::", 8)
        builder.addRoute(networkAddress(ip, prefixLen), prefixLen)
        for (route in routes) {
            val cidrPart = route.split(",", limit = 2)[0]
            val rp = cidrPart.split("/", limit = 2)
            if (rp.size == 2) {
                try {
                    builder.addRoute(rp[0], rp[1].toInt())
                } catch (_: RuntimeException) {
                }
            }
        }
        builder.setSession("VNT VPN")
        val vpn: ParcelFileDescriptor = builder.establish() ?: throw VntException("建立 VPN 接口失败")
        return vpn.detachFd()
    }

    private fun networkAddress(ip: String, prefixLen: Int): String {
        val octets = ip.split(".")
        require(octets.size == 4) { "Invalid IPv4 address: $ip" }
        var value = 0L
        for (octet in octets) {
            val part = octet.toInt()
            require(part in 0..255) { "Invalid IPv4 address: $ip" }
            value = (value shl 8) or part.toLong()
        }
        val mask = if (prefixLen <= 0) 0L else (0xFFFFFFFFL shl (32 - prefixLen)) and 0xFFFFFFFFL
        value = value and mask
        return "${(value shr 24) and 0xFF}.${(value shr 16) and 0xFF}.${(value shr 8) and 0xFF}.${value and 0xFF}"
    }

    // ==================== 快照 ====================

    private fun publish() {
        val json = buildSnapshot().toJson().toString()
        lastSnapshotJson = json
        val n = callbacks.beginBroadcast()
        try {
            for (i in 0 until n) {
                try {
                    callbacks.getBroadcastItem(i).onSnapshot(json)
                } catch (_: Exception) {
                }
            }
        } finally {
            callbacks.finishBroadcast()
        }
    }

    private fun buildSnapshot(): VntSnapshot {
        var snap = VntSnapshot(
            status = status,
            error = errorMsg,
            profileName = profileName,
            startedAt = startedAt,
            mtu = currentMtu
        )
        val a = api ?: return snap
        if (status != VntSnapshot.STATUS_RUNNING) return snap
        try {
            a.getNetwork()?.let { n ->
                snap = snap.copy(
                    ip = n.ip,
                    prefixLen = n.prefixLen,
                    gateway = n.gateway ?: "",
                    virtualIpv6 = n.virtualIpv6
                )
            }
        } catch (_: Exception) {
        }
        try {
            a.getNatInfo()?.let { n ->
                snap = snap.copy(natType = n.natType, publicIps = n.publicIps, natIpv6 = n.ipv6)
            }
        } catch (_: Exception) {
        }
        try {
            snap = snap.copy(listenAddresses = a.tunnelListenAddresses)
        } catch (_: Exception) {
        }
        try {
            snap = snap.copy(servers = a.serverList.map { s ->
                ServerItem(
                    serverId = s.serverId,
                    serverAddr = s.serverAddr,
                    connected = s.isConnected,
                    rtt = s.rtt,
                    dataVersion = s.dataVersion,
                    serverVersion = s.serverVersion
                )
            })
        } catch (_: Exception) {
        }
        try {
            snap = snap.copy(peers = a.clientList.map { c ->
                PeerItem(
                    ip = c.ip,
                    name = c.name,
                    version = c.version,
                    clientType = c.clientType,
                    online = c.isOnline,
                    direct = c.isDirect,
                    routeProtocol = c.routeProtocol,
                    routeMetric = c.routeMetric,
                    rtt = c.rtt,
                    keyEqual = c.keyEqual,
                    lossSent = c.packetLoss?.sent ?: 0L,
                    lossReceived = c.packetLoss?.received ?: 0L,
                    lossRate = c.packetLoss?.lossRate ?: 0.0,
                    txBytes = c.txBytes,
                    rxBytes = c.rxBytes,
                    hasTraffic = c.hasTraffic(),
                    advertisedSubnets = c.advertisedSubnets
                )
            })
        } catch (_: Exception) {
        }
        try {
            snap = snap.copy(routes = a.routeTable.map { r ->
                RouteItem(
                    ip = r.ip,
                    routes = r.routes.map { d ->
                        RouteDetailItem(
                            routeKey = d.routeKey,
                            protocol = d.protocol,
                            metric = d.metric,
                            rtt = d.rtt
                        )
                    }
                )
            })
        } catch (_: Exception) {
        }
        try {
            val logs = ArrayList<LogItem>()
            network?.logs?.let { list -> list.forEach { logs.add(LogItem(it.level, it.time, it.message)) } }
            synchronized(serviceLogs) { logs.addAll(serviceLogs) }
            snap = snap.copy(logs = logs)
        } catch (_: Exception) {
        }
        return snap
    }

    // ==================== 连接保活（唤醒锁 + 看门狗） ====================

    /**
     * 唤醒锁策略：
     * - 组网运行且开启「连接保活」才可能持锁
     * - 普通模式：持续持有 PARTIAL_WAKE_LOCK，CPU 不休眠，维持与服务端的心跳
     * - 省电模式：仅亮屏或充电时持锁，熄屏休眠时释放，亮屏后自动恢复（核心/看门狗负责重连）
     */
    @SuppressLint("WakelockTimeout")
    private fun applyKeepAliveLock() {
        synchronized(wakeLockSync) {
            try {
                val want = running && keepAlive && (!powerSaving || interactive || charging)
                if (want && !keepAliveLock.isHeld) {
                    keepAliveLock.acquire()
                    Log.i(TAG, "keep-alive wake lock acquired (powerSaving=$powerSaving interactive=$interactive charging=$charging)")
                } else if (!want && keepAliveLock.isHeld) {
                    keepAliveLock.release()
                    Log.i(TAG, "keep-alive wake lock released (powerSaving=$powerSaving interactive=$interactive charging=$charging)")
                }
            } catch (e: Exception) {
                Log.w(TAG, "keep-alive wake lock failed", e)
            }
        }
    }

    private fun refreshSystemState() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            interactive = pm.isInteractive
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            charging = bm.isCharging
        } catch (_: Exception) {
        }
    }

    private fun registerSystemStateReceiver() {
        if (receiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            }
            registerReceiver(systemStateReceiver, filter)
            receiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "register system state receiver failed", e)
        }
    }

    private fun unregisterSystemStateReceiver() {
        if (!receiverRegistered) return
        receiverRegistered = false
        try {
            unregisterReceiver(systemStateReceiver)
        } catch (_: Exception) {
        }
    }

    private fun appendServiceLog(level: String, message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        synchronized(serviceLogs) {
            serviceLogs.addLast(LogItem(level, time, message))
            while (serviceLogs.size > 50) serviceLogs.removeFirst()
        }
        Log.i(TAG, "[$level] $message")
    }

    /**
     * 看门狗：双进程架构下 :vpn 进程独立于 UI 存活，看门狗在 :vpn 进程内周期性检查
     * 与服务端的连接状态；所有服务器均断开超过阈值时重建网络实例（掉线自动重连），
     * 重试间隔按 20s → 40s → 80s → 120s 退避，连接恢复后自动归零。
     */
    private fun startWatchdog() {
        stopWatchdog()
        val t = Thread({
            while (running) {
                try {
                    Thread.sleep(5000L)
                } catch (_: InterruptedException) {
                    break
                }
                if (!running) break
                if (!keepAlive) {
                    // 关闭连接保活：不做主动重连，交由核心自身的重试逻辑
                    wdDownSince = 0L
                    wdAttempts = 0
                    continue
                }
                if (status != VntSnapshot.STATUS_RUNNING) continue
                val a = api ?: continue
                val connected = try {
                    a.serverList.count { it.isConnected }
                } catch (_: Exception) {
                    -1
                }
                if (connected < 0) continue
                val now = System.currentTimeMillis()
                if (connected > 0) {
                    if (wdDownSince != 0L && wdAttempts > 0) {
                        appendServiceLog("info", "看门狗：已恢复与服务器的连接")
                    }
                    wdDownSince = 0L
                    wdAttempts = 0
                    continue
                }
                // 所有服务器均未连接
                if (wdDownSince == 0L) wdDownSince = now
                val threshold = when {
                    wdAttempts <= 0 -> 20_000L
                    wdAttempts == 1 -> 40_000L
                    wdAttempts == 2 -> 80_000L
                    else -> 120_000L
                }
                if (now - wdDownSince >= threshold) {
                    wdAttempts++
                    wdDownSince = now
                    appendServiceLog("warn", "看门狗：服务端连接中断，正在重建网络重连（第 $wdAttempts 次）")
                    watchdogRebuild()
                }
            }
        }, "vnt-watchdog")
        watchdogThread = t
        t.start()
    }

    private fun stopWatchdog() {
        val t = watchdogThread
        watchdogThread = null
        if (t != null && t !== Thread.currentThread()) {
            t.interrupt()
        }
    }

    /** 看门狗触发的网络重建：完整停止当前实例后以同一配置重新启动（等效热重启，运行时长重新计时） */
    private fun watchdogRebuild() {
        val json = currentProfileJson ?: return
        try {
            requestRestart(json)
        } catch (e: Exception) {
            Log.w(TAG, "watchdog rebuild failed", e)
        }
    }

    // ==================== 定时刷新 ====================

    private fun startPollThread() {
        stopPollThread()
        val t = Thread({
            while (running) {
                try {
                    val force = snapshotRefreshPending
                    snapshotRefreshPending = false
                    if (status == VntSnapshot.STATUS_RUNNING || force) {
                        publish()
                        if (status == VntSnapshot.STATUS_RUNNING) refreshStatusNotification()
                    }
                    synchronized(pollSync) {
                        if (!snapshotRefreshPending && running) {
                            pollSync.wait(effectivePollIntervalMs())
                        }
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (_: Exception) {
                }
            }
        }, "vnt-poll")
        pollThread = t
        t.start()
    }

    /** 省电模式仅在熄屏时降频；亮屏查看页面时仍保持 1s 级刷新 */
    private fun effectivePollIntervalMs(): Long =
        if (powerSaving && !interactive) pollIntervalMs.coerceAtLeast(5000L) else minOf(pollIntervalMs, 1000L)

    private fun stopPollThread() {
        val t = pollThread
        pollThread = null
        t?.interrupt()
    }

    // ==================== 通知 ====================

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(CHANNEL_ID, "组网服务", NotificationManager.IMPORTANCE_LOW)
            channel.description = "VNT 组网运行状态"
            channel.setShowBadge(false)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String, title: String = "VNT", bigText: String? = null): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stopIntent = Intent(this, VntVpnService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val reconnectIntent = Intent(this, VntVpnService::class.java).setAction(ACTION_RECONNECT)
        val reconnectPi = PendingIntent.getService(this, 2, reconnectIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_logo)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSubText(if (keepAlive) "双进程 · 连接保活中" else "双进程 · 保活关闭")
            .addAction(0, "重连", reconnectPi)
            .addAction(0, "停止", stopPi)
        if (bigText != null) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
        }
        return builder.build()
    }

    private fun updateNotification(text: String, title: String = "VNT", bigText: String? = null) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIF_ID, buildNotification(text, title, bigText))
    }

    /** 常驻通知栏：虚拟 IP / 网关 / 服务器连接数 / 在线节点 / 运行时长 / 实时网速 */
    private fun refreshStatusNotification() {
        if (status != VntSnapshot.STATUS_RUNNING) return
        val a = api ?: return
        var gateway = ""
        var serverTotal = 0
        var serverOn = 0
        var peerTotal = 0
        var peerOn = 0
        var bytesTx = 0L
        var bytesRx = 0L
        try {
            gateway = a.getNetwork()?.gateway ?: ""
        } catch (_: Exception) {
        }
        try {
            val sl = a.serverList
            serverTotal = sl.size
            serverOn = sl.count { it.isConnected }
        } catch (_: Exception) {
        }
        try {
            val cl = a.clientList
            peerTotal = cl.size
            peerOn = cl.count { it.isOnline }
            for (c in cl) {
                bytesTx += c.txBytes
                bytesRx += c.rxBytes
            }
        } catch (_: Exception) {
        }
        val now = System.currentTimeMillis()
        if (lastRateAt == 0L) {
            lastRateAt = now
            lastBytesTx = bytesTx
            lastBytesRx = bytesRx
        } else {
            val dt = now - lastRateAt
            if (dt >= 800) {
                rateTx = if (bytesTx >= lastBytesTx) (bytesTx - lastBytesTx) * 1000 / dt else 0L
                rateRx = if (bytesRx >= lastBytesRx) (bytesRx - lastBytesRx) * 1000 / dt else 0L
                lastBytesTx = bytesTx
                lastBytesRx = bytesRx
                lastRateAt = now
            }
        }
        val ip = establishedCidr.ifBlank { "—" }
        val durSec = if (startedAt > 0) ((now - startedAt) / 1000).coerceAtLeast(0) else 0
        val short = "$ip · 服务器 $serverOn/$serverTotal · 时长 ${Fmt.dur(durSec)}"
        val big = buildString {
            append("IP $ip · 网关 ${gateway.ifBlank { "—" }} · MTU $currentMtu\n")
            append("服务器 $serverOn/$serverTotal 已连接 · 在线节点 $peerOn/$peerTotal\n")
            append("时长 ${Fmt.dur(durSec)} · ↑ ${Fmt.speed(rateTx)} ↓ ${Fmt.speed(rateRx)}")
        }
        try {
            updateNotification(short, "VNT 组网中 · $profileName", big)
        } catch (_: Exception) {
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }
}