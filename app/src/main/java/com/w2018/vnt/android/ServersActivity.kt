package com.w2018.vnt.android

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.w2018.vnt.android.core.Ui
import com.w2018.vnt.android.core.VntController
import com.w2018.vnt.android.core.dp
import com.w2018.vnt.android.databinding.ActivityServersBinding
import com.w2018.vnt.android.model.ServerItem
import com.w2018.vnt.android.model.VntSnapshot

/** 服务器列表页：连接状态 / 地址 / RTT / 服务端版本 / data_version */
class ServersActivity : AppCompatActivity(), VntController.Listener {

    private lateinit var binding: ActivityServersBinding
    private lateinit var controller: VntController
    private var lastSig: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityServersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        controller = VntController.get(this)
        binding.btnBack.setOnClickListener { finish() }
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
        val running = snap.status == VntSnapshot.STATUS_RUNNING
        if (!running) {
            if (lastSig == "idle") return
            lastSig = "idle"
            binding.boxServers.removeAllViews()
            binding.boxServers.visibility = View.GONE
            binding.empty.root.visibility = View.VISIBLE
            binding.empty.ivEmpty.setImageResource(R.drawable.ic_server)
            binding.empty.tvEmptyTitle.text = "未启动组网"
            binding.empty.tvEmptySub.text = "启动后显示服务器连接状态、RTT 与版本"
            binding.empty.tvEmptySub.visibility = View.VISIBLE
            return
        }

        val sig = "run|" + snap.servers.joinToString("|") { "${it.serverId}/${it.serverAddr}/${it.connected}/${it.rtt}/${it.serverVersion}/${it.dataVersion}" }
        if (sig == lastSig) return
        lastSig = sig
        if (snap.servers.isEmpty()) {
            binding.boxServers.removeAllViews()
            binding.boxServers.visibility = View.GONE
            binding.empty.root.visibility = View.VISIBLE
            binding.empty.ivEmpty.setImageResource(R.drawable.ic_server)
            binding.empty.tvEmptyTitle.text = "暂无服务器"
            binding.empty.tvEmptySub.text = "当前配置未包含可用的服务器"
            binding.empty.tvEmptySub.visibility = View.VISIBLE
            return
        }
        binding.empty.root.visibility = View.GONE
        binding.boxServers.visibility = View.VISIBLE
        buildServers(snap)
    }

    private fun buildServers(snap: VntSnapshot) {
        val cText = Ui.color(this, R.color.text)
        val cText2 = Ui.color(this, R.color.text2)
        val cText3 = Ui.color(this, R.color.text3)
        val cGreen = Ui.color(this, R.color.green)
        val cGreenSoft = Ui.color(this, R.color.green_soft)
        val cGreenDot = Ui.color(this, R.color.green_dot)
        val cSeg = Ui.color(this, R.color.seg)

        binding.boxServers.removeAllViews()
        if (snap.servers.isEmpty()) {
            binding.boxServers.visibility = View.GONE
            binding.empty.root.visibility = View.VISIBLE
            binding.empty.ivEmpty.setImageResource(R.drawable.ic_server)
            binding.empty.tvEmptyTitle.text = "暂无服务器"
            binding.empty.tvEmptySub.text = "当前配置未包含可用的服务器"
            binding.empty.tvEmptySub.visibility = View.VISIBLE
            return
        }

        for (s in snap.servers) {
            val card = LinearLayout(this)
            card.orientation = LinearLayout.VERTICAL
            card.background = getDrawable(R.drawable.bg_card)
            card.setPadding(dp(13), dp(12), dp(13), dp(12))
            val clp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            clp.bottomMargin = dp(9)
            card.layoutParams = clp

            // 顶部：状态点 + 地址 + 徽章
            val top = LinearLayout(this)
            top.orientation = LinearLayout.HORIZONTAL
            top.gravity = Gravity.CENTER_VERTICAL

            val dot = View(this)
            dot.setBackgroundResource(R.drawable.bg_dot)
            dot.backgroundTintList = ColorStateList.valueOf(if (s.connected) cGreenDot else cText3)
            top.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)))

            val addr = TextView(this)
            addr.text = s.serverAddr
            addr.typeface = Typeface.MONOSPACE
            addr.textSize = 13f
            addr.setTextColor(cText)
            addr.setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            val alp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            alp.marginStart = dp(7)
            top.addView(addr, alp)

            val badge = TextView(this)
            badge.text = if (s.connected) "已连接" else "未连接"
            badge.textSize = 10.5f
            badge.setTypeface(Typeface.DEFAULT_BOLD)
            badge.setPadding(dp(6), dp(2), dp(6), dp(2))
            badge.setBackgroundResource(R.drawable.bg_rn_tag)
            badge.backgroundTintList = ColorStateList.valueOf(if (s.connected) cGreenSoft else cSeg)
            badge.setTextColor(if (s.connected) cGreen else cText2)
            val blp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            blp.marginStart = dp(7)
            top.addView(badge, blp)

            card.addView(top)

            // meta 行：RTT / 服务端版本 / data_version
            val meta = TextView(this)
            meta.textSize = 11.5f
            meta.setLineSpacing(dp(3).toFloat(), 1f)
            val sb = SpannableStringBuilder()
            fun appendKv(key: String, value: String) {
                if (sb.isNotEmpty()) sb.append("   ")
                val ks = sb.length
                sb.append(key).append(" ")
                sb.setSpan(ForegroundColorSpan(cText3), ks, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val vs = sb.length
                sb.append(value)
                sb.setSpan(ForegroundColorSpan(cText2), vs, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(StyleSpan(Typeface.BOLD), vs, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            appendKv("RTT", if (s.rtt != null) "${s.rtt} ms" else "—")
            appendKv("服务端版本", s.serverVersion?.takeIf { it.isNotBlank() } ?: "—")
            appendKv("data_version", s.dataVersion.toString())
            meta.text = sb
            val mlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            mlp.topMargin = dp(8)
            card.addView(meta, mlp)

            binding.boxServers.addView(card)
        }
    }
}