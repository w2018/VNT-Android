package com.w2018.vnt.android

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.w2018.vnt.android.core.PeerPingStore
import com.w2018.vnt.android.core.Ui
import com.w2018.vnt.android.core.VntController
import com.w2018.vnt.android.core.dp
import com.w2018.vnt.android.databinding.ActivityRoutesBinding
import com.w2018.vnt.android.model.VntSnapshot
import java.util.Locale

/** 路由表页：目标节点 → 路由线路（协议 / 直连或中继 / metric / RTT / routeKey） */
class RoutesActivity : AppCompatActivity(), VntController.Listener, PeerPingStore.Listener {

    private lateinit var binding: ActivityRoutesBinding
    private lateinit var controller: VntController
    private lateinit var pingStore: PeerPingStore
    private var lastSig: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRoutesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        controller = VntController.get(this)
        pingStore = PeerPingStore.get(this)
        binding.btnBack.setOnClickListener { finish() }
    }

    override fun onStart() {
        super.onStart()
        controller.addListener(this)
        pingStore.addListener(this)
        controller.bind()
        render(controller.snapshot)
        controller.refresh()
    }

    override fun onResume() {
        super.onResume()
        render(controller.snapshot)
        controller.refresh()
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
        val running = snap.status == VntSnapshot.STATUS_RUNNING
        renderSelf(snap, running)
        if (!running) {
            if (lastSig == "idle") return
            lastSig = "idle"
            binding.boxRoutes.removeAllViews()
            binding.boxRoutes.visibility = View.GONE
            binding.empty.root.visibility = View.VISIBLE
            binding.empty.ivEmpty.setImageResource(R.drawable.ic_route)
            binding.empty.tvEmptyTitle.text = "未启动组网"
            binding.empty.tvEmptySub.text = "启动后显示路由表（目标节点 → 路由线路）"
            binding.empty.tvEmptySub.visibility = View.VISIBLE
            return
        }

        val pingSig = snap.routes.joinToString(",") { r -> r.ip + "=" + pingStore.signature(r.ip) }
        val sig = "run|" + snap.routes.joinToString("|") { r -> r.ip + ":" + r.routes.joinToString(",") { "${it.protocol}/${it.metric}/${it.rtt}/${it.routeKey}" } } + "|" + pingSig
        if (sig == lastSig) return
        lastSig = sig
        if (snap.routes.isEmpty()) {
            binding.boxRoutes.removeAllViews()
            binding.boxRoutes.visibility = View.GONE
            binding.empty.root.visibility = View.VISIBLE
            binding.empty.ivEmpty.setImageResource(R.drawable.ic_route)
            binding.empty.tvEmptyTitle.text = "暂无路由"
            binding.empty.tvEmptySub.text = "当前还没有可用的路由线路"
            binding.empty.tvEmptySub.visibility = View.VISIBLE
            return
        }
        binding.empty.root.visibility = View.GONE
        binding.boxRoutes.visibility = View.VISIBLE
        buildRoutes(snap)
    }

    /** 顶部展示本机标识；路由目标与线路数仍只统计远端节点 */
    private fun renderSelf(snap: VntSnapshot, running: Boolean) {
        if (running && snap.ip.isNotBlank()) {
            binding.tvSelf.visibility = View.VISIBLE
            binding.tvSelf.text = "本机 ${snap.ip}/${snap.prefixLen} · 当前设备\n下方路由目标与线路数只统计其他节点，不含本机"
        } else {
            binding.tvSelf.visibility = View.GONE
        }
    }

    private fun buildRoutes(snap: VntSnapshot) {
        val cText = Ui.color(this, R.color.text)
        val cText2 = Ui.color(this, R.color.text2)
        val cText3 = Ui.color(this, R.color.text3)
        val cGreen = Ui.color(this, R.color.green)
        val cGreenSoft = Ui.color(this, R.color.green_soft)
        val cBlue = Ui.color(this, R.color.blue)
        val cBlueSoft = Ui.color(this, R.color.blue_soft)
        val cSeg = Ui.color(this, R.color.seg)
        val cLine = Ui.color(this, R.color.line)

        binding.boxRoutes.removeAllViews()
        if (snap.routes.isEmpty()) {
            binding.boxRoutes.visibility = View.GONE
            binding.empty.root.visibility = View.VISIBLE
            binding.empty.ivEmpty.setImageResource(R.drawable.ic_route)
            binding.empty.tvEmptyTitle.text = "暂无路由"
            binding.empty.tvEmptySub.text = "当前还没有可用的路由线路"
            binding.empty.tvEmptySub.visibility = View.VISIBLE
            return
        }

        for (r in snap.routes) {
            val card = LinearLayout(this)
            card.orientation = LinearLayout.VERTICAL
            card.background = getDrawable(R.drawable.bg_card)
            card.setPadding(dp(13), dp(11), dp(13), dp(6))
            val clp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            clp.bottomMargin = dp(9)
            card.layoutParams = clp
            card.addView(textView(r.ip, 14f, cText, Typeface.MONOSPACE, bold = true))

            if (r.routes.isEmpty()) {
                val tv = textView("—", 12f, cText3, Typeface.DEFAULT, bold = false)
                tv.setPadding(0, dp(8), 0, dp(8))
                card.addView(tv)
            }

            r.routes.forEachIndexed { idx, rt ->
                val div = View(this)
                div.setBackgroundColor(cLine)
                val dlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                dlp.topMargin = dp(8)
                card.addView(div, dlp)

                // 第一行：协议 tag + 直连/中继 + metric · RTT
                val top = LinearLayout(this)
                top.orientation = LinearLayout.HORIZONTAL
                top.gravity = Gravity.CENTER_VERTICAL
                val tlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                tlp.topMargin = dp(8)
                top.layoutParams = tlp

                val proto = rt.protocol.lowercase(Locale.US)
                val protoText = if (proto.isBlank()) "N/A" else proto.uppercase(Locale.US)
                val tag = TextView(this)
                tag.text = protoText
                tag.textSize = 10f
                tag.typeface = Typeface.DEFAULT_BOLD
                tag.setPadding(dp(5), dp(1), dp(5), dp(1))
                tag.setBackgroundResource(R.drawable.bg_rn_tag)
                when (proto) {
                    "udp" -> {
                        tag.backgroundTintList = ColorStateList.valueOf(cGreenSoft)
                        tag.setTextColor(cGreen)
                    }
                    "tcp" -> {
                        tag.backgroundTintList = ColorStateList.valueOf(cBlueSoft)
                        tag.setTextColor(cBlue)
                    }
                    else -> {
                        tag.backgroundTintList = ColorStateList.valueOf(cSeg)
                        tag.setTextColor(cText2)
                    }
                }
                top.addView(tag, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

                val direct = rt.metric == 1
                val mode = textView(if (direct) "直连" else "中继", 11.5f, if (direct) cGreen else cBlue, Typeface.DEFAULT, bold = true)
                val mlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                mlp.marginStart = dp(6)
                top.addView(mode, mlp)

                val latencyText = pingStore.latencyTextForIp(r.ip, rt.rtt)
                val meta = textView("metric ${rt.metric} · $latencyText", 11.5f, cText2, Typeface.DEFAULT, bold = false)
                val metlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                metlp.weight = 1f
                metlp.gravity = Gravity.END
                top.addView(meta, metlp)

                card.addView(top)

                // 第二行：routeKey
                val key = textView(rt.routeKey, 11f, cText3, Typeface.MONOSPACE, bold = false)
                key.setLineSpacing(dp(2).toFloat(), 1f)
                val klp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                klp.topMargin = dp(4)
                klp.bottomMargin = dp(6)
                card.addView(key, klp)
            }
            binding.boxRoutes.addView(card)
        }
    }

    private fun textView(text: String, size: Float, color: Int, tf: Typeface, bold: Boolean): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = size
        tv.setTextColor(color)
        tv.typeface = if (bold) Typeface.create(tf, Typeface.BOLD) else tf
        return tv
    }
}