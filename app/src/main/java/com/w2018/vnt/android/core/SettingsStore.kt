package com.w2018.vnt.android.core

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate

/** 应用设置（UI 进程） */
class SettingsStore private constructor(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("vnt_settings", Context.MODE_PRIVATE)

    /** system / light / dark */
    var themeMode: String
        get() = prefs.getString("theme_mode", "system") ?: "system"
        set(value) = prefs.edit().putString("theme_mode", value).apply()

    /** 省电模式：界面/通知刷新 1s → 5s（不释放唤醒锁，不影响后台连接保活） */
    var powerSaving: Boolean
        get() = prefs.getBoolean("power_saving", false)
        set(value) = prefs.edit().putBoolean("power_saving", value).apply()

    /** 打开 App 时自动启动上次使用的配置 */
    var autoConnect: Boolean
        get() = prefs.getBoolean("auto_connect", false)
        set(value) = prefs.edit().putBoolean("auto_connect", value).apply()

    /** 开机自动启动：系统启动完成后自动拉起 VNT 组网并后台保持连接（需已保存配置且已授予 VPN 权限） */
    var bootStart: Boolean
        get() = prefs.getBoolean("boot_start", false)
        set(value) = prefs.edit().putBoolean("boot_start", value).apply()

    fun pollIntervalMs(): Long = if (powerSaving) 5000L else 1000L

    fun applyTheme() {
        val mode = when (themeMode) {
            "light" -> AppCompatDelegate.MODE_NIGHT_NO
            "dark" -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        if (AppCompatDelegate.getDefaultNightMode() != mode) {
            AppCompatDelegate.setDefaultNightMode(mode)
        }
    }

    companion object {
        @Volatile
        private var instance: SettingsStore? = null

        fun get(context: Context): SettingsStore {
            return instance ?: synchronized(this) {
                instance ?: SettingsStore(context).also { instance = it }
            }
        }
    }
}