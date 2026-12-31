package com.w2018.vnt.android

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.w2018.vnt.android.core.Fmt
import com.w2018.vnt.android.core.NatInfo
import com.w2018.vnt.android.core.PeerPingStore
import com.w2018.vnt.android.core.Ui
import com.w2018.vnt.android.core.VntController
import com.w2018.vnt.android.core.dp
import com.w2018.vnt.android.databinding.ActivityPeerDetailBinding
import com.w2018.vnt.android.model.PeerItem
import com.w2018.vnt.android.model.VntSnapshot
import java.util.Locale

/** 节点详情页：连接 / 丢包 / 流量 / 加密 / 对端 NAT / 广播子网 */
class PeerDetailActivity : AppCompatActivity(), VntController.Listener, PeerPingStore.Listener {

    companion object {
        const val EXTRA_IP = "ip"
        const val EXTRA_NAME = "name"
    }

    private lateinit var binding: ActivityPeerDetailBinding
    private lateinit var controller: VntController
    private lateinit var pingStore: PeerPingStore
    private var ip: String = ""
    private var natRequested = false
    private var natInfo: NatInfo? = null
    private var lastNatIp: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPeerDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        controller = VntController.get(this)
        pingStore = PeerPingStore.get(this)
        ip = intent.getStringExtra(EXTRA_IP) ?: ""
        binding.btnBack.setOnClickListener { finish() }

