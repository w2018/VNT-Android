package com.w2018.vnt.android.model

import com.vnt.VntConfig
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.UUID

const val DEFAULT_PUBLIC_SERVER = "tcp://vnt2.rustvnt.com:29872"

/** 一套 VNT 组网配置（持久化于 UI 进程；启动时序列化为 JSON 交给 :vpn 进程构建 VntConfig） */
data class VntProfile(
    var id: String = "",
    var name: String = "",
    var servers: MutableList<String> = mutableListOf(),
    var networkCode: String = "",
    var password: String = "",
    var ip: String = "",
    var certMode: String = "skip",
    var deviceName: String = "",
    var deviceId: String = "",
    var mtu: Int? = null,
    var deviceMode: String = "tun",
    var compress: Boolean = false,
    var fec: Boolean = false,
    var rtx: Boolean = false,
    var noPunch: Boolean = false,
    var noBroadcast: Boolean = false,
    var turnRules: MutableList<String> = mutableListOf(),
    var punchModelRules: MutableList<String> = mutableListOf(),
    var udpStun: MutableList<String> = mutableListOf(),
    var tcpStun: MutableList<String> = mutableListOf(),
    var inputRoutes: MutableList<String> = mutableListOf(),
    var outputRoutes: MutableList<String> = mutableListOf(),
    var subnetMappings: MutableList<String> = mutableListOf(),
    var autoSyncSubnet: Boolean = false,
    var noNat: Boolean = false,
    var portMappings: MutableList<String> = mutableListOf(),
    var allowMapping: Boolean = false,
    var allowReverseProxy: Boolean = false,
    var allowIkev2: Boolean = false,
    var allowWireguard: Boolean = false,
    var subscription: String = "",
    var subscriptionRevision: Long = 0,
    var subscriptionInstanceId: String = ""
) {
    fun serversClean(): List<String> = servers.map { it.trim() }.filter { it.isNotEmpty() }

    fun displayName(): String = name.ifBlank { networkCode.ifBlank { "未命名配置" } }

    /** 返回错误文案，null 表示校验通过 */
    fun validate(): String? {
        if (networkCode.isBlank() && subscription.isBlank()) return "请填写网络编号"
        if (serversClean().isEmpty() && ip.isBlank()) return "请填写至少一个服务器地址，或填写固定虚拟 IP"
        mtu?.let { if (it !in 576..65535) return "MTU 需在 576 ~ 65535 之间" }
        val cm = certMode.trim()
        if (cm.isNotEmpty() && cm != "skip" && cm != "standard") {
            if (!cm.startsWith("finger:")) return "证书校验只能填 skip / standard / finger:<64位hex>"
            val hex = cm.removePrefix("finger:")
            if (hex.length != 64 || !hex.all { it in "0123456789abcdefABCDEF" }) return "证书指纹需为 64 位十六进制"
        }
        return null
    }

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("name", name)
        o.put("servers", JSONArray(servers))
        o.put("network_code", networkCode)
        o.put("password", password)
        o.put("ip", ip)
        o.put("cert_mode", certMode)
        o.put("device_name", deviceName)
        o.put("device_id", deviceId)
        o.put("mtu", mtu ?: JSONObject.NULL)
        o.put("device_mode", deviceMode)
        o.put("compress", compress)
        o.put("fec", fec)
        o.put("rtx", rtx)
        o.put("no_punch", noPunch)
        o.put("no_broadcast", noBroadcast)
        o.put("turn", JSONArray(turnRules))
        o.put("punch_model", JSONArray(punchModelRules))
        o.put("udp_stun", JSONArray(udpStun))
        o.put("tcp_stun", JSONArray(tcpStun))
        o.put("input", JSONArray(inputRoutes))
        o.put("output", JSONArray(outputRoutes))
        o.put("subnet_mapping", JSONArray(subnetMappings))
        o.put("auto_sync_subnet", autoSyncSubnet)
        o.put("no_nat", noNat)
        o.put("port_mapping", JSONArray(portMappings))
        o.put("allow_mapping", allowMapping)
        o.put("allow_reverse_proxy", allowReverseProxy)
        o.put("allow_ikev2", allowIkev2)
        o.put("allow_wireguard", allowWireguard)
        o.put("subscription", subscription)
        o.put("subscription_revision", subscriptionRevision)
        o.put("subscription_instance_id", subscriptionInstanceId)
        return o
    }

    /** 构建 native VntConfig（在 :vpn 进程执行） */
    fun toVntConfig(): VntConfig {
        val b = VntConfig.Builder()
        serversClean().forEach { b.addServer(it) }
        b.setNetworkCode(networkCode.trim().ifEmpty { "managed" })
        if (password.isNotEmpty()) b.setPassword(password)
        if (ip.isNotBlank()) b.setIp(ip.trim())
        b.setCertMode(certMode.ifBlank { "skip" })
        if (deviceName.isNotBlank()) b.setDeviceName(deviceName.trim())
        if (deviceId.isNotBlank()) b.setDeviceId(deviceId.trim())
        mtu?.let { b.setMtu(it) }
        b.setDeviceMode(deviceMode.ifBlank { "tun" })
        b.setCompress(compress)
        b.setFec(fec)
        b.setRtx(rtx)
        b.setNoPunch(noPunch)
        b.setNoBroadcast(noBroadcast)
        turnRules.map { it.trim() }.filter { it.isNotEmpty() }.forEach { b.addTurnRule(it) }
        punchModelRules.map { it.trim() }.filter { it.isNotEmpty() }.forEach { b.addPunchModelRule(it) }
        udpStun.map { it.trim() }.filter { it.isNotEmpty() }.forEach { b.addUdpStun(it) }
        tcpStun.map { it.trim() }.filter { it.isNotEmpty() }.forEach { b.addTcpStun(it) }
        inputRoutes.map { it.trim() }.filter { it.isNotEmpty() }.forEach { b.addInputRoute(it) }
        outputRoutes.map { it.trim() }.filter { it.isNotEmpty() }.forEach { b.addOutputRoute(it) }
        subnetMappings.map { it.trim() }.filter { it.isNotEmpty() }.forEach { b.addSubnetMapping(it) }
        portMappings.map { it.trim() }.filter { it.isNotEmpty() }.forEach { b.addPortMapping(it) }
        b.setAutoSyncSubnet(autoSyncSubnet)
        b.setNoNat(noNat)
        b.setAllowMapping(allowMapping)
        b.setAllowReverseProxy(allowReverseProxy)
        b.setAllowIkev2(allowIkev2)
        b.setAllowWireguard(allowWireguard)
        if (subscription.isNotBlank()) {
            val instanceId = subscriptionInstanceId.ifBlank { randomInstanceId() }
            b.setSubscription(subscription.trim(), subscriptionRevision, instanceId)
        }
        return b.build()
    }

    companion object {
        fun fromJson(o: JSONObject): VntProfile = VntProfile(
            id = o.optString("id", ""),
            name = o.optString("name", ""),
            servers = o.optJSONArray("servers").toStringList().toMutableList(),
            networkCode = o.optString("network_code", ""),
            password = o.optString("password", ""),
            ip = o.optString("ip", ""),
            certMode = o.optString("cert_mode", "skip").ifEmpty { "skip" },
            deviceName = o.optString("device_name", ""),
            deviceId = o.optString("device_id", ""),
            mtu = if (o.isNull("mtu")) null else o.optInt("mtu").takeIf { it > 0 },
            deviceMode = o.optString("device_mode", "tun").ifEmpty { "tun" },
            compress = o.optBoolean("compress", false),
            fec = o.optBoolean("fec", false),
            rtx = o.optBoolean("rtx", false),
            noPunch = o.optBoolean("no_punch", false),
            noBroadcast = o.optBoolean("no_broadcast", false),
            turnRules = o.optJSONArray("turn").toStringList().toMutableList(),
            punchModelRules = o.optJSONArray("punch_model").toStringList().toMutableList(),
            udpStun = o.optJSONArray("udp_stun").toStringList().toMutableList(),
            tcpStun = o.optJSONArray("tcp_stun").toStringList().toMutableList(),
            inputRoutes = o.optJSONArray("input").toStringList().toMutableList(),
            outputRoutes = o.optJSONArray("output").toStringList().toMutableList(),
            subnetMappings = o.optJSONArray("subnet_mapping").toStringList().toMutableList(),
            autoSyncSubnet = o.optBoolean("auto_sync_subnet", false),
            noNat = o.optBoolean("no_nat", false),
            portMappings = o.optJSONArray("port_mapping").toStringList().toMutableList(),
            allowMapping = o.optBoolean("allow_mapping", false),
            allowReverseProxy = o.optBoolean("allow_reverse_proxy", false),
            allowIkev2 = o.optBoolean("allow_ikev2", false),
            allowWireguard = o.optBoolean("allow_wireguard", false),
            subscription = o.optString("subscription", ""),
            subscriptionRevision = o.optLong("subscription_revision", 0),
            subscriptionInstanceId = o.optString("subscription_instance_id", "")
        )

        fun newProfile(): VntProfile = VntProfile(
            id = UUID.randomUUID().toString(),
            servers = mutableListOf(DEFAULT_PUBLIC_SERVER)
        )

        fun randomInstanceId(): String {
            val value = ByteArray(32)
            SecureRandom().nextBytes(value)
            return value.joinToString("") { "%02x".format(it) }
        }

        private fun JSONArray?.toStringList(): List<String> {
            if (this == null) return emptyList()
            val out = ArrayList<String>(length())
            for (i in 0 until length()) out.add(optString(i, ""))
            return out
        }
    }
}