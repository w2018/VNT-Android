package com.w2018.vnt.android.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.w2018.vnt.android.MainActivity
import com.w2018.vnt.android.NetworkActivity
import com.w2018.vnt.android.R
import com.w2018.vnt.android.RoutesActivity
import com.w2018.vnt.android.ServersActivity
import com.w2018.vnt.android.TrafficStatsActivity
import com.w2018.vnt.android.core.Fmt
import com.w2018.vnt.android.core.SettingsStore
import com.w2018.vnt.android.core.Ui
import com.w2018.vnt.android.core.UpdateManager
import com.w2018.vnt.android.core.VntController
import com.w2018.vnt.android.data.ProfileStore
import com.w2018.vnt.android.data.TrafficStore
import com.w2018.vnt.android.databinding.FragmentHomeBinding
import com.w2018.vnt.android.model.VntSnapshot
import java.net.Inet4Address

/** 组网首页（Tab 1） */
class HomeFragment : Fragment(), VntController.Listener, UpdateManager.Listener {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    private lateinit var controller: VntController
    private lateinit var profiles: ProfileStore
    private lateinit var traffic: TrafficStore
    private lateinit var settings: SettingsStore
    private lateinit var update: UpdateManager

    private var lastStatus: String = VntSnapshot.STATUS_IDLE
    private var heroPublicIpv6: String = ""

    private val mainHandler = Handler(Looper.getMainLooper())
    private val uptimeTick = object : Runnable {
        override fun run() {
            if (!updateUptime()) return
            mainHandler.postDelayed(this, 2000)
        }
    }

