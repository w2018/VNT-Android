package com.w2018.vnt.android.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.RemoteCallbackList
import android.os.SystemClock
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.random.Random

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
        const val EXTRA_POWER_SAVING = "power_saving"
        private const val CHANNEL_ID = "vnt_service"
        private const val NOTIF_ID = 1001
        private const val DEFAULT_MTU = 1380
        private const val TAG = "VntVpnService"
        private const val RUN_STATE_FILE = "vnt_run_state.json"
        private const val POLL_INTERVAL_MS = 2000L
        private const val WAKE_RECONNECT_BASE_MS = 3_000L
        private const val WAKE_RECONNECT_MAX_MS = 30_000L
        private const val EVENT_DEBOUNCE_MS = 600L
        private const val EVENT_JITTER_MS = 600L
        private const val RESTART_COOLDOWN_MS = 5_000L
        private const val MIN_CHECK_INTERVAL_MS = 1_500L
        private const val NOTIFY_MIN_INTERVAL_MS = 5_000L
        private const val WATCHDOG_CONNECTED_MS = 10_000L
        private const val WATCHDOG_DISCONNECTED_MS = 3_000L

        /** 记录应保持运行的配置，供进程被回收后 START_STICKY 重建服务时恢复组网 */
        fun markShouldRun(context: Context, profileJson: String) {
            try {
                File(context.filesDir, RUN_STATE_FILE).writeText(profileJson)
            } catch (_: Exception) {
            }
        }

        fun clearShouldRun(context: Context) {
            try {
                File(context.filesDir, RUN_STATE_FILE).delete()
            } catch (_: Exception) {
            }
        }

        private fun readShouldRun(context: Context): String? {
            return try {
                val file = File(context.filesDir, RUN_STATE_FILE)
                if (!file.exists()) null else file.readText().takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            }
        }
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
    @Volatile private var running: Boolean = false
    @Volatile private var worker: Thread? = null
    @Volatile private var pollThread: Thread? = null
    @Volatile private var lastSnapshotJson: String = VntSnapshot().toJson().toString()
    @Volatile private var pendingStartJson: String? = null
    @Volatile private var powerSaving: Boolean = false
    @Volatile private var currentProfileJson: String? = null
    @Volatile private var localDeviceName: String = "本机"
    @Volatile private var screenInteractive: Boolean = true
    @Volatile private var charging: Boolean = false
    @Volatile private var waitingForWake: Boolean = false
    @Volatile private var watchdogThread: Thread? = null
    @Volatile private var wdDownSince: Long = 0L
    @Volatile private var wdAttempts: Int = 0
    private var receiverRegistered = false
    private var networkCallbackRegistered = false

    // 通知栏缓存（后台只做轻量 serverList 查询，状态变化时才更新通知）
    @Volatile private var cachedGateway: String = ""
    @Volatile private var cachedServerTotal: Int = 0
    @Volatile private var cachedServerOn: Int = 0
    @Volatile private var cachedPeerTotal: Int = 0
    @Volatile private var cachedPeerOn: Int = 0
    @Volatile private var lastNotificationStateSig: String? = null
    @Volatile private var lastNotificationAt: Long = 0L

    // 事件触发调度：单线程合并 + 去抖 + 随机抖动 + 重建冷却
    private val eventScheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "vnt-events").apply { isDaemon = true }
    }
    private val eventLock = Any()
    private var pendingCheckFuture: ScheduledFuture<*>? = null
    private var pendingCheckNetworkChanged = false
    private var pendingCheckReason = ""
    private var pendingCheckEvents = 0
    private val wakeReconnectLock = Any()
    private var pendingWakeReconnectFuture: ScheduledFuture<*>? = null
    private var wakeReconnectAttempts = 0
    @Volatile private var lastRestartAt: Long = 0L
    @Volatile private var lastCheckAt: Long = 0L

    // 底层默认网络状态
    private val networkLock = Any()
    @Volatile private var activeUnderlyingNetwork: Network? = null
    @Volatile private var activeNetworkValidated: Boolean = false
    @Volatile private var underlyingNetworkLost: Boolean = false
    private var networkCallbackInitialized = false
    private var pendingNetworkChange = false

    /** 服务自身写入的日志（看门狗事件），与核心实例日志合并后推给日志页 */
    private val serviceLogs = java.util.ArrayDeque<LogItem>()

    /** 连接保活唤醒锁：普通模式运行期间持续持有；省电模式仅在熄屏充电时持有 */
    private val keepAliveLock: PowerManager.WakeLock by lazy {
        (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vnt:server-keepalive")
            .apply { setReferenceCounted(false) }
    }

    /** 屏幕 / 电源事件：同步更新持锁策略，并在省电待机时触发快速重连 */
    private val systemStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    screenInteractive = true
                    onWakeOpportunity("亮屏")
                }
                Intent.ACTION_USER_PRESENT -> {
                    screenInteractive = true
                    onWakeOpportunity("解锁")
                }
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    applyKeepAliveLock()
                    if (waitingForWake) {
                        if (!powerSaving || charging) tryWakeReconnect("熄屏充电") else cancelScheduledWakeReconnect()
                    } else if (powerSaving && !charging) {
                        cancelScheduledWakeReconnect()
                    }
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    charging = true
                    onWakeOpportunity("充电连接")
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    charging = false
                    applyKeepAliveLock()
                    if (powerSaving && !screenInteractive) cancelScheduledWakeReconnect()
                }
            }
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (isVpnNetwork(network)) return
            val caps = try {
                getSystemService(ConnectivityManager::class.java)?.getNetworkCapabilities(network)
            } catch (_: Exception) {
                null
            }
            handleUnderlyingNetworkAvailable(network, isNetworkValidated(caps))
        }

        override fun onLost(network: Network) {
            if (isVpnNetwork(network)) return
            val wasActive = synchronized(networkLock) {
                if (network == activeUnderlyingNetwork) {
                    activeUnderlyingNetwork = null
                    activeNetworkValidated = false
                    underlyingNetworkLost = true
                    true
                } else {
                    false
                }
            }
            if (wasActive && running) {
                appendServiceLog("warn", "底层网络断开，等待网络恢复")
            }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (isVpnNetwork(network)) return
            val validated = isNetworkValidated(networkCapabilities)
            var submit = false
            var changed = false
            synchronized(networkLock) {
                if (network != activeUnderlyingNetwork) return
                val wasValidated = activeNetworkValidated
                activeNetworkValidated = validated
                if (validated) {
                    underlyingNetworkLost = false
                    if (!wasValidated) {
                        changed = pendingNetworkChange
                        pendingNetworkChange = false
                        submit = true
                    }
                }
            }
            if (submit) {
                handleNetworkReady(if (changed) "网络切换" else "网络恢复", changed)
            }
        }
    }

    private fun isVpnNetwork(network: Network): Boolean {
        return try {
            val caps = getSystemService(ConnectivityManager::class.java)?.getNetworkCapabilities(network)
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        } catch (_: Exception) {
            false
        }
    }

    private fun isNetworkValidated(caps: NetworkCapabilities?): Boolean {
        return caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun handleUnderlyingNetworkAvailable(network: Network, validated: Boolean) {
        var submit = false
        var submitNetworkChanged = false
        var reason = "网络可用"
        synchronized(networkLock) {
            val first = !networkCallbackInitialized
            val oldNetwork = activeUnderlyingNetwork
            val wasLost = underlyingNetworkLost
            val changed = network != oldNetwork || wasLost
            val oldValidated = activeNetworkValidated
            networkCallbackInitialized = true
            activeUnderlyingNetwork = network
            activeNetworkValidated = validated
            underlyingNetworkLost = false
            if (first) {
                pendingNetworkChange = false
                return
            }
            if (changed) pendingNetworkChange = true
            if (validated) {
                if (changed || !oldValidated) {
                    submit = true
                    submitNetworkChanged = pendingNetworkChange
                    pendingNetworkChange = false
                    reason = if (submitNetworkChanged) "网络切换" else "网络恢复"
                }
            }
        }
        if (submit) {
            handleNetworkReady(reason, submitNetworkChanged)
        }
    }

    private fun handleNetworkReady(reason: String, networkChanged: Boolean) {
        if (waitingForWake) {
            tryWakeReconnect("$reason（网络恢复）", force = true)
        } else {
            submitConnectionCheck(reason, networkChanged)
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

        override fun setPowerSaving(enabled: Boolean) {
            val changed = powerSaving != enabled
            powerSaving = enabled
            if (changed) {
                synchronized(wakeReconnectLock) { wakeReconnectAttempts = 0 }
                applyKeepAliveLock()
                if (waitingForWake) {
                    if (!enabled) {
                        tryWakeReconnect("关闭省电模式", force = true)
                    } else {
                        scheduleWakeReconnectIfAllowed()
                    }
                }
            }
            // 开关切换后立即推送一次最新快照，避免界面停在旧状态 / 流量停更
            val t = pollThread
            if (t != null) {
                snapshotRefreshPending = true
                synchronized(pollSync) { pollSync.notifyAll() }
            } else {
                snapshotRefreshPending = false
                try {
                    publish()
                } catch (_: Exception) {
                }
            }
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
        screenInteractive = try {
            (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
        } catch (_: Exception) {
            true
        }
        charging = readChargingState()
        registerSystemStateReceiver()
        registerNetworkCallback()
    }

    private fun readChargingState(): Boolean {
        return try {
            getSystemService(BatteryManager::class.java)?.isCharging == true
        } catch (_: Exception) {
            false
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (intent.hasExtra(EXTRA_POWER_SAVING)) {
                    powerSaving = intent.getBooleanExtra(EXTRA_POWER_SAVING, false)
                }
                val json = intent.getStringExtra(EXTRA_PROFILE)
                if (json != null) {
                    markShouldRun(this, json)
                    synchronized(wakeReconnectLock) { wakeReconnectAttempts = 0 }
                    waitingForWake = false
                    cancelScheduledWakeReconnect()
                    synchronized(serviceLogs) { serviceLogs.clear() }
                    resetWatchdogState()
                    requestStart(json)
                } else stopSelf()
            }
            ACTION_STOP -> {
                clearShouldRun(this)
                cancelPendingConnectionCheck()
                requestStop()
            }
            ACTION_RECONNECT -> {
                if (waitingForWake) {
                    tryWakeReconnect("手动重连", force = true)
                } else if (running) {
                    Thread({
                        appendServiceLog("info", "手动重连：重建网络实例")
                        rebuildNetwork("手动重连", 0, resetBackoff = true)
                    }, "vnt-reconnect").start()
                }
            }
            null -> {
                // 系统按 START_STICKY 重建服务：恢复之前正在运行的组网
                val json = readShouldRun(this)
                if (json != null) {
                    val prepared = try {
                        VpnService.prepare(this) == null
                    } catch (_: Exception) {
                        false
                    }
                    if (prepared) {
                        synchronized(wakeReconnectLock) { wakeReconnectAttempts = 0 }
                        waitingForWake = false
                        cancelScheduledWakeReconnect()
                        synchronized(serviceLogs) { serviceLogs.clear() }
                        resetWatchdogState()
                        appendServiceLog("info", "系统重建服务，恢复组网")
                        requestStart(json)
                    } else {
                        stopSelf()
                    }
                } else if (!running) {
                    stopSelf()
                }
            }
            else -> {
                // 仅被 bind 拉起（UI 进程绑定获取快照）
            }
        }
        return START_STICKY
    }

    override fun onRevoke() {
        clearShouldRun(this)
        waitingForWake = false
        cancelScheduledWakeReconnect()
        cancelPendingConnectionCheck()
        requestStop()
        super.onRevoke()
    }

    override fun onDestroy() {
        running = false
        waitingForWake = false
        pendingStartJson = null
        cancelScheduledWakeReconnect()
        stopWatchdog()
        unregisterSystemStateReceiver()
        unregisterNetworkCallback()
        cancelPendingConnectionCheck()
        eventScheduler.shutdownNow()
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
            pendingStartJson = null
            waitingForWake = false
            cancelScheduledWakeReconnect()
            stopVpn()
        }
    }

    private fun startVpn(profileJson: String) {
        if (running) return
        waitingForWake = false
        cancelScheduledWakeReconnect()
        val profile = try {
            VntProfile.fromJson(JSONObject(profileJson))
        } catch (e: Exception) {
            clearShouldRun(this)
            running = false
            pendingStartJson = null
            applyKeepAliveLock()
            status = VntSnapshot.STATUS_ERROR
            errorMsg = "配置解析失败：${e.message}"
            publish()
            stopForegroundCompat()
            stopSelf()
            return
        }
        profileName = profile.displayName()
        localDeviceName = profile.deviceName.trim().ifBlank { "本机" }
        currentProfileJson = profileJson
        errorMsg = null
        status = VntSnapshot.STATUS_STARTING
        startedAt = 0L
        api = null
        establishedCidr = ""
        cachedGateway = ""
        cachedServerTotal = 0
        cachedServerOn = 0
        cachedPeerTotal = 0
        cachedPeerOn = 0
        lastNotificationStateSig = null
        lastNotificationAt = 0L
        currentMtu = (profile.mtu ?: DEFAULT_MTU).coerceIn(576, 65535)
        running = true
        applyKeepAliveLock()
        startForegroundCompat(buildNotification("正在启动组网…", subText = if (powerSaving) "双进程 · 省电模式" else "双进程 · 连接保活中"))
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
        if (pendingStartJson == null) {
            currentProfileJson = null
            if (status == VntSnapshot.STATUS_IDLE) stopSelf()
        }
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
            synchronized(wakeReconnectLock) { wakeReconnectAttempts = 0 }
            publish()
            synchronized(pollSync) { pollSync.notifyAll() }
            appendServiceLog("info", "组网已连接服务器")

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
            val fail = failure
            if (fail != null && !wasStopping && powerSaving && pendingStartJson == null && currentProfileJson != null) {
                // 省电模式（方案 A）：熄屏未充电允许系统休眠，断线后保持服务与期望运行状态，
                // 等亮屏 / 解锁 / 充电 / 网络恢复后快速重连。
                enterPowerSavingWait(fail)
                return
            }
            applyKeepAliveLock()
            status = if (fail != null && !wasStopping) VntSnapshot.STATUS_ERROR else VntSnapshot.STATUS_IDLE
            errorMsg = fail
            if (status != VntSnapshot.STATUS_ERROR) startedAt = 0L
            if (status == VntSnapshot.STATUS_ERROR) clearShouldRun(this)
            publish()
            stopPollThread()
            // 重启流程由控制流在 stopVpn 返回后统一拉起新实例；此处只做普通停止的收尾
            if (pendingStartJson == null) {
                currentProfileJson = null
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    private fun enterPowerSavingWait(failure: String) {
        waitingForWake = true
        status = VntSnapshot.STATUS_IDLE
        errorMsg = null
        startedAt = 0L
        running = false
        applyKeepAliveLock()
        appendServiceLog("warn", "连接中断（$failure），省电待机中，亮屏/充电/网络恢复后自动重连")
        publish()
        stopPollThread()
        try {
            updateNotification(
                "省电待机中 · 亮屏或充电后自动重连",
                "VNT 组网待机",
                "当前已断开连接；亮屏、解锁、充电或网络恢复后自动重连",
                "双进程 · 省电待机中"
            )
        } catch (_: Exception) {
        }
        scheduleWakeReconnectIfAllowed()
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
        val snap = buildSnapshot()
        val json = snap.toJson().toString()
        lastSnapshotJson = json
        if (status == VntSnapshot.STATUS_RUNNING) {
            cacheFromSnapshot(snap)
        }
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
        if (status == VntSnapshot.STATUS_RUNNING) {
            maybeUpdateRunningNotification()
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
        try {
            val logs = ArrayList<LogItem>()
            network?.logs?.let { list -> list.forEach { logs.add(LogItem(it.level, it.time, it.message)) } }
            synchronized(serviceLogs) { logs.addAll(serviceLogs) }
            snap = snap.copy(logs = logs)
        } catch (_: Exception) {
        }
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
        val selfIp = snap.ip
        if (selfIp.isNotBlank()) {
            snap = snap.copy(peers = listOf(PeerItem(
                ip = selfIp,
                name = localDeviceName.ifBlank { "本机" },
                clientType = "VNT",
                online = true,
                isSelf = true
            )))
        }
        try {
            val remotePeers = a.clientList.filter { it.ip != selfIp }.map { c ->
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
            }
            snap = snap.copy(peers = snap.peers + remotePeers)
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
        return snap
    }

    // ==================== 连接保活（唤醒锁 + 看门狗 + 事件调度） ====================

    /**
     * 唤醒锁策略：
     * - 普通模式（关闭省电）：只要运行中或等待启动就持续持有 PARTIAL_WAKE_LOCK，无超时、不周期释放/重取。
     * - 省电模式（方案 A）：仅在「熄屏 + 充电」时持锁；亮屏不持锁；熄屏未充电时释放锁，允许系统休眠。
     */
    private fun applyKeepAliveLock() {
        synchronized(wakeLockSync) {
            try {
                val active = running || pendingStartJson != null || waitingForWake
                val want = if (powerSaving) active && !screenInteractive && charging else active
                if (want) {
                    if (!keepAliveLock.isHeld) {
                        keepAliveLock.acquire()
                        Log.i(TAG, "keep-alive wake lock acquired (powerSaving=$powerSaving, screen=$screenInteractive, charging=$charging)")
                    }
                } else if (keepAliveLock.isHeld) {
                    keepAliveLock.release()
                    Log.i(TAG, "keep-alive wake lock released")
                }
            } catch (e: Exception) {
                Log.w(TAG, "keep-alive wake lock failed", e)
            }
        }
    }

    /** 亮屏 / 解锁 / 充电等唤醒时机：同步持锁策略，并在省电待机时立即重连 */
    private fun onWakeOpportunity(reason: String) {
        applyKeepAliveLock()
        if (waitingForWake) {
            if (!powerSaving || screenInteractive || charging) {
                tryWakeReconnect(reason)
            }
            return
        }
        if (running && status == VntSnapshot.STATUS_RUNNING) {
            submitConnectionCheck(reason, networkChanged = false)
        }
    }

    /** 省电待机后的自动重连；亮屏未充电且非强制时不触发，避免打断系统休眠 */
    private fun tryWakeReconnect(reason: String, force: Boolean = false, fromRetry: Boolean = false): Boolean {
        if (!waitingForWake) return false
        if (powerSaving && !force && !screenInteractive && !charging) return false
        val json = currentProfileJson ?: return false
        synchronized(controlLock) {
            if (!waitingForWake) return true
            if (powerSaving && !force && !screenInteractive && !charging) return false
            waitingForWake = false
            cancelScheduledWakeReconnect()
            if (!fromRetry) synchronized(wakeReconnectLock) { wakeReconnectAttempts = 0 }
            appendServiceLog("info", "自动重连：$reason")
            startVpn(json)
            return true
        }
    }

    private fun cancelScheduledWakeReconnect() {
        synchronized(wakeReconnectLock) {
            pendingWakeReconnectFuture?.cancel(false)
            pendingWakeReconnectFuture = null
        }
    }

    /** 省电待机且屏幕可用/正在充电时，按 3s → 6s → 12s → 24s → 30s 退避重试 */
    private fun scheduleWakeReconnectIfAllowed() {
        if (!waitingForWake || !powerSaving) return
        if (!screenInteractive && !charging) return
        synchronized(wakeReconnectLock) {
            if (!waitingForWake) return
            val attempt = wakeReconnectAttempts.coerceAtMost(4)
            val delay = minOf(WAKE_RECONNECT_BASE_MS shl attempt, WAKE_RECONNECT_MAX_MS) +
                Random.nextLong(0L, 1001L)
            pendingWakeReconnectFuture?.cancel(false)
            try {
                pendingWakeReconnectFuture = eventScheduler.schedule({
                    if (waitingForWake && (screenInteractive || charging)) {
                        synchronized(wakeReconnectLock) { wakeReconnectAttempts++ }
                        tryWakeReconnect("省电模式自动重试", fromRetry = true)
                    }
                }, delay, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                pendingWakeReconnectFuture = null
            }
        }
    }

    private fun registerSystemStateReceiver() {
        if (receiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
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

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        try {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return
            cm.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "register network callback failed", e)
        }
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        networkCallbackRegistered = false
        try {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }
    }

    private fun cancelPendingConnectionCheck() {
        synchronized(eventLock) {
            pendingCheckFuture?.cancel(false)
            pendingCheckFuture = null
            pendingCheckNetworkChanged = false
            pendingCheckReason = ""
            pendingCheckEvents = 0
        }
    }

    /**
     * 事件统一入口：仅投递检查，不在回调里直接重建。
     * 合并去抖 600ms + 随机 0~600ms 抖动；重建后 5s 冷却，冷却期间事件合并等待。
     */
    private fun submitConnectionCheck(reason: String, networkChanged: Boolean) {
        if (!running || status != VntSnapshot.STATUS_RUNNING) return
        synchronized(eventLock) {
            if (!running) return
            pendingCheckEvents++
            pendingCheckNetworkChanged = pendingCheckNetworkChanged || networkChanged
            pendingCheckReason = reason
            pendingCheckFuture?.cancel(false)
            var delay = EVENT_DEBOUNCE_MS + Random.nextLong(0L, EVENT_JITTER_MS + 1L)
            val cooldownLeft = lastRestartAt + RESTART_COOLDOWN_MS - SystemClock.elapsedRealtime()
            if (cooldownLeft > 0) {
                delay = maxOf(delay, cooldownLeft + EVENT_DEBOUNCE_MS + Random.nextLong(0L, EVENT_JITTER_MS + 1L))
            }
            try {
                pendingCheckFuture = eventScheduler.schedule({ runScheduledConnectionCheck() }, delay, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                pendingCheckFuture = null
            }
        }
    }

    private fun rescheduleConnectionCheck(delayMs: Long, reason: String, count: Int, networkChanged: Boolean) {
        synchronized(eventLock) {
            if (!running) return
            pendingCheckNetworkChanged = pendingCheckNetworkChanged || networkChanged
            pendingCheckReason = reason
            pendingCheckEvents += count
            pendingCheckFuture?.cancel(false)
            try {
                pendingCheckFuture = eventScheduler.schedule({ runScheduledConnectionCheck() }, delayMs, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                pendingCheckFuture = null
            }
        }
    }

    private fun canAttemptReconnect(): Boolean {
        synchronized(networkLock) {
            if (underlyingNetworkLost) return false
            if (activeUnderlyingNetwork != null && !activeNetworkValidated) return false
        }
        return true
    }

    private fun runScheduledConnectionCheck() {
        val networkChanged: Boolean
        val reason: String
        val count: Int
        synchronized(eventLock) {
            pendingCheckFuture = null
            networkChanged = pendingCheckNetworkChanged
            pendingCheckNetworkChanged = false
            reason = pendingCheckReason
            pendingCheckReason = ""
            count = pendingCheckEvents
            pendingCheckEvents = 0
        }
        if (!running || status != VntSnapshot.STATUS_RUNNING) return
        val now = SystemClock.elapsedRealtime()
        if (!networkChanged && startedAt > 0 && System.currentTimeMillis() - startedAt < 3_000L) {
            // 启动初期给核心留出建连时间，避免刚进入 RUNNING 就被事件误判重建
            return
        }
        if (!networkChanged && now - lastCheckAt < MIN_CHECK_INTERVAL_MS) {
            rescheduleConnectionCheck(
                maxOf(MIN_CHECK_INTERVAL_MS - (now - lastCheckAt), EVENT_DEBOUNCE_MS),
                reason, count, networkChanged
            )
            return
        }
        if (!canAttemptReconnect()) return
        lastCheckAt = now
        val a = api ?: return
        val anyConnected = try {
            a.serverList.any { it.isConnected }
        } catch (_: Exception) {
            return
        }
        if (!networkChanged && anyConnected) return
        val cooldownLeft = lastRestartAt + RESTART_COOLDOWN_MS - now
        if (cooldownLeft > 0) {
            rescheduleConnectionCheck(
                cooldownLeft + EVENT_DEBOUNCE_MS + Random.nextLong(0L, EVENT_JITTER_MS + 1L),
                reason, count, networkChanged
            )
            return
        }
        val detail = if (networkChanged) "网络切换($reason)" else "服务器断开($reason)"
        rebuildNetwork(detail, count, resetBackoff = networkChanged)
    }

    /**
     * 重建网络实例：与事件调度/看门狗共用 5s 冷却，避免重复重建造成卡顿、耗电与发热。
     */
    private fun rebuildNetwork(reason: String, eventCount: Int, resetBackoff: Boolean): Boolean {
        val json = currentProfileJson ?: return false
        if (!running) return false
        val now = SystemClock.elapsedRealtime()
        synchronized(eventLock) {
            if (now - lastRestartAt < RESTART_COOLDOWN_MS) return false
            lastRestartAt = now
            pendingCheckFuture?.cancel(false)
            pendingCheckFuture = null
            pendingCheckNetworkChanged = false
            pendingCheckReason = ""
            pendingCheckEvents = 0
        }
        if (resetBackoff) resetWatchdogState()
        val suffix = if (eventCount > 1) "（合并 $eventCount 个事件）" else ""
        appendServiceLog("warn", "连接检查：$reason$suffix，重建网络实例")
        try {
            requestRestart(json)
        } catch (e: Exception) {
            Log.w(TAG, "network rebuild failed", e)
        }
        return true
    }

    private fun appendServiceLog(level: String, message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        synchronized(serviceLogs) {
            serviceLogs.addLast(LogItem(level, time, message))
            while (serviceLogs.size > 50) serviceLogs.removeFirst()
        }
        Log.i(TAG, "[$level] $message")
    }

    private fun resetWatchdogState() {
        wdDownSince = 0L
        wdAttempts = 0
    }

    /**
     * 看门狗：已连接约 10s 检查一次，断开时约 3s 检查一次（均带 0~500ms 抖动）。
     * 连续全断开按 10s → 20s → 40s → 60s 退避重建，恢复后归零；只查询轻量 serverList。
     */
    private fun startWatchdog() {
        stopWatchdog()
        val t = Thread({
            while (running) {
                val baseSleep = if (wdDownSince != 0L) WATCHDOG_DISCONNECTED_MS else WATCHDOG_CONNECTED_MS
                val sleep = baseSleep + Random.nextLong(0L, 501L)
                try {
                    Thread.sleep(sleep)
                } catch (_: InterruptedException) {
                    break
                }
                if (!running) break
                if (status != VntSnapshot.STATUS_RUNNING) continue
                val a = api ?: continue
                val serverList = try {
                    a.serverList
                } catch (_: Exception) {
                    continue
                }
                val connected = applyServerListToNotificationCache(serverList)
                if (connected) {
                    if (wdDownSince != 0L) {
                        if (wdAttempts > 0) appendServiceLog("info", "看门狗：已恢复与服务器的连接")
                        resetWatchdogState()
                    }
                    continue
                }
                val now = SystemClock.elapsedRealtime()
                if (wdDownSince == 0L) wdDownSince = now
                val threshold = when {
                    wdAttempts <= 0 -> 10_000L
                    wdAttempts == 1 -> 20_000L
                    wdAttempts == 2 -> 40_000L
                    else -> 60_000L
                }
                if (now - wdDownSince >= threshold) {
                    wdAttempts++
                    wdDownSince = now
                    appendServiceLog("warn", "看门狗：服务端连接中断，正在重建网络重连（第 $wdAttempts 次）")
                    if (rebuildNetwork("看门狗检测到服务端断开", 0, resetBackoff = false)) break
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

    // ==================== 定时刷新（仅 UI 可见时构造全量快照） ====================

    private fun startPollThread() {
        stopPollThread()
        val t = Thread({
            while (running) {
                try {
                    val force = snapshotRefreshPending
                    if (force) snapshotRefreshPending = false
                    val uiBound = callbacks.registeredCallbackCount > 0
                    if (force || (status == VntSnapshot.STATUS_RUNNING && uiBound)) {
                        publish()
                    }
                    synchronized(pollSync) {
                        if (!snapshotRefreshPending && running) {
                            if (status == VntSnapshot.STATUS_RUNNING && callbacks.registeredCallbackCount > 0) {
                                pollSync.wait(POLL_INTERVAL_MS)
                            } else {
                                pollSync.wait()
                            }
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

    /** 前台流量与界面刷新固定 2s，不受省电模式影响 */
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

    private fun buildNotification(
        text: String,
        title: String = "VNT",
        bigText: String? = null,
        subText: String = "双进程 · 连接保活中"
    ): Notification {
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
            .setSubText(subText)
            .addAction(0, "重连", reconnectPi)
            .addAction(0, "停止", stopPi)
        if (bigText != null) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
        }
        return builder.build()
    }

    private fun updateNotification(
        text: String,
        title: String = "VNT",
        bigText: String? = null,
        subText: String = "双进程 · 连接保活中"
    ) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIF_ID, buildNotification(text, title, bigText, subText))
    }

    private fun cacheFromSnapshot(snap: VntSnapshot) {
        cachedGateway = snap.gateway
        cachedServerTotal = snap.servers.size
        cachedServerOn = snap.servers.count { it.connected }
        cachedPeerTotal = snap.peers.size
        cachedPeerOn = snap.peers.count { it.online }
    }

    private fun applyServerListToNotificationCache(serverList: List<VntApi.ServerInfo>): Boolean {
        val total = serverList.size
        val on = serverList.count { it.isConnected }
        val changed = total != cachedServerTotal || on != cachedServerOn
        cachedServerTotal = total
        cachedServerOn = on
        if (changed) maybeUpdateRunningNotification()
        return on > 0
    }

    /**
     * 常驻通知：状态变化时立即更新；UI 在前台时最多 5 秒刷新一次；
     * 后台只做状态变化更新，不重复查询 JNI，也不显示实时网速。
     */
    private fun maybeUpdateRunningNotification(force: Boolean = false) {
        if (status != VntSnapshot.STATUS_RUNNING) return
        val ip = establishedCidr.ifBlank { "—" }
        val stateSig = "$ip|$cachedGateway|$currentMtu|$cachedServerOn/$cachedServerTotal|$cachedPeerOn/$cachedPeerTotal"
        val nowElapsed = SystemClock.elapsedRealtime()
        val stateChanged = stateSig != lastNotificationStateSig
        val uiBound = callbacks.registeredCallbackCount > 0
        val allowPeriodic = uiBound
        if (!force && !stateChanged && !(allowPeriodic && nowElapsed - lastNotificationAt >= NOTIFY_MIN_INTERVAL_MS)) return
        val now = System.currentTimeMillis()
        val durSec = if (startedAt > 0) ((now - startedAt) / 1000).coerceAtLeast(0) else 0
        // 折叠态不显示掩码长度，避免带上在线节点与状态后过长被系统截断
        val shortIp = ip.substringBefore('/')
        val connState = if (cachedServerOn > 0) "已连接" else "重连中…"
        val short = "$shortIp · 在线节点 $cachedPeerOn/$cachedPeerTotal · $connState"
        val big = buildString {
            append("IP $ip · 网关 ${cachedGateway.ifBlank { "—" }} · MTU $currentMtu\n")
            append("在线节点 $cachedPeerOn/$cachedPeerTotal · 服务器 $cachedServerOn/$cachedServerTotal · $connState\n")
            append("时长 ${Fmt.dur(durSec)}")
        }
        try {
            updateNotification(
                short,
                "VNT 组网中 · $profileName",
                big,
                if (powerSaving) "双进程 · 省电模式" else "双进程 · 连接保活中"
            )
            lastNotificationStateSig = stateSig
            lastNotificationAt = nowElapsed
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