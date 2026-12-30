package com.w2018.vnt.android

import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.vnt.VntManager
import com.w2018.vnt.android.core.Ui
import com.w2018.vnt.android.core.VntController
import com.w2018.vnt.android.core.dp
import com.w2018.vnt.android.data.ProfileStore
import com.w2018.vnt.android.databinding.ActivityConfigEditorBinding
import com.w2018.vnt.android.databinding.ItemEditorAddBinding
import com.w2018.vnt.android.databinding.ItemEditorAreaBinding
import com.w2018.vnt.android.databinding.ItemEditorBlockBtnBinding
import com.w2018.vnt.android.databinding.ItemEditorChipBinding
import com.w2018.vnt.android.databinding.ItemEditorFieldBinding
import com.w2018.vnt.android.databinding.ItemEditorListBinding
import com.w2018.vnt.android.databinding.ItemEditorPasswordBinding
import com.w2018.vnt.android.databinding.ItemEditorSegBtnBinding
import com.w2018.vnt.android.model.DEFAULT_PUBLIC_SERVER
import com.w2018.vnt.android.model.VntProfile
import com.w2018.vnt.android.model.VntSnapshot
import com.w2018.vnt.android.ui.Confirm
import com.w2018.vnt.android.view.VntSwitch
import org.json.JSONArray
import org.json.JSONObject

/**
 * 配置编辑页：7 个手风琴分组（基础 / 设备 / 传输 / P2P 与 NAT / 路由与转发 / 安全与互通 / 订阅）
 * - 所有输入即时写入 draft（不重建视图，避免输入焦点丢失）；结构变化（展开/收起、列表增删、开关分段）才重建
 * - 随机创建只填充表单不保存；输入历史只回填输入框
 * - 保存并应用：校验 → 保存到 ProfileStore；若为当前配置且组网运行中 → 热重启服务
 */
class ConfigEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ID = "id"

        private const val LIST_SERVERS = "servers"
        private const val LIST_PUNCH = "punch_model"
        private const val LIST_TURN = "turn"
        private const val LIST_UDP_STUN = "udp_stun"
        private const val LIST_TCP_STUN = "tcp_stun"
        private const val LIST_INPUT = "input"
        private const val LIST_OUTPUT = "output"
        private const val LIST_SUBNET = "subnet_mapping"
        private const val LIST_PORT = "port_mapping"

        private val SUB_REGEX = Regex("^vnt2://join/2/.+")
    }

    private inner class Sec(val key: String, val icon: Int, val title: String, val sub: String)

    private val sections = listOf(
        Sec("base", R.drawable.ic_sliders, "基础", "网络编号 · 服务器 · 密码"),
        Sec("device", R.drawable.ic_settings, "设备", "名称 · MTU · 模式"),
        Sec("trans", R.drawable.ic_zap, "传输", "压缩 · FEC · 重传"),
        Sec("p2p", R.drawable.ic_route, "P2P 与 NAT", "打洞 · 中转 · STUN"),
        Sec("route", R.drawable.ic_server, "路由与转发", "入口 · 出口 · 端口映射"),
        Sec("sec", R.drawable.ic_shield, "安全与互通", "证书 · IKEv2 · WireGuard"),
        Sec("sub", R.drawable.ic_link, "订阅", "vnt2://join/2/…")
    )

    private data class SubPreview(
        val revision: String,
        val networkCode: String,
        val deviceId: String,
        val managedIp: String,
        val deviceName: String
    )

    private lateinit var binding: ActivityConfigEditorBinding
    private lateinit var profiles: ProfileStore
    private lateinit var controller: VntController

    private lateinit var draft: VntProfile
    private var isNew = false

    private val openSections = mutableSetOf("base")
    private var certSel = "skip"
    private var fingerprint = ""
    private var showPass = false
    private var subLoading = false
    private var subPreview: SubPreview? = null

    private val histPrefs by lazy { getSharedPreferences("vnt_history", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConfigEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        profiles = ProfileStore.get(this)
        controller = VntController.get(this)

        val id = intent.getStringExtra(EXTRA_ID)
        if (id == null) {
            isNew = true
            draft = VntProfile.newProfile()
            binding.tvSubTitle.text = "新建配置"
        } else {
            val src = profiles.get(id)
            if (src == null) {
                Ui.toast(this, "配置不存在")
                finish()
                return
            }
            isNew = false
            draft = VntProfile.fromJson(src.toJson())
            binding.tvSubTitle.text = "编辑配置"
        }

        val cm = draft.certMode.trim()
        if (cm.startsWith("finger:")) {
            certSel = "finger"
            fingerprint = cm.removePrefix("finger:")
        } else {
            certSel = if (cm == "standard") "standard" else "skip"
        }

        binding.btnBack.setOnClickListener { finish() }
        binding.btnSaveTop.setOnClickListener { saveApply() }
        binding.btnSaveBottom.setOnClickListener { saveApply() }
        binding.btnRandom.setOnClickListener { randomFill() }

        renderEditor()
    }

    // ==================== 渲染 ====================

    private fun renderEditor() {
        val box = binding.boxSections
        val scrollY = binding.scroll.scrollY
        box.removeAllViews()

        val cText = Ui.color(this, R.color.text)
        val cText2 = Ui.color(this, R.color.text2)
        val cText3 = Ui.color(this, R.color.text3)
        val cAccent = Ui.color(this, R.color.accent)

        val rippleTv = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, rippleTv, true)

        for (sec in sections) {
            val isOpen = openSections.contains(sec.key)
            val card = LinearLayout(this)
            card.orientation = LinearLayout.VERTICAL
            card.setBackgroundResource(if (isOpen) R.drawable.bg_card_cur else R.drawable.bg_card)
            val clp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            clp.bottomMargin = dp(9)
            card.layoutParams = clp

            // 分组头
            val head = LinearLayout(this)
            head.orientation = LinearLayout.HORIZONTAL
            head.gravity = Gravity.CENTER_VERTICAL
            head.setPadding(dp(13), dp(12), dp(13), dp(12))
            head.isClickable = true
            if (rippleTv.resourceId != 0) head.setBackgroundResource(rippleTv.resourceId)

            val icBox = FrameLayout(this)
            icBox.setBackgroundResource(R.drawable.bg_icon_box)
            val iv = ImageView(this)
            iv.setImageResource(sec.icon)
            Ui.tint(iv, cAccent)
            icBox.addView(iv, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
            head.addView(icBox, LinearLayout.LayoutParams(dp(32), dp(32)))

            val tt = LinearLayout(this)
            tt.orientation = LinearLayout.VERTICAL
            val title = TextView(this)
            title.text = sec.title
            title.textSize = 14f
            title.setTextColor(cText)
            title.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            val sub = TextView(this)
            sub.text = sec.sub
            sub.textSize = 11.5f
            sub.setTextColor(cText3)
            sub.maxLines = 1
            sub.ellipsize = TextUtils.TruncateAt.END
            tt.addView(title)
            tt.addView(sub)
            val tlp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            tlp.marginStart = dp(10)
            head.addView(tt, tlp)

            val chev = ImageView(this)
            chev.setImageResource(if (isOpen) R.drawable.ic_chev_down else R.drawable.ic_chev_r)
            Ui.tint(chev, cText3)
            head.addView(chev, LinearLayout.LayoutParams(dp(16), dp(16)))

            head.setOnClickListener {
                if (openSections.contains(sec.key)) openSections.remove(sec.key) else openSections.add(sec.key)
                renderEditor()
            }
            card.addView(head)

            if (isOpen) {
                val div = View(this)
                div.setBackgroundColor(Ui.color(this, R.color.line))
                card.addView(div, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))

                val body = LinearLayout(this)
                body.orientation = LinearLayout.VERTICAL
                body.setPadding(dp(13), dp(2), dp(13), dp(14))
                when (sec.key) {
                    "base" -> buildBase(body)
                    "device" -> buildDevice(body)
                    "trans" -> buildTrans(body)
                    "p2p" -> buildP2p(body)
                    "route" -> buildRoute(body)
                    "sec" -> buildSec(body)
                    "sub" -> buildSub(body)
                }
                card.addView(body)
            }
            box.addView(card)
        }

        binding.scroll.post { binding.scroll.scrollTo(0, scrollY) }
    }

    // ==================== 分组内容 ====================

    private fun buildBase(body: LinearLayout) {
        addTextField(body, "配置名称", draft.name, "例如：办公室组网", "仅本地", required = false) { draft.name = it }
        addTextField(body, "网络编号", draft.networkCode, "互通节点必须一致", "-n/--network-code", required = true) { draft.networkCode = it }
        addListField(
            body, "服务器地址", "-s/--server", LIST_SERVERS, "tcp://host:port",
            "支持 tcp:// · quic:// · wss:// · dynamic://，可添加多个", required = true
        )
        addPasswordField(body)
        addTextField(body, "固定虚拟 IP", draft.ip, "留空由服务端分配，如 10.26.0.7/24", "--ip", required = false) { draft.ip = it }
        addHistoryBox(body)
    }

    private fun buildDevice(body: LinearLayout) {
        addTextField(body, "设备名称", draft.deviceName, "其他节点看到的名字", "--device-name / --name", required = false) { draft.deviceName = it }
        addTextField(body, "设备 ID", draft.deviceId, "留空自动生成", "--device-id / --id", required = false) { draft.deviceId = it }
        addTextField(
            body, "MTU", draft.mtu?.toString() ?: "", "默认 1380", "--mtu", required = false,
            inputType = InputType.TYPE_CLASS_NUMBER
        ) { s ->
            val t = s.trim()
            draft.mtu = if (t.isEmpty()) null else t.toIntOrNull()
        }
        addSegRow(
            body, "设备模式", "tun 创建虚拟网卡；no 不创建网卡，仅使用端口映射等能力", "--device-mode",
            listOf("tun" to "tun 虚拟网卡", "no" to "no 无网卡"),
            draft.deviceMode.ifBlank { "tun" }
        ) { draft.deviceMode = it; renderEditor() }
    }

    private fun buildTrans(body: LinearLayout) {
        addSwitchRow(body, "压缩（LZ4）", "文本、日志等可压缩流量节省带宽", "-z/--compress", draft.compress) { draft.compress = it }
        addSwitchRow(body, "FEC 纠错", "发送额外纠错数据，不等待重传即可恢复部分丢包", "--fec", draft.fec) { draft.fec = it }
        addSwitchRow(body, "QUIC 重传", "弱网下通过 QUIC 增强通道重传，降低丢包影响", "--rtx", draft.rtx) { draft.rtx = it }
    }

    private fun buildP2p(body: LinearLayout) {
        addSwitchRow(body, "禁用打洞", "关闭 NAT 探测与 P2P 打洞，流量主要经服务器中继", "--no-punch", draft.noPunch) { draft.noPunch = it }
        addListField(body, "打洞方式规则", "--punch-model", LIST_PUNCH, "10.26.1.0/24,IPv4Tcp,IPv4Udp", "目标 IP/CIDR,IPv4Tcp|IPv4Udp|IPv6Tcp|IPv6Udp", false)
        addListField(body, "中转规则", "--turn", LIST_TURN, "10.26.0.0/24,10.26.0.2", "目标 IP/CIDR,中转节点虚拟 IP", false)
        addListField(body, "UDP STUN", "--udp-stun", LIST_UDP_STUN, "stun.l.google.com:19302", "留空使用内置 STUN 列表", false)
        addListField(body, "TCP STUN", "--tcp-stun", LIST_TCP_STUN, "stun.nextcloud.com:443", "留空使用内置 STUN 列表", false)
    }

    private fun buildRoute(body: LinearLayout) {
        addListField(body, "入口路由", "-i/--input", LIST_INPUT, "192.168.2.0/24,10.26.0.2", "目标 CIDR,出口节点虚拟 IP", false)
        addListField(body, "出口路由", "-o/--output", LIST_OUTPUT, "192.168.1.0/24", "允许本机作为出口转发的真实 CIDR", false)
        addListField(body, "子网映射", "--subnet-mapping", LIST_SUBNET, "192.168.2.0/24,192.168.1.0/24", "映射 CIDR,真实 CIDR（出口端）", false)
        addSwitchRow(body, "自动同步子网", "自动获取并路由其他在线节点上报的出口子网", "--auto-sync-subnet", draft.autoSyncSubnet) { draft.autoSyncSubnet = it }
        addSwitchRow(body, "禁用内置 NAT", "改用系统转发（需系统自行配置 IP 转发）", "--no-nat", draft.noNat) { draft.noNat = it }
        addListField(body, "端口映射", "--port-mapping", LIST_PORT, "tcp://0.0.0.0:81-10.0.0.2-192.168.1.10:80", "协议://本地监听-出口虚拟 IP-最终目标", false)
        addSwitchRow(body, "允许作为映射出口", "允许其他虚拟节点把本机用作端口映射出口", "--allow-mapping", draft.allowMapping) { draft.allowMapping = it }
        addSwitchRow(body, "允许服务端反向代理", "允许接入的 VNT 服务端把 TCP/UDP 流量转发到本机", "--allow-reverse-proxy", draft.allowReverseProxy) { draft.allowReverseProxy = it }
    }

    private fun buildSec(body: LinearLayout) {
        addSegRow(
            body, "服务器证书校验", "TLS 连接服务器时的证书验证方式", "--cert-mode",
            listOf("skip" to "跳过", "standard" to "系统证书", "finger" to "证书指纹"),
            certSel
        ) { certSel = it; renderEditor() }
        if (certSel == "finger") {
            addTextField(body, "证书指纹", fingerprint, "64 位十六进制 SHA-256 指纹", "--cert-mode finger:<指纹>", required = false, mono = true) {
                fingerprint = it
            }
        }
        addSwitchRow(body, "允许 IKEv2 互通", "与同一网络的服务端 IKEv2/IPsec 客户端通信（不经过组网密码加密）", "--allow-ikev2", draft.allowIkev2) { draft.allowIkev2 = it }
        addSwitchRow(body, "允许 WireGuard 互通", "与同一网络的服务端 WireGuard 客户端通信", "--allow-wireguard", draft.allowWireguard) { draft.allowWireguard = it }
    }

    private fun buildSub(body: LinearLayout) {
        val cText2 = Ui.color(this, R.color.text2)
        val cText3 = Ui.color(this, R.color.text3)
        val cText = Ui.color(this, R.color.text)
        val cAccent = Ui.color(this, R.color.accent)
        val cAccentLine = Ui.color(this, R.color.accent_line)

        val ab = ItemEditorAreaBinding.inflate(layoutInflater, body, false)
        ab.tvParam.text = "--sub"
        ab.etArea.hint = "vnt2://join/2/..."
        ab.etArea.setText(draft.subscription)
        ab.etArea.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                draft.subscription = s?.toString() ?: ""
            }
        })
        val alp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        alp.topMargin = dp(12)
        ab.root.layoutParams = alp
        body.addView(ab.root)

        val hint = TextView(this)
        hint.text = "客户端启动时通过链接中的地址验证服务端并获取最新配置；本地已填写的字段优先于订阅值。"
        hint.textSize = 11.5f
        hint.setTextColor(cText3)
        hint.setLineSpacing(dp(2).toFloat(), 1f)
        val hlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        hlp.topMargin = dp(6)
        body.addView(hint, hlp)

        val fb = ItemEditorBlockBtnBinding.inflate(layoutInflater, body, false)
        fb.btnBlock.text = if (subLoading) "正在拉取…" else "拉取订阅配置"
        fb.btnBlock.isEnabled = !subLoading
        fb.btnBlock.alpha = if (subLoading) 0.6f else 1f
        fb.btnBlock.setOnClickListener { fetchSubscription() }
        body.addView(fb.root)

        val pv = subPreview
        if (pv != null) {
            val card = LinearLayout(this)
            card.orientation = LinearLayout.VERTICAL
            card.background = getDrawable(R.drawable.bg_subpv)
            val clp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            clp.topMargin = dp(11)
            card.layoutParams = clp

            val t = TextView(this)
            t.text = "订阅配置 · revision ${pv.revision}"
            t.textSize = 12f
            t.setTextColor(cAccent)
            t.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            t.setPadding(dp(12), dp(7), dp(12), dp(3))
            card.addView(t)

            val rows = listOf(
                Triple("network_code", pv.networkCode, true),
                Triple("device_id", pv.deviceId, true),
                Triple("managed_ip", pv.managedIp, true),
                Triple("device_name", pv.deviceName, false)
            )
            rows.forEachIndexed { idx, (k, v, mono) ->
                if (idx > 0) {
                    val d = View(this)
                    d.setBackgroundColor(cAccentLine)
                    val dlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                    dlp.leftMargin = dp(12)
                    dlp.rightMargin = dp(12)
                    card.addView(d, dlp)
                }
                val row = LinearLayout(this)
                row.orientation = LinearLayout.HORIZONTAL
                row.gravity = Gravity.CENTER_VERTICAL
                row.setPadding(dp(12), dp(6), dp(12), dp(6))
                val key = TextView(this)
                key.text = k
                key.textSize = 12f
                key.setTextColor(cText2)
                row.addView(key, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                val value = TextView(this)
                value.text = v.ifBlank { "—" }
                value.textSize = 12f
                value.setTextColor(cText)
                if (mono) value.typeface = Typeface.MONOSPACE
                value.setTypeface(if (mono) Typeface.MONOSPACE else Typeface.DEFAULT, Typeface.BOLD)
                value.gravity = Gravity.END
                val vlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                vlp.marginStart = dp(10)
                row.addView(value, vlp)
                card.addView(row)
            }
            body.addView(card)
        }
    }

    // ==================== 表单控件 ====================

    private fun sep(container: LinearLayout) {
        if (container.childCount == 0) return
        val div = View(this)
        div.setBackgroundColor(Ui.color(this, R.color.line))
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
        lp.topMargin = dp(12)
        container.addView(div, lp)
    }

    private fun makeParamView(text: String, alignEnd: Boolean = true): TextView {
        val v = TextView(this)
        v.text = text
        v.textSize = 10.5f
        v.setTextColor(Ui.color(this, R.color.text3))
        v.typeface = Typeface.MONOSPACE
        v.gravity = if (alignEnd) Gravity.END else Gravity.START
        v.maxLines = 1
        v.ellipsize = TextUtils.TruncateAt.END
        return v
    }

    private fun addTextField(
        container: LinearLayout,
        label: String,
        value: String,
        placeholder: String,
        param: String,
        required: Boolean,
        mono: Boolean = false,
        inputType: Int = 0,
        onChanged: (String) -> Unit
    ) {
        val fb = ItemEditorFieldBinding.inflate(layoutInflater, container, false)
        fb.tvLabel.text = label
        fb.tvReq.visibility = if (required) View.VISIBLE else View.GONE
        fb.tvParam.text = param
        fb.tvParam.visibility = if (param.isBlank()) View.GONE else View.VISIBLE
        fb.etInput.hint = placeholder
        if (mono) fb.etInput.typeface = Typeface.MONOSPACE
        if (inputType != 0) fb.etInput.inputType = inputType
        fb.etInput.setText(value)
        fb.etInput.setSelection(fb.etInput.text.length)
        fb.etInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                onChanged(s?.toString() ?: "")
            }
        })
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(12)
        fb.root.layoutParams = lp
        container.addView(fb.root)
    }

    private fun addPasswordField(container: LinearLayout) {
        val pb = ItemEditorPasswordBinding.inflate(layoutInflater, container, false)
        pb.tvParam.text = "-p/--password"
        pb.etPass.hint = "留空不启用组网加密"
        pb.etPass.inputType = InputType.TYPE_CLASS_TEXT or if (showPass) {
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        } else {
            InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        pb.etPass.setText(draft.password)
        pb.etPass.setSelection(pb.etPass.text.length)
        pb.etPass.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                draft.password = s?.toString() ?: ""
            }
        })
        pb.btnEye.setImageResource(if (showPass) R.drawable.ic_eye_off else R.drawable.ic_eye)
        pb.btnEye.setOnClickListener {
            showPass = !showPass
            renderEditor()
        }
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(12)
        pb.root.layoutParams = lp
        container.addView(pb.root)
    }

    private fun draftList(key: String): MutableList<String> = when (key) {
        LIST_SERVERS -> draft.servers
        LIST_PUNCH -> draft.punchModelRules
        LIST_TURN -> draft.turnRules
        LIST_UDP_STUN -> draft.udpStun
        LIST_TCP_STUN -> draft.tcpStun
        LIST_INPUT -> draft.inputRoutes
        LIST_OUTPUT -> draft.outputRoutes
        LIST_SUBNET -> draft.subnetMappings
        LIST_PORT -> draft.portMappings
        else -> draft.servers
    }

    private fun addListField(
        container: LinearLayout,
        label: String,
        param: String,
        key: String,
        placeholder: String,
        hint: String,
        required: Boolean
    ) {
        val items = draftList(key)
        val field = LinearLayout(this)
        field.orientation = LinearLayout.VERTICAL

        val labelRow = LinearLayout(this)
        labelRow.orientation = LinearLayout.HORIZONTAL
        labelRow.gravity = Gravity.CENTER_VERTICAL
        val tvLabel = TextView(this)
        tvLabel.text = label
        tvLabel.textSize = 12f
        tvLabel.setTextColor(Ui.color(this, R.color.text2))
        tvLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        labelRow.addView(tvLabel)
        if (required) {
            val req = TextView(this)
            req.text = "*"
            req.textSize = 12f
            req.setTextColor(Ui.color(this, R.color.red))
            req.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            val rlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            rlp.marginStart = dp(2)
            labelRow.addView(req, rlp)
        }
        if (param.isNotBlank()) {
            val p = makeParamView(param)
            val plp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            plp.marginStart = dp(8)
            labelRow.addView(p, plp)
        }
        val llp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        llp.bottomMargin = dp(6)
        field.addView(labelRow, llp)

        for (i in items.indices) {
            val idx = i
            val rb = ItemEditorListBinding.inflate(layoutInflater, field, false)
            rb.etItem.hint = placeholder
            rb.etItem.setText(items[idx])
            rb.etItem.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (idx < items.size) items[idx] = s?.toString() ?: ""
                }
            })
            rb.ivRemove.setOnClickListener {
                if (idx < items.size) {
                    val removing = items[idx]
                    if (removing.isBlank()) {
                        // 空条目无内容，直接移除
                        items.removeAt(idx)
                        renderEditor()
                    } else {
                        val short = if (removing.length > 36) removing.take(36) + "…" else removing
                        Confirm.show(
                            this,
                            "移除该条目？",
                            "将从「$label」中移除：\n$short\n保存后生效，请确认是否继续。",
                            confirmText = "移除",
                            iconRes = R.drawable.ic_x
                        ) {
                            if (idx < items.size && items[idx] == removing) {
                                items.removeAt(idx)
                                renderEditor()
                            }
                        }
                    }
                }
            }
            field.addView(rb.root)
        }

        val ab = ItemEditorAddBinding.inflate(layoutInflater, field, false)
        ab.btnAdd.setOnClickListener {
            items.add("")
            renderEditor()
        }
        field.addView(ab.root)

        if (hint.isNotBlank()) {
            val h = TextView(this)
            h.text = hint
            h.textSize = 11.5f
            h.setTextColor(Ui.color(this, R.color.text3))
            h.setLineSpacing(dp(2).toFloat(), 1f)
            val hlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            hlp.topMargin = dp(6)
            field.addView(h, hlp)
        }

        val flp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        flp.topMargin = dp(12)
        field.layoutParams = flp
        container.addView(field)
    }

    private fun addSwitchRow(
        container: LinearLayout,
        title: String,
        desc: String,
        param: String,
        checked: Boolean,
        onChange: (Boolean) -> Unit
    ) {
        sep(container)
        val cText = Ui.color(this, R.color.text)
        val cText3 = Ui.color(this, R.color.text3)

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        val t = TextView(this)
        t.text = title
        t.textSize = 13.5f
        t.setTextColor(cText)
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        col.addView(t)
        if (desc.isNotBlank()) {
            val d = TextView(this)
            d.text = desc
            d.textSize = 11.5f
            d.setTextColor(cText3)
            d.setLineSpacing(dp(2).toFloat(), 1f)
            val dlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            dlp.topMargin = dp(2)
            col.addView(d, dlp)
        }
        if (param.isNotBlank()) {
            val p = makeParamView(param, alignEnd = false)
            val plp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            plp.topMargin = dp(3)
            col.addView(p, plp)
        }
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val sw = VntSwitch(this)
        sw.setChecked(checked)
        sw.onCheckedChange = onChange
        val slp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        slp.marginStart = dp(12)
        row.addView(sw, slp)

        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(11)
        lp.bottomMargin = dp(11)
        container.addView(row, lp)
    }

    private fun addSegRow(
        container: LinearLayout,
        title: String,
        desc: String,
        param: String,
        options: List<Pair<String, String>>,
        selected: String,
        onSelect: (String) -> Unit
    ) {
        sep(container)
        val cText = Ui.color(this, R.color.text)
        val cText3 = Ui.color(this, R.color.text3)

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL

        val titleRow = LinearLayout(this)
        titleRow.orientation = LinearLayout.HORIZONTAL
        titleRow.gravity = Gravity.CENTER_VERTICAL
        val t = TextView(this)
        t.text = title
        t.textSize = 13.5f
        t.setTextColor(cText)
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        titleRow.addView(t)
        if (param.isNotBlank()) {
            val p = makeParamView(param)
            val plp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            plp.marginStart = dp(8)
            titleRow.addView(p, plp)
        }
        col.addView(titleRow)
        if (desc.isNotBlank()) {
            val d = TextView(this)
            d.text = desc
            d.textSize = 11.5f
            d.setTextColor(cText3)
            d.setLineSpacing(dp(2).toFloat(), 1f)
            val dlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            dlp.topMargin = dp(2)
            col.addView(d, dlp)
        }

        val seg = LinearLayout(this)
        seg.orientation = LinearLayout.HORIZONTAL
        seg.setBackgroundResource(R.drawable.bg_seg)
        seg.setPadding(dp(3), dp(3), dp(3), dp(3))
        options.forEachIndexed { idx, opt ->
            val sb = ItemEditorSegBtnBinding.inflate(layoutInflater, seg, false)
            sb.segBtn.text = opt.second
            val bp = (sb.root.layoutParams as? LinearLayout.LayoutParams)
                ?: LinearLayout.LayoutParams(0, dp(32), 1f)
            bp.width = 0
            bp.height = dp(32)
            bp.weight = 1f
            if (idx > 0) bp.marginStart = dp(3)
            sb.root.layoutParams = bp
            Ui.setSeg(sb.segBtn, opt.first == selected)
            sb.segBtn.setOnClickListener {
                if (opt.first != selected) onSelect(opt.first)
            }
            seg.addView(sb.root)
        }
        val slp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        slp.topMargin = dp(8)
        col.addView(seg, slp)

        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(11)
        lp.bottomMargin = dp(11)
        container.addView(col, lp)
    }

    // ==================== 输入历史 ====================

    private fun histGet(kind: String): MutableList<String> {
        val out = ArrayList<String>()
        try {
            val arr = JSONArray(histPrefs.getString(kind, "[]"))
            for (i in 0 until arr.length()) {
                val v = arr.optString(i, "")
                if (v.isNotEmpty()) out.add(v)
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun histAdd(kind: String, value: String) {
        val v = value.trim()
        if (v.isEmpty()) return
        val list = histGet(kind)
        list.remove(v)
        list.add(0, v)
        while (list.size > 5) list.removeAt(list.size - 1)
        histPrefs.edit().putString(kind, JSONArray(list).toString()).apply()
    }

    private fun storeHistory() {
        histAdd("network_code", draft.networkCode)
        draft.serversClean().forEach { histAdd("server", it) }
        histAdd("password", draft.password)
        Ui.toast(this, "已存入输入历史")
        renderEditor()
    }

    private fun useHistory(kind: String, value: String) {
        when (kind) {
            "network_code" -> draft.networkCode = value
            "password" -> draft.password = value
            "server" -> {
                if (draft.servers.isEmpty()) draft.servers.add("")
                draft.servers[0] = value
            }
        }
        Ui.toast(this, "已回填输入框（未保存）")
        renderEditor()
    }

    private fun addHistoryBox(container: LinearLayout) {
        sep(container)
        val cText2 = Ui.color(this, R.color.text2)
        val cText3 = Ui.color(this, R.color.text3)
        val cAccent = Ui.color(this, R.color.accent)

        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val t = TextView(this)
        t.text = "输入历史（点击只回填输入框）"
        t.textSize = 12f
        t.setTextColor(cText2)
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        head.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val store = TextView(this)
        store.text = "存入历史"
        store.textSize = 12f
        store.setTextColor(cAccent)
        store.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        store.setPadding(dp(6), dp(2), dp(2), dp(2))
        store.isClickable = true
        store.setOnClickListener { storeHistory() }
        head.addView(store)
        val hlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        hlp.bottomMargin = dp(6)
        box.addView(head, hlp)

        val hsv = HorizontalScrollView(this)
        hsv.isHorizontalScrollBarEnabled = false
        hsv.overScrollMode = View.OVER_SCROLL_NEVER
        val chips = LinearLayout(this)
        chips.orientation = LinearLayout.HORIZONTAL
        var any = false

        fun chip(text: String, onClick: () -> Unit) {
            any = true
            val cb = ItemEditorChipBinding.inflate(layoutInflater, chips, false)
            cb.tvChip.text = text
            cb.tvChip.textSize = 11.5f
            val clp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(26))
            clp.marginEnd = dp(7)
            cb.tvChip.layoutParams = clp
            cb.tvChip.setOnClickListener { onClick() }
            chips.addView(cb.tvChip)
        }

        histGet("network_code").forEach { v -> chip(v) { useHistory("network_code", v) } }
        histGet("server").forEach { v -> chip(v) { useHistory("server", v) } }
        histGet("password").forEach { v ->
            chip("密码 · ${v.take(3)}…") { useHistory("password", v) }
        }

        if (any) {
            hsv.addView(chips)
            box.addView(hsv)
        } else {
            val none = TextView(this)
            none.text = "暂无历史"
            none.textSize = 11.5f
            none.setTextColor(cText3)
            box.addView(none)
        }

        val blp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        blp.topMargin = dp(12)
        box.layoutParams = blp
        container.addView(box)
    }

    // ==================== 订阅拉取 ====================

    private fun fetchSubscription() {
        val sub = draft.subscription.trim()
        if (!SUB_REGEX.matches(sub)) {
            Ui.toast(this, "请输入 vnt2://join/2/… 订阅链接")
            return
        }
        if (subLoading) return
        subLoading = true
        renderEditor()

        Thread {
            try {
                val raw = VntManager.fetchSubscriptionConfig(sub)
                val o = JSONObject(raw)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    applySubscription(o)
                    subLoading = false
                    renderEditor()
                }
            } catch (e: Throwable) {
                val msg = e.message ?: e.javaClass.simpleName
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    subLoading = false
                    Ui.toast(this, "拉取订阅失败：$msg")
                    renderEditor()
                }
            }
        }.start()
    }

    private fun applySubscription(o: JSONObject) {
        val revision = o.opt("revision")?.toString() ?: ""
        val nc = o.optString("networkCode", "")
        val did = o.optString("deviceId", "")
        val mip = o.optString("managedIp", "")
        val plen = o.opt("managedPrefixLen")?.toString() ?: ""
        val dname = o.optString("managedDeviceName", "")

        val managedIpText = when {
            mip.isBlank() -> "—"
            plen.isNotBlank() && !plen.equals("null", true) && !mip.contains("/") -> "$mip/$plen"
            else -> mip
        }

        draft.subscriptionRevision = revision.toLongOrNull() ?: 0L
        if (draft.subscriptionInstanceId.isBlank()) {
            draft.subscriptionInstanceId = VntProfile.randomInstanceId()
        }
        if (did.isNotBlank() && draft.deviceId.isBlank()) draft.deviceId = did
        if (nc.isNotBlank() && draft.networkCode.isBlank()) draft.networkCode = nc
        if (dname.isNotBlank() && draft.deviceName.isBlank()) draft.deviceName = dname

        subPreview = SubPreview(
            revision = revision.ifBlank { "?" },
            networkCode = nc.ifBlank { "—" },
            deviceId = did.ifBlank { "—" },
            managedIp = managedIpText,
            deviceName = dname.ifBlank { "—" }
        )
        Ui.toast(this, "已拉取订阅配置（revision ${revision.ifBlank { "?" }}）")
    }

    // ==================== 随机创建 / 保存应用 ====================

    private fun randomFill() {
        draft.networkCode = "vnt-" + randStr(6, "abcdefghjkmnpqrstuvwxyz23456789")
        draft.servers = mutableListOf(DEFAULT_PUBLIC_SERVER)
        draft.password = randStr(12, "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789")
        draft.deviceName = "Android-" + randStr(4, "ABCDEFGHJKLMNPQRSTUVWXYZ23456789")
        subPreview = null
        Ui.toast(this, "已随机填写参数，点击「保存并应用」后生效")
        renderEditor()
    }

    private fun randStr(n: Int, chars: String): String {
        val sb = StringBuilder(n)
        val rnd = java.security.SecureRandom()
        repeat(n) { sb.append(chars[rnd.nextInt(chars.length)]) }
        return sb.toString()
    }

    private fun saveApply() {
        draft.certMode = if (certSel == "finger") "finger:" + fingerprint.trim() else certSel
        draft.servers = draft.servers.map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        draft.networkCode = draft.networkCode.trim()
        draft.ip = draft.ip.trim()

        var fallback = false
        if (draft.servers.isEmpty() && draft.ip.isEmpty()) {
            draft.servers = mutableListOf(DEFAULT_PUBLIC_SERVER)
            fallback = true
        }
        if (draft.subscription.isNotBlank() && draft.subscriptionInstanceId.isBlank()) {
            draft.subscriptionInstanceId = VntProfile.randomInstanceId()
        }

        val err = draft.validate()
        if (err != null) {
            Ui.toast(this, err)
            return
        }

        val isCur = profiles.currentId() == draft.id
        val st = controller.snapshot.status
        val running = st == VntSnapshot.STATUS_RUNNING || st == VntSnapshot.STATUS_STARTING

        profiles.save(draft)
        if (isCur && running) {
            controller.restart(draft)
            Ui.toast(this, "已保存并应用")
        } else {
            Ui.toast(this, if (fallback) "已保存（使用默认公用服务器）" else "已保存")
        }
        setResult(RESULT_OK)
        finish()
    }
}