package com.w2018.vnt.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import com.w2018.vnt.android.core.SettingsStore
import com.w2018.vnt.android.data.ProfileStore
import java.util.UUID

/**
 * 开机自启广播接收器：
 * 系统启动完成后，若设置中开启了「开机自动启动」且当前配置有效、已获得 VPN 授权，
 * 则直接拉起 :vpn 进程的前台组网服务，后台保持与服务端的连接。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != ACTION_QUICKBOOT_POWERON) return

        val app = context.applicationContext
        val settings = SettingsStore.get(app)
        if (!settings.bootStart) return

        val profiles = ProfileStore.get(app)
        val profile = profiles.current() ?: return
        if (profile.validate() != null) return

        // 未经 VPN 授权时后台无法弹出授权界面：直接跳过，等待用户打开 App 手动授权
        try {
            if (VpnService.prepare(app) != null) return
        } catch (_: Exception) {
            return
        }

        // 与 VntController.ensureDeviceId 一致：首次启动前补齐持久化设备 ID
        if (profile.deviceId.isBlank() && profile.subscription.isBlank()) {
            profile.deviceId = UUID.randomUUID().toString()
            try {
                profiles.save(profile)
            } catch (_: Exception) {
            }
        }

        val profileJson = profile.toJson().toString()
        VntVpnService.markShouldRun(app, profileJson)
        val start = Intent(app, VntVpnService::class.java).apply {
            setAction(VntVpnService.ACTION_START)
            putExtra(VntVpnService.EXTRA_PROFILE, profileJson)
            putExtra(VntVpnService.EXTRA_POWER_SAVING, settings.powerSaving)
        }
        try {
            ContextCompat.startForegroundService(app, start)
        } catch (_: Exception) {
            VntVpnService.clearShouldRun(app)
        }
    }

    companion object {
        private const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
    }
}