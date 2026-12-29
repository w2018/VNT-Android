package com.w2018.vnt.android

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.w2018.vnt.android.core.SettingsStore
import com.w2018.vnt.android.core.Ui
import com.w2018.vnt.android.core.UpdateManager
import com.w2018.vnt.android.core.UpdateState
import com.w2018.vnt.android.core.VntController
import com.w2018.vnt.android.databinding.ActivitySettingsBinding
import com.w2018.vnt.android.ui.UpdateDialog

/** 设置页：外观 / 流量统计入口 / 运行与保活 / 关于（作者、开源地址、检查更新） */
class SettingsActivity : AppCompatActivity(), UpdateManager.Listener {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var settings: SettingsStore
    private lateinit var update: UpdateManager
    private lateinit var controller: VntController
    private var applyingInit = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        settings = SettingsStore.get(this)
        update = UpdateManager.get(this)
        controller = VntController.get(this)

        binding.btnBack.setOnClickListener { finish() }

        // 外观：主题
        binding.segSystem.setOnClickListener { setThemeMode("system") }
        binding.segLight.setOnClickListener { setThemeMode("light") }
        binding.segDark.setOnClickListener { setThemeMode("dark") }

        // 流量统计入口
        binding.rowTraffic.setOnClickListener {
            startActivity(Intent(this, TrafficStatsActivity::class.java))
        }

        // 开关初值（不触发回调）
        applyingInit = true
        binding.swPower.setChecked(settings.powerSaving)
        binding.swKeep.setChecked(settings.keepAlive)
        binding.swAuto.setChecked(settings.autoConnect)
        binding.swBoot.setChecked(settings.bootStart)
        applyingInit = false

        binding.swPower.onCheckedChange = { on ->
            if (!applyingInit) {
                settings.powerSaving = on
                controller.setPowerSaving(on)
                controller.setPollInterval(settings.pollIntervalMs())
                Ui.toast(this, if (on) "省电模式已开启：熄屏释放唤醒锁，5s 采样" else "省电模式已关闭：持续保活，1s 采样")
            }
        }
        binding.swKeep.onCheckedChange = { on ->
            if (!applyingInit) {
                settings.keepAlive = on
                controller.setKeepAlive(on)
                Ui.toast(this, if (on) "连接保活已开启：保持与服务端的连接" else "连接保活已关闭")
            }
        }
        binding.swAuto.onCheckedChange = { on ->
            if (!applyingInit) {
                settings.autoConnect = on
                Ui.toast(this, if (on) "启动后自动连接已开启" else "启动后自动连接已关闭")
            }
        }
        binding.swBoot.onCheckedChange = { on ->
            if (!applyingInit) {
                settings.bootStart = on
                Ui.toast(this, if (on) "开机自动启动已开启：系统启动后自动连接当前配置" else "开机自动启动已关闭")
            }
        }

        // 忽略电池优化
        binding.btnBattery.setOnClickListener { requestIgnoreBattery() }

        // 关于
        binding.tvAboutVer.text = "v${UpdateManager.appVersionName(this)} · VNT 核心 ${UpdateManager.VNT_CORE_VERSION}"
        binding.rowAuthor.setOnClickListener { UpdateManager.openUrl(this, UpdateManager.AUTHOR_URL) }
        binding.rowRepo.setOnClickListener { UpdateManager.openUrl(this, UpdateManager.APP_REPO) }
        binding.rowUpstream.setOnClickListener { UpdateManager.openUrl(this, UpdateManager.VNT_REPO) }
        binding.rowUpdate.setOnClickListener {
            UpdateDialog.show(supportFragmentManager)
            if (!update.hasNotice && update.state != UpdateState.CHECKING) update.checkLatest(false)
        }
    }

    override fun onStart() {
        super.onStart()
        // 绑定组网服务：进入设置页即可即时下发省电模式 / 连接保活等运行期设置
        controller.bind()
        update.addListener(this)
        renderUpdateChip()
    }

    override fun onResume() {
        super.onResume()
        renderSeg()
        renderSwitches()
        refreshBattery()
    }

    override fun onStop() {
        update.removeListener(this)
        controller.unbind()
        super.onStop()
    }

    override fun onUpdateStateChanged() {
        renderUpdateChip()
    }

    private fun setThemeMode(mode: String) {
        if (settings.themeMode == mode) return
        settings.themeMode = mode
        settings.applyTheme()
        renderSeg()
    }

    private fun renderSeg() {
        val m = settings.themeMode
        Ui.setSeg(binding.segSystem, m == "system")
        Ui.setSeg(binding.segLight, m == "light")
        Ui.setSeg(binding.segDark, m == "dark")
    }

    private fun renderSwitches() {
        binding.swPower.setChecked(settings.powerSaving)
        binding.swKeep.setChecked(settings.keepAlive)
        binding.swAuto.setChecked(settings.autoConnect)
        binding.swBoot.setChecked(settings.bootStart)
    }

    private fun refreshBattery() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        if (ignoring) {
            binding.tvBatteryDesc.text = "已授权，系统不再限制后台运行"
            binding.btnBattery.visibility = View.GONE
            binding.boxBatteryOk.visibility = View.VISIBLE
        } else {
            binding.tvBatteryDesc.text = "未授权，后台可能被系统清理"
            binding.btnBattery.visibility = View.VISIBLE
            binding.boxBatteryOk.visibility = View.GONE
        }
    }

    private fun requestIgnoreBattery() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            refreshBattery()
            return
        }
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                Ui.toast(this, "无法打开电池优化设置")
            }
        }
    }

    private fun renderUpdateChip() {
        val cText2 = Ui.color(this, R.color.text2)
        val cAccent = Ui.color(this, R.color.accent)
        val cAmber = Ui.color(this, R.color.amber)
        val cGreen = Ui.color(this, R.color.green)
        val cRed = Ui.color(this, R.color.red)
        val cSeg = Ui.color(this, R.color.seg)
        val cAccentSoft = Ui.color(this, R.color.accent_soft)
        val cAmberSoft = Ui.color(this, R.color.amber_soft)
        val cGreenSoft = Ui.color(this, R.color.green_soft)
        val cRedSoft = Ui.color(this, R.color.red_soft)

        val text: String
        val fg: Int
        val bg: Int
        when (update.state) {
            UpdateState.CHECKING -> {
                text = "检测中"; fg = cText2; bg = cSeg
            }
            UpdateState.AVAILABLE -> {
                text = "发现 ${update.info?.tagName ?: ""}"; fg = cAccent; bg = cAccentSoft
            }
            UpdateState.DOWNLOADING -> {
                text = "下载中 ${(update.progress * 100).toInt().coerceIn(0, 100)}%"; fg = cAmber; bg = cAmberSoft
            }
            UpdateState.DOWNLOADED -> {
                text = "已下载 · 去安装"; fg = cGreen; bg = cGreenSoft
            }
            UpdateState.LATEST -> {
                text = "已是最新"; fg = cText2; bg = cSeg
            }
            UpdateState.ERROR -> {
                text = "检测失败"; fg = cRed; bg = cRedSoft
            }
            else -> {
                text = "未检测"; fg = cText2; bg = cSeg
            }
        }
        binding.tvUpChip.text = text
        binding.tvUpChip.setTextColor(fg)
        binding.tvUpChip.backgroundTintList = ColorStateList.valueOf(bg)
    }
}