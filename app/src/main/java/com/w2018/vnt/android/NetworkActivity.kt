package com.w2018.vnt.android

import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.w2018.vnt.android.core.Ui
import com.w2018.vnt.android.core.VntController
import com.w2018.vnt.android.core.dp
import com.w2018.vnt.android.databinding.ActivityNetworkBinding
import com.w2018.vnt.android.model.VntSnapshot

/** NAT 与监听地址页：虚拟网络 / 本机 NAT / P2P 隧道监听地址 */
class NetworkActivity : AppCompatActivity(), VntController.Listener {

    private lateinit var binding: ActivityNetworkBinding
    private lateinit var controller: VntController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityNetworkBinding.inflate(layoutInflater)
        setContentView(binding.root)
        controller = VntController.get(this)
        binding.btnBack.setOnClickListener { finish() }

        // 长按复制本机节点 IP 信息（含 IPv6），不新增按钮
        bindCopy(binding.tvNetIp, "虚拟 IP") { "已复制 IP：$it" }
        bindCopy(binding.tvGateway, "网关") { "已复制网关：$it" }
        bindCopy(binding.tvBroadcast, "广播地址") { "已复制广播地址：$it" }
        bindCopy(binding.tvIpv6, "IPv6") { "已复制 IPv6：$it" }
        bindCopy(binding.tvNatIps, "公网 IP") { "已复制公网 IP" }
        bindCopy(binding.tvNatIpv6, "IPv6") { "已复制 IPv6：$it" }
    }

    private fun bindCopy(view: TextView, label: String, toastMsg: (String) -> String) {
        view.setOnLongClickListener {
            val v = view.text?.toString()?.trim() ?: ""
            if (v.isNotBlank() && v != "—") Ui.copy(this, label, v, toastMsg(v))
            true
        }
    }

    override fun onStart() {
        super.onStart()
        controller.addListener(this)
        controller.bind()
        render(controller.snapshot)
    }

    override fun onStop() {
        controller.removeListener(this)
        controller.unbind()
        super.onStop()
    }

    override fun onSnapshot(snapshot: VntSnapshot) {
        render(snapshot)
    }

    private fun render(snap: VntSnapshot) {
        if (snap.status != VntSnapshot.STATUS_RUNNING) {
            binding.contentBox.visibility = View.GONE
            binding.empty.root.visibility = View.VISIBLE
            binding.empty.ivEmpty.setImageResource(R.drawable.ic_globe)
            binding.empty.tvEmptyTitle.text = "未启动组网"
            binding.empty.tvEmptySub.text = "启动后显示虚拟网络信息、本机 NAT 类型与隧道监听地址"
            binding.empty.tvEmptySub.visibility = View.VISIBLE
            return
        }
        binding.empty.root.visibility = View.GONE
        binding.contentBox.visibility = View.VISIBLE

        // 虚拟网络
        binding.tvNetIp.text = if (snap.ip.isBlank()) "—" else "${snap.ip}/${snap.prefixLen}"
        binding.tvGateway.text = snap.gateway.ifBlank { "—" }
        binding.tvBroadcast.text = broadcastOf(snap.ip, snap.prefixLen)
        binding.tvIpv6.text = snap.virtualIpv6.ifBlank { "—" }
        binding.tvMtu.text = snap.mtu.toString()

        // 本机 NAT
        binding.tvNatType.text = snap.natType?.takeIf { it.isNotBlank() } ?: "—"
        binding.tvNatIps.text = if (snap.publicIps.isEmpty()) "—" else snap.publicIps.joinToString("\n")
        binding.tvNatIpv6.text = snap.natIpv6?.takeIf { it.isNotBlank() } ?: "—"

        // P2P 隧道监听地址
        val box = binding.boxListen
        box.removeAllViews()
        val cText2 = Ui.color(this, R.color.text2)
        if (snap.listenAddresses.isEmpty()) {
            addListenRow(box, "—", cText2)
        } else {
            snap.listenAddresses.forEach { addListenRow(box, it, cText2) }
        }
    }

    private fun addListenRow(box: LinearLayout, text: String, color: Int) {
        val tv = TextView(this)
        tv.text = text
        tv.typeface = Typeface.MONOSPACE
        tv.textSize = 12.5f
        tv.setTextColor(color)
        tv.setPadding(dp(14), dp(6), dp(14), dp(6))
        tv.setOnLongClickListener {
            val v = tv.text?.toString()?.trim() ?: ""
            if (v.isNotBlank() && v != "—") Ui.copy(this, "监听地址", v, "已复制监听地址：$v")
            true
        }
        box.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    /** 由虚拟 IP + 前缀长度计算广播地址： (ip & mask) | ~mask */
    private fun broadcastOf(ip: String, prefix: Int): String {
        val parts = ip.split(".")
        if (parts.size != 4) return "—"
        var addr = 0L
        for (p in parts) {
            val v = p.toIntOrNull() ?: return "—"
            if (v !in 0..255) return "—"
            addr = (addr shl 8) or v.toLong()
        }
        val p = prefix.coerceIn(0, 32)
        val hostBits = 32 - p
        val hostMask = if (hostBits == 0) 0L else ((1L shl hostBits) - 1)
        val mask = 0xFFFFFFFFL xor hostMask
        val bcast = ((addr and mask) or hostMask) and 0xFFFFFFFFL
        return "${(bcast shr 24) and 255}.${(bcast shr 16) and 255}.${(bcast shr 8) and 255}.${bcast and 255}"
    }
}