    private var cText = 0
    private var cText2 = 0
    private var cText3 = 0
    private var cAccent = 0
    private var cOnAccent = 0
    private var cGreen = 0
    private var cGreenDot = 0
    private var cAmber = 0
    private var cRed = 0
    private var cAmberSoft = 0

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) startCurrent() else Ui.toast(requireContext(), "已取消 VPN 授权")
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        controller = VntController.get(ctx)
        profiles = ProfileStore.get(ctx)
        traffic = TrafficStore.get(ctx)
        settings = SettingsStore.get(ctx)
        update = UpdateManager.get(ctx)

        cText = Ui.color(ctx, R.color.text)
        cText2 = Ui.color(ctx, R.color.text2)
        cText3 = Ui.color(ctx, R.color.text3)
        cAccent = Ui.color(ctx, R.color.accent)
        cOnAccent = Ui.color(ctx, R.color.on_accent)
        cGreen = Ui.color(ctx, R.color.green)
        cGreenDot = Ui.color(ctx, R.color.green_dot)
        cAmber = Ui.color(ctx, R.color.amber)
        cRed = Ui.color(ctx, R.color.red)
        cAmberSoft = Ui.color(ctx, R.color.amber_soft)

        binding.btnConnect.setOnClickListener { onConnectClick() }
        binding.heroCfgLink.setOnClickListener { (activity as? MainActivity)?.selectTab(MainActivity.TAB_CONFIG) }
        binding.tvHeroSub2.setOnLongClickListener {
            val v = heroPublicIpv6
            if (v.isNotBlank()) Ui.copy(requireContext(), "公网 IPv6", v, "已复制公网 IPv6：$v")
            true
        }
        binding.trafficCard.setOnClickListener { startActivity(Intent(ctx, TrafficStatsActivity::class.java)) }
        binding.linkRoutes.setOnClickListener { startActivity(Intent(ctx, RoutesActivity::class.java)) }
        binding.linkServers.setOnClickListener { startActivity(Intent(ctx, ServersActivity::class.java)) }
        binding.linkNetwork.setOnClickListener { startActivity(Intent(ctx, NetworkActivity::class.java)) }
        binding.updateBanner.setOnClickListener { UpdateDialog.show(parentFragmentManager) }
        binding.btnUpdateDismiss.setOnClickListener { update.dismissBanner() }
    }

    override fun onStart() {
        super.onStart()
        lastStatus = controller.snapshot.status
        controller.addListener(this)
        update.addListener(this)
        refreshNow()
        renderUpdate()
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) {
            refreshNow()
            renderUpdate()
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) refreshNow()
    }

    /** 切到该页面 / 回到前台时立即渲染当前快照，并请求服务重新采样推送最新数据 */
    fun refreshNow() {
        if (_binding == null) return
        controller.refresh()
        render(controller.snapshot)
    }

    override fun onStop() {
        mainHandler.removeCallbacks(uptimeTick)
        controller.removeListener(this)
        update.removeListener(this)
        super.onStop()
    }

    override fun onDestroyView() {
        mainHandler.removeCallbacks(uptimeTick)
        _binding = null
        super.onDestroyView()
    }

    /** 运行时长：以服务端快照的 startedAt 为基准，每次服务重启（重新启动组网）都会重置 */
    private fun updateUptime(): Boolean {
        val b = _binding ?: return false
        val snap = controller.snapshot
        val running = snap.status == VntSnapshot.STATUS_RUNNING && snap.startedAt > 0
        if (!running) {
            b.tvHeroUptime.visibility = View.GONE
            return false
        }
        val sec = ((System.currentTimeMillis() - snap.startedAt) / 1000).coerceAtLeast(0)
        b.tvHeroUptime.visibility = View.VISIBLE
        b.tvHeroUptime.text = "运行时长 ${Fmt.dur(sec)}"
        return true
    }

    // ==================== 事件 ====================

    private fun onConnectClick() {
        val snap = controller.snapshot
        when (snap.status) {
            VntSnapshot.STATUS_RUNNING -> controller.stop()
            VntSnapshot.STATUS_STARTING, VntSnapshot.STATUS_STOPPING -> {
            }
            else -> {
                if (profiles.current() == null) {
                    Ui.toast(requireContext(), "还没有配置，请先新建")
                    (activity as? MainActivity)?.selectTab(MainActivity.TAB_CONFIG)
                    return
                }
                val prepare = VpnService.prepare(requireContext())
                if (prepare != null) vpnPermission.launch(prepare) else startCurrent()
            }
        }
    }

    private fun startCurrent() {
        if (!isAdded) return
        val profile = profiles.current()
        if (profile == null) {
            Ui.toast(requireContext(), "还没有配置，请先新建")
            return
        }
        val err = profile.validate()
        if (err != null) {
            Ui.toast(requireContext(), err)
            return
        }
        controller.start(profile)
    }

    // ==================== 回调 ====================

    override fun onSnapshot(snapshot: VntSnapshot) {
        if (_binding == null) return
        if (snapshot.status == VntSnapshot.STATUS_ERROR && lastStatus != VntSnapshot.STATUS_ERROR) {
            Ui.toast(requireContext(), snapshot.error ?: "组网启动失败")
        }
        if (snapshot.status == VntSnapshot.STATUS_RUNNING && lastStatus == VntSnapshot.STATUS_STARTING) {
            Ui.toast(requireContext(), "组网已启动")
        }
        if (snapshot.status == VntSnapshot.STATUS_IDLE && lastStatus == VntSnapshot.STATUS_STOPPING) {
            Ui.toast(requireContext(), "已停止组网")
        }
        lastStatus = snapshot.status
        render(snapshot)
    }

    override fun onUpdateStateChanged() {
        if (_binding != null) renderUpdate()
    }

    // ==================== 渲染 ====================

    private fun renderUpdate() {
        val b = _binding ?: return
        val show = update.hasNotice && !update.bannerDismissed
        b.updateBanner.visibility = if (show) View.VISIBLE else View.GONE
        if (show) b.tvUpdateBanner.text = update.noticeText()
    }

    private fun applyPill(bgRes: Int, textColor: Int, dotColor: Int, text: String) {
        val b = _binding ?: return
        b.heroPill.setBackgroundResource(bgRes)
        b.tvHeroPill.setTextColor(textColor)
        b.tvHeroPill.text = text
        b.heroPillDot.backgroundTintList = android.content.res.ColorStateList.valueOf(dotColor)
    }

    private fun dash(): CharSequence = Ui.sp().add("—", 19f, cText3, true).build()

    /** 当前局域网（Wi-Fi / 以太网）IPv4 地址；组网运行时系统默认网络为 VPN，需从物理网络里取 */
    private fun lanIp(): String {
        return try {
            val cm = requireContext().getSystemService(ConnectivityManager::class.java) ?: return "—"
            val found = cm.allNetworks.mapNotNull { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@mapNotNull null
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
                val priority = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 0
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 1
                    else -> return@mapNotNull null
                }
                val lp = cm.getLinkProperties(net) ?: return@mapNotNull null
                val addr = lp.linkAddresses
                    .map { it.address }
                    .filterIsInstance<Inet4Address>()
                    .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    ?: return@mapNotNull null
                priority to (addr.hostAddress ?: return@mapNotNull null)
            }
            found.minByOrNull { it.first }?.second ?: "—"
        } catch (_: Exception) {
            "—"
        }
    }

    private fun render(snap: VntSnapshot) {
        val b = _binding ?: return
        val cfg = profiles.current()
        val running = snap.status == VntSnapshot.STATUS_RUNNING
        val starting = snap.status == VntSnapshot.STATUS_STARTING
        val stopping = snap.status == VntSnapshot.STATUS_STOPPING
        val error = snap.status == VntSnapshot.STATUS_ERROR
        heroPublicIpv6 = ""

        // Hero 背景 & 状态胶囊
        b.hero.setBackgroundResource(if (running) R.drawable.bg_hero_on else R.drawable.bg_hero)
        when {
            running -> applyPill(R.drawable.bg_pill_green, cGreen, cGreenDot, "运行中")
            starting -> applyPill(R.drawable.bg_pill_amber, cAmber, cAmber, "启动中…")
            stopping -> applyPill(R.drawable.bg_pill_amber, cAmber, cAmber, "停止中…")
            else -> applyPill(R.drawable.bg_pill_seg, cText2, cText3, "未启动")
        }

        // 配置入口
        if (cfg != null) {
            b.heroCfgLink.visibility = View.VISIBLE
            b.tvHeroCfgName.text = cfg.displayName()
        } else {
            b.heroCfgLink.visibility = View.GONE
        }

        // Hero 正文
        b.tvHeroTitle.setTextColor(cText)
        b.tvHeroLan.visibility = if (running) View.VISIBLE else View.GONE
        when {
            running -> {
                b.tvHeroIp.visibility = View.VISIBLE
                b.tvHeroTitle.visibility = View.GONE
                b.tvHeroIp.text = Ui.sp()
                    .add(snap.ip.ifBlank { "—" }, 31f, cText, true)
                    .add("/${snap.prefixLen}", 18f, cText2, true)
                    .build()
                b.tvHeroSub1.typeface = Typeface.DEFAULT
                b.tvHeroSub1.text = "网关 ${snap.gateway.ifBlank { "—" }} · MTU ${snap.mtu}"
                b.tvHeroLan.text = "局域网 IP ${lanIp()}"
                b.tvHeroSub2.visibility = View.VISIBLE
                val publicIpv6 = snap.natIpv6?.trim().orEmpty()
                heroPublicIpv6 = publicIpv6
                b.tvHeroSub2.text = "公网 IPv6 ${publicIpv6.ifBlank { "未获取" }}"
            }
            starting -> {
                b.tvHeroIp.visibility = View.GONE
                b.tvHeroTitle.visibility = View.VISIBLE
                b.tvHeroTitle.text = "正在启动…"
                b.tvHeroSub1.typeface = Typeface.DEFAULT
                b.tvHeroSub1.text = "正在连接服务器并注册网络"
                b.tvHeroSub2.visibility = View.GONE
            }
            stopping -> {
                b.tvHeroIp.visibility = View.GONE
                b.tvHeroTitle.visibility = View.VISIBLE
                b.tvHeroTitle.text = "正在停止…"
                b.tvHeroSub1.typeface = Typeface.DEFAULT
                b.tvHeroSub1.text = "正在关闭 VPN 接口"
                b.tvHeroSub2.visibility = View.GONE
            }
            error -> {
                b.tvHeroIp.visibility = View.GONE
                b.tvHeroTitle.visibility = View.VISIBLE
                b.tvHeroTitle.setTextColor(cRed)
                b.tvHeroTitle.text = "启动失败"
                b.tvHeroSub1.typeface = Typeface.DEFAULT
                b.tvHeroSub1.text = snap.error ?: "请检查配置后重试"
                b.tvHeroSub2.visibility = View.GONE
            }
            cfg == null -> {
                b.tvHeroIp.visibility = View.GONE
                b.tvHeroTitle.visibility = View.VISIBLE
                b.tvHeroTitle.text = "还没有配置"
                b.tvHeroSub1.typeface = Typeface.DEFAULT
                b.tvHeroSub1.text = "新建组网配置后即可启动"
                b.tvHeroSub2.visibility = View.GONE
            }
            else -> {
                b.tvHeroIp.visibility = View.GONE
                b.tvHeroTitle.visibility = View.VISIBLE
                b.tvHeroTitle.text = "未连接"
                b.tvHeroSub1.typeface = Typeface.MONOSPACE
                b.tvHeroSub1.text = cfg.networkCode.ifBlank { "未设置网络编号" }
                b.tvHeroSub2.visibility = View.VISIBLE
                b.tvHeroSub2.text = cfg.serversClean().firstOrNull() ?: "无服务器"
            }
        }

        // 运行模式标识：显示在顶部“运行中”后面，普通模式显示保活中，省电模式显示省电标识
        b.flagKeepAlive.visibility = if (running && !settings.powerSaving) View.VISIBLE else View.GONE
        b.flagPower.visibility = if (running && settings.powerSaving) View.VISIBLE else View.GONE
        // 运行时长（每秒刷新；非运行态隐藏并停止计时）
        mainHandler.removeCallbacks(uptimeTick)
        if (updateUptime()) {
            mainHandler.postDelayed(uptimeTick, 2000)
        }

        // 主按钮
        when {
            running -> {
                b.btnConnect.text = "停止组网"
                b.btnConnect.setBackgroundResource(R.drawable.bg_btn_danger_soft)
                b.btnConnect.setTextColor(cRed)
                b.btnConnect.isEnabled = true
                b.btnConnect.alpha = 1f
            }
            starting || stopping -> {
                b.btnConnect.text = if (starting) "启动中…" else "停止中…"
                b.btnConnect.setBackgroundResource(R.drawable.bg_btn_primary)
                b.btnConnect.setTextColor(cOnAccent)
                b.btnConnect.isEnabled = false
                b.btnConnect.alpha = 0.55f
            }
            cfg == null -> {
                b.btnConnect.text = "去新建配置"
                b.btnConnect.setBackgroundResource(R.drawable.bg_btn_primary)
                b.btnConnect.setTextColor(cOnAccent)
                b.btnConnect.isEnabled = true
                b.btnConnect.alpha = 1f
            }
            else -> {
                b.btnConnect.text = "启动组网"
                b.btnConnect.setBackgroundResource(R.drawable.bg_btn_primary)
                b.btnConnect.setTextColor(cOnAccent)
                b.btnConnect.isEnabled = true
                b.btnConnect.alpha = 1f
            }
        }

        // 2×2 概览
        if (running) {
            b.tvSv1.text = Ui.sp().add(snap.onlinePeers.size.toString(), 21f, cText, true)
                .add("/${snap.peers.size}", 11.5f, cText2).build()
            b.tvSv2.text = Ui.sp().add(snap.connectedServers.toString(), 21f, cText, true)
                .add("/${snap.servers.size} 已连接", 11.5f, cText2).build()
            b.tvSv3.text = Ui.sp().add(snap.directCount.toString(), 21f, cGreen, true)
                .add(" / ${snap.relayCount}", 11.5f, cText2).build()
            b.tvSv4.text = Ui.sp().add(snap.natType?.takeIf { it.isNotBlank() } ?: "—", 13.5f, cText, true).build()
        } else {
            val d = dash()
            b.tvSv1.text = d
            b.tvSv2.text = d
            b.tvSv3.text = d
            b.tvSv4.text = d
        }

        // 实时流量卡
        if (running) {
            b.tvHomeSpeedTx.text = Fmt.speed(traffic.rateTx)
            b.tvHomeSpeedRx.text = Fmt.speed(traffic.rateRx)
            val s = traffic.series("1m")
            val n = 30
            b.sparkView.setData(
                s.rx.copyOfRange(s.rx.size - n, s.rx.size),
                s.tx.copyOfRange(s.tx.size - n, s.tx.size)
            )
            b.sparkView.visibility = View.VISIBLE
            b.tvPowerNote.visibility = if (settings.powerSaving) View.VISIBLE else View.GONE
        } else {
            b.tvHomeSpeedTx.text = "—"
            b.tvHomeSpeedRx.text = "—"
            b.sparkView.visibility = View.GONE
            b.tvPowerNote.visibility = View.GONE
        }
        b.tvFootSession.text = Ui.sp()
            .add("本次 ↑", 11.5f, cText3).add(Fmt.bytes(traffic.sessionTx), 11.5f, cText2, true)
            .add(" ↓", 11.5f, cText3).add(Fmt.bytes(traffic.sessionRx), 11.5f, cText2, true)
            .build()
        b.tvFootTotal.text = Ui.sp()
            .add("累计 ↑", 11.5f, cText3).add(Fmt.bytes(traffic.totalTx), 11.5f, cText2, true)
            .add(" ↓", 11.5f, cText3).add(Fmt.bytes(traffic.totalRx), 11.5f, cText2, true)
            .build()

        // 运行信息入口
        if (running) {
            b.tvLinkRoutesSub.text = "${snap.routes.size} 个目标 · ${snap.routes.sumOf { it.routes.size }} 条路由"
            b.tvLinkServersSub.text = "${snap.connectedServers} / ${snap.servers.size} 已连接"
            b.tvLinkNetworkSub.text = snap.natType?.takeIf { it.isNotBlank() } ?: "未知"
        } else {
            b.tvLinkRoutesSub.text = "启动后可用"
            b.tvLinkServersSub.text = "启动后可用"
            b.tvLinkNetworkSub.text = "启动后可用"
        }
    }
}