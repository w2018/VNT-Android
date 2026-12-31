package com.w2018.vnt.android

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.w2018.vnt.android.core.Fmt
import com.w2018.vnt.android.core.PeerPingStore
import com.w2018.vnt.android.core.Ui
import com.w2018.vnt.android.core.VntController
import com.w2018.vnt.android.core.dp
import com.w2018.vnt.android.data.TrafficStore
import com.w2018.vnt.android.databinding.ActivityTrafficStatsBinding
import com.w2018.vnt.android.databinding.DialogConfirmBinding
import com.w2018.vnt.android.model.PeerItem
import com.w2018.vnt.android.model.VntSnapshot
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 流量统计页：实时网速曲线（1m / 15m / 1h，点按看数值）、本次连接、今日与累计 + 近 7 天柱状图、
 * 按节点（点按展开明细）、按链路（P2P/中继、TCP/UDP 占比）、按应用（v1 归入「其他」）
 */
class TrafficStatsActivity : AppCompatActivity(), VntController.Listener, PeerPingStore.Listener {

    private lateinit var binding: ActivityTrafficStatsBinding
    private lateinit var controller: VntController
    private lateinit var pingStore: PeerPingStore
    private lateinit var traffic: TrafficStore

    private var range = "1m"
    private var selectedDay: Int? = null
    private var expandedNode: String? = null
    private var lastSnap: VntSnapshot = VntSnapshot()

