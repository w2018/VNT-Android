package com.w2018.vnt.android.ui

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.w2018.vnt.android.R
import com.w2018.vnt.android.core.Fmt
import com.w2018.vnt.android.core.PeerPingStore
import com.w2018.vnt.android.core.Ui
import com.w2018.vnt.android.databinding.ItemPeerBinding
import com.w2018.vnt.android.model.PeerItem
import java.util.Locale

class PeerAdapter(private val onClick: (PeerItem) -> Unit) : RecyclerView.Adapter<PeerAdapter.VH>() {

    private var items: List<PeerItem> = emptyList()

    fun submit(list: List<PeerItem>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(val b: ItemPeerBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemPeerBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val b = holder.b
        val p = items[position]
        val ctx = b.root.context
        val cText2 = Ui.color(ctx, R.color.text2)
        val cText3 = Ui.color(ctx, R.color.text3)
        val cAccent = Ui.color(ctx, R.color.accent)
        val cGreen = Ui.color(ctx, R.color.green)
        val cGreenDot = Ui.color(ctx, R.color.green_dot)
        val cBlue = Ui.color(ctx, R.color.blue)
        val cAmber = Ui.color(ctx, R.color.amber)
        val cRed = Ui.color(ctx, R.color.red)

        b.tvAvatar.text = p.name.ifBlank { if (p.isSelf) "本" else "?" }.substring(0, 1)
        b.tvName.text = p.name.ifBlank { if (p.isSelf) "本机" else "未知设备" }

        if (p.isSelf) {
            b.tvTag.text = "本机"
            b.tvTag.setBackgroundResource(R.drawable.bg_pill_amber)
            b.tvTag.setTextColor(cAmber)

            b.viewStatusDot.backgroundTintList = ColorStateList.valueOf(cGreenDot)
            b.tvStatus.text = "在线"
            b.tvStatus.setTextColor(cGreen)
            b.root.alpha = 1f

            val sb = SpannableStringBuilder()
            val ipStart = sb.length
            sb.append(p.ip)
            sb.setSpan(TypefaceSpan("monospace"), ipStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append(" · ")
            val modeStart = sb.length
            sb.append("本机")
            sb.setSpan(ForegroundColorSpan(cAccent), modeStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(StyleSpan(Typeface.BOLD), modeStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            b.tvRow2.text = sb
            b.tvRow2.setOnClickListener { onClick(p) }
            b.tvRow2.setOnLongClickListener {
                if (p.ip.isNotBlank()) {
                    Ui.copy(ctx, "节点 IP", p.ip, "已复制 IP：${p.ip}")
                }
                true
            }

            b.tvRow3.text = "当前设备"
            b.ivLock.visibility = View.GONE
            b.root.setOnClickListener { onClick(p) }
            return
        }

        val type = p.clientType.ifBlank { "?" }
        b.tvTag.text = type
        if (type.equals("VNT", ignoreCase = true)) {
            b.tvTag.setBackgroundResource(R.drawable.bg_pill_accent)
            b.tvTag.setTextColor(cAccent)
        } else {
            b.tvTag.setBackgroundResource(R.drawable.bg_tag)
            b.tvTag.setTextColor(cText2)
        }

        b.viewStatusDot.backgroundTintList = ColorStateList.valueOf(if (p.online) cGreenDot else cText3)
        b.tvStatus.text = if (p.online) "在线" else "离线"
        b.tvStatus.setTextColor(if (p.online) cGreen else cText3)
        b.root.alpha = if (p.online) 1f else 0.62f

        // 第二行：IP · 连接方式 · RTT
        val proto = p.routeProtocol?.lowercase(Locale.US) ?: ""
        val mode: String
        val modeColor: Int
        if (!p.online) {
            mode = "离线"
            modeColor = cText3
        } else if (p.direct) {
            mode = if (proto == "udp") "UDP 直连" else "TCP 直连"
            modeColor = cGreen
        } else {
            mode = "服务器中继"
            modeColor = cBlue
        }
        val sb = SpannableStringBuilder()
        val ipStart = sb.length
        sb.append(p.ip)
        sb.setSpan(TypefaceSpan("monospace"), ipStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append(" · ")
        val modeStart = sb.length
        sb.append(mode)
        sb.setSpan(ForegroundColorSpan(modeColor), modeStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(StyleSpan(Typeface.BOLD), modeStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (p.online) sb.append(" · ${PeerPingStore.get(ctx).latencyText(p)}")
        b.tvRow2.text = sb
        // 长按 IP 行复制节点 IP（不新增按钮）；点击仍进入节点详情
        b.tvRow2.setOnClickListener { onClick(p) }
        b.tvRow2.setOnLongClickListener {
            if (p.ip.isNotBlank()) {
                Ui.copy(ctx, "节点 IP", p.ip, "已复制 IP：${p.ip}")
            }
            true
        }

        // 第三行：丢包 · 流量
        b.tvRow3.text = if (p.online) {
            "丢包 ${String.format(Locale.US, "%.1f", p.lossRate)}% · ↑${Fmt.bytes(p.txBytes)} ↓${Fmt.bytes(p.rxBytes)}"
        } else {
            "当前不在线"
        }

        // 加密状态图标
        if (p.online) {
            b.ivLock.visibility = View.VISIBLE
            when (p.keyEqual) {
                1 -> {
                    b.ivLock.setImageResource(R.drawable.ic_lock)
                    Ui.tint(b.ivLock, cGreen)
                }
                2 -> {
                    b.ivLock.setImageResource(R.drawable.ic_lock)
                    Ui.tint(b.ivLock, cAmber)
                }
                else -> {
                    b.ivLock.setImageResource(R.drawable.ic_alert)
                    Ui.tint(b.ivLock, cRed)
                }
            }
        } else {
            b.ivLock.visibility = View.GONE
        }

        b.root.setOnClickListener { onClick(p) }
    }
}