        // 长按复制：头部节点 IP / 对端公网 IP / 对端 IPv6（不新增按钮）
        binding.tvMeta.setOnLongClickListener {
            if (ip.isNotBlank()) Ui.copy(this, "节点 IP", ip, "已复制 IP：$ip")
            true
        }
        binding.tvNatIps.setOnLongClickListener {
            val v = binding.tvNatIps.text?.toString()?.trim() ?: ""
            if (v.isNotBlank() && v != "—") Ui.copy(this, "公网 IP", v, "已复制公网 IP")
            true
        }
        binding.tvNatIpv6.setOnLongClickListener {
            val v = binding.tvNatIpv6.text?.toString()?.trim() ?: ""
            if (v.isNotBlank() && v != "—") Ui.copy(this, "IPv6", v, "已复制 IPv6：$v")
            true
        }
    }

    override fun onStart() {
        super.onStart()
        controller.addListener(this)
        pingStore.addListener(this)
        controller.bind()
        controller.refresh()
        render(controller.snapshot)
    }

    override fun onStop() {
        controller.removeListener(this)
        pingStore.removeListener(this)
        controller.unbind()
        super.onStop()
    }

    override fun onSnapshot(snapshot: VntSnapshot) {
        render(snapshot)
    }

    override fun onPingChanged() {
        if (!isFinishing && !isDestroyed) render(controller.snapshot)
    }

    private fun render(snap: VntSnapshot) {
        val ctx = this
        val cText = Ui.color(ctx, R.color.text)
        val cText2 = Ui.color(ctx, R.color.text2)
        val cText3 = Ui.color(ctx, R.color.text3)
        val cGreen = Ui.color(ctx, R.color.green)
        val cGreenDot = Ui.color(ctx, R.color.green_dot)
        val cBlue = Ui.color(ctx, R.color.blue)
        val cAmber = Ui.color(ctx, R.color.amber)
        val cRed = Ui.color(ctx, R.color.red)

        val peer = snap.peers.firstOrNull { it.ip == ip }
        if (peer == null) {
            binding.contentBox.visibility = View.GONE
            binding.empty.root.visibility = View.VISIBLE
            binding.empty.ivEmpty.setImageResource(R.drawable.ic_nodes)
            binding.empty.tvEmptyTitle.text = "未找到节点"
            binding.empty.tvEmptySub.visibility = View.GONE
            return
        }
        binding.empty.root.visibility = View.GONE
        binding.contentBox.visibility = View.VISIBLE

        val online = peer.online
        val isSelf = peer.isSelf

        // 头部
        binding.tvAvatar.text = peer.name.ifBlank { "?" }.substring(0, 1)
        binding.tvName.text = peer.name.ifBlank { "未知设备" }
        val meta = if (isSelf) {
            "$ip · 本机"
        } else {
            var m = "$ip · ${peer.clientType.ifBlank { "—" }}"
            if (peer.version.isNotBlank()) m += " · v${peer.version}"
            m
        }
        binding.tvMeta.text = meta
        binding.dotStatus.backgroundTintList = ColorStateList.valueOf(if (online) cGreenDot else cText3)
        binding.tvStatus.text = if (online) "在线" else "离线"
        binding.tvStatus.setTextColor(if (online) cGreen else cText3)

        if (isSelf) {
            // 本机节点：不展示对端连接指标，NAT 直接取当前快照
            binding.tvConnMode.text = "本机"
            binding.tvConnMode.setTextColor(cGreen)
            binding.tvProtoMetric.text = "—"
            binding.tvRtt.text = "—"
            binding.tvDirect.text = "—"
            binding.tvLossSr.text = "—"
            binding.tvLossRate.text = "—"
            binding.tvLossRate.setTextColor(cText)
            binding.tvTx.text = "—"
            binding.tvRx.text = "—"
            binding.tvEnc.text = "—"
            binding.tvEnc.setTextColor(cText)
            natRequested = false
            val localNat = NatInfo(snap.natType ?: "", snap.publicIps, snap.natIpv6)
            natInfo = localNat
            fillNat(localNat, true, cText, cText2)
            fillSubnets(peer, online, cText2)
            return
        }

        // 连接
        val proto = peer.routeProtocol?.lowercase(Locale.US) ?: ""
        val mode: String
        val modeColor: Int
        if (!online) {
            mode = "离线"
            modeColor = cText3
        } else if (peer.direct) {
            mode = if (proto == "udp") "UDP 打洞直连" else "TCP 打洞直连"
            modeColor = cGreen
        } else {
            mode = "服务器中继"
            modeColor = cBlue
        }
        binding.tvConnMode.text = mode
        binding.tvConnMode.setTextColor(modeColor)
        binding.tvProtoMetric.text = if (online) {
            val protoText = proto.uppercase(Locale.US).ifBlank { "—" }
            val metricText = peer.routeMetric?.let { " · metric $it" } ?: ""
            "$protoText$metricText"
        } else "—"
        binding.tvRtt.text = if (online) pingStore.latencyText(peer) else "—"
        binding.tvDirect.text = if (online) (if (peer.direct) "是" else "否") else "—"

        // 丢包
        binding.tvLossSr.text = if (online) "${peer.lossSent ?: 0} / ${peer.lossReceived ?: 0}" else "—"
        if (online) {
            binding.tvLossRate.text = String.format(Locale.US, "%.1f%%", peer.lossRate)
            binding.tvLossRate.setTextColor(if (peer.lossRate > 2f) cAmber else cGreen)
        } else {
            binding.tvLossRate.text = "—"
            binding.tvLossRate.setTextColor(cText)
        }

        // 流量
        binding.tvTx.text = if (online) Fmt.bytes(peer.txBytes) else "—"
        binding.tvRx.text = if (online) Fmt.bytes(peer.rxBytes) else "—"

        // 加密
        if (!online) {
            binding.tvEnc.text = "—"
            binding.tvEnc.setTextColor(cText)
        } else {
            val enc: String
            val encColor: Int
            when (peer.keyEqual) {
                1 -> {
                    enc = "双方加密"
                    encColor = cGreen
                }
                2 -> {
                    enc = "双方未加密"
                    encColor = cAmber
                }
                3 -> {
                    enc = "己方加密，对方未加密"
                    encColor = cAmber
                }
                4 -> {
                    enc = "己方未加密，对方加密"
                    encColor = cAmber
                }
                5 -> {
                    enc = "密钥不一致"
                    encColor = cRed
                }
                else -> {
                    enc = "—"
                    encColor = cText
                }
            }
            binding.tvEnc.text = enc
            binding.tvEnc.setTextColor(encColor)
        }

        // 对端 NAT（异步查询）
        if (!online) {
            natRequested = false
            natInfo = null
        } else if (!natRequested || lastNatIp != ip) {
            natRequested = true
            lastNatIp = ip
            controller.getPeerNatInfo(ip) { info ->
                if (isFinishing || isDestroyed) return@getPeerNatInfo
                natInfo = info
                fillNat(info, true, cText, cText2)
            }
        }
        fillNat(natInfo, online, cText, cText2)

        // 广播子网
        fillSubnets(peer, online, cText2)
    }

    private fun fillNat(info: NatInfo?, online: Boolean, cText: Int, cText2: Int) {
        if (!online || info == null) {
            binding.tvNatType.text = "—"
            binding.tvNatType.setTextColor(cText)
            binding.tvNatIps.text = "—"
            binding.tvNatIps.setTextColor(cText)
            binding.tvNatIpv6.text = "—"
            binding.tvNatIpv6.setTextColor(cText)
            return
        }
        binding.tvNatType.text = info.natType.ifBlank { "未知" }
        binding.tvNatType.setTextColor(cText)
        binding.tvNatIps.text = if (info.publicIps.isEmpty()) "—" else info.publicIps.joinToString("\n")
        binding.tvNatIps.setTextColor(cText)
        binding.tvNatIpv6.text = info.ipv6?.takeIf { it.isNotBlank() } ?: "—"
        binding.tvNatIpv6.setTextColor(cText)
    }

    private fun fillSubnets(peer: PeerItem, online: Boolean, cText2: Int) {
        val box = binding.boxSubnets
        box.removeAllViews()
        if (online && peer.advertisedSubnets.isNotEmpty()) {
            for (s in peer.advertisedSubnets) {
                val tv = TextView(this)
                tv.text = s
                tv.typeface = Typeface.MONOSPACE
                tv.textSize = 12.5f
                tv.setTextColor(cText2)
                tv.setPadding(dp(14), dp(5), dp(14), dp(5))
                tv.setOnLongClickListener {
                    Ui.copy(this, "广播子网", s, "已复制广播子网：$s")
                    true
                }
                box.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
        } else {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(14), dp(9), dp(14), dp(9))
            val k = TextView(this)
            k.text = "广播子网"
            k.textSize = 13f
            k.setTextColor(cText2)
            row.addView(k, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            val v = TextView(this)
            v.text = "无"
            v.textSize = 13f
            v.typeface = Typeface.DEFAULT_BOLD
            v.gravity = Gravity.END
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginStart = dp(14)
            row.addView(v, lp)
            box.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }
}