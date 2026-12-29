package com.w2018.vnt.android.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import androidx.core.content.ContextCompat
import com.w2018.vnt.android.data.LogStore
import com.w2018.vnt.android.data.ProfileStore
import com.w2018.vnt.android.data.TrafficStore
import com.w2018.vnt.android.model.VntProfile
import com.w2018.vnt.android.model.VntSnapshot
import com.w2018.vnt.android.service.IVntCallback
import com.w2018.vnt.android.service.IVntService
import com.w2018.vnt.android.service.VntVpnService
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

data class NatInfo(val natType: String, val publicIps: List<String>, val ipv6: String?)

/**
 * UI 进程的组网控制器：
 * - 绑定 :vpn 进程的 VntVpnService，接收状态快照（AIDL 回调）并分发给页面
 * - 将快照喂给 TrafficStore 做增量流量统计
 * - 启动 / 停止组网，修改轮询间隔
 */
class VntController private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val listeners = CopyOnWriteArrayList<Listener>()

    @Volatile
    private var service: IVntService? = null
    private var binding = false
    private var bindRefs = 0
    @Volatile
    var isBound = false
        private set

    var snapshot: VntSnapshot = VntSnapshot()
        private set

    interface Listener {
        fun onSnapshot(snapshot: VntSnapshot) {}
        fun onConnectionChanged(connected: Boolean) {}
    }

    private val callback = object : IVntCallback.Stub() {
        override fun onSnapshot(snapshotJson: String?) {
            if (snapshotJson == null) return
            main.post { handleSnapshot(snapshotJson) }
        }
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = IVntService.Stub.asInterface(binder)
            service = svc
            isBound = true
            binding = false
            try {
                svc?.registerCallback(callback)
                svc?.setPollInterval(SettingsStore.get(appContext).pollIntervalMs().toInt())
                svc?.setKeepAlive(SettingsStore.get(appContext).keepAlive)
                svc?.setPowerSaving(SettingsStore.get(appContext).powerSaving)
                svc?.snapshot?.let { handleSnapshot(it) }
            } catch (_: RemoteException) {
            }
            listeners.forEach { it.onConnectionChanged(true) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            isBound = false
            binding = false
            listeners.forEach { it.onConnectionChanged(false) }
        }
    }

    fun addListener(listener: Listener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    /** 引用计数：多个 Activity 同时可见时只在最后一个释放时真正 unbind */
    fun bind() {
        bindRefs++
        if (isBound || binding) return
        binding = true
        val intent = Intent(appContext, VntVpnService::class.java)
        val ok = try {
            appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            false
        }
        if (!ok) binding = false
    }

    fun unbind() {
        if (bindRefs > 0) bindRefs--
        if (bindRefs > 0) return
        if (!isBound && !binding) return
        val svc = service
        if (svc != null) {
            try {
                svc.unregisterCallback(callback)
            } catch (_: RemoteException) {
            }
        }
        try {
            appContext.unbindService(conn)
        } catch (_: Exception) {
        }
        service = null
        isBound = false
        binding = false
    }

    /** Android 上 VNT 核心无法写默认 device_id 文件（current_exe 指向只读系统目录），启动前由 App 生成并持久化 */
    private fun ensureDeviceId(profile: VntProfile) {
        if (profile.deviceId.isBlank() && profile.subscription.isBlank()) {
            profile.deviceId = java.util.UUID.randomUUID().toString()
            try {
                ProfileStore.get(appContext).save(profile)
            } catch (_: Exception) {
            }
        }
    }

    fun start(profile: VntProfile) {
        ensureDeviceId(profile)
        val profileJson = profile.toJson().toString()
        val snap = VntSnapshot(
            status = VntSnapshot.STATUS_STARTING,
            profileName = profile.displayName(),
            mtu = profile.mtu ?: 1380
        )
        snapshot = snap
        listeners.forEach { it.onSnapshot(snap) }
        val intent = Intent(appContext, VntVpnService::class.java).apply {
            action = VntVpnService.ACTION_START
            putExtra(VntVpnService.EXTRA_PROFILE, profileJson)
            putExtra(VntVpnService.EXTRA_KEEP_ALIVE, SettingsStore.get(appContext).keepAlive)
            putExtra(VntVpnService.EXTRA_POWER_SAVING, SettingsStore.get(appContext).powerSaving)
        }
        try {
            ContextCompat.startForegroundService(appContext, intent)
        } catch (e: Exception) {
            val svc = service
            val ok = if (svc != null) {
                try {
                    svc.start(profileJson)
                    true
                } catch (_: RemoteException) {
                    false
                }
            } else {
                false
            }
            if (!ok) fail("无法启动组网服务：${e.message}")
        }
    }

    /** 以新配置重启运行中的组网（保存并应用） */
    fun restart(profile: VntProfile) {
        ensureDeviceId(profile)
        val profileJson = profile.toJson().toString()
        val snap = VntSnapshot(
            status = VntSnapshot.STATUS_STARTING,
            profileName = profile.displayName(),
            mtu = profile.mtu ?: 1380
        )
        snapshot = snap
        listeners.forEach { it.onSnapshot(snap) }
        val svc = service
        if (svc != null) {
            try {
                svc.restart(profileJson)
                return
            } catch (_: RemoteException) {
            }
        }
        // 兜底：服务尚未绑定则按普通启动流程
        val intent = Intent(appContext, VntVpnService::class.java).apply {
            action = VntVpnService.ACTION_START
            putExtra(VntVpnService.EXTRA_PROFILE, profileJson)
            putExtra(VntVpnService.EXTRA_KEEP_ALIVE, SettingsStore.get(appContext).keepAlive)
            putExtra(VntVpnService.EXTRA_POWER_SAVING, SettingsStore.get(appContext).powerSaving)
        }
        try {
            ContextCompat.startForegroundService(appContext, intent)
        } catch (e: Exception) {
            fail("无法重启组网服务：${e.message}")
        }
    }

    fun stop() {
        val svc = service
        if (svc != null) {
            try {
                svc.stop()
                return
            } catch (_: RemoteException) {
            }
        }
        try {
            appContext.startService(
                Intent(appContext, VntVpnService::class.java).setAction(VntVpnService.ACTION_STOP)
            )
        } catch (_: Exception) {
        }
    }

    fun setPollInterval(intervalMs: Long) {
        val svc = service ?: return
        try {
            svc.setPollInterval(intervalMs.toInt())
        } catch (_: RemoteException) {
        }
    }

    /** 连接保活开关：通知 :vpn 进程持有/释放唤醒锁（保持与服务端的连接） */
    fun setKeepAlive(enabled: Boolean) {
        val svc = service ?: return
        try {
            svc.setKeepAlive(enabled)
        } catch (_: RemoteException) {
        }
    }

    /** 省电模式开关：熄屏释放唤醒锁、降低采样频率 */
    fun setPowerSaving(enabled: Boolean) {
        val svc = service ?: return
        try {
            svc.setPowerSaving(enabled)
        } catch (_: RemoteException) {
        }
    }

    /** 主动拉取一次快照（异步） */
    fun refresh() {
        io.execute {
            val svc = service ?: return@execute
            try {
                val json = svc.snapshot
                if (!json.isNullOrBlank()) main.post { handleSnapshot(json) }
            } catch (_: RemoteException) {
            }
        }
    }

    /** 查询某个节点的 NAT 信息（异步，回调在主线程） */
    fun getPeerNatInfo(ip: String, callback: (NatInfo?) -> Unit) {
        io.execute {
            var result: NatInfo? = null
            val svc = service
            if (svc != null) {
                try {
                    val raw = svc.getPeerNatInfo(ip)
                    if (!raw.isNullOrBlank() && raw != "null") {
                        val o = JSONObject(raw)
                        val ips = ArrayList<String>()
                        o.optJSONArray("publicIps")?.let { arr ->
                            for (i in 0 until arr.length()) {
                                val s = arr.optString(i)
                                if (s.isNotEmpty()) ips.add(s)
                            }
                        }
                        result = NatInfo(
                            natType = o.optString("natType", ""),
                            publicIps = ips,
                            ipv6 = if (o.isNull("ipv6")) null else o.optString("ipv6")
                        )
                    }
                } catch (_: Exception) {
                }
            }
            main.post { callback(result) }
        }
    }

    private fun handleSnapshot(json: String) {
        val snap = VntSnapshot.fromJson(json)
        snapshot = snap
        val now = System.currentTimeMillis()
        TrafficStore.get(appContext).onSnapshot(snap, now, SettingsStore.get(appContext).powerSaving)
        LogStore.get(appContext).onSnapshot(snap.logs)
        listeners.forEach { it.onSnapshot(snap) }
    }

    private fun fail(msg: String) {
        val snap = VntSnapshot(status = VntSnapshot.STATUS_ERROR, error = msg)
        snapshot = snap
        listeners.forEach { it.onSnapshot(snap) }
    }

    companion object {
        @Volatile
        private var instance: VntController? = null

        fun get(context: Context): VntController {
            return instance ?: synchronized(this) {
                instance ?: VntController(context).also { instance = it }
            }
        }
    }
}