    private val ticker = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (_binding == null) return
            val now = System.currentTimeMillis()
            if (lastSnap.status == VntSnapshot.STATUS_RUNNING) refreshSession(now)
            refreshToday(now)
            ticker.postDelayed(this, REFRESH_INTERVAL_MS)
        }
    }

    private var _binding: ActivityTrafficStatsBinding? = null
    private val b: ActivityTrafficStatsBinding get() = _binding!!

    companion object {
        private const val REFRESH_INTERVAL_MS = 2000L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivityTrafficStatsBinding.inflate(layoutInflater)
        _binding = binding
        setContentView(binding.root)

        controller = VntController.get(this)
        pingStore = PeerPingStore.get(this)
        traffic = TrafficStore.get(this)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnReset.setOnClickListener { showResetDialog() }

        binding.seg1m.setOnClickListener { setRange("1m") }
        binding.seg15m.setOnClickListener { setRange("15m") }
        binding.seg1h.setOnClickListener { setRange("1h") }

        binding.chart.onUnitChanged = { unit ->
            if (_binding != null) b.tvUnitHint.text = "单位 $unit · 点按曲线看数值"
        }
        binding.weekBars.onPick = { i ->
            selectedDay = i
            refreshToday(System.currentTimeMillis())
        }
    }

    override fun onStart() {
        super.onStart()
        controller.addListener(this)
        pingStore.addListener(this)
        controller.bind()
        lastSnap = controller.snapshot
        renderAll(lastSnap)
        pingStore.refreshNow(lastSnap)
        ticker.removeCallbacks(tick)
        ticker.postDelayed(tick, REFRESH_INTERVAL_MS)
    }

    override fun onStop() {
        ticker.removeCallbacks(tick)
        controller.removeListener(this)
        pingStore.removeListener(this)
        controller.unbind()
        super.onStop()
    }

    override fun onDestroy() {
        _binding = null
        super.onDestroy()
    }

    override fun onSnapshot(snapshot: VntSnapshot) {
        lastSnap = snapshot
        if (_binding != null) renderAll(snapshot)
    }

    override fun onPingChanged() {
        if (_binding != null) refreshNodes(lastSnap)
    }

    private fun setRange(r: String) {
        if (range == r) return
        range = r
        b.chart.clearSelection()
        refreshLive()
    }

    // ==================== 总渲染 ====================

    private fun renderAll(snap: VntSnapshot) {
        val binding = _binding ?: return
        val running = snap.status == VntSnapshot.STATUS_RUNNING
        val now = System.currentTimeMillis()

        val vis = if (running) View.VISIBLE else View.GONE
        binding.headLive.visibility = vis
        binding.cardLive.visibility = vis
        binding.headSession.visibility = vis
        binding.cardSession.visibility = vis
        binding.headNodes.visibility = vis
        binding.cardNodes.visibility = vis
        binding.headLinks.visibility = vis
        binding.cardLinks.visibility = vis
        binding.headApps.visibility = vis
        binding.cardApps.visibility = vis
        binding.tvAppsFoot.visibility = vis

        if (running) {
            binding.noticeBox.visibility = View.GONE
            refreshLive()
            refreshSession(now)
            refreshNodes(snap)
            refreshSplits()
        } else {
            binding.noticeBox.visibility = View.VISIBLE
            binding.tvNotice.text = if (snap.status == VntSnapshot.STATUS_STARTING) {
                "正在启动组网… 历史累计仍可查看"
            } else {
                "未启动组网：当前显示历史累计，启动后显示实时网速与本次连接统计"
            }
            if (snap.status == VntSnapshot.STATUS_IDLE || snap.status == VntSnapshot.STATUS_ERROR) {
                traffic.flush()
            }
        }
        refreshToday(now)
    }

    // ==================== 实时网速 ====================

    private fun refreshLive() {
        val binding = _binding ?: return
        binding.tvSpeedRx.text = Fmt.speed(traffic.rateRx)
        binding.tvSpeedTx.text = Fmt.speed(traffic.rateTx)
        binding.tvLiveNote.text = "2s 采样"
        Ui.setSeg(binding.seg1m, range == "1m")
        Ui.setSeg(binding.seg15m, range == "15m")
        Ui.setSeg(binding.seg1h, range == "1h")

        val s = traffic.series(range)
        val labels: Array<String>
        val step: Int
        when (range) {
            "15m" -> {
                labels = arrayOf("15 分钟前", "10 分钟前", "5 分钟前", "现在")
                step = 60
            }
            "1h" -> {
                labels = arrayOf("60 分钟前", "45 分钟前", "30 分钟前", "15 分钟前", "现在")
                step = 60
            }
            else -> {
                labels = arrayOf("60 秒前", "30 秒前", "现在")
                step = 1
            }
        }
        binding.chart.setData(s.rx, s.tx, labels, step)
    }

    // ==================== 本次连接 ====================

    private fun refreshSession(now: Long) {
        val binding = _binding ?: return
        val st = traffic.sessionStats(now)
        binding.tvSessionDur.text = "时长 ${Fmt.dur(st.durationSec)}"
        binding.tvSessRx.text = Fmt.bytes(st.rx)
        binding.tvSessTx.text = Fmt.bytes(st.tx)

        val tot = st.rx + st.tx
        val rxp = if (tot > 0) ((st.rx * 100.0 / tot).roundToInt()).coerceIn(0, 100) else 0
        val txp = if (tot > 0) 100 - rxp else 0
        val lpx = binding.ratioRx.layoutParams as LinearLayout.LayoutParams
        lpx.weight = if (tot > 0) max(1, rxp).toFloat() else 0f
        binding.ratioRx.layoutParams = lpx
        val tpx = binding.ratioTx.layoutParams as LinearLayout.LayoutParams
        tpx.weight = if (tot > 0 && txp > 0) txp.toFloat() else 0f
        binding.ratioTx.layoutParams = tpx
        binding.ratioRx.visibility = if (tot > 0 && rxp > 0) View.VISIBLE else View.GONE
        binding.ratioTx.visibility = if (tot > 0 && txp > 0) View.VISIBLE else View.GONE
        binding.tvRatioRx.text = "下行 $rxp%"
        binding.tvRatioTx.text = "上行 $txp%"

        binding.mvTotal.text = Fmt.bytes(tot)
        binding.mvAvgRx.text = if (st.durationSec > 0) Fmt.speed(st.avgRx) else "—"
        binding.mvAvgTx.text = if (st.durationSec > 0) Fmt.speed(st.avgTx) else "—"
        binding.mvPeakRx.text = if (st.peakRx > 0) Fmt.speed(st.peakRx) else "—"
        binding.mvPeakTx.text = if (st.peakTx > 0) Fmt.speed(st.peakTx) else "—"
        binding.mvSamples.text = "2s · ${st.samples} 次"
    }

    // ==================== 今日与累计 + 近 7 天 ====================

    private fun refreshToday(now: Long) {
        val binding = _binding ?: return
        val cText = Ui.color(this, R.color.text)

        val nowKey = Fmt.dateKey(now)
        val todayRx = if (traffic.todayDate == nowKey) traffic.todayRx else 0L
        val todayTx = if (traffic.todayDate == nowKey) traffic.todayTx else 0L

        binding.tvTodayRx.text = Fmt.bytes(todayRx)
        binding.tvTodayTx.text = Fmt.bytes(todayTx)
        binding.tvTotalRx.text = Fmt.bytes(traffic.totalRx)
        binding.tvTotalTx.text = Fmt.bytes(traffic.totalTx)

        val week = traffic.week(now)
        val sel = (selectedDay ?: 6).coerceIn(0, week.size - 1)
        binding.weekBars.setData(week, sel)
        val d = week[sel]

        val sd = SpannableStringBuilder()
        val a = sd.length
        sd.append("${Fmt.shortDate(d.date)} ${Fmt.weekday(d.date)}")
        sd.setSpan(StyleSpan(Typeface.BOLD), a, sd.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sd.setSpan(ForegroundColorSpan(cText), a, sd.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (sel == week.size - 1) sd.append(" · 今日")
        binding.tvDayDate.text = sd

        val sv = SpannableStringBuilder()
        sv.append("↓ ")
        var s = sv.length
        sv.append(Fmt.bytes(d.rx))
        sv.setSpan(StyleSpan(Typeface.BOLD), s, sv.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sv.setSpan(ForegroundColorSpan(cText), s, sv.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sv.append(" · ↑ ")
        s = sv.length
        sv.append(Fmt.bytes(d.tx))
        sv.setSpan(StyleSpan(Typeface.BOLD), s, sv.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sv.setSpan(ForegroundColorSpan(cText), s, sv.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        binding.tvDayVal.text = sv

        binding.tvAppVal.text = "↓ ${Fmt.bytes(traffic.totalRx)} ↑ ${Fmt.bytes(traffic.totalTx)} · 100%"
    }

    // ==================== 按节点 ====================

    private fun refreshNodes(snap: VntSnapshot) {
        val binding = _binding ?: return
        val cText = Ui.color(this, R.color.text)
        val cText2 = Ui.color(this, R.color.text2)
        val cText3 = Ui.color(this, R.color.text3)
        val cLine = Ui.color(this, R.color.line)

        val online = snap.peers.filter { it.online && !it.isSelf }.sortedByDescending { it.txBytes + it.rxBytes }
        binding.tvNodeNote.text = "在线 ${online.size} 个 · 点按展开明细"
        binding.boxNodes.removeAllViews()

        if (online.isEmpty()) {
            val tv = TextView(this)
            tv.text = "暂无在线节点"
            tv.textSize = 12f
            tv.setTextColor(cText3)
            tv.setPadding(0, dp(12), 0, dp(12))
            binding.boxNodes.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            return
        }

        var sumTot = 0L
        for (p in online) sumTot += p.txBytes + p.rxBytes
        if (sumTot <= 0L) sumTot = 1L
        val maxTot = max(1L, online[0].txBytes + online[0].rxBytes)
        val maxNameW = (resources.displayMetrics.widthPixels * 0.42f).toInt()

        val rippleTv = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, rippleTv, true)

        online.forEachIndexed { idx, p ->
            val tot = p.txBytes + p.rxBytes
            val share = ((tot * 100.0) / sumTot).roundToInt()
            val w = max(4, ((tot * 100.0) / maxTot).roundToInt()).coerceAtMost(100)
            val open = expandedNode == p.ip
            val proto = p.routeProtocol?.lowercase(Locale.US) ?: ""
            val mode = if (p.direct) (if (proto == "udp") "UDP 直连" else "TCP 直连") else "服务器中继"

            val row = LinearLayout(this)
            row.orientation = LinearLayout.VERTICAL
            row.setPadding(0, dp(9), 0, dp(10))
            row.isClickable = true
            if (rippleTv.resourceId != 0) row.setBackgroundResource(rippleTv.resourceId)
            if (idx == 0) row.setPadding(0, dp(6), 0, dp(10))
            row.setOnClickListener {
                expandedNode = if (expandedNode == p.ip) null else p.ip
                refreshNodes(lastSnap)
            }

            if (idx > 0) {
                val div = View(this)
                div.setBackgroundColor(cLine)
                binding.boxNodes.addView(div, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
            }

            // 顶行：名称 + IP + ↓rx ↑tx
            val top = LinearLayout(this)
            top.orientation = LinearLayout.HORIZONTAL
            top.gravity = Gravity.CENTER_VERTICAL

            val name = TextView(this)
            name.text = p.name.ifBlank { p.ip }
            name.textSize = 13f
            name.setTextColor(cText)
            name.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            name.maxLines = 1
            name.ellipsize = android.text.TextUtils.TruncateAt.END
            name.maxWidth = maxNameW
            top.addView(name, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

            val ipTv = TextView(this)
            ipTv.text = p.ip
            ipTv.typeface = Typeface.MONOSPACE
            ipTv.textSize = 10.5f
            ipTv.setTextColor(cText3)
            ipTv.maxLines = 1
            val ipLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            ipLp.marginStart = dp(7)
            top.addView(ipTv, ipLp)

            val valTv = TextView(this)
            val sb = SpannableStringBuilder()
            val k0 = sb.length
            sb.append("↓ ")
            sb.setSpan(ForegroundColorSpan(cText3), k0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            var k1 = sb.length
            sb.append(Fmt.bytes(p.rxBytes))
            sb.setSpan(StyleSpan(Typeface.BOLD), k1, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(cText2), k1, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            k1 = sb.length
            sb.append(" ↑ ")
            sb.setSpan(ForegroundColorSpan(cText3), k1, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            k1 = sb.length
            sb.append(Fmt.bytes(p.txBytes))
            sb.setSpan(StyleSpan(Typeface.BOLD), k1, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(cText2), k1, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            valTv.text = sb
            valTv.textSize = 11.5f
            valTv.maxLines = 1
            val vlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            vlp.weight = 1f
            vlp.gravity = Gravity.END
            vlp.marginStart = dp(8)
            top.addView(valTv, vlp)

            row.addView(top, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

            // 比例条：weightSum 100
            val line = LinearLayout(this)
            line.orientation = LinearLayout.HORIZONTAL
            line.weightSum = 100f
            line.setBackgroundResource(R.drawable.bg_track_round3)
            val llp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(6))
            llp.topMargin = dp(7)
            if (tot > 0L) {
                val fill = View(this)
                fill.setBackgroundResource(R.drawable.bg_bar_round3)
                fill.backgroundTintList = ColorStateList.valueOf(Ui.color(this, R.color.accent))
                line.addView(fill, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, w.toFloat()))
                val rest = View(this)
                line.addView(rest, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, (100 - w).toFloat()))
            }
            row.addView(line, llp)

            // 展开明细
            if (open) {
                val d2 = View(this)
                d2.setBackgroundColor(cLine)
                val dlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                dlp.topMargin = dp(8)
                row.addView(d2, dlp)

                val more = SpannableStringBuilder()
                fun appendPlain(t: String) {
                    more.append(t)
                }
                fun appendBold(t: String) {
                    val st = more.length
                    more.append(t)
                    more.setSpan(StyleSpan(Typeface.BOLD), st, more.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    more.setSpan(ForegroundColorSpan(cText), st, more.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                appendPlain("占节点流量 ")
                appendBold("$share%")
                appendPlain("  ·  $mode  ·  RTT ")
                appendBold(pingStore.latencyText(p))
                appendPlain("  ·  丢包 ")
                appendBold(String.format(Locale.US, "%.1f%%", p.lossRate))

                val moreTv = TextView(this)
                moreTv.text = more
                moreTv.textSize = 11.5f
                moreTv.setTextColor(cText2)
                moreTv.setLineSpacing(dp(3).toFloat(), 1f)
                val mlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                mlp.topMargin = dp(7)
                row.addView(moreTv, mlp)
            }

            binding.boxNodes.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    // ==================== 按链路 ====================

    private fun refreshSplits() {
        val binding = _binding ?: return
        val ls = traffic.linkStats()
        val cGreenDot = Ui.color(this, R.color.green_dot)
        val cBlue = Ui.color(this, R.color.blue)
        val cAccent = Ui.color(this, R.color.accent)
        val cAmber = Ui.color(this, R.color.amber)

        binding.boxSplits.removeAllViews()
        val direct = ls.directRx + ls.directTx
        val relay = ls.relayRx + ls.relayTx
        addSplit(binding.boxSplits, false, "P2P 直连 / 服务器中继", "直连", direct, "中继", relay, cGreenDot, cBlue)
        val tcp = ls.tcpRx + ls.tcpTx
        val udp = ls.udpRx + ls.udpTx
        addSplit(binding.boxSplits, true, "传输协议", "TCP", tcp, "UDP", udp, cAccent, cAmber)
        // 底部留白（卡内 paddingBottom=4）
        binding.boxSplits.setPadding(0, 0, 0, dp(8))
    }

    private fun addSplit(
        parent: LinearLayout,
        withTopBorder: Boolean,
        title: String,
        n1: String,
        v1: Long,
        n2: String,
        v2: Long,
        c1: Int,
        c2: Int
    ) {
        val cText = Ui.color(this, R.color.text)
        val cText2 = Ui.color(this, R.color.text2)
        val cLine = Ui.color(this, R.color.line)
        val cTrack = Ui.color(this, R.color.seg)

        if (withTopBorder) {
            val div = View(this)
            div.setBackgroundColor(cLine)
            val dlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
            dlp.topMargin = dp(14)
            parent.addView(div, dlp)
        }

        val block = LinearLayout(this)
        block.orientation = LinearLayout.VERTICAL
        val blp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        if (withTopBorder) blp.topMargin = dp(14)
        block.layoutParams = blp

        val tot = v1 + v2
        val p1 = if (tot > 0) ((v1 * 100.0) / tot).roundToInt().coerceIn(0, 100) else 0
        val p2 = if (tot > 0) 100 - p1 else 0
        val w1 = if (tot > 0) v1 * 100.0 / tot else 0.0
        val w2 = if (tot > 0) v2 * 100.0 / tot else 0.0

        // 标题行
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL

        val titleTv = TextView(this)
        titleTv.text = title
        titleTv.textSize = 12f
        titleTv.setTextColor(cText2)
        titleTv.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        val tlp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        head.addView(titleTv, tlp)

        val valTv = TextView(this)
        val sb = SpannableStringBuilder()
        sb.append("$n1 ")
        var s = sb.length
        sb.append("$p1%")
        sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(ForegroundColorSpan(cText), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append(" · $n2 ")
        s = sb.length
        sb.append("$p2%")
        sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(ForegroundColorSpan(cText), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        valTv.text = sb
        valTv.textSize = 12f
        valTv.setTextColor(cText2)
        val vvLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        vvLp.marginStart = dp(8)
        head.addView(valTv, vvLp)
        block.addView(head, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 比例条
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.weightSum = 100f
        bar.setBackgroundResource(R.drawable.bg_split_track)
        bar.backgroundTintList = ColorStateList.valueOf(cTrack)
        val blp2 = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(10))
        blp2.topMargin = dp(7)
        if (w1 > 0.0) {
            val i1 = View(this)
            i1.setBackgroundResource(R.drawable.bg_bar_round5)
            i1.backgroundTintList = ColorStateList.valueOf(c1)
            bar.addView(i1, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, w1.toFloat()))
        }
        if (w2 > 0.0) {
            val i2 = View(this)
            i2.setBackgroundResource(R.drawable.bg_bar_round5)
            i2.backgroundTintList = ColorStateList.valueOf(c2)
            val lp2 = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, w2.toFloat())
            if (w1 > 0.0) lp2.marginStart = dp(2)
            bar.addView(i2, lp2)
        }
        block.addView(bar, blp2)

        // 图例行
        val legend = LinearLayout(this)
        legend.orientation = LinearLayout.HORIZONTAL
        legend.gravity = Gravity.CENTER_VERTICAL
        val llp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        llp.topMargin = dp(7)

        fun legendItem(name: String, value: Long, color: Int) {
            val dot = View(this)
            dot.setBackgroundResource(R.drawable.bg_dot)
            dot.backgroundTintList = ColorStateList.valueOf(color)
            legend.addView(dot, LinearLayout.LayoutParams(dp(7), dp(7)))
            val tv = TextView(this)
            tv.text = "$name ${Fmt.bytes(value)}"
            tv.textSize = 11f
            tv.setTextColor(cText2)
            tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.marginStart = dp(4)
            legend.addView(tv, lp)
        }
        legendItem(n1, v1, c1)
        val spacer = View(this)
        legend.addView(spacer, LinearLayout.LayoutParams(dp(14), 1))
        legendItem(n2, v2, c2)
        block.addView(legend, llp)

        parent.addView(block)
    }

    // ==================== 重置确认 ====================

    private fun showResetDialog() {
        val dialog = Dialog(this, R.style.Theme_VNT_Dialog)
        val db = DialogConfirmBinding.inflate(layoutInflater)
        dialog.setContentView(db.root)
        db.tvDialogTitle.text = "重置流量统计？"
        db.tvDialogMsg.text = "将清空累计、今日、近 7 天、按节点与按链路统计；本次连接与实时网速不受影响。"
        db.tvDialogCancel.setOnClickListener { dialog.dismiss() }
        db.tvDialogConfirm.setOnClickListener {
            traffic.resetStats()
            selectedDay = null
            expandedNode = null
            Ui.toast(this, "流量统计已重置")
            dialog.dismiss()
            if (_binding != null) renderAll(lastSnap)
        }
        dialog.setOnShowListener {
            dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.88f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }
}