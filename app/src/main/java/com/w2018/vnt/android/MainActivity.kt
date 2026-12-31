package com.w2018.vnt.android

import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.w2018.vnt.android.core.SettingsStore
import com.w2018.vnt.android.core.UpdateManager
import com.w2018.vnt.android.core.UpdateState
import com.w2018.vnt.android.core.VntController
import com.w2018.vnt.android.data.ProfileStore
import com.w2018.vnt.android.databinding.ActivityMainBinding
import com.w2018.vnt.android.model.VntSnapshot
import com.w2018.vnt.android.ui.ConfigsFragment
import com.w2018.vnt.android.ui.HomeFragment
import com.w2018.vnt.android.ui.PeersFragment

/**
 * 主界面：顶栏（日志 / 设置）+ 底部 3 Tab（组网 / 节点 / 配置）
 * 固定双进程：UI 进程绑定 :vpn 进程的 VntVpnService 获取快照；退出界面不影响组网
 */
class MainActivity : AppCompatActivity(), UpdateManager.Listener {

    companion object {
        const val TAB_HOME = 0
        const val TAB_PEERS = 1
        const val TAB_CONFIG = 2
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var controller: VntController
    private lateinit var update: UpdateManager
    private lateinit var settings: SettingsStore
    private lateinit var profiles: ProfileStore

    private var tab = TAB_HOME
    private val fragments = arrayOfNulls<Fragment>(3)
    private var autoConnectChecked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        controller = VntController.get(this)
        update = UpdateManager.get(this)
        settings = SettingsStore.get(this)
        profiles = ProfileStore.get(this)

        binding.btnRefresh.setOnClickListener { refreshCurrentPage() }
        binding.btnLogs.setOnClickListener { startActivity(Intent(this, LogsActivity::class.java)) }
        binding.btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        binding.navHome.setOnClickListener { selectTab(TAB_HOME) }
        binding.navPeers.setOnClickListener { selectTab(TAB_PEERS) }
        binding.navConfig.setOnClickListener { selectTab(TAB_CONFIG) }

        tab = savedInstanceState?.getInt("tab", TAB_HOME) ?: TAB_HOME
        selectTab(tab)
    }

    override fun onStart() {
        super.onStart()
        controller.bind()
        update.addListener(this)
        refreshUpdateDot()

        // 启动后后台异步检测更新（仅首次）
        if (update.state == UpdateState.IDLE) update.checkLatest(true)

        // 启动后自动连接（仅首次进入）：已有 VPN 授权且当前未运行时自动拉起当前配置
        if (!autoConnectChecked) {
            autoConnectChecked = true
            maybeAutoConnect()
        }
    }

    override fun onStop() {
        update.removeListener(this)
        controller.unbind()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
    }

    private fun maybeAutoConnect() {
        if (!settings.autoConnect) return
        val st = controller.snapshot.status
        if (st == VntSnapshot.STATUS_RUNNING || st == VntSnapshot.STATUS_STARTING || st == VntSnapshot.STATUS_STOPPING) return
        val profile = profiles.current() ?: return
        if (profile.validate() != null) return
        try {
            if (VpnService.prepare(this) == null) controller.start(profile)
        } catch (_: Exception) {
        }
    }

    override fun onUpdateStateChanged() {
        refreshUpdateDot()
    }

    private fun refreshUpdateDot() {
        binding.dotUpdate.visibility = if (update.hasNotice) View.VISIBLE else View.GONE
    }

    /** 切换底部 Tab（HomeFragment 的配置入口也会调用） */
    fun selectTab(t: Int) {
        val ft = supportFragmentManager.beginTransaction()
        for (i in fragments.indices) {
            val existing = fragments[i] ?: supportFragmentManager.findFragmentByTag("tab$i")
            fragments[i] = existing
            if (existing != null && existing.isAdded) ft.hide(existing)
        }
        var target = fragments[t]
        if (target == null) {
            target = when (t) {
                TAB_PEERS -> PeersFragment()
                TAB_CONFIG -> ConfigsFragment()
                else -> HomeFragment()
            }
            fragments[t] = target
            ft.add(R.id.content, target, "tab$t")
        } else {
            ft.show(target)
        }
        ft.commitAllowingStateLoss()
        tab = t
        updateTopbar()
        updateNavSelection()
        when (target) {
            is HomeFragment -> target.refreshNow()
            is PeersFragment -> target.refreshNow()
            is ConfigsFragment -> {
                target.refreshNow()
                controller.refresh()
            }
            else -> controller.refresh()
        }
    }

    /** 顶栏刷新按钮：立即重拉连接状态/IP/在线列表/路由，并重测在线节点延迟 */
    private fun refreshCurrentPage() {
        binding.btnRefresh.animate().cancel()
        binding.btnRefresh.rotation = 0f
        binding.btnRefresh.animate().rotation(360f).setDuration(550).start()
        when (val target = fragments[tab]) {
            is HomeFragment -> target.refreshNow()
            is PeersFragment -> target.refreshNow()
            is ConfigsFragment -> {
                target.refreshNow()
                controller.refresh()
            }
            else -> controller.refresh()
        }
    }

    private fun updateTopbar() {
        val home = tab == TAB_HOME
        binding.brandLogo.visibility = if (home) View.VISIBLE else View.GONE
        binding.tvTopTitle.text = when (tab) {
            TAB_HOME -> "VNT"
            TAB_PEERS -> "节点"
            else -> "配置"
        }
        val lp = binding.tvTopTitle.layoutParams as LinearLayout.LayoutParams
        val want = if (home) (9 * resources.displayMetrics.density + 0.5f).toInt() else 0
        if (lp.marginStart != want) {
            lp.marginStart = want
            binding.tvTopTitle.layoutParams = lp
        }
    }

    private fun updateNavSelection() {
        styleNav(binding.navHomeBox, binding.navHomeIcon, binding.navHomeLabel, tab == TAB_HOME)
        styleNav(binding.navPeersBox, binding.navPeersIcon, binding.navPeersLabel, tab == TAB_PEERS)
        styleNav(binding.navConfigBox, binding.navConfigIcon, binding.navConfigLabel, tab == TAB_CONFIG)
    }

    private fun styleNav(box: FrameLayout, icon: ImageView, label: TextView, on: Boolean) {
        box.background = if (on) ContextCompat.getDrawable(this, R.drawable.bg_nav_pill) else null
        icon.isSelected = on
        label.isSelected = on
    